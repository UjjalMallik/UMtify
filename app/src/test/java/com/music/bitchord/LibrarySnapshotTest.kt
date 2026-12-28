package com.music.bitchord

import com.music.bitchord.data.HomeCache
import com.music.bitchord.data.LibraryCache
import com.music.bitchord.data.model.MostPlayedCardState
import com.music.bitchord.data.model.mostPlayedCardState
import com.music.bitchord.data.stats.LibrarySnapshot
import com.music.bitchord.data.stats.LibrarySnapshotCodec
import com.music.bitchord.data.stats.MostPlayedSnapshot
import com.music.bitchord.data.stats.RankedSnapshot
import com.music.bitchord.data.stats.SummarySnapshot
import com.music.bitchord.ui.HomeRefreshPolicy
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue 1: stale-while-revalidate snapshots render real values on the
 * first frame (2,791 minutes / 100 songs, never blank / "0 songs"),
 * invalidation never resurrects cleared history, and one slow shelf
 * leg never blocks the rest.
 */
class LibrarySnapshotTest {

    private fun populatedSnapshot(year: Int = 2026) = LibrarySnapshot(
        savedAtMs = 1_700_000_000_000L,
        year = year,
        bucketFingerprint = "2026-12:123:456",
        summary = SummarySnapshot(
            totalMs = 2_791L * 60_000L,
            totalPlays = 640,
            topSong = RankedSnapshot("Top Song", "Top Artist", "https://img/top.jpg", 9_000_000L, 42),
            topArtist = RankedSnapshot("Top Artist", null, null, 20_000_000L, 90),
            topAlbum = RankedSnapshot("Top Album", "Top Artist", null, 12_000_000L, 55),
        ),
        mostPlayed = (1..100).map { i ->
            MostPlayedSnapshot(
                videoId = "v$i",
                title = "Song $i",
                artist = "Artist $i",
                thumbnailUrl = "https://img/$i.jpg",
                artistId = null,
                albumId = null,
                albumName = null,
                localUri = null,
                localPath = null,
                playCount = 101 - i,
                lastPlayedAt = 1_700_000_000_000L - i,
            )
        },
    )

    @Test
    fun `snapshot round-trips minutes top song and 100 most played`() {
        val decoded = LibrarySnapshotCodec.decode(
            LibrarySnapshotCodec.encode(populatedSnapshot()),
        )!!
        assertEquals(2_791L, decoded.summary!!.totalMs / 60_000L)
        assertEquals("Top Song", decoded.summary!!.topSong!!.title)
        assertEquals(100, decoded.mostPlayed.size)
        assertEquals("v1", decoded.mostPlayed.first().toMostPlayedSong().song.videoId)
        assertEquals(100, decoded.mostPlayed.first().playCount)
    }

    @Test
    fun `explicit empty snapshot is distinct from absent`() {
        val empty = LibrarySnapshot(
            savedAtMs = 1L,
            year = 2026,
            bucketFingerprint = "",
            summary = null,
            mostPlayed = emptyList(),
        )
        val decoded = LibrarySnapshotCodec.decode(LibrarySnapshotCodec.encode(empty))!!
        assertTrue(decoded.isEmpty)
        // Absent/corrupt is unknown (skeleton), empty is known (empty state).
        assertNull(LibrarySnapshotCodec.decode(null))
        assertNull(LibrarySnapshotCodec.decode(""))
        assertNull(LibrarySnapshotCodec.decode("{not json"))
    }

    @Test
    fun `schema mismatch and cleared history discard, fingerprint mismatch is stale`() {
        val snapshot = populatedSnapshot()
        assertEquals(
            LibrarySnapshotCodec.Verdict.DISCARD,
            LibrarySnapshotCodec.validate(
                snapshot.copy(schemaVersion = 999), 2026, 3, snapshot.bucketFingerprint,
            ),
        )
        // Zero bucket files + non-empty snapshot: cleared history must
        // not resurrect from the snapshot.
        assertEquals(
            LibrarySnapshotCodec.Verdict.DISCARD,
            LibrarySnapshotCodec.validate(snapshot, 2026, 0, ""),
        )
        // New plays since the snapshot: display immediately, refresh now.
        assertEquals(
            LibrarySnapshotCodec.Verdict.STALE,
            LibrarySnapshotCodec.validate(snapshot, 2026, 3, "2026-12:999:999"),
        )
        assertEquals(
            LibrarySnapshotCodec.Verdict.FRESH,
            LibrarySnapshotCodec.validate(snapshot, 2026, 3, snapshot.bucketFingerprint),
        )
    }

    @Test
    fun `year rollover drops summary but keeps all-time most played`() {
        val snapshot = populatedSnapshot(year = 2025)
        assertEquals(
            LibrarySnapshotCodec.Verdict.STALE,
            LibrarySnapshotCodec.validate(snapshot, 2026, 3, snapshot.bucketFingerprint),
        )
        val rendered = LibrarySnapshotCodec.forYear(snapshot, 2026)
        assertNull(rendered.summary)
        assertEquals(100, rendered.mostPlayed.size)
    }

    @Test
    fun `most played loading never renders as zero songs`() {
        assertEquals(MostPlayedCardState.LOADING, mostPlayedCardState(loaded = false, songCount = 0))
        assertEquals(MostPlayedCardState.EMPTY, mostPlayedCardState(loaded = true, songCount = 0))
        assertEquals(MostPlayedCardState.POPULATED, mostPlayedCardState(loaded = true, songCount = 100))
        // Snapshot rows count as loaded/populated on the first frame.
        assertEquals(MostPlayedCardState.POPULATED, mostPlayedCardState(loaded = false, songCount = 100))
    }

    @Test
    fun `home and library snapshots are identity and version keyed`() {
        val home = HomeCache.Snapshot(
            versionCode = 42,
            schemaVersion = 5,
            shelves = emptyList(),
            identityKey = "listener-a",
            savedAtMs = 1L,
        )
        assertTrue(HomeCache.isUsable(home, "listener-a", versionCode = 42))
        assertFalse(HomeCache.isUsable(home, "listener-b", versionCode = 42))
        assertFalse(HomeCache.isUsable(home, "signed-out", versionCode = 42))
        // A plain app update no longer invalidates the Home snapshot:
        // only schema/identity do (cold network-only first Home fix).
        assertTrue(HomeCache.isUsable(home, "listener-a", versionCode = 43))
        assertFalse(
            HomeCache.isUsable(home.copy(schemaVersion = 4), "listener-a", versionCode = 42),
        )

        val library = LibraryCache.Snapshot(
            versionCode = 42,
            schemaVersion = 1,
            identityKey = "listener-a",
            savedAtMs = 1L,
            shelves = emptyList(),
        )
        assertTrue(LibraryCache.isUsable(library, "listener-a", versionCode = 42))
        assertFalse(LibraryCache.isUsable(library, "listener-b", versionCode = 42))
        assertFalse(LibraryCache.isUsable(library, "listener-a", versionCode = 43))
    }

    @Test
    fun `parallel shelf legs publish independently and one failure blocks nothing`() = runTest {
        val published = mutableListOf<String>()
        supervisorScope {
            val base = async {
                HomeRefreshPolicy.timed(500) { delay(300); "base" }
                    ?.let(published::add)
            }
            val supplement = async {
                HomeRefreshPolicy.timed(500) { delay(10); "supplement" }
                    ?.let(published::add)
            }
            val hung = async {
                HomeRefreshPolicy.timed(50) { delay(10_000); "hung" }
                    ?.let(published::add)
            }
            val failing = async {
                HomeRefreshPolicy.timed<String>(500) { error("boom") }
                    ?.let(published::add)
            }
            // Supplement publishes long before the slow base leg lands.
            delay(50)
            assertEquals(listOf("supplement"), published)
            listOf(base, supplement, hung, failing).forEach { it.await() }
        }
        assertEquals(listOf("supplement", "base"), published)
    }
}
