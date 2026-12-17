package com.music.bitchord.ui.components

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
