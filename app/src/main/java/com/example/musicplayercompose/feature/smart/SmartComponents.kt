package com.example.musicplayercompose.feature.smart

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.musicplayercompose.core.designsystem.Artwork
import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.DownloadCategory

/** A menu entry for [OverflowMenu]. */
data class MenuAction(val label: String, val icon: ImageVector? = null, val enabled: Boolean = true, val onClick: () -> Unit)

@Composable
fun OverflowMenu(actions: List<MenuAction>, contentDescription: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, contentDescription) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    leadingIcon = action.icon?.let { icon -> { Icon(icon, null) } },
                    enabled = action.enabled,
                    onClick = { open = false; action.onClick() }
                )
            }
        }
    }
}

@Composable
fun SmartTopBar(title: String, onBack: (() -> Unit)?, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp)
                .semantics { heading() },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        actions()
    }
}

@Composable
fun SmallLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp)
    )
}

@Composable
fun AvailabilityBadge(
    availability: Availability,
    modifier: Modifier = Modifier,
    detail: String? = null,
    label: String = availability.label
) {
    val (container, content) = when (availability) {
        Availability.DOWNLOADABLE -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        Availability.PREVIEW_ONLY -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        Availability.UNAVAILABLE -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
        Availability.UNKNOWN -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(8.dp), modifier = modifier) {
        Text(
            listOfNotNull(label, detail).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
fun InLibraryBadge(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
        Text("In your library", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp))
    }
}

/** Play/stop button for a 30-second preview. */
@Composable
fun PreviewButton(isPlaying: Boolean, isBuffering: Boolean, enabled: Boolean, onClick: () -> Unit, small: Boolean = false) {
    val size = if (small) 36.dp else 40.dp
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(size),
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary)
    ) {
        if (isPlaying && isBuffering) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
        } else {
            Icon(
                if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                contentDescription = if (isPlaying) "Stop preview" else if (enabled) "Play preview" else "No preview available"
            )
        }
    }
}

/** Carousel card for a recommendation: artwork with preview button, title, artist, reason and download action. */
@Composable
fun DiscoveryCard(
    title: String,
    artist: String,
    artworkUrl: String?,
    reason: String,
    availability: Availability,
    previewAvailable: Boolean,
    isPreviewing: Boolean,
    isBuffering: Boolean,
    isChecking: Boolean,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    menu: List<MenuAction>,
    modifier: Modifier = Modifier
) {
    Column(modifier.width(168.dp)) {
        Box {
            Artwork(artworkUrl, Modifier.size(168.dp), RoundedCornerShape(16.dp))
            Box(Modifier.align(Alignment.BottomEnd).padding(8.dp)) {
                PreviewButton(isPreviewing, isBuffering, previewAvailable, onPreview, small = true)
            }
        }
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OverflowMenu(menu, "More options for $title")
        }
        Text(
            reason,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.height(32.dp)
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            AvailabilityBadge(availability, Modifier.weight(1f, fill = false))
            Spacer(Modifier.weight(1f))
            when {
                isChecking -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                availability != Availability.UNAVAILABLE -> FilledTonalIconButton(onClick = onDownload, modifier = Modifier.size(34.dp)) {
                    Icon(
                        if (availability == Availability.DOWNLOADABLE) Icons.Rounded.Download else Icons.Rounded.CloudDownload,
                        contentDescription = if (availability == Availability.DOWNLOADABLE) "Download $title" else "Find a free download for $title",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

/** List row for online search results and playlist tracks. */
@Composable
fun TrackRow(
    title: String,
    subtitle: String,
    detail: String?,
    artworkUrl: String?,
    modifier: Modifier = Modifier,
    badge: @Composable (() -> Unit)? = null,
    leading: @Composable (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
    onClick: (() -> Unit)? = null
) {
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) leading() else Artwork(artworkUrl, Modifier.size(56.dp), RoundedCornerShape(12.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (badge != null) Box(Modifier.padding(top = 4.dp)) { badge() }
        }
        trailing()
    }
}

@Composable
fun categoryColor(category: DownloadCategory): Color = when (category) {
    DownloadCategory.DISCOVERY -> MaterialTheme.colorScheme.primary
    DownloadCategory.PLAYLIST -> MaterialTheme.colorScheme.tertiary
    DownloadCategory.NEW_RELEASES -> MaterialTheme.colorScheme.secondary
    DownloadCategory.MANUAL -> MaterialTheme.colorScheme.outline
}

/** Horizontal bar split by category usage, against a total capacity. */
@Composable
fun SegmentedUsageBar(segments: List<Pair<Color, Long>>, capacity: Long, modifier: Modifier = Modifier) {
    val cap = capacity.coerceAtLeast(1)
    Row(
        modifier
            .fillMaxWidth()
            .height(14.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
    ) {
        segments.filter { it.second > 0 }.forEach { (color, bytes) ->
            val fraction = (bytes.toFloat() / cap).coerceIn(0.005f, 1f)
            Box(Modifier.fillMaxHeight().weight(fraction).background(color))
        }
        val used = segments.sumOf { it.second }
        val rest = ((cap - used).toFloat() / cap).coerceAtLeast(0f)
        if (rest > 0f) Spacer(Modifier.weight(rest))
    }
}

@Composable
fun LegendDot(color: Color) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
}

/** Rounded informational card used for empty/setup states inside lists. */
@Composable
fun InfoCard(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.Headphones,
    action: @Composable (() -> Unit)? = null
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
            Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (action != null) Box(Modifier.padding(top = 6.dp)) { action() }
            }
        }
    }
}
