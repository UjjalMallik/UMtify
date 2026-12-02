package com.music.bitchord.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

enum class ActionDockStyle {
    BORDERLESS_MINIMAL,
    SOFT_CAPSULE_PILL,
    SCULPTED_NEUMORPHIC,
    HAIRLINE_OUTLINE,
    DECK_SEGMENTED,
    GLASS_RIBBON,
}

enum class PlayerInterfaceStyle(
    val displayName: String,
    val dockStyle: ActionDockStyle,
) {
    UMTIFY_DEFAULT("UMtify (Default)", ActionDockStyle.SOFT_CAPSULE_PILL),
    ARCH_DROP("Arch Drop", ActionDockStyle.SOFT_CAPSULE_PILL),
    VINYL_SLEEVE("Vinyl Sleeve", ActionDockStyle.HAIRLINE_OUTLINE),
    NEUMORPHIC_HALO("Neumorphic Halo", ActionDockStyle.SCULPTED_NEUMORPHIC),
    TEARDROP_CARD("Teardrop Card", ActionDockStyle.SOFT_CAPSULE_PILL),
    AURA_ORBIT("Aura Orbit", ActionDockStyle.BORDERLESS_MINIMAL),
    OBSIDIAN_DIAL("Obsidian Dial", ActionDockStyle.DECK_SEGMENTED),
    EDITORIAL_GLASS("Editorial Glass", ActionDockStyle.GLASS_RIBBON),
    MINIMAL_STUDIO("Minimal Studio", ActionDockStyle.BORDERLESS_MINIMAL),
    CASSETTE_DECK("Cassette Deck", ActionDockStyle.DECK_SEGMENTED),
    FLOATING_FRAME("Floating Frame", ActionDockStyle.HAIRLINE_OUTLINE),
    SPLIT_HORIZON("Split Horizon", ActionDockStyle.GLASS_RIBBON);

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
    DYNAMIC_COVER("Dynamic", Color(0xFF8FB8DE), Color(0xFF1A222E)),
    OBSIDIAN_DARK("Obsidian", Color(0xFFF2F4F8), Color(0xFF0B0C10)),
    OLIVE_MOSS("Olive", Color(0xFFDFC79A), Color(0xFF262F24)),
    TERRACOTTA_BRONZE("Terracotta", Color(0xFFF3CFA0), Color(0xFF7A462B)),
    OCEAN_SLATE("Ocean Slate", Color(0xFF8ADCE6), Color(0xFF25444D)),
    MIDNIGHT_INDIGO("Midnight", Color(0xFF9AB2FF), Color(0xFF171F3A)),
    BURGUNDY_VELVET("Velvet", Color(0xFFF2A8BE), Color(0xFF441A28)),
    ESPRESSO_GOLD("Espresso", Color(0xFFE5BC7A), Color(0xFF2E221B)),
    FOREST_PINE("Pine", Color(0xFF8ED6BA), Color(0xFF152D26)),
    FROST_LIGHT("Frost Light", Color(0xFF5A67D8), Color(0xFFF4F6FB));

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
    val onAccent: Color,
    val secondaryAccent: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val iconTint: Color,
    val isLightSurface: Boolean,
)

fun resolvePlayerColors(
    variant: PlayerColorVariant,
    dynamicPrimary: Color = Color(0xFF8FB8DE),
    dynamicSecondary: Color = Color(0xFFB8D4EC),
    dynamicBgTop: Color = Color(0xFF1E2632),
    dynamicBgMid: Color = Color(0xFF131820),
    dynamicBgBottom: Color = Color(0xFF0A0D12),
): PlayerResolvedColors = when (variant) {
    PlayerColorVariant.DYNAMIC_COVER -> PlayerResolvedColors(
        bgTop = dynamicBgTop,
        bgMid = dynamicBgMid,
        bgBottom = dynamicBgBottom,
        cardSurface = Color.White.copy(alpha = 0.08f),
        cardBorder = Color.White.copy(alpha = 0.14f),
        controlSurface = Color.White.copy(alpha = 0.12f),
        primaryAccent = dynamicPrimary,
        onAccent = Color(0xFF0B0E14),
        secondaryAccent = dynamicSecondary,
        textPrimary = Color.White,
        textSecondary = Color.White.copy(alpha = 0.72f),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.OBSIDIAN_DARK -> PlayerResolvedColors(
        bgTop = Color(0xFF0B0C10),
        bgMid = Color(0xFF14161D),
        bgBottom = Color(0xFF090A0D),
        cardSurface = Color(0xFF1B1E28),
        cardBorder = Color.White.copy(alpha = 0.10f),
        controlSurface = Color(0xFF242834),
        primaryAccent = Color(0xFFF2F4F8),
        onAccent = Color(0xFF0B0C10),
        secondaryAccent = Color(0xFFB8C0D0),
        textPrimary = Color(0xFFF8F9FC),
        textSecondary = Color(0xFFA0A6B6),
        iconTint = Color(0xFFF8F9FC),
        isLightSurface = false,
    )

    PlayerColorVariant.OLIVE_MOSS -> PlayerResolvedColors(
        bgTop = Color(0xFF262F24),
        bgMid = Color(0xFF1D241B),
        bgBottom = Color(0xFF121711),
        cardSurface = Color(0xFF2F3A2C),
        cardBorder = Color(0xFFDFC79A).copy(alpha = 0.22f),
        controlSurface = Color(0xFF394635),
        primaryAccent = Color(0xFFDFC79A),
        onAccent = Color(0xFF1A2018),
        secondaryAccent = Color(0xFFC0CCB4),
        textPrimary = Color(0xFFF6F4EC),
        textSecondary = Color(0xFFCBD3C2),
        iconTint = Color(0xFFF6F4EC),
        isLightSurface = false,
    )

    PlayerColorVariant.TERRACOTTA_BRONZE -> PlayerResolvedColors(
        bgTop = Color(0xFF7A462B),
        bgMid = Color(0xFF4E2B19),
        bgBottom = Color(0xFF26150D),
        cardSurface = Color(0xFF5D341F).copy(alpha = 0.88f),
        cardBorder = Color(0xFFF3CFA0).copy(alpha = 0.24f),
        controlSurface = Color(0xFF6F3F26),
        primaryAccent = Color(0xFFF3CFA0),
        onAccent = Color(0xFF26150D),
        secondaryAccent = Color(0xFFE0A570),
        textPrimary = Color.White,
        textSecondary = Color(0xFFF0DCC6),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.OCEAN_SLATE -> PlayerResolvedColors(
        bgTop = Color(0xFF25444D),
        bgMid = Color(0xFF182E36),
        bgBottom = Color(0xFF0E1C21),
        cardSurface = Color(0xFF203A43),
        cardBorder = Color(0xFF8ADCE6).copy(alpha = 0.22f),
        controlSurface = Color(0xFF284852),
        primaryAccent = Color(0xFF8ADCE6),
        onAccent = Color(0xFF0E1C21),
        secondaryAccent = Color(0xFFBDECF2),
        textPrimary = Color.White,
        textSecondary = Color(0xFFC3DCE0),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.MIDNIGHT_INDIGO -> PlayerResolvedColors(
        bgTop = Color(0xFF171F3A),
        bgMid = Color(0xFF10162B),
        bgBottom = Color(0xFF090D1A),
        cardSurface = Color(0xFF1E2849),
        cardBorder = Color(0xFF9AB2FF).copy(alpha = 0.22f),
        controlSurface = Color(0xFF26335C),
        primaryAccent = Color(0xFF9AB2FF),
        onAccent = Color(0xFF090D1A),
        secondaryAccent = Color(0xFFC9D6FF),
        textPrimary = Color.White,
        textSecondary = Color(0xFFC1C9E6),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.BURGUNDY_VELVET -> PlayerResolvedColors(
        bgTop = Color(0xFF441A28),
        bgMid = Color(0xFF2B1019),
        bgBottom = Color(0xFF16080D),
        cardSurface = Color(0xFF4F1F2F),
        cardBorder = Color(0xFFF2A8BE).copy(alpha = 0.22f),
        controlSurface = Color(0xFF5D2638),
        primaryAccent = Color(0xFFF2A8BE),
        onAccent = Color(0xFF16080D),
        secondaryAccent = Color(0xFFF9D1DD),
        textPrimary = Color.White,
        textSecondary = Color(0xFFE5C4CE),
        iconTint = Color.White,
        isLightSurface = false,
    )

    PlayerColorVariant.ESPRESSO_GOLD -> PlayerResolvedColors(
        bgTop = Color(0xFF2E221B),
        bgMid = Color(0xFF1F1712),
        bgBottom = Color(0xFF120D0A),
        cardSurface = Color(0xFF382A21),
        cardBorder = Color(0xFFE5BC7A).copy(alpha = 0.24f),
        controlSurface = Color(0xFF443328),
        primaryAccent = Color(0xFFE5BC7A),
        onAccent = Color(0xFF120D0A),
        secondaryAccent = Color(0xFFF2D8AC),
        textPrimary = Color(0xFFFAF6F0),
        textSecondary = Color(0xFFD6C9B8),
        iconTint = Color(0xFFFAF6F0),
        isLightSurface = false,
    )

    PlayerColorVariant.FOREST_PINE -> PlayerResolvedColors(
        bgTop = Color(0xFF152D26),
        bgMid = Color(0xFF0E201B),
        bgBottom = Color(0xFF081310),
        cardSurface = Color(0xFF1B3830),
        cardBorder = Color(0xFF8ED6BA).copy(alpha = 0.22f),
        controlSurface = Color(0xFF22453B),
        primaryAccent = Color(0xFF8ED6BA),
        onAccent = Color(0xFF081310),
        secondaryAccent = Color(0xFFC1EAD9),
        textPrimary = Color(0xFFF2FAF6),
        textSecondary = Color(0xFFBBD6CB),
        iconTint = Color(0xFFF2FAF6),
        isLightSurface = false,
    )

    PlayerColorVariant.FROST_LIGHT -> PlayerResolvedColors(
        bgTop = Color(0xFFF4F6FB),
        bgMid = Color(0xFFE8ECF5),
        bgBottom = Color(0xFFDFE5F2),
        cardSurface = Color(0xFFFFFFFF),
        cardBorder = Color(0xFF5A67D8).copy(alpha = 0.16f),
        controlSurface = Color(0xFFEAEFF8),
        primaryAccent = Color(0xFF5A67D8),
        onAccent = Color.White,
        secondaryAccent = Color(0xFF434190),
        textPrimary = Color(0xFF161820),
        textSecondary = Color(0xFF5A6072),
        iconTint = Color(0xFF161820),
        isLightSurface = true,
    )
}
