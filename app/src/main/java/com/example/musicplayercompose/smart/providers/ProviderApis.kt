package com.example.musicplayercompose.smart.providers

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Jamendo API v3 — Creative Commons music whose artists allow free downloads. Each track carries
 * `audiodownload_allowed`; the provider refuses to download when it is false.
 */
interface JamendoApi {
    @GET("v3.0/tracks/")
    suspend fun tracks(
        @Query("client_id") clientId: String,
        @Query("format") format: String = "json",
        @Query("limit") limit: Int = 20,
        @Query("search") search: String? = null,
        @Query("namesearch") nameSearch: String? = null,
        @Query("artist_name") artistName: String? = null,
        @Query("album_name") albumName: String? = null,
        @Query("fuzzytags") fuzzyTags: String? = null,
        @Query("order") order: String? = null,
        @Query("id") id: String? = null,
        @Query("include") include: String = "musicinfo licenses stats",
        @Query("audioformat") audioFormat: String = "mp32",
        @Query("audiodlformat") audioDownloadFormat: String? = null,
        @Query("imagesize") imageSize: Int = 300
    ): JamendoResponse
}

@Serializable
data class JamendoHeaders(
    val status: String = "",
    val code: Int = 0,
    @SerialName("error_message") val errorMessage: String? = null,
    @SerialName("results_count") val resultsCount: Int = 0
)

@Serializable
data class JamendoResponse(val headers: JamendoHeaders = JamendoHeaders(), val results: List<JamendoTrack> = emptyList())

@Serializable
data class JamendoTags(val genres: List<String> = emptyList(), val vartags: List<String> = emptyList())

@Serializable
data class JamendoMusicInfo(val lang: String? = null, val tags: JamendoTags? = null)

@Serializable
data class JamendoStats(@SerialName("rate_downloads_total") val downloads: Int? = null, @SerialName("listened_total") val listened: Int? = null)

@Serializable
data class JamendoTrack(
    val id: String,
    val name: String = "",
    val duration: Int = 0,
    @SerialName("artist_name") val artistName: String = "",
    @SerialName("album_name") val albumName: String? = null,
    @SerialName("album_image") val albumImage: String? = null,
    val image: String? = null,
    val audio: String? = null,
    @SerialName("audiodownload") val audioDownload: String? = null,
    @SerialName("audiodownload_allowed") val audioDownloadAllowed: Boolean = false,
    @SerialName("license_ccurl") val licenseUrl: String? = null,
    @SerialName("releasedate") val releaseDate: String? = null,
    @SerialName("shareurl") val shareUrl: String? = null,
    @SerialName("musicinfo") val musicInfo: JamendoMusicInfo? = null,
    val stats: JamendoStats? = null
)

/** Internet Archive: public-domain and Creative Commons audio, with per-file checksums. */
interface InternetArchiveApi {
    @GET("advancedsearch.php")
    suspend fun search(
        @Query("q") query: String,
        @Query("fl[]") fields: List<String> = listOf("identifier", "title", "creator", "licenseurl", "subject", "year", "downloads"),
        @Query("rows") rows: Int = 10,
        @Query("page") page: Int = 1,
        @Query("sort[]") sort: String? = null,
        @Query("output") output: String = "json"
    ): IaSearchResponse

    @GET("metadata/{identifier}")
    suspend fun metadata(@Path("identifier") identifier: String): IaMetadata
}

@Serializable
data class IaSearchResponse(val response: IaSearchBody? = null)

@Serializable
data class IaSearchBody(val numFound: Int = 0, val docs: List<IaDoc> = emptyList())

@Serializable
data class IaDoc(
    val identifier: String,
    val title: JsonElement? = null,
    val creator: JsonElement? = null,
    val licenseurl: String? = null,
    val subject: JsonElement? = null,
    val year: JsonElement? = null,
    val downloads: Int? = null
)

@Serializable
data class IaMetadata(val metadata: IaItemMeta? = null, val files: List<IaFile> = emptyList(), @SerialName("is_dark") val isDark: Boolean = false)

@Serializable
data class IaItemMeta(
    val identifier: String? = null,
    val title: JsonElement? = null,
    val creator: JsonElement? = null,
    val licenseurl: String? = null,
    val date: String? = null,
    val year: JsonElement? = null,
    val subject: JsonElement? = null,
    @SerialName("access-restricted-item") val accessRestricted: String? = null
)

@Serializable
data class IaFile(
    val name: String,
    val source: String? = null,
    val format: String? = null,
    val size: String? = null,
    val length: String? = null,
    val sha1: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val creator: String? = null,
    val album: String? = null,
    val track: String? = null,
    val original: String? = null,
    val private: String? = null
)
