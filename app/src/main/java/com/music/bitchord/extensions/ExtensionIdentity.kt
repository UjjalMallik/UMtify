package com.music.bitchord.extensions

import com.music.bitchord.data.sources.TrackMatcher
import kotlin.math.abs

/**
 * Strict identity gate for extension answers.
 *
 * An extension hook is asked for one recording and answers with a URL.
 * Nothing in that exchange used to prove the URL holds the recording
 * asked for: identity fields were dropped at parse, missing duration
 * was replaced with the target's, and a catalogue search's first hit
 * for a track the catalogue does not hold played as if it were the
 * track. This gate is the proof, applied to every extension candidate
 * before it can win a race, enter the picker, feed an upgrade, or be
 * downloaded. Rejection means the source returns none and playback
 * falls back to the next source, ultimately YouTube Music.
 *
 * Rules, in order:
 *  - ISRC stated on both sides: mismatch rejects; match accepts unless
 *    stated durations differ by more than [ISRC_DURATION_LIMIT_SEC].
 *    A self-asserted `isrcMatched` against a known target ISRC counts
 *    the same way.
 *  - Claimed title: parsed core must equal the target core (romaji
 *    equality allowed, packaging stripped by [TrackMatcher.parseTitle])
 *    and version-marker sets must be equal. Claimed artist against a
 *    stated target artist must share a credit. Stated durations on
 *    both sides differing by more than [DURATION_LIMIT_SEC] reject.
 *  - A claimed title with no artist, ISRC, or duration evidence is not
 *    enough: same-title wrong-artist is the failure this gate exists
 *    to stop.
 *  - No claimed title: acceptance needs positive evidence — a stated
 *    duration within [UNIDENTIFIED_DURATION_LIMIT_SEC] of a stated
 *    target duration (plus shared artist when an artist is claimed).
 *    No identity and no duration rejects.
 */
object ExtensionIdentity {

    const val DURATION_LIMIT_SEC = 15
    const val UNIDENTIFIED_DURATION_LIMIT_SEC = 10
    const val ISRC_DURATION_LIMIT_SEC = 30

    /** Claimed identity of one extension answer, as stated by the extension. */
    data class Claim(
        val title: String? = null,
        val artist: String? = null,
        val isrc: String? = null,
        val durationMs: Long? = null,
        val isrcMatched: Boolean = false,
    )

    fun claimOf(stream: AudioStream) = Claim(
        title = stream.title,
        artist = stream.artist,
        isrc = stream.isrc,
        durationMs = stream.durationMs,
        isrcMatched = stream.isrcMatched,
    )

    enum class Verdict { ACCEPT, REJECT, UNIDENTIFIED }

    /**
     * [Verdict.UNIDENTIFIED] = no contradiction, but no positive
     * evidence either: the host must measure the candidate itself
     * (CandidateDurationProbe) before it may stand in. Everything
     * else is decided here.
     */
    fun verdict(claim: Claim, target: TrackInfo): Verdict =
        when {
            rejectionReason(claim, target) == null -> Verdict.ACCEPT
            claim.title.isNullOrBlank() && claim.artist.isNullOrBlank() &&
                claim.isrc.isNullOrBlank() && !claim.isrcMatched &&
                claim.durationMs == null -> Verdict.UNIDENTIFIED
            else -> Verdict.REJECT
        }

    fun claimOf(file: DownloadFile) = Claim(
        title = file.title,
        artist = file.artist,
        isrc = file.isrc,
        durationMs = file.durationMs,
        isrcMatched = file.isrcMatched,
    )

    /**
     * Null when [claim] may stand in for [target]; otherwise the
     * rejection reason, for diagnostics.
     */
    fun rejectionReason(claim: Claim, target: TrackInfo): String? {
        val targetDurSec = (target.durationMs / 1000L).toInt().takeIf { it > 0 }
        val claimDurSec = claim.durationMs
            ?.takeIf { it in 1_000L..7_200_000L }
            ?.let { (it / 1000L).toInt() }
        val durationDrift = if (targetDurSec != null && claimDurSec != null) {
            abs(targetDurSec - claimDurSec)
        } else {
            null
        }

        val targetIsrc = normalizeIsrc(target.isrc)
        val claimIsrc = normalizeIsrc(claim.isrc)
        // Edition ISRCs (single vs album, explicit vs clean) differ
        // for the same recording: mismatch vetoes only when title/
        // artist/duration evidence is not already strong (below).
        val isrcMismatch = targetIsrc != null && claimIsrc != null &&
            targetIsrc != claimIsrc
        val isrcProven = (targetIsrc != null && targetIsrc == claimIsrc) ||
            (claim.isrcMatched && targetIsrc != null)
        if (isrcProven) {
            return if (durationDrift != null &&
                durationDrift > ISRC_DURATION_LIMIT_SEC
            ) {
                "rejected wrong track: ISRC match but duration " +
                    "${claimDurSec}s vs ${targetDurSec}s"
            } else {
                null
            }
        }

        val claimedTitle = claim.title?.takeIf { it.isNotBlank() }
        val claimedArtist = claim.artist?.takeIf { it.isNotBlank() }
        if (claimedArtist != null && target.artist.isNotBlank() &&
            !TrackMatcher.sharesArtist(target.artist, claimedArtist) &&
            TrackMatcher.normalize(claimedArtist).trim() !=
            TrackMatcher.normalize(target.artist).trim()
        ) {
            return "rejected wrong track: artist \"$claimedArtist\" " +
                "is not \"${target.artist}\""
        }
        val titleCoreMatches = claimedTitle?.let {
            val wanted = TrackMatcher.parseTitle(target.title, target.artist)
            val got = TrackMatcher.parseTitle(it, claimedArtist.orEmpty())
            wanted.core.isNotBlank() && (wanted.core == got.core ||
                TrackMatcher.romajiOf(wanted.core) ==
                TrackMatcher.romajiOf(got.core)) &&
                wanted.versions == got.versions
        } == true
        val strongEvidence = titleCoreMatches && claimedArtist != null &&
            (durationDrift == null || durationDrift <= DURATION_LIMIT_SEC)
        if (isrcMismatch && !strongEvidence) {
            return "rejected wrong track: ISRC ${claim.isrc} is not ${target.isrc}"
        }
        // Video timing includes intros/outros: exact title + shared
        // artist ranks by duration, never vetoes on it.
        val videoExempt = target.isVideo && titleCoreMatches &&
            claimedArtist != null
        if (durationDrift != null && durationDrift > DURATION_LIMIT_SEC &&
            !videoExempt
        ) {
            return "rejected wrong track: duration " +
                "${claimDurSec}s vs ${targetDurSec}s"
        }

        if (claimedTitle != null) {
            val wanted = TrackMatcher.parseTitle(target.title, target.artist)
            val got = TrackMatcher.parseTitle(claimedTitle, claimedArtist.orEmpty())
            val coreMatches = wanted.core.isNotBlank() &&
                (wanted.core == got.core ||
                    TrackMatcher.romajiOf(wanted.core) ==
                    TrackMatcher.romajiOf(got.core))
            if (!coreMatches) {
                return "rejected wrong track: title \"$claimedTitle\" " +
                    "is not \"${target.title}\""
            }
            if (wanted.versions != got.versions) {
                return "rejected wrong track: version of " +
                    "\"$claimedTitle\" differs from \"${target.title}\""
            }
            val hasEvidence = claimedArtist != null || durationDrift != null
            return if (hasEvidence) {
                null
            } else {
                "rejected wrong track: title-only claim " +
                    "\"$claimedTitle\" with no artist or duration evidence"
            }
        }

        // No claimed title: only a tight stated duration (with the
        // artist check above already passed) is positive evidence.
        val limit = target.matchToleranceSec
            .coerceIn(1, UNIDENTIFIED_DURATION_LIMIT_SEC + 5)
        return if (durationDrift != null && durationDrift <= limit) {
            null
        } else {
            "rejected wrong track: no identity " +
                "(claim title=${claim.title ?: "∅"} " +
                "artist=${claim.artist ?: "∅"} isrc=${claim.isrc ?: "∅"} " +
                "dur=${claimDurSec?.let { "${it}s" } ?: "∅"} " +
                "targetDur=${targetDurSec?.let { "${it}s" } ?: "∅"}) and " +
                "no duration within ${limit}s of the target"
        }
    }

    private fun normalizeIsrc(value: String?): String? = value
        ?.replace("-", "")
        ?.replace(" ", "")
        ?.uppercase()
        ?.takeIf { it.isNotBlank() }
}
