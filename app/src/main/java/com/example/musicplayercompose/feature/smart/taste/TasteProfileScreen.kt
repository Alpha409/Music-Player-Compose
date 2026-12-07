package com.example.musicplayercompose.feature.smart.taste

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.smart.InfoCard
import com.example.musicplayercompose.feature.smart.MenuAction
import com.example.musicplayercompose.feature.smart.OverflowMenu
import com.example.musicplayercompose.feature.smart.SmallLabel
import com.example.musicplayercompose.feature.smart.SmartTopBar
import com.example.musicplayercompose.smart.core.PreferenceType
import com.example.musicplayercompose.smart.taste.TasteProfile
import com.example.musicplayercompose.smart.taste.TasteRepository
import com.example.musicplayercompose.smart.taste.WeightedArtist
import com.example.musicplayercompose.smart.taste.WeightedPreference
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TasteProfileViewModel @Inject constructor(private val taste: TasteRepository) : ViewModel() {
    val profile: StateFlow<TasteProfile?> = taste.profile.map<TasteProfile, TasteProfile?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    fun pin(a: WeightedArtist) = launch { taste.setArtistPinned(a.key, !a.pinned) }
    fun adjust(a: WeightedArtist, delta: Double) = launch { taste.setArtistAdjustment(a.key, a.adjustment + delta) }
    fun exclude(a: WeightedArtist, excluded: Boolean) = launch { taste.setArtistExcluded(a.key, excluded) }
    fun remove(a: WeightedArtist) = launch { taste.removeArtist(a.key) }
    fun addArtist(name: String) = launch { taste.addArtist(name) }

    fun adjust(p: WeightedPreference, delta: Double) = launch { taste.setPreferenceAdjustment(p.type, p.key, p.adjustment + delta) }
    fun exclude(p: WeightedPreference, excluded: Boolean) = launch { taste.setPreferenceExcluded(p.type, p.key, excluded) }
    fun remove(p: WeightedPreference) = launch { taste.removePreference(p.type, p.key) }
    fun addPreference(type: PreferenceType, label: String) = launch { taste.addPreference(type, label) }
    fun setMainstream(value: Float) = launch { taste.setMainstreamTarget(value.toDouble()) }
}

/** View and correct the music preference profile (SRS 3.2: exclude and manually correct preferences). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TasteProfileScreen(
    mainViewModel: MainViewModel,
    onBack: () -> Unit,
    contentPadding: PaddingValues,
    viewModel: TasteProfileViewModel = hiltViewModel()
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf<PreferenceType?>(null) }
    var addingArtist by remember { mutableStateOf(false) }
    var showAllArtists by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SmartTopBar("Your music taste", onBack)
        val p = profile ?: return@Column
        LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            item(key = "intro") {
                Text(
                    if (p.isEmpty) "Nothing learned yet. Import a Spotify playlist or listen to music in your library, or add artists and genres you like below."
                    else "Learned from ${p.trackCount} playlist songs plus what you play and favourite here. Changes update your recommendations shortly.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }

            item(key = "pop") { MainstreamSlider(p, viewModel::setMainstream) }

            item(key = "h-artists") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SmallLabel("Favorite artists", Modifier.weight(1f))
                    TextButton(onClick = { addingArtist = true }, modifier = Modifier.padding(top = 12.dp, end = 8.dp)) {
                        Icon(Icons.Rounded.Add, null)
                        Text("Add")
                    }
                }
            }
            val artists = p.artists.filter { !it.excluded }
            val shown = if (showAllArtists) artists else artists.take(15)
            if (artists.isEmpty()) item { Text("No artists yet", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(shown, key = { "a-${it.key}" }) { a -> ArtistRow(a, viewModel) }
            if (artists.size > 15) {
                item { TextButton(onClick = { showAllArtists = !showAllArtists }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(if (showAllArtists) "Show fewer" else "Show all ${artists.size}") } }
            }

            listOf(PreferenceType.GENRE, PreferenceType.LANGUAGE, PreferenceType.DECADE).forEach { type ->
                val prefs = when (type) {
                    PreferenceType.GENRE -> p.genres
                    PreferenceType.LANGUAGE -> p.languages
                    PreferenceType.DECADE -> p.decades
                }.filter { !it.excluded }
                item(key = "h-$type") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SmallLabel(type.label, Modifier.weight(1f))
                        if (type != PreferenceType.DECADE) {
                            TextButton(onClick = { adding = type }, modifier = Modifier.padding(top = 12.dp, end = 8.dp)) {
                                Icon(Icons.Rounded.Add, null)
                                Text("Add")
                            }
                        }
                    }
                }
                item(key = "c-$type") {
                    if (prefs.isEmpty()) {
                        Text("Nothing yet", Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            prefs.take(if (type == PreferenceType.GENRE) 30 else 15).forEach { pref -> PreferenceChip(pref, viewModel) }
                        }
                    }
                }
            }

            val excludedArtists = p.artists.filter { it.excluded }
            val excludedPrefs = (p.genres + p.languages + p.decades).filter { it.excluded }
            if (excludedArtists.isNotEmpty() || excludedPrefs.isNotEmpty()) {
                item(key = "h-excluded") { SmallLabel("Excluded from recommendations") }
                items(excludedArtists, key = { "xa-${it.key}" }) { a ->
                    ExcludedRow(a.name, "Artist") { viewModel.exclude(a, false) }
                }
                items(excludedPrefs, key = { "xp-${it.type}-${it.key}" }) { pref ->
                    ExcludedRow(pref.label, pref.type.label.removeSuffix("s")) { viewModel.exclude(pref, false) }
                }
            }

            if (p.isEmpty) {
                item { InfoCard("Tip", "Tap “Add” to tell the app about artists, genres or languages you love — recommendations work even before you import a playlist.") }
            }
        }
    }

    if (addingArtist) {
        AddDialog("Add an artist you love", "Artist name", onDismiss = { addingArtist = false }) { name ->
            viewModel.addArtist(name)
            mainViewModel.showMessage("Added $name")
            addingArtist = false
        }
    }
    adding?.let { type ->
        AddDialog("Add a ${type.label.lowercase().removeSuffix("s")}", if (type == PreferenceType.LANGUAGE) "e.g. Urdu, Punjabi, English" else "e.g. Sufi, Indie pop", onDismiss = { adding = null }) { label ->
            viewModel.addPreference(type, label)
            adding = null
        }
    }
}

@Composable
private fun MainstreamSlider(profile: TasteProfile, onChange: (Float) -> Unit) {
    var value by remember(profile.mainstream) { mutableFloatStateOf(profile.mainstream.toFloat()) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Mainstream vs. lesser-known", style = MaterialTheme.typography.titleSmall)
        Slider(value = value, onValueChange = { value = it }, onValueChangeFinished = { onChange(value) })
        Row {
            Text("Hidden gems", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            profile.measuredMainstream?.let {
                Text("Your playlists: ${(it * 100).toInt()}% mainstream", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(2f))
            }
            Text("Chart hits", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ArtistRow(a: WeightedArtist, viewModel: TasteProfileViewModel) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = listOfNotNull(
                if (a.occurrences > 0) "${a.occurrences} songs" else if (a.manual) "Added by you" else null,
                a.genres.take(2).joinToString().ifBlank { null },
                when {
                    a.adjustment > 0 -> "boosted"
                    a.adjustment < 0 -> "reduced"
                    else -> null
                }
            ).joinToString(" · ")
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            LinearProgressIndicator(progress = { (a.effective / 1.5).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        IconButton(onClick = { viewModel.pin(a) }) {
            Icon(if (a.pinned) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (a.pinned) "Unpin ${a.name}" else "Pin ${a.name} as a favourite")
        }
        OverflowMenu(
            listOfNotNull(
                MenuAction("More like this", Icons.Rounded.KeyboardArrowUp) { viewModel.adjust(a, 0.25) },
                MenuAction("Less like this", Icons.Rounded.KeyboardArrowDown) { viewModel.adjust(a, -0.25) },
                if (a.adjustment != 0.0) MenuAction("Reset", Icons.Rounded.Undo) { viewModel.adjust(a, -a.adjustment) } else null,
                MenuAction("Exclude from recommendations", Icons.Rounded.Block) { viewModel.exclude(a, true) },
                if (a.manual) MenuAction("Remove", Icons.Rounded.Delete) { viewModel.remove(a) } else null
            ),
            "Options for ${a.name}"
        )
    }
}

@Composable
private fun PreferenceChip(pref: WeightedPreference, viewModel: TasteProfileViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = pref.effective >= 0.5,
            onClick = { open = true },
            label = { Text("${pref.label} · ${(pref.effective * 100).toInt().coerceAtMost(150)}%") }
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("More like this") }, leadingIcon = { Icon(Icons.Rounded.KeyboardArrowUp, null) }, onClick = { open = false; viewModel.adjust(pref, 0.25) })
            DropdownMenuItem(text = { Text("Less like this") }, leadingIcon = { Icon(Icons.Rounded.KeyboardArrowDown, null) }, onClick = { open = false; viewModel.adjust(pref, -0.25) })
            if (pref.adjustment != 0.0) DropdownMenuItem(text = { Text("Reset") }, leadingIcon = { Icon(Icons.Rounded.Undo, null) }, onClick = { open = false; viewModel.adjust(pref, -pref.adjustment) })
            DropdownMenuItem(text = { Text("Exclude") }, leadingIcon = { Icon(Icons.Rounded.Block, null) }, onClick = { open = false; viewModel.exclude(pref, true) })
            if (pref.manual) DropdownMenuItem(text = { Text("Remove") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = { open = false; viewModel.remove(pref) })
        }
    }
}

@Composable
private fun ExcludedRow(label: String, kind: String, onInclude: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, textDecoration = TextDecoration.LineThrough, modifier = Modifier.weight(1f))
        Text(kind, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp))
        TextButton(onClick = onInclude) { Text("Include") }
    }
}

@Composable
private fun AddDialog(title: String, hint: String, onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, placeholder = { Text(hint) }) },
        confirmButton = { TextButton(onClick = { onAdd(text.trim()) }, enabled = text.isNotBlank()) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
