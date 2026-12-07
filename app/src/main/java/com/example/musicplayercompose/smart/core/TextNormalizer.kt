package com.example.musicplayercompose.smart.core

import java.text.Normalizer
import java.util.Locale

/**
 * Normalisation used everywhere songs from different sources are compared: Spotify playlists, online
 * providers, finished downloads and the user's local MediaStore library. Keeping one implementation is
 * what makes duplicate detection consistent.
 */
object TextNormalizer {

    // "(feat. X)", "[Official Video]", "(Remastered 2011)", "(From "Film")" … anything that varies between sources.
    private val noiseInBrackets = Regex(
        "[(\\[]\\s*(feat\\.?|ft\\.?|featuring|with|prod\\.?|official|lyric|lyrics|audio|video|hd|hq|remaster(ed)?|" +
            "\\d{4}\\s*remaster(ed)?|explicit|clean|radio edit|single version|album version|mono|stereo|from\\s)[^)\\]]*[)\\]]",
        RegexOption.IGNORE_CASE
    )
    private val trailingNoise = Regex(
        "\\s+-\\s+(\\d{4}\\s+)?(remaster(ed)?|single version|radio edit|album version|mono|stereo|live|bonus track|explicit)" +
            "(\\s+\\d{4})?(\\s+version)?\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val featuring = Regex("\\s+(feat\\.?|ft\\.?|featuring)\\s+.*$", RegexOption.IGNORE_CASE)
    private val combiningDiacritics = Regex("[\\u0300-\\u036f]")
    private val nonWord = Regex("[^\\p{L}\\p{N}\\p{M}]+")
    private val whitespace = Regex("\\s+")
    private val artistSeparators = Regex("\\s*(,|;|/|\\s&\\s|\\sx\\s|\\sand\\s|\\svs\\.?\\s|\\sfeat\\.?\\s|\\sft\\.?\\s|\\sfeaturing\\s|\\swith\\s)\\s*", RegexOption.IGNORE_CASE)

    /** Lower-cases, strips Latin diacritics and punctuation. Non-Latin scripts (Urdu, Hindi…) are preserved. */
    fun basic(value: String?): String {
        if (value.isNullOrBlank()) return ""
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFKD).replace(combiningDiacritics, "")
        // Recompose so Devanagari/Gurmukhi vowel signs stay attached to their consonants.
        val recomposed = Normalizer.normalize(decomposed, Normalizer.Form.NFC)
        return recomposed.lowercase(Locale.ROOT)
            .replace("&", " and ")
            .replace(nonWord, " ")
            .replace(whitespace, " ")
            .trim()
    }

    fun title(value: String?): String {
        if (value.isNullOrBlank()) return ""
        var cleaned: String = value
        repeat(2) { cleaned = cleaned.replace(noiseInBrackets, " ") }
        cleaned = cleaned.replace(trailingNoise, "").replace(featuring, "")
        return basic(cleaned).ifEmpty { basic(value) }
    }

    /** Splits "A, B & C feat. D" into its artists. */
    fun splitArtists(value: String?): List<String> =
        value.orEmpty().split(artistSeparators).map { it.trim() }.filter { it.isNotEmpty() }

    fun primaryArtist(value: String?): String = basic(splitArtists(value).firstOrNull() ?: value)

    /** Stable identity of a recording across sources: normalised title + primary artist. */
    fun matchKey(title: String?, artist: String?): String = title(title) + "|" + primaryArtist(artist)

    fun artistKey(name: String?): String = basic(name)

    fun tokens(value: String): Set<String> = value.split(' ').filter { it.isNotBlank() }.toSet()
}

/** Fuzzy comparison of two recordings; used to map a Spotify/Deezer track onto a downloadable provider track. */
object TrackMatcher {

    const val MATCH_THRESHOLD = 0.78

    fun similarity(
        titleA: String, artistA: String?, durationA: Long?,
        titleB: String, artistB: String?, durationB: Long?
    ): Double {
        val tA = TextNormalizer.title(titleA)
        val tB = TextNormalizer.title(titleB)
        if (tA.isEmpty() || tB.isEmpty()) return 0.0
        val titleScore = if (tA == tB) 1.0 else dice(TextNormalizer.tokens(tA), TextNormalizer.tokens(tB))

        val artistsA = TextNormalizer.splitArtists(artistA).map(TextNormalizer::basic).toSet()
        val artistsB = TextNormalizer.splitArtists(artistB).map(TextNormalizer::basic).toSet()
        val artistScore = when {
            artistsA.isEmpty() || artistsB.isEmpty() -> 0.5
            artistsA.any { it in artistsB } -> 1.0
            artistsA.any { a -> artistsB.any { b -> a.contains(b) || b.contains(a) } } -> 0.85
            else -> dice(artistsA.flatMap { TextNormalizer.tokens(it) }.toSet(), artistsB.flatMap { TextNormalizer.tokens(it) }.toSet())
        }

        var score = titleScore * 0.6 + artistScore * 0.4
        if (durationA != null && durationB != null && durationA > 0 && durationB > 0) {
            val diff = kotlin.math.abs(durationA - durationB)
            score += when {
                diff <= 3_000 -> 0.05
                diff <= 10_000 -> 0.0
                diff <= 30_000 -> -0.1
                else -> -0.25
            }
        }
        return score.coerceIn(0.0, 1.0)
    }

    fun isMatch(a: OnlineTrack, title: String, artist: String?, durationMs: Long?): Boolean =
        similarity(a.title, a.artist, a.durationMs, title, artist, durationMs) >= MATCH_THRESHOLD

    private fun dice(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val common = a.count { it in b }
        return 2.0 * common / (a.size + b.size)
    }
}
