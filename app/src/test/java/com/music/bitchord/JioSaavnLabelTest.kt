package com.music.bitchord

import com.music.bitchord.data.sources.SourceLabels
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceResolver.withTruthfulLabel
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.extensions.AudioStream
import com.music.bitchord.extensions.DownloadFile
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.playback.audio.PipelineLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JioSaavn showed "unknown" in the stats pill / Audio Pipeline:
 * the built-in candidate claimed codec `mp4`, which never matched
 * the decoder's measured AAC, so its name was discarded; an
 * extension/addon named "Lossless FLAC" handing over a saavncdn
 * AAC file sanitized to nothing and fell back to "Unknown".
 * These pin the label resolution from the metadata the candidate
 * already carries — stated upstream, codec, URL host — for both
 * the built-in and extension shapes, plus the telemetry
 * overclaims that travelled with it.
 */
class JioSaavnLabelTest {

    private val saavnUrl =
        "https://aac.saavncdn.com/601/b81082b74fa06e4596b5b111b0115d1a_320.mp4"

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

    // ---- Built-in JioSaavn -------------------------------------------

    @Test
    fun `built-in JioSaavn candidate reads JioSaavn with aac codec`() {
        // Exactly what JioSaavnSource.stream hands over: mp4
        // container, no source name of its own.
        val candidate = SourceStream(
            url = saavnUrl,
            format = StreamFormat(codec = "mp4", kbps = 320),
        ).withTruthfulLabel("JioSaavn")
        assertEquals("JioSaavn", candidate.sourceName)
        assertEquals("aac", candidate.format.codec)
        assertEquals(false, candidate.format.isLossless)
    }

    @Test
    fun `built-in label survives a stale Unknown or blank name`() {
        for (raw in listOf(null, "", "Unknown")) {
            assertEquals(
                "JioSaavn",
                SourceLabels.resolveDisplaySourceName(
                    raw = raw,
                    isLossless = false,
                    url = saavnUrl,
                    fromExtension = false,
                    fallback = "Unknown",
                ),
            )
        }
    }

    // ---- Extension / addon JioSaavn ----------------------------------

    @Test
    fun `extension named Lossless FLAC over saavncdn reads JioSaavn Ext`() {
        val target = TrackMatcher.Target(title = "T", artist = "A", durationSec = 200)
        val candidate = SourceResolver.extensionAudioCandidate(
            extension("Lossless FLAC"),
            AudioStream(
                url = saavnUrl,
                headers = emptyMap(),
                mimeType = null,
                durationMs = 200_000,
                codec = "mp4",
                bitrateKbps = 320,
            ),
            target,
        )!!
        assertEquals("JioSaavn (Ext)", candidate.sourceName)
        assertEquals("aac", candidate.format.codec)
        assertEquals(false, candidate.format.isLossless)
    }

    @Test
    fun `extension stating JioSaavn upstream still reads JioSaavn Ext`() {
        for (stated in listOf("JioSaavn", "Lossless FLAC · JioSaavn")) {
            assertEquals(
                "JioSaavn (Ext)",
                SourceLabels.resolveDisplaySourceName(
                    raw = stated,
                    isLossless = false,
                    url = saavnUrl,
                    fromExtension = true,
                    fallback = "Extension",
                ),
            )
        }
        // Already suffixed: never doubled.
        assertEquals(
            "JioSaavn (Ext)",
            SourceLabels.resolveDisplaySourceName(
                raw = "JioSaavn (Ext)",
                isLossless = false,
                url = saavnUrl,
                fromExtension = true,
            ),
        )
    }

    @Test
    fun `download hook m4a from saavncdn is JioSaavn Ext lossy aac`() {
        val target = TrackMatcher.Target(title = "T", artist = "A", durationSec = 200)
        val candidates = SourceResolver.extensionDownloadCandidates(
            extension("Lossless FLAC"),
            listOf(
                DownloadFile(
                    url = saavnUrl,
                    manifest = null,
                    headers = emptyMap(),
                    format = "m4a",
                    bitDepth = null,
                    sampleRate = 44_100,
                    sizeHint = null,
                    provider = null,
                    isrcMatched = false,
                    bitrateKbps = 320,
                    durationMs = 200_000,
                ),
            ),
            target,
        )
        assertEquals(1, candidates.size)
        assertEquals("JioSaavn (Ext)", candidates[0].sourceName)
        assertEquals("aac", candidates[0].format.codec)
        assertEquals(false, candidates[0].format.isLossless)
    }

    @Test
    fun `lossy rows never carry lossless words and genuine flac keeps its name`() {
        assertEquals(
            "NetEase (Ext)",
            SourceLabels.resolveDisplaySourceName(
                raw = "Lossless FLAC · NetEase",
                isLossless = false,
                url = "https://cdn.example.invalid/t.m4a",
                fromExtension = true,
                fallback = "Extension",
            ),
        )
        assertEquals(
            "Lossless FLAC · NetEase",
            SourceLabels.resolveDisplaySourceName(
                raw = "Lossless FLAC · NetEase",
                isLossless = true,
                url = "https://cdn.example.invalid/t.flac",
                fromExtension = true,
            ),
        )
        // A lookalike path/query cannot mint a provider.
        assertEquals(
            null,
            SourceLabels.providerFromUrl(
                "https://cdn.example.invalid/saavncdn.com/t.mp4?host=jiosaavn.com",
            ),
        )
    }

    @Test
    fun `download option display name resolves JioSaavn from its url`() {
        val option = DownloadFormatOption(
            id = "hook",
            label = "M4A / AAC • 320 kbps",
            codec = "aac",
            bitrateKbps = 320,
            formattedSize = "8.0 MB",
            streamUrl = saavnUrl,
            fileExtension = "m4a",
            isLossless = false,
            sourceName = "Lossless FLAC",
            sourceConfigId = "ext:audio.lossless.flac",
        )
        assertEquals("JioSaavn (Ext)", option.displaySourceName)
    }

    // ---- Codec family / telemetry truth -------------------------------

    @Test
    fun `mp4 and m4a candidates match measured aac, alac does not`() {
        assertTrue(SourceLabels.codecFamiliesMatch("mp4", "AAC"))
        assertTrue(SourceLabels.codecFamiliesMatch("m4a", "mp4a-latm"))
        assertTrue(SourceLabels.codecFamiliesMatch("wav", "PCM"))
        assertFalse(SourceLabels.codecFamiliesMatch("alac", "AAC"))
        assertFalse(SourceLabels.codecFamiliesMatch(null, "AAC"))
        // Picked/claimed kbps only rides over a matching codec.
        assertTrue(PipelineLabels.claimedKbpsMatchesMeasured("mp4", "AAC"))
        assertFalse(PipelineLabels.claimedKbpsMatchesMeasured("aac", "Opus"))
        assertFalse(PipelineLabels.claimedKbpsMatchesMeasured(null, "Opus"))
    }

    @Test
    fun `genuine low bitrate lossless stays lossless by codec truth`() {
        assertEquals(true, StreamFormat(codec = "flac", kbps = 320).isLossless)
        assertEquals(true, StreamFormat(codec = "alac", kbps = 380).isLossless)
        assertTrue(SourceLabels.isLosslessCodecOrMime("audio/flac"))
        assertTrue(PipelineLabels.isLosslessByMime("audio/alac"))
        assertFalse(PipelineLabels.isLosslessByMime("audio/mp4a-latm"))
        // M4A/AAC is lossy at any kbps, with no lossless badge.
        assertEquals(false, StreamFormat(codec = "aac", kbps = 320).isLossless)
    }

    @Test
    fun `candidate claimed kbps is unverified, never authoritative`() {
        assertEquals("320 kbps (unverified)", PipelineLabels.claimedBitrateText(320))
        assertEquals("Unknown", PipelineLabels.claimedBitrateText(null))
    }

    @Test
    fun `alac and wav extension answers are not stamped flac`() {
        val target = TrackMatcher.Target(title = "T", artist = "A", durationSec = 200)
        fun codecOf(stream: AudioStream) =
            SourceResolver.extensionAudioCandidate(
                extension("Lossless FLAC"), stream, target,
            )?.format?.codec
        assertEquals(
            "alac",
            codecOf(
                AudioStream(
                    url = "https://cdn.example.invalid/t.m4a",
                    headers = emptyMap(),
                    mimeType = "audio/alac",
                    durationMs = 200_000,
                    codec = "lossless",
                    bitDepth = 16,
                ),
            ),
        )
        assertEquals(
            "wav",
            codecOf(
                AudioStream(
                    url = "https://cdn.example.invalid/t.wav",
                    headers = emptyMap(),
                    mimeType = null,
                    durationMs = 200_000,
                    codec = "lossless",
                    bitDepth = 16,
                ),
            ),
        )
    }
}
