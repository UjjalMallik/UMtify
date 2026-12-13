package com.music.bitchord.playback.smart

import android.content.Context
import android.os.SystemClock
import com.music.bitchord.data.ArtistAvatarCache
import com.music.bitchord.data.LanguageTrackFilter
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongContentFilter
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.stats.ReplayPeriod
import com.music.bitchord.data.stats.UserTasteEngine
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.MAX_QUEUED_AUTOPLAY
import com.music.bitchord.playback.QueueBuilder
import com.music.bitchord.playback.youtubeSeedFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Intelligent music recommendation, AutoPlay radio, and Home feed personalization engine.
 *
 * Provides:
 *  - Multi-seed radio blending from the unified [UserTasteEngine] profile.
 *  - Smart affinity scoring with repeat play, completion, and early-skip (<20s) penalties.
 *  - Home-wide cross-shelf deduplication (zero duplicate tracks within or across shelves).
 *  - UGC / spam playlist and unpersonalized viral feed filtering.
 *  - Spotify-inspired Home shelves: Quick picks, Your favorite artists, Best of artists
 *    ("This Is"), Your top mixes, Recommended for today, Recommended stations,
 *    Popular albums and singles, and strict-novelty Discover.
 */
object RecommendationEngine {

    const val SMART_THIS_IS_PREFIX = "smart:thisis:"
    const val SMART_MIX_PREFIX = "smart:mix:"
    const val SMART_RADIO_PREFIX = "smart:radio:"

    private const val SKIP_EXPIRY_MS = 24 * 60 * 60 * 1000L // 24 hours
    private val recentSkips = ConcurrentHashMap<String, Long>()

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
     * Loads, multi-seed blends, scores, and resolves the next AutoPlay queue batch.
     */
    suspend fun loadAutoplayTracks(
        existing: List<Song>,
        seedSong: Song,
        limit: Int = MAX_QUEUED_AUTOPLAY,
    ): Result<List<Song>> = withContext(Dispatchers.IO) {
        val primarySeed = youtubeSeedFor(seedSong) ?: return@withContext Result.success(emptyList())

        val recentSeeds = mutableListOf(seedSong)
        for (song in existing.asReversed()) {
            if (recentSeeds.size >= 3) break
            if (UserTasteEngine.isEligibleMixSeed(song) &&
                recentSeeds.none { QueueBuilder.isSameRecording(it, song) }
            ) {
                recentSeeds.add(song)
            }
        }

        val seedArtists = recentSeeds.flatMap { QueueBuilder.artistSet(it.artist) }.take(3).toSet()

        val primaryCandidates = YtMusicRepository.radio(primarySeed).getOrElse {
            return@withContext Result.failure(it)
        }

        val allCandidates = mutableListOf<Song>()
        allCandidates.addAll(primaryCandidates)

        if (allCandidates.size < 15 && recentSeeds.size > 1) {
            val secondarySeedId = youtubeSeedFor(recentSeeds[1])
            if (secondarySeedId != null && secondarySeedId != primarySeed) {
                YtMusicRepository.radio(secondarySeedId).onSuccess { secondaryList ->
                    for (candidate in secondaryList) {
                        if (allCandidates.none { QueueBuilder.isSameRecording(it, candidate) }) {
                            allCandidates.add(candidate)
                        }
                    }
                }
            }
        }

        val category = seedSong.playbackSource.orEmpty()
        val isBengaliExplore = LanguageTrackFilter.isBengaliCategory(category) ||
            (seedSong.playbackSourceType == PlaybackSourceType.EXPLORE && LanguageTrackFilter.isBengali(seedSong.title, seedSong.artist))
        val isHindiExplore = LanguageTrackFilter.isHindiCategory(category) ||
            (seedSong.playbackSourceType == PlaybackSourceType.EXPLORE && LanguageTrackFilter.isHindi(seedSong.title, seedSong.artist))

        var languageFiltered = when {
            isBengaliExplore -> allCandidates.filter { LanguageTrackFilter.isBengali(it.title, it.artist, it.albumName) }
            isHindiExplore -> allCandidates.filter { LanguageTrackFilter.isHindi(it.title, it.artist, it.albumName) }
            else -> allCandidates
        }

        if (languageFiltered.size < limit && (isBengaliExplore || isHindiExplore)) {
            val query = if (isBengaliExplore) "Bengali songs ${seedSong.artist}" else "Hindi songs ${seedSong.artist}"
            val extraTracks = runCatching {
                YtMusicRepository.searchPage(query, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
            }.getOrDefault(emptyList()).mapNotNull { sr ->
                (sr as? SearchResult.Track)?.song ?: (sr as? SearchResult.TopTrack)?.song
            }
            val cleanExtra = if (isBengaliExplore) {
                extraTracks.filter { LanguageTrackFilter.isBengali(it.title, it.artist, it.albumName) }
            } else {
                extraTracks.filter { LanguageTrackFilter.isHindi(it.title, it.artist, it.albumName) }
            }
            languageFiltered = (languageFiltered + cleanExtra).distinctBy { it.videoId }
        }

        val filteredCandidates = languageFiltered.filter { SongContentFilter.isAllowed(it) }
        val scoredCandidates = scoreAndRankCandidates(filteredCandidates, seedArtists)

        val recentWindow = existing.takeLast(30)
        val favoriteSeeds = UserTasteEngine.topAffinitySongs(limit * 2)
            .filter { UserTasteEngine.isEligibleMixSeed(it) }
            .filter { candidate ->
                recentWindow.none { QueueBuilder.isSameRecording(it, candidate) }
            }
        val favoriteTarget = (limit * 0.35).roundToInt()
        val favorites = favoriteSeeds.take(favoriteTarget)
        val favoriteIds = favorites.mapTo(mutableSetOf()) { it.videoId }
        val discoveries = scoredCandidates.filterNot { it.videoId in favoriteIds }
        val blendedCandidates = (favorites + discoveries).take(limit)

        val extra = QueueBuilder.extend(existing, blendedCandidates, limit)
        if (extra.isEmpty()) return@withContext Result.success(emptyList())

        Result.success(
            extra.map {
                it.copy(
                    radioName = seedSong.radioName,
                    playbackSource = seedSong.playbackSource,
                    playbackSourceType = seedSong.playbackSourceType,
                    playbackSourceId = seedSong.playbackSourceId,
                )
            },
        )
    }

    private suspend fun scoreAndRankCandidates(
        candidates: List<Song>,
        seedArtists: Set<String>,
    ): List<Song> {
        val summary = runCatching { ListeningStats.summary(ReplayPeriod.THIS_MONTH) }.getOrNull()
        val playCountsBySong = summary?.songs?.associate { it.song.videoId to it.plays }.orEmpty()
        val playCountsByArtist = summary?.artists?.associate { it.title.lowercase(Locale.ROOT) to it.plays }.orEmpty()

        return candidates
            .mapIndexed { index, song ->
                var score = (100.0 - (index * 2.0)).coerceAtLeast(10.0)
                val songArtists = QueueBuilder.artistSet(song.artist)

                if (songArtists.any { it in seedArtists }) {
                    score += 30.0
                }

                val trackPlays = playCountsBySong[song.videoId] ?: 0
                if (trackPlays > 0) {
                    score += min(trackPlays * 8.0, 25.0)
                }

                val artistPlays = songArtists.mapNotNull { playCountsByArtist[it] }.maxOrNull() ?: 0
                if (artistPlays > 0) {
                    score += min(artistPlays * 3.0, 20.0)
                }

                score += UserTasteEngine.affinityFor(song) * 2.5

                when (song.sourceQuality?.uppercase(Locale.ROOT)) {
                    "LOSSLESS" -> score += 12.0
                    "HIGH" -> score += 6.0
                }

                if (isRecentlySkipped(song.videoId)) {
                    score -= 60.0
                }

                if (song.isVideo) {
                    score -= 20.0
                }

                song to score
            }
            .filter { it.second > 0.0 }
            .sortedByDescending { it.second }
            .map { it.first }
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

    fun init(context: Context) {
        val dir = File(context.filesDir, "recommendations").apply { mkdirs() }
        baseDir = dir
        scope.launch {
            loadPersistedLogs(dir)
            refreshSmartShelves(context)
        }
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

    fun getTimeOfDayTracks(): List<Song> = currentTimeOfDayTracks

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

    suspend fun refreshSmartShelves(context: Context) = withContext(Dispatchers.IO) {
        cachedTimeOfDayShelf = generateTimeOfDayShelf(context)
        cachedTopArtistsShelf = generateTopArtistsShelf(context)
        cachedTasteShelves = generateTasteShelves(context)
    }

    fun refreshSmartShelvesAsync(
        context: Context,
        onNewShelves: (List<HomeShelf>) -> Unit,
    ) {
        scope.launch {
            refreshSmartShelves(context)
            val smart = getSmartShelves()
            withContext(Dispatchers.Main) {
                onNewShelves(smart)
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
    fun deduplicateAndFilterHomeShelves(shelves: List<HomeShelf>): List<HomeShelf> {
        val topArtistKeys = UserTasteEngine.topNArtistKeys(5)
        val allUserArtistKeys = UserTasteEngine.topArtists(25).mapTo(HashSet()) { it.key }
        val userLanguages = UserTasteEngine.topLanguages()
        val knownTrackIds = UserTasteEngine.knownTrackIds()
        val knownTrackSignatures = UserTasteEngine.knownTrackSignatures()

        val seenTrackIds = HashSet<String>()
        val seenTrackSignatures = HashSet<String>()
        val seenBrowseIds = HashSet<String>()
        val seenShelfTitles = HashSet<String>()

        val result = mutableListOf<HomeShelf>()

        for (rawShelf in shelves) {
            val title = rawShelf.title.trim()
            val titleLower = title.lowercase(Locale.ROOT)
            if (titleLower.isEmpty()) continue

            // Completely remove "Because You Played" & "Similar to"
            if (isForbiddenShelfTitle(titleLower)) continue

            // Filter out unpersonalized viral/chart feeds unless they match user taste
            if (isUnpersonalizedViralShelf(titleLower, rawShelf.items, allUserArtistKeys, userLanguages)) {
                continue
            }

            if (!seenShelfTitles.add(titleLower)) continue

            val isDiscoverShelf = titleLower == "discover"
            val isArtistRow = titleLower == "your favorite artists" ||
                titleLower == "your top artists" ||
                titleLower == "top artists"

            val filteredItems = rawShelf.items.filter { item ->
                if (!SongContentFilter.isAllowed(item)) return@filter false
                if (!isArtistRow && isSpamOrLowQualityPlaylistItem(item)) return@filter false

                val videoId = item.videoId?.trim().orEmpty()
                val browseId = item.browseId?.trim().orEmpty()

                if (videoId.isNotBlank()) {
                    if (isRecentlySkipped(videoId)) return@filter false
                    val artist = InnertubeParser.artistFromSubtitle(item.subtitle)
                    val sig = UserTasteEngine.trackSignature(item.title, artist)
                    val primaryArtist = UserTasteEngine.normalizePrimaryArtist(artist)

                    if (isDiscoverShelf) {
                        if (videoId in knownTrackIds || sig in knownTrackSignatures) return@filter false
                        if (primaryArtist.isNotBlank() && primaryArtist in topArtistKeys) return@filter false
                    }

                    if (!seenTrackIds.add(videoId)) return@filter false
                    if (sig.isNotBlank() && !sig.startsWith("|") && !seenTrackSignatures.add(sig)) return@filter false
                    true
                } else if (browseId.isNotBlank()) {
                    // Deduplicate non-track cards (albums, playlists, artists, mixes)
                    val dedupeKey = if (isArtistRow) {
                        "artist:${item.title.lowercase(Locale.ROOT).trim()}"
                    } else {
                        "browse:$browseId"
                    }
                    seenBrowseIds.add(dedupeKey)
                } else {
                    false
                }
            }

            if (filteredItems.isNotEmpty()) {
                result.add(
                    if (filteredItems.size == rawShelf.items.size) rawShelf else rawShelf.copy(items = filteredItems),
                )
            }
        }
        return result
    }

    private fun isForbiddenShelfTitle(titleLower: String): Boolean =
        titleLower.contains("because you play") ||
            titleLower.startsWith("similar to") ||
            titleLower.startsWith("tương tự như") ||
            titleLower.contains("local → online") ||
            titleLower.contains("local -> online")

    private fun isUnpersonalizedViralShelf(
        titleLower: String,
        items: List<ShelfItem>,
        userArtistKeys: Set<String>,
        userLanguages: Set<String>,
    ): Boolean {
        val isViralTitle = UNPERSONALIZED_VIRAL_SHELF_TITLES.any { titleLower == it || titleLower.startsWith("$it ") }
        if (!isViralTitle) return false
        if (userArtistKeys.isEmpty() || items.isEmpty()) return true
        val matchCount = items.count { item ->
            val artistKey = UserTasteEngine.normalizePrimaryArtist(InnertubeParser.artistFromSubtitle(item.subtitle))
            val matchesArtist = artistKey.isNotBlank() && artistKey in userArtistKeys
            val matchesLang = when {
                "bengali" in userLanguages -> LanguageTrackFilter.isBengali(item.title, item.subtitle)
                "hindi" in userLanguages -> LanguageTrackFilter.isHindi(item.title, item.subtitle)
                else -> false
            }
            matchesArtist || matchesLang
        }
        return matchCount.toDouble() / items.size.toDouble() < 0.30
    }

    private fun isSpamOrLowQualityPlaylistItem(item: ShelfItem): Boolean {
        if (!item.videoId.isNullOrBlank()) return false
        val browseId = item.browseId?.trim().orEmpty()
        if (browseId.startsWith("smart:") || browseId.startsWith("MPREb") || browseId.startsWith("OLAK5uy_") || browseId.startsWith("UC")) {
            return false
        }
        val titleLower = item.title.lowercase(Locale.ROOT).trim()
        val subtitleLower = item.subtitle.lowercase(Locale.ROOT).trim()
        if (titleLower.length <= 2) return true
        if (GENERIC_SPAM_PLAYLIST_PATTERNS.any { pattern ->
                titleLower == pattern ||
                    titleLower.startsWith("$pattern ") ||
                    titleLower.endsWith(" $pattern")
            }
        ) {
            return true
        }
        // Personal low-view UGC playlists often have "Playlist • <random user>" with generic words
        if ((browseId.startsWith("VLPL") || browseId.startsWith("PL")) &&
            subtitleLower.contains("playlist") &&
            !subtitleLower.contains("youtube music") &&
            !subtitleLower.contains("spotify")
        ) {
            return true
        }
        return false
    }

    /**
     * Generates all Spotify-inspired personalized Home shelves from [UserTasteEngine].
     */
    private suspend fun generateTasteShelves(context: Context): List<HomeShelf> = coroutineScope {
        val topTracks = UserTasteEngine.topAffinitySongs(24)
        val topArtists = UserTasteEngine.topArtists(12)
        val topArtistNames = topArtists.map { it.label }.filter { it.isNotBlank() }

        // Seed pool: combine top affinity tracks + search hits for top artists if needed
        val seedTracks = topTracks.toMutableList()
        if (seedTracks.size < 6 && topArtistNames.isNotEmpty() && !AppSettings.isOffline) {
            val artistSearchTracks = topArtistNames.take(4).map { artist ->
                async {
                    runCatching {
                        YtMusicRepository.searchPage(artist, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                            .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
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

        // 1. Quick picks (8-12 highest-affinity tracks)
        val quickPicksPool = mutableListOf<Song>()
        quickPicksPool.addAll(seedTracks)
        if (quickPicksPool.size < 10) {
            runCatching {
                ListeningStats.summary(ReplayPeriod.ALL_TIME)?.songs?.map { it.song }.orEmpty()
            }.getOrDefault(emptyList()).let { quickPicksPool.addAll(it) }
            quickPicksPool.addAll(AudioCache.cachedSongs().map { it.song })
        }
        val quickPicks = deduplicateSongs(quickPicksPool.filter { SongContentFilter.isAllowed(it) && !isRecentlySkipped(it.videoId) })
            .take(12)

        val quickPickIds = quickPicks.mapTo(HashSet()) { it.videoId }
        val quickPickSigs = quickPicks.mapTo(HashSet()) { UserTasteEngine.trackSignature(it.title, it.artist) }

        if (AppSettings.isOffline || (seedTracks.isEmpty() && topArtistNames.isEmpty())) {
            return@coroutineScope buildList {
                if (quickPicks.isNotEmpty()) {
                    add(
                        HomeShelf(
                            title = "Quick picks",
                            subtitle = "Your top picks right now",
                            items = quickPicks.toShelfItems(),
                        ),
                    )
                }
            }
        }

        // Fetch multi-seed candidates in parallel from radio + top artist searches + albums
        val radioSeeds = seedTracks.take(5).mapNotNull { youtubeSeedFor(it) }.distinct()
        val radioDeferred = radioSeeds.map { seedId ->
            async { runCatching { YtMusicRepository.radio(seedId).getOrNull().orEmpty() }.getOrDefault(emptyList()) }
        }
        val artistTracksDeferred = topArtistNames.take(5).map { artist ->
            async {
                runCatching {
                    YtMusicRepository.searchPage(artist, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                        .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
                        .take(8)
                }.getOrDefault(emptyList())
            }
        }
        val albumsDeferred = topArtistNames.take(4).map { artist ->
            async {
                runCatching {
                    YtMusicRepository.searchPage(artist, SearchFilter.ALBUMS).getOrNull()?.rows.orEmpty()
                        .filterIsInstance<SearchResult.Browse>()
                        .map { it.item }
                        .filter { it.type == BrowseType.ALBUM }
                        .take(4)
                }.getOrDefault(emptyList())
            }
        }

        // Secondary artist seeds for Discover (6th-10th artists or vibe-based search)
        val secondaryArtists = topArtistNames.drop(5).take(4)
        val discoverQuery = when {
            secondaryArtists.isNotEmpty() -> secondaryArtists.first()
            "bengali" in UserTasteEngine.topLanguages() -> "indie bengali acoustic songs"
            "hindi" in UserTasteEngine.topLanguages() -> "indie hindi acoustic songs"
            else -> "indie acoustic chill songs"
        }
        val discoverSearchDeferred = async {
            runCatching {
                YtMusicRepository.searchPage(discoverQuery, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                    .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
            }.getOrDefault(emptyList())
        }

        val rawCandidates = (radioDeferred.awaitAll().flatten() + artistTracksDeferred.awaitAll().flatten())
            .filter { SongContentFilter.isAllowed(it) && !isRecentlySkipped(it.videoId) }
        val distinctCandidates = deduplicateSongs(rawCandidates)
        val seedArtistKeys = topArtistNames.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val rankedCandidates = scoreAndRankCandidates(distinctCandidates, seedArtistKeys)

        // 2. Best of artists ("This Is [Artist]") for top 4-6 artists
        val thisIsItems = topArtistNames.take(6).map { artistName ->
            val key = artistName.lowercase(Locale.ROOT)
            val avatar = ArtistAvatarCache.get(key)
                ?: ArtistFacts.imageFor(key)
                ?: quickPicks.firstOrNull { UserTasteEngine.normalizePrimaryArtist(it.artist) == key }?.thumbnailUrl
            ShelfItem(
                title = "This Is $artistName",
                subtitle = "Essential tracks • $artistName",
                thumbnailUrl = avatar,
                videoId = null,
                browseId = "$SMART_THIS_IS_PREFIX$artistName",
            )
        }

        // 3. Your top mixes (Taste clusters: Top Artist Mix, Decade Mix, Vibe Mix, Chill Mix)
        val topMixItems = buildTopMixItems(topArtistNames, quickPicks)

        // 4. Recommended for today (zero overlap with Quick picks)
        val recommendedPool = rankedCandidates.filter { song ->
            song.videoId !in quickPickIds &&
                UserTasteEngine.trackSignature(song.title, song.artist) !in quickPickSigs
        }
        val recommended = diversifyByArtist(recommendedPool, maxPerArtist = 2).take(12)
        val recommendedIds = recommended.mapTo(HashSet()) { it.videoId }
        val recommendedSigs = recommended.mapTo(HashSet()) { UserTasteEngine.trackSignature(it.title, it.artist) }

        // 5. Recommended stations / Popular radio ([Artist] Radio)
        val stationItems = topArtistNames.take(8).map { artistName ->
            val key = artistName.lowercase(Locale.ROOT)
            val avatar = ArtistAvatarCache.get(key)
                ?: ArtistFacts.imageFor(key)
                ?: quickPicks.firstOrNull { UserTasteEngine.normalizePrimaryArtist(it.artist) == key }?.thumbnailUrl
            ShelfItem(
                title = "$artistName Radio",
                subtitle = "Radio • Based on $artistName",
                thumbnailUrl = avatar,
                videoId = null,
                browseId = "$SMART_RADIO_PREFIX$artistName",
            )
        }

        // 6. Popular albums and singles
        val albumItems = albumsDeferred.awaitAll().flatten()
            .distinctBy { it.browseId }
            .take(12)
            .map { album ->
                ShelfItem(
                    title = album.title,
                    subtitle = album.subtitle.ifBlank { "Album" },
                    thumbnailUrl = album.thumbnailUrl,
                    videoId = null,
                    browseId = album.browseId,
                )
            }

        // 7. Discover (strict novelty: exclude history/library/favorites, top 5 artists, and prior shelves)
        val knownIds = UserTasteEngine.knownTrackIds()
        val knownSigs = UserTasteEngine.knownTrackSignatures()
        val top5Artists = UserTasteEngine.topNArtistKeys(5)
        val discoverRaw = (discoverSearchDeferred.await() + rankedCandidates)
            .filter { song ->
                val sig = UserTasteEngine.trackSignature(song.title, song.artist)
                val primaryArtist = UserTasteEngine.normalizePrimaryArtist(song.artist)
                SongContentFilter.isAllowed(song) &&
                    !isRecentlySkipped(song.videoId) &&
                    song.videoId !in knownIds &&
                    sig !in knownSigs &&
                    song.videoId !in quickPickIds &&
                    sig !in quickPickSigs &&
                    song.videoId !in recommendedIds &&
                    sig !in recommendedSigs &&
                    (primaryArtist.isBlank() || primaryArtist !in top5Artists)
            }
        val discover = diversifyByArtist(deduplicateSongs(discoverRaw), maxPerArtist = 1).take(12)

        buildList {
            if (quickPicks.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Quick picks",
                        subtitle = "Your top picks right now",
                        items = quickPicks.toShelfItems(),
                    ),
                )
            }
            if (thisIsItems.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Best of artists",
                        subtitle = "This Is your favorite artists",
                        items = thisIsItems,
                    ),
                )
            }
            if (topMixItems.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Your top mixes",
                        subtitle = "Made for your taste clusters",
                        items = topMixItems,
                    ),
                )
            }
            if (recommended.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Recommended for today",
                        subtitle = "Matched to your favorite artists & vibe",
                        items = recommended.toShelfItems(),
                    ),
                )
            }
            if (stationItems.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Recommended stations",
                        subtitle = "Endless radio from artists you love",
                        items = stationItems,
                    ),
                )
            }
            if (albumItems.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Popular albums and singles",
                        subtitle = "Releases tailored to your taste",
                        items = albumItems,
                    ),
                )
            }
            if (discover.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Discover",
                        subtitle = "Fresh tracks outside your usual rotation",
                        items = discover.toShelfItems(),
                    ),
                )
            }
        }
    }

    private fun buildTopMixItems(
        topArtistNames: List<String>,
        seedTracks: List<Song>,
    ): List<ShelfItem> {
        if (topArtistNames.isEmpty() && seedTracks.isEmpty()) return emptyList()
        val mixes = mutableListOf<ShelfItem>()
        val leadCover = seedTracks.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
        val secondCover = seedTracks.drop(1).firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl ?: leadCover
        val thirdCover = seedTracks.drop(2).firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl ?: leadCover

        if (topArtistNames.isNotEmpty()) {
            val artistSubtitle = topArtistNames.take(3).joinToString(", ") +
                if (topArtistNames.size > 3) " and more" else ""
            mixes.add(
                ShelfItem(
                    title = "${topArtistNames.first()} Mix",
                    subtitle = artistSubtitle,
                    thumbnailUrl = ArtistAvatarCache.get(topArtistNames.first().lowercase(Locale.ROOT)) ?: leadCover,
                    videoId = null,
                    browseId = "${SMART_MIX_PREFIX}top_artist",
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
        mixes.add(
            ShelfItem(
                title = vibeLabel,
                subtitle = "Curated from your listening mood",
                thumbnailUrl = secondCover,
                videoId = null,
                browseId = "${SMART_MIX_PREFIX}vibe_cluster",
            ),
        )

        mixes.add(
            ShelfItem(
                title = "2010s & Classics Mix",
                subtitle = "Timeless favorites & similar era tracks",
                thumbnailUrl = thirdCover,
                videoId = null,
                browseId = "${SMART_MIX_PREFIX}decade_2010s",
            ),
        )

        mixes.add(
            ShelfItem(
                title = "Chill Mix",
                subtitle = "Laid-back tracks tailored to your taste",
                thumbnailUrl = seedTracks.lastOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl ?: leadCover,
                videoId = null,
                browseId = "${SMART_MIX_PREFIX}chill",
            ),
        )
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
                        YtMusicRepository.searchPage("$artist top songs", SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                            .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                val songs = deduplicateSongs((artistSongs + fallback).filter { SongContentFilter.isAllowed(it) }).take(25)
                "This Is $artist" to songs
            }
            browseId.startsWith(SMART_RADIO_PREFIX) -> {
                val artist = browseId.removePrefix(SMART_RADIO_PREFIX).trim()
                val searchHits = runCatching {
                    YtMusicRepository.searchPage(artist, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                        .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
                }.getOrDefault(emptyList())
                val radioTracks = searchHits.firstOrNull()?.let { seed ->
                    runCatching { YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty() }.getOrDefault(emptyList())
                }.orEmpty()
                val songs = deduplicateSongs((radioTracks + searchHits).filter { SongContentFilter.isAllowed(it) }).take(25)
                "$artist Radio" to songs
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
                val radioTracks = topSeeds.take(3).flatMap { seed ->
                    val id = youtubeSeedFor(seed) ?: return@flatMap emptyList()
                    runCatching { YtMusicRepository.radio(id).getOrNull().orEmpty() }.getOrDefault(emptyList())
                }
                val searchTracks = if (query.isNotBlank()) {
                    runCatching {
                        YtMusicRepository.searchPage(query, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                            .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                val songs = deduplicateSongs((radioTracks + searchTracks + topSeeds).filter { SongContentFilter.isAllowed(it) }).take(25)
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
     * Generates active Time-of-Day mix shelf.
     */
    suspend fun generateTimeOfDayShelf(context: Context): HomeShelf? = withContext(Dispatchers.IO) {
        val slot = getCurrentTimeSlot()
        val inSlotEntries = timeOfDayLogs.filter { entry ->
            when (slot) {
                TimeSlot.MORNING -> entry.hourOfDay in 5..11
                TimeSlot.AFTERNOON -> entry.hourOfDay in 12..16
                TimeSlot.EVENING -> entry.hourOfDay in 17..21
                TimeSlot.LATE_NIGHT -> entry.hourOfDay >= 22 || entry.hourOfDay <= 4
            }
        }

        val trackCountMap = inSlotEntries.groupingBy { it.trackId }.eachCount()
        val sortedSlotEntries = inSlotEntries.distinctBy { it.trackId }
            .sortedByDescending { trackCountMap[it.trackId] ?: 0 }

        val mixSongs = mutableListOf<Song>()
        val seenTrackIds = mutableSetOf<String>()
        val seenSignatures = mutableSetOf<String>()

        fun tryAddSong(song: Song): Boolean {
            val trackId = song.videoId.trim()
            if (trackId.isBlank()) return false
            val signature = UserTasteEngine.trackSignature(song.title, song.artist)
            if (trackId in seenTrackIds || (signature.isNotBlank() && signature in seenSignatures)) {
                return false
            }
            seenTrackIds.add(trackId)
            if (signature.isNotBlank()) seenSignatures.add(signature)
            mixSongs.add(song)
            return true
        }

        sortedSlotEntries.forEach { entry ->
            if (mixSongs.size < 15) {
                tryAddSong(
                    Song(
                        videoId = entry.trackId,
                        title = entry.title,
                        artist = entry.artist,
                        thumbnailUrl = entry.artworkUrl,
                    ),
                )
            }
        }

        if (mixSongs.size < 18 && !AppSettings.isOffline) {
            val radioSeed = mixSongs.firstOrNull()?.videoId?.takeIf { !it.startsWith("local:") }
            if (radioSeed != null) {
                runCatching { YtMusicRepository.radio(radioSeed).getOrNull() }
                    .getOrNull()
                    ?.forEach { candidate ->
                        if (mixSongs.size < 20 && SongContentFilter.isAllowed(candidate)) {
                            tryAddSong(candidate)
                        }
                    }
            }
        }

        if (mixSongs.size < 15) {
            val recentSongs = runCatching {
                ListeningStats.summary(ReplayPeriod.THIS_MONTH)?.songs?.map { it.song }.orEmpty() +
                    ListeningStats.summary(ReplayPeriod.ALL_TIME)?.songs?.map { it.song }.orEmpty()
            }.getOrDefault(emptyList())

            val extraCandidates = (recentSongs + AudioCache.cachedSongs().map { it.song }).shuffled()
            for (candidate in extraCandidates) {
                if (mixSongs.size >= 20) break
                if (SongContentFilter.isAllowed(candidate)) {
                    tryAddSong(candidate)
                }
            }
        }

        if (mixSongs.isEmpty()) {
            val localSongs = runCatching {
                LocalMediaRepository.getLocalMusic(context).take(15)
            }.getOrDefault(emptyList())
            for (local in localSongs) {
                if (mixSongs.size >= 10) break
                tryAddSong(local)
            }
        }

        if (mixSongs.isEmpty()) return@withContext null

        currentTimeOfDayTracks = mixSongs

        val leadCover = mixSongs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
        val shelfItems = mixSongs.take(20).map { song ->
            ShelfItem(
                title = song.title,
                subtitle = song.artist,
                thumbnailUrl = song.thumbnailUrl ?: leadCover,
                videoId = song.videoId,
                browseId = null,
            )
        }

        HomeShelf(
            title = slot.title,
            subtitle = slot.subtitle,
            items = shelfItems,
        )
    }

    /**
     * Generates "Your favorite artists" row from UserTasteEngine + ListeningStats + local plays.
     */
    suspend fun generateTopArtistsShelf(context: Context): HomeShelf? = withContext(Dispatchers.IO) {
        val artistScores = mutableMapOf<String, Double>()
        val artistLabels = mutableMapOf<String, String>()
        val artistArtwork = mutableMapOf<String, String?>()
        val artistBrowseIds = mutableMapOf<String, String?>()

        // 1. Unified UserTasteEngine (includes imported playlists, library, likes, repeats)
        UserTasteEngine.topArtists(15).forEach { entry ->
            artistScores[entry.key] = (artistScores[entry.key] ?: 0.0) + entry.score + 5.0
            artistLabels[entry.key] = entry.label
        }

        // 2. From ListeningStats
        runCatching {
            val summary = ListeningStats.summary(ReplayPeriod.ALL_TIME)
            summary?.artists?.forEach { entry ->
                val name = entry.title.trim()
                if (name.isNotBlank()) {
                    val key = name.lowercase(Locale.ROOT)
                    artistScores[key] = (artistScores[key] ?: 0.0) + entry.plays * 1.5
                    if (artistLabels[key].isNullOrBlank()) artistLabels[key] = name
                    if (artistArtwork[key].isNullOrBlank()) artistArtwork[key] = entry.artworkUrl
                    if (artistBrowseIds[key].isNullOrBlank()) artistBrowseIds[key] = entry.browseId
                }
            }
        }

        // 3. From Local play records
        localPlayMap.values.forEach { record ->
            val name = record.artist.trim()
            if (name.isNotBlank() && !name.equals("Unknown Artist", ignoreCase = true)) {
                val key = name.lowercase(Locale.ROOT)
                artistScores[key] = (artistScores[key] ?: 0.0) + record.plays + 1.0
                if (artistLabels[key].isNullOrBlank()) artistLabels[key] = name
                if (artistArtwork[key].isNullOrBlank()) artistArtwork[key] = record.artworkUrl
            }
        }

        if (artistScores.isEmpty()) {
            runCatching {
                LocalMediaRepository.getLocalMusic(context).forEach { song ->
                    val name = song.artist.trim()
                    if (name.isNotBlank() && !name.equals("Unknown Artist", ignoreCase = true)) {
                        val key = name.lowercase(Locale.ROOT)
                        artistScores[key] = (artistScores[key] ?: 0.0) + 1.0
                        if (artistLabels[key].isNullOrBlank()) artistLabels[key] = name
                        if (artistArtwork[key].isNullOrBlank()) artistArtwork[key] = song.thumbnailUrl
                    }
                }
            }
        }

        if (artistScores.isEmpty()) return@withContext null

        val topKeys = artistScores.entries
            .sortedByDescending { it.value }
            .take(10)
            .map { it.key }

        val shelfItems = topKeys.map { key ->
            val fallbackName = artistLabels[key]
                ?: key.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            val displayName = ArtistAvatarCache.getDisplayName(key) ?: fallbackName
            val officialAvatar = ArtistAvatarCache.get(key) ?: ArtistFacts.imageFor(key)
            if (officialAvatar == null) {
                ArtistAvatarCache.resolveInBackground(key)
            }
            val bestAvatar = officialAvatar ?: artistArtwork[key]
            val browseId = artistBrowseIds[key]
                ?: ArtistAvatarCache.getBrowseId(key)
                ?: ArtistFacts.browseIdFor(key)

            ShelfItem(
                title = displayName,
                subtitle = "Artist",
                thumbnailUrl = bestAvatar,
                videoId = null,
                browseId = browseId,
            )
        }

        HomeShelf(
            title = "Your favorite artists",
            subtitle = "Based on your listening & library",
            items = shelfItems,
        )
    }

    /**
     * Returns a shuffled mix of valid tracks (>= 30s) for the Instant Mix quick-play pill.
     */
    suspend fun getInstantMixTracks(context: Context): List<Song> = withContext(Dispatchers.IO) {
        val pool = mutableListOf<Song>()
        pool.addAll(currentTimeOfDayTracks)
        pool.addAll(UserTasteEngine.topAffinitySongs(25))
        runCatching {
            ListeningStats.summary(ReplayPeriod.THIS_MONTH)?.songs?.map { it.song }.orEmpty()
        }.getOrDefault(emptyList()).let { pool.addAll(it) }
        pool.addAll(AudioCache.cachedSongs().map { it.song })
        if (pool.size < 10) {
            runCatching { LocalMediaRepository.getLocalMusic(context).take(20) }.getOrDefault(emptyList()).let {
                pool.addAll(it)
            }
        }
        val seen = HashSet<String>()
        UserTasteEngine.eligibleMixSeeds(pool).filter { song ->
            song.videoId.isNotBlank() &&
                SongContentFilter.isAllowed(song) &&
                seen.add(UserTasteEngine.trackSignature(song.title, song.artist))
        }.shuffled().take(25)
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

    private fun diversifyByArtist(songs: List<Song>, maxPerArtist: Int): List<Song> {
        val counts = mutableMapOf<String, Int>()
        return songs.filter { song ->
            val artist = UserTasteEngine.normalizePrimaryArtist(song.artist)
            val count = counts.getOrDefault(artist, 0)
            if (count >= maxPerArtist) false else {
                counts[artist] = count + 1
                true
            }
        }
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
