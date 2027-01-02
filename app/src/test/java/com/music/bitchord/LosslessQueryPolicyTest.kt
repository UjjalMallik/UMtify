package com.music.bitchord

import com.music.bitchord.extensions.DownloadFile
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.LosslessQueryPolicy
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.extensions.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lossless request-volume batch: outcomes classify for caching,
 * 429 benches instead of re-asking, timeouts never cache, and a
 * download-hook answer derives the audio stream (one walk, not two).
 */
class LosslessQueryPolicyTest {

    @Test
    fun classifyOutcomesForCaching() {
        assertEquals(
            LosslessQueryPolicy.Kind.POSITIVE,
            LosslessQueryPolicy.classify(true, true, null),
        )
        assertEquals(
            LosslessQueryPolicy.Kind.NEGATIVE,
            LosslessQueryPolicy.classify(false, true, null),
        )
        assertEquals(
            LosslessQueryPolicy.Kind.NEGATIVE,
            LosslessQueryPolicy.classify(false, false, "none (no catalogue hit)"),
        )
        // Lossless in hand beside a 429 lane note is still
        // positive: throwing it away re-spends the budget.
        assertEquals(
            LosslessQueryPolicy.Kind.POSITIVE,
            LosslessQueryPolicy.classify(
                true, true,
                "qobuz lane arcod.xyz 429; netease flac",
            ),
        )
        assertEquals(
            LosslessQueryPolicy.Kind.RATE_LIMITED,
            LosslessQueryPolicy.classify(
                false, false,
                "none (proxy http 429: Too many searches from this network 14/min)",
            ),
        )
        assertEquals(
            LosslessQueryPolicy.Kind.UNCACHEABLE,
            LosslessQueryPolicy.classify(false, false, "timeout after 15000ms"),
        )
        assertEquals(
            LosslessQueryPolicy.Kind.UNCACHEABLE,
            LosslessQueryPolicy.classify(false, true, "error (host cut)"),
        )
    }

    @Test
    fun storeExpiresByKind() {
        val store = LosslessQueryPolicy.Store<String>()
        store.put("pos", "flac", LosslessQueryPolicy.Kind.POSITIVE, 0L)
        store.put("neg", "none", LosslessQueryPolicy.Kind.NEGATIVE, 0L)
        store.put("bad", "x", LosslessQueryPolicy.Kind.UNCACHEABLE, 0L)
        assertEquals("flac", store.get("pos", 60_000L)?.first)
        assertNull(store.get("neg", 60_000L))
        assertNull(store.get("bad", 0L))
        assertNull(store.get("pos", LosslessQueryPolicy.POSITIVE_TTL_MS))
    }

    @Test
    fun deriveAudioStreamPicksBestLosslessFile() {
        fun file(format: String, depth: Int?, url: String) = DownloadFile(
            url = url, manifest = null, headers = emptyMap(),
            format = format, bitDepth = depth, sampleRate = 48000,
            sizeHint = 1000L, provider = "qobuz", isrcMatched = false,
        )
        val stream = ExtensionManager.deriveAudioStream(
            listOf(
                file("m4a", null, "https://x/lossy"),
                file("flac", 16, "https://x/cd"),
                file("flac", 24, "https://x/hires"),
            ),
        )
        assertEquals("https://x/hires", stream?.url)
        assertEquals(24, stream?.bitDepth)
        assertNull(
            ExtensionManager.deriveAudioStream(
                listOf(file("m4a", null, "https://x/lossy")),
            ),
        )
    }

    // ---- P0-2 (2027-01-02): picker/playback ask parity ----

    private fun extension(id: String) = InstalledExtension(
        id = id,
        manifest = Manifest(
            id = id, name = id, version = "1.0", author = "test",
        ),
        grantedKeys = emptySet(),
    )

    private fun track(
        id: String,
        title: String = "Khadke Glassy",
        artist: String = "Test Artist",
        durationMs: Long = 213_000L,
    ) = TrackInfo(
        id = id, uri = "", title = title, artist = artist,
        artists = listOf(artist), album = "", durationMs = durationMs,
    )

    private fun tierFile(
        format: String,
        depth: Int?,
        rate: Int?,
        url: String,
        bitrate: Int? = null,
    ) = DownloadFile(
        url = url, manifest = null, headers = emptyMap(),
        format = format, bitDepth = depth, sampleRate = rate,
        sizeHint = 1000L, provider = "qobuz", isrcMatched = false,
        bitrateKbps = bitrate,
    )

    @Test
    fun cacheKeyIgnoresTrackHint() {
        val ext = extension("ext.qobuz")
        // Picker carries the videoId, playback the mediaId:
        // same recording, one shared outcome entry.
        val picker = ExtensionManager.losslessCacheKey(
            ext, track(id = "video123"), "cd",
        )
        val playback = ExtensionManager.losslessCacheKey(
            ext,
            track(
                id = "media:xyz", title = " khadke  glassy ",
                artist = "TEST ARTIST", durationMs = 213_400L,
            ),
            "cd",
        )
        assertEquals(picker, playback)
        // A 1s picker/playback duration difference must not
        // split the entry (duration is not in the key; the
        // reuse guard checks stated candidate duration).
        assertEquals(
            picker,
            ExtensionManager.losslessCacheKey(
                ext, track(id = "video123", durationMs = 214_000L), "cd",
            ),
        )
        // Cross-hook gate ignores quality too: cd and
        // hi-res asks walk one catalogue, serialised.
        assertEquals(
            ExtensionManager.losslessGateKey(ext, track(id = "a")),
            ExtensionManager.losslessGateKey(
                ext, track(id = "b", durationMs = 999_000L),
            ),
        )
        // Identity still separates real differences.
        assertNotEquals(
            picker,
            ExtensionManager.losslessCacheKey(
                ext, track(id = "video123", title = "Other Song"), "cd",
            ),
        )
        assertNotEquals(
            picker,
            ExtensionManager.losslessCacheKey(
                extension("ext.other"), track(id = "video123"), "cd",
            ),
        )
        assertNotEquals(
            picker,
            ExtensionManager.losslessCacheKey(
                ext, track(id = "video123"), "hi-res",
            ),
        )
    }

    @Test
    fun playbackAskEqualsPickerAsk() {
        // Download hook: collect-all lanes + explicit probe
        // on both paths, never first-union playback.
        val pickerDownload = ExtensionManager.losslessHookAsk(
            explicitAsk = true, downloadHook = true,
        )
        val playbackDownload = ExtensionManager.losslessHookAsk(
            explicitAsk = false, downloadHook = true,
        )
        // Same strength both paths; playback additionally
        // emits the first tier-valid FLAC while lanes
        // continue, the picker collects the full union.
        assertTrue(pickerDownload.collectAllLanes)
        assertTrue(playbackDownload.collectAllLanes)
        assertTrue(playbackDownload.explicitProbe)
        assertTrue(playbackDownload.emitEarlyTierWin)
        assertFalse(pickerDownload.emitEarlyTierWin)
        // Audio hook: explicit probe on both paths; the
        // single-stream hook keeps its tier-correct early
        // win instead of collecting past a usable FLAC.
        val pickerAudio = ExtensionManager.losslessHookAsk(
            explicitAsk = true, downloadHook = false,
        )
        val playbackAudio = ExtensionManager.losslessHookAsk(
            explicitAsk = false, downloadHook = false,
        )
        assertEquals(pickerAudio, playbackAudio)
        assertTrue(playbackAudio.explicitProbe)
        assertFalse(playbackAudio.collectAllLanes)
    }

    @Test
    fun deriveIsTierCorrect() {
        val files = listOf(
            tierFile("m4a", null, 44100, "https://x/lossy", 320),
            tierFile("flac", 24, 96000, "https://x/hires", 3000),
            tierFile("flac", 16, 48000, "https://x/cd", 900),
        )
        // Plain Lossless derives the 16-bit file in the same
        // list, not the max-depth file playback tier-rejects.
        assertEquals(
            "https://x/cd",
            ExtensionManager.deriveAudioStream(files, "cd")?.url,
        )
        assertEquals(
            "https://x/hires",
            ExtensionManager.deriveAudioStream(files, "hi-res")?.url,
        )
        // 16-bit past CD rate is outside the plain tier too.
        assertEquals(
            "https://x/cd",
            ExtensionManager.deriveAudioStream(
                listOf(
                    tierFile("flac", 16, 96000, "https://x/cd96"),
                    tierFile("flac", 16, 48000, "https://x/cd"),
                ),
                "cd",
            )?.url,
        )
        // Tier-wrong-only lossless derives nothing at cd, so
        // the audio hook is asked instead of settling.
        assertNull(
            ExtensionManager.deriveAudioStream(
                listOf(tierFile("flac", 24, 48000, "https://x/hires")),
                "cd",
            ),
        )
        // The lossy fallback never re-picks the refused
        // lossless file by bitrate.
        assertEquals(
            "https://x/lossy",
            ExtensionManager.deriveAnyAudioStream(
                listOf(
                    tierFile("flac", 24, 96000, "https://x/hires", 3000),
                    tierFile("m4a", null, 44100, "https://x/lossy", 320),
                ),
                "cd",
            )?.url,
        )
        assertNull(
            ExtensionManager.deriveAnyAudioStream(
                listOf(
                    tierFile("flac", 24, 96000, "https://x/hires", 3000),
                ),
                "cd",
            ),
        )
        assertEquals(
            "https://x/cd",
            ExtensionManager.deriveAnyAudioStream(files, "cd")?.url,
        )
    }

    @Test
    fun tierCorrectLosslessTruthTable() {
        assertTrue(
            ExtensionManager.isTierCorrectLossless(
                "flac", 16, 44100, "cd",
            ),
        )
        assertFalse(
            ExtensionManager.isTierCorrectLossless(
                "flac", 24, 48000, "cd",
            ),
        )
        assertFalse(
            ExtensionManager.isTierCorrectLossless(
                "flac", 16, 96000, "cd",
            ),
        )
        // Unstated depth/rate is allowed at plain Lossless.
        assertTrue(
            ExtensionManager.isTierCorrectLossless(
                "flac", null, null, "cd",
            ),
        )
        assertTrue(
            ExtensionManager.isTierCorrectLossless(
                "flac", 24, 192000, "hi-res",
            ),
        )
        // A lossy codec claiming depth is never lossless.
        assertFalse(
            ExtensionManager.isTierCorrectLossless(
                "aac", 16, 44100, "cd",
            ),
        )
        assertFalse(
            ExtensionManager.isTierCorrectLossless(
                "mp3", 24, 48000, "hi-res",
            ),
        )
        assertTrue(
            ExtensionManager.isTierCorrectLossless(
                null, 16, 44100, "cd",
            ),
        )
        assertFalse(
            ExtensionManager.isTierCorrectLossless(
                null, 24, 44100, "cd",
            ),
        )
        assertEquals(
            0, ExtensionManager.candidateTierRank("flac", 16, 48000, "cd"),
        )
        assertEquals(
            1, ExtensionManager.candidateTierRank("flac", 24, 48000, "cd"),
        )
        assertEquals(
            2, ExtensionManager.candidateTierRank("m4a", null, 44100, "cd"),
        )
        assertEquals(
            0, ExtensionManager.candidateTierRank("flac", 24, 96000, "hi-res"),
        )
        assertEquals(
            1, ExtensionManager.candidateTierRank("flac", 16, 48000, "hi-res"),
        )
    }

    @Test
    fun pickerSuccessBeatsPlaybackNegative() {
        val positive = LosslessQueryPolicy.Kind.POSITIVE
        val negative = LosslessQueryPolicy.Kind.NEGATIVE
        val limited = LosslessQueryPolicy.Kind.RATE_LIMITED
        // Cross-hook proof is read before an own negative.
        assertTrue(
            ExtensionManager.crossPositiveBeatsOwn(negative, positive),
        )
        assertTrue(
            ExtensionManager.crossPositiveBeatsOwn(limited, positive),
        )
        assertTrue(
            ExtensionManager.crossPositiveBeatsOwn(null, positive),
        )
        assertFalse(
            ExtensionManager.crossPositiveBeatsOwn(positive, positive),
        )
        assertFalse(
            ExtensionManager.crossPositiveBeatsOwn(negative, negative),
        )
        assertFalse(
            ExtensionManager.crossPositiveBeatsOwn(negative, null),
        )
        // Explicit picker ask re-queries past a negative;
        // playback reads it as the volume guard it is.
        assertTrue(ExtensionManager.servesOwnCachedOutcome(positive, true))
        assertFalse(ExtensionManager.servesOwnCachedOutcome(negative, true))
        assertTrue(ExtensionManager.servesOwnCachedOutcome(negative, false))
        assertFalse(ExtensionManager.servesOwnCachedOutcome(limited, true))
        assertTrue(ExtensionManager.servesOwnCachedOutcome(limited, false))
    }

    @Test
    fun detachedNegativeNeverClobbersProof() {
        val positive = LosslessQueryPolicy.Kind.POSITIVE
        val negative = LosslessQueryPolicy.Kind.NEGATIVE
        val limited = LosslessQueryPolicy.Kind.RATE_LIMITED
        // A stale detached walk finishing after picker proof
        // must not overwrite the positive entry.
        assertFalse(
            ExtensionManager.shouldCacheOutcome(
                positive, negative, abandoned = false,
            ),
        )
        assertFalse(
            ExtensionManager.shouldCacheOutcome(
                positive, limited, abandoned = false,
            ),
        )
        assertTrue(
            ExtensionManager.shouldCacheOutcome(
                positive, positive, abandoned = false,
            ),
        )
        assertTrue(
            ExtensionManager.shouldCacheOutcome(
                negative, positive, abandoned = false,
            ),
        )
        assertTrue(
            ExtensionManager.shouldCacheOutcome(
                null, negative, abandoned = false,
            ),
        )
        // Caller gave up: only a positive may still cache.
        assertFalse(
            ExtensionManager.shouldCacheOutcome(
                null, negative, abandoned = true,
            ),
        )
        assertTrue(
            ExtensionManager.shouldCacheOutcome(
                null, positive, abandoned = true,
            ),
        )
    }
}
