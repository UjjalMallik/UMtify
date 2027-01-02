package com.music.bitchord

import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.extensions.AudioStream
import com.music.bitchord.extensions.DownloadFile
import com.music.bitchord.data.NerdStats
import com.music.bitchord.extensions.DownloadQuery
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.playback.QualityUpgrade
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lossless streaming unification, instant-start progressive upgrade,
 * network gating, extension selection and the Audio quality screen.
 */
class LosslessStreamingUpgradeTest {

    private fun flac(
        url: String,
        bitDepth: Int = 16,
        sampleRateHz: Int = 44_100,
        sourceName: String? = null,
    ) = SourceStream(
        url = url,
        format = StreamFormat(codec = "flac", bitDepth = bitDepth, sampleRateHz = sampleRateHz),
        sourceName = sourceName,
    )

    private fun candidate(
        stream: SourceStream,
        rank: Int,
        enabled: Boolean = true,
    ) = LosslessPolicy.Candidate(stream, rank, enabled)

    // ---- 4. Network gating -------------------------------------------

    @Test
    fun `wifi lossless with streaming on allows lossless, mobile high never does`() {
        assertTrue(LosslessPolicy.losslessAllowed(AudioQuality.LOSSLESS, true))
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.LOSSLESS, false))
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.HIGH, true))
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.MEDIUM, true))
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.LOW, true))
    }

    @Test
    fun `active network ceiling drives the resolver gate and request`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val streaming = AppSettings.enableLosslessStreaming.value
        val ceiling = AppSettings.streamCeilingOverride.value
        try {
            AppSettings.streamCeilingOverride.value = null
            AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
            AppSettings.audioQualityCellular.value = AudioQuality.HIGH
            AppSettings.enableLosslessStreaming.value = true

            AppSettings.meteredConnection.value = false
            assertTrue(SourceResolver.losslessAllowedNow())
            assertTrue(SourceResolver.requestForNow() is StreamRequest.Lossless)

            // Mobile data = High: every lossless source bypassed.
            AppSettings.meteredConnection.value = true
            assertFalse(SourceResolver.losslessAllowedNow())
            assertFalse(SourceResolver.requestForNow() is StreamRequest.Lossless)

            // Lossless ceiling but the streaming switch explicitly off.
            AppSettings.meteredConnection.value = false
            AppSettings.enableLosslessStreaming.value = false
            assertFalse(SourceResolver.losslessAllowedNow())
            assertFalse(SourceResolver.requestForNow() is StreamRequest.Lossless)
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.enableLosslessStreaming.value = streaming
            AppSettings.streamCeilingOverride.value = ceiling
        }
    }

    @Test
    fun `playback resolver returns nothing lossless on mobile high`() = runBlocking {
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val streaming = AppSettings.enableLosslessStreaming.value
        try {
            AppSettings.audioQualityCellular.value = AudioQuality.HIGH
            AppSettings.meteredConnection.value = true
            AppSettings.enableLosslessStreaming.value = true
            val target = TrackMatcher.Target(title = "Tu Meri", artist = "Vishal Dadlani")
            assertTrue(
                SourceResolver.resolveLosslessCandidates(target, timeoutMs = 100).isEmpty(),
            )
            assertNull(
                SourceResolver.raceTopPlaybackSources(
                    target, wantsDolbyAtmos = false, wantsLossless = true, timeoutMs = 100,
                ),
            )
        } finally {
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.enableLosslessStreaming.value = streaming
        }
    }

    // ---- 2. Instant-start progressive upgrade budget / settle --------

    @Test
    fun `upgrade budget is floored at eighteen seconds`() {
        assertEquals(18_000L, LosslessPolicy.upgradeBudgetMs(4_000L))
        assertEquals(18_000L, LosslessPolicy.upgradeBudgetMs(10_000L))
        assertEquals(18_000L, LosslessPolicy.upgradeBudgetMs(12_000L))
        assertEquals(18_000L, LosslessPolicy.upgradeBudgetMs(15_000L))
        assertEquals(20_000L, LosslessPolicy.upgradeBudgetMs(20_000L))
    }

    @Test
    fun `ready lossless is not held hostage by a slow hi-res answer`() {
        val cd = candidate(flac("https://x/cd.flac", 16), rank = 1)
        // 16-bit in hand, Hi-Res preferred: grace, then settle.
        assertFalse(LosslessPolicy.maySettle(cd, false, true, 1_000L, true))
        assertTrue(
            LosslessPolicy.maySettle(
                cd, false, true, LosslessPolicy.PREFERRED_TIER_GRACE_MS, true,
            ),
        )
        // Preferred tier in hand: only source-order grace.
        val hiRes = candidate(flac("https://x/hi.flac", 24, 96_000), rank = 2)
        assertFalse(LosslessPolicy.maySettle(hiRes, false, true, 100L, true))
        assertTrue(
            LosslessPolicy.maySettle(
                hiRes, false, true, LosslessPolicy.SOURCE_ORDER_GRACE_MS, true,
            ),
        )
        assertTrue(LosslessPolicy.maySettle(hiRes, false, true, 0L, false))
        // 16-bit settles immediately once no Hi-Res provider is left.
        assertTrue(
            LosslessPolicy.maySettle(
                cd, false, true, 0L, true, preferredTierStillPossible = false,
            ),
        )
        assertTrue(LosslessPolicy.PREFERRED_TIER_GRACE_MS <= 1_500L)
        // Lossy only never settles the lossless search early.
        val aac = candidate(
            SourceStream("https://x/a.m4a", StreamFormat(codec = "aac", kbps = 320)),
            rank = 3,
        )
        assertFalse(LosslessPolicy.maySettle(aac, false, true, 60_000L, false))
        assertFalse(LosslessPolicy.maySettle(null, false, true, 60_000L, false))
    }

    @Test
    fun `skip cancels the previous track search and never marks it answered`() {
        val stale = CompletableDeferred<SourceStream?>()
        val current = CompletableDeferred<SourceStream?>()
        QualityUpgrade.registerPendingForTest("stale-track", stale)
        QualityUpgrade.registerPendingForTest("current-track", current)
        try {
            QualityUpgrade.cancelPendingExcept("current-track")
            assertTrue(stale.isCancelled)
            assertFalse(current.isCancelled)
            assertFalse(QualityUpgrade.isPending("stale-track"))
            assertTrue(QualityUpgrade.isPending("current-track"))
            assertFalse(QualityUpgrade.hasAnsweredFor("stale-track"))
        } finally {
            QualityUpgrade.cancelPending("current-track")
        }
    }

    // ---- 3. Best healthy enabled extension selection -----------------

    @Test
    fun `disabled sources are excluded even when hi-res and first`() {
        val best = LosslessPolicy.best(
            listOf(
                candidate(flac("https://x/off.flac", 24, 192_000), rank = 0, enabled = false),
                candidate(flac("https://x/on.flac", 16), rank = 5),
            ),
            wantsAtmos = false,
            prefersHiRes = true,
        )
        assertEquals("https://x/on.flac", best?.stream?.url)
    }

    @Test
    fun `hi-res wins when preferred, cd wins when lossless tier selected`() {
        val cd = candidate(flac("https://x/cd.flac", 16), rank = 0)
        val hiRes = candidate(flac("https://x/hi.flac", 24, 96_000), rank = 1)
        assertEquals(
            "https://x/hi.flac",
            LosslessPolicy.best(listOf(cd, hiRes), false, prefersHiRes = true)?.stream?.url,
        )
        assertEquals(
            "https://x/cd.flac",
            LosslessPolicy.best(listOf(cd, hiRes), false, prefersHiRes = false)?.stream?.url,
        )
        // Strict cap: plain Lossless never takes 24-bit, even when it
        // is the only lossless on offer (16-bit fallback or lossy).
        assertNull(LosslessPolicy.best(listOf(hiRes), false, prefersHiRes = false))
    }

    @Test
    fun `source order breaks same-tier ties`() {
        val best = LosslessPolicy.best(
            listOf(
                candidate(flac("https://x/deezer.flac", 24, 96_000, "Deezer"), rank = 2),
                candidate(flac("https://x/qobuz.flac", 24, 96_000, "Qobuz"), rank = 1),
                candidate(flac("https://x/lossless.flac", 24, 96_000, "Lossless FLAC"), rank = 0),
            ),
            wantsAtmos = false,
            prefersHiRes = true,
        )
        assertEquals("Lossless FLAC", best?.stream?.sourceName)
    }

    @Test
    fun `probe 403 is inconclusive, only definitive answers reject`() {
        // Signed FLAC CDNs refuse bare probes they serve to the
        // player; 401/403 must not discard a working candidate.
        assertEquals(
            LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
            LosslessPolicy.probeVerdict(403, "audio/flac", claimsLossless = true),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
            LosslessPolicy.probeVerdict(401, null, claimsLossless = true),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
            LosslessPolicy.probeVerdict(405, null, claimsLossless = true),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(404, null),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(410, null),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(200, "audio/mpeg", claimsLossless = true),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(200, "text/html; charset=utf-8"),
        )
        // Ogg-FLAC: audio/ogg only rejects a non-lossless claim.
        assertEquals(
            LosslessPolicy.ProbeVerdict.PLAYABLE,
            LosslessPolicy.probeVerdict(206, "audio/ogg", claimsLossless = true),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(206, "audio/ogg", claimsLossless = false),
        )
        // 200 (range ignored) and octet-stream are playable.
        assertEquals(
            LosslessPolicy.ProbeVerdict.PLAYABLE,
            LosslessPolicy.probeVerdict(200, "application/octet-stream", claimsLossless = true),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.PLAYABLE,
            LosslessPolicy.probeVerdict(206, "audio/flac"),
        )
        // Timeout / 5xx prove nothing; the audition decides.
        assertEquals(
            LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
            LosslessPolicy.probeVerdict(null, null),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
            LosslessPolicy.probeVerdict(503, null),
        )
        // The reason is exact and surfaced, never silent.
        assertTrue(
            LosslessPolicy.probeReason(403, "audio/flac", true, "Qobuz")
                .contains("Qobuz probe HTTP 403"),
        )
        // Fallback: rejecting the 404 candidate leaves the healthy one.
        val rejected = candidate(flac("https://x/dead.flac", 24, 96_000), rank = 0)
        val healthy = candidate(flac("https://x/live.flac", 16), rank = 1)
        val survivors = listOf(rejected, healthy).filter {
            LosslessPolicy.probeVerdict(
                if (it.stream.url.contains("dead")) 404 else 206,
                "audio/flac",
                claimsLossless = true,
            ) != LosslessPolicy.ProbeVerdict.REJECTED
        }
        assertEquals(
            "https://x/live.flac",
            LosslessPolicy.best(survivors, false, prefersHiRes = true)?.stream?.url,
        )
    }

    @Test
    fun `probe uses the original url first, https only as retry`() {
        val http = flac("http://cdn.example/track.flac?sig=1")
        assertEquals(
            listOf(
                "http://cdn.example/track.flac?sig=1",
                "https://cdn.example/track.flac?sig=1",
            ),
            SourceResolver.probeUrls(http),
        )
        val https = flac("https://cdn.example/track.flac?sig=1")
        assertEquals(listOf(https.url), SourceResolver.probeUrls(https))
    }

    @Test
    fun `download hook quality is a contract value at both tiers`() {
        assertEquals("hi-res", LosslessPolicy.downloadHookQuality(prefersHiRes = true))
        assertEquals("cd", LosslessPolicy.downloadHookQuality(prefersHiRes = false))
        assertTrue(LosslessPolicy.downloadHookQuality(true) in DownloadQuery.QUALITIES)
        assertTrue(LosslessPolicy.downloadHookQuality(false) in DownloadQuery.QUALITIES)
    }

    @Test
    fun `extension hooks are sub-budgeted download first`() {
        // Login-free walk fit: the download hook (the lossless
        // hunt) gets four fifths; the audio hook's duplicate walk
        // keeps a short reserve and may still spend idle deadline.
        assertEquals(
            12_000L to 3_000L,
            LosslessPolicy.hookBudgets(15_000L, true, true),
        )
        assertEquals(
            8_000L to 2_000L,
            LosslessPolicy.hookBudgets(10_000L, true, true),
        )
        assertEquals(
            9_600L to 2_400L,
            LosslessPolicy.hookBudgets(12_000L, true, true),
        )
        assertEquals(18_000L, LosslessPolicy.upgradeBudgetMs(4_000L))
        // A lone hook gets the full budget.
        assertEquals(10_000L to 0L, LosslessPolicy.hookBudgets(10_000L, false, true))
        assertEquals(0L to 10_000L, LosslessPolicy.hookBudgets(10_000L, true, false))
    }

    @Test
    fun `audio hook may spend idle deadline but never past it`() {
        // Download hook answered in 1s of a 12s search: the audio
        // hook gets the idle remainder up to its ceiling, not the
        // old 4,000ms reserve with seconds unused.
        assertEquals(
            8_000L,
            LosslessPolicy.audioHookBudgetMs(reservedMs = 4_000L, remainingMs = 11_000L),
        )
        // Download hook used its share: only the remainder is left.
        assertEquals(
            4_000L,
            LosslessPolicy.audioHookBudgetMs(reservedMs = 4_000L, remainingMs = 4_000L),
        )
        // Deadline exhausted: nothing, never negative.
        assertEquals(
            0L,
            LosslessPolicy.audioHookBudgetMs(reservedMs = 4_000L, remainingMs = 0L),
        )
        // Stage 3 hi-res-only keeps the short reserved tail.
        assertEquals(
            2_000L,
            LosslessPolicy.audioHookBudgetMs(
                reservedMs = 2_000L, remainingMs = 9_000L, hiResOnly = true,
            ),
        )
    }

    @Test
    fun `download hook candidates deliver without waiting for the audio hook`() = runBlocking {
        val delivered = mutableListOf<String>()
        val job = async {
            SourceResolver.deliverHooksInOrder(
                downloadHook = { listOf(flac("https://x/dl.flac", sourceName = "Qobuz")) },
                audioHook = {
                    delay(10_000L)
                    listOf(flac("https://x/audio.flac"))
                },
                emit = { streams -> delivered += streams.map { it.url } },
            )
        }
        // The FLAC is delivered while the audio hook is still running.
        withTimeout(2_000L) {
            while (delivered.isEmpty()) delay(10L)
        }
        assertEquals(listOf("https://x/dl.flac"), delivered)
        assertTrue(job.isActive)
        job.cancel()
    }

    @Test
    fun `deadline accounting gives a late candidate its full audition`() {
        // One hard 75s Stage 2 cap over search + probes + auditions
        // + retries (30s audition allowance per candidate): the
        // phases no longer stack past the cap.
        assertEquals(75_000L, LosslessPolicy.STAGE2_TOTAL_BUDGET_MS)
        assertEquals(30_000L, LosslessPolicy.AUDITION_TIMEOUT_MS)
        assertTrue(LosslessPolicy.PROBE_TIMEOUT_MS <= 6_000L)
        assertEquals(
            LosslessPolicy.STAGE2_TOTAL_BUDGET_MS,
            LosslessPolicy.upgradeJobBudgetMs(10_000L, 25_000L),
        )
        assertEquals(
            LosslessPolicy.STAGE2_TOTAL_BUDGET_MS,
            LosslessPolicy.upgradeJobBudgetMs(15_000L, LosslessPolicy.AUDITION_TIMEOUT_MS),
        )
        // Slow-link load proof: 2s ahead of live (or 4s from the
        // swap point) with real bytes swaps; no 8-12s prebuffer
        // or megabyte proof may keep lossy playing.
        assertTrue(LosslessPolicy.auditionReady(73_000L, 60_000L, 71_000L, 300_000L))
        assertTrue(LosslessPolicy.auditionReady(64_000L, 60_000L, 71_000L, 300_000L))
        assertFalse(LosslessPolicy.auditionReady(73_000L, 60_000L, 71_000L, 10_000L))
        assertFalse(LosslessPolicy.auditionReady(61_000L, 60_000L, 71_000L, 300_000L))
        // Cap arithmetic: remaining shrinks to zero, retries that
        // cannot fit inside it are refused.
        assertEquals(75_000L, LosslessPolicy.stage2RemainingMs(1_000L, 1_000L))
        assertEquals(0L, LosslessPolicy.stage2RemainingMs(1_000L, 77_000L))
        assertTrue(LosslessPolicy.retryFitsWithinCap(0L, 10_000L, 2_500L))
        assertFalse(LosslessPolicy.retryFitsWithinCap(0L, 73_000L, 2_500L))
        // Probe never runs past the search deadline; at/past it, skipped.
        assertEquals(2_000L, LosslessPolicy.probeTimeoutMs(10_000L, 0L))
        assertEquals(500L, LosslessPolicy.probeTimeoutMs(10_000L, 9_500L))
        assertEquals(0L, LosslessPolicy.probeTimeoutMs(10_000L, 10_500L))
        assertEquals(0L, LosslessPolicy.remainingMs(10_000L, 11_000L))
        // Stage 2 load window: a link sustaining just over realtime
        // for a 16-bit file swaps in; a sub-realtime link falls
        // through to the next candidate instead of rebuffering.
        assertTrue(
            LosslessPolicy.stage3ThroughputOk(
                bytesLoaded = 1_800_000L, elapsedMs = 8_000L,
                bufferedAdvanceMs = 8_600L, requiredKbps = 1_411,
                headroom = LosslessPolicy.STAGE2_THROUGHPUT_HEADROOM,
            ),
        )
        assertFalse(
            LosslessPolicy.stage3ThroughputOk(
                bytesLoaded = 900_000L, elapsedMs = 8_000L,
                bufferedAdvanceMs = 5_000L, requiredKbps = 1_411,
                headroom = LosslessPolicy.STAGE2_THROUGHPUT_HEADROOM,
            ),
        )
    }

    @Test
    fun `audition stall needs first byte then ten seconds without progress`() {
        // Slow TTFB: no first byte for 29s of the 30s window is
        // bounded by the window, never by the stall detector.
        assertFalse(LosslessPolicy.auditionStalled(null, 0L, 29_000L))
        assertFalse(LosslessPolicy.auditionStalled(null, 0L, 30_000L))
        // Bursty delivery: progress 9.999s ago keeps it alive.
        assertFalse(
            LosslessPolicy.auditionStalled(
                firstByteAtMs = 1_000L,
                lastProgressAtMs = 20_000L,
                nowMs = 29_999L,
            ),
        )
        // First byte arrived, then a full 10s of no progress.
        assertTrue(
            LosslessPolicy.auditionStalled(
                firstByteAtMs = 1_000L,
                lastProgressAtMs = 20_000L,
                nowMs = 30_000L,
            ),
        )
        assertEquals(10_000L, LosslessPolicy.AUDITION_STALL_MS)
        // Header warm is capped outside the audition window and
        // can never eat it: 4s of a 30s audition, a quarter of a
        // shorter Stage 3 allowance.
        assertEquals(4_000L, LosslessPolicy.headerWarmTimeoutMs(30_000L))
        assertEquals(2_000L, LosslessPolicy.headerWarmTimeoutMs(8_000L))
        assertTrue(
            LosslessPolicy.headerWarmTimeoutMs(30_000L) <
                LosslessPolicy.AUDITION_TIMEOUT_MS,
        )
        // Warm cap plus audition fits the remaining Stage 2 cap:
        // 34s left still buys the full 30s window (+4s warm),
        // 10s left buys 8s (+2s warm), never past the cap.
        assertEquals(30_000L, LosslessPolicy.auditionTimeoutWithinCap(75_000L))
        assertEquals(30_000L, LosslessPolicy.auditionTimeoutWithinCap(34_000L))
        assertEquals(16_000L, LosslessPolicy.auditionTimeoutWithinCap(20_000L))
        assertEquals(8_000L, LosslessPolicy.auditionTimeoutWithinCap(10_000L))
    }

    @Test
    fun `range ignoring warm and audition share one slice`() {
        // 30s slice: fill capped at 25s, 5s proof reserve left;
        // never the old warm 30s plus audition 30s.
        assertEquals(
            25_000L,
            LosslessPolicy.rangeIgnoringWarmTimeoutMs(30_000L),
        )
        assertEquals(
            5_000L,
            LosslessPolicy.rangeIgnoringAuditionReserveMs(30_000L),
        )
        // Discard-settle already spent comes out of the fill.
        assertEquals(
            23_000L,
            LosslessPolicy.rangeIgnoringWarmTimeoutMs(30_000L, 2_000L),
        )
        // Fill spent the cap: exactly the reserve remains.
        assertEquals(
            5_000L,
            LosslessPolicy.auditionLeftAfterWarmMs(
                sliceMs = 30_000L, spentMs = 25_000L,
                rangeIgnoring = true,
            ),
        )
        // Fill finished early: the unused fill time is the
        // audition's, still inside the one slice.
        assertEquals(
            22_000L,
            LosslessPolicy.auditionLeftAfterWarmMs(
                sliceMs = 30_000L, spentMs = 8_000L,
                rangeIgnoring = true,
            ),
        )
        // Short slice keeps a proof reserve; no fill fits once
        // the reserve is all that is left.
        assertEquals(
            6_667L,
            LosslessPolicy.rangeIgnoringWarmTimeoutMs(10_000L),
        )
        assertEquals(
            0L,
            LosslessPolicy.rangeIgnoringWarmTimeoutMs(10_000L, 7_000L),
        )
        // Ordinary header warm spends from its held-back reserve,
        // not the audition window; only the excess is charged.
        assertEquals(
            30_000L,
            LosslessPolicy.auditionLeftAfterWarmMs(
                sliceMs = 30_000L, spentMs = 4_000L,
                rangeIgnoring = false,
            ),
        )
        assertEquals(
            28_000L,
            LosslessPolicy.auditionLeftAfterWarmMs(
                sliceMs = 30_000L, spentMs = 6_000L,
                rangeIgnoring = false,
            ),
        )
    }

    @Test
    fun `discard settle budget outlasts a release without eating the slice`() {
        assertEquals(2_000L, LosslessPolicy.discardSettleBudgetMs(30_000L))
        assertEquals(1_000L, LosslessPolicy.discardSettleBudgetMs(10_000L))
        // Floor still beats the old 3x150ms give-up.
        assertEquals(450L, LosslessPolicy.discardSettleBudgetMs(3_000L))
    }

    @Test
    fun `contiguous fill counted and projected at its measured rate`() {
        // Prefix already past the swap point: counted, proceed.
        assertTrue(
            LosslessPolicy.rangeIgnoringFillCanReachSwap(
                prefixBytes = 6_000_000L, swapBytes = 5_000_000L,
                fillElapsedMs = 25_000L, auditionLeftMs = 5_000L,
            ),
        )
        // Halfway in 10s: the missing half needs another 10s,
        // more than the 5s reserve -- fail fast, do not skip-burn.
        assertFalse(
            LosslessPolicy.rangeIgnoringFillCanReachSwap(
                prefixBytes = 2_500_000L, swapBytes = 5_000_000L,
                fillElapsedMs = 10_000L, auditionLeftMs = 5_000L,
            ),
        )
        // Nearly there at a fast measured rate: fits the reserve.
        assertTrue(
            LosslessPolicy.rangeIgnoringFillCanReachSwap(
                prefixBytes = 4_500_000L, swapBytes = 5_000_000L,
                fillElapsedMs = 5_000L, auditionLeftMs = 5_000L,
            ),
        )
        // Nothing delivered: no rate to project, cannot reach.
        assertFalse(
            LosslessPolicy.rangeIgnoringFillCanReachSwap(
                prefixBytes = 0L, swapBytes = 5_000_000L,
                fillElapsedMs = 25_000L, auditionLeftMs = 5_000L,
            ),
        )
        // Unstated rate: no swap estimate, audition is the proof.
        assertTrue(
            LosslessPolicy.rangeIgnoringFillCanReachSwap(
                prefixBytes = 262_144L, swapBytes = 0L,
                fillElapsedMs = 4_000L, auditionLeftMs = 5_000L,
            ),
        )
    }

    @Test
    fun `skip burn suspected only when bytes outrun buffered progress`() {
        fun suspected(
            bytesLoaded: Long,
            bufferedToMs: Long = 0L,
            kbps: Int = 1_000,
            lastBufferedProgressAtMs: Long = 0L,
            nowMs: Long = 10_000L,
        ) = LosslessPolicy.auditionSkipBurnSuspected(
            bytesLoaded = bytesLoaded,
            bufferedToMs = bufferedToMs,
            swapPointMs = 43_000L,
            kbps = kbps,
            firstByteAtMs = 0L,
            lastBufferedProgressAtMs = lastBufferedProgressAtMs,
            nowMs = nowMs,
        )
        // Megabytes discarded, buffered stuck a full stall
        // allowance: the unnoted range-ignoring shape.
        assertTrue(suspected(bytesLoaded = 6_000_000L))
        // Same bytes but buffered recently moved: still loading.
        assertFalse(
            suspected(
                bytesLoaded = 6_000_000L,
                lastBufferedProgressAtMs = 9_000L,
            ),
        )
        // Header-scale bytes with buffered stuck: a slow parse,
        // not a skip burn.
        assertFalse(suspected(bytesLoaded = 500_000L))
        // Buffered well past the swap point: the load proof, not
        // a burn, however many bytes arrived.
        assertFalse(
            suspected(bytesLoaded = 6_000_000L, bufferedToMs = 50_000L),
        )
        // Unstated rate needs a larger absolute excess.
        assertFalse(
            suspected(bytesLoaded = 4_000_000L, kbps = Int.MAX_VALUE),
        )
        assertTrue(
            suspected(bytesLoaded = 8_000_000L, kbps = Int.MAX_VALUE),
        )
    }

    @Test
    fun `gate closed reason names metered tier switch and validation exactly`() {
        fun reason(
            metered: Boolean? = false,
            wifi: AudioQuality = AudioQuality.LOSSLESS,
            cellular: AudioQuality = AudioQuality.HIGH,
            effective: AudioQuality = AudioQuality.LOSSLESS,
            streaming: Boolean = true,
            manualOffline: Boolean = false,
            validated: Boolean = true,
        ) = LosslessPolicy.losslessGateClosedReason(
            metered, wifi, cellular, effective, streaming,
            manualOffline, validated,
        )
        // Gate open: no reason.
        assertNull(reason())
        // Metered reads the mobile tier, honestly labelled
        // metered — never a Wi-Fi-transport bypass of the cap.
        assertEquals(
            "Fallback reason: network metered: mobile tier High; " +
                "lossless bypassed",
            reason(metered = true, effective = AudioQuality.HIGH),
        )
        // Unmetered reads the Wi-Fi tier.
        assertEquals(
            "Fallback reason: network unmetered: Wi-Fi tier High; " +
                "lossless bypassed",
            reason(wifi = AudioQuality.HIGH, effective = AudioQuality.HIGH),
        )
        // Lossless ceiling but the streaming switch off.
        assertEquals(
            "Fallback reason: Lossless streaming is off; lossless bypassed",
            reason(streaming = false),
        )
        // Both closed facts named in one line.
        assertEquals(
            "Fallback reason: network metered: mobile tier High; " +
                "Lossless streaming is off; lossless bypassed",
            reason(
                metered = true,
                effective = AudioQuality.HIGH,
                streaming = false,
            ),
        )
        // Manual Offline Mode names itself and wins. An
        // unvalidated network alone does NOT close the gate
        // (probe false-negative while audio streams).
        assertNull(reason(validated = false))
        assertEquals(
            "Fallback reason: Offline Mode is on; lossless bypassed",
            reason(validated = false, manualOffline = true),
        )
        assertEquals(
            "Fallback reason: Offline Mode is on; lossless bypassed",
            reason(manualOffline = true),
        )
        // Temporary stream ceiling over a Lossless tier.
        assertEquals(
            "Fallback reason: stream ceiling capped at High; " +
                "lossless bypassed",
            reason(effective = AudioQuality.HIGH),
        )
    }

    @Test
    fun `app settings assembles the metered gate reason from live flows`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val streaming = AppSettings.enableLosslessStreaming.value
        val ceiling = AppSettings.streamCeilingOverride.value
        val validated = AppSettings.internetAvailable.value
        val manualOffline = AppSettings.isManualOfflineMode.value
        try {
            AppSettings.streamCeilingOverride.value = null
            AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
            AppSettings.audioQualityCellular.value = AudioQuality.HIGH
            AppSettings.enableLosslessStreaming.value = true
            AppSettings.internetAvailable.value = true
            AppSettings.isManualOfflineMode.value = false
            AppSettings.meteredConnection.value = true
            assertEquals(
                "Fallback reason: network metered: mobile tier High; " +
                    "lossless bypassed",
                AppSettings.losslessGateClosedReason(),
            )
            AppSettings.meteredConnection.value = false
            assertNull(AppSettings.losslessGateClosedReason())
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.enableLosslessStreaming.value = streaming
            AppSettings.streamCeilingOverride.value = ceiling
            AppSettings.internetAvailable.value = validated
            AppSettings.isManualOfflineMode.value = manualOffline
        }
    }

    @Test
    fun `source backed uri shape and forced key need no v parameter`() {
        // bitchord://source?s=jiosaavn&t=abc123&n=... — Stage 2
        // eligible with no v anywhere.
        assertTrue(
            QualityUpgrade.isUpgradeableUriShape(
                authority = "source",
                videoId = null,
                sourceConfigId = "jiosaavn",
                sourceTrackId = "abc123",
                pickedMix = null,
                isVideo = false,
                handAsked = false,
            ),
        )
        assertEquals(
            "src:jiosaavn::abc123",
            QualityUpgrade.upgradeMediaId(null, "jiosaavn", "abc123"),
        )
        // Watch URI still keys on v; incomplete source URI and
        // videos are refused; a picked addon row stays strict
        // unless the listener asked by hand.
        assertEquals(
            "vid123",
            QualityUpgrade.upgradeMediaId("vid123", "jiosaavn", "abc123"),
        )
        assertNull(QualityUpgrade.upgradeMediaId(null, "jiosaavn", null))
        assertFalse(
            QualityUpgrade.isUpgradeableUriShape(
                "source", null, "jiosaavn", null, null,
                isVideo = false, handAsked = false,
            ),
        )
        assertFalse(
            QualityUpgrade.isUpgradeableUriShape(
                "source", null, "jiosaavn", "abc123", pickedMix = "stereo",
                isVideo = false, handAsked = false,
            ),
        )
        assertTrue(
            QualityUpgrade.isUpgradeableUriShape(
                "source", null, "jiosaavn", "abc123", pickedMix = "stereo",
                isVideo = false, handAsked = true,
            ),
        )
        assertFalse(
            QualityUpgrade.isUpgradeableUriShape(
                "watch", "vid123", null, null, null,
                isVideo = true, handAsked = false,
            ),
        )
    }

    @Test
    fun `source backed pending track reaches the unified hunt`() = runBlocking {
        // The resolver trigger marks a source-backed lossy stream
        // pending under its src: media id; the hunt that follows
        // is the same candidate search the watch path uses, so
        // extensions are reachable for it.
        val mediaId = "src:jiosaavn::abc123"
        var searches = 0
        QualityUpgrade.candidateSearchForTest = { _, playing, servedBy ->
            searches++
            assertEquals(320, playing?.kbps)
            assertEquals("jiosaavn", servedBy)
            listOf(flac("https://x/qobuz.flac", sourceName = "Qobuz"))
        }
        try {
            QualityUpgrade.registerPendingForTest(
                mediaId,
                CompletableDeferred<SourceStream?>().apply { complete(null) },
                playing = StreamFormat(codec = "aac", kbps = 320),
                servedBy = "jiosaavn",
            )
            val found = QualityUpgrade.lookAgainCandidates(mediaId, 200)
            assertEquals(1, searches)
            assertEquals("https://x/qobuz.flac", found.firstOrNull()?.url)
        } finally {
            QualityUpgrade.candidateSearchForTest = null
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `codec spelling and inference never read flac as lossy`() {
        assertEquals(true, StreamFormat(codec = "FLAC").isLossless)
        assertEquals(true, StreamFormat(codec = "audio/flac").isLossless)
        assertEquals(true, StreamFormat(codec = " flac ").isLossless)
        assertEquals(false, StreamFormat(codec = "AAC").isLossless)

        val target = TrackMatcher.Target(title = "T", artist = "A", durationSec = 200)
        val ext = extension("Lossless FLAC")
        fun audioCodec(stream: AudioStream) =
            SourceResolver.extensionAudioCandidate(ext, stream, target)?.format?.codec
        // Missing codec, FLAC URL (the sheet inferred this; playback defaulted aac).
        assertEquals(
            "flac",
            audioCodec(AudioStream("https://x/t.flac?sig=1", emptyMap(), null, 200_000, title = "T", artist = "A")),
        )
        assertEquals(
            "flac",
            audioCodec(AudioStream("https://x/stream?id=1", emptyMap(), "audio/flac", 200_000, title = "T", artist = "A")),
        )
        assertEquals(
            "flac",
            audioCodec(
                AudioStream("https://x/stream?id=1", emptyMap(), null, 200_000, codec = "FLAC", title = "T", artist = "A"),
            ),
        )
        // Stated depth alone is claimed-lossless, never stamped FLAC.
        assertEquals(
            "lossless",
            audioCodec(
                AudioStream(
                    "https://x/stream?id=1", emptyMap(), null, 200_000, bitDepth = 16, title = "T", artist = "A",
                ),
            ),
        )
        assertEquals(
            "aac",
            audioCodec(AudioStream("https://x/stream?id=1", emptyMap(), "audio/mp4", 200_000, title = "T", artist = "A")),
        )
    }

    @Test
    fun `in-flight null falls through to a fresh search instead of settling`() = runBlocking {
        val mediaId = "retry-inflight-null"
        val playing = StreamFormat(codec = "aac", kbps = 320)
        var searches = 0
        QualityUpgrade.candidateSearchForTest = { _, _, _ ->
            searches++
            listOf(flac("https://x/fresh.flac", sourceName = "Qobuz"))
        }
        try {
            QualityUpgrade.registerPendingForTest(
                mediaId,
                CompletableDeferred<SourceStream?>().apply { complete(null) },
                playing = playing,
            )
            val found = QualityUpgrade.lookAgainCandidates(mediaId, 200)
            assertEquals(1, searches)
            assertEquals("https://x/fresh.flac", found.firstOrNull()?.url)
            assertFalse(QualityUpgrade.hasAnsweredFor(mediaId))
        } finally {
            QualityUpgrade.candidateSearchForTest = null
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `empty searches retry with backoff and settle only when attempts exhaust`() = runBlocking {
        val mediaId = "retry-exhaust"
        var searches = 0
        QualityUpgrade.candidateSearchForTest = { _, _, _ -> searches++; emptyList() }
        try {
            QualityUpgrade.registerPendingForTest(
                mediaId,
                CompletableDeferred<SourceStream?>().apply { complete(null) },
                playing = StreamFormat(codec = "aac", kbps = 320),
            )
            // Attempt 1: fresh search, empty -> retry scheduled, not answered.
            assertTrue(QualityUpgrade.lookAgainCandidates(mediaId, 200).isEmpty())
            assertEquals(1, searches)
            assertFalse(QualityUpgrade.hasAnsweredFor(mediaId))
            assertTrue(QualityUpgrade.isPending(mediaId))
            assertFalse("backoff gates the sampler", QualityUpgrade.retryDue(mediaId))
            assertTrue(
                NerdStats.losslessUpgradeStatusFor(mediaId)
                    ?.startsWith("Fallback reason:") == true,
            )
            // Not due: no search runs.
            assertTrue(QualityUpgrade.lookAgainCandidates(mediaId, 200).isEmpty())
            assertEquals(1, searches)
            // Attempts 2 and 3, then settled.
            QualityUpgrade.makeRetryDueForTest(mediaId)
            assertTrue(QualityUpgrade.lookAgainCandidates(mediaId, 200).isEmpty())
            assertFalse(QualityUpgrade.hasAnsweredFor(mediaId))
            QualityUpgrade.makeRetryDueForTest(mediaId)
            assertTrue(QualityUpgrade.lookAgainCandidates(mediaId, 200).isEmpty())
            assertEquals(3, searches)
            assertTrue(QualityUpgrade.hasAnsweredFor(mediaId))
            assertFalse(QualityUpgrade.isPending(mediaId))
        } finally {
            QualityUpgrade.candidateSearchForTest = null
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `picker evidence re-arms a pending hunt in backoff, once per cooldown`() {
        val mediaId = "picker-rearm-pending"
        val target = TrackMatcher.Target(
            title = "Timeless", artist = "The Weeknd", durationSec = 256,
        )
        val playing = StreamFormat(codec = "aac", kbps = 320)
        try {
            QualityUpgrade.registerPendingForTest(
                mediaId,
                CompletableDeferred<SourceStream?>().apply { complete(null) },
                playing = playing,
            )
            // Pending (the backoff state the sampler used to
            // return on before ever checking the picker cache):
            // picker evidence re-arms immediately.
            assertTrue(
                QualityUpgrade.rearmStage2ForPickerCache(
                    mediaId, target, playing, "https://x/qobuz.flac",
                ),
            )
            assertTrue(QualityUpgrade.isPending(mediaId))
            assertTrue(QualityUpgrade.retryDue(mediaId))
            // Same URL again inside the cooldown: no re-arm
            // on every progress sample, and the refusal names
            // itself in Audio Pipeline instead of staying silent.
            assertFalse(
                QualityUpgrade.rearmStage2ForPickerCache(
                    mediaId, target, playing, "https://x/qobuz.flac",
                ),
            )
            assertTrue(
                NerdStats.losslessUpgradeStatusFor(mediaId)
                    ?.contains("picker-cache re-arm refused") == true &&
                    NerdStats.losslessUpgradeStatusFor(mediaId)
                        ?.contains("cooldown") == true,
            )
            // A newly listed candidate is new evidence.
            assertTrue(
                QualityUpgrade.rearmStage2ForPickerCache(
                    mediaId, target, playing, "https://x/other.flac",
                ),
            )
        } finally {
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `audition failure tries the next candidate, then schedules a retry`() = runBlocking {
        val first = flac("https://x/dead.flac", sourceName = "Deezer")
        val second = flac("https://x/live.flac", sourceName = "Qobuz")
        val tried = mutableListOf<String>()
        var failure: String? = null
        val swapped = QualityUpgrade.tryUpgradeCandidates(
            listOf(first, second),
            lastFailureReason = { failure = it },
        ) { candidate ->
            tried += candidate.url
            if (candidate == first) {
                QualityUpgrade.CandidateOutcome.AUDITION_FAILED to "HTTP 403 opening FLAC"
            } else {
                QualityUpgrade.CandidateOutcome.SWAPPED to null
            }
        }
        assertEquals(listOf(first.url, second.url), tried)
        assertEquals(second, swapped)
        assertEquals("HTTP 403 opening FLAC", failure)

        // STOPPED (skip/gate) never tries another candidate.
        tried.clear()
        val stopped = QualityUpgrade.tryUpgradeCandidates(listOf(first, second)) { candidate ->
            tried += candidate.url
            QualityUpgrade.CandidateOutcome.STOPPED to "queue moved on"
        }
        assertNull(stopped)
        assertEquals(listOf(first.url), tried)
    }

    @Test
    fun `audition order is fastest sixteen bit first, huge and hi-res last`() {
        fun sized(url: String, depth: Int, kbps: Int, source: String) =
            SourceStream(
                url = url,
                format = StreamFormat(
                    codec = "flac", bitDepth = depth,
                    sampleRateHz = 44_100, kbps = kbps,
                ),
                sourceName = source,
            )
        val hugeNetEase = sized("https://x/netease.flac", 16, 2890, "NetEase")
        val deezer = sized("https://x/deezer.flac", 16, 1411, "Deezer")
        val qobuzSmall = sized("https://x/qobuz.flac", 16, 875, "Qobuz")
        val hiRes = sized("https://x/hires.flac", 24, 1690, "Qobuz")
        val ordered = LosslessPolicy.auditionOrder(
            listOf(hiRes, hugeNetEase, deezer, qobuzSmall),
        )
        assertEquals(
            listOf(qobuzSmall, deezer, hugeNetEase, hiRes),
            ordered,
        )
    }

    @Test
    fun `both networks high never allows lossless`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val streaming = AppSettings.enableLosslessStreaming.value
        val ceiling = AppSettings.streamCeilingOverride.value
        try {
            AppSettings.streamCeilingOverride.value = null
            AppSettings.audioQualityWifi.value = AudioQuality.HIGH
            AppSettings.audioQualityCellular.value = AudioQuality.HIGH
            AppSettings.enableLosslessStreaming.value = true
            for (onMetered in listOf(false, true)) {
                AppSettings.meteredConnection.value = onMetered
                assertFalse(SourceResolver.losslessAllowedNow())
                assertFalse(SourceResolver.requestForNow() is StreamRequest.Lossless)
                // Even a FLAC a module volunteers on "best" is refused.
                assertFalse(
                    SourceResolver.gateAllows(StreamFormat(codec = "flac"), false),
                )
                assertTrue(
                    SourceResolver.gateAllows(
                        StreamFormat(codec = "aac", kbps = 320), false,
                    ),
                )
            }
            runBlocking {
                assertTrue(
                    SourceResolver.resolveLosslessCandidates(
                        TrackMatcher.Target(title = "T", artist = "A"),
                        timeoutMs = 100,
                    ).isEmpty(),
                )
            }
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.enableLosslessStreaming.value = streaming
            AppSettings.streamCeilingOverride.value = ceiling
        }
    }

    // ---- 1. Unified resolver conversion + download dedupe ------------

    private fun extension(name: String) = InstalledExtension(
        id = "audio.lossless.flac",
        manifest = Manifest(
            id = "audio.lossless.flac",
            name = name,
            version = "1.0",
            author = "test",
        ),
        grantedKeys = emptySet(),
    )

    @Test
    fun `playback and download hooks convert through the same candidate shape`() {
        val target = TrackMatcher.Target(
            title = "Tu Meri (Official Video)",
            artist = "Vishal Dadlani, Benny Dayal",
            durationSec = 258,
            album = "Bang Bang",
        )
        val info = SourceResolver.trackInfoFor(target, trackIdHint = "vid1")
        assertEquals("vid1", info.id)
        assertTrue(info.title.contains("Tu Meri"))
        assertEquals(258_000L, info.durationMs)

        val ext = extension("Lossless FLAC")
        val audio = SourceResolver.extensionAudioCandidate(
            ext,
            AudioStream(
                url = "https://x/tu-meri.flac",
                headers = emptyMap(),
                mimeType = "audio/flac",
                durationMs = 258_000,
                bitDepth = 24,
                sampleRate = 96_000,
                codec = "flac",
                source = "Qobuz",
            ),
            target,
        )
        assertEquals("flac", audio?.format?.codec)
        assertEquals(24, audio?.format?.bitDepth)
        assertEquals("Qobuz", audio?.sourceName)
        // Missing headers never abort playback: a User-Agent is supplied.
        assertTrue(audio?.headers?.keys?.any { it.equals("User-Agent", true) } == true)

        val downloads = SourceResolver.extensionDownloadCandidates(
            ext,
            listOf(
                DownloadFile(
                    url = "https://x/tu-meri.flac?sig=2",
                    manifest = null,
                    headers = emptyMap(),
                    format = "flac",
                    bitDepth = 24,
                    sampleRate = 96_000,
                    sizeHint = null,
                    provider = "Qobuz",
                    isrcMatched = false,
                    durationMs = 258_000,
                ),
                DownloadFile(
                    url = "https://x/tu-meri.m4a",
                    manifest = null,
                    headers = emptyMap(),
                    format = "m4a",
                    bitDepth = null,
                    sampleRate = null,
                    sizeHint = null,
                    provider = "Qobuz",
                    isrcMatched = false,
                    durationMs = 258_000,
                ),
            ),
            target,
        )
        assertEquals(2, downloads.size)
        assertEquals(audio?.format, downloads[0].format)
        assertEquals(audio?.sourceName, downloads[0].sourceName)
        assertTrue(
            downloads[0].headers.keys.any { it.equals("User-Agent", true) },
        )
        // No stated bitrate stays unknown on the download hook too —
        // the same shape as the playback hook — never a stamped 320.
        assertNull(downloads[1].format.kbps)
    }

    @Test
    fun `severe duration mismatch only refuses the obviously wrong recording`() {
        assertFalse(LosslessPolicy.durationSeverelyMismatched(null, 258))
        assertFalse(LosslessPolicy.durationSeverelyMismatched(266, 258))
        assertTrue(LosslessPolicy.durationSeverelyMismatched(120, 258))
    }

    private fun option(
        id: String,
        source: String,
        bitDepth: Int = 24,
        url: String = "https://x/$id.flac",
        bitrateKbps: Int = 4608,
        sampleRateHz: Int = 96_000,
        sizeBytes: Long = 80_000_000,
        isEstimatedSize: Boolean = false,
        sourceConfigId: String? = null,
    ) = DownloadFormatOption(
        id = id,
        label = id,
        codec = "flac",
        bitrateKbps = bitrateKbps,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
        sizeBytes = sizeBytes,
        isEstimatedSize = isEstimatedSize,
        formattedSize = "76.3 MB",
        streamUrl = url,
        fileExtension = "flac",
        isLossless = true,
        sourceName = source,
        sourceConfigId = sourceConfigId,
    )

    @Test
    fun `identical download rows collapse per source, distinct sources stay`() {
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(
                option("a1", "Lossless FLAC", url = "https://x/a.flac?sig=1"),
                option("a2", "Lossless FLAC", url = "https://x/a.flac?sig=2"),
                option("q1", "Qobuz", url = "https://x/q.flac?sig=1"),
                option("q2", "Qobuz", url = "https://x/q.flac?sig=2"),
                option("a16", "Lossless FLAC", bitDepth = 16, url = "https://x/a16.flac"),
            ),
        )
        assertEquals(listOf("a1", "q1", "a16"), deduped.map { it.id })
    }

    @Test
    fun `identical lossless flac rows collapse across truncated labels and rounding`() {
        // The reported duplicate: 44.1 kHz, ~1009 kbps, 38.0 MB twice,
        // one row estimated with a truncated provider label, one probed.
        val estimated = option(
            "est", "Lossless FLA…",
            bitDepth = 16, bitrateKbps = 1009, sampleRateHz = 44_100,
            sizeBytes = 39_800_000, isEstimatedSize = true,
            url = "https://x/a.flac?sig=1",
        )
        val probed = option(
            "probed", "Lossless FLAC (Qobuz)",
            bitDepth = 16, bitrateKbps = 1012, sampleRateHz = 44_100,
            sizeBytes = 39_850_000, isEstimatedSize = false,
            url = "https://x/a.flac?sig=2",
        )
        val other = option(
            "qobuz", "Qobuz",
            bitDepth = 16, bitrateKbps = 1009, sampleRateHz = 44_100,
            sizeBytes = 39_800_000,
            url = "https://x/q.flac",
        )
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(estimated, probed, other),
        )
        // One Lossless FLAC row (the probed/exact one), Qobuz stays.
        assertEquals(listOf("probed", "qobuz"), deduped.map { it.id })
        assertEquals(
            "lossless flac",
            DownloadFormatResolver.canonicalProviderName("Lossless FLAC (Qobuz)…"),
        )
    }

    @Test
    fun `identical qobuz and generic flac rows collapse to the named provider`() {
        // The reported sheet: Qobuz 38.0 MB / 1008 kbps and a
        // generic "FLAC · 16-bit" row with identical figures.
        val generic = option(
            "generic", "FLAC \u00b7 16-bit",
            bitDepth = 16, bitrateKbps = 1008, sampleRateHz = 44_100,
            sizeBytes = 39_850_000, url = "https://x/g.flac",
        )
        val qobuz = option(
            "qobuz", "Qobuz",
            bitDepth = 16, bitrateKbps = 1008, sampleRateHz = 44_100,
            sizeBytes = 39_850_000, url = "https://x/q.flac",
        )
        val qobuz2 = option(
            "qobuz2", "Qobuz",
            bitDepth = 16, bitrateKbps = 801, sampleRateHz = 44_100,
            sizeBytes = 21_400_000, url = "https://x/q2.flac",
        )
        val generic2 = option(
            "generic2", "FLAC \u00b7 16-bit",
            bitDepth = 16, bitrateKbps = 801, sampleRateHz = 44_100,
            sizeBytes = 21_400_000, url = "https://x/g2.flac",
        )
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(generic, qobuz, qobuz2, generic2),
        )
        assertEquals(listOf("qobuz", "qobuz2"), deduped.map { it.id })
        assertTrue(DownloadFormatResolver.isGenericFormatLabel("FLAC \u00b7 16-bit"))
        assertFalse(DownloadFormatResolver.isGenericFormatLabel("Qobuz"))
        assertFalse(DownloadFormatResolver.isGenericFormatLabel("Lossless FLAC"))
    }

    @Test
    fun `same source id collapses differently labelled hook twins`() {
        val audioHook = option(
            "audio", "Qobuz",
            bitDepth = 16, bitrateKbps = 1008, sampleRateHz = 44_100,
            sizeBytes = 39_850_000, url = "https://x/a.flac",
            sourceConfigId = "ext:audio.lossless.flac",
        )
        val downloadHook = option(
            "download", "Lossless FLAC",
            bitDepth = 16, bitrateKbps = 1009, sampleRateHz = 44_100,
            sizeBytes = 39_800_000, url = "https://x/d.flac",
            sourceConfigId = "ext:audio.lossless.flac",
        )
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(audioHook, downloadHook),
        )
        assertEquals(listOf("audio"), deduped.map { it.id })
    }

    @Test
    fun `cached format picker flac is reused for playback upgrade`() {
        val target = TrackMatcher.Target(
            title = "Tu Mil Jaaye (Arabic Version)",
            artist = "Artist", durationSec = 300,
        )
        val playing = StreamFormat(codec = "aac", kbps = 326)
        val pickerFlac = flac("https://x/qobuz.flac", sourceName = "Qobuz")
            .copy(durationSec = 301)
        val wrongCut = flac("https://x/other.flac", sourceName = "Qobuz")
            .copy(durationSec = 120)
        val reused = SourceResolver.cachedPickerCandidates(
            listOf(pickerFlac, pickerFlac, wrongCut), playing, target,
        )
        // The picker's exact candidate, once; the wrong recording never.
        assertEquals(listOf(pickerFlac), reused)
    }

    @Test
    fun `upgrading quality always terminates inside the stage two cap`() = runBlocking {
        val mediaId = "cap-terminates"
        var searches = 0
        QualityUpgrade.candidateSearchForTest = { _, _, _ -> searches++; emptyList() }
        try {
            QualityUpgrade.registerPendingForTest(
                mediaId,
                CompletableDeferred<SourceStream?>().apply { complete(null) },
                playing = StreamFormat(codec = "aac", kbps = 326),
            )
            NerdStats.onLosslessRaceStart(mediaId)
            // 74.5s of the 75s cap already spent (slow search/audition):
            // no new search, no retry, badge out, exact reason kept.
            QualityUpgrade.ageStage2ForTest(mediaId, 74_500L)
            assertTrue(QualityUpgrade.lookAgainCandidates(mediaId, 300).isEmpty())
            assertEquals(0, searches)
            assertTrue(QualityUpgrade.hasAnsweredFor(mediaId))
            assertFalse(QualityUpgrade.isPending(mediaId))
            assertFalse(mediaId in NerdStats.racingLossless.value)
            assertTrue(
                NerdStats.losslessUpgradeStatusFor(mediaId)
                    ?.contains("75s upgrade cap") == true,
            )
        } finally {
            QualityUpgrade.candidateSearchForTest = null
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `badge clock does not restart on retry relight`() {
        val mediaId = "badge-clock"
        try {
            NerdStats.onLosslessRaceStart(mediaId)
            val firstAge = NerdStats.losslessRaceAgeMs(mediaId) ?: -1L
            Thread.sleep(30L)
            // A retry re-lighting must not buy a fresh deadline.
            NerdStats.onLosslessRaceStart(mediaId)
            val secondAge = NerdStats.losslessRaceAgeMs(mediaId) ?: -1L
            assertTrue(secondAge > firstAge)
            // And pruning at the cap ends it for good.
            NerdStats.pruneExpiredLosslessRaces(0L)
            assertFalse(mediaId in NerdStats.racingLossless.value)
        } finally {
            NerdStats.onLosslessRaceEnd(mediaId)
        }
    }

    @Test
    fun `hung in-flight lookup cannot starve the fresh search`() = runBlocking {
        val mediaId = "inflight-hung"
        var searches = 0
        QualityUpgrade.candidateSearchForTest = { _, _, _ ->
            searches++
            listOf(flac("https://x/fresh.flac", sourceName = "Qobuz"))
        }
        try {
            // The Stage 1 race never answers (queued extension hook /
            // silent CDN): the fresh search must still run inside the
            // same pass instead of being killed at the budget edge.
            QualityUpgrade.registerPendingForTest(
                mediaId,
                CompletableDeferred<SourceStream?>(),
                playing = StreamFormat(codec = "aac", kbps = 326),
            )
            val startedAt = System.currentTimeMillis()
            val found = QualityUpgrade.lookAgainCandidates(mediaId, 200)
            val elapsedMs = System.currentTimeMillis() - startedAt
            assertEquals(1, searches)
            assertEquals("https://x/fresh.flac", found.firstOrNull()?.url)
            assertTrue("in-flight await capped, was ${elapsedMs}ms", elapsedMs < 5_000L)
        } finally {
            QualityUpgrade.candidateSearchForTest = null
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `shelved audition failure reopens the search instead of settling`() {
        val mediaId = "shelved-expired"
        try {
            QualityUpgrade.shelve(mediaId, flac("https://x/old.flac", sourceName = "Qobuz"))
            QualityUpgrade.auditionFailed(mediaId, "HTTP 403 opening FLAC")
            assertNull(QualityUpgrade.shelvedFor(mediaId))
            assertFalse(
                "expired shelved copy must not pin the track to AAC",
                QualityUpgrade.hasAnsweredFor(mediaId),
            )
            assertTrue(
                NerdStats.losslessUpgradeStatusFor(mediaId)
                    ?.contains("search afresh") == true,
            )
        } finally {
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `stopped swap lands in an explicit state with the badge down`() = runBlocking {
        val mediaId = "stopped-gate"
        QualityUpgrade.candidateSearchForTest = { _, _, _ ->
            listOf(flac("https://x/qobuz.flac", sourceName = "Qobuz"))
        }
        try {
            QualityUpgrade.registerPendingForTest(
                mediaId,
                CompletableDeferred<SourceStream?>().apply { complete(null) },
                playing = StreamFormat(codec = "aac", kbps = 326),
            )
            NerdStats.onLosslessRaceStart(mediaId)
            assertTrue(QualityUpgrade.lookAgainCandidates(mediaId, 200).isNotEmpty())
            QualityUpgrade.upgradeStopped(mediaId, "lossless gate closed")
            assertFalse(mediaId in NerdStats.racingLossless.value)
            assertFalse(QualityUpgrade.hasAnsweredFor(mediaId))
            // Retry is scheduled at its backoff, not the 15s sampler.
            val delayMs = QualityUpgrade.retryDelayMs(mediaId)
            assertTrue(delayMs != null && delayMs in 1L..2_500L)
            assertTrue(
                NerdStats.losslessUpgradeStatusFor(mediaId)
                    ?.contains("lossless gate closed") == true,
            )
        } finally {
            QualityUpgrade.candidateSearchForTest = null
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `arabic version identity survives query and title cleaning`() {
        val target = TrackMatcher.Target(
            title = "Tu Mil Jaaye (Arabic Version)",
            artist = "Artist", durationSec = 300,
        )
        // The qualifier is searched by name, not reduced to a
        // generic "version" that also matches the English cut.
        assertTrue(
            TrackMatcher.queries(target).any { it.contains("arabic") },
        )
        assertEquals(
            "Tu Mil Jaaye (Arabic Version)",
            com.music.bitchord.data.LosslessAudioProvider
                .cleanTrackTitle("Tu Mil Jaaye (Arabic Version)"),
        )
        // Packaging and neutral versions still strip.
        assertEquals(
            "Tu Mil Jaaye",
            com.music.bitchord.data.LosslessAudioProvider
                .cleanTrackTitle("Tu Mil Jaaye (Official Audio)"),
        )
        assertEquals(
            "Tu Mil Jaaye",
            com.music.bitchord.data.LosslessAudioProvider
                .cleanTrackTitle("Tu Mil Jaaye (Album Version)"),
        )
    }

    // ---- 5. Audio quality screen rows removed, Jamendo off -----------

    @Test
    fun `audio quality screen has no custom endpoint or jamendo id rows`() {
        val root = File(".").canonicalFile
        val file = listOf(
            File(root, "app/src/main/java/com/music/bitchord/ui/screens/SettingsSheet.kt"),
            File(root, "src/main/java/com/music/bitchord/ui/screens/SettingsSheet.kt"),
        ).first { it.exists() }
        val source = file.readText()
        assertFalse(source.contains("custom_lossless_endpoint"))
        assertFalse(source.contains("jamendo_client_id"))
        assertFalse(source.contains("showCustomLosslessEndpointDialog"))
        assertFalse(source.contains("showJamendoClientIdDialog"))
        // The lossless controls themselves stay.
        assertTrue(source.contains("lossless_streaming"))
        assertTrue(source.contains("lossless_quality_tier"))
    }

    @Test
    fun `jamendo stays off by default in sources`() {
        assertFalse(SourceConfig(kind = SourceKind.JAMENDO).enabled)
        val fresh = SourceRegistry.sourcesForInit(emptyList())
        assertFalse(fresh.first { it.kind == SourceKind.JAMENDO }.enabled)
    }

    @Test
    fun `cached swap fixes slice no-first-byte stale claim and refused fallthrough`() = runBlocking {
        assertEquals(30_000L, LosslessPolicy.auditionSliceMs(55_000L, 2))
        assertEquals(25_000L, LosslessPolicy.auditionSliceMs(35_000L, 2))
        assertEquals(10_000L, LosslessPolicy.auditionSliceMs(20_000L, 2))
        assertFalse(LosslessPolicy.auditionNoFirstByte(null, 0L, 7_999L, 30_000L))
        assertTrue(LosslessPolicy.auditionNoFirstByte(null, 0L, 8_000L, 30_000L))
        assertFalse(LosslessPolicy.auditionNoFirstByte(100L, 0L, 9_000L, 30_000L))
        val claimedFlac = StreamFormat(codec = "flac", bitDepth = 24)
        val measuredAac = StreamFormat(codec = "aac", kbps = 332)
        assertEquals(
            measuredAac,
            LosslessPolicy.effectivePlayingFormat(claimedFlac, measuredAac, true),
        )
        assertEquals(
            claimedFlac,
            LosslessPolicy.effectivePlayingFormat(claimedFlac, measuredAac, false),
        )
        val hiRes = flac("https://x/d16.flac", sourceName = "Deezer")
        val deezer = flac("https://x/q16.flac", sourceName = "Qobuz")
        var stopped: String? = null
        val swapped = QualityUpgrade.tryUpgradeCandidatesCounted(
            listOf(hiRes, deezer),
            lastStoppedReason = { stopped = it },
        ) { candidate, remaining ->
            assertTrue(remaining in 1..2)
            if (candidate == hiRes) {
                QualityUpgrade.CandidateOutcome.CANDIDATE_REFUSED to
                    "24-bit refused under Lossless (16-bit) tier"
            } else {
                QualityUpgrade.CandidateOutcome.SWAPPED to null
            }
        }
        assertEquals(deezer, swapped)
        assertTrue(stopped?.contains("24-bit refused") == true)
    }

    @Test
    fun `rearm under active hunt does not consume cooldown`() {
        val mediaId = "rearm-active-hunt-test"
        val target = TrackMatcher.Target(
            title = "Never Left", artist = "Shubh", durationSec = 205,
        )
        val playing = StreamFormat(codec = "aac", kbps = 332)
        try {
            assertFalse(
                QualityUpgrade.rearmStage2ForPickerCache(
                    mediaId, target, playing, "https://x/d16.flac",
                    huntActive = true,
                ),
            )
            assertTrue(
                QualityUpgrade.rearmStage2ForPickerCache(
                    mediaId, target, playing, "https://x/d16.flac",
                ),
            )
        } finally {
            QualityUpgrade.forget(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }
}
