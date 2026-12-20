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
import com.music.bitchord.ui.theme.DYNAMIC_VARIANT_COVER_ART
import com.music.bitchord.ui.theme.PremiumDynamicThemeVariants
import com.music.bitchord.ui.theme.resolveVariantColor
import com.music.bitchord.ui.theme.swatchCheckmarkColor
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
 * Dynamic colour grading, Material 3 dark: saturated seeds produce
 * low-chroma charcoal surfaces (slate lightness a notch deeper, seed
 * hue at a 3.2-6.8% OKLCH blend, measured chroma 0.006-0.016 — the
 * M3 HCT neutral/neutral-variant band — with a 10% ambient wash falling
 * to 3.5%) and rich accents (primary chroma ~0.13, deep containers).
 * This reverses the previous rich-ambient direction (8.5-14% surface
 * blend, 24% wash), whose warm/green floors read muddy maroon, olive
 * and plum. Fixed Dark slate and AMOLED black stay exact.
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
    fun blendFractionsSitInLowChromaBands() {
        assertTrue("ambient top $AMBIENT_TOP_BLEND", AMBIENT_TOP_BLEND in 0.08f..0.12f)
        assertTrue("ambient lower $AMBIENT_LOWER_BLEND", AMBIENT_LOWER_BLEND in 0.025f..0.045f)
        assertTrue("background $BACKGROUND_BLEND", BACKGROUND_BLEND in 0.03f..0.05f)
        assertTrue("chrome $GLASS_DYNAMIC_TINT_BLEND", GLASS_DYNAMIC_TINT_BLEND in 0.03f..0.07f)
    }

    @Test
    fun tonalSurfacesAreLowChromaCharcoalAcrossHues() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            val seedHue = oklch(seed).third
            // Computed OKLCH chroma per surface, from the low-chroma
            // blend bands: background 4%, container 5%, chrome 5.5%,
            // outline 6.8%, lowest 3.2% of the 0.22 reference chroma
            // (targets 0.0088/0.0110/0.0121/0.0150/0.0070; measured
            // across all seeds after 8-bit colour packing, background
            // lands 0.0080-0.0098 and outline 0.0138-0.0155). The
            // ceiling of each band is the regression guard against
            // the old muddy maroon/olive/plum floors.
            for ((role, color, band) in listOf(
                Triple("background", scheme.background, 0.006f..0.012f),
                Triple("surface", scheme.surface, 0.007f..0.013f),
                Triple("card", scheme.surfaceContainer, 0.008f..0.014f),
                Triple("chrome", scheme.surfaceContainerHigh, 0.009f..0.016f),
                Triple("surfaceVariant", scheme.surfaceVariant, 0.009f..0.016f),
                Triple("outline", scheme.outline, 0.012f..0.018f),
                Triple("containerLowest", scheme.surfaceContainerLowest, 0.005f..0.009f),
            )) {
                assertTrue("$name $role chroma ${chroma(color)}", chroma(color) in band)
                assertTrue("$name $role is not pure black", color != Color.Black)
                // The seed's own hue trace, never cancelled toward
                // slate blue. 16 degrees, not 12: at chroma ~0.007
                // 8-bit packing quantises hue (orange lowest measured
                // 13.3 degrees off the seed).
                assertTrue(
                    "$name $role hue ${oklch(color).third} vs seed $seedHue",
                    hueDistance(oklch(color).third, seedHue) <= 16f,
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
    fun everyPresetSwatchGradesToLowChromaCharcoal() {
        assertEquals(9, PremiumDynamicThemeVariants.size)
        assertEquals(
            PremiumDynamicThemeVariants.size,
            PremiumDynamicThemeVariants.map { it.id }.distinct().size,
        )
        for (preset in PremiumDynamicThemeVariants) {
            val scheme = dynamicDarkScheme(preset.color, preset.color)
            if (preset.id == "NORDIC_FROST") {
                // Slate Neutral: the one deliberately muted swatch;
                // surfaces stay near-neutral, accent keeps a slate
                // colour floor instead of going grey.
                assertTrue("slate swatch muted", saturation(preset.color) < 0.25f)
                assertTrue(
                    "slate background chroma ${chroma(scheme.background)}",
                    chroma(scheme.background) < 0.006f,
                )
                assertTrue(
                    "slate primary chroma ${chroma(scheme.primary)}",
                    chroma(scheme.primary) in 0.06f..0.085f,
                )
            } else {
                // The swatches themselves stay vivid; only the theme grades.
                assertTrue("${preset.id} swatch stays vivid", saturation(preset.color) >= 0.50f)
                assertTrue(
                    "${preset.id} background chroma ${chroma(scheme.background)}",
                    chroma(scheme.background) in 0.006f..0.012f,
                )
                assertTrue(
                    "${preset.id} primary chroma ${chroma(scheme.primary)}",
                    chroma(scheme.primary) in 0.115f..0.14f,
                )
            }
            assertTrue(
                "${preset.id} onPrimary contrast ${contrast(scheme.primary, scheme.onPrimary)}",
                contrast(scheme.primary, scheme.onPrimary) >= 4.5f,
            )
            // Selected-swatch checkmark: black/white by luminance,
            // always the higher-contrast of the two.
            val check = swatchCheckmarkColor(preset.color)
            assertTrue(check == Color.Black || check == Color.White)
            assertTrue(
                "${preset.id} checkmark contrast ${contrast(check, preset.color)}",
                contrast(check, preset.color) >= 4.5f,
            )
        }
    }

    @Test
    fun savedVariantIdsMigrateToNearestCuratedSeed() {
        // Reused ids resolve to the new seed of the same hue family, so
        // the stored default and every saved pick keep their colour
        // and selector highlight with no settings migration.
        val byId = PremiumDynamicThemeVariants.associateBy { it.id }
        for (id in listOf(
            "CYBER_AZURE", "MIDNIGHT_INDIGO", "ROYAL_AMETHYST", "TEAL_LAGOON",
            "EMERALD_GLASS", "SAKURA_ROSE", "SUNSET_CORAL", "AMBER_GOLD",
            "NORDIC_FROST",
        )) {
            assertEquals(id, byId.getValue(id).color, resolveVariantColor(id))
        }
        // Dropped presets alias to their nearest curated hue.
        assertEquals(byId.getValue("EMERALD_GLASS").color, resolveVariantColor("MATCHA_ZEN"))
        assertEquals(byId.getValue("SAKURA_ROSE").color, resolveVariantColor("CRIMSON_VELVET"))
        assertEquals(byId.getValue("AMBER_GOLD").color, resolveVariantColor("CHAMPAGNE_BRONZE"))
        assertEquals(byId.getValue("CYBER_AZURE").color, resolveVariantColor("OCEAN_SAPPHIRE"))
        assertEquals(byId.getValue("AMBER_GOLD").color, resolveVariantColor("SUNSET_AMBER"))
        assertEquals(byId.getValue("SAKURA_ROSE").color, resolveVariantColor("CYBER_MAGENTA"))
        // Cover art and unknown ids clamp to the artwork path; custom
        // colours round-trip.
        assertEquals(null, resolveVariantColor(DYNAMIC_VARIANT_COVER_ART))
        assertEquals(null, resolveVariantColor("NO_SUCH_VARIANT"))
        assertEquals(Color(0xFF123456), resolveVariantColor("CUSTOM_${0xFF123456.toInt()}"))
    }

    @Test
    fun albumCoverPathGradesToLowChromaCharcoal() {
        // Cover path: a dark dominant with a saturated vibrant accent.
        val scheme = dynamicDarkScheme(
            dominant = Color(0xFF0B3D2E),
            accent = Color(0xFF22FF88),
        )
        // Artwork path, same recipe: the dominant hue only traces the
        // charcoal (measured chroma ~0.005 for this dark dominant),
        // the vibrant note drives a rich primary.
        assertTrue(
            "cover background chroma ${chroma(scheme.background)}",
            chroma(scheme.background) in 0.003f..0.012f,
        )
        assertTrue("cover primary chroma ${chroma(scheme.primary)}", chroma(scheme.primary) >= 0.11f)
        assertTrue(contrast(scheme.primary, scheme.onPrimary) >= 4.5f)
        assertTrue(scheme.background != Color.Black)
    }

    @Test
    fun jewelAccentsAreColouredAndReadable() {
        for ((name, seed) in saturatedSeeds) {
            val scheme = dynamicDarkScheme(seed, seed)
            // Rich saturation, not chalky pastel: primary chroma
            // ~0.13, deep jewel containers.
            assertTrue("$name primary chroma ${chroma(scheme.primary)}", chroma(scheme.primary) >= 0.115f)
            assertTrue("$name secondary chroma ${chroma(scheme.secondary)}", chroma(scheme.secondary) >= 0.080f)
            assertTrue("$name tertiary chroma ${chroma(scheme.tertiary)}", chroma(scheme.tertiary) >= 0.090f)
            assertTrue(
                "$name primaryContainer chroma ${chroma(scheme.primaryContainer)}",
                chroma(scheme.primaryContainer) >= 0.058f,
            )
            assertTrue(
                "$name primaryContainer lightness ${oklch(scheme.primaryContainer).first}",
                oklch(scheme.primaryContainer).first in 0.34f..0.43f,
            )
            // Every accent/on-accent pair (switches, chips, progress,
            // sliders) >= 6:1, well past the 4.5:1 WCAG floor.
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
                    contrast(accent, onAccent) >= 6.0f,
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
            backgrounds.max() - backgrounds.min() <= 0.004f,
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
                // 16 degrees: at this stop's ~0.008 chroma, 8-bit
                // packing quantises hue (crimson measured 14.6).
                hueDistance(oklch(secondaryStop).third, oklch(scheme.secondary).third) <= 16f,
            )
            assertTrue(contrast(Color.White, secondaryStop) >= 4.5f)
            // 10% top blend wash, 3.5% lower charcoal, as computed
            // chroma (top measured 0.0199-0.0247, lower 0.0062-0.0088
            // across seeds). The ceilings are the regression guard
            // against the old 24%/11.5% ambient flood.
            assertTrue("$name top chroma ${chroma(top)}", chroma(top) in 0.016f..0.028f)
            assertTrue("$name lower chroma ${chroma(lower)}", chroma(lower) in 0.005f..0.011f)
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
            // 5% adaptive tint over the low-chroma chrome rung: a
            // trace richer than the container alone, far below the
            // old 20% solid pill.
            assertEquals(0.05f, GLASS_DYNAMIC_TINT_BLEND, 0.001f)
            val expected = lerp(scheme.surfaceContainerHigh, scheme.primary, 0.05f)
            assertTrue(abs(tint.red - expected.red) < 0.01f)
            assertTrue(
                "$name glass tint chroma ${chroma(tint)}",
                chroma(tint) > chroma(scheme.surfaceContainerHigh),
            )
            // Glass OFF and BlurTier fallback: low-chroma charcoal
            // container, never black.
            for (fill in listOf(glassOffColor(scheme), glassFallbackColor(scheme))) {
                assertTrue(fill.copy(alpha = 1f) != Color.Black)
                assertTrue(chroma(fill) in 0.009f..0.016f)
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
        assertTrue("neutral background chroma ${chroma(scheme.background)}", chroma(scheme.background) < 0.006f)
        assertTrue("neutral primary chroma ${chroma(scheme.primary)}", chroma(scheme.primary) < 0.09f)
        assertTrue(scheme.background != Color.Black)
        assertTrue(contrast(scheme.onBackground, scheme.background) >= 4.5f)
        assertTrue(contrast(scheme.primary, scheme.onPrimary) >= 4.5f)
    }
}
