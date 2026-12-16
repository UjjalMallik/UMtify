package com.music.bitchord

import com.music.bitchord.data.OfflineStarLogic
import com.music.bitchord.data.isOfflineStarEligible
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineStarTest {

    private fun song(
        videoId: String,
        title: String = "Patola",
        artist: String = "Artist",
        localUri: String? = null,
        localPath: String? = null,
        folderUri: String? = null,
        thumbnailUrl: String? = null,
    ) = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        localUri = localUri,
        localPath = localPath,
        folderUri = folderUri,
    )

    private val download = song(
        "abcdefghijk",
        localUri = "content://media/external/audio/media/1",
        thumbnailUrl = "https://example.com/patola.jpg",
    )
    private val local = song(
        "content://media/external/audio/media/9",
        title = "Local Song",
        localUri = "content://media/external/audio/media/9",
        localPath = "/storage/emulated/0/Music/Local Song.mp3",
    )

    @Test
    fun `star shows for downloads and local music only`() {
        // Downloads: catalogue id backed by a permanent file.
        assertTrue(download.isOfflineStarEligible())
        assertTrue(
            song("abcdefghijk", localUri = "file:///storage/emulated/0/Music/UMtify/Patola.opus")
                .isOfflineStarEligible(),
        )
        // A catalogue row for a downloaded track carries the download URI
        // injected by the queue builder, so it can star/un-star too.
        assertTrue(
            song("abcdefghijk", localUri = "content://media/external/audio/media/1")
                .isOfflineStarEligible(),
        )
        // Local Music: MediaStore and SAF/custom-folder rows.
        assertTrue(local.isOfflineStarEligible())
        assertTrue(
            song(
                "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2FSong.mp3",
                localUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2FSong.mp3",
                folderUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            ).isOfflineStarEligible(),
        )
        assertTrue(song("local", localPath = "/storage/emulated/0/Music/Song.mp3")
            .isOfflineStarEligible())

        // Cached songs and online streams have no permanent file.
        assertFalse(song("abcdefghijk").isOfflineStarEligible())
        assertFalse(
            song("abcdefghijk").copy(downloadFormat = "YouTube · 3.2 MB")
                .isOfflineStarEligible(),
        )
        // A remote (WebDAV/SMB) stream URL is not an on-device file.
        assertFalse(
            song("abcdefghijk", localUri = "https://dav.example.com/music/Patola.mp3")
                .isOfflineStarEligible(),
        )
        assertFalse(song("abcdefghijk", localUri = "  ").isOfflineStarEligible())
    }

    @Test
    fun `toggling stars, persists through encode, and un-stars`() {
        val starred = OfflineStarLogic.toggle(emptyList(), download, now = 100L)
        assertEquals(1, starred.size)
        assertTrue(OfflineStarLogic.isStarred(starred, download))

        // Persistence round trip keeps the file identity.
        val restored = OfflineStarLogic.decode(OfflineStarLogic.encode(starred))
        assertEquals(starred, restored)
        assertEquals(download.localUri, restored.single().localUri)
        assertEquals(100L, restored.single().starredAt)

        // Toggling the same track again removes it.
        val unstarred = OfflineStarLogic.toggle(restored, download, now = 200L)
        assertTrue(unstarred.isEmpty())
        assertFalse(OfflineStarLogic.isStarred(unstarred, download))

        // Blank/corrupt storage reads as no stars, never a crash.
        assertTrue(OfflineStarLogic.decode(null).isEmpty())
        assertTrue(OfflineStarLogic.decode("").isEmpty())
        assertTrue(OfflineStarLogic.decode("{not json").isEmpty())
    }

    @Test
    fun `cached and online tracks cannot be starred`() {
        val cached = song("abcdefghijk")
        assertTrue(OfflineStarLogic.toggle(emptyList(), cached, now = 1L).isEmpty())
        val remote = song("abcdefghijk", localUri = "https://dav.example.com/Patola.mp3")
        assertTrue(OfflineStarLogic.toggle(emptyList(), remote, now = 1L).isEmpty())
    }

    @Test
    fun `playlist resolves downloads and local files, never the cache`() {
        val records = OfflineStarLogic.toggle(
            OfflineStarLogic.toggle(emptyList(), download, now = 100L),
            local,
            now = 200L,
        )
        // The cached copy of the download must not stand in for the file,
        // and newest-starred comes first.
        val resolved = OfflineStarLogic.resolve(
            records = records,
            downloads = listOf(download),
            local = listOf(local),
        )
        assertEquals(listOf(local, download), resolved)

        // File deleted: the record is retained but nothing is shown, even
        // though a cached copy of the same catalogue track exists.
        val afterDelete = OfflineStarLogic.resolve(
            records = records,
            downloads = emptyList(),
            local = listOf(local),
        )
        assertEquals(listOf(local), afterDelete)
        assertEquals(2, records.size)

        // Re-downloaded under a new URI: the catalogue id revives the star.
        val redownloaded = download.copy(
            localUri = "content://media/external/audio/media/77",
        )
        val revived = OfflineStarLogic.resolve(
            records = records,
            downloads = listOf(redownloaded),
            local = emptyList(),
        )
        assertEquals(listOf(redownloaded), revived)
        assertTrue(OfflineStarLogic.isStarred(records, redownloaded))

        // But the cached copy alone never matches a star.
        val cachedCopy = song("abcdefghijk")
        assertFalse(OfflineStarLogic.isStarred(records, cachedCopy))
    }

    @Test
    fun `un-starring still works after the file is gone`() {
        val records = OfflineStarLogic.toggle(emptyList(), download, now = 100L)
        val gone = download.copy(localUri = null)
        // The player would not show the star for the stream, but removing
        // the record by catalogue identity must always be possible.
        val after = OfflineStarLogic.toggle(records, gone, now = 200L)
        assertTrue(after.isEmpty())
    }
}
