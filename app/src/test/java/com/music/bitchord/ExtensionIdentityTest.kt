package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.extensions.AudioStream
import com.music.bitchord.extensions.DownloadFile
import com.music.bitchord.extensions.ExtensionIdentity
import com.music.bitchord.extensions.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * No extension may give a wrong song: identity contradictions and
 * evidence-free answers are rejected so playback falls back to the
 * next source / YouTube Music, while legitimate variants pass.
 */
class ExtensionIdentityTest {

    private val target = TrackInfo(
        id = "x",
        uri = "",
        title = "Peaches",
        artist = "Justin Bieber",
        artists = listOf("Justin Bieber"),
        album = "Justice",
        durationMs = 198_000,
        isrc = "USUM72100001",
    )

    private fun claim(
        title: String? = null,
        artist: String? = null,
        isrc: String? = null,
        durationMs: Long? = null,
        isrcMatched: Boolean = false,
    ) = ExtensionIdentity.Claim(title, artist, isrc, durationMs, isrcMatched)

    @Test
    fun `unrelated first search hit is rejected`() {
        assertNotNull(
            ExtensionIdentity.rejectionReason(
                claim("Stay", "The Kid Laroi", durationMs = 141_000), target,
            ),
        )
    }

    @Test
    fun `same title different artist is rejected`() {
        assertNotNull(
            ExtensionIdentity.rejectionReason(
                claim("Peaches", "Jack Black", durationMs = 198_000), target,
            ),
        )
    }

    @Test
    fun `no identity and no duration is rejected`() {
        assertNotNull(ExtensionIdentity.rejectionReason(claim(), target))
        assertNotNull(
            ExtensionIdentity.rejectionReason(claim(durationMs = 0), target),
        )
    }

    @Test
    fun `title only claim is rejected`() {
        assertNotNull(
            ExtensionIdentity.rejectionReason(claim(title = "Peaches"), target),
        )
    }

    @Test
    fun `wrong duration is rejected even with right title and artist`() {
        assertNotNull(
            ExtensionIdentity.rejectionReason(
                claim("Peaches", "Justin Bieber", durationMs = 320_000),
                target,
            ),
        )
    }

    @Test
    fun `isrc mismatch vetoes, match accepts`() {
        // Edition ISRC mismatch with strong title/artist evidence
        // is not a veto; mismatch without it still rejects.
        assertNull(
            ExtensionIdentity.rejectionReason(
                claim("Peaches", "Justin Bieber", isrc = "USUM72199999"),
                target,
            ),
        )
        assertNotNull(
            ExtensionIdentity.rejectionReason(
                claim(isrc = "USUM72199999"),
                target,
            ),
        )
        assertNull(
            ExtensionIdentity.rejectionReason(
                claim(isrc = "us-um7-21-00001"), target,
            ),
        )
        assertNull(
            ExtensionIdentity.rejectionReason(
                claim(isrcMatched = true), target,
            ),
        )
    }

    @Test
    fun `legitimate variants pass`() {
        // Packaging and feat credits are formatting, not identity.
        assertNull(
            ExtensionIdentity.rejectionReason(
                claim(
                    "Peaches (feat. Daniel Caesar & Giveon)",
                    "Justin Bieber, Daniel Caesar",
                    durationMs = 200_000,
                ),
                target,
            ),
        )
        // Duration-only evidence within tolerance.
        assertNull(
            ExtensionIdentity.rejectionReason(
                claim(durationMs = 195_000), target,
            ),
        )
        // Remaster packaging.
        assertNull(
            ExtensionIdentity.rejectionReason(
                claim("Peaches (Remastered)", "Justin Bieber"),
                target,
            ),
        )
    }

    @Test
    fun `live version does not stand in for studio`() {
        assertNotNull(
            ExtensionIdentity.rejectionReason(
                claim("Peaches (Live)", "Justin Bieber", durationMs = 198_000),
                target,
            ),
        )
    }

    @Test
    fun `hook parsing carries identity and drops zero duration`() {
        val audio = AudioStream.parse(
            """{"url":"https://cdn.example.com/a.flac","codec":"flac",
                "title":"Peaches","artist":"Justin Bieber",
                "isrc":"USUM72100001","durationMs":0,"durationSec":198}""",
        )!!
        assertNull(
            ExtensionIdentity.rejectionReason(
                ExtensionIdentity.claimOf(audio), target,
            ),
        )
        val files = DownloadFile.parseList(
            """[{"url":"https://cdn.example.com/a.flac","format":"flac",
                 "matchedTrack":"Justin Bieber - Peaches",
                 "durationMs":198000}]""",
        )
        assertNull(
            ExtensionIdentity.rejectionReason(
                ExtensionIdentity.claimOf(files.single()), target,
            ),
        )
        val wrong = DownloadFile.parseList(
            """[{"url":"https://cdn.example.com/b.flac","format":"flac",
                 "matchedTrack":"Jack Black - Peaches",
                 "durationMs":198000}]""",
        )
        assertNotNull(
            ExtensionIdentity.rejectionReason(
                ExtensionIdentity.claimOf(wrong.single()), target,
            ),
        )
    }

    @Test
    fun `track matcher isrc mismatch and long drift reject`() {
        val wanted = TrackMatcher.Target(
            title = "Peaches",
            artist = "Justin Bieber",
            durationSec = 198,
            isrc = "USUM72100001",
        )
        fun song(duration: String, isrc: String?) = Song(
            videoId = "v",
            title = "Peaches",
            artist = "Justin Bieber",
            thumbnailUrl = null,
            durationText = duration,
            isrc = isrc,
        )
        assertNull(TrackMatcher.score(song("3:18", "USUM72199999"), wanted))
        // 60s drift with exact title and shared credit is the
        // official-video shape and stays matchable; the same drift
        // from another artist is not.
        assertNotNull(TrackMatcher.score(song("4:18", null), wanted))
        assertNull(
            TrackMatcher.score(
                song("4:18", null).copy(artist = "Someone Else"), wanted,
            ),
        )
        assertNotNull(TrackMatcher.score(song("3:20", "USUM72100001"), wanted))
    }

    @Test
    fun `edition isrc mismatch passes on strong evidence`() {
        assertNull(
            ExtensionIdentity.rejectionReason(
                claim("Peaches", "Justin Bieber", "USUM72199999", 198_000),
                target,
            ),
        )
        // Weak evidence: mismatch still vetoes.
        assertNotNull(
            ExtensionIdentity.rejectionReason(
                claim(isrc = "USUM72199999", durationMs = 198_000), target,
            ),
        )
    }

    @Test
    fun `unidentified verdict needs host measurement`() {
        assertEquals(
            ExtensionIdentity.Verdict.UNIDENTIFIED,
            ExtensionIdentity.verdict(claim(), target),
        )
        assertEquals(
            ExtensionIdentity.Verdict.REJECT,
            ExtensionIdentity.verdict(
                claim("Stay", "The Kid Laroi", durationMs = 141_000), target,
            ),
        )
    }

    @Test
    fun `nested and array identity parses`() {
        val stream = AudioStream.parse(
            """{"url":"https://x/t.flac","track":{"title":"Peaches",""" +
                """"artists":[{"name":"Justin Bieber"}]},"durationSeconds":198}""",
        )
        assertNotNull(stream)
        assertNull(
            ExtensionIdentity.rejectionReason(
                ExtensionIdentity.claimOf(stream!!), target,
            ),
        )
    }

    @Test
    fun `flac streaminfo duration measures exactly`() {
        val b = ByteArray(42)
        b[0] = 'f'.code.toByte(); b[1] = 'L'.code.toByte()
        b[2] = 'a'.code.toByte(); b[3] = 'C'.code.toByte()
        val rate = 48_000
        val total = rate * 198L
        b[18] = (rate shr 12).toByte()
        b[19] = (rate shr 4).toByte()
        b[20] = ((rate and 0xf) shl 4).toByte()
        b[21] = ((total shr 32) and 0x0f).toByte()
        b[22] = (total shr 24).toByte()
        b[23] = (total shr 16).toByte()
        b[24] = (total shr 8).toByte()
        b[25] = total.toByte()
        assertEquals(
            198_000L,
            com.music.bitchord.extensions.CandidateDurationProbe
                .flacDurationMs(b),
        )
    }
}
