package com.music.bitchord.ui.performance

/**
 * Which material a floating-chrome surface (bottom nav, mini-player, frosted
 * top bar, dialogs) may use. Real-time backdrop blur is only ever applied to
 * that static chrome — never to scrolling list rows or cards — and even there
 * it is dropped for the crisp translucent/solid fallback surface whenever the
 * device or the listener says the GPU work is not worth it.
 */
enum class BlurTier {
    /** Backdrop-sampled blur / liquid glass. */
    REALTIME_BLUR,

    /** Lightweight translucent (or solid, per surface) fill, no sampling. */
    TRANSLUCENT_FALLBACK,
}

/**
 * The one answer to "may this surface blur right now?", kept pure so the
 * gates are unit-testable. Callers read the result through
 * [com.music.bitchord.data.settings.AppSettings.effectiveReduceDynamicBlur]
 * rather than re-deriving it from the raw setting, so every surface agrees.
 *
 * Gates, any one of which forces the fallback:
 * - the listener enabled "Reduce dynamic blur";
 * - a low-RAM device ([android.app.ActivityManager.isLowRamDevice] or a
 *   small memory class) — the setting already *defaults* on there, but the
 *   tier must hold even if the listener turned the setting back off;
 * - Android < 12 (API < 31), where there is no RenderEffect blur pipeline;
 * - Power Saver mode, where the system is explicitly asking apps to stop
 *   spending GPU cycles on decoration.
 */
object BlurTierPolicy {

    /** First API level with the RenderEffect backdrop-blur pipeline. */
    const val MIN_BLUR_SDK = 31

    fun tier(
        reduceDynamicBlurSetting: Boolean,
        lowRamDevice: Boolean,
        sdkInt: Int,
        powerSaveMode: Boolean,
    ): BlurTier =
        if (reduceDynamicBlurSetting || lowRamDevice || sdkInt < MIN_BLUR_SDK || powerSaveMode) {
            BlurTier.TRANSLUCENT_FALLBACK
        } else {
            BlurTier.REALTIME_BLUR
        }

    /** True when surfaces must use the fallback material. */
    fun reduceBlur(
        reduceDynamicBlurSetting: Boolean,
        lowRamDevice: Boolean,
        sdkInt: Int,
        powerSaveMode: Boolean,
    ): Boolean =
        tier(reduceDynamicBlurSetting, lowRamDevice, sdkInt, powerSaveMode) ==
            BlurTier.TRANSLUCENT_FALLBACK
}
