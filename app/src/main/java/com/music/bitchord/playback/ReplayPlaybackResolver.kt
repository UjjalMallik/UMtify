package com.music.bitchord.playback

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.Downloads
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Android half of [ReplaySourceResolution]: gathers what is actually on
 * this device right now — verified Downloads, Local Music, the fully-cached
 * songs — and turns the pure decision into a playable [Song].
 *
 * The case this exists for: a track streamed, later downloaded, then the
 * download deleted. Its Replay entry still names the dead file (or a
 * catalogue id whose download record points at one), and handing that to
 * the player used to end at "File not found on device storage". Now the
 * tap resolves first: the file if it still exists, a stream (or a
 * title + artist catalogue search) when online, and offline whatever
 * downloaded/local/cached copy remains — or nothing, which the caller
 * reports as an offline-unavailable notice rather than a dead file.
 */
object ReplayPlaybackResolver {

    /**
     * The song to play for a tapped Replay entry, or null when offline and
     * no copy exists on the device (or the online catalogue search found
     * no match). Runs its disk and network work off the main thread.
     */
    suspend fun resolve(context: Context, song: Song): Song? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val isOffline = AppSettings.isOffline

        var downloads = runCatching { Downloads.getDownloadedSongs(appContext) }
            .getOrDefault(emptyList())
        var local = if (
            LocalMediaRepository.hasStoragePermission(appContext) ||
            LocalMediaRepository.hasCustomFolders()
        ) {
            runCatching { LocalMediaRepository.getLocalMusic(appContext) }
                .getOrDefault(emptyList())
        } else {
            // The in-memory index may still hold rows a folder scan left;
            // they are verified below before anything plays from them.
            LocalMediaRepository.allLocalSongsFlow.value
        }
        val cached = runCatching { AudioCache.cachedSongs().map { it.song } }
            .getOrDefault(emptyList())

        // A winner from the local index is verified before it plays: the
        // index can outlive its files, and verifying every row up front
        // would be a binder round trip per song on the device. A dead
        // winner is dropped (and its download record forgotten) and the
        // decision is taken again without it.
        repeat(MAX_VERIFICATION_ATTEMPTS) {
            when (val decision = ReplaySourceResolution.decide(
                song = song,
                isOffline = isOffline,
                downloads = downloads,
                local = local,
                cached = cached,
            )) {
                is ReplayResolution.PlayOnDevice -> {
                    if (fileExists(appContext, decision.song)) {
                        return@withContext decision.song
                    }
                    decision.song.localUri?.let { Downloads.forgetUri(it) }
                    downloads = downloads - decision.song
                    local = local - decision.song
                }
                is ReplayResolution.PlayCached -> return@withContext decision.song
                is ReplayResolution.Stream -> {
                    forgetDeadDownloadRecord(appContext, song)
                    return@withContext decision.song
                }
                is ReplayResolution.SearchCatalogue -> {
                    forgetDeadDownloadRecord(appContext, song)
                    return@withContext searchCatalogue(song)
                }
                ReplayResolution.UnavailableOffline -> return@withContext null
            }
        }
        null
    }

    /** Whether the permanent file behind [song] is still on storage. */
    private fun fileExists(context: Context, song: Song): Boolean {
        song.localPath?.takeIf { it.isNotBlank() }?.let { path ->
            if (File(path).exists()) return true
        }
        val uri = song.localUri?.takeIf { it.isNotBlank() } ?: return false
        return when {
            uri.startsWith("/") -> File(uri).exists()
            uri.startsWith("file://") || uri.startsWith("content://") ->
                DownloadStore.exists(context, Uri.parse(uri))
            else -> false
        }
    }

    /**
     * A download record naming a file that is gone is a claim already shown
     * false; forgetting it (every alias filed under that URI) stops the
     * next queue build from injecting the dead URI again.
     */
    private fun forgetDeadDownloadRecord(context: Context, song: Song) {
        listOfNotNull(song.localUri, song.videoId)
            .filter { ReplaySourceResolution.isDeviceFileId(it) }
            .forEach { candidate ->
                val exists = when {
                    candidate.startsWith("/") -> File(candidate).exists()
                    else -> DownloadStore.exists(context, Uri.parse(candidate))
                }
                if (!exists) Downloads.forgetUri(candidate)
            }
    }

    /**
     * Find the catalogue row for a track whose entry only names a deleted
     * device file, by title + artist. [TrackMatcher] judges the results,
     * so a same-title cover does not stand in for the recording.
     */
    private suspend fun searchCatalogue(song: Song): Song? {
        if (song.title.isBlank()) return null
        val target = TrackMatcher.targetOf(song)
        val candidates = ArrayList<Song>()
        for (query in TrackMatcher.queries(target)) {
            val rows = YtMusicRepository.search(query, SearchFilter.SONGS)
                .getOrNull().orEmpty()
            candidates += rows.filterIsInstance<SearchResult.Track>().map { it.song }
            TrackMatcher.best(candidates, target)?.let { match ->
                return match.copy(
                    thumbnailUrl = match.thumbnailUrl ?: song.thumbnailUrl,
                    albumName = match.albumName ?: song.albumName,
                )
            }
        }
        return null
    }

    /** Dead winners to drop before giving up; each retry re-decides. */
    private const val MAX_VERIFICATION_ATTEMPTS = 8
}
