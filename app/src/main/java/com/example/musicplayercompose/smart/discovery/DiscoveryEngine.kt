package com.example.musicplayercompose.smart.discovery

import com.example.musicplayercompose.smart.core.Availability
import com.example.musicplayercompose.smart.core.DateSupport
import com.example.musicplayercompose.smart.core.DiscoveryCategory
import com.example.musicplayercompose.smart.core.LanguageDetector
import com.example.musicplayercompose.smart.core.OnlineTrack
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.data.DiscoveredSongEntity
import com.example.musicplayercompose.smart.data.DiscoveryDao
import com.example.musicplayercompose.smart.data.DownloadDao
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.data.TasteDao
import com.example.musicplayercompose.smart.data.joinList
import com.example.musicplayercompose.smart.library.LocalLibraryIndex
import com.example.musicplayercompose.smart.network.RateLimiter
import com.example.musicplayercompose.smart.network.parseYear
import com.example.musicplayercompose.smart.providers.DeezerProvider.Companion.toOnlineTrack
import com.example.musicplayercompose.smart.providers.ProviderRegistry
import com.example.musicplayercompose.smart.taste.Candidate
import com.example.musicplayercompose.smart.taste.RecommendationScorer
import com.example.musicplayercompose.smart.taste.ScoredCandidate
import com.example.musicplayercompose.smart.taste.TasteProfile
import com.example.musicplayercompose.smart.taste.TasteRepository
import com.example.musicplayercompose.smart.taste.WeightedArtist
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

sealed interface DiscoveryOutcome {
    data class Refreshed(val count: Int) : DiscoveryOutcome
    data object NoProfile : DiscoveryOutcome
    data class Failed(val message: String) : DiscoveryOutcome
}

/**
 * Smart Music Discovery (SRS 3.3). Builds candidates from Deezer (related artists, top tracks, new releases,
 * genre charts) and from download providers (free, licensed tracks matching the user's genres), scores them
 * with [RecommendationScorer] and stores the result as a new batch.
 */
@Singleton
class DiscoveryEngine @Inject constructor(
    private val deezer: DeezerApi,
    @Named("deezer") private val limiter: RateLimiter,
    private val providers: ProviderRegistry,
    private val taste: TasteRepository,
    private val tasteDao: TasteDao,
    private val dao: DiscoveryDao,
    private val downloads: DownloadDao,
    private val playlists: PlaylistImportDao,
    private val library: LocalLibraryIndex
) {
    suspend fun refresh(): DiscoveryOutcome {
        val profile = taste.currentProfile()
        if (profile.isEmpty) return DiscoveryOutcome.NoProfile

        // Songs the user already has (library, downloads) or already listens to (imported playlists) are never recommended.
        val known = HashSet<String>().apply {
            addAll(library.snapshot().keys)
            addAll(downloads.presentMatchKeys())
            playlists.allTracks().mapTo(this) { it.matchKey }
        }
        val dismissed = dao.dismissedKeys().toSet()

        val candidates = supervisorScope {
            val seeds = profile.topArtists(SEED_ARTISTS)
            val bySeed = seeds.map { seed -> async { runCatching { seedCandidates(seed, profile) }.getOrDefault(emptyList()) } }
            val language = async { runCatching { languageCandidates(profile) }.getOrDefault(emptyList()) }
            val free = async { runCatching { freeDownloadCandidates(profile) }.getOrDefault(emptyList()) }
            val pool = bySeed.awaitAll().flatten()
            val genre = runCatching { genreCandidates(profile, pool) }.getOrDefault(emptyList())
            pool + genre + language.await() + derivedLanguageCandidates(profile, pool) + free.await()
        }
        if (candidates.isEmpty()) return DiscoveryOutcome.Failed("Couldn't reach music discovery services. Check your connection.")

        val year = DateSupport.currentYear()
        val scored = candidates.mapNotNull { c -> RecommendationScorer.score(c, profile, known, dismissed, year) }
            .sortedByDescending { it.score }

        val shelves = scored.groupBy { it.candidate.category }
            .flatMap { (_, items) -> RecommendationScorer.diversify(items, maxPerArtist = 2, limit = SHELF_SIZE) }
        val daily = RecommendationScorer.daily(scored, DateSupport.epochDay())
        val result = shelves + daily

        persist(result)
        return DiscoveryOutcome.Refreshed(result.size)
    }

    private suspend fun persist(items: List<ScoredCandidate>) {
        val batch = System.currentTimeMillis()
        val ids = items.map { idOf(it) }
        val previous = dao.getAll(ids.distinct()).associateBy { it.id }
        val entities = items.map { s ->
            val c = s.candidate
            val id = idOf(s)
            val old = previous[id]
            DiscoveredSongEntity(
                id = id,
                category = c.category.name,
                provider = c.provider,
                providerTrackId = c.trackId,
                title = c.title,
                artist = c.artist,
                album = c.album,
                artworkUrl = c.artworkUrl,
                durationMs = c.durationMs,
                previewUrl = c.previewUrl,
                genres = joinList(c.genres),
                language = c.language,
                releaseYear = c.releaseYear,
                popularity = c.popularity,
                reason = s.reason,
                score = s.score,
                seedArtist = c.seedArtist,
                matchKey = c.matchKey,
                discoveredAt = batch,
                batchId = batch,
                feedback = old?.feedback ?: 0,
                availability = when {
                    c.downloadable -> Availability.DOWNLOADABLE.name
                    old != null -> old.availability
                    else -> Availability.UNKNOWN.name
                },
                availProvider = if (c.downloadable) c.provider else old?.availProvider,
                availTrackId = if (c.downloadable) c.trackId else old?.availTrackId,
                availCheckedAt = if (c.downloadable) batch else old?.availCheckedAt
            )
        }
        dao.insertAll(entities)
        dao.deleteOldBatches(batch)
    }

    private fun idOf(s: ScoredCandidate) = "${s.candidate.category.name}|${s.candidate.provider}:${s.candidate.trackId}"

    /** Related artists, the seed's own top tracks, its recent releases and low-popularity gems. */
    private suspend fun seedCandidates(seed: WeightedArtist, profile: TasteProfile): List<Candidate> {
        val artistId = deezerArtistId(seed) ?: return emptyList()
        val genres = seed.genres.ifEmpty { profile.topGenres(2).map { it.label } }
        val out = ArrayList<Candidate>()

        call { deezer.top(artistId, 6) }.forEach { t ->
            out += t.toCandidate(DiscoveryCategory.SIMILAR_PLAYLISTS, genres, seed.name, 1.0)
        }

        val cutoff = DateSupport.isoDateDaysAgo(NEW_RELEASE_DAYS)
        call { deezer.albums(artistId, 10) }
            .filter { a -> (a.releaseDate ?: "") > cutoff }
            .sortedByDescending { it.releaseDate }
            .take(2)
            .forEach { album ->
                call { deezer.albumTracks(album.id, 4) }.forEach { t ->
                    out += t.toCandidate(DiscoveryCategory.NEW_RELEASES, genres, seed.name, 1.0, album)
                }
            }

        call { deezer.related(artistId, 8) }.take(RELATED_PER_SEED).forEachIndexed { index, related ->
            val similarity = (1.0 - index * 0.12).coerceAtLeast(0.4)
            call { deezer.top(related.id, 4) }.forEach { t ->
                val similar = t.toCandidate(DiscoveryCategory.SIMILAR_ARTISTS, genres, seed.name, similarity)
                out += similar
                if ((similar.popularity ?: 100) <= RecommendationScorer.UNDERRATED_MAX_POPULARITY) {
                    out += similar.copy(category = DiscoveryCategory.UNDERRATED)
                }
            }
        }
        return out
    }

    /**
     * "Popular in your genres": the most popular tracks in the candidate pool that carry one of the user's top
     * genres, topped up with a plain Deezer search for the genre name. (Deezer's genre charts currently ignore
     * the genre, so they aren't used.)
     */
    private suspend fun genreCandidates(profile: TasteProfile, pool: List<Candidate>): List<Candidate> =
        profile.topGenres(3).flatMap { pref ->
            val fromPool = pool
                .filter { c -> c.genres.any { TextNormalizer.basic(it) == pref.key } && (c.popularity ?: 0) >= POPULAR_THRESHOLD }
                .sortedByDescending { it.popularity }
                .distinctBy { it.matchKey }
                .take(GENRE_SHELF_PER_GENRE)
            val searched = if (fromPool.size >= MIN_POOL_HITS) emptyList()
            else call { deezer.search(pref.label, 15, order = "RANKING") }
                .map { it.toCandidate(DiscoveryCategory.POPULAR_GENRE, listOf(pref.label), null, 0.0) }
            fromPool.map { it.copy(category = DiscoveryCategory.POPULAR_GENRE, genres = listOf(pref.label)) } + searched
        }

    private fun nonEnglishLanguages(profile: TasteProfile) =
        profile.topLanguages(3).filterNot { it.key == TextNormalizer.basic(LanguageDetector.ENGLISH) }.take(2)

    /** "<language> songs" works as a Deezer query (a bare language name mostly matches song titles). */
    private suspend fun languageCandidates(profile: TasteProfile): List<Candidate> =
        nonEnglishLanguages(profile).flatMap { lang ->
            val term = lang.label.substringBefore('/')
            call { deezer.search("$term songs", 15, order = "RANKING") }.map { t ->
                t.toCandidate(DiscoveryCategory.LANGUAGE, profile.topGenres(1).map { it.label }, null, 0.0)
                    .copy(language = lang.label)
            }
        }

    /** Pool songs whose detected language is one the user prefers. */
    private fun derivedLanguageCandidates(profile: TasteProfile, pool: List<Candidate>): List<Candidate> =
        nonEnglishLanguages(profile).flatMap { lang ->
            val parts = lang.label.split('/').map(TextNormalizer::basic).toSet()
            pool.filter { c -> c.language?.split('/')?.map(TextNormalizer::basic)?.any { it in parts } == true }
                .map { it.copy(category = DiscoveryCategory.LANGUAGE) }
        }

    /** Licensed, downloadable tracks tagged with the user's genres (Jamendo, Internet Archive). */
    private suspend fun freeDownloadCandidates(profile: TasteProfile): List<Candidate> {
        val tags = profile.topGenres(4).map { it.label }.ifEmpty { return emptyList() }
        return supervisorScope {
            providers.downloadProviders.map { p -> async { runCatching { p.byTags(tags, 12) }.getOrDefault(emptyList()) } }
                .awaitAll().flatten()
        }.filter { it.downloadable }.map { it.toCandidate(DiscoveryCategory.FREE_DOWNLOADS, tags) }
    }

    private suspend fun deezerArtistId(seed: WeightedArtist): Long? {
        tasteDao.getArtist(seed.key)?.deezerId?.let { return it }
        val found = call { deezer.searchArtist(seed.name, 3) }
            .firstOrNull { TextNormalizer.artistKey(it.name) == seed.key } ?: return null
        tasteDao.setArtistDeezer(seed.key, found.id, found.pictureMedium)
        return found.id
    }

    private suspend fun <T> call(block: suspend () -> DeezerList<T>): List<T> {
        val result = limiter.run { block() }
        return if (result.error != null) emptyList() else result.data
    }

    private fun DeezerTrack.toCandidate(
        category: DiscoveryCategory,
        genres: List<String>,
        seedArtist: String?,
        similarity: Double,
        album: DeezerAlbum? = null
    ): Candidate {
        val track = toOnlineTrack(album)
        return Candidate(
            provider = track.provider,
            trackId = track.trackId,
            title = track.title,
            artist = track.artist,
            album = track.album,
            artworkUrl = track.artworkUrl,
            durationMs = track.durationMs,
            previewUrl = track.previewUrl,
            genres = genres,
            language = LanguageDetector.detect(track.title, track.artist, track.album, genres),
            releaseYear = track.releaseYear ?: parseYear(album?.releaseDate),
            popularity = track.popularity,
            seedArtist = seedArtist,
            seedSimilarity = similarity,
            category = category,
            matchKey = track.matchKey
        )
    }

    private fun OnlineTrack.toCandidate(category: DiscoveryCategory, fallbackGenres: List<String>) = Candidate(
        provider = provider,
        trackId = trackId,
        title = title,
        artist = artist,
        album = album,
        artworkUrl = artworkUrl,
        durationMs = durationMs,
        previewUrl = previewUrl,
        genres = genres.ifEmpty { fallbackGenres },
        language = LanguageDetector.detect(title, artist, album, genres),
        releaseYear = releaseYear,
        popularity = popularity,
        category = category,
        matchKey = matchKey,
        downloadable = downloadable
    )

    private companion object {
        const val SEED_ARTISTS = 8
        const val RELATED_PER_SEED = 4
        const val SHELF_SIZE = 15
        const val NEW_RELEASE_DAYS = 365L
        const val POPULAR_THRESHOLD = 50
        const val GENRE_SHELF_PER_GENRE = 8
        const val MIN_POOL_HITS = 5
    }
}
