package com.example.musicplayercompose.smart.youtube

import com.example.musicplayercompose.smart.core.UrlValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest

data class YouTubeTrack(val id: String, val title: String, val artist: String?, val durationMs: Long?)
data class YouTubePlaylist(val name: String, val description: String?, val owner: String?, val tracks: List<YouTubeTrack>)
data class YouTubeAudio(val url: String, val extension: String, val size: Long?)

@Singleton
class YouTubeClient @Inject constructor(client: OkHttpClient) {
    private val youtube = ServiceList.YouTube
    private val extractorClient = client.newBuilder()
        .addNetworkInterceptor { chain ->
            if (!UrlValidator.isAllowedHost(chain.request().url.toString(), METADATA_HOSTS)) {
                throw IOException("Blocked an unexpected YouTube address")
            }
            chain.proceed(chain.request())
        }
        .build()
    private val probeClient = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            if (!UrlValidator.isAllowedHost(chain.request().url.toString(), AUDIO_HOSTS)) {
                throw IOException("Blocked an unexpected YouTube audio address")
            }
            chain.proceed(chain.request())
        }
        .build()

    init {
        NewPipe.init(object : Downloader() {
            override fun execute(request: ExtractorRequest): Response {
                val method = request.httpMethod()
                val body = request.dataToSend()?.toRequestBody()
                    ?: if (method == "POST") ByteArray(0).toRequestBody() else null
                val call = Request.Builder().url(request.url()).method(method, body)
                request.headers().forEach { (name, values) ->
                    values.forEach { call.addHeader(name, it) }
                }
                return extractorClient.newCall(call.build()).execute().use { reply ->
                    Response(
                        reply.code, reply.message, reply.headers.toMultimap(),
                        reply.body?.string().orEmpty(), reply.request.url.toString()
                    )
                }
            }
        })
    }

    suspend fun search(text: String, limit: Int): List<YouTubeTrack> = extract("search YouTube") {
        val query = youtube.searchQHFactory.fromQuery(
            text, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), ""
        )
        SearchInfo.getInfo(youtube, query).relatedItems.asSequence()
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { it.toTrack() }
            .take(limit)
            .toList()
    }

    suspend fun playlist(id: String): YouTubePlaylist {
        val url = "https://www.youtube.com/playlist?list=$id"
        val info = extract("read the YouTube playlist") { PlaylistInfo.getInfo(youtube, url) }
        val tracks = info.relatedItems.mapNotNull { it.toTrack() }.toMutableList()
        val visited = HashSet<Triple<String?, String?, ByteString?>>()
        var next: Page? = info.nextPage
        while (Page.isValid(next)) {
            val page = checkNotNull(next)
            if (!visited.add(Triple(page.url, page.id, page.body?.toByteString()))) {
                throw IOException("YouTube repeated a playlist page")
            }
            val result = extract("read the next YouTube playlist page") { PlaylistInfo.getMoreItems(youtube, url, page) }
            tracks += result.items.mapNotNull { it.toTrack() }
            next = result.nextPage
        }
        return YouTubePlaylist(info.name, info.description?.content(), info.uploaderName, tracks)
    }

    suspend fun audio(id: String): YouTubeAudio? = extract("read YouTube audio") {
        val stream = youtube.getStreamExtractor("https://www.youtube.com/watch?v=$id")
        try {
            stream.fetchPage()
        } catch (_: ContentNotAvailableException) {
            return@extract null
        }
        if (stream.streamType !in ON_DEMAND_TYPES) return@extract null
        val sources = stream.audioStreams.orEmpty()
            .filter {
                it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP &&
                    (it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL)
            }
            .sortedByDescending { it.bitrate.takeIf { rate -> rate > 0 } ?: it.averageBitrate * 1_000 }
        for (source in sources) {
            val extension = when (source.format) {
                MediaFormat.M4A -> "m4a"
                MediaFormat.WEBMA, MediaFormat.WEBMA_OPUS -> "webm"
                else -> continue
            }
            val url = source.content
            if (!UrlValidator.isAllowedHost(url, AUDIO_HOSTS)) continue
            val size = source.itagItem?.contentLength?.takeIf { it > 0 }
            try {
                val request = Request.Builder().url(url)
                    .header("Range", "bytes=0-1023").header("Accept-Encoding", "identity").build()
                probeClient.newCall(request).execute().use { response ->
                    if (response.code == 206 || response.code == 200) {
                        val total = response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                        return@extract YouTubeAudio(url, extension, total ?: size)
                    }
                }
            } catch (_: IOException) {
                // Try the next stream when this one cannot be reached.
            }
        }
        null
    }

    private fun StreamInfoItem.toTrack(): YouTubeTrack? {
        if (streamType !in ON_DEMAND_TYPES || name.isBlank()) return null
        val id = try {
            youtube.streamLHFactory.getId(url)
        } catch (_: ExtractionException) {
            return null
        }
        if (!VIDEO_ID.matches(id)) return null
        return YouTubeTrack(id, name, uploaderName, duration.takeIf { it > 0 }?.times(1_000))
    }

    private suspend fun <T> extract(action: String, block: () -> T): T {
        currentCoroutineContext().ensureActive()
        return runInterruptible(Dispatchers.IO) {
            try {
                block()
            } catch (e: ExtractionException) {
                throw IOException("Couldn't $action on this device", e)
            }
        }
    }

    private companion object {
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        val METADATA_HOSTS = setOf("youtube.com", "youtubei.googleapis.com", "ytimg.com", "googlevideo.com")
        val AUDIO_HOSTS = setOf("googlevideo.com")
        val ON_DEMAND_TYPES = setOf(StreamType.VIDEO_STREAM, StreamType.AUDIO_STREAM)
    }
}
