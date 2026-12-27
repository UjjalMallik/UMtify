package com.music.bitchord

import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceLabels
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.download.Downloads
import com.music.bitchord.extensions.AudioStream
import com.music.bitchord.extensions.DashManifest
import com.music.bitchord.extensions.DownloadFile
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.Hook
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.extensions.Outcome
import com.music.bitchord.extensions.RuntimeQuarantine
import com.music.bitchord.extensions.SafeNet
import com.music.bitchord.extensions.checkUrl
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.util.Base64

/**
 * Patch B (dispatch truth): media SafeNet, format truth, prelude
 * honesty, runtime quarantine, bulk partial results, id-keyed
 * diagnostics wording, and same-source-only dedupe.
 */
class ExtensionDispatchTruthTest {

    private fun extension(id: String, name: String) = InstalledExtension(
        id = id,
        manifest = Manifest(id = id, name = name, version = "1.0", author = "test"),
        grantedKeys = emptySet(),
    )

    private val target = TrackMatcher.Target(title = "T", artist = "A", durationSec = 200)

    // ---- Media SafeNet ------------------------------------------------

    @Test
    fun `private literal hosts are refused in every spelling`() {
        for (host in listOf(
            "127.0.0.1", "10.0.0.5", "192.168.1.1", "172.16.0.1",
            "169.254.169.254", "100.64.0.1", "0.0.0.0", "2130706433",
            "0x7f000001", "0177.0.0.1", "localhost", "nas.local",
            "router.lan", "::1", "fe80::1", "fd00::1", "::ffff:127.0.0.1",
            "64:ff9b::a9fe:a9fe", "%31%32%37.0.0.1", "",
        )) {
            assertTrue(host, SafeNet.isPrivateHost(host))
        }
        for (host in listOf(
            "cdn.example.com", "8.8.8.8", "2606:4700:4700::1111",
            "audio.saavncdn.com",
        )) {
            assertFalse(host, SafeNet.isPrivateHost(host))
        }
    }

    @Test
    fun `checked dns refuses rebinding but honours user configured hosts`() {
        val rebinding = Dns { listOf(InetAddress.getByName("192.168.1.10")) }
        try {
            SafeNet.CheckedDns(rebinding).lookup("cdn.example.com")
            fail("rebinding lookup must be refused")
        } catch (e: SafeNet.LocalAddress) {
            // expected
        }
        // The user's own LAN endpoint resolves as configured.
        val exempt = SafeNet.CheckedDns(rebinding) { it == "nas.home" }
        assertEquals(
            "192.168.1.10",
            exempt.lookup("nas.home").single().hostAddress,
        )
        try {
            exempt.lookup("cdn.example.com")
            fail("non-exempt host must still be refused")
        } catch (e: SafeNet.LocalAddress) {
            // expected
        }
    }

    @Test
    fun `extension media url check is strict`() {
        checkUrl("audio-source", "https://cdn.example.com/a.flac")
        for (url in listOf(
            "http://169.254.169.254/latest/meta-data",
            "https://user:pass@cdn.example.com/a.flac",
            "file:///etc/passwd",
            "data:audio/flac;base64,AAAA",
            "https://[::ffff:127.0.0.1]/a.flac",
            "not a url",
        )) {
            try {
                checkUrl("audio-source", url)
                fail("$url must be refused")
            } catch (e: Exception) {
                // expected
            }
        }
    }

    private fun mpd(body: String): String =
        Base64.getEncoder().encodeToString(
            """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011">$body</MPD>"""
                .toByteArray(),
        )

    @Test
    fun `dash manifest references resolve against baseurl and are checked`() {
        val good = mpd(
            """<BaseURL>https://cdn.example.com/audio/</BaseURL>
               <Period><AdaptationSet><SegmentTemplate
                 initialization="init.mp4" media="seg-${'$'}Number${'$'}.m4s"/>
               </AdaptationSet></Period>""",
        )
        val decoded = DashManifest.decodeBase64(good)!!
        DashManifest.validate("download-source", decoded)
        val (init, media) = DashManifest.segmentTemplates(decoded)!!
        assertEquals("https://cdn.example.com/audio/init.mp4", init)
        assertEquals(
            "https://cdn.example.com/audio/seg-\$Number\$.m4s", media,
        )

        // Private BaseURL: refused even though templates are relative.
        val evil = mpd(
            """<BaseURL>http://169.254.169.254/</BaseURL>
               <Period><AdaptationSet><SegmentTemplate
                 initialization="init.mp4" media="seg.mp4"/>
               </AdaptationSet></Period>""",
        )
        try {
            DashManifest.validate(
                "download-source", DashManifest.decodeBase64(evil)!!,
            )
            fail("private BaseURL must be refused")
        } catch (e: Exception) {
            // expected
        }

        // Relative segments with no BaseURL: refused, not guessed.
        val baseless = mpd(
            """<Period><AdaptationSet><SegmentTemplate
                 initialization="init.mp4" media="seg.mp4"/>
               </AdaptationSet></Period>""",
        )
        try {
            DashManifest.validate(
                "download-source", DashManifest.decodeBase64(baseless)!!,
            )
            fail("baseless relative segments must be refused")
        } catch (e: Exception) {
            // expected
        }
    }

    @Test
    fun `dash-flac manifest url is never passed verbatim`() {
        val files = DownloadFile.parseList(
            """[{"format":"dash-flac",
                 "manifest":"http://169.254.169.254/evil.mpd"}]""",
        )
        assertTrue(files.isEmpty())

        val good = mpd(
            """<Period><AdaptationSet><SegmentTemplate
                 initialization="https://cdn.example.com/init.mp4"
                 media="https://cdn.example.com/seg-${'$'}Number${'$'}.m4s"/>
               </AdaptationSet></Period>""",
        )
        val parsed = DownloadFile.parseList(
            """[{"format":"dash-flac","manifest":"$good","bitDepth":24}]""",
        )
        assertEquals(1, parsed.size)
        assertEquals(good, parsed.single().manifest)
        // A data: wrapper is unwrapped to the same base64 payload.
        val wrapped = DownloadFile.parseList(
            """[{"format":"dash-flac",
                 "manifest":"data:application/dash+xml;base64,$good"}]""",
        )
        assertEquals(good, wrapped.single().manifest)
    }

    // ---- Format truth --------------------------------------------------

    @Test
    fun `bare hiRes never synthesizes 24-bit`() {
        val audio = AudioStream.parse(
            """{"url":"https://cdn.example.com/a.m4a","codec":"aac",
                "hiRes":true}""",
        )!!
        assertNull(audio.bitDepth)
        val files = DownloadFile.parseList(
            """[{"url":"https://cdn.example.com/a.flac","format":"flac",
                 "hiRes":true}]""",
        )
        assertNull(files.single().bitDepth)
    }

    @Test
    fun `lossless and hi-res formats never become flac`() {
        assertEquals("lossless", DownloadFile.normalizeFormat("lossless"))
        assertEquals("lossless", DownloadFile.normalizeFormat("hi-res"))
        assertEquals("lossless", DownloadFile.normalizeFormat("hires-24"))
        assertEquals("alac", DownloadFile.normalizeFormat("alac"))
        assertEquals("wav", DownloadFile.normalizeFormat("wave"))
        assertEquals("flac", DownloadFile.normalizeFormat("flac-24"))
        assertNull(DownloadFile.normalizeFormat("dash"))
        assertEquals("dash-flac", DownloadFile.normalizeFormat("dash-flac"))

        // Candidate conversion keeps the honest codec and unstated facts.
        val ext = extension("ext.test", "Test")
        val candidates = SourceResolver.extensionDownloadCandidates(
            ext,
            listOf(
                DownloadFile(
                    url = "https://cdn.example.com/a.bin", manifest = null,
                    headers = emptyMap(), format = "lossless",
                    bitDepth = null, sampleRate = null, sizeHint = null,
                    provider = "Test", isrcMatched = false,
                    title = target.title, artist = target.artist,
                ),
                DownloadFile(
                    url = "https://cdn.example.com/b.flac", manifest = null,
                    headers = emptyMap(), format = "flac",
                    bitDepth = null, sampleRate = null, sizeHint = null,
                    provider = "Test", isrcMatched = false,
                    title = target.title, artist = target.artist,
                ),
            ),
            target,
        )
        assertEquals("lossless", candidates[0].format.codec)
        assertEquals(true, candidates[0].format.isLossless)
        assertNull(candidates[0].format.bitDepth)
        assertNull(candidates[0].format.sampleRateHz)
        assertNull(candidates[1].format.bitDepth)
        assertNull(candidates[1].format.sampleRateHz)
    }

    @Test
    fun `audio codec inference never stamps flac from tier or depth`() {
        fun infer(json: String): String {
            val stream = AudioStream.parse(json)!!
            return SourceResolver.inferExtensionCodec(stream, stream.url)
        }
        assertEquals(
            "lossless",
            infer(
                """{"url":"https://cdn.example.com/a.bin",
                    "format":"lossless"}""",
            ),
        )
        assertEquals(
            "lossless",
            infer(
                """{"url":"https://cdn.example.com/a.bin","bitDepth":24}""",
            ),
        )
        assertEquals(
            "alac",
            infer(
                """{"url":"https://cdn.example.com/a.m4a",
                    "format":"lossless","bitDepth":24}""",
            ),
        )
        assertEquals(
            "wav",
            infer("""{"url":"https://cdn.example.com/a.wav"}"""),
        )
    }

    @Test
    fun `bare flac url classifies flac despite fragment or non-codec`() {
        fun infer(json: String): String {
            val stream = AudioStream.parse(json)!!
            return SourceResolver.inferExtensionCodec(stream, stream.url)
        }
        // Ima-flow shape: bare .flac URL, no codec fields at all.
        assertEquals(
            "flac",
            infer("""{"url":"https://cdn.example.com/track.flac"}"""),
        )
        assertEquals(
            "flac",
            infer("""{"url":"https://cdn.example.com/track.flac#t=0"}"""),
        )
        assertEquals(
            "flac",
            infer("""{"url":"https://cdn.example.com/track.flac/"}"""),
        )
        // A stated non-codec is unstated; the URL still decides.
        assertEquals(
            "flac",
            infer(
                """{"url":"https://cdn.example.com/track.flac",
                    "codec":"unknown"}""",
            ),
        )
        // A stated real codec still wins over the path.
        assertEquals(
            "aac",
            infer(
                """{"url":"https://cdn.example.com/track.flac",
                    "codec":"aac"}""",
            ),
        )
        // A filename hiding in the query is not a signal.
        assertEquals(
            null,
            SourceResolver.losslessCodecFromUrl(
                "https://cdn.example.com/download?file=track.flac",
            ),
        )
        assertEquals(
            "flac",
            SourceResolver.losslessCodecFromUrl(
                "https://cdn.example.com/track.flac;download=1",
            ),
        )
    }

    @Test
    fun `download format falls back to explicit url extension`() {
        fun formats(json: String) =
            DownloadFile.parseList(json).map { it.format }
        assertEquals(
            listOf("flac"),
            formats(
                """[{"url":"https://cdn.example.com/track.flac"}]""",
            ),
        )
        assertEquals(
            listOf("wav"),
            formats(
                """[{"url":"https://cdn.example.com/track.wav",
                    "format":"unknown"}]""",
            ),
        )
        // No stated format and no explicit extension: still dropped.
        assertEquals(
            emptyList<String>(),
            formats(
                """[{"url":"https://cdn.example.com/download?file=x.flac"}]""",
            ),
        )
        // A stated format wins over the URL extension.
        assertEquals(
            listOf("aac"),
            formats(
                """[{"url":"https://cdn.example.com/track.flac",
                    "format":"aac"}]""",
            ),
        )
    }

    @Test
    fun `mid-name format words are stripped from lossy labels`() {
        assertEquals(
            "NetEase",
            SourceLabels.displaySourceName(
                "NetEase Lossless FLAC", isLossless = false,
            ),
        )
        assertEquals(
            "Qobuz",
            SourceLabels.displaySourceName(
                "Qobuz Hi-Res", isLossless = false,
            ),
        )
        assertEquals(
            "Bridge Multi",
            SourceLabels.displaySourceName(
                "FLAC Bridge Multi", isLossless = false,
            ),
        )
        // Genuine lossless keeps its name verbatim.
        assertEquals(
            "Lossless FLAC · NetEase",
            SourceLabels.displaySourceName(
                "Lossless FLAC · NetEase", isLossless = true,
            ),
        )
    }

    @Test
    fun `hi-res needs stated facts`() {
        assertFalse(
            LosslessPolicy.isHiRes(StreamFormat(codec = "flac")),
        )
        assertTrue(
            LosslessPolicy.isHiRes(
                StreamFormat(codec = "flac", bitDepth = 24),
            ),
        )
        assertTrue(
            LosslessPolicy.isHiRes(
                StreamFormat(codec = "flac", sampleRateHz = 96_000),
            ),
        )
    }

    // ---- Prelude honesty ----------------------------------------------

    @Test
    fun `prelude advertises only backed features`() {
        val text = javaClass.classLoader
            ?.getResourceAsStream(
                "com/music/bitchord/extensions/prelude.js",
            )?.readBytes()?.decodeToString()
            ?: throw AssertionError("prelude.js not on test classpath")
        val featuresLine = text.lineSequence()
            .first { it.contains("features:") }
        for (unbacked in listOf(
            "audio.ahead", "settings.section", "results", "attest",
            "webview.auth",
        )) {
            assertFalse(unbacked, featuresLine.contains(unbacked))
        }
        assertTrue(featuresLine.contains("audio.expires"))
    }

    // ---- Runtime quarantine -------------------------------------------

    @Test
    fun `quarantine backs off and recovers`() {
        val first = RuntimeQuarantine.onFault(null, "boom", nowMs = 0L)
        assertTrue(RuntimeQuarantine.isQuarantined(first, nowMs = 1_000L))
        assertFalse(
            RuntimeQuarantine.isQuarantined(
                first, nowMs = RuntimeQuarantine.BASE_BACKOFF_MS + 1,
            ),
        )
        val second = RuntimeQuarantine.onFault(first, "boom", nowMs = 0L)
        assertEquals(
            RuntimeQuarantine.BASE_BACKOFF_MS * 2,
            second.retryAtMs,
        )
        var record = second
        repeat(20) { record = RuntimeQuarantine.onFault(record, "x", 0L) }
        assertEquals(RuntimeQuarantine.MAX_BACKOFF_MS, record.retryAtMs)
        assertTrue(
            RuntimeQuarantine.diagnostic(first, nowMs = 0L)!!
                .contains("quarantined"),
        )
    }

    // ---- Bulk partial ---------------------------------------------------

    @Test
    fun `bulk collection keeps completed answers when one hangs`() =
        runBlocking {
            val timedOut = mutableListOf<Int>()
            val deferreds = listOf(
                async { "fast" },
                async { delay(10_000L); "slow" },
                async { "also fast" },
            )
            val kept = ExtensionManager.awaitPartial(
                deferreds, timeoutMs = 200L,
            ) { timedOut += it }
            assertEquals(listOf("fast", "also fast"), kept)
            assertEquals(listOf(1), timedOut)
        }

    @Test
    fun `download winner is best quality not first lossless`() {
        fun file(depth: Int) = DownloadFile(
            url = "https://cdn.example.com/$depth.flac", manifest = null,
            headers = emptyMap(), format = "flac", bitDepth = depth,
            sampleRate = 48_000, sizeHint = null, provider = null,
            isrcMatched = false,
        )
        val winner = Downloads.bestExtensionDownloadFile(
            listOf(
                extension("ext.first", "First") to listOf(file(16)),
                extension("ext.second", "Second") to listOf(file(24)),
            ),
        )
        assertEquals(24, winner?.bitDepth)
        assertEquals("ALAC · 16-bit · 48 kHz", Downloads.extensionFileBadge(
            file(16).copy(format = "alac"),
        ))
        assertEquals("Lossless · 48 kHz", Downloads.extensionFileBadge(
            file(16).copy(format = "lossless", bitDepth = null),
        ))
    }

    // ---- Diagnostics wording -------------------------------------------

    @Test
    fun `provider outcome is honest about filtered and errors`() {
        val unstated = SourceStream(
            url = "https://cdn.example.com/a.flac",
            format = StreamFormat(codec = "flac"),
        )
        assertEquals(
            "Qobuz: returned lossless",
            SourceResolver.providerOutcomeText(
                "Qobuz", listOf(unstated), null,
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "Qobuz: returned files, all filtered",
            SourceResolver.providerOutcomeText(
                "Qobuz", emptyList(), null,
                done = true, timedOut = false, timeoutMs = 15_000L,
                filteredCount = 2,
            ),
        )
        assertEquals(
            "Qobuz: returned lossless; error (audio hook: boom)",
            SourceResolver.providerOutcomeText(
                "Qobuz", listOf(unstated), "audio hook: boom",
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
    }

    @Test
    fun `provider outcome suffixes never hide filtered timeout or error`() {
        val lossy = SourceStream(
            url = "https://aac.saavncdn.com/a_320.mp4",
            format = StreamFormat(codec = "aac"),
        )
        val unknown = SourceStream(
            url = "https://cdn.example.com/a.bin",
            format = StreamFormat(codec = "bin"),
        )
        assertEquals(
            "Lossless FLAC: returned lossy only; 2 filtered",
            SourceResolver.providerOutcomeText(
                "Lossless FLAC", listOf(lossy), null,
                done = true, timedOut = false, timeoutMs = 15_000L,
                filteredCount = 2,
            ),
        )
        assertEquals(
            "Lossless FLAC: returned lossy only; timeout after 15s",
            SourceResolver.providerOutcomeText(
                "Lossless FLAC", listOf(lossy), null,
                done = true, timedOut = true, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "Ima-flow: returned unknown-codec only",
            SourceResolver.providerOutcomeText(
                "Ima-flow", listOf(unknown), null,
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "Ima-flow: returned lossy + unknown-codec",
            SourceResolver.providerOutcomeText(
                "Ima-flow", listOf(lossy, unknown), null,
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "Qobuz: returned files, all filtered; error (boom)",
            SourceResolver.providerOutcomeText(
                "Qobuz", emptyList(), "boom",
                done = true, timedOut = false, timeoutMs = 15_000L,
                filteredCount = 1,
            ),
        )
        // Structured not-found is a clean empty answer, not an error.
        assertEquals(null, ExtensionManager.outcomeFailure(Outcome.NotFound()))
        assertEquals(null, ExtensionManager.outcomeFailure(Outcome.Found))
        assertEquals(
            "sign-in: needs login",
            ExtensionManager.outcomeFailure(Outcome.SignIn("needs login")),
        )
    }

    @Test
    fun `named none reason parses and renders as none not error`() {
        // Every spelling a hook may use to name a clean empty.
        val byOutcome = Outcome.parse(
            Hook.AUDIO_SOURCE,
            """{"outcome":"not-found","notFoundReason":"no catalogue hit"}""",
        )
        assertEquals(Outcome.NotFound("no catalogue hit"), byOutcome)
        assertEquals(null, ExtensionManager.outcomeFailure(byOutcome))
        assertEquals(
            "none (no catalogue hit)",
            ExtensionManager.outcomeNoneReason(byOutcome),
        )
        assertEquals(
            Outcome.NotFound("no validated match"),
            Outcome.parse(
                Hook.DOWNLOAD_SOURCE,
                """{"notFoundReason":"no validated match","files":[]}""",
            ),
        )
        assertEquals(
            Outcome.NotFound("proxy http 503"),
            Outcome.parse(
                Hook.AUDIO_SOURCE,
                """{"outcome":"none: proxy http 503"}""",
            ),
        )
        // A stray detail with no outcome never discards an answer.
        assertEquals(
            null,
            Outcome.parse(Hook.LYRICS, """{"detail":"x","plain":"la"}"""),
        )
        // Both hooks naming the same reason collapse to one line.
        assertEquals(
            "Qobuz: none (no catalogue hit)",
            SourceResolver.providerOutcomeText(
                "Qobuz", emptyList(),
                "download hook: none (no catalogue hit); " +
                    "audio hook: none (no catalogue hit)",
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        assertEquals(
            "Stream Bridge: none (proxy http 503)",
            SourceResolver.providerOutcomeText(
                "Stream Bridge", emptyList(), "none (proxy http 503)",
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        // A real error beside a named empty stays an error, with
        // the named reason kept.
        assertEquals(
            "Qobuz: error (audio hook: boom); none (no catalogue hit)",
            SourceResolver.providerOutcomeText(
                "Qobuz", emptyList(),
                "download hook: none (no catalogue hit); " +
                    "audio hook: boom",
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
        // Beside a usable answer the sibling hook's named empty
        // is noise and does not render.
        val lossy = SourceStream(
            url = "https://aac.saavncdn.com/a_320.mp4",
            format = StreamFormat(codec = "aac"),
        )
        assertEquals(
            "Qobuz: returned lossy only",
            SourceResolver.providerOutcomeText(
                "Qobuz", listOf(lossy),
                "download hook: none (no catalogue hit)",
                done = true, timedOut = false, timeoutMs = 15_000L,
            ),
        )
    }

    // ---- Dedupe ---------------------------------------------------------

    private fun option(
        id: String,
        sourceName: String,
        sourceConfigId: String?,
        url: String,
        kbps: Int = 1007,
        size: Long = 30_000_000L,
    ) = DownloadFormatOption(
        id = id, label = id, codec = "flac", bitrateKbps = kbps,
        sampleRateHz = 44_100, bitDepth = 16, sizeBytes = size,
        isEstimatedSize = false, formattedSize = "28.6 MB",
        streamUrl = url, fileExtension = "flac", isLossless = true,
        sourceName = sourceName, sourceConfigId = sourceConfigId,
    )

    @Test
    fun `distinct providers never collapse on identical url`() {
        val rows = listOf(
            option(
                "a", "Qobuz", "ext:qobuz",
                "https://cdn.example.com/same.flac",
            ),
            option(
                "b", "Deezer", "addon:deezer",
                "https://cdn.example.com/same.flac",
            ),
        )
        assertEquals(
            2, DownloadFormatResolver.dedupeDownloadOptions(rows).size,
        )
    }

    @Test
    fun `generic label alone never collapses a named provider`() {
        // Different file (size and kbps differ): no identity proof.
        val rows = listOf(
            option(
                "a", "Qobuz", "ext:qobuz",
                "https://cdn.example.com/a.flac", kbps = 1007,
                size = 30_000_000L,
            ),
            option(
                "b", "FLAC · 16-bit", null,
                "https://cdn.example.com/b.flac", kbps = 925,
                size = 21_000_000L,
            ),
        )
        assertEquals(
            2, DownloadFormatResolver.dedupeDownloadOptions(rows).size,
        )
    }

    @Test
    fun `audition keeps distinct providers with identical url`() {
        val a = SourceStream(
            url = "https://cdn.example.com/same.flac",
            format = StreamFormat(codec = "flac", bitDepth = 16),
            sourceConfigId = "ext:qobuz", sourceName = "Qobuz",
        )
        val b = a.copy(sourceConfigId = "addon:deezer", sourceName = "Deezer")
        assertEquals(2, LosslessPolicy.auditionOrder(listOf(a, b)).size)
        assertEquals(1, LosslessPolicy.auditionOrder(listOf(a, a)).size)
    }
}
