package com.example.musicplayercompose.smart

import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.download.AudioFileValidator
import com.example.musicplayercompose.smart.download.Id3Tagger
import com.example.musicplayercompose.smart.download.LocalMusicWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun header(text: String, size: Int = 16) = text.toByteArray(Charsets.ISO_8859_1).copyOf(size)

    @Test fun `containers are recognised from magic bytes`() {
        assertEquals("mp3", AudioFileValidator.sniff(header("ID3")))
        assertEquals("mp3", AudioFileValidator.sniff(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0, 0)))
        assertEquals("flac", AudioFileValidator.sniff(header("fLaC")))
        assertEquals("ogg", AudioFileValidator.sniff(header("OggS")))
        assertEquals("m4a", AudioFileValidator.sniff(header("\u0000\u0000\u0000 ftypM4A ")))
        assertEquals("wav", AudioFileValidator.sniff(header("RIFF\u0000\u0000\u0000\u0000WAVE")))
        assertNull(AudioFileValidator.sniff(header("<html>")))
    }

    @Test fun `validation checks type, size and checksum`() {
        val file = tmp.newFile("x.mp3")
        file.writeBytes(header("ID3", 4096))
        assertEquals(AudioFileValidator.Result.Valid, AudioFileValidator.validate(file, "mp3", 4096, null))
        val sha1 = AudioFileValidator.digest(file, "SHA-1")
        assertEquals(AudioFileValidator.Result.Valid, AudioFileValidator.validate(file, "mp3", null, sha1.uppercase()))
        assertTrue(AudioFileValidator.validate(file, "mp3", null, "0".repeat(40)) is AudioFileValidator.Result.Invalid)
        assertTrue(AudioFileValidator.validate(file, "flac", null, null) is AudioFileValidator.Result.Invalid)
        assertTrue(AudioFileValidator.validate(file, "mp3", 10, null) is AudioFileValidator.Result.Invalid)

        val page = tmp.newFile("page.mp3").apply { writeBytes(header("<!doctype html>", 4096)) }
        val invalid = AudioFileValidator.validate(page, "mp3", null, null) as AudioFileValidator.Result.Invalid
        assertTrue(!invalid.retryable)
    }

    @Test fun `id3 tag has a valid header, synchsafe size and unicode frames`() {
        val tag = Id3Tagger.buildTag("دل دیاں گلاں", "Atif Aslam", "Album", 2020, artwork = byteArrayOf(1, 2, 3))
        assertEquals("ID3", String(tag.copyOfRange(0, 3), Charsets.ISO_8859_1))
        assertEquals(3, tag[3].toInt())
        val size = (tag[6].toInt() shl 21) or (tag[7].toInt() shl 14) or (tag[8].toInt() shl 7) or tag[9].toInt()
        assertEquals(tag.size - 10, size)
        val text = String(tag, Charsets.ISO_8859_1)
        listOf("TIT2", "TPE1", "TALB", "TYER", "APIC").forEach { assertTrue("missing $it", text.contains(it)) }
        // TIT2 body: encoding byte 0x01, UTF-16LE BOM, then the title.
        val at = text.indexOf("TIT2")
        val frameSize = ((tag[at + 4].toInt() and 0xFF) shl 24) or ((tag[at + 5].toInt() and 0xFF) shl 16) or
            ((tag[at + 6].toInt() and 0xFF) shl 8) or (tag[at + 7].toInt() and 0xFF)
        val body = tag.copyOfRange(at + 10, at + 10 + frameSize)
        assertArrayEquals(byteArrayOf(0x01, 0xFF.toByte(), 0xFE.toByte()), body.copyOfRange(0, 3))
        assertEquals("دل دیاں گلاں", String(body, 3, body.size - 3, Charsets.UTF_16LE))
        assertArrayEquals(byteArrayOf(0, 0, 1, 0x7F), Id3Tagger.synchsafe(255))
    }

    @Test fun `file names are made safe for every filesystem`() {
        assertEquals("AC DC - Back In Black", LocalMusicWriter.sanitize("AC/DC - Back: In \"Black\""))
        assertEquals("Track", LocalMusicWriter.sanitize("///"))
        assertTrue(LocalMusicWriter.sanitize("x".repeat(500)).length <= 120)
    }

    @Test fun `size estimates scale with quality and duration`() {
        assertTrue(AudioQuality.LOW.estimateBytes(240_000) < AudioQuality.HIGH.estimateBytes(240_000))
        assertEquals(AudioQuality.NORMAL.estimateBytes(null), AudioQuality.NORMAL.estimateBytes(AudioQuality.DEFAULT_DURATION_MS))
    }
}
