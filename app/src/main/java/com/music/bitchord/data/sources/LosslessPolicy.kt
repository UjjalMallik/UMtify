package com.music.bitchord.data.sources

import com.music.bitchord.data.settings.AudioQuality
import java.util.Locale

/**
 * The pure decisions behind lossless streaming, kept apart from the
 * network walks in [SourceResolver] so they can be unit-tested without
 * standing up sources, extensions or a player:
 *
 *  - **Network gating** — lossless work runs only when the active
 *    connection's ceiling is Lossless *and* the Lossless streaming
 *    switch is on. On mobile data capped at High (or any non-lossless
 *    tier) every lossless extension/addon/mirror is bypassed and only
 *    the lossy sources (JioSaavn / YouTube Music) may serve.
 *  - **Candidate selection** — among healthy, playable candidates from
 *    enabled sources, the preferred tier wins (24-bit Hi-Res when
 *    Hi-Res Lossless is selected, else 16-bit FLAC), then source order.
 *  - **Bounded waiting** — a ready 16-bit FLAC is not held hostage by a
 *    slow Hi-Res answer forever: it gets a short grace window inside
 *    the overall ~10–12s upgrade budget, then it plays.
 *  - **Playability probes** — only a definitive 404/410 or a lossy
 *    content-type rejects a candidate so the next enabled source is
 *    tried. A 401/403 on the probe is inconclusive, not a rejection:
 *    several FLAC CDNs (Deezer/Qobuz style signed URLs) refuse a
 *    bare range probe yet serve the real player, which sends the
 *    provider's headers — the audition before the swap is the
 *    authoritative proof, and rejecting on the probe is how a track
 *    with working FLAC in the download sheet stayed on AAC.
 */
object LosslessPolicy {

    /**
     * Floor for the background lossless search, whatever the
     * setting says. 18s (user decision 2026-12-26: give the slow
     * leg its real 15-20s): providers race in parallel lanes and
     * the NetEase/GDStudio lane alone needs search ~2.5s plus an
     * 11.3-12.6s URL request plus probe. Fast answers still
     * settle in the usual grace; only a track with no fast
     * lossless spends the full window, lossy playing meanwhile.
     * Stage 2's total cap still bounds search + audition.
     */
    const val MIN_UPGRADE_BUDGET_MS = 18_000L

    /**
     * Hard cap on the whole Stage 2 upgrade — search, retries,
     * probes, auditions and swap together. The phases used to stack
     * (search budget + 25s audition x 3 candidates + 15s slack, then
     * backed-off retries re-lighting the badge), which is how
     * "Upgrading quality" was still on screen at 0:29 over JioSaavn
     * AAC with the FLAC sitting in the download sheet. Seventy-five
     * seconds from the badge lighting, the question is settled one
     * way or the other: swapped, or back to "High quality" with the
     * exact reason in Audio Pipeline — the listener allows a
     * 10-30s load window per candidate, so a slow-lane FLAC still
     * gets its audition inside the same cap; badge prune reads
     * this same constant, so the badge can never outlive the job.
     */
    const val STAGE2_TOTAL_BUDGET_MS = 75_000L

    /**
     * Per-candidate audition cap. A lossless file is allowed to
     * load while lossy plays: 6s demanded 12s of FLAC buffered
     * (plus a 1MB header) inside 6s, so a healthy but ordinary
     * Wi-Fi link timed every candidate out and the picker listed
     * FLAC while lossy kept playing. Thirty seconds is the
     * listener's stated load window, and the Stage 2 cap bounds
     * the sum across candidates.
     */
    const val AUDITION_TIMEOUT_MS = 30_000L

    /**
     * No-progress allowance inside one audition, counted only
     * after the first byte has arrived. The old 3s detector ran
     * from audition start, so a slow time-to-first-byte, a
     * throttled CDN or bursty delivery failed every candidate
     * inside a stated 10-30s load window — picker FLAC, stream
     * AAC, on every track. Before the first byte the audition
     * window itself is the bound; after it, ten seconds with no
     * byte/buffer progress is a dead candidate and fall-through
     * to the next ranked candidate is worth more than waiting.
     */
    const val AUDITION_STALL_MS = 10_000L

    /**
     * Whether an audition has stalled: bytes started arriving
     * ([firstByteAtMs] set) and then neither bytes nor buffered
     * position moved for [AUDITION_STALL_MS]. Progress of either
     * kind moves [lastProgressAtMs], so a bursty link that keeps
     * delivering inside the window is never stalled out.
     */
    fun auditionStalled(
        firstByteAtMs: Long?,
        lastProgressAtMs: Long,
        nowMs: Long,
    ): Boolean =
        firstByteAtMs != null && nowMs - lastProgressAtMs >= AUDITION_STALL_MS

    /** No byte at all within this long is a dead candidate, not patience. */
    const val AUDITION_NO_FIRST_BYTE_MS = 8_000L

    fun auditionNoFirstByte(
        firstByteAtMs: Long?,
        startedAtMs: Long,
        nowMs: Long,
        sliceMs: Long,
    ): Boolean = firstByteAtMs == null &&
        nowMs - startedAtMs >= minOf(AUDITION_NO_FIRST_BYTE_MS, sliceMs)

    /**
     * One candidate's slice of the remaining cap, reserving 10s for
     * each untried candidate behind it so a silent first candidate
     * cannot eat Deezer's window (Cheques upgrading at 0:43).
     */
    fun auditionSliceMs(
        remainingMs: Long,
        candidatesRemaining: Int,
        maxAuditionMs: Long = AUDITION_TIMEOUT_MS,
    ): Long {
        val remaining = remainingMs.coerceAtLeast(1L)
        val count = candidatesRemaining.coerceAtLeast(1)
        if (count == 1) return minOf(maxAuditionMs, remaining)
        val reserve = 10_000L * (count - 1)
        val equalSplit = remaining / count
        return minOf(maxAuditionMs, maxOf(equalSplit, remaining - reserve))
            .coerceAtLeast(1L)
    }

    /**
     * Decoder measurement for the current item outranks a stale
     * StreamChoice claim: claimed FLAC + measured AAC is lossy
     * playing, and gating re-arm on the claim stranded cached
     * FLAC forever. Unknown measured codec keeps the claim.
     */
    fun effectivePlayingFormat(
        claimed: StreamFormat?,
        measured: StreamFormat?,
        measuredIsCurrent: Boolean,
    ): StreamFormat? {
        if (!measuredIsCurrent || claimed == null || measured == null) {
            return stage3PlayingFormat(claimed, measured)
        }
        val claimedLossless = claimed.isLossless
        val measuredLossless = measured.isLossless
        return if (claimedLossless != null && measuredLossless != null &&
            claimedLossless != measuredLossless
        ) measured else stage3PlayingFormat(claimed, measured)
    }

    /**
     * Cap on the header warm that precedes an audition. The warm
     * runs *outside* the audition window — it used to spend from
     * the same allowance, so a slow 256KB header fetch ate the
     * load window the candidate itself was promised — and it is
     * non-fatal: a warm that times out simply hands over to the
     * audition, which opens the same entry and proves the stream
     * on its own bytes. Bounded well under the audition window
     * so it can never hold the badge hostage either.
     */
    const val HEADER_WARM_TIMEOUT_MS = 4_000L

    /** The header-warm cap for an audition of [auditionTimeoutMs]. */
    fun headerWarmTimeoutMs(auditionTimeoutMs: Long): Long =
        minOf(HEADER_WARM_TIMEOUT_MS, auditionTimeoutMs / 4)
            .coerceAtLeast(1L)

    /**
     * The audition window that fits [remainingMs] of Stage 2/3
     * cap *including* its header warm: warm cap plus audition
     * never exceeds the cap, so the job deadline cannot cancel
     * the audition tail the warm supposedly stopped eating.
     * With cap to spare the candidate still gets the full
     * [maxAuditionMs] window.
     */
    fun auditionTimeoutWithinCap(
        remainingMs: Long,
        maxAuditionMs: Long = AUDITION_TIMEOUT_MS,
    ): Long = minOf(
        maxAuditionMs,
        maxOf(remainingMs - HEADER_WARM_TIMEOUT_MS, remainingMs * 4 / 5),
    ).coerceAtLeast(1L)

    /**
     * How long a candidate may wait for the previous audition's
     * cache lock to settle before its discard is declared locked:
     * long enough for an asynchronous source release (the old
     * 3x150ms gave up inside half a second), short enough that a
     * genuinely held entry cannot eat the candidate's slice.
     */
    fun discardSettleBudgetMs(sliceMs: Long): Long =
        minOf(2_000L, maxOf(450L, sliceMs / 10L))

    /**
     * Audition proof time reserved inside a range-ignoring
     * candidate's slice. The contiguous fill is the load; the
     * audition still has to open the decoder and prove duration,
     * mime and depth from cache, so the fill may never spend the
     * whole slice and leave the proof to a second slice.
     */
    fun rangeIgnoringAuditionReserveMs(sliceMs: Long): Long =
        minOf(5_000L, maxOf(1_000L, sliceMs / 3L))
            .coerceAtMost(sliceMs.coerceAtLeast(1L))

    /**
     * Contiguous-fill cap for a range-ignoring server, inside the
     * same slice as the audition: warm plus audition is one slice,
     * never two. [alreadySpentMs] is discard-settle time already
     * spent from the slice. Zero means no fill fits any more; the
     * caller skips the warm and spends what is left auditioning
     * whatever prefix is already on disk.
     */
    fun rangeIgnoringWarmTimeoutMs(
        sliceMs: Long,
        alreadySpentMs: Long = 0L,
    ): Long = (sliceMs - alreadySpentMs.coerceAtLeast(0L) -
        rangeIgnoringAuditionReserveMs(sliceMs)).coerceAtLeast(0L)

    /**
     * Audition time left after discard-settle plus warm spent
     * [spentMs]. A range-ignoring fill spends from the slice
     * itself, so the remainder is what is left of it. An ordinary
     * header warm spends from the reserve
     * [auditionTimeoutWithinCap] already held back, and only the
     * excess over that reserve (a slow discard, a writer that took
     * a read-checkpoint to stop) comes out of the audition window
     * -- the total still fits the cap the slice was cut from.
     */
    fun auditionLeftAfterWarmMs(
        sliceMs: Long,
        spentMs: Long,
        rangeIgnoring: Boolean,
    ): Long {
        val spent = spentMs.coerceAtLeast(0L)
        val left = if (rangeIgnoring) {
            sliceMs - spent
        } else {
            sliceMs - maxOf(0L, spent - HEADER_WARM_TIMEOUT_MS)
        }
        return left.coerceAtLeast(1L)
    }

    /**
     * Whether a timed-out contiguous fill can still reach the
     * swap point inside the audition time left, at the delivery
     * rate the fill itself just measured. The audition seek on a
     * range-ignoring server downloads-and-discards every uncached
     * byte before the swap point, so a fill that cannot reach it
     * in the time left means the seek cannot either: fail with
     * that exact reason and fall through, instead of burning the
     * reserve skipping bytes. A fill already past the swap point
     * (counted, not re-proved) always proceeds.
     */
    fun rangeIgnoringFillCanReachSwap(
        prefixBytes: Long,
        swapBytes: Long,
        fillElapsedMs: Long,
        auditionLeftMs: Long,
    ): Boolean {
        if (swapBytes <= 0L || prefixBytes >= swapBytes) return true
        if (prefixBytes <= 0L || fillElapsedMs <= 0L) return false
        // Projected milliseconds to deliver the missing bytes at
        // the measured fill rate, without floating point.
        val missing = swapBytes - prefixBytes
        val projectedMs = missing * fillElapsedMs / prefixBytes
        return projectedMs <= auditionLeftMs
    }

    /**
     * An audition whose bytes keep arriving while its buffered
     * position never moves, far past what the buffered advance
     * explains, is a server ignoring Range: the player is
     * downloading-and-discarding the megabytes before the swap
     * point and byte progress alone kept resetting the stall
     * clock, so the whole slice burned with nothing buffered.
     * [kbps] is the candidate's effective rate, or
     * [Int.MAX_VALUE] when unstated, in which case only a large
     * absolute excess counts. The header allowance covers the
     * container parse before the seek.
     */
    fun auditionSkipBurnSuspected(
        bytesLoaded: Long,
        bufferedToMs: Long,
        swapPointMs: Long,
        kbps: Int,
        firstByteAtMs: Long?,
        lastBufferedProgressAtMs: Long,
        nowMs: Long,
    ): Boolean {
        if (firstByteAtMs == null) return false
        if (nowMs - lastBufferedProgressAtMs < AUDITION_STALL_MS) {
            return false
        }
        if (bufferedToMs > swapPointMs + 2_000L) return false
        val bufferedAdvanceMs =
            (bufferedToMs - swapPointMs).coerceAtLeast(0L)
        val explainedBytes = 1024L * 1024L + if (kbps == Int.MAX_VALUE) {
            3L * 1024L * 1024L
        } else {
            kbps.toLong() * bufferedAdvanceMs / 8L
        }
        return bytesLoaded > explainedBytes + 2L * 1024L * 1024L
    }

    /** Per-candidate probe cap, inside the search deadline. */
    const val PROBE_TIMEOUT_MS = 2_000L

    /** Milliseconds of the Stage 2 cap left, floored at zero. */
    fun stage2RemainingMs(startedAtMs: Long, nowMs: Long): Long =
        (startedAtMs + STAGE2_TOTAL_BUDGET_MS - nowMs).coerceAtLeast(0L)

    /**
     * Whether an audition has loaded enough to swap. Decoder
     * readiness, duration, mime and depth are checked by the
     * caller; this is only the load proof. It must not demand
     * 8-12s of FLAC plus a megabyte inside the window: on an
     * ordinary link every candidate then timed out or failed
     * throughput while the picker listed FLAC and lossy kept
     * playing (device, Natural at 1:11). Two seconds ahead of
     * the live position, or four seconds loaded from the swap
     * point, with real bytes delivered, is enough — the player
     * keeps loading after the swap, and a slow link rebuffers
     * on lossless rather than never leaving lossy, which is
     * the listener's stated choice (10-30s upgrade window).
     */
    fun auditionReady(
        bufferedToMs: Long,
        swapPointMs: Long,
        livePositionMs: Long,
        bytesLoaded: Long,
    ): Boolean =
        bytesLoaded >= 256L * 1024L &&
            (bufferedToMs >= livePositionMs + 2_000L ||
                bufferedToMs >= swapPointMs + 4_000L)

    // ── Stage 3: 16-bit → 24-bit Hi-Res ─────────────────────────────
    //
    // Stage 2 deliberately settles on a ready 16-bit FLAC after a
    // short grace rather than holding playback hostage to a slow
    // Hi-Res answer — which is how a track can be playing
    // `FLAC · 16-bit · Qobuz` while the format picker lists a
    // 24-bit Hi-Res copy of the same recording. Stage 3 is the
    // second, silent look that closes that gap: it starts only
    // once 16-bit lossless is already audible, never lights the
    // "Upgrading quality" badge (the badge stays "Lossless" until
    // 24-bit actually swaps in), and spends from its own bounded
    // window so a heavy Hi-Res file can neither delay the fast
    // 16-bit start nor rebuffer the track it was meant to improve.

    /**
     * Hard cap on the whole Stage 3 check — candidate search,
     * probe, audition and swap together — measured from when the
     * 16-bit stream it would replace started playing (or, for a
     * Stage 2 swap, from the swap landing). A candidate found late
     * gets only what is left; past the cap the track simply stays
     * 16-bit, with the reason in Audio Pipeline.
     *
     * 30s, of which the search may spend 21s: the hunt runs across
     * every enabled addon/extension/module while 16-bit plays, and
     * the old 11s search slice abandoned slower 24-bit providers
     * (a second extension hook behind a busy JS thread, a custom
     * addon walking its catalogue) before they could answer. The
     * badge never lights for this check, so the longer window costs
     * the listener nothing.
     */
    const val STAGE3_TOTAL_BUDGET_MS = 45_000L

    /** Per-candidate probe/audition cap inside Stage 3. */
    const val STAGE3_AUDITION_TIMEOUT_MS = 15_000L

    /** Milliseconds of the Stage 3 cap left, floored at zero. */
    fun stage3RemainingMs(startedAtMs: Long, nowMs: Long): Long =
        (startedAtMs + STAGE3_TOTAL_BUDGET_MS - nowMs).coerceAtLeast(0L)

    /**
     * How much of the Stage 3 window the candidate search may
     * spend: everything except a full audition allowance and a
     * second of swap slack, so a 24-bit candidate found at the
     * search deadline still gets proved rather than dying
     * mid-audition. Zero (or less) means no search fits any more.
     */
    fun stage3SearchBudgetMs(remainingMs: Long): Long =
        (remainingMs - STAGE3_AUDITION_TIMEOUT_MS - 1_000L).coerceAtLeast(0L)

    /**
     * Whether [format] is the 16-bit lossless tier Stage 3 upgrades from.
     * A stated 16-bit depth counts at any sample rate (16-bit/96kHz is
     * still not 24-bit Hi-Res and must not settle permanently under a
     * Hi-Res preference); an unstated depth counts only at CD-family
     * rates, where the file cannot be a Hi-Res master in disguise.
     */
    fun is16BitLossless(format: StreamFormat?): Boolean {
        if (format == null || format.isLossless != true || format.isDolbyAtmos) return false
        val depth = format.bitDepth
        return if (depth != null) {
            depth <= 16
        } else {
            (format.sampleRateHz ?: 44_100) <= 48_000
        }
    }

    /**
     * Whether [format] is a genuine 24-bit Hi-Res candidate.
     * Stricter than [isHiRes]: a stated bit depth past 16 is
     * required, because Stage 3's whole promise is the
     * `FLAC · 24-bit` pill and the Hi-Res Lossless badge — a
     * 16-bit/96kHz stream, or one whose depth nobody stated, does
     * not earn either by sample rate alone.
     */
    fun is24BitHiRes(format: StreamFormat?): Boolean =
        format != null && format.isLossless == true && !format.isDolbyAtmos &&
            (format.bitDepth ?: 0) > 16

    /**
     * Whether a Stage 3 check may run at all right now.
     *
     * Every Stage 2 gate, plus two of its own:
     *  - **Unmetered only.** A 24-bit file is routinely 50–125 MB;
     *    on metered/mobile data that spend is never made silently,
     *    even when the mobile ceiling is Lossless and 16-bit is
     *    already playing. [metered] must be a definite `false` —
     *    `null` (no active network / unknown) is not permission.
     *  - **Hi-Res must be what was asked for.** With the lossless
     *    tier set to plain Lossless (16-bit), Stage 3 would be
     *    upgrading past the listener's own setting.
     *
     * And [playing] must actually be the 16-bit tier: already
     * 24-bit, Atmos, lossy and unknown formats have nothing to
     * upgrade from.
     */
    fun stage3Allowed(
        effectiveQuality: AudioQuality,
        losslessStreamingEnabled: Boolean,
        metered: Boolean?,
        prefersHiRes: Boolean,
        playing: StreamFormat?,
    ): Boolean =
        losslessAllowed(effectiveQuality, losslessStreamingEnabled) &&
            metered == false &&
            prefersHiRes &&
            is16BitLossless(playing)

    /**
     * The exact reason [stage3Allowed] is false, or null
     * when it is true — every predicate term named, in
     * predicate order. The call-site reason used to cover
     * only gate-closed/metered and returned null for the
     * rest (tier not Hi-Res, playing not 16-bit, metered
     * unknown mislabelled as metered), leaving a stale
     * status line as the only trace.
     */
    fun stage3GateReason(
        effectiveQuality: AudioQuality,
        losslessStreamingEnabled: Boolean,
        metered: Boolean?,
        prefersHiRes: Boolean,
        playing: StreamFormat?,
        losslessGateReason: String? = null,
    ): String? = when {
        !losslessAllowed(effectiveQuality, losslessStreamingEnabled) ->
            "Hi-Res check: staying on 16-bit Lossless (" +
                (losslessGateReason
                    ?.removePrefix("Fallback reason: ")
                    ?: "lossless gate closed") + ")"
        metered == true ->
            "Hi-Res check: staying on 16-bit Lossless " +
                "(network metered; Hi-Res is unmetered only)"
        metered == null ->
            "Hi-Res check: staying on 16-bit Lossless " +
                "(network metered state unknown; Hi-Res needs " +
                "a definite unmetered connection)"
        !prefersHiRes ->
            "Hi-Res check: staying on 16-bit Lossless " +
                "(Lossless 16-bit tier selected, not Hi-Res)"
        !is16BitLossless(playing) ->
            "Hi-Res check: not running (playing stream is " +
                "not 16-bit lossless)"
        else -> null
    }

    /**
     * Whether a candidate whose decoder has not reported a
     * duration may still prove itself from its measured /
     * stated duration: the stated runtime must agree with
     * the playing runtime inside the listener's slack (or
     * the playing runtime is itself unknown and the
     * candidate states one). Waiting the whole audition
     * window for a duration some containers never report
     * timed out healthy FLAC whose length was already
     * known from the catalogue/probe.
     */
    fun auditionDurationRescued(
        decoderDurationMs: Long,
        previousDurationMs: Long,
        candidateDurationSec: Int?,
        slackMs: Long,
    ): Boolean {
        if (decoderDurationMs > 0) return true
        val candidateMs = candidateDurationSec
            ?.takeIf { it > 0 }?.times(1_000L) ?: return false
        if (previousDurationMs <= 0) return true
        return kotlin.math.abs(candidateMs - previousDurationMs) <=
            slackMs
    }

    /**
     * Late-arriving candidates that may still join an
     * audition list: cached lossless rows whose URL was
     * not already tried, one per URL. A provider that
     * answered after selection settled (slow Deezer lane)
     * lands in the shared cache via background drain;
     * without this join its FLAC never reached the
     * audition list the settled shortlist produced.
     */
    fun lateJoinCandidates(
        cached: List<SourceStream>,
        triedUrls: Set<String>,
    ): List<SourceStream> = cached
        .filter { it.url.isNotBlank() && it.url !in triedUrls }
        .distinctBy { it.url }

    /**
     * Whether an audition/search failure reason names an
     * HTTP refusal a fresh resolution can cure (expired or
     * single-use signed URL, rate limit): 401/403/410/429.
     * Such a failure must not tombstone the URL for five
     * minutes nor leave the cached positive serving the
     * same dead URL — the next ask re-resolves once.
     */
    fun isHttpRefusalReason(reason: String?): Boolean {
        val text = reason?.lowercase(java.util.Locale.ROOT)
            ?: return false
        return listOf("401", "403", "410", "429").any { code ->
            Regex("""\b$code\b""").containsMatchIn(text)
        } || "too many" in text || "rate limit" in text
    }

    /**
     * The audition failure reason for a player error, with the
     * HTTP status preserved when the cause chain carried one.
     * The status used to be discarded, leaving only
     * `ERROR_CODE_IO_BAD_HTTP_STATUS`, which
     * [isHttpRefusalReason] can never match — so a dead signed
     * URL (401/403/410/429) was tombstoned for five minutes
     * instead of re-resolved fresh.
     */
    fun auditionErrorReason(
        errorCodeName: String,
        formatSummary: String,
        httpStatus: Int?,
    ): String = "$errorCodeName opening $formatSummary" +
        (httpStatus?.let { " (HTTP $it)" } ?: "")

    /**
     * Whether the pre-audition header warm earns its signed-URL
     * open. Already-filled renditions need none (the bytes are
     * cached), and at position zero the audition itself loads
     * contiguously from byte zero, so warming the same opening
     * first is a duplicate open of a possibly single-use URL.
     * Past zero the audition seeks away after parsing the
     * header, so the warm is what leaves the opening cached
     * for the swap player.
     */
    fun headerWarmNeeded(
        positionMs: Long,
        renditionAlreadyFilled: Boolean,
    ): Boolean = !renditionAlreadyFilled && positionMs > 0L

    /**
     * Depth/rate rejection for an auditioned candidate, or null
     * to let it swap. Judged from the file — FLAC STREAMINFO
     * when the decoder exposed it, else the stated format —
     * never from the PCM carrier the audition renderer settled
     * on. The carrier is the renderer's output choice, not the
     * file: a stock audition player reports a 16-bit carrier
     * for a genuine 24-bit FLAC (every claimed-24 candidate was
     * rejected "decoder was handed 16-bit", so Stage 3 could
     * never swap), and a float-reporting decoder reports a
     * 32-bit carrier for a plain 16-bit FLAC (rejected under
     * the plain Lossless tier). [pcmCarrierBitDepth] is taken
     * only so callers/tests state it explicitly; it decides
     * nothing. Mime and duration proofs stay with the caller.
     *
     * Plain Lossless refuses a file that is actually past
     * 16-bit/48kHz (STREAMINFO overruling a 16-bit claim
     * included). A claimed-24 candidate is refused only when
     * STREAMINFO positively says the file is 16-bit or less;
     * with no STREAMINFO the stated depth, lossless mime and
     * duration are the proof, as they are for the picker.
     */
    fun auditionDepthRejection(
        claimed: StreamFormat,
        prefersHiRes: Boolean,
        streamInfoBitDepth: Int?,
        streamInfoSampleRateHz: Int?,
        decoderSampleRateHz: Int?,
        @Suppress("UNUSED_PARAMETER") pcmCarrierBitDepth: Int?,
    ): String? {
        if (claimed.isLossless != true) return null
        if (!prefersHiRes) {
            val fileDepth = streamInfoBitDepth ?: claimed.bitDepth
            val fileRate = decoderSampleRateHz?.takeIf { it > 0 }
                ?: streamInfoSampleRateHz?.takeIf { it > 0 }
                ?: claimed.sampleRateHz
            if ((fileDepth ?: 16) > 16 || (fileRate ?: 44_100) > 48_000) {
                return "actual ${fileDepth ?: "?"}-bit/${fileRate ?: "?"}Hz refused " +
                    "under Lossless (16-bit) tier"
            }
            return null
        }
        if (is24BitHiRes(claimed) &&
            streamInfoBitDepth != null && streamInfoBitDepth <= 16
        ) {
            return "promised ${claimed.summary}, file STREAMINFO is " +
                "$streamInfoBitDepth-bit"
        }
        return null
    }

    /**
     * The bitrate a Hi-Res candidate needs sustained, in kbps:
     * its stated rate when it has one, else an estimate from the
     * PCM rate at a typical FLAC compression ratio (~0.7 — a
     * 24-bit/48kHz stream's 2304 kbps PCM lands at ~1613 kbps,
     * against the 1619 kbps the picker measures for exactly that
     * shape). Null when neither can be stated, in which case the
     * buffer-growth half of [stage3ThroughputOk] decides alone.
     */
    fun stage3RequiredKbps(format: StreamFormat): Int? {
        val stated = format.kbps?.takeIf { it > 0 }
        val depth = format.bitDepth
        val rate = format.sampleRateHz
        // Some catalogues state the PCM rate (2117 kbps for 24/44.1)
        // rather than the compressed FLAC rate (~1690); requiring
        // headroom over the PCM figure falsely rejects healthy Wi-Fi.
        // FLAC above 0.85x PCM is vanishingly rare, so cap the stated
        // rate there when depth/rate are known.
        val pcmCap = if (depth != null && rate != null) {
            (depth.toLong() * rate * 2L * 85L / 100_000L).toInt().takeIf { it > 0 }
        } else {
            null
        }
        if (stated != null) return if (pcmCap != null) minOf(stated, pcmCap) else stated
        if (depth == null || rate == null) return null
        return (depth.toLong() * rate * 2L * 7L / 10_000L).toInt().takeIf { it > 0 }
    }

    /**
     * Headroom over realtime a Stage 3 audition must sustain.
     *
     * 1.20x, not the original 1.5x (nor the interim 1.25x): the
     * long-run stall condition is >=1.0x, the swap lands with
     * several seconds already buffered ahead, buffer rebuilds at
     * 0.20s/s at this rate, and the audition rate understates the
     * post-swap rate because the playing 16-bit stream stops
     * competing for the link. At 1.5x a 1690 kbps Hi-Res file
     * needed 2535 kbps sustained over a short, startup-dominated
     * window, so healthy Wi-Fi was falsely rejected and playback
     * settled on 16-bit. Exactly realtime and trickle links still
     * fail; a healthy 1841 kbps stream delivered at ~2.3 Mbps
     * after its initial dip passes.
     */
    const val STAGE3_THROUGHPUT_HEADROOM = 1.20

    /**
     * Which format Stage 3 should believe is playing: the claim,
     * unless the decoder measured 16-bit under a 24-bit claim —
     * that track is audibly 16-bit whatever the catalogue said,
     * and believing the claim silently disabled the hunt for it.
     * A 16-bit claim is believed even over a stale 24-bit
     * measurement (measurements are keyed by track and can
     * predate this play).
     */
    fun stage3PlayingFormat(
        claimed: StreamFormat?,
        measured: StreamFormat?,
    ): StreamFormat? =
        if (is24BitHiRes(claimed) && is16BitLossless(measured)) measured
        else claimed ?: measured

    /**
     * Whether a candidate's format can be the stream the decoder
     * is measuring — the stats pill's consistency rule. Codec,
     * bitrate and source must all describe the same active
     * candidate: a FLAC candidate's source name ("Qobuz") over a
     * measured AAC stream is a stale pairing, however the maps
     * behind it got that way. Unknown on either side is not a
     * mismatch.
     */
    fun formatMatchesMeasured(
        candidate: StreamFormat?,
        measuredCodec: String?,
        measuredLossless: Boolean?,
    ): Boolean {
        if (candidate == null) return true
        val candidateLossless = candidate.isLossless
        if (candidateLossless != null && measuredLossless != null &&
            candidateLossless != measuredLossless
        ) {
            return false
        }
        val claimedCodec = candidate.normalizedCodec ?: return true
        val measured = measuredCodec?.trim()?.lowercase(Locale.ROOT)
            ?.substringAfterLast('/')?.removePrefix("x-")
            ?.ifBlank { null } ?: return true
        // One family table for the whole app (SourceLabels): the local
        // copy missed mp4/m4a-as-AAC and wav-as-PCM, so a JioSaavn
        // candidate stating "mp4" never matched the AAC the decoder
        // measured and its source name blanked to Unknown.
        if (claimedCodec in setOf("lossless", "hi-res", "hires")) {
            return measuredLossless == true ||
                SourceLabels.codecFamily(measured) in
                setOf("flac", "alac", "wav", "aiff", "pcm")
        }
        return SourceLabels.codecFamily(claimedCodec) ==
            SourceLabels.codecFamily(measured)
    }

    /** One ordered pill source candidate: name, its claimed format, identity flag, its URL. */
    data class SourceCandidate(
        val name: String?,
        val format: StreamFormat? = null,
        val identity: Boolean = false,
        val url: String? = null,
    )

    private val FORMAT_WORD_SOURCES = setOf(
        "hi-res flac", "lossless flac", "high quality", "upgrade",
        "source", "lossless", "hi-res", "flac",
    )

    /**
     * First pill candidate that passes the codec gate and name
     * sanitization, in order. Identity candidates (local file,
     * source config, watch id, googlevideo host) always pass. A
     * claimed candidate passes only when it positively states a
     * codec matching the decoder (or nothing is measured yet);
     * a stale FLAC claim over measured Opus falls through to the
     * next candidate instead of blanking the pill to Unknown.
     * Format words alone are never a source name.
     */
    fun pickSourceCandidate(
        candidates: List<SourceCandidate>,
        measuredCodec: String?,
        measuredLossless: Boolean?,
    ): SourceCandidate? = candidates.firstOrNull { candidate ->
        val name = candidate.name?.trim().orEmpty()
        if (name.isBlank()) return@firstOrNull false
        if (candidate.identity) return@firstOrNull true
        if (name.lowercase(Locale.ROOT) in FORMAT_WORD_SOURCES) {
            return@firstOrNull false
        }
        if (measuredCodec == null) return@firstOrNull true
        candidate.format?.normalizedCodec != null &&
            formatMatchesMeasured(candidate.format, measuredCodec, measuredLossless)
    }

    enum class SwapProof { PROVED, REVERT, WAITING }

    /**
     * Buffered-ahead cushion a swap/start must hold to prove.
     * Below the load-control start threshold: a stream delivered
     * at exactly realtime pace holds its start cushion forever,
     * so demanding more than the player starts with made proof
     * unreachable and reverted healthy FLAC at the served cap.
     */
    const val SWAP_PROOF_CUSHION_MS = 2_000L

    /**
     * Audible swap cuts that may revert inside one candidate
     * round before the round settles on the stream that was
     * already playing. Pre-cut failures fall through freely;
     * each cut is silence the listener hears, so they are
     * budgeted, not multiplied across every provider.
     */
    const val MAX_AUDIBLE_CUT_REVERTS = 2

    fun cutRevertBudgetExhausted(cutReverts: Int): Boolean =
        cutReverts >= MAX_AUDIBLE_CUT_REVERTS

    /**
     * Whether a decoder-measured depth positively contradicts
     * the plain Lossless tier. [measuredDepth] must be the
     * file's depth (STREAMINFO / integer PCM), never a Float32
     * carrier width: float output says nothing about the bits
     * in the samples, and reading it as 32-bit reverted every
     * genuine 16-bit swap on float-capable sinks.
     */
    fun measuredDepthPastTier(
        measuredDepth: Int?,
        prefersHiRes: Boolean,
    ): Boolean = !prefersHiRes && measuredDepth != null &&
        measuredDepth > 16

    /**
     * Whether a source-backed track's pinned stream is served
     * as-is instead of re-resolving. Continuation opens
     * (position > 0) always keep the pin: re-running the
     * ranked-above race on every cache-gap fetch blocked the
     * loader for seconds mid-track and could splice a second
     * rendition into the same cache entry. A fresh open keeps
     * the pin only while gate/tier/Atmos still allow it.
     */
    fun servePinnedSourceStream(
        positionMs: Long,
        pinLossless: Boolean,
        pinAtmos: Boolean,
        losslessAllowed: Boolean,
        tierAllowed: Boolean,
        atmosAllowed: Boolean,
    ): Boolean {
        if (positionMs > 0L) return true
        if (pinLossless && (!losslessAllowed || !tierAllowed)) {
            return false
        }
        if (pinAtmos && !atmosAllowed) return false
        return true
    }

    /** Playhead advance past the cut a playing swap must show. */
    const val SWAP_PROOF_ADVANCE_MS = 800L

    /** Cushion below which the playhead counts as starving. */
    const val STARVING_CUSHION_MS = 4_000L

    /**
     * Whether background network work (prefetch, drain, hunt,
     * analysis warm) must yield to the playing stream: it is
     * buffering, or playing with under [STARVING_CUSHION_MS]
     * in hand. Competitors stealing the link from a starving
     * playhead is the stutter loop's fuel. Paused playback
     * never starves; near the end there is nothing to protect.
     */
    fun playheadStarving(
        playWhenReady: Boolean,
        stateBuffering: Boolean,
        bufferedMs: Long,
        positionMs: Long,
        durationMs: Long,
    ): Boolean {
        if (!playWhenReady) return false
        if (durationMs > 0 && durationMs - positionMs <= STARVING_CUSHION_MS) {
            return false
        }
        if (stateBuffering) return true
        return bufferedMs - positionMs < STARVING_CUSHION_MS
    }

    /**
     * Rate-aware stall progress: buffered/playhead advance
     * resets the stall clock only when it keeps up with real
     * time (at least half rate over the sample window). A
     * trickle advancing 300ms every few seconds used to reset
     * the clock forever while the listener heard stutter.
     */
    fun stallProgressResets(
        previousBufferedMs: Long,
        bufferedMs: Long,
        previousPositionMs: Long,
        positionMs: Long,
        elapsedMs: Long,
    ): Boolean {
        if (elapsedMs <= 0L) {
            return startProofProgressed(
                previousBufferedMs, bufferedMs,
                previousPositionMs, positionMs,
            )
        }
        val neededMs = maxOf(250L, elapsedMs / 2L)
        return bufferedMs - previousBufferedMs >= neededMs ||
            positionMs - previousPositionMs >= neededMs
    }

    /**
     * Mid-track stall verdict for a stream already proved:
     * starving cushion plus delivery under half rate over the
     * window means the proved stream has decayed into the
     * stutter loop and the rescue (revert/fallback) owns it.
     */
    fun midTrackStalled(
        playWhenReady: Boolean,
        cushionMs: Long,
        bufferedAdvanceMs: Long,
        positionAdvanceMs: Long,
        windowMs: Long,
    ): Boolean {
        if (!playWhenReady || windowMs < 8_000L) return false
        if (cushionMs >= STARVING_CUSHION_MS) return false
        val halfRateMs = windowMs / 2L
        return bufferedAdvanceMs < halfRateMs &&
            positionAdvanceMs < halfRateMs
    }

    /**
     * Hosts whose unbounded response is paced to playback
     * speed and must be fetched as bounded ranges even when
     * no total length is stated: googlevideo (YouTube) and
     * the JioSaavn CDNs. Other hosts keep passthrough: a
     * range-ignoring addon CDN answering every chunk with
     * the whole file would splice, not stream.
     */
    fun chunkedRangeHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase(Locale.ROOT)
            ?.substringBefore(':')?.takeIf { it.isNotBlank() }
            ?: return false
        fun isHost(domain: String) = h == domain || h.endsWith(".$domain")
        return isHost("googlevideo.com") || isHost("saavncdn.com") ||
            isHost("jiosaavn.com")
    }

    /**
     * Cache-key suffix splitting the substitute bucket by the
     * rendition that fills it (source + codec family), so a
     * JioSaavn AAC prefix can never be spliced with a FLAC or
     * Atmos tail under one shared key. Unknown rendition gets
     * its own bucket, never the shared legacy one.
     */
    fun altCacheSuffix(
        sourceConfigId: String?,
        sourceName: String?,
        codec: String?,
        atmosAllowed: Boolean,
    ): String {
        fun clean(value: String?): String = value.orEmpty()
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(32)
        val source = clean(sourceConfigId).ifBlank { clean(sourceName) }
            .ifBlank { "unknown" }
        val family = clean(SourceLabels.codecFamily(codec) ?: codec)
            .ifBlank { "unknown" }
        return "-$source-$family" + if (atmosAllowed) "" else "-noatmos"
    }

    /**
     * The one Atmos asking gate: listener switch, a decoder
     * that can render it, and the lossless network gate
     * (Atmos rides the lossless sources; a capped tier
     * bypasses them entirely rather than searching them and
     * filtering afterwards).
     */
    fun atmosAskAllowed(
        switchOn: Boolean,
        canDecode: Boolean,
        losslessAllowed: Boolean,
    ): Boolean = switchOn && canDecode && losslessAllowed

    /** Switch + decoder half of [atmosAskAllowed], for serving. */
    fun atmosServeAllowed(switchOn: Boolean, canDecode: Boolean): Boolean =
        switchOn && canDecode

    /**
     * Direct-swap proof verdict. Duration alone never proves a
     * swap (the c07aea9 regression: duration reported, nothing
     * buffered, song stopped). Proved requires READY, duration
     * agreeing with the replaced stream, buffered past the swap
     * point, and position advancing past it (paused playback:
     * READY + buffered suffices). A player error, an early end,
     * or a disagreeing duration reverts at once; anything else
     * waits out the caller's prove window, then reverts.
     */
    fun swapProof(
        playerError: Boolean,
        stateReady: Boolean,
        stateEnded: Boolean,
        durationMs: Long,
        previousDurationMs: Long,
        slackMs: Long,
        bufferedMs: Long,
        positionMs: Long,
        swapPositionMs: Long,
        playWhenReady: Boolean,
        durationMismatchReverts: Boolean = true,
        codecOk: Boolean? = null,
        minCushionMs: Long = SWAP_PROOF_CUSHION_MS,
        minAdvanceMs: Long = SWAP_PROOF_ADVANCE_MS,
    ): SwapProof {
        if (playerError) return SwapProof.REVERT
        // Decoder-measured codec/depth contradicts the claim
        // (lossy mime under a lossless claim, wrong family, or
        // depth past the selected tier): the file that arrived
        // is not the file that was swapped for. Unknown (null)
        // never reverts on suspicion.
        // Only a READY (served) stream's measured codec may
        // revert: before READY the renderer still names the
        // outgoing stream's codec, so a cold FLAC open read as
        // lossy and healthy swaps reverted at the first tick.
        if (codecOk == false && stateReady) return SwapProof.REVERT
        if (stateEnded) {
            val nearEnd = (previousDurationMs > 0 &&
                positionMs >= previousDurationMs - maxOf(slackMs, 2_000L)) ||
                (!durationMismatchReverts && durationMs > 0 &&
                    positionMs >= durationMs - maxOf(slackMs, 2_000L))
            return if (nearEnd) SwapProof.PROVED else SwapProof.REVERT
        }
        if (durationMismatchReverts && durationMs > 0 &&
            previousDurationMs > 0 &&
            kotlin.math.abs(durationMs - previousDurationMs) > slackMs
        ) {
            return SwapProof.REVERT
        }
        if (!stateReady || durationMs <= 0) return SwapProof.WAITING
        // Cushion, not a token byte past the cut: READY with
        // 200ms in hand proved swaps that stuttered 1s on,
        // 2-3s off, 0.5s on for the rest of the track. Proof
        // needs seconds of audio ahead of the playhead (or
        // everything that is left of the track, near its end).
        val cushionMs = bufferedMs - positionMs
        val remainingMs = durationMs - positionMs
        if (cushionMs < minOf(minCushionMs, remainingMs.coerceAtLeast(0L))) {
            return SwapProof.WAITING
        }
        if (playWhenReady && positionMs < swapPositionMs + minAdvanceMs &&
            remainingMs > minAdvanceMs
        ) {
            return SwapProof.WAITING
        }
        return SwapProof.PROVED
    }

    /**
     * Initial-addon proof verdict: the same proof a mid-track
     * swap must pass, applied to a track that *starts* on an
     * addon/JioSaavn stream. [expectedDurationMs] may be 0 when
     * metadata carries no length; the duration-agree check then
     * skips, but READY + buffered + advancing is still required,
     * and an error or early end still reverts. Admission (pill
     * recorded at serve time) is never proof.
     */
    fun initialProof(
        playerError: Boolean,
        stateReady: Boolean,
        stateEnded: Boolean,
        durationMs: Long,
        expectedDurationMs: Long,
        slackMs: Long,
        bufferedMs: Long,
        positionMs: Long,
        startPositionMs: Long,
        playWhenReady: Boolean,
        codecOk: Boolean? = null,
    ): SwapProof = swapProof(
        playerError = playerError,
        stateReady = stateReady,
        stateEnded = stateEnded,
        durationMs = durationMs,
        previousDurationMs = expectedDurationMs,
        slackMs = slackMs,
        bufferedMs = bufferedMs,
        positionMs = positionMs,
        swapPositionMs = startPositionMs,
        playWhenReady = playWhenReady,
        // Catalogue metadata length is not the stream's length:
        // trim/live/wrong-but-playable tracks differ by more
        // than slack and must not be torn down for it. Only a
        // mid-track swap, judged against the actual previous
        // stream, reverts on duration disagreement.
        durationMismatchReverts = false,
        codecOk = codecOk,
    )

    /**
     * Whether an addon-served start has stalled past its prove
     * window: only time spent actually trying to play counts,
     * so a track queued paused never expires, and a proved
     * start never expires either.
     */
    fun addonStallExpired(
        addonPlayMs: Long,
        proved: Boolean,
        windowMs: Long,
    ): Boolean = !proved && windowMs > 0 && addonPlayMs >= windowMs

    /**
     * Whether the stream has actually been served/opened, as
     * opposed to still resolving: a reported duration, bytes
     * buffered past the start point, or an advancing playhead.
     * The proof clock starts here, never at track transition,
     * so extension resolve time is not counted against it.
     */
    fun startProofServed(
        bufferedMs: Long,
        positionMs: Long,
        durationMs: Long,
        startPositionMs: Long,
    ): Boolean = durationMs > 0 || bufferedMs > startPositionMs ||
        positionMs > startPositionMs

    /**
     * Whether buffered/position advanced enough since the last
     * sample to count as progress. A steadily buffering start
     * keeps resetting its stall clock; only a genuine
     * no-progress stall expires.
     */
    fun startProofProgressed(
        previousBufferedMs: Long,
        bufferedMs: Long,
        previousPositionMs: Long,
        positionMs: Long,
    ): Boolean = bufferedMs > previousBufferedMs + 250L ||
        positionMs > previousPositionMs + 250L

    /** Play from a parked IDLE item must prepare it first. */
    fun shouldPrepareOnPlay(
        stateIdle: Boolean,
        hasCurrentItem: Boolean,
    ): Boolean = stateIdle && hasCurrentItem

    enum class DeadParkExit { FALLBACK, SKIP, STOP_WITH_REASON, RETRY }

    /**
     * The only exits from a dead item: fall back to YouTube,
     * skip to the next track, stop with an exact reason, or
     * retry while attempts remain. Parking IDLE in silence is
     * not an exit — every giving-up/stall/error combination
     * maps to one of these.
     */
    fun deadParkExit(
        fallbackAvailable: Boolean,
        givingUp: Boolean,
        skipAllowed: Boolean,
        hasNext: Boolean,
    ): DeadParkExit = when {
        fallbackAvailable -> DeadParkExit.FALLBACK
        !givingUp -> DeadParkExit.RETRY
        skipAllowed && hasNext -> DeadParkExit.SKIP
        else -> DeadParkExit.STOP_WITH_REASON
    }

    /**
     * Whether a locked rendition entry aborts the swap: splicing a
     * new candidate into an entry another writer still holds is
     * the two-files-one-key corruption, so a failed discard keeps
     * the playing stream and stops with a reason. A stale
     * audition-cache URL never skips the discard for a different
     * candidate.
     */
    fun discardAbortsSwap(
        alreadyFilledSameUrl: Boolean,
        discardSettled: Boolean?,
    ): Boolean = !alreadyFilledSameUrl && discardSettled != true

    /**
     * Whether an audition proved the connection can carry this
     * 24-bit stream without rebuffering — the check that keeps a
     * 124 MB / 2898 kbps file off a Wi-Fi link that can merely
     * *start* it.
     *
     * Two measurements of the same fact, both required:
     *  - **Buffer growth:** the audition buffered
     *    [bufferedAdvanceMs] of media in [elapsedMs] of wall time;
     *    that ratio is the connection's speed in units of the
     *    stream's own realtime rate, whatever bitrate the
     *    catalogue claimed, and it must clear
     *    [STAGE3_THROUGHPUT_HEADROOM]x.
     *  - **Delivered bytes:** [bytesLoaded] over [elapsedMs] must
     *    clear the same headroom over [requiredKbps] when a
     *    required rate is known, so a candidate whose stated rate
     *    is far above what the audition actually pulled is refused
     *    even if its buffer happened to grow from cache.
     *
     * The existing audition already buffers ~12s of media inside
     * 6s, so a healthy candidate clears this comfortably; what it
     * catches is the audition that "passed" on a shortcut
     * (buffered-percentage, a partly-cached rendition) while the
     * network underneath was trickling.
     */
    fun stage3ThroughputOk(
        bytesLoaded: Long,
        elapsedMs: Long,
        bufferedAdvanceMs: Long,
        requiredKbps: Int?,
        headroom: Double = STAGE3_THROUGHPUT_HEADROOM,
    ): Boolean {
        if (elapsedMs <= 0L || bufferedAdvanceMs <= 0L) return false
        if (bufferedAdvanceMs < elapsedMs * headroom) return false
        if (requiredKbps != null && requiredKbps > 0) {
            val deliveredKbps = bytesLoaded * 8.0 / elapsedMs
            if (deliveredKbps < requiredKbps * headroom) return false
        }
        return true
    }

    /** Stage 2 throughput bar: sustainable, not luxurious. */
    const val STAGE2_THROUGHPUT_HEADROOM = 1.05

    /** One-line Audio Pipeline reason for a throughput verdict. */
    fun stage3ThroughputReason(
        bytesLoaded: Long,
        elapsedMs: Long,
        bufferedAdvanceMs: Long,
        requiredKbps: Int?,
        headroom: Double = STAGE3_THROUGHPUT_HEADROOM,
    ): String {
        val deliveredKbps = if (elapsedMs > 0L) {
            (bytesLoaded * 8L / elapsedMs).toInt()
        } else {
            0
        }
        val ratio = if (elapsedMs > 0L) {
            "%.1f".format(Locale.ROOT, bufferedAdvanceMs.toDouble() / elapsedMs)
        } else {
            "0.0"
        }
        val required = requiredKbps?.let { "needs ${it} kbps sustained" }
            ?: "required rate unstated"
        return "24-bit throughput too slow: delivered ~$deliveredKbps kbps, " +
            "buffer grew ${ratio}x realtime ($required, " +
            "${headroom}x headroom required)"
    }

    /** One audition progress sample: wall time, bytes delivered, media buffered. */
    data class ThroughputSample(
        val elapsedMs: Long,
        val bytesLoaded: Long,
        val bufferedAdvanceMs: Long,
    )

    /**
     * The sampled half of the throughput proof. Averaging from
     * audition start charges the connection for its initial dip —
     * DNS/TLS/range-open and the first chunk arriving while the
     * 16-bit stream still competes — so a healthy 1841 kbps
     * candidate whose first second trickled was refused on a
     * whole-window average its steady rate never deserved. The
     * verdict is measured over the realistic window after that
     * dip: from one second after first progress (keeping at
     * least a two-second window) to the Ready sample. A link
     * that is genuinely slow is slow in that window too, and
     * still fails; a fast audition with too few samples falls
     * back to the whole-window proof.
     */
    fun stage3ThroughputWindow(
        samples: List<ThroughputSample>,
    ): Triple<Long, Long, Long>? {
        val ordered = samples.sortedBy { it.elapsedMs }
        val end = ordered.lastOrNull() ?: return null
        val firstProgress = ordered.firstOrNull {
            it.bytesLoaded > 0L || it.bufferedAdvanceMs > 0L
        } ?: return null
        val spanMs = end.elapsedMs - firstProgress.elapsedMs
        if (spanMs < 3_000L) return null
        val windowStartMs = minOf(
            firstProgress.elapsedMs + 1_000L,
            end.elapsedMs - 2_000L,
        )
        val start = ordered.lastOrNull { it.elapsedMs <= windowStartMs }
            ?: firstProgress
        val elapsedMs = end.elapsedMs - start.elapsedMs
        if (elapsedMs < 1_500L) return null
        return Triple(
            (end.bytesLoaded - start.bytesLoaded).coerceAtLeast(0L),
            elapsedMs,
            (end.bufferedAdvanceMs - start.bufferedAdvanceMs).coerceAtLeast(0L),
        )
    }

    /** [stage3ThroughputOk] over audition [samples], dip excluded. */
    fun stage3ThroughputOk(
        samples: List<ThroughputSample>,
        requiredKbps: Int?,
        headroom: Double = STAGE3_THROUGHPUT_HEADROOM,
    ): Boolean {
        val window = stage3ThroughputWindow(samples)
        if (window != null) {
            return stage3ThroughputOk(
                bytesLoaded = window.first,
                elapsedMs = window.second,
                bufferedAdvanceMs = window.third,
                requiredKbps = requiredKbps,
            )
        }
        val end = samples.maxByOrNull { it.elapsedMs } ?: return false
        return stage3ThroughputOk(
            bytesLoaded = end.bytesLoaded,
            elapsedMs = end.elapsedMs,
            bufferedAdvanceMs = end.bufferedAdvanceMs,
            requiredKbps = requiredKbps,
        )
    }

    /** One-line reason for a sampled throughput verdict. */
    fun stage3ThroughputReason(
        samples: List<ThroughputSample>,
        requiredKbps: Int?,
        headroom: Double = STAGE3_THROUGHPUT_HEADROOM,
    ): String {
        val window = stage3ThroughputWindow(samples)
        if (window != null) {
            return stage3ThroughputReason(
                bytesLoaded = window.first,
                elapsedMs = window.second,
                bufferedAdvanceMs = window.third,
                requiredKbps = requiredKbps,
                headroom = headroom,
            )
        }
        val end = samples.maxByOrNull { it.elapsedMs }
        return stage3ThroughputReason(
            bytesLoaded = end?.bytesLoaded ?: 0L,
            elapsedMs = end?.elapsedMs ?: 0L,
            bufferedAdvanceMs = end?.bufferedAdvanceMs ?: 0L,
            requiredKbps = requiredKbps,
            headroom = headroom,
        )
    }

    /**
     * Whether a retry scheduled [backoffMs] from [nowMs] can still
     * do useful work inside the cap — it needs the backoff plus at
     * least a second of search/audition before the deadline.
     */
    fun retryFitsWithinCap(startedAtMs: Long, nowMs: Long, backoffMs: Long): Boolean =
        stage2RemainingMs(startedAtMs, nowMs) > backoffMs + 1_000L

    /**
     * How long a ready lower-tier lossless candidate waits for a
     * preferred-tier (Hi-Res) answer before it is taken anyway.
     */
    const val PREFERRED_TIER_GRACE_MS = 1_250L

    /**
     * How long a ready preferred-tier candidate waits for a
     * higher-ranked source to answer with the same tier, so source
     * order still breaks ties between near-simultaneous answers.
     */
    const val SOURCE_ORDER_GRACE_MS = 750L

    /** How long a ready lower tier waits on a slow lane. */
    const val SLOW_LANE_SETTLE_GRACE_MS = 6_000L

    /**
     * Whether lossless sources may be searched at all right now.
     *
     * [effectiveQuality] is the active network's ceiling (Wi-Fi vs
     * mobile data already resolved by the caller): Wi-Fi = Lossless
     * with the switch on runs the upgrade; mobile data = High never
     * does, however the switch stands.
     */
    fun losslessAllowed(effectiveQuality: AudioQuality, losslessStreamingEnabled: Boolean): Boolean =
        effectiveQuality == AudioQuality.LOSSLESS && losslessStreamingEnabled

    /**
     * The exact one-line reason the lossless gate is closed, for
     * Audio Pipeline — or null when the gate is open. Gate-closed
     * used to be silent: no lossless job, no badge, just "High
     * quality", indistinguishable from a provider failure while
     * the format picker (gate-exempt, download purpose) listed
     * FLAC. Every closed state names itself here.
     *
     * The semantics are metered, not transport: a metered
     * connection reads the mobile tier whatever radio carries it
     * (hotspot Wi-Fi, VPN over cellular, Wi-Fi with no upstream
     * behind a metered default network), and an unmetered one
     * reads the Wi-Fi tier. That is deliberate — the tier
     * protects the data cap, so the reason says "metered" /
     * "unmetered" honestly instead of claiming Wi-Fi or mobile
     * data the app never measured, and nothing here reopens the
     * gate on a metered link just because Wi-Fi is associated.
     */
    fun losslessGateClosedReason(
        metered: Boolean?,
        wifiTier: AudioQuality,
        cellularTier: AudioQuality,
        effectiveTier: AudioQuality,
        losslessStreamingEnabled: Boolean,
        manualOfflineMode: Boolean,
        internetValidated: Boolean,
    ): String? {
        if (manualOfflineMode) {
            return "Fallback reason: Offline Mode is on; lossless bypassed"
        }
        if (losslessAllowed(effectiveTier, losslessStreamingEnabled)) {
            // Unvalidated alone does not close the gate: the
            // platform probe false-negatives on networks that
            // block it while audio streams fine, and closing
            // here settled every track High with FLAC in the
            // picker. The hunt runs; provider reasons name a
            // genuinely dead network.
            return null
        }
        val chosenTier = if (metered == true) cellularTier else wifiTier
        val parts = mutableListOf<String>()
        when {
            metered == true && cellularTier != AudioQuality.LOSSLESS ->
                parts += "network metered: mobile tier ${cellularTier.label}"
            metered != true && wifiTier != AudioQuality.LOSSLESS ->
                parts += "network unmetered: Wi-Fi tier ${wifiTier.label}"
            chosenTier == AudioQuality.LOSSLESS &&
                effectiveTier != AudioQuality.LOSSLESS ->
                // A temporary stream ceiling (watch playback) capped
                // a Lossless tier down; name the cap, not the tier.
                parts += "stream ceiling capped at ${effectiveTier.label}"
        }
        if (!losslessStreamingEnabled) {
            parts += "Lossless streaming is off"
        }
        if (!internetValidated) {
            // Additional fact, never a mask: the tier/switch
            // reason above is the cause; unvalidated alone
            // does not close the gate.
            parts += "network not validated"
        }
        if (parts.isEmpty()) {
            parts += "active network tier ${effectiveTier.label}"
        }
        return "Fallback reason: ${parts.joinToString("; ")}; lossless bypassed"
    }

    /**
     * Whether the Lossless streaming toggle and Lossless quality selector
     * belong on the Audio quality screen at all: only while at least one
     * network ceiling is Lossless. With both Wi-Fi and mobile data at High
     * (or any non-lossless tier) the controls are hidden outright rather
     * than shown inert — and hiding never resets the stored switch/tier,
     * so they reappear exactly as left if Lossless is picked again. This
     * is visibility only; whether lossless may run on the connection in
     * use right now stays [losslessAllowed]'s call.
     */
    fun losslessControlsVisible(wifi: AudioQuality, cellular: AudioQuality): Boolean =
        wifi == AudioQuality.LOSSLESS || cellular == AudioQuality.LOSSLESS

    /** The background search budget: the user's setting, floored at ~12s. */
    fun upgradeBudgetMs(streamSearchTimeoutMs: Long): Long =
        streamSearchTimeoutMs.coerceAtLeast(MIN_UPGRADE_BUDGET_MS)

    /** Whether the listener asked for 24-bit Hi-Res over plain 16-bit Lossless. */
    fun prefersHiRes(losslessQualityTier: String): Boolean =
        losslessQualityTier.equals("HI_RES_LOSSLESS", ignoreCase = true)

    /**
     * Rank of a candidate's tier, higher is better. Atmos (when wanted)
     * outranks stereo lossless, the preferred lossless tier outranks
     * the other lossless tier, and any lossless outranks lossy.
     */
    fun tierRank(
        format: StreamFormat,
        wantsAtmos: Boolean,
        prefersHiRes: Boolean,
    ): Int = when {
        wantsAtmos && format.isDolbyAtmos -> 4
        // Plain Lossless is a hard cap, not a preference: a 24-bit /
        // >48kHz candidate ranks below lossy so it can never settle.
        !tierAllowed(format, prefersHiRes, wantsAtmos) -> -1
        format.isLossless == true && isPreferredTier(format, prefersHiRes) -> 3
        format.isLossless == true -> 2
        // Unstated codec with a stated lossless depth/rate is a
        // candidate to prove, ranked with lossless for settling
        // only. It is never stamped lossless: isLossless stays
        // null until the decoder measures the real codec.
        format.isLossless == null &&
            ((format.bitDepth ?: 0) >= 16 || (format.sampleRateHz ?: 0) > 48_000) -> 2
        format.isDolbyAtmos -> 1
        else -> 0
    }

    /**
     * Strict tier semantics. The network ceiling (On Wi-Fi: Lossless)
     * decides whether lossless may run at all; this selector decides
     * which tier inside lossless:
     *  - **Lossless selected:** 16-bit FLAC only. A candidate stating
     *    >16-bit depth or >48kHz is never selected for playback, on
     *    any path (direct, Stage 2, picker-cache, manual, shelved).
     *    Unstated depth at CD rates is allowed and verified by the
     *    audition's decoder check.
     *  - **Hi-Res Lossless selected:** every lossless tier is allowed;
     *    24-bit is preferred (see [isPreferredTier]) and 16-bit is the
     *    fallback Stage 3 later upgrades from.
     * Wanted Atmos is a separate setting and exempt. Download-picker
     * listing is explicit user choice and does not consult this.
     */
    fun tierAllowed(
        format: StreamFormat,
        prefersHiRes: Boolean,
        wantsAtmos: Boolean = false,
    ): Boolean {
        if (prefersHiRes) return true
        if (wantsAtmos && format.isDolbyAtmos) return true
        if (format.isLossless != true) return true
        if ((format.bitDepth ?: 16) > 16) return false
        if ((format.sampleRateHz ?: 44_100) > 48_000) return false
        return true
    }

    fun isPreferredTier(format: StreamFormat, prefersHiRes: Boolean): Boolean {
        if (format.isLossless != true) return false
        return if (prefersHiRes) {
            // Genuine 24-bit only: 16-bit/96kHz (or unstated depth at
            // 96kHz) is the fallback tier, not the preferred one, so
            // selection keeps waiting for / Stage 3 keeps hunting a
            // stated-24-bit copy instead of settling permanently.
            (format.bitDepth ?: 0) > 16
        } else {
            tierAllowed(format, prefersHiRes = false)
        }
    }

    /**
     * Hi-Res only on stated facts: a stated depth over 16, or a
     * stated rate over 48 kHz. Unstated depth/rate is unknown,
     * never defaulted into a tier claim either way.
     */
    fun isHiRes(format: StreamFormat): Boolean =
        format.isLossless == true &&
            ((format.bitDepth ?: 0) > 16 || (format.sampleRateHz ?: 0) > 48_000)

    /**
     * One candidate as selection sees it: its stream, where its source
     * sits in the user's enabled-source order (lower is earlier), and
     * whether it came from an enabled source at all. Disabled sources
     * are filtered before this point; the flag exists so selection can
     * be tested for refusing them outright.
     */
    data class Candidate(
        val stream: SourceStream,
        val sourceRank: Int,
        val enabled: Boolean = true,
    )

    /**
     * The best candidate: preferred tier first, then source order,
     * then the finer format comparison ([SourceResolver.isBetter]).
     * Null when nothing enabled is on offer.
     */
    fun best(
        candidates: List<Candidate>,
        wantsAtmos: Boolean,
        prefersHiRes: Boolean,
    ): Candidate? = candidates
        .filter {
            it.enabled && it.stream.url.isNotBlank() &&
                tierAllowed(it.stream.format, prefersHiRes, wantsAtmos)
        }
        .maxWithOrNull { a, b -> compare(a, b, wantsAtmos, prefersHiRes) }

    /** Positive when [a] should win over [b]. */
    fun compare(
        a: Candidate,
        b: Candidate,
        wantsAtmos: Boolean,
        prefersHiRes: Boolean,
    ): Int {
        val tierA = tierRank(a.stream.format, wantsAtmos, prefersHiRes)
        val tierB = tierRank(b.stream.format, wantsAtmos, prefersHiRes)
        if (tierA != tierB) return tierA - tierB
        // Source order breaks tier ties: the earlier enabled source wins.
        if (a.sourceRank != b.sourceRank) return b.sourceRank - a.sourceRank
        return when {
            SourceResolver.isBetter(a.stream.format, b.stream.format) -> 1
            SourceResolver.isBetter(b.stream.format, a.stream.format) -> -1
            else -> 0
        }
    }

    /**
     * Whether selection may stop waiting and take [bestSoFar] while
     * other providers are still running, given how long the current
     * best tier has been in hand ([bestTierHeldMs]).
     *
     *  - Nothing in hand: keep waiting.
     *  - Preferred tier (or wanted Atmos) in hand: a short grace for a
     *    higher-ranked source answering with the same tier, then take it.
     *  - Lower lossless tier in hand while Hi-Res is preferred: the
     *    longer preferred-tier grace, then take it — a slow Hi-Res
     *    answer must not block a ready FLAC for the whole budget.
     *  - Lossy only: keep waiting for lossless until the budget ends
     *    (the caller enforces the deadline itself).
     */
    fun maySettle(
        bestSoFar: Candidate?,
        wantsAtmos: Boolean,
        prefersHiRes: Boolean,
        bestTierHeldMs: Long,
        higherRankedStillRunning: Boolean,
        preferredTierStillPossible: Boolean = true,
        slowLaneStillRunning: Boolean = false,
    ): Boolean {
        val best = bestSoFar ?: return false
        val rank = tierRank(best.stream.format, wantsAtmos, prefersHiRes)
        return when {
            // A slow lane (NetEase-class, 15-20s) still running
            // gets its real window before a lower tier settles,
            // but never past the slow-lane grace: lossy keeps
            // playing meanwhile and Stage 3/follow-up owns any
            // later tier the slow lane eventually delivers.
            rank == 2 && slowLaneStillRunning &&
                bestTierHeldMs < SLOW_LANE_SETTLE_GRACE_MS -> false
            rank >= 3 -> !higherRankedStillRunning || bestTierHeldMs >= SOURCE_ORDER_GRACE_MS
            // A ready 16-bit FLAC under a Hi-Res preference: settle at
            // once when every provider that could still answer with
            // Hi-Res has already answered (empty or lower), otherwise
            // after the short grace — never the whole budget.
            rank == 2 -> !preferredTierStillPossible ||
                bestTierHeldMs >= PREFERRED_TIER_GRACE_MS
            else -> false
        }
    }

    /** Verdict of a playability probe against a candidate URL. */
    enum class ProbeVerdict { PLAYABLE, REJECTED, INCONCLUSIVE }

    /**
     * Classifies a range-probe response.
     *
     * 404/410 mean the URL is gone, so the next enabled source gets
     * its turn; a lossy content-type means the "FLAC" claim was false
     * — except `audio/ogg`, which is also how Ogg-FLAC is served, so
     * it only rejects a candidate that never claimed to be lossless.
     * 401/403 are *inconclusive*: signed FLAC CDNs routinely refuse a
     * probe (no cookies, a range they dislike, a User-Agent they
     * gate) while serving the player itself, and treating that as a
     * rejection silently discarded exactly the Deezer/Qobuz/Lossless
     * FLAC streams the download sheet listed as working. Timeouts
     * (null status), 405, 5xx and odd redirects are likewise
     * inconclusive and keep the candidate, leaving the final word to
     * the pre-swap audition.
     */
    fun probeVerdict(
        statusCode: Int?,
        contentType: String?,
        claimsLossless: Boolean = false,
    ): ProbeVerdict {
        if (statusCode == null) return ProbeVerdict.INCONCLUSIVE
        if (statusCode in setOf(404, 410)) return ProbeVerdict.REJECTED
        if (statusCode in setOf(401, 403)) return ProbeVerdict.INCONCLUSIVE
        if (statusCode !in 200..299 && statusCode != 416) return ProbeVerdict.INCONCLUSIVE
        val ct = contentType?.lowercase(Locale.ROOT).orEmpty()
        val lossyType = ct.startsWith("audio/mpeg") ||
            ct.startsWith("audio/mp3") ||
            ct.startsWith("audio/aac") ||
            ct.startsWith("audio/opus") ||
            (ct.startsWith("audio/ogg") && !claimsLossless) ||
            ct.startsWith("audio/webm") ||
            ct.startsWith("text/html") ||
            ct.startsWith("application/json")
        return if (lossyType) ProbeVerdict.REJECTED else ProbeVerdict.PLAYABLE
    }

    /** One-line, user-surfaced reason for a probe outcome. */
    fun probeReason(
        statusCode: Int?,
        contentType: String?,
        claimsLossless: Boolean = false,
        sourceName: String? = null,
    ): String {
        val who = sourceName?.takeIf { it.isNotBlank() }?.let { "$it " }.orEmpty()
        val verdict = probeVerdict(statusCode, contentType, claimsLossless)
        val detail = when {
            statusCode == null -> "probe timed out"
            statusCode in setOf(401, 403) ->
                "probe HTTP $statusCode (inconclusive; audition decides)"
            verdict == ProbeVerdict.REJECTED && statusCode in 200..299 ->
                "probe HTTP $statusCode but content-type ${contentType ?: "unknown"} is lossy"
            else -> "probe HTTP $statusCode"
        }
        return "$who$detail"
    }

    /**
     * The `quality` value a `download.source` hook is asked with.
     * The hook contract accepts only `hi-res` / `cd` / `small`
     * ([com.music.bitchord.extensions.DownloadQuery.QUALITIES]);
     * asking for "lossless" at the plain Lossless tier threw inside
     * the extension job and killed every download-hook candidate.
     */
    fun downloadHookQuality(prefersHiRes: Boolean): String =
        if (prefersHiRes) "hi-res" else "cd"

    /**
     * Per-hook budgets for one extension, download hook first.
     *
     * An extension has a single JS thread, so its two hooks cannot
     * actually run at once: asking both with the full budget meant
     * whichever was submitted first held the thread for the whole
     * window and the other's answer — routinely the FLAC from
     * `download.source` — arrived after selection had given up, or
     * never. The download hook is the lossless one, so it goes first
     * with the larger share; the audio hook gets a short cap with
     * whatever is left, enough for a fast answer, never enough to
     * starve the download hook. A lone hook gets the full budget.
     *
     * @return download-hook budget to audio-hook budget; 0 = not asked.
     */
    fun hookBudgets(
        timeoutMs: Long,
        hasAudio: Boolean,
        hasDownload: Boolean,
        hiResOnly: Boolean = false,
    ): Pair<Long, Long> =
        when {
            hasAudio && hasDownload && hiResOnly -> {
                // Stage 3's 24-bit candidate lives behind the
                // download hook (the picker's NetEase row); the
                // generic split gave it only ~7.3s of an 11s
                // search, so a slow-but-healthy Hi-Res provider
                // was killed before it answered and the check
                // settled on 16-bit for the whole playback. The
                // audio hook keeps a short tail for a fast answer;
                // the download hook gets the realistic window.
                val audio = if (timeoutMs >= 15_000L) 3_000L else 2_000L
                (timeoutMs - audio).coerceAtLeast(2_000L) to audio
            }
            hasAudio && hasDownload -> {
                // The download hook is the lossless hunt: Lossless
                // FLAC walks its login-free providers sequentially
                // (NetEase, then Monochrome) and needs ~9.7s
                // worst-healthy, while the audio hook re-runs the
                // same walk on the same JS thread. A third reserved
                // for that duplicate left the download hook 10s of
                // the picker's 15s and 6.7s of a 10s upgrade — killed
                // mid-walk. Reserve a fifth (cap 4s): picker download
                // 12s / audio 3s, upgrade 9.6s / 2.4s. The reserve
                // only binds when the download hook really consumed
                // its share; a fast answer still lets the audio hook
                // spend idle deadline up to AUDIO_HOOK_MAX_MS.
                val audio = (timeoutMs / 5).coerceIn(1_500L, 4_000L)
                (timeoutMs - audio).coerceAtLeast(2_000L) to audio
            }
            hasDownload -> timeoutMs to 0L
            hasAudio -> 0L to timeoutMs
            else -> 0L to 0L
        }

    /** Ceiling for the audio hook when the job has time to spare. */
    const val AUDIO_HOOK_MAX_MS = 8_000L

    /**
     * The audio hook's real budget once the download hook has
     * finished: [reservedMs] is the [hookBudgets] share, but when
     * the download hook answered (or failed) early, the job still
     * has [remainingMs] of its search deadline genuinely idle —
     * capping the audio hook at the reserve then killed a healthy
     * Lossless FLAC answer at 4,000ms with seconds unused. The
     * audio hook may spend the idle remainder up to
     * [AUDIO_HOOK_MAX_MS]; it can never push the job past its
     * deadline, and a ready answer from any provider is still
     * emitted first and settles on the existing grace, so nothing
     * here delays instant-start. Hi-Res-only (Stage 3) keeps the
     * short reserved tail: there the download hook is the hunt.
     */
    fun audioHookBudgetMs(
        reservedMs: Long,
        remainingMs: Long,
        hiResOnly: Boolean = false,
    ): Long =
        if (hiResOnly) {
            minOf(reservedMs, remainingMs).coerceAtLeast(0L)
        } else {
            minOf(remainingMs, maxOf(reservedMs, AUDIO_HOOK_MAX_MS))
                .coerceAtLeast(0L)
        }

    /** How many ranked candidates an audition failure may fall through. */
    const val MAX_AUDITION_CANDIDATES = 5

    /**
     * Effective compressed rate for speed ordering: stated kbps,
     * else size over duration, else a PCM estimate. Unknown is
     * last within its tier, never first on no evidence.
     */
    fun effectiveKbps(stream: SourceStream): Int {
        stream.format.kbps?.takeIf { it > 0 }?.let { return it }
        val size = stream.format.sizeBytes?.takeIf { it > 0 }
        val duration = stream.durationSec?.takeIf { it > 0 }
        if (size != null && duration != null) {
            return (size * 8L / duration / 1000L).toInt().coerceAtLeast(1)
        }
        val depth = stream.format.bitDepth
        val rate = stream.format.sampleRateHz
        if (depth != null && rate != null) {
            return (depth.toLong() * rate * 2L * 7L / 10_000L)
                .toInt().coerceAtLeast(1)
        }
        return Int.MAX_VALUE
    }

    /**
     * Fastest-first audition order. Stage 2's job is leaving
     * lossy quickly: a small 16-bit FLAC (Qobuz 875 kbps on
     * device) swaps in seconds, while auditioning a huge
     * 24-bit or 2890 kbps NetEase file first serially burned
     * the whole window and the track stayed on AAC at 1:20
     * with three FLAC rows in the picker. So 16-bit lossless
     * first, smallest effective rate first within a tier,
     * 24-bit after (Stage 3 hunts it once 16-bit plays; a
     * 24-bit-only list still auditions smallest-first), then
     * Atmos/lossy. Exact same-source duplicates removed;
     * distinct providers never collapsed.
     */
    fun auditionOrder(candidates: List<SourceStream>): List<SourceStream> =
        candidates.distinctBy {
            (it.sourceConfigId ?: it.sourceName ?: "") to it.url
        }.sortedWith(
            compareBy<SourceStream> { stream ->
                when {
                    is16BitLossless(stream.format) -> 0
                    is24BitHiRes(stream.format) -> 1
                    stream.format.isLossless == true -> 2
                    stream.format.isDolbyAtmos -> 3
                    else -> 4
                }
            }.thenBy { effectiveKbps(it) },
        ).take(MAX_AUDITION_CANDIDATES)

    /**
     * The outer upgrade-job ceiling: the phases share one hard
     * [STAGE2_TOTAL_BUDGET_MS] cap instead of stacking. A candidate
     * found late gets whatever of the cap is left for its audition
     * (itself capped at [AUDITION_TIMEOUT_MS] per candidate), and
     * fall-through to the next candidate spends from the same cap —
     * so the badge, the job and the retries all terminate together.
     */
    fun upgradeJobBudgetMs(searchBudgetMs: Long, auditionMs: Long): Long =
        minOf(
            STAGE2_TOTAL_BUDGET_MS,
            searchBudgetMs + auditionMs * MAX_AUDITION_CANDIDATES + 15_000L,
        )

    /** Milliseconds left until [deadlineMs], floored at zero. */
    fun remainingMs(deadlineMs: Long, nowMs: Long): Long =
        (deadlineMs - nowMs).coerceAtLeast(0L)

    /**
     * Probe timeout inside the search deadline: a probe may use at
     * most [capMs], and never more than the search has left. Zero
     * means "skip the probe" — a late-found candidate is kept
     * unprobed for the audition rather than dropped for arriving
     * after its own probe window.
     */
    fun probeTimeoutMs(deadlineMs: Long, nowMs: Long, capMs: Long = PROBE_TIMEOUT_MS): Long =
        minOf(capMs, remainingMs(deadlineMs, nowMs))

    /**
     * Whether a candidate's stated duration is so far from the playing
     * track that it cannot be the same recording. Deliberately the
     * severe-mismatch bar, not the user's length-slack setting: the
     * download picker lists these candidates with no duration check at
     * all, and a catalogue's stated runtime is often a few seconds off
     * the file it serves. The pre-swap audition measures the actual
     * file against the playing track with the user's slack, which is
     * the check that protects the swap; this one only refuses the
     * obviously-wrong recording before it is even probed.
     */
    fun durationSeverelyMismatched(candidateSec: Int?, targetSec: Int?): Boolean =
        TrackMatcher.isSevereMismatch(targetSec, candidateSec)
}
