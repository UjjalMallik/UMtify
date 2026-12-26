package com.music.bitchord.ui.screens

import androidx.compose.foundation.border
import coil3.request.crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.statusBarsPadding
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import com.music.bitchord.ui.components.LocalLiquidGlassEnabled
import com.music.bitchord.ui.components.ShelfRow
import com.music.bitchord.ui.components.stableOccurrenceKeys
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.PodcastContentFilter
import com.music.bitchord.data.model.MostPlayedPeriod
import com.music.bitchord.data.model.MostPlayedSong
import com.music.bitchord.data.model.SongContentFilter
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.playingRowMatcher
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.ui.AppUi
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.player.PlayerBackHandler
import com.music.bitchord.ui.components.LIBRARY_GRID_SPACING
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.SHELF_CARD_WIDTH
import com.music.bitchord.ui.components.libraryGrid
import com.music.bitchord.ui.components.SongRow
import com.music.bitchord.ui.components.librarySkeleton
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.artworkDecodePx
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.components.DefaultCoverTile
import com.music.bitchord.ui.components.FailedArtworkCache
import com.music.bitchord.ui.components.LocalArtworkImage
import com.music.bitchord.ui.components.isLocalArtUrl

private var cachedLibraryPage: LibraryPage? = null

/**
 * The signed-in library: the saved collections, as shelves of cards.
 *
 * Deliberately only the collections. This page used to end with two runs of
 * track rows — "Liked Music" and "Songs" — which are two overlapping answers
 * to the same question and read as one list that couldn't make up its mind: a
 * track that stopped being liked didn't leave the page, it moved down it, into
 * a section most people had taken for more of the same. Liked Music is a
 * playlist, and it is reached the way every other playlist here is, by opening
 * its card.
 *
 * The liked list is still fetched — it is what the rest of the app reads a
 * track's rating off (see MainViewModel's `likeStatuses`); it just isn't a
 * second place to browse it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    signedIn: Boolean,
    state: UiState<LibraryPage>,
    listState: LazyListState,
    onShelfItemClick: (ShelfItem) -> Unit,
    onShelfItemLongPress: (ShelfItem) -> Unit,
    onNewPlaylist: () -> Unit,
    onImportSpotifyPlaylist: (() -> Unit)? = null,
    /**
     * A shelf's "Show all" — every shelf's row here stops at five cards (see
     * [LibraryGridShelf]), so this is the only way to reach whatever didn't
     * fit.
     */
    onShowAll: (HomeShelf) -> Unit,
    /**
     * The way in to Replay at the head of the page — the row of Replay cards,
     * their placeholders while the history is read, or nothing at all.
     */
    replay: @Composable () -> Unit,
    onSignIn: () -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    /**
     * The device's folders — downloads, local files, the remote libraries this
     * build supports — drawn as a list under the Replay cards. Built by the
     * app, since which of those exist is the platform's business.
     */
    links: List<LibraryLink>,
    /**
     * The "On device" shelf under that list: the releases kept on this device
     * whole. Left off the page entirely while there are none.
     */
    deviceItems: List<ShelfItem>,
    /** The big "Library" heading; the desktop's pages carry none. */
    showTitle: Boolean = true,
    mostPlayed: List<MostPlayedSong> = emptyList(),
    /** False until Most Played is known (snapshot or fresh): no "0 songs". */
    mostPlayedLoaded: Boolean = true,
    /** Last-known library shelves, rendered while the fresh page loads. */
    snapshotShelves: List<HomeShelf> = emptyList(),
    onPlayMostPlayed: (List<Song>, Int) -> Unit = { _, _ -> },
    onShuffleMostPlayed: (List<Song>) -> Unit = {},
    /** Holding a Most Played row: the same track menu every other row offers. */
    onMostPlayedSongMenu: ((Song) -> Unit)? = null,
    /** Most Played rows per period chip; [mostPlayed] stays All time. */
    mostPlayedByPeriod: Map<MostPlayedPeriod, List<MostPlayedSong>> = emptyMap(),
    /** Periods whose rows are known; others show a loading state. */
    mostPlayedPeriodsLoaded: Set<MostPlayedPeriod> = emptySet(),
    /** Row index currently resolving before playback, if any. */
    mostPlayedResolvingIndex: Int? = null,
    /** Listening-history counting is paused (detail toggle state). */
    listeningCountingPaused: Boolean = false,
    onRemoveMostPlayed: ((Song) -> Unit)? = null,
    onToggleListeningCounting: (() -> Unit)? = null,
    onResetListeningHistory: (() -> Unit)? = null,
    /**
     * Offline: no Replay, no sign-in prompt, no network shelves and no
     * pull-to-refresh (there is nothing to refresh from) — just the device
     * links and the on-device releases. Default keeps existing call sites
     * compiling; the app passes its offline state here.
     */
    isOffline: Boolean = false,
    /**
     * Every offline-available song — Downloads, Local Music and Cached
     * songs, deduped by file — drawn as playable rows on the offline
     * Library, read off disk with no network dependency. Empty online.
     */
    offlineSongs: List<Song> = emptyList(),
    /** True while the offline snapshot is still being read off disk. */
    offlineSongsLoading: Boolean = false,
    /** Heading over [offlineSongs], localised by the app. */
    offlineSongsLabel: String = "",
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    onPlayOfflineSongs: (List<Song>, Int) -> Unit = { _, _ -> },
    onOfflineSongMenu: ((Song) -> Unit)? = null,
) {
    val pinnedPlaylists by AppUi.host.pinnedPlaylists.collectAsStateWithLifecycle()
    var showingMostPlayed by rememberSaveable { mutableStateOf(false) }
    if (state is UiState.Success && state.data.shelves.isNotEmpty()) {
        cachedLibraryPage = state.data
    }
    val effectivePage = (state as? UiState.Success)?.data ?: cachedLibraryPage
        ?: snapshotShelves.takeIf { it.isNotEmpty() }?.let {
            // Stale-while-revalidate shelves only; liked/library songs
            // stay unknown until the fresh page lands.
            LibraryPage(likedSongs = emptyList(), librarySongs = emptyList(), shelves = it)
        }
    // Podcast filtering / key derivation once per page, not per recomposition
    // of the LazyColumn content lambda (which cannot remember). Keys are
    // title-based (occurrence-disambiguated), never positional, so a shelf
    // moving keeps its identity and scroll/state.
    val libraryShelves = remember(effectivePage) {
        effectivePage?.shelves?.mapNotNull { shelf ->
            if (!shelf.title.equals("Podcasts", ignoreCase = true)) {
                shelf
            } else {
                shelf.copy(items = shelf.items.filter { PodcastContentFilter.isPodcastShelfItem(it) })
                    .takeIf { it.items.isNotEmpty() }
            }
        }.orEmpty()
    }
    val libraryShelfKeys = remember(libraryShelves) {
        stableOccurrenceKeys(libraryShelves) { "shelf:" + it.title }
    }

    PlayerBackHandler(showingMostPlayed) { showingMostPlayed = false }
    if (showingMostPlayed) {
        MostPlayedDetailScreen(
            allTimeSongs = mostPlayed,
            allTimeLoaded = mostPlayedLoaded,
            songsByPeriod = mostPlayedByPeriod,
            periodsLoaded = mostPlayedPeriodsLoaded,
            resolvingIndex = mostPlayedResolvingIndex,
            countingPaused = listeningCountingPaused,
            onBack = { showingMostPlayed = false },
            onPlay = { songs, index -> onPlayMostPlayed(songs, index) },
            onShuffle = { songs -> onShuffleMostPlayed(songs) },
            onSongMenu = onMostPlayedSongMenu,
            onRemove = onRemoveMostPlayed,
            onToggleCounting = onToggleListeningCounting,
            onResetHistory = onResetListeningHistory,
        )
        return
    }

    val offlineSongKeys = remember(offlineSongs) {
        stableOccurrenceKeys(offlineSongs) {
            "offline-song-" + (it.localUri ?: it.localPath ?: it.videoId)
        }
    }
    if (isOffline) {
        LazyColumn(
            state = listState,
            modifier = modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            if (showTitle) {
                item(key = "title", contentType = "header") {
                    Text(
                        text = stringResource(Res.string.library),
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
                    )
                }
            }
            if (links.isNotEmpty()) {
                item(key = "links", contentType = "links") {
                    LibraryLinkList(links = links, onClick = onShelfItemClick)
                }
            }
            if (deviceItems.isNotEmpty()) {
                item(key = "device_items", contentType = "shelf") {
                    val onDevice = HomeShelf(stringResource(Res.string.on_device), deviceItems)
                    LibraryGridShelf(
                        shelf = onDevice,
                        onItemClick = onShelfItemClick,
                        onItemLongPress = onShelfItemLongPress,
                        onShowAll = { onShowAll(onDevice) },
                    )
                }
            }
            // Most Played is local history, so it stays reachable
            // offline; rows resolve to device copies and entries with
            // no copy drop out of the queue.
            item(key = "most_played", contentType = "most_played") {
                MostPlayedLibrarySection(
                    songs = mostPlayed,
                    loaded = mostPlayedLoaded,
                    onOpen = { showingMostPlayed = true },
                )
            }
            // All offline-available songs, directly playable here — the
            // Library tab offline is not just a set of folder doors.
            if (offlineSongs.isNotEmpty()) {
                item(key = "offline_songs_header", contentType = "header") {
                    Text(
                        text = if (offlineSongsLabel.isBlank()) {
                            stringResource(Res.string.on_device)
                        } else {
                            offlineSongsLabel
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
                    )
                }
                val isCurrent = playingRowMatcher(offlineSongs, currentSong)
                itemsIndexed(
                    items = offlineSongs,
                    key = { index, _ -> offlineSongKeys[index] },
                    contentType = { _, _ -> "offline_song_row" },
                ) { index, song ->
                    SongRow(
                        song = song,
                        onClick = { onPlayOfflineSongs(offlineSongs, index) },
                        onLongPress = onOfflineSongMenu?.let { menu -> { menu(song) } },
                        onMore = onOfflineSongMenu?.let { menu -> { menu(song) } },
                        isCurrent = isCurrent(song),
                        isPlaying = isCurrent(song) && isPlaying,
                    )
                }
            } else if (offlineSongsLoading) {
                librarySkeleton()
            } else if (links.isEmpty() && deviceItems.isEmpty()) {
                item(key = "offline_empty", contentType = "message") {
                    MessageState(stringResource(Res.string.on_device))
                }
            }
        }
        return
    }

    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            if (showTitle) {
                item(key = "title", contentType = "header") {
                    Text(
                        text = stringResource(Res.string.library),
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
                    )
                }
            }
            item(key = "replay", contentType = "replay") { replay() }
            if (links.isNotEmpty()) {
                item(key = "links", contentType = "links") { LibraryLinkList(links = links, onClick = onShelfItemClick) }
            }
            if (deviceItems.isNotEmpty()) {
                item(key = "device_items", contentType = "shelf") {
                    val onDevice = HomeShelf(stringResource(Res.string.on_device), deviceItems)
                    LibraryGridShelf(
                        shelf = onDevice,
                        onItemClick = onShelfItemClick,
                        onItemLongPress = onShelfItemLongPress,
                        onShowAll = { onShowAll(onDevice) },
                    )
                }
            }
            if (!signedIn) {
                item(key = "most_played", contentType = "most_played") {
                    MostPlayedLibrarySection(
                        songs = mostPlayed,
                        loaded = mostPlayedLoaded,
                        onOpen = { showingMostPlayed = true },
                    )
                }
                item(key = "shelf:$PLAYLISTS", contentType = "shelf") {
                    val emptyPlaylists = HomeShelf(PLAYLISTS, emptyList())
                    PlaylistShelf(
                        shelf = emptyPlaylists,
                        onItemClick = onShelfItemClick,
                        onItemLongPress = onShelfItemLongPress,
                        onNewPlaylist = onNewPlaylist,
                        onImportSpotifyPlaylist = onImportSpotifyPlaylist,
                        onShowAll = { onShowAll(emptyPlaylists) },
                    )
                }
                item(key = "sign_in_message", contentType = "message") {
                    MessageState(
                        message = stringResource(Res.string.library_sign_in_description),
                        actionLabel = stringResource(Res.string.sign_in),
                        onAction = onSignIn,
                    )
                }
                return@LazyColumn
            }
            when {
                effectivePage != null -> {
                    // A fresh account has no Playlists shelf at all, and that
                    // is exactly the account most in need of the button that
                    // makes one — so the row is drawn either way, empty but
                    // for the tile that creates the first playlist.
                    val shelves = libraryShelves
                    if (shelves.none { it.title == PLAYLISTS }) {
                        item(key = "most_played", contentType = "most_played") {
                            MostPlayedLibrarySection(
                                songs = mostPlayed,
                                loaded = mostPlayedLoaded,
                                onOpen = { showingMostPlayed = true },
                            )
                        }
                        item(key = "shelf:$PLAYLISTS", contentType = "shelf") {
                            val emptyPlaylists = HomeShelf(PLAYLISTS, emptyList())
                            PlaylistShelf(
                                shelf = emptyPlaylists,
                                onItemClick = onShelfItemClick,
                                onItemLongPress = onShelfItemLongPress,
                                onNewPlaylist = onNewPlaylist,
                                onImportSpotifyPlaylist = onImportSpotifyPlaylist,
                                onShowAll = { onShowAll(emptyPlaylists) },
                            )
                        }
                    }
                    shelves.forEachIndexed { shelfIndex, shelf ->
                        if (shelf.title == PLAYLISTS) {
                            item(key = "most_played", contentType = "most_played") {
                                MostPlayedLibrarySection(
                                    songs = mostPlayed,
                                    loaded = mostPlayedLoaded,
                                    onOpen = { showingMostPlayed = true },
                                )
                            }
                        }
                        item(key = libraryShelfKeys[shelfIndex], contentType = "shelf") {
                            if (shelf.title == PLAYLISTS) {
                                val pinnedFirst = remember(shelf, pinnedPlaylists) {
                                    shelf.pinnedFirst(pinnedPlaylists)
                                }
                                PlaylistShelf(
                                    shelf = pinnedFirst,
                                    onItemClick = onShelfItemClick,
                                    onItemLongPress = onShelfItemLongPress,
                                    onNewPlaylist = onNewPlaylist,
                                    onImportSpotifyPlaylist = onImportSpotifyPlaylist,
                                    onShowAll = { onShowAll(pinnedFirst) },
                                    pinnedPlaylists = pinnedPlaylists,
                                )
                            } else {
                                LibraryGridShelf(
                                    shelf = shelf,
                                    onItemClick = onShelfItemClick,
                                    onItemLongPress = onShelfItemLongPress,
                                    onShowAll = { onShowAll(shelf) },
                                )
                            }
                        }
                    }
                }
                state is UiState.Loading -> librarySkeleton()
                state is UiState.Error -> item(key = "error_message", contentType = "message") {
                    MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                }
            }
        }
    }
}

@Composable
private fun MostPlayedLibrarySection(
    songs: List<MostPlayedSong>,
    loaded: Boolean = true,
    onOpen: () -> Unit,
) {
    val cardState = com.music.bitchord.data.model.mostPlayedCardState(loaded, songs.size)
    val shape = RoundedCornerShape(18.dp)
    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val glassOn = LocalLiquidGlassEnabled.current
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.primary
    // Dynamic grading matches liquidGlassCard: accent stop/border drop to
    // a 12% tint over smoked glass; Dark keeps its alphas.
    val dynamic = com.music.bitchord.ui.components.LocalDynamicTheme.current
    val cardBackground = Brush.linearGradient(
        listOf(
            surfaceHigh.copy(alpha = if (glassOn) 0.55f else 0.88f),
            accent.copy(
                alpha = when {
                    dynamic && glassOn -> 0.12f
                    dynamic -> 0.07f
                    glassOn -> 0.22f
                    else -> 0.10f
                },
            ),
            surfaceContainer.copy(alpha = if (glassOn) 0.38f else 0.82f),
        ),
        start = Offset.Zero,
        end = Offset.Infinite,
    )
    val cardBorder = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = 0.24f),
            accent.copy(alpha = if (dynamic) 0.18f else 0.35f),
            outlineVariant.copy(alpha = 0.12f),
        ),
        start = Offset.Zero,
        end = Offset.Infinite,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER)
            .padding(top = 8.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(cardBackground)
                .border(1.dp, cardBorder, shape)
                .clickable(onClick = onOpen)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(12.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                repeat(2) { row ->
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        repeat(2) { column ->
                            val entry = songs.getOrNull(row * 2 + column)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (entry != null) {
                                    MostPlayedArt(
                                        song = entry.song,
                                        modifier = Modifier.fillMaxSize(),
                                        displayDp = 28f,
                                    )
                                } else {
                                    Icon(
                                        BitChordIcons.TabLibrary,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1.15f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = stringResource(Res.string.most_played),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Unknown renders no count pill at all — a "0 songs"
                // card that becomes "100 songs" is the flicker this
                // state exists to prevent.
                if (cardState != com.music.bitchord.data.model.MostPlayedCardState.LOADING) {
                Text(
                    text = mostPlayedCountLabel(songs.size),
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                songs.take(3).forEachIndexed { index, entry ->
                    Text(
                        text = "${index + 1}. ${entry.song.title} · ${entry.playCount}×",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                BitChordIcons.ChevronRight,
                contentDescription = stringResource(Res.string.most_played_open),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Most Played cover: resolved like every track row (custom -> sidecar ->
 * embedded -> online title+artist cover -> high-res remote thumbnail at
 * [ROW_ART_PX]), never a raw thumbnail URL — a local/history row's stored
 * thumbnail may be a stale file, a folder-grouped albumart URI, or a tiny
 * `w60-h60` hint, and each of those drew a blank or wrong cover here.
 */
@Composable
private fun MostPlayedArt(song: Song, modifier: Modifier = Modifier, displayDp: Float = 52f) {
    val remoteArt = com.music.bitchord.ui.player.rememberRemoteArtworkUrl(song)
    val localUri = song.localUri ?: song.localPath
    val isRemoteArt = remoteArt?.startsWith("http://") == true ||
        remoteArt?.startsWith("https://") == true
    val isLocal = !isRemoteArt && (isLocalArtUrl(remoteArt) || !localUri.isNullOrBlank())
    val isBrokenOrBlank = (remoteArt.isNullOrBlank() && localUri.isNullOrBlank()) ||
        (!isLocal && FailedArtworkCache.isFailed(remoteArt))
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        when {
            isBrokenOrBlank -> DefaultCoverTile(
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                title = song.title,
            )
            isLocal -> LocalArtworkImage(
                url = remoteArt ?: localUri.orEmpty(),
                localUri = localUri,
                title = song.title,
                artist = song.artist,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                fallback = {
                    DefaultCoverTile(
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        title = song.title,
                    )
                },
            )
            else -> {
                val context = coil3.compose.LocalPlatformContext.current
                val decodePx = artworkDecodePx(
                    displayDp,
                    androidx.compose.ui.platform.LocalDensity.current.density,
                    com.music.bitchord.ui.components.LocalLowRamDevice.current,
                )
                val imageRequest = remember(remoteArt, decodePx) {
                    coil3.request.ImageRequest.Builder(context)
                        .data(remoteArt.artworkAt(ROW_ART_PX))
                        .size(decodePx, decodePx)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onState = { state ->
                        if (state is coil3.compose.AsyncImagePainter.State.Error) {
                            FailedArtworkCache.markFailed(remoteArt)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * Count label for the card/detail: at the 100 cap it says Top 100
 * rather than implying 100 is the qualifying total.
 */
@Composable
private fun mostPlayedCountLabel(count: Int): String =
    if (count >= 100) {
        stringResource(Res.string.most_played_top_100)
    } else {
        stringResource(Res.string.most_played_song_count, count)
    }

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun MostPlayedDetailScreen(
    allTimeSongs: List<MostPlayedSong>,
    allTimeLoaded: Boolean,
    songsByPeriod: Map<MostPlayedPeriod, List<MostPlayedSong>>,
    periodsLoaded: Set<MostPlayedPeriod>,
    resolvingIndex: Int?,
    countingPaused: Boolean,
    onBack: () -> Unit,
    onPlay: (List<Song>, Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    onSongMenu: ((Song) -> Unit)? = null,
    onRemove: ((Song) -> Unit)? = null,
    onToggleCounting: (() -> Unit)? = null,
    onResetHistory: (() -> Unit)? = null,
) {
    var periodName by rememberSaveable { mutableStateOf(MostPlayedPeriod.ALL_TIME.name) }
    val period = MostPlayedPeriod.entries.firstOrNull { it.name == periodName }
        ?: MostPlayedPeriod.ALL_TIME
    val songs = songsByPeriod[period]
        ?: if (period == MostPlayedPeriod.ALL_TIME) allTimeSongs else emptyList()
    val loaded = period in periodsLoaded ||
        (period == MostPlayedPeriod.ALL_TIME && allTimeLoaded)
    var pendingRemoval by remember { mutableStateOf<Song?>(null) }
    var confirmingReset by remember { mutableStateOf(false) }
    val resolving = resolvingIndex != null

    pendingRemoval?.let { song ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(stringResource(Res.string.most_played_remove_title)) },
            text = {
                Text(
                    stringResource(
                        Res.string.most_played_remove_message,
                        song.title,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoval = null
                        onRemove?.invoke(song)
                    },
                ) {
                    Text(
                        stringResource(Res.string.most_played_remove),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }
    if (confirmingReset) {
        AlertDialog(
            onDismissRequest = { confirmingReset = false },
            title = { Text(stringResource(Res.string.most_played_reset_title)) },
            text = { Text(stringResource(Res.string.most_played_reset_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingReset = false
                        onResetHistory?.invoke()
                    },
                ) {
                    Text(
                        stringResource(Res.string.most_played_reset),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingReset = false }) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    BitChordIcons.ChevronRight,
                    contentDescription = stringResource(Res.string.most_played_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.rotate(180f),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(Res.string.most_played_detail_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (loaded) {
                    Text(
                        text = mostPlayedCountLabel(songs.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MostPlayedPeriod.entries.forEach { option ->
                FilterChip(
                    selected = period == option,
                    onClick = { periodName = option.name },
                    label = {
                        Text(
                            stringResource(
                                when (option) {
                                    MostPlayedPeriod.THIS_MONTH ->
                                        Res.string.most_played_this_month
                                    MostPlayedPeriod.THIS_YEAR ->
                                        Res.string.most_played_this_year
                                    MostPlayedPeriod.ALL_TIME ->
                                        Res.string.most_played_all_time
                                },
                            ),
                        )
                    },
                )
            }
        }
        if (period == MostPlayedPeriod.ALL_TIME) {
            Text(
                text = stringResource(Res.string.most_played_history_window),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 2.dp),
            )
        }
        if (countingPaused) {
            Text(
                text = stringResource(Res.string.most_played_counting_paused),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 2.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = { onPlay(songs.map { it.song }, 0) },
                enabled = songs.isNotEmpty() && !resolving,
                modifier = Modifier.weight(1f),
            ) {
                if (resolvingIndex == 0) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(BitChordIcons.Play, contentDescription = null)
                }
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.play))
            }
            FilledTonalButton(
                onClick = { onShuffle(songs.map { it.song }) },
                enabled = songs.isNotEmpty() && !resolving,
                modifier = Modifier.weight(1f),
            ) {
                Icon(BitChordIcons.Shuffle, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.most_played_shuffle))
            }
        }
        if (onToggleCounting != null || onResetHistory != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PAGE_GUTTER, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onToggleCounting != null) {
                    FilledTonalButton(onClick = onToggleCounting) {
                        Text(
                            stringResource(
                                if (countingPaused) {
                                    Res.string.most_played_resume_counting
                                } else {
                                    Res.string.most_played_pause_counting
                                },
                            ),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (onResetHistory != null) {
                    TextButton(onClick = { confirmingReset = true }) {
                        Text(
                            stringResource(Res.string.most_played_reset),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        when {
            !loaded -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(PAGE_GUTTER),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                }
            }
            songs.isEmpty() -> {
                Text(
                    text = stringResource(Res.string.most_played_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(PAGE_GUTTER),
                )
            }
            else -> {
                val songKeys = remember(songs) {
                    stableOccurrenceKeys(songs) { "most-played-${it.song.videoId}" }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    itemsIndexed(
                        songs,
                        key = { index, _ -> songKeys[index] },
                        contentType = { _, _ -> "most_played_row" },
                    ) { index, entry ->
                        // The whole card is one tap target that plays the
                        // song: no nested click (artist credit included)
                        // may navigate away instead. Only the remove
                        // button and long-press menu act differently.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = PAGE_GUTTER, vertical = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .combinedClickable(
                                    onClick = {
                                        if (!resolving) {
                                            onPlay(songs.map { it.song }, index)
                                        }
                                    },
                                    onLongClick = onSongMenu?.let { menu ->
                                        { menu(entry.song) }
                                    },
                                )
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    Res.string.most_played_rank,
                                    index + 1,
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.width(32.dp),
                            )
                            MostPlayedArt(
                                song = entry.song,
                                modifier = Modifier.size(52.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.song.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = entry.song.artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = "${entry.playCount}×",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        MaterialTheme.colorScheme.secondaryContainer,
                                    )
                                    .padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                            if (resolvingIndex == index) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else if (onRemove != null) {
                                IconButton(
                                    onClick = { pendingRemoval = entry.song },
                                ) {
                                    Icon(
                                        BitChordIcons.Plus,
                                        contentDescription = stringResource(
                                            Res.string.most_played_remove_song,
                                            entry.song.title,
                                        ),
                                        tint = MaterialTheme.colorScheme
                                            .onSurfaceVariant,
                                        modifier = Modifier.rotate(45f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One of the Library's folder rows: the page [item] opens, behind [icon]. */
/** [logo], when set, is drawn in place of [icon] — a service's own mark. */
data class LibraryLink(
    val item: ShelfItem,
    val icon: ImageVector,
    val logo: DrawableResource? = null,
    val count: Int? = null,
)

/**
 * Symmetrical 2x2 Bento Layout for Library Collections:
 * - Row 1: Downloads (left) + Local Music (right) side-by-side
 * - Row 2: Cached songs (left) + My Spotify (right) side-by-side matching Row 1
 * - Below: Any other configured storage connections (WebDAV, SMB, etc.)
 */
@Composable
private fun LibraryLinkList(links: List<LibraryLink>, onClick: (ShelfItem) -> Unit) {
    val downloadsLink = links.find { it.item.browseId == "local:downloads" }
    val localLink = links.find { it.item.browseId == "local:all" }
    val cachedLink = links.find { it.item.browseId == "local:cache" }
    val spotifyLink = links.find { it.item.browseId == "app:spotify" || it.logo != null }
    val otherLinks = links.filter { it != downloadsLink && it != localLink && it != cachedLink && it != spotifyLink }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER)
            .padding(top = 4.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Row 1: Downloads + Local Music side-by-side
        if (downloadsLink != null && localLink != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LibraryBentoCard(
                    link = downloadsLink,
                    accent = MaterialTheme.colorScheme.primary,
                    onClick = { onClick(downloadsLink.item) },
                    modifier = Modifier.weight(1f),
                )
                LibraryBentoCard(
                    link = localLink,
                    accent = Color(0xFF10AC84),
                    onClick = { onClick(localLink.item) },
                    modifier = Modifier.weight(1f),
                )
            }
        } else if (downloadsLink != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LibraryBentoCard(
                    link = downloadsLink,
                    accent = MaterialTheme.colorScheme.primary,
                    onClick = { onClick(downloadsLink.item) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.weight(1f))
            }
        } else if (localLink != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LibraryBentoCard(
                    link = localLink,
                    accent = Color(0xFF10AC84),
                    onClick = { onClick(localLink.item) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.weight(1f))
            }
        }

        // Row 2: Cached Songs + My Spotify side-by-side matching Row 1
        if (cachedLink != null && spotifyLink != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LibraryBentoCard(
                    link = cachedLink,
                    accent = Color(0xFF9B59B6),
                    onClick = { onClick(cachedLink.item) },
                    modifier = Modifier.weight(1f),
                )
                LibraryBentoCard(
                    link = spotifyLink,
                    accent = Color(0xFF1ED760),
                    isSpotify = true,
                    onClick = { onClick(spotifyLink.item) },
                    modifier = Modifier.weight(1f),
                )
            }
        } else if (cachedLink != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LibraryBentoCard(
                    link = cachedLink,
                    accent = Color(0xFF9B59B6),
                    onClick = { onClick(cachedLink.item) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.weight(1f))
            }
        } else if (spotifyLink != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LibraryBentoCard(
                    link = spotifyLink,
                    accent = Color(0xFF1ED760),
                    isSpotify = true,
                    onClick = { onClick(spotifyLink.item) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.weight(1f))
            }
        }

        // Any other storage links (WebDAV, SMB, etc.)
        otherLinks.forEach { link ->
            LibraryGenericLinkCard(
                link = link,
                onClick = { onClick(link.item) },
            )
        }
    }
}

@Composable
private fun LibraryBentoCard(
    link: LibraryLink,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSpotify: Boolean = false,
) {
    val cardShape = RoundedCornerShape(20.dp)

    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val glassOn = LocalLiquidGlassEnabled.current
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant

    val cardBg = Brush.linearGradient(
        listOf(
            surfaceHigh.copy(alpha = if (glassOn) 0.55f else 0.88f),
            accent.copy(alpha = if (glassOn) 0.22f else 0.10f),
            surfaceContainer.copy(alpha = if (glassOn) 0.38f else 0.82f),
        ),
        start = Offset.Zero,
        end = Offset.Infinite,
    )
    val specularBorder = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = 0.24f),
            accent.copy(alpha = 0.35f),
            outlineVariant.copy(alpha = 0.12f),
        ),
        start = Offset.Zero,
        end = Offset.Infinite,
    )

    Box(
        modifier = modifier
            .height(64.dp)
            .clip(cardShape)
            .background(cardBg)
            .border(1.2.dp, specularBorder, cardShape)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                if (isSpotify && link.logo != null) {
                    Icon(
                        painter = painterResource(link.logo),
                        contentDescription = null,
                        tint = Color(0xFF1ED760),
                        modifier = Modifier.size(22.dp),
                    )
                } else if (link.item.browseId == "local:cache") {
                    Icon(
                        imageVector = BitChordIcons.MusicNote,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Icon(
                        imageVector = link.icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = link.item.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = link.item.subtitle.ifBlank { if (isSpotify) "Connected" else "" },
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val badge = link.count?.toString() ?: if (isSpotify) "✓" else "—"
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.13f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = accent,
                )
            }
        }
    }
}

@Composable
private fun LibraryGenericLinkCard(
    link: LibraryLink,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardShape = RoundedCornerShape(18.dp)
    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val glassOn = LocalLiquidGlassEnabled.current
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val primary = MaterialTheme.colorScheme.primary
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val cardBg = Brush.linearGradient(
        listOf(
            surfaceHigh.copy(alpha = if (glassOn) 0.55f else 0.88f),
            surfaceContainer.copy(alpha = if (glassOn) 0.38f else 0.82f),
        ),
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clip(cardShape)
            .background(cardBg)
            .border(0.8.dp, outlineVariant.copy(alpha = 0.25f), cardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(primary.copy(alpha = 0.18f))
                .border(0.8.dp, primary.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = link.icon,
                contentDescription = null,
                tint = primary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Text(
            text = link.item.title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = BitChordIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(20.dp),
        )
    }
}

private val LINK_ICON_SIZE = 24.dp
private val LINK_ICON_GAP = 16.dp

/**
 * The one shelf on this page that can be written to: it leads with the tile
 * that creates a playlist, and holding a card gets rename and delete on top of
 * the queue actions every other shelf's menu offers.
 */
@Composable
private fun PlaylistShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    onNewPlaylist: () -> Unit,
    onImportSpotifyPlaylist: (() -> Unit)? = null,
    onShowAll: () -> Unit,
    pinnedPlaylists: List<String> = emptyList(),
) {
    LibraryGridShelf(
        shelf = shelf,
        onItemClick = onItemClick,
        onItemLongPress = onItemLongPress,
        onShowAll = onShowAll,
        pinnedPlaylists = pinnedPlaylists,
        leadingCard = {
            NewShelfCard(
                icon = BitChordIcons.Plus,
                label = stringResource(Res.string.new_playlist),
                subtitle = stringResource(Res.string.saved_to_youtube_music),
                onClick = onNewPlaylist,
            )
        },
    )
}

/** A Library shelf's preview row never swipes past this many cards. */
private const val LIBRARY_ROW_MAX_ITEMS = 5

/**
 * A Library shelf: a sideways-scrolling row of [SHELF_CARD_WIDTH] cards, the
 * same as every other shelf, but stopped at [LIBRARY_ROW_MAX_ITEMS] rather
 * than left to run the shelf's whole length — with a "Show all" beside the
 * title whenever there's more than that, opening the rest as a
 * vertically-scrolling grid instead. See [LibraryGridPage].
 *
 * [leadingCard], if given, occupies the first slot and counts against that
 * cap — see [PlaylistShelf].
 */
@Composable
internal fun LibraryGridShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    onShowAll: () -> Unit,
    leadingCard: (@Composable () -> Unit)? = null,
    pinnedPlaylists: List<String> = emptyList(),
) {
    val leadingCount = if (leadingCard != null) 1 else 0
    val validItems = remember(shelf.items) { shelf.items.filter { SongContentFilter.isAllowed(it) } }
    val visibleItems = validItems.take((LIBRARY_ROW_MAX_ITEMS - leadingCount).coerceAtLeast(0))
    val itemKeys = remember(visibleItems) {
        stableOccurrenceKeys(visibleItems) {
            it.videoId ?: it.browseId ?: (it.title + it.subtitle.orEmpty())
        }
    }
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onShowAll = onShowAll.takeIf { validItems.size + leadingCount > LIBRARY_ROW_MAX_ITEMS },
        )
        ShelfRow(
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
        ) {
            leadingCard?.let { card -> item(key = "leading", contentType = "leading_card") { card() } }
            itemsIndexed(
                items = visibleItems,
                key = { index, _ -> itemKeys[index] },
                contentType = { _, _ -> "shelf_card" },
            ) { _, item ->
                ShelfCard(
                    item = item,
                    onClick = { onItemClick(item) },
                    onLongPress = { onItemLongPress(item) },
                    isPinned = item.browseId != null && item.browseId in pinnedPlaylists,
                )
            }
        }
    }
}

/**
 * Everything a Library shelf's "Show all" opens onto — the same cards, at the
 * same [libraryGrid] width, run down the screen instead of stopping at one row.
 */
@Composable
fun LibraryGridPage(
    shelf: HomeShelf,
    gridState: LazyGridState,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: (ShelfItem) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onNewPlaylist: (() -> Unit)? = null,
) {
    // Re-read live rather than trusting [shelf] to already be sorted: this page
    // is opened from a snapshot (see `libraryShowAll` in MainActivity), and a
    // pin toggled from this page's own long-press menu must move the card
    // immediately rather than waiting for the row underneath to be revisited.
    val pinnedPlaylists by AppUi.host.pinnedPlaylists.collectAsStateWithLifecycle()
    val librarySort by AppUi.host.librarySort.collectAsStateWithLifecycle()
    // Pinning wins over the default order, but an explicit sort is a stronger,
    // more deliberate signal than a pin and is left to reorder the whole grid,
    // pinned cards included.
    val sortedShelf = remember(shelf, pinnedPlaylists, librarySort) {
        shelf.pinnedFirst(pinnedPlaylists).sortedForLibrary(librarySort)
    }
    val validItems = remember(sortedShelf.items) { sortedShelf.items.filter { SongContentFilter.isAllowed(it) } }
    val itemKeys = remember(validItems) {
        stableOccurrenceKeys(validItems) {
            it.videoId ?: it.browseId ?: (it.title + it.subtitle.orEmpty())
        }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val grid = libraryGrid(maxWidth - PAGE_GUTTER * 2)
        LazyVerticalGrid(
            columns = GridCells.Fixed(grid.columns),
            state = gridState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.padding(horizontal = PAGE_GUTTER),
        ) {
            if (onNewPlaylist != null) {
                item(key = "leading", contentType = "new_playlist_card") {
                    NewShelfCard(
                        icon = BitChordIcons.Plus,
                        label = stringResource(Res.string.new_playlist),
                        subtitle = stringResource(Res.string.saved_to_youtube_music),
                        onClick = onNewPlaylist,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            gridItemsIndexed(
                items = validItems,
                key = { index, _ -> itemKeys[index] },
                contentType = { _, _ -> "shelf_card" },
            ) { _, item ->
                ShelfCard(
                    item = item,
                    onClick = { onItemClick(item) },
                    onLongPress = { onItemLongPress(item) },
                    modifier = Modifier.fillMaxWidth(),
                    isPinned = item.browseId != null && item.browseId in pinnedPlaylists,
                )
            }
        }
    }
}

/**
 * Moves whichever of this shelf's cards are in [pinned] to the front, in the
 * order they were pinned, leaving everything else in its existing order behind
 * them.
 *
 * A no-op on any shelf that isn't Playlists: [pinned] only ever holds playlist
 * browse ids, so an album or artist shelf never has a card that matches.
 */
private fun HomeShelf.pinnedFirst(pinned: List<String>): HomeShelf {
    if (pinned.isEmpty()) return this
    val byId = items.filter { it.browseId != null }.associateBy { it.browseId }
    val pinnedItems = pinned.mapNotNull { byId[it] }
    if (pinnedItems.isEmpty()) return this
    val pinnedSet = pinnedItems.toSet()
    return copy(items = pinnedItems + items.filter { it !in pinnedSet })
}

/**
 * A card's title is all a Library shelf carries, so [LibrarySort.DEFAULT] is
 * the only option that isn't alphabetical — everything else sorts on it.
 */
private fun HomeShelf.sortedForLibrary(sort: LibrarySort): HomeShelf = when (sort) {
    LibrarySort.DEFAULT -> this
    LibrarySort.TITLE_ASC -> copy(items = items.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }))
    LibrarySort.TITLE_DESC -> copy(
        items = items.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.title }),
    )
}

/** The library feed whose cards are the account's own — see [PlaylistShelf]. */
private const val PLAYLISTS = YtMusicRepository.PLAYLISTS_SHELF
