package com.music.bitchord.ui.player

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.AudioQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Now Playing quality badge must never be blank: every loading,
 * switching, playing and local state resolves to a named tier.
 */
class PlaybackQualityBadgeTest {

    private fun badge(
        isLoading: Boolean = false,
        stillRacing: Boolean = false,
        losslessRequested: Boolean = false,
        requestedQuality: AudioQuality = AudioQuality.HIGH,
        isLocal: Boolean = false,
        nerdStats: NerdStats.Snapshot? = null,
    ) = playbackQualityBadge(
        isLoading = isLoading,
        stillRacing = stillRacing,
        losslessRequested = losslessRequested,
        requestedQuality = requestedQuality,
        isLocal = isLocal,
        nerdStats = nerdStats,
    )

    private fun snapshot(mimeType: String?, kbps: Int?, bitDepth: Int? = null, sampleRateHz: Int? = 44100) =
        NerdStats.Snapshot(
            mimeType = mimeType,
            bitrateKbps = kbps,
            sampleRateHz = sampleRateHz,
            channels = 2,
            bitDepth = bitDepth,
        )

    @Test
    fun `measured lossless and hi-res win over intent`() {
        assertEquals(
            PlaybackQualityBadge.LOSSLESS,
            badge(nerdStats = snapshot("audio/flac", 925, bitDepth = 16)),
        )
        assertEquals(
            PlaybackQualityBadge.HI_RES_LOSSLESS,
            badge(nerdStats = snapshot("audio/flac", 2900, bitDepth = 24, sampleRateHz = 96000)),
        )
    }

    @Test
    fun `measured lossy tiers are named, never blank and never lossless`() {
        assertEquals(
            PlaybackQualityBadge.HIGH,
            badge(nerdStats = snapshot("audio/mp4a-latm", 320)),
        )
        // The old blank state: YouTube's ~160kbps Opus.
        assertEquals(
            PlaybackQualityBadge.MEDIUM,
            badge(nerdStats = snapshot("audio/opus", 160)),
        )
        assertEquals(
            PlaybackQualityBadge.DATA_SAVER,
            badge(nerdStats = snapshot("audio/opus", 64)),
        )
    }

    @Test
    fun `loading and switching fall back to the requested tier`() {
        assertEquals(
            PlaybackQualityBadge.HIGH,
            badge(isLoading = true, nerdStats = null),
        )
        assertEquals(
            PlaybackQualityBadge.MEDIUM,
            badge(requestedQuality = AudioQuality.MEDIUM, nerdStats = null),
        )
        assertEquals(
            PlaybackQualityBadge.DATA_SAVER,
            badge(requestedQuality = AudioQuality.LOW, nerdStats = null),
        )
        assertEquals(
            PlaybackQualityBadge.UPGRADING,
            badge(
                isLoading = true,
                losslessRequested = true,
                requestedQuality = AudioQuality.LOSSLESS,
                nerdStats = null,
            ),
        )
    }

    @Test
    fun `local track without a snapshot reads Local`() {
        assertEquals(
            PlaybackQualityBadge.LOCAL,
            badge(isLocal = true, nerdStats = null),
        )
        // A snapshot with no usable rate is still not blank.
        assertEquals(
            PlaybackQualityBadge.LOCAL,
            badge(isLocal = true, nerdStats = snapshot(null, null)),
        )
        // But a measured local tier keeps its measured name.
        assertEquals(
            PlaybackQualityBadge.LOSSLESS,
            badge(isLocal = true, nerdStats = snapshot("audio/flac", 900, bitDepth = 16)),
        )
    }

    @Test
    fun `racing lossless keeps the upgrading badge until measured lossless`() {
        assertEquals(
            PlaybackQualityBadge.UPGRADING,
            badge(stillRacing = true, nerdStats = snapshot("audio/opus", 160)),
        )
        assertEquals(
            PlaybackQualityBadge.LOSSLESS,
            badge(stillRacing = true, nerdStats = snapshot("audio/flac", 925, bitDepth = 16)),
        )
    }

    @Test
    fun `seek rebuffer does not flash upgrading over a settled lossy track`() {
        assertEquals(
            PlaybackQualityBadge.MEDIUM,
            badge(
                isLoading = true,
                losslessRequested = true,
                requestedQuality = AudioQuality.LOSSLESS,
                nerdStats = snapshot("audio/opus", 160),
            ),
        )
    }

    @Test
    fun `every combination resolves to a badge`() {
        val snapshots = listOf(
            null,
            snapshot(null, null),
            snapshot("audio/opus", 64),
            snapshot("audio/opus", 160),
            snapshot("audio/mp4a-latm", 320),
            snapshot("audio/flac", 925, bitDepth = 16),
        )
        for (quality in AudioQuality.entries) {
            for (stats in snapshots) {
                for (loading in listOf(false, true)) {
                    for (local in listOf(false, true)) {
                        val result = badge(
                            isLoading = loading,
                            losslessRequested = quality == AudioQuality.LOSSLESS,
                            requestedQuality = quality,
                            isLocal = local,
                            nerdStats = stats,
                        )
                        assertTrue(result.name.isNotEmpty())
                    }
                }
            }
        }
    }
}
