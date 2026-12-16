package com.music.bitchord.ui

import com.music.bitchord.data.LocalGroup
import com.music.bitchord.data.matchesSearch
import com.music.bitchord.data.model.Song
import java.util.Locale

/** One on-device folder the offline hub can open, derived from its songs. */
data class OfflineFolder(
    /** Stable identity: the SAF folder URI, or the parent directory path. */
    val key: String,
    val name: String,
    /** Human-readable location (parent path, or the decoded folder URI). */
    val path: String,
    val songs: List<Song>,
) {
    val songCount: Int get() = songs.size
    val coverSongs: List<Song> get() = songs.take(4)
}

/**
 * Pure derivations behind the offline hub snapshot, kept out of the view
 * model so the dedupe/folder/liked rules are unit-testable without Android.
 */
object OfflineHomeDerivation {

    /**
     * A track's file identity. Two files can share a catalogue [Song.videoId]
     * (the same song downloaded twice, or a download plus its MediaStore
     * scan), so offline lists key on the file, not the catalogue row.
     */
    fun identityKey(song: Song): String =
        song.localUri?.takeIf { it.isNotBlank() }
            ?: song.localPath?.takeIf { it.isNotBlank() }
            ?: song.videoId

    /** Every offline song once: downloads first, then cached, then local. */
    fun allSongs(
        downloads: List<Song>,
        cached: List<Song>,
        local: List<Song>,
    ): List<Song> = (downloads + cached + local).distinctBy { identityKey(it) }

    /** Downloaded and local releases merged, each release once. */
    fun albums(
        downloadedAlbums: List<LocalGroup>,
        localAlbums: List<LocalGroup>,
    ): List<LocalGroup> = (downloadedAlbums + localAlbums).distinctBy { group ->
        group.browseId.takeIf { it.isNotBlank() }
            ?: "${group.title.lowercase(Locale.ROOT)}|${group.subtitle.lowercase(Locale.ROOT)}"
    }

    /**
     * Local folders from each song's [Song.folderUri] (SAF picks) or the
     * parent of its [Song.localPath] (MediaStore scans). Songs with neither
     * still appear under All Songs; they just have no folder to group into.
     */
    fun folders(local: List<Song>): List<OfflineFolder> =
        local.groupBy { song -> folderKeyOf(song) }
            .entries
            .mapNotNull { (key, songs) ->
                if (key == null) return@mapNotNull null
                OfflineFolder(
                    key = key,
                    name = folderNameOf(key),
                    path = folderPathOf(key),
                    songs = songs,
                )
            }
            .sortedBy { it.name.lowercase(Locale.ROOT) }

    /**
     * Liked songs that are actually on this device, in liked order, using
     * the offline copy (and its per-track artwork) rather than the
     * catalogue row.
     */
    fun likedOffline(liked: List<Song>, offline: List<Song>): List<Song> {
        val offlineById = HashMap<String, Song>()
        for (song in offline) {
            if (song.videoId.isNotBlank()) offlineById.putIfAbsent(song.videoId, song)
        }
        return liked
            .distinctBy { it.videoId }
            .mapNotNull { offlineById[it.videoId] }
    }

    /** In-place hub search; blank query keeps the whole list. */
    fun filterSongs(songs: List<Song>, query: String): List<Song> {
        val term = query.trim()
        if (term.isEmpty()) return songs
        return songs.filter { it.matchesSearch(term) }
    }

    private fun folderKeyOf(song: Song): String? =
        song.folderUri?.takeIf { it.isNotBlank() }
            ?: song.localPath?.takeIf { it.isNotBlank() }
                ?.substringBeforeLast('/', missingDelimiterValue = "")
                ?.takeIf { it.isNotBlank() }

    /** Decoded, displayable form of a folder key. */
    private fun folderPathOf(key: String): String {
        var decoded = key
        // SAF tree URIs percent-encode the document id ("primary%3AMusic%2F…").
        runCatching {
            decoded = java.net.URLDecoder.decode(key, "UTF-8")
        }
        return decoded
            .substringAfter("/tree/", decoded)
            .substringAfter("/document/", decoded.substringAfter("/tree/", decoded))
    }

    private fun folderNameOf(key: String): String =
        folderPathOf(key)
            .trimEnd('/')
            .substringAfterLast('/')
            .substringAfterLast(':')
            .ifBlank { folderPathOf(key) }
}
