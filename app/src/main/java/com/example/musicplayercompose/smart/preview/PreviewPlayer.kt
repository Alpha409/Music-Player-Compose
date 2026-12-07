package com.example.musicplayercompose.smart.preview

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.musicplayercompose.smart.core.UrlValidator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class PreviewState(val playingKey: String? = null, val isBuffering: Boolean = false, val error: String? = null)

/**
 * Plays 30-second provider previews (SRS 3.3: "preview available audio") on a separate, short-lived player so
 * the main queue is untouched. It requests audio focus, so the main player pauses while a preview plays.
 * Must be used from the main thread.
 */
@Singleton
class PreviewPlayer @Inject constructor(@ApplicationContext private val context: Context) {

    private var player: ExoPlayer? = null
    private val _state = MutableStateFlow(PreviewState())
    val state: StateFlow<PreviewState> = _state.asStateFlow()

    fun toggle(key: String, url: String?) {
        if (_state.value.playingKey == key) {
            stop()
            return
        }
        if (url == null || !UrlValidator.isSafeHttps(url)) {
            _state.value = PreviewState(error = "No preview available for this song")
            return
        }
        val p = player ?: ExoPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { created ->
                created.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        when (state) {
                            Player.STATE_BUFFERING -> _state.value = _state.value.copy(isBuffering = true)
                            Player.STATE_READY -> _state.value = _state.value.copy(isBuffering = false)
                            Player.STATE_ENDED -> stop()
                            else -> Unit
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        stop()
                        _state.value = PreviewState(error = "Preview unavailable. Refresh to get a fresh link.")
                    }
                })
                player = created
            }
        p.setMediaItem(MediaItem.fromUri(url))
        p.prepare()
        p.play()
        _state.value = PreviewState(playingKey = key, isBuffering = true)
    }

    fun stop() {
        player?.let {
            it.stop()
            it.release()
        }
        player = null
        _state.value = PreviewState()
    }

    fun clearError() {
        if (_state.value.error != null) _state.value = _state.value.copy(error = null)
    }
}
