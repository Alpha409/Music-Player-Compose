package com.example.musicplayercompose.smart

import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.SearchQuery
import com.example.musicplayercompose.smart.discovery.DeezerList
import com.example.musicplayercompose.smart.discovery.DeezerTrack
import com.example.musicplayercompose.smart.discovery.ITunesResponse
import com.example.musicplayercompose.smart.network.SmartJson
import com.example.musicplayercompose.smart.network.parseDurationMs
import com.example.musicplayercompose.smart.network.rankToPopularity
import com.example.musicplayercompose.smart.providers.DeezerProvider.Companion.toOnlineTrack
import com.example.musicplayercompose.smart.providers.IaMetadata
import com.example.musicplayercompose.smart.providers.IaSearchResponse
import com.example.musicplayercompose.smart.providers.InternetArchiveProvider
import com.example.musicplayercompose.smart.providers.JamendoResponse
import com.example.musicplayercompose.smart.providers.isDownloadLicense
import com.example.musicplayercompose.smart.providers.licenseLabel
import com.example.musicplayercompose.smart.spotify.SpotifyPagingDto
import com.example.musicplayercompose.smart.spotify.SpotifyPlaylistDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixtures are trimmed copies of real responses from each API. */
class ProviderParsingTest {

    @Test fun `deezer search response maps to a preview-only track`() {
        val json = """{"data":[{"id":1676377387,"readable":true,"title":"Asma-ul-Husna","title_short":"Asma-ul-Husna","duration":215,"rank":183336,
            "preview":"https://cdnt-preview.dzcdn.net/api/1/1/4/1/9/0/419e.mp3?hdnea=exp=1","artist":{"id":405736,"name":"Atif Aslam",
            "picture_medium":"https://cdn-images.dzcdn.net/images/artist/0ea9/250x250-000000-80-0-0.jpg","type":"artist"},
            "album":{"id":300676637,"title":"Asma-ul-Husna","cover_medium":"https://cdn-images.dzcdn.net/images/cover/a1bf/250x250.jpg","type":"album"},"type":"track"}],"total":76}"""
        val list = SmartJson.decodeFromString<DeezerList<DeezerTrack>>(json)
        val track = list.data.single().toOnlineTrack()
        assertEquals("Atif Aslam", track.artist)
        assertEquals(215_000L, track.durationMs)
        assertFalse(track.downloadable)
        assertTrue(track.previewUrl!!.startsWith("https://"))
        assertEquals(rankToPopularity(183336), track.popularity)
    }

    @Test fun `deezer errors are surfaced`() {
        val list = SmartJson.decodeFromString<DeezerList<DeezerTrack>>("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""")
        assertEquals(4, list.error?.code)
        assertTrue(list.data.isEmpty())
    }

    @Test fun `itunes response with leading whitespace parses`() {
        val json = "\n\n\n{\n \"resultCount\":1,\n \"results\": [{\"wrapperType\":\"track\", \"kind\":\"song\", \"trackId\":1537031094, " +
            "\"artistName\":\"Atif Aslam & Pritam\", \"collectionName\":\"Race\", \"trackName\":\"Pehli Nazar Mein\", " +
            "\"previewUrl\":\"https://audio-ssl.itunes.apple.com/x.m4a\", \"artworkUrl100\":\"https://is1-ssl.mzstatic.com/a/100x100bb.jpg\", " +
            "\"trackTimeMillis\":312000, \"releaseDate\":\"2008-01-25T08:00:00Z\", \"primaryGenreName\":\"Bollywood\"}]}"
        val r = SmartJson.decodeFromString<ITunesResponse>(json)
        assertEquals("Pehli Nazar Mein", r.results.single().trackName)
        assertEquals(312_000L, r.results.single().trackTimeMillis)
    }

    @Test fun `spotify playlist and paging accept both item and track field names`() {
        val meta = SmartJson.decodeFromString<SpotifyPlaylistDto>("""{"id":"p","name":"Mix","snapshot_id":"s1","items":{"total":2},"owner":{"display_name":"Me"}}""")
        assertEquals(2, meta.total)
        val page = SmartJson.decodeFromString<SpotifyPagingDto>(
            """{"items":[{"track":{"id":"t1","name":"A","type":"track","duration_ms":1000,"artists":[{"id":"a1","name":"X"}],"album":{"name":"Al","release_date":"2019-05-01","images":[]}}},
               {"item":{"id":"t2","name":"B","type":"track","duration_ms":2000,"artists":[{"name":"Y"}]}},
               {"track":null,"is_local":false}],"next":null,"total":3}"""
        )
        assertEquals(listOf("A", "B"), page.items.mapNotNull { it.content?.name })
    }

    @Test fun `internet archive search and metadata parse mixed field types`() {
        val search = SmartJson.decodeFromString<IaSearchResponse>(
            """{"response":{"numFound":310,"start":0,"docs":[{"creator":"New Fashioned","downloads":97,"identifier":"CompleteMe_201603",
               "licenseurl":"http://creativecommons.org/licenses/by-nc-sa/3.0/","subject":["music","pop"],"title":"Complete Me","year":2016},
               {"identifier":"x","subject":"@PumpUpThaVolume","title":["T"],"year":"2012"}]}}"""
        )
        assertEquals(2, search.response!!.docs.size)

        val meta = SmartJson.decodeFromString<IaMetadata>(
            """{"metadata":{"identifier":"CompleteMe_201603","title":"Complete Me","creator":"New Fashioned",
               "licenseurl":"http://creativecommons.org/licenses/by-nc-sa/3.0/","date":"2016-03-30","subject":["music","pop","rock"]},
               "files":[
                 {"name":"Complete Me.mp3","source":"original","size":"8645566","sha1":"0d8dc860baa4fd1e55accf3e8b4618a2d2c96da3","format":"VBR MP3","length":"216.08","artist":"New Fashioned","title":"Complete Me"},
                 {"name":"Complete Me.ogg","source":"derivative","format":"Ogg Vorbis","original":"Complete Me.mp3","size":"2364885","length":"216.08"},
                 {"name":"Complete Me.png","source":"derivative","format":"PNG","original":"Complete Me.mp3"},
                 {"name":"secret.flac","source":"original","format":"Flac","private":"true"},
                 {"name":"CompleteMe_201603_meta.xml","source":"original","format":"Metadata"}]}"""
        )
        val tracks = InternetArchiveProvider.extractTracks("CompleteMe_201603", meta, 10)
        val t = tracks.single()
        assertEquals("Complete Me", t.title)
        assertEquals("New Fashioned", t.artist)
        assertEquals(216_080L, t.durationMs)
        assertEquals(2016, t.year)
        assertEquals("Complete Me.mp3", t.fileFor(AudioQuality.NORMAL).name)
        assertEquals("Complete Me.mp3", t.fileFor(AudioQuality.ORIGINAL).name)
        assertTrue(InternetArchiveProvider.isAccessible(meta))
    }

    @Test fun `archive queries are escaped and restricted to licensed audio`() {
        val q = InternetArchiveProvider.buildQuery(SearchQuery("AC/DC: \"Back\" (in) Black", SearchField.ANY))
        assertFalse(q.contains("\""+ "Back"))
        assertTrue(q.contains("licenseurl:*creativecommons.org*"))
        val structured = InternetArchiveProvider.buildQuery(SearchQuery("x", SearchField.ANY, artist = "Kevin MacLeod", title = "Monkeys Spinning Monkeys"))
        assertTrue(structured.startsWith("title:(Monkeys Spinning Monkeys) AND creator:(Kevin MacLeod)"))
        assertEquals("Complete%20Me.mp3", InternetArchiveProvider.encodePath("Complete Me.mp3"))
    }

    @Test fun `jamendo response respects the per-track download flag`() {
        val r = SmartJson.decodeFromString<JamendoResponse>(
            """{"headers":{"status":"success","code":0,"error_message":"","results_count":2},"results":[
               {"id":"168","name":"J'm'e FPM","duration":183,"artist_name":"TriFace","album_name":"Premiers Jets","audio":"https://prod-1.storage.jamendo.com/?trackid=168&format=mp31",
                "audiodownload":"https://prod-1.storage.jamendo.com/download/track/168/mp32/","audiodownload_allowed":true,"license_ccurl":"http://creativecommons.org/licenses/by-nc-sa/2.0/fr/",
                "musicinfo":{"tags":{"genres":["rock"],"vartags":[]}}},
               {"id":"169","name":"Locked","duration":200,"artist_name":"Someone","audiodownload_allowed":false}]}"""
        )
        assertEquals("success", r.headers.status)
        assertTrue(r.results[0].audioDownloadAllowed)
        assertFalse(r.results[1].audioDownloadAllowed)
        assertEquals(listOf("rock"), r.results[0].musicInfo?.tags?.genres)
    }

    @Test fun `licence helpers recognise creative commons and public domain`() {
        assertEquals("CC BY-NC-SA 3.0", licenseLabel("http://creativecommons.org/licenses/by-nc-sa/3.0/"))
        assertEquals("CC0 (public domain)", licenseLabel("https://creativecommons.org/publicdomain/zero/1.0/"))
        assertTrue(isDownloadLicense("http://creativecommons.org/licenses/by/4.0/"))
        assertFalse(isDownloadLicense("https://example.com/all-rights-reserved"))
        assertFalse(isDownloadLicense(null))
        assertNull(licenseLabel(""))
    }

    @Test fun `durations parse in seconds and clock formats`() {
        assertEquals(216_080L, parseDurationMs("216.08"))
        assertEquals(216_000L, parseDurationMs("3:36"))
        assertEquals(3_723_000L, parseDurationMs("1:02:03"))
        assertNull(parseDurationMs("abc"))
    }
}
