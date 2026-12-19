package com.music.bitchord

import com.music.bitchord.playback.Surround3dMode
import com.music.bitchord.playback.Surround3dProcessor
import com.music.bitchord.playback.audio.AudioBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Behavioural tests for the Float32 3D Surround stage.
 *
 * Tolerances come from a Python replica of the same signal flow (mode
 * trims/widths tuned there first): full-scale stereo noise peaks at
 * 1.25-1.40 across modes/rates, a 50 Hz pure-side signal's side RMS drops
 * from 0.566 to 0.10-0.20, correlated material stays within ~+0.9 dB RMS.
 * Bounds below keep generous margin over those numbers while still failing
 * on a real regression (runaway feedback, lost bass anchor, stepped mix).
 * Signal generation uses Double; the processor itself is Float32-only.
 */
class Surround3dProcessorTest {

    /** Feeds [frames] through [processor] in 1024-frame blocks, collecting output. */
    private fun run(
        processor: Surround3dProcessor,
        frames: Int,
        channels: Int = 2,
        generate: (Int) -> FloatArray,
    ): FloatArray {
        val out = FloatArray(frames * channels)
        val block = AudioBlock(channelCount = channels, capacityFrames = 1024)
        var done = 0
        while (done < frames) {
            val chunk = minOf(1024, frames - done)
            block.reset(chunk)
            for (i in 0 until chunk) {
                val sample = generate(done + i)
                for (ch in 0 until channels) {
                    block.samples[i * channels + ch] = sample[ch]
                }
            }
            processor.process(block)
            System.arraycopy(block.samples, 0, out, done * channels, chunk * channels)
            done += chunk
        }
        return out
    }

    private fun sinePair(sampleRate: Int, hz: Double, amp: Double, phaseRight: Double = 0.0) =
        { frame: Int ->
            val t = 2.0 * PI * hz * frame / sampleRate
            floatArrayOf((amp * sin(t)).toFloat(), (amp * sin(t + phaseRight)).toFloat())
        }

    private fun peak(samples: FloatArray, fromSample: Int = 0): Float {
        var result = 0f
        for (i in fromSample until samples.size) {
            val v = abs(samples[i])
            if (v > result) result = v
        }
        return result
    }

    @Test
    fun `intensity zero and disabled are bit-clean dry and not shaping`() {
        val sampleRate = 48_000
        val gen = sinePair(sampleRate, 440.0, 0.8, phaseRight = 0.7)

        // Enabled at intensity 0: exact passthrough, limiter can park.
        val zero = Surround3dProcessor().apply {
            enabled = true
            intensity = 0f
            configure(sampleRate, 2)
        }
        assertFalse(zero.isShaping)
        val block = AudioBlock(channelCount = 2, capacityFrames = 256)
        block.reset(256)
        val expected = FloatArray(512)
        for (i in 0 until 256) {
            val s = gen(i)
            block.samples[i * 2] = s[0]
            block.samples[i * 2 + 1] = s[1]
            expected[i * 2] = s[0]
            expected[i * 2 + 1] = s[1]
        }
        assertFalse("settled intensity 0 must report unmodified", zero.process(block))
        for (i in expected.indices) {
            assertEquals("sample $i changed at intensity 0", expected[i], block.samples[i], 0f)
        }

        // Disabled (default intensity): same exactness.
        val off = Surround3dProcessor().apply { configure(sampleRate, 2) }
        assertFalse(off.isShaping)
        val out = run(off, sampleRate / 4, generate = gen)
        for (i in 0 until sampleRate / 4) {
            val s = gen(i)
            assertEquals(s[0], out[i * 2], 0f)
            assertEquals(s[1], out[i * 2 + 1], 0f)
        }
    }

    @Test
    fun `mono passes through unchanged even when enabled`() {
        val processor = Surround3dProcessor().apply {
            enabled = true
            intensity = 1f
            configure(48_000, 1)
        }
        assertFalse(processor.isShaping)
        val out = run(processor, 4_800, channels = 1) { frame ->
            floatArrayOf((0.9 * sin(2.0 * PI * 220.0 * frame / 48_000)).toFloat())
        }
        for (i in out.indices) {
            val expected = (0.9 * sin(2.0 * PI * 220.0 * i / 48_000)).toFloat()
            assertEquals(expected, out[i], 0f)
        }
    }

    @Test
    fun `bass side is anchored - low frequency side energy collapses`() {
        val sampleRate = 48_000
        for (mode in Surround3dMode.entries) {
            val processor = Surround3dProcessor().apply {
                this.mode = mode
                enabled = true
                intensity = 1f
                configure(sampleRate, 2)
            }
            // Pure side at 50 Hz: L = -R, input side RMS = 0.8/sqrt(2).
            val out = run(processor, sampleRate) { frame ->
                val s = (0.8 * sin(2.0 * PI * 50.0 * frame / sampleRate)).toFloat()
                floatArrayOf(s, -s)
            }
            var sideEnergy = 0.0
            var count = 0
            for (frame in sampleRate / 2 until sampleRate) {
                val side = (out[frame * 2] - out[frame * 2 + 1]) / 2f
                sideEnergy += side.toDouble() * side
                count++
            }
            val sideRms = sqrt(sideEnergy / count)
            assertTrue(
                "$mode bass side RMS $sideRms should be far under input 0.566",
                sideRms < 0.25,
            )
        }
    }

    @Test
    fun `NaN and Inf input resets state and recovers finite`() {
        val sampleRate = 48_000
        val processor = Surround3dProcessor().apply {
            enabled = true
            intensity = 1f
            configure(sampleRate, 2)
        }
        val gen = sinePair(sampleRate, 440.0, 0.8, phaseRight = 0.5)
        val out = run(processor, sampleRate) { frame ->
            when (frame) {
                in 4_800 until 4_900 -> floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY)
                9_600 -> floatArrayOf(Float.NEGATIVE_INFINITY, Float.NaN)
                else -> gen(frame)
            }
        }
        for (i in out.indices) {
            assertTrue("non-finite output at $i: ${out[i]}", out[i].isFinite())
        }
        // Signal is back at full strength well after the corrupt frames.
        var energy = 0.0
        for (frame in sampleRate * 3 / 4 until sampleRate) {
            energy += out[frame * 2].toDouble() * out[frame * 2]
        }
        val rms = sqrt(energy / (sampleRate / 4))
        assertTrue("recovered RMS $rms too low", rms > 0.2)
        assertTrue("peak after recovery unbounded", peak(out, sampleRate) < 1.5f)
    }

    @Test
    fun `peak stays bounded in every mode at 44_1 48 and 96 kHz`() {
        for (sampleRate in intArrayOf(44_100, 48_000, 96_000)) {
            for (mode in Surround3dMode.entries) {
                // Full-scale uncorrelated stereo noise (deterministic LCG).
                var state = 0x12345678
                fun nextNoise(): Float {
                    state = state * 1_664_525 + 1_013_904_223
                    return ((state ushr 8) and 0xFFFFFF) / 8_388_608f - 1f
                }
                val noiseProcessor = Surround3dProcessor().apply {
                    this.mode = mode
                    enabled = true
                    intensity = 1f
                    configure(sampleRate, 2)
                }
                val noiseOut = run(noiseProcessor, sampleRate) {
                    floatArrayOf(nextNoise(), nextNoise())
                }
                val noisePeak = peak(noiseOut)
                assertTrue(
                    "$mode @ $sampleRate noise peak $noisePeak exceeds bound",
                    noisePeak < 1.60f,
                )

                // Full-scale stereo sine with inter-channel phase offset.
                val sineProcessor = Surround3dProcessor().apply {
                    this.mode = mode
                    enabled = true
                    intensity = 1f
                    configure(sampleRate, 2)
                }
                val sineOut = run(
                    sineProcessor,
                    sampleRate,
                    generate = sinePair(sampleRate, 440.0, 0.99, phaseRight = PI / 3),
                )
                val sinePeak = peak(sineOut)
                assertTrue(
                    "$mode @ $sampleRate sine peak $sinePeak exceeds bound",
                    sinePeak < 1.50f,
                )
            }
        }
    }

    @Test
    fun `enable and disable ramps do not click`() {
        val sampleRate = 48_000
        val processor = Surround3dProcessor().apply {
            intensity = 1f
            configure(sampleRate, 2) // starts disabled, mix settled at 0
        }
        val gen = sinePair(sampleRate, 440.0, 0.8, phaseRight = 0.6)
        val dryFrames = sampleRate / 4
        val wetFrames = sampleRate / 2
        val tailFrames = sampleRate / 4

        val dry = run(processor, dryFrames, generate = gen)
        processor.enabled = true
        val wet = run(processor, wetFrames) { frame -> gen(dryFrames + frame) }
        processor.enabled = false
        val tail = run(processor, tailFrames) { frame -> gen(dryFrames + wetFrames + frame) }

        fun maxDelta(samples: FloatArray, channel: Int): Float {
            var result = 0f
            var previous = samples[channel]
            var i = 2 + channel
            while (i < samples.size) {
                val delta = abs(samples[i] - previous)
                if (delta > result) result = delta
                previous = samples[i]
                i += 2
            }
            return result
        }
        val dryDelta = maxOf(maxDelta(dry, 0), maxDelta(dry, 1))
        val wetDelta = maxOf(maxDelta(wet, 0), maxDelta(wet, 1))
        val tailDelta = maxOf(maxDelta(tail, 0), maxDelta(tail, 1))
        // A stepped mix would jump by the wet/dry difference in one sample
        // (an order of magnitude over the sine's own slope); the 80 ms ramp
        // keeps the slope within a small factor of dry.
        assertTrue("enable click: wet delta $wetDelta vs dry $dryDelta", wetDelta < dryDelta * 1.8f + 0.01f)
        assertTrue("disable click: tail delta $tailDelta vs dry $dryDelta", tailDelta < dryDelta * 1.8f + 0.01f)
        // And it really did shape while on, then settle back to exact dry.
        assertFalse(processor.isShaping)
        val settled = run(processor, 1024) { frame -> gen(frame) }
        for (i in 0 until 1024) {
            val s = gen(i)
            assertEquals(s[0], settled[i * 2], 0f)
            assertEquals(s[1], settled[i * 2 + 1], 0f)
        }
    }

    @Test
    fun `mode intensity and anchor changes glide without blowing up`() {
        val sampleRate = 48_000
        val processor = Surround3dProcessor().apply {
            enabled = true
            intensity = 1f
            configure(sampleRate, 2)
        }
        var state = 0x0BADF00D
        fun nextNoise(): Float {
            state = state * 1_664_525 + 1_013_904_223
            return ((state ushr 8) and 0xFFFFFF) / 8_388_608f - 1f
        }
        var worst = 0f
        for (mode in Surround3dMode.entries) {
            processor.mode = mode
            processor.centerAnchor = mode != Surround3dMode.CONCERT
            processor.intensity = if (mode == Surround3dMode.CINEMA) 0.4f else 1f
            val out = run(processor, sampleRate / 4) { floatArrayOf(nextNoise(), nextNoise()) }
            for (v in out) assertTrue("non-finite during glide", v.isFinite())
            worst = maxOf(worst, peak(out))
        }
        assertTrue("peak during parameter glides $worst exceeds bound", worst < 1.70f)
    }

    @Test
    fun `isShaping tracks ramp-out so the limiter stays engaged until settled`() {
        val sampleRate = 48_000
        val processor = Surround3dProcessor().apply {
            enabled = true
            intensity = 0.8f
            configure(sampleRate, 2)
        }
        assertTrue(processor.isShaping)
        val gen = sinePair(sampleRate, 330.0, 0.5)
        run(processor, sampleRate / 4, generate = gen)
        processor.enabled = false
        // One small block into the 80 ms ramp-out: still shaping.
        run(processor, 512, generate = gen)
        assertTrue("still shaping during ramp-out", processor.isShaping)
        // Well past the ramp: settled, limiter may park.
        run(processor, sampleRate / 4, generate = gen)
        assertFalse(processor.isShaping)
    }
}
