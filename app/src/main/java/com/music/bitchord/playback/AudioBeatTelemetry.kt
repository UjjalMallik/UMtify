package com.music.bitchord.playback

import kotlin.math.abs

/**
 * Zero-permission, lock-free real-time bass & beat energy telemetry tapped
 * directly from the active PCM pipeline in [StudioMasterClarityProcessor].
 *
 * When [isListening] is `false` (default when Beat-Synced Fluid Motion is OFF),
 * zero math or updates are performed.
 */
object AudioBeatTelemetry {
    @Volatile
    var isListening: Boolean = false

    @Volatile
    var beatIntensity: Float = 0f

    @Volatile
    var bassEnergy: Float = 0f

    private var lpState: Double = 0.0
    private var fastAvg: Double = 0.0
    private var slowAvg: Double = 0.0
    private var smoothedBeat: Double = 0.0

    fun feedSample(monoSample: Double) {
        if (!isListening) return
        // 1-pole low-pass (~150 Hz at 44.1/48 kHz with stride 8)
        lpState += 0.14 * (monoSample - lpState)
        val energy = abs(lpState)

        fastAvg += 0.08 * (energy - fastAvg)
        slowAvg += 0.004 * (energy - slowAvg)

        val onset = ((fastAvg - slowAvg * 1.15) * 6.0).coerceIn(0.0, 1.0)
        smoothedBeat = if (onset > smoothedBeat) {
            smoothedBeat + 0.35 * (onset - smoothedBeat)
        } else {
            smoothedBeat * 0.94
        }

        bassEnergy = (fastAvg * 3.2).coerceIn(0.0, 1.0).toFloat()
        beatIntensity = smoothedBeat.coerceIn(0.0, 1.0).toFloat()
    }

    fun reset() {
        lpState = 0.0
        fastAvg = 0.0
        slowAvg = 0.0
        smoothedBeat = 0.0
        beatIntensity = 0f
        bassEnergy = 0f
    }
}
