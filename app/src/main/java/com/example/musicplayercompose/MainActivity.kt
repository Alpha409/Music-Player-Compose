package com.example.musicplayercompose

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Shared Spotify links, the Spotify sign-in callback and download-notification taps.
        if (savedInstanceState == null) smartMusic.handleIntent(intent)
        setContent {
            val settings by viewModel.settings.collectAsState()
            MusicPlayerTheme(
                themeMode = settings?.themeMode ?: com.example.musicplayercompose.domain.model.ThemeMode.SYSTEM,
                dynamicColor = settings?.dynamicColor ?: true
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
        smartMusic.handleIntent(intent)
    }
}
