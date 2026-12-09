package com.example.musicplayercompose.feature.smart.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.DiscoveryCategory
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.data.DiscoveredSongEntity
import com.example.musicplayercompose.smart.discovery.AvailabilityChecker
import com.example.musicplayercompose.smart.discovery.DiscoveryRepository
import com.example.musicplayercompose.smart.download.DownloadRepository
import com.example.musicplayercompose.smart.download.EnqueueResult
import com.example.musicplayercompose.smart.preview.PreviewPlayer
import com.example.musicplayercompose.smart.preview.PreviewState
import com.example.musicplayercompose.smart.importing.PlaylistImportRepository
import com.example.musicplayercompose.smart.taste.TasteProfile
import com.example.musicplayercompose.smart.taste.TasteRepository
import com.example.musicplayercompose.smart.work.DiscoveryFreshness
import com.example.musicplayercompose.smart.work.SmartWorkScheduler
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

data class DiscoverUiState(
    val loaded: Boolean = false,
    val shelves: List<Pair<DiscoveryCategory, List<DiscoveredSongEntity>>> = emptyList(),
    val profile: TasteProfile = TasteProfile(),
    val playlistCount: Int = 0,
    val refreshing: Boolean = false,
    val lastRefreshed: Long = 0
) {
    val isEmpty: Boolean get() = shelves.isEmpty()
}

@HiltViewModel
class DiscoverViewModel @Inject constructor(
    private val discovery: DiscoveryRepository,
    private val availability: AvailabilityChecker,
    private val downloads: DownloadRepository,
    private val taste: TasteRepository,
    private val scheduler: SmartWorkScheduler,
    private val freshness: DiscoveryFreshness,
    private val preview: PreviewPlayer,
    spotify: PlaylistImportRepository
) : ViewModel() {

    val state: StateFlow<DiscoverUiState> = combine(
        discovery.songs, taste.profile, spotify.playlists, scheduler.isRefreshing
    ) { songs, profile, playlists, refreshing ->
        DiscoverUiState(
            loaded = true,
            shelves = DiscoveryCategory.entries.mapNotNull { c ->
                songs.filter { it.category == c.name }.takeIf { it.isNotEmpty() }?.let { c to it }
            },
            profile = profile,
            playlistCount = playlists.size,
            refreshing = refreshing,
            lastRefreshed = freshness.lastRefreshed()
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiscoverUiState())

    val previewState: StateFlow<PreviewState> = preview.state

    private val _checking = MutableStateFlow<Set<String>>(emptySet())
    val checking: StateFlow<Set<String>> = _checking.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    fun refresh() = scheduler.refreshNow()

    fun togglePreview(song: DiscoveredSongEntity) = preview.toggle(song.id, song.previewUrl)

    fun clearPreviewError() = preview.clearError()

    fun stopPreview() = preview.stop()

    /** Finds an authorised download (if not known yet) and queues it as a manual download. */
    fun download(song: DiscoveredSongEntity) {
        if (song.matchKey in _checking.value) return
        viewModelScope.launch {
            _checking.value += song.matchKey
            try {
                val track = availability.cached(song.availProvider, song.availTrackId, song.title, song.artist, song.album, song.artworkUrl, song.durationMs)
                    ?.takeIf { song.availability == Availability.DOWNLOADABLE.name }
                    ?: availability.check(song.title, song.artist, song.durationMs)
                if (track == null) {
                    _messages.send("No free, licensed download found for “${song.title}”. You can still preview it.")
                    return@launch
                }
                _messages.send(describe(downloads.enqueueManual(track.copy(artworkUrl = track.artworkUrl ?: song.artworkUrl)), song.title))
            } catch (e: Exception) {
                _messages.send("Couldn't check downloads right now. Check your connection.")
            } finally {
                _checking.value -= song.matchKey
            }
        }
    }

    fun like(song: DiscoveredSongEntity) = viewModelScope.launch {
        discovery.like(song)
        _messages.send("Got it — more like “${song.title}”")
    }

    fun dismiss(song: DiscoveredSongEntity) = viewModelScope.launch {
        discovery.dismiss(song)
        _messages.send("We won't recommend “${song.title}” again")
    }

    fun excludeArtist(song: DiscoveredSongEntity) = viewModelScope.launch {
        val artist = TextNormalizer.splitArtists(song.artist).firstOrNull() ?: song.artist
        taste.excludeArtistByName(artist)
        discovery.dismiss(song)
        _messages.send("You won't see $artist in recommendations")
    }

    companion object {
        fun describe(result: EnqueueResult, title: String): String = when (result) {
            is EnqueueResult.Queued -> if (result.waitingForSpace) "“$title” is waiting for storage space" else "Downloading “$title”"
            EnqueueResult.AlreadyInLibrary -> "“$title” is already in your library"
            EnqueueResult.AlreadyQueued -> "“$title” is already in your downloads"
            is EnqueueResult.NoSpace -> result.reason
            is EnqueueResult.NotAllowed -> result.reason
        }
    }
}
