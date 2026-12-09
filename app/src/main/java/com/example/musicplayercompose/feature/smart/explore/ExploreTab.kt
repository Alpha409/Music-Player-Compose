package com.example.musicplayercompose.feature.smart.explore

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.musicplayercompose.core.designsystem.EmptyState
import com.example.musicplayercompose.core.utils.formatDuration
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.smart.AvailabilityBadge
import com.example.musicplayercompose.feature.smart.InLibraryBadge
import com.example.musicplayercompose.feature.smart.InfoCard
import com.example.musicplayercompose.feature.smart.MenuAction
import com.example.musicplayercompose.feature.smart.OverflowMenu
import com.example.musicplayercompose.feature.smart.PreviewButton
import com.example.musicplayercompose.feature.smart.TrackRow
import com.example.musicplayercompose.feature.smart.youtubeSearchAction
import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.SearchField
import com.example.musicplayercompose.smart.core.UrlValidator
import com.example.musicplayercompose.smart.search.OnlineResult

@Composable
fun ExploreTab(
    mainViewModel: MainViewModel,
    contentPadding: PaddingValues,
    requestedQuery: String?,
    viewModel: ExploreViewModel = hiltViewModel()
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val field by viewModel.field.collectAsStateWithLifecycle()
    val downloadableOnly by viewModel.downloadableOnly.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val preview by viewModel.previewState.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(requestedQuery) { viewModel.applyExternalQuery(requestedQuery) }
    LaunchedEffect(Unit) { viewModel.messages.collect(mainViewModel::showMessage) }
    LaunchedEffect(preview.error) { preview.error?.let { mainViewModel.showMessage(it); viewModel.clearPreviewError() } }
    DisposableEffect(Unit) { onDispose { viewModel.stopPreview() } }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = viewModel::onQueryChange,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
            singleLine = true,
            shape = MaterialTheme.shapes.extraLarge,
            placeholder = { Text("Song, artist, album or song link") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.onQueryChange("") }) { Icon(Icons.Rounded.Clear, contentDescription = "Clear search") }
                } else {
                    IconButton(onClick = {
                        clipboard.getText()?.text?.takeIf { it.isNotBlank() }?.let { viewModel.onQueryChange(it.trim()); viewModel.submit() }
                    }) { Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste") }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); viewModel.submit() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            )
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SearchField.entries.forEach { f ->
                FilterChip(selected = field == f, onClick = { viewModel.setField(f) }, label = { Text(f.label) })
            }
            FilterChip(
                selected = downloadableOnly,
                onClick = { viewModel.setDownloadableOnly(!downloadableOnly) },
                label = { Text("Downloads only") },
                leadingIcon = { Icon(Icons.Rounded.Download, null, Modifier.size(16.dp)) }
            )
        }

        when (val s = state) {
            ExploreState.Idle -> IdleContent(viewModel, contentPadding)
            ExploreState.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            is ExploreState.Error -> EmptyState(Icons.Rounded.WifiOff, "Search unavailable", s.message, actionLabel = "Try again", onAction = viewModel::submit)
            is ExploreState.Results -> {
                val results = s.response.results.filter { !downloadableOnly || it.downloadTarget != null }
                if (results.isEmpty()) {
                    EmptyState(
                        Icons.Rounded.SearchOff, "No results",
                        s.response.note ?: if (downloadableOnly) "No downloads matched. Turn off the filter to see previews." else "Nothing matched. Try different words or “Artist - Title”."
                    )
                } else {
                    LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 16.dp)) {
                        s.response.note?.let { note -> item(key = "note") { Hint(note) } }
                        if (s.response.failedProviders.isNotEmpty()) {
                            item(key = "failed") { Hint("Couldn't reach ${s.response.failedProviders.joinToString()} — showing results from the others.") }
                        }
                        items(results, key = { it.track.key }) { result ->
                            ResultRow(
                                result = result,
                                isPreviewing = preview.playingKey == result.track.key,
                                isBuffering = preview.isBuffering,
                                onPreview = { viewModel.togglePreview(result) },
                                onYouTubeLaunchFailed = { mainViewModel.showMessage("Couldn’t open YouTube") },
                                onDownload = { quality -> viewModel.download(result, quality) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
}

@Composable
private fun IdleContent(viewModel: ExploreViewModel, contentPadding: PaddingValues) {
    LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 16.dp)) {
        item {
            InfoCard(
                title = "Search music online",
                message = "Search by song, artist, album or keywords — or type “Artist - Title”, or paste a Spotify or YouTube Music song link. " +
                    "Tap Download when a source is available.",
                icon = Icons.Rounded.TravelExplore
            )
        }
        item { Text("Sources", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp)) }
        items(viewModel.providers, key = { it.id }) { p ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.displayName, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        when {
                            !p.isEnabled -> "Not configured in this build"
                            p.supportsDownloads -> "Search · previews · free licensed downloads"
                            else -> "Search · previews only"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ResultRow(
    result: OnlineResult,
    isPreviewing: Boolean,
    isBuffering: Boolean,
    onPreview: () -> Unit,
    onYouTubeLaunchFailed: () -> Unit,
    onDownload: (com.example.musicplayercompose.smart.core.AudioQuality?) -> Unit
) {
    val track = result.track
    val target = result.downloadTarget
    val uriHandler = LocalUriHandler.current
    val youtubeSearch = youtubeSearchAction(track.title, track.artist, onYouTubeLaunchFailed)
    val detail = listOfNotNull(
        track.durationMs?.let(::formatDuration),
        track.providerName,
        target?.qualities?.takeIf { it.isNotEmpty() }?.joinToString("/") { it.label },
        target?.licenseName
    ).joinToString(" · ")
    TrackRow(
        title = track.title,
        subtitle = listOfNotNull(track.artist, track.album).joinToString(" · "),
        detail = detail,
        artworkUrl = track.artworkUrl,
        badge = {
            when {
                result.inLibrary -> InLibraryBadge()
                target?.provider == "youtube_audio" -> AvailabilityBadge(Availability.DOWNLOADABLE, label = "Download via YouTube")
                target != null && target !== track -> AvailabilityBadge(Availability.DOWNLOADABLE, detail = "via ${target.providerName}")
                else -> AvailabilityBadge(track.availability)
            }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PreviewButton(isPreviewing, isBuffering, track.previewUrl != null || result.downloadableMatch?.previewUrl != null, onPreview, small = true)
                IconButton(onClick = { onDownload(null) }, enabled = target != null && !result.inLibrary) {
                    Icon(Icons.Rounded.Download, contentDescription = if (target != null) "Download ${track.title}" else "Download not available")
                }
                val qualities = target?.qualities.orEmpty()
                val menu = qualities.map { q -> MenuAction("Download in ${q.label} quality", Icons.Rounded.Download, enabled = !result.inLibrary) { onDownload(q) } } +
                    listOfNotNull(track.pageUrl?.takeIf(UrlValidator::isSafeHttps)?.let { url -> MenuAction("Open on ${track.providerName}", Icons.Rounded.OpenInNew) { uriHandler.openUri(url) } })
                OverflowMenu(menu + youtubeSearch, "More options for ${track.title}")
            }
        }
    )
}
