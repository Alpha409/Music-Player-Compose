package com.example.musicplayercompose.smart.providers

import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.DownloadSource
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.network.asFirstString
import com.example.musicplayercompose.smart.network.asStringList
import com.example.musicplayercompose.smart.network.asYear
import com.example.musicplayercompose.smart.network.parseDurationMs
import com.example.musicplayercompose.smart.network.parseYear
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Internet Archive audio published under Creative Commons or in the public domain. Search is restricted to
 * items carrying such a licence URL; restricted/dark items and private files are skipped. Files come with a
 * SHA-1 that the download engine verifies.
 */
@Singleton
class InternetArchiveProvider @Inject constructor(private val api: InternetArchiveApi) : MusicProvider {

    override val id = ID
    override val displayName = "Internet Archive"
    override val supportsDownloads = true
    override val downloadHosts = setOf("archive.org")

    override suspend fun search(query: SearchQuery, limit: Int): List<OnlineTrack> {
        if (query.text.isBlank()) return emptyList()
        val docs = api.search(buildQuery(query), rows = ITEM_LIMIT, sort = "downloads desc").response?.docs.orEmpty()
        return expand(docs, limit) { tracks -> rankForQuery(tracks, query) }
    }

    override suspend fun byTags(tags: List<String>, limit: Int): List<OnlineTrack> {
        if (tags.isEmpty()) return emptyList()
        val subjects = tags.take(4).joinToString(" OR ") { "\"${escape(it)}\"" }
        val docs = api.search("subject:($subjects) AND $LICENSED_AUDIO", rows = ITEM_LIMIT, sort = "downloads desc").response?.docs.orEmpty()
        return expand(docs, limit) { it.take(2) }
    }

    override suspend fun resolveDownload(trackId: String, quality: AudioQuality): DownloadSource? {
        val identifier = trackId.substringBefore('/')
        val fileName = trackId.substringAfter('/', "")
        if (identifier.isEmpty() || fileName.isEmpty()) return null
        val meta = api.metadata(identifier)
        if (!isAccessible(meta) || !isDownloadLicense(meta.metadata?.licenseurl)) return null
        val track = extractTracks(identifier, meta, Int.MAX_VALUE).firstOrNull { it.original.name == fileName } ?: return null
        val file = track.fileFor(quality)
        val format = formatOf(file) ?: return null
        return DownloadSource(
            url = "https://archive.org/download/${encodePath(identifier)}/${encodePath(file.name)}",
            mimeType = format.mime,
            extension = format.extension,
            quality = quality,
            expectedBytes = file.size?.toLongOrNull(),
            sha1 = file.sha1?.lowercase(),
            licenseUrl = meta.metadata?.licenseurl
        )
    }

    private suspend fun expand(docs: List<IaDoc>, limit: Int, pick: (List<OnlineTrack>) -> List<OnlineTrack>): List<OnlineTrack> =
        coroutineScope {
            docs.filter { isDownloadLicense(it.licenseurl) }
                .take(METADATA_FETCHES)
                .map { doc ->
                    async {
                        runCatching {
                            val meta = api.metadata(doc.identifier)
                            if (!isAccessible(meta) || !isDownloadLicense(meta.metadata?.licenseurl)) emptyList()
                            else pick(extractTracks(doc.identifier, meta, MAX_TRACKS_PER_ITEM).map { it.toOnlineTrack(meta) })
                        }.getOrDefault(emptyList())
                    }
                }
                .awaitAll()
                .flatten()
                .take(limit)
        }

    private fun rankForQuery(tracks: List<OnlineTrack>, query: SearchQuery): List<OnlineTrack> {
        val wanted = TextNormalizer.tokens(TextNormalizer.title(query.title ?: query.text))
        if (wanted.isEmpty()) return tracks.take(3)
        val scored = tracks.map { t ->
            val have = TextNormalizer.tokens(TextNormalizer.title(t.title)) + TextNormalizer.tokens(TextNormalizer.basic(t.artist))
            t to wanted.count { it in have }
        }
        val matching = scored.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        return (matching.ifEmpty { tracks }).take(3)
    }

    private fun ArchiveTrack.toOnlineTrack(meta: IaMetadata): OnlineTrack {
        val license = meta.metadata?.licenseurl
        return OnlineTrack(
            provider = ID,
            providerName = displayName,
            trackId = "$identifier/${original.name}",
            title = title,
            artist = artist,
            album = album,
            artworkUrl = "https://archive.org/services/img/${encodePath(identifier)}",
            durationMs = durationMs,
            previewUrl = fileFor(AudioQuality.LOW).let { f ->
                if (formatOf(f)?.extension == "mp3") "https://archive.org/download/${encodePath(identifier)}/${encodePath(f.name)}" else null
            },
            pageUrl = "https://archive.org/details/${encodePath(identifier)}",
            genres = subjects.take(5),
            releaseYear = year,
            downloadable = true,
            qualities = availableQualities(),
            licenseName = licenseLabel(license),
            licenseUrl = license,
            estimatedBytes = fileFor(AudioQuality.NORMAL).size?.toLongOrNull()
        )
    }

    companion object {
        const val ID = "internet_archive"
        private const val ITEM_LIMIT = 12
        private const val METADATA_FETCHES = 8
        private const val MAX_TRACKS_PER_ITEM = 40
        private const val LICENSED_AUDIO =
            "mediatype:(audio) AND (licenseurl:*creativecommons.org* OR licenseurl:*publicdomain*) " +
                "AND -collection:(podcasts OR radioprograms OR audio_bookspoetry OR librivoxaudio)"

        private val luceneSpecial = Regex("[+\\-!(){}\\[\\]^\"~*?:\\\\/&|]")

        fun escape(value: String): String = value.replace(luceneSpecial, " ").replace(Regex("\\s+"), " ").trim()

        fun buildQuery(query: SearchQuery): String {
            val text = escape(query.text)
            val base = when {
                query.isStructured -> "title:(${escape(query.title!!)}) AND creator:(${escape(query.artist!!)})"
                query.field == SearchField.TITLE || query.field == SearchField.ALBUM -> "title:($text)"
                query.field == SearchField.ARTIST -> "creator:($text)"
                else -> "($text)"
            }
            return "$base AND $LICENSED_AUDIO"
        }

        fun encodePath(value: String): String =
            value.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

        fun isAccessible(meta: IaMetadata): Boolean =
            !meta.isDark && meta.metadata?.accessRestricted?.equals("true", ignoreCase = true) != true

        internal data class AudioFormat(val mime: String, val extension: String)

        private val audioFormats = mapOf(
            "VBR MP3" to AudioFormat("audio/mpeg", "mp3"),
            "MP3" to AudioFormat("audio/mpeg", "mp3"),
            "64Kbps MP3" to AudioFormat("audio/mpeg", "mp3"),
            "128Kbps MP3" to AudioFormat("audio/mpeg", "mp3"),
            "192Kbps MP3" to AudioFormat("audio/mpeg", "mp3"),
            "256Kbps MP3" to AudioFormat("audio/mpeg", "mp3"),
            "320Kbps MP3" to AudioFormat("audio/mpeg", "mp3"),
            "Ogg Vorbis" to AudioFormat("audio/ogg", "ogg"),
            "Flac" to AudioFormat("audio/flac", "flac"),
            "24bit Flac" to AudioFormat("audio/flac", "flac"),
            "WAVE" to AudioFormat("audio/wav", "wav"),
            "Apple Lossless Audio" to AudioFormat("audio/mp4", "m4a")
        )

        internal fun formatOf(file: IaFile): AudioFormat? = file.format?.let { audioFormats[it] }

        /** Groups an item's original audio files with their derivative encodings. Pure: unit-tested. */
        internal fun extractTracks(identifier: String, meta: IaMetadata, maxTracks: Int): List<ArchiveTrack> {
            val item = meta.metadata
            val usable = meta.files.filter { formatOf(it) != null && !it.private.equals("true", ignoreCase = true) }
            val originals = usable.filter { it.source == "original" }
            val itemTitle = item?.title.asFirstString()
            val itemCreator = item?.creator.asFirstString()
            val year = item?.year.asYear() ?: parseYear(item?.date)
            val subjects = item?.subject.asStringList().flatMap { it.split(';') }.map { it.trim() }.filter { it.isNotEmpty() }
            return originals.take(maxTracks).map { original ->
                val variants = usable.filter { it.source == "derivative" && it.original == original.name }
                ArchiveTrack(
                    identifier = identifier,
                    original = original,
                    derivatives = variants,
                    title = original.title?.takeIf { it.isNotBlank() }
                        ?: original.name.substringAfterLast('/').substringBeforeLast('.').replace('_', ' '),
                    artist = original.artist ?: original.creator ?: itemCreator ?: "Unknown artist",
                    album = original.album ?: itemTitle,
                    durationMs = parseDurationMs(original.length) ?: variants.firstNotNullOfOrNull { parseDurationMs(it.length) },
                    year = year,
                    subjects = subjects
                )
            }
        }
    }
}

internal data class ArchiveTrack(
    val identifier: String,
    val original: IaFile,
    val derivatives: List<IaFile>,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long?,
    val year: Int?,
    val subjects: List<String>
) {
    private val all: List<IaFile> get() = listOf(original) + derivatives

    private fun byFormat(vararg formats: String): IaFile? =
        formats.firstNotNullOfOrNull { f -> all.firstOrNull { it.format == f } }

    fun fileFor(quality: AudioQuality): IaFile = when (quality) {
        AudioQuality.LOW -> byFormat("64Kbps MP3", "128Kbps MP3", "VBR MP3", "MP3", "Ogg Vorbis")
        AudioQuality.NORMAL -> byFormat("VBR MP3", "128Kbps MP3", "192Kbps MP3", "MP3", "Ogg Vorbis", "64Kbps MP3")
        AudioQuality.HIGH -> byFormat("320Kbps MP3", "256Kbps MP3", "192Kbps MP3", "VBR MP3", "MP3", "Ogg Vorbis")
        AudioQuality.ORIGINAL -> original
    } ?: original

    fun availableQualities(): List<AudioQuality> =
        AudioQuality.entries.map { it to fileFor(it).name }.distinctBy { it.second }.map { it.first }
            .let { list -> if (AudioQuality.NORMAL !in list) list + AudioQuality.NORMAL else list }
            .sortedBy { it.ordinal }
}
