package com.example.musicplayercompose.feature.smart

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.example.musicplayercompose.core.navigation.Screen
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.smart.discover.DiscoverTab
import com.example.musicplayercompose.feature.smart.downloads.DownloadsTab
import com.example.musicplayercompose.feature.smart.explore.ExploreTab
import com.example.musicplayercompose.feature.smart.storage.StorageTab

private val hubTabs = listOf(
    Screen.Smart.TAB_DISCOVER to "Discover",
    Screen.Smart.TAB_EXPLORE to "Explore",
    Screen.Smart.TAB_DOWNLOADS to "Downloads",
    Screen.Smart.TAB_STORAGE to "Storage"
)

/** Smart Music section (SRS 13): Discover, Explore (online search), Downloads and Storage. */
@Composable
fun SmartHubScreen(
    mainViewModel: MainViewModel,
    navigate: (String) -> Unit,
    contentPadding: PaddingValues,
    requestedTab: String?,
    requestedQuery: String?
) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(requestedTab, requestedQuery) {
        val index = hubTabs.indexOfFirst { it.first == requestedTab }
        if (index >= 0) selected = index
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SmartTopBar("Smart Music", onBack = null) {
            IconButton(onClick = { navigate(Screen.SmartImport.route) }) { Icon(Icons.Rounded.PlaylistAdd, "Import Spotify playlist") }
            IconButton(onClick = { navigate(Screen.TasteProfile.route) }) { Icon(Icons.Rounded.Insights, "Your music taste") }
            IconButton(onClick = { navigate(Screen.Settings.route) }) { Icon(Icons.Rounded.Settings, "Settings") }
        }
        PrimaryTabRow(selectedTabIndex = selected) {
            hubTabs.forEachIndexed { index, (_, label) ->
                Tab(selected = selected == index, onClick = { selected = index }, text = { Text(label, maxLines = 1) })
            }
        }
        when (hubTabs[selected].first) {
            Screen.Smart.TAB_DISCOVER -> DiscoverTab(mainViewModel, navigate, contentPadding)
            Screen.Smart.TAB_EXPLORE -> ExploreTab(mainViewModel, contentPadding, requestedQuery)
            Screen.Smart.TAB_DOWNLOADS -> DownloadsTab(mainViewModel, navigate, contentPadding)
            else -> StorageTab(mainViewModel, navigate, contentPadding)
        }
    }
}
