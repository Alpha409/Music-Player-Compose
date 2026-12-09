package com.example.musicplayercompose.smart.providers

import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.TrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProviderRegistry @Inject constructor(
    providers: Set<@JvmSuppressWildcards MusicProvider>,
    private val youtube: YouTubeAudioProvider
) {
    /** Download providers first, so merged results prefer a legally downloadable copy. */
    val all: List<MusicProvider> = providers.sortedWith(compareByDescending<MusicProvider> { it.supportsDownloads }.thenBy { it.displayName })

    val enabled: List<MusicProvider> get() = all.filter { it.isEnabled }
    val onlineSearchProviders: List<MusicProvider> get() = enabled + listOfNotNull(youtube.takeIf { it.isEnabled })
    val downloadProviders: List<MusicProvider> get() = enabled.filter { it.supportsDownloads }
    val metadataProviders: List<MusicProvider> get() = enabled.filterNot { it.supportsDownloads }

    fun get(id: String): MusicProvider? = if (id == youtube.id) youtube else all.firstOrNull { it.id == id }

    val canDownloadFromYouTube: Boolean get() = youtube.isEnabled

    fun youtubeVideo(videoId: String, title: String, artist: String?, durationMs: Long?): OnlineTrack? =
        youtube.video(videoId, title, artist, durationMs)

    suspend fun findYouTubeAudio(title: String, artist: String?, durationMs: Long?): OnlineTrack? {
        val artistName = TextNormalizer.splitArtists(artist).firstOrNull()
        val query = SearchQuery(listOfNotNull(artistName, title).joinToString(" "), artist = artistName, title = title)
        return youtube.search(query, 5)
            .map { it to TrackMatcher.similarity(it.title, it.artist, it.durationMs, title, artistName, durationMs) }
            .filter { it.second >= TrackMatcher.MATCH_THRESHOLD }
            .maxByOrNull { it.second }?.first
    }

    private val matchCache = LinkedHashMap<Triple<String, String?, Long?>, Pair<Long, OnlineTrack?>>()
    private val cacheLock = Mutex()

    /**
     * Looks for an authorised downloadable copy of a recording across download providers. Returns null when
     * none matches closely enough. Results are cached for the session (including misses).
     */
    suspend fun findDownloadable(title: String, artist: String?, durationMs: Long?): OnlineTrack? {
        val key = Triple(title, artist, durationMs)
        cacheLock.withLock {
            matchCache[key]?.let { (at, hit) -> if (System.currentTimeMillis() - at < CACHE_TTL_MS) return hit }
        }
        val primaryArtist = TextNormalizer.splitArtists(artist).firstOrNull() ?: artist.orEmpty()
        val query = SearchQuery(text = "$primaryArtist $title".trim(), artist = primaryArtist.ifBlank { null }, title = title)
        val normalizedTitle = TextNormalizer.title(title)
        val fallback1 = SearchQuery(text = normalizedTitle, field = SearchField.TITLE)
        fun bestMatch(tracks: List<OnlineTrack>): Pair<OnlineTrack, Double>? = tracks.asSequence()
            .filter { it.downloadable }
            .map { it to TrackMatcher.similarity(it.title, it.artist, it.durationMs, title, artist, durationMs) }
            .filter { it.second >= TrackMatcher.MATCH_THRESHOLD }
            .maxByOrNull { it.second }

        suspend fun lookup(sources: List<MusicProvider>) = coroutineScope {
            sources.map { provider ->
                async {
                    try {
                        val match = bestMatch(provider.search(query, 8))
                            ?: bestMatch(provider.search(fallback1, 16))
                        Result.success(match)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }.awaitAll()
        }
        val (fallbackSources, primarySources) = downloadProviders.partition { it.isFallbackDownloadSource }
        val primary = lookup(primarySources)
        val primaryMatch = primary.mapNotNull { it.getOrNull() }.maxByOrNull { it.second }?.first
        val fallback = if (primaryMatch == null) lookup(fallbackSources) else emptyList()
        val best = primaryMatch ?: fallback.mapNotNull { it.getOrNull() }.maxByOrNull { it.second }?.first
        // A temporary provider failure should not make a recording unavailable for the cache lifetime.
        if (best == null && (primary + fallback).any { it.isFailure }) return null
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
