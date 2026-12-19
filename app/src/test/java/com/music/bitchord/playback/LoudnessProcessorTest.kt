package com.music.bitchord.playback

import com.music.bitchord.playback.audio.AudioBlock
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class LoudnessProcessorTest {

    private val sampleRate = 44_100

    private fun sine(amplitude: Float, frames: Int = 4096): AudioBlock {
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (f in 0 until frames) {
            val v = amplitude * sin(2.0 * PI * 440.0 * f / sampleRate).toFloat()
            block.samples[f * 2] = v
            block.samples[f * 2 + 1] = v
        }
        block.setFrameCount(frames)
        return block
    }

    private fun processor(gains: Map<String, Float>) = LoudnessProcessor().apply {
        gainFor = { gains[it] ?: 1f }
        configure(sampleRate, 2)
    }

    /** Sine at an exact frequency/phase, continuous across blocks via [startFrame]. */
    private fun sineAt(
        frequencyHz: Double,
        phase: Double,
        amplitude: Float,
        frames: Int = 4096,
        startFrame: Int = 0,
    ): AudioBlock {
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (f in 0 until frames) {
            val v = amplitude *
                sin(2.0 * PI * frequencyHz * (startFrame + f) / sampleRate + phase).toFloat()
            block.samples[f * 2] = v
            block.samples[f * 2 + 1] = v
        }
        block.setFrameCount(frames)
        return block
    }

    private fun peak(block: AudioBlock, fromFrame: Int = 0): Float {
        var p = 0f
        for (i in fromFrame * 2 until block.sampleCount) p = maxOf(p, abs(block.samples[i]))
        return p
    }

    @Test
    fun unityGainLeavesSamplesBitExact() {
        val block = sine(0.9f)
        val before = block.samples.copyOf()
        processor(emptyMap()).apply { track("a", null) }.process(block)
        assertArrayEquals(before, block.samples, 0f)
    }

    @Test
    fun attenuationIsAppliedFromTheFirstSampleOfATrack() {
        val block = sine(0.8f)
        processor(mapOf("a" to 0.5f)).apply { track("a", null) }.process(block)
        assertEquals(0.4f, peak(block), 0.01f)
    }

    @Test
    fun boostNeverPassesFullScale() {
        val block = sine(0.95f)
        processor(mapOf("a" to 1.41f)).apply { track("a", null) }.process(block)
        assertTrue("peak ${peak(block)}", peak(block) <= 1f)
    }

    @Test
    fun blendTrimIsAPlainGainThatNeverReshapesLoudTracks() {
        // The midpoint of a blend: trim 1/sqrt(1.414).
        val trim = 1f / kotlin.math.sqrt(1.4142135f)
        val proc = processor(emptyMap()).apply { track("a", null) }
        proc.setBlendTrim(trim)
        proc.process(sine(0.98f))
        val block = sine(0.98f)
        val before = block.samples.copyOf()
        proc.process(block)
        // Every sample scaled by the same factor: no limiting, no distortion.
        for (i in 0 until block.sampleCount) {
            assertEquals(before[i] * trim, block.samples[i], 1e-4f)
        }
    }

    @Test
    fun fsQuarterSineAtFullScaleTruePeakIsLimitedBelowCeiling() {
        // 11.025 kHz at 44.1 kHz, phase 45 degrees: every sample sits
        // at +-0.707 of a full-scale sine whose true peak is 1.0
        // (0 dBTP). A sample-peak or Catmull-Rom detector reads this
        // as legal (0.71 / 0.81) and never limits; the 4x FIR detector
        // must engage and hold the output under the -1 dBTP ceiling,
        // i.e. output samples under CEILING * 0.707.
        val proc = processor(emptyMap()).apply {
            track("a", null)
            engageLimiter = true
        }
        var block = sineAt(11_025.0, PI / 4, amplitude = 1f)
        assertEquals(0.7071f, peak(block), 0.001f)
        repeat(4) { iteration ->
            block = sineAt(11_025.0, PI / 4, amplitude = 1f, startFrame = iteration * 4096)
            proc.process(block)
        }
        val outputPeak = peak(block, fromFrame = 512)
        assertTrue(
            "fs/4 output sample peak $outputPeak implies true peak over ceiling",
            outputPeak <= LoudnessProcessor.CEILING * 0.7071f + 0.005f,
        )
        assertTrue(
            "limiter must engage on inter-sample peak (GR ${proc.gainReduction})",
            proc.gainReduction < 0.9f,
        )
    }

    @Test
    fun fsQuarterSineAtCeilingTruePeakStaysBelowCeiling() {
        // True peak exactly at the ceiling, phase chosen so the peak
        // falls between oversampled grid points (worst case for a 4x
        // detector): output must stay under -1 dBTP, not a hair over.
        val phase = PI / 2 - PI / 16
        val proc = processor(emptyMap()).apply {
            track("a", null)
            engageLimiter = true
        }
        var block = sineAt(11_025.0, phase, amplitude = LoudnessProcessor.CEILING)
        val inputPeak = peak(block)
        repeat(4) { iteration ->
            block = sineAt(
                11_025.0,
                phase,
                amplitude = LoudnessProcessor.CEILING,
                startFrame = iteration * 4096,
            )
            proc.process(block)
        }
        val outputPeak = peak(block, fromFrame = 512)
        assertTrue(
            "at-ceiling fs/4 output peak $outputPeak vs input $inputPeak",
            outputPeak < inputPeak && outputPeak <= LoudnessProcessor.CEILING,
        )
    }

    @Test
    fun limiterEngageAndDisengageDoNotClick() {
        // Parked -> engaged -> parked on a continuous 100 Hz sine. The
        // old hard switch repeated/skipped 1.5 ms of audio (a jump of
        // ~0.79 here); the delay crossfade keeps sample-to-sample
        // deltas near the sine's own steady delta (~0.013).
        val proc = processor(emptyMap()).apply { track("a", null) }
        val framesPerBlock = 8192
        val outputs = ArrayList<Float>()
        var start = 0
        fun runBlock(engage: Boolean) {
            proc.engageLimiter = engage
            val block = sineAt(100.0, 0.7, amplitude = 0.9f, frames = framesPerBlock, startFrame = start)
            proc.process(block)
            for (f in 0 until framesPerBlock) outputs.add(block.samples[f * 2])
            start += framesPerBlock
        }
        runBlock(engage = false)
        runBlock(engage = true)
        runBlock(engage = false)
        val steadyDelta = 0.9f * (2.0 * PI * 100.0 / sampleRate).toFloat()
        for (switchFrame in listOf(framesPerBlock, framesPerBlock * 2)) {
            var maxDelta = 0f
            for (i in switchFrame - 5 until switchFrame + 500) {
                maxDelta = maxOf(maxDelta, abs(outputs[i + 1] - outputs[i]))
            }
            assertTrue(
                "delta $maxDelta at frame $switchFrame vs steady $steadyDelta",
                maxDelta <= steadyDelta * 2.5f,
            )
        }
    }

    @Test
    fun blendTrimGlidesDownFastAndSmoothly() {
        // Downward trim lag is what lets a blend sum over full scale:
        // 10 ms after the target drops to the midpoint trim it must be
        // most of the way there (the old symmetric 40 ms glide was
        // still at ~0.94), without stepping on the first sample.
        val proc = processor(emptyMap()).apply { track("a", null) }
        fun dcBlock(frames: Int): AudioBlock {
            val block = AudioBlock(channelCount = 2, capacityFrames = frames)
            block.samples.fill(1f)
            block.setFrameCount(frames)
            return block
        }
        proc.process(dcBlock(4096))
        proc.setBlendTrim(0.7071f)
        val block = dcBlock(441) // 10 ms
        proc.process(block)
        assertTrue("trim must not step: first ${block.samples[0]}", block.samples[0] > 0.98f)
        val last = block.samples[(441 - 1) * 2]
        assertTrue("trim after 10 ms $last must approach 0.7071", last < 0.73f)
    }

    @Test
    fun gaplessBoundarySwitchesToTheNextTracksGain() {
        val proc = processor(mapOf("a" to 0.5f, "b" to 0.25f)).apply { track("a", "b") }
        proc.process(sine(0.8f))
        proc.onStreamBoundary()
        val block = sine(0.8f)
        proc.process(block)
        assertEquals(0.2f, peak(block), 0.01f)
    }

    @Test
    fun lateFigureGlidesInRatherThanStepping() {
        val gains = mutableMapOf<String, Float>()
        val proc = LoudnessProcessor().apply {
            gainFor = { gains[it] ?: 1f }
            configure(sampleRate, 2)
            track("a", null)
        }
        proc.process(sine(0.8f))
        gains["a"] = 0.5f
        val block = sine(0.8f)
        proc.process(block)
        // The first quarter-cycle still peaks near the old level...
        assertTrue(peak(block, fromFrame = 0).let { it > 0.7f })
        // ...and a few time constants later it has arrived at the new one.
        val settled = sine(0.8f)
        proc.process(settled)
        assertEquals(0.4f, peak(settled, fromFrame = 3000), 0.01f)
    }
}
