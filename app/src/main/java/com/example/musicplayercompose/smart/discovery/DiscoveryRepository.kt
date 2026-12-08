package com.example.musicplayercompose.smart.discovery

import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.data.DiscoveredSongEntity
import com.example.musicplayercompose.smart.data.DiscoveryDao
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.data.TasteDao
import com.example.musicplayercompose.smart.data.joinList
import com.example.musicplayercompose.smart.data.splitList
import com.example.musicplayercompose.smart.network.RateLimiter
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.taste.TasteProfile
import com.example.musicplayercompose.smart.work.SmartWorkScheduler
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class DiscoveryRepository @Inject constructor(
    private val dao: DiscoveryDao,
    private val scheduler: SmartWorkScheduler
) {
    val songs: Flow<List<DiscoveredSongEntity>> = dao.observeCurrent()

    suspend fun like(song: DiscoveredSongEntity) = feedback(song, 1)
    suspend fun dismiss(song: DiscoveredSongEntity) = feedback(song, -1)
    suspend fun clearFeedback(song: DiscoveredSongEntity) = feedback(song, 0)

    private suspend fun feedback(song: DiscoveredSongEntity, value: Int) {
        dao.setFeedback(song.matchKey, value)
        // Feedback reshapes the profile; refresh after a pause so several taps coalesce.
        scheduler.refreshSoon(reason = "recommendation feedback", delaySeconds = 60)
    }
}

/**
 * Answers "is there an authorised download for this song?" for recommendations and playlist tracks, caching
 * the answer on both tables by match key (SRS 3.4: finding a song and being allowed to download it differ).
 */
@Singleton
class AvailabilityChecker @Inject constructor(
    private val providers: ProviderRegistry,
    private val discovery: DiscoveryDao,
    private val playlists: PlaylistImportDao
) {
    suspend fun check(title: String, artist: String?, durationMs: Long?): OnlineTrack? {
        val match = providers.findDownloadable(title, artist, durationMs)
        val key = TextNormalizer.matchKey(title, artist)
        val now = System.currentTimeMillis()
        val availability = if (match != null) Availability.DOWNLOADABLE else Availability.UNAVAILABLE
        discovery.setAvailability(key, availability.name, match?.provider, match?.trackId, now)
        playlists.setAvailability(key, availability.name, match?.provider, match?.trackId, now)
        return match
    }

    /** Re-creates the downloadable track from a cached match without another search. */
    suspend fun cached(provider: String?, trackId: String?, title: String, artist: String, album: String?, artworkUrl: String?, durationMs: Long?): OnlineTrack? {
        if (provider == null || trackId == null) return null
        val p = providers.get(provider)?.takeIf { it.supportsDownloads && it.isEnabled } ?: return null
        return OnlineTrack(
            provider = p.id, providerName = p.displayName, trackId = trackId, title = title, artist = artist,
            album = album, artworkUrl = artworkUrl, durationMs = durationMs, downloadable = true
        )
    }
}

/** Fills missing artist genres from MusicBrainz tags (1 request/second, no key). */
@Singleton
class ArtistEnricher @Inject constructor(
    private val musicBrainz: MusicBrainzApi,
    @Named("musicbrainz") private val limiter: RateLimiter,
    private val tasteDao: TasteDao
) {
    suspend fun enrich(profile: TasteProfile, max: Int = 12): Int {
        var enriched = 0
        val targets = profile.topArtists(40).filter { it.genres.isEmpty() }.take(max)
        for (artist in targets) {
            val safeName = artist.name.replace("\"", " ").replace("\\", " ")
            val response = runCatching { limiter.run { musicBrainz.searchArtist("artist:\"$safeName\"", limit = 3) } }.getOrNull() ?: continue
            val best = response.artists.firstOrNull { (it.score ?: 0) >= 90 && TextNormalizer.artistKey(it.name) == artist.key } ?: continue
            val tags = (best.genres + best.tags).filter { it.count > 0 && it.name.isNotBlank() }
                .sortedByDescending { it.count }.map { it.name.lowercase() }.distinct().take(5)
            if (tags.isNotEmpty() && splitList(tasteDao.getArtist(artist.key)?.genres).isEmpty()) {
                tasteDao.setArtistGenres(artist.key, joinList(tags))
                enriched++
            }
        }
        return enriched
    }
}
