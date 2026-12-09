package com.example.musicplayercompose.smart.importing

import com.example.musicplayercompose.smart.core.LanguageDetector
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.data.ImportedPlaylistEntity
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.data.PlaylistTrackEntity
import com.example.musicplayercompose.smart.data.joinList
import com.example.musicplayercompose.smart.work.SmartWorkScheduler
import com.example.musicplayercompose.smart.spotify.SpotifyLink
import com.example.musicplayercompose.smart.spotify.SpotifyOEmbedApi
import com.example.musicplayercompose.smart.spotify.SpotifyOEmbedDto
import kotlinx.coroutines.CancellationException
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
    data class Failure(val message: String) : ImportResult
}

data class TrackLookup(val title: String, val artist: String?, val album: String?, val durationMs: Long?)

/**
 * Playlist import (SRS 3.1) from Spotify, YouTube Music and Deezer. Playlists are a taste/metadata source only;
 * audio always comes from separate authorised providers.
 *
 * Spotify and YouTube use public pages. Deezer uses its key-less API.
 */
@Singleton
class PlaylistImportRepository @Inject constructor(
    private val oEmbed: SpotifyOEmbedApi,
    private val dao: PlaylistImportDao,
    private val client: OkHttpClient,
    private val scheduler: SmartWorkScheduler,
    private val spotifyEmbed: SpotifyEmbedImporter,
    private val spotifyPlaylists: SpotifyPlaylistImporter,
    private val deezer: DeezerPlaylistImporter,
    private val youtube: YouTubePlaylistImporter,
    private val youtubeOEmbed: YouTubeOEmbedApi
) {
    val playlists: Flow<List<ImportedPlaylistEntity>> = dao.observePlaylists()
    fun playlist(id: String): Flow<ImportedPlaylistEntity?> = dao.observePlaylist(id)
    fun tracks(id: String): Flow<List<PlaylistTrackEntity>> = dao.observeTracks(id)
    val trackKeys = dao.observeTrackKeys()
    val downloadedPlaylists = dao.observeDownloadedPlaylists()
    fun downloadedTracks(id: String) = dao.observeDownloadedPlaylistTracks(id)

    private val importMutex = Mutex()

    /** Parses free text and expands short links (spotify.link, link.deezer.com) by following their redirects. */
    suspend fun resolveLink(text: String): ParsedLink? {
        val parsed = PlaylistLinkParser.parse(text) ?: return null
        if (parsed !is ParsedLink.Short) return parsed
        return withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(Request.Builder().url(parsed.url).get().header("User-Agent", BROWSER_USER_AGENT).build()).execute().use { response ->
                    val finalUrl = response.request.url.toString()
                    if (UrlValidator.isAllowedHost(finalUrl, listOf("open.spotify.com", "deezer.com"))) PlaylistLinkParser.parse(finalUrl) else null
                }
            }.getOrNull()?.takeUnless { it is ParsedLink.Short }
        }
    }

    /** Name and cover from the public oEmbed endpoint; works without sign-in. */
    suspend fun preview(link: SpotifyLink): SpotifyOEmbedDto? =
        runCatching { oEmbed.oembed(link.canonicalUrl) }.getOrNull()

    suspend fun importPlaylist(text: String): ImportResult = importPlaylist(text, resolveLink(text))

    suspend fun importPlaylist(text: String, parsed: ParsedLink?): ImportResult =
        when (parsed) {
            is ParsedLink.Playlist -> importLink(parsed.link)
            is ParsedLink.Unsupported -> ImportResult.Failure(parsed.reason)
            null, is ParsedLink.Short -> ImportResult.Failure(PlaylistLinkParser.validationError(text) ?: "Couldn't open that link")
            else -> ImportResult.Failure("That's a song link. Use it in Explore to search for the song, or share a playlist link here.")
        }

    suspend fun refresh(id: String): ImportResult {
        if (dao.getPlaylist(id) == null) return ImportResult.Failure("Playlist not found")
        return importLink(PlaylistLink.fromStorageId(id))
    }

    suspend fun refreshAll(): List<ImportResult> = dao.getPlaylists().map { refresh(it.spotifyId) }

    suspend fun remove(id: String) {
        dao.deletePlaylist(id)
        scheduler.refreshSoon(reason = "playlist removed")
    }

    /** Reads public track metadata, falling back to the oEmbed title when necessary. */
    suspend fun lookupTrack(link: SpotifyLink.Track): TrackLookup? =
        try {
            spotifyEmbed.fetchTrack(link.id)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: preview(link)?.title?.let { TrackLookup(it, null, null, null) }

    /** Title/artist for a YouTube (Music) song link via YouTube's public oEmbed endpoint. Metadata only. */
    suspend fun lookupYouTubeVideo(videoId: String): TrackLookup? {
        val info = runCatching { youtubeOEmbed.oembed("https://www.youtube.com/watch?v=$videoId") }.getOrNull() ?: return null
        val (artist, title) = YouTubePlaylistImporter.splitTitle(info.title ?: return null, info.authorName)
        return TrackLookup(title, artist, null, null)
    }

    private suspend fun importLink(link: PlaylistLink): ImportResult = when (link) {
        is PlaylistLink.Spotify -> importWith(link) { spotifyPlaylists.fetch(link.id) }
        else -> importWith(link) { if (link is PlaylistLink.Deezer) deezer.fetch(link.id) else youtube.fetch(link.id) }
    }

    /** Import through one of the account-free importers. */
    private suspend fun importWith(link: PlaylistLink, fetch: suspend () -> FetchedPlaylist): ImportResult = importMutex.withLock {
        val id = link.storageId
        val existing = dao.getPlaylist(id)
        markImporting(id, link.canonicalUrl, existing)
        try {
            val fetched = withContext(Dispatchers.IO) { fetch() }
            if (!fetched.complete && existing != null && existing.trackCount > fetched.tracks.size) {
                dao.setSyncState(id, STATE_READY, null)
                return@withLock ImportResult.Failure("Only the first page was available. The previously imported tracks are still saved.")
            }
            val result = store(id, link, existing, fetched)
            scheduler.refreshSoon(reason = "playlist imported", delaySeconds = 0)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = describe(e, link.source)
            dao.setSyncState(id, STATE_FAILED, message)
            ImportResult.Failure(message)
        }
    }

    private suspend fun markImporting(id: String, sourceUrl: String, existing: ImportedPlaylistEntity?) {
        if (existing == null) {
            dao.upsertPlaylist(
                ImportedPlaylistEntity(
                    spotifyId = id, name = "Importing…", description = null, ownerName = null, imageUrl = null,
                    snapshotId = null, trackCount = 0, sourceUrl = sourceUrl, importedAt = System.currentTimeMillis(), refreshedAt = 0,
                    syncState = STATE_IMPORTING, error = null
                )
            )
        } else {
            dao.setSyncState(id, STATE_IMPORTING, null)
        }
    }

    /** Saves a fetched playlist: language and match keys are derived here for every source. */
    private suspend fun store(id: String, link: PlaylistLink, existing: ImportedPlaylistEntity?, fetched: FetchedPlaylist): ImportResult {
        if (fetched.tracks.isEmpty()) throw PlaylistUnavailableException("This playlist is empty or its songs couldn't be read.")
        val now = System.currentTimeMillis()
        val entities = fetched.tracks.mapIndexed { index, t ->
            PlaylistTrackEntity(
                playlistId = id,
                position = index,
                spotifyTrackId = t.sourceTrackId,
                title = t.title,
                artists = joinList(t.artists),
                artistIds = null,
                album = t.album,
                releaseYear = t.releaseYear,
                durationMs = t.durationMs,
                popularity = t.popularity,
                isrc = t.isrc,
                artworkUrl = t.artworkUrl,
                genres = joinList(t.genres),
                language = LanguageDetector.detect(t.title, t.artists.joinToString(", "), t.album, t.genres),
                matchKey = TextNormalizer.matchKey(t.title, t.artists.firstOrNull())
            )
        }
        val partialNote = if (fetched.complete) null else when (link) {
            is PlaylistLink.Spotify -> "Spotify provided only the public preview. Connect an account with access to the full playlist."
            is PlaylistLink.YouTube -> "Only the first page was available. Refresh to try loading the remaining tracks."
            else -> "Only part of this playlist was available."
        }
        dao.savePlaylistWithTracks(
            ImportedPlaylistEntity(
                spotifyId = id,
                name = fetched.name,
                description = listOfNotNull(partialNote, fetched.description?.takeIf { it.isNotBlank() }).joinToString("\n").ifBlank { null },
                ownerName = fetched.owner,
                imageUrl = fetched.imageUrl ?: entities.firstNotNullOfOrNull { it.artworkUrl },
                snapshotId = fetched.snapshot,
                trackCount = entities.size,
                sourceUrl = link.canonicalUrl,
                importedAt = existing?.importedAt ?: now,
                refreshedAt = now,
                syncState = STATE_READY,
                error = null
            ),
            entities
        )
        return ImportResult.Success(id, fetched.name, entities.size)
    }

    private fun describe(e: Exception, source: PlaylistSource): String = when {
        e is PlaylistUnavailableException -> e.message ?: "This playlist can't be read"
        e is HttpException -> "${source.label} returned an error (${e.code()})"
        e is IOException -> "Couldn’t read this public ${source.label} playlist. Check the link and try again."
        else -> "Couldn't import this playlist"
    }

    companion object {
        const val STATE_IMPORTING = "IMPORTING"
        const val STATE_READY = "READY"
        const val STATE_FAILED = "FAILED"
        /** Legacy state from builds that required Spotify sign-in; such playlists import on the next refresh. */
        const val STATE_NEEDS_SIGN_IN = "NEEDS_SIGN_IN"
    }
}
