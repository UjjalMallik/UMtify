package com.music.bitchord.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.SongEditStore
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.remote.RemoteArtworkStore
import com.music.bitchord.download.MediaTagger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A drawable art URL for [song]: its own thumbnail when it has one, else the
 * embedded picture pulled out of the remote or local file and cached — else null.
 *
 * The extraction only ever runs for remote/local tracks with no cached thumbnail;
 * every other row resolves synchronously to what it already had, so this is
 * safe to call from shared components like [SongRow] that draw every library
 * in the app.
 *
 * Keyed on the composite artwork identity (catalogue id + actual file), not
 * the videoId alone: sequential downloaded tracks — and the same videoId
 * arriving as a different file — re-resolve instead of keeping the previous
 * track's cover. A folder-grouped `albumart/<album_id>` thumbnail is never
 * used; for a local/downloaded track the saved per-track sidecar outranks
 * the extracted cache, and a remote thumbnail is kept as the fallback when
 * the file carries no embedded picture.
 */
@Composable
fun rememberRemoteArtworkUrl(song: Song?, ignoreCustom: Boolean = false): String? {
    val context = LocalContext.current
    val identity = artworkIdentityKey(
        videoId = song?.videoId,
        localUri = song?.localUri,
        localPath = song?.localPath,
        thumbnailUrl = song?.thumbnailUrl,
    )
    // The listener's own cover outranks anything the track came with, here
    // rather than at each image: every row, the queue, the mini player and the
    // shared player all resolve artwork through this function or the host
    // wrapper around it, so one check puts a custom cover everywhere at once.
    // [ignoreCustom] is the editor's source-art preview.
    val edits by SongEditStore.edits.collectAsStateWithLifecycle()
    val custom = if (ignoreCustom) null else song?.let { edits[it.videoId]?.coverPath }?.let { "file://$it" }

    val localKey = song?.localUri ?: song?.localPath
        ?: song?.videoId?.takeIf {
            it.startsWith("content://") || it.startsWith("/") ||
                it.startsWith("file://") || it.startsWith("local_art://")
        }
    val isLocal = localKey != null
    val cachedLocal = remember(identity) {
        if (isLocal && localKey != null) {
            LocalMediaRepository.getCachedLocalArtUri(context, localKey)
        } else {
            null
        }
    }

    val thumbnail = song?.thumbnailUrl?.takeIf { it.isNotBlank() && !isAlbumArtUri(it) }
    // Saved per-track sidecar (`download-artwork/<trackId>` or the
    // thumbnail-hash file) — first priority for every track list, so a
    // downloaded Opus/WebM row draws its saved cover even when its
    // metadata kept only a remote URL and embedded extraction fails.
    val sidecar = remember(identity) {
        song?.let { MediaTagger.sidecarFor(context, it.thumbnailUrl, it.videoId) }
    }
    val remoteFallback = thumbnail?.takeIf {
        it.startsWith("http://") || it.startsWith("https://")
    }?.artworkAt(ROW_ART_PX)
    val initialArt = if (sidecar != null) {
        sidecar
    } else if (isLocal) {
        chooseInitialLocalArtwork(
            custom = null,
            thumbnailUrl = thumbnail,
            cachedLocal = cachedLocal,
            localKey = localKey,
        )
    } else {
        thumbnail?.artworkAt(ROW_ART_PX) ?: thumbnail
    }

    var resolved by remember(identity) { mutableStateOf(initialArt) }

    LaunchedEffect(identity, custom) {
        if (custom != null) {
            if (resolved != custom) resolved = custom
            return@LaunchedEffect
        }
        if (sidecar != null) {
            if (resolved != sidecar) resolved = sidecar
            return@LaunchedEffect
        }
        if (isLocal && localKey != null) {
            // Already showing the sidecar / cached per-track art: nothing to do.
            if (resolved != null && !resolved!!.startsWith("local_art://")) {
                return@LaunchedEffect
            }
            val art = withContext(Dispatchers.IO) {
                LocalMediaRepository.extractAndCacheLocalArt(context, localKey, localKey)
            }
            // Embedded/sidecar art wins; the track's own remote thumbnail is
            // the fallback when the file has no picture — never a
            // folder-mate's cover.
            resolved = art ?: remoteFallback ?: resolved
            return@LaunchedEffect
        }
        if (song != null && thumbnail == null &&
            (song.videoId.startsWith("webdav:") || song.videoId.startsWith("smb:"))
        ) {
            val remoteResolved = RemoteArtworkStore.resolveArt(context, song)
            if (remoteResolved != null && resolved != remoteResolved) {
                resolved = remoteResolved
            }
        } else if (thumbnail != null && resolved == null) {
            resolved = thumbnail
        }
    }
    return custom ?: resolved
}
