package com.music.bitchord.playback

import com.music.bitchord.data.artwork.ArtworkCandidate
import com.music.bitchord.data.artwork.ArtworkSource
import com.music.bitchord.data.artwork.chooseArtworkCandidate
import com.music.bitchord.data.artwork.videoIdArtworkUrl
import com.music.bitchord.data.isOfflineStarEligible
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.sources.TrackMatcher

/**
 * What a tapped Replay track should actually play.
 *
 * A Replay entry is a memory, not a file: it keeps the identity the track
 * had when it was heard, which may be a catalogue id, or — for a download
 * or local file played through Local Music — the device URI itself. Either
 * can outlive the file it names. The decision below is made fresh at tap
 * time against what is on the device *now*, so a deleted download falls
 * back to a stream online instead of dying on its stale URI, and offline
 * it finds whatever copy the device still holds.
 */
sealed interface ReplayResolution {
    /** A verified Downloads/Local Music file. Preferred online and offline. */
    data class PlayOnDevice(val song: Song) : ReplayResolution

    /** A fully-cached copy, offline only (online it is served by the stream). */
    data class PlayCached(val song: Song) : ReplayResolution

    /** Stream the catalogue/source id, local fields stripped. */
    data class Stream(val song: Song) : ReplayResolution

    /** The entry names a device file that is gone; find it in the catalogue. */
    data class SearchCatalogue(val song: Song) : ReplayResolution

    /** Offline, and no downloaded, local or cached copy exists. */
    data object UnavailableOffline : ReplayResolution
}

object ReplaySourceResolution {

    private val YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    /** Whether [videoId] names a device file rather than a catalogue row. */
    fun isDeviceFileId(videoId: String): Boolean =
        videoId.startsWith("content://") || videoId.startsWith("file://") ||
            videoId.startsWith("/")

    /**
     * Decide from already-gathered pools. [downloads] and [local] are the
     * permanent files (the caller existence-verifies the winner — see
     * [ReplayPlaybackResolver]); [cached] is the song cache. Matching is
     * exact identity first (catalogue id, file URI or path, named from
     * either side), then title + artist through [TrackMatcher], so a track
     * whose file moved or was re-downloaded under a new URI is still found,
     * while a same-title cover by another artist is not.
     */
    fun decide(
        song: Song,
        isOffline: Boolean,
        downloads: List<Song>,
        local: List<Song>,
        cached: List<Song>,
    ): ReplayResolution {
        val permanent = (downloads + local).filter { it.isOfflineStarEligible() }
        exactMatch(song, permanent)?.let { return ReplayResolution.PlayOnDevice(it) }
        titleMatch(song, permanent)?.let { return ReplayResolution.PlayOnDevice(it) }

        if (isOffline) {
            exactMatch(song, cached)?.let { return ReplayResolution.PlayCached(it) }
            titleMatch(song, cached)?.let { return ReplayResolution.PlayCached(it) }
            return ReplayResolution.UnavailableOffline
        }

        // Online with no file left: stream what can be streamed. A
        // catalogue id (or an addon/source key, or a remote URL) streams
        // as itself once the dead local fields are stripped; a device URI
        // has no stream behind it, so the catalogue is asked by
        // title + artist instead of the player being handed the dead URI.
        return if (isDeviceFileId(song.videoId)) {
            ReplayResolution.SearchCatalogue(song)
        } else {
            ReplayResolution.Stream(
                song.copy(localUri = null, localPath = null, folderUri = null),
            )
        }
    }

    /**
     * Instant online start for a catalogue-id entry: stream it directly
     * when no exact permanent copy is known, without title scoring or
     * artwork enrichment blocking playback. A known exact download/local
     * copy still wins (null here, full resolution plays the file), and
     * offline or device-file entries never take this path — they need the
     * pools / catalogue search exactly as before.
     */
    fun fastStream(song: Song, isOffline: Boolean, permanentSnapshot: List<Song>?): Song? {
        if (isOffline || song.videoId.isBlank() || isDeviceFileId(song.videoId)) return null
        if (permanentSnapshot != null &&
            exactMatch(song, permanentSnapshot.filter { it.isOfflineStarEligible() }) != null
        ) {
            return null
        }
        return song.copy(localUri = null, localPath = null, folderUri = null)
    }

    /** The same track by identity: catalogue id, file URI, or path. */
    fun exactMatch(song: Song, pool: List<Song>): Song? {
        val songUri = song.localUri?.takeIf { it.isNotBlank() }
        val songPath = song.localPath?.takeIf { it.isNotBlank() }
        return pool.firstOrNull { candidate ->
            val candidateUri = candidate.localUri?.takeIf { it.isNotBlank() }
            val candidatePath = candidate.localPath?.takeIf { it.isNotBlank() }
            (YOUTUBE_VIDEO_ID.matches(song.videoId) && candidate.videoId == song.videoId) ||
                (songUri != null && (candidateUri == songUri || candidate.videoId == songUri)) ||
                (candidateUri != null && candidateUri == song.videoId) ||
                (songPath != null && (candidatePath == songPath || candidate.videoId == songPath)) ||
                (candidatePath != null && candidatePath == song.videoId) ||
                // A cached copy keeps the catalogue id the entry was heard
                // under; a source key likewise. Device URIs are handled by
                // the URI clauses above, never by raw id equality alone
                // against a different file.
                (!isDeviceFileId(song.videoId) && song.videoId.isNotBlank() &&
                    candidate.videoId == song.videoId)
        }
    }

    /** The same recording by title + artist, judged by [TrackMatcher]. */
    fun titleMatch(song: Song, pool: List<Song>): Song? {
        if (song.title.isBlank() || pool.isEmpty()) return null
        return TrackMatcher.best(pool, TrackMatcher.targetOf(song))
    }

    /**
     * Replay cover art through the shared candidate chain: sidecar,
     * embedded/cached local, persisted online, matched/cached copy, then
     * the entry's own thumbnail. Blank, cache-path, folder-grouped and
     * known-dead file art never wins — the caller passes only art it has
     * verified exists for the file-backed slots (the embedded slot is
     * extraction-verified by construction), and a stale `file://` entry
     * thumbnail is dropped so the row falls through to a copy that can
     * actually draw. A thumbnail-cache URL is small and yields to any
     * good candidate.
     */
    fun chooseArtwork(
        sidecar: String?,
        embeddedOrCachedLocal: String?,
        matchedCopyArt: String?,
        cachedCopyArt: String?,
        entryArt: String?,
        entryArtFileExists: Boolean = false,
        onlineArt: String? = null,
    ): String? {
        fun candidate(
            art: String?,
            source: ArtworkSource,
            exists: Boolean = true,
            decodable: Boolean? = null,
        ): ArtworkCandidate {
            val url = art?.takeIf { it.isNotBlank() }
            val sized = if (url != null &&
                (url.startsWith("http://") || url.startsWith("https://"))
            ) {
                url.artworkAt(ROW_ART_PX) ?: url
            } else {
                url
            }
            return ArtworkCandidate(
                url = sized,
                source = source,
                exists = exists,
                decodable = decodable,
            )
        }
        val matchedIsStaleEntryFile = matchedCopyArt != null &&
            matchedCopyArt == entryArt && !entryArtFileExists &&
            (matchedCopyArt.startsWith("file://") || matchedCopyArt.startsWith("/"))
        return chooseArtworkCandidate(
            listOf(
                candidate(sidecar, ArtworkSource.SIDECAR),
                // Extraction-verified by the caller, including a
                // local_art:// naming a picture already extracted.
                candidate(
                    embeddedOrCachedLocal, ArtworkSource.EMBEDDED, decodable = true,
                ),
                candidate(onlineArt, ArtworkSource.CACHED_ONLINE),
                candidate(
                    matchedCopyArt, ArtworkSource.MATCHED_COPY,
                    exists = !matchedIsStaleEntryFile,
                ),
                candidate(cachedCopyArt, ArtworkSource.MATCHED_COPY),
                candidate(
                    entryArt, ArtworkSource.ENTRY_HTTP,
                    exists = entryArtFileExists ||
                        entryArt?.startsWith("http") == true ||
                        entryArt?.startsWith("local_art://") == true,
                    decodable = if (entryArt?.startsWith("local_art://") == true) {
                        true
                    } else {
                        null
                    },
                ),
            ),
        )?.url
    }

    /**
     * The thumbnail a resolved play carries: cross-resolved from the
     * entry, the winning copy, its sidecar and the persisted online
     * cover, so playing from Most Played/Replay shows the same cover the
     * row drew instead of whatever stale/tiny thumbnail the history
     * entry happened to store. A catalogue id's `hqdefault` is the
     * fallback before nothing.
     */
    fun crossResolvedThumbnail(
        entry: Song,
        winner: Song,
        sidecar: String? = null,
        cachedOnline: String? = null,
        isOffline: Boolean = false,
    ): String? {
        fun candidate(art: String?, source: ArtworkSource): ArtworkCandidate {
            val url = art?.takeIf { it.isNotBlank() }
            val sized = if (url != null &&
                (url.startsWith("http://") || url.startsWith("https://"))
            ) {
                url.artworkAt(ROW_ART_PX) ?: url
            } else {
                url
            }
            return ArtworkCandidate(
                url = sized,
                source = source,
                failed = isOffline && sized?.startsWith("http") == true,
            )
        }
        return chooseArtworkCandidate(
            listOf(
                candidate(sidecar, ArtworkSource.SIDECAR),
                candidate(cachedOnline, ArtworkSource.CACHED_ONLINE),
                candidate(winner.thumbnailUrl, ArtworkSource.MATCHED_COPY),
                candidate(videoIdArtworkUrl(winner.videoId), ArtworkSource.VIDEO_ID),
                candidate(entry.thumbnailUrl, ArtworkSource.ENTRY_HTTP),
            ),
        )?.url
    }
}
