package com.music.bitchord.ui.theme

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.music.bitchord.R

// Apple Music's signature red. No longer the primary accent, but kept for the
// spots (Replay's rank badge) that want that specific red regardless of theme.
val AccentRed = Color(0xFFFA2D48)

/**
 * Fixed Dark (non-AMOLED): a lifted slate ladder, clearly distinct from
 * AMOLED pure black. Every container role is specified — unspecified roles
 * fall back to Material3 baseline defaults, which previously made sheets and
 * elevated surfaces neither slate nor black.
 */
internal val DarkColors = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    background = Color(0xFF12161F),
    onBackground = Color.White,
    surface = Color(0xFF171C27),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF222A38),
    onSurfaceVariant = Color(0xFF9AA3B2),
    outline = Color(0xFF3D4657),
    outlineVariant = Color(0xFF2A3242),
    surfaceTint = Color(0xFF5B6B84),
    scrim = Color(0xFF05070A),
    surfaceDim = Color(0xFF0E1219),
    surfaceBright = Color(0xFF384357),
    surfaceContainerLowest = Color(0xFF0B0E14),
    surfaceContainerLow = Color(0xFF1A202C),
    surfaceContainer = Color(0xFF1E2532),
    surfaceContainerHigh = Color(0xFF27303F),
    surfaceContainerHighest = Color(0xFF313B4D),
)

/**
 * Dark AMOLED: true #000000 backgrounds/surfaces, strictly for when the user
 * explicitly selects AMOLED. [surfaceTint] is black so elevation overlays
 * (surfaceColorAtElevation) cannot lift the floor off pure black.
 */
internal val AmoledDarkColors = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    background = Color(0xFF000000),
    onBackground = Color.White,
    surface = Color(0xFF000000),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF101014),
    onSurfaceVariant = Color(0xFF8E8E93),
    outline = Color(0x24FFFFFF),
    outlineVariant = Color(0x29FFFFFF),
    surfaceTint = Color.Black,
    scrim = Color.Black,
    surfaceDim = Color(0xFF000000),
    surfaceBright = Color(0xFF17171C),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF000000),
    surfaceContainer = Color(0xFF000000),
    surfaceContainerHigh = Color(0xFF0B0B0E),
    surfaceContainerHighest = Color(0xFF121216),
)

val LocalAmoledBlack = compositionLocalOf { true }

/**
 * Ambient backdrop colours behind Home/Library/Settings.
 *
 * Dynamic gets the colour-graded top-down falloff from
 * [dynamicAmbientColors]: a controlled-chroma seed wash (24% blend)
 * behind the top header/hero, through the scheme background, down to a
 * visibly tinted deep slate (11.5% blend) across the lower shelves —
 * replacing the old diagonal
 * gradient whose bottom stop lerped 35% toward the bright tertiary and
 * flooded the whole screen with chroma. Fixed Dark keeps its exact
 * previous diagonal slate gradient, and Dark AMOLED stays true #000000
 * with no gradient. Static brush, no animation; blur remains
 * static-chrome-only.
 */
internal fun ambientBackdropColors(
    scheme: ColorScheme,
    amoled: Boolean,
    dynamic: Boolean = false,
): List<Color> =
    when {
        amoled -> listOf(Color.Black, Color.Black, Color.Black)
        dynamic -> dynamicAmbientColors(scheme)
        else -> listOf(
            scheme.surfaceContainerHighest,
            scheme.background,
            lerp(scheme.background, scheme.tertiary, 0.35f),
        )
    }

internal fun ambientBackdropBrush(
    scheme: ColorScheme,
    amoled: Boolean,
    dynamic: Boolean = false,
): Brush =
    if (dynamic && !amoled) {
        // Top-down falloff: wash at the header, settled by the lower third.
        val stops = ambientBackdropColors(scheme, amoled, dynamic)
        Brush.verticalGradient(
            colorStops = arrayOf(
                0f to stops[0],
                0.32f to stops[1],
                0.64f to stops[2],
                1f to stops[3],
            ),
        )
    } else {
        Brush.linearGradient(ambientBackdropColors(scheme, amoled, dynamic))
    }

/**
 * Plus Jakarta Sans, a clean geometric sans in the same spirit as the
 * previous face, but open-source (SIL OFL 1.1) and shipped as one 173 KB
 * variable font instead of five ~2.2 MB static cuts. Each weight the type
 * scale asks for is a stop on the file's `wght` axis; Compose synthesises
 * nothing, so every weight used must be declared here.
 */
@OptIn(ExperimentalTextApi::class)
val JakartaSans = FontFamily(
    Font(
        R.font.plus_jakarta_sans, FontWeight.W400,
        variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
    Font(
        R.font.plus_jakarta_sans, FontWeight.W500,
        variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
    Font(
        R.font.plus_jakarta_sans, FontWeight.W600,
        variationSettings = FontVariation.Settings(FontVariation.weight(600)),
    ),
    Font(
        R.font.plus_jakarta_sans, FontWeight.W700,
        variationSettings = FontVariation.Settings(FontVariation.weight(700)),
    ),
    Font(
        R.font.plus_jakarta_sans, FontWeight.W800,
        variationSettings = FontVariation.Settings(FontVariation.weight(800)),
    ),
)

// Heavy, tight typography — the backbone of the Apple Music look.
internal val BitChordTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 34.sp, letterSpacing = (-0.8).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 30.sp, letterSpacing = (-0.7).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.W700, fontSize = 22.sp, letterSpacing = (-0.4).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.W700, fontSize = 20.sp, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 16.sp, letterSpacing = (-0.2).sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.W400, fontSize = 16.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.W400, fontSize = 14.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 12.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.W600, fontSize = 11.sp),
).withFamily(JakartaSans)

/**
 * The app's type scale, optionally set in [family]. Every size, weight and
 * tracking is the theme's own; only the face changes, so a listener's font
 * keeps the hierarchy and line spacing the rest of the UI was laid out for.
 */
fun appTypography(family: FontFamily?): Typography =
    if (family == null) BitChordTypography else BitChordTypography.withFamily(family)

/**
 * A single-file face from [file], as the listener imported it.
 *
 * One file, so every weight resolves to it: a font shipped without a bold cut
 * still ends up bold-looking nowhere, which is the shape of the file and not
 * something to fake by synthesising one.
 */
fun customFontFamily(file: java.io.File): FontFamily =
    FontFamily(Font(file))

/** Applies [family] to every style in the scale, so nothing is left on Roboto. */
private fun Typography.withFamily(family: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)

/** Dark-only theme: AMOLED pure black by default, otherwise the fixed dark
 * palette, unless a cover-derived dynamic [colorScheme] is supplied. */
@Composable
fun BitChordTheme(
    amoledBlack: Boolean = true,
    /** The cover-derived scheme of the dynamic theme, or null for the fixed palettes. */
    colorScheme: ColorScheme? = null,
    /** [appTypography] with the listener's imported face, or the theme's own. */
    typography: Typography = BitChordTypography,
    content: @Composable () -> Unit,
) {
    val resolvedScheme = colorScheme ?: if (amoledBlack) AmoledDarkColors else DarkColors
    // AMOLED is only in effect for the fixed palette; a dynamic scheme
    // overrides it, so the local must not claim AMOLED inside Dynamic.
    CompositionLocalProvider(LocalAmoledBlack provides (amoledBlack && colorScheme == null)) {
        MaterialTheme(
            colorScheme = resolvedScheme,
            typography = typography,
            content = content,
        )
    }
}

/**
 * Draws the status and navigation bar glyphs dark or light.
 *
 * `enableEdgeToEdge()` decides this from the *system* dark-mode setting, which
 * is the wrong input for a dark-only app on a phone in light mode: dark glyphs
 * on the app's dark bars, invisible. The bars have to follow the content the
 * app is actually painting. Hence a parameter rather than reading it here.
 */
@Composable
fun SystemBarIcons(dark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    val window = findWindow(view) ?: return
    SideEffect {
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = dark
            isAppearanceLightNavigationBars = dark
        }
    }
}

