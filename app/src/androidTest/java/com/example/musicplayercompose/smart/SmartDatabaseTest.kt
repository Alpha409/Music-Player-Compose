package com.example.musicplayercompose.smart

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.musicplayercompose.data.local.database.AppDatabase
import com.example.musicplayercompose.data.local.entity.SongStatsEntity
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.data.DownloadTaskEntity
import com.example.musicplayercompose.smart.data.DownloadedSongEntity
import com.example.musicplayercompose.smart.data.ImportedPlaylistEntity
import com.example.musicplayercompose.smart.data.PlaylistTrackEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmartDatabaseTest {
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    private fun playlist(id: String, name: String = "Mix") = ImportedPlaylistEntity(
        spotifyId = id, name = name, description = null, ownerName = null, imageUrl = null, snapshotId = "s", trackCount = 1,
        sourceUrl = "https://open.spotify.com/playlist/$id", importedAt = 1, refreshedAt = 1, syncState = "READY", error = null
    )

    private fun track(playlistId: String, position: Int, key: String) = PlaylistTrackEntity(
        playlistId = playlistId, position = position, spotifyTrackId = "t$position", title = "T$position", artists = "A",
        artistIds = null, album = null, releaseYear = 2020, durationMs = 1000, popularity = 50, isrc = null, artworkUrl = null,
        genres = "pop", language = "English", matchKey = key
    )

    private fun task(key: String, status: DownloadStatus, priority: Int, createdAt: Long) = DownloadTaskEntity(
        matchKey = key, title = key, artist = "A", album = null, artworkUrl = null, durationMs = 1000, provider = "jamendo",
        providerTrackId = key, quality = "NORMAL", category = "DISCOVERY", priority = priority, status = status.name,
        createdAt = createdAt, updatedAt = createdAt
    )

    @Test fun reimportingAPlaylistKeepsItsTracks() = runBlocking {
        val dao = db.playlistImportDao()
        dao.upsertPlaylist(playlist("p1"))
        dao.replaceTracks("p1", listOf(track("p1", 0, "a|x"), track("p1", 1, "b|x")))
        dao.upsertPlaylist(playlist("p1", name = "Renamed"))
        assertEquals(2, dao.tracks("p1").size)
        assertEquals("Renamed", dao.getPlaylist("p1")!!.name)
        dao.deletePlaylist("p1")
        assertTrue(dao.allTracks().isEmpty())
    }

    @Test fun queueOrdersByPriorityThenAgeAndGuardsTransitions() = runBlocking {
        val dao = db.downloadDao()
        val late = dao.insertTask(task("late", DownloadStatus.QUEUED, priority = 0, createdAt = 20))
        val early = dao.insertTask(task("early", DownloadStatus.QUEUED, priority = 0, createdAt = 10))
        dao.insertTask(task("low", DownloadStatus.QUEUED, priority = 4, createdAt = 1))
        dao.insertTask(task("paused", DownloadStatus.PAUSED, priority = 0, createdAt = 1))
        assertEquals(listOf(early, late), dao.nextQueued(2, listOf(-1L)).map { it.id })

        // A late worker update must not overwrite a pause the user made meanwhile.
        dao.setStatus(early, DownloadStatus.PAUSED.name, null, 30)
        assertEquals(0, dao.transition(early, DownloadStatus.DOWNLOADING.name, DownloadStatus.QUEUED.name, null, 31))
        assertEquals(DownloadStatus.PAUSED.name, dao.getTask(early)!!.status)

        assertNotNull(dao.findActive("late", "x", "y"))
        assertNull(dao.findActive("unknown", "x", "y"))
    }

    @Test fun downloadedSongsJoinLibraryFavouritesAndUsage() = runBlocking {
        val dao = db.downloadDao()
        val id = dao.insertDownloaded(
            DownloadedSongEntity(
                taskId = null, matchKey = "k", title = "T", artist = "A", album = null, artworkUrl = null, provider = "jamendo",
                providerTrackId = "1", category = "DISCOVERY", origin = "GENERAL", relevance = 0.5, isManual = false,
                fileUri = "content://media/external/audio/media/42", displayName = "A - T.mp3", mediaStoreId = 42,
                sizeBytes = 5_000_000, sha256 = "abc", mimeType = "audio/mpeg", quality = "NORMAL", licenseUrl = null, downloadedAt = 1
            )
        )
        db.statsDao().ensure(SongStatsEntity(42, isFavorite = true, playCount = 3))
        val row = dao.presentDownloaded().single()
        assertEquals(true, row.isFavorite)
        assertEquals(3, row.playCount)
        assertEquals(5_000_000L, dao.observeUsage().first().single().bytes)
        dao.setDownloadedState(id, "TRASHED", 2)
        assertTrue(dao.presentDownloaded().isEmpty())
        assertEquals(1, dao.observeRemoved().first().size)
    }
}

@RunWith(AndroidJUnit4::class)
class SmartMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test fun migratesFromV1KeepingLibraryData() {
        helper.createDatabase(DB, 1).apply {
            execSQL("INSERT INTO playlists (id, name, description, createdAt, updatedAt) VALUES (1, 'Mine', NULL, 1, 1)")
            execSQL("INSERT INTO song_stats (songId, isFavorite, playCount, lastPlayedAt) VALUES (7, 1, 12, 100)")
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 2, true)
        db.query("SELECT playCount FROM song_stats WHERE songId = 7").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(12, c.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM download_tasks").use { c -> assertTrue(c.moveToFirst()) }
        db.close()
    }

    private companion object {
        const val DB = "migration-test"
    }
}
