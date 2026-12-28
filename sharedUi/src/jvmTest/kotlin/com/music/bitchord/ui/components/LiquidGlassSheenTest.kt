package com.music.bitchord.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Glossy-card regression (2026-12-28): the specular sheen must fade to
 * fully transparent at the bottom of its rect. A size-free gradient
 * (endY = +infinity) rendered as a flat white top-half with a hard edge.
 */
class LiquidGlassSheenTest {

    @Test
    fun sheenFadesToTransparentAtRectBottom() {
        for (glassOn in listOf(true, false)) {
            val stops = liquidGlassSheenStops(glassOn)
            assertEquals(0f, stops.first().first)
            assertTrue(stops.first().second > 0f)
            assertEquals(1f, stops.last().first)
            assertEquals(0f, stops.last().second)
        }
        assertTrue(
            liquidGlassSheenStops(true).first().second >
                liquidGlassSheenStops(false).first().second,
        )
        assertEquals(0.35f, LIQUID_GLASS_SHEEN_FRACTION)
    }
}
