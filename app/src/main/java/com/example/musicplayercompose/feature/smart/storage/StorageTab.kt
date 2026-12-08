package com.example.musicplayercompose.feature.smart.storage

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.musicplayercompose.core.navigation.Screen
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.smart.InfoCard
import com.example.musicplayercompose.feature.smart.LegendDot
import com.example.musicplayercompose.feature.smart.SegmentedUsageBar
import com.example.musicplayercompose.feature.smart.SmallLabel
import com.example.musicplayercompose.feature.smart.TrackRow
import com.example.musicplayercompose.feature.smart.categoryColor
import com.example.musicplayercompose.smart.core.CleanupMode
import com.example.musicplayercompose.smart.core.DownloadedState
import com.example.musicplayercompose.smart.storage.DuplicateFinder
import com.example.musicplayercompose.smart.storage.StorageOverview
import com.example.musicplayercompose.smart.storage.formatBytes

@Composable
fun StorageTab(
    mainViewModel: MainViewModel,
    navigate: (String) -> Unit,
    contentPadding: PaddingValues,
    viewModel: StorageViewModel = hiltViewModel()
) {
    val overview by viewModel.overview.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val duplicates by viewModel.duplicates.collectAsStateWithLifecycle()
    val removed by viewModel.removed.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.messages.collect(mainViewModel::showMessage) }

    val o = overview ?: run {
        Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        return
    }

    LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
        item(key = "overview") { OverviewCard(o, onSettings = { navigate(Screen.SmartSettings.route) }, onToggleAuto = viewModel::setAutoDownloads) }

        item(key = "h-clean") { SmallLabel("Cleanup suggestions") }
        if (suggestions.isEmpty()) {
            item(key = "clean-empty") {
                Text(
                    if (o.config.cleanupMode == CleanupMode.AUTOMATIC) "Automatic cleanup is on — nothing needs attention."
                    else "Nothing to clean up. Unplayed or poorly matching smart downloads will show up here.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        } else {
            item(key = "clean-actions") {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    val bytes = suggestions.filter { it.first.song.id in selected }.sumOf { it.first.song.sizeBytes }
                    Text(
                        if (selected.isEmpty()) "${suggestions.size} songs could go" else "${selected.size} selected · ${formatBytes(bytes)}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = viewModel::selectAll) { Text("Select all") }
                    Button(onClick = viewModel::removeSelected, enabled = selected.isNotEmpty()) { Text("Remove") }
                }
            }
            items(suggestions, key = { "s-${it.first.song.id}" }) { (row, suggestion) ->
                val checked = row.song.id in selected
                TrackRow(
                    title = row.song.title,
                    subtitle = "${row.song.artist} · ${formatBytes(row.song.sizeBytes)}",
                    detail = suggestion.reason,
                    artworkUrl = row.song.artworkUrl,
                    modifier = Modifier.clickable(role = Role.Checkbox) { viewModel.toggle(row.song.id) },
                    trailing = { Checkbox(checked = checked, onCheckedChange = { viewModel.toggle(row.song.id) }) }
                )
            }
        }

        if (duplicates.isNotEmpty()) {
            item(key = "h-dup") { SmallLabel("Duplicates") }
            items(duplicates, key = { "dup-${it.first.kind}-${it.first.downloadIds.joinToString()}" }) { (group, rows) ->
                val removable = when (group.kind) {
                    DuplicateFinder.Kind.ALREADY_IN_LIBRARY -> group.downloadIds
                    else -> group.downloadIds.drop(1) // keep the first copy
                }
                TrackRow(
                    title = group.title,
                    subtitle = group.artist ?: "",
                    detail = when (group.kind) {
                        DuplicateFinder.Kind.IDENTICAL_FILES -> "${rows.size} identical files"
                        DuplicateFinder.Kind.SAME_SONG_DOWNLOADED_TWICE -> "Downloaded ${rows.size} times"
                        DuplicateFinder.Kind.ALREADY_IN_LIBRARY -> "You already have your own copy · your file is never touched"
                    },
                    artworkUrl = rows.firstOrNull()?.song?.artworkUrl,
                    leading = {
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.size(56.dp)) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.ContentCopy, null) }
                        }
                    },
                    trailing = {
                        TextButton(onClick = { viewModel.remove(removable) }) {
                            Text(if (group.kind == DuplicateFinder.Kind.ALREADY_IN_LIBRARY) "Remove download" else "Remove extra")
                        }
                    }
                )
            }
        }

        if (removed.isNotEmpty()) {
            item(key = "h-removed") { SmallLabel("Recently removed") }
            items(removed.take(30), key = { "r-${it.song.id}" }) { row ->
                TrackRow(
                    title = row.song.title,
                    subtitle = row.song.artist,
                    detail = buildString {
                        append(if (row.song.state == DownloadedState.TRASHED.name) "In trash" else "Deleted")
                        row.song.removedAt?.let { append(" · ").append(DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)) }
                    },
                    artworkUrl = row.song.artworkUrl,
                    trailing = {
                        TextButton(onClick = { viewModel.restore(row) }) {
                            Icon(Icons.Rounded.Restore, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (row.song.state == DownloadedState.TRASHED.name) "Restore" else "Re-download")
                        }
                    }
                )
            }
        }

        item(key = "note") {
            InfoCard(
                title = "Your own music is safe",
                message = "Smart Storage only manages songs this app downloaded. Manually downloaded, kept and favourite songs are " +
                    "never removed automatically unless you allow it in settings.",
                icon = Icons.Rounded.CleaningServices
            )
        }
    }
}

@Composable
private fun OverviewCard(o: StorageOverview, onSettings: () -> Unit, onToggleAuto: (Boolean) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Smart download storage", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(formatBytes(o.smartBytes), style = MaterialTheme.typography.headlineMedium)
                Text(" of ${formatBytes(o.config.maxStorageBytes)}", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
            }
            SegmentedUsageBar(
                segments = o.categories.filter { it.category.isSmart }.map { categoryColor(it.category) to it.bytes },
                capacity = o.config.maxStorageBytes
            )
            o.categories.filter { it.category.isSmart }.forEach { c ->
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LegendDot(categoryColor(c.category))
                        Text(c.category.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(start = 8.dp))
                        Text(
                            "${formatBytes(c.bytes)} of ${formatBytes(c.quotaBytes ?: 0)} · ${c.count}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val quota = c.quotaBytes ?: 0
                    LinearProgressIndicator(
                        progress = { if (quota > 0) (c.bytes.toFloat() / quota).coerceIn(0f, 1f) else 0f },
                        color = categoryColor(c.category),
                        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, top = 4.dp)
                    )
                }
            }
            Text(
                "Manual downloads: ${formatBytes(o.manualBytes)} (not counted against the limit)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Device: ${formatBytes(o.deviceFreeBytes)} free of ${formatBytes(o.deviceTotalBytes)} · keeps ${formatBytes(o.config.minFreeBytes)} free",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Switch) { onToggleAuto(!o.config.autoDownloads) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Smart downloads", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (o.config.autoDownloads) "Downloading free matches for your taste" + if (o.config.wifiOnly) " on Wi-Fi" else ""
                        else "Off — turn on to keep fresh music offline automatically",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = o.config.autoDownloads, onCheckedChange = null)
            }
            OutlinedButton(onClick = onSettings) {
                Icon(Icons.Rounded.Tune, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Storage & download settings")
            }
        }
    }
}
