package com.music.bitchord

import com.music.bitchord.data.LosslessAudioProvider
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.extensions.AudioQuery
import com.music.bitchord.extensions.CandidateDurationProbe
import com.music.bitchord.extensions.DownloadQuery
import com.music.bitchord.extensions.ExtensionIdentity
import com.music.bitchord.extensions.HostCircuitBreaker
import com.music.bitchord.extensions.TrackInfo
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Addon-host P1 regressions (2026-12-31): fabricated identity
 * flags, Bangla normalization, probe caps, Atmos network gating,
 * picker dedupe provider identity, tier passing, registry toggle
 * persistence, circuit probe scoping, mirror cache/duration veto.
 */
class AddonHostP1Test {

    private val target = TrackInfo(
        id = "x", uri = "", title = "Peaches",
        artist = "Justin Bieber", artists = listOf("Justin Bieber"),
        album = "Justice", durationMs = 198_000, isrc = "USUM72100001",
    )

    @Test
    fun `fabricated isrcMatched flag never accepts`() {
        // Duration-only flag, wrong/absent ISRC: no accept.
        assertEquals(
            ExtensionIdentity.Verdict.UNIDENTIFIED,
            ExtensionIdentity.verdict(
                ExtensionIdentity.Claim(isrcMatched = true), target,
            ),
        )
        assertNotNull(
            ExtensionIdentity.rejectionReason(
                ExtensionIdentity.Claim(
                    title = "Stay", artist = "The Kid Laroi",
                    isrcMatched = true, durationMs = 198_000,
                ),
                target,
            ),
        )
        // Actual ISRC equality still accepts.
        assertNull(
            ExtensionIdentity.rejectionReason(
                ExtensionIdentity.Claim(isrc = "us-um7-21-00001"), target,
            ),
        )
    }

    @Test
    fun `bangla vowel signs survive normalization`() {
        // Corpus: words differing only by vowel sign / virama
        // must not collapse onto one core.
        val cores = listOf("কি", "কা", "কু", "কে", "কো")
            .map { TrackMatcher.parseTitle(it).core }
        assertEquals(cores.size, cores.distinct().size)
        assertNotEquals(
            TrackMatcher.parseTitle("ভালোবাসা").core,
            TrackMatcher.parseTitle("ভালবাসা").core,
        )
        assertNotEquals(
            TrackMatcher.parseTitle("ক্ষমা").core,
            TrackMatcher.parseTitle("কমা").core,
        )
        // Same Bangla title/artist still matches itself.
        assertEquals(
            TrackMatcher.parseTitle("তুমি রবে নীরবে").core,
            TrackMatcher.parseTitle("তুমি রবে নীরবে").core,
        )
        assertTrue(
            TrackMatcher.sharesArtist("অরিজিৎ সিং", "অরিজিৎ সিং, শ্রেয়া ঘোষাল"),
        )
        assertFalse(TrackMatcher.sharesArtist("অরিজিৎ সিং", "শ্রেয়া ঘোষাল"))
        // Mirror normalizer keeps Bangla instead of erasing it.
        assertTrue(LosslessAudioProvider.normalize("ভালোবাসা").isNotBlank())
        assertNotEquals(
            LosslessAudioProvider.normalize("কি"),
            LosslessAudioProvider.normalize("কা"),
        )
    }

    @Test
    fun `probe ignores fabricated size and bitrate and caps bytes`() {
        // Stated size/bitrate pair that would exactly match the
        // target duration is not measured evidence.
        assertNull(
            CandidateDurationProbe.measureMs(
                url = null, headers = emptyMap(), manifestBase64 = null,
                sizeBytes = 198_000L * 1411 / 8, bitrateKbps = 1411,
            ),
        )
        val body = ByteArray(200_000) { 1 }.toResponseBody(null)
        val read = CandidateDurationProbe.readCapped(
            body, CandidateDurationProbe.MAX_PROBE_BYTES,
        )
        assertEquals(CandidateDurationProbe.MAX_PROBE_BYTES, read?.size)
    }

    @Test
    fun `atmos does not bypass the network gate`() {
        val atmos = StreamFormat(codec = "eac3-joc")
        // Capped tier: Atmos from lossless sources is refused
        // even with the Atmos switch on.
        assertFalse(
            SourceResolver.gateAllows(
                atmos, losslessAllowed = false, atmosAllowed = true,
            ),
        )
        assertTrue(
            SourceResolver.gateAllows(
                atmos, losslessAllowed = true, atmosAllowed = true,
            ),
        )
        assertFalse(
            SourceResolver.gateAllows(
                StreamFormat(codec = "flac"),
                losslessAllowed = false, atmosAllowed = true,
            ),
        )
        // Lossy still serves on a capped tier.
        assertTrue(
            SourceResolver.gateAllows(
                StreamFormat(codec = "aac"),
                losslessAllowed = false, atmosAllowed = true,
            ),
        )
    }

    @Test
    fun `picker dedupe keeps distinct providers inside one extension`() {
        fun row(provider: String, url: String) = DownloadFormatOption(
            id = provider, label = provider, codec = "flac",
            bitrateKbps = 1000, sampleRateHz = 44100, bitDepth = 16,
            sizeBytes = 25_000_000, formattedSize = "23.8 MB",
            streamUrl = url, fileExtension = "flac", isLossless = true,
            sourceName = "Lossless FLAC · $provider",
            sourceConfigId = "ext:audio.lossless.flac",
        )
        val netease = row("NetEase", "https://a.invalid/x.flac")
        val qobuz = row("Qobuz", "https://b.invalid/x.flac")
        assertFalse(
            DownloadFormatResolver.isDuplicateDownloadOption(netease, qobuz),
        )
        assertNotEquals(
            DownloadFormatResolver.downloadOptionKey(netease),
            DownloadFormatResolver.downloadOptionKey(qobuz),
        )
        // Exact same-provider twin still collapses.
        val twin = row("NetEase", "https://a.invalid/y.flac")
        assertTrue(
            DownloadFormatResolver.isDuplicateDownloadOption(netease, twin),
        )
    }

    @Test
    fun `plain lossless tier reaches script asks explicitly`() {
        val audio = AudioQuery.toJson(target, ahead = false, quality = "cd")
        assertTrue(audio.contains("\"quality\":\"cd\""))
        assertTrue(audio.contains("\"losslessQualityTier\":\"LOSSLESS\""))
        val download = DownloadQuery.toJson(target, quality = "cd")
        assertTrue(download.contains("\"quality\":\"cd\""))
        assertTrue(download.contains("\"losslessQualityTier\":\"LOSSLESS\""))
        val hiRes = AudioQuery.toJson(target, ahead = false, quality = "hi-res")
        assertTrue(hiRes.contains("\"losslessQualityTier\":\"HI_RES_LOSSLESS\""))
    }

    @Test
    fun `registry toggles and manifest policy survive init`() {
        val addon = SourceConfig(
            id = "addon1", kind = SourceKind.ADDON, label = "Addon",
            baseUrl = "https://example.invalid", enabled = true,
            allowDownloads = false, downloadEnabled = false,
        )
        val after = SourceRegistry.sourcesForInit(listOf(addon))
        val restored = after.first { it.id == "addon1" }
        assertTrue(restored.enabled)
        assertEquals(false, restored.downloadEnabled)
        assertEquals(false, restored.allowDownloads)
        assertFalse(restored.isDownloadEnabled)
        // Manifest refresh does not wipe the user toggle.
        val refreshed = restored.withPolicyOf(
            addon.copy(allowDownloads = true, downloadEnabled = true),
        )
        assertTrue(refreshed.allowDownloads)
        assertEquals(false, refreshed.downloadEnabled)
    }

    @Test
    fun `circuit probe lease is scoped to the explicit ask`() {
        var now = 1_000_000L
        val breaker = HostCircuitBreaker { now }
        repeat(3) { i ->
            breaker.record("ext", "host.invalid", 403, null, "track$i")
        }
        // Open bench: background and null-key explicit refused.
        assertNotNull(breaker.check("ext", "host.invalid", "bg1"))
        assertNotNull(
            breaker.check(
                "ext", "host.invalid", null, explicitProbe = true,
            ),
        )
        // The explicit picker ask gets its one probe…
        assertNull(
            breaker.check(
                "ext", "host.invalid", "picker1", explicitProbe = true,
            ),
        )
        // …which does not leak to concurrent/background calls.
        assertNotNull(breaker.check("ext", "host.invalid", "bg2"))
        assertNotNull(
            breaker.check(
                "ext", "host.invalid", "picker2", explicitProbe = true,
            ),
        )
        now += HostCircuitBreaker.PROBE_LEASE_MS + 1
        assertNotNull(breaker.check("ext", "host.invalid", "bg3"))
    }

    @Test
    fun `mirror cache key is shared and duration vetoes`() {
        // Packaging/caller differences share one cache entry.
        assertEquals(
            LosslessAudioProvider.mirrorCacheKey(
                "Peaches (Official Audio)", "Justin Bieber, Daniel Caesar",
                "LOSSLESS", "auto",
            ),
            LosslessAudioProvider.mirrorCacheKey(
                "Peaches", "Justin Bieber", "LOSSLESS", "auto",
            ),
        )
        assertTrue(LosslessAudioProvider.durationVetoed(230, 198))
        assertFalse(LosslessAudioProvider.durationVetoed(210, 198))
        assertFalse(LosslessAudioProvider.durationVetoed(0, 198))
        assertFalse(LosslessAudioProvider.durationVetoed(230, null))
    }

    @Test
    fun `unknown codec stays unknown and lossy is never lossless`() {
        assertNull(StreamFormat(codec = null).isLossless)
        assertEquals(false, StreamFormat(codec = "aac", bitDepth = 16).isLossless)
        assertEquals(false, StreamFormat(codec = "mp3", bitDepth = 24).isLossless)
    }
}
