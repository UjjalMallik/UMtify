package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.max

/**
 * Zero-permission, lock-free real-time bass & beat energy telemetry tapped
 * directly from the active PCM pipeline in [StudioMasterClarityProcessor].
 *
 * Uses an adaptive auto-gain peak tracker so both quiet AAC streams and loud
 * FLAC tracks produce punchy `beatIntensity` (0f..1f) spikes on every kick/bass hit.
 *
 * When [isListening] is `false` (default when Beat-Synced Fluid Motion is OFF),
 * zero math or updates are performed.
 */
object AudioBeatTelemetry {
    @Volatile
    var backgroundMotionListening: Boolean = false
        set(value) {
            field = value
            isListening = value || seekbarMonitorListening
        }

    @Volatile
    var seekbarMonitorListening: Boolean = false
        set(value) {
            field = value
            isListening = backgroundMotionListening || value
        }

    @Volatile
    var isListening: Boolean = false

    @Volatile
    var beatIntensity: Float = 0f

    @Volatile
    var bassEnergy: Float = 0f

    private var lpState: Double = 0.0
    private var fastAvg: Double = 0.0
    private var slowAvg: Double = 0.0
    private var runningPeak: Double = 0.05
    private var smoothedBeat: Double = 0.0

    fun feedSample(monoSample: Double) {
        if (!isListening) return
        // 1-pole low-pass (~30–160 Hz sub-bass/kick)
        lpState += 0.14 * (monoSample - lpState)
        val energy = abs(lpState)

        runningPeak = max(energy, runningPeak * 0.992).coerceAtLeast(0.02)
        val normEnergy = (energy / runningPeak).coerceIn(0.0, 1.0)

        fastAvg += 0.12 * (normEnergy - fastAvg)
        slowAvg += 0.006 * (normEnergy - slowAvg)

        val onset = ((fastAvg - slowAvg * 1.08) * 3.8).coerceIn(0.0, 1.0)
        smoothedBeat = if (onset > smoothedBeat) {
            smoothedBeat + 0.45 * (onset - smoothedBeat)
        } else {
            smoothedBeat * 0.92
        }

        bassEnergy = fastAvg.coerceIn(0.0, 1.0).toFloat()
        beatIntensity = smoothedBeat.coerceIn(0.0, 1.0).toFloat()
    }

    fun reset() {
        lpState = 0.0
        fastAvg = 0.0
        slowAvg = 0.0
        runningPeak = 0.05
        smoothedBeat = 0.0
        beatIntensity = 0f
        bassEnergy = 0f
    }
}
