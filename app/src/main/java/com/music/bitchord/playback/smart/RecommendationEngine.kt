package com.music.bitchord.playback.smart

import android.content.Context
import android.os.SystemClock
import com.music.bitchord.data.ArtistAvatarCache
import com.music.bitchord.data.LanguageTrackFilter
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongContentFilter
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.isGeneratedHomeShelf
import com.music.bitchord.data.model.isRawArtistHomeShelf
import com.music.bitchord.data.model.isSimilarToHomeShelf
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.RecentPlays
import com.music.bitchord.data.stats.ReplayPeriod
import com.music.bitchord.data.stats.UserTasteEngine
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.MAX_QUEUED_AUTOPLAY
import com.music.bitchord.playback.QueueBuilder
import com.music.bitchord.playback.youtubeSeedFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.min

/**
 * Intelligent music recommendation, AutoPlay radio, and Home feed personalization engine.
 *
 * Provides:
 *  - Single-seed radio from the played track's own watch queue, topped up with
 *    artist/language/mood searches when the queue is thin.
 *  - Smart affinity scoring with repeat play, completion, and early-skip (<20s) penalties.
 *  - Home-wide cross-shelf deduplication (zero duplicate tracks within or across shelves).
 *  - UGC / spam playlist and unpersonalized viral feed filtering.
 *  - Spotify-inspired Home shelves: Quick picks, Your favorite artists, Best of artists
 *    ("This Is"), Your top mixes, Recommended for today, Recommended stations,
 *    Popular albums and singles, and strict-novelty Discover.
 */
enum class SmartShelfScope { HOME, FULL }

object RecommendationEngine {

    const val SMART_THIS_IS_PREFIX = "smart:thisis:"
    const val SMART_MIX_PREFIX = "smart:mix:"
    const val SMART_RADIO_PREFIX = "smart:radio:"

    /**
     * A generated mix card's exact identity, encoded in its browseId
     * at build time: kind, displayed label, artist, and the seed
     * track whose cover the card shows. Previously cards carried
     * only a generic key (`smart:mix:top_artist`, `vibe_cluster`, …)
     * and tap-time resolution recomputed the mix from the *current*
     * taste profile — so "Artist A Mix" could play Artist B's mix
     * after any taste change, refresh rotation, or cache restore,
     * and the queue head was never the cover track. Resolution now
     * reads only this identity; taste is never re-read for identity.
     */
    internal data class SmartMixIdentity(
        val kind: String,
        val label: String,
        val artist: String,
        val seedVideoId: String?,
        val seedTitle: String?,
        val seedArtist: String?,
    )

    internal fun encodeSmartMix(identity: SmartMixIdentity): String {
        fun enc(value: String?): String =
            java.net.URLEncoder.encode(value.orEmpty(), "UTF-8")
        return SMART_MIX_PREFIX + "v2:" + listOf(
            enc(identity.kind),
            enc(identity.label),
            enc(identity.artist),
            enc(identity.seedVideoId),
            enc(identity.seedTitle),
            enc(identity.seedArtist),
        ).joinToString(":")
    }

    /** Null for legacy generic keys (pre-v2 cards still in memory). */
    internal fun parseSmartMix(browseId: String): SmartMixIdentity? {
        val rest = browseId.removePrefix(SMART_MIX_PREFIX)
        if (!rest.startsWith("v2:")) return null
        val parts = rest.removePrefix("v2:").split(":")
        if (parts.size != 6) return null
        fun dec(value: String): String =
            runCatching { java.net.URLDecoder.decode(value, "UTF-8") }
                .getOrDefault(value)
        return SmartMixIdentity(
            kind = dec(parts[0]),
            label = dec(parts[1]),
            artist = dec(parts[2]),
            seedVideoId = dec(parts[3]).takeIf { it.isNotBlank() },
            seedTitle = dec(parts[4]).takeIf { it.isNotBlank() },
            seedArtist = dec(parts[5]).takeIf { it.isNotBlank() },
        )
    }

    /**
     * Mix queue assembly: the card's seed track is always the head
     * (shuffle keeps the head; see QueueShuffle.startingOrder), the
     * rest deduplicated behind it.
     */
    internal fun mixQueue(seed: Song?, candidates: List<Song>, limit: Int = 25): List<Song> {
        val seen = HashSet<String>()
        val out = mutableListOf<Song>()
        if (seed != null && seed.videoId.isNotBlank()) {
            seen += seed.videoId
            out += seed
        }
        for (song in candidates) {
            if (song.videoId.isBlank() || !seen.add(song.videoId)) continue
            out += song
            if (out.size >= limit) break
        }
        return out.take(limit)
    }

    /**
     * Identity of a cover image, independent of the size it was asked
     * at: the same artwork served as `=w120-h120`, `=w544-h544` or a
     * ytimg variant is one cover. Null for blank/absent artwork.
     */
    internal fun coverArtworkKey(url: String?): String? {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isBlank()) return null
        val ytimg = Regex("""i\.ytimg\.com/vi/([^/]+)/""").find(trimmed)
        if (ytimg != null) return "ytimg:${ytimg.groupValues[1]}"
        return trimmed.substringBefore('?')
            .replace(Regex("""=w\d+-h\d+.*$"""), "")
            .replace(Regex("""-\d+x\d+(?=\.\w+$)"""), "")
            .lowercase(Locale.ROOT)
    }

    /**
     * Hands out seed tracks for mix cards so no two cards on a page
     * share a seed track or a cover. The old `seedAt(index)` cycling
     * (mood +1, era +2, language +3 over the same pool) deterministically
     * put one song's cover on Sad Mix, 2020s Mix and more. Preferred
     * candidates are honoured first (an artist mix seeded by that
     * artist), then the pool in order; a track/cover already handed
     * out is skipped. Only when the whole pool is exhausted does it
     * fall back to reuse, so a card is never left coverless.
     */
    internal class SeedAllocator(pool: List<Song>) {
        private val candidates = pool.filter { it.videoId.isNotBlank() }
            .distinctBy { it.videoId }
        private val usedTrackIds = HashSet<String>()
        private val usedCoverKeys = HashSet<String>()
        private var cursor = 0

        private fun claim(song: Song): Song {
            usedTrackIds += song.videoId
            coverArtworkKey(song.thumbnailUrl)?.let { usedCoverKeys += it }
            return song
        }

        private fun isFree(song: Song): Boolean =
            song.videoId !in usedTrackIds &&
                coverArtworkKey(song.thumbnailUrl)?.let { it !in usedCoverKeys } != false

        /** Next distinct seed, preferring [preferred] when it is free. */
        fun next(preferred: Song? = null): Song? {
            if (preferred != null && preferred.videoId.isNotBlank() && isFree(preferred)) {
                return claim(preferred)
            }
            if (candidates.isEmpty()) return preferred?.takeIf { it.videoId.isNotBlank() }
            repeat(candidates.size) {
                val song = candidates[cursor % candidates.size]
                cursor++
                if (isFree(song)) return claim(song)
            }
            // Pool exhausted: reuse is better than a coverless card.
            return preferred?.takeIf { it.videoId.isNotBlank() } ?: candidates.first()
        }

        /**
         * Next distinct seed that also satisfies [predicate] (the
         * card's language/artist/mood), or null when the pool holds
         * none. Unlike [next] there is no reuse fallback and no
         * arbitrary-pool fallback: a language/artist card seeded by
         * a track outside its language/artist is a wrong card
         * (English Mix wearing an "Aamar Gaan" cover, Mariah Carey
         * Mix wearing EETHA), so the caller drops the card instead.
         */
        fun nextMatching(
            preferred: Song? = null,
            predicate: (Song) -> Boolean,
        ): Song? {
            if (preferred != null && preferred.videoId.isNotBlank() &&
                isFree(preferred) && predicate(preferred)
            ) {
                return claim(preferred)
            }
            for (song in candidates) {
                if (isFree(song) && predicate(song)) return claim(song)
            }
            return null
        }

        /** Registers a cover used outside the allocator (artist avatar). */
        fun reserveCover(url: String?) {
            coverArtworkKey(url)?.let { usedCoverKeys += it }
        }
    }

    private const val SKIP_EXPIRY_MS = 24 * 60 * 60 * 1000L // 24 hours
    private val recentSkips = ConcurrentHashMap<String, Long>()

    /**
     * Search-page cache (10 min) + global concurrency budget. A Home refresh
     * used to fire ~60 unbounded, duplicated, uncached searches; identical
     * queries across shelves now share one cached result and at most four
     * searches run at once.
     */
    private data class CachedSearch(val rows: List<SearchResult>, val atMs: Long)
    private val searchCache = ConcurrentHashMap<String, CachedSearch>()
    private val searchSemaphore = Semaphore(4)
    private const val SEARCH_CACHE_TTL_MS = 10 * 60 * 1000L
    private const val SEARCH_NEGATIVE_TTL_MS = 60 * 1000L
    private const val SEARCH_TOTAL_TIMEOUT_MS = 9_000L

    private fun cachedSearch(key: String): List<SearchResult>? {
        val hit = searchCache[key] ?: return null
        // Empty/failed answers are cached briefly too: on a struggling
        // link they otherwise re-fire on every generation and burn the
        // whole budget re-asking questions that just timed out.
        val ttl = if (hit.rows.isEmpty()) SEARCH_NEGATIVE_TTL_MS else SEARCH_CACHE_TTL_MS
        return hit.rows.takeIf { SystemClock.elapsedRealtime() - hit.atMs < ttl }
    }

    /**
     * In-flight searches by cache key. Hub waves and taste generation
     * ask overlapping questions at the same moment; without this each
     * twin fired its own network request and queued for the semaphore
     * separately, doubling the fan-out the cache was meant to cut.
     */
    private val searchInFlight = ConcurrentHashMap<String, Deferred<List<SearchResult>>>()

    private suspend fun searchRows(query: String, filter: SearchFilter): List<SearchResult> {
        val key = "${filter.name}|${query.trim().lowercase(Locale.ROOT)}"
        cachedSearch(key)?.let { return it }
        // Join a twin already on the wire instead of asking again. The
        // shared run lives in the engine scope: one caller timing out
        // must not cancel the answer for everyone joined to it.
        val deferred = searchInFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    searchRowsUncached(query, filter, key)
                } finally {
                    searchInFlight.remove(key)
                }
            }
        }
        return deferred.await()
    }

    private suspend fun searchRowsUncached(
        query: String,
        filter: SearchFilter,
        key: String,
    ): List<SearchResult> {
        cachedSearch(key)?.let { return it }
        // The timeout covers queue wait as well as the request: with the
        // wait outside, ~14 sequential rounds hid inside a 20s budget
        // and which queries survived was decided by LTE timing.
        val rows = withTimeoutOrNull(SEARCH_TOTAL_TIMEOUT_MS) {
            searchSemaphore.withPermit {
                // Re-check inside the permit: a twin query may have filled it.
                cachedSearch(key) ?: withTimeoutOrNull(6_000) {
                    YtMusicRepository.search(query, filter).getOrNull().orEmpty()
                }.orEmpty()
            }
        }.orEmpty()
        if (searchCache.size > 256) {
            val cutoff = SystemClock.elapsedRealtime() - SEARCH_CACHE_TTL_MS
            searchCache.entries.removeIf { it.value.atMs < cutoff }
            if (searchCache.size > 256) {
                searchCache.keys.take(64).forEach { searchCache.remove(it) }
            }
        }
        searchCache[key] = CachedSearch(rows, SystemClock.elapsedRealtime())
        return rows
    }

    /** Radio with its own timeout + cache; raw radio had neither. */
    private val radioCache = ConcurrentHashMap<String, Pair<List<Song>, Long>>()

    private suspend fun cachedRadio(seedId: String): List<Song> {
        val now = SystemClock.elapsedRealtime()
        radioCache[seedId]?.takeIf { now - it.second < SEARCH_CACHE_TTL_MS }
            ?.let { return it.first }
        val rows = withTimeoutOrNull(6_000) {
            YtMusicRepository.radio(seedId).getOrNull().orEmpty()
        }.orEmpty()
        if (rows.isNotEmpty()) {
            if (radioCache.size > 128) radioCache.clear()
            radioCache[seedId] = rows to SystemClock.elapsedRealtime()
        }
        return rows
    }

    /** Official new-releases browse, shared instead of re-fetched per generation. */
    @Volatile
    private var newReleasesCache: Pair<List<HomeShelf>, Long>? = null

    private suspend fun cachedNewReleases(): List<HomeShelf> {
        val now = SystemClock.elapsedRealtime()
        newReleasesCache?.takeIf { now - it.second < SEARCH_CACHE_TTL_MS }
            ?.let { return it.first }
        val rows = withTimeoutOrNull(6_000) {
            YtMusicRepository.newReleases().getOrNull().orEmpty()
        }.orEmpty()
        if (rows.isNotEmpty()) {
            newReleasesCache = rows to SystemClock.elapsedRealtime()
        }
        return rows
    }

    private suspend fun searchSongs(query: String): List<Song> =
        searchRows(query, SearchFilter.SONGS)
            .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }

    /** A standalone watch queue under this size gets targeted artist searches. */
    private const val MIN_RADIO_CANDIDATES = 15

    /** The Auto Mix queue aims for this many tracks, and never returns more than the cap. */
    private const val MIN_INSTANT_MIX_TRACKS = 25
    private const val MAX_INSTANT_MIX_TRACKS = 40

    /** How many distinct search queries a thin radio is topped up with. */
    private const val RADIO_SUPPLEMENT_QUERIES = 4

    /** Artist ceiling for general Home shelves; population shelves use broader mixes. */
    private const val MAX_HOME_ITEMS_PER_ARTIST = 2
    /** Dynamic: a hardcoded year silently breaks New releases every January. */
    private val CURRENT_RELEASE_YEAR: Int
        get() = Calendar.getInstance().get(Calendar.YEAR)

    /** Era terms rotated through the curated playlist shelf. */
    private val PLAYLIST_ERAS = listOf("2010s", "2000s", "90s", "classic")
    private val HOME_POPULATION_SHELF_TITLES = setOf(
        "song mixes",
        "covers and remixes",
        "trending songs for you",
        "mixed for you",
        "discover",
        "popular albums and singles",
        "new releases",
        "recommended playlists",
    )

    private val NON_ARTIST_KEYS = setOf(
        "unknown artist", "various artists", "youtube music", "playlist", "album", "single",
    )
    private val COUNT_ONLY = Regex("""^\d+\s*(?:songs?|tracks?|views?|plays?)?$""")
    private val RELEASE_WORD = Regex("""\b(?:album|single|ep)\b""")
    private val AI_SLOP_PATTERN = Regex(
        """\b(?:ai[\s-]?(?:generated|cover|music|art|voice)|(?:cover|voice)[\s-]+(?:generated|cloned|by\s+ai)|voice[\s-]?clone|deepfake\s+voice|stable\s+diffusion|midjourney|nightcore|sped[\s-]?up|slowed[\s-]+(?:and[\s-]+)?reverb|lofi[\s-]+version)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val UNTRUSTED_UPLOAD_PATTERN = Regex(
        """\b(?:fan[\s-]?made|unofficial|user[\s-]?upload|unknown\s+artist|various\s+users|no\s+copyright)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val UNOFFICIAL_REWORK_PATTERN = Regex(
        """\b(?:cover\s+(?:version|song|by|of)|(?:acoustic|female|male)\s+cover|song\s+cover|mashup|remix|nightcore|sped[\s-]?up|slowed[\s-]+reverb)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val COVER_REMIX_TITLE_PATTERN = Regex(
        """\b(?:cover|remix(?:ed)?|rework)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val VERIFIED_CHANNEL_PATTERN = Regex(
        """\b(?:official|topic|vevo|records|recordings|record label|label|music group|entertainment)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val GENERIC_COVER_FARM_PATTERN = Regex(
        """\b(?:ai\s+cover|cover\s+(?:station|hub|world|factory)|mashup\s+(?:station|hub|world|factory)|fan\s+cover)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NEW_RELEASE_BLOCKLIST = Regex(
        """\b(?:best\s+of|all\s+time\s+hits|greatest\s+hits|collection|evergreen|retro|90s|2000s|jukebox|mashup|non[\s-]?stop)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val RELEASE_YEAR_PATTERN = Regex("""\b(20\d{2})\b""")

    private val GENERIC_SPAM_PLAYLIST_PATTERNS = listOf(
        "car", "car music", "car songs", "driving songs", "hindi songs", "bengali songs",
        "bangla songs", "english songs", "sad songs", "love songs", "romantic songs",
        "best songs", "new songs", "latest songs", "hit songs", "superhit", "jukebox",
        "nonstop", "non stop", "non-stop", "dj mix", "tiktok", "reels", "shorts",
        "whatsapp", "status", "ringtone", "my playlist", "playlist 1", "playlist 2",
        "favorites", "favourites", "top 100", "100%", "mashup mix", "random",
    )

    private val UNPERSONALIZED_VIRAL_SHELF_TITLES = setOf(
        "trending", "charts", "top music videos", "shorts", "hits today",
        "today's hits", "viral", "trending songs", "top 100",
    )

    fun recordSkip(videoId: String) {
        if (videoId.isNotBlank()) {
            recentSkips[videoId] = SystemClock.elapsedRealtime()
        }
    }

    fun isRecentlySkipped(videoId: String): Boolean {
        val at = recentSkips[videoId] ?: return false
        if (SystemClock.elapsedRealtime() - at > SKIP_EXPIRY_MS) {
            recentSkips.remove(videoId)
            return false
        }
        return true
    }

    /**
     * Loads the radio batch that follows [seedSong].
     *
     * The station is seeded exclusively from the song that was played. There
     * is deliberately no injection from [UserTasteEngine]'s affinity list:
     * that used to append the same handful of top-liked tracks after every
     * unrelated song, which made a station feel like the library leaking into
     * it rather than a continuation of the track the listener chose.
     *
     * The watch queue supply is topped up, when thin, with searches derived
     * from this track's own lead artist, language and mood — never with global
     * top-affinity tracks.
     */
    suspend fun loadAutoplayTracks(
        existing: List<Song>,
        seedSong: Song,
        limit: Int = MAX_QUEUED_AUTOPLAY,
    ): Result<List<Song>> = withContext(Dispatchers.IO) {
        val primarySeed = youtubeSeedFor(seedSong) ?: return@withContext Result.success(emptyList())
        val seedArtists = QueueBuilder.artistSet(seedSong.artist)

        val radioResult = YtMusicRepository.radio(primarySeed)
        val allCandidates = mutableListOf<Song>()
        radioResult.getOrNull()?.let { allCandidates.addAll(it) }

        // Language and mood are scoring terms, not hard filters: the old
        // strict same-language + mood-overlap filters could empty the batch
        // after the supplement decision had already been made, leaving Up
        // Next in a failure/empty-refresh loop.
        fun usable(candidates: List<Song>): List<Song> = candidates.filter { candidate ->
            SongContentFilter.isAllowed(candidate) &&
                !isAiSlop(candidate.title, candidate.artist, candidate.albumName) &&
                !isRecentlySkipped(candidate.videoId) &&
                candidate.videoId !in UserTasteEngine.dislikedIds()
        }
        // Supplement *after* filtering, based on survivors.
        if (usable(allCandidates).size < MIN_RADIO_CANDIDATES) {
            for (candidate in supplementRadioCandidates(seedSong)) {
                if (allCandidates.none { QueueBuilder.isSameRecording(it, candidate) }) {
                    allCandidates.add(candidate)
                }
            }
        }

        if (allCandidates.isEmpty()) {
            return@withContext Result.failure(
                radioResult.exceptionOrNull() ?: IllegalStateException("no radio tracks for ${seedSong.videoId}"),
            )
        }

        val seedVibes = UserTasteEngine.moodKeywords(seedSong)
        val filteredCandidates = usable(allCandidates)
        val scoredCandidates = scoreAndRankCandidates(
            filteredCandidates,
            seedArtists,
            seedLanguage = languageOf(seedSong),
            seedVibes = seedVibes,
        )
        val extra = diversifyByArtist(
            QueueBuilder.buildRadio(existing, seedSong, scoredCandidates, limit),
            maxPerArtist = 2,
            minArtistGap = 2,
        )
        if (extra.isEmpty()) return@withContext Result.success(emptyList())

        Result.success(
            extra.map {
                it.copy(
                    queueTier = com.music.bitchord.data.model.QueueTier.AUTOPLAY,
                    strictQueueContext = false,
                    radioName = seedSong.radioName,
                    playbackSource = seedSong.playbackSource,
                    playbackSourceType = seedSong.playbackSourceType,
                    playbackSourceId = seedSong.playbackSourceId,
                )
            },
        )
    }

    /**
     * Targeted InnerTube searches for a thin watch queue, built from the seed
     * track's lead artist, its own language and its mood tags. These are
     * candidates for this station only; they are not the listener's top
     * affinity tracks, and none of them can repeat the seed.
     */
    private suspend fun supplementRadioCandidates(seed: Song): List<Song> = coroutineScope {
        val artist = UserTasteEngine.normalizePrimaryArtist(seed.artist)
        val language = languageOf(seed)
        val moods = UserTasteEngine.moodKeywords(seed).take(2)
        val queries = buildList<String> {
            if (!language.isNullOrBlank()) {
                moods.forEach { mood -> add("$language $mood songs") }
            }
            if (artist.isNotBlank() && !language.isNullOrBlank() && moods.isNotEmpty()) {
                add("$artist $language ${moods.first()} songs")
            }
            if (artist.isNotBlank() && moods.isNotEmpty()) add("$artist ${moods.first()} songs")
            if (artist.isNotBlank()) add("$artist songs")
            if (artist.isBlank()) {
                add(listOfNotNull(seed.title, seed.albumName).joinToString(" ").trim())
            }
        }.filter { it.isNotBlank() }
            .distinct()
            .take(RADIO_SUPPLEMENT_QUERIES)

        queries.map { query ->
            async {
                runCatching {
                    searchSongs(query)
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
            .filter { !isAiSlop(it.title, it.artist, it.albumName) }
            .filter { SongContentFilter.isAllowed(it) }
            .filterNot { QueueBuilder.isSameRecording(it, seed) }
    }

    private fun languageOf(song: Song): String? =
        LanguageTrackFilter.detectLanguage(song.title, song.artist, song.albumName)

    private fun isAiSlop(title: String, creator: String, details: String? = null): Boolean {
        val text = "$title $creator ${details.orEmpty()}"
        return AI_SLOP_PATTERN.containsMatchIn(text) ||
            UNTRUSTED_UPLOAD_PATTERN.containsMatchIn(text) ||
            (GENERIC_COVER_FARM_PATTERN.containsMatchIn(creator) &&
                !VERIFIED_CHANNEL_PATTERN.containsMatchIn(creator)) ||
            (UNOFFICIAL_REWORK_PATTERN.containsMatchIn(title) &&
                !VERIFIED_CHANNEL_PATTERN.containsMatchIn("$creator ${details.orEmpty()}"))
    }

    private fun isAiSlop(item: ShelfItem): Boolean =
        isAiSlop(item.title, item.subtitle, item.browseId)

    private fun isAiSlop(item: BrowseItem): Boolean =
        isAiSlop(item.title, item.subtitle, item.browseId)

    private suspend fun scoreAndRankCandidates(
        candidates: List<Song>,
        seedArtists: Set<String>,
        seedLanguage: String? = null,
        seedVibes: List<String> = emptyList(),
    ): List<Song> {
        val summary = runCatching { ListeningStats.summary(ReplayPeriod.THIS_MONTH) }.getOrNull()
        val monthPlays = summary?.songs?.associate { it.song.videoId to it.plays }.orEmpty()
        val taste = UserTasteEngine.tasteSnapshot(recentlySkippedIds = recentSkipIds())
        val snapshot = taste.copy(
            playCounts = taste.playCounts + monthPlays.mapValues { (id, plays) ->
                maxOf(plays, taste.playCounts[id] ?: 0)
            },
            primaryLanguage = seedLanguage ?: taste.primaryLanguage,
        )
        val byId = candidates.associateBy { it.videoId }
        val ranked = RecommendationScorer.rank(
            candidates.mapIndexed { index, song ->
                RecommendationScorer.Candidate(
                    videoId = song.videoId,
                    artistKey = UserTasteEngine.normalizePrimaryArtist(song.artist),
                    language = languageOf(song)
                        ?: UserTasteEngine.artistLanguage(song.artist),
                    sourceRank = index,
                    seedArtistMatch = QueueBuilder.artistSet(song.artist)
                        .any { it in seedArtists },
                    moodMatch = seedVibes.isNotEmpty() &&
                        UserTasteEngine.moodKeywords(song).any { it in seedVibes },
                    isVideo = song.isVideo,
                    lossless = song.sourceQuality?.equals("LOSSLESS", ignoreCase = true) == true,
                )
            },
            snapshot,
            CURRENT_RELEASE_YEAR,
        )
        return ranked.mapNotNull { byId[it.videoId] }
    }

    private fun recentSkipIds(): Set<String> {
        val now = SystemClock.elapsedRealtime()
        return recentSkips.entries
            .filter { now - it.value < SKIP_EXPIRY_MS }
            .mapTo(HashSet()) { it.key }
    }

    // ── Time-of-Day & Local Play Tracking ───────────────────────────────────

    @Serializable
    data class TimeOfDayLogEntry(
        val trackId: String,
        val title: String,
        val artist: String,
        val artworkUrl: String? = null,
        val hourOfDay: Int,
        val timestamp: Long = System.currentTimeMillis(),
    )

    @Serializable
    data class LocalPlayRecord(
        val id: String,
        val title: String,
        val artist: String,
        val artworkUrl: String? = null,
        val localUri: String? = null,
        var plays: Int = 0,
        var lastPlayed: Long = 0L,
    )

    enum class TimeSlot(
        val title: String,
        val subtitle: String,
        val startHour: Int,
        val endHour: Int,
    ) {
        MORNING("Morning Energy", "Start your day with high-vibe tunes", 5, 11),
        AFTERNOON("Afternoon Flow", "Keep your daytime momentum going", 12, 16),
        EVENING("Evening Chill", "Unwind and relax after a busy day", 17, 21),
        LATE_NIGHT("Your Late Night Mix", "Atmospheric sounds for the late hours", 22, 4);
    }

    /** A YouTube catalogue id: 11 chars of the video-id alphabet. */
    internal fun isCatalogueTrackId(id: String?): Boolean {
        val trimmed = id?.trim().orEmpty()
        return trimmed.length == 11 &&
            trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }

    /**
     * Whether artwork is a remote (http/https) cover. Local artwork —
     * `local_art://`, `file://`, `content://`, a bare filesystem path, or
     * the folder-grouped MediaStore albumart URI — is never an online
     * track's cover. A missing cover is fine: the catalogue id itself
     * yields the track's own `hqdefault` art.
     */
    internal fun isRemoteArtworkUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.contains("/audio/albumart")) return false
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    /**
     * Strict online-streaming test for Time-of-Day mixes: a catalogue id,
     * no on-device file/folder identity of any kind, and no local artwork.
     * Downloaded copies (catalogue id + localUri), Local Music rows,
     * WebDAV/module rows and history rows carrying a file identity all
     * fail; they may seed the mix as taste evidence but are never
     * inserted into it as songs.
     */
    fun isOnlineStreamingSong(song: Song): Boolean =
        song.localUri.isNullOrBlank() &&
            song.localPath.isNullOrBlank() &&
            song.folderUri.isNullOrBlank() &&
            isCatalogueTrackId(song.videoId) &&
            isRemoteArtworkUrl(song.thumbnailUrl)

    /** [isOnlineStreamingSong] for a Home card, used by the dedupe pass. */
    internal fun isOnlineStreamingItem(item: ShelfItem): Boolean =
        item.localUri.isNullOrBlank() &&
            item.localPath.isNullOrBlank() &&
            isCatalogueTrackId(item.videoId) &&
            isRemoteArtworkUrl(item.thumbnailUrl)

    /**
     * Mood vocabulary for a slot: the vibe-tag names
     * [UserTasteEngine.moodKeywords] can actually match (upbeat, romantic,
     * ambient…) plus the descriptive words used in search queries.
     */
    fun timeSlotMoodKeywords(slot: TimeSlot): List<String> = when (slot) {
        TimeSlot.MORNING -> listOf(
            "upbeat", "pop", "dance", "energizing", "feel-good", "morning energy",
        )
        TimeSlot.AFTERNOON -> listOf(
            "pop", "indie", "upbeat", "focus", "flow", "afternoon",
        )
        TimeSlot.EVENING -> listOf(
            "romantic", "acoustic", "soulful", "chill", "evening chill", "unwind",
        )
        TimeSlot.LATE_NIGHT -> listOf(
            "ambient", "lo-fi", "acoustic", "soulful", "late night", "sleep", "atmospheric",
        )
    }

    /** Search phrases for a slot, rotated through artist/language queries. */
    internal fun timeSlotMoodQueries(slot: TimeSlot): List<String> = when (slot) {
        TimeSlot.MORNING -> listOf("morning energizing feel-good", "upbeat morning", "feel-good")
        TimeSlot.AFTERNOON -> listOf("afternoon focus flow", "focus", "daytime flow")
        TimeSlot.EVENING -> listOf("evening chill romantic", "chill acoustic", "romantic unwind")
        TimeSlot.LATE_NIGHT -> listOf("late night chill", "sleep atmospheric", "midnight lo-fi")
    }

    /**
     * Words that disqualify a candidate for a slot however well it ranks:
     * sleep music never opens the morning, club music never closes the
     * night.
     */
    internal fun timeSlotNegativeKeywords(slot: TimeSlot): List<String> = when (slot) {
        TimeSlot.MORNING -> listOf("sleep", "lullaby", "sad", "heartbreak", "melancholy")
        TimeSlot.AFTERNOON -> listOf("sleep", "lullaby")
        TimeSlot.EVENING -> listOf("club", "party", "edm", "workout")
        TimeSlot.LATE_NIGHT -> listOf("club", "party", "dance", "workout", "upbeat")
    }

    internal fun matchesSlotGuardrails(song: Song, slot: TimeSlot): Boolean {
        val text = "${song.title} ${song.artist} ${song.albumName.orEmpty()}"
            .lowercase(Locale.ROOT)
        return timeSlotNegativeKeywords(slot).none { it in text }
    }

    /**
     * Pure Time-of-Day selection seam: takes candidates already ranked by
     * affinity (see [scoreAndRankCandidates]) and produces the final mix.
     * Drops every non-online row, disliked/skipped ids, wrong-language and
     * guardrail-breaking tracks; boosts tracks the listener actually
     * plays in this slot; dedupes by id and title|artist signature; caps
     * any artist at two tracks; interleaves artists. Local plays arrive
     * only as [inSlotPlayCounts] evidence keyed by catalogue id or
     * signature — never as candidate songs that survive.
     */
    internal fun selectTimeOfDayCandidates(
        ranked: List<Song>,
        slot: TimeSlot,
        inSlotPlayCounts: Map<String, Int> = emptyMap(),
        dislikedIds: Set<String> = emptySet(),
        skippedIds: Set<String> = emptySet(),
        allowedLanguages: Set<String> = emptySet(),
        limit: Int = 20,
    ): List<Song> {
        val eligible = ranked.filter { song ->
            isOnlineStreamingSong(song) &&
                SongContentFilter.isAllowed(song) &&
                !isAiSlop(song.title, song.artist, song.albumName) &&
                song.videoId !in dislikedIds &&
                song.videoId !in skippedIds &&
                matchesSlotGuardrails(song, slot) &&
                LanguageTrackFilter.isAllowedFor(
                    allowedLanguages, song.title, song.artist, song.albumName,
                )
        }
        fun inSlotBonus(song: Song): Int =
            (inSlotPlayCounts[song.videoId] ?: 0) +
                (inSlotPlayCounts[UserTasteEngine.trackSignature(song.title, song.artist)] ?: 0)
        // Stable bonus ordering: in-slot evidence lifts a track, the
        // affinity rank breaks every other tie.
        val ordered = eligible.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<Song>> { inSlotBonus(it.value) }
                    .thenBy { it.index },
            )
            .map { it.value }
        val seenIds = HashSet<String>()
        val seenSignatures = HashSet<String>()
        val artistCounts = HashMap<String, Int>()
        val selected = mutableListOf<Song>()
        for (song in ordered) {
            if (selected.size >= limit) break
            if (!seenIds.add(song.videoId)) continue
            val signature = UserTasteEngine.trackSignature(song.title, song.artist)
            if (!signature.startsWith("|") && !seenSignatures.add(signature)) continue
            val artistKey = UserTasteEngine.normalizePrimaryArtist(song.artist)
            if (artistKey.isNotBlank()) {
                val count = artistCounts.getOrDefault(artistKey, 0)
                if (count >= 2) continue
                artistCounts[artistKey] = count + 1
            }
            selected += song
        }
        return interleaveByArtist(selected)
    }

    /** The track's own high-resolution cover, never a neighbour's. */
    internal fun onlineArtworkFor(song: Song): String =
        song.artworkAt(544)?.takeIf { isRemoteArtworkUrl(it) && it.isNotBlank() }
            ?: "https://i.ytimg.com/vi/${song.videoId.trim()}/hqdefault.jpg"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var baseDir: File? = null

    private val timeOfDayLogs = CopyOnWriteArrayList<TimeOfDayLogEntry>()
    private val localPlayMap = ConcurrentHashMap<String, LocalPlayRecord>()

    @Volatile
    private var currentTimeOfDayTracks: List<Song> = emptyList()

    @Volatile
    private var cachedTimeOfDayShelf: HomeShelf? = null

    @Volatile
    private var cachedTopArtistsShelf: HomeShelf? = null

    @Volatile
    private var cachedTasteShelves: List<HomeShelf> = emptyList()

    /**
     * True once a favorite-artists generation completed and genuinely
     * found no evidence. Distinguishes "no artists to show" (freshness
     * gate may skip regeneration) from "not generated yet / timed out"
     * (gate must not skip, or the shelf stays missing until a manual
     * refresh — the 2026-12-28 first-open report).
     */
    @Volatile
    private var topArtistsResolvedEmpty = false

    fun hasFavoriteArtistsShelf(): Boolean =
        cachedTopArtistsShelf?.items?.isNotEmpty() == true

    /** Artists shelf present, or generation proved there is none. */
    fun hasResolvedFavoriteArtists(): Boolean =
        hasFavoriteArtistsShelf() || topArtistsResolvedEmpty

    /**
     * Seeds the in-memory smart shelves from the persisted Home
     * snapshot, filling only empty slots. Without this the snapshot's
     * generated shelves rendered once, then the first feed publish
     * re-injected from an empty engine cache and they vanished until
     * regeneration landed.
     */
    fun seedSmartShelvesFromSnapshot(shelves: List<HomeShelf>) {
        for (shelf in shelves) {
            if (shelf.items.isEmpty()) continue
            val titleLower = shelf.title.trim().lowercase(Locale.ROOT)
            when {
                titleLower == "your favorite artists" ||
                    titleLower == "your top artists" ||
                    titleLower == "top artists" -> {
                    if (cachedTopArtistsShelf == null) {
                        cachedTopArtistsShelf = shelf
                        topArtistsResolvedEmpty = false
                    }
                }
                isTimeOfDayTitle(shelf.title) -> {
                    if (cachedTimeOfDayShelf == null) cachedTimeOfDayShelf = shelf
                }
                shelf.isGeneratedHomeShelf -> {
                    if (cachedTasteShelves.none {
                            it.title.equals(shelf.title, ignoreCase = true)
                        }
                    ) {
                        cachedTasteShelves = cachedTasteShelves + shelf
                    }
                }
            }
        }
    }

    /** Publishes a locally generated favorite-artists shelf (first-frame seed). */
    fun seedTopArtistsShelf(shelf: HomeShelf) {
        if (shelf.items.isEmpty()) return
        cachedTopArtistsShelf = shelf
        topArtistsResolvedEmpty = false
    }

    /** Test-only: drop seeded/generated smart state between cases. */
    internal fun clearSmartShelfStateForTest() {
        cachedTimeOfDayShelf = null
        cachedTopArtistsShelf = null
        cachedTasteShelves = emptyList()
        topArtistsResolvedEmpty = false
    }

    @Volatile
    private var timeOfDayRotationOffset: Int = 0

    @Volatile
    private var tasteSeedRotationOffset: Int = 0

    /**
     * How many times Auto Mix has been tapped this session. Each tap takes
     * the next rotation, so a re-tap queues a freshly rotated mix instead
     * of replaying the same order — which is what the pill's fresh-mix
     * confirmation promises.
     */
    private val autoMixTapCount = AtomicInteger(0)

    fun init(context: Context) {
        val dir = File(context.filesDir, "recommendations").apply { mkdirs() }
        baseDir = dir
        // No unconditional smart refresh here: it bypassed the Home
        // freshness gate on every cold start (full search fan-out).
        // MainViewModel loadHome/library collector trigger generation
        // after the snapshot seed, gated on freshness.
        scope.launch { loadPersistedLogs(dir) }
    }

    private fun loadPersistedLogs(dir: File) {
        runCatching {
            val timeLogFile = File(dir, "time_of_day_log.json")
            if (timeLogFile.exists()) {
                val list = json.decodeFromString<List<TimeOfDayLogEntry>>(timeLogFile.readText())
                timeOfDayLogs.clear()
                timeOfDayLogs.addAll(list.takeLast(500))
            }

            val localPlayFile = File(dir, "local_plays.json")
            if (localPlayFile.exists()) {
                val list = json.decodeFromString<List<LocalPlayRecord>>(localPlayFile.readText())
                list.forEach { localPlayMap[it.id] = it }
            }
        }
    }

    fun record30SecondPlay(song: Song) {
        if (song.videoId.isBlank()) return
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val entry = TimeOfDayLogEntry(
            trackId = song.videoId,
            title = song.title,
            artist = song.artist,
            artworkUrl = song.thumbnailUrl,
            hourOfDay = hour,
        )
        timeOfDayLogs.add(entry)
        if (timeOfDayLogs.size > 500) {
            timeOfDayLogs.removeAt(0)
        }

        if (song.localUri != null || song.localPath != null || song.videoId.startsWith("local:")) {
            recordLocalPlay(song)
        }

        scope.launch {
            baseDir?.let { dir ->
                runCatching {
                    val file = File(dir, "time_of_day_log.json")
                    file.writeText(json.encodeToString(timeOfDayLogs.toList().takeLast(300)))
                }
            }
        }
    }

    fun recordLocalPlay(song: Song) {
        val key = song.localUri ?: song.localPath ?: song.videoId
        if (key.isBlank()) return
        val now = System.currentTimeMillis()
        val record = localPlayMap.getOrPut(key) {
            LocalPlayRecord(
                id = key,
                title = song.title,
                artist = song.artist,
                artworkUrl = song.thumbnailUrl,
                localUri = song.localUri ?: song.localPath,
            )
        }
        record.plays++
        record.lastPlayed = now

        scope.launch {
            baseDir?.let { dir ->
                runCatching {
                    val file = File(dir, "local_plays.json")
                    file.writeText(json.encodeToString(localPlayMap.values.toList()))
                }
            }
        }
    }

    fun getCurrentTimeSlot(hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): TimeSlot = when (hour) {
        in 5..11 -> TimeSlot.MORNING
        in 12..16 -> TimeSlot.AFTERNOON
        in 17..21 -> TimeSlot.EVENING
        else -> TimeSlot.LATE_NIGHT
    }

    fun isTimeOfDayTitle(title: String): Boolean {
        val trimmed = title.trim()
        return TimeSlot.entries.any { it.title.equals(trimmed, ignoreCase = true) }
    }

    /**
     * The Time-of-Day queue behind Auto Mix. Online streaming rows only —
     * re-filtered on the way out so a stale/local row can never leak into
     * the queue even if an older generation put one there.
     */
    fun getTimeOfDayTracks(): List<Song> =
        currentTimeOfDayTracks.filter(::isOnlineStreamingSong)

    /**
     * Synchronously returns whatever smart shelves are ready in memory so Home renders immediately.
     */
    fun getSmartShelves(): List<HomeShelf> {
        val result = mutableListOf<HomeShelf>()
        cachedTimeOfDayShelf?.let { result.add(it) }
        cachedTopArtistsShelf?.let { result.add(it) }
        result.addAll(cachedTasteShelves)
        return result
    }

    /**
     * Single-flight smart refresh, with coalescing.
     *
     * Init, the library collector, loadHome and pull-to-refresh all ask
     * for a refresh within seconds of each other at startup. A mutex made
     * them safe but not cheap: each queued caller re-ran the full
     * generation (up to 20s of searches) after the one ahead of it, for
     * shelves that had just been generated. Now a caller whose request is
     * already covered by the run in flight joins that run and shares its
     * result instead of queueing a second one.
     *
     * Two requests are NOT covered by an arbitrary in-flight run and queue
     * exactly one follow-up between them, however many arrive:
     * - a rotateSeeds request (pull-to-refresh) joining a non-rotating run: the
     *   rotation it asked for would never happen.
     * - a caller passing `coalesce = false` — the taste-action pipeline,
     *   where the like/skip that triggered the call happened after the
     *   in-flight generation started reading the taste profile, so its
     *   result cannot reflect that action.
     * A rotating run covers a plain request, and any number of queued
     * follow-ups collapse into one, rotating if any of them asked to.
     *
     * The shared run lives in [scope], not the caller's: one caller being
     * cancelled (a Home load superseded, a timeout wrapper firing) must
     * not cancel generation for everyone joined to it.
     */
    private val smartRefreshLock = Any()
    private var smartRefreshJob: Deferred<Unit>? = null
    private var smartRefreshJobRotates = false
    private var smartRefreshFollowUpRotates = false
    private var smartRefreshJobScope = SmartShelfScope.HOME
    private var smartRefreshFollowUpScope = SmartShelfScope.HOME

    suspend fun refreshSmartShelves(
        context: Context,
        rotateSeeds: Boolean = false,
        coalesce: Boolean = true,
        scope: SmartShelfScope = SmartShelfScope.HOME,
    ) {
        val appContext = context.applicationContext
        var joiningFollowUp = false
        while (true) {
            val (job, join) = synchronized(smartRefreshLock) {
                val active = smartRefreshJob?.takeIf { it.isActive }
                when {
                    active == null -> {
                        val rotates = rotateSeeds || smartRefreshFollowUpRotates
                        val runScope = if (scope == SmartShelfScope.FULL ||
                            smartRefreshFollowUpScope == SmartShelfScope.FULL
                        ) SmartShelfScope.FULL else SmartShelfScope.HOME
                        smartRefreshFollowUpRotates = false
                        smartRefreshFollowUpScope = SmartShelfScope.HOME
                        val started = this@RecommendationEngine.scope.async {
                            refreshSmartShelvesOnce(appContext, rotates, runScope)
                        }
                        smartRefreshJob = started
                        smartRefreshJobRotates = rotates
                        smartRefreshJobScope = runScope
                        started to true
                    }
                    joiningFollowUp ||
                        (coalesce && (!rotateSeeds || smartRefreshJobRotates) &&
                            (scope == SmartShelfScope.HOME ||
                                smartRefreshJobScope == SmartShelfScope.FULL)) ->
                        active to true
                    else -> {
                        smartRefreshFollowUpRotates =
                            smartRefreshFollowUpRotates || rotateSeeds
                        if (scope == SmartShelfScope.FULL) {
                            smartRefreshFollowUpScope = SmartShelfScope.FULL
                        }
                        active to false
                    }
                }
            }
            if (join) {
                job.await()
                return
            }
            // Wait out the run that does not cover this request, then loop
            // to start (or join) the one queued follow-up. Its failure is
            // not this caller's: the follow-up is owed either way.
            runCatching { job.await() }
            // Unless the failure was this caller's own cancellation.
            currentCoroutineContext().ensureActive()
            joiningFollowUp = true
        }
    }

    /**
     * Notified (on IO) each time a generator publishes, so Home can
     * re-inject immediately instead of waiting for the slowest leg —
     * or for a caller whose 20s wrapper already fired.
     */
    @Volatile
    var onSmartShelvesUpdated: (() -> Unit)? = null

    private fun notifySmartShelvesUpdated() {
        runCatching { onSmartShelvesUpdated?.invoke() }
    }

    private suspend fun refreshSmartShelvesOnce(
        context: Context,
        rotateSeeds: Boolean,
        scope: SmartShelfScope = SmartShelfScope.HOME,
    ) = withContext(Dispatchers.IO) {
        if (rotateSeeds) {
            timeOfDayRotationOffset++
            tasteSeedRotationOffset++
        }
        // Never generate against a not-yet-loaded taste profile: it
        // reads as "no favorite artists" and used to clear the shelf.
        UserTasteEngine.awaitProfileLoaded()
        // Generators in parallel, each publishing as it completes.
        // Favorite artists is local-only and lands first; it no longer
        // waits behind the 20s Time-of-Day network leg. A timeout or
        // empty result NEVER clears the previous shelf — on a bad link
        // that deleted a good shelf and persisted the deletion.
        supervisorScope {
            val topArtists = async {
                // Local-only and cheap: retry with backoff instead of
                // leaving the shelf missing until a manual refresh. A
                // timeout is not "no artists"; only a completed empty
                // generation resolves empty (freshness gate input).
                var attempt = 0
                while (true) {
                    val outcome = withTimeoutOrNull(6_000) {
                        generateTopArtistsShelf(context) to true
                    }
                    val shelf = outcome?.first?.takeIf { it.items.isNotEmpty() }
                    if (shelf != null) {
                        cachedTopArtistsShelf = shelf
                        topArtistsResolvedEmpty = false
                        notifySmartShelvesUpdated()
                        break
                    }
                    if (outcome != null) {
                        // Completed with no evidence: genuinely none.
                        if (cachedTopArtistsShelf == null) {
                            topArtistsResolvedEmpty = true
                        }
                        break
                    }
                    attempt++
                    if (attempt > 2) break
                    delay(if (attempt == 1) 1_500L else 4_000L)
                }
            }
            val timeOfDay = async {
                withTimeoutOrNull(20_000) { generateTimeOfDayShelf(context) }
                    ?.takeIf { it.items.isNotEmpty() }
                    ?.let {
                        cachedTimeOfDayShelf = it
                        notifySmartShelvesUpdated()
                    }
            }
            val taste = async {
                val refreshed = withTimeoutOrNull(20_000) {
                    generateTasteShelves(context, scope)
                }.orEmpty().filter { it.items.isNotEmpty() }
                if (refreshed.isNotEmpty()) {
                    // Hub-lane shelves publish independently; a taste
                    // republish must not wipe the Playlists/Mixes pages.
                    synchronized(hubLock) {
                        val refreshedTitles = refreshed
                            .mapTo(HashSet()) { it.title.trim().lowercase(Locale.ROOT) }
                        cachedTasteShelves = refreshed + cachedTasteShelves.filter {
                            val title = it.title.trim().lowercase(Locale.ROOT)
                            title in HUB_SHELF_TITLES && title !in refreshedTitles
                        }
                    }
                    notifySmartShelvesUpdated()
                }
            }
            topArtists.await()
            timeOfDay.await()
            taste.await()
        }
    }

    fun refreshSmartShelvesAsync(
        context: Context,
        rotateSeeds: Boolean = false,
        shelfScope: SmartShelfScope = SmartShelfScope.HOME,
        onNewShelves: (List<HomeShelf>) -> Unit,
    ) {
        scope.launch {
            refreshSmartShelves(context, rotateSeeds = rotateSeeds, scope = shelfScope)
            val smart = getSmartShelves()
            // Callback on IO: the Home re-inject/dedupe it triggers is
            // CPU work that used to run on Main.
            withContext(Dispatchers.IO) {
                onNewShelves(smart)
            }
        }
    }

    /**
     * Shelves owned by the Playlists / Mixes hub lane. Taste generation
     * must never wipe them when it republishes, and hub generation must
     * never wipe taste shelves: the two lanes publish independently.
     */
    private val HUB_SHELF_TITLES = setOf(
        "recommended playlists", "artist playlists", "language playlists",
        "mix playlists", "mood playlists", "era playlists",
        "genre playlists", "trending playlists", "community playlists",
        "artist mixes", "mood mixes", "era mixes", "language mixes",
    )

    private val hubLock = Any()
    private var hubJob: Deferred<Unit>? = null
    @Volatile
    private var hubGeneratedAtMs: Long = 0L

    private fun publishHubShelves(shelves: List<HomeShelf>) {
        val fresh = shelves.filter { it.items.isNotEmpty() }
        if (fresh.isEmpty()) return
        synchronized(hubLock) {
            val freshTitles = fresh.mapTo(HashSet()) { it.title.trim().lowercase(Locale.ROOT) }
            // A lane that came back empty keeps its previous shelf: a bad
            // link must not blank a page that had content.
            cachedTasteShelves = cachedTasteShelves.filter {
                it.title.trim().lowercase(Locale.ROOT) !in freshTitles
            } + fresh
        }
        notifySmartShelvesUpdated()
    }

    /** Hub shelves already in memory (snapshot seed or generated). */
    fun hasHubShelves(): Boolean = cachedTasteShelves.any {
        it.title.trim().lowercase(Locale.ROOT) in HUB_SHELF_TITLES &&
            it.items.isNotEmpty()
    }

    /**
     * Dedicated Playlists/Mixes hub generation.
     *
     * This used to ride inside the FULL taste generation: ~40 searches
     * behind a 4-permit semaphore and a 20s wrapper, so on LTE the
     * wrapper fired before the playlist queries even ran, the whole
     * taste publish was dropped, and the Playlists page rendered blank
     * while the Mix page showed only the two HOME-scope shelves. The
     * hub lane is small and prioritised instead: local mix shelves
     * publish immediately with no network, then the playlist searches
     * (about a dozen, cache-shared) publish when they land.
     */
    suspend fun refreshHubShelves(context: Context, force: Boolean = false) {
        if (AppSettings.isOffline) return
        val job = synchronized(hubLock) {
            val active = hubJob?.takeIf { it.isActive }
            when {
                active != null -> active
                !force && hubGeneratedAtMs > 0L &&
                    SystemClock.elapsedRealtime() - hubGeneratedAtMs < SEARCH_CACHE_TTL_MS -> null
                else -> scope.async { refreshHubShelvesOnce(context.applicationContext) }
                    .also { hubJob = it }
            }
        } ?: return
        runCatching { job.await() }
        currentCoroutineContext().ensureActive()
    }

    private suspend fun refreshHubShelvesOnce(context: Context) {
        UserTasteEngine.awaitProfileLoaded()
        val topTracks = UserTasteEngine.recommendationHistorySongs(48)
        val topArtists = UserTasteEngine.topArtists(12)
            .map { it.label }.filter { it.isNotBlank() }
        if (topTracks.isEmpty() && topArtists.isEmpty()) return
        val rotatedArtists = rotateStrings(topArtists, tasteSeedRotationOffset)

        // Local mix shelves first: the Mix page fills in the same frame
        // generation starts, whatever the network does.
        publishHubShelves(buildLocalMixShelves(rotatedArtists, topTracks))

        val languages = allowedLanguageLabels()
        val vibes = UserTasteEngine.topVibes(2)
        val era = PLAYLIST_ERAS[tasteSeedRotationOffset % PLAYLIST_ERAS.size]
        val tasteKeys = rotatedArtists.take(6)
            .mapTo(HashSet()) { it.lowercase(Locale.ROOT) }

        // Tagged queries; several repeat the recommended set on purpose
        // so the search cache serves them with no extra network.
        val recommendedQueries = buildPlaylistQueries(rotatedArtists)
        val artistQueries = buildList {
            rotatedArtists.take(4).forEach { add("$it best songs playlist") }
            rotatedArtists.take(2).forEach { add("$it all songs playlist") }
        }.distinct()
        val languageQueries = buildList {
            languages.take(2).forEach { language ->
                add("$language ${vibes.firstOrNull() ?: "romantic"} hits playlist")
                add("$language ${vibes.getOrNull(1) ?: "melody"} playlist")
                add("best $language songs playlist")
            }
            languages.firstOrNull()?.let { add("$era $it playlist") }
        }.distinct()
        val mixQueries = buildList {
            rotatedArtists.take(6).forEach { add("$it mix playlist") }
            languages.take(2).forEach { language ->
                add("$language ${vibes.firstOrNull() ?: "hits"} mix playlist")
            }
            historyEraLabels(topTracks).take(2).forEach { add("$it music mix playlist") }
        }.distinct().take(8)
        val moodQueries = buildList {
            val moods = (vibes + listOf(
                "romantic", "sad", "chill", "party", "late night", "workout",
            )).distinct()
            languages.take(2).forEach { language ->
                moods.take(4).forEach { mood -> add("$language $mood playlist") }
            }
            moods.take(2).forEach { mood -> add("$mood hits playlist") }
        }.distinct().take(8)
        val eraQueries = buildList {
            val eras = (historyEraLabels(topTracks) + PLAYLIST_ERAS).distinct()
            languages.take(2).forEach { language ->
                eras.take(3).forEach { label -> add("$label $language playlist") }
            }
            eras.take(2).forEach { label -> add("$label hits playlist") }
        }.distinct().take(6)
        val genreQueries = buildList {
            languages.take(3).forEach { language ->
                genreLabelsFor(language).forEach { genre ->
                    add("$genre playlist")
                }
            }
            rotatedArtists.take(2).forEach { add("$it similar songs playlist") }
        }.distinct().take(6)
        val trendingQueries = buildList {
            languages.take(3).forEach { language ->
                add("trending $language songs playlist")
                add("top $language charts playlist")
            }
            add("viral hits playlist")
        }.distinct().take(5)
        val communityQueries = buildList {
            languages.take(2).forEach { language ->
                add("$language community playlist")
                add("$language fans playlist")
            }
            rotatedArtists.take(2).forEach { add("$it fans playlist") }
        }.distinct().take(4)

        suspend fun playlistGroups(queries: List<String>): List<List<BrowseItem>> =
            coroutineScope {
                queries.map { query ->
                    async {
                        runCatching {
                            searchRows(query, SearchFilter.PLAYLISTS)
                                .filterIsInstance<SearchResult.Browse>()
                                .map { it.item }
                                .filter {
                                    it.type == BrowseType.PLAYLIST ||
                                        it.browseId.startsWith("VL") ||
                                        it.browseId.startsWith("PL")
                                }
                                .take(6)
                        }.getOrDefault(emptyList())
                    }
                }.awaitAll()
            }

        val recommendedGroups = playlistGroups(recommendedQueries)
        var recommended = curatedPlaylistItems(recommendedGroups, tasteKeys, limit = 24)
        if (recommended.size < 3) {
            // Fallback lane: the playlists filter can answer empty for a
            // query the mixed page answers with playlist cards.
            val fallbackQueries = buildList {
                rotatedArtists.take(2).forEach { add("$it playlist") }
                languages.firstOrNull()?.let { add("$it hits playlist") }
            }
            val fallbackGroups = coroutineScope {
                fallbackQueries.map { query ->
                    async {
                        runCatching {
                            searchRows(query, SearchFilter.ALL)
                                .filterIsInstance<SearchResult.Browse>()
                                .map { it.item }
                                .filter {
                                    it.type == BrowseType.PLAYLIST ||
                                        it.browseId.startsWith("VL") ||
                                        it.browseId.startsWith("PL")
                                }
                                .take(6)
                        }.getOrDefault(emptyList())
                    }
                }.awaitAll()
            }
            recommended = curatedPlaylistItems(
                recommendedGroups + fallbackGroups, tasteKeys, limit = 24,
            )
        }
        val usedIds = recommended.mapNotNullTo(HashSet()) { it.browseId }
        // One playlist, one cover per page: a card whose artwork is
        // already on the page is skipped for the next distinct one.
        val usedCoverKeys = recommended.mapNotNullTo(HashSet()) {
            coverArtworkKey(it.thumbnailUrl)
        }
        val usedLock = Any()
        fun freshItems(groups: List<List<BrowseItem>>, limit: Int): List<ShelfItem> =
            synchronized(usedLock) {
                curatedPlaylistItems(groups, tasteKeys, limit = limit + usedIds.size)
                    .filter { item ->
                        item.browseId !in usedIds &&
                            coverArtworkKey(item.thumbnailUrl)?.let { it !in usedCoverKeys } != false
                    }
                    .take(limit)
                    .also { items ->
                        items.forEach { item ->
                            item.browseId?.let(usedIds::add)
                            coverArtworkKey(item.thumbnailUrl)?.let(usedCoverKeys::add)
                        }
                    }
            }
        fun publishPlaylistShelf(title: String, subtitle: String, items: List<ShelfItem>) {
            if (items.size >= 3) {
                publishHubShelves(listOf(HomeShelf(title, items, subtitle)))
            }
        }

        // Recommended publishes the moment it lands; the rest of wave
        // one runs concurrently and each shelf publishes as it
        // completes instead of waiting for its slowest sibling. The
        // groups used to run strictly one after another, so the page
        // filled shelf by shelf over tens of seconds on LTE. Page
        // order is a pure function of shelf titles, so completion
        // order cannot reorder the page. Mix playlists live on the
        // Playlists page, not the Mix hub: they are playlists, not
        // generated mixes.
        publishPlaylistShelf(
            "Recommended playlists",
            "Curated from your artists, languages and eras",
            recommended,
        )
        supervisorScope {
            listOf(
                Triple("Artist playlists", "Playlists billed to the artists you play most", artistQueries),
                Triple("Mix playlists", "Ready-made mixes matched to your taste", mixQueries),
                Triple("Language playlists", "In the languages you listen in", languageQueries),
            ).map { (title, subtitle, queries) ->
                async {
                    publishPlaylistShelf(title, subtitle, freshItems(playlistGroups(queries), 18))
                }
            }.awaitAll()
        }
        supervisorScope {
            listOf(
                Triple("Mood playlists", "For the moods you listen in", moodQueries),
                Triple("Era playlists", "From the years you keep coming back to", eraQueries),
                Triple("Genre playlists", "Sounds around your listening", genreQueries),
                Triple("Trending playlists", "What everyone is playing right now", trendingQueries),
                Triple("Community playlists", "Made by listeners like you", communityQueries),
            ).map { (title, subtitle, queries) ->
                async {
                    publishPlaylistShelf(title, subtitle, freshItems(playlistGroups(queries), 18))
                }
            }.awaitAll()
        }
        hubGeneratedAtMs = SystemClock.elapsedRealtime()
    }

    /** One smart mix card; identity fixed at build time (see resolve). */
    private fun smartMixCard(
        kind: String,
        title: String,
        subtitle: String,
        artist: String,
        seed: Song?,
        cover: String? = null,
    ) = ShelfItem(
        title = title,
        subtitle = subtitle,
        thumbnailUrl = cover ?: seed?.thumbnailUrl,
        videoId = null,
        browseId = encodeSmartMix(
            SmartMixIdentity(
                kind = kind,
                label = title,
                artist = artist,
                seedVideoId = seed?.videoId?.takeIf { it.isNotBlank() },
                seedTitle = seed?.title,
                seedArtist = seed?.artist,
            ),
        ),
        seedVideoId = seed?.videoId?.takeIf { it.isNotBlank() },
    )

    /** Strict named-language membership for a seed/candidate track. */
    private fun songMatchesLanguage(
        languageLabel: String,
        song: Song,
        allowUnattributedLatin: Boolean = false,
    ): Boolean = LanguageTrackFilter.matchesLanguage(
        languageLabel, song.title, song.artist, song.albumName,
        allowUnattributedLatin = allowUnattributedLatin,
    )

    /** Whether [song] is actually by [artist] (lead or featured credit). */
    private fun songByArtist(song: Song, artist: String): Boolean {
        val wanted = UserTasteEngine.normalizePrimaryArtist(artist)
        if (wanted.isBlank()) return false
        if (UserTasteEngine.normalizePrimaryArtist(song.artist) == wanted) return true
        return song.artist.split(',', '&')
            .any { UserTasteEngine.normalizePrimaryArtist(it) == wanted }
    }

    /**
     * Local, network-free mix shelves so the Mix page is a full page of
     * personalised options, not two rows over empty space: per-artist,
     * mood, era and language mixes seeded from actual listening.
     */
    private fun buildLocalMixShelves(
        topArtistNames: List<String>,
        seedTracks: List<Song>,
    ): List<HomeShelf> {
        val playable = seedTracks.filter { it.videoId.isNotBlank() }
        if (playable.isEmpty() && topArtistNames.isEmpty()) return emptyList()
        // One seed track and one cover per card across every local mix
        // shelf: the old offset cycling (mood +1, era +2, language +3
        // over one pool) put the same cover on Sad, 2020s, Chill and
        // Hindi mixes at once.
        val seeds = SeedAllocator(playable)
        val leadArtist = topArtistNames.firstOrNull().orEmpty()

        // Purity: a card's seed (its cover and queue head) must belong
        // to the card. Artist cards seed only from that artist (or
        // their avatar with no seed); language cards only from that
        // language; mood/era cards from the listener's allowed
        // languages. No matching seed -> no card, never an arbitrary
        // pool track wearing the wrong cover.
        val artistMixes = topArtistNames.take(8).mapNotNull { artist ->
            val avatar = ArtistAvatarCache.get(artist.lowercase(Locale.ROOT))
            val seed = seeds.nextMatching { songByArtist(it, artist) }
            if (seed == null && avatar == null) return@mapNotNull null
            if (avatar != null) seeds.reserveCover(avatar)
            smartMixCard(
                kind = "artist",
                title = "$artist Mix",
                subtitle = "Songs picked from your listening",
                artist = artist,
                seed = seed,
                cover = avatar ?: seed?.thumbnailUrl,
            )
        }
        val allowedLabels = allowedLanguageLabels()
        fun seedInAllowedLanguages(): Song? =
            if (allowedLabels.isEmpty()) {
                seeds.next()
            } else {
                seeds.nextMatching { song ->
                    allowedLabels.any { songMatchesLanguage(it, song) }
                } ?: seeds.next()
            }
        val moodLabels = (
            UserTasteEngine.topVibes(2).map {
                it.replaceFirstChar { c -> c.uppercase(Locale.ROOT) }
            } + listOf("Romantic", "Sad", "Chill", "Party", "Late Night", "Workout")
            ).distinctBy { it.lowercase(Locale.ROOT) }.take(8)
        val moodMixes = moodLabels.map { mood ->
            smartMixCard(
                kind = "vibe",
                title = "$mood Mix",
                subtitle = "A mood from your listening",
                artist = leadArtist,
                seed = seedInAllowedLanguages(),
            )
        }
        val eraLabels = (historyEraLabels(seedTracks) + PLAYLIST_ERAS)
            .distinctBy { it.lowercase(Locale.ROOT) }.take(6)
        val eraMixes = eraLabels.map { era ->
            smartMixCard(
                kind = "decade",
                title = "$era Mix",
                subtitle = "Favourites and similar-era tracks",
                artist = leadArtist,
                seed = seedInAllowedLanguages(),
            )
        }
        val languageMixes = allowedLabels.take(2).flatMap { language ->
            listOfNotNull(
                seeds.nextMatching { songMatchesLanguage(language, it) }
                    ?.let { seed ->
                        smartMixCard(
                            kind = "language",
                            title = "$language Mix",
                            subtitle = "In the language you listen in",
                            artist = language,
                            seed = seed,
                        )
                    },
                seeds.nextMatching { songMatchesLanguage(language, it) }
                    ?.let { seed ->
                        smartMixCard(
                            kind = "language",
                            title = "$language Hits Mix",
                            subtitle = "The biggest $language songs for you",
                            artist = language,
                            seed = seed,
                        )
                    },
            )
        }
        return buildList {
            if (artistMixes.size >= 3) {
                add(HomeShelf("Artist mixes", artistMixes,
                    "A mix for each artist you play most"))
            }
            if (moodMixes.size >= 3) {
                add(HomeShelf("Mood mixes", moodMixes,
                    "Pick the mood, UMtify picks the songs"))
            }
            if (eraMixes.size >= 3) {
                add(HomeShelf("Era mixes", eraMixes,
                    "Mixes by the years you keep coming back to"))
            }
            if (languageMixes.size >= 2) {
                add(HomeShelf("Language mixes", languageMixes,
                    "Mixes in your listening languages"))
            }
        }
    }

    /**
     * Global Home-wide deduplication & spam filtering pipeline.
     *
     * Enforces:
     * 1. Complete removal of "Because you play" / "Similar to" shelves.
     * 2. Filtering of generic UGC / spam playlists and unpersonalized viral feeds.
     * 3. Single Home-wide deduplication registry (seenTrackIds + normalized title|primaryArtist)
     *    across ALL shelves so zero duplicates appear within a shelf or across different shelves.
     * 4. Strict Discover novelty rule: excludes known user tracks and top 5 most-played artists.
     */
    private data class DedupeTasteCache(
        val revision: Long,
        val topArtistKeys: Set<String>,
        val allUserArtistKeys: Set<String>,
        val allowedLanguages: Set<String>,
        val knownTrackIds: Set<String>,
        val knownTrackSignatures: Set<String>,
    )

    @Volatile
    private var dedupeTasteCache: DedupeTasteCache? = null

    private fun dedupeTaste(): DedupeTasteCache {
        val revision = UserTasteEngine.tasteRevision.value
        dedupeTasteCache?.takeIf { it.revision == revision }?.let { return it }
        val fresh = DedupeTasteCache(
            revision = revision,
            topArtistKeys = UserTasteEngine.topNArtistKeys(5),
            allUserArtistKeys = UserTasteEngine.topArtists(25).mapTo(HashSet()) { it.key },
            allowedLanguages = UserTasteEngine.allowedLanguages(),
            knownTrackIds = UserTasteEngine.knownTrackIds(),
            knownTrackSignatures = UserTasteEngine.knownTrackSignatures(),
        )
        dedupeTasteCache = fresh
        return fresh
    }

    fun deduplicateAndFilterHomeShelves(shelves: List<HomeShelf>): List<HomeShelf> {
        // Cached per taste revision: rebuilding known-track signatures
        // (regex-normalizing every known track) on every publish was
        // main-thread-visible jank.
        val taste = dedupeTaste()
        val topArtistKeys = taste.topArtistKeys
        val allUserArtistKeys = taste.allUserArtistKeys
        val allowedLanguages = taste.allowedLanguages
        val knownTrackIds = taste.knownTrackIds
        val knownTrackSignatures = taste.knownTrackSignatures

        val seenTrackIds = HashSet<String>()
        val seenTrackSignatures = HashSet<String>()
        val seenBrowseIds = HashSet<String>()
        // Covers already on the page. Generated/hub shelves only:
        // history and the artist row are the listener's own rows and
        // keep their artwork even when a generated shelf used it.
        val seenCoverKeys = HashSet<String>()
        val seenShelfTitles = HashSet<String>()
        // One smart-mix card per title per page: Song mixes and the
        // local Mood/Language shelves are built by separate lanes
        // with separate seed allocators, so "Chill Mix" and
        // "English Mix" each appeared twice on the Mix page.
        val seenMixCardTitles = HashSet<String>()
        val homeArtistCounts = HashMap<String, Int>()

        val result = mutableListOf<HomeShelf>()

        for (rawShelf in shelves) {
            val title = rawShelf.title.trim()
            val titleLower = title.lowercase(Locale.ROOT)
            if (titleLower.isEmpty()) continue

            // Completely remove "Because You Played" & "Similar to" — in
            // the title or in the strapline ("Javed Ali" / "SIMILAR TO
            // SHREYA GHOSHAL"), which the title-only check never saw.
            if (isForbiddenShelfTitle(titleLower) || rawShelf.isSimilarToHomeShelf) continue

            // The unpersonalized community shelf is replaced by the curated
            // "Recommended playlists" shelf from [generateTasteShelves].
            if (isGenericCommunityPlaylistShelf(titleLower, rawShelf.subtitle.lowercase(Locale.ROOT))) {
                continue
            }

            // Filter out unpersonalized viral/chart feeds unless they match user taste
            if (isUnpersonalizedViralShelf(titleLower, rawShelf.items, allUserArtistKeys, allowedLanguages)) {
                continue
            }

            val shelfKey = homePopulationShelfKey(title) ?: titleLower
            if (!seenShelfTitles.add(shelfKey)) continue

            val isDiscoverShelf = titleLower == "discover"
            val isCoversShelf = titleLower == "covers and remixes"
            val isPopulationShelf = isHomePopulationShelf(title)
            // The curated shelf was already spam-filtered when it was built;
            // its artist-billed playlists would otherwise be dropped here by
            // the same generic-title rule it deliberately makes an exception for.
            val isCuratedPlaylistShelf = titleLower in HUB_SHELF_TITLES
            val isArtistRow = titleLower == "your favorite artists" ||
                titleLower == "your top artists" ||
                titleLower == "top artists"
            // Recents and Listen again are the listener's own history: that
            // history is the evidence the language filter is built from, so
            // it must never be filtered by it. The Time-of-Day mix is NOT
            // history any more — it is an online-only personalized shelf,
            // so it gets no exemption: language/AI/skip rules, the artist
            // ceiling and global dedupe all apply, and any local row that
            // somehow reaches it is dropped outright below.
            val isTimeOfDayShelf = isTimeOfDayTitle(titleLower)
            val isHistoryShelf = titleLower == "recents" ||
                titleLower == "listen again"
            // History shelves never *lose* a row to an earlier shelf, so
            // Recents keeps its rows even when the Time-of-Day mix (ordered
            // before it) claimed the same tracks first. History rows still
            // register, so later generated shelves dedupe against them.
            val shelfSeenIds = HashSet<String>()
            val shelfSeenSignatures = HashSet<String>()
            val coverDedupeShelf = !isHistoryShelf && !isArtistRow &&
                (rawShelf.isGeneratedHomeShelf || titleLower in HUB_SHELF_TITLES)
            fun claimCover(item: ShelfItem): Boolean {
                if (!coverDedupeShelf) return true
                val key = coverArtworkKey(item.thumbnailUrl) ?: return true
                return seenCoverKeys.add(key)
            }

            val filteredItems = rawShelf.items.filter { item ->
                // Time-of-Day mixes are online streaming only: a local,
                // downloaded or otherwise on-device row never renders.
                if (isTimeOfDayShelf && !isOnlineStreamingItem(item)) return@filter false
                if (!SongContentFilter.isAllowed(item)) return@filter false
                if (!isHistoryShelf && isAiSlop(item) &&
                    !(isCoversShelf && isValidCoverRemixItem(item))
                ) return@filter false
                if (titleLower == "new releases" && !isRecentRelease(item.title, item.subtitle)) {
                    return@filter false
                }
                // Discover, Popular albums and singles, New releases and the
                // Auto Mix rows all pass through here, so one language rule
                // covers every generated shelf as well as the remote feed.
                // History and the listener's own artist row are exempt by
                // construction: a track or artist they already play is itself
                // the evidence the language filter is built from.
                if (!languageAllows(item, allowedLanguages, isHistoryShelf || isArtistRow || isCuratedPlaylistShelf)) {
                    return@filter false
                }
                if (!isArtistRow && !isCuratedPlaylistShelf && isSpamOrLowQualityPlaylistItem(item)) {
                    return@filter false
                }

                // A local/downloaded row may carry no catalogue id; its file
                // identity is just as authoritative for dedupe.
                val videoId = item.videoId?.trim().orEmpty()
                val localId = (item.localUri ?: item.localPath)?.trim().orEmpty()
                // A mix card's identity is its playlist, not its seed
                // track: two mixes seeded by one song, or a mix and
                // the plain track, are distinct cards and must not
                // collapse into each other.
                val mixId = item.playlistId?.trim().orEmpty()
                val trackId = if (mixId.isNotBlank()) {
                    "mix:$mixId"
                } else {
                    videoId.ifBlank { localId }
                }
                val browseId = item.browseId?.trim().orEmpty()

                if (trackId.isNotBlank()) {
                    if (!isHistoryShelf && videoId.isNotBlank() && isRecentlySkipped(videoId)) {
                        return@filter false
                    }
                    val artist = InnertubeParser.artistFromSubtitle(item.subtitle)
                    val sig = UserTasteEngine.trackSignature(item.title, artist)
                    val primaryArtist = UserTasteEngine.normalizePrimaryArtist(artist)

                    if (isDiscoverShelf) {
                        if (videoId in knownTrackIds || sig in knownTrackSignatures) return@filter false
                        if (primaryArtist.isNotBlank() && primaryArtist in topArtistKeys) return@filter false
                    }

                    if (!shelfSeenIds.add(trackId)) return@filter false
                    if (sig.isNotBlank() && !sig.startsWith("|") &&
                        !shelfSeenSignatures.add(sig)
                    ) return@filter false
                    if (!isHistoryShelf) {
                        if (!seenTrackIds.add(trackId)) return@filter false
                        if (sig.isNotBlank() && !sig.startsWith("|") &&
                            !seenTrackSignatures.add(sig)
                        ) return@filter false
                    } else {
                        seenTrackIds.add(trackId)
                        if (sig.isNotBlank() && !sig.startsWith("|")) seenTrackSignatures.add(sig)
                    }
                    if (!isArtistRow && !isHistoryShelf && !isPopulationShelf &&
                        !reserveArtistSlot(item, homeArtistCounts)
                    ) return@filter false
                    claimCover(item)
                } else if (isArtistRow && item.title.isNotBlank()) {
                    // Favorite-artist rows are built from listening
                    // evidence and may carry no channel id at all; the
                    // tap fallback resolves them by name. Dropping
                    // id-less rows here shrank the shelf below the
                    // three-card floor until background avatar resolves
                    // filled browse ids over several refreshes.
                    val dedupeKey = "artist:${item.title.lowercase(Locale.ROOT).trim()}"
                    if (!shelfSeenIds.add(dedupeKey)) return@filter false
                    if (!seenBrowseIds.add(dedupeKey)) return@filter false
                    true
                } else if (browseId.isNotBlank()) {
                    if (browseId.startsWith(SMART_MIX_PREFIX) &&
                        !seenMixCardTitles.add(
                            item.title.trim().lowercase(Locale.ROOT),
                        )
                    ) return@filter false
                    // Deduplicate non-track cards (albums, playlists, artists, mixes)
                    val dedupeKey = if (isArtistRow) {
                        "artist:${item.title.lowercase(Locale.ROOT).trim()}"
                    } else {
                        "browse:$browseId"
                    }
                    if (!shelfSeenIds.add(dedupeKey)) return@filter false
                    if (!isHistoryShelf) {
                        if (!seenBrowseIds.add(dedupeKey)) return@filter false
                    } else {
                        seenBrowseIds.add(dedupeKey)
                    }
                    if (!isArtistRow && !isHistoryShelf && !isPopulationShelf &&
                        !reserveArtistSlot(item, homeArtistCounts)
                    ) return@filter false
                    claimCover(item)
                } else {
                    false
                }
            }

            val shelfItems = if (isPopulationShelf) {
                diversifyByArtist(filteredItems.take(12), maxPerArtist = 2, minArtistGap = 3)
            } else {
                filteredItems
            }
            // A generated/smart shelf shrunk below three cards by the
            // filtering above is hidden, not rendered as a near-empty row.
            // History shelves (Recents, Listen again) and feed shelves keep
            // whatever size they arrived with; the online-only Time-of-Day
            // mix is generated, so it obeys the three-card floor too.
            val isGeneratedShelf = isPopulationShelf || isArtistRow ||
                isTimeOfDayShelf || rawShelf.isGeneratedHomeShelf
            // A sparse raw artist shelf (the "SIMILAR TO" shape without
            // its strapline) is hidden under three cards too; history
            // shelves are exempt by construction in the predicate.
            val isSparseRawArtistShelf = rawShelf.copy(items = shelfItems).isRawArtistHomeShelf &&
                shelfItems.size < 3
            if (shelfItems.isNotEmpty() && !isSparseRawArtistShelf &&
                (!isGeneratedShelf || shelfItems.size >= 3)) {
                result.add(
                    if (shelfItems == rawShelf.items) rawShelf else rawShelf.copy(items = shelfItems),
                )
            }
        }
        return result
    }

    fun isHomePopulationShelf(title: String): Boolean =
        homePopulationShelfKey(title) != null

    fun homePopulationShelfKey(title: String): String? {
        val normalized = title.trim().lowercase(Locale.ROOT)
        return when (normalized) {
            "albums & singles", "new albums & singles" -> "popular albums and singles"
            else -> normalized.takeIf { it in HOME_POPULATION_SHELF_TITLES }
        }
    }

    private fun isValidCoverRemixItem(item: ShelfItem): Boolean {
        val text = "${item.title} ${item.subtitle} ${item.browseId.orEmpty()}"
        if (!COVER_REMIX_TITLE_PATTERN.containsMatchIn(item.title)) return false
        if (AI_SLOP_PATTERN.containsMatchIn(text) ||
            UNTRUSTED_UPLOAD_PATTERN.containsMatchIn(text) ||
            GENERIC_COVER_FARM_PATTERN.containsMatchIn(text)
        ) return false
        return true
    }

    private fun isForbiddenShelfTitle(titleLower: String): Boolean =
        titleLower.contains("because you play") ||
            titleLower.startsWith("similar to") ||
            titleLower.startsWith("tương tự như") ||
            titleLower == "best of artists" ||
            titleLower.startsWith("this is ") ||
            titleLower == "quick picks" ||
            titleLower == "recommended for today" ||
            titleLower == "your top mixes" ||
            titleLower == "recommended stations" ||
            titleLower == "popular radio" ||
            titleLower.contains("local → online") ||
            titleLower.contains("local -> online")

    private fun isGenericCommunityPlaylistShelf(titleLower: String, subtitleLower: String): Boolean =
        titleLower.contains("community playlist") ||
            titleLower == "from the community" ||
            subtitleLower == "from the community" ||
            subtitleLower.contains("community picks")

    /**
     * Enforces the Home-wide artist ceiling. Tracks and album cards count;
     * playlist cards do not, since their subtitle names a curator or a track
     * count rather than a performing artist.
     */
    private fun reserveArtistSlot(item: ShelfItem, counts: MutableMap<String, Int>): Boolean {
        val key = homeItemArtistKey(item) ?: return true
        val used = counts.getOrDefault(key, 0)
        if (used >= MAX_HOME_ITEMS_PER_ARTIST) return false
        counts[key] = used + 1
        return true
    }

    private fun homeItemArtistKey(item: ShelfItem): String? {
        val subtitle = item.subtitle.trim()
        val lower = subtitle.lowercase(Locale.ROOT)
        if (lower == "artist" || lower.contains("playlist") || lower.contains("mix")) return null
        val browseId = item.browseId.orEmpty()
        val looksLikeRelease = RELEASE_WORD.containsMatchIn(lower) ||
            browseId.startsWith("MPREb") || browseId.startsWith("OLAK5uy_")
        if (item.videoId.isNullOrBlank() && !looksLikeRelease) return null
        val artist = InnertubeParser.artistFromSubtitle(subtitle)
        val key = UserTasteEngine.normalizePrimaryArtist(artist)
        if (key.isBlank() || key in NON_ARTIST_KEYS || COUNT_ONLY.matches(key)) return null
        return key
    }

    private fun isUnpersonalizedViralShelf(
        titleLower: String,
        items: List<ShelfItem>,
        userArtistKeys: Set<String>,
        userLanguages: Set<String>,
    ): Boolean {
        val isViralTitle = UNPERSONALIZED_VIRAL_SHELF_TITLES.any { titleLower == it || titleLower.startsWith("$it ") }
        if (!isViralTitle) return false
        if (items.isEmpty() || (userArtistKeys.isEmpty() && userLanguages.isEmpty())) return true
        val matchCount = items.count { item ->
            val artistKey = UserTasteEngine.normalizePrimaryArtist(InnertubeParser.artistFromSubtitle(item.subtitle))
            val matchesArtist = artistKey.isNotBlank() && artistKey in userArtistKeys
            val matchesLang = LanguageTrackFilter.detectLanguage(item.title, artistKey, item.subtitle)
                ?.let { it in userLanguages } == true
            matchesArtist || matchesLang
        }
        return matchCount.toDouble() / items.size.toDouble() < 0.30
    }

    /**
     * Whether a Home card belongs to a language the listener actually plays.
     *
     * Identified languages outside the listener's profile are removed. An
     * unattributed card is global and stays, and an empty [allowed] set means
     * nothing is known yet, so nothing is filtered.
     */
    private fun languageAllows(item: ShelfItem, allowed: Set<String>, isHistoryShelf: Boolean): Boolean {
        if (allowed.isEmpty() || isHistoryShelf) return true
        if (item.browseId?.startsWith(SMART_MIX_PREFIX) == true) return true
        val artist = InnertubeParser.artistFromSubtitle(item.subtitle).ifBlank { item.subtitle }
        return LanguageTrackFilter.isAllowedFor(allowed, item.title, artist, item.subtitle)
    }

    private fun isSpamOrLowQualityPlaylistItem(item: ShelfItem, requireVerified: Boolean = true): Boolean {
        if (!item.videoId.isNullOrBlank()) return false
        val browseId = item.browseId?.trim().orEmpty()
        if (browseId.startsWith("smart:") || browseId.startsWith("MPREb") || browseId.startsWith("OLAK5uy_") || browseId.startsWith("UC")) {
            return false
        }
        val titleLower = item.title.lowercase(Locale.ROOT).trim()
        val subtitleLower = item.subtitle.lowercase(Locale.ROOT).trim()
        if (titleLower.length <= 2) return true
        if (isAiSlop(item)) return true
        if (GENERIC_SPAM_PLAYLIST_PATTERNS.any { pattern ->
                titleLower == pattern ||
                    titleLower.startsWith("$pattern ") ||
                    titleLower.endsWith(" $pattern")
            }
        ) {
            return true
        }
        // Playlist browse ids do not expose a verified flag. Keep only listings
        // whose byline carries official channel/label metadata.
        if (requireVerified && (browseId.startsWith("VLPL") || browseId.startsWith("PL")) &&
            !subtitleLower.contains("youtube music") &&
            !subtitleLower.contains("spotify") &&
            !VERIFIED_CHANNEL_PATTERN.containsMatchIn(subtitleLower)
        ) {
            return true
        }
        return false
    }

    /**
     * Generates all Spotify-inspired personalized Home shelves from [UserTasteEngine].
     */
    private suspend fun generateTasteShelves(context: Context, scope: SmartShelfScope = SmartShelfScope.HOME): List<HomeShelf> = coroutineScope {
        // Cold start: downloaded/cached/local music is taste evidence even
        // with no account history.
        if (UserTasteEngine.topArtists(1).isEmpty()) {
            val deviceSongs = runCatching {
                AudioCache.cachedSongs().map { it.song } +
                    LocalMediaRepository.getLocalMusic(context).take(40)
            }.getOrDefault(emptyList())
            if (deviceSongs.isNotEmpty()) UserTasteEngine.ingestDeviceAnchors(deviceSongs)
        }
        val topTracks = UserTasteEngine.recommendationHistorySongs(48)
        val topArtists = UserTasteEngine.topArtists(12)
        val topArtistNames = topArtists.map { it.label }.filter { it.isNotBlank() }

        // The taste pool combines actual recents, most-played, liked and saved
        // tracks, interleaved by artist before network results are added.
        val seedTracks = topTracks.toMutableList()
        if (scope == SmartShelfScope.FULL && seedTracks.size < 6 && topArtistNames.isNotEmpty() && !AppSettings.isOffline) {
            val artistSearchTracks = topArtistNames.take(4).map { artist ->
                async {
                    runCatching {
                        searchSongs(artist)
                            .take(4)
                    }.getOrDefault(emptyList())
                }
            }.awaitAll().flatten()
            artistSearchTracks.forEach { song ->
                if (seedTracks.none { it.videoId == song.videoId }) {
                    seedTracks.add(song)
                }
            }
        }

        if (AppSettings.isOffline || (seedTracks.isEmpty() && topArtistNames.isEmpty())) {
            return@coroutineScope emptyList()
        }
        val tasteArtistNames = (topArtistNames + seedTracks.map { it.artist })
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { UserTasteEngine.normalizePrimaryArtist(it) }
            .take(12)

        // Balance seeds across ALL top artists for Discover & Popular albums and singles
        val diversifiedSeeds = diversifyByArtist(seedTracks, maxPerArtist = 1)
        val full = scope == SmartShelfScope.FULL
        val rotatedSeeds = rotateSongs(diversifiedSeeds, tasteSeedRotationOffset)
        val radioSeeds = rotatedSeeds.take(if (full) 4 else 2).mapNotNull { youtubeSeedFor(it) }.distinct()
        val radioDeferred = radioSeeds.map { seedId ->
            async { runCatching { cachedRadio(seedId) }.getOrDefault(emptyList()) }
        }
        val rotatedArtists = rotateStrings(tasteArtistNames, tasteSeedRotationOffset)
        val baseSongMixItems = buildTopMixItems(rotatedArtists, seedTracks)
        val albumsDeferred = if (!full) emptyList() else rotatedArtists.take(3).map { artist ->
            async {
                runCatching {
                    searchRows(artist, SearchFilter.ALBUMS)
                        .filterIsInstance<SearchResult.Browse>()
                        .map { it.item }
                        .filter { it.type == BrowseType.ALBUM }
                        .take(3)
                }.getOrDefault(emptyList())
            }
        }
        // Playlist and mix-playlist searches live in the hub lane
        // (refreshHubShelves), not here: inside this generation they
        // queued behind ~40 searches and the 20s wrapper dropped the
        // whole publish before they ran, blanking the Playlists page.
        val languageLabels = allowedLanguageLabels()
        val historyEras = historyEraLabels(seedTracks)
        val coversQueries = if (!full) emptyList() else buildList {
            rotatedArtists.take(2).forEach { add("$it cover remix songs") }
            languageLabels.take(1).forEach { add("$it cover remix songs") }
        }.distinct().take(3)
        val trendingQueries = buildList {
            rotatedArtists.take(2).forEach { add("$it popular songs") }
            languageLabels.take(1).forEach { add("$it trending songs") }
        }.distinct().take(3)
        val mixedQueries = if (!full) emptyList() else buildList {
            rotatedArtists.take(6).forEach { add("$it songs") }
            val vibe = UserTasteEngine.topVibes(1).firstOrNull() ?: "hits"
            languageLabels.take(2).forEach { add("$it $vibe songs") }
            historyEras.take(2).forEach { add("$it songs") }
        }.distinct().take(6)
        val latestAlbumQueries = buildList {
            rotatedArtists.take(3).forEach { add("$it latest albums") }
            languageLabels.take(1).forEach { add("$it new albums") }
        }.distinct().take(4)
        val newReleaseQueries = buildList {
            rotatedArtists.take(6).forEach { add("$it new release $CURRENT_RELEASE_YEAR") }
            languageLabels.take(2).forEach { language ->
                add("$CURRENT_RELEASE_YEAR new songs $language")
                add("new release $CURRENT_RELEASE_YEAR $language")
            }
        }.distinct().take(4)
        val popularAlbumQueries = if (full) languageLabels.take(1).map { "$it popular albums" } else emptyList()

        val coverSongsDeferred = async { searchSongGroups(coversQueries) }
        val trendingSongsDeferred = async { searchSongGroups(trendingQueries) }
        val mixedSongsDeferred = async { searchSongGroups(mixedQueries) }
        val latestAlbumsDeferred = async { searchBrowseGroups(latestAlbumQueries, SearchFilter.ALBUMS) }
        val newReleaseSearchDeferred = async {
            searchBrowseGroups(newReleaseQueries, SearchFilter.ALBUMS)
        }
        val officialNewReleasesDeferred = async { cachedNewReleases() }
        val popularAlbumsDeferred = async { searchBrowseGroups(popularAlbumQueries, SearchFilter.ALBUMS) }

        // Secondary artist seeds for Discover, with language-specific fallbacks.
        val secondaryArtists = rotatedArtists.drop(5).take(6)
        val allowedLanguages = UserTasteEngine.allowedLanguages()
        val discoverQueries = buildList {
            secondaryArtists.forEach { add("$it songs") }
            languageLabels.take(2).forEach { add("indie $it acoustic songs") }
            historyEras.take(2).forEach { era -> add("$era indie acoustic songs") }
            if (isEmpty()) add("indie acoustic chill songs")
        }.distinct().take(4)
        val discoverSearchDeferred = async { searchSongGroups(discoverQueries) }

        val rawCandidates = radioDeferred.awaitAll().flatten()
            .filter {
                SongContentFilter.isAllowed(it) &&
                    !isAiSlop(it.title, it.artist, it.albumName) &&
                    !isRecentlySkipped(it.videoId)
            }
        val distinctCandidates = deduplicateSongs(rawCandidates)
        val seedArtistKeys = tasteArtistNames.mapTo(HashSet()) {
            UserTasteEngine.normalizePrimaryArtist(it)
        }
        val rankedCandidates = scoreAndRankCandidates(distinctCandidates, seedArtistKeys)

        // Popular albums and singles (max 2 albums per primary artist, round-robin)
        val latestAlbumGroups = latestAlbumsDeferred.await()
        val latestAlbumIds = latestAlbumGroups.flatten().mapTo(HashSet()) { it.browseId }
        val albumCandidates = albumsDeferred.awaitAll().flatten() + popularAlbumsDeferred.await().flatten()
        val albumByArtist = albumCandidates
            .filterNot { it.browseId in latestAlbumIds }
            .filter { album: BrowseItem ->
                LanguageTrackFilter.isAllowedFor(
                    allowedLanguages,
                    album.title,
                    album.subtitle,
                    album.browseId,
                )
            }
            .distinctBy { it.browseId }
        val albumArtistCounts = HashMap<String, Int>()
        val albumItems = albumByArtist.filter { album: BrowseItem ->
            val artistKey = UserTasteEngine.normalizePrimaryArtist(
                album.subtitle.substringAfter("•").trim().ifBlank { album.subtitle },
            )
            if (artistKey.isBlank()) true else {
                val count = albumArtistCounts.getOrDefault(artistKey, 0)
                if (count >= 2) false else {
                    albumArtistCounts[artistKey] = count + 1
                    true
                }
            }
        }.let { albums ->
            // One snapshot for the whole sort: tasteSnapshot() inside the
            // comparator copied/decayed the whole profile per comparison.
            val taste = UserTasteEngine.tasteSnapshot()
            albums.sortedByDescending { album: BrowseItem ->
                val artistKey = UserTasteEngine.normalizePrimaryArtist(
                    album.subtitle.substringAfter("•").trim().ifBlank { album.subtitle },
                )
                RecommendationScorer.albumScore(
                    artistKey = artistKey,
                    language = LanguageTrackFilter.detectLanguage(album.title, artistKey, album.subtitle),
                    releaseYear = releaseYearOf(album.title, album.subtitle),
                    sourceRank = 0,
                    taste = taste,
                    currentYear = CURRENT_RELEASE_YEAR,
                )
            }
        }.take(12).map { album: BrowseItem ->
            ShelfItem(
                title = album.title,
                subtitle = album.subtitle.ifBlank { "Album" },
                thumbnailUrl = album.thumbnailUrl,
                videoId = null,
                browseId = album.browseId,
            )
        }.let { diversifyByArtist(it, maxPerArtist = 2, minArtistGap = 3) }

        val songMixItems = baseSongMixItems
            .distinctBy { it.browseId ?: it.title.lowercase(Locale.ROOT) }
            .take(12)

        // Discover (strict novelty: exclude history/library/favorites and top 5 artists)
        val knownIds = UserTasteEngine.knownTrackIds()
        val knownSigs = UserTasteEngine.knownTrackSignatures()
        val top5Artists = UserTasteEngine.topNArtistKeys(5)
        val discoverRaw = (discoverSearchDeferred.await().flatten() + rankedCandidates)
            .filter { song ->
                val sig = UserTasteEngine.trackSignature(song.title, song.artist)
                val primaryArtist = UserTasteEngine.normalizePrimaryArtist(song.artist)
                SongContentFilter.isAllowed(song) &&
                    !isAiSlop(song.title, song.artist, song.albumName) &&
                    LanguageTrackFilter.isAllowedFor(allowedLanguages, song.title, song.artist, song.albumName) &&
                    !isRecentlySkipped(song.videoId) &&
                    song.videoId !in knownIds &&
                    sig !in knownSigs &&
                    (primaryArtist.isBlank() || primaryArtist !in top5Artists)
            }
        val discover = diversifyByArtist(
            scoreAndRankCandidates(deduplicateSongs(discoverRaw), emptySet()),
            maxPerArtist = 2,
            minArtistGap = 3,
        ).take(12)

        val coverSongs = createTrackShelfItems(
            coverSongsDeferred.await().flatten(),
            allowedLanguages,
            seedArtistKeys,
            requireCoverOrRemix = true,
        )
        val trendingSongs = createTrackShelfItems(
            trendingSongsDeferred.await().flatten(),
            allowedLanguages,
            seedArtistKeys,
        )
        val usedTrackIds = (coverSongs + trendingSongs).mapNotNullTo(HashSet()) { it.videoId }
        val mixedSongs = createTrackShelfItems(
            mixedSongsDeferred.await().flatten() + rankedCandidates + topTracks,
            allowedLanguages,
            seedArtistKeys,
            excludeVideoIds = usedTrackIds,
        )
        val officialReleaseItems = officialNewReleasesDeferred.await().flatMap { it.items }
        val searchedReleaseItems = newReleaseSearchDeferred.await().flatten()
            .filter { it.type == BrowseType.ALBUM }
            .map { album ->
                ShelfItem(
                    title = album.title,
                    subtitle = album.subtitle.ifBlank { "Album" },
                    thumbnailUrl = album.thumbnailUrl,
                    videoId = null,
                    browseId = album.browseId,
                )
            }
        val newReleaseItems = (officialReleaseItems + searchedReleaseItems)
            .filter { item ->
                isRecentRelease(item.title, item.subtitle) &&
                    !isAiSlop(item) &&
                    LanguageTrackFilter.isAllowedFor(
                        allowedLanguages,
                        item.title,
                        item.subtitle,
                        item.browseId,
                    )
            }
            .distinctBy { it.browseId ?: "${it.title.lowercase(Locale.ROOT)}|${it.subtitle.lowercase(Locale.ROOT)}" }
            .sortedByDescending { releaseYearOf(it.title, it.subtitle) ?: 0 }
            .let { diversifyByArtist(it, maxPerArtist = 2, minArtistGap = 3) }
            .take(12)

        buildList {
            listOf(
                Triple("Song mixes", "Mixes based on your favorite artists and sounds", songMixItems),
                Triple("Covers and remixes", "Versions related to the music you enjoy", coverSongs),
                Triple("Trending songs for you", "Popular songs matched to your taste", trendingSongs),
                Triple("Mixed for you", "A personal mix from your artists and listening history", mixedSongs),
                Triple("Discover", "Fresh tracks outside your usual rotation", discover.toShelfItems()),
                Triple("Popular albums and singles", "Releases tailored to your taste", albumItems),
                Triple("New releases", "Recent releases from artists you listen to", newReleaseItems),
            ).forEach { (title, subtitle, items) ->
                if (items.size >= 3) {
                    add(HomeShelf(title, items.take(12), subtitle))
                }
            }
        }
    }

    private suspend fun searchSongGroups(queries: List<String>): List<List<Song>> = coroutineScope {
        queries.map { query ->
            async {
                runCatching {
                    searchSongs(query)
                }.getOrDefault(emptyList())
            }
        }.awaitAll()
    }

    private suspend fun searchBrowseGroups(
        queries: List<String>,
        filter: SearchFilter,
    ): List<List<BrowseItem>> = coroutineScope {
        queries.map { query ->
            async {
                runCatching {
                    searchRows(query, filter)
                        .filterIsInstance<SearchResult.Browse>()
                        .map { it.item }
                        .filter { item ->
                            when (filter) {
                                SearchFilter.ALBUMS -> item.type == BrowseType.ALBUM
                                SearchFilter.PLAYLISTS ->
                                    item.type == BrowseType.PLAYLIST ||
                                        item.browseId.startsWith("VL") ||
                                        item.browseId.startsWith("PL")
                                else -> false
                            }
                        }
                }.getOrDefault(emptyList())
            }
        }.awaitAll()
    }

    private fun allowedLanguageLabels(): List<String> =
        UserTasteEngine.allowedLanguages()
            .filterNot { it.equals("global", ignoreCase = true) }
            .map { LanguageTrackFilter.labelFor(it) }

    private suspend fun createTrackShelfItems(
        candidates: List<Song>,
        allowedLanguages: Set<String>,
        seedArtists: Set<String>,
        requireCoverOrRemix: Boolean = false,
        excludeVideoIds: Set<String> = emptySet(),
    ): List<ShelfItem> {
        val filtered = deduplicateSongs(candidates.filter { song ->
            val shelfContentIsAllowed = if (requireCoverOrRemix) {
                hasValidCoverRemix(song)
            } else {
                !isAiSlop(song.title, song.artist, song.albumName)
            }
            SongContentFilter.isAllowed(song) &&
                song.videoId !in excludeVideoIds &&
                !isRecentlySkipped(song.videoId) &&
                LanguageTrackFilter.isAllowedFor(
                    allowedLanguages,
                    song.title,
                    song.artist,
                    song.albumName,
                ) &&
                shelfContentIsAllowed
        })
        val ranked = scoreAndRankCandidates(filtered, seedArtists)
        return diversifyByArtist(ranked, maxPerArtist = 2, minArtistGap = 3).take(12).toShelfItems()
    }

    private fun hasValidCoverRemix(song: Song): Boolean {
        val text = "${song.title} ${song.artist} ${song.albumName.orEmpty()}"
        if (!COVER_REMIX_TITLE_PATTERN.containsMatchIn(song.title)) return false
        if (AI_SLOP_PATTERN.containsMatchIn(text) ||
            UNTRUSTED_UPLOAD_PATTERN.containsMatchIn(text) ||
            GENERIC_COVER_FARM_PATTERN.containsMatchIn(text)
        ) return false
        return true
    }

    /** Genre search labels around a listening language. */
    private fun genreLabelsFor(language: String): List<String> =
        when (language.lowercase(Locale.ROOT)) {
            "hindi" -> listOf("bollywood hits", "hindi romantic", "sufi hits")
            "bengali", "bangla" -> listOf(
                "rabindra sangeet", "bengali modern songs", "nazrul geeti",
            )
            "punjabi" -> listOf("punjabi pop", "punjabi romantic")
            "english" -> listOf("pop hits", "rock classics", "acoustic covers")
            "tamil" -> listOf("tamil melody", "kollywood hits")
            "telugu" -> listOf("telugu melody", "tollywood hits")
            "urdu" -> listOf("ghazal", "urdu romantic")
            else -> listOf("$language melody", "$language evergreen hits")
        }

    /**
     * Playlist searches for the listener's actual taste, spanning their lead
     * artists, the languages they listen in, a mood tag and a rotating era.
     */
    private fun buildPlaylistQueries(topArtistNames: List<String>): List<String> {
        val languages = UserTasteEngine.allowedLanguages()
            .filterNot { it.equals("global", ignoreCase = true) }
            .take(2)
        val vibes = UserTasteEngine.topVibes(2)
        val vibe = vibes.firstOrNull()
        val era = PLAYLIST_ERAS[tasteSeedRotationOffset % PLAYLIST_ERAS.size]
        return buildList<String> {
            // Lead artists first: playlists billed to the artists the user
            // actually plays are the strongest taste signal available.
            topArtistNames.take(4).forEach { artist -> add("$artist best songs playlist") }
            topArtistNames.drop(4).take(2).forEach { artist -> add("$artist hits playlist") }
            languages.forEach { language ->
                val label = LanguageTrackFilter.labelFor(language)
                add("$label ${vibe ?: "romantic"} hits playlist")
                vibes.getOrNull(1)?.let { second -> add("$label $second playlist") }
            }
            languages.firstOrNull()?.let { language ->
                add("$era ${LanguageTrackFilter.labelFor(language)} playlist")
            }
            add("$era ${vibe ?: "melody"} playlist")
        }.distinct().take(8)
    }

    /**
     * Interleaves the per-query playlist results instead of letting the first
     * artist's search fill the shelf, then drops spam uploads and duplicates.
     *
     * A playlist billed to one of the listener's own top artists is kept even
     * when its title reads like a generic "best songs" upload: the artist's
     * own playlist is a different thing from a stranger's compilation, and
     * the spam rule cannot tell them apart by title alone.
     */
    private fun curatedPlaylistItems(
        groups: List<List<BrowseItem>>,
        tasteArtistKeys: Set<String>,
        limit: Int = 12,
    ): List<ShelfItem> {
        val seen = HashSet<String>()
        val out = mutableListOf<ShelfItem>()
        for (round in 0 until 6) {
            for (group in groups) {
                val playlist = group.getOrNull(round) ?: continue
                if (!seen.add(playlist.browseId)) continue
                val item = ShelfItem(
                    title = playlist.title,
                    subtitle = playlist.subtitle.ifBlank { "Playlist" },
                    thumbnailUrl = playlist.thumbnailUrl,
                    videoId = null,
                    browseId = playlist.browseId,
                )
                val subtitleLower = item.subtitle.lowercase(Locale.ROOT)
                val fromTasteArtist = tasteArtistKeys.any { it.isNotBlank() && subtitleLower.contains(it) }
                if (isSpamOrLowQualityPlaylistItem(item, requireVerified = false) && !fromTasteArtist) continue
                out += item
                if (out.size >= limit) return out
            }
        }
        return out
    }

    private fun buildTopMixItems(
        topArtistNames: List<String>,
        seedTracks: List<Song>,
    ): List<ShelfItem> {
        if (topArtistNames.isEmpty() && seedTracks.isEmpty()) return emptyList()
        val mixes = mutableListOf<ShelfItem>()
        // Each card's seed is a specific track: its cover is the
        // card cover and it heads the queue on tap. The allocator
        // keeps seeds and covers distinct across cards: the old
        // index/first-track fallbacks repeated one cover whenever
        // the pool was shorter than the card count.
        val seeds = SeedAllocator(seedTracks)
        fun mixCard(
            kind: String,
            title: String,
            subtitle: String,
            artist: String,
            seed: Song?,
            cover: String?,
        ) = ShelfItem(
            title = title,
            subtitle = subtitle,
            thumbnailUrl = cover ?: seed?.thumbnailUrl,
            videoId = null,
            browseId = encodeSmartMix(
                SmartMixIdentity(
                    kind = kind,
                    label = title,
                    artist = artist,
                    seedVideoId = seed?.videoId?.takeIf { it.isNotBlank() },
                    seedTitle = seed?.title,
                    seedArtist = seed?.artist,
                ),
            ),
            seedVideoId = seed?.videoId?.takeIf { it.isNotBlank() },
        )

        if (topArtistNames.isNotEmpty()) {
            val artist = topArtistNames.first()
            // Seed only from this artist; an arbitrary pool track as
            // cover/head made "Mariah Carey Mix" wear a Hindi film
            // cover. Avatar-only is honest when no seed exists.
            val seed = seeds.nextMatching { songByArtist(it, artist) }
            val artistSubtitle = topArtistNames.take(3).joinToString(", ") +
                if (topArtistNames.size > 3) " and more" else ""
            mixes.add(
                mixCard(
                    kind = "artist",
                    title = "$artist Mix",
                    subtitle = artistSubtitle,
                    artist = artist,
                    seed = seed,
                    cover = ArtistAvatarCache.get(artist.lowercase(Locale.ROOT))
                        ?: seed?.thumbnailUrl,
                ),
            )
        }

        val topVibe = UserTasteEngine.topVibes(1).firstOrNull()
        val vibeLabel = when (topVibe) {
            "acoustic", "folk" -> "Indie & Acoustic Mix"
            "romantic" -> "Romantic & Soulful Mix"
            "rock", "metal" -> "Rock & Band Mix"
            "sad" -> "Melancholy & Unplugged Mix"
            else -> "Indie & Acoustic Mix"
        }
        val vibeSeed = seeds.next()
        mixes.add(
            mixCard(
                kind = "vibe",
                title = vibeLabel,
                subtitle = "Curated from your listening mood",
                artist = vibeSeed?.artist ?: topArtistNames.firstOrNull().orEmpty(),
                seed = vibeSeed,
                cover = vibeSeed?.thumbnailUrl,
            ),
        )

        val decadeSeed = seeds.next()
        mixes.add(
            mixCard(
                kind = "decade",
                title = "2010s & Classics Mix",
                subtitle = "Timeless favorites & similar era tracks",
                artist = decadeSeed?.artist ?: topArtistNames.firstOrNull().orEmpty(),
                seed = decadeSeed,
                cover = decadeSeed?.thumbnailUrl,
            ),
        )

        val chillSeed = seeds.next(seedTracks.lastOrNull { it.videoId.isNotBlank() })
        mixes.add(
            mixCard(
                kind = "chill",
                title = "Chill Mix",
                subtitle = "Laid-back tracks tailored to your taste",
                artist = chillSeed?.artist ?: topArtistNames.firstOrNull().orEmpty(),
                seed = chillSeed,
                cover = chillSeed?.thumbnailUrl,
            ),
        )
        // Language and second-mood mixes: the hub should reflect how the
        // user actually listens, not only who they listen to.
        val languageLabel = UserTasteEngine.allowedLanguages()
            .firstOrNull { !it.equals("global", ignoreCase = true) }
            ?.let { LanguageTrackFilter.labelFor(it) }
        if (!languageLabel.isNullOrBlank()) {
            // Only a seed actually in that language; no seed, no
            // card — an English Mix headed by a Bangla track is the
            // reported bug, not a fallback.
            val seed = seeds.nextMatching {
                songMatchesLanguage(languageLabel, it)
            }
            if (seed != null) {
                mixes.add(
                    mixCard(
                        kind = "language",
                        title = "$languageLabel Mix",
                        subtitle = "In the language you listen in most",
                        artist = languageLabel,
                        seed = seed,
                        cover = seed.thumbnailUrl,
                    ),
                )
            }
        }
        val secondVibe = UserTasteEngine.topVibes(2).getOrNull(1)
        if (secondVibe != null && secondVibe != topVibe) {
            val seed = seeds.next()
            mixes.add(
                mixCard(
                    kind = "vibe",
                    title = secondVibe.replaceFirstChar { it.uppercase(Locale.ROOT) } + " Mix",
                    subtitle = "Another mood from your listening",
                    artist = seed?.artist ?: topArtistNames.firstOrNull().orEmpty(),
                    seed = seed,
                    cover = seed?.thumbnailUrl,
                ),
            )
        }
        topArtistNames.drop(1).take(7).forEach { artist ->
            val seed = seeds.nextMatching { songByArtist(it, artist) }
            if (seed == null &&
                ArtistAvatarCache.get(artist.lowercase(Locale.ROOT)) == null
            ) {
                return@forEach
            }
            mixes.add(
                mixCard(
                    kind = "artist",
                    title = "$artist Mix",
                    subtitle = "Songs picked from your listening",
                    artist = artist,
                    seed = seed,
                    cover = ArtistAvatarCache.get(artist.lowercase(Locale.ROOT))
                        ?: seed?.thumbnailUrl,
                ),
            )
        }
        return mixes
    }

    /**
     * Resolves a 25-track deduplicated queue for any smart card (`smart:thisis:`, `smart:mix:`, `smart:radio:`).
     */
    suspend fun resolveSmartCollection(browseId: String): Pair<String, List<Song>> = withContext(Dispatchers.IO) {
        when {
            browseId.startsWith(SMART_THIS_IS_PREFIX) -> {
                val artist = browseId.removePrefix(SMART_THIS_IS_PREFIX).trim()
                val pageId = runCatching { YtMusicRepository.findArtistPageId(artist).getOrNull() }.getOrNull()
                val artistSongs = if (!pageId.isNullOrBlank()) {
                    runCatching { YtMusicRepository.artistPage(pageId).getOrNull()?.songs.orEmpty() }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                val fallback = if (artistSongs.size < 10) {
                    runCatching {
                        searchSongs("$artist top songs")
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                val songs = deduplicateSongs(
                    (artistSongs + fallback).filter {
                        SongContentFilter.isAllowed(it) && !isAiSlop(it.title, it.artist, it.albumName)
                    },
                ).take(25)
                "This Is $artist" to songs
            }
            browseId.startsWith(SMART_RADIO_PREFIX) -> {
                val artist = browseId.removePrefix(SMART_RADIO_PREFIX).trim()
                val searchHits = runCatching {
                    searchSongs(artist)
                }.getOrDefault(emptyList())
                val radioTracks = searchHits.firstOrNull()?.let { seed ->
                    runCatching { cachedRadio(seed.videoId) }.getOrDefault(emptyList())
                }.orEmpty()
                val songs = deduplicateSongs(
                    (radioTracks + searchHits).filter {
                        SongContentFilter.isAllowed(it) &&
                            !isAiSlop(it.title, it.artist, it.albumName) &&
                            UserTasteEngine.isLanguageAllowed(it)
                    },
                ).take(25)
                "$artist Radio" to songs
            }
            parseSmartMix(browseId) != null -> {
                // Exact identity from the card: label, artist and seed
                // were fixed when the card was built. Current taste
                // is never consulted for identity, so the mix that
                // plays is the mix the card displays, headed by the
                // cover track.
                val identity = parseSmartMix(browseId)!!
                val seedSong = identity.seedVideoId?.let { seedId ->
                    Song(
                        videoId = seedId,
                        title = identity.seedTitle ?: identity.label,
                        artist = identity.seedArtist ?: identity.artist,
                        thumbnailUrl = null,
                    )
                }
                // Named-language mix: kind "language" (artist field
                // carries the language), or a legacy snapshot card
                // whose label names one ("English Mix" as kind vibe).
                // Either way the queue is filtered to that language;
                // a wrong-language seed from an old snapshot is
                // dropped as head rather than played first.
                val mixLanguage = when {
                    identity.kind == "language" ->
                        LanguageTrackFilter.keyForLabel(identity.artist)
                            ?.let { LanguageTrackFilter.labelFor(it) }
                    else -> LanguageTrackFilter.keyForLabel(
                        identity.label.removeSuffix(" Hits Mix")
                            .removeSuffix(" Mix"),
                    )?.let { LanguageTrackFilter.labelFor(it) }
                }
                val query = when {
                    mixLanguage != null -> "$mixLanguage hits songs"
                    identity.kind == "decade" ->
                        "${identity.artist} ${identity.label.removeSuffix(" Mix")} hits"
                    identity.kind == "chill" ->
                        "${identity.artist} acoustic chill lofi"
                    identity.kind == "vibe" ->
                        "${identity.artist} ${identity.label.removeSuffix(" Mix")}"
                    else -> "${identity.artist} songs"
                }.trim()
                // Radio and search are independent; running them in
                // sequence doubled the tap-to-queue wait.
                val (radioTracks, searchTracks) = coroutineScope {
                    val radio = async {
                        identity.seedVideoId?.let { seedId ->
                            runCatching {
                                cachedRadio(seedId)
                            }.getOrDefault(emptyList())
                        }.orEmpty()
                    }
                    val search = async {
                        if (query.isNotBlank()) {
                            runCatching { searchSongs(query) }.getOrDefault(emptyList())
                        } else {
                            emptyList()
                        }
                    }
                    radio.await() to search.await()
                }
                val baseCandidates = deduplicateSongs(
                    (radioTracks + searchTracks).filter {
                        SongContentFilter.isAllowed(it) &&
                            !isAiSlop(it.title, it.artist, it.albumName) &&
                            UserTasteEngine.isLanguageAllowed(it)
                    },
                )
                val candidates = when {
                    mixLanguage != null -> baseCandidates.filter { song ->
                        // Search rows carry query provenance; radio
                        // rows do not, so they must attribute
                        // strictly. Positively other-language rows
                        // never join either way.
                        songMatchesLanguage(
                            mixLanguage, song,
                            allowUnattributedLatin = song in searchTracks,
                        )
                    }
                    identity.kind == "artist" -> {
                        // The artist's own tracks first; similar
                        // artists only fill a thin queue behind them.
                        val (own, similar) = baseCandidates.partition {
                            songByArtist(it, identity.artist)
                        }
                        if (own.size >= 10) own else own + similar
                    }
                    else -> baseCandidates
                }
                // Prefer the resolved copy of the seed (real title/art)
                // as head when the search/radio returned it. A seed
                // outside the card's language/artist (old snapshot)
                // is not headed.
                val seedFitsCard = when {
                    mixLanguage != null -> seedSong?.let {
                        songMatchesLanguage(mixLanguage, it)
                    } ?: false
                    identity.kind == "artist" -> seedSong?.let {
                        songByArtist(it, identity.artist)
                    } ?: false
                    else -> true
                }
                val head = if (!seedFitsCard) {
                    candidates.firstOrNull()
                } else {
                    identity.seedVideoId?.let { seedId ->
                        candidates.firstOrNull { it.videoId == seedId }
                            ?: seedSong
                    } ?: candidates.firstOrNull()
                }
                identity.label to mixQueue(head, candidates)
            }
            browseId.startsWith("${SMART_MIX_PREFIX}artist:") -> {
                val artist = browseId.removePrefix("${SMART_MIX_PREFIX}artist:").trim()
                val language = UserTasteEngine.allowedLanguages().firstOrNull()
                    ?.let { LanguageTrackFilter.labelFor(it) }
                val queries = listOfNotNull(
                    "$artist songs",
                    language?.let { "$it $artist songs" },
                )
                val (searchTracks, radioTracks) = coroutineScope {
                    val search = async { searchSongGroups(queries).flatten() }
                    val radio = async {
                        UserTasteEngine.topAffinitySongs(8)
                            .filter { it.artist.contains(artist, ignoreCase = true) }
                            .take(3)
                            .map { seed ->
                                async {
                                    val id = youtubeSeedFor(seed)
                                        ?: return@async emptyList()
                                    runCatching {
                                        cachedRadio(id)
                                    }.getOrDefault(emptyList())
                                }
                            }.awaitAll().flatten()
                    }
                    search.await() to radio.await()
                }
                val songs = deduplicateSongs(
                    (searchTracks + radioTracks).filter {
                        SongContentFilter.isAllowed(it) &&
                            !isAiSlop(it.title, it.artist, it.albumName) &&
                            UserTasteEngine.isLanguageAllowed(it)
                    },
                ).take(25)
                "$artist Mix" to songs
            }
            browseId.startsWith(SMART_MIX_PREFIX) -> {
                val mixKey = browseId.removePrefix(SMART_MIX_PREFIX).trim()
                val topArtists = UserTasteEngine.topArtistNames(6)
                val topSeeds = UserTasteEngine.topAffinitySongs(10)
                val query = when (mixKey) {
                    "top_artist" -> topArtists.firstOrNull().orEmpty()
                    "decade_2010s" -> listOfNotNull(topArtists.firstOrNull(), "2010s hits").joinToString(" ")
                    "chill" -> listOfNotNull(topArtists.firstOrNull(), "acoustic chill lofi").joinToString(" ")
                    else -> listOfNotNull(topArtists.drop(1).firstOrNull() ?: topArtists.firstOrNull(), "acoustic indie").joinToString(" ")
                }.trim()
                val (radioTracks, searchTracks) = coroutineScope {
                    val radio = async {
                        topSeeds.take(3).map { seed ->
                            async {
                                val id = youtubeSeedFor(seed)
                                    ?: return@async emptyList()
                                runCatching {
                                    cachedRadio(id)
                                }.getOrDefault(emptyList())
                            }
                        }.awaitAll().flatten()
                    }
                    val search = async {
                        if (query.isNotBlank()) {
                            runCatching {
                                searchSongs(query)
                            }.getOrDefault(emptyList())
                        } else {
                            emptyList()
                        }
                    }
                    radio.await() to search.await()
                }
                val songs = deduplicateSongs(
                    (radioTracks + searchTracks + topSeeds).filter {
                        SongContentFilter.isAllowed(it) &&
                            !isAiSlop(it.title, it.artist, it.albumName) &&
                            UserTasteEngine.isLanguageAllowed(it)
                    },
                ).take(25)
                val title = when (mixKey) {
                    "top_artist" -> "${topArtists.firstOrNull() ?: "Top Artist"} Mix"
                    "decade_2010s" -> "2010s & Classics Mix"
                    "chill" -> "Chill Mix"
                    else -> "Your Mix"
                }
                title to songs
            }
            else -> "" to emptyList()
        }
    }

    /**
     * Generates the active Time-of-Day mix ("Morning Energy", "Afternoon
     * Flow", "Evening Chill", "Your Late Night Mix") as an ONLINE-ONLY
     * personalized shelf.
     *
     * Local/on-device tracks are never inserted — not from Local Music,
     * not from Downloads/cache, not from history rows carrying a file
     * identity, and there is no local fallback when offline or when the
     * online pool is thin. Everything the listener plays (top-played and
     * high-affinity tracks, in-slot log entries, device recents, listening
     * stats, cached/downloaded rows and local play records) is taste
     * *evidence*: it seeds catalogue-id rows directly, resolves
     * title+artist through online search, feeds radio, and supplies the
     * favorite artists and languages that slot-mood queries are built
     * from. Candidates are ranked by affinity with the slot's mood
     * keywords, boosted by in-slot plays, guardrail/language/AI/disliked/
     * skip filtered, capped at two per artist, and given each track's own
     * high-resolution cover.
     */
    suspend fun generateTimeOfDayShelf(context: Context): HomeShelf? = withContext(Dispatchers.IO) {
        // Offline means no Time-of-Day mix at all — never a local stand-in.
        if (AppSettings.isOffline) {
            currentTimeOfDayTracks = emptyList()
            return@withContext null
        }
        val slot = getCurrentTimeSlot()
        val moodKeywords = timeSlotMoodKeywords(slot)
        val moodQueries = timeSlotMoodQueries(slot)
        val allowedLanguages = UserTasteEngine.allowedLanguages()
        val dislikedIds = UserTasteEngine.dislikedIds()

        val inSlotEntries = timeOfDayLogs.filter { entry ->
            when (slot) {
                TimeSlot.MORNING -> entry.hourOfDay in 5..11
                TimeSlot.AFTERNOON -> entry.hourOfDay in 12..16
                TimeSlot.EVENING -> entry.hourOfDay in 17..21
                TimeSlot.LATE_NIGHT -> entry.hourOfDay >= 22 || entry.hourOfDay <= 4
            }
        }
        // In-slot evidence keyed both ways: a local play of a catalogue
        // track boosts its online row by id, and a local file with no
        // catalogue id boosts the resolved online row by signature.
        val inSlotPlayCounts = HashMap<String, Int>()
        for (entry in inSlotEntries) {
            if (isCatalogueTrackId(entry.trackId)) {
                inSlotPlayCounts[entry.trackId] =
                    (inSlotPlayCounts[entry.trackId] ?: 0) + 1
            }
            val signature = UserTasteEngine.trackSignature(entry.title, entry.artist)
            if (!signature.startsWith("|")) {
                inSlotPlayCounts[signature] = (inSlotPlayCounts[signature] ?: 0) + 1
            }
        }
        val sortedSlotEntries = inSlotEntries
            .distinctBy { UserTasteEngine.trackSignature(it.title, it.artist) }
            .sortedByDescending {
                inSlotPlayCounts[UserTasteEngine.trackSignature(it.title, it.artist)] ?: 0
            }

        // ── Taste evidence (seeds only; local rows never enter the mix) ──
        val statsSongs = runCatching {
            (ListeningStats.summary(ReplayPeriod.THIS_MONTH)?.songs.orEmpty() +
                ListeningStats.summary(ReplayPeriod.ALL_TIME)?.songs.orEmpty())
                .filter { it.plays >= 1 }
                .map { it.song }
        }.getOrDefault(emptyList())
        val localPlayEvidence = localPlayMap.values
            .sortedByDescending { it.plays }
            .map { record ->
                Song(
                    videoId = record.id,
                    title = record.title,
                    artist = record.artist,
                    thumbnailUrl = record.artworkUrl,
                    localUri = record.localUri,
                )
            }
        val evidenceSongs = (
            UserTasteEngine.topPlayedSongs(40, minPlays = 2) +
                UserTasteEngine.topAffinitySongs(40) +
                UserTasteEngine.recommendationHistorySongs(48) +
                sortedSlotEntries.map { entry ->
                    Song(
                        videoId = entry.trackId,
                        title = entry.title,
                        artist = entry.artist,
                        thumbnailUrl = entry.artworkUrl,
                    )
                } +
                RecentPlays.frequentSongs(40) +
                RecentPlays.songs.value.take(40) +
                statsSongs +
                runCatching { AudioCache.cachedSongs().map { it.song } }
                    .getOrDefault(emptyList()) +
                localPlayEvidence
            ).filter { it.title.isNotBlank() }

        // Favorite/top artists: taste profile first, then the artists
        // behind the evidence (local plays included) by play weight.
        val evidenceArtists = evidenceSongs
            .groupingBy { UserTasteEngine.normalizePrimaryArtist(it.artist) }
            .eachCount()
            .entries
            .filter { it.key.isNotBlank() && it.key !in NON_ARTIST_KEYS }
            .sortedByDescending { it.value }
            .mapNotNull { (key, _) ->
                evidenceSongs.firstOrNull {
                    UserTasteEngine.normalizePrimaryArtist(it.artist) == key
                }?.artist?.substringBefore(",")?.substringBefore("&")?.trim()
            }
        val favoriteArtists = (
            UserTasteEngine.topArtistNames(10) + evidenceArtists
            ).map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { UserTasteEngine.normalizePrimaryArtist(it) }
            .take(10)

        // No taste evidence at all: no personalized mix, rather than a
        // generic chart or a local-folder dump.
        if (evidenceSongs.isEmpty() && favoriteArtists.isEmpty()) {
            currentTimeOfDayTracks = emptyList()
            return@withContext null
        }

        // ── Direct online rows from evidence ──
        // A seed that already is a catalogue track becomes its online row
        // (file identity stripped, own cover at 544/hqdefault). A seed
        // with no catalogue id (a local file) contributes nothing here;
        // it is resolved by title+artist search below.
        fun onlineRowOf(seed: Song): Song? {
            if (!isCatalogueTrackId(seed.videoId)) return null
            val online = seed.copy(
                thumbnailUrl = null,
                localUri = null,
                localPath = null,
                folderUri = null,
            )
            return online.copy(
                thumbnailUrl = seed.thumbnailUrl
                    ?.takeIf { isRemoteArtworkUrl(it) && it.isNotBlank() }
                    ?.artworkAt(544)
                    ?: onlineArtworkFor(online),
            )
        }
        val directOnline = evidenceSongs.mapNotNull(::onlineRowOf)

        // ── Online resolution + discovery, in parallel ──
        // Local/history seeds without a catalogue id, strongest in-slot
        // evidence first, resolved by normalized title+artist search.
        val unresolvedSeeds = (
            sortedSlotEntries.map { it.title to it.artist } +
                localPlayEvidence.map { it.title to it.artist } +
                evidenceSongs
                    .filterNot { isCatalogueTrackId(it.videoId) }
                    .map { it.title to it.artist }
            ).filter { (title, artist) -> title.isNotBlank() && artist.isNotBlank() }
            .distinctBy { (title, artist) ->
                UserTasteEngine.trackSignature(title, artist)
            }
            .take(6)

        val rotatedArtists = rotateStrings(favoriteArtists, timeOfDayRotationOffset)
        val languageLabels = allowedLanguageLabels()
        val searchQueries = buildList {
            // Favorite artists × slot mood.
            rotatedArtists.take(6).forEachIndexed { index, artist ->
                add("$artist ${moodQueries[index % moodQueries.size]} songs")
            }
            // Listener's languages × slot mood.
            languageLabels.take(2).forEachIndexed { index, language ->
                add("$language ${moodQueries[index % moodQueries.size]} songs")
            }
            // Title+artist resolution for local/history evidence.
            unresolvedSeeds.forEach { (title, artist) -> add("$title $artist") }
        }.filter { it.isNotBlank() }.distinct().take(14)

        // Radio seeded from the strongest evidence, local seeds matched
        // onto YouTube by youtubeSeedFor before the radio request.
        val radioSeedSongs = (
            UserTasteEngine.topPlayedSongs(12, minPlays = 2) +
                UserTasteEngine.topAffinitySongs(12) +
                sortedSlotEntries.take(6).map { entry ->
                    Song(entry.trackId, entry.title, entry.artist, entry.artworkUrl)
                } +
                localPlayEvidence.take(4)
            ).distinctBy { UserTasteEngine.trackSignature(it.title, it.artist) }
            .take(6)

        val discovered = coroutineScope {
            val searchDeferred = searchQueries.map { query ->
                async {
                    runCatching { searchSongs(query) }.getOrDefault(emptyList())
                }
            }
            val radioDeferred = radioSeedSongs.map { seed ->
                async {
                    val seedId = runCatching { youtubeSeedFor(seed) }.getOrNull()
                    if (seedId.isNullOrBlank()) {
                        emptyList()
                    } else {
                        runCatching {
                            cachedRadio(seedId)
                        }.getOrDefault(emptyList())
                    }
                }
            }
            searchDeferred.awaitAll().flatten() + radioDeferred.awaitAll().flatten()
        }

        // ── Rank: affinity + slot mood, then the pure selection seam ──
        val seedArtistKeys = favoriteArtists.mapTo(HashSet()) {
            UserTasteEngine.normalizePrimaryArtist(it)
        }
        val candidates = deduplicateSongs(directOnline + discovered)
            .filter { song ->
                isOnlineStreamingSong(song) &&
                    SongContentFilter.isAllowed(song) &&
                    !isAiSlop(song.title, song.artist, song.albumName) &&
                    song.videoId !in dislikedIds &&
                    !isRecentlySkipped(song.videoId) &&
                    matchesSlotGuardrails(song, slot) &&
                    LanguageTrackFilter.isAllowedFor(
                        allowedLanguages, song.title, song.artist, song.albumName,
                    )
            }
        if (candidates.isEmpty()) {
            currentTimeOfDayTracks = emptyList()
            return@withContext null
        }
        val ranked = scoreAndRankCandidates(
            candidates,
            seedArtists = seedArtistKeys,
            seedVibes = moodKeywords,
        )
        val mixSongs = selectTimeOfDayCandidates(
            ranked = ranked,
            slot = slot,
            inSlotPlayCounts = inSlotPlayCounts,
            dislikedIds = dislikedIds,
            skippedIds = recentSkipIds(),
            allowedLanguages = allowedLanguages,
            limit = 20,
        ).map { song -> song.copy(thumbnailUrl = onlineArtworkFor(song)) }

        if (mixSongs.isEmpty()) {
            currentTimeOfDayTracks = emptyList()
            return@withContext null
        }
        currentTimeOfDayTracks = mixSongs

        HomeShelf(
            title = slot.title,
            subtitle = slot.subtitle,
            items = mixSongs.map { song ->
                ShelfItem(
                    title = song.title,
                    subtitle = song.artist,
                    // Each card carries its own track's cover; a missing
                    // one falls back to that track's hqdefault, never to
                    // a lead/neighbour cover.
                    thumbnailUrl = onlineArtworkFor(song),
                    videoId = song.videoId,
                    browseId = null,
                )
            },
        )
    }

    /**
     * Generates "Your favorite artists" row, strictly deduplicated by normalized
     * primary artist key AND canonical browseId so the same artist never appears twice.
     */
    suspend fun generateTopArtistsShelf(context: Context): HomeShelf? = withContext(Dispatchers.IO) {
        val artistScores = mutableMapOf<String, Double>()
        val artistLabels = mutableMapOf<String, String>()
        val artistArtwork = mutableMapOf<String, String?>()
        val artistBrowseIds = mutableMapOf<String, String?>()

        fun mergeArtist(rawName: String, scoreDelta: Double, artwork: String? = null, browseId: String? = null) {
            val key = UserTasteEngine.normalizePrimaryArtist(rawName)
            if (key.isBlank() || key == "unknown artist" || key == "various artists") return
            val cleanLabel = rawName.substringBefore(",").substringBefore("&").trim().ifBlank { rawName.trim() }
            artistScores[key] = (artistScores[key] ?: 0.0) + scoreDelta
            if (artistLabels[key].isNullOrBlank()) artistLabels[key] = cleanLabel
            if (artistArtwork[key].isNullOrBlank() && !artwork.isNullOrBlank()) artistArtwork[key] = artwork
            if (artistBrowseIds[key].isNullOrBlank() && !browseId.isNullOrBlank()) artistBrowseIds[key] = browseId
        }

        // 1. Unified UserTasteEngine (includes imported playlists, library, likes, repeats)
        UserTasteEngine.topArtists(20).forEach { entry ->
            mergeArtist(entry.label, entry.score + 5.0)
        }

        // 2. From ListeningStats
        runCatching {
            val summary = ListeningStats.summary(ReplayPeriod.ALL_TIME)
            summary?.artists?.forEach { entry ->
                mergeArtist(entry.title, entry.plays * 1.5, entry.artworkUrl, entry.browseId)
            }
        }

        // 3. From Local play records
        localPlayMap.values.forEach { record ->
            mergeArtist(record.artist, record.plays + 1.0, record.artworkUrl)
        }

        if (artistScores.isEmpty()) {
            runCatching {
                LocalMediaRepository.getLocalMusic(context).forEach { song ->
                    mergeArtist(song.artist, 1.0, song.thumbnailUrl)
                }
            }
        }

        if (artistScores.isEmpty()) return@withContext null

        val topKeys = artistScores.entries
            .sortedByDescending { it.value }
            .map { it.key }

        val seenBrowseIds = HashSet<String>()
        val seenDisplayNames = HashSet<String>()
        val shelfItems = mutableListOf<ShelfItem>()

        for (key in topKeys) {
            if (shelfItems.size >= 10) break
            val fallbackName = artistLabels[key]
                ?: key.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            val displayName = ArtistAvatarCache.getDisplayName(key) ?: fallbackName
            val normDisplay = UserTasteEngine.normalizePrimaryArtist(displayName)
            if (normDisplay.isBlank() || !seenDisplayNames.add(normDisplay)) continue

            val browseId = artistBrowseIds[key]
                ?: ArtistAvatarCache.getBrowseId(key)
                ?: ArtistFacts.browseIdFor(key)
            if (!browseId.isNullOrBlank() && !seenBrowseIds.add(browseId)) continue

            val officialAvatar = ArtistAvatarCache.get(key) ?: ArtistFacts.imageFor(key)
            if (officialAvatar == null) {
                ArtistAvatarCache.resolveInBackground(key)
            }
            val bestAvatar = officialAvatar ?: artistArtwork[key]

            shelfItems.add(
                ShelfItem(
                    title = displayName,
                    subtitle = "Artist",
                    thumbnailUrl = bestAvatar,
                    videoId = null,
                    browseId = browseId,
                ),
            )
        }

        if (shelfItems.isEmpty()) return@withContext null

        HomeShelf(
            title = "Your favorite artists",
            subtitle = "Based on your listening & library",
            items = shelfItems,
        )
    }

    private fun rotateSongs(songs: List<Song>, offset: Int): List<Song> {
        if (songs.size <= 1 || offset <= 0) return songs
        val shift = (offset * 3) % songs.size
        return if (shift == 0) songs else songs.drop(shift) + songs.take(shift)
    }

    private fun rotateStrings(items: List<String>, offset: Int): List<String> {
        if (items.size <= 1 || offset <= 0) return items
        val shift = offset % items.size
        return if (shift == 0) items else items.drop(shift) + items.take(shift)
    }

    /**
     * Builds the queue behind the "Auto Mix" pill.
     *
     * Ordered by evidence: the most-played (repeat plays with meaningful
     * completion), then recent favourites, then this month's actual plays, then
     * downloaded music, then — only when the personal pool is too thin — the
     * listener's own artists and languages searched on InnerTube. The result is
     * interleaved by primary artist so no two consecutive rows are the same
     * singer, and language-filtered against the listener's profile.
     */
    suspend fun getInstantMixTracks(context: Context): List<Song> = withContext(Dispatchers.IO) {
        val allowed = UserTasteEngine.allowedLanguages()
        val selected = LinkedHashMap<String, Song>()
        val seenSignatures = HashSet<String>()

        val disliked = UserTasteEngine.dislikedIds()
        fun add(song: Song): Boolean {
            if (song.videoId.isBlank()) return false
            if (selected.size >= MAX_INSTANT_MIX_TRACKS) return false
            if (isRecentlySkipped(song.videoId) || song.videoId in disliked) return false
            if (!SongContentFilter.isAllowed(song)) return false
            if (isAiSlop(song.title, song.artist, song.albumName)) return false
            if (!LanguageTrackFilter.isAllowedFor(allowed, song.title, song.artist, song.albumName)) {
                return false
            }
            if (selected.containsKey(song.videoId)) return false
            val signature = UserTasteEngine.trackSignature(song.title, song.artist)
            if (!signature.startsWith("|") && !seenSignatures.add(signature)) return false
            selected[song.videoId] = song
            return true
        }

        // 1. Most-played with repeat + completion evidence.
        UserTasteEngine.topPlayedSongs(MAX_INSTANT_MIX_TRACKS, minPlays = 2).forEach { add(it) }

        // 2. The device's own play counts, newest first within equal counts.
        RecentPlays.frequentSongs(MAX_INSTANT_MIX_TRACKS).forEach { add(it) }

        // 3. Recent favourites and the current greeting-carousel pool.
        UserTasteEngine.topAffinitySongs(MAX_INSTANT_MIX_TRACKS).forEach { add(it) }
        // Online-only by construction (and re-filtered on read), so Auto
        // Mix inherits a clean streaming queue from the Time-of-Day mix.
        getTimeOfDayTracks().forEach { add(it) }

        // 4. This month's actual plays.
        runCatching { ListeningStats.summary(ReplayPeriod.THIS_MONTH)?.songs.orEmpty() }
            .getOrDefault(emptyList())
            .filter { it.plays >= 1 }
            .forEach { add(it.song) }

        // 5. Downloaded / cached music, which is certainly playable offline.
        AudioCache.cachedSongs().forEach { add(it.song) }

        // 6. Newest device history rows.
        RecentPlays.songs.value.forEach { add(it) }

        // 7. Novelty slot: reserve ~30% of the mix for fresh tracks from
        //    the listener's own artists/languages, instead of filling all
        //    40 slots from history in the same order every tap.
        val knownPool = selected.values.toList()
        selected.clear()
        seenSignatures.clear()
        val knownQuota = (MAX_INSTANT_MIX_TRACKS * 7) / 10
        // Seeded rotation by day + tap count: the first tap of the day is
        // the day's mix, and every re-tap rotates to a fresh order of the
        // same evidence rather than replaying the identical queue.
        val tapRotation = autoMixTapCount.getAndIncrement()
        val daySeed = (System.currentTimeMillis() / 86_400_000L) +
            tasteSeedRotationOffset + tapRotation
        knownPool.shuffled(kotlin.random.Random(daySeed)).forEach { song ->
            if (selected.size < knownQuota) add(song)
        }
        if (!AppSettings.isOffline) {
            val novelty = scoreAndRankCandidates(
                deduplicateSongs(instantMixSupplement()),
                UserTasteEngine.topArtistNames(6)
                    .mapTo(HashSet()) { UserTasteEngine.normalizePrimaryArtist(it) },
            )
            novelty.forEach { add(it) }
        }
        // Backfill with the rest of the known pool.
        knownPool.forEach { add(it) }

        // 8. Device music, last resort for a listener with no online history.
        if (selected.size < MIN_INSTANT_MIX_TRACKS) {
            runCatching { LocalMediaRepository.getLocalMusic(context).take(MAX_INSTANT_MIX_TRACKS) }
                .getOrDefault(emptyList())
                .forEach { add(it) }
        }

        interleaveByArtist(selected.values.toList()).take(MAX_INSTANT_MIX_TRACKS)
    }

    /**
     * InnerTube searches for the listener's own lead artists and languages,
     * used to top an Auto Mix up when the local pool cannot fill it.
     */
    private suspend fun instantMixSupplement(): List<Song> = coroutineScope {
        val artists = UserTasteEngine.topArtistNames(4)
        val languages = UserTasteEngine.allowedLanguages().take(2)
        val vibe = UserTasteEngine.topVibes(1).firstOrNull()
        // Interleave artist and language queries before truncating, or the
        // language/vibe queries never run (4 artist queries filled the cap).
        val queries = buildList {
            languages.forEach { language ->
                add("${LanguageTrackFilter.labelFor(language)} ${vibe ?: "hits"} songs")
            }
            artists.forEach { add("$it songs") }
        }.filter { it.isNotBlank() }.distinct().take(RADIO_SUPPLEMENT_QUERIES + 2)

        if (queries.isEmpty()) return@coroutineScope emptyList()
        queries.map { query ->
            async {
                runCatching {
                    searchSongs(query)
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
    }

    /**
     * Reorders [songs] so the same primary artist never lands twice in a row.
     * Greedy: take the next row whose artist differs from the last one, and only
     * fall back to repeating when nothing else is left.
     */
    private fun interleaveByArtist(songs: List<Song>): List<Song> {
        if (songs.size < 2) return songs
        val remaining = songs.toMutableList()
        val out = ArrayList<Song>(songs.size)
        while (remaining.isNotEmpty()) {
            val lastArtist = out.lastOrNull()?.let { UserTasteEngine.normalizePrimaryArtist(it.artist) }
            val index = remaining.indexOfFirst {
                UserTasteEngine.normalizePrimaryArtist(it.artist) != lastArtist
            }
            out.add(remaining.removeAt(if (index >= 0) index else 0))
        }
        return out
    }

    private fun deduplicateSongs(songs: List<Song>): List<Song> {
        val seenIds = HashSet<String>()
        val seenSigs = HashSet<String>()
        return songs.filter { song ->
            if (song.videoId.isBlank()) return@filter false
            val sig = UserTasteEngine.trackSignature(song.title, song.artist)
            seenIds.add(song.videoId) && (sig.startsWith("|") || seenSigs.add(sig))
        }
    }

    fun diversifyByArtist(
        songs: Iterable<Song>,
        maxPerArtist: Int = 2,
        minArtistGap: Int = 3,
    ): List<Song> = roundRobinByArtist(songs.toList(), maxPerArtist, minArtistGap) {
        UserTasteEngine.normalizePrimaryArtist(it.artist).takeIf(String::isNotBlank)
    }

    fun diversifyByArtist(
        items: List<ShelfItem>,
        maxPerArtist: Int = 2,
        minArtistGap: Int = 3,
    ): List<ShelfItem> = roundRobinByArtist(items, maxPerArtist, minArtistGap, ::homeItemArtistKey)

    private fun <T> roundRobinByArtist(
        items: List<T>,
        maxPerArtist: Int,
        minArtistGap: Int,
        artistKey: (T) -> String?,
    ): List<T> {
        val remaining = items.toMutableList()
        val counts = HashMap<String, Int>()
        val lastPositions = HashMap<String, Int>()
        val result = ArrayList<T>(items.size)
        val artistLimit = maxPerArtist.coerceAtLeast(1)
        val gap = minArtistGap.coerceAtLeast(1)

        while (remaining.isNotEmpty()) {
            val index = remaining.indexOfFirst { item ->
                val artist = artistKey(item) ?: return@indexOfFirst true
                counts.getOrDefault(artist, 0) < artistLimit &&
                    (lastPositions[artist]?.let { result.size - it >= gap } ?: true)
            }
            if (index < 0) break
            val item = remaining.removeAt(index)
            val artist = artistKey(item)
            if (artist != null) {
                counts[artist] = counts.getOrDefault(artist, 0) + 1
                lastPositions[artist] = result.size
            }
            result += item
        }
        return result
    }

    private fun releaseYearOf(title: String, subtitle: String): Int? =
        RELEASE_YEAR_PATTERN.findAll(subtitle).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
            ?: RELEASE_YEAR_PATTERN.findAll(title).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    private fun historyEraLabels(songs: List<Song>): List<String> =
        songs.mapNotNull { song ->
            RELEASE_YEAR_PATTERN.find("${song.albumName.orEmpty()} ${song.title}")
                ?.groupValues?.get(1)
                ?.toIntOrNull()
                ?.takeIf { it in 1900..CURRENT_RELEASE_YEAR }
                ?.let { "${it / 10 * 10}s" }
        }.groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(3)

    private fun isRecentRelease(title: String, subtitle: String): Boolean {
        val metadata = "$title $subtitle"
        val year = releaseYearOf(title, subtitle) ?: return false
        return year in (CURRENT_RELEASE_YEAR - 1)..CURRENT_RELEASE_YEAR &&
            !NEW_RELEASE_BLOCKLIST.containsMatchIn(metadata)
    }

    private fun List<Song>.toShelfItems(): List<ShelfItem> = map { song ->
        ShelfItem(
            title = song.title,
            subtitle = song.artist,
            thumbnailUrl = song.thumbnailUrl,
            videoId = song.videoId,
            browseId = null,
        )
    }
}
