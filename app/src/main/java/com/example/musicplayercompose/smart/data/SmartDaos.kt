package com.example.musicplayercompose.smart.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class PlaylistTrackKey(val playlistId: String, val matchKey: String)

data class DownloadedPlaylist(val id: String, val name: String, val imageUrl: String?, val songCount: Int)

data class DownloadedPlaylistTrack(
    @Embedded val download: DownloadedSongEntity,
    val position: Int,
    val durationMs: Long?
)

private const val PLAYLIST_DOWNLOAD_JOIN =
    " JOIN downloaded_songs d ON d.id = (" +
        "SELECT id FROM downloaded_songs WHERE matchKey = t.matchKey AND state = 'PRESENT' ORDER BY id DESC LIMIT 1) "

@Dao
interface PlaylistImportDao {
    @Query("SELECT * FROM imported_playlists ORDER BY importedAt DESC")
    fun observePlaylists(): Flow<List<ImportedPlaylistEntity>>

    @Query("SELECT DISTINCT playlistId, matchKey FROM playlist_tracks")
    fun observeTrackKeys(): Flow<List<PlaylistTrackKey>>

    @Query(
        "SELECT p.spotifyId AS id, p.name, p.imageUrl, count(*) AS songCount " +
            "FROM imported_playlists p JOIN playlist_tracks t ON t.playlistId = p.spotifyId" +
            PLAYLIST_DOWNLOAD_JOIN + "GROUP BY p.spotifyId ORDER BY p.importedAt DESC"
    )
    fun observeDownloadedPlaylists(): Flow<List<DownloadedPlaylist>>

    @Query(
        "SELECT d.*, t.position, t.durationMs FROM playlist_tracks t" +
            PLAYLIST_DOWNLOAD_JOIN + "WHERE t.playlistId = :id ORDER BY t.position"
    )
    fun observeDownloadedPlaylistTracks(id: String): Flow<List<DownloadedPlaylistTrack>>

    @Query("SELECT * FROM imported_playlists WHERE spotifyId = :id")
    fun observePlaylist(id: String): Flow<ImportedPlaylistEntity?>

    @Query("SELECT * FROM imported_playlists WHERE spotifyId = :id")
    suspend fun getPlaylist(id: String): ImportedPlaylistEntity?

    @Query("SELECT * FROM imported_playlists")
    suspend fun getPlaylists(): List<ImportedPlaylistEntity>

    // Upsert (not REPLACE): REPLACE deletes the row first, which would cascade-delete its tracks.
    @Upsert
    suspend fun upsertPlaylist(playlist: ImportedPlaylistEntity)

    @Query("UPDATE imported_playlists SET syncState = :state, error = :error WHERE spotifyId = :id")
    suspend fun setSyncState(id: String, state: String, error: String?)

    @Query("DELETE FROM imported_playlists WHERE spotifyId = :id")
    suspend fun deletePlaylist(id: String)

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :id ORDER BY position")
    fun observeTracks(id: String): Flow<List<PlaylistTrackEntity>>

    @Query("SELECT * FROM playlist_tracks")
    suspend fun allTracks(): List<PlaylistTrackEntity>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :id ORDER BY position")
    suspend fun tracks(id: String): List<PlaylistTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<PlaylistTrackEntity>)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id")
    suspend fun clearTracks(id: String)

    @Transaction
    suspend fun savePlaylistWithTracks(playlist: ImportedPlaylistEntity, tracks: List<PlaylistTrackEntity>) {
        upsertPlaylist(playlist)
        replaceTracks(playlist.spotifyId, tracks)
    }

    @Transaction
    suspend fun replaceTracks(id: String, tracks: List<PlaylistTrackEntity>) {
        clearTracks(id)
        tracks.chunked(500).forEach { insertTracks(it) }
    }

    @Query(
        "UPDATE playlist_tracks SET availability = :availability, availProvider = :provider, availTrackId = :trackId, " +
            "availCheckedAt = :checkedAt WHERE matchKey = :matchKey"
    )
    suspend fun setAvailability(matchKey: String, availability: String, provider: String?, trackId: String?, checkedAt: Long)
}

@Dao
interface TasteDao {
    @Query("SELECT * FROM favorite_artists ORDER BY excluded ASC, pinned DESC, (weight + adjustment) DESC, name COLLATE NOCASE")
    fun observeArtists(): Flow<List<FavoriteArtistEntity>>

    @Query("SELECT * FROM favorite_artists")
    suspend fun getArtists(): List<FavoriteArtistEntity>

    @Query("SELECT * FROM favorite_artists WHERE nameKey = :key")
    suspend fun getArtist(key: String): FavoriteArtistEntity?

    @Upsert
    suspend fun upsertArtists(artists: List<FavoriteArtistEntity>)

    @Query("UPDATE favorite_artists SET excluded = :excluded WHERE nameKey = :key")
    suspend fun setArtistExcluded(key: String, excluded: Boolean)

    @Query("UPDATE favorite_artists SET pinned = :pinned WHERE nameKey = :key")
    suspend fun setArtistPinned(key: String, pinned: Boolean)

    @Query("UPDATE favorite_artists SET adjustment = :adjustment WHERE nameKey = :key")
    suspend fun setArtistAdjustment(key: String, adjustment: Double)

    @Query("UPDATE favorite_artists SET deezerId = :deezerId, imageUrl = COALESCE(imageUrl, :imageUrl) WHERE nameKey = :key")
    suspend fun setArtistDeezer(key: String, deezerId: Long, imageUrl: String?)

    @Query("UPDATE favorite_artists SET genres = :genres WHERE nameKey = :key")
    suspend fun setArtistGenres(key: String, genres: String)

    @Query("DELETE FROM favorite_artists WHERE nameKey = :key")
    suspend fun deleteArtist(key: String)

    /** Drops computed artists that fell out of the profile, keeping anything the user touched. */
    @Query("DELETE FROM favorite_artists WHERE updatedAt < :generation AND manual = 0 AND pinned = 0 AND excluded = 0 AND adjustment = 0")
    suspend fun deleteStaleArtists(generation: Long)

    @Query("UPDATE favorite_artists SET weight = 0, occurrences = 0 WHERE updatedAt < :generation")
    suspend fun zeroStaleArtists(generation: Long)

    @Query("SELECT * FROM music_preferences ORDER BY type, excluded ASC, (weight + adjustment) DESC")
    fun observePreferences(): Flow<List<MusicPreferenceEntity>>

    @Query("SELECT * FROM music_preferences")
    suspend fun getPreferences(): List<MusicPreferenceEntity>

    @Upsert
    suspend fun upsertPreferences(preferences: List<MusicPreferenceEntity>)

    @Query("UPDATE music_preferences SET excluded = :excluded WHERE type = :type AND value = :value")
    suspend fun setPreferenceExcluded(type: String, value: String, excluded: Boolean)

    @Query("UPDATE music_preferences SET adjustment = :adjustment WHERE type = :type AND value = :value")
    suspend fun setPreferenceAdjustment(type: String, value: String, adjustment: Double)

    @Query("DELETE FROM music_preferences WHERE type = :type AND value = :value")
    suspend fun deletePreference(type: String, value: String)

    @Query("DELETE FROM music_preferences WHERE updatedAt < :generation AND manual = 0 AND excluded = 0 AND adjustment = 0")
    suspend fun deleteStalePreferences(generation: Long)

    @Query("UPDATE music_preferences SET weight = 0, occurrences = 0 WHERE updatedAt < :generation")
    suspend fun zeroStalePreferences(generation: Long)
}

@Dao
interface DiscoveryDao {
    @Query(
        "SELECT * FROM discovered_songs WHERE batchId = (SELECT MAX(batchId) FROM discovered_songs) AND feedback >= 0 " +
            "ORDER BY score DESC"
    )
    fun observeCurrent(): Flow<List<DiscoveredSongEntity>>

    @Query("SELECT * FROM discovered_songs WHERE batchId = (SELECT MAX(batchId) FROM discovered_songs) AND feedback >= 0 ORDER BY score DESC LIMIT :limit")
    suspend fun currentTop(limit: Int): List<DiscoveredSongEntity>

    @Query("SELECT MAX(batchId) FROM discovered_songs")
    suspend fun latestBatch(): Long?

    @Query("SELECT * FROM discovered_songs WHERE id = :id")
    suspend fun get(id: String): DiscoveredSongEntity?

    @Query("SELECT * FROM discovered_songs WHERE id IN (:ids)")
    suspend fun getAll(ids: List<String>): List<DiscoveredSongEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(songs: List<DiscoveredSongEntity>)

    @Query("DELETE FROM discovered_songs WHERE batchId < :batch AND feedback = 0")
    suspend fun deleteOldBatches(batch: Long)

    @Query("SELECT DISTINCT matchKey FROM discovered_songs WHERE feedback < 0")
    suspend fun dismissedKeys(): List<String>

    @Query("SELECT * FROM discovered_songs WHERE feedback > 0")
    suspend fun likedSongs(): List<DiscoveredSongEntity>

    @Query("SELECT * FROM discovered_songs WHERE feedback != 0")
    suspend fun songsWithFeedback(): List<DiscoveredSongEntity>

    @Query("UPDATE discovered_songs SET feedback = :feedback WHERE matchKey = :matchKey")
    suspend fun setFeedback(matchKey: String, feedback: Int)

    @Query(
        "UPDATE discovered_songs SET availability = :availability, availProvider = :provider, availTrackId = :trackId, " +
            "availCheckedAt = :checkedAt WHERE matchKey = :matchKey"
    )
    suspend fun setAvailability(matchKey: String, availability: String, provider: String?, trackId: String?, checkedAt: Long)
}

data class DownloadedSongRow(
    @Embedded val song: DownloadedSongEntity,
    val isFavorite: Boolean?,
    val playCount: Int?,
    val lastPlayedAt: Long?
)

data class CategoryUsageRow(val category: String, val bytes: Long, val count: Int)

private const val DOWNLOADED_SELECT =
    "SELECT d.*, st.isFavorite AS isFavorite, st.playCount AS playCount, st.lastPlayedAt AS lastPlayedAt " +
        "FROM downloaded_songs d LEFT JOIN song_stats st ON st.songId = d.mediaStoreId "

@Dao
interface DownloadDao {
    // region tasks
    @Query("SELECT * FROM download_tasks ORDER BY CASE status WHEN 'DOWNLOADING' THEN 0 WHEN 'QUEUED' THEN 1 WHEN 'PENDING' THEN 2 WHEN 'PAUSED' THEN 3 WHEN 'FAILED' THEN 4 ELSE 5 END, priority, createdAt")
    fun observeTasks(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE id = :id")
    suspend fun getTask(id: Long): DownloadTaskEntity?

    @Insert
    suspend fun insertTask(task: DownloadTaskEntity): Long

    @Query("SELECT * FROM download_tasks WHERE status = 'QUEUED' AND id NOT IN (:exclude) ORDER BY priority, createdAt, id LIMIT :limit")
    suspend fun nextQueued(limit: Int, exclude: List<Long>): List<DownloadTaskEntity>

    @Query("SELECT COUNT(*) FROM download_tasks WHERE status = :status")
    suspend fun countWithStatus(status: String): Int

    @Query("SELECT * FROM download_tasks WHERE status IN ('PENDING', 'QUEUED', 'DOWNLOADING', 'PAUSED')")
    suspend fun activeTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status = 'PENDING' ORDER BY priority, createdAt")
    suspend fun pendingTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE status IN ('PENDING', 'QUEUED', 'DOWNLOADING', 'PAUSED') AND (matchKey = :matchKey OR (provider = :provider AND providerTrackId = :trackId)) LIMIT 1")
    suspend fun findActive(matchKey: String, provider: String, trackId: String): DownloadTaskEntity?

    @Query("UPDATE download_tasks SET status = :status, error = :error, speedBps = 0, updatedAt = :now WHERE id = :id")
    suspend fun setStatus(id: Long, status: String, error: String?, now: Long)

    /** Moves a task only if it is still in [expected]; returns rows changed. Prevents a late worker update clobbering a pause/cancel. */
    @Query("UPDATE download_tasks SET status = :status, error = :error, speedBps = 0, updatedAt = :now WHERE id = :id AND status = :expected")
    suspend fun transition(id: Long, expected: String, status: String, error: String?, now: Long): Int

    @Query("UPDATE download_tasks SET bytesDownloaded = :bytes, totalBytes = COALESCE(:total, totalBytes), speedBps = :speed, updatedAt = :now WHERE id = :id")
    suspend fun setProgress(id: Long, bytes: Long, total: Long?, speed: Long, now: Long)

    @Query("UPDATE download_tasks SET attempts = attempts + 1 WHERE id = :id")
    suspend fun incrementAttempts(id: Long)

    @Query("UPDATE download_tasks SET attempts = 0 WHERE id = :id")
    suspend fun resetAttempts(id: Long)

    @Query("UPDATE download_tasks SET status = 'PAUSED', speedBps = 0, updatedAt = :now WHERE id = :id AND status IN ('PENDING', 'QUEUED', 'DOWNLOADING')")
    suspend fun pauseIfActive(id: Long, now: Long): Int

    @Query("UPDATE download_tasks SET status = 'CANCELLED', speedBps = 0, updatedAt = :now WHERE id = :id AND status IN ('PENDING', 'QUEUED', 'DOWNLOADING', 'PAUSED', 'FAILED')")
    suspend fun cancelIfActive(id: Long, now: Long): Int

    @Query("UPDATE download_tasks SET status = 'QUEUED', attempts = 0, error = NULL, updatedAt = :now WHERE id = :id AND status IN ('FAILED', 'CANCELLED')")
    suspend fun retryTask(id: Long, now: Long): Int

    /** Manual downloads parked for low device space get another try at the start of every queue run. */
    @Query("UPDATE download_tasks SET status = 'QUEUED', error = NULL, updatedAt = :now WHERE status = 'PENDING' AND category = 'MANUAL'")
    suspend fun promotePendingManual(now: Long)

    @Query("UPDATE download_tasks SET status = 'COMPLETED', speedBps = 0, error = NULL, completedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun markCompleted(id: Long, now: Long)

    @Query("UPDATE download_tasks SET status = 'QUEUED', speedBps = 0 WHERE status = 'DOWNLOADING'")
    suspend fun requeueInterrupted(): Int

    @Query("UPDATE download_tasks SET status = 'PAUSED', speedBps = 0, updatedAt = :now WHERE status IN ('QUEUED', 'DOWNLOADING', 'PENDING')")
    suspend fun pauseAll(now: Long)

    @Query("UPDATE download_tasks SET status = 'QUEUED', updatedAt = :now WHERE status = 'PAUSED'")
    suspend fun resumeAll(now: Long)

    @Query("UPDATE download_tasks SET status = 'QUEUED', attempts = 0, error = NULL, updatedAt = :now WHERE status = 'FAILED'")
    suspend fun retryAllFailed(now: Long)

    @Query("DELETE FROM download_tasks WHERE id = :id")
    suspend fun deleteTask(id: Long)

    @Query("DELETE FROM download_tasks WHERE status IN ('COMPLETED', 'CANCELLED')")
    suspend fun clearFinished()
    // endregion

    // region downloaded songs
    @Insert
    suspend fun insertDownloaded(song: DownloadedSongEntity): Long

    @Query(DOWNLOADED_SELECT + "WHERE d.state = 'PRESENT' ORDER BY d.downloadedAt DESC")
    fun observeDownloaded(): Flow<List<DownloadedSongRow>>

    @Query(DOWNLOADED_SELECT + "WHERE d.state = 'PRESENT'")
    suspend fun presentDownloaded(): List<DownloadedSongRow>

    @Query(DOWNLOADED_SELECT + "WHERE d.state != 'PRESENT' ORDER BY d.removedAt DESC LIMIT 100")
    fun observeRemoved(): Flow<List<DownloadedSongRow>>

    @Query("SELECT * FROM downloaded_songs WHERE id = :id")
    suspend fun getDownloaded(id: Long): DownloadedSongEntity?

    @Query("SELECT * FROM downloaded_songs WHERE state = 'PRESENT' AND id IN (:ids)")
    suspend fun getPresentDownloads(ids: List<Long>): List<DownloadedSongEntity>

    @Query("SELECT * FROM downloaded_songs WHERE state = 'PRESENT' AND sha256 = :sha LIMIT 1")
    suspend fun findPresentBySha(sha: String): DownloadedSongEntity?

    @Query("SELECT * FROM downloaded_songs WHERE state = 'PRESENT' AND matchKey = :matchKey LIMIT 1")
    suspend fun findPresentByMatchKey(matchKey: String): DownloadedSongEntity?

    @Query("SELECT DISTINCT matchKey FROM downloaded_songs WHERE state = 'PRESENT'")
    suspend fun presentMatchKeys(): List<String>

    @Query("UPDATE downloaded_songs SET state = :state, removedAt = :removedAt WHERE id = :id")
    suspend fun setDownloadedState(id: Long, state: String, removedAt: Long?)

    @Query("UPDATE downloaded_songs SET keep = :keep WHERE id = :id")
    suspend fun setKeep(id: Long, keep: Boolean)

    @Query("UPDATE downloaded_songs SET mediaStoreId = :mediaStoreId WHERE id = :id")
    suspend fun setMediaStoreId(id: Long, mediaStoreId: Long)

    @Query("SELECT * FROM downloaded_songs WHERE state = 'PRESENT' AND mediaStoreId IS NULL")
    suspend fun unlinkedDownloads(): List<DownloadedSongEntity>

    @Query("SELECT category, SUM(sizeBytes) AS bytes, COUNT(*) AS count FROM downloaded_songs WHERE state = 'PRESENT' GROUP BY category")
    fun observeUsage(): Flow<List<CategoryUsageRow>>

    @Query("SELECT category, SUM(sizeBytes) AS bytes, COUNT(*) AS count FROM downloaded_songs WHERE state = 'PRESENT' GROUP BY category")
    suspend fun usage(): List<CategoryUsageRow>
    // endregion

    // region history
    @Insert
    suspend fun insertHistory(event: DownloadHistoryEntity)

    @Query("SELECT * FROM download_history ORDER BY timestamp DESC LIMIT :limit")
    fun observeHistory(limit: Int): Flow<List<DownloadHistoryEntity>>

    /** Songs the user (or cleanup) already removed or cancelled: never auto-download them again. */
    @Query("SELECT DISTINCT matchKey FROM download_history WHERE event IN ('REMOVED_AUTO', 'REMOVED_MANUAL', 'CANCELLED')")
    suspend fun rejectedKeys(): List<String>

    @Query("SELECT matchKey FROM download_history WHERE event = 'FAILED' GROUP BY matchKey HAVING COUNT(*) >= :threshold")
    suspend fun repeatedlyFailedKeys(threshold: Int): List<String>
    // endregion
}

@Dao
interface StorageConfigDao {
    @Query("SELECT * FROM storage_configuration WHERE id = 1")
    fun observe(): Flow<StorageConfigurationEntity?>

    @Query("SELECT * FROM storage_configuration WHERE id = 1")
    suspend fun get(): StorageConfigurationEntity?

    @Upsert
    suspend fun upsert(config: StorageConfigurationEntity)
}

data class LocalSongKeyRow(val id: Long, val title: String, val artist: String?, val durationMs: Long, val size: Long)

data class LocalArtistSignalRow(val artist: String?, val genre: String?, val plays: Int, val favorites: Int)

/** Read-only bridge into the existing library tables (songs / song_stats) owned by the MediaStore sync. */
@Dao
interface LibraryLinkDao {
    @Query("SELECT id, title, artist, durationMs, size FROM songs")
    suspend fun localSongs(): List<LocalSongKeyRow>

    @Query("SELECT COUNT(*) FROM songs")
    fun observeSongCount(): Flow<Int>

    @Query(
        "SELECT s.artist AS artist, MAX(s.genre) AS genre, COALESCE(SUM(st.playCount), 0) AS plays, " +
            "COALESCE(SUM(st.isFavorite), 0) AS favorites FROM songs s INNER JOIN song_stats st ON st.songId = s.id " +
            "WHERE st.playCount > 0 OR st.isFavorite = 1 GROUP BY s.artist"
    )
    suspend fun listeningSignals(): List<LocalArtistSignalRow>

    @Query("SELECT id FROM songs WHERE title = :title AND size = :size LIMIT 1")
    suspend fun findByTitleAndSize(title: String, size: Long): Long?
}
