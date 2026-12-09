package com.example.musicplayercompose.smart.providers

import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.DownloadSource
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.importing.YouTubePlaylistImporter
import com.example.musicplayercompose.smart.youtube.YouTubeClient
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class YouTubeAudioProvider @Inject constructor(private val youtube: YouTubeClient) : MusicProvider {
    override val id = "youtube_audio"
    override val displayName = "YouTube"
    override val supportsDownloads = true
    override val downloadHosts = setOf("googlevideo.com")

    fun video(videoId: String, title: String, artist: String?, durationMs: Long?): OnlineTrack? {
        if (!VIDEO_ID.matches(videoId)) return null
        return OnlineTrack(
            provider = id, providerName = displayName, trackId = videoId, title = title,
            artist = artist.orEmpty(), durationMs = durationMs,
            pageUrl = "https://www.youtube.com/watch?v=$videoId",
            downloadable = true, qualities = listOf(AudioQuality.ORIGINAL)
        )
    }

    override suspend fun search(query: SearchQuery, limit: Int): List<OnlineTrack> {
        if (query.text.isBlank()) return emptyList()
        return youtube.search(query.text.take(300), limit).asSequence()
            .filter { it.title.isNotBlank() }
            .mapNotNull { track ->
                val (artist, title) = splitYouTubeSearchTitle(track.title, track.artist, query)
                video(track.id, YouTubePlaylistImporter.cleanVideoTitle(title), artist, track.durationMs)
            }.take(limit).toList()
    }

    override suspend fun resolveDownload(trackId: String, quality: AudioQuality): DownloadSource? {
        if (!VIDEO_ID.matches(trackId)) return null
        val file = youtube.audio(trackId) ?: return null
        if (!UrlValidator.isAllowedHost(file.url, downloadHosts)) return null
        val mime = when (file.extension) {
            "m4a" -> "audio/mp4"
            "webm" -> "audio/webm"
            else -> return null
        }
        return DownloadSource(
            file.url, mime, file.extension, AudioQuality.ORIGINAL,
            expectedBytes = file.size, preferRangeRequests = true
        )
    }

    private companion object {
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}

internal fun splitYouTubeSearchTitle(rawTitle: String, channel: String?, query: SearchQuery): Pair<String?, String> {
    val (first, rest) = YouTubePlaylistImporter.splitTitle(rawTitle, channel)
    val title = query.title
    val artist = query.artist
    if (title != null && artist != null && TextNormalizer.title(first) == TextNormalizer.title(title)) {
        val artistKey = TextNormalizer.basic(artist)
        val credit = TextNormalizer.basic(rest)
        if (artistKey.isNotEmpty() && (credit == artistKey || credit.startsWith("$artistKey "))) {
            return artist to title
        }
    }
    return first to rest
}
