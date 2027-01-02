package com.music.bitchord

import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.QualityUpgrade
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audio P0/P1 regressions from the 2027-01-02 complete audit:
 * stutter proof, rate-aware stall, chunked hosts, throttle,
 * fall-through, tombstone, Atmos gate, cache split, drain
 * binding, pending keying, settle slow lanes, unstated format.
 */
class AudioP0P1Test {

    private fun proof(
        buffered: Long = 70_000,
        position: Long = 61_000,
        codecOk: Boolean? = null,
        ended: Boolean = false,
        ready: Boolean = true,
    ) = LosslessPolicy.swapProof(
        playerError = false,
        stateReady = ready,
        stateEnded = ended,
        durationMs = 200_000,
        previousDurationMs = 200_000,
        slackMs = 5_000,
        bufferedMs = buffered,
        positionMs = position,
        swapPositionMs = 60_000,
        playWhenReady = true,
        codecOk = codecOk,
    )

    @Test
    fun `swap proof needs cushion advance and matching codec`() {
        // 200ms past the cut used to prove; now it waits.
        assertEquals(
            LosslessPolicy.SwapProof.WAITING,
            proof(buffered = 61_200, position = 60_300),
        )
        // Thin cushion waits even after advancing.
        assertEquals(
            LosslessPolicy.SwapProof.WAITING,
            proof(buffered = 62_000, position = 61_000),
        )
        assertEquals(LosslessPolicy.SwapProof.PROVED, proof())
        // Measured codec contradicting the claim reverts once
        // the swapped stream is READY (served).
        assertEquals(
            LosslessPolicy.SwapProof.REVERT,
            proof(codecOk = false),
        )
        // Before READY the renderer still names the outgoing
        // codec: a stale lossy reading must wait, never revert
        // a healthy cold FLAC open at the first proof tick.
        assertEquals(
            LosslessPolicy.SwapProof.WAITING,
            proof(codecOk = false, ready = false),
        )
        // Early end reverts; end at the track length proves.
        assertEquals(
            LosslessPolicy.SwapProof.REVERT,
            proof(ended = true, position = 61_000),
        )
        assertEquals(
            LosslessPolicy.SwapProof.PROVED,
            proof(ended = true, position = 199_000),
        )
    }

    @Test
    fun `trickle does not reset stall clock`() {
        // 300ms advance over 4s: trickle, no reset.
        assertFalse(
            LosslessPolicy.stallProgressResets(
                previousBufferedMs = 5_000, bufferedMs = 5_300,
                previousPositionMs = 0, positionMs = 300,
                elapsedMs = 4_000,
            ),
        )
        // Keeping up with real time resets.
        assertTrue(
            LosslessPolicy.stallProgressResets(
                previousBufferedMs = 5_000, bufferedMs = 9_000,
                previousPositionMs = 0, positionMs = 4_000,
                elapsedMs = 4_000,
            ),
        )
    }

    @Test
    fun `mid track stall needs starving cushion and slow delivery`() {
        assertTrue(
            LosslessPolicy.midTrackStalled(
                playWhenReady = true, cushionMs = 1_000,
                bufferedAdvanceMs = 2_000, positionAdvanceMs = 2_000,
                windowMs = 10_000,
            ),
        )
        assertFalse(
            LosslessPolicy.midTrackStalled(
                playWhenReady = true, cushionMs = 20_000,
                bufferedAdvanceMs = 2_000, positionAdvanceMs = 2_000,
                windowMs = 10_000,
            ),
        )
        assertFalse(
            LosslessPolicy.midTrackStalled(
                playWhenReady = false, cushionMs = 0,
                bufferedAdvanceMs = 0, positionAdvanceMs = 0,
                windowMs = 10_000,
            ),
        )
    }

    @Test
    fun `playhead starving throttles background work`() {
        assertTrue(
            LosslessPolicy.playheadStarving(
                playWhenReady = true, stateBuffering = true,
                bufferedMs = 60_000, positionMs = 60_000,
                durationMs = 200_000,
            ),
        )
        assertTrue(
            LosslessPolicy.playheadStarving(
                playWhenReady = true, stateBuffering = false,
                bufferedMs = 62_000, positionMs = 60_000,
                durationMs = 200_000,
            ),
        )
        assertFalse(
            LosslessPolicy.playheadStarving(
                playWhenReady = true, stateBuffering = false,
                bufferedMs = 90_000, positionMs = 60_000,
                durationMs = 200_000,
            ),
        )
        assertFalse(
            LosslessPolicy.playheadStarving(
                playWhenReady = false, stateBuffering = true,
                bufferedMs = 60_000, positionMs = 60_000,
                durationMs = 200_000,
            ),
        )
    }

    @Test
    fun `chunked ranges only for pacing hosts`() {
        assertTrue(LosslessPolicy.chunkedRangeHost("rr1.googlevideo.com"))
        assertTrue(LosslessPolicy.chunkedRangeHost("aac.saavncdn.com"))
        assertTrue(LosslessPolicy.chunkedRangeHost("www.jiosaavn.com"))
        assertFalse(LosslessPolicy.chunkedRangeHost("cdn.example.com"))
        assertFalse(LosslessPolicy.chunkedRangeHost("googlevideo.com.evil.com"))
        assertFalse(LosslessPolicy.chunkedRangeHost(null))
    }

    @Test
    fun `atmos gate is one rule`() {
        assertTrue(LosslessPolicy.atmosAskAllowed(true, true, true))
        assertFalse(LosslessPolicy.atmosAskAllowed(true, false, true))
        assertFalse(LosslessPolicy.atmosAskAllowed(true, true, false))
        assertFalse(LosslessPolicy.atmosAskAllowed(false, true, true))
        assertTrue(LosslessPolicy.atmosServeAllowed(true, true))
        assertFalse(LosslessPolicy.atmosServeAllowed(true, false))
    }

    @Test
    fun `alt cache split by rendition never splices`() {
        val jio = LosslessPolicy.altCacheSuffix(
            "jiosaavn", "JioSaavn", "aac", atmosAllowed = true,
        )
        val flac = LosslessPolicy.altCacheSuffix(
            "ext:qobuz", "Qobuz", "flac", atmosAllowed = true,
        )
        val unknown = LosslessPolicy.altCacheSuffix(
            null, null, null, atmosAllowed = true,
        )
        assertNotEquals(jio, flac)
        assertNotEquals(jio, unknown)
        assertNotEquals(
            jio,
            LosslessPolicy.altCacheSuffix(
                "jiosaavn", "JioSaavn", "aac", atmosAllowed = false,
            ),
        )
    }

    @Test
    fun `unstated format ranks to prove but is never stamped lossless`() {
        val unstated = StreamFormat(codec = null, bitDepth = 16)
        assertNull(unstated.isLossless)
        assertEquals(
            2,
            LosslessPolicy.tierRank(unstated, wantsAtmos = false, prefersHiRes = false),
        )
        val plainUnstated = StreamFormat()
        assertNull(plainUnstated.isLossless)
        assertEquals(
            0,
            LosslessPolicy.tierRank(plainUnstated, wantsAtmos = false, prefersHiRes = false),
        )
    }

    @Test
    fun `settle waits bounded time for slow lane preferred tier`() {
        val cd = LosslessPolicy.Candidate(
            SourceStream(
                "https://x/a.flac",
                StreamFormat(codec = "flac", bitDepth = 16),
            ),
            sourceRank = 1,
        )
        assertFalse(
            LosslessPolicy.maySettle(
                cd, wantsAtmos = false, prefersHiRes = true,
                bestTierHeldMs = 2_000, higherRankedStillRunning = true,
                preferredTierStillPossible = true,
                slowLaneStillRunning = true,
            ),
        )
        assertTrue(
            LosslessPolicy.maySettle(
                cd, wantsAtmos = false, prefersHiRes = true,
                bestTierHeldMs = LosslessPolicy.SLOW_LANE_SETTLE_GRACE_MS,
                higherRankedStillRunning = true,
                preferredTierStillPossible = true,
                slowLaneStillRunning = true,
            ),
        )
    }

    @Test
    fun `failed candidate tombstone blocks reoffer`() {
        val url = "https://cdn.example/dead-${System.nanoTime()}.flac"
        assertFalse(SourceResolver.isFailedCandidate("Song", "Artist", url))
        SourceResolver.evictCachedCandidate("Song", "Artist", url)
        assertTrue(SourceResolver.isFailedCandidate("Song", "Artist", url))
        assertTrue(SourceResolver.isFailedCandidate("", "", url))
    }

    @Test
    fun `drain bound to its track`() {
        SourceResolver.noteCurrentPlayback("Song A", "Artist")
        val keyA = SourceResolver.currentPlaybackKey
        assertTrue(SourceResolver.drainStillBound(keyA))
        SourceResolver.noteCurrentPlayback("Song B", "Artist")
        assertFalse(SourceResolver.drainStillBound(keyA))
        assertTrue(SourceResolver.drainStillBound(null))
    }

    @Test
    fun `pending fingerprint distinguishes recordings`() {
        val a = TrackMatcher.Target("Song", "Artist", durationSec = 200)
        val b = TrackMatcher.Target("Other", "Artist", durationSec = 200)
        assertNotEquals(
            QualityUpgrade.pendingFingerprint(a),
            QualityUpgrade.pendingFingerprint(b),
        )
        assertEquals(
            QualityUpgrade.pendingFingerprint(a),
            QualityUpgrade.pendingFingerprint(a.copy()),
        )
    }

    @Test
    fun `audition failure falls through to next candidate`() = runBlocking {
        val first = SourceStream(
            "https://x/dead.flac", StreamFormat(codec = "flac", bitDepth = 16),
        )
        val second = SourceStream(
            "https://x/good.flac", StreamFormat(codec = "flac", bitDepth = 16),
        )
        val tried = mutableListOf<String>()
        val swapped = QualityUpgrade.tryUpgradeCandidates(
            listOf(first, second),
        ) { candidate ->
            tried += candidate.url
            if (candidate.url == first.url) {
                QualityUpgrade.CandidateOutcome.AUDITION_FAILED to "dead"
            } else {
                QualityUpgrade.CandidateOutcome.SWAPPED to null
            }
        }
        assertEquals(second.url, swapped?.url)
        assertEquals(listOf(first.url, second.url), tried)
    }

    @Test
    fun `realtime paced cushion proves swap`() {
        // Cushion pinned at the start threshold by realtime
        // delivery: proof must be reachable, not revert a
        // healthy FLAC at the served cap.
        assertEquals(
            LosslessPolicy.SwapProof.PROVED,
            proof(buffered = 63_500, position = 61_000),
        )
    }

    @Test
    fun `measured depth past tier uses file depth only`() {
        // Unknown (Float32 carrier nulled) never contradicts.
        assertFalse(LosslessPolicy.measuredDepthPastTier(null, false))
        assertFalse(LosslessPolicy.measuredDepthPastTier(16, false))
        // Genuine 24-bit file under plain Lossless contradicts.
        assertTrue(LosslessPolicy.measuredDepthPastTier(24, false))
        assertFalse(LosslessPolicy.measuredDepthPastTier(24, true))
    }

    @Test
    fun `source pin kept on continuation and gated fresh open`() {
        // Continuation always keeps the pin, even gate-closed:
        // one cache entry never mixes two renditions.
        assertTrue(
            LosslessPolicy.servePinnedSourceStream(
                positionMs = 500_000, pinLossless = true,
                pinAtmos = false, losslessAllowed = false,
                tierAllowed = false, atmosAllowed = false,
            ),
        )
        // Fresh open: lossless pin dropped on capped tier.
        assertFalse(
            LosslessPolicy.servePinnedSourceStream(
                positionMs = 0, pinLossless = true,
                pinAtmos = false, losslessAllowed = false,
                tierAllowed = true, atmosAllowed = false,
            ),
        )
        // Fresh open: lossy pin served instantly.
        assertTrue(
            LosslessPolicy.servePinnedSourceStream(
                positionMs = 0, pinLossless = false,
                pinAtmos = false, losslessAllowed = false,
                tierAllowed = false, atmosAllowed = false,
            ),
        )
    }

    @Test
    fun `audible cut reverts are budgeted per round`() = runBlocking {
        val candidates = (1..5).map {
            SourceStream(
                "https://x/c$it.flac",
                StreamFormat(codec = "flac", bitDepth = 16),
            )
        }
        val tried = mutableListOf<String>()
        val swapped = QualityUpgrade.tryUpgradeCandidates(
            candidates,
        ) { candidate ->
            tried += candidate.url
            QualityUpgrade.CandidateOutcome.CUT_REVERTED to
                "replacement stalled"
        }
        assertNull(swapped)
        assertEquals(
            LosslessPolicy.MAX_AUDIBLE_CUT_REVERTS, tried.size,
        )
    }

    @Test
    fun `gate reason never masks tier behind not validated`() {
        val reason = LosslessPolicy.losslessGateClosedReason(
            metered = true,
            wifiTier = com.music.bitchord.data.settings.AudioQuality.LOSSLESS,
            cellularTier = com.music.bitchord.data.settings.AudioQuality.HIGH,
            effectiveTier = com.music.bitchord.data.settings.AudioQuality.HIGH,
            losslessStreamingEnabled = true,
            manualOfflineMode = false,
            internetValidated = false,
        )
        assertEquals(
            "Fallback reason: network metered: mobile tier High; " +
                "network not validated; lossless bypassed",
            reason,
        )
    }
}
