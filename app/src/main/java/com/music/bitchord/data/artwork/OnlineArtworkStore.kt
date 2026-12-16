package com.music.bitchord.data.artwork

import android.content.Context
import android.graphics.BitmapFactory
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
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
 * re-searched on every scroll. [revision] bumps when a cover lands so rows,
 * Most Played and Replay re-resolve; a successful fetch also clears the
 * persisted no-embedded-art veto for the local file that asked.
 */
object OnlineArtworkStore {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(MAX_CONCURRENT)
    private val inFlight = ConcurrentHashMap<String, Deferred<String?>>()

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
        val file = artFile(context, key)
        return if (file.isFile && file.length() > 0) "file://${file.absolutePath}" else null
    }

    /** Persisted online cover for this track, as a `file://` URI, if fetched. */
    fun cachedTrackArt(context: Context, title: String?, artist: String?): String? =
        cachedFile(context, trackKey(title, artist))

    fun cachedTrackArt(context: Context, song: Song): String? =
        cachedTrackArt(context, song.title, song.artist)

    /** Persisted online cover for this album, as a `file://` URI, if fetched. */
    fun cachedAlbumArt(context: Context, title: String?, artist: String?): String? =
        cachedFile(context, albumKey(title, artist))

    // ── Fetching ──────────────────────────────────────────────────────────

    /**
     * Ask for this track's online cover in the background. No-op when it is
     * already persisted, negative-cached, in flight, unidentifiable, or the
     * app is offline. [localKey] (the file that has no embedded art) has its
     * no-art veto cleared when the cover lands. [onFetched] runs once, only
     * when a new cover was actually persisted.
     */
    fun requestTrackArt(
        context: Context,
        title: String?,
        artist: String?,
        localKey: String? = null,
        onFetched: (() -> Unit)? = null,
    ) {
        val key = trackKey(title, artist) ?: return
        request(context, key, localKey, onFetched) {
            searchTrackArtworkUrl(title!!, artist!!)
        }
    }

    fun requestTrackArt(
        context: Context,
        song: Song,
        localKey: String? = song.localUri ?: song.localPath,
        onFetched: (() -> Unit)? = null,
    ) = requestTrackArt(context, song.title, song.artist, localKey, onFetched)

    /** As [requestTrackArt], for an album by title + artist. */
    fun requestAlbumArt(
        context: Context,
        title: String?,
        artist: String?,
        onFetched: (() -> Unit)? = null,
    ) {
        val key = albumKey(title, artist) ?: return
        request(context, key, null, onFetched) {
            searchAlbumArtworkUrl(title!!, artist!!)
        }
    }

    private fun request(
        context: Context,
        key: String,
        localKey: String?,
        onFetched: (() -> Unit)?,
        search: suspend () -> String?,
    ) {
        val appContext = context.applicationContext
        if (cachedFile(appContext, key) != null) return
        if (AppSettings.isOffline) return
        if (isNegativeCached(appContext, key)) return
        val deferred = inFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    semaphore.withPermit { fetchAndPersist(appContext, key, search) }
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
        val file = missFile(context, key)
        if (!file.isFile) return false
        val stamped = runCatching { file.readText().trim().toLong() }.getOrNull()
            ?: file.lastModified()
        return isNegativeCacheFresh(stamped, System.currentTimeMillis())
    }

    private suspend fun fetchAndPersist(
        context: Context,
        key: String,
        search: suspend () -> String?,
    ): String? {
        cachedFile(context, key)?.let { return it }
        if (AppSettings.isOffline) return null
        val url = runCatching { search() }.getOrNull()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?.takeUnless { isAlbumArtUri(it) }
        val bytes = url?.let { download(it) }
        if (bytes == null || !isDecodableImage(bytes)) {
            // Only a completed search that found nothing usable earns the
            // negative stamp; going offline mid-flight must not suppress
            // the retry when the network returns.
            if (!AppSettings.isOffline) stampNegative(context, key)
            return null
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
        }.getOrNull() ?: return null
        missFile(context, key).delete()
        _revision.value++
        LocalArtworkCache.bumpArtworkVersion()
        return "file://${saved.absolutePath}"
    }

    private fun stampNegative(context: Context, key: String) {
        runCatching {
            val file = missFile(context, key)
            file.parentFile?.mkdirs()
            file.writeText(System.currentTimeMillis().toString())
        }
    }

    /** Catalogue search by title + artist, judged by [TrackMatcher]. */
    private suspend fun searchTrackArtworkUrl(title: String, artist: String): String? {
        val target = TrackMatcher.Target(title = title, artist = artist)
        val candidates = ArrayList<Song>()
        for (query in TrackMatcher.queries(target)) {
            val rows = YtMusicRepository.search(query, SearchFilter.SONGS)
                .getOrNull().orEmpty()
            candidates += rows.filterIsInstance<SearchResult.Track>().map { it.song }
            val match = TrackMatcher.best(candidates, target) ?: continue
            val art = match.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?.takeUnless { isAlbumArtUri(it) } ?: continue
            return art.artworkAt(ROW_ART_PX) ?: art
        }
        return null
    }

    /** Catalogue album search by album title + artist. */
    private suspend fun searchAlbumArtworkUrl(title: String, artist: String): String? {
        val queries = listOf("$title $artist", title).distinct()
        for (query in queries) {
            val rows = YtMusicRepository.search(query, SearchFilter.ALBUMS)
                .getOrNull().orEmpty()
            val items = rows.filterIsInstance<SearchResult.Browse>().map { it.item }
            val match = bestAlbumMatch(items, title, artist) ?: continue
            val art = match.thumbnailUrl?.takeIf { it.isNotBlank() } ?: continue
            return art.artworkAt(ROW_ART_PX) ?: art
        }
        return null
    }

    private fun download(url: String): ByteArray? = runCatching {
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

    private fun isDecodableImage(bytes: ByteArray): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    private const val DIRECTORY = "online-art"
    private const val MAX_CONCURRENT = 3
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    /** A catalogue miss suppresses re-search for a week. */
    const val NEGATIVE_TTL_MS = 7L * 24 * 60 * 60 * 1000
}
