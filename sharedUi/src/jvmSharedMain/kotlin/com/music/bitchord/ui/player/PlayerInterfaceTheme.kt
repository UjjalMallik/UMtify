package com.music.bitchord.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

fun Color.autoContrastForeground(): Color =
    if (this.luminance() > 0.44f) Color(0xFF12141A) else Color(0xFFF6F7FB)

fun Color.autoContrastSecondary(): Color =
    if (this.luminance() > 0.44f) Color(0xFF4A4F5E) else Color(0xFFB8BDC9)

enum class PlayerInterfaceStyle(val displayName: String) {
    UMTIFY_DEFAULT("UMtify (Default)"),
    ARCH_DROP("Arch Drop"),
    CASSETTE_DECK("Cassette Deck"),
    SYNTH_VINYL("Synth Vinyl"),
    HALO_ARCH("Halo Arch");

    companion object {
        fun fromName(name: String?): PlayerInterfaceStyle = when (name) {
            "HALF_DISC_VINYL", "Half-Disc Vinyl" -> UMTIFY_DEFAULT
            "EDITORIAL_GLASS", "Editorial Glass", "PHANTOM_TURNTABLE", "Phantom Turntable", "OBSIDIAN_DIAL" -> UMTIFY_DEFAULT
            "VINYL_RISING", "VINYL_SLEEVE", "MINIMAL_STUDIO", "NEUMORPHIC_HALO", "TEARDROP_CARD", "AURA_ORBIT", "FLOATING_FRAME", "SPLIT_HORIZON" -> UMTIFY_DEFAULT
            else -> entries.firstOrNull { it.name == name } ?: UMTIFY_DEFAULT
        }
    }
}

enum class PlayerColorVariant(
    val displayName: String,
    val previewPrimary: Color,
    val previewSecondary: Color,
) {
    DYNAMIC_COVER("Dynamic", Color(0xFF8FB8DE), Color(0xFF1A222E)),
    OBSIDIAN_DARK("Dark", Color(0xFFF2F4F8), Color(0xFF171B22)),
    OLIVE_MOSS("Olive", Color(0xFFDFC79A), Color(0xFF262F24)),
    TERRACOTTA_BRONZE("Terracotta", Color(0xFFF3CFA0), Color(0xFF7A462B)),
    OCEAN_SLATE("Ocean", Color(0xFF8ADCE6), Color(0xFF25444D)),
    MIDNIGHT_INDIGO("Midnight", Color(0xFF9AB2FF), Color(0xFF171F3A)),
    BURGUNDY_VELVET("Velvet", Color(0xFFF2A8BE), Color(0xFF441A28)),
    ESPRESSO_GOLD("Espresso", Color(0xFFE5BC7A), Color(0xFF2E221B)),
    FOREST_PINE("Pine", Color(0xFF8ED6BA), Color(0xFF152D26));

    companion object {
        fun fromName(name: String?): PlayerColorVariant =
            entries.firstOrNull { it.name == name } ?: DYNAMIC_COVER
    }
}

@Immutable
data class PlayerResolvedColors(
    val bgTop: Color,
    val bgMid: Color,
    val bgBottom: Color,
    val cardSurface: Color,
    val onCardSurface: Color,
    val cardBorder: Color,
    val controlSurface: Color,
    val onControlSurface: Color,
    val dockSurface: Color,
    val onDockSurface: Color,
    val pillSurface: Color,
    val onPillSurface: Color,
    val primaryAccent: Color,
    val onPrimaryAccent: Color,
    val onAccent: Color,
    val secondaryAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val iconTint: Color,
    val isLightSurface: Boolean,
)

fun Modifier.playerInterfaceBackground(colors: PlayerResolvedColors): Modifier =
    background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
        .drawBehind {
            drawRect(
                Brush.radialGradient(
                    colors = listOf(colors.primaryAccent.copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.28f),
                    radius = maxOf(size.width, size.height) * 0.82f,
                ),
            )
        }

private fun Color.darkenForPlayer(factor: Float): Color =
    Color(red * factor, green * factor, blue * factor)

private fun buildResolvedColors(
    bgTop: Color,
    bgMid: Color,
    bgBottom: Color,
    cardSurface: Color,
    cardBorder: Color,
    controlSurface: Color,
    dockSurface: Color,
    pillSurface: Color,
    primaryAccent: Color,
    secondaryAccent: Color,
    isLightSurface: Boolean,
): PlayerResolvedColors {
    val onAccent = primaryAccent.autoContrastForeground()
    return PlayerResolvedColors(
        bgTop = bgTop,
        bgMid = bgMid,
        bgBottom = bgBottom,
        cardSurface = cardSurface,
        onCardSurface = if (isLightSurface) Color(0xFF161820) else Color(0xFFF6F7FB),
        cardBorder = cardBorder,
        controlSurface = controlSurface,
        onControlSurface = if (isLightSurface) Color(0xFF161820) else Color(0xFFF6F7FB),
        dockSurface = dockSurface,
        onDockSurface = if (isLightSurface) Color(0xFF161820) else Color(0xFFF6F7FB),
        pillSurface = pillSurface,
        onPillSurface = if (isLightSurface) Color(0xFF3A3F50) else Color(0xFFD8DCE6),
        primaryAccent = primaryAccent,
        onPrimaryAccent = onAccent,
        onAccent = onAccent,
        secondaryAccent = secondaryAccent,
        textPrimary = if (isLightSurface) Color(0xFF161820) else Color(0xFFF8F9FC),
        textSecondary = if (isLightSurface) Color(0xFF5A6072) else Color(0xFFC2C7D4),
        iconTint = if (isLightSurface) Color(0xFF161820) else Color(0xFFF8F9FC),
        isLightSurface = isLightSurface,
    )
}

fun resolvePlayerColors(
    variant: PlayerColorVariant,
    dynamicPrimary: Color = Color(0xFF8FB8DE),
    dynamicSecondary: Color = Color(0xFFB8D4EC),
    dynamicBgTop: Color = Color(0xFF1E2632),
    dynamicBgMid: Color = Color(0xFF131820),
    dynamicBgBottom: Color = Color(0xFF0A0D12),
    dynamicPalette: List<Color> = emptyList(),
): PlayerResolvedColors = when (variant) {
    PlayerColorVariant.DYNAMIC_COVER -> buildResolvedColors(
        bgTop = dynamicPalette.getOrNull(0)?.darkenForPlayer(0.34f) ?: dynamicBgTop,
        bgMid = dynamicPalette.getOrNull(1)?.darkenForPlayer(0.24f) ?: dynamicBgMid,
        bgBottom = dynamicPalette.getOrNull(2)?.darkenForPlayer(0.16f) ?: dynamicBgBottom,
        cardSurface = Color(0xFF181C24).copy(alpha = 0.86f),
        cardBorder = Color.White.copy(alpha = 0.14f),
        controlSurface = Color(0xFF232834),
        dockSurface = Color(0xFF161A22).copy(alpha = 0.92f),
        pillSurface = Color(0xFF1B202A),
        primaryAccent = dynamicPalette.getOrNull(0) ?: dynamicPrimary,
        secondaryAccent = dynamicPalette.getOrNull(1) ?: dynamicSecondary,
        isLightSurface = false,
    )

    PlayerColorVariant.OBSIDIAN_DARK -> buildResolvedColors(
        bgTop = Color(0xFF20242B),
        bgMid = Color(0xFF12151B),
        bgBottom = Color(0xFF080A0F),
        cardSurface = Color(0xFF101014).copy(alpha = 0.68f),
        cardBorder = Color.White.copy(alpha = 0.14f),
        controlSurface = Color(0xFF14141A).copy(alpha = 0.72f),
        dockSurface = Color(0xFF0C0C10).copy(alpha = 0.78f),
        pillSurface = Color(0xFF121218).copy(alpha = 0.72f),
        primaryAccent = Color(0xFFF2F4F8),
        secondaryAccent = Color(0xFFB8C0D0),
        isLightSurface = false,
    )

    PlayerColorVariant.OLIVE_MOSS -> buildResolvedColors(
        bgTop = Color(0xFF262F24),
        bgMid = Color(0xFF1D241B),
        bgBottom = Color(0xFF121711),
        cardSurface = Color(0xFF2F3A2C),
        cardBorder = Color(0xFFDFC79A).copy(alpha = 0.22f),
        controlSurface = Color(0xFF394635),
        dockSurface = Color(0xFF242D22),
        pillSurface = Color(0xFF2A3427),
        primaryAccent = Color(0xFFDFC79A),
        secondaryAccent = Color(0xFFC0CCB4),
        isLightSurface = false,
    )

    PlayerColorVariant.TERRACOTTA_BRONZE -> buildResolvedColors(
        bgTop = Color(0xFF5C3820),
        bgMid = Color(0xFF392314),
        bgBottom = Color(0xFF1D110A),
        cardSurface = Color(0xFF5D341F).copy(alpha = 0.90f),
        cardBorder = Color(0xFFF3CFA0).copy(alpha = 0.24f),
        controlSurface = Color(0xFF6F3F26),
        dockSurface = Color(0xFF3D2113),
        pillSurface = Color(0xFF4A2918),
        primaryAccent = Color(0xFFF3CFA0),
        secondaryAccent = Color(0xFFE0A570),
        isLightSurface = false,
    )

    PlayerColorVariant.OCEAN_SLATE -> buildResolvedColors(
        bgTop = Color(0xFF25444D),
        bgMid = Color(0xFF182E36),
        bgBottom = Color(0xFF0E1C21),
        cardSurface = Color(0xFF203A43),
        cardBorder = Color(0xFF8ADCE6).copy(alpha = 0.22f),
        controlSurface = Color(0xFF284852),
        dockSurface = Color(0xFF172C33),
        pillSurface = Color(0xFF1C343C),
        primaryAccent = Color(0xFF8ADCE6),
        secondaryAccent = Color(0xFFBDECF2),
        isLightSurface = false,
    )

    PlayerColorVariant.MIDNIGHT_INDIGO -> buildResolvedColors(
        bgTop = Color(0xFF171F3A),
        bgMid = Color(0xFF10162B),
        bgBottom = Color(0xFF090D1A),
        cardSurface = Color(0xFF1E2849),
        cardBorder = Color(0xFF9AB2FF).copy(alpha = 0.22f),
        controlSurface = Color(0xFF26335C),
        dockSurface = Color(0xFF151C36),
        pillSurface = Color(0xFF1A2342),
        primaryAccent = Color(0xFF9AB2FF),
        secondaryAccent = Color(0xFFC9D6FF),
        isLightSurface = false,
    )

    PlayerColorVariant.BURGUNDY_VELVET -> buildResolvedColors(
        bgTop = Color(0xFF441A28),
        bgMid = Color(0xFF2B1019),
        bgBottom = Color(0xFF16080D),
        cardSurface = Color(0xFF4F1F2F),
        cardBorder = Color(0xFFF2A8BE).copy(alpha = 0.22f),
        controlSurface = Color(0xFF5D2638),
        dockSurface = Color(0xFF36131F),
        pillSurface = Color(0xFF421826),
        primaryAccent = Color(0xFFF2A8BE),
        secondaryAccent = Color(0xFFF9D1DD),
        isLightSurface = false,
    )

    PlayerColorVariant.ESPRESSO_GOLD -> buildResolvedColors(
        bgTop = Color(0xFF2E221B),
        bgMid = Color(0xFF1F1712),
        bgBottom = Color(0xFF120D0A),
        cardSurface = Color(0xFF382A21),
        cardBorder = Color(0xFFE5BC7A).copy(alpha = 0.24f),
        controlSurface = Color(0xFF443328),
        dockSurface = Color(0xFF261C16),
        pillSurface = Color(0xFF30231C),
        primaryAccent = Color(0xFFE5BC7A),
        secondaryAccent = Color(0xFFF2D8AC),
        isLightSurface = false,
    )

    PlayerColorVariant.FOREST_PINE -> buildResolvedColors(
        bgTop = Color(0xFF152D26),
        bgMid = Color(0xFF0E201B),
        bgBottom = Color(0xFF081310),
        cardSurface = Color(0xFF1B3830),
        cardBorder = Color(0xFF8ED6BA).copy(alpha = 0.22f),
        controlSurface = Color(0xFF22453B),
        dockSurface = Color(0xFF122620),
        pillSurface = Color(0xFF173028),
        primaryAccent = Color(0xFF8ED6BA),
        secondaryAccent = Color(0xFFC1EAD9),
        isLightSurface = false,
    )
}
