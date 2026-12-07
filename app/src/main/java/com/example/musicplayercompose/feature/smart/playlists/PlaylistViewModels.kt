package com.example.musicplayercompose.feature.smart.playlists

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.musicplayercompose.core.utils.decodeRouteArg
import com.example.musicplayercompose.feature.smart.discover.DiscoverViewModel
import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.data.ImportedPlaylistEntity
import com.example.musicplayercompose.smart.data.PlaylistTrackEntity
import com.example.musicplayercompose.smart.data.splitList
import com.example.musicplayercompose.smart.discovery.AvailabilityChecker
import com.example.musicplayercompose.smart.download.DownloadRepository
import com.example.musicplayercompose.smart.download.EnqueueResult
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.spotify.ImportResult
import com.example.musicplayercompose.smart.spotify.SpotifyAuthManager
import com.example.musicplayercompose.smart.spotify.SpotifyAuthState
import com.example.musicplayercompose.smart.spotify.SpotifyLinkParser
import com.example.musicplayercompose.smart.spotify.SpotifyRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface PlaylistEvent {
    data class Message(val text: String) : PlaylistEvent
    data class OpenBrowser(val uri: Uri) : PlaylistEvent
    data class OpenPlaylist(val id: String) : PlaylistEvent
}

@HiltViewModel
class PlaylistImportViewModel @Inject constructor(
    private val spotify: SpotifyRepository,
    private val auth: SpotifyAuthManager
) : ViewModel() {

    val playlists: StateFlow<List<ImportedPlaylistEntity>?> = spotify.playlists.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val authState: StateFlow<SpotifyAuthState> = auth.state

    private val _url = MutableStateFlow("")
    val url: StateFlow<String> = _url.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    /** "import" while importing a new link, or playlist ids being refreshed. */
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()

    private val _events = Channel<PlaylistEvent>(Channel.BUFFERED)
    val events: Flow<PlaylistEvent> = _events.receiveAsFlow()

    fun onUrlChange(value: String) {
        _url.value = value
        _error.value = null
    }

    fun importUrl() {
        val text = _url.value.trim()
        SpotifyLinkParser.validationError(text)?.let { _error.value = it; return }
        viewModelScope.launch {
            _busy.value += IMPORT
            try {
                when (val r = spotify.importPlaylist(text)) {
                    is ImportResult.Success -> {
                        _url.value = ""
                        _events.send(PlaylistEvent.Message("Imported “${r.name}” · ${r.trackCount} songs"))
                        _events.send(PlaylistEvent.OpenPlaylist(r.playlistId))
                    }
                    is ImportResult.NeedsSignIn -> {
                        _url.value = ""
                        if (auth.isConfigured) connect() else _events.send(PlaylistEvent.Message("Saved. Spotify sign-in isn't available in this build."))
                    }
                    is ImportResult.Failure -> _error.value = r.message
                }
            } finally {
                _busy.value -= IMPORT
            }
        }
    }

    fun connect() {
        if (!auth.isConfigured) return
        viewModelScope.launch { _events.send(PlaylistEvent.OpenBrowser(auth.createAuthorizationUri())) }
    }

    fun disconnect() {
        viewModelScope.launch {
            auth.signOut()
            _events.send(PlaylistEvent.Message("Disconnected from Spotify. Imported playlists stay until you remove them."))
        }
    }

    fun refresh(id: String) {
        viewModelScope.launch {
            _busy.value += id
            try {
                when (val r = spotify.refresh(id)) {
                    is ImportResult.Success -> _events.send(PlaylistEvent.Message("“${r.name}” is up to date"))
                    is ImportResult.NeedsSignIn -> connect()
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
) {
    val downloadable: List<PlaylistTrackEntity> get() = tracks.filter { it.availability == Availability.DOWNLOADABLE.name && it.matchKey !in inLibrary }
    val unchecked: Int get() = tracks.count { it.availability == Availability.UNKNOWN.name && it.matchKey !in inLibrary }
}

@HiltViewModel
class ImportedPlaylistViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val spotify: SpotifyRepository,
    private val availability: AvailabilityChecker,
    private val downloads: DownloadRepository,
    private val library: LocalLibraryIndex
) : ViewModel() {

    private val id: String = decodeRouteArg(checkNotNull(savedState.get<String>("id")))

    private val inLibrary = MutableStateFlow<Set<String>>(emptySet())

    val state: StateFlow<PlaylistDetailState> = combine(spotify.playlist(id), spotify.tracks(id), inLibrary) { p, t, lib ->
        PlaylistDetailState(p, t, lib, loaded = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaylistDetailState())

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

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

    /** Looks up authorised downloads for songs not checked yet (in batches, to stay gentle on providers). */
    fun checkAvailability() {
        if (_checking.value) return
        viewModelScope.launch {
            _checking.value = true
            try {
                val targets = state.value.tracks.filter { it.availability == Availability.UNKNOWN.name && it.matchKey !in inLibrary.value }
                    .distinctBy { it.matchKey }.take(CHECK_BATCH)
                var found = 0
                for (t in targets) {
                    if (availability.check(t.title, splitList(t.artists).firstOrNull(), t.durationMs) != null) found++
                }
                _messages.send(
                    if (targets.isEmpty()) "Every song has been checked"
                    else "Checked ${targets.size} songs · $found available as free, licensed downloads"
                )
            } catch (e: Exception) {
                _messages.send("Couldn't check downloads. Check your connection.")
            } finally {
                _checking.value = false
            }
        }
    }

    fun download(track: PlaylistTrackEntity) {
        viewModelScope.launch {
            val artist = splitList(track.artists).firstOrNull() ?: track.artists
            val result = availability.cached(track.availProvider, track.availTrackId, track.title, artist, track.album, track.artworkUrl, track.durationMs)
                ?: availability.check(track.title, artist, track.durationMs)
            if (result == null) {
                _messages.send("No free, licensed download found for “${track.title}”")
                return@launch
            }
            val r = downloads.enqueue(result.copy(artworkUrl = result.artworkUrl ?: track.artworkUrl), DownloadCategory.MANUAL, DownloadOrigin.MANUAL, 1.0, sourcePlaylistId = id)
            _messages.send(DiscoverViewModel.describe(r, track.title))
        }
    }

    /** User-initiated, so these count as manual (protected) downloads. */
    fun downloadAllAvailable() {
        viewModelScope.launch {
            var queued = 0
            for (t in state.value.downloadable) {
                val artist = splitList(t.artists).firstOrNull() ?: t.artists
                val track = availability.cached(t.availProvider, t.availTrackId, t.title, artist, t.album, t.artworkUrl, t.durationMs) ?: continue
                val r = downloads.enqueue(track.copy(artworkUrl = track.artworkUrl ?: t.artworkUrl), DownloadCategory.MANUAL, DownloadOrigin.MANUAL, 1.0, sourcePlaylistId = id)
                if (r is EnqueueResult.Queued) queued++
                if (r is EnqueueResult.NoSpace) { _messages.send(r.reason); break }
            }
            _messages.send(if (queued == 0) "Nothing new to download" else "Downloading $queued songs")
        }
    }

    private companion object {
        const val CHECK_BATCH = 40
    }
}
