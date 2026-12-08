package com.example.musicplayercompose.feature.smart.downloads

import android.text.format.DateUtils
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.musicplayercompose.core.designsystem.EmptyState
import com.example.musicplayercompose.core.navigation.Screen
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.smart.MenuAction
import com.example.musicplayercompose.feature.smart.OverflowMenu
import com.example.musicplayercompose.feature.smart.SmallLabel
import com.example.musicplayercompose.feature.smart.TrackRow
import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.data.DownloadTaskEntity
import com.example.musicplayercompose.smart.data.DownloadedSongRow
import com.example.musicplayercompose.smart.storage.formatBytes

@Composable
fun DownloadsTab(
    mainViewModel: MainViewModel,
    navigate: (String) -> Unit,
    contentPadding: PaddingValues,
    viewModel: DownloadsViewModel = hiltViewModel()
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.messages.collect(mainViewModel::showMessage) }

    when {
        !ui.loaded -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        ui.isEmpty -> EmptyState(
            Icons.Rounded.Downloading, "No downloads yet",
            "Songs you download from Explore or Discover appear here, then in your library.",
            actionLabel = "Explore music",
            onAction = { navigate(Screen.Smart.create(Screen.Smart.TAB_EXPLORE)) }
        )
        else -> LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 16.dp)) {
            item(key = "actions") {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (ui.hasRunning) AssistChip(onClick = viewModel::pauseAll, label = { Text("Pause all") }, leadingIcon = { Icon(Icons.Rounded.Pause, null, Modifier.size(18.dp)) })
                    if (ui.hasPaused) AssistChip(onClick = viewModel::resumeAll, label = { Text("Resume all") }, leadingIcon = { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp)) })
                    if (ui.failed.isNotEmpty()) AssistChip(onClick = viewModel::retryAll, label = { Text("Retry failed") }, leadingIcon = { Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)) })
                    if (ui.finishedTasks > 0) AssistChip(onClick = viewModel::clearFinished, label = { Text("Clear finished") }, leadingIcon = { Icon(Icons.Rounded.Close, null, Modifier.size(18.dp)) })
                }
            }
            if (ui.active.isNotEmpty()) {
                item(key = "h-active") { SmallLabel("In progress · ${ui.active.size}") }
                items(ui.active, key = { "t-${it.id}" }) { task -> ActiveRow(task, viewModel) }
            }
            if (ui.failed.isNotEmpty()) {
                item(key = "h-failed") { SmallLabel("Failed · ${ui.failed.size}") }
                items(ui.failed, key = { "f-${it.id}" }) { task ->
                    TrackRow(
                        title = task.title,
                        subtitle = task.artist,
                        detail = task.error ?: "Download failed",
                        artworkUrl = task.artworkUrl,
                        trailing = {
                            Row {
                                IconButton(onClick = { viewModel.retry(task.id) }) { Icon(Icons.Rounded.Refresh, "Retry ${task.title}") }
                                IconButton(onClick = { viewModel.remove(task.id) }) { Icon(Icons.Rounded.Delete, "Remove ${task.title}") }
                            }
                        }
                    )
                }
            }
            if (ui.downloaded.isNotEmpty()) {
                item(key = "h-done") { SmallLabel("Downloaded · ${ui.downloaded.size} · ${formatBytes(ui.downloaded.sumOf { it.song.sizeBytes })}") }
                items(ui.downloaded, key = { "d-${it.song.id}" }) { row -> DownloadedRow(row, mainViewModel, viewModel) }
            }
        }
    }
}

@Composable
private fun ActiveRow(task: DownloadTaskEntity, viewModel: DownloadsViewModel) {
    val status = runCatching { DownloadStatus.valueOf(task.status) }.getOrDefault(DownloadStatus.QUEUED)
    val total = task.totalBytes
    val progress = if (total != null && total > 0) (task.bytesDownloaded.toFloat() / total).coerceIn(0f, 1f) else null
    val detail = when (status) {
        DownloadStatus.DOWNLOADING -> buildString {
            append(formatBytes(task.bytesDownloaded))
            total?.let { append(" of ").append(formatBytes(it)) }
            if (task.speedBps > 0) append(" · ").append(formatBytes(task.speedBps)).append("/s")
        }
        DownloadStatus.PAUSED -> "Paused" + (total?.let { " · ${formatBytes(task.bytesDownloaded)} of ${formatBytes(it)}" } ?: "")
        else -> task.error ?: status.label
    }
    Column {
        TrackRow(
            title = task.title,
            subtitle = "${task.artist} · ${categoryLabel(task.category)}",
            detail = detail,
            artworkUrl = task.artworkUrl,
            trailing = {
                Row {
                    if (status == DownloadStatus.PAUSED) {
                        IconButton(onClick = { viewModel.resume(task.id) }) { Icon(Icons.Rounded.PlayArrow, "Resume ${task.title}") }
                    } else {
                        IconButton(onClick = { viewModel.pause(task.id) }) { Icon(Icons.Rounded.Pause, "Pause ${task.title}") }
                    }
                    IconButton(onClick = { viewModel.cancel(task.id) }) { Icon(Icons.Rounded.Cancel, "Cancel ${task.title}") }
                }
            }
        )
        if (status == DownloadStatus.DOWNLOADING) {
            val mod = Modifier.fillMaxWidth().padding(start = 86.dp, end = 16.dp, bottom = 8.dp)
            if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = mod) else LinearProgressIndicator(mod)
        }
    }
}

@Composable
private fun DownloadedRow(row: DownloadedSongRow, mainViewModel: MainViewModel, viewModel: DownloadsViewModel) {
    val song = row.song
    val protected = song.isManual || song.keep || row.isFavorite == true
    TrackRow(
        title = song.title,
        subtitle = "${song.artist} · ${formatBytes(song.sizeBytes)}",
        detail = listOfNotNull(
            categoryLabel(song.category),
            DateUtils.getRelativeTimeSpanString(song.downloadedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
            if (protected) "Protected" else null
        ).joinToString(" · "),
        artworkUrl = song.artworkUrl,
        onClick = { mainViewModel.playSongById(song.mediaStoreId) },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (protected) Icon(Icons.Rounded.Shield, contentDescription = "Protected from cleanup", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                else Icon(Icons.Rounded.DownloadDone, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                OverflowMenu(
                    listOfNotNull(
                        MenuAction("Play", Icons.Rounded.PlayArrow) { mainViewModel.playSongById(song.mediaStoreId) },
                        if (!song.isManual) {
                            if (song.keep) MenuAction("Allow automatic cleanup", Icons.Rounded.LockOpen) { viewModel.setKeep(row, false) }
                            else MenuAction("Keep (protect from cleanup)", Icons.Rounded.Lock) { viewModel.setKeep(row, true) }
                        } else null,
                        MenuAction("Remove from device", Icons.Rounded.Delete) { viewModel.delete(row) }
                    ),
                    "More options for ${song.title}"
                )
            }
        }
    )
}

private fun categoryLabel(name: String) = runCatching { DownloadCategory.valueOf(name).label }.getOrDefault(name)
