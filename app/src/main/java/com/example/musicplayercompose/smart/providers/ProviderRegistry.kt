package com.example.musicplayercompose.smart.providers

import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.TrackMatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProviderRegistry @Inject constructor(
    providers: Set<@JvmSuppressWildcards MusicProvider>
) {
    /** Download providers first, so merged results prefer a legally downloadable copy. */
    val all: List<MusicProvider> = providers.sortedWith(compareByDescending<MusicProvider> { it.supportsDownloads }.thenBy { it.displayName })

    val enabled: List<MusicProvider> get() = all.filter { it.isEnabled }
    val downloadProviders: List<MusicProvider> get() = enabled.filter { it.supportsDownloads }
    val metadataProviders: List<MusicProvider> get() = enabled.filterNot { it.supportsDownloads }

    fun get(id: String): MusicProvider? = all.firstOrNull { it.id == id }

    private val matchCache = LinkedHashMap<String, Pair<Long, OnlineTrack?>>()
    private val cacheLock = Mutex()

    /**
     * Looks for an authorised downloadable copy of a recording across download providers. Returns null when
     * none matches closely enough. Results are cached for the session (including misses).
     */
    suspend fun findDownloadable(title: String, artist: String?, durationMs: Long?): OnlineTrack? {
        val key = TextNormalizer.matchKey(title, artist)
        cacheLock.withLock {
            matchCache[key]?.let { (at, hit) -> if (System.currentTimeMillis() - at < CACHE_TTL_MS) return hit }
        }
        val primaryArtist = TextNormalizer.splitArtists(artist).firstOrNull() ?: artist.orEmpty()
        val query = SearchQuery(text = "$primaryArtist $title".trim(), artist = primaryArtist.ifBlank { null }, title = title)
        val candidates = coroutineScope {
            downloadProviders.map { provider ->
                async { runCatching { provider.search(query, 8) }.getOrDefault(emptyList()) }
            }.awaitAll().flatten()
        }
        val best = candidates
            .filter { it.downloadable }
            .map { it to TrackMatcher.similarity(it.title, it.artist, it.durationMs, title, artist, durationMs) }
            .filter { it.second >= TrackMatcher.MATCH_THRESHOLD }
            .maxByOrNull { it.second }
            ?.first
        cacheLock.withLock {
            matchCache[key] = System.currentTimeMillis() to best
            if (matchCache.size > CACHE_SIZE) matchCache.remove(matchCache.keys.first())
        }
        return best
    }

    private companion object {
        const val CACHE_TTL_MS = 6 * 60 * 60 * 1000L
        const val CACHE_SIZE = 500
    }
}
