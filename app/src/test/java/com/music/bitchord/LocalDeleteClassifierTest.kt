package com.music.bitchord

import com.music.bitchord.data.LocalDeleteClassifier
import com.music.bitchord.data.LocalDeleteClassifier.Decision
import com.music.bitchord.data.LocalDeleteClassifier.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for Local Music deletion: a MediaStore row another app
 * owns refuses the direct delete on API 30+, and that used to be reported
 * as a failure instead of queueing the system consent dialog — so most
 * Local Music deletions simply toasted "failed".
 */
class LocalDeleteClassifierTest {

    @Test
    fun `targets route by uri kind`() {
        assertEquals(
            Target.MEDIA_STORE,
            LocalDeleteClassifier.targetFor("content://media/external/audio/media/42"),
        )
        assertEquals(
            Target.SAF,
            LocalDeleteClassifier.targetFor(
                "content://com.android.externalstorage.documents/document/" +
                    "primary%3AMusic%2FSong.mp3",
            ),
        )
        assertEquals(
            Target.FILE,
            LocalDeleteClassifier.targetFor("/storage/emulated/0/Music/Song.mp3"),
        )
        assertEquals(
            Target.FILE,
            LocalDeleteClassifier.targetFor("file:///storage/emulated/0/Music/Song.mp3"),
        )
        assertEquals(Target.NONE, LocalDeleteClassifier.targetFor("dQw4w9WgXcQ"))
        assertEquals(Target.NONE, LocalDeleteClassifier.targetFor(null))
        assertEquals(Target.NONE, LocalDeleteClassifier.targetFor(""))
        assertTrue(
            LocalDeleteClassifier.isMediaStoreUri(
                "content://media/external/audio/media/42",
            ),
        )
        // A SAF uri must never be handed to createDeleteRequest.
        assertFalse(
            LocalDeleteClassifier.isMediaStoreUri(
                "content://com.android.externalstorage.documents/document/x",
            ),
        )
    }

    @Test
    fun `other-owned mediastore row queues consent on API 30 plus`() {
        // Direct delete refused (0 rows), row still there: consent, not failure.
        assertEquals(
            Decision.CONSENT,
            LocalDeleteClassifier.decide(
                sdkInt = 30,
                deleteSucceeded = false,
                rowStillExists = true,
                hasMediaStoreRow = true,
            ),
        )
        assertEquals(
            Decision.CONSENT,
            LocalDeleteClassifier.decide(
                sdkInt = 35,
                deleteSucceeded = false,
                rowStillExists = true,
                hasMediaStoreRow = true,
            ),
        )
    }

    @Test
    fun `own row deleted or already gone is done`() {
        assertEquals(
            Decision.DELETED,
            LocalDeleteClassifier.decide(35, deleteSucceeded = true, rowStillExists = false, hasMediaStoreRow = true),
        )
        // File already missing: nothing to ask consent for.
        assertEquals(
            Decision.DELETED,
            LocalDeleteClassifier.decide(35, deleteSucceeded = false, rowStillExists = false, hasMediaStoreRow = true),
        )
    }

    @Test
    fun `saf refusal falls back to mediastore consent only with a row`() {
        // SAF delete refused, MediaStore row resolved from the path: consent.
        assertEquals(
            Decision.CONSENT,
            LocalDeleteClassifier.decide(33, deleteSucceeded = false, rowStillExists = true, hasMediaStoreRow = true),
        )
        // No row to ask about: an honest failure, never a SAF-uri consent.
        assertEquals(
            Decision.FAILED,
            LocalDeleteClassifier.decide(33, deleteSucceeded = false, rowStillExists = true, hasMediaStoreRow = false),
        )
    }

    @Test
    fun `api 29 uses recoverable grant per song`() {
        assertEquals(
            Decision.RECOVERABLE,
            LocalDeleteClassifier.decide(29, deleteSucceeded = false, rowStillExists = true, hasMediaStoreRow = true),
        )
        assertEquals(
            Decision.FAILED,
            LocalDeleteClassifier.decide(28, deleteSucceeded = false, rowStillExists = true, hasMediaStoreRow = true),
        )
    }

    @Test
    fun `batch identity is the file not the catalogue id`() {
        val download = LocalDeleteClassifier.identityKey(
            "sameVideoId", "content://media/external/audio/media/1", null,
        )
        val localCopy = LocalDeleteClassifier.identityKey(
            "sameVideoId", "content://media/external/audio/media/2", null,
        )
        assertTrue(download != localCopy)
        assertEquals(
            "/storage/emulated/0/Music/Song.mp3",
            LocalDeleteClassifier.identityKey(
                "id", null, "/storage/emulated/0/Music/Song.mp3",
            ),
        )
        assertEquals("id", LocalDeleteClassifier.identityKey("id", null, null))
        assertEquals("id", LocalDeleteClassifier.identityKey("id", "", ""))
    }

    @Test
    fun `relative path is the full parent directory`() {
        assertEquals(
            "Music/Albums/Deep/Nested/",
            LocalDeleteClassifier.relativePathFor(
                "/storage/emulated/0/Music/Albums/Deep/Nested/Song.mp3",
            ),
        )
        assertEquals(
            "Music/",
            LocalDeleteClassifier.relativePathFor("/storage/emulated/0/Music/Song.mp3"),
        )
        assertNull(
            LocalDeleteClassifier.relativePathFor("/storage/1234-5678/Music/Song.mp3"),
        )
        assertNull(LocalDeleteClassifier.relativePathFor("/storage/emulated/0/Song.mp3"))
    }

    @Test
    fun `saf document uri resolves to a plain path for row lookup`() {
        assertEquals(
            "/storage/emulated/0/Music/My Songs/Elo Elo.mp3",
            LocalDeleteClassifier.safDocumentPath(
                "content://com.android.externalstorage.documents/document/" +
                    "primary%3AMusic%2FMy%20Songs%2FElo%20Elo.mp3",
            ),
        )
        assertEquals(
            "/storage/1234-5678/Music/Song.mp3",
            LocalDeleteClassifier.safDocumentPath(
                "content://com.android.externalstorage.documents/document/" +
                    "1234-5678%3AMusic%2FSong.mp3",
            ),
        )
        assertNull(
            LocalDeleteClassifier.safDocumentPath(
                "content://media/external/audio/media/42",
            ),
        )
        assertNull(LocalDeleteClassifier.safDocumentPath(null))
    }
}
