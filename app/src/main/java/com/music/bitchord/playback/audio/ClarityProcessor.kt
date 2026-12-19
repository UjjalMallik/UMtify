package com.music.bitchord.playback.audio

import com.music.bitchord.playback.AudioBeatTelemetry
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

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
 * Pure, 64-bit internal precision DSP stage ("Studio Master Clarity"),
 * running inside the canonical Float32 [DspChain] *before* the final
 * loudness/limiter stage.
 *
 * Unlike the old Media3 [androidx.media3.common.audio.BaseAudioProcessor], this
 * stage operates directly on [AudioBlock] Float32 samples. That matters because
 * Media3 only runs a custom `DefaultAudioProcessorChain` on its 16-bit branch;
 * the float branch drops it entirely. [PrecisionAudioSink] already feeds every
 * linear-PCM track through [DspChain], so putting Clarity here makes the switch
 * audible on every route with no engine rebuild.
 *
 * Signal chain (when enabled — strictly matched channels, no Mid/Side):
 *  1. 26 Hz 12 dB/oct high-pass (Q = 0.707) — tightens subsonic rumble.
 *  2. 210 Hz bell cut (-0.9 dB, Q = 1.1) — eases boominess and low-mid mud.
 *  3. 235 Hz bell cut (-2.2 dB, Q = 1.2) — clears boxy veil.
 *  4. 3.2 kHz bell lift (+1.2 dB, Q = 1.0) — vocal & instrument presence.
 *  5. 6.5 kHz bell lift (+1.2 dB, Q = 1.0) — crisp micro-detail.
 *  6. 9.5 kHz high-shelf (+2.0 dB, Q = 0.7) — open studio air.
 *  7. -1.0 dB trim (see [MAKEUP_GAIN]).
 *
 * ## Gain staging (Phase 3, audit H1)
 *
 * This stage used to sit *after* the limiter with +2.2 dB of make-up
 * (misnamed `HEADROOM_GAIN`) and its own tanh peak protector. On loud
 * masters that meant near-constant ~3 dB of gain reduction plus soft
 * clipping — an always-on compressor — and it re-raised both sides of a
 * crossfade toward its ceiling after the blend trim had taken headroom
 * off, so the summed blend could peak around 1.37 in the OS mixer.
 *
 * Now Clarity is a plain tone stage ahead of the single final limiter in
 * [com.music.bitchord.playback.LoudnessProcessor] (-1 dBTP ceiling), and
 * the make-up is a -1.0 dB trim. Measured on a loud, dense master
 * (peak 0.99, RMS ~0.47): the boosts alone raise RMS by ~0.65 dB and
 * peaks to ~1.21, so with the trim peaks reach ~1.01 and the limiter
 * only catches high-frequency overs the presence/air boosts create
 * (mean gain reduction ~1 dB on that worst-case signal, far less on
 * typical crest factors) instead of sitting in the old ~3 dB constant
 * reduction plus tanh shaping. The cost is ~0.9 dB of level against
 * bypass on such masters; the relative voicing curve is unchanged.
 * There is deliberately no limiter or soft clipper here any more; peaks
 * above the ceiling are the final stage's job, once, with lookahead.
 *
 * The voicing above is deliberately gentler than the first cut (halved
 * 210 Hz cut, presence/detail at +1.2 dB): the original stacked cuts and
 * lifts thinned low-mids and pushed presence hard enough to sound
 * processed on already-bright masters.
 *
 * When disabled and the wet/dry crossfade has settled, samples are left
 * untouched (bit-transparent bypass) — but the biquads are still fed the
 * dry signal (output discarded) so their state tracks the programme.
 * Without that, re-enabling after a long bypass faded in against filter
 * state from whenever Clarity last ran, which thumped. The cost is the
 * six biquads per channel running while bypassed; the bit-perfect path
 * never reaches here (it taps telemetry only), so nothing bit-exact pays
 * it. In 5.1/7.1 blocks the LFE channel (index 3, standard layout) is
 * never tone-shaped: presence/air bells on a channel that only carries
 * sub-bass are wasted work and the 26 Hz high-pass would eat intended
 * LFE content.
 *
 * Pause/resume fades are not here any more either — they live in the
 * per-player [FadeGainProcessor].
 */
class ClarityProcessor : FloatAudioProcessor {

    private var sampleRateHz: Int = 48_000
    private var channelCount: Int = 2
    private var configuredRate: Int = 0
    private var configuredChannels: Int = 0

    private var hpf: Array<Biquad> = emptyArray()
    private var antiBoom: Array<Biquad> = emptyArray()
    private var deBox: Array<Biquad> = emptyArray()
    private var presence: Array<Biquad> = emptyArray()
    private var detail: Array<Biquad> = emptyArray()
    private var airShelf: Array<Biquad> = emptyArray()

    // Mix crossfade for the Clarity on/off switch.
    private var wetMix: Float = if (StudioMasterClarityController.enabled) 1f else 0f
    private var wetStep: Float = 0.001f

    /** True while Clarity is on or still crossfading out — drives limiter engagement. */
    val isActive: Boolean
        get() = StudioMasterClarityController.enabled || wetMix > 0f

    override fun configure(sampleRate: Int, channelCount: Int) {
        val rate = sampleRate.coerceAtLeast(8_000)
        val channels = channelCount.coerceAtLeast(1)
        wetStep = 1f / (rate * 0.025f).coerceAtLeast(1f)
        // Same format as last time: keep the filters and their state.
        // Rebuilding on every configure zeroed the biquads and clicked on
        // route changes that did not actually change the format.
        if (rate == configuredRate && channels == configuredChannels && hpf.isNotEmpty()) {
            sampleRateHz = rate
            this.channelCount = channels
            return
        }
        sampleRateHz = rate
        this.channelCount = channels
        configuredRate = rate
        configuredChannels = channels
        rebuildFilters()
    }

    override fun process(block: AudioBlock) {
        processFloat(block)
    }

    /** @return true if the block was actually tone-shaped (wet mix above zero). */
    fun processFloat(block: AudioBlock): Boolean {
        val frames = block.frameCount
        if (frames == 0 || channelCount <= 0 || hpf.isEmpty()) return false
        val samples = block.samples
        val channels = minOf(channelCount, block.channelCount)
        val liveEnabled = StudioMasterClarityController.enabled
        val targetMix = if (liveEnabled) 1f else 0f

        // Bit-transparent bypass when disabled and the tone crossfade has
        // settled. The beat tap still runs so fluid motion does not freeze
        // when Clarity is off.
        if (!liveEnabled && wetMix <= 0f) {
            wetMix = 0f
            // Keep the biquad state warm on the dry signal (output
            // discarded, samples untouched) so re-enabling crossfades
            // against current programme instead of stale state.
            var warmIndex = 0
            repeat(frames) {
                for (ch in 0 until channels) {
                    if (!isLfeChannel(ch, block.channelCount)) {
                        processChannelSample(samples[warmIndex + ch].toDouble(), ch)
                    }
                }
                warmIndex += block.channelCount
            }
            tapTelemetryOnly(block)
            return false
        }

        val tapBeat = AudioBeatTelemetry.isListening
        var modified = false
        var index = 0
        for (frame in 0 until frames) {
            wetMix = stepMix(wetMix, targetMix)
            val mix = wetMix.toDouble()
            if (tapBeat && (frame and 7) == 0) {
                var mono = 0.0
                for (ch in 0 until channels) mono += samples[index + ch].toDouble()
                AudioBeatTelemetry.feedSample(mono / channels)
            }
            if (mix > 0.0) {
                modified = true
                for (ch in 0 until channels) {
                    if (isLfeChannel(ch, block.channelCount)) continue
                    val dry = samples[index + ch].toDouble()
                    val wet = processChannelSample(dry, ch) * MAKEUP_GAIN
                    samples[index + ch] = (dry + (wet - dry) * mix).toFloat()
                }
            }
            index += block.channelCount
        }
        return modified
    }

    /**
     * Feeds the visual beat tap without touching audio, used by [DspChain] on
     * the bit-perfect path where every DSP stage is bypassed.
     */
    fun tapTelemetryOnly(block: AudioBlock) {
        if (!AudioBeatTelemetry.isListening) return
        val frames = block.frameCount
        if (frames == 0 || block.channelCount <= 0) return
        val samples = block.samples
        val stride = block.channelCount shl 3
        var index = 0
        val sampleCount = frames * block.channelCount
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

    /** LFE sits at index 3 in the standard 5.1/7.1 layouts (FL FR FC LFE …). */
    private fun isLfeChannel(ch: Int, blockChannels: Int): Boolean =
        ch == 3 && (blockChannels == 6 || blockChannels == 8)

    private fun processChannelSample(sample: Double, ch: Int): Double {
        var s = hpf[ch].process(sample)
        s = antiBoom[ch].process(s)
        s = deBox[ch].process(s)
        s = presence[ch].process(s)
        s = detail[ch].process(s)
        s = airShelf[ch].process(s)
        return s
    }

    private fun rebuildFilters() {
        val sr = sampleRateHz.toDouble()
        // Nyquist guard: at low sample rates (8/16 kHz voice-grade streams)
        // the presence/detail/air corners would sit at or above Nyquist,
        // where the RBJ formulas degenerate. Cap every corner at 0.45*sr,
        // the same fraction the equaliser uses.
        val cap = 0.45 * sr
        fun corner(hz: Double): Double = hz.coerceAtMost(cap)
        hpf = Array(channelCount) { Biquad().apply { setHighPass(sr, corner(26.0), 0.707) } }
        antiBoom = Array(channelCount) { Biquad().apply { setPeaking(sr, corner(210.0), 1.1, -0.9) } }
        deBox = Array(channelCount) { Biquad().apply { setPeaking(sr, corner(235.0), 1.2, -2.2) } }
        presence = Array(channelCount) { Biquad().apply { setPeaking(sr, corner(3_200.0), 1.0, 1.2) } }
        detail = Array(channelCount) { Biquad().apply { setPeaking(sr, corner(6_500.0), 1.0, 1.2) } }
        airShelf = Array(channelCount) { Biquad().apply { setHighShelf(sr, corner(9_500.0), 0.7, 2.0) } }
    }

    @Suppress("DEPRECATION")
    override fun flush() {
        for (f in hpf) f.reset()
        for (f in antiBoom) f.reset()
        for (f in deBox) f.reset()
        for (f in presence) f.reset()
        for (f in detail) f.reset()
        for (f in airShelf) f.reset()
        wetMix = if (StudioMasterClarityController.enabled) 1f else 0f
    }

    override fun reset() {
        hpf = emptyArray()
        antiBoom = emptyArray()
        deBox = emptyArray()
        presence = emptyArray()
        detail = emptyArray()
        airShelf = emptyArray()
        configuredRate = 0
        configuredChannels = 0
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

    companion object {
        /** -1.0 dB trim; see the gain-staging note above. Was +2.2 dB make-up. */
        val MAKEUP_GAIN: Double = 10.0.pow(-1.0 / 20.0)
    }
}
