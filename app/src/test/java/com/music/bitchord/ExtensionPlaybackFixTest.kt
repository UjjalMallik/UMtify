package com.music.bitchord

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.extensions.AudioStream
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.playback.PlaybackFallback
import com.music.bitchord.playback.QualityUpgrade
import com.music.bitchord.playback.StreamChoice
import com.music.bitchord.playback.StreamContainer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Extension playback / lossless upgrade no-load regressions:
 * gate conflation, direct-swap proof, download-vs-playback
 * parity, pill fallthrough, manual upgrade seeding.
 */
class ExtensionPlaybackFixTest {

    private fun extension() = InstalledExtension(
        id = "audio.lossless.flac",
        manifest = Manifest(
            id = "audio.lossless.flac",
            name = "Lossless FLAC",
            version = "1.0",
            author = "test",
        ),
        grantedKeys = emptySet(),
    )

    @Test
    fun `auto offline state does not close lossless gate, manual does`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val streaming = AppSettings.enableLosslessStreaming.value
        val ceiling = AppSettings.streamCeilingOverride.value
        val merged = AppSettings.offlineModeEnabled.value
        val manual = AppSettings.isManualOfflineMode.value
        val internet = AppSettings.internetAvailable.value
        try {
            AppSettings.streamCeilingOverride.value = null
            AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
            AppSettings.audioQualityCellular.value = AudioQuality.HIGH
            AppSettings.meteredConnection.value = false
            AppSettings.enableLosslessStreaming.value = true
            // Unvalidated 4G: merged auto state on, manual off,
            // platform probe not validated. Hunt must run and the
            // gate reason must agree (null), not silently block.
            AppSettings.offlineModeEnabled.value = true
            AppSettings.isManualOfflineMode.value = false
            AppSettings.internetAvailable.value = false
            assertTrue(SourceResolver.losslessAllowedNow())
            assertNull(AppSettings.losslessGateClosedReason())

            AppSettings.isManualOfflineMode.value = true
            assertFalse(SourceResolver.losslessAllowedNow())
            assertTrue(
                AppSettings.losslessGateClosedReason()
                    ?.contains("Offline Mode is on") == true,
            )
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.enableLosslessStreaming.value = streaming
            AppSettings.streamCeilingOverride.value = ceiling
            AppSettings.offlineModeEnabled.value = merged
            AppSettings.isManualOfflineMode.value = manual
            AppSettings.internetAvailable.value = internet
        }
    }

    @Test
    fun `gate settled track reopens when gate opens`() {
        val id = "gate-reopen-track"
        QualityUpgrade.forget(id)
        QualityUpgrade.markAnsweredForTest(id)
        QualityUpgrade.markGateSettled(id)
        assertTrue(QualityUpgrade.reopenGateSettled(id))
        assertFalse(QualityUpgrade.hasAnsweredFor(id))
        assertFalse(QualityUpgrade.reopenGateSettled(id))
        QualityUpgrade.forget(id)
    }

    @Test
    fun `manual seed creates pending hunt with no prior entry`() {
        val id = "manual-seed-track"
        QualityUpgrade.forget(id)
        assertFalse(QualityUpgrade.isPending(id))
        assertTrue(
            QualityUpgrade.seedPending(
                id,
                TrackMatcher.Target(title = "T", artist = "A", durationSec = 200),
                StreamFormat(codec = "opus", kbps = 160),
            ),
        )
        assertTrue(QualityUpgrade.isPending(id))
        QualityUpgrade.forget(id)
        assertFalse(
            QualityUpgrade.seedPending(
                id,
                TrackMatcher.Target(title = "", artist = "A"),
                null,
            ),
        )
    }

    @Test
    fun `source backed failure is a YouTube fallback alternative`() {
        assertTrue(
            PlaybackFallback.isAlternative(
                "bitchord://source?s=ext:qobuz&t=1&n=T",
                substitutedYouTube = false,
            ),
        )
        assertFalse(
            PlaybackFallback.isAlternative(
                "bitchord://source?s=ext:qobuz&t=1&direct_youtube=1&q=original",
                substitutedYouTube = false,
            ),
        )
    }

    @Test
    fun `swap proof needs ready buffered advancing not duration alone`() {
        fun proof(
            error: Boolean = false,
            ready: Boolean = true,
            ended: Boolean = false,
            duration: Long = 200_000,
            buffered: Long = 70_000,
            position: Long = 61_000,
            playWhenReady: Boolean = true,
        ) = LosslessPolicy.swapProof(
            playerError = error,
            stateReady = ready,
            stateEnded = ended,
            durationMs = duration,
            previousDurationMs = 200_000,
            slackMs = 5_000,
            bufferedMs = buffered,
            positionMs = position,
            swapPositionMs = 60_000,
            playWhenReady = playWhenReady,
        )
        // Duration reported, nothing buffered past swap: not proved.
        assertEquals(
            LosslessPolicy.SwapProof.WAITING,
            proof(buffered = 60_000, position = 60_000),
        )
        assertEquals(LosslessPolicy.SwapProof.PROVED, proof())
        // Paused: ready + buffered proves without advancing.
        assertEquals(
            LosslessPolicy.SwapProof.PROVED,
            proof(position = 60_000, playWhenReady = false),
        )
        assertEquals(LosslessPolicy.SwapProof.REVERT, proof(error = true))
        assertEquals(
            LosslessPolicy.SwapProof.REVERT,
            proof(ended = true, position = 61_000),
        )
        assertEquals(
            LosslessPolicy.SwapProof.PROVED,
            proof(ended = true, position = 199_000),
        )
        assertEquals(
            LosslessPolicy.SwapProof.REVERT,
            proof(duration = 120_000),
        )
    }

    @Test
    fun `locked rendition discard aborts swap`() {
        assertTrue(LosslessPolicy.discardAbortsSwap(false, false))
        assertFalse(LosslessPolicy.discardAbortsSwap(false, true))
        assertFalse(LosslessPolicy.discardAbortsSwap(true, null))
    }

    @Test
    fun `playback stream forces https and browser UA like download`() {
        val played = SourceResolver.playbackStream(
            SourceStream(url = "http://cdn.example.com/track.flac"),
        )
        assertEquals("https://cdn.example.com/track.flac", played.url)
        assertTrue(
            played.headers.keys.any { it.equals("User-Agent", true) },
        )
        val ownUa = SourceResolver.playbackStream(
            SourceStream(
                url = "https://cdn.example.com/track.flac",
                headers = mapOf("User-Agent" to "Extension/1.0"),
            ),
        )
        assertEquals("Extension/1.0", ownUa.headers["User-Agent"])
        val manifest = "data:application/dash+xml;base64,abc"
        assertEquals(
            manifest,
            SourceResolver.playbackStream(SourceStream(url = manifest)).url,
        )
    }

    @Test
    fun `extension mime and data dash manifest carry through candidate`() {
        val target = TrackMatcher.Target(title = "T", artist = "A", durationSec = 200)
        val dash = SourceResolver.extensionAudioCandidate(
            extension(),
            AudioStream(
                url = "",
                headers = emptyMap(),
                mimeType = null,
                durationMs = 200_000,
                codec = "flac",
                manifest = "abc",
            ),
            target,
        )!!
        assertEquals("data:application/dash+xml;base64,abc", dash.url)
        assertEquals("application/dash+xml", dash.mimeType)
        assertEquals(
            "application/dash+xml",
            StreamContainer.manifestMimeOf(dash.url, dash.mimeType),
        )
        val stated = SourceResolver.extensionAudioCandidate(
            extension(),
            AudioStream(
                url = "http://cdn.example.com/stream",
                headers = emptyMap(),
                mimeType = "application/dash+xml",
                durationMs = 200_000,
                codec = "flac",
            ),
            target,
        )!!
        assertEquals("https://cdn.example.com/stream", stated.url)
        assertEquals("application/dash+xml", stated.mimeType)
        assertEquals(
            "application/dash+xml",
            StreamContainer.manifestMimeOf(stated.url, stated.mimeType),
        )
    }

    @Test
    fun `pill falls through stale FLAC claim to YouTube identity`() {
        val picked = LosslessPolicy.pickSourceCandidate(
            listOf(
                LosslessPolicy.SourceCandidate(
                    "Qobuz", StreamFormat(codec = "flac"),
                ),
                LosslessPolicy.SourceCandidate("YouTube", identity = true),
                LosslessPolicy.SourceCandidate("Unknown", identity = true),
            ),
            measuredCodec = "opus",
            measuredLossless = false,
        )
        assertEquals("YouTube", picked?.name)
    }

    @Test
    fun `pill keeps Qobuz when FLAC is measured`() {
        val picked = LosslessPolicy.pickSourceCandidate(
            listOf(
                LosslessPolicy.SourceCandidate(
                    "Qobuz", StreamFormat(codec = "flac"),
                ),
                LosslessPolicy.SourceCandidate("YouTube", identity = true),
            ),
            measuredCodec = "flac",
            measuredLossless = true,
        )
        assertEquals("Qobuz", picked?.name)
    }

    @Test
    fun `pill source backed mismatch never fabricates YouTube`() {
        // The candidate list PlaybackService builds for a
        // source-backed track carries no YouTube identity.
        val picked = LosslessPolicy.pickSourceCandidate(
            listOf(
                LosslessPolicy.SourceCandidate(
                    "Qobuz", StreamFormat(codec = "flac"),
                ),
                LosslessPolicy.SourceCandidate("Unknown", identity = true),
            ),
            measuredCodec = "opus",
            measuredLossless = false,
        )
        assertEquals("Unknown", picked?.name)
    }

    @Test
    fun `pill format words are not a source name`() {
        val picked = LosslessPolicy.pickSourceCandidate(
            listOf(
                LosslessPolicy.SourceCandidate(
                    "Hi-Res FLAC", StreamFormat(codec = "flac"),
                ),
                LosslessPolicy.SourceCandidate("YouTube", identity = true),
            ),
            measuredCodec = "flac",
            measuredLossless = true,
        )
        assertEquals("YouTube", picked?.name)
    }

    @Test
    fun `clearing stale format keeps recorded source name`() {
        val id = "pill-source-track"
        NerdStats.clearDeclared(id)
        NerdStats.onSourceStream(id, StreamFormat(codec = "flac"), "Qobuz")
        NerdStats.clearDeclaredFormatOnly(id)
        assertEquals("Qobuz", NerdStats.sourceFor(id))
        assertNull(NerdStats.declaredFormat(id))
        NerdStats.clearDeclared(id)
    }

    @Test
    fun `download candidate clears on swap failure`() {
        val id = "swap-failed-track"
        StreamChoice.recordDownloadCandidate(
            id, SourceStream(url = "https://cdn.example.com/x.flac"),
        )
        assertTrue(StreamChoice.downloadCandidateFor(id) != null)
        StreamChoice.clearDownloadCandidate(id)
        assertNull(StreamChoice.downloadCandidateFor(id))
    }
}
