package com.music.bitchord

import com.music.bitchord.download.DownloadReconciliation
import com.music.bitchord.download.DownloadReconciliation.CanonicalFile
import com.music.bitchord.download.DownloadReconciliation.Location
import com.music.bitchord.download.DownloadReconciliation.Presence
import com.music.bitchord.download.DownloadReconciliation.RecordGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 49-vs-16 bug in miniature: the registry claimed far more than the
 * canonical `Music/UMtify` folder held, because aliases, ghosts, hidden
 * private copies and packaged downloads all counted as files. These tests
 * pin the reconciliation rules that make the badge count equal playable
 * canonical files.
 */
class DownloadReconciliationTest {

    private fun group(
        ids: List<String>,
        name: String,
        location: Location,
        exists: Boolean = true,
        uri: String = "file:///x/$name",
        presence: Presence = if (exists) Presence.EXISTS else Presence.GONE,
    ) = RecordGroup(
        ids = ids,
        uri = uri,
        identityKey = DownloadReconciliation.identityKeyForName(name),
        location = location,
        presence = presence,
    )

    private fun canonical(name: String) = CanonicalFile(
        uri = "content://media/external/audio/media/$name",
        identityKey = DownloadReconciliation.canonicalIdentity(name),
    )

    @Test
    fun `ghost records are pruned and do not count`() {
        val plan = DownloadReconciliation.plan(
            groups = listOf(
                group(listOf("a"), "A.m4a", Location.CANONICAL),
                group(listOf("b", "b-alias"), "B.m4a", Location.CANONICAL, exists = false),
            ),
            canonicalFiles = listOf(canonical("A.m4a")),
        )
        assertEquals(listOf("b", "b-alias"), plan.pruneIds)
        assertEquals(1, plan.resultingCount)
    }

    @Test
    fun `alias ids for one canonical file count once`() {
        val plan = DownloadReconciliation.plan(
            groups = listOf(group(listOf("asked", "fetched"), "A.m4a", Location.CANONICAL)),
            canonicalFiles = listOf(canonical("A.m4a")),
        )
        assertEquals(1, plan.keep.size)
        assertEquals(1, plan.resultingCount)
        assertTrue(plan.pruneIds.isEmpty())
        assertTrue(plan.adopt.isEmpty())
    }

    @Test
    fun `same canonical file recorded as file and content uri keeps one row`() {
        val plan = DownloadReconciliation.plan(
            groups = listOf(
                group(listOf("a"), "A.m4a", Location.CANONICAL, uri = "file:///Music/UMtify/A.m4a"),
                group(listOf("a2"), "A.m4a", Location.CANONICAL, uri = "content://media/123"),
            ),
            canonicalFiles = listOf(canonical("A.m4a")),
        )
        assertEquals(1, plan.keep.size)
        assertEquals(listOf("a2"), plan.pruneIds)
        assertEquals(1, plan.resultingCount)
    }

    @Test
    fun `hidden private duplicate of a canonical file is dropped, not migrated`() {
        val plan = DownloadReconciliation.plan(
            groups = listOf(
                group(listOf("a"), "A.m4a", Location.CANONICAL),
                group(listOf("a-hidden"), "A.m4a", Location.MIGRATABLE_FILE),
            ),
            canonicalFiles = listOf(canonical("A.m4a")),
        )
        assertEquals(1, plan.duplicateHidden.size)
        assertTrue(plan.migrate.isEmpty())
        assertEquals(1, plan.resultingCount)
    }

    @Test
    fun `private, legacy and packaged downloads migrate into the canonical folder`() {
        val plan = DownloadReconciliation.plan(
            groups = listOf(
                group(listOf("p"), "P.m4a", Location.MIGRATABLE_FILE),
                group(listOf("l"), "L.m4a", Location.MIGRATABLE_FILE),
                group(listOf("h"), "H.m4a", Location.PACKAGED),
                group(listOf("o"), "O.m4a", Location.OTHER_CONTENT),
            ),
            canonicalFiles = emptyList(),
        )
        assertEquals(4, plan.migrate.size)
        assertEquals(4, plan.resultingCount)
    }

    @Test
    fun `unrecorded canonical files are adopted`() {
        val plan = DownloadReconciliation.plan(
            groups = emptyList(),
            canonicalFiles = listOf(canonical("A.m4a"), canonical("B.flac")),
        )
        assertEquals(2, plan.adopt.size)
        assertEquals(2, plan.resultingCount)
    }

    @Test
    fun `the 49 vs 16 scenario reconciles to the folder contents`() {
        // 16 real canonical files; the registry additionally held ghosts,
        // hidden duplicates and alias rows that inflated the badge to 49.
        val names = (1..16).map { "Track$it.m4a" }
        val groups = mutableListOf<RecordGroup>()
        names.forEachIndexed { i, name ->
            groups += group(listOf("id$i", "alias$i"), name, Location.CANONICAL)
            groups += group(listOf("hidden$i"), name, Location.MIGRATABLE_FILE)
        }
        repeat(17) { groups += group(listOf("ghost$it"), "Ghost$it.m4a", Location.CANONICAL, exists = false) }
        val plan = DownloadReconciliation.plan(groups, names.map { canonical(it) })
        assertEquals(16, plan.resultingCount)
        assertEquals(17, plan.pruneIds.size)
        assertEquals(16, plan.duplicateHidden.size)
        assertTrue(plan.migrate.isEmpty())
        assertTrue(plan.adopt.isEmpty())
    }

    @Test
    fun `only exactly Music UMtify is canonical`() {
        assertTrue(DownloadReconciliation.isCanonicalRelativePath("Music/UMtify"))
        assertTrue(DownloadReconciliation.isCanonicalRelativePath("Music/UMtify/"))
        assertTrue(DownloadReconciliation.isCanonicalRelativePath("music/umtify"))
        assertFalse(DownloadReconciliation.isCanonicalRelativePath("Download/UMtify"))
        assertFalse(DownloadReconciliation.isCanonicalRelativePath("Music/UMtify/sub"))
        assertFalse(DownloadReconciliation.isCanonicalRelativePath("Music/BitChord"))
        assertFalse(DownloadReconciliation.isCanonicalRelativePath("Music/UMtify2"))
        assertFalse(DownloadReconciliation.isCanonicalRelativePath(null))
        assertFalse(DownloadReconciliation.isCanonicalRelativePath(""))
    }

    @Test
    fun `path classification recognises canonical, packaged and migratable`() {
        assertEquals(
            Location.CANONICAL,
            DownloadReconciliation.classifyFilePath("/storage/emulated/0/Music/UMtify/A.m4a", null),
        )
        assertEquals(
            Location.PACKAGED,
            DownloadReconciliation.classifyFilePath(
                "/data/data/app/files/offline-hls/abc/playlist.m3u8", null,
            ),
        )
        assertEquals(
            Location.MIGRATABLE_FILE,
            DownloadReconciliation.classifyFilePath("/data/data/app/files/downloads/A.m4a", null),
        )
        assertEquals(
            Location.MIGRATABLE_FILE,
            DownloadReconciliation.classifyFilePath("/storage/emulated/0/Music/BitChord/A.m4a", null),
        )
        // A subfolder of the canonical folder is not itself canonical.
        assertEquals(
            Location.MIGRATABLE_FILE,
            DownloadReconciliation.classifyFilePath(
                "/storage/emulated/0/Music/UMtify/sub/A.m4a", null,
            ),
        )
    }

    @Test
    fun `canonical identity is case-insensitive on the filename`() {
        assertEquals(
            DownloadReconciliation.canonicalIdentity("Artist - Song.M4A"),
            DownloadReconciliation.identityKeyForPath("/storage/emulated/0/Music/UMtify/artist - song.m4a"),
        )
    }

    @Test
    fun `unreadable records are kept, never pruned or migrated`() {
        val plan = DownloadReconciliation.plan(
            groups = listOf(
                group(
                    listOf("a"), "A.m4a", Location.CANONICAL,
                    presence = Presence.UNREADABLE,
                ),
                group(
                    listOf("b"), "B.m4a", Location.OTHER_CONTENT,
                    presence = Presence.UNREADABLE,
                ),
                group(listOf("c"), "C.m4a", Location.CANONICAL, exists = false),
            ),
            canonicalFiles = listOf(canonical("A.m4a")),
        )
        // Only the positively-gone record prunes; unreadable ones are
        // held for permission, claim their identity (no duplicate
        // adoption of A), and do not count as playable yet.
        assertEquals(listOf("c"), plan.pruneIds)
        assertEquals(2, plan.unreadable.size)
        assertTrue(plan.migrate.isEmpty())
        assertTrue(plan.adopt.isEmpty())
        assertEquals(0, plan.resultingCount)
        assertFalse(DownloadReconciliation.shouldPrune(Presence.UNREADABLE))
        assertFalse(DownloadReconciliation.shouldPrune(Presence.EXISTS))
        assertTrue(DownloadReconciliation.shouldPrune(Presence.GONE))
    }

    @Test
    fun `corrupt registry is backed up, empty or valid is not`() {
        assertTrue(
            DownloadReconciliation.shouldBackupCorruptRegistry(
                "{broken", decodeSucceeded = false,
            ),
        )
        assertFalse(
            DownloadReconciliation.shouldBackupCorruptRegistry(
                "{}", decodeSucceeded = false,
            ),
        )
        assertFalse(
            DownloadReconciliation.shouldBackupCorruptRegistry(
                null, decodeSucceeded = false,
            ),
        )
        assertFalse(
            DownloadReconciliation.shouldBackupCorruptRegistry(
                "{broken", decodeSucceeded = true,
            ),
        )
    }

    @Test
    fun `adoption into an empty registry is a recovery notice`() {
        assertEquals(12, DownloadReconciliation.recoveryAdoptedCount(true, 12))
        assertEquals(0, DownloadReconciliation.recoveryAdoptedCount(false, 12))
        assertEquals(0, DownloadReconciliation.recoveryAdoptedCount(true, 0))
    }
}
