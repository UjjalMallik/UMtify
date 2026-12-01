package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Audiophile-grade 32-bit Float PCM DSP processor ("Studio Master Clarity").
 *
 * Signal chain (when enabled):
 *  1. 26 Hz 12 dB/oct high-pass (Q = 0.707) — removes subsonic rumble.
 *  2. 240 Hz bell cut (-1.2 dB, Q = 1.1) — lifts low-mid muddiness.
 *  3. 3.4 kHz bell boost (+0.9 dB, Q = 0.95) — natural vocal & acoustic presence.
 *  4. 10.5 kHz high-shelf (+1.8 dB, Q = 0.7) — airy studio shimmer.
 *  5. Frequency-selective Mid/Side openness (stereo only): 1.10x side gain above ~300 Hz.
 *  6. -1.5 dB headroom gain + transparent soft-knee peak limiter at 0.96f (-0.35 dBFS).
 *
 * When disabled, [isActive] returns `false` for true bit-transparent bypass.
 */
@UnstableApi
class StudioMasterClarityProcessor(
    initialEnabled: Boolean = true,
) : BaseAudioProcessor() {

    @Volatile
    private var enabled: Boolean = initialEnabled

    private var wetMix: Float = if (initialEnabled) 1f else 0f
    private var wetStep: Float = 0.002f

    private var sampleRateHz: Int = 48_000
    private var channelCount: Int = 2
    private var isFloatPcm: Boolean = true

    private var hpf: Array<Biquad> = emptyArray()
    private var deMud: Array<Biquad> = emptyArray()
    private var presence: Array<Biquad> = emptyArray()
    private var airShelf: Array<Biquad> = emptyArray()
    private var sideHpf: Biquad = Biquad()

    fun setEnabled(enable: Boolean) {
        enabled = enable
    }

    fun isEnabled(): Boolean = enabled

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
        wetStep = 1f / (sampleRateHz * 0.01f).coerceAtLeast(1f)
        rebuildFilters()
        return inputAudioFormat
    }

    override fun isActive(): Boolean = enabled && super.isActive()

    override fun onFlush() {
        for (f in hpf) f.reset()
        for (f in deMud) f.reset()
        for (f in presence) f.reset()
        for (f in airShelf) f.reset()
        sideHpf.reset()
        wetMix = if (enabled) 1f else 0f
    }

    override fun onReset() {
        hpf = emptyArray()
        deMud = emptyArray()
        presence = emptyArray()
        airShelf = emptyArray()
        sideHpf = Biquad()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val out = replaceOutputBuffer(remaining)
        val targetMix = if (enabled) 1f else 0f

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
            val (wetL, wetR) = processStereoSample(dryL, dryR)
            output.putFloat(dryL + (wetL - dryL) * mix)
            output.putFloat(dryR + (wetR - dryR) * mix)
        } else {
            for (ch in 0 until channelCount) {
                val dry = input.getFloat()
                val wet = processMonoSample(dry, ch)
                output.putFloat(dry + (wet - dry) * mix)
            }
        }
    }

    private fun processFramePcm16(input: ByteBuffer, output: ByteBuffer, mix: Float) {
        if (channelCount == 2) {
            val dryL = input.getShort() / 32768f
            val dryR = input.getShort() / 32768f
            val (wetL, wetR) = processStereoSample(dryL, dryR)
            val outL = dryL + (wetL - dryL) * mix
            val outR = dryR + (wetR - dryR) * mix
            output.putShort((outL.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            output.putShort((outR.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        } else {
            for (ch in 0 until channelCount) {
                val dry = input.getShort() / 32768f
                val wet = processMonoSample(dry, ch)
                val out = dry + (wet - dry) * mix
                output.putShort((out.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
        }
    }

    private fun processMonoSample(sample: Float, ch: Int): Float {
        var x = sample.toDouble()
        x = hpf[ch].process(x)
        x = deMud[ch].process(x)
        x = presence[ch].process(x)
        x = airShelf[ch].process(x)
        return softLimit((x * HEADROOM_GAIN).toFloat())
    }

    private fun processStereoSample(left: Float, right: Float): Pair<Float, Float> {
        var l = left.toDouble()
        var r = right.toDouble()

        l = hpf[0].process(l)
        r = hpf[1].process(r)

        l = deMud[0].process(l)
        r = deMud[1].process(r)

        l = presence[0].process(l)
        r = presence[1].process(r)

        l = airShelf[0].process(l)
        r = airShelf[1].process(r)

        // Frequency-selective Mid/Side openness: widen only side energy above ~300 Hz.
        val mid = 0.5 * (l + r)
        val side = 0.5 * (l - r)
        val highSide = sideHpf.process(side)
        val lowSide = side - highSide
        val widenedSide = lowSide + highSide * SIDE_WIDTH_GAIN

        val outL = softLimit(((mid + widenedSide) * HEADROOM_GAIN).toFloat())
        val outR = softLimit(((mid - widenedSide) * HEADROOM_GAIN).toFloat())
        return outL to outR
    }

    private fun softLimit(x: Float): Float {
        val absX = kotlin.math.abs(x)
        if (absX <= LIMITER_THRESHOLD) return x
        val excess = (absX - LIMITER_THRESHOLD) / (1f - LIMITER_THRESHOLD)
        val compressed = LIMITER_THRESHOLD + (1f - LIMITER_THRESHOLD) * tanh(excess.toDouble()).toFloat()
        return if (x >= 0f) compressed else -compressed
    }

    private fun rebuildFilters() {
        val sr = sampleRateHz.toDouble()
        hpf = Array(channelCount) { Biquad().apply { setHighPass(sr, 26.0, 0.707) } }
        deMud = Array(channelCount) { Biquad().apply { setPeaking(sr, 240.0, 1.1, -1.2) } }
        presence = Array(channelCount) { Biquad().apply { setPeaking(sr, 3400.0, 0.95, 0.9) } }
        airShelf = Array(channelCount) { Biquad().apply { setHighShelf(sr, 10500.0, 0.7, 1.8) } }
        sideHpf = Biquad().apply { setHighPass(sr, 300.0, 0.707) }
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

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        fun setHighPass(sr: Double, freq: Double, q: Double) {
            val w0 = 2.0 * PI * freq / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = ((1.0 + cosW0) / 2.0) / a0
            b1 = (-(1.0 + cosW0)) / a0
            b2 = ((1.0 + cosW0) / 2.0) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun setPeaking(sr: Double, freq: Double, q: Double, gainDb: Double) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freq / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha / a
            b0 = (1.0 + alpha * a) / a0
            b1 = (-2.0 * cosW0) / a0
            b2 = (1.0 - alpha * a) / a0
            a1 = (-2.0 * cosW0) / a0
            a2 = (1.0 - alpha / a) / a0
        }

        fun setHighShelf(sr: Double, freq: Double, q: Double, gainDb: Double) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freq / sr
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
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
        const val HEADROOM_GAIN = 0.8413951 // -1.5 dB
        const val SIDE_WIDTH_GAIN = 1.10
        const val LIMITER_THRESHOLD = 0.96f // -0.35 dBFS
    }
}
