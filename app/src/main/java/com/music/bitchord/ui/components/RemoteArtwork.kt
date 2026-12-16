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
import com.music.bitchord.data.artwork.ArtworkDimensions
import com.music.bitchord.data.artwork.ArtworkSource
import com.music.bitchord.data.artwork.OnlineArtworkStore
import com.music.bitchord.data.artwork.artworkNeedsUpgrade
import com.music.bitchord.data.artwork.chooseArtworkCandidate
import com.music.bitchord.data.artwork.videoIdArtworkUrl
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.remote.RemoteArtworkStore
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.MediaTagger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A drawable art URL for [song], resolved through the shared candidate
 * chain ([com.music.bitchord.data.artwork.orderArtworkCandidates]): the
 * listener's custom cover, the saved per-track sidecar, embedded full
 * art, the persisted online cover, the track's own thumbnail, the
 * catalogue video's `hqdefault`, and a fresh online title+artist fetch —
 * with every candidate validated (exists, decodes, measured, not already
 * failed) so the chain advances past a stale `file://`, a dead http URL,
 * a `local_art://` attempt for a file with no picture, and a 128px
 * thumbnail instead of stopping on a blank or a blur. A small cover still
 * draws as the interim while the online upgrade is fetched.
 *
 * This is the history-row fix in particular: a catalogue-id row whose
 * thumbnail is `local_art://…` or a deleted download's `file://` used to
 * count as "has art", so the online fetch never ran and the tile stayed
 * blank. Now those classify as missing and the fetch runs.
 *
 * Keyed on the composite artwork identity (catalogue id + actual file),
 * the artwork version (a sidecar/online cover landing re-resolves), and
 * the failed-artwork revision (a load error advances to the next
 * candidate). A folder-grouped `albumart/<album_id>` thumbnail is never
 * used.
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
    // rather than at each image: every row, the queue, the mini player and
    // the shared player all resolve artwork through this function or the
    // host wrapper around it, so one check puts a custom cover everywhere
    // at once. [ignoreCustom] is the editor's source-art preview.
    val edits by SongEditStore.edits.collectAsStateWithLifecycle()
    val custom = if (ignoreCustom) null else song?.let { edits[it.videoId]?.coverPath }?.let { "file://$it" }

    val localKey = song?.localUri ?: song?.localPath
        ?: song?.videoId?.takeIf {
            it.startsWith("content://") || it.startsWith("/") ||
                it.startsWith("file://") || it.startsWith("local_art://")
        }
    val isLocal = localKey != null
    val isRemoteSource = song?.videoId?.startsWith("webdav:") == true ||
        song?.videoId?.startsWith("smb:") == true
    val offline = AppSettings.isOffline

    // A sidecar or online cover landing, or a URL failing, re-resolves
    // this row instead of leaving it on the placeholder/failed candidate.
    val artworkVersion by LocalArtworkCache.artworkVersionFlow.collectAsStateWithLifecycle()
    val failedRevision by FailedArtworkCache.revision.collectAsStateWithLifecycle()
    val onlineRevision by OnlineArtworkStore.revision.collectAsStateWithLifecycle()

    val cachedLocal = remember(identity, artworkVersion) {
        if (isLocal && localKey != null) {
            LocalMediaRepository.getCachedLocalArtUri(context, localKey)
        } else {
            null
        }
    }
    // Saved per-track sidecar (`download-artwork/<trackId>` or the
    // thumbnail-hash file) — first priority for every track list, so a
    // downloaded Opus/WebM row draws its saved cover even when its
    // metadata kept only a remote URL and embedded extraction fails.
    val sidecar = remember(identity, artworkVersion) {
        song?.let { MediaTagger.sidecarFor(context, it.thumbnailUrl, it.videoId) }
    }
    val cachedOnline = remember(identity, onlineRevision) {
        song?.let { OnlineArtworkStore.cachedTrackArt(context, it) }
    }
    val thumbnail = song?.thumbnailUrl?.takeIf { it.isNotBlank() && !isAlbumArtUri(it) }

    // The synchronous chain. The track's own http thumbnail at row
    // rendition is a matched-copy-tier candidate here (it is this row's
    // art, not a history entry's last resort); a stale file / local_art
    // attempt / failed URL validates as unusable and the chain advances.
    val candidates = remember(
        identity, artworkVersion, failedRevision, onlineRevision,
        custom, sidecar, cachedLocal, cachedOnline, thumbnail, offline,
    ) {
        val thumbnailCandidate = when {
            thumbnail == null -> null
            thumbnail.startsWith("http://") || thumbnail.startsWith("https://") ->
                ArtworkDimensions.validate(
                    context,
                    thumbnail.artworkAt(ROW_ART_PX) ?: thumbnail,
                    ArtworkSource.MATCHED_COPY,
                    offline,
                )
            thumbnail.contains("download-artwork") ->
                ArtworkDimensions.validate(context, thumbnail, ArtworkSource.SIDECAR, offline)
            else ->
                ArtworkDimensions.validate(context, thumbnail, ArtworkSource.EMBEDDED, offline)
        }
        listOfNotNull(
            ArtworkDimensions.validate(context, custom, ArtworkSource.CUSTOM, offline),
            ArtworkDimensions.validate(context, sidecar, ArtworkSource.SIDECAR, offline),
            ArtworkDimensions.validate(context, cachedLocal, ArtworkSource.EMBEDDED, offline),
            ArtworkDimensions.validate(context, cachedOnline, ArtworkSource.CACHED_ONLINE, offline),
            thumbnailCandidate,
            if (isRemoteSource) {
                null
            } else {
                ArtworkDimensions.validate(
                    context,
                    videoIdArtworkUrl(song?.videoId),
                    ArtworkSource.VIDEO_ID,
                    offline,
                )
            },
        )
    }
    val chosen = remember(candidates) { chooseArtworkCandidate(candidates) }

    // Extraction / remote-source resolution lands asynchronously and
    // replaces the interim; keyed on identity + version so a cover that
    // arrives for the same file is picked up.
    var extracted by remember(identity) { mutableStateOf<String?>(null) }
    LaunchedEffect(identity, artworkVersion, custom, chosen?.source, chosen?.isSmall) {
        if (song == null || custom != null) return@LaunchedEffect
        if (isLocal && localKey != null) {
            // Already drawing the track's own good sidecar/embedded art:
            // nothing to extract, nothing to fetch. A good online cover
            // or remote thumbnail does not end it — embedded art outranks
            // both, so extraction still gets its one chance.
            if (!artworkNeedsUpgrade(chosen) &&
                (chosen?.source == ArtworkSource.SIDECAR ||
                    chosen?.source == ArtworkSource.EMBEDDED)
            ) {
                return@LaunchedEffect
            }
            val art = withContext(Dispatchers.IO) {
                LocalMediaRepository.extractAndCacheLocalArt(context, localKey, localKey)
            }
            if (art != null) {
                val validated = ArtworkDimensions.validate(
                    context, art, ArtworkSource.EMBEDDED, offline,
                )
                if (validated.isUsable) extracted = art
                // A small embedded picture draws as the interim and still
                // asks online for the real sleeve; a good one ends here.
                if (!validated.isSmall && validated.isUsable) return@LaunchedEffect
            }
            if (!offline && artworkNeedsUpgrade(chosen)) {
                OnlineArtworkStore.requestTrackArt(context, song, localKey)
            }
            return@LaunchedEffect
        }
        if (isRemoteSource) {
            if (chosen == null) {
                val remoteResolved = RemoteArtworkStore.resolveArt(context, song)
                if (remoteResolved != null) extracted = remoteResolved
            }
            return@LaunchedEffect
        }
        // Catalogue/history row: fetch the original cover online whenever
        // what draws is missing, small, a video frame, or only the row's
        // own thumbnail that already failed (the chain has advanced past
        // it, so chosen is null/video/small in that case).
        if (!offline && artworkNeedsUpgrade(chosen)) {
            OnlineArtworkStore.requestTrackArt(context, song, localKey)
        }
    }

    // The extracted art joins the chain at its measured quality: it
    // replaces a small/failed interim, never a good sidecar/custom/online.
    val extractedCandidate = remember(extracted, offline) {
        extracted?.let {
            ArtworkDimensions.validate(context, it, ArtworkSource.EMBEDDED, offline)
        }
    }
    val finalChosen = remember(candidates, extractedCandidate) {
        chooseArtworkCandidate(candidates + listOfNotNull(extractedCandidate))
    }
    // Never blank while fetching: a local file with nothing resolved yet
    // still attempts embedded extraction in the image composable, and a
    // small interim (already in the chain) keeps drawing meanwhile.
    return finalChosen?.url ?: if (isLocal && localKey != null && custom == null) {
        "local_art://$localKey"
    } else {
        custom
    }
}

/**
 * The persisted online cover for an album (fetched by album title + artist
 * when the group has no concrete art of its own), triggering the fetch
 * when [needsOnlineArt] and returning the `file://` URI once it lands. A
 * small cached cover still asks for its upgrade.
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
        if (needsOnlineArt) {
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
        if (needsOnlineArt) {
            OnlineArtworkStore.requestTrackArt(context, title, artist)
        }
    }
    return cached
}
