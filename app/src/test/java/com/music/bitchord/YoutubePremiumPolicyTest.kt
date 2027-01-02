package com.music.bitchord

import com.music.bitchord.data.innertube.YoutubePremiumPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubePremiumPolicyTest {

    // ---- Who may ask ---------------------------------------------------

    @Test
    fun `declared premium signed in under a high ceiling asks`() {
        // High and Lossless on either connection carry an unbounded
        // ceiling; the picker asks at exactly 256.
        assertTrue(YoutubePremiumPolicy.premiumAsk(true, false, true, Int.MAX_VALUE))
        assertTrue(YoutubePremiumPolicy.premiumAsk(true, false, true, 256))
    }

    @Test
    fun `evidence alone asks even with the toggle off`() {
        assertTrue(YoutubePremiumPolicy.premiumAsk(false, true, true, Int.MAX_VALUE))
    }

    @Test
    fun `free and guest never ask`() {
        // Toggle off, nothing seen: the ordinary ask, whose ceiling is
        // itag 251 for free and guest alike.
        assertFalse(YoutubePremiumPolicy.premiumAsk(false, false, true, Int.MAX_VALUE))
        assertFalse(YoutubePremiumPolicy.premiumAsk(false, false, false, Int.MAX_VALUE))
        // Declared but signed out: there is no session to ask with.
        assertFalse(YoutubePremiumPolicy.premiumAsk(true, false, false, Int.MAX_VALUE))
        assertFalse(YoutubePremiumPolicy.premiumAsk(false, true, false, Int.MAX_VALUE))
    }

    @Test
    fun `data saver ceilings never ask however the toggle sits`() {
        // Medium (160) caps at the 251 rung, Low (64) below it; the
        // download Standard rung (128) likewise.
        assertFalse(YoutubePremiumPolicy.premiumAsk(true, true, true, 160))
        assertFalse(YoutubePremiumPolicy.premiumAsk(true, true, true, 128))
        assertFalse(YoutubePremiumPolicy.premiumAsk(true, true, true, 64))
        assertFalse(YoutubePremiumPolicy.premiumAsk(true, true, true, 255))
    }

    // ---- Ceiling acceptance ---------------------------------------------

    @Test
    fun `premium vbr rung measures past a 256 ceiling and is kept`() {
        // itag 774 is nominally 256 but VBR: 265 is that rung.
        assertTrue(YoutubePremiumPolicy.acceptsKbps(265, 256, premium = true))
        assertTrue(YoutubePremiumPolicy.acceptsKbps(301, 256, premium = true))
        assertTrue(YoutubePremiumPolicy.acceptsKbps(256, 256, premium = true))
    }

    @Test
    fun `the vbr allowance is premium only and bounded`() {
        assertFalse(YoutubePremiumPolicy.acceptsKbps(265, 256, premium = false))
        assertFalse(YoutubePremiumPolicy.acceptsKbps(384, 256, premium = true))
        assertFalse(YoutubePremiumPolicy.acceptsKbps(265, 160, premium = true))
    }

    @Test
    fun `free ladder fits its ceilings and unstated rates pass`() {
        assertTrue(YoutubePremiumPolicy.acceptsKbps(141, 160, premium = false))
        assertTrue(YoutubePremiumPolicy.acceptsKbps(128, 160, premium = false))
        assertFalse(YoutubePremiumPolicy.acceptsKbps(141, 64, premium = false))
        assertTrue(YoutubePremiumPolicy.acceptsKbps(0, 64, premium = false))
    }

    // ---- Evidence ---------------------------------------------------------

    @Test
    fun `only premium rungs count as evidence`() {
        assertTrue(YoutubePremiumPolicy.isPremiumEvidence(774, 265))
        assertTrue(YoutubePremiumPolicy.isPremiumEvidence(141, 256))
        assertTrue(YoutubePremiumPolicy.isPremiumEvidence(null, 256))
        assertFalse(YoutubePremiumPolicy.isPremiumEvidence(251, 141))
        assertFalse(YoutubePremiumPolicy.isPremiumEvidence(140, 128))
        assertFalse(YoutubePremiumPolicy.isPremiumEvidence(null, 160))
        assertFalse(YoutubePremiumPolicy.isPremiumEvidence(null, 0))
    }

    // ---- Preference and fallback -------------------------------------------

    @Test
    fun `preference is 774 over 141 over 251 over 140`() {
        val ranks = listOf(774, 141, 251, 140).map {
            YoutubePremiumPolicy.preferenceRank(it, 0)
        }
        assertEquals(ranks.sorted(), ranks)
        assertEquals(4, ranks.distinct().size)
    }

    @Test
    fun `a free answer to a premium ask is stable best not weak`() {
        // Toggle wrongly on, free account: 251 at ~141 plays as-is, no
        // second anonymous ask taxing every track.
        assertFalse(
            YoutubePremiumPolicy.isWeakPremiumResult(141, "audio/webm; codecs=\"opus\"", false),
        )
        assertFalse(
            YoutubePremiumPolicy.isWeakPremiumResult(265, "audio/webm; codecs=\"opus\"", false),
        )
    }

    @Test
    fun `an aac only answer to an opus premium ask tries the anonymous ladder`() {
        assertTrue(
            YoutubePremiumPolicy.isWeakPremiumResult(128, "audio/mp4; codecs=\"mp4a.40.2\"", false),
        )
        assertTrue(
            YoutubePremiumPolicy.isWeakPremiumResult(64, "audio/webm; codecs=\"opus\"", false),
        )
        // An M4A ask expects 140 when 141 is absent.
        assertFalse(
            YoutubePremiumPolicy.isWeakPremiumResult(128, "audio/mp4; codecs=\"mp4a.40.2\"", true),
        )
        assertFalse(YoutubePremiumPolicy.isWeakPremiumResult(0, "audio/mp4", false))
    }

    // ---- Cache key -----------------------------------------------------------

    @Test
    fun `cache key separates premium state and ceiling`() {
        val premium = YoutubePremiumPolicy.cacheKey("abc", premium = true, maxKbps = Int.MAX_VALUE)
        val free = YoutubePremiumPolicy.cacheKey("abc", premium = false, maxKbps = Int.MAX_VALUE)
        val saver = YoutubePremiumPolicy.cacheKey("abc", premium = false, maxKbps = 160)
        assertTrue(premium != free)
        assertTrue(free != saver)
        assertTrue(premium.startsWith("abc|"))
        assertEquals(
            premium,
            YoutubePremiumPolicy.cacheKey("abc", premium = true, maxKbps = Int.MAX_VALUE),
        )
    }

    // ---- URL reading -----------------------------------------------------------

    @Test
    fun `itag and drc are read from the media url`() {
        val premium = "https://rr1---sn.example.googlevideo.com/videoplayback?itag=774&mime=audio%2Fwebm"
        assertEquals(774, YoutubePremiumPolicy.itagOf(premium))
        assertFalse(YoutubePremiumPolicy.isDrc(premium))
        val drc = "https://rr1---sn.example.googlevideo.com/videoplayback?itag=251&drc=1"
        assertEquals(251, YoutubePremiumPolicy.itagOf(drc))
        assertTrue(YoutubePremiumPolicy.isDrc(drc))
        assertNull(YoutubePremiumPolicy.itagOf("https://example.com/audio"))
        assertFalse(YoutubePremiumPolicy.isDrc("https://example.com/audio"))
    }
}
