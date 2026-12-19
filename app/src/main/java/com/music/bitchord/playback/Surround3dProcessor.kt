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
 * @param moveExcursion LFO pan excursion for the moving modes
 *   ([ORBIT_8D], [WAVE_DRIFT], [TWIN_WAVE]), 0..1; 0 marks a static
 *   voicing. The image component above [sideHighPassHz] is panned with an
 *   equal-power law by `moveExcursion * sin(phase)`; bass below the corner
 *   never moves.
 * @param itdModMs Peak per-ear crossfeed-delay modulation in moving modes.
 *   The ear the image moves toward gets its crossfeed earlier, the far ear
 *   later, always clamped to the real-head 0.18-0.32 ms range.
 * @param shadowHz Rear-shadow low-pass corner for the panned image when it
 *   swings behind the listener (Orbit) or drifts far (Wave Drift);
 *   0 = no shadow. The anchored bass is never shadowed.
 * @param haloAmount How much the reflection/tail level blooms (multiplier
 *   `1 + haloAmount * rearOrFarAmount`) as the image goes behind/far, so
 *   the room halo diffuses where the direct image dulls.
 * @param widthModAmount Fractional width breathing over the LFO cycle
 *   (front/near wider, rear/far narrower; Twin Wave's micro-width).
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
    val moveExcursion: Float = 0f,
    val itdModMs: Float = 0f,
    val shadowHz: Float = 0f,
    val haloAmount: Float = 0f,
    val widthModAmount: Float = 0f,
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

    /**
     * 8D Orbit: the image above the 120 Hz bass anchor circles the head —
     * equal-power pan by sin(phase), rear shadow low-pass and a blooming
     * reflection halo on the behind half (cos(phase) < 0), per-ear ITD
     * swinging the full 0.18-0.32 ms. Bass stays centred throughout.
     */
    ORBIT_8D(
        width = 1.25f, sideHighPassHz = 120f, lowSideGain = 0.40f,
        crossfeedGain = 0.16f, crossfeedDelayMs = 0.25f, crossfeedLowPassHz = 950f,
        reflectionGain = 0.12f, tailFeedback = 0.42f, tailGain = 0.07f,
        dampingHz = 4_200f, centerAnchorStrength = 0.75f, trim = 0.80f,
        moveExcursion = 0.85f, itdModMs = 0.07f, shadowHz = 2_400f,
        haloAmount = 0.90f, widthModAmount = 0.10f,
    ),

    /**
     * Wave Drift: a gentler figure-8 (pan by sin(phase), depth by
     * sin(phase)cos(phase), so near/far breathes twice per cycle) —
     * far half is narrower, duller and wetter, near half wider and
     * brighter. Bass anchored at 110 Hz.
     */
    WAVE_DRIFT(
        width = 1.35f, sideHighPassHz = 110f, lowSideGain = 0.42f,
        crossfeedGain = 0.15f, crossfeedDelayMs = 0.24f, crossfeedLowPassHz = 950f,
        reflectionGain = 0.14f, tailFeedback = 0.48f, tailGain = 0.08f,
        dampingHz = 4_000f, centerAnchorStrength = 0.65f, trim = 0.80f,
        moveExcursion = 0.55f, itdModMs = 0.05f, shadowHz = 3_200f,
        haloAmount = 0.60f, widthModAmount = 0.28f,
    ),

    /**
     * Twin Wave: split movement — bass below 120 Hz locked centre, mids
     * (120 Hz-3.5 kHz) sway one way while highs above 3.5 kHz sway the
     * opposite way with a wider excursion, plus micro-width breathing.
     * The split is a one-pole subtractive crossover blended in only for
     * this mode: a Linkwitz-Riley split was simulated and rejected, its
     * allpass dispersion raises the crest factor of bounded programme
     * (full-scale noise peaks 1.4 -> 2.4) for no audible gain here.
     */
    TWIN_WAVE(
        width = 1.30f, sideHighPassHz = 120f, lowSideGain = 0.40f,
        crossfeedGain = 0.14f, crossfeedDelayMs = 0.23f, crossfeedLowPassHz = 1_000f,
        reflectionGain = 0.09f, tailFeedback = 0.35f, tailGain = 0.05f,
        dampingHz = 4_600f, centerAnchorStrength = 0.80f, trim = 0.80f,
        moveExcursion = 0.62f, itdModMs = 0.04f, shadowHz = 0f,
        haloAmount = 0.25f, widthModAmount = 0.16f,
    );

    /** True for the LFO-driven modes; false for the static voicings. */
    val isMoving: Boolean
        get() = moveExcursion > 0f
}

/**
 * Shared LFO phase registry that keeps the two per-player
 * [Surround3dProcessor] instances in lock-step across a crossfade.
 *
 * Each processor advances its own phase by `frames / (sampleRate *
 * speedSeconds)` cycles per shaped block — deterministic, sample-rate
 * independent, and identical for both players while they run together —
 * and publishes the result here once per block. A processor that starts
 * shaping after an idle gap (the incoming side of a crossfade, a wake
 * from settled dry, a resume) adopts the other processor's last published
 * phase before its first block, so the two images orbit together instead
 * of cancelling; from there both advance at the same rate and stay
 * locked with no further coordination. Nobody advances a shared counter,
 * so simultaneous processing can never double the LFO speed, and the
 * service needs no per-block hook: the only wiring is setting the same
 * [Surround3dProcessor.mode]/[Surround3dProcessor.speedSeconds] on both
 * instances (which settings application already does for every property).
 * [Surround3dProcessor.syncPhaseFromShared] is available if the service
 * ever wants to force adoption at a known crossfade start.
 */
object Surround3dPhase {

    @Volatile
    private var publishedCycles: Double = 0.0

    @Volatile
    private var publisher: Surround3dProcessor? = null

    /** Forgets the published phase; the next processor to shape keeps its own. */
    fun reset() {
        publisher = null
        publishedCycles = 0.0
    }

    internal fun publish(owner: Surround3dProcessor, cycles: Double) {
        // Cycles first, then the owner flag: a reader that sees the new
        // owner also sees cycles at least this new; worst case it adopts
        // a phase one block stale, which is inaudible at LFO rates.
        publishedCycles = cycles
        publisher = owner
    }

    /** Last phase published by a processor other than [owner], or null. */
    internal fun latestFromOther(owner: Surround3dProcessor): Double? =
        if (publisher !== owner && publisher != null) publishedCycles else null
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
 * The moving modes ([Surround3dMode.ORBIT_8D], [Surround3dMode.WAVE_DRIFT],
 * [Surround3dMode.TWIN_WAVE]) reuse the same room and add an LFO stage:
 * the mid is split at the mode's bass-anchor corner (110-130 Hz) with the
 * same high-pass that splits the side, and only the above-corner image
 * (mid-high plus widened side-high) is panned with an equal-power law,
 * shadowed, and width/reflection-modulated; the below-corner mid and the
 * attenuated low side residue stay centred, so bass never orbits. Twin
 * Wave additionally splits the image at 3.5 kHz and pans the high band
 * against the mids. LFO control values are computed at block boundaries
 * and linearly interpolated per sample (the LFO runs at 1/6-1/20 Hz, so
 * this is smooth and keeps trig out of the sample loop), and the whole
 * moving stage fades in/out through a glided 0..1 amount, so switching
 * between static and moving modes — or between moving shapes, whose
 * weights crossfade — never steps a gain. With Center Anchor on, a
 * centre-energy envelope softens the pan excursion while vocals/dialogue
 * are loud, on top of the anchor's mid lift. Moving-mode trims keep
 * full-cycle RMS within ~0.2 dB of dry and full-scale-noise peaks under
 * ~1.55 in simulation at 44.1/48/96 kHz.
 *
 * ## Smoothing and bypass semantics
 *
 * [enabled], [mode], [intensity], [centerAnchor] and [speedSeconds] may be
 * written from any thread; the audio thread snapshots them once per block.
 * The LFO phase advances on every shaped block whatever the mode, so
 * entering a moving mode joins the shared orbit in progress (see
 * [Surround3dPhase]) instead of restarting at a fixed angle, and changing
 * [speedSeconds] only changes the advance rate — the phase itself never
 * jumps. The wet/dry mix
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

    /**
     * Moving-mode LFO period in seconds, coerced to
     * [MIN_SPEED_SECONDS]..[MAX_SPEED_SECONDS] (NaN falls back to
     * [DEFAULT_SPEED_SECONDS]). Set the same value on both per-player
     * instances; the phase is shared through [Surround3dPhase] and a
     * change takes effect as a rate change, never a phase jump.
     */
    @Volatile
    var speedSeconds: Float = DEFAULT_SPEED_SECONDS
        set(value) {
            field = if (value.isNaN()) DEFAULT_SPEED_SECONDS
            else value.coerceIn(MIN_SPEED_SECONDS, MAX_SPEED_SECONDS)
        }

    /**
     * Current LFO phase in cycles, 0..1, advanced on the audio thread and
     * published to [Surround3dPhase] per shaped block. Read-only; exposed
     * for diagnostics/tests.
     */
    @Volatile
    var phaseCycles: Double = 0.0
        private set

    /**
     * Adopts the phase last published by the other per-player processor,
     * if any, so this instance joins its orbit. Called automatically when
     * shaping starts after an idle gap or a wake from settled dry; the
     * service may also call it on the incoming processor at a crossfade
     * start for belt-and-braces. Safe from any thread, but only
     * meaningful while this processor is not mid-block.
     *
     * @return true if a phase was adopted.
     */
    fun syncPhaseFromShared(): Boolean {
        val shared = Surround3dPhase.latestFromOther(this) ?: return false
        phaseCycles = shared
        return true
    }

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

    // ---- Glided moving-mode parameters (audio thread) ----
    // curMove fades the whole LFO stage in/out; the three shape weights
    // crossfade Orbit/Wave/Twin so moving-to-moving switches glide too.
    private var curMove = 0f
    private var curOrbitWeight = 0f
    private var curWaveWeight = 0f
    private var curTwinWeight = 0f
    private var curExcursion = 0f
    private var curItdModSamples = 0f
    private var curShadowAlphaMin = 1f
    private var curHalo = 0f
    private var curWidthMod = 0f

    // LFO control values at block start/end, lerped per sample. Layout:
    // 0 gainL, 1 gainR, 2 highGainL, 3 highGainR, 4 widthScale,
    // 5 reflectionScale, 6 shadowAlpha, 7 delayLeftSamples, 8 delayRightSamples.
    private val lfoStart = FloatArray(9)
    private val lfoEnd = FloatArray(9)

    /** nanoTime of the last shaped block; 0 = never. Gap = crossfade join. */
    private var lastShapedBlockNanos = 0L

    // Per-mode coefficient sets precomputed in configure(), indexed by
    // Surround3dMode.ordinal, so process() never runs trig per sample.
    private var modeHpCoeffs = FloatArray(0) // 5 per mode: b0 b1 b2 a1 a2
    private var modeCrossfeedAlpha = FloatArray(0)
    private var modeDampingAlpha = FloatArray(0)
    private var modeShadowAlpha = FloatArray(0)
    private var airAlpha = 0f
    private var twinAlpha = 0f
    private var envAttackAlpha = 0f
    private var envReleaseAlpha = 0f
    private var minItdSamples = 0f
    private var maxItdSamples = 0f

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
    // Mid split at the same bass-anchor corner (moving modes pan only the
    // high part). Runs in every mode so a mode switch never bursts.
    private var midHpX1 = 0f
    private var midHpX2 = 0f
    private var midHpY1 = 0f
    private var midHpY2 = 0f
    /** Twin Wave 3.5 kHz one-pole split state (mid band; highs subtract). */
    private var twinLowPass = 0f
    /** Rear-shadow low-pass state for the panned image, per ear. */
    private var shadowLeft = 0f
    private var shadowRight = 0f
    /** Centre-energy envelope for anchor excursion softening. */
    private var centerEnv = 0f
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
        modeShadowAlpha = FloatArray(modes.size)
        for (i in modes.indices) {
            val m = modes[i]
            writeHighPassCoeffs(modeHpCoeffs, i * 5, sr, m.sideHighPassHz.coerceAtMost(cornerCap))
            modeCrossfeedAlpha[i] = onePoleAlpha(sr, m.crossfeedLowPassHz.coerceAtMost(cornerCap))
            modeDampingAlpha[i] = onePoleAlpha(sr, m.dampingHz.coerceAtMost(cornerCap))
            // 1f = shadow fully open (static modes and Twin Wave).
            modeShadowAlpha[i] =
                if (m.shadowHz > 0f) onePoleAlpha(sr, m.shadowHz.coerceAtMost(cornerCap)) else 1f
        }
        airAlpha = onePoleAlpha(sr, AIR_SHELF_HZ.coerceAtMost(cornerCap))
        twinAlpha = onePoleAlpha(sr, TWIN_CROSSOVER_HZ.coerceAtMost(cornerCap))
        envAttackAlpha = 1f - exp(-1f / (sr * ENV_ATTACK_SECONDS))
        envReleaseAlpha = 1f - exp(-1f / (sr * ENV_RELEASE_SECONDS))
        minItdSamples = MIN_ITD_MS * sr / 1_000f
        maxItdSamples = MAX_ITD_MS * sr / 1_000f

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
        if (mix == 0f) {
            flush() // waking up: never replay a stale tail
            syncPhaseFromShared() // joining: adopt the other player's orbit
        }

        // Crossfade join: shaping again after an idle gap means this is
        // the incoming player (or a resume). Adopt the other processor's
        // published phase; if we published last ourselves (solo resume)
        // syncPhaseFromShared is a no-op and the orbit continues unbroken.
        val nowNanos = System.nanoTime()
        if (lastShapedBlockNanos == 0L ||
            nowNanos - lastShapedBlockNanos > PHASE_GAP_NANOS
        ) {
            syncPhaseFromShared()
        }
        lastShapedBlockNanos = nowNanos

        glideParameters(frames)
        stateDirty = true

        // LFO phase for this block: advance by audio time, publish the
        // end-of-block phase for the other player to adopt if it joins.
        // Runs in static modes too, keeping the shared orbit continuous.
        val phaseStart = phaseCycles
        val phaseAdvance = frames / (sampleRate * speedSeconds.toDouble())
        var phaseEnd = phaseStart + phaseAdvance
        if (phaseEnd >= 1.0) phaseEnd -= phaseEnd.toLong().toDouble()
        phaseCycles = phaseEnd
        Surround3dPhase.publish(this, phaseEnd)

        val moving = curMove > 0f
        if (moving) {
            writeLfoParams(phaseStart, lfoStart)
            writeLfoParams(phaseStart + phaseAdvance, lfoEnd)
        }
        val invFrames = 1f / frames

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

            // Moving-mode controls, linearly interpolated across the block
            // between the LFO values at its boundaries. Defaults are the
            // static identity, so the static path below is bit-identical
            // to the pre-moving-modes arithmetic.
            var gainLeft = 1f
            var gainRight = 1f
            var highGainLeft = 1f
            var highGainRight = 1f
            var widthScale = 1f
            var reflectionScale = 1f
            var shadowAlpha = 1f
            var delayLeftSamples = curCrossfeedDelaySamples
            var delayRightSamples = curCrossfeedDelaySamples
            if (moving) {
                val t = frame * invFrames
                gainLeft = lfoStart[0] + (lfoEnd[0] - lfoStart[0]) * t
                gainRight = lfoStart[1] + (lfoEnd[1] - lfoStart[1]) * t
                highGainLeft = lfoStart[2] + (lfoEnd[2] - lfoStart[2]) * t
                highGainRight = lfoStart[3] + (lfoEnd[3] - lfoStart[3]) * t
                widthScale = lfoStart[4] + (lfoEnd[4] - lfoStart[4]) * t
                reflectionScale = lfoStart[5] + (lfoEnd[5] - lfoStart[5]) * t
                shadowAlpha = lfoStart[6] + (lfoEnd[6] - lfoStart[6]) * t
                delayLeftSamples = lfoStart[7] + (lfoEnd[7] - lfoStart[7]) * t
                delayRightSamples = lfoStart[8] + (lfoEnd[8] - lfoStart[8]) * t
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
            val lowSideResidue = curLowSideGain * (side - sideHigh)
            val sideOut = lowSideResidue + curWidth * sideHigh

            // 4. Center Anchor: small mid lift + gentle air shelf.
            midLowPass += airAlpha * (mid - midLowPass)
            val midOut = mid * (1f + ANCHOR_MID_LIFT * curAnchor) +
                ANCHOR_AIR_GAIN * curAnchor * (mid - midLowPass)

            // Moving-mode splits, run in every mode so their state is
            // always warm: mid above/below the bass-anchor corner (only
            // the high part may move), Twin Wave's 3.5 kHz band split of
            // that high part, and the centre-energy envelope the anchor
            // uses to soften excursion under loud vocals/dialogue.
            val midHigh = curHpB0 * midOut + curHpB1 * midHpX1 + curHpB2 * midHpX2 -
                curHpA1 * midHpY1 - curHpA2 * midHpY2
            midHpX2 = midHpX1
            midHpX1 = midOut
            midHpY2 = midHpY1
            midHpY1 = midHigh
            val midLow = midOut - midHigh
            twinLowPass += twinAlpha * (midHigh - twinLowPass)
            val midBand = twinLowPass
            val highBand = midHigh - midBand
            val centerLevel = abs(midHigh)
            centerEnv += (if (centerLevel > centerEnv) envAttackAlpha else envReleaseAlpha) *
                (centerLevel - centerEnv)
            if (!centerEnv.isFinite()) centerEnv = 0f

            // 2. Crossfeed: opposite channel, fractional ITD delay (per
            // ear in moving modes), then ear-shadow low-pass.
            crossfeedLeft[crossfeedIndex] = left
            crossfeedRight[crossfeedIndex] = right
            val delayedRight = readDelayed(crossfeedRight, crossfeedIndex, delayLeftSamples)
            val delayedLeft = readDelayed(crossfeedLeft, crossfeedIndex, delayRightSamples)
            crossfeedIndex++
            if (crossfeedIndex == crossfeedLeft.size) crossfeedIndex = 0
            crossfeedLowPassLeft += curCrossfeedAlpha * (delayedRight - crossfeedLowPassLeft)
            crossfeedLowPassRight += curCrossfeedAlpha * (delayedLeft - crossfeedLowPassRight)

            // 3a. Early reflections: prime taps, mixed signs, cross-fed so
            // the two ears decorrelate. Gains sum to ~1.4x reflectionGain
            // worst-case coherent, far less on real programme.
            reflectionLeft[reflectionIndex] = left
            reflectionRight[reflectionIndex] = right
            val rawReflectionLeft = curReflectionGain * reflectionScale * (
                0.50f * readDelayed(reflectionRight, reflectionIndex, tap11) -
                    0.38f * readDelayed(reflectionLeft, reflectionIndex, tap17) +
                    0.30f * readDelayed(reflectionRight, reflectionIndex, tap29) -
                    0.22f * readDelayed(reflectionLeft, reflectionIndex, tap43)
                )
            val rawReflectionRight = curReflectionGain * reflectionScale * (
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

            // 5. Sum and loudness-matched trim. Static modes take the
            // original path exactly; moving modes pan/shadow only the
            // above-anchor image and add the centred bass back untouched.
            var wetLeft: Float
            var wetRight: Float
            if (!moving) {
                // Keep the shadow state tracking the image so entering a
                // moving mode never steps it.
                shadowLeft = midHigh + curWidth * sideHigh
                shadowRight = midHigh - curWidth * sideHigh
                wetLeft = (midOut + sideOut +
                    curCrossfeedGain * crossfeedLowPassLeft +
                    reflectionLowPassLeft +
                    curTailGain * tailLowPassLeft) * curTrim
                wetRight = (midOut - sideOut +
                    curCrossfeedGain * crossfeedLowPassRight +
                    reflectionLowPassRight +
                    curTailGain * tailLowPassRight) * curTrim
            } else {
                // Center Anchor softening: loud centre energy pulls the
                // pan gains toward unity, holding vocals/dialogue steadier
                // than the room around them. curAnchor is already 0 when
                // the anchor is switched off.
                val soften = 1f - ANCHOR_SOFTEN * curAnchor *
                    centerEnv / (centerEnv + ANCHOR_ENV_KNEE)
                val gL = 1f + (gainLeft - 1f) * soften
                val gR = 1f + (gainRight - 1f) * soften
                val hL = 1f + (highGainLeft - 1f) * soften
                val hR = 1f + (highGainRight - 1f) * soften
                // Twin split blended in by its shape weight; at weight 0
                // (Orbit/Wave) the image is the unsplit mid-high exactly,
                // at weight 1 mids and highs pan against each other.
                val splitMid = (1f - curTwinWeight) * midHigh + curTwinWeight * midBand
                val splitHigh = curTwinWeight * highBand
                val widenedSide = widthScale * curWidth * sideHigh
                val imageLeft = gL * splitMid + hL * splitHigh + widenedSide
                val imageRight = gR * splitMid + hR * splitHigh - widenedSide
                // Rear shadow: one-pole dulls the image behind/far; alpha
                // 1 (front/near) is exact passthrough with state tracking.
                shadowLeft += shadowAlpha * (imageLeft - shadowLeft)
                shadowRight += shadowAlpha * (imageRight - shadowRight)
                wetLeft = (midLow + lowSideResidue + shadowLeft +
                    curCrossfeedGain * crossfeedLowPassLeft +
                    reflectionLowPassLeft +
                    curTailGain * reflectionScale * tailLowPassLeft) * curTrim
                wetRight = (midLow - lowSideResidue + shadowRight +
                    curCrossfeedGain * crossfeedLowPassRight +
                    reflectionLowPassRight +
                    curTailGain * reflectionScale * tailLowPassRight) * curTrim
            }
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
        modeShadowAlpha = FloatArray(0)
        lastShapedBlockNanos = 0L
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
        midHpX1 = 0f
        midHpX2 = 0f
        midHpY1 = 0f
        midHpY2 = 0f
        twinLowPass = 0f
        shadowLeft = 0f
        shadowRight = 0f
        centerEnv = 0f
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
        curMove = if (m.isMoving) 1f else 0f
        curOrbitWeight = if (m == Surround3dMode.ORBIT_8D) 1f else 0f
        curWaveWeight = if (m == Surround3dMode.WAVE_DRIFT) 1f else 0f
        curTwinWeight = if (m == Surround3dMode.TWIN_WAVE) 1f else 0f
        curExcursion = m.moveExcursion
        curItdModSamples = m.itdModMs * sampleRate / 1_000f
        curShadowAlphaMin = modeShadowAlpha[m.ordinal]
        curHalo = m.haloAmount
        curWidthMod = m.widthModAmount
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
        curMove = glideSnap(curMove, if (m.isMoving) 1f else 0f, g)
        curOrbitWeight = glideSnap(curOrbitWeight, if (m == Surround3dMode.ORBIT_8D) 1f else 0f, g)
        curWaveWeight = glideSnap(curWaveWeight, if (m == Surround3dMode.WAVE_DRIFT) 1f else 0f, g)
        curTwinWeight = glideSnap(curTwinWeight, if (m == Surround3dMode.TWIN_WAVE) 1f else 0f, g)
        curExcursion += g * (m.moveExcursion - curExcursion)
        curItdModSamples += g * (m.itdModMs * sampleRate / 1_000f - curItdModSamples)
        curShadowAlphaMin += g * (modeShadowAlpha[m.ordinal] - curShadowAlphaMin)
        curHalo += g * (m.haloAmount - curHalo)
        curWidthMod += g * (m.widthModAmount - curWidthMod)
    }

    /**
     * Exponential glide that snaps the last fraction to the target, so
     * curMove reaching exactly 0 restores the bit-identical static path
     * (and exact shape weights keep the Twin split fully in or out).
     */
    private fun glideSnap(current: Float, target: Float, g: Float): Float {
        val next = current + g * (target - current)
        return if (abs(target - next) < 0.001f) target else next
    }

    /**
     * LFO control values at [phase] cycles, written into [out] (layout at
     * [lfoStart]). Called twice per shaped block in moving modes; the
     * sample loop interpolates between the two. Shape weights blend the
     * three moving voicings and curMove fades the whole stage, so every
     * value here is already the effective one — gains/scales blend toward
     * unity, the shadow toward fully open, delays toward the static ITD.
     */
    private fun writeLfoParams(phase: Double, out: FloatArray) {
        val theta = (phase * TWO_PI).toFloat()
        val s = sin(theta)
        val c = cos(theta)
        // Orbit: pan sin, rear max(0,-cos). Wave: pan sin, figure-8 depth
        // sin*cos (near/far twice per cycle). Twin: mids pan sin, highs
        // pan against them with a wider excursion.
        val pan = curExcursion * s
        val rear = if (c < 0f) -c else 0f
        val far = 0.5f - s * c // 0 near .. 1 far
        val shadowAmount = curOrbitWeight * rear + curWaveWeight * 0.8f * far
        val reflectionScale = 1f + curHalo * (
            curOrbitWeight * rear +
                curWaveWeight * far +
                curTwinWeight * 0.5f * (1f - c)
            )
        val widthScale = 1f + curWidthMod * (
            curOrbitWeight * c -
                curWaveWeight * (2f * far - 1f) +
                curTwinWeight * c
            )
        val highExcursion = (curExcursion * HIGH_EXCURSION_BOOST)
            .coerceAtMost(HIGH_EXCURSION_MAX)
        val highPan = curTwinWeight * (-highExcursion * s) + (1f - curTwinWeight) * pan

        // Equal-power pan gains, normalised to unity at centre:
        // gL = sqrt(2) cos((pan+1)pi/4), gR = sqrt(2) sin((pan+1)pi/4),
        // so mean-square gain over a cycle is 1 and loudness holds.
        val angle = (pan + 1f) * QUARTER_PI
        val highAngle = (highPan + 1f) * QUARTER_PI
        out[0] = 1f + (SQRT2 * cos(angle) - 1f) * curMove
        out[1] = 1f + (SQRT2 * sin(angle) - 1f) * curMove
        out[2] = 1f + (SQRT2 * cos(highAngle) - 1f) * curMove
        out[3] = 1f + (SQRT2 * sin(highAngle) - 1f) * curMove
        out[4] = 1f + (widthScale - 1f) * curMove
        out[5] = 1f + (reflectionScale - 1f) * curMove
        out[6] = 1f - shadowAmount * curMove * (1f - curShadowAlphaMin)
        // Per-ear ITD: image right (s > 0) delays the left ear's
        // crossfeed more, always inside the real-head range.
        val itdMod = curItdModSamples * curMove * s
        out[7] = (curCrossfeedDelaySamples + itdMod).coerceIn(minItdSamples, maxItdSamples)
        out[8] = (curCrossfeedDelaySamples - itdMod).coerceIn(minItdSamples, maxItdSamples)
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

        /** Moving-mode LFO period bounds and default, seconds per cycle. */
        const val MIN_SPEED_SECONDS: Float = 6f
        const val MAX_SPEED_SECONDS: Float = 20f
        const val DEFAULT_SPEED_SECONDS: Float = 12f

        private const val MIX_RAMP_SECONDS = 0.08f
        private const val PARAM_GLIDE_SECONDS = 0.06f
        private const val AIR_SHELF_HZ = 6_000f

        /** Twin Wave mid/high split corner. */
        private const val TWIN_CROSSOVER_HZ = 3_500f

        /** Real-head ITD range the modulated crossfeed delay clamps to. */
        private const val MIN_ITD_MS = 0.18f
        private const val MAX_ITD_MS = 0.32f

        /**
         * Idle gap after which a shaping processor adopts the other
         * player's phase. Far above any audio block period (10-90 ms),
         * far below a crossfade, so continuous playback never re-adopts.
         */
        private const val PHASE_GAP_NANOS = 250_000_000L

        /** Centre-energy envelope time constants for anchor softening. */
        private const val ENV_ATTACK_SECONDS = 0.005f
        private const val ENV_RELEASE_SECONDS = 0.180f

        /** Excursion softening at full anchor and loud centre energy. */
        private const val ANCHOR_SOFTEN = 0.55f

        /** Centre level at which softening reaches half its maximum. */
        private const val ANCHOR_ENV_KNEE = 0.16f

        /** Twin highs sway wider than mids, capped below hard pan. */
        private const val HIGH_EXCURSION_BOOST = 1.35f
        private const val HIGH_EXCURSION_MAX = 0.9f

        /** Mid lift at full anchor strength: +18% (~+1.4 dB before trim). */
        private const val ANCHOR_MID_LIFT = 0.18f

        /** Air-shelf amount at full anchor strength, above ~6 kHz. */
        private const val ANCHOR_AIR_GAIN = 0.22f

        private const val PI_F = 3.1415927f
        private const val TWO_PI = 6.283185307179586
        private const val QUARTER_PI = 0.7853982f
        private const val SQRT2 = 1.4142135f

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
