package com.example.musicplayercompose.smart.spotify

import com.example.musicplayercompose.smart.core.UrlValidator

sealed interface SpotifyLink {
    val id: String

    data class Playlist(override val id: String) : SpotifyLink
    data class Track(override val id: String) : SpotifyLink
    data class Album(override val id: String) : SpotifyLink
    data class Artist(override val id: String) : SpotifyLink

    /** spotify.link / spoti.fi short links: must be expanded (following redirects) before use. */
    data class Short(val url: String) : SpotifyLink {
        override val id: String get() = url
    }

    val canonicalUrl: String
        get() = when (this) {
            is Playlist -> "https://open.spotify.com/playlist/$id"
            is Track -> "https://open.spotify.com/track/$id"
            is Album -> "https://open.spotify.com/album/$id"
            is Artist -> "https://open.spotify.com/artist/$id"
            is Short -> url
        }
}

/**
 * Extracts a Spotify link from free text — the Share Sheet usually sends "Check out this playlist… https://…".
 * Accepts open.spotify.com URLs (with optional intl-xx/ segment and query string), spotify: URIs and short links.
 */
object SpotifyLinkParser {
    private val base62Id = Regex("^[A-Za-z0-9]{22}$")
    private val webLink = Regex(
        "https://open\\.spotify\\.com/(?:intl-[a-z]{2}(?:-[A-Za-z]{2})?/)?(?:embed/)?(playlist|track|album|artist)/([A-Za-z0-9]{22})(?:[/?#][^\\s]*)?",
        RegexOption.IGNORE_CASE
    )
    private val uriLink = Regex("spotify:(playlist|track|album|artist):([A-Za-z0-9]{22})", RegexOption.IGNORE_CASE)
    private val userPlaylistUri = Regex("spotify:user:[^:\\s]+:playlist:([A-Za-z0-9]{22})", RegexOption.IGNORE_CASE)
    private val shortLink = Regex("https://(?:spotify\\.link|spoti\\.fi)/[A-Za-z0-9_-]+", RegexOption.IGNORE_CASE)
    private val anyUrl = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    fun parse(text: String?): SpotifyLink? {
        if (text.isNullOrBlank() || text.length > 10_000) return null
        val input = text.trim()

        webLink.find(input)?.let { m ->
            val url = m.value
            if (!UrlValidator.isAllowedHost(url, listOf("open.spotify.com"))) return null
            return build(m.groupValues[1], m.groupValues[2])
        }
        userPlaylistUri.find(input)?.let { return SpotifyLink.Playlist(it.groupValues[1]) }
        uriLink.find(input)?.let { return build(it.groupValues[1], it.groupValues[2]) }
        shortLink.find(input)?.let { m -> if (UrlValidator.isSafeHttps(m.value)) return SpotifyLink.Short(m.value) }
        // A bare 22-char id pasted on its own is treated as a playlist id.
        if (base62Id.matches(input)) return SpotifyLink.Playlist(input)
        return null
    }

    /** Explains what is wrong with input that is not a usable playlist link (shown under the URL field). */
    fun validationError(text: String?): String? {
        if (text.isNullOrBlank()) return "Paste a Spotify playlist link"
        return when (parse(text)) {
            is SpotifyLink.Playlist, is SpotifyLink.Short -> null
            is SpotifyLink.Track -> "That's a song link. Use it in Explore to search for the song, or share a playlist link here."
            is SpotifyLink.Album -> "Album links aren't supported yet. Share a playlist link instead."
            is SpotifyLink.Artist -> "Artist links aren't supported. Share a playlist link instead."
            null -> when {
                text.contains("http://", ignoreCase = true) && text.contains("spotify", ignoreCase = true) ->
                    "Only secure (https) links are accepted"
                !text.contains("spotify", ignoreCase = true) && anyUrl.containsMatchIn(text) ->
                    "Only Spotify playlist links can be imported"
                else -> "This doesn't look like a Spotify playlist link"
            }
        }
    }

    private fun build(type: String, id: String): SpotifyLink? {
        if (!base62Id.matches(id)) return null
        return when (type.lowercase()) {
            "playlist" -> SpotifyLink.Playlist(id)
            "track" -> SpotifyLink.Track(id)
            "album" -> SpotifyLink.Album(id)
            "artist" -> SpotifyLink.Artist(id)
            else -> null
        }
    }
}
