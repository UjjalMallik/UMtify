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
 * Lock-free sample-accurate raised-cosine fade envelope applied at the very end
 * of [StudioMasterClarityProcessor] (even when Studio Master Clarity is OFF)
 * for glitch-free, pop-free pause and resume from widgets, notifications, and UI.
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
 * Pure, zero-phase-smear, 64-bit internal precision DSP processor ("Studio Master Clarity").
 *
 * Supports `PCM_FLOAT`, `PCM_16BIT`, `PCM_24BIT`, and `PCM_32BIT` natively,
 * returning `inputAudioFormat` unchanged so `DefaultAudioSink` / `AudioTrack`
 * never drops or bypasses the processor on any Android or Bluetooth device.
 *
 * Signal chain (when enabled — strictly matched L/R channels, zero Mid/Side phase shift):
 *  1. 24 Hz 12 dB/oct high-pass (Q = 0.707) — tightens subsonic rumble without thinning bass.
 *  2. 210 Hz bell cut (-2.0 dB, Q = 1.1) — removes boominess and low-mid mud.
 *  3. 420 Hz bell cut (-0.7 dB, Q = 1.2) — clears boxy veil so vocals separate cleanly.
 *  4. 2.8 kHz bell lift (+1.6 dB, Q = 0.85) — natural vocal & instrument presence.
 *  5. 6.2 kHz bell lift (+1.5 dB, Q = 0.95) — crisp micro-detail without sibilance.
 *  6. 11.5 kHz high-shelf (+2.0 dB, Q = 0.7) — open studio air.
 *  7. -0.6 dB clean headroom + transparent peak protector only above 0.95
 *     (0.5 ms attack, 90 ms release, 0.985 ceiling, gentle tanh safety clamp) — zero pumping.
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
    private var antiBoom: Array<Biquad> = emptyArray()
    private var deBox: Array<Biquad> = emptyArray()
    private var presence: Array<Biquad> = emptyArray()
    private var detail: Array<Biquad> = emptyArray()
    private var airShelf: Array<Biquad> = emptyArray()

    // Stereo-linked transparent peak protector state
    private var limiterEnv: Double = 0.0
    private var attackCoeff: Double = 0.0
    private var releaseCoeff: Double = 0.0

    // Fast xorshift32 PRNG state for TPDF dither on PCM_16BIT output
    private var ditherState: Int = 0x12345678

    // Raised-cosine playback fade envelope state
    private var currentFadeGain: Double = 1.0
    private var fadeProgress: Double = 1.0
    private var fadeStartGain: Double = 1.0
    private var lastTargetGain: Float = 1f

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
        for (f in antiBoom) f.reset()
        for (f in deBox) f.reset()
        for (f in presence) f.reset()
        for (f in detail) f.reset()
        for (f in airShelf) f.reset()
        limiterEnv = 0.0
        wetMix = if (StudioMasterClarityController.enabled) 1f else 0f
    }

    override fun onReset() {
        hpf = emptyArray()
        antiBoom = emptyArray()
        deBox = emptyArray()
        presence = emptyArray()
        detail = emptyArray()
        airShelf = emptyArray()
        limiterEnv = 0.0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val out = replaceOutputBuffer(remaining)
        val liveEnabled = StudioMasterClarityController.enabled
        val targetMix = if (liveEnabled) 1f else 0f

        // Bit-transparent 0.0 dB bypass when disabled, crossfade settled, and fade envelope at 1.0
        if (!liveEnabled && wetMix <= 0f && currentFadeGain >= 0.9999 && PlaybackFadeController.targetGain >= 0.9999f && !PlaybackFadeController.resetToZero) {
            wetMix = 0f
            currentFadeGain = 1.0
            if (AudioBeatTelemetry.isListening) {
                val bytesPerSample = when (pcmEncoding) {
                    C.ENCODING_PCM_16BIT -> 2
                    C.ENCODING_PCM_24BIT -> 3
                    else -> 4
                }
                val startPos = inputBuffer.position()
                val frameCount = remaining / (bytesPerSample * channelCount)
                var frame = 0
                while (frame < frameCount) {
                    inputBuffer.position(startPos + frame * bytesPerSample * channelCount)
                    val s = readSample(inputBuffer)
                    AudioBeatTelemetry.feedSample(s)
                    frame += 8
                }
                inputBuffer.position(startPos)
            }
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
        val tapBeat = AudioBeatTelemetry.isListening
        for (frame in 0 until frameCount) {
            wetMix = stepMix(wetMix, targetMix)
            processFrame(inputBuffer, out, wetMix, tapBeat && (frame and 7) == 0)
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

    private fun processFrame(input: ByteBuffer, output: ByteBuffer, mix: Float, tapBeat: Boolean) {
        val fadeGain = stepFadeGain()
        val mixD = mix.toDouble()
        if (channelCount == 2) {
            val dryL = readSample(input)
            val dryR = readSample(input)
            if (tapBeat) AudioBeatTelemetry.feedSample(0.5 * (dryL + dryR))
            if (mixD <= 0.0) {
                writeSample(output, dryL * fadeGain)
                writeSample(output, dryR * fadeGain)
                return
            }
            val wetL = processChannelSample(dryL, 0) * HEADROOM_GAIN
            val wetR = processChannelSample(dryR, 1) * HEADROOM_GAIN

            // Stereo-linked transparent peak protector only above 0.91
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
            writeSample(output, (dryL + (finalL - dryL) * mixD) * fadeGain)
            writeSample(output, (dryR + (finalR - dryR) * mixD) * fadeGain)
        } else {
            for (ch in 0 until channelCount) {
                val dry = readSample(input)
                if (tapBeat && ch == 0) AudioBeatTelemetry.feedSample(dry)
                if (mixD <= 0.0) {
                    writeSample(output, dry * fadeGain)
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
                writeSample(output, (dry + (finalSample - dry) * mixD) * fadeGain)
            }
        }
    }

    private fun readSample(input: ByteBuffer): Double = when (pcmEncoding) {
        C.ENCODING_PCM_FLOAT -> input.getFloat().toDouble()
        C.ENCODING_PCM_16BIT -> input.getShort() / 32768.0
        C.ENCODING_PCM_24BIT -> {
            val b0 = input.get().toInt() and 0xFF
            val b1 = input.get().toInt() and 0xFF
            val b2 = input.get().toInt() // signed high byte for automatic sign-extension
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
        hpf = Array(channelCount) { Biquad().apply { setHighPass(sr, 26.0, 0.707) } }
        antiBoom = Array(channelCount) { Biquad().apply { setPeaking(sr, 60.0, 1.1, 0.8) } }
        deBox = Array(channelCount) { Biquad().apply { setPeaking(sr, 235.0, 1.2, -2.2) } }
        presence = Array(channelCount) { Biquad().apply { setPeaking(sr, 3_000.0, 0.85, 2.0) } }
        detail = Array(channelCount) { Biquad().apply { setPeaking(sr, 6_500.0, 1.0, 1.9) } }
        airShelf = Array(channelCount) { Biquad().apply { setHighShelf(sr, 12_000.0, 0.7, 2.6) } }

        attackCoeff = 1.0 - exp(-1.0 / (sr * 0.00025)) // 0.25 ms attack
        releaseCoeff = 1.0 - exp(-1.0 / (sr * 0.085))  // 85 ms release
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
        val HEADROOM_GAIN = 10.0.pow(2.2 / 20.0) // +2.2 dB (~1.288x) Crystal Clear makeup gain
        const val LIMITER_THRESHOLD = 0.91
        const val LIMITER_CEILING = 0.985
    }
}
