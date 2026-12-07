package com.example.musicplayercompose.smart.storage

import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.CleanupMode
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.core.StorageDestination
import com.example.musicplayercompose.smart.data.StorageConfigDao
import com.example.musicplayercompose.smart.data.StorageConfigurationEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StorageConfigRepository @Inject constructor(private val dao: StorageConfigDao) {

    val config: Flow<StorageConfig> = dao.observe().map { it?.toDomain() ?: StorageConfig() }.distinctUntilChanged()

    private val _changes = MutableSharedFlow<Pair<StorageConfig, StorageConfig>>(extraBufferCapacity = 4)
    /** (old, new) after every successful update; used to reschedule work when constraints change. */
    val changes: SharedFlow<Pair<StorageConfig, StorageConfig>> = _changes.asSharedFlow()

    private val mutex = Mutex()

    suspend fun current(): StorageConfig = dao.get()?.toDomain() ?: StorageConfig()

    suspend fun update(transform: (StorageConfig) -> StorageConfig): StorageConfig = mutex.withLock {
        val old = current()
        val new = transform(old).sanitized()
        dao.upsert(new.toEntity())
        _changes.tryEmit(old to new)
        new
    }
}

/** Clamps values to sane ranges so a bad UI value can't break planning. */
fun StorageConfig.sanitized(): StorageConfig {
    val max = maxStorageBytes.coerceIn(100 * StorageConfig.MB, 2_000 * StorageConfig.GB)
    return copy(
        maxStorageBytes = max,
        discoveryQuotaBytes = discoveryQuotaBytes.coerceIn(0, max),
        playlistQuotaBytes = playlistQuotaBytes.coerceIn(0, max),
        newReleaseQuotaBytes = newReleaseQuotaBytes.coerceIn(0, max),
        minFreeBytes = minFreeBytes.coerceIn(100 * StorageConfig.MB, 50 * StorageConfig.GB),
        maxSongs = maxSongs.coerceIn(10, 20_000),
        maxParallel = maxParallel.coerceIn(1, StorageConfig.MAX_PARALLEL_LIMIT),
        customTreeUri = if (destination == StorageDestination.CUSTOM_FOLDER) customTreeUri else null,
        destination = if (destination == StorageDestination.CUSTOM_FOLDER && customTreeUri == null) StorageDestination.MUSIC_FOLDER else destination,
        priorityOrder = (priorityOrder + DownloadOrigin.entries).distinct()
    )
}

private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
    name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: fallback

fun StorageConfigurationEntity.toDomain(): StorageConfig {
    val d = StorageConfig()
    return StorageConfig(
        maxStorageBytes = maxStorageBytes,
        discoveryQuotaBytes = discoveryQuotaBytes,
        playlistQuotaBytes = playlistQuotaBytes,
        newReleaseQuotaBytes = newReleaseQuotaBytes,
        minFreeBytes = minFreeBytes,
        maxSongs = maxSongs,
        destination = enumOr(destination, d.destination),
        customTreeUri = customTreeUri,
        quality = enumOr(quality, AudioQuality.NORMAL),
        autoDownloads = autoDownloads,
        wifiOnly = wifiOnly,
        maxParallel = maxParallel,
        backgroundDownloads = backgroundDownloads,
        respectBatterySaver = respectBatterySaver,
        cleanupMode = enumOr(cleanupMode, CleanupMode.MANUAL),
        allowProtectedCleanup = allowProtectedCleanup,
        priorityOrder = priorityOrder.split(',').mapNotNull { n -> runCatching { DownloadOrigin.valueOf(n.trim()) }.getOrNull() }
            .ifEmpty { DownloadOrigin.DEFAULT_ORDER }
    ).sanitized()
}

fun StorageConfig.toEntity(now: Long = System.currentTimeMillis()) = StorageConfigurationEntity(
    maxStorageBytes = maxStorageBytes,
    discoveryQuotaBytes = discoveryQuotaBytes,
    playlistQuotaBytes = playlistQuotaBytes,
    newReleaseQuotaBytes = newReleaseQuotaBytes,
    minFreeBytes = minFreeBytes,
    maxSongs = maxSongs,
    destination = destination.name,
    customTreeUri = customTreeUri,
    quality = quality.name,
    autoDownloads = autoDownloads,
    wifiOnly = wifiOnly,
    maxParallel = maxParallel,
    backgroundDownloads = backgroundDownloads,
    respectBatterySaver = respectBatterySaver,
    cleanupMode = cleanupMode.name,
    allowProtectedCleanup = allowProtectedCleanup,
    priorityOrder = priorityOrder.joinToString(",") { it.name },
    updatedAt = now
)
