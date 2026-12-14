package com.music.bitchord.playback.audio

import android.media.AudioFormat
import com.music.bitchord.data.NerdStats
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.AudioRouting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalPerfectionTest {

    @Test
    fun directLosslessFloatPassthroughScoresPerfect() {
        val source = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 900,
            sampleRateHz = 44_100,
            channels = 2,
            bitDepth = 24,
        )
        val output = AudioOutputStatus.Snapshot(
            routeKind = AudioRouting.Kind.USB,
            transportType = TransportType.DIRECT_USB,
            actualEncoding = AudioFormat.ENCODING_PCM_FLOAT,
            actualSampleRateHz = 44_100,
            outputExact = true,
        )

        val score = signalPerfection(source, output, bitPerfectRequested = true, dspActive = false)

        assertEquals(100, score.percentage)
        assertEquals("BIT-PERFECT", score.descriptor)
        assertTrue(score.breakdown.contains("Lossless FLAC"))
        assertTrue(score.breakdown.contains("1:1 Passthrough"))
    }

    @Test
    fun resampledPhoneSpeakerDoesNotClaimDirectOrBitPerfect() {
        val source = NerdStats.Snapshot(
            mimeType = "audio/opus",
            bitrateKbps = 64,
            sampleRateHz = 44_100,
            channels = 2,
        )
        val output = AudioOutputStatus.Snapshot(
            routeKind = AudioRouting.Kind.PHONE,
            actualEncoding = AudioFormat.ENCODING_PCM_16BIT,
            actualSampleRateHz = 48_000,
            deviceName = "Built-in Speaker",
        )

        val score = signalPerfection(source, output, bitPerfectRequested = false, dspActive = true)

        assertTrue(score.percentage < 80)
        assertEquals("SYSTEM MIXED", score.descriptor)
        assertTrue(score.breakdown.contains("Resampled 44100→48000 Hz"))
    }
}
