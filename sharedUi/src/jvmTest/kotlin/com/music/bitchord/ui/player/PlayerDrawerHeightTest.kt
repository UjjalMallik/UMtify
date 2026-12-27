package com.music.bitchord.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerDrawerHeightTest {

    @Test
    fun `tall drawer is sized off the window when the host is shorter`() {
        // The half-height bug: the host handed down roughly half the
        // window, so a fraction of the host opened half-height. The
        // tall form must take its fraction of the window instead.
        assertEquals(768f, drawerTallHeightDp(800f, 400f, 0.96f), 0.01f)
    }

    @Test
    fun `tall drawer uses the host when it is taller than the window`() {
        assertEquals(864f, drawerTallHeightDp(800f, 900f, 0.96f), 0.01f)
    }

    @Test
    fun `unbounded host does not produce an infinite height`() {
        assertEquals(
            768f,
            drawerTallHeightDp(800f, Float.POSITIVE_INFINITY, 0.96f),
            0.01f,
        )
    }

    @Test
    fun `fraction is clamped to the window`() {
        assertEquals(800f, drawerTallHeightDp(800f, 400f, 1.5f), 0.01f)
        assertEquals(0f, drawerTallHeightDp(800f, 400f, -0.5f), 0.01f)
    }
}
