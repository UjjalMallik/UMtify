package com.music.bitchord.data

import java.net.URLDecoder

/**
 * Pure, string-based routing for deleting a local track from device storage.
 *
 * Kept free of `android.net.Uri` so the decision table is unit-testable on
 * the JVM: which store owns the file, whether a failed direct delete should
 * escalate to the MediaStore consent dialog, and what identity a batch is
 * deduplicated by.
 */
object LocalDeleteClassifier {

    enum class Target { MEDIA_STORE, SAF, FILE, NONE }

    enum class Decision { DELETED, CONSENT, RECOVERABLE, FAILED }

    /** Which store [uriString] (a song's localUri/localPath/videoId) names. */
    fun targetFor(uriString: String?): Target {
        val value = uriString?.trim().orEmpty()
        return when {
            value.isEmpty() -> Target.NONE
            value == "content://media" ||
                value.startsWith("content://media/") -> Target.MEDIA_STORE
            value.startsWith("content://") -> Target.SAF
            value.startsWith("file://") || value.startsWith("/") -> Target.FILE
            else -> Target.NONE
        }
    }

    fun isMediaStoreUri(uriString: String?): Boolean =
        targetFor(uriString) == Target.MEDIA_STORE

    /**
     * Batch identity: the file, not the catalogue id. Two files can share a
     * videoId (a download and a local copy, duplicate rips); deduplicating
     * by videoId silently dropped one of them from the delete.
     */
    fun identityKey(videoId: String, localUri: String?, localPath: String?): String =
        localUri?.takeIf { it.isNotBlank() }
            ?: localPath?.takeIf { it.isNotBlank() }
            ?: videoId

    /**
     * What to do after a direct delete attempt.
     *
     * [hasMediaStoreRow] is true when a MediaStore row is in hand to ask
     * consent for — the row itself for a MediaStore target, or the row
     * resolved from the path for SAF/file targets. SAF uris themselves must
     * never be passed to `MediaStore.createDeleteRequest`.
     */
    fun decide(
        sdkInt: Int,
        deleteSucceeded: Boolean,
        rowStillExists: Boolean,
        hasMediaStoreRow: Boolean,
    ): Decision = when {
        deleteSucceeded || !rowStillExists -> Decision.DELETED
        sdkInt >= 30 && hasMediaStoreRow -> Decision.CONSENT
        sdkInt == 29 && hasMediaStoreRow -> Decision.RECOVERABLE
        else -> Decision.FAILED
    }

    /**
     * `RELATIVE_PATH` value for a plain path: the parent directory relative
     * to the primary storage root, with the trailing slash MediaStore
     * stores. Null for paths outside primary storage (SD card roots differ),
     * where the DATA-column match is the only reliable one.
     */
    fun relativePathFor(path: String): String? {
        val normalized = path.replace('\\', '/')
        val root = "/storage/emulated/0/"
        if (!normalized.startsWith(root)) return null
        val parent = normalized.removePrefix(root).substringBeforeLast('/', "")
        return if (parent.isEmpty()) null else "$parent/"
    }

    /**
     * Best-effort plain path behind an external-storage SAF document uri,
     * e.g. `content://com.android.externalstorage.documents/document/
     * primary%3AMusic%2FSong.mp3` -> `/storage/emulated/0/Music/Song.mp3`.
     * Used only to find the MediaStore row for the consent fallback when a
     * SAF delete is refused (read-only grant). Null for other providers.
     */
    fun safDocumentPath(uriString: String?): String? {
        val value = uriString?.trim().orEmpty()
        val marker = "/document/"
        val index = value.indexOf(marker)
        if (!value.startsWith("content://com.android.externalstorage.documents") ||
            index < 0
        ) {
            return null
        }
        val documentId = runCatching {
            URLDecoder.decode(value.substring(index + marker.length), "UTF-8")
        }.getOrNull() ?: return null
        val volume = documentId.substringBefore(':', "")
        val relative = documentId.substringAfter(':', "")
        if (relative.isEmpty()) return null
        return when (volume) {
            "primary" -> "/storage/emulated/0/$relative"
            "" -> null
            else -> "/storage/$volume/$relative"
        }
    }
}
