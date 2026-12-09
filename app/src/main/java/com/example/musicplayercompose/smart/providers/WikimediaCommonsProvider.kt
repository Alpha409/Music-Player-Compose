package com.example.musicplayercompose.smart.providers

import androidx.core.text.HtmlCompat
import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.DownloadSource
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.UrlValidator
import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Query
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

interface WikimediaCommonsApi {
    @GET("w/api.php?$FILE_INFO&generator=search&gsrnamespace=6")
    suspend fun search(@Query("gsrsearch") query: String, @Query("gsrlimit") limit: Int): CommonsResponse

    @GET("w/api.php?$FILE_INFO")
    suspend fun file(@Query("pageids") pageId: Int): CommonsResponse
}

private const val FILE_INFO =
    "action=query&format=json&formatversion=2&prop=imageinfo&iiprop=url%7Cmime%7Csize%7Csha1%7Cextmetadata" +
        "&iiextmetadatafilter=Artist%7CObjectName%7CLicenseUrl%7CLicenseShortName"

@Serializable
data class CommonsResponse(val query: CommonsQuery? = null, val error: CommonsError? = null) {
    fun pages(): List<CommonsPage> {
        error?.let { throw IOException("Wikimedia Commons returned ${it.code}") }
        return query?.pages.orEmpty()
    }
}

@Serializable
data class CommonsError(val code: String = "unknown error")

@Serializable
data class CommonsQuery(val pages: List<CommonsPage> = emptyList())

@Serializable
data class CommonsPage(
    val pageid: Int? = null,
    val title: String = "",
    val index: Int? = null,
    val imageinfo: List<CommonsFile> = emptyList()
)

@Serializable
data class CommonsFile(
    val url: String = "",
    val descriptionurl: String? = null,
    val mime: String? = null,
    val size: Long? = null,
    val sha1: String? = null,
    val extmetadata: Map<String, CommonsMetadata> = emptyMap()
)

@Serializable
data class CommonsMetadata(val value: String = "")

@Singleton
class WikimediaCommonsProvider @Inject constructor(private val api: WikimediaCommonsApi) : MusicProvider {
    override val id = "wikimedia_commons"
    override val displayName = "Wikimedia Commons"
    override val supportsDownloads = true
    override val isFallbackDownloadSource = true
    override val downloadHosts = setOf("upload.wikimedia.org")

    override suspend fun search(query: SearchQuery, limit: Int): List<OnlineTrack> {
        val terms = query.text.replace(SEARCH_OPERATORS, " ").trim()
        if (terms.isBlank() || limit <= 0) return emptyList()
        return api.search("filetype:audio $terms", limit.coerceAtMost(15)).pages()
            .sortedBy { it.index ?: Int.MAX_VALUE }
            .mapNotNull { page ->
                val pageId = page.pageid ?: return@mapNotNull null
                val file = page.imageinfo.firstOrNull() ?: return@mapNotNull null
                val source = file.downloadSource(AudioQuality.ORIGINAL) ?: return@mapNotNull null
                val title = file.text("ObjectName") ?: page.title.removePrefix("File:")
                    .substringBeforeLast('.').replace('_', ' ').takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                OnlineTrack(
                    provider = id,
                    providerName = displayName,
                    trackId = pageId.toString(),
                    title = title,
                    artist = file.text("Artist") ?: "Unknown artist",
                    pageUrl = file.descriptionurl?.takeIf { UrlValidator.isAllowedHost(it, setOf("commons.wikimedia.org")) },
                    downloadable = true,
                    qualities = listOf(AudioQuality.ORIGINAL),
                    licenseName = file.text("LicenseShortName") ?: licenseLabel(source.licenseUrl),
                    licenseUrl = source.licenseUrl,
                    estimatedBytes = source.expectedBytes
                )
            }
    }

    override suspend fun resolveDownload(trackId: String, quality: AudioQuality): DownloadSource? {
        val pageId = trackId.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val page = api.file(pageId).pages().firstOrNull { it.pageid == pageId }
        return page?.imageinfo?.firstOrNull()?.downloadSource(quality)
    }

    private fun CommonsFile.downloadSource(quality: AudioQuality): DownloadSource? {
        val license = extmetadata["LicenseUrl"]?.value?.trim()?.replaceFirst("http://", "https://")
            ?.takeIf { UrlValidator.isAllowedHost(it, setOf("creativecommons.org")) && isDownloadLicense(it) }
            ?: return null
        if (!UrlValidator.isAllowedHost(url, downloadHosts)) return null
        val mediaType = mime ?: return null
        val extension = FORMATS[mediaType] ?: return null
        return DownloadSource(
            url = url,
            mimeType = if (extension == "ogg") "audio/ogg" else mediaType,
            extension = extension,
            quality = quality,
            expectedBytes = size?.takeIf { it > 0 },
            sha1 = sha1?.takeIf { SHA1.matches(it) }?.lowercase(),
            licenseUrl = license
        )
    }

    private fun CommonsFile.text(key: String): String? = extmetadata[key]?.value?.let {
        HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim().takeIf(String::isNotEmpty)
    }

    private companion object {
        val SEARCH_OPERATORS = Regex("""[:"\\!+|\[\]{}()]""")
        val SHA1 = Regex("[0-9a-fA-F]{40}")
        val FORMATS = mapOf("audio/ogg" to "ogg", "application/ogg" to "ogg", "audio/flac" to "flac", "audio/x-flac" to "flac", "audio/mpeg" to "mp3")
    }
}
