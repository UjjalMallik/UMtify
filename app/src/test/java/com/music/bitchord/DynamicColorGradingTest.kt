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
import com.music.bitchord.ui.theme.AMBIENT_LOWER_BLEND
import com.music.bitchord.ui.theme.AMBIENT_TOP_BLEND
import com.music.bitchord.ui.theme.AmoledDarkColors
import com.music.bitchord.ui.theme.BACKGROUND_BLEND
import com.music.bitchord.ui.theme.DarkColors
import com.music.bitchord.ui.theme.PremiumDynamicThemeVariants
import com.music.bitchord.ui.theme.ambientBackdropColors
import com.music.bitchord.ui.theme.dynamicAmbientColors
import com.music.bitchord.ui.theme.dynamicDarkScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Dynamic colour grading, Material 3 sweet spot, dimmed a notch:
 * saturated seeds produce a richly tinted tonal palette (slate
 * lightness, seed hue, OKLCH chroma from an 8.5-14% blend for
 * surfaces/cards/chrome, 24% ambient top falling to 11.5% lower) with
 * jewel accents — richer than the previous flat-grey
 * pass (6-9% sRGB lerp, warm hues cancelling to ~4% saturation), far
 * below the original flood (30-55% HSL saturation surfaces, 35% ambient,
 * primary up to 0.88). Fixed Dark slate and AMOLED black stay exact.
 *
 * Assertions are on computed colours: OKLCH chroma/hue/lightness of the
 * generated scheme and ambient stops, and WCAG contrast of every
 * accent/on-accent pair, across all hue families.
 */
class DynamicColorGradingTest {

    private fun saturation(color: Color): Float =
        FloatArray(3).also { ColorUtils.colorToHSL(color.toArgb(), it) }[1]

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }

    /** OKLCH (lightness, chroma, hue degrees) computed from the colour. */
    private fun oklch(color: Color): Triple<Float, Float, Float> {
        fun linear(channel: Float): Float =
            if (channel <= 0.04045f) channel / 12.92f
            else ((channel + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
        fun cbrt(value: Float): Float =
            sign(value) * abs(value).toDouble().pow(1.0 / 3.0).toFloat()
        val r = linear(color.red)
        val g = linear(color.green)
        val b = linear(color.blue)
        val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
        val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
        val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
        val labL = 0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s
        val labA = 1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s
        val labB = 0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s
        val hue = Math.toDegrees(atan2(labB.toDouble(), labA.toDouble())).toFloat()
        return Triple(labL, sqrt(labA * labA + labB * labB), ((hue % 360f) + 360f) % 360f)
    }

    private fun chroma(color: Color): Float = oklch(color).second

    private fun hueDistance(a: Float, b: Float): Float {
        val diff = abs(a - b) % 360f
        return min(diff, 360f - diff)
    }

    /** Every hue family named in the spec, preset seeds plus yellow. */
    private val saturatedSeeds = listOf(
        "emerald green" to Color(0xFF10B981),
        "matcha green" to Color(0xFF65A30D),
        "orange" to Color(0xFFF97316),
        "amber" to Color(0xFFF59E0B),
        "yellow" to Color(0xFFFACC15),
        "cyan" to Color(0xFF0EA5E9),
        "teal" to Color(0xFF14B8A6),
        "pink" to Color(0xFFEC4899),
        "crimson red" to Color(0xFFE11D48),
        "royal purple" to Color(0xFF8B5CF6),
        "indigo" to Color(0xFF6366F1),
    )

    @Test
    fun blendFractionsSitInSweetSpotBands() {
        assertTrue("ambient top $AMBIENT_TOP_BLEND", AMBIENT_TOP_BLEND in 0.22f..0.27f)
        assertTrue("ambient lower $AMBIENT_LOWER_BLEND", AMBIENT_LOWER_BLEND in 0.10f..0.13f)
        assertTrue("background $BACKGROUND_BLEND", BACKGROUND_BLEND in 0.09f..0.14f)
        assertTrue("chrome $GLASS_DYNAMIC_TINT_BLEND", GLASS_DYNAMIC_TINT_BLEND in 0.07f..0.11f)
    }

    @Test
    fun tonalSurfacesAreRichlyTintedAcrossHues() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            val seedHue = oklch(seed).third
            // Computed OKLCH chroma per surface, from the dimmer blend
            // bands: background/chrome 11.5%, cards/surfaceVariant 11%,
            // surface 10.5%, hairline 14% of the 0.22 reference chroma
            // (targets 0.0253/0.0242/0.0231/0.0308; measured across all
            // seeds after 8-bit colour packing, background/chrome land
            // 0.0237-0.0264 and outline 0.0297-0.0320). The floor of
            // each band is what the flat-grey pass failed (warm hues
            // near 0.01).
            for ((role, color, band) in listOf(
                Triple("background", scheme.background, 0.022f..0.029f),
                Triple("surface", scheme.surface, 0.020f..0.030f),
                Triple("card", scheme.surfaceContainer, 0.021f..0.031f),
                Triple("chrome", scheme.surfaceContainerHigh, 0.022f..0.029f),
                Triple("surfaceVariant", scheme.surfaceVariant, 0.021f..0.031f),
                Triple("outline", scheme.outline, 0.028f..0.035f),
                Triple("containerLowest", scheme.surfaceContainerLowest, 0.016f..0.026f),
            )) {
                assertTrue("$name $role chroma ${chroma(color)}", chroma(color) in band)
                assertTrue("$name $role is not pure black", color != Color.Black)
                // The seed's own hue, never cancelled toward slate blue:
                // the orange/amber regression of the sRGB-lerp pass.
                assertTrue(
                    "$name $role hue ${oklch(color).third} vs seed $seedHue",
                    hueDistance(oklch(color).third, seedHue) <= 12f,
                )
            }
            // Distinct from AMOLED black and plain Dark slate, in the
            // same calm luminance band as Dark.
            assertTrue("$name background != Dark slate", scheme.background != DarkColors.background)
            assertTrue(
                "$name background luminance ${scheme.background.luminance()}",
                scheme.background.luminance() in 0.005f..0.020f,
            )
            // Tonal hierarchy: lightness climbs the slate ladder.
            assertTrue(oklch(scheme.surface).first > oklch(scheme.background).first)
            assertTrue(
                oklch(scheme.surfaceContainerHigh).first >
                    oklch(scheme.surfaceContainer).first,
            )
        }
    }

    @Test
    fun everyPresetSwatchGradesToSweetSpot() {
        for (preset in PremiumDynamicThemeVariants) {
            // The swatches themselves stay vivid; only the theme grades.
            assertTrue("${preset.id} swatch stays vivid", saturation(preset.color) >= 0.55f)
            val scheme = dynamicDarkScheme(preset.color, preset.color)
            assertTrue(
                "${preset.id} background chroma ${chroma(scheme.background)}",
                chroma(scheme.background) in 0.022f..0.029f,
            )
            assertTrue(
                "${preset.id} primary chroma ${chroma(scheme.primary)}",
                chroma(scheme.primary) in 0.10f..0.125f,
            )
            assertTrue(
                "${preset.id} onPrimary contrast ${contrast(scheme.primary, scheme.onPrimary)}",
                contrast(scheme.primary, scheme.onPrimary) >= 4.5f,
            )
        }
    }

    @Test
    fun albumCoverPathGradesToSweetSpot() {
        // Cover path: a dark dominant with a saturated vibrant accent.
        val scheme = dynamicDarkScheme(
            dominant = Color(0xFF0B3D2E),
            accent = Color(0xFF22FF88),
        )
        assertTrue("cover background chroma ${chroma(scheme.background)}", chroma(scheme.background) > 0.010f)
        assertTrue("cover primary chroma ${chroma(scheme.primary)}", chroma(scheme.primary) >= 0.10f)
        assertTrue(contrast(scheme.primary, scheme.onPrimary) >= 4.5f)
        assertTrue(scheme.background != Color.Black)
    }

    @Test
    fun jewelAccentsAreColouredAndReadable() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            // Unmistakably coloured, not chalky pastel: primary chroma
            // >= 0.11 (previous pass: ~0.05-0.08), deep jewel containers.
            assertTrue("$name primary chroma ${chroma(scheme.primary)}", chroma(scheme.primary) >= 0.10f)
            assertTrue("$name secondary chroma ${chroma(scheme.secondary)}", chroma(scheme.secondary) >= 0.070f)
            assertTrue("$name tertiary chroma ${chroma(scheme.tertiary)}", chroma(scheme.tertiary) >= 0.080f)
            assertTrue(
                "$name primaryContainer chroma ${chroma(scheme.primaryContainer)}",
                chroma(scheme.primaryContainer) >= 0.060f,
            )
            assertTrue(
                "$name primaryContainer lightness ${oklch(scheme.primaryContainer).first}",
                oklch(scheme.primaryContainer).first in 0.34f..0.43f,
            )
            // Every accent/on-accent pair (pills, toggles, chips) >= 4.5:1.
            for ((role, accent, onAccent) in listOf(
                Triple("primary", scheme.primary, scheme.onPrimary),
                Triple("secondary", scheme.secondary, scheme.onSecondary),
                Triple("tertiary", scheme.tertiary, scheme.onTertiary),
                Triple("primaryContainer", scheme.primaryContainer, scheme.onPrimaryContainer),
                Triple("secondaryContainer", scheme.secondaryContainer, scheme.onSecondaryContainer),
                Triple("tertiaryContainer", scheme.tertiaryContainer, scheme.onTertiaryContainer),
            )) {
                assertTrue(
                    "$name $role contrast ${contrast(accent, onAccent)}",
                    contrast(accent, onAccent) >= 4.5f,
                )
            }
            // Body/secondary text on the tinted floor and cards, and
            // accent text/icons on the background.
            assertTrue(contrast(scheme.onBackground, scheme.background) >= 4.5f)
            assertTrue(contrast(scheme.onSurface, scheme.surfaceContainer) >= 4.5f)
            assertTrue(contrast(scheme.onSurfaceVariant, scheme.background) >= 4.5f)
            assertTrue(
                "$name primary on background ${contrast(scheme.primary, scheme.background)}",
                contrast(scheme.primary, scheme.background) >= 4.5f,
            )
        }
    }

    @Test
    fun huesArePerceptuallyBalanced() {
        // OKLCH grading: no hue family shouts or whispers. Primary and
        // background chroma spread across all hues stays tight, where
        // the HSL caps left emerald at 0.25 saturation vs purple 0.47.
        val primaries = saturatedSeeds.map { chroma(dynamicDarkScheme(it.second, it.second).primary) }
        val backgrounds = saturatedSeeds.map { chroma(dynamicDarkScheme(it.second, it.second).background) }
        assertTrue(
            "primary chroma spread ${primaries.max() - primaries.min()}",
            primaries.max() - primaries.min() <= 0.02f,
        )
        assertTrue(
            "background chroma spread ${backgrounds.max() - backgrounds.min()}",
            backgrounds.max() - backgrounds.min() <= 0.008f,
        )
    }

    @Test
    fun ambientFalloffIsAliveAndTopDown() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            val stops = dynamicAmbientColors(scheme)
            assertEquals(4, stops.size)
            val (top, mid, secondaryStop, lower) = stops
            assertEquals(scheme.background, mid)
            // The lower stops carry the secondary hue, not a monotone
            // repeat of the dominant wash.
            assertTrue(
                "$name secondary stop hue ${oklch(secondaryStop).third} " +
                    "vs secondary ${oklch(scheme.secondary).third}",
                hueDistance(oklch(secondaryStop).third, oklch(scheme.secondary).third) <= 12f,
            )
            assertTrue(contrast(Color.White, secondaryStop) >= 4.5f)
            // 24% top blend glow, 11.5% lower tinted slate, as computed
            // chroma (top measured 0.0419 teal to 0.0551 indigo across
            // seeds — teal's gamut at the dimmer lift is the floor).
            // The flat-grey pass measured top chroma ~0.01 for
            // orange/amber; the floor here is the regression guard.
            assertTrue("$name top chroma ${chroma(top)}", chroma(top) in 0.038f..0.060f)
            assertTrue("$name lower chroma ${chroma(lower)}", chroma(lower) in 0.020f..0.030f)
            assertTrue(
                "$name top hue ${oklch(top).third} vs seed ${oklch(seed).third}",
                hueDistance(oklch(top).third, oklch(seed).third) <= 12f,
            )
            assertTrue("$name top lighter than lower", oklch(top).first > oklch(lower).first)
            assertTrue(top != Color.Black && lower != Color.Black)
            assertTrue(contrast(Color.White, top) >= 4.5f)
            assertTrue(contrast(Color.White, lower) >= 4.5f)
            assertEquals(stops, ambientBackdropColors(scheme, amoled = false, dynamic = true))
        }
    }

    @Test
    fun floatingChromeTintIsTintedFrostedGlassInDynamic() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            val tint = glassTintColor(scheme, dynamic = true)
            // 9% adaptive tint over the tonal chrome rung: richer than
            // the container alone, far below the old 20% solid pill.
            assertEquals(0.09f, GLASS_DYNAMIC_TINT_BLEND, 0.001f)
            val expected = lerp(scheme.surfaceContainerHigh, scheme.primary, 0.09f)
            assertTrue(abs(tint.red - expected.red) < 0.01f)
            assertTrue(
                "$name glass tint chroma ${chroma(tint)}",
                chroma(tint) > chroma(scheme.surfaceContainerHigh),
            )
            // Glass OFF and BlurTier fallback: tonal container, never black.
            for (fill in listOf(glassOffColor(scheme), glassFallbackColor(scheme))) {
                assertTrue(fill.copy(alpha = 1f) != Color.Black)
                assertTrue(chroma(fill) in 0.022f..0.029f)
            }
        }
        // Fixed Dark keeps its exact previous 20% glass warm-up.
        val darkTint = glassTintColor(DarkColors, dynamic = false)
        val expectedDark = lerp(DarkColors.surfaceContainerHigh, DarkColors.primary, 0.20f)
        assertEquals(expectedDark, darkTint)
    }

    @Test
    fun realSecondaryHueDrivesSecondaryAndAmbientLowerStops() {
        // Amber/brown dominant with a teal second note: secondary and
        // tertiary follow the teal, surfaces stay amber, and the ambient
        // falloff is two-tone instead of a monotone amber flood.
        val amber = Color(0xFFB45309)
        val teal = Color(0xFF0F766E)
        val scheme = dynamicDarkScheme(dominant = amber, accent = amber, secondary = teal)
        assertTrue(
            "secondary hue ${oklch(scheme.secondary).third} vs teal ${oklch(teal).third}",
            hueDistance(oklch(scheme.secondary).third, oklch(teal).third) <= 12f,
        )
        assertTrue(
            "background hue ${oklch(scheme.background).third} vs amber ${oklch(amber).third}",
            hueDistance(oklch(scheme.background).third, oklch(amber).third) <= 12f,
        )
        assertTrue(contrast(scheme.secondary, scheme.onSecondary) >= 4.5f)
        assertTrue(contrast(scheme.tertiary, scheme.onTertiary) >= 4.5f)
        val stops = dynamicAmbientColors(scheme)
        assertTrue(
            "ambient lower hue ${oklch(stops[3]).third} vs teal ${oklch(teal).third}",
            hueDistance(oklch(stops[3]).third, oklch(teal).third) <= 12f,
        )
        // Without a real secondary the synthetic accent shift remains.
        val single = dynamicDarkScheme(amber, amber)
        assertTrue(
            hueDistance(oklch(single.secondary).third, oklch(amber).third) in 5f..30f,
        )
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
        assertTrue("neutral background chroma ${chroma(scheme.background)}", chroma(scheme.background) < 0.012f)
        assertTrue("neutral primary chroma ${chroma(scheme.primary)}", chroma(scheme.primary) < 0.09f)
        assertTrue(scheme.background != Color.Black)
        assertTrue(contrast(scheme.onBackground, scheme.background) >= 4.5f)
        assertTrue(contrast(scheme.primary, scheme.onPrimary) >= 4.5f)
    }
}
