package com.music.bitchord.playback

import android.net.Uri
import android.util.Log
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The second look: a track that started on less than was asked for gets the
 * question asked again, properly, while it plays.
 *
 * The live path has to answer in the time a listener will wait for a track to
 * start, and it buys that by giving up on the slow catalogue — which is
 * regularly the one holding the lossless copy. Measured on this device: the
 * fastest module answered a search in 1.3s and the slowest in 5.4s, and the
 * slow one then took a further 8.2s to walk its own fallback chain down to a
 * 128kbps MP3. Waiting for all of that costs 14 seconds of silence; not
 * waiting costs the FLAC. Neither is a good trade, and neither has to be made
 * once the search can happen with sound already coming out of the speaker.
 *
 * So: play whatever can be had now, then look again with no time limit, and
 * swap only if the answer is genuinely the same recording *and* genuinely
 * better than what is playing — which is usually the lossless copy that was
 * asked for, but is also a 320kbps module stream against YouTube's 160kbps
 * Opus. See [SourceResolver.worthSwapping] for where that line is drawn.
 * The swap is not free — ExoPlayer cannot change sources
 * gaplessly mid-track, so there is a short break in the audio — which is why
 * every guard here errs towards not doing it. A missed upgrade is a quieter
 * failure than an interrupted song.
 *
 * ### How the swap reaches the player
 *
 * The queue holds `bitchord://watch?v=…` URIs that
 * [PlaybackService][PlaybackService]'s resolving data source turns into real
 * URLs at open time. An upgrade re-points that indirection rather than
 * touching the queue: the stream is parked in [forced], the item is replaced
 * with the same URI plus a `q=` marker, and the marker does two jobs — it
 * makes the item unequal to its old self so Media3 actually rebuilds the media
 * source, and it keys the disk cache separately so the FLAC is not written
 * into the middle of the half-cached MP3 it is replacing.
 */
object QualityUpgrade {

    private const val TAG = "BitChord"

    /** The marker that distinguishes an upgraded item from the one it replaced. */
    const val MARKER = "q"
    private const val UPGRADED = "hifi"

    /** What a revert tags its rendition with — see [Song.toDirectYouTubeMediaItem]. */
    private const val ORIGINAL = "original"

    /**
     * A track playing on less than was asked for.
     *
     * [inFlight] is the live lookup that lost the race rather than ran out of
     * answers — still running, and worth waiting on rather than repeating,
     * because whatever it returns is precisely the stream that would have
     * played had it been quicker. Null once the live path has finished and
     * come back with nothing better; the second look then has to go find its
     * own candidates.
     */
    private data class Pending(
        val target: TrackMatcher.Target,
        val inFlight: Deferred<SourceStream?>? = null,
        /**
         * What the listener is actually hearing — the yardstick a lossy
         * candidate is measured against in [SourceResolver.worthSwapping].
         * Known by the time a track is marked pending: whichever stream won
         * the race has already named its format, and a track adopted from the
         * cache without a race has one measured for it — see
         * [adoptUnresolved]. Null only when neither could, and an unknown
         * floor is one nothing lossy clears.
         */
        val playing: StreamFormat? = null,
        /**
         * The source already serving this track, if known — see
         * [SourceResolver.upgradeFor]'s own `servedBy`. Left out of the second
         * look so a deterministic catalogue isn't asked the same question
         * twice for a rejection it already gave the first time.
         */
        val servedBy: String? = null,
    )

    /** Recording identity a pending snapshot answers for. */
    internal fun pendingFingerprint(target: TrackMatcher.Target): String =
        listOf(
            target.title.trim().lowercase(java.util.Locale.ROOT),
            target.artist.trim().lowercase(java.util.Locale.ROOT),
            target.durationSec?.toString().orEmpty(),
            target.isrc.orEmpty(),
        ).joinToString("|")

    private val pending = ConcurrentHashMap<String, Pending>()
    /**
     * A second pass to make after a worthwhile lossy upgrade.  The first pass
     * intentionally takes the first source that beats Opus so playback improves
     * quickly; with lossless requested, JioSaavn can be that answer while a
     * slower FLAC source is still searching. Once JioSaavn is playing, ask
     * again with its bitrate as the floor: it is then rejected as unchanged and
     * the slower lossless source gets a chance to win. Dolby Atmos is final too:
     * it is lossy by codec definition, but it is the completed immersive tier,
     * not an interim copy to search over and swap to again.
     */
    private val followUps = ConcurrentHashMap<String, Pending>()
    private val forced = ConcurrentHashMap<String, SourceStream>()

    /**
     * URI-derived id (`v`, or source `s`+`t` track key) for
     * each parked forced stream, when it differs from the
     * queue mediaId it was parked under. [forcedStream]
     * can only derive the URI id from the request, so a
     * mediaId that spells the same track differently made
     * the parked FLAC unfindable: the resolver served the
     * lossy original and the audition rejected it as
     * "promised FLAC, decoder handed Opus". Parking under
     * both ids unifies the key.
     */
    private val forcedAliases = ConcurrentHashMap<String, String>()

    /** Which mediaId owns each forced alias entry. */
    private val forcedAliasOwners = ConcurrentHashMap<String, String>()

    private fun parkForced(
        mediaId: String,
        stream: SourceStream,
        aliasId: String? = null,
    ) {
        forced[mediaId] = stream
        if (!aliasId.isNullOrBlank() && aliasId != mediaId) {
            forced[aliasId] = stream
            forcedAliases[mediaId] = aliasId
            forcedAliasOwners[aliasId] = mediaId
        }
    }

    private fun removeForced(mediaId: String) {
        forced.remove(mediaId)
        // Only the alias owner may remove the alias entry: a
        // stale owner forgetting itself must not unpark the
        // newer candidate another spelling of the track (or
        // the next track reusing the id) just parked there.
        forcedAliases.remove(mediaId)?.let { alias ->
            if (forcedAliasOwners[alias] == mediaId) {
                forcedAliasOwners.remove(alias)
                forced.remove(alias)
            }
        }
    }

    /**
     * Whether an upgrade marker on the playing item blocks
     * a further Stage 2 swap. A restored queue item can
     * carry `q=hifi-2` from a previous process while
     * [forced] is empty and lossy is playing: the marker
     * alone blocked every swap forever, reported only as
     * "queue moved on". With nothing parked behind the
     * marker there is no upgraded stream to protect, so
     * the swap is allowed (and lands on the next
     * generation). Pure, for tests.
     */
    internal fun markerBlocksUpgrade(
        marker: String?,
        forcedPresent: Boolean,
        handAsked: Boolean,
        allowHiResSecondSwap: Boolean = false,
    ): Boolean {
        if (marker == null || handAsked || allowHiResSecondSwap) {
            return false
        }
        // Unknown/original markers stay blocked; only a
        // hifi marker with nothing parked is repairable.
        if (!marker.startsWith(UPGRADED)) return true
        return forcedPresent
    }

    /**
     * Whether the playing item's generation cap blocks a
     * swap: `q=hifi-2` (lossy improvement, then lossless)
     * is the last Stage 2 generation while a stream is
     * parked behind it. A restored `q=hifi-2` item with
     * nothing parked (previous process) is repairable —
     * the swap lands on `q=hifi-3` instead of returning
     * null forever as a silent "queue moved on". Stage 3
     * is the one further generation always allowed.
     * Pure, for tests.
     */
    internal fun generationBlocksSwap(
        marker: String?,
        forcedPresent: Boolean,
        allowHiResSecondSwap: Boolean,
    ): Boolean {
        if (allowHiResSecondSwap || !forcedPresent) return false
        val generation = marker
            ?.removePrefix("$UPGRADED-")
            ?.toIntOrNull() ?: return false
        return generation >= 2
    }

    /**
     * How many searches this playback of a track has already spent,
     * and when the next may run. The second look used to be
     * one-shot: an in-flight lookup that returned nothing (or a
     * candidate the audition rejected) marked the track answered
     * for the rest of the song, even though the identical FLAC was
     * sitting in the download sheet seconds later — providers warm
     * up, signed URLs rotate, a queued extension hook frees. A
     * failed search now re-offers itself on later progress samples
     * with backoff, up to [MAX_SEARCH_ATTEMPTS]; only a genuine
     * multi-candidate failure with attempts exhausted settles the
     * question. Manual "Upgrade quality" resets the count.
     */
    private val searchAttempts = ConcurrentHashMap<String, Int>()
    private val retryAtMs = ConcurrentHashMap<String, Long>()

    /**
     * When this playback's Stage 2 clock started — the badge
     * lighting, not the latest retry. Every phase (search, backoff,
     * probe, audition, swap) spends from the one
     * [LosslessPolicy.STAGE2_TOTAL_BUDGET_MS] cap measured from
     * here; before this, each phase and each retry had its own
     * budget and they stacked past 0:29 with the badge still lit.
     */
    private val stage2StartedAtMs = ConcurrentHashMap<String, Long>()

    /**
     * Candidate URLs Stage 2 already re-armed on from picker
     * evidence, per mediaId: a failed audition of that exact
     * file must not re-arm on every progress sample, but a
     * newly listed candidate is new evidence and may.
     */
    private val pickerRearmedUrls = ConcurrentHashMap<String, Pair<String, Long>>()

    private fun stage2Start(mediaId: String): Long =
        stage2StartedAtMs.getOrPut(mediaId) { System.currentTimeMillis() }

    /** Milliseconds of the Stage 2 cap left for [mediaId]. */
    internal fun stage2RemainingMs(mediaId: String, nowMs: Long = System.currentTimeMillis()): Long =
        stage2StartedAtMs[mediaId]?.let { LosslessPolicy.stage2RemainingMs(it, nowMs) }
            ?: LosslessPolicy.STAGE2_TOTAL_BUDGET_MS

    /** Test seam: ages a track's Stage 2 clock. */
    internal fun ageStage2ForTest(mediaId: String, ageMs: Long) {
        stage2StartedAtMs[mediaId] = System.currentTimeMillis() - ageMs
    }

    // ── Stage 3: silent 16-bit → 24-bit Hi-Res ──────────────────────
    //
    // Stage 2 settles on a ready 16-bit FLAC after a short grace;
    // Stage 3 is the quiet second look for the 24-bit copy the
    // format picker can already see. Its state is deliberately
    // separate from everything above: it never touches
    // [NerdStats.racingLossless], so the badge keeps reading
    // "Lossless" for the whole check and only becomes
    // "Hi-Res Lossless" when a proved 24-bit stream actually swaps
    // in. One attempt per playback instance — settled is settled,
    // whether the answer was a swap, no candidate, a slow
    // connection or a failed audition — and every outcome names
    // itself in Audio Pipeline, so staying on 16-bit is never
    // silent. A pause/stop cancels back to idle rather than
    // settled, matching Stage 2's re-offer on resume; a fresh play
    // ([onPlaybackStarted]) or a manual upgrade request
    // ([askByHand]) reopens the question.

    private val stage3StartedAtMs = ConcurrentHashMap<String, Long>()
    private val stage3Running =
        java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val stage3Settled =
        java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /**
     * Settled only because the search found no 24-bit candidate
     * (or never answered) — not because a candidate was tried
     * and refused. Such a verdict is about that moment's
     * provider contention: the extension JS thread Stage 2 just
     * used can still be holding the slow Hi-Res hook when Stage 3
     * asks, the search times out, and the check settled for the
     * whole playback even though the format picker lists the
     * 24-bit row minutes later. If the shared picker cache later
     * proves a 24-bit candidate exists, the hunt re-arms once
     * ([rearmStage3ForPickerCache]) and reuses that candidate
     * immediately. An audition/throughput refusal is a verdict
     * about the candidate itself and never re-arms this way.
     */
    private val stage3CacheRearmable =
        java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Whether a Stage 3 check is running for [mediaId]. */
    fun isStage3Running(mediaId: String?): Boolean =
        mediaId != null && mediaId in stage3Running

    /** Whether Stage 3 has already answered for this playback of [mediaId]. */
    fun isStage3Settled(mediaId: String?): Boolean =
        mediaId != null && mediaId in stage3Settled

    /** Milliseconds of the Stage 3 cap left for [mediaId]. */
    internal fun stage3RemainingMs(
        mediaId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Long = stage3StartedAtMs[mediaId]?.let {
        LosslessPolicy.stage3RemainingMs(it, nowMs)
    } ?: LosslessPolicy.STAGE3_TOTAL_BUDGET_MS

    /** Test seam: ages a track's Stage 3 clock. */
    internal fun ageStage3ForTest(mediaId: String, ageMs: Long) {
        stage3StartedAtMs[mediaId] = System.currentTimeMillis() - ageMs
    }

    /**
     * Opens the Stage 3 check for [mediaId]. Returns false when it
     * is already running or has already answered for this playback
     * — the once-per-playback guard every trigger (direct 16-bit
     * start, Stage 2 swap, progress sampler) funnels through.
     * Lights no badge: the pipeline status is the only trace until
     * a swap lands.
     */
    fun beginStage3(mediaId: String): Boolean {
        if (mediaId in stage3Running || mediaId in stage3Settled) return false
        stage3Running += mediaId
        stage3StartedAtMs[mediaId] = System.currentTimeMillis()
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Hi-Res check: looking for 24-bit while 16-bit Lossless plays...",
        )
        TrackLog.d(TAG, "stage 3 hi-res check started for $mediaId", about = mediaId)
        return true
    }

    /**
     * Stage 3 answered no for this playback: the track stays on
     * 16-bit Lossless, smoothly, with [reason] in Audio Pipeline.
     * The badge was never lit, so there is nothing to put out —
     * that is the point of the separate state.
     */
    fun settleStage3(
        mediaId: String,
        reason: String,
        cacheRearmable: Boolean = false,
    ) {
        stage3Running -= mediaId
        stage3Settled += mediaId
        if (cacheRearmable) {
            stage3CacheRearmable += mediaId
        } else {
            stage3CacheRearmable -= mediaId
        }
        stage3StartedAtMs.remove(mediaId)
        restoreStage3Forced(mediaId)
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Hi-Res check: staying on 16-bit Lossless ($reason)",
        )
        TrackLog.d(TAG, "stage 3 settled for $mediaId: $reason", about = mediaId)
    }

    /** Marks Stage 3 answered for this playback without touching the status line. */
    fun markStage3Settled(mediaId: String) {
        stage3Running -= mediaId
        stage3Settled += mediaId
        stage3CacheRearmable -= mediaId
        stage3StartedAtMs.remove(mediaId)
        restoreStage3Forced(mediaId)
    }

    /** A proved 24-bit stream swapped in: status names it, badge follows the decoder. */
    fun onStage3SwapSuccess(mediaId: String, stream: SourceStream) {
        stage3Running -= mediaId
        stage3Settled += mediaId
        stage3CacheRearmable -= mediaId
        stage3StartedAtMs.remove(mediaId)
        // The candidate is the playing stream now; the displaced
        // 16-bit forced entry must never be restored over it.
        stage3DisplacedForced.remove(mediaId)
        stage3DisplacedNone.remove(mediaId)
        val provider = stream.sourceName?.takeIf { it.isNotBlank() } ?: "Unknown"
        val codec = (stream.format.normalizedCodec ?: "audio").uppercase()
        val rate = stream.format.sampleRateHz?.let {
            " · ${"%.1f".format(java.util.Locale.ROOT, it / 1000f).removeSuffix(".0")} kHz"
        }.orEmpty()
        val depth = stream.format.bitDepth?.let { " · $it-bit" }.orEmpty()
        val kbps = stream.format.kbps?.let { " · $it kbps" }.orEmpty()
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Hi-Res Lossless: $codec$depth$rate$kbps · $provider",
        )
        TrackLog.d(
            TAG,
            "stage 3 upgraded $mediaId to ${stream.format.summary} ($provider)",
            about = mediaId,
        )
    }

    /**
     * Cancels a running Stage 3 check without settling it — pause,
     * stop or a skip. No swap can land after this: the job that
     * would make it is cancelled by the caller, and a resume
     * re-arms through [beginStage3] with a fresh window, the same
     * re-offer Stage 2 makes. [reason] is surfaced only when a
     * check was actually running, so a pause with no check in
     * flight does not overwrite the pipeline status.
     */
    fun cancelStage3(mediaId: String, reason: String) {
        if (mediaId !in stage3Running) {
            // Even with no check running, a parked candidate must
            // not outlive its cancellation.
            restoreStage3Forced(mediaId)
            return
        }
        stage3Running -= mediaId
        stage3StartedAtMs.remove(mediaId)
        restoreStage3Forced(mediaId)
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Hi-Res check: staying on 16-bit Lossless ($reason)",
        )
        TrackLog.d(TAG, "stage 3 cancelled for $mediaId: $reason", about = mediaId)
    }

    /** Reopens Stage 3 for a fresh play / manual request. */
    fun resetStage3(mediaId: String) {
        stage3Running -= mediaId
        stage3Settled -= mediaId
        stage3CacheRearmable -= mediaId
        stage3StartedAtMs.remove(mediaId)
        restoreStage3Forced(mediaId)
    }

    /**
     * Whether a settled Stage 3 may re-arm on new picker-cache
     * evidence — see [stage3CacheRearmable].
     */
    fun isStage3CacheRearmable(mediaId: String?): Boolean =
        mediaId != null && mediaId in stage3Settled &&
            mediaId in stage3CacheRearmable

    /**
     * Reopens a no-candidate settle because the shared picker
     * cache now holds a 24-bit candidate it did not hold (or
     * could not reach) during the first hunt. Once only: the
     * re-armed hunt checks that cache first, so a second empty
     * answer means the candidate is gone, and an audition
     * refusal settles non-rearmable.
     */
    fun rearmStage3ForPickerCache(mediaId: String): Boolean {
        if (!isStage3CacheRearmable(mediaId)) {
            // Never log-only: a settled Stage 3 that cannot
            // re-arm says so in Audio Pipeline instead of
            // leaving the previous status stale.
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Hi-Res check: staying on 16-bit Lossless " +
                    "(settled; picker-cache re-arm not available)",
            )
            return false
        }
        stage3Settled -= mediaId
        stage3CacheRearmable -= mediaId
        stage3StartedAtMs.remove(mediaId)
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Hi-Res check: picker cache lists 24-bit; checking...",
        )
        TrackLog.d(
            TAG,
            "stage 3 re-armed for $mediaId: picker cache now lists 24-bit",
            about = mediaId,
        )
        return true
    }

    /**
     * Test seam: replaces the Hi-Res candidate search so the Stage 3
     * state machine can be exercised without sources or extensions.
     */
    internal var hiResSearchForTest:
        (suspend (TrackMatcher.Target, StreamFormat?, Long) -> List<SourceStream>)? = null

    /**
     * The Stage 3 candidate search, state included: opens the
     * check (once per playback), searches inside [searchBudgetMs]
     * of the Stage 3 window, and settles with the exact reason
     * when nothing 24-bit is on offer. A non-empty answer leaves
     * the check running — the caller auditions and either swaps
     * ([onStage3SwapSuccess]) or settles with the audition's
     * reason. Cancellation learns nothing and returns the check to
     * idle, as a pause/skip should.
     */
    suspend fun lookForHiResCandidates(
        mediaId: String,
        target: TrackMatcher.Target,
        playing: StreamFormat?,
        searchBudgetMs: Long,
    ): List<SourceStream> {
        if (!beginStage3(mediaId)) return emptyList()
        var diagnostic: String? = null
        return try {
            val found = withTimeoutOrNull(searchBudgetMs.coerceAtLeast(1L)) {
                hiResSearchForTest?.invoke(target, playing, searchBudgetMs)
                    ?: SourceResolver.hiResUpgradeCandidates(
                        target = target,
                        playing = playing,
                        trackIdHint = mediaId,
                        timeoutMs = searchBudgetMs,
                        onDiagnostic = { reason -> diagnostic = reason },
                        onStage = { stage ->
                            NerdStats.setLosslessUpgradeStatus(mediaId, stage)
                        },
                        onProviderDiagnostics = { lines ->
                            NerdStats.setLosslessProviderDiagnostics(mediaId, lines)
                        },
                    )
            }
            when {
                found == null -> {
                    settleStage3(
                        mediaId,
                        diagnostic
                            ?: "24-bit search did not answer inside the " +
                            "${LosslessPolicy.STAGE3_TOTAL_BUDGET_MS / 1000}s Hi-Res window",
                        cacheRearmable = true,
                    )
                    emptyList()
                }
                found.isEmpty() -> {
                    settleStage3(
                        mediaId,
                        diagnostic ?: "no 24-bit Hi-Res candidate from any enabled source",
                        cacheRearmable = true,
                    )
                    emptyList()
                }
                else -> {
                    val best = found.first()
                    NerdStats.setLosslessUpgradeStatus(
                        mediaId,
                        "Hi-Res check: found ${best.sourceName ?: "source"} " +
                            "${best.format.summary}; proving throughput...",
                    )
                    found
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            cancelStage3(mediaId, "cancelled")
            throw cancelled
        } catch (error: Exception) {
            // A search that throws is a verdict with a reason, never a
            // crash and never silent: settle on 16-bit exactly as a
            // no-candidate answer does.
            TrackLog.w(TAG, "hi-res candidate search failed for $mediaId", error)
            settleStage3(
                mediaId,
                "24-bit search failed: ${error.message ?: error.javaClass.simpleName}",
                cacheRearmable = true,
            )
            emptyList()
        }
    }

    /**
     * Auditions Stage 3 [candidates] in ranked order via
     * [attemptSwap] (the service's swap, throughput proof included)
     * and lands the state machine: a swap settles through
     * [onStage3SwapSuccess] inside the swap itself; every
     * candidate failing, or a stop (gate closed, queue moved on,
     * crossfade), settles here with the exact reason. Either way
     * the check is answered once, the badge was never lit, and
     * staying on 16-bit is never silent.
     */
    suspend fun tryStage3Candidates(
        mediaId: String,
        candidates: List<SourceStream>,
        lateCandidates: () -> List<SourceStream> = { emptyList() },
        attemptSwap: suspend (SourceStream) -> Pair<CandidateOutcome, String?>,
    ): SourceStream? {
        var lastFailure: String? = null
        var stoppedReason: String? = null
        // Late join, as Stage 2: a 24-bit row landing in
        // the picker cache after selection settled (slow
        // lane, background drain) joins the audition list
        // before this check settles on 16-bit.
        var swapped: SourceStream? = null
        val triedUrls = mutableSetOf<String>()
        var roundCandidates = candidates
        var rounds = 0
        while (roundCandidates.isNotEmpty() && rounds < 3) {
            rounds++
            triedUrls += roundCandidates.map { it.url }
            swapped = tryUpgradeCandidates(
                roundCandidates,
                lastFailureReason = { lastFailure = it },
                lastStoppedReason = { stoppedReason = it },
                attemptSwap = attemptSwap,
            )
            if (swapped != null || stoppedReason != null) break
            roundCandidates = LosslessPolicy.lateJoinCandidates(
                lateCandidates(), triedUrls,
            )
            if (roundCandidates.isNotEmpty()) lastFailure = null
        }
        when {
            swapped != null -> Unit
            lastFailure != null -> settleStage3(mediaId, lastFailure!!)
            stoppedReason != null -> settleStage3(mediaId, stoppedReason!!)
            else -> settleStage3(mediaId, "no 24-bit candidate proved itself")
        }
        return swapped
    }

    /** The pending snapshot a found candidate is being auditioned against. */
    private val awaitingAudition = ConcurrentHashMap<String, Pending>()

    const val MAX_SEARCH_ATTEMPTS = 3

    /** Minimum gap between picker-evidence re-arms on one URL. */
    internal const val PICKER_REARM_COOLDOWN_MS = 60_000L

    /** Backoff before search attempt [attempt] (1-based retry number). */
    internal fun retryBackoffMs(attempt: Int): Long = when (attempt) {
        // Short: retries spend from the same Stage 2 cap as the search
        // that failed, so a 6s/15s backoff left no room to retry in.
        1 -> 2_500L
        else -> 4_000L
    }

    /** Whether a scheduled retry for [mediaId] is due (or none is scheduled). */
    fun retryDue(mediaId: String, nowMs: Long = System.currentTimeMillis()): Boolean =
        (retryAtMs[mediaId] ?: 0L) <= nowMs

    internal fun searchAttemptsFor(mediaId: String): Int = searchAttempts[mediaId] ?: 0

    /**
     * Milliseconds until [mediaId]'s scheduled retry is due, or null
     * when none is scheduled. The caller schedules the re-offer at
     * exactly this delay: retries used to wait for the 15s progress
     * sampler, so a 2.5s backoff landed anywhere in a 15s window and
     * attempt 2/3 re-lit the badge around 0:15/0:30 regardless of
     * the backoff that was supposed to govern them.
     */
    fun retryDelayMs(mediaId: String, nowMs: Long = System.currentTimeMillis()): Long? =
        retryAtMs[mediaId]?.let { (it - nowMs).coerceAtLeast(0L) }

    /** Test seam: makes a scheduled retry due immediately. */
    internal fun makeRetryDueForTest(mediaId: String) {
        retryAtMs[mediaId] = 0L
    }

    private fun clearRetryState(mediaId: String) {
        searchAttempts.remove(mediaId)
        retryAtMs.remove(mediaId)
        awaitingAudition.remove(mediaId)
    }

    /**
     * Schedules the next search for [mediaId] if attempts remain,
     * keeping [waiting] pending so the progress sampler re-offers
     * it when the backoff elapses. Returns true when a retry was
     * scheduled; false means the question is settled ([asked]).
     */
    private fun scheduleRetryOrSettle(
        mediaId: String,
        waiting: Pending?,
        reason: String,
    ): Boolean {
        val attempts = searchAttempts[mediaId] ?: 0
        val startedAt = stage2StartedAtMs[mediaId]
        val retryFits = startedAt == null || LosslessPolicy.retryFitsWithinCap(
            startedAt, System.currentTimeMillis(), retryBackoffMs(attempts),
        )
        if (waiting != null && attempts < MAX_SEARCH_ATTEMPTS && retryFits) {
            pending[mediaId] = waiting.copy(
                inFlight = waiting.inFlight?.takeUnless { it.isCompleted },
            )
            retryAtMs[mediaId] = System.currentTimeMillis() + retryBackoffMs(attempts)
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Fallback reason: $reason (retrying lossless…)",
            )
            TrackLog.d(
                TAG,
                "upgrade search for '${waiting.target.title}' found nothing usable " +
                    "($reason); retry ${attempts + 1}/$MAX_SEARCH_ATTEMPTS after backoff",
                about = mediaId,
            )
            return true
        }
        pending.remove(mediaId)
        asked += mediaId
        retryAtMs.remove(mediaId)
        stage2StartedAtMs.remove(mediaId)
        val capped = startedAt != null &&
            LosslessPolicy.stage2RemainingMs(startedAt, System.currentTimeMillis()) <=
            retryBackoffMs(attempts) + 1_000L
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            if (capped) {
                "Fallback reason: $reason " +
                    "(${LosslessPolicy.STAGE2_TOTAL_BUDGET_MS / 1000}s upgrade cap reached; staying on High quality)"
            } else {
                "Fallback reason: $reason"
            },
        )
        NerdStats.onLosslessRaceEnd(mediaId)
        return false
    }

    internal fun needsLosslessFollowUp(format: StreamFormat): Boolean =
        SourceResolver.losslessAllowedNow() &&
            format.isLossless != true &&
            !format.isDolbyAtmos

    /**
     * Tracks whose upgraded stream is being *proved* rather than played — see
     * [PlaybackService][com.music.bitchord.playback.PlaybackService]'s
     * audition.
     *
     * An audition reaches its bytes through the same resolving data source the
     * real player does, which is where [forcedStream] hands over the URL and
     * where the format it promises is recorded for "stats for nerds". That
     * recording is right for a stream being played and wrong for one being
     * tried out: for the length of an audition the listener is still hearing
     * the old stream, and a badge that reads "Lossless" over it is describing
     * a swap that has not happened and might never.
     */
    private val auditioning = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun beginAudition(mediaId: String) {
        auditioning += mediaId
    }

    fun endAudition(mediaId: String) {
        auditioning -= mediaId
    }

    /** Whether the fetch about to happen for [videoId] is an audition, not playback. */
    fun isAuditioning(videoId: String?): Boolean = videoId != null && videoId in auditioning

    /**
     * Upgrades that were found, proved and cached, and then never got to
     * happen because the queue moved on in the last moments before the swap.
     *
     * Everything expensive about an upgrade is already spent by that point —
     * the catalogue search, the audition, the megabytes on disk — and all of it
     * was being thrown away over a quarter of a second of timing. Measured: a
     * FLAC found in 10.1s, proved in 2.0s and cached in full, discarded because
     * the listener skipped 254ms before the swap; skipping straight back to the
     * track could not use any of it.
     *
     * Held against exactly that — the listener coming back. The stream stays in
     * [forced] and its bytes stay under the rendition key, so the swap that
     * follows is the cheap kind: no search, no download, and an audition that
     * reads from disk.
     */
    private val shelved = ConcurrentHashMap<String, SourceStream>()

    /** Keeps a proved-but-unused upgrade for [mediaId] against a return visit. */
    fun shelve(mediaId: String, stream: SourceStream) {
        shelved[mediaId] = stream
        // The answer was yes. Recording it as a settled question is what would
        // stop [couldStillUpgrade] ever offering the track again.
        asked -= mediaId
    }

    /** The upgrade already proved for [mediaId], if one ran out of track. */
    fun shelvedFor(mediaId: String): SourceStream? = shelved[mediaId]

    /** Returns an active or shelved upgraded stream for [mediaId], if any. */
    fun forcedForMediaId(mediaId: String): SourceStream? = forced[mediaId] ?: shelved[mediaId]

    /**
     * Takes [mediaId]'s upgrade off the shelf — it has happened.
     *
     * Without this the entry outlives the swap it describes, and the next time
     * the listener comes back to the track it is offered again: the item URI
     * already carries the marker, so the swap declines, and the decline is read
     * as another missed one and shelved afresh.
     */
    fun unshelve(mediaId: String) {
        shelved.remove(mediaId)
    }

    /** Drops a shelved upgrade that must never be re-offered (tier change). */
    fun dropShelved(mediaId: String) {
        shelved.remove(mediaId)
    }

    /**
     * Records that [mediaId] is playing on less than was asked for — whether
     * that is a lossy stream a module handed over, or YouTube's own because no
     * module answered in time.
     *
     * Called from the resolving data source, which is the only place that
     * knows both what was requested and what actually came back. The track
     * stays in [NerdStats.racingLossless] from here until the second look
     * finishes, so the player keeps saying "Loading lossless" rather than
     * going blank and then possibly changing its mind — the badge should
     * describe the search that is genuinely still running, and go out for good
     * once the answer is known to be no.
     *
     * Does nothing unless lossless is what the connection and the settings
     * currently add up to. There is no such thing as an upgrade from a stream
     * that is already everything that was asked for, and marking one pending
     * would light the badge for a search with no possible outcome.
     */
    fun settledForLess(
        mediaId: String,
        target: TrackMatcher.Target,
        inFlight: Deferred<SourceStream?>? = null,
        playing: StreamFormat? = null,
        servedBy: String? = null,
    ): Boolean {
        // Not gated on the request being lossless. A source ranked above
        // YouTube can be worth swapping to on bitrate alone — see
        // [SourceResolver.worthSwapping] — and requiring lossless here meant a
        // lookup that was still running got cancelled outright the moment
        // YouTube won the race, so a 320kbps source never finished and never
        // played. [SourceResolver.upgradeFor] applies the real quality bar.
        if (mediaId in refused) {
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Fallback reason: upgrades refused this session " +
                    "(a swap broke playback); picker proof or " +
                    "manual upgrade re-opens it",
            )
            inFlight?.cancel()
            return false
        }
        if (target.title.isBlank() || target.isVideo ||
            !SourceResolver.canSubstituteForYouTube()
        ) {
            inFlight?.cancel()
            return false
        }
        val existing = pending[mediaId]
        if (existing != null) {
            if (pendingFingerprint(existing.target) !=
                pendingFingerprint(target)
            ) {
                // Same mediaId, different recording (id reuse /
                // source-backed collision): the stale snapshot
                // must not answer for this track. Replace it;
                // only the stale lookup is cancelled.
                existing.inFlight?.cancel()
                pending.remove(mediaId)
            } else {
                // Already pending for this recording: a re-resolve
                // must not overwrite the snapshot or restart the
                // Stage 2 clock. A live new lookup is adopted
                // when the snapshot has none live, never
                // cancelled on arrival.
                if (inFlight != null &&
                    (existing.inFlight == null ||
                        existing.inFlight.isCompleted) &&
                    !inFlight.isCompleted
                ) {
                    pending[mediaId] = existing.copy(inFlight = inFlight)
                } else {
                    inFlight?.cancel()
                }
                return true
            }
        }
        pending[mediaId] = Pending(target, inFlight, playing, servedBy)
        stage2Start(mediaId)
        NerdStats.onLosslessRaceStart(mediaId)
        if (SourceResolver.losslessAllowedNow()) {
            NerdStats.setLosslessUpgradeStatus(mediaId, "Searching lossless...")
        } else {
            // A lossy-improvement second look may still run, but
            // the lossless half is gate-closed and says exactly
            // why — never a silent "High quality".
            AppSettings.losslessGateClosedReason()?.let { reason ->
                NerdStats.setLosslessUpgradeStatus(mediaId, reason)
            }
        }
        TrackLog.d(
            TAG,
            if (inFlight != null) {
                "'${target.title}' started on the fallback; its lookup is still running"
            } else {
                "below request for '${target.title}'; will look again during playback"
            },
            about = mediaId,
        )
        return true
    }

    /** Whether [mediaId] is worth a second look — and hasn't already had one. */
    fun isPending(mediaId: String?) = mediaId != null && pending.containsKey(mediaId)

    /**
     * Reopens a settled Stage 2 because the shared picker
     * cache now lists a lossless candidate it did not hold
     * during the first hunt — the "lossless আসে, stream
     * হয়না" gap: the sheet showed FLAC while lossy kept
     * playing because nothing re-triggered the swap after
     * the Stage 2 cap/attempts settled. Mirrors the Stage 3
     * picker-cache re-arm; the re-armed hunt reuses that
     * candidate immediately and auditions/swaps at the
     * exact position. Once per candidate URL.
     */
    fun rearmStage2ForPickerCache(
        mediaId: String,
        target: TrackMatcher.Target,
        playing: StreamFormat?,
        candidateUrl: String,
        huntActive: Boolean = false,
    ): Boolean {
        // A running hunt owns this track: re-arming under it stamps
        // the per-URL cooldown and clears retry state, then the
        // caller returns without launching — evidence spent on a
        // job that never used it. Refuse without touching state.
        if (huntActive) return false
        // Every refusal names itself in Audio Pipeline and the
        // log. Silent refusals (cache empty / cooldown / gate /
        // refused) were indistinguishable on device while the
        // picker listed FLAC and lossy kept playing.
        fun refuse(reason: String): Boolean {
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Fallback reason: picker-cache re-arm refused: $reason",
            )
            TrackLog.d(
                TAG,
                "stage 2 re-arm refused for $mediaId: $reason",
                about = mediaId,
            )
            return false
        }
        // Picker proof clears a session refusal: the sheet
        // listing a working FLAC for this exact track is
        // new evidence the earlier broken swap did not
        // have, and the re-armed candidate still has to
        // pass its audition before anything is cut. The
        // per-URL cooldown below bounds re-arms. (Manual
        // ask-by-hand clears refused the same way.)
        if (mediaId in refused) {
            refused -= mediaId
            TrackLog.d(
                TAG,
                "stage 2 refusal cleared for $mediaId by picker proof",
                about = mediaId,
            )
        }
        // Once per candidate URL per cooldown, not forever: a
        // transient audition/search failure on the exact file
        // the picker still lists must not pin the track to
        // lossy for its whole length. A pending hunt in retry
        // backoff is also re-armed — picker evidence outranks
        // the backoff that was scheduled without it.
        val lastRearm = pickerRearmedUrls[mediaId]
        if (lastRearm != null && lastRearm.first == candidateUrl) {
            val elapsedMs = System.currentTimeMillis() - lastRearm.second
            if (elapsedMs < PICKER_REARM_COOLDOWN_MS) {
                val leftSec =
                    (PICKER_REARM_COOLDOWN_MS - elapsedMs + 999L) / 1_000L
                return refuse(
                    "same candidate already re-armed; ${leftSec}s cooldown left",
                )
            }
        }
        if (SourceResolver.isFailedCandidate(
                target.title, target.artist, candidateUrl,
            )
        ) {
            // Playback already proved this exact URL dead and
            // tombstoned it; picker re-listing it is not new
            // evidence and re-arming loops the same failure.
            return refuse(
                "candidate already failed playback proof; " +
                    "waiting for a different candidate",
            )
        }
        if (target.title.isBlank() || target.isVideo) {
            return refuse(
                if (target.isVideo) {
                    "video track, not an audio upgrade target"
                } else {
                    "no title to match a lossless copy against"
                },
            )
        }
        pickerRearmedUrls[mediaId] =
            candidateUrl to System.currentTimeMillis()
        asked -= mediaId
        clearRetryState(mediaId)
        stage2StartedAtMs[mediaId] = System.currentTimeMillis()
        pending[mediaId] = Pending(target, inFlight = null, playing = playing)
        NerdStats.onLosslessRaceStart(mediaId)
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Lossless found in format list; swapping it in...",
        )
        TrackLog.d(
            TAG,
            "stage 2 re-armed for $mediaId: picker cache lists lossless",
            about = mediaId,
        )
        return true
    }

    /**
     * Tracks whose upgrade broke the playback it was supposed to improve.
     *
     * A swapped-in stream that fails to serve its bytes costs a cut in the
     * audio and a recovery, and the search that produced it is deterministic —
     * ask again and the same catalogue returns the same dead URL. Nothing here
     * expires on a timer: the entry is worth exactly as long as the player that
     * broke on it, and [forgetLastSession] is what draws that line. It used to
     * read "cleared with the rest when the process goes", which is a lifetime
     * this map does not have — see there.
     */
    private val refused = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /**
     * Stops offering [mediaId] any further upgrades this session — its last
     * one is what killed it. Called from the recovery path; see
     * [PlaybackService][com.music.bitchord.playback.PlaybackService].
     */
    /** A proved swap clears an earlier refusal for this track. */
    fun clearRefusal(mediaId: String) {
        refused -= mediaId
    }

    fun refuseUpgrades(mediaId: String) {
        refused += mediaId
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Fallback reason: upgraded stream broke playback; no more swaps this session",
        )
        TrackLog.d(TAG, "$mediaId broke on its upgrade; no more swaps for it", about = mediaId)
    }

    /**
     * Tracks that have already had their second look, whether it found
     * anything or not.
     *
     * [pending] cannot answer this on its own, because [lookAgain] empties it
     * as the question is asked: by the next progress sample a track that has
     * been asked about and a track that was never a candidate look identical.
     * That distinction costs nothing on the resolve path — nothing marks a
     * track pending twice — but it is the whole difference for
     * [adoptUnresolved], which is offered the same playing track every five
     * seconds for as long as it lasts.
     */
    private val asked = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /**
     * Tracks settled while the lossless gate was closed. When the
     * gate opens mid-track the sampler reopens exactly these —
     * a gate-closed verdict must not pin the track for its whole
     * length — without resurrecting tracks a real search answered.
     */
    private val gateSettled = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun markGateSettled(mediaId: String) {
        gateSettled += mediaId
    }

    /** True once, when a gate-settled track may hunt again. */
    fun reopenGateSettled(mediaId: String): Boolean {
        if (mediaId !in gateSettled) return false
        gateSettled -= mediaId
        asked -= mediaId
        clearRetryState(mediaId)
        stage2StartedAtMs[mediaId] = System.currentTimeMillis()
        return true
    }

    /**
     * Seeds a pending hunt from the playing item itself, for a
     * manual upgrade (or gate reopen) with no pending entry:
     * adoptCachedTrack only adopts cache-served tracks with a
     * settled decoder format, so a resolved track whose question
     * was settled had no pending entry and the manual tap
     * launched a job that returned without ever searching.
     */
    fun seedPending(
        mediaId: String,
        target: TrackMatcher.Target,
        playing: StreamFormat?,
    ): Boolean {
        if (target.title.isBlank() || target.isVideo) return false
        if (pending.containsKey(mediaId)) return true
        pending[mediaId] = Pending(target, inFlight = null, playing = playing)
        asked -= mediaId
        clearRetryState(mediaId)
        stage2StartedAtMs[mediaId] = System.currentTimeMillis()
        NerdStats.onLosslessRaceStart(mediaId)
        NerdStats.setLosslessUpgradeStatus(mediaId, "Searching lossless...")
        return true
    }

    /**
     * Whether [mediaId] is worth *evaluating* for a second look, given that
     * nothing has resolved it.
     *
     * The cheap half of [adoptUnresolved], split out because it is asked on the
     * main thread every progress sample while the other half has to wait for
     * the decoder to settle first. Everything here is a fact about the queue
     * entry and the settings; nothing here touches the network.
     */
    /**
     * The media id an upgrade URI's parked stream is keyed by:
     * `v` on a watch URI, the source track key on a
     * `bitchord://source?s=…&t=…` URI. Source-backed tracks
     * carry no `v`, and keying [forcedStream] on `v` alone made
     * every source-backed upgrade unservable — the audition
     * reopened the pinned source instead of the candidate.
     */
    internal fun upgradeMediaId(
        videoId: String?,
        sourceConfigId: String?,
        sourceTrackId: String?,
    ): String? = videoId?.takeIf { it.isNotBlank() }
        ?: if (!sourceConfigId.isNullOrBlank() &&
            !sourceTrackId.isNullOrBlank()
        ) {
            SourceRegistry.trackKey(sourceConfigId, sourceTrackId)
        } else {
            null
        }

    /**
     * Whether a queue URI's shape can carry a Stage 2 upgrade at
     * all: a watch URI with `v`, or a source-backed URI with
     * `s`+`t` and no `v` needed. A picked addon row (`mix=`)
     * is strict — that row as itself, never a substitute — so
     * it is refused unless the listener asked by hand. Videos
     * are never audio-upgrade targets. Pure, so the
     * source-backed trigger is testable without a framework Uri.
     */
    internal fun isUpgradeableUriShape(
        authority: String?,
        videoId: String?,
        sourceConfigId: String?,
        sourceTrackId: String?,
        pickedMix: String?,
        isVideo: Boolean,
        handAsked: Boolean,
    ): Boolean {
        if (isVideo) return false
        if (authority == "source") {
            if (upgradeMediaId(null, sourceConfigId, sourceTrackId) == null) {
                return false
            }
            return pickedMix == null || handAsked
        }
        return !videoId.isNullOrBlank()
    }

    fun couldStillUpgrade(mediaId: String, uri: Uri?): Boolean {
        if (uri == null || !isUpgradeableUriShape(
                authority = uri.authority,
                videoId = uri.getQueryParameter("v"),
                sourceConfigId = uri.getQueryParameter("s"),
                sourceTrackId = uri.getQueryParameter("t"),
                pickedMix = uri.getQueryParameter(SourceResolver.MIX_PARAM),
                isVideo = uri.getQueryParameter("m") == "1",
                handAsked = mediaId in handAsked,
            )
        ) return false
        // Already upgraded: this *is* the better copy. Except when the listener
        // has asked by hand, where the marker is on a *reverted* item and
        // saying "this is the copy that was chosen" is the very thing being
        // overruled — see [askByHand].
        if (markerBlocksUpgrade(
                marker = uri.getQueryParameter(MARKER),
                forcedPresent = forced.containsKey(mediaId) ||
                    forcedStream(uri) != null,
                handAsked = mediaId in handAsked,
            )
        ) return false
        // A hand-reverted item stays excluded unless asked
        // by hand, forced stream or not.
        if (mediaId !in handAsked &&
            uri.getQueryParameter(MARKER) == ORIGINAL
        ) return false
        if (mediaId in asked || mediaId in refused || pending.containsKey(mediaId)) return false
        // A failed search re-offers itself only after its backoff;
        // without this the sampler would re-run it every sample.
        if (!retryDue(mediaId)) return false
        // Same widening as [settledForLess]: a track playing off the cache is
        // worth a second look whenever anything outranks YouTube, not only
        // when lossless was asked for.
        return SourceResolver.canSubstituteForYouTube()
    }

    /**
     * Marks a track that is playing without ever having been resolved.
     *
     * [settledForLess] is reached from the resolving data source, which is the
     * only place that knows what was asked for and what came back — and which
     * a track playing off the disk cache never reaches at all. `CacheDataSource`
     * wraps the resolver rather than the other way round, so bytes already on
     * disk are served without a resolve, without a lookup, and so without
     * anything marking the track worth a second look. The tracks that hit this
     * hardest are the ones restored into the queue at startup: their bytes were
     * written by a previous process, so nothing in *this* one has ever asked a
     * module about them, and they would play at last session's bitrate for the
     * rest of the session and every session after it, while a freshly queued
     * copy of the same song upgraded within seconds.
     *
     * @param playingMime what the *decoder* says about the bytes it is being
     *   fed, and it must be this track's — see
     *   [PlaybackService.audioFormatFor][com.music.bitchord.playback.PlaybackService].
     *   The one thing worth not doing here is hunting a lossless copy of a
     *   track that is already playing one, which is exactly what a cache entry
     *   written by a previous session's successful upgrade holds.
     * @param playing how good those bytes are, for
     *   [SourceResolver.worthSwapping] to weigh candidates against — measured
     *   off the decoder or off the cache entry's own size, never from a
     *   resolver figure, because there was no resolve.
     *
     *   This used to be hardcoded null, on the reasoning that a lossy stream
     *   from the cache cannot say what bitrate it is and an unknown floor is
     *   the conservative choice. It is not conservative; it is a floor nothing
     *   lossy clears, which quietly narrowed the whole path to lossless-only.
     *   Measured on the track that was reported — 'The Night We Met', upgraded
     *   to Tidal's AAC 320 in one session and restarted into its YouTube Opus:
     *
     *   ```
     *     17:39:47.471  90DKXLbzLto <- audio/opus 48.0kHz bitrate n/a
     *     17:39:47.518  is playing from cache and was never resolved; looking…
     *     17:39:55      three candidates, each "offered 320 kbps; looking further"
     *     ——— nothing ———
     *   ```
     *
     *   The second look ran, found the same 320kbps copy it had swapped in
     *   twenty minutes earlier, and [SourceResolver.worthSwapping] dropped all
     *   three on `playing?.kbps ?: return false`. There is no lossless copy of
     *   that track behind any configured module — the one advertising FLAC in
     *   search serves AAC from its stream endpoint — so the listener got the
     *   "Upgrading Quality" badge, then silence on it, then Opus for the rest
     *   of the session. Against the real floor the gain is 320 − ~160, which
     *   clears [SourceResolver.worthSwapping]'s minimum twice over.
     * @return true if the track is now pending, i.e. worth calling
     *   [lookAgain] for.
     */
    fun adoptUnresolved(
        mediaId: String,
        uri: Uri,
        target: TrackMatcher.Target,
        playingMime: String?,
        playing: StreamFormat?,
    ): Boolean {
        if (!couldStillUpgrade(mediaId, uri)) return false
        // [asked] is set only on the two *verdicts* below, not on adoption.
        // Both are facts about the bytes on disk and the row that queued them,
        // neither changes while the track plays, and neither is worth
        // re-deciding every five seconds. A track that gets adopted needs no
        // entry here at all: [pending] keeps [couldStillUpgrade] off it for
        // exactly as long as the question is genuinely open, and marking it
        // answered before it has been asked is what made a skip permanent.
        if (NerdStats.isLosslessMime(playingMime)) {
            asked += mediaId
            // The codec is named because this line is a dead end — the track is
            // in [asked] by now and will never be offered an upgrade again — and
            // without it there is no way to tell a correct verdict from one
            // reached on the previous track's format.
            TrackLog.d(
                TAG,
                "'${target.title}' is already playing $playingMime from cache; no second look needed",
                about = mediaId,
            )
            return false
        }
        if (target.title.isBlank()) {
            asked += mediaId
            return false
        }
        pending[mediaId] = Pending(target, inFlight = null, playing = playing)
        stage2Start(mediaId)
        NerdStats.onLosslessRaceStart(mediaId)
        if (SourceResolver.losslessAllowedNow()) {
            NerdStats.setLosslessUpgradeStatus(mediaId, "Searching lossless...")
        } else {
            AppSettings.losslessGateClosedReason()?.let { reason ->
                NerdStats.setLosslessUpgradeStatus(mediaId, reason)
            }
        }
        TrackLog.d(
            TAG,
            "'${target.title}' is playing ${playing?.summary ?: "an unmeasured stream"} from cache " +
                "and was never resolved; looking for a better copy",
            about = mediaId,
        )
        return true
    }

    /**
     * Looks for a stream that actually satisfies the request, for a track
     * already playing.
     *
     * The track stays in [NerdStats.racingLossless] when this returns a stream
     * — the caller ends it once the swap has landed or been given up on. The
     * badge describes the *upgrade*, not the search behind it, and those stop
     * being the same thing as soon as the search can finish before the track
     * it was for comes round. That is now the ordinary case: a track is
     * resolved while its predecessor plays, so by the time a listener is
     * hearing it the lookup has often been sitting on the answer for a minute.
     * Ended here, "Upgrading Quality" was drawn for the few milliseconds
     * between the track becoming current and this returning, and the audio
     * then changed five seconds later with nothing on screen having said so.
     *
     * @param playingDurationSec the runtime the *decoder* reports, which is
     *   the one thing here that is measured rather than claimed. A candidate
     *   has to match it — see [SourceResolver.upgradeFor].
     * @return the better stream, or null if there isn't one, in which case
     *   this track is never asked about again.
     */
    /**
     * Computes the duration to match against during an upgrade.
     * When runtime decoder duration differs severely from the known catalogue
     * duration (e.g. a 3:29 video edit playing for a 5:02 album track), the
     * authoritative catalogue duration is preserved so the correct recording can
     * be found.
     */
    fun effectiveTargetDuration(expectedSec: Int?, playingSec: Int?): Int? {
        return if (expectedSec != null && playingSec != null &&
            TrackMatcher.isSevereMismatch(expectedSec, playingSec)
        ) {
            expectedSec
        } else {
            playingSec ?: expectedSec
        }
    }

    suspend fun lookAgain(mediaId: String, playingDurationSec: Int?): SourceStream? =
        lookAgainCandidates(mediaId, playingDurationSec).firstOrNull()

    /**
     * Test seam: replaces the resolver search so the retry logic can
     * be exercised without standing up sources or extensions.
     */
    internal var candidateSearchForTest:
        (suspend (TrackMatcher.Target, StreamFormat?, String?) -> List<SourceStream>)? = null

    /**
     * [lookAgain]'s ranked candidates, best first, for audition
     * fall-through: if the first candidate fails its audition the
     * caller tries the next instead of abandoning the upgrade.
     *
     * An in-flight lookup that returns nothing — or a stream that
     * fails [SourceResolver.worthSwapping]/same-recording — no
     * longer settles the question. It falls through to a fresh,
     * warm search in the same pass (providers have answered once by
     * then; the download sheet finds FLAC in exactly this state),
     * and a search that still finds nothing schedules a backed-off
     * retry rather than marking the track answered. Only attempts
     * exhausted settles it. Cancellation (skip) learns nothing and
     * leaves the track pending, as before.
     */
    suspend fun lookAgainCandidates(
        mediaId: String,
        playingDurationSec: Int?,
    ): List<SourceStream> {
        val waiting = pending[mediaId] ?: return emptyList()
        if (!retryDue(mediaId)) return emptyList()
        val attempt = (searchAttempts[mediaId] ?: 0) + 1
        searchAttempts[mediaId] = attempt
        retryAtMs.remove(mediaId)
        var found: List<SourceStream> = emptyList()
        var answered = false
        var diagnostic: String? = null
        val expectedSec = waiting.target.durationSec
        val effectiveDurationSec = effectiveTargetDuration(expectedSec, playingDurationSec)
        if (expectedSec != null && playingDurationSec != null &&
            TrackMatcher.isSevereMismatch(expectedSec, playingDurationSec)
        ) {
            TrackLog.w(
                TAG,
                "playing duration ($playingDurationSec s) drifted severely from catalogue duration ($expectedSec s); preserving catalogue duration for upgrade",
                about = mediaId,
            )
        }
        val target = waiting.target.copy(durationSec = effectiveDurationSec)
        if (SourceResolver.losslessAllowedNow()) {
            NerdStats.setLosslessUpgradeStatus(mediaId, "Searching lossless...")
            NerdStats.onLosslessRaceStart(mediaId)
        } else if (waiting.playing?.isLossless != true) {
            // Lossy improvement may still run; lossless may not.
            // The exact gate reason, not a generic shrug: metered
            // tier, streaming switch, offline/not-validated.
            diagnostic = AppSettings.losslessGateClosedReason()
                ?.removePrefix("Fallback reason: ")
                ?: "lossless gate closed"
        }
        // Held apart so a generic resolver diagnostic cannot
        // overwrite the exact gate reason before the settle.
        val gateDiagnostic = diagnostic?.takeIf {
            !SourceResolver.losslessAllowedNow()
        }
        // One cap for everything: the search gets the user's budget
        // or whatever of the Stage 2 cap is left, whichever is
        // smaller, keeping a slice in reserve so a candidate found
        // at the deadline still gets an audition attempt. At/past
        // the cap the question settles immediately — the badge
        // never outlives it.
        stage2Start(mediaId)
        val capRemainingMs = stage2RemainingMs(mediaId)
        if (capRemainingMs <= 1_000L) {
            scheduleRetryOrSettle(
                mediaId, waiting,
                diagnostic ?: "lossless upgrade exceeded the " +
                    "${LosslessPolicy.STAGE2_TOTAL_BUDGET_MS / 1000}s cap",
            )
            NerdStats.onLosslessRaceEnd(mediaId)
            return emptyList()
        }
        val stageTimeoutMs = minOf(
            SourceResolver.losslessUpgradeBudgetMs(),
            (capRemainingMs - LosslessPolicy.AUDITION_TIMEOUT_MS).coerceAtLeast(1_500L),
        )
        return try {
            val result = withTimeoutOrNull(stageTimeoutMs) {
                // The lookup still running when the fallback won the
                // race gets first refusal — checked against the
                // stricter same-recording bar, as before.
                waiting.inFlight?.let { lookup ->
                    // The Stage 1 race gets first refusal, but not
                    // the whole budget: it and the fresh search used
                    // to run sequentially under one cap, so a race
                    // that hung (queued extension hook, silent CDN)
                    // ate the full 10s and the fresh search — the
                    // one the format picker proves works — was
                    // killed after ~0s, burning the attempt. Cap
                    // the await at 2.5s (or half the stage budget)
                    // and spend the rest searching afresh.
                    // Not runCatching: it would swallow the search
                    // deadline's cancellation and run the fresh
                    // search past the budget it just exhausted.
                    val late = try {
                        withTimeout(minOf(2_500L, stageTimeoutMs / 2)) {
                            lookup.await()
                        }
                    } catch (timedOut: TimeoutCancellationException) {
                        if (!currentCoroutineContext().isActive) throw timedOut
                        diagnostic =
                            "in-flight lossless lookup did not answer within 2.5s; searching afresh"
                        // Stage 2 does not cancel the Stage 1
                        // lookup: it may still deliver the FLAC
                        // into the shared cache, and the retry
                        // snapshot keeps it for first refusal.
                        null
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (late != null &&
                        SourceResolver.worthSwapping(late.format, waiting.playing) &&
                        SourceResolver.sameRecordingAs(late.durationSec, effectiveDurationSec)
                    ) {
                        return@withTimeoutOrNull listOf(late)
                    }
                    if (late != null) {
                        diagnostic =
                            "in-flight candidate rejected (not worth swapping / different recording)"
                    }
                    // Null or rejected is not an answer any more:
                    // fall through to the fresh search below instead
                    // of settling the track on AAC for its whole length.
                    TrackLog.d(
                        TAG,
                        "in-flight lookup for '${waiting.target.title}' gave nothing usable; " +
                            "searching afresh",
                        about = mediaId,
                    )
                }
                val searched = candidateSearchForTest?.invoke(
                    target, waiting.playing, waiting.servedBy,
                ) ?: SourceResolver.upgradeCandidates(
                    target,
                    playing = waiting.playing,
                    servedBy = waiting.servedBy,
                    trackIdHint = mediaId,
                    onDiagnostic = { reason -> diagnostic = reason },
                    onStage = { stage ->
                        NerdStats.setLosslessUpgradeStatus(mediaId, stage)
                    },
                    onProviderDiagnostics = { lines ->
                        NerdStats.setLosslessProviderDiagnostics(mediaId, lines)
                    },
                )
                searched.filter {
                    SourceResolver.worthSwapping(it.format, waiting.playing) &&
                        SourceResolver.sameRecordingAs(it.durationSec, effectiveDurationSec)
                }
            }
            if (result == null) {
                // Search budget elapsed with no answer: a verdict
                // about this attempt, not about the track. Retry
                // with backoff (fresh search, in-flight dropped)
                // until attempts are exhausted.
                answered = true
                val reason = gateDiagnostic ?: diagnostic
                    ?: "lossless search timed out after ${stageTimeoutMs}ms"
                scheduleRetryOrSettle(mediaId, waiting, reason)
                emptyList()
            } else {
                answered = true
                found = result
                if (found.isEmpty()) {
                    scheduleRetryOrSettle(
                        mediaId,
                        waiting,
                        gateDiagnostic ?: diagnostic
                            ?: "no lossless candidate from any enabled source",
                    )
                } else {
                    val best = found.first()
                    if (needsLosslessFollowUp(best.format)) {
                        followUps[mediaId] = waiting.copy(
                            target = target,
                            inFlight = null,
                            playing = best.format,
                            servedBy = best.sourceConfigId,
                        )
                    }
                    // Not settled until a swap lands: if every
                    // audition fails, [auditionFailed] re-offers the
                    // search from this snapshot.
                    awaitingAudition[mediaId] = waiting.copy(target = target, inFlight = null)
                    pending.remove(mediaId)
                    NerdStats.setLosslessUpgradeStatus(
                        mediaId,
                        "Searching lossless... found ${best.sourceName ?: "source"} " +
                            best.format.summary,
                    )
                }
                found
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Same contract as a timed-out search: retry with backoff
            // while attempts remain, settle when exhausted, reason in
            // Audio Pipeline — never propagate into the upgrade job as
            // an uncaught failure.
            TrackLog.w(TAG, "lossless candidate search failed for $mediaId", error)
            answered = true
            scheduleRetryOrSettle(
                mediaId,
                waiting,
                "lossless search failed: ${error.message ?: error.javaClass.simpleName}",
            )
            emptyList()
        } finally {
            if (!answered) {
                // Cancelled — the queue moved on. Nothing was
                // learned; leave the track pending (minus the spent
                // attempt, so a return visit is not charged for a
                // search that never ran) and do not mark it answered.
                searchAttempts[mediaId] = (attempt - 1).coerceAtLeast(0)
                if (searchAttempts[mediaId] == 0) searchAttempts.remove(mediaId)
            }
            if (found.isEmpty()) NerdStats.onLosslessRaceEnd(mediaId)
        }
    }

    /** Outcome of auditioning one candidate — see [tryUpgradeCandidates]. */
    enum class CandidateOutcome {
        SWAPPED, AUDITION_FAILED, CANDIDATE_REFUSED, STOPPED,

        /** The swap cut audible playback and proof reverted it. */
        CUT_REVERTED,
    }

    /**
     * Auditions [candidates] in ranked order until one swaps in.
     * An audition failure tries the next candidate (top
     * [LosslessPolicy.MAX_AUDITION_CANDIDATES]); [CandidateOutcome.STOPPED]
     * (queue moved on, gate closed, crossfade) stops at once so a
     * stale search can never hijack the new track.
     *
     * @return the stream that swapped in, or null with the last
     *   audition failure reason in [lastFailureReason].
     */
    suspend fun tryUpgradeCandidates(
        candidates: List<SourceStream>,
        lastFailureReason: (String) -> Unit = {},
        lastStoppedReason: (String) -> Unit = {},
        attemptSwap: suspend (SourceStream) -> Pair<CandidateOutcome, String?>,
    ): SourceStream? = tryUpgradeCandidatesCounted(
        candidates, lastFailureReason, lastStoppedReason,
    ) { candidate, _ -> attemptSwap(candidate) }

    suspend fun tryUpgradeCandidatesCounted(
        candidates: List<SourceStream>,
        lastFailureReason: (String) -> Unit = {},
        lastStoppedReason: (String) -> Unit = {},
        attemptSwap: suspend (SourceStream, Int) -> Pair<CandidateOutcome, String?>,
    ): SourceStream? {
        val ordered = LosslessPolicy.auditionOrder(candidates)
        var cutReverts = 0
        for ((index, candidate) in ordered.withIndex()) {
            val (outcome, reason) = try {
                attemptSwap(candidate, ordered.size - index)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // One candidate's audition blowing up is that
                // candidate failing, not the upgrade (or playback)
                // dying: record the reason and try the next.
                TrackLog.w(TAG, "upgrade audition failed", error)
                CandidateOutcome.AUDITION_FAILED to
                    "audition failed: ${error.message ?: error.javaClass.simpleName}"
            }
            when (outcome) {
                CandidateOutcome.SWAPPED -> return candidate
                CandidateOutcome.STOPPED -> {
                    lastStoppedReason(reason ?: "swap stopped")
                    return null
                }
                CandidateOutcome.CANDIDATE_REFUSED ->
                    lastStoppedReason(reason ?: "candidate refused")
                CandidateOutcome.AUDITION_FAILED ->
                    lastFailureReason(reason ?: "audition failed")
                CandidateOutcome.CUT_REVERTED -> {
                    cutReverts++
                    lastFailureReason(reason ?: "swap reverted")
                    // Audible-cut budget: after this many cuts
                    // reverted, settle on the stream that was
                    // already playing instead of tearing it down
                    // for every remaining provider in the round.
                    if (LosslessPolicy.cutRevertBudgetExhausted(
                            cutReverts,
                        )
                    ) {
                        return null
                    }
                }
            }
        }
        return null
    }

    /**
     * Every auditioned candidate failed. The search that found them
     * is not the last word — providers rotate signed URLs and a
     * fresh search routinely returns a working copy — so this
     * schedules the same backed-off retry a fruitless search gets,
     * and only settles the track when attempts are exhausted.
     */
    fun auditionFailed(mediaId: String, reason: String) {
        val waiting = awaitingAudition.remove(mediaId)
        removeForced(mediaId)
        shelved.remove(mediaId)
        if (waiting == null) {
            // A shelved copy that no longer proves itself (signed
            // URL expired) has no pending snapshot to retry from.
            // Settling it as answered — what scheduleRetryOrSettle
            // did with a null waiting — pinned the track to AAC
            // for the rest of the playback even though a fresh
            // search is exactly what the download sheet proves
            // works. Re-open the question instead: the sampler
            // re-adopts the playing track and searches afresh.
            asked -= mediaId
            stage2StartedAtMs.remove(mediaId)
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Fallback reason: audition: $reason (will search afresh)",
            )
            NerdStats.onLosslessRaceEnd(mediaId)
            return
        }
        scheduleRetryOrSettle(mediaId, waiting, "audition: $reason")
        NerdStats.onLosslessRaceEnd(mediaId)
    }

    /**
     * A swap attempt stopped without auditioning another candidate
     * (gate closed, queue moved on, crossfade, too little track
     * left). This state used to leak: [awaitingAudition] stayed
     * populated with [pending] empty, so the sampler re-adopted and
     * re-searched every 15s, or the badge outlived the job. Every
     * stop now lands in an explicit state with the exact reason in
     * Audio Pipeline and the badge down.
     */
    fun upgradeStopped(mediaId: String, reason: String) {
        val waiting = awaitingAudition.remove(mediaId)
        when {
            reason == "too little track left" ||
                reason.startsWith("swap refused:") ||
                reason.contains("refused under Lossless") -> {
                // Terminal even with a shelved copy: keeping the
                // shelf looped a doomed job every sampler tick and
                // blocked picker candidates behind it.
                shelved.remove(mediaId)
                pending.remove(mediaId)
                asked += mediaId
                stage2StartedAtMs.remove(mediaId)
                NerdStats.setLosslessUpgradeStatus(
                    mediaId, "Fallback reason: $reason; staying on High quality",
                )
            }
            shelved.containsKey(mediaId) -> {
                // Proved copy kept for the re-offer; not answered.
                // Reset the cap clock so the re-offer gets a real
                // audition slice, not a 1ms expired-cap failure
                // that evicts a proved FLAC.
                asked -= mediaId
                stage2StartedAtMs[mediaId] = System.currentTimeMillis()
                NerdStats.setLosslessUpgradeStatus(
                    mediaId, "Fallback reason: $reason (upgrade shelved)",
                )
            }
            reason.startsWith("queue moved on") -> {
                waiting?.inFlight?.cancel()
                stage2StartedAtMs.remove(mediaId)
                NerdStats.setLosslessUpgradeStatus(
                    mediaId, "Fallback reason: $reason",
                )
            }
            else -> scheduleRetryOrSettle(mediaId, waiting, reason)
        }
        NerdStats.onLosslessRaceEnd(mediaId)
    }

    /** A swap landed: status names the provider and codec that won. */
    fun onSwapSuccess(mediaId: String, stream: SourceStream) {
        awaitingAudition.remove(mediaId)
        retryAtMs.remove(mediaId)
        if (!needsLosslessFollowUp(stream.format)) {
            searchAttempts.remove(mediaId)
            stage2StartedAtMs.remove(mediaId)
        }
        val provider = stream.sourceName?.takeIf { it.isNotBlank() } ?: "Source"
        val codec = (stream.format.normalizedCodec ?: "audio").uppercase()
        val rate = stream.format.sampleRateHz?.let {
            " · ${"%.1f".format(java.util.Locale.ROOT, it / 1000f).removeSuffix(".0")} kHz"
        }.orEmpty()
        val depth = stream.format.bitDepth?.let { " · $it-bit" }.orEmpty()
        val kbps = stream.format.kbps?.let { " · $it kbps" }.orEmpty()
        NerdStats.setLosslessUpgradeStatus(
            mediaId, "Upgraded: $codec$depth$rate$kbps · $provider",
        )
        NerdStats.onLosslessRaceEnd(mediaId)
    }

    /** Drops the parked forced stream without touching retry state. */
    fun dropForced(mediaId: String) {
        removeForced(mediaId)
    }

    /**
     * One swapped-in candidate failed proof and was reverted.
     * Candidate-scoped only: the parked/shelved copy of that
     * candidate goes, but the attempt accounting stays —
     * [awaitingAudition], search attempts, the Stage 2 clock
     * and picker re-arm cooldowns. [forget] here wiped all of
     * it, so auditionFailed found nothing waiting, re-opened
     * the question, and the sampler re-hunted and re-cut the
     * track for its whole length.
     */
    fun candidateReverted(mediaId: String) {
        removeForced(mediaId)
        shelved.remove(mediaId)
        auditioning -= mediaId
    }

    /**
     * Whose bytes the `#hifi` audition entry currently holds, by
     * media id. A failed audition keeps its entry: fall-through
     * to a *different* candidate discards it before writing (two
     * files under one key is the splice corruption), while a
     * retry of the *same* URL — stall, timeout, signed URL still
     * valid — reuses the bytes already paid for instead of
     * re-downloading the header and range from cold.
     */
    private val auditionCacheUrls = ConcurrentHashMap<String, String>()

    /** Records that [mediaId]'s audition entry holds [url]'s bytes. */
    fun noteAuditionCache(mediaId: String, url: String) {
        auditionCacheUrls[mediaId] = url
    }

    /** The URL [mediaId]'s audition entry holds bytes for, if known. */
    fun auditionCacheUrlFor(mediaId: String): String? =
        auditionCacheUrls[mediaId]

    /**
     * The 16-bit forced stream a Stage 3 audition displaced, by
     * media id. Stage 3 parks its 24-bit candidate over the stream
     * that is actually playing so the audition can reach it through
     * the resolving data source; every exit that does not swap —
     * audition failure, throughput refusal, gate closing, pause,
     * skip, cancellation — must put the 16-bit stream back, or the
     * next reopen of the playing item would be served the unproved
     * 24-bit URL. A null value means there was no forced stream
     * (direct 16-bit start), so restoring drops the candidate.
     */
    /** The parked forced stream only (never a shelved one), if any. */
    internal fun forcedOnly(mediaId: String): SourceStream? = forced[mediaId]

    private val stage3DisplacedForced = ConcurrentHashMap<String, SourceStream>()
    private val stage3DisplacedNone =
        java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** Parks a Stage 3 [candidate], remembering what it displaced. */
    internal fun parkStage3Candidate(
        mediaId: String,
        candidate: SourceStream,
        aliasId: String? = null,
    ) {
        if (!stage3DisplacedForced.containsKey(mediaId) &&
            mediaId !in stage3DisplacedNone
        ) {
            val previous = forced[mediaId]
            if (previous == null) {
                stage3DisplacedNone += mediaId
            } else {
                stage3DisplacedForced[mediaId] = previous
            }
        }
        parkForced(mediaId, candidate, aliasId)
    }

    /** Restores the displaced 16-bit forced stream, if Stage 3 parked one. */
    internal fun restoreStage3Forced(mediaId: String) {
        val previous = stage3DisplacedForced.remove(mediaId)
        val displacedNone = stage3DisplacedNone.remove(mediaId)
        when {
            previous != null -> parkForced(
                mediaId, previous, forcedAliases[mediaId],
            )
            displacedNone -> removeForced(mediaId)
        }
    }

    /**
     * The hard timeout behind the badge has elapsed with no answer.
     *
     * A cancelled search is normally left pending — "nothing was learned" —
     * and that is right while the search might still be resumed. It stops
     * being right once the listener's own `Stream search timeout` has passed:
     * the answer is then that there was no answer in the time allowed, and
     * leaving the track pending would have the progress sampler re-run the
     * same ten-second search every five seconds for the rest of the track.
     * Recorded as a settled no, which the manual "Upgrade quality" row can
     * still reopen through [askByHand].
     */
    fun giveUpAfterTimeout(mediaId: String) {
        val waiting = pending[mediaId] ?: awaitingAudition[mediaId] ?: return
        waiting.inFlight?.cancel()
        followUps.remove(mediaId)?.inFlight?.cancel()
        // A timeout settles this attempt, not the track: retry
        // with backoff while attempts remain (the sampler re-offers
        // it), settle only when they are exhausted.
        scheduleRetryOrSettle(
            mediaId,
            waiting,
            "lossless search timed out after ${SourceResolver.losslessUpgradeBudgetMs()}ms",
        )
        NerdStats.onLosslessRaceEnd(mediaId)
        TrackLog.d(
            TAG,
            "upgrade search for '${waiting.target.title}' timed out; " +
                "attempt ${searchAttempts[mediaId] ?: 0}/$MAX_SEARCH_ATTEMPTS",
            about = mediaId,
        )
    }

    /**
     * A fresh play of [mediaId] has begun on [uri] — re-open a verdict that no
     * longer describes what is playing.
     *
     * [asked] means "this track has had its second look", and the comment on it
     * scopes that to one playback: *for as long as it lasts*. Nothing enforced
     * the scope. The set is keyed by media id alone and survives the track
     * ending, so playing the same song twice in one session went:
     *
     * ```
     *   23:38:28  substituted: 'Gehra Hua' … over YouTube at Dolby Atmos   ← asked += i1o1p_DD6TU
     *   23:44:07  TIMING track selected: i1o1p_DD6TU (reason=3)            ← and nothing at all
     * ```
     *
     * The second play is a different stream from the one the verdict was
     * reached about. The upgraded bytes live under their own rendition key and
     * the marked item URI went with the queue entry that carried it, so a
     * fresh entry reads the *base* cache entry — the 146kbps Opus YouTube
     * served before the upgrade — and [couldStillUpgrade] then refuses it a
     * second look on the strength of a yes that applied to the copy it is no
     * longer playing. The track plays worse the second time than the first,
     * for the rest of the process, and silently: this is the cheap main-thread
     * check, so nothing is logged when it says no.
     *
     * Guarded on the marker rather than cleared unconditionally. An item that
     * *is* the upgraded copy — or a hand-reverted `q=original` — is already
     * excluded by [couldStillUpgrade] on its own terms, and re-opening those
     * would have the swap that just happened looked for again. And this is a
     * transition, not a progress sample, so it cannot reinstate the every-five-
     * seconds offer that [asked] exists to prevent: pausing and resuming does
     * not come through here.
     *
     * @param rendition the item's [MARKER], via [cacheTag] — null for an
     *   ordinary queue entry, set on an upgraded or hand-reverted one. Taken
     *   as the marker rather than as the `Uri` it came from because that is
     *   the whole of what this reads, and because `Uri` is a framework stub
     *   under unit test.
     */
    fun onPlaybackStarted(mediaId: String, rendition: String?) {
        // Stage 3 reopens on every fresh play, marked rendition or
        // not: a replay that starts on the 16-bit `q=hifi` copy is
        // exactly the track the silent 24-bit check is for, and an
        // already-24-bit replay is refused by eligibility, not by
        // a stale verdict. A quality swap never reaches here (the
        // transition is recognised as a swap first), so this cannot
        // re-arm Stage 3 mid-play.
        resetStage3(mediaId)
        if (rendition != null) return
        asked -= mediaId
        // A fresh play gets a fresh search budget and no stale status.
        clearRetryState(mediaId)
        stage2StartedAtMs.remove(mediaId)
        NerdStats.restartLosslessRaceClock(mediaId)
        NerdStats.clearLosslessUpgradeStatus(mediaId)
    }

    /**
     * Whether [mediaId] is *known* to be playing YouTube's own copy, so the
     * player menu should offer to upgrade it rather than to revert it.
     *
     * The menu used to read this off [OriginalVersion][com.music.bitchord.playback.OriginalVersion]'s
     * pin alone, which only a listener's own revert ever sets. An upgrade that
     * is found, swapped in and then fails to prove itself puts the track back
     * on the stream it came from — see the revert path in
     * [PlaybackService][com.music.bitchord.playback.PlaybackService] — and
     * nothing pins anything, so the menu went on offering "Revert to original"
     * for a track already playing YouTube's Opus. The row did nothing, and the
     * one row that would have helped was the one it was standing in front of.
     *
     * Both halves are required, and each rules out a different wrong answer:
     *
     *  - **No upgrade marker on the item.** [StreamChoice] records the copy the
     *    *first* resolve settled on and is not cleared when an upgrade swaps a
     *    better one in, so on a successfully upgraded track it still names
     *    YouTube. The marker is what says the swap happened, and a track
     *    playing its upgraded copy is exactly the one that should be offered
     *    the revert.
     *  - **A recorded choice that is not a substitute.** `null` means nothing
     *    resolved this track in this process — it is playing off the disk cache
     *    — and what is in that entry is genuinely unknown. Today's behaviour is
     *    kept there deliberately: revert stays on offer as the escape hatch for
     *    a substitution nothing announced, which is the case it was written for.
     */
    fun isKnownToBePlayingYouTubesOwn(mediaId: String, rendition: String?): Boolean {
        if (rendition != null) return false
        return StreamChoice.of(mediaId) != null && !StreamChoice.isSubstitute(mediaId)
    }

    /**
     * Test seam. [couldStillUpgrade] cannot answer this on its own — it also
     * consults [SourceResolver.canSubstituteForYouTube], which needs a
     * populated registry — so the verdict is read directly to keep the scoping
     * of [asked] testable without standing a source list up around it.
     */
    internal fun hasAnsweredFor(mediaId: String): Boolean = mediaId in asked

    /**
     * Exact settled-ban reason for [mediaId], or null when
     * no ban stands. Asked/refused used to be silent in
     * the sampler: the status line kept whatever stale
     * text the hunt left while the ban decided.
     */
    fun settledReason(mediaId: String): String? = when {
        mediaId in refused ->
            "Fallback reason: upgrades refused this session " +
                "(a swap broke playback); picker proof or " +
                "manual upgrade re-opens it"
        mediaId in asked ->
            "Fallback reason: lossless already searched this " +
                "playback; picker proof or manual upgrade re-opens it"
        else -> null
    }

    /** Test seam: puts [mediaId] in the state a completed second look leaves it. */
    internal fun markAnsweredForTest(mediaId: String) {
        asked += mediaId
    }

    /**
     * Cancels the in-flight lossless search for [mediaId] because the
     * queue moved on (Next / Skip). Cancelling the upgrade *job* alone
     * does not cancel the resolver deferred it was awaiting, so a stale
     * search kept spending radio under the new track; this cancels the
     * deferred itself. The track is not marked answered — coming back
     * to it starts a fresh search — and a shelved proved upgrade is
     * kept for that return.
     */
    fun cancelPending(mediaId: String) {
        pending.remove(mediaId)?.inFlight?.cancel()
        followUps.remove(mediaId)?.inFlight?.cancel()
        clearRetryState(mediaId)
        stage2StartedAtMs.remove(mediaId)
        NerdStats.onLosslessRaceEnd(mediaId)
    }

    /** Cancels every pending search except [keepMediaId]'s — rapid skips. */
    fun cancelPendingExcept(keepMediaId: String?) {
        (pending.keys + followUps.keys)
            .filter { it != keepMediaId }
            .forEach(::cancelPending)
    }

    /** Test seam: registers a pending search with a live deferred. */
    internal fun registerPendingForTest(
        mediaId: String,
        inFlight: Deferred<SourceStream?>?,
        playing: StreamFormat? = null,
        servedBy: String? = null,
    ) {
        pending[mediaId] = Pending(
            target = TrackMatcher.Target(title = "Test", artist = "Artist", durationSec = 200),
            inFlight = inFlight,
            playing = playing,
            servedBy = servedBy,
        )
        clearRetryState(mediaId)
        stage2StartedAtMs[mediaId] = System.currentTimeMillis()
        asked -= mediaId
    }

    /** Abandons the second look for [mediaId] — the queue has moved on. */
    fun forget(mediaId: String) {
        pending.remove(mediaId)?.inFlight?.cancel()
        followUps.remove(mediaId)?.inFlight?.cancel()
        removeForced(mediaId)
        shelved.remove(mediaId)
        auditioning -= mediaId
        // A request made by hand is about the track the listener was listening
        // to. Once the queue has moved off it there is nothing left to honour,
        // and an exemption that outlived its moment would let the next visit to
        // the track re-run a search that has already been answered.
        handAsked -= mediaId
        gateSettled -= mediaId
        pickerRearmedUrls.remove(mediaId)
        auditionCacheUrls.remove(mediaId)
        clearRetryState(mediaId)
        stage2StartedAtMs.remove(mediaId)
        NerdStats.onLosslessRaceEnd(mediaId)
    }

    /**
     * Tracks the listener has asked to upgrade themselves.
     *
     * The one exemption from [couldStillUpgrade]'s marker rule, and it needs to
     * be an exemption rather than a rewritten item. A reverted track is playing
     * its `q=original` rendition; the ordinary way to make it a candidate again
     * would be to put the unmarked item back, and that costs a break in the
     * audio *before* anything better has even been looked for — the listener
     * hears the same YouTube copy stop and restart, and then stop again when
     * the upgrade actually lands. Two cuts, one of which bought nothing.
     *
     * Left in place, the marked item is upgraded exactly like any other: the
     * search runs under the music, the audition proves the replacement, and
     * [upgradedUri] takes the `direct_youtube` out of the URI it builds so the
     * one cut the listener does hear is the one that changes the audio.
     */
    private val handAsked = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /**
     * Re-opens the upgrade question for [mediaId] because the listener asked
     * it — the player menu's "Upgrade quality", see
     * [PlaybackService.upgradeQualityNow][com.music.bitchord.playback.PlaybackService].
     *
     * Both sets this clears hold a *no*: asked and answered, or broke on its
     * last swap. Each is the right answer for the automatic path, which has no
     * way to know anything has changed and would otherwise never look at this
     * track again for the rest of the session. Neither survives being
     * contradicted by the listener.
     *
     * Nothing else is disturbed: a lookup already in flight for this track is
     * the answer being waited for, not a stale one, and the item it was started
     * against is the item still playing.
     */
    fun askByHand(mediaId: String) {
        handAsked += mediaId
        asked -= mediaId
        refused -= mediaId
        // Including a settled Stage 3: asking by hand on a 16-bit
        // track is asking for the 24-bit check again.
        resetStage3(mediaId)
        // The listener asking overrides every automatic verdict,
        // including an exhausted retry budget.
        clearRetryState(mediaId)
        stage2StartedAtMs[mediaId] = System.currentTimeMillis()
        NerdStats.restartLosslessRaceClock(mediaId)
        // A completed-but-empty in-flight lookup must not answer the
        // manual retry: drop it so the second look searches afresh.
        pending[mediaId]?.let { waiting ->
            if (waiting.inFlight?.isCompleted == true) {
                pending[mediaId] = waiting.copy(inFlight = null)
            }
        }
    }

    /**
     * Abandons the second look for every track at once, because the player all
     * of it was about is gone.
     *
     * Everything in this file is scoped to the *process*, and the player it
     * describes is scoped to [PlaybackService][PlaybackService]. Those are not
     * the same lifetime: closing the app destroys the service — by
     * `onTaskRemoved`, or by the session simply being stopped — and Android
     * routinely keeps the process to stand a new one up in. So a second service
     * inherits the first one's verdicts, and the one verdict that matters is
     * [asked].
     *
     * That is the whole of "it never comes back to lossless again". Measured on
     * one track, with the process surviving throughout — a single log buffer
     * holds both halves:
     *
     * ```
     *   15:12:06  auditioning upgraded AdEKgwUqPKI … (FLAC)
     *   15:12:11  upgraded to FLAC at 4759ms       ← and so: asked += AdEKgwUqPKI
     *   ——— app closed, service destroyed, process kept ———
     *   15:13:38  AdEKgwUqPKI <- audio/opus 48.0kHz
     *             (no second look, no search, nothing)
     * ```
     *
     * Selecting the same track in the next service can still play the lossy
     * copy straight from the base cache, with no resolve at all. What is
     * supposed to happen next is [adoptUnresolved], which exists for precisely
     * that track and says so. It never ran: [couldStillUpgrade] found the id in
     * [asked], put there by last session's *successful* upgrade, and refused.
     *
     * So the sets that are meant to outlive a queue movement are given the one
     * boundary they were missing. Clearing them when a new service starts makes
     * a warm restart behave like a cold one — see [PlaybackService.onCreate].
     *
     * [StreamChoice] is deliberately *not* reset alongside this. It records
     * which source is filling each on-disk cache entry, those entries outlive
     * the process, and letting a fresh resolve pick a different source for a
     * half-filled one is the corruption it was written to prevent.
     */
    fun forgetLastSession() {
        // Via [forget] rather than by clearing the maps, so a track still being
        // auditioned or still holding a live lookup is torn down properly — and
        // so the badge for it goes out with it.
        (pending.keys + followUps.keys + forced.keys + shelved.keys + auditioning).forEach(::forget)
        asked.clear()
        refused.clear()
        gateSettled.clear()
        searchAttempts.clear()
        retryAtMs.clear()
        stage2StartedAtMs.clear()
        pickerRearmedUrls.clear()
        auditionCacheUrls.clear()
        awaitingAudition.clear()
        stage3StartedAtMs.clear()
        stage3Running.clear()
        stage3Settled.clear()
        stage3CacheRearmable.clear()
        stage3DisplacedForced.clear()
        stage3DisplacedNone.clear()
        forcedAliases.clear()
        forcedAliasOwners.clear()
        NerdStats.clearLosslessUpgradeStatus()
    }

    // ── Handing the stream to the player ────────────────────────────────────

    /**
     * Parks [stream] for [mediaId], to be picked up when
     * the item is reopened. [aliasId] is the URI-derived
     * id [forcedStream] will look up (`v` or source
     * track key) when it differs from [mediaId].
     */
    fun force(
        mediaId: String,
        stream: SourceStream,
        aliasId: String? = null,
    ) {
        parkForced(mediaId, stream, aliasId)
    }

    /**
     * Re-arms the lossless pass only after the lossy stream has actually
     * swapped in. A failed audition must leave the original search as the last
     * word rather than triggering a second interruption attempt.
     */
    fun continueAfterLossySwap(mediaId: String): Boolean {
        val next = followUps.remove(mediaId) ?: return false
        pending[mediaId] = next
        asked -= mediaId
        // The lossless pass after a lossy improvement is a new
        // question with its own retry budget.
        clearRetryState(mediaId)
        NerdStats.onLosslessRaceStart(mediaId)
        return true
    }

    /**
     * The upgraded stream for a request carrying the [MARKER], or null.
     *
     * Read rather than consumed: ExoPlayer reopens a source more than once
     * over a track's life — a seek past the buffer, a resumed playback, a
     * cache miss — and each of those has to arrive at the same bytes.
     */
    fun forcedStream(uri: Uri): SourceStream? {
        if (uri.getQueryParameter(MARKER)?.startsWith(UPGRADED) != true) return null
        // Watch URIs key on `v`; source-backed URIs have no `v`
        // and key on their source track key — see [upgradeMediaId].
        return upgradeMediaId(
            videoId = uri.getQueryParameter("v"),
            sourceConfigId = uri.getQueryParameter("s"),
            sourceTrackId = uri.getQueryParameter("t"),
        )?.let(forced::get)
    }

    /** The same URI, marked so Media3 rebuilds it and each upgrade gets its own cache entry. */
    fun upgradedUri(uri: String): String {
        // This marker is always appended by this method, so retaining the URI
        // as text avoids reparsing an otherwise opaque custom URI and keeps
        // the generation logic usable in plain JVM tests.
        val markerStart = "&$MARKER="
        val previous = uri.substringAfter(markerStart, missingDelimiterValue = "")
            .substringBefore('&')
            .ifBlank { null }
            // The rendition a revert installed is not a generation of upgrade
            // to count from — it is the thing being upgraded away from. Read as
            // one, the first swap after a revert came out as `hifi-2`, which
            // [PlaybackService.swapPointFor] refuses outright, so the lossless
            // pass that normally follows a lossy improvement could never run.
            ?.takeUnless { it == ORIGINAL }
        val previousGeneration = previous
            ?.removePrefix("$UPGRADED-")
            ?.toIntOrNull()
            ?: 1
        val tag = if (previous == null) UPGRADED else "$UPGRADED-${previousGeneration + 1}"
        // Upgrade markers are appended by this method and are always the final
        // parameter. Replacing rather than duplicating it matters: Android
        // returns the first duplicate, which would send the second stream back
        // into the first upgrade's cache entry.
        return uri.substringBefore(markerStart)
            // The one parameter that has to be dropped rather than carried
            // over. A reverted item says "this exact YouTube rendition,
            // immediately", and the resolving data source honours that before
            // it ever looks for a forced stream — so an upgrade built on top of
            // one would cut the audio and be handed back the very copy it was
            // replacing. It is gone from the item because the listener asked
            // for it to be; see [askByHand].
            .replace("&$DIRECT_YOUTUBE_PARAMETER=1", "") + "$markerStart$tag"
    }

    /**
     * The suffix that keeps an upgraded track's bytes off the copy it
     * replaced — see [AudioCache]'s key factory for why sharing one entry
     * between two renditions corrupts both.
     */
    fun cacheTag(uri: Uri): String? = uri.getQueryParameter(MARKER)
}
