package com.music.bitchord

import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.TrackInfo
import com.music.bitchord.playback.QualityUpgrade
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Download-picker FLAC works, stream never: the deterministic
 * divergences between the two paths, one regression per cause.
 */
class LosslessStreamDivergenceTest {

    private val flac16 = StreamFormat(
        codec = "flac", kbps = 900, sampleRateHz = 44_100, bitDepth = 16,
    )
    private val flac24 = StreamFormat(
        codec = "flac", kbps = 2900, sampleRateHz = 96_000, bitDepth = 24,
    )

    private fun stream(url: String, format: StreamFormat = flac16) =
        SourceStream(url = url, format = format, sourceName = "Test")

    // (1) Playback download hook emits early; picker collects.
    @Test
    fun playbackDownloadHookEmitsEarlyTierWinPickerCollects() {
        val playback = ExtensionManager.losslessHookAsk(
            explicitAsk = false, downloadHook = true,
        )
        val picker = ExtensionManager.losslessHookAsk(
            explicitAsk = true, downloadHook = true,
        )
        assertTrue(playback.emitEarlyTierWin)
        assertFalse(picker.emitEarlyTierWin)
        assertTrue(playback.collectAllLanes)
        // Tier rules unchanged: plain Lossless early-wins on
        // 16-bit only, never the 24-bit lane.
        assertTrue(
            ExtensionManager.isTierCorrectLossless(
                "flac", 16, 44_100, "cd",
            ),
        )
        assertFalse(
            ExtensionManager.isTierCorrectLossless(
                "flac", 24, 96_000, "cd",
            ),
        )
        assertTrue(
            ExtensionManager.isTierCorrectLossless(
                "flac", 24, 96_000, "hi-res",
            ),
        )
    }

    // (3) Late candidate joins the audition list.
    @Test
    fun lateJoinCandidatesExcludeTriedUrls() {
        val late = stream("https://x/late.flac")
        val tried = stream("https://x/tried.flac")
        assertEquals(
            listOf(late),
            LosslessPolicy.lateJoinCandidates(
                listOf(tried, late, late),
                setOf(tried.url),
            ),
        )
        assertTrue(
            LosslessPolicy.lateJoinCandidates(
                listOf(tried), setOf(tried.url),
            ).isEmpty(),
        )
    }

    @Test
    fun stage3LateCandidateJoinsBeforeSettling() = runBlocking {
        val mediaId = "divergence-stage3-late"
        QualityUpgrade.resetStage3(mediaId)
        val first = stream("https://x/first24.flac", flac24)
        val late = stream("https://x/late24.flac", flac24)
        var lateCalls = 0
        val swapped = QualityUpgrade.tryStage3Candidates(
            mediaId,
            listOf(first),
            lateCandidates = {
                lateCalls++
                listOf(late)
            },
        ) { candidate ->
            if (candidate.url == late.url) {
                QualityUpgrade.CandidateOutcome.SWAPPED to null
            } else {
                QualityUpgrade.CandidateOutcome.AUDITION_FAILED to
                    "audition failed"
            }
        }
        assertEquals(late.url, swapped?.url)
        assertEquals(1, lateCalls)
        QualityUpgrade.resetStage3(mediaId)
        QualityUpgrade.forget(mediaId)
    }

    // (4) Duration guard for the duration-free cache key.
    @Test
    fun cachedDurationCompatibleGuardsDifferentCut() {
        val track = TrackInfo(
            id = "x", uri = "", title = "Song", artist = "Artist",
            artists = listOf("Artist"), album = "",
            durationMs = 213_000L,
        )
        assertTrue(
            ExtensionManager.cachedDurationCompatible(214_000L, track),
        )
        assertTrue(
            ExtensionManager.cachedDurationCompatible(null, track),
        )
        assertFalse(
            ExtensionManager.cachedDurationCompatible(300_000L, track),
        )
    }

    // (6) Blank-title eviction still tombstones, by URL, and
    // evicts across cache keys.
    @Test
    fun blankTitleEvictionTombstonesByUrl() {
        val title = "Blank Evict Track 20270102"
        val artist = "Blank Evict Artist"
        val dead = stream("https://x/blank-dead-20270102.flac")
            .copy(sourceConfigId = SourceResolver.MIRRORS_CONFIG_ID)
        SourceResolver.rememberUMtifyStreams(title, artist, listOf(dead))
        assertTrue(
            SourceResolver.evictCachedCandidate("", "", dead.url),
        )
        assertTrue(
            SourceResolver.isFailedCandidate(title, artist, dead.url),
        )
        // HTTP-refusal eviction does not tombstone: a fresh
        // resolution may return a working signed URL.
        val refused = stream("https://x/refused-20270102.flac")
            .copy(sourceConfigId = SourceResolver.MIRRORS_CONFIG_ID)
        SourceResolver.rememberUMtifyStreams(
            title, artist, listOf(refused),
        )
        assertTrue(
            SourceResolver.evictCachedCandidate(
                title, artist, refused.url, tombstone = false,
            ),
        )
        assertFalse(
            SourceResolver.isFailedCandidate(title, artist, refused.url),
        )
    }

    // (7) Stage 3 gate reason names every predicate term.
    @Test
    fun stage3GateReasonMatchesPredicate() {
        fun reason(
            quality: AudioQuality = AudioQuality.LOSSLESS,
            streaming: Boolean = true,
            metered: Boolean? = false,
            prefersHiRes: Boolean = true,
            playing: StreamFormat? = flac16,
        ) = LosslessPolicy.stage3GateReason(
            quality, streaming, metered, prefersHiRes, playing,
        )
        assertNull(reason())
        assertTrue(reason(metered = true)!!.contains("metered"))
        assertTrue(
            reason(metered = null)!!.contains("unknown"),
        )
        assertTrue(
            reason(prefersHiRes = false)!!.contains("16-bit tier"),
        )
        assertTrue(
            reason(playing = flac24)!!.contains("not 16-bit"),
        )
        assertTrue(
            reason(quality = AudioQuality.HIGH)!!
                .contains("lossless gate"),
        )
        // Reason is null exactly when the predicate holds.
        assertEquals(
            LosslessPolicy.stage3Allowed(
                AudioQuality.LOSSLESS, true, false, true, flac16,
            ),
            reason() == null,
        )
    }

    // (8) Restored generation cap repairs; parked cap holds.
    @Test
    fun generationCapRepairsRestoredQueue() {
        assertFalse(
            QualityUpgrade.generationBlocksSwap(
                "hifi-2", forcedPresent = false,
                allowHiResSecondSwap = false,
            ),
        )
        assertTrue(
            QualityUpgrade.generationBlocksSwap(
                "hifi-2", forcedPresent = true,
                allowHiResSecondSwap = false,
            ),
        )
        assertFalse(
            QualityUpgrade.generationBlocksSwap(
                "hifi-2", forcedPresent = true,
                allowHiResSecondSwap = true,
            ),
        )
        assertFalse(
            QualityUpgrade.generationBlocksSwap(
                "hifi", forcedPresent = true,
                allowHiResSecondSwap = false,
            ),
        )
        assertFalse(
            QualityUpgrade.markerBlocksUpgrade(
                "hifi-2", forcedPresent = false, handAsked = false,
            ),
        )
        assertTrue(
            QualityUpgrade.markerBlocksUpgrade(
                "hifi", forcedPresent = true, handAsked = false,
            ),
        )
    }

    // (9) Picker proof clears a session refusal; bans name
    // themselves.
    @Test
    fun pickerProofClearsRefusalAndBanIsNamed() {
        val mediaId = "divergence-refused"
        QualityUpgrade.forget(mediaId)
        QualityUpgrade.refuseUpgrades(mediaId)
        assertTrue(
            QualityUpgrade.settledReason(mediaId)!!
                .contains("refused this session"),
        )
        val rearmed = QualityUpgrade.rearmStage2ForPickerCache(
            mediaId = mediaId,
            target = TrackMatcher.Target(
                title = "Song", artist = "Artist", durationSec = 213,
            ),
            playing = StreamFormat(codec = "aac", kbps = 320),
            candidateUrl = "https://x/proof.flac",
        )
        assertTrue(rearmed)
        assertNull(QualityUpgrade.settledReason(mediaId))
        QualityUpgrade.forget(mediaId)
    }

    // (10) HTTP refusal classification for fresh re-resolve.
    @Test
    fun httpRefusalReasonsClassify() {
        for (reason in listOf(
            "ERROR_CODE_IO_BAD_HTTP_STATUS opening FLAC (403)",
            "probe HTTP 401",
            "HTTP 410 Gone",
            "429 too many searches",
            "rate limit exceeded",
        )) {
            assertTrue(reason, LosslessPolicy.isHttpRefusalReason(reason))
        }
        assertFalse(
            LosslessPolicy.isHttpRefusalReason("audition stalled"),
        )
        assertFalse(LosslessPolicy.isHttpRefusalReason(null))
    }

    // (11) Unknown decoder duration rescued by stated duration.
    @Test
    fun auditionDurationRescue() {
        assertTrue(
            LosslessPolicy.auditionDurationRescued(
                decoderDurationMs = 0,
                previousDurationMs = 213_000,
                candidateDurationSec = 214,
                slackMs = 8_000,
            ),
        )
        assertFalse(
            LosslessPolicy.auditionDurationRescued(
                decoderDurationMs = 0,
                previousDurationMs = 213_000,
                candidateDurationSec = 300,
                slackMs = 8_000,
            ),
        )
        assertFalse(
            LosslessPolicy.auditionDurationRescued(
                decoderDurationMs = 0,
                previousDurationMs = 213_000,
                candidateDurationSec = null,
                slackMs = 8_000,
            ),
        )
        assertTrue(
            LosslessPolicy.auditionDurationRescued(
                decoderDurationMs = 213_000,
                previousDurationMs = 213_000,
                candidateDurationSec = null,
                slackMs = 8_000,
            ),
        )
    }

    // (12) Forced stream parked under both ids.
    @Test
    fun forcedStreamParkedUnderUriAlias() {
        val mediaId = "divergence-media"
        val aliasId = "divergence-video-id"
        val candidate = stream("https://x/alias.flac")
        QualityUpgrade.force(mediaId, candidate, aliasId)
        assertEquals(candidate, QualityUpgrade.forcedOnly(mediaId))
        assertEquals(candidate, QualityUpgrade.forcedOnly(aliasId))
        QualityUpgrade.dropForced(mediaId)
        assertNull(QualityUpgrade.forcedOnly(mediaId))
        assertNull(QualityUpgrade.forcedOnly(aliasId))
    }

    // (14) Range-ignoring server detection.
    @Test
    fun rangeWasIgnoredDetection() {
        assertTrue(
            SourceResolver.rangeWasIgnored(200, 1_000_000, null),
        )
        assertFalse(
            SourceResolver.rangeWasIgnored(
                206, 1_000_000, "bytes 1000000-2000000/3000000",
            ),
        )
        assertFalse(SourceResolver.rangeWasIgnored(200, 0, null))
        assertFalse(
            SourceResolver.rangeWasIgnored(
                200, 1_000_000, "bytes 1000000-2000000/3000000",
            ),
        )
    }
}
