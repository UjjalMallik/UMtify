package com.music.bitchord

import com.music.bitchord.playback.EqualizerProcessor
import com.music.bitchord.playback.FilterKind
import com.music.bitchord.playback.LoudnessProcessor
import com.music.bitchord.playback.PeqBand
import com.music.bitchord.playback.PeqLimits
import com.music.bitchord.playback.PeqProfile
import com.music.bitchord.playback.PeqProfileCodec
import com.music.bitchord.playback.peqCurve
import com.music.bitchord.playback.audio.AudioBlock
import com.music.bitchord.playback.audio.DspChain
import com.music.bitchord.playback.audio.StudioMasterClarityController
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Full PEQ: SVF LP/HP/notch mixes, variable-band shaping, limiter engagement,
 * and the AutoEQ .txt / JSON codec. Existing GEQ/Dynamic behaviour is covered
 * by EqualizerProcessorTest and FloatDspChainTest and must stay identical.
 */
class PeqTest {

    private val sampleRate = 44_100
    private var clarityWasEnabled = true

    @Before
    fun disableClarity() {
        clarityWasEnabled = StudioMasterClarityController.enabled
        StudioMasterClarityController.enabled = false
    }

    @After
    fun restoreClarity() {
        StudioMasterClarityController.enabled = clarityWasEnabled
    }

    // ---- SVF filter shapes ---------------------------------------------------

    @Test
    fun `low-pass passes lows and removes highs`() {
        val bands = listOf(PeqBand(frequencyHz = 1_000f, q = 0.707f, type = FilterKind.LOW_PASS))
        assertTrue("100 Hz should pass", toneRatio(bands, 100.0) in 0.9..1.1)
        assertTrue("8 kHz should be removed", toneRatio(bands, 8_000.0) < 0.1)
    }

    @Test
    fun `high-pass passes highs and removes lows`() {
        val bands = listOf(PeqBand(frequencyHz = 1_000f, q = 0.707f, type = FilterKind.HIGH_PASS))
        assertTrue("8 kHz should pass", toneRatio(bands, 8_000.0) in 0.9..1.1)
        assertTrue("100 Hz should be removed", toneRatio(bands, 100.0) < 0.1)
    }

    @Test
    fun `notch removes its centre and leaves the rest`() {
        val bands = listOf(PeqBand(frequencyHz = 1_000f, q = 4f, type = FilterKind.NOTCH))
        assertTrue("1 kHz should be notched out", toneRatio(bands, 1_000.0) < 0.05)
        assertTrue("250 Hz should survive", toneRatio(bands, 250.0) > 0.8)
    }

    @Test
    fun `peq bell lifts its chosen frequency by its chosen gain`() {
        val bands = listOf(PeqBand(frequencyHz = 500f, gainDb = 9f, q = 2f))
        // +9 dB is a ratio of 2.82 at the centre, ~unity far away.
        assertTrue(toneRatio(bands, 500.0) in 2.4..3.3)
        assertTrue(toneRatio(bands, 4_000.0) in 0.9..1.1)
    }

    @Test
    fun `peq q controls how far a bell reaches`() {
        val narrow = listOf(PeqBand(frequencyHz = 1_000f, gainDb = 9f, q = 8f))
        val wide = listOf(PeqBand(frequencyHz = 1_000f, gainDb = 9f, q = 0.5f))
        val narrowAt2k = toneRatio(narrow, 2_000.0)
        val wideAt2k = toneRatio(wide, 2_000.0)
        assertTrue("narrow Q should barely reach 2 kHz ($narrowAt2k)", narrowAt2k < 1.2)
        assertTrue("wide Q should lift 2 kHz ($wideAt2k)", wideAt2k > 1.5)
    }

    @Test
    fun `disabled peq bands do not shape and twenty bands are accepted`() {
        val disabled = listOf(
            PeqBand(enabled = false, frequencyHz = 1_000f, type = FilterKind.LOW_PASS),
        )
        assertEquals(1.0, toneRatio(disabled, 8_000.0), 0.05)

        val twenty = (1..PeqLimits.MAX_BANDS).map {
            PeqBand(frequencyHz = 100f * it, gainDb = 1f, q = 1f)
        }
        assertEquals(PeqLimits.MAX_BANDS, peqCurve(twenty).bandCount)
        assertTrue(toneRatio(twenty, 1_000.0) > 1.0)
    }

    @Test
    fun `auto makeup only applies when asked`() {
        val boosted = listOf(PeqBand(frequencyHz = 100f, gainDb = 12f, q = 1f))
        assertTrue(peqCurve(boosted, autoMakeup = true).preampDb < -5f)
        assertEquals(0f, peqCurve(boosted, autoMakeup = false).preampDb, 0f)
    }

    @Test
    fun `boosted peq engages the true-peak limiter at the end of the chain`() {
        val chain = DspChain()
        chain.configure(sampleRate, 2)
        chain.spatial.enabled = false
        chain.transition.open()
        chain.equalizer.setTuning(
            enabled = true,
            curve = peqCurve(
                listOf(PeqBand(frequencyHz = 100f, gainDb = 12f, q = 1f)),
                autoMakeup = false,
            ),
            balance = 0f,
            preampDb = 0f,
        )
        chain.flush()

        val frames = 1_024
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        var peak = 0f
        repeat(10) { blockIndex ->
            for (f in 0 until frames) {
                val sample = 0.9f * sin(2.0 * PI * 100.0 * (blockIndex * frames + f) / sampleRate)
                    .toFloat()
                block.samples[f * 2] = sample
                block.samples[f * 2 + 1] = sample
            }
            block.reset(frames)
            chain.process(block)
            for (i in 0 until frames * 2) peak = maxOf(peak, abs(block.samples[i]))
        }
        assertTrue(
            "PEQ overs must stay under the -1 dBTP ceiling (got $peak)",
            peak <= LoudnessProcessor.CEILING + 0.01f,
        )
        assertTrue("Limiter must not mute the signal (got $peak)", peak > 0.7f)
    }

    // ---- AutoEQ .txt codec ---------------------------------------------------

    @Test
    fun `autoeq txt parses preamp filters aliases and comments`() {
        val text = """
            # AutoEQ profile
            Preamp: -6.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.70
            Filter 2: ON PK Fc 1000 Hz Gain -3.1 dB Q 1.41
            Filter 3: OFF PEQ Fc 3000 Gain 2 Q 2
            Filter 4: ON HSC Fc 8000 Hz Gain -1.5 dB Q 0.70
            Filter 5: ON LPQ Fc 16000 Hz Gain 0 dB Q 0.71
            Filter 6: ON HPQ Fc 30 Hz Gain 0 dB Q 0.71
            Filter 7: ON NO Fc 6000 Hz Gain 0 dB Q 8
        """.trimIndent()
        val result = PeqProfileCodec.parse(text, "Test IEM")
        assertTrue(result.error ?: "", result.isSuccess)
        assertTrue(result.hasExplicitPreamp)
        val profile = result.profile!!
        assertEquals("Test IEM", profile.name)
        assertEquals(-6.2f, profile.preampDb, 0.01f)
        assertEquals(7, profile.bands.size)
        assertEquals(FilterKind.LOW_SHELF, profile.bands[0].type)
        assertEquals(105f, profile.bands[0].frequencyHz, 0.01f)
        assertEquals(-3.1f, profile.bands[1].gainDb, 0.01f)
        assertFalse(profile.bands[2].enabled)
        assertEquals(FilterKind.HIGH_SHELF, profile.bands[3].type)
        assertEquals(FilterKind.LOW_PASS, profile.bands[4].type)
        assertEquals(FilterKind.HIGH_PASS, profile.bands[5].type)
        assertEquals(FilterKind.NOTCH, profile.bands[6].type)
    }

    @Test
    fun `autoeq txt round-trips`() {
        val original = PeqProfile(
            name = "Round Trip",
            preampDb = -4.5f,
            bands = listOf(
                PeqBand(frequencyHz = 105f, gainDb = 5.5f, q = 0.7f, type = FilterKind.LOW_SHELF),
                PeqBand(enabled = false, frequencyHz = 1_000f, gainDb = -3.1f, q = 1.41f),
                PeqBand(frequencyHz = 16_000f, q = 0.71f, type = FilterKind.LOW_PASS),
            ),
        )
        val parsed = PeqProfileCodec.parseAutoEqTxt(PeqProfileCodec.toAutoEqTxt(original), "Round Trip")
        assertTrue(parsed.error ?: "", parsed.isSuccess)
        assertProfileEquals(original, parsed.profile!!)
    }

    @Test
    fun `json round-trips including the saved-preset list form`() {
        val original = PeqProfile(
            name = "My \"Quoted\" Profile",
            preampDb = -2.25f,
            bands = listOf(
                PeqBand(frequencyHz = 250f, gainDb = 3f, q = 1.2f),
                PeqBand(frequencyHz = 6_000f, q = 8f, type = FilterKind.NOTCH),
            ),
        )
        val parsed = PeqProfileCodec.parseJson(PeqProfileCodec.toJson(original))
        assertTrue(parsed.error ?: "", parsed.isSuccess)
        assertProfileEquals(original, parsed.profile!!)

        val list = PeqProfileCodec.parseProfilesJson(
            PeqProfileCodec.profilesToJson(listOf(original, original.copy(name = "Second"))),
        )
        assertEquals(2, list.size)
        assertEquals("Second", list[1].name)
    }

    @Test
    fun `malformed profiles return errors instead of throwing`() {
        assertNotNull(PeqProfileCodec.parse("").error)
        assertNotNull(PeqProfileCodec.parse("Preamp: -3 dB").error)
        assertNotNull(PeqProfileCodec.parse("Filter 1: ON XX Fc 100 Hz Gain 1 dB Q 1").error)
        assertNotNull(PeqProfileCodec.parse("Filter 1: ON PK Gain 1 dB Q 1").error)
        assertNotNull(PeqProfileCodec.parse("GraphicEQ: 20 0; 100 1").error)
        assertNotNull(PeqProfileCodec.parse("{not json").error)
        // Missing Gain/Q are tolerated with defaults, not an error.
        val minimal = PeqProfileCodec.parse("Filter 1: ON PK Fc 100 Hz")
        assertNull(minimal.error)
        assertEquals(0f, minimal.profile!!.bands[0].gainDb, 0f)
    }

    @Test
    fun `out-of-range values clamp and extra bands truncate with a warning`() {
        val many = buildString {
            appendLine("Preamp: -40 dB")
            for (i in 1..25) appendLine("Filter $i: ON PK Fc 5 Hz Gain 99 dB Q 100")
        }
        val result = PeqProfileCodec.parse(many)
        assertTrue(result.error ?: "", result.isSuccess)
        val profile = result.profile!!
        assertEquals(PeqLimits.MAX_BANDS, profile.bands.size)
        assertEquals(PeqLimits.MIN_HZ, profile.bands[0].frequencyHz, 0f)
        assertEquals(PeqLimits.MAX_GAIN_DB, profile.bands[0].gainDb, 0f)
        assertEquals(PeqLimits.MAX_Q, profile.bands[0].q, 0f)
        assertEquals(PeqLimits.MIN_PREAMP_DB, profile.preampDb, 0f)
        assertTrue(result.warnings.isNotEmpty())
    }

    // ---- Helpers -------------------------------------------------------------

    private fun assertProfileEquals(expected: PeqProfile, actual: PeqProfile) {
        assertEquals(expected.name, actual.name)
        assertEquals(expected.preampDb, actual.preampDb, 0.01f)
        assertEquals(expected.bands.size, actual.bands.size)
        expected.bands.zip(actual.bands).forEach { (a, b) ->
            assertEquals(a.enabled, b.enabled)
            assertEquals(a.type, b.type)
            assertEquals(a.frequencyHz, b.frequencyHz, 0.6f)
            assertEquals(a.gainDb, b.gainDb, 0.01f)
            assertEquals(a.q, b.q, 0.01f)
        }
    }

    /** Steady-state RMS ratio of a sine through [bands], make-up off. */
    private fun toneRatio(bands: List<PeqBand>, hz: Double): Double {
        val processor = EqualizerProcessor()
        processor.configure(sampleRate, 2)
        processor.setTuning(
            enabled = true,
            curve = peqCurve(bands, autoMakeup = false),
            balance = 0f,
            preampDb = 0f,
        )
        processor.flush()
        val frames = 1_024
        val amplitude = 0.25f
        val block = AudioBlock(channelCount = 2, capacityFrames = frames)
        var phase = 0L
        repeat(20) {
            for (f in 0 until frames) {
                val sample = amplitude * sin(2.0 * PI * hz * phase / sampleRate).toFloat()
                phase++
                block.samples[f * 2] = sample
                block.samples[f * 2 + 1] = sample
            }
            block.reset(frames)
            processor.process(block)
        }
        var sumSquares = 0.0
        for (f in 0 until frames) {
            val sample = block.samples[f * 2].toDouble()
            sumSquares += sample * sample
        }
        val rms = sqrt(sumSquares / frames)
        return rms / (amplitude / sqrt(2.0))
    }
}
