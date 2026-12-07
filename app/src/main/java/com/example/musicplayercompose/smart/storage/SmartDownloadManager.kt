package com.example.musicplayercompose.smart.storage

import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.CleanupMode
import com.example.musicplayercompose.smart.core.DiscoveryCategory
import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.data.DiscoveryDao
import com.example.musicplayercompose.smart.data.DownloadDao
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.data.splitList
import com.example.musicplayercompose.smart.discovery.AvailabilityChecker
import com.example.musicplayercompose.smart.download.DownloadRepository
import com.example.musicplayercompose.smart.download.DownloadScheduler
import com.example.musicplayercompose.smart.download.EnqueueResult
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.taste.TasteRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

data class AutoDownloadReport(
    val queued: Int = 0,
    val replaced: Int = 0,
    val waitingForSpace: Int = 0,
    val checked: Int = 0,
    val stoppedReason: String? = null
)

/** One song the automatic downloader could fetch, already tagged with its priority origin and bucket. */
internal data class AutoCandidate(
    val title: String,
    val artist: String,
    val album: String?,
    val artworkUrl: String?,
    val durationMs: Long?,
    val matchKey: String,
    val origin: DownloadOrigin,
    val category: DownloadCategory,
    val relevance: Double,
    val availability: Availability,
    val availProvider: String?,
    val availTrackId: String?,
    val availCheckedAt: Long?,
    val playlistId: String? = null,
    val discoveredId: String? = null
)

/**
 * Intelligent Automatic Downloads (SRS 3.7). Walks candidates in the user's priority order, keeps only songs
 * with an authorised download, plans each against the storage rules, replaces lower-priority downloads only in
 * automatic-cleanup mode, and stops at the storage limit (leaving songs "waiting for space" to resume later).
 */
@Singleton
class SmartDownloadManager @Inject constructor(
    private val configs: StorageConfigRepository,
    private val taste: TasteRepository,
    private val playlists: PlaylistImportDao,
    private val discovery: DiscoveryDao,
    private val downloadsDao: DownloadDao,
    private val downloads: DownloadRepository,
    private val scheduler: DownloadScheduler,
    private val storage: StorageManager,
    private val availability: AvailabilityChecker,
    private val library: LocalLibraryIndex
) {
    private val mutex = Mutex()

    suspend fun run(checkBudget: Int = 25): AutoDownloadReport = mutex.withLock {
        val config = configs.current()
        // Songs waiting for space resume even when automatic downloads are off (they may be manual).
        var report = promotePending(config)
        if (!config.autoDownloads) return@withLock report.copy(stoppedReason = "Automatic downloads are off")

        val skip = HashSet<String>().apply {
            addAll(library.snapshot().keys)
            addAll(downloadsDao.presentMatchKeys())
            addAll(downloadsDao.activeTasks().map { it.matchKey })
            addAll(downloadsDao.rejectedKeys())
            addAll(downloadsDao.repeatedlyFailedKeys(3))
            addAll(discovery.dismissedKeys())
        }
        val candidates = candidates(config).filter { it.matchKey !in skip }.distinctBy { it.matchKey }

        var usage = storage.usageSnapshot()
        val items = storage.storedItems().toMutableList()
        val fullCategories = HashSet<DownloadCategory>()
        var checks = 0
        var pendingAdded = 0

        for (c in candidates) {
            if (c.category in fullCategories) continue
            if (fullCategories.containsAll(SMART_CATEGORIES)) break

            val track = resolve(c, checkBudget - checks) { checks++ } ?: continue
            val estimate = track.estimatedBytes ?: config.quality.estimateBytes(track.durationMs)
            val decision = StoragePlanner.plan(Admission(c.category, c.origin, estimate, c.relevance), usage, items, config)
            when (decision) {
                PlanDecision.Admit -> {
                    if (enqueue(track, c, waitForSpace = false)) {
                        report = report.copy(queued = report.queued + 1)
                        usage = usage.withReservation(c.category, estimate)
                    }
                }
                is PlanDecision.AdmitAfterEvicting -> {
                    if (config.cleanupMode == CleanupMode.AUTOMATIC) {
                        val removal = storage.remove(decision.items.map { it.id }, automatic = true)
                        // Account for whatever was actually removed, even if some files couldn't be.
                        val gone = decision.items.filter { it.id in removal.removedIds }
                        items.removeAll { r -> r.id in removal.removedIds }
                        usage = usage.withoutItems(gone)
                        report = report.copy(replaced = report.replaced + gone.size)
                        if (gone.size == decision.items.size && enqueue(track, c, waitForSpace = false)) {
                            usage = usage.withReservation(c.category, estimate)
                            report = report.copy(queued = report.queued + 1)
                        }
                    } else {
                        // Manual cleanup: don't delete anything; park the song until the user frees space.
                        if (pendingAdded < MAX_PENDING && enqueue(track, c, waitForSpace = true)) {
                            pendingAdded++
                            report = report.copy(waitingForSpace = report.waitingForSpace + 1)
                        }
                        fullCategories += c.category
                    }
                }
                is PlanDecision.Reject -> {
                    fullCategories += c.category
                    report = report.copy(stoppedReason = decision.reason)
                }
            }
        }
        if (report.queued > 0) scheduler.kick()
        report.copy(checked = checks)
    }

    /** Re-plans songs that were waiting for space; queues those that fit now (SRS 3.7: resume when space frees). */
    suspend fun promoteWaiting(): Int = mutex.withLock { promotePending(configs.current()).queued }

    private suspend fun promotePending(config: StorageConfig): AutoDownloadReport {
        var usage = storage.usageSnapshot()
        val items = storage.storedItems()
        var promoted = 0
        for (task in downloadsDao.pendingTasks()) {
            val category = runCatching { DownloadCategory.valueOf(task.category) }.getOrDefault(DownloadCategory.DISCOVERY)
            val origin = runCatching { DownloadOrigin.valueOf(task.origin) }.getOrDefault(DownloadOrigin.GENERAL)
            val estimate = task.totalBytes ?: config.quality.estimateBytes(task.durationMs)
            val decision = StoragePlanner.plan(Admission(category, origin, estimate, task.relevance), usage, items, config)
            if (decision == PlanDecision.Admit) {
                downloadsDao.transition(task.id, DownloadStatus.PENDING.name, DownloadStatus.QUEUED.name, null, System.currentTimeMillis())
                usage = usage.withReservation(category, estimate)
                promoted++
            }
        }
        if (promoted > 0) scheduler.kick()
        return AutoDownloadReport(queued = promoted)
    }

    private suspend fun enqueue(track: OnlineTrack, c: AutoCandidate, waitForSpace: Boolean): Boolean =
        downloads.enqueue(
            track, c.category, c.origin, c.relevance,
            sourcePlaylistId = c.playlistId, discoveredSongId = c.discoveredId, waitForSpace = waitForSpace
        ) is EnqueueResult.Queued

    /** Uses the cached availability when fresh; otherwise searches download providers (counts against the budget). */
    private suspend fun resolve(c: AutoCandidate, budgetLeft: Int, onCheck: () -> Unit): OnlineTrack? {
        val fresh = c.availCheckedAt != null && System.currentTimeMillis() - c.availCheckedAt < AVAILABILITY_TTL_MS
        if (c.availability == Availability.DOWNLOADABLE) {
            availability.cached(c.availProvider, c.availTrackId, c.title, c.artist, c.album, c.artworkUrl, c.durationMs)?.let { return it }
        }
        if (fresh && c.availability == Availability.UNAVAILABLE) return null
        if (budgetLeft <= 0) return null
        onCheck()
        return availability.check(c.title, c.artist, c.durationMs)
    }

    private suspend fun candidates(config: StorageConfig): List<AutoCandidate> {
        val profile = taste.currentProfile()
        val favoriteKeys = (profile.artists.filter { it.pinned } + profile.topArtists(10)).map { it.key }.toSet()
        fun isFavorite(artist: String) = TextNormalizer.splitArtists(artist).any { TextNormalizer.artistKey(it) in favoriteKeys }

        val fromPlaylists = playlists.allTracks().map { t ->
            val primary = splitList(t.artists).firstOrNull().orEmpty()
            AutoCandidate(
                title = t.title, artist = primary, album = t.album, artworkUrl = t.artworkUrl, durationMs = t.durationMs,
                matchKey = t.matchKey,
                origin = if (isFavorite(primary)) DownloadOrigin.FAVORITE else DownloadOrigin.PLAYLIST,
                category = DownloadCategory.PLAYLIST,
                relevance = 0.7 + 0.3 * profile.artistWeight(primary).coerceAtMost(1.0),
                availability = runCatching { Availability.valueOf(t.availability) }.getOrDefault(Availability.UNKNOWN),
                availProvider = t.availProvider, availTrackId = t.availTrackId, availCheckedAt = t.availCheckedAt,
                playlistId = t.playlistId
            )
        }
        val fromDiscovery = (discovery.currentTop(200) + discovery.likedSongs()).map { s ->
            val liked = s.feedback > 0
            AutoCandidate(
                title = s.title, artist = s.artist, album = s.album, artworkUrl = s.artworkUrl, durationMs = s.durationMs,
                matchKey = s.matchKey,
                origin = when {
                    liked || isFavorite(s.artist) -> DownloadOrigin.FAVORITE
                    s.score >= RELEVANT_SCORE -> DownloadOrigin.RELEVANT
                    else -> DownloadOrigin.GENERAL
                },
                category = if (s.category == DiscoveryCategory.NEW_RELEASES.name) DownloadCategory.NEW_RELEASES else DownloadCategory.DISCOVERY,
                relevance = if (liked) 1.0 else s.score,
                availability = runCatching { Availability.valueOf(s.availability) }.getOrDefault(Availability.UNKNOWN),
                availProvider = s.availProvider, availTrackId = s.availTrackId, availCheckedAt = s.availCheckedAt,
                discoveredId = s.id
            )
        }
        // Known-downloadable songs first within the same priority, so the check budget isn't spent on misses.
        return (fromPlaylists + fromDiscovery).sortedWith(
            compareBy<AutoCandidate> { config.rankOf(it.origin) }
                .thenBy { if (it.availability == Availability.DOWNLOADABLE) 0 else 1 }
                .thenByDescending { it.relevance }
        )
    }

    private companion object {
        val SMART_CATEGORIES = DownloadCategory.entries.filter { it.isSmart }.toSet()
        const val RELEVANT_SCORE = 0.6
        const val MAX_PENDING = 20
        const val AVAILABILITY_TTL_MS = 7L * 24 * 60 * 60 * 1000
    }
}
