package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.exp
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

    /**
     * Derived from the two consumer flags above — the single source of
     * truth. Nothing outside this object may set it: the setting being on
     * is not a consumer, only a visible, playing surface is.
     */
    @Volatile
    var isListening: Boolean = false
        private set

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

    // ---- Rate-scaled coefficients (Phase 3) --------------------------------
    //
    // feedSample is called once per 8 frames, so the effective rate is
    // sampleRate/8. Every coefficient below used to be a bare constant tuned
    // at 48 kHz, which moved every corner and time constant with the stream
    // rate. They are now derived from the corner frequencies / time
    // constants those constants implied at 48 kHz (alpha = 1-exp(-2*pi*fc/fs)
    // for the one-poles, alpha = 1-exp(-1/(tau*fs)) for the smoothers), so
    // 48 kHz behaviour is unchanged and other rates voice the same.

    @Volatile
    private var bassAlpha: Double = 0.16
    @Volatile
    private var midAlpha: Double = 0.42
    @Volatile
    private var meanAlpha: Double = 0.025
    @Volatile
    private var peakDecay: Double = 0.996
    @Volatile
    private var kickAttackAlpha: Double = 0.55
    @Volatile
    private var kickReleaseDecay: Double = 0.91

    /** Tells the detector the stream rate; called from the DSP chain's configure. */
    fun setSampleRate(sampleRateHz: Int) {
        if (sampleRateHz <= 0) return
        val fs = sampleRateHz / 8.0 // one feedSample per 8 frames
        bassAlpha = 1.0 - exp(-2.0 * Math.PI * BASS_CORNER_HZ / fs)
        midAlpha = 1.0 - exp(-2.0 * Math.PI * MID_CORNER_HZ / fs)
        meanAlpha = 1.0 - exp(-1.0 / (MEAN_TAU_SECONDS * fs))
        peakDecay = exp(-1.0 / (PEAK_TAU_SECONDS * fs))
        kickAttackAlpha = 1.0 - exp(-1.0 / (KICK_ATTACK_TAU_SECONDS * fs))
        kickReleaseDecay = exp(-1.0 / (KICK_RELEASE_TAU_SECONDS * fs))
    }

    fun feedSample(monoSample: Double) {
        if (!isListening) return
        // 2-pole low-pass (~140 Hz at stride 8)
        lp1 += bassAlpha * (monoSample - lp1)
        lp2 += bassAlpha * (lp1 - lp2)
        val instantBass = abs(lp2)

        // Band-pass (~140–500 Hz)
        lpMid += midAlpha * (monoSample - lpMid)
        val instantPunch = abs(lpMid - lp2)

        runningPeak = max(instantBass, runningPeak * peakDecay).coerceAtLeast(0.015)
        val normBass = (instantBass / runningPeak).coerceIn(0.0, 1.0)
        val normPunch = (instantPunch / runningPeak).coerceIn(0.0, 1.0)

        // ~200 ms rolling baseline
        shortBassMean += meanAlpha * (normBass - shortBassMean)
        shortPunchMean += meanAlpha * (normPunch - shortPunchMean)

        val bassRatio = normBass / shortBassMean.coerceAtLeast(0.01)
        val punchRatio = normPunch / shortPunchMean.coerceAtLeast(0.01)
        val bestRatio = max(
            if (bassRatio > 1.22) bassRatio else 0.0,
            if (punchRatio > 1.30) punchRatio else 0.0,
        )
        val targetKick = if (bestRatio > 0.0) ((bestRatio - 1.15) / 0.75).coerceIn(0.0, 1.0) else 0.0

        // Ultra-fast attack (~18 ms), crisp musical release (~190 ms)
        smoothedKick = if (targetKick > smoothedKick) {
            smoothedKick + kickAttackAlpha * (targetKick - smoothedKick)
        } else {
            smoothedKick * kickReleaseDecay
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

    // Corners/time constants implied by the original constants at 48 kHz.
    private const val BASS_CORNER_HZ = 166.5
    private const val MID_CORNER_HZ = 520.2
    private const val MEAN_TAU_SECONDS = 0.00658
    private const val PEAK_TAU_SECONDS = 0.04158
    private const val KICK_ATTACK_TAU_SECONDS = 0.000209
    private const val KICK_RELEASE_TAU_SECONDS = 0.001767
}
