package com.example.musicplayercompose.feature.smart.playlists

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.musicplayercompose.core.utils.decodeRouteArg
import com.example.musicplayercompose.domain.model.Song
import com.example.musicplayercompose.feature.smart.discover.DiscoverViewModel
import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.data.ImportedPlaylistEntity
import com.example.musicplayercompose.smart.data.PlaylistTrackEntity
import com.example.musicplayercompose.smart.download.DownloadRepository
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.importing.ImportResult
import com.example.musicplayercompose.smart.importing.ParsedLink
import com.example.musicplayercompose.smart.importing.PlaylistImportRepository
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.spotify.SpotifyAuthManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface PlaylistEvent {
    data class Message(val text: String) : PlaylistEvent
    data class SearchSong(val link: String) : PlaylistEvent
    data class OpenSpotify(val url: String) : PlaylistEvent
    data class OpenPlaylist(val id: String) : PlaylistEvent
}

@HiltViewModel
class PlaylistImportViewModel @Inject constructor(
    private val spotify: PlaylistImportRepository,
    playlistDownloads: PlaylistDownloads,
    private val spotifyAuth: SpotifyAuthManager
) : ViewModel() {

    val playlists: StateFlow<List<ImportedPlaylistEntity>?> = spotify.playlists.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val playlistStatuses = playlistDownloads.playlistStatuses
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _url = MutableStateFlow("")
    val url: StateFlow<String> = _url.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    /** "import" while importing a new link, or playlist ids being refreshed. */
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()

    private val _events = Channel<PlaylistEvent>(Channel.BUFFERED)
    val events: Flow<PlaylistEvent> = _events.receiveAsFlow()

    val spotifyConnection = spotifyAuth.state
    val canConnectSpotify = spotifyAuth.isConfigured

    fun connectSpotify() {
        viewModelScope.launch {
            try {
                _events.send(PlaylistEvent.OpenSpotify(spotifyAuth.createAuthorizationUri().toString()))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _events.send(PlaylistEvent.Message("Couldn't start Spotify sign-in"))
            }
        }
    }

    fun onUrlChange(value: String) {
        _url.value = value
        _error.value = null
    }

    fun importUrl() {
        val text = _url.value.trim()
        if (IMPORT in _busy.value) return
        viewModelScope.launch {
            _busy.value += IMPORT
            try {
                when (val link = spotify.resolveLink(text)) {
                    is ParsedLink.SpotifyTrack, is ParsedLink.YouTubeVideo -> {
                        _events.send(PlaylistEvent.SearchSong(text))
                        return@launch
                    }
                    else -> when (val r = spotify.importPlaylist(text, link)) {
                        is ImportResult.Success -> {
                            _url.value = ""
                            _events.send(PlaylistEvent.Message("Imported “${r.name}” · ${r.trackCount} songs"))
                            _events.send(PlaylistEvent.OpenPlaylist(r.playlistId))
                        }
                        is ImportResult.Failure -> _error.value = r.message
                    }
                }
            } finally {
                _busy.value -= IMPORT
            }
        }
    }

    fun refresh(id: String) {
        viewModelScope.launch {
            _busy.value += id
            try {
                when (val r = spotify.refresh(id)) {
                    is ImportResult.Success -> _events.send(PlaylistEvent.Message("“${r.name}” is up to date"))
                    is ImportResult.Failure -> _events.send(PlaylistEvent.Message(r.message))
                }
            } finally {
                _busy.value -= id
            }
        }
    }

    fun remove(playlist: ImportedPlaylistEntity) {
        viewModelScope.launch {
            spotify.remove(playlist.spotifyId)
            _events.send(PlaylistEvent.Message("Removed “${playlist.name}”. Your taste profile will update."))
        }
    }

    companion object {
        const val IMPORT = "import"
    }
}

data class PlaylistDetailState(
    val playlist: ImportedPlaylistEntity? = null,
    val tracks: List<PlaylistTrackEntity> = emptyList(),
    val inLibrary: Set<String> = emptySet(),
    val loaded: Boolean = false
)

@HiltViewModel
class ImportedPlaylistViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val spotify: PlaylistImportRepository,
    private val playlistDownloads: PlaylistDownloads,
    private val downloads: DownloadRepository,
    private val library: LocalLibraryIndex,
    private val providers: ProviderRegistry
) : ViewModel() {

    private val id: String = decodeRouteArg(checkNotNull(savedState.get<String>("id")))

    val canDownloadFromYouTube: Boolean get() = providers.canDownloadFromYouTube
    private val autoDownload = savedState.get<Boolean>("autoDownload") == true
    private var autoStarted = false

    fun startAutomaticDownload() {
        if (!autoDownload || autoStarted || !canDownloadFromYouTube || state.value.tracks.isEmpty()) return
        autoStarted = true
        downloadAllAvailable(fromYouTube = true)
    }

    private val inLibrary = MutableStateFlow<Set<String>>(emptySet())

    val state: StateFlow<PlaylistDetailState> = combine(spotify.playlist(id), spotify.tracks(id), inLibrary) { p, t, lib ->
        PlaylistDetailState(p, t, lib, loaded = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaylistDetailState())

    val downloadedSongs = spotify.downloadedTracks(id).map { tracks ->
        tracks.associate { (download, position, durationMs) ->
            position to Song(
                id = download.mediaStoreId ?: -download.id, title = download.title,
                artist = download.artist, album = download.album, albumId = 0, albumArtist = null,
                genre = null, durationMs = durationMs ?: 0, uri = download.fileUri,
                artworkUri = download.artworkUrl, trackNumber = position + 1, discNumber = null,
                year = null, dateAdded = download.downloadedAt, dateModified = download.downloadedAt,
                size = download.sizeBytes, folder = "Smart Downloads"
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val transferStatuses = playlistDownloads.transferStatuses
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val downloadSummary = playlistDownloads.summary(id)
    val checking = playlistDownloads.checking(id)

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    init {
        viewModelScope.launch {
            spotify.tracks(id).collect { tracks ->
                val snapshot = library.snapshot()
                inLibrary.value = tracks.map { it.matchKey }.filter(snapshot::contains).toSet()
            }
        }
    }

    fun download(track: PlaylistTrackEntity) {
        viewModelScope.launch {
            val result = try {
                playlistDownloads.findDownload(id, track, fromYouTube = canDownloadFromYouTube)
            } catch (_: java.io.IOException) {
                _messages.send("Download lookup failed. Check your connection and try again.")
                return@launch
            } catch (_: retrofit2.HttpException) {
                _messages.send("The download source is temporarily unavailable.")
                return@launch
            }
            if (result == null) {
                _messages.send("No downloadable copy found for “${track.title}”")
                return@launch
            }
            val queued = downloads.enqueue(result, DownloadCategory.MANUAL, DownloadOrigin.MANUAL, 1.0, sourcePlaylistId = id)
            _messages.send(DiscoverViewModel.describe(queued, track.title))
        }
    }

    fun downloadAllAvailable(fromYouTube: Boolean = false) {
        playlistDownloads.start(id, fromYouTube)
    }
}
