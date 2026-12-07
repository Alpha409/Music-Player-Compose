package com.example.musicplayercompose.smart

import com.example.musicplayercompose.smart.core.LanguageDetector
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.core.TrackMatcher
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.search.SearchInputParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextMatchingTest {

    @Test fun `match keys ignore featuring, remaster and punctuation noise`() {
        val a = TextNormalizer.matchKey("Yellow (feat. Someone) - Remastered 2011", "Coldplay, Someone")
        val b = TextNormalizer.matchKey("Yellow", "Coldplay")
        assertEquals(b, a)
        assertEquals(TextNormalizer.matchKey("Beyoncé", "Café Tacvba"), TextNormalizer.matchKey("Beyonce", "Cafe Tacvba"))
    }

    @Test fun `non latin titles keep their letters`() {
        val key = TextNormalizer.title("دل دیاں گلاں")
        assertTrue(key.isNotBlank())
        assertEquals("दिल से", TextNormalizer.title("दिल से"))
    }

    @Test fun `artists split on common separators`() {
        assertEquals(listOf("Atif Aslam", "Pritam"), TextNormalizer.splitArtists("Atif Aslam & Pritam"))
        assertEquals(listOf("A", "B", "C"), TextNormalizer.splitArtists("A, B feat. C"))
    }

    @Test fun `track matcher accepts same recording and rejects different songs`() {
        assertTrue(TrackMatcher.similarity("Pehli Nazar Mein", "Atif Aslam", 312_000, "Pehli Nazar Mein (From \"Race\")", "Atif Aslam & Pritam", 313_000) >= TrackMatcher.MATCH_THRESHOLD)
        assertTrue(TrackMatcher.similarity("Yellow", "Coldplay", null, "Fix You", "Coldplay", null) < TrackMatcher.MATCH_THRESHOLD)
        assertTrue(TrackMatcher.similarity("Yellow", "Coldplay", 266_000, "Yellow", "Some Cover Band", 180_000) < TrackMatcher.MATCH_THRESHOLD)
    }

    @Test fun `language detection uses script, genres and romanised words`() {
        assertEquals("Urdu", LanguageDetector.detect("دل دیاں گلاں", null))
        assertEquals("Hindi", LanguageDetector.detect("दिल से", null))
        assertEquals("Punjabi", LanguageDetector.detect("ਸੋਹਣੀ", null))
        assertEquals("Punjabi", LanguageDetector.detect("Song", "Artist", genres = listOf("punjabi pop")))
        assertEquals("Urdu", LanguageDetector.detect("Song", "Artist", genres = listOf("qawwali")))
        assertEquals("Hindi", LanguageDetector.detect("Song", "Artist", genres = listOf("filmi")))
        assertEquals(LanguageDetector.URDU_HINDI, LanguageDetector.detect("Tera Hone Laga Hoon", "Atif Aslam"))
        assertEquals(LanguageDetector.PUNJABI, LanguageDetector.detect("Mainu Tainu Naal", null))
        assertEquals("English", LanguageDetector.detect("Love Me Like You Do", "Ellie Goulding"))
        assertNull(LanguageDetector.detect("Xyzzy", null))
    }

    @Test fun `url validator only allows https on public hosts`() {
        assertTrue(UrlValidator.isSafeHttps("https://archive.org/download/x/y.mp3"))
        assertFalse(UrlValidator.isSafeHttps("http://archive.org/x"))
        assertFalse(UrlValidator.isSafeHttps("https://127.0.0.1/x"))
        assertFalse(UrlValidator.isSafeHttps("https://192.168.1.5/x"))
        assertFalse(UrlValidator.isSafeHttps("https://user:pw@archive.org/x"))
        assertFalse(UrlValidator.isSafeHttps("file:///etc/passwd"))
        assertTrue(UrlValidator.isAllowedHost("https://ia800300.us.archive.org/1/file.mp3", listOf("archive.org")))
        assertFalse(UrlValidator.isAllowedHost("https://archive.org.evil.com/file.mp3", listOf("archive.org")))
        assertFalse(UrlValidator.isAllowedHost("https://notarchive.org/file.mp3", listOf("archive.org")))
    }

    @Test fun `artist dash title input becomes a structured query`() {
        val q = SearchInputParser.parse("Atif Aslam - Tera Hone Laga Hoon", SearchField.ANY)
        assertEquals("Atif Aslam", q.artist)
        assertEquals("Tera Hone Laga Hoon", q.title)
        val plain = SearchInputParser.parse("  coldplay   yellow ", SearchField.ARTIST)
        assertEquals("coldplay yellow", plain.text)
        assertFalse(plain.isStructured)
    }
}
