package com.music.bitchord

import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.LocalMediaRepository.DeviceFolder
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.smart.RecommendationEngine
import com.music.bitchord.playback.smart.RecommendationEngine.TimeSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item 6 (online-only personalized Time-of-Day mixes) and item 7 (Local
 * Music Manager folder identity / scan-mode / exclusion semantics),
 * exercised through the pure seams both features are built on.
 */
class TimeOfDayAndLocalManagerTest {

    private fun online(id: String, title: String, artist: String) = Song(
        videoId = id,
        title = title,
        artist = artist,
        thumbnailUrl = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
    )

    // ── Item 6: online-only test ─────────────────────────────────────

    @Test
    fun onlineStreamingSongTable() {
        val good = online("dQw4w9WgXcQ", "Song", "Artist")
        assertTrue(RecommendationEngine.isOnlineStreamingSong(good))
        // Missing cover is fine: hqdefault is derived from the id.
        assertTrue(
            RecommendationEngine.isOnlineStreamingSong(good.copy(thumbnailUrl = null)),
        )
        // Downloaded copy of a catalogue track: file identity disqualifies.
        assertFalse(
            RecommendationEngine.isOnlineStreamingSong(
                good.copy(localUri = "content://media/external/audio/media/42"),
            ),
        )
        assertFalse(
            RecommendationEngine.isOnlineStreamingSong(
                good.copy(localPath = "/storage/emulated/0/Music/Song.mp3"),
            ),
        )
        assertFalse(
            RecommendationEngine.isOnlineStreamingSong(
                good.copy(folderUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic"),
            ),
        )
        // Local Music rows and non-catalogue ids.
        assertFalse(
            RecommendationEngine.isOnlineStreamingSong(
                good.copy(videoId = "content://media/external/audio/media/42"),
            ),
        )
        assertFalse(
            RecommendationEngine.isOnlineStreamingSong(good.copy(videoId = "local:42")),
        )
        assertFalse(
            RecommendationEngine.isOnlineStreamingSong(good.copy(videoId = "short")),
        )
        // Local artwork never rides an online row.
        for (art in listOf(
            "local_art://content://media/external/audio/media/42",
            "file:///storage/emulated/0/Music/cover.jpg",
            "content://media/external/audio/albumart/7",
            "/storage/emulated/0/Music/cover.jpg",
        )) {
            assertFalse(art, RecommendationEngine.isOnlineStreamingSong(good.copy(thumbnailUrl = art)))
        }
    }

    @Test
    fun slotMoodMappingAndGuardrails() {
        assertTrue("upbeat" in RecommendationEngine.timeSlotMoodKeywords(TimeSlot.MORNING))
        assertTrue(
            RecommendationEngine.timeSlotMoodKeywords(TimeSlot.MORNING)
                .any { "feel-good" in it || "energizing" in it },
        )
        assertTrue(
            RecommendationEngine.timeSlotMoodKeywords(TimeSlot.AFTERNOON)
                .any { it == "focus" || it == "flow" },
        )
        assertTrue("romantic" in RecommendationEngine.timeSlotMoodKeywords(TimeSlot.EVENING))
        assertTrue(
            RecommendationEngine.timeSlotMoodKeywords(TimeSlot.EVENING)
                .any { "chill" in it },
        )
        assertTrue(
            RecommendationEngine.timeSlotMoodKeywords(TimeSlot.LATE_NIGHT)
                .any { "late night" in it || it == "sleep" },
        )
        // Guardrails: no sleep music in the morning, no club at night.
        val sleep = online("aaaaaaaaaa1", "Deep Sleep Lullaby", "Artist")
        assertFalse(RecommendationEngine.matchesSlotGuardrails(sleep, TimeSlot.MORNING))
        assertTrue(RecommendationEngine.matchesSlotGuardrails(sleep, TimeSlot.LATE_NIGHT))
        val club = online("aaaaaaaaaa2", "Club Party Anthem", "Artist")
        assertFalse(RecommendationEngine.matchesSlotGuardrails(club, TimeSlot.LATE_NIGHT))
        assertFalse(RecommendationEngine.matchesSlotGuardrails(club, TimeSlot.EVENING))
    }

    @Test
    fun timeOfDaySelectionIsZeroLocalAndDiversified() {
        val local = Song(
            videoId = "content://media/external/audio/media/9",
            title = "Aamar Gaan",
            artist = "Local Artist",
            thumbnailUrl = "local_art://content://media/external/audio/media/9",
            localUri = "content://media/external/audio/media/9",
            localPath = "/storage/emulated/0/Music/Aamar Gaan.mp3",
            folderUri = "/storage/emulated/0/Music",
        )
        val downloaded = online("bbbbbbbbbb1", "Downloaded Song", "Artist B")
            .copy(localUri = "content://media/external/audio/media/10")
        val candidates = listOf(
            local,
            downloaded,
            online("cccccccccc1", "One", "Same Artist"),
            online("cccccccccc2", "Two", "Same Artist"),
            online("cccccccccc3", "Three", "Same Artist"),
            online("cccccccccc4", "One", "Same Artist"), // signature duplicate
            online("dddddddddd1", "Four", "Other Artist"),
            online("eeeeeeeeee1", "Disliked", "Third Artist"),
        )
        val selected = RecommendationEngine.selectTimeOfDayCandidates(
            ranked = candidates,
            slot = TimeSlot.EVENING,
            dislikedIds = setOf("eeeeeeeeee1"),
        )
        assertTrue(selected.all { RecommendationEngine.isOnlineStreamingSong(it) })
        assertEquals(
            listOf("cccccccccc1", "cccccccccc2", "dddddddddd1"),
            selected.map { it.videoId }.sorted(),
        )
        assertTrue(selected.count { it.artist == "Same Artist" } <= 2)
    }

    @Test
    fun inSlotPlaysBoostResolvedOnlineRows() {
        val ranked = listOf(
            online("aaaaaaaaaa1", "Ranked First", "Artist A"),
            online("aaaaaaaaaa2", "Played Every Evening", "Artist B"),
        )
        val selected = RecommendationEngine.selectTimeOfDayCandidates(
            ranked = ranked,
            slot = TimeSlot.EVENING,
            inSlotPlayCounts = mapOf("aaaaaaaaaa2" to 5),
        )
        assertEquals("aaaaaaaaaa2", selected.first().videoId)
    }

    @Test
    fun dedupeDropsLocalTimeOfDayRowsButKeepsRecents() {
        fun item(id: String, local: Boolean = false) = ShelfItem(
            title = "Song $id",
            subtitle = "Artist $id",
            thumbnailUrl = if (local) "local_art://$id" else null,
            videoId = id,
            browseId = null,
            localUri = if (local) id else null,
        )
        val onlineIds = listOf("aaaaaaaaaa1", "aaaaaaaaaa2", "aaaaaaaaaa3")
        val shelves = listOf(
            HomeShelf(
                "Evening Chill",
                onlineIds.map { item(it) } +
                    item("content://media/external/audio/media/9", local = true),
                "",
            ),
            HomeShelf("Recents", onlineIds.map { item(it) }, ""),
        )
        val out = RecommendationEngine.deduplicateAndFilterHomeShelves(shelves)
        val mix = out.first { it.title == "Evening Chill" }
        assertEquals(onlineIds, mix.items.map { it.videoId })
        // History never loses rows to the mix ordered before it.
        assertEquals(3, out.first { it.title == "Recents" }.items.size)
    }

    // ── Item 7: folder identity ──────────────────────────────────────

    @Test
    fun folderIdentityUnifiesSafAndPlainPaths() {
        val saf = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FBangla"
        val safDocument =
            "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2FBangla"
        val plain = "/storage/emulated/0/Music/Bangla/"
        assertEquals(
            LocalMediaRepository.folderIdentityKey(plain),
            LocalMediaRepository.folderIdentityKey(saf),
        )
        assertEquals(
            LocalMediaRepository.folderIdentityKey(plain),
            LocalMediaRepository.folderIdentityKey(safDocument),
        )
        // Same display name, different place: different folders.
        assertFalse(
            LocalMediaRepository.folderIdentityKey("/storage/emulated/0/Music") ==
                LocalMediaRepository.folderIdentityKey("/storage/emulated/0/Download/Music"),
        )
    }

    @Test
    fun removedByNameNeverBlocksSameNamedFolderElsewhere() {
        val removed = setOf("music") // legacy name-only record
        assertFalse(
            LocalMediaRepository.isFolderBlocked(
                "/storage/emulated/0/Download/Music", emptySet(), removed,
            ),
        )
        // Identity record blocks exactly its folder, in either spelling.
        val removedByIdentity = setOf("/storage/emulated/0/Music")
        assertTrue(
            LocalMediaRepository.isFolderBlocked(
                "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                emptySet(),
                removedByIdentity,
            ),
        )
        assertFalse(
            LocalMediaRepository.isFolderBlocked(
                "/storage/emulated/0/Download/Music", emptySet(), removedByIdentity,
            ),
        )
        // Delete → re-add: clearing identity + legacy name records (what
        // addLocalMusicCustomFolder does) restores visibility.
        val afterReAdd = (removed + removedByIdentity).filterNot { entry ->
            LocalMediaRepository.folderEntryMatches(entry, "/storage/emulated/0/Music") ||
                LocalMediaRepository.isNameOnlyFolderEntry(entry)
        }.toSet()
        assertFalse(
            LocalMediaRepository.isFolderBlocked(
                "/storage/emulated/0/Music", emptySet(), afterReAdd,
            ),
        )
    }

    @Test
    fun dedupeFoldersByIdentityNotName() {
        val folders = listOf(
            DeviceFolder("Music", "/storage/emulated/0/Music", 10, isCustom = false),
            DeviceFolder("Music", "/storage/emulated/0/Download/Music", 4, isCustom = false),
            DeviceFolder(
                "Music",
                "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                0,
                isCustom = true,
            ),
        )
        val deduped = LocalMediaRepository.dedupeDeviceFolders(folders)
        assertEquals(2, deduped.size)
        // The custom (grant-carrying) row wins its identity.
        assertTrue(deduped.any { it.isCustom && it.path.startsWith("content://") })
        assertEquals(setOf(10, 4), deduped.map { it.songCount }.toSet())
    }

    @Test
    fun parentChildFoldersDoNotDoubleCount() {
        val folders = listOf(
            DeviceFolder("Music", "/storage/emulated/0/Music", 0, isCustom = true),
            DeviceFolder("Bangla", "/storage/emulated/0/Music/Bangla", 0, isCustom = false),
            DeviceFolder("Music", "/storage/emulated/0/Download/Music", 0, isCustom = false),
        )
        fun localSong(path: String) = Song(
            videoId = path,
            title = path.substringAfterLast('/'),
            artist = "Artist",
            thumbnailUrl = null,
            localUri = path,
            localPath = path,
            folderUri = path.substringBeforeLast('/'),
        )
        val songs = listOf(
            localSong("/storage/emulated/0/Music/root.mp3"),
            localSong("/storage/emulated/0/Music/Bangla/one.mp3"),
            localSong("/storage/emulated/0/Music/Bangla/two.mp3"),
            localSong("/storage/emulated/0/Download/Music/other.mp3"),
        )
        val counts = LocalMediaRepository.assignFolderSongCounts(folders, songs)
        assertEquals(1, counts[LocalMediaRepository.folderIdentityKey("/storage/emulated/0/Music")])
        assertEquals(
            2,
            counts[LocalMediaRepository.folderIdentityKey("/storage/emulated/0/Music/Bangla")],
        )
        assertEquals(
            1,
            counts[LocalMediaRepository.folderIdentityKey("/storage/emulated/0/Download/Music")],
        )
        assertEquals(songs.size, counts.values.sum())
    }

    @Test
    fun scanAllOffKeepsCustomAndSelectedOnly() {
        fun localSong(path: String) = Song(
            videoId = path,
            title = path.substringAfterLast('/'),
            artist = "Artist",
            thumbnailUrl = null,
            localUri = path,
            localPath = path,
            folderUri = path.substringBeforeLast('/'),
        )
        val custom = localSong("/storage/emulated/0/MyMusic/a.mp3")
        val device = localSong("/storage/emulated/0/Music/b.mp3")
        val selected = localSong("/storage/emulated/0/Download/c.mp3")
        val all = listOf(custom, device, selected)
        val customFolders = setOf(
            "content://com.android.externalstorage.documents/tree/primary%3AMyMusic",
        )
        assertEquals(
            listOf(custom, selected),
            LocalMediaRepository.filterSongsForScanMode(
                all,
                scanAll = false,
                customFolders = customFolders,
                selectedSongs = setOf(selected.localPath!!),
            ),
        )
        // OFF with nothing chosen is empty, however the list was built.
        assertTrue(
            LocalMediaRepository.filterSongsForScanMode(
                all, scanAll = false, customFolders = emptySet(), selectedSongs = emptySet(),
            ).isEmpty(),
        )
        assertEquals(
            all,
            LocalMediaRepository.filterSongsForScanMode(
                all, scanAll = true, customFolders = emptySet(), selectedSongs = emptySet(),
            ),
        )
    }

    @Test
    fun excludedSongsSurviveRefreshPrune() {
        val excluded = setOf(
            "/storage/emulated/0/Music/excluded.mp3",
            "content://media/external/audio/media/9",
            "/storage/emulated/0/Music/gone.mp3",
        )
        // Discovered includes the excluded track (both its identities);
        // only the truly undiscovered entry is pruned.
        val discoveredKeys = setOf(
            "/storage/emulated/0/Music/excluded.mp3",
            "content://media/external/audio/media/9",
            "/storage/emulated/0/Music/kept.mp3",
        )
        assertEquals(
            excluded - "/storage/emulated/0/Music/gone.mp3",
            LocalMediaRepository.retainExcludedSongs(excluded, discoveredKeys),
        )
    }

    @Test
    fun safEligibilityParityWithMediaStore() {
        assertTrue(LocalMediaRepository.isEligibleSafAudioFile("Song.mp3", "audio/mpeg"))
        assertTrue(LocalMediaRepository.isEligibleSafAudioFile("Song.flac", null))
        assertTrue(LocalMediaRepository.isEligibleSafAudioFile("Song.m4a", "audio/mp4"))
        // Audio-only MP4 needs the provider to say audio.
        assertTrue(LocalMediaRepository.isEligibleSafAudioFile("Song.mp4", "audio/mp4"))
        assertFalse(LocalMediaRepository.isEligibleSafAudioFile("Movie.mp4", "video/mp4"))
        assertFalse(LocalMediaRepository.isEligibleSafAudioFile("Movie.mp4", null))
        assertFalse(LocalMediaRepository.isEligibleSafAudioFile("Voice.wav", "audio/x-wav"))
        assertFalse(LocalMediaRepository.isEligibleSafAudioFile("Note.txt", "text/plain"))
    }

    @Test
    fun folderContainmentRespectsSegmentBoundaries() {
        assertTrue(
            LocalMediaRepository.isInSelectedFolder(
                "/storage/emulated/0/Music/Bangla/song.mp3",
                "/storage/emulated/0/Music",
            ),
        )
        assertFalse(
            LocalMediaRepository.isInSelectedFolder(
                "/storage/emulated/0/Music2/song.mp3",
                "/storage/emulated/0/Music",
            ),
        )
        assertTrue(
            LocalMediaRepository.isInSelectedFolder(
                "/storage/emulated/0/Music/song.mp3",
                "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            ),
        )
        assertFalse(LocalMediaRepository.isInSelectedFolder("/storage/emulated/0/Music/a.mp3", ""))
    }
}
