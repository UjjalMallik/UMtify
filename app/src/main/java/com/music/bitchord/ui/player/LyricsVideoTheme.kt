package com.music.bitchord.ui.player

/** How a theme dresses its background, drawn procedurally by the renderer. */
internal enum class LyricsVideoDecoration {
    COVER_BLUR,
    GLASS_PANEL,
    MINIMAL_RULES,
    AURORA_RIBBONS,
    NEON_GRID,
    SUNSET_SUN,
    OCEAN_WAVES,
    ROSE_PETALS,
    EDITORIAL_RULES,
    STARFIELD,
    MIST_LAYERS,
    STAGE_BEAMS,
}

/**
 * One premium lyrics-video theme: palette, background treatment and type
 * accent in one value, shared by the frame renderer (which draws it at
 * 1080x1920) and the sheet's live previews (which mirror the same palette),
 * so the tile the reader picks is the video they get. Colours are ARGB longs
 * so both Android Canvas and Compose can read them without conversion tables.
 */
internal enum class LyricsVideoTheme(
    val label: String,
    val top: Long,
    val bottom: Long,
    val accent: Long,
    val secondary: Long,
    val glow: Long,
    val text: Long,
    val decoration: LyricsVideoDecoration,
    /** Editorial themes set the passage off the left edge, not centred. */
    val leftAligned: Boolean = false,
    /** Extra tracking on the sung line, the theme's typography accent. */
    val letterSpacing: Float = 0f,
    /** A frosted panel behind the passage instead of full-bleed type. */
    val glassPanel: Boolean = false,
) {
    AMBIENT_BLUR(
        label = "Ambient Blur",
        top = 0xFF141A26, bottom = 0xFF07090F,
        accent = 0xFF8FD0FF, secondary = 0xFFC9A7FF, glow = 0xFF4A90D9,
        text = 0xFFFFFFFF,
        decoration = LyricsVideoDecoration.COVER_BLUR,
        glassPanel = true,
    ),
    DEEP_GLASS(
        label = "Deep Glass",
        top = 0xFF10182E, bottom = 0xFF05070F,
        accent = 0xFF6EA8FF, secondary = 0xFF9BE7FF, glow = 0xFF2D5FBE,
        text = 0xFFF2F7FF,
        decoration = LyricsVideoDecoration.GLASS_PANEL,
        glassPanel = true,
    ),
    MINIMAL_DARK(
        label = "Minimal Dark",
        top = 0xFF17171C, bottom = 0xFF08080A,
        accent = 0xFFFFFFFF, secondary = 0xFF9A9AA5, glow = 0xFF55555F,
        text = 0xFFFFFFFF,
        decoration = LyricsVideoDecoration.MINIMAL_RULES,
        letterSpacing = 0.01f,
    ),
    GOLDEN_AURORA(
        label = "Golden Aurora",
        top = 0xFF241708, bottom = 0xFF0B0603,
        accent = 0xFFFFCD6E, secondary = 0xFFFF9E57, glow = 0xFFFFBE5A,
        text = 0xFFFFF6E8,
        decoration = LyricsVideoDecoration.AURORA_RIBBONS,
    ),
    NEON_PULSE(
        label = "Neon Pulse",
        top = 0xFF0D0221, bottom = 0xFF05010F,
        accent = 0xFFFF3DF2, secondary = 0xFF22E6FF, glow = 0xFF8B2DFF,
        text = 0xFFFDF4FF,
        decoration = LyricsVideoDecoration.NEON_GRID,
        letterSpacing = 0.02f,
    ),
    SUNSET_GRADIENT(
        label = "Sunset Gradient",
        top = 0xFF2B1055, bottom = 0xFF7A2E4D,
        accent = 0xFFFFB35C, secondary = 0xFFFF6E7F, glow = 0xFFFF8C5A,
        text = 0xFFFFFFFF,
        decoration = LyricsVideoDecoration.SUNSET_SUN,
    ),
    OCEAN_DEPTH(
        label = "Ocean Depth",
        top = 0xFF04263B, bottom = 0xFF010D18,
        accent = 0xFF3FE0C5, secondary = 0xFF4AA8FF, glow = 0xFF0E7C86,
        text = 0xFFEFFCFF,
        decoration = LyricsVideoDecoration.OCEAN_WAVES,
    ),
    ROSE_VELVET(
        label = "Rose Velvet",
        top = 0xFF2A0A18, bottom = 0xFF12040B,
        accent = 0xFFFF8FB3, secondary = 0xFFE8B4D8, glow = 0xFFA4133C,
        text = 0xFFFFF2F6,
        decoration = LyricsVideoDecoration.ROSE_PETALS,
        letterSpacing = 0.01f,
    ),
    MONO_EDITORIAL(
        label = "Mono Editorial",
        top = 0xFF111111, bottom = 0xFF000000,
        accent = 0xFFF5F0E6, secondary = 0xFF8A8578, glow = 0xFF3A382F,
        text = 0xFFF5F0E6,
        decoration = LyricsVideoDecoration.EDITORIAL_RULES,
        leftAligned = true,
        letterSpacing = 0.03f,
    ),
    COSMIC_STARS(
        label = "Cosmic Stars",
        top = 0xFF0B1030, bottom = 0xFF03040F,
        accent = 0xFFB8C6FF, secondary = 0xFFFFD6F5, glow = 0xFF5A4AE0,
        text = 0xFFF4F6FF,
        decoration = LyricsVideoDecoration.STARFIELD,
    ),
    EMERALD_MIST(
        label = "Emerald Mist",
        top = 0xFF06231A, bottom = 0xFF020F0A,
        accent = 0xFF5FE8B0, secondary = 0xFFB8F1CC, glow = 0xFF0E7A55,
        text = 0xFFF0FFF6,
        decoration = LyricsVideoDecoration.MIST_LAYERS,
    ),
    CRIMSON_STAGE(
        label = "Crimson Stage",
        top = 0xFF26060A, bottom = 0xFF0D0204,
        accent = 0xFFFF5252, secondary = 0xFFFFB35C, glow = 0xFFB71C1C,
        text = 0xFFFFF3F0,
        decoration = LyricsVideoDecoration.STAGE_BEAMS,
        letterSpacing = 0.01f,
    ),
}
