package com.example.musicplayercompose.smart.providers

import com.example.musicplayercompose.BuildConfig
import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.DownloadSource
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.network.parseYear
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Jamendo: independent artists publishing under Creative Commons. Only tracks flagged
 * `audiodownload_allowed` are offered for download. Needs `jamendo.clientId` in local.properties.
 */
@Singleton
class JamendoProvider @Inject constructor(private val api: JamendoApi) : MusicProvider {

    private val clientId: String = BuildConfig.JAMENDO_CLIENT_ID

    override val id = ID
    override val displayName = "Jamendo"
    override val supportsDownloads = true
    override val isEnabled: Boolean get() = clientId.isNotBlank()
    override val downloadHosts = setOf("jamendo.com")

    override suspend fun search(query: SearchQuery, limit: Int): List<OnlineTrack> {
        if (!isEnabled || query.text.isBlank()) return emptyList()
        val response = when {
            query.isStructured -> api.tracks(clientId, limit = limit, nameSearch = query.title, search = query.artist)
            query.field == SearchField.TITLE -> api.tracks(clientId, limit = limit, nameSearch = query.text)
            query.field == SearchField.ALBUM -> api.tracks(clientId, limit = limit, albumName = query.text)
            query.field == SearchField.ARTIST -> api.tracks(clientId, limit = limit, search = query.text, order = "popularity_total")
            else -> api.tracks(clientId, limit = limit, search = query.text)
        }
        return response.checked().map { it.toOnlineTrack() }
    }

    override suspend fun byTags(tags: List<String>, limit: Int): List<OnlineTrack> {
        if (!isEnabled || tags.isEmpty()) return emptyList()
        val fuzzy = tags.take(4).joinToString("+") { it.lowercase().replace(' ', '_') }
        return api.tracks(clientId, limit = limit, fuzzyTags = fuzzy, order = "popularity_month").checked().map { it.toOnlineTrack() }
    }

    override suspend fun resolveDownload(trackId: String, quality: AudioQuality): DownloadSource? {
        if (!isEnabled) return null
        val format = when (quality) {
            AudioQuality.LOW -> "mp31"
            AudioQuality.NORMAL, AudioQuality.HIGH -> "mp32"
            AudioQuality.ORIGINAL -> "flac"
        }
        val track = api.tracks(clientId, limit = 1, id = trackId, audioDownloadFormat = format).checked().firstOrNull() ?: return null
        if (!track.audioDownloadAllowed) return null
        val url = track.audioDownload?.takeIf { UrlValidator.isAllowedHost(it, downloadHosts) } ?: return null
        val flac = format == "flac"
        // Jamendo publishes no exact size or checksum; the transfer's Content-Length is used for validation.
        return DownloadSource(
            url = url,
            mimeType = if (flac) "audio/flac" else "audio/mpeg",
            extension = if (flac) "flac" else "mp3",
            quality = quality,
            expectedBytes = null,
            licenseUrl = track.licenseUrl
        )
    }

    private fun JamendoResponse.checked(): List<JamendoTrack> {
        if (headers.status.isNotEmpty() && headers.status != "success") {
            throw ProviderException("Jamendo: ${headers.errorMessage ?: headers.status}")
        }
        return results
    }

    private fun JamendoTrack.toOnlineTrack(): OnlineTrack {
        val downloadable = audioDownloadAllowed && isDownloadLicense(licenseUrl)
        return OnlineTrack(
            provider = ID,
            providerName = displayName,
            trackId = id,
            title = name,
            artist = artistName,
            album = albumName,
            artworkUrl = (albumImage ?: image)?.takeIf(UrlValidator::isSafeHttps),
            durationMs = duration.takeIf { it > 0 }?.times(1000L),
            previewUrl = audio?.takeIf(UrlValidator::isSafeHttps),
            pageUrl = shareUrl,
            genres = musicInfo?.tags?.genres.orEmpty(),
            releaseYear = parseYear(releaseDate),
            popularity = stats?.listened?.let { listened -> (kotlin.math.log10(listened + 1.0) / 6.0 * 100).toInt().coerceIn(0, 100) },
            downloadable = downloadable,
            qualities = if (downloadable) listOf(AudioQuality.LOW, AudioQuality.NORMAL, AudioQuality.ORIGINAL) else emptyList(),
            licenseName = licenseLabel(licenseUrl),
            licenseUrl = licenseUrl,
            estimatedBytes = duration.takeIf { it > 0 }?.let { it.toLong() * 192 * 1000 / 8 }
        )
    }

    companion object {
        const val ID = "jamendo"
    }
}

class ProviderException(message: String) : Exception(message)
