package com.music.bitchord.playback

import com.music.bitchord.playback.audio.AudioBlock
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/**
 * Loudness normalization, the crossfade blend trim, and the chain's single
 * final peak limiter — in that order, inside one player's own DSP chain,
 * after every shaping stage (Spatial -> EQ -> Transition/Echo -> Clarity).
 *
 * ## Why per player, not a session effect
 *
 * This used to be a single platform `LoudnessEnhancer` on the audio session
 * both players share. One effect means one gain, so at every crossfade the
 * outgoing track was re-levelled to the *incoming* track's figure the moment
 * the blend began: a quiet-mastered song leaving was suddenly boosted, a loud
 * one suddenly ducked, for the whole length of the overlap. Here each player
 * carries its own track's gain, so the two sides of a blend are each levelled
 * for the song they are actually playing.
 *
 * ## Which track
 *
 * The gain is read lazily through [gainFor] on the audio thread rather than
 * pushed in as a number. A YouTube figure often resolves a few seconds after
 * the track starts (the substitute lookup wins the race), and a pushed value
 * needed a retry timer to pick it up; a lazy read picks it up on the next
 * block, glided rather than stepped.
 *
 * [mediaId] is the track this chain is processing. At a gapless boundary the
 * sink calls [onStreamBoundary], which promotes [nextMediaId] at the exact
 * sample the new track begins — the service's own track-change callback
 * fires when the track becomes *audible*, which is an AudioTrack buffer too
 * late for a chain that runs ahead of the speaker.
 *
 * ## The limiter (Phase 3, audit H4/H5)
 *
 * A lookahead true-peak limiter, and the final authority on level: every
 * stage that can raise peaks — EQ boosts and the user's +12 dB preamp,
 * spatial widening, transition/echo overs, Clarity's presence/air lift,
 * a positive normalization gain — sits upstream of it, and [engageLimiter]
 * is set explicitly by the chain whenever any of them is active. (Before,
 * engagement was inferred from EQ/Spatial only, so echo and transition
 * overs passed un-limited whenever loudness was off.)
 *
 *  - **Ceiling -1.0 dBTP** ([CEILING] = 0.8913), leaving inter-sample and
 *    downstream SRC/Bluetooth headroom instead of the old -0.3 dBFS
 *    sample-peak ceiling.
 *  - **1.5 ms lookahead** delay line. Peak detection runs on the incoming
 *    (undelayed) signal; the gain envelope ramps down across the lookahead
 *    window so it has fully arrived when the peak exits the delay — no
 *    same-sample gain step, which was audible distortion on sustained overs.
 *  - **True-peak detection**: 4x oversampling with a polyphase FIR
 *    interpolator (BS.1770-style), 16 taps per phase, Blackman-windowed
 *    sinc, plus parabolic refinement of the oversampled peak and a small
 *    detector margin. The Catmull-Rom probe this replaced read a
 *    full-scale fs/4 sine (samples at ±0.707, true peak 1.0) as 0.81, so
 *    it never limited it and the output ran at 0 dBTP; the FIR reads it
 *    as 1.00. Detection of an interval completes 8 frames after it
 *    enters the delay line, well inside the lookahead, and the attack
 *    ramp is sized to the remaining window so the envelope still fully
 *    arrives before the peak exits.
 *  - **Linked gain** across all channels (any channel count, not just
 *    stereo), smooth 80 ms release.
 *
 * When nothing is engaged and gain/trim are unity the stage parks and
 * returns before touching a sample, keeping the idle chain bit-exact and
 * un-delayed. Engaging inserts the 1.5 ms delay and disengaging removes
 * it; both are crossfaded over the lookahead window between the
 * undelayed and delayed signal instead of switching in one sample
 * (which repeated or skipped 1.5 ms of audio — a click). The delay line
 * is fed even while parked (a copy, output untouched) so the delayed
 * side of the crossfade is real audio, and during the engagement
 * crossfade the gain is additionally capped at the instantaneously
 * required value so the undelayed side cannot pass the ceiling before
 * the envelope arrives.
 *
 * ## Blend trim
 *
 * [setBlendTrim] is what the crossfade drives, and it is a plain gain
 * applied *after* the limiter, not a lower ceiling and not a pre-limiter
 * trim — a pre-limiter trim is simply eaten by reduced gain reduction
 * whenever the limiter is working, which is exactly when the headroom is
 * needed. Two tracks faded
 * equal-power sum to more than either alone — up to 1.41 at the midpoint,
 * 2.0 with both DJ faders up — so headroom is taken off both while they
 * overlap. The trim guarantees the correlated worst case assuming a
 * side can peak at full scale — a parked limiter passes 1.0, so the old
 * `1 / (CEILING * (inGain + outGain))` cap let two parked sides sum to
 * +1 dB over full scale. Now `trim <= 1 / (inGain + outGain)`, and the
 * trim glides down fast (3 ms) and up slow (40 ms) so glide lag cannot
 * leave the summed peak over full scale while the faders rise. See
 * `blendHeadroomTrim` in CrossfadeController.
 */
class LoudnessProcessor {

    /** Linear gain for a media id: 1 when unknown or normalization is off. Must be thread-safe. */
    @Volatile
    var gainFor: (String) -> Float = { 1f }

    /** The track this chain is currently processing. */
    @Volatile
    var mediaId: String? = null

    /** The track that follows [mediaId] gaplessly on this player, if any. */
    @Volatile
    var nextMediaId: String? = null

    @Volatile
    private var trimTarget = 1f

    /**
     * Explicit limiter engagement, set by [com.music.bitchord.playback.audio.DspChain]
     * before every block: true whenever EQ (including a preamp-only curve),
     * Spatial, Transition/Echo or Clarity is active. A positive
     * normalization gain engages the limiter on its own. Written on the
     * audio thread.
     */
    var engageLimiter = false

    /** Current limiter gain (1 = no reduction). For telemetry and tests. */
    @Volatile
    var gainReduction: Float = 1f
        private set

    private var sampleRate = 0
    private var channelCount = 0
    private var currentGain = 1f
    private var currentTrim = 1f
    private var reduction = 1f
    private var glideCoef = 1f
    private var trimAttackCoef = 1f
    private var releaseCoef = 1f

    /**
     * Delay-insertion crossfade position: 0 = undelayed (parked/scaling),
     * 1 = fully through the lookahead delay line (limiting). Ramped over
     * the lookahead window on engage/disengage so neither repeats nor
     * skips 1.5 ms of audio in one sample.
     */
    private var delayMix = 0f

    /** Set by anything that breaks continuity, so the next block jumps rather than glides. */
    @Volatile
    private var snap = true

    // ---- Lookahead limiter state (audio thread) ----------------------------

    /** Delay in frames: 1.5 ms at the configured rate. */
    private var lookaheadFrames = 0

    /** Interleaved ring of scaled input frames awaiting their gain. */
    private var delayLine = FloatArray(0)
    private var delayIndex = 0

    /**
     * Ring of recent scaled input frames for the true-peak FIR, laid out
     * as [channel][HISTORY_SIZE]. [historyHead] is the slot the most
     * recent frame was written to; the interval being probed sits
     * [DETECTION_DELAY_FRAMES] behind it. Fed in every path (parked and
     * scaling included) so engagement starts from real audio.
     */
    private var history = FloatArray(0)
    private var historyHead = -1

    /** Last two oversampled values per channel, for parabolic peak refinement. */
    private var prevOversampled1 = FloatArray(0)
    private var prevOversampled2 = FloatArray(0)

    /** Oversampled values fed per channel since the detector was primed. */
    private var oversampledCounts = IntArray(0)

    /** Whether the previous block ran detection; a gap re-primes the refinement. */
    private var detectorActive = false

    /** Scratch for one frame's scaled samples. */
    private var scaledFrame = FloatArray(0)

    /**
     * Monotonic deque of (frame number, required gain) over the lookahead
     * window, giving the window minimum in O(1) amortized. Preallocated
     * rings; head/tail are monotonic counters taken modulo capacity.
     */
    private var dequeFrames = LongArray(0)
    private var dequeGains = FloatArray(0)
    private var dequeHead = 0L
    private var dequeTail = 0L
    private var frameCounter = 0L

    /** Points this chain at a track, and the one after it. Called from the app thread. */
    fun track(mediaId: String?, nextMediaId: String?) {
        this.mediaId = mediaId
        this.nextMediaId = nextMediaId
    }

    /**
     * Headroom taken off this track while it overlaps another: 1 between
     * transitions, lower during one. Glided on the audio thread.
     */
    fun setBlendTrim(value: Float) {
        trimTarget = value.coerceIn(MIN_TRIM, 1f)
    }

    fun onStreamBoundary() {
        nextMediaId?.let { mediaId = it }
        snap = true
    }

    fun configure(sampleRate: Int, channelCount: Int) {
        val formatChanged = sampleRate != this.sampleRate || channelCount != this.channelCount
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        glideCoef = coefficient(GLIDE_SECONDS, sampleRate)
        trimAttackCoef = coefficient(TRIM_ATTACK_SECONDS, sampleRate)
        releaseCoef = coefficient(RELEASE_SECONDS, sampleRate)
        lookaheadFrames = if (sampleRate > 0) {
            (sampleRate * LOOKAHEAD_MS / 1000).toInt().coerceIn(MIN_LOOKAHEAD_FRAMES, MAX_LOOKAHEAD_FRAMES)
        } else {
            0
        }
        if (formatChanged || delayLine.size != lookaheadFrames * channelCount) {
            delayLine = FloatArray(lookaheadFrames * channelCount)
            history = FloatArray(channelCount * HISTORY_SIZE)
            prevOversampled1 = FloatArray(channelCount)
            prevOversampled2 = FloatArray(channelCount)
            oversampledCounts = IntArray(channelCount)
            scaledFrame = FloatArray(channelCount)
            val dequeCapacity = lookaheadFrames + 2
            dequeFrames = LongArray(dequeCapacity)
            dequeGains = FloatArray(dequeCapacity)
            clearLimiterState()
        }
        snap = true
    }

    fun flush() {
        clearLimiterState()
        snap = true
    }

    fun reset() {
        sampleRate = 0
        channelCount = 0
        lookaheadFrames = 0
        delayLine = FloatArray(0)
        history = FloatArray(0)
        prevOversampled1 = FloatArray(0)
        prevOversampled2 = FloatArray(0)
        oversampledCounts = IntArray(0)
        scaledFrame = FloatArray(0)
        dequeFrames = LongArray(0)
        dequeGains = FloatArray(0)
        clearLimiterState()
        snap = true
    }

    private fun clearLimiterState() {
        delayLine.fill(0f)
        history.fill(0f)
        historyHead = -1
        prevOversampled1.fill(0f)
        prevOversampled2.fill(0f)
        oversampledCounts.fill(0)
        detectorActive = false
        delayMix = 0f
        delayIndex = 0
        dequeHead = 0L
        dequeTail = 0L
        frameCounter = 0L
        reduction = 1f
        gainReduction = 1f
    }

    /**
     * @return true if the block was scaled, delayed or limited — i.e. the
     *   samples are no longer the decoder's exact values. False only when
     *   parked at unity, which is what keeps idle passthrough bit-exact.
     */
    fun process(block: AudioBlock): Boolean {
        val frames = block.frameCount
        val channels = channelCount
        if (frames == 0 || channels < 1 || sampleRate <= 0) return false
        // Striding/indexing below uses the configured channel count; a
        // mismatched block would go out of bounds or scramble channels.
        if (block.channelCount != channels) return false

        val targetGain = targetGain()
        val targetTrim = trimTarget
        if (snap) {
            currentGain = targetGain
            currentTrim = targetTrim
            snap = false
        }
        // A positive normalization gain can push peaks over on its own, so
        // it engages the limiter even if no shaping stage is active.
        val limiterOn = engageLimiter || targetGain > 1f || currentGain > 1f
        // Parked: nothing to scale and nothing that could clip. Returning
        // before touching a sample keeps the chain bit-exact while
        // normalization is off or the track happens to need no correction.
        // The delay line is still fed (below, in the parked branch) so a
        // later engagement starts from real audio, not zeros.
        if (!limiterOn && delayMix == 0f && targetGain == 1f && targetTrim >= 1f &&
            abs(currentGain - 1f) < SETTLED && currentTrim >= 1f - SETTLED && reduction >= PARK_REDUCTION
        ) {
            currentGain = 1f
            currentTrim = 1f
            reduction = 1f
            gainReduction = 1f
            detectorActive = false
            feedDelayLine(block, scale = 1f)
            return false
        }

        val samples = block.samples
        var gain = currentGain
        var trim = currentTrim
        var gr = reduction
        var index = 0
        if (!limiterOn && delayMix == 0f) {
            // Scaling only (attenuation and/or blend trim): no delay, no
            // limiting — a trim must stay a plain gain that never reshapes
            // the waveform. The delay line tracks the scaled signal so
            // engagement, if it comes, is seamless.
            detectorActive = false
            for (frame in 0 until frames) {
                gain += (targetGain - gain) * glideCoef
                trim += (targetTrim - trim) * trimGlideCoef(targetTrim, trim)
                // Delay line holds the pre-trim signal, matching the
                // limiter path, so engagement stays seamless.
                writeDelayFrame(samples, index, gain)
                val scale = gain * trim
                for (channel in 0 until channels) {
                    samples[index + channel] *= scale
                }
                index += channels
            }
            gr += (1f - gr) * releaseCoef
        } else {
            // Limiting, or crossfading the delay in/out. A detection gap
            // (parked/scaling/disengaging blocks) breaks the oversampled
            // sequence the parabolic refinement reads, so re-prime it.
            if (limiterOn && !detectorActive) {
                oversampledCounts.fill(0)
            }
            detectorActive = limiterOn
            // Attack sized to the window left after detection delay, so
            // the envelope has fully arrived when the peak exits.
            val attackStep = 1f / (lookaheadFrames - DETECTION_DELAY_FRAMES).coerceAtLeast(1)
            val mixStep = 1f / lookaheadFrames.coerceAtLeast(1)
            val mixTarget = if (limiterOn) 1f else 0f
            for (frame in 0 until frames) {
                gain += (targetGain - gain) * glideCoef
                trim += (targetTrim - trim) * trimGlideCoef(targetTrim, trim)
                // Normalization gain is inside the limiter's authority;
                // blend trim is applied after it (see class doc).
                val scale = gain

                historyHead = (historyHead + 1) and HISTORY_MASK
                var peak = 0f
                for (channel in 0 until channels) {
                    val scaled = samples[index + channel] * scale
                    scaledFrame[channel] = scaled
                    history[channel * HISTORY_SIZE + historyHead] = scaled
                    val magnitude = abs(scaled)
                    if (magnitude > peak) peak = magnitude
                }
                if (limiterOn) {
                    peak = truePeak(channelCount = channels, currentPeak = peak)
                }
                val required = if (limiterOn && peak * DETECTOR_MARGIN > CEILING) {
                    CEILING / (peak * DETECTOR_MARGIN)
                } else {
                    1f
                }
                pushRequiredGain(required)
                val windowMin = windowMinimum()

                // Smoothed attack: ramp down at a rate that reaches any
                // required gain within the remaining lookahead window, so
                // the gain has arrived by the time the peak exits the
                // delay. Release is the slow exponential.
                gr = if (windowMin < gr) {
                    max(windowMin, gr - attackStep)
                } else {
                    gr + (windowMin - gr) * releaseCoef
                }

                // Crossfade the delay insertion/removal over the
                // lookahead window rather than switching in one sample.
                delayMix = if (mixTarget > delayMix) {
                    minOf(mixTarget, delayMix + mixStep)
                } else {
                    maxOf(mixTarget, delayMix - mixStep)
                }
                // While engaging, the undelayed side of the crossfade has
                // no lookahead, so cap both sides at the instantaneously
                // required gain; the envelope takes over once the delay
                // is fully in. While disengaging the undelayed side is
                // plain (limiter-off semantics) and only the delayed
                // side still carries the releasing gain.
                val delayedGain = if (limiterOn && delayMix < 1f) minOf(gr, required) else gr
                val undelayedGain = if (limiterOn) delayedGain else 1f

                // Swap the incoming frame into the delay line and emit
                // the crossfade of the undelayed frame and the frame
                // that has waited out the lookahead. All channels share
                // one gain, any channel count.
                val base = delayIndex * channels
                for (channel in 0 until channels) {
                    val delayed = delayLine[base + channel]
                    delayLine[base + channel] = scaledFrame[channel]
                    samples[index + channel] = trim * (
                        delayMix * delayed * delayedGain +
                            (1f - delayMix) * scaledFrame[channel] * undelayedGain
                        )
                }
                delayIndex++
                if (delayIndex >= lookaheadFrames) delayIndex = 0
                frameCounter++
                index += channels
            }
            if (!limiterOn && delayMix == 0f) {
                // Fully disengaged: the reduction is no longer applied
                // to anything, so a later engagement attacks from unity
                // rather than from a stale duck.
                gr = 1f
            }
        }
        currentGain = gain
        currentTrim = trim
        reduction = gr
        gainReduction = gr
        return true
    }

    /** Copies [block] scaled by [scale] into the delay line without altering it. */
    private fun feedDelayLine(block: AudioBlock, scale: Float) {
        if (lookaheadFrames <= 0) return
        val channels = channelCount
        var index = 0
        for (frame in 0 until block.frameCount) {
            writeDelayFrame(block.samples, index, scale)
            index += channels
        }
    }

    private fun writeDelayFrame(samples: FloatArray, index: Int, scale: Float) {
        if (lookaheadFrames <= 0) return
        val channels = channelCount
        val base = delayIndex * channels
        historyHead = (historyHead + 1) and HISTORY_MASK
        for (channel in 0 until channels) {
            val scaled = samples[index + channel] * scale
            delayLine[base + channel] = scaled
            history[channel * HISTORY_SIZE + historyHead] = scaled
        }
        delayIndex++
        if (delayIndex >= lookaheadFrames) delayIndex = 0
        frameCounter++
    }

    /**
     * Blend trim glide: fast down, slow up. Downward lag is the unsafe
     * direction — the faders keep rising while the trim is still on its
     * way, and the summed peak passes full scale — so it attacks in
     * [TRIM_ATTACK_SECONDS]; upward is only loudness recovering after a
     * blend and keeps the gentle [GLIDE_SECONDS].
     */
    private fun trimGlideCoef(targetTrim: Float, trim: Float): Float =
        if (targetTrim < trim) trimAttackCoef else glideCoef

    /**
     * True-peak estimate for the interval [DETECTION_DELAY_FRAMES] behind
     * the frame just written to [history]: 4x polyphase FIR interpolation
     * at 1/4, 1/2 and 3/4 through that interval, fed through parabolic
     * refinement with the surrounding oversampled points. Returns the
     * larger of [currentPeak] (the incoming frame's sample peak) and the
     * interpolated peak, linked across channels.
     */
    private fun truePeak(channelCount: Int, currentPeak: Float): Float {
        var peak = currentPeak
        for (channel in 0 until channelCount) {
            val base = channel * HISTORY_SIZE
            // The interval's own sample first, so the oversampled
            // sequence fed to the refinement is in time order.
            peak = feedOversampled(
                channel,
                history[base + ((historyHead - DETECTION_DELAY_FRAMES) and HISTORY_MASK)],
                peak,
            )
            for (phase in 0 until 3) {
                var value = 0f
                val coeffBase = phase * TAPS_PER_PHASE
                for (tap in 0 until TAPS_PER_PHASE) {
                    // Tap j covers input sample m + j - (TAPS/2 - 1) of
                    // the interval starting at m, i.e. this offset from
                    // the most recent frame.
                    val offset = tap - (TAPS_PER_PHASE / 2 - 1) - DETECTION_DELAY_FRAMES
                    value += TRUE_PEAK_COEFFS[coeffBase + tap] *
                        history[base + ((historyHead + offset) and HISTORY_MASK)]
                }
                peak = feedOversampled(channel, value, peak)
            }
        }
        return peak
    }

    /**
     * One oversampled point in time order: its own magnitude, plus the
     * parabolic peak through it and its two predecessors when the middle
     * point is a local extremum — the true peak generally falls between
     * oversampled points, and at fs/4 the 4x grid alone can miss it by
     * 0.17 dB.
     */
    private fun feedOversampled(channel: Int, value: Float, currentPeak: Float): Float {
        var peak = maxOf(currentPeak, abs(value))
        if (oversampledCounts[channel] >= 2) {
            val y0 = prevOversampled1[channel]
            val y1 = prevOversampled2[channel]
            val y2 = value
            val denominator = y0 - 2f * y1 + y2
            if (y1 >= y0 && y1 >= y2 && y1 > 0f && denominator < 0f) {
                val delta = (0.5f * (y0 - y2) / denominator).coerceIn(-1f, 1f)
                peak = maxOf(peak, y1 - 0.25f * (y0 - y2) * delta)
            } else if (y1 <= y0 && y1 <= y2 && y1 < 0f && denominator > 0f) {
                val delta = (0.5f * (y0 - y2) / denominator).coerceIn(-1f, 1f)
                peak = maxOf(peak, -(y1 - 0.25f * (y0 - y2) * delta))
            }
        }
        prevOversampled1[channel] = prevOversampled2[channel]
        prevOversampled2[channel] = value
        oversampledCounts[channel]++
        return peak
    }

    private fun pushRequiredGain(required: Float) {
        val capacity = dequeGains.size
        if (capacity == 0) return
        // Drop entries that have left the lookahead window: a peak stops
        // constraining the gain once it has exited the delay line.
        // Kept through the frame where the peak exits the delay line,
        // so the gain is still fully applied to that frame.
        val oldestKept = frameCounter - lookaheadFrames - 1
        while (dequeHead < dequeTail && dequeFrames[(dequeHead % capacity).toInt()] <= oldestKept) {
            dequeHead++
        }
        // Monotonic increasing deque: discard tail entries this one dominates.
        while (dequeHead < dequeTail && dequeGains[((dequeTail - 1) % capacity).toInt()] >= required) {
            dequeTail--
        }
        dequeFrames[(dequeTail % capacity).toInt()] = frameCounter
        dequeGains[(dequeTail % capacity).toInt()] = required
        dequeTail++
    }

    private fun windowMinimum(): Float {
        val capacity = dequeGains.size
        if (capacity == 0 || dequeHead >= dequeTail) return 1f
        return dequeGains[(dequeHead % capacity).toInt()]
    }

    private fun targetGain(): Float = mediaId?.let { runCatching { gainFor(it) }.getOrNull() } ?: 1f

    private fun coefficient(seconds: Double, rate: Int): Float =
        if (rate <= 0) 1f else (1.0 - exp(-1.0 / (seconds * rate))).toFloat()

    companion object {
        /** -1.0 dBTP ceiling: 10^(-1/20). */
        const val CEILING = 0.89125094f

        /** Lookahead delay; long enough to ramp attack inaudibly, short enough to ignore. */
        private const val LOOKAHEAD_MS = 1.5
        private const val MIN_LOOKAHEAD_FRAMES = 16
        private const val MAX_LOOKAHEAD_FRAMES = 512

        /** Never let a trim request take more than ~6 dB off a track. */
        private const val MIN_TRIM = 0.5f

        /** Time constant for gain changes and upward trim: long enough not to zipper. */
        private const val GLIDE_SECONDS = 0.04

        /**
         * Time constant for downward blend trim. Fast, because downward
         * lag is what lets a blend's summed peak pass full scale while
         * the faders rise; still slow enough not to step.
         */
        private const val TRIM_ATTACK_SECONDS = 0.003

        /** How quickly the limiter lets go after a peak. */
        private const val RELEASE_SECONDS = 0.08

        private const val SETTLED = 1e-4f

        /** Little enough reduction left (about 0.25 dB) to drop it outright when parking. */
        private const val PARK_REDUCTION = 0.97f

        /** FIR taps per oversampled phase (64-tap prototype at 4x). */
        private const val TAPS_PER_PHASE = 16

        /**
         * Frames between an interval entering the delay line and its
         * true-peak estimate completing: the FIR spans 7 samples before
         * the interval and 8 after it. Well inside the lookahead.
         */
        private const val DETECTION_DELAY_FRAMES = TAPS_PER_PHASE / 2

        /** History ring size per channel; a power of two above the FIR span. */
        private const val HISTORY_SIZE = 32
        private const val HISTORY_MASK = HISTORY_SIZE - 1

        /**
         * Detector safety margin (~0.13 dB). Covers the residual
         * under-read of the 4x grid + parabolic refinement (simulated
         * worst case about -0.11 dB for a sine near 0.4 fs, ~0 dB at
         * fs/4) so the output stays under the ceiling rather than
         * landing a hair over it.
         */
        private const val DETECTOR_MARGIN = 1.015f

        /**
         * Polyphase interpolation coefficients for phases 1/4, 1/2, 3/4,
         * phase-major, tap order oldest to newest. Blackman-windowed
         * sinc, each phase normalised to unity DC gain. Computed once
         * rather than tabulated so the design is auditable in place.
         */
        private val TRUE_PEAK_COEFFS: FloatArray = buildTruePeakCoeffs()

        private fun buildTruePeakCoeffs(): FloatArray {
            val coeffs = FloatArray(3 * TAPS_PER_PHASE)
            val half = TAPS_PER_PHASE / 2
            for (phase in 1..3) {
                val raw = DoubleArray(TAPS_PER_PHASE)
                var sum = 0.0
                for (tap in 0 until TAPS_PER_PHASE) {
                    // Distance from the interpolation point (interval
                    // start + phase/4) to this tap's input sample.
                    val x = (tap - (half - 1)) - phase / 4.0
                    val sinc = sin(PI * x) / (PI * x)
                    val t = x / half
                    val window = 0.42 + 0.5 * cos(PI * t) + 0.08 * cos(2.0 * PI * t)
                    raw[tap] = sinc * window
                    sum += raw[tap]
                }
                for (tap in 0 until TAPS_PER_PHASE) {
                    coeffs[(phase - 1) * TAPS_PER_PHASE + tap] = (raw[tap] / sum).toFloat()
                }
            }
            return coeffs
        }
    }
}
