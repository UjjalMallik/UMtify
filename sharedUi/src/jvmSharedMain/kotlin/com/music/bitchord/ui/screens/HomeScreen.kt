package com.music.bitchord.ui.screens

import androidx.compose.material3.surfaceColorAtElevation
import com.music.bitchord.ui.rememberIsForeground

import com.music.bitchord.ui.components.contextClick
import com.music.bitchord.ui.components.stableOccurrenceKeys
import com.music.bitchord.ui.AppUi
import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import com.music.bitchord.ui.components.longPressMenuClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import com.music.bitchord.ui.components.ShelfRow
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.zIndex
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import com.music.bitchord.ui.icons.BitChordIcons
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.components.DefaultCoverTile
import com.music.bitchord.ui.components.FailedArtworkCache
import com.music.bitchord.data.ExploreCategoryFilter
import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HEADER_ART_PX
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.isGeneratedHomeShelf
import com.music.bitchord.data.model.isRenderableHomeShelf
import com.music.bitchord.data.model.PodcastContentFilter
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.artworkDecodePx
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongContentFilter
import com.music.bitchord.data.model.UiState
import java.util.Locale
import kotlin.math.absoluteValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.settings.LibraryViewType
import com.music.bitchord.ui.components.HERO_CARD_RATIO
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.RowMoreButton
import com.music.bitchord.ui.components.PlayingAccent
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.SHELF_CARD_WIDTH
import com.music.bitchord.ui.components.SearchPlayingBars
import com.music.bitchord.ui.components.SignInBanner
import com.music.bitchord.ui.components.feedMoreSkeleton
import com.music.bitchord.ui.components.feedSkeleton
import com.music.bitchord.ui.components.recentlyPlayedSkeleton
import com.music.bitchord.ui.components.smartShelfSkeletons
import com.music.bitchord.ui.components.heroCardWidth
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.components.liquidGlassCard
import com.music.bitchord.ui.components.LocalDynamicTheme
import com.music.bitchord.ui.player.MeshGradientBackground
import com.music.bitchord.ui.player.MeshPalette

/** How far the Listen now heading and feed sit above the shared top inset. */
private val HOME_TITLE_LIFT = 28.dp

private const val RECENTS_TITLE = "Recents"
private const val RECENT_TRACKS_PER_COLUMN = 3
/** Recents and Listen again each draw at most 18 rows, keeping the 3-row grid full. */
internal const val HOME_HISTORY_LIMIT = 18
internal const val HOME_LIGHT_ROW_LIMIT = 12

private fun shelfItemIdentity(item: ShelfItem): String =
    item.videoId?.takeIf { it.isNotBlank() }?.let { "video:$it" }
        ?: item.browseId?.takeIf { it.isNotBlank() }?.let { "browse:$it" }
        ?: item.playlistId?.takeIf { it.isNotBlank() }?.let { "playlist:$it" }
        ?: "title:${item.title.trim().lowercase(Locale.ROOT)}|${item.subtitle.trim().lowercase(Locale.ROOT)}"

private fun mergeShelfItems(shelves: List<HomeShelf>): List<ShelfItem> =
    shelves.flatMap { it.items }.distinctBy(::shelfItemIdentity)

private fun mergedShelf(title: String, subtitle: String, shelves: List<HomeShelf>, limit: Int?): HomeShelf? {
    val items = mergeShelfItems(shelves)
    if (items.isEmpty()) return null
    return HomeShelf(title = title, subtitle = subtitle, items = if (limit == null) items else items.take(limit))
}

/**
 * Whether the smart-shelf skeleton rows may render. They hold the
 * favorite-artists slot on Home only: on a hub page (preserveShelfOrder)
 * that shelf never arrives, so the skeletons sat as grey rows over
 * already-loaded Playlists/Mix shelves for the whole generation.
 */
internal fun shouldShowSmartSkeletons(
    smartShelvesLoading: Boolean,
    preserveShelfOrder: Boolean,
    shelves: List<HomeShelf>,
): Boolean = smartShelvesLoading && !preserveShelfOrder && shelves.none {
    it.title.equals("Your favorite artists", ignoreCase = true) ||
        it.title.equals("Your Top Artists", ignoreCase = true) ||
        it.title.equals("Top Artists", ignoreCase = true)
}

/**
 * Shelves that live in the Mix hub instead of the light Home page. The
 * current Time-of-Day shelf (Afternoon Flow and friends) is deliberately
 * excluded: it already leads Home, and repeating it at the top of the hub
 * was the duplicate the user reported.
 */
fun mixHubShelves(shelves: List<HomeShelf>): List<HomeShelf> {
    val wanted = listOf(
        "song mixes", "mixed for you", "artist mixes", "mood mixes",
        "language mixes", "era mixes", "your top mixes",
        "forgotten favorites", "archive mix",
    )
    val byTitle = shelves.associateBy { it.title.trim().lowercase(Locale.ROOT) }
    val named = wanted.mapNotNull { byTitle[it] }
    val mood = shelves.filter {
        val t = it.title.trim().lowercase(Locale.ROOT)
        t !in wanted && t != "mix playlists" && !isTimeOfDayShelf(it.title) &&
            (t.contains(" mix") || t.endsWith("mix") || t.contains("recap") || t.contains("replay"))
    }
    return (named + mood).distinctBy { it.title.trim().lowercase(Locale.ROOT) }
        .filter { it.items.isNotEmpty() && !isTimeOfDayShelf(it.title) }
}

/** A card that points at a playlist itself — never a song, album or mix. */
internal fun isPlaylistShelfItem(item: ShelfItem): Boolean {
    if (item.type == BrowseType.PLAYLIST) return true
    val browseId = item.browseId?.trim().orEmpty()
    if (browseId.startsWith("smart:", ignoreCase = true)) return false
    if (browseId.startsWith("VL") || browseId.startsWith("PL")) return true
    val playlistId = item.playlistId?.trim().orEmpty()
    return item.videoId.isNullOrBlank() &&
        (playlistId.startsWith("VL") || playlistId.startsWith("PL"))
}

/**
 * The dedicated Playlists page: only playlist cards, taste-led first. The
 * generated "Recommended playlists" shelf (built from the listener's top
 * artists, languages, mood and eras) leads, then featured/community and
 * other playlist-bearing shelves, each filtered down to playlist items so
 * no song or album card can leak in. Items are deduped across shelves.
 */
fun playlistHubShelves(shelves: List<HomeShelf>): List<HomeShelf> {
    val priority = listOf(
        "recommended playlists", "artist playlists", "mix playlists",
        "mood playlists", "language playlists", "era playlists",
        "genre playlists", "trending playlists", "community playlists",
        "featured playlists for you",
        "trending community playlists", "from the community",
        "bollywood & indian", "bollywood", "covers and remixes", "charts",
    )
    val excluded = setOf(
        "recents", "listen again", "your favorite artists", "song mixes",
        "mixed for you", "discover", "new releases",
        "popular albums and singles", "albums for you",
        "artist mixes", "mood mixes", "era mixes", "language mixes",
        "covers and remixes",
    )
    fun rank(title: String): Int {
        val t = title.trim().lowercase(Locale.ROOT)
        val index = priority.indexOf(t)
        return if (index >= 0) index else priority.size
    }
    val seenItems = HashSet<String>()
    return shelves
        .filter {
            val t = it.title.trim().lowercase(Locale.ROOT)
            t !in excluded && !isTimeOfDayShelf(it.title)
        }
        .sortedWith(compareBy<HomeShelf> { rank(it.title) }.thenBy { it.title.lowercase(Locale.ROOT) })
        .mapNotNull { shelf ->
            val items = shelf.items.filter { item ->
                isPlaylistShelfItem(item) && seenItems.add(shelfItemIdentity(item))
            }
            if (items.isEmpty()) null else shelf.copy(items = items)
        }
        .distinctBy { it.title.trim().lowercase(Locale.ROOT) }
}

private val COVER_REMIX_ITEM = Regex(
    """\b(?:covers?|remix(?:e[sd])?|rework(?:ed)?|mashups?)\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * Discovery shelves moved off light Home onto Explore. Recommended
 * playlists is deliberately absent: it lives on the Playlists page
 * only, and Explore must not render or trigger it. Each shelf keeps
 * only rows that match its label — Bollywood rows must read as Hindi
 * (provenance from the feed shelf, never a positively other-language
 * row), Covers rows must actually be a cover/remix/mashup.
 */
fun exploreShelves(shelves: List<HomeShelf>): List<HomeShelf> {
    val wanted = listOf(
        "bollywood & indian", "bollywood", "covers and remixes",
        "from the community", "charts",
    )
    val byTitle = shelves.associateBy { it.title.trim().lowercase(Locale.ROOT) }
    val named = wanted.mapNotNull { byTitle[it] }
    val rest = shelves.filter {
        val t = it.title.trim().lowercase(Locale.ROOT)
        t !in wanted && t != "recommended playlists" &&
            (t.contains("bollywood") || t.contains("community") || t.contains("covers"))
    }
    return (named + rest).distinctBy { it.title.trim().lowercase(Locale.ROOT) }
        .mapNotNull { shelf ->
            val t = shelf.title.trim().lowercase(Locale.ROOT)
            val items = when {
                t.contains("bollywood") -> shelf.items.filter { item ->
                    ExploreCategoryFilter.matches(
                        "Bollywood", item.title, item.subtitle, provenance = true,
                    )
                }
                t.contains("covers") -> shelf.items.filter { item ->
                    COVER_REMIX_ITEM.containsMatchIn(item.title)
                }
                else -> shelf.items
            }
            if (items.isEmpty()) {
                null
            } else {
                shelf.copy(items = items.take(HOME_LIGHT_ROW_LIMIT))
            }
        }
}

/** Full (uncapped) shelf behind a light-Home row's Show all. */
fun homeSeeAllShelf(shelves: List<HomeShelf>, title: String): HomeShelf? {
    val t = title.trim().lowercase(Locale.ROOT)
    fun named(vararg names: String) = shelves.filter {
        it.title.trim().lowercase(Locale.ROOT) in names
    }
    return when (t) {
        "recents" -> mergedShelf("Recents", "", named("recents", "listen again"), null)
        "new releases" -> mergedShelf(
            "New releases", "Recent releases from artists you listen to",
            named("new releases", "popular albums and singles", "albums & singles",
                "new albums & singles", "albums for you"), null,
        )
        "discover" -> mergedShelf(
            "Discover", "Fresh tracks outside your usual rotation",
            named("discover", "trending songs for you", "trending"), null,
        )
        else -> shelves.firstOrNull { it.title.equals(title, ignoreCase = true) }
    }
}

/**
 * Strict top-to-bottom Home ordering, independent of network arrival:
 *
 * 1. Time-of-Day Flow ("Morning Energy", …) + its Auto Mix pill
 * 2. Recents
 * 3. Your favorite artists (circular avatar row)
 * 4. Popular albums and singles (square-card row)
 * 5. Discover (square-card row)
 * 6. New releases (square album row)
 * 7. Recommended playlists (square playlist row)
 * 8. Listen again (3-row horizontal grid)
 * 9. Remaining allowed shelves
 *
 * The ordering is a pure function of the shelf titles, so a supplement that
 * arrives late can never move a section above one already on screen.
 */
fun orderHomeShelvesStrictly(
    shelves: List<HomeShelf>,
    showTimeOfDayMixes: Boolean = true,
    lightHome: Boolean = false,
): List<HomeShelf> {
    val timeOfDay = mutableListOf<HomeShelf>()
    val recents = mutableListOf<HomeShelf>()
    val favoriteArtists = mutableListOf<HomeShelf>()
    val listenAgain = mutableListOf<HomeShelf>()
    val popularAlbums = mutableListOf<HomeShelf>()
    val discover = mutableListOf<HomeShelf>()
    val newReleases = mutableListOf<HomeShelf>()
    val recommendedPlaylists = mutableListOf<HomeShelf>()
    val albumsForYou = mutableListOf<HomeShelf>()
    val trending = mutableListOf<HomeShelf>()
    val others = mutableListOf<HomeShelf>()
    val seen = HashSet<String>()

    shelves.forEach { rawShelf ->
        val filteredItems = rawShelf.items.filter { SongContentFilter.isAllowed(it) }
        if (filteredItems.isEmpty()) return@forEach
        val shelf = if (filteredItems.size == rawShelf.items.size) rawShelf else rawShelf.copy(items = filteredItems)
        // A generated/smart shelf under three cards never renders as a
        // near-empty row; history shelves (Recents, Listen again, the
        // time-of-day mix) and feed shelves are exempt.
        if (!shelf.isRenderableHomeShelf) return@forEach
        val title = shelf.title.trim()
        val titleLower = title.lowercase(Locale.ROOT)
        if (titleLower.isEmpty()) return@forEach
        if (titleLower.contains("because you play") ||
            titleLower.startsWith("similar to") ||
            titleLower.startsWith("tương tự như") ||
            titleLower == "best of artists" ||
            titleLower.startsWith("this is ") ||
            titleLower == "quick picks" ||
            titleLower == "recommended for today" ||
            titleLower == "your top mixes" ||
            titleLower == "recommended stations" ||
            titleLower == "popular radio" ||
            titleLower.contains("local → online") ||
            titleLower.contains("local -> online")
        ) {
            return@forEach
        }
        if (!seen.add(titleLower)) return@forEach
        when {
            isTimeOfDayShelf(title) -> timeOfDay.add(shelf)
            title.equals(RECENTS_TITLE, ignoreCase = true) || titleLower == "recents" -> recents.add(shelf)
            titleLower == "your favorite artists" || titleLower == "your top artists" || titleLower == "top artists" -> favoriteArtists.add(shelf)
            titleLower == "listen again" -> listenAgain.add(shelf)
            titleLower == "popular albums and singles" || titleLower == "albums & singles" || titleLower == "new albums & singles" -> popularAlbums.add(shelf)
            titleLower == "discover" -> discover.add(shelf)
            titleLower == "new releases" -> newReleases.add(shelf)
            titleLower == "recommended playlists" -> recommendedPlaylists.add(shelf)
            titleLower == "albums for you" -> albumsForYou.add(shelf)
            titleLower == "trending songs for you" || titleLower == "trending" -> trending.add(shelf)
            else -> others.add(shelf)
        }
    }

    val singleTimeOfDay = if (!showTimeOfDayMixes) {
        emptyList()
    } else if (timeOfDay.size <= 1) {
        timeOfDay
    } else {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        // Deterministic fallback: walk the fixed slot order starting at the
        // current slot (wrapping), never arrival order — the old last()
        // pick changed with whichever supplement landed most recently.
        val slots = listOf("morning", "afternoon", "evening", "late night")
        val preferredIndex = when (hour) {
            in 5..11 -> 0
            in 12..16 -> 1
            in 17..20 -> 2
            else -> 3
        }
        val pick = (0 until slots.size).firstNotNullOfOrNull { step ->
            val keyword = slots[(preferredIndex + step) % slots.size]
            timeOfDay.firstOrNull { it.title.contains(keyword, ignoreCase = true) }
        } ?: timeOfDay.minByOrNull { it.title.lowercase(Locale.ROOT) }
        listOfNotNull(pick)
    }
    // Every bucket sorts by title so variant titles in one bucket (and the
    // whole others tail) land in the same place regardless of arrival
    // order; others first by fixed shelf-kind priority, then title.
    fun List<HomeShelf>.byTitle() = sortedBy { it.title.lowercase(Locale.ROOT) }
    val orderedOthers = others.sortedWith(
        compareBy<HomeShelf> { otherShelfPriority(it.title) }
            .thenBy { it.title.lowercase(Locale.ROOT) }
            .thenBy { it.title },
    )
    if (lightHome) {
        // Light Home: Afternoon Flow / Recents / Favorite artists exactly as
        // before, then one merged New releases row and one merged Discover
        // row (cap 12 each). Mix, Listen again, Bollywood, Covers, Community
        // and every other shelf live in the Mix hub / Explore / Show all
        // (Recommended playlists on the Playlists page only), so they never
        // render or pop in here.
        val mergedNew = mergedShelf(
            "New releases", "Recent releases from artists you listen to",
            newReleases + popularAlbums + albumsForYou, HOME_LIGHT_ROW_LIMIT,
        )
        val mergedDiscover = mergedShelf(
            "Discover", "Fresh tracks outside your usual rotation",
            discover + trending, HOME_LIGHT_ROW_LIMIT,
        )
        return singleTimeOfDay + recents.byTitle() + favoriteArtists.byTitle() +
            listOfNotNull(mergedNew, mergedDiscover)
    }
    return singleTimeOfDay +
        recents.byTitle() +
        favoriteArtists.byTitle() +
        popularAlbums.byTitle() +
        discover.byTitle() +
        newReleases.byTitle() +
        recommendedPlaylists.byTitle() +
        listenAgain.byTitle() +
        albumsForYou.byTitle() +
        trending.byTitle() +
        orderedOthers
}

/** Fixed priority for shelves outside the named buckets; lower renders first. */
private fun otherShelfPriority(title: String): Int = when {
    isRankedTrendingShelf(title) -> 0
    isSpotlightDiscoverShelf(title) -> 1
    title.equals("Forgotten favorites", ignoreCase = true) ||
        title.equals("Archive Mix", ignoreCase = true) -> 2
    isMoodMixShelf(title) -> 3
    title.trim().equals("Charts", ignoreCase = true) -> 4
    isAlbumVinylShelf(title) -> 5
    else -> 6
}

private fun List<ShelfItem>.playingItemMatcher(song: Song?): (ShelfItem) -> Boolean {
    song ?: return { false }
    // The card that was played, when the shelf holds it, and only that one —
    // see [com.music.bitchord.data.model.playingRowMatcher], which rows use.
    if (any { it.videoId == song.videoId }) return { it.videoId == song.videoId }
    val byName = firstOrNull {
        it.videoId != null &&
            it.title.equals(song.title, ignoreCase = true) &&
            (it.subtitle.contains(song.artist, ignoreCase = true) ||
                song.artist.contains(it.subtitle, ignoreCase = true))
    } ?: return { false }
    return { it == byName }
}

/**
 * A card's tap handler, remembered per item so a shelf recomposition
 * (currentSong/isPlaying fan-out) does not hand every card a fresh lambda
 * and defeat skipping. Keyed on the item and the shelf callback, which
 * the caller now keeps stable.
 */
@Composable
private fun rememberItemClick(
    item: ShelfItem,
    onItemClick: (ShelfItem) -> Unit,
): () -> Unit = remember(item, onItemClick) { { onItemClick(item) } }

@Composable
private fun rememberItemLongPress(
    item: ShelfItem,
    onItemLongPress: ((ShelfItem) -> Unit)?,
): (() -> Unit)? = remember(item, onItemLongPress) {
    onItemLongPress?.let { longPress -> { longPress(item) } }
}

private val cachedHomeShelves = IdentityKeyedCache<List<HomeShelf>>()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: UiState<List<HomeShelf>>,
    listState: LazyListState,
    /** The tapped item and the recommendation shelf it came from. */
    onItemClick: (ShelfItem, String) -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    /** The page's heading, or null for none — the desktop's pages carry no heading. */
    title: String?,
    /**
     * The mark that sits above the heading. The caller draws it because the
     * wordmark asset belongs to the app, not to this module.
     */
    wordmark: @Composable () -> Unit,
    signedIn: Boolean = true,
    onSignIn: (() -> Unit)? = null,
    /**
     * Holding a card rather than tapping it. Every card on the feed answers,
     * whichever kind it is: the caller reads the item the same way it does for
     * a tap, so a track card opens the track menu and a card that points at a
     * collection opens the album / playlist one.
     */
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    // Explore doesn't page — only Home has a continuation worth following.
    onLoadMore: (() -> Unit)? = null,
    loadingMore: Boolean = false,
    recentlyPlayedLoading: Boolean = false,
    /**
     * The generated/smart shelves are still loading. While none of them is on
     * screen yet, per-shelf skeleton placeholders hold their slot; shelves
     * already showing are never replaced by placeholders on a refresh.
     */
    smartShelvesLoading: Boolean = false,
    /**
     * Whether the feed's first shelf gets the big full-bleed cards. The phone
     * leads with them; on a window as wide as a desktop's they are posters, so
     * there every shelf is the ordinary row.
     */
    leadHero: Boolean = true,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    onSearchClick: (() -> Unit)? = null,
    onListenTogetherClick: (() -> Unit)? = null,
    onHistoryClick: (() -> Unit)? = null,
    hasDownloadError: Boolean = false,
    activeDownloadsCount: Int = 0,
    categories: List<HomeMusicCategory> = HomeMusicCategory.entries,
    selectedCategory: HomeMusicCategory = HomeMusicCategory.ALL,
    onCategorySelected: ((HomeMusicCategory) -> Unit)? = null,
    onCategoryOrderChanged: ((List<HomeMusicCategory>) -> Unit)? = null,
    showTimeOfDayMixes: Boolean = true,
    categorySongs: List<Song> = emptyList(),
    categoryLoading: Boolean = false,
    onPlayCategorySongs: ((List<Song>, Int, String) -> Unit)? = null,
    onInstantMixClick: (() -> Unit)? = null,
    lightHome: Boolean = false,
    onMixHubClick: (() -> Unit)? = null,
    onPlaylistsClick: (() -> Unit)? = null,
    /** Hub pages arrive already curated/ordered; keep that exact order. */
    preserveShelfOrder: Boolean = false,
    onShelfSeeAll: ((HomeShelf) -> Unit)? = null,
    /** Title of a tapped card still resolving over the network, if any. */
    pendingTapTitle: String? = null,
    /**
     * Whose shelves these are (account + profile, or signed-out). The
     * stale-while-revalidate slot below is keyed by it, so switching
     * accounts can never render the previous account's feed.
     */
    cacheIdentity: String = "",
) {
    val recentsViewType by AppUi.host.homeRecentsViewType.collectAsStateWithLifecycle()
    // Written from an effect, not during composition: the top-level cache
    // outlives this composition (tab switches), but mutating it mid-compose
    // made the value a function of composition order.
    LaunchedEffect(state, cacheIdentity) {
        if (state is UiState.Success && state.data.isNotEmpty()) {
            cachedHomeShelves.put(cacheIdentity, state.data)
        }
    }
    // Hub/see-all pages (preserveShelfOrder) must never fall back to the
    // cached Home shelves: a loading hub would render Home itself.
    val displayShelves = (state as? UiState.Success)?.data
        ?: if (preserveShelfOrder) null else cachedHomeShelves.get(cacheIdentity)
    // Shelf ordering is a pure function of the shelves; remember it instead
    // of recomputing inside the lazy-list builder on every recomposition.
    // (The time-of-day pick inside can go stale across an hour boundary if
    // the shelf list itself never changes; a refresh replaces the list.)
    val orderedShelves = remember(displayShelves, showTimeOfDayMixes, lightHome, preserveShelfOrder) {
        displayShelves?.let { shelves ->
            if (preserveShelfOrder) {
                shelves.filter { it.items.isNotEmpty() && !isTimeOfDayShelf(it.title) }
            } else {
                orderHomeShelvesStrictly(shelves, showTimeOfDayMixes, lightHome)
            }
        }
    }
    val seeAllFor: ((String) -> Unit)? = if (onShelfSeeAll == null) {
        null
    } else {
        { title: String ->
            displayShelves?.let { homeSeeAllShelf(it, title) }?.let(onShelfSeeAll)
        }
    }
    val validCategorySongs = remember(categorySongs, selectedCategory) {
        categorySongs.filter {
            SongContentFilter.isAllowed(it) &&
                (selectedCategory != HomeMusicCategory.PODCASTS || PodcastContentFilter.isPodcastSong(it))
        }
    }
    val categorySongKeys = remember(validCategorySongs, selectedCategory) {
        stableOccurrenceKeys(validCategorySongs) { "cat-${selectedCategory.id}-${it.videoId}" }
    }

    var visible by remember { mutableStateOf(cachedHomeShelves.get(cacheIdentity) != null) }
    LaunchedEffect(Unit) {
        visible = true
    }
    val entranceAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = if (cachedHomeShelves.get(cacheIdentity) != null) 0 else 220, easing = FastOutSlowInEasing),
        label = "homeEntranceFade",
    )

    val onRecentsViewTypeToggle = remember(recentsViewType) {
        {
            AppUi.host.setHomeRecentsViewType(
                if (recentsViewType == LibraryViewType.LIST) {
                    LibraryViewType.GRID
                } else {
                    LibraryViewType.LIST
                },
            )
        }
    }
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    // Transparent: the app-level ambient dynamic gradient is the floor
    // (true #000000 only in Dark AMOLED), so glass refracts colour.
    val homeBg = Color.Transparent
    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier
            .fillMaxSize()
            .background(homeBg)
            // The layer exists only for the entrance fade; keeping a
            // whole-page graphicsLayer at alpha 1 forever forces an
            // offscreen pass on every scroll frame.
            .then(
                if (entranceAlpha < 1f) {
                    Modifier.graphicsLayer { alpha = entranceAlpha }
                } else {
                    Modifier
                },
            ),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(homeBg),
            contentPadding = contentPadding,
        ) {
            if (title != null) {
                item(key = "home-title", contentType = "header") {
                    HomeTitle(
                        title = title,
                        wordmark = wordmark,
                        onListenTogetherClick = onListenTogetherClick,
                        onHistoryClick = onHistoryClick,
                        hasDownloadError = hasDownloadError,
                        activeDownloadsCount = activeDownloadsCount,
                    )
                }
            }
            if (!signedIn && onSignIn != null) {
                item(key = "sign-in-banner", contentType = "banner") {
                    SignInBanner(onSignIn = onSignIn, modifier = Modifier.padding(bottom = 8.dp))
                }
            }
            if (onCategorySelected != null && categories.isNotEmpty()) {
                item(key = "home-mood-categories", contentType = "category-strip") {
                    HomeCategoryChipStrip(
                        categories = categories,
                        selectedCategory = selectedCategory,
                        onCategorySelected = onCategorySelected,
                        onCategoryOrderChanged = onCategoryOrderChanged,
                        onMixClick = onMixHubClick,
                    )
                }
            }
            if (selectedCategory == HomeMusicCategory.ALL && showTimeOfDayMixes && !displayShelves.isNullOrEmpty()) {
                val timeOfDayShelf = displayShelves.firstOrNull { isTimeOfDayShelf(it.title) && it.items.isNotEmpty() }
                if (timeOfDayShelf != null) {
                    item(key = "home-time-of-day-pill", contentType = "time-of-day-pill") {
                        val pillTitle = timeOfDayShelf.title
                        val pillItemClick = remember(onItemClick, pillTitle) {
                            { item: ShelfItem -> onItemClick(item, pillTitle) }
                        }
                        SlimTimeOfDayPill(
                            shelf = timeOfDayShelf,
                            listState = listState,
                            onItemClick = pillItemClick,
                            onAutoMixClick = onInstantMixClick,
                        )
                    }
                }
            }
            if (selectedCategory != HomeMusicCategory.ALL) {
                item(key = "home-category-header", contentType = "category-header") {
                    val onPlayAllCategory = remember(validCategorySongs, selectedCategory, onPlayCategorySongs) {
                        {
                            if (validCategorySongs.isNotEmpty()) {
                                onPlayCategorySongs?.invoke(validCategorySongs, 0, selectedCategory.label)
                            }
                        }
                    }
                    val onShuffleCategory = remember(validCategorySongs, selectedCategory, onPlayCategorySongs) {
                        {
                            if (validCategorySongs.isNotEmpty()) {
                                val shuffled = validCategorySongs.shuffled()
                                onPlayCategorySongs?.invoke(shuffled, 0, selectedCategory.label)
                            }
                        }
                    }
                    HomeCategoryFeedHeader(
                        category = selectedCategory,
                        hasSongs = validCategorySongs.isNotEmpty(),
                        onPlayAll = onPlayAllCategory,
                        onShuffle = onShuffleCategory,
                    )
                }
                if (categoryLoading && validCategorySongs.isEmpty()) {
                    item(key = "home-category-loading", contentType = "loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                strokeWidth = 2.5.dp,
                            )
                        }
                    }
                } else if (validCategorySongs.isEmpty()) {
                    item(key = "home-category-empty", contentType = "empty") {
                        Text(
                            text = "No matching ${selectedCategory.label.lowercase()} tracks found yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = PAGE_GUTTER, vertical = 24.dp),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = validCategorySongs,
                        key = { index, _ -> categorySongKeys[index] },
                        contentType = { _, _ -> "category-song" },
                    ) { index, song ->
                        val rowClick: () -> Unit = remember(validCategorySongs, index, selectedCategory, onPlayCategorySongs) {
                            {
                                onPlayCategorySongs?.invoke(validCategorySongs, index, selectedCategory.label)
                            }
                        }
                        HomeCategorySongRow(
                            song = song,
                            isCurrent = currentSong?.videoId == song.videoId,
                            onClick = rowClick,
                        )
                    }
                }
            } else {
                when {
                    displayShelves != null && displayShelves.isNotEmpty() -> {
                        val shelves = orderedShelves.orEmpty()
                        val showHubCards = lightHome && (onMixHubClick != null || onPlaylistsClick != null)
                        val hubInsert = if (showHubCards) homeHubCardInsertIndex(shelves) else shelves.size
                        itemsIndexedShelves(
                            shelves = shelves.subList(0, hubInsert),
                            onItemClick = onItemClick,
                            onItemLongPress = onItemLongPress,
                            currentSong = currentSong,
                            isPlaying = isPlaying,
                            firstIsHero = false,
                            recentsViewType = recentsViewType,
                            onRecentsViewTypeToggle = onRecentsViewTypeToggle,
                            showTimeOfDayMixes = showTimeOfDayMixes,
                            smartShelvesLoading = smartShelvesLoading,
                            preserveShelfOrder = preserveShelfOrder,
                            onShelfSeeAll = seeAllFor,
                        )
                        if (showHubCards) {
                            item(key = "home-light-hubs", contentType = "hub-cards") {
                                HomeHubCards(onMixHubClick = onMixHubClick, onPlaylistsClick = onPlaylistsClick)
                            }
                        }
                        if (hubInsert < shelves.size) {
                            itemsIndexedShelves(
                                shelves = shelves.subList(hubInsert, shelves.size),
                                onItemClick = onItemClick,
                                onItemLongPress = onItemLongPress,
                                currentSong = currentSong,
                                isPlaying = isPlaying,
                                firstIsHero = false,
                                recentsViewType = recentsViewType,
                                onRecentsViewTypeToggle = onRecentsViewTypeToggle,
                                showTimeOfDayMixes = showTimeOfDayMixes,
                                smartShelvesLoading = false,
                                preserveShelfOrder = preserveShelfOrder,
                                onShelfSeeAll = seeAllFor,
                            )
                        }
                        if (loadingMore) feedMoreSkeleton()
                    }
                    state is UiState.Loading -> {
                        if (recentlyPlayedLoading) {
                            recentlyPlayedSkeleton(listLayout = recentsViewType == LibraryViewType.LIST)
                        }
                        feedSkeleton(firstIsHero = false)
                    }
                    state is UiState.Error -> item(key = "home-error", contentType = "error") {
                        MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                    }
                    state is UiState.Success -> {
                        itemsIndexedShelves(
                            shelves = orderedShelves.orEmpty(),
                            onItemClick = onItemClick,
                            onItemLongPress = onItemLongPress,
                            currentSong = currentSong,
                            isPlaying = isPlaying,
                            firstIsHero = false,
                            recentsViewType = recentsViewType,
                            onRecentsViewTypeToggle = onRecentsViewTypeToggle,
                            showTimeOfDayMixes = showTimeOfDayMixes,
                            smartShelvesLoading = smartShelvesLoading,
                            preserveShelfOrder = preserveShelfOrder,
                            onShelfSeeAll = seeAllFor,
                        )
                        if (loadingMore) feedMoreSkeleton()
                    }
                }
            }
        }
        // A tapped mix/playlist card that must resolve over the network
        // answers at once: the pill names it while the queue is fetched,
        // instead of the tap looking ignored for seconds.
        if (pendingTapTitle != null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(bottom = 104.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Row(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(50))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(50))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = pendingTapTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    if (onLoadMore != null && (state is UiState.Success || displayShelves != null)) {
        val loadMore by rememberUpdatedState(onLoadMore)
        // Re-checked on every layout change, rather than on the rising edge of
        // "the tail is in view". Trigger next-page loading 2-3 items before hitting bottom
        // so scrolling feels seamless instead of hitting empty shimmer rows.
        LaunchedEffect(listState, loadingMore) {
            snapshotFlow {
                val layout = listState.layoutInfo
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
            }.collect { (lastVisible, total) ->
                if (!loadingMore && total > 0 && lastVisible >= total - 3) loadMore()
            }
        }
    }
}

/**
 * Composite card identity for lazy keys: a changed mix/artist/seed
 * re-keys instead of reusing the previous card's composition (and
 * its cover) under a new title/click target.
 */
fun shelfItemId(item: ShelfItem): String = listOf(
    item.browseId.orEmpty(),
    item.videoId.orEmpty(),
    item.playlistId.orEmpty(),
    item.seedVideoId.orEmpty(),
    item.localUri ?: item.localPath ?: "",
    item.title,
    item.subtitle,
).joinToString("|")

/**
 * Recents mirrors the artist page's top-tracks pager. Any other lead shelf keeps
 * Apple's full-bleed treatment, while the remaining shelves use square cards.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.itemsIndexedShelves(
    shelves: List<HomeShelf>,
    onItemClick: (ShelfItem, String) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    currentSong: Song?,
    isPlaying: Boolean,
    firstIsHero: Boolean = true,
    recentsViewType: LibraryViewType,
    onRecentsViewTypeToggle: () -> Unit,
    showTimeOfDayMixes: Boolean = true,
    smartShelvesLoading: Boolean = false,
    preserveShelfOrder: Boolean = false,
    onShelfSeeAll: ((String) -> Unit)? = null,
) {
    // [shelves] arrive already ordered by the caller, remembered there;
    // this builder runs inside the lazy list and cannot remember anything.
    //
    // While the generated/smart shelves load and the favorite-artists
    // shelf is not on screen yet, skeletons hold its slot — right after
    // Recents in the strict order — so the feed below neither blocks on
    // it nor jumps when it arrives. Other generated shelves already
    // showing (Discover, Popular albums) must not suppress the
    // placeholder: that left the artists row to pop in and push the
    // page down after several refreshes (2026-12-28 screenshots).
    val showSmartSkeletons = shouldShowSmartSkeletons(
        smartShelvesLoading = smartShelvesLoading,
        preserveShelfOrder = preserveShelfOrder,
        shelves = shelves,
    )
    var smartSkeletonsEmitted = false
    fun emitSmartSkeletons() {
        if (showSmartSkeletons && !smartSkeletonsEmitted) {
            smartSkeletonsEmitted = true
            smartShelfSkeletons()
        }
    }
    shelves.forEach { shelf ->
        // Never a header with an empty body.
        if (shelf.items.isEmpty()) return@forEach
        // Time-of-day mix is rendered as a slim pill at the top of the feed.
        if (isTimeOfDayShelf(shelf.title)) return@forEach
        if (!shelf.title.equals(RECENTS_TITLE, ignoreCase = true)) {
            emitSmartSkeletons()
        }
        // Keyed by title rather than by position: the order is now stable, so a
        // section arriving late must not take the identity of the one below it
        // and re-compose it. Titles are unique after the ordering pass.
        // Per-kind contentType: one shared "shelf" type let the lazy list
        // reuse a Recents composition for a card row (and vice versa) when
        // shelves moved, paying a full rebind of the wrong shape.
        val isSparseSection = shelf.title.equals("Forgotten favorites", ignoreCase = true) ||
            shelf.title.equals("Archive Mix", ignoreCase = true)
        val shelfKind = when {
            shelf.title.equals(RECENTS_TITLE, ignoreCase = true) -> "shelf-recents"
            shelf.title.equals("Your favorite artists", ignoreCase = true) ||
                shelf.title.equals("Your Top Artists", ignoreCase = true) ||
                shelf.title.equals("Top Artists", ignoreCase = true) -> "shelf-artists"
            isSparseSection -> "shelf-wide"
            isSpotlightDiscoverShelf(shelf.title) -> "shelf-spotlight"
            isRankedTrendingShelf(shelf.title) -> "shelf-ranked"
            isCompactTrackListShelf(shelf.title) -> "shelf-compact"
            isAlbumVinylShelf(shelf.title) -> "shelf-vinyl"
            isMoodMixShelf(shelf.title) -> "shelf-mix"
            else -> "shelf-cards"
        }
        if (shelfKind == "shelf-wide") {
            // Per-card lazy items: one eager Column composed up to ~30
            // wide cards (and fired every image request) at shelf entry.
            item(
                key = "shelf-${shelf.title.lowercase(Locale.ROOT)}-header",
                contentType = "shelf-wide-header",
            ) {
                SectionHeader(title = shelf.title, subtitle = shelf.subtitle)
            }
            val wideKeys = stableOccurrenceKeys(shelf.items) {
                "wide-${shelf.title}-${shelfItemId(it)}"
            }
            val isCurrentItem = shelf.items.playingItemMatcher(currentSong)
            itemsIndexed(
                shelf.items,
                key = { position, _ -> wideKeys[position] },
                contentType = { _, _ -> "shelf-wide-card" },
            ) { index, item ->
                val current = isCurrentItem(item)
                val openWideItem: (ShelfItem) -> Unit =
                    remember(onItemClick, shelf.title) {
                        { clicked -> onItemClick(clicked, shelf.title) }
                    }
                Box(
                    Modifier
                        .padding(horizontal = PAGE_GUTTER)
                        .padding(bottom = if (index == shelf.items.lastIndex) 18.dp else 10.dp),
                ) {
                    WideFeatureCard(
                        item = item,
                        sectionTitle = shelf.title,
                        onClick = rememberItemClick(item, openWideItem),
                        onLongPress = rememberItemLongPress(item, onItemLongPress),
                        isCurrent = current,
                        isPlaying = current && isPlaying,
                    )
                }
            }
            return@forEach
        }
        item(key = "shelf-${shelf.title.lowercase(Locale.ROOT)}", contentType = shelfKind) {
            val openItem: (ShelfItem) -> Unit = remember(onItemClick, shelf.title) {
                { item -> onItemClick(item, shelf.title) }
            }
            // Only the two explicitly banner-shaped shelves get the wide
            // treatment. Everything else keeps its own row even with one or two
            // items: a two-track album shelf rendered as a full-bleed banner
            // was the oversized card the layout is meant to avoid.
            when {
                shelfKind == "shelf-recents" -> {
                    RecentShelf(
                        shelf = shelf,
                        onShowAll = onShelfSeeAll?.let { seeAll -> { seeAll(shelf.title) } },
                        onItemClick = openItem,
                        onItemLongPress = onItemLongPress,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        viewType = recentsViewType,
                        onViewTypeToggle = onRecentsViewTypeToggle,
                    )
                }
                shelfKind == "shelf-artists" -> {
                    CircularTopArtistsShelf(
                        shelf = shelf,
                        onItemClick = openItem,
                    )
                }
                shelfKind == "shelf-spotlight" && shelf.items.isNotEmpty() -> {
                    SpotlightDiscoverShelf(
                        shelf = shelf,
                        onItemClick = openItem,
                        onItemLongPress = onItemLongPress,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                    )
                }
                shelfKind == "shelf-ranked" && shelf.items.isNotEmpty() -> {
                    RankedTrendingShelf(
                        shelf = shelf,
                        onItemClick = openItem,
                        onItemLongPress = onItemLongPress,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                    )
                }
                shelfKind == "shelf-compact" && shelf.items.isNotEmpty() -> {
                    CompactTrackListShelf(
                        shelf = shelf,
                        onItemClick = openItem,
                        onItemLongPress = onItemLongPress,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                    )
                }
                else -> {
                    val cardStyle = when {
                        isAlbumVinylShelf(shelf.title) -> ShelfCardStyle.VINYL_ALBUM
                        isMoodMixShelf(shelf.title) -> ShelfCardStyle.MIX_RECAP
                        else -> ShelfCardStyle.DEFAULT
                    }
                    Shelf(
                        shelf = shelf,
                        onShowAll = onShelfSeeAll?.let { seeAll -> { seeAll(shelf.title) } },
                        onItemClick = openItem,
                        onItemLongPress = onItemLongPress,
                        currentSong = currentSong,
                        isPlaying = isPlaying,
                        cardStyle = cardStyle,
                    )
                }
            }
        }
    }
    // Nothing but Recents (or nothing at all) above the generated slot yet.
    emitSmartSkeletons()
}

/** Check if shelf is a Time-of-Day smart mix */
internal fun isTimeOfDayShelf(title: String): Boolean {
    val t = title.trim().lowercase(Locale.ROOT)
    return t.contains("morning energy") ||
        t.contains("afternoon flow") ||
        t.contains("evening chill") ||
        t.contains("late night mix")
}

private fun isSpotlightDiscoverShelf(title: String): Boolean {
    val t = title.trim().lowercase(Locale.ROOT)
    return t.contains("daily discover") || t.contains("top recommendation")
}

private fun isCompactTrackListShelf(title: String): Boolean {
    val t = title.trim().lowercase(Locale.ROOT)
    return t == "listen again"
}

private fun isRankedTrendingShelf(title: String): Boolean {
    val t = title.trim().lowercase(Locale.ROOT)
    return t.contains("trending songs") || t == "trending"
}

private fun isAlbumVinylShelf(title: String): Boolean {
    val t = title.trim().lowercase(Locale.ROOT)
    return t.contains("new releases") ||
        t.contains("popular albums") ||
        t.contains("albums for you") ||
        t.contains("new albums") ||
        t == "albums"
}

private fun isMoodMixShelf(title: String): Boolean {
    val t = title.trim().lowercase(Locale.ROOT)
    return t.contains("mixed for you") ||
        t.contains("your top mixes") ||
        t.contains("best of artists") ||
        t.contains("recommended stations") ||
        t.contains("popular radio") ||
        t.contains("recap") ||
        t.contains("replay") ||
        t.contains("mood")
}

internal enum class ShelfCardStyle {
    DEFAULT,
    VINYL_ALBUM,
    MIX_RECAP,
}

/**
 * Sleek circular avatar carousel for "Your Top Artists".
 * Built from the user's most-played artists across local and online listening history.
 */
@Composable
private fun CircularTopArtistsShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
) {
    val itemKeys = remember(shelf.items) {
        stableOccurrenceKeys(shelf.items) { "top-artist-${it.browseId ?: it.title}" }
    }
    Column(Modifier.padding(bottom = 18.dp)) {
        SectionHeader(shelf.title, shelf.subtitle)
        ShelfRow(
            stateKey = shelf.title,
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(
                shelf.items,
                key = { position, _ -> itemKeys[position] },
                contentType = { _, _ -> "circular_artist" },
            ) { _, item ->
                CircularArtistItem(
                    item = item,
                    onClick = rememberItemClick(item, onItemClick),
                )
            }
        }
    }
}

@Composable
private fun CircularArtistItem(
    item: ShelfItem,
    onClick: () -> Unit,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val ringBorder = remember(isLight) {
        if (isLight) Color.Black.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.22f)
    }

    val avatarRevision by com.music.bitchord.data.ArtistAvatarCache.revision.collectAsStateWithLifecycle()
    val officialAvatar = remember(item.title, avatarRevision, item.thumbnailUrl) {
        com.music.bitchord.data.ArtistAvatarCache.get(item.title) ?: item.thumbnailUrl
    }
    val verifiedArtistName = remember(item.title, avatarRevision) {
        com.music.bitchord.data.ArtistAvatarCache.getDisplayName(item.title) ?: item.title
    }
    LaunchedEffect(item.title) {
        if (officialAvatar == null) {
            com.music.bitchord.data.ArtistAvatarCache.resolveInBackground(item.title)
        }
    }
    val effectiveThumbnail = officialAvatar ?: item.thumbnailUrl

    Column(
        modifier = Modifier
            .width(88.dp)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .border(1.5.dp, ringBorder, CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            val isBrokenOrBlank = effectiveThumbnail.isNullOrBlank() || FailedArtworkCache.isFailed(effectiveThumbnail)
            if (isBrokenOrBlank) {
                DefaultCoverTile(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape),
                    contentScale = ContentScale.Crop,
                    title = verifiedArtistName,
                )
            } else {
                val context = LocalPlatformContext.current
                val lowRamDevice = com.music.bitchord.ui.components.LocalLowRamDevice.current
                val imageRequest = remember(effectiveThumbnail, lowRamDevice) {
                    ImageRequest.Builder(context)
                        .data(effectiveThumbnail.artworkAt(ROW_ART_PX))
                        // No crossfade on low-RAM: it keeps two decodes
                        // alive per circle through the fade.
                        .crossfade(if (lowRamDevice) 0 else 250)
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = verifiedArtistName,
                    contentScale = ContentScale.Crop,
                    onState = { state ->
                        if (state is AsyncImagePainter.State.Error) {
                            FailedArtworkCache.markFailed(item.thumbnailUrl)
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = verifiedArtistName,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
        )
        if (item.subtitle.isNotBlank() && !item.subtitle.equals("Artist", ignoreCase = true)) {
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
            )
        }
    }
}

@Composable
private fun WideFeatureCard(
    item: ShelfItem,
    sectionTitle: String,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val cardShape = RoundedCornerShape(20.dp)
    val glassBorder = if (isLight) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.22f)

    val badgeText = when {
        sectionTitle.contains("Forgotten", ignoreCase = true) || sectionTitle.contains("Archive", ignoreCase = true) -> "Rediscover"
        isTimeOfDayShelf(sectionTitle) || item.title.contains("Mix", ignoreCase = true) -> "Smart Mix"
        else -> "Featured"
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(128.dp)
            .clip(cardShape)
            .border(1.dp, glassBorder, cardShape)
            .background(if (isLight) Color(0xFFF2F4F8).copy(alpha = 0.95f) else MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.90f))
            .clickable(onClick = onClick),
    ) {
        // Subtle ambient blurred background from cover thumbnail
        if (!item.thumbnailUrl.isNullOrBlank() && !FailedArtworkCache.isFailed(item.thumbnailUrl)) {
            val context = LocalPlatformContext.current
            // Same CARD_ART_PX decode as the thumb below, not a second
            // HEADER_ART_PX one: under the 0.82-0.96 alpha overlay at
            // 0.28 layer alpha the extra resolution is invisible, and
            // sharing the size lets Coil serve both from one bitmap.
            val bgRequest = remember(item.thumbnailUrl) {
                ImageRequest.Builder(context)
                    .data(item.thumbnailUrl.artworkAt(CARD_ART_PX))
                    .size(CARD_ART_PX)
                    .placeholderMemoryCacheKey("home_" + item.thumbnailUrl)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = bgRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = if (isLight) 0.18f else 0.28f },
            )
        }

        // Dark frosted glass overlay gradient
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        if (isLight) {
                            listOf(
                                Color.White.copy(alpha = 0.88f),
                                Color(0xFFF0F4FA).copy(alpha = 0.80f),
                                Color.White.copy(alpha = 0.92f),
                            )
                        } else {
                            listOf(
                                MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f),
                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.82f),
                                MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f),
                            )
                        },
                    ),
                ),
        )

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Crisp 96.dp rounded cover thumbnail
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(0.8.dp, if (isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.20f), RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val isBrokenOrBlank = item.thumbnailUrl.isNullOrBlank() || FailedArtworkCache.isFailed(item.thumbnailUrl)
                if (isBrokenOrBlank) {
                    DefaultCoverTile(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(14.dp)),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    val context = LocalPlatformContext.current
                    val thumbRequest = remember(item.thumbnailUrl) {
                        ImageRequest.Builder(context)
                            .data(item.thumbnailUrl.artworkAt(CARD_ART_PX))
                            .size(CARD_ART_PX)
                            .placeholderMemoryCacheKey("home_" + item.thumbnailUrl)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = thumbRequest,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        onState = { state ->
                            if (state is AsyncImagePainter.State.Error) {
                                FailedArtworkCache.markFailed(item.thumbnailUrl)
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(14.dp)),
                    )
                }

                if (isCurrent) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black.copy(alpha = 0.35f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isPlaying) {
                            SearchPlayingBars()
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(14.dp))

            // Middle: Badge, Mix Title, Subtitle
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (isLight) Color(0xFF1E88E5).copy(alpha = 0.14f) else Color(0xFF64B5F6).copy(alpha = 0.22f),
                        )
                        .border(
                            0.6.dp,
                            if (isLight) Color(0xFF1E88E5).copy(alpha = 0.35f) else Color(0xFF90CAF9).copy(alpha = 0.40f),
                            RoundedCornerShape(50),
                        )
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.4.sp,
                        ),
                        color = if (isLight) Color(0xFF1565C0) else Color(0xFF90CAF9),
                    )
                }

                Spacer(Modifier.height(6.dp))

                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (isCurrent) PlayingAccent else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(Modifier.height(3.dp))

                Text(
                    text = if (item.subtitle.isNotBlank()) item.subtitle else "Rediscover this curated mix",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Right: Circular glassy Play button for instant one-tap playback
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(
                        if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.18f),
                    )
                    .border(
                        1.dp,
                        if (isLight) Color.Black.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.35f),
                        CircleShape,
                    )
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isCurrent && isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = "Play",
                    tint = if (isLight) Color(0xFF1E1E1E) else Color.White,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}

/**
 * The rows Recents actually shows: the newest [HOME_HISTORY_LIMIT], all of
 * them. The old even-truncation (`take(size - size % 2)`) silently dropped
 * the last track of every odd-sized shelf — and turned a one-track shelf
 * into a header with an empty body.
 */
fun recentHistoryItems(items: List<ShelfItem>, limit: Int = HOME_HISTORY_LIMIT): List<ShelfItem> =
    items.take(limit)

/** The same four-rows-per-page treatment used by an artist's Top songs. */
@Composable
private fun RecentShelf(
    shelf: HomeShelf,
    onShowAll: (() -> Unit)? = null,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)?,
    currentSong: Song?,
    isPlaying: Boolean,
    viewType: LibraryViewType,
    onViewTypeToggle: () -> Unit,
) {
    Column(Modifier.padding(bottom = 18.dp)) {
        RecentSectionHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            viewType = viewType,
            onViewTypeToggle = onViewTypeToggle,
            onShowAll = onShowAll,
        )
        val isCurrentItem = remember(shelf.items, currentSong?.videoId, currentSong?.title, currentSong?.artist) {
            shelf.items.playingItemMatcher(currentSong)
        }
        val historyItems = recentHistoryItems(shelf.items)
        val historyKeys = remember(historyItems) {
            stableOccurrenceKeys(historyItems) { "recent-${shelfItemId(it)}" }
        }
        if (viewType == LibraryViewType.LIST) {
            BoxWithConstraints {
                // 3-row × 6-column horizontally scrollable grid.
                // Each item is sized to show approximately 6 tracks at once
                // (two columns of 3 rows) while allowing scrolling across all 18.
                val itemWidth = ((maxWidth - PAGE_GUTTER * 2f - 12.dp) / 2f)
                    .coerceIn(140.dp, 340.dp)
                val rowHeight = 56.dp // compact track row height
                LazyHorizontalGrid(
                    rows = GridCells.Fixed(RECENT_TRACKS_PER_COLUMN),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(rowHeight * RECENT_TRACKS_PER_COLUMN + 8.dp * (RECENT_TRACKS_PER_COLUMN - 1)),
                    contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    gridItemsIndexed(
                        historyItems,
                        key = { position, _ -> historyKeys[position] },
                        contentType = { _, _ -> "recent_row" },
                    ) { _, item ->
                        Box(modifier = Modifier.width(itemWidth)) {
                            val current = isCurrentItem(item)
                            RecentTrackRow(
                                item = item,
                                onClick = rememberItemClick(item, onItemClick),
                                onLongPress = rememberItemLongPress(item, onItemLongPress),
                                isCurrent = current,
                                isPlaying = current && isPlaying,
                            )
                        }
                    }
                }
            }
        } else {
            BoxWithConstraints {
                val cardWidth = heroCardWidth(maxWidth)
                ShelfRow(
                    stateKey = shelf.title,
                    contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(
                        historyItems,
                        key = { position, _ -> historyKeys[position] },
                        contentType = { _, _ -> "hero_card" },
                    ) { _, item ->
                        val current = isCurrentItem(item)
                        HeroCard(
                            item = item,
                            onClick = rememberItemClick(item, onItemClick),
                            onLongPress = rememberItemLongPress(item, onItemLongPress),
                            modifier = Modifier.width(cardWidth),
                            isCurrent = current,
                            isPlaying = current && isPlaying,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentSectionHeader(
    title: String,
    subtitle: String,
    viewType: LibraryViewType,
    onViewTypeToggle: () -> Unit,
    onShowAll: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER, vertical = 10.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onShowAll != null) {
            Text(
                text = stringResource(Res.string.show_all),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onShowAll)
                    .padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onViewTypeToggle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (viewType == LibraryViewType.LIST) {
                    BitChordIcons.GridView
                } else {
                    BitChordIcons.ListView
                },
                contentDescription = stringResource(
                    if (viewType == LibraryViewType.LIST) {
                        Res.string.switch_to_grid_view
                    } else {
                        Res.string.switch_to_list_view
                    },
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun RecentTrackRow(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    isCurrent: Boolean,
    isPlaying: Boolean,
) {
    CompactTrackRow(
        title = item.title,
        subtitle = item.subtitle,
        thumbnailUrl = item.thumbnailUrl,
        onClick = onClick,
        onLongPress = onLongPress,
        isCurrent = isCurrent,
        isPlaying = isPlaying,
    )
}

/**
 * One row of Recents' four-to-a-column pager. Public so the desktop artist page
 * can list its top songs the same way.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CompactTrackRow(
    title: String,
    subtitle: String,
    thumbnailUrl: String?,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)?,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val cardShape = RoundedCornerShape(14.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = cardShape, isLight = isLight)
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp)) {
            val isBrokenOrBlank = thumbnailUrl.isNullOrBlank() || com.music.bitchord.ui.components.FailedArtworkCache.isFailed(thumbnailUrl)
            val coverBorder = if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.14f)
            if (isBrokenOrBlank) {
                com.music.bitchord.ui.components.DefaultCoverTile(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(0.8.dp, coverBorder, RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                val context = coil3.compose.LocalPlatformContext.current
                val decodePx = artworkDecodePx(
                    44f,
                    LocalDensity.current.density,
                    com.music.bitchord.ui.components.LocalLowRamDevice.current,
                )
                val imageRequest = remember(thumbnailUrl, decodePx) {
                    coil3.request.ImageRequest.Builder(context)
                        .data(thumbnailUrl.artworkAt(ROW_ART_PX))
                        .size(decodePx, decodePx)
                        .crossfade(false)
                        .memoryCacheKey("thumb_${thumbnailUrl}_$decodePx")
                        .placeholderMemoryCacheKey("thumb_${thumbnailUrl}_$decodePx")
                        .build()
                }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onState = { state ->
                        if (state is coil3.compose.AsyncImagePainter.State.Error) {
                            com.music.bitchord.ui.components.FailedArtworkCache.markFailed(thumbnailUrl)
                        }
                    },
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(0.8.dp, coverBorder, RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
            }
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isPlaying) {
                        SearchPlayingBars()
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Pause,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) PlayingAccent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onLongPress != null) {
            RowMoreButton(onClick = onLongPress)
        }
    }
}

/**
 * Listen now's large heading, with the wordmark stacked above it.
 *
 * Only the home tab carries it — the top bar no longer shows the logo, so this
 * is where the app's mark lives. Its height is taken from the heading's own
 * font size rather than a fixed dp, so the two keep their proportion under the
 * system font scale.
 */
@Composable
private fun HomeTitle(
    title: String,
    wordmark: @Composable () -> Unit,
    onListenTogetherClick: (() -> Unit)? = null,
    onHistoryClick: (() -> Unit)? = null,
    hasDownloadError: Boolean = false,
    activeDownloadsCount: Int = 0,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.padding(horizontal = PAGE_GUTTER).padding(top = 2.dp, bottom = 4.dp)) {
        Row(
            modifier = Modifier
                .padding(bottom = 4.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Height fixed; the wordmark applies its own 800x275 ratio.
            Box(
                modifier = Modifier.height(36.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                wordmark()
            }
            if (onHistoryClick != null || onListenTogetherClick != null) {
                Spacer(Modifier.weight(1f))
                val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onHistoryClick != null) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .liquidGlassCard(shape = CircleShape, isLight = isLight)
                                .then(
                                    if (hasDownloadError) {
                                        Modifier.border(
                                            width = 1.5.dp,
                                            color = Color(0xFFFF4D4F),
                                            shape = CircleShape,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable(onClick = onHistoryClick),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (hasDownloadError) Icons.Rounded.ErrorOutline else Icons.Rounded.History,
                                contentDescription = "History",
                                tint = when {
                                    hasDownloadError -> Color(0xFFFF4D4F)
                                    isLight -> Color(0xFF1E1E1E)
                                    else -> Color.White
                                },
                                modifier = Modifier.size(20.dp),
                            )
                            if (hasDownloadError) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(8.dp)
                                        .background(Color(0xFFFF4D4F), CircleShape),
                                )
                            } else if (activeDownloadsCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(8.dp)
                                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                                )
                            }
                        }
                    }
                    if (onListenTogetherClick != null) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .liquidGlassCard(shape = CircleShape, isLight = isLight)
                                .clickable(onClick = onListenTogetherClick),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Groups,
                                contentDescription = "Listen together",
                                tint = if (isLight) Color(0xFF1E1E1E) else Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
        // The heading itself. It was accepted as a parameter and never
        // drawn, so hub pages (Playlists / All your mixes / a see-all
        // shelf) opened with no title at all — only the wordmark.
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
        )
    }
}

/** The wordmark's height against the heading's font size. */
private const val LOGO_TO_FONT = 1.1f


/**
 * Shared by the home feed, Explore and Library so headings line up across tabs.
 *
 * [onShowAll] is only ever set on Library, whose rows stop at five cards
 * rather than running the shelf's whole length — see [LibraryGridShelf].
 * Home and Explore never pass it, so their heading is unchanged.
 */
@Composable
internal fun SectionHeader(
    title: String,
    subtitle: String = "",
    onShowAll: (() -> Unit)? = null,
    onRefresh: (() -> Unit)? = null,
    isRefreshing: Boolean = false,
) {
    val displayTitle = localizeShelfTitle(title)
    val displaySubtitle = localizeShelfSubtitle(subtitle)
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Row(
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (displaySubtitle.isNotBlank()) {
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onRefresh != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .liquidGlassCard(shape = CircleShape, isLight = isLight)
                    .clickable(enabled = !isRefreshing, onClick = onRefresh),
                contentAlignment = Alignment.Center,
            ) {
                // The infinite transition exists only while a refresh is
                // actually running (Phase 5): every header used to create
                // one — and keep a frame clock subscription — just to hold
                // a static icon at rotation 0.
                if (isRefreshing) {
                    val infiniteTransition = rememberInfiniteTransition(label = "refreshSpin")
                    val spinAngle by infiniteTransition.animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 850, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                        label = "refreshAngle",
                    )
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh recommendations",
                        tint = if (isLight) Color(0xFF1E1E1E) else Color.White,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = spinAngle },
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh recommendations",
                        tint = if (isLight) Color(0xFF1E1E1E) else Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        if (onShowAll != null) {
            Text(
                text = stringResource(Res.string.show_all),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(onClick = onShowAll)
                    .padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
            )
        }
    }
}

/**
 * Compact, multi-card center-focused 3D Coverflow Carousel for the active Time-of-Day Mix
 * (Morning Energy / Afternoon Flow / Evening Chill / Your Late Night Mix).
 * Shows 3-4 compact cards simultaneously with the center card highlighted (1.0f scale,
 * 1.5.dp primary glass border) and side cards smoothly scaled down (0.84f, 0.62f alpha).
 */
@Composable
private fun SlimTimeOfDayPill(
    shelf: HomeShelf,
    listState: LazyListState,
    onItemClick: (ShelfItem) -> Unit,
    onAutoMixClick: (() -> Unit)? = null,
) {
    val items = shelf.items
    if (items.isEmpty()) return

    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val primary = MaterialTheme.colorScheme.primary
    val startPage = remember(items.size) {
        val mid = Int.MAX_VALUE / 2
        mid - (mid % items.size)
    }
    val pagerState = rememberPagerState(
        initialPage = startPage,
        pageCount = { if (items.isEmpty()) 0 else Int.MAX_VALUE },
    )
    val scope = rememberCoroutineScope()

    // Fresh-mix feedback for the Auto Mix pill: every tap spins the shuffle
    // icon and pulses the pill, and a re-tap briefly confirms that a freshly
    // rotated mix was queued (each tap really does take the next rotation —
    // see RecommendationEngine's Auto Mix tap count).
    val haptic = LocalHapticFeedback.current
    var autoMixTaps by remember { mutableStateOf(0) }
    var showFreshMix by remember { mutableStateOf(false) }
    val autoMixIconRotation = remember { Animatable(0f) }
    val autoMixPillScale by animateFloatAsState(
        targetValue = if (showFreshMix) 1.06f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "autoMixPillScale",
    )
    LaunchedEffect(autoMixTaps) {
        if (autoMixTaps == 0) return@LaunchedEffect
        showFreshMix = true
        autoMixIconRotation.animateTo(
            targetValue = autoMixIconRotation.value + 360f,
            animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing),
        )
        delay(1_400L)
        showFreshMix = false
    }

    // Auto-advance only while the app is RESUMED, motion is allowed and
    // the pill is actually on screen: this delay loop otherwise pages the
    // shelf with the screen off, under the raised player sheet, and while
    // scrolled past it (the lazy item stays composed in the prefetch
    // window), burning a 750ms animation nobody sees every 3s.
    val foreground = rememberIsForeground()
    val reduceAnimation by com.music.bitchord.ui.player.PlayerSettings.reduceAnimation
        .collectAsStateWithLifecycle()
    var pillVisible by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.any { it.key == "home-time-of-day-pill" }
        }.collect { pillVisible = it }
    }
    val pageAnimationsEnabled =
        androidx.compose.runtime.rememberUpdatedState(
            com.music.bitchord.ui.components.LocalPageAnimationsEnabled.current,
        )
    LaunchedEffect(items.size, foreground, reduceAnimation, pillVisible) {
        if (items.size <= 1 || !foreground || reduceAnimation || !pillVisible) {
            return@LaunchedEffect
        }
        while (true) {
            delay(3_000L)
            // Skip starting an advance under the player sheet; an
            // in-flight one finishes (cancelling could rest mid-page).
            if (!pagerState.isScrollInProgress && pageAnimationsEnabled.value) {
                pagerState.animateScrollToPage(
                    page = pagerState.currentPage + 1,
                    animationSpec = tween(durationMillis = 750, easing = FastOutSlowInEasing),
                )
            }
        }
    }

    val cardShape = RoundedCornerShape(18.dp)
    val sideBorder = if (isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.16f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = shelf.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = autoMixPillScale
                        scaleY = autoMixPillScale
                    }
                    .clip(RoundedCornerShape(50))
                    .background(primary.copy(alpha = if (isLight) 0.14f else 0.22f))
                    .border(
                        0.6.dp,
                        primary.copy(
                            alpha = if (LocalDynamicTheme.current) 0.32f else 0.45f,
                        ),
                        RoundedCornerShape(50),
                    )
                    .clickable(enabled = onAutoMixClick != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        autoMixTaps++
                        onAutoMixClick?.invoke()
                    }
                    .animateContentSize(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    )
                    .padding(horizontal = 9.dp, vertical = 2.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = null,
                        tint = if (isLight) primary else Color.White,
                        modifier = Modifier
                            .size(13.dp)
                            .graphicsLayer { rotationZ = autoMixIconRotation.value },
                    )
                    if (showFreshMix) {
                        Spacer(Modifier.width(3.dp))
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = if (isLight) primary else Color.White,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = when {
                            showFreshMix && autoMixTaps > 1 -> "Fresh mix queued"
                            showFreshMix -> "Mix queued"
                            else -> "Auto Mix"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (isLight) primary else Color.White,
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val cardWidth = 110.dp
            val centeredPadding = ((maxWidth - cardWidth) / 2).coerceAtLeast(PAGE_GUTTER)
            HorizontalPager(
                state = pagerState,
                pageSize = PageSize.Fixed(cardWidth),
                contentPadding = PaddingValues(horizontal = centeredPadding),
                pageSpacing = 4.dp,
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp),
            ) { page ->
                val item = items[page % items.size]
                // Only the page index is read in composition (border and
                // play badge); the per-frame offset fraction is read
                // inside graphicsLayer below so scrolling the pager does
                // not recompose every visible card each frame.
                val isFront = page == pagerState.currentPage

                Column(
                    modifier = Modifier
                        .width(cardWidth)
                        .zIndex(if (isFront) 2f else 1f)
                        .graphicsLayer {
                            val signedOffset =
                                (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
                            val absOffset = signedOffset.absoluteValue
                            val scale = when {
                                absOffset <= 1f -> 1.04f - (0.16f * absOffset)
                                else -> 0.88f - 0.12f * (absOffset - 1f).coerceAtMost(1f)
                            }
                            scaleX = scale
                            scaleY = scale
                            alpha = when {
                                absOffset <= 1f -> 1.0f - (0.28f * absOffset)
                                else -> 0.72f - 0.30f * (absOffset - 1f).coerceAtMost(1f)
                            }
                            rotationY = (-signedOffset * 14f).coerceIn(-18f, 18f)
                            translationY = absOffset.coerceAtMost(2f) * 6.dp.toPx()
                            cameraDistance = 12f * density
                        }
                        .liquidGlassCard(shape = cardShape, isLight = isLight)
                        .border(
                            width = if (isFront) 1.5.dp else 0.8.dp,
                            color = if (isFront) primary.copy(alpha = 0.82f) else sideBorder,
                            shape = cardShape,
                        )
                        .clickable {
                            if (isFront) {
                                onItemClick(item)
                            } else {
                                scope.launch {
                                    pagerState.animateScrollToPage(
                                        page = page,
                                        animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing),
                                    )
                                }
                            }
                        }
                        .padding(7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(0.8.dp, sideBorder, RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        val thumb = item.thumbnailUrl
                        if (thumb.isNullOrBlank() || FailedArtworkCache.isFailed(thumb)) {
                            DefaultCoverTile(
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            val context = LocalPlatformContext.current
                            val req = remember(thumb) {
                                ImageRequest.Builder(context)
                                    .data(thumb.artworkAt(CARD_ART_PX))
                                    .placeholderMemoryCacheKey("home_" + thumb)
                                    .crossfade(false)
                                    .build()
                            }
                            AsyncImage(
                                model = req,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                onState = { st ->
                                    if (st is AsyncImagePainter.State.Error) {
                                        FailedArtworkCache.markFailed(thumb)
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (isFront) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(5.dp)
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.56f))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.45f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Play ${item.title}",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (isFront) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = item.subtitle.ifBlank { shelf.subtitle },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/**
 * Horizontal numbered/ranked carousel of cards (#1, #2, #3...) for "Trending songs for you"
 * so it is visually distinct from "Listen again".
 */
@Composable
private fun RankedTrendingShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
) {
    val primary = MaterialTheme.colorScheme.primary
    val dynamic = LocalDynamicTheme.current
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Column(Modifier.padding(bottom = 18.dp)) {
        SectionHeader(shelf.title, shelf.subtitle)
        val isCurrentItem = remember(shelf.items, currentSong?.videoId, currentSong?.title, currentSong?.artist) {
            shelf.items.playingItemMatcher(currentSong)
        }
        val itemKeys = remember(shelf.items) {
            stableOccurrenceKeys(shelf.items) { "ranked-${shelfItemId(it)}" }
        }
        ShelfRow(
            stateKey = shelf.title,
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(
                shelf.items,
                key = { position, _ -> itemKeys[position] },
                contentType = { _, _ -> "ranked_trending_card" },
            ) { index, item ->
                Box {
                    val current = isCurrentItem(item)
                    ShelfCard(
                        item = item,
                        onClick = rememberItemClick(item, onItemClick),
                        onLongPress = rememberItemLongPress(item, onItemLongPress),
                        isCurrent = current,
                        isPlaying = current && isPlaying,
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(14.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (index < 3) {
                                    primary.copy(alpha = 0.90f)
                                } else if (isLight) {
                                    Color.Black.copy(alpha = 0.72f)
                                } else {
                                    Color(0xFF141820).copy(alpha = 0.85f)
                                },
                            )
                            .border(0.8.dp, Color.White.copy(alpha = 0.40f), RoundedCornerShape(50))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "#${index + 1}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.ExtraBold),
                            // On the graded Dynamic accent the readable
                            // pairing is onPrimary (>=4.5:1); white on the
                            // pale accent was ~1.7:1. Dark unchanged.
                            color = if (dynamic && index < 3) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                Color.White
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Featured Glass Spotlight Hero Card for "Your daily discover" / Top Recommendation,
 * followed by a compact horizontal row of remaining items.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpotlightDiscoverShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
) {
    val leadItem = shelf.items.firstOrNull() ?: return
    val restItems = shelf.items.drop(1)
    val restKeys = remember(restItems) {
        stableOccurrenceKeys(restItems) { shelfItemId(it) }
    }
    val isCurrentItem = remember(shelf.items, currentSong?.videoId, currentSong?.title, currentSong?.artist) {
        shelf.items.playingItemMatcher(currentSong)
    }
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val primary = MaterialTheme.colorScheme.primary
    val cardShape = RoundedCornerShape(20.dp)
    val glassBorder = if (isLight) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.24f)
    val leadCurrent = isCurrentItem(leadItem)
    val leadPlaying = leadCurrent && isPlaying

    Column(Modifier.padding(bottom = 18.dp)) {
        SectionHeader(shelf.title, shelf.subtitle)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER)
                .height(122.dp)
                .clip(cardShape)
                .border(1.dp, glassBorder, cardShape)
                .background(if (isLight) Color(0xFFF2F4F8).copy(alpha = 0.95f) else MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f))
                .longPressMenuClickable(
                    onClick = rememberItemClick(leadItem, onItemClick),
                    onLongClick = rememberItemLongPress(leadItem, onItemLongPress),
                )
                .contextClick(rememberItemLongPress(leadItem, onItemLongPress)),
        ) {
            if (!leadItem.thumbnailUrl.isNullOrBlank() && !FailedArtworkCache.isFailed(leadItem.thumbnailUrl)) {
                val context = LocalPlatformContext.current
                // CARD_ART_PX, shared with the thumb decode below: see
                // WideFeatureCard — a second HEADER_ART_PX bitmap under
                // this overlay buys nothing visible.
                val bgRequest = remember(leadItem.thumbnailUrl) {
                    ImageRequest.Builder(context)
                        .data(leadItem.thumbnailUrl.artworkAt(CARD_ART_PX))
                        .size(CARD_ART_PX)
                        .placeholderMemoryCacheKey("home_" + leadItem.thumbnailUrl)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = bgRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (isLight) 0.18f else 0.28f },
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            if (isLight) {
                                listOf(
                                    Color.White.copy(alpha = 0.88f),
                                    primary.copy(alpha = 0.08f),
                                    Color.White.copy(alpha = 0.92f),
                                )
                            } else {
                                listOf(
                                    MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f),
                                    primary.copy(alpha = 0.16f),
                                    MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f),
                                )
                            },
                        ),
                    ),
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(0.8.dp, glassBorder, RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    val isBrokenOrBlank = leadItem.thumbnailUrl.isNullOrBlank() || FailedArtworkCache.isFailed(leadItem.thumbnailUrl)
                    if (isBrokenOrBlank) {
                        DefaultCoverTile(
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        val context = LocalPlatformContext.current
                        val thumbRequest = remember(leadItem.thumbnailUrl) {
                            ImageRequest.Builder(context)
                                .data(leadItem.thumbnailUrl.artworkAt(CARD_ART_PX))
                                .size(CARD_ART_PX)
                                .placeholderMemoryCacheKey("home_" + leadItem.thumbnailUrl)
                                .crossfade(false)
                                .build()
                        }
                        AsyncImage(
                            model = thumbRequest,
                            contentDescription = leadItem.title,
                            contentScale = ContentScale.Crop,
                            onState = { st ->
                                if (st is AsyncImagePainter.State.Error) {
                                    FailedArtworkCache.markFailed(leadItem.thumbnailUrl)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    if (leadCurrent) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.35f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (leadPlaying) {
                                SearchPlayingBars()
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Pause,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(primary.copy(alpha = if (isLight) 0.14f else 0.24f))
                            .border(
                        0.6.dp,
                        primary.copy(
                            alpha = if (LocalDynamicTheme.current) 0.32f else 0.45f,
                        ),
                        RoundedCornerShape(50),
                    )
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "Daily Spotlight",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.4.sp,
                            ),
                            color = if (isLight) primary else Color.White,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = leadItem.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (leadCurrent) PlayingAccent else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = localizeCardSubtitle(leadItem.subtitle).ifBlank { "Curated pick for today" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.18f))
                        .border(1.dp, if (isLight) Color.Black.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.35f), CircleShape)
                        .clickable(onClick = rememberItemClick(leadItem, onItemClick)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (leadPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "Play",
                        tint = if (isLight) Color(0xFF1E1E1E) else Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
        if (restItems.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            ShelfRow(
                stateKey = shelf.title,
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(
                    restItems,
                    key = { position, _ -> restKeys[position] },
                    contentType = { _, _ -> "shelf_card" },
                ) { _, item ->
                    val current = isCurrentItem(item)
                    ShelfCard(
                        item = item,
                        onClick = rememberItemClick(item, onItemClick),
                        onLongPress = rememberItemLongPress(item, onItemLongPress),
                        isCurrent = current,
                        isPlaying = current && isPlaying,
                    )
                }
            }
        }
    }
}

/**
 * Horizontal pager of 3-row compact glassy track tiles for "Trending songs for you" / "Listen again".
 */
@Composable
private fun CompactTrackListShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
) {
    Column(Modifier.padding(bottom = 18.dp)) {
        SectionHeader(shelf.title, shelf.subtitle)
        val isCurrentItem = remember(shelf.items, currentSong?.videoId, currentSong?.title, currentSong?.artist) {
            shelf.items.playingItemMatcher(currentSong)
        }
        val columns = remember(shelf.items) {
            shelf.items.take(HOME_HISTORY_LIMIT).chunked(3)
        }
        val columnKeys = remember(columns) {
            stableOccurrenceKeys(columns) { column ->
                "compact-col-" + column.joinToString(",") { shelfItemId(it) }
            }
        }
        BoxWithConstraints {
            // Two columns per viewport, matching Recents: a three-row grid
            // shows six history rows without oversized full-width cards.
            val columnWidth = ((maxWidth - PAGE_GUTTER * 2f - 12.dp) / 2f)
                .coerceIn(140.dp, 340.dp)
            ShelfRow(
                stateKey = shelf.title,
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(
                    columns,
                    key = { position, _ -> columnKeys[position] },
                    contentType = { _, _ -> "compact_track_column" },
                ) { _, column ->
                    Column(
                        modifier = Modifier.width(columnWidth),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        column.forEach { item ->
                            val current = isCurrentItem(item)
                            CompactTrackRow(
                                title = item.title,
                                subtitle = localizeCardSubtitle(item.subtitle),
                                thumbnailUrl = item.thumbnailUrl,
                                onClick = rememberItemClick(item, onItemClick),
                                onLongPress = rememberItemLongPress(item, onItemLongPress),
                                isCurrent = current,
                                isPlaying = current && isPlaying,
                            )
                        }
                    }
                }
            }
        }
    }
}
@Composable
internal fun localizeShelfTitle(title: String): String {
    val trimmed = title.trim()
    return when {
        trimmed.equals("Recents", ignoreCase = true) ||
            trimmed.equals("Recently played", ignoreCase = true) ||
            trimmed.equals("Gần đây", ignoreCase = true) ||
            trimmed.equals("最近", ignoreCase = true) ->
            stringResource(Res.string.shelf_recents)
        trimmed.equals("Playlists", ignoreCase = true) ||
            trimmed.equals("Danh sách phát", ignoreCase = true) ||
            trimmed.equals("再生リスト", ignoreCase = true) ->
            stringResource(Res.string.playlists)
        trimmed.equals("Albums", ignoreCase = true) ||
            trimmed.equals("Album", ignoreCase = true) ||
            trimmed.equals("アルバム", ignoreCase = true) ->
            stringResource(Res.string.albums)
        trimmed.equals("Artists", ignoreCase = true) ||
            trimmed.equals("Nghệ sĩ", ignoreCase = true) ||
            trimmed.equals("アーティスト", ignoreCase = true) ->
            stringResource(Res.string.artists)
        trimmed.equals("Subscriptions", ignoreCase = true) ||
            trimmed.equals("Đã đăng ký", ignoreCase = true) ||
            trimmed.equals("登録チャンネル", ignoreCase = true) ->
            stringResource(Res.string.subscriptions)
        trimmed.equals("Trending community playlists", ignoreCase = true) ||
            trimmed.equals("Danh sách phát cộng đồng thịnh hành", ignoreCase = true) ||
            trimmed.equals("Danh sách phát thịnh hành trong cộng đồng người dùng", ignoreCase = true) ||
            trimmed.equals("急上昇のコミュニティ再生リスト", ignoreCase = true) ->
            stringResource(Res.string.shelf_trending_community_playlists)
        trimmed.equals("Featured playlists for you", ignoreCase = true) ||
            trimmed.equals("Danh sách phát đề xuất cho bạn", ignoreCase = true) ||
            trimmed.equals("Danh sách phát nổi bật dành cho bạn", ignoreCase = true) ||
            trimmed.equals("おすすめの再生リスト", ignoreCase = true) ->
            stringResource(Res.string.shelf_featured_playlists_for_you)
        trimmed.equals("Quick picks", ignoreCase = true) ||
            trimmed.equals("Lựa chọn nhanh", ignoreCase = true) ||
            trimmed.equals("Chọn nhanh đài phát", ignoreCase = true) ||
            trimmed.equals("クイック ミックス", ignoreCase = true) ||
            trimmed.equals("দ্রুত পছন্দ", ignoreCase = true) ||
            trimmed.equals("দ্রুত বাছাই", ignoreCase = true) ||
            trimmed.equals("সেরা বাছাই", ignoreCase = true) ||
            trimmed.equals("Schnellauswahl", ignoreCase = true) ||
            trimmed.equals("Selección rápida", ignoreCase = true) ||
            trimmed.equals("Sélection rapide", ignoreCase = true) ||
            trimmed.equals("快速选择", ignoreCase = true) ||
            trimmed.equals("快速選擇", ignoreCase = true) ->
            stringResource(Res.string.shelf_quick_picks)
        trimmed.equals("Listen again", ignoreCase = true) ||
            trimmed.equals("Nghe lại", ignoreCase = true) ||
            trimmed.equals("もう一度聴く", ignoreCase = true) ->
            stringResource(Res.string.shelf_listen_again)
        trimmed.equals("Mixed for you", ignoreCase = true) ||
            trimmed.equals("Dành riêng cho bạn", ignoreCase = true) ||
            trimmed.equals("ミックス", ignoreCase = true) ->
            stringResource(Res.string.shelf_mixed_for_you)
        trimmed.equals("Forgotten favorites", ignoreCase = true) ||
            trimmed.equals("Giai điệu quen thuộc", ignoreCase = true) ||
            trimmed.equals("よく聴いたお気に入りの曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_forgotten_favorites)
        trimmed.equals("Recommended music videos", ignoreCase = true) ||
            trimmed.equals("Video âm nhạc đề xuất", ignoreCase = true) ||
            trimmed.equals("おすすめのミュージック ビデオ", ignoreCase = true) ->
            stringResource(Res.string.shelf_recommended_music_videos)
        trimmed.equals("From your library", ignoreCase = true) ||
            trimmed.equals("Từ thư viện của bạn", ignoreCase = true) ||
            trimmed.equals("ライブラリから", ignoreCase = true) ->
            stringResource(Res.string.shelf_from_your_library)
        trimmed.equals("Charts", ignoreCase = true) ||
            trimmed.equals("Bảng xếp hạng", ignoreCase = true) ||
            trimmed.equals("チャート", ignoreCase = true) ->
            stringResource(Res.string.shelf_charts)
        trimmed.equals("New releases", ignoreCase = true) ||
            trimmed.equals("Bản phát hành mới", ignoreCase = true) ||
            trimmed.equals("最新リリース", ignoreCase = true) ->
            stringResource(Res.string.shelf_new_releases)
        trimmed.equals("Top music videos", ignoreCase = true) ||
            trimmed.equals("Video âm nhạc hàng đầu", ignoreCase = true) ||
            trimmed.equals("人気のミュージック ビデオ", ignoreCase = true) ->
            stringResource(Res.string.shelf_top_music_videos)
        trimmed.equals("For you", ignoreCase = true) ||
            trimmed.equals("Dành cho bạn", ignoreCase = true) ||
            trimmed.equals("あなたへのおすすめ", ignoreCase = true) ->
            stringResource(Res.string.shelf_for_you)
        trimmed.equals("Hits today", ignoreCase = true) ||
            trimmed.equals("Today's Hits", ignoreCase = true) ||
            trimmed.equals("Bản hit hôm nay", ignoreCase = true) ||
            trimmed.equals("今日のヒット曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_hits_today)
        trimmed.equals("Artists on the rise", ignoreCase = true) ||
            trimmed.equals("Nghệ sĩ đang lên", ignoreCase = true) ->
            stringResource(Res.string.shelf_artists_on_the_rise)
        trimmed.equals("Concerts", ignoreCase = true) ||
            trimmed.equals("Buổi hòa nhạc", ignoreCase = true) ||
            trimmed.equals("コンサート", ignoreCase = true) ->
            stringResource(Res.string.shelf_concerts)
        trimmed.startsWith("Shorts", ignoreCase = true) ||
            trimmed.equals("Shorts nổi bật", ignoreCase = true) ||
            trimmed.equals("ショート", ignoreCase = true) ->
            stringResource(Res.string.shelf_shorts)
        trimmed.equals("Trending", ignoreCase = true) ||
            trimmed.equals("Thịnh hành", ignoreCase = true) ||
            trimmed.equals("急上昇", ignoreCase = true) ->
            stringResource(Res.string.shelf_trending)
        else -> title
    }
}
@Composable
internal fun localizeShelfSubtitle(subtitle: String): String {
    val trimmed = subtitle.trim()
    return when {
        trimmed.equals("TOP TUNES RIGHT NOW", ignoreCase = true) ||
            trimmed.equals("Top tunes right now", ignoreCase = true) ||
            trimmed.equals("Giai điệu hàng đầu hiện nay", ignoreCase = true) ||
            trimmed.equals("注目の曲", ignoreCase = true) ->
            stringResource(Res.string.shelf_top_tunes_right_now)
        trimmed.equals("From the community", ignoreCase = true) ||
            trimmed.equals("Từ cộng đồng", ignoreCase = true) ||
            trimmed.equals("コミュニティより", ignoreCase = true) ->
            stringResource(Res.string.shelf_from_the_community)
        trimmed.equals("YouTube Charts", ignoreCase = true) ||
            trimmed.equals("Bảng xếp hạng YouTube", ignoreCase = true) ||
            trimmed.equals("YouTube チャート", ignoreCase = true) ->
            stringResource(Res.string.shelf_youtube_charts)
        else -> subtitle
    }
}

@Composable
internal fun localizeCardSubtitle(subtitle: String): String {
    if (subtitle.isBlank()) return subtitle
    val delimiter = " • "
    val parts = subtitle.split(delimiter)
    val songLabel = stringResource(Res.string.shelf_song_item)
    val singleLabel = stringResource(Res.string.shelf_single)
    val chartLabel = stringResource(Res.string.shelf_chart)
    val playlistLabel = stringResource(Res.string.playlist)
    val localizedParts = parts.map { part ->
        val trimmed = part.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        when {
            trimmed.equals("Song", ignoreCase = true) || trimmed.equals("Titre", ignoreCase = true) ||
                trimmed.equals("Bài hát", ignoreCase = true) || trimmed.equals("曲", ignoreCase = true) -> songLabel
            trimmed.equals("Single", ignoreCase = true) || trimmed.equals("Đĩa đơn", ignoreCase = true) ||
                trimmed.equals("シングル", ignoreCase = true) -> singleLabel
            trimmed.equals("Chart", ignoreCase = true) || trimmed.equals("Bảng xếp hạng", ignoreCase = true) ||
                trimmed.equals("チャート", ignoreCase = true) -> chartLabel
            trimmed.equals("Playlist", ignoreCase = true) || trimmed.equals("Danh sách phát", ignoreCase = true) ||
                trimmed.equals("再生リスト", ignoreCase = true) -> playlistLabel
            lower.endsWith(" views") || lower.endsWith(" view") || lower.endsWith(" lượt xem") ||
                lower.endsWith(" 回視聴") || lower.endsWith("回視聴") -> {
                val count = trimmed.substringBeforeLast(' ', "").trim()
                if (count.any { it.isDigit() }) stringResource(Res.string.card_views_format, count) else part
            }
            lower.endsWith(" plays") || lower.endsWith(" play") || lower.endsWith(" lượt phát") ||
                lower.endsWith(" 回再生") || lower.endsWith("回再生") -> {
                val count = trimmed.substringBeforeLast(' ', "").trim()
                if (count.any { it.isDigit() }) stringResource(Res.string.card_plays_format, count) else part
            }
            lower.endsWith(" songs") || lower.endsWith(" song") || lower.endsWith(" bài hát") ||
                lower.endsWith(" 曲") || lower.endsWith("曲") -> {
                val count = trimmed.substringBeforeLast(' ', "").trim()
                if (count.any { it.isDigit() }) stringResource(Res.string.card_songs_format, count) else part
            }
            else -> part
        }
    }
    return localizedParts.joinToString(delimiter)
}

@Composable
private fun HeroShelf(
    shelf: HomeShelf,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
) {
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(shelf.title, shelf.subtitle)
        val isCurrentItem = remember(shelf.items, currentSong?.videoId, currentSong?.title, currentSong?.artist) {
            shelf.items.playingItemMatcher(currentSong)
        }
        val itemKeys = remember(shelf.items) {
            stableOccurrenceKeys(shelf.items) { shelfItemId(it) }
        }
        // Measured rather than taken as a share of the parent, because the card
        // has a ceiling as well as a fraction — see [heroCardWidth]. A fixed
        // width is also the only one of the two the aspect ratio below can turn
        // into a height, so the card keeps its shape however it was arrived at.
        BoxWithConstraints {
            val cardWidth = heroCardWidth(maxWidth)
            ShelfRow(
                stateKey = shelf.title,
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(
                    shelf.items,
                    key = { position, _ -> itemKeys[position] },
                    contentType = { _, _ -> "hero_card" },
                ) { _, item ->
                    val current = isCurrentItem(item)
                    HeroCard(
                        item = item,
                        onClick = rememberItemClick(item, onItemClick),
                        onLongPress = rememberItemLongPress(item, onItemLongPress),
                        modifier = Modifier.width(cardWidth),
                        isCurrent = current,
                        isPlaying = current && isPlaying,
                    )
                }
            }
        }
    }
}

/** Big card: artwork with the caption laid over a scrim, as on Listen Now. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HeroCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
) {
    Box(
        modifier = modifier
            .aspectRatio(HERO_CARD_RATIO)
            .clip(RoundedCornerShape(18.dp))
            .thumbnailBorder(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress),
    ) {
        val isBrokenOrBlank = item.thumbnailUrl.isNullOrBlank() || com.music.bitchord.ui.components.FailedArtworkCache.isFailed(item.thumbnailUrl)
        if (isBrokenOrBlank) {
            com.music.bitchord.ui.components.DefaultCoverTile(
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            val context = coil3.compose.LocalPlatformContext.current
            val imageRequest = remember(item.thumbnailUrl) {
                coil3.request.ImageRequest.Builder(context)
                    .data(item.thumbnailUrl.artworkAt(HEADER_ART_PX))
                    .placeholderMemoryCacheKey("home_" + item.thumbnailUrl)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onState = { state ->
                    if (state is coil3.compose.AsyncImagePainter.State.Error) {
                        com.music.bitchord.ui.components.FailedArtworkCache.markFailed(item.thumbnailUrl)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (isCurrent) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                if (isPlaying) {
                    SearchPlayingBars()
                } else {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.60f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.30f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Pause,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomStart)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                    ),
                )
                .padding(start = 16.dp, end = 16.dp, top = 34.dp, bottom = 14.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleLarge,
                color = if (isCurrent) PlayingAccent else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                val displaySubtitle = localizeCardSubtitle(item.subtitle)
                Text(
                    text = displaySubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * [leadingCard] rides at the head of the row, ahead of the content — the
 * Library tab's "New playlist" tile, which belongs among the playlists rather
 * than in a bar somewhere above them. [onItemLongPress] opens the album /
 * playlist menu, and is null only where a card points at something with no
 * track list behind it to act on.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Shelf(
    shelf: HomeShelf,
    onShowAll: (() -> Unit)? = null,
    onItemClick: (ShelfItem) -> Unit,
    onItemLongPress: ((ShelfItem) -> Unit)? = null,
    leadingCard: (@Composable () -> Unit)? = null,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    isRefreshing: Boolean = false,
    cardStyle: ShelfCardStyle = ShelfCardStyle.DEFAULT,
) {
    Column(Modifier.padding(bottom = 18.dp)) {
        SectionHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onShowAll = onShowAll,
            onRefresh = onRefresh,
            isRefreshing = isRefreshing,
        )
        val isCurrentItem = remember(shelf.items, currentSong?.videoId, currentSong?.title, currentSong?.artist) {
            shelf.items.playingItemMatcher(currentSong)
        }
        val itemKeys = remember(shelf.items) {
            stableOccurrenceKeys(shelf.items) { shelfItemId(it) }
        }
        ShelfRow(
            stateKey = shelf.title,
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            leadingCard?.let { card -> item(key = "leading", contentType = "leading_card") { card() } }
            itemsIndexed(
                shelf.items,
                key = { position, _ -> itemKeys[position] },
                contentType = { _, _ -> "shelf_card" },
            ) { _, item ->
                val current = isCurrentItem(item)
                ShelfCard(
                    item = item,
                    onClick = rememberItemClick(item, onItemClick),
                    onLongPress = rememberItemLongPress(item, onItemLongPress),
                    isCurrent = current,
                    isPlaying = current && isPlaying,
                    cardStyle = cardStyle,
                )
            }
        }
    }
}

/**
 * A card that isn't a thing yet — the dashed "New playlist" tile at the head
 * of the Library's playlist row, sized to sit in line with the covers beside
 * it rather than as a button bolted above them.
 */
@Composable
internal fun NewShelfCard(
    icon: ImageVector,
    label: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    /** A full-colour mark drawn in place of [icon], for a card that stands for a brand. */
    logo: DrawableResource? = null,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val cardShape = RoundedCornerShape(18.dp)

    Column(
        modifier = modifier
            .liquidGlassCard(shape = cardShape, isLight = isLight)
            .clickable(onClick = onClick)
            .padding(8.dp),
    ) {
        val coverBorder = if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.14f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp))
                .border(0.8.dp, coverBorder, RoundedCornerShape(14.dp))
                .background(if (isLight) Color.Black.copy(alpha = 0.04f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
            contentAlignment = Alignment.Center,
        ) {
            if (logo != null) {
                // The mark is a disc with the bars cut out, so tinting it
                // leaves the bars clear: white on dark, black on light.
                Icon(
                    painter = painterResource(logo),
                    contentDescription = null,
                    tint = if (isLight) Color(0xFF1DB954) else Color(0xFF1ED760),
                    modifier = Modifier.size(40.dp),
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A device-folder card: mesh gradient in the folder's colours with its glyph
 * on top. One composable for local music, WebDAV and SMB rather than three
 * copies of the same box.
 */
@Composable
private fun ServiceCard(colors: List<Color>, trackKey: String, icon: ImageVector) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val palette = remember { MeshPalette(colors) }
    val coverBorder = if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.14f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .border(0.8.dp, coverBorder, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
    ) {
        MeshGradientBackground(
            palette = palette,
            trackKey = trackKey,
            animated = false,
            continuous = false,
            blurRadius = 24.dp,
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(40.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShelfCard(
    item: ShelfItem,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    /** Set on a Library playlist card that's in [AppSettings.pinnedPlaylists][com.music.bitchord.data.settings.AppSettings.pinnedPlaylists]. */
    isPinned: Boolean = false,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    cardStyle: ShelfCardStyle = ShelfCardStyle.DEFAULT,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val cardShape = RoundedCornerShape(18.dp)
    val coverBorder = if (isLight) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.14f)
    // Dynamic grading: the selected/mix hero rim drops from a loud
    // mint/lavender outline to a crisp tonal accent hairline; Dark keeps
    // its exact previous alphas.
    val dynamic = LocalDynamicTheme.current
    val mixBorderModifier = if (cardStyle == ShelfCardStyle.MIX_RECAP) {
        Modifier.border(
            width = 1.dp,
            brush = Brush.linearGradient(
                listOf(
                    primary.copy(alpha = if (dynamic) 0.40f else 0.58f),
                    Color.White.copy(alpha = if (isLight) 0.45f else 0.32f),
                    secondary.copy(alpha = if (dynamic) 0.26f else 0.42f),
                ),
            ),
            shape = cardShape,
        )
    } else {
        Modifier
    }

    Column(
        modifier = modifier
            .liquidGlassCard(shape = cardShape, isLight = isLight)
            .then(mixBorderModifier)
            .longPressMenuClickable(onClick = onClick, onLongClick = onLongPress)
            .contextClick(onLongPress)
            .padding(8.dp),
    ) {
        when {
            item.browseId in listOf("VLLM", "LM") || item.title.equals("Liked Music", ignoreCase = true) -> {
                val primary = MaterialTheme.colorScheme.primary
                val secondary = MaterialTheme.colorScheme.secondary
                val tertiary = MaterialTheme.colorScheme.tertiary
                val surface = MaterialTheme.colorScheme.surfaceContainerHigh
                val palette = remember(primary, secondary, tertiary, surface) {
                    MeshPalette(listOf(primary, secondary, tertiary, surface))
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .border(0.8.dp, coverBorder, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    val likedArt = item.thumbnailUrl?.takeIf {
                        it.isNotBlank() &&
                            !com.music.bitchord.ui.components.FailedArtworkCache.isFailed(it)
                    }
                    if (likedArt != null) {
                        // The listener's actual liked cover, not a generic
                        // placeholder: a small heart badge keeps the card
                        // recognisable as Liked Music.
                        val context = coil3.compose.LocalPlatformContext.current
                        val imageRequest = remember(likedArt) {
                            coil3.request.ImageRequest.Builder(context)
                                .data(likedArt.artworkAt(CARD_ART_PX))
                                .placeholderMemoryCacheKey("home_" + likedArt)
                                .crossfade(false)
                                .build()
                        }
                        AsyncImage(
                            model = imageRequest,
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            onState = { state ->
                                if (state is coil3.compose.AsyncImagePainter.State.Error) {
                                    com.music.bitchord.ui.components.FailedArtworkCache.markFailed(likedArt)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                                .clip(CircleShape)
                                .background(primary.copy(alpha = 0.85f))
                                .padding(5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Favorite,
                                contentDescription = null,
                                tint = if (dynamic) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    Color.White
                                },
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    } else {
                        MeshGradientBackground(
                            palette = palette,
                            trackKey = "liked_music_${primary.hashCode()}",
                            animated = false,
                            continuous = false,
                            blurRadius = 24.dp,
                        )
                        Icon(
                            imageVector = Icons.Rounded.Favorite,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    if (isCurrent) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.35f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isPlaying) {
                                SearchPlayingBars()
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.60f))
                                        .border(0.8.dp, Color.White.copy(alpha = 0.30f), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Pause,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item.browseId == "local:downloads" -> {
                val palette = remember { MeshPalette(listOf(Color(0xFF1E3C72), Color(0xFF2A5298))) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .border(0.8.dp, coverBorder, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    MeshGradientBackground(
                        palette = palette,
                        trackKey = "local:downloads",
                        animated = false,
                        continuous = false,
                        blurRadius = 24.dp,
                    )
                    Icon(
                        imageVector = BitChordIcons.Download,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            item.browseId == "local:all" -> ServiceCard(
                colors = listOf(Color(0xFF134E5E), Color(0xFF71B280)),
                trackKey = "local:all",
                icon = Icons.Rounded.LibraryMusic,
            )
            item.browseId == "local:cache" -> ServiceCard(
                colors = listOf(Color(0xFF42275A), Color(0xFF734B6D)),
                trackKey = "local:cache",
                icon = Icons.Rounded.Cached,
            )
            item.browseId == "local:webdav" -> ServiceCard(
                colors = listOf(Color(0xFF3A1C71), Color(0xFFD76D77)),
                trackKey = "local:webdav",
                icon = Icons.Rounded.Folder,
            )
            item.browseId == "local:smb" -> ServiceCard(
                colors = listOf(Color(0xFF0F2027), Color(0xFF2C5364)),
                trackKey = "local:smb",
                icon = Icons.Rounded.Storage,
            )
            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f),
                ) {
                    if (cardStyle == ShelfCardStyle.VINYL_ALBUM) {
                        // Peeking circular vinyl disc rim behind the right edge of the sleeve
                        Box(
                            modifier = Modifier
                                .fillMaxSize(0.88f)
                                .align(Alignment.CenterEnd)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(
                                            Color(0xFF28282C),
                                            Color(0xFF0E0E10),
                                            Color(0xFF1F1F24),
                                            Color(0xFF09090B),
                                        ),
                                    ),
                                )
                                .border(0.8.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(primary.copy(alpha = 0.72f))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.45f), CircleShape),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .then(
                                if (cardStyle == ShelfCardStyle.VINYL_ALBUM) {
                                    Modifier
                                        .fillMaxSize()
                                        .padding(end = 12.dp)
                                } else {
                                    Modifier.fillMaxSize()
                                },
                            )
                            .clip(RoundedCornerShape(14.dp))
                            .border(0.8.dp, coverBorder, RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        val isBrokenOrBlank = item.thumbnailUrl.isNullOrBlank() || com.music.bitchord.ui.components.FailedArtworkCache.isFailed(item.thumbnailUrl)
                        if (isBrokenOrBlank) {
                            com.music.bitchord.ui.components.DefaultCoverTile(
                                modifier = Modifier.fillMaxSize(),
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            )
                        } else {
                            val context = coil3.compose.LocalPlatformContext.current
                            val imageRequest = remember(item.thumbnailUrl) {
                                coil3.request.ImageRequest.Builder(context)
                                    .data(item.thumbnailUrl.artworkAt(CARD_ART_PX))
                                    .placeholderMemoryCacheKey("home_" + item.thumbnailUrl)
                                    .crossfade(false)
                                    .build()
                            }
                            AsyncImage(
                                model = imageRequest,
                                contentDescription = null,
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                onState = { state ->
                                    if (state is coil3.compose.AsyncImagePainter.State.Error) {
                                        com.music.bitchord.ui.components.FailedArtworkCache.markFailed(item.thumbnailUrl)
                                    }
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        if (cardStyle == ShelfCardStyle.VINYL_ALBUM) {
                            val albumBadge = when {
                                item.subtitle.contains("EP", ignoreCase = true) -> "EP"
                                item.subtitle.contains("Single", ignoreCase = true) -> "Single"
                                else -> "Album"
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.Black.copy(alpha = 0.62f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(50))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = albumBadge,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White,
                                )
                            }
                        } else if (cardStyle == ShelfCardStyle.MIX_RECAP) {
                            val mixBadge = if (
                                item.title.contains("recap", ignoreCase = true) ||
                                item.title.contains("replay", ignoreCase = true)
                            ) {
                                "Recap"
                            } else {
                                "Mix"
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(primary.copy(alpha = 0.78f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = mixBadge,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (dynamic) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        Color.White
                                    },
                                )
                            }
                        }
                        if (isCurrent) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.35f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isPlaying) {
                                    SearchPlayingBars()
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.60f))
                                            .border(0.8.dp, Color.White.copy(alpha = 0.30f), CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Pause,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        } else if (item.videoId != null) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(6.dp)
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.48f))
                                    .border(
                                        width = 0.8.dp,
                                        brush = Brush.verticalGradient(
                                            listOf(
                                                Color.White.copy(alpha = 0.65f),
                                                Color.White.copy(alpha = 0.18f),
                                            ),
                                        ),
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isPinned) {
                Icon(
                    imageVector = BitChordIcons.Pin,
                    contentDescription = stringResource(Res.string.pinned),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) PlayingAccent else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        val displaySubtitle = localizeCardSubtitle(item.subtitle)
        Text(
            text = displaySubtitle.ifBlank { " " },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Where the Playlists/Mixes hub cards sit in light Home: directly after
 * the unchanged top block (time-of-day flow, Recents, favorite artists)
 * and before New releases / Discover — not appended under every shelf,
 * where they read as a footer nobody reaches.
 */
fun homeHubCardInsertIndex(shelves: List<HomeShelf>): Int {
    var index = 0
    shelves.forEachIndexed { i, shelf ->
        val title = shelf.title.trim().lowercase(Locale.ROOT)
        if (isTimeOfDayShelf(shelf.title) ||
            title == "recents" ||
            title == RECENTS_TITLE.lowercase(Locale.ROOT) ||
            title == "your favorite artists" ||
            title == "your top artists" ||
            title == "top artists"
        ) {
            index = i + 1
        }
    }
    return index
}

@Composable
private fun HomeHubCards(
    onMixHubClick: (() -> Unit)?,
    onPlaylistsClick: (() -> Unit)?,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    // Playlists and Mixes side by side: two equal doors into the two
    // taste-built collections, instead of stacked full-width rows.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onPlaylistsClick != null) {
            HomeHubCard(
                title = stringResource(Res.string.playlists),
                subtitle = stringResource(Res.string.playlists_hub_subtitle),
                icon = Icons.Rounded.LibraryMusic,
                isLight = isLight,
                onClick = onPlaylistsClick,
                modifier = Modifier.weight(1f),
            )
        }
        if (onMixHubClick != null) {
            HomeHubCard(
                title = stringResource(Res.string.mixes_hub_card),
                subtitle = stringResource(Res.string.mixes_hub_subtitle),
                icon = Icons.Rounded.Shuffle,
                isLight = isLight,
                onClick = onMixHubClick,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun HomeHubCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    isLight: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(22.dp)
    val primary = MaterialTheme.colorScheme.primary
    Column(
        modifier = modifier
            .height(132.dp)
            .liquidGlassCard(shape = shape, isLight = isLight)
            .background(
                Brush.linearGradient(
                    listOf(
                        primary.copy(alpha = 0.20f),
                        Color.Transparent,
                        primary.copy(alpha = 0.08f),
                    ),
                ),
                shape,
            )
            .border(0.8.dp, primary.copy(alpha = 0.35f), shape)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(primary.copy(alpha = 0.22f))
                    .border(0.8.dp, primary.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(21.dp),
                )
            }
            Text(
                text = ">",
                style = MaterialTheme.typography.titleLarge,
                color = primary,
            )
        }
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HomeCategoryChipStrip(
    categories: List<HomeMusicCategory>,
    selectedCategory: HomeMusicCategory,
    onCategorySelected: (HomeMusicCategory) -> Unit,
    onCategoryOrderChanged: ((List<HomeMusicCategory>) -> Unit)? = null,
    onMixClick: (() -> Unit)? = null,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val liveCategories = remember(categories) {
        mutableStateListOf<HomeMusicCategory>().apply { addAll(categories) }
    }
    var draggedCategory by remember { mutableStateOf<HomeMusicCategory?>(null) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    val chipWidths = remember { mutableStateMapOf<String, Float>() }
    val haptics = LocalHapticFeedback.current
    val spacingPx = with(LocalDensity.current) { 8.dp.toPx() }

    LazyRow(
        contentPadding = PaddingValues(horizontal = PAGE_GUTTER, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (onMixClick != null) {
            item(key = "home-cat-mix", contentType = "home-category-chip") {
                val shape = RoundedCornerShape(percent = 50)
                Box(
                    modifier = Modifier
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                        .border(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), shape)
                        .clickable(onClick = onMixClick)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(Res.string.mix_hub),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                }
            }
        }
        itemsIndexed(
            items = liveCategories,
            key = { _, cat -> "home-cat-${cat.id}" },
            contentType = { _, _ -> "home-category-chip" },
        ) { index, category ->
            val selected = category == selectedCategory
            val isDragged = draggedCategory == category
            val shape = RoundedCornerShape(percent = 50)
            val bgColor = if (selected) {
                MaterialTheme.colorScheme.primary
            } else if (isLight) {
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.72f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
            }
            val textColor = if (selected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onBackground
            }
            val dragModifier = if (index >= 1 && onCategoryOrderChanged != null) {
                Modifier
                    .animateItem(
                        placementSpec = spring(
                            dampingRatio = 0.85f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                    .onSizeChanged { chipWidths[category.name] = it.width.toFloat() }
                    .zIndex(if (isDragged) 10f else 0f)
                    .graphicsLayer {
                        translationX = if (isDragged) dragOffsetX else 0f
                        scaleX = if (isDragged) 1.07f else 1f
                        scaleY = if (isDragged) 1.07f else 1f
                    }
                    .pointerInput(category.name) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                draggedCategory = category
                                dragOffsetX = 0f
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                dragOffsetX += dragAmount.x
                                val currentIdx = liveCategories.indexOf(category)
                                if (currentIdx >= 1) {
                                    if (dragOffsetX > 0f && currentIdx < liveCategories.lastIndex) {
                                        val nextCat = liveCategories[currentIdx + 1]
                                        val stepPx = (chipWidths[nextCat.name] ?: 140f) + spacingPx
                                        if (dragOffsetX >= stepPx * 0.5f) {
                                            liveCategories[currentIdx + 1] = category
                                            liveCategories[currentIdx] = nextCat
                                            dragOffsetX -= stepPx
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    } else if (dragOffsetX < 0f && currentIdx > 1) {
                                        val prevCat = liveCategories[currentIdx - 1]
                                        val stepPx = (chipWidths[prevCat.name] ?: 140f) + spacingPx
                                        if (-dragOffsetX >= stepPx * 0.5f) {
                                            liveCategories[currentIdx - 1] = category
                                            liveCategories[currentIdx] = prevCat
                                            dragOffsetX += stepPx
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    }
                                }
                            },
                            onDragEnd = {
                                draggedCategory = null
                                dragOffsetX = 0f
                                onCategoryOrderChanged(liveCategories.toList())
                            },
                            onDragCancel = {
                                draggedCategory = null
                                dragOffsetX = 0f
                            },
                        )
                    }
            } else {
                Modifier
                    .animateItem(
                        placementSpec = spring(
                            dampingRatio = 0.85f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                    .onSizeChanged { chipWidths[category.name] = it.width.toFloat() }
            }
            Box(
                modifier = dragModifier
                    .clip(shape)
                    .background(bgColor)
                    .border(
                        width = when {
                            isDragged -> 1.5.dp
                            selected -> 0.dp
                            else -> 0.8.dp
                        },
                        color = when {
                            isDragged -> MaterialTheme.colorScheme.primary
                            selected -> Color.Transparent
                            else -> Color.White.copy(alpha = 0.14f)
                        },
                        shape = shape,
                    )
                    .clickable { onCategorySelected(category) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = category.label,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = textColor,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun HomeCategoryFeedHeader(
    category: HomeMusicCategory,
    hasSongs: Boolean,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
    ) {
        Text(
            text = category.label,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = category.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasSongs) {
            Spacer(Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val pillShape = RoundedCornerShape(percent = 50)
                Row(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable(onClick = onPlayAll)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Play All",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                        .clickable(onClick = onShuffle)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Shuffle",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeCategorySongRow(
    song: Song,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val context = LocalPlatformContext.current
        val lowRamDevice = com.music.bitchord.ui.components.LocalLowRamDevice.current
        val decodePx = artworkDecodePx(52f, LocalDensity.current.density, lowRamDevice)
        val imageRequest = remember(song.thumbnailUrl, lowRamDevice, decodePx) {
            ImageRequest.Builder(context)
                .data(song.thumbnailUrl?.artworkAt(ROW_ART_PX))
                .size(decodePx, decodePx)
                .crossfade(if (lowRamDevice) 0 else 200)
                .build()
        }
        AsyncImage(
            model = imageRequest,
            contentDescription = song.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(10.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                ),
                color = if (isCurrent) PlayingAccent else MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (song.artist.isNotBlank()) {
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
