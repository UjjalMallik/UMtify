package com.music.bitchord.ui.screens

import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.data.ExploreCategoryFilter
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.MoodGenre
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.UiState
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.PullToRefresh
import com.music.bitchord.ui.components.ShimmerBox
import com.music.bitchord.ui.components.feedSkeleton
import com.music.bitchord.ui.components.liquidGlassCard
import com.music.bitchord.ui.components.stableOccurrenceKeys

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    state: UiState<List<MoodGenreSection>>,
    listState: LazyListState,
    onCategoryClick: (MoodGenre) -> Unit,
    onRetry: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    pullState: PullToRefreshState,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    /** The big "Explore" heading; the desktop's pages carry none. */
    showTitle: Boolean = true,
    customOrder: List<String> = emptyList(),
    onReorder: ((List<String>) -> Unit)? = null,
    onSearchClick: (() -> Unit)? = null,
    extraShelves: List<HomeShelf> = emptyList(),
    onShelfItemClick: ((ShelfItem, String) -> Unit)? = null,
) {
    var selectedFilter by remember { mutableStateOf("All Vibes") }
    val filterOptions = remember {
        listOf("All Vibes", "Moods & Moments", "Genres", "Charts & Trending")
    }

    PullToRefresh(
        refreshing = refreshing,
        onRefresh = onRefresh,
        state = pullState,
        modifier = modifier,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = moodColumns(maxWidth)
            val allSections = (state as? UiState.Success)?.data ?: emptyList()
            // Each chip leg shows only its own cards: moods under
            // Moods & Moments, genre/language cards under Genres,
            // chart cards under Charts & Trending. The old keyword
            // fallback showed the whole grid under a chip whenever no
            // section title matched, so every leg looked like All
            // Vibes. An empty leg stays empty rather than misfiled.
            val filteredSections = remember(allSections, selectedFilter) {
                fun sectionsOfKinds(
                    kinds: Set<ExploreCategoryFilter.Kind>,
                ): List<MoodGenreSection> = allSections.mapNotNull { section ->
                    val items = section.items.filter { item ->
                        ExploreCategoryFilter.kindOf(item.title, section.title) in kinds
                    }
                    if (items.isEmpty()) null else section.copy(items = items)
                }
                when (selectedFilter) {
                    "Moods & Moments" -> sectionsOfKinds(
                        setOf(ExploreCategoryFilter.Kind.MOOD),
                    )
                    "Genres" -> sectionsOfKinds(
                        setOf(
                            ExploreCategoryFilter.Kind.GENRE,
                            ExploreCategoryFilter.Kind.LANGUAGE,
                        ),
                    )
                    "Charts & Trending" -> sectionsOfKinds(
                        setOf(ExploreCategoryFilter.Kind.CHARTS),
                    )
                    else -> allSections
                }
            }

            // Discovery shelves belong to All Vibes; the Charts shelf
            // also belongs to Charts & Trending. They never ride along
            // under Moods/Genres, where they are not what the chip says.
            val visibleExtraShelves = remember(extraShelves, selectedFilter) {
                when (selectedFilter) {
                    "All Vibes" -> extraShelves
                    "Charts & Trending" -> extraShelves.filter { shelf ->
                        shelf.title.contains("chart", ignoreCase = true) ||
                            shelf.title.contains("trend", ignoreCase = true)
                    }
                    else -> emptyList()
                }
            }

            val allItems = remember(filteredSections, customOrder) {
                val items = filteredSections.flatMap(MoodGenreSection::items)
                    .distinctBy { it.browseId to it.params }
                if (customOrder.isEmpty()) {
                    items
                } else {
                    val orderMap = customOrder.withIndex().associate { it.value to it.index }
                    // The fallback position rides along with the item: asking
                    // indexOf inside the sort key made ordering O(n^2 log n).
                    items.withIndex()
                        .sortedBy { (index, item) -> orderMap[item.title] ?: (10000 + index) }
                        .map { it.value }
                }
            }

            // Every card, unfiltered, in the order the saved custom order
            // (or the feed) puts them. A drag under a filter chip reorders
            // only the visible subset; committing that subset as the whole
            // saved order used to wipe the positions of every hidden card.
            val fullItems = remember(allSections, customOrder) {
                val items = allSections.flatMap(MoodGenreSection::items)
                    .distinctBy { it.browseId to it.params }
                if (customOrder.isEmpty()) {
                    items
                } else {
                    val orderMap = customOrder.withIndex().associate { it.value to it.index }
                    items.withIndex()
                        .sortedBy { (index, item) -> orderMap[item.title] ?: (10000 + index) }
                        .map { it.value }
                }
            }
            val fullItemsState = rememberUpdatedState(fullItems)

            val isBn = remember { java.util.Locale.getDefault().language == "bn" }
            // Holders rather than delegated vars, so the drag callbacks below
            // can be remembered once and stay identical for every card: a
            // fresh lambda per card per recomposition defeated skipping for
            // the whole grid. Identity is browseId+params (the distinctBy
            // key above), not the title — two categories can share a title,
            // and both used to light up as the dragged card.
            val liveItemsState = remember(allItems) { mutableStateOf(allItems) }
            val liveItems by liveItemsState
            val draggedKeyState = remember { mutableStateOf<String?>(null) }
            val draggedKey by draggedKeyState
            val dragTotalOffsetState = remember { mutableStateOf(Offset.Zero) }
            val dragInitialIndexState = remember { mutableIntStateOf(-1) }
            val dragTargetIndexState = remember { mutableIntStateOf(-1) }
            val cellWidthPxState = remember { mutableFloatStateOf(0f) }
            val cellHeightPxState = remember { mutableFloatStateOf(0f) }
            val density = LocalDensity.current
            val spacingPx = with(density) { MOOD_SPACING.toPx() }
            val columnsState = rememberUpdatedState(columns)
            val spacingPxState = rememberUpdatedState(spacingPx)
            val onCategoryClickState = rememberUpdatedState(onCategoryClick)
            val onReorderState = rememberUpdatedState(onReorder)

            val rows = remember(liveItems, columns) { liveItems.chunked(columns) }
            val indexByKey = remember(liveItems) {
                liveItems.withIndex().associate { (index, item) -> item.exploreKey() to index }
            }

            val onDragStart = remember {
                { itemKey: String, index: Int ->
                    if (index >= 0) {
                        draggedKeyState.value = itemKey
                        dragInitialIndexState.intValue = index
                        dragTargetIndexState.intValue = index
                        dragTotalOffsetState.value = Offset.Zero
                    }
                }
            }
            val onDrag = remember {
                { delta: Offset ->
                    dragTotalOffsetState.value += delta
                    val initial = dragInitialIndexState.intValue
                    val cellWidthPx = cellWidthPxState.floatValue
                    val cellHeightPx = cellHeightPxState.floatValue
                    if (initial >= 0 && cellWidthPx > 0f && cellHeightPx > 0f) {
                        val cols = columnsState.value
                        val stepX = cellWidthPx + spacingPxState.value
                        val stepY = cellHeightPx + spacingPxState.value
                        val colShift = Math.round(dragTotalOffsetState.value.x / stepX)
                        val rowShift = Math.round(dragTotalOffsetState.value.y / stepY)
                        val initCol = initial % cols
                        val initRow = initial / cols
                        val targetCol = (initCol + colShift).coerceIn(0, cols - 1)
                        val targetRow = (initRow + rowShift).coerceAtLeast(0)
                        dragTargetIndexState.intValue =
                            (targetRow * cols + targetCol).coerceIn(0, liveItemsState.value.lastIndex)
                    }
                }
            }
            val endDrag = remember {
                { commit: Boolean ->
                    val initial = dragInitialIndexState.intValue
                    val target = dragTargetIndexState.intValue
                    if (commit && initial >= 0 && target >= 0 && initial != target) {
                        liveItemsState.value = liveItemsState.value.toMutableList().apply {
                            add(target, removeAt(initial))
                        }
                        onReorderState.value?.invoke(
                            mergeExploreReorder(
                                fullTitles = fullItemsState.value.map { it.title },
                                visibleTitles = liveItemsState.value.map { it.title },
                            ),
                        )
                    }
                    draggedKeyState.value = null
                    dragInitialIndexState.intValue = -1
                    dragTargetIndexState.intValue = -1
                    dragTotalOffsetState.value = Offset.Zero
                }
            }
            val onCellSize = remember {
                { width: Float, height: Float ->
                    if (cellWidthPxState.floatValue != width) cellWidthPxState.floatValue = width
                    if (cellHeightPxState.floatValue != height) cellHeightPxState.floatValue = height
                }
            }

            LazyColumn(
                state = listState,
                contentPadding = contentPadding,
                userScrollEnabled = (draggedKey == null),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (showTitle) {
                    item {
                        Text(
                            text = stringResource(Res.string.explore),
                            style = MaterialTheme.typography.displayLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(
                                start = PAGE_GUTTER,
                                end = PAGE_GUTTER,
                                top = 8.dp,
                                bottom = 8.dp,
                            ),
                        )
                    }
                }

                if (onSearchClick != null) {
                    item(key = "explore-search-bar", contentType = "search-bar") {
                        val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
                        val pillShape = RoundedCornerShape(percent = 50)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = PAGE_GUTTER)
                                .padding(top = 4.dp, bottom = 10.dp)
                                .height(42.dp)
                                .liquidGlassCard(shape = pillShape, isLight = isLight)
                                .clickable(onClick = onSearchClick)
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = if (isLight) Color(0xFF1E1E1E) else Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Search songs, artists...",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = if (isLight) Color(0xFF1E1E1E) else Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = PAGE_GUTTER)
                            .padding(top = 4.dp, bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        filterOptions.forEach { filter ->
                            val isSelected = filter == selectedFilter
                            val chipBg by animateColorAsState(
                                targetValue = if (isSelected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                },
                                animationSpec = spring(),
                                label = "chipBg",
                            )
                            val chipBorderColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                                } else {
                                    Color.White.copy(alpha = 0.12f)
                                },
                                animationSpec = spring(),
                                label = "chipBorderColor",
                            )
                            val textColor by animateColorAsState(
                                targetValue = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                animationSpec = spring(),
                                label = "textColor",
                            )

                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(chipBg)
                                    .border(
                                        width = if (isSelected) 1.2.dp else 0.8.dp,
                                        color = chipBorderColor,
                                        shape = RoundedCornerShape(16.dp),
                                    )
                                    .clickable { selectedFilter = filter }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                val chipLabel = when (filter) {
                                    "All Vibes" -> if (isBn) "সব ভাইব" else "All Vibes"
                                    "Moods & Moments" -> if (isBn) "মুড ও মুহূর্ত" else "Moods & Moments"
                                    "Genres" -> if (isBn) "জনরা" else "Genres"
                                    "Charts & Trending" -> if (isBn) "চার্ট ও ট্রেন্ডিং" else "Charts & Trending"
                                    else -> filter
                                }
                                Text(
                                    text = chipLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = textColor,
                                )
                            }
                        }
                    }
                }

                if (visibleExtraShelves.isNotEmpty() && onShelfItemClick != null) {
                    val extraShelfKeys = stableOccurrenceKeys(visibleExtraShelves) {
                        "explore-shelf-" + it.title.lowercase()
                    }
                    itemsIndexed(
                        visibleExtraShelves,
                        key = { index, _ -> extraShelfKeys[index] },
                        contentType = { _, _ -> "explore_shelf" },
                    ) { _, shelf ->
                        Shelf(
                            shelf = shelf,
                            onItemClick = { item -> onShelfItemClick(item, shelf.title) },
                        )
                    }
                }

                when (state) {
                    UiState.Loading -> item { ExploreSkeletonRows(columns) }
                    is UiState.Error -> item {
                        MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
                    }
                    is UiState.Success -> {
                        if (rows.isEmpty() && visibleExtraShelves.isEmpty()) {
                            item(key = "explore-empty-leg", contentType = "explore_empty") {
                                MessageState(
                                    if (isBn) {
                                        "এই বিভাগে এখন কিছু নেই"
                                    } else {
                                        "Nothing in this section right now"
                                    },
                                )
                            }
                        }
                        itemsIndexed(
                            rows,
                            key = { rowIndex, _ -> "explore_row_$rowIndex" },
                            contentType = { _, _ -> "explore_row" },
                        ) { _, row ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
                                modifier = Modifier
                                    .padding(horizontal = PAGE_GUTTER)
                                    .padding(bottom = MOOD_SPACING),
                            ) {
                                row.forEach { item ->
                                    val itemKey = item.exploreKey()
                                    key(itemKey) {
                                        ExploreMoodCell(
                                            item = item,
                                            itemKey = itemKey,
                                            itemIndex = indexByKey[itemKey] ?: -1,
                                            columns = columns,
                                            spacingPx = spacingPx,
                                            draggedKeyState = draggedKeyState,
                                            dragTotalOffsetState = dragTotalOffsetState,
                                            dragInitialIndexState = dragInitialIndexState,
                                            dragTargetIndexState = dragTargetIndexState,
                                            cellWidthPxState = cellWidthPxState,
                                            cellHeightPxState = cellHeightPxState,
                                            onCategoryClickState = onCategoryClickState,
                                            onDragStart = onDragStart,
                                            onDrag = onDrag,
                                            onDragEnd = endDrag,
                                            onCellSize = onCellSize,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A category's identity: the browse request it represents, not its title. */
private fun MoodGenre.exploreKey(): String = browseId + "\u0000" + params.orEmpty()

/**
 * One Explore card with its drag offset. The offset animation exists only
 * while a drag is actually running: every card used to carry an
 * [animateOffsetAsState] at rest, and a grid of idle animations is pure
 * per-card overhead. At rest the offset is simply zero; when a drag ends
 * the reorder and the offset reset land in the same frame, so cards settle
 * into their final slots directly instead of springing back over them.
 */
@Composable
private fun ExploreMoodCell(
    item: MoodGenre,
    itemKey: String,
    itemIndex: Int,
    columns: Int,
    spacingPx: Float,
    draggedKeyState: State<String?>,
    dragTotalOffsetState: State<Offset>,
    dragInitialIndexState: State<Int>,
    dragTargetIndexState: State<Int>,
    cellWidthPxState: State<Float>,
    cellHeightPxState: State<Float>,
    onCategoryClickState: State<(MoodGenre) -> Unit>,
    onDragStart: (String, Int) -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: (Boolean) -> Unit,
    onCellSize: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Drag state is read here, in the cell, not in the list builder above:
    // a drag tick then invalidates the visible cells that must move, not
    // the whole grid composition. At rest only the dragged key is read.
    val draggedKey = draggedKeyState.value
    val isDragging = itemKey == draggedKey
    val latestItem = rememberUpdatedState(item)
    val onClick = remember(itemKey) {
        { onCategoryClickState.value(latestItem.value) }
    }
    val startDrag = remember(itemKey, itemIndex, onDragStart) { { onDragStart(itemKey, itemIndex) } }
    val finishDrag = remember(onDragEnd) { { onDragEnd(true) } }
    val cancelDrag = remember(onDragEnd) { { onDragEnd(false) } }

    val dragOffset = if (draggedKey == null) {
        Offset.Zero
    } else {
        val dragTotalOffset = dragTotalOffsetState.value
        val dragInitialIndex = dragInitialIndexState.value
        val dragTargetIndex = dragTargetIndexState.value
        val cellWidthPx = cellWidthPxState.value
        val cellHeightPx = cellHeightPxState.value
        val targetOffset = when {
            isDragging -> dragTotalOffset
            dragInitialIndex >= 0 && dragTargetIndex >= 0 && itemIndex >= 0 -> {
                val virtualIndex = when {
                    dragTargetIndex > dragInitialIndex &&
                        itemIndex in (dragInitialIndex + 1)..dragTargetIndex -> itemIndex - 1
                    dragTargetIndex < dragInitialIndex &&
                        itemIndex in dragTargetIndex until dragInitialIndex -> itemIndex + 1
                    else -> itemIndex
                }
                if (virtualIndex != itemIndex && cellWidthPx > 0f && cellHeightPx > 0f) {
                    val stepX = cellWidthPx + spacingPx
                    val stepY = cellHeightPx + spacingPx
                    val dCol = (virtualIndex % columns) - (itemIndex % columns)
                    val dRow = (virtualIndex / columns) - (itemIndex / columns)
                    Offset(dCol * stepX, dRow * stepY)
                } else {
                    Offset.Zero
                }
            }
            else -> Offset.Zero
        }
        val animatedOffset by animateOffsetAsState(
            targetValue = targetOffset,
            animationSpec = spring(),
            label = "cardOffset",
        )
        animatedOffset
    }

    MoodGenreCard(
        item = item,
        onClick = onClick,
        isDragging = isDragging,
        dragOffset = dragOffset,
        onDragStart = startDrag,
        onDrag = onDrag,
        onDragEnd = finishDrag,
        onDragCancel = cancelDrag,
        onSize = onCellSize,
        modifier = modifier,
    )
}

@Composable
private fun MoodGenreRow(
    row: List<MoodGenre>,
    columns: Int,
    onCategoryClick: (MoodGenre) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = MOOD_SPACING),
    ) {
        row.forEach { item ->
            MoodGenreCard(
                item = item,
                onClick = { onCategoryClick(item) },
                modifier = Modifier.weight(1f),
            )
        }
        // Short rows keep their cards the size of a full row's.
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun MoodGenreCard(
    item: MoodGenre,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDragging: Boolean = false,
    dragOffset: Offset = Offset.Zero,
    onDragStart: () -> Unit = {},
    onDrag: (Offset) -> Unit = {},
    onDragEnd: () -> Unit = {},
    onDragCancel: () -> Unit = {},
    onSize: (Float, Float) -> Unit = { _, _ -> },
) {
    val cardShape = MOOD_CARD_SHAPE
    val scale = if (isDragging) 1.08f else 1.0f
    val haptic = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .zIndex(if (isDragging) 100f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = dragOffset.x
                translationY = dragOffset.y
                shadowElevation = if (isDragging) 32f else 0f
            }
            .then(
                if (isDragging) {
                    Modifier.border(
                        width = 2.dp,
                        brush = DRAG_BORDER_BRUSH,
                        shape = cardShape,
                    )
                } else {
                    Modifier
                },
            )
            .onSizeChanged { onSize(it.width.toFloat(), it.height.toFloat()) }
            .pointerInput(item.exploreKey()) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDragStart()
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount)
                    },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragCancel() },
                )
            },
    ) {
        MoodGenreSleeve(
            item = item,
            onDragHandleStart = remember(onDragStart) {
                {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onDragStart()
                }
            },
            onDragHandleMove = onDrag,
            onDragHandleEnd = onDragEnd,
            onDragHandleCancel = onDragCancel,
            modifier = Modifier
                .aspectRatio(MOOD_CARD_ASPECT)
                .liquidGlassCard(shape = cardShape)
                .clip(cardShape)
                .clickable(onClick = onClick),
        )
    }
}

/**
 * Unique Luxury Frosted Glass Bento Card for Explore moods and genres.
 *
 * Distinct from low-res stretched thumbnails: features a rich curated mesh gradient,
 * crisp left-aligned category typography + curated subtitle, a glowing frosted glass play orb,
 * and a floating framed tilted artwork collage tile in the bottom-right corner.
 */
@Composable
fun MoodGenreSleeve(
    item: MoodGenre,
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = MaterialTheme.typography.titleMedium,
    onDragHandleStart: () -> Unit = {},
    onDragHandleMove: (Offset) -> Unit = {},
    onDragHandleEnd: () -> Unit = {},
    onDragHandleCancel: () -> Unit = {},
) {
    val isBn = remember { java.util.Locale.getDefault().language == "bn" }
    val tone = remember(item.stripeColor, item.title) { moodTone(item) }
    val subtitle = remember(item.title, isBn) { categorySubtitle(item.title, isBn) }
    val displayTitle = remember(item.title, isBn) { localizeMoodTitle(item.title, isBn) }

    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val sleeveBrush = remember(tone, surfaceContainer) {
        Brush.linearGradient(
            colors = listOf(
                tone.stripe.copy(alpha = 0.72f),
                tone.placeholder.copy(alpha = 0.40f),
                surfaceContainer.copy(alpha = 0.94f),
            ),
            start = Offset(0f, 0f),
            end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )
    }
    val tileBrush = remember(tone) {
        Brush.linearGradient(
            listOf(
                tone.stripe.copy(alpha = 0.85f),
                Color.Black.copy(alpha = 0.75f),
            ),
        )
    }
    Box(
        modifier = modifier.background(sleeveBrush),
    ) {
        // 1. Crystal highlight line across top edge
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    SLEEVE_HIGHLIGHT_BRUSH,
                ),
        )

        // 2. Subtle ambient soundwave watermark lines in background
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            val barHeights = remember { listOf(6.dp, 12.dp, 18.dp, 10.dp, 22.dp, 14.dp, 8.dp, 16.dp, 11.dp, 20.dp, 7.dp) }
            barHeights.forEach { height ->
                Box(
                    modifier = Modifier
                        .size(width = 2.dp, height = height)
                        .clip(RoundedCornerShape(1.dp))
                        .background(Color.White.copy(alpha = 0.08f)),
                )
            }
        }

        // 3. Floating Framed Artwork Tile (tilted in bottom-right corner)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 6.dp, y = 6.dp)
                .rotate(-6f)
                .size(66.dp)
                .shadow(elevation = 12.dp, shape = RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp))
                .background(tileBrush)
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(14.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (!item.thumbnailUrl.isNullOrBlank()) {
                val context = LocalPlatformContext.current
                val density = LocalDensity.current
                val request = remember(item.thumbnailUrl, density) {
                    val px = with(density) { 66.dp.roundToPx() }.coerceAtLeast(96)
                    ImageRequest.Builder(context)
                        .data(item.thumbnailUrl)
                        .size(px, px)
                        .crossfade(false)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = BitChordIcons.MusicNote,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        // 3.5. Dedicated Drag Grip Handle in top-right corner
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.32f))
                .border(0.8.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                .pointerInput(item.exploreKey()) {
                    detectDragGestures(
                        onDragStart = { onDragHandleStart() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            onDragHandleMove(dragAmount)
                        },
                        onDragEnd = { onDragHandleEnd() },
                        onDragCancel = { onDragHandleCancel() },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.DragHandle,
                contentDescription = "Reorder",
                tint = Color.White.copy(alpha = 0.88f),
                modifier = Modifier.size(16.dp),
            )
        }

        // 4. Content Column on Left: Title + Subtitle + Glowing Play Orb
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(0.68f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.95f)),
                    )
                    Text(
                        text = displayTitle,
                        style = titleStyle.copy(
                            shadow = Shadow(
                                color = Color.Black.copy(alpha = 0.65f),
                                offset = Offset(0f, 1f),
                                blurRadius = 3f,
                            ),
                        ),
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 14.sp,
                )
            }

            // Glowing Frosted Glass Play Orb
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.20f))
                    .border(
                        width = 0.8.dp,
                        brush = PLAY_ORB_BORDER_BRUSH,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/** Localized titles for Explore moods and genres. */
fun localizeMoodTitle(title: String, isBn: Boolean = java.util.Locale.getDefault().language == "bn"): String = if (!isBn) title else when {
    title.equals("Gaming", ignoreCase = true) -> "গেমিং"
    title.equals("Chill", ignoreCase = true) -> "চিল"
    title.equals("Commute", ignoreCase = true) -> "কম্যুট"
    title.equals("Energize", ignoreCase = true) || title.equals("Energy", ignoreCase = true) -> "এনার্জাইজ"
    title.equals("Feel good", ignoreCase = true) -> "ফিল গুড"
    title.equals("Focus", ignoreCase = true) -> "ফোকাস"
    title.equals("Party", ignoreCase = true) -> "পার্টি"
    title.equals("Romance", ignoreCase = true) -> "রোমান্স"
    title.equals("Sad", ignoreCase = true) -> "স্যাড"
    title.equals("Sleep", ignoreCase = true) -> "স্লিপ"
    title.equals("Workout", ignoreCase = true) -> "ওয়ার্কআউট"
    title.equals("African", ignoreCase = true) -> "আফ্রিকান"
    title.equals("Arabic", ignoreCase = true) -> "আরবি"
    title.equals("Bengali", ignoreCase = true) -> "বাংলা"
    title.equals("Bollywood", ignoreCase = true) -> "বলিউড"
    title.equals("Classical", ignoreCase = true) -> "ক্লাসিক্যাল"
    title.equals("Country", ignoreCase = true) -> "কান্ট্রি"
    title.equals("Dance", ignoreCase = true) -> "ড্যান্স"
    title.equals("Electronic", ignoreCase = true) -> "ইলেকট্রনিক"
    title.equals("Folk", ignoreCase = true) -> "ফোক"
    title.equals("Hip-Hop", ignoreCase = true) || title.equals("Rap", ignoreCase = true) -> "হিপ-হপ"
    title.equals("Indie", ignoreCase = true) -> "ইন্ডি"
    title.equals("Jazz", ignoreCase = true) -> "জ্যাজ"
    title.equals("K-Pop", ignoreCase = true) -> "কে-পপ"
    title.equals("Latin", ignoreCase = true) -> "ল্যাটিন"
    title.equals("Metal", ignoreCase = true) -> "মেটাল"
    title.equals("Pop", ignoreCase = true) -> "পপ"
    title.equals("R&B", ignoreCase = true) -> "আরঅ্যান্ডবি"
    title.equals("Rock", ignoreCase = true) -> "রক"
    title.equals("Charts", ignoreCase = true) -> "চার্টস"
    title.equals("Trending", ignoreCase = true) -> "ট্রেন্ডিং"
    else -> title
}

/** Rich curated subtitle descriptors for Explore moods and genres. */
fun categorySubtitle(title: String, isBn: Boolean = java.util.Locale.getDefault().language == "bn"): String = when {
    title.contains("Bengali", ignoreCase = true) -> if (isBn) "সেরা হিট, রবীন্দ্র ও ক্ল্যাসিক গান" else "Top Hits, Rabindra & Classics"
    title.contains("Carnatic", ignoreCase = true) -> if (isBn) "দক্ষিণী শাস্ত্রীয় ও পবিত্র রাগ" else "South Classical & Sacred Ragas"
    title.contains("Hindustani", ignoreCase = true) -> if (isBn) "উত্তর ভারতীয় শাস্ত্রীয় ও সেতার" else "North Classical, Khayal & Sitar"
    title.contains("Hindi", ignoreCase = true) || title.contains("Bollywood", ignoreCase = true) -> if (isBn) "ব্লকবাস্টার হিট ও মেলোডি" else "Blockbusters & Melodies"
    title.contains("Chill", ignoreCase = true) -> if (isBn) "লো-ফাই, অ্যাকোস্টিক ও রিল্যাক্স সুর" else "Lo-Fi, Acoustic & Relax"
    title.contains("Commute", ignoreCase = true) -> if (isBn) "যাত্রাপথের গান ও রোডট্রিপ" else "On The Move & Roadtrips"
    title.contains("Energy", ignoreCase = true) || title.contains("Energize", ignoreCase = true) -> if (isBn) "হাই ভোল্টেজ ও পাওয়ার বিটস" else "High Voltage & Power Beats"
    title.contains("Focus", ignoreCase = true) -> if (isBn) "মনোযোগ সহকারে পড়াশোনা ও কাজ" else "Deep Study & Concentration"
    title.contains("Gaming", ignoreCase = true) -> if (isBn) "গেমিং বিটস, হাইলাইটস ও মিক্স" else "Curated Mixes & Gaming Highlights"
    title.contains("Party", ignoreCase = true) -> if (isBn) "ক্লাব অ্যান্থেম ও ড্যান্সফ্লোর হিট" else "Club Anthems & Dancefloor"
    title.contains("Romance", ignoreCase = true) -> if (isBn) "রোমান্টিক গান ও ভালোবাসার সুর" else "Love Ballads & Duets"
    title.contains("Sleep", ignoreCase = true) -> if (isBn) "শান্ত সুর ও আরামদায়ক ঘুম" else "Ambient, Drone & Calm"
    title.contains("Workout", ignoreCase = true) -> if (isBn) "জিম ও কার্ডিও পাম্প বিটস" else "Pump & Cardio Beats"
    title.contains("Feel good", ignoreCase = true) -> if (isBn) "আনন্দময় ও উজ্জ্বল অনুভূতি" else "Sunny Day Vibes & Uplift"
    title.contains("Sad", ignoreCase = true) -> if (isBn) "হৃদয়ভাঙা সুর ও মনখারাপ" else "Heartbreak & Melancholy"
    title.contains("Pop", ignoreCase = true) -> if (isBn) "টপ চার্ট ও ভাইরাল গানসমূহ" else "Chart Toppers & Viral"
    title.contains("Hip-Hop", ignoreCase = true) || title.contains("Rap", ignoreCase = true) -> if (isBn) "ট্র্যাপ, র‍্যাপ ও স্ট্রিট বিটস" else "Trap, Bars & Street"
    title.contains("Rock", ignoreCase = true) -> if (isBn) "ক্লাসিক রিফ ও অল্টারনেটিভ রক" else "Classic Riffs & Alt Anthems"
    title.contains("Electronic", ignoreCase = true) || title.contains("Dance", ignoreCase = true) -> if (isBn) "ইডিএম, সিন্থওয়েভ ও ক্লাব" else "EDM, Synthwave & Club"
    title.contains("Indie", ignoreCase = true) -> if (isBn) "অল্টারনেটিভ ও ইন্ডি ফোক" else "Alternative & Indie Folk"
    title.contains("Classical", ignoreCase = true) -> if (isBn) "সিম্ফনি ও বিশ্বখ্যাত মাস্টারপিস" else "Symphonies & Masterpieces"
    title.contains("K-Pop", ignoreCase = true) -> if (isBn) "গ্লোবাল হিট ও জনপ্রিয় কে-পপ" else "Global Hits & Idol Anthems"
    title.contains("Jazz", ignoreCase = true) -> if (isBn) "স্মুথ স্যাক্সোফোন ও জ্যাজ" else "Smooth Sax & Standards"
    else -> if (isBn) "বাছাইকৃত মিক্স ও হাইলাইটস" else "Curated Mixes & Highlights"
}

private class MoodTone(val stripe: Color, val placeholder: Color)

private fun moodTone(item: MoodGenre): MoodTone {
    val base = item.stripeColor?.let { Color(it.toInt()) } ?: fallbackMoodColor(item.title)
    val stripe = lerp(base, Color.Black, .08f)
    val shadow = lerp(base, Color.Black, .68f)
    val highlight = lerp(base, Color.White, .32f)
    return MoodTone(
        stripe = stripe,
        placeholder = lerp(shadow, highlight, .45f),
    )
}

/** For a button that came without YouTube's colour: muted, never neon. */
private fun fallbackMoodColor(title: String): Color = when ((title.hashCode() and Int.MAX_VALUE) % 8) {
    0 -> Color(0xFFCC6A55)
    1 -> Color(0xFFC07A92)
    2 -> Color(0xFF9C8AC0)
    3 -> Color(0xFF8090C8)
    4 -> Color(0xFFD0A060)
    5 -> Color(0xFF6A88B0)
    6 -> Color(0xFF7AAED0)
    else -> Color(0xFF86B890)
}

private val DRAG_BORDER_BRUSH = Brush.horizontalGradient(
    listOf(
        Color.White.copy(alpha = 0.95f),
        Color(0xFF64B5F6),
        Color.White.copy(alpha = 0.95f),
    ),
)

private val SLEEVE_HIGHLIGHT_BRUSH = Brush.horizontalGradient(
    colors = listOf(
        Color.White.copy(alpha = 0.55f),
        Color.White.copy(alpha = 0.18f),
        Color.Transparent,
    ),
)

private val PLAY_ORB_BORDER_BRUSH = Brush.verticalGradient(
    listOf(
        Color.White.copy(alpha = 0.65f),
        Color.White.copy(alpha = 0.20f),
    ),
)

/** Gap between mood cards, in both directions. */
private val MOOD_SPACING = 12.dp

private val MOOD_CARD_SHAPE = RoundedCornerShape(22.dp)

/** Width over height; a two-column phone row lands at about 100dp tall. */
const val MOOD_CARD_ASPECT = 1.68f

/**
 * The narrowest a mood card is let get before the row drops a column.
 */
private val MOOD_MIN_CARD_WIDTH = 220.dp

private const val MOOD_MAX_COLUMNS = 6

private fun moodColumns(available: Dp): Int {
    val row = available - PAGE_GUTTER * 2
    return ((row + MOOD_SPACING) / (MOOD_MIN_CARD_WIDTH + MOOD_SPACING)).toInt().coerceIn(2, MOOD_MAX_COLUMNS)
}

@Composable
private fun ExploreSkeletonRows(columns: Int) {
    com.music.bitchord.ui.components.ProvideShimmerSweep {
    Column(Modifier.padding(horizontal = PAGE_GUTTER)) {
        repeat(6) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
                modifier = Modifier.padding(bottom = MOOD_SPACING),
            ) {
                repeat(columns) {
                    ShimmerBox(Modifier.weight(1f).aspectRatio(MOOD_CARD_ASPECT), MOOD_CARD_SHAPE)
                }
            }
        }
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoodGenrePlaylistsScreen(
    title: String,
    state: UiState<List<HomeShelf>>,
    listState: LazyListState,
    onItemClick: (ShelfItem) -> Unit,
    onRetry: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        modifier = modifier.fillMaxSize(),
    ) {
        // Hero Header with Glass Card & "Play All" Action
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PAGE_GUTTER, vertical = 10.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                                Color.White.copy(alpha = 0.06f),
                                Color.Black.copy(alpha = 0.40f),
                            ),
                        ),
                    )
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(22.dp),
                    )
                    .padding(18.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = categorySubtitle(title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                    if (state is UiState.Success && state.data.isNotEmpty()) {
                        // Play All plays: the first actual track, not the
                        // first card — a playlist/album card opened that
                        // collection instead of playing anything. With no
                        // track on the page there is nothing to play, so
                        // the button is not drawn.
                        val firstItem = state.data.firstNotNullOfOrNull { shelf ->
                            shelf.items.firstOrNull { !it.videoId.isNullOrBlank() }
                        }
                        if (firstItem != null) {
                            Spacer(Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White)
                                    .clickable { onItemClick(firstItem) }
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        tint = Color.Black,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Play All",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.Black,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        when (state) {
            UiState.Loading -> feedSkeleton()
            is UiState.Error -> item {
                MessageState(state.message, actionLabel = stringResource(Res.string.retry), onAction = onRetry)
            }
            is UiState.Success -> {
                // Shelf titles repeat across legs (two "Top Bangla Songs"
                // shelves crashed the lazy list on duplicate keys).
                val shelfKeys = stableOccurrenceKeys(state.data) { it.title }
                itemsIndexed(
                    state.data,
                    key = { index, _ -> shelfKeys[index] },
                    contentType = { _, _ -> "mood_shelf" },
                ) { _, shelf ->
                    Shelf(shelf = shelf, onItemClick = onItemClick)
                }
            }
        }
    }
}

/**
 * Splices a reorder of the visible (possibly filter-chip subset) cards
 * back into the full saved order: positions held by visible cards take
 * the new visible sequence, hidden cards keep their places. Committing
 * the subset alone destroyed the hidden cards' order on every drag
 * under a chip. Titles absent from [fullTitles] (new since the order
 * was saved) append at the end in visible order.
 */
fun mergeExploreReorder(fullTitles: List<String>, visibleTitles: List<String>): List<String> {
    if (visibleTitles.isEmpty()) return fullTitles
    val visible = visibleTitles.toSet()
    val queue = ArrayDeque(visibleTitles)
    val merged = fullTitles.map { title ->
        if (title in visible && queue.isNotEmpty()) queue.removeFirst() else title
    }.toMutableList()
    while (queue.isNotEmpty()) merged += queue.removeFirst()
    return merged
}
