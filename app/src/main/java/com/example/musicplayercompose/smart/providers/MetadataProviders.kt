package com.example.musicplayercompose.smart.providers

import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.discovery.DeezerApi
import com.example.musicplayercompose.smart.discovery.DeezerTrack
import com.example.musicplayercompose.smart.discovery.ITunesApi
import com.example.musicplayercompose.smart.network.RateLimiter
import com.example.musicplayercompose.smart.network.parseYear
import com.example.musicplayercompose.smart.network.rankToPopularity
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/** Deezer: metadata, popularity and 30-second previews. Never a download source. */
@Singleton
class DeezerProvider @Inject constructor(
    private val api: DeezerApi,
    @Named("deezer") private val limiter: RateLimiter
) : MusicProvider {
    override val id = ID
    override val displayName = "Deezer"
    override val supportsDownloads = false

    // Deezer's documented field syntax (artist:"…" track:"…") currently returns no results, so field searches use
    // plain queries or resolve the artist/album first.
    override suspend fun search(query: SearchQuery, limit: Int): List<OnlineTrack> {
        if (query.text.isBlank()) return emptyList()
        return when {
            query.isStructured -> plain("${query.artist} ${query.title}", limit)
            query.field == SearchField.ARTIST -> {
                val artist = limiter.run { api.searchArtist(query.text, 1) }.data.firstOrNull()
                if (artist == null) plain(query.text, limit)
                else limiter.run { api.top(artist.id, limit) }.data.map { it.toOnlineTrack() }
            }
            query.field == SearchField.ALBUM -> {
                val album = limiter.run { api.searchAlbum(query.text, 1) }.data.firstOrNull()
                if (album == null) plain(query.text, limit)
                else limiter.run { api.albumTracks(album.id, limit) }.data.map { it.toOnlineTrack(album) }
            }
            else -> plain(query.text, limit)
        }
    }

    private suspend fun plain(q: String, limit: Int): List<OnlineTrack> {
        val result = limiter.run { api.search(q, limit) }
        result.error?.let { throw ProviderException("Deezer: ${it.message ?: it.type}") }
        return result.data.map { it.toOnlineTrack() }
    }

    companion object {
        const val ID = "deezer"

        fun DeezerTrack.toOnlineTrack(albumOverride: com.example.musicplayercompose.smart.discovery.DeezerAlbum? = null): OnlineTrack {
            val alb = album ?: albumOverride
            return OnlineTrack(
                provider = ID,
                providerName = "Deezer",
                trackId = id.toString(),
                title = title,
                artist = artist?.name.orEmpty(),
                album = alb?.title,
                artworkUrl = (alb?.coverMedium ?: artist?.pictureMedium)?.takeIf(UrlValidator::isSafeHttps),
                durationMs = duration.takeIf { it > 0 }?.times(1000L),
                previewUrl = preview?.takeIf { it.isNotBlank() && UrlValidator.isSafeHttps(it) },
                pageUrl = link,
                releaseYear = parseYear(releaseDate ?: alb?.releaseDate),
                popularity = rankToPopularity(rank),
                downloadable = false
            )
        }
    }
}

/** iTunes Search: broad catalogue for search results and previews. Never a download source. */
@Singleton
class ITunesProvider @Inject constructor(private val api: ITunesApi) : MusicProvider {
    override val id = ID
    override val displayName = "iTunes"
    override val supportsDownloads = false

    override suspend fun search(query: SearchQuery, limit: Int): List<OnlineTrack> {
        if (query.text.isBlank()) return emptyList()
        val (term, attribute) = when {
            query.isStructured -> "${query.artist} ${query.title}" to null
            query.field == SearchField.TITLE -> query.text to "songTerm"
            query.field == SearchField.ARTIST -> query.text to "artistTerm"
            query.field == SearchField.ALBUM -> query.text to "albumTerm"
            else -> query.text to null
        }
        return api.search(term = term, attribute = attribute, limit = limit).results
            .filter { it.kind == "song" && it.trackId != null && !it.trackName.isNullOrBlank() }
            .map { item ->
                OnlineTrack(
                    provider = ID,
                    providerName = displayName,
                    trackId = item.trackId.toString(),
                    title = item.trackName.orEmpty(),
                    artist = item.artistName.orEmpty(),
                    album = item.collectionName,
                    // 100x100 is the only size in the response; the CDN serves larger sizes at the same path.
                    artworkUrl = item.artworkUrl100?.replace("100x100bb", "300x300bb")?.takeIf(UrlValidator::isSafeHttps),
                    durationMs = item.trackTimeMillis,
                    previewUrl = item.previewUrl?.takeIf(UrlValidator::isSafeHttps),
                    pageUrl = item.trackViewUrl,
                    genres = listOfNotNull(item.primaryGenreName),
                    releaseYear = parseYear(item.releaseDate),
                    downloadable = false
                )
            }
    }

    companion object {
        const val ID = "itunes"
    }
}
