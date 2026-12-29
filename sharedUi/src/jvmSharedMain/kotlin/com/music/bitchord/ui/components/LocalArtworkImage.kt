package com.music.bitchord.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale

sealed interface LocalArtState {
    data object Loading : LocalArtState
    data class Loaded(val bitmap: ImageBitmap) : LocalArtState
    data object Missing : LocalArtState
}

fun isLocalArtUrl(url: String?): Boolean {
    if (url.isNullOrBlank() || isAlbumArtUri(url)) return false
    val clean = url.trim()
    return clean.startsWith("file://") || clean.startsWith("/") ||
        clean.startsWith("local_art://") || clean.startsWith("content://")
}

fun cleanLocalArtPath(url: String): String = when {
    url.startsWith("file://") -> url.removePrefix("file://")
    url.startsWith("local_art://file://") -> url.removePrefix("local_art://file://")
    url.startsWith("local_art://") -> url.removePrefix("local_art://")
    else -> url
}

/**
 * True for a folder-grouped MediaStore album-art URI
 * (`content://media/external/audio/albumart/<album_id>`). Android assigns one
 * `album_id` to many files in the same folder — notably everything UMtify
 * downloads into `Music/UMtify` — so this URI names a *folder's* cover, never
 * a track's. It must never be used, cached, or persisted as per-track art:
 * doing so is what stuck the first downloaded track's cover (and palette) on
 * every track after it.
 */
fun isAlbumArtUri(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val clean = url.trim().lowercase()
    return clean.contains("/audio/albumart/") || clean.endsWith("/audio/albumart")
}

/**
 * True when [pathOrUri] points inside UMtify's canonical download folder
 * (`Music/UMtify`, or the legacy `Music/BitChord`). Accepts plain paths,
 * `file://`/`content://` URIs (including SAF tree URIs with `%2F`), and bare
 * relative paths (`Music/UMtify/`).
 */
fun isUmtifyDownloadPath(pathOrUri: String?): Boolean {
    if (pathOrUri.isNullOrBlank()) return false
    val lower = pathOrUri.replace('\\', '/').lowercase()
        .replace("%2f", "/").replace("%3a", ":")
    val segments = lower.split('/').filter { it.isNotBlank() }
    // The folder itself or a file directly inside it: .../music/umtify[/file]
    // Last occurrence: SAF tree URIs repeat the path (tree/.../document/...),
    // and the volume prefix rides on the music segment ("primary:music").
    val idx = segments.indexOfLast { it == "umtify" || it == "bitchord" }
    if (idx <= 0) return false
    val parent = segments[idx - 1].substringAfterLast(':')
    if (parent != "music") return false
    // Only the canonical folder (and files in it), not arbitrary subfolders
    // a user may have organised under it.
    return idx >= segments.lastIndex - 1
}

/** Where an extracted cover came from — decides whether it may be persisted. */
enum class ArtworkProvenance {
    /** The track file's own embedded picture. Per-track by construction. */
    EMBEDDED,

    /** A saved per-track sidecar/thumbnail (e.g. `download-artwork/<hash>.jpg`). */
    SIDECAR,

    /**
     * The original cover fetched from the online catalogue by this track's
     * own title + artist and persisted per title+artist (`online-art/`).
     */
    ONLINE,
}

/**
 * Only art with per-track provenance may be written into a per-track cache,
 * and every value here has it by construction.
 * Folder-grouped system art (`ContentResolver.loadThumbnail`,
 * `albumart/<album_id>`) has no provenance value at all any more: it is
 * forbidden everywhere, for ordinary local files exactly as for
 * `Music/UMtify` downloads, because one `album_id` covers a whole folder
 * and its cover bleeding onto folder-mates is the bug this prevents.
 */

/**
 * The identity every artwork surface keys on: catalogue id *and* the actual
 * file, so the same `videoId` arriving as a different file (re-download,
 * adopted alias, queue restore) re-resolves instead of keeping the previous
 * cover, and two downloaded files never share a cache entry.
 */
fun artworkIdentityKey(
    videoId: String?,
    localUri: String?,
    localPath: String?,
    thumbnailUrl: String?,
): String = listOf(videoId, localUri, localPath, thumbnailUrl)
    .joinToString("|") { it?.trim().orEmpty() }

/**
 * Which art a local/downloaded track shows first: the listener's custom
 * cover, then the saved per-track sidecar, then the per-track extracted
 * cache, then embedded extraction (`local_art://…`). A folder-grouped
 * [isAlbumArtUri] thumbnail is discarded outright; a remote thumbnail is
 * kept only as the fallback if extraction finds nothing (returned via
 * [InitialArtwork.remoteFallback] by the caller, not here).
 */
fun chooseInitialLocalArtwork(
    custom: String?,
    thumbnailUrl: String?,
    cachedLocal: String?,
    localKey: String?,
    onlineArt: String? = null,
    cachedLocalLongSidePx: Int? = null,
): String? {
    if (!custom.isNullOrBlank()) return custom
    val thumb = thumbnailUrl?.takeIf { it.isNotBlank() && !isAlbumArtUri(it) }
    // A local image file (download sidecar) is per-track and correct: it
    // outranks the extracted cache, which may predate the provenance fix.
    if (thumb != null && (thumb.startsWith("file://") || thumb.startsWith("/")) &&
        (thumb.endsWith(".jpg", true) || thumb.endsWith(".jpeg", true) ||
            thumb.endsWith(".png", true) || thumb.endsWith(".webp", true))
    ) {
        return thumb
    }
    // A small cached extraction (the 128px thumbnail cache, or a measured
    // long side under 320) is an interim, not the cover: a persisted
    // online cover outranks it. A full-size cached extraction still wins
    // above the online cover — the track's own art is never traded away.
    val cachedLocalIsSmall = cachedLocal?.contains("local_art_thumb") == true ||
        (cachedLocalLongSidePx != null && cachedLocalLongSidePx < 320)
    if (!cachedLocal.isNullOrBlank() && !isAlbumArtUri(cachedLocal) &&
        !(cachedLocalIsSmall && !onlineArt.isNullOrBlank() && !isAlbumArtUri(onlineArt))
    ) {
        return cachedLocal
    }
    // A persisted online cover (fetched by this track's title + artist)
    // outranks an embedded-extraction attempt whose outcome is unknown;
    // callers that have already extracted successfully pass that art as
    // [cachedLocal], which still wins above.
    if (!onlineArt.isNullOrBlank() && !isAlbumArtUri(onlineArt)) return onlineArt
    if (!cachedLocal.isNullOrBlank() && !isAlbumArtUri(cachedLocal)) return cachedLocal
    if (!localKey.isNullOrBlank() && !isAlbumArtUri(localKey)) return "local_art://$localKey"
    return thumb
}

/**
 * Whether the persisted "no embedded art" verdict may short-circuit a row
 * to its placeholder. It may not when a saved per-track sidecar image file
 * exists or a bitmap is already cached: extraction failing on an
 * Opus/WebM container says nothing about the sidecar saved beside the
 * download, and letting the veto win is what left downloaded tracks with
 * a generic note while their cover sat in `download-artwork/`.
 */
fun noArtVetoApplies(
    isKnownNoArt: Boolean,
    hasSidecarFile: Boolean,
    hasCachedBitmap: Boolean,
): Boolean = isKnownNoArt && !hasSidecarFile && !hasCachedBitmap

/** True when [url] names a local image file (a sidecar/custom cover). */
fun isLocalImageFileUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val clean = cleanLocalArtPath(url.trim())
    if (!clean.startsWith("/")) return false
    return clean.endsWith(".jpg", true) || clean.endsWith(".jpeg", true) ||
        clean.endsWith(".png", true) || clean.endsWith(".webp", true)
}

/**
 * Decode cap for one tile of a 2x2 cover mosaic (Offline folder cards,
 * playlist collages): a tile draws at roughly half a card's width, so the
 * 544px card default decodes four covers at four times the pixels any of
 * them can show. At or under 256 the Android decoder also takes the
 * thumbnail cache and RGB_565 path.
 */
const val MOSAIC_ART_MAX_PX = 256

/**
 * [maxSizePx] bounds the decode, and callers that know their display size
 * must pass it: `artworkDecodePx(displayDp, density, lowRamDevice)` for a
 * tile of a known dp size, [MOSAIC_ART_MAX_PX] for a mosaic quadrant. The
 * 544 default is a full card's worth of pixels — right for a card, waste
 * for anything smaller, and every row/mosaic caller that omits it pays
 * that decode and memory per tile.
 */
@Composable
expect fun LocalArtworkImage(
    url: String,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    maxSizePx: Int = 544,
    localUri: String? = null,
    title: String? = null,
    artist: String? = null,
    onLoadingStateChanged: ((isLoading: Boolean, isSuccess: Boolean) -> Unit)? = null,
    fallback: @Composable () -> Unit = { DefaultCoverTile(modifier = modifier, contentScale = contentScale, title = title) },
)
