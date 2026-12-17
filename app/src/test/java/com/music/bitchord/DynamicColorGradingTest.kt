package com.music.bitchord

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.music.bitchord.ui.components.GLASS_DYNAMIC_TINT_BLEND
import com.music.bitchord.ui.components.glassFallbackColor
import com.music.bitchord.ui.components.glassOffColor
import com.music.bitchord.ui.components.glassTintColor
import com.music.bitchord.ui.graphics.ColorUtils
import com.music.bitchord.ui.theme.AmoledDarkColors
import com.music.bitchord.ui.theme.DarkColors
import com.music.bitchord.ui.theme.PremiumDynamicThemeVariants
import com.music.bitchord.ui.theme.ambientBackdropColors
import com.music.bitchord.ui.theme.dynamicAmbientColors
import com.music.bitchord.ui.theme.dynamicDarkScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Dynamic colour grading: saturated seeds must produce a calm, desaturated
 * smoked-glass palette (slate + a few percent muted seed), never the old
 * full-screen green/purple flood — while fixed Dark slate and AMOLED black
 * stay exactly as they were.
 *
 * Bounds are set from the grading construction with headroom, and are far
 * below the pre-grading values (surfaces at 0.30-0.55 HSL saturation,
 * primary up to 0.88, ambient bottom stop lerped 35% toward a bright
 * tertiary): background/card saturation <= 0.34, background chroma spread
 * <= 0.07, primary saturation <= 0.50.
 */
class DynamicColorGradingTest {

    private fun saturation(color: Color): Float =
        FloatArray(3).also { ColorUtils.colorToHSL(color.toArgb(), it) }[1]

    private fun chroma(color: Color): Float =
        max(color.red, max(color.green, color.blue)) -
            min(color.red, min(color.green, color.blue))

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }

    /** Saturated seeds named in the grading spec, plus the bright-hue cases. */
    private val saturatedSeeds = listOf(
        "emerald" to Color(0xFF10B981),
        "royal purple" to Color(0xFF8B5CF6),
        "crimson" to Color(0xFFE11D48),
        "orange" to Color(0xFFF97316),
        "cyan" to Color(0xFF0EA5E9),
        "yellow" to Color(0xFFFACC15),
        "indigo" to Color(0xFF6366F1),
    )

    @Test
    fun gradedSurfacesStayCalmAcrossSaturatedSeeds() {
        for ((name, seed) in saturatedSeeds) {
            // Preset path: dominant == accent == swatch colour.
            val scheme = dynamicDarkScheme(seed, seed)
            for ((role, color) in listOf(
                "background" to scheme.background,
                "surface" to scheme.surface,
                "surfaceContainer" to scheme.surfaceContainer,
                "surfaceContainerHigh" to scheme.surfaceContainerHigh,
                "surfaceVariant" to scheme.surfaceVariant,
            )) {
                assertTrue(
                    "$name $role saturation ${saturation(color)}",
                    saturation(color) <= 0.34f,
                )
                assertTrue("$name $role is not pure black", color != Color.Black)
            }
            assertTrue(
                "$name background chroma ${chroma(scheme.background)}",
                chroma(scheme.background) <= 0.07f,
            )
            assertTrue(
                "$name card chroma ${chroma(scheme.surfaceContainer)}",
                chroma(scheme.surfaceContainer) <= 0.10f,
            )
            assertTrue(
                "$name chrome chroma ${chroma(scheme.surfaceContainerHigh)}",
                chroma(scheme.surfaceContainerHigh) <= 0.12f,
            )
            // Distinct from AMOLED black and from plain Dark slate, but in
            // the same calm luminance band as Dark.
            assertTrue("$name background != Dark slate", scheme.background != DarkColors.background)
            assertTrue(
                "$name background luminance ${scheme.background.luminance()}",
                scheme.background.luminance() in 0.005f..0.020f,
            )
            // Hairlines are neutral slate with a whisper of hue.
            assertTrue(
                "$name outline saturation ${saturation(scheme.outline)}",
                saturation(scheme.outline) <= 0.22f,
            )
            assertTrue(
                "$name outlineVariant saturation ${saturation(scheme.outlineVariant)}",
                saturation(scheme.outlineVariant) <= 0.30f,
            )
        }
    }

    @Test
    fun everyPresetSwatchGradesCalmly() {
        // The swatches themselves stay vivid; only the derived theme grades.
        for (preset in PremiumDynamicThemeVariants) {
            assertTrue(
                "${preset.id} swatch stays vivid",
                saturation(preset.color) >= 0.55f,
            )
            val scheme = dynamicDarkScheme(preset.color, preset.color)
            assertTrue(
                "${preset.id} background saturation ${saturation(scheme.background)}",
                saturation(scheme.background) <= 0.34f,
            )
            assertTrue(
                "${preset.id} primary saturation ${saturation(scheme.primary)}",
                saturation(scheme.primary) <= 0.50f,
            )
            assertTrue(
                "${preset.id} onPrimary contrast ${contrast(scheme.primary, scheme.onPrimary)}",
                contrast(scheme.primary, scheme.onPrimary) >= 4.5f,
            )
        }
    }

    @Test
    fun albumCoverPathGradesCalmly() {
        // Cover path: a dark dominant with a saturated vibrant accent.
        val scheme = dynamicDarkScheme(
            dominant = Color(0xFF0B3D2E),
            accent = Color(0xFF22FF88),
        )
        assertTrue(saturation(scheme.background) <= 0.34f)
        assertTrue(chroma(scheme.background) <= 0.07f)
        assertTrue(saturation(scheme.primary) <= 0.50f)
        assertTrue(contrast(scheme.primary, scheme.onPrimary) >= 4.5f)
        assertTrue(scheme.background != Color.Black)
    }

    @Test
    fun accentsAreRestrainedAndReadable() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            assertTrue(
                "$name primary saturation ${saturation(scheme.primary)}",
                saturation(scheme.primary) <= 0.50f,
            )
            assertTrue(
                "$name secondary saturation ${saturation(scheme.secondary)}",
                saturation(scheme.secondary) <= 0.40f,
            )
            assertTrue(
                "$name tertiary saturation ${saturation(scheme.tertiary)}",
                saturation(scheme.tertiary) <= 0.44f,
            )
            // Active pills/chips/toggles pair accent with its on-colour.
            assertTrue(
                "$name primary/onPrimary ${contrast(scheme.primary, scheme.onPrimary)}",
                contrast(scheme.primary, scheme.onPrimary) >= 4.5f,
            )
            assertTrue(
                "$name container/onContainer " +
                    "${contrast(scheme.primaryContainer, scheme.onPrimaryContainer)}",
                contrast(scheme.primaryContainer, scheme.onPrimaryContainer) >= 4.5f,
            )
            // Body and secondary text on the graded floor and cards.
            assertTrue(contrast(scheme.onBackground, scheme.background) >= 4.5f)
            assertTrue(contrast(scheme.onSurface, scheme.surfaceContainer) >= 4.5f)
            assertTrue(contrast(scheme.onSurfaceVariant, scheme.background) >= 4.5f)
            // Accent text/icons on the background (links, selected labels).
            assertTrue(
                "$name primary on background ${contrast(scheme.primary, scheme.background)}",
                contrast(scheme.primary, scheme.background) >= 4.5f,
            )
        }
    }

    @Test
    fun brightHuesAreCompensatedHarderThanBluePurple() {
        // Luminance compensation: emerald/yellow primaries end up markedly
        // less saturated than royal purple at the same nominal cap, so they
        // do not blast louder.
        val emerald = dynamicDarkScheme(Color(0xFF10B981), Color(0xFF10B981))
        val yellow = dynamicDarkScheme(Color(0xFFFACC15), Color(0xFFFACC15))
        val purple = dynamicDarkScheme(Color(0xFF8B5CF6), Color(0xFF8B5CF6))
        assertTrue(saturation(emerald.primary) < saturation(purple.primary) - 0.10f)
        assertTrue(saturation(yellow.primary) < saturation(purple.primary) - 0.10f)
    }

    @Test
    fun ambientFalloffIsBoundedAndTopDown() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            val stops = dynamicAmbientColors(scheme)
            assertEquals(3, stops.size)
            val (top, mid, lower) = stops
            assertEquals(scheme.background, mid)
            assertTrue("$name top saturation ${saturation(top)}", saturation(top) <= 0.40f)
            assertTrue("$name top chroma ${chroma(top)}", chroma(top) <= 0.11f)
            assertTrue("$name lower chroma ${chroma(lower)}", chroma(lower) <= 0.07f)
            assertTrue("$name lower saturation ${saturation(lower)}", saturation(lower) <= 0.36f)
            // Top-down falloff: the wash is the lightest stop, the lower
            // slate the calmest, and white header text clears 4.5:1 on both.
            assertTrue("$name top lighter than lower", top.luminance() > lower.luminance())
            assertTrue(top != Color.Black && lower != Color.Black)
            assertTrue(contrast(Color.White, top) >= 4.5f)
            assertTrue(contrast(Color.White, lower) >= 4.5f)
            // The Theme.kt entry point agrees for Dynamic.
            assertEquals(stops, ambientBackdropColors(scheme, amoled = false, dynamic = true))
        }
    }

    @Test
    fun floatingChromeTintIsNeutralSmokedGlassInDynamic() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            val tint = glassTintColor(scheme, dynamic = true)
            assertTrue(
                "$name glass tint saturation ${saturation(tint)}",
                saturation(tint) <= 0.34f,
            )
            // The Dynamic blend is the graded 8%, far closer to the neutral
            // container than the old 20% warm-up.
            assertEquals(0.08f, GLASS_DYNAMIC_TINT_BLEND, 0.001f)
            val expected = lerp(scheme.surfaceContainerHigh, scheme.primary, 0.08f)
            assertTrue(abs(tint.red - expected.red) < 0.01f)
            // Glass OFF and BlurTier fallback: graded container, never black.
            for (fill in listOf(glassOffColor(scheme), glassFallbackColor(scheme))) {
                assertTrue(fill.copy(alpha = 1f) != Color.Black)
                assertTrue(saturation(fill) <= 0.34f)
            }
        }
        // Fixed Dark keeps its exact previous 20% glass warm-up.
        val darkTint = glassTintColor(DarkColors, dynamic = false)
        val expectedDark = lerp(DarkColors.surfaceContainerHigh, DarkColors.primary, 0.20f)
        assertEquals(expectedDark, darkTint)
    }

    @Test
    fun darkAndAmoledTokensAreUnchanged() {
        // Exact Dark (AMOLED-off) slate ladder.
        assertEquals(Color.White, DarkColors.primary)
        assertEquals(Color.Black, DarkColors.onPrimary)
        assertEquals(Color(0xFF12161F), DarkColors.background)
        assertEquals(Color(0xFF171C27), DarkColors.surface)
        assertEquals(Color(0xFF222A38), DarkColors.surfaceVariant)
        assertEquals(Color(0xFF9AA3B2), DarkColors.onSurfaceVariant)
        assertEquals(Color(0xFF3D4657), DarkColors.outline)
        assertEquals(Color(0xFF2A3242), DarkColors.outlineVariant)
        assertEquals(Color(0xFF5B6B84), DarkColors.surfaceTint)
        assertEquals(Color(0xFF0E1219), DarkColors.surfaceDim)
        assertEquals(Color(0xFF384357), DarkColors.surfaceBright)
        assertEquals(Color(0xFF0B0E14), DarkColors.surfaceContainerLowest)
        assertEquals(Color(0xFF1A202C), DarkColors.surfaceContainerLow)
        assertEquals(Color(0xFF1E2532), DarkColors.surfaceContainer)
        assertEquals(Color(0xFF27303F), DarkColors.surfaceContainerHigh)
        assertEquals(Color(0xFF313B4D), DarkColors.surfaceContainerHighest)
        // Exact AMOLED pure black.
        assertEquals(Color.Black, AmoledDarkColors.background)
        assertEquals(Color.Black, AmoledDarkColors.surface)
        assertEquals(Color.Black, AmoledDarkColors.surfaceDim)
        assertEquals(Color.Black, AmoledDarkColors.surfaceContainer)
        assertEquals(Color.Black, AmoledDarkColors.surfaceTint)
        assertEquals(Color(0xFF101014), AmoledDarkColors.surfaceVariant)
        // Dark ambient keeps its exact previous diagonal formula; AMOLED
        // stays flat black even if dynamic is (incorrectly) requested.
        assertEquals(
            listOf(
                DarkColors.surfaceContainerHighest,
                DarkColors.background,
                lerp(DarkColors.background, DarkColors.tertiary, 0.35f),
            ),
            ambientBackdropColors(DarkColors, amoled = false, dynamic = false),
        )
        assertTrue(
            ambientBackdropColors(AmoledDarkColors, amoled = true, dynamic = true)
                .all { it == Color.Black },
        )
    }

    @Test
    fun neutralSeedStaysNeutral() {
        val scheme = dynamicDarkScheme(Color(0xFF4A4550), Color(0xFF8B8196))
        assertTrue("neutral background spread ${chroma(scheme.background)}", chroma(scheme.background) < 0.08f)
        assertTrue(scheme.background != Color.Black)
        assertTrue(contrast(scheme.onBackground, scheme.background) >= 4.5f)
    }
}
