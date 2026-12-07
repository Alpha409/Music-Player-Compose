package com.example.musicplayercompose.smart.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.first
import androidx.work.WorkerParameters
import com.example.musicplayercompose.MainActivity
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.storage.StorageConfigRepository
import com.example.musicplayercompose.smart.storage.formatBytes
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Progress notification for background downloads. */
@Singleton
class DownloadNotifier @Inject constructor(@ApplicationContext private val context: Context) {

    private var lastUpdate = 0L

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Music downloads", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Progress of songs downloading to your library"
                    setShowBadge(false)
                }
            )
        }
    }

    /** Throttled: returns null when the last update was too recent. */
    fun foregroundInfoIfDue(summary: ActiveSummary): ForegroundInfo? {
        val now = System.currentTimeMillis()
        if (now - lastUpdate < 2_000) return null
        lastUpdate = now
        return foregroundInfo(summary)
    }

    fun foregroundInfo(summary: ActiveSummary?): ForegroundInfo {
        ensureChannel()
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = when {
            summary == null || summary.running == 0 -> "Preparing downloads"
            summary.running == 1 -> "Downloading \"${summary.title}\""
            else -> "Downloading ${summary.running} songs"
        }
        val text = summary?.let {
            buildString {
                append(formatBytes(it.downloadedBytes))
                it.totalBytes?.let { t -> append(" of ").append(formatBytes(t)) }
                if (it.queued > 0) append(" · ${it.queued} waiting")
            }
        }
        val progress = summary?.totalBytes?.takeIf { it > 0 }?.let { (summary.downloadedBytes * 100 / it).toInt().coerceIn(0, 100) }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .setProgress(100, progress ?: 0, progress == null)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "smart_downloads"
        const val NOTIFICATION_ID = 4201
        const val ACTION_OPEN_DOWNLOADS = "com.example.musicplayercompose.OPEN_DOWNLOADS"
    }
}

/**
 * Runs the download queue under WorkManager, which applies the Wi-Fi/battery constraints and survives Android's
 * background execution limits (SRS 8). Promotes itself to a foreground service when background downloads are on.
 */
@HiltWorker
class DownloadWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val engine: DownloadEngine,
    private val configs: StorageConfigRepository,
    private val notifier: DownloadNotifier
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val config = configs.current()
        val foreground = config.backgroundDownloads
        if (foreground) runCatching { setForeground(notifier.foregroundInfo(null)) }
        val outcome = engine.runQueue { summary ->
            if (foreground) notifier.foregroundInfoIfDue(summary)?.let { info -> runCatching { setForeground(info) } }
        }
        return when (outcome) {
            QueueOutcome.DRAINED -> Result.success()
            QueueOutcome.WAITING_FOR_NETWORK, QueueOutcome.BLOCKED_BY_BATTERY_SAVER -> Result.retry()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = notifier.foregroundInfo(null)
}

@Singleton
class DownloadScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: DownloadEngine,
    private val configs: StorageConfigRepository
) {
    /**
     * Makes sure queued downloads are being processed. A live queue is just woken. Otherwise a worker that is
     * starting up or finishing is never cancelled: new work is chained after it (APPEND_OR_REPLACE), which also
     * guarantees a pass after its final "queue empty" check. Pending (not yet running) work is replaced so it
     * picks up current constraints.
     */
    suspend fun kick() {
        if (engine.pokeIfActive()) return
        val running = runCatching {
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK_NAME).first().any { it.state == WorkInfo.State.RUNNING }
        }.getOrDefault(false)
        enqueue(configs.current(), if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE)
    }

    /** Re-applies constraints after the user changes network/battery preferences (restarts transfers; they resume). */
    suspend fun reschedule() {
        enqueue(configs.current(), ExistingWorkPolicy.REPLACE)
    }

    fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    private fun enqueue(config: StorageConfig, policy: ExistingWorkPolicy) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (config.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(config.respectBatterySaver)
            .build()
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            // Linear: after battery saver or a network flap the queue retries every minute or two, not hours later.
            .setBackoffCriteria(BackoffPolicy.LINEAR, 60, TimeUnit.SECONDS)
            .addTag(WORK_NAME)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request)
    }

    companion object {
        const val WORK_NAME = "smart-download-queue"
    }
}
