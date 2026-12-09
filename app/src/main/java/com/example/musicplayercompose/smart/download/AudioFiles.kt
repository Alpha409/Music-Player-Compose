package com.example.musicplayercompose.smart.download

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Post-download checks (SRS 8: downloaded files should be validated). */
object AudioFileValidator {

    sealed interface Result {
        data object Valid : Result
        data class Invalid(val reason: String, val retryable: Boolean) : Result
    }

    /** Detects the container from magic bytes; null when it isn't a recognised audio file. */
    fun sniff(header: ByteArray): String? {
        fun at(offset: Int, text: String) = header.size >= offset + text.length &&
            text.indices.all { header[offset + it] == text[it].code.toByte() }
        return when {
            at(0, "ID3") -> "mp3"
            header.size >= 2 && header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0 -> "mp3"
            at(0, "fLaC") -> "flac"
            at(0, "OggS") -> "ogg"
            header.take(4) == listOf(0x1A.toByte(), 0x45.toByte(), 0xDF.toByte(), 0xA3.toByte()) -> "webm"
            at(4, "ftyp") -> "m4a"
            at(0, "RIFF") && at(8, "WAVE") -> "wav"
            else -> null
        }
    }

    fun hasId3v2(file: File): Boolean = readHeader(file, 3).let { it.size == 3 && String(it, Charsets.ISO_8859_1) == "ID3" }

    fun validate(file: File, expectedExtension: String, expectedBytes: Long?, sha1: String?): Result {
        if (!file.exists() || file.length() < MIN_AUDIO_BYTES) return Result.Invalid("Downloaded file is empty or truncated", retryable = true)
        if (expectedBytes != null && file.length() != expectedBytes) return Result.Invalid("Downloaded size doesn't match", retryable = true)
        val kind = sniff(readHeader(file, 16)) ?: return Result.Invalid("The downloaded file isn't an audio file", retryable = false)
        val compatible = kind == expectedExtension || (kind == "m4a" && expectedExtension in setOf("m4a", "mp4", "aac"))
        if (!compatible) return Result.Invalid("Expected $expectedExtension audio but received $kind", retryable = false)
        if (sha1 != null && !digest(file, "SHA-1").equals(sha1, ignoreCase = true)) {
            return Result.Invalid("Checksum mismatch — the file was corrupted in transit", retryable = true)
        }
        return Result.Valid
    }

    fun sha256(file: File): String = digest(file, "SHA-256")

    fun digest(file: File, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readHeader(file: File, size: Int): ByteArray =
        runCatching { FileInputStream(file).use { input -> ByteArray(size).let { buf -> buf.copyOf(input.read(buf).coerceAtLeast(0)) } } }
            .getOrDefault(ByteArray(0))

    private const val MIN_AUDIO_BYTES = 1024L
}

/**
 * Minimal ID3v2.3 writer, used to tag MP3s that arrive without metadata so the song shows correct title,
 * artist, album and artwork in the library (SRS 3.5). Files that already carry an ID3v2 tag are left alone:
 * the provider's own tags are usually better.
 */
object Id3Tagger {

    fun buildTag(
        title: String?,
        artist: String?,
        album: String?,
        year: Int? = null,
        artwork: ByteArray? = null,
        artworkMime: String = "image/jpeg"
    ): ByteArray {
        val frames = ByteArrayOutputStream()
        title?.takeIf { it.isNotBlank() }?.let { frames.write(textFrame("TIT2", it)) }
        artist?.takeIf { it.isNotBlank() }?.let { frames.write(textFrame("TPE1", it)) }
        album?.takeIf { it.isNotBlank() }?.let { frames.write(textFrame("TALB", it)) }
        year?.let { frames.write(textFrame("TYER", it.toString())) }
        if (artwork != null && artwork.isNotEmpty() && artwork.size <= MAX_ARTWORK_BYTES) {
            val body = ByteArrayOutputStream().apply {
                write(0x00) // ISO-8859-1 for the description
                write(artworkMime.toByteArray(Charsets.ISO_8859_1)); write(0x00)
                write(0x03) // front cover
                write(0x00) // empty description
                write(artwork)
            }.toByteArray()
            frames.write(frame("APIC", body))
        }
        val payload = frames.toByteArray()
        val header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0) + synchsafe(payload.size)
        return header + payload
    }

    /** UTF-16 with BOM so Urdu, Hindi and other non-Latin titles survive. */
    private fun textFrame(id: String, value: String): ByteArray {
        val body = byteArrayOf(0x01, 0xFF.toByte(), 0xFE.toByte()) + value.toByteArray(Charsets.UTF_16LE)
        return frame(id, body)
    }

    private fun frame(id: String, body: ByteArray): ByteArray {
        val size = body.size
        val header = id.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(
            (size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte(), 0, 0
        )
        return header + body
    }

    fun synchsafe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte()
    )

    private const val MAX_ARTWORK_BYTES = 1_000_000
}
