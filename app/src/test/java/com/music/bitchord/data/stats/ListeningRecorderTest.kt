package com.music.bitchord.data.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class ListeningRecorderTest {

    @Test
    fun shortTracksQualifyAfterTheirFullDuration() {
        assertEquals(12_000L, playQualificationThresholdMs(12_000L))
        assertEquals(29_999L, playQualificationThresholdMs(29_999L))
    }

    @Test
    fun tracksAtLeastThirtySecondsUseTheThirtySecondFloor() {
        assertEquals(30_000L, playQualificationThresholdMs(30_000L))
        assertEquals(30_000L, playQualificationThresholdMs(210_000L))
        assertEquals(30_000L, playQualificationThresholdMs(0L))
    }
}
