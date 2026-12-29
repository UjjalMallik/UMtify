package com.music.bitchord

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.dedupeSongsForClone
import com.music.bitchord.data.model.isGeneratedPlaylistId
import com.music.bitchord.data.model.snapshotLocalPlaylistId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistCloneHelpersTest {

    private fun song(id: String) = Song(
        videoId = id,
        title = "Title $id",
        artist = "Artist",
        thumbnailUrl = null,
    )

    @Test
    fun `generated playlist ids are recognised`() {
        assertTrue(isGeneratedPlaylistId("VLRDTMAK5uy_example"))
        assertTrue(isGeneratedPlaylistId("RDCLAK5uy_example"))
        assertTrue(isGeneratedPlaylistId("VLLM"))
        assertTrue(isGeneratedPlaylistId("VLSE"))
        assertFalse(isGeneratedPlaylistId("VLPL1234567890"))
        assertFalse(isGeneratedPlaylistId("OLAK5uy_example"))
        assertFalse(isGeneratedPlaylistId("local:playlist:abc"))
    }

    @Test
    fun `clone dedupe keeps order and drops repeats and blanks`() {
        val songs = listOf(song("a"), song("b"), song("a"), song(""), song("c"), song("b"))
        assertEquals(listOf("a", "b", "c"), dedupeSongsForClone(songs).map { it.videoId })
    }

    @Test
    fun `snapshot id is deterministic and sanitised`() {
        assertEquals(
            "snapshot_VLRDTMAK5uy_example",
            snapshotLocalPlaylistId("VLRDTMAK5uy_example"),
        )
        assertEquals(
            snapshotLocalPlaylistId("VLSE:2026/recap"),
            snapshotLocalPlaylistId("VLSE:2026/recap"),
        )
        assertEquals("snapshot_VLSE_2026_recap", snapshotLocalPlaylistId("VLSE:2026/recap"))
    }
}
