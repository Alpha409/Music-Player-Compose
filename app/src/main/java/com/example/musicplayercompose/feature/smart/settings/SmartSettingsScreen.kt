package com.example.musicplayercompose.feature.smart.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.smart.SmallLabel
import com.example.musicplayercompose.feature.smart.SmartTopBar
import com.example.musicplayercompose.smart.core.AudioQuality
import com.example.musicplayercompose.smart.core.CleanupMode
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.core.StorageDestination
import com.example.musicplayercompose.smart.providers.MusicProvider
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.storage.StorageConfigRepository
import com.example.musicplayercompose.smart.storage.formatBytes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

@HiltViewModel
class SmartSettingsViewModel @Inject constructor(
    private val configs: StorageConfigRepository,
    registry: ProviderRegistry
) : ViewModel() {
    val config: StateFlow<StorageConfig?> = configs.config.map<StorageConfig, StorageConfig?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val providers: List<MusicProvider> = registry.all

    fun update(transform: (StorageConfig) -> StorageConfig) {
        viewModelScope.launch { configs.update(transform) }
    }

    fun movePriority(origin: DownloadOrigin, up: Boolean) = update { c ->
        val list = c.priorityOrder.toMutableList()
        val i = list.indexOf(origin)
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j !in list.indices) c else c.copy(priorityOrder = list.apply { add(j, removeAt(i)) })
    }
}

private val totalSteps = listOf(0.5, 1.0, 2.0, 3.0, 4.0, 5.0, 8.0, 10.0, 16.0, 20.0, 32.0, 50.0, 64.0, 100.0)

/** Smart storage and download preferences (SRS 3.6 and 3.9). */
@Composable
fun SmartSettingsScreen(
    mainViewModel: MainViewModel,
    onBack: () -> Unit,
    contentPadding: PaddingValues,
    viewModel: SmartSettingsViewModel = hiltViewModel()
) {
    val config by viewModel.config.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<String?>(null) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }.onSuccess {
                viewModel.update { it.copy(destination = StorageDestination.CUSTOM_FOLDER, customTreeUri = uri.toString()) }
            }.onFailure { mainViewModel.showMessage("Couldn't get access to that folder") }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SmartTopBar("Downloads & storage", onBack)
        val c = config ?: return@Column
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = contentPadding.calculateBottomPadding() + 24.dp)
        ) {
            SmallLabel("Smart downloads")
            SwitchRow("Automatic downloads", "Keep free, licensed songs matching your taste offline", c.autoDownloads) { v -> viewModel.update { it.copy(autoDownloads = v) } }

            StepSlider(
                title = "Maximum storage",
                valueLabel = { formatBytes((totalSteps[it] * StorageConfig.GB).toLong()) },
                steps = totalSteps.size,
                initial = totalSteps.indexOfFirst { it * StorageConfig.GB >= c.maxStorageBytes }.coerceAtLeast(0)
            ) { index ->
                val newMax = (totalSteps[index] * StorageConfig.GB).toLong()
                viewModel.update { scaleQuotas(it, newMax) }
            }

            Text(
                "Split between categories (each can use up to the amounts below):",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            QuotaSlider("Discovered music", c.discoveryQuotaBytes, c.maxStorageBytes) { v -> viewModel.update { it.copy(discoveryQuotaBytes = v) } }
            QuotaSlider("Playlist downloads", c.playlistQuotaBytes, c.maxStorageBytes) { v -> viewModel.update { it.copy(playlistQuotaBytes = v) } }
            QuotaSlider("New discoveries", c.newReleaseQuotaBytes, c.maxStorageBytes) { v -> viewModel.update { it.copy(newReleaseQuotaBytes = v) } }
            if (c.discoveryQuotaBytes + c.playlistQuotaBytes + c.newReleaseQuotaBytes > c.maxStorageBytes) {
                Text(
                    "Categories add up to more than ${formatBytes(c.maxStorageBytes)}; the maximum still applies overall.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }

            IntSlider("Maximum downloaded songs", c.maxSongs, 50, 5000, 50) { v -> viewModel.update { it.copy(maxSongs = v) } }
            IntSlider("Keep free on device", (c.minFreeBytes / 100_000_000).toInt(), 1, 100, 1, label = { formatBytes(it * 100_000_000L) }) { v ->
                viewModel.update { it.copy(minFreeBytes = v * 100_000_000L) }
            }

            SmallLabel("Download preferences")
            ValueRow("Download network", if (c.wifiOnly) "Wi-Fi only" else "Wi-Fi and mobile data") { dialog = "network" }
            ValueRow("Audio quality", "${c.quality.label} (≈${c.quality.approxKbps} kbps where available)") { dialog = "quality" }
            IntSlider("Simultaneous downloads", c.maxParallel, 1, StorageConfig.MAX_PARALLEL_LIMIT, 1) { v -> viewModel.update { it.copy(maxParallel = v) } }
            SwitchRow("Background downloads", "Continue downloading when the app is closed (shows a notification)", c.backgroundDownloads) { v -> viewModel.update { it.copy(backgroundDownloads = v) } }
            SwitchRow("Respect battery saver", "Pause downloads in battery saver mode or when the battery is low", c.respectBatterySaver) { v -> viewModel.update { it.copy(respectBatterySaver = v) } }

            SmallLabel("Storage location")
            RadioRow("Music folder", "Music/Smart Downloads on this device", c.destination == StorageDestination.MUSIC_FOLDER) {
                viewModel.update { it.copy(destination = StorageDestination.MUSIC_FOLDER, customTreeUri = null) }
            }
            val folderName = c.customTreeUri?.let { runCatching { DocumentFile.fromTreeUri(context, Uri.parse(it))?.name }.getOrNull() }
            RadioRow(
                "Choose a folder…",
                if (c.destination == StorageDestination.CUSTOM_FOLDER) folderName ?: "Selected folder" else "Pick any folder, including an SD card",
                c.destination == StorageDestination.CUSTOM_FOLDER
            ) { folderPicker.launch(null) }

            SmallLabel("Cleanup")
            ValueRow("Storage cleanup", if (c.cleanupMode == CleanupMode.AUTOMATIC) "Automatic — removes unplayed, low-priority downloads to make room" else "Manual — suggests songs to remove; never deletes on its own") { dialog = "cleanup" }
            SwitchRow(
                "Allow cleanup of manual & favourite songs",
                "Off keeps songs you downloaded yourself or favourited safe from automatic removal. Songs you mark “Keep” are always safe.",
                c.allowProtectedCleanup
            ) { v -> viewModel.update { it.copy(allowProtectedCleanup = v) } }

            SmallLabel("Download priority")
            Text(
                "When space is limited, higher entries win. Automatic downloads only replace songs of lower priority.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            c.priorityOrder.forEachIndexed { index, origin ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${index + 1}.", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(end = 12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(origin.label, style = MaterialTheme.typography.bodyLarge)
                        Text(origin.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { viewModel.movePriority(origin, up = true) }, enabled = index > 0) { Icon(Icons.Rounded.KeyboardArrowUp, "Move ${origin.label} up") }
                    IconButton(onClick = { viewModel.movePriority(origin, up = false) }, enabled = index < c.priorityOrder.lastIndex) { Icon(Icons.Rounded.KeyboardArrowDown, "Move ${origin.label} down") }
                }
            }

            SmallLabel("Music sources")
            viewModel.providers.forEach { p ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text(p.displayName, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        when {
                            !p.isEnabled -> "Not configured in this build"
                            p.supportsDownloads -> "Free, licensed downloads (Creative Commons / public domain)"
                            else -> "Search and previews only — never downloaded"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                "The app only downloads from sources that explicitly allow it. It never downloads Spotify or YouTube audio and never bypasses DRM or other protections.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp)
            )
        }

        when (dialog) {
            "network" -> ChoiceDialog("Download network", listOf(true, false), c.wifiOnly, { if (it) "Wi-Fi only" else "Wi-Fi and mobile data" }, { v -> viewModel.update { it.copy(wifiOnly = v) }; dialog = null }) { dialog = null }
            "quality" -> ChoiceDialog("Audio quality", AudioQuality.entries, c.quality, { "${it.label} (≈${it.approxKbps} kbps)" }, { v -> viewModel.update { it.copy(quality = v) }; dialog = null }) { dialog = null }
            "cleanup" -> ChoiceDialog("Storage cleanup", CleanupMode.entries, c.cleanupMode, { it.label }, { v -> viewModel.update { it.copy(cleanupMode = v) }; dialog = null }) { dialog = null }
        }
    }
}

/** Changing the total keeps each category's share of it. */
private fun scaleQuotas(c: StorageConfig, newMax: Long): StorageConfig {
    val ratio = newMax.toDouble() / c.maxStorageBytes.coerceAtLeast(1)
    return c.copy(
        maxStorageBytes = newMax,
        discoveryQuotaBytes = (c.discoveryQuotaBytes * ratio).toLong(),
        playlistQuotaBytes = (c.playlistQuotaBytes * ratio).toLong(),
        newReleaseQuotaBytes = (c.newReleaseQuotaBytes * ratio).toLong()
    )
}

@Composable
private fun StepSlider(title: String, valueLabel: (Int) -> String, steps: Int, initial: Int, onCommit: (Int) -> Unit) {
    var value by remember(initial) { mutableFloatStateOf(initial.toFloat()) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(valueLabel(value.roundToInt()), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = { value = it }, valueRange = 0f..(steps - 1).toFloat(), steps = (steps - 2).coerceAtLeast(0), onValueChangeFinished = { onCommit(value.roundToInt()) })
    }
}

@Composable
private fun QuotaSlider(title: String, bytes: Long, max: Long, onCommit: (Long) -> Unit) {
    val stepBytes = 100 * StorageConfig.MB
    val maxSteps = (max / stepBytes).toInt().coerceAtLeast(1)
    IntSlider(title, (bytes / stepBytes).toInt().coerceIn(0, maxSteps), 0, maxSteps, 1, label = { formatBytes(it * stepBytes) }) { onCommit(it * stepBytes) }
}

@Composable
private fun IntSlider(title: String, current: Int, min: Int, max: Int, step: Int, label: (Int) -> String = { it.toString() }, onCommit: (Int) -> Unit) {
    var value by remember(current, min, max) { mutableFloatStateOf(current.coerceIn(min, max).toFloat()) }
    val snapped = ((value.roundToInt() - min) / step) * step + min
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(label(snapped), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value,
            onValueChange = { value = it },
            valueRange = min.toFloat()..max.toFloat(),
            onValueChangeFinished = { onCommit(snapped) },
            enabled = max > min
        )
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun ValueRow(title: String, value: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RadioRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(end = 12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun <T> ChoiceDialog(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { onSelect(option) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = option == selected, onClick = null, modifier = Modifier.padding(end = 12.dp))
                        Text(label(option))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
