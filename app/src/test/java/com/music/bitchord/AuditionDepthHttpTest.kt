package com.music.bitchord

import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.StreamFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deep-audit P0-3/P0-4: audition depth judged from the file
 * (STREAMINFO/stated), never the PCM carrier; HTTP status
 * preserved in the audition error so a dead signed URL is
 * re-resolved, not tombstoned; header warm earns its open.
 */
class AuditionDepthHttpTest {

    private val flac16 = StreamFormat(
        codec = "flac", sampleRateHz = 44_100, bitDepth = 16,
    )
    private val flac24 = StreamFormat(
        codec = "flac", sampleRateHz = 96_000, bitDepth = 24,
    )

    // P0-3: claimed-24 with a 16-bit PCM carrier (stock
    // audition renderer) must not be rejected.
    @Test
    fun claimed24NotRejectedBy16BitCarrier() {
        assertNull(
            LosslessPolicy.auditionDepthRejection(
                claimed = flac24, prefersHiRes = true,
                streamInfoBitDepth = null, streamInfoSampleRateHz = null,
                decoderSampleRateHz = 96_000, pcmCarrierBitDepth = 16,
            ),
        )
        assertNull(
            LosslessPolicy.auditionDepthRejection(
                claimed = flac24, prefersHiRes = true,
                streamInfoBitDepth = 24, streamInfoSampleRateHz = 96_000,
                decoderSampleRateHz = 96_000, pcmCarrierBitDepth = 16,
            ),
        )
    }

    // P0-3: plain Lossless 16-bit with a float32 carrier
    // (reported as 32) must not be rejected.
    @Test
    fun plainLossless16NotRejectedByFloat32Carrier() {
        assertNull(
            LosslessPolicy.auditionDepthRejection(
                claimed = flac16, prefersHiRes = false,
                streamInfoBitDepth = 16, streamInfoSampleRateHz = 44_100,
                decoderSampleRateHz = 44_100, pcmCarrierBitDepth = 32,
            ),
        )
        assertNull(
            LosslessPolicy.auditionDepthRejection(
                claimed = flac16, prefersHiRes = false,
                streamInfoBitDepth = null, streamInfoSampleRateHz = null,
                decoderSampleRateHz = 44_100, pcmCarrierBitDepth = 32,
            ),
        )
    }

    // File truth still rejects: STREAMINFO 16 under a
    // claimed-24, and STREAMINFO 24/96k under plain Lossless
    // despite a 16-bit claim.
    @Test
    fun streamInfoTruthStillRejects() {
        val lying24 = LosslessPolicy.auditionDepthRejection(
            claimed = flac24, prefersHiRes = true,
            streamInfoBitDepth = 16, streamInfoSampleRateHz = 44_100,
            decoderSampleRateHz = 44_100, pcmCarrierBitDepth = 24,
        )
        assertNotNull(lying24)
        assertTrue(lying24!!.contains("STREAMINFO is 16-bit"))

        val hidden24 = LosslessPolicy.auditionDepthRejection(
            claimed = flac16, prefersHiRes = false,
            streamInfoBitDepth = 24, streamInfoSampleRateHz = 96_000,
            decoderSampleRateHz = 96_000, pcmCarrierBitDepth = 16,
        )
        assertNotNull(hidden24)
        assertTrue(hidden24!!.contains("refused under Lossless"))
    }

    // Stated depth/rate still gate plain Lossless when no
    // STREAMINFO is exposed; lossy claims are not depth-gated.
    @Test
    fun statedTierGateAndLossyExempt() {
        assertNotNull(
            LosslessPolicy.auditionDepthRejection(
                claimed = flac24, prefersHiRes = false,
                streamInfoBitDepth = null, streamInfoSampleRateHz = null,
                decoderSampleRateHz = null, pcmCarrierBitDepth = 16,
            ),
        )
        assertNull(
            LosslessPolicy.auditionDepthRejection(
                claimed = StreamFormat(codec = "aac", kbps = 320),
                prefersHiRes = false,
                streamInfoBitDepth = null, streamInfoSampleRateHz = null,
                decoderSampleRateHz = 44_100, pcmCarrierBitDepth = 32,
            ),
        )
    }

    // P0-4: status preserved -> isHttpRefusalReason matches
    // -> re-resolve path, not tombstone.
    @Test
    fun auditionErrorPreservesHttpStatus() {
        for (code in listOf(401, 403, 410, 429)) {
            val reason = LosslessPolicy.auditionErrorReason(
                "ERROR_CODE_IO_BAD_HTTP_STATUS", flac16.summary, code,
            )
            assertTrue(reason, reason.contains("HTTP $code"))
            assertTrue(reason, LosslessPolicy.isHttpRefusalReason(reason))
        }
        val noStatus = LosslessPolicy.auditionErrorReason(
            "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", flac16.summary, null,
        )
        assertFalse(LosslessPolicy.isHttpRefusalReason(noStatus))
    }

    // P0-4 open reduction: no warm open when filled or at
    // position zero; warm past zero.
    @Test
    fun headerWarmOnlyWhenItEarnsItsOpen() {
        assertFalse(LosslessPolicy.headerWarmNeeded(52_000L, true))
        assertFalse(LosslessPolicy.headerWarmNeeded(0L, false))
        assertTrue(LosslessPolicy.headerWarmNeeded(52_000L, false))
    }
}
