package com.example.musicplayercompose.feature.smart.discover

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.musicplayercompose.core.designsystem.Artwork
import com.example.musicplayercompose.core.designsystem.carousel
import com.example.musicplayercompose.core.navigation.Screen
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.smart.DiscoveryCard
import com.example.musicplayercompose.feature.smart.InfoCard
import com.example.musicplayercompose.feature.smart.MenuAction
import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.DiscoveryCategory
import com.example.musicplayercompose.smart.data.DiscoveredSongEntity

@Composable
fun DiscoverTab(
    mainViewModel: MainViewModel,
    navigate: (String) -> Unit,
    contentPadding: PaddingValues,
    viewModel: DiscoverViewModel = hiltViewModel()
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val preview by viewModel.previewState.collectAsStateWithLifecycle()
    val checking by viewModel.checking.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.messages.collect(mainViewModel::showMessage) }
    LaunchedEffect(preview.error) {
        preview.error?.let { mainViewModel.showMessage(it); viewModel.clearPreviewError() }
    }
    // Stop a preview when leaving the screen so it doesn't keep playing in the background.
    DisposableEffect(Unit) { onDispose { viewModel.stopPreview() } }

    if (!ui.loaded) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        return
    }

    LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
        item(key = "taste") {
            TasteHeader(ui, onImport = { navigate(Screen.SmartImport.route) }, onEditTaste = { navigate(Screen.TasteProfile.route) }, onRefresh = viewModel::refresh)
        }

        if (ui.isEmpty) {
            item(key = "empty") {
                when {
                    ui.refreshing -> Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("Finding music for you…", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 16.dp))
                    }
                    ui.profile.isEmpty -> InfoCard(
                        title = "Let's learn your taste",
                        message = "Import a playlist from Spotify, YouTube Music or Deezer (no account needed), or play and favourite songs in your library. Recommendations appear here once we know what you like.",
                        icon = Icons.Rounded.PlaylistAdd,
                        action = { Button(onClick = { navigate(Screen.SmartImport.route) }) { Text("Import a playlist") } }
                    )
                    else -> InfoCard(
                        title = "No recommendations yet",
                        message = "Tap refresh to look for new music. Discovery needs an internet connection.",
                        icon = Icons.Rounded.Refresh,
                        action = { FilledTonalButton(onClick = viewModel::refresh) { Text("Refresh") } }
                    )
                }
            }
        }

        ui.shelves.forEach { (category, songs) ->
            carousel(category.title, songs, key = { "${category.name}-${it.id}" }) { _, song ->
                DiscoveryCard(
                    title = song.title,
                    artist = song.artist,
                    artworkUrl = song.artworkUrl,
                    reason = song.reason,
                    availability = runCatching { Availability.valueOf(song.availability) }.getOrDefault(Availability.UNKNOWN),
                    previewAvailable = song.previewUrl != null,
                    isPreviewing = preview.playingKey == song.id,
                    isBuffering = preview.isBuffering,
                    isChecking = song.matchKey in checking,
                    onPreview = { viewModel.togglePreview(song) },
                    onDownload = { viewModel.download(song) },
                    menu = listOf(
                        MenuAction("More like this", Icons.Rounded.ThumbUp) { viewModel.like(song) },
                        MenuAction("Not interested", Icons.Rounded.Block) { viewModel.dismiss(song) },
                        MenuAction("Hide this artist", Icons.Rounded.PersonOff) { viewModel.excludeArtist(song) },
                        MenuAction("Search online", Icons.Rounded.TravelExplore) {
                            navigate(Screen.Smart.create(Screen.Smart.TAB_EXPLORE, "${song.artist} - ${song.title}"))
                        }
                    )
                )
            }
        }

        val artists = recommendedArtists(ui.shelves)
        if (artists.isNotEmpty()) {
            carousel("Recommended artists", artists, key = { "ra-${it.first}" }) { _, (name, art) ->
                Column(
                    Modifier.width(112.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Surface(
                        onClick = { navigate(Screen.Smart.create(Screen.Smart.TAB_EXPLORE, name)) },
                        shape = CircleShape
                    ) { Artwork(art, Modifier.size(96.dp), CircleShape) }
                    Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }

        val albums = recommendedAlbums(ui.shelves)
        if (albums.isNotEmpty()) {
            carousel("Recommended albums", albums, key = { "al-${it.first}" }) { _, (album, song) ->
                Column(Modifier.width(148.dp)) {
                    Surface(
                        onClick = { navigate(Screen.Smart.create(Screen.Smart.TAB_EXPLORE, "${song.artist} $album")) },
                        shape = RoundedCornerShape(16.dp)
                    ) { Artwork(song.artworkUrl, Modifier.size(148.dp), RoundedCornerShape(16.dp)) }
                    Text(album, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                    Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (!ui.isEmpty) {
            item(key = "footer") {
                Text(
                    "Previews and metadata from Deezer and iTunes. Downloads come only from sources that license them " +
                        "for free download (Jamendo, Internet Archive) — never from Spotify or YouTube.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TasteHeader(ui: DiscoverUiState, onImport: () -> Unit, onEditTaste: () -> Unit, onRefresh: () -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Made for you", style = MaterialTheme.typography.titleLarge)
                Text(
                    when {
                        ui.refreshing -> "Updating recommendations…"
                        ui.lastRefreshed > 0 -> "Updated " + DateUtils.getRelativeTimeSpanString(ui.lastRefreshed, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                        else -> "Based on your playlists and listening"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (ui.refreshing) CircularProgressIndicator(Modifier.size(24.dp).padding(end = 4.dp), strokeWidth = 2.dp)
            else TextButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Refresh")
            }
        }
        val chips = ui.profile.topArtists(3).map { it.name } + ui.profile.topGenres(3).map { it.label } + ui.profile.topLanguages(2).map { it.label }
        if (chips.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                chips.forEach { AssistChip(onClick = onEditTaste, label = { Text(it, maxLines = 1) }) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            OutlinedButton(onClick = onImport) {
                Icon(Icons.Rounded.PlaylistAdd, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (ui.playlistCount == 0) "Import playlist" else "Playlists (${ui.playlistCount})")
            }
            OutlinedButton(onClick = onEditTaste) { Text("Your taste") }
        }
    }
}

private fun recommendedArtists(shelves: List<Pair<DiscoveryCategory, List<DiscoveredSongEntity>>>): List<Pair<String, String?>> =
    shelves.firstOrNull { it.first == DiscoveryCategory.SIMILAR_ARTISTS }?.second.orEmpty()
        .distinctBy { it.artist.lowercase() }
        .take(12)
        .map { it.artist to it.artworkUrl }

private fun recommendedAlbums(shelves: List<Pair<DiscoveryCategory, List<DiscoveredSongEntity>>>): List<Pair<String, DiscoveredSongEntity>> =
    shelves.filter { it.first == DiscoveryCategory.NEW_RELEASES || it.first == DiscoveryCategory.SIMILAR_ARTISTS }
        .flatMap { it.second }
        .filter { !it.album.isNullOrBlank() }
        .distinctBy { it.album!!.lowercase() }
        .take(10)
        .map { it.album!! to it }
