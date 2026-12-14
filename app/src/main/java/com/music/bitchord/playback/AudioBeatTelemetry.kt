package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.max

/**
 * Zero-permission, lock-free real-time dual-band spectral-flux beat & bass detector
 * tapped directly from the active Float32 PCM pipeline in
 * [com.music.bitchord.playback.audio.ClarityProcessor].
 *
 * Uses a 2-pole low-pass (~140 Hz) for kick/sub-bass and a band-pass (140–500 Hz)
 * for snare/punch with ultra-fast attack (18 ms) and crisp musical release (190 ms).
 *
 * When [isListening] is `false`, zero math or updates are performed.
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

    @Volatile
    var midEnergy: Float = 0f

    // 2-pole LPF (~140 Hz) state
    private var lp1: Double = 0.0
    private var lp2: Double = 0.0
    // Mid-band (~140–500 Hz) state
    private var lpMid: Double = 0.0

    private var shortBassMean: Double = 0.001
    private var shortPunchMean: Double = 0.001
    private var runningPeak: Double = 0.04
    private var smoothedKick: Double = 0.0

    fun feedSample(monoSample: Double) {
        if (!isListening) return
        // 2-pole low-pass (~140 Hz at stride 8)
        lp1 += 0.16 * (monoSample - lp1)
        lp2 += 0.16 * (lp1 - lp2)
        val instantBass = abs(lp2)

        // Band-pass (~140–500 Hz)
        lpMid += 0.42 * (monoSample - lpMid)
        val instantPunch = abs(lpMid - lp2)

        runningPeak = max(instantBass, runningPeak * 0.996).coerceAtLeast(0.015)
        val normBass = (instantBass / runningPeak).coerceIn(0.0, 1.0)
        val normPunch = (instantPunch / runningPeak).coerceIn(0.0, 1.0)

        // ~200 ms rolling baseline
        shortBassMean += 0.025 * (normBass - shortBassMean)
        shortPunchMean += 0.025 * (normPunch - shortPunchMean)

        val bassRatio = normBass / shortBassMean.coerceAtLeast(0.01)
        val punchRatio = normPunch / shortPunchMean.coerceAtLeast(0.01)
        val bestRatio = max(
            if (bassRatio > 1.22) bassRatio else 0.0,
            if (punchRatio > 1.30) punchRatio else 0.0,
        )
        val targetKick = if (bestRatio > 0.0) ((bestRatio - 1.15) / 0.75).coerceIn(0.0, 1.0) else 0.0

        // Ultra-fast attack (~18 ms), crisp musical release (~190 ms)
        smoothedKick = if (targetKick > smoothedKick) {
            smoothedKick + 0.55 * (targetKick - smoothedKick)
        } else {
            smoothedKick * 0.91
        }

        bassEnergy = normBass.toFloat()
        midEnergy = normPunch.toFloat()
        beatIntensity = smoothedKick.coerceIn(0.0, 1.0).toFloat()
    }

    fun reset() {
        lp1 = 0.0
        lp2 = 0.0
        lpMid = 0.0
        shortBassMean = 0.001
        shortPunchMean = 0.001
        runningPeak = 0.04
        smoothedKick = 0.0
        beatIntensity = 0f
        bassEnergy = 0f
        midEnergy = 0f
    }
}
