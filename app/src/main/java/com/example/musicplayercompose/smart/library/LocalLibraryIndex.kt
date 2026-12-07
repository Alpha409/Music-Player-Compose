package com.example.musicplayercompose.smart.library

import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.data.LibraryLinkDao
import com.example.musicplayercompose.smart.data.LocalSongKeyRow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

class LibrarySnapshot(val songs: List<LocalSongKeyRow>) {
    val byKey: Map<String, List<LocalSongKeyRow>> = songs.groupBy { TextNormalizer.matchKey(it.title, it.artist) }
    val keys: Set<String> get() = byKey.keys

    fun contains(matchKey: String): Boolean = matchKey in byKey
}

/**
 * Normalised keys of every song in the user's local library, so discovery and downloads never propose a song
 * the user already owns (SRS 3.3 / 3.7). Rebuilt when the library size changes or the cache ages out.
 */
@Singleton
class LocalLibraryIndex @Inject constructor(private val dao: LibraryLinkDao) {
    private val mutex = Mutex()
    private var cached: LibrarySnapshot? = null
    private var cachedAt = 0L

    suspend fun snapshot(): LibrarySnapshot = mutex.withLock {
        val current = cached
        if (current != null && System.currentTimeMillis() - cachedAt < TTL_MS) return@withLock current
        LibrarySnapshot(dao.localSongs()).also {
            cached = it
            cachedAt = System.currentTimeMillis()
        }
    }

    fun invalidate() {
        cached = null
    }

    private companion object {
        const val TTL_MS = 2 * 60_000L
    }
}
