package com.example.musicplayercompose

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.example.musicplayercompose.core.designsystem.MusicPlayerTheme
import com.example.musicplayercompose.feature.main.MainScreen
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.main.PermissionGate
import com.example.musicplayercompose.smart.SmartMusicLifecycle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    @Inject lateinit var smartMusic: SmartMusicLifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        splash.setOnExitAnimationListener { screen ->
            screen.view.animate().alpha(0f).setDuration(150).withEndAction(screen::remove).start()
        }
        if (savedInstanceState == null) handleLaunchIntent(intent)
        setContent {
            val settings by viewModel.settings.collectAsState()
            MusicPlayerTheme(
                themeMode = settings?.themeMode ?: com.example.musicplayercompose.domain.model.ThemeMode.SYSTEM,
                dynamicColor = settings?.dynamicColor ?: false
            ) {
                PermissionGate(onGranted = viewModel::startLibrarySync) {
                    MainScreen(viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent) {
        if (intent.action == ACTION_OPEN_PLAYER) {
            viewModel.setPlayerExpanded(true)
        } else {
            smartMusic.handleIntent(intent)
        }
    }

    companion object {
        const val ACTION_OPEN_PLAYER = "com.example.musicplayercompose.action.OPEN_PLAYER"
    }
}
