package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.withEdit
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * [song] as the listener renamed it, or [song] itself where they changed
 * nothing.
 *
 * Display only. The returned track keeps every identity-bearing field — the
 * video id, the album and artist ids it was not asked to change, the local file
 * — so a renamed row still plays, opens and removes the track it names.
 *
 * The edits map is mapped down to this track's own entry before it is
 * collected: a row used to collect the whole map, so renaming any track
 * recomposed every row on screen. Now only the renamed track's rows hear
 * about it.
 */
@Composable
fun rememberEditedSong(song: Song): Song {
    val edits = PlayerPlatform.host.songEdits
    val edit by remember(edits, song.videoId) {
        edits.map { it[song.videoId] }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = edits.value[song.videoId])
    return remember(song, edit) { song.withEdit(edit) }
}

/**
 * [songs] wearing the listener's own titles, artists and albums.
 *
 * For a folder whose sorting, filtering and artist/album tabs are all derived
 * from the tracks themselves: mapping the list before those answers are asked
 * is what makes a renamed track sort, search and group under its new name
 * instead of the one it was downloaded with.
 *
 * Only the edits that name a track in [songs] are collected, so renaming a
 * track in another folder does not re-map (and re-sort) this one.
 */
@Composable
fun rememberEditedSongs(songs: List<Song>): List<Song> {
    val edits = PlayerPlatform.host.songEdits
    val relevant by remember(edits, IdentityKey(songs)) {
        val ids = songs.mapTo(HashSet(songs.size)) { it.videoId }
        edits
            .map { all -> if (all.isEmpty()) all else all.filterKeys { it in ids } }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        initialValue = edits.value.let { all ->
            if (all.isEmpty()) {
                all
            } else {
                val ids = songs.mapTo(HashSet(songs.size)) { it.videoId }
                all.filterKeys { it in ids }
            }
        },
    )
    return remember(IdentityKey(songs), relevant) {
        if (relevant.isEmpty()) songs else songs.map { it.withEdit(relevant[it.videoId]) }
    }
}

/**
 * A remember key that compares by identity, so remembering on a track list
 * does not walk it by equals on every recomposition. Callers replace the
 * list wholesale when its contents change.
 */
private class IdentityKey(private val ref: Any?) {
    override fun equals(other: Any?): Boolean =
        other is IdentityKey && ref === other.ref

    override fun hashCode(): Int = System.identityHashCode(ref)
}
