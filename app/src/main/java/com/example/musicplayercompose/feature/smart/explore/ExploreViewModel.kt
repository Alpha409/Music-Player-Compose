package com.example.musicplayercompose.feature.smart.explore

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.musicplayercompose.feature.smart.discover.DiscoverViewModel
import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.download.DownloadRepository
import com.example.musicplayercompose.smart.preview.PreviewPlayer
import com.example.musicplayercompose.smart.preview.PreviewState
import com.example.musicplayercompose.smart.providers.MusicProvider
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.search.OnlineResult
import com.example.musicplayercompose.smart.search.OnlineSearchRepository
import com.example.musicplayercompose.smart.search.OnlineSearchResponse
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface ExploreState {
    data object Idle : ExploreState
    data object Loading : ExploreState
    data class Results(val response: OnlineSearchResponse) : ExploreState
    data class Error(val message: String) : ExploreState
}

@HiltViewModel
class ExploreViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    private val search: OnlineSearchRepository,
    private val downloads: DownloadRepository,
    private val preview: PreviewPlayer,
    registry: ProviderRegistry
) : ViewModel() {

    val query: StateFlow<String> = savedState.getStateFlow(KEY_QUERY, "")

    private val _field = MutableStateFlow(SearchField.ANY)
    val field: StateFlow<SearchField> = _field.asStateFlow()

    private val _downloadableOnly = MutableStateFlow(false)
    val downloadableOnly: StateFlow<Boolean> = _downloadableOnly.asStateFlow()

    private val _state = MutableStateFlow<ExploreState>(ExploreState.Idle)
    val state: StateFlow<ExploreState> = _state.asStateFlow()

    val previewState: StateFlow<PreviewState> = preview.state

    val providers: List<MusicProvider> = registry.all

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var searchJob: Job? = null
    private var lastExternalQuery: String? = null

    fun onQueryChange(value: String) {
        savedState[KEY_QUERY] = value
    }

    /** Applies a query handed over from another screen (library search, Discover, a shared Spotify song link). */
    fun applyExternalQuery(value: String?) {
        if (value.isNullOrBlank() || value == lastExternalQuery) return
        lastExternalQuery = value
        onQueryChange(value)
        submit()
    }

    fun setField(field: SearchField) {
        _field.value = field
        if (query.value.isNotBlank() && _state.value !is ExploreState.Idle) submit()
    }

    fun setDownloadableOnly(value: Boolean) {
        _downloadableOnly.value = value
    }

    fun submit() {
        val text = query.value.trim()
        if (text.isEmpty()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.value = ExploreState.Loading
            _state.value = try {
                val response = search.search(text, _field.value)
                if (response.results.isEmpty() && response.failedProviders.size >= providers.count { it.isEnabled }) {
                    ExploreState.Error("Couldn't reach any music service. Check your internet connection.")
                } else ExploreState.Results(response)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ExploreState.Error("Search failed. Check your connection and try again.")
            }
        }
    }

    fun togglePreview(result: OnlineResult) = preview.toggle(result.track.key, result.track.previewUrl ?: result.downloadableMatch?.previewUrl)

    fun stopPreview() = preview.stop()

    fun clearPreviewError() = preview.clearError()

    fun download(result: OnlineResult, quality: AudioQuality? = null) {
        val target: OnlineTrack = result.downloadTarget ?: run {
            _messages.trySend("“${result.track.title}” isn't available from a source that allows downloads")
            return
        }
        viewModelScope.launch {
            val withArt = target.copy(artworkUrl = target.artworkUrl ?: result.track.artworkUrl, album = target.album ?: result.track.album)
            _messages.send(DiscoverViewModel.describe(downloads.enqueueManual(withArt, quality), target.title))
        }
    }

    private companion object {
        const val KEY_QUERY = "explore_query"
    }
}
