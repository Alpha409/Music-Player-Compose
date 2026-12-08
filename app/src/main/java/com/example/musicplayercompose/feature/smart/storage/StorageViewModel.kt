package com.example.musicplayercompose.feature.smart.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.musicplayercompose.smart.data.DownloadedSongRow
import com.example.musicplayercompose.smart.storage.CleanupSuggestion
import com.example.musicplayercompose.smart.storage.DuplicateFinder
import com.example.musicplayercompose.smart.storage.StorageConfigRepository
import com.example.musicplayercompose.smart.storage.StorageManager
import com.example.musicplayercompose.smart.storage.StorageOverview
import com.example.musicplayercompose.smart.storage.formatBytes
import com.example.musicplayercompose.smart.work.SmartWorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class StorageViewModel @Inject constructor(
    private val storage: StorageManager,
    private val configs: StorageConfigRepository,
    private val scheduler: SmartWorkScheduler
) : ViewModel() {

    val overview: StateFlow<StorageOverview?> = storage.overview.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val removed: StateFlow<List<DownloadedSongRow>> = storage.removed.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _suggestions = MutableStateFlow<List<Pair<DownloadedSongRow, CleanupSuggestion>>>(emptyList())
    val suggestions: StateFlow<List<Pair<DownloadedSongRow, CleanupSuggestion>>> = _suggestions.asStateFlow()

    private val _duplicates = MutableStateFlow<List<Pair<DuplicateFinder.Group, List<DownloadedSongRow>>>>(emptyList())
    val duplicates: StateFlow<List<Pair<DuplicateFinder.Group, List<DownloadedSongRow>>>> = _duplicates.asStateFlow()

    private val _selected = MutableStateFlow<Set<Long>>(emptySet())
    val selected: StateFlow<Set<Long>> = _selected.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    init {
        // Usage changes whenever a download lands or is removed; recompute suggestions and duplicates then.
        viewModelScope.launch { storage.overview.collect { reload() } }
    }

    fun reload() {
        viewModelScope.launch {
            _suggestions.value = storage.suggestions()
            _duplicates.value = storage.duplicates()
            _selected.value = _selected.value.filter { id -> _suggestions.value.any { it.first.song.id == id } }.toSet()
        }
    }

    fun toggle(id: Long) {
        _selected.value = if (id in _selected.value) _selected.value - id else _selected.value + id
    }

    fun selectAll() {
        _selected.value = _suggestions.value.map { it.first.song.id }.toSet()
    }

    fun removeSelected() = remove(_selected.value.toList())

    fun remove(ids: List<Long>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val report = storage.remove(ids, automatic = false)
            _selected.value = emptySet()
            val count = report.removed + report.trashed
            _messages.send(
                buildString {
                    append(if (count == 1) "Removed 1 song" else "Removed $count songs")
                    append(" · freed ${formatBytes(report.freedBytes)}")
                    if (report.failed > 0) append(" · ${report.failed} couldn't be removed")
                }
            )
            // Space freed: let waiting automatic downloads continue.
            scheduler.refreshSoon("storage freed", 5)
            reload()
        }
    }

    fun restore(row: DownloadedSongRow) {
        viewModelScope.launch {
            _messages.send(
                when (val r = storage.restore(row.song.id)) {
                    StorageManager.RestoreResult.Restored -> "Restored “${row.song.title}”"
                    StorageManager.RestoreResult.Redownloading -> "Downloading “${row.song.title}” again"
                    is StorageManager.RestoreResult.Failed -> r.reason
                }
            )
        }
    }

    fun setAutoDownloads(enabled: Boolean) {
        viewModelScope.launch { configs.update { it.copy(autoDownloads = enabled) } }
    }
}
