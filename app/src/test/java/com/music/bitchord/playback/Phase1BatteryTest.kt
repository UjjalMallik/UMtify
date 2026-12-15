package com.music.bitchord.playback

import androidx.media3.common.C
import com.music.bitchord.widget.WidgetWave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 1 (battery) pure-policy tests: wave gating, wake mode, ticker delay. */
class Phase1BatteryTest {

    @Test
    fun `widget wave pushes only while playing with screen on and widgets placed`() {
        assertTrue(WidgetWave.shouldPushWave(isPlaying = true, isInteractive = true, hasWidgets = true))
        // Screen off: zero bitmap pushes, however long playback runs.
        assertFalse(WidgetWave.shouldPushWave(isPlaying = true, isInteractive = false, hasWidgets = true))
        assertFalse(WidgetWave.shouldPushWave(isPlaying = false, isInteractive = true, hasWidgets = true))
        assertFalse(WidgetWave.shouldPushWave(isPlaying = true, isInteractive = true, hasWidgets = false))
    }

    @Test
    fun `wake mode is local for local and downloaded sources`() {
        assertEquals(C.WAKE_MODE_LOCAL, PlaybackService.wakeModeFor(listOf("file")))
        assertEquals(C.WAKE_MODE_LOCAL, PlaybackService.wakeModeFor(listOf("content")))
        assertEquals(C.WAKE_MODE_LOCAL, PlaybackService.wakeModeFor(listOf("android.resource")))
        assertEquals(C.WAKE_MODE_LOCAL, PlaybackService.wakeModeFor(listOf("file", "content")))
        assertEquals(C.WAKE_MODE_LOCAL, PlaybackService.wakeModeFor(emptyList()))
        assertEquals(C.WAKE_MODE_LOCAL, PlaybackService.wakeModeFor(listOf(null)))
    }

    @Test
    fun `wake mode is network when anything remote is loaded on either player`() {
        assertEquals(C.WAKE_MODE_NETWORK, PlaybackService.wakeModeFor(listOf("https")))
        assertEquals(C.WAKE_MODE_NETWORK, PlaybackService.wakeModeFor(listOf("bitchord")))
        // Spare buffering a remote next track while a local file plays.
        assertEquals(C.WAKE_MODE_NETWORK, PlaybackService.wakeModeFor(listOf("file", "https")))
    }

    @Test
    fun `crossfade idle ticker backs off paused and far, tight near the end`() {
        fun delay(isPlaying: Boolean, remainingMs: Long, easing: Boolean = false) =
            crossfadeIdleDelayMs(
                isPlaying = isPlaying,
                remainingMs = remainingMs,
                easing = easing,
                nearStepMs = 250L,
                pausedStepMs = 2_000L,
                farStepMs = 1_000L,
                nearEndMs = 45_000L,
            )

        assertEquals(2_000L, delay(isPlaying = false, remainingMs = 10_000L))
        assertEquals(2_000L, delay(isPlaying = false, remainingMs = -1L))
        assertEquals(1_000L, delay(isPlaying = true, remainingMs = 180_000L))
        assertEquals(1_000L, delay(isPlaying = true, remainingMs = -1L))
        // Arm/hold window keeps the original cadence.
        assertEquals(250L, delay(isPlaying = true, remainingMs = 45_000L))
        assertEquals(250L, delay(isPlaying = true, remainingMs = 5_000L))
        assertEquals(250L, delay(isPlaying = true, remainingMs = 0L))
        // Tempo ease-back always ticks tight.
        assertEquals(250L, delay(isPlaying = false, remainingMs = 180_000L, easing = true))
    }
}
