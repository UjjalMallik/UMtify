package com.music.bitchord.extensions

import com.music.bitchord.data.sources.TrackMatcher
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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
 *    A self-asserted `isrcMatched` flag counts for nothing: scripts
 *    set it from duration alone with no ISRC comparison, so only an
 *    actual stated ISRC equal to the target's is ISRC evidence. A
 *    flag-only claim is identity-less and goes to the host probe.
 *  - Claimed title: parsed core must equal the target core (romaji
 *    equality allowed, packaging stripped by [TrackMatcher.parseTitle])
 *    and version-marker sets must be equal. Claimed artist against a
 *    stated target artist must share a credit. Stated durations on
 *    both sides differing by more than [EXACT_DURATION_LIMIT_SEC]
 *    reject when title and artist are exact, and by more than
 *    [DURATION_LIMIT_SEC] for every weaker shape.
 *  - Balanced title loosening: with a shared artist credit, matching
 *    version markers, and a stated duration within
 *    [DURATION_LIMIT_SEC], a title core a small edit distance away
 *    (at most 2, or at most 15% of the longer core) or differing by
 *    exactly one extra word also stands in. Spelling variants of
 *    film-song titles ("Hue" for "Huye") are that shape; a different
 *    title, a different artist, or a different version still rejects.
 *  - A claimed title with no artist, ISRC, or duration evidence is
 *    not enough on its own — same-title wrong-artist is the failure
 *    this gate exists to stop — but an exact title-only claim is
 *    [Verdict.UNIDENTIFIED], not an instant reject: the host measures
 *    the candidate's duration and only a measured duration within
 *    the user's tolerance lets it stand in.
 *  - No claimed title: acceptance needs positive evidence — a stated
 *    duration within [UNIDENTIFIED_DURATION_LIMIT_SEC] of a stated
 *    target duration (plus shared artist when an artist is claimed).
 *    No identity and no duration is [Verdict.UNIDENTIFIED] for the
 *    same host measurement.
 */
object ExtensionIdentity {

    const val DURATION_LIMIT_SEC = 15
    const val EXACT_DURATION_LIMIT_SEC = 20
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
     * (CandidateDurationProbe) before it may stand in. That covers
     * the fully identity-less answer and the exact title-only claim
     * (right title, right version, but no artist/ISRC/duration to
     * prove it is not a same-title recording by someone else).
     * Everything else is decided here.
     */
    fun verdict(claim: Claim, target: TrackInfo): Verdict =
        when {
            rejectionReason(claim, target) == null -> Verdict.ACCEPT
            claim.title.isNullOrBlank() && claim.artist.isNullOrBlank() &&
                claim.isrc.isNullOrBlank() &&
                claim.durationMs == null -> Verdict.UNIDENTIFIED
            isTitleOnlyProbeClaim(claim, target) -> Verdict.UNIDENTIFIED
            else -> Verdict.REJECT
        }

    /**
     * An exact title claim carrying no other evidence. A near title,
     * a wrong title, or a version mismatch is a contradiction and
     * stays a reject; only the exact shape earns the host probe.
     */
    private fun isTitleOnlyProbeClaim(claim: Claim, target: TrackInfo): Boolean {
        val claimedTitle = claim.title?.takeIf { it.isNotBlank() } ?: return false
        if (!claim.artist.isNullOrBlank() || !claim.isrc.isNullOrBlank()) {
            return false
        }
        // A stated usable duration is evidence the gate already
        // judged; only its absence (or an unusable value) probes.
        val statedDuration = claim.durationMs
        if (statedDuration != null &&
            statedDuration in 1_000L..7_200_000L
        ) {
            return false
        }
        val wanted = TrackMatcher.parseTitle(target.title, target.artist)
        val got = TrackMatcher.parseTitle(claimedTitle, "")
        return wanted.core.isNotBlank() &&
            (wanted.core == got.core ||
                TrackMatcher.romajiOf(wanted.core) ==
                TrackMatcher.romajiOf(got.core)) &&
            wanted.versions == got.versions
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
     * rejection reason, for diagnostics. A title-only claim returns
     * a reason here even though [verdict] routes it to the host
     * probe: downstream re-gating must keep refusing it until the
     * probe stamps a measured duration on the answer.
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
        // Actual ISRC equality only. The self-asserted flag is
        // deliberately not read here (see class doc).
        val isrcProven = targetIsrc != null && targetIsrc == claimIsrc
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
        // The hook is asked with the primary artist only, but the
        // recording's full credit rides in [TrackInfo.artists]: a
        // catalogue crediting one singer of the ensemble ("Shreya
        // Ghoshal" for a Vishal-Shekhar/Shreya/Arijit track) names
        // this recording, not a different artist.
        val targetCredit = (listOf(target.artist) + target.artists)
            .map { it.trim() }.filter { it.isNotBlank() }
            .distinct().joinToString(", ")
            .ifBlank { target.artist }
        // A claimed artist must share a credit with the target.
        // This stays required in every loosened shape below: the
        // near-title path never substitutes for it.
        if (claimedArtist != null && targetCredit.isNotBlank() &&
            !TrackMatcher.sharesArtist(targetCredit, claimedArtist) &&
            TrackMatcher.normalize(claimedArtist).trim() !=
            TrackMatcher.normalize(targetCredit).trim()
        ) {
            return "rejected wrong track: artist \"$claimedArtist\" " +
                "is not \"$targetCredit\""
        }
        val wanted = claimedTitle?.let {
            TrackMatcher.parseTitle(target.title, targetCredit)
        }
        val got = claimedTitle?.let {
            TrackMatcher.parseTitle(it, claimedArtist.orEmpty())
        }
        val exactCore = wanted != null && got != null &&
            wanted.core.isNotBlank() && (wanted.core == got.core ||
                TrackMatcher.romajiOf(wanted.core) ==
                TrackMatcher.romajiOf(got.core))
        val versionsMatch = wanted != null && got != null &&
            wanted.versions == got.versions
        val titleCoreMatches = exactCore && versionsMatch
        // Near title: shared artist (the check above already
        // refused an unshared claim), matching versions, and a
        // stated duration within the ordinary limit. Without all
        // three, a spelling variant is just a different title.
        val nearCore = !exactCore && versionsMatch &&
            claimedArtist != null && wanted != null && got != null &&
            durationDrift != null && durationDrift <= DURATION_LIMIT_SEC &&
            isNearTitle(wanted, got)
        val exactTitleArtist = titleCoreMatches && claimedArtist != null
        val strongEvidence = (exactTitleArtist &&
            (durationDrift == null ||
                durationDrift <= EXACT_DURATION_LIMIT_SEC)) || nearCore
        if (isrcMismatch && !strongEvidence) {
            return "rejected wrong track: ISRC ${claim.isrc} is not ${target.isrc}"
        }
        // Video timing includes intros/outros: exact title + shared
        // artist ranks by duration, never vetoes on it.
        val videoExempt = target.isVideo && exactTitleArtist
        val durationLimit = if (exactTitleArtist) {
            EXACT_DURATION_LIMIT_SEC
        } else {
            DURATION_LIMIT_SEC
        }
        if (durationDrift != null && durationDrift > durationLimit &&
            !videoExempt
        ) {
            return "rejected wrong track: duration " +
                "${claimDurSec}s vs ${targetDurSec}s"
        }

        if (claimedTitle != null && wanted != null && got != null) {
            if (!exactCore && !nearCore) {
                return "rejected wrong track: title \"$claimedTitle\" " +
                    "is not \"${target.title}\""
            }
            if (!versionsMatch) {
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

    /**
     * Words that name a different take when they appear in the core
     * itself (unbracketed, not trailing, so [TrackMatcher.parseTitle]
     * left them in the words). A near title may not differ by one
     * of these: "Live <long title>" is a live take, not a spelling
     * variant, however small its edit distance.
     */
    private val TAKE_WORDS = setOf(
        "live", "remix", "remixes", "rmx", "refix", "flip", "bootleg",
        "mashup", "medley", "concert", "unplugged", "acoustic",
        "instrumental", "karaoke", "demo", "reprise", "extended",
        "sped", "slowed", "version", "edit", "part", "pt",
    )

    /**
     * Small title difference: edit distance at most 2, or at most
     * 15% of the longer core, or exactly one extra word. The caller
     * has already required a shared artist, matching version
     * markers, and a duration within tolerance.
     */
    private fun isNearTitle(
        wanted: TrackMatcher.TitleParts,
        got: TrackMatcher.TitleParts,
    ): Boolean {
        if (wanted.core.isBlank() || got.core.isBlank()) return false
        // A take word present on only one side is a version
        // difference the version sets did not capture.
        val wantedTakes = wanted.words.filter { it in TAKE_WORDS }.toSet()
        val gotTakes = got.words.filter { it in TAKE_WORDS }.toSet()
        if (wantedTakes != gotTakes) return false
        if (oneExtraWord(wanted.words, got.words)) return true
        val distance = min(
            editDistance(wanted.core, got.core),
            editDistance(
                TrackMatcher.romajiOf(wanted.core),
                TrackMatcher.romajiOf(got.core),
            ),
        )
        val longer = max(wanted.core.length, got.core.length)
        // A one- or two-letter core is too little identity for an
        // edit to be a spelling variant ("Go" is not "No").
        if (min(wanted.core.length, got.core.length) < 4) return false
        return distance <= 2 || distance * 100 <= 15 * longer
    }

    /** Word lists identical except one inserted word on either side. */
    private fun oneExtraWord(
        wanted: List<String>,
        got: List<String>,
    ): Boolean {
        if (abs(wanted.size - got.size) != 1) return false
        val shorter = if (wanted.size < got.size) wanted else got
        val longer = if (wanted.size < got.size) got else wanted
        if (shorter.isEmpty()) return false
        var skipped = false
        var i = 0
        var j = 0
        while (i < shorter.size && j < longer.size) {
            if (shorter[i] == longer[j]) {
                i++
                j++
            } else if (!skipped) {
                // The extra word itself must not name a take or a
                // sequel number ("Song 2" is another recording).
                val extra = longer[j]
                if (extra in TAKE_WORDS || extra.all { it.isDigit() }) {
                    return false
                }
                skipped = true
                j++
            } else {
                return false
            }
        }
        if (!skipped && j < longer.size) {
            val extra = longer[j]
            if (extra in TAKE_WORDS || extra.all { it.isDigit() }) {
                return false
            }
        }
        return true
    }

    /** Levenshtein distance, bounded by the title lengths involved. */
    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val substitution = previous[j - 1] +
                    if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(
                    min(previous[j] + 1, current[j - 1] + 1),
                    substitution,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    private fun normalizeIsrc(value: String?): String? = value
        ?.replace("-", "")
        ?.replace(" ", "")
        ?.uppercase()
        ?.takeIf { it.isNotBlank() }
}
