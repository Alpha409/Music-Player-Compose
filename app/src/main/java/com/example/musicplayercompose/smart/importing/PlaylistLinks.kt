package com.example.musicplayercompose.smart.importing

import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.spotify.SpotifyLink
import com.example.musicplayercompose.smart.spotify.SpotifyLinkParser

enum class PlaylistSource(val label: String) { SPOTIFY("Spotify"), DEEZER("Deezer"), YOUTUBE("YouTube Music") }

/**
 * A playlist link from any supported service. [storageId] is the primary key in `imported_playlists`
 * (column `spotifyId`, kept for schema compatibility): raw id for Spotify, prefixed for the others.
 */
sealed interface PlaylistLink {
    val id: String
    val source: PlaylistSource
    val storageId: String
    val canonicalUrl: String

    data class Spotify(override val id: String) : PlaylistLink {
        override val source = PlaylistSource.SPOTIFY
        override val storageId get() = id
        override val canonicalUrl get() = "https://open.spotify.com/playlist/$id"
    }

    data class Deezer(override val id: String) : PlaylistLink {
        override val source = PlaylistSource.DEEZER
        override val storageId get() = "$DEEZER_PREFIX$id"
        override val canonicalUrl get() = "https://www.deezer.com/playlist/$id"
    }

    data class YouTube(override val id: String) : PlaylistLink {
        override val source = PlaylistSource.YOUTUBE
        override val storageId get() = "$YOUTUBE_PREFIX$id"
        override val canonicalUrl get() = "https://music.youtube.com/playlist?list=$id"
    }

    companion object {
        const val DEEZER_PREFIX = "deezer:"
        const val YOUTUBE_PREFIX = "youtube:"

        fun fromStorageId(storageId: String): PlaylistLink = when {
            storageId.startsWith(DEEZER_PREFIX) -> Deezer(storageId.removePrefix(DEEZER_PREFIX))
            storageId.startsWith(YOUTUBE_PREFIX) -> YouTube(storageId.removePrefix(YOUTUBE_PREFIX))
            else -> Spotify(storageId)
        }
    }
}

/** What a pasted or shared text refers to. */
sealed interface ParsedLink {
    data class Playlist(val link: PlaylistLink) : ParsedLink
    /** spotify.link / link.deezer.com style links: expand by following redirects, then parse again. */
    data class Short(val url: String) : ParsedLink
    data class SpotifyTrack(val id: String) : ParsedLink
    data class YouTubeVideo(val videoId: String) : ParsedLink
    data class Unsupported(val reason: String) : ParsedLink
}

/** Parses Spotify, Deezer and YouTube Music links out of free text (the Share Sheet adds words around them). */
object PlaylistLinkParser {
    private val deezerPlaylist = Regex("https://(?:www\\.)?deezer\\.com/(?:[a-z]{2}(?:-[a-z]{2})?/)?playlist/(\\d{3,20})", RegexOption.IGNORE_CASE)
    private val deezerShort = Regex("https://(?:link\\.deezer\\.com|deezer\\.page\\.link)/[^\\s]+", RegexOption.IGNORE_CASE)
    private val youtubeList = Regex(
        "https://(?:www\\.|m\\.|music\\.)?youtube\\.com/(?:playlist|watch|browse)[^\\s]*?[?&]list=([A-Za-z0-9_-]{2,64})",
        RegexOption.IGNORE_CASE
    )
    private val youtubeBrowse = Regex("https://music\\.youtube\\.com/browse/VL([A-Za-z0-9_-]{10,64})", RegexOption.IGNORE_CASE)
    private val youtuBeList = Regex("https://youtu\\.be/[A-Za-z0-9_-]{11}[^\\s]*?[?&]list=([A-Za-z0-9_-]{2,64})", RegexOption.IGNORE_CASE)
    private val youtubeVideo = Regex(
        "https://(?:(?:www\\.|m\\.|music\\.)?youtube\\.com/(?:watch\\?(?:[^\\s]*&)?v=|shorts/)|youtu\\.be/)([A-Za-z0-9_-]{11})",
        RegexOption.IGNORE_CASE
    )

    fun parse(text: String?): ParsedLink? {
        if (text.isNullOrBlank() || text.length > 10_000) return null
        val input = text.trim()

        youtubeListId(input)?.let { listId ->
            return when {
                listId in setOf("WL", "LL", "LM") -> ParsedLink.Unsupported("That's your private Liked/Watch Later list. Make a public or unlisted playlist and share that instead.")
                listId.startsWith("RD") && !listId.startsWith("RDCLAK") ->
                    ParsedLink.Unsupported("Mixes and radios can't be imported. Save the songs to a playlist and share that.")
                else -> ParsedLink.Playlist(PlaylistLink.YouTube(listId))
            }
        }
        youtubeVideo.find(input)?.let { return ParsedLink.YouTubeVideo(it.groupValues[1]) }

        deezerPlaylist.find(input)?.let { return ParsedLink.Playlist(PlaylistLink.Deezer(it.groupValues[1])) }
        deezerShort.find(input)?.let { if (UrlValidator.isSafeHttps(it.value)) return ParsedLink.Short(it.value) }

        return when (val s = SpotifyLinkParser.parse(input)) {
            is SpotifyLink.Playlist -> ParsedLink.Playlist(PlaylistLink.Spotify(s.id))
            is SpotifyLink.Short -> ParsedLink.Short(s.url)
            is SpotifyLink.Track -> ParsedLink.SpotifyTrack(s.id)
            is SpotifyLink.Album -> ParsedLink.Unsupported("Album links aren't supported yet. Share a playlist link instead.")
            is SpotifyLink.Artist -> ParsedLink.Unsupported("Artist links aren't supported. Share a playlist link instead.")
            null -> null
        }
    }

    private fun youtubeListId(input: String): String? =
        (youtubeBrowse.find(input) ?: youtubeList.find(input) ?: youtuBeList.find(input))?.groupValues?.get(1)

    /** Message shown under the link field; null when the text is an importable playlist (or a short link to one). */
    fun validationError(text: String?): String? {
        if (text.isNullOrBlank()) return "Paste a Spotify, YouTube Music or Deezer playlist link"
        return when (val parsed = parse(text)) {
            is ParsedLink.Playlist, is ParsedLink.Short -> null
            is ParsedLink.SpotifyTrack, is ParsedLink.YouTubeVideo ->
                "That's a song link. Use it in Explore to search for the song, or share a playlist link here."
            is ParsedLink.Unsupported -> parsed.reason
            null -> when {
                text.contains("http://", ignoreCase = true) -> "Only secure (https) links are accepted"
                else -> "Paste a playlist link from Spotify, YouTube Music or Deezer"
            }
        }
    }
}
