package com.example.musicplayercompose.smart.taste

import com.example.musicplayercompose.smart.core.DiscoveryCategory
import kotlin.math.abs
import kotlin.random.Random

/** A song a discovery source proposed, before scoring. */
data class Candidate(
    val provider: String,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artworkUrl: String? = null,
    val durationMs: Long? = null,
    val previewUrl: String? = null,
    val genres: List<String> = emptyList(),
    val language: String? = null,
    val releaseYear: Int? = null,
    val popularity: Int? = null,
    /** Favourite artist this candidate was found through (for "Similar to X"). */
    val seedArtist: String? = null,
    /** How closely the candidate's artist relates to [seedArtist], 0..1. */
    val seedSimilarity: Double = 0.0,
    val category: DiscoveryCategory,
    val matchKey: String,
    /** Set when the candidate already comes from a download provider. */
    val downloadable: Boolean = false
)

data class ScoredCandidate(val candidate: Candidate, val score: Double, val reason: String)

/**
 * Scores recommendations against the profile (SRS 3.3). Pure, so ranking rules are unit-tested.
 * Duplicates of songs the user already has, dismissed songs and excluded artists/genres/languages are dropped.
 */
object RecommendationScorer {

    const val UNDERRATED_MAX_POPULARITY = 45
    private const val W_ARTIST = 0.35
    private const val W_GENRE = 0.25
    private const val W_LANGUAGE = 0.15
    private const val W_DECADE = 0.10
    private const val W_POPULARITY = 0.10
    private const val W_FRESH = 0.05

    fun score(
        c: Candidate,
        profile: TasteProfile,
        knownKeys: Set<String>,
        dismissedKeys: Set<String>,
        currentYear: Int
    ): ScoredCandidate? {
        if (c.matchKey in knownKeys || c.matchKey in dismissedKeys) return null
        if (profile.isArtistExcluded(c.artist)) return null
        if (c.genres.any(profile::isGenreExcluded)) return null
        if (c.language != null && profile.isLanguageExcluded(c.language)) return null
        if (c.category == DiscoveryCategory.UNDERRATED && (c.popularity ?: 100) > UNDERRATED_MAX_POPULARITY) return null

        val direct = profile.artistWeight(c.artist)
        val viaSeed = c.seedArtist?.let { profile.artistWeight(it) * c.seedSimilarity * 0.8 } ?: 0.0
        val artist = maxOf(direct, viaSeed).coerceAtMost(1.0)
        val genre = if (c.genres.isEmpty()) 0.3 else c.genres.maxOf(profile::genreWeight).coerceAtMost(1.0)
        val language = when {
            profile.languages.isEmpty() -> 0.5
            c.language == null -> 0.3
            else -> profile.languageWeight(c.language).coerceAtMost(1.0)
        }
        val decade = c.releaseYear?.let { if (profile.decades.isEmpty()) 0.5 else profile.decadeWeight(it).coerceAtMost(1.0) } ?: 0.3
        val popularity = c.popularity?.let { 1.0 - abs(it / 100.0 - profile.mainstream) } ?: 0.5
        val fresh = if (c.releaseYear != null && currentYear - c.releaseYear <= 1) 1.0 else 0.0

        var score = W_ARTIST * artist + W_GENRE * genre + W_LANGUAGE * language + W_DECADE * decade +
            W_POPULARITY * popularity + W_FRESH * fresh
        if (c.category == DiscoveryCategory.NEW_RELEASES) score += 0.05
        if (c.category == DiscoveryCategory.UNDERRATED) score += 0.03

        return ScoredCandidate(c, score.coerceIn(0.0, 1.0), reason(c, profile, artist, direct, genre, language))
    }

    private fun reason(c: Candidate, profile: TasteProfile, artist: Double, direct: Double, genre: Double, language: Double): String {
        val topGenre = c.genres.maxByOrNull(profile::genreWeight)?.let { g -> profile.genres.firstOrNull { it.key == com.example.musicplayercompose.smart.core.TextNormalizer.basic(g) }?.label ?: TasteEngine.prettyLabel(g) }
        return when (c.category) {
            DiscoveryCategory.SIMILAR_ARTISTS -> c.seedArtist?.let { "Similar to $it" } ?: "Similar to artists you like"
            DiscoveryCategory.SIMILAR_PLAYLISTS -> "More from ${c.artist}, who's in your playlists"
            DiscoveryCategory.NEW_RELEASES -> "New release from ${c.artist}"
            DiscoveryCategory.UNDERRATED -> c.seedArtist?.let { "Hidden gem for fans of $it" } ?: "An underrated pick for you"
            DiscoveryCategory.POPULAR_GENRE -> topGenre?.let { "Popular in $it" } ?: "Popular in your genres"
            DiscoveryCategory.LANGUAGE -> c.language?.let { "Because you listen to $it music" } ?: "In a language you listen to"
            DiscoveryCategory.FREE_DOWNLOADS -> topGenre?.let { "Free to download · matches your $it taste" } ?: "Free to download · matches your taste"
            DiscoveryCategory.DAILY -> when {
                direct >= 0.5 -> "Because you like ${c.artist}"
                artist >= genre && c.seedArtist != null -> "Similar to ${c.seedArtist}"
                genre >= language && topGenre != null -> "Matches your love of $topGenre"
                c.language != null -> "Because you listen to ${c.language} music"
                else -> "Picked for you today"
            }
        }
    }

    /** Caps songs per artist so one artist can't fill a shelf. Input must already be sorted by score. */
    fun diversify(items: List<ScoredCandidate>, maxPerArtist: Int = 2, limit: Int = 15): List<ScoredCandidate> {
        val perArtist = HashMap<String, Int>()
        val seen = HashSet<String>()
        val out = ArrayList<ScoredCandidate>()
        for (item in items) {
            if (out.size >= limit) break
            if (!seen.add(item.candidate.matchKey)) continue
            val artistKey = com.example.musicplayercompose.smart.core.TextNormalizer.primaryArtist(item.candidate.artist)
            val count = perArtist[artistKey] ?: 0
            if (count >= maxPerArtist) continue
            perArtist[artistKey] = count + 1
            out += item
        }
        return out
    }

    /**
     * Personalised daily mix: a deterministic shuffle (seeded by the day) of the strongest candidates across all
     * shelves, so it changes every day but stays stable within one.
     */
    fun daily(all: List<ScoredCandidate>, epochDay: Long, size: Int = 12): List<ScoredCandidate> {
        val pool = all.sortedByDescending { it.score }.distinctBy { it.candidate.matchKey }.take(size * 4)
        val shuffled = pool.shuffled(Random(epochDay))
        return diversify(shuffled, maxPerArtist = 1, limit = size)
            .map { it.copy(candidate = it.candidate.copy(category = DiscoveryCategory.DAILY)) }
    }
}
