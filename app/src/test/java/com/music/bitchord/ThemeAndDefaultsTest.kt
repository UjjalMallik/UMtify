package com.music.bitchord

import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dark-only theme and default-ON appearance/playback preferences.
 *
 * The flow assertions read the in-memory initial values, which are the
 * fresh-install defaults: unit tests never call AppSettings' prefs load, and
 * no other test mutates these flows. The matching persisted defaults
 * (getBoolean(..., true) for AMOLED/Liquid Glass/smart alignment/nerd stats,
 * "DARK" for the theme) live beside them in AppSettings.
 */
class ThemeAndDefaultsTest {

    @Test
    fun themeModesAreDarkOnly() {
        assertEquals(listOf(ThemeMode.DARK, ThemeMode.DYNAMIC), ThemeMode.entries)
        assertFalse(ThemeMode.entries.any { it.name == "LIGHT" || it.name == "SYSTEM" })
        assertFalse(ThemeMode.entries.any { it.label.equals("Light", ignoreCase = true) })
    }

    @Test
    fun legacyPersistedThemeValuesResolveToDark() {
        // AppSettings loads the theme with runCatching { valueOf(...) }
        // .getOrDefault(DARK); the removed names must no longer resolve.
        for (legacy in listOf("LIGHT", "SYSTEM")) {
            val resolved = runCatching { ThemeMode.valueOf(legacy) }
                .getOrDefault(ThemeMode.DARK)
            assertEquals(ThemeMode.DARK, resolved)
        }
        assertEquals(ThemeMode.DYNAMIC, ThemeMode.valueOf("DYNAMIC"))
    }

    @Test
    fun defaultPreferencesAreOn() {
        assertEquals(ThemeMode.DARK, AppSettings.themeMode.value)
        assertTrue("AMOLED black defaults on", AppSettings.amoledBlack.value)
        assertTrue("Liquid Glass defaults on", AppSettings.liquidGlass.value)
        assertTrue(
            "Smart audio alignment defaults on",
            AppSettings.smartVersionAlignment.value,
        )
        assertTrue("Stats for nerds defaults on", AppSettings.showNerdStats.value)
    }
}
