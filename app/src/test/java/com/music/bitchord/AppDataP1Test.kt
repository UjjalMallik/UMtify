package com.music.bitchord

import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.Backup
import com.music.bitchord.data.stats.StoredBucket
import com.music.bitchord.download.DownloadReconciliation
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.Downloader
import com.music.bitchord.download.Downloads
import com.music.bitchord.download.SavedSongMetadata
import com.music.bitchord.playback.BoundedContextPersistence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * APP-DATA P1 regressions: offline flap, downloads identity/dedupe,
 * resume splice, local partial scan, queue persistence, backup bounds.
 */
class AppDataP1Test {

    // ---- Offline: validation flap is not a manual toggle ----

    @Test
    fun `network loss never moves the manual offline switch`() {
        val manual = AppSettings.isManualOfflineMode.value
        val merged = AppSettings.offlineModeEnabled.value
        try {
            AppSettings.isManualOfflineMode.value = false
            AppSettings.offlineModeEnabled.value = false
            // The flap that used to prune the online queue.
            AppSettings.applyAutoNetworkOfflineState(hasInternet = false)
            AppSettings.applyAutoNetworkOfflineState(hasInternet = false)
            assertFalse(AppSettings.offlineModeEnabled.value)
            assertFalse(AppSettings.isManualOfflineMode.value)
            // Manual on stays on through any network verdict.
            AppSettings.isManualOfflineMode.value = true
            AppSettings.offlineModeEnabled.value = true
            AppSettings.applyAutoNetworkOfflineState(hasInternet = false)
            assertTrue(AppSettings.offlineModeEnabled.value)
            assertTrue(AppSettings.offlineAfterNetworkChange(manual = true, hasInternet = true))
            assertFalse(AppSettings.offlineAfterNetworkChange(manual = false, hasInternet = false))
        } finally {
            AppSettings.isManualOfflineMode.value = manual
            AppSettings.offlineModeEnabled.value = merged
        }
    }

    // ---- Downloads: dedupe keeps aliases and distinct files ----

    private fun meta(id: String, uri: String) = SavedSongMetadata(
        videoId = id, title = "Song", artist = "Artist", uri = uri,
    )

    @Test
    fun `dedupe keeps alias ids and same-name distinct files`() {
        val raw = mapOf(
            "video" to meta("video", "content://media/1"),
            "catalogue" to meta("catalogue", "content://media/1"),
            "other" to meta("other", "content://media/2"),
            "blank" to meta("blank", ""),
        )
        val cleaned = Downloads.deduplicateMetadataEntries(raw)
        assertEquals(setOf("video", "catalogue", "other"), cleaned.keys)
    }

    @Test
    fun `filename identity separates same name by size`() {
        val base = DownloadReconciliation.canonicalIdentity("Artist - Song.flac")
        assertNotEquals(
            DownloadReconciliation.identityWithSize(base, 1_000L),
            DownloadReconciliation.identityWithSize(base, 2_000L),
        )
        // Same file via file and content routes: same size, one identity.
        assertEquals(
            DownloadReconciliation.identityWithSize(base, 1_000L),
            DownloadReconciliation.identityWithSize(base, 1_000L),
        )
        assertEquals(base, DownloadReconciliation.identityWithSize(base, null))
        assertEquals(base, DownloadReconciliation.identityWithSize(base, 0L))
    }

    @Test
    fun `disambiguated filename is stable per track and distinct across tracks`() {
        val plain = "Artist - Song.flac"
        val a = DownloadStore.disambiguatedFileName(plain, "track-a")
        assertEquals(a, DownloadStore.disambiguatedFileName(plain, "track-a"))
        assertNotEquals(a, DownloadStore.disambiguatedFileName(plain, "track-b"))
        assertTrue(a.startsWith("Artist - Song ["))
        assertTrue(a.endsWith("].flac"))
    }

    @Test
    fun `adoption refuses another track file and duration mismatch`() {
        // Recorded under a different id: not ours, whatever the name says.
        assertFalse(
            Downloads.adoptionDecision(
                recordedIds = setOf("other"),
                trackIds = setOf("mine"),
                expectedDurationMs = 200_000L,
                fileDurationMs = 200_000L,
            ),
        )
        // Alias id recorded: ours.
        assertTrue(
            Downloads.adoptionDecision(
                recordedIds = setOf("video", "catalogue"),
                trackIds = setOf("catalogue"),
                expectedDurationMs = null,
                fileDurationMs = null,
            ),
        )
        // Unrecorded but a different recording of the same title.
        assertFalse(
            Downloads.adoptionDecision(
                recordedIds = emptySet(),
                trackIds = setOf("mine"),
                expectedDurationMs = 200_000L,
                fileDurationMs = 320_000L,
            ),
        )
        // Unrecorded, duration agrees within tolerance: recovery adopt.
        assertTrue(
            Downloads.adoptionDecision(
                recordedIds = emptySet(),
                trackIds = setOf("mine"),
                expectedDurationMs = 200_000L,
                fileDurationMs = 201_500L,
            ),
        )
    }

    // ---- Resume splice ----

    @Test
    fun `resume append refuses a different rendition`() {
        assertTrue(
            Downloader.resumeAppendAllowed(
                storedTotal = 1_000L, storedEtag = "abc", storedExtension = "flac",
                responseTotal = 1_000L, responseEtag = "abc", extension = "flac",
            ),
        )
        // Re-resolved to another source/quality: total moved.
        assertFalse(
            Downloader.resumeAppendAllowed(
                storedTotal = 1_000L, storedEtag = null, storedExtension = "flac",
                responseTotal = 2_000L, responseEtag = null, extension = "flac",
            ),
        )
        // Same total, different entity.
        assertFalse(
            Downloader.resumeAppendAllowed(
                storedTotal = 1_000L, storedEtag = "abc", storedExtension = "flac",
                responseTotal = 1_000L, responseEtag = "xyz", extension = "flac",
            ),
        )
        // Extension changed under the part.
        assertFalse(
            Downloader.resumeAppendAllowed(
                storedTotal = null, storedEtag = null, storedExtension = "flac",
                responseTotal = null, responseEtag = null, extension = "m4a",
            ),
        )
        // No stored identity (older part): offset evidence only.
        assertTrue(
            Downloader.resumeAppendAllowed(
                storedTotal = null, storedEtag = null, storedExtension = null,
                responseTotal = 2_000L, responseEtag = "xyz", extension = "flac",
            ),
        )
    }

    // ---- Local partial scan ----

    @Test
    fun `any failed needed leg makes the scan partial`() {
        assertFalse(
            LocalMediaRepository.scanIsPartial(
                mediaStoreLegNeeded = true, mediaStoreLegFailed = false,
                hasPermission = true, failedSafFolders = 0, failedSelectedSongs = 0,
            ),
        )
        // MediaStore query failed: partial even with permission.
        assertTrue(
            LocalMediaRepository.scanIsPartial(
                mediaStoreLegNeeded = true, mediaStoreLegFailed = true,
                hasPermission = true, failedSafFolders = 0, failedSelectedSongs = 0,
            ),
        )
        // Plain-path folders need the leg; no permission is partial
        // even when scanAll is off (leg needed, not scanAll).
        assertTrue(
            LocalMediaRepository.scanIsPartial(
                mediaStoreLegNeeded = true, mediaStoreLegFailed = false,
                hasPermission = false, failedSafFolders = 0, failedSelectedSongs = 0,
            ),
        )
        // SAF-only scan needs no media permission.
        assertFalse(
            LocalMediaRepository.scanIsPartial(
                mediaStoreLegNeeded = false, mediaStoreLegFailed = false,
                hasPermission = false, failedSafFolders = 0, failedSelectedSongs = 0,
            ),
        )
        assertTrue(
            LocalMediaRepository.scanIsPartial(
                mediaStoreLegNeeded = false, mediaStoreLegFailed = false,
                hasPermission = true, failedSafFolders = 1, failedSelectedSongs = 0,
            ),
        )
        assertTrue(
            LocalMediaRepository.scanIsPartial(
                mediaStoreLegNeeded = false, mediaStoreLegFailed = false,
                hasPermission = true, failedSafFolders = 0, failedSelectedSongs = 1,
            ),
        )
    }

    // ---- Queue persistence sequence ----

    @Test
    fun `only the newest queue write may land`() {
        assertTrue(BoundedContextPersistence.writeAllowed(sequence = 3L, newestSequence = 3L))
        assertFalse(BoundedContextPersistence.writeAllowed(sequence = 2L, newestSequence = 3L))
        assertFalse(BoundedContextPersistence.writeAllowed(sequence = 4L, newestSequence = 3L))
    }

    // ---- Backup bounds ----

    @Test
    fun `backup read is bounded`() {
        val ok = Backup.readBounded(ByteArrayInputStream(ByteArray(100)), maxBytes = 100)
        assertEquals(100, ok.size)
        try {
            Backup.readBounded(ByteArrayInputStream(ByteArray(101)), maxBytes = 100)
            fail("oversized backup read must fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `backup validation bounds counts and rejects foreign files`() {
        assertNull(Backup.validate(Backup.BackupFile()))
        assertTrue(
            Backup.validate(Backup.BackupFile(app = "other")) != null,
        )
        assertTrue(
            Backup.validate(Backup.BackupFile(version = 99)) != null,
        )
        val manyMonths = Backup.BackupFile(
            listening = List(121) { StoredBucket(month = "2026-01") },
        )
        assertTrue(Backup.validate(manyMonths) != null)
        val fatBucket = Backup.BackupFile(
            listening = listOf(StoredBucket(month = "2026-01", hours = List(25) { 0L })),
        )
        assertTrue(Backup.validate(fatBucket) != null)
        val manySettings = Backup.BackupFile(
            settings = (0..5_000).associate { "k$it" to Backup.PrefValue("bool", "true") },
        )
        assertTrue(Backup.validate(manySettings) != null)
    }
}
