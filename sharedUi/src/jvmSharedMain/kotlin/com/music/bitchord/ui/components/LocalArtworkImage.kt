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
    if (url.isNullOrBlank()) return false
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

    /** `ContentResolver.loadThumbnail` — folder/album grouped on Android. */
    SYSTEM_THUMBNAIL,

    /** `albumart/<album_id>` — folder grouped, see [isAlbumArtUri]. */
    ALBUM_ART,
}

/**
 * Only embedded/sidecar art may be written into the per-track cache. System
 * thumbnail / album art may be shown transiently for ordinary local files,
 * but persisting it under a track's key poisons that track permanently
 * (the cache is write-if-missing), and for `Music/UMtify` downloads it must
 * not be used at all — see [mayUseSystemArtwork].
 */
fun mayPersistArtwork(provenance: ArtworkProvenance): Boolean =
    provenance == ArtworkProvenance.EMBEDDED || provenance == ArtworkProvenance.SIDECAR

/** System (folder-grouped) art is never acceptable for a UMtify download. */
fun mayUseSystemArtwork(isUmtifyDownload: Boolean): Boolean = !isUmtifyDownload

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
    if (!cachedLocal.isNullOrBlank()) return cachedLocal
    if (!localKey.isNullOrBlank()) return "local_art://$localKey"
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

@Composable
expect fun LocalArtworkImage(
    url: String,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    maxSizePx: Int = 160,
    localUri: String? = null,
    title: String? = null,
    artist: String? = null,
    onLoadingStateChanged: ((isLoading: Boolean, isSuccess: Boolean) -> Unit)? = null,
    fallback: @Composable () -> Unit = { DefaultCoverTile(modifier = modifier, contentScale = contentScale, title = title) },
)
