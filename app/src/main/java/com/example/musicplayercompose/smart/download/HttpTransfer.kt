package com.example.musicplayercompose.smart.download

import com.example.musicplayercompose.smart.core.UrlValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** Thrown for transfer problems; [retryable] separates network blips from permanent refusals. */
class TransferException(message: String, val retryable: Boolean) : IOException(message)

data class TransferProgress(val downloadedBytes: Long, val totalBytes: Long?, val bytesPerSecond: Long)

data class TransferResult(val file: File, val bytes: Long, val contentType: String?)

/**
 * Resumable HTTPS transfer into a partial file (SRS 3.5 / 8 reliability). Uses HTTP Range to continue after
 * pauses, network loss or process death; a server that ignores Range restarts cleanly from zero. The partial file
 * is private to the app, so an interrupted download never touches the user's library. Pure JVM: unit-tested
 * against MockWebServer.
 */
class HttpTransfer(
    private val client: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Decides whether a URL (initial or after redirects) may be fetched. Tests relax it for MockWebServer. */
    private val urlPolicy: (url: String, allowedHosts: Set<String>) -> Boolean = { url, hosts -> UrlValidator.isAllowedHost(url, hosts) }
) {
    suspend fun download(
        url: String,
        target: File,
        allowedHosts: Set<String>,
        expectedBytes: Long? = null,
        progressIntervalMs: Long = 500,
        preferRangeRequests: Boolean = false,
        onProgress: suspend (TransferProgress) -> Unit = {}
    ): TransferResult = withContext(Dispatchers.IO) {
        if (!urlPolicy(url, allowedHosts)) throw TransferException("Blocked download URL", retryable = false)
        target.parentFile?.mkdirs()

        var existing = if (target.exists()) target.length() else 0L
        if (expectedBytes != null && existing > expectedBytes) {
            target.delete()
            existing = 0
        }
        if (expectedBytes != null && existing == expectedBytes && existing > 0) {
            return@withContext TransferResult(target, existing, null)
        }

        val request = Request.Builder().url(url).apply {
            if (preferRangeRequests) {
                val end = expectedBytes?.takeIf { it > 0 }?.minus(1)
                header("Range", "bytes=$existing-${end ?: ""}")
            } else if (existing > 0) {
                header("Range", "bytes=$existing-")
            }
            header("Accept-Encoding", "identity")
        }.build()
        val call = client.newCall(request)
        // A blocked socket read ignores coroutine cancellation, so a sibling coroutine cancels the HTTP call as soon
        // as this transfer is cancelled (pause, cancel, worker stop). The read then fails immediately.
        val watcher = launch {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }

        try {
            call.execute().use { response ->
                // Redirects must stay on the provider's hosts too.
                if (!urlPolicy(response.request.url.toString(), allowedHosts)) {
                    throw TransferException("Download was redirected to an unexpected site", retryable = false)
                }
                val append: Boolean = when (response.code) {
                    206 -> {
                        val start = response.header("Content-Range")?.let { Regex("bytes (\\d+)-").find(it)?.groupValues?.get(1)?.toLongOrNull() }
                        start == null || start == existing
                    }
                    200 -> false
                    416 -> return@withContext if (existing > 0 && (expectedBytes == null || existing == expectedBytes)) {
                        TransferResult(target, existing, null)
                    } else {
                        target.delete()
                        throw TransferException("Server rejected the resume request", retryable = true)
                    }
                    408, 425, 429, in 500..599 -> throw TransferException("Server busy (${response.code})", retryable = true)
                    401, 403 -> throw TransferException("The provider refused the download (${response.code})", retryable = false)
                    404, 410 -> throw TransferException("The file is no longer available", retryable = false)
                    else -> throw TransferException("Unexpected server response (${response.code})", retryable = false)
                }
                if (response.code == 206 && !append) {
                    // Range answered from a different offset: restart from scratch.
                    target.delete()
                    throw TransferException("Resume offset mismatch", retryable = true)
                }

                val contentType = response.header("Content-Type")
                if (contentType != null && (contentType.startsWith("text/html") || contentType.startsWith("application/json"))) {
                    throw TransferException("The provider returned a web page instead of audio", retryable = false)
                }

                val body = response.body ?: throw TransferException("Empty response", retryable = true)
                val start = if (append) existing else 0L
                val total = body.contentLength().takeIf { it >= 0 }?.let { it + start } ?: expectedBytes
                if (total != null && total > MAX_FILE_BYTES) throw TransferException("File is too large", retryable = false)

                var downloaded = start
                var lastReportAt = clock()
                var lastReportBytes = downloaded
                var speed = 0L
                FileOutputStream(target, append).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded > MAX_FILE_BYTES) throw TransferException("File is too large", retryable = false)
                            val now = clock()
                            if (now - lastReportAt >= progressIntervalMs) {
                                val instant = (downloaded - lastReportBytes) * 1000 / (now - lastReportAt).coerceAtLeast(1)
                                speed = if (speed == 0L) instant else (speed * 0.6 + instant * 0.4).toLong()
                                onProgress(TransferProgress(downloaded, total, speed))
                                lastReportAt = now
                                lastReportBytes = downloaded
                            }
                        }
                    }
                }
                onProgress(TransferProgress(downloaded, total, speed))
                if (total != null && downloaded < total) throw TransferException("Connection closed early", retryable = true)
                if (expectedBytes != null && downloaded != expectedBytes) {
                    target.delete()
                    throw TransferException("Downloaded size doesn't match the provider's", retryable = true)
                }
                TransferResult(target, downloaded, contentType)
            }
        } catch (e: IOException) {
            // A cancelled call fails with "Socket closed"/"Canceled"; report it as the cancellation it is.
            if (!coroutineContext.isActive) throw kotlinx.coroutines.CancellationException("Transfer cancelled").apply { initCause(e) }
            throw e
        } finally {
            watcher.cancel()
        }
    }

    companion object {
        const val MAX_FILE_BYTES = 1_500_000_000L
        private const val BUFFER_SIZE = 64 * 1024
    }
}
