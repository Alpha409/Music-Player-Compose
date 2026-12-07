package com.example.musicplayercompose.smart.download

import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.core.HistoryEvent
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.data.DownloadDao
import com.example.musicplayercompose.smart.data.DownloadHistoryEntity
import com.example.musicplayercompose.smart.data.DownloadTaskEntity
import com.example.musicplayercompose.smart.data.DownloadedSongRow
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.storage.PlanDecision
import com.example.musicplayercompose.smart.storage.StorageConfigRepository
import com.example.musicplayercompose.smart.storage.StoragePlanner
import com.example.musicplayercompose.smart.storage.UsageSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

sealed interface EnqueueResult {
    data class Queued(val taskId: Long, val waitingForSpace: Boolean = false) : EnqueueResult
    data object AlreadyInLibrary : EnqueueResult
    data object AlreadyQueued : EnqueueResult
    data class NotAllowed(val reason: String) : EnqueueResult
    data class NoSpace(val reason: String) : EnqueueResult
}

/** Download Manager API used by the UI and the smart scheduler (SRS 3.5). */
@Singleton
class DownloadRepository @Inject constructor(
    private val dao: DownloadDao,
    private val providers: ProviderRegistry,
    private val library: LocalLibraryIndex,
    private val configs: StorageConfigRepository,
    private val engine: DownloadEngine,
    private val scheduler: DownloadScheduler,
    private val writer: LocalMusicWriter
) {
    val tasks: Flow<List<DownloadTaskEntity>> = dao.observeTasks()
    val downloaded: Flow<List<DownloadedSongRow>> = dao.observeDownloaded()
    val history: Flow<List<DownloadHistoryEntity>> = dao.observeHistory(200)

    private val enqueueMutex = Mutex()

    /** A user-chosen download: protected from cleanup, only limited by the device's minimum free space. */
    suspend fun enqueueManual(track: OnlineTrack, quality: AudioQuality? = null): EnqueueResult =
        enqueue(track, DownloadCategory.MANUAL, DownloadOrigin.MANUAL, relevance = 1.0, quality = quality)

    /**
     * Enqueues a download. Duplicates are refused: songs already in the library (local or downloaded) and songs
     * already in the queue (SRS 3.5 / 3.7). Smart callers must have run [StoragePlanner.plan] already.
     */
    suspend fun enqueue(
        track: OnlineTrack,
        category: DownloadCategory,
        origin: DownloadOrigin,
        relevance: Double,
        quality: AudioQuality? = null,
        sourcePlaylistId: String? = null,
        discoveredSongId: String? = null,
        waitForSpace: Boolean = false
    ): EnqueueResult = enqueueMutex.withLock {
        val provider = providers.get(track.provider)
        if (provider == null || !provider.supportsDownloads || !provider.isEnabled || !track.downloadable) {
            return@withLock EnqueueResult.NotAllowed("No authorized download is available for this song")
        }
        val key = track.matchKey
        if (library.snapshot().contains(key) || dao.findPresentByMatchKey(key) != null) return@withLock EnqueueResult.AlreadyInLibrary
        if (dao.findActive(key, track.provider, track.trackId) != null) return@withLock EnqueueResult.AlreadyQueued

        val config = configs.current()
        val chosenQuality = quality ?: config.quality
        if (category == DownloadCategory.MANUAL) {
            val estimate = track.estimatedBytes ?: chosenQuality.estimateBytes(track.durationMs)
            val usage = UsageSnapshot(emptyMap(), 0, reservedByCategory = reservedBytes(), freeDeviceBytes = writer.freeBytes())
            val decision = StoragePlanner.planManual(estimate, usage, config)
            if (decision is PlanDecision.Reject) return@withLock EnqueueResult.NoSpace(decision.reason)
        }

        val now = System.currentTimeMillis()
        val status = if (waitForSpace) DownloadStatus.PENDING else DownloadStatus.QUEUED
        val id = dao.insertTask(
            DownloadTaskEntity(
                matchKey = key,
                title = track.title,
                artist = track.artist,
                album = track.album,
                artworkUrl = track.artworkUrl,
                durationMs = track.durationMs,
                provider = track.provider,
                providerTrackId = track.trackId,
                quality = chosenQuality.name,
                category = category.name,
                origin = origin.name,
                relevance = relevance,
                priority = config.rankOf(origin),
                status = status.name,
                totalBytes = null,
                licenseUrl = track.licenseUrl,
                sourcePlaylistId = sourcePlaylistId,
                discoveredSongId = discoveredSongId,
                createdAt = now,
                updatedAt = now,
                error = if (waitForSpace) "Waiting for storage space" else null
            )
        )
        dao.insertHistory(
            DownloadHistoryEntity(
                taskId = id, downloadedSongId = null, matchKey = key, title = track.title, artist = track.artist,
                provider = track.provider, providerTrackId = track.trackId, event = HistoryEvent.QUEUED.name,
                detail = origin.label, bytes = 0, category = category.name, timestamp = now
            )
        )
        if (!waitForSpace) scheduler.kick()
        EnqueueResult.Queued(id, waitForSpace)
    }

    /** Estimated bytes of queued/running/paused downloads, per category. */
    suspend fun reservedBytes(): Map<DownloadCategory, Long> =
        dao.activeTasks().filter { it.status != DownloadStatus.PENDING.name }.groupBy { categoryOf(it) }.mapValues { (_, tasks) ->
            tasks.sumOf { t ->
                (t.totalBytes ?: AudioQuality.valueOf(t.quality).estimateBytes(t.durationMs)) - t.bytesDownloaded.coerceAtMost(t.totalBytes ?: 0)
            }
        }

    // Status changes are conditional updates so a user action can't overwrite a task that finished meanwhile.
    suspend fun pause(id: Long) {
        if (dao.pauseIfActive(id, System.currentTimeMillis()) > 0) engine.interrupt(id)
    }

    suspend fun resume(id: Long) {
        if (dao.transition(id, DownloadStatus.PAUSED.name, DownloadStatus.QUEUED.name, null, System.currentTimeMillis()) > 0) scheduler.kick()
    }

    suspend fun cancel(id: Long) {
        val task = dao.getTask(id) ?: return
        if (dao.cancelIfActive(id, System.currentTimeMillis()) == 0) return
        engine.interrupt(id)
        engine.partFile(id).delete()
        dao.insertHistory(
            DownloadHistoryEntity(
                taskId = id, downloadedSongId = null, matchKey = task.matchKey, title = task.title, artist = task.artist,
                provider = task.provider, providerTrackId = task.providerTrackId, event = HistoryEvent.CANCELLED.name,
                detail = null, bytes = task.bytesDownloaded, category = task.category, timestamp = System.currentTimeMillis()
            )
        )
    }

    suspend fun retry(id: Long) = enqueueMutex.withLock {
        val task = dao.getTask(id) ?: return@withLock
        // The song may have been downloaded or re-queued by another task since this one failed.
        if (dao.findPresentByMatchKey(task.matchKey) != null || dao.findActive(task.matchKey, task.provider, task.providerTrackId) != null) {
            dao.deleteTask(id)
            return@withLock
        }
        if (dao.retryTask(id, System.currentTimeMillis()) > 0) scheduler.kick()
    }

    suspend fun remove(id: Long) {
        val task = dao.getTask(id) ?: return
        if (DownloadStatus.valueOf(task.status).isActive) cancel(id)
        engine.partFile(id).delete()
        dao.deleteTask(id)
    }

    suspend fun pauseAll() {
        dao.pauseAll(System.currentTimeMillis())
        engine.interruptAll()
    }

    suspend fun resumeAll() {
        dao.resumeAll(System.currentTimeMillis())
        scheduler.kick()
    }

    suspend fun retryAllFailed() {
        dao.retryAllFailed(System.currentTimeMillis())
        scheduler.kick()
    }

    suspend fun clearFinished() = dao.clearFinished()

    suspend fun setKeep(downloadedId: Long, keep: Boolean) = dao.setKeep(downloadedId, keep)

    private fun categoryOf(task: DownloadTaskEntity) =
        runCatching { DownloadCategory.valueOf(task.category) }.getOrDefault(DownloadCategory.MANUAL)
}
