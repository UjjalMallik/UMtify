package com.music.bitchord

import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.extensions.AudioStream
import com.music.bitchord.extensions.DownloadFile
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.playback.QualityUpgrade
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lossless streaming unification, instant-start progressive upgrade,
 * network gating, extension selection and the Audio quality screen.
 */
class LosslessStreamingUpgradeTest {

    private fun flac(
        url: String,
        bitDepth: Int = 16,
        sampleRateHz: Int = 44_100,
        sourceName: String? = null,
    ) = SourceStream(
        url = url,
        format = StreamFormat(codec = "flac", bitDepth = bitDepth, sampleRateHz = sampleRateHz),
        sourceName = sourceName,
    )

    private fun candidate(
        stream: SourceStream,
        rank: Int,
        enabled: Boolean = true,
    ) = LosslessPolicy.Candidate(stream, rank, enabled)

    // ---- 4. Network gating -------------------------------------------

    @Test
    fun `wifi lossless with streaming on allows lossless, mobile high never does`() {
        assertTrue(LosslessPolicy.losslessAllowed(AudioQuality.LOSSLESS, true))
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.LOSSLESS, false))
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.HIGH, true))
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.MEDIUM, true))
        assertFalse(LosslessPolicy.losslessAllowed(AudioQuality.LOW, true))
    }

    @Test
    fun `active network ceiling drives the resolver gate and request`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val streaming = AppSettings.enableLosslessStreaming.value
        val ceiling = AppSettings.streamCeilingOverride.value
        try {
            AppSettings.streamCeilingOverride.value = null
            AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
            AppSettings.audioQualityCellular.value = AudioQuality.HIGH
            AppSettings.enableLosslessStreaming.value = true

            AppSettings.meteredConnection.value = false
            assertTrue(SourceResolver.losslessAllowedNow())
            assertTrue(SourceResolver.requestForNow() is StreamRequest.Lossless)

            // Mobile data = High: every lossless source bypassed.
            AppSettings.meteredConnection.value = true
            assertFalse(SourceResolver.losslessAllowedNow())
            assertFalse(SourceResolver.requestForNow() is StreamRequest.Lossless)

            // Lossless ceiling but the streaming switch explicitly off.
            AppSettings.meteredConnection.value = false
            AppSettings.enableLosslessStreaming.value = false
            assertFalse(SourceResolver.losslessAllowedNow())
            assertFalse(SourceResolver.requestForNow() is StreamRequest.Lossless)
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.enableLosslessStreaming.value = streaming
            AppSettings.streamCeilingOverride.value = ceiling
        }
    }

    @Test
    fun `playback resolver returns nothing lossless on mobile high`() = runBlocking {
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val streaming = AppSettings.enableLosslessStreaming.value
        try {
            AppSettings.audioQualityCellular.value = AudioQuality.HIGH
            AppSettings.meteredConnection.value = true
            AppSettings.enableLosslessStreaming.value = true
            val target = TrackMatcher.Target(title = "Tu Meri", artist = "Vishal Dadlani")
            assertTrue(
                SourceResolver.resolveLosslessCandidates(target, timeoutMs = 100).isEmpty(),
            )
            assertNull(
                SourceResolver.raceTopPlaybackSources(
                    target, wantsDolbyAtmos = false, wantsLossless = true, timeoutMs = 100,
                ),
            )
        } finally {
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.enableLosslessStreaming.value = streaming
        }
    }

    // ---- 2. Instant-start progressive upgrade budget / settle --------

    @Test
    fun `upgrade budget is floored at ten seconds`() {
        assertEquals(10_000L, LosslessPolicy.upgradeBudgetMs(4_000L))
        assertEquals(10_000L, LosslessPolicy.upgradeBudgetMs(10_000L))
        assertEquals(12_000L, LosslessPolicy.upgradeBudgetMs(12_000L))
        assertEquals(15_000L, LosslessPolicy.upgradeBudgetMs(15_000L))
    }

    @Test
    fun `ready lossless is not held hostage by a slow hi-res answer`() {
        val cd = candidate(flac("https://x/cd.flac", 16), rank = 1)
        // 16-bit in hand, Hi-Res preferred: grace, then settle.
        assertFalse(LosslessPolicy.maySettle(cd, false, true, 1_000L, true))
        assertTrue(
            LosslessPolicy.maySettle(
                cd, false, true, LosslessPolicy.PREFERRED_TIER_GRACE_MS, true,
            ),
        )
        // Preferred tier in hand: only source-order grace.
        val hiRes = candidate(flac("https://x/hi.flac", 24, 96_000), rank = 2)
        assertFalse(LosslessPolicy.maySettle(hiRes, false, true, 100L, true))
        assertTrue(
            LosslessPolicy.maySettle(
                hiRes, false, true, LosslessPolicy.SOURCE_ORDER_GRACE_MS, true,
            ),
        )
        assertTrue(LosslessPolicy.maySettle(hiRes, false, true, 0L, false))
        // Lossy only never settles the lossless search early.
        val aac = candidate(
            SourceStream("https://x/a.m4a", StreamFormat(codec = "aac", kbps = 320)),
            rank = 3,
        )
        assertFalse(LosslessPolicy.maySettle(aac, false, true, 60_000L, false))
        assertFalse(LosslessPolicy.maySettle(null, false, true, 60_000L, false))
    }

    @Test
    fun `skip cancels the previous track search and never marks it answered`() {
        val stale = CompletableDeferred<SourceStream?>()
        val current = CompletableDeferred<SourceStream?>()
        QualityUpgrade.registerPendingForTest("stale-track", stale)
        QualityUpgrade.registerPendingForTest("current-track", current)
        try {
            QualityUpgrade.cancelPendingExcept("current-track")
            assertTrue(stale.isCancelled)
            assertFalse(current.isCancelled)
            assertFalse(QualityUpgrade.isPending("stale-track"))
            assertTrue(QualityUpgrade.isPending("current-track"))
            assertFalse(QualityUpgrade.hasAnsweredFor("stale-track"))
        } finally {
            QualityUpgrade.cancelPending("current-track")
        }
    }

    // ---- 3. Best healthy enabled extension selection -----------------

    @Test
    fun `disabled sources are excluded even when hi-res and first`() {
        val best = LosslessPolicy.best(
            listOf(
                candidate(flac("https://x/off.flac", 24, 192_000), rank = 0, enabled = false),
                candidate(flac("https://x/on.flac", 16), rank = 5),
            ),
            wantsAtmos = false,
            prefersHiRes = true,
        )
        assertEquals("https://x/on.flac", best?.stream?.url)
    }

    @Test
    fun `hi-res wins when preferred, cd wins when lossless tier selected`() {
        val cd = candidate(flac("https://x/cd.flac", 16), rank = 0)
        val hiRes = candidate(flac("https://x/hi.flac", 24, 96_000), rank = 1)
        assertEquals(
            "https://x/hi.flac",
            LosslessPolicy.best(listOf(cd, hiRes), false, prefersHiRes = true)?.stream?.url,
        )
        assertEquals(
            "https://x/cd.flac",
            LosslessPolicy.best(listOf(cd, hiRes), false, prefersHiRes = false)?.stream?.url,
        )
        // Hi-Res still usable when it is the only lossless on offer.
        assertEquals(
            "https://x/hi.flac",
            LosslessPolicy.best(listOf(hiRes), false, prefersHiRes = false)?.stream?.url,
        )
    }

    @Test
    fun `source order breaks same-tier ties`() {
        val best = LosslessPolicy.best(
            listOf(
                candidate(flac("https://x/deezer.flac", 24, 96_000, "Deezer"), rank = 2),
                candidate(flac("https://x/qobuz.flac", 24, 96_000, "Qobuz"), rank = 1),
                candidate(flac("https://x/lossless.flac", 24, 96_000, "Lossless FLAC"), rank = 0),
            ),
            wantsAtmos = false,
            prefersHiRes = true,
        )
        assertEquals("Lossless FLAC", best?.stream?.sourceName)
    }

    @Test
    fun `unplayable answers are rejected so the next source is tried`() {
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(403, "audio/flac"),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(404, null),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(200, "audio/mpeg"),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.REJECTED,
            LosslessPolicy.probeVerdict(200, "text/html; charset=utf-8"),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.PLAYABLE,
            LosslessPolicy.probeVerdict(206, "audio/flac"),
        )
        // Timeout / 5xx prove nothing; the audition decides.
        assertEquals(
            LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
            LosslessPolicy.probeVerdict(null, null),
        )
        assertEquals(
            LosslessPolicy.ProbeVerdict.INCONCLUSIVE,
            LosslessPolicy.probeVerdict(503, null),
        )
        // Fallback: rejecting the 403 candidate leaves the healthy one.
        val rejected = candidate(flac("https://x/dead.flac", 24, 96_000), rank = 0)
        val healthy = candidate(flac("https://x/live.flac", 16), rank = 1)
        val survivors = listOf(rejected, healthy).filter {
            LosslessPolicy.probeVerdict(
                if (it.stream.url.contains("dead")) 403 else 206,
                "audio/flac",
            ) != LosslessPolicy.ProbeVerdict.REJECTED
        }
        assertEquals(
            "https://x/live.flac",
            LosslessPolicy.best(survivors, false, prefersHiRes = true)?.stream?.url,
        )
    }

    // ---- 1. Unified resolver conversion + download dedupe ------------

    private fun extension(name: String) = InstalledExtension(
        id = "audio.lossless.flac",
        manifest = Manifest(
            id = "audio.lossless.flac",
            name = name,
            version = "1.0",
            author = "test",
        ),
        grantedKeys = emptySet(),
    )

    @Test
    fun `playback and download hooks convert through the same candidate shape`() {
        val target = TrackMatcher.Target(
            title = "Tu Meri (Official Video)",
            artist = "Vishal Dadlani, Benny Dayal",
            durationSec = 258,
            album = "Bang Bang",
        )
        val info = SourceResolver.trackInfoFor(target, trackIdHint = "vid1")
        assertEquals("vid1", info.id)
        assertTrue(info.title.contains("Tu Meri"))
        assertEquals(258_000L, info.durationMs)

        val ext = extension("Lossless FLAC")
        val audio = SourceResolver.extensionAudioCandidate(
            ext,
            AudioStream(
                url = "https://x/tu-meri.flac",
                headers = emptyMap(),
                mimeType = "audio/flac",
                durationMs = null,
                bitDepth = 24,
                sampleRate = 96_000,
                codec = "flac",
                source = "Qobuz",
            ),
            target,
        )
        assertEquals("flac", audio?.format?.codec)
        assertEquals(24, audio?.format?.bitDepth)
        assertEquals("Qobuz", audio?.sourceName)
        // Missing headers never abort playback: a User-Agent is supplied.
        assertTrue(audio?.headers?.keys?.any { it.equals("User-Agent", true) } == true)

        val downloads = SourceResolver.extensionDownloadCandidates(
            ext,
            listOf(
                DownloadFile(
                    url = "https://x/tu-meri.flac?sig=2",
                    manifest = null,
                    headers = emptyMap(),
                    format = "flac",
                    bitDepth = 24,
                    sampleRate = 96_000,
                    sizeHint = null,
                    provider = "Qobuz",
                    isrcMatched = false,
                ),
                DownloadFile(
                    url = "https://x/tu-meri.m4a",
                    manifest = null,
                    headers = emptyMap(),
                    format = "m4a",
                    bitDepth = null,
                    sampleRate = null,
                    sizeHint = null,
                    provider = "Qobuz",
                    isrcMatched = false,
                ),
            ),
            target,
        )
        assertEquals(2, downloads.size)
        assertEquals(audio?.format, downloads[0].format)
        assertEquals(audio?.sourceName, downloads[0].sourceName)
        assertTrue(
            downloads[0].headers.keys.any { it.equals("User-Agent", true) },
        )
        assertEquals(320, downloads[1].format.kbps)
    }

    @Test
    fun `severe duration mismatch only refuses the obviously wrong recording`() {
        assertFalse(LosslessPolicy.durationSeverelyMismatched(null, 258))
        assertFalse(LosslessPolicy.durationSeverelyMismatched(266, 258))
        assertTrue(LosslessPolicy.durationSeverelyMismatched(120, 258))
    }

    private fun option(
        id: String,
        source: String,
        bitDepth: Int = 24,
        url: String = "https://x/$id.flac",
    ) = DownloadFormatOption(
        id = id,
        label = id,
        codec = "flac",
        bitrateKbps = 4608,
        sampleRateHz = 96_000,
        bitDepth = bitDepth,
        sizeBytes = 80_000_000,
        isEstimatedSize = false,
        formattedSize = "76.3 MB",
        streamUrl = url,
        fileExtension = "flac",
        isLossless = true,
        sourceName = source,
    )

    @Test
    fun `identical download rows collapse per source, distinct sources stay`() {
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(
                option("a1", "Lossless FLAC", url = "https://x/a.flac?sig=1"),
                option("a2", "Lossless FLAC", url = "https://x/a.flac?sig=2"),
                option("q1", "Qobuz", url = "https://x/q.flac?sig=1"),
                option("q2", "Qobuz", url = "https://x/q.flac?sig=2"),
                option("a16", "Lossless FLAC", bitDepth = 16, url = "https://x/a16.flac"),
            ),
        )
        assertEquals(listOf("a1", "q1", "a16"), deduped.map { it.id })
    }

    // ---- 5. Audio quality screen rows removed, Jamendo off -----------

    @Test
    fun `audio quality screen has no custom endpoint or jamendo id rows`() {
        val root = File(".").canonicalFile
        val file = listOf(
            File(root, "app/src/main/java/com/music/bitchord/ui/screens/SettingsSheet.kt"),
            File(root, "src/main/java/com/music/bitchord/ui/screens/SettingsSheet.kt"),
        ).first { it.exists() }
        val source = file.readText()
        assertFalse(source.contains("custom_lossless_endpoint"))
        assertFalse(source.contains("jamendo_client_id"))
        assertFalse(source.contains("showCustomLosslessEndpointDialog"))
        assertFalse(source.contains("showJamendoClientIdDialog"))
        // The lossless controls themselves stay.
        assertTrue(source.contains("lossless_streaming"))
        assertTrue(source.contains("lossless_quality_tier"))
    }

    @Test
    fun `jamendo stays off by default in sources`() {
        assertFalse(SourceConfig(kind = SourceKind.JAMENDO).enabled)
        val fresh = SourceRegistry.sourcesForInit(emptyList())
        assertFalse(fresh.first { it.kind == SourceKind.JAMENDO }.enabled)
    }
}
