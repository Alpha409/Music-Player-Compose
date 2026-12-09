package com.example.musicplayercompose.feature.smart.playlists

import android.text.format.DateUtils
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.musicplayercompose.core.designsystem.Artwork
import com.example.musicplayercompose.core.navigation.Screen
import com.example.musicplayercompose.core.utils.formatDuration
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.smart.AvailabilityBadge
import com.example.musicplayercompose.feature.smart.InLibraryBadge
import com.example.musicplayercompose.feature.smart.InfoCard
import com.example.musicplayercompose.feature.smart.MenuAction
import com.example.musicplayercompose.feature.smart.OverflowMenu
import com.example.musicplayercompose.feature.smart.SmallLabel
import com.example.musicplayercompose.feature.smart.SmartTopBar
import com.example.musicplayercompose.feature.smart.TrackRow
import com.example.musicplayercompose.feature.smart.youtubeSearchAction
import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.data.ImportedPlaylistEntity
import com.example.musicplayercompose.smart.data.splitList
import com.example.musicplayercompose.smart.importing.PlaylistImportRepository
import com.example.musicplayercompose.smart.importing.PlaylistLink
import com.example.musicplayercompose.smart.spotify.SpotifyAuthState

@Composable
fun PlaylistImportScreen(
    mainViewModel: MainViewModel,
    navigate: (String) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues,
    viewModel: PlaylistImportViewModel = hiltViewModel()
) {
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistStatuses by viewModel.playlistStatuses.collectAsStateWithLifecycle()
    val url by viewModel.url.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val uriHandler = LocalUriHandler.current
    val spotifyConnection by viewModel.spotifyConnection.collectAsStateWithLifecycle()
    var confirmRemove by remember { mutableStateOf<ImportedPlaylistEntity?>(null) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is PlaylistEvent.Message -> mainViewModel.showMessage(event.text)
                is PlaylistEvent.OpenSpotify -> {
                    runCatching { uriHandler.openUri(event.url) }
                        .onFailure { mainViewModel.showMessage("Couldn't open Spotify sign-in") }
                }
                is PlaylistEvent.OpenPlaylist -> navigate(Screen.SmartPlaylist.create(event.id, autoDownload = true))
                is PlaylistEvent.SearchSong -> navigate(Screen.Smart.create(Screen.Smart.TAB_EXPLORE, event.link))
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SmartTopBar("Import playlists", onBack)
        LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            item(key = "input") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = viewModel::onUrlChange,
                        label = { Text("Song or playlist link") },
                        placeholder = { Text("Spotify, YouTube Music or Deezer") },
                        singleLine = true,
                        isError = error != null,
                        supportingText = {
                            Text(error ?: "Paste a public song or playlist link to import it. Opening a playlist starts download lookup.")
                        },
                        leadingIcon = { Icon(Icons.Rounded.Link, null) },
                        trailingIcon = {
                            IconButton(onClick = { clipboard.getText()?.text?.let { viewModel.onUrlChange(it.trim()) } }) {
                                Icon(Icons.Rounded.ContentPaste, "Paste link")
                            }
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { focus.clearFocus(); viewModel.importUrl() }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { focus.clearFocus(); viewModel.importUrl() },
                        enabled = url.isNotBlank() && PlaylistImportViewModel.IMPORT !in busy,
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        if (PlaylistImportViewModel.IMPORT in busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Opening…")
                        } else Text("Open link")
                    }
                    if (viewModel.canConnectSpotify && spotifyConnection !is SpotifyAuthState.SignedIn) {
                        TextButton(onClick = viewModel::connectSpotify) { Text("Connect Spotify for full playlists") }
                    }
                }
            }

            val list = playlists
            when {
                list == null -> item { Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { CircularProgressIndicator() } }
                list.isEmpty() -> item {
                    InfoCard(
                        title = "No playlists yet",
                        message = "Imported playlists teach the app your taste: artists, genres, languages and eras. " +
                            "Playlists only provide song information — music is downloaded from separate free, licensed sources."
                    )
                }
                else -> {
                    item { SmallLabel("Imported · ${list.size}") }
                    items(list, key = { it.spotifyId }) { p ->
                        PlaylistRow(
                            playlist = p,
                            downloadStatus = playlistStatuses[p.spotifyId],
                            refreshing = p.spotifyId in busy || p.syncState == PlaylistImportRepository.STATE_IMPORTING,
                            onOpen = { navigate(Screen.SmartPlaylist.create(p.spotifyId)) },
                            onRefresh = { viewModel.refresh(p.spotifyId) },
                            onRemove = { confirmRemove = p }
                        )
                    }
                }
            }
        }
    }

    confirmRemove?.let { p ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove “${p.name}”?") },
            text = { Text("Its songs will no longer shape your recommendations. Songs you already downloaded stay in your library.") },
            confirmButton = { TextButton(onClick = { viewModel.remove(p); confirmRemove = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun PlaylistRow(
    playlist: ImportedPlaylistEntity,
    downloadStatus: String?,
    refreshing: Boolean,
    onOpen: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: () -> Unit
) {
    val status = when (playlist.syncState) {
        PlaylistImportRepository.STATE_IMPORTING -> "Importing…"
        PlaylistImportRepository.STATE_NEEDS_SIGN_IN -> "Tap refresh to import"
        PlaylistImportRepository.STATE_FAILED -> playlist.error ?: "Import failed"
        else -> buildString {
            append(PlaylistLink.fromStorageId(playlist.spotifyId).source.label).append(" · ")
            append("${playlist.trackCount} songs")
            playlist.ownerName?.let { append(" · by $it") }
            if (playlist.refreshedAt > 0) append(" · updated ").append(DateUtils.getRelativeTimeSpanString(playlist.refreshedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS))
        }
    }
    TrackRow(
        title = playlist.name,
        subtitle = status,
        detail = null,
        artworkUrl = playlist.imageUrl,
        badge = downloadStatus?.let { label ->
            { Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
        onClick = onOpen,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (refreshing) CircularProgressIndicator(Modifier.size(24.dp).padding(4.dp), strokeWidth = 2.dp)
                else IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, "Refresh ${playlist.name}") }
                IconButton(onClick = onRemove) { Icon(Icons.Rounded.Delete, "Remove ${playlist.name}") }
            }
        }
    )
}

@Composable
fun ImportedPlaylistScreen(
    mainViewModel: MainViewModel,
    navigate: (String) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues,
    viewModel: ImportedPlaylistViewModel = hiltViewModel()
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val checking by viewModel.checking.collectAsStateWithLifecycle()
    val downloadedSongs by viewModel.downloadedSongs.collectAsStateWithLifecycle()
    val transfers by viewModel.transferStatuses.collectAsStateWithLifecycle()
    val playbackQueue = remember(downloadedSongs) { downloadedSongs.values.toList() }
    val downloadSummary by viewModel.downloadSummary.collectAsStateWithLifecycle()
    LaunchedEffect(ui.loaded, ui.tracks.size) { viewModel.startAutomaticDownload() }
    LaunchedEffect(Unit) { viewModel.messages.collect(mainViewModel::showMessage) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SmartTopBar(ui.playlist?.name ?: "Playlist", onBack)
        val playlist = ui.playlist
        if (!ui.loaded) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            return
        }
        if (playlist == null) {
            InfoCard("Playlist removed", "This playlist is no longer imported.")
            return
        }
        LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            item(key = "header") {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(playlist.imageUrl, Modifier.size(112.dp), RoundedCornerShape(16.dp))
                    Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(playlist.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        playlist.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        Text(
                            "${ui.tracks.size} songs",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            val progress = playlistProgressLabel(
                downloadedSongs.size,
                ui.tracks.distinctBy { it.matchKey }.mapNotNull { transfers[it.matchKey] },
                checking
            )
            if (progress != null) {
                item(key = "progress") {
                    Text(
                        progress,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }
            item(key = "actions") {
                if (playbackQueue.isNotEmpty()) {
                    Button(
                        onClick = { mainViewModel.playSongs(playbackQueue, shuffle = false) },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Play downloaded")
                    }
                }
                Button(
                    onClick = { viewModel.downloadAllAvailable(fromYouTube = viewModel.canDownloadFromYouTube) },
                    enabled = !checking && ui.tracks.any { it.position !in downloadedSongs && it.matchKey !in ui.inLibrary },
                    modifier = Modifier.padding(horizontal = 16.dp)
                ) {
                    if (checking) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (checking) "Finding downloads…" else "Download all")
                }
            }
            downloadSummary?.let { summary ->
                item(key = "downloadSummary") {
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }
            item(key = "downloadSources") {
                Text(
                    if (viewModel.canDownloadFromYouTube) "YouTube downloads run directly on your phone."
                    else "Downloads are matched against free tracks from Jamendo and the Internet Archive, then Wikimedia Commons if those sources have no match. Turn on automatic downloads in Smart › Storage to apply your storage limits and playlist priorities.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            }
            items(ui.tracks, key = { "${it.position}" }) { t ->
                val availability = runCatching { Availability.valueOf(t.availability) }.getOrDefault(Availability.UNKNOWN)
                val downloaded = downloadedSongs[t.position]
                val transfer = transfers[t.matchKey]
                val owned = downloaded != null || t.matchKey in ui.inLibrary
                val artist = splitList(t.artists).joinToString(", ")
                val youtubeSearch = youtubeSearchAction(t.title, artist) {
                    mainViewModel.showMessage("Couldn’t open YouTube")
                }
                TrackRow(
                    title = t.title,
                    subtitle = listOfNotNull(artist, t.album).joinToString(" · "),
                    detail = listOfNotNull(formatDuration(t.durationMs), t.language, t.releaseYear?.toString()).joinToString(" · "),
                    artworkUrl = t.artworkUrl,
                    badge = {
                        when {
                            downloaded != null -> AvailabilityBadge(Availability.DOWNLOADABLE, label = "Downloaded")
                            transfer != null -> AvailabilityBadge(
                                if (transfer == DownloadStatus.FAILED) Availability.UNAVAILABLE else Availability.UNKNOWN,
                                label = transfer.label
                            )
                            owned -> InLibraryBadge()
                            checking -> AvailabilityBadge(Availability.UNKNOWN, label = "Awaiting match")
                            availability == Availability.UNAVAILABLE -> AvailabilityBadge(availability, label = "No match found")
                            else -> AvailabilityBadge(availability)
                        }
                    },
                    onClick = downloaded?.let { song ->
                        { mainViewModel.playSongs(playbackQueue, startIndex = playbackQueue.indexOf(song), shuffle = false) }
                    },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!owned && transfer?.isActive != true) {
                                IconButton(onClick = { viewModel.download(t) }) { Icon(Icons.Rounded.Download, "Download ${t.title}") }
                            }
                            OverflowMenu(
                                buildList {
                                    val primaryArtist = splitList(t.artists).firstOrNull()
                                    add(MenuAction("Search online", Icons.Rounded.TravelExplore) {
                                        val query = primaryArtist?.let { "$it - ${t.title}" } ?: t.title
                                        navigate(Screen.Smart.create(Screen.Smart.TAB_EXPLORE, query))
                                    })
                                    if (primaryArtist != null) {
                                        add(MenuAction("Find more by $primaryArtist", Icons.Rounded.TravelExplore) {
                                            navigate(Screen.Smart.create(Screen.Smart.TAB_EXPLORE, primaryArtist))
                                        })
                                    }
                                    add(youtubeSearch)
                                },
                                "More options for ${t.title}"
                            )
                        }
                    }
                )
            }
        }
    }
}
