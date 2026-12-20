package com.music.bitchord.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.music.bitchord.ui.player.MeshPalette

data class DynamicThemePreset(
    val id: String,
    val name: String,
    val color: Color,
)

const val DYNAMIC_VARIANT_COVER_ART = "COVER_ART"

/**
 * The curated Dynamic seed swatches: nine hues, one per family, graded by
 * [dynamicDarkScheme] into low-chroma charcoal surfaces with a rich accent
 * (see ArtworkPalette.kt). The swatch colours themselves stay vivid; only
 * the scheme derived from them is graded.
 *
 * Ids are deliberately the nearest-hue ids from the previous twelve-preset
 * list, not new names: the stored variant is a raw string (default
 * "EMERALD_GLASS" in AppSettings) and the Settings selector highlights by
 * id equality, so reusing ids migrates every saved pick — and the
 * fresh-install default — to its nearest new seed with the highlight
 * intact and no AppSettings change. The three dropped ids resolve through
 * the aliases in [resolveVariantColor] to their nearest hue; their saved
 * pick keeps the right colour, and the highlight lands on the new swatch
 * once the user next taps one.
 *
 * Old -> new: CYBER_AZURE -> Pixel Blue, MIDNIGHT_INDIGO -> Indigo,
 * ROYAL_AMETHYST -> Soft Violet, TEAL_LAGOON -> Teal, EMERALD_GLASS ->
 * Sage Emerald, SAKURA_ROSE -> Rose, SUNSET_CORAL -> Coral, AMBER_GOLD ->
 * Warm Amber, NORDIC_FROST -> Slate Neutral, MATCHA_ZEN -> Sage Emerald,
 * CRIMSON_VELVET -> Rose, CHAMPAGNE_BRONZE -> Warm Amber.
 */
val PremiumDynamicThemeVariants = listOf(
    DynamicThemePreset("CYBER_AZURE", "Pixel Blue", Color(0xFF4285F4)),
    DynamicThemePreset("MIDNIGHT_INDIGO", "Indigo", Color(0xFF6366F1)),
    DynamicThemePreset("ROYAL_AMETHYST", "Soft Violet", Color(0xFF8468F0)),
    DynamicThemePreset("TEAL_LAGOON", "Teal", Color(0xFF0D9488)),
    DynamicThemePreset("EMERALD_GLASS", "Sage Emerald", Color(0xFF2E9E6B)),
    DynamicThemePreset("SAKURA_ROSE", "Rose", Color(0xFFF43F5E)),
    DynamicThemePreset("SUNSET_CORAL", "Coral", Color(0xFFEE5D3A)),
    DynamicThemePreset("AMBER_GOLD", "Warm Amber", Color(0xFFD97706)),
    DynamicThemePreset("NORDIC_FROST", "Slate Neutral", Color(0xFF6E7B8B)),
)

/**
 * The seed colour for a stored [variantId], or null for the artwork-derived
 * path (COVER_ART, blank/unknown ids clamp there rather than crashing).
 * Retired preset ids alias to their nearest curated hue so a saved pick
 * from the twelve-preset list keeps its colour family.
 */
fun resolveVariantColor(variantId: String): Color? {
    if (variantId == DYNAMIC_VARIANT_COVER_ART) return null
    val preset = PremiumDynamicThemeVariants.firstOrNull { it.id == variantId }
    if (preset != null) return preset.color
    // Backward compatibility aliases: dropped presets and older names,
    // each to the nearest curated seed above.
    when (variantId) {
        "MATCHA_ZEN" -> return Color(0xFF2E9E6B) // Sage Emerald
        "CRIMSON_VELVET", "CYBER_MAGENTA" -> return Color(0xFFF43F5E) // Rose
        "CHAMPAGNE_BRONZE", "SUNSET_AMBER" -> return Color(0xFFD97706) // Warm Amber
        "OCEAN_SAPPHIRE" -> return Color(0xFF4285F4) // Pixel Blue
    }
    if (variantId.startsWith("CUSTOM_")) {
        val colorInt = variantId.removePrefix("CUSTOM_").toIntOrNull()
        if (colorInt != null) return Color(colorInt)
    }
    return null
}

/**
 * Checkmark colour for a selected seed swatch: whichever of black/white
 * contrasts more with [swatch]. The crossover is relative luminance
 * ~0.179, where both give ~4.58:1; every curated seed sits above it, so
 * all nine take a black check (4.7-6.6:1, vs 3.2-4.5:1 for white).
 */
fun swatchCheckmarkColor(swatch: Color): Color =
    if (swatch.luminance() > 0.179f) Color.Black else Color.White

fun colorSeedMeshPalette(seed: Color): MeshPalette {
    val color1 = seed
    val color2 = seed.withHsl(
        hue = { (it + 35f) % 360f },
        saturation = { (it * 0.9f).coerceIn(0.4f, 1f) },
        lightness = { (it * 1.15f).coerceIn(0.3f, 0.75f) },
    )
    val color3 = seed.withHsl(
        hue = { (it - 30f + 360f) % 360f },
        saturation = { (it * 1.05f).coerceIn(0.4f, 1f) },
        lightness = { (it * 0.85f).coerceIn(0.2f, 0.6f) },
    )
    val color4 = seed.withHsl(
        hue = { (it + 70f) % 360f },
        saturation = { (it * 0.75f).coerceIn(0.3f, 0.85f) },
        lightness = { 0.15f },
    )
    return MeshPalette(listOf(color1, color2, color3, color4))
}

@Composable
fun rememberColorSeedScheme(seedColor: Color): ColorScheme {
    val animatedSeed = animateColorAsState(seedColor, tween(450), label = "dynamicSeed").value
    return remember(animatedSeed) {
        dynamicDarkScheme(dominant = animatedSeed, accent = animatedSeed)
    }
}
