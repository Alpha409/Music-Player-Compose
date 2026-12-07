package com.example.musicplayercompose.smart.search

import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.TrackMatcher
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.spotify.SpotifyLink
import com.example.musicplayercompose.smart.spotify.SpotifyLinkParser
import com.example.musicplayercompose.smart.spotify.SpotifyRepository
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
    private val spotify: SpotifyRepository,
    private val library: LocalLibraryIndex
) {
    suspend fun search(raw: String, field: SearchField): OnlineSearchResponse {
        var note: String? = null
        var query = SearchInputParser.parse(raw, field)

        // A Spotify track link is turned into "artist - title" (metadata only; audio never comes from Spotify).
        val link = SpotifyLinkParser.parse(raw)?.let { if (it is SpotifyLink.Short) spotify.resolveLink(raw) else it }
        if (link is SpotifyLink.Track) {
            val info = spotify.lookupTrack(link)
                ?: return OnlineSearchResponse(query, emptyList(), emptyList(), "Couldn't read that Spotify link")
            val artist = info.artist?.let { TextNormalizer.splitArtists(it).firstOrNull() }
            query = if (artist != null) SearchQuery("$artist ${info.title}", SearchField.ANY, artist, info.title)
            else SearchQuery(info.title, SearchField.TITLE)
            note = "Searching for \"${info.title}\"${artist?.let { " by $it" } ?: ""} from your Spotify link"
        } else if (link is SpotifyLink.Playlist) {
            return OnlineSearchResponse(query, emptyList(), emptyList(), "That's a playlist link — import it from Discover to get recommendations.")
        }
        if (query.text.isBlank()) return OnlineSearchResponse(query, emptyList(), emptyList())

        val failed = mutableListOf<String>()
        val byProvider = supervisorScope {
            providers.enabled.map { provider ->
                provider to async {
                    withTimeoutOrNull(PROVIDER_TIMEOUT_MS) { runCatching { provider.search(query, PER_PROVIDER) }.getOrNull() }
                }
            }.map { (provider, deferred) ->
                val result = deferred.await()
                if (result == null) failed += provider.displayName
                result.orEmpty()
            }
        }
        val downloadable = byProvider.flatten().filter { it.downloadable }
        val previews = byProvider.flatten().filterNot { it.downloadable }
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
