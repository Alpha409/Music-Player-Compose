package com.example.musicplayercompose.smart

import com.example.musicplayercompose.smart.download.HttpTransfer
import com.example.musicplayercompose.smart.download.TransferException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HttpTransferTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val payload = ByteArray(200_000) { (it % 251).toByte() }
    private val hosts = setOf("localhost")

    // MockWebServer is plain HTTP on localhost; production uses UrlValidator (HTTPS + provider hosts only).
    private val transfer = HttpTransfer(OkHttpClient(), urlPolicy = { url, _ -> url.startsWith(server.url("/").toString()) })

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() = server.shutdown()

    private fun body(bytes: ByteArray) = Buffer().write(bytes)

    @Test fun `downloads a whole file and reports progress`() = runBlocking {
        server.enqueue(MockResponse().setBody(body(payload)).setHeader("Content-Type", "audio/mpeg"))
        val target = tmp.newFile("a.part").apply { delete() }
        var last = 0L
        val result = transfer.download(server.url("/a.mp3").toString(), target, hosts, expectedBytes = payload.size.toLong(), progressIntervalMs = 0) { last = it.downloadedBytes }
        assertEquals(payload.size.toLong(), result.bytes)
        assertEquals(payload.size.toLong(), last)
        assertArrayEquals(payload, target.readBytes())
    }

    @Test fun `resumes a partial file with an HTTP range request`() = runBlocking {
        val target = tmp.newFile("b.part")
        target.writeBytes(payload.copyOfRange(0, 50_000))
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 50000-${payload.size - 1}/${payload.size}")
                .setBody(body(payload.copyOfRange(50_000, payload.size)))
        )
        transfer.download(server.url("/b.mp3").toString(), target, hosts, expectedBytes = payload.size.toLong())
        assertEquals("bytes=50000-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(payload, target.readBytes())
    }

    @Test fun `requests a bounded range for a new file when preferred`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-${payload.size - 1}/${payload.size}")
                .setBody(body(payload))
        )
        val target = tmp.newFile("bounded.part")
        transfer.download(
            server.url("/audio.m4a").toString(), target, hosts,
            expectedBytes = payload.size.toLong(), preferRangeRequests = true
        )
        assertEquals("bytes=0-${payload.size - 1}", server.takeRequest().getHeader("Range"))
        assertArrayEquals(payload, target.readBytes())
    }

    @Test fun `restarts from zero when the server ignores the range`() = runBlocking {
        val target = tmp.newFile("c.part")
        target.writeBytes(ByteArray(10_000) { 7 })
        server.enqueue(MockResponse().setBody(body(payload)))
        transfer.download(server.url("/c.mp3").toString(), target, hosts)
        assertArrayEquals(payload, target.readBytes())
    }

    @Test fun `connection dropped mid-transfer is retryable and keeps the partial data`() = runBlocking {
        val target = tmp.newFile("d.part").apply { delete() }
        server.enqueue(MockResponse().setBody(body(payload)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        try {
            transfer.download(server.url("/d.mp3").toString(), target, hosts)
            fail("expected failure")
        } catch (e: java.io.IOException) {
            if (e is TransferException) assertTrue(e.retryable)
        }
        assertTrue(target.length() < payload.size)
    }

    @Test fun `web pages and refusals are not saved as audio`() = runBlocking {
        server.enqueue(MockResponse().setBody("<html>login</html>").setHeader("Content-Type", "text/html"))
        val target = tmp.newFile("e.part").apply { delete() }
        val e = runCatching { transfer.download(server.url("/e").toString(), target, hosts) }.exceptionOrNull() as TransferException
        assertFalse(e.retryable)

        server.enqueue(MockResponse().setResponseCode(403))
        val refused = runCatching { transfer.download(server.url("/f").toString(), target, hosts) }.exceptionOrNull() as TransferException
        assertFalse(refused.retryable)

        server.enqueue(MockResponse().setResponseCode(503))
        val busy = runCatching { transfer.download(server.url("/g").toString(), target, hosts) }.exceptionOrNull() as TransferException
        assertTrue(busy.retryable)
    }

    @Test fun `size mismatch with the provider is rejected`() = runBlocking {
        server.enqueue(MockResponse().setBody(body(payload)))
        val target = tmp.newFile("h.part").apply { delete() }
        val e = runCatching { transfer.download(server.url("/h").toString(), target, hosts, expectedBytes = 123L) }.exceptionOrNull()
        assertTrue(e is TransferException)
        assertFalse(target.exists())
    }

    @Test fun `cancelling a stalled transfer returns promptly`() = runBlocking {
        // The server never answers: the client blocks reading headers (60 s timeout) unless the call itself is cancelled.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val slowClient = OkHttpClient.Builder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
        val slow = HttpTransfer(slowClient, urlPolicy = { _, _ -> true })
        val target = tmp.newFile("slow.part").apply { delete() }
        val started = System.currentTimeMillis()
        val job = launch(Dispatchers.Default) { slow.download(server.url("/slow").toString(), target, hosts) }
        delay(500)
        job.cancelAndJoin()
        assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 3_000)
    }

    @Test fun `blocked urls are never requested`() = runBlocking {
        val strict = HttpTransfer(OkHttpClient())
        val e = runCatching { strict.download(server.url("/x").toString(), tmp.newFile("x.part"), setOf("archive.org")) }.exceptionOrNull()
        assertTrue(e is TransferException)
        assertEquals(0, server.requestCount)
    }
}
