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
import com.music.bitchord.data.artwork.OnlineArtworkStore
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
    // Set once embedded extraction has actually come back empty: only then
    // may the online title+artist cover stand in, so a track whose own
    // embedded picture exists never shows a catalogue edition instead.
    var extractionFailed by remember(identity) { mutableStateOf(false) }
    val onlineRevision by OnlineArtworkStore.revision.collectAsStateWithLifecycle()
    val cachedOnline = remember(identity, onlineRevision) {
        song?.let { OnlineArtworkStore.cachedTrackArt(context, it) }
    }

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
            // Embedded/sidecar art wins; then the track's own remote
            // thumbnail; then the original online cover fetched by
            // title + artist — never a folder-mate's cover.
            if (art == null && remoteFallback == null) {
                extractionFailed = true
                if (cachedOnline != null) {
                    resolved = cachedOnline
                } else if (song != null) {
                    OnlineArtworkStore.requestTrackArt(context, song, localKey)
                }
            } else {
                resolved = art ?: remoteFallback ?: resolved
            }
            return@LaunchedEffect
        }
        if (song != null && thumbnail == null && sidecar == null &&
            !song.videoId.startsWith("webdav:") && !song.videoId.startsWith("smb:")
        ) {
            // History/cached/catalogue row with no thumbnail of its own:
            // fetch the original cover by title + artist.
            if (cachedOnline != null) {
                resolved = cachedOnline
            } else {
                OnlineArtworkStore.requestTrackArt(context, song, localKey)
            }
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
    // An online cover that landed after extraction failed replaces the
    // unresolved local_art:// attempt (which would draw the placeholder).
    LaunchedEffect(identity, cachedOnline, extractionFailed) {
        val awaitingOnline = extractionFailed ||
            (!isLocal && thumbnail == null)
        if (awaitingOnline && cachedOnline != null && custom == null && sidecar == null) {
            resolved = cachedOnline
        }
    }
    return custom ?: resolved
}

/**
 * The persisted online cover for an album (fetched by album title + artist
 * when the group has no concrete art of its own), triggering the fetch when
 * [needsOnlineArt] and returning the `file://` URI once it lands.
 */
@Composable
fun rememberOnlineAlbumArtworkUrl(
    title: String?,
    artist: String?,
    needsOnlineArt: Boolean = true,
): String? {
    val context = LocalContext.current
    val revision by OnlineArtworkStore.revision.collectAsStateWithLifecycle()
    val cached = remember(title, artist, revision) {
        OnlineArtworkStore.cachedAlbumArt(context, title, artist)
    }
    LaunchedEffect(title, artist, needsOnlineArt, cached) {
        if (needsOnlineArt && cached == null) {
            OnlineArtworkStore.requestAlbumArt(context, title, artist)
        }
    }
    return cached
}

/** As [rememberOnlineAlbumArtworkUrl], for a track by title + artist. */
@Composable
fun rememberOnlineTrackArtworkUrl(
    title: String?,
    artist: String?,
    needsOnlineArt: Boolean = true,
): String? {
    val context = LocalContext.current
    val revision by OnlineArtworkStore.revision.collectAsStateWithLifecycle()
    val cached = remember(title, artist, revision) {
        OnlineArtworkStore.cachedTrackArt(context, title, artist)
    }
    LaunchedEffect(title, artist, needsOnlineArt, cached) {
        if (needsOnlineArt && cached == null) {
            OnlineArtworkStore.requestTrackArt(context, title, artist)
        }
    }
    return cached
}
