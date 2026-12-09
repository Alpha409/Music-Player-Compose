package com.example.musicplayercompose.smart

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import com.example.musicplayercompose.smart.storage.SmartDownloadManager
import android.net.Uri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.musicplayercompose.smart.core.DownloadStatus
import com.example.musicplayercompose.smart.data.DownloadDao
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.di.ApplicationScope
import com.example.musicplayercompose.smart.download.DownloadEngine
import com.example.musicplayercompose.smart.download.DownloadNotifier
import com.example.musicplayercompose.smart.download.DownloadScheduler
import com.example.musicplayercompose.smart.importing.ImportResult
import com.example.musicplayercompose.smart.spotify.SpotifyAuthManager
import com.example.musicplayercompose.smart.importing.ParsedLink
import com.example.musicplayercompose.smart.importing.PlaylistLink
import com.example.musicplayercompose.smart.importing.PlaylistLinkParser
import com.example.musicplayercompose.smart.importing.PlaylistImportRepository
import com.example.musicplayercompose.smart.storage.StorageConfigRepository
import com.example.musicplayercompose.smart.work.SmartWorkScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Something the UI should react to after a share, deep link or notification tap. */
sealed interface SmartEvent {
    data class OpenPlaylist(val playlistId: String) : SmartEvent
    data class OpenImport(val text: String?) : SmartEvent
    data class SearchOnline(val query: String) : SmartEvent
    data object OpenDownloads : SmartEvent
    data class Message(val text: String) : SmartEvent
}

/**
 * App-level wiring for Smart Music: periodic work, the background-download policy, incoming Share Sheet and
 * deep links, and the Spotify sign-in callback.
 */
@Singleton
class SmartMusicLifecycle @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val smartDownloads: SmartDownloadManager,
    private val work: SmartWorkScheduler,
    private val downloads: DownloadScheduler,
    private val engine: DownloadEngine,
    private val downloadDao: DownloadDao,
    private val playlistDao: PlaylistImportDao,
    private val configs: StorageConfigRepository,
    private val notifier: DownloadNotifier,
    private val auth: SpotifyAuthManager,
    private val importer: PlaylistImportRepository
) {
    private val _events = Channel<SmartEvent>(Channel.BUFFERED)
    val events: Flow<SmartEvent> = _events.receiveAsFlow()

    fun start() {
        notifier.ensureChannel()
        work.ensurePeriodic()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                scope.launch {
                    // Songs waiting for space may fit now (the user may have freed space outside the app).
                    if (downloadDao.countWithStatus(DownloadStatus.PENDING.name) > 0) smartDownloads.promoteWaiting()
                    if (downloadDao.countWithStatus(DownloadStatus.QUEUED.name) + downloadDao.countWithStatus(DownloadStatus.DOWNLOADING.name) > 0) {
                        downloads.kick()
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                // "Background downloads: disabled" means downloads only run while the app is visible.
                scope.launch {
                    if (!configs.current().backgroundDownloads) {
                        engine.interruptAll()
                        downloads.cancel()
                    }
                }
            }
        })
        // Battery saver isn't a WorkManager constraint; restart the queue as soon as it is switched off.
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    val power = c.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (power?.isPowerSaveMode == false) scope.launch {
                        if (downloadDao.countWithStatus(DownloadStatus.QUEUED.name) > 0) downloads.kick()
                    }
                }
            },
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        scope.launch {
            // An import interrupted by process death would otherwise spin forever.
            playlistDao.getPlaylists().filter { it.syncState == PlaylistImportRepository.STATE_IMPORTING }.forEach {
                playlistDao.setSyncState(it.spotifyId, PlaylistImportRepository.STATE_FAILED, "Import was interrupted. Tap refresh to try again.")
            }
            // Playlists saved by older builds while waiting for Spotify sign-in can now import without an account.
            playlistDao.getPlaylists().filter { it.syncState == PlaylistImportRepository.STATE_NEEDS_SIGN_IN }.forEach {
                importer.refresh(it.spotifyId)
            }
            configs.changes.collect { (old, new) ->
                if (old.wifiOnly != new.wifiOnly || old.respectBatterySaver != new.respectBatterySaver || old.maxParallel != new.maxParallel) {
                    downloads.reschedule()
                }
                if (old.autoDownloads != new.autoDownloads && new.autoDownloads) work.refreshNow()
                if (old.cleanupMode != new.cleanupMode || old.maxStorageBytes > new.maxStorageBytes) work.refreshSoon("storage settings changed", 5)
            }
        }
    }

    /** Called by MainActivity for every incoming intent. Returns true when the intent was handled here. */
    fun handleIntent(intent: Intent?): Boolean {
        intent ?: return false
        when (intent.action) {
            DownloadNotifier.ACTION_OPEN_DOWNLOADS -> {
                _events.trySend(SmartEvent.OpenDownloads)
                return true
            }
            Intent.ACTION_SEND -> {
                if (intent.type?.startsWith("text/") != true) return false
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return false
                routeText(text)
                return true
            }
            Intent.ACTION_VIEW -> {
                val data: Uri = intent.data ?: return false
                if (auth.isRedirect(data)) {
                    scope.launch { completeSignIn(data) }
                    return true
                }
                if (data.host?.lowercase() in setOf("open.spotify.com", "music.youtube.com", "www.youtube.com", "youtube.com", "www.deezer.com", "deezer.com")) {
                    routeText(data.toString())
                    return true
                }
            }
        }
        return false
    }

    private fun routeText(text: String) {
        when (val parsed = PlaylistLinkParser.parse(text)) {
            is ParsedLink.Playlist -> scope.launch { import(text) }
            is ParsedLink.Short -> scope.launch {
                when (val resolved = importer.resolveLink(text)) {
                    is ParsedLink.SpotifyTrack, is ParsedLink.YouTubeVideo -> _events.send(SmartEvent.SearchOnline(text))
                    is ParsedLink.Playlist -> import(text, resolved)
                    is ParsedLink.Unsupported -> _events.send(SmartEvent.Message(resolved.reason))
                    else -> _events.send(SmartEvent.Message("Couldn’t open that music link"))
                }
            }
            is ParsedLink.SpotifyTrack, is ParsedLink.YouTubeVideo -> _events.trySend(SmartEvent.SearchOnline(text))
            is ParsedLink.Unsupported -> _events.trySend(SmartEvent.Message(parsed.reason))
            null -> _events.trySend(SmartEvent.Message("Share a Spotify, YouTube Music or Deezer playlist link to import it"))
        }
    }

    /** Imports a shared public playlist and opens it when ready. */
    suspend fun import(text: String, parsed: ParsedLink? = PlaylistLinkParser.parse(text)): ImportResult {
        _events.send(SmartEvent.OpenImport(null))
        _events.send(SmartEvent.Message("Importing playlist…"))
        val result = importer.importPlaylist(text, parsed)
        when (result) {
            is ImportResult.Success -> {
                _events.send(SmartEvent.Message("Imported \"${result.name}\" · ${result.trackCount} songs"))
                _events.send(SmartEvent.OpenPlaylist(result.playlistId))
            }
            is ImportResult.Failure -> _events.send(SmartEvent.Message(result.message))
        }
        return result
    }

    private suspend fun completeSignIn(uri: Uri) {
        val result = auth.handleRedirect(uri)
        if (result.isFailure) {
            _events.send(SmartEvent.Message(result.exceptionOrNull()?.message ?: "Spotify sign-in failed"))
            return
        }
        _events.send(SmartEvent.Message("Spotify connected"))
        // Re-import Spotify playlists through the API so they're complete (the embed only gives the first 100 songs).
        playlistDao.getPlaylists().filter { PlaylistLink.fromStorageId(it.spotifyId) is PlaylistLink.Spotify }.forEach { p ->
            withContext(Dispatchers.IO) { importer.refresh(p.spotifyId) }
        }
    }
}
