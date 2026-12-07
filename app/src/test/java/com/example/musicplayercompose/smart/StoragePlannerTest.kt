package com.example.musicplayercompose.smart

import com.example.musicplayercompose.smart.core.CleanupMode
import com.example.musicplayercompose.smart.core.DownloadCategory
import com.example.musicplayercompose.smart.core.DownloadOrigin
import com.example.musicplayercompose.smart.core.StorageConfig
import com.example.musicplayercompose.smart.core.StorageConfig.Companion.GB
import com.example.musicplayercompose.smart.core.StorageConfig.Companion.MB
import com.example.musicplayercompose.smart.storage.Admission
import com.example.musicplayercompose.smart.storage.DuplicateFinder
import com.example.musicplayercompose.smart.storage.PlanDecision
import com.example.musicplayercompose.smart.storage.StoragePlanner
import com.example.musicplayercompose.smart.storage.StoredItem
import com.example.musicplayercompose.smart.storage.UsageSnapshot
import com.example.musicplayercompose.smart.storage.formatBytes
import com.example.musicplayercompose.smart.storage.sanitized
import com.example.musicplayercompose.smart.storage.toDomain
import com.example.musicplayercompose.smart.storage.toEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoragePlannerTest {
    private val config = StorageConfig(
        maxStorageBytes = 1 * GB, discoveryQuotaBytes = 500 * MB, playlistQuotaBytes = 300 * MB, newReleaseQuotaBytes = 200 * MB,
        minFreeBytes = 1 * GB, maxSongs = 100, cleanupMode = CleanupMode.AUTOMATIC
    )
    private val plentyFree = 50 * GB
    private val day = 86_400_000L

    private fun item(id: Long, category: DownloadCategory, origin: DownloadOrigin, size: Long, relevance: Double = 0.5, plays: Int = 0, manual: Boolean = false, favorite: Boolean = false, keep: Boolean = false) =
        StoredItem(id, category, origin, relevance, size, downloadedAt = 0, playCount = plays, isManual = manual, isFavorite = favorite, keep = keep)

    private fun usage(items: List<StoredItem>, free: Long = plentyFree) = UsageSnapshot(
        byCategory = items.groupBy { it.category }.mapValues { (_, v) -> v.sumOf { it.sizeBytes } },
        smartCount = items.count { it.category.isSmart },
        freeDeviceBytes = free
    )

    @Test fun `admits when everything fits`() {
        val d = StoragePlanner.plan(Admission(DownloadCategory.DISCOVERY, DownloadOrigin.RELEVANT, 10 * MB, 0.8), usage(emptyList()), emptyList(), config)
        assertEquals(PlanDecision.Admit, d)
    }

    @Test fun `full category evicts only lower priority unprotected items of that category`() {
        val items = listOf(
            item(1, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 250 * MB, relevance = 0.3),
            item(2, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 240 * MB, relevance = 0.4, plays = 3),
            item(3, DownloadCategory.PLAYLIST, DownloadOrigin.GENERAL, 100 * MB)
        )
        val d = StoragePlanner.plan(Admission(DownloadCategory.DISCOVERY, DownloadOrigin.RELEVANT, 20 * MB, 0.9), usage(items), items, config)
        assertTrue(d is PlanDecision.AdmitAfterEvicting)
        assertEquals(listOf(1L), (d as PlanDecision.AdmitAfterEvicting).items.map { it.id })
    }

    @Test fun `never evicts manual, favourite or kept downloads by default`() {
        val items = listOf(
            item(1, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 250 * MB, manual = true),
            item(2, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 245 * MB, favorite = true)
        )
        val d = StoragePlanner.plan(Admission(DownloadCategory.DISCOVERY, DownloadOrigin.RELEVANT, 20 * MB, 0.9), usage(items), items, config)
        assertTrue(d is PlanDecision.Reject)
        val allowed = StoragePlanner.plan(Admission(DownloadCategory.DISCOVERY, DownloadOrigin.RELEVANT, 20 * MB, 0.9), usage(items), items, config.copy(allowProtectedCleanup = true))
        assertTrue(allowed is PlanDecision.AdmitAfterEvicting)
        val kept = listOf(item(1, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 495 * MB, keep = true))
        assertTrue(StoragePlanner.isProtected(kept.single(), config.copy(allowProtectedCleanup = true)))
    }

    @Test fun `higher priority items are not replaced by lower priority requests`() {
        val items = listOf(item(1, DownloadCategory.DISCOVERY, DownloadOrigin.FAVORITE, 495 * MB, relevance = 0.2))
        val d = StoragePlanner.plan(Admission(DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 20 * MB, 0.99), usage(items), items, config)
        assertTrue(d is PlanDecision.Reject)
    }

    @Test fun `user priority order is respected`() {
        val reordered = config.copy(priorityOrder = listOf(DownloadOrigin.MANUAL, DownloadOrigin.GENERAL, DownloadOrigin.FAVORITE, DownloadOrigin.PLAYLIST, DownloadOrigin.RELEVANT))
        val items = listOf(item(1, DownloadCategory.DISCOVERY, DownloadOrigin.FAVORITE, 495 * MB))
        val d = StoragePlanner.plan(Admission(DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 20 * MB, 0.5), usage(items), items, reordered)
        assertTrue(d is PlanDecision.AdmitAfterEvicting)
    }

    @Test fun `song count and device free space limits apply`() {
        val few = config.copy(maxSongs = 10)
        val items = (1..10L).map { item(it, DownloadCategory.PLAYLIST, DownloadOrigin.PLAYLIST, 1 * MB) }
        val d = StoragePlanner.plan(Admission(DownloadCategory.DISCOVERY, DownloadOrigin.PLAYLIST, 1 * MB, 0.5), usage(items), items, few)
        assertTrue(d is PlanDecision.Reject)
        val lowSpace = StoragePlanner.plan(Admission(DownloadCategory.DISCOVERY, DownloadOrigin.RELEVANT, 10 * MB, 0.8), usage(emptyList(), free = 1 * GB + 5 * MB), emptyList(), config)
        assertTrue(lowSpace is PlanDecision.Reject)
    }

    @Test fun `manual downloads ignore the smart allocation but keep minimum free space`() {
        val fullSmart = listOf(item(1, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 999 * MB))
        assertEquals(PlanDecision.Admit, StoragePlanner.plan(Admission(DownloadCategory.MANUAL, DownloadOrigin.MANUAL, 50 * MB, 1.0), usage(fullSmart), fullSmart, config))
        assertTrue(StoragePlanner.planManual(50 * MB, usage(emptyList(), free = 1 * GB + 10 * MB), config) is PlanDecision.Reject)
    }

    @Test fun `reservations for queued downloads count against limits`() {
        val reserved = usage(emptyList()).withReservation(DownloadCategory.NEW_RELEASES, 195 * MB)
        val d = StoragePlanner.plan(Admission(DownloadCategory.NEW_RELEASES, DownloadOrigin.RELEVANT, 10 * MB, 0.8), reserved, emptyList(), config)
        assertTrue(d is PlanDecision.Reject)
    }

    @Test fun `cleanup suggestions skip protected items and explain the reason`() {
        val now = 100 * day
        val items = listOf(
            item(1, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 5 * MB).copy(downloadedAt = now - 30 * day),
            item(2, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 5 * MB, manual = true).copy(downloadedAt = now - 30 * day),
            item(3, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 5 * MB, plays = 4).copy(downloadedAt = now - 90 * day, lastPlayedAt = now - 70 * day),
            item(4, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 5 * MB, relevance = 0.9, plays = 1).copy(downloadedAt = now - 2 * day, lastPlayedAt = now - day)
        )
        val suggestions = StoragePlanner.cleanupSuggestions(items, config, now)
        assertEquals(setOf(1L, 3L), suggestions.map { it.item.id }.toSet())
        assertTrue(suggestions.first { it.item.id == 3L }.reason.contains("70 days"))
    }

    @Test fun `lowered quotas evict down to the new allocation`() {
        val items = (1..5L).map { item(it, DownloadCategory.DISCOVERY, DownloadOrigin.GENERAL, 100 * MB, relevance = it / 10.0) }
        val smaller = config.copy(discoveryQuotaBytes = 250 * MB)
        val evicted = StoragePlanner.overQuotaEvictions(items, usage(items), smaller)
        assertEquals(listOf(1L, 2L, 3L), evicted.map { it.id })
    }

    @Test fun `duplicates are found among downloads and against the user's library`() {
        val downloads = listOf(
            DuplicateFinder.DownloadedRef(1, "Song A", "X", "sha1", 11),
            DuplicateFinder.DownloadedRef(2, "Song A (Remastered 2011)", "X", "sha1", 12),
            DuplicateFinder.DownloadedRef(3, "Song B", "Y", "sha2", 13),
            DuplicateFinder.DownloadedRef(4, "Song B", "Y feat. Z", "sha3", 14),
            DuplicateFinder.DownloadedRef(5, "Song C", "W", "sha4", 15)
        )
        val local = listOf(DuplicateFinder.LocalRef(99, "Song C", "W"), DuplicateFinder.LocalRef(15, "Song C", "W"))
        val groups = DuplicateFinder.find(downloads, local)
        assertEquals(DuplicateFinder.Kind.IDENTICAL_FILES, groups.first { 1L in it.downloadIds }.kind)
        assertEquals(DuplicateFinder.Kind.SAME_SONG_DOWNLOADED_TWICE, groups.first { 3L in it.downloadIds }.kind)
        val owned = groups.first { 5L in it.downloadIds }
        assertEquals(DuplicateFinder.Kind.ALREADY_IN_LIBRARY, owned.kind)
        assertEquals(listOf(99L), owned.localIds)
    }

    @Test fun `config survives a database round trip and is sanitised`() {
        val c = config.copy(maxParallel = 99, priorityOrder = listOf(DownloadOrigin.GENERAL), discoveryQuotaBytes = 5 * GB).sanitized()
        assertEquals(StorageConfig.MAX_PARALLEL_LIMIT, c.maxParallel)
        assertEquals(DownloadOrigin.entries.size, c.priorityOrder.size)
        assertEquals(DownloadOrigin.GENERAL, c.priorityOrder.first())
        assertEquals(c.maxStorageBytes, c.discoveryQuotaBytes)
        assertEquals(c, c.toEntity().toDomain())
        assertFalse(StorageConfig().autoDownloads)
    }

    @Test fun `bytes are formatted for people`() {
        assertEquals("5 GB", formatBytes(5 * GB))
        assertEquals("2.5 GB", formatBytes(2_500 * MB))
        assertEquals("340 MB", formatBytes(340 * MB))
    }
}
