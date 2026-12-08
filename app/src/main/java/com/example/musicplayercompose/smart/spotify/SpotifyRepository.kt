package com.example.musicplayercompose.smart.spotify

import com.example.musicplayercompose.smart.core.LanguageDetector
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.data.ImportedPlaylistEntity
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.data.PlaylistTrackEntity
import com.example.musicplayercompose.smart.data.joinList
import com.example.musicplayercompose.smart.network.parseYear
import com.example.musicplayercompose.smart.work.SmartWorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.HttpException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ImportResult {
    data class Success(val playlistId: String, val name: String, val trackCount: Int) : ImportResult
    /** The link is valid but reading playlist contents needs Spotify sign-in. */
    data class NeedsSignIn(val playlistId: String) : ImportResult
    data class Failure(val message: String) : ImportResult
}

data class TrackLookup(val title: String, val artist: String?, val album: String?, val durationMs: Long?)

/**
 * Spotify playlist import (SRS 3.1). Reads playlist and track metadata only; downloads always come from
 * separate authorised providers.
 */
@Singleton
class SpotifyRepository @Inject constructor(
    private val api: SpotifyApi,
    private val oEmbed: SpotifyOEmbedApi,
    private val auth: SpotifyAuthManager,
    private val dao: PlaylistImportDao,
    private val client: OkHttpClient,
    private val scheduler: SmartWorkScheduler
) {
    val playlists: Flow<List<ImportedPlaylistEntity>> = dao.observePlaylists()
    fun playlist(id: String): Flow<ImportedPlaylistEntity?> = dao.observePlaylist(id)
    fun tracks(id: String): Flow<List<PlaylistTrackEntity>> = dao.observeTracks(id)

    private val importMutex = Mutex()

    /** Parses free text and expands short links (spotify.link) by following redirects to open.spotify.com. */
    suspend fun resolveLink(text: String): SpotifyLink? {
        val link = SpotifyLinkParser.parse(text) ?: return null
        if (link !is SpotifyLink.Short) return link
        return withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(Request.Builder().url(link.url).get().build()).execute().use { response ->
                    val finalUrl = response.request.url.toString()
                    if (UrlValidator.isAllowedHost(finalUrl, listOf("open.spotify.com"))) SpotifyLinkParser.parse(finalUrl) else null
                }
            }.getOrNull()?.takeUnless { it is SpotifyLink.Short }
        }
    }

    /** Name and cover from the public oEmbed endpoint; works without sign-in. */
    suspend fun preview(link: SpotifyLink): SpotifyOEmbedDto? =
        runCatching { oEmbed.oembed(link.canonicalUrl) }.getOrNull()

    suspend fun importPlaylist(text: String): ImportResult {
        val link = resolveLink(text)
            ?: return ImportResult.Failure(SpotifyLinkParser.validationError(text) ?: "This doesn't look like a Spotify playlist link")
        if (link !is SpotifyLink.Playlist) {
            return ImportResult.Failure(SpotifyLinkParser.validationError(link.canonicalUrl) ?: "Only playlist links can be imported")
        }
        return importById(link.id, link.canonicalUrl)
    }

    suspend fun refresh(id: String): ImportResult {
        val existing = dao.getPlaylist(id) ?: return ImportResult.Failure("Playlist not found")
        return importById(id, existing.sourceUrl)
    }

    suspend fun refreshAll(): List<ImportResult> = dao.getPlaylists().map { refresh(it.spotifyId) }

    suspend fun remove(id: String) {
        dao.deletePlaylist(id)
        scheduler.refreshSoon(reason = "playlist removed")
    }

    /** Title/artist for a shared Spotify track link: full metadata when signed in, the oEmbed title otherwise. */
    suspend fun lookupTrack(link: SpotifyLink.Track): TrackLookup? {
        auth.authorizationHeader()?.let { header ->
            runCatching { api.track(header, link.id) }.getOrNull()?.let { t ->
                return TrackLookup(t.name, joinList(t.artists.map { it.name }).ifBlank { null }, t.album?.name, t.durationMs)
            }
        }
        return preview(link)?.title?.let { TrackLookup(it, null, null, null) }
    }

    private suspend fun importById(id: String, sourceUrl: String): ImportResult = importMutex.withLock {
        val existing = dao.getPlaylist(id)
        val now = System.currentTimeMillis()
        val header = auth.authorizationHeader()
        if (header == null) {
            // Remember the playlist (name/cover via oEmbed) so it can be completed after sign-in.
            if (existing == null) {
                val preview = preview(SpotifyLink.Playlist(id))
                dao.upsertPlaylist(
                    ImportedPlaylistEntity(
                        spotifyId = id, name = preview?.title ?: "Spotify playlist", description = null, ownerName = null,
                        imageUrl = preview?.thumbnailUrl?.takeIf(UrlValidator::isSafeHttps), snapshotId = null, trackCount = 0,
                        sourceUrl = sourceUrl, importedAt = now, refreshedAt = 0, syncState = STATE_NEEDS_SIGN_IN, error = null
                    )
                )
            } else {
                dao.setSyncState(id, STATE_NEEDS_SIGN_IN, null)
            }
            return@withLock ImportResult.NeedsSignIn(id)
        }

        if (existing == null) {
            dao.upsertPlaylist(
                ImportedPlaylistEntity(
                    spotifyId = id, name = "Importing…", description = null, ownerName = null, imageUrl = null,
                    snapshotId = null, trackCount = 0, sourceUrl = sourceUrl, importedAt = now, refreshedAt = 0,
                    syncState = STATE_IMPORTING, error = null
                )
            )
        } else {
            dao.setSyncState(id, STATE_IMPORTING, null)
        }

        try {
            val result = withContext(Dispatchers.IO) { fetchAndStore(id, sourceUrl, existing, now) }
            scheduler.refreshSoon(reason = "playlist imported", delaySeconds = 0)
            result
        } catch (e: Exception) {
            val message = describe(e)
            if (e is HttpException && e.code() == 401) auth.signOut()
            dao.setSyncState(id, STATE_FAILED, message)
            ImportResult.Failure(message)
        }
    }

    private suspend fun fetchAndStore(id: String, sourceUrl: String, existing: ImportedPlaylistEntity?, now: Long): ImportResult {
        val meta = withAuth { api.playlist(it, id) }

        // Unchanged since the last import: keep the tracks, just mark it refreshed.
        if (existing != null && existing.syncState != STATE_NEEDS_SIGN_IN && existing.trackCount > 0 &&
            meta.snapshotId != null && meta.snapshotId == existing.snapshotId
        ) {
            dao.upsertPlaylist(existing.copy(refreshedAt = now, syncState = STATE_READY, error = null))
            return ImportResult.Success(id, existing.name, existing.trackCount)
        }

        val items = fetchAllItems(id)
        val tracks = items.mapNotNull { it.content }
            .filter { !it.isLocal && (it.type == null || it.type == "track") && it.name.isNotBlank() && it.artists.isNotEmpty() }

        val artistGenres = fetchArtistGenres(tracks)
        val entities = tracks.mapIndexed { index, t ->
            val artistNames = t.artists.map { it.name }.filter { it.isNotBlank() }
            val genres = t.artists.mapNotNull { a -> a.id?.let { artistGenres[it] } }.flatten().distinct()
            PlaylistTrackEntity(
                playlistId = id,
                position = index,
                spotifyTrackId = t.id,
                title = t.name,
                artists = joinList(artistNames),
                artistIds = joinList(t.artists.mapNotNull { it.id }),
                album = t.album?.name,
                releaseYear = parseYear(t.album?.releaseDate),
                durationMs = t.durationMs,
                popularity = t.popularity,
                isrc = t.externalIds?.get("isrc"),
                artworkUrl = bestImage(t.album?.images.orEmpty()),
                genres = joinList(genres),
                language = LanguageDetector.detect(t.name, artistNames.joinToString(", "), t.album?.name, genres),
                matchKey = TextNormalizer.matchKey(t.name, artistNames.firstOrNull())
            )
        }

        dao.upsertPlaylist(
            ImportedPlaylistEntity(
                spotifyId = id,
                name = meta.name.ifBlank { "Spotify playlist" },
                description = meta.description?.takeIf { it.isNotBlank() },
                ownerName = meta.owner?.displayName,
                imageUrl = bestImage(meta.images.orEmpty()),
                snapshotId = meta.snapshotId,
                trackCount = entities.size,
                sourceUrl = sourceUrl,
                importedAt = existing?.importedAt ?: now,
                refreshedAt = now,
                syncState = STATE_READY,
                error = null
            )
        )
        dao.replaceTracks(id, entities)
        return ImportResult.Success(id, meta.name, entities.size)
    }

    /** Pages through the playlist 100 items at a time (SRS 8: large playlists use pagination). */
    private suspend fun fetchAllItems(id: String): List<SpotifyPlaylistItemDto> {
        val first = try {
            withAuth { api.playlistItems(it, id) }
        } catch (e: HttpException) {
            if (e.code() == 404 || e.code() == 403) withAuth { api.playlistTracks(it, id) } else throw e
        }
        val all = first.items.toMutableList()
        var next = first.next
        while (next != null && all.size < MAX_TRACKS) {
            if (!UrlValidator.isAllowedHost(next, listOf("api.spotify.com"))) break
            val url = next
            val page = withAuth { api.page(it, url) }
            all += page.items
            next = page.next
        }
        return all
    }

    /** Genres live on artists, not tracks. Batch endpoint first; individual lookups for top artists as fallback. */
    private suspend fun fetchArtistGenres(tracks: List<SpotifyTrackDto>): Map<String, List<String>> {
        val ids = tracks.flatMap { t -> t.artists.mapNotNull { it.id } }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
            .take(MAX_ARTIST_LOOKUPS)
        if (ids.isEmpty()) return emptyMap()
        val result = HashMap<String, List<String>>()
        try {
            ids.chunked(50).forEach { chunk ->
                withAuth { api.artists(it, chunk.joinToString(",")) }.artists.filterNotNull().forEach { a ->
                    a.id?.let { result[it] = a.genres }
                }
            }
        } catch (e: HttpException) {
            if (e.code() == 429) return result
            for (artistId in ids.take(FALLBACK_ARTIST_LOOKUPS)) {
                val artist = runCatching { withAuth { api.artist(it, artistId) } }.getOrNull() ?: continue
                result[artistId] = artist.genres
            }
        } catch (_: IOException) {
            // Genres are optional enrichment; MusicBrainz fills gaps later.
        }
        return result
    }

    /** Runs [block] with a valid token, refreshing once on 401. */
    private suspend fun <T> withAuth(block: suspend (String) -> T): T {
        val header = auth.authorizationHeader() ?: throw HttpUnauthorized()
        return try {
            block(header)
        } catch (e: HttpException) {
            if (e.code() != 401) throw e
            val fresh = auth.authorizationHeader(forceRefresh = true) ?: throw e
            block(fresh)
        }
    }

    private class HttpUnauthorized : IOException("Spotify sign-in required")

    private fun bestImage(images: List<SpotifyImage>): String? =
        (images.filter { (it.width ?: 300) >= 200 }.minByOrNull { it.width ?: 640 } ?: images.firstOrNull())
            ?.url?.takeIf(UrlValidator::isSafeHttps)

    private fun describe(e: Exception): String = when {
        e is HttpUnauthorized -> "Connect your Spotify account to import playlists"
        e is HttpException -> when (e.code()) {
            401 -> "Your Spotify session expired. Connect again to continue."
            403 -> "Spotify didn't allow access to this playlist. Playlists curated by Spotify, and private playlists of other users, may not be available to third-party apps."
            404 -> "Playlist not found. It may be private or deleted."
            429 -> "Spotify is limiting requests right now. Try again in a minute."
            in 500..599 -> "Spotify is having trouble right now. Try again later."
            else -> "Spotify returned an error (${e.code()})"
        }
        e is IOException -> "No internet connection"
        else -> "Couldn't import this playlist"
    }

    companion object {
        const val STATE_IMPORTING = "IMPORTING"
        const val STATE_READY = "READY"
        const val STATE_FAILED = "FAILED"
        const val STATE_NEEDS_SIGN_IN = "NEEDS_SIGN_IN"
        private const val MAX_TRACKS = 10_000
        private const val MAX_ARTIST_LOOKUPS = 400
        private const val FALLBACK_ARTIST_LOOKUPS = 40
    }
}
