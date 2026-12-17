package com.music.bitchord.data.artwork

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.artworkRenditionFallback
import com.music.bitchord.ui.components.FailedArtworkCache
import com.music.bitchord.ui.components.isAlbumArtUri
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * One place that answers "which of these covers should draw, and is it good
 * enough or should a better one be fetched?".
 *
 * The surfaces that ask — Most Played, Replay, song rows, the player — each
 * used to keep their own precedence list, and each list trusted whatever it
 * found first: a `file://` whose file was deleted, a 128px thumbnail cached
 * as if it were the cover, a remote URL that 404s, a `local_art://`
 * extraction attempt for a file that carries no picture. The row then drew
 * a placeholder (or a blur) forever, because nothing downstream ever got
 * asked. Here every candidate carries what is known about it — whether it
 * exists, whether it decodes, how large it is, whether loading it already
 * failed — and [orderArtworkCandidates] is the single precedence:
 *
 * custom cover > sidecar ≥[MIN_GOOD_ART_PX] > embedded full ≥320 >
 * cached online ≥320 > matched download/local/cached copy >
 * catalogue-video `hqdefault` > online title+artist search result >
 * small embedded/sidecar (interim, while a better one is fetched) >
 * the entry's own http thumbnail at 544.
 *
 * A stale file, an undecodable image, a failed http URL and a
 * `local_art://` attempt with no verified embedded picture are treated as
 * missing, so the chain advances instead of stopping on a blank. A small
 * cover still draws as the interim — never blank while fetching — but
 * [artworkNeedsUpgrade] says a better one should be asked for.
 */

/** Long side at which a cover stops being "small": rows draw at 544. */
const val MIN_GOOD_ART_PX = 320

/** Where a candidate came from; decides its place in the precedence. */
enum class ArtworkSource {
    /** The listener's own chosen cover. Always wins. */
    CUSTOM,

    /** Saved per-track/collection sidecar (`download-artwork/…`). */
    SIDECAR,

    /** The track file's own embedded picture (full-size extraction). */
    EMBEDDED,

    /** Persisted online cover (`online-art/…`), fetched earlier. */
    CACHED_ONLINE,

    /** A matched download/local/cached copy of the same recording. */
    MATCHED_COPY,

    /** `i.ytimg.com/vi/<videoId>/hqdefault.jpg` for a catalogue id. */
    VIDEO_ID,

    /** A fresh online title+artist search result, not yet persisted. */
    ONLINE_SEARCH,

    /** The history entry's own stored http thumbnail. Last resort. */
    ENTRY_HTTP,
}

/**
 * One cover that might draw. [longSidePx] is the image's real long side
 * when known (see [ArtworkDimensions]); null means unknown, in which case
 * size hints in the URL itself are read. [exists]/[decodable] are the
 * caller's verification for file-backed candidates; [failed] marks an
 * http URL already known not to load (or any http URL while offline).
 */
data class ArtworkCandidate(
    val url: String?,
    val source: ArtworkSource,
    val longSidePx: Int? = null,
    val exists: Boolean = true,
    val decodable: Boolean? = null,
    val failed: Boolean = false,
) {
    /** The 128px extracted-thumbnail cache, whatever the source claims. */
    val isThumbOnly: Boolean get() = isThumbArtUrl(url)

    /** Best knowledge of the long side: measured, thumb-capped, or hinted. */
    val effectiveLongSidePx: Int?
        get() = when {
            isThumbOnly -> minOf(longSidePx ?: THUMB_ART_PX, THUMB_ART_PX)
            longSidePx != null -> longSidePx
            else -> httpArtworkLongSideHint(url)
        }

    val isSmall: Boolean
        get() = effectiveLongSidePx?.let { it < MIN_GOOD_ART_PX } == true

    /**
     * Whether this candidate can draw at all. Folder-grouped albumart,
     * cache paths, stale files, undecodable images and failed URLs cannot;
     * a `local_art://` attempt can only when extraction already verified a
     * picture ([decodable] true) — otherwise it is an attempt, not a cover,
     * and the chain must advance past it.
     */
    val isUsable: Boolean
        get() {
            val art = url?.takeIf { it.isNotBlank() } ?: return false
            if (isAlbumArtUri(art)) return false
            if (failed || !exists || decodable == false) return false
            if (art.contains("/cache/") || art.contains("cacheDir")) return false
            if (art.startsWith("local_art://")) return decodable == true
            return true
        }

    /** Precedence tier: lower draws first. See the file header. */
    internal val tier: Int
        get() = when {
            source == ArtworkSource.CUSTOM -> 0
            isSmall -> 8
            else -> when (source) {
                ArtworkSource.CUSTOM -> 0
                ArtworkSource.SIDECAR -> 1
                ArtworkSource.EMBEDDED -> 2
                ArtworkSource.CACHED_ONLINE -> 3
                ArtworkSource.MATCHED_COPY -> 4
                ArtworkSource.VIDEO_ID -> 5
                ArtworkSource.ONLINE_SEARCH -> 6
                // The entry's own thumbnail is last even at 544: it is the
                // one most likely to be dead, tiny at source, or a video
                // frame rather than the sleeve.
                ArtworkSource.ENTRY_HTTP -> 9
            }
        }

    /** Within the small tier, the track's own art outranks a copy's. */
    internal val smallRank: Int
        get() = when (source) {
            ArtworkSource.SIDECAR -> 0
            ArtworkSource.EMBEDDED -> 1
            ArtworkSource.CACHED_ONLINE -> 2
            ArtworkSource.MATCHED_COPY -> 3
            ArtworkSource.VIDEO_ID -> 4
            ArtworkSource.ONLINE_SEARCH -> 5
            ArtworkSource.ENTRY_HTTP -> 6
            ArtworkSource.CUSTOM -> 0
        }
}

const val THUMB_ART_PX = 128

/** True for the 128px extracted-thumbnail cache (`local_art_thumb/…`). */
fun isThumbArtUrl(url: String?): Boolean =
    url?.contains("local_art_thumb") == true

/**
 * The usable candidates in drawing order. Unusable ones are dropped, so
 * the first entry — if any — is what draws, and the rest are the fallback
 * chain when loading the first fails.
 */
fun orderArtworkCandidates(candidates: List<ArtworkCandidate>): List<ArtworkCandidate> =
    candidates.filter { it.isUsable }
        .sortedWith(compareBy({ it.tier }, { it.smallRank }))

/** The cover to draw, or null when nothing usable exists yet. */
fun chooseArtworkCandidate(candidates: List<ArtworkCandidate>): ArtworkCandidate? =
    orderArtworkCandidates(candidates).firstOrNull()

/**
 * Whether a better cover should be fetched for what currently draws:
 * nothing, only a small interim, or only the entry's own http thumbnail /
 * a video frame (both stand-ins for the real sleeve). A custom cover and
 * any ≥[MIN_GOOD_ART_PX] sidecar/embedded/online/matched cover never need
 * one — the track's own art is not traded for a catalogue edition.
 */
fun artworkNeedsUpgrade(chosen: ArtworkCandidate?): Boolean = when {
    chosen == null -> true
    chosen.source == ArtworkSource.CUSTOM -> false
    chosen.isSmall -> true
    chosen.source == ArtworkSource.ENTRY_HTTP -> true
    chosen.source == ArtworkSource.VIDEO_ID -> true
    else -> false
}

/**
 * The long side an http artwork URL advertises: Google `w544-h544` /
 * `=s544` hints, and the ytimg renditions (`maxresdefault` 1280,
 * `sddefault` 640, `hqdefault` 480, `mqdefault` 320, `default` 120).
 * Null when the URL says nothing — unknown is not small.
 */
fun httpArtworkLongSideHint(url: String?): Int? {
    if (url.isNullOrBlank()) return null
    if (!url.startsWith("http://") && !url.startsWith("https://")) return null
    Regex("""w(\d+)-h(\d+)""").find(url)?.let {
        return max(it.groupValues[1].toInt(), it.groupValues[2].toInt())
    }
    Regex("""=s(\d+)""").find(url)?.let { return it.groupValues[1].toInt() }
    return when {
        url.contains("maxresdefault") -> 1280
        url.contains("sddefault") -> 640
        url.contains("hqdefault") -> 480
        url.contains("mqdefault") -> 320
        url.contains("/default.jpg") -> 120
        else -> null
    }
}

private val CATALOGUE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

/**
 * Whether [id] is a YouTube catalogue video id — exactly 11 id characters
 * and nothing else. Device URIs, paths, and `webdav:`/`smb:`/`local:`/
 * source keys all carry punctuation or the wrong length and never pass,
 * so a video-thumbnail URL is only ever built for a real catalogue row.
 */
fun isCatalogueVideoId(id: String?): Boolean {
    val clean = id?.trim().orEmpty()
    if (clean.contains("://") || clean.contains('/') || clean.contains(':')) return false
    return CATALOGUE_VIDEO_ID.matches(clean)
}

/**
 * The always-present video thumbnail for a catalogue id, or null when the
 * id is not one. `hqdefault` (480×360) exists for every video;
 * `maxresdefault` 404s for uploads without a high-res rendition.
 */
fun videoIdArtworkUrl(id: String?): String? =
    if (isCatalogueVideoId(id)) {
        "https://i.ytimg.com/vi/${id!!.trim()}/hqdefault.jpg"
    } else {
        null
    }

/**
 * The rendition to try when [url] failed: `maxresdefault` falls back to
 * `hqdefault` before the cover is given up on. Null when there is no
 * lower rendition to try.
 */
fun artworkRenditionFallback(url: String?): String? =
    url.artworkRenditionFallback()

/**
 * The high-resolution form of a fetched artwork URL: Google-hosted art at
 * 1080 (the source runs to ~1400), ytimg capped at `hqdefault` so the
 * fetch cannot 404 on a missing `maxresdefault`.
 */
fun highResArtworkUrl(url: String): String =
    if (url.contains("ytimg.com")) {
        url.artworkAt(544) ?: url
    } else {
        url.artworkAt(1080) ?: url
    }

/**
 * Whether an album row should ask for its online cover: not only when it
 * has none, but whenever what it has cannot draw well — blank,
 * folder-grouped, a stale file, a small/thumb image, a `local_art://`
 * attempt, or an http thumbnail while offline / already known failed.
 * [rowArtLongSidePx] is the measured size when the caller has it.
 */
fun albumNeedsOnlineArt(
    rowArt: String?,
    rowArtExists: Boolean = true,
    rowArtLongSidePx: Int? = null,
    isOffline: Boolean = false,
    rowArtFailed: Boolean = false,
): Boolean {
    val art = rowArt?.takeIf { it.isNotBlank() } ?: return true
    if (isAlbumArtUri(art) || rowArtFailed) return true
    if (art.startsWith("local_art://")) return true
    if (!rowArtExists) return true
    if (isThumbArtUrl(art)) return true
    val longSide = rowArtLongSidePx ?: httpArtworkLongSideHint(art)
    if (longSide != null && longSide < MIN_GOOD_ART_PX) return true
    if ((art.startsWith("http://") || art.startsWith("https://")) && isOffline) return true
    return false
}

/**
 * Which art an album row draws: a usable fetched online cover replaces a
 * stale/small/failed row art instead of queueing behind it, while a good
 * row art (the album's own sidecar/embedded) keeps its place.
 */
fun chooseAlbumArt(
    rowArt: String?,
    onlineArt: String?,
    rowArtExists: Boolean = true,
    rowArtLongSidePx: Int? = null,
    isOffline: Boolean = false,
    rowArtFailed: Boolean = false,
): String? {
    val online = onlineArt?.takeIf { it.isNotBlank() && !isAlbumArtUri(it) }
    val row = rowArt?.takeIf { it.isNotBlank() && !isAlbumArtUri(it) }
    if (online != null && albumNeedsOnlineArt(
            row, rowArtExists, rowArtLongSidePx, isOffline, rowArtFailed,
        )
    ) {
        return online
    }
    return row ?: online
}

/**
 * Image dimensions by bounds decode — header only, never the pixels —
 * with a small cache keyed by path + length + mtime so rows and summary
 * resolution do not re-read the same file on every recompose. This is the
 * shared helper the sidecar/online/history checks all measure with.
 */
object ArtworkDimensions {

    private val cache = ConcurrentHashMap<String, Int>()

    /**
     * Positive verdicts by path, briefly: rows validate during
     * composition, and keying by length+mtime still cost three stats
     * per candidate per recompose. Negatives get only the short TTL
     * below, so a cover landing on disk is picked up within a beat; a
     * stale positive is caught by [validate]'s exists check and the TTL.
     */
    private val positiveCache = ConcurrentHashMap<String, Pair<Int, Long>>()

    /**
     * Negative verdicts by path, very briefly. Rows validate during
     * composition, so a missing cover file was stat'ed on every
     * recompose and every row re-entry while scrolling. The TTL is
     * short enough that a cover landing on disk is still picked up
     * within a beat; positives clear the entry immediately.
     */
    private val negativeCache = ConcurrentHashMap<String, Long>()

    /** Long side of an image file, or null when missing/undecodable. */
    fun longSideOfFile(file: File): Int? {
        val now = System.currentTimeMillis()
        positiveCache[file.absolutePath]?.let { (side, at) ->
            if (now - at < POSITIVE_TTL_MS) return side
        }
        negativeCache[file.absolutePath]?.let { at ->
            if (now - at < NEGATIVE_TTL_MS) return null
        }
        if (!file.isFile || file.length() <= 0L) {
            if (negativeCache.size > MAX_CACHED) negativeCache.clear()
            negativeCache[file.absolutePath] = now
            return null
        }
        val key = "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        cache[key]?.let { return it.takeIf { side -> side > 0 } }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
        val side = max(bounds.outWidth, bounds.outHeight)
        if (cache.size > MAX_CACHED) cache.clear()
        cache[key] = side
        if (side > 0) {
            if (positiveCache.size > MAX_CACHED) positiveCache.clear()
            positiveCache[file.absolutePath] = side to now
            negativeCache.remove(file.absolutePath)
        } else {
            if (negativeCache.size > MAX_CACHED) negativeCache.clear()
            negativeCache[file.absolutePath] = now
        }
        return side.takeIf { it > 0 }
    }

    /** Long side of encoded image bytes, or null when undecodable. */
    fun longSideOfBytes(bytes: ByteArray): Int? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        return max(bounds.outWidth, bounds.outHeight).takeIf { it > 0 }
    }

    /** (width, height) of encoded image bytes, or null when undecodable. */
    fun sizeOfBytes(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            bounds.outWidth to bounds.outHeight
        } else {
            null
        }
    }

    /**
     * Verify a candidate URL against the device: file-backed art must
     * exist and decode (its measured long side rides along), http art is
     * failed when [FailedArtworkCache] already knows it or [isOffline].
     * A `local_art://` attempt is verified only when the extracted full
     * art is already on disk under its key — callers that extract pass
     * the extracted file instead.
     */
    fun validate(
        context: Context?,
        url: String?,
        source: ArtworkSource,
        isOffline: Boolean = false,
    ): ArtworkCandidate {
        val art = url?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ArtworkCandidate(null, source, exists = false)
        return when {
            art.startsWith("http://") || art.startsWith("https://") ->
                ArtworkCandidate(
                    url = art,
                    source = source,
                    failed = isOffline || FailedArtworkCache.isFailed(art),
                )
            art.startsWith("local_art://") ->
                ArtworkCandidate(url = art, source = source, decodable = false)
            art.startsWith("content://") -> {
                val side = context?.let { longSideOfContent(it, art) }
                ArtworkCandidate(
                    url = art,
                    source = source,
                    longSidePx = side,
                    exists = side != null,
                    decodable = side != null,
                )
            }
            else -> {
                val file = File(art.removePrefix("file://"))
                val side = longSideOfFile(file)
                ArtworkCandidate(
                    url = art,
                    source = source,
                    longSidePx = side,
                    exists = file.isFile && file.length() > 0L,
                    decodable = side != null,
                )
            }
        }
    }

    private fun longSideOfContent(context: Context, uri: String): Int? {
        val now = System.currentTimeMillis()
        positiveCache[uri]?.let { (side, at) ->
            if (now - at < POSITIVE_TTL_MS) return side
        }
        negativeCache[uri]?.let { at ->
            if (now - at < NEGATIVE_TTL_MS) return null
        }
        val side = runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { pfd ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, bounds)
                max(bounds.outWidth, bounds.outHeight).takeIf { it > 0 }
            }
        }.getOrNull()
        if (side != null) {
            if (positiveCache.size > MAX_CACHED) positiveCache.clear()
            positiveCache[uri] = side to now
            negativeCache.remove(uri)
        } else {
            if (negativeCache.size > MAX_CACHED) negativeCache.clear()
            negativeCache[uri] = now
        }
        return side
    }

    private const val MAX_CACHED = 512
    private const val POSITIVE_TTL_MS = 30_000L
    private const val NEGATIVE_TTL_MS = 1_500L
}
