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
import com.music.bitchord.data.remote.RemoteArtworkStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A drawable art URL for [song]: its own thumbnail when it has one, else the
 * embedded picture pulled out of the remote or local file and cached — else null.
 *
 * The extraction only ever runs for remote/local tracks with no cached thumbnail;
 * every other row resolves synchronously to what it already had, so this is
 * safe to call from shared components like [SongRow] that draw every library
 * in the app. Keyed on the track id, so a recycled row re-resolves instead
 * of flashing a stranger's cover.
 */
@Composable
fun rememberRemoteArtworkUrl(song: Song?, ignoreCustom: Boolean = false): String? {
    val context = LocalContext.current
    val key = song?.videoId
    // The listener's own cover outranks anything the track came with, here
    // rather than at each image: every row, the queue, the mini player and the
    // shared player all resolve artwork through this function or the host
    // wrapper around it, so one check puts a custom cover everywhere at once.
    // [ignoreCustom] is the editor's source-art preview.
    val edits by SongEditStore.edits.collectAsStateWithLifecycle()
    val custom = if (ignoreCustom) null else song?.let { edits[it.videoId]?.coverPath }?.let { "file://$it" }

    val localKey = song?.localUri ?: song?.videoId
    val isLocal = localKey != null && (localKey.startsWith("content://") || localKey.startsWith("/") || localKey.startsWith("file://") || localKey.startsWith("local_art://"))
    val cachedLocal = remember(localKey) {
        if (isLocal && localKey != null) {
            LocalMediaRepository.getCachedLocalArtUri(context, localKey)
        } else null
    }

    val initialArt = if (isLocal && localKey != null) {
        cachedLocal ?: song?.thumbnailUrl?.takeIf { isLocalArtUrl(it) } ?: "local_art://$localKey"
    } else {
        cachedLocal ?: song?.thumbnailUrl
    }

    var resolved by remember(key) {
        mutableStateOf(initialArt)
    }
    if (resolved == null && initialArt != null) {
        resolved = initialArt
    }

    LaunchedEffect(key, custom) {
        if (custom != null) {
            if (resolved != custom) resolved = custom
            return@LaunchedEffect
        }
        if (cachedLocal != null) {
            // Keep an already-displayed local_art:// key stable on the same track to avoid
            // restarting Coil/LocalArtworkImage/Palette mid-reopen; only populate if null.
            if (resolved == null) resolved = cachedLocal
            return@LaunchedEffect
        }
        if (isLocal && localKey != null) {
            withContext(Dispatchers.IO) {
                val art = LocalMediaRepository.extractAndCacheLocalArt(context, localKey, localKey)
                if (art != null && resolved == null) {
                    resolved = art
                }
            }
            return@LaunchedEffect
        }
        if (song != null && song.thumbnailUrl == null &&
            (song.videoId.startsWith("webdav:") || song.videoId.startsWith("smb:"))
        ) {
            val remoteResolved = RemoteArtworkStore.resolveArt(context, song)
            if (remoteResolved != null && resolved != remoteResolved) {
                resolved = remoteResolved
            }
        } else if (!song?.thumbnailUrl.isNullOrBlank() && resolved == null) {
            resolved = song?.thumbnailUrl
        }
    }
    return custom ?: resolved
}
