package com.example.musicplayercompose.smart.storage

import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.core.TextNormalizer
import java.util.Locale

/** A downloaded file as the planner sees it. */
data class StoredItem(
    val id: Long,
    val category: DownloadCategory,
    val origin: DownloadOrigin,
    val relevance: Double,
    val sizeBytes: Long,
    val downloadedAt: Long,
    val lastPlayedAt: Long? = null,
    val playCount: Int = 0,
    val isFavorite: Boolean = false,
    val isManual: Boolean = false,
    val keep: Boolean = false
)

data class UsageSnapshot(
    val byCategory: Map<DownloadCategory, Long>,
    val smartCount: Int,
    /** Bytes promised to queued/running smart downloads that haven't landed yet. */
    val reservedByCategory: Map<DownloadCategory, Long> = emptyMap(),
    val reservedCount: Int = 0,
    val freeDeviceBytes: Long
) {
    val smartBytes: Long get() = byCategory.filterKeys { it.isSmart }.values.sum()
    val reservedSmartBytes: Long get() = reservedByCategory.filterKeys { it.isSmart }.values.sum()
    val reservedAllBytes: Long get() = reservedByCategory.values.sum()

    fun withReservation(category: DownloadCategory, bytes: Long): UsageSnapshot = copy(
        reservedByCategory = reservedByCategory + (category to (reservedByCategory[category] ?: 0L) + bytes),
        reservedCount = reservedCount + if (category.isSmart) 1 else 0
    )

    fun withoutItems(items: List<StoredItem>): UsageSnapshot = copy(
        byCategory = byCategory.mapValues { (cat, bytes) -> bytes - items.filter { it.category == cat }.sumOf { it.sizeBytes } },
        smartCount = smartCount - items.count { it.category.isSmart },
        freeDeviceBytes = freeDeviceBytes + items.sumOf { it.sizeBytes }
    )
}

data class Admission(
    val category: DownloadCategory,
    val origin: DownloadOrigin,
    val estimatedBytes: Long,
    val relevance: Double
)

sealed interface PlanDecision {
    data object Admit : PlanDecision
    data class AdmitAfterEvicting(val items: List<StoredItem>) : PlanDecision
    data class Reject(val reason: String) : PlanDecision
}

data class CleanupSuggestion(val item: StoredItem, val reason: String)

/**
 * The storage rules of SRS 3.6–3.8, kept free of Android so they are unit-tested:
 * - smart downloads respect the total allocation, their category quota, the song limit and the device's
 *   minimum free space;
 * - manual downloads only need the minimum free space (they're the user's, not the allocation's);
 * - replacement only evicts lower-priority, unprotected smart downloads;
 * - manual, favourite and kept songs are protected unless the user explicitly allowed otherwise
 *   (kept songs are always protected).
 */
object StoragePlanner {

    const val UNPLAYED_GRACE_DAYS = 14
    const val STALE_PLAY_DAYS = 60
    const val LOW_RELEVANCE = 0.35
    private const val DAY_MS = 86_400_000L

    fun isProtected(item: StoredItem, config: StorageConfig): Boolean =
        item.keep || !item.category.isSmart || (!config.allowProtectedCleanup && (item.isManual || item.isFavorite))

    fun planManual(estimatedBytes: Long, usage: UsageSnapshot, config: StorageConfig): PlanDecision =
        if (usage.freeDeviceBytes - usage.reservedAllBytes - estimatedBytes < config.minFreeBytes) {
            PlanDecision.Reject("Not enough free space: the app keeps ${formatBytes(config.minFreeBytes)} free on this device")
        } else PlanDecision.Admit

    fun plan(request: Admission, usage: UsageSnapshot, items: List<StoredItem>, config: StorageConfig): PlanDecision {
        if (!request.category.isSmart) return planManual(request.estimatedBytes, usage, config)

        val quota = (config.quotaFor(request.category) ?: config.maxStorageBytes).coerceAtMost(config.maxStorageBytes)
        val usedInCategory = (usage.byCategory[request.category] ?: 0L) + (usage.reservedByCategory[request.category] ?: 0L)
        var categoryOver = usedInCategory + request.estimatedBytes - quota
        var totalOver = usage.smartBytes + usage.reservedSmartBytes + request.estimatedBytes - config.maxStorageBytes
        var countOver = (usage.smartCount + usage.reservedCount + 1 - config.maxSongs).toLong()
        var deviceOver = config.minFreeBytes - (usage.freeDeviceBytes - usage.reservedAllBytes - request.estimatedBytes)

        if (categoryOver <= 0 && totalOver <= 0 && countOver <= 0 && deviceOver <= 0) return PlanDecision.Admit
        if (request.estimatedBytes > quota) return PlanDecision.Reject("${request.category.label} allocation is smaller than this song")

        val requestRank = config.rankOf(request.origin)
        val evictable = items
            .filter { !isProtected(it, config) }
            .filter { item ->
                val rank = config.rankOf(item.origin)
                rank > requestRank || (rank == requestRank && item.relevance < request.relevance)
            }
            .sortedWith(evictionOrder(config))

        val chosen = ArrayList<StoredItem>()
        for (item in evictable) {
            if (categoryOver <= 0 && totalOver <= 0 && countOver <= 0 && deviceOver <= 0) break
            // A file from another category can't fix a full category quota, only the shared limits.
            val helpsCategory = categoryOver > 0 && item.category == request.category
            val helpsShared = totalOver > 0 || countOver > 0 || deviceOver > 0
            if (!helpsCategory && !helpsShared) continue
            chosen += item
            if (item.category == request.category) categoryOver -= item.sizeBytes
            totalOver -= item.sizeBytes
            countOver -= 1
            deviceOver -= item.sizeBytes
        }

        return when {
            categoryOver > 0 -> PlanDecision.Reject("${request.category.label} storage is full (${formatBytes(quota)})")
            totalOver > 0 -> PlanDecision.Reject("Smart download storage is full (${formatBytes(config.maxStorageBytes)})")
            countOver > 0 -> PlanDecision.Reject("Reached the limit of ${config.maxSongs} downloaded songs")
            deviceOver > 0 -> PlanDecision.Reject("Not enough free space on this device")
            else -> PlanDecision.AdmitAfterEvicting(chosen)
        }
    }

    /** Lowest priority first, then unplayed, then least relevant, then oldest. */
    fun evictionOrder(config: StorageConfig): Comparator<StoredItem> =
        compareByDescending<StoredItem> { config.rankOf(it.origin) }
            .thenBy { if (it.playCount == 0) 0 else 1 }
            .thenBy { it.relevance }
            .thenBy { it.lastPlayedAt ?: it.downloadedAt }

    /** Files that can safely go: unplayed, long unplayed or poorly matching smart downloads. Never protected ones. */
    fun cleanupSuggestions(items: List<StoredItem>, config: StorageConfig, now: Long): List<CleanupSuggestion> =
        items.filter { !isProtected(it, config) }.mapNotNull { item ->
            val ageDays = (now - item.downloadedAt) / DAY_MS
            val idleDays = item.lastPlayedAt?.let { (now - it) / DAY_MS }
            val reason = when {
                item.playCount == 0 && ageDays >= UNPLAYED_GRACE_DAYS -> "Not played since it was downloaded $ageDays days ago"
                idleDays != null && idleDays >= STALE_PLAY_DAYS -> "Not played in $idleDays days"
                item.relevance < LOW_RELEVANCE && item.playCount == 0 -> "Low match with your taste"
                else -> null
            }
            reason?.let { CleanupSuggestion(item, it) }
        }.sortedWith(compareBy<CleanupSuggestion> { -config.rankOf(it.item.origin) }.thenBy { it.item.relevance })

    /** Items to evict so every category and the total fit their (possibly lowered) allocation again. */
    fun overQuotaEvictions(items: List<StoredItem>, usage: UsageSnapshot, config: StorageConfig): List<StoredItem> {
        val ordered = items.filter { !isProtected(it, config) }.sortedWith(evictionOrder(config))
        val byCategory = usage.byCategory.toMutableMap()
        var total = usage.smartBytes
        var count = usage.smartCount
        val out = ArrayList<StoredItem>()
        for (item in ordered) {
            val quota = config.quotaFor(item.category) ?: continue
            val catOver = (byCategory[item.category] ?: 0L) > quota
            if (!catOver && total <= config.maxStorageBytes && count <= config.maxSongs) continue
            out += item
            byCategory[item.category] = (byCategory[item.category] ?: 0L) - item.sizeBytes
            total -= item.sizeBytes
            count -= 1
        }
        return out
    }
}

/** Duplicate audio among downloads and between downloads and the user's own files (SRS 3.8). */
object DuplicateFinder {
    data class DownloadedRef(val id: Long, val title: String, val artist: String?, val sha256: String, val mediaStoreId: Long?)
    data class LocalRef(val id: Long, val title: String, val artist: String?)

    enum class Kind { IDENTICAL_FILES, SAME_SONG_DOWNLOADED_TWICE, ALREADY_IN_LIBRARY }

    data class Group(val kind: Kind, val title: String, val artist: String?, val downloadIds: List<Long>, val localIds: List<Long>)

    fun find(downloads: List<DownloadedRef>, local: List<LocalRef>): List<Group> {
        val groups = ArrayList<Group>()
        val claimed = HashSet<Long>()

        downloads.groupBy { it.sha256 }.values.filter { it.size > 1 }.forEach { same ->
            groups += Group(Kind.IDENTICAL_FILES, same.first().title, same.first().artist, same.map { it.id }, emptyList())
            claimed += same.map { it.id }
        }
        downloads.filterNot { it.id in claimed }
            .groupBy { TextNormalizer.matchKey(it.title, it.artist) }.values.filter { it.size > 1 }.forEach { same ->
                groups += Group(Kind.SAME_SONG_DOWNLOADED_TWICE, same.first().title, same.first().artist, same.map { it.id }, emptyList())
                claimed += same.map { it.id }
            }

        val downloadedMediaIds = downloads.mapNotNull { it.mediaStoreId }.toSet()
        val localByKey = local.filterNot { it.id in downloadedMediaIds }.groupBy { TextNormalizer.matchKey(it.title, it.artist) }
        downloads.filterNot { it.id in claimed }.forEach { d ->
            val owned = localByKey[TextNormalizer.matchKey(d.title, d.artist)]
            if (!owned.isNullOrEmpty()) groups += Group(Kind.ALREADY_IN_LIBRARY, d.title, d.artist, listOf(d.id), owned.map { it.id })
        }
        return groups
    }
}

fun formatBytes(bytes: Long): String {
    val abs = kotlin.math.abs(bytes)
    return when {
        abs >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", bytes / 1_000_000_000.0).replace(".0 GB", " GB")
        abs >= 1_000_000L -> String.format(Locale.US, "%.0f MB", bytes / 1_000_000.0)
        abs >= 1_000L -> String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
        else -> "$bytes B"
    }
}
