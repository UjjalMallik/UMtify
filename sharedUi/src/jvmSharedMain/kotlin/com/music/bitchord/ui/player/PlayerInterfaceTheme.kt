package com.music.bitchord.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

enum class PlayerInterfaceStyle(val displayName: String) {
    UMTIFY_DEFAULT("UMtify (Default)"),
    ARCH_DROP("Arch Drop"),
    VINYL_SLEEVE("Vinyl Sleeve"),
    NEUMORPHIC_HALO("Neumorphic Halo"),
    TEARDROP_CARD("Teardrop Card"),
    AURA_ORBIT("Aura Orbit"),
    OBSIDIAN_DIAL("Obsidian Dial");

    companion object {
        fun fromName(name: String?): PlayerInterfaceStyle =
            entries.firstOrNull { it.name == name } ?: UMTIFY_DEFAULT
    }
}

enum class PlayerColorVariant(
    val displayName: String,
    val previewPrimary: Color,
    val previewSecondary: Color,
) {
    DYNAMIC_COVER("Dynamic", Color(0xFF1DB954), Color(0xFF1A1D24)),
    OBSIDIAN_DARK("Obsidian Dark", Color(0xFFFF453A), Color(0xFF0A0A0C)),
    OLIVE_MOSS("Olive", Color(0xFFE2C792), Color(0xFF232B21)),
    TERRACOTTA_BRONZE("Terracotta", Color(0xFFF5D2A4), Color(0xFF8C5332)),
    OCEAN_SLATE("Ocean Slate", Color(0xFF7EDCE6), Color(0xFF2F4F58)),
    MIDNIGHT_INDIGO("Midnight", Color(0xFF8FA8FF), Color(0xFF151B33)),
    BURGUNDY_VELVET("Velvet Wine", Color(0xFFF4A2B8), Color(0xFF421826)),
    FROST_MIST("Frost Light", Color(0xFF7B68EE), Color(0xFFF2F4FA));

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
    val cardBorder: Color,
    val controlSurface: Color,
    val primaryAccent: Color,
    val secondaryAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val iconTint: Color,
    val isLightSurface: Boolean,
)

fun resolvePlayerColors(
    variant: PlayerColorVariant,
    dynamicPrimary: Color = Color(0xFF1DB954),
    dynamicSecondary: Color = Color(0xFF63E6BE),
    dynamicBgTop: Color = Color(0xFF1A2228),
    dynamicBgMid: Color = Color(0xFF10151A),
    dynamicBgBottom: Color = Color(0xFF090B0E),
): PlayerResolvedColors = when (variant) {
    PlayerColorVariant.DYNAMIC_COVER -> PlayerResolvedColors(
        bgTop = dynamicBgTop,
        bgMid = dynamicBgMid,
        bgBottom = dynamicBgBottom,
        cardSurface = Color.White.copy(alpha = 0.08f),
        cardBorder = Color.White.copy(alpha = 0.14f),
        controlSurface = Color.White.copy(alpha = 0.12f),
        primaryAccent = dynamicPrimary,
        secondaryAccent = dynamicSecondary,
        textPrimary = Color.White,
        textSecondary = Color.White.copy(alpha = 0.72f),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.OBSIDIAN_DARK -> PlayerResolvedColors(
        bgTop = Color(0xFF0A0A0C),
        bgMid = Color(0xFF101014),
        bgBottom = Color(0xFF141418),
        cardSurface = Color(0xFF1C1C22),
        cardBorder = Color.White.copy(alpha = 0.10f),
        controlSurface = Color(0xFF24242C),
        primaryAccent = Color(0xFFFF453A),
        secondaryAccent = Color(0xFFE5E5EA),
        textPrimary = Color.White,
        textSecondary = Color(0xFFA0A0AB),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.OLIVE_MOSS -> PlayerResolvedColors(
        bgTop = Color(0xFF232B21),
        bgMid = Color(0xFF344231),
        bgBottom = Color(0xFF1B221A),
        cardSurface = Color(0xFF3B4A37),
        cardBorder = Color(0xFFE2C792).copy(alpha = 0.22f),
        controlSurface = Color(0xFF43533E),
        primaryAccent = Color(0xFFE2C792),
        secondaryAccent = Color(0xFFC5D1B8),
        textPrimary = Color(0xFFF7F5EE),
        textSecondary = Color(0xFFD0D8C8),
        iconTint = Color(0xFFF7F5EE),
        isLightSurface = false,
    )

    PlayerColorVariant.TERRACOTTA_BRONZE -> PlayerResolvedColors(
        bgTop = Color(0xFF8C5332),
        bgMid = Color(0xFF5E341E),
        bgBottom = Color(0xFF2C1910),
        cardSurface = Color(0xFF6B3C23).copy(alpha = 0.86f),
        cardBorder = Color(0xFFF5D2A4).copy(alpha = 0.24f),
        controlSurface = Color(0xFF7B472B),
        primaryAccent = Color(0xFFF5D2A4),
        secondaryAccent = Color(0xFFE6A972),
        textPrimary = Color.White,
        textSecondary = Color(0xFFF2DFC9),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.OCEAN_SLATE -> PlayerResolvedColors(
        bgTop = Color(0xFF2F4F58),
        bgMid = Color(0xFF1F363D),
        bgBottom = Color(0xFF122026),
        cardSurface = Color(0xFF27424A),
        cardBorder = Color(0xFF7EDCE6).copy(alpha = 0.22f),
        controlSurface = Color(0xFF2E4D56),
        primaryAccent = Color(0xFF7EDCE6),
        secondaryAccent = Color(0xFFB6EFF5),
        textPrimary = Color.White,
        textSecondary = Color(0xFFC5DDE1),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.MIDNIGHT_INDIGO -> PlayerResolvedColors(
        bgTop = Color(0xFF151B33),
        bgMid = Color(0xFF1E2749),
        bgBottom = Color(0xFF0D1122),
        cardSurface = Color(0xFF242F56),
        cardBorder = Color(0xFF8FA8FF).copy(alpha = 0.22f),
        controlSurface = Color(0xFF2C3866),
        primaryAccent = Color(0xFF8FA8FF),
        secondaryAccent = Color(0xFFC3D1FF),
        textPrimary = Color.White,
        textSecondary = Color(0xFFC2CAE8),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.BURGUNDY_VELVET -> PlayerResolvedColors(
        bgTop = Color(0xFF421826),
        bgMid = Color(0xFF2B1019),
        bgBottom = Color(0xFF18090E),
        cardSurface = Color(0xFF4D1E2E),
        cardBorder = Color(0xFFF4A2B8).copy(alpha = 0.22f),
        controlSurface = Color(0xFF5A2436),
        primaryAccent = Color(0xFFF4A2B8),
        secondaryAccent = Color(0xFFFAD0DC),
        textPrimary = Color.White,
        textSecondary = Color(0xFFE5C4CE),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.FROST_MIST -> PlayerResolvedColors(
        bgTop = Color(0xFFF2F4FA),
        bgMid = Color(0xFFECEFF8),
        bgBottom = Color(0xFFE6EAF5),
        cardSurface = Color(0xFFFFFFFF),
        cardBorder = Color(0xFF7B68EE).copy(alpha = 0.16f),
        controlSurface = Color(0xFFE9ECF6),
        primaryAccent = Color(0xFF7B68EE),
        secondaryAccent = Color(0xFF5D4BD6),
        textPrimary = Color(0xFF181A22),
        textSecondary = Color(0xFF555B6E),
        iconTint = Color(0xFF181A22),
        isLightSurface = true,
    )
}
