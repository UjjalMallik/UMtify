package com.music.bitchord.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Stop music on close from recents" decision: the setting alone
 * decides, and active playback must never veto it — ON + playing is
 * exactly the case the label promises to stop.
 */
class StopOnCloseTest {

    @Test
    fun `setting on stops even while playing`() {
        assertTrue(
            PlaybackService.shouldStopOnTaskRemoved(
                stopOnTaskRemoved = true,
                hasActivePlayback = true,
            ),
        )
    }

    @Test
    fun `setting on stops when paused`() {
        assertTrue(
            PlaybackService.shouldStopOnTaskRemoved(
                stopOnTaskRemoved = true,
                hasActivePlayback = false,
            ),
        )
    }

    @Test
    fun `setting off keeps playing`() {
        assertFalse(
            PlaybackService.shouldStopOnTaskRemoved(
                stopOnTaskRemoved = false,
                hasActivePlayback = true,
            ),
        )
    }

    @Test
    fun `setting off keeps paused queue`() {
        assertFalse(
            PlaybackService.shouldStopOnTaskRemoved(
                stopOnTaskRemoved = false,
                hasActivePlayback = false,
            ),
        )
    }
}
