package com.music.bitchord.playback.audio

import com.music.bitchord.playback.EqCurve
import com.music.bitchord.playback.EqLayout
import com.music.bitchord.playback.LoudnessProcessor
import com.music.bitchord.playback.blendHeadroomTrim
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase 3 (audit H1/H3/H4/H5, M1/M2): Clarity before the final limiter,
 * lookahead true-peak ceiling, TPDF dither vs idle bit-exactness, and
 * per-player sample-accurate fades.
 */
class Phase3DspTest {

    private val sampleRate = 48_000
    private var clarityWasEnabled = true

    @Before
    fun saveClarity() {
        clarityWasEnabled = StudioMasterClarityController.enabled
    }

    @After
    fun restoreClarity() {
        StudioMasterClarityController.enabled = clarityWasEnabled
    }

    /** A loud, dense master: several partials, peak normalized to [peak]. */
    private fun loudMaster(frames: Int, peak: Float = 0.99f, phaseOffset: Double = 0.0): AudioBlock {
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        var max = 0.0
        val raw = DoubleArray(frames)
        for (f in 0 until frames) {
            val t = f.toDouble() / sampleRate
            var v = 0.55 * sin(2 * PI * 60 * t + phaseOffset) +
                0.35 * sin(2 * PI * 220 * t + 0.7 + phaseOffset) +
                0.30 * sin(2 * PI * 1000 * t + 1.3 + phaseOffset) +
                0.25 * sin(2 * PI * 3200 * t + 2.1 + phaseOffset) +
                0.20 * sin(2 * PI * 6500 * t + 0.4 + phaseOffset) +
                0.15 * sin(2 * PI * 9500 * t + 1.9 + phaseOffset)
            // Soft saturation, like a limited master: peak 0.99, RMS ~0.47
            // (crest factor ~6.5 dB, a genuinely loud master).
            v = kotlin.math.tanh(v * 0.9)
            raw[f] = v
            if (abs(v) > max) max = abs(v)
        }
        val scale = peak / max
        for (f in 0 until frames) {
            val v = (raw[f] * scale).toFloat()
            block.samples[f * 2] = v
            block.samples[f * 2 + 1] = v
        }
        block.reset(frames)
        return block
    }

    private fun peakOf(block: AudioBlock, fromFrame: Int = 0): Float {
        var p = 0f
        for (i in fromFrame * block.channelCount until block.sampleCount) {
            p = maxOf(p, abs(block.samples[i]))
        }
        return p
    }

    private fun rmsOf(block: AudioBlock, fromFrame: Int = 0): Double {
        var sum = 0.0
        var n = 0
        for (i in fromFrame * block.channelCount until block.sampleCount) {
            sum += block.samples[i].toDouble() * block.samples[i]
            n++
        }
        return sqrt(sum / n)
    }

    private fun defaultChain(clarityOn: Boolean): DspChain {
        StudioMasterClarityController.enabled = clarityOn
        val chain = DspChain()
        chain.configure(sampleRate, 2)
        chain.spatial.enabled = false
        chain.equalizer.setTuning(enabled = false, EqCurve.FLAT, balance = 0f)
        chain.transition.open()
        chain.flush()
        return chain
    }

    @Test
    fun `default chain with Clarity on respects ceiling without constant heavy limiting`() {
        val chain = defaultChain(clarityOn = true)
        val frames = 4096 * 12 // ~1 s, divisible by the sub-block size
        var minReduction = 1f
        var reductionSum = 0.0
        var reductionSamples = 0
        var lastBlock: AudioBlock? = null
        var inputRms = 0.0
        repeat(4) { iteration ->
            val block = loudMaster(frames, phaseOffset = iteration * 0.37)
            if (iteration == 3) inputRms = rmsOf(block)
            // Process in small blocks so gain reduction can be sampled
            // over time, as it would be heard.
            var modified = false
            var offset = 0
            while (offset < frames) {
                val sub = AudioBlock(channelCount = 2, capacityFrames = 4096)
                System.arraycopy(block.samples, offset * 2, sub.samples, 0, 4096 * 2)
                sub.reset(4096)
                modified = chain.processFloat(sub) || modified
                System.arraycopy(sub.samples, 0, block.samples, offset * 2, 4096 * 2)
                if (iteration >= 2) {
                    minReduction = minOf(minReduction, chain.loudness.gainReduction)
                    reductionSum += chain.loudness.gainReduction
                    reductionSamples++
                }
                offset += 4096
            }
            assertTrue("Clarity on must mark the block modified", modified)
            val peak = peakOf(block, fromFrame = 512)
            assertTrue(
                "peak $peak must stay at the -1 dBTP ceiling",
                peak <= LoudnessProcessor.CEILING + 0.01f,
            )
            lastBlock = block
        }
        // Not the old ~3 dB constant gain reduction: on a loud master the
        // limiter is occasional — mean GR around 1 dB on this dense
        // worst-case signal, worst moment under ~2.5 dB.
        val meanReduction = reductionSum / reductionSamples
        assertTrue(
            "mean gain reduction $meanReduction is constant heavy limiting",
            meanReduction > 0.88,
        )
        assertTrue(
            "worst gain reduction $minReduction is too deep",
            minReduction > 0.75f,
        )
        val outputRms = rmsOf(lastBlock!!, fromFrame = 512)
        assertTrue(
            "output RMS $outputRms vs input $inputRms: chain must not crush the master",
            outputRms > inputRms * 0.75,
        )
    }

    @Test
    fun `limiter lookahead bounds a transient overshoot`() {
        StudioMasterClarityController.enabled = false
        val loudness = LoudnessProcessor()
        loudness.configure(sampleRate, 2)
        loudness.engageLimiter = true
        loudness.flush()
        val frames = 8192
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        // Silence, then a full-scale-plus burst: instant attack would step
        // the gain on the burst's first sample; lookahead must pre-ramp.
        for (f in 4096 until frames) {
            val v = 2.0f * sin(2.0 * PI * 1000.0 * (f - 4096) / sampleRate).toFloat()
            block.samples[f * 2] = v
            block.samples[f * 2 + 1] = v
        }
        block.reset(frames)
        assertTrue(loudness.process(block))
        val peak = peakOf(block)
        assertTrue("transient peak $peak exceeds ceiling", peak <= LoudnessProcessor.CEILING + 0.01f)
        assertTrue("limiter must not mute the burst (peak $peak)", peak > 0.8f)
    }

    @Test
    fun `user preamp plus 12 dB with flat bands is contained by the limiter`() {
        val chain = defaultChain(clarityOn = false)
        val gains = FloatArray(EqLayout.SLOTS)
        val qs = FloatArray(EqLayout.SLOTS) { 0.707f }
        chain.equalizer.setTuning(
            enabled = true,
            EqCurve(gains, qs, preampDb = 0f),
            balance = 0f,
            preampDb = 12f,
        )
        chain.flush()
        val frames = sampleRate / 2
        var peak = 0f
        repeat(2) {
            val block = AudioBlock(channelCount = 2, capacityFrames = frames)
            for (f in 0 until frames) {
                val v = 0.5f * sin(2.0 * PI * 440.0 * f / sampleRate).toFloat()
                block.samples[f * 2] = v
                block.samples[f * 2 + 1] = v
            }
            block.reset(frames)
            assertTrue(chain.processFloat(block))
            peak = peakOf(block, fromFrame = 1024)
        }
        assertTrue("+12 dB preamp peak $peak exceeds ceiling", peak <= LoudnessProcessor.CEILING + 0.01f)
        assertTrue("preamp must still be audible (peak $peak)", peak > 0.7f)
    }

    @Test
    fun `echo overs engage the limiter even with loudness and clarity off`() {
        val chain = defaultChain(clarityOn = false)
        chain.transition.setEcho(delaySeconds = 0.01f, send = 1f, dry = 1f)
        val frames = sampleRate / 2
        var peak = 0f
        repeat(3) { iteration ->
            val block = loudMaster(frames, peak = 0.95f, phaseOffset = iteration * 0.53)
            chain.processFloat(block)
            peak = peakOf(block, fromFrame = 2048)
        }
        assertTrue("echo dry+wet peak $peak exceeds ceiling", peak <= LoudnessProcessor.CEILING + 0.01f)
    }

    @Test
    fun `idle chain is bit exact and reports unmodified`() {
        val chain = defaultChain(clarityOn = false)
        val frames = 4096
        val block = loudMaster(frames)
        val before = block.samples.copyOf()
        assertFalse(chain.processFloat(block))
        for (i in 0 until block.sampleCount) {
            assertEquals("sample $i", before[i], block.samples[i], 0f)
        }
    }

    @Test
    fun `tpdf dither decorrelates quantization and idle encode is exact`() {
        val frames = 65_536
        val block = AudioBlock(channelCount = 1, capacityFrames = frames)
        // A value between two 16-bit steps: undithered it rounds one way
        // forever (signal-correlated error); dithered it must straddle.
        val value = 0.10001f
        for (i in 0 until frames) block.samples[i] = value
        block.reset(frames)

        val exactOut = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        PcmBoundary.encode(block, PcmEncoding.PCM_16BIT, exactOut)
        exactOut.flip()
        val exact = exactOut.short
        while (exactOut.hasRemaining()) {
            assertEquals(exact, exactOut.short)
        }

        val ditherOut = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        PcmBoundary.encode(block, PcmEncoding.PCM_16BIT, ditherOut, dither = TpdfDither(12345))
        ditherOut.flip()
        var sum = 0.0
        var min = Int.MAX_VALUE
        var max = Int.MIN_VALUE
        val ideal = value * 32768.0
        repeat(frames) {
            val v = ditherOut.short.toInt()
            sum += v
            min = minOf(min, v)
            max = maxOf(max, v)
            assertTrue("dithered sample $v beyond +-1.5 LSB of ideal $ideal", abs(v - ideal) <= 1.5)
        }
        assertTrue("dither must straddle the ideal step (min $min max $max)", min < ideal && max > ideal)
        val meanError = sum / frames - ideal
        assertTrue("dither mean error $meanError LSB must be ~0", abs(meanError) < 0.02)
    }

    @Test
    fun `float encode clamps to full scale`() {
        val block = AudioBlock(channelCount = 1, capacityFrames = 4)
        block.samples[0] = 1.5f
        block.samples[1] = -2.0f
        block.samples[2] = Float.NaN
        block.samples[3] = 0.5f
        block.reset(4)
        val out = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        PcmBoundary.encode(block, PcmEncoding.PCM_FLOAT, out)
        out.flip()
        assertEquals(1.0f, out.float, 0f)
        assertEquals(-1.0f, out.float, 0f)
        assertEquals(0.0f, out.float, 0f)
        assertEquals(0.5f, out.float, 0f)
    }

    @Test
    fun `fade ramp trajectory completes and retargets mid ramp`() {
        val fade = FadeGainProcessor()
        fade.configure(sampleRate, 2)
        fade.snapTo(0f)
        val frames = sampleRate / 10 // 100 ms
        fun constantBlock(): AudioBlock {
            val block = AudioBlock(channelCount = 2, capacityFrames = frames)
            for (i in 0 until frames * 2) block.samples[i] = 1f
            block.reset(frames)
            return block
        }
        // Settle at zero.
        var block = constantBlock()
        assertTrue(fade.process(block))
        assertEquals(0f, block.samples[frames * 2 - 1], 0f)

        fade.setTargetGain(1f, 100L)
        block = constantBlock()
        assertTrue(fade.process(block))
        // Raised cosine: monotonic, ~0.5 halfway, exactly 1 at the end.
        var previous = -1f
        for (f in 0 until frames) {
            val g = block.samples[f * 2]
            assertTrue("gain must be monotonic at frame $f", g >= previous)
            previous = g
        }
        assertEquals(0.5f, block.samples[(frames / 2) * 2], 0.02f)
        assertEquals(1f, block.samples[(frames - 1) * 2], 0.001f)
        assertEquals(1f, fade.currentGain, 0f)

        // Idle at unity: untouched and unmodified.
        block = constantBlock()
        assertFalse(fade.process(block))
        assertEquals(1f, block.samples[0], 0f)

        // Retarget mid-ramp: start down, reverse halfway, no step.
        fade.setTargetGain(0f, 100L)
        val half = AudioBlock(channelCount = 2, capacityFrames = frames / 2)
        for (i in 0 until frames) half.samples[i] = 1f
        half.reset(frames / 2)
        fade.process(half)
        val midGain = fade.currentGain
        assertEquals(0.5f, midGain, 0.02f)
        fade.setTargetGain(1f, 100L)
        block = constantBlock()
        fade.process(block)
        assertTrue(
            "retarget must start from the reached gain, not step (first ${block.samples[0]}, mid $midGain)",
            abs(block.samples[0] - midGain) < 0.01f,
        )
        assertEquals(1f, fade.currentGain, 0f)
    }

    @Test
    fun `scheduled fade curve is a function of media time`() {
        val fade = FadeGainProcessor()
        fade.configure(sampleRate, 2)
        // Equal-power rise over media time 0..100 ms.
        fade.scheduleCurve(0L, 100_000L) { progress ->
            sin(progress * PI.toFloat() / 2f)
        }
        val frames = 480
        fun blockAt(startUs: Long): AudioBlock {
            val block = AudioBlock(channelCount = 2, capacityFrames = frames)
            for (i in 0 until frames * 2) block.samples[i] = 1f
            block.reset(frames)
            fade.process(block, startUs)
            return block
        }
        // Written ahead, heard at 50 ms: gain is the curve's midpoint value
        // regardless of when the block was processed.
        val mid = blockAt(50_000L)
        assertEquals(sin(PI.toFloat() / 4f), mid.samples[0], 0.01f)
        // Before the curve starts: silence. After it ends: unity, settled.
        val before = blockAt(-50_000L)
        assertEquals(0f, before.samples[0], 0f)
        val after = blockAt(200_000L)
        assertEquals(1f, after.samples[0], 0f)
        assertFalse(fade.isActive)
    }

    @Test
    fun `crossfade summed peak stays within full scale with blend trim`() {
        // Two default chains (Clarity on), correlated loud masters, fader
        // gains and blend trim exactly as the controller drives them.
        for (progress in floatArrayOf(0.25f, 0.5f, 0.75f)) {
            val rise = sin(progress * PI.toFloat() / 2f)
            val fall = cos(progress * PI.toFloat() / 2f)
            val trim = blendHeadroomTrim(rise, fall)
            val chains = listOf(defaultChain(clarityOn = true), defaultChain(clarityOn = true))
            chains[0].fade.snapTo(rise)
            chains[1].fade.snapTo(fall)
            chains.forEach { it.loudness.setBlendTrim(trim) }
            val frames = sampleRate / 2
            var summedPeak = 0f
            repeat(3) { iteration ->
                val a = loudMaster(frames, phaseOffset = iteration * 0.37)
                val b = loudMaster(frames, phaseOffset = iteration * 0.37)
                chains[0].processFloat(a)
                chains[1].processFloat(b)
                for (i in 2048 * 2 until a.sampleCount) {
                    summedPeak = maxOf(summedPeak, abs(a.samples[i] + b.samples[i]))
                }
            }
            assertTrue(
                "summed peak $summedPeak at progress $progress exceeds full scale",
                summedPeak <= 1.0f + 0.02f,
            )
        }
        // Both DJ faders up. The cap assumes a side can peak at full
        // scale (a parked limiter passes 1.0), not at the -1 dBTP
        // ceiling: 1/(1+1), not the old 1/(CEILING*2) that let two
        // parked sides sum to +1 dB over full scale.
        val trim = blendHeadroomTrim(1f, 1f)
        assertTrue("both-up trim $trim", trim <= 0.5f + 1e-6f)
    }

    @Test
    fun `blend trim guarantees full scale sides never sum over full scale`() {
        for (progress in floatArrayOf(0.1f, 0.25f, 0.5f, 0.75f, 0.9f)) {
            val rise = sin(progress * PI.toFloat() / 2f)
            val fall = cos(progress * PI.toFloat() / 2f)
            val trim = blendHeadroomTrim(rise, fall)
            assertTrue(
                "summed peak factor ${trim * (rise + fall)} at progress $progress",
                trim * (rise + fall) <= 1f + 1e-6f,
            )
        }
        // Equal-power midpoint and the no-overlap case.
        assertEquals(0.7071f, blendHeadroomTrim(0.7071f, 0.7071f), 0.001f)
        assertEquals(1f, blendHeadroomTrim(0.5f, 0.5f), 0f)
        assertEquals(1f, blendHeadroomTrim(1f, 0f), 0f)
    }

    @Test
    fun `clarity at low sample rate stays stable`() {
        StudioMasterClarityController.enabled = true
        val chain = DspChain()
        chain.configure(8_000, 2)
        chain.spatial.enabled = false
        chain.transition.open()
        chain.flush()
        val frames = 8_000
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        for (f in 0 until frames) {
            val v = 0.9f * sin(2.0 * PI * 1000.0 * f / 8_000).toFloat()
            block.samples[f * 2] = v
            block.samples[f * 2 + 1] = v
        }
        block.reset(frames)
        chain.processFloat(block)
        for (i in 0 until block.sampleCount) {
            assertFalse(block.samples[i].isNaN())
            assertFalse(block.samples[i].isInfinite())
        }
        assertTrue(peakOf(block, fromFrame = 512) <= LoudnessProcessor.CEILING + 0.01f)
    }
}
