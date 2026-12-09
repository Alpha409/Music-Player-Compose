package com.example.musicplayercompose.smart.importing

import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.spotify.SpotifyApi
import com.example.musicplayercompose.smart.spotify.SpotifyAuthManager
import com.example.musicplayercompose.smart.spotify.SpotifyPagingDto
import com.example.musicplayercompose.smart.spotify.SpotifyPlaylistItemDto
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SpotifyPlaylistImporter @Inject constructor(
    private val auth: SpotifyAuthManager,
    private val api: SpotifyApi,
    private val embed: SpotifyEmbedImporter
) {
    suspend fun fetch(id: String): FetchedPlaylist {
        if (!auth.isConfigured) return embed.fetch(id)
        val header = auth.authorizationHeader() ?: return embed.fetch(id)
        return try {
            fetchConnected(id, header)
        } catch (e: HttpException) {
            when (e.code()) {
                401 -> {
                    val refreshed = auth.authorizationHeader(forceRefresh = true) ?: return embed.fetch(id)
                    try {
                        fetchConnected(id, refreshed)
                    } catch (retry: HttpException) {
                        if (retry.code() in ACCESS_ERRORS) embed.fetch(id) else throw retry
                    }
                }
                403, 404 -> embed.fetch(id)
                else -> throw e
            }
        }
    }

    private suspend fun fetchConnected(id: String, header: String): FetchedPlaylist {
        val meta = api.playlist(header, id)
        val first = try {
            api.playlistItems(header, id)
        } catch (e: HttpException) {
            if (e.code() != 404) throw e
            api.playlistTracks(header, id)
        }
        val tracks = readSpotifyPlaylistPages(id, first) { api.page(header, it) }.mapNotNull { item ->
            val track = item.content ?: return@mapNotNull null
            if (item.isLocal || track.isLocal || track.name.isBlank() ||
                (track.type != null && track.type != "track")
            ) return@mapNotNull null
            FetchedTrack(
                sourceTrackId = track.id,
                title = track.name,
                artists = track.artists.map { it.name }.filter { it.isNotBlank() },
                album = track.album?.name,
                releaseYear = track.album?.releaseDate?.take(4)?.toIntOrNull(),
                durationMs = track.durationMs,
                popularity = track.popularity,
                isrc = track.externalIds?.get("isrc"),
                artworkUrl = track.album?.images?.firstOrNull()?.url?.takeIf(UrlValidator::isSafeHttps)
            )
        }
        return FetchedPlaylist(
            name = meta.name.ifBlank { "Spotify playlist" },
            description = meta.description,
            owner = meta.owner?.displayName,
            imageUrl = meta.images?.firstOrNull()?.url?.takeIf(UrlValidator::isSafeHttps),
            snapshot = meta.snapshotId,
            tracks = tracks
        )
    }

    private companion object {
        val ACCESS_ERRORS = setOf(401, 403, 404)
    }
}

internal suspend fun readSpotifyPlaylistPages(
    id: String,
    first: SpotifyPagingDto,
    load: suspend (String) -> SpotifyPagingDto
): List<SpotifyPlaylistItemDto> {
    val items = first.items.toMutableList()
    val visited = HashSet<String>()
    var page = first
    while (true) {
        val next = page.next ?: return items
        val url = next.toHttpUrlOrNull()
        val path = url?.encodedPath
        if (url == null || !url.isHttps || url.host != "api.spotify.com" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() ||
            (path != "/v1/playlists/$id/items" && path != "/v1/playlists/$id/tracks") ||
            !visited.add(url.toString())
        ) throw PlaylistUnavailableException("Spotify returned an invalid playlist page link.")
        val following = load(url.toString())
        if (following.offset <= page.offset) {
            throw PlaylistUnavailableException("Spotify repeated a playlist page. Try refreshing it.")
        }
        items += following.items
        page = following
    }
}
