package com.music.bitchord.data.artwork

import android.content.Context
import com.music.bitchord.CrashDiagnostics
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.ui.components.LocalArtworkCache
import com.music.bitchord.ui.components.isAlbumArtUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The original online cover for a track or album that has none of its own.
 *
 * A local/history row with no embedded picture and no saved sidecar used to
 * draw a placeholder forever, even online, while the catalogue held the
 * track's real sleeve. This store asks the catalogue by the row's own
 * normalized title + artist (albums by album title + artist), judges the
 * answer with [TrackMatcher] so a same-title cover by another artist never
 * stands in, downloads the high-resolution artwork (`w544-h544` /
 * `hqdefault`) and persists it under
 * `filesDir/online-art/<sha256(normalized title|artist)>.jpg` (album
 * variant keyed with an `album|` prefix). Title alone never keys anything:
 * that was the universal_art collision.
 *
 * Fetches are gated on being online ([AppSettings.isOffline]), deduplicated
 * in flight per key, capped at [MAX_CONCURRENT] at once, and negative-cached
 * for [NEGATIVE_TTL_MS] so a track the catalogue does not know is not
 * re-searched on every scroll. Only a *confident* miss — the search
 * completed and matched nothing — earns that stamp; a transient failure
 * (network error, dead image URL, a too-small rendition) never suppresses
 * the retry. [revision] bumps when a cover lands so rows, Most Played and
 * Replay re-resolve; a successful fetch also clears the persisted
 * no-embedded-art veto for the local file that asked.
 *
 * Quality is part of the contract: a fetched cover must measure at least
 * [MIN_GOOD_ART_PX] on its long side (Google art is asked at 1080, ytimg
 * at `hqdefault`), so the 120×90 placeholder a missing video thumbnail
 * serves is rejected instead of persisted. A cached cover below that bar
 * does not block re-fetching — it is an interim that an upgrade replaces,
 * but only with something larger. When title + artist cannot identify a
 * track (Unknown Artist, blank credit) or the search confidently misses,
 * a catalogue video id still names its `hqdefault` thumbnail, which is
 * downloaded into the same store rather than hot-linked forever.
 */
object OnlineArtworkStore {

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CrashDiagnostics.handler("OnlineArtworkStore"),
    )
    private val semaphore = Semaphore(MAX_CONCURRENT)
    private val inFlight = ConcurrentHashMap<String, Deferred<String?>>()

    /**
     * Cached-file and negative-stamp verdicts: rows ask during
     * composition and requests arrive on the main thread, so neither
     * may stat/read disk per ask. Cleared when a cover lands or a
     * stamp is written; TTL bounds outside-the-app changes.
     */
    private val cachedVerdicts =
        ConcurrentHashMap<String, Pair<String?, Long>>()
    private val negativeVerdicts =
        ConcurrentHashMap<String, Pair<Boolean, Long>>()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    // ── Keys (pure) ───────────────────────────────────────────────────────

    /** Normalized identity text: letters/digits only, lower-cased. */
    fun normalizeIdentity(text: String?): String =
        text.orEmpty().lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /** The lead credited artist, normalized — "A & B" and "A" agree. */
    fun primaryArtistKey(artist: String?): String {
        val lead = artist.orEmpty()
            .split(Regex("""\s*,\s*|\s+&\s+|\s+x\s+|\s+feat\.?\s+|\s+ft\.?\s+|\s+featuring\s+""", RegexOption.IGNORE_CASE))
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        return normalizeIdentity(lead)
    }

    private fun usableTitleArtist(title: String?, artist: String?): Boolean {
        if (title.isNullOrBlank() || artist.isNullOrBlank()) return false
        val a = normalizeIdentity(artist)
        return a.isNotEmpty() && a != "unknownartist" && a != "variousartists" &&
            normalizeIdentity(title).isNotEmpty()
    }

    /**
     * Cache key for a track cover: title core + version markers (a remix is
     * a different recording with a different sleeve) + lead artist.
     * Null when title/artist cannot identify a recording.
     */
    fun trackKey(title: String?, artist: String?): String? {
        if (!usableTitleArtist(title, artist)) return null
        val parts = TrackMatcher.parseTitle(title!!, artist!!)
        if (parts.core.isBlank()) return null
        val versions = parts.versions.sorted().joinToString(",")
        return sha256("track|${parts.core}|$versions|${primaryArtistKey(artist)}")
    }

    /** Cache key for an album cover: album title core + lead artist. */
    fun albumKey(title: String?, artist: String?): String? {
        if (!usableTitleArtist(title, artist)) return null
        val parts = TrackMatcher.parseTitle(title!!, artist!!)
        if (parts.core.isBlank()) return null
        return sha256("album|${parts.core}|${primaryArtistKey(artist)}")
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** Whether a negative-cache stamp is still suppressing retries. */
    fun isNegativeCacheFresh(stampedAtMs: Long, nowMs: Long): Boolean =
        stampedAtMs > 0L && nowMs - stampedAtMs in 0 until NEGATIVE_TTL_MS

    /** Cache key for a cover fetched by catalogue video id alone. */
    fun videoKey(videoId: String?): String? =
        if (isCatalogueVideoId(videoId)) sha256("video|${videoId!!.trim()}") else null

    // ── Fetch decisions (pure) ────────────────────────────────────────────

    /** How a fetch ended, for the negative-cache decision. */
    enum class FetchOutcome {
        /** A usable cover was persisted. */
        FOUND,

        /** The search completed and matched nothing: the catalogue
         *  genuinely does not know this recording under this identity. */
        CONFIDENT_MISS,

        /** Network error, dead image URL, too-small rendition, or going
         *  offline mid-flight: nothing was learned about the catalogue. */
        TRANSIENT,
    }

    /**
     * Only a confident miss earns the negative stamp, and never while
     * offline — a miss recorded in a tunnel must not suppress the retry
     * when the network returns.
     */
    fun shouldStampNegative(outcome: FetchOutcome, isOffline: Boolean): Boolean =
        outcome == FetchOutcome.CONFIDENT_MISS && !isOffline

    /**
     * Whether fetched art is good enough to persist: decodable and at
     * least [MIN_GOOD_ART_PX] on the long side. This is what rejects the
     * 120×90 placeholder ytimg serves for a missing thumbnail and the
     * tiny renditions that used to be cached as "the cover" forever.
     */
    fun isAcceptableFetchedArt(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && maxOf(width, height) >= MIN_GOOD_ART_PX &&
            !(width == 120 && height == 90)

    /**
     * Whether a cached cover should trigger an upgrade fetch: it exists
     * but measures below the bar (or does not decode at all). A small
     * cached cover bypasses the negative cache — the miss stamp was about
     * finding nothing, and something better may exist now.
     */
    fun cachedArtNeedsUpgrade(cachedLongSidePx: Int?): Boolean =
        cachedLongSidePx == null || cachedLongSidePx < MIN_GOOD_ART_PX

    /** An upgrade replaces the cached cover only with something larger. */
    fun shouldReplaceCachedArt(existingLongSidePx: Int?, incomingLongSidePx: Int): Boolean =
        incomingLongSidePx >= MIN_GOOD_ART_PX &&
            incomingLongSidePx > (existingLongSidePx ?: 0)

    /**
     * The catalogue album that really is [title] by [artist], or null.
     * Title core must agree exactly and, when both sides name an artist,
     * the credits must share one — search subtitles read
     * "Album • Artist • Year", so the packaging words are stripped first.
     */
    fun bestAlbumMatch(items: List<BrowseItem>, title: String, artist: String): BrowseItem? {
        val wanted = TrackMatcher.parseTitle(title, artist)
        if (wanted.core.isBlank()) return null
        return items.asSequence()
            .filter { it.type == BrowseType.ALBUM && !it.thumbnailUrl.isNullOrBlank() }
            .filter { !isAlbumArtUri(it.thumbnailUrl) }
            .mapNotNull { item ->
                val got = TrackMatcher.parseTitle(item.title, artist)
                if (got.core != wanted.core) return@mapNotNull null
                val credit = albumCredit(item.subtitle)
                val artistScore = when {
                    credit.isBlank() || artist.isBlank() -> 1
                    TrackMatcher.sharesArtist(artist, credit) -> 2
                    primaryArtistKey(artist) == primaryArtistKey(credit) &&
                        primaryArtistKey(artist).isNotEmpty() -> 2
                    else -> return@mapNotNull null
                }
                item to artistScore
            }
            .sortedByDescending { it.second }
            .firstOrNull()
            ?.first
    }

    /** "Album • Artist • 2024" -> "Artist"; a bare credit passes through. */
    fun albumCredit(subtitle: String?): String {
        val parts = subtitle.orEmpty().split('•', '·', '|').map { it.trim() }
            .filter { it.isNotEmpty() }
        val credits = parts.filter { part ->
            val lower = part.lowercase(Locale.ROOT)
            lower !in ALBUM_PACKAGING && part.toIntOrNull() == null
        }
        return credits.joinToString(", ")
    }

    private val ALBUM_PACKAGING = setOf("album", "single", "ep", "playlist", "video")

    // ── Cached reads ──────────────────────────────────────────────────────

    private fun artFile(context: Context, key: String): File =
        File(File(context.filesDir, DIRECTORY), "$key.jpg")

    private fun missFile(context: Context, key: String): File =
        File(File(context.filesDir, DIRECTORY), "$key.miss")

    private fun cachedFile(context: Context, key: String?): String? {
        if (key == null) return null
        val now = System.currentTimeMillis()
        cachedVerdicts[key]?.let { (uri, at) ->
            if (now - at < VERDICT_TTL_MS) return uri
        }
        val file = artFile(context, key)
        val uri = if (file.isFile && file.length() > 0) {
            "file://${file.absolutePath}"
        } else {
            null
        }
        if (cachedVerdicts.size > MAX_VERDICTS) cachedVerdicts.clear()
        cachedVerdicts[key] = uri to now
        return uri
    }

    /** Measured long side of the cached cover for [key], if one exists. */
    private fun cachedLongSide(context: Context, key: String): Int? {
        val file = artFile(context, key)
        return if (file.isFile && file.length() > 0) {
            ArtworkDimensions.longSideOfFile(file)
        } else {
            null
        }
    }

    /** Persisted online cover for this track, as a `file://` URI, if fetched. */
    fun cachedTrackArt(context: Context, title: String?, artist: String?): String? =
        cachedFile(context, trackKey(title, artist))

    fun cachedTrackArt(context: Context, song: Song): String? =
        cachedTrackArt(context, song.title, song.artist)
            ?: cachedFile(context, videoKey(song.videoId))

    /** Persisted online cover for this album, as a `file://` URI, if fetched. */
    fun cachedAlbumArt(context: Context, title: String?, artist: String?): String? =
        cachedFile(context, albumKey(title, artist))

    // ── Fetching ──────────────────────────────────────────────────────────

    /**
     * Ask for this track's online cover in the background. No-op when a
     * good cover is already persisted, negative-cached, in flight,
     * unidentifiable, or the app is offline; a small cached cover asks
     * again for an upgrade, bypassing the negative stamp. [localKey] (the
     * file that has no embedded art) has its no-art veto cleared when the
     * cover lands. [onFetched] runs once, only when a new cover was
     * actually persisted.
     */
    fun requestTrackArt(
        context: Context,
        title: String?,
        artist: String?,
        localKey: String? = null,
        onFetched: (() -> Unit)? = null,
    ) {
        val key = trackKey(title, artist) ?: return
        request(context, key, localKey, onFetched, fallbackUrl = null) {
            searchTrackArtworkUrl(title!!, artist!!)
        }
    }

    /**
     * As above for a whole row: when title + artist cannot key a search
     * (Unknown Artist, blank credit) a catalogue video id still names its
     * `hqdefault` thumbnail, and when the search confidently misses that
     * thumbnail is the fallback — downloaded and persisted, not hot-linked.
     */
    fun requestTrackArt(
        context: Context,
        song: Song,
        localKey: String? = song.localUri ?: song.localPath,
        onFetched: (() -> Unit)? = null,
    ) {
        val videoUrl = videoIdArtworkUrl(song.videoId)
        val key = trackKey(song.title, song.artist)
        if (key == null) {
            val byVideo = videoKey(song.videoId) ?: return
            request(context, byVideo, localKey, onFetched, fallbackUrl = null) {
                SearchResultUrl(videoUrl, confidentMiss = false)
            }
            return
        }
        request(context, key, localKey, onFetched, fallbackUrl = videoUrl) {
            searchTrackArtworkUrl(song.title, song.artist)
        }
    }

    /** As [requestTrackArt], for an album by title + artist. */
    fun requestAlbumArt(
        context: Context,
        title: String?,
        artist: String?,
        onFetched: (() -> Unit)? = null,
    ) {
        val key = albumKey(title, artist) ?: return
        request(context, key, null, onFetched, fallbackUrl = null) {
            searchAlbumArtworkUrl(title!!, artist!!)
        }
    }

    /** A search's answer: the artwork URL, and whether finding none was
     *  a completed search (confident) or a failure to search at all. */
    private data class SearchResultUrl(val url: String?, val confidentMiss: Boolean)

    private fun request(
        context: Context,
        key: String,
        localKey: String?,
        onFetched: (() -> Unit)?,
        fallbackUrl: String?,
        search: suspend () -> SearchResultUrl,
    ) {
        val appContext = context.applicationContext
        // Fire-and-forget API, but the decision below stats/reads disk
        // (cached cover, negative stamp) and callers ask from the main
        // thread during composition — decide on IO instead.
        scope.launch {
            requestDecided(appContext, key, localKey, onFetched, fallbackUrl, search)
        }
    }

    private fun requestDecided(
        appContext: Context,
        key: String,
        localKey: String?,
        onFetched: (() -> Unit)?,
        fallbackUrl: String?,
        search: suspend () -> SearchResultUrl,
    ) {
        if (AppSettings.isOffline) return
        val cached = cachedFile(appContext, key)
        val upgrading = cached != null &&
            cachedArtNeedsUpgrade(cachedLongSide(appContext, key))
        if (cached != null && !upgrading) return
        // A small cached cover bypasses the negative stamp: it proves a
        // cover exists, so an upgrade search is worth one more try.
        if (!upgrading && isNegativeCached(appContext, key)) return
        val deferred = inFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    semaphore.withPermit {
                        fetchAndPersist(appContext, key, fallbackUrl, search)
                    }
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        if (localKey != null || onFetched != null) {
            scope.async {
                val fetched = runCatching { deferred.await() }.getOrNull()
                if (fetched != null) {
                    if (!localKey.isNullOrBlank()) {
                        LocalArtworkCache.removeNoArt(appContext, localKey)
                    }
                    onFetched?.invoke()
                }
            }
        }
    }

    private fun isNegativeCached(context: Context, key: String): Boolean {
        val now = System.currentTimeMillis()
        negativeVerdicts[key]?.let { (fresh, at) ->
            if (now - at < VERDICT_TTL_MS) return fresh
        }
        val file = missFile(context, key)
        val fresh = if (!file.isFile) {
            false
        } else {
            val stamped = runCatching { file.readText().trim().toLong() }.getOrNull()
                ?: file.lastModified()
            isNegativeCacheFresh(stamped, now)
        }
        if (negativeVerdicts.size > MAX_VERDICTS) negativeVerdicts.clear()
        negativeVerdicts[key] = fresh to now
        return fresh
    }

    private suspend fun fetchAndPersist(
        context: Context,
        key: String,
        fallbackUrl: String?,
        search: suspend () -> SearchResultUrl,
    ): String? {
        if (AppSettings.isOffline) return null
        val existingSide = cachedLongSide(context, key)
        if (cachedFile(context, key) != null && !cachedArtNeedsUpgrade(existingSide)) {
            return cachedFile(context, key)
        }
        val result = runCatching { search() }.getOrNull()
        val searchedUrl = result?.url
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?.takeUnless { isAlbumArtUri(it) }
        // The catalogue search is the sleeve; the video thumbnail only
        // stands in when the search found nothing or its art cannot be
        // had at a usable size.
        val urls = listOfNotNull(searchedUrl, fallbackUrl).distinct()
        for (url in urls) {
            val bytes = download(url) ?: continue
            val size = ArtworkDimensions.sizeOfBytes(bytes) ?: continue
            if (!isAcceptableFetchedArt(size.first, size.second)) continue
            val incomingSide = maxOf(size.first, size.second)
            if (cachedFile(context, key) != null &&
                !shouldReplaceCachedArt(existingSide, incomingSide)
            ) {
                continue
            }
            val target = artFile(context, key)
            val saved = runCatching {
                target.parentFile?.mkdirs()
                val tmp = File(target.parentFile, "${target.name}.${System.nanoTime()}.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                target.takeIf { it.isFile && it.length() > 0 }
            }.getOrNull() ?: continue
            missFile(context, key).delete()
            cachedVerdicts.remove(key)
            negativeVerdicts.remove(key)
            _revision.value++
            LocalArtworkCache.bumpArtworkVersion()
            return "file://${saved.absolutePath}"
        }
        // Nothing persisted. Stamp only a confident catalogue miss with
        // no fallback left untried — a dead image URL, a tiny rendition
        // or a failed search is transient and retries next time.
        val outcome = when {
            result == null -> FetchOutcome.TRANSIENT
            searchedUrl == null && result.confidentMiss && fallbackUrl == null ->
                FetchOutcome.CONFIDENT_MISS
            searchedUrl == null && result.confidentMiss && urls.isEmpty() ->
                FetchOutcome.CONFIDENT_MISS
            else -> FetchOutcome.TRANSIENT
        }
        if (shouldStampNegative(outcome, AppSettings.isOffline)) {
            stampNegative(context, key)
        }
        return null
    }

    private fun stampNegative(context: Context, key: String) {
        negativeVerdicts.remove(key)
        runCatching {
            val file = missFile(context, key)
            file.parentFile?.mkdirs()
            file.writeText(System.currentTimeMillis().toString())
        }
    }

    /**
     * Catalogue search by title + artist, judged by [TrackMatcher]. A miss
     * is confident only when at least one query actually completed; every
     * query failing is a transient network answer, not a catalogue one.
     */
    private suspend fun searchTrackArtworkUrl(title: String, artist: String): SearchResultUrl {
        val target = TrackMatcher.Target(title = title, artist = artist)
        val candidates = ArrayList<Song>()
        var searched = false
        for (query in TrackMatcher.queries(target)) {
            val rows = YtMusicRepository.search(query, SearchFilter.SONGS)
                .getOrNull() ?: continue
            searched = true
            candidates += rows.filterIsInstance<SearchResult.Track>().map { it.song }
            val match = TrackMatcher.best(candidates, target) ?: continue
            val art = match.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?.takeUnless { isAlbumArtUri(it) } ?: continue
            return SearchResultUrl(highResArtworkUrl(art), confidentMiss = false)
        }
        return SearchResultUrl(null, confidentMiss = searched)
    }

    /** Catalogue album search by album title + artist. */
    private suspend fun searchAlbumArtworkUrl(title: String, artist: String): SearchResultUrl {
        val queries = listOf("$title $artist", title).distinct()
        var searched = false
        for (query in queries) {
            val rows = YtMusicRepository.search(query, SearchFilter.ALBUMS)
                .getOrNull() ?: continue
            searched = true
            val items = rows.filterIsInstance<SearchResult.Browse>().map { it.item }
            val match = bestAlbumMatch(items, title, artist) ?: continue
            val art = match.thumbnailUrl?.takeIf { it.isNotBlank() } ?: continue
            return SearchResultUrl(highResArtworkUrl(art), confidentMiss = false)
        }
        return SearchResultUrl(null, confidentMiss = searched)
    }

    /**
     * Download [url], falling back from a missing `maxresdefault` to
     * `hqdefault` before giving up — the high rendition 404s for uploads
     * without one, and that says nothing about the cover existing.
     */
    private fun download(url: String): ByteArray? =
        downloadOnce(url) ?: artworkRenditionFallback(url)?.let { downloadOnce(it) }

    private fun downloadOnce(url: String): ByteArray? = runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "UMtify")
        }
        try {
            if (connection.responseCode !in 200..299) return@runCatching null
            connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_IMAGE_BYTES) return@runCatching null
                }
                out.toByteArray().takeIf { it.isNotEmpty() }
            }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private const val DIRECTORY = "online-art"
    private const val MAX_CONCURRENT = 3
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val VERDICT_TTL_MS = 30_000L
    private const val MAX_VERDICTS = 512

    /**
     * A confident catalogue miss suppresses re-search for two days — long
     * enough not to re-ask on every scroll, short enough that a recording
     * the catalogue gains (or a credit spelling it learns) fills in.
     */
    const val NEGATIVE_TTL_MS = 2L * 24 * 60 * 60 * 1000
}
