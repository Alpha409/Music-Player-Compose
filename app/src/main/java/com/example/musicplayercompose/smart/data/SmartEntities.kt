package com.example.musicplayercompose.smart.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.DownloadedState

/*
 * Smart Music tables (SRS 6.3). Enums are stored by name. Multi-valued text columns (artists, genres) use
 * "; " as the separator — see [joinList] / [splitList].
 */

const val LIST_SEPARATOR = "; "

fun joinList(values: Collection<String>): String = values.filter { it.isNotBlank() }.joinToString(LIST_SEPARATOR)
fun splitList(value: String?): List<String> = value.orEmpty().split(LIST_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }

/** A Spotify playlist the user shared with the app. Used only as a taste/metadata source, never for audio. */
@Entity(tableName = "imported_playlists")
data class ImportedPlaylistEntity(
    @PrimaryKey val spotifyId: String,
    val name: String,
    val description: String?,
    val ownerName: String?,
    val imageUrl: String?,
    val snapshotId: String?,
    val trackCount: Int,
    val sourceUrl: String,
    val importedAt: Long,
    val refreshedAt: Long,
    /** IMPORTING, READY or FAILED. */
    val syncState: String,
    val error: String?
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "position"],
    foreignKeys = [ForeignKey(
        entity = ImportedPlaylistEntity::class,
        parentColumns = ["spotifyId"],
        childColumns = ["playlistId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("matchKey")]
)
data class PlaylistTrackEntity(
    val playlistId: String,
    val position: Int,
    val spotifyTrackId: String?,
    val title: String,
    val artists: String,
    val artistIds: String?,
    val album: String?,
    val releaseYear: Int?,
    val durationMs: Long,
    val popularity: Int?,
    val isrc: String?,
    val artworkUrl: String?,
    val genres: String,
    val language: String?,
    val matchKey: String,
    val availability: String = Availability.UNKNOWN.name,
    val availProvider: String? = null,
    val availTrackId: String? = null,
    val availCheckedAt: Long? = null
)

/** Computed weight for a genre, language or decade, plus the user's manual corrections. */
@Entity(tableName = "music_preferences", primaryKeys = ["type", "value"])
data class MusicPreferenceEntity(
    val type: String,
    val value: String,
    val label: String,
    val weight: Double,
    val occurrences: Int,
    /** User correction in -1..1 added on top of [weight]. */
    val adjustment: Double = 0.0,
    val excluded: Boolean = false,
    /** Added by the user rather than discovered from playlists. */
    val manual: Boolean = false,
    val updatedAt: Long
)

@Entity(tableName = "favorite_artists")
data class FavoriteArtistEntity(
    @PrimaryKey val nameKey: String,
    val name: String,
    val spotifyId: String? = null,
    val deezerId: Long? = null,
    val imageUrl: String? = null,
    val genres: String = "",
    val occurrences: Int = 0,
    val weight: Double = 0.0,
    val adjustment: Double = 0.0,
    val pinned: Boolean = false,
    val excluded: Boolean = false,
    val manual: Boolean = false,
    val updatedAt: Long
)

/**
 * A recommendation. The id is "category|provider:trackId" so one song can appear in several shelves.
 * Rows with feedback survive refreshes: likes keep informing the profile, dismissals block re-recommendation.
 */
@Entity(tableName = "discovered_songs", indices = [Index("matchKey"), Index("batchId")])
data class DiscoveredSongEntity(
    @PrimaryKey val id: String,
    val category: String,
    val provider: String,
    val providerTrackId: String,
    val title: String,
    val artist: String,
    val album: String?,
    val artworkUrl: String?,
    val durationMs: Long?,
    val previewUrl: String?,
    val genres: String,
    val language: String?,
    val releaseYear: Int?,
    val popularity: Int?,
    val reason: String,
    val score: Double,
    val seedArtist: String?,
    val matchKey: String,
    val discoveredAt: Long,
    val batchId: Long,
    /** 1 liked, -1 dismissed, 0 none. */
    val feedback: Int = 0,
    val availability: String = Availability.UNKNOWN.name,
    val availProvider: String? = null,
    val availTrackId: String? = null,
    val availCheckedAt: Long? = null
)

@Entity(tableName = "download_tasks", indices = [Index("status"), Index("matchKey")])
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val matchKey: String,
    val title: String,
    val artist: String,
    val album: String?,
    val artworkUrl: String?,
    val durationMs: Long?,
    val provider: String,
    val providerTrackId: String,
    val quality: String,
    val category: String,
    val origin: String = DownloadOrigin.MANUAL.name,
    val relevance: Double = 1.0,
    /** Rank from the configured priority order; lower runs first. */
    val priority: Int = 0,
    val status: String,
    val bytesDownloaded: Long = 0,
    val totalBytes: Long? = null,
    val speedBps: Long = 0,
    val error: String? = null,
    val attempts: Int = 0,
    val licenseUrl: String? = null,
    val sourcePlaylistId: String? = null,
    val discoveredSongId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long? = null
)

/** A file the app downloaded into the user's library. Rows outlive the file (state) so removals can be undone. */
@Entity(tableName = "downloaded_songs", indices = [Index("matchKey"), Index("sha256"), Index("mediaStoreId")])
data class DownloadedSongEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long?,
    val matchKey: String,
    val title: String,
    val artist: String,
    val album: String?,
    val artworkUrl: String?,
    val provider: String,
    val providerTrackId: String,
    val category: String,
    val origin: String,
    val relevance: Double,
    /** Manually downloaded: protected from automatic cleanup. */
    val isManual: Boolean,
    /** User pinned the file ("Keep"): also protected. */
    val keep: Boolean = false,
    val fileUri: String,
    val displayName: String,
    /** MediaStore _ID, which is also the id of the song in the library tables. */
    val mediaStoreId: Long?,
    val sizeBytes: Long,
    val sha256: String,
    val mimeType: String,
    val quality: String,
    val licenseUrl: String?,
    val downloadedAt: Long,
    val state: String = DownloadedState.PRESENT.name,
    val removedAt: Long? = null
)

/** Single-row table holding every storage/download preference. */
@Entity(tableName = "storage_configuration")
data class StorageConfigurationEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val maxStorageBytes: Long,
    val discoveryQuotaBytes: Long,
    val playlistQuotaBytes: Long,
    val newReleaseQuotaBytes: Long,
    val minFreeBytes: Long,
    val maxSongs: Int,
    val destination: String,
    val customTreeUri: String?,
    val quality: String,
    val autoDownloads: Boolean,
    val wifiOnly: Boolean,
    val maxParallel: Int,
    val backgroundDownloads: Boolean,
    val respectBatterySaver: Boolean,
    val cleanupMode: String,
    val allowProtectedCleanup: Boolean,
    val priorityOrder: String,
    val updatedAt: Long
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}

@Entity(tableName = "download_history", indices = [Index("matchKey"), Index("timestamp")])
data class DownloadHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: Long?,
    val downloadedSongId: Long?,
    val matchKey: String,
    val title: String,
    val artist: String,
    val provider: String,
    val providerTrackId: String,
    val event: String,
    val detail: String?,
    val bytes: Long,
    val category: String,
    val timestamp: Long
)
