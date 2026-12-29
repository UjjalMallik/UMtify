package com.music.bitchord.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.LocalGroup
import com.music.bitchord.data.LocalGroups
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.playingRowMatcher
import com.music.bitchord.data.settings.LibraryViewType
import com.music.bitchord.data.settings.LocalMusicSort
import com.music.bitchord.download.DownloadedCollection
import com.music.bitchord.ui.components.CoverPlaceholder
import com.music.bitchord.ui.components.qualityBadge
import com.music.bitchord.ui.components.stableOccurrenceKeys
import com.music.bitchord.ui.components.ExplicitSongTitle
import com.music.bitchord.ui.components.LIBRARY_GRID_SPACING
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.ROW_DIVIDER_INSET
import com.music.bitchord.ui.components.SearchPlayingBars
import com.music.bitchord.ui.components.SongRow
import com.music.bitchord.ui.components.longPressMenuClickable
import com.music.bitchord.ui.components.rememberRemoteArtworkUrl
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.theme.ArtworkPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/**
 * What a device folder — Downloads, Local Music, the song cache, a file
 * server — adds to the release page it is drawn on. See `folder` on
 * [DetailScreen].
 *
 * A folder *is* a release page now: a cover (the placeholder, since a folder
 * has none), its name, Play and Shuffle, then its tracks — the same page an
 * album or playlist off YouTube gets, so the two can't drift apart. What a
 * folder has that an album hasn't is a choice of how to look at its tracks,
 * Songs, Artists or Albums, on a segmented control under the header. An album
 * or artist tapped there opens as a release page of its own (see
 * [LocalGroups]), which is what makes a Local Music album look like the album
 * it is.
 */
class LocalFolder(
    /**
     * Held by the caller beside the page's scroll position, not remembered by
     * the page: an album opened from the folder replaces the folder's page
     * until Back, and the tab it was opened from has to still be showing then.
     */
    val state: LocalFolderState,
    /** The running order, from the top bar's sort menu. */
    val sort: LocalMusicSort,
    val viewType: LibraryViewType,
    /** Downloads only: the releases those files were asked for as — see [LocalGroups.albumsOf]. */
    val collections: List<DownloadedCollection> = emptyList(),
    /**
     * Downloads and Local Music: holding a song or an album selects it, for
     * [onDelete] and [onUpload] to act on, and the row's ⋮ carries the
     * actions sheet instead.
     */
    val selectable: Boolean = false,
    val onOpenGroup: (LocalGroup) -> Unit,
    /** An album or artist held — its menu, with the rows it covers in hand. */
    val onGroupLongPress: (LocalGroup) -> Unit,
    val onDelete: ((List<Song>) -> Unit)? = null,
    /** Copies the selection to WebDAV; null (no server configured) hides the action. */
    val onUpload: ((List<Song>) -> Unit)? = null,
)

enum class LocalFolderTab { SONGS, ARTISTS, ALBUMS }

/**
 * Whether a release page offers track multi-selection: albums and playlists,
 * but not a device folder (which has its own selection) and not a release
 * downloaded whole (its tracks are already on the device). One gate for the
 * page itself and for the header overflow's Select songs row, so the row can
 * never promise a selection the page would not draw. Pure, so the matrix is
 * unit-tested rather than re-derived at each call site.
 */
fun releaseSelectionAllowed(
    type: BrowseType,
    isFolder: Boolean,
    isDownloadedRecord: Boolean,
): Boolean =
    (type == BrowseType.PLAYLIST || type == BrowseType.ALBUM) &&
        !isFolder && !isDownloadedRecord

/**
 * A folder's own state while its page is on the stack: the tab showing, and
 * the multi-selection — a folder's Downloads selection, or an album or
 * playlist page's track selection, which reuses this state.
 *
 * Albums are selected by key as well as by their tracks: different albums can
 * share tracks, so inferring an album's selection from track ids made one held
 * playlist appear to select unrelated albums.
 */
@Stable
class LocalFolderState {
    var tab by mutableStateOf(LocalFolderTab.SONGS)

    var selectedIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var selectedGroups by mutableStateOf<Set<String>>(emptySet())
        private set

    /**
     * Selection entered explicitly — the header overflow's Select songs —
     * before anything is picked. Without it [selecting] was only "something
     * is selected", so a zero-selected mode (bar up, rows tappable to pick,
     * Back/Cancel to leave) could not exist: unticking the last track would
     * have ended a mode the user had only just asked for. Long-press entry
     * does not set it, so that path still ends when the last track is
     * unticked, exactly as before.
     */
    var selectionMode by mutableStateOf(false)
        private set

    val selecting: Boolean get() = selectionMode || selectedIds.isNotEmpty()

    /** Enter selection with nothing picked yet; picks already made are kept. */
    fun enterSelection() {
        selectionMode = true
    }

    fun select(song: Song) {
        selectedIds = selectedIds + song.videoId
    }

    fun toggle(song: Song) {
        selectedIds = if (song.videoId in selectedIds) selectedIds - song.videoId else selectedIds + song.videoId
    }

    fun select(group: LocalGroup) {
        selectedGroups = selectedGroups + group.browseId
        selectedIds = selectedIds + group.songs.map { it.videoId }
    }

    fun toggle(group: LocalGroup) {
        if (group.browseId in selectedGroups) {
            selectedGroups = selectedGroups - group.browseId
            selectedIds = selectedIds - group.songs.mapTo(HashSet()) { it.videoId }
        } else {
            select(group)
        }
    }

    fun selectAll(songs: List<Song>) {
        selectedIds = songs.mapTo(linkedSetOf()) { it.videoId }
    }

    fun clear() {
        selectedIds = emptySet()
        selectedGroups = emptySet()
        selectionMode = false
    }

    // Builder prep cache for localFolderItems, keyed by list identity:
    // the LazyListScope DSL re-runs on every recomposition of the page
    // (playback state included) and cannot remember, so the O(n)
    // occurrence keys, playing-row matcher and grid chunking live here
    // and are recomputed only when a new list instance arrives. Lists
    // are replaced, never mutated, by the page above. Main thread only.
    internal var prepSongs: List<Song>? = null
    internal var prepSongKeys: List<String> = emptyList()
    internal var prepGroups: List<LocalGroup>? = null
    internal var prepGroupKeys: List<String> = emptyList()
    internal var prepMatcherSongs: List<Song>? = null
    internal var prepMatcherCurrent: Song? = null
    internal var prepMatcher: (Song) -> Boolean = { false }
    internal var prepGridItems: List<*>? = null
    internal var prepGridColumns: Int = 0
    internal var prepGridRows: List<List<*>> = emptyList()
    internal var prepGridRowKeys: List<String> = emptyList()
}

/**
 * The Artists or Albums tab's entries, narrowed by [query]; empty on Songs,
 * which lists the page's own filtered tracks.
 *
 * Grouped off [songs] as listed rather than as sorted, so a grouping comes out
 * in the same order its page reads it back in (see [LocalGroups.songsOf]).
 */
@Composable
fun rememberLocalFolderGroups(
    browseId: String,
    folder: LocalFolder,
    tab: LocalFolderTab,
    songs: List<Song>,
    query: String,
): List<LocalGroup> {
    // Grouping walks every track; off the main thread so opening the
    // folder (or switching to Artists/Albums) does not pay it inside
    // the page transition. The previous groups stay while the next
    // set is built.
    val groups by produceState<List<LocalGroup>>(
        initialValue = emptyList(),
        browseId, tab, songs, folder.collections, query,
    ) {
        value = withContext(Dispatchers.Default) {
            localFolderGroups(browseId, folder, tab, songs, query)
        }
    }
    return groups
}

private fun localFolderGroups(
    browseId: String,
    folder: LocalFolder,
    tab: LocalFolderTab,
    songs: List<Song>,
    query: String,
): List<LocalGroup> {
    fun LocalGroup.matches() = query.isBlank() ||
        title.contains(query, ignoreCase = true) ||
        subtitle.contains(query, ignoreCase = true)
    return when (tab) {
        LocalFolderTab.SONGS -> emptyList()
        LocalFolderTab.ARTISTS -> LocalGroups.artistsOf(browseId, songs).filter { it.matches() }
        LocalFolderTab.ALBUMS -> LocalGroups.albumsOf(browseId, songs, folder.collections).filter { it.matches() }
    }
}

/**
 * The folder's part of the release page's list, from the tab control down.
 *
 * [songs] is what the Songs tab lists and a tap there plays: the page's own
 * running order, already narrowed by the filter box. A grid is laid out as rows
 * of cards inside the page's one list, so the header scrolls away with it the
 * way it does on every other release page.
 */
internal fun LazyListScope.localFolderItems(
    folder: LocalFolder,
    state: LocalFolderState,
    songs: List<Song>,
    groups: List<LocalGroup>,
    query: String,
    columns: Int,
    palette: ArtworkPalette,
    currentSong: Song?,
    isPlaying: Boolean,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
) {
    item(key = "folder-tabs") {
        SegmentedControl(
            options = listOf(
                stringResource(R.string.songs),
                stringResource(R.string.artists),
                stringResource(R.string.albums),
            ),
            selectedIndex = state.tab.ordinal,
            onSelect = { state.tab = LocalFolderTab.entries[it] },
            modifier = Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 14.dp),
        )
    }

    val grid = folder.viewType == LibraryViewType.GRID
    val empty = when (state.tab) {
        LocalFolderTab.SONGS -> songs.isEmpty()
        else -> groups.isEmpty()
    }
    if (empty) {
        item(key = "folder-empty") {
            MessageState(
                if (query.isNotBlank()) {
                    stringResource(R.string.nothing_matches, query)
                } else if (state.tab == LocalFolderTab.ALBUMS) {
                    stringResource(R.string.no_local_albums)
                } else {
                    stringResource(R.string.no_tracks_here)
                },
            )
        }
        return
    }

    // Downloads redefines the hold as "select", so the ⋮ has to carry the
    // actions sheet itself or the page loses it.
    val songClick: (Int) -> Unit = { index ->
        if (state.selecting) state.toggle(songs[index]) else onSongClick(songs, index)
    }
    val songHold: (Song) -> Unit = { song ->
        if (folder.selectable) state.select(song) else onSongLongPress(song)
    }
    val groupClick: (LocalGroup) -> Unit = { group ->
        if (state.selecting && group.type != BrowseType.OTHER) state.toggle(group) else folder.onOpenGroup(group)
    }
    val groupHold: (LocalGroup) -> Unit = { group ->
        if (folder.selectable && group.type != BrowseType.OTHER) state.select(group) else folder.onGroupLongPress(group)
    }

    // Cached on list identity in the folder state (see LocalFolderState):
    // only the showing tab's prep is built, and only for a new list.
    val isCurrentRow: (Song) -> Boolean = if (state.tab == LocalFolderTab.SONGS) {
        if (state.prepMatcherSongs !== songs || state.prepMatcherCurrent != currentSong) {
            state.prepMatcherSongs = songs
            state.prepMatcherCurrent = currentSong
            state.prepMatcher = playingRowMatcher(songs, currentSong)
        }
        state.prepMatcher
    } else {
        { false }
    }
    // File identity first: two different files can share a videoId, and
    // the same file must keep its row across a re-sort.
    val stableSongKeys: List<String> = if (state.tab == LocalFolderTab.SONGS) {
        if (state.prepSongs !== songs) {
            state.prepSongs = songs
            state.prepSongKeys = stableOccurrenceKeys(songs) {
                it.localUri ?: it.localPath ?: it.videoId
            }
        }
        state.prepSongKeys
    } else {
        emptyList()
    }
    val stableGroupKeys: List<String> = if (state.tab != LocalFolderTab.SONGS) {
        if (state.prepGroups !== groups) {
            state.prepGroups = groups
            state.prepGroupKeys = stableOccurrenceKeys(groups) { it.browseId }
        }
        state.prepGroupKeys
    } else {
        emptyList()
    }
    when (state.tab) {
        LocalFolderTab.SONGS -> if (grid) {
            gridRows(state, songs, columns, key = { it.localUri ?: it.localPath ?: it.videoId }) { index, song ->
                SongGridCard(
                    song = song,
                    selected = song.videoId in state.selectedIds,
                    isCurrent = isCurrentRow(song),
                    isPlaying = isCurrentRow(song) && isPlaying,
                    palette = palette,
                    onClick = { songClick(index) },
                    onLongPress = { songHold(song) },
                )
            }
        } else {
            itemsIndexed(
                items = songs,
                key = { index, _ -> stableSongKeys[index] },
                contentType = { _, _ -> "local_song_row" },
            ) { index, song ->
                SongRow(
                    song = song,
                    selected = song.videoId in state.selectedIds,
                    selectionMode = state.selecting,
                    isCurrent = isCurrentRow(song),
                    isPlaying = isCurrentRow(song) && isPlaying,
                    searchPlayingStyle = true,
                    activeTint = palette.accent,
                    subtitleColor = palette.onBackgroundVariant,
                    rowBackground = Color.Transparent,
                    // Every row here is on the device already.
                    downloadedTint = null,
                    showQualityBadge = true,
                    onClick = { songClick(index) },
                    onLongPress = { songHold(song) },
                    onMore = { onSongLongPress(song) },
                    onSwipeToQueue = { onSongSwipe(song) },
                )
                if (index < songs.lastIndex) FolderDivider(palette)
            }
        }

        LocalFolderTab.ARTISTS -> if (grid) {
            gridRows(state, groups, columns, key = { it.browseId }) { _, group ->
                ArtistGridCard(group, palette, onClick = { groupClick(group) }, onLongPress = { groupHold(group) })
            }
        } else {
            itemsIndexed(
                items = groups,
                key = { index, _ -> stableGroupKeys[index] },
                contentType = { _, _ -> "artist_row" },
            ) { _, group ->
                ArtistRow(group, palette, onClick = { groupClick(group) }, onLongPress = { groupHold(group) })
                FolderDivider(palette)
            }
        }

        LocalFolderTab.ALBUMS -> if (grid) {
            gridRows(state, groups, columns, key = { it.browseId }) { _, group ->
                AlbumGridCard(
                    group = group,
                    palette = palette,
                    selected = group.browseId in state.selectedGroups,
                    onClick = groupClick,
                    onLongPress = { groupHold(group) },
                )
            }
        } else {
            itemsIndexed(
                items = groups,
                key = { index, _ -> stableGroupKeys[index] },
                contentType = { _, _ -> "album_row" },
            ) { _, group ->
                AlbumRow(
                    group = group,
                    palette = palette,
                    selected = group.browseId in state.selectedGroups,
                    onClick = groupClick,
                    onLongPress = { groupHold(group) },
                )
                FolderDivider(palette)
            }
        }
    }
}

/**
 * [items] as rows of [columns] cards, each row one item of the page's list.
 * A short last row keeps its cards the width of the rest rather than
 * stretching them across the gap.
 */
private fun <T> LazyListScope.gridRows(
    state: LocalFolderState,
    items: List<T>,
    columns: Int,
    key: (T) -> Any,
    card: @Composable (index: Int, item: T) -> Unit,
) {
    // Chunking and row keys cached on the list instance (see
    // LocalFolderState); the key lambda is only re-run for a new list.
    @Suppress("UNCHECKED_CAST")
    val rows: List<List<T>> = if (state.prepGridItems === items && state.prepGridColumns == columns) {
        state.prepGridRows as List<List<T>>
    } else {
        val chunked = items.chunked(columns.coerceAtLeast(1))
        state.prepGridItems = items
        state.prepGridColumns = columns
        state.prepGridRows = chunked
        state.prepGridRowKeys = stableOccurrenceKeys(chunked) { row ->
            "grid-" + row.joinToString("|") { key(it).toString() }
        }
        chunked
    }
    val rowKeys = state.prepGridRowKeys
    items(rows.size, key = { rowKeys[it] }, contentType = { "grid_row" }) { row ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER)
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
        ) {
            rows[row].forEachIndexed { offset, entry ->
                Box(Modifier.weight(1f)) { card(row * columns.coerceAtLeast(1) + offset, entry) }
            }
            repeat(columns - rows[row].size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun FolderDivider(palette: ArtworkPalette) {
    HorizontalDivider(
        modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
        thickness = 0.5.dp,
        color = palette.divider,
    )
}

/** Tinted behind a card that is part of the Downloads selection. */
@Composable
private fun selectionFill(selected: Boolean): Color =
    if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent

private val CARD_SHAPE = RoundedCornerShape(12.dp)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SongGridCard(
    song: Song,
    selected: Boolean,
    isCurrent: Boolean,
    isPlaying: Boolean,
    palette: ArtworkPalette,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    // Through the host's resolver so a custom cover replaces the file's own
    // picture here as it does everywhere else. Title and artist are already
    // wearing the listener's overrides — see the page's own edited list.
    val art = rememberRemoteArtworkUrl(song)
    Column(
        modifier = Modifier
            .clip(CARD_SHAPE)
            .background(selectionFill(selected))
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(CARD_SHAPE)
                .thumbnailBorder(CARD_SHAPE),
            contentAlignment = Alignment.Center,
        ) {
            CoverPlaceholder(Icons.Rounded.MusicNote, Modifier.fillMaxSize())
            val localUri = song.localUri ?: song.localPath
            val isLocal = com.music.bitchord.ui.components.isLocalArtUrl(art) || !localUri.isNullOrBlank()
            if (isLocal) {
                com.music.bitchord.ui.components.LocalArtworkImage(
                    url = art ?: localUri.orEmpty(),
                    localUri = localUri,
                    title = song.title,
                    artist = song.artist,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    maxSizePx = CARD_ART_PX,
                    modifier = Modifier.fillMaxSize(),
                    fallback = { CoverPlaceholder(Icons.Rounded.MusicNote, Modifier.fillMaxSize()) },
                )
            } else if (art != null) {
                AsyncImage(
                    model = art.artworkAt(CARD_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (isCurrent && isPlaying) {
                SearchPlayingBars(Modifier.align(Alignment.Center))
            } else if (isCurrent) {
                Icon(
                    Icons.Rounded.GraphicEq,
                    contentDescription = stringResource(R.string.now_playing),
                    tint = palette.accent,
                    modifier = Modifier.size(28.dp),
                )
            }
            song.qualityBadge()?.let { badge ->
                com.music.bitchord.ui.components.AudioQualityBadge(
                    badge,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(2.dp),
                    size = 40.dp,
                    onArtwork = true,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        ExplicitSongTitle(
            song = song,
            style = MaterialTheme.typography.titleMedium,
            color = if (isCurrent) palette.accent else palette.onBackground,
        )
        Text(
            text = song.artist.ifBlank { stringResource(R.string.unknown_artist) },
            style = MaterialTheme.typography.bodySmall,
            color = palette.onBackgroundVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** An artist's avatar: the first of their tracks that has a picture, in a circle. */
@Composable
private fun ArtistAvatar(group: LocalGroup, modifier: Modifier) {
    val firstSong = remember(group.songs) { group.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() || !it.localUri.isNullOrBlank() } }
    val art = firstSong?.thumbnailUrl
    val localUri = firstSong?.localUri ?: firstSong?.localPath
    val isLocal = com.music.bitchord.ui.components.isLocalArtUrl(art) || !localUri.isNullOrBlank()
    Box(modifier.clip(CircleShape).thumbnailBorder(CircleShape)) {
        CoverPlaceholder(Icons.Rounded.Person, Modifier.fillMaxSize(), iconFraction = 0.5f)
        if (isLocal) {
            com.music.bitchord.ui.components.LocalArtworkImage(
                url = art ?: localUri.orEmpty(),
                localUri = localUri,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                maxSizePx = CARD_ART_PX,
                modifier = Modifier.fillMaxSize(),
                fallback = { CoverPlaceholder(Icons.Rounded.Person, Modifier.fillMaxSize(), iconFraction = 0.5f) },
            )
        } else if (art != null) {
            AsyncImage(
                model = art.artworkAt(CARD_ART_PX),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ArtistRow(
    group: LocalGroup,
    palette: ArtworkPalette,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtistAvatar(group, Modifier.size(52.dp))
        Spacer(Modifier.width(16.dp))
        GroupLabels(
            title = group.title,
            subtitle = pluralStringResource(R.plurals.song_count_plural, group.songs.size, group.songs.size),
            palette = palette,
            modifier = Modifier.weight(1f),
        )
        TrailingGlyph(selected = false, palette = palette)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ArtistGridCard(
    group: LocalGroup,
    palette: ArtworkPalette,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(CARD_SHAPE)
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ArtistAvatar(group, Modifier.fillMaxWidth(0.88f).aspectRatio(1f))
        Spacer(Modifier.height(8.dp))
        Text(
            text = group.title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = pluralStringResource(R.plurals.song_count_plural, group.songs.size, group.songs.size),
            style = MaterialTheme.typography.bodySmall,
            color = palette.onBackgroundVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * "Artist · 12 songs", or "Playlist · 40 songs" — a playlist's tracks are off
 * forty different releases, so the kind of thing it is says more than any one
 * of their artists would.
 */
@Composable
private fun LocalGroup.albumSubtitle(): String {
    val count = pluralStringResource(R.plurals.song_count_plural, songs.size, songs.size)
    return when {
        type == BrowseType.PLAYLIST -> "${stringResource(R.string.playlist)} · $count"
        subtitle.isNotBlank() && subtitle != title -> "$subtitle · $count"
        else -> count
    }
}

/**
 * The cover an album row or card shows: the release's own, else — for a
 * file-server track with no thumbnail — the picture embedded in its first file.
 */
@Composable
private fun LocalGroup.coverArt(): String? {
    val fetched = rememberRemoteArtworkUrl(songs.firstOrNull())
    return thumbnailUrl ?: fetched
}

private fun LocalGroup.placeholderIcon(): ImageVector =
    if (type == BrowseType.PLAYLIST) Icons.AutoMirrored.Rounded.QueueMusic else Icons.Rounded.Album

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumGridCard(
    group: LocalGroup,
    palette: ArtworkPalette,
    selected: Boolean,
    /** Handed the group with the cover this card found, so its page opens on the same one. */
    onClick: (LocalGroup) -> Unit,
    onLongPress: () -> Unit,
) {
    val art = group.coverArt()
    Column(
        modifier = Modifier
            .clip(CARD_SHAPE)
            .background(selectionFill(selected))
            .longPressMenuClickable(onClick = { onClick(group.copy(thumbnailUrl = art)) }, onLongClick = onLongPress)
            .padding(4.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(CARD_SHAPE)
                .thumbnailBorder(CARD_SHAPE),
        ) {
            CoverPlaceholder(group.placeholderIcon(), Modifier.fillMaxSize())
            val firstSong = group.songs.firstOrNull()
            val localUri = firstSong?.localUri ?: firstSong?.localPath
            val isLocal = com.music.bitchord.ui.components.isLocalArtUrl(art) || !localUri.isNullOrBlank()
            if (isLocal) {
                com.music.bitchord.ui.components.LocalArtworkImage(
                    url = art ?: localUri.orEmpty(),
                    localUri = localUri,
                    title = firstSong?.title,
                    artist = firstSong?.artist,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    maxSizePx = CARD_ART_PX,
                    modifier = Modifier.fillMaxSize(),
                    fallback = { CoverPlaceholder(group.placeholderIcon(), Modifier.fillMaxSize()) },
                )
            } else if (art != null) {
                AsyncImage(
                    model = art.artworkAt(CARD_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = group.title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = group.albumSubtitle(),
            style = MaterialTheme.typography.bodySmall,
            color = palette.onBackgroundVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumRow(
    group: LocalGroup,
    palette: ArtworkPalette,
    selected: Boolean,
    onClick: (LocalGroup) -> Unit,
    onLongPress: () -> Unit,
) {
    val art = group.coverArt()
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(selectionFill(selected))
            .longPressMenuClickable(onClick = { onClick(group.copy(thumbnailUrl = art)) }, onLongClick = onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.dp).clip(shape).thumbnailBorder(shape)) {
            CoverPlaceholder(group.placeholderIcon(), Modifier.fillMaxSize(), iconFraction = 0.46f)
            val firstSong = group.songs.firstOrNull()
            val localUri = firstSong?.localUri ?: firstSong?.localPath
            val isLocal = com.music.bitchord.ui.components.isLocalArtUrl(art) || !localUri.isNullOrBlank()
            if (isLocal) {
                com.music.bitchord.ui.components.LocalArtworkImage(
                    url = art ?: localUri.orEmpty(),
                    localUri = localUri,
                    title = firstSong?.title,
                    artist = firstSong?.artist,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    maxSizePx = ROW_ART_PX,
                    modifier = Modifier.fillMaxSize(),
                    fallback = { CoverPlaceholder(group.placeholderIcon(), Modifier.fillMaxSize(), iconFraction = 0.46f) },
                )
            } else if (art != null) {
                AsyncImage(
                    model = art.artworkAt(ROW_ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        GroupLabels(
            title = group.title,
            subtitle = group.albumSubtitle(),
            palette = palette,
            modifier = Modifier.weight(1f),
        )
        TrailingGlyph(selected = selected, palette = palette)
    }
}

@Composable
private fun GroupLabels(title: String, subtitle: String, palette: ArtworkPalette, modifier: Modifier) {
    Column(modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.onBackgroundVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A chevron, since the row opens a page — or a tick while it is part of the selection. */
@Composable
private fun TrailingGlyph(selected: Boolean, palette: ArtworkPalette) {
    Icon(
        imageVector = if (selected) Icons.Rounded.CheckCircle else BitChordIcons.ChevronRight,
        contentDescription = if (selected) stringResource(R.string.selected) else null,
        tint = if (selected) MaterialTheme.colorScheme.primary else palette.onBackgroundVariant,
        modifier = Modifier.size(if (selected) 22.dp else 16.dp),
    )
}

/**
 * The Downloads selection's actions, floated under the top bar while anything
 * is selected — over the list rather than in it, so it stays in reach however
 * far down the selection was made.
 */
@Composable
internal fun LocalFolderSelectionBar(
    folder: LocalFolder,
    state: LocalFolderState,
    /** Every track in the folder, for Select all and to resolve the selection against. */
    songs: List<Song>,
    modifier: Modifier = Modifier,
) {
    val count = state.selectedIds.size
    val allSelected = songs.isNotEmpty() && songs.all { it.videoId in state.selectedIds }
    fun chosen() = songs.filter { it.videoId in state.selectedIds }.also { state.clear() }
    var confirmDelete by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .shadow(10.dp, shape)
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = { if (allSelected) state.clear() else state.selectAll(songs) },
            enabled = songs.isNotEmpty(),
        ) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(R.string.select_all),
                color = Color.White,
            )
        }
        Text(
            text = "$count ${stringResource(R.string.selected)}",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
        folder.onUpload?.let { upload ->
            SelectionAction(
                icon = Icons.Rounded.FileUpload,
                label = stringResource(R.string.upload_to_webdav),
                color = MaterialTheme.colorScheme.primary,
                enabled = count > 0,
                onClick = { upload(chosen()) },
            )
        }
        folder.onDelete?.let {
            SelectionAction(
                icon = Icons.Rounded.Delete,
                label = stringResource(R.string.delete),
                color = DESTRUCTIVE,
                enabled = count > 0,
                onClick = { confirmDelete = true },
            )
        }
        TextButton(onClick = state::clear) { Text(stringResource(R.string.cancel)) }
    }

    if (confirmDelete) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = {
                Text(
                    pluralStringResource(
                        R.plurals.delete_selected_tracks_title, count, count,
                    ),
                )
            },
            text = { Text(stringResource(R.string.delete_selected_tracks_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        folder.onDelete?.invoke(chosen())
                    },
                ) {
                    Text(stringResource(R.string.delete), color = DESTRUCTIVE)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/**
 * The album/playlist selection's actions, floated under the top bar like the
 * folder bar: Select all, the count, Add, Download (opens the batch quality
 * sheet), Cancel. At zero picked — just entered from Select songs — Add and
 * Download are disabled and the bar is Select all, "0 Selected" and Cancel.
 */
@Composable
internal fun ReleaseSelectionBar(
    state: LocalFolderState,
    /** Every selectable track on the page, for Select all and resolution. */
    songs: List<Song>,
    onDownload: (List<Song>) -> Unit,
    modifier: Modifier = Modifier,
    onAddToPlaylist: ((List<Song>) -> Unit)? = null,
) {
    val count = state.selectedIds.size
    val allSelected = songs.isNotEmpty() && songs.all { it.videoId in state.selectedIds }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .shadow(10.dp, shape)
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = { if (allSelected) state.clear() else state.selectAll(songs) },
            enabled = songs.isNotEmpty(),
        ) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(R.string.select_all),
                color = Color.White,
            )
        }
        Text(
            text = "$count ${stringResource(R.string.selected)}",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
        if (onAddToPlaylist != null) {
            SelectionAction(
                icon = Icons.Rounded.PlaylistAdd,
                label = stringResource(R.string.add_to_playlist_short),
                color = MaterialTheme.colorScheme.primary,
                enabled = count > 0,
                onClick = {
                    val chosen = songs.filter { it.videoId in state.selectedIds }
                    state.clear()
                    onAddToPlaylist(chosen)
                },
            )
        }
        SelectionAction(
            icon = com.music.bitchord.ui.icons.BitChordIcons.Download,
            label = stringResource(R.string.download),
            color = MaterialTheme.colorScheme.primary,
            enabled = count > 0,
            onClick = {
                val chosen = songs.filter { it.videoId in state.selectedIds }
                state.clear()
                onDownload(chosen)
            },
        )
        TextButton(onClick = state::clear) { Text(stringResource(R.string.cancel)) }
    }
}

@Composable
private fun SelectionAction(icon: ImageVector, label: String, color: Color, enabled: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = color)
    }
}

private val DESTRUCTIVE = Color(0xFFFF453A)

@Composable
internal fun LocalMusicSort.localizedLabel(): String = when (this) {
    LocalMusicSort.TITLE_ASC -> stringResource(R.string.sort_title_ascending)
    LocalMusicSort.TITLE_DESC -> stringResource(R.string.sort_title_descending)
    LocalMusicSort.DATE_ADDED -> stringResource(R.string.sort_date_added)
    LocalMusicSort.DATE_MODIFIED -> stringResource(R.string.sort_date_modified)
}

/**
 * A sleek refresh button for local music screens that triggers
 * [LocalMediaRepository.forceRescanLocalMusic] and rotates smoothly while scanning.
 */
@Composable
fun LocalMusicRefreshButton(
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isScanning by LocalMediaRepository.isScanningFlow.collectAsStateWithLifecycle()
    // The transition child exists only while scanning: created
    // unconditionally it requested frames forever, idle included.
    val infiniteTransition = rememberInfiniteTransition(label = "rescan_rotation")
    val rotationAngle = if (isScanning) {
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(1000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "rescan_angle",
        ).value
    } else {
        0f
    }

    IconButton(
        onClick = {
            scope.launch(Dispatchers.IO) {
                LocalMediaRepository.forceRescanLocalMusic(context)
            }
        },
        enabled = !isScanning,
        modifier = modifier,
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = "Rescan local music",
            tint = if (isScanning) MaterialTheme.colorScheme.primary else tint,
            modifier = Modifier
                .size(20.dp)
                .graphicsLayer { rotationZ = if (isScanning) rotationAngle else 0f },
        )
    }
}
