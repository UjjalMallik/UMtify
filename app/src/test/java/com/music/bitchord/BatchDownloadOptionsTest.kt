package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.download.BatchDownloadOptions
import com.music.bitchord.download.BatchDownloadOptions.TierKind
import com.music.bitchord.download.DownloadFormatOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Combined-size maths for the playlist batch download sheet: per-track
 * format options (whose ids never align across tracks) group into quality
 * tiers whose totals are the sum of resolved content lengths, with
 * duration × bitrate estimates flagged rather than passed off as exact.
 */
class BatchDownloadOptionsTest {

    private fun song(id: String, durationText: String? = "3:30") = Song(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        thumbnailUrl = null,
        durationText = durationText,
    )

    private fun option(
        id: String,
        codec: String,
        kbps: Int? = null,
        sizeBytes: Long? = null,
        estimated: Boolean = false,
        lossless: Boolean = false,
        bitDepth: Int? = null,
        sampleRateHz: Int? = null,
        atmos: Boolean = false,
        ext: String = codec,
    ) = DownloadFormatOption(
        id = id,
        label = id,
        codec = codec,
        bitrateKbps = kbps,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
        sizeBytes = sizeBytes,
        isEstimatedSize = estimated,
        formattedSize = "",
        streamUrl = "https://example.invalid/$id",
        fileExtension = ext,
        isLossless = lossless,
        isDolbyAtmos = atmos,
    )

    @Test
    fun `tiers group across tracks and sum exact sizes`() {
        val songs = listOf(song("a"), song("b"), song("c"))
        val tiers = BatchDownloadOptions.aggregate(
            songs,
            mapOf(
                "a" to listOf(
                    option("x_flac_0", "flac", sizeBytes = 30_000_000, lossless = true, bitDepth = 16),
                    option("x_opus_1", "opus", kbps = 160, sizeBytes = 4_000_000),
                ),
                "b" to listOf(
                    option("y_flac_7", "flac", sizeBytes = 32_000_000, lossless = true, bitDepth = 16),
                    option("y_opus_2", "opus", kbps = 160, sizeBytes = 5_000_000),
                ),
                "c" to listOf(
                    option("z_flac_3", "flac", sizeBytes = 28_000_000, lossless = true, bitDepth = 16),
                    option("z_opus_9", "opus", kbps = 160, sizeBytes = 4_500_000),
                ),
            ),
        )
        assertEquals(listOf(TierKind.LOSSLESS, TierKind.OPUS), tiers.map { it.kind })
        val flac = tiers[0]
        assertEquals(3, flac.coveredTracks)
        assertTrue(flac.isComplete)
        assertEquals(90_000_000L, flac.totalBytes)
        assertFalse(flac.anyEstimated)
        assertEquals("90 MB", flac.formattedTotal)
        assertEquals(setOf("a", "b", "c"), flac.optionsByVideoId.keys)
        assertEquals(13_500_000L, tiers[1].totalBytes)
    }

    @Test
    fun `partial coverage is reported, not hidden`() {
        val songs = listOf(song("a"), song("b"))
        val tiers = BatchDownloadOptions.aggregate(
            songs,
            mapOf(
                "a" to listOf(option("f", "flac", sizeBytes = 30_000_000, lossless = true)),
                "b" to listOf(option("o", "opus", kbps = 160, sizeBytes = 4_000_000)),
            ),
        )
        val flac = tiers.first { it.kind == TierKind.LOSSLESS }
        assertEquals(1, flac.coveredTracks)
        assertEquals(2, flac.totalTracks)
        assertFalse(flac.isComplete)
    }

    @Test
    fun `estimated sizes flag the tier and keep the tilde`() {
        val tiers = BatchDownloadOptions.aggregate(
            listOf(song("a")),
            mapOf("a" to listOf(option("o", "opus", kbps = 160, sizeBytes = 4_200_000, estimated = true))),
        )
        assertTrue(tiers.single().anyEstimated)
        assertEquals("~4 MB", tiers.single().formattedTotal)
    }

    @Test
    fun `missing size falls back to duration times bitrate`() {
        // 3:30 at 160 kbps = 160_000/8 * 210 = 4_200_000 bytes.
        val (bytes, estimated) = BatchDownloadOptions.sizeOf(
            song("a", "3:30"),
            option("o", "opus", kbps = 160),
        )
        assertEquals(4_200_000L, bytes)
        assertTrue(estimated)
    }

    @Test
    fun `missing duration uses the default track length`() {
        val (bytes, _) = BatchDownloadOptions.sizeOf(
            song("a", null),
            option("o", "opus", kbps = 160),
        )
        assertEquals(160_000L / 8 * 210, bytes)
    }

    @Test
    fun `duplicate video ids count once`() {
        val tiers = BatchDownloadOptions.aggregate(
            listOf(song("a"), song("a")),
            mapOf("a" to listOf(option("o", "opus", kbps = 160, sizeBytes = 4_000_000))),
        )
        assertEquals(1, tiers.single().totalTracks)
        assertEquals(4_000_000L, tiers.single().totalBytes)
    }

    @Test
    fun `best option per track and tier prefers exact size then bitrate`() {
        val tiers = BatchDownloadOptions.aggregate(
            listOf(song("a")),
            mapOf(
                "a" to listOf(
                    option("est", "opus", kbps = 160, sizeBytes = 9_000_000, estimated = true),
                    option("exact", "opus", kbps = 128, sizeBytes = 3_000_000),
                ),
            ),
        )
        assertEquals("exact", tiers.single().optionsByVideoId["a"]?.id)
        assertFalse(tiers.single().anyEstimated)
    }

    @Test
    fun `tier kinds split atmos, hi-res, lossless and lossy rungs`() {
        assertEquals(TierKind.ATMOS, BatchDownloadOptions.tierKindOf(option("d", "eac3", atmos = true)))
        assertEquals(
            TierKind.HI_RES_LOSSLESS,
            BatchDownloadOptions.tierKindOf(option("h", "flac", lossless = true, bitDepth = 24)),
        )
        assertEquals(
            TierKind.HI_RES_LOSSLESS,
            BatchDownloadOptions.tierKindOf(option("h2", "flac", lossless = true, bitDepth = 16, sampleRateHz = 96_000)),
        )
        assertEquals(
            TierKind.LOSSLESS,
            BatchDownloadOptions.tierKindOf(option("l", "flac", lossless = true, bitDepth = 16, sampleRateHz = 44_100)),
        )
        assertEquals(TierKind.OPUS_HIGH, BatchDownloadOptions.tierKindOf(option("o", "opus", kbps = 256)))
        assertEquals(TierKind.OPUS, BatchDownloadOptions.tierKindOf(option("o2", "opus", kbps = 160)))
        assertEquals(TierKind.AAC_HIGH, BatchDownloadOptions.tierKindOf(option("m", "aac", kbps = 320, ext = "m4a")))
        assertEquals(TierKind.AAC, BatchDownloadOptions.tierKindOf(option("m2", "aac", kbps = 128, ext = "m4a")))
        assertEquals(TierKind.MP3, BatchDownloadOptions.tierKindOf(option("p", "mp3", kbps = 320)))
    }

    @Test
    fun `formatBytes wording`() {
        assertEquals("~63 MB", BatchDownloadOptions.formatBytes(63_000_000, estimated = true))
        assertEquals("112 MB", BatchDownloadOptions.formatBytes(112_000_000, estimated = false))
        assertEquals("1.2 GB", BatchDownloadOptions.formatBytes(1_200_000_000, estimated = false))
        assertEquals("500 KB", BatchDownloadOptions.formatBytes(500_000, estimated = false))
        assertEquals("42 B", BatchDownloadOptions.formatBytes(42, estimated = false))
    }

    @Test
    fun `empty selection aggregates to nothing`() {
        assertTrue(BatchDownloadOptions.aggregate(emptyList(), emptyMap()).isEmpty())
        assertTrue(
            BatchDownloadOptions.aggregate(listOf(song("a")), emptyMap()).isEmpty(),
        )
    }
}
