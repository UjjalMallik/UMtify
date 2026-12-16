package com.music.bitchord

import com.music.bitchord.data.remote.EmbeddedArt
import com.music.bitchord.playback.decodeSampledArtBytes
import com.music.bitchord.playback.readBoundedArtBytes
import com.music.bitchord.ui.components.calculateInSampleSize
import com.music.bitchord.ui.components.extractFlacPictureFromStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * Track D perf/stability guards: long-side bitmap sampling (a wide
 * cover must not decode thousands of pixels wide for a thumbnail) and
 * the embedded-picture byte caps (a hostile tag must not allocate tens
 * of megabytes per extraction).
 */
class PerfStabilityTest {

    @Test
    fun `sample size follows the long side for wide art`() {
        // The old both-dimensions loop sampled this only 2x (4000px wide
        // decoded for a 128px thumb).
        assertEquals(32, calculateInSampleSize(8000, 500, 128))
        assertEquals(32, calculateInSampleSize(500, 8000, 128))
    }

    @Test
    fun `sample size for square art stays at or above the cap`() {
        assertEquals(4, calculateInSampleSize(4000, 4000, 544))
        assertEquals(2, calculateInSampleSize(1088, 1088, 544))
        assertEquals(1, calculateInSampleSize(544, 544, 544))
        assertEquals(1, calculateInSampleSize(320, 240, 544))
    }

    @Test
    fun `sample size tolerates degenerate dimensions`() {
        assertEquals(1, calculateInSampleSize(0, 0, 128))
        assertEquals(1, calculateInSampleSize(-5, 100, 128))
        assertEquals(1, calculateInSampleSize(100, 100, 0))
    }

    @Test
    fun `flac picture over the cap is refused`() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeBytes("fLaC")
            out.writeByte(0x86) // last block, type 6 (PICTURE)
            out.writeByte(0); out.writeByte(0); out.writeByte(40) // block length
            out.writeInt(3) // picture type
            out.writeInt(0) // mime length
            out.writeInt(0) // description length
            out.writeInt(4000); out.writeInt(4000)
            out.writeInt(24); out.writeInt(0)
            out.writeInt(35_000_000) // picture data length, over the cap
        }
        assertNull(extractFlacPictureFromStream(ByteArrayInputStream(bytes.toByteArray())))
    }

    @Test
    fun `id3 tag over the cap is not read whole`() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeBytes("ID3")
            out.writeByte(3); out.writeByte(0); out.writeByte(0)
            // Synchsafe tag size: 25,000,000.
            val size = 25_000_000
            out.writeByte((size shr 21) and 0x7F)
            out.writeByte((size shr 14) and 0x7F)
            out.writeByte((size shr 7) and 0x7F)
            out.writeByte(size and 0x7F)
        }
        assertNull(extractFlacPictureFromStream(ByteArrayInputStream(bytes.toByteArray())))
    }

    @Test
    fun `bounded art read refuses oversized streams`() {
        val big = ByteArray(EmbeddedArt.MAX_PICTURE_BYTES + 1)
        assertNull(readBoundedArtBytes(ByteArrayInputStream(big)))
        assertNull(decodeSampledArtBytes(big, 512))
    }

    @Test
    fun `bounded art read passes small streams through`() {
        val small = byteArrayOf(1, 2, 3)
        assertEquals(3, readBoundedArtBytes(ByteArrayInputStream(small))?.size)
    }
}
