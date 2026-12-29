package com.music.bitchord.ui.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether this is a low-RAM device, provided once at the app root.
 *
 * A static composition local rather than a collected flow: the answer
 * never changes during a process, and hot paths (every list row sizing
 * its artwork decode, shelf crossfades) read it without each row taking
 * out a flow subscription of its own.
 */
val LocalLowRamDevice = staticCompositionLocalOf { false }

/**
 * Whether Liquid Glass is turned on (AppSettings.liquidGlass), provided once
 * at the app root. Lives in sharedUi so shared cards (liquidGlassCard) can
 * render their translucent ON material vs the soft slate OFF material;
 * previously only app-module chrome could read the toggle, so cards looked
 * identical either way.
 */
val LocalLiquidGlassEnabled = staticCompositionLocalOf { false }

/**
 * Whether the Dynamic (cover/preset-derived) theme is active, provided once
 * at the app root. Shared surfaces that lay the accent over glass — card
 * gradients, hairline borders, selection pills — read it to apply the
 * Dynamic colour grading (sweet-spot tint alphas) only there, leaving the
 * fixed Dark slate and AMOLED black rendering byte-for-byte as it was.
 * Defaults to false, so any composition without the provider (previews,
 * tests) keeps the Dark behaviour.
 */
val LocalDynamicTheme = staticCompositionLocalOf { false }

/**
 * Whether page animations (pager auto-advance, shimmer, playing bars)
 * may run. False once the player sheet covers the page: RESUMED alone
 * does not change under a sheet, so covered animations kept requesting
 * frames and driving backdrop records. Toggling, hence not static.
 */
val LocalPageAnimationsEnabled = compositionLocalOf { true }
