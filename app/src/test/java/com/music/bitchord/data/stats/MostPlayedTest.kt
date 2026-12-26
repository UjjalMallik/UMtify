package com.music.bitchord.data.stats

import com.music.bitchord.data.model.MostPlayedPeriod
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/**
 * Most Played ranking and housekeeping rules: minimum plays, the 100
 * cap, plays-then-time-then-recency ordering, plays-first eviction,
 * metadata refresh, remove matching, the pause gate, and the period
 * windows behind the detail chips.
 */
class MostPlayedTest {

    private fun ranked(
        id: String,
        plays: Int,
        ms: Long,
        last: Long = 0L,
    ): RankedSong = RankedSong(
        song = Song(videoId = id, title = "Title $id", artist = "Artist", thumbnailUrl = null),
        ms = ms,
        plays = plays,
        lastPlayedAt = last,
    )

    @Test
    fun rankingRequiresTwoPlaysAndOrdersByPlaysThenTimeThenRecency() {
        val ranked = rankMostPlayed(
            listOf(
                ranked("once", plays = 1, ms = 600_000L, last = 900L),
                ranked("recent", plays = 5, ms = 100_000L, last = 900L),
                ranked("longer", plays = 5, ms = 300_000L, last = 100L),
                ranked("most", plays = 9, ms = 10_000L, last = 50L),
                ranked("older", plays = 5, ms = 100_000L, last = 200L),
            ),
            limit = 100,
        )
        assertEquals(
            listOf("most", "longer", "recent", "older"),
            ranked.map { it.song.videoId },
        )
        assertEquals(listOf(9, 5, 5, 5), ranked.map { it.playCount })
    }

    @Test
    fun rankingCapsAtOneHundredAndHonoursSmallerLimits() {
        val songs = (1..150).map { i ->
            ranked("song$i", plays = 200 - i, ms = i * 1_000L)
        }
        assertEquals(100, rankMostPlayed(songs, limit = 100).size)
        assertEquals(100, rankMostPlayed(songs, limit = 500).size)
        assertEquals(3, rankMostPlayed(songs, limit = 3).size)
        assertTrue(rankMostPlayed(songs, limit = 0).isEmpty())
    }

    @Test
    fun periodChipsMapToReplayWindows() {
        assertEquals(
            ReplayPeriod.THIS_MONTH,
            MostPlayedPeriod.THIS_MONTH.toReplayPeriod(),
        )
        assertEquals(
            ReplayPeriod.THIS_YEAR,
            MostPlayedPeriod.THIS_YEAR.toReplayPeriod(),
        )
        assertEquals(
            ReplayPeriod.ALL_TIME,
            MostPlayedPeriod.ALL_TIME.toReplayPeriod(),
        )
        val today = LocalDate.of(2026, 12, 26)
        assertTrue(ReplayPeriod.THIS_MONTH.covers(YearMonth.of(2026, 12), today))
        assertFalse(ReplayPeriod.THIS_MONTH.covers(YearMonth.of(2026, 11), today))
        assertTrue(ReplayPeriod.THIS_YEAR.covers(YearMonth.of(2026, 1), today))
        assertFalse(ReplayPeriod.THIS_YEAR.covers(YearMonth.of(2025, 12), today))
        assertTrue(ReplayPeriod.ALL_TIME.covers(YearMonth.of(2020, 1), today))
    }

    @Test
    fun evictionKeepsManyPlaysShortTrackOverOncePlayedLongTrack() {
        val tracks = mutableMapOf(
            "short" to TrackEntry(
                id = "short", title = "Short", artist = "A",
                ms = 20 * 35_000L, plays = 20, last = 100L,
            ),
            "long" to TrackEntry(
                id = "long", title = "Long", artist = "A",
                ms = 3_600_000L, plays = 1, last = 900L,
            ),
            "mid" to TrackEntry(
                id = "mid", title = "Mid", artist = "A",
                ms = 600_000L, plays = 3, last = 500L,
            ),
        )
        tracks.trimTracksTo(2)
        assertEquals(setOf("short", "mid"), tracks.keys)
    }

    @Test
    fun metadataRefreshOnlyReplacesPlaceholders() {
        assertEquals(
            "Real Title",
            betterTrackTitle("track01.mp3", "Real Title"),
        )
        assertEquals("Real Title", betterTrackTitle("", "Real Title"))
        assertEquals(
            "Real Title",
            betterTrackTitle("/storage/music/track01.flac", "Real Title"),
        )
        // A good stored title is never overwritten by a later credit.
        assertEquals(
            "Real Title",
            betterTrackTitle("Real Title", "Real Title (Official Video)"),
        )
        assertEquals(
            "track01.mp3",
            betterTrackTitle("track01.mp3", "other02.mp3"),
        )
        assertEquals(
            "Real Artist",
            betterTrackArtist("Unknown Artist", "Real Artist"),
        )
        assertEquals("Real Artist", betterTrackArtist("", "Real Artist"))
        assertEquals(
            "Real Artist",
            betterTrackArtist("Real Artist", "Unknown Artist"),
        )
        assertEquals(
            "Real Artist",
            betterTrackArtist("Real Artist", "Someone Else"),
        )
    }

    @Test
    fun removeMatchingCoversExactIdAndMergedRecordingOnly() {
        val song = Song(
            videoId = "abcdefghijk",
            title = "Mast Kalander",
            artist = "Artist One",
            thumbnailUrl = null,
        )
        assertTrue(
            entryMatchesRecording(
                TrackEntry(id = "abcdefghijk", title = "Anything", artist = "Whoever"),
                song,
            ),
        )
        // Same recording under a device id merges, so it removes too.
        assertTrue(
            entryMatchesRecording(
                TrackEntry(
                    id = "content://media/external/audio/42",
                    title = "Mast Kalander",
                    artist = "Artist One",
                ),
                song,
            ),
        )
        // A remix and a same-title cover are different recordings.
        assertFalse(
            entryMatchesRecording(
                TrackEntry(id = "bbbbbbbbbbb", title = "Mast Kalander (Remix)", artist = "Artist One"),
                song,
            ),
        )
        assertFalse(
            entryMatchesRecording(
                TrackEntry(id = "ccccccccccc", title = "Mast Kalander", artist = "Artist Two"),
                song,
            ),
        )
    }

    @Test
    fun pauseGateStopsCountingOnly() {
        assertTrue(shouldRecordListening(countingPaused = false))
        assertFalse(shouldRecordListening(countingPaused = true))
    }
}
