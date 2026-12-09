package com.example.musicplayercompose.smart.search

import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.TrackMatcher
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.spotify.SpotifyLink
import com.example.musicplayercompose.smart.importing.ParsedLink
import com.example.musicplayercompose.smart.importing.PlaylistLinkParser
import com.example.musicplayercompose.smart.importing.PlaylistImportRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

data class OnlineResult(
    val track: OnlineTrack,
    /** A downloadable copy from another provider that matches this (preview-only) result. */
    val downloadableMatch: OnlineTrack? = null,
    val inLibrary: Boolean = false
) {
    val downloadTarget: OnlineTrack? get() = if (track.downloadable) track else downloadableMatch
}

data class OnlineSearchResponse(
    val query: SearchQuery,
    val results: List<OnlineResult>,
    /** Providers that failed (shown as a hint, results from the others still display). */
    val failedProviders: List<String>,
    /** Explains how a pasted link was interpreted. */
    val note: String? = null
)

object SearchInputParser {
    private val artistTitle = Regex("^(.{1,120}?)\\s+[-–—]\\s+(.{1,200})$")

    /** "Artist - Title" becomes a structured query; anything else is searched as-is within [field]. */
    fun parse(raw: String, field: SearchField): SearchQuery {
        val text = raw.trim().replace(Regex("\\s+"), " ")
        if (field == SearchField.ANY) {
            artistTitle.matchEntire(text)?.let { m ->
                return SearchQuery(text = text, field = field, artist = m.groupValues[1].trim(), title = m.groupValues[2].trim())
            }
        }
        return SearchQuery(text = text, field = field)
    }
}

/** Online Music Search (SRS 3.4) across every enabled provider. */
@Singleton
class OnlineSearchRepository @Inject constructor(
    private val providers: ProviderRegistry,
    private val importer: PlaylistImportRepository,
    private val library: LocalLibraryIndex
) {
    suspend fun search(raw: String, field: SearchField): OnlineSearchResponse {
        var note: String? = null
        var query = SearchInputParser.parse(raw, field)
        var durationMs: Long? = null

        var linkedVideo: OnlineTrack? = null

        // A pasted YouTube link can identify the exact recording when the resolver is enabled.
        val link = PlaylistLinkParser.parse(raw)?.let { if (it is ParsedLink.Short) importer.resolveLink(raw) else it }
        if (link is ParsedLink.SpotifyTrack || link is ParsedLink.YouTubeVideo) {
            val sourceName = if (link is ParsedLink.SpotifyTrack) "Spotify" else "YouTube"
            val info = (if (link is ParsedLink.SpotifyTrack) importer.lookupTrack(SpotifyLink.Track(link.id)) else importer.lookupYouTubeVideo((link as ParsedLink.YouTubeVideo).videoId))
                ?: return OnlineSearchResponse(query, emptyList(), emptyList(), "Couldn't read that $sourceName link")
            durationMs = info.durationMs
            if (link is ParsedLink.YouTubeVideo) {
                linkedVideo = providers.youtubeVideo(link.videoId, info.title, info.artist, durationMs)
            }
            val artist = info.artist?.let { TextNormalizer.splitArtists(it).firstOrNull() }
            query = if (artist != null) SearchQuery("$artist ${info.title}", SearchField.ANY, artist, info.title)
            else SearchQuery(info.title, SearchField.TITLE)
            note = "Searching for \"${info.title}\"${artist?.let { " by $it" } ?: ""} from your $sourceName link"
        } else if (link is ParsedLink.Playlist) {
            return OnlineSearchResponse(query, emptyList(), emptyList(), "That's a playlist link — import it from Discover to get recommendations.")
        }
        if (query.text.isBlank()) return OnlineSearchResponse(query, emptyList(), emptyList())

        val failed = mutableListOf<String>()
        val byProvider = supervisorScope {
            providers.onlineSearchProviders.map { provider ->
                provider to async {
                    withTimeoutOrNull(PROVIDER_TIMEOUT_MS) { runCatching { provider.search(query, PER_PROVIDER) }.getOrNull() }
                }
            }.map { (provider, deferred) ->
                val result = deferred.await()
                if (result == null) failed += provider.displayName
                result.orEmpty()
            }
        }
        val tracks = listOfNotNull(linkedVideo) + byProvider.flatten()
        val downloadable = tracks.filter { it.downloadable }
        val title = query.title
        val artist = query.artist
        val related = if (artist != null && title != null &&
            downloadable.none { TrackMatcher.isMatch(it, title, artist, durationMs) }
        ) {
            val exact = withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                providers.findDownloadable(title, artist, durationMs)
            }
            if (exact != null) {
                return merge(query, listOf(exact) + tracks, failed, note)
            }
            val artistQuery = SearchQuery(artist, SearchField.ARTIST)
            supervisorScope {
                providers.downloadProviders.map { provider ->
                    async {
                        withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                            try {
                                provider.search(artistQuery, PER_PROVIDER).filter { it.downloadable }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }.orEmpty()
                    }
                }.awaitAll().flatten()
            }
        } else emptyList()
        if (related.isNotEmpty()) {
            val hint = "No matching download found. Other downloadable tracks from the artist search are included."
            note = listOfNotNull(note, hint).joinToString("\n")
        }
        return merge(query, tracks + related, failed, note)
    }

    private suspend fun merge(
        query: SearchQuery,
        tracks: List<OnlineTrack>,
        failed: List<String>,
        note: String?
    ): OnlineSearchResponse {
        val downloadable = tracks.filter { it.downloadable }
        val previews = tracks.filterNot { it.downloadable }
        val snapshot = library.snapshot()

        // Downloadable results first; then preview-only results, each linked to a downloadable copy when one matches.
        val merged = ArrayList<OnlineResult>()
        val seen = HashSet<String>()
        downloadable.forEach { t ->
            if (seen.add(t.key)) merged += OnlineResult(t, inLibrary = snapshot.contains(t.matchKey))
        }
        previews.forEach { t ->
            val match = downloadable.firstOrNull { d -> TrackMatcher.isMatch(d, t.title, t.artist, t.durationMs) }
            if (seen.add(t.key) && seen.add("preview:${t.matchKey}")) {
                merged += OnlineResult(t, match, snapshot.contains(t.matchKey))
            }
        }
        return OnlineSearchResponse(query, merged, failed, note)
    }

    private companion object {
        const val PER_PROVIDER = 15
        const val PROVIDER_TIMEOUT_MS = 20_000L
    }
}
