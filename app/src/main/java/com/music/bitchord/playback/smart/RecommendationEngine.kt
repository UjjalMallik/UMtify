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
object RecommendationEngine {

    const val SMART_THIS_IS_PREFIX = "smart:thisis:"
    const val SMART_MIX_PREFIX = "smart:mix:"
    const val SMART_RADIO_PREFIX = "smart:radio:"

    private const val SKIP_EXPIRY_MS = 24 * 60 * 60 * 1000L // 24 hours
    private val recentSkips = ConcurrentHashMap<String, Long>()

    /** A standalone watch queue under this size gets targeted artist searches. */
    private const val MIN_RADIO_CANDIDATES = 15

    /** The Auto Mix queue aims for this many tracks, and never returns more than the cap. */
    private const val MIN_INSTANT_MIX_TRACKS = 25
    private const val MAX_INSTANT_MIX_TRACKS = 40

    /** How many distinct search queries a thin radio is topped up with. */
    private const val RADIO_SUPPLEMENT_QUERIES = 4

    /** Artist ceiling for general Home shelves; population shelves use broader mixes. */
    private const val MAX_HOME_ITEMS_PER_ARTIST = 2
    private const val CURRENT_RELEASE_YEAR = 2026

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

        if (allCandidates.size < MIN_RADIO_CANDIDATES) {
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

        val language = languageOf(seedSong)
        val languageFiltered = if (language == null) allCandidates else {
            allCandidates.filter { languageOf(it) == language }
        }
        val seedVibes = UserTasteEngine.moodKeywords(seedSong)
        val filteredCandidates = languageFiltered.filter { candidate ->
            val candidateVibes = UserTasteEngine.moodKeywords(candidate)
            SongContentFilter.isAllowed(candidate) &&
                !isAiSlop(candidate.title, candidate.artist, candidate.albumName) &&
                (seedVibes.isEmpty() || candidateVibes.any { it in seedVibes })
        }
        val scoredCandidates = scoreAndRankCandidates(filteredCandidates, seedArtists)
        val extra = diversifyByArtist(
            QueueBuilder.buildRadio(existing, seedSong, scoredCandidates, limit),
            maxPerArtist = 2,
            minArtistGap = 2,
        )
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
                    YtMusicRepository.searchPage(query, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                        .mapNotNull { row ->
                            (row as? SearchResult.Track)?.song ?: (row as? SearchResult.TopTrack)?.song
                        }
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

    @Volatile
    private var timeOfDayRotationOffset: Int = 0

    @Volatile
    private var tasteSeedRotationOffset: Int = 0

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

    suspend fun refreshSmartShelves(
        context: Context,
        rotateSeeds: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        if (rotateSeeds) {
            timeOfDayRotationOffset++
            tasteSeedRotationOffset++
        }
        generateTimeOfDayShelf(context)
            ?.takeIf { it.items.isNotEmpty() }
            ?.let { cachedTimeOfDayShelf = it }
        generateTopArtistsShelf(context)
            ?.takeIf { it.items.isNotEmpty() }
            ?.let { cachedTopArtistsShelf = it }
        val refreshedTasteShelves = generateTasteShelves(context).filter { it.items.isNotEmpty() }
        if (refreshedTasteShelves.isNotEmpty()) {
            val incoming = refreshedTasteShelves.associateByTo(LinkedHashMap()) {
                it.title.trim().lowercase(Locale.ROOT)
            }
            cachedTasteShelves = (
                cachedTasteShelves.map { existing ->
                    incoming.remove(existing.title.trim().lowercase(Locale.ROOT)) ?: existing
                } + incoming.values
                )
        }
    }

    fun refreshSmartShelvesAsync(
        context: Context,
        rotateSeeds: Boolean = false,
        onNewShelves: (List<HomeShelf>) -> Unit,
    ) {
        scope.launch {
            refreshSmartShelves(context, rotateSeeds = rotateSeeds)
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
        val allowedLanguages = UserTasteEngine.allowedLanguages()
        val knownTrackIds = UserTasteEngine.knownTrackIds()
        val knownTrackSignatures = UserTasteEngine.knownTrackSignatures()

        val seenTrackIds = HashSet<String>()
        val seenTrackSignatures = HashSet<String>()
        val seenBrowseIds = HashSet<String>()
        val seenShelfTitles = HashSet<String>()
        val homeArtistCounts = HashMap<String, Int>()

        val result = mutableListOf<HomeShelf>()

        for (rawShelf in shelves) {
            val title = rawShelf.title.trim()
            val titleLower = title.lowercase(Locale.ROOT)
            if (titleLower.isEmpty()) continue

            // Completely remove "Because You Played" & "Similar to"
            if (isForbiddenShelfTitle(titleLower)) continue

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
            val isCuratedPlaylistShelf = titleLower == "recommended playlists"
            val isArtistRow = titleLower == "your favorite artists" ||
                titleLower == "your top artists" ||
                titleLower == "top artists"
            // Recents, the Time-of-Day Flow and Listen again are the listener's
            // own history: that history is the evidence the language filter is
            // built from, so it must never be filtered by it.
            val isHistoryShelf = titleLower == "recents" ||
                titleLower == "listen again" ||
                isTimeOfDayTitle(titleLower)

            val filteredItems = rawShelf.items.filter { item ->
                if (!SongContentFilter.isAllowed(item)) return@filter false
                if (isAiSlop(item) && !(isCoversShelf && isValidCoverRemixItem(item))) return@filter false
                if (titleLower == "new releases" && !isRecentRelease(item.title, item.subtitle)) {
                    return@filter false
                }
                // Discover, Popular albums and singles, New releases and the
                // Auto Mix rows all pass through here, so one language rule
                // covers every generated shelf as well as the remote feed.
                // History and the listener's own artist row are exempt by
                // construction: a track or artist they already play is itself
                // the evidence the language filter is built from.
                if (!languageAllows(item, allowedLanguages, isHistoryShelf || isArtistRow)) {
                    return@filter false
                }
                if (!isArtistRow && !isCuratedPlaylistShelf && isSpamOrLowQualityPlaylistItem(item)) {
                    return@filter false
                }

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
                    if (!isArtistRow && !isHistoryShelf && !isPopulationShelf &&
                        !reserveArtistSlot(item, homeArtistCounts)
                    ) return@filter false
                    true
                } else if (browseId.isNotBlank()) {
                    // Deduplicate non-track cards (albums, playlists, artists, mixes)
                    val dedupeKey = if (isArtistRow) {
                        "artist:${item.title.lowercase(Locale.ROOT).trim()}"
                    } else {
                        "browse:$browseId"
                    }
                    if (!seenBrowseIds.add(dedupeKey)) return@filter false
                    if (!isArtistRow && !isHistoryShelf && !isPopulationShelf &&
                        !reserveArtistSlot(item, homeArtistCounts)
                    ) return@filter false
                    true
                } else {
                    false
                }
            }

            val shelfItems = if (isPopulationShelf) {
                diversifyByArtist(filteredItems.take(12), maxPerArtist = 2, minArtistGap = 3)
            } else {
                filteredItems
            }
            if (shelfItems.isNotEmpty() && (!isPopulationShelf || shelfItems.size >= 3)) {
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

    private fun isSpamOrLowQualityPlaylistItem(item: ShelfItem): Boolean {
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
        if ((browseId.startsWith("VLPL") || browseId.startsWith("PL")) &&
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
    private suspend fun generateTasteShelves(context: Context): List<HomeShelf> = coroutineScope {
        val topTracks = UserTasteEngine.recommendationHistorySongs(48)
        val topArtists = UserTasteEngine.topArtists(12)
        val topArtistNames = topArtists.map { it.label }.filter { it.isNotBlank() }

        // The taste pool combines actual recents, most-played, liked and saved
        // tracks, interleaved by artist before network results are added.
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
        val rotatedSeeds = rotateSongs(diversifiedSeeds, tasteSeedRotationOffset)
        val radioSeeds = rotatedSeeds.take(4).mapNotNull { youtubeSeedFor(it) }.distinct()
        val radioDeferred = radioSeeds.map { seedId ->
            async { runCatching { YtMusicRepository.radio(seedId).getOrNull().orEmpty() }.getOrDefault(emptyList()) }
        }
        val rotatedArtists = rotateStrings(tasteArtistNames, tasteSeedRotationOffset)
        val baseSongMixItems = buildTopMixItems(rotatedArtists, seedTracks)
        val albumsDeferred = rotatedArtists.take(6).map { artist ->
            async {
                runCatching {
                    YtMusicRepository.searchPage(artist, SearchFilter.ALBUMS).getOrNull()?.rows.orEmpty()
                        .filterIsInstance<SearchResult.Browse>()
                        .map { it.item }
                        .filter { it.type == BrowseType.ALBUM }
                        .take(3)
                }.getOrDefault(emptyList())
            }
        }
        // Curated playlist shelf built from the same taste profile: lead
        // artists, the languages actually listened to, a mood word and an era
        // term. This replaces the unpersonalized "community" shelf with real
        // matches instead of whatever user uploads YouTube happened to show.
        val playlistQueries = buildPlaylistQueries(rotatedArtists)
        val playlistsDeferred = playlistQueries.map { query ->
            async {
                runCatching {
                    YtMusicRepository.searchPage(query, SearchFilter.PLAYLISTS).getOrNull()?.rows.orEmpty()
                        .filterIsInstance<SearchResult.Browse>()
                        .map { it.item }
                        .filter { it.type == BrowseType.PLAYLIST || it.browseId.startsWith("VL") || it.browseId.startsWith("PL") }
                        .take(3)
                }.getOrDefault(emptyList())
            }
        }

        val languageLabels = allowedLanguageLabels()
        val historyEras = historyEraLabels(seedTracks)
        val mixQueries = buildList {
            if (baseSongMixItems.size < 8) {
                rotatedArtists.take(6).forEach { add("$it mix playlist") }
                languageLabels.take(2).forEach { add("$it music mix playlist") }
                historyEras.take(2).forEach { add("$it music mix playlist") }
            }
        }.distinct().take(10)
        val coversQueries = buildList {
            rotatedArtists.take(2).forEach { add("$it cover remix songs") }
            languageLabels.take(1).forEach { add("$it cover remix songs") }
        }.distinct().take(3)
        val trendingQueries = buildList {
            rotatedArtists.take(2).forEach { add("$it popular songs") }
            languageLabels.take(1).forEach { add("$it trending songs") }
        }.distinct().take(3)
        val mixedQueries = buildList {
            rotatedArtists.take(6).forEach { add("$it songs") }
            val vibe = UserTasteEngine.topVibes(1).firstOrNull() ?: "hits"
            languageLabels.take(2).forEach { add("$it $vibe songs") }
            historyEras.take(2).forEach { add("$it songs") }
        }.distinct().take(10)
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
        }.distinct().take(10)
        val popularAlbumQueries = languageLabels.take(1).map { "$it popular albums" }

        val mixPlaylistsDeferred = async { searchBrowseGroups(mixQueries, SearchFilter.PLAYLISTS) }
        val coverSongsDeferred = async { searchSongGroups(coversQueries) }
        val trendingSongsDeferred = async { searchSongGroups(trendingQueries) }
        val mixedSongsDeferred = async { searchSongGroups(mixedQueries) }
        val latestAlbumsDeferred = async { searchBrowseGroups(latestAlbumQueries, SearchFilter.ALBUMS) }
        val newReleaseSearchDeferred = async {
            searchBrowseGroups(newReleaseQueries, SearchFilter.ALBUMS)
        }
        val officialNewReleasesDeferred = async {
            YtMusicRepository.newReleases().getOrNull().orEmpty()
        }
        val popularAlbumsDeferred = async { searchBrowseGroups(popularAlbumQueries, SearchFilter.ALBUMS) }

        // Secondary artist seeds for Discover, with language-specific fallbacks.
        val secondaryArtists = rotatedArtists.drop(5).take(6)
        val allowedLanguages = UserTasteEngine.allowedLanguages()
        val discoverQueries = buildList {
            secondaryArtists.forEach { add("$it songs") }
            languageLabels.take(2).forEach { add("indie $it acoustic songs") }
            historyEras.take(2).forEach { era -> add("$era indie acoustic songs") }
            if (isEmpty()) add("indie acoustic chill songs")
        }.distinct().take(10)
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
        }.take(12).map { album: BrowseItem ->
            ShelfItem(
                title = album.title,
                subtitle = album.subtitle.ifBlank { "Album" },
                thumbnailUrl = album.thumbnailUrl,
                videoId = null,
                browseId = album.browseId,
            )
        }.let { diversifyByArtist(it, maxPerArtist = 2, minArtistGap = 3) }

        val playlistItems = curatedPlaylistItems(
            playlistsDeferred.awaitAll(),
            rotatedArtists.take(4).mapTo(HashSet()) { it.lowercase(Locale.ROOT) },
        )
        val songMixItems = (
            baseSongMixItems +
                curatedPlaylistItems(
                    mixPlaylistsDeferred.await(),
                    rotatedArtists.take(4).mapTo(HashSet()) { it.lowercase(Locale.ROOT) },
                )
            ).distinctBy { it.browseId ?: it.title.lowercase(Locale.ROOT) }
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
            deduplicateSongs(discoverRaw),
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
                Triple("Recommended playlists", "Curated from your artists, languages and eras", playlistItems),
            ).forEach { (title, subtitle, items) ->
                if (items.size >= 3) add(HomeShelf(title, items.take(12), subtitle))
            }
        }
    }

    private suspend fun searchSongGroups(queries: List<String>): List<List<Song>> = coroutineScope {
        queries.map { query ->
            async {
                runCatching {
                    YtMusicRepository.searchPage(query, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                        .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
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
                    YtMusicRepository.searchPage(query, filter).getOrNull()?.rows.orEmpty()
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

    /**
     * Playlist searches for the listener's actual taste, spanning their lead
     * artists, the languages they listen in, a mood tag and a rotating era.
     */
    private fun buildPlaylistQueries(topArtistNames: List<String>): List<String> {
        val languages = UserTasteEngine.allowedLanguages().take(2)
        val vibe = UserTasteEngine.topVibes(1).firstOrNull()
        val era = PLAYLIST_ERAS[tasteSeedRotationOffset % PLAYLIST_ERAS.size]
        val languageQueries = languages.map { language ->
            "${LanguageTrackFilter.labelFor(language)} ${vibe ?: "romantic"} hits playlist"
        }
        return buildList<String> {
            topArtistNames.take(4).forEach { artist -> add("$artist best songs") }
            languageQueries.forEach { add(it) }
            add("$era ${vibe ?: "melody"} playlist")
        }.distinct().take(6)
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
    ): List<ShelfItem> {
        val seen = HashSet<String>()
        val out = mutableListOf<ShelfItem>()
        for (round in 0 until 3) {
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
                if (isSpamOrLowQualityPlaylistItem(item) && !fromTasteArtist) continue
                out += item
                if (out.size >= 12) return out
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
        topArtistNames.drop(1).take(7).forEach { artist ->
            mixes.add(
                ShelfItem(
                    title = "$artist Mix",
                    subtitle = "Songs picked from your listening",
                    thumbnailUrl = ArtistAvatarCache.get(artist.lowercase(Locale.ROOT)) ?: leadCover,
                    videoId = null,
                    browseId = "${SMART_MIX_PREFIX}artist:$artist",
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
                        YtMusicRepository.searchPage("$artist top songs", SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                            .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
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
                    YtMusicRepository.searchPage(artist, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                        .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
                }.getOrDefault(emptyList())
                val radioTracks = searchHits.firstOrNull()?.let { seed ->
                    runCatching { YtMusicRepository.radio(seed.videoId).getOrNull().orEmpty() }.getOrDefault(emptyList())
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
            browseId.startsWith("${SMART_MIX_PREFIX}artist:") -> {
                val artist = browseId.removePrefix("${SMART_MIX_PREFIX}artist:").trim()
                val language = UserTasteEngine.allowedLanguages().firstOrNull()
                    ?.let { LanguageTrackFilter.labelFor(it) }
                val queries = listOfNotNull(
                    "$artist songs",
                    language?.let { "$it $artist songs" },
                )
                val searchTracks = searchSongGroups(queries).flatten()
                val radioTracks = UserTasteEngine.topAffinitySongs(8)
                    .filter { it.artist.contains(artist, ignoreCase = true) }
                    .take(3)
                    .flatMap { seed ->
                        val id = youtubeSeedFor(seed) ?: return@flatMap emptyList()
                        runCatching { YtMusicRepository.radio(id).getOrNull().orEmpty() }
                            .getOrDefault(emptyList())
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
     * Generates active Time-of-Day greeting shelf ("Evening Chill", etc.)
     * STRICTLY from the user's own played tracks only (never unplayed radio tracks),
     * with dynamic rotating window across top-played and recently played favorite tracks.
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

        val playedPool = mutableListOf<Song>()
        val seenTrackIds = mutableSetOf<String>()
        val seenSignatures = mutableSetOf<String>()

        fun tryAddPlayed(song: Song): Boolean {
            val trackId = song.videoId.trim()
            if (trackId.isBlank() ||
                !SongContentFilter.isAllowed(song) ||
                isAiSlop(song.title, song.artist, song.albumName) ||
                isRecentlySkipped(trackId)
            ) return false
            val signature = UserTasteEngine.trackSignature(song.title, song.artist)
            if (trackId in seenTrackIds || (signature.isNotBlank() && signature in seenSignatures)) {
                return false
            }
            seenTrackIds.add(trackId)
            if (signature.isNotBlank()) seenSignatures.add(signature)
            playedPool.add(song)
            return true
        }

        // 1. User's most-played tracks (playCount >= 2 with high completion / explicit engagement)
        UserTasteEngine.topPlayedSongs(40, minPlays = 2).forEach { tryAddPlayed(it) }

        // 2. Time-slot listening history
        sortedSlotEntries.forEach { entry ->
            tryAddPlayed(
                Song(
                    videoId = entry.trackId,
                    title = entry.title,
                    artist = entry.artist,
                    thumbnailUrl = entry.artworkUrl,
                ),
            )
        }

        // 2b. The device's own history, most played first and then newest, so
        // a listener whose taste profile is still thin fills the 15-20 card
        // greeting carousel instead of getting a two-card shelf.
        RecentPlays.frequentSongs(60).forEach { tryAddPlayed(it) }
        RecentPlays.songs.value.take(60).forEach { tryAddPlayed(it) }

        // 3. Recently played high-listen tracks from ListeningStats & AudioCache
        val statsSummary = runCatching {
            ListeningStats.summary(ReplayPeriod.THIS_MONTH)?.songs.orEmpty() +
                ListeningStats.summary(ReplayPeriod.ALL_TIME)?.songs.orEmpty()
        }.getOrDefault(emptyList())
        statsSummary.filter { it.plays >= 1 }.forEach { tryAddPlayed(it.song) }
        AudioCache.cachedSongs().forEach { tryAddPlayed(it.song) }

        // 4. Local device music fallback if user has no online plays yet
        if (playedPool.isEmpty()) {
            runCatching { LocalMediaRepository.getLocalMusic(context).take(20) }
                .getOrDefault(emptyList())
                .forEach { tryAddPlayed(it) }
        }

        if (playedPool.isEmpty()) return@withContext null

        // Rotate a window over the played pool so Evening Chill refreshes dynamically.
        // Diversify by artist, then top up from the rotated pool when the artist
        // cap leaves the greeting carousel under 15 cards.
        val rotatedPool = rotateSongs(playedPool, timeOfDayRotationOffset)
        val diversified = diversifyByArtist(rotatedPool, maxPerArtist = 2)
        val toppedUp = if (diversified.size < 15) {
            val seen = diversified.mapTo(HashSet()) { it.videoId }
            diversified + rotatedPool.filterNot { it.videoId in seen }
        } else {
            diversified
        }
        val mixSongs = toppedUp.take(20).ifEmpty { rotatedPool.take(20) }

        currentTimeOfDayTracks = mixSongs

        val leadCover = mixSongs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
        val shelfItems = mixSongs.map { song ->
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

        fun add(song: Song): Boolean {
            if (song.videoId.isBlank()) return false
            if (selected.size >= MAX_INSTANT_MIX_TRACKS) return false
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
        currentTimeOfDayTracks.forEach { add(it) }

        // 4. This month's actual plays.
        runCatching { ListeningStats.summary(ReplayPeriod.THIS_MONTH)?.songs.orEmpty() }
            .getOrDefault(emptyList())
            .filter { it.plays >= 1 }
            .forEach { add(it.song) }

        // 5. Downloaded / cached music, which is certainly playable offline.
        AudioCache.cachedSongs().forEach { add(it.song) }

        // 6. Newest device history rows.
        RecentPlays.songs.value.forEach { add(it) }

        // 7. Network supplement, only when the personal pool is too thin to
        //    fill a queue of MIN_INSTANT_MIX_TRACKS.
        if (selected.size < MIN_INSTANT_MIX_TRACKS && !AppSettings.isOffline) {
            instantMixSupplement().forEach { add(it) }
        }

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
        val queries = buildList {
            artists.forEach { add("$it songs") }
            languages.forEach { language ->
                add("${LanguageTrackFilter.labelFor(language)} ${vibe ?: "hits"} songs")
            }
        }.filter { it.isNotBlank() }.distinct().take(RADIO_SUPPLEMENT_QUERIES)

        if (queries.isEmpty()) return@coroutineScope emptyList()
        queries.map { query ->
            async {
                runCatching {
                    YtMusicRepository.searchPage(query, SearchFilter.SONGS).getOrNull()?.rows.orEmpty()
                        .mapNotNull { (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song }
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
