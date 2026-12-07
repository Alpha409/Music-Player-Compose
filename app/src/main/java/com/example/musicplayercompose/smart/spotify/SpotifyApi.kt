package com.example.musicplayercompose.smart.spotify

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Url

/** Spotify Web API — metadata only. Spotify audio is never downloaded (SRS 3.1 / 12.1). */
interface SpotifyApi {
    @GET("v1/playlists/{id}")
    suspend fun playlist(@Header("Authorization") auth: String, @Path("id") id: String): SpotifyPlaylistDto

    /** Current endpoint for playlist contents. */
    @GET("v1/playlists/{id}/items")
    suspend fun playlistItems(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Query("limit") limit: Int = 100,
        @Query("offset") offset: Int = 0,
        @Query("additional_types") types: String = "track"
    ): SpotifyPagingDto

    /** Legacy endpoint, used when /items is not available to the app. */
    @GET("v1/playlists/{id}/tracks")
    suspend fun playlistTracks(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Query("limit") limit: Int = 100,
        @Query("offset") offset: Int = 0,
        @Query("additional_types") types: String = "track"
    ): SpotifyPagingDto

    @GET
    suspend fun page(@Header("Authorization") auth: String, @Url url: String): SpotifyPagingDto

    @GET("v1/artists")
    suspend fun artists(@Header("Authorization") auth: String, @Query("ids") ids: String): SpotifyArtistsResponse

    @GET("v1/artists/{id}")
    suspend fun artist(@Header("Authorization") auth: String, @Path("id") id: String): SpotifyArtistDto

    @GET("v1/tracks/{id}")
    suspend fun track(@Header("Authorization") auth: String, @Path("id") id: String): SpotifyTrackDto

    @GET("v1/me")
    suspend fun me(@Header("Authorization") auth: String): SpotifyUserDto
}

interface SpotifyAccountsApi {
    @FormUrlEncoded
    @POST("api/token")
    suspend fun exchangeCode(
        @Field("grant_type") grantType: String = "authorization_code",
        @Field("code") code: String,
        @Field("redirect_uri") redirectUri: String,
        @Field("client_id") clientId: String,
        @Field("code_verifier") codeVerifier: String
    ): SpotifyTokenResponse

    @FormUrlEncoded
    @POST("api/token")
    suspend fun refresh(
        @Field("grant_type") grantType: String = "refresh_token",
        @Field("refresh_token") refreshToken: String,
        @Field("client_id") clientId: String
    ): SpotifyTokenResponse
}

/** Public, key-less oEmbed endpoint: gives a playlist's name and cover before the user signs in. */
interface SpotifyOEmbedApi {
    @GET("oembed")
    suspend fun oembed(@Query("url") url: String): SpotifyOEmbedDto
}

@Serializable
data class SpotifyImage(val url: String, val width: Int? = null, val height: Int? = null)

@Serializable
data class SpotifyOwner(@SerialName("display_name") val displayName: String? = null, val id: String? = null)

@Serializable
data class SpotifyTotal(val total: Int = 0)

@Serializable
data class SpotifyPlaylistDto(
    val id: String,
    val name: String = "",
    val description: String? = null,
    val images: List<SpotifyImage>? = null,
    val owner: SpotifyOwner? = null,
    @SerialName("snapshot_id") val snapshotId: String? = null,
    val tracks: SpotifyTotal? = null,
    val items: SpotifyTotal? = null
) {
    val total: Int get() = items?.total ?: tracks?.total ?: 0
}

@Serializable
data class SpotifyPagingDto(
    val items: List<SpotifyPlaylistItemDto> = emptyList(),
    val next: String? = null,
    val total: Int = 0,
    val offset: Int = 0
)

@Serializable
data class SpotifyPlaylistItemDto(
    // Newer responses name the field "item"; older ones "track".
    val track: SpotifyTrackDto? = null,
    val item: SpotifyTrackDto? = null,
    @SerialName("is_local") val isLocal: Boolean = false
) {
    val content: SpotifyTrackDto? get() = item ?: track
}

@Serializable
data class SpotifyArtistRef(val id: String? = null, val name: String = "")

@Serializable
data class SpotifyAlbumRef(
    val id: String? = null,
    val name: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    val images: List<SpotifyImage> = emptyList()
)

@Serializable
data class SpotifyTrackDto(
    val id: String? = null,
    val name: String = "",
    val type: String? = null,
    val popularity: Int? = null,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val artists: List<SpotifyArtistRef> = emptyList(),
    val album: SpotifyAlbumRef? = null,
    @SerialName("external_ids") val externalIds: Map<String, String>? = null,
    @SerialName("is_local") val isLocal: Boolean = false
)

@Serializable
data class SpotifyArtistDto(
    val id: String? = null,
    val name: String = "",
    val genres: List<String> = emptyList(),
    val popularity: Int? = null,
    val images: List<SpotifyImage> = emptyList()
)

@Serializable
data class SpotifyArtistsResponse(val artists: List<SpotifyArtistDto?> = emptyList())

@Serializable
data class SpotifyUserDto(@SerialName("display_name") val displayName: String? = null, val id: String? = null)

@Serializable
data class SpotifyTokenResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String = "Bearer",
    @SerialName("expires_in") val expiresIn: Long = 3600,
    @SerialName("refresh_token") val refreshToken: String? = null,
    val scope: String? = null
)

@Serializable
data class SpotifyOEmbedDto(
    val title: String? = null,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    val type: String? = null
)
