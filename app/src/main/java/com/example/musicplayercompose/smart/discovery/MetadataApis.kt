package com.example.musicplayercompose.smart.discovery

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/** Deezer public API (no key): search, related artists, top tracks, releases and 30 s previews. */
interface DeezerApi {
    @GET("search")
    suspend fun search(@Query("q") q: String, @Query("limit") limit: Int = 25, @Query("order") order: String? = null): DeezerList<DeezerTrack>

    @GET("search/artist")
    suspend fun searchArtist(@Query("q") q: String, @Query("limit") limit: Int = 1): DeezerList<DeezerArtist>

    @GET("search/album")
    suspend fun searchAlbum(@Query("q") q: String, @Query("limit") limit: Int = 10): DeezerList<DeezerAlbum>

    @GET("artist/{id}/related")
    suspend fun related(@Path("id") id: Long, @Query("limit") limit: Int = 10): DeezerList<DeezerArtist>

    @GET("artist/{id}/top")
    suspend fun top(@Path("id") id: Long, @Query("limit") limit: Int = 10): DeezerList<DeezerTrack>

    @GET("artist/{id}/albums")
    suspend fun albums(@Path("id") id: Long, @Query("limit") limit: Int = 10): DeezerList<DeezerAlbum>

    @GET("album/{id}/tracks")
    suspend fun albumTracks(@Path("id") id: Long, @Query("limit") limit: Int = 25): DeezerList<DeezerTrack>

    /** Public playlists: metadata plus the first tracks. */
    @GET("playlist/{id}")
    suspend fun playlist(@Path("id") id: Long): DeezerPlaylist

    @GET("playlist/{id}/tracks")
    suspend fun playlistTracks(@Path("id") id: Long, @Query("index") index: Int, @Query("limit") limit: Int = 100): DeezerList<DeezerTrack>
}

@Serializable
data class DeezerError(val type: String? = null, val message: String? = null, val code: Int? = null)

@Serializable
data class DeezerList<T>(val data: List<T> = emptyList(), val total: Int? = null, val next: String? = null, val error: DeezerError? = null)

@Serializable
data class DeezerCreator(val id: Long? = null, val name: String? = null)

@Serializable
data class DeezerPlaylist(
    val id: Long = 0,
    val title: String = "",
    val description: String? = null,
    @SerialName("nb_tracks") val trackCount: Int = 0,
    @SerialName("picture_medium") val pictureMedium: String? = null,
    val checksum: String? = null,
    val creator: DeezerCreator? = null,
    val error: DeezerError? = null
)

@Serializable
data class DeezerArtist(
    val id: Long,
    val name: String = "",
    @SerialName("picture_medium") val pictureMedium: String? = null,
    @SerialName("picture_big") val pictureBig: String? = null,
    @SerialName("nb_fan") val fans: Int? = null
)

@Serializable
data class DeezerAlbum(
    val id: Long,
    val title: String = "",
    @SerialName("cover_medium") val coverMedium: String? = null,
    @SerialName("cover_big") val coverBig: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("genre_id") val genreId: Int? = null,
    @SerialName("record_type") val recordType: String? = null,
    val artist: DeezerArtist? = null
)

@Serializable
data class DeezerTrack(
    val id: Long,
    val title: String = "",
    @SerialName("title_short") val titleShort: String? = null,
    val duration: Int = 0,
    val rank: Int = 0,
    val preview: String? = null,
    val link: String? = null,
    val artist: DeezerArtist? = null,
    val album: DeezerAlbum? = null,
    @SerialName("release_date") val releaseDate: String? = null
)

/** iTunes Search API (no key): song search and preview availability. */
interface ITunesApi {
    @GET("search")
    suspend fun search(
        @Query("term") term: String,
        @Query("entity") entity: String = "song",
        @Query("attribute") attribute: String? = null,
        @Query("limit") limit: Int = 25,
        @Query("media") media: String = "music"
    ): ITunesResponse
}

@Serializable
data class ITunesResponse(val resultCount: Int = 0, val results: List<ITunesItem> = emptyList())

@Serializable
data class ITunesItem(
    val wrapperType: String? = null,
    val kind: String? = null,
    val trackId: Long? = null,
    val artistName: String? = null,
    val collectionName: String? = null,
    val trackName: String? = null,
    val previewUrl: String? = null,
    val artworkUrl100: String? = null,
    val trackTimeMillis: Long? = null,
    val releaseDate: String? = null,
    val primaryGenreName: String? = null,
    val trackViewUrl: String? = null
)

/** MusicBrainz (no key, 1 request/second): artist tags used as genres when Spotify returns none. */
interface MusicBrainzApi {
    @GET("ws/2/artist")
    suspend fun searchArtist(@Query("query") query: String, @Query("limit") limit: Int = 1, @Query("fmt") fmt: String = "json"): MbArtistSearch
}

@Serializable
data class MbArtistSearch(val artists: List<MbArtist> = emptyList())

@Serializable
data class MbArtist(
    val id: String,
    val name: String = "",
    val score: Int? = null,
    val country: String? = null,
    val tags: List<MbTag> = emptyList(),
    val genres: List<MbTag> = emptyList()
)

@Serializable
data class MbTag(val name: String = "", val count: Int = 0)
