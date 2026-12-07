package com.example.musicplayercompose.feature.smart.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.data.DownloadTaskEntity
import com.example.musicplayercompose.smart.data.DownloadedSongRow
import com.example.musicplayercompose.smart.download.DownloadRepository
import com.example.musicplayercompose.smart.storage.StorageManager
import com.example.musicplayercompose.smart.storage.formatBytes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DownloadsUiState(
    val loaded: Boolean = false,
    val active: List<DownloadTaskEntity> = emptyList(),
    val failed: List<DownloadTaskEntity> = emptyList(),
    val finishedTasks: Int = 0,
    val downloaded: List<DownloadedSongRow> = emptyList()
) {
    val isEmpty: Boolean get() = active.isEmpty() && failed.isEmpty() && downloaded.isEmpty()
    val hasPaused: Boolean get() = active.any { it.status == DownloadStatus.PAUSED.name }
    val hasRunning: Boolean get() = active.any { it.status != DownloadStatus.PAUSED.name }
}

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloads: DownloadRepository,
    private val storage: StorageManager
) : ViewModel() {

    val state: StateFlow<DownloadsUiState> = combine(downloads.tasks, downloads.downloaded) { tasks, done ->
        DownloadsUiState(
            loaded = true,
            active = tasks.filter { DownloadStatus.valueOf(it.status).isActive },
            failed = tasks.filter { it.status == DownloadStatus.FAILED.name },
            finishedTasks = tasks.count { it.status == DownloadStatus.COMPLETED.name || it.status == DownloadStatus.CANCELLED.name },
            downloaded = done
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsUiState())

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    fun pause(id: Long) = launch { downloads.pause(id) }
    fun resume(id: Long) = launch { downloads.resume(id) }
    fun cancel(id: Long) = launch { downloads.cancel(id) }
    fun retry(id: Long) = launch { downloads.retry(id) }
    fun remove(id: Long) = launch { downloads.remove(id) }
    fun pauseAll() = launch { downloads.pauseAll() }
    fun resumeAll() = launch { downloads.resumeAll() }
    fun retryAll() = launch { downloads.retryAllFailed() }
    fun clearFinished() = launch { downloads.clearFinished() }

    fun setKeep(row: DownloadedSongRow, keep: Boolean) = launch {
        downloads.setKeep(row.song.id, keep)
        _messages.send(if (keep) "“${row.song.title}” is protected from automatic cleanup" else "“${row.song.title}” can be cleaned up automatically")
    }

    fun delete(row: DownloadedSongRow) = launch {
        val report = storage.remove(listOf(row.song.id), automatic = false)
        _messages.send(
            when {
                report.failed > 0 -> "Couldn't remove “${row.song.title}”"
                report.trashed > 0 -> "Moved “${row.song.title}” to the trash · freed ${formatBytes(report.freedBytes)}. Restore it from Storage."
                else -> "Removed “${row.song.title}” · freed ${formatBytes(report.freedBytes)}"
            }
        )
    }
}
