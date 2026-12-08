package com.example.musicplayercompose.smart

import com.example.musicplayercompose.smart.spotify.Pkce
import com.example.musicplayercompose.smart.spotify.SpotifyLink
import com.example.musicplayercompose.smart.spotify.SpotifyLinkParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyLinkParserTest {
    private val id = "37i9dQZF1DXcBWIGoYBM5M"

    @Test fun `plain playlist url with tracking query is accepted`() {
        assertEquals(SpotifyLink.Playlist(id), SpotifyLinkParser.parse("https://open.spotify.com/playlist/$id?si=abc123&pt=x"))
    }

    @Test fun `share sheet text with surrounding words is accepted`() {
        val text = "Check out this playlist on Spotify! https://open.spotify.com/playlist/$id?si=1"
        assertEquals(SpotifyLink.Playlist(id), SpotifyLinkParser.parse(text))
    }

    @Test fun `localized and embed urls are accepted`() {
        assertEquals(SpotifyLink.Playlist(id), SpotifyLinkParser.parse("https://open.spotify.com/intl-de/playlist/$id"))
        assertEquals(SpotifyLink.Playlist(id), SpotifyLinkParser.parse("https://open.spotify.com/embed/playlist/$id"))
    }

    @Test fun `spotify uris are accepted`() {
        assertEquals(SpotifyLink.Playlist(id), SpotifyLinkParser.parse("spotify:playlist:$id"))
        assertEquals(SpotifyLink.Playlist(id), SpotifyLinkParser.parse("spotify:user:someone:playlist:$id"))
        assertEquals(SpotifyLink.Track(id), SpotifyLinkParser.parse("spotify:track:$id"))
    }

    @Test fun `track album and artist links are classified`() {
        assertEquals(SpotifyLink.Track(id), SpotifyLinkParser.parse("https://open.spotify.com/track/$id"))
        assertEquals(SpotifyLink.Album(id), SpotifyLinkParser.parse("https://open.spotify.com/album/$id"))
        assertEquals(SpotifyLink.Artist(id), SpotifyLinkParser.parse("https://open.spotify.com/artist/$id"))
    }

    @Test fun `short links are recognised for expansion`() {
        assertEquals(SpotifyLink.Short("https://spotify.link/AbC123xyz"), SpotifyLinkParser.parse("look https://spotify.link/AbC123xyz"))
    }

    @Test fun `insecure, foreign and malformed links are rejected`() {
        assertNull(SpotifyLinkParser.parse("http://open.spotify.com/playlist/$id"))
        assertNull(SpotifyLinkParser.parse("https://evil.example/open.spotify.com/playlist/x"))
        assertNull(SpotifyLinkParser.parse("https://open.spotify.com/playlist/tooShort"))
        assertNull(SpotifyLinkParser.parse(""))
    }

    @Test fun `validation explains what is wrong`() {
        assertNull(SpotifyLinkParser.validationError("https://open.spotify.com/playlist/$id"))
        assertTrue(SpotifyLinkParser.validationError("https://open.spotify.com/track/$id")!!.contains("song link"))
        assertTrue(SpotifyLinkParser.validationError("http://open.spotify.com/playlist/$id")!!.contains("https"))
        assertTrue(SpotifyLinkParser.validationError("https://youtube.com/watch?v=1")!!.contains("Only Spotify"))
        assertNotNull(SpotifyLinkParser.validationError(" "))
    }

    @Test fun `pkce challenge matches RFC 7636 test vector`() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun `pkce verifier is url safe and within spec length`() {
        val verifier = Pkce.newVerifier()
        assertTrue(verifier.length in 43..128)
        assertTrue(verifier.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    @Test fun `base64url encodes without padding`() {
        assertEquals("", Pkce.base64Url(ByteArray(0)))
        assertEquals("Zg", Pkce.base64Url("f".toByteArray()))
        assertEquals("Zm8", Pkce.base64Url("fo".toByteArray()))
        assertEquals("Zm9v", Pkce.base64Url("foo".toByteArray()))
        assertEquals("-_8", Pkce.base64Url(byteArrayOf(0xFB.toByte(), 0xFF.toByte())))
    }
}
