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
import com.music.bitchord.data.artwork.ArtworkCandidate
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
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Candidate resolution stats files and bounds-decodes covers
 * ([ArtworkDimensions.validate], sidecar/cached lookups), so it runs here,
 * never in composition. Bounded so a feed of rows resolving at once cannot
 * flood the IO pool.
 */
private val artworkResolveDispatcher = Dispatchers.IO.limitedParallelism(4)

/**
 * Last resolved URL per artwork identity, so a row scrolling back into
 * composition draws its settled cover on the first frame while the effect
 * revalidates off the UI thread. Bounded by wholesale clear; a stale entry
 * is corrected by that revalidation, never trusted as final.
 */
private val resolvedArtworkUrls = ConcurrentHashMap<String, String>()

private fun cacheResolvedArtwork(key: String, url: String?) {
    if (url == null) {
        resolvedArtworkUrls.remove(key)
        return
    }
    if (resolvedArtworkUrls.size > 1024) resolvedArtworkUrls.clear()
    resolvedArtworkUrls[key] = url
}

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
 * Keyed on the composite artwork identity (catalogue id + actual file).
 * The revision flows (a sidecar/online cover landing, a URL failing) are
 * collected inside the effect, not in composition: a bump re-resolves
 * this row on IO and publishes only if its own URL actually changed, so
 * one cover landing no longer recomposes every row on screen. Until the
 * first resolution lands, a stat-free interim (custom cover, embedded
 * attempt, or the row thumbnail) draws instead of a blank.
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
    // at once. [ignoreCustom] is the editor's source-art preview. Scoped
    // to this track's cover: editing another track's cover does not
    // recompose this row.
    val custom by remember(song?.videoId, ignoreCustom) {
        SongEditStore.edits
            .map { edits ->
                if (ignoreCustom) {
                    null
                } else {
                    song?.videoId?.let { edits[it]?.coverPath }?.let { "file://$it" }
                }
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = if (ignoreCustom) {
            null
        } else {
            song?.let { SongEditStore.edits.value[it.videoId]?.coverPath }
                ?.let { "file://$it" }
        },
    )

    val localKey = song?.localUri ?: song?.localPath
        ?: song?.videoId?.takeIf {
            it.startsWith("content://") || it.startsWith("/") ||
                it.startsWith("file://") || it.startsWith("local_art://")
        }
    val isLocal = localKey != null
    val isRemoteSource = song?.videoId?.startsWith("webdav:") == true ||
        song?.videoId?.startsWith("smb:") == true
    val offline = AppSettings.isOffline
    val thumbnail = song?.thumbnailUrl?.takeIf { it.isNotBlank() && !isAlbumArtUri(it) }

    // Stat-free first frame. The effect below replaces it with the
    // validated chain winner; a row that has resolved before starts from
    // its cached winner instead (see resolvedArtworkUrls).
    val interim = remember(identity, custom, offline) {
        when {
            custom != null -> custom
            isLocal && localKey != null -> "local_art://$localKey"
            thumbnail != null && (thumbnail.startsWith("http://") ||
                thumbnail.startsWith("https://")) -> {
                val rung = thumbnail.artworkAt(ROW_ART_PX) ?: thumbnail
                rung.takeIf { !offline && !FailedArtworkCache.isFailed(it) }
            }
            thumbnail != null -> thumbnail
            !offline && !isRemoteSource -> videoIdArtworkUrl(song?.videoId)
                ?.takeIf { !FailedArtworkCache.isFailed(it) }
            else -> null
        }
    }

    val cacheKey = "$identity|$custom|$offline|$ignoreCustom"
    var resolved by remember(cacheKey) {
        mutableStateOf(resolvedArtworkUrls[cacheKey])
    }

    LaunchedEffect(cacheKey) {
        // Extraction and online requests are once-per-identity work here:
        // a revision bump from another track's cover revalidates this
        // row's candidates (cheap, verdict-cached) but must not re-extract
        // its file or re-ask for its online cover.
        var extractionAttempted = false
        var lastUpgradeRequestKey: String? = null
        // The last chain winner, for the settled check below.
        var settled: ArtworkCandidate? = null

        fun publish(url: String?) {
            if (url != resolved) resolved = url
            cacheResolvedArtwork(cacheKey, url)
        }

        fun requestOnlineUpgrade(chosen: ArtworkCandidate?) {
            val currentSong = song ?: return
            val requestKey = "${chosen?.source}|${chosen?.url}"
            if (requestKey == lastUpgradeRequestKey) return
            lastUpgradeRequestKey = requestKey
            OnlineArtworkStore.requestTrackArt(context, currentSong, localKey)
        }

        combine(
            LocalArtworkCache.artworkVersionFlow,
            FailedArtworkCache.revision,
            OnlineArtworkStore.revision,
        ) { artworkVersion, failedRevision, onlineRevision ->
            Triple(artworkVersion, failedRevision, onlineRevision)
        }.distinctUntilChanged().collect {
            // The revision flows are global counters with no per-track key,
            // so every cover landing anywhere re-runs this collector for
            // every row on screen. A row already settled on its custom cover
            // or a good saved sidecar cannot be outranked by anything a
            // revision bump could bring — only a custom-cover change can,
            // and that is in [cacheKey], so it restarts this effect — so
            // the re-resolution is skipped outright. Anything less settled
            // (embedded, online, matched copy, small, missing) still
            // re-resolves, because a sidecar or online cover landing for
            // this track really can outrank it.
            val previous = settled
            if (previous != null &&
                (previous.source == ArtworkSource.CUSTOM ||
                    previous.source == ArtworkSource.SIDECAR) &&
                !artworkNeedsUpgrade(previous) &&
                !FailedArtworkCache.isFailed(previous.url)
            ) {
                return@collect
            }
            val chosen = withContext(artworkResolveDispatcher) {
                resolveArtworkCandidate(
                    context = context,
                    song = song,
                    custom = custom,
                    localKey = localKey,
                    isLocal = isLocal,
                    thumbnail = thumbnail,
                    isRemoteSource = isRemoteSource,
                    offline = offline,
                )
            }
            settled = chosen
            // Never blank while fetching: a local file with nothing
            // resolved yet still attempts embedded extraction in the image
            // composable, and a small interim (already in the chain) keeps
            // drawing meanwhile.
            publish(
                chosen?.url ?: if (isLocal && localKey != null && custom == null) {
                    "local_art://$localKey"
                } else {
                    custom
                },
            )

            if (song == null || custom != null) return@collect
            if (isLocal && localKey != null) {
                // Already drawing the track's own good sidecar/embedded
                // art: nothing to extract, nothing to fetch. A good online
                // cover or remote thumbnail does not end it — embedded art
                // outranks both, so extraction still gets its one chance.
                if (!artworkNeedsUpgrade(chosen) &&
                    (chosen?.source == ArtworkSource.SIDECAR ||
                        chosen?.source == ArtworkSource.EMBEDDED)
                ) {
                    return@collect
                }
                if (!extractionAttempted) {
                    extractionAttempted = true
                    val art = withContext(Dispatchers.IO) {
                        LocalMediaRepository.extractAndCacheLocalArt(
                            context,
                            localKey,
                            localKey,
                        )
                    }
                    if (art != null) {
                        val validated = withContext(artworkResolveDispatcher) {
                            ArtworkDimensions.validate(
                                context,
                                art,
                                ArtworkSource.EMBEDDED,
                                offline,
                            )
                        }
                        if (validated.isUsable) {
                            // The extracted art joins the chain at its
                            // measured quality: it replaces a small/failed
                            // interim, never a good sidecar/custom/online.
                            publish(
                                chooseArtworkCandidate(
                                    listOfNotNull(chosen, validated),
                                )?.url ?: art,
                            )
                            // A small embedded picture draws as the interim
                            // and still asks online for the real sleeve; a
                            // good one ends here.
                            if (!validated.isSmall) return@collect
                        }
                    }
                }
                if (!offline && artworkNeedsUpgrade(chosen)) {
                    requestOnlineUpgrade(chosen)
                }
                return@collect
            }
            if (isRemoteSource) {
                if (chosen == null && !extractionAttempted) {
                    extractionAttempted = true
                    val remoteResolved = RemoteArtworkStore.resolveArt(context, song)
                    if (remoteResolved != null) publish(remoteResolved)
                }
                return@collect
            }
            // Catalogue/history row: fetch the original cover online
            // whenever what draws is missing, small, a video frame, or
            // only the row's own thumbnail that already failed (the chain
            // has advanced past it, so chosen is null/video/small in that
            // case).
            if (!offline && artworkNeedsUpgrade(chosen)) {
                requestOnlineUpgrade(chosen)
            }
        }
    }

    return resolved ?: interim
}

/**
 * The candidate chain, run on [artworkResolveDispatcher] by the caller:
 * every lookup here may stat a file or bounds-decode a cover on a
 * verdict-cache miss.
 */
private fun resolveArtworkCandidate(
    context: android.content.Context,
    song: Song?,
    custom: String?,
    localKey: String?,
    isLocal: Boolean,
    thumbnail: String?,
    isRemoteSource: Boolean,
    offline: Boolean,
): ArtworkCandidate? {
    val cachedLocal = if (isLocal && localKey != null) {
        LocalMediaRepository.getCachedLocalArtUri(context, localKey)
    } else {
        null
    }
    // Saved per-track sidecar (`download-artwork/<trackId>` or the
    // thumbnail-hash file) — first priority for every track list, so a
    // downloaded Opus/WebM row draws its saved cover even when its
    // metadata kept only a remote URL and embedded extraction fails.
    val sidecar = song?.let { MediaTagger.sidecarFor(context, it.thumbnailUrl, it.videoId) }
    val cachedOnline = song?.let { OnlineArtworkStore.cachedTrackArt(context, it) }
    // The track's own http thumbnail at row rendition is a matched-copy
    // tier candidate here (it is this row's art, not a history entry's
    // last resort); a stale file / local_art attempt / failed URL
    // validates as unusable and the chain advances.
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
    return chooseArtworkCandidate(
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
        ),
    )
}

/**
 * The persisted online cover for an album (fetched by album title + artist
 * when the group has no concrete art of its own), triggering the fetch
 * when [needsOnlineArt] and returning the `file://` URI once it lands. A
 * small cached cover still asks for its upgrade.
 *
 * The global online revision is collected in the effect, not composition,
 * and the cached-file check runs on IO: another album's cover landing
 * rechecks this one off-thread and recomposes it only if its own cover
 * changed.
 */
@Composable
fun rememberOnlineAlbumArtworkUrl(
    title: String?,
    artist: String?,
    needsOnlineArt: Boolean = true,
): String? {
    val context = LocalContext.current
    val cacheKey = "album|$title|$artist"
    var cached by remember(cacheKey) { mutableStateOf(resolvedArtworkUrls[cacheKey]) }
    LaunchedEffect(cacheKey, needsOnlineArt) {
        var lastRequestFor: String? = null
        var requested = false
        OnlineArtworkStore.revision.collect {
            val found = withContext(artworkResolveDispatcher) {
                OnlineArtworkStore.cachedAlbumArt(context, title, artist)
            }
            if (found != cached) cached = found
            cacheResolvedArtwork(cacheKey, found)
            if (needsOnlineArt && (!requested || found != lastRequestFor)) {
                requested = true
                lastRequestFor = found
                OnlineArtworkStore.requestAlbumArt(context, title, artist)
            }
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
    val cacheKey = "track|$title|$artist"
    var cached by remember(cacheKey) { mutableStateOf(resolvedArtworkUrls[cacheKey]) }
    LaunchedEffect(cacheKey, needsOnlineArt) {
        var lastRequestFor: String? = null
        var requested = false
        OnlineArtworkStore.revision.collect {
            val found = withContext(artworkResolveDispatcher) {
                OnlineArtworkStore.cachedTrackArt(context, title, artist)
            }
            if (found != cached) cached = found
            cacheResolvedArtwork(cacheKey, found)
            if (needsOnlineArt && (!requested || found != lastRequestFor)) {
                requested = true
                lastRequestFor = found
                OnlineArtworkStore.requestTrackArt(context, title, artist)
            }
        }
    }
    return cached
}
