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
 *  - **Playability probes** — a definitive 403/404 or a lossy
 *    content-type rejects a candidate so the next enabled source is
 *    tried; an inconclusive probe (timeout, 5xx) does not, because the
 *    audition before the swap is the authoritative proof.
 */
object LosslessPolicy {

    /** Floor for the background lossless search, whatever the setting says. */
    const val MIN_UPGRADE_BUDGET_MS = 10_000L

    /**
     * How long a ready lower-tier lossless candidate waits for a
     * preferred-tier (Hi-Res) answer before it is taken anyway.
     */
    const val PREFERRED_TIER_GRACE_MS = 2_500L

    /**
     * How long a ready preferred-tier candidate waits for a
     * higher-ranked source to answer with the same tier, so source
     * order still breaks ties between near-simultaneous answers.
     */
    const val SOURCE_ORDER_GRACE_MS = 750L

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

    /** The background search budget: the user's setting, floored at ~10s. */
    fun upgradeBudgetMs(streamSearchTimeoutMs: Long): Long =
        streamSearchTimeoutMs.coerceAtLeast(MIN_UPGRADE_BUDGET_MS)

    /** Whether the listener asked for 24-bit Hi-Res over plain 16-bit Lossless. */
    fun prefersHiRes(losslessQualityTier: String): Boolean =
        !losslessQualityTier.equals("LOSSLESS", ignoreCase = true)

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
        format.isLossless == true && isPreferredTier(format, prefersHiRes) -> 3
        format.isLossless == true -> 2
        format.isDolbyAtmos -> 1
        else -> 0
    }

    fun isPreferredTier(format: StreamFormat, prefersHiRes: Boolean): Boolean {
        if (format.isLossless != true) return false
        val hiRes = (format.bitDepth ?: 16) > 16 || (format.sampleRateHz ?: 44_100) > 48_000
        return hiRes == prefersHiRes
    }

    fun isHiRes(format: StreamFormat): Boolean =
        format.isLossless == true &&
            ((format.bitDepth ?: 16) > 16 || (format.sampleRateHz ?: 44_100) > 48_000)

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
        .filter { it.enabled && it.stream.url.isNotBlank() }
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
    ): Boolean {
        val best = bestSoFar ?: return false
        val rank = tierRank(best.stream.format, wantsAtmos, prefersHiRes)
        return when {
            rank >= 3 -> !higherRankedStillRunning || bestTierHeldMs >= SOURCE_ORDER_GRACE_MS
            rank == 2 -> bestTierHeldMs >= PREFERRED_TIER_GRACE_MS
            else -> false
        }
    }

    /** Verdict of a playability probe against a candidate URL. */
    enum class ProbeVerdict { PLAYABLE, REJECTED, INCONCLUSIVE }

    /**
     * Classifies a range-probe response. 403/404/410 mean the URL will
     * not play with these headers, so the next enabled source gets its
     * turn; a lossy content-type means the "FLAC" claim was false.
     * Everything else — timeouts (null status), 5xx, odd redirects —
     * is inconclusive and keeps the candidate, leaving the final word
     * to the pre-swap audition.
     */
    fun probeVerdict(statusCode: Int?, contentType: String?): ProbeVerdict {
        if (statusCode == null) return ProbeVerdict.INCONCLUSIVE
        if (statusCode in setOf(401, 403, 404, 410)) return ProbeVerdict.REJECTED
        if (statusCode !in 200..299 && statusCode != 416) return ProbeVerdict.INCONCLUSIVE
        val ct = contentType?.lowercase(Locale.ROOT).orEmpty()
        val lossyType = ct.startsWith("audio/mpeg") ||
            ct.startsWith("audio/mp3") ||
            ct.startsWith("audio/aac") ||
            ct.startsWith("audio/opus") ||
            ct.startsWith("audio/ogg") ||
            ct.startsWith("audio/webm") ||
            ct.startsWith("text/html") ||
            ct.startsWith("application/json")
        return if (lossyType) ProbeVerdict.REJECTED else ProbeVerdict.PLAYABLE
    }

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
