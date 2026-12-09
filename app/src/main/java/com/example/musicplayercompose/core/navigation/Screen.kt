package com.example.musicplayercompose.core.navigation

import com.example.musicplayercompose.core.utils.encodeRouteArg

sealed class Screen(val route: String) {
    data object Home : Screen("home")
    data object Library : Screen("library")
    data object Search : Screen("search")
    data object Playlists : Screen("playlists")
    data object Settings : Screen("settings")

    data object AlbumDetail : Screen("album/{id}") {
        fun create(id: Long) = "album/$id"
    }

    data object ArtistDetail : Screen("artist/{name}") {
        fun create(name: String) = "artist/${encodeRouteArg(name)}"
    }

    data object GenreDetail : Screen("genre/{name}") {
        fun create(name: String) = "genre/${encodeRouteArg(name)}"
    }

    data object PlaylistDetail : Screen("playlist/{id}") {
        fun create(id: Long) = "playlist/$id"
    }

    // region Smart Music

    /** Hub with Discover / Explore / Downloads / Storage tabs. Optional args pick a tab and an Explore query. */
    data object Smart : Screen("smart?tab={tab}&q={q}") {
        const val NAV_ROUTE = "smart"
        const val TAB_DISCOVER = "discover"
        const val TAB_EXPLORE = "explore"
        const val TAB_DOWNLOADS = "downloads"
        const val TAB_STORAGE = "storage"

        fun create(tab: String? = null, query: String? = null): String = buildString {
            append(NAV_ROUTE)
            val params = listOfNotNull(tab?.let { "tab=$it" }, query?.let { "q=${encodeRouteArg(it)}" })
            if (params.isNotEmpty()) append("?").append(params.joinToString("&"))
        }
    }

    data object SmartImport : Screen("smart/import")

    data object SmartPlaylist : Screen("smart/playlist/{id}?autoDownload={autoDownload}") {
        fun create(spotifyId: String, autoDownload: Boolean = false) =
            "smart/playlist/${encodeRouteArg(spotifyId)}?autoDownload=$autoDownload"
    }

    data object TasteProfile : Screen("smart/taste")

    data object SmartSettings : Screen("smart/settings")

    // endregion
}