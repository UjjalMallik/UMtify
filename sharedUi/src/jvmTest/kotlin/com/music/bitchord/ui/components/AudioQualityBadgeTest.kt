package com.music.bitchord.ui.components

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Type Only quality badge states only factual quality: Hi-Res only past
 * 16-bit/48 kHz lossless, extension only for unambiguous containers,
 * unknown quality gets no badge.
 */
class AudioQualityBadgeTest {

    @Test
    fun `hi-res only for genuine hi-res lossless`() {
        assertEquals(
            QualityBadgeInfo("Hi-Res", "FLAC 24", QualityBadgeStyle.GOLD, QualityBadgeKind.HI_RES),
            qualityBadgeInfo("flac", bitDepth = 24, sampleRateHz = 96_000),
        )
        assertEquals(
            QualityBadgeInfo("Hi-Res", "FLAC 96K", QualityBadgeStyle.GOLD, QualityBadgeKind.HI_RES),
            qualityBadgeInfo("flac", bitDepth = 16, sampleRateHz = 96_000),
        )
        assertEquals(
            QualityBadgeInfo("FLAC", "16-BIT", QualityBadgeStyle.GOLD),
            qualityBadgeInfo("flac", bitDepth = 16, sampleRateHz = 44_100),
        )
        // A 192 kHz lossy stream is still lossy.
        assertEquals(
            QualityBadgeInfo("Opus", "160", QualityBadgeStyle.PLATINUM),
            qualityBadgeInfo("opus", sampleRateHz = 192_000, kbps = 160),
        )
    }

    @Test
    fun `unknown quality gets no badge`() {
        assertNull(qualityBadgeInfo(null))
        assertNull(qualityBadgeInfo("unknown-codec"))
        assertNull(qualityBadgeFromDownloadFormat("OFFLINE"))
        assertNull(qualityBadgeFromDownloadFormat("Qobuz · 37.2 MB"))
        assertNull(qualityBadgeFromDownloadFormat(null))
    }

    @Test
    fun `download badge string parsed for exactly what it states`() {
        assertEquals(
            QualityBadgeInfo("Hi-Res", "FLAC 24", QualityBadgeStyle.GOLD, QualityBadgeKind.HI_RES),
            qualityBadgeFromDownloadFormat("FLAC · 24-bit · 96 kHz"),
        )
        assertEquals(
            QualityBadgeInfo("FLAC", "AUDIO", QualityBadgeStyle.GOLD),
            qualityBadgeFromDownloadFormat("FLAC"),
        )
        assertEquals(
            QualityBadgeInfo("AAC", "320", QualityBadgeStyle.PLATINUM),
            qualityBadgeFromDownloadFormat("AAC · 320 kbps"),
        )
        assertEquals(
            QualityBadgeInfo("Dolby", "ATMOS", QualityBadgeStyle.BLACK_GOLD, QualityBadgeKind.DOLBY_ATMOS),
            qualityBadgeFromDownloadFormat("DOLBY ATMOS"),
        )
        // Plain Dolby wording is not proof of Atmos: no Atmos artwork.
        assertEquals(
            QualityBadgeInfo("Dolby", "DIGITAL+", QualityBadgeStyle.PLATINUM),
            qualityBadgeFromDownloadFormat("DOLBY"),
        )
    }

    @Test
    fun `extension is container truth only when unambiguous`() {
        assertEquals(
            QualityBadgeInfo("FLAC", "AUDIO", QualityBadgeStyle.GOLD),
            qualityBadgeFromExtension("/music/song.flac"),
        )
        assertEquals(
            QualityBadgeInfo("MP3", "AUDIO", QualityBadgeStyle.PLATINUM),
            qualityBadgeFromExtension("/music/song.mp3"),
        )
        // m4a/mp4/webm can be AAC, ALAC or E-AC-3: no badge from extension.
        assertNull(qualityBadgeFromExtension("/music/song.m4a"))
        assertNull(qualityBadgeFromExtension("/music/song.mp4"))
        assertNull(qualityBadgeFromExtension("content://media/external/audio/media/123"))
    }

    @Test
    fun `song structured facts win over download string and extension`() {
        val song = Song(
            videoId = "x", title = "T", artist = "A", thumbnailUrl = null,
            localPath = "/music/song.flac",
            downloadFormat = "FLAC",
            audioCodec = "flac", audioBitDepth = 24, audioSampleRateHz = 96_000,
        )
        assertEquals(
            QualityBadgeInfo("Hi-Res", "FLAC 24", QualityBadgeStyle.GOLD, QualityBadgeKind.HI_RES),
            song.qualityBadge(),
        )
    }

    @Test
    fun `offline download badges from probed file facts like a local file`() {
        // Cache exports and adopted files persist only "OFFLINE" as their
        // download format and sit behind a MediaStore uri with no
        // extension: neither states a codec, so the badge comes from the
        // quality probed out of the file itself.
        val song = Song(
            videoId = "x", title = "T", artist = "A", thumbnailUrl = null,
            localUri = "content://media/external/audio/media/123",
            downloadFormat = "OFFLINE",
            audioCodec = "aac", audioSampleRateHz = 44_100, audioKbps = 256,
        )
        assertEquals(
            QualityBadgeInfo("AAC", "256", QualityBadgeStyle.PLATINUM),
            song.qualityBadge(),
        )
        // The negative cache is not a codec: still no badge.
        assertNull(song.copy(audioCodec = "unknown", audioKbps = null).qualityBadge())
    }

    @Test
    fun `measured mime classification`() {
        assertEquals(
            QualityBadgeInfo("Hi-Res", "FLAC 24", QualityBadgeStyle.GOLD, QualityBadgeKind.HI_RES),
            qualityBadgeFromMeasured("audio/flac", 24, 96_000, 2898, null),
        )
        assertEquals(
            QualityBadgeInfo("Opus", "160", QualityBadgeStyle.PLATINUM),
            qualityBadgeFromMeasured("audio/opus", null, 48_000, 160, null),
        )
        assertEquals(
            QualityBadgeInfo("DSD", "DSD64", QualityBadgeStyle.BLACK_GOLD),
            qualityBadgeFromMeasured("audio/raw", null, 2_822_400, null, "DSF"),
        )
        assertNull(qualityBadgeFromMeasured(null, null, null, null, null))
    }
}
