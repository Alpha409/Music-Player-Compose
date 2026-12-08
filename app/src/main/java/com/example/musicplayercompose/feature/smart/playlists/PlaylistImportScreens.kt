package com.example.musicplayercompose.feature.smart.playlists

import android.content.ActivityNotFoundException
import android.content.Intent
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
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
import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.data.ImportedPlaylistEntity
import com.example.musicplayercompose.smart.data.splitList
import com.example.musicplayercompose.smart.spotify.SpotifyAuthState
import com.example.musicplayercompose.smart.spotify.SpotifyRepository

@Composable
fun PlaylistImportScreen(
    mainViewModel: MainViewModel,
    navigate: (String) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues,
    viewModel: PlaylistImportViewModel = hiltViewModel()
) {
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val auth by viewModel.authState.collectAsStateWithLifecycle()
    val url by viewModel.url.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    var confirmRemove by remember { mutableStateOf<ImportedPlaylistEntity?>(null) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is PlaylistEvent.Message -> mainViewModel.showMessage(event.text)
                is PlaylistEvent.OpenPlaylist -> navigate(Screen.SmartPlaylist.create(event.id))
                is PlaylistEvent.OpenBrowser -> try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, event.uri))
                } catch (e: ActivityNotFoundException) {
                    mainViewModel.showMessage("No browser available for Spotify sign-in")
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SmartTopBar("Spotify playlists", onBack)
        LazyColumn(contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp)) {
            item(key = "auth") { SpotifyAccountCard(auth, viewModel::connect, viewModel::disconnect) }

            item(key = "input") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = viewModel::onUrlChange,
                        label = { Text("Spotify playlist link") },
                        placeholder = { Text("https://open.spotify.com/playlist/…") },
                        singleLine = true,
                        isError = error != null,
                        supportingText = {
                            Text(error ?: "In Spotify: Share → Copy link, or share the playlist straight to this app.")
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
                            Text("Importing…")
                        } else Text("Import playlist")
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
                            "Spotify only provides song information — music is downloaded from separate free, licensed sources."
                    )
                }
                else -> {
                    item { SmallLabel("Imported · ${list.size}") }
                    items(list, key = { it.spotifyId }) { p ->
                        PlaylistRow(
                            playlist = p,
                            refreshing = p.spotifyId in busy || p.syncState == SpotifyRepository.STATE_IMPORTING,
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
private fun SpotifyAccountCard(state: SpotifyAuthState, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    when (state) {
        SpotifyAuthState.NotConfigured -> InfoCard(
            title = "Spotify isn't set up in this build",
            message = "Reading playlists needs a Spotify app client id. Developers: add spotify.clientId to local.properties and " +
                "register musicplayercompose://spotify-auth as a redirect URI in the Spotify developer dashboard."
        )
        SpotifyAuthState.SignedOut, SpotifyAuthState.Authorizing -> InfoCard(
            title = "Connect Spotify",
            message = "Sign in once so the app can read the playlists you share. It only asks for read access to playlists.",
            action = {
                FilledTonalButton(onClick = onConnect) {
                    if (state == SpotifyAuthState.Authorizing) Text("Waiting for Spotify…") else Text("Connect Spotify")
                }
            }
        )
        is SpotifyAuthState.Failed -> InfoCard(
            title = "Spotify sign-in failed",
            message = state.message,
            action = { FilledTonalButton(onClick = onConnect) { Text("Try again") } }
        )
        is SpotifyAuthState.SignedIn -> InfoCard(
            title = "Spotify connected",
            message = state.displayName?.let { "Signed in as $it." } ?: "Signed in.",
            icon = Icons.Rounded.CheckCircle,
            action = {
                OutlinedButton(onClick = onDisconnect) {
                    Icon(Icons.Rounded.LinkOff, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Disconnect")
                }
            }
        )
    }
}

@Composable
private fun PlaylistRow(playlist: ImportedPlaylistEntity, refreshing: Boolean, onOpen: () -> Unit, onRefresh: () -> Unit, onRemove: () -> Unit) {
    val status = when (playlist.syncState) {
        SpotifyRepository.STATE_IMPORTING -> "Importing…"
        SpotifyRepository.STATE_NEEDS_SIGN_IN -> "Connect Spotify to finish importing"
        SpotifyRepository.STATE_FAILED -> playlist.error ?: "Import failed"
        else -> buildString {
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
                            "${ui.tracks.size} songs · ${ui.inLibrary.size} in your library · ${ui.downloadable.size} free to download",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            item(key = "actions") {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = viewModel::checkAvailability, enabled = !checking && ui.unchecked > 0) {
                        if (checking) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Checking…")
                        } else Text(if (ui.unchecked > 0) "Find free downloads (${ui.unchecked})" else "All checked")
                    }
                    Button(onClick = viewModel::downloadAllAvailable, enabled = ui.downloadable.isNotEmpty()) {
                        Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Download ${ui.downloadable.size}")
                    }
                }
            }
            item(key = "legal") {
                Text(
                    "Spotify provides song details only. Downloads come from Jamendo and the Internet Archive when an artist has published the song under a free licence; most commercial songs are preview-only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            }
            items(ui.tracks, key = { "${it.position}" }) { t ->
                val availability = runCatching { Availability.valueOf(t.availability) }.getOrDefault(Availability.UNKNOWN)
                val owned = t.matchKey in ui.inLibrary
                val artist = splitList(t.artists).joinToString(", ")
                TrackRow(
                    title = t.title,
                    subtitle = listOfNotNull(artist, t.album).joinToString(" · "),
                    detail = listOfNotNull(formatDuration(t.durationMs), t.language, t.releaseYear?.toString()).joinToString(" · "),
                    artworkUrl = t.artworkUrl,
                    badge = { if (owned) InLibraryBadge() else AvailabilityBadge(availability) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!owned && availability != Availability.UNAVAILABLE) {
                                IconButton(onClick = { viewModel.download(t) }) { Icon(Icons.Rounded.Download, "Download ${t.title}") }
                            }
                            OverflowMenu(
                                listOf(MenuAction("Search online", Icons.Rounded.TravelExplore) {
                                    navigate(Screen.Smart.create(Screen.Smart.TAB_EXPLORE, "${splitList(t.artists).firstOrNull() ?: ""} - ${t.title}"))
                                }),
                                "More options for ${t.title}"
                            )
                        }
                    }
                )
            }
        }
    }
}
