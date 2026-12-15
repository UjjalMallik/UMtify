package com.music.bitchord.playback.audio

import android.media.AudioFormat
import com.music.bitchord.playback.audio.usb.UsbDacManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 0/2 honesty guards: exactness matrix, bit-exact verdict inputs,
 * exact-match-only mixer selection, and the canonical Bit-Perfect definition.
 */
class BitExactVerdictTest {

    // ---- Exactness matrix ----

    @Test
    fun encodingExactnessMatrix() {
        assertTrue(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_16BIT, PcmEncoding.PCM_16BIT))
        assertTrue(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_16BIT, PcmEncoding.PCM_FLOAT))
        assertTrue(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_24BIT_PACKED, PcmEncoding.PCM_FLOAT))
        assertTrue(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_FLOAT, PcmEncoding.PCM_FLOAT))

        assertFalse(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_24BIT_PACKED, PcmEncoding.PCM_16BIT))
        assertFalse(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_FLOAT, PcmEncoding.PCM_16BIT))
        assertFalse(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_32BIT, PcmEncoding.PCM_FLOAT))
        assertFalse(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_32BIT, PcmEncoding.PCM_16BIT))
        assertFalse(PrecisionAudioSink.isEncodingExact(PcmEncoding.PCM_32BIT, PcmEncoding.PCM_32BIT))
    }

    // ---- Verdict ----

    private fun perfectInputs() = BitExactVerdict.Inputs(
        outputExact = true,
        resamplerPassthrough = true,
        mixerBitPerfectVerified = true,
    )

    @Test
    fun verdictYesOnlyWithVerifiedBitPerfectMixer() {
        assertEquals(
            "Yes — Bit-Perfect mixer verified",
            BitExactVerdict.verdict(perfectInputs()),
        )
        // Direct-capable profile alone (no mixer read-back) never earns Yes.
        assertTrue(
            BitExactVerdict.verdict(perfectInputs().copy(mixerBitPerfectVerified = false))
                .startsWith("No —"),
        )
    }

    @Test
    fun verdictRejectsEverySampleAlteringInput() {
        val cases = listOf(
            perfectInputs().copy(dsd = true),
            perfectInputs().copy(crossfadeActive = true),
            perfectInputs().copy(loudnessActive = true),
            perfectInputs().copy(eqActive = true),
            perfectInputs().copy(spatialActive = true),
            perfectInputs().copy(skipSilenceActive = true),
            perfectInputs().copy(playbackSpeed = 1.25f),
            perfectInputs().copy(playerVolume = 0.5f),
            perfectInputs().copy(resamplerPassthrough = false),
            perfectInputs().copy(outputExact = false, outputExactDetail = "24-bit → 16-bit"),
        )
        cases.forEach { inputs ->
            assertTrue(
                "expected No for $inputs, got ${BitExactVerdict.verdict(inputs)}",
                BitExactVerdict.verdict(inputs).startsWith("No —"),
            )
        }
    }

    // ---- Mixer selection: exact match only, otherwise clear (null) ----

    private val stereo = AudioFormat.CHANNEL_OUT_STEREO
    private val exactFloat = UsbDacManager.MixerFormat(
        sampleRateHz = 96000,
        encoding = AudioFormat.ENCODING_PCM_FLOAT,
        channelMask = stereo,
        isBitPerfect = true,
    )

    @Test
    fun selectMixerFormatExactMatchOnly() {
        val supported = listOf(
            exactFloat.copy(sampleRateHz = 48000),
            exactFloat.copy(encoding = AudioFormat.ENCODING_PCM_16BIT),
            exactFloat.copy(channelMask = AudioFormat.CHANNEL_OUT_MONO),
            exactFloat.copy(isBitPerfect = false),
            exactFloat,
        )
        assertEquals(
            exactFloat,
            UsbDacManager.selectMixerFormat(
                supported, 96000, stereo, AudioFormat.ENCODING_PCM_FLOAT, true,
            ),
        )
    }

    @Test
    fun selectMixerFormatClearsOnAnyMismatch() {
        val supported = listOf(exactFloat)
        // Wrong rate / encoding / mask / non-bit-perfect / not effective / no rate.
        assertNull(UsbDacManager.selectMixerFormat(supported, 48000, stereo, AudioFormat.ENCODING_PCM_FLOAT, true))
        assertNull(UsbDacManager.selectMixerFormat(supported, 96000, stereo, AudioFormat.ENCODING_PCM_16BIT, true))
        assertNull(UsbDacManager.selectMixerFormat(supported, 96000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT, true))
        assertNull(
            UsbDacManager.selectMixerFormat(
                listOf(exactFloat.copy(isBitPerfect = false)),
                96000, stereo, AudioFormat.ENCODING_PCM_FLOAT, true,
            ),
        )
        assertNull(UsbDacManager.selectMixerFormat(supported, 96000, stereo, AudioFormat.ENCODING_PCM_FLOAT, false))
        assertNull(UsbDacManager.selectMixerFormat(supported, null, stereo, AudioFormat.ENCODING_PCM_FLOAT, true))
        assertNull(UsbDacManager.selectMixerFormat(supported, 0, stereo, AudioFormat.ENCODING_PCM_FLOAT, true))
        assertNull(UsbDacManager.selectMixerFormat(emptyList(), 96000, stereo, AudioFormat.ENCODING_PCM_FLOAT, true))
    }

    // ---- Canonical effective definition ----

    @Test
    fun bitPerfectEffectiveDefinition() {
        assertTrue(BitPerfectMode.isEffective(true, disableDspOnPhoneSpeaker = false, isBuiltInSpeaker = false))
        assertTrue(BitPerfectMode.isEffective(true, disableDspOnPhoneSpeaker = true, isBuiltInSpeaker = false))
        assertTrue(BitPerfectMode.isEffective(true, disableDspOnPhoneSpeaker = false, isBuiltInSpeaker = true))
        assertFalse(BitPerfectMode.isEffective(true, disableDspOnPhoneSpeaker = true, isBuiltInSpeaker = true))
        assertFalse(BitPerfectMode.isEffective(false, disableDspOnPhoneSpeaker = false, isBuiltInSpeaker = false))
    }
}
