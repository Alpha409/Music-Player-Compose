package com.example.musicplayercompose.data.local.database

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import com.example.musicplayercompose.data.local.dao.PlaylistDao
import com.example.musicplayercompose.data.local.dao.SongDao
import com.example.musicplayercompose.data.local.dao.StatsDao
import com.example.musicplayercompose.data.local.entity.PlaylistEntity
import com.example.musicplayercompose.data.local.entity.PlaylistSongEntity
import com.example.musicplayercompose.data.local.entity.SongEntity
import com.example.musicplayercompose.data.local.entity.SongStatsEntity
import com.example.musicplayercompose.smart.data.DiscoveredSongEntity
import com.example.musicplayercompose.smart.data.DiscoveryDao
import com.example.musicplayercompose.smart.data.DownloadDao
import com.example.musicplayercompose.smart.data.DownloadHistoryEntity
import com.example.musicplayercompose.smart.data.DownloadTaskEntity
import com.example.musicplayercompose.smart.data.DownloadedSongEntity
import com.example.musicplayercompose.smart.data.FavoriteArtistEntity
import com.example.musicplayercompose.smart.data.ImportedPlaylistEntity
import com.example.musicplayercompose.smart.data.LibraryLinkDao
import com.example.musicplayercompose.smart.data.MusicPreferenceEntity
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.data.PlaylistTrackEntity
import com.example.musicplayercompose.smart.data.StorageConfigDao
import com.example.musicplayercompose.smart.data.StorageConfigurationEntity
import com.example.musicplayercompose.smart.data.TasteDao

@Database(
    entities = [
        SongEntity::class, SongStatsEntity::class, PlaylistEntity::class, PlaylistSongEntity::class,
        // v2: Smart Music
        ImportedPlaylistEntity::class, PlaylistTrackEntity::class, MusicPreferenceEntity::class,
        FavoriteArtistEntity::class, DiscoveredSongEntity::class, DownloadTaskEntity::class,
        DownloadedSongEntity::class, StorageConfigurationEntity::class, DownloadHistoryEntity::class
    ],
    version = 2,
    exportSchema = true,
    // v2 only adds tables, so Room can generate the migration from the exported schemas.
    autoMigrations = [AutoMigration(from = 1, to = 2)]
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun songDao(): SongDao
    abstract fun statsDao(): StatsDao
    abstract fun playlistDao(): PlaylistDao

    abstract fun playlistImportDao(): PlaylistImportDao
    abstract fun tasteDao(): TasteDao
    abstract fun discoveryDao(): DiscoveryDao
    abstract fun downloadDao(): DownloadDao
    abstract fun storageConfigDao(): StorageConfigDao
    abstract fun libraryLinkDao(): LibraryLinkDao

    companion object {
        const val NAME = "music_player.db"
    }
}
