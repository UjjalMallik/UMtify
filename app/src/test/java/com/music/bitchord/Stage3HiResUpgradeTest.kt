package com.music.bitchord

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.playback.QualityUpgrade
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stage 3: the silent 16-bit → 24-bit Hi-Res upgrade, and the
 * duplicate 16-bit picker row it was reported alongside.
 *
 * On device (Wi-Fi, Lossless + Hi-Res tier): Tere Ishq Mein plays
 * `FLAC · 16-bit · 44.1 kHz · 1411 kbps · Qobuz` while the picker
 * lists `FLAC · 24-bit Hi-Res` (48 kHz · 1619 kbps · 50.6 MB);
 * Mirch Masala lists 24-bit (48 kHz · 2898 kbps · 124.4 MB)
 * beside Qobuz (1411 kbps · 40.4 MB) and a generic `FLAC · 16-bit`
 * row (941 kbps · 40.4 MB) — the same 16-bit file twice, once at
 * its uncompressed PCM rate and once at its compressed rate.
 */
class Stage3HiResUpgradeTest {

    private val playing16 = StreamFormat(
        codec = "flac", kbps = 1411, sampleRateHz = 44_100, bitDepth = 16,
    )
    private val hiRes24 = StreamFormat(
        codec = "flac", kbps = 1619, sampleRateHz = 48_000, bitDepth = 24,
    )

    private fun stream(
        url: String,
        format: StreamFormat,
        sourceName: String? = null,
        durationSec: Int? = null,
    ) = SourceStream(
        url = url,
        format = format,
        sourceName = sourceName,
        durationSec = durationSec,
    )

    // ---- (c) network policy ------------------------------------------

    @Test
    fun `stage 3 needs unmetered wifi lossless ceiling and hi-res tier`() {
        fun allowed(
            quality: AudioQuality = AudioQuality.LOSSLESS,
            streaming: Boolean = true,
            metered: Boolean? = false,
            prefersHiRes: Boolean = true,
            playing: StreamFormat? = playing16,
        ) = LosslessPolicy.stage3Allowed(
            quality, streaming, metered, prefersHiRes, playing,
        )

        assertTrue(allowed())
        // Metered/mobile data never gets the heavy 24-bit upgrade,
        // even at a Lossless mobile ceiling.
        assertFalse(allowed(metered = true))
        // Unknown network is not permission.
        assertFalse(allowed(metered = null))
        // Non-lossless ceiling / streaming switch off: no lossless
        // work at all, Stage 3 included.
        assertFalse(allowed(quality = AudioQuality.HIGH))
        assertFalse(allowed(streaming = false))
        // Plain Lossless (16-bit) tier selected: do not upgrade
        // past the listener's own setting.
        assertFalse(allowed(prefersHiRes = false))
        // Nothing to upgrade from: already 24-bit, lossy, unknown.
        assertFalse(allowed(playing = hiRes24))
        assertFalse(allowed(playing = StreamFormat(codec = "aac", kbps = 320)))
        assertFalse(allowed(playing = null))
    }

    @Test
    fun `resolver gate refuses stage 3 on metered data at lossless ceiling`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val streaming = AppSettings.enableLosslessStreaming.value
        val tier = AppSettings.losslessQualityTier.value
        val ceiling = AppSettings.streamCeilingOverride.value
        try {
            AppSettings.streamCeilingOverride.value = null
            AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
            AppSettings.audioQualityCellular.value = AudioQuality.LOSSLESS
            AppSettings.enableLosslessStreaming.value = true
            AppSettings.losslessQualityTier.value = "HI_RES_LOSSLESS"

            AppSettings.meteredConnection.value = false
            assertTrue(SourceResolver.stage3AllowedNow(playing16))
            assertTrue(SourceResolver.stage3GateNow())

            // Mobile data at a Lossless ceiling: 16-bit may play,
            // the 50-125 MB 24-bit check may not run.
            AppSettings.meteredConnection.value = true
            assertTrue(SourceResolver.losslessAllowedNow())
            assertFalse(SourceResolver.stage3AllowedNow(playing16))
            assertFalse(SourceResolver.stage3GateNow())

            AppSettings.meteredConnection.value = false
            AppSettings.losslessQualityTier.value = "LOSSLESS"
            assertFalse(SourceResolver.stage3AllowedNow(playing16))
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.enableLosslessStreaming.value = streaming
            AppSettings.losslessQualityTier.value = tier
            AppSettings.streamCeilingOverride.value = ceiling
        }
    }

    @Test
    fun `only stated 24-bit depth counts as a hi-res candidate`() {
        assertTrue(LosslessPolicy.is24BitHiRes(hiRes24))
        assertTrue(LosslessPolicy.is16BitLossless(playing16))
        // 16-bit/96kHz is not the 24-bit stream Stage 3 promises, and
        // it IS the 16-bit tier Stage 3 upgrades from — it must not
        // settle permanently under a Hi-Res preference.
        val sixteen96 = StreamFormat(codec = "flac", sampleRateHz = 96_000, bitDepth = 16)
        assertFalse(LosslessPolicy.is24BitHiRes(sixteen96))
        assertTrue(LosslessPolicy.is16BitLossless(sixteen96))
        // Unstated depth earns neither label.
        val unstated = StreamFormat(codec = "flac", sampleRateHz = 48_000)
        assertFalse(LosslessPolicy.is24BitHiRes(unstated))
        assertTrue(LosslessPolicy.is16BitLossless(unstated))
    }

    // ---- bounded window + throughput ---------------------------------

    @Test
    fun `stage 3 window is forty-five seconds with audition reserve`() {
        assertEquals(45_000L, LosslessPolicy.STAGE3_TOTAL_BUDGET_MS)
        assertEquals(15_000L, LosslessPolicy.STAGE3_AUDITION_TIMEOUT_MS)
        assertEquals(
            29_000L,
            LosslessPolicy.stage3SearchBudgetMs(LosslessPolicy.STAGE3_TOTAL_BUDGET_MS),
        )
        // A late candidate gets only what is left; past the reserve
        // no search fits at all.
        assertEquals(0L, LosslessPolicy.stage3SearchBudgetMs(9_000L))
        assertEquals(
            30_000L,
            LosslessPolicy.stage3RemainingMs(startedAtMs = 1_000L, nowMs = 16_000L),
        )
        assertEquals(
            0L,
            LosslessPolicy.stage3RemainingMs(startedAtMs = 1_000L, nowMs = 99_000L),
        )
    }

    @Test
    fun `throughput proof accepts healthy wifi and refuses a trickle`() {
        // Mirch Masala shape: 2898 kbps, audition buffers 12s of
        // media (~4.35 MB) in 4s — well over 1.5x headroom.
        assertTrue(
            LosslessPolicy.stage3ThroughputOk(
                bytesLoaded = 4_347_000L,
                elapsedMs = 4_000L,
                bufferedAdvanceMs = 12_000L,
                requiredKbps = 2898,
            ),
        )
        // Same file on slow Wi-Fi: bytes trickle at ~2 Mbps even
        // though the buffer position claims 12s (cache shortcut).
        assertFalse(
            LosslessPolicy.stage3ThroughputOk(
                bytesLoaded = 1_750_000L,
                elapsedMs = 7_000L,
                bufferedAdvanceMs = 12_000L,
                requiredKbps = 2898,
            ),
        )
        // Buffer growing slower than the 1.20x headroom stalls
        // eventually, whatever the byte count says.
        assertFalse(
            LosslessPolicy.stage3ThroughputOk(
                bytesLoaded = 4_347_000L,
                elapsedMs = 7_000L,
                bufferedAdvanceMs = 8_000L,
                requiredKbps = 1619,
            ),
        )
        // Healthy Wi-Fi, 1690 kbps / 33.3 MB shape: delivered
        // 2400 kbps (1.42x realtime) with buffer growing 2.4x on a
        // quiet section must pass — at the old 1.5x headroom this
        // was falsely rejected and playback settled on 16-bit.
        assertTrue(
            LosslessPolicy.stage3ThroughputOk(
                bytesLoaded = 1_500_000L,
                elapsedMs = 5_000L,
                bufferedAdvanceMs = 12_000L,
                requiredKbps = 1690,
            ),
        )
        // Exactly realtime delivery still fails: no headroom to
        // rebuild buffer after any hiccup.
        assertFalse(
            LosslessPolicy.stage3ThroughputOk(
                bytesLoaded = 1_056_250L,
                elapsedMs = 5_000L,
                bufferedAdvanceMs = 12_000L,
                requiredKbps = 1690,
            ),
        )
        // Tere Ishq Mein shape at a modest but sufficient rate:
        // 1619 kbps needs ~2429 kbps sustained; 3 Mbps delivers it.
        assertTrue(
            LosslessPolicy.stage3ThroughputOk(
                bytesLoaded = 2_437_500L,
                elapsedMs = 6_500L,
                bufferedAdvanceMs = 12_000L,
                requiredKbps = 1619,
            ),
        )
        val reason = LosslessPolicy.stage3ThroughputReason(
            bytesLoaded = 1_750_000L,
            elapsedMs = 7_000L,
            bufferedAdvanceMs = 12_000L,
            requiredKbps = 2898,
        )
        assertTrue(reason.contains("2898 kbps"))
        assertTrue(reason.contains("too slow"))
    }

    @Test
    fun `required kbps prefers stated rate and estimates from pcm otherwise`() {
        assertEquals(1619, LosslessPolicy.stage3RequiredKbps(hiRes24))
        // Extension candidates often state depth/rate only:
        // 24-bit/48kHz PCM is 2304 kbps, ~0.7x compressed.
        val unstated = StreamFormat(codec = "flac", sampleRateHz = 48_000, bitDepth = 24)
        assertEquals(1612, LosslessPolicy.stage3RequiredKbps(unstated))
        // A catalogue stating the PCM rate (2117 for 24/44.1) is
        // capped at 0.85x PCM so healthy Wi-Fi is not charged
        // headroom over a rate the file never actually sustains.
        val pcmStated = StreamFormat(
            codec = "flac", sampleRateHz = 44_100, bitDepth = 24, kbps = 2117,
        )
        assertEquals(1799, LosslessPolicy.stage3RequiredKbps(pcmStated))
        // A true compressed rate below the cap is unchanged.
        val compressed = StreamFormat(
            codec = "flac", sampleRateHz = 44_100, bitDepth = 24, kbps = 1690,
        )
        assertEquals(1690, LosslessPolicy.stage3RequiredKbps(compressed))
    }

    // ---- picker-cache candidate reuse --------------------------------

    @Test
    fun `picker cache yields only the 24-bit candidate for stage 3`() {
        val target = TrackMatcher.Target(
            title = "Tere Ishq Mein", artist = "Artist", durationSec = 250,
        )
        val qobuz16 = stream(
            "https://x/qobuz16.flac", playing16, "Qobuz", durationSec = 250,
        )
        val netEase24 = stream(
            "https://x/netease24.flac", hiRes24, "Lossless FLAC", durationSec = 251,
        )
        val wrongCut24 = stream(
            "https://x/wrong.flac", hiRes24, "Lossless FLAC", durationSec = 120,
        )
        val reused = SourceResolver.cachedHiResCandidates(
            listOf(qobuz16, netEase24, netEase24, wrongCut24), target,
        )
        assertEquals(listOf(netEase24), reused)
    }

    // ---- (a) fast 16-bit kept, silent upgrade to 24-bit --------------

    @Test
    fun `stage 3 upgrades silently to 24-bit without lighting the badge`() = runBlocking {
        val mediaId = "stage3-upgrades"
        val candidate = stream(
            "https://x/netease24.flac", hiRes24, "Lossless FLAC", durationSec = 250,
        )
        QualityUpgrade.resetStage3(mediaId)
        QualityUpgrade.hiResSearchForTest = { _, _, _ -> listOf(candidate) }
        try {
            val target = TrackMatcher.Target(
                title = "Tere Ishq Mein", artist = "Artist", durationSec = 250,
            )
            val candidates = QualityUpgrade.lookForHiResCandidates(
                mediaId, target, playing16, searchBudgetMs = 11_000L,
            )
            assertEquals(listOf(candidate), candidates)
            // The whole point: 16-bit keeps playing under a plain
            // "Lossless" badge — racingLossless is never touched.
            assertFalse(mediaId in NerdStats.racingLossless.value)
            assertTrue(QualityUpgrade.isStage3Running(mediaId))
            assertTrue(
                NerdStats.losslessUpgradeStatusFor(mediaId)
                    ?.contains("Hi-Res check") == true,
            )

            val swapped = QualityUpgrade.tryStage3Candidates(mediaId, candidates) {
                // What swapIn does on a landed swap.
                QualityUpgrade.onStage3SwapSuccess(mediaId, it)
                QualityUpgrade.CandidateOutcome.SWAPPED to null
            }
            assertEquals(candidate, swapped)
            assertTrue(QualityUpgrade.isStage3Settled(mediaId))
            assertFalse(QualityUpgrade.isStage3Running(mediaId))
            assertFalse(mediaId in NerdStats.racingLossless.value)
            val status = NerdStats.losslessUpgradeStatusFor(mediaId).orEmpty()
            assertTrue(status.contains("Hi-Res Lossless"))
            assertTrue(status.contains("24-bit"))
            assertTrue(status.contains("1619 kbps"))

            // Once per playback: no second check, no retry loop.
            assertFalse(QualityUpgrade.beginStage3(mediaId))
        } finally {
            QualityUpgrade.hiResSearchForTest = null
            QualityUpgrade.resetStage3(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    // ---- (b) staying on 16-bit smoothly ------------------------------

    @Test
    fun `stage 3 stays on 16-bit with reason when no 24-bit exists`() = runBlocking {
        val mediaId = "stage3-none"
        QualityUpgrade.resetStage3(mediaId)
        QualityUpgrade.hiResSearchForTest = { _, _, _ -> emptyList() }
        try {
            val target = TrackMatcher.Target(
                title = "Song", artist = "Artist", durationSec = 200,
            )
            val candidates = QualityUpgrade.lookForHiResCandidates(
                mediaId, target, playing16, searchBudgetMs = 11_000L,
            )
            assertTrue(candidates.isEmpty())
            assertTrue(QualityUpgrade.isStage3Settled(mediaId))
            assertFalse(QualityUpgrade.isStage3Running(mediaId))
            assertFalse(mediaId in NerdStats.racingLossless.value)
            val status = NerdStats.losslessUpgradeStatusFor(mediaId).orEmpty()
            assertTrue(status.contains("staying on 16-bit Lossless"))
            assertTrue(status.contains("no 24-bit"))
        } finally {
            QualityUpgrade.hiResSearchForTest = null
            QualityUpgrade.resetStage3(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `stage 3 stays on 16-bit when the 24-bit audition is too slow`() = runBlocking {
        val mediaId = "stage3-slow"
        val candidate = stream(
            "https://x/heavy24.flac",
            StreamFormat(codec = "flac", kbps = 2898, sampleRateHz = 48_000, bitDepth = 24),
            "Lossless FLAC",
            durationSec = 343,
        )
        QualityUpgrade.resetStage3(mediaId)
        QualityUpgrade.hiResSearchForTest = { _, _, _ -> listOf(candidate) }
        try {
            val target = TrackMatcher.Target(
                title = "Mirch Masala", artist = "Artist", durationSec = 343,
            )
            val candidates = QualityUpgrade.lookForHiResCandidates(
                mediaId, target, playing16, searchBudgetMs = 11_000L,
            )
            val reason = LosslessPolicy.stage3ThroughputReason(
                bytesLoaded = 1_750_000L,
                elapsedMs = 7_000L,
                bufferedAdvanceMs = 12_000L,
                requiredKbps = 2898,
            )
            val swapped = QualityUpgrade.tryStage3Candidates(mediaId, candidates) {
                QualityUpgrade.CandidateOutcome.AUDITION_FAILED to reason
            }
            assertEquals(null, swapped)
            assertTrue(QualityUpgrade.isStage3Settled(mediaId))
            assertFalse(mediaId in NerdStats.racingLossless.value)
            val status = NerdStats.losslessUpgradeStatusFor(mediaId).orEmpty()
            assertTrue(status.contains("staying on 16-bit Lossless"))
            assertTrue(status.contains("throughput too slow"))
        } finally {
            QualityUpgrade.hiResSearchForTest = null
            QualityUpgrade.resetStage3(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `stage 3 cancel leaves no badge and re-arms on resume`() {
        val mediaId = "stage3-cancel"
        QualityUpgrade.resetStage3(mediaId)
        try {
            assertTrue(QualityUpgrade.beginStage3(mediaId))
            assertFalse(mediaId in NerdStats.racingLossless.value)
            QualityUpgrade.cancelStage3(mediaId, "cancelled (paused/stopped)")
            assertFalse(QualityUpgrade.isStage3Running(mediaId))
            assertFalse(QualityUpgrade.isStage3Settled(mediaId))
            assertFalse(mediaId in NerdStats.racingLossless.value)
            assertTrue(
                NerdStats.losslessUpgradeStatusFor(mediaId)
                    ?.contains("staying on 16-bit Lossless") == true,
            )
            // Resume re-offers the check, like Stage 2.
            assertTrue(QualityUpgrade.beginStage3(mediaId))
            QualityUpgrade.cancelStage3(mediaId, "cancelled (queue moved on)")
        } finally {
            QualityUpgrade.resetStage3(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    // ---- (d) duplicate 16-bit picker row -----------------------------

    private fun option(
        id: String,
        source: String,
        bitDepth: Int = 16,
        bitrateKbps: Int,
        sampleRateHz: Int = 44_100,
        sizeBytes: Long,
        url: String = "https://x/$id.flac",
    ) = DownloadFormatOption(
        id = id,
        label = id,
        codec = "flac",
        bitrateKbps = bitrateKbps,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
        sizeBytes = sizeBytes,
        formattedSize = "28.9 MB",
        streamUrl = url,
        fileExtension = "flac",
        isLossless = true,
        sourceName = source,
    )

    @Test
    fun `pcm rate and compressed rate twins collapse to the named row`() {
        // Tere Ishq Mein: Qobuz 1411 kbps / 28.9 MB beside the
        // generic FLAC · 16-bit row at 925 kbps / 28.9 MB.
        val size = 30_300_000L
        val qobuz = option("qobuz", "Qobuz", bitrateKbps = 1411, sizeBytes = size)
        val generic = option(
            "generic", "FLAC \u00b7 16-bit", bitrateKbps = 925, sizeBytes = size,
        )
        for (rows in listOf(listOf(qobuz, generic), listOf(generic, qobuz))) {
            val deduped = DownloadFormatResolver.dedupeDownloadOptions(rows)
            assertEquals(1, deduped.size)
            // Named provider kept, real compressed bitrate shown,
            // surviving stream is the named provider's.
            assertEquals("Qobuz", deduped[0].sourceName)
            assertEquals(925, deduped[0].bitrateKbps)
            assertEquals(qobuz.streamUrl, deduped[0].streamUrl)
            assertEquals(size, deduped[0].sizeBytes)
        }
    }

    @Test
    fun `mirch masala sheet keeps 24-bit and one compressed 16-bit row`() {
        val hiRes = option(
            "netease24", "Lossless FLAC",
            bitDepth = 24, bitrateKbps = 2898, sampleRateHz = 48_000,
            sizeBytes = 130_400_000L,
        )
        val qobuz = option(
            "qobuz", "Qobuz", bitrateKbps = 1411, sizeBytes = 42_400_000L,
        )
        val generic = option(
            "generic", "FLAC \u00b7 16-bit",
            bitrateKbps = 941, sizeBytes = 42_400_000L,
        )
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(hiRes, qobuz, generic),
        )
        assertEquals(listOf("netease24", "qobuz"), deduped.map { it.id })
        assertEquals(941, deduped[1].bitrateKbps)
    }

    @Test
    fun `pcm twin collapse needs identical size and a generic twin`() {
        val size = 30_300_000L
        val qobuz = option("qobuz", "Qobuz", bitrateKbps = 1411, sizeBytes = size)
        // Different size: a genuinely different rendition stays.
        val genericOtherSize = option(
            "generic", "FLAC \u00b7 16-bit",
            bitrateKbps = 925, sizeBytes = 21_000_000L,
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(qobuz, genericOtherSize),
            ).size,
        )
        // Two distinct named providers are two choices, even at
        // the same size with PCM vs compressed rates.
        val deezer = option("deezer", "Deezer", bitrateKbps = 925, sizeBytes = size)
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(qobuz, deezer),
            ).size,
        )
        // 16-bit/48kHz PCM rate is 1536 kbps, same collapse.
        val qobuz48 = option(
            "qobuz48", "Qobuz",
            bitrateKbps = 1536, sampleRateHz = 48_000, sizeBytes = size,
        )
        val generic48 = option(
            "generic48", "FLAC \u00b7 16-bit",
            bitrateKbps = 1000, sampleRateHz = 48_000, sizeBytes = size,
        )
        val deduped48 = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(qobuz48, generic48),
        )
        assertEquals(1, deduped48.size)
        assertEquals(1000, deduped48[0].bitrateKbps)
    }
    // ---- Shivers regression: 24-bit listed, 16-bit kept playing ----

    @Test
    fun `healthy 1841 kbps hi-res passes throughput despite initial dip`() {
        // Shivers shape: FLAC 24-bit/48kHz, 1841 kbps, 45.7 MB
        // NetEase row; playing Qobuz 16-bit. Audition samples:
        // first second dips (range-open + 16-bit stream still
        // competing), then a steady ~2.6 Mbps delivery buffers
        // 12s of media. The whole-window average is dragged by
        // the dip; the sampled proof must pass at 1.20x headroom
        // (1841 * 1.20 = 2209 kbps required).
        val samples = listOf(
            LosslessPolicy.ThroughputSample(0L, 0L, 0L),
            LosslessPolicy.ThroughputSample(1_000L, 60_000L, 300L),
            LosslessPolicy.ThroughputSample(2_000L, 390_000L, 2_100L),
            LosslessPolicy.ThroughputSample(4_000L, 1_040_000L, 6_300L),
            LosslessPolicy.ThroughputSample(6_000L, 1_690_000L, 10_500L),
            LosslessPolicy.ThroughputSample(6_800L, 1_950_000L, 12_000L),
        )
        assertTrue(LosslessPolicy.stage3ThroughputOk(samples, requiredKbps = 1841))
        // The same candidate on a genuinely slow link: steady
        // ~1.6 Mbps after the dip never clears 1841 kbps realtime,
        // let alone headroom — stays on 16-bit.
        val trickle = listOf(
            LosslessPolicy.ThroughputSample(0L, 0L, 0L),
            LosslessPolicy.ThroughputSample(1_000L, 60_000L, 300L),
            LosslessPolicy.ThroughputSample(3_000L, 460_000L, 2_400L),
            LosslessPolicy.ThroughputSample(6_000L, 1_060_000L, 5_600L),
            LosslessPolicy.ThroughputSample(8_000L, 1_460_000L, 7_700L),
        )
        assertFalse(LosslessPolicy.stage3ThroughputOk(trickle, requiredKbps = 1841))
        val reason = LosslessPolicy.stage3ThroughputReason(trickle, requiredKbps = 1841)
        assertTrue(reason.contains("1841 kbps"))
        assertTrue(reason.contains("too slow"))
    }

    @Test
    fun `hi-res only search gives the download hook the realistic window`() {
        // Stage 3 search slice is 11s of the 20s window; the
        // generic hook split left the download hook (where the
        // picker's NetEase 24-bit row lives) only ~7.3s, killing
        // a slow-but-healthy provider before it answered.
        val (downloadMs, audioMs) = LosslessPolicy.hookBudgets(
            timeoutMs = 11_000L, hasAudio = true, hasDownload = true,
            hiResOnly = true,
        )
        assertTrue(downloadMs >= 9_000L)
        assertTrue(audioMs in 1_000L..2_000L)
        // The generic split is unchanged for Stage 2 / picker.
        val (genericDownloadMs, _) = LosslessPolicy.hookBudgets(
            timeoutMs = 11_000L, hasAudio = true, hasDownload = true,
        )
        assertTrue(genericDownloadMs < downloadMs)
        // Search window stays inside the bounded total.
        assertEquals(
            29_000L,
            LosslessPolicy.stage3SearchBudgetMs(LosslessPolicy.STAGE3_TOTAL_BUDGET_MS),
        )
        assertTrue(LosslessPolicy.STAGE3_TOTAL_BUDGET_MS <= 45_000L)
    }

    @Test
    fun `no-candidate settle re-arms once on picker cache evidence`() = runBlocking {
        val mediaId = "stage3-rearm"
        QualityUpgrade.resetStage3(mediaId)
        QualityUpgrade.hiResSearchForTest = { _, _, _ -> emptyList() }
        try {
            val target = TrackMatcher.Target(
                title = "Shivers", artist = "Ed Sheeran", durationSec = 208,
            )
            // First hunt misses the slow 24-bit provider and
            // settles — but rearmably, not for the whole playback.
            val first = QualityUpgrade.lookForHiResCandidates(
                mediaId, target, playing16, searchBudgetMs = 11_000L,
            )
            assertTrue(first.isEmpty())
            assertTrue(QualityUpgrade.isStage3Settled(mediaId))
            assertTrue(QualityUpgrade.isStage3CacheRearmable(mediaId))
            assertFalse(QualityUpgrade.beginStage3(mediaId))

            // The picker now lists the 24-bit row: one re-arm,
            // and the re-armed hunt reuses that candidate.
            assertTrue(QualityUpgrade.rearmStage3ForPickerCache(mediaId))
            assertFalse(QualityUpgrade.isStage3Settled(mediaId))
            assertFalse(QualityUpgrade.rearmStage3ForPickerCache(mediaId))
            val candidate = stream(
                "https://x/netease-shivers24.flac",
                StreamFormat(
                    codec = "flac", kbps = 1841,
                    sampleRateHz = 48_000, bitDepth = 24,
                ),
                "Lossless FLAC",
                durationSec = 208,
            )
            QualityUpgrade.hiResSearchForTest = { _, _, _ -> listOf(candidate) }
            val second = QualityUpgrade.lookForHiResCandidates(
                mediaId, target, playing16, searchBudgetMs = 11_000L,
            )
            assertEquals(listOf(candidate), second)
            // An audition refusal is a verdict about the
            // candidate: settled, never cache-rearmable.
            val swapped = QualityUpgrade.tryStage3Candidates(mediaId, second) {
                QualityUpgrade.CandidateOutcome.AUDITION_FAILED to
                    "24-bit throughput too slow"
            }
            assertEquals(null, swapped)
            assertTrue(QualityUpgrade.isStage3Settled(mediaId))
            assertFalse(QualityUpgrade.isStage3CacheRearmable(mediaId))
            assertFalse(QualityUpgrade.rearmStage3ForPickerCache(mediaId))
            assertFalse(mediaId in NerdStats.racingLossless.value)
        } finally {
            QualityUpgrade.hiResSearchForTest = null
            QualityUpgrade.resetStage3(mediaId)
            NerdStats.clearLosslessUpgradeStatus(mediaId)
        }
    }

    @Test
    fun `claimed 24-bit measured 16-bit still hunts, plain lossless never does`() {
        val claimed24 = hiRes24
        val measured16 = playing16
        // Decoder truth wins over a 24-bit claim: the track is
        // audibly 16-bit and Stage 3 must run.
        assertEquals(
            measured16,
            LosslessPolicy.stage3PlayingFormat(claimed24, measured16),
        )
        // A 16-bit claim is believed over a stale 24-bit
        // measurement from an earlier play.
        assertEquals(
            playing16,
            LosslessPolicy.stage3PlayingFormat(playing16, hiRes24),
        )
        assertEquals(
            playing16,
            LosslessPolicy.stage3PlayingFormat(null, playing16),
        )
        // Plain Lossless tier: no hunt, whatever is playing.
        assertFalse(
            LosslessPolicy.stage3Allowed(
                AudioQuality.LOSSLESS, true, false,
                prefersHiRes = false, playing = playing16,
            ),
        )
        assertTrue(
            LosslessPolicy.stage3Allowed(
                AudioQuality.LOSSLESS, true, false,
                prefersHiRes = true, playing = playing16,
            ),
        )
    }

    @Test
    fun `picker cache 24-bit row survives stated duration drift`() {
        // Same recording, stated runtimes 20s apart: past the
        // upgrade slack, inside the severe-mismatch bar. The
        // picker lists it; Stage 3 must reuse it.
        val target = TrackMatcher.Target(
            title = "Shivers", artist = "Ed Sheeran", durationSec = 208,
        )
        val netEase24 = stream(
            "https://x/netease24.flac",
            StreamFormat(
                codec = "flac", kbps = 1841,
                sampleRateHz = 48_000, bitDepth = 24,
            ),
            "Lossless FLAC",
            durationSec = 228,
        )
        assertEquals(
            listOf(netEase24),
            SourceResolver.cachedHiResCandidates(listOf(netEase24), target),
        )
    }

    @Test
    fun `pill source and bitrate must match the measured candidate`() {
        val aac = StreamFormat(codec = "aac", kbps = 325, sampleRateHz = 44_100)
        val flac = playing16
        // You and Me shape: measured AAC, Qobuz FLAC candidate
        // behind the source name — stale pairing, refused.
        assertFalse(
            LosslessPolicy.formatMatchesMeasured(flac, "AAC", measuredLossless = false),
        )
        // The same candidate measured: consistent.
        assertTrue(
            LosslessPolicy.formatMatchesMeasured(aac, "AAC", measuredLossless = false),
        )
        assertTrue(
            LosslessPolicy.formatMatchesMeasured(flac, "FLAC", measuredLossless = true),
        )
        // AAC claim over measured Opus: bitrate must not ride along.
        assertFalse(
            LosslessPolicy.formatMatchesMeasured(aac, "Opus", measuredLossless = false),
        )
        // m4a spelling is the AAC family.
        assertTrue(
            LosslessPolicy.formatMatchesMeasured(
                StreamFormat(codec = "m4a", kbps = 320), "AAC",
                measuredLossless = false,
            ),
        )
        // Unknown on either side is not a mismatch.
        assertTrue(
            LosslessPolicy.formatMatchesMeasured(null, "AAC", measuredLossless = false),
        )
        assertTrue(
            LosslessPolicy.formatMatchesMeasured(flac, null, measuredLossless = null),
        )
    }

}
