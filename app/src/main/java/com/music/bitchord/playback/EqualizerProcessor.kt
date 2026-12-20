package com.music.bitchord.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.FloatAudioProcessor
import com.music.bitchord.playback.audio.PcmBoundary
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * UMtify's equaliser: Dynamic tone pad, Manual 7-band graphic EQ, and full
 * parametric EQ (PEQ, 1–20 free bands), plus pre-amp and left/right balance.
 * The three modes are mutually exclusive ways of describing one curve.
 *
 * ## The layout
 *
 * Dynamic and Manual render into the fixed ten [EqLayout] slots (seven manual
 * bands, 60 Hz low-shelf to 14 kHz high-shelf, plus the tone pad's three
 * sections); PEQ renders its own variable band list. Either way the curve
 * arrives as parallel gain/Q/frequency/kind/enabled arrays ([EqCurve]) and
 * this processor runs one cascade of at most [PeqLimits.MAX_BANDS] sections.
 *
 * Balance is an output trim rather than an extra section, and does not run at
 * all for mono files — see [onConfigure].
 *
 * ## State-variable filters
 *
 * Implemented as two-integrator state-variable sections using the bilinear
 * transform with frequency pre-warping (the standard trapezoidal SVF). Chosen
 * because SVFs decouple frequency from Q — changing gain or bandwidth does not
 * shift the centre — and because their internal states stay bounded under
 * parameter modulation, which lets the user drag a band smoothly without
 * generating transients.
 *
 * ## Gliding
 *
 * Every slider change is a target, not a step. The processor updates its
 * coefficients once per [GLIDE_FRAMES] frames, chasing the target curve
 * smoothly. This turns an abrupt preset switch into a short, inaudible glide
 * instead of a transient that would clip or click.
 *
 * ## Overs
 *
 * The make-up takes back three quarters of a boost ([EqCurve.preampDb]), so the
 * odd peak can land past full scale. On the float path that is left alone
 * here — a later stage may well turn it back down — and caught at the end of
 * the chain by [LoudnessProcessor]'s limiter, which [isShaping] keeps engaged.
 * The 16-bit path has nowhere to keep it, so it runs its own [PeakLimiter].
 */
@UnstableApi
class EqualizerProcessor : BaseAudioProcessor() {

    /** What the processor is aiming at. Swapped whole, never mutated in place. */
    private class Tuning(val curve: EqCurve, val balance: Float, val preampDb: Float) {
        companion object {
            val OFF = Tuning(EqCurve.FLAT, 0f, 0f)
        }
    }

    @Volatile
    private var target: Tuning = Tuning.OFF

    private var channelCount = 0
    private var sampleRate = 0

    private val currentGainDb = FloatArray(PeqLimits.MAX_BANDS)
    private val currentQ = FloatArray(PeqLimits.MAX_BANDS) { 0.707f }
    private val currentFrequencyHz = FloatArray(PeqLimits.MAX_BANDS) { 1_000f }
    private val currentKinds = Array(PeqLimits.MAX_BANDS) { FilterKind.BELL }
    private val currentEnabled = BooleanArray(PeqLimits.MAX_BANDS) { true }

    /**
     * Per-section wet/dry blend, 0 = dry passthrough, 1 = full section.
     * Enable/disable, filter-type changes, band-count changes and slot
     * content swaps (delete-shift, import) all move this instead of stepping
     * the section in or out, so none of them click. A section keeps running
     * while its wet is above zero (a fading tail) and starts running before
     * its wet rises, so its state is primed when it becomes audible.
     */
    private val currentWet = FloatArray(PeqLimits.MAX_BANDS)
    private val targetWet = FloatArray(PeqLimits.MAX_BANDS)
    private val currentKeys = LongArray(PeqLimits.MAX_BANDS)

    /** Slot is dipping to dry so its kind/content can swap inaudibly. */
    private val pendingSwap = BooleanArray(PeqLimits.MAX_BANDS)

    /** Sections the current target asks for; the rest of the arrays are idle. */
    private var bandCount = EqLayout.SLOTS
    private var currentPreampDb = 0f
    private var currentUserPreampDb = 0f
    private var currentBalance = 0f

    private val coeffA1 = FloatArray(PeqLimits.MAX_BANDS)
    private val coeffA2 = FloatArray(PeqLimits.MAX_BANDS)
    private val coeffA3 = FloatArray(PeqLimits.MAX_BANDS)
    private val mixInput = FloatArray(PeqLimits.MAX_BANDS)
    private val mixBand = FloatArray(PeqLimits.MAX_BANDS)
    private val mixLow = FloatArray(PeqLimits.MAX_BANDS)

    /** Which sections are worth running this sub-block, and how many. */
    private val activeSlots = IntArray(PeqLimits.MAX_BANDS)
    private val running = BooleanArray(PeqLimits.MAX_BANDS)

    /** Two integrator states per section, per channel. */
    private var state = FloatArray(0)

    /** Output trim per channel: make-up attenuation, and balance where stereo. */
    private var channelGain = FloatArray(0)

    /** One frame held back on the 16-bit path, so the limiter can see every channel of it. */
    private var frame = FloatArray(0)

    private val limiter = PeakLimiter()

    /**
     * Whether the last float block came out altered. Read by [DspChain] on the
     * audio thread to keep the end-of-chain limiter engaged for as long as
     * this can be pushing peaks past full scale.
     */
    var isShaping: Boolean = false
        private set

    /**
     * Aims the equaliser. Called from whoever owns the settings, not from the
     * audio thread; nothing here is read until the next sub-block boundary.
     *
     * `enabled = false` is a flat curve and a centred balance rather than a
     * bypass flag, so switching the equaliser off glides down to nothing like
     * every other change instead of cutting the current curve out from under a
     * playing track.
     */
    fun setTuning(enabled: Boolean, curve: EqCurve, balance: Float, preampDb: Float = 0f) {
        target = if (enabled) {
            // Finite-sanitize everything: coerceIn passes NaN straight
            // through, and one NaN gain/Q/frequency/preamp/balance would
            // poison the glide and coefficient state permanently (every
            // later comparison and lerp stays NaN until a flush snaps to
            // the same poisoned target).
            Tuning(
                sanitizeCurve(curve),
                balance.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f,
                preampDb.takeIf { it.isFinite() }
                    ?.coerceIn(PeqLimits.MIN_PREAMP_DB, PeqLimits.MAX_PREAMP_DB) ?: 0f,
            )
        } else {
            Tuning.OFF
        }
    }

    /**
     * A copy of [curve] with every float finite and inside [PeqLimits]:
     * non-finite gains/preamp become 0 dB, Q 0.707, frequency 1 kHz.
     * Array sizes and the kind/enabled/slot-key arrays are preserved
     * as-is (the processor only reads those). Runs on the caller's
     * thread, never the audio thread; the arrays are at most
     * [PeqLimits.MAX_BANDS] long.
     */
    private fun sanitizeCurve(curve: EqCurve): EqCurve = EqCurve(
        gainsDb = FloatArray(curve.gainsDb.size) { index ->
            curve.gainsDb[index].takeIf { it.isFinite() }
                ?.coerceIn(-PeqLimits.MAX_GAIN_DB, PeqLimits.MAX_GAIN_DB) ?: 0f
        },
        qs = FloatArray(curve.qs.size) { index ->
            curve.qs[index].takeIf { it.isFinite() }
                ?.coerceIn(PeqLimits.MIN_Q, PeqLimits.MAX_Q) ?: 0.707f
        },
        preampDb = curve.preampDb.takeIf { it.isFinite() }
            ?.coerceIn(PeqLimits.MIN_PREAMP_DB, PeqLimits.MAX_PREAMP_DB) ?: 0f,
        frequenciesHz = FloatArray(curve.frequenciesHz.size) { index ->
            curve.frequenciesHz[index].takeIf { it.isFinite() }
                ?.coerceIn(PeqLimits.MIN_HZ, PeqLimits.MAX_HZ) ?: 1_000f
        },
        kinds = curve.kinds,
        enabled = curve.enabled,
        slotKeys = curve.slotKeys,
    )

    val isEnabled: Boolean
        get() = target !== Tuning.OFF

    /**
     * Configures the Float32 DSP engine for [sampleRate] and [channelCount].
     */
    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
        val requiredSize = channelCount * PeqLimits.MAX_BANDS * 2
        if (state.size != requiredSize) {
            state = FloatArray(requiredSize)
        }
        if (channelGain.size != channelCount) {
            channelGain = FloatArray(channelCount) { 1f }
        }
        if (frame.size != channelCount) {
            frame = FloatArray(channelCount)
        }
        running.fill(false)
        limiter.configure(sampleRate)
        snapToTarget()
    }

    /**
     * Processes interleaved Float32 audio samples in [block] in-place.
     * Preserves dynamic headroom without clamping to [-1.0f, +1.0f].
     */
    /**
     * @return true if the block was shaped. A preamp-only curve counts:
     * [isFlat] includes the user preamp, so +12 dB with flat bands is
     * shaping and keeps the final limiter engaged (Phase 3, audit H4).
     */
    fun process(block: AudioBlock): Boolean {
        val frameCount = block.frameCount
        if (frameCount == 0 || channelCount < 1 || sampleRate <= 0) return false
        // Indexing below strides by the configured channelCount; a block
        // built for a different count would read/write out of bounds or
        // scramble interleaving. Skip shaping rather than corrupt audio.
        if (block.channelCount != channelCount) return false

        val tuning = target
        if (isFlat(tuning) && isSettled(tuning)) {
            isShaping = false
            return false
        }
        isShaping = true

        var remaining = frameCount
        var frameOffset = 0
        while (remaining > 0) {
            val subBlock = min(remaining, GLIDE_FRAMES)
            glideTowards(tuning)
            val active = prepareSections()
            prepareChannelGains()

            for (f in 0 until subBlock) {
                val baseIdx = (frameOffset + f) * channelCount
                for (channel in 0 until channelCount) {
                    var sample = block.samples[baseIdx + channel]
                    for (index in 0 until active) {
                        sample = section(activeSlots[index], channel, sample)
                    }
                    // Headroom is preserved: sample is stored directly as Float
                    block.samples[baseIdx + channel] = sample * channelGain[channel]
                }
            }
            flushDenormals(active)
            frameOffset += subBlock
            remaining -= subBlock
        }
        return true
    }

    /**
     * 16-bit PCM, any channel count.
     */
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount < 1) {
            Log.w(
                TAG,
                "Equaliser inactive: encoding=${inputAudioFormat.encoding} " +
                    "channels=${inputAudioFormat.channelCount} is not 16-bit PCM",
            )
            return AudioProcessor.AudioFormat.NOT_SET
        }
        configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() {
        state.fill(0f)
        running.fill(false)
        limiter.reset()
        snapToTarget()
    }

    override fun onReset() {
        state = FloatArray(0)
        channelGain = FloatArray(0)
        frame = FloatArray(0)
        running.fill(false)
        limiter.reset()
        isShaping = false
        channelCount = 0
        sampleRate = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytesPerFrame = BYTES_PER_SAMPLE * channelCount
        if (bytesPerFrame == 0) return
        val frameCount = inputBuffer.remaining() / bytesPerFrame
        if (frameCount == 0) return
        val outputBuffer = replaceOutputBuffer(frameCount * bytesPerFrame)

        val tuning = target
        if (isFlat(tuning) && isSettled(tuning)) {
            limiter.reset()
            outputBuffer.put(inputBuffer)
            outputBuffer.flip()
            return
        }

        inputBuffer.order(ByteOrder.nativeOrder())
        outputBuffer.order(ByteOrder.nativeOrder())

        val invScale = 1.0f / 32768.0f
        var remaining = frameCount
        while (remaining > 0) {
            val block = min(remaining, GLIDE_FRAMES)
            glideTowards(tuning)
            val active = prepareSections()
            prepareChannelGains()

            repeat(block) {
                var peak = 0f
                for (channel in 0 until channelCount) {
                    var sample = inputBuffer.short.toFloat() * invScale
                    for (index in 0 until active) {
                        sample = section(activeSlots[index], channel, sample)
                    }
                    sample *= channelGain[channel]
                    frame[channel] = sample
                    if (abs(sample) > peak) peak = abs(sample)
                }
                val gain = limiter.gainFor(peak)
                for (channel in 0 until channelCount) {
                    outputBuffer.putShort(PcmBoundary.clamp16FromFloat(frame[channel] * gain))
                }
            }
            flushDenormals(active)
            remaining -= block
        }
        outputBuffer.flip()
    }

    // ---- Gliding -----------------------------------------------------------

    private fun snapToTarget() {
        val tuning = target
        bandCount = tuning.curve.bandCount
        currentGainDb.fill(0f)
        tuning.curve.gainsDb.copyInto(currentGainDb, endIndex = bandCount)
        tuning.curve.qs.copyInto(currentQ, endIndex = min(bandCount, tuning.curve.qs.size))
        tuning.curve.frequenciesHz.copyInto(
            currentFrequencyHz,
            endIndex = min(bandCount, tuning.curve.frequenciesHz.size),
        )
        for (slot in 0 until PeqLimits.MAX_BANDS) {
            currentKinds[slot] = tuning.curve.kinds.getOrElse(slot) { FilterKind.BELL }
            currentEnabled[slot] = tuning.curve.enabled.getOrElse(slot) { true }
            currentKeys[slot] = tuning.curve.slotKeys.getOrElse(slot) { -(slot + 1).toLong() }
            val wet = if (slot < bandCount && currentEnabled[slot]) 1f else 0f
            currentWet[slot] = wet
            targetWet[slot] = wet
            pendingSwap[slot] = false
        }
        currentPreampDb = tuning.curve.preampDb
        currentUserPreampDb = tuning.preampDb
        currentBalance = tuning.balance
    }

    private fun glideTowards(tuning: Tuning) {
        val targetCount = tuning.curve.bandCount
        bandCount = targetCount
        for (slot in 0 until PeqLimits.MAX_BANDS) {
            if (slot >= targetCount) {
                // Removed section: freeze its tuning and let it fade out as
                // a tail instead of dropping it mid-signal.
                pendingSwap[slot] = false
                targetWet[slot] = 0f
                glideWet(slot)
                continue
            }
            val kind = tuning.curve.kinds.getOrElse(slot) { FilterKind.BELL }
            val key = tuning.curve.slotKeys.getOrElse(slot) { -(slot + 1).toLong() }
            val enabled = tuning.curve.enabled.getOrElse(slot) { true }
            currentEnabled[slot] = enabled
            if (!pendingSwap[slot] && (key != currentKeys[slot] || kind != currentKinds[slot])) {
                // A different band now sits in this slot (delete-shift,
                // import, mode switch) or the shape changed: neither can
                // glide. Dip to dry, swap at the bottom, ramp back — unless
                // already dry, where the swap is inaudible right now.
                if (currentWet[slot] <= WET_SWAP_EPSILON) {
                    swapSlot(slot, tuning, kind, key)
                } else {
                    pendingSwap[slot] = true
                }
            }
            targetWet[slot] = if (pendingSwap[slot] || !enabled) 0f else 1f
            if (!pendingSwap[slot]) {
                currentGainDb[slot] = linearGlide(currentGainDb[slot], tuning.curve.gainsDb[slot])
                currentQ[slot] = geometricGlide(currentQ[slot], tuning.curve.qs.getOrElse(slot) { 0.707f })
                currentFrequencyHz[slot] = geometricGlide(
                    currentFrequencyHz[slot],
                    tuning.curve.frequenciesHz.getOrElse(slot) { 1_000f },
                )
            }
            glideWet(slot)
            if (pendingSwap[slot] && currentWet[slot] <= WET_SWAP_EPSILON) {
                // At the bottom of the dip: take the target slot wholesale.
                // Re-read kind/key — the target may have moved during the dip.
                swapSlot(
                    slot,
                    tuning,
                    tuning.curve.kinds.getOrElse(slot) { FilterKind.BELL },
                    tuning.curve.slotKeys.getOrElse(slot) { -(slot + 1).toLong() },
                )
                pendingSwap[slot] = false
                targetWet[slot] = if (enabled) 1f else 0f
            }
        }
        currentPreampDb = linearGlide(currentPreampDb, tuning.curve.preampDb)
        currentUserPreampDb = linearGlide(currentUserPreampDb, tuning.preampDb)
        currentBalance = linearGlide(currentBalance, tuning.balance)
    }

    /** Takes the target's slot wholesale: params snapped, state cleared. */
    private fun swapSlot(slot: Int, tuning: Tuning, kind: FilterKind, key: Long) {
        currentKinds[slot] = kind
        currentKeys[slot] = key
        currentGainDb[slot] = tuning.curve.gainsDb[slot]
        currentQ[slot] = tuning.curve.qs.getOrElse(slot) { 0.707f }
        currentFrequencyHz[slot] = tuning.curve.frequenciesHz.getOrElse(slot) { 1_000f }
        clearState(slot)
    }

    private fun glideWet(slot: Int) {
        val target = targetWet[slot]
        var wet = currentWet[slot] + (target - currentWet[slot]) * WET_GLIDE_RATE
        if (abs(wet - target) < WET_SETTLED_EPSILON) wet = target
        currentWet[slot] = wet
    }

    private fun linearGlide(current: Float, target: Float): Float =
        current + (target - current) * GLIDE_RATE

    private fun geometricGlide(current: Float, target: Float): Float {
        val from = ln(current.coerceAtLeast(MIN_Q))
        val to = ln(target.coerceAtLeast(MIN_Q))
        return exp(from + (to - from) * GLIDE_RATE)
    }

    private fun isFlat(tuning: Tuning): Boolean {
        if (abs(tuning.balance) >= SETTLED_BALANCE) return false
        if (abs(tuning.curve.preampDb + tuning.preampDb) >= SETTLED_DB) return false
        for (slot in 0 until tuning.curve.bandCount) {
            if (!tuning.curve.enabled.getOrElse(slot) { true }) continue
            val kind = tuning.curve.kinds.getOrElse(slot) { FilterKind.BELL }
            if (kind.shapesAtZeroGain) return false
            if (abs(tuning.curve.gainsDb[slot]) >= SETTLED_DB) return false
        }
        return true
    }

    private fun isSettled(tuning: Tuning): Boolean {
        if (abs(currentBalance - tuning.balance) >= SETTLED_BALANCE) return false
        if (abs(currentPreampDb - tuning.curve.preampDb) >= SETTLED_DB) return false
        if (abs(currentUserPreampDb - tuning.preampDb) >= SETTLED_DB) return false
        if (bandCount != tuning.curve.bandCount) return false
        for (slot in 0 until PeqLimits.MAX_BANDS) {
            if (pendingSwap[slot]) return false
            val wantedWet = if (slot < bandCount &&
                tuning.curve.enabled.getOrElse(slot) { true }
            ) {
                1f
            } else {
                0f
            }
            if (abs(currentWet[slot] - wantedWet) >= WET_SETTLED_EPSILON) return false
        }
        for (slot in 0 until bandCount) {
            if (currentKinds[slot] != tuning.curve.kinds.getOrElse(slot) { FilterKind.BELL }) return false
            if (currentKeys[slot] != tuning.curve.slotKeys.getOrElse(slot) { -(slot + 1).toLong() }) return false
            if (currentEnabled[slot] != tuning.curve.enabled.getOrElse(slot) { true }) return false
            if (abs(currentGainDb[slot] - tuning.curve.gainsDb[slot]) >= SETTLED_DB) return false
            val targetQ = tuning.curve.qs.getOrElse(slot) { 0.707f }
            if (abs(ln(currentQ[slot].coerceAtLeast(MIN_Q)) - ln(targetQ.coerceAtLeast(MIN_Q))) >= SETTLED_RATIO) {
                return false
            }
            val targetHz = tuning.curve.frequenciesHz.getOrElse(slot) { 1_000f }
            if (abs(ln(currentFrequencyHz[slot].coerceAtLeast(MIN_HZ)) - ln(targetHz.coerceAtLeast(MIN_HZ))) >= SETTLED_RATIO) {
                return false
            }
        }
        return true
    }

    // ---- Coefficients ------------------------------------------------------

    private fun prepareSections(): Int {
        var active = 0
        for (slot in 0 until PeqLimits.MAX_BANDS) {
            // Run while audible (wet above zero — includes fading tails of
            // removed/disabled sections) or about to become audible (wet
            // rising, so state primes during the ramp). A flat bell/shelf
            // is the identity, so it only runs while its wet is moving.
            val audible = currentWet[slot] > WET_SETTLED_EPSILON || targetWet[slot] > 0f
            val shaping = audible &&
                (currentKinds[slot].shapesAtZeroGain ||
                    abs(currentGainDb[slot]) >= SETTLED_DB ||
                    currentWet[slot] < 1f - WET_SETTLED_EPSILON)
            if (shaping) {
                updateCoefficients(slot)
                activeSlots[active++] = slot
                running[slot] = true
            } else if (running[slot]) {
                clearState(slot)
                running[slot] = false
            }
        }
        return active
    }

    private fun updateCoefficients(slot: Int) {
        if (sampleRate <= 0) return
        val a = 10f.pow(currentGainDb[slot] / 40f)
        val q = currentQ[slot].coerceAtLeast(MIN_Q)
        val base = tan(Math.PI * usableFrequency(currentFrequencyHz[slot]) / sampleRate).toFloat()
        val g: Float
        val k: Float
        when (currentKinds[slot]) {
            FilterKind.BELL -> {
                g = base
                k = 1f / (q * a)
                mixInput[slot] = 1f
                mixBand[slot] = k * (a * a - 1f)
                mixLow[slot] = 0f
            }
            FilterKind.LOW_SHELF -> {
                g = base / sqrt(a)
                k = 1f / q
                mixInput[slot] = 1f
                mixBand[slot] = k * (a - 1f)
                mixLow[slot] = a * a - 1f
            }
            FilterKind.HIGH_SHELF -> {
                g = base * sqrt(a)
                k = 1f / q
                mixInput[slot] = a * a
                mixBand[slot] = k * (1f - a) * a
                mixLow[slot] = 1f - a * a
            }
            // The SVF's three outputs are low = v2, band = v1 and
            // high = input - k*v1 - v2; LP/HP/notch are plain mixes of them.
            // Gain is ignored, matching Equalizer APO semantics.
            FilterKind.LOW_PASS -> {
                g = base
                k = 1f / q
                mixInput[slot] = 0f
                mixBand[slot] = 0f
                mixLow[slot] = 1f
            }
            FilterKind.HIGH_PASS -> {
                g = base
                k = 1f / q
                mixInput[slot] = 1f
                mixBand[slot] = -k
                mixLow[slot] = -1f
            }
            FilterKind.NOTCH -> {
                g = base
                k = 1f / q
                mixInput[slot] = 1f
                mixBand[slot] = -k
                mixLow[slot] = 0f
            }
        }
        val d = 1f / (1f + g * (g + k))
        coeffA1[slot] = d
        coeffA2[slot] = g * d
        coeffA3[slot] = g * (g * d)
    }

    private fun usableFrequency(hz: Float): Float =
        hz.coerceIn(MIN_HZ, sampleRate * MAX_FREQUENCY_FRACTION)

    private fun prepareChannelGains() {
        val preamp = 10f.pow((currentPreampDb + currentUserPreampDb) / 20f)
        if (channelCount == 2) {
            channelGain[0] = preamp * min(1f, 1f - currentBalance)
            channelGain[1] = preamp * min(1f, 1f + currentBalance)
        } else {
            channelGain.fill(preamp)
        }
    }

    // ---- Filter ------------------------------------------------------------

    private fun section(slot: Int, channel: Int, input: Float): Float {
        val i = (channel * PeqLimits.MAX_BANDS + slot) * 2
        val ic1 = state[i]
        val ic2 = state[i + 1]
        val v3 = input - ic2
        val v1 = coeffA1[slot] * ic1 + coeffA2[slot] * v3
        val v2 = ic2 + coeffA2[slot] * ic1 + coeffA3[slot] * v3
        state[i] = 2f * v1 - ic1
        state[i + 1] = 2f * v2 - ic2
        val wetOut = mixInput[slot] * input + mixBand[slot] * v1 + mixLow[slot] * v2
        val wet = currentWet[slot]
        return if (wet >= 1f) wetOut else input + wet * (wetOut - input)
    }

    private fun clearState(slot: Int) {
        for (channel in 0 until channelCount) {
            val i = (channel * PeqLimits.MAX_BANDS + slot) * 2
            state[i] = 0f
            state[i + 1] = 0f
        }
    }

    private fun flushDenormals(active: Int) {
        for (index in 0 until active) {
            val slot = activeSlots[index]
            for (channel in 0 until channelCount) {
                val i = (channel * PeqLimits.MAX_BANDS + slot) * 2
                if (abs(state[i]) < DENORMAL_FLOOR) state[i] = 0f
                if (abs(state[i + 1]) < DENORMAL_FLOOR) state[i + 1] = 0f
            }
        }
    }

    companion object {
        private const val TAG = "BitChordEqualizer"

        private const val BYTES_PER_SAMPLE = 2

        /** Frames between coefficient updates. ~1.5 ms at 44.1 kHz. */
        private const val GLIDE_FRAMES = 64

        /** Per-sub-block glide fraction. ~18 ms time constant — a fast drag still tracks. */
        private const val GLIDE_RATE = 0.08f

        /** Wet/dry blend rate: a dip-and-swap completes in ~70 ms, click-free. */
        private const val WET_GLIDE_RATE = 0.14f

        /** Wet below this counts as dry; swaps happen here. */
        private const val WET_SWAP_EPSILON = 0.02f

        /** Wet within this of its target counts as arrived (and snaps exact). */
        private const val WET_SETTLED_EPSILON = 0.001f

        /** Below this a band is doing nothing anyone can hear, so it counts as flat. */
        private const val SETTLED_DB = 0.01f

        /** Same idea for the balance trim, where the scale is -1 to 1. */
        private const val SETTLED_BALANCE = 0.0005f

        /** Log-ratio below which a gliding Q/frequency counts as arrived. */
        private const val SETTLED_RATIO = 0.001f

        private const val MIN_Q = 0.05f
        private const val MIN_HZ = 10f

        /** Keeps `tan` away from its pole at Nyquist. */
        private const val MAX_FREQUENCY_FRACTION = 0.45f

        /** Safe noise floor threshold to prevent floating point denormals. */
        private const val DENORMAL_FLOOR = 1e-12f
    }
}
