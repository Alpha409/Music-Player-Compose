package com.example.musicplayercompose.smart.work

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.musicplayercompose.smart.discovery.ArtistEnricher
import com.example.musicplayercompose.smart.discovery.DiscoveryEngine
import com.example.musicplayercompose.smart.discovery.DiscoveryOutcome
import com.example.musicplayercompose.smart.storage.SmartDownloadManager
import com.example.musicplayercompose.smart.storage.StorageManager
import com.example.musicplayercompose.smart.taste.TasteRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Schedules the Smart Music pipeline: taste recompute → genre enrichment → discovery refresh → automatic
 * downloads → automatic cleanup. Runs on demand (after imports/edits, debounced) and every 12 hours.
 */
@Singleton
class SmartWorkScheduler @Inject constructor(@ApplicationContext private val context: Context) {

    private val workManager get() = WorkManager.getInstance(context)

    val isRefreshing: Flow<Boolean> = workManager.getWorkInfosForUniqueWorkFlow(REFRESH_WORK)
        .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }

    /** Debounced refresh: repeated calls within [delaySeconds] collapse into one run. */
    fun refreshSoon(reason: String, delaySeconds: Long = 15) {
        Log.d(TAG, "refresh scheduled: $reason")
        enqueue(delaySeconds, forceDiscovery = true)
    }

    fun refreshNow() = enqueue(0, forceDiscovery = true)

    fun ensurePeriodic() {
        val request = PeriodicWorkRequestBuilder<SmartRefreshWorker>(12, TimeUnit.HOURS, 2, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
            .setInputData(workDataOf(KEY_FORCE to false))
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun enqueue(delaySeconds: Long, forceDiscovery: Boolean) {
        val request = OneTimeWorkRequestBuilder<SmartRefreshWorker>()
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(KEY_FORCE to forceDiscovery))
            .build()
        workManager.enqueueUniqueWork(REFRESH_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    companion object {
        const val REFRESH_WORK = "smart-refresh"
        const val PERIODIC_WORK = "smart-periodic"
        const val KEY_FORCE = "force"
        private const val TAG = "SmartMusic"
    }
}

@HiltWorker
class SmartRefreshWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val taste: TasteRepository,
    private val enricher: ArtistEnricher,
    private val discovery: DiscoveryEngine,
    private val autoDownloads: SmartDownloadManager,
    private val storage: StorageManager,
    private val discoveryPrefs: DiscoveryFreshness
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val force = inputData.getBoolean(SmartWorkScheduler.KEY_FORCE, false)
        runCatching { storage.reconcile() }

        var profile = taste.recompute()
        if (!profile.isEmpty && runCatching { enricher.enrich(profile) }.getOrDefault(0) > 0) {
            profile = taste.recompute()
        }

        if (force || discoveryPrefs.isStale()) {
            when (val outcome = runCatching { discovery.refresh() }.getOrElse { DiscoveryOutcome.Failed(it.message ?: "error") }) {
                is DiscoveryOutcome.Refreshed -> discoveryPrefs.markRefreshed()
                DiscoveryOutcome.NoProfile -> Unit
                is DiscoveryOutcome.Failed -> Log.w("SmartMusic", "discovery failed: ${outcome.message}")
            }
        }

        runCatching { storage.runAutomaticCleanup() }
        runCatching { autoDownloads.run() }
        return Result.success()
    }
}

/** Remembers when discovery last succeeded so the periodic job only refreshes once a day. */
@Singleton
class DiscoveryFreshness @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs get() = context.getSharedPreferences("smart_discovery", Context.MODE_PRIVATE)

    fun isStale(): Boolean = System.currentTimeMillis() - prefs.getLong(KEY, 0) > STALE_MS

    fun markRefreshed() {
        prefs.edit().putLong(KEY, System.currentTimeMillis()).apply()
    }

    fun lastRefreshed(): Long = prefs.getLong(KEY, 0)

    private companion object {
        const val KEY = "last_refresh"
        const val STALE_MS = 20 * 60 * 60 * 1000L
    }
}
