package com.music.bitchord

import com.music.bitchord.ui.components.backdrop.backdrops.BackdropRecordingGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The nav-lag backdrop gate: recording runs by default and only pauses
 * while the host says the page is covered or moving (player up, tab
 * switch, fling, transient haze surface). A gate that started paused
 * would leave glass sampling an empty layer on first composition.
 */
class NavLagBackdropGateTest {

    @Test
    fun gateStartsUnpaused() {
        assertFalse(BackdropRecordingGate().paused)
    }

    @Test
    fun gatePausesAndResumes() {
        val gate = BackdropRecordingGate()
        gate.paused = true
        assertTrue(gate.paused)
        gate.paused = false
        assertFalse(gate.paused)
    }
}
