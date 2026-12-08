package com.example.musicplayercompose.smart.storage

import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.CleanupMode
import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.core.DownloadedState
import com.example.musicplayercompose.smart.core.HistoryEvent
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.data.CategoryUsageRow
import com.example.musicplayercompose.smart.data.DownloadDao
import com.example.musicplayercompose.smart.data.DownloadHistoryEntity
import com.example.musicplayercompose.smart.data.DownloadedSongEntity
import com.example.musicplayercompose.smart.data.DownloadedSongRow
import com.example.musicplayercompose.smart.data.LibraryLinkDao
import com.example.musicplayercompose.smart.download.DownloadRepository
import com.example.musicplayercompose.smart.download.EnqueueResult
import com.example.musicplayercompose.smart.download.LocalMusicWriter
import com.example.musicplayercompose.smart.download.RemovalOutcome
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class CategoryUsage(val category: DownloadCategory, val bytes: Long, val count: Int, val quotaBytes: Long?)

data class StorageOverview(
    val config: StorageConfig,
    val categories: List<CategoryUsage>,
    val smartBytes: Long,
    val manualBytes: Long,
    val totalCount: Int,
    val deviceFreeBytes: Long,
    val deviceTotalBytes: Long
) {
    val smartFraction: Float get() = if (config.maxStorageBytes > 0) (smartBytes.toFloat() / config.maxStorageBytes).coerceIn(0f, 1f) else 0f
}

data class RemovalReport(val removed: Int, val trashed: Int, val failed: Int, val freedBytes: Long, val removedIds: Set<Long> = emptySet())

/** Smart Storage Manager (SRS 3.6 / 3.8). Never touches the user's own music: only files in downloaded_songs. */
@Singleton
class StorageManager @Inject constructor(
    private val dao: DownloadDao,
    private val configs: StorageConfigRepository,
    private val writer: LocalMusicWriter,
    private val libraryDao: LibraryLinkDao,
    private val library: LocalLibraryIndex,
    private val downloads: DownloadRepository,
    private val providers: ProviderRegistry
) {
    val overview: Flow<StorageOverview> = combine(dao.observeUsage(), configs.config) { usage, config -> build(usage, config) }

    val removed: Flow<List<DownloadedSongRow>> = dao.observeRemoved()

    suspend fun currentOverview(): StorageOverview = build(dao.usage(), configs.current())

    private fun build(rows: List<CategoryUsageRow>, config: StorageConfig): StorageOverview {
        val byCategory = rows.associateBy { runCatching { DownloadCategory.valueOf(it.category) }.getOrDefault(DownloadCategory.MANUAL) }
        val categories = DownloadCategory.entries.map { c ->
            CategoryUsage(c, byCategory[c]?.bytes ?: 0, byCategory[c]?.count ?: 0, config.quotaFor(c))
        }
        return StorageOverview(
            config = config,
            categories = categories,
            smartBytes = categories.filter { it.category.isSmart }.sumOf { it.bytes },
            manualBytes = categories.filterNot { it.category.isSmart }.sumOf { it.bytes },
            totalCount = categories.sumOf { it.count },
            deviceFreeBytes = writer.freeBytes(),
            deviceTotalBytes = writer.totalBytes()
        )
    }

    suspend fun usageSnapshot(): UsageSnapshot {
        val rows = dao.usage()
        val byCategory = rows.associate { (runCatching { DownloadCategory.valueOf(it.category) }.getOrDefault(DownloadCategory.MANUAL)) to it.bytes }
        val smartCount = rows.filter { runCatching { DownloadCategory.valueOf(it.category).isSmart }.getOrDefault(false) }.sumOf { it.count }
        val active = dao.activeTasks().filter { it.status != DownloadStatus.PENDING.name }
        return UsageSnapshot(
            byCategory = byCategory,
            smartCount = smartCount,
            reservedByCategory = downloads.reservedBytes(),
            reservedCount = active.count { runCatching { DownloadCategory.valueOf(it.category).isSmart }.getOrDefault(false) },
            freeDeviceBytes = writer.freeBytes()
        )
    }

    suspend fun storedItems(): List<StoredItem> = dao.presentDownloaded().map { it.toStoredItem() }

    suspend fun suggestions(): List<Pair<DownloadedSongRow, CleanupSuggestion>> {
        val rows = dao.presentDownloaded()
        val byId = rows.associateBy { it.song.id }
        return StoragePlanner.cleanupSuggestions(rows.map { it.toStoredItem() }, configs.current(), System.currentTimeMillis())
            .mapNotNull { s -> byId[s.item.id]?.let { it to s } }
    }

    suspend fun duplicates(): List<Pair<DuplicateFinder.Group, List<DownloadedSongRow>>> {
        val rows = dao.presentDownloaded()
        val byId = rows.associateBy { it.song.id }
        val groups = DuplicateFinder.find(
            rows.map { DuplicateFinder.DownloadedRef(it.song.id, it.song.title, it.song.artist, it.song.sha256, it.song.mediaStoreId) },
            library.snapshot().songs.map { DuplicateFinder.LocalRef(it.id, it.title, it.artist) }
        )
        return groups.map { g -> g to g.downloadIds.mapNotNull { byId[it] } }
    }

    /**
     * Removes downloaded files (to the system trash when possible). [automatic] removals skip protected songs
     * and are recorded so the same songs aren't auto-downloaded again.
     */
    suspend fun remove(ids: Collection<Long>, automatic: Boolean): RemovalReport {
        val config = configs.current()
        var removed = 0
        var trashed = 0
        var failed = 0
        var freed = 0L
        val removedIds = HashSet<Long>()
        val present = dao.presentDownloaded().associateBy { it.song.id }
        for (id in ids) {
            val row = present[id] ?: continue
            if (automatic && StoragePlanner.isProtected(row.toStoredItem(), config)) continue
            when (writer.remove(row.song.fileUri, trash = true)) {
                RemovalOutcome.TRASHED -> { trashed++; mark(row.song, DownloadedState.TRASHED, automatic) }
                RemovalOutcome.DELETED, RemovalOutcome.ALREADY_GONE -> { removed++; mark(row.song, DownloadedState.DELETED, automatic) }
                RemovalOutcome.FAILED -> { failed++; continue }
            }
            freed += row.song.sizeBytes
            removedIds += id
        }
        if (removed + trashed > 0) library.invalidate()
        return RemovalReport(removed, trashed, failed, freed, removedIds)
    }

    private suspend fun mark(song: DownloadedSongEntity, state: DownloadedState, automatic: Boolean) {
        val now = System.currentTimeMillis()
        dao.setDownloadedState(song.id, state.name, now)
        dao.insertHistory(
            DownloadHistoryEntity(
                taskId = song.taskId, downloadedSongId = song.id, matchKey = song.matchKey, title = song.title,
                artist = song.artist, provider = song.provider, providerTrackId = song.providerTrackId,
                event = (if (automatic) HistoryEvent.REMOVED_AUTO else HistoryEvent.REMOVED_MANUAL).name,
                detail = if (state == DownloadedState.TRASHED) "Moved to trash" else "Deleted",
                bytes = song.sizeBytes, category = song.category, timestamp = now
            )
        )
    }

    sealed interface RestoreResult {
        data object Restored : RestoreResult
        data object Redownloading : RestoreResult
        data class Failed(val reason: String) : RestoreResult
    }

    /** Undo for a removal: take the file out of the trash, or download it again from its provider. */
    suspend fun restore(id: Long): RestoreResult {
        val song = dao.getDownloaded(id) ?: return RestoreResult.Failed("Not found")
        if (song.state == DownloadedState.PRESENT.name) return RestoreResult.Restored
        if (song.state == DownloadedState.TRASHED.name && writer.restore(song.fileUri)) {
            dao.setDownloadedState(id, DownloadedState.PRESENT.name, null)
            dao.insertHistory(
                DownloadHistoryEntity(
                    taskId = song.taskId, downloadedSongId = id, matchKey = song.matchKey, title = song.title, artist = song.artist,
                    provider = song.provider, providerTrackId = song.providerTrackId, event = HistoryEvent.RESTORED.name,
                    detail = "Restored from trash", bytes = song.sizeBytes, category = song.category, timestamp = System.currentTimeMillis()
                )
            )
            library.invalidate()
            return RestoreResult.Restored
        }
        val provider = providers.get(song.provider) ?: return RestoreResult.Failed("The source is no longer available")
        val track = OnlineTrack(
            provider = provider.id, providerName = provider.displayName, trackId = song.providerTrackId,
            title = song.title, artist = song.artist, album = song.album, artworkUrl = song.artworkUrl,
            downloadable = provider.supportsDownloads, licenseUrl = song.licenseUrl
        )
        val category = runCatching { DownloadCategory.valueOf(song.category) }.getOrDefault(DownloadCategory.MANUAL)
        val origin = runCatching { DownloadOrigin.valueOf(song.origin) }.getOrDefault(DownloadOrigin.MANUAL)
        val quality = runCatching { AudioQuality.valueOf(song.quality) }.getOrNull()
        return when (val r = downloads.enqueue(track, category, origin, song.relevance, quality)) {
            is EnqueueResult.Queued -> {
                dao.setDownloadedState(id, DownloadedState.DELETED.name, song.removedAt ?: System.currentTimeMillis())
                RestoreResult.Redownloading
            }
            EnqueueResult.AlreadyInLibrary -> RestoreResult.Restored
            EnqueueResult.AlreadyQueued -> RestoreResult.Redownloading
            is EnqueueResult.NoSpace -> RestoreResult.Failed(r.reason)
            is EnqueueResult.NotAllowed -> RestoreResult.Failed(r.reason)
        }
    }

    /**
     * Automatic cleanup (when enabled): brings categories back under a lowered allocation and removes eligible
     * stale recommendations. Protected songs are never touched.
     */
    suspend fun runAutomaticCleanup(): RemovalReport {
        val config = configs.current()
        if (config.cleanupMode != CleanupMode.AUTOMATIC) return RemovalReport(0, 0, 0, 0)
        val items = storedItems()
        val overQuota = StoragePlanner.overQuotaEvictions(items, usageSnapshot(), config)
        val stale = StoragePlanner.cleanupSuggestions(items, config, System.currentTimeMillis())
            .filter { it.item.playCount == 0 && it.item.relevance < 0.5 }
            .map { it.item }
        return remove((overQuota + stale).map { it.id }.distinct(), automatic = true)
    }

    /**
     * Keeps database and filesystem in sync (SRS 8): files deleted outside the app are marked gone, and files
     * saved to a custom folder get linked to their library entry once MediaStore has scanned them.
     */
    suspend fun reconcile() {
        var changed = false
        for (row in dao.presentDownloaded()) {
            if (!writer.exists(row.song.fileUri)) {
                dao.setDownloadedState(row.song.id, DownloadedState.DELETED.name, System.currentTimeMillis())
                dao.insertHistory(
                    DownloadHistoryEntity(
                        taskId = row.song.taskId, downloadedSongId = row.song.id, matchKey = row.song.matchKey,
                        title = row.song.title, artist = row.song.artist, provider = row.song.provider,
                        providerTrackId = row.song.providerTrackId, event = HistoryEvent.REMOVED_MANUAL.name,
                        detail = "Deleted outside the app", bytes = row.song.sizeBytes, category = row.song.category,
                        timestamp = System.currentTimeMillis()
                    )
                )
                changed = true
            }
        }
        for (song in dao.unlinkedDownloads()) {
            libraryDao.findByTitleAndSize(song.title, song.sizeBytes)?.let { dao.setMediaStoreId(song.id, it); changed = true }
        }
        if (changed) library.invalidate()
    }
}

fun DownloadedSongRow.toStoredItem() = StoredItem(
    id = song.id,
    category = runCatching { DownloadCategory.valueOf(song.category) }.getOrDefault(DownloadCategory.MANUAL),
    origin = runCatching { DownloadOrigin.valueOf(song.origin) }.getOrDefault(DownloadOrigin.MANUAL),
    relevance = song.relevance,
    sizeBytes = song.sizeBytes,
    downloadedAt = song.downloadedAt,
    lastPlayedAt = lastPlayedAt,
    playCount = playCount ?: 0,
    isFavorite = isFavorite == true,
    isManual = song.isManual,
    keep = song.keep
)

/** Convenience for UIs that only need usage by category. */
fun Flow<StorageOverview>.categoryMap(): Flow<Map<DownloadCategory, CategoryUsage>> = map { o -> o.categories.associateBy { it.category } }
