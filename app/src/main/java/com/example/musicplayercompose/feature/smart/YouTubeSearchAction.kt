package com.example.musicplayercompose.feature.smart

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler

@Composable
internal fun youtubeSearchAction(
    title: String,
    artist: String?,
    onLaunchFailed: () -> Unit
): MenuAction {
    val uriHandler = LocalUriHandler.current
    return MenuAction("Find on YouTube", Icons.Rounded.OpenInNew) {
        val query = listOfNotNull(artist, title, "official audio")
            .map(String::trim)
            .filter(String::isNotEmpty)
            .joinToString(" ")
        val url = Uri.Builder()
            .scheme("https")
            .authority("www.youtube.com")
            .appendPath("results")
            .appendQueryParameter("search_query", query)
            .build()
        try {
            uriHandler.openUri(url.toString())
        } catch (_: IllegalArgumentException) {
            onLaunchFailed()
        }
    }
}
