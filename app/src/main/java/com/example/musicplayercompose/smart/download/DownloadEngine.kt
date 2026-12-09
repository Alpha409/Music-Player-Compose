package com.example.musicplayercompose.smart.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.core.HistoryEvent
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.data.DownloadDao
import com.example.musicplayercompose.smart.data.DownloadHistoryEntity
import com.example.musicplayercompose.smart.data.DownloadTaskEntity
import com.example.musicplayercompose.smart.data.DownloadedSongEntity
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.storage.StorageConfigRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.supervisorScope
import androidx.room.withTransaction
import com.example.musicplayercompose.data.local.database.AppDatabase
import retrofit2.HttpException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

enum class QueueOutcome { DRAINED, WAITING_FOR_NETWORK, BLOCKED_BY_BATTERY_SAVER }

data class ActiveSummary(val running: Int, val queued: Int, val downloadedBytes: Long, val totalBytes: Long?, val title: String?)

/**
 * Download Engine (SRS 3.5). Runs inside [DownloadWorker]; downloads several songs at once (configurable),
 * supports pause/resume (HTTP Range), cancel, automatic retry with backoff, validation and duplicate detection,
 * and hands finished files to [LocalMusicWriter]. Only providers that declare download support are ever used.
 */
@Singleton
class DownloadEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: DownloadDao,
    private val configs: StorageConfigRepository,
    private val providers: ProviderRegistry,
    private val transfer: HttpTransfer,
    private val writer: LocalMusicWriter,
    private val client: OkHttpClient,
    private val library: LocalLibraryIndex,
    private val db: AppDatabase
) {
    private val running = ConcurrentHashMap<Long, Job>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val stateMutex = Mutex()
    /** Serialises queue runs: WorkManager may start a new worker while a cancelled one is still unwinding. */
    private val runMutex = Mutex()
    private var active = false
    private var loopJob: Job? = null

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val partialDir: File get() = File(context.noBackupFilesDir, "partial_downloads").apply { mkdirs() }

    fun partFile(taskId: Long) = File(partialDir, "$taskId.part")

    /**
     * Wakes a running queue. Returns false when no queue is running in this process, in which case the caller
     * must schedule the worker.
     */
    suspend fun pokeIfActive(): Boolean = stateMutex.withLock {
        // A loop that is being cancelled won't pick up new work, so it doesn't count as active.
        val live = active && loopJob?.isCancelled != true
        if (live) wake.trySend(Unit)
        live
    }

    /** Stops the task's transfer; the caller has already set its new status (paused/cancelled). */
    fun interrupt(taskId: Long) {
        running[taskId]?.cancel(CancellationException("Interrupted by user"))
    }

    fun interruptAll() {
        running.values.forEach { it.cancel(CancellationException("Stopped")) }
    }

    suspend fun runQueue(onUpdate: suspend (ActiveSummary) -> Unit = {}): QueueOutcome = runMutex.withLock {
        stateMutex.withLock {
            active = true
            loopJob = currentCoroutineContext()[Job]
        }
        _isRunning.value = true
        try {
            dao.requeueInterrupted()
            dao.promotePendingManual(System.currentTimeMillis())
            cleanOrphanPartials()
            // supervisorScope: one task's unexpected failure must not cancel the other downloads.
            supervisorScope {
                while (true) {
                    val config = configs.current()
                    if (config.respectBatterySaver && isPowerSaveMode()) {
                        stopRunning()
                        return@supervisorScope QueueOutcome.BLOCKED_BY_BATTERY_SAVER
                    }
                    if (!isNetworkAllowed(config)) {
                        stopRunning()
                        return@supervisorScope QueueOutcome.WAITING_FOR_NETWORK
                    }

                    val slots = config.maxParallel.coerceIn(1, StorageConfig.MAX_PARALLEL_LIMIT) - running.size
                    if (slots > 0) {
                        dao.nextQueued(slots, running.keys.toList().ifEmpty { listOf(-1L) }).forEach { task ->
                            // Register before starting: an eagerly started job could finish (and run its completion
                            // handler) before being added to the map, leaving a stale entry that blocks draining.
                            val job = launch(start = CoroutineStart.LAZY) { executeGuarded(task.id) }
                            running[task.id] = job
                            job.invokeOnCompletion {
                                running.remove(task.id)
                                wake.trySend(Unit)
                            }
                            job.start()
                        }
                    }

                    // Exit check under the lock so a task enqueued right now is either seen here or reschedules the worker.
                    val drained = stateMutex.withLock {
                        val done = running.isEmpty() && dao.countWithStatus(DownloadStatus.QUEUED.name) == 0
                        if (done) active = false
                        done
                    }
                    if (drained) return@supervisorScope QueueOutcome.DRAINED

                    onUpdate(summary())
                    withTimeoutOrNull(1_500) { wake.receive() }
                }
                @Suppress("UNREACHABLE_CODE") QueueOutcome.DRAINED
            }
        } finally {
            // NonCancellable: if this were skipped, pokeIfActive() would report a dead loop as live forever.
            withContext(NonCancellable) {
                stateMutex.withLock {
                    active = false
                    loopJob = null
                }
            }
            _isRunning.value = false
        }
    }

    private suspend fun stopRunning() {
        running.values.forEach { it.cancel(CancellationException("Constraints not met")) }
        running.values.toList().forEach { it.join() }
    }

    private suspend fun summary(): ActiveSummary {
        val tasks = dao.activeTasks()
        val downloading = tasks.filter { it.status == DownloadStatus.DOWNLOADING.name }
        val totals = downloading.mapNotNull { it.totalBytes }
        return ActiveSummary(
            running = downloading.size,
            queued = tasks.count { it.status == DownloadStatus.QUEUED.name },
            downloadedBytes = downloading.sumOf { it.bytesDownloaded },
            totalBytes = if (totals.size == downloading.size && totals.isNotEmpty()) totals.sum() else null,
            title = downloading.firstOrNull()?.title
        )
    }

    /** Last line of defence: a bug or database error in one task marks that task failed instead of crashing the queue. */
    private suspend fun executeGuarded(taskId: Long) {
        try {
            execute(taskId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) {
                runCatching { dao.setStatus(taskId, DownloadStatus.FAILED.name, e.message ?: "Unexpected error", System.currentTimeMillis()) }
            }
        }
    }

    private suspend fun execute(taskId: Long) {
        val now = System.currentTimeMillis()
        if (dao.transition(taskId, DownloadStatus.QUEUED.name, DownloadStatus.DOWNLOADING.name, null, now) == 0) return
        val task = dao.getTask(taskId) ?: return
        val part = partFile(taskId)
        try {
            val provider = providers.get(task.provider)
            if (provider == null || !provider.supportsDownloads || !provider.isEnabled) {
                fail(task, "This source no longer allows downloads", retryable = false)
                return
            }
            val quality = runCatching { AudioQuality.valueOf(task.quality) }.getOrDefault(AudioQuality.NORMAL)
            val source = provider.resolveDownload(task.providerTrackId, quality)
            if (source == null) {
                fail(task, "This song is no longer available for authorized download", retryable = false)
                return
            }
            if (!UrlValidator.isAllowedHost(source.url, provider.downloadHosts)) {
                fail(task, "Blocked an unexpected download location", retryable = false)
                return
            }

            // A fresh resolver lookup can select a different stream for the same recording.
            if (source.preferRangeRequests && source.expectedBytes != null &&
                task.totalBytes != null && source.expectedBytes != task.totalBytes
            ) {
                part.delete()
            }
            transfer.download(
                source.url, part, provider.downloadHosts, source.expectedBytes,
                preferRangeRequests = source.preferRangeRequests
            ) { p ->
                dao.setProgress(taskId, p.downloadedBytes, p.totalBytes, p.bytesPerSecond, System.currentTimeMillis())
            }

            when (val check = AudioFileValidator.validate(part, source.extension, source.expectedBytes, source.sha1)) {
                is AudioFileValidator.Result.Invalid -> {
                    part.delete()
                    fail(task, check.reason, check.retryable)
                    return
                }
                AudioFileValidator.Result.Valid -> Unit
            }

            val sha256 = AudioFileValidator.sha256(part)
            dao.findPresentBySha(sha256)?.let { existing ->
                part.delete()
                dao.markCompleted(taskId, System.currentTimeMillis())
                history(task, HistoryEvent.DUPLICATE, "Identical to \"${existing.title}\" already downloaded", 0, existing.id)
                return
            }

            val config = configs.current()
            if (writer.freeBytes() - part.length() < config.minFreeBytes / 2) {
                // Keep the partial file; resume when space frees up.
                dao.transition(taskId, DownloadStatus.DOWNLOADING.name, DownloadStatus.PENDING.name, "Waiting for free space on the device", System.currentTimeMillis())
                return
            }

            val tag = if (source.extension == "mp3" && !AudioFileValidator.hasId3v2(part)) {
                Id3Tagger.buildTag(task.title, task.artist, task.album, null, fetchArtwork(task.artworkUrl))
            } else null

            withContext(NonCancellable) {
                // Once the file is being published, finish atomically so DB and storage stay in sync.
                val file = writer.save(
                    source = part, prefix = tag, baseName = "${task.artist} - ${task.title}", extension = source.extension,
                    mimeType = source.mimeType, title = task.title, artist = task.artist, album = task.album, config = config
                )
                val origin = runCatching { DownloadOrigin.valueOf(task.origin) }.getOrDefault(DownloadOrigin.MANUAL)
                try {
                    db.withTransaction {
                        val downloadedId = dao.insertDownloaded(
                    DownloadedSongEntity(
                        taskId = taskId,
                        matchKey = task.matchKey,
                        title = task.title,
                        artist = task.artist,
                        album = task.album,
                        artworkUrl = task.artworkUrl,
                        provider = task.provider,
                        providerTrackId = task.providerTrackId,
                        category = task.category,
                        origin = task.origin,
                        relevance = task.relevance,
                        isManual = origin == DownloadOrigin.MANUAL || task.category == DownloadCategory.MANUAL.name,
                        fileUri = file.uri,
                        displayName = file.displayName,
                        mediaStoreId = file.mediaStoreId,
                        sizeBytes = file.sizeBytes,
                        sha256 = sha256,
                        mimeType = source.mimeType,
                        quality = quality.name,
                        licenseUrl = source.licenseUrl ?: task.licenseUrl,
                        downloadedAt = System.currentTimeMillis()
                    )
                )
                        dao.markCompleted(taskId, System.currentTimeMillis())
                        history(task, HistoryEvent.COMPLETED, file.displayName, file.sizeBytes, downloadedId)
                    }
                } catch (e: Exception) {
                    // Don't leave an untracked file in the user's library if the database write failed.
                    writer.remove(file.uri, trash = false)
                    throw e
                }
                part.delete()
            }
            library.invalidate()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { onInterrupted(taskId, part) }
            throw e
        } catch (e: TransferException) {
            if (!currentCoroutineContext().isActiveSafe()) {
                withContext(NonCancellable) { onInterrupted(taskId, part) }
                throw CancellationException("Interrupted")
            }
            fail(task, e.message ?: "Download failed", e.retryable)
        } catch (e: StorageUnavailableException) {
            fail(task, e.message ?: "Storage unavailable", retryable = false)
        } catch (e: IOException) {
            // OkHttp reports a cancelled call as an IOException; tell that apart from real network errors.
            if (!currentCoroutineContext().isActiveSafe()) {
                withContext(NonCancellable) { onInterrupted(taskId, part) }
                throw CancellationException("Interrupted")
            }
            if (!isNetworkAvailable()) {
                // Losing the network is an interruption, not a failed attempt: requeue and wait for connectivity.
                dao.transition(task.id, DownloadStatus.DOWNLOADING.name, DownloadStatus.QUEUED.name, "Waiting for network", System.currentTimeMillis())
            } else {
                fail(task, "Network error: ${e.message ?: "connection lost"}", retryable = true)
            }
        } catch (e: HttpException) {
            // Provider API errors while resolving the file: rate limits and server errors are temporary.
            val temporary = e.code() == 408 || e.code() == 429 || e.code() in 500..599
            fail(task, "The source is temporarily unavailable (${e.code()})", retryable = temporary, keepPartial = true)
        } catch (e: Exception) {
            fail(task, e.message ?: "Unexpected error", retryable = false)
        }
    }

    private fun kotlin.coroutines.CoroutineContext.isActiveSafe(): Boolean = this[Job]?.isActive != false

    /** Paused tasks keep their partial file; cancelled tasks lose it; system interruptions go back to the queue. */
    private suspend fun onInterrupted(taskId: Long, part: File) {
        when (dao.getTask(taskId)?.status) {
            null, DownloadStatus.CANCELLED.name -> part.delete()
            DownloadStatus.DOWNLOADING.name ->
                dao.transition(taskId, DownloadStatus.DOWNLOADING.name, DownloadStatus.QUEUED.name, null, System.currentTimeMillis())
            else -> Unit // PAUSED: keep the partial file for resume.
        }
    }

    private suspend fun fail(task: DownloadTaskEntity, message: String, retryable: Boolean, keepPartial: Boolean = false) {
        // Attempts measure consecutive failures without progress; a transfer that moved forward starts over.
        val progressed = (dao.getTask(task.id)?.bytesDownloaded ?: 0) > task.bytesDownloaded
        val attempts = if (progressed) 1 else task.attempts + 1
        if (progressed) dao.resetAttempts(task.id)
        dao.incrementAttempts(task.id)
        if (retryable && attempts < MAX_ATTEMPTS) {
            // Exponential backoff while holding the slot keeps a flapping server from being hammered.
            try {
                delay((BACKOFF_BASE_MS shl (attempts - 1)).coerceAtMost(BACKOFF_MAX_MS))
            } catch (e: CancellationException) {
                withContext(NonCancellable) { onInterrupted(task.id, partFile(task.id)) }
                throw e
            }
            dao.transition(task.id, DownloadStatus.DOWNLOADING.name, DownloadStatus.QUEUED.name, "Retrying: $message", System.currentTimeMillis())
        } else {
            dao.transition(task.id, DownloadStatus.DOWNLOADING.name, DownloadStatus.FAILED.name, message, System.currentTimeMillis())
            if (!retryable && !keepPartial) partFile(task.id).delete()
            history(task, HistoryEvent.FAILED, message, task.bytesDownloaded, null)
        }
    }

    private suspend fun history(task: DownloadTaskEntity, event: HistoryEvent, detail: String?, bytes: Long, downloadedId: Long?) {
        dao.insertHistory(
            DownloadHistoryEntity(
                taskId = task.id, downloadedSongId = downloadedId, matchKey = task.matchKey, title = task.title,
                artist = task.artist, provider = task.provider, providerTrackId = task.providerTrackId,
                event = event.name, detail = detail, bytes = bytes, category = task.category,
                timestamp = System.currentTimeMillis()
            )
        )
    }

    private suspend fun fetchArtwork(url: String?): ByteArray? {
        if (!UrlValidator.isSafeHttps(url)) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(Request.Builder().url(url!!).build()).execute().use { r ->
                    val type = r.header("Content-Type").orEmpty()
                    if (!r.isSuccessful || !type.startsWith("image/jpeg")) return@use null
                    r.body?.takeIf { it.contentLength() in 1..MAX_ARTWORK_BYTES }?.bytes()
                }
            }.getOrNull()
        }
    }

    private suspend fun cleanOrphanPartials() {
        val activeIds = dao.activeTasks().map { it.id }.toSet()
        partialDir.listFiles()?.forEach { file ->
            val id = file.nameWithoutExtension.toLongOrNull()
            if (id == null || id !in activeIds) file.delete()
        }
    }

    private fun isPowerSaveMode(): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true

    private fun capabilities(): NetworkCapabilities? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        return cm.getNetworkCapabilities(cm.activeNetwork ?: return null)
    }

    private fun isNetworkAvailable(): Boolean =
        capabilities()?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    fun isNetworkAllowed(config: StorageConfig): Boolean {
        val caps = capabilities() ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return !config.wifiOnly || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        private const val BACKOFF_BASE_MS = 2_000L
        private const val BACKOFF_MAX_MS = 30_000L
        private const val MAX_ARTWORK_BYTES = 800_000L
    }
}
