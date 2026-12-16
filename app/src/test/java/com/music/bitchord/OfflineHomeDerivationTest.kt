package com.music.bitchord

import com.music.bitchord.data.LocalGroup
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.OfflineHomeDerivation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHomeDerivationTest {

    private fun song(
        videoId: String,
        title: String = videoId,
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

    @Test
    fun `allSongs dedupes by file identity, keeping duplicate catalogue ids as separate files`() {
        val download = song("patola", localUri = "content://media/external/audio/media/1")
        val sameFileScanned = song("patola", localUri = "content://media/external/audio/media/1")
        val secondCopy = song("patola", localPath = "/storage/emulated/0/Music/Patola (1).opus")
        val cachedOnly = song("elo-elo")
        val localOnly = song(
            "content://media/external/audio/media/9",
            localUri = "content://media/external/audio/media/9",
        )

        val all = OfflineHomeDerivation.allSongs(
            downloads = listOf(download),
            cached = listOf(cachedOnly, sameFileScanned),
            local = listOf(secondCopy, localOnly),
        )

        // The scanned copy of the download collapses; the second physical
        // copy of the same catalogue track stays.
        assertEquals(listOf(download, cachedOnly, secondCopy, localOnly), all)
    }

    @Test
    fun `albums merge downloaded and local releases once`() {
        fun group(id: String, title: String) = LocalGroup(
            browseId = id,
            title = title,
            subtitle = "Artist",
            thumbnailUrl = null,
            type = BrowseType.ALBUM,
            songs = emptyList(),
        )
        val albums = OfflineHomeDerivation.albums(
            downloadedAlbums = listOf(group("local:group:album:downloads:X", "X")),
            localAlbums = listOf(
                group("local:group:album:downloads:X", "X"),
                group("local:group:album:all:Y", "Y"),
            ),
        )
        assertEquals(listOf("X", "Y"), albums.map { it.title })
    }

    @Test
    fun `folders derive from localPath parent and SAF folderUri`() {
        val umtify1 = song("a", localPath = "/storage/emulated/0/Music/UMtify/Elo Elo.opus")
        val umtify2 = song("b", localPath = "/storage/emulated/0/Music/UMtify/Patola.opus")
        val saf = song(
            "c",
            folderUri = "content://com.android.externalstorage.documents/tree/primary%3ADownloads%2FSongs",
        )
        val noFolder = song("d")

        val folders = OfflineHomeDerivation.folders(listOf(umtify1, saf, umtify2, noFolder))

        assertEquals(2, folders.size)
        val byName = folders.associateBy { it.name }
        assertEquals(2, byName.getValue("UMtify").songCount)
        assertEquals("/storage/emulated/0/Music/UMtify", byName.getValue("UMtify").path)
        assertEquals(1, byName.getValue("Songs").songCount)
        assertEquals(listOf(umtify1, umtify2), byName.getValue("UMtify").coverSongs)
    }

    @Test
    fun `likedOffline intersects by videoId and uses the offline copy`() {
        val offlineCopy = song(
            "patola",
            localUri = "content://media/external/audio/media/1",
            thumbnailUrl = "local_art://patola",
        )
        val liked = listOf(
            song("patola", thumbnailUrl = "https://example.test/patola.jpg"),
            song("not-on-device"),
            song("patola"),
        )
        val result = OfflineHomeDerivation.likedOffline(liked, listOf(offlineCopy))
        assertEquals(listOf(offlineCopy), result)
    }

    @Test
    fun `empty inputs derive empty hub sections`() {
        assertTrue(OfflineHomeDerivation.allSongs(emptyList(), emptyList(), emptyList()).isEmpty())
        assertTrue(OfflineHomeDerivation.albums(emptyList(), emptyList()).isEmpty())
        assertTrue(OfflineHomeDerivation.folders(emptyList()).isEmpty())
        assertTrue(OfflineHomeDerivation.likedOffline(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `filterSongs searches title artist and album, blank keeps all`() {
        val songs = listOf(
            song("1", title = "Elo Elo", artist = "Someone"),
            song("2", title = "Patola", artist = "Guru Randhawa"),
        )
        assertEquals(songs, OfflineHomeDerivation.filterSongs(songs, "  "))
        assertEquals(listOf(songs[1]), OfflineHomeDerivation.filterSongs(songs, "randhawa"))
        assertEquals(listOf(songs[0]), OfflineHomeDerivation.filterSongs(songs, "elo"))
        assertTrue(OfflineHomeDerivation.filterSongs(songs, "zzz").isEmpty())
    }
}
