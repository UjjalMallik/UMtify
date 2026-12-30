package com.music.bitchord

import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.extensions.BasicHttp
import com.music.bitchord.extensions.Hook
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.HookSoftDeadline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lossless FLAC picker timeout (2026-12-26): the script paces
 * itself against a fictional 26.5s/13.2s budget while the picker
 * split is 12s download / 3s audio, walks providers sequentially,
 * and returns its collected fallback only at the end — so the
 * hard kill discarded everything. The host now caps each request
 * inside an unwind reserve, refuses late requests with a 408 the
 * script can unwind from, and does not re-ask the audio hook
 * after a download-hook timeout.
 */
class LosslessFlacTimeoutTest {

    @Test
    fun `reserve scales with the hook budget`() {
        // Picker download hook: a full unwind reserve.
        assertEquals(1_500L, HookSoftDeadline.reserveMs(12_000L))
        // Upgrade download hook.
        assertEquals(1_200L, HookSoftDeadline.reserveMs(9_600L))
        // Picker audio tail keeps most of its window.
        assertEquals(375L, HookSoftDeadline.reserveMs(3_000L))
        // A lone hook with the whole picker window.
        assertEquals(1_500L, HookSoftDeadline.reserveMs(15_000L))
        // Tiny budgets never reserve more than a third.
        assertEquals(166L, HookSoftDeadline.reserveMs(500L))
        assertEquals(0L, HookSoftDeadline.reserveMs(0L))
    }

    @Test
    fun `per-request cap binds audio and download hooks only`() {
        assertTrue(HookSoftDeadline.appliesTo(Hook.AUDIO_SOURCE))
        assertTrue(HookSoftDeadline.appliesTo(Hook.DOWNLOAD_SOURCE))
        // Small-budget hooks keep their previous behaviour.
        assertFalse(HookSoftDeadline.appliesTo(Hook.LYRICS))
        assertFalse(HookSoftDeadline.appliesTo(Hook.LYRICS_ROMANIZE))
        assertFalse(HookSoftDeadline.appliesTo(Hook.STATUS))
        assertFalse(HookSoftDeadline.appliesTo(null))
        // A 12s script timeout is capped to one request's
        // budget-scaled share (12s budget / 3).
        assertEquals(
            4_000,
            HookSoftDeadline.requestCapMs(
                requestedMs = 12_000,
                remainingMs = 12_000L,
                budgetMs = 12_000L,
            ),
        )
        // A provider leg asking 2.2s in a roomy budget is floored
        // to 3.5s: the live Monochrome search needs ~3s after its
        // redirect, so the script's own timeout killed it.
        assertEquals(
            3_500,
            HookSoftDeadline.requestCapMs(
                requestedMs = 2_200,
                remainingMs = 12_000L,
                budgetMs = 12_000L,
            ),
        )
        // Tiny probes keep their exact timeout.
        assertEquals(
            900,
            HookSoftDeadline.requestCapMs(
                requestedMs = 900,
                remainingMs = 12_000L,
                budgetMs = 12_000L,
            ),
        )
        // The 3s audio tail is not floored (budget too small).
        assertEquals(
            2_200,
            HookSoftDeadline.requestCapMs(
                requestedMs = 2_200,
                remainingMs = 3_000L,
                budgetMs = 3_000L,
            ),
        )
    }

    @Test
    fun `download hook per-request cap gives the proxy its time`() {
        // Qobuz proxy asks 12s (search) / 28s (file-url) inside
        // the picker's 12s download split: the old budget/3 cap
        // host-cut it at 4s and the script answered proxy 408.
        // The download cap is budget minus unwind reserve.
        assertEquals(
            10_500,
            HookSoftDeadline.requestCapMs(
                requestedMs = 12_000,
                remainingMs = 12_000L,
                budgetMs = 12_000L,
                downloadHook = true,
            ),
        )
        assertEquals(
            10_500,
            HookSoftDeadline.requestCapMs(
                requestedMs = 28_000,
                remainingMs = 12_000L,
                budgetMs = 12_000L,
                downloadHook = true,
            ),
        )
        // The audio hook keeps the old cap.
        assertEquals(
            4_000,
            HookSoftDeadline.requestCapMs(
                requestedMs = 14_000,
                remainingMs = 12_000L,
                budgetMs = 12_000L,
            ),
        )
        // Small direct-download budget: budget minus reserve
        // (5.5s - 687ms), usable-bound.
        assertEquals(
            4_813,
            HookSoftDeadline.requestCapMs(
                requestedMs = 28_000,
                remainingMs = 5_500L,
                budgetMs = 5_500L,
                downloadHook = true,
            ),
        )
        // Lossless FLAC legs ask 3.4s: their own ask (floored to
        // 3.5s) still binds on the download hook, dead legs fail
        // exactly as fast as before, and the GDStudio lane floor
        // still rises above the cap.
        assertEquals(
            3_500,
            HookSoftDeadline.requestCapMs(
                requestedMs = 3_400,
                remainingMs = 17_000L,
                budgetMs = 17_000L,
                downloadHook = true,
            ),
        )
        assertEquals(
            15_500,
            HookSoftDeadline.requestCapMs(
                requestedMs = 3_400,
                remainingMs = 17_000L,
                budgetMs = 17_000L,
                floorMs = 16_000,
                downloadHook = true,
            ),
        )
    }

    @Test
    fun `requests end inside the reserve and late ones refuse fast`() {
        // 4s left of 12s: usable is 4s minus the 1.5s reserve.
        assertEquals(
            2_500,
            HookSoftDeadline.requestCapMs(
                requestedMs = 12_000,
                remainingMs = 4_000L,
                budgetMs = 12_000L,
            ),
        )
        // Exactly the minimum useful slice still runs.
        assertEquals(
            250,
            HookSoftDeadline.requestCapMs(
                requestedMs = 12_000,
                remainingMs = 1_750L,
                budgetMs = 12_000L,
            ),
        )
        // Inside the reserve: refused at once, not run into the kill.
        assertNull(
            HookSoftDeadline.requestCapMs(
                requestedMs = 12_000,
                remainingMs = 1_749L,
                budgetMs = 12_000L,
            ),
        )
        assertNull(
            HookSoftDeadline.requestCapMs(
                requestedMs = 12_000,
                remainingMs = 0L,
                budgetMs = 12_000L,
            ),
        )
        // The 3s audio tail: first request ends with reserve left.
        assertEquals(
            2_625,
            HookSoftDeadline.requestCapMs(
                requestedMs = 12_000,
                remainingMs = 3_000L,
                budgetMs = 3_000L,
            ),
        )
    }

    @Test
    fun `host refusals are 408 responses not throws`() {
        val deadline = HookSoftDeadline.refusalResponse("deadline")
        assertEquals(408, deadline.status)
        assertEquals(
            "deadline",
            deadline.headers["x-umtify-host-refusal"],
        )
        val quota = HookSoftDeadline.refusalResponse("quota")
        assertEquals(408, quota.status)
        // 408 is below the bundled scripts' cooldown triggers
        // (status 0, 401, 403, 429, 5xx), unlike a throw read as 0.
        assertTrue(deadline.status !in setOf(0, 401, 403, 429))
        assertTrue(deadline.status < 500)
    }

    @Test
    fun `host timeout detection covers transport spellings`() {
        assertTrue(
            HookSoftDeadline.isHostTimeout(
                IllegalStateException("host-timeout: http deadline exceeded"),
            ),
        )
        assertTrue(
            HookSoftDeadline.isHostTimeout(
                java.net.SocketTimeoutException("timeout"),
            ),
        )
        assertTrue(
            HookSoftDeadline.isHostTimeout(
                RuntimeException(
                    "wrapped",
                    java.io.InterruptedIOException("timeout"),
                ),
            ),
        )
        assertFalse(
            HookSoftDeadline.isHostTimeout(
                IllegalStateException("host-redirect: refused"),
            ),
        )
        // Cancellation-shaped interruption is not a timeout.
        assertFalse(
            HookSoftDeadline.isHostTimeout(
                java.io.InterruptedIOException("cancelled"),
            ),
        )
    }

    @Test
    fun `probe slack and timeout floor are tight`() {
        assertEquals(4 * 1024, BasicHttp.RANGE_SLACK)
        assertEquals(250, BasicHttp.effectiveTimeoutMs(10))
        assertEquals(250, BasicHttp.effectiveTimeoutMs(250))
        assertEquals(3_000, BasicHttp.effectiveTimeoutMs(3_000))
        assertEquals(20_000, BasicHttp.effectiveTimeoutMs(60_000))
    }

    @Test
    fun `audio hook skip keys off a real download timeout`() {
        assertTrue(
            SourceResolver.isHookTimeoutError("timeout after 12000ms"),
        )
        assertTrue(
            SourceResolver.isHookTimeoutError("took longer than 12000 ms"),
        )
        // A leg-level transport timeout is not a hook timeout: the
        // audio hook is still asked after other errors and nones.
        assertFalse(
            SourceResolver.isHookTimeoutError(
                "host-timeout: http deadline exceeded",
            ),
        )
        assertFalse(SourceResolver.isHookTimeoutError("boom"))
        assertFalse(SourceResolver.isHookTimeoutError(null))
        assertEquals(
            "audio hook not asked (download hook timed out)",
            SourceResolver.AUDIO_HOOK_SKIPPED_TIMEOUT,
        )
    }

    @Test
    fun `host refusal skips the duplicate audio walk`() {
        // The Qobuz shape: script spells the host cut as its
        // proxy answering 408, manager note names the host.
        assertTrue(
            SourceResolver.isHostRefusalError(
                "none (proxy http 408 file-url); " +
                    "host cut: qbz-api.fly.dev host-timeout",
            ),
        )
        assertTrue(
            SourceResolver.isHostRefusalError(
                "host cut: tracks.monochrome.st " +
                    "host-circuit-open 90s last http-401",
            ),
        )
        assertTrue(
            SourceResolver.isHostRefusalError(
                "host cut: api.example host-deadline",
            ),
        )
        // Real answers and errors still ask the audio hook.
        assertFalse(
            SourceResolver.isHostRefusalError("none (proxy http 503)"),
        )
        // An exact transport note is a provider error, not a
        // host refusal: the audio hook is still asked.
        assertFalse(
            SourceResolver.isHostRefusalError(
                "none (proxy unreachable (transport)); " +
                    "host cut: qbz-api.fly.dev transport " +
                    "(SocketException: Connection reset)",
            ),
        )
        assertFalse(
            SourceResolver.isHostRefusalError(
                "none (no catalogue hit)",
            ),
        )
        assertFalse(SourceResolver.isHostRefusalError("boom"))
        assertFalse(SourceResolver.isHostRefusalError(null))
        assertEquals(
            "audio hook not asked (download hook host-refused; " +
                "duplicate walk skipped)",
            SourceResolver.AUDIO_HOOK_SKIPPED_HOST_REFUSAL,
        )
    }

    @Test
    fun `timeout diagnostic suffixes the hook errors behind it`() {
        assertEquals(
            "Lossless FLAC: timeout after 15s; " +
                "error (download hook: timeout after 12000ms; " +
                "audio hook not asked (download hook timed out))",
            SourceResolver.providerOutcomeText(
                "Lossless FLAC",
                emptyList(),
                "download hook: timeout after 12000ms; " +
                    "audio hook not asked (download hook timed out)",
                done = true,
                timedOut = true,
                timeoutMs = 15_000L,
            ),
        )
        // Filtered answers keep both the timeout and the error.
        assertEquals(
            "Qobuz: returned files, all filtered; " +
                "timeout after 15s; error (boom)",
            SourceResolver.providerOutcomeText(
                "Qobuz",
                emptyList(),
                "boom",
                done = true,
                timedOut = true,
                timeoutMs = 15_000L,
                filteredCount = 1,
            ),
        )
        // A usable answer beside a timeout is unchanged.
        val flac = SourceStream(
            url = "https://cdn.example.com/a.flac",
            format = StreamFormat(codec = "flac", bitDepth = 16),
        )
        assertEquals(
            "Qobuz: returned 16-bit; timeout after 15s",
            SourceResolver.providerOutcomeText(
                "Qobuz",
                listOf(flac),
                null,
                done = true,
                timedOut = true,
                timeoutMs = 15_000L,
            ),
        )
    }

    @Test
    fun `settled is monotonic and needs formats`() {
        assertFalse(
            DownloadFormatResolver.settledSnapshot(
                formatsPresent = false,
                nonUnifiedPendingEmpty = true,
                alreadySettled = false,
            ),
        )
        assertFalse(
            DownloadFormatResolver.settledSnapshot(
                formatsPresent = true,
                nonUnifiedPendingEmpty = false,
                alreadySettled = false,
            ),
        )
        assertTrue(
            DownloadFormatResolver.settledSnapshot(
                formatsPresent = true,
                nonUnifiedPendingEmpty = true,
                alreadySettled = false,
            ),
        )
        // Latched: a later disagreeing snapshot cannot unsettle.
        assertTrue(
            DownloadFormatResolver.settledSnapshot(
                formatsPresent = false,
                nonUnifiedPendingEmpty = false,
                alreadySettled = true,
            ),
        )
    }

    @Test
    fun `pending names only shrink after the first report`() {
        val seeded = DownloadFormatResolver.shrinkPendingNames(
            current = emptySet(),
            reported = listOf("Qobuz", "Lossless FLAC"),
            seen = false,
        )
        assertEquals(setOf("Qobuz", "Lossless FLAC"), seeded)
        assertEquals(
            setOf("Lossless FLAC"),
            DownloadFormatResolver.shrinkPendingNames(
                current = seeded,
                reported = listOf("Lossless FLAC"),
                seen = true,
            ),
        )
        // A stale out-of-order report cannot resurrect Qobuz.
        assertEquals(
            setOf("Lossless FLAC"),
            DownloadFormatResolver.shrinkPendingNames(
                current = setOf("Lossless FLAC"),
                reported = listOf("Qobuz", "Lossless FLAC"),
                seen = true,
            ),
        )
        assertEquals(
            emptySet<String>(),
            DownloadFormatResolver.shrinkPendingNames(
                current = setOf("Lossless FLAC"),
                reported = emptyList(),
                seen = true,
            ),
        )
    }

    @Test
    fun `lossless priority reset rewrites only the shipped default`() {
        val tidalFirst = "\"" + ExtensionManager.LOSSLESS_TIDAL_FIRST_PRIORITY + "\""
        // Absent stored value: seeded tidal-first (the manifest and
        // script fallback order is the same dead-first list).
        assertEquals(
            tidalFirst,
            ExtensionManager.reorderedLosslessPriority(null),
        )
        // Exact shipped default: rewritten.
        assertEquals(
            tidalFirst,
            ExtensionManager.reorderedLosslessPriority(
                "\"" + ExtensionManager.LOSSLESS_DEFAULT_PRIORITY + "\"",
            ),
        )
        // Already reordered or customized: preserved.
        assertNull(ExtensionManager.reorderedLosslessPriority(tidalFirst))
        assertNull(
            ExtensionManager.reorderedLosslessPriority(
                "\"jiosaavn,netease,tidal\"",
            ),
        )
    }
}
