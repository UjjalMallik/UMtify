package com.music.bitchord.playback.audio

import kotlin.math.PI
import kotlin.math.cos

/**
 * Per-player, sample-accurate fade gain — the last stage of [DspChain].
 *
 * Replaces two older mechanisms (Phase 3, audit M1/M2):
 *  - timer-stepped `ExoPlayer.volume` writes from the crossfade ticker
 *    (30 ms steps, applied at the speaker), and
 *  - the process-global `PlaybackFadeController` singleton that both
 *    players' chains shared for pause/resume, with a hard-coded 48 kHz
 *    assumption and write-ahead timing.
 *
 * Each player owns one instance, so the two sides of a crossfade — and a
 * pause fade on the session player — can never fight over shared state.
 * Ramps are raised-cosine, evaluated per frame at the stream's real sample
 * rate.
 *
 * ## Two ways to drive it
 *
 * [setTargetGain] is an immediate ramp in the sample domain: pause, resume,
 * bail-outs. It starts on the next block the chain processes. Because the
 * chain runs ahead of the speaker (the sink buffer), an immediate ramp is
 * heard one buffer-lead later than it is issued; for pause/resume the
 * service already waits out the fade plus a drain before committing, so
 * that is accounted for there.
 *
 * [scheduleCurve] is a gain curve in *media time*: gain is a pure function
 * of each frame's presentation timestamp, supplied by the sink. That is
 * what a crossfade needs. The standby player fills its whole output buffer
 * while it waits to fade in, so a sample-domain ramp issued at fade start
 * would leave those pre-written seconds at whatever gain they were written
 * with (silence, if the standby was snapped to zero). A media-time curve
 * scheduled before `prepare()` gives every pre-written frame the gain its
 * position in the blend calls for, however far ahead it was written.
 *
 * Commands are published through a generation counter and adopted on the
 * audio thread at the next block; no locks, no allocation in [process].
 * Bit-Perfect mode never reaches here — [DspChain] bypasses the whole
 * chain and forces this gain to unity.
 */
class FadeGainProcessor {

    private var sampleRate = 0
    private var channelCount = 0

    /** Gain applied to the most recent frame. Written on the audio thread. */
    @Volatile
    var currentGain: Float = 1f
        private set

    /** Where an immediate ramp is heading (or the scheduled curve's end). */
    @Volatile
    var targetGain: Float = 1f
        private set

    // ---- Command publication (any thread -> audio thread) ------------------

    @Volatile
    private var commandGeneration = 0
    private var seenGeneration = 0

    @Volatile
    private var pendingSnap = false

    @Volatile
    private var pendingTarget = 1f

    @Volatile
    private var pendingDurationMs = 0L

    @Volatile
    private var pendingSchedule: Schedule? = null

    private class Schedule(
        val startUs: Long,
        val durationUs: Long,
        val curve: (Float) -> Float,
    )

    // ---- Audio-thread state -------------------------------------------------

    private var rampStartGain = 1f
    private var rampTotalSamples = 0L
    private var rampElapsedSamples = 0L
    private var schedule: Schedule? = null

    fun configure(sampleRate: Int, channelCount: Int) {
        this.sampleRate = sampleRate
        this.channelCount = channelCount
    }

    /** Ramps to [gain] over [durationMs] of audio, from wherever the gain is now. */
    fun setTargetGain(gain: Float, durationMs: Long) {
        pendingSchedule = null
        pendingSnap = false
        pendingTarget = gain.coerceIn(0f, 1f)
        pendingDurationMs = durationMs.coerceAtLeast(0L)
        targetGain = pendingTarget
        commandGeneration++
    }

    /** Jumps to [gain] on the next processed block, cancelling any ramp or schedule. */
    fun snapTo(gain: Float) {
        pendingSchedule = null
        pendingSnap = true
        pendingTarget = gain.coerceIn(0f, 1f)
        pendingDurationMs = 0L
        targetGain = pendingTarget
        commandGeneration++
    }

    /**
     * Schedules [curve] over media time: at [startUs] the gain is
     * `curve(0)`, at `startUs + durationUs` it is `curve(1)`, and it holds
     * the end value afterwards. Re-scheduling with a refined duration is
     * safe — gain stays a function of media time, so the change is a small
     * correction, not a step.
     */
    fun scheduleCurve(startUs: Long, durationUs: Long, curve: (Float) -> Float) {
        pendingSchedule = Schedule(startUs, durationUs.coerceAtLeast(1L), curve)
        pendingSnap = false
        targetGain = curve(1f).coerceIn(0f, 1f)
        commandGeneration++
    }

    /** True while this stage is doing anything other than passing unity. */
    val isActive: Boolean
        get() = currentGain != 1f || targetGain != 1f || schedule != null || pendingSchedule != null

    /**
     * Applies the fade to [block] in place. [blockStartUs] is the media
     * timestamp of the block's first frame, or [TIME_UNSET] when the sink
     * has none (unit tests, legacy paths) — a scheduled curve then holds
     * its current gain rather than guessing.
     *
     * @return true if any sample was scaled (gain != 1 or ramping), which
     *   is what marks the block DSP-modified for dithering.
     */
    fun process(block: AudioBlock, blockStartUs: Long = TIME_UNSET): Boolean {
        adoptCommand()
        val frames = block.frameCount
        if (frames == 0 || channelCount < 1) return false
        val channels = block.channelCount
        val samples = block.samples

        val activeSchedule = schedule
        if (activeSchedule != null && blockStartUs != TIME_UNSET && sampleRate > 0) {
            val usPerFrame = 1_000_000.0 / sampleRate
            var modified = false
            var index = 0
            for (frame in 0 until frames) {
                val t = ((blockStartUs + frame * usPerFrame - activeSchedule.startUs) /
                    activeSchedule.durationUs).toFloat().coerceIn(0f, 1f)
                val gain = activeSchedule.curve(t).coerceIn(0f, 1f)
                currentGain = gain
                if (gain != 1f) {
                    modified = true
                    for (ch in 0 until channels) samples[index + ch] *= gain
                }
                index += channels
            }
            if (blockStartUs + frames * usPerFrame >= activeSchedule.startUs + activeSchedule.durationUs) {
                // Curve finished: settle at its end value and drop the schedule.
                schedule = null
                rampStartGain = currentGain
                rampTotalSamples = 0L
                rampElapsedSamples = 0L
            }
            return modified
        }

        if (rampTotalSamples <= 0L) {
            val gain = currentGain
            if (gain == 1f) return false
            for (i in 0 until frames * channels) samples[i] *= gain
            return true
        }

        var modified = false
        var index = 0
        for (frame in 0 until frames) {
            rampElapsedSamples++
            val progress = (rampElapsedSamples.toDouble() / rampTotalSamples).coerceAtMost(1.0)
            val sCurve = 0.5 - 0.5 * cos(PI * progress)
            val gain = (rampStartGain + (targetGain - rampStartGain) * sCurve).toFloat()
            currentGain = gain
            if (gain != 1f) {
                modified = true
                for (ch in 0 until channels) samples[index + ch] *= gain
            } else if (rampStartGain != 1f || targetGain != 1f) {
                modified = true
            }
            index += channels
            if (progress >= 1.0) {
                rampTotalSamples = 0L
                currentGain = targetGain
                // Remaining frames sit at the settled gain.
                if (targetGain != 1f && frame + 1 < frames) {
                    modified = true
                    for (i in index until frames * channels) samples[i] *= targetGain
                }
                break
            }
        }
        return modified
    }

    private fun adoptCommand() {
        val generation = commandGeneration
        if (generation == seenGeneration) return
        seenGeneration = generation
        val newSchedule = pendingSchedule
        if (newSchedule != null) {
            pendingSchedule = null
            schedule = newSchedule
            rampTotalSamples = 0L
            return
        }
        schedule = null
        if (pendingSnap || pendingDurationMs <= 0L || sampleRate <= 0) {
            currentGain = pendingTarget
            rampStartGain = pendingTarget
            rampTotalSamples = 0L
            rampElapsedSamples = 0L
            return
        }
        // Retargeting mid-ramp starts from the gain actually reached, so a
        // reversed fade never steps.
        rampStartGain = currentGain
        rampTotalSamples = (pendingDurationMs * sampleRate / 1000L).coerceAtLeast(1L)
        rampElapsedSamples = 0L
    }

    /**
     * Seek / discontinuity: continuity is already broken, so settle at the
     * target rather than finishing a ramp across the jump. A scheduled
     * media-time curve survives — it is still the right gain for wherever
     * the playhead lands inside it.
     */
    fun flush() {
        if (schedule == null && pendingSchedule == null) {
            currentGain = targetGain
            rampStartGain = targetGain
            rampTotalSamples = 0L
            rampElapsedSamples = 0L
        }
    }

    fun reset() {
        schedule = null
        pendingSchedule = null
        currentGain = 1f
        targetGain = 1f
        rampStartGain = 1f
        rampTotalSamples = 0L
        rampElapsedSamples = 0L
        sampleRate = 0
        channelCount = 0
    }

    companion object {
        /** Mirrors Media3's `C.TIME_UNSET` without depending on it here. */
        const val TIME_UNSET: Long = Long.MIN_VALUE + 1
    }
}
