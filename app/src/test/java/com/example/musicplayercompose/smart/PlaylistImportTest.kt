package com.example.musicplayercompose.smart

import com.example.musicplayercompose.feature.smart.playlists.playlistProgressLabel
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.discovery.DeezerList
import com.example.musicplayercompose.smart.discovery.DeezerPlaylist
import com.example.musicplayercompose.smart.discovery.DeezerTrack
import com.example.musicplayercompose.smart.importing.ParsedLink
import com.example.musicplayercompose.smart.importing.PlaylistLink
import com.example.musicplayercompose.smart.importing.PlaylistLinkParser
import com.example.musicplayercompose.smart.importing.PlaylistUnavailableException
import com.example.musicplayercompose.smart.importing.SpotifyEmbedImporter
import com.example.musicplayercompose.smart.importing.YouTubePlaylistImporter
import com.example.musicplayercompose.smart.importing.readSpotifyPlaylistPages
import com.example.musicplayercompose.smart.network.SmartJson
import com.example.musicplayercompose.smart.providers.splitYouTubeSearchTitle
import com.example.musicplayercompose.smart.spotify.SpotifyPagingDto
import com.example.musicplayercompose.smart.spotify.SpotifyPlaylistItemDto
import com.example.musicplayercompose.smart.spotify.SpotifyTrackDto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixtures are trimmed from real pages/responses fetched during development. */
class PlaylistImportTest {

    @Test fun `Spotify pagination keeps tracks beyond the public preview in order`() = runBlocking {
        val url = "https://api.spotify.com/v1/playlists/example/items?offset=100&limit=100"
        val first = SpotifyPagingDto(
            items = (1..100).map { SpotifyPlaylistItemDto(item = SpotifyTrackDto(id = "$it")) },
            next = url
        )
        val tracks = readSpotifyPlaylistPages("example", first) {
            assertEquals(url, it)
            SpotifyPagingDto(
                items = listOf(SpotifyPlaylistItemDto(item = SpotifyTrackDto(id = "101"))),
                offset = 100
            )
        }
        assertEquals((1..101).map { "$it" }, tracks.map { it.content?.id })
    }

    @Test fun `playlist summary keeps live transfer counts alongside completed downloads`() {
        val active = listOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING, DownloadStatus.FAILED)
        assertEquals(
            "Finding sources… · 1 downloading · 1 queued · 1 failed · 2 downloaded",
            playlistProgressLabel(2, active, checking = true)
        )
        assertEquals("4 downloaded", playlistProgressLabel(4, emptyList(), checking = false))
    }

    @Test fun `identifies title first YouTube results using the searched credits`() {
        val query = SearchQuery("Cheema Y Brownie", artist = "Cheema Y", title = "Brownie")
        assertEquals(
            "Cheema Y" to "Brownie",
            splitYouTubeSearchTitle("Brownie - Cheema Y & Gur Sidhu | Lyrics", "ta editor", query)
        )
        assertEquals(
            "Brownie" to "Another Artist",
            splitYouTubeSearchTitle("Brownie - Another Artist", "Uploader", query)
        )
    }

    private fun playlist(text: String) = (PlaylistLinkParser.parse(text) as ParsedLink.Playlist).link

    @Test fun `links from all three services are recognised`() {
        assertEquals(PlaylistLink.Spotify("37i9dQZF1DXcBWIGoYBM5M"), playlist("Listen: https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=x"))
        assertEquals(PlaylistLink.YouTube("PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG"), playlist("https://music.youtube.com/playlist?list=PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG&si=abc"))
        assertEquals(PlaylistLink.YouTube("RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs"), playlist("https://www.youtube.com/playlist?list=RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs"))
        assertEquals(PlaylistLink.YouTube("PLabcdefghijk"), playlist("https://www.youtube.com/watch?v=oIv_Y2RPQ_A&list=PLabcdefghijk"))
        assertEquals(PlaylistLink.YouTube("PLabcdefghijk"), playlist("https://music.youtube.com/browse/VLPLabcdefghijk"))
        assertEquals(PlaylistLink.Deezer("908622995"), playlist("https://www.deezer.com/en/playlist/908622995"))
        assertEquals(ParsedLink.Short("https://link.deezer.com/s/30ABCdef"), PlaylistLinkParser.parse("https://link.deezer.com/s/30ABCdef"))
    }

    @Test fun `song links, private lists and mixes are explained`() {
        assertEquals(ParsedLink.YouTubeVideo("oIv_Y2RPQ_A"), PlaylistLinkParser.parse("https://music.youtube.com/watch?v=oIv_Y2RPQ_A"))
        assertEquals(ParsedLink.YouTubeVideo("oIv_Y2RPQ_A"), PlaylistLinkParser.parse("https://youtu.be/oIv_Y2RPQ_A"))
        assertTrue(PlaylistLinkParser.parse("https://www.youtube.com/playlist?list=LL") is ParsedLink.Unsupported)
        assertTrue(PlaylistLinkParser.parse("https://www.youtube.com/watch?v=oIv_Y2RPQ_A&list=RDoIv_Y2RPQ_A") is ParsedLink.Unsupported)
        assertNull(PlaylistLinkParser.validationError("https://www.deezer.com/playlist/908622995"))
        assertTrue(PlaylistLinkParser.validationError("https://music.youtube.com/watch?v=oIv_Y2RPQ_A")!!.contains("song link"))
        assertTrue(PlaylistLinkParser.validationError("hello")!!.contains("YouTube Music"))
    }

    @Test fun `storage ids round trip per source`() {
        listOf(PlaylistLink.Spotify("37i9dQZF1DXcBWIGoYBM5M"), PlaylistLink.Deezer("123"), PlaylistLink.YouTube("PLabc")).forEach {
            assertEquals(it, PlaylistLink.fromStorageId(it.storageId))
        }
        assertEquals("deezer:123", PlaylistLink.Deezer("123").storageId)
    }

    @Test fun `spotify embed page yields tracks without an account`() {
        val html = """<html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{
            "type":"playlist","name":"Today’s Top Hits","subtitle":"Spotify","coverArt":{"sources":[{"url":"https://i.scdn.co/image/ab67"}]},
            "trackList":[
              {"uri":"spotify:track:3sK8wGT43QFpWrvNQsrQya","title":"DtMF","subtitle":"Bad Bunny","duration":237117,"entityType":"track"},
              {"uri":"spotify:track:4HCOHRCSQelz2GPX8iTamO","title":"Flower In A Hurricane","subtitle":"Justice, Tame Impala, SZA","duration":224877,"entityType":"track"},
              {"uri":"spotify:episode:x","title":"Podcast","subtitle":"Show","duration":1,"entityType":"episode"}]}}}}}}</script></html>"""
        val p = SpotifyEmbedImporter.parse(html)
        assertEquals("Today’s Top Hits", p.name)
        assertEquals(2, p.tracks.size)
        assertEquals(listOf("Justice", "Tame Impala", "SZA"), p.tracks[1].artists)
        assertEquals(237_117L, p.tracks[0].durationMs)
        assertTrue(p.complete)
    }

    @Test fun `unreadable pages raise a clear error`() {
        val e = runCatching { SpotifyEmbedImporter.parse("<html>nope</html>") }.exceptionOrNull()
        assertTrue(e is PlaylistUnavailableException)
        assertTrue(runCatching { YouTubePlaylistImporter.parse("<html></html>") }.exceptionOrNull() is PlaylistUnavailableException)
    }

    @Test fun `youtube playlist page yields artist, title, duration and popularity`() {
        val html = """<script>var ytInitialData = {"metadata":{"playlistMetadataRenderer":{"title":"The Hit List","description":""}},
          "contents":{"items":[
            {"lockupViewModel":{"contentId":"oIv_Y2RPQ_A","contentType":"LOCKUP_CONTENT_TYPE_VIDEO",
              "contentImage":{"thumbnailViewModel":{"overlays":[{"badge":{"text":"3:22"}}]}},
              "metadata":{"lockupMetadataViewModel":{"title":{"content":"Olivia Dean - Man I Need (Official Video)"},
                "metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"Olivia Dean"}}]},{"metadataParts":[{"text":{"content":"136M"}}]}]}}}}}},
            {"playlistVideoRenderer":{"videoId":"abcdefghijk","title":{"runs":[{"text":"Dil Diyan Gallan"}]},
              "shortBylineText":{"runs":[{"text":"Atif Aslam - Topic"}]},"lengthSeconds":"260"}},
            {"playlistVideoRenderer":{"videoId":"zzzzzzzzzzz","title":{"runs":[{"text":"[Private video]"}]}}},
            {"lockupViewModel":{"contentId":"PLother","contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST"}}
          ]}};</script>"""
        val p = YouTubePlaylistImporter.parse(html)
        assertEquals("The Hit List", p.name)
        assertEquals(2, p.tracks.size)
        val first = p.tracks[0]
        assertEquals(listOf("Olivia Dean"), first.artists)
        assertEquals("Man I Need", first.title)
        assertEquals(202_000L, first.durationMs)
        assertTrue(first.popularity!! > 80)
        assertEquals(listOf("Atif Aslam"), p.tracks[1].artists)
        assertEquals(260_000L, p.tracks[1].durationMs)
    }

    @Test fun `video titles and view counts are cleaned up`() {
        assertEquals("Atif Aslam" to "Tera Hone Laga Hoon", YouTubePlaylistImporter.splitTitle("Atif Aslam - Tera Hone Laga Hoon", "T-Series"))
        assertEquals("Atif Aslam" to "Jeena Jeena", YouTubePlaylistImporter.splitTitle("Jeena Jeena", "Atif Aslam - Topic"))
        assertEquals("Song", YouTubePlaylistImporter.cleanVideoTitle("Song (Official Music Video) [HD]"))
        assertEquals("Song (Remix)", YouTubePlaylistImporter.cleanVideoTitle("Song (Remix)"))
        assertEquals(136_000_000L, YouTubePlaylistImporter.parseViews("136M"))
        assertEquals(1_200L, YouTubePlaylistImporter.parseViews("1.2K views"))
        assertEquals(5_432L, YouTubePlaylistImporter.parseViews("5,432 views"))
        assertNull(YouTubePlaylistImporter.parseViews("3 weeks ago"))
    }

    @Test fun `deezer playlist responses parse`() {
        val meta = SmartJson.decodeFromString<DeezerPlaylist>(
            """{"id":908622995,"title":"En mode 60","nb_tracks":50,"picture_medium":"https://cdn-images.dzcdn.net/images/playlist/4f/250x250.jpg","checksum":"7a26","creator":{"id":1687950,"name":"Alexandre"}}"""
        )
        assertEquals(50, meta.trackCount)
        assertEquals("Alexandre", meta.creator?.name)
        val tracks = SmartJson.decodeFromString<DeezerList<DeezerTrack>>(
            """{"data":[{"id":1,"title":"Hey Jude (Remastered 2015)","duration":431,"rank":800000,"artist":{"id":1,"name":"The Beatles"},"album":{"id":2,"title":"1"}}],"total":50,"next":"https://api.deezer.com/playlist/908622995/tracks?index=1"}"""
        )
        assertEquals("The Beatles", tracks.data.single().artist?.name)
        assertFalse(tracks.next.isNullOrBlank())
        val missing = SmartJson.decodeFromString<DeezerPlaylist>("""{"error":{"type":"DataException","message":"no data","code":800}}""")
        assertEquals(800, missing.error?.code)
    }
}
