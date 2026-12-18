package com.music.bitchord.playback.audio

/**
 * The Pipeline sheet's bit-exact verdict, as a pure function so every input
 * that can alter samples is accounted for — and testable.
 *
 * "Yes" requires all of: no DSP stage active, no crossfade/Automix blend, no
 * skip-silence, native playback speed, unity player volume, an encoding
 * conversion that is numerically exact, no downstream resampling, and a
 * verified bit-perfect mixer read-back (an exact
 * `MIXER_BEHAVIOR_BIT_PERFECT` format pinned and read back from the
 * framework for the track's rate). A direct-capable profile alone is
 * capability, not verification, and never earns a "Yes".
 */
object BitExactVerdict {

    data class Inputs(
        val dsd: Boolean = false,
        val outputExact: Boolean = false,
        val outputExactDetail: String? = null,
        val loudnessActive: Boolean = false,
        val eqActive: Boolean = false,
        val spatialActive: Boolean = false,
        val crossfadeActive: Boolean = false,
        val skipSilenceActive: Boolean = false,
        val playbackSpeed: Float = 1f,
        val playerVolume: Float = 1f,
        /** Source rate reaches the endpoint without a rate change downstream. */
        val resamplerPassthrough: Boolean = false,
        /** Exact bit-perfect mixer format pinned and read back for this rate. */
        val mixerBitPerfectVerified: Boolean = false,
        /** Bluetooth always re-encodes; it can never be bit-exact. */
        val bluetoothRoute: Boolean = false,
    )

    fun verdict(inputs: Inputs): String = when {
        // No DSD decoder or DoP output path is installed at all.
        inputs.dsd -> "No — DSD not supported (no decoder installed)"
        inputs.bluetoothRoute -> "No — Bluetooth re-encode"
        inputs.crossfadeActive -> "No — crossfade/Automix blending"
        inputs.loudnessActive -> "No — loudness normalization"
        inputs.eqActive -> "No — equalizer"
        inputs.spatialActive -> "No — spatial audio"
        inputs.skipSilenceActive -> "No — skip silence"
        inputs.playbackSpeed != 1f -> "No — playback speed ${inputs.playbackSpeed}x"
        inputs.playerVolume != 1f -> "No — player volume not unity"
        !inputs.resamplerPassthrough -> "No — resampled"
        !inputs.outputExact -> "No — ${inputs.outputExactDetail ?: "converted downstream"}"
        inputs.mixerBitPerfectVerified -> "Yes — Bit-Perfect mixer verified"
        else -> "No — Android AudioFlinger Mixer (direct path not verified)"
    }
}
