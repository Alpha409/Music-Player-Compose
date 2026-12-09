package com.example.musicplayercompose.smart.importing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Query

/** YouTube's public oEmbed endpoint (no key): title and channel of a video, used for shared song links. */
interface YouTubeOEmbedApi {
    @GET("oembed")
    suspend fun oembed(@Query("url") url: String, @Query("format") format: String = "json"): YouTubeOEmbedDto
}

@Serializable
data class YouTubeOEmbedDto(
    val title: String? = null,
    @SerialName("author_name") val authorName: String? = null,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null
)
