package com.example.musicplayercompose.core.navigation

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.example.musicplayercompose.feature.detail.AlbumDetailScreen
import com.example.musicplayercompose.feature.detail.ArtistDetailScreen
import com.example.musicplayercompose.feature.detail.GenreDetailScreen
import com.example.musicplayercompose.feature.home.HomeScreen
import com.example.musicplayercompose.feature.library.LibraryScreen
import com.example.musicplayercompose.feature.main.MainViewModel
import com.example.musicplayercompose.feature.playlists.PlaylistDetailScreen
import com.example.musicplayercompose.feature.playlists.PlaylistsScreen
import com.example.musicplayercompose.feature.search.SearchScreen
import com.example.musicplayercompose.feature.settings.SettingsScreen
import com.example.musicplayercompose.core.utils.decodeRouteArg
import com.example.musicplayercompose.feature.smart.SmartHubScreen
import com.example.musicplayercompose.feature.smart.playlists.ImportedPlaylistScreen
import com.example.musicplayercompose.feature.smart.playlists.PlaylistImportScreen
import com.example.musicplayercompose.feature.smart.settings.SmartSettingsScreen
import com.example.musicplayercompose.feature.smart.taste.TasteProfileScreen

@Composable
fun AppNavHost(
    navController: NavHostController,
    viewModel: MainViewModel,
    contentPadding: PaddingValues
) {
    val navigate: (String) -> Unit = { route -> navController.navigate(route) { launchSingleTop = true } }
    val back: () -> Unit = { navController.popBackStack() }
    val longArg = listOf(navArgument("id") { type = NavType.LongType })
    val stringArg = listOf(navArgument("name") { type = NavType.StringType })

    NavHost(
        navController = navController,
        startDestination = Screen.Home.route,
        enterTransition = { fadeIn() },
        exitTransition = { fadeOut() },
        popEnterTransition = { fadeIn() },
        popExitTransition = { fadeOut() }
    ) {
        composable(Screen.Home.route) { HomeScreen(viewModel, navigate, contentPadding) }
        composable(Screen.Library.route) { LibraryScreen(viewModel, navigate, contentPadding) }
        composable(Screen.Search.route) { SearchScreen(viewModel, navigate, contentPadding) }
        composable(Screen.Playlists.route) { PlaylistsScreen(navigate, contentPadding) }
        composable(Screen.Settings.route) { SettingsScreen(viewModel, contentPadding, navigate = navigate, onBack = back) }

        composable(Screen.AlbumDetail.route, arguments = longArg) { AlbumDetailScreen(viewModel, back, contentPadding) }
        composable(Screen.ArtistDetail.route, arguments = stringArg) { ArtistDetailScreen(viewModel, navigate, back, contentPadding) }
        composable(Screen.GenreDetail.route, arguments = stringArg) { GenreDetailScreen(viewModel, back, contentPadding) }
        composable(Screen.PlaylistDetail.route, arguments = longArg) { PlaylistDetailScreen(viewModel, back, contentPadding) }

        // Smart Music
        composable(
            Screen.Smart.route,
            arguments = listOf(
                navArgument("tab") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("q") { type = NavType.StringType; nullable = true; defaultValue = null }
            )
        ) { entry ->
            SmartHubScreen(
                mainViewModel = viewModel,
                navigate = navigate,
                contentPadding = contentPadding,
                requestedTab = entry.arguments?.getString("tab"),
                requestedQuery = entry.arguments?.getString("q")?.let { runCatching { decodeRouteArg(it) }.getOrNull() }
            )
        }
        composable(Screen.SmartImport.route) { PlaylistImportScreen(viewModel, navigate, back, contentPadding) }
        composable(
            Screen.SmartPlaylist.route,
            arguments = listOf(
                navArgument("id") { type = NavType.StringType },
                navArgument("autoDownload") { type = NavType.BoolType; defaultValue = false }
            )
        ) {
            ImportedPlaylistScreen(viewModel, navigate, back, contentPadding)
        }
        composable(Screen.TasteProfile.route) { TasteProfileScreen(viewModel, back, contentPadding) }
        composable(Screen.SmartSettings.route) { SmartSettingsScreen(viewModel, back, contentPadding) }
    }
}