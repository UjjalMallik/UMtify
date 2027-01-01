package com.music.bitchord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two launcher icons (Default + Wave) and the exit-on-change rule:
 * picking a different icon closes the app once so the launcher re-reads
 * the alias, picking the already-selected one never does. The Liquid
 * Glass variants stay removed.
 */
class AppIconTest {

    @Test
    fun `exactly Default and Wave, in picker order`() {
        assertEquals(listOf(AppIcon.Default, AppIcon.Wave), AppIcon.entries.toList())
    }

    @Test
    fun `aliases are distinct launcher components`() {
        assertEquals("LauncherDefault", AppIcon.Default.alias)
        assertEquals("LauncherWave", AppIcon.Wave.alias)
        assertEquals(2, AppIcon.entries.map { it.alias }.toSet().size)
        assertEquals(2, AppIcon.entries.map { it.iconRes }.toSet().size)
        assertEquals(2, AppIcon.entries.map { it.previewRes }.toSet().size)
    }

    @Test
    fun `exit only when the selection actually changes`() {
        assertFalse(AppIcon.shouldExitOnSelect(AppIcon.Default, AppIcon.Default))
        assertFalse(AppIcon.shouldExitOnSelect(AppIcon.Wave, AppIcon.Wave))
        assertTrue(AppIcon.shouldExitOnSelect(AppIcon.Default, AppIcon.Wave))
        assertTrue(AppIcon.shouldExitOnSelect(AppIcon.Wave, AppIcon.Default))
    }
}
