package com.music.bitchord

import com.music.bitchord.extensions.DownloadFile
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.LosslessQueryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
