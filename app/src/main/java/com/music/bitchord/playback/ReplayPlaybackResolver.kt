package com.music.bitchord.playback

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.artwork.ArtworkDimensions
import com.music.bitchord.data.artwork.ArtworkSource
import com.music.bitchord.data.artwork.OnlineArtworkStore
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.isOfflineStarEligible
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.DownloadReconciliation
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.Downloads
import com.music.bitchord.download.MediaTagger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
 *
 * Most Played plays through [resolveQueue] for the same reason: its rows
 * are the same history entries, and queueing them raw handed the player
 * dead files and stale thumbnails. Every winner also carries a
 * cross-resolved thumbnail (sidecar / persisted online / matched copy /
 * video `hqdefault`), so what plays draws the cover the row drew.
 */
object ReplayPlaybackResolver {

    /** What is on the device right now, gathered once per resolution. */
    internal class Pools(
        var downloads: List<Song>,
        var local: List<Song>,
        val cached: List<Song>,
    )

    /**
     * Memoized pool snapshot. Gathering downloads is a MediaStore binder
     * query per file and the cache walk touches every cached key, so a
     * tap must not pay it again: the snapshot is reused while the
     * download registry and local index are unchanged (their flow values
     * are the invalidation signal) and it is younger than the TTL.
     * Winners are still existence-verified per tap, so a file deleted
     * behind the snapshot's back is dropped and re-decided, never played.
     *
     * The fingerprints are the flow values themselves, compared by
     * identity. Both sources publish a brand-new collection on every
     * change — Downloads records by `map + entry` / `map - ids`, the local
     * index by filter/enrich/gate into a fresh list — and neither mutates
     * a published instance in place, so identity is an exact revision
     * check: any change invalidates, and an equal-content republication
     * merely regathers, which is the safe direction. The hashCode
     * fingerprint this replaces walked every download record and every
     * local song (data-class hash over all fields) on every tap, and
     * could in principle collide into a false-fresh snapshot; identity is
     * O(1) and cannot.
     */
    private class PoolSnapshot(
        val pools: Pools,
        val downloadsFingerprint: Map<String, String>,
        val localFingerprint: List<Song>,
        val offline: Boolean,
        val gatheredAtMs: Long,
        /** Downloads + local, offline-star eligible: [fastStart]'s input, built once. */
        val permanentEligible: List<Song>,
    )

    @Volatile
    private var poolSnapshot: PoolSnapshot? = null

    private fun freshSnapshot(): PoolSnapshot? {
        val snapshot = poolSnapshot ?: return null
        val fresh = snapshot.offline == AppSettings.isOffline &&
            snapshot.downloadsFingerprint === Downloads.saved.value &&
            snapshot.localFingerprint ===
                LocalMediaRepository.allLocalSongsFlow.value &&
            System.currentTimeMillis() - snapshot.gatheredAtMs < POOL_SNAPSHOT_TTL_MS
        return snapshot.takeIf { fresh }
    }

    /**
     * A [Pools] over the snapshot's lists, shared rather than copied:
     * resolveOne drops a dead winner by reassigning its Pools vars to a
     * filtered list, never by mutating the list itself, so the snapshot's
     * lists survive a resolution untouched.
     */
    private fun PoolSnapshot.pools(): Pools =
        Pools(pools.downloads, pools.local, pools.cached)

    private suspend fun gatherPools(context: Context): Pools {
        freshSnapshot()?.let { return it.pools() }
        val offline = AppSettings.isOffline
        val pools = coroutineScope {
            val downloadsDeferred = async(Dispatchers.IO) {
                runCatching { Downloads.getDownloadedSongs(context) }
                    .getOrDefault(emptyList())
            }
            val localDeferred = async(Dispatchers.IO) {
                if (
                    LocalMediaRepository.hasStoragePermission(context) ||
                    LocalMediaRepository.hasCustomFolders()
                ) {
                    runCatching { LocalMediaRepository.getLocalMusic(context) }
                        .getOrDefault(emptyList())
                } else {
                    // The in-memory index may still hold rows a folder scan
                    // left; they are verified before anything plays.
                    LocalMediaRepository.allLocalSongsFlow.value
                }
            }
            // Online the cached pool never decides anything (the stream
            // serves the same bytes), so its walk is skipped entirely.
            val cached = if (offline) {
                runCatching { AudioCache.cachedSongs().map { it.song } }
                    .getOrDefault(emptyList())
            } else {
                emptyList()
            }
            Pools(downloadsDeferred.await(), localDeferred.await(), cached)
        }
        poolSnapshot = PoolSnapshot(
            pools = Pools(pools.downloads, pools.local, pools.cached),
            downloadsFingerprint = Downloads.saved.value,
            localFingerprint = LocalMediaRepository.allLocalSongsFlow.value,
            offline = offline,
            gatheredAtMs = System.currentTimeMillis(),
            permanentEligible = (pools.downloads + pools.local)
                .filter { it.isOfflineStarEligible() },
        )
        return pools
    }

    /**
     * The song to play for a tapped Replay entry, or null when offline and
     * no copy exists on the device (or the online catalogue search found
     * no match). Runs its disk and network work off the main thread.
     */
    suspend fun resolve(context: Context, song: Song): Song? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        fastStart(song)?.let { return@withContext it }
        resolveOne(appContext, song, gatherPools(appContext), allowSearch = true)
    }

    /**
     * Catalogue-id entry, online, no exact device copy in the snapshot:
     * stream now, no pool scan, title scoring or artwork enrich in front
     * of playback — the Home tap path. Null means full resolution.
     */
    private fun fastStart(song: Song): Song? {
        val snapshot = freshSnapshot()
        return ReplaySourceResolution.fastStream(
            song = song,
            isOffline = AppSettings.isOffline,
            // Precomputed at gather time: concatenating and filtering the
            // whole device library here allocated two library-sized lists
            // on every tap. fastStream's own eligibility filter over this
            // list is idempotent.
            permanentSnapshot = snapshot?.permanentEligible,
        )
    }

    /**
     * One gathering of the device pools shared by a selected-entry
     * resolution and the background resolution of the rest of its
     * queue, so a Most Played tap pays the downloads/local scan once
     * while still starting playback on the selected entry alone.
     */
    class Session internal constructor(private val appContext: Context) {
        private var gathered: Pools? = null

        /** Pools, gathered (or snapshot-reused) on first real need. */
        internal suspend fun pools(): Pools =
            gathered ?: gatherPools(appContext).also { gathered = it }
    }

    /**
     * Opens instantly: no pool scan in front of the selected entry. The
     * pools gather lazily for the background queue (or immediately when
     * the selected entry itself needs them: offline / device file).
     */
    fun openSession(context: Context): Session = Session(context.applicationContext)

    /** The tapped entry, full treatment including a catalogue search. */
    suspend fun resolveSelected(
        context: Context,
        session: Session,
        song: Song,
    ): Song? = withContext(Dispatchers.IO) {
        fastStart(song)?.let { return@withContext it }
        resolveOne(context.applicationContext, song, session.pools(), allowSearch = true)
    }

    /**
     * The remaining queue entries against [session], order preserved:
     * offline entries with no device copy drop out, online device-file
     * entries that would need a search keep their place unresolved
     * (the service re-resolves queued dead files when their turn
     * comes) — the same semantics as [resolveQueue].
     */
    suspend fun resolveEntries(
        context: Context,
        session: Session,
        songs: List<Song>,
    ): List<Song> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val pools = session.pools()
        // Let the selected track buffer first, then resolve the rest in
        // chunks with breathing room — 99 decide/enrich passes at once
        // competed with the stream resolve that "load নিয়ে চলে" felt like.
        if (songs.isNotEmpty()) delay(BACKGROUND_QUEUE_DELAY_MS)
        val resolved = ArrayList<Song>(songs.size)
        for ((index, song) in songs.withIndex()) {
            if (index > 0 && index % BACKGROUND_QUEUE_CHUNK == 0) {
                delay(BACKGROUND_QUEUE_CHUNK_DELAY_MS)
            }
            val winner = resolveOne(appContext, song, pools, allowSearch = false)
            when {
                winner != null -> resolved += winner
                AppSettings.isOffline -> Unit
                else -> resolved += enrich(appContext, song, song, pools)
            }
        }
        resolved
    }

    /**
     * A whole history queue (Most Played) resolved entry by entry against
     * one gathering of the device pools, order preserved. The selected
     * entry gets the full treatment including a catalogue search; the
     * rest resolve against the pools (a device-file entry that would need
     * a search keeps its place unresolved rather than delaying playback
     * behind a hundred searches — the service re-resolves queued dead
     * files when their turn comes). Offline, entries with no copy on the
     * device drop out. Null when the selected entry itself cannot play.
     */
    suspend fun resolveQueue(
        context: Context,
        songs: List<Song>,
        selectedIndex: Int,
    ): Pair<List<Song>, Int>? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (songs.isEmpty() || selectedIndex !in songs.indices) return@withContext null
        val pools = gatherPools(appContext)
        val resolved = ArrayList<Song>(songs.size)
        var resolvedIndex = -1
        for ((index, song) in songs.withIndex()) {
            val winner = resolveOne(
                appContext, song, pools,
                allowSearch = index == selectedIndex,
            )
            when {
                winner != null -> {
                    if (index == selectedIndex) resolvedIndex = resolved.size
                    resolved += winner
                }
                index == selectedIndex -> return@withContext null
                // Unavailable offline: dropped, order of the rest kept.
                AppSettings.isOffline -> Unit
                // Online but unresolved without a search: keep its place.
                else -> resolved += enrich(appContext, song, song, pools)
            }
        }
        if (resolvedIndex < 0) null else resolved to resolvedIndex
    }

    private suspend fun resolveOne(
        context: Context,
        song: Song,
        pools: Pools,
        allowSearch: Boolean,
    ): Song? {
        val isOffline = AppSettings.isOffline
        // A winner from the local index is verified before it plays: the
        // index can outlive its files, and verifying every row up front
        // would be a binder round trip per song on the device. A dead
        // winner is dropped (and its download record forgotten) and the
        // decision is taken again without it.
        repeat(MAX_VERIFICATION_ATTEMPTS) {
            when (val decision = ReplaySourceResolution.decide(
                song = song,
                isOffline = isOffline,
                downloads = pools.downloads,
                local = pools.local,
                cached = pools.cached,
            )) {
                is ReplayResolution.PlayOnDevice -> {
                    if (fileExists(context, decision.song)) {
                        return enrich(context, song, decision.song, pools)
                    }
                    // Only positive evidence of absence forgets the
                    // record; an unreadable file (permission) keeps it.
                    decision.song.localUri?.let { localUri ->
                        val gone = when {
                            localUri.startsWith("/") -> !File(localUri).exists()
                            else -> DownloadStore.presence(
                                context, Uri.parse(localUri),
                            ) == DownloadReconciliation.Presence.GONE
                        }
                        if (gone) Downloads.forgetUri(localUri)
                    }
                    pools.downloads = pools.downloads - decision.song
                    pools.local = pools.local - decision.song
                }
                is ReplayResolution.PlayCached ->
                    return enrich(context, song, decision.song, pools)
                is ReplayResolution.Stream -> {
                    forgetDeadDownloadRecord(context, song)
                    return enrich(context, song, decision.song, pools)
                }
                is ReplayResolution.SearchCatalogue -> {
                    if (!allowSearch) return null
                    forgetDeadDownloadRecord(context, song)
                    val found = searchCatalogue(song) ?: return null
                    return enrich(context, song, found, pools)
                }
                ReplayResolution.UnavailableOffline -> return null
            }
        }
        return null
    }

    /**
     * Carry the cross-resolved cover on the winner: the saved sidecar,
     * the persisted online cover, a matched cached copy's thumbnail, or
     * the catalogue video's `hqdefault` — validated, so a stale file or
     * dead URL the entry stored does not ride into the player. The
     * winner's own local fields (the matched file) are untouched.
     */
    private fun enrich(context: Context, entry: Song, winner: Song, pools: Pools): Song {
        val offline = AppSettings.isOffline
        fun usableArt(art: String?): String? = art?.takeIf {
            ArtworkDimensions.validate(context, it, ArtworkSource.MATCHED_COPY, offline)
                .isUsable
        }
        val sidecar = MediaTagger.sidecarFor(context, winner.thumbnailUrl, winner.videoId)
            ?: MediaTagger.sidecarFor(context, entry.thumbnailUrl, entry.videoId)
        val cachedOnline = OnlineArtworkStore.cachedTrackArt(context, winner)
            ?: OnlineArtworkStore.cachedTrackArt(context, entry)
        val cachedMatchArt = usableArt(
            (ReplaySourceResolution.exactMatch(entry, pools.cached)
                ?: ReplaySourceResolution.titleMatch(entry, pools.cached))
                ?.thumbnailUrl,
        )
        val winnerForArt = winner.copy(
            thumbnailUrl = usableArt(winner.thumbnailUrl) ?: cachedMatchArt,
        )
        val entryForArt = entry.copy(thumbnailUrl = usableArt(entry.thumbnailUrl))
        val thumbnail = ReplaySourceResolution.crossResolvedThumbnail(
            entry = entryForArt,
            winner = winnerForArt,
            sidecar = sidecar,
            cachedOnline = cachedOnline,
            isOffline = offline,
        )
        return if (thumbnail != null && thumbnail != winner.thumbnailUrl) {
            winner.copy(thumbnailUrl = thumbnail)
        } else {
            winner
        }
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
                val gone = when {
                    candidate.startsWith("/") -> !File(candidate).exists()
                    else -> DownloadStore.presence(
                        context, Uri.parse(candidate),
                    ) == DownloadReconciliation.Presence.GONE
                }
                if (gone) Downloads.forgetUri(candidate)
            }
    }

    /**
     * Find the catalogue row for a track whose entry only names a deleted
     * device file, by title + artist. [TrackMatcher] judges the results,
     * so a same-title cover does not stand in for the recording. The
     * match's own thumbnail wins; the entry's only fills a blank.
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
                    thumbnailUrl = match.thumbnailUrl?.takeIf { it.isNotBlank() }
                        ?: song.thumbnailUrl,
                    albumName = match.albumName ?: song.albumName,
                )
            }
        }
        return null
    }

    /** Dead winners to drop before giving up; each retry re-decides. */
    private const val MAX_VERIFICATION_ATTEMPTS = 8

    private const val POOL_SNAPSHOT_TTL_MS = 90_000L
    private const val BACKGROUND_QUEUE_DELAY_MS = 1_200L
    private const val BACKGROUND_QUEUE_CHUNK = 12
    private const val BACKGROUND_QUEUE_CHUNK_DELAY_MS = 60L
}
