package com.example.musicplayercompose.smart.taste

import com.example.musicplayercompose.smart.core.PreferenceType
import com.example.musicplayercompose.smart.core.TextNormalizer
import java.util.Locale
import kotlin.math.ln
import kotlin.math.sqrt

/** One track from an imported playlist, reduced to what the engine needs. */
data class TasteTrack(
    val title: String,
    val artists: List<String>,
    val album: String?,
    val releaseYear: Int?,
    val popularity: Int?,
    val genres: List<String>,
    val language: String?,
    val playlistId: String
)

/** Local listening: what the user actually plays and favourites in the existing library. */
data class ListeningSignal(val artist: String, val plays: Int, val favorites: Int, val genre: String?)

/** Like (+1) or dismissal (-1) of a recommendation. */
data class FeedbackSignal(val artist: String, val genres: List<String>, val language: String?, val value: Int)

data class ArtistOverride(
    val name: String,
    val adjustment: Double = 0.0,
    val excluded: Boolean = false,
    val pinned: Boolean = false,
    val manual: Boolean = false,
    val genres: List<String> = emptyList()
)

data class PreferenceOverride(
    val label: String,
    val adjustment: Double = 0.0,
    val excluded: Boolean = false,
    val manual: Boolean = false
)

data class WeightedArtist(
    val key: String,
    val name: String,
    /** Learned weight 0..1 before user corrections. */
    val weight: Double,
    val occurrences: Int,
    val genres: List<String>,
    val adjustment: Double = 0.0,
    val excluded: Boolean = false,
    val pinned: Boolean = false,
    val manual: Boolean = false
) {
    val effective: Double
        get() = if (excluded) 0.0 else (weight + adjustment + if (pinned) PIN_BONUS else 0.0).coerceIn(0.0, 1.5)

    companion object {
        const val PIN_BONUS = 0.25
    }
}

data class WeightedPreference(
    val type: PreferenceType,
    val key: String,
    val label: String,
    val weight: Double,
    val occurrences: Int,
    val adjustment: Double = 0.0,
    val excluded: Boolean = false,
    val manual: Boolean = false
) {
    val effective: Double get() = if (excluded) 0.0 else (weight + adjustment).coerceIn(0.0, 1.5)
}

data class TasteProfile(
    val artists: List<WeightedArtist> = emptyList(),
    val genres: List<WeightedPreference> = emptyList(),
    val languages: List<WeightedPreference> = emptyList(),
    val decades: List<WeightedPreference> = emptyList(),
    /** Measured share of mainstream music, 0 (niche) .. 1 (charts); null when no popularity data. */
    val measuredMainstream: Double? = null,
    /** User correction added to [measuredMainstream]. */
    val mainstreamAdjustment: Double = 0.0,
    val trackCount: Int = 0,
    val playlistCount: Int = 0
) {
    private val artistIndex by lazy { artists.associateBy { it.key } }
    private val genreIndex by lazy { genres.associateBy { it.key } }
    private val languageIndex by lazy { languages.associateBy { it.key } }
    private val decadeIndex by lazy { decades.associateBy { it.key } }

    val isEmpty: Boolean get() = artists.none { it.effective > 0 } && genres.none { it.effective > 0 }

    val mainstream: Double get() = ((measuredMainstream ?: 0.5) + mainstreamAdjustment).coerceIn(0.0, 1.0)

    fun topArtists(n: Int) = artists.filter { it.effective > 0 }.sortedByDescending { it.effective }.take(n)
    fun topGenres(n: Int) = genres.filter { it.effective > 0 }.sortedByDescending { it.effective }.take(n)
    fun topLanguages(n: Int) = languages.filter { it.effective > 0 }.sortedByDescending { it.effective }.take(n)
    fun topDecades(n: Int) = decades.filter { it.effective > 0 }.sortedByDescending { it.effective }.take(n)

    fun artist(name: String?): WeightedArtist? = artistIndex[TextNormalizer.artistKey(name)]

    /** Highest weight among the (possibly multiple, comma-separated) artists in [name]. */
    fun artistWeight(name: String?): Double =
        TextNormalizer.splitArtists(name).maxOfOrNull { artistIndex[TextNormalizer.artistKey(it)]?.effective ?: 0.0 }
            ?: (artistIndex[TextNormalizer.artistKey(name)]?.effective ?: 0.0)

    fun isArtistExcluded(name: String?): Boolean =
        TextNormalizer.splitArtists(name).any { artistIndex[TextNormalizer.artistKey(it)]?.excluded == true }

    /** Exact genre match, or partial credit when one genre name contains the other ("desi pop" ~ "pop"). */
    fun genreWeight(genre: String): Double {
        val key = TextNormalizer.basic(genre)
        genreIndex[key]?.let { return it.effective }
        val tokens = TextNormalizer.tokens(key)
        return genres.filter { g -> !g.excluded && TextNormalizer.tokens(g.key).any { it in tokens } }
            .maxOfOrNull { it.effective * 0.6 } ?: 0.0
    }

    fun isGenreExcluded(genre: String): Boolean = genreIndex[TextNormalizer.basic(genre)]?.excluded == true

    fun languageWeight(language: String): Double {
        languageIndex[TextNormalizer.basic(language)]?.let { return it.effective }
        // "Urdu/Hindi" partially matches a profile that has "Urdu" or "Hindi".
        val parts = language.split('/').map(TextNormalizer::basic)
        return languages.filter { l -> !l.excluded && (l.key in parts || l.key.split(' ').any { it in parts }) }
            .maxOfOrNull { it.effective * 0.8 } ?: 0.0
    }

    fun isLanguageExcluded(language: String): Boolean = languageIndex[TextNormalizer.basic(language)]?.excluded == true

    fun decadeWeight(year: Int): Double = decadeIndex[decadeKey(year)]?.effective ?: 0.0

    companion object {
        fun decadeKey(year: Int): String = "${year / 10 * 10}s"
    }
}

/**
 * Builds the music preference profile (SRS 3.2). Frequency in playlists is only one input: local plays and
 * favourites, feedback on recommendations and the user's manual corrections all change the result.
 */
object TasteEngine {

    private const val MAX_ARTISTS = 200

    fun build(
        tracks: List<TasteTrack>,
        listening: List<ListeningSignal> = emptyList(),
        feedback: List<FeedbackSignal> = emptyList(),
        artistOverrides: Map<String, ArtistOverride> = emptyMap(),
        preferenceOverrides: Map<Pair<PreferenceType, String>, PreferenceOverride> = emptyMap(),
        extraArtistGenres: Map<String, List<String>> = emptyMap(),
        mainstreamAdjustment: Double = 0.0
    ): TasteProfile {
        val artistScore = HashMap<String, Double>()
        val artistCount = HashMap<String, Int>()
        val artistNames = HashMap<String, String>()
        val artistGenres = HashMap<String, MutableSet<String>>()
        val genreScore = HashMap<String, Double>()
        val genreCount = HashMap<String, Int>()
        val genreLabel = HashMap<String, String>()
        val languageScore = HashMap<String, Double>()
        val languageLabel = HashMap<String, String>()
        val decadeScore = HashMap<String, Double>()

        fun addGenre(genre: String, amount: Double) {
            val key = TextNormalizer.basic(genre)
            if (key.isEmpty()) return
            genreScore[key] = (genreScore[key] ?: 0.0) + amount
            if (amount > 0) genreCount[key] = (genreCount[key] ?: 0) + 1
            genreLabel.putIfAbsent(key, prettyLabel(genre))
        }

        fun addLanguage(language: String, amount: Double) {
            val key = TextNormalizer.basic(language)
            if (key.isEmpty()) return
            languageScore[key] = (languageScore[key] ?: 0.0) + amount
            languageLabel.putIfAbsent(key, language)
        }

        // Fill unknown track languages with the artist's majority language.
        val artistLanguage: Map<String, String> = tracks
            .filter { it.language != null && it.artists.isNotEmpty() }
            .groupBy { TextNormalizer.artistKey(it.artists.first()) }
            .mapValues { (_, list) -> list.groupingBy { it.language!! }.eachCount().maxByOrNull { it.value }!!.key }

        for (track in tracks) {
            track.artists.forEachIndexed { index, name ->
                val key = TextNormalizer.artistKey(name)
                if (key.isEmpty()) return@forEachIndexed
                artistScore[key] = (artistScore[key] ?: 0.0) + if (index == 0) 1.0 else 0.5
                artistCount[key] = (artistCount[key] ?: 0) + 1
                artistNames.putIfAbsent(key, name.trim())
                artistGenres.getOrPut(key) { LinkedHashSet() }.addAll(track.genres)
            }
            val primaryKey = track.artists.firstOrNull()?.let(TextNormalizer::artistKey).orEmpty()
            val genres = (track.genres + extraArtistGenres[primaryKey].orEmpty()).distinctBy(TextNormalizer::basic)
            // Split each track's vote across its genres so genre-heavy artists don't dominate.
            genres.forEach { addGenre(it, 1.0 / genres.size) }
            (track.language ?: artistLanguage[primaryKey])?.let { addLanguage(it, 1.0) }
            track.releaseYear?.let { decadeScore[TasteProfile.decadeKey(it)] = (decadeScore[TasteProfile.decadeKey(it)] ?: 0.0) + 1.0 }
        }

        for (signal in listening) {
            val key = TextNormalizer.artistKey(signal.artist)
            if (key.isEmpty() || key == "unknown") continue
            val boost = (0.5 * log2(1.0 + signal.plays) + 1.5 * signal.favorites).coerceAtMost(10.0)
            artistScore[key] = (artistScore[key] ?: 0.0) + boost
            artistNames.putIfAbsent(key, signal.artist.trim())
            signal.genre?.let { addGenre(it, 0.3 * log2(1.0 + signal.plays + signal.favorites)) }
        }

        for (fb in feedback) {
            val key = TextNormalizer.artistKey(TextNormalizer.splitArtists(fb.artist).firstOrNull() ?: fb.artist)
            if (key.isNotEmpty()) {
                artistScore[key] = (artistScore[key] ?: 0.0) + if (fb.value > 0) 2.0 else -1.0
                artistNames.putIfAbsent(key, fb.artist.trim())
            }
            fb.genres.forEach { addGenre(it, if (fb.value > 0) 0.5 else -0.5) }
            fb.language?.let { addLanguage(it, if (fb.value > 0) 0.5 else -0.5) }
        }

        // Square-root compression keeps one heavily repeated artist from flattening everyone else.
        val maxArtist = artistScore.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val learnedArtists = artistScore.entries
            .sortedByDescending { it.value }
            .take(MAX_ARTISTS)
            .associate { (key, score) -> key to sqrt(score.coerceAtLeast(0.0)) / sqrt(maxArtist) }

        val artistKeys = learnedArtists.keys + artistOverrides.keys
        val artists = artistKeys.map { key ->
            val o = artistOverrides[key]
            WeightedArtist(
                key = key,
                name = artistNames[key] ?: o?.name ?: key,
                weight = learnedArtists[key] ?: 0.0,
                occurrences = artistCount[key] ?: 0,
                genres = (artistGenres[key].orEmpty() + extraArtistGenres[key].orEmpty() + o?.genres.orEmpty()).distinct().take(8),
                adjustment = o?.adjustment ?: 0.0,
                excluded = o?.excluded ?: false,
                pinned = o?.pinned ?: false,
                manual = o?.manual ?: false
            )
        }.sortedByDescending { it.effective }

        return TasteProfile(
            artists = artists,
            genres = preferences(PreferenceType.GENRE, genreScore, genreCount, genreLabel, preferenceOverrides),
            languages = preferences(PreferenceType.LANGUAGE, languageScore, languageScore.mapValues { it.value.toInt() }, languageLabel, preferenceOverrides),
            decades = preferences(PreferenceType.DECADE, decadeScore, decadeScore.mapValues { it.value.toInt() }, decadeScore.keys.associateWith { it }, preferenceOverrides),
            measuredMainstream = tracks.mapNotNull { it.popularity }.takeIf { it.isNotEmpty() }?.average()?.div(100.0),
            mainstreamAdjustment = mainstreamAdjustment,
            trackCount = tracks.size,
            playlistCount = tracks.map { it.playlistId }.distinct().size
        )
    }

    private fun preferences(
        type: PreferenceType,
        scores: Map<String, Double>,
        counts: Map<String, Int>,
        labels: Map<String, String>,
        overrides: Map<Pair<PreferenceType, String>, PreferenceOverride>
    ): List<WeightedPreference> {
        val max = scores.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val keys = scores.keys + overrides.keys.filter { it.first == type }.map { it.second }
        return keys.map { key ->
            val o = overrides[type to key]
            WeightedPreference(
                type = type,
                key = key,
                label = labels[key] ?: o?.label ?: key,
                weight = ((scores[key] ?: 0.0) / max).coerceIn(0.0, 1.0),
                occurrences = counts[key] ?: 0,
                adjustment = o?.adjustment ?: 0.0,
                excluded = o?.excluded ?: false,
                manual = o?.manual ?: false
            )
        }.sortedByDescending { it.effective }
    }

    private fun log2(x: Double) = ln(x) / ln(2.0)

    fun prettyLabel(value: String): String =
        value.trim().split(' ').joinToString(" ") { word ->
            if (word.length <= 3 && word.any { it.isUpperCase() }) word
            else word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        }
}
