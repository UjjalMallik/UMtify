package com.music.bitchord.ui

import com.music.bitchord.data.LocalGroup
import com.music.bitchord.data.matchesSearch
import com.music.bitchord.data.model.Song
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The offline hub's four ways into the device, one segmented control. */
enum class OfflineSegment { ALL_SONGS, ALBUMS, DOWNLOADS, LOCAL_FOLDERS }

/** A stored segment name back to its segment; anything unknown is All Songs. */
fun parseOfflineSegment(name: String?): OfflineSegment =
    OfflineSegment.entries.firstOrNull { it.name == name } ?: OfflineSegment.ALL_SONGS

/**
 * The offline hub's selected segment, held outside the screen.
 *
 * The hub is composed inside two nested AnimatedContents, so the exited
 * branch is disposed whenever a detail page, another tab, Settings, or the
 * online feed replaces it — a segment remembered in the screen reset to
 * All Songs on every return, including after playing or deleting a track
 * from Albums/Downloads/Local Folders. Held here (owned by the view model)
 * it survives all of that; only an explicit selection changes it, so list
 * refreshes, playback, and deletions leave the listener on their tab.
 */
class OfflineSegmentState(initial: OfflineSegment = OfflineSegment.ALL_SONGS) {
    private val _segment = MutableStateFlow(initial)
    val segment: StateFlow<OfflineSegment> = _segment.asStateFlow()

    fun select(segment: OfflineSegment) {
        _segment.value = segment
    }

    /** Restores a persisted name; an unknown one falls back to All Songs. */
    fun restore(name: String?) {
        _segment.value = parseOfflineSegment(name)
    }
}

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
 * model so the dedupe/folder rules are unit-testable without Android.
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

/**
 * Which recovery affordances the offline hub shows instead of a bare
 * zero. Pure so the state machine is unit-testable: unpermitted,
 * unconfigured and grant-lost are three different facts that all used
 * to render as the same empty page.
 */
object OfflineRecoveryPolicy {

    /**
     * Permission banner: no audio permission and something it would
     * reveal is currently invisible (downloads or local empty). With
     * both already populated (own rows + SAF picks) there is nothing
     * to ask for.
     */
    fun needsAudioPermission(
        hasPermission: Boolean,
        downloadsCount: Int,
        localCount: Int,
    ): Boolean = !hasPermission && (downloadsCount == 0 || localCount == 0)

    /**
     * Local setup CTA: local is empty because nothing was ever chosen
     * (scan-all off, no custom folders, no selected songs) — a
     * settings reset or flavor switch, explained instead of a zero.
     * Permission is the banner's job, so this stays quiet without it.
     */
    fun needsLocalSetup(
        hasPermission: Boolean,
        scanAll: Boolean,
        hasCustomOrSelected: Boolean,
        localCount: Int,
    ): Boolean =
        hasPermission && !scanAll && !hasCustomOrSelected && localCount == 0

    /** SAF re-pick hint: a picked folder exists but its grant is gone. */
    fun needsSafRepick(missingGrantCount: Int): Boolean = missingGrantCount > 0
}
