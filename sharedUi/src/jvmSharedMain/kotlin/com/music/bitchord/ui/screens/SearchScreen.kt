package com.music.bitchord.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Surface
import com.music.bitchord.ui.components.contextClick
import com.music.bitchord.ui.components.stableOccurrenceKeys
import androidx.compose.ui.unit.Dp
import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.music.bitchord.ui.components.longPressMenuClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.data.ArtistAvatarCache
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.OfflineSearchGroup
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongContentFilter
import com.music.bitchord.data.model.playingRowMatcher
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.EntityType
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.RowMoreButton
import com.music.bitchord.ui.components.PlayingAccent
import com.music.bitchord.ui.components.ROW_DIVIDER_INSET
import com.music.bitchord.ui.components.SearchField
import com.music.bitchord.ui.components.SongRow
import com.music.bitchord.ui.components.SearchPlayingBars
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.components.songListSkeleton
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import java.util.Locale

@Composable
fun SearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    filter: SearchFilter,
    currentSong: Song?,
    isPlaying: Boolean,
    onFilterChange: (SearchFilter) -> Unit,
    results: UiState<List<SearchResult>>?,
    loadingMore: Boolean,
    onLoadMore: () -> Unit,
    listState: LazyListState,
    scrollResetTrigger: Int,
    focusRequested: Boolean,
    onFocusHandled: () -> Unit,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    onTopResultPlay: (Song) -> Unit,
    onTopResultPlaylist: (Song) -> Unit,
    onBrowseClick: (BrowseItem) -> Unit,
    /**
     * Holding an album or playlist hit rather than tapping it — the same menu
     * the shelves open, so a release found by searching can go on the queue
     * without a trip through its page.
     */
    onBrowseLongPress: ((BrowseItem) -> Unit)? = null,
    history: List<SearchHistoryEntity>,
    suggestions: List<String>,
    typeaheadResults: List<SearchResult>,
    onSubmit: () -> Unit,
    /** Re-runs the visible search after an error; null hides the retry. */
    onRetrySearch: (() -> Unit)? = null,
    onSuggestionClick: (String) -> Unit,
    onHistoryClick: (SearchHistoryEntity) -> Unit,
    onHistoryRemove: (String) -> Unit,
    onHistoryClear: () -> Unit,
    /** Long-press handler for typeahead rows — opens the song actions sheet. */
    onTypeaheadLongPress: ((Song) -> Unit)? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    /**
     * Room above the search field. The phone's frosted bar floats over the top
     * of the tab, so the field has to clear it; the desktop has no such bar.
     */
    topPadding: Dp,
    /**
     * Whether the page draws its own search field. The desktop's sidebar has
     * the one search box the window needs, so the page there is results only.
     */
    showField: Boolean = true,
    /**
     * Whether the page is searching the device's Local Music folder instead of
     * YouTube. The phone's top bar flips this; the desktop never does.
     */
    searchingLibrary: Boolean = false,
    /** Whether the page is showing the enabled addons' combined results; see [addonResults]. */
    searchingAddons: Boolean = false,
    /** The Addons source's tracks for the submitted query; null until one is submitted. */
    addonResults: UiState<List<Song>>? = null,
    /** Words searched in the Addons tab before, newest first; shown while the field is empty. */
    addonHistory: List<String> = emptyList(),
    onAddonHistoryClick: (String) -> Unit = {},
    onAddonHistoryRemove: (String) -> Unit = {},
    onAddonHistoryClear: () -> Unit = {},
    /** The Library source's tracks for [query]; null while nothing is typed. */
    libraryResults: UiState<List<Song>>? = null,
    /** Files on the device are a running order to play through, not a station seed. */
    onLibrarySongClick: (List<Song>, Int) -> Unit = onSongClick,
    /**
     * Offline Mode's answer: this device's own tracks, grouped by the folder
     * each was found in. Non-null only for a submitted query — typing still
     * gets the suggestion list, which offline is made of the same files.
     */
    offlineResults: UiState<List<OfflineSearchGroup>>? = null,
    /** Read above the groups, so the page can say where the answers came from. */
    offlineHint: String = "",
    /** A device file plays as the running order of its own group. */
    onOfflineSongClick: (List<Song>, Int) -> Unit = onLibrarySongClick,
    /** Whether the app is currently in Offline Mode. */
    isOffline: Boolean = false,
    /**
     * The YouTube / Library switcher, full width at the head of the page. Up
     * only while the field is empty: once something is typed the page is
     * about the results, and the switcher would just push them down.
     */
    sourceSwitcher: (@Composable () -> Unit)? = null,
) {
    var selectedProviderFilter: String? by remember { mutableStateOf(null) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    // Tapping the search tab from the nav bar sets focusRequested;
    // respond by focusing the field and opening the keyboard.
    LaunchedEffect(focusRequested, showField) {
        if (focusRequested && showField) {
            kotlinx.coroutines.delay(50)
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
            onFocusHandled()
        }
    }
    // Search keeps one list state while its contents change. Reset it for each
    // new request so choosing a recent search cannot inherit the history's
    // previous scroll position (or a previous result page's position).
    LaunchedEffect(scrollResetTrigger) {
        if (scrollResetTrigger > 0) listState.scrollToItem(0)
    }
    // A non-empty suggestion list means the field is mid-edit — see
    // MainViewModel.suggestions. Nothing below it is worth showing while it is
    // up: the results are for whatever was searched before this edit began,
    // and so are the filter tabs above them.
    val suggesting = suggestions.isNotEmpty() && !searchingLibrary && !searchingAddons
    // Live media results arrive from the parallel typeahead pipeline; show
    // them only while the user is still typing (suggestions visible), so they
    // appear as a dropdown beneath the text completions rather than floating
    // after the search has committed.
    val showTypeahead = typeaheadResults.isNotEmpty() && suggesting
    LaunchedEffect(listState, results, loadingMore, searchingLibrary, searchingAddons) {
        if (results !is UiState.Success || searchingLibrary || searchingAddons) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
        }.collect { (lastVisible, total) ->
            if (!loadingMore && total > 0 && lastVisible >= total - 4) onLoadMore()
        }
    }
    // Builder prep cached on result-list identity: the LazyColumn DSL
    // below re-runs on every recomposition (playback state included),
    // and filtering, sectioning, occurrence keys and the playing-row
    // matcher are all O(n) over the result set. Identity, not
    // remember(results): equality would walk every row on every
    // recomposition to decide nothing changed.
    val prep = remember { SearchPrepCache() }
    val preparedResults = prep.results(results, filter, currentSong)
    val preparedLibrary = prep.library(
        if (searchingAddons) addonResults else libraryResults,
        searchingAddons,
        selectedProviderFilter,
        currentSong,
    )
    val preparedOffline = prep.offline(offlineResults, currentSong)
    val preparedTypeahead = prep.typeahead(typeaheadResults, currentSong)
    Column(modifier = modifier.fillMaxSize()) {
        // Search field and filter tabs stay fixed at the top, outside the
        // scrolling list, so they're always reachable rather than scrolling
        // away with the results or recent searches beneath them.
        // The FrostedTopBar is visible on this tab (showing "Search"), so we
        // clear it fully — status bar inset + bar height + breathing gap — so
        // the search field sits cleanly below the bar instead of overlapping it.
        Column(modifier = Modifier.padding(top = topPadding)) {
            if (showField) {
                SearchField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSubmit = onSubmit,
                    focusRequester = focusRequester,
                    placeholder = if (searchingLibrary) {
                        stringResource(Res.string.search_library_hint)
                    } else if (searchingAddons) {
                        stringResource(Res.string.search_addons_hint)
                    } else {
                        stringResource(Res.string.search_hint)
                    },
                    modifier = Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 4.dp),
                )
            }
            if (sourceSwitcher != null && !isOffline) {
                AnimatedVisibility(
                    visible = query.isEmpty(),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Box(Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER, bottom = 4.dp)) {
                        sourceSwitcher()
                    }
                }
            }
            // The filters only mean something once there is a result set to narrow;
            // they stay up for an empty or failed search too, or picking a filter
            // that finds nothing would take away the control needed to leave it.
            // They are YouTube's categories, so the Library source has none.
            if (results != null && !suggesting && !searchingLibrary && !searchingAddons && !isOffline) {
                SearchFilterTabs(filter = filter, onFilterChange = onFilterChange)
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
        ) {
            when {
                isOffline && query.isBlank() -> {
                    if (history.isEmpty()) {
                        item { MessageState(stringResource(Res.string.search_empty)) }
                    } else {
                        recentSearches(
                            history = history,
                            currentSong = currentSong,
                            isPlaying = isPlaying,
                            onClick = onHistoryClick,
                            onRemove = onHistoryRemove,
                            onClear = onHistoryClear,
                        )
                    }
                }
                // Completions come first: a field mid-edit is being typed in, and
                // whatever page sits under it belongs to the query before this
                // edit began. [suggesting] is false on the Library and Addons
                // sources, so this and the next two arms never compete.
                suggesting -> {
                    searchSuggestions(
                        suggestions = suggestions,
                        // Picking one is done typing, so the keyboard comes down
                        // with it and the results get the whole screen.
                        onClick = { term ->
                            onSuggestionClick(term)
                            focusManager.clearFocus()
                        },
                        onFill = onQueryChange,
                    )
                    if (showTypeahead) {
                        searchTypeaheadDropdown(
                            prepared = preparedTypeahead,
                            onSongClick = { song -> onTopResultPlay(song) },
                            onSongLongPress = onTypeaheadLongPress,
                            onBrowseClick = { item ->
                                onBrowseClick(item)
                            },
                            isPlaying = isPlaying,
                        )
                    }
                }
                isOffline || offlineResults != null -> {
                    if (offlineResults != null) {
                        offlineSearchResults(
                            state = offlineResults,
                            prepared = preparedOffline,
                            hint = offlineHint,
                            isPlaying = isPlaying,
                            onSongClick = onOfflineSongClick,
                            onSongLongPress = onSongLongPress,
                            onSongSwipe = onSongSwipe,
                        )
                    } else {
                        songListSkeleton(keyPrefix = "skeleton:search:offline")
                    }
                }
                searchingLibrary || searchingAddons -> librarySearchResults(
                    query = query.trim(),
                    results = if (searchingAddons) addonResults else libraryResults,
                    addons = searchingAddons,
                    addonHistory = addonHistory,
                    onAddonHistoryClick = onAddonHistoryClick,
                    onAddonHistoryRemove = onAddonHistoryRemove,
                    onAddonHistoryClear = onAddonHistoryClear,
                    selectedFilter = selectedProviderFilter,
                    onSelectFilter = { selectedProviderFilter = it },
                    prepared = preparedLibrary,
                    isPlaying = isPlaying,
                    onSongClick = onLibrarySongClick,
                    onSongLongPress = onSongLongPress,
                    onSongSwipe = onSongSwipe,
                )
                results == null -> if (history.isEmpty()) {
                    item { MessageState(stringResource(Res.string.search_empty)) }
                } else {
                    recentSearches(
                        history = history,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        onClick = onHistoryClick,
                        onRemove = onHistoryRemove,
                        onClear = onHistoryClear,
                    )
                }
                results is UiState.Loading -> songListSkeleton(circular = filter == SearchFilter.ARTISTS)
                results is UiState.Error -> item {
                    MessageState(
                        results.message,
                        actionLabel = onRetrySearch?.let { stringResource(Res.string.retry) },
                        onAction = onRetrySearch,
                    )
                }
                results is UiState.Success -> {
                    val prepared = preparedResults
                    val tracks = prepared?.tracks.orEmpty()
                    val isCurrentRow = prepared?.isCurrentRow ?: { false }
                    val topResult = prepared?.topResult
                    if (filter == SearchFilter.ALL && topResult != null) {
                        item(key = "search:top-result:${topResult.song.videoId}") {
                            TopResultCard(
                                song = topResult.song,
                                onPlay = { onTopResultPlay(topResult.song) },
                                onPlaylist = { onTopResultPlaylist(topResult.song) },
                                onLongPress = { onSongLongPress(topResult.song) },
                            )
                        }
                    }
                    prepared?.sections.orEmpty().forEach { section ->
                        section.title?.let { title ->
                            item(key = "search-section:$title") {
                                Text(
                                    text = title,
                                    modifier = Modifier.padding(
                                        start = PAGE_GUTTER,
                                        end = PAGE_GUTTER,
                                        top = 16.dp,
                                        bottom = 6.dp,
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        itemsIndexed(
                            items = section.rows,
                            key = { index, _ -> section.keys[index] },
                            contentType = { _, row ->
                                when (row) {
                                    is SearchResult.TopTrack -> "top_track"
                                    is SearchResult.Track -> "track"
                                    is SearchResult.Browse -> "browse"
                                }
                            },
                        ) { index, row ->
                            when (row) {
                                is SearchResult.TopTrack -> Unit
                                is SearchResult.Track -> SongRow(
                                    song = row.song,
                                    onClick = {
                                        onSongClick(tracks, prepared?.trackIndex?.get(row.song) ?: 0)
                                    },
                                    onLongPress = { onSongLongPress(row.song) },
                                    onSwipeToQueue = { onSongSwipe(row.song) },
                                    isCurrent = isCurrentRow(row.song),
                                    isPlaying = isPlaying && isCurrentRow(row.song),
                                    searchPlayingStyle = true,
                                    activeTint = PlayingAccent,
                                )
                                is SearchResult.Browse -> BrowseRow(
                                    item = row.item,
                                    onClick = { onBrowseClick(row.item) },
                                    onLongPress = onBrowseLongPress?.let { { it(row.item) } },
                                )
                            }
                            if (index < section.rows.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                )
                            }
                        }
                    }
                    if (loadingMore) {
                        songListSkeleton(
                            count = 3,
                            keyPrefix = "skeleton:search:more",
                            circular = filter == SearchFilter.ARTISTS,
                        )
                    }
                }
            }
        }
    }
}

private class SearchSection(
    val title: String?,
    val rows: List<SearchResult>,
    val keys: List<String>,
)

/** The unfiltered page is useful only when its mixed result types are readable at a glance. */
private fun searchSection(title: String?, rows: List<SearchResult>): SearchSection =
    SearchSection(
        title,
        rows,
        stableOccurrenceKeys(rows) { row ->
            when (row) {
                is SearchResult.TopTrack -> "top_${row.song.videoId}"
                is SearchResult.Track -> "track_${row.song.videoId}"
                is SearchResult.Browse -> "browse_${row.item.browseId}"
            }
        },
    )

private fun searchSections(rows: List<SearchResult>, filter: SearchFilter): List<SearchSection> {
    if (filter != SearchFilter.ALL) return listOf(searchSection(null, rows))
    return listOf(
        searchSection("Songs", rows.filterIsInstance<SearchResult.Track>()),
        searchSection("Artists", rows.filterIsInstance<SearchResult.Browse>().filter { it.item.type == BrowseType.ARTIST }),
        searchSection("Albums", rows.filterIsInstance<SearchResult.Browse>().filter { it.item.type == BrowseType.ALBUM }),
        searchSection("Playlists", rows.filterIsInstance<SearchResult.Browse>().filter { it.item.type == BrowseType.PLAYLIST }),
        searchSection("More", rows.filterIsInstance<SearchResult.Browse>().filter { it.item.type == BrowseType.OTHER }),
    ).filter { it.rows.isNotEmpty() }
}

/**
 * The Library source's page: the Local Music folder's tracks that match, as
 * plain song rows. An artist or album hit needs no row of its own — every
 * track under that name matches too, so they are already here.
 */
private fun LazyListScope.librarySearchResults(
    query: String,
    results: UiState<List<Song>>?,
    addons: Boolean,
    addonHistory: List<String>,
    onAddonHistoryClick: (String) -> Unit,
    onAddonHistoryRemove: (String) -> Unit,
    onAddonHistoryClear: () -> Unit,
    selectedFilter: String? = null,
    onSelectFilter: (String?) -> Unit = {},
    prepared: PreparedTrackList?,
    isPlaying: Boolean,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
) {
    if (addons) {
        item(key = "lossless_sources_shelf") {
            LosslessSourcesShelf(
                selectedFilter = selectedFilter,
                onSelectFilter = onSelectFilter,
            )
        }
    }
    when (results) {
        null -> if (addons && query.isEmpty() && addonHistory.isNotEmpty()) {
            recentAddonSearches(addonHistory, onAddonHistoryClick, onAddonHistoryRemove, onAddonHistoryClear)
        } else item(key = "library:empty") {
            MessageState(
                stringResource(if (addons) Res.string.search_addons_empty else Res.string.search_library_empty),
            )
        }
        UiState.Loading -> songListSkeleton(keyPrefix = "skeleton:search:library")
        is UiState.Error -> item(key = "library:error") { MessageState(results.message) }
        is UiState.Success -> {
            val tracks = prepared?.tracks.orEmpty()
            if (tracks.isEmpty()) {
                item(key = "library:no-match") {
                    MessageState(
                        if (addons && selectedFilter != null) {
                            "No results from $selectedFilter for \"$query\""
                        } else if (addons) {
                            stringResource(Res.string.search_addons_no_results, query)
                        } else {
                            stringResource(Res.string.search_library_no_results, query)
                        },
                    )
                }
            } else {
                val isCurrentRow = prepared?.isCurrentRow ?: { false }
                val trackKeys = prepared?.keys.orEmpty()
                itemsIndexed(
                    items = tracks,
                    key = { index, _ -> trackKeys[index] },
                    contentType = { _, _ -> "track" },
                ) { index, song ->
                    SongRow(
                        song = song,
                        onClick = { onSongClick(tracks, index) },
                        onLongPress = { onSongLongPress(song) },
                        onSwipeToQueue = { onSongSwipe(song) },
                        isCurrent = isCurrentRow(song),
                        isPlaying = isPlaying && isCurrentRow(song),
                        searchPlayingStyle = true,
                        activeTint = PlayingAccent,
                        showSourceQuality = addons,
                    )
                    if (index < tracks.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LosslessSourcesShelf(
    selectedFilter: String? = null,
    onSelectFilter: (String?) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Lossless Sources",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "• Parallel bit-exact resolution",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LosslessProviderChip(
                name = "All",
                badge = "Combined",
                isSelected = selectedFilter == null,
                onClick = { onSelectFilter(null) },
            )
            LosslessProviderChip(
                name = "JioSaavn",
                badge = "320kbps",
                isSelected = selectedFilter == "JioSaavn",
                onClick = { onSelectFilter(if (selectedFilter == "JioSaavn") null else "JioSaavn") },
            )
            LosslessProviderChip(
                name = "SoundCloud",
                badge = "HQ Stream",
                isSelected = selectedFilter == "SoundCloud",
                onClick = { onSelectFilter(if (selectedFilter == "SoundCloud") null else "SoundCloud") },
            )
            LosslessProviderChip(
                name = "Jamendo",
                badge = "Indie FLAC",
                isSelected = selectedFilter == "Jamendo",
                onClick = { onSelectFilter(if (selectedFilter == "Jamendo") null else "Jamendo") },
            )
            LosslessProviderChip(
                name = "Archive.org",
                badge = "FLAC",
                isSelected = selectedFilter == "Archive.org",
                onClick = { onSelectFilter(if (selectedFilter == "Archive.org") null else "Archive.org") },
            )
            LosslessProviderChip(
                name = "Add-ons",
                badge = "Hi-Res",
                isSelected = selectedFilter == "Add-ons",
                onClick = { onSelectFilter(if (selectedFilter == "Add-ons") null else "Add-ons") },
            )
        }
    }
}

@Composable
private fun LosslessProviderChip(
    name: String,
    badge: String,
    isSelected: Boolean = false,
    onClick: () -> Unit = {},
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
        border = BorderStroke(
            1.dp,
            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
        ),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                ),
                color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * Offline Mode's page: the device's own tracks, in a block per folder they were
 * found in. YouTube's filters have nothing to narrow here — an on-device file is
 * not an album, an artist or a playlist result, it is a track — so the groups
 * are the whole of it, and an empty search says so in one line.
 */
private fun LazyListScope.offlineSearchResults(
    state: UiState<List<OfflineSearchGroup>>,
    prepared: List<PreparedOfflineGroup>,
    hint: String,
    isPlaying: Boolean,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
) {
    when (state) {
        UiState.Loading -> songListSkeleton(keyPrefix = "skeleton:search:offline")
        is UiState.Error -> item(key = "offline:no-match") { MessageState(state.message) }
        is UiState.Success -> {
            if (hint.isNotEmpty()) {
                item(key = "offline:hint") {
                    Text(
                        text = hint,
                        modifier = Modifier.padding(
                            start = PAGE_GUTTER,
                            end = PAGE_GUTTER,
                            top = 12.dp,
                            bottom = 4.dp,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            prepared.forEach { group ->
                val tracks = group.tracks
                if (tracks.isEmpty()) return@forEach
                val isCurrentRow = group.isCurrentRow
                item(key = "offline-group:${group.label}") {
                    Text(
                        text = group.label,
                        modifier = Modifier.padding(
                            start = PAGE_GUTTER,
                            end = PAGE_GUTTER,
                            top = 16.dp,
                            bottom = 6.dp,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                itemsIndexed(
                    items = tracks,
                    key = { index, _ -> group.keys[index] },
                    contentType = { _, _ -> "track" },
                ) { index, song ->
                    SongRow(
                        song = song,
                        onClick = { onSongClick(tracks, index) },
                        onLongPress = { onSongLongPress(song) },
                        onSwipeToQueue = { onSongSwipe(song) },
                        isCurrent = isCurrentRow(song),
                        isPlaying = isPlaying && isCurrentRow(song),
                        searchPlayingStyle = true,
                        activeTint = PlayingAccent,
                    )
                    if (index < tracks.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }
        }
    }
}

/** The All response carries its highest-confidence music hit as a promoted card. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopResultCard(
    song: Song,
    onPlay: () -> Unit,
    onPlaylist: () -> Unit,
    onLongPress: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = PAGE_GUTTER, end = PAGE_GUTTER, top = 18.dp, bottom = 8.dp)
            .longPressMenuClickable(onClick = onPlay, onLongClick = onLongPress)
            .contextClick(onLongPress),
    ) {
        Text(
            text = "Top result",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = song.thumbnailUrl?.artworkAt(ROW_ART_PX),
                contentDescription = null,
                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RowMoreButton(
                onClick = onLongPress,
                tint = MaterialTheme.colorScheme.onSurface,
                iconSize = 24.dp,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onPlay,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(Res.string.play))
            }
            OutlinedButton(
                onClick = onPlaylist,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            ) {
                Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(Res.string.playlist_action))
            }
        }
    }
}

/**
 * What YouTube would complete the half-typed query to, in place of the results
 * while it is being typed.
 *
 * The first row is the text as typed, put there by the view model rather than
 * taken from YouTube's answer, so running exactly what was asked for is always
 * the nearest row to the keyboard rather than something the thumb has to aim
 * past.
 */
private fun LazyListScope.searchSuggestions(
    suggestions: List<String>,
    onClick: (String) -> Unit,
    onFill: (String) -> Unit,
) {
    // This is a list-level inset rather than padding hidden inside the first
    // row. It keeps the gap under the field stable even when that row changes
    // its text or icon treatment.
    item(key = "suggestions:top-inset") { Spacer(Modifier.height(8.dp)) }
    // Skip the echo of the typed text (element 0) — it's already visible in
    // the search field itself — and cap at N so the list stays compact above
    // the playable-media cards.
    val shownSuggestions = suggestions.drop(1).take(3)
    val suggestionKeys = stableOccurrenceKeys(shownSuggestions) { "suggest:$it" }
    itemsIndexed(
        items = shownSuggestions,
        key = { index, _ -> suggestionKeys[index] },
        contentType = { _, _ -> "suggestion" },
    ) { _, term ->
        SuggestionRow(
            term = term,
            isQueryAction = false,
            onFill = { onFill(term) },
            onClick = { onClick(term) },
        )
    }
}

/**
 * One typeahead row: tap the text to search it, or the arrow to put it in the
 * field and carry on typing — the pair YouTube, Google and every mobile
 * keyboard's own suggestion strip use, and the reason a longer completion
 * isn't a dead end when it's only nearly right.
 */
@Composable
private fun SuggestionRow(
    term: String,
    isQueryAction: Boolean,
    onFill: (() -> Unit)?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                start = PAGE_GUTTER,
                end = 8.dp,
                top = 6.dp,
                bottom = 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(16.dp))
        Text(
            // The first row is the deliberate action to search the exact text
            // in the field, not a server-provided completion. Naming it makes
            // the otherwise duplicated wording read as intentional.
            text = if (isQueryAction) """${stringResource(Res.string.search)} "$term"""" else term,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onFill != null) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.NorthWest,
                    contentDescription = stringResource(Res.string.recent_search_edit, term),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            // Match the arrow button's full touch target, not only its width.
            // A width-only spacer made the first row shorter than the ones
            // below, so its vertical rhythm looked visibly uneven.
            Spacer(Modifier.size(40.dp))
        }
    }
}

/**
 * Hybrid dropdown shown beneath text suggestions while typing: a horizontal
 * divider, then live media rows (cover art + title + subtitle) that play on
 * tap and open the song menu on long-press.
 */
private fun LazyListScope.searchTypeaheadDropdown(
    prepared: PreparedTypeahead,
    onSongClick: (Song) -> Unit,
    onSongLongPress: ((Song) -> Unit)?,
    onBrowseClick: (BrowseItem) -> Unit,
    isPlaying: Boolean,
) {
    val validTypeahead = prepared.rows
    if (validTypeahead.isEmpty()) return
    val isCurrentRow = prepared.isCurrentRow
    item(key = "typeahead:divider") {
        HorizontalDivider(
            modifier = Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
        )
    }
    itemsIndexed(
        items = validTypeahead,
        key = { index, _ -> prepared.keys[index] },
        contentType = { _, result ->
            when (result) {
                is SearchResult.Track -> "typeahead_track"
                is SearchResult.Browse -> "typeahead_browse"
                is SearchResult.TopTrack -> "typeahead_top"
            }
        },
    ) { _, result ->
        when (result) {
            is SearchResult.Track -> TypeaheadSongRow(
                song = result.song,
                onClick = { onSongClick(result.song) },
                onLongPress = onSongLongPress?.let { { it(result.song) } },
                isCurrent = isCurrentRow(result.song),
                isPlaying = isPlaying && isCurrentRow(result.song),
            )
            is SearchResult.Browse -> BrowseRow(
                item = result.item,
                onClick = { onBrowseClick(result.item) },
                onLongPress = onSongLongPress?.let { { /* browse long-press not applicable */ } },
            )
            is SearchResult.TopTrack -> TypeaheadSongRow(
                song = result.song,
                onClick = { onSongClick(result.song) },
                onLongPress = onSongLongPress?.let { { it(result.song) } },
                isCurrent = isCurrentRow(result.song),
                isPlaying = isPlaying && isCurrentRow(result.song),
            )
        }
    }
}

/**
 * A single media row inside the typeahead dropdown: 52dp cover art, title,
 * and artist/album subtitle. Tap plays the track; long-press opens the menu.
 */
@Composable
private fun TypeaheadSongRow(
    song: Song,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.dp)) {
            AsyncImage(
                model = song.artworkAt(ROW_ART_PX),
                contentDescription = null,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .thumbnailBorder(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            if (isCurrent && isPlaying) SearchPlayingBars(Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) PlayingAccent else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = listOfNotNull(song.artist).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * What was searched for before, shown in place of the results while the field
 * is empty — the same spot Spotify and Apple Music put it, and the reason the
 * blank search page isn't just a sentence any more.
 */
private fun LazyListScope.recentSearches(
    history: List<SearchHistoryEntity>,
    currentSong: Song?,
    isPlaying: Boolean,
    onClick: (SearchHistoryEntity) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    item(key = "recent:header") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.recent_searches),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(Res.string.clear),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
    val historyKeys = stableOccurrenceKeys(history) { "recent:${it.entityType}:${it.id}" }
    itemsIndexed(
        items = history,
        key = { index, _ -> historyKeys[index] },
        contentType = { _, _ -> "recent_entity" },
    ) { _, entity ->
        RecentSearchEntityRow(
            entity = entity,
            isCurrent = entity.entityType == EntityType.TRACK && entity.id == currentSong?.videoId,
            isPlaying = isPlaying,
            onClick = { onClick(entity) },
            onRemove = { onRemove(entity.id) },
        )
    }
}

/** The Addons tab's recents: just the words that were searched, no song behind them. */
private fun LazyListScope.recentAddonSearches(
    history: List<String>,
    onClick: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    item(key = "addon-recent:header") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.recent_searches),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(Res.string.clear),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
    val historyKeys = stableOccurrenceKeys(history) { "addon-recent:$it" }
    itemsIndexed(
        items = history,
        key = { index, _ -> historyKeys[index] },
        contentType = { _, _ -> "recent_addon" },
    ) { _, term ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onClick(term) }
                .padding(start = PAGE_GUTTER, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = term,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable { onRemove(term) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.recent_search_remove, term),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Spotify-style entity row: square thumbnail, bold title, subtitle with type,
 * and a removal button. Tapping navigates to the entity or plays it directly.
 */
@Composable
private fun RecentSearchEntityRow(
    entity: SearchHistoryEntity,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = PAGE_GUTTER, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.dp)) {
            AsyncImage(
                model = entity.artworkUrl,
                contentDescription = null,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .thumbnailBorder(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            if (isCurrent && isPlaying) {
                SearchPlayingBars(Modifier.align(Alignment.Center))
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = entity.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) PlayingAccent else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = entity.subtitle.ifBlank { entity.entityType.name.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase(Locale.ROOT) } },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = stringResource(Res.string.recent_search_remove, entity.title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowseRow(item: BrowseItem, onClick: () -> Unit, onLongPress: (() -> Unit)? = null) {
    val isArtist = item.type == BrowseType.ARTIST
    val avatarRevision by ArtistAvatarCache.revision.collectAsStateWithLifecycle()
    val officialPortrait = remember(item.title, avatarRevision, isArtist) {
        if (isArtist) ArtistAvatarCache.get(item.title) else null
    }
    LaunchedEffect(item.title, isArtist) {
        if (isArtist && officialPortrait == null) {
            ArtistAvatarCache.resolveInBackground(item.title)
        }
    }
    val rowModel = remember(item.thumbnailUrl, officialPortrait) {
        officialPortrait ?: item.thumbnailUrl.artworkAt(ROW_ART_PX)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = rowModel,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(
                    if (isArtist) CircleShape
                    else RoundedCornerShape(8.dp),
                )
                .thumbnailBorder(
                    if (isArtist) CircleShape
                    else RoundedCornerShape(8.dp),
                )
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = item.subtitle.ifBlank { item.type.name.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase(Locale.ROOT) } },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Filter pills rather than a tab row: squarish rounded rectangles, the selected
 * one inverted. They scroll horizontally so a long label set never squeezes the
 * text, and the gutter padding sits inside the scroll so it scrolls with them.
 */
@Composable
private fun SearchFilterTabs(filter: SearchFilter, onFilterChange: (SearchFilter) -> Unit) {
    val haptics = rememberHaptics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchFilter.entries.forEach { entry ->
            val selected = entry == filter
            Box(
                modifier = Modifier
                    .clip(FILTER_PILL_SHAPE)
                    .background(
                        if (selected) MaterialTheme.colorScheme.onBackground
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )
                    // Only the pill that isn't already selected has anything to
                    // report — re-tapping the current filter changes nothing, so
                    // buzzing for it would be feedback for a no-op.
                    .clickable {
                        if (!selected) haptics.play(Haptic.Select)
                        onFilterChange(entry)
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = entry.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) MaterialTheme.colorScheme.background
                    else MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Rounded, but well short of a capsule — the corner reads as a cut, not a curve. */
private val FILTER_PILL_SHAPE = RoundedCornerShape(12.dp)

/** One prepared result set for the main search list; see [SearchPrepCache]. */
private class PreparedSearchResults(
    val tracks: List<Song>,
    val topResult: SearchResult.TopTrack?,
    val sections: List<SearchSection>,
    /** First index of each track in [tracks], for row taps. */
    val trackIndex: Map<Song, Int>,
    val isCurrentRow: (Song) -> Boolean,
)

private class PreparedTrackList(
    val tracks: List<Song>,
    val keys: List<String>,
    val isCurrentRow: (Song) -> Boolean,
)

private class PreparedOfflineGroup(
    val label: String,
    val tracks: List<Song>,
    val keys: List<String>,
    val isCurrentRow: (Song) -> Boolean,
)

private class PreparedTypeahead(
    val rows: List<SearchResult>,
    val keys: List<String>,
    val isCurrentRow: (Song) -> Boolean,
)

/**
 * Identity-keyed builder prep for [SearchScreen]: each prepared set is
 * rebuilt only when its input list instance (or filter/current song)
 * changes, never per recomposition. Main thread only.
 */
private class SearchPrepCache {
    private var resultsRows: List<SearchResult>? = null
    private var resultsFilter: SearchFilter? = null
    private var resultsCurrent: Song? = null
    private var preparedResults: PreparedSearchResults? = null

    fun results(
        results: UiState<List<SearchResult>>?,
        filter: SearchFilter,
        currentSong: Song?,
    ): PreparedSearchResults? {
        val rows = (results as? UiState.Success)?.data
        if (rows == null) {
            resultsRows = null
            preparedResults = null
            return null
        }
        if (resultsRows === rows && resultsFilter == filter && resultsCurrent == currentSong) {
            return preparedResults
        }
        val validRows = rows.filter { row ->
            when (row) {
                is SearchResult.TopTrack -> SongContentFilter.isAllowed(row.song)
                is SearchResult.Track -> SongContentFilter.isAllowed(row.song)
                is SearchResult.Browse -> SongContentFilter.isAllowed(row.item)
            }
        }
        val tracks = validRows.mapNotNull { row ->
            when (row) {
                is SearchResult.TopTrack -> row.song
                is SearchResult.Track -> row.song
                is SearchResult.Browse -> null
            }
        }
        val trackIndex = HashMap<Song, Int>(tracks.size)
        tracks.forEachIndexed { index, song ->
            if (!trackIndex.containsKey(song)) trackIndex[song] = index
        }
        val prepared = PreparedSearchResults(
            tracks = tracks,
            topResult = validRows.filterIsInstance<SearchResult.TopTrack>().firstOrNull(),
            sections = searchSections(validRows, filter),
            trackIndex = trackIndex,
            isCurrentRow = playingRowMatcher(tracks, currentSong),
        )
        resultsRows = rows
        resultsFilter = filter
        resultsCurrent = currentSong
        preparedResults = prepared
        return prepared
    }

    private var libraryRows: List<Song>? = null
    private var libraryAddons: Boolean? = null
    private var libraryFilter: String? = null
    private var libraryCurrent: Song? = null
    private var preparedLibrary: PreparedTrackList? = null

    fun library(
        results: UiState<List<Song>>?,
        addons: Boolean,
        selectedFilter: String?,
        currentSong: Song?,
    ): PreparedTrackList? {
        val rows = (results as? UiState.Success)?.data
        if (rows == null) {
            libraryRows = null
            preparedLibrary = null
            return null
        }
        if (libraryRows === rows && libraryAddons == addons &&
            libraryFilter == selectedFilter && libraryCurrent == currentSong
        ) {
            return preparedLibrary
        }
        val rawTracks = rows.filter { SongContentFilter.isAllowed(it) }
        val tracks = if (addons && selectedFilter != null) {
            rawTracks.filter { song ->
                when (selectedFilter) {
                    "JioSaavn" -> song.playbackSource.equals("JioSaavn", ignoreCase = true) || song.sourceQuality == "HIGH"
                    "SoundCloud" -> song.playbackSource.equals("SoundCloud", ignoreCase = true)
                    "Jamendo" -> song.playbackSource.equals("Jamendo", ignoreCase = true)
                    "Archive.org" -> song.playbackSource.equals("Archive.org", ignoreCase = true)
                    "Add-ons" -> !song.playbackSource.equals("JioSaavn", ignoreCase = true) &&
                        !song.playbackSource.equals("SoundCloud", ignoreCase = true) &&
                        !song.playbackSource.equals("Jamendo", ignoreCase = true) &&
                        !song.playbackSource.equals("Archive.org", ignoreCase = true)
                    else -> true
                }
            }
        } else {
            rawTracks
        }
        val prepared = PreparedTrackList(
            tracks = tracks,
            keys = stableOccurrenceKeys(tracks) {
                "${if (addons) "addon" else "library"}_${it.videoId}"
            },
            isCurrentRow = playingRowMatcher(tracks, currentSong),
        )
        libraryRows = rows
        libraryAddons = addons
        libraryFilter = selectedFilter
        libraryCurrent = currentSong
        preparedLibrary = prepared
        return prepared
    }

    private var offlineGroups: List<OfflineSearchGroup>? = null
    private var offlineCurrent: Song? = null
    private var preparedOffline: List<PreparedOfflineGroup> = emptyList()

    fun offline(
        state: UiState<List<OfflineSearchGroup>>?,
        currentSong: Song?,
    ): List<PreparedOfflineGroup> {
        val groups = (state as? UiState.Success)?.data
        if (groups == null) {
            offlineGroups = null
            preparedOffline = emptyList()
            return preparedOffline
        }
        if (offlineGroups === groups && offlineCurrent == currentSong) {
            return preparedOffline
        }
        val prepared = groups.map { group ->
            val tracks = group.songs.filter { SongContentFilter.isAllowed(it) }
            PreparedOfflineGroup(
                label = group.label,
                tracks = tracks,
                keys = stableOccurrenceKeys(tracks) {
                    "offline_${group.label}_${it.videoId}"
                },
                isCurrentRow = playingRowMatcher(tracks, currentSong),
            )
        }
        offlineGroups = groups
        offlineCurrent = currentSong
        preparedOffline = prepared
        return prepared
    }

    private var typeaheadRows: List<SearchResult>? = null
    private var typeaheadCurrent: Song? = null
    private var preparedTypeahead: PreparedTypeahead? = null

    fun typeahead(
        typeaheadResults: List<SearchResult>,
        currentSong: Song?,
    ): PreparedTypeahead {
        if (typeaheadRows === typeaheadResults && typeaheadCurrent == currentSong) {
            preparedTypeahead?.let { return it }
        }
        val valid = typeaheadResults.filter { result ->
            when (result) {
                is SearchResult.Track -> SongContentFilter.isAllowed(result.song)
                is SearchResult.TopTrack -> SongContentFilter.isAllowed(result.song)
                is SearchResult.Browse -> SongContentFilter.isAllowed(result.item)
            }
        }
        val prepared = PreparedTypeahead(
            rows = valid,
            keys = stableOccurrenceKeys(valid) { result ->
                when (result) {
                    is SearchResult.Track -> "ta:track:${result.song.videoId}"
                    is SearchResult.Browse -> "ta:browse:${result.item.browseId}"
                    is SearchResult.TopTrack -> "ta:top:${result.song.videoId}"
                }
            },
            isCurrentRow = playingRowMatcher(
                valid.mapNotNull {
                    (it as? SearchResult.Track)?.song ?: (it as? SearchResult.TopTrack)?.song
                },
                currentSong,
            ),
        )
        typeaheadRows = typeaheadResults
        typeaheadCurrent = currentSong
        preparedTypeahead = prepared
        return prepared
    }
}
