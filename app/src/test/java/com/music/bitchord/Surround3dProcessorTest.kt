package com.music.bitchord

import com.music.bitchord.playback.Surround3dMode
import com.music.bitchord.playback.Surround3dPhase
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

    // ---- Moving modes (Orbit / Wave Drift / Twin Wave) ----
    // Tolerances from the Python replica: Orbit balance swings +-0.47
    // (anchor off) / +-0.33 (anchor on), Wave +0.31/-0.39, Twin at 440 Hz
    // +-0.42..0.46, Twin 800 Hz +0.50 vs 6 kHz -0.17 vs 60 Hz |balance|
    // <= 0.043, full-cycle noise peaks <= 1.52. Bounds keep margin.
    // Phase-sensitive tests reset the shared phase first so the LFO
    // starts at phase 0 (centre, moving right) deterministically.

    private val movingModes = listOf(
        Surround3dMode.ORBIT_8D,
        Surround3dMode.WAVE_DRIFT,
        Surround3dMode.TWIN_WAVE,
    )

    /** Per-window (leftRms, rightRms) over [windowFrames]-frame windows. */
    private fun windowRms(out: FloatArray, windowFrames: Int): List<Pair<Double, Double>> {
        val result = mutableListOf<Pair<Double, Double>>()
        var start = 0
        while (start + windowFrames <= out.size / 2) {
            var leftEnergy = 0.0
            var rightEnergy = 0.0
            for (frame in start until start + windowFrames) {
                leftEnergy += out[frame * 2].toDouble() * out[frame * 2]
                rightEnergy += out[frame * 2 + 1].toDouble() * out[frame * 2 + 1]
            }
            result += sqrt(leftEnergy / windowFrames) to sqrt(rightEnergy / windowFrames)
            start += windowFrames
        }
        return result
    }

    private fun balances(windows: List<Pair<Double, Double>>): List<Double> =
        windows.map { (left, right) -> (right - left) / (right + left) }

    private fun movingProcessor(
        mode: Surround3dMode,
        sampleRate: Int = 48_000,
        anchor: Boolean = false,
    ) = Surround3dProcessor().apply {
        this.mode = mode
        enabled = true
        intensity = 1f
        centerAnchor = anchor
        speedSeconds = Surround3dProcessor.MIN_SPEED_SECONDS // 6 s cycle
        configure(sampleRate, 2)
    }

    @Test
    fun `moving modes at intensity zero and mono are bit-clean dry`() {
        val sampleRate = 48_000
        val gen = sinePair(sampleRate, 440.0, 0.8, phaseRight = 0.7)
        for (mode in movingModes) {
            val zero = Surround3dProcessor().apply {
                this.mode = mode
                enabled = true
                intensity = 0f
                configure(sampleRate, 2)
            }
            assertFalse("$mode shaping at intensity 0", zero.isShaping)
            val out = run(zero, sampleRate / 4, generate = gen)
            for (i in 0 until sampleRate / 4) {
                val s = gen(i)
                assertEquals("$mode L changed at intensity 0", s[0], out[i * 2], 0f)
                assertEquals("$mode R changed at intensity 0", s[1], out[i * 2 + 1], 0f)
            }

            val mono = Surround3dProcessor().apply {
                this.mode = mode
                enabled = true
                intensity = 1f
                configure(sampleRate, 1)
            }
            assertFalse("$mode shaping mono", mono.isShaping)
            val monoOut = run(mono, 4_800, channels = 1) { frame ->
                floatArrayOf((0.9 * sin(2.0 * PI * 220.0 * frame / sampleRate)).toFloat())
            }
            for (i in monoOut.indices) {
                val expected = (0.9 * sin(2.0 * PI * 220.0 * i / sampleRate)).toFloat()
                assertEquals("$mode mono sample $i changed", expected, monoOut[i], 0f)
            }
        }
    }

    @Test
    fun `orbit LFO moves L R energy smoothly over a full cycle`() {
        Surround3dPhase.reset()
        try {
            val sampleRate = 48_000
            val processor = movingProcessor(Surround3dMode.ORBIT_8D, sampleRate)
            // Centre sine: all movement is the LFO's doing. 6 s = 1 cycle.
            val out = run(processor, sampleRate * 6, generate = sinePair(sampleRate, 440.0, 0.7))
            val windows = windowRms(out, sampleRate / 4)
            val balance = balances(windows)
            assertEquals(24, balance.size)
            // Starts centred, swings right then left, returns toward centre.
            assertTrue("starts near centre: ${balance.first()}", abs(balance.first()) < 0.15)
            assertTrue("right swing ${balance.max()}", balance.max() > 0.35)
            assertTrue("left swing ${balance.min()}", balance.min() < -0.35)
            val rightPeakWindow = balance.indexOf(balance.max())
            val leftPeakWindow = balance.indexOf(balance.min())
            assertTrue("right peak window $rightPeakWindow", rightPeakWindow in 4..8)
            assertTrue("left peak window $leftPeakWindow", leftPeakWindow in 16..20)
            // Smooth: no window-to-window jump (a stepped LFO would leap).
            for (i in 1 until balance.size) {
                assertTrue(
                    "balance jump at window $i: ${balance[i - 1]} -> ${balance[i]}",
                    abs(balance[i] - balance[i - 1]) < 0.20,
                )
            }
            // Each ear's energy really travels: max/min window RMS ratio.
            val leftRatio = windows.maxOf { it.first } / windows.minOf { it.first }
            val rightRatio = windows.maxOf { it.second } / windows.minOf { it.second }
            assertTrue("left energy ratio $leftRatio", leftRatio > 1.8)
            assertTrue("right energy ratio $rightRatio", rightRatio > 1.8)
            // One full cycle elapsed: phase back at the cycle boundary
            // (just under 1 or wrapped to just over 0).
            val phase = processor.phaseCycles
            assertTrue("phase after cycle $phase", phase < 0.02 || phase > 0.98)
        } finally {
            Surround3dPhase.reset()
        }
    }

    @Test
    fun `wave drift and twin wave LFOs swing the balance both ways`() {
        val sampleRate = 48_000
        val thresholds = mapOf(
            Surround3dMode.WAVE_DRIFT to (0.22 to -0.28),
            Surround3dMode.TWIN_WAVE to (0.30 to -0.32),
        )
        for ((mode, bounds) in thresholds) {
            Surround3dPhase.reset()
            try {
                val processor = movingProcessor(mode, sampleRate)
                val out = run(processor, sampleRate * 6, generate = sinePair(sampleRate, 440.0, 0.7))
                val balance = balances(windowRms(out, sampleRate / 4))
                assertTrue("$mode right swing ${balance.max()}", balance.max() > bounds.first)
                assertTrue("$mode left swing ${balance.min()}", balance.min() < bounds.second)
                for (i in 1 until balance.size) {
                    assertTrue(
                        "$mode balance jump at window $i",
                        abs(balance[i] - balance[i - 1]) < 0.20,
                    )
                }
            } finally {
                Surround3dPhase.reset()
            }
        }
    }

    @Test
    fun `twin wave highs move opposite mids and bass stays centred`() {
        val sampleRate = 48_000
        // Window 5-6 of 0.25 s windows at 6 s/cycle is phase ~0.25:
        // mids panned hardest right, so highs must lean left, bass neither.
        fun balanceAt(hz: Double): List<Double> {
            Surround3dPhase.reset()
            try {
                val processor = movingProcessor(Surround3dMode.TWIN_WAVE, sampleRate)
                val out = run(processor, sampleRate * 3, generate = sinePair(sampleRate, hz, 0.7))
                return balances(windowRms(out, sampleRate / 4))
            } finally {
                Surround3dPhase.reset()
            }
        }
        val mids = balanceAt(800.0)
        val highs = balanceAt(6_000.0)
        val bass = balanceAt(60.0)
        assertTrue("mids lean right at phase .25: ${mids[5]}", mids[5] > 0.35)
        assertTrue("highs lean left at phase .25: ${highs[5]}", highs[5] < -0.10)
        for ((i, b) in bass.withIndex()) {
            assertTrue("bass balance window $i = $b should stay centred", abs(b) < 0.10)
        }
    }

    @Test
    fun `center anchor softens orbit excursion under centre energy`() {
        val sampleRate = 48_000
        fun maxBalance(anchor: Boolean): Double {
            Surround3dPhase.reset()
            try {
                val processor = movingProcessor(Surround3dMode.ORBIT_8D, sampleRate, anchor)
                val out = run(processor, sampleRate * 6, generate = sinePair(sampleRate, 440.0, 0.7))
                return balances(windowRms(out, sampleRate / 4)).maxOf { abs(it) }
            } finally {
                Surround3dPhase.reset()
            }
        }
        val unanchored = maxBalance(anchor = false)
        val anchored = maxBalance(anchor = true)
        assertTrue("anchored $anchored vs unanchored $unanchored", anchored < unanchored - 0.06)
        assertTrue("anchored still moves: $anchored", anchored > 0.20)
    }

    @Test
    fun `incoming processor adopts shared phase for crossfade`() {
        Surround3dPhase.reset()
        try {
            val sampleRate = 48_000
            val gen = sinePair(sampleRate, 440.0, 0.7)
            val outgoing = movingProcessor(Surround3dMode.ORBIT_8D, sampleRate)
            run(outgoing, sampleRate * 2, generate = gen) // 1/3 of a 6 s cycle
            assertTrue(
                "outgoing phase ${outgoing.phaseCycles}",
                abs(outgoing.phaseCycles - 1.0 / 3.0) < 0.01,
            )
            // Incoming starts shaping (first block): adopts outgoing phase
            // automatically, no service call needed.
            val incoming = movingProcessor(Surround3dMode.ORBIT_8D, sampleRate)
            run(incoming, 1024, generate = gen)
            run(outgoing, 1024, generate = gen)
            val phaseDiff = abs(incoming.phaseCycles - outgoing.phaseCycles)
            assertTrue("crossfade phase diff $phaseDiff cycles", phaseDiff < 0.001)
            // Explicit sync is also available and reports adoption.
            val third = movingProcessor(Surround3dMode.ORBIT_8D, sampleRate)
            assertTrue(third.syncPhaseFromShared())
            assertTrue(
                "explicit sync phase ${third.phaseCycles}",
                abs(third.phaseCycles - outgoing.phaseCycles) < 0.01,
            )
        } finally {
            Surround3dPhase.reset()
        }
    }

    @Test
    fun `speedSeconds coerces and changing it never jumps phase`() {
        Surround3dPhase.reset()
        try {
            val sampleRate = 48_000
            val processor = movingProcessor(Surround3dMode.WAVE_DRIFT, sampleRate)
            processor.speedSeconds = 2f
            assertEquals(Surround3dProcessor.MIN_SPEED_SECONDS, processor.speedSeconds, 0f)
            processor.speedSeconds = 30f
            assertEquals(Surround3dProcessor.MAX_SPEED_SECONDS, processor.speedSeconds, 0f)
            processor.speedSeconds = Float.NaN
            assertEquals(Surround3dProcessor.DEFAULT_SPEED_SECONDS, processor.speedSeconds, 0f)

            val gen = sinePair(sampleRate, 440.0, 0.7)
            processor.speedSeconds = 6f
            run(processor, sampleRate, generate = gen)
            val before = processor.phaseCycles
            processor.speedSeconds = 20f
            run(processor, 1024, generate = gen)
            val advanced = processor.phaseCycles - before
            // One 1024-frame block at 20 s/cycle: tiny forward step, no jump.
            assertTrue("phase advance on speed change $advanced", advanced in 0.0..0.01)
        } finally {
            Surround3dPhase.reset()
        }
    }

    @Test
    fun `moving modes recover finite from NaN and Inf`() {
        val sampleRate = 48_000
        for (mode in movingModes) {
            Surround3dPhase.reset()
            try {
                val processor = movingProcessor(mode, sampleRate, anchor = true)
                val gen = sinePair(sampleRate, 440.0, 0.8, phaseRight = 0.5)
                val out = run(processor, sampleRate) { frame ->
                    when (frame) {
                        in 4_800 until 4_900 -> floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY)
                        9_600 -> floatArrayOf(Float.NEGATIVE_INFINITY, Float.NaN)
                        else -> gen(frame)
                    }
                }
                for (i in out.indices) {
                    assertTrue("$mode non-finite output at $i: ${out[i]}", out[i].isFinite())
                }
                var energy = 0.0
                for (frame in sampleRate * 3 / 4 until sampleRate) {
                    energy += out[frame * 2].toDouble() * out[frame * 2]
                }
                val rms = sqrt(energy / (sampleRate / 4))
                assertTrue("$mode recovered RMS $rms too low", rms > 0.2)
                assertTrue("$mode peak after recovery unbounded", peak(out, sampleRate) < 1.6f)
            } finally {
                Surround3dPhase.reset()
            }
        }
    }
}
