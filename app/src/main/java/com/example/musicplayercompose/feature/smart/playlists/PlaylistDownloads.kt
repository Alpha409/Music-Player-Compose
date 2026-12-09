package com.example.musicplayercompose.feature.smart.playlists

import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.data.PlaylistTrackEntity
import com.example.musicplayercompose.smart.data.splitList
import com.example.musicplayercompose.smart.di.ApplicationScope
import com.example.musicplayercompose.smart.discovery.AvailabilityChecker
import com.example.musicplayercompose.smart.download.DownloadRepository
import com.example.musicplayercompose.smart.download.EnqueueResult
import com.example.musicplayercompose.smart.importing.PlaylistImportRepository
import com.example.musicplayercompose.smart.importing.PlaylistLink
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PlaylistDownloads @Inject constructor(
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val playlists: PlaylistImportRepository,
    private val availability: AvailabilityChecker,
    private val downloads: DownloadRepository,
    private val library: LocalLibraryIndex,
    private val providers: ProviderRegistry
) {
    private class Run {
        val checking = MutableStateFlow(false)
        val summary = MutableStateFlow<String?>(null)
    }

    private val runs = ConcurrentHashMap<String, Run>()
    private val scanning = MutableStateFlow<Set<String>>(emptySet())

    val transferStatuses = combine(downloads.tasks, downloads.downloaded) { tasks, saved ->
        val savedKeys = saved.map { it.song.matchKey }.toSet()
        buildMap {
            // The queue orders active transfers before failures for the same recording.
            for (task in tasks) {
                if (task.matchKey in savedKeys) continue
                val status = DownloadStatus.entries.firstOrNull { it.name == task.status } ?: continue
                if (status.isActive || status == DownloadStatus.FAILED) putIfAbsent(task.matchKey, status)
            }
        }
    }.distinctUntilChanged()

    val playlistStatuses = combine(
        playlists.trackKeys, playlists.downloadedPlaylists, transferStatuses, scanning
    ) { trackKeys, saved, transfers, checking ->
        val downloadedCounts = saved.associate { it.id to it.songCount }
        trackKeys.groupBy { it.playlistId }.mapValues { (id, tracks) ->
            val statuses = tracks.mapNotNull { transfers[it.matchKey] }
            playlistProgressLabel(downloadedCounts[id] ?: 0, statuses, id in checking)
        }
    }.distinctUntilChanged()


    private fun runFor(id: String): Run = runs.computeIfAbsent(id) { Run() }

    fun checking(id: String) = runFor(id).checking.asStateFlow()
    fun summary(id: String) = runFor(id).summary.asStateFlow()

    suspend fun findDownload(id: String, entry: PlaylistTrackEntity, fromYouTube: Boolean): OnlineTrack? {
        val artist = splitList(entry.artists).firstOrNull() ?: entry.artists

        suspend fun findAvailable(): OnlineTrack? =
            availability.cached(
                entry.availProvider, entry.availTrackId, entry.title, artist,
                entry.album, entry.artworkUrl, entry.durationMs
            ) ?: availability.check(entry.title, artist, entry.durationMs)

        if (!fromYouTube) return findAvailable()
        val match = try {
            val videoId = entry.spotifyTrackId
            val exactVideo = if (PlaylistLink.fromStorageId(id) is PlaylistLink.YouTube && videoId != null) {
                providers.youtubeVideo(videoId, entry.title, artist, entry.durationMs)
            } else null
            exactVideo ?: providers.findYouTubeAudio(entry.title, artist, entry.durationMs)
        } catch (e: java.io.IOException) {
            return findAvailable() ?: throw e
        } catch (e: retrofit2.HttpException) {
            return findAvailable() ?: throw e
        }
        return match?.copy(
            title = entry.title, artist = artist.ifBlank { match.artist }, album = entry.album,
            artworkUrl = entry.artworkUrl ?: match.artworkUrl
        ) ?: findAvailable()
    }

    /** Searches and queues missing playlist tracks in order as user-requested downloads. */
    fun start(id: String, fromYouTube: Boolean) {
        val run = runFor(id)
        if (!run.checking.compareAndSet(false, true)) return
        run.summary.value = null
        scanning.update { it + id }
        applicationScope.launch {
            var queued = 0
            var unavailable = 0
            var alreadyAvailable = 0
            var rejected = 0
            var lookupFailures = 0
            var stoppedReason: String? = null
            try {
                val snapshot = library.snapshot()
                val targets = playlists.tracks(id).first().filterNot { snapshot.contains(it.matchKey) }
                    .distinctBy { it.matchKey }
                for (entry in targets) {
                    val track = try {
                        findDownload(id, entry, fromYouTube)
                    } catch (_: java.io.IOException) {
                        lookupFailures++
                        continue
                    } catch (_: retrofit2.HttpException) {
                        lookupFailures++
                        continue
                    }
                    if (track == null) {
                        unavailable++
                        continue
                    }
                    val result = downloads.enqueue(
                        track,
                        DownloadCategory.MANUAL, DownloadOrigin.MANUAL, 1.0, sourcePlaylistId = id
                    )
                    when (result) {
                        is EnqueueResult.Queued -> queued++
                        EnqueueResult.AlreadyInLibrary, EnqueueResult.AlreadyQueued -> alreadyAvailable++
                        is EnqueueResult.NotAllowed -> rejected++
                        is EnqueueResult.NoSpace -> {
                            stoppedReason = result.reason
                            break
                        }
                    }
                }
            } catch (e: CancellationException) {
                scanning.update { it - id }
                run.checking.value = false
                throw e
            } catch (e: Exception) {
                stoppedReason = "Couldn't finish checking the playlist"
            }
            run.summary.value = buildList {
                if (unavailable > 0) add("No downloadable copy found for $unavailable songs.")
                if (alreadyAvailable > 0) add("$alreadyAvailable songs already in your library or queue.")
                if (lookupFailures > 0) add("Download lookup failed for $lookupFailures songs. Try again when the source is reachable.")
                if (rejected > 0) add("$rejected songs could not be queued from their source.")
                stoppedReason?.let(::add)
                if (isEmpty() && queued == 0) add("All songs are already in your library.")
            }.takeIf { it.isNotEmpty() }?.joinToString(" ")
            scanning.update { it - id }
            run.checking.value = false
        }
    }
}

internal fun playlistProgressLabel(
    downloaded: Int,
    statuses: Collection<DownloadStatus>,
    checking: Boolean
): String? = buildList {
    if (checking) add("Finding sources…")
    for (status in listOf(
        DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED, DownloadStatus.PAUSED,
        DownloadStatus.PENDING, DownloadStatus.FAILED
    )) {
        val count = statuses.count { it == status }
        if (count > 0) add("$count ${status.label.lowercase()}")
    }
    if (downloaded > 0) add("$downloaded downloaded")
}.takeIf { it.isNotEmpty() }?.joinToString(" · ")
