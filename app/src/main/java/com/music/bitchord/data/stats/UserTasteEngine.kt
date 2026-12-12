package com.music.bitchord.data.stats

import android.content.Context
import com.music.bitchord.data.LanguageTrackFilter
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.playback.AudioCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
 * Persistent, device-local listener affinity.
 *
 * Every listen updates track, artist, language/region and vibe affinity. Scores
 * decay exponentially, while play count and explicit engagement keep all-time
 * favorites visible. The same object also owns the strict mix-seed eligibility
 * and "Because You Played" rotation state.
 */
object UserTasteEngine {

    private const val FILE_NAME = "user_taste_engine.json"
    private const val DECAY_HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000
    private const val ROTATION_INTERVAL_MS = 600_000L
    private const val ANCHOR_HISTORY_SIZE = 6

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var file: File

    private var profile = TasteProfile()

    private val _tasteRevision = MutableStateFlow(0L)
    val tasteRevision: StateFlow<Long> = _tasteRevision.asStateFlow()

    private val _becauseYouPlayTrigger = MutableStateFlow(0L)
    val becauseYouPlayTrigger: StateFlow<Long> = _becauseYouPlayTrigger.asStateFlow()

    fun init(context: Context) {
        file = File(context.filesDir, FILE_NAME)
        scope.launch {
            load()
            backfillFromListeningStats()
            runRotationTimer()
        }
    }

    private fun load() {
        if (!::file.isInitialized || !file.exists()) return
        runCatching {
            profile = json.decodeFromString<TasteProfile>(file.readText())
        }
        if (profile.lastRotationAt <= 0L) {
            profile.lastRotationAt = System.currentTimeMillis()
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
                track.score += ln1p(ranked.plays.toDouble()) * 1.2 +
                    ln1p(ranked.ms.toDouble() / 60_000.0) * 0.15
                track.lastUpdatedAt = System.currentTimeMillis()
                updateArtistAffinity(ranked.song, track.score * 0.6)
                updateTagAffinity(ranked.song, track.score * 0.35)
                changed = true
            }
        }
        if (changed) {
            persist()
            _tasteRevision.value++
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
        val completion = if (duration > 0L) playedMs.toDouble() / duration.toDouble() else 0.0
        val delta = when {
            playedMs < 20_000L -> -2.5
            completion >= 0.75 -> 3.0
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

        val repeatBoost = if (countsAsPlay && track.playCount > 0) {
            ln(track.playCount + 1.0) * 0.35
        } else {
            0.0
        }
        track.score = decayed(track.score, track.lastUpdatedAt) + delta + repeatBoost
        track.lastUpdatedAt = now
        if (countsAsPlay) track.playCount++
        if (completion >= 0.40 || playedMs >= 90_000L) track.healthyListenCount++

        updateArtistAffinity(song, delta * 0.65 + repeatBoost * 0.35)
        updateTagAffinity(song, delta * 0.35 + repeatBoost * 0.15)
        persist()
        _tasteRevision.value++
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
        _tasteRevision.value++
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

    @Synchronized
    fun recordQualifiedListen() {
        val now = System.currentTimeMillis()
        if (profile.lastRotationAt <= 0L) profile.lastRotationAt = now
        profile.qualifiedSinceRotation++
        if (profile.qualifiedSinceRotation >= 2 ||
            now - profile.lastRotationAt >= ROTATION_INTERVAL_MS
        ) {
            triggerRotation(now)
        } else {
            persist()
        }
    }

    @Synchronized
    fun recordExplicitSelectionPast45Seconds() {
        triggerRotation(System.currentTimeMillis())
    }

    @Synchronized
    fun recordAnchor(id: String, title: String, artist: String) {
        val key = anchorKey(id, title, artist)
        if (key.isBlank()) return
        profile.anchorHistory = (profile.anchorHistory.filterNot { it == key } + key)
            .takeLast(ANCHOR_HISTORY_SIZE)
        profile.lastRotationAt = System.currentTimeMillis()
        profile.qualifiedSinceRotation = 0
        persist()
    }

    @Synchronized
    fun isRecentAnchor(id: String, title: String, artist: String): Boolean =
        anchorKey(id, title, artist) in profile.anchorHistory

    @Synchronized
    fun isEligibleMixSeed(song: Song): Boolean {
        val track = profile.tracks[song.videoId] ?: return false
        return track.explicitEngagementCount > 0 ||
            (track.playCount >= 2 && track.healthyListenCount > 0)
    }

    @Synchronized
    fun eligibleMixSeeds(songs: List<Song>): List<Song> =
        songs.filter(::isEligibleMixSeed)

    @Synchronized
    fun affinityFor(song: Song): Double {
        val track = profile.tracks[song.videoId]
        val trackScore = track?.let {
            decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.35
        } ?: 0.0
        val artistScore = profile.artists[artistKey(song.artist)]?.let {
            decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.25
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
        return trackScore + artistScore * 0.75 + languageScore * 0.45 + vibeScore * 0.35
    }

    @Synchronized
    fun topAffinitySongs(limit: Int): List<Song> =
        profile.tracks.values
            .filter { it.score > 0.0 }
            .sortedByDescending { affinityForStored(it) }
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

    private fun updateArtistAffinity(song: Song, delta: Double) {
        val key = artistKey(song.artist)
        if (key.isBlank()) return
        val now = System.currentTimeMillis()
        val affinity = profile.artists.getOrPut(key) {
            TasteTagAffinity(key = key, label = song.artist.trim())
        }
        affinity.score = decayed(affinity.score, affinity.lastUpdatedAt) + delta
        affinity.lastUpdatedAt = now
        affinity.playCount++
    }

    private fun updateTagAffinity(song: Song, delta: Double) {
        val now = System.currentTimeMillis()
        languageTags(song).forEach { tag ->
            val affinity = profile.languages.getOrPut(tag) {
                TasteTagAffinity(key = tag, label = tag)
            }
            affinity.score = decayed(affinity.score, affinity.lastUpdatedAt) + delta
            affinity.lastUpdatedAt = now
            affinity.playCount++
        }
        vibeTags(song).forEach { tag ->
            val affinity = profile.vibes.getOrPut(tag) {
                TasteTagAffinity(key = tag, label = tag)
            }
            affinity.score = decayed(affinity.score, affinity.lastUpdatedAt) + delta
            affinity.lastUpdatedAt = now
            affinity.playCount++
        }
    }

    private fun affinityForStored(track: TasteTrackAffinity): Double {
        val trackScore = decayed(track.score, track.lastUpdatedAt) +
            ln1p(track.playCount.toDouble()) * 0.35
        val artistScore = profile.artists[artistKey(track.artist)]?.let {
            decayed(it.score, it.lastUpdatedAt) + ln1p(it.playCount.toDouble()) * 0.25
        } ?: 0.0
        return trackScore + artistScore * 0.75
    }

    private fun triggerRotation(now: Long) {
        profile.lastRotationAt = now
        profile.qualifiedSinceRotation = 0
        _becauseYouPlayTrigger.value++
        persist()
    }

    private suspend fun runRotationTimer() {
        while (true) {
            val remaining = synchronized(this) {
                (ROTATION_INTERVAL_MS - (System.currentTimeMillis() - profile.lastRotationAt))
                    .coerceIn(1L, ROTATION_INTERVAL_MS)
            }
            delay(remaining)
            synchronized(this) {
                if (System.currentTimeMillis() - profile.lastRotationAt >= ROTATION_INTERVAL_MS) {
                    triggerRotation(System.currentTimeMillis())
                }
            }
        }
    }

    private fun persist() {
        if (!::file.isInitialized) return
        val snapshot = profile.copy(
            tracks = profile.tracks.toMutableMap(),
            artists = profile.artists.toMutableMap(),
            languages = profile.languages.toMutableMap(),
            vibes = profile.vibes.toMutableMap(),
            anchorHistory = profile.anchorHistory.toList(),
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

    private fun artistKey(artist: String): String =
        artist.lowercase(Locale.ROOT).trim()

    private fun anchorKey(id: String, title: String, artist: String): String {
        val cleanId = id.trim()
        if (cleanId.isNotBlank()) return cleanId
        return "${title.lowercase(Locale.ROOT).trim()}|${artist.lowercase(Locale.ROOT).trim()}"
    }

    private fun languageTags(song: Song): Set<String> {
        val text = "${song.title} ${song.artist} ${song.albumName.orEmpty()}"
        return when {
            LanguageTrackFilter.isBengali(song.title, song.artist, song.albumName) -> setOf("bengali")
            DEVANAGARI_SCRIPT.containsMatchIn(text) -> setOf("hindi")
            else -> setOf("global")
        }
    }

    private fun vibeTags(song: Song): Set<String> {
        val text = "${song.title} ${song.artist} ${song.albumName.orEmpty()}".lowercase(Locale.ROOT)
        return VIBE_TAGS.filter { (tag, keywords) ->
            keywords.any { text.contains(it) }
        }.map { it.first }.toSet()
    }

    private val DEVANAGARI_SCRIPT = Regex("[\\u0900-\\u097F]")

    private val VIBE_TAGS = listOf(
        "acoustic" to listOf("acoustic", "unplugged"),
        "ambient" to listOf("ambient", "atmospheric"),
        "chill" to listOf("chill", "lofi", "lo-fi", "relax"),
        "classical" to listOf("classical", "orchestra", "symphony"),
        "dance" to listOf("dance", "club", "party"),
        "electronic" to listOf("electronic", "edm", "synth"),
        "folk" to listOf("folk", "baul"),
        "instrumental" to listOf("instrumental", "karaoke"),
        "jazz" to listOf("jazz", "blues"),
        "metal" to listOf("metal", "hard rock"),
        "pop" to listOf("pop"),
        "romantic" to listOf("romantic", "love", "duet"),
        "rock" to listOf("rock"),
        "sad" to listOf("sad", "heartbreak", "melancholy"),
        "upbeat" to listOf("upbeat", "happy", "energy"),
    )

    @Serializable
    private data class TasteProfile(
        val tracks: MutableMap<String, TasteTrackAffinity> = mutableMapOf(),
        val artists: MutableMap<String, TasteTagAffinity> = mutableMapOf(),
        val languages: MutableMap<String, TasteTagAffinity> = mutableMapOf(),
        val vibes: MutableMap<String, TasteTagAffinity> = mutableMapOf(),
        var lastRotationAt: Long = 0L,
        var qualifiedSinceRotation: Int = 0,
        var anchorHistory: List<String> = emptyList(),
    )

    @Serializable
    private data class TasteTrackAffinity(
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
    private data class TasteTagAffinity(
        val key: String,
        val label: String,
        var score: Double = 0.0,
        var lastUpdatedAt: Long = 0L,
        var playCount: Int = 0,
    )
}
