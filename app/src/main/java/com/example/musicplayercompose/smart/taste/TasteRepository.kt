package com.example.musicplayercompose.smart.taste

import com.example.musicplayercompose.smart.core.PreferenceType
import com.example.musicplayercompose.smart.core.TextNormalizer
import com.example.musicplayercompose.smart.data.DiscoveryDao
import com.example.musicplayercompose.smart.data.FavoriteArtistEntity
import com.example.musicplayercompose.smart.data.LibraryLinkDao
import com.example.musicplayercompose.smart.data.MusicPreferenceEntity
import com.example.musicplayercompose.smart.data.PlaylistImportDao
import com.example.musicplayercompose.smart.data.TasteDao
import com.example.musicplayercompose.smart.data.joinList
import com.example.musicplayercompose.smart.data.splitList
import com.example.musicplayercompose.smart.work.SmartWorkScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Persists the profile produced by [TasteEngine] and applies the user's corrections (SRS 3.2). */
@Singleton
class TasteRepository @Inject constructor(
    private val dao: TasteDao,
    private val playlists: PlaylistImportDao,
    private val library: LibraryLinkDao,
    private val discovery: DiscoveryDao,
    private val scheduler: SmartWorkScheduler
) {
    private val mutex = Mutex()

    val profile: Flow<TasteProfile> = combine(dao.observeArtists(), dao.observePreferences()) { a, p -> toProfile(a, p) }

    suspend fun currentProfile(): TasteProfile = toProfile(dao.getArtists(), dao.getPreferences())

    /** Recomputes learned weights from playlists, listening and feedback, preserving every manual correction. */
    suspend fun recompute(): TasteProfile = mutex.withLock {
        val generation = System.currentTimeMillis()
        val existingArtists = dao.getArtists().associateBy { it.nameKey }
        val existingPrefs = dao.getPreferences()
        val prefByKey = existingPrefs.associateBy { it.type to it.value }

        val tracks = playlists.allTracks().map { t ->
            TasteTrack(
                title = t.title,
                artists = splitList(t.artists),
                album = t.album,
                releaseYear = t.releaseYear,
                popularity = t.popularity,
                genres = splitList(t.genres),
                language = t.language,
                playlistId = t.playlistId
            )
        }
        val listening = library.listeningSignals().mapNotNull { row ->
            row.artist?.takeUnless { it.isBlank() || it == "<unknown>" }?.let { ListeningSignal(it, row.plays, row.favorites, row.genre) }
        }
        val feedback = discovery.songsWithFeedback().map { s ->
            FeedbackSignal(s.artist, splitList(s.genres), s.language, s.feedback)
        }
        val artistOverrides = existingArtists.values
            .filter { it.manual || it.pinned || it.excluded || it.adjustment != 0.0 }
            .associate { it.nameKey to ArtistOverride(it.name, it.adjustment, it.excluded, it.pinned, it.manual, splitList(it.genres)) }
        val preferenceOverrides = existingPrefs
            .filter { it.type != POPULARITY_TYPE && (it.manual || it.excluded || it.adjustment != 0.0) }
            .mapNotNull { p -> runCatching { PreferenceType.valueOf(p.type) }.getOrNull()?.let { (it to p.value) to PreferenceOverride(p.label, p.adjustment, p.excluded, p.manual) } }
            .toMap()
        val extraGenres = existingArtists.values.associate { it.nameKey to splitList(it.genres) }.filterValues { it.isNotEmpty() }
        val popularityPref = prefByKey[POPULARITY_TYPE to POPULARITY_VALUE]

        val profile = TasteEngine.build(
            tracks, listening, feedback, artistOverrides, preferenceOverrides, extraGenres,
            mainstreamAdjustment = popularityPref?.adjustment ?: 0.0
        )

        dao.upsertArtists(profile.artists.map { a ->
            val old = existingArtists[a.key]
            FavoriteArtistEntity(
                nameKey = a.key,
                name = a.name,
                spotifyId = old?.spotifyId,
                deezerId = old?.deezerId,
                imageUrl = old?.imageUrl,
                genres = joinList(a.genres.ifEmpty { splitList(old?.genres) }),
                occurrences = a.occurrences,
                weight = a.weight,
                adjustment = old?.adjustment ?: 0.0,
                pinned = old?.pinned ?: false,
                excluded = old?.excluded ?: false,
                manual = old?.manual ?: false,
                updatedAt = generation
            )
        })
        dao.zeroStaleArtists(generation)
        dao.deleteStaleArtists(generation)

        val prefs = (profile.genres + profile.languages + profile.decades).map { p ->
            val old = prefByKey[p.type.name to p.key]
            MusicPreferenceEntity(
                type = p.type.name, value = p.key, label = p.label, weight = p.weight, occurrences = p.occurrences,
                adjustment = old?.adjustment ?: 0.0, excluded = old?.excluded ?: false, manual = old?.manual ?: false,
                updatedAt = generation
            )
        } + MusicPreferenceEntity(
            type = POPULARITY_TYPE, value = POPULARITY_VALUE, label = "Mainstream",
            weight = profile.measuredMainstream ?: 0.5, occurrences = profile.trackCount,
            adjustment = popularityPref?.adjustment ?: 0.0, updatedAt = generation
        )
        dao.upsertPreferences(prefs)
        dao.zeroStalePreferences(generation)
        dao.deleteStalePreferences(generation)
        profile
    }

    // region user corrections — each schedules a debounced recommendation refresh

    suspend fun setArtistExcluded(key: String, excluded: Boolean) = edit { dao.setArtistExcluded(key, excluded) }
    suspend fun setArtistPinned(key: String, pinned: Boolean) = edit { dao.setArtistPinned(key, pinned) }
    suspend fun setArtistAdjustment(key: String, adjustment: Double) = edit { dao.setArtistAdjustment(key, adjustment.coerceIn(-1.0, 1.0)) }

    suspend fun addArtist(name: String) = edit {
        val key = TextNormalizer.artistKey(name)
        if (key.isEmpty()) return@edit
        val existing = dao.getArtist(key)
        if (existing != null) {
            dao.setArtistExcluded(key, false)
            dao.setArtistPinned(key, true)
        } else {
            dao.upsertArtists(listOf(FavoriteArtistEntity(nameKey = key, name = name.trim(), adjustment = 0.8, pinned = true, manual = true, updatedAt = System.currentTimeMillis())))
        }
    }

    /** "Not interested in this artist": works for artists the profile has never seen too. */
    suspend fun excludeArtistByName(name: String) = edit {
        val key = TextNormalizer.artistKey(name)
        if (key.isEmpty()) return@edit
        if (dao.getArtist(key) != null) dao.setArtistExcluded(key, true)
        else dao.upsertArtists(listOf(FavoriteArtistEntity(nameKey = key, name = name.trim(), excluded = true, manual = true, updatedAt = System.currentTimeMillis())))
    }

    suspend fun removeArtist(key: String) = edit {
        val existing = dao.getArtist(key) ?: return@edit
        if (existing.manual && existing.occurrences == 0) dao.deleteArtist(key) else dao.setArtistExcluded(key, true)
    }

    suspend fun setPreferenceExcluded(type: PreferenceType, key: String, excluded: Boolean) =
        edit { dao.setPreferenceExcluded(type.name, key, excluded) }

    suspend fun setPreferenceAdjustment(type: PreferenceType, key: String, adjustment: Double) =
        edit { dao.setPreferenceAdjustment(type.name, key, adjustment.coerceIn(-1.0, 1.0)) }

    suspend fun addPreference(type: PreferenceType, label: String) = edit {
        val key = TextNormalizer.basic(label)
        if (key.isEmpty()) return@edit
        val existing = dao.getPreferences().firstOrNull { it.type == type.name && it.value == key }
        if (existing != null) {
            dao.setPreferenceExcluded(type.name, key, false)
            dao.setPreferenceAdjustment(type.name, key, 0.5)
        } else {
            dao.upsertPreferences(listOf(MusicPreferenceEntity(type.name, key, TasteEngine.prettyLabel(label), 0.0, 0, adjustment = 0.8, manual = true, updatedAt = System.currentTimeMillis())))
        }
    }

    suspend fun removePreference(type: PreferenceType, key: String) = edit {
        val existing = dao.getPreferences().firstOrNull { it.type == type.name && it.value == key } ?: return@edit
        if (existing.manual && existing.occurrences == 0) dao.deletePreference(type.name, key) else dao.setPreferenceExcluded(type.name, key, true)
    }

    /** [target] is the desired mainstream share 0..1; stored as a correction on top of the measured value. */
    suspend fun setMainstreamTarget(target: Double) = edit {
        val current = dao.getPreferences().firstOrNull { it.type == POPULARITY_TYPE && it.value == POPULARITY_VALUE }
        val measured = current?.weight ?: 0.5
        if (current == null) {
            dao.upsertPreferences(listOf(MusicPreferenceEntity(POPULARITY_TYPE, POPULARITY_VALUE, "Mainstream", 0.5, 0, adjustment = target - 0.5, updatedAt = System.currentTimeMillis())))
        } else {
            dao.setPreferenceAdjustment(POPULARITY_TYPE, POPULARITY_VALUE, (target - measured).coerceIn(-1.0, 1.0))
        }
    }

    private suspend fun edit(block: suspend () -> Unit) {
        mutex.withLock { block() }
        scheduler.refreshSoon(reason = "taste corrected", delaySeconds = 20)
    }

    // endregion

    private fun toProfile(artists: List<FavoriteArtistEntity>, prefs: List<MusicPreferenceEntity>): TasteProfile {
        fun prefsOf(type: PreferenceType) = prefs.filter { it.type == type.name }.map {
            WeightedPreference(type, it.value, it.label, it.weight, it.occurrences, it.adjustment, it.excluded, it.manual)
        }.sortedByDescending { it.effective }
        val popularity = prefs.firstOrNull { it.type == POPULARITY_TYPE && it.value == POPULARITY_VALUE }
        return TasteProfile(
            artists = artists.map {
                WeightedArtist(it.nameKey, it.name, it.weight, it.occurrences, splitList(it.genres), it.adjustment, it.excluded, it.pinned, it.manual)
            }.sortedByDescending { it.effective },
            genres = prefsOf(PreferenceType.GENRE),
            languages = prefsOf(PreferenceType.LANGUAGE),
            decades = prefsOf(PreferenceType.DECADE),
            measuredMainstream = popularity?.weight,
            mainstreamAdjustment = popularity?.adjustment ?: 0.0,
            trackCount = popularity?.occurrences ?: 0,
            playlistCount = 0
        )
    }

    companion object {
        const val POPULARITY_TYPE = "POPULARITY"
        const val POPULARITY_VALUE = "mainstream"
    }
}
