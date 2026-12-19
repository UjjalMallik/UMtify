package com.music.bitchord.playback

import com.music.bitchord.playback.audio.AudioBlock
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin

/**
 * Voicings for [Surround3dProcessor]. Every value is a target the audio
 * thread glides towards (see the processor's smoothing notes), so switching
 * mode mid-track never steps a coefficient.
 *
 * @param width Mid/side side gain above [sideHighPassHz]. 1.0 = untouched.
 * @param sideHighPassHz Corner below which the side signal is anchored to
 *   the centre instead of widened, so bass stays mono-solid.
 * @param lowSideGain Gain of the below-corner side residue. Well under 1:
 *   out-of-phase bass is pulled toward the middle, not just left alone.
 * @param crossfeedGain Level of the delayed, ear-shadowed opposite channel.
 * @param crossfeedDelayMs Interaural time difference of the crossfeed,
 *   0.18-0.32 ms — the range a real head produces.
 * @param crossfeedLowPassHz Ear-shadow corner: the far ear hears mostly
 *   low frequencies, so the crossfeed is dulled to 800-1100 Hz.
 * @param reflectionGain Overall early-reflection level.
 * @param tailFeedback Feedback of the damped cross-coupled tail combs.
 *   Always < 1 with a low-pass in the loop, so the tail is unconditionally
 *   stable and bounded.
 * @param tailGain Level of the diffuse tail under the early reflections.
 * @param dampingHz High-frequency damping corner for reflections and tail;
 *   real rooms absorb treble first.
 * @param centerAnchorStrength How hard the centre image (vocals, dialogue)
 *   is held against the widening when the anchor is switched on.
 * @param trim Loudness-matching makeup trim. Widening plus crossfeed plus
 *   reflections raise both RMS and peaks; this pulls the wet path back to
 *   roughly the dry path's subjective level (correlated programme material
 *   measures within ~+0.9 dB RMS in simulation, peaks stay under ~1.4 for
 *   full-scale noise) so the final limiter downstream only catches overs
 *   instead of riding the whole track.
 */
enum class Surround3dMode(
    val width: Float,
    val sideHighPassHz: Float,
    val lowSideGain: Float,
    val crossfeedGain: Float,
    val crossfeedDelayMs: Float,
    val crossfeedLowPassHz: Float,
    val reflectionGain: Float,
    val tailFeedback: Float,
    val tailGain: Float,
    val dampingHz: Float,
    val centerAnchorStrength: Float,
    val trim: Float,
) {
    /** Reference voicing: honest widening, short room, centre held. */
    STUDIO(
        width = 1.35f, sideHighPassHz = 130f, lowSideGain = 0.45f,
        crossfeedGain = 0.14f, crossfeedDelayMs = 0.22f, crossfeedLowPassHz = 950f,
        reflectionGain = 0.10f, tailFeedback = 0.35f, tailGain = 0.06f,
        dampingHz = 4_500f, centerAnchorStrength = 0.70f, trim = 0.88f,
    ),

    /** Bigger room: stronger, longer reflections, slightly less anchor. */
    CONCERT(
        width = 1.40f, sideHighPassHz = 120f, lowSideGain = 0.40f,
        crossfeedGain = 0.16f, crossfeedDelayMs = 0.26f, crossfeedLowPassHz = 900f,
        reflectionGain = 0.18f, tailFeedback = 0.55f, tailGain = 0.10f,
        dampingHz = 3_800f, centerAnchorStrength = 0.55f, trim = 0.85f,
    ),

    /** Widest image and the strongest dialogue anchor, bass locked centre. */
    CINEMA(
        width = 1.50f, sideHighPassHz = 110f, lowSideGain = 0.30f,
        crossfeedGain = 0.20f, crossfeedDelayMs = 0.30f, crossfeedLowPassHz = 850f,
        reflectionGain = 0.14f, tailFeedback = 0.45f, tailGain = 0.08f,
        dampingHz = 4_200f, centerAnchorStrength = 0.90f, trim = 0.82f,
    ),

    /** Narrow, dry and centre-forward: intelligibility over spectacle. */
    LATE_NIGHT(
        width = 1.20f, sideHighPassHz = 150f, lowSideGain = 0.55f,
        crossfeedGain = 0.12f, crossfeedDelayMs = 0.18f, crossfeedLowPassHz = 1_100f,
        reflectionGain = 0.06f, tailFeedback = 0.25f, tailGain = 0.04f,
        dampingHz = 5_000f, centerAnchorStrength = 1.00f, trim = 0.88f,
    ),
}

/**
 * Float32 3D surround stage for the [com.music.bitchord.playback.audio.DspChain]:
 * a headphone-oriented spatializer built from cheap, stable parts instead of
 * the platform EnvironmentalReverb/DynamicsProcessing pair, whose voicing
 * varies by OEM and which sits outside the chain where the final limiter
 * cannot see its peaks. This stage runs before that limiter, so everything
 * it adds is peak-managed exactly once.
 *
 * Signal flow (stereo only; mono and multichannel pass through untouched):
 *  1. **Mid/side widening with anchored bass.** The side signal is split by
 *     a 2nd-order high-pass (~110-150 Hz by mode): above the corner it is
 *     widened, below it the residue is attenuated toward the centre, so
 *     kick/bass stay solid instead of smearing out of phase.
 *  2. **Crossfeed with a real ITD.** Each ear receives the opposite channel
 *     delayed 0.18-0.32 ms (fractional delay, linear interpolation) and
 *     low-passed at 800-1100 Hz — the ear-shadow a real head produces.
 *  3. **Early reflections + tail.** Eight prime-spaced taps (11-47 ms,
 *     different per ear, mixed signs, cross-fed) through a 3.5-5 kHz
 *     damping low-pass, plus a low-density diffuse tail: two cross-coupled
 *     feedback combs (23/29 ms) with the same damping in the loop.
 *  4. **Center Anchor** (default on). The mid channel gets a small gain
 *     lift and a gentle air shelf (~6 kHz) scaled by the mode's anchor
 *     strength, holding vocals/dialogue in the middle against the widening
 *     and reflection wash.
 *  5. **Loudness-matched trim** per mode (see [Surround3dMode.trim]).
 *
 * ## Smoothing and bypass semantics
 *
 * [enabled], [mode], [intensity] and [centerAnchor] may be written from any
 * thread; the audio thread snapshots them once per block. The wet/dry mix
 * ramps per sample over ~80 ms toward `enabled ? intensity : 0`, and every
 * shaping coefficient (width, filter coefficients, gains, crossfeed delay)
 * glides per block with a ~60 ms time constant, so toggles, mode switches
 * and slider drags are click-free. At intensity 0 — or disabled — once the
 * ramp has settled the block is returned bit-identical and [isShaping] is
 * false, which is what lets the downstream limiter park and the sink keep
 * its bit-exact verdict. Re-enabling from settled-off first flushes the
 * delay lines, so a previous track's reflections never burst back in.
 *
 * ## Robustness
 *
 * All arithmetic is Float32; [process] allocates nothing (every buffer and
 * per-mode coefficient set is preallocated in [configure]). A NaN/Inf input
 * sample is replaced with silence and resets all filter/delay state once
 * per block, so a corrupt frame cannot poison the feedback tail; a
 * non-finite wet sample falls back to the dry sample the same way.
 */
class Surround3dProcessor {

    /** Master switch. Ramps in/out over ~80 ms; never steps. */
    @Volatile
    var enabled: Boolean = false

    /** Active voicing. Coefficient changes glide; see class notes. */
    @Volatile
    var mode: Surround3dMode = Surround3dMode.STUDIO

    /**
     * Wet amount, 0..1. 0 is bit-clean dry once settled. The existing
     * 0..1000 strength setting maps directly (`strength / 1000f`, so the
     * stored default of 800 lands on 0.8 here).
     */
    @Volatile
    var intensity: Float = DEFAULT_INTENSITY
        set(value) {
            field = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
        }

    /** Hold the centre image against the widening. Default on. */
    @Volatile
    var centerAnchor: Boolean = true

    private var sampleRate: Int = 0
    private var channelCount: Int = 0

    /**
     * True while this stage will actually shape a stereo block: switched on
     * with intensity above zero, or still ramping out after being switched
     * off. False when settled at dry, on mono, or before [configure] — the
     * chain uses this to suppress plain spatial widening (3D wins) and to
     * engage the final limiter only while peaks can actually be raised.
     * Read on the audio thread (it reflects the live mix ramp).
     */
    val isShaping: Boolean
        get() = channelCount == 2 && crossfeedLeft.isNotEmpty() &&
            (mix > 0f || (enabled && intensity > 0f))

    // ---- Live mix ramp (audio thread) ----
    private var mix: Float = 0f
    private var mixStep: Float = 0f

    // ---- Glided parameters: current values, audio thread only ----
    private var curWidth = 1f
    private var curLowSideGain = 1f
    private var curCrossfeedGain = 0f
    private var curCrossfeedDelaySamples = 0f
    private var curCrossfeedAlpha = 0f
    private var curReflectionGain = 0f
    private var curTailFeedback = 0f
    private var curTailGain = 0f
    private var curDampingAlpha = 0f
    private var curAnchor = 0f
    private var curTrim = 1f
    private var curHpB0 = 1f
    private var curHpB1 = 0f
    private var curHpB2 = 0f
    private var curHpA1 = 0f
    private var curHpA2 = 0f

    // Per-mode coefficient sets precomputed in configure(), indexed by
    // Surround3dMode.ordinal, so process() never runs trig.
    private var modeHpCoeffs = FloatArray(0) // 5 per mode: b0 b1 b2 a1 a2
    private var modeCrossfeedAlpha = FloatArray(0)
    private var modeDampingAlpha = FloatArray(0)
    private var airAlpha = 0f

    // ---- Delay lines (allocated in configure, stereo only) ----
    private var crossfeedLeft = FloatArray(0)
    private var crossfeedRight = FloatArray(0)
    private var crossfeedIndex = 0
    private var reflectionLeft = FloatArray(0)
    private var reflectionRight = FloatArray(0)
    private var reflectionIndex = 0
    private var tailLeft = FloatArray(0)
    private var tailRight = FloatArray(0)
    private var tailIndex = 0

    // Reflection tap delays in samples, set in configure(). Prime
    // milliseconds, different per ear; see process() for gains/signs.
    private var tap11 = 0f
    private var tap13 = 0f
    private var tap17 = 0f
    private var tap19 = 0f
    private var tap29 = 0f
    private var tap37 = 0f
    private var tap43 = 0f
    private var tap47 = 0f
    private var tailDelayLeft = 0f
    private var tailDelayRight = 0f

    // ---- Filter state ----
    private var hpX1 = 0f
    private var hpX2 = 0f
    private var hpY1 = 0f
    private var hpY2 = 0f
    private var midLowPass = 0f
    private var crossfeedLowPassLeft = 0f
    private var crossfeedLowPassRight = 0f
    private var reflectionLowPassLeft = 0f
    private var reflectionLowPassRight = 0f
    private var tailLowPassLeft = 0f
    private var tailLowPassRight = 0f

    /** Whether delay/filter state holds anything worth flushing. */
    private var stateDirty = false

    /**
     * Prepares buffers and coefficients for [sampleRate]/[channelCount].
     * Re-configuring with the same format is a no-op (state and mix are
     * kept, so route changes that don't change the format don't click); a
     * new format reallocates, snaps parameters to the current mode and
     * snaps the mix to its target — a fresh stream starts already in the
     * requested state instead of ramping over its first 80 ms.
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        if (sampleRate <= 0 || channelCount <= 0) {
            reset()
            return
        }
        if (sampleRate == this.sampleRate && channelCount == this.channelCount &&
            (channelCount != 2 || crossfeedLeft.isNotEmpty())
        ) {
            return
        }
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        mixStep = 1f / (sampleRate * MIX_RAMP_SECONDS)
        if (channelCount != 2) {
            // Stereo-only shaping: mono/multichannel is exact passthrough.
            crossfeedLeft = FloatArray(0)
            crossfeedRight = FloatArray(0)
            reflectionLeft = FloatArray(0)
            reflectionRight = FloatArray(0)
            tailLeft = FloatArray(0)
            tailRight = FloatArray(0)
            mix = 0f
            stateDirty = false
            return
        }
        val sr = sampleRate.toFloat()
        // Corners capped below Nyquist so low-rate streams stay stable.
        val cornerCap = sr * 0.45f
        val modes = Surround3dMode.entries
        modeHpCoeffs = FloatArray(modes.size * 5)
        modeCrossfeedAlpha = FloatArray(modes.size)
        modeDampingAlpha = FloatArray(modes.size)
        for (i in modes.indices) {
            val m = modes[i]
            writeHighPassCoeffs(modeHpCoeffs, i * 5, sr, m.sideHighPassHz.coerceAtMost(cornerCap))
            modeCrossfeedAlpha[i] = onePoleAlpha(sr, m.crossfeedLowPassHz.coerceAtMost(cornerCap))
            modeDampingAlpha[i] = onePoleAlpha(sr, m.dampingHz.coerceAtMost(cornerCap))
        }
        airAlpha = onePoleAlpha(sr, AIR_SHELF_HZ.coerceAtMost(cornerCap))

        // 0.32 ms worst-case ITD plus interpolation margin.
        val crossfeedSize = (sr * 0.00045f).toInt() + 8
        crossfeedLeft = FloatArray(crossfeedSize)
        crossfeedRight = FloatArray(crossfeedSize)
        // 47 ms longest reflection tap plus margin.
        val reflectionSize = (sr * 0.052f).toInt() + 8
        reflectionLeft = FloatArray(reflectionSize)
        reflectionRight = FloatArray(reflectionSize)
        // 29 ms longest tail comb plus margin.
        val tailSize = (sr * 0.034f).toInt() + 8
        tailLeft = FloatArray(tailSize)
        tailRight = FloatArray(tailSize)

        tap11 = sr * 0.011f
        tap13 = sr * 0.013f
        tap17 = sr * 0.017f
        tap19 = sr * 0.019f
        tap29 = sr * 0.029f
        tap37 = sr * 0.037f
        tap43 = sr * 0.043f
        tap47 = sr * 0.047f
        tailDelayLeft = sr * 0.023f
        tailDelayRight = sr * 0.029f

        clearState()
        stateDirty = false
        snapParameters()
        mix = if (enabled) intensity else 0f
    }

    /**
     * Shapes [block] in place. Allocates nothing.
     *
     * @return true if the block was modified (mix above zero at any point);
     *   false means the samples are the exact input values — settled dry,
     *   mono/multichannel, or not configured for stereo.
     */
    fun process(block: AudioBlock): Boolean {
        val frames = block.frameCount
        if (frames == 0 || block.channelCount != 2 || crossfeedLeft.isEmpty()) return false

        val targetMix = if (enabled) intensity else 0f
        if (mix == 0f && targetMix == 0f) return false // settled dry: bit-clean
        if (mix == 0f) flush() // waking up: never replay a stale tail

        glideParameters(frames)
        stateDirty = true

        val samples = block.samples
        var guardResetDone = false
        var index = 0
        var frame = 0
        while (frame < frames) {
            var left = samples[index]
            var right = samples[index + 1]
            if (!left.isFinite() || !right.isFinite()) {
                if (!guardResetDone) {
                    clearState()
                    guardResetDone = true
                }
                if (!left.isFinite()) left = 0f
                if (!right.isFinite()) right = 0f
            }

            // Per-sample mix ramp: the click-free enable/disable/intensity.
            mix = when {
                mix < targetMix -> (mix + mixStep).coerceAtMost(targetMix)
                mix > targetMix -> (mix - mixStep).coerceAtLeast(targetMix)
                else -> mix
            }

            val mid = (left + right) * 0.5f
            val side = (left - right) * 0.5f

            // 1. Widening with anchored bass: 2nd-order high-pass splits
            // the side; the low residue is pulled toward the centre.
            val sideHigh = curHpB0 * side + curHpB1 * hpX1 + curHpB2 * hpX2 -
                curHpA1 * hpY1 - curHpA2 * hpY2
            hpX2 = hpX1
            hpX1 = side
            hpY2 = hpY1
            hpY1 = sideHigh
            val sideOut = curLowSideGain * (side - sideHigh) + curWidth * sideHigh

            // 4. Center Anchor: small mid lift + gentle air shelf.
            midLowPass += airAlpha * (mid - midLowPass)
            val midOut = mid * (1f + ANCHOR_MID_LIFT * curAnchor) +
                ANCHOR_AIR_GAIN * curAnchor * (mid - midLowPass)

            // 2. Crossfeed: opposite channel, fractional ITD delay, then
            // ear-shadow low-pass.
            crossfeedLeft[crossfeedIndex] = left
            crossfeedRight[crossfeedIndex] = right
            val delayedRight = readDelayed(crossfeedRight, crossfeedIndex, curCrossfeedDelaySamples)
            val delayedLeft = readDelayed(crossfeedLeft, crossfeedIndex, curCrossfeedDelaySamples)
            crossfeedIndex++
            if (crossfeedIndex == crossfeedLeft.size) crossfeedIndex = 0
            crossfeedLowPassLeft += curCrossfeedAlpha * (delayedRight - crossfeedLowPassLeft)
            crossfeedLowPassRight += curCrossfeedAlpha * (delayedLeft - crossfeedLowPassRight)

            // 3a. Early reflections: prime taps, mixed signs, cross-fed so
            // the two ears decorrelate. Gains sum to ~1.4x reflectionGain
            // worst-case coherent, far less on real programme.
            reflectionLeft[reflectionIndex] = left
            reflectionRight[reflectionIndex] = right
            val rawReflectionLeft = curReflectionGain * (
                0.50f * readDelayed(reflectionRight, reflectionIndex, tap11) -
                    0.38f * readDelayed(reflectionLeft, reflectionIndex, tap17) +
                    0.30f * readDelayed(reflectionRight, reflectionIndex, tap29) -
                    0.22f * readDelayed(reflectionLeft, reflectionIndex, tap43)
                )
            val rawReflectionRight = curReflectionGain * (
                -0.46f * readDelayed(reflectionLeft, reflectionIndex, tap13) +
                    0.36f * readDelayed(reflectionRight, reflectionIndex, tap19) -
                    0.28f * readDelayed(reflectionLeft, reflectionIndex, tap37) +
                    0.20f * readDelayed(reflectionRight, reflectionIndex, tap47)
                )
            reflectionIndex++
            if (reflectionIndex == reflectionLeft.size) reflectionIndex = 0
            reflectionLowPassLeft += curDampingAlpha * (rawReflectionLeft - reflectionLowPassLeft)
            reflectionLowPassRight += curDampingAlpha * (rawReflectionRight - reflectionLowPassRight)
            reflectionLowPassLeft = flushDenormal(reflectionLowPassLeft)
            reflectionLowPassRight = flushDenormal(reflectionLowPassRight)

            // 3b. Diffuse tail: cross-coupled feedback combs with damping
            // in the loop. |feedback| < 1 and the low-pass only attenuates,
            // so the loop is bounded for any input.
            val combLeft = readDelayed(tailLeft, tailIndex, tailDelayLeft)
            val combRight = readDelayed(tailRight, tailIndex, tailDelayRight)
            tailLowPassLeft += curDampingAlpha * (combLeft - tailLowPassLeft)
            tailLowPassRight += curDampingAlpha * (combRight - tailLowPassRight)
            tailLowPassLeft = flushDenormal(tailLowPassLeft)
            tailLowPassRight = flushDenormal(tailLowPassRight)
            tailLeft[tailIndex] = reflectionLowPassLeft + curTailFeedback * tailLowPassRight
            tailRight[tailIndex] = reflectionLowPassRight + curTailFeedback * tailLowPassLeft
            tailIndex++
            if (tailIndex == tailLeft.size) tailIndex = 0

            // 5. Sum and loudness-matched trim.
            var wetLeft = (midOut + sideOut +
                curCrossfeedGain * crossfeedLowPassLeft +
                reflectionLowPassLeft +
                curTailGain * tailLowPassLeft) * curTrim
            var wetRight = (midOut - sideOut +
                curCrossfeedGain * crossfeedLowPassRight +
                reflectionLowPassRight +
                curTailGain * tailLowPassRight) * curTrim
            if (!wetLeft.isFinite() || !wetRight.isFinite()) {
                if (!guardResetDone) {
                    clearState()
                    guardResetDone = true
                }
                wetLeft = left
                wetRight = right
            }

            samples[index] = left + mix * (wetLeft - left)
            samples[index + 1] = right + mix * (wetRight - right)
            index += 2
            frame++
        }
        return true
    }

    /**
     * Clears delay lines and filter state (seek, stream boundary, bypass
     * parking) while keeping the mix and parameters, so shaping resumes
     * smoothly with an empty room. No-op when state is already clean, which
     * makes it cheap enough to call every block on a bypass path.
     */
    fun flush() {
        if (!stateDirty) return
        clearState()
        stateDirty = false
    }

    /** Releases buffers and returns to unconfigured; user settings are kept. */
    fun reset() {
        sampleRate = 0
        channelCount = 0
        mix = 0f
        crossfeedLeft = FloatArray(0)
        crossfeedRight = FloatArray(0)
        reflectionLeft = FloatArray(0)
        reflectionRight = FloatArray(0)
        tailLeft = FloatArray(0)
        tailRight = FloatArray(0)
        modeHpCoeffs = FloatArray(0)
        modeCrossfeedAlpha = FloatArray(0)
        modeDampingAlpha = FloatArray(0)
        clearState()
        stateDirty = false
    }

    private fun clearState() {
        crossfeedLeft.fill(0f)
        crossfeedRight.fill(0f)
        reflectionLeft.fill(0f)
        reflectionRight.fill(0f)
        tailLeft.fill(0f)
        tailRight.fill(0f)
        crossfeedIndex = 0
        reflectionIndex = 0
        tailIndex = 0
        hpX1 = 0f
        hpX2 = 0f
        hpY1 = 0f
        hpY2 = 0f
        midLowPass = 0f
        crossfeedLowPassLeft = 0f
        crossfeedLowPassRight = 0f
        reflectionLowPassLeft = 0f
        reflectionLowPassRight = 0f
        tailLowPassLeft = 0f
        tailLowPassRight = 0f
        // stateDirty is the caller's to manage: the NaN guard clears state
        // mid-block and then keeps writing into it, so it must stay dirty.
    }

    /** Snaps glided parameters to the current mode (fresh configure only). */
    private fun snapParameters() {
        val m = mode
        curWidth = m.width
        curLowSideGain = m.lowSideGain
        curCrossfeedGain = m.crossfeedGain
        curCrossfeedDelaySamples = m.crossfeedDelayMs * sampleRate / 1_000f
        curCrossfeedAlpha = modeCrossfeedAlpha[m.ordinal]
        curReflectionGain = m.reflectionGain
        curTailFeedback = m.tailFeedback
        curTailGain = m.tailGain
        curDampingAlpha = modeDampingAlpha[m.ordinal]
        curAnchor = if (centerAnchor) m.centerAnchorStrength else 0f
        curTrim = m.trim
        val base = m.ordinal * 5
        curHpB0 = modeHpCoeffs[base]
        curHpB1 = modeHpCoeffs[base + 1]
        curHpB2 = modeHpCoeffs[base + 2]
        curHpA1 = modeHpCoeffs[base + 3]
        curHpA2 = modeHpCoeffs[base + 4]
    }

    /**
     * Per-block exponential glide of every shaping coefficient toward the
     * current mode/anchor targets (~60 ms time constant). Interpolating
     * biquad coefficients between two stable high-passes at this rate is
     * stable in practice and far smoother than stepping the corner.
     */
    private fun glideParameters(frames: Int) {
        val m = mode
        val g = 1f - exp(-frames / (sampleRate * PARAM_GLIDE_SECONDS))
        curWidth += g * (m.width - curWidth)
        curLowSideGain += g * (m.lowSideGain - curLowSideGain)
        curCrossfeedGain += g * (m.crossfeedGain - curCrossfeedGain)
        curCrossfeedDelaySamples +=
            g * (m.crossfeedDelayMs * sampleRate / 1_000f - curCrossfeedDelaySamples)
        curCrossfeedAlpha += g * (modeCrossfeedAlpha[m.ordinal] - curCrossfeedAlpha)
        curReflectionGain += g * (m.reflectionGain - curReflectionGain)
        curTailFeedback += g * (m.tailFeedback - curTailFeedback)
        curTailGain += g * (m.tailGain - curTailGain)
        curDampingAlpha += g * (modeDampingAlpha[m.ordinal] - curDampingAlpha)
        val anchorTarget = if (centerAnchor) m.centerAnchorStrength else 0f
        curAnchor += g * (anchorTarget - curAnchor)
        curTrim += g * (m.trim - curTrim)
        val base = m.ordinal * 5
        curHpB0 += g * (modeHpCoeffs[base] - curHpB0)
        curHpB1 += g * (modeHpCoeffs[base + 1] - curHpB1)
        curHpB2 += g * (modeHpCoeffs[base + 2] - curHpB2)
        curHpA1 += g * (modeHpCoeffs[base + 3] - curHpA1)
        curHpA2 += g * (modeHpCoeffs[base + 4] - curHpA2)
    }

    /** Fractional-delay read with linear interpolation; allocates nothing. */
    private fun readDelayed(buffer: FloatArray, writeIndex: Int, delaySamples: Float): Float {
        val size = buffer.size
        val position = writeIndex - delaySamples
        val base = floor(position)
        val fraction = position - base
        var i0 = base.toInt() % size
        if (i0 < 0) i0 += size
        var i1 = i0 + 1
        if (i1 == size) i1 = 0
        return buffer[i0] * (1f - fraction) + buffer[i1] * fraction
    }

    private fun flushDenormal(value: Float): Float =
        if (abs(value) < 1e-18f) 0f else value

    companion object {
        /** Matches the stored strength default of 800/1000. */
        const val DEFAULT_INTENSITY: Float = 0.8f

        private const val MIX_RAMP_SECONDS = 0.08f
        private const val PARAM_GLIDE_SECONDS = 0.06f
        private const val AIR_SHELF_HZ = 6_000f

        /** Mid lift at full anchor strength: +18% (~+1.4 dB before trim). */
        private const val ANCHOR_MID_LIFT = 0.18f

        /** Air-shelf amount at full anchor strength, above ~6 kHz. */
        private const val ANCHOR_AIR_GAIN = 0.22f

        private const val PI_F = 3.1415927f

        /** One-pole low-pass coefficient for [cornerHz] at [sampleRate]. */
        private fun onePoleAlpha(sampleRate: Float, cornerHz: Float): Float =
            1f - exp(-2f * PI_F * cornerHz / sampleRate)

        /** RBJ high-pass (Q = 1/sqrt(2)) written into [out] at [offset]. */
        private fun writeHighPassCoeffs(
            out: FloatArray,
            offset: Int,
            sampleRate: Float,
            cornerHz: Float,
        ) {
            val omega = 2f * PI_F * cornerHz / sampleRate
            val alpha = sin(omega) / (2f * 0.7071068f)
            val cosOmega = cos(omega)
            val a0 = 1f + alpha
            out[offset] = (1f + cosOmega) * 0.5f / a0
            out[offset + 1] = -(1f + cosOmega) / a0
            out[offset + 2] = (1f + cosOmega) * 0.5f / a0
            out[offset + 3] = -2f * cosOmega / a0
            out[offset + 4] = (1f - alpha) / a0
        }
    }
}
