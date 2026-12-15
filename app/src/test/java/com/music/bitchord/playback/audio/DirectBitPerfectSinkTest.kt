/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.music.bitchord.playback.audio

import android.media.AudioFormat
import com.music.bitchord.playback.audio.usb.UsbDacManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 4 (item 15): the direct bit-perfect path may only engage when every
 * sample-altering condition is absent and an exact bit-perfect mixer format
 * exists; its position accounting must survive head wrap, flush and
 * discontinuity; and its labels must never claim more than was verified.
 */
class DirectBitPerfectSinkTest {

    private fun exactPinned(
        encoding: PcmEncoding = PcmEncoding.PCM_24BIT_PACKED,
        sampleRateHz: Int = 96_000,
        channelCount: Int = 2,
    ) = UsbDacManager.MixerFormat(
        sampleRateHz = sampleRateHz,
        encoding = DirectPathDecision.androidEncoding(encoding),
        channelMask = DirectPathDecision.channelMaskFor(channelCount),
        isBitPerfect = true,
    )

    private fun inputs(
        encoding: PcmEncoding? = PcmEncoding.PCM_24BIT_PACKED,
        sampleRateHz: Int = 96_000,
        channelCount: Int = 2,
    ) = DirectPathDecision.Inputs(
        eligible = true,
        bitPerfectEffective = true,
        apiLevel = 34,
        isUsbRoute = true,
        inputEncoding = encoding,
        sampleRateHz = sampleRateHz,
        channelCount = channelCount,
        exactMixerFormatSupported = true,
        pinnedFormat = null,
    )

    // ---- Decision table ---------------------------------------------------

    @Test
    fun directEngagesForExactFormatsAtEveryEncoding() {
        for (encoding in PcmEncoding.entries) {
            assertTrue(
                encoding.name,
                DirectPathDecision.shouldUseDirectPath(inputs(encoding = encoding)),
            )
        }
        // Mono is a real layout with an exact mask.
        assertTrue(
            DirectPathDecision.shouldUseDirectPath(
                inputs(encoding = PcmEncoding.PCM_16BIT, channelCount = 1),
            ),
        )
    }

    @Test
    fun directEngagesWhenExactFormatAlreadyPinned() {
        val decision = inputs().copy(
            exactMixerFormatSupported = false,
            pinnedFormat = exactPinned(),
        )
        assertTrue(DirectPathDecision.shouldUseDirectPath(decision))
        assertTrue(DirectPathDecision.isExactMixerMatch(decision))
    }

    @Test
    fun everySampleAlteringConditionRejects() {
        val base = inputs()
        val cases = mapOf(
            DirectPathDecision.Rejection.NOT_ELIGIBLE_PLAYER to base.copy(eligible = false),
            DirectPathDecision.Rejection.BIT_PERFECT_OFF to base.copy(bitPerfectEffective = false),
            DirectPathDecision.Rejection.API_TOO_OLD to base.copy(apiLevel = 33),
            DirectPathDecision.Rejection.NOT_USB_ROUTE to base.copy(isUsbRoute = false),
            DirectPathDecision.Rejection.NOT_LINEAR_PCM to base.copy(inputEncoding = null),
            DirectPathDecision.Rejection.NOT_LINEAR_PCM to base.copy(isRawPcm = false),
            DirectPathDecision.Rejection.NOT_LINEAR_PCM to base.copy(sampleRateHz = 0),
            DirectPathDecision.Rejection.UNSUPPORTED_CHANNELS to base.copy(channelCount = 6),
            DirectPathDecision.Rejection.CHANNEL_MAPPING to
                base.copy(hasOutputChannelMapping = true),
            DirectPathDecision.Rejection.SPEED_NOT_UNITY to base.copy(speed = 1.25f),
            DirectPathDecision.Rejection.SPEED_NOT_UNITY to base.copy(pitch = 0.9f),
            DirectPathDecision.Rejection.SKIP_SILENCE_ON to base.copy(skipSilenceEnabled = true),
            DirectPathDecision.Rejection.FAILURE_LATCHED to base.copy(failureLatched = true),
            DirectPathDecision.Rejection.NO_EXACT_MIXER_FORMAT to
                base.copy(exactMixerFormatSupported = false),
        )
        for ((expected, decision) in cases) {
            assertEquals(expected, DirectPathDecision.rejection(decision))
            assertFalse(DirectPathDecision.shouldUseDirectPath(decision))
        }
    }

    @Test
    fun nearMissPinsAreNotExactMatches() {
        val base = inputs().copy(exactMixerFormatSupported = false)
        // Wrong rate, wrong encoding, non-bit-perfect behaviour, wrong mask:
        // Android would not attach the track to any of these, so none may
        // substitute for a supported exact format.
        val nearMisses = listOf(
            exactPinned(sampleRateHz = 48_000),
            exactPinned(encoding = PcmEncoding.PCM_FLOAT),
            exactPinned().copy(isBitPerfect = false),
            exactPinned(channelCount = 1),
        )
        for (pinned in nearMisses) {
            val decision = base.copy(pinnedFormat = pinned)
            assertFalse(DirectPathDecision.isExactMixerMatch(decision))
            assertEquals(
                DirectPathDecision.Rejection.NO_EXACT_MIXER_FORMAT,
                DirectPathDecision.rejection(decision),
            )
        }
    }

    @Test
    fun encodingMappingIsIdentity() {
        assertEquals(
            AudioFormat.ENCODING_PCM_16BIT,
            DirectPathDecision.androidEncoding(PcmEncoding.PCM_16BIT),
        )
        assertEquals(
            AudioFormat.ENCODING_PCM_24BIT_PACKED,
            DirectPathDecision.androidEncoding(PcmEncoding.PCM_24BIT_PACKED),
        )
        assertEquals(
            AudioFormat.ENCODING_PCM_32BIT,
            DirectPathDecision.androidEncoding(PcmEncoding.PCM_32BIT),
        )
        assertEquals(
            AudioFormat.ENCODING_PCM_FLOAT,
            DirectPathDecision.androidEncoding(PcmEncoding.PCM_FLOAT),
        )
    }

    // ---- Labels ------------------------------------------------------------

    @Test
    fun verifiedLabelRequiresDirectAndVerified() {
        assertEquals(
            "Bit-Perfect (verified mixer pin)",
            BitPerfectLabels.label(
                directPathActive = true,
                directPathVerified = true,
                bitPerfectEffective = true,
                outputExact = true,
                actualEncoding = AudioFormat.ENCODING_PCM_24BIT_PACKED,
                directCapable = true,
            ),
        )
        // Direct but unverified must not print the verified claim.
        assertEquals(
            "Direct AudioTrack (mixer pin not verified)",
            BitPerfectLabels.label(
                directPathActive = true,
                directPathVerified = false,
                bitPerfectEffective = true,
                outputExact = true,
                actualEncoding = AudioFormat.ENCODING_PCM_24BIT_PACKED,
                directCapable = true,
            ),
        )
    }

    @Test
    fun fallbackLabelsAreHonest() {
        // Exact float through the delegate: bit-transparent, not bit-perfect.
        assertEquals(
            "Bit-Transparent (Float)",
            BitPerfectLabels.label(
                directPathActive = false,
                directPathVerified = false,
                bitPerfectEffective = true,
                outputExact = true,
                actualEncoding = AudioFormat.ENCODING_PCM_FLOAT,
                directCapable = true,
            ),
        )
        // Inexact float, or exact 16-bit, earns no transparency claim.
        for ((exact, encoding) in listOf(
            false to AudioFormat.ENCODING_PCM_FLOAT,
            true to AudioFormat.ENCODING_PCM_16BIT,
        )) {
            assertEquals(
                "Direct-capable profile reported; actual path not verified",
                BitPerfectLabels.label(
                    directPathActive = false,
                    directPathVerified = false,
                    bitPerfectEffective = true,
                    outputExact = exact,
                    actualEncoding = encoding,
                    directCapable = true,
                ),
            )
        }
        assertEquals(
            "Framework Mixed",
            BitPerfectLabels.label(
                directPathActive = false,
                directPathVerified = false,
                bitPerfectEffective = false,
                outputExact = false,
                actualEncoding = AudioFormat.ENCODING_PCM_16BIT,
                directCapable = false,
            ),
        )
    }

    // ---- Position tracker ----------------------------------------------------

    private fun tracker() = DirectPositionTracker(sampleRateHz = 48_000)

    @Test
    fun positionFollowsPlayedFramesAndCapsAtWrittenEnd() {
        val tracker = tracker()
        assertNull(tracker.positionUs(headFrames = 0, sourceEnded = false))
        tracker.onFramesWritten(ptsUs = 1_000_000, frames = 48_000, isNewBuffer = true)
        assertEquals(1_000_000L, tracker.positionUs(0, false))
        assertEquals(1_500_000L, tracker.positionUs(24_000, false))
        // Head beyond written (flush race) caps at the written end.
        assertEquals(2_000_000L, tracker.positionUs(96_000, true))
        assertTrue(tracker.hasPendingData(24_000))
        assertFalse(tracker.hasPendingData(48_000))
    }

    @Test
    fun partialBufferRetriesDoNotReanchor() {
        val tracker = tracker()
        tracker.onFramesWritten(ptsUs = 0, frames = 4_800, isNewBuffer = true)
        // Same buffer retried after backpressure: not a new buffer.
        tracker.onFramesWritten(ptsUs = 0, frames = 4_800, isNewBuffer = false)
        tracker.onFramesWritten(ptsUs = 200_000, frames = 4_800, isNewBuffer = true)
        assertEquals(14_400L, tracker.framesWritten)
        assertEquals(100_000L, tracker.positionUs(4_800, false))
    }

    @Test
    fun ptsJumpReanchorsSegment() {
        val tracker = tracker()
        tracker.onFramesWritten(ptsUs = 0, frames = 48_000, isNewBuffer = true)
        // Gapless next period: pts jumps by the period offset.
        tracker.onFramesWritten(ptsUs = 10_000_000, frames = 48_000, isNewBuffer = true)
        // Written end maps to 11s; halfway through the buffered audio the
        // position is 10s, not 0.5s.
        assertEquals(11_000_000L, tracker.positionUs(96_000, false))
        assertEquals(10_000_000L, tracker.positionUs(48_000, false))
    }

    @Test
    fun discontinuityResetsAnchorToNextBuffer() {
        val tracker = tracker()
        tracker.onFramesWritten(ptsUs = 0, frames = 48_000, isNewBuffer = true)
        tracker.onDiscontinuity()
        assertNull(tracker.positionUs(48_000, false))
        tracker.onFramesWritten(ptsUs = 5_000_000, frames = 48_000, isNewBuffer = true)
        assertEquals(5_000_000L, tracker.positionUs(48_000, false))
        assertEquals(5_500_000L, tracker.positionUs(72_000, false))
    }

    @Test
    fun flushDiscardsWrittenAndRebaselinesHead() {
        val tracker = tracker()
        tracker.onFramesWritten(ptsUs = 0, frames = 48_000, isNewBuffer = true)
        tracker.onFlush(headFrames = 20_000)
        assertEquals(0L, tracker.framesWritten)
        assertFalse(tracker.hasPendingData(20_000))
        tracker.onFramesWritten(ptsUs = 3_000_000, frames = 48_000, isNewBuffer = true)
        assertEquals(3_000_000L, tracker.positionUs(20_000, false))
        assertEquals(3_500_000L, tracker.positionUs(44_000, false))
        assertTrue(tracker.hasPendingData(44_000))
    }

    @Test
    fun endedOnlyAfterEndOfStreamAndDrain() {
        val tracker = tracker()
        tracker.onFramesWritten(ptsUs = 0, frames = 48_000, isNewBuffer = true)
        assertFalse(tracker.isEnded(48_000))
        tracker.onPlayToEndOfStream()
        assertFalse(tracker.isEnded(24_000))
        assertTrue(tracker.isEnded(48_000))
        // Flush clears the ended state for the next stream.
        tracker.onFlush(headFrames = 48_000)
        assertFalse(tracker.isEnded(48_000))
    }

    @Test
    fun headUnwrapHandlesWrapAndReset() {
        val maxDelta = 200_000L
        // Normal advance.
        assertEquals(
            1_048_000L,
            DirectPositionTracker.unwrapHeadPosition(
                raw = 48_000,
                lastRaw = 0,
                accumulated = 1_000_000,
                maxPlausibleDelta = maxDelta,
            ),
        )
        // 32-bit wrap: raw crosses from near Int.MAX_VALUE to negative.
        val beforeWrap = Int.MAX_VALUE - 1_000
        val afterWrap = beforeWrap + 48_000 // overflows into negative, as on device
        assertEquals(
            2_000_000_000L + 48_000L,
            DirectPositionTracker.unwrapHeadPosition(
                raw = afterWrap,
                lastRaw = beforeWrap,
                accumulated = 2_000_000_000L,
                maxPlausibleDelta = maxDelta,
            ),
        )
        // Head reset (flush on some OEMs): implausible delta restarts.
        assertEquals(
            0L,
            DirectPositionTracker.unwrapHeadPosition(
                raw = 0,
                lastRaw = 1_000_000,
                accumulated = 5_000_000,
                maxPlausibleDelta = maxDelta,
            ),
        )
    }
}
