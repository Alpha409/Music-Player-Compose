package com.example.musicplayercompose.smart.providers

import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.DownloadSource
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchQuery

/**
 * Common contract for every online music source (SRS 12.3). Finding a song and being allowed to download it
 * are different things: metadata providers (Deezer, iTunes) only search and preview, and only providers whose
 * catalogue is explicitly licensed for download set [supportsDownloads] and implement [resolveDownload].
 * Nothing here extracts streams, bypasses DRM, or touches Spotify/YouTube audio.
 *
 * To add a new legal source: implement this interface and bind it `@IntoSet` in `ProviderModule`.
 */
interface MusicProvider {
    val id: String
    val displayName: String

    /** True only for catalogues whose licence permits downloading (e.g. Creative Commons, public domain). */
    val supportsDownloads: Boolean

    /** Consulted after the primary providers miss during automatic track matching. */
    val isFallbackDownloadSource: Boolean get() = false

    /** False when the provider needs configuration (such as an API client id) that is missing. */
    val isEnabled: Boolean get() = true

    /** Host suffixes that this provider's download URLs, including redirects, are allowed to use. */
    val downloadHosts: Set<String> get() = emptySet()

    suspend fun search(query: SearchQuery, limit: Int = 20): List<OnlineTrack>

    /**
     * Resolves an authorised file for [trackId] at (or nearest to) [quality]. Returns null when the provider
     * does not permit downloading this specific track.
     */
    suspend fun resolveDownload(trackId: String, quality: AudioQuality): DownloadSource? = null

    /** Downloadable tracks for genre/mood tags; feeds the "Free to download for you" shelf. */
    suspend fun byTags(tags: List<String>, limit: Int): List<OnlineTrack> = emptyList()
}

/** Readable Creative Commons / public domain label from a licence URL. */
fun licenseLabel(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val lower = url.lowercase()
    if ("publicdomain/zero" in lower) return "CC0 (public domain)"
    if ("publicdomain" in lower) return "Public domain"
    val match = Regex("licenses/([a-z-]+)/([0-9.]+)").find(lower) ?: return if ("creativecommons" in lower) "Creative Commons" else null
    return "CC ${match.groupValues[1].uppercase()} ${match.groupValues[2]}"
}

/** Only licences that let anyone copy the work count as download authorisation. */
fun isDownloadLicense(url: String?): Boolean {
    val lower = url?.lowercase() ?: return false
    return "creativecommons.org/licenses/" in lower || "creativecommons.org/publicdomain/" in lower ||
        "publicdomain" in lower
}
