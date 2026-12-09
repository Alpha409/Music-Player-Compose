package com.example.musicplayercompose.smart.importing

import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.discovery.DeezerApi
import com.example.musicplayercompose.smart.network.RateLimiter
import com.example.musicplayercompose.smart.network.SmartJson
import com.example.musicplayercompose.smart.network.parseDurationMs
import com.example.musicplayercompose.smart.network.rankToPopularity
import com.example.musicplayercompose.smart.youtube.YouTubeClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.math.log10

data class FetchedTrack(
    val sourceTrackId: String?,
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val releaseYear: Int? = null,
    val durationMs: Long = 0,
    val popularity: Int? = null,
    val isrc: String? = null,
    val artworkUrl: String? = null,
    val genres: List<String> = emptyList()
)

data class FetchedPlaylist(
    val name: String,
    val description: String? = null,
    val owner: String? = null,
    val imageUrl: String? = null,
    /** Changes when the playlist changes; null when the source has no such marker. */
    val snapshot: String? = null,
    val tracks: List<FetchedTrack>,
    /** False when the source only exposed the first part of a long playlist. */
    val complete: Boolean = true
)

/** The source answered but the playlist can't be read (private, deleted, page format changed…). */
class PlaylistUnavailableException(message: String) : IOException(message)

/** Browser-like headers for public web pages that serve different markup to unknown clients. */
internal const val BROWSER_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

internal suspend fun OkHttpClient.fetchPage(url: String, extraHeaders: Map<String, String> = emptyMap()): String =
    withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url)
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9")
            .apply { extraHeaders.forEach { (k, v) -> header(k, v) } }
            .build()
        newCall(request).execute().use { r ->
            if (r.code == 404) throw PlaylistUnavailableException("Playlist not found. It may be private or deleted.")
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body?.string() ?: throw IOException("Empty page")
        }
    }

private fun JsonElement?.str(key: String): String? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
private fun JsonElement?.arr(key: String): JsonArray? = (this as? JsonObject)?.get(key) as? JsonArray

/**
 * Spotify playlists without an account: the public embed player page (what websites use to show a playlist)
 * carries the first 100 tracks with title, artists and duration. Unofficial, so it can break if Spotify changes
 * the page.
 */
@Singleton
class SpotifyEmbedImporter @Inject constructor(private val client: OkHttpClient) {

    suspend fun fetch(id: String): FetchedPlaylist = parse(client.fetchPage("https://open.spotify.com/embed/playlist/$id"))

    suspend fun fetchTrack(id: String): TrackLookup? {
        val track = entity(client.fetchPage("https://open.spotify.com/embed/track/$id"))
        val title = (track.str("name") ?: track.str("title"))?.takeIf { it.isNotBlank() } ?: return null
        val artist = track.arr("artists").orEmpty().mapNotNull { it.str("name") }
            .joinToString(", ").ifBlank { track.str("subtitle").orEmpty() }
        val duration = (track.str("durationMs") ?: track.str("duration"))?.toLongOrNull()
        return TrackLookup(title, artist.ifBlank { null }, track.obj("album").str("name"), duration)
    }

    companion object {
        const val MAX_TRACKS = 100
        private val nextData = Regex("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)

        private fun entity(html: String): JsonObject? =
            nextData.find(html)?.groupValues?.get(1)?.let { json ->
                SmartJson.parseToJsonElement(json)
                    .obj("props").obj("pageProps").obj("state").obj("data").obj("entity")
            }

        fun parse(html: String): FetchedPlaylist {
            val entity = entity(html)
                ?: throw PlaylistUnavailableException("Couldn't read this Spotify playlist. It may be private.")
            val cover = entity.obj("coverArt").arr("sources")?.firstOrNull().str("url")
            val tracks = entity.arr("trackList").orEmpty().mapNotNull { t ->
                if (t.str("entityType")?.let { it != "track" } == true) return@mapNotNull null
                val title = t.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                // "Artist A, Artist B" — separated by comma + non-breaking space.
                val artists = t.str("subtitle").orEmpty().split(',').map { it.replace(' ', ' ').trim() }.filter { it.isNotEmpty() }
                FetchedTrack(
                    sourceTrackId = t.str("uri")?.substringAfterLast(':'),
                    title = title,
                    artists = artists,
                    durationMs = ((t as? JsonObject)?.get("duration") as? JsonPrimitive)?.longOrNull ?: 0
                )
            }
            return FetchedPlaylist(
                name = entity.str("name") ?: entity.str("title") ?: "Spotify playlist",
                owner = entity.str("subtitle"),
                imageUrl = cover?.takeIf(UrlValidator::isSafeHttps),
                tracks = tracks,
                complete = tracks.size < MAX_TRACKS
            )
        }
    }
}

/** Deezer public playlists through the official, key-less API, paged 100 tracks at a time. */
@Singleton
class DeezerPlaylistImporter @Inject constructor(
    private val api: DeezerApi,
    @Named("deezer") private val limiter: RateLimiter
) {
    suspend fun fetch(id: String): FetchedPlaylist {
        val playlistId = id.toLongOrNull() ?: throw PlaylistUnavailableException("Invalid Deezer playlist link")
        val meta = limiter.run { api.playlist(playlistId) }
        if (meta.error != null || meta.id == 0L) throw PlaylistUnavailableException("Deezer playlist not found. It may be private or deleted.")
        val tracks = ArrayList<FetchedTrack>()
        var index = 0
        while (index < MAX_TRACKS) {
            val page = limiter.run { api.playlistTracks(playlistId, index, PAGE) }
            if (page.error != null) break
            page.data.forEach { t ->
                tracks += FetchedTrack(
                    sourceTrackId = t.id.toString(),
                    title = t.title,
                    artists = listOfNotNull(t.artist?.name?.takeIf { it.isNotBlank() }),
                    album = t.album?.title,
                    durationMs = t.duration * 1000L,
                    popularity = rankToPopularity(t.rank),
                    artworkUrl = t.album?.coverMedium?.takeIf(UrlValidator::isSafeHttps)
                )
            }
            if (page.data.size < PAGE || page.next == null) break
            index += PAGE
        }
        return FetchedPlaylist(
            name = meta.title.ifBlank { "Deezer playlist" },
            description = meta.description?.takeIf { it.isNotBlank() },
            owner = meta.creator?.name,
            imageUrl = meta.pictureMedium?.takeIf(UrlValidator::isSafeHttps),
            snapshot = meta.checksum,
            tracks = tracks.filter { it.title.isNotBlank() && it.artists.isNotEmpty() }
        )
    }

    private companion object {
        const val PAGE = 100
        const val MAX_TRACKS = 10_000
    }
}

/**
 * YouTube Music / YouTube playlists without an API key: the public playlist page embeds its first ~100 videos
 * (title, channel, duration, views). Only metadata is read — audio is never taken from YouTube. Unofficial, so it
 * can break if YouTube changes the page.
 */
@Singleton
class YouTubePlaylistImporter @Inject constructor(
    private val client: OkHttpClient,
    private val youtube: YouTubeClient
) {
    suspend fun fetch(listId: String): FetchedPlaylist {
        val result = try {
            youtube.playlist(listId)
        } catch (_: IOException) {
            return fetchFirstPage(listId)
        }
        val tracks = result.tracks.mapNotNull { track ->
            build(track.id, track.title, track.artist, track.durationMs, null)
        }
        if (tracks.isEmpty()) return fetchFirstPage(listId)
        return FetchedPlaylist(
            name = result.name, description = result.description, owner = result.owner,
            imageUrl = tracks.firstOrNull()?.artworkUrl, tracks = tracks
        )
    }

    private suspend fun fetchFirstPage(listId: String): FetchedPlaylist = parse(
        client.fetchPage(
            "https://www.youtube.com/playlist?list=$listId&app=desktop",
            mapOf("User-Agent" to desktopUserAgent, "Cookie" to "SOCS=CAI; CONSENT=YES+1")
        )
    )

    companion object {
        // The desktop page exposes a JSON object. The mobile page may wrap it in a JavaScript string.
        private const val desktopUserAgent =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        private val initialData = Regex("var\\s+ytInitialData\\s*=\\s*(\\{.*?\\})\\s*;\\s*</script>", RegexOption.DOT_MATCHES_ALL)
        private val channelNoise = Regex("\\s*(-\\s*Topic|VEVO|Official)\\s*$", RegexOption.IGNORE_CASE)
        private val titleSeparator = Regex("\\s+[-–—|]\\s+")

        fun parse(html: String): FetchedPlaylist {
            val json = initialData.find(html)?.groupValues?.get(1)
                ?: throw PlaylistUnavailableException("Couldn't read the YouTube playlist page. Try refreshing it.")
            val root = SmartJson.parseToJsonElement(json)
            val name = root.obj("metadata").obj("playlistMetadataRenderer").str("title")
                ?: throw PlaylistUnavailableException("This YouTube playlist is private or unavailable.")
            val description = root.obj("metadata").obj("playlistMetadataRenderer").str("description")

            val tracks = ArrayList<FetchedTrack>()
            val seen = HashSet<String>()
            walk(root) { key, value ->
                val track = when (key) {
                    "playlistVideoRenderer" -> fromClassic(value)
                    "lockupViewModel" -> fromLockup(value)
                    else -> null
                }
                if (track != null && seen.add(track.sourceTrackId ?: track.title)) tracks += track
            }
            val cover = tracks.firstOrNull()?.artworkUrl
            return FetchedPlaylist(name = name, description = description?.takeIf { it.isNotBlank() }, imageUrl = cover, tracks = tracks, complete = tracks.size < 100)
        }

        /** Depth-first walk over every object, reporting (key, value) for each field. */
        private fun walk(element: JsonElement, onField: (String, JsonObject) -> Unit) {
            when (element) {
                is JsonObject -> element.forEach { (k, v) ->
                    if (v is JsonObject) onField(k, v)
                    walk(v, onField)
                }
                is JsonArray -> element.forEach { walk(it, onField) }
                else -> Unit
            }
        }

        private fun fromClassic(v: JsonObject): FetchedTrack? {
            val videoId = v.str("videoId") ?: return null
            val title = v.obj("title").arr("runs")?.firstOrNull().str("text") ?: return null
            val channel = v.obj("shortBylineText").arr("runs")?.firstOrNull().str("text")
            return build(videoId, title, channel, v.str("lengthSeconds")?.toLongOrNull()?.times(1000), null)
        }

        private fun fromLockup(v: JsonObject): FetchedTrack? {
            if (v.str("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return null
            val videoId = v.str("contentId") ?: return null
            val meta = v.obj("metadata").obj("lockupMetadataViewModel") ?: return null
            val title = meta.obj("title").str("content") ?: return null
            val rows = meta.obj("metadata").obj("contentMetadataViewModel").arr("metadataRows").orEmpty()
            val parts = rows.flatMap { it.arr("metadataParts").orEmpty() }.mapNotNull { it.obj("text").str("content") }
            val channel = parts.firstOrNull()
            val views = parts.drop(1).firstNotNullOfOrNull(::parseViews)
            val duration = Regex("\"text\":\"(\\d{1,2}(?::\\d{2}){1,2})\"").find(v.obj("contentImage").toString())?.groupValues?.get(1)
            return build(videoId, title, channel, parseDurationMs(duration), views)
        }

        private fun build(videoId: String, rawTitle: String, channel: String?, durationMs: Long?, views: Long?): FetchedTrack? {
            if (rawTitle in setOf("[Private video]", "[Deleted video]")) return null
            val (artist, splitTitle) = splitTitle(rawTitle, channel)
            val title = cleanVideoTitle(splitTitle)
            if (title.isBlank()) return null
            return FetchedTrack(
                sourceTrackId = videoId,
                title = title,
                artists = TextNormalizer.splitArtists(artist).ifEmpty { listOfNotNull(artist?.takeIf { it.isNotBlank() }) },
                durationMs = durationMs ?: 0,
                popularity = views?.let { (log10(it.toDouble() + 1) / 9.0 * 100).toInt().coerceIn(0, 100) },
                artworkUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            )
        }

        /**
         * Video titles are usually "Artist - Song (Official Video)"; topic channels ("Artist - Topic") upload plain
         * song titles. Returns (artist, title); bracketed noise is removed later by the normaliser.
         */
        fun splitTitle(rawTitle: String, channel: String?): Pair<String?, String> {
            val cleanChannel = channel?.replace(channelNoise, "")?.trim()?.takeIf { it.isNotBlank() }
            val parts = rawTitle.split(titleSeparator, limit = 2)
            return if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) parts[0].trim() to parts[1].trim()
            else cleanChannel to rawTitle.trim()
        }

        private val videoNoise = Regex(
            "\\s*[(\\[](official|lyric|lyrics|audio|video|visuali[sz]er|music video|mv|hd|hq|4k)[^)\\]]*[)\\]]",
            RegexOption.IGNORE_CASE
        )

        /** "Song (Official Music Video) [HD]" → "Song". */
        fun cleanVideoTitle(title: String): String = title.replace(videoNoise, "").trim().ifEmpty { title.trim() }

        /** "136M", "1.2K", "136M views", "5,432 views" → count. */
        fun parseViews(text: String): Long? {
            val m = Regex("^([\\d.,]+)\\s*([KMB])?(\\s*views?)?$", RegexOption.IGNORE_CASE).find(text.trim()) ?: return null
            val number = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
            val factor = when (m.groupValues[2].uppercase()) { "K" -> 1e3; "M" -> 1e6; "B" -> 1e9; else -> 1.0 }
            return (number * factor).toLong()
        }
    }
}
