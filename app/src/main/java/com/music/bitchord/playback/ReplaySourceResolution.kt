package com.music.bitchord.playback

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
     * Replay cover art, best first: the saved download sidecar, embedded /
     * cached local art, the matched on-device or cached copy's thumbnail,
     * then the entry's own online thumbnail at row size. Blank, cache-path
     * and known-dead file art never wins — the caller passes only art it
     * has verified exists for the file-backed slots, and a stale
     * `file://` entry thumbnail is dropped here so the row falls through
     * to a copy that can actually draw.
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
        fun usable(art: String?): String? = art?.takeIf {
            it.isNotBlank() && !it.contains("/cache/") && !it.contains("cacheDir") &&
                !it.lowercase().contains("/audio/albumart/")
        }
        usable(sidecar)?.let { return it }
        usable(embeddedOrCachedLocal)?.let { return it }
        // The original cover fetched online by this track's title + artist
        // and persisted on device: it outranks a matched copy's thumbnail
        // (which may be a remote URL that cannot draw offline).
        usable(onlineArt)?.let { return it }
        usable(matchedCopyArt)?.takeUnless {
            (it.startsWith("file://") || it.startsWith("/")) && !entryArtFileExists &&
                it == entryArt
        }?.let { return it.artworkAt(ROW_ART_PX) ?: it }
        usable(cachedCopyArt)?.let { return it.artworkAt(ROW_ART_PX) ?: it }
        val entry = usable(entryArt) ?: return null
        return when {
            entry.startsWith("http://") || entry.startsWith("https://") ->
                entry.artworkAt(ROW_ART_PX) ?: entry
            entry.startsWith("local_art://") -> entry
            (entry.startsWith("file://") || entry.startsWith("/")) && entryArtFileExists -> entry
            else -> null
        }
    }

}
