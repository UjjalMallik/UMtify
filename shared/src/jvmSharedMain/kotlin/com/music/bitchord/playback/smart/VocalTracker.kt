package com.music.bitchord.playback.smart

/**
 * Vocal-presence spectrogram seam. Unavailable: the native front end it
 * depended on was never installed, so [available] was always false and
 * [compute] always returned null. The constants remain so region sizing
 * arithmetic in callers keeps its meaning.
 */
object VocalSpectrogram {
    val available: Boolean get() = false
    val bins: Int get() = 2049
    val sampleRate: Double get() = 44_100.0
    val hop: Int get() = 1024
    val fftSize: Int get() = 4096
    val frameRate: Double get() = sampleRate / hop

    fun compute(left: FloatArray, right: FloatArray, rate: Double = sampleRate): Spectrogram? = null

    /** Bin-major flattened magnitude STFT; see [compute]. */
    data class Spectrogram(val values: FloatArray, val frames: Int, val bins: Int) {
        override fun equals(other: Any?): Boolean =
            this === other || (other is Spectrogram && frames == other.frames &&
                bins == other.bins && values.contentEquals(other.values))

        override fun hashCode(): Int = 31 * (31 * values.contentHashCode() + frames) + bins
    }

    const val CHANNELS = 2
}

/**
 * Vocal-presence tracking seam for Automix.
 *
 * This used to wrap an on-device source-separation model, but it was never
 * reachable (its native spectrogram front end had no loader installed), so
 * the weights and inference runtime shipped unused. Both were removed
 * (Phase 4 of the 2026-12-15 audio audit); the transition policy reads the
 * heuristic vocal-activity estimate instead, as it already did.
 *
 * [track] always returns null (no vocal evidence) until a real, wired-up
 * tracker exists.
 */
class VocalTracker {

    /** No model is installed; always returns null (no vocal evidence). */
    fun track(left: FloatArray, right: FloatArray, rate: Double): FloatArray? = null

    /** Nothing to release. */
    fun release() = Unit

    companion object {
        /** Fixed analysis window width in STFT frames (~22.8 s), kept for region sizing. */
        const val FIXED_FRAMES = 960
    }
}
