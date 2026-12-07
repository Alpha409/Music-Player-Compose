package com.example.musicplayercompose.smart

import com.example.musicplayercompose.smart.core.DiscoveryCategory
import com.example.musicplayercompose.smart.core.PreferenceType
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.taste.ArtistOverride
import com.example.musicplayercompose.smart.taste.Candidate
import com.example.musicplayercompose.smart.taste.FeedbackSignal
import com.example.musicplayercompose.smart.taste.ListeningSignal
import com.example.musicplayercompose.smart.taste.PreferenceOverride
import com.example.musicplayercompose.smart.taste.RecommendationScorer
import com.example.musicplayercompose.smart.taste.TasteEngine
import com.example.musicplayercompose.smart.taste.TasteTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteAndRecommendationTest {

    private fun track(title: String, vararg artists: String, genres: List<String> = emptyList(), year: Int? = 2015, pop: Int? = 60, lang: String? = null, playlist: String = "p1") =
        TasteTrack(title, artists.toList(), null, year, pop, genres, lang, playlist)

    private val tracks = listOf(
        track("A1", "Atif Aslam", genres = listOf("desi pop", "filmi"), lang = "Urdu"),
        track("A2", "Atif Aslam", genres = listOf("desi pop"), lang = "Urdu"),
        track("A3", "Atif Aslam", "Pritam", genres = listOf("filmi")),
        track("R1", "Rahat Fateh Ali Khan", genres = listOf("qawwali", "sufi"), year = 2008, lang = "Urdu"),
        track("C1", "Coldplay", genres = listOf("pop", "rock"), year = 2005, pop = 85, lang = "English", playlist = "p2")
    )

    @Test fun `most frequent artist ranks first and featured artists count less`() {
        val profile = TasteEngine.build(tracks)
        assertEquals("Atif Aslam", profile.topArtists(1).single().name)
        assertTrue(profile.artistWeight("Pritam") < profile.artistWeight("Rahat Fateh Ali Khan") + 0.0001)
        assertEquals(2, profile.playlistCount)
        assertEquals(5, profile.trackCount)
    }

    @Test fun `unknown track language is inferred from the artist majority`() {
        val profile = TasteEngine.build(tracks)
        assertEquals("Urdu", profile.topLanguages(1).single().label)
        assertTrue(profile.languages.first { it.label == "Urdu" }.occurrences >= 4)
    }

    @Test fun `decades, genres and mainstream share are measured`() {
        val profile = TasteEngine.build(tracks)
        assertEquals("2010s", profile.topDecades(1).single().key)
        assertTrue(profile.genres.any { it.key == "filmi" })
        assertEquals((60 * 4 + 85) / 5.0 / 100.0, profile.measuredMainstream!!, 0.0001)
    }

    @Test fun `listening history and feedback shift the profile beyond playlist frequency`() {
        val base = TasteEngine.build(tracks)
        val withPlays = TasteEngine.build(
            tracks,
            listening = listOf(ListeningSignal("Coldplay", plays = 200, favorites = 5, genre = "rock")),
            feedback = listOf(FeedbackSignal("Atif Aslam", listOf("filmi"), "Urdu", -1))
        )
        assertTrue(withPlays.artistWeight("Coldplay") > base.artistWeight("Coldplay"))
        assertEquals("Coldplay", withPlays.topArtists(1).single().name)
    }

    @Test fun `manual corrections exclude, pin and add preferences`() {
        val profile = TasteEngine.build(
            tracks,
            artistOverrides = mapOf(
                "atif aslam" to ArtistOverride("Atif Aslam", excluded = true),
                "nusrat fateh ali khan" to ArtistOverride("Nusrat Fateh Ali Khan", adjustment = 0.8, pinned = true, manual = true)
            ),
            preferenceOverrides = mapOf((PreferenceType.GENRE to "rock") to PreferenceOverride("Rock", excluded = true))
        )
        assertEquals(0.0, profile.artistWeight("Atif Aslam"), 0.0)
        assertTrue(profile.isArtistExcluded("Atif Aslam"))
        assertEquals("Nusrat Fateh Ali Khan", profile.topArtists(1).single().name)
        assertTrue(profile.isGenreExcluded("Rock"))
    }

    private fun candidate(title: String, artist: String, category: DiscoveryCategory = DiscoveryCategory.SIMILAR_ARTISTS, seed: String? = "Atif Aslam", pop: Int? = 50, genres: List<String> = listOf("desi pop"), lang: String? = "Urdu", year: Int? = 2018) =
        Candidate("deezer", title, title, artist, genres = genres, language = lang, releaseYear = year, popularity = pop, seedArtist = seed, seedSimilarity = 0.9, category = category, matchKey = TextNormalizer.matchKey(title, artist))

    @Test fun `candidates matching the profile outscore unrelated ones and explain why`() {
        val profile = TasteEngine.build(tracks)
        val good = RecommendationScorer.score(candidate("X", "Ali Zafar"), profile, emptySet(), emptySet(), 2026)!!
        val poor = RecommendationScorer.score(candidate("Y", "Some Metal Band", seed = null, genres = listOf("black metal"), lang = "Norwegian", year = 1990), profile, emptySet(), emptySet(), 2026)!!
        assertTrue(good.score > poor.score)
        assertEquals("Similar to Atif Aslam", good.reason)
    }

    @Test fun `duplicates, dismissed songs and exclusions are dropped`() {
        val profile = TasteEngine.build(tracks, preferenceOverrides = mapOf((PreferenceType.LANGUAGE to "punjabi") to PreferenceOverride("Punjabi", excluded = true)))
        val c = candidate("Known", "Atif Aslam")
        assertNull(RecommendationScorer.score(c, profile, setOf(c.matchKey), emptySet(), 2026))
        assertNull(RecommendationScorer.score(c, profile, emptySet(), setOf(c.matchKey), 2026))
        assertNull(RecommendationScorer.score(candidate("P", "Diljit", lang = "Punjabi"), profile, emptySet(), emptySet(), 2026))
        assertNull(RecommendationScorer.score(candidate("Hit", "Someone", category = DiscoveryCategory.UNDERRATED, pop = 95), profile, emptySet(), emptySet(), 2026))
        assertNotNull(RecommendationScorer.score(candidate("Gem", "Someone", category = DiscoveryCategory.UNDERRATED, pop = 20), profile, emptySet(), emptySet(), 2026))
    }

    @Test fun `diversify caps songs per artist and daily mix is stable within a day`() {
        val profile = TasteEngine.build(tracks)
        val scored = (1..10).mapNotNull { RecommendationScorer.score(candidate("S$it", if (it < 6) "Ali Zafar" else "Artist $it"), profile, emptySet(), emptySet(), 2026) }
            .sortedByDescending { it.score }
        val diverse = RecommendationScorer.diversify(scored, maxPerArtist = 2)
        assertEquals(2, diverse.count { it.candidate.artist == "Ali Zafar" })
        val day1 = RecommendationScorer.daily(scored, epochDay = 100)
        assertEquals(day1.map { it.candidate.title }, RecommendationScorer.daily(scored, epochDay = 100).map { it.candidate.title })
        assertTrue(day1.all { it.candidate.category == DiscoveryCategory.DAILY })
        assertEquals(day1.size, day1.map { it.candidate.artist }.distinct().size)
    }
}
