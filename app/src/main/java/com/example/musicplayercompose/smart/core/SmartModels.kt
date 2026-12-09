package com.example.musicplayercompose.smart.core

/**
 * Domain types shared by the Smart Music modules (Spotify import, taste engine, discovery, online search,
 * download engine and smart storage). Enums are persisted by [Enum.name], so renaming a constant needs a
 * Room migration.
 */

enum class DownloadStatus(val label: String) {
    PENDING("Waiting for space"),
    QUEUED("Queued"),
    DOWNLOADING("Downloading"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled");

    val isActive: Boolean get() = this == PENDING || this == QUEUED || this == DOWNLOADING || this == PAUSED

    companion object {
        val ACTIVE_NAMES = listOf(PENDING.name, QUEUED.name, DOWNLOADING.name, PAUSED.name)
    }
}

/** Storage buckets. Manual downloads are user-owned and never count against the smart allocation. */
enum class DownloadCategory(val label: String) {
    MANUAL("Manual downloads"),
    PLAYLIST("Playlist downloads"),
    DISCOVERY("Discovered music"),
    NEW_RELEASES("New discoveries");

    val isSmart: Boolean get() = this != MANUAL
}

/** Why a song was queued. The order of [StorageConfig.priorityOrder] decides which origin wins under pressure. */
enum class DownloadOrigin(val label: String, val description: String) {
    MANUAL("Manually selected", "Songs you chose to download"),
    FAVORITE("Favorite artists & songs", "Songs by artists you love"),
    PLAYLIST("Imported playlists", "Songs from your Spotify playlists"),
    RELEVANT("Highly relevant", "Recommendations that closely match your taste"),
    GENERAL("General discoveries", "Everything else the app finds for you");

    companion object {
        val DEFAULT_ORDER = entries.toList()
    }
}

enum class AudioQuality(val label: String, val approxKbps: Int) {
    LOW("Low", 96),
    NORMAL("Normal", 160),
    HIGH("High", 256),
    ORIGINAL("Original", 900);

    /** Rough file size used for storage planning before the real size is known. */
    fun estimateBytes(durationMs: Long?): Long {
        val seconds = ((durationMs ?: DEFAULT_DURATION_MS) / 1000).coerceAtLeast(30)
        return seconds * approxKbps * 1000 / 8
    }

    companion object {
        const val DEFAULT_DURATION_MS = 240_000L
    }
}

enum class StorageDestination(val label: String) {
    MUSIC_FOLDER("Music folder on this device"),
    CUSTOM_FOLDER("Folder you choose")
}

enum class CleanupMode(val label: String) { MANUAL("Manual"), AUTOMATIC("Automatic") }

enum class Availability(val label: String) {
    UNKNOWN("Not checked"),
    DOWNLOADABLE("Free download"),
    PREVIEW_ONLY("Preview only"),
    UNAVAILABLE("No authorized download")
}

enum class DiscoveryCategory(val title: String) {
    DAILY("Your daily discoveries"),
    SIMILAR_ARTISTS("Similar to your favorite artists"),
    SIMILAR_PLAYLISTS("Songs similar to your playlists"),
    NEW_RELEASES("New releases from favorite artists"),
    UNDERRATED("Underrated songs"),
    POPULAR_GENRE("Popular in your genres"),
    LANGUAGE("From your preferred languages"),
    FREE_DOWNLOADS("Free to download for you")
}

enum class PreferenceType(val label: String) { GENRE("Genres"), LANGUAGE("Languages"), DECADE("Decades") }

enum class HistoryEvent { QUEUED, COMPLETED, FAILED, CANCELLED, DUPLICATE, REMOVED_AUTO, REMOVED_MANUAL, RESTORED }

enum class DownloadedState { PRESENT, TRASHED, DELETED }

/** All storage and download preferences (SRS 3.6 and 3.9), persisted as a single Room row. */
data class StorageConfig(
    val maxStorageBytes: Long = 5 * GB,
    val discoveryQuotaBytes: Long = 2_500 * MB,
    val playlistQuotaBytes: Long = 1_500 * MB,
    val newReleaseQuotaBytes: Long = 1_000 * MB,
    val minFreeBytes: Long = 1 * GB,
    val maxSongs: Int = 500,
    val destination: StorageDestination = StorageDestination.MUSIC_FOLDER,
    val customTreeUri: String? = null,
    val quality: AudioQuality = AudioQuality.NORMAL,
    val autoDownloads: Boolean = false,
    val wifiOnly: Boolean = true,
    val maxParallel: Int = 2,
    val backgroundDownloads: Boolean = true,
    val respectBatterySaver: Boolean = true,
    val cleanupMode: CleanupMode = CleanupMode.MANUAL,
    val allowProtectedCleanup: Boolean = false,
    val priorityOrder: List<DownloadOrigin> = DownloadOrigin.DEFAULT_ORDER
) {
    fun quotaFor(category: DownloadCategory): Long? = when (category) {
        DownloadCategory.MANUAL -> null
        DownloadCategory.PLAYLIST -> playlistQuotaBytes
        DownloadCategory.DISCOVERY -> discoveryQuotaBytes
        DownloadCategory.NEW_RELEASES -> newReleaseQuotaBytes
    }

    /** 0 is the highest priority. Unknown origins sort last. */
    fun rankOf(origin: DownloadOrigin): Int = priorityOrder.indexOf(origin).let { if (it < 0) priorityOrder.size else it }

    companion object {
        const val MB = 1_000_000L
        const val GB = 1_000_000_000L
        const val MAX_PARALLEL_LIMIT = 4
    }
}

/** A track found online. Metadata providers return preview-only tracks; download providers return downloadable ones. */
data class OnlineTrack(
    val provider: String,
    val providerName: String,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artworkUrl: String? = null,
    val durationMs: Long? = null,
    val previewUrl: String? = null,
    val pageUrl: String? = null,
    val genres: List<String> = emptyList(),
    val releaseYear: Int? = null,
    /** Normalised 0..100. */
    val popularity: Int? = null,
    val downloadable: Boolean = false,
    val qualities: List<AudioQuality> = emptyList(),
    val licenseName: String? = null,
    val licenseUrl: String? = null,
    val estimatedBytes: Long? = null
) {
    val key: String get() = "$provider:$trackId"
    val matchKey: String get() = TextNormalizer.matchKey(title, artist)
    val availability: Availability
        get() = when {
            downloadable -> Availability.DOWNLOADABLE
            previewUrl != null -> Availability.PREVIEW_ONLY
            else -> Availability.UNAVAILABLE
        }
}

/** An authorised, resolved file to fetch. Only download providers can produce one. */
data class DownloadSource(
    val url: String,
    val mimeType: String,
    val extension: String,
    val quality: AudioQuality,
    val expectedBytes: Long? = null,
    /** Hex SHA-1 published by the provider, verified after download when present. */
    val sha1: String? = null,
    val licenseUrl: String? = null,
    val preferRangeRequests: Boolean = false
)

enum class SearchField(val label: String) { ANY("All"), TITLE("Songs"), ARTIST("Artists"), ALBUM("Albums") }

data class SearchQuery(
    val text: String,
    val field: SearchField = SearchField.ANY,
    /** Set when the input looked like "Artist - Title" or came from a Spotify track link. */
    val artist: String? = null,
    val title: String? = null
) {
    val isStructured: Boolean get() = artist != null && title != null
}
