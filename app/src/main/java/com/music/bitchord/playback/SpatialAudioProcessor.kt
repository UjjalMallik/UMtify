package com.music.bitchord.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import com.music.bitchord.playback.audio.PcmBoundary
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Cheap stand-in for "spatial audio": widens the mid/side image and mixes in
 * a short, low-passed cross-feed between channels — the same trick most
 * consumer virtual-surround plugins use. O(1) per sample, no FFT or
 * convolution, so it costs nothing worth measuring on a phone CPU.
 *
 * Exists because the platform [android.media.audiofx.Virtualizer] produced no
 * audible difference on the reference device — likely swallowed by the OEM's
 * own audio effect chain — so this runs inside ExoPlayer's own audio
 * processor pipeline instead, where nothing else can intercept it.
 *
 * Toggling is clickless: the wet path crossfades against the dry signal over
 * ~60 ms ([mix] ramps toward 1 while [enabled], toward 0 while not), and the
 * wet path keeps running for the whole ramp-out, so neither edge steps the
 * waveform. Enabling from a settled-off state first flushes the crossfeed
 * delay/lowpass state — while settled off the wet path does not run, so that
 * state is stale audio from whenever it last ran and would otherwise thump
 * into the first ramped frames. A flush (seek/track change) snaps [mix] to
 * its target instead: there is no continuous waveform to protect across a
 * flush, and ramping on every track start would just soften the opening.
 *
 * Multichannel (6ch 5.1 / 8ch 7.1, standard FL FR FC LFE SL SR [BL BR]
 * layout) gets a binaural fallback downmix in place while enabled/ramping:
 * FL/FR direct, FC at 0.707 into both ears, surrounds shadowed through a
 * one-pole lowpass at 0.5 (a crude head-shadow/level approximation — no
 * HRTF, no extra delay beyond the lowpass lag), LFE at 0.3 into both ears
 * (kept rather than dropped so the bass the mix intended survives a
 * headphone render; the final limiter downstream catches the summed peaks).
 * The remaining channels are faded to zero by the same ramp, so ramp-out
 * restores the untouched multichannel block. This is what lets an Atmos bed
 * decoded to 5.1 PCM on a device without Dolby's decoder still land as a
 * two-ear image instead of relying on the sink's channel handling.
 */
@UnstableApi
class SpatialAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var enabledState: Boolean = false

    var enabled: Boolean
        get() = enabledState
        set(value) {
            // Enabling from settled-off: the crossfeed state is stale
            // (the wet path has not run since it was written), so flush
            // it before the ramp starts rather than fading old audio in.
            // Re-enabling mid-ramp-out (mix > 0) keeps the warm state.
            // Deferred via [pendingFlush]: this setter runs on the
            // settings/main thread while the delay lines are mutated on
            // the audio thread, so flushing here races process().
            if (value && !enabledState && mix <= 0f) pendingFlush = true
            enabledState = value
        }

    /**
     * Set by [enabled] (any thread), consumed on the audio thread at the
     * top of [process]/[queueInput] before any wet sample is shaped.
     */
    @Volatile
    private var pendingFlush: Boolean = false

    /** Audio-thread only: applies a deferred enable-flush, if one is owed. */
    private fun consumePendingFlush() {
        if (pendingFlush) {
            pendingFlush = false
            flushCrossfeedState()
        }
    }

    /**
     * Wet/dry crossfade position: 0 = dry, 1 = fully widened/downmixed.
     * Ramped per frame in [process]/[queueInput] toward [enabled]'s target
     * over ~60 ms; snapped on flush/reset.
     */
    @Volatile
    private var mix: Float = 0f

    /** How much wider the stereo image gets. 1.0 = untouched. */
    private val widthGain = WIDTH_GAIN

    /** Makeup attenuation after widening, so the wider side energy doesn't clip. */
    private val outputGain = OUTPUT_GAIN

    /** How much of the delayed, low-passed opposite channel gets mixed back in. */
    private val crossfeedGain = 0.2f

    /**
     * One-pole lowpass factor applied to the cross-fed signal — dulls it,
     * like a far ear would. Rate-scaled in [configure] from a fixed corner
     * frequency; it used to be a bare 0.3, so the crossfeed voicing changed
     * with sample rate (Phase 3). 0.3 at 48 kHz is a ~2.72 kHz corner:
     * alpha = 1 - exp(-2*pi*fc/sr).
     */
    private var lowpassCoeff = 0.3f

    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    /** Per-frame [mix] increment for a ~60 ms ramp at the configured rate. */
    private var mixStep: Float = 1f / (48_000f * RAMP_SECONDS)

    private var delayLeft = FloatArray(0)
    private var delayRight = FloatArray(0)
    private var delayIndex = 0
    private var lowpassLeft = 0f
    private var lowpassRight = 0f

    // One-pole head-shadow state for the multichannel surround channels.
    private var surroundShadowLeft = 0f
    private var surroundShadowRight = 0f

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        if (sampleRate > 0) {
            lowpassCoeff = (1.0 - kotlin.math.exp(-2.0 * Math.PI * CROSSFEED_CORNER_HZ / sampleRate)).toFloat()
            mixStep = 1f / (sampleRate * RAMP_SECONDS)
        }
        if (channelCount !in SHAPED_CHANNEL_COUNTS || sampleRate <= 0) {
            delayLeft = FloatArray(0)
            delayRight = FloatArray(0)
            delayIndex = 0
            lowpassLeft = 0f
            lowpassRight = 0f
            surroundShadowLeft = 0f
            surroundShadowRight = 0f
            return
        }
        val delaySamples = (sampleRate * DELAY_MS / 1000f)
            .roundToInt()
            .coerceAtLeast(1)
        if (delayLeft.size != delaySamples) {
            delayLeft = FloatArray(delaySamples)
            delayRight = FloatArray(delaySamples)
        }
        onFlush()
    }

    /**
     * True while widening/downmixing will actually shape a block — enabled,
     * or still ramping out — for stereo and the 5.1/7.1 layouts the
     * binaural fallback handles. Drives limiter engagement downstream, so
     * the ramp-out tail counts.
     */
    val isShapingActive: Boolean
        get() = (enabledState || mix > 0f) && channelCount in SHAPED_CHANNEL_COUNTS

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves dynamic headroom without clamping to [-1.0f, +1.0f].
     *
     * @return true if the block was shaped (wet mix above zero at any
     * frame). A settled-off processor returns false and leaves the block
     * bit-untouched.
     */
    fun process(block: AudioBlock): Boolean {
        consumePendingFlush()
        if (block.frameCount == 0) return false
        if (block.channelCount !in SHAPED_CHANNEL_COUNTS) return false
        if (!enabledState && mix <= 0f) return false
        if (delayLeft.isEmpty()) return false
        return if (block.channelCount == 2) processStereo(block) else processMultichannel(block)
    }

    private fun processStereo(block: AudioBlock): Boolean {
        val delaySize = delayLeft.size
        val totalSamples = block.frameCount * 2
        var idx = 0
        var dIdx = delayIndex
        var lpL = lowpassLeft
        var lpR = lowpassRight
        var m = mix
        val target = if (enabledState) 1f else 0f
        var shaped = false

        while (idx < totalSamples) {
            m = stepMix(m, target)
            // NaN/Inf guard: a poisoned sample must not ring through the
            // crossfeed state or survive the dry/wet blend.
            val left = finiteOrZero(block.samples[idx])
            val right = finiteOrZero(block.samples[idx + 1])

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f * widthGain
            var widenedLeft = mid + side
            var widenedRight = mid - side

            val delayedRight = delayRight[dIdx]
            val delayedLeft = delayLeft[dIdx]
            lpL += lowpassCoeff * (delayedRight - lpL)
            lpR += lowpassCoeff * (delayedLeft - lpR)
            widenedLeft += lpL * crossfeedGain
            widenedRight += lpR * crossfeedGain

            delayLeft[dIdx] = left
            delayRight[dIdx] = right
            dIdx = (dIdx + 1) % delaySize

            if (m > 0f) {
                shaped = true
                // Headroom is preserved: no clamping to [-1.0f, +1.0f]
                block.samples[idx] = left + (widenedLeft * outputGain - left) * m
                block.samples[idx + 1] = right + (widenedRight * outputGain - right) * m
            }
            idx += 2
        }

        mix = m
        delayIndex = dIdx
        lowpassLeft = lpL
        lowpassRight = lpR
        return shaped
    }

    /**
     * Binaural fallback for 6/8-channel blocks; see the class doc for the
     * coefficients. Wet L/R land in channels 0/1 and every other channel
     * fades toward zero with the ramp, so at mix 1 only the binaural pair
     * carries signal and at mix 0 the block is the untouched original.
     */
    private fun processMultichannel(block: AudioBlock): Boolean {
        val channels = block.channelCount
        var idx = 0
        var m = mix
        val target = if (enabledState) 1f else 0f
        var shadowL = surroundShadowLeft
        var shadowR = surroundShadowRight
        var shaped = false

        repeat(block.frameCount) {
            m = stepMix(m, target)
            val fl = finiteOrZero(block.samples[idx])
            val fr = finiteOrZero(block.samples[idx + 1])
            val fc = finiteOrZero(block.samples[idx + 2])
            val lfe = finiteOrZero(block.samples[idx + 3])
            var surroundL = finiteOrZero(block.samples[idx + 4])
            var surroundR = finiteOrZero(block.samples[idx + 5])
            if (channels == 8) {
                // 7.1 back surrounds fold into the side surrounds.
                surroundL += finiteOrZero(block.samples[idx + 6])
                surroundR += finiteOrZero(block.samples[idx + 7])
            }
            shadowL += lowpassCoeff * (surroundL - shadowL)
            shadowR += lowpassCoeff * (surroundR - shadowR)

            val wetLeft = (fl + CENTER_GAIN * fc + SURROUND_GAIN * shadowL +
                LFE_GAIN * lfe) * outputGain
            val wetRight = (fr + CENTER_GAIN * fc + SURROUND_GAIN * shadowR +
                LFE_GAIN * lfe) * outputGain

            if (m > 0f) {
                shaped = true
                block.samples[idx] = fl + (wetLeft - fl) * m
                block.samples[idx + 1] = fr + (wetRight - fr) * m
                for (ch in 2 until channels) {
                    val dry = finiteOrZero(block.samples[idx + ch])
                    block.samples[idx + ch] = dry * (1f - m)
                }
            }
            idx += channels
        }

        mix = m
        surroundShadowLeft = shadowL
        surroundShadowRight = shadowR
        return shaped
    }

    private fun stepMix(current: Float, target: Float): Float = when {
        current < target -> (current + mixStep).coerceAtMost(target)
        current > target -> (current - mixStep).coerceAtLeast(target)
        else -> current
    }

    private fun finiteOrZero(sample: Float): Float =
        if (sample.isFinite()) sample else 0f

    private fun flushCrossfeedState() {
        delayLeft.fill(0f)
        delayRight.fill(0f)
        delayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
        surroundShadowLeft = 0f
        surroundShadowRight = 0f
    }

    /**
     * Stereo 16-bit only: the widening is written in terms of a left and a
     * right sample, and there is no mid/side of a mono voice note or of a 5.1
     * mix to widen. (The Float32 path above does handle 5.1/7.1, via the
     * binaural fallback; this legacy Media3 branch stays stereo-only and
     * bows out of multichannel formats as before.)
     *
     * Bowing out with [AudioProcessor.AudioFormat.NOT_SET] rather than an
     * [AudioProcessor.UnhandledAudioFormatException] is what keeps those
     * tracks playable at all.
     * [DefaultAudioSink][androidx.media3.exoplayer.audio.DefaultAudioSink]
     * configures every processor in its chain whether or not the effect is
     * switched on, and a throw from any
     * of them fails the whole sink — the renderer dies with
     * "MediaCodecAudioRenderer error" before a sample is written. NOT_SET
     * means "inactive for this format" and the chain routes around this
     * processor instead.
     *
     * Nothing from YouTube is anything but stereo, so this only ever showed
     * itself on files from the device: every mono or multichannel track in the
     * local library failed to play while downloads were fine.
     */
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount != 2) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        pendingFlush = false
        flushCrossfeedState()
        // No continuous waveform survives a flush, so snap rather than ramp.
        mix = if (enabledState) 1f else 0f
    }

    override fun onReset() {
        pendingFlush = false
        delayLeft = FloatArray(0)
        delayRight = FloatArray(0)
        delayIndex = 0
        lowpassLeft = 0f
        lowpassRight = 0f
        surroundShadowLeft = 0f
        surroundShadowRight = 0f
        mix = 0f
        channelCount = 0
        sampleRate = 0
    }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        // Legacy 16-bit path is also the audio thread; consume here too so
        // an enable-flush is not left pending forever when process() (the
        // Float32 path) never runs.
        consumePendingFlush()
        val frameCount = inputBuffer.remaining() / BYTES_PER_FRAME
        if (frameCount == 0) return
        val outputBuffer = replaceOutputBuffer(frameCount * BYTES_PER_FRAME)

        if ((!enabledState && mix <= 0f) || delayLeft.isEmpty()) {
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val delaySize = delayLeft.size
        var dIdx = delayIndex
        var lpL = lowpassLeft
        var lpR = lowpassRight
        var m = mix
        val target = if (enabledState) 1f else 0f
        val invScale = 1.0f / 32768.0f

        repeat(frameCount) {
            m = stepMix(m, target)
            val left = inputBuffer.short.toFloat() * invScale
            val right = inputBuffer.short.toFloat() * invScale

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f * widthGain
            var widenedLeft = mid + side
            var widenedRight = mid - side

            val delayedRight = delayRight[dIdx]
            val delayedLeft = delayLeft[dIdx]
            lpL += lowpassCoeff * (delayedRight - lpL)
            lpR += lowpassCoeff * (delayedLeft - lpR)
            widenedLeft += lpL * crossfeedGain
            widenedRight += lpR * crossfeedGain

            delayLeft[dIdx] = left
            delayRight[dIdx] = right
            dIdx = (dIdx + 1) % delaySize

            val outLeft = left + (widenedLeft * outputGain - left) * m
            val outRight = right + (widenedRight * outputGain - right) * m
            outputBuffer.putShort(PcmBoundary.clamp16FromFloat(outLeft))
            outputBuffer.putShort(PcmBoundary.clamp16FromFloat(outRight))
        }
        mix = m
        delayIndex = dIdx
        lowpassLeft = lpL
        lowpassRight = lpR

        outputBuffer.flip()
    }

    companion object {
        /** Stereo width multiplier when spatial audio is on (1.0 = untouched). */
        const val WIDTH_GAIN = 1.8f

        /** Makeup attenuation after widening/downmixing. */
        const val OUTPUT_GAIN = 0.92f

        private val SHAPED_CHANNEL_COUNTS = setOf(2, 6, 8)

        private const val BYTES_PER_FRAME = 4 // stereo, 16-bit

        /**
         * Crossfeed delay. 0.30 ms is roughly the interaural time
         * difference for a hard-panned source — the old 15 ms was an echo,
         * not a far-ear cue, and combed audibly against the direct signal.
         */
        private const val DELAY_MS = 0.30f

        /** Wet/dry crossfade duration for enable/disable toggles. */
        private const val RAMP_SECONDS = 0.060f

        /** Centre channel into each ear in the binaural fallback (-3 dB). */
        private const val CENTER_GAIN = 0.707f

        /** Shadowed surround level into its own ear in the binaural fallback. */
        private const val SURROUND_GAIN = 0.5f

        /** LFE into each ear in the binaural fallback. */
        private const val LFE_GAIN = 0.3f

        /** Crossfeed low-pass corner; matches the old fixed 0.3 coefficient at 48 kHz. */
        private const val CROSSFEED_CORNER_HZ = 2_724.0
    }
}
