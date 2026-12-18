package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Strict Lossless vs Hi-Res Lossless semantics.
 *
 * The network ceiling (On Wi-Fi: Lossless) decides whether lossless
 * may run; the Lossless quality selector decides the tier inside it.
 * There is no conflict between the two: `On Wi-Fi: Lossless` +
 * `Lossless quality: Hi-Res Lossless` means "lossless allowed, and
 * within it prefer 24-bit".
 *
 *  - Lossless selected: 16-bit FLAC only, never 24-bit, on every
 *    selection path (policy best, picker-cache reuse, row order,
 *    swap worthiness).
 *  - Hi-Res Lossless selected: 24-bit first, 16-bit fallback, and a
 *    16-bit/96kHz stream is fallback tier (Stage 3 keeps hunting),
 *    never a permanent settle badged as Hi-Res.
 */
class StrictLosslessTierTest {

    private val flac16 = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100)
    private val flac16_96 = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 96_000)
    private val flac24 = StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 48_000)
    private val unstated = StreamFormat(codec = "flac", sampleRateHz = 44_100)

    private fun stream(url: String, format: StreamFormat, name: String? = null) =
        SourceStream(url = url, format = format, sourceName = name, durationSec = 200)

    @Test
    fun `plain lossless tier allows 16-bit only`() {
        assertTrue(LosslessPolicy.tierAllowed(flac16, prefersHiRes = false))
        assertTrue(LosslessPolicy.tierAllowed(unstated, prefersHiRes = false))
        assertFalse(LosslessPolicy.tierAllowed(flac24, prefersHiRes = false))
        assertFalse(LosslessPolicy.tierAllowed(flac16_96, prefersHiRes = false))
        // Lossy is not this gate's business; wanted Atmos is exempt.
        assertTrue(
            LosslessPolicy.tierAllowed(
                StreamFormat(codec = "aac", kbps = 320), prefersHiRes = false,
            ),
        )
        // Hi-Res allows both tiers.
        assertTrue(LosslessPolicy.tierAllowed(flac16, prefersHiRes = true))
        assertTrue(LosslessPolicy.tierAllowed(flac24, prefersHiRes = true))
    }

    @Test
    fun `hi-res preferred tier is stated 24-bit only`() {
        assertTrue(LosslessPolicy.isPreferredTier(flac24, prefersHiRes = true))
        assertFalse(LosslessPolicy.isPreferredTier(flac16, prefersHiRes = true))
        // 16/96 used to count as preferred by sample rate and settle
        // permanently; now it is the fallback tier.
        assertFalse(LosslessPolicy.isPreferredTier(flac16_96, prefersHiRes = true))
        assertTrue(LosslessPolicy.isPreferredTier(flac16, prefersHiRes = false))
        assertFalse(LosslessPolicy.isPreferredTier(flac24, prefersHiRes = false))
        // A ready 16/96 under Hi-Res settles only after the grace,
        // like any 16-bit fallback (Stage 3 then hunts 24-bit).
        val candidate = LosslessPolicy.Candidate(
            stream("https://x/1696.flac", flac16_96), sourceRank = 0,
        )
        assertFalse(LosslessPolicy.maySettle(candidate, false, true, 0L, true))
        assertTrue(
            LosslessPolicy.maySettle(
                candidate, false, true,
                LosslessPolicy.PREFERRED_TIER_GRACE_MS, true,
            ),
        )
    }

    @Test
    fun `picker cache reuse obeys the tier in both directions`() {
        val target = TrackMatcher.Target(
            title = "Nadiyon Paar", artist = "Artist", durationSec = 200,
        )
        val playing = StreamFormat(codec = "aac", kbps = 320)
        // Cache order is 24-bit first (stored sorted by depth).
        val cached = listOf(
            stream("https://x/netease24.flac", flac24, "NetEase Hi-Res"),
            stream("https://x/qobuz16.flac", flac16, "Qobuz"),
        )
        // Plain Lossless: the 24-bit row is dropped, 16-bit Qobuz wins.
        assertEquals(
            listOf("https://x/qobuz16.flac"),
            SourceResolver.cachedPickerCandidates(
                cached, playing, target, prefersHiRes = false,
            ).map { it.url },
        )
        // Hi-Res: 24-bit first, 16-bit kept as audition fallback.
        assertEquals(
            listOf("https://x/netease24.flac", "https://x/qobuz16.flac"),
            SourceResolver.cachedPickerCandidates(
                cached, playing, target, prefersHiRes = true,
            ).map { it.url },
        )
        // Plain with only 24-bit cached: empty, so a fresh 16-bit
        // search runs instead of reusing the wrong tier.
        assertTrue(
            SourceResolver.cachedPickerCandidates(
                listOf(cached.first()), playing, target, prefersHiRes = false,
            ).isEmpty(),
        )
    }

    @Test
    fun `catalogue row order follows the tier selector`() {
        val target = TrackMatcher.Target(
            title = "Song", artist = "Artist", durationSec = 200,
        )
        fun row(id: String, hiRes: Boolean) = Song(
            videoId = id, title = "Song", artist = "Artist", thumbnailUrl = null,
            durationText = "3:20",
            sourceQuality = "LOSSLESS", sourceHiRes = hiRes,
        )
        val rows = listOf(row("hi", hiRes = true), row("cd", hiRes = false))
        assertEquals(
            listOf("hi", "cd"),
            SourceResolver.preferred(rows, target, true, prefersHiRes = true)
                .map { it.videoId },
        )
        // Plain Lossless never opens a Hi-Res-advertising row.
        assertEquals(
            listOf("cd"),
            SourceResolver.preferred(rows, target, true, prefersHiRes = false)
                .map { it.videoId },
        )
    }

    @Test
    fun `swap worthiness refuses 24-bit under plain lossless`() {
        val tier = AppSettings.losslessQualityTier.value
        try {
            val playing = StreamFormat(codec = "aac", kbps = 320)
            AppSettings.losslessQualityTier.value = "LOSSLESS"
            assertFalse(SourceResolver.worthSwapping(flac24, playing))
            assertFalse(SourceResolver.worthSwapping(flac16_96, playing))
            assertTrue(SourceResolver.worthSwapping(flac16, playing))
            AppSettings.losslessQualityTier.value = "HI_RES_LOSSLESS"
            assertTrue(SourceResolver.worthSwapping(flac24, playing))
            assertTrue(SourceResolver.worthSwapping(flac16, playing))
        } finally {
            AppSettings.losslessQualityTier.value = tier
        }
    }
}
