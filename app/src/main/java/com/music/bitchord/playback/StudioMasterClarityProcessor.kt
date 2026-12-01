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
 * Supports `PCM_FLOAT`, `PCM_16BIT`, `PCM_24BIT`, and `PCM_32BIT` natively,
 * returning `inputAudioFormat` unchanged so `DefaultAudioSink` / `AudioTrack`
 * never drops or bypasses the processor on any Android or Bluetooth device.
 *
 * Signal chain (when enabled):
 *  1. 28 Hz 12 dB/oct high-pass (Q = 0.707) — clears subsonic rumble.
 *  2. 60 Hz bell boost (+1.5 dB, Q = 1.0) — tight, defined low-end punch.
 *  3. 240 Hz bell cut (-2.2 dB, Q = 1.15) — lifts low-mid muddiness.
 *  4. 2.6 kHz bell boost (+2.2 dB, Q = 0.85) — vocal presence.
 *  5. 5.8 kHz bell boost (+2.0 dB, Q = 0.95) — crisp instrument detail.
 *  6. 11.5 kHz high-shelf (+2.8 dB, Q = 0.7) — airy studio shimmer.
 *  7. Natural stereo openness (stereo only): 350 Hz high-pass on Side (L - R) with 1.12x HF width.
 *  8. +2.2 dB clean makeup gain + stereo-linked smooth envelope peak limiter
 *     (0.3 ms attack, 70 ms release, 0.86 threshold, 0.97 ceiling) + tanh safety soft-clipper.
 *
 * [isActive] always returns `true` for supported PCM formats. When disabled and
 * `wetMix == 0f`, audio is copied verbatim (0.0 dB bit-transparent bypass), with
 * a click-free ~25 ms crossfade on toggle.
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
    private var pcmEncoding: Int = C.ENCODING_PCM_FLOAT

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
        if (encoding != C.ENCODING_PCM_FLOAT &&
            encoding != C.ENCODING_PCM_16BIT &&
            encoding != C.ENCODING_PCM_24BIT &&
            encoding != C.ENCODING_PCM_32BIT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        if (inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRateHz = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        pcmEncoding = encoding
        wetStep = 1f / (sampleRateHz * 0.025f).coerceAtLeast(1f)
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

        // Bit-transparent 0.0 dB bypass when disabled and crossfade has settled
        if (!liveEnabled && wetMix <= 0f) {
            wetMix = 0f
            out.put(inputBuffer)
            out.flip()
            return
        }

        val bytesPerSample = when (pcmEncoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            else -> 4 // PCM_FLOAT and PCM_32BIT
        }
        val frameCount = remaining / (bytesPerSample * channelCount)
        for (frame in 0 until frameCount) {
            wetMix = stepMix(wetMix, targetMix)
            processFrame(inputBuffer, out, wetMix)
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

    private fun processFrame(input: ByteBuffer, output: ByteBuffer, mix: Float) {
        val mixD = mix.toDouble()
        if (channelCount == 2) {
            val dryL = readSample(input)
            val dryR = readSample(input)
            val (wetL, wetR) = processStereoSample(dryL, dryR)
            writeSample(output, dryL + (wetL - dryL) * mixD)
            writeSample(output, dryR + (wetR - dryR) * mixD)
        } else {
            for (ch in 0 until channelCount) {
                val dry = readSample(input)
                val wet = processMonoSample(dry, ch)
                writeSample(output, dry + (wet - dry) * mixD)
            }
        }
    }

    private fun readSample(input: ByteBuffer): Double = when (pcmEncoding) {
        C.ENCODING_PCM_FLOAT -> input.getFloat().toDouble()
        C.ENCODING_PCM_16BIT -> input.getShort() / 32768.0
        C.ENCODING_PCM_24BIT -> {
            val b0 = input.get().toInt() and 0xFF
            val b1 = input.get().toInt() and 0xFF
            val b2 = input.get().toInt() // signed high byte
            ((b2 shl 16) or (b1 shl 8) or b0) / 8388608.0
        }
        C.ENCODING_PCM_32BIT -> input.getInt() / 2147483648.0
        else -> 0.0
    }

    private fun writeSample(output: ByteBuffer, sample: Double) {
        when (pcmEncoding) {
            C.ENCODING_PCM_FLOAT -> output.putFloat(sample.toFloat())
            C.ENCODING_PCM_16BIT -> output.putShort(floatToPcm16WithTpdfDither(sample))
            C.ENCODING_PCM_24BIT -> {
                val v = (sample.coerceIn(-1.0, 1.0) * 8388607.0).toInt().coerceIn(-8388608, 8388607)
                output.put((v and 0xFF).toByte())
                output.put(((v ushr 8) and 0xFF).toByte())
                output.put(((v ushr 16) and 0xFF).toByte())
            }
            C.ENCODING_PCM_32BIT -> {
                val v = (sample.coerceIn(-1.0, 1.0) * 2147483647.0).toInt()
                output.putInt(v)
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

        // Natural stereo openness: keep bass <350 Hz centered, widen HF side by 1.12x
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
     * Gentle tanh safety soft-clipper above [LIMITER_CEILING] (0.97) so peaks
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
        lowPunch = Array(channelCount) { Biquad().apply { setPeaking(sr, 60.0, 1.0, 1.5) } }
        deMud = Array(channelCount) { Biquad().apply { setPeaking(sr, 240.0, 1.15, -2.2) } }
        presence = Array(channelCount) { Biquad().apply { setPeaking(sr, 2_600.0, 0.85, 2.2) } }
        detail = Array(channelCount) { Biquad().apply { setPeaking(sr, 5_800.0, 0.95, 2.0) } }
        airShelf = Array(channelCount) { Biquad().apply { setHighShelf(sr, 11_500.0, 0.7, 2.8) } }
        sideHpf = Biquad().apply { setHighPass(sr, 350.0, 0.707) }

        attackCoeff = 1.0 - exp(-1.0 / (sr * 0.0003))  // 0.3 ms attack
        releaseCoeff = 1.0 - exp(-1.0 / (sr * 0.070))  // 70 ms release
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
        val MAKEUP_GAIN = 10.0.pow(2.2 / 20.0) // +2.2 dB (~1.288x)
        const val STEREO_HF_WIDTH = 1.12
        const val LIMITER_THRESHOLD = 0.86
        const val LIMITER_CEILING = 0.97
    }
}
