package com.music.bitchord.data.stats

import android.content.Context
import com.music.bitchord.data.LanguageTrackFilter
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.spotify.LocalPlaylist
import com.music.bitchord.data.spotify.LocalPlaylistStore
import com.music.bitchord.playback.AudioCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p

/**
 * Persistent, device-local multi-signal listener taste engine.
 *
 * Combines:
 * 1. Saved Library & Imported Playlists (e.g., Spotify imported playlists, saved albums)
 *    as foundational taste anchors.
 * 2. Repeat Plays & High Completion (>= 75%): strong boost for tracks/artists played 2+ times.
 * 3. Favorites / Liked Songs: strongest positive signal (+5.0).
 * 4. Early Skips (< 20s): negative penalty (-2.5) suppressing disliked tracks/artists.
 */
object UserTasteEngine {

    private const val FILE_NAME = "user_taste_engine.json"
    private const val DECAY_HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000

    /** How strongly repeated plays of one artist are dampened logarithmically. */
    private const val ARTIST_REPEAT_DAMPENING = 0.35
    private val TITLE_NOISE_REGEX = Regex("""(?i)\s*[\[(](official video|official audio|lyrics|lyric video|audio|video|hq|hd|remastered|feat\.?[^\])]*|ft\.?[^\])]*)[\])]""")
    private val FEAT_SPLIT_REGEX = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+.*$""")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var file: File

    private var profile = TasteProfile()

    private val _tasteRevision = MutableStateFlow(0L)
    val tasteRevision: StateFlow<Long> = _tasteRevision.asStateFlow()

    /**
     * Revisions caused by something the listener just did on purpose — a
     * like, an un-like, a dislike, an early skip — as opposed to every taste
     * change (a track playing through, library anchors being ingested, a
     * backfill). This is the signal the Home shelves re-score on, debounced
     * so a burst of taps becomes one refresh; see [debouncedTasteActions].
     * Refreshing on [tasteRevision] instead would re-score after every
     * track that finished playing.
     */
    private val _tasteActionRevision = MutableStateFlow(0L)
    val tasteActionRevision: StateFlow<Long> = _tasteActionRevision.asStateFlow()

    private fun bumpTasteRevision(fromListenerAction: Boolean = false) {
        _tasteRevision.value++
        if (fromListenerAction) _tasteActionRevision.value++
    }

    @Volatile
    private var profileLoaded = false

    /** True once the persisted profile has been read (or found absent). */
    fun isProfileLoaded(): Boolean = profileLoaded

    /**
     * Waits (bounded) for the persisted profile so a first smart
     * generation never reads an empty profile and concludes the
     * listener has no favorite artists.
     */
    suspend fun awaitProfileLoaded(timeoutMs: Long = 3_000L) {
        if (profileLoaded) return
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            while (!profileLoaded) kotlinx.coroutines.delay(25L)
        }
    }

    fun init(context: Context) {
        file = File(context.filesDir, FILE_NAME)
        scope.launch {
            load()
            profileLoaded = true
            bumpTasteRevision()
            backfillFromListeningStats()
            val imported = LocalPlaylistStore.playlists.value
            if (imported.isNotEmpty()) {
                ingestLibraryAnchors(
                    likedSongs = emptyList(),
                    librarySongs = emptyList(),
                    importedPlaylists = imported,
                    savedShelves = emptyList(),
                )
            }
        }
    }

    private fun load() {
        if (!::file.isInitialized || !file.exists()) return
        runCatching {
            profile = json.decodeFromString<TasteProfile>(file.readText())
        }
    }

    private suspend fun backfillFromListeningStats() {
        val summary = runCatching {
            ListeningStats.summary(ReplayPeriod.ALL_TIME)
        }.getOrNull() ?: return
        var changed = false
        summary.songs.forEach { ranked ->
            if (ranked.plays <= 0) return@forEach
            val track = profile.tracks.getOrPut(ranked.song.videoId) {
                TasteTrackAffinity(
                    id = ranked.song.videoId,
                    title = ranked.song.title,
                    artist = ranked.song.artist,
                    album = ranked.song.albumName,
                    thumbnailUrl = ranked.song.thumbnailUrl,
                    durationSec = ranked.song.durationMillis().div(1000).toInt(),
                )
            }
            if (track.playCount == 0) {
                track.playCount = ranked.plays
                track.healthyListenCount = ranked.plays
                val repeatBonus = if (ranked.plays >= 2) ln1p(ranked.plays.toDouble()) * 1.6 else ln1p(ranked.plays.toDouble()) * 1.1
                track.score += repeatBonus + ln1p(ranked.ms.toDouble() / 60_000.0) * 0.15
                track.lastUpdatedAt = System.currentTimeMillis()
                updateArtistAffinity(ranked.song, track.score * 0.65)
                updateTagAffinity(ranked.song, track.score * 0.35)
                changed = true
            }
        }
        if (changed) {
            persist()
            bumpTasteRevision()
        }
    }

    /**
     * Ingests saved library songs, liked songs, imported playlists (e.g. Spotify),
     * and saved albums/artists as foundational taste anchors. Idempotent per anchor key.
     */
    @Synchronized
    fun ingestLibraryAnchors(
        likedSongs: List<Song> = emptyList(),
        librarySongs: List<Song> = emptyList(),
        importedPlaylists: List<LocalPlaylist> = emptyList(),
        savedShelves: List<HomeShelf> = emptyList(),
    ) {
        val now = System.currentTimeMillis()
        var changed = false

        fun anchorTrack(song: Song, trackDelta: Double, artistDelta: Double, isLiked: Boolean) {
            if (song.videoId.isBlank() && song.title.isBlank()) return
            val id = song.videoId.ifBlank { "sig:${trackSignature(song.title, song.artist)}" }
            val anchorKey = if (isLiked) "liked:$id" else "lib:$id"
            if (!profile.ingestedAnchors.add(anchorKey)) return

            val track = profile.tracks.getOrPut(id) {
                TasteTrackAffinity(
                    id = id,
                    title = song.title,
                    artist = song.artist,
                    album = song.albumName,
                    thumbnailUrl = song.thumbnailUrl,
                    durationSec = song.durationMillis().div(1000).toInt(),
                )
            }
            if (track.thumbnailUrl.isNullOrBlank()) track.thumbnailUrl = song.thumbnailUrl
            if (isLiked) track.explicitEngagementCount = maxOf(1, track.explicitEngagementCount)
            track.score = maxOf(track.score, decayed(track.score, track.lastUpdatedAt) + trackDelta)
            track.lastUpdatedAt = now
            updateArtistAffinity(song, artistDelta)
            updateTagAffinity(song, artistDelta * 0.45)
            changed = true
        }

        // 1. Liked Songs: strongest positive signal (+5.0)
        likedSongs.forEach { song ->
            anchorTrack(song, trackDelta = 5.0, artistDelta = 3.5, isLiked = true)
        }

        // 2. Saved Library Tracks (+3.0)
        librarySongs.forEach { song ->
            anchorTrack(song, trackDelta = 3.0, artistDelta = 2.2, isLiked = false)
        }

        // 3. Imported Playlists (e.g., Spotify imported playlists) (+2.8 track, +2.2 artist)
        importedPlaylists.forEach { playlist ->
            val playlistAnchor = "pl:${playlist.id}:${playlist.songs.size}"
            if (profile.ingestedAnchors.add(playlistAnchor)) {
                playlist.songs.forEach { song ->
                    anchorTrack(song, trackDelta = 2.8, artistDelta = 2.2, isLiked = false)
                }
            }
        }

        // 4. Saved Albums / Artists from Library shelves
        savedShelves.forEach { shelf ->
            shelf.items.forEach { item ->
                val isArtistItem = item.subtitle.equals("Artist", ignoreCase = true) ||
                    shelf.title.contains("artist", ignoreCase = true)
                val artistName = if (isArtistItem) {
                    item.title.trim()
                } else {
                    // Subtitle is often "Album • Artist" or "Artist • Year"
                    val parts = item.subtitle.split("•", "·", ",").map { it.trim() }
                    parts.firstOrNull {
                        it.isNotBlank() &&
                            !it.equals("Album", ignoreCase = true) &&
                            !it.equals("EP", ignoreCase = true) &&
                            !it.equals("Single", ignoreCase = true) &&
                            !it.equals("Playlist", ignoreCase = true) &&
                            !it.all(Char::isDigit)
                    }.orEmpty()
                }
                val key = normalizePrimaryArtist(artistName)
                if (key.isNotBlank() && profile.ingestedAnchors.add("shelf_artist:$key")) {
                    val affinity = profile.artists.getOrPut(key) {
                        TasteTagAffinity(key = key, label = artistName)
                    }
                    affinity.score = decayed(affinity.score, affinity.lastUpdatedAt) + if (isArtistItem) 3.5 else 2.0
                    affinity.lastUpdatedAt = now
                    affinity.playCount = maxOf(1, affinity.playCount)
                    changed = true
                }
            }
        }

        if (changed) {
            persist()
            bumpTasteRevision()
        }
    }

    @Synchronized
    fun recordListening(
        song: Song,
        playedMs: Long,
        durationMs: Long,
        countsAsPlay: Boolean,
    ) {
        if (song.videoId.isBlank() || playedMs <= 0L) return
        val now = System.currentTimeMillis()
        val duration = durationMs.takeIf { it > 0L } ?: song.durationMillis()
        val completion = if (duration > 0L) {
            (playedMs.toDouble() / duration.toDouble()).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val delta = when {
            // Completion first: a short track played through is a listen,
            // not a skip, however few seconds it lasted.
            completion >= 0.75 -> 3.0
            playedMs < 20_000L && completion < 0.40 -> -2.5
            completion >= 0.40 -> 1.0
            else -> 0.0
        }

        val track = profile.tracks.getOrPut(song.videoId) {
            TasteTrackAffinity(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                album = song.albumName,
                thumbnailUrl = song.thumbnailUrl,
                durationSec = duration.div(1000).toInt(),
            )
        }
        track.title = song.title
        track.artist = song.artist
        track.album = song.albumName
        track.thumbnailUrl = song.thumbnailUrl
        track.durationSec = duration.div(1000).toInt()

        // Strong boost for repeat plays (2+ plays) and high completion (>= 75%)
        val repeatBoost = if (countsAsPlay && track.playCount >= 1) {
            ln(track.playCount + 1.0) * if (completion >= 0.75) 0.85 else 0.45
        } else {
            0.0
        }
        track.score = decayed(track.score, track.lastUpdatedAt) + delta + repeatBoost
        track.lastUpdatedAt = now
        if (countsAsPlay) track.playCount++
        if (completion >= 0.40 || playedMs >= 90_000L) track.healthyListenCount++

        val artistDelta = if (delta < 0.0) {
            -1.5
        } else {
            delta * 0.65 + repeatBoost * 0.45
        }
        updateArtistAffinity(song, artistDelta)
        updateTagAffinity(song, delta * 0.35 + repeatBoost * 0.15)
        persist()
        // An early skip (the negative-delta branch) is a deliberate action;
        // a track playing through is not, and must not re-score the shelves
        // after every song.
        bumpTasteRevision(fromListenerAction = delta < 0.0)
    }

    @Synchronized
    fun recordExplicitEngagement(song: Song) {
        if (song.videoId.isBlank()) return
        val now = System.currentTimeMillis()
        val track = profile.tracks.getOrPut(song.videoId) {
            TasteTrackAffinity(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                album = song.albumName,
                thumbnailUrl = song.thumbnailUrl,
                durationSec = song.durationMillis().div(1000).toInt(),
            )
        }
        track.title = song.title
        track.artist = song.artist
        track.album = song.albumName
        track.thumbnailUrl = song.thumbnailUrl
        track.explicitEngagementCount++
        track.score = decayed(track.score, track.lastUpdatedAt) + 5.0
        track.lastUpdatedAt = now
        updateArtistAffinity(song, 3.5)
        updateTagAffinity(song, 1.75)
        persist()
        bumpTasteRevision(fromListenerAction = true)
    }

    fun recordExplicitEngagement(videoId: String) {
        if (videoId.isBlank()) return
        scope.launch {
            val song = runCatching {
                AudioCache.cachedSongs().firstOrNull { it.song.videoId == videoId }?.song
            }.getOrNull() ?: runCatching {
                ListeningStats.summary(ReplayPeriod.ALL_TIME)
                    .songs.firstOrNull { it.song.videoId == videoId }?.song
            }.getOrNull()
            song?.let { recordExplicitEngagement(it) }
        }
    }

    /**
     * A dislike is the strongest negative signal: the track is excluded
     * from recommendations outright and its artist/language affinity is
     * demoted. Previously dislikes were never recorded into taste at all.
     */
    @Synchronized
    fun recordNegativeEngagement(song: Song) {
        if (song.videoId.isBlank()) return
        val now = System.currentTimeMillis()
        profile.dislikedIds.add(song.videoId)
        val track = profile.tracks.getOrPut(song.videoId) {
            TasteTrackAffinity(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                album = song.albumName,
                thumbnailUrl = song.thumbnailUrl,
            )
        }
        track.score = decayed(track.score, track.lastUpdatedAt) - 8.0
        track.explicitEngagementCount = 0
        track.lastUpdatedAt = now
        profile.ingestedAnchors.remove("liked:${song.videoId}")
        updateArtistAffinity(song, -3.0)
        updateTagAffinity(song, -1.5)
        persist()
        bumpTasteRevision(fromListenerAction = true)
    }

    fun recordNegativeEngagement(videoId: String) {
        if (videoId.isBlank()) return
        scope.launch {
            val song = findKnownSong(videoId)
            if (song != null) {
                recordNegativeEngagement(song)
            } else {
                synchronized(this@UserTasteEngine) {
                    profile.dislikedIds.add(videoId)
                    persist()
                    bumpTasteRevision(fromListenerAction = true)
                }
            }
        }
    }

    /** Un-liking removes the like anchor and its boost instead of keeping it forever. */
    @Synchronized
    fun removeExplicitEngagement(videoId: String) {
        if (videoId.isBlank()) return
        val removedAnchor = profile.ingestedAnchors.remove("liked:$videoId")
        val track = profile.tracks[videoId]
        if (track != null && (removedAnchor || track.explicitEngagementCount > 0)) {
            track.explicitEngagementCount = 0
            track.score = decayed(track.score, track.lastUpdatedAt) - 5.0
            track.lastUpdatedAt = System.currentTimeMillis()
        }
        persist()
        bumpTasteRevision(fromListenerAction = true)
    }

    @Synchronized
    fun dislikedIds(): Set<String> = profile.dislikedIds.toSet()

    private suspend fun findKnownSong(videoId: String): Song? =
        runCatching {
            AudioCache.cachedSongs().firstOrNull { it.song.videoId == videoId }?.song
        }.getOrNull() ?: runCatching {
            ListeningStats.summary(ReplayPeriod.ALL_TIME)
                .songs.firstOrNull { it.song.videoId == videoId }?.song
        }.getOrNull() ?: synchronized(this) {
            profile.tracks[videoId]?.let {
                Song(it.id, it.title, it.artist, it.thumbnailUrl, albumName = it.album)
            }
        }

    /**
     * Cold-start anchors from the device itself: downloaded/cached/local
     * tracks are taste evidence even with no account history, so an
     * offline-heavy regional listener is not treated as a stranger.
     */
    @Synchronized
    fun ingestDeviceAnchors(songs: List<Song>) {
        if (songs.isEmpty()) return
        var changed = false
        songs.take(80).forEach { song ->
            val id = song.videoId.ifBlank { "sig:${trackSignature(song.title, song.artist)}" }
            if (!profile.ingestedAnchors.add("device:$id")) return@forEach
            val track = profile.tracks.getOrPut(id) {
                TasteTrackAffinity(
                    id = id,
                    title = song.title,
                    artist = song.artist,
                    album = song.albumName,
                    thumbnailUrl = song.thumbnailUrl,
                    durationSec = song.durationMillis().div(1000).toInt(),
                )
            }
            track.score = maxOf(track.score, decayed(track.score, track.lastUpdatedAt) + 1.5)
            track.lastUpdatedAt = System.currentTimeMillis()
            updateArtistAffinity(song, 1.0)
            updateTagAffinity(song, 0.6)
            changed = true
        }
        if (changed) {
            persist()
            bumpTasteRevision()
        }
    }

    /** Immutable taste evidence for [com.music.bitchord.playback.smart.RecommendationScorer]. */
    @Synchronized
    fun tasteSnapshot(
        recentlySkippedIds: Set<String> = emptySet(),
    ): com.music.bitchord.playback.smart.RecommendationScorer.TasteSnapshot {
        val allowed = allowedLanguages()
        return com.music.bitchord.playback.smart.RecommendationScorer.TasteSnapshot(
            trackScores = profile.tracks.mapValues {
                decayed(it.value.score, it.value.lastUpdatedAt)
            },
            artistScores = profile.artists.mapValues {
                decayed(it.value.score, it.value.lastUpdatedAt)
            },
            languageScores = profile.languages.mapValues {
                decayed(it.value.score, it.value.lastUpdatedAt)
            },
            playCounts = profile.tracks.mapValues { it.value.playCount },
            likedIds = profile.tracks.values
                .filter { it.explicitEngagementCount > 0 }
                .mapTo(HashSet()) { it.id },
            dislikedIds = profile.dislikedIds.toSet(),
            recentlySkippedIds = recentlySkippedIds,
            primaryLanguage = allowed.firstOrNull()?.takeIf { it != "global" },
            allowedLanguages = allowed,
        )
    }

    @Synchronized
    fun isEligibleMixSeed(song: Song): Boolean {
        val track = profile.tracks[song.videoId] ?: return false
        return track.explicitEngagementCount > 0 ||
            (track.playCount >= 2 && track.healthyListenCount > 0) ||
            decayed(track.score, track.lastUpdatedAt) >= 2.5
    }

    @Synchronized
    fun eligibleMixSeeds(songs: List<Song>): List<Song> =
        songs.filter(::isEligibleMixSeed)

    @Synchronized
    fun affinityFor(song: Song): Double {
        val track = profile.tracks[song.videoId]
        val trackScore = track?.let {
            decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.45
        } ?: 0.0
        val artistScore = profile.artists[normalizePrimaryArtist(song.artist)]?.let {
            decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.30
        } ?: 0.0
        val languageScore = languageTags(song).sumOf { tag ->
            profile.languages[tag]?.let {
                decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.15
            } ?: 0.0
        }
        val vibeScore = vibeTags(song).sumOf { tag ->
            profile.vibes[tag]?.let {
                decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.10
            } ?: 0.0
        }
        return trackScore + artistScore * 0.80 + languageScore * 0.45 + vibeScore * 0.35
    }

    @Synchronized
    fun topAffinitySongs(limit: Int): List<Song> =
        profile.tracks.values
            .filter { it.score > 0.0 && !it.id.startsWith("sig:") }
            .sortedByDescending { affinityForStored(it) }
            .distinctBy { trackSignature(it.title, it.artist) }
            .take(limit.coerceAtLeast(0))
            .map { track ->
                Song(
                    videoId = track.id,
                    title = track.title,
                    artist = track.artist,
                    thumbnailUrl = track.thumbnailUrl,
                    durationText = track.durationSec.takeIf { it > 0 }?.let { seconds ->
                        "${seconds / 60}:${"%02d".format(seconds % 60)}"
                    },
                    albumName = track.album,
                )
            }

    /**
     * Builds a history pool from repeat plays, device recents, and affinity
     * tracks (including liked and saved-library anchors), interleaved by artist.
     */
    @Synchronized
    fun recommendationHistorySongs(limit: Int = 48): List<Song> {
        if (limit <= 0) return emptyList()

        val sources = listOf(
            topPlayedSongs(limit * 2, minPlays = 1),
            RecentPlays.frequentSongs(limit * 2),
            RecentPlays.songs.value,
            topAffinitySongs(limit * 2),
        )
        val byArtist = LinkedHashMap<String, ArrayDeque<Song>>()
        val seenIds = HashSet<String>()
        val seenSignatures = HashSet<String>()
        sources.forEach { songs ->
            songs.forEach songLoop@{ song ->
                if (song.videoId.isBlank() || !seenIds.add(song.videoId)) return@songLoop
                val signature = trackSignature(song.title, song.artist)
                if (!signature.startsWith("|") && !seenSignatures.add(signature)) return@songLoop
                val artist = normalizePrimaryArtist(song.artist).ifBlank { "unknown:${song.videoId}" }
                byArtist.getOrPut(artist) { ArrayDeque() }.addLast(song)
            }
        }

        val result = ArrayList<Song>(limit)
        while (result.size < limit) {
            var added = false
            byArtist.values.forEach { songs ->
                if (result.size < limit && songs.isNotEmpty()) {
                    result += songs.removeFirst()
                    added = true
                }
            }
            if (!added) break
        }
        return result
    }

    @Synchronized
    fun topPlayedSongs(limit: Int, minPlays: Int = 2): List<Song> =
        profile.tracks.values
            .filter {
                !it.id.startsWith("sig:") &&
                    it.score > 0.0 &&
                    (it.playCount >= minPlays || it.explicitEngagementCount > 0)
            }
            .sortedByDescending { affinityForStored(it) + it.playCount * 1.5 }
            .distinctBy { trackSignature(it.title, it.artist) }
            .take(limit.coerceAtLeast(0))
            .map { track ->
                Song(
                    videoId = track.id,
                    title = track.title,
                    artist = track.artist,
                    thumbnailUrl = track.thumbnailUrl,
                    durationText = track.durationSec.takeIf { it > 0 }?.let { seconds ->
                        "${seconds / 60}:${"%02d".format(seconds % 60)}"
                    },
                    albumName = track.album,
                )
            }

    @Synchronized
    fun topArtists(limit: Int): List<TasteTagAffinity> =
        profile.artists.values
            .filter {
                it.key.isNotBlank() &&
                    !it.key.equals("unknown artist", ignoreCase = true) &&
                    !it.key.equals("various artists", ignoreCase = true) &&
                    decayed(it.score, it.lastUpdatedAt) > 0.0
            }
            .sortedByDescending {
                decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.4
            }
            .take(limit.coerceAtLeast(0))

    @Synchronized
    fun topArtistNames(limit: Int): List<String> =
        topArtists(limit).map { it.label }

    @Synchronized
    fun topNArtistKeys(n: Int = 5): Set<String> =
        topArtists(n).mapTo(HashSet()) { it.key }

    @Synchronized
    fun topLanguages(): Set<String> =
        profile.languages.values
            .filter { decayed(it.score, it.lastUpdatedAt) > 0.0 }
            .sortedByDescending { decayed(it.score, it.lastUpdatedAt) }
            .mapTo(HashSet()) { it.key }

    /**
     * The languages this listener actually plays, strongest first.
     *
     * Only evidence counts: a language enters the set when it has a positive
     * play count or a positive decayed score. A listener whose plays are all
     * unattributable ("global") gets that single marker back, which keeps the
     * regional filter active without letting every unknown title through.
     *
     * An empty answer means nothing is known yet, and callers must not filter.
     */
    @Synchronized
    fun allowedLanguages(): Set<String> {
        val evidenced = profile.languages.values
            .filter { it.key.isNotBlank() && it.key != "global" }
            .filter { it.playCount > 0 || decayed(it.score, it.lastUpdatedAt) > 0.0 }
            .sortedByDescending { decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) }
            .mapTo(LinkedHashSet()) { it.key }
        if (evidenced.isNotEmpty()) return evidenced

        // No attributable language, but the profile is not empty: the listener
        // has global-only evidence. The marker keeps regional charts out of the
        // generated shelves while every unattributed card still passes.
        val global = profile.languages["global"]
        val hasGlobalEvidence = global != null &&
            (global.playCount > 0 || decayed(global.score, global.lastUpdatedAt) > 0.0)
        return if (hasGlobalEvidence) setOf("global") else emptySet()
    }

    /** True when [song] belongs to a language the listener actually plays. */
    @Synchronized
    fun isLanguageAllowed(song: Song): Boolean =
        isLanguageAllowed(song.title, song.artist, song.albumName)

    /** True when the given text belongs to an allowed language (or is global). */
    @Synchronized
    fun isLanguageAllowed(title: String, artist: String?, subtitle: String? = null): Boolean =
        LanguageTrackFilter.isAllowedFor(allowedLanguages(), title, artist, subtitle)

    /** The user's strongest language, for queries and labels. */
    @Synchronized
    fun primaryLanguage(): String? = allowedLanguages().firstOrNull()

    @Synchronized
    fun topVibes(limit: Int = 5): List<String> =
        profile.vibes.values
            .filter { decayed(it.score, it.lastUpdatedAt) > 0.0 }
            .sortedByDescending { decayed(it.score, it.lastUpdatedAt) }
            .take(limit)
            .map { it.key }

    @Synchronized
    fun knownTrackIds(): Set<String> =
        profile.tracks.keys.filterNot { it.startsWith("sig:") }.toHashSet()

    @Synchronized
    fun knownTrackSignatures(): Set<String> =
        profile.tracks.values.mapTo(HashSet()) { trackSignature(it.title, it.artist) }

    fun normalizePrimaryArtist(artist: String): String =
        artist
            .substringBefore(",")
            .substringBefore("&")
            .substringBefore(" x ")
            .substringBefore(" X ")
            .replace(FEAT_SPLIT_REGEX, "")
            .lowercase(Locale.ROOT)
            .trim()

    fun normalizeTitle(title: String): String =
        title
            .replace(TITLE_NOISE_REGEX, "")
            .replace(Regex("""\s+"""), " ")
            .lowercase(Locale.ROOT)
            .trim()

    fun trackSignature(title: String, artist: String): String =
        "${normalizeTitle(title)}|${normalizePrimaryArtist(artist)}"

    private fun updateArtistAffinity(song: Song, delta: Double) {
        val rawArtists = song.artist.split(",", "&")
            .map { it.replace(FEAT_SPLIT_REGEX, "").trim() }
            .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
        val primary = rawArtists.firstOrNull() ?: return
        val now = System.currentTimeMillis()
        rawArtists.forEachIndexed { idx, name ->
            val key = name.lowercase(Locale.ROOT)
            val weight = if (idx == 0) 1.0 else 0.45
            val affinity = profile.artists.getOrPut(key) {
                TasteTagAffinity(key = key, label = name)
            }
            // Logarithmic dampening: the tenth play of one artist must not
            // count ten times as much as the first, or one artist wins every
            // ranking in the app and the Home feed becomes their discography.
            // Penalties are left undamped — a skipped artist should not get
            // cheaper to skip by having been skipped before.
            val dampening = if (delta > 0.0) {
                1.0 + ARTIST_REPEAT_DAMPENING * ln1p(affinity.playCount.toDouble())
            } else {
                1.0
            }
            affinity.score = decayed(affinity.score, affinity.lastUpdatedAt) + (delta * weight / dampening)
            affinity.lastUpdatedAt = now
            if (delta > 0) affinity.playCount++
        }
        // Keep primary artist label fresh
        profile.artists[primary.lowercase(Locale.ROOT)]?.let {
            if (it.label.isBlank()) it.label = primary
        }
    }

    /** Mood/genre words this track reads as, for artist-targeted radio searches. */
    @Synchronized
    fun moodKeywords(song: Song): List<String> = vibeTags(song).toList()

    private fun updateTagAffinity(song: Song, delta: Double) {
        val now = System.currentTimeMillis()
        // Learn artist -> language from attributable plays, so the same
        // artist's romanized tracks attribute correctly later.
        LanguageTrackFilter.detectLanguage(song.title, song.artist, song.albumName)
            ?.let { language ->
                val artistKey = normalizePrimaryArtist(song.artist)
                if (artistKey.isNotBlank()) profile.artistLanguages[artistKey] = language
            }
        languageTags(song).forEach { tag ->
            val affinity = profile.languages.getOrPut(tag) {
                TasteTagAffinity(key = tag, label = tag)
            }
            affinity.score = decayed(affinity.score, affinity.lastUpdatedAt) + delta
            affinity.lastUpdatedAt = now
            if (delta > 0) affinity.playCount++
        }
        vibeTags(song).forEach { tag ->
            val affinity = profile.vibes.getOrPut(tag) {
                TasteTagAffinity(key = tag, label = tag)
            }
            affinity.score = decayed(affinity.score, affinity.lastUpdatedAt) + delta
            affinity.lastUpdatedAt = now
            if (delta > 0) affinity.playCount++
        }
    }

    private fun affinityForStored(track: TasteTrackAffinity): Double {
        val trackScore = decayed(track.score, track.lastUpdatedAt) +
            ln1p(track.playCount.toDouble()) * 0.45
        val artistScore = profile.artists[normalizePrimaryArtist(track.artist)]?.let {
            decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.30
        } ?: 0.0
        return trackScore + artistScore * 0.80
    }

    private fun persist() {
        if (!::file.isInitialized) return
        val snapshot = profile.copy(
            tracks = profile.tracks.toMutableMap(),
            artists = profile.artists.toMutableMap(),
            languages = profile.languages.toMutableMap(),
            vibes = profile.vibes.toMutableMap(),
            ingestedAnchors = profile.ingestedAnchors.toMutableSet(),
            dislikedIds = profile.dislikedIds.toMutableSet(),
            artistLanguages = profile.artistLanguages.toMutableMap(),
        )
        scope.launch {
            runCatching {
                file.writeText(json.encodeToString(snapshot))
            }
        }
    }

    private fun decayed(score: Double, lastUpdatedAt: Long): Double {
        if (score <= 0.0 || lastUpdatedAt <= 0L) return score
        val age = (System.currentTimeMillis() - lastUpdatedAt).coerceAtLeast(0L)
        val factor = exp(-ln(2.0) * age.toDouble() / DECAY_HALF_LIFE_MS)
        return score * factor
    }

    private fun languageTags(song: Song): Set<String> {
        val language = LanguageTrackFilter.detectLanguage(song.title, song.artist, song.albumName)
            ?: profile.artistLanguages[normalizePrimaryArtist(song.artist)]
        // An unattributed track is global: it says nothing about which regional
        // industry the listener wants, and must not be read as one of them.
        return setOf(language ?: "global")
    }

    /** Language learned for [artist] from attributable plays, if any. */
    @Synchronized
    fun artistLanguage(artist: String): String? =
        profile.artistLanguages[normalizePrimaryArtist(artist)]

    private fun vibeTags(song: Song): Set<String> {
        val text = "${song.title} ${song.artist} ${song.albumName.orEmpty()}".lowercase(Locale.ROOT)
        return VIBE_TAGS.filter { (_, keywords) ->
            keywords.any { text.contains(it) }
        }.map { it.first }.toSet()
    }

    private val VIBE_TAGS = listOf(
        "acoustic" to listOf("acoustic", "unplugged"),
        "ambient" to listOf("ambient", "atmospheric"),
        "band rock" to listOf("bengali band", "bangla band", "bangla rock", "bengali rock", "artcell", "fossils", "warfaze"),
        "classical" to listOf("classical", "orchestra", "symphony"),
        "dance" to listOf("dance", "club", "party"),
        "electronic" to listOf("electronic", "edm", "synth"),
        "folk" to listOf("folk", "baul"),
        "ghazal" to listOf("ghazal"),
        "hip-hop" to listOf("hip-hop", "hip hop", "rap", "rapper"),
        "instrumental" to listOf("instrumental", "karaoke"),
        "indie" to listOf("indie", "independent"),
        "jazz" to listOf("jazz", "blues"),
        "lo-fi" to listOf("lofi", "lo-fi", "lo fi"),
        "metal" to listOf("metal", "hard rock"),
        "pop" to listOf("pop"),
        "romantic" to listOf("romantic", "love", "duet"),
        "rock" to listOf("rock"),
        "sad" to listOf("sad", "heartbreak", "melancholy"),
        "soulful" to listOf("soulful", "soul"),
        "sufi" to listOf("sufi", "qawwali"),
        "upbeat" to listOf("upbeat", "happy", "energy"),
    )

    @Serializable
    private data class TasteProfile(
        val tracks: MutableMap<String, TasteTrackAffinity> = mutableMapOf(),
        val artists: MutableMap<String, TasteTagAffinity> = mutableMapOf(),
        val languages: MutableMap<String, TasteTagAffinity> = mutableMapOf(),
        val vibes: MutableMap<String, TasteTagAffinity> = mutableMapOf(),
        val ingestedAnchors: MutableSet<String> = mutableSetOf(),
        val dislikedIds: MutableSet<String> = mutableSetOf(),
        val artistLanguages: MutableMap<String, String> = mutableMapOf(),
    )

    @Serializable
    data class TasteTrackAffinity(
        val id: String,
        var title: String,
        var artist: String,
        var album: String? = null,
        var thumbnailUrl: String? = null,
        var durationSec: Int = 0,
        var score: Double = 0.0,
        var lastUpdatedAt: Long = 0L,
        var playCount: Int = 0,
        var healthyListenCount: Int = 0,
        var explicitEngagementCount: Int = 0,
    )

    @Serializable
    data class TasteTagAffinity(
        val key: String,
        var label: String,
        var score: Double = 0.0,
        var lastUpdatedAt: Long = 0L,
        var playCount: Int = 0,
    )
}
