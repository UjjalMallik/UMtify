package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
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
 * Shared live state holder for [StudioMasterClarityProcessor] so toggling the
 * switch in Settings updates the active processor inside `PlaybackService`
 * immediately without restarting playback or creating stale instances.
 */
object StudioMasterClarityController {
    @Volatile
    var enabled: Boolean = true
}

/**
 * Mastering-grade 64-bit internal precision DSP processor ("Studio Master Clarity").
 *
 * Signal chain (when enabled):
 *  1. 28 Hz 12 dB/oct high-pass (Q = 0.707) — subsonic protection.
 *  2. 65 Hz bell boost (+1.2 dB, Q = 0.9) — tight, controlled low-end punch.
 *  3. 260 Hz bell cut (-1.8 dB, Q = 1.1) — de-mud / unveil filter.
 *  4. 2.8 kHz bell boost (+1.8 dB, Q = 0.85) — crystal vocal & instrument presence.
 *  5. 5.5 kHz bell boost (+1.4 dB, Q = 1.0) — crisp detail lift.
 *  6. 11.0 kHz high-shelf (+2.4 dB, Q = 0.7) — airy studio shimmer.
 *  7. Natural stereo openness (stereo only): 300 Hz high-pass on Side (L - R) with 1.12x HF width.
 *  8. +1.8 dB clean makeup gain + stereo-linked smooth envelope peak limiter
 *     (0.4 ms attack, 65 ms release, 0.88 threshold, 0.96 ceiling) + tanh safety soft-clipper.
 *
 * [isActive] always returns `true` for valid PCM_16BIT / PCM_FLOAT formats so
 * `DefaultAudioSink` never drops the processor from the live pipeline. When
 * disabled and `wetMix == 0f`, audio is copied straight through untouched (0 dB
 * bit-transparent bypass), with a click-free ~20 ms crossfade on toggle.
 */
@UnstableApi
class StudioMasterClarityProcessor(
    initialEnabled: Boolean = StudioMasterClarityController.enabled,
) : BaseAudioProcessor() {

    init {
        StudioMasterClarityController.enabled = initialEnabled
    }

    private var wetMix: Float = if (StudioMasterClarityController.enabled) 1f else 0f
    private var wetStep: Float = 0.001f

    private var sampleRateHz: Int = 48_000
    private var channelCount: Int = 2
    private var isFloatPcm: Boolean = true

    private var hpf: Array<Biquad> = emptyArray()
    private var lowPunch: Array<Biquad> = emptyArray()
    private var deMud: Array<Biquad> = emptyArray()
    private var presence: Array<Biquad> = emptyArray()
    private var detail: Array<Biquad> = emptyArray()
    private var airShelf: Array<Biquad> = emptyArray()
    private var sideHpf: Biquad = Biquad()

    // Stereo-linked envelope peak limiter state
    private var limiterEnv: Double = 0.0
    private var attackCoeff: Double = 0.0
    private var releaseCoeff: Double = 0.0

    // Fast xorshift32 PRNG state for TPDF dither on PCM_16BIT output
    private var ditherState: Int = 0x12345678

    fun setEnabled(enable: Boolean) {
        StudioMasterClarityController.enabled = enable
    }

    fun isEnabled(): Boolean = StudioMasterClarityController.enabled

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val encoding = inputAudioFormat.encoding
        if (encoding != C.ENCODING_PCM_FLOAT && encoding != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        if (inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRateHz = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        isFloatPcm = encoding == C.ENCODING_PCM_FLOAT
        wetStep = 1f / (sampleRateHz * 0.02f).coerceAtLeast(1f)
        rebuildFilters()
        return inputAudioFormat
    }

    override fun isActive(): Boolean = super.isActive()

    override fun onFlush() {
        for (f in hpf) f.reset()
        for (f in lowPunch) f.reset()
        for (f in deMud) f.reset()
        for (f in presence) f.reset()
        for (f in detail) f.reset()
        for (f in airShelf) f.reset()
        sideHpf.reset()
        limiterEnv = 0.0
        wetMix = if (StudioMasterClarityController.enabled) 1f else 0f
    }

    override fun onReset() {
        hpf = emptyArray()
        lowPunch = emptyArray()
        deMud = emptyArray()
        presence = emptyArray()
        detail = emptyArray()
        airShelf = emptyArray()
        sideHpf = Biquad()
        limiterEnv = 0.0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val out = replaceOutputBuffer(remaining)
        val liveEnabled = StudioMasterClarityController.enabled
        val targetMix = if (liveEnabled) 1f else 0f

        // Bit-transparent 0 dB bypass when disabled and crossfade has settled
        if (!liveEnabled && wetMix <= 0f) {
            wetMix = 0f
            out.put(inputBuffer)
            out.flip()
            return
        }

        if (isFloatPcm) {
            val frameCount = remaining / (4 * channelCount)
            for (frame in 0 until frameCount) {
                wetMix = stepMix(wetMix, targetMix)
                processFrameFloat(inputBuffer, out, wetMix)
            }
        } else {
            val frameCount = remaining / (2 * channelCount)
            for (frame in 0 until frameCount) {
                wetMix = stepMix(wetMix, targetMix)
                processFramePcm16(inputBuffer, out, wetMix)
            }
        }
        out.flip()
    }

    private fun stepMix(current: Float, target: Float): Float {
        if (current == target) return current
        return if (current < target) {
            (current + wetStep).coerceAtMost(target)
        } else {
            (current - wetStep).coerceAtLeast(target)
        }
    }

    private fun processFrameFloat(input: ByteBuffer, output: ByteBuffer, mix: Float) {
        if (channelCount == 2) {
            val dryL = input.getFloat()
            val dryR = input.getFloat()
            val (wetL, wetR) = processStereoSample(dryL.toDouble(), dryR.toDouble())
            output.putFloat(dryL + (wetL.toFloat() - dryL) * mix)
            output.putFloat(dryR + (wetR.toFloat() - dryR) * mix)
        } else {
            for (ch in 0 until channelCount) {
                val dry = input.getFloat()
                val wet = processMonoSample(dry.toDouble(), ch)
                output.putFloat(dry + (wet.toFloat() - dry) * mix)
            }
        }
    }

    private fun processFramePcm16(input: ByteBuffer, output: ByteBuffer, mix: Float) {
        if (channelCount == 2) {
            val dryL = input.getShort() / 32768.0
            val dryR = input.getShort() / 32768.0
            val (wetL, wetR) = processStereoSample(dryL, dryR)
            val outL = dryL + (wetL - dryL) * mix.toDouble()
            val outR = dryR + (wetR - dryR) * mix.toDouble()
            output.putShort(floatToPcm16WithTpdfDither(outL))
            output.putShort(floatToPcm16WithTpdfDither(outR))
        } else {
            for (ch in 0 until channelCount) {
                val dry = input.getShort() / 32768.0
                val wet = processMonoSample(dry, ch)
                val out = dry + (wet - dry) * mix.toDouble()
                output.putShort(floatToPcm16WithTpdfDither(out))
            }
        }
    }

    private fun processStereoSample(inL: Double, inR: Double): Pair<Double, Double> {
        var l = hpf[0].process(inL)
        var r = hpf[1].process(inR)

        l = lowPunch[0].process(l)
        r = lowPunch[1].process(r)

        l = deMud[0].process(l)
        r = deMud[1].process(r)

        l = presence[0].process(l)
        r = presence[1].process(r)

        l = detail[0].process(l)
        r = detail[1].process(r)

        l = airShelf[0].process(l)
        r = airShelf[1].process(r)

        // Natural stereo openness: keep bass <300 Hz centered, widen HF side by 1.12x
        val mid = 0.5 * (l + r)
        val side = 0.5 * (l - r)
        val sideHigh = sideHpf.process(side)
        val sideLow = side - sideHigh
        val outSide = sideLow + sideHigh * STEREO_HF_WIDTH

        l = (mid + outSide) * MAKEUP_GAIN
        r = (mid - outSide) * MAKEUP_GAIN

        // Stereo-linked smooth envelope peak limiter
        val peak = max(abs(l), abs(r))
        val coeff = if (peak > limiterEnv) attackCoeff else releaseCoeff
        limiterEnv += coeff * (peak - limiterEnv)

        var gain = 1.0
        if (limiterEnv > LIMITER_THRESHOLD) {
            gain = LIMITER_THRESHOLD / limiterEnv
        }
        // Hard-ceiling guard
        val postPeak = peak * gain
        if (postPeak > LIMITER_CEILING) {
            gain *= LIMITER_CEILING / postPeak
        }

        return softClip(l * gain) to softClip(r * gain)
    }

    private fun processMonoSample(sample: Double, ch: Int): Double {
        var s = hpf[ch].process(sample)
        s = lowPunch[ch].process(s)
        s = deMud[ch].process(s)
        s = presence[ch].process(s)
        s = detail[ch].process(s)
        s = airShelf[ch].process(s)
        s *= MAKEUP_GAIN

        val peak = abs(s)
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

        return softClip(s * gain)
    }

    /**
     * Gentle tanh safety soft-clipper above [LIMITER_CEILING] (0.96) so peaks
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

    private fun floatToPcm16WithTpdfDither(sample: Double): Short {
        val r1 = nextUniformUnit()
        val r2 = nextUniformUnit()
        val dither = (r1 - r2) * (1.0 / 32768.0)
        val scaled = ((sample + dither) * 32767.0).toInt()
        return scaled.coerceIn(-32768, 32767).toShort()
    }

    private fun nextUniformUnit(): Double {
        var x = ditherState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        ditherState = x
        return (x ushr 1).toDouble() / Int.MAX_VALUE.toDouble()
    }

    private fun rebuildFilters() {
        val sr = sampleRateHz.toDouble().coerceAtLeast(8_000.0)
        hpf = Array(channelCount) { Biquad().apply { setHighPass(sr, 28.0, 0.707) } }
        lowPunch = Array(channelCount) { Biquad().apply { setPeaking(sr, 65.0, 0.9, 1.2) } }
        deMud = Array(channelCount) { Biquad().apply { setPeaking(sr, 260.0, 1.1, -1.8) } }
        presence = Array(channelCount) { Biquad().apply { setPeaking(sr, 2_800.0, 0.85, 1.8) } }
        detail = Array(channelCount) { Biquad().apply { setPeaking(sr, 5_500.0, 1.0, 1.4) } }
        airShelf = Array(channelCount) { Biquad().apply { setHighShelf(sr, 11_000.0, 0.7, 2.4) } }
        sideHpf = Biquad().apply { setHighPass(sr, 300.0, 0.707) }

        attackCoeff = 1.0 - exp(-1.0 / (sr * 0.0004))  // 0.4 ms attack
        releaseCoeff = 1.0 - exp(-1.0 / (sr * 0.065))  // 65 ms release
        limiterEnv = 0.0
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
        val MAKEUP_GAIN = 10.0.pow(1.8 / 20.0) // +1.8 dB (~1.230x)
        const val STEREO_HF_WIDTH = 1.12
        const val LIMITER_THRESHOLD = 0.88
        const val LIMITER_CEILING = 0.96
    }
}
