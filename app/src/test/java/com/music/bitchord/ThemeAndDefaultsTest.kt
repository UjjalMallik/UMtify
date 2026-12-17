package com.music.bitchord

import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.music.bitchord.ui.components.GLASS_FALLBACK_ALPHA
import com.music.bitchord.ui.components.GLASS_OFF_ALPHA
import com.music.bitchord.ui.components.GLASS_ON_ALPHA
import com.music.bitchord.ui.components.glassFallbackColor
import com.music.bitchord.ui.components.glassOffColor
import com.music.bitchord.ui.components.glassTintColor
import com.music.bitchord.ui.theme.AmoledDarkColors
import com.music.bitchord.ui.theme.DarkColors
import com.music.bitchord.ui.theme.ambientBackdropColors
import com.music.bitchord.ui.theme.dynamicDarkScheme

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

    // ---- Token separation: Dynamic graded slate, AMOLED pure black ----

    @Test
    fun amoledIsTrueBlackAndDarkIsLiftedSlate() {
        assertEquals(Color.Black, AmoledDarkColors.background)
        assertEquals(Color.Black, AmoledDarkColors.surface)
        assertEquals(Color.Black, AmoledDarkColors.surfaceDim)
        assertEquals(Color.Black, AmoledDarkColors.surfaceContainer)
        assertEquals(Color.Black, AmoledDarkColors.surfaceTint)
        assertTrue(DarkColors.background != Color.Black)
        assertTrue(DarkColors.background.luminance() > 0.004f)
        assertTrue(DarkColors.surface.luminance() > DarkColors.background.luminance())
        assertTrue(
            DarkColors.surfaceContainerHigh.luminance() >
                DarkColors.surfaceContainer.luminance(),
        )
    }

    @Test
    fun dynamicSchemeIsGradedSlateAboveBlack() {
        // Emerald Glass preset seed. Colour-graded: calm slate luminance
        // band (not the old richly tinted lift, not AMOLED black). Full
        // saturation/contrast bounds live in DynamicColorGradingTest.
        val scheme = dynamicDarkScheme(Color(0xFF10B981), Color(0xFF10B981))
        assertTrue(
            "background in graded slate band",
            scheme.background.luminance() in 0.005f..0.020f,
        )
        assertTrue(scheme.surface.luminance() > scheme.background.luminance())
        assertTrue(
            scheme.surfaceContainerHigh.luminance() > scheme.surface.luminance(),
        )
        for (role in listOf(
            scheme.background, scheme.surface, scheme.surfaceDim,
            scheme.surfaceContainerLowest, scheme.surfaceContainerLow,
            scheme.surfaceContainer, scheme.surfaceContainerHigh,
            scheme.surfaceContainerHighest, scheme.scrim,
        )) {
            assertTrue("no Dynamic surface role is pure black", role != Color.Black)
        }
        // White text stays comfortably readable on the lifted background.
        val contrast = 1.05f / (scheme.background.luminance() + 0.05f)
        assertTrue("white-on-background contrast $contrast", contrast > 7f)
        // Neutral artwork: still graded slate above black, no invented hue.
        val neutral = dynamicDarkScheme(Color(0xFF4A4550), Color(0xFF8B8196))
        assertTrue(neutral.background.luminance() > 0.004f)
        val spread = maxOf(neutral.background.red, neutral.background.green, neutral.background.blue) -
            minOf(neutral.background.red, neutral.background.green, neutral.background.blue)
        assertTrue("neutral seed stays near-grey, spread=$spread", spread < 0.08f)
    }

    @Test
    fun glassOnOffAndFallbackAlphasAreDistinct() {
        assertTrue(GLASS_ON_ALPHA < GLASS_OFF_ALPHA)
        assertTrue(GLASS_OFF_ALPHA < GLASS_FALLBACK_ALPHA)
        val scheme = dynamicDarkScheme(Color(0xFF10B981), Color(0xFF10B981))
        assertTrue(glassTintColor(scheme) != Color(0xFF121212))
        assertEquals(GLASS_OFF_ALPHA, glassOffColor(scheme).alpha, 0.01f)
        assertEquals(GLASS_FALLBACK_ALPHA, glassFallbackColor(scheme).alpha, 0.01f)
        // Fallback in Dynamic is tinted slate, never opaque black.
        assertTrue(glassFallbackColor(scheme).copy(alpha = 1f) != Color.Black)
        assertTrue(glassOffColor(scheme).copy(alpha = 1f) != Color.Black)
    }

    @Test
    fun ambientBackdropIsGradientInDynamicAndBlackInAmoled() {
        val scheme = dynamicDarkScheme(Color(0xFF10B981), Color(0xFF10B981))
        val colors = ambientBackdropColors(scheme, amoled = false, dynamic = true)
        assertTrue(colors.distinct().size > 1)
        assertTrue(colors.all { it != Color.Black })
        assertTrue(
            ambientBackdropColors(AmoledDarkColors, amoled = true)
                .all { it == Color.Black },
        )
    }
}
