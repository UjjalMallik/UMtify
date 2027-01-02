package com.music.bitchord.data.sources

import android.net.Uri
import android.util.Log
import com.music.bitchord.data.LosslessAudioProvider
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.sources.builtin.InternetArchiveProvider
import com.music.bitchord.data.sources.builtin.JamendoProvider
import com.music.bitchord.data.sources.builtin.SoundCloudProvider
import com.music.bitchord.extensions.ExtensionIdentity
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.TrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns a queued track into an openable stream, using whichever source can
 * best serve it.
 *
 * Two things happen here that don't happen in any single [MusicSource]:
 *
 *  1. **The quality question is answered once**, from the connection in hand
 *     and the user's ceiling for it — see [requestForNow], or
 *     [requestForDownload] for the one caller whose answer becomes a file
 *     rather than a stream. Sources are told what to serve; they don't each
 *     re-derive it.
 *
 *  2. **The order is applied.** A track is pinned to the source that produced
 *     it, but a pin is a starting point, not a cage: with lossless on, a
 *     higher-priority source that can serve the same recording bit-exact gets
 *     asked first, and a source that fails gets stepped over rather than
 *     failing the track.
 *
 * Whether another source *has* the same recording is [TrackMatcher]'s question,
 * not this one's. Everything here does with a candidate list is ask that, and
 * everything a source is asked for comes from the same place — so the library,
 * a playlist, radio, search and the home feed all substitute on identical
 * terms, whichever of them a track was queued from.
 */
object SourceResolver {

    private const val TAG = "BitChord"

    /** Codecs diagnostics may honestly call lossy; anything else is unknown. */
    private val KNOWN_LOSSY_CODECS = setOf(
        "aac", "mp3", "opus", "vorbis", "eac3", "m4a", "mp4", "mp4a",
        "ogg", "wma",
    )
    private fun lengthToleranceSec(): Int =
        AppSettings.upgradeLengthSlackSeconds.value.coerceAtLeast(0)
    private const val UMTIFY_STREAM_CACHE_TTL_MS = 15 * 60 * 1000L

    private data class CachedUMtifyEntry(
        val streams: List<SourceStream>,
        val cachedAtMs: Long,
    )

    private val umtifyStreamCache = java.util.concurrent.ConcurrentHashMap<String, CachedUMtifyEntry>()

    /** Synthetic config id of the backup-mirrors lane; no [SourceConfig] carries it. */
    internal const val MIRRORS_CONFIG_ID = "lossless-mirrors"

    /**
     * Candidate URLs playback proved dead (probe-rejected or audition
     * failed), keyed track+URL with their expiry. Without this the
     * cached-only short-circuit re-auditioned the same dead URL on
     * every attempt, and the picker's next progress emission (or a
     * manifest-cache hit) re-cached it the moment it was evicted.
     * Tombstoned URLs are refused by [rememberUMtifyStreams] and by
     * playback selection, so the next hunt is a fresh search that
     * can only settle on a different URL.
     */
    private val failedCandidateUrls = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private const val FAILED_CANDIDATE_TTL_MS = 5 * 60 * 1000L

    /**
     * Candidate URLs whose server ignored a Range request
     * (200 full body, no Content-Range). A download from
     * byte 0 works fine on such a server, but an audition
     * seeked mid-track must discard every byte before the
     * swap point — megabytes of skipping inside the
     * audition window, or a spliced cache entry. The
     * audition reads this and proves the file from byte 0
     * instead, filling the cache contiguously to the swap
     * point. Bounded by the same sweep as tombstones.
     */
    private val rangeIgnoringUrls =
        java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun noteRangeIgnoring(url: String) {
        rangeIgnoringUrls[url] =
            System.currentTimeMillis() + FAILED_CANDIDATE_TTL_MS
        if (rangeIgnoringUrls.size > 256) {
            val now = System.currentTimeMillis()
            rangeIgnoringUrls.entries.removeIf { it.value <= now }
        }
    }

    fun isRangeIgnoring(url: String): Boolean {
        val expiry = rangeIgnoringUrls[url] ?: return false
        if (System.currentTimeMillis() >= expiry) {
            rangeIgnoringUrls.remove(url, expiry)
            return false
        }
        return true
    }

    /**
     * Whether a response to a Range request proves the
     * server ignored it: a 200 (not 206) with no
     * Content-Range for a range that did not start at a
     * whole-file read. Pure, for tests.
     */
    internal fun rangeWasIgnored(
        statusCode: Int,
        requestedOffset: Long,
        contentRange: String?,
    ): Boolean = statusCode == 200 && requestedOffset > 0 &&
        contentRange.isNullOrBlank()

    private fun failedCandidateKey(title: String, artist: String, url: String): String =
        "${umtifyCacheKey(title, artist)}|$url"

    /** Whether [url] for this track is inside its failed-candidate tombstone. */
    internal fun isFailedCandidate(title: String, artist: String, url: String): Boolean {
        // The URL-only tombstone (blank-title eviction) is
        // checked beside the track-keyed one: an audition
        // failure recorded without a title must still refuse
        // the same dead URL when the picker re-lists it
        // under the song's real title.
        for (key in listOf(
            failedCandidateKey(title, artist, url),
            "|$url",
        ).distinct()) {
            val expiry = failedCandidateUrls[key] ?: continue
            if (System.currentTimeMillis() >= expiry) {
                failedCandidateUrls.remove(key, expiry)
                continue
            }
            return true
        }
        return false
    }

    /**
     * Evicts one failed candidate [url] from the shared cache and
     * tombstones it, so the next upgrade attempt falls through to a
     * fresh search instead of re-auditioning the dead URL. Returns
     * whether a cached entry actually held it. PlaybackService
     * calls this on audition failure; the probe path calls it on a
     * definitive rejection.
     */
    fun evictCachedCandidate(
        title: String,
        artist: String,
        url: String,
        tombstone: Boolean = true,
    ): Boolean {
        if (url.isBlank()) return false
        // A blank title used to skip the tombstone entirely,
        // so the same dead URL was re-auditioned every
        // attempt. Tombstone by URL alone then; the
        // track-keyed form is added whenever a title exists
        // (callers pass the search target's title, not the
        // queue metadata's spelling of it).
        if (tombstone) {
            failedCandidateUrls["|$url"] =
                System.currentTimeMillis() + FAILED_CANDIDATE_TTL_MS
            if (title.isNotBlank()) {
                failedCandidateUrls[
                    failedCandidateKey(title, artist, url)
                ] = System.currentTimeMillis() +
                    FAILED_CANDIDATE_TTL_MS
            }
        }
        if (failedCandidateUrls.size > 256) {
            val now = System.currentTimeMillis()
            failedCandidateUrls.entries.removeIf { it.value <= now }
        }
        var removed = false
        // Evict by URL across every entry, not only the
        // title/artist key: the audition caller may hold a
        // differently-spelled (or blank) title than the
        // picker row that cached the candidate, and a
        // key-mismatched eviction left the dead URL in the
        // shared cache to be re-auditioned.
        for (cacheKey in umtifyStreamCache.keys.toList()) {
            umtifyStreamCache.computeIfPresent(cacheKey) { _, entry ->
                val kept = entry.streams.filterNot { it.url == url }
                if (kept.size != entry.streams.size) removed = true
                if (kept.isEmpty()) null else entry.copy(streams = kept)
            }
        }
        if (removed) {
            TrackLog.d(TAG, "evicted failed cached candidate for '$title'; fresh search allowed")
        }
        return removed
    }

    /**
     * The shared cache entry's timestamp after a merge: re-writing
     * the identical URL set (picker progress re-emissions, a
     * manifest-cache hit) must not extend the entry's life, or a
     * signed URL could be kept "fresh" forever by reopening the
     * sheet. Only a genuinely new URL earns a new timestamp. Pure,
     * for tests.
     */
    internal fun mergedCacheTimestampMs(
        previousUrls: Set<String>,
        mergedUrls: Set<String>,
        previousAtMs: Long?,
        nowMs: Long,
    ): Long = if (previousAtMs != null && mergedUrls == previousUrls) {
        previousAtMs
    } else {
        nowMs
    }

    private fun umtifyCacheKey(title: String, artist: String): String {
        val cleanT = LosslessAudioProvider.cleanTrackTitle(title).lowercase(java.util.Locale.ROOT).trim()
        val cleanA = LosslessAudioProvider.primaryArtistName(
            LosslessAudioProvider.cleanTrackTitle(artist),
        ).lowercase(java.util.Locale.ROOT).trim()
        return "$cleanT|$cleanA"
    }

    /**
     * Stores resolved UMtify / custom-addon FLAC & Atmos streams in a thread-safe 15-minute TTL cache
     * shared between Streaming ([SourceResolver] / [PlaybackService]) and Downloads ([DownloadFormatResolver]).
     */
    fun rememberUMtifyStreams(title: String, artist: String, streams: List<SourceStream>) {
        if (title.isBlank() || streams.isEmpty()) return
        val key = umtifyCacheKey(title, artist)
        if (key == "|") return
        val nowForExpiry = System.currentTimeMillis()
        val usable = streams.filter {
            // A stated expiry (extension expiresInMs) bounds reuse:
            // an already-expired answer is never cached. A URL
            // playback already proved dead is never re-cached
            // either, however often the picker re-lists it.
            (it.expiresAtMs == null || it.expiresAtMs > nowForExpiry) &&
            !isFailedCandidate(title, artist, it.url) &&
            it.url.isNotBlank() && (
                it.format.isLossless == true ||
                    it.format.isDolbyAtmos ||
                    (it.format.codec == null && it.format.kbps == null)
                )
        }
        if (usable.isEmpty()) return
        umtifyStreamCache.compute(key) { _, prev ->
            val now = System.currentTimeMillis()
            val prevFresh = prev?.takeIf { now - it.cachedAtMs < UMTIFY_STREAM_CACHE_TTL_MS }?.streams.orEmpty()
            val merged = (usable + prevFresh)
                .distinctBy { it.url }
                .sortedWith { a, b ->
                    when {
                        isBetter(a.format, b.format) -> -1
                        isBetter(b.format, a.format) -> 1
                        else -> 0
                    }
                }
                .take(6)
            CachedUMtifyEntry(
                streams = merged,
                cachedAtMs = mergedCacheTimestampMs(
                    previousUrls = prevFresh.map { it.url }.toSet(),
                    mergedUrls = merged.map { it.url }.toSet(),
                    previousAtMs = prev?.takeIf {
                        now - it.cachedAtMs < UMTIFY_STREAM_CACHE_TTL_MS
                    }?.cachedAtMs,
                    nowMs = now,
                ),
            )
        }
        if (umtifyStreamCache.size > 160) {
            val cutoff = System.currentTimeMillis() - UMTIFY_STREAM_CACHE_TTL_MS
            umtifyStreamCache.entries.removeIf { it.value.cachedAtMs < cutoff }
            // Hard bound: fresh entries past the cap used to
            // grow without limit in a long session (one entry
            // per track, each holding up to 6 streams) on a
            // 256MB heap. Oldest drop first.
            if (umtifyStreamCache.size > 160) {
                umtifyStreamCache.entries
                    .sortedBy { it.value.cachedAtMs }
                    .take(umtifyStreamCache.size - 160)
                    .forEach { umtifyStreamCache.remove(it.key, it.value) }
            }
        }
    }

    fun rememberUMtifyStream(title: String, artist: String, stream: SourceStream) {
        rememberUMtifyStreams(title, artist, listOf(stream))
    }

    /** Drops any cached UMtify streams for [title] / [artist] so expired download/stream URLs re-resolve cleanly. */
    fun evictTrackFromCache(title: String, artist: String) {
        if (title.isBlank()) return
        val key = umtifyCacheKey(title, artist)
        umtifyStreamCache.remove(key)
    }

    /** Evicts cached streams belonging to a disabled source so it stops serving immediately. */
    fun evictSourceFromCache(configId: String) {
        umtifyStreamCache.entries.removeIf { (_, entry) ->
            entry.streams.any { s -> s.sourceConfigId == configId }
        }
    }

    /**
     * Whether an extension's candidates may serve playback. The
     * streaming toggle admits either hook; a download-hook-only
     * extension (no audio hook, so its install-time audioEnabled
     * defaulted off without the listener choosing anything) is
     * admitted on its download toggle instead — excluding it made
     * its picker FLAC invisible to playback forever. An extension
     * with both hooks and the streaming toggle off stays excluded:
     * that off was a choice, and [extensionExclusionReason] names
     * it. Pure, for tests.
     */
    internal fun extensionAdmittedForPlayback(
        enabled: Boolean,
        audioEnabled: Boolean,
        downloadEnabled: Boolean,
        hasAudioSource: Boolean,
        hasDownloadSource: Boolean,
    ): Boolean = enabled && (
        (audioEnabled && (hasAudioSource || hasDownloadSource)) ||
            (downloadEnabled && hasDownloadSource && !hasAudioSource)
        )

    /** Why an enabled extension is shut out of playback, or null. Pure, for tests. */
    internal fun extensionExclusionReason(
        enabled: Boolean,
        audioEnabled: Boolean,
        downloadEnabled: Boolean,
        hasAudioSource: Boolean,
        hasDownloadSource: Boolean,
    ): String? = when {
        !enabled || !hasDownloadSource -> null
        extensionAdmittedForPlayback(
            enabled, audioEnabled, downloadEnabled, hasAudioSource, hasDownloadSource,
        ) -> null
        downloadEnabled ->
            "not asked for playback: download-enabled only, streaming " +
                "toggle is off; download picker only until it is switched on"
        else -> null
    }

    /** The facts [cachedSourceAllowed] decides on, gathered live by the reader. */
    internal data class CachedSourceFacts(
        val forDownload: Boolean,
        /** Extension admitted for the purpose, when the id names one. */
        val extensionAdmitted: Boolean = false,
        val configEnabledForPlayback: Boolean = false,
        val configEnabledForDownload: Boolean = false,
        val mirrorsAllowed: Boolean = false,
        val anyAddonForStreaming: Boolean = false,
        val anyAddonForDownload: Boolean = false,
    )

    /**
     * Whether a cached candidate's source may serve the purpose.
     * The mirrors lane's synthetic id matches no config and used to
     * be dropped here unconditionally — picker mirrors FLAC could
     * never feed playback. A checkValidLossless addon's cached
     * FLAC is admitted for playback only while a lossless output
     * is connected (the facts carry that gate), never silently
     * around it. Pure, for tests.
     */
    internal fun cachedSourceAllowed(
        sourceConfigId: String?,
        facts: CachedSourceFacts,
    ): Boolean = when {
        sourceConfigId == MIRRORS_CONFIG_ID -> facts.mirrorsAllowed
        sourceConfigId != null && sourceConfigId.startsWith("ext:") ->
            facts.extensionAdmitted
        sourceConfigId != null ->
            if (facts.forDownload) {
                facts.configEnabledForDownload
            } else {
                facts.configEnabledForPlayback
            }
        else ->
            if (facts.forDownload) {
                facts.anyAddonForDownload
            } else {
                facts.anyAddonForStreaming
            }
    }

    /**
     * Every provider playback will not ask right now, named with
     * its exact reason — for the Audio Pipeline fallback line and
     * the picker diagnostics, so an excluded Deezer or a
     * download-only extension is a stated fact, not a silent gap.
     */
    fun playbackExclusionReasons(): List<String> {
        val addons = SourceRegistry.playbackExclusions().map { (config, reason) ->
            "${config.displayName}: $reason"
        }
        val extensions = ExtensionManager.installed.value.mapNotNull { ext ->
            extensionExclusionReason(
                enabled = ext.enabled,
                audioEnabled = ext.audioEnabled,
                downloadEnabled = ext.downloadEnabled,
                hasAudioSource = ext.hasAudioSource,
                hasDownloadSource = ext.hasDownloadSource,
            )?.let { "${ext.manifest.name}: $it" }
        }
        return addons + extensions
    }

    /** Returns fresh (<15m) cached UMtify / custom-addon streams only if their source is enabled. */
    fun getCachedUMtifyStreams(
        target: TrackMatcher.Target,
        allowAtmos: Boolean = false,
        forDownload: Boolean = false,
        /**
         * Duration tolerance for cached rows. The default is the
         * listener's upgrade slack; Stage 3 passes the severe-
         * mismatch bar instead, matching [cachedHiResCandidates]
         * — a picker row whose stated runtime differs by more
         * than the slack (but is plainly the same recording) was
         * filtered here before Stage 3 ever saw it, while the
         * sheet listed it as a valid 24-bit row.
         */
        durationSlackSec: Int? = null,
    ): List<SourceStream> {
        if (target.title.isBlank() || target.isVideo) return emptyList()
        val key = umtifyCacheKey(target.title, target.artist)
        val entry = umtifyStreamCache[key] ?: return emptyList()
        if (System.currentTimeMillis() - entry.cachedAtMs >= UMTIFY_STREAM_CACHE_TTL_MS) {
            umtifyStreamCache.remove(key, entry)
            return emptyList()
        }
        return entry.streams.filter { stream ->
            if (stream.expiresAtMs != null &&
                stream.expiresAtMs <= System.currentTimeMillis()
            ) {
                return@filter false
            }
            if (isFailedCandidate(target.title, target.artist, stream.url)) {
                return@filter false
            }
            val cfgId = stream.sourceConfigId
            val extAdmitted = if (cfgId != null && cfgId.startsWith("ext:")) {
                val extId = cfgId.removePrefix("ext:")
                if (forDownload) {
                    // The picker's own admission: either group
                    // toggle, whichever hook it declares.
                    ExtensionManager.streamingEnabledExtensions().any { it.id == extId } ||
                        ExtensionManager.activeDownloadExtensions().any { it.id == extId }
                } else {
                    // Streaming-enabled, not audio-hook-only: an
                    // extension whose FLAC arrives via download.source
                    // (the picker's row) is queried live by playback,
                    // so its cached candidate must be reusable too —
                    // including a download-hook-only extension, whose
                    // audioEnabled defaulted off at install.
                    ExtensionManager.installed.value
                        .firstOrNull { it.id == extId }
                        ?.let { ext ->
                            extensionAdmittedForPlayback(
                                enabled = ext.enabled,
                                audioEnabled = ext.audioEnabled,
                                downloadEnabled = ext.downloadEnabled,
                                hasAudioSource = ext.hasAudioSource,
                                hasDownloadSource = ext.hasDownloadSource,
                            )
                        } == true
                }
            } else {
                false
            }
            val sourceAllowed = cachedSourceAllowed(
                cfgId,
                CachedSourceFacts(
                    forDownload = forDownload,
                    extensionAdmitted = extAdmitted,
                    // Playback reuse honours the checkValidLossless
                    // output gate; download reuse does not.
                    configEnabledForPlayback = cfgId?.let {
                        SourceRegistry.isSourceEnabledForPlayback(it)
                    } == true,
                    configEnabledForDownload = cfgId?.let {
                        SourceRegistry.isSourceEnabledForDownload(it)
                    } == true,
                    mirrorsAllowed = if (forDownload) {
                        SourceRegistry.isAnyAddonEnabledForDownload()
                    } else {
                        SourceRegistry.hasEnabledAddon()
                    },
                    anyAddonForStreaming = SourceRegistry.isAnyAddonEnabledForStreaming(),
                    anyAddonForDownload = SourceRegistry.isAnyAddonEnabledForDownload(),
                ),
            )
            if (!sourceAllowed) return@filter false
            if (!allowAtmos && stream.format.isDolbyAtmos) return@filter false
            val targetDur = target.durationSec
            val streamDur = stream.durationSec
            targetDur == null || streamDur == null ||
                kotlin.math.abs(targetDur - streamDur) <=
                (durationSlackSec ?: lengthToleranceSec())
        }
    }

    /**
     * What to ask a source for, right now.
     *
     * The lossless switch is a preference, not an override — it loses to the
     * connection's own ceiling, which is the setting someone reached for
     * specifically to protect a data plan. A capped connection gets a capped
     * transcode whether or not lossless is on, because the alternative is a
     * switch in one part of Settings quietly undoing a switch in another, and
     * the one being undone is the one attached to a bill.
     */
    /**
     * Whether lossless sources may be searched on the connection in
     * hand — the one gate every playback entry point (initial resolve,
     * background upgrade, prefetch, retry) must pass. Wi-Fi = Lossless
     * with Lossless streaming on: yes. Mobile data = High (or any
     * non-lossless tier): never, whatever the switch says.
     */
    fun losslessAllowedNow(): Boolean =
        // Manual Offline Mode only: the merged offlineModeEnabled
        // also flips on an unvalidated network (auto state), which
        // silently blocked the hunt on working 4G while
        // losslessGateClosedReason (manual-only) returned null.
        !AppSettings.isManualOfflineMode.value &&
            LosslessPolicy.losslessAllowed(
                AppSettings.effectiveAudioQuality,
                AppSettings.enableLosslessStreaming.value,
            )

    /**
     * The one Atmos gate. Asking/searching requires switch +
     * decoder + lossless network gate; serving an Atmos file
     * already in hand requires switch + decoder. Every path
     * (PlaybackService, gate, tier, cache key, addon hint)
     * reads these instead of re-deriving its own combination.
     */
    fun atmosServeAllowedNow(): Boolean = LosslessPolicy.atmosServeAllowed(
        AppSettings.dolbyAtmos.value, DeviceCodecs.canDecodeDolby,
    )

    fun atmosAskAllowedNow(): Boolean = LosslessPolicy.atmosAskAllowed(
        AppSettings.dolbyAtmos.value, DeviceCodecs.canDecodeDolby,
        losslessAllowedNow(),
    )

    /**
     * Playhead-starving probe installed by PlaybackService:
     * background drain yields the link while the playing
     * stream buffers or runs on a thin cushion.
     */
    @Volatile
    var playheadStarvingProbe: (() -> Boolean)? = null

    /**
     * Main-thread-only probe, invoked on Main: callers are IO
     * drain/prefetch/warm coroutines, and the probe reads
     * ExoPlayer getters — invoking it synchronously there
     * crashed with Player accessed on wrong thread
     * (DefaultDispatcher-worker). No deadlock: every caller
     * is detached/fire-and-forget, none joined by Main.
     */
    internal suspend fun backgroundWorkThrottled(): Boolean =
        withContext(Dispatchers.Main) {
            playheadStarvingProbe?.invoke() == true
        }

    /**
     * Identity of the track currently playing, noted by
     * PlaybackService on every transition. Background drain
     * is bound to the track it started for: when the queue
     * moves on, the drain stops instead of spending the new
     * track's link finishing the old track's search.
     */
    @Volatile
    var currentPlaybackKey: String? = null

    fun noteCurrentPlayback(title: String, artist: String) {
        currentPlaybackKey = umtifyCacheKey(title, artist)
    }

    internal fun drainStillBound(drainKey: String?): Boolean =
        drainKey == null || currentPlaybackKey == null ||
            currentPlaybackKey == drainKey

    /**
     * Whether the silent Stage 3 (16-bit → 24-bit Hi-Res) check may
     * run for a track playing [playing] right now: the lossless
     * gate, an unmetered connection, the Hi-Res tier selected, and
     * a genuinely 16-bit stream to upgrade from. Metered/mobile
     * data never gets the heavy 24-bit upgrade, even at a Lossless
     * mobile ceiling — see [LosslessPolicy.stage3Allowed].
     */
    fun stage3AllowedNow(playing: StreamFormat?): Boolean =
        LosslessPolicy.stage3Allowed(
            effectiveQuality = AppSettings.effectiveAudioQuality,
            losslessStreamingEnabled = AppSettings.enableLosslessStreaming.value,
            metered = AppSettings.meteredConnection.value,
            prefersHiRes = LosslessPolicy.prefersHiRes(
                AppSettings.losslessQualityTier.value,
            ),
            playing = playing,
        )

    /**
     * The Stage 3 gate without the playing-format half, rechecked
     * at swap time: a switch to metered data (or a non-lossless
     * tier, or the Hi-Res setting being turned down) mid-check
     * must stop the swap even though the candidate was found and
     * auditioned while the gate was open.
     */
    fun stage3GateNow(): Boolean =
        losslessAllowedNow() &&
            AppSettings.meteredConnection.value == false &&
            LosslessPolicy.prefersHiRes(AppSettings.losslessQualityTier.value)

    /**
     * Whether [format] may serve playback under the gate as it stands.
     * On a High/non-lossless connection a lossless stream is refused
     * however it was found — a module asked for its "best" rendition
     * answers FLAC on a High ceiling too (`HIGH` has no kbps cap), so
     * the request alone never enforced the gate. Atmos gets no
     * exemption: it only ever arrives from the lossless sources
     * (addons/extensions/mirrors), and on a non-lossless tier
     * those sources are bypassed entirely — searching them all
     * for an Atmos row and filtering the FLAC afterwards still
     * spent the capped connection on lossless-source traffic.
     * Downloads are exempt: they read [requestForDownload].
     */
    internal fun gateAllows(
        format: StreamFormat,
        losslessAllowed: Boolean,
        atmosAllowed: Boolean = atmosServeAllowedNow(),
    ): Boolean = when {
        format.isDolbyAtmos -> losslessAllowed && atmosAllowed
        else -> losslessAllowed || format.isLossless != true
    }

    /** Whether the Hi-Res tier is selected right now. */
    fun prefersHiResNow(): Boolean =
        LosslessPolicy.prefersHiRes(AppSettings.losslessQualityTier.value)

    /**
     * Whether [format] may serve playback under the selected lossless
     * tier right now: plain Lossless is 16-bit only (see
     * [LosslessPolicy.tierAllowed]); Hi-Res Lossless allows both tiers
     * with 24-bit preferred. Re-read per call so a mid-search tier
     * change is honoured by the next arrival/swap.
     */
    fun tierAllowsNow(format: StreamFormat): Boolean =
        LosslessPolicy.tierAllowed(format, prefersHiResNow(), atmosServeAllowedNow())

    /**
     * Playback candidates in tier order: tier-disallowed candidates
     * removed (plain Lossless drops every stated-24-bit/>48kHz row),
     * preferred tier first (Hi-Res: stated 24-bit before 16-bit),
     * stable within a tier. The picker cache is stored 24-bit-first,
     * so without this plain Lossless auditioned 24-bit first and
     * Hi-Res was right only by accident of cache order.
     */
    internal fun tierOrdered(
        streams: List<SourceStream>,
        prefersHiRes: Boolean = prefersHiResNow(),
    ): List<SourceStream> = streams
        .filter { LosslessPolicy.tierAllowed(it.format, prefersHiRes, atmosServeAllowedNow()) }
        .sortedByDescending {
            LosslessPolicy.tierRank(it.format, atmosServeAllowedNow(), prefersHiRes)
        }

    /** Background lossless search budget: the user's setting, floored at ~10s. */
    fun losslessUpgradeBudgetMs(): Long =
        LosslessPolicy.upgradeBudgetMs(streamSearchTimeoutMs())

    fun requestForNow(): StreamRequest {
        val ceiling = AppSettings.effectiveAudioQuality
        // Always the best the sources can do, bounded only by the connection's
        // own ceiling. There used to be a "Prefer lossless" switch in front of
        // this and it earned its removal: every source already degrades on its
        // own terms — a module hands back its best rendition, JioSaavn its
        // 320kbps AAC, YouTube its Opus — so switching it off asked the module
        // for a *worse* file than it was holding (`StreamRequest.Best` maps to
        // the module's `HIGH` tier) while changing nothing about the two lossy
        // sources. It was a switch whose only real effect was to downgrade the
        // one source that could do better.
        return when {
            // The ceiling and the switch together: a Lossless ceiling
            // with Lossless streaming off asks for the best lossy copy,
            // and a capped connection never asks for lossless at all.
            losslessAllowedNow() -> StreamRequest.Lossless
            ceiling.maxKbps == Int.MAX_VALUE -> StreamRequest.Best
            else -> StreamRequest.Capped(ceiling.maxKbps)
        }
    }

    /**
     * What to ask a source for on behalf of a file being kept.
     *
     * Reads [AppSettings.downloadQuality] and nothing else — not the ceilings,
     * not the lossless switch. Both of those are about what a *stream* costs on
     * the connection in hand, and this is the one request whose answer outlives
     * the connection: it becomes a file.
     *
     * That independence is the point. The ceilings used to decide this by
     * proxy, so downloading on capped mobile data returned a transcode from
     * YouTube even for someone whose own FLAC server was ranked above it — a
     * setting about data spend silently deciding what a permanent file was made
     * of. Data spend on a download is now [AppSettings.wifiOnlyDownloads]'
     * question, asked once at the point of queueing rather than mixed into
     * this one.
     *
     * @param quality defaults to the setting as it stands, which is what a
     *   caller with no download in flight wants. A caller that is already
     *   fetching one passes the value it started with — a lossless search can
     *   run for twenty seconds (`Downloads.SOURCE_LOOKUP_MS`), which is long
     *   enough for someone to open Settings and change the answer underneath a
     *   file that is half written.
     */
    fun requestForDownload(
        quality: DownloadQuality = AppSettings.downloadQuality.value,
    ): StreamRequest = when {
        quality.keepsLossless -> StreamRequest.Lossless
        quality.maxKbps == Int.MAX_VALUE -> StreamRequest.Best
        else -> StreamRequest.Capped(quality.maxKbps)
    }

    /**
     * @param uri a `bitchord://source?...` URI as built by [SourceRegistry.trackUri].
     * @return the stream, or null when nothing enabled could serve the track.
     */
    suspend fun resolve(uri: Uri): SourceStream? {
        val configId = uri.getQueryParameter("s") ?: return null
        val trackId = uri.getQueryParameter("t") ?: return null
        return resolve(
            configId = configId,
            trackId = trackId,
            target = targetIn(uri),
            pickedMix = uri.getQueryParameter(MIX_PARAM),
        )
    }

    /**
     * `&mix=` on an addon row's playback URI: which mix the row itself was,
     * [MIX_ATMOS] or [MIX_STEREO] as its search answer tagged it, or [MIX_ANY]
     * when it said neither.
     *
     * Present on every addon row and nothing else. Those reach the queue one
     * way — picked by hand from the Addons search, then replayed from history
     * or a playlist — and the marker makes that play strict: the row the
     * listener chose, never its Atmos sibling, another source's better copy,
     * or YouTube's Opus. That last covers Automix too, which would otherwise
     * fetch a YouTube match just to measure the track — see
     * [isPickedAddonRow]. Absent, nothing changes.
     */
    const val MIX_PARAM = "mix"
    const val MIX_STEREO = "stereo"
    const val MIX_ATMOS = "atmos"
    const val MIX_ANY = "any"

    /** Whether [uri] is an addon row played as itself — see [MIX_PARAM]. */
    fun isPickedAddonRow(uri: Uri): Boolean =
        uri.authority == "source" && uri.getQueryParameter(MIX_PARAM) != null

    /**
     * The recording a playback URI describes, for matching it elsewhere.
     *
     * Title, artist and runtime ride in the URI because they are what a
     * cross-source match is made on, and the resolver runs on ExoPlayer's
     * loader thread with nothing but a DataSpec in hand — see
     * [toMediaItem][com.music.bitchord.playback.toMediaItem].
     */
    fun targetIn(uri: Uri) = TrackMatcher.Target(
        title = uri.getQueryParameter("n").orEmpty(),
        artist = uri.getQueryParameter("a").orEmpty(),
        durationSec = uri.getQueryParameter("d")?.toIntOrNull(),
        album = uri.getQueryParameter("l"),
        isExplicit = uri.getQueryParameter("e")?.let { it == "1" },
        isVideo = uri.getQueryParameter("m") == "1",
        isrc = uri.getQueryParameter("i")?.ifBlank { null },
    )

    /**
     * @param target is what a cross-source match is made on. Without it the
     *   only possible behaviour is "the pinned source or nothing", which is
     *   still a correct outcome — just a worse one.
     */
    suspend fun resolve(
        configId: String,
        trackId: String,
        target: TrackMatcher.Target,
        pickedMix: String? = null,
    ): SourceStream? {
        val request = requestForNow()
        val active = SourceRegistry.activeForPlayback()
        // A pin identifies where the row originally came from; it does not
        // override the source switch. Looking the instance up directly used to
        // reopen disabled JioSaavn/addon tracks already sitting in the queue.
        // Resolve the pin only from the enabled list so Off means off for both
        // newly matched tracks and source-backed rows queued earlier.
        val pinned = active.firstOrNull { it.configId == configId }

        // The upgrade path: with lossless asked for and the pinned source
        // unable to serve it, anything ranked above it that can is worth
        // asking first. This is the whole reason the list is ordered — it is
        // what makes "my own FLAC of this, if I have one, else stream it"
        // expressible.
        // A row picked by hand is not up for substitution — see [MIX_PARAM].
        val picked = pickedMix != null && pinned is AddonSource
        if (!picked && request is StreamRequest.Lossless && pinned?.kind?.canServeLossless != true) {
            // Ranked-above sources asked in parallel, not walked
            // serially: a slow first source used to eat the whole
            // start budget while a fast second source waited
            // unasked. Rank still decides among answers in hand;
            // a lower-ranked lossless answer gets a short grace
            // for a higher-ranked one, then plays.
            val above = rankedAbove(configId, active)
                .filter { it.kind.canServeLossless }
            if (above.isNotEmpty()) {
                val upgraded = coroutineScope {
                    val deferred = above.map { source ->
                        async(Dispatchers.IO) {
                            source to matchAndStream(source, target, request)
                        }
                    }
                    var best: Pair<MusicSource, SourceStream>? = null
                    var bestRank = Int.MAX_VALUE
                    val deadline = System.currentTimeMillis() + 12_000L
                    val pending = deferred.toMutableList()
                    while (pending.isNotEmpty()) {
                        val waitMs = if (best == null) {
                            (deadline - System.currentTimeMillis())
                                .coerceAtLeast(0L)
                        } else {
                            LosslessPolicy.SOURCE_ORDER_GRACE_MS
                        }
                        if (waitMs <= 0L) break
                        val done = withTimeoutOrNull(waitMs) {
                            select<Pair<MusicSource, SourceStream?>> {
                                pending.forEach { d ->
                                    d.onAwait { it }
                                }
                            }
                        } ?: break
                        pending.removeAll { it.isCompleted }
                        val (source, stream) = done
                        // Only genuinely lossless is an upgrade; a
                        // transcode settle-for falls through to the
                        // pinned source, as before.
                        if (stream != null &&
                            stream.format.isLossless == true &&
                            tierAllowsNow(stream.format)
                        ) {
                            val rank = above.indexOf(source)
                            if (rank < bestRank) {
                                bestRank = rank
                                best = source to stream
                            }
                            if (bestRank == 0) break
                        }
                    }
                    pending.forEach { it.cancel() }
                    best
                }
                if (upgraded != null) {
                    TrackLog.d(TAG, "lossless upgrade: '${target.title}' served by ${upgraded.first.displayName}")
                    return upgraded.second
                }
            }
        }

        if (pinned != null) {
            attempt(pinned) {
                if (picked) {
                    (pinned as AddonSource).stream(trackId, request, stereoOnly = pickedMix == MIX_STEREO)
                } else {
                    pinned.stream(trackId, request)
                }
            }
                // A pinned lossless source asked for "best" on a High
                // connection still answers FLAC; the gate refuses it
                // and the lossy fallbacks below serve instead.
                ?.takeIf {
                    gateAllows(it.format, losslessAllowedNow()) &&
                        // A hand-picked addon row is explicit choice;
                        // every other pinned stream obeys the tier cap.
                        (picked || tierAllowsNow(it.format))
                }
                ?.let {
                    return it.copy(sourceConfigId = pinned.configId)
                        .withTruthfulLabel(
                            pinned.displayName,
                            fromExtension = pinned.isExternalSource(),
                        )
                }
        }

        // Last resort. A track whose own source is down is still a track the
        // user asked for, and another source having it is not unlikely — this
        // is the difference between a dead server skipping the queue forward
        // and a dead server being invisible.
        //
        // Not YouTube, though, for a row picked from the Addons search: its
        // Opus is a lesser copy of a different upload, and the listener chose
        // this addon's precisely to not be hearing it — see [MIX_PARAM].
        // A hand-picked addon row is strict: the row chosen, or
        // an honest failure. Substituting another source's copy
        // (not only YouTube's) silently played a different
        // rendition than the one picked.
        if (picked) return null
        val fallbacks = active.filterNot {
            it.configId == configId || (pickedMix != null && it.kind == SourceKind.YOUTUBE)
        }
        val (fallbackSource, stream) = bestAcross(
            fallbacks, target, request,
            accept = { _, candidate ->
                gateAllows(candidate.format, losslessAllowedNow()) &&
                    tierAllowsNow(candidate.format)
            },
        ) ?: return null
        TrackLog.d(TAG, "fallback: '${target.title}' served by ${fallbackSource.displayName}")
        return stream
    }

    /**
     * The stream for a YouTube track from a source the user ranked above
     * YouTube, or null when none of them has the recording.
     *
     * A YouTube track keeps its bare video id rather than a
     * [SourceRegistry.trackKey] — see [YouTubeSource] for why — so it reaches
     * playback as `bitchord://watch?v=…` and never passes through [resolve].
     * Without this, ordering a source above YouTube did nothing for anything
     * *queued* from YouTube: the library, a playlist, radio, the home feed —
     * which is very nearly everything. The list said "prefer my server" and
     * only search results honoured it.
     *
     * The match is the same strict one [resolve] uses, for the same reason:
     * this substitutes something else for the track the user picked, and a
     * loose match plays the wrong song under the right title.
     *
     * Every ranked source is asked at once and the first playable answer is
     * taken — see [bestAcross]. This is the latency-critical half of the pair:
     * it is racing YouTube's own walk, and a stream that arrives after that race
     * is lost cannot start a track. The unhurried half is [upgradeFor], which
     * runs with sound already playing and is where a slow source's better answer
     * gets its hearing.
     */
    suspend fun substituteForYouTube(
        target: TrackMatcher.Target,
        trackIdHint: String? = null,
    ): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        // The unified resolver: every enabled source in parallel, the
        // same pipeline the download picker lists candidates from.
        // Lossless sources are searched only when the active network
        // allows them; on mobile data = High this is JioSaavn only.
        val timeoutMs = if (losslessAllowedNow()) losslessUpgradeBudgetMs() else 2_000L
        val best = resolveBestLossless(
            target = target,
            timeoutMs = timeoutMs,
            trackIdHint = trackIdHint,
            allowLossy = true,
        )
        if (best != null) {
            TrackLog.d(
                TAG,
                "substituted: '${target.title}' served by ${best.sourceName ?: "Provider"} " +
                    "over YouTube at ${best.format.summary}",
            )
        }
        return best
    }

    /**
     * The reliable last rung for a source-backed queue item whose chosen stream
     * failed in the player.
     *
     * Unlike [resolve], this asks only YouTube. The failed addon/JioSaavn source
     * must not get another chance to return the identical URL, and unlike
     * [substituteForYouTube] this starts with metadata rather than an existing
     * YouTube video id, so it first finds the matching YouTube Music row.
     */
    suspend fun youtubeFallback(target: TrackMatcher.Target): SourceStream? {
        if (!AppSettings.enableYouTubeMusic.value) return null
        if (target.title.isBlank() || target.isVideo) return null
        val youtube = SourceRegistry.activeForPlayback()
            .firstOrNull { it.kind == SourceKind.YOUTUBE }
            ?: return null
        return matchAndStream(
            source = youtube,
            target = target,
            request = StreamRequest.Best,
            strictLength = target.durationSec != null,
            requireSharedArtist = true,
        )?.also {
            TrackLog.d(TAG, "YouTube fallback matched '${target.title}' after its higher-quality source failed")
        }
    }

    /**
     * The copy of [target] held by a source quick enough to ask about *before*
     * the track is played — or null when no such source is enabled, or none of
     * them has it.
     *
     * This is the same substitution [substituteForYouTube] makes, moved earlier.
     * The difference is only which sources are asked: [SourceKind.worthPrefetching]
     * narrows it to the ones that answer in a round trip rather than in ten
     * seconds, because this runs speculatively for a track nobody has reached
     * yet and a slow lookup would still be going when they did.
     *
     * ### What the caller must do with the answer
     *
     * Pin it. A returned stream is only useful if the *same* stream is what
     * playback goes on to open, and the caller is expected to record it with
     * [StreamChoice][com.music.bitchord.playback.StreamChoice] before caching a
     * byte of it. Without that, playback re-runs the race, may land on a
     * different source, and writes a second file into the cache entry the warm
     * one already half-filled — which is the exact corruption
     * [StreamChoice] exists to prevent, arrived at from a new direction.
     *
     * Returning null is not a failure and needs no handling beyond falling back
     * to YouTube, which is what the caller would have done anyway: nothing has
     * been pinned, so the ordinary resolve at playback time is untouched.
     */
    suspend fun prefetchSubstitute(target: TrackMatcher.Target): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        val active = SourceRegistry.activeForPlayback()
        val quick = sourcesAheadOfYouTube(active).filter { it.kind.worthPrefetching }
        if (quick.isEmpty()) return null
        val (source, stream) = bestAcross(
            quick, target, requestForNow(),
            accept = { _, candidate ->
                gateAllows(candidate.format, losslessAllowedNow()) &&
                    tierAllowsNow(candidate.format)
            },
        ) ?: return null
        TrackLog.d(
            TAG,
            "warmed: '${target.title}' from ${source.displayName} at ${stream.format.summary}",
        )
        return stream
    }

    /**
     * A stream that genuinely satisfies the current request, for a track that
     * is already playing on one that doesn't — or null if there isn't one.
     *
     * The same search as [substituteForYouTube] with two differences, both of
     * which are only affordable because sound is already coming out:
     *
     *  - Every module *within* a source is waited for, including the one the
     *    live path gave up on to get playback started (`waitForAll`). That
     *    module is frequently the point: dropping it is what left the listener
     *    on a stream from whoever happened to be quick.
     *  - A result that isn't lossless is still worth having when it is
     *    audibly better than what is playing — see [worthSwapping]. Refusing
     *    those outright is what left a track on YouTube's 160kbps Opus while
     *    a 320kbps AAC from a module sat in hand, unused, because it wasn't
     *    the FLAC that had been asked for.
     *  - Every source is asked, not only the ones that can serve lossless. That
     *    follows from the bullet above: once a lossy stream can win, a lossy
     *    *source* has to be allowed to offer one.
     *
     * Where it matches [substituteForYouTube] exactly is in taking the first
     * answer that clears the bar rather than the best of all of them — see
     * [bestAcross]. The bar here is [worthSwapping] rather than "satisfies the
     * request", and it is a high one: anything clearing it is lossless, or a
     * gain of [UPGRADE_MIN_GAIN_KBPS] over what the listener is hearing. Holding
     * such a stream back to see whether a slower source can do better trades a
     * certain improvement now for a possible improvement later, and "later" here
     * was measured at thirteen seconds.
     *
     * The cost of that choice is real and worth naming: a slow source holding a
     * FLAC can lose to a fast one holding a 320kbps AAC, and the track then
     * plays lossy for the rest of its length, because [QualityUpgrade][com.music.bitchord.playback.QualityUpgrade]
     * marks a track asked once the answer is yes. It is the same trade the live
     * path makes, made for the same reason.
     *
     * [target] must carry the runtime of the track *actually playing* — see
     * [matchAndStream]'s use of it. Swapping the audio under a listener is
     * only defensible when the replacement is the same recording, and length
     * is the check that a title cannot fake.
     *
     * @param playing what the listener is hearing now, so a lossy candidate
     *   can be judged against it rather than against the request. Null means
     *   unknown, and an unknown floor is treated as one nothing lossy clears:
     *   a swap that might be a downgrade is worse than no swap at all.
     * @param servedBy the [MusicSource.configId] already serving the track, if
     *   known. Asking it again is wasted: the same source, asked the same
     *   query at the same tier, is deterministic and can only reproduce the
     *   stream already playing — which [worthSwapping] would reject anyway,
     *   but not before spending a search and a stream call on it. See the
     *   'isn't worth swapping ... off' log line this was written to stop.
     */
    suspend fun upgradeFor(
        target: TrackMatcher.Target,
        playing: StreamFormat? = null,
        servedBy: String? = null,
        trackIdHint: String? = null,
    ): SourceStream? = upgradeCandidates(target, playing, servedBy, trackIdHint).firstOrNull()

    /**
     * The format picker's cached candidates as playback may reuse
     * them: worth swapping to, same recording, one per URL. Pure,
     * so the picker-matching path is testable without sources.
     */
    internal fun cachedPickerCandidates(
        cached: List<SourceStream>,
        playing: StreamFormat?,
        target: TrackMatcher.Target,
        prefersHiRes: Boolean = prefersHiResNow(),
    ): List<SourceStream> = tierOrdered(
        cached.filter {
            worthSwapping(it.format, playing) &&
                !LosslessPolicy.durationSeverelyMismatched(
                    it.durationSec, target.durationSec,
                )
        },
        prefersHiRes,
    ).distinctBy { it.url }

    /**
     * [upgradeFor]'s ranked candidate list, best first.
     *
     * The audition used to get exactly one candidate: when it failed
     * (dead signed URL, wrong cut, decoder handed Opus) the whole
     * upgrade was abandoned even though the resolver had already
     * ranked working FLAC from the next provider behind it. The
     * caller auditions these in order — see
     * [LosslessPolicy.auditionOrder] — so one provider's dead URL
     * falls through to the next instead of ending the upgrade.
     *
     * [trackIdHint] is the playing track's video id, the same hint
     * the download sheet passes: extension hooks key catalogue
     * lookups off it, and playback asking without it got emptier
     * answers than the sheet for the same track.
     *
     * [onDiagnostic] receives the exact probe/gate reason when
     * candidates are refused, for the Audio Pipeline status line.
     */
    suspend fun upgradeCandidates(
        target: TrackMatcher.Target,
        playing: StreamFormat? = null,
        servedBy: String? = null,
        trackIdHint: String? = null,
        onDiagnostic: ((String) -> Unit)? = null,
        onStage: ((String) -> Unit)? = null,
        onProviderDiagnostics: ((List<String>) -> Unit)? = null,
    ): List<SourceStream> {
        if (target.title.isBlank() || target.isVideo) return emptyList()
        // Providers playback will not ask, named on every
        // path (gate-closed, picker-cache reuse, fresh
        // search, settled-empty): playbackExclusionReasons
        // existed but nothing called it, so an excluded
        // provider was a silent gap in every diagnostic.
        val exclusions = playbackExclusionReasons()
        val emitDiagnostics: ((List<String>) -> Unit)? =
            onProviderDiagnostics?.let { callback ->
                { lines: List<String> ->
                    callback((lines + exclusions).distinct())
                }
            }
        if (!losslessAllowedNow()) {
            val gateReason = AppSettings.losslessGateClosedReason()
                ?.removePrefix("Fallback reason: ")
                ?: "lossless gate: active network is not Lossless (or Lossless streaming is off)"
            onDiagnostic?.invoke(
                if (exclusions.isEmpty()) {
                    gateReason
                } else {
                    gateReason + "; " + exclusions.joinToString("; ")
                },
            )
            emitDiagnostics?.invoke(emptyList())
        } else {
            // The format picker's own answer, reused verbatim: same
            // provider resolution, query, headers, cookies and
            // User-Agent that just listed working FLAC in Select
            // Audio Format & Size, cached by the picker (and by the
            // opening race) in the shared 15-minute cache. Playback
            // used to ignore that cache here and re-search from
            // scratch — through a contended extension JS thread —
            // while the identical candidate sat resolved. The gate
            // above is what allows reuse; on a non-lossless
            // connection this branch never runs.
            // Same duration slack the picker-cache re-arm used
            // to prove this candidate exists: the narrow
            // upgrade slack here made the re-armed hunt miss
            // the exact row that re-armed it and re-search
            // (429/cooldown) instead of auditioning it.
            val cached = cachedPickerCandidates(
                getCachedUMtifyStreams(
                    target,
                    durationSlackSec = TrackMatcher.DURATION_LIMIT_SEC,
                ),
                playing, target,
            )
            if (cached.isNotEmpty()) {
                onStage?.invoke(
                    "Searching lossless... reusing format-picker " +
                        "${cached.first().sourceName ?: "source"} " +
                        cached.first().format.summary,
                )
                TrackLog.d(
                    TAG,
                    "upgrade reusing ${cached.size} cached format-picker candidate(s) " +
                        "for '${target.title}'",
                )
                emitDiagnostics?.invoke(
                    cached.groupBy { it.sourceName ?: "Source" }.map { (label, streams) ->
                        providerOutcomeText(label, streams, null, done = true,
                            timedOut = false, timeoutMs = 0L)
                    },
                )
                // Cached-only while the cache holds candidates:
                // a candidate that fails its audition is evicted
                // and tombstoned (evictCachedCandidate), so the
                // next attempt's cache read misses it and falls
                // through to the fresh search below instead of
                // re-auditioning the dead URL every attempt.
                return cached.map {
                    it.copy(headers = withPlaybackHeaders(it.headers))
                }
            }
        }
        // The unified resolver, with the full background budget. A
        // candidate is worth swapping to when it clears
        // [worthSwapping]; candidates are already probe-verified and
        // severe-duration-checked, and the pre-swap audition measures
        // the actual file before anything is cut. The old path's
        // strict-length/shared-artist pre-filters are gone: they
        // silently discarded exactly the FLAC candidates the download
        // picker listed for the same track.
        val candidates = resolveLosslessCandidates(
            target = target,
            timeoutMs = losslessUpgradeBudgetMs(),
            purpose = LosslessPurpose.PLAYBACK,
            trackIdHint = trackIdHint,
            servedBy = servedBy,
            allowLossy = true,
            onDiagnostic = onDiagnostic,
            onStage = onStage,
            // The picker asks sources in error cooldown and lists
            // their FLAC; Stage 2 excluding them for 5 minutes
            // after a transient Stage 1 error is how a track stayed
            // on AAC with near-zero network while the sheet showed
            // working Qobuz. Same providers as the picker, here.
            includeCooldownSources = true,
            onProviderDiagnostics = emitDiagnostics,
        )
        val ranked = tierOrdered(
            candidates.map { it.stream }.filter { worthSwapping(it.format, playing) },
        ).distinctBy { it.url }
        val best = ranked.firstOrNull()
        if (best != null && (best.format.isLossless == true || best.format.isDolbyAtmos)) {
            rememberUMtifyStream(target.title, target.artist, best)
        }
        if (best != null) {
            TrackLog.d(
                TAG,
                "upgrade found: '${target.title}' at ${best.format.summary} " +
                    "from ${best.sourceName ?: "Source"} (${ranked.size} candidate(s))",
            )
        } else if (candidates.isEmpty()) {
            onDiagnostic?.invoke(
                "no lossless candidate from any enabled source in budget" +
                    if (exclusions.isEmpty()) {
                        ""
                    } else {
                        "; " + exclusions.joinToString("; ")
                    },
            )
        } else if (ranked.isEmpty()) {
            onDiagnostic?.invoke(
                if (!prefersHiResNow()) {
                    "only 24-bit Hi-Res available; Lossless (16-bit) is selected"
                } else {
                    "lossless candidates found but none worth swapping to"
                },
            )
        }
        return ranked
    }

    /**
     * The format picker's cached candidates as Stage 3 may reuse
     * them: genuine 24-bit Hi-Res, same recording, one per URL.
     * Pure, so the picker-matching path is testable without sources.
     */
    internal fun cachedHiResCandidates(
        cached: List<SourceStream>,
        target: TrackMatcher.Target,
    ): List<SourceStream> = cached
        .filter {
            LosslessPolicy.is24BitHiRes(it.format) &&
                !LosslessPolicy.durationSeverelyMismatched(
                    it.durationSec, target.durationSec,
                )
        }
        .distinctBy { it.url }

    /**
     * The picker cache's 24-bit candidates for [target] right
     * now — Stage 3's immediate first check, and the evidence
     * that re-arms a no-candidate settle when the picker lists
     * a 24-bit row after the first hunt missed it.
     */
    /**
     * The picker cache's lossless candidates for [target]
     * right now, tier-ordered against [playing] — the
     * evidence that re-arms a settled Stage 2 when the
     * picker lists FLAC after the first hunt gave up, so a
     * found lossless file actually streams instead of only
     * sitting in the sheet while lossy keeps playing.
     */
    fun cachedLosslessCandidatesNow(
        target: TrackMatcher.Target,
        playing: StreamFormat?,
    ): List<SourceStream> = cachedPickerCandidates(
        getCachedUMtifyStreams(
            target,
            durationSlackSec = TrackMatcher.DURATION_LIMIT_SEC,
        ),
        playing,
        target,
    ).filter { it.format.isLossless == true }

    fun cachedHiResCandidatesNow(
        target: TrackMatcher.Target,
    ): List<SourceStream> = cachedHiResCandidates(
        getCachedUMtifyStreams(
            target,
            durationSlackSec = TrackMatcher.DURATION_LIMIT_SEC,
        ),
        target,
    )

    /**
     * Ranked 24-bit Hi-Res candidates for the silent Stage 3 check,
     * best first, for audition fall-through.
     *
     * The shared picker cache answers first — the exact
     * `Lossless FLAC · NetEase…` candidate Select Audio Format &
     * Size just listed, with the same provider resolution, query,
     * headers, cookies and User-Agent — and only a cache with no
     * 24-bit candidate earns a fresh search. That search is the
     * unified resolver in Hi-Res-only mode: 16-bit answers do not
     * settle it (settling on the tier already playing is Stage 2's
     * job, already done), so a slow Hi-Res provider gets the whole
     * [timeoutMs] slice of the Stage 3 window instead of losing to
     * the ready 16-bit grace. Nothing here delays the 16-bit
     * stream, which is already audible before Stage 3 starts.
     *
     * Callers gate on [stage3AllowedNow] before asking; the gate
     * is rechecked here so no path can search lossless sources on
     * a metered or non-lossless connection by forgetting to.
     */
    suspend fun hiResUpgradeCandidates(
        target: TrackMatcher.Target,
        playing: StreamFormat?,
        trackIdHint: String? = null,
        timeoutMs: Long,
        onDiagnostic: ((String) -> Unit)? = null,
        onStage: ((String) -> Unit)? = null,
        onProviderDiagnostics: ((List<String>) -> Unit)? = null,
    ): List<SourceStream> {
        if (target.title.isBlank() || target.isVideo) return emptyList()
        if (!stage3AllowedNow(playing)) {
            onDiagnostic?.invoke(
                "hi-res gate: Stage 3 needs unmetered Wi-Fi, a Lossless " +
                    "ceiling and the Hi-Res tier",
            )
            return emptyList()
        }
        val cached = cachedHiResCandidatesNow(target)
        if (cached.isNotEmpty()) {
            onStage?.invoke(
                "Hi-Res check: reusing format-picker " +
                    "${cached.first().sourceName ?: "source"} " +
                    cached.first().format.summary,
            )
            TrackLog.d(
                TAG,
                "stage 3 reusing ${cached.size} cached format-picker " +
                    "24-bit candidate(s) for '${target.title}'",
            )
            onProviderDiagnostics?.invoke(
                cached.groupBy { it.sourceName ?: "Source" }.map { (label, streams) ->
                    providerOutcomeText(label, streams, null, done = true,
                        timedOut = false, timeoutMs = 0L)
                },
            )
            return cached.map { it.copy(headers = withPlaybackHeaders(it.headers)) }
        }
        if (timeoutMs <= 0L) {
            onDiagnostic?.invoke("no 24-bit candidate in format-picker cache")
            return emptyList()
        }
        val candidates = resolveLosslessCandidates(
            target = target,
            timeoutMs = timeoutMs,
            wantsAtmos = false,
            purpose = LosslessPurpose.PLAYBACK,
            trackIdHint = trackIdHint,
            allowLossy = false,
            onDiagnostic = onDiagnostic,
            onStage = onStage,
            // Same providers as the picker, cooldown included —
            // Stage 3 excluding a source the sheet lists is how a
            // track would stay 16-bit under a listed 24-bit row.
            includeCooldownSources = true,
            hiResOnly = true,
            onProviderDiagnostics = onProviderDiagnostics,
        )
        val ranked = candidates
            .map { it.stream }
            .filter {
                LosslessPolicy.is24BitHiRes(it.format) &&
                    sameRecordingAs(it.durationSec, target.durationSec)
            }
            .distinctBy { it.url }
        val best = ranked.firstOrNull()
        if (best != null) {
            rememberUMtifyStream(target.title, target.artist, best)
            TrackLog.d(
                TAG,
                "stage 3 found: '${target.title}' at ${best.format.summary} " +
                    "from ${best.sourceName ?: "Source"} " +
                    "(${ranked.size} candidate(s))",
            )
        } else if (candidates.isEmpty()) {
            onDiagnostic?.invoke("no 24-bit Hi-Res candidate from any enabled source")
        }
        return ranked
    }

    // ── Unified lossless candidate resolution ─────────────────────────────
    //
    // One pipeline for playback and the download picker. They used to be
    // three: the picker queried addon download streams plus *both*
    // extension hooks with 7.5s budgets and no duration check, while
    // playback's opening race queried no extensions at all (4.5s cap)
    // and its second look queried only the audio hook, strictly
    // length/artist filtered, inside a budget the opening race and the
    // duration settle had already eaten. A track could list working
    // 24-bit FLAC in the download sheet and stay on JioSaavn AAC for
    // its whole length. Now both paths build the same provider jobs —
    // same extension invocation, same metadata query, same stream URL
    // extraction, same headers — and differ only in which enabled
    // toggles admit a provider and in what they do with the answers
    // (picker: list them all; playback: pick the best healthy one).

    enum class LosslessPurpose { PLAYBACK, DOWNLOAD }

    /** The metadata query every extension hook is asked with, both paths. */
    internal fun trackInfoFor(target: TrackMatcher.Target, trackIdHint: String? = null): TrackInfo {
        val cleanTitle = LosslessAudioProvider.cleanTrackTitle(target.title)
        val cleanArtist = LosslessAudioProvider.primaryArtistName(
            LosslessAudioProvider.cleanTrackTitle(target.artist),
        )
        return TrackInfo(
            id = target.isrc ?: trackIdHint
                ?: "${cleanTitle.lowercase()}|${cleanArtist.lowercase()}",
            // The same URI the trackinfo hook and playback events
            // carry, so an extension keying its own cache by track
            // URI (Lossless FLAC's track-info book) hits.
            uri = trackIdHint?.takeIf { it.isNotBlank() }
                ?.let { "umtify:track:$it" } ?: "",
            title = cleanTitle.ifBlank { target.title },
            artist = cleanArtist.ifBlank { target.artist },
            artists = target.artist.split(',', '&').map { it.trim() }
                .filter { it.isNotBlank() }.ifEmpty { listOf(target.artist) },
            album = target.album.orEmpty(),
            durationMs = (target.durationSec ?: 0) * 1000L,
            isrc = target.isrc,
            matchToleranceSec = lengthToleranceSec(),
            isVideo = target.isVideo,
        )
    }

    /**
     * One candidate with its truthful display label and codec,
     * resolved from the metadata it already carries. Every wrap
     * site that hands a candidate to playback/the picker goes
     * through here so the pill, pipeline and sheet can never
     * disagree — and never blank to "Unknown" while a provider
     * is named by the source, the stated upstream, or the URL
     * host:
     *
     *  - built-in JioSaavn reads "JioSaavn", an extension/addon
     *    handing over the same saavncdn rendition reads
     *    "JioSaavn (Ext)", and its `mp4` container is named the
     *    AAC codec actually inside it (the decoder measures AAC;
     *    a candidate claiming `mp4` failed the pill's codec-match
     *    check and its name was discarded as "Unknown");
     *  - a lossy rendition never carries "Lossless FLAC"/"Hi-Res"
     *    format words, and a genuine lossless one keeps its name.
     */
    /** Addons/modules/extensions are external: their JioSaavn is "(Ext)". */
    private fun MusicSource.isExternalSource(): Boolean = kind in setOf(
        SourceKind.ADDON, SourceKind.EXTENSION,
        SourceKind.MODULE, SourceKind.CUSTOM_MODULE,
    )

    internal fun SourceStream.withTruthfulLabel(
        fallbackName: String?,
        fromExtension: Boolean = false,
    ): SourceStream {
        val provider = SourceLabels.providerFromUrl(url)
        val truthfulFormat = if (provider == "JioSaavn" &&
            format.normalizedCodec in setOf("mp4", "m4a", "mp4a", "mp4a-latm", null)
        ) {
            format.copy(codec = "aac")
        } else {
            format
        }
        return copy(
            format = truthfulFormat,
            sourceName = SourceLabels.resolveDisplaySourceName(
                raw = sourceName?.takeIf { it.isNotBlank() } ?: fallbackName,
                isLossless = truthfulFormat.isLossless,
                url = url,
                fromExtension = fromExtension,
                fallback = fallbackName,
            ),
        )
    }

    /**
     * The lossless codec a URL path positively names, or null.
     * An unstated-codec lossless candidate is stamped with this
     * before any generic FLAC fallback, so an ALAC/WAV file is
     * never relabelled `flac`.
     */
    /**
     * URL path as codec inference sees it: query, fragment and
     * matrix params stripped, trailing slash trimmed, lowercased.
     * `track.flac#t=0`, `track.flac;download=1` and `track.flac/`
     * name FLAC just as plainly as `track.flac?sig=1`. A filename
     * hiding in the query (`/download?file=track.flac`) is not a
     * signal and stays unstated.
     */
    internal fun urlPathLower(url: String): String =
        url.substringBefore('?').substringBefore('#')
            .substringBefore(';').trimEnd('/')
            .lowercase(java.util.Locale.ROOT)

    internal fun losslessCodecFromUrl(url: String): String? {
        val path = urlPathLower(url)
        return when {
            path.endsWith(".alac") -> "alac"
            path.endsWith(".wav") -> "wav"
            path.endsWith(".aiff") -> "aiff"
            path.endsWith(".flac") || path.contains("/flac") ||
                path.contains("flac/") -> "flac"
            else -> null
        }
    }

    /** Headers a candidate is opened with: the provider's own, plus a UA. */
    /**
     * Download/playback parity for one candidate about to be opened
     * by the player: downloads force https and add a browser UA
     * when absent (Downloader), playback used to open stream.url
     * as-is — an http:// or UA-less extension/JioSaavn URL that
     * downloaded fine then died in the player. Applied at every
     * resolver serve path; data: manifests pass through unchanged.
     */
    internal fun playbackStream(stream: SourceStream): SourceStream =
        stream.copy(
            url = LosslessAudioProvider.forceHttps(stream.url),
            headers = withPlaybackHeaders(stream.headers),
        )

    internal fun withPlaybackHeaders(headers: Map<String, String>): Map<String, String> =
        if (headers.any { it.key.equals("User-Agent", ignoreCase = true) }) {
            headers
        } else {
            headers + ("User-Agent" to LosslessAudioProvider.BROWSER_USER_AGENT)
        }


    /**
     * The codec a base64 DASH manifest's `codecs` attribute names
     * (`fLaC`, `mp4a.40.2`, `alac`), or null when it names none.
     */
    internal fun manifestCodec(manifestBase64: String?): String? {
        val mpd = manifestBase64?.let {
            runCatching {
                String(java.util.Base64.getMimeDecoder().decode(it))
            }.getOrNull()
        } ?: return null
        val codecs = Regex("codecs\\s*=\\s*\"([^\"]+)\"")
            .find(mpd)?.groupValues?.get(1)?.lowercase(java.util.Locale.ROOT)
            ?: return null
        return when {
            codecs.contains("flac") -> "flac"
            codecs.contains("alac") -> "alac"
            codecs.contains("mp4a") || codecs.contains("aac") -> "aac"
            codecs.contains("opus") -> "opus"
            else -> null
        }
    }

    /**
     * The codec an `audio.source` answer is carrying, inferred the
     * same way the download sheet's `draftFromStream` infers it.
     * Playback used to default a missing codec to "aac", so a FLAC
     * stream whose extension omitted the codec field was classified
     * lossy and filtered out of the upgrade — while the sheet, which
     * infers from the URL, listed the identical stream as FLAC.
     * A stated codec wins, normalised (`FLAC`, `audio/flac`,
     * `flac-16` all mean flac); otherwise the mime type, the URL and
     * a manifest decide, and only a stream with no lossless signal
     * at all defaults to aac.
     */
    internal fun inferExtensionCodec(
        stream: com.music.bitchord.extensions.AudioStream,
        url: String,
    ): String {
        val stated = stream.codec?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        val mime = stream.mimeType?.lowercase(java.util.Locale.ROOT).orEmpty()
        val path = urlPathLower(url)
        val mp4Container = stated.contains("mp4") || stated == "m4a" ||
            mime.contains("mp4") || path.endsWith(".mp4") ||
            path.endsWith(".m4a")
        return when {
            // A stated codec wins over mime/path guesses.
            stated.contains("alac") -> "alac"
            stated.contains("wav") -> "wav"
            stated.contains("aiff") -> "aiff"
            stated.contains("flac") -> "flac"
            // A stated non-codec ("unknown", "audio", "stream")
            // is unstated: it must not override a .flac URL. A
            // stated real codec still wins over the path.
            stated.isNotBlank() && stated != "lossless" &&
                stated !in setOf(
                    "unknown", "audio", "stream", "file", "bin",
                    "binary", "media",
                ) &&
                !stated.startsWith("hi-res") && !stated.startsWith("hires") &&
                !stated.contains("mp4") && stated != "m4a" ->
                stated.substringAfterLast('/')
            // Then mime, then URL: "lossless" alone, a manifest,
            // or a stated bit depth must not stamp `flac` over an
            // ALAC/WAV answer whose mime or URL already named it.
            mime.contains("alac") || path.endsWith(".alac") -> "alac"
            mime.contains("wav") || path.endsWith(".wav") -> "wav"
            mime.contains("aiff") || path.endsWith(".aiff") -> "aiff"
            mime.contains("flac") || path.endsWith(".flac") ||
                path.contains("/flac") || path.contains("flac/") -> "flac"
            // ALAC lives in an mp4/m4a container; a lossless
            // claim with stated depth in that container is ALAC.
            mp4Container && (stated == "lossless" ||
                stated.startsWith("hi-res") || stated.startsWith("hires") ||
                (stream.bitDepth ?: 0) >= 16) -> "alac"
            // The mp4/m4a container JioSaavn (and most AAC
            // catalogues) serve: the codec inside is AAC, and
            // naming the container instead failed the pill's
            // codec-match check against measured AAC.
            mp4Container -> "aac"
            // A DASH manifest names its codec in the codecs
            // attribute when it names one; the dash-flac contract
            // is FLAC only when nothing contradicts it.
            stream.manifest != null && manifestCodec(stream.manifest) != null ->
                manifestCodec(stream.manifest)!!
            // Codec truth: a lossless/hi-res tier claim or a stated
            // bit depth alone never stamps `flac` — the codec is
            // unstated, so the candidate is claimed-lossless
            // ("lossless"), and ALAC/WAV/unknown files keep their
            // honest label until the decoder measures them.
            stated == "lossless" || stated.startsWith("hi-res") ||
                stated.startsWith("hires") -> "lossless"
            stream.bitDepth != null && (stream.bitDepth ?: 0) >= 16 -> "lossless"
            else -> "aac"
        }
    }

    /** An `audio.source` answer as a candidate stream — shared conversion. */
    internal fun extensionAudioCandidate(
        ext: com.music.bitchord.extensions.InstalledExtension,
        stream: com.music.bitchord.extensions.AudioStream,
        target: TrackMatcher.Target,
    ): SourceStream? {
        // Belt to the ExtensionManager gate: conversion is the one
        // ingress every extension candidate crosses, so a wrong-track
        // answer is refused here however it was obtained.
        if (ExtensionIdentity.rejectionReason(
                ExtensionIdentity.claimOf(stream), trackInfoFor(target),
            ) != null
        ) {
            return null
        }
        val url = LosslessAudioProvider.forceHttps(stream.url.ifBlank {
            stream.manifest?.let { "data:application/dash+xml;base64,$it" }.orEmpty()
        })
        if (url.isBlank()) return null
        val codec = inferExtensionCodec(stream, url)
        return SourceStream(
            url = url,
            format = StreamFormat(
                codec = codec,
                kbps = stream.bitrateKbps,
                bitDepth = stream.bitDepth,
                sampleRateHz = stream.sampleRate,
                // Stated exact size rides with the candidate so
                // playback telemetry can derive the real compressed
                // bitrate for this exact stream.
                sizeBytes = stream.sizeBytes,
            ),
            headers = withPlaybackHeaders(stream.headers),
            // Stated duration or unknown — never the target's, which
            // made every downstream duration check tautological.
            durationSec = stream.durationMs?.let { (it / 1000L).toInt() },
            // Stated expiry bounds cache reuse (audio.expires).
            expiresAtMs = stream.expiresInMs?.let {
                System.currentTimeMillis() + it
            },
            sourceConfigId = "ext:${ext.id}",
            // Carry the stated container mime through: a DASH/HLS
            // answer (incl. inline data: manifest) must be declared
            // to Media3, not sniffed as progressive audio.
            mimeType = stream.mimeType?.takeIf { it.isNotBlank() }
                ?: if (url.startsWith("data:application/dash+xml")) {
                    "application/dash+xml"
                } else {
                    null
                },
            // Display name only: a lossy answer from an extension
            // named "Lossless FLAC" must not carry those words —
            // and a saavncdn answer is "JioSaavn (Ext)", never
            // blank/"Unknown" while its URL names the provider.
            sourceName = SourceLabels.resolveDisplaySourceName(
                raw = stream.source?.takeIf { it.isNotBlank() } ?: ext.manifest.name,
                isLossless = StreamFormat(codec = codec).isLossless,
                url = url,
                fromExtension = true,
                fallback = "Extension",
            ),
        )
    }

    /** `download.source` answers as candidate streams — shared conversion. */
    internal fun extensionDownloadCandidates(
        ext: com.music.bitchord.extensions.InstalledExtension,
        files: List<com.music.bitchord.extensions.DownloadFile>,
        target: TrackMatcher.Target,
    ): List<SourceStream> = files.filter { file ->
        ExtensionIdentity.rejectionReason(
            ExtensionIdentity.claimOf(file), trackInfoFor(target),
        ) == null
    }.mapNotNull { file ->
        val lossless = file.format in setOf("flac", "dash-flac", "alac", "wav", "lossless")
        // m4a/aac/mp3/opus files from a "Lossless FLAC" hook are
        // lossy rows; only its flac/alac/wav files keep the name.
        // A saavncdn file is "JioSaavn (Ext)" from its URL host
        // even when the hook named no upstream.
        val sourceName = SourceLabels.resolveDisplaySourceName(
            raw = file.provider?.takeIf { it.isNotBlank() } ?: ext.manifest.name,
            isLossless = lossless,
            url = file.url,
            fromExtension = true,
            fallback = "Extension",
        )
        fun candidate(url: String, codec: String) = SourceStream(
            url = LosslessAudioProvider.forceHttps(url),
            format = StreamFormat(
                codec = codec,
                // Never stamp a fabricated 320 kbps on a lossy file
                // whose bitrate nobody stated; unknown stays unknown
                // until size/duration or the stream itself measures it.
                kbps = file.bitrateKbps,
                // Stated depth/rate only: unstated stays unknown,
                // never stamped 16-bit / 44.1-48 kHz.
                bitDepth = file.bitDepth,
                sampleRateHz = file.sampleRate,
                sizeBytes = file.sizeHint,
            ),
            headers = withPlaybackHeaders(file.headers),
            // Stated duration or unknown, never the target's.
            durationSec = file.durationMs?.let { (it / 1000L).toInt() },
            sourceConfigId = "ext:${ext.id}",
            sourceName = sourceName,
            mimeType = if (url.startsWith("data:application/dash+xml")) {
                "application/dash+xml"
            } else {
                null
            },
        )
        when (file.format) {
            "dash-flac" -> file.manifest?.takeIf { it.isNotBlank() }?.let { manifest ->
                // The parser already validated base64 MPD and its
                // references; the candidate URL is always the
                // inline manifest, never a manifest URL verbatim.
                candidate(
                    url = "data:application/dash+xml;base64,$manifest",
                    codec = manifestCodec(manifest) ?: "flac",
                )
            }
            // Every format the hook contract now admits converts; the
            // old three-format whitelist silently dropped ALAC/WAV/
            // Opus/AAC files an enabled extension had returned.
            "flac", "alac", "wav", "lossless", "m4a", "mp3", "opus", "aac" ->
                file.url?.takeIf { it.isNotBlank() }?.let { url ->
                    // m4a is the container; the codec inside an
                    // extension's lossy m4a file is AAC.
                    candidate(
                        url,
                        if (file.format in setOf("aac", "m4a")) "aac" else file.format,
                    )
                }
            else -> null
        }
    }

    private class ProviderJob(
        val rank: Int,
        val label: String,
        /**
         * Stable identity for diagnostics (`ext:<id>`, a source
         * config id): display labels are not identity — two
         * same-name extensions merged into one diagnostics line
         * when lines were keyed by label.
         */
        val id: String = label,
        /**
         * Per-hook delivery: a job that can hand over candidates as
         * each part of it finishes (an extension's download hook,
         * then its audio hook) instead of one list at the very end.
         * Selection sees the first hook's FLAC the moment it lands,
         * rather than after the slower hook also finishes — the
         * barrier that kept ready FLAC invisible until the budget
         * had already been spent waiting for the other hook.
         */
        val streamingRun: (suspend (emit: suspend (List<SourceStream>) -> Unit) -> Unit)? = null,
        /** This job's own budget; late jobs outlive the main window. */
        val budgetMs: Long = 0L,
        /** Provider-race extension job allowed past the main deadline. */
        val late: Boolean = false,
        /**
         * Non-null for a provider playback will not ask (output
         * gate, streaming toggle off, already serving, cooldown):
         * the job never runs, but its exact reason rides the
         * per-provider diagnostics instead of the provider silently
         * vanishing from the walk the picker lists it in.
         */
        val excludedReason: String? = null,
        /** Last so trailing-lambda call sites bind here, not to [late]. */
        val run: suspend () -> List<SourceStream> = { emptyList() },
    )

    /** Diagnostic when the audio hook is not re-asked after a timeout. */
    internal const val AUDIO_HOOK_SKIPPED_TIMEOUT =
        "audio hook not asked (download hook timed out)"

    /** Diagnostic when the audio hook is not re-asked after a host refusal. */
    internal const val AUDIO_HOOK_SKIPPED_HOST_REFUSAL =
        "audio hook not asked (download hook host-refused; " +
            "duplicate walk skipped)"

    /**
     * Whether a hook failure reason is a timeout: the runtime's
     * "took longer than N ms" or the manager's synthetic
     * "timeout after Nms" when its outer wait expired. A transport
     * "host-timeout" inside a leg is not a hook timeout.
     */
    internal fun isHookTimeoutError(error: String?): Boolean =
        error != null &&
            ("timeout after" in error || "took longer than" in error)

    /**
     * Whether a download-hook failure is a host refusal (the
     * synthetic 408 family): the script spells it as its proxy
     * answering 408, or the manager's host-cut note names the
     * deadline/quota/circuit refusal. Re-asking the audio hook
     * then re-runs the identical provider walk against the same
     * refused host in the short tail — the Qobuz proxy walk
     * burned its 3s tail that way on every track. A real proxy
     * error (503), a clean none, or a gate rejection is not a
     * host refusal and still asks the audio hook.
     */
    internal fun isHostRefusalError(error: String?): Boolean {
        if (error == null) return false
        val text = error.lowercase(java.util.Locale.ROOT)
        // Not bare "host cut:": the manager's note now also names
        // exact transport causes ("host cut: qbz-api.fly.dev
        // transport (SocketException: ...)"), and a transport
        // failure is a real provider error the audio hook must
        // still be asked after, not a host refusal.
        return "http 408" in text ||
            "host-deadline" in text || "host-quota" in text ||
            "host-circuit-open" in text || "host-timeout" in text
    }

    /**
     * Runs an extension's hooks download-first, emitting each
     * hook's candidates the moment that hook finishes — never
     * awaiting both. The download hook carries the FLAC; a slow
     * audio hook must not hold its answer hostage.
     */
    internal suspend fun deliverHooksInOrder(
        downloadHook: suspend () -> List<SourceStream>,
        audioHook: suspend () -> List<SourceStream>,
        emit: suspend (List<SourceStream>) -> Unit,
    ) {
        // Hooks run in parallel and emit as each finishes: a
        // slow download hook no longer holds a ready audio-hook
        // answer hostage (and vice versa). Emit is serialized.
        val emitLock = Mutex()
        coroutineScope {
            listOf(downloadHook, audioHook).map { hook ->
                async(Dispatchers.IO) {
                    hook().takeIf { it.isNotEmpty() }?.let { rows ->
                        emitLock.withLock { emit(rows) }
                    }
                }
            }.awaitAll()
        }
    }

    /**
     * Builds the provider jobs for [purpose]. Only *enabled* sources are
     * ever asked: playback admits streaming-enabled addons/extensions/
     * builtins (and only while [losslessAllowedNow] for the lossless
     * ones), downloads admit download-enabled ones. Disabled sources
     * such as Internet Archive / Jamendo when off never appear here.
     */
    private fun losslessProviderJobs(
        target: TrackMatcher.Target,
        timeoutMs: Long,
        wantsAtmos: Boolean,
        purpose: LosslessPurpose,
        trackIdHint: String?,
        servedBy: String?,
        allowLossy: Boolean,
        includeCooldownSources: Boolean = false,
        hiResOnly: Boolean = false,
        onJobError: ((String, String, String) -> Unit)? = null,
        lateTimeoutMs: Long = timeoutMs,
    ): List<ProviderJob> {
        val playback = purpose == LosslessPurpose.PLAYBACK
        val losslessAllowed = !playback || losslessAllowedNow()
        val wantsLossless = losslessAllowed
        // Atmos rides the lossless sources, so the network gate
        // covers it too: capped tier = no lossless-source search
        // at all, not a search filtered down to Atmos afterwards.
        val atmosWanted = wantsAtmos && losslessAllowed
        val order = SourceRegistry.orderedKeysFor()
            .withIndex().associate { it.value to it.index }
        fun rankOf(key: String, fallback: Int) = order[key] ?: fallback
        val jobs = mutableListOf<ProviderJob>()
        val trackInfo = trackInfoFor(target, trackIdHint)
        // "cd", not "lossless": the download hook contract accepts
        // only hi-res/cd/small, and the invalid value threw inside
        // every extension job at the plain Lossless tier.
        val downloadQuality = LosslessPolicy.downloadHookQuality(
            LosslessPolicy.prefersHiRes(AppSettings.losslessQualityTier.value),
        )

        if (losslessAllowed) {
            // Addons (Lossless FLAC / Qobuz / Deezer style catalogues).
            val addons = if (playback) {
                SourceRegistry.activeAddonSources()
                    .filter { it.configId != servedBy }
                    // Healthy selection: an addon in error cooldown is
                    // skipped for the opening race; the picker — and
                    // Stage 2, which must match the picker — still ask.
                    .filterNot {
                        !includeCooldownSources &&
                            SourceHealthTracker.isInErrorCooldown(it.configId)
                    }
            } else {
                SourceRegistry.downloadableAddonSources()
            }
            if (playback) {
                // Providers the picker asks but playback will not:
                // named in diagnostics with the exact reason, never
                // silently absent (Deezer awaiting a lossless
                // output is the standing example).
                SourceRegistry.playbackExclusions().forEach { (config, reason) ->
                    jobs += ProviderJob(
                        rankOf(config.id, 100), config.displayName,
                        id = config.id, excludedReason = reason,
                    )
                }
                SourceRegistry.activeAddonSources()
                    .filter { it.configId == servedBy }
                    .forEach { addon ->
                        jobs += ProviderJob(
                            rankOf(addon.configId, 100), addon.displayName,
                            id = addon.configId,
                            excludedReason = "not asked for playback: " +
                                "already serving this track",
                        )
                    }
                if (!includeCooldownSources) {
                    SourceRegistry.activeAddonSources()
                        .filter {
                            it.configId != servedBy &&
                                SourceHealthTracker.isInErrorCooldown(it.configId)
                        }
                        .forEach { addon ->
                            jobs += ProviderJob(
                                rankOf(addon.configId, 100), addon.displayName,
                                id = addon.configId,
                                excludedReason = "not asked for playback: " +
                                    "in error cooldown",
                            )
                        }
                }
            }
            addons.forEach { addon ->
                jobs += ProviderJob(
                    rankOf(addon.configId, 100), addon.displayName,
                    id = addon.configId,
                    // Per-addon budget inside the outer cap: one
                    // slow addon times out on its own line instead
                    // of holding the walk (and, before incremental
                    // caching, the cache write) hostage. The picker
                    // gives addons the late window, playback the
                    // search window.
                    budgetMs = if (playback) timeoutMs else lateTimeoutMs,
                ) {
                    val results = mutableListOf<SourceStream>()
                    // One ask per addon: the Atmos/FLAC pair is a
                    // single search with two stream opens. The old
                    // walk also raced a Best search beside it and
                    // then re-asked Lossless when neither landed
                    // lossless -- three searches of the same addon
                    // for one track (ask amplification, 429 fuel).
                    // Best survives only as the picker's lossy-row
                    // fallback when the pair found nothing, and
                    // the Lossless re-ask is gone: the pair already
                    // searched lossless and its answer stands.
                    val (atmos, flac) = querySingleAddonStreams(
                        addon, target, atmosWanted, true,
                    )
                    atmos?.let(results::add)
                    flac?.let(results::add)
                    if (!playback && results.isEmpty()) {
                        matchAndStream(
                            addon, target, StreamRequest.Best,
                            waitForAll = false,
                        )?.let { best ->
                            val normalized = if (best.format.codec == null) {
                                best.format.copy(
                                    codec = losslessCodecFromUrl(best.url),
                                )
                            } else {
                                best.format
                            }
                            results.add(
                                best.copy(
                                    format = normalized,
                                    sourceConfigId = addon.configId,
                                ).withTruthfulLabel(
                                    addon.displayName,
                                    fromExtension = true,
                                ),
                            )
                        }
                    }
                    results.map { it.copy(headers = withPlaybackHeaders(it.headers)) }
                }
            }

            // Built-in lossless sources and JS module indexes
            // (Archive / Jamendo / gitlab.com-style modules). Playback
            // admits the streaming-enabled ones; the picker admits
            // the download-enabled ones — a module enabled in Sources
            // used to be queried for streaming yet never appear in
            // the download picker at all. An explicit download-off
            // toggle still excludes it from the picker.
            run {
                val builtins = if (playback) {
                    SourceRegistry.activeForPlayback()
                } else {
                    SourceRegistry.activeForDownload()
                }
                builtins
                    .filter {
                        it.kind.canServeLossless && it !is AddonSource &&
                            it.configId != servedBy &&
                            // The picker is an explicit ask and
                            // bypasses error cooldown for addons
                            // (downloadableAddonSources) and
                            // extensions; builtins were the one
                            // family it silently skipped in
                            // cooldown while Stage 2/3 asked them.
                            (!playback || includeCooldownSources ||
                                !SourceHealthTracker.isInErrorCooldown(it.configId))
                    }
                    .forEach { source ->
                        jobs += ProviderJob(
                            rankOf(source.configId, 200), source.displayName,
                            id = source.configId,
                            budgetMs = if (playback) timeoutMs else lateTimeoutMs,
                        ) {
                            listOfNotNull(
                                matchAndStream(source, target, StreamRequest.Lossless, waitForAll = true)
                                    ?.let { s ->
                                        s.copy(
                                            sourceConfigId = s.sourceConfigId ?: source.configId,
                                            headers = withPlaybackHeaders(s.headers),
                                        ).withTruthfulLabel(source.displayName)
                                    },
                            )
                        }
                    }
            }

            // Extensions: both hooks of every enabled extension, in
            // parallel, exactly as the download picker asks them.
            if (playback) {
                // Download-enabled extensions playback will not ask
                // (both hooks, streaming toggle off): named, not
                // silent. Download-hook-only extensions are
                // admitted below instead of excluded.
                ExtensionManager.installed.value.forEach { ext ->
                    extensionExclusionReason(
                        enabled = ext.enabled,
                        audioEnabled = ext.audioEnabled,
                        downloadEnabled = ext.downloadEnabled,
                        hasAudioSource = ext.hasAudioSource,
                        hasDownloadSource = ext.hasDownloadSource,
                    )?.let { reason ->
                        jobs += ProviderJob(
                            rankOf("ext:${ext.id}", 300), ext.manifest.name,
                            id = "ext:${ext.id}", excludedReason = reason,
                        )
                    }
                }
            }
            val extensions = if (playback) {
                // Streaming-enabled, plus download-hook-only
                // extensions admitted on their download toggle:
                // their audioEnabled defaulted off at install
                // because they declare no audio hook, so the
                // streaming list alone excluded them forever while
                // the picker listed their FLAC.
                ExtensionManager.installed.value.filter { ext ->
                    extensionAdmittedForPlayback(
                        enabled = ext.enabled,
                        audioEnabled = ext.audioEnabled,
                        downloadEnabled = ext.downloadEnabled,
                        hasAudioSource = ext.hasAudioSource,
                        hasDownloadSource = ext.hasDownloadSource,
                    )
                }
            } else {
                // Every extension enabled in Sources, whichever hook it
                // declares: a download-hook-only extension switched on
                // there (audioEnabled) was in neither active list and
                // never reached the picker.
                (ExtensionManager.streamingEnabledExtensions() +
                    ExtensionManager.activeDownloadExtensions())
                    .distinctBy { it.id }
            }
            extensions.forEach { ext ->
                val hasAudio = ext.hasAudioSource && ext.audioEnabled
                val hasDownload = ext.hasDownloadSource && when {
                    // A download-hook-only extension admitted for
                    // playback is asked through its download hook
                    // on its download toggle (see forStreaming at
                    // the query below).
                    playback -> ext.audioEnabled ||
                        (ext.downloadEnabled && !ext.hasAudioSource)
                    ext.downloadEnabled -> true
                    // Streaming-capable and switched on in Sources, with
                    // no audio hook to fall back on: its files belong
                    // in the picker. An explicit download-off on an
                    // extension that also has an audio hook is still
                    // honoured for this hook (audio rows still list).
                    else -> ext.audioEnabled && !ext.hasAudioSource
                }
                if (!hasAudio && !hasDownload) return@forEach
                // Provider-race extensions (Lossless FLAC and any
                // future priority-list extension) get the late
                // window: their slow lane needs a real 15-20s
                // while fast rows settle in the main window.
                val jobLate = ExtensionManager.hasProviderLanes(ext)
                val jobBudgetMs = if (jobLate) {
                    maxOf(timeoutMs, lateTimeoutMs)
                } else {
                    timeoutMs
                }
                jobs += ProviderJob(
                    rankOf("ext:${ext.id}", 300),
                    ext.manifest.name,
                    id = "ext:${ext.id}",
                    budgetMs = jobBudgetMs,
                    late = jobLate,
                    streamingRun = { emit ->
                        // Download hook first, audio hook second, each
                        // emitted as soon as it finishes. One JS thread
                        // per extension serialises the hooks anyway;
                        // submitting both with the full budget let the
                        // first hold the thread for the whole window
                        // while the FLAC-bearing hook queued behind it,
                        // and awaiting both before delivering anything
                        // hid a ready answer until the slower hook also
                        // returned. Sequential with sub-budgets (see
                        // LosslessPolicy.hookBudgets) bounds both.
                        val startedMs = System.currentTimeMillis()
                        // Set when the download hook times out or
                        // is host-refused with nothing: the audio
                        // hook re-runs the same provider walk on
                        // the same JS thread, so asking it in the
                        // remaining tail is guaranteed waste (the
                        // picker's 2995ms second timeout, the Qobuz
                        // proxy's duplicate 408 walk). The source
                        // was asked; this skips only the duplicate
                        // walk, never a source. A download success,
                        // a clean none, or any other error still
                        // asks the audio hook exactly as before.
                        // Provider-race extension with a download
                        // hook: the race already searched every
                        // provider in parallel, so the download
                        // hook gets the whole late window and the
                        // duplicate audio walk is not re-asked.
                        // Both hooks always asked when enabled:
                        // the race searched providers through
                        // the download hook only; the audio
                        // hook is a different walk and removing
                        // it removed a whole FLAC chance.
                        val (downloadBudgetMs, audioBudgetMs) =
                            LosslessPolicy.hookBudgets(
                                jobBudgetMs, hasAudio, hasDownload,
                                hiResOnly = hiResOnly,
                            )
                        deliverHooksInOrder(
                            downloadHook = {
                                if (!hasDownload) {
                                    emptyList()
                                } else {
                                    val (files, hookError) = runCatching {
                                        ExtensionManager.queryDownloadSourceOutcome(
                                            ext,
                                            trackInfo,
                                            quality = downloadQuality,
                                            timeoutMs = downloadBudgetMs,
                                            // Eligibility reads the
                                            // streaming toggle only when
                                            // that toggle admitted the
                                            // extension; a download-
                                            // hook-only extension admitted
                                            // for playback reads its
                                            // download toggle, or the
                                            // manager refuses the hook
                                            // as not enabled. The ask
                                            // strength stays playback's
                                            // via explicitAsk below.
                                            forStreaming = playback && ext.audioEnabled,
                                            // Picker ask keeps its
                                            // probe/collect-all benefits
                                            // even for a download-only
                                            // extension (hook shape must
                                            // not demote an explicit ask).
                                            explicitAsk = !playback,
                                        )
                                    }.getOrElse { failure ->
                                        if (failure is CancellationException) throw failure
                                        emptyList<com.music.bitchord.extensions.DownloadFile>() to
                                            (failure.message ?: "download hook failed")
                                    }
                                    if (hookError != null) {
                                        // A host-cut note rides beside a
                                        // usable (lossy-only) answer too;
                                        // only an empty timeout or host
                                        // refusal skips the audio hook —
                                        // both mean the duplicate walk
                                        // would re-hit the same cut host
                                        // in the short tail.
                                        // No audio-hook skip: a
                                        // host-cut download leg is
                                        // exactly when the other
                                        // hook must be asked.
                                        TrackLog.w(
                                            TAG,
                                            "${ext.manifest.name} download hook: $hookError",
                                        )
                                        onJobError?.invoke("ext:${ext.id}", ext.manifest.name, "download hook: $hookError")
                                    }
                                    extensionDownloadCandidates(ext, files, target)
                                }
                            },
                            audioHook = {
                                if (!hasAudio) {
                                    emptyList()
                                } else {
                                    // Whatever of the job's budget is
                                    // genuinely left: a fast download
                                    // answer leaves idle deadline the
                                    // audio hook may spend (up to the
                                    // LosslessPolicy ceiling) instead
                                    // of dying at its reserved cap with
                                    // seconds unused; a slow download
                                    // hook still cannot push the job
                                    // past the search deadline.
                                    val elapsedMs = System.currentTimeMillis() - startedMs
                                    val remainingMs = (jobBudgetMs - elapsedMs).coerceAtLeast(0L)
                                    val budgetMs = LosslessPolicy.audioHookBudgetMs(
                                        reservedMs = audioBudgetMs,
                                        remainingMs = remainingMs,
                                        hiResOnly = hiResOnly,
                                    )
                                    if (budgetMs < 1_000L) {
                                        // Not asked is not "none":
                                        // name the skipped hook.
                                        onJobError?.invoke(
                                            "ext:${ext.id}",
                                            ext.manifest.name,
                                            "audio hook not asked (budget exhausted)",
                                        )
                                        emptyList()
                                    } else {
                                        val (stream, hookError) = runCatching {
                                            ExtensionManager.queryAudioSourceOutcome(
                                                ext, trackInfo, budgetMs,
                                                explicitProbe = !playback,
                                                quality = downloadQuality,
                                            )
                                        }.getOrElse { failure ->
                                            if (failure is CancellationException) throw failure
                                            null to (failure.message ?: "audio hook failed")
                                        }
                                        if (hookError != null) {
                                            TrackLog.w(
                                                TAG,
                                                "${ext.manifest.name} audio hook: $hookError",
                                            )
                                            onJobError?.invoke("ext:${ext.id}", ext.manifest.name, "audio hook: $hookError")
                                        }
                                        listOfNotNull(
                                            stream?.let { extensionAudioCandidate(ext, it, target) },
                                        )
                                    }
                                }
                            },
                            emit = emit,
                        )
                    },
                )
            }

            // Backup mirrors for playback and the download picker,
            // under the same addon-enabled gate as before.
            if ((playback && SourceRegistry.hasEnabledAddon()) ||
                (!playback && SourceRegistry.isAnyAddonEnabledForDownload())
            ) {
                jobs += ProviderJob(
                    order.size + 10, "Lossless mirrors",
                    id = MIRRORS_CONFIG_ID,
                    budgetMs = if (playback) {
                        minOf(timeoutMs, 8_000L)
                    } else {
                        timeoutMs
                    },
                ) {
                    val lossless = runCatching {
                        LosslessAudioProvider.resolveLosslessTrack(
                            title = target.title,
                            artist = target.artist,
                            durationSec = target.durationSec,
                            // Playback never waits out the mirrors
                            // lane: it timed out at 20s on device
                            // while Qobuz/Deezer/NetEase FLAC was
                            // already listed. The picker keeps the
                            // full window; playback caps at 8s and
                            // settles on the fast lanes.
                            timeoutMs = if (playback) {
                                minOf(timeoutMs, 8_000L)
                            } else {
                                timeoutMs
                            },
                            forDownload = !playback,
                            isrc = target.isrc,
                        )
                    }.getOrElse { failure ->
                        if (failure is CancellationException) throw failure
                        onJobError?.invoke(
                            "Lossless mirrors",
                            "Lossless mirrors",
                            failure.message ?: "mirror lookup failed",
                        )
                        null
                    }
                    listOfNotNull(
                        lossless?.takeIf { it.streamUrl.isNotBlank() }?.let {
                            SourceStream(
                                url = it.streamUrl,
                                format = StreamFormat(
                                    // The codec the mirror stated/probed
                                    // (ALAC/WAV included), never a
                                    // hardcoded FLAC stamp.
                                    codec = it.codec,
                                    kbps = it.bitrateKbps,
                                    bitDepth = it.bitDepth,
                                    sampleRateHz = it.sampleRate,
                                    sizeBytes = it.sizeBytes,
                                ),
                                headers = mapOf(
                                    "User-Agent" to LosslessAudioProvider.BROWSER_USER_AGENT,
                                ),
                                durationSec = it.durationSec.takeIf { d -> d > 0 },
                                sourceName = it.sourceName,
                                sourceConfigId = MIRRORS_CONFIG_ID,
                            )
                        },
                    )
                }
            }
        }

        // Lossy improvement candidates (JioSaavn over YouTube) for the
        // upgrade path. On a capped connection these are the *only*
        // jobs: no lossless source is searched at all.
        if (allowLossy && playback) {
            SourceRegistry.activeForPlayback()
                .filter {
                    !it.kind.canServeLossless && it.kind != SourceKind.YOUTUBE &&
                        it.configId != servedBy
                }
                .forEach { source ->
                    jobs += ProviderJob(
                        rankOf(source.configId, 400), source.displayName,
                        id = source.configId, budgetMs = timeoutMs,
                    ) {
                        listOfNotNull(
                            matchAndStream(source, target, requestForNow(), waitForAll = false)
                                ?.let { s ->
                                    s.copy(
                                        sourceConfigId = s.sourceConfigId ?: source.configId,
                                        headers = withPlaybackHeaders(s.headers),
                                    ).withTruthfulLabel(source.displayName)
                                },
                        )
                    }
                }
        }
        return jobs.sortedBy { it.rank }
    }

    /**
     * One provider's outcome line for the per-addon diagnostics:
     * what it returned (best tier), or none / timeout / error with
     * the real reason. Pure, so the wording is testable.
     */
    internal fun providerOutcomeText(
        label: String,
        answers: List<SourceStream>,
        error: String?,
        done: Boolean,
        timedOut: Boolean,
        timeoutMs: Long,
        /** Answers returned but rejected by tier/duration/gate filters. */
        filteredCount: Int = 0,
    ): String {
        val best = when {
            answers.any { LosslessPolicy.is24BitHiRes(it.format) } ->
                "returned 24-bit"
            // Stated 16-bit only: an unstated-depth lossless answer
            // is "returned lossless", never stamped 16-bit.
            answers.any {
                it.format.isLossless == true && it.format.bitDepth == 16
            } -> "returned 16-bit"
            answers.any { it.format.isLossless == true } ->
                "returned lossless"
            answers.any { it.format.isDolbyAtmos } -> "returned Atmos"
            answers.isNotEmpty() -> {
                // "Lossy only" must not assert lossy for an
                // unknown-codec answer, nor hide one behind lossy.
                val knownLossy = answers.any {
                    it.format.codec?.lowercase(java.util.Locale.ROOT)
                        ?.substringAfterLast('/') in KNOWN_LOSSY_CODECS
                }
                val unknown = answers.any {
                    it.format.codec?.lowercase(java.util.Locale.ROOT)
                        ?.substringAfterLast('/') !in KNOWN_LOSSY_CODECS
                }
                when {
                    knownLossy && unknown ->
                        "returned lossy + unknown-codec"
                    unknown -> "returned unknown-codec only"
                    else -> "returned lossy only"
                }
            }
            else -> null
        }
        // A named clean empty arrives through the error channel
        // as "none (<reason>)" per hook (ExtensionManager's
        // outcomeNoneReason), prefixed with the hook that said
        // it. It is not an error: both hooks naming the same
        // reason collapse into one "none (<reason>)" line, and a
        // real error beside it still renders as an error with
        // the named reason kept as a suffix.
        fun namedNoneReasonOf(segment: String): String? {
            val body = segment.removePrefix("download hook: ")
                .removePrefix("audio hook: ")
            return body
                .takeIf { it.startsWith("none (") && it.endsWith(")") }
                ?.removePrefix("none (")?.removeSuffix(")")
                ?.takeIf { it.isNotBlank() }
        }
        val errorSegments = error?.split("; ")
            ?.filter { it.isNotBlank() }.orEmpty()
        val namedNoneReasons = errorSegments
            .mapNotNull { namedNoneReasonOf(it) }.distinct()
        val namedNone = namedNoneReasons.takeIf { it.isNotEmpty() }
            ?.joinToString("; ")?.let { "none ($it)" }
        val realError = errorSegments
            .filter { namedNoneReasonOf(it) == null }
            .joinToString("; ").ifBlank { null }
        val base = when {
            best != null -> "$label: $best"
            // Returned files that every filter rejected is not a
            // plain "none": the provider answered, selection said no.
            filteredCount > 0 ->
                "$label: returned files, all filtered"
            timedOut -> "$label: timeout after ${timeoutMs / 1000}s"
            realError != null -> "$label: error ($realError)"
            done && namedNone != null -> "$label: $namedNone"
            done -> "$label: none"
            else -> "$label: waiting"
        }
        // Nothing recorded is hidden by the base line: filtered
        // answers (a duration-filtered FLAC behind "lossy only"),
        // a timeout beside a usable answer, and an error beside
        // any other base all show as suffixes.
        // The base line already states exactly one of timeout /
        // error (when nothing usable or filtered came back); every
        // other recorded fact rides as a suffix so a timeout line
        // still names the hook errors behind it instead of hiding
        // them behind the bare deadline.
        val baseStatesTimeout = best == null && filteredCount == 0 && timedOut
        val baseStatesError = best == null && filteredCount == 0 &&
            !timedOut && realError != null
        val baseStatesNamedNone = best == null && filteredCount == 0 &&
            !timedOut && realError == null && done && namedNone != null
        val suffixes = buildList {
            if (best != null && filteredCount > 0) {
                add("$filteredCount filtered")
            }
            if (timedOut && !baseStatesTimeout) {
                add("timeout after ${timeoutMs / 1000}s")
            }
            if (realError != null && !baseStatesError) {
                add("error ($realError)")
            }
            // Beside a usable or filtered answer the sibling
            // hook's named empty is noise; beside timeout, error,
            // or waiting it is the only named fate so far.
            if (namedNone != null && !baseStatesNamedNone &&
                best == null && filteredCount == 0
            ) {
                add(namedNone)
            }
        }
        return if (suffixes.isEmpty()) {
            base
        } else {
            base + "; " + suffixes.joinToString("; ")
        }
    }

    /**
     * Resolves lossless (and optionally lossy-improvement) candidates
     * from every enabled source in parallel.
     *
     * With [collectAll] every provider is waited out to [timeoutMs]
     * and all candidates return (the download picker). Without it,
     * selection settles as soon as [LosslessPolicy.maySettle] allows —
     * preferred tier promptly, a ready 16-bit FLAC after a bounded
     * Hi-Res grace — and the winner is probe-verified, falling back to
     * the next enabled source on a definitive 403/404/lossy answer.
     */
    suspend fun resolveLosslessCandidates(
        target: TrackMatcher.Target,
        timeoutMs: Long,
        wantsAtmos: Boolean = atmosAskAllowedNow(),
        purpose: LosslessPurpose = LosslessPurpose.PLAYBACK,
        trackIdHint: String? = null,
        servedBy: String? = null,
        allowLossy: Boolean = false,
        collectAll: Boolean = false,
        onProgress: ((List<LosslessPolicy.Candidate>) -> Unit)? = null,
        onDiagnostic: ((String) -> Unit)? = null,
        onStage: ((String) -> Unit)? = null,
        includeCooldownSources: Boolean = false,
        /**
         * Stage 3 mode: only genuine 24-bit Hi-Res candidates are
         * acceptable, so a ready 16-bit answer cannot settle the
         * search early and cancel the slow Hi-Res provider the
         * check exists to wait for. The 16-bit tier is already
         * playing; re-finding it proves nothing.
         */
        hiResOnly: Boolean = false,
        /**
         * Per-provider outcome lines (returned 24-bit / 16-bit / none /
         * timeout / error), emitted as each enabled addon, extension
         * and module answers — and again when background completion
         * finishes the ones a fast settle did not wait for.
         */
        onProviderDiagnostics: ((List<String>) -> Unit)? = null,
        /**
         * Display names of provider jobs still running, emitted
         * with every diagnostics update (initially all of them,
         * then shrinking as each job finishes or times out) so the
         * picker can name who it is still waiting for instead of
         * lumping every addon/extension into one label.
         */
        onPendingProviders: ((List<String>) -> Unit)? = null,
        /**
         * Late window for provider-race extension jobs: fast
         * providers settle/time out at [timeoutMs], race lanes
         * keep running to this deadline and append progressively.
         */
        lateTimeoutMs: Long = timeoutMs,
    ): List<LosslessPolicy.Candidate> {
        if (target.title.isBlank() || target.isVideo) return emptyList()
        if (purpose == LosslessPurpose.PLAYBACK && !losslessAllowedNow() && !allowLossy) {
            return emptyList()
        }
        // Per-provider diagnostics state, keyed by stable job id
        // (never the display label: same-name extensions merged).
        // Written from provider IO threads (hook errors) and the
        // collection loop alike, hence the lock; emitted in
        // Sources order. Errors accumulate per id so both hooks'
        // failures show, not only the first.
        val diagLock = Any()
        val diagAnswers = mutableMapOf<String, MutableList<SourceStream>>()
        val diagErrors = mutableMapOf<String, MutableList<String>>()
        val diagFiltered = mutableMapOf<String, Int>()
        val diagDone = mutableSetOf<String>()
        val diagTimedOut = mutableSetOf<String>()
        var diagOrder: List<ProviderJob> = emptyList()
        fun recordDiagError(id: String, reason: String) {
            synchronized(diagLock) {
                val errors = diagErrors.getOrPut(id) { mutableListOf() }
                if (reason !in errors) errors += reason
            }
        }
        fun emitDiagnostics() {
            if (onProviderDiagnostics == null &&
                onPendingProviders == null
            ) {
                return
            }
            val lines = synchronized(diagLock) {
                diagOrder.map { job ->
                    // A provider playback did not ask says why on
                    // its own line, in Sources order beside the
                    // providers that were asked.
                    job.excludedReason?.let { reason ->
                        return@map "${job.label}: $reason"
                    }
                    providerOutcomeText(
                        label = job.label,
                        answers = diagAnswers[job.id].orEmpty(),
                        error = diagErrors[job.id]
                            ?.joinToString("; ")?.ifBlank { null },
                        done = job.id in diagDone,
                        timedOut = job.id in diagTimedOut,
                        timeoutMs = if (job.budgetMs > 0L) job.budgetMs else timeoutMs,
                        filteredCount = diagFiltered[job.id] ?: 0,
                    )
                }
            }
            onProviderDiagnostics?.invoke(lines)
            onPendingProviders?.let { pendingCallback ->
                val pending = synchronized(diagLock) {
                    diagOrder
                        .filter {
                            it.excludedReason == null &&
                                it.id !in diagDone && it.id !in diagTimedOut
                        }
                        .map { it.label }
                        .distinct()
                }
                pendingCallback(pending)
            }
        }
        val allJobs = losslessProviderJobs(
            target, timeoutMs, wantsAtmos, purpose, trackIdHint, servedBy, allowLossy,
            includeCooldownSources, hiResOnly = hiResOnly,
            lateTimeoutMs = lateTimeoutMs,
            onJobError = { id, _, reason ->
                recordDiagError(id, reason)
                emitDiagnostics()
            },
        )
        // Excluded providers never run; they exist so their exact
        // reason rides the diagnostics. Everything below that
        // launches, waits on or cancels jobs sees only real jobs.
        val jobs = allJobs.filter { it.excludedReason == null }
        val excludedReasons = allJobs.mapNotNull { job ->
            job.excludedReason?.let { "${job.label}: $it" }
        }
        synchronized(diagLock) { diagOrder = allJobs }
        emitDiagnostics()
        if (jobs.isEmpty()) {
            if (excludedReasons.isNotEmpty()) {
                onDiagnostic?.invoke(excludedReasons.joinToString("; "))
            }
            return emptyList()
        }
        val prefersHiRes = LosslessPolicy.prefersHiRes(AppSettings.losslessQualityTier.value)
        val atmosWanted = wantsAtmos
        val startedAtMs = System.currentTimeMillis()
        val mainDeadlineMs = startedAtMs + timeoutMs
        val deadlineMs = startedAtMs + maxOf(timeoutMs, lateTimeoutMs)
        var mainWindowClosed = false
        val rejectedUrls = HashSet<String>()
        var tierRejected = 0

        fun acceptable(stream: SourceStream): Boolean {
            if (stream.url.isBlank() || stream.url in rejectedUrls) return false
            // A URL playback already proved dead is not auditioned
            // again just because a fresh search re-listed it; the
            // picker may still list the row explicitly.
            if (purpose == LosslessPurpose.PLAYBACK &&
                isFailedCandidate(target.title, target.artist, stream.url)
            ) {
                return false
            }
            if (LosslessPolicy.durationSeverelyMismatched(stream.durationSec, target.durationSec)) {
                return false
            }
            // Strict gate, belt to the provider-job braces: on a
            // High/non-lossless connection no lossless/Atmos stream
            // is acceptable however it was found. Downloads exempt.
            if (purpose == LosslessPurpose.PLAYBACK &&
                !gateAllows(stream.format, losslessAllowedNow())
            ) {
                return false
            }
            if (hiResOnly && !LosslessPolicy.is24BitHiRes(stream.format)) {
                return false
            }
            // Strict tier cap for playback (picker listing exempt):
            // plain Lossless never selects stated-24-bit/>48kHz, even
            // when it is the only lossless on offer. Re-read the tier
            // so a mid-search change applies to the next arrival.
            if (purpose == LosslessPurpose.PLAYBACK &&
                !LosslessPolicy.tierAllowed(
                    stream.format,
                    LosslessPolicy.prefersHiRes(AppSettings.losslessQualityTier.value),
                    atmosWanted,
                )
            ) {
                tierRejected++
                return false
            }
            if (collectAll) return true
            // An unstated codec with no lossy bitrate has said
            // nothing that rules lossless out (the sheet lists such
            // streams; the audition measures the real codec). A
            // stated lossless codec is accepted at any bitrate —
            // a quiet FLAC under 450 kbps is still FLAC — and an
            // unstated codec with a stated bit depth is a lossless
            // claim the 450 floor must not reclassify as lossy.
            val unstatedButPlausible = stream.format.isLossless == null &&
                (stream.format.kbps == null ||
                    (stream.format.kbps ?: 0) >= 450 ||
                    (stream.format.bitDepth ?: 0) >= 16 ||
                    losslessCodecFromUrl(stream.url) != null)
            return stream.format.isLossless == true || stream.format.isDolbyAtmos ||
                unstatedButPlausible ||
                (allowLossy && stream.format.isLossless == false)
        }

        val drainKey = currentPlaybackKey
        return coroutineScope {
            // Answers and completion are separate messages: a
            // streaming (per-hook) job delivers candidates long
            // before it is done, and selection must see them then —
            // while still knowing the job may yet deliver more.
            val channel = Channel<Pair<ProviderJob, List<SourceStream>?>>(Channel.UNLIMITED)
            // Provider jobs run detached from this scope: an
            // extension hook blocks its IO thread in Future.get on
            // the single JS thread, which coroutine cancellation
            // cannot interrupt, and a coroutineScope would join it
            // past the search deadline — badge lit, near-zero
            // network, answer already too late to use. Detached,
            // the deadline below is the deadline; a straggler is
            // cancelled and abandoned, and its late answer goes to
            // a channel nobody reads.
            val providerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val running = jobs.map { job ->
                providerScope.async {
                    try {
                        val streaming = job.streamingRun
                        if (streaming != null) {
                            streaming { answers -> channel.trySend(job to answers) }
                        } else {
                            val answers = runCatching { job.run() }.getOrElse { failure ->
                                if (failure is CancellationException) throw failure
                                TrackLog.w(TAG, "${job.label} lossless lookup failed: ${failure.message}")
                                recordDiagError(
                                    job.id,
                                    failure.message ?: "lookup failed",
                                )
                                emptyList()
                            }
                            channel.trySend(job to answers)
                        }
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        TrackLog.w(TAG, "${job.label} lossless lookup failed: ${failure.message}")
                        recordDiagError(
                            job.id,
                            failure.message ?: "lookup failed",
                        )
                    } finally {
                        channel.trySend(job to null)
                    }
                    job
                }
            }.toMutableList()
            val candidates = mutableListOf<LosslessPolicy.Candidate>()
            val pendingJobs = jobs.toMutableSet()
            var backgroundDrainLaunched = false
            var bestTierRank = -1
            var bestTierSinceMs = System.currentTimeMillis()
            try {
                while (pendingJobs.isNotEmpty()) {
                    // Per-job budgets: a provider past its own
                    // budget times out on its own diagnostic line
                    // and is cancelled, instead of holding the walk
                    // until the outer deadline.
                    val budgetNowMs = System.currentTimeMillis()
                    val expiredJobs = pendingJobs.filter { job ->
                        job.budgetMs > 0L &&
                            budgetNowMs - startedAtMs >= job.budgetMs
                    }
                    if (expiredJobs.isNotEmpty()) {
                        synchronized(diagLock) {
                            expiredJobs.forEach { diagTimedOut += it.id }
                        }
                        expiredJobs.forEach { pendingJobs.remove(it) }
                        jobs.zip(running).forEach { (job, deferred) ->
                            if (job in expiredJobs) deferred.cancel()
                        }
                        emitDiagnostics()
                        if (pendingJobs.isEmpty()) break
                    }
                    val remainingMs = deadlineMs - System.currentTimeMillis()
                    if (remainingMs <= 0) break
                    // Main window closes: non-late providers time
                    // out honestly, race lanes keep running and
                    // append their late FLAC row progressively.
                    if (!mainWindowClosed &&
                        System.currentTimeMillis() >= mainDeadlineMs &&
                        deadlineMs > mainDeadlineMs
                    ) {
                        mainWindowClosed = true
                        // Jobs budgeted past the main window (picker
                        // addons/builtins on the late window, race
                        // lanes) keep running to their own budget;
                        // only main-window jobs time out here.
                        val stale = pendingJobs.filter {
                            !it.late && it.budgetMs <= timeoutMs
                        }
                        if (stale.isNotEmpty()) {
                            synchronized(diagLock) {
                                stale.forEach { diagTimedOut += it.id }
                            }
                            stale.forEach { pendingJobs.remove(it) }
                            jobs.zip(running).forEach { (job, deferred) ->
                                if (job in stale) deferred.cancel()
                            }
                            emitDiagnostics()
                            if (pendingJobs.isEmpty()) break
                        }
                    }
                    // Wake at the settle grace expiry even if no provider
                    // answers in the meantime.
                    val wakeMs = if (collectAll) {
                        if (mainWindowClosed) {
                            remainingMs
                        } else {
                            minOf(
                                remainingMs,
                                (mainDeadlineMs -
                                    System.currentTimeMillis())
                                    .coerceAtLeast(1L),
                            )
                        }
                    } else {
                        val heldMs = System.currentTimeMillis() - bestTierSinceMs
                        val graceLeft = when (bestTierRank) {
                            in 3..4 -> LosslessPolicy.SOURCE_ORDER_GRACE_MS - heldMs
                            2 -> LosslessPolicy.PREFERRED_TIER_GRACE_MS - heldMs
                            else -> remainingMs
                        }
                        minOf(remainingMs, graceLeft.coerceAtLeast(1L))
                    }
                    // Wake at the earliest per-job budget expiry
                    // too, or a short-budget job (playback mirrors)
                    // would overrun until the next arrival.
                    val nextJobExpiryMs = pendingJobs
                        .filter { it.budgetMs > 0L }
                        .minOfOrNull { startedAtMs + it.budgetMs }
                    val wakeWithBudgetMs = if (nextJobExpiryMs == null) {
                        wakeMs
                    } else {
                        minOf(
                            wakeMs,
                            (nextJobExpiryMs - System.currentTimeMillis())
                                .coerceAtLeast(1L),
                        )
                    }
                    val arrived = withTimeoutOrNull(wakeWithBudgetMs) { channel.receive() }
                    if (arrived != null) {
                        val (job, answers) = arrived
                        val usable = answers?.filter(::acceptable).orEmpty()
                        synchronized(diagLock) {
                            if (answers == null) {
                                diagDone += job.id
                            } else {
                                if (usable.isNotEmpty()) {
                                    diagAnswers.getOrPut(job.id) { mutableListOf() }
                                        .addAll(usable)
                                }
                                val filtered = answers.size - usable.size
                                if (filtered > 0) {
                                    diagFiltered[job.id] =
                                        (diagFiltered[job.id] ?: 0) + filtered
                                }
                            }
                        }
                        emitDiagnostics()
                        if (answers != null && usable.isNotEmpty()) {
                            // Cache incrementally, on every arrival:
                            // the shared picker cache used to be
                            // written only at end-of-walk, so closing
                            // the sheet early, the outer cap, or one
                            // slow addon stranded FLAC rows that were
                            // already on screen and playback re-arm
                            // never saw the evidence.
                            rememberUMtifyStreams(
                                target.title, target.artist, usable,
                            )
                        }
                        if (answers == null) {
                            pendingJobs.remove(job)
                        } else usable.forEach { stream ->
                            candidates += LosslessPolicy.Candidate(
                                stream = stream.copy(
                                    durationSec = stream.durationSec,
                                    // An unstated codec with no lossy
                                    // bitrate is the sheet's FLAC row;
                                    // name it so tier selection can
                                    // settle on it instead of waiting
                                    // out the budget. The audition
                                    // still measures the real codec.
                                    // Unknown codec stays unknown
                                    // (isLossless == null): the URL
                                    // naming a codec is evidence,
                                    // an unstated codec is not a
                                    // lossless claim.
                                    format = if (stream.format.codec == null) {
                                        stream.format.copy(
                                            codec = losslessCodecFromUrl(stream.url),
                                        )
                                    } else {
                                        stream.format
                                    },
                                ),
                                sourceRank = job.rank,
                            )
                        }
                        if (answers != null && candidates.isNotEmpty()) {
                            onProgress?.invoke(candidates.toList())
                        }
                        val newBestRank = LosslessPolicy.best(candidates, atmosWanted, prefersHiRes)
                            ?.let { LosslessPolicy.tierRank(it.stream.format, atmosWanted, prefersHiRes) }
                            ?: -1
                        if (newBestRank > bestTierRank) {
                            bestTierRank = newBestRank
                            bestTierSinceMs = System.currentTimeMillis()
                        }
                    }
                    if (!collectAll) {
                        val best = LosslessPolicy.best(candidates, atmosWanted, prefersHiRes)
                        val higherRankedRunning = best != null &&
                            pendingJobs.any { it.rank < best.sourceRank }
                        val heldMs = System.currentTimeMillis() - bestTierSinceMs
                        if (best != null && LosslessPolicy.maySettle(
                                best, atmosWanted, prefersHiRes, heldMs, higherRankedRunning,
                                // 16-bit in hand settles immediately once
                                // no provider is left that could still
                                // answer with Hi-Res.
                                preferredTierStillPossible = pendingJobs.isNotEmpty(),
                                slowLaneStillRunning = pendingJobs.isNotEmpty(),
                            )
                        ) {
                            // Probe-verify the shortlist; on definitive
                            // rejection fall back to the next enabled
                            // source, and keep collecting if every
                            // candidate so far was rejected.
                            // Rebuild: no probe opens; direct swap proves.
                            val verified = candidates.toList()
                            if (verified.isNotEmpty()) {
                                // Playback settles on the fast answer,
                                // but the remaining enabled addons are
                                // NOT cancelled for it: they finish in
                                // the background inside the same
                                // deadline, their candidates land in
                                // the shared picker/Hi-Res cache, and
                                // their real outcomes complete the
                                // per-addon diagnostics. Cancelling
                                // them here is how a fast Qobuz 16-bit
                                // made Lossless FLAC and Deezer vanish
                                // from every list.
                                if (pendingJobs.isNotEmpty()) {
                                    backgroundDrainLaunched = true
                                    val drainPending = pendingJobs.toMutableSet()
                                    providerScope.launch {
                                        try {
                                            while (drainPending.isNotEmpty()) {
                                                // Bound to its track and
                                                // throttled behind a
                                                // starving playhead: the
                                                // drain never outlives
                                                // the track it searched
                                                // for or steals its link.
                                                if (!drainStillBound(drainKey)) break
                                                if (backgroundWorkThrottled()) {
                                                    delay(2_000L)
                                                    continue
                                                }
                                                val leftMs =
                                                    deadlineMs - System.currentTimeMillis()
                                                if (leftMs <= 0) break
                                                val late = withTimeoutOrNull(leftMs) {
                                                    channel.receive()
                                                } ?: break
                                                val (lateJob, lateAnswers) = late
                                                val usable = lateAnswers
                                                    ?.filter(::acceptable).orEmpty()
                                                synchronized(diagLock) {
                                                    if (lateAnswers == null) {
                                                        diagDone += lateJob.id
                                                    } else {
                                                        if (usable.isNotEmpty()) {
                                                            diagAnswers.getOrPut(lateJob.id) {
                                                                mutableListOf()
                                                            }.addAll(usable)
                                                        }
                                                        val filtered =
                                                            lateAnswers.size - usable.size
                                                        if (filtered > 0) {
                                                            diagFiltered[lateJob.id] =
                                                                (diagFiltered[lateJob.id] ?: 0) +
                                                                    filtered
                                                        }
                                                    }
                                                }
                                                if (lateAnswers == null) {
                                                    drainPending.remove(lateJob)
                                                } else {
                                                    if (usable.isNotEmpty()) {
                                                        rememberUMtifyStreams(
                                                            target.title,
                                                            target.artist,
                                                            usable,
                                                        )
                                                    }
                                                }
                                                emitDiagnostics()
                                            }
                                            if (drainPending.isNotEmpty()) {
                                                synchronized(diagLock) {
                                                    drainPending.forEach {
                                                        diagTimedOut += it.id
                                                    }
                                                }
                                                emitDiagnostics()
                                            }
                                        } finally {
                                            running.forEach { it.cancel() }
                                        }
                                    }
                                }
                                return@coroutineScope verified
                            }
                            candidates.forEach { rejectedUrls += it.stream.url }
                            candidates.clear()
                            bestTierRank = -1
                            bestTierSinceMs = System.currentTimeMillis()
                            if (pendingJobs.isEmpty()) break
                        }
                    }
                }
            } finally {
                if (!backgroundDrainLaunched) {
                    // Deadline or completion: providers still pending
                    // at the deadline timed out — say so per addon
                    // instead of silently dropping them.
                    if (pendingJobs.isNotEmpty() &&
                        System.currentTimeMillis() >= deadlineMs
                    ) {
                        synchronized(diagLock) {
                            pendingJobs.forEach { diagTimedOut += it.id }
                        }
                    }
                    emitDiagnostics()
                    running.forEach { it.cancel() }
                }
            }
            val settled = if (collectAll) {
                candidates
            } else {
                // Probe inside the same deadline: a candidate found
                // at the end of the budget is kept unprobed for the
                // audition instead of being probed past the deadline
                // and then dropped by an outer timeout.
                candidates.toList()
            }
            if (tierRejected > 0 &&
                settled.none { it.stream.format.isLossless == true }
            ) {
                onDiagnostic?.invoke(
                    "only 24-bit Hi-Res available; Lossless (16-bit) is selected",
                )
            }
            // No lossless candidate and a provider was never asked:
            // the pipeline reason names that provider and why,
            // instead of a generic no-candidate line.
            if (purpose == LosslessPurpose.PLAYBACK &&
                excludedReasons.isNotEmpty() &&
                settled.none {
                    it.stream.format.isLossless == true ||
                        it.stream.format.isDolbyAtmos
                }
            ) {
                onDiagnostic?.invoke(excludedReasons.joinToString("; "))
            }
            settled.sortedWith { a, b ->
                LosslessPolicy.compare(b, a, atmosWanted, prefersHiRes)
            }
        }
    }

    /**
     * Probe-verifies the best few candidates in parallel, dropping
     * only definitive rejections (404/410/lossy content-type) so
     * selection falls back to the next enabled source. A 401/403
     * probe is inconclusive and keeps its candidate — signed FLAC
     * CDNs refuse probes they would serve to the player — and the
     * pre-swap audition has the final word either way. Every
     * non-playable verdict is reported through [onDiagnostic] with
     * its exact reason, so a fallback is never silent.
     *
     * The probe runs inside the search deadline ([deadlineMs]): a
     * candidate found at the end of the budget is kept unprobed
     * rather than probed past the deadline and dropped by whatever
     * timeout was stacked outside it.
     */
    private suspend fun probeCandidates(
        candidates: List<LosslessPolicy.Candidate>,
        wantsAtmos: Boolean,
        prefersHiRes: Boolean,
        deadlineMs: Long = Long.MAX_VALUE,
        onDiagnostic: ((String) -> Unit)? = null,
        onStage: ((String) -> Unit)? = null,
        target: TrackMatcher.Target? = null,
    ): List<LosslessPolicy.Candidate> {
        if (candidates.isEmpty()) return emptyList()
        onStage?.invoke("Probing lossless candidates...")
        val sorted = candidates.sortedWith { a, b ->
            LosslessPolicy.compare(b, a, wantsAtmos, prefersHiRes)
        }
        val timeoutMs = LosslessPolicy.probeTimeoutMs(deadlineMs, System.currentTimeMillis())
        if (timeoutMs < 250L) return sorted
        // Three opens, not six: every probe is a signed-URL
        // open, and probe+race+warm+audition+seek+reopen
        // exhausts single-use/TTL URLs before the swap.
        // Candidates past the shortlist stay unprobed for
        // audition fall-through, exactly as a late-found
        // candidate does.
        val shortlist = sorted.take(3)
        val verdicts = coroutineScope {
            shortlist.map { candidate ->
                async(Dispatchers.IO) { candidate to probePlayable(candidate.stream, timeoutMs) }
            }.awaitAll()
        }
        verdicts
            .filter { it.second.verdict != LosslessPolicy.ProbeVerdict.PLAYABLE }
            .forEach { (candidate, outcome) ->
                TrackLog.w(
                    TAG,
                    "lossless probe ${outcome.verdict} for " +
                        "${candidate.stream.sourceName ?: "source"}: ${outcome.reason}",
                )
                onDiagnostic?.invoke(outcome.reason)
            }
        val rejected = verdicts
            .filter { it.second.verdict == LosslessPolicy.ProbeVerdict.REJECTED }
            .map { it.first.stream.url }
            .toSet()
        // A definitively dead URL leaves the shared cache and is
        // tombstoned: the cached-only short-circuit must not hand
        // it back on the next attempt, and a fresh search must not
        // settle on it again.
        if (target != null) {
            rejected.forEach { url ->
                evictCachedCandidate(target.title, target.artist, url)
            }
        }
        return sorted.filterNot { it.stream.url in rejected }
    }

    /** A probe verdict with the exact reason behind it, for status. */
    internal data class ProbeOutcome(
        val verdict: LosslessPolicy.ProbeVerdict,
        val reason: String,
    )

    /**
     * URLs worth probing for [stream], in order: the original URL
     * exactly as playback will open it first, then its https form
     * only if that differs. Probing a rewritten URL playback never
     * uses proved nothing about the stream actually on offer — and
     * on hosts whose signed URL is scheme-sensitive it manufactured
     * the 403 that rejected a working FLAC.
     */
    internal fun probeUrls(stream: SourceStream): List<String> {
        val original = stream.url.trim()
        val https = LosslessAudioProvider.forceHttps(original)
        return listOf(original, https).distinct()
    }

    /**
     * Cheap pre-swap verify: one 1KB range probe. Only a
     * definitive rejection (404/410, lossy content-type,
     * private-address refusal) fails the candidate before
     * the cut; inconclusive keeps it and the swap proof
     * decides. Rejected URLs are tombstoned by the caller.
     */
    internal suspend fun cheapVerify(stream: SourceStream): ProbeOutcome =
        withContext(Dispatchers.IO) { probePlayable(stream, 2_500L) }

    private fun probePlayable(stream: SourceStream, timeoutMs: Long): ProbeOutcome {
        val claimsLossless = stream.format.isLossless == true
        var last: ProbeOutcome? = null
        // One deadline across both probe URLs: each used to get the
        // full timeout sequentially, overrunning the search budget
        // by up to a whole second probe.
        val probeDeadlineMs = System.currentTimeMillis() + timeoutMs
        for (url in probeUrls(stream)) {
            val urlTimeoutMs = probeDeadlineMs - System.currentTimeMillis()
            if (urlTimeoutMs < 250L) break
            // Manifests and inline data cannot be range-probed as
            // audio; the audition proves those.
            if (!(url.startsWith("https://") || url.startsWith("http://")) ||
                url.substringBefore('?').endsWith(".mpd", ignoreCase = true) ||
                url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
            ) {
                return ProbeOutcome(
                    LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
                    "${stream.sourceName ?: "source"} probe skipped (manifest/inline)",
                )
            }
            val outcome = runCatching {
                val builder = okhttp3.Request.Builder().url(url)
                // The same headers playback opens the stream with,
                // provider headers included; Range last so a provider
                // header cannot silently replace the probe range.
                withPlaybackHeaders(stream.headers).forEach { (k, v) -> builder.header(k, v) }
                builder.header("Range", "bytes=0-1023")
                builder.header("Accept", "*/*")
                // Guarded like playback: a probe is a fetch of an
                // extension/addon-returned URL, redirects included.
                val client = com.music.bitchord.extensions.SafeNet.guardedClient(
                    com.music.bitchord.data.Http.client.newBuilder()
                        .connectTimeout(urlTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                        .readTimeout(urlTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                        .callTimeout(urlTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                        .build(),
                    exemptHost = SourceRegistry::isUserConfiguredMediaHost,
                )
                client.newCall(builder.build()).execute().use { response ->
                    // Drain nothing: headers alone classify the answer.
                    // 200 (range ignored) and 206 are both playable,
                    // as is application/octet-stream.
                    val contentType = response.header("Content-Type")
                    // 200 with a body far past the 1KB range
                    // asked for: this server ignores Range.
                    if (response.code == 200 &&
                        (response.body?.contentLength() ?: 0L) > 4096L
                    ) {
                        noteRangeIgnoring(stream.url)
                    }
                    ProbeOutcome(
                        LosslessPolicy.probeVerdict(response.code, contentType, claimsLossless),
                        LosslessPolicy.probeReason(
                            response.code, contentType, claimsLossless, stream.sourceName,
                        ),
                    )
                }
            }.getOrElse { failure ->
                // A private-address refusal is definitive, not
                // inconclusive: the candidate must not be kept for
                // an audition that would fetch the same target.
                if (com.music.bitchord.extensions.SafeNet.isRefusal(failure)) {
                    ProbeOutcome(
                        LosslessPolicy.ProbeVerdict.REJECTED,
                        "${stream.sourceName ?: "source"} refused: " +
                            (failure.message ?: "local address"),
                    )
                } else {
                    ProbeOutcome(
                        LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
                        "${stream.sourceName ?: "source"} probe failed: " +
                            (failure.message ?: failure.javaClass.simpleName),
                    )
                }
            }
            last = outcome
            // Only a definitive rejection earns the https retry; an
            // inconclusive answer already keeps the candidate.
            if (outcome.verdict != LosslessPolicy.ProbeVerdict.REJECTED) return outcome
        }
        return last ?: ProbeOutcome(
            LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
            "${stream.sourceName ?: "source"} probe inconclusive",
        )
    }

    /**
     * Parallel first-ready race over [candidates]: every lossless
     * candidate fetches a 128KB range at the byte offset the live
     * position maps to, all at once, capped at 3.5s. The audition
     * itself stays serial (one forced-stream slot, one cache
     * rendition, one decoder), but which candidate it tries first
     * is now measured delivery speed at the swap point instead of
     * catalogue order — a huge slow file no longer blocks a small
     * fast one behind it. Winners keep their measured order;
     * failures/timeouts keep fastest-first order behind them.
     * Range bytes are discarded; the audition re-fetches through
     * the cache exactly as before.
     */
    suspend fun raceCandidates(
        candidates: List<SourceStream>,
        positionMs: Long,
    ): List<SourceStream> {
        val ordered = LosslessPolicy.auditionOrder(candidates)
        val lossless = ordered.filter { it.format.isLossless == true }
        if (lossless.size < 2) return ordered
        // Race at most three: each racer is another
        // signed-URL open, and the audition order already
        // puts the plausible winners first.
        val timed = coroutineScope {
            lossless.take(3).map { stream ->
                async(Dispatchers.IO) {
                    stream to rangeRaceMs(stream, positionMs)
                }
            }.awaitAll()
        }
        val ready = timed.filter { it.second != null }
            .sortedBy { it.second }
            .map { it.first }
        if (ready.isEmpty()) return ordered
        val rest = ordered.filter { it !in ready }
        TrackLog.d(
            TAG,
            "lossless race: ${ready.first().sourceName ?: "source"} " +
                "${ready.first().format.summary} ready first of " +
                "${lossless.size} candidate(s)",
        )
        return ready + rest
    }

    /** Milliseconds to pull 128KB at [positionMs]'s offset, or null. */
    private fun rangeRaceMs(stream: SourceStream, positionMs: Long): Long? {
        val url = stream.url.trim()
        if (!(url.startsWith("https://") || url.startsWith("http://")) ||
            url.substringBefore('?').endsWith(".mpd", ignoreCase = true) ||
            url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
        ) {
            return null
        }
        val kbps = LosslessPolicy.effectiveKbps(stream)
        val offset = if (kbps != Int.MAX_VALUE && positionMs > 0) {
            kbps.toLong() * positionMs / 8L
        } else {
            0L
        }
        val startedAt = System.currentTimeMillis()
        return runCatching {
            val builder = okhttp3.Request.Builder().url(url)
            withPlaybackHeaders(stream.headers).forEach { (k, v) ->
                builder.header(k, v)
            }
            builder.header("Range", "bytes=$offset-${offset + 128L * 1024L - 1}")
            builder.header("Accept", "*/*")
            val client = com.music.bitchord.extensions.SafeNet.guardedClient(
                com.music.bitchord.data.Http.client.newBuilder()
                    .connectTimeout(3_500L, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .readTimeout(3_500L, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .callTimeout(3_500L, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .build(),
                exemptHost = SourceRegistry::isUserConfiguredMediaHost,
            )
            client.newCall(builder.build()).execute().use { response ->
                if (response.code !in 200..299) return@use null
                // Range ignored: the bytes arriving are from
                // byte 0, not the swap offset — timing them
                // as swap-point delivery is false proof, and
                // reading on spends the signed URL. Note it
                // for the audition-from-zero path instead.
                if (rangeWasIgnored(
                        response.code, offset,
                        response.header("Content-Range"),
                    )
                ) {
                    noteRangeIgnoring(stream.url)
                    return@use null
                }
                val body = response.body ?: return@use null
                val buffer = ByteArray(32 * 1024)
                var read = 0L
                val input = body.byteStream()
                while (read < 128L * 1024L) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    read += count
                }
                if (read < 32L * 1024L) {
                    null
                } else {
                    System.currentTimeMillis() - startedAt
                }
            }
        }.getOrNull()
    }

    /**
     * The single best healthy lossless stream for playback, or null.
     * This is the background upgrade's resolver: instant-start lossy
     * playback is already audible while this runs inside its budget.
     */
    suspend fun resolveBestLossless(
        target: TrackMatcher.Target,
        timeoutMs: Long = losslessUpgradeBudgetMs(),
        wantsAtmos: Boolean = atmosAskAllowedNow(),
        trackIdHint: String? = null,
        servedBy: String? = null,
        allowLossy: Boolean = false,
    ): SourceStream? {
        val cached = if (losslessAllowedNow()) {
            tierOrdered(
                getCachedUMtifyStreams(target, allowAtmos = wantsAtmos).filter {
                    !it.belowRequest &&
                        (it.format.isLossless == true || (wantsAtmos && it.format.isDolbyAtmos)) &&
                        !LosslessPolicy.durationSeverelyMismatched(it.durationSec, target.durationSec)
                },
            ).firstOrNull()
        } else {
            null
        }
        if (cached != null) return cached
        val best = resolveLosslessCandidates(
            target = target,
            timeoutMs = timeoutMs,
            wantsAtmos = wantsAtmos,
            purpose = LosslessPurpose.PLAYBACK,
            trackIdHint = trackIdHint,
            servedBy = servedBy,
            allowLossy = allowLossy,
            includeCooldownSources = true,
        ).firstOrNull()?.stream
        if (best != null && (best.format.isLossless == true || best.format.isDolbyAtmos)) {
            rememberUMtifyStream(target.title, target.artist, best)
        }
        return best
    }

    /**
     * The copy of a track about to be downloaded that is worth keeping over
     * YouTube's, or null when nothing configured has one.
     *
     * The download path has never come through here. It resolves YouTube
     * directly — see
     * [resolveForDownload][com.music.bitchord.data.innertube.StreamResolver.resolveForDownload]
     * — so someone with a FLAC server ranked above YouTube was *streaming* the
     * FLAC and *downloading* a transcode of the same recording. This closes that
     * gap, and it is the only search in this class whose result becomes a file.
     *
     * ### The order it asks in
     *
     *  1. **Bit-exact, in rank order** — on the Lossless rung only, since that
     *     is the only rung asking for it. The first source that hands back a
     *     genuinely lossless file wins outright and nothing else is asked: it is
     *     the whole point of the setting and no bitrate competes with it.
     *  2. **The best lossy copy otherwise.** A lossless source that settled for
     *     a transcode is not thereby wasted — its offer is kept and weighed
     *     against what the lossy sources hold, and the better rendition wins on
     *     [isBetter]. This is where JioSaavn's 320kbps AAC comes in: it outranks
     *     YouTube for playback and used to be skipped entirely here, so a track
     *     streamed at 320 was filed at whatever YouTube's ladder gave.
     *  3. **YouTube**, by this returning null. Which is not a failure — see the
     *     floor below for when it is deliberately preferred.
     *
     * Steps 1 and 2 are started together rather than in sequence. A module
     * search runs to twenty seconds and JioSaavn answers in about four tenths of
     * one, and the whole lookup is bounded by `Downloads.SOURCE_LOOKUP_MS` —
     * queued behind the modules, the fast source would routinely have the
     * timeout land on it and the download would fall to YouTube holding a 320
     * it never got to hear about. Same reasoning as [bestAcross], for the same
     * measured reason.
     *
     * On the **High** rung step 1 is empty and every ranked source goes into
     * step 2's race, asked for [StreamRequest.Best]. A bit-exact answer to that
     * is refused rather than kept: someone who chose High over Lossless chose
     * the smaller file, and a FLAC filed under this setting would additionally
     * be missed by the already-on-disk check in `Downloads.prepare` — which only
     * looks for lossless extensions when the setting keeps lossless — and so be
     * re-downloaded on every pass through the queue.
     *
     * ### The floor, and why a lossy answer can still lose to YouTube
     *
     * A lossy candidate is only kept if it beats [YOUTUBE_BEST_AAC_KBPS] — the
     * top of YouTube's own AAC ladder. Anything at or under that is trading one
     * lossy copy for another and giving up the more reliable fetch to do it,
     * which is what the old blanket refusal of settle-fors was really protecting
     * against. So a 320 wins and a module's 128kbps MP3 does not, and neither
     * does a format that never stated a bitrate: a download has to *name the
     * file* before the first byte lands, and an unstated rendition is nothing to
     * judge. That last part is stricter than [streamBest]'s
     * [statesNothingLossy] allowance, deliberately — playback can hand an
     * undescribed URL to the decoder and let it work the codec out.
     *
     * ### Which settings get this far
     *
     * [DownloadQuality.LOSSLESS][com.music.bitchord.data.settings.DownloadQuality.LOSSLESS]
     * and [DownloadQuality.HIGH][com.music.bitchord.data.settings.DownloadQuality.HIGH];
     * not [DownloadQuality.STANDARD][com.music.bitchord.data.settings.DownloadQuality.STANDARD].
     * Standard is a 128kbps ceiling chosen to fit more on the device, and a
     * source cannot be asked for *that* rung — only for the best it has, which
     * is a bigger file than the setting exists to avoid. YouTube's ladder is the
     * only one that can be capped, so Standard stays entirely YouTube's.
     *
     * Note which setting decides this, since it used to be the wrong one: the
     * connection's ceiling ended this here instead, which meant a download on
     * mobile data took a transcode of a recording the user owns losslessly. That
     * was a data-plan setting deciding what a permanent file was made of, and
     * [AppSettings.wifiOnlyDownloads] does the data-plan job properly now —
     * before a byte is fetched rather than by quietly downgrading the result.
     *
     * @param target the recording to look for, off the row being downloaded. A
     *   blank title can only produce a wrong match; a null runtime is allowed
     *   and costs the length check rather than the search.
     * @param request what the download is for, pinned by the caller for the
     *   duration of one file — see [requestForDownload].
     */
    suspend fun forDownload(
        target: TrackMatcher.Target,
        request: StreamRequest = requestForDownload(),
    ): SourceStream? = coroutineScope {
        if (target.title.isBlank()) return@coroutineScope null
        val wantsLossless = when (request) {
            is StreamRequest.Lossless -> true
            is StreamRequest.Best -> false
            // Standard, and the one rung the sources are no use for: it is a
            // ceiling of 128kbps chosen to fit more on the device, and a source
            // has no way to be asked for *that* rung rather than for the best it
            // has. JioSaavn's 320 is not a better answer to it, it is the wrong
            // answer to it. YouTube's ladder is the only one that can be capped.
            is StreamRequest.Capped -> return@coroutineScope null
        }
        // [SourceRegistry.active] rather than the playback list: a download is
        // not budgeted by the connection's streaming ceiling. What it keeps is
        // [DownloadQuality]'s answer and what it may spend is
        // [AppSettings.wifiOnlyDownloads]'s, and a mobile-data rung of Medium
        // has no business deciding that a file saved over Wi-Fi later is a
        // YouTube one. Minus any addon whose manifest says `allowDownloads: 0`:
        // that one plays, but the file comes from whoever is next in line.
        val active = SourceRegistry.activeForDownload()
        // YouTube can be switched off, and a download still goes to it when
        // nothing here answers — the download path never consults this list. So
        // an absent YouTube means everything enabled outranks it, which is
        // already what [rankedAbove] says about a config that isn't in the list.
        val ranked = sourcesAheadOfYouTube(active)
        val strictLength = target.durationSec != null

        // Who is in the bit-exact walk, and who is left to the race below it.
        //
        // On the High rung nobody is: there is no lossless answer to look for,
        // so every ranked source goes into the race and competes on rendition
        // alone. That is what puts JioSaavn's 320 in front of YouTube's AAC for
        // a setting whose own description is "best AAC on offer".
        val bitExact = if (wantsLossless) ranked.filter { it.kind.canServeLossless } else emptyList()
        val elsewhere = ranked - bitExact.toSet()

        // Asked now, read at the end — and raced rather than walked, because
        // these differ in speed by two orders of magnitude and the whole lookup
        // is on a clock. See [bestAcross], which takes the first answer that
        // clears the bar rather than the best of all of them: JioSaavn's four
        // tenths of a second is what that rule is tuned for, and a module that
        // beats it to the line with something thin is a case the floor below
        // catches by sending the download to YouTube.
        val elsewhereBest = async {
            bestAcross(
                elsewhere,
                target,
                // Their best lossy rendition, whichever rung is being served.
                // Putting the lossless request to a source that cannot meet it
                // would only come back marked [SourceStream.belowRequest] to
                // say so.
                StreamRequest.Best,
                waitForAll = true,
                strictLength = strictLength,
            ) { source, stream ->
                // Bit-exact audio is *over* budget on the High rung, not a
                // bonus on it. Someone who picked High over Lossless picked the
                // ~8MB file, and a FLAC filed under this setting would also be
                // missed by the already-on-disk check in `Downloads.prepare`,
                // which only looks for lossless extensions when the setting
                // keeps lossless — so it would be re-downloaded every time.
                val ok = wantsLossless || stream.format.isLossless != true
                if (!ok) {
                    TrackLog.d(
                        TAG,
                        "${source.displayName} offered ${stream.format.summary}; " +
                            "more than this download asked for",
                    )
                }
                ok
            }
        }

        // The best lossy copy seen so far and who offered it — carried together
        // so the log line at the end can say where the file came from, which is
        // the only record of it there will be once it is on disk.
        var best: Pair<MusicSource, SourceStream>? = null
        for (source in bitExact) {
            val stream = matchAndStream(
                source,
                target,
                // The request the guard above already narrowed, rather than a
                // second statement of it that could drift from the first.
                request,
                waitForAll = true,
                strictLength = strictLength,
            ) ?: continue
            // Dolby Atmos is not bit-exact PCM, but it is the native premium
            // rendition that playback already prefers.  Keep it on the same
            // first-class download path instead of throwing it away and
            // falling back to YouTube solely because it has no bitrate tag.
            if (stream.format.isLossless == true || stream.format.isDolbyAtmos) {
                TrackLog.d(
                    TAG,
                    "download: '${target.title}' from ${source.displayName} at ${stream.format.summary}",
                )
                // Nothing is waiting on it any more, and leaving it running
                // would hold this whole call open on a source whose answer has
                // just been beaten by the requested premium rendition.
                elsewhereBest.cancel()
                return@coroutineScope stream
            }
            TrackLog.d(
                TAG,
                "${source.displayName} offered ${stream.format.summary} to download; not lossless or Dolby",
            )
            if (isBetter(stream.format, best?.second?.format)) best = source to stream
        }

        // Nothing bit-exact anywhere — or nothing was being looked for.
        // Whatever is left competes on rendition alone, wherever it came from.
        elsewhereBest.await()?.let { (source, stream) ->
            if (isBetter(stream.format, best?.second?.format)) best = source to stream
        }
        val (winner, chosen) = best ?: return@coroutineScope null
        if (!beatsYouTubeAac(chosen.format)) {
            TrackLog.d(
                TAG,
                "best offered for '${target.title}' is ${winner.displayName}'s " +
                    "${chosen.format.summary}; taking YouTube's AAC over that",
            )
            return@coroutineScope null
        }
        TrackLog.d(
            TAG,
            "download: '${target.title}' from ${winner.displayName} at ${chosen.format.summary}, " +
                "over YouTube's AAC",
        )
        chosen
    }

    /**
     * Whether a lossy [candidate] is worth keeping as a file over whatever
     * YouTube's own AAC ladder would have given for the same track.
     *
     * The floor under [forDownload]'s step 2, and deliberately a floor rather
     * than a comparison: see [YOUTUBE_BEST_AAC_KBPS] for why the rung YouTube
     * actually holds is not worth the walk it would take to find out.
     *
     * An unstated bitrate is a no. A download has to name the file before the
     * first byte lands, and a rendition that described itself as nothing is
     * nothing to weigh against the alternative — which is stricter than
     * [streamBest]'s [statesNothingLossy] allowance, deliberately: playback can
     * hand an undescribed URL to the decoder and let it work the codec out.
     */
    internal fun beatsYouTubeAac(candidate: StreamFormat): Boolean =
        (candidate.kbps ?: 0) > YOUTUBE_BEST_AAC_KBPS

    /**
     * Whether [candidate] is enough better than [playing] to be worth the
     * break in the audio that swapping to it costs.
     *
     * Lossless always is: it is what was asked for, and the whole point.
     *
     * A lossy candidate has to clear [UPGRADE_MIN_GAIN_KBPS] over what is
     * already playing, which is deliberately a wide gap rather than a strict
     * improvement. Bitrate compares poorly across codecs — Opus at 160kbps
     * and AAC at 256kbps are much the same thing to listen to — so a margin
     * narrow enough to be codec-sensitive would be a margin that buys a seam
     * in the audio for nothing. 160 to 320 clears it; 128 to 192 does not.
     */
    internal fun worthSwapping(candidate: StreamFormat, playing: StreamFormat?): Boolean {
        // Never away from an immersive mix. A FLAC is a better *copy* and a
        // worse *mix* once Atmos is what the listener chose, and cutting one in
        // over the other mid-song is a downgrade dressed as an upgrade.
        // [QualityUpgrade.needsLosslessFollowUp] already treats Atmos as final,
        // so this is the belt to that braces — it also covers the late answer
        // that arrives from a pass started before the Atmos stream landed.
        if (playing?.isDolbyAtmos == true && !candidate.isDolbyAtmos) return false
        // Plain Lossless is 16-bit only, on every swap path.
        if (!tierAllowsNow(candidate)) return false
        if (candidate.isLossless == true || candidate.isDolbyAtmos) return true
        val gain = (candidate.kbps ?: return false) - (playing?.kbps ?: return false)
        return gain >= UPGRADE_MIN_GAIN_KBPS
    }

    /**
     * Whether two runtimes are close enough to be the same recording, for a
     * swap into a track that is already playing.
     *
     * The same [UPGRADE_DRIFT_SEC] bar [matchAndStream] applies to the
     * candidates it finds itself, exposed for the one candidate it doesn't:
     * the live lookup [QualityUpgrade][com.music.bitchord.playback.QualityUpgrade]
     * inherits when the fallback wins the race.
     *
     * Either side being unknown is a no. An unverifiable length is not a
     * length that agrees, and the cost of being wrong here is a listener's
     * song replaced mid-play by a different cut of it.
     */
    fun sameRecordingAs(candidateSec: Int?, playingSec: Int?): Boolean {
        // Unknown stated duration is not a mismatch: extension/addon
        // answers often omit it, and the download picker lists those
        // candidates regardless. The pre-swap audition measures the
        // actual file against the playing track with the user's slack
        // before anything is cut, so this pre-check only refuses the
        // obviously different recording (severe mismatch).
        return !LosslessPolicy.durationSeverelyMismatched(candidateSec, playingSec)
    }

    /**
     * Whether anything outranks YouTube right now — i.e. whether a YouTube
     * track is worth offering around before it is resolved.
     *
     * YouTube Music is ALWAYS the absolute last resort whenever any non-YouTube
     * playback source (UMtify, JioSaavn, SoundCloud, custom addon) is active.
     */
    fun canSubstituteForYouTube(): Boolean =
        losslessAllowedNow() ||
            SoundCloudProvider.isEnabled ||
            SourceRegistry.activeForPlayback().any { it.kind != SourceKind.YOUTUBE }

    /**
     * All active non-YouTube sources in the listener's configured priority order.
     * YouTube Music is always kept last regardless of list ordering.
     */
    private fun sourcesAheadOfYouTube(active: List<MusicSource>): List<MusicSource> =
        active.filter { it.kind != SourceKind.YOUTUBE }

    /**
     * The sources ranked above [configId], in order.
     *
     * A config that isn't in [active] ranks last: it is disabled or incomplete,
     * and everything that *is* enabled is worth trying ahead of it.
     */
    private fun rankedAbove(configId: String, active: List<MusicSource>): List<MusicSource> =
        active.indexOfFirst { it.configId == configId }
            .let { if (it < 0) active.size else it }
            .let { active.take(it) }

    /**
     * The best stream the configured [sources] can serve for [target] — **all
     * of them asked at once** — or null if none of them has the recording.
     *
     * ### Why they race rather than queue
     *
     * Asking them in rank order is the obvious reading of an ordered list, and
     * it is wrong here, because the sources differ in speed by nearly two orders
     * of magnitude. Measured on '9:45':
     *
     * ```
     *   JioSaavn        search 245ms + stream 131ms   ≈ 0.4s
     *   Ricky's Addon   search → settled stream       ≈ 13.5s
     * ```
     *
     * Queued behind the module, JioSaavn's answer arrives at ~14s. Nobody is
     * waiting that long for a song to start, so YouTube wins the race in
     * [PlaybackService][com.music.bitchord.playback.PlaybackService]'s
     * `resolveWithModulePriority` every single time and the listener gets
     * 160kbps Opus — while a 320kbps copy sat four tenths of a second away.
     * Raced, the same answer arrives before YouTube's own walk finishes and the
     * track starts on it.
     *
     * ### What rank still decides, and what it no longer does
     *
     * Rank decides who is *asked* — [rankedAbove] is still what builds this list
     * — and it breaks ties between answers that arrive together, since each
     * sweep folds in everything that has already crossed the line and picks the
     * best of them with [isBetter]. What it no longer does is let a slow
     * favourite hold up a fast alternative.
     *
     * **A slow source is not thereby lost.** Whatever is returned here starts
     * playing; if it is [SourceStream.belowRequest] the track is marked for a
     * second look, and [upgradeFor] then asks *every* source again with no time
     * limit and swaps up only if what comes back genuinely beats what is playing
     * — see [worthSwapping]. So a module that needed thirteen seconds to find a
     * FLAC still gets to serve it, mid-track, and one that needed thirteen
     * seconds to find a 128kbps MP3 is correctly ignored. That is the trade this
     * whole path exists to make: sound now, quality shortly after.
     *
     * On the latency-critical path, sources still running when an answer is
     * taken are cancelled — the second look re-asks them properly, and leaving
     * them running would spend a listener's radio on a result nothing is waiting
     * for. The background-upgrade path passes [waitForAll], however: it already
     * chose to wait for every source's patient search window, so it must also
     * collect the resulting streams before choosing. Previously that flag only
     * reached each source's search call; this loop still returned the first
     * usable stream and cancelled the rest, which could discard an exact Tidal
     * FLAC or JioSaavn 320 result during an upgrade.
     *
     * @return the winning source alongside its stream, so callers can name it in
     *   a log line without searching the list again.
     */
    internal suspend fun bestAcross(
        sources: List<MusicSource>,
        target: TrackMatcher.Target,
        request: StreamRequest,
        waitForAll: Boolean = false,
        strictLength: Boolean = false,
        requireSharedArtist: Boolean = false,
        accept: (MusicSource, SourceStream) -> Boolean = { _, _ -> true },
    ): Pair<MusicSource, SourceStream>? = coroutineScope {
        val sourceByJob = sources.associateBy { source ->
            async {
                source to matchAndStream(
                    source,
                    target,
                    request,
                    waitForAll,
                    strictLength,
                    requireSharedArtist,
                )
            }
        }
        val running: MutableList<Deferred<Pair<MusicSource, SourceStream?>>> = sourceByJob.keys.toMutableList()
        var best: Pair<MusicSource, SourceStream>? = null
        try {
            while (running.isNotEmpty()) {
                val first = select {
                    running.forEach { candidate -> candidate.onAwait { candidate } }
                }
                // Anything that crossed the line while that one was being waited
                // on is already sitting there. Folding those in costs no time at
                // all and is what lets rank break a tie between two sources that
                // both answered quickly.
                val ready = listOf(first) + running.filter { it !== first && it.isCompleted }
                running -= ready.toSet()
                for (done in ready) {
                    val (source, stream) = done.await()
                    if (stream == null) continue
                    if (!accept(source, stream)) continue
                    if (isBetter(stream.format, best?.second?.format)) best = source to stream
                }
                // Playback needs the first usable answer so sound can start.
                // An upgrade is different: it runs while audio is already
                // playing, and its caller explicitly requested every source's
                // patient result. Let every source finish so a fast lower tier
                // cannot cancel a later, better rendition.
                // Furthermore, if Lossless was requested and our best result so far is lossy,
                // do not cancel while lossless-capable sources (e.g. UMtify HQ addon) are still running.
                val waitingForLossless = request is StreamRequest.Lossless &&
                    best?.second?.format?.isLossless != true &&
                    running.any { job ->
                        val src = sourceByJob[job]
                        src != null && (src.kind.canServeLossless || src is AddonSource)
                    }
                if (best != null && !waitForAll && !waitingForLossless) break
            }
        } finally {
            running.forEach { it.cancel() }
        }
        best
    }

    /**
     * Searches [source] for the recording in [target] and streams it if one of
     * the answers really is that recording — see [TrackMatcher].
     *
     * Each query the matcher offers is tried in turn, because the first one
     * failing is usually the catalogue disagreeing about how a track is
     * *filed*, not about whether it holds it. Stopping at the first empty
     * answer is what made a source look like it was missing half of what it
     * had. A source that *throws* still gets no second chance: that is its
     * server having a problem, and asking it again differently won't fix it.
     *
     * @param waitForAll holds a multi-backend search open for every backend
     *   instead of answering from whichever of them are quick — affordable only
     *   when nobody is waiting on the first note.
     * @param strictLength requires a candidate's runtime to agree with
     *   [target]'s to within [UPGRADE_DRIFT_SEC]. Kept apart from [waitForAll]
     *   because it is only meaningful when the target *has* a runtime:
     *   [TrackMatcher.withinSeconds] answers false for every candidate against a
     *   null one, so asking for this against a target that never carried a
     *   duration is not a strict search but an empty one.
     */
    private suspend fun matchAndStream(
        source: MusicSource,
        target: TrackMatcher.Target,
        request: StreamRequest,
        waitForAll: Boolean = false,
        strictLength: Boolean = false,
        requireSharedArtist: Boolean = false,
    ): SourceStream? {
        val wantsLossless = request is StreamRequest.Lossless
        var bestFallback: SourceStream? = null
        for (query in TrackMatcher.queries(target)) {
            val candidates = attempt(source) {
                if (source is AddonSource) {
                    source.searchWithIsrc(
                        query = query,
                        limit = MATCH_CANDIDATES,
                        request = request,
                        isrc = target.isrc,
                    )
                } else {
                    source.search(
                        query,
                        limit = MATCH_CANDIDATES,
                        waitForAll = waitForAll,
                        // The search and the stream are one question here: a
                        // catalogue that files its rows by tier should describe
                        // them at the tier this is about to ask for.
                        request = request,
                    )
                }
            } ?: return bestFallback
            var matches = TrackMatcher.ranked(candidates, target)
            if (requireSharedArtist) {
                matches = matches.filter { TrackMatcher.sharesArtist(target.artist, it.artist) }
            }
            // JioSaavn can return different audio under the same title and
            // artist on different releases. With no album on the requested
            // track there is no honest way to choose between those rows;
            // duration is not enough when the wrong recording is only a
            // second away. Treat it as this source missing and retain the
            // known-correct fallback.
            if (source.kind == SourceKind.JIOSAAVN &&
                TrackMatcher.hasConflictingAlbums(matches, target)
            ) {
                val canonical = TrackMatcher.uniquelyMostCreditedCloseMatch(matches, target)
                if (canonical == null) {
                    TrackLog.w(
                        TAG,
                        "${source.displayName} returned conflicting albums for '${target.title}'; refusing to guess",
                    )
                    continue
                }
                TrackLog.d(
                    TAG,
                    "${source.displayName} resolved conflicting albums for '${target.title}' " +
                        "using the uniquely fullest credit: '${canonical.artist}'",
                )
                matches = listOf(canonical)
            }
            // The extra bar for standing in for one specific recording: the
            // replacement has to be the same *length*, to the second or so. A
            // title and an artist can agree across two different edits of a
            // song; a runtime that agrees this closely is one recording, and
            // nothing else is worth cutting a listener's audio for — or filing
            // on their device under the name of the track they asked for.
            if (strictLength) {
                matches = matches.filter { TrackMatcher.withinSeconds(it, target, lengthToleranceSec()) }
            }
            if (matches.isEmpty()) continue
            val chosen = streamBest(source, matches, target, request) ?: continue
            if (!wantsLossless || !chosen.belowRequest) {
                return chosen
            }
            bestFallback = betterOf(bestFallback, chosen)
        }
        return bestFallback
    }

    /**
     * Opens the best of [matches] that can actually serve [request].
     *
     * Two things happen here that a single "take the top match" cannot:
     *
     *  1. **Rows that advertise the tier asked for go first.** Every one of
     *     these is genuinely the recording, so which one plays is a question
     *     about quality, not identity — and a catalogue that has already said
     *     it holds a FLAC is a better place to ask for one than a catalogue
     *     that said nothing. Without this the order was confidence alone, and
     *     a 16-bit FLAC lost to a Deezer row over how its artists were spelt.
     *
     *  2. **What comes back is checked against what was asked for.** A module
     *     that cannot serve lossless does not always say so; some quietly walk
     *     their own fallback chain and hand back a 128kbps MP3 with the right
     *     title on it. Reading [StreamFormat] before accepting the URL is what
     *     turns that into "this one can't, try the next" instead of into the
     *     listener's evening.
     *
     * The under-quality stream is kept rather than dropped: if nothing better
     * exists anywhere, playing the MP3 is still better than skipping the
     * track. It is a floor, not a first choice.
     */
    /**
     * The matching rows, in the order they are worth opening.
     *
     * Two rules, and the order of them is the point:
     *
     *  1. **Length decides which recording, first.** When any candidate agrees
     *     with the runtime being asked for to within a couple of seconds, only
     *     the candidates that agree are eligible at all. A catalogue holding
     *     the track under its right title and right artist can still be
     *     holding a different *cut* of it — a DJ edit on a compilation, an
     *     extended mix — and the runtime is what separates those when nothing
     *     in the title does. If nothing agrees, nothing is excluded: the
     *     runtimes are simply not informative here and the score stands alone.
     *
     *  2. **Quality decides between equals, second.** Among rows that are the
     *     same recording, one advertising a lossless copy is the better place
     *     to ask. This was doing that job *first*, which is how a 185-second
     *     "Punjabi Dj Holi songs" cut beat the 180-second album track on the
     *     strength of the word `flac` in its listing. A declared tier is a
     *     reason to prefer one copy of a recording over another; it is not a
     *     reason to play a different recording.
     */
    internal fun preferred(
        matches: List<Song>,
        target: TrackMatcher.Target,
        wantsLossless: Boolean,
        prefersHiRes: Boolean = prefersHiResNow(),
    ): List<Song> {
        val sameLength = matches.filter { TrackMatcher.withinSeconds(it, target, lengthToleranceSec()) }
        val eligible = sameLength.ifEmpty { matches }
        // The immersive mix goes first when the listener asked for immersive
        // audio and the device can decode it. This is not a quality rung and
        // is not competing with one: a catalogue may publish the Atmos mix as
        // its own row rather than as an alternate rendition of the stereo one,
        // in which case no `?atmos=` hint on the stereo row can ever reach it
        // — picking the row *is* the only way to hear it. Ordering is enough;
        // [streamBest] stops at the first row that answers, and an Atmos
        // answer on a device that cannot play it was already refused upstream
        // by [ModuleSource.unplayable].
        if (atmosWanted()) {
            val immersiveFirst = eligible.sortedByDescending { it.sourceQuality == ModuleSource.DOLBY }
            if (immersiveFirst.firstOrNull()?.sourceQuality == ModuleSource.DOLBY) return immersiveFirst
        }
        if (!wantsLossless) return eligible
        val tierEligible = if (prefersHiRes) {
            eligible
        } else {
            eligible.filterNot {
                it.sourceHiRes && it.sourceQuality == ModuleSource.LOSSLESS
            }.ifEmpty { eligible.filter { it.sourceQuality != ModuleSource.LOSSLESS } }
        }
        // Tier priority follows the selector: Hi-Res Lossless opens
        // 24-bit rows first; plain Lossless opens 16-bit rows first and
        // Hi-Res rows last (streamBest skips a stated-24-bit answer).
        return tierEligible.sortedByDescending { song ->
            when {
                song.sourceQuality == ModuleSource.LOSSLESS && song.sourceHiRes ->
                    if (prefersHiRes) 3 else 0
                song.sourceQuality == ModuleSource.LOSSLESS ->
                    if (prefersHiRes) 2 else 3
                song.sourceQuality == null -> 1
                else -> 0
            }
        }
    }

    /**
     * Whether an immersive mix is worth preferring right now — the same gate
     * the playback side enforces in [ModuleSource.unplayable] and the
     * addon path sends its `?atmos=` hint on, asked in the one place that
     * chooses between rows.
     */
    private fun atmosWanted(): Boolean = atmosAskAllowedNow()

    /** User-configurable Stage 2 background FLAC search timeout in milliseconds (4s–15s, default 10s). */
    fun streamSearchTimeoutMs(): Long =
        AppSettings.streamSearchTimeoutSeconds.value.coerceIn(
            AppSettings.MIN_STREAM_SEARCH_TIMEOUT_SECONDS,
            AppSettings.MAX_STREAM_SEARCH_TIMEOUT_SECONDS,
        ) * 1_000L

    /** Synchronously checks the shared 15-minute UMtify cache for an immediate 0ms playback hit. */
    fun cachedIdealPlaybackStream(
        target: TrackMatcher.Target,
        wantsDolbyAtmos: Boolean,
        wantsLossless: Boolean,
    ): SourceStream? {
        if (target.title.isBlank() || target.isVideo || (!wantsDolbyAtmos && !wantsLossless)) return null
        if (!losslessAllowedNow()) return null
        return tierOrdered(
            getCachedUMtifyStreams(target, allowAtmos = wantsDolbyAtmos).filter {
                !it.belowRequest && ((wantsDolbyAtmos && it.format.isDolbyAtmos) || (wantsLossless && it.format.isLossless == true))
            },
        ).firstOrNull()
    }

    /**
     * Fast Stage 1/2 race over enabled non-YouTube sources (e.g., JioSaavn 320k, SoundCloud 256k)
     * in the user's configured `Sources` priority order so YouTube stays the absolute last resort.
     */
    suspend fun raceFastFallbackSources(
        target: TrackMatcher.Target,
        timeoutMs: Long = 2_400L,
        includeAllNonYouTube: Boolean = false,
    ): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        val fallbackSources = SourceRegistry.topPlaybackSources(16).let { all ->
            if (includeAllNonYouTube) all else all.filterNot { it is AddonSource || it.kind.canServeLossless }
        }
        if (fallbackSources.isEmpty()) return null
        val request = requestForNow()
        return withTimeoutOrNull(timeoutMs) {
            bestAcross(
                fallbackSources, target, request, waitForAll = false,
                // Fast fallback on a High connection is JioSaavn/
                // YouTube only: an addon asked for "best" answering
                // FLAC must not slip past the gate here.
                accept = { _, candidate ->
                gateAllows(candidate.format, losslessAllowedNow()) &&
                    tierAllowsNow(candidate.format)
            },
            )?.let { (source, stream) ->
                stream.copy(
                    sourceConfigId = stream.sourceConfigId ?: source.configId,
                ).withTruthfulLabel(
                    source.displayName,
                    fromExtension = source.isExternalSource(),
                )
            }
        }
    }

    /**
     * The ideal-tier (Atmos / lossless) stream for [target] from the
     * unified resolver — every enabled lossless source in parallel,
     * extensions included. This used to race only configured sources
     * plus backup mirrors, so an extension-only lossless setup was
     * invisible to the opening race and depended entirely on the
     * second look. Returns null immediately when the active network
     * does not allow lossless (mobile data = High).
     */
    suspend fun raceTopPlaybackSources(
        target: TrackMatcher.Target,
        wantsDolbyAtmos: Boolean,
        wantsLossless: Boolean,
        timeoutMs: Long = 2_500L,
        idealOnly: Boolean = false,
        trackIdHint: String? = null,
    ): SourceStream? {
        if (target.title.isBlank() || target.isVideo) return null
        if (!wantsDolbyAtmos && !wantsLossless) return null
        if (!losslessAllowedNow()) return null
        cachedIdealPlaybackStream(target, wantsDolbyAtmos, wantsLossless)?.let { cached ->
            TrackLog.d(TAG, "cache hit: '${target.title}' served instantly by ${cached.sourceName ?: "UMtify"} at ${cached.format.summary}")
            return cached
        }
        return resolveBestLossless(
            target = target,
            timeoutMs = timeoutMs,
            wantsAtmos = wantsDolbyAtmos,
            trackIdHint = trackIdHint,
            allowLossy = !idealOnly,
        )?.takeIf { stream ->
            !idealOnly ||
                (wantsDolbyAtmos && stream.format.isDolbyAtmos) ||
                (wantsLossless && stream.format.isLossless == true)
        }
    }

    /**
     * Resolves both (Dolby Atmos stream, Stereo Lossless FLAC stream)
     * from enabled sources concurrently — the unified resolver's
     * candidates, split by mix. Playback-gated: on a capped connection
     * this returns nothing rather than searching lossless sources.
     */
    suspend fun resolveAddonStreamsFor(
        target: TrackMatcher.Target,
        wantsDolbyAtmos: Boolean,
        wantsLossless: Boolean,
        timeoutMs: Long = losslessUpgradeBudgetMs(),
        trackIdHint: String? = null,
    ): Pair<SourceStream?, SourceStream?> {
        if (target.title.isBlank() || target.isVideo) return Pair(null, null)
        if (!losslessAllowedNow()) return Pair(null, null)
        val candidates = resolveLosslessCandidates(
            target = target,
            timeoutMs = timeoutMs,
            wantsAtmos = wantsDolbyAtmos,
            purpose = LosslessPurpose.PLAYBACK,
            trackIdHint = trackIdHint,
            collectAll = true,
        ).map { it.stream }
        val atmos = candidates.firstOrNull { it.format.isDolbyAtmos }
        val flac = tierOrdered(candidates).firstOrNull { it.format.isLossless == true }
        return Pair(
            if (wantsDolbyAtmos) atmos else null,
            if (wantsLossless) flac else null,
        )
    }

    /**
     * Every candidate the download picker may list from enabled
     * addon/extension sources — the unified resolver in collect-all
     * mode, so a row in the sheet and a playback upgrade come from
     * the exact same provider jobs, queries and headers.
     */
    suspend fun resolveAllAddonDownloadStreams(
        target: TrackMatcher.Target,
        wantsDolbyAtmos: Boolean,
        wantsLossless: Boolean,
        trackIdHint: String? = null,
        timeoutMs: Long = 15_000L,
        lateTimeoutMs: Long = timeoutMs,
        onProgress: ((List<SourceStream>) -> Unit)? = null,
        onProviderDiagnostics: ((List<String>) -> Unit)? = null,
        onPendingProviders: ((List<String>) -> Unit)? = null,
    ): List<SourceStream> {
        if (target.title.isBlank() || target.isVideo) return emptyList()
        val cached = getCachedUMtifyStreams(target, allowAtmos = wantsDolbyAtmos, forDownload = true)
        val resolved = resolveLosslessCandidates(
            target = target,
            timeoutMs = timeoutMs,
            wantsAtmos = wantsDolbyAtmos,
            purpose = LosslessPurpose.DOWNLOAD,
            trackIdHint = trackIdHint,
            collectAll = true,
            onProgress = { candidates ->
                // Every progress snapshot lands in the shared
                // cache as it arrives, not only the end-of-walk
                // list below: sheet-close-early and the outer cap
                // can no longer strand rows already shown.
                val streams = candidates.map { it.stream }
                rememberUMtifyStreams(target.title, target.artist, streams)
                onProgress?.invoke(streams)
            },
            onProviderDiagnostics = onProviderDiagnostics,
            onPendingProviders = onPendingProviders,
            lateTimeoutMs = lateTimeoutMs,
        ).map { it.stream }
        val all = (resolved + cached)
            .distinctBy { (it.sourceConfigId ?: it.sourceName ?: "") to it.url }
        if (all.isNotEmpty()) {
            rememberUMtifyStreams(target.title, target.artist, all)
        }
        return all
    }

    private suspend fun querySingleAddonStreams(
        addon: AddonSource,
        target: TrackMatcher.Target,
        wantsDolbyAtmos: Boolean,
        wantsLossless: Boolean,
    ): Pair<SourceStream?, SourceStream?> = coroutineScope {
        val request = if (wantsLossless) StreamRequest.Lossless else StreamRequest.Best
        for (query in TrackMatcher.queries(target)) {
            val candidates = attempt(addon) {
                addon.searchWithIsrc(query, limit = MATCH_CANDIDATES, request = request, isrc = target.isrc)
            } ?: break
            val ranked = TrackMatcher.ranked(candidates, target)
            val sameLength = ranked.filter { TrackMatcher.withinSeconds(it, target, lengthToleranceSec()) }
            val eligible = sameLength.ifEmpty { ranked }
            if (eligible.isEmpty()) continue

            val atmosDeferred = if (wantsDolbyAtmos) {
                async {
                    val atmosRow = eligible.firstOrNull { it.sourceQuality == ModuleSource.DOLBY } ?: eligible.first()
                    val trackId = SourceRegistry.parseTrackKey(atmosRow.videoId)?.second ?: atmosRow.videoId
                    val opened = attempt(addon) { addon.stream(trackId, request, stereoOnly = false) }
                    if (opened != null && opened.format.isDolbyAtmos) {
                        opened.copy(
                            sourceConfigId = addon.configId,
                            durationSec = TrackMatcher.secondsOf(atmosRow.durationText),
                        ).withTruthfulLabel(addon.displayName, fromExtension = true)
                    } else null
                }
            } else null

            val flacDeferred = if (wantsLossless) {
                async {
                    // Row order follows the tier selector: Hi-Res opens
                    // 24-bit rows first; plain Lossless opens 16-bit rows
                    // first (a stated-24-bit answer is skipped below).
                    val prefersHiRes = prefersHiResNow()
                    val flacCandidates = eligible
                        .filter { it.sourceQuality != ModuleSource.DOLBY }
                        .filter {
                            prefersHiResNow() ||
                                !(it.sourceHiRes && it.sourceQuality == ModuleSource.LOSSLESS)
                        }
                        .sortedByDescending { row ->
                            when {
                                row.sourceHiRes && row.sourceQuality == ModuleSource.LOSSLESS ->
                                    if (prefersHiRes) 3 else 0
                                row.sourceQuality == ModuleSource.LOSSLESS ->
                                    if (prefersHiRes) 2 else 3
                                row.sourceQuality == null -> 1
                                else -> 0
                            }
                        }
                        .ifEmpty { listOf(eligible.first()) }
                    var foundFlac: SourceStream? = null
                    for (flacRow in flacCandidates.take(3)) {
                        val trackId = SourceRegistry.parseTrackKey(flacRow.videoId)?.second ?: flacRow.videoId
                        val opened = attempt(addon) { addon.stream(trackId, StreamRequest.Lossless, stereoOnly = true) }
                            ?: continue
                        val looksLossless = !opened.format.isDolbyAtmos && (
                            opened.format.isLossless == true ||
                                (opened.format.isLossless == null && opened.format.kbps == null &&
                                    (flacRow.sourceHiRes || flacRow.sourceQuality == ModuleSource.LOSSLESS))
                            )
                        // Wrong tier for the selector (plain Lossless +
                        // stated 24-bit): keep opening rows for a 16-bit
                        // answer instead of settling on this one. Under
                        // Hi-Res a 16-bit answer is kept only as fallback
                        // while later rows may still hold 24-bit.
                        if (looksLossless && !tierAllowsNow(opened.format)) continue
                        if (looksLossless && prefersHiResNow() &&
                            !LosslessPolicy.is24BitHiRes(opened.format) &&
                            foundFlac == null
                        ) {
                            foundFlac = opened.copy(
                                format = if (opened.format.codec == null) {
                                    opened.format.copy(
                                        codec = losslessCodecFromUrl(opened.url),
                                    )
                                } else {
                                    opened.format
                                },
                                sourceConfigId = addon.configId,
                                durationSec = TrackMatcher.secondsOf(flacRow.durationText),
                            ).withTruthfulLabel(addon.displayName, fromExtension = true)
                            continue
                        }
                        if (looksLossless) {
                            val normalizedFormat = if (opened.format.codec == null) {
                                opened.format.copy(
                                    codec = losslessCodecFromUrl(opened.url),
                                )
                            } else {
                                opened.format
                            }
                            foundFlac = opened.copy(
                                format = normalizedFormat,
                                sourceConfigId = addon.configId,
                                durationSec = TrackMatcher.secondsOf(flacRow.durationText),
                            ).withTruthfulLabel(addon.displayName, fromExtension = true)
                            break
                        }
                    }
                    foundFlac
                }
            } else null

            val atmos = atmosDeferred?.await()
            val flac = flacDeferred?.await()
            if (atmos != null || flac != null) {
                return@coroutineScope Pair(atmos, flac)
            }
        }
        Pair(null, null)
    }

    private suspend fun streamBest(
        source: MusicSource,
        matches: List<Song>,
        target: TrackMatcher.Target,
        request: StreamRequest,
    ): SourceStream? {
        val wantsLossless = request is StreamRequest.Lossless
        val ordered = preferred(matches, target, wantsLossless)
        var settleFor: SourceStream? = null
        val attemptLimit = if (wantsLossless) maxOf(STREAM_ATTEMPTS, 4) else STREAM_ATTEMPTS
        for (match in ordered.take(attemptLimit)) {
            val trackId = SourceRegistry.parseTrackKey(match.videoId)?.second ?: match.videoId
            var opened = attempt(source) { source.stream(trackId, request) } ?: continue
            // If an addon returned a lossy stream (e.g. AAC 256kbps) while ?atmos=auto was active,
            // check its explicit stereo FLAC rendition before accepting a lossy fallback.
            if (wantsLossless && source is AddonSource && opened.format.isLossless == false && !opened.format.isDolbyAtmos) {
                val stereoOpened = attempt(source) { source.stream(trackId, StreamRequest.Lossless, stereoOnly = true) }
                if (stereoOpened != null && stereoOpened.format.isLossless == true) {
                    opened = stereoOpened
                }
            }
            // The row this URL came from knows how long the recording is; the
            // URL itself doesn't. Carried along so a caller swapping this into
            // a track already playing can check it — see [SourceStream.durationSec].
            val stream = opened.copy(
                durationSec = TrackMatcher.secondsOf(match.durationText),
                sourceConfigId = source.configId,
            ).withTruthfulLabel(
                source.displayName,
                fromExtension = source.isExternalSource(),
            )
            val served = stream.format
            if (wantsLossless && served.isLossless == true && !tierAllowsNow(served)) {
                // Plain Lossless + stated 24-bit: not a settle-for, not
                // a return — keep walking rows for the 16-bit copy.
                TrackLog.d(
                    TAG,
                    "${source.displayName} offered ${served.summary} for '${match.title}'; " +
                        "24-bit refused under Lossless (16-bit) tier, looking further",
                )
                continue
            }
            if (wantsLossless && prefersHiResNow() && served.isLossless == true &&
                !served.isDolbyAtmos && !LosslessPolicy.is24BitHiRes(served) &&
                ordered.drop(ordered.indexOf(match) + 1).take(attemptLimit)
                    .any { it.sourceHiRes && it.sourceQuality == ModuleSource.LOSSLESS }
            ) {
                // Hi-Res selected and a later row advertises 24-bit:
                // hold this 16-bit copy as the fallback and keep
                // walking instead of settling permanently on 16-bit.
                settleFor = betterOf(settleFor, stream.copy(belowRequest = true))
                continue
            }
            if (!wantsLossless || served.isLossless == true || served.isDolbyAtmos || served.statesNothingLossy) {
                TrackLog.d(
                    TAG,
                    "${source.displayName} matched '${match.title}' by '${match.artist}' " +
                        "id='${match.videoId}' album='${match.albumName ?: "?"}' " +
                        "duration=${match.durationText ?: "?"} explicit=${match.isExplicit ?: "?"} " +
                        "→ ${served.summary}",
                )
                return stream
            }
            TrackLog.d(
                TAG,
                "${source.displayName} offered ${served.summary} for '${match.title}' " +
                    "by '${match.artist}' id='${match.videoId}' album='${match.albumName ?: "?"}' " +
                    "duration=${match.durationText ?: "?"} explicit=${match.isExplicit ?: "?"}; looking further",
            )
            // The floor is the *best* of what was refused, not the first of
            // it. These arrive in match order, which has nothing to do with
            // quality: a 320kbps AAC and a 128kbps MP3 are both rejections,
            // and which one the listener ends up on if nothing better exists
            // should not come down to which catalogue happened to be asked
            // first.
            settleFor = betterOf(settleFor, stream.copy(belowRequest = true))
        }
        return settleFor
    }

    /**
     * Whether [candidate] is a better rendition than [current], by codec first
     * and bitrate second. A null [current] is beaten by anything.
     *
     * The one rule for ranking two copies of the same recording, kept in one
     * place because three different walks now need it: [streamBest] choosing
     * between rows inside a source, [bestAcross] choosing between sources, and
     * [upgradeFor] choosing what to cut into a track that is already playing.
     *
     * Note that this is *not* [worthSwapping]. This asks which of two streams is
     * better; that one asks whether the difference is worth a break in the
     * audio, which is a much higher bar and only meaningful mid-playback.
     */
    internal fun isBetter(candidate: StreamFormat, current: StreamFormat?): Boolean {
        if (current == null) return true
        // Immersive first, and ahead of lossless rather than behind it. This
        // used to sit *after* the lossless test, which made it unreachable in
        // the only comparison it exists for: an Atmos stream is E-AC-3 and so
        // answers `isLossless == false`, so a FLAC won on the line above and
        // the Atmos line below never ran. A track offered as both then played
        // as the FLAC no matter what the Atmos setting said — and worse, a
        // mid-playback upgrade would cut the FLAC in over an Atmos stream
        // already playing. Anything immersive that reaches here has already
        // cleared [ModuleSource.unplayable], so it is a mix this device and
        // this listener both want.
        if (candidate.isDolbyAtmos != current.isDolbyAtmos) return candidate.isDolbyAtmos
        if (candidate.isLossless != current.isLossless) return candidate.isLossless == true
        if (candidate.isLossless == true && current.isLossless == true) {
            // Stated facts only: an unstated depth/rate is unknown
            // (0), not a defaulted 16-bit/44.1 kHz claim.
            val candBits = candidate.bitDepth ?: 0
            val curBits = current.bitDepth ?: 0
            if (candBits != curBits) return candBits > curBits
            val candRate = candidate.sampleRateHz ?: 0
            val curRate = current.sampleRateHz ?: 0
            if (candRate != curRate) return candRate > curRate
            return false
        }
        return (candidate.kbps ?: 0) > (current.kbps ?: 0)
    }

    /** The higher-quality of two streams — see [isBetter]. */
    private fun betterOf(current: SourceStream?, candidate: SourceStream): SourceStream =
        if (current == null || isBetter(candidate.format, current.format)) candidate else current

    /**
     * Whether a format has said nothing that rules lossless out.
     *
     * Unknown is not the same as lossy, and a source that reports neither a
     * codec nor a bitrate has not failed the request — it has declined to
     * describe it, and the decoder will say soon enough. A stated bitrate is
     * different: nothing states a bitrate for a FLAC.
     */
    private val StreamFormat.statesNothingLossy: Boolean
        get() = isLossless == null && kbps == null

    /**
     * Runs [block], turning any failure into null and a log line.
     *
     * Every call into a source is a call to somebody else's server, and a
     * source that throws must cost the *source* its turn, not the track its
     * playback. Cancellation is re-thrown: that is the caller giving up, and
     * swallowing it would keep walking sources for a track nobody is waiting
     * for any more.
     */
    private suspend fun <T> attempt(source: MusicSource, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SourceHealthTracker.recordError(
            source.configId,
            e.message ?: e.javaClass.simpleName,
        )
        TrackLog.w(TAG, "${source.displayName} failed: ${e.javaClass.simpleName}: ${e.message}")
        null
    }

    /**
     * How many answers per query are worth weighing.
     *
     * Wider than it needs to be for a well-behaved catalogue, because
     * [TrackMatcher.best] scores the whole list rather than taking the first
     * acceptable row: a backend that ranks the karaoke version, three covers
     * and a sped-up edit above the album cut still has the album cut in here
     * somewhere, and the extra rows cost one response body, not one request.
     */
    private const val MATCH_CANDIDATES = 15

    /**
     * How many of the matching rows are worth actually opening.
     *
     * Each one is a round trip to a stream endpoint, so this is the budget for
     * "the first copy wasn't the quality asked for" — enough to get past a
     * module whose lossless backend is down, not enough to spend a listener's
     * patience walking a whole result list.
     */
    private const val STREAM_ATTEMPTS = 3

    /**
     * How far a replacement's runtime may sit from the playing track's before
     * it stops being the same recording (defaults to [AppSettings.DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS] = 8s).
     */
    @Suppress("unused")
    private const val UPGRADE_DRIFT_SEC = AppSettings.DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS

    /**
     * How close two runtimes have to be to be the same cut of a song.
     */
    @Suppress("unused")
    private const val SAME_RECORDING_SEC = AppSettings.DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS

    /**
     * The top of YouTube's own AAC ladder, and so the bar a lossy source has to
     * clear to be worth keeping as a file — see [forDownload].
     *
     * Not a measurement of any one track. Most of the catalogue offers itag 140
     * at 128kbps and a signed-in account reaches itag 141 at 256, and which of
     * those a given track has cannot be known without resolving it — a full
     * player walk, spent to answer a question about a stream we may then not
     * use. So the bar is the *best* YouTube could turn out to have: clearing it
     * means the source's copy wins whichever rung was waiting, and failing it
     * means YouTube might well be better and is certainly the more reliable
     * fetch. JioSaavn's 320 clears it; its 160 does not, and neither does a
     * module's 128kbps MP3 settle-for.
     */
    private const val YOUTUBE_BEST_AAC_KBPS = 256

    /**
     * How many kbps a lossy stream has to gain before it earns a seam in the
     * audio — see [worthSwapping].
     *
     * Sized off the two rates this actually decides between: YouTube's Opus,
     * which lands around 160, and a lossy module tier, which is 320. Anything
     * much smaller would start firing on differences no one can hear.
     */
    private const val UPGRADE_MIN_GAIN_KBPS = 96
}
