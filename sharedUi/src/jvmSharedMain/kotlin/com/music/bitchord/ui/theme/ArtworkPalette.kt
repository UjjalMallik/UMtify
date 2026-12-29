package com.music.bitchord.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.ImageBitmap
import coil3.compose.LocalPlatformContext
import com.music.bitchord.ui.graphics.ColorUtils
import com.music.bitchord.ui.graphics.forPixelAccess
import com.music.bitchord.ui.graphics.paletteSwatches
import com.music.bitchord.ui.graphics.toImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.ui.player.rememberRemoteArtworkUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The colours an album, playlist or artist page paints itself in.
 *
 * Apple Music's release pages are not one design tinted five ways — the whole
 * page is derived from the sleeve, down to which grey the metadata line is. So
 * rather than hand callers a raw swatch and let each of them guess, this is the
 * finished set: a page tint, an accent that is legible *on that tint*, and the
 * two text colours and hairline that go with them.
 *
 * Every value is theme-aware. The same sleeve yields a near-black tint in dark
 * mode and a pale wash of the same hue in light mode, which is the only way the
 * pages stay readable when the app's theme disagrees with the artwork's.
 */
@Immutable
data class ArtworkPalette(
    /** The page's background wash. */
    val background: Color,
    /**
     * The colour the artwork's own bottom edge blurs down to.
     *
     * A blur wide enough to lose the picture leaves the mean of what it
     * sampled, so a page that starts from this colour where the artwork stops
     * reads as that blur carrying on rather than as a second surface beginning.
     * Lighter than [background]. An artist page is this colour, flat, all the
     * way down under its photograph; a release page, whose sleeve sits in a
     * frame rather than bleeding into the page, is [background] instead.
     */
    val wash: Color,
    /** Fill for the glass buttons and chips that sit on [background]. */
    val elevated: Color,
    /** The artwork's own colour, contrast-corrected — titles, icons, Play. */
    val accent: Color,
    val onBackground: Color,
    val onBackgroundVariant: Color,
    val divider: Color,
)

/**
 * Colours that came with the artwork rather than from decoding it — Apple
 * Music publishes a background and a text colour for every artist photograph.
 */
@Immutable
data class ArtworkKeyColors(val background: Color, val accent: Color)

/**
 * The tonal set the player's controls are filled with, read off the sleeve.
 *
 * The player does not use the app's `primaryContainer` and `secondaryContainer`
 * directly any more. Those are theme roles, so every record got the same
 * purple discs under it; here the pastel and the deeper tone are both the
 * sleeve's own hue, and only the lightness is ours. The pair is deliberately
 * split the M3 way — a light container with dark content for the one filled
 * control, a dark container with light content for everything that sits around
 * it — so the play pill stays the single brightest thing in the transport.
 *
 * [glass] and [onGlass] are the same hue at low opacity, for the keys that are
 * off: they read as tinted glass rather than as grey holes in the backdrop.
 */
@Immutable
data class PlayerTones(
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val glass: Color,
    val onGlass: Color,
    val outline: Color,
    /**
     * The sleeve's mid-tone with its chroma pushed up: the transport's
     * coloured ambient shadow, liquid wash and refraction rim.
     */
    val accent: Color,
) {
    companion object {
        /**
         * What the controls are filled with where there is nothing to read:
         * a neutral sleeve, or one that has not been decoded yet.
         */
        val Neutral = PlayerTones(
            primaryContainer = Color(0xFFF2ECF6),
            onPrimaryContainer = Color(0xFF1E1726),
            secondaryContainer = Color(0xFF3A3444),
            onSecondaryContainer = Color(0xFFEDE6F5),
            glass = Color.White.copy(alpha = 0.09f),
            onGlass = Color.White.copy(alpha = 0.82f),
            outline = Color.White.copy(alpha = 0.16f),
            accent = Color(0xFF7C4DCC),
        )
    }
}

/**
 * One animated value behind a [State]: a single fraction [Animatable]
 * lerping [from] to [to], instead of one `animateColorAsState` per colour
 * read in the caller's scope. Seven palette animations used to recompose
 * whichever page asked for the palette on every frame of the fade; now the
 * fraction is read inside a derived state, so only a leaf that actually
 * reads [state] recomposes, and a caller that hands the state down (see
 * [rememberArtworkPaletteState]) does not recompose at all while colours
 * crossfade. With animation off the value is simply [to]: no Animatable
 * is ever driven.
 */
private class AnimatedValueState<T>(
    initial: T,
    private val lerp: (T, T, Float) -> T,
) {
    private var from by mutableStateOf(initial)
    private var to by mutableStateOf(initial)
    private val fraction = Animatable(1f)

    val state: State<T> = derivedStateOf {
        val f = fraction.value
        if (f >= 1f) to else lerp(from, to, f)
    }

    suspend fun animateTo(target: T, animate: Boolean, durationMs: Int) {
        if (!animate) {
            from = target
            to = target
            fraction.snapTo(1f)
            return
        }
        if (target == to && fraction.value >= 1f) return
        // Start from what is on screen right now, mid-fade included.
        from = state.value
        to = target
        fraction.snapTo(0f)
        fraction.animateTo(1f, tween(durationMs))
    }
}

private fun lerpPalette(from: ArtworkPalette, to: ArtworkPalette, f: Float): ArtworkPalette =
    ArtworkPalette(
        background = lerp(from.background, to.background, f),
        wash = lerp(from.wash, to.wash, f),
        elevated = lerp(from.elevated, to.elevated, f),
        accent = lerp(from.accent, to.accent, f),
        onBackground = lerp(from.onBackground, to.onBackground, f),
        onBackgroundVariant = lerp(from.onBackgroundVariant, to.onBackgroundVariant, f),
        divider = lerp(from.divider, to.divider, f),
    )

private fun lerpTones(from: PlayerTones, to: PlayerTones, f: Float): PlayerTones =
    PlayerTones(
        primaryContainer = lerp(from.primaryContainer, to.primaryContainer, f),
        onPrimaryContainer = lerp(from.onPrimaryContainer, to.onPrimaryContainer, f),
        secondaryContainer = lerp(from.secondaryContainer, to.secondaryContainer, f),
        onSecondaryContainer = lerp(from.onSecondaryContainer, to.onSecondaryContainer, f),
        glass = lerp(from.glass, to.glass, f),
        onGlass = lerp(from.onGlass, to.onGlass, f),
        outline = lerp(from.outline, to.outline, f),
        accent = lerp(from.accent, to.accent, f),
    )

/**
 * Pulls [ArtworkPalette] out of the artwork at [imageUrl], or out of
 * [keyColors] when the source already supplied them and there is nothing to
 * decode.
 *
 * Artwork that has already been read once is tinted on the very first frame,
 * off [seedCache] — a sheet opened from a page it shares a cover with, or a
 * page opened twice, has nothing to wait for and nothing to fade. Only a sleeve
 * genuinely being seen for the first time starts from the theme's own colours
 * and warms into the artwork's, so it never flashes a placeholder tint.
 * "Reduce animation" turns that crossfade into a cut.
 */
@Composable
fun rememberArtworkPalette(
    imageUrl: String?,
    dark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    artPx: Int = CARD_ART_PX,
    keyColors: ArtworkKeyColors? = null,
): ArtworkPalette = rememberArtworkPaletteState(imageUrl, dark, artPx, keyColors).value

/**
 * [rememberArtworkPalette] as a [State] the caller does not read: hand it
 * to the leaf that paints with it and the crossfade recomposes that leaf
 * alone, never the page above it. This is the form a root that only needs
 * one colour (a page background behind a tab switcher, say) should take —
 * reading `.value.background` in a small leaf, or deriving a
 * `State<Color>` from this, keeps the fade out of the root's scope.
 */
@Composable
fun rememberArtworkPaletteState(
    imageUrl: String?,
    dark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    /**
     * The artwork size to read, which should be whichever one the surface
     * already has on screen, matching the backdrop drawn from it.
     *
     * A quantiser cares about a thumbnail's resolution no more than a blur
     * does, so the only thing this choice decides is whether the read comes
     * out of the cache or off the network.
     */
    artPx: Int = CARD_ART_PX,
    keyColors: ArtworkKeyColors? = null,
): State<ArtworkPalette> {
    val scheme = MaterialTheme.colorScheme
    val reduceAnimation by PlayerPlatform.host.settings.reduceAnimation.collectAsStateWithLifecycle()
    // Always asked, so the composable call is unconditional; handed nothing to
    // read when the colours are already in hand.
    val decoded = rememberArtworkSeed(if (keyColors == null) imageUrl else null, artPx)
    val seed = keyColors?.toSeed() ?: decoded
    // Whether the colours were there from the first frame. If they were, there
    // is nothing to crossfade *from* and animating would only put a delay in
    // front of a surface that could already be right.
    val knownUpFront = remember(imageUrl) { decoded != null }

    val target = remember(seed, dark, scheme) {
        seed?.toPalette(dark) ?: ArtworkPalette(
            background = scheme.background,
            wash = scheme.background,
            elevated = scheme.surfaceVariant,
            accent = scheme.primary,
            onBackground = scheme.onBackground,
            onBackgroundVariant = scheme.onSurfaceVariant,
            divider = scheme.outline,
        )
    }

    val animated = remember { AnimatedValueState(target, ::lerpPalette) }
    val animate = !reduceAnimation && !knownUpFront
    LaunchedEffect(target, animate) {
        animated.animateTo(target, animate, TINT_FADE_MS)
    }
    return animated.state
}

/**
 * Leaf form of [rememberArtworkPaletteState]: [content] is the only scope
 * that recomposes while the palette crossfades.
 */
@Composable
fun WithArtworkPalette(
    imageUrl: String?,
    dark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    artPx: Int = CARD_ART_PX,
    keyColors: ArtworkKeyColors? = null,
    content: @Composable (ArtworkPalette) -> Unit,
) {
    val palette by rememberArtworkPaletteState(imageUrl, dark, artPx, keyColors)
    content(palette)
}

/**
 * Reads top-band relative luminance from the cached palette decode.
 * Returns raw artwork luminance without applying top scrim calculations.
 */
@Composable
fun rememberArtworkTopBandLuminance(
    imageUrl: String?,
    artPx: Int = CARD_ART_PX,
    trackKey: String? = null,
): Float? = rememberArtworkSeed(imageUrl, artPx, trackKey)?.topBandLuminance

/**
 * The pale tint the player sets its secondary text and glyphs in, or null
 * until the artwork has been read — and for artwork with no colour worth
 * echoing — so the player keeps its plain white rather than showing a
 * placeholder grey that reads as the colour having gone wrong.
 *
 * Not [ArtworkPalette.onBackgroundVariant], though it is lifted the same way:
 * that one always starts from the sleeve's most common colour, and on a cover
 * that is mostly black that colour is a near-black whose hue nobody can see.
 * HSL still gives it one — a black with a trace of red in it is "pink" at full
 * saturation — and lifting it pale put a pink on the player that is nowhere
 * on the cover. So the tint starts from the first colour that is actually
 * visible: the dominant one if it has real chroma, else the accent.
 */
@Composable
fun rememberPlayerTint(imageUrl: String?, artPx: Int = CARD_ART_PX, trackKey: String? = null): Color? {
    val seed = rememberArtworkSeed(imageUrl, artPx, trackKey)
    return remember(seed) { seed?.playerTint() }
}

/**
 * The player's tonal palette for the record at [imageUrl].
 *
 * Derives from the same cached decode as [rememberPlayerTint], so the controls
 * and the secondary text agree about which hue the sleeve is. The colours
 * crossfade on a song change rather than cutting; artwork already read once is
 * applied on the first frame, and "Reduce animation" turns the fade into a
 * cut.
 */
@Composable
fun rememberPlayerTones(imageUrl: String?, artPx: Int = CARD_ART_PX, trackKey: String? = null): PlayerTones =
    rememberPlayerTonesState(imageUrl, artPx, trackKey).value

/** [rememberPlayerTones] as a [State]; see [rememberArtworkPaletteState]. */
@Composable
fun rememberPlayerTonesState(
    imageUrl: String?,
    artPx: Int = CARD_ART_PX,
    trackKey: String? = null,
): State<PlayerTones> {
    val reduceAnimation by PlayerPlatform.host.settings.reduceAnimation.collectAsStateWithLifecycle()
    val seed = rememberArtworkSeed(imageUrl, artPx, trackKey)
    val knownUpFront = remember(trackKey, imageUrl) { seed != null }
    val target = remember(seed) { seed?.playerTones() ?: PlayerTones.Neutral }
    val animated = remember { AnimatedValueState(target, ::lerpTones) }
    val animate = !reduceAnimation && !knownUpFront
    LaunchedEffect(target, animate) {
        animated.animateTo(target, animate, TONE_FADE_MS)
    }
    return animated.state
}

/** Long enough to read as the record changing colour, short enough not to lag behind it. */
private const val TONE_FADE_MS = 360

/**
 * The app-wide Material 3 scheme for the cover of [song].
 *
 * The player's own tones have always come from the sleeve; this brings the
 * same relationship to every other surface, so opening a record changes the
 * whole app's colour and not only the screen that shows it.
 */
@Composable
fun rememberCoverColorScheme(
    song: Song?,
    artPx: Int = CARD_ART_PX,
): ColorScheme = rememberArtworkColorScheme(
    rememberRemoteArtworkUrl(song),
    artPx,
    trackKey = song?.let {
        com.music.bitchord.ui.components.artworkIdentityKey(
            it.videoId, it.localUri, it.localPath, it.thumbnailUrl,
        )
    },
)

/**
 * A dark Material 3 scheme derived from the artwork at [imageUrl].
 *
 * Two seed colours are read off the sleeve — what it is mostly made of and its
 * strongest note — and the full tonal set is generated from their hues, so the
 * primary, the containers and the surfaces all belong to the same record. The
 * seeds crossfade when the track changes, which carries every role with them;
 * "Reduce animation" turns that fade into a cut.
 *
 * The track of a cover still being decoded keeps the outgoing record's
 * colours rather than flashing the neutral fallback in between.
 */
@Composable
fun rememberArtworkColorScheme(
    imageUrl: String?,
    artPx: Int = CARD_ART_PX,
    trackKey: String? = null,
): ColorScheme {
    val reduceAnimation by PlayerPlatform.host.settings.reduceAnimation.collectAsStateWithLifecycle()
    val seed = rememberArtworkSeed(imageUrl, artPx, trackKey)
    // The seed resets to null for every URL not in the cache. Holding the last
    // one keeps the app in the outgoing record's colours until the incoming
    // cover has actually been read.
    var heldSeed by remember { mutableStateOf(seed) }
    LaunchedEffect(trackKey, imageUrl, seed) {
        if (imageUrl == null) heldSeed = null else if (seed != null) heldSeed = seed
    }
    val shown = seed ?: heldSeed ?: NEUTRAL_SEED
    if (reduceAnimation) {
        // No animation states at all under reduce-animation: the scheme is
        // built once per seed instead of three idle Animatable colours
        // being carried for a fade that will never run.
        return remember(shown) {
            dynamicDarkScheme(shown.dominant, shown.vibrant, shown.secondary)
        }
    }
    val spec: AnimationSpec<Color> = tween(THEME_FADE_MS)
    val base = animateColorAsState(shown.dominant, spec, label = "themeBase").value
    val accent = animateColorAsState(shown.vibrant, spec, label = "themeAccent").value
    // The cover's second hue, when it has one: secondary/tertiary and the
    // ambient gradient's lower stops take it instead of a synthetic shift
    // of the accent, so a teal-and-orange sleeve grades two-tone rather
    // than flooding one monotone hue. Falls back to the vibrant note when
    // the artwork is effectively single-hue.
    val secondary = animateColorAsState(
        shown.secondary ?: shown.vibrant, spec, label = "themeSecondary",
    ).value
    // Rebuilt from the animated seeds rather than animating 36 roles, so the
    // whole scheme moves together and keeps every tonal relationship.
    return remember(base, accent, secondary, shown.secondary != null) {
        dynamicDarkScheme(base, accent, secondary.takeIf { shown.secondary != null })
    }
}

/** Long enough to read as the record changing colour, short enough not to lag. */
private const val THEME_FADE_MS = 520

/**
 * Before a cover has been read, and for records without one: the app's
 * existing near-black look with a trace of violet, so adding colour does not
 * turn the app into a different app on a cold start.
 */
private val NEUTRAL_SEED = Seed(
    dominant = Color(0xFF4A4550),
    vibrant = Color(0xFF8B8196),
    edge = Color(0xFF4A4550),
    topBandLuminance = 0f,
    secondary = null,
)

/**
 * Builds the tonal palette from the seed colours — a curated swatch, a
 * custom colour, or the cover's dominant/vibrant notes — as a Material 3
 * dark scheme: near-neutral charcoal surfaces, rich accents.
 *
 * Earlier constructions flooded the surfaces with the seed (30-55% HSL
 * saturation, then an 8.5-14% OKLCH blend with a 24% ambient wash), which
 * read as muddy maroon/olive/plum floors under warm and green seeds. This
 * recipe reverses that direction, M3 tonal-spot style: the surfaces carry
 * only a trace of the seed hue and the colour lives in the accents. It is
 * built in OKLCH so chroma is perceptual and every hue family lands at
 * the same perceived richness:
 *
 * 1. **Low-chroma surfaces.** Each surface keeps the fixed Dark slate
 *    ladder's OKLCH lightness (the same rungs, mirrored below because
 *    that palette lives in the app module) a notch deeper, takes the
 *    seed's hue, and gets chroma from a blend fraction of a reference
 *    chroma: 3.2-4% for background/lowest (crisp obsidian charcoal),
 *    4.2-6% for the container ladder's subtle tonal stepping, 6.8% for
 *    the delicate outline. Measured OKLCH chroma lands at 0.006-0.016 —
 *    the same band as M3's HCT neutral/neutral-variant palettes (chroma
 *    6/8) — so no seed can turn the floor maroon, olive or plum, while
 *    the hue trace still separates Dynamic from fixed Dark slate.
 * 2. **Ambient falloff.** A 10% blend wash behind the header/hero
 *    (lightness lifted above the background rung, chroma ~0.02) falling
 *    through the background to a 3.5% charcoal lower stop; see
 *    [dynamicAmbientColors].
 * 3. **Rich accents.** Primary at OKLCH lightness 0.72, chroma 0.130;
 *    secondary/tertiary 0.088/0.100; deep containers at lightness
 *    ~0.35-0.37, chroma 0.075-0.092 for switches, chips, progress and
 *    sliders. OKLCH lightness is perceptual, so every on-accent pair
 *    clears 6.6:1 and primary-on-background 7:1 on every hue (asserted
 *    in tests); no per-hue compensation table is needed.
 *
 * Chroma is gamut-clamped by reduction (never channel-clipped, which
 * would shift hue), and scaled by how chromatic the seed actually is: a
 * near-neutral seed (Slate Neutral, grey artwork) stays near-neutral
 * rather than inventing a hue, while its accent keeps a colour floor.
 * The preset swatches themselves are untouched — only the theme derived
 * from them is graded. Dark and AMOLED tokens are not read or altered
 * here, and every alpha change outside this file stays behind
 * `LocalDynamicTheme`, so both fixed themes render byte-identical.
 */
/** Enough separation for a secondary and tertiary that belongs to the cover without echoing it, in OKLCH degrees. */
private const val SECONDARY_HUE_SHIFT = 15f
private const val TERTIARY_HUE_SHIFT = 35f

// The Dark (AMOLED-off) slate ladder, mirrored as the lightness ladder
// every Dynamic surface is graded from. Keep in step with DarkColors in
// Theme.kt; the seed hue and blend chroma are what keep Dynamic distinct.
private val SlateBackground = Color(0xFF12161F)
private val SlateSurface = Color(0xFF171C27)
private val SlateSurfaceVariant = Color(0xFF222A38)
private val SlateSurfaceDim = Color(0xFF0E1219)
private val SlateSurfaceBright = Color(0xFF384357)
private val SlateContainerLowest = Color(0xFF0B0E14)
private val SlateContainerLow = Color(0xFF1A202C)
private val SlateContainer = Color(0xFF1E2532)
private val SlateContainerHigh = Color(0xFF27303F)
private val SlateContainerHighest = Color(0xFF313B4D)
private val SlateOutline = Color(0xFF3D4657)
private val SlateOutlineVariant = Color(0xFF2A3242)

/**
 * Reference OKLCH chroma a blend fraction is taken of. A 5% container
 * blend is therefore chroma 0.011 at the slate rung's lightness — M3
 * neutral-variant territory, a trace of the seed hue over charcoal, far
 * below the ~0.10-0.22 chroma of the raw seeds.
 */
private const val BLEND_REFERENCE_CHROMA = 0.22f

/** OKLCH coordinates of a colour: lightness 0-1, chroma, hue degrees. */
private data class Oklch(val lightness: Float, val chroma: Float, val hue: Float)

private fun Color.toOklch(): Oklch {
    fun linear(channel: Float): Float =
        if (channel <= 0.04045f) channel / 12.92f
        else ((channel + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    val r = linear(red)
    val g = linear(green)
    val b = linear(blue)
    val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
    val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
    val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
    val labL = 0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s
    val labA = 1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s
    val labB = 0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s
    val hue = Math.toDegrees(kotlin.math.atan2(labB.toDouble(), labA.toDouble())).toFloat()
    return Oklch(
        lightness = labL,
        chroma = sqrt(labA * labA + labB * labB),
        hue = ((hue % 360f) + 360f) % 360f,
    )
}

private fun cbrt(value: Float): Float =
    kotlin.math.sign(value) * kotlin.math.abs(value).toDouble().pow(1.0 / 3.0).toFloat()

/**
 * The sRGB colour at OKLCH ([lightness], [chroma], [hue]), with chroma
 * reduced until the colour fits the gamut. Reducing chroma preserves hue
 * and lightness — the two things the grading promises — where clamping
 * channels would shift both, which is how bright hues used to blast and
 * blue/purple whisper under one flat HSL cap.
 */
private fun oklchColor(lightness: Float, chroma: Float, hue: Float): Color {
    fun linearRgb(c: Float): FloatArray {
        val radians = Math.toRadians(hue.toDouble())
        val a = (c * kotlin.math.cos(radians)).toFloat()
        val b = (c * kotlin.math.sin(radians)).toFloat()
        val l = lightness + 0.3963377774f * a + 0.2158037573f * b
        val m = lightness - 0.1055613458f * a - 0.0638541728f * b
        val s = lightness - 0.0894841775f * a - 1.2914855480f * b
        val l3 = l * l * l
        val m3 = m * m * m
        val s3 = s * s * s
        return floatArrayOf(
            4.0767416621f * l3 - 3.3077115913f * m3 + 0.2309699292f * s3,
            -1.2684380046f * l3 + 2.6097574011f * m3 - 0.3413193965f * s3,
            -0.0041960863f * l3 - 0.7034186147f * m3 + 1.7076147010f * s3,
        )
    }
    var c = chroma
    var rgb = linearRgb(c)
    while (c > 0.001f && rgb.any { it < -0.0005f || it > 1.0005f }) {
        c *= 0.96f
        rgb = linearRgb(c)
    }
    fun encode(channel: Float): Float {
        val clamped = channel.coerceIn(0f, 1f)
        return if (clamped <= 0.0031308f) 12.92f * clamped
        else (1.055 * clamped.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
    }
    return Color(encode(rgb[0]), encode(rgb[1]), encode(rgb[2]))
}

/**
 * How chromatic a seed is, 0-1: every saturated preset swatch and cover
 * accent scores 1, a muted cover dominant scores proportionally less,
 * and a near-neutral seed (Slate Neutral, grey artwork) scores low so it
 * never invents a hue on the surfaces.
 */
private fun Oklch.seedStrength(): Float = (chroma / 0.10f).coerceIn(0f, 1f)

/**
 * The ambient backdrop stops for Dynamic: a low-chroma seed wash behind
 * the top header/hero (10% blend, lightness lifted above the background
 * rung so it glows faintly rather than saturating) falling through the
 * scheme background to a near-neutral charcoal lower stop (3.5% blend)
 * across the lower scrolling content — the colour stays at the top of
 * the screen and in the accents, never flooding the floor. Derived from
 * the background's own OKLCH hue/chroma, so the wash always belongs to
 * the same grading as the surfaces under it. Public so app unit tests
 * can assert the falloff bounds.
 */
fun dynamicAmbientColors(scheme: ColorScheme): List<Color> {
    val background = scheme.background.toOklch()
    // The background is itself a BACKGROUND_BLEND of the seed; scaling its
    // chroma by the blend ratio recovers the top/lower blend chroma for
    // saturated and muted seeds alike.
    val topChroma = background.chroma * (AMBIENT_TOP_BLEND / BACKGROUND_BLEND)
    val lowerChroma = background.chroma * (AMBIENT_LOWER_BLEND / BACKGROUND_BLEND)
    // The lower stops take the scheme's secondary hue — the cover's real
    // second note when it has one, a gentle accent shift when it does not —
    // so the falloff is a two-tone gradient instead of one monotone wash
    // flooding the whole screen in the dominant hue.
    val secondaryHue = scheme.secondary.toOklch().hue
    return listOf(
        oklchColor(
            lightness = (background.lightness + AMBIENT_TOP_LIGHTNESS_LIFT).coerceAtMost(0.32f),
            chroma = topChroma,
            hue = background.hue,
        ),
        scheme.background,
        oklchColor(
            lightness = (background.lightness - 0.008f).coerceAtLeast(0.155f),
            chroma = background.chroma * 0.92f,
            hue = secondaryHue,
        ),
        oklchColor(
            lightness = (background.lightness - 0.018f).coerceAtLeast(0.15f),
            chroma = lowerChroma,
            hue = secondaryHue,
        ),
    )
}

/** Seed fraction in the upper ambient wash. */
const val AMBIENT_TOP_BLEND = 0.10f

/** Seed fraction in the lower ambient falloff. */
const val AMBIENT_LOWER_BLEND = 0.035f

/** Seed fraction in the scheme background (the ambient mid stop). */
const val BACKGROUND_BLEND = 0.04f

/** How far the ambient wash lifts above the background lightness. */
private const val AMBIENT_TOP_LIGHTNESS_LIFT = 0.045f

/** Public so app unit tests can assert Dynamic-vs-AMOLED token separation. */
fun dynamicDarkScheme(dominant: Color, accent: Color, secondary: Color? = null): ColorScheme {
    fun Color.hasChroma() = chroma() >= TINT_MIN_CHROMA
    val base = when {
        dominant.hasChroma() -> dominant
        accent.hasChroma() -> accent
        else -> NEUTRAL_SEED.dominant
    }
    val highlight = if (accent.hasChroma()) accent else base
    val baseOklch = base.toOklch()
    val accentOklch = highlight.toOklch()
    val surfaceStrength = baseOklch.seedStrength()
    // Accents keep a floor of colour even for a muted cover accent, so
    // active pills/toggles never go chalky-grey; saturated seeds use the
    // full jewel chroma below.
    val accentStrength = 0.40f + 0.60f * accentOklch.seedStrength()

    // The cover's second hue when extraction found one with real chroma;
    // otherwise the established synthetic shifts of the accent hue, so
    // single-hue covers and preset swatches keep their character.
    val secondaryOklch = secondary?.takeIf { it.hasChroma() }?.toOklch()
    val secondaryHue = secondaryOklch?.hue ?: (accentOklch.hue + SECONDARY_HUE_SHIFT)
    val tertiaryHue = if (secondaryOklch != null) {
        secondaryOklch.hue + 20f
    } else {
        accentOklch.hue + TERTIARY_HUE_SHIFT
    }
    val secondaryStrength = secondaryOklch?.let { 0.40f + 0.60f * it.seedStrength() }
        ?: accentStrength

    /**
     * A slate rung re-hued to the seed at a [fraction] chroma blend, taken
     * [lightnessDrop] below the Dark ladder rung: Dynamic sits a subtle
     * notch deeper than the slate it mirrors — cinema-dark, not grey —
     * with higher rungs dropping slightly more so the elevation hierarchy
     * is preserved and no rung reaches black.
     */
    fun tonal(slate: Color, fraction: Float, lightnessDrop: Float = 0.012f): Color =
        oklchColor(
            lightness = slate.toOklch().lightness - lightnessDrop,
            chroma = fraction * BLEND_REFERENCE_CHROMA * surfaceStrength,
            hue = baseOklch.hue,
        )

    /** A jewel accent tone at the accent hue (plus [hueShift]). */
    fun accentTone(lightness: Float, chroma: Float, hueShift: Float = 0f): Color =
        oklchColor(lightness, chroma * accentStrength, accentOklch.hue + hueShift)

    /** A jewel tone at an explicit [hue] (the real secondary/tertiary). */
    fun hueTone(lightness: Float, chroma: Float, hue: Float): Color =
        oklchColor(lightness, chroma * secondaryStrength, hue)

    return darkColorScheme(
        // Rich accents: perceptual lightness 0.72 at chroma 0.088-0.130,
        // so blue, emerald, coral and violet primaries feel equally
        // saturated and their dark on-colours clear 6.6:1 on every hue.
        primary = accentTone(lightness = 0.72f, chroma = 0.130f),
        onPrimary = accentTone(lightness = 0.21f, chroma = 0.045f),
        // Deep jewel containers: switches, chips, progress and sliders
        // sit on a clearly coloured dark tone, not a pale cream slab.
        primaryContainer = accentTone(lightness = 0.365f, chroma = 0.092f),
        onPrimaryContainer = accentTone(lightness = 0.92f, chroma = 0.040f),
        inversePrimary = accentTone(lightness = 0.52f, chroma = 0.105f),
        secondary = hueTone(0.72f, 0.088f, secondaryHue),
        onSecondary = hueTone(0.225f, 0.038f, secondaryHue),
        secondaryContainer = hueTone(0.35f, 0.075f, secondaryHue),
        onSecondaryContainer = hueTone(0.92f, 0.032f, secondaryHue),
        tertiary = hueTone(0.72f, 0.100f, tertiaryHue),
        onTertiary = hueTone(0.225f, 0.042f, tertiaryHue),
        tertiaryContainer = hueTone(0.36f, 0.085f, tertiaryHue),
        onTertiaryContainer = hueTone(0.92f, 0.036f, tertiaryHue),
        // Low-chroma charcoal ladder: slate lightness a notch deeper,
        // seed hue at a 3.2-6% blend (OKLCH chroma 0.006-0.013, M3
        // neutral/neutral-variant band). Background/lowest stay crisp
        // neutral charcoal; containers step tonally, never muddy.
        // No rung is pure black.
        background = tonal(SlateBackground, BACKGROUND_BLEND),
        onBackground = oklchColor(0.95f, 0.007f * surfaceStrength, baseOklch.hue),
        surface = tonal(SlateSurface, 0.045f, 0.014f),
        onSurface = oklchColor(0.93f, 0.008f * surfaceStrength, baseOklch.hue),
        surfaceVariant = tonal(SlateSurfaceVariant, 0.052f, 0.016f),
        onSurfaceVariant = oklchColor(0.74f, 0.018f * surfaceStrength, baseOklch.hue),
        // Elevation tint carries a trace of the seed hue at mid
        // lightness so raised sheets lean toward the theme without
        // re-saturating the charcoal.
        surfaceTint = oklchColor(0.50f, 0.035f * surfaceStrength, baseOklch.hue),
        inverseSurface = oklchColor(0.90f, 0.012f * surfaceStrength, baseOklch.hue),
        inverseOnSurface = tonal(SlateBackground, 0.045f),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        // Delicate outline: the strongest surface blend, still low
        // chroma, so card and Settings panel edges read as a fine rim
        // over the charcoal rather than a coloured line.
        outline = tonal(SlateOutline, 0.068f, 0.014f),
        outlineVariant = tonal(SlateOutlineVariant, 0.05f, 0.014f),
        scrim = tonal(Color(0xFF05070A), 0.03f, 0.006f),
        surfaceBright = tonal(SlateSurfaceBright, 0.06f, 0.020f),
        surfaceDim = tonal(SlateSurfaceDim, 0.038f, 0.010f),
        surfaceContainer = tonal(SlateContainer, 0.05f, 0.014f),
        surfaceContainerHigh = tonal(SlateContainerHigh, 0.055f, 0.016f),
        surfaceContainerHighest = tonal(SlateContainerHighest, 0.06f, 0.018f),
        surfaceContainerLow = tonal(SlateContainerLow, 0.042f),
        surfaceContainerLowest = tonal(SlateContainerLowest, 0.032f, 0.008f),
    )
}

private fun Seed.playerTones(): PlayerTones? {
    val source = listOf(dominant, vibrant).firstOrNull { it.chroma() >= TINT_MIN_CHROMA } ?: return null
    // The filled control: a pastel of the sleeve's hue, pale enough that the
    // dark on-colour clears contrast on it whatever the artwork was.
    val pastel = source.withHsl(
        saturation = { adaptedArtworkSaturation(it, minimum = 0.42f, maximum = 0.85f) },
        lightness = { 0.82f },
    )
    val onPastel = source.withHsl(
        saturation = { adaptedArtworkSaturation(it, minimum = 0.48f, maximum = 0.90f) },
        lightness = { 0.16f },
    )
    // The discs and active keys: the same hue taken deep, so the play pill
    // keeps the only light container in the transport.
    val soft = source.withHsl(
        saturation = { adaptedArtworkSaturation(it, minimum = 0.26f, maximum = 0.52f) },
        lightness = { 0.22f },
    )
    val onSoft = source.withHsl(
        saturation = { adaptedArtworkSaturation(it, minimum = 0.16f, maximum = 0.40f) },
        lightness = { 0.92f },
    )
    // Vivid enough to read as a coloured shadow rather than a grey one, and
    // kept on the containers' hue so the transport still belongs to the sleeve.
    // Nearly doubled because the pill lays it under a white veil, which would
    // otherwise wash what chroma it had down to grey.
    val accent = source.withHsl(
        saturation = {
            (adaptedArtworkSaturation(it, minimum = 0.50f, maximum = 0.90f) * 1.8f)
                .coerceAtMost(1f)
        },
        lightness = { 0.52f },
    )
    return PlayerTones(
        primaryContainer = pastel,
        onPrimaryContainer = onPastel,
        secondaryContainer = soft,
        onSecondaryContainer = onSoft,
        glass = pastel.copy(alpha = 0.10f),
        onGlass = onSoft.copy(alpha = 0.82f),
        outline = onSoft.copy(alpha = 0.18f),
        accent = accent,
    )
}

private fun Seed.playerTint(): Color? {
    val source = listOf(dominant, vibrant).firstOrNull { it.chroma() >= TINT_MIN_CHROMA } ?: return null
    // Much nearer white than an album page's secondary line: the player's
    // backdrop is the artwork itself, often as bright and as coloured as the
    // tint, and a tint at the page's 0.80 sank into it. This keeps a hint of
    // the sleeve while staying a light text colour on any backdrop.
    return source.withHsl(
        saturation = { adaptedArtworkSaturation(it, minimum = 0.18f, maximum = PLAYER_TINT_MAX_SATURATION) },
        lightness = { PLAYER_TINT_LIGHTNESS },
    )
}

private const val PLAYER_TINT_LIGHTNESS = 0.88f
private const val PLAYER_TINT_MAX_SATURATION = 0.40f

/** Spread between the strongest and weakest channel — colour you can see, unlike HSL saturation. */
private fun Color.chroma(): Float = maxOf(red, green, blue) - minOf(red, green, blue)

/** Below this a swatch is black, white or grey to the eye, whatever hue HSL assigns it. */
private const val TINT_MIN_CHROMA = 0.08f

@Composable
private fun rememberArtworkSeed(imageUrl: String?, artPx: Int, trackKey: String? = null): Seed? {
    val context = LocalPlatformContext.current
    // Keyed on track identity + URL: two tracks must never share a palette
    // entry just because their artwork strings momentarily matched.
    val cacheKey = imageUrl?.let { "${trackKey ?: it}|$it" }
    var seed by remember(trackKey, imageUrl) { mutableStateOf(cacheKey?.let(seedCache::get)) }

    LaunchedEffect(trackKey, imageUrl, artPx) {
        if (imageUrl == null || cacheKey == null || seed != null) return@LaunchedEffect
        val request = ImageRequest.Builder(context)
            .data(imageUrl.artworkAt(artPx))
            .size(PALETTE_PX)
            .forPixelAccess()
            .apply {
                memoryCacheKey("palette_$cacheKey")
                diskCacheKey("palette_$cacheKey")
            }
            .build()
        val result = SingletonImageLoader.get(context).execute(request)
        val bitmap = (result as? SuccessResult)?.image?.toImageBitmap() ?: return@LaunchedEffect
        val found = withContext(Dispatchers.Default) { seedOf(bitmap) } ?: return@LaunchedEffect
        seedCache[cacheKey] = found
        seed = found
    }
    return seed
}

/**
 * Colours already read, keyed by artwork URL.
 *
 * Reading them again costs a decode and a quantise for an answer that cannot
 * have changed — the artwork at a URL is the artwork at that URL. Access is
 * from composition and from the resumption of [rememberArtworkPalette]'s
 * effect, both on the main thread, so it needs no locking of its own.
 */
private val seedCache = object : LinkedHashMap<String, Seed>(0, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<String, Seed>) = size > SEED_CACHE_ENTRIES
}

/** Deep enough to cover a session's browsing without holding a screenful of colours. */
private const val SEED_CACHE_ENTRIES = 128

private const val PALETTE_PX = 128

/** Short: this is a surface settling into its colour, not an effect in itself. */
private const val TINT_FADE_MS = 260

/**
 * The raw artwork colours: what the page is mostly made of, its brightest
 * note, and what its bottom edge averages out to.
 */
private data class Seed(
    val dominant: Color,
    val vibrant: Color,
    val edge: Color,
    val topBandLuminance: Float,
    /** The cover's second hue, when a real one exists — see [seedOf]. */
    val secondary: Color? = null,
)

private fun seedOf(bitmap: ImageBitmap): Seed? {
    fun swatches(clearFilters: Boolean) =
        paletteSwatches(bitmap, SWATCH_COUNT, clearFilters)

    // The default filter deliberately throws away near-black and near-white.
    // That is useful while looking for an accent, but it is the wrong answer
    // to "what colour is this page mostly made of?" A dark photograph would
    // otherwise be reduced to whatever warm face or tiny coloured detail
    // survived the filter, and a monochrome sleeve to an anti-aliased fringe.
    // Both cases used to turn into the same maroon page.
    val all = swatches(clearFilters = true)
    if (all.isEmpty()) return null
    val accentCandidates = swatches(clearFilters = false).ifEmpty { all }

    val dominant = all.maxBy { it.population }
    // The accent has to earn its place twice over: a colour nobody sees enough
    // of reads as arbitrary, and a grey one isn't an accent at all. Scoring on
    // saturation against the *square root* of population is what stops a sleeve
    // that is four-fifths black sky from accenting in black.
    val vibrant = accentCandidates.maxBy { swatch ->
        val hsl = FloatArray(3).also { ColorUtils.colorToHSL(swatch.rgb, it) }
        hsl[1] * sqrt(swatch.population.toFloat())
    }
    // The second hue: a chromatic swatch with real population whose hue
    // stands clear of both the dominant and the vibrant note. Scored on
    // population and chroma, weighted by separation — a forced 180-degree
    // complement would clash on covers that never contained one, so the
    // weight ramps in from 28 degrees and stays flat; no qualifier means
    // the artwork is single-hue and the scheme keeps its synthetic shift.
    val totalPopulation = accentCandidates.sumOf { it.population }.coerceAtLeast(1)
    val dominantHue = Color(dominant.rgb).toOklch().hue
    val vibrantHue = Color(vibrant.rgb).toOklch().hue
    fun hueSeparation(a: Float, b: Float): Float {
        val diff = kotlin.math.abs(a - b) % 360f
        return minOf(diff, 360f - diff)
    }
    val secondary = accentCandidates
        .filter { swatch ->
            Color(swatch.rgb).chroma() >= TINT_MIN_CHROMA &&
                swatch.population >= totalPopulation * 0.03f
        }
        .mapNotNull { swatch ->
            val oklch = Color(swatch.rgb).toOklch()
            val separation = minOf(
                hueSeparation(oklch.hue, dominantHue),
                hueSeparation(oklch.hue, vibrantHue),
            )
            if (separation < 28f) {
                null
            } else {
                val separationWeight = ((separation - 28f) / 32f).coerceIn(0f, 1f)
                val score = sqrt(swatch.population.toFloat() / totalPopulation) *
                    (oklch.chroma / 0.12f).coerceIn(0f, 1f) *
                    (0.35f + 0.65f * separationWeight)
                swatch to score
            }
        }
        .maxByOrNull { it.second }
        ?.first
    return Seed(
        dominant = Color(dominant.rgb),
        vibrant = Color(vibrant.rgb),
        edge = bitmap.bottomEdgeColor(),
        topBandLuminance = bitmap.topBandRelativeLuminance(),
        secondary = secondary?.let { Color(it.rgb) },
    )
}

/**
 * A seed with every note taken from the supplied colours: the page is the
 * background from top to edge, and the accent is the supplied one.
 */
private fun ArtworkKeyColors.toSeed() = Seed(
    dominant = background,
    vibrant = accent,
    edge = background,
    topBandLuminance = relativeLuminance(background.toArgb()),
)

private const val SWATCH_COUNT = 24

/**
 * The mean of the artwork's bottom band — what a blur wide enough to lose the
 * picture leaves behind at that edge.
 *
 * A flat mean rather than a quantised swatch on purpose: a blur has no notion
 * of which colour is *important*, and the page under the artwork has to match
 * what the blur actually produced, not what the picture is about.
 */
private fun ImageBitmap.bottomEdgeColor(): Color {
    val band = (height * EDGE_BAND).toInt().coerceIn(1, height)
    val pixels = IntArray(width * band)
    readPixels(pixels, startX = 0, startY = height - band, width = width, height = band)

    var red = 0L
    var green = 0L
    var blue = 0L
    pixels.forEach { pixel ->
        red += (pixel shr 16) and 0xFF
        green += (pixel shr 8) and 0xFF
        blue += pixel and 0xFF
    }
    val count = pixels.size.coerceAtLeast(1)
    return Color(
        red = (red / count).toInt(),
        green = (green / count).toInt(),
        blue = (blue / count).toInt(),
    )
}

/** How much of the artwork's height the edge colour is read from. */
private const val EDGE_BAND = 0.18f

/**
 * The status inset occupies only the upper sliver of the full-bleed hero on a
 * phone. Keep this tight so titles or faces lower in the cover do not decide
 * the icon colour for pixels that are never behind the system bar.
 */
private const val TOP_BAND = 0.10f

private fun ImageBitmap.topBandRelativeLuminance(): Float {
    val band = (height * TOP_BAND).toInt().coerceIn(1, height)
    val pixels = IntArray(width * band)
    readPixels(pixels, startX = 0, startY = 0, width = width, height = band)
    return averageRelativeLuminance(pixels)
}

/** WCAG relative luminance: average in linear light, never gamma-encoded RGB. */
internal fun averageRelativeLuminance(pixels: IntArray): Float {
    if (pixels.isEmpty()) return 0f
    return pixels.sumOf { relativeLuminance(it).toDouble() }.div(pixels.size).toFloat()
}

internal fun relativeLuminance(argb: Int): Float {
    fun linear(channel: Int): Float {
        val srgb = channel / 255f
        return if (srgb <= 0.04045f) srgb / 12.92f else ((srgb + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }
    return 0.2126f * linear((argb shr 16) and 0xFF) +
        0.7152f * linear((argb shr 8) and 0xFF) +
        0.0722f * linear(argb and 0xFF)
}

/**
 * Maps artwork luminance to top scrim opacity to keep white status bar
 * icons legible over light album covers while staying subtle on dark ones.
 */
internal fun topBandScrimAlpha(artworkLuminance: Float?): Float {
    val luminance = artworkLuminance?.coerceIn(0f, 1f) ?: 0f
    return PLAYER_STATUS_SCRIM_MIN_ALPHA +
        (PLAYER_STATUS_SCRIM_MAX_ALPHA - PLAYER_STATUS_SCRIM_MIN_ALPHA) * luminance
}

private const val PLAYER_STATUS_SCRIM_MIN_ALPHA = 0.16f
private const val PLAYER_STATUS_SCRIM_MAX_ALPHA = 0.65f

private fun Seed.toPalette(dark: Boolean): ArtworkPalette = if (dark) {
    ArtworkPalette(
        // Deep enough that white body text clears contrast on any sleeve, but
        // not so deep the hue is gone — the whole point is that the page is
        // recognisably *this* record's colour.
        background = dominant.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.20f, maximum = 0.62f) },
            lightness = { 0.13f },
        ),
        // Follows the edge's own brightness within a band that stays clear of
        // white body text at the top and of [background] at the bottom: a
        // sleeve that ends dark hands over almost invisibly, one that ends
        // bright leaves a page that is visibly lit from under the artwork.
        wash = edge.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.18f, maximum = 0.58f) },
            lightness = { it.coerceIn(0.14f, 0.24f) },
        ),
        elevated = dominant.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.20f, maximum = 0.62f) },
            lightness = { 0.22f },
        ),
        accent = vibrant.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.55f, maximum = 1f) },
            lightness = { it.coerceIn(0.62f, 0.78f) },
        ),
        onBackground = Color.White,
        // A pale tint of the page's own hue rather than a translucent white —
        // Apple Music's secondary lines are the sleeve's colour, lifted, so a
        // blue record's credits read light blue on its blue page. Bright
        // enough that it still clears contrast on [background].
        onBackgroundVariant = dominant.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.22f, maximum = 0.50f) },
            lightness = { 0.80f },
        ),
        divider = Color.White.copy(alpha = 0.12f),
    )
} else {
    ArtworkPalette(
        background = dominant.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.14f, maximum = 0.50f) },
            lightness = { 0.91f },
        ),
        wash = edge.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.12f, maximum = 0.46f) },
            lightness = { it.coerceIn(0.78f, 0.90f) },
        ),
        elevated = dominant.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.14f, maximum = 0.50f) },
            lightness = { 0.83f },
        ),
        accent = vibrant.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.55f, maximum = 1f) },
            lightness = { it.coerceIn(0.30f, 0.44f) },
        ),
        onBackground = Color.Black,
        // The same hue taken down rather than up, for the pale page.
        onBackgroundVariant = dominant.withHsl(
            saturation = { adaptedArtworkSaturation(it, minimum = 0.22f, maximum = 0.55f) },
            lightness = { 0.34f },
        ),
        divider = Color.Black.copy(alpha = 0.10f),
    )
}

/**
 * Keeps neutral artwork neutral instead of inventing a hue for it.
 *
 * HSL represents grey with hue zero. Raising that grey to a saturation floor
 * therefore does not make it "more colourful"; it manufactures red, which
 * becomes brown/maroon once the page lightness is lowered. A small real amount
 * of colour is kept as-is, while an unmistakably chromatic swatch can still be
 * strengthened enough to make controls legible and the page recognisable.
 */
internal fun adaptedArtworkSaturation(source: Float, minimum: Float, maximum: Float): Float {
    val saturation = source.coerceIn(0f, 1f)
    return if (saturation < CHROMATIC_SATURATION_THRESHOLD) {
        saturation
    } else {
        saturation.coerceIn(minimum, maximum)
    }
}

/** Below this, boosting saturation makes quantisation noise visible as a tint. */
private const val CHROMATIC_SATURATION_THRESHOLD = 0.12f

internal fun Color.withHsl(
    hue: (Float) -> Float = { it },
    saturation: (Float) -> Float = { it },
    lightness: (Float) -> Float = { it },
): Color {
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(toArgb(), it) }
    hsl[0] = ((hue(hsl[0]) % 360f) + 360f) % 360f
    hsl[1] = saturation(hsl[1]).coerceIn(0f, 1f)
    hsl[2] = lightness(hsl[2]).coerceIn(0f, 1f)
    return Color(ColorUtils.HSLToColor(hsl))
}

/** Perceived brightness, used only to tell a dark theme from a light one. */
private fun Color.luminance(): Float = ColorUtils.calculateLuminance(toArgb()).toFloat()
