package com.music.bitchord.playback

import com.music.bitchord.playback.audio.AudioBlock
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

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
 *  - **True-peak estimate**: each interval between samples is probed with
 *    Catmull-Rom interpolation at 1/4, 1/2 and 3/4, so an inter-sample
 *    peak between two legal samples still engages the limiter.
 *  - **Linked gain** across all channels (any channel count, not just
 *    stereo), smooth 80 ms release.
 *
 * When nothing is engaged and gain/trim are unity the stage parks and
 * returns before touching a sample, keeping the idle chain bit-exact and
 * un-delayed. Engaging inserts the 1.5 ms delay; the delay line is fed
 * even while parked (a copy, output untouched) so engagement does not
 * punch a 1.5 ms hole of silence into the stream.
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
 * overlap. The trim now guarantees the correlated worst case: with each
 * side capped at [CEILING] by the limiter and then scaled by its fader,
 * `trim <= 1 / (CEILING * (inGain + outGain))` keeps the summed peak at
 * or under 1.0 in the OS mixer. That guarantee only became possible once
 * Clarity stopped re-boosting after the trim (audit H1). See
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
    private var releaseCoef = 1f

    /** Set by anything that breaks continuity, so the next block jumps rather than glides. */
    @Volatile
    private var snap = true

    // ---- Lookahead limiter state (audio thread) ----------------------------

    /** Delay in frames: 1.5 ms at the configured rate. */
    private var lookaheadFrames = 0

    /** Interleaved ring of scaled input frames awaiting their gain. */
    private var delayLine = FloatArray(0)
    private var delayIndex = 0

    /** Previous two scaled samples per channel, for inter-sample probing. */
    private var prevSample = FloatArray(0)
    private var prevPrevSample = FloatArray(0)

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
        releaseCoef = coefficient(RELEASE_SECONDS, sampleRate)
        lookaheadFrames = if (sampleRate > 0) {
            (sampleRate * LOOKAHEAD_MS / 1000).toInt().coerceIn(MIN_LOOKAHEAD_FRAMES, MAX_LOOKAHEAD_FRAMES)
        } else {
            0
        }
        if (formatChanged || delayLine.size != lookaheadFrames * channelCount) {
            delayLine = FloatArray(lookaheadFrames * channelCount)
            prevSample = FloatArray(channelCount)
            prevPrevSample = FloatArray(channelCount)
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
        prevSample = FloatArray(0)
        prevPrevSample = FloatArray(0)
        dequeFrames = LongArray(0)
        dequeGains = FloatArray(0)
        clearLimiterState()
        snap = true
    }

    private fun clearLimiterState() {
        delayLine.fill(0f)
        prevSample.fill(0f)
        prevPrevSample.fill(0f)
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
        if (!limiterOn && targetGain == 1f && targetTrim >= 1f &&
            abs(currentGain - 1f) < SETTLED && currentTrim >= 1f - SETTLED && reduction >= PARK_REDUCTION
        ) {
            currentGain = 1f
            currentTrim = 1f
            reduction = 1f
            gainReduction = 1f
            feedDelayLine(block, scale = 1f)
            return false
        }

        val samples = block.samples
        var gain = currentGain
        var trim = currentTrim
        var gr = reduction
        var index = 0
        if (!limiterOn) {
            // Scaling only (attenuation and/or blend trim): no delay, no
            // limiting — a trim must stay a plain gain that never reshapes
            // the waveform. The delay line tracks the scaled signal so
            // engagement, if it comes, is seamless.
            for (frame in 0 until frames) {
                gain += (targetGain - gain) * glideCoef
                trim += (targetTrim - trim) * glideCoef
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
            val attackStep = 1f / lookaheadFrames.coerceAtLeast(1)
            for (frame in 0 until frames) {
                gain += (targetGain - gain) * glideCoef
                trim += (targetTrim - trim) * glideCoef
                // Normalization gain is inside the limiter's authority;
                // blend trim is applied after it (see class doc).
                val scale = gain

                // Detect on the incoming frame, before it enters the delay.
                var peak = 0f
                for (channel in 0 until channels) {
                    val scaled = samples[index + channel] * scale
                    val magnitude = abs(scaled)
                    if (magnitude > peak) peak = magnitude
                    // Inter-sample probe of the interval ending at this
                    // sample: Catmull-Rom through (prevPrev, prev, scaled)
                    // with the end point duplicated — the next sample is
                    // not known yet, and duplicating it errs on the side
                    // of catching the overshoot.
                    val p0 = prevPrevSample[channel]
                    val p1 = prevSample[channel]
                    val p2 = scaled
                    val p3 = scaled
                    for (t in INTER_SAMPLE_POINTS) {
                        val v = catmullRom(p0, p1, p2, p3, t)
                        val m = abs(v)
                        if (m > peak) peak = m
                    }
                    prevPrevSample[channel] = p1
                    prevSample[channel] = scaled
                }
                val required = if (peak > CEILING) CEILING / peak else 1f
                pushRequiredGain(required)
                val windowMin = windowMinimum()

                // Smoothed attack: ramp down at a rate that reaches any
                // required gain within the lookahead window, so the gain
                // has arrived by the time the peak exits the delay.
                // Release is the slow exponential.
                gr = if (windowMin < gr) {
                    max(windowMin, gr - attackStep)
                } else {
                    gr + (windowMin - gr) * releaseCoef
                }

                // Swap the incoming frame into the delay line and emit the
                // frame that has waited out the lookahead, at the linked
                // gain. All channels share one gain, any channel count.
                val base = delayIndex * channels
                val outputGain = gr * trim
                for (channel in 0 until channels) {
                    val delayed = delayLine[base + channel]
                    delayLine[base + channel] = samples[index + channel] * scale
                    samples[index + channel] = delayed * outputGain
                }
                delayIndex++
                if (delayIndex >= lookaheadFrames) delayIndex = 0
                frameCounter++
                index += channels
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
        for (channel in 0 until channels) {
            val scaled = samples[index + channel] * scale
            delayLine[base + channel] = scaled
            prevPrevSample[channel] = prevSample[channel]
            prevSample[channel] = scaled
        }
        delayIndex++
        if (delayIndex >= lookaheadFrames) delayIndex = 0
        frameCounter++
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

        /** Time constant for gain and trim changes: long enough not to zipper. */
        private const val GLIDE_SECONDS = 0.04

        /** How quickly the limiter lets go after a peak. */
        private const val RELEASE_SECONDS = 0.08

        private const val SETTLED = 1e-4f

        /** Little enough reduction left (about 0.25 dB) to drop it outright when parking. */
        private const val PARK_REDUCTION = 0.97f

        private val INTER_SAMPLE_POINTS = floatArrayOf(0.25f, 0.5f, 0.75f)

        /** Catmull-Rom spline value at [t] in [0,1] between [p1] and [p2]. */
        private fun catmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
            val t2 = t * t
            val t3 = t2 * t
            return 0.5f * (
                2f * p1 +
                    (-p0 + p2) * t +
                    (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 +
                    (-p0 + 3f * p1 - 3f * p2 + p3) * t3
                )
        }
    }
}
