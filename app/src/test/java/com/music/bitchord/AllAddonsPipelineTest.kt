package com.music.bitchord

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.TelemetryProvenance
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.addon.AddonSearchResponse
import com.music.bitchord.data.sources.addon.AddonStream
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.extensions.AudioStream
import com.music.bitchord.extensions.DownloadFile
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.extensions.Hook
import com.music.bitchord.extensions.Outcome
import com.music.bitchord.playback.audio.BitExactVerdict
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * All-enabled-addons resolution, same-source-only dedupe, extension /
 * addon / module response-variant parsing, per-provider diagnostics
 * wording, and strictly factual pipeline/pill figures.
 */
class AllAddonsPipelineTest {

    private fun stream(codec: String, bitDepth: Int?, kbps: Int? = null) = SourceStream(
        url = "https://example.invalid/$codec-${bitDepth ?: 0}",
        format = StreamFormat(codec = codec, kbps = kbps, bitDepth = bitDepth, sampleRateHz = 44_100),
    )

    // ---- Per-provider diagnostics ------------------------------------

    @Test
    fun `provider outcome names returned tier none timeout and error`() {
        assertEquals(
            "Qobuz: returned 16-bit",
            SourceResolver.providerOutcomeText(
                "Qobuz", listOf(stream("flac", 16)), null,
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "Lossless FLAC: returned 24-bit",
            SourceResolver.providerOutcomeText(
                "Lossless FLAC",
                listOf(stream("flac", 16), stream("flac", 24)),
                null, done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "Deezer: none",
            SourceResolver.providerOutcomeText(
                "Deezer", emptyList(), null,
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "Deezer: timeout after 15s",
            SourceResolver.providerOutcomeText(
                "Deezer", emptyList(), null,
                done = false, timedOut = true, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "gitlab.com: error (rate-limited)",
            SourceResolver.providerOutcomeText(
                "gitlab.com", emptyList(), "rate-limited",
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "JioSaavn: waiting",
            SourceResolver.providerOutcomeText(
                "JioSaavn", emptyList(), null,
                done = false, timedOut = false, timeoutMs = 15_000L,
            ),
        )
    }

    // ---- Same-source-only dedupe --------------------------------------

    private fun flacOption(
        id: String,
        sourceName: String,
        sourceConfigId: String,
        kbps: Int,
    ) = DownloadFormatOption(
        id = id,
        label = id,
        codec = "flac",
        bitrateKbps = kbps,
        sampleRateHz = 44_100,
        bitDepth = 16,
        sizeBytes = 30_000_000,
        isEstimatedSize = false,
        formattedSize = "28.6 MB",
        streamUrl = "https://example.invalid/$id.flac",
        fileExtension = "flac",
        isLossless = true,
        sourceName = sourceName,
        sourceConfigId = sourceConfigId,
    )

    @Test
    fun `distinct enabled sources are never collapsed`() {
        val rows = listOf(
            flacOption("a", "Lossless FLAC", "ext:lossless-flac", 1007),
            flacOption("b", "Deezer", "addon:deezer", 1007),
            flacOption("c", "Qobuz", "ext:qobuz", 1007),
            flacOption("d", "gitlab.com", "module:gitlab", 1007),
        )
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(rows)
        assertEquals(4, deduped.size)
        assertEquals(
            setOf("Lossless FLAC", "Deezer", "Qobuz", "gitlab.com"),
            deduped.map { it.sourceName }.toSet(),
        )
    }

    @Test
    fun `same source pcm rate twin collapses keeping compressed bitrate`() {
        val pcmRow = flacOption("q1", "Qobuz", "ext:qobuz", 1411)
        val compressedRow = flacOption("q2", "Qobuz", "ext:qobuz", 1007)
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(pcmRow, compressedRow),
        )
        assertEquals(1, deduped.size)
        assertEquals(1007, deduped.single().bitrateKbps)
        assertEquals("Qobuz", deduped.single().sourceName)
    }

    // ---- Extension response variants ----------------------------------

    @Test
    fun `download file variants parse and one bad file does not kill the list`() {
        val files = DownloadFile.parseList(
            """
            [
              {"url":"https://example.invalid/a.flac","format":"FLAC",
               "bit_depth":24,"sampleRateHz":48,"kbps":2898,
               "size":50000000,"provider":"Lossless FLAC"},
              {"url":"https://example.invalid/b.m4a","format":"audio/aac",
               "bitrate":320000,"source":"Deezer"},
              {"url":"https://example.invalid/c.bin","format":"mystery"},
              {"streamUrl":"https://example.invalid/d.opus","codec":"opus",
               "hiRes":false,"provider":"gitlab.com"}
            ]
            """.trimIndent(),
        )
        assertEquals(3, files.size)
        assertEquals("flac", files[0].format)
        assertEquals(24, files[0].bitDepth)
        assertEquals(48_000, files[0].sampleRate)
        assertEquals(2898, files[0].bitrateKbps)
        assertEquals(50_000_000L, files[0].sizeHint)
        assertEquals("aac", files[1].format)
        assertEquals(320, files[1].bitrateKbps)
        assertEquals("opus", files[2].format)
    }

    @Test
    fun `audio stream variants parse`() {
        val parsed = AudioStream.parse(
            """
            {"streamUrl":"https://example.invalid/a.flac","format":"flac",
             "bit_depth":16,"sampleRateHz":44100,"kbps":1007,
             "provider":"Qobuz","duration":240}
            """.trimIndent(),
        )
        assertTrue(parsed != null)
        assertEquals("https://example.invalid/a.flac", parsed!!.url)
        assertEquals(16, parsed.bitDepth)
        assertEquals(44_100, parsed.sampleRate)
        assertEquals(1007, parsed.bitrateKbps)
        assertEquals("Qobuz", parsed.source)
        assertEquals(240_000L, parsed.durationMs)
    }

    // ---- Addon response variants --------------------------------------

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    @Test
    fun `addon stream variants and headers parse`() {
        val answer = json.decodeFromString<AddonStream>(
            """
            {"streamURL":"/files/a.flac","codec":"flac","hiRes":true,
             "sampleRateHz":48000,"kbps":2898,
             "headers":{"User-Agent":"UA","Referer":"https://example.invalid/"}}
            """.trimIndent(),
        )
        assertEquals("/files/a.flac", answer.effectiveUrl)
        // Bare hiRes:true is a tier claim, not a stated depth.
        assertNull(answer.bits)
        assertEquals(48_000, answer.sampleRateHz)
        assertEquals(2898, answer.kbps)
        assertEquals("UA", answer.headerMap["User-Agent"])
    }

    @Test
    fun `addon search variant arrays parse`() {
        val answer = json.decodeFromString<AddonSearchResponse>(
            """{"results":[{"id":"1","title":"Jai Jai Ram","artist":"X"}]}""",
        )
        assertEquals(1, answer.allTracks.size)
        assertEquals("Jai Jai Ram", answer.allTracks.single().title)
    }

    // ---- Strictly factual pipeline figures ----------------------------

    @Test
    fun `lossy snapshot never presents decoded pcm as source quality`() {
        val aac = NerdStats.Snapshot(
            mimeType = "audio/mp4a-latm",
            bitrateKbps = 339,
            bitrateProvenance = TelemetryProvenance.AUTHORITATIVE,
            pcmDataRateKbps = null,
            sampleRateHz = 44_100,
            channels = 2,
            bitDepth = null,
        )
        assertEquals("— (lossy)", aac.mainBitDepthText())
        assertEquals("—", aac.mainPcmDataRateText())
        assertEquals("339 kbps", aac.mainBitrateText())
        assertEquals(339, aac.encodedBitrateKbps)
    }

    @Test
    fun `flac pcm rate is not the encoded bitrate`() {
        val flac = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 1411,
            bitrateProvenance = TelemetryProvenance.DERIVED,
            pcmDataRateKbps = 1411,
            sampleRateHz = 44_100,
            channels = 2,
            bitDepth = 16,
        )
        assertNull(flac.encodedBitrateKbps)
        assertEquals("Unknown", flac.mainBitrateText())
        assertEquals("1411 kbps (uncompressed PCM)", flac.mainPcmDataRateText())
        assertEquals("16-bit", flac.mainBitDepthText())

        val measured = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 1007,
            bitrateProvenance = TelemetryProvenance.MEASURED,
            pcmDataRateKbps = 1411,
            sampleRateHz = 44_100,
            channels = 2,
            bitDepth = 16,
        )
        assertEquals(1007, measured.encodedBitrateKbps)
        assertEquals("1007 kbps", measured.mainBitrateText())
    }

    @Test
    fun `compressed kbps comes from size over duration`() {
        // 30,000,000 bytes over 240s = 1000 kbps.
        assertEquals(1000, NerdStats.compressedKbpsFromSize(30_000_000L, 240_000L))
        assertNull(NerdStats.compressedKbpsFromSize(null, 240_000L))
        assertNull(NerdStats.compressedKbpsFromSize(30_000_000L, null))
        assertTrue(NerdStats.isPcmRateKbps(1411, 16, 44_100))
        assertFalse(NerdStats.isPcmRateKbps(1007, 16, 44_100))
        assertEquals(1411, NerdStats.pcmRateKbps(16, 44_100))
    }

    @Test
    fun `hi res tier is explicit and bluetooth is never bit exact`() {
        assertTrue(LosslessPolicy.prefersHiRes("HI_RES_LOSSLESS"))
        assertFalse(LosslessPolicy.prefersHiRes("LOSSLESS"))
        assertFalse(LosslessPolicy.prefersHiRes("corrupt-value"))
        assertEquals(
            "No — Bluetooth re-encode",
            BitExactVerdict.verdict(
                BitExactVerdict.Inputs(
                    outputExact = true,
                    resamplerPassthrough = true,
                    mixerBitPerfectVerified = true,
                    bluetoothRoute = true,
                ),
            ),
        )
    }

    @Test
    fun `found outcome keeps its payload`() {
        val outcome = Outcome.parse(
            Hook.DOWNLOAD_SOURCE,
            """{"outcome":"found","files":[]}""",
        )
        assertTrue(outcome is Outcome.Found)
    }
}
