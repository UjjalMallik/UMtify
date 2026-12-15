package com.music.bitchord.playback.smart

/**
 * Log-mel spectrogram seam. Unavailable: the native front end it depended
 * on was never installed (no loader was ever registered), so [available]
 * was always false and [compute]/[resample] always returned null. The
 * constants remain so callers' rate arithmetic keeps its meaning; Automix
 * analysis is heuristic-only until a real front end exists.
 */
object MelSpectrogram {

    /** Always false: no native spectrogram implementation is installed. */
    val available: Boolean get() = false

    /** Mel bands per frame. */
    val mels: Int get() = 128

    /** The sample rate the front end would accept. */
    val sampleRate: Double get() = 22_050.0

    /** Samples between frame starts; 441 at 22,050 Hz is exactly 20 ms. */
    val hop: Int get() = 441

    /** Frames per second of output. */
    val frameRate: Double get() = sampleRate / hop

    /** Always null: no spectrogram implementation is installed. */
    fun compute(samples: FloatArray, sampleRate: Double = this.sampleRate): Spectrogram? = null

    /** A flattened spectrogram, row-major over frames: frame `f` band `b` lives at `f * mels + b`. */
    data class Spectrogram(val values: FloatArray, val frames: Int, val mels: Int) {
        /** Seconds covered, useful for turning frame indices back into track times. */
        val durationSeconds: Double get() = frames / (sampleRate / hop)

        override fun equals(other: Any?): Boolean =
            this === other || (other is Spectrogram && frames == other.frames &&
                mels == other.mels && values.contentEquals(other.values))

        override fun hashCode(): Int = 31 * (31 * values.contentHashCode() + frames) + mels
    }

    /** Always null: no resampler implementation is installed. */
    fun resample(samples: FloatArray, inputRate: Double, outputRate: Double = sampleRate): FloatArray? = null
}
