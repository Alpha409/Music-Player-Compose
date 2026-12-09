package com.example.musicplayercompose.smart.download

import com.example.musicplayercompose.domain.model.Song
import com.example.musicplayercompose.smart.data.DownloadedSongEntity

/** Negative IDs keep download-only playback entries distinct from MediaStore songs. */
fun DownloadedSongEntity.toPlaybackSong() = Song(
    id = -id,
    title = title,
    artist = artist,
    album = album,
    albumId = 0L,
    albumArtist = null,
    genre = null,
    durationMs = 0L,
    uri = fileUri,
    artworkUri = artworkUrl,
    trackNumber = null,
    discNumber = null,
    year = null,
    dateAdded = downloadedAt / 1000,
    dateModified = downloadedAt / 1000,
    size = sizeBytes,
    folder = ""
)
