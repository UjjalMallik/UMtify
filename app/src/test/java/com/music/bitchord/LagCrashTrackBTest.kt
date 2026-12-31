package com.music.bitchord

import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.data.sources.module.EnginePoolLifecycle
import com.music.bitchord.data.sources.module.FetchBodyCap
import com.music.bitchord.extensions.BasicHttp
import com.music.bitchord.extensions.ExtensionException
import com.music.bitchord.extensions.ExtensionFault
import com.music.bitchord.extensions.LaneFaults
import com.music.bitchord.playback.AuditionGate
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lag/crash Track B (2026-12-31 Honor audit P1-3..P1-7):
 * QuickJS eviction refcount and fetch cap, extension lane
 * fault quarantine classification, Dolby capability gate, and
 * audition decoder-pressure deferral. Pure policies only; the
 * native/player wiring is on-device verification.
 */
class LagCrashTrackBTest {

    // ── QuickJS eviction refcount ─────────────────────────────

    @Test
    fun `checked out engine survives eviction until release`() {
        val lifecycle = EnginePoolLifecycle()
        assertTrue(lifecycle.tryCheckout())
        lifecycle.retire()
        // No new checkout from a retired pool, and the holder's
        // check-in is the signal to close its engine.
        assertFalse(lifecycle.tryCheckout())
        assertEquals(1, lifecycle.checkedOutCount())
        assertTrue(lifecycle.checkin())
        assertEquals(0, lifecycle.checkedOutCount())
    }

    @Test
    fun `release into a live pool returns the engine`() {
        val lifecycle = EnginePoolLifecycle()
        assertTrue(lifecycle.tryCheckout())
        assertTrue(lifecycle.tryCheckout())
        assertFalse(lifecycle.checkin())
        assertEquals(1, lifecycle.checkedOutCount())
        assertFalse(lifecycle.isRetired())
        // Retire is idempotent and still refuses checkouts.
        lifecycle.retire()
        lifecycle.retire()
        assertTrue(lifecycle.isRetired())
        assertFalse(lifecycle.tryCheckout())
        assertTrue(lifecycle.checkin())
    }

    // ── QuickJS fetch body cap ────────────────────────────────

    @Test
    fun `fetch cap mirrors BasicHttp and bounds the body`() {
        assertEquals(BasicHttp.MAX_BODY, FetchBodyCap.MAX_BODY_BYTES)
        val under = FetchBodyCap.readCapped(
            ByteArrayInputStream(ByteArray(100) { 1 }), maxBytes = 100,
        )
        assertEquals(100, under?.size)
        // Exactly at the cap is accepted; one byte over is not.
        assertNull(
            FetchBodyCap.readCapped(
                ByteArrayInputStream(ByteArray(101) { 1 }),
                maxBytes = 100,
            ),
        )
        assertEquals(
            0,
            FetchBodyCap.readCapped(
                ByteArrayInputStream(ByteArray(0)), maxBytes = 100,
            )?.size,
        )
    }

    // ── Extension lane fault quarantine ───────────────────────

    @Test
    fun `lane runtime faults quarantine and ordinary failures do not`() {
        // Sandbox Error after a successful start.
        assertTrue(
            LaneFaults.isQuarantineFault(
                started = true,
                failure = OutOfMemoryError("lane compile"),
                childFaulted = null,
            ),
        )
        // Child runtime recorded its own fault.
        assertTrue(
            LaneFaults.isQuarantineFault(
                started = true,
                failure = ExtensionFault("crashed the sandbox"),
                childFaulted = "crashed the sandbox",
            ),
        )
        // Failure to start at all (compile/load).
        assertTrue(
            LaneFaults.isQuarantineFault(
                started = false,
                failure = ExtensionException("compile failed"),
                childFaulted = null,
            ),
        )
        // Ordinary provider failure after start: no quarantine.
        assertFalse(
            LaneFaults.isQuarantineFault(
                started = true,
                failure = ExtensionException("provider returned 503"),
                childFaulted = null,
            ),
        )
    }

    @Test
    fun `lane cancellation is never a fault`() {
        assertTrue(LaneFaults.isCancellation(CancellationException()))
        assertTrue(LaneFaults.isCancellation(InterruptedException()))
        assertFalse(
            LaneFaults.isQuarantineFault(
                started = false,
                failure = CancellationException(),
                childFaulted = "stale fault record",
            ),
        )
        assertTrue(
            LaneFaults.reason(
                "netease",
                ExtensionFault("boom"),
                childFaulted = null,
            ).contains("netease"),
        )
    }

    // ── Dolby capability gate ─────────────────────────────────

    @Test
    fun `atmos is asked only when some decoder can render it`() {
        assertTrue(
            DeviceCodecs.canDecodeDolby(
                nativeAtmos = true,
                nativeDigitalPlus = false,
                ffmpegAvailable = false,
            ),
        )
        assertTrue(
            DeviceCodecs.canDecodeDolby(
                nativeAtmos = false,
                nativeDigitalPlus = true,
                ffmpegAvailable = false,
            ),
        )
        // FFmpeg-only devices keep Atmos as the bed, as before.
        assertTrue(
            DeviceCodecs.canDecodeDolby(
                nativeAtmos = false,
                nativeDigitalPlus = false,
                ffmpegAvailable = true,
            ),
        )
        assertFalse(
            DeviceCodecs.canDecodeDolby(
                nativeAtmos = false,
                nativeDigitalPlus = false,
                ffmpegAvailable = false,
            ),
        )
    }

    // ── Audition decoder-pressure gate ────────────────────────

    @Test
    fun `audition defers while decoders are busy but never vetoes`() {
        assertFalse(
            AuditionGate.shouldDefer(
                crossfadeTransitioning = false,
                analyzerRunning = false,
                activePlayerReady = true,
                waitedMs = 0L,
            ),
        )
        assertTrue(
            AuditionGate.shouldDefer(
                crossfadeTransitioning = true,
                analyzerRunning = false,
                activePlayerReady = true,
                waitedMs = 0L,
            ),
        )
        assertTrue(
            AuditionGate.shouldDefer(
                crossfadeTransitioning = false,
                analyzerRunning = true,
                activePlayerReady = true,
                waitedMs = 0L,
            ),
        )
        assertTrue(
            AuditionGate.shouldDefer(
                crossfadeTransitioning = false,
                analyzerRunning = false,
                activePlayerReady = false,
                waitedMs = 0L,
            ),
        )
        // At the bound the audition proceeds even if still busy:
        // lossless arrival is delayed, never refused.
        assertFalse(
            AuditionGate.shouldDefer(
                crossfadeTransitioning = true,
                analyzerRunning = true,
                activePlayerReady = false,
                waitedMs = AuditionGate.MAX_WAIT_MS,
            ),
        )
    }
}
