package com.music.bitchord.data.stats

import android.content.Context
import android.util.Log
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.MostPlayedPeriod
import com.music.bitchord.data.model.MostPlayedSong
import com.music.bitchord.download.Downloads
import com.music.bitchord.download.MediaTagger
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.ReplaySourceResolution
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.artwork.ArtworkCandidate
import com.music.bitchord.data.artwork.ArtworkDimensions
import com.music.bitchord.data.artwork.ArtworkSource
import com.music.bitchord.data.artwork.OnlineArtworkStore
import com.music.bitchord.data.artwork.artworkNeedsUpgrade
import com.music.bitchord.data.artwork.chooseArtworkCandidate
import com.music.bitchord.data.artwork.isThumbArtUrl
import com.music.bitchord.data.artwork.videoIdArtworkUrl
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.ui.components.isAlbumArtUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What this device has listened to, kept on this device.
 *
 * ## Aggregates, not an event log
 *
 * The obvious shape for listening history is a row per play, summed up when
 * something asks. It is also the shape that grows without bound on a phone
 * nobody is going to garbage-collect: a year of ordinary listening is tens of
 * thousands of rows, and every one of them is carried around so that a page
 * almost nobody opens can add them up once.
 *
 * So the addition happens on the way in. A track's total is a counter that goes
 * up while it plays, and reading the Replay is a merge of a handful of already
 * finished sums rather than a pass over history. The cost of that is what any
 * aggregate costs: the raw plays are gone, so a question nobody thought of in
 * advance cannot be answered later. Every question Replay asks is here.
 *
 * ## One file per month
 *
 * Buckets are calendar months in the device's own time zone, one JSON file
 * each. That is what makes "this year" and "all time" the same operation on
 * different numbers of files, and it means the only bucket held in memory is
 * the one being written to — the rest are read, merged and released.
 *
 * A month is also the granularity below which nothing on the Replay page asks a
 * question. Days are still counted, as a total per day inside the bucket, which
 * is enough for "your biggest day" without a file per day to get there.
 *
 * ## Nothing leaves the device
 *
 * There is no upload, no account and no id. [Backup] can write the whole thing
 * out as JSON because the user asked it to, and that is the only way any of this
 * goes anywhere.
 */
object ListeningStats {

    private lateinit var directory: File

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * The month being written to, held open between samples.
     *
     * Guarded by its own lock rather than made thread-safe piecewise: a sample
     * touches four maps and two arrays and has to leave them agreeing with each
     * other, and the writer is one coroutine ticking every few seconds, so
     * there is nothing here for finer locking to win.
     */
    private var open: OpenBucket? = null

    private val lock = Any()

    /** Set when [open] has changes not yet on disk. */
    private var dirty = false

    /**
     * Where every write to this folder happens.
     *
     * Its own scope rather than the caller's, because the caller is the
     * playback service and its scope is the main thread. [writeLock] serialises
     * them so a flush and a month rollover cannot be halfway into the same file
     * at once.
     */
    private val writer = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
            if (error !is CancellationException) {
                Log.w(TAG, "listening stats writer job failed", error)
            }
        },
    )
    private val writeLock = Mutex()

    /**
     * Bumped by every completed write and every import, so [summary] can tell
     * whether the answer it already has is still the answer.
     */
    @Volatile
    private var version = 0L

    /**
     * The last summary handed out per period, and what it was
     * computed from. Per-period: a single-entry cache thrashed
     * between THIS_YEAR (Library cards) and ALL_TIME (Most Played),
     * so opening Library recomputed the year merge + art pass even
     * though prewarm had just done it. Invalidated by [version]
     * (new playback records / import), artist facts, day and art
     * revision — not by tab opens.
     */
    private val cachedByPeriod = mutableMapOf<ReplayPeriod, Cached>()

    private class Cached(
        val period: ReplayPeriod,
        val version: Long,
        val facts: Int,
        val day: LocalDate,
        val artRevision: Int,
        /** False when computed for Most Played only, without album art. */
        val includeAlbumArt: Boolean,
        val summary: ReplaySummary,
    )

    /** The bucket write currently in flight, guarded by [lock]. */
    private var inFlightWrite: Job? = null

    /** Serialises recompute-and-publish so flows never regress out of order. */
    private val publishMutex = Mutex()

    /** The coalesced qualified-play recompute, guarded by [lock]. */
    private var publishJob: Job? = null

    private val _summaryFlow = MutableStateFlow<ReplaySummary?>(null)
    val summaryFlow: StateFlow<ReplaySummary?> = _summaryFlow.asStateFlow()

    private val _mostPlayedFlow = MutableStateFlow<List<MostPlayedSong>>(emptyList())
    val mostPlayedFlow: StateFlow<List<MostPlayedSong>> = _mostPlayedFlow.asStateFlow()

    /**
     * Last-known Library snapshot (stale-while-revalidate): rendered
     * on the first Library frame, replaced silently by the fresh
     * aggregation. Null until the snapshot file has been read (or
     * found absent/discarded — see [snapshotReady]).
     */
    private val _snapshotFlow = MutableStateFlow<LibrarySnapshot?>(null)
    val snapshotFlow: StateFlow<LibrarySnapshot?> = _snapshotFlow.asStateFlow()

    /** True once the snapshot read has settled (present or absent). */
    private val _snapshotReady = MutableStateFlow(false)
    val snapshotReady: StateFlow<Boolean> = _snapshotReady.asStateFlow()

    /**
     * Whether [mostPlayedFlow] is known yet. The list alone cannot
     * distinguish "still loading" from "genuinely empty", which is
     * how Library rendered a fully-formed "0 songs" card before
     * populating. False only until the snapshot or the first fresh
     * computation lands.
     */
    private val _mostPlayedLoaded = MutableStateFlow(false)
    val mostPlayedLoaded: StateFlow<Boolean> = _mostPlayedLoaded.asStateFlow()

    /** Most Played rows per period chip; the card reads [mostPlayedFlow]. */
    private val _mostPlayedByPeriod =
        MutableStateFlow<Map<MostPlayedPeriod, List<MostPlayedSong>>>(emptyMap())
    val mostPlayedByPeriod: StateFlow<Map<MostPlayedPeriod, List<MostPlayedSong>>> =
        _mostPlayedByPeriod.asStateFlow()

    /** Periods whose rows are known (snapshot seeds ALL_TIME only). */
    private val _mostPlayedPeriodsLoaded =
        MutableStateFlow<Set<MostPlayedPeriod>>(emptySet())
    val mostPlayedPeriodsLoaded: StateFlow<Set<MostPlayedPeriod>> =
        _mostPlayedPeriodsLoaded.asStateFlow()

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
        directory = File(context.filesDir, DIRECTORY)
        // Opening a month means reading and parsing it, and the first thing to
        // ask for one is the playback sampler — on the main thread, a few
        // seconds into the first track. Done here instead, it has happened long
        // before anything is playing.
        writer.launch {
          try {
            // Snapshot first: it is one small JSON read and seeds the
            // Library head before the expensive aggregation runs.
            loadSnapshot()
            synchronized(lock) { bucketFor(YearMonth.now()) }
            runCatching { publishStats() }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            Log.w(TAG, "listening stats init failed", error)
          }
        }
    }

    /**
     * The art worth persisting into history for [song], or null. A
     * `file://` is verified — exists and decodes — instead of trusted: a
     * deleted download's sidecar persisted unchecked is a blank tile
     * forever. The 128px thumbnail cache is never persisted; its
     * full-size sibling is, and when only the thumbnail exists nothing is
     * stored, so summary resolution re-extracts or fetches online rather
     * than enshrining a blur. Remote art is stored at row rendition.
     */
    private fun sanitizePermanentArt(song: Song): String? {
        val art = song.thumbnailUrl?.takeIf { it.isNotBlank() } ?: return null
        // Folder-grouped albumart is never a track's cover and is never
        // persisted into listening history.
        if (isAlbumArtUri(art)) return null
        if (art.startsWith("http://") || art.startsWith("https://")) {
            return art.artworkAt(ROW_ART_PX) ?: art
        }
        if (art.startsWith("local_art://")) return art
        if (isThumbArtUrl(art)) {
            // local_art_thumb/<hash>.jpg -> local_art_full/<hash>.jpg
            val full = art.replace("local_art_thumb", "local_art_full")
            val file = File(full.removePrefix("file://"))
            return if (ArtworkDimensions.longSideOfFile(file) != null) full else null
        }
        if (art.contains("/cache/") || art.contains("cacheDir")) {
            if (::appContext.isInitialized) {
                val key = song.localUri ?: song.localPath ?: song.videoId
                return LocalMediaRepository.getCachedLocalArtUri(appContext, key)
                    ?.takeUnless { isThumbArtUrl(it) }
            }
            return null
        }
        // A concrete image file (sidecar / extracted cache / online-art),
        // only while it actually exists and decodes.
        if (art.startsWith("file://") || art.startsWith("/")) {
            val file = File(art.removePrefix("file://"))
            return if (ArtworkDimensions.longSideOfFile(file) != null) art else null
        }
        return null
    }

    /**
     * Whether [newArt] should replace [oldArt] in history, measured
     * rather than ranked by scheme alone: a stale or undecodable file is
     * worth nothing, a 128px thumbnail is small, and a larger measured
     * cover beats a smaller one of the same kind.
     */
    private fun isBetterArt(newArt: String, oldArt: String?): Boolean {
        if (isAlbumArtUri(newArt) || isThumbArtUrl(newArt)) return false
        val context = if (::appContext.isInitialized) appContext else null
        val candidate = ArtworkDimensions.validate(context, newArt, ArtworkSource.MATCHED_COPY)
        if (!candidate.isUsable && !newArt.startsWith("local_art://")) return false
        if (oldArt.isNullOrBlank() || isAlbumArtUri(oldArt)) return true
        val current = ArtworkDimensions.validate(context, oldArt, ArtworkSource.MATCHED_COPY)
        if (!current.isUsable && !oldArt.startsWith("local_art://")) return true
        if (current.isSmall && !candidate.isSmall) return true
        val newSide = candidate.effectiveLongSidePx ?: 0
        val oldSide = current.effectiveLongSidePx ?: 0
        if (newSide > oldSide && newSide > 0) return true
        return artworkRank(newArt) > artworkRank(oldArt)
    }

    /**
     * An online cover landed for a top song/album: drop the cached summary
     * and refresh the flows, debounced so a batch of fetches recomputes
     * once. The recompute reads the persisted online-art file, so it does
     * not re-trigger the fetch that just finished.
     */
    private val artRefreshScheduled = AtomicBoolean(false)

    private fun scheduleArtRefresh() {
        synchronized(lock) { cachedByPeriod.clear() }
        if (!artRefreshScheduled.compareAndSet(false, true)) return
        writer.launch {
            delay(1_500L)
            artRefreshScheduled.set(false)
            runCatching { publishStats() }
        }
    }

    /**
     * Cover art for the top rows, resolved against the device as it is
     * now through the shared candidate chain
     * ([com.music.bitchord.data.artwork.orderArtworkCandidates]): custom
     * cover, saved sidecar, embedded full art from a matched
     * Downloads/Local copy, the persisted online cover, that copy's
     * thumbnail, the catalogue video's `hqdefault`, a fresh online
     * title+artist fetch, a small embedded/sidecar interim, and only then
     * the entry's own http thumbnail. Every candidate is validated —
     * exists, decodes, measured — so a stale `file://`, a dead/tiny http
     * thumbnail, a 128px thumb and a `local_art://` attempt for a file
     * with no picture are treated as missing/small and the chain advances
     * instead of stopping on a blank or a blur.
     *
     * The candidate set is the union of what the surfaces show: Most
     * Played's top [MOST_PLAYED_LIMIT] by plays and Replay's top 50 by
     * time — resolving only by time left Most Played rows past the cut
     * with whatever stale art history held. Fixing it here, at summary
     * level, fixes the chart rows, stories, poster and cards at once,
     * since they all read the same summary. When what draws still needs
     * an upgrade (nothing, small, video frame, entry thumbnail) the
     * online fetch is requested; when it lands the summary recomputes.
     */
    private suspend fun resolveTopSongsArt(context: Context, trackEntries: Collection<TrackEntry>) {
        val byPlays = trackEntries.sortedWith(
            compareByDescending<TrackEntry> { it.plays }
                .thenByDescending { it.ms }
                .thenByDescending { it.last },
        ).take(MOST_PLAYED_LIMIT)
        val byTime = trackEntries.sortedByDescending { it.ms }.take(50)
        val candidates = (byPlays + byTime).distinctBy { it.id }
        if (candidates.isEmpty()) return
        val offline = AppSettings.isOffline
        val localSongs = LocalMediaRepository.allLocalSongsFlow.value
        // Gathered once, and only when an entry actually needs a match —
        // the downloads read verifies files on disk.
        var downloads: List<Song>? = null
        var cached: List<Song>? = null
        suspend fun downloadPool(): List<Song> =
            downloads ?: runCatching { Downloads.getDownloadedSongs(context) }
                .getOrDefault(emptyList()).also { downloads = it }
        suspend fun cachedPool(): List<Song> =
            cached ?: runCatching { AudioCache.cachedSongs().map { it.song } }
                .getOrDefault(emptyList()).also { cached = it }

        for (entry in candidates) {
            val entrySong = Song(
                videoId = entry.id,
                title = entry.title,
                artist = entry.artist,
                thumbnailUrl = entry.art,
                albumName = entry.album,
            )
            val custom = com.music.bitchord.data.SongEditStore.edits.value[entry.id]
                ?.coverPath?.let { "file://$it" }
            val sidecar = MediaTagger.sidecarFor(context, entry.art, entry.id)
            val sidecarCandidate = ArtworkDimensions.validate(
                context, sidecar, ArtworkSource.SIDECAR, offline,
            )
            // A good sidecar (or the listener's own cover, while its file
            // exists) is the end of the chain; no pool read, no
            // extraction, no fetch.
            val customCandidate = ArtworkDimensions.validate(
                context, custom, ArtworkSource.CUSTOM, offline,
            )
            if (customCandidate.isUsable ||
                (sidecarCandidate.isUsable && !sidecarCandidate.isSmall)
            ) {
                entry.art = if (customCandidate.isUsable) custom else sidecar
                continue
            }
            val cachedOnline = OnlineArtworkStore.cachedTrackArt(context, entrySong)

            val permanent = downloadPool() + localSongs
            val matched = ReplaySourceResolution.exactMatch(entrySong, permanent)
                ?: ReplaySourceResolution.titleMatch(entrySong, permanent)
            val matchedSidecar = matched?.let {
                MediaTagger.sidecarFor(context, it.thumbnailUrl, it.videoId)
            }
            // Embedded full art: the extracted cache when it holds the
            // full picture, else extraction from the matched copy (or the
            // entry's own device file). A thumbnail-only cache result is
            // classified small by its URL, so it draws as the interim
            // while the online upgrade is fetched below.
            val embedded = matched?.let { copy ->
                val key = copy.localUri ?: copy.localPath ?: copy.videoId
                LocalMediaRepository.getCachedLocalArtUri(context, key)
                    ?: copy.localUri?.let {
                        LocalMediaRepository.extractAndCacheLocalArt(context, it, key)
                    }
            } ?: entry.id.takeIf { ReplaySourceResolution.isDeviceFileId(it) }?.let { deviceId ->
                LocalMediaRepository.getCachedLocalArtUri(context, deviceId)
                    ?: LocalMediaRepository.extractAndCacheLocalArt(context, deviceId, deviceId)
            }
            val cachedMatch = if (matched == null) {
                ReplaySourceResolution.exactMatch(entrySong, cachedPool())
                    ?: ReplaySourceResolution.titleMatch(entrySong, cachedPool())
            } else {
                null
            }
            val matchedArt = matched?.thumbnailUrl ?: cachedMatch?.thumbnailUrl

            val chosen = chooseArtworkCandidate(
                listOf(
                    customCandidate,
                    sidecarCandidate,
                    ArtworkDimensions.validate(
                        context, matchedSidecar, ArtworkSource.SIDECAR, offline,
                    ),
                    ArtworkDimensions.validate(
                        context, embedded, ArtworkSource.EMBEDDED, offline,
                    ),
                    ArtworkDimensions.validate(
                        context, cachedOnline, ArtworkSource.CACHED_ONLINE, offline,
                    ),
                    ArtworkDimensions.validate(
                        context, matchedArt, ArtworkSource.MATCHED_COPY, offline,
                    ),
                    ArtworkDimensions.validate(
                        context, videoIdArtworkUrl(entry.id), ArtworkSource.VIDEO_ID, offline,
                    ),
                    ArtworkDimensions.validate(
                        context,
                        entry.art?.takeIf {
                            it.startsWith("http://") || it.startsWith("https://")
                        }?.let { it.artworkAt(ROW_ART_PX) ?: it },
                        ArtworkSource.ENTRY_HTTP,
                        offline,
                    ),
                    // A verified on-device file stored as the entry art
                    // (online-art / extracted full) still draws when the
                    // chain above found nothing better.
                    ArtworkDimensions.validate(
                        context,
                        entry.art?.takeIf {
                            it.startsWith("file://") || it.startsWith("/")
                        },
                        ArtworkSource.MATCHED_COPY,
                        offline,
                    ),
                ),
            )
            entry.art = chosen?.url

            // Nothing good on device: fetch the original cover online by
            // title + artist (or by catalogue video id when the credit
            // cannot key a search). When it lands the summary recomputes
            // and this row draws it — and keeps drawing it offline.
            if (!offline && artworkNeedsUpgrade(chosen)) {
                val localKey = matched?.localUri ?: matched?.localPath
                    ?: entry.id.takeIf { ReplaySourceResolution.isDeviceFileId(it) }
                OnlineArtworkStore.requestTrackArt(context, entrySong, localKey) {
                    scheduleArtRefresh()
                }
            }
        }
    }

    /**
     * Album counterpart of [resolveTopSongsArt]: a top album's cover is
     * cross-resolved from everything the device holds for that release —
     * the downloaded collection's saved sidecar, member tracks' sidecars
     * and stored art, the persisted online album cover — through the same
     * candidate chain, instead of trusting the first-play thumbnail. A
     * stale, small, thumb-only or offline-http album art triggers the
     * online album fetch (album title + artist) while the best interim
     * keeps drawing.
     */
    private fun resolveTopAlbumsArt(
        context: Context,
        albumEntries: Collection<NameEntry>,
        trackEntries: Collection<TrackEntry> = emptyList(),
    ) {
        val candidates = albumEntries.sortedByDescending { it.ms }.take(50)
        if (candidates.isEmpty()) return
        val offline = AppSettings.isOffline
        // Downloaded collections by folded title, for the collection
        // sidecar saved when the album was downloaded.
        val collections = runCatching { Downloads.collections.value.values }
            .getOrDefault(emptyList())
        for (entry in candidates) {
            val artist = entry.sub.orEmpty()
            val cachedOnline = OnlineArtworkStore.cachedAlbumArt(context, entry.name, artist)
            val collection = collections.firstOrNull {
                !it.playlist && it.title.equals(entry.name, ignoreCase = true)
            }
            val collectionSidecar = MediaTagger.sidecarFor(
                context, collection?.thumbnailUrl ?: entry.art, collection?.id,
            )
            // Member tracks of this album, best first: their sidecars and
            // stored art are this release's sleeve.
            val members = trackEntries.filter { track ->
                track.album?.equals(entry.name, ignoreCase = true) == true &&
                    (artist.isBlank() ||
                        OnlineArtworkStore.primaryArtistKey(track.artist) ==
                        OnlineArtworkStore.primaryArtistKey(artist))
            }.sortedByDescending { it.ms }.take(5)
            val memberCandidates = members.flatMap { member ->
                listOf(
                    ArtworkDimensions.validate(
                        context,
                        MediaTagger.sidecarFor(context, member.art, member.id),
                        ArtworkSource.SIDECAR,
                        offline,
                    ),
                    ArtworkDimensions.validate(
                        context, member.art, ArtworkSource.MATCHED_COPY, offline,
                    ),
                )
            }
            val chosen = chooseArtworkCandidate(
                listOf(
                    ArtworkDimensions.validate(
                        context, collectionSidecar, ArtworkSource.SIDECAR, offline,
                    ),
                    ArtworkDimensions.validate(
                        context, cachedOnline, ArtworkSource.CACHED_ONLINE, offline,
                    ),
                ) + memberCandidates + listOf(
                    ArtworkDimensions.validate(
                        context,
                        entry.art?.takeIf {
                            it.startsWith("http://") || it.startsWith("https://")
                        }?.let { it.artworkAt(ROW_ART_PX) ?: it },
                        ArtworkSource.ENTRY_HTTP,
                        offline,
                    ),
                    ArtworkDimensions.validate(
                        context,
                        entry.art?.takeIf {
                            it.startsWith("file://") || it.startsWith("/")
                        },
                        ArtworkSource.MATCHED_COPY,
                        offline,
                    ),
                ),
            )
            entry.art = chosen?.url
            if (!offline && artworkNeedsUpgrade(chosen)) {
                OnlineArtworkStore.requestAlbumArt(context, entry.name, artist) {
                    scheduleArtRefresh()
                }
            }
        }
    }

    private val ready: Boolean get() = this::directory.isInitialized

    fun updateTrackArtwork(key: String, artUri: String) {
        // Matched by track id only, never by title: same-titled tracks by
        // different artists must not inherit each other's cover.
        if (!ready || artUri.isBlank() || key.isBlank() || isAlbumArtUri(artUri)) return
        // The 128px thumbnail is an interim, never history's cover; and a
        // file that is already gone must not replace art that draws.
        if (isThumbArtUrl(artUri)) return
        if ((artUri.startsWith("file://") || artUri.startsWith("/")) &&
            ArtworkDimensions.longSideOfFile(File(artUri.removePrefix("file://"))) == null
        ) {
            return
        }
        synchronized(lock) {
            val bucket = open ?: runCatching { bucketFor(YearMonth.now()) }.getOrNull() ?: return
            var changed = false
            bucket.tracks.values.forEach { track ->
                if (track.id == key) {
                    if (track.art != artUri) {
                        track.art = artUri
                        changed = true
                    }
                }
            }
            if (changed) {
                dirty = true
                version++
                cachedByPeriod.clear()
            }
        }
    }

    // ── Writing ─────────────────────────────────────────────────────────────

    /**
     * Adds [playedMs] of [song] to the current month.
     *
     * [countsAsPlay] separates the two things a listener means by "played". The
     * minutes are what actually came out of the speaker and are added on every
     * sample; a *play* is a whole listen and is counted once, by whoever is
     * watching the track rather than here — see [ListeningRecorder], which
     * qualifies 30 seconds of playback or the full runtime of a shorter track.
     */
    fun record(song: Song, playedMs: Long, countsAsPlay: Boolean) {
        if (!shouldRecordListening(AppSettings.listeningCountingPaused.value)) return
        if (!ready) return
        if (playedMs <= 0 && !countsAsPlay) return
        if (song.videoId.isBlank()) return
        val now = System.currentTimeMillis()
        val at = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        val dayKey = "${at.year}-${"%02d".format(at.monthValue)}-${"%02d".format(at.dayOfMonth)}"
        synchronized(lock) {
            val bucket = bucketFor(YearMonth.from(at))
            val permanentArt = sanitizePermanentArt(song)
            val track = bucket.tracks.getOrPut(song.videoId) {
                TrackEntry(
                    id = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    album = song.albumName,
                    albumId = song.albumId,
                    artistId = song.artistId,
                    art = permanentArt,
                )
            }
            track.ms += playedMs
            track.last = now
            // Filled in as it becomes known: a track queued from search reaches
            // the player with no album, and the lookup that finds one lands
            // while it is already playing. The entry was created without it.
            // Title/artist refresh the same way: a file first heard with a
            // filename title or a placeholder credit must not keep it once
            // a later sample carries the real metadata. Worse metadata
            // never overwrites better (see [betterTrackTitle]).
            track.title = betterTrackTitle(track.title, song.title)
            track.artist = betterTrackArtist(track.artist, song.artist)
            if (track.album == null) track.album = song.albumName
            if (track.albumId == null) track.albumId = song.albumId
            if (track.artistId == null) track.artistId = song.artistId
            if (permanentArt != null && (track.art.isNullOrBlank() || isBetterArt(permanentArt, track.art))) {
                track.art = permanentArt
            }
            if (countsAsPlay) track.plays++

            // Day-level sub-bucket for the track.
            val trackDay = bucket.trackDays.computeIfAbsent(dayKey) { DayStats() }
            trackDay.ms += playedMs
            if (countsAsPlay) trackDay.plays++

            // Also populate per-entity days map so weekRange() can read it.
            track.days.computeIfAbsent(dayKey) { DayStats() }.also { d ->
                d.ms += playedMs
                if (countsAsPlay) d.plays++
            }

            // The lead artist, not the credit as a string. A track billed
            // "Cheema Y & Gur Sidhu" is not a third artist who happens to share
            // both their names, and filing it as one is how a chart lists the
            // same person twice — once solo and again in each collaboration —
            // with their listening split between the rows.
            //
            // The *lead* rather than everyone named, which is the reading the
            // rest of the app already makes: a row's artist id points at
            // whoever its page opens, and crediting a feature the same as a
            // headline act puts a guest verse on a chart of what someone
            // listens to.
            primaryArtist(song.artist)?.let { name ->
                // Asked here rather than in the recorder, because here is where
                // the credit has already been reduced to a person: asking about
                // "Cheema Y & Gur Sidhu" gets a picture of nobody and a genre of
                // nothing.
                ArtistFacts.noticed(name)
                val officialPhoto = com.music.bitchord.data.ArtistAvatarCache.get(name) ?: ArtistFacts.imageFor(name)
                val artist = bucket.artists.getOrPut(name.lowercase(Locale.ROOT)) {
                    NameEntry(name = name, art = officialPhoto ?: permanentArt)
                }
                artist.ms += playedMs
                if (countsAsPlay) artist.plays++
                if (artist.id == null) artist.id = song.artistId
                if (!officialPhoto.isNullOrBlank()) {
                    artist.art = officialPhoto
                } else if (permanentArt != null && isBetterArt(permanentArt, artist.art)) {
                    artist.art = permanentArt
                }

                // Day-level sub-bucket for the artist.
                val artistDay = bucket.artistDays.computeIfAbsent(dayKey) { DayStats() }
                artistDay.ms += playedMs
                if (countsAsPlay) artistDay.plays++

                // Also populate per-entity days map so weekRange() can read it.
                artist.days.computeIfAbsent(dayKey) { DayStats() }.also { d ->
                    d.ms += playedMs
                    if (countsAsPlay) d.plays++
                }
            }

            song.albumName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                // Keyed on album *and* artist: "Greatest Hits" is not one
                // release, and merging every one of them into a single row is
                // how a compilation nobody owns tops the album chart.
                val album = bucket.albums.getOrPut(albumKey(name, song.artist)) {
                    NameEntry(name = name, sub = song.artist, art = permanentArt)
                }
                album.ms += playedMs
                if (countsAsPlay) album.plays++
                if (album.id == null) album.id = song.albumId
                // Better art replaces first-play art: an album first heard
                // as a local file with no cover must not stay coverless
                // (or keep a stale file path) once a real sleeve is known.
                if (permanentArt != null && isBetterArt(permanentArt, album.art)) {
                    album.art = permanentArt
                }
                if (album.sub.isNullOrBlank() && song.artist.isNotBlank()) {
                    album.sub = song.artist
                }

                // Day-level sub-bucket for the album.
                val albumDay = bucket.albumDays.computeIfAbsent(dayKey) { DayStats() }
                albumDay.ms += playedMs
                if (countsAsPlay) albumDay.plays++

                // Also populate per-entity days map so weekRange() can read it.
                album.days.computeIfAbsent(dayKey) { DayStats() }.also { d ->
                    d.ms += playedMs
                    if (countsAsPlay) d.plays++
                }
            }

            bucket.hours[at.hour] += playedMs
            val day = at.dayOfMonth
            bucket.days[day] = (bucket.days[day] ?: 0L) + playedMs
            dirty = true
        }
        if (countsAsPlay) schedulePublish()
    }

    /**
     * Coalesces the qualified-play recompute: the first play schedules a
     * publish a few seconds out, further plays inside the window ride
     * along (the publish reads the latest buckets), so a run of short
     * tracks costs one all-time merge instead of one per song. The list
     * and snapshot still update without another play.
     */
    private fun schedulePublish() {
        synchronized(lock) {
            if (publishJob?.isActive == true) return
            val job = writer.launch {
                delay(PUBLISH_COALESCE_MS)
                runCatching { publishStats() }
            }
            publishJob = job
            job.invokeOnCompletion {
                synchronized(lock) {
                    if (publishJob === job) publishJob = null
                }
            }
        }
    }

    /**
     * Recomputes and publishes every stats flow plus the Library
     * snapshot, serialised so concurrent triggers (qualified play, art
     * refresh, import, remove, reset) cannot publish out of order.
     */
    private suspend fun publishStats() {
        publishMutex.withLock { publishStatsLocked() }
    }

    /** [publishStats] with [publishMutex] already held. */
    private suspend fun publishStatsLocked() {
        val yearSummary = summary(ReplayPeriod.THIS_YEAR)
        val byPeriod = MostPlayedPeriod.entries.associateWith { period ->
            mostPlayedSongs(period = period.toReplayPeriod())
        }
        _summaryFlow.value = yearSummary
        _mostPlayedByPeriod.value = byPeriod
        _mostPlayedFlow.value = byPeriod.getValue(MostPlayedPeriod.ALL_TIME)
        _mostPlayedLoaded.value = true
        _mostPlayedPeriodsLoaded.value = MostPlayedPeriod.entries.toSet()
        // Keep the persisted snapshot current with new playback records
        // (the only invalidation source). It seeds All time only.
        runCatching { saveSnapshot(yearSummary, _mostPlayedFlow.value) }
    }

    /**
     * Writes the open month out, if anything has changed.
     *
     * Called on a cadence rather than on every sample: the numbers are worth
     * losing a few seconds of, and a music player has better uses for its disk
     * than re-serialising a month every time a track ticks over.
     */
    fun flush() {
        pending()?.let { (key, snapshot) -> launchWrite(key, snapshot) }
    }

    /** Starts a bucket write and tracks it so readers can await it. */
    private fun launchWrite(key: String, snapshot: StoredBucket): Job {
        val job = writer.launch { write(key, snapshot) }
        synchronized(lock) { inFlightWrite = job }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (inFlightWrite === job) inFlightWrite = null
            }
        }
        return job
    }

    /**
     * As [flush], for a caller that is about to read back what it wrote.
     * Waits for any write already in flight, not only one started here:
     * [pending] clears the dirty flag before the write lands, so a reader
     * that only joined its own write could read the month file mid-write
     * and merge stale numbers.
     */
    private suspend fun flushAndAwait() {
        pending()?.let { (key, snapshot) -> launchWrite(key, snapshot) }
        while (true) {
            val inFlight = synchronized(lock) { inFlightWrite } ?: return
            inFlight.join()
            // A newer write may have started while this one finished;
            // loop until the folder is quiet.
            if (synchronized(lock) { inFlightWrite } == null) return
        }
    }

    /** The open month as bytes-to-be, or null when nothing has changed. */
    private fun pending(): Pair<String, StoredBucket>? {
        if (!ready) return null
        return synchronized(lock) {
            if (!dirty) return null
            val bucket = open ?: return null
            dirty = false
            bucket.key to bucket.snapshot()
        }
    }

    /**
     * Serialises a month and swaps it into place.
     *
     * Never on the caller's thread. The caller is the playback service's
     * sampler, which runs on the main thread — see its `reportProgress` — so
     * encoding a month of listening and writing it there was a JSON pass and a
     * file write on the UI thread every thirty seconds of playback, growing
     * with the size of the month.
     *
     * Written aside and renamed, so a kill mid-write leaves the previous
     * month rather than a truncated one.
     */
    private suspend fun write(key: String, snapshot: StoredBucket) = writeLock.withLock {
        try {
            directory.mkdirs()
            val file = File(directory, "$key.json")
            val temporary = File(directory, "$key.json.tmp")
            temporary.writeText(json.encodeToString(StoredBucket.serializer(), snapshot))
            if (!temporary.renameTo(file)) {
                // renameTo will not replace on some filesystems; the delete is
                // the only thing standing between that and a .tmp per flush.
                if (file.delete() && temporary.renameTo(file)) Unit else temporary.delete()
            }
            version++
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Could not write listening bucket $key", error)
            // The dirty flag was cleared when this snapshot was taken;
            // restore it so a later flush retries instead of the samples
            // only reaching disk if new playback re-dirties the bucket.
            synchronized(lock) {
                if (open?.key == key) dirty = true
            }
        }
    }

    /** The bucket for [month], loading or creating it and retiring the last one. */
    private fun bucketFor(month: YearMonth): OpenBucket {
        val key = month.toString()
        open?.takeIf { it.key == key }?.let { return it }
        // The month rolled over mid-session. Whatever the last one still held
        // has to reach disk before it is dropped on the floor.
        open?.let { previous ->
            val stale = previous.snapshot()
            launchWrite(previous.key, stale)
        }
        val loaded = read(key) ?: StoredBucket(month = key)
        return OpenBucket.of(key, loaded).also {
            open = it
            prune()
        }
    }

    // ── Reading ─────────────────────────────────────────────────────────────

    /**
     * The Replay for [period], merged off disk.
     *
     * Off the main thread and off the open bucket both: the months it needs are
     * files, and the one being written to is flushed first so that the page
     * agrees with what has just been playing.
     */
    suspend fun summary(
        period: ReplayPeriod,
        includeAlbumArt: Boolean = true,
    ): ReplaySummary = withContext(Dispatchers.IO) {
        flushAndAwait()
        // Captured before the buckets are read and used for the cache
        // entry below: reading the live version at cache-put time could
        // file a summary merged from older files under a newer version.
        val capturedVersion = version
        val today = LocalDate.now()
        val facts = ArtistFacts.revision.value
        // Every input to the merge, so the cache cannot be stale: which months
        // are on disk and what is in them ([version]), what is known about the
        // artists in them, which period was asked for, and — because "this
        // month" and "this year" are relative — what day it is. Opening the
        // Library tab asks for this, so it is asked often and usually for an
        // answer that has not changed.
        val artRevision = OnlineArtworkStore.revision.value
        synchronized(lock) { cachedByPeriod[period] }?.takeIf {
            it.version == capturedVersion && it.facts == facts &&
                it.day == today && it.artRevision == artRevision &&
                // A full summary serves a Most Played-only request, but a
                // light one (no album art) must never serve Replay or the
                // Library cards, which draw album covers.
                (it.includeAlbumArt || !includeAlbumArt)
        }?.let {
            if (includeAlbumArt && period == ReplayPeriod.THIS_YEAR &&
                _summaryFlow.value == null
            ) {
                _summaryFlow.value = it.summary
            }

            return@withContext it.summary
        }

        val merged = MergedBucket()
        when {
            period.needsDayFilter() -> {
                // Week may span two months: read both, filter by day.
                val range = period.range(today)!!
                months().filter { month ->
                    val start = month.atDay(1)
                    val end = month.atEndOfMonth()
                    !(end < range.first || start > range.second)
                }.forEach { month -> read(month.toString())?.let { bucket -> merged.add(bucket, range) } }
            }
            else -> {
                months().filter { period.covers(it, today) }
                    .forEach { month -> read(month.toString())?.let(merged::add) }
            }
        }
        merged.toSummary(period, today, includeAlbumArt).also {
            synchronized(lock) {
                val existing = cachedByPeriod[period]
                // Never replace a full entry with a light one for the
                // same inputs; that would poison album consumers.
                if (existing == null || includeAlbumArt || !existing.includeAlbumArt ||
                    existing.version != capturedVersion
                ) {
                    cachedByPeriod[period] = Cached(
                        period, capturedVersion, facts, today, artRevision,
                        includeAlbumArt, it,
                    )
                }
            }
            // A light (Most Played-only) summary never seeds the
            // Library cards, which draw album covers.
            if (includeAlbumArt && period == ReplayPeriod.THIS_YEAR) {
                _summaryFlow.value = it
            }
        }
    }

    /**
     * The persisted Library chart for [period]: only qualified tracks
     * with at least two plays in that window, ordered by play count,
     * then listening time, then the most recent listen. Album art is
     * skipped — the chart never draws it.
     */
    suspend fun mostPlayedSongs(
        limit: Int = MOST_PLAYED_LIMIT,
        period: ReplayPeriod = ReplayPeriod.ALL_TIME,
    ): List<MostPlayedSong> {
        if (limit <= 0) return emptyList()
        return rankMostPlayed(
            summary(period, includeAlbumArt = false).songs,
            limit,
        )
    }

    /** Every month with a file, oldest first. */
    fun months(): List<YearMonth> {
        if (!ready) return emptyList()
        val files = directory.listFiles() ?: return emptyList()
        return files.mapNotNull { file ->
            file.name.removeSuffix(".json").takeIf { it != file.name }
                ?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
        }.sorted()
    }

    private fun read(key: String): StoredBucket? {
        val file = File(directory, "$key.json")
        if (!file.exists()) return null
        return runCatching { json.decodeFromString(StoredBucket.serializer(), file.readText()) }
            .onFailure { Log.w(TAG, "Discarding unreadable listening bucket $key", it) }
            .getOrNull()
    }

    // ── Housekeeping ────────────────────────────────────────────────────────

    /**
     * Keeps the folder to [KEEP_MONTHS] and each bucket to its entry caps.
     *
     * Both are the same bet: what survives is what was actually listened to.
     * Tracks evict by plays first, then time — Most Played ranks by count,
     * so a short track played twenty times must survive a long track
     * played once. Artists and albums keep time-based eviction, which is
     * how their Replay charts rank.
     */
    private fun prune() {
        val existing = months()
        if (existing.size > KEEP_MONTHS) {
            existing.take(existing.size - KEEP_MONTHS).forEach {
                File(directory, "$it.json").delete()
            }
        }
        val bucket = open ?: return
        bucket.tracks.trimTracksTo(MAX_TRACKS)
        bucket.artists.trimTo(MAX_NAMES) { it.ms }
        bucket.albums.trimTo(MAX_NAMES) { it.ms }
    }

    /**
     * [this] keyed by [key], with anything that lands on the same key added
     * together rather than overwriting.
     *
     * Needed because a key is *recomputed* on load rather than read back from
     * the file — see [NameEntry.key]. Two entries written under different keys
     * by an older build can therefore arrive at the same key now, and the
     * obvious `associateByTo` would silently drop one of their totals.
     */
    private inline fun <T : Any> List<T>.mergedBy(
        into: LinkedHashMap<String, T>,
        key: (T) -> String,
    ): LinkedHashMap<String, T> {
        forEach { entry ->
            val k = key(entry)
            val existing = into[k]
            if (existing == null) {
                into[k] = entry
            } else {
                @Suppress("UNCHECKED_CAST")
                (existing as NameEntry).absorb(entry as NameEntry)
            }
        }
        return into
    }

    private inline fun <K, V> MutableMap<K, V>.trimTo(limit: Int, crossinline weight: (V) -> Long) {
        if (size <= limit) return
        entries.sortedBy { weight(it.value) }
            .take(size - limit)
            .forEach { remove(it.key) }
    }

    // ── Backup ──────────────────────────────────────────────────────────────

    /** Every bucket, for [Backup]. */
    suspend fun exportAll(): List<StoredBucket> {
        if (!ready) return emptyList()
        flushAndAwait()
        return months().mapNotNull { read(it.toString()) }
    }

    /**
     * Restores [buckets] month by month without discarding months the backup
     * does not contain.
     *
     * A month present in the backup replaces its file — two copies of the same
     * month added together would silently double every number, which is why
     * this is a replace and not a merge. But a month that exists only on this
     * device is kept: an import is a restore, and a restore that erased the
     * listening this device already had would be data loss, not a restore.
     *
     * The open month is written first when the backup does not supply it, so a
     * session's plays are not dropped on the floor either.
     */
    fun importAll(buckets: List<StoredBucket>) {
        if (!ready) return
        synchronized(lock) {
            directory.mkdirs()
            val importedKeys = buckets.mapNotNull { bucket ->
                runCatching { YearMonth.parse(bucket.month).toString() }.getOrNull()
            }.toHashSet()

            open?.let { current ->
                if (current.key !in importedKeys) {
                    runCatching {
                        File(directory, "${current.key}.json")
                            .writeText(json.encodeToString(StoredBucket.serializer(), current.snapshot()))
                    }.onFailure { Log.w(TAG, "Could not preserve the open month on import", it) }
                }
            }

            buckets.forEach { bucket ->
                val key = runCatching { YearMonth.parse(bucket.month).toString() }.getOrNull()
                    ?: return@forEach
                runCatching {
                    File(directory, "$key.json")
                        .writeText(json.encodeToString(StoredBucket.serializer(), bucket))
                }.onFailure { Log.w(TAG, "Could not import bucket $key", it) }
            }
            open = null
            dirty = false
            version++
            cachedByPeriod.clear()
        }
        // Imported history replaces what the snapshot described:
        // drop it (and the flows it seeded) and recompute, instead
        // of showing pre-import numbers until something else asks.
        deleteSnapshotFile()
        _snapshotFlow.value = null
        _summaryFlow.value = null
        _mostPlayedFlow.value = emptyList()
        _mostPlayedLoaded.value = false
        _mostPlayedByPeriod.value = emptyMap()
        _mostPlayedPeriodsLoaded.value = emptySet()
        writer.launch { runCatching { publishStats() } }
    }

    /**
     * Removes one recording from Most Played: every bucket entry with
     * the row's exact id, plus every entry that merges into the same
     * recording (same [recordingKey]), across all month files. Artist
     * and album aggregates are left alone — they cover other tracks
     * too and cannot be unpicked reliably. Flows and the snapshot are
     * republished after; all file work is off Main.
     */
    fun removeMostPlayed(song: Song) {
        if (!ready) return
        writer.launch {
            runCatching {
                publishMutex.withLock {
                    flushAndAwait()
                    val openKey = synchronized(lock) {
                        val bucket = open
                        if (bucket != null) {
                            val before = bucket.tracks.size
                            bucket.tracks.entries.removeAll { (_, entry) ->
                                entryMatchesRecording(entry, song)
                            }
                            if (bucket.tracks.size != before) dirty = true
                        }
                        bucket?.key
                    }
                    // Closed months are edited in place under the write
                    // lock; the open month goes through the normal flush
                    // so its in-memory bucket stays the source of truth.
                    writeLock.withLock {
                        months().forEach { month ->
                            val key = month.toString()
                            if (key == openKey) return@forEach
                            val stored = read(key) ?: return@forEach
                            val kept = stored.tracks.filterNot { entry ->
                                entryMatchesRecording(entry, song)
                            }
                            if (kept.size != stored.tracks.size) {
                                val file = File(directory, "$key.json")
                                val temporary = File(directory, "$key.json.tmp")
                                temporary.writeText(
                                    json.encodeToString(
                                        StoredBucket.serializer(),
                                        stored.copy(tracks = kept),
                                    ),
                                )
                                if (!temporary.renameTo(file)) {
                                    if (file.delete() && temporary.renameTo(file)) {
                                        Unit
                                    } else {
                                        temporary.delete()
                                    }
                                }
                            }
                        }
                    }
                    synchronized(lock) {
                        version++
                        cachedByPeriod.clear()
                    }
                    flushAndAwait()
                    publishStatsLocked()
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                Log.w(TAG, "Could not remove Most Played entry", error)
            }
        }
    }

    /**
     * Deletes the whole listening history: every month bucket and the
     * Library snapshot. Flows republish empty; backup export after a
     * reset exports nothing, and an import still restores normally.
     */
    fun resetHistory() {
        if (!ready) return
        writer.launch {
            runCatching {
                publishMutex.withLock {
                    // Let any in-flight write land first so it cannot
                    // resurrect a bucket after the delete.
                    flushAndAwait()
                    writeLock.withLock {
                        months().forEach { month ->
                            File(directory, "$month.json").delete()
                            File(directory, "$month.json.tmp").delete()
                        }
                    }
                    synchronized(lock) {
                        open = null
                        dirty = false
                        version++
                        cachedByPeriod.clear()
                    }
                    deleteSnapshotFile()
                    _snapshotFlow.value = null
                    publishStatsLocked()
                }
            }.onFailure { error ->
                if (error is CancellationException) throw error
                Log.w(TAG, "Could not reset listening history", error)
            }
        }
    }

    // ── Library snapshot (stale-while-revalidate) ───────────────────

    private fun snapshotFile(): File? =
        if (::appContext.isInitialized) {
            File(appContext.filesDir, SNAPSHOT_FILE)
        } else {
            null
        }

    private fun bucketFingerprint(): String {
        if (!ready) return ""
        val files = directory.listFiles().orEmpty()
            .filter { it.name.endsWith(".json") }
        return LibrarySnapshotCodec.fingerprint(
            files.map { Triple(it.name, it.length(), it.lastModified()) },
        )
    }

    /**
     * Reads and validates the persisted snapshot, seeding
     * [snapshotFlow] and [mostPlayedFlow]. Safe to call early (from
     * MainViewModel init, in parallel with the Home snapshot) and
     * repeatedly; a fresh computation already in hand wins.
     */
    fun loadSnapshotAsync(context: Context) {
        if (!::appContext.isInitialized) {
            appContext = context.applicationContext
        }
        if (!ready) {
            directory = File(context.filesDir, DIRECTORY)
        }
        writer.launch { loadSnapshot() }
    }

    private fun loadSnapshot() {
        try {
            val file = snapshotFile() ?: return
            val decoded = LibrarySnapshotCodec.decode(
                runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull(),
            )
            if (decoded == null) {
                if (file.exists()) file.delete()
                return
            }
            val bucketCount = months().size
            val verdict = LibrarySnapshotCodec.validate(
                decoded,
                currentYear = LocalDate.now().year,
                bucketCount = bucketCount,
                currentFingerprint = bucketFingerprint(),
            )
            if (verdict == LibrarySnapshotCodec.Verdict.DISCARD) {
                file.delete()
                return
            }
            val renderable = LibrarySnapshotCodec.forYear(
                decoded, LocalDate.now().year,
            )
            _snapshotFlow.value = renderable
            if (!_mostPlayedLoaded.value) {
                val seeded = renderable.mostPlayed.map { it.toMostPlayedSong() }
                _mostPlayedFlow.value = seeded
                _mostPlayedLoaded.value = true
                // The snapshot is All time only; other periods stay
                // unloaded until the fresh publish lands.
                _mostPlayedByPeriod.value =
                    _mostPlayedByPeriod.value + (MostPlayedPeriod.ALL_TIME to seeded)
                _mostPlayedPeriodsLoaded.value =
                    _mostPlayedPeriodsLoaded.value + MostPlayedPeriod.ALL_TIME
            }
        } finally {
            _snapshotReady.value = true
        }
    }

    /**
     * Persists the Library head snapshot. An empty result only
     * overwrites when there are genuinely no bucket files (new
     * listener); an empty aggregation over existing buckets (read
     * failure) never clobbers a good snapshot.
     */
    private fun saveSnapshot(summary: ReplaySummary, mostPlayed: List<MostPlayedSong>) {
        val file = snapshotFile() ?: return
        if (summary.isEmpty && mostPlayed.isEmpty() && months().isNotEmpty()) return
        val snapshot = LibrarySnapshotCodec.fromSummary(
            summary = summary,
            mostPlayed = mostPlayed,
            year = LocalDate.now().year,
            bucketFingerprint = bucketFingerprint(),
            savedAtMs = System.currentTimeMillis(),
        )
        runCatching {
            val temporary = File(file.parentFile, "$SNAPSHOT_FILE.tmp")
            temporary.writeText(LibrarySnapshotCodec.encode(snapshot))
            if (!temporary.renameTo(file)) {
                if (file.delete() && temporary.renameTo(file)) Unit else temporary.delete()
            }
            _snapshotFlow.value = snapshot
        }.onFailure { Log.w(TAG, "Could not write library snapshot", it) }
    }

    private fun deleteSnapshotFile() {
        runCatching { snapshotFile()?.delete() }
    }

    // ── Shapes ──────────────────────────────────────────────────────────────

    /**
     * The open month, in mutable form.
     *
     * Apart from [StoredBucket] because the stored shape is a schema and this
     * one is a working set: a counter that goes up thousands of times a session
     * wants to be a `var` in a map, and a file format wants to be immutable and
     * boring.
     */
    private class OpenBucket(
        val key: String,
        val tracks: MutableMap<String, TrackEntry>,
        val artists: MutableMap<String, NameEntry>,
        val albums: MutableMap<String, NameEntry>,
        val hours: LongArray,
        val days: MutableMap<Int, Long>,
        /** Per-day sub-buckets for track/artist/album. Key: "YYYY-MM-DD". */
        val trackDays: MutableMap<String, DayStats> = mutableMapOf(),
        val artistDays: MutableMap<String, DayStats> = mutableMapOf(),
        val albumDays: MutableMap<String, DayStats> = mutableMapOf(),
    ) {
        fun snapshot() = StoredBucket(
            month = key,
            tracks = tracks.values.toList(),
            artists = artists.map { (key, entry) -> entry.copy(key = key) },
            albums = albums.map { (key, entry) -> entry.copy(key = key) },
            hours = hours.toList(),
            days = days.toMap(),
            trackDays = trackDays.mapValues { it.value },
            artistDays = artistDays.mapValues { it.value },
            albumDays = albumDays.mapValues { it.value },
        )

        companion object {
            fun of(key: String, stored: StoredBucket) = OpenBucket(
                key = key,
                tracks = stored.tracks.associateByTo(LinkedHashMap()) { it.id },
                // Re-keyed on the lead artist, so entries a previous build
                // filed under a whole credit fold into the person on read
                // instead of sitting beside them forever.
                artists = stored.artists
                    .map { it.copy(name = primaryArtist(it.name) ?: it.name) }
                    .mergedBy(LinkedHashMap()) { it.name.lowercase(Locale.ROOT) },
                albums = stored.albums.mergedBy(LinkedHashMap()) { albumKey(it.name, it.sub.orEmpty()) },
                hours = LongArray(24) { stored.hours.getOrElse(it) { 0L } },
                days = stored.days.toMutableMap(),
                trackDays = stored.trackDays?.toMutableMap() ?: mutableMapOf(),
                artistDays = stored.artistDays?.toMutableMap() ?: mutableMapOf(),
                albumDays = stored.albumDays?.toMutableMap() ?: mutableMapOf(),
            )
        }
    }

    /** Several months added together, on the way to a [ReplaySummary]. */
    private class MergedBucket {
        val tracks = HashMap<String, TrackEntry>()
        val artists = HashMap<String, NameEntry>()
        val albums = HashMap<String, NameEntry>()
        val hours = LongArray(24)
        val days = HashMap<String, Long>()
        /** Per-day sub-buckets for tracks. Key: "YYYY-MM-DD". */
        val trackDays = HashMap<String, DayStats>()
        /** Per-day sub-buckets for artists. Key: "YYYY-MM-DD". */
        val artistDays = HashMap<String, DayStats>()
        /** Per-day sub-buckets for albums. Key: "YYYY-MM-DD". */
        val albumDays = HashMap<String, DayStats>()
        var earliest: String? = null

        fun add(bucket: StoredBucket) {
            bucket.tracks.forEach { entry ->
                tracks.merge(entry.id, entry.copy()) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.artists.forEach { entry ->
                val lead = entry.copy(name = primaryArtist(entry.name) ?: entry.name)
                artists.merge(lead.name.lowercase(Locale.ROOT), lead) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.albums.forEach { entry ->
                val key = albumKey(entry.name, entry.sub.orEmpty())
                albums.merge(key, entry.copy()) { a, b -> a.also { it.absorb(b) } }
            }
            repeat(24) { hours[it] += bucket.hours.getOrElse(it) { 0L } }
            bucket.days.forEach { (day, ms) ->
                val date = "${bucket.month}-%02d".format(day)
                days[date] = (days[date] ?: 0L) + ms
            }
            if (earliest == null || bucket.month < earliest!!) earliest = bucket.month
        }

        /** Add all day-level sub-buckets for weekly queries. */
        fun addDaySubs(bucket: StoredBucket) {
            bucket.trackDays?.forEach { (dateStr, stats) ->
                trackDays.merge(dateStr, stats) { a, b -> DayStats(a.ms + b.ms, a.plays + b.plays) }
            }
            bucket.artistDays?.forEach { (dateStr, stats) ->
                artistDays.merge(dateStr, stats) { a, b -> DayStats(a.ms + b.ms, a.plays + b.plays) }
            }
            bucket.albumDays?.forEach { (dateStr, stats) ->
                albumDays.merge(dateStr, stats) { a, b -> DayStats(a.ms + b.ms, a.plays + b.plays) }
            }
        }

        /** Add only the days that fall within [range], keyed as "YYYY-MM-DD". */
        fun add(bucket: StoredBucket, range: Pair<LocalDate, LocalDate>) {
            // Merge entity-level data (tracks/artists/albums) so weekRange() can read them.
            bucket.tracks.forEach { entry ->
                tracks.merge(entry.id, entry.copy()) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.artists.forEach { entry ->
                val lead = entry.copy(name = primaryArtist(entry.name) ?: entry.name)
                artists.merge(lead.name.lowercase(Locale.ROOT), lead) { a, b -> a.also { it.absorb(b) } }
            }
            bucket.albums.forEach { entry ->
                val key = albumKey(entry.name, entry.sub.orEmpty())
                albums.merge(key, entry.copy()) { a, b -> a.also { it.absorb(b) } }
            }
            // Merge day-level sub-buckets for the flat days map and cross-month totals.
            addDaySubs(bucket)
            bucket.days.forEach { (day, ms) ->
                val candidate = "${bucket.month}-%02d".format(day)
                val date = runCatching { LocalDate.parse(candidate.replace("-", "/")) }.getOrNull()
                    ?: return@forEach
                if (date >= range.first && date <= range.second) {
                    days[candidate] = (days[candidate] ?: 0L) + ms
                }
            }
        }

        suspend fun toSummary(
            period: ReplayPeriod,
            today: LocalDate,
            includeAlbumArt: Boolean = true,
        ): ReplaySummary {
            // Same recording heard under catalogue, download, SAF and path
            // ids is one row with summed plays (persisted buckets are
            // untouched; this merge is read-level only).
            val mergedTracks = mergeSameRecordings(tracks.values.toList())
            if (::appContext.isInitialized) {
                resolveTopSongsArt(appContext, mergedTracks)
                if (includeAlbumArt) {
                    resolveTopAlbumsArt(appContext, albums.values, mergedTracks)
                }
            }
            // For weekly mode, compute per-entity totals from day-level sub-buckets.
            val weekRange = if (period.needsDayFilter()) period.range(today) else null

            val rankedSongs = if (weekRange != null) {
                mergedTracks
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<TrackEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedSong(
                            song = Song(
                                videoId = entry.id,
                                title = entry.title,
                                artist = entry.artist,
                                thumbnailUrl = entry.art,
                                artistId = entry.artistId,
                                albumId = entry.albumId,
                                albumName = entry.album,
                            ),
                            ms = ms,
                            plays = plays,
                            lastPlayedAt = entry.last,
                        )
                    }
            } else {
                mergedTracks
                    .sortedWith(compareByDescending<TrackEntry> { it.ms }.thenByDescending { it.plays })
                    .map {
                        RankedSong(
                            song = Song(
                                videoId = it.id,
                                title = it.title,
                                artist = it.artist,
                                thumbnailUrl = it.art,
                                artistId = it.artistId,
                                albumId = it.albumId,
                                albumName = it.album,
                            ),
                            ms = it.ms,
                            plays = it.plays,
                            lastPlayedAt = it.last,
                        )
                    }
            }

            // The artist's own picture and page where one has been found, and
            // the track's sleeve where one hasn't -- see [ArtistFacts]. Resolved
            // here rather than stored in the bucket because it is a fact about
            // the artist, not about the evening they were played on: written
            // into every month it would freeze at whatever was known the first
            // time they came up, and be missing from every month before that.
            val rankedArtists = if (weekRange != null) {
                artists.values
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<NameEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedEntry(
                            title = entry.name,
                            subtitle = entry.sub,
                            artworkUrl = com.music.bitchord.data.ArtistAvatarCache.get(entry.name) ?: ArtistFacts.imageFor(entry.name) ?: entry.art,
                            browseId = entry.id ?: com.music.bitchord.data.ArtistAvatarCache.getBrowseId(entry.name) ?: ArtistFacts.browseIdFor(entry.name),
                            ms = ms,
                            plays = plays,
                        )
                    }
            } else {
                artists.values
                    .sortedWith(compareByDescending<NameEntry> { it.ms }.thenByDescending { it.plays })
                    .map {
                        RankedEntry(
                            title = it.name,
                            subtitle = it.sub,
                            artworkUrl = com.music.bitchord.data.ArtistAvatarCache.get(it.name) ?: ArtistFacts.imageFor(it.name) ?: it.art,
                            browseId = it.id ?: com.music.bitchord.data.ArtistAvatarCache.getBrowseId(it.name) ?: ArtistFacts.browseIdFor(it.name),
                            ms = it.ms,
                            plays = it.plays,
                        )
                    }
            }

            val rankedAlbums = if (weekRange != null) {
                albums.values
                    .mapNotNull { entry ->
                        val (ms, plays) = entry.weekRange(weekRange)
                        if (ms > 0) entry to (ms to plays) else null
                    }
                    .sortedWith(compareByDescending<Pair<NameEntry, Pair<Long, Int>>> { it.second.first }
                        .thenByDescending { it.second.second })
                    .map { (entry, msPlays) ->
                        val (ms, plays) = msPlays
                        RankedEntry(entry.name, entry.sub, entry.art, entry.id, ms, plays)
                    }
            } else {
                albums.values
                    .sortedWith(compareByDescending<NameEntry> { it.ms }.thenByDescending { it.plays })
                    .map { RankedEntry(it.name, it.sub, it.art, it.id, it.ms, it.plays) }
            }

            // Anything still missing a picture is asked about now, so opening
            // the page is a second way for these to fill in — the first being
            // playing the music, which is no help to someone who has just
            // installed a build that started collecting them.
            rankedArtists.take(ARTISTS_TO_RESOLVE)
                .filter { it.artworkUrl == null || it.browseId == null }
                .forEach { ArtistFacts.noticed(it.title) }

            val busiest = days.entries.maxByOrNull { it.value }
            return ReplaySummary(
                period = period,
                label = period.label(today),
                totalMs = rankedSongs.sumOf { it.ms },
                totalPlays = rankedSongs.sumOf { it.plays },
                songs = rankedSongs,
                artists = rankedArtists,
                albums = rankedAlbums,
                genres = emptyList(),
                hourOfDay = hours.toList(),
                busiestDay = busiest?.key,
                busiestDayMs = busiest?.value ?: 0L,
                distinctSongs = rankedSongs.size,
                distinctArtists = rankedArtists.size,
                distinctAlbums = rankedAlbums.size,
                since = earliest,
            )
        }
    }

    /**
     * How an album is filed: its name and its artist, folded to lower case.
     *
     * Joined on a NUL rather than a space, because that is the one character
     * neither half can contain: with a space, "Greatest Hits" by "Vol 2" and
     * "Greatest Hits Vol" by "2" are the same key. Contrived, but the class of
     * bug is not, and a separator that cannot collide costs nothing.
     *
     * Concatenated rather than interpolated so the separator is visible in the
     * source — a NUL inside a template string is an invisible character in the
     * middle of a line, which is exactly how this file spent a while being
     * treated as a binary by every tool that looked at it.
     */
    private fun albumKey(name: String, artist: String): String =
        name.lowercase(Locale.ROOT) + ALBUM_KEY_SEPARATOR + artist.lowercase(Locale.ROOT)

    /** @see albumKey */
    private val ALBUM_KEY_SEPARATOR = Char(UNIT_SEPARATOR).toString()

    /**
     * ASCII 0x1F, which exists for exactly this and cannot occur in a title.
     *
     * Built from its code point rather than written as an escape: a control
     * character spelt out in a string literal is an invisible byte in the
     * middle of a line, and this file spent a while being treated as a binary
     * by every tool that looked at it because of one.
     */
    private const val UNIT_SEPARATOR = 31

    /**
     * The people named on a track's credit.
     *
     * Split conservatively, and on punctuation rather than on words: `,`, `&`,
     * `x` and the feature markers are how every catalogue this app reads joins
     * two artists, while " and " and " with " are as often part of a band's
     * actual name — "Florence and the Machine", "Nick Cave and the Bad Seeds" —
     * so they are left alone. A name is still split wrongly now and then
     * ("Simon & Garfunkel"), which costs one duplicated chart row; not splitting
     * at all costs a row for every collaboration anyone has ever recorded.
     */
    fun primaryArtist(credit: String): String? {
        lastCredit?.let { (raw, name) -> if (raw == credit) return name }
        val name = credit.split(CREDIT_SEPARATORS)
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        // Memoised on the last credit seen, because the caller is the playback
        // sampler: it asks about the same string a dozen times a minute for as
        // long as a track is playing, and a regex split per tick is work with a
        // known answer.
        lastCredit = credit to name
        return name
    }

    @Volatile
    private var lastCredit: Pair<String, String?>? = null

    private val CREDIT_SEPARATORS = Regex(
        """\s*,\s*|\s+&\s+|\s+x\s+|\s+feat\.?\s+|\s+ft\.?\s+|\s+featuring\s+""",
        RegexOption.IGNORE_CASE,
    )

    private const val TAG = "BitChordListening"
    private const val DIRECTORY = "listening"
    private const val SNAPSHOT_FILE = "umtify_library_snapshot.json"
    private const val MOST_PLAYED_LIMIT = 100

    /** Coalescing window for the qualified-play recompute. */
    private const val PUBLISH_COALESCE_MS = 2_500L

    /** How far down the artist chart a page opening will send lookups for. */
    private const val ARTISTS_TO_RESOLVE = 15

    /** Three years, which is longer than "all time" means to most people. */
    private const val KEEP_MONTHS = 36

    /**
     * Per-month caps. Generous enough that nobody reaches them by listening,
     * tight enough that a bucket stays well under a hundred kilobytes.
     */
    private const val MAX_TRACKS = 600
    private const val MAX_NAMES = 400
}

/** Daily-level listening for a single track or artist. */
@Serializable
public data class DayStats(
    var ms: Long = 0L,
    var plays: Int = 0,
)

/** One track's totals inside a bucket. */
@Serializable
data class TrackEntry(
    val id: String,
    var title: String = "",
    var artist: String = "",
    var album: String? = null,
    var albumId: String? = null,
    var artistId: String? = null,
    var art: String? = null,
    var ms: Long = 0L,
    var plays: Int = 0,
    var last: Long = 0L,
    /** Per-day breakdown for weekly queries. Key: "YYYY-MM-DD". */
    var days: MutableMap<String, DayStats> = mutableMapOf(),
) {
    fun absorb(other: TrackEntry) {
        ms += other.ms
        plays += other.plays
        last = maxOf(last, other.last)
        if (album == null) album = other.album
        if (albumId == null) albumId = other.albumId
        if (artistId == null) artistId = other.artistId
        art = betterArtwork(art, other.art)
        // Merge per-day sub-buckets.
        if (other.days.isNotEmpty()) {
            other.days.forEach { (dateKey, stats) ->
                days.computeIfAbsent(dateKey) { DayStats() }.also { existing ->
                    existing.ms += stats.ms
                    existing.plays += stats.plays
                }
            }
        }
    }

    /** Sum ms/plays for days that fall within [range]. Falls back to full totals if .days is empty. */
    fun weekRange(range: Pair<LocalDate, LocalDate>): Pair<Long, Int> {
        var totalMs = 0L
        var totalPlays = 0
        if (days.isNotEmpty()) {
            for ((dateStr, stats) in days) {
                val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
                if (date >= range.first && date <= range.second) {
                    totalMs += stats.ms
                    totalPlays += stats.plays
                }
            }
        } else {
            // Legacy data: .days was never populated — use overall totals.
            return ms to plays
        }
        return totalMs to totalPlays
    }
}

/**
 * One artist's or album's totals.
 *
 * [key] is the map key it was stored under. Written for a reader's benefit and
 * for anything downstream of an export; it is deliberately *not* read back.
 *
 * Reading it was the original design, on the reasoning that a stored key cannot
 * be spelt differently by a later build. What that actually buys is the
 * opposite: an entry keyed by an older build keeps its old key forever, so the
 * same artist ends up in two rows the moment the spelling changes and there is
 * no way back. Recomputing on load means a change heals itself — see
 * [OpenBucket.of] and the merge it does on the way in.
 */
@Serializable
data class NameEntry(
    val name: String = "",
    var sub: String? = null,
    var art: String? = null,
    var id: String? = null,
    var ms: Long = 0L,
    var plays: Int = 0,
    val key: String? = null,
    /** Per-day breakdown for weekly queries. Key: "YYYY-MM-DD". */
    var days: MutableMap<String, DayStats> = mutableMapOf(),
) {
    fun absorb(other: NameEntry) {
        ms += other.ms
        plays += other.plays
        art = betterArtwork(art, other.art)
        if (id == null) id = other.id
        // Merge per-day sub-buckets.
        if (other.days.isNotEmpty()) {
            other.days.forEach { (dateKey, stats) ->
                days.computeIfAbsent(dateKey) { DayStats() }.also { existing ->
                    existing.ms += stats.ms
                    existing.plays += stats.plays
                }
            }
        }
    }

    /** Sum ms/plays for days that fall within [range]. Falls back to full totals if .days is empty. */
    fun weekRange(range: Pair<LocalDate, LocalDate>): Pair<Long, Int> {
        var totalMs = 0L
        var totalPlays = 0
        if (days.isNotEmpty()) {
            for ((dateStr, stats) in days) {
                val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
                if (date >= range.first && date <= range.second) {
                    totalMs += stats.ms
                    totalPlays += stats.plays
                }
            }
        } else {
            // Legacy data: .days was never populated — use overall totals.
            return ms to plays
        }
        return totalMs to totalPlays
    }
}

/** One calendar month on disk. */
@Serializable
data class StoredBucket(
    val version: Int = 1,
    val month: String,
    val tracks: List<TrackEntry> = emptyList(),
    val artists: List<NameEntry> = emptyList(),
    val albums: List<NameEntry> = emptyList(),
    /** Milliseconds played per hour of the day, 0..23. */
    val hours: List<Long> = List(24) { 0L },
    /** Milliseconds played per day of the month. */
    val days: Map<Int, Long> = emptyMap(),
    /** Per-day sub-buckets for tracks. Key: "YYYY-MM-DD". */
    val trackDays: Map<String, DayStats>? = null,
    /** Per-day sub-buckets for artists. Key: "YYYY-MM-DD". */
    val artistDays: Map<String, DayStats>? = null,
    /** Per-day sub-buckets for albums. Key: "YYYY-MM-DD". */
    val albumDays: Map<String, DayStats>? = null,
)

/** A row on one of the four charts. */
data class RankedEntry(
    val title: String,
    val subtitle: String?,
    val artworkUrl: String?,
    val browseId: String?,
    val ms: Long,
    val plays: Int,
)

/** A song row, which keeps the whole [Song] so tapping it can play it. */
data class RankedSong(
    val song: Song,
    val ms: Long,
    val plays: Int,
    val lastPlayedAt: Long = 0L,
)

/** How far back a Replay reaches. */
enum class ReplayPeriod(val chip: String) {
    THIS_WEEK("This week"),
    THIS_MONTH("This month"),
    THIS_YEAR("This year"),
    ALL_TIME("All time"),
    ;

    /** The inclusive date range this period covers. Null for ALL_TIME. */
    fun range(today: LocalDate): Pair<LocalDate, LocalDate>? = when (this) {
        THIS_WEEK -> {
            val start = today.with(java.time.DayOfWeek.MONDAY)
            start to today
        }
        THIS_MONTH -> {
            val ym = YearMonth.from(today)
            ym.atDay(1) to ym.atEndOfMonth()
        }
        THIS_YEAR -> LocalDate.of(today.year, 1, 1) to LocalDate.of(today.year, 12, 31)
        ALL_TIME -> null
    }

    fun covers(month: YearMonth, today: LocalDate): Boolean = when (this) {
        THIS_WEEK -> {
            val range = month.atDay(1)..month.atEndOfMonth()
            val weekStart = today.with(java.time.DayOfWeek.MONDAY)
            val weekEnd = today
            !(weekEnd < range.start || weekStart > range.endInclusive)
        }
        THIS_MONTH -> month == YearMonth.from(today)
        THIS_YEAR -> month.year == today.year
        ALL_TIME -> true
    }

    /** Whether this period needs day-level filtering (week spans potentially multiple months). */
    fun needsDayFilter(): Boolean = this == THIS_WEEK

    fun label(today: LocalDate): String = when (this) {
        THIS_WEEK -> "This week"
        THIS_MONTH -> YearMonth.from(today).month.name.lowercase(Locale.ROOT)
            .replaceFirstChar { it.uppercase(Locale.ROOT) } + " ${today.year}"
        THIS_YEAR -> today.year.toString()
        ALL_TIME -> "All time"
    }
}

/**
 * Everything the Replay page and the stories draw, worked out once.
 *
 * Deliberately a plain value with the charts already sorted: the stories flip
 * between eight views of the same numbers, and recomputing a ranking per page
 * would put a sort on the swipe.
 */
data class ReplaySummary(
    val period: ReplayPeriod,
    val label: String,
    val totalMs: Long,
    val totalPlays: Int,
    val songs: List<RankedSong>,
    val artists: List<RankedEntry>,
    val albums: List<RankedEntry>,
    val genres: List<RankedEntry>,
    val hourOfDay: List<Long>,
    /** `YYYY-MM-DD` of the day with the most listening, or null. */
    val busiestDay: String?,
    val busiestDayMs: Long,
    val distinctSongs: Int,
    val distinctArtists: Int,
    val distinctAlbums: Int,
    /** The earliest month with anything in it, `YYYY-MM`. */
    val since: String?,
) {
    val minutes: Long get() = totalMs / 60_000
    val hours: Long get() = totalMs / 3_600_000

    /**
     * Whether there is anything at all to draw.
     *
     * One track is enough. There was a minimum here — five minutes, on the
     * reasoning that a chart of two songs is not a chart — and it was wrong in
     * the only way that matters: someone who has just played a couple of songs
     * and gone looking for the page they heard about is told they have not
     * listened to anything, which is both untrue and indistinguishable from the
     * feature being broken. A small Replay is a small Replay, and it grows.
     */
    val isEmpty: Boolean get() = songs.isEmpty()

    /** The hour of the day with the most listening, or null if nothing was. */
    val peakHour: Int? get() = hourOfDay.withIndex()
        .filter { it.value > 0 }
        .maxByOrNull { it.value }
        ?.index
}


/**
 * How good a stored artwork reference is, for choosing between two.
 * Folder-grouped albumart, cache paths, stale/undecodable files and the
 * 128px thumbnail cache are worthless or small; a concrete measured
 * on-device image file (sidecar / extracted full / online-art) is best
 * because it draws offline; a remote thumbnail next; a `local_art://`
 * extraction attempt (which may find nothing) last.
 */
internal fun artworkRank(art: String?): Int = when {
    art.isNullOrBlank() || isAlbumArtUri(art) -> 0
    art.contains("/cache/") || art.contains("cacheDir") -> 0
    isThumbArtUrl(art) -> 1
    art.startsWith("file://") || art.startsWith("/") ->
        if (ArtworkDimensions.longSideOfFile(File(art.removePrefix("file://"))) != null) 4 else 0
    art.startsWith("https://") || art.startsWith("http://") -> 3
    art.startsWith("local_art://") -> 2
    else -> 1
}

/**
 * The better of two artwork references; ties keep [current]. Measured
 * size breaks same-rank ties, and a small cover never replaces a good
 * one — merging history must not trade a sleeve for a thumbnail.
 */
internal fun betterArtwork(current: String?, candidate: String?): String? {
    val candidateRank = artworkRank(candidate)
    val currentRank = artworkRank(current)
    if (candidateRank != currentRank) {
        return if (candidateRank > currentRank) candidate else current
    }
    if (candidateRank == 4) {
        val candidateSide = candidate?.let {
            ArtworkDimensions.longSideOfFile(File(it.removePrefix("file://")))
        } ?: 0
        val currentSide = current?.let {
            ArtworkDimensions.longSideOfFile(File(it.removePrefix("file://")))
        } ?: 0
        if (candidateSide > currentSide) return candidate
    }
    return current
}

/**
 * Identity of a recording across the ids it can be heard under: normalized
 * title core + version markers (remix/live/acoustic are different
 * recordings and must not merge) + lead artist. Null when title or artist
 * cannot identify a recording — those entries merge only by their own id.
 */
internal fun recordingKey(title: String, artist: String): String? {
    if (title.isBlank() || artist.isBlank()) return null
    val lead = OnlineArtworkStore.primaryArtistKey(artist)
    if (lead.isEmpty() || lead == "unknownartist" || lead == "variousartists") return null
    val parts = TrackMatcher.parseTitle(title, artist)
    if (parts.core.isBlank()) return null
    return parts.core + "|" + parts.versions.sorted().joinToString(",") + "|" + lead
}

private fun isCatalogueId(id: String): Boolean =
    id.isNotBlank() && !ReplaySourceResolution.isDeviceFileId(id) &&
        !id.startsWith("webdav:") && !id.startsWith("smb:") &&
        !id.startsWith("local:")

/**
 * Merge entries that are the same recording heard under different ids
 * (catalogue id, download URI, SAF URI, raw path): plays and milliseconds
 * sum, last-played takes the max, per-day buckets merge, the best art
 * wins, and the representative row prefers a catalogue id so tapping it
 * streams/downloads cleanly. Read-level only — persisted buckets keep
 * their per-id entries. Remix/live/version variants and different
 * artists never merge (see [recordingKey]).
 */
internal fun mergeSameRecordings(entries: List<TrackEntry>): List<TrackEntry> {
    if (entries.size < 2) return entries.map { it.copy(days = it.days.toMutableMap()) }
    val groups = LinkedHashMap<String, MutableList<TrackEntry>>()
    for (entry in entries) {
        val key = recordingKey(entry.title, entry.artist)?.let { "rec:$it" }
            ?: "id:${entry.id}"
        groups.getOrPut(key) { mutableListOf() } += entry
    }
    return groups.values.map { group ->
        if (group.size == 1) {
            group.single().copy(days = group.single().days.toMutableMap())
        } else {
            val representative = group.sortedWith(
                compareByDescending<TrackEntry> { isCatalogueId(it.id) }
                    .thenByDescending { artworkRank(it.art) }
                    .thenByDescending { it.plays }
                    .thenByDescending { it.ms },
            ).first()
            val merged = representative.copy(days = representative.days.toMutableMap())
            // absorb() sums ms/plays and merges days/art/album; start from
            // zeroed counters so the representative is not double-counted.
            merged.ms = 0L
            merged.plays = 0
            merged.days.clear()
            var bestArt: String? = null
            for (entry in group) {
                bestArt = betterArtwork(bestArt, entry.art)
                merged.absorb(entry.copy(days = entry.days.toMutableMap()))
            }
            merged.art = bestArt
            merged
        }
    }
}

/** The Replay window behind a Most Played period chip. */
internal fun MostPlayedPeriod.toReplayPeriod(): ReplayPeriod = when (this) {
    MostPlayedPeriod.THIS_MONTH -> ReplayPeriod.THIS_MONTH
    MostPlayedPeriod.THIS_YEAR -> ReplayPeriod.THIS_YEAR
    MostPlayedPeriod.ALL_TIME -> ReplayPeriod.ALL_TIME
}

/** Pause gate for listening-history counting. */
internal fun shouldRecordListening(countingPaused: Boolean): Boolean = !countingPaused

/**
 * The Most Played ranking as a pure function: at least [minPlays]
 * qualified plays in the window, ordered by plays, then listening
 * time, then most recent listen, capped at [cap] rows.
 */
internal fun rankMostPlayed(
    songs: List<RankedSong>,
    limit: Int,
    minPlays: Int = 2,
    cap: Int = 100,
): List<MostPlayedSong> {
    if (limit <= 0) return emptyList()
    return songs.asSequence()
        .filter { it.plays >= minPlays }
        .sortedWith(
            compareByDescending<RankedSong> { it.plays }
                .thenByDescending { it.ms }
                .thenByDescending { it.lastPlayedAt },
        )
        .take(limit.coerceAtMost(cap))
        .map { MostPlayedSong(it.song, it.plays, it.lastPlayedAt) }
        .toList()
}

/**
 * Per-month track eviction, plays first: the entries removed are the
 * fewest plays, then the least listening time, then the stalest. A
 * short track played twenty times survives a long track played once.
 */
internal fun <K> MutableMap<K, TrackEntry>.trimTracksTo(limit: Int) {
    if (size <= limit) return
    entries.sortedWith(
        compareBy<Map.Entry<K, TrackEntry>> { it.value.plays }
            .thenBy { it.value.ms }
            .thenBy { it.value.last },
    ).take(size - limit).forEach { remove(it.key) }
}

private val PLACEHOLDER_ARTISTS = setOf(
    "unknown artist",
    "unknown",
    "<unknown>",
    "various artists",
)

private val AUDIO_FILE_EXTENSIONS = listOf(
    ".mp3", ".flac", ".m4a", ".aac", ".ogg", ".opus", ".wav", ".wma", ".aiff",
)

internal fun isPlaceholderArtist(artist: String): Boolean =
    artist.isBlank() || artist.trim().lowercase(Locale.ROOT) in PLACEHOLDER_ARTISTS

internal fun isPlaceholderTitle(title: String): Boolean {
    val trimmed = title.trim()
    if (trimmed.isBlank()) return true
    val lower = trimmed.lowercase(Locale.ROOT)
    return AUDIO_FILE_EXTENSIONS.any { lower.endsWith(it) } ||
        trimmed.contains('/') || trimmed.contains('\\')
}

/**
 * The title to keep after a new sample: a real title replaces a
 * placeholder (blank, filename, path); anything else keeps the
 * stored title, so a worse later credit cannot overwrite a good one.
 */
internal fun betterTrackTitle(current: String, candidate: String): String =
    if (isPlaceholderTitle(current) && !isPlaceholderTitle(candidate)) {
        candidate.trim()
    } else {
        current
    }

/** As [betterTrackTitle], for the artist credit. */
internal fun betterTrackArtist(current: String, candidate: String): String =
    if (isPlaceholderArtist(current) && !isPlaceholderArtist(candidate)) {
        candidate.trim()
    } else {
        current
    }

/**
 * Whether a bucket [entry] belongs to the recording [song] names:
 * the exact id, or the same merged recording under another id.
 */
internal fun entryMatchesRecording(entry: TrackEntry, song: Song): Boolean {
    if (entry.id == song.videoId) return true
    val entryKey = recordingKey(entry.title, entry.artist) ?: return false
    val songKey = recordingKey(song.title, song.artist) ?: return false
    return entryKey == songKey
}
