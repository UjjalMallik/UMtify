package com.music.bitchord.playback.audio

import com.music.bitchord.playback.AudioBeatTelemetry
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Shared live state holder for [ClarityProcessor] so toggling the switch in
 * Settings updates the active Float32 processor at the next audio block without
 * restarting playback or creating stale instances.
 */
object StudioMasterClarityController {
    @Volatile
    var enabled: Boolean = true
}

/**
 * Lock-free sample-accurate raised-cosine fade envelope applied at the very end
 * of [ClarityProcessor] (even when Studio Master Clarity is OFF) for glitch-free,
 * pop-free pause and resume from widgets, notifications, and UI.
 */
object PlaybackFadeController {
    @Volatile
    var targetGain: Float = 1f

    @Volatile
    var fadeDurationSamples: Int = 4_800

    @Volatile
    var resetToZero: Boolean = false

    fun fadeOut(durationMs: Int = 240, sampleRateHz: Int = 48_000) {
        fadeDurationSamples = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        targetGain = 0f
    }

    fun fadeIn(durationMs: Int = 100, sampleRateHz: Int = 48_000) {
        fadeDurationSamples = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        targetGain = 1f
    }

    fun startFromZeroAndFadeIn(durationMs: Int = 90, sampleRateHz: Int = 48_000) {
        resetToZero = true
        fadeDurationSamples = ((sampleRateHz * durationMs) / 1000).coerceAtLeast(1)
        targetGain = 1f
    }
}

/**
 * Pure, zero-phase-smear, 64-bit internal precision DSP stage ("Studio Master
 * Clarity"), running inside the canonical Float32 [DspChain].
 *
 * Unlike the old Media3 [androidx.media3.common.audio.BaseAudioProcessor], this
 * stage operates directly on [AudioBlock] Float32 samples. That matters because
 * Media3 only runs a custom `DefaultAudioProcessorChain` on its 16-bit branch;
 * the float branch drops it entirely. [PrecisionAudioSink] already feeds every
 * linear-PCM track through [DspChain], so putting Clarity here makes the switch
 * audible on every route with no engine rebuild.
 *
 * Signal chain (when enabled — strictly matched L/R channels, zero Mid/Side
 * phase shift):
 *  1. 26 Hz 12 dB/oct high-pass (Q = 0.707) — tightens subsonic rumble.
 *  2. 210 Hz bell cut (-1.8 dB, Q = 1.1) — removes boominess and low-mid mud.
 *  3. 235 Hz bell cut (-2.2 dB, Q = 1.2) — clears boxy veil.
 *  4. 3.2 kHz bell lift (+2.2 dB, Q = 1.0) — vocal & instrument presence.
 *  5. 6.5 kHz bell lift (+1.9 dB, Q = 1.0) — crisp micro-detail.
 *  6. 9.5 kHz high-shelf (+2.0 dB, Q = 0.7) — open studio air, tapering into
 *     the 3.5–14 kHz clarity band.
 *  7. +2.2 dB makeup and a stereo-linked transparent peak protector that only
 *     acts above 0.91 (0.25 ms attack, 85 ms release, 0.985 ceiling, gentle
 *     tanh safety clamp) — no pumping, no volume drop.
 *
 * When disabled and the crossfade has settled, samples are left untouched
 * (0.0 dB bit-transparent bypass). The fade envelope still runs, which is what
 * keeps pause/resume click-free while Clarity is off.
 */
class ClarityProcessor : FloatAudioProcessor {

    private var sampleRateHz: Int = 48_000
    private var channelCount: Int = 2

    private var hpf: Array<Biquad> = emptyArray()
    private var antiBoom: Array<Biquad> = emptyArray()
    private var deBox: Array<Biquad> = emptyArray()
    private var presence: Array<Biquad> = emptyArray()
    private var detail: Array<Biquad> = emptyArray()
    private var airShelf: Array<Biquad> = emptyArray()

    // Mix crossfade for the Clarity on/off switch.
    private var wetMix: Float = if (StudioMasterClarityController.enabled) 1f else 0f
    private var wetStep: Float = 0.001f

    // Stereo-linked transparent peak protector state.
    private var limiterEnv: Double = 0.0
    private var attackCoeff: Double = 0.0
    private var releaseCoeff: Double = 0.0

    // Raised-cosine playback fade envelope state.
    private var currentFadeGain: Double = 1.0
    private var fadeProgress: Double = 1.0
    private var fadeStartGain: Double = 1.0
    private var lastTargetGain: Float = 1f

    override fun configure(sampleRate: Int, channelCount: Int) {
        sampleRateHz = sampleRate.coerceAtLeast(8_000)
        this.channelCount = channelCount.coerceAtLeast(1)
        wetStep = 1f / (sampleRateHz * 0.025f).coerceAtLeast(1f)
        rebuildFilters()
    }

    override fun process(block: AudioBlock) {
        val frames = block.frameCount
        if (frames == 0 || channelCount <= 0) return
        val samples = block.samples
        val liveEnabled = StudioMasterClarityController.enabled
        val targetMix = if (liveEnabled) 1f else 0f

        // Bit-transparent 0.0 dB bypass when disabled, the tone crossfade has
        // settled, and the fade envelope is fully open. The beat tap still runs
        // so fluid motion does not freeze when Clarity is off.
        if (!liveEnabled && wetMix <= 0f && currentFadeGain >= 0.9999 &&
            PlaybackFadeController.targetGain >= 0.9999f && !PlaybackFadeController.resetToZero
        ) {
            wetMix = 0f
            currentFadeGain = 1.0
            tapTelemetryOnly(block)
            return
        }

        val tapBeat = AudioBeatTelemetry.isListening
        var index = 0
        for (frame in 0 until frames) {
            wetMix = stepMix(wetMix, targetMix)
            val fadeGain = stepFadeGain()
            val mix = wetMix.toDouble()
            if (channelCount == 2) {
                val dryL = samples[index].toDouble()
                val dryR = samples[index + 1].toDouble()
                if (tapBeat && (frame and 7) == 0) {
                    AudioBeatTelemetry.feedSample(0.5 * (dryL + dryR))
                }
                if (mix <= 0.0) {
                    samples[index] = (dryL * fadeGain).toFloat()
                    samples[index + 1] = (dryR * fadeGain).toFloat()
                } else {
                    val wetL = processChannelSample(dryL, 0) * HEADROOM_GAIN
                    val wetR = processChannelSample(dryR, 1) * HEADROOM_GAIN

                    // Stereo-linked transparent peak protector, so a loud
                    // transient in one channel ducks both rather than shifting
                    // the stereo image.
                    val peak = max(abs(wetL), abs(wetR))
                    val coeff = if (peak > limiterEnv) attackCoeff else releaseCoeff
                    limiterEnv += coeff * (peak - limiterEnv)

                    var gain = 1.0
                    if (limiterEnv > LIMITER_THRESHOLD) {
                        gain = LIMITER_THRESHOLD / limiterEnv
                    }
                    val postPeak = peak * gain
                    if (postPeak > LIMITER_CEILING) {
                        gain *= LIMITER_CEILING / postPeak
                    }

                    val finalL = softClip(wetL * gain)
                    val finalR = softClip(wetR * gain)
                    samples[index] = ((dryL + (finalL - dryL) * mix) * fadeGain).toFloat()
                    samples[index + 1] = ((dryR + (finalR - dryR) * mix) * fadeGain).toFloat()
                }
            } else {
                for (ch in 0 until channelCount) {
                    val dry = samples[index + ch].toDouble()
                    if (tapBeat && ch == 0 && (frame and 7) == 0) {
                        AudioBeatTelemetry.feedSample(dry)
                    }
                    if (mix <= 0.0) {
                        samples[index + ch] = (dry * fadeGain).toFloat()
                        continue
                    }
                    val wet = processChannelSample(dry, ch) * HEADROOM_GAIN
                    val peak = abs(wet)
                    val coeff = if (peak > limiterEnv) attackCoeff else releaseCoeff
                    limiterEnv += coeff * (peak - limiterEnv)

                    var gain = 1.0
                    if (limiterEnv > LIMITER_THRESHOLD) {
                        gain = LIMITER_THRESHOLD / limiterEnv
                    }
                    val postPeak = peak * gain
                    if (postPeak > LIMITER_CEILING) {
                        gain *= LIMITER_CEILING / postPeak
                    }

                    val finalSample = softClip(wet * gain)
                    samples[index + ch] = ((dry + (finalSample - dry) * mix) * fadeGain).toFloat()
                }
            }
            index += channelCount
        }
    }

    /**
     * Feeds the visual beat tap without touching audio, used by [DspChain] on
     * the bit-perfect path where every DSP stage is bypassed.
     */
    fun tapTelemetryOnly(block: AudioBlock) {
        if (!AudioBeatTelemetry.isListening) return
        val frames = block.frameCount
        if (frames == 0 || channelCount <= 0) return
        val samples = block.samples
        val stride = channelCount shl 3
        var index = 0
        val sampleCount = frames * channelCount
        while (index < sampleCount) {
            AudioBeatTelemetry.feedSample(samples[index].toDouble())
            index += stride
        }
    }

    private fun stepMix(current: Float, target: Float): Float {
        if (current == target) return current
        return if (current < target) {
            (current + wetStep).coerceAtMost(target)
        } else {
            (current - wetStep).coerceAtLeast(target)
        }
    }

    private fun stepFadeGain(): Double {
        if (PlaybackFadeController.resetToZero) {
            PlaybackFadeController.resetToZero = false
            currentFadeGain = 0.0
            fadeStartGain = 0.0
            fadeProgress = 0.0
            lastTargetGain = PlaybackFadeController.targetGain
        }
        val target = PlaybackFadeController.targetGain
        if (target != lastTargetGain) {
            lastTargetGain = target
            fadeStartGain = currentFadeGain
            fadeProgress = 0.0
        }
        val targetD = target.toDouble()
        if (fadeProgress < 1.0) {
            val step = 1.0 / PlaybackFadeController.fadeDurationSamples.coerceAtLeast(1)
            fadeProgress = (fadeProgress + step).coerceAtMost(1.0)
            val sCurve = 0.5 - 0.5 * cos(PI * fadeProgress)
            currentFadeGain = fadeStartGain + (targetD - fadeStartGain) * sCurve
        } else {
            currentFadeGain = targetD
        }
        return currentFadeGain
    }

    private fun processChannelSample(sample: Double, ch: Int): Double {
        var s = hpf[ch].process(sample)
        s = antiBoom[ch].process(s)
        s = deBox[ch].process(s)
        s = presence[ch].process(s)
        s = detail[ch].process(s)
        s = airShelf[ch].process(s)
        return s
    }

    /**
     * Gentle tanh safety soft-clipper above [LIMITER_CEILING] (0.985) so peaks
     * never hard-clip or crackle even at 100% volume.
     */
    private fun softClip(x: Double): Double {
        val ax = abs(x)
        if (ax <= LIMITER_CEILING) return x
        val sign = if (x >= 0.0) 1.0 else -1.0
        val excess = ax - LIMITER_CEILING
        val headroom = 1.0 - LIMITER_CEILING
        return sign * (LIMITER_CEILING + headroom * tanh(excess / headroom))
    }

    private fun rebuildFilters() {
        val sr = sampleRateHz.toDouble()
        hpf = Array(channelCount) { Biquad().apply { setHighPass(sr, 26.0, 0.707) } }
        antiBoom = Array(channelCount) { Biquad().apply { setPeaking(sr, 210.0, 1.1, -1.8) } }
        deBox = Array(channelCount) { Biquad().apply { setPeaking(sr, 235.0, 1.2, -2.2) } }
        presence = Array(channelCount) { Biquad().apply { setPeaking(sr, 3_200.0, 1.0, 2.2) } }
        detail = Array(channelCount) { Biquad().apply { setPeaking(sr, 6_500.0, 1.0, 1.9) } }
        airShelf = Array(channelCount) { Biquad().apply { setHighShelf(sr, 9_500.0, 0.7, 2.0) } }

        attackCoeff = 1.0 - exp(-1.0 / (sr * 0.00025)) // 0.25 ms attack
        releaseCoeff = 1.0 - exp(-1.0 / (sr * 0.085))  // 85 ms release
        limiterEnv = 0.0
    }

    @Suppress("DEPRECATION")
    override fun flush() {
        for (f in hpf) f.reset()
        for (f in antiBoom) f.reset()
        for (f in deBox) f.reset()
        for (f in presence) f.reset()
        for (f in detail) f.reset()
        for (f in airShelf) f.reset()
        limiterEnv = 0.0
        wetMix = if (StudioMasterClarityController.enabled) 1f else 0f
    }

    override fun reset() {
        hpf = emptyArray()
        antiBoom = emptyArray()
        deBox = emptyArray()
        presence = emptyArray()
        detail = emptyArray()
        airShelf = emptyArray()
        limiterEnv = 0.0
        currentFadeGain = 1.0
        fadeProgress = 1.0
        fadeStartGain = 1.0
        lastTargetGain = 1f
    }

    private class Biquad {
        private var b0 = 1.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var a1 = 0.0
        private var a2 = 0.0
        private var z1 = 0.0
        private var z2 = 0.0

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun process(input: Double): Double {
            val out = input * b0 + z1
            z1 = input * b1 - out * a1 + z2
            z2 = input * b2 - out * a2
            return out
        }

        fun setHighPass(sampleRate: Double, freqHz: Double, q: Double) {
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = ((1.0 + cosW0) / 2.0) / a0
            b1 = (-(1.0 + cosW0)) / a0
            b2 = ((1.0 + cosW0) / 2.0) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun setPeaking(sampleRate: Double, freqHz: Double, q: Double, gainDb: Double) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha / a
            b0 = (1.0 + alpha * a) / a0
            b1 = (-2.0 * cosW0) / a0
            b2 = (1.0 - alpha * a) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha / a) / a0
        }

        fun setHighShelf(sampleRate: Double, freqHz: Double, q: Double, gainDb: Double) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0 * q)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
            b0 = (a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)) / a0
            b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / a0
            b2 = (a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) / a0
            a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / a0
            a2 = ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0
        }
    }

    private companion object {
        val HEADROOM_GAIN = 10.0.pow(2.2 / 20.0)
        const val LIMITER_THRESHOLD = 0.91
        const val LIMITER_CEILING = 0.985
    }
}
