package com.music.bitchord.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Grey stand-ins for content still on the wire, laid out to the same metrics as
 * the real rows and cards so nothing jumps when the data lands.
 */

/** How long one highlight sweep takes to cross a placeholder. */
private const val SHIMMER_PERIOD_MS = 1400

private val BlockShape = RoundedCornerShape(6.dp)
private val LineShape = RoundedCornerShape(4.dp)
private val RowArtShape = RoundedCornerShape(8.dp)
private val CompactArtShape = RoundedCornerShape(10.dp)
private val HeroCardShape = RoundedCornerShape(18.dp)
private val ReplayCardShape = RoundedCornerShape(20.dp)

// Ragged widths, so a run of rows reads as text rather than as a barcode.
private val TitleWidths = listOf(0.68f, 0.46f, 0.58f, 0.74f, 0.52f)
private val SubtitleWidths = listOf(0.34f, 0.44f, 0.27f, 0.38f, 0.31f)

/**
 * The one shimmer sweep a skeleton subtree shares. Null where no ancestor
 * provided one; [ShimmerBox] then provides its own for itself alone.
 */
private val LocalShimmerSweep = staticCompositionLocalOf<State<Float>?> { null }

/**
 * Provides the shared shimmer sweep for [content]: one infinite transition
 * for the whole subtree instead of one per placeholder box, and no sweep at
 * all while the app is not in the foreground or reduce-animation is on —
 * a skeleton under a raised player sheet, or on an off-screen pager page
 * that is still composed, must not keep requesting frames. Nested calls
 * are free: an inner provider sees the outer sweep and passes it through,
 * so every skeleton root below can wrap itself and the topmost one wins.
 * Callers that compose several skeleton roots side by side (a feed of
 * shelves) can wrap the whole feed to share one transition across all of
 * them.
 */
@Composable
fun ProvideShimmerSweep(content: @Composable () -> Unit) {
    if (LocalShimmerSweep.current != null) {
        content()
        return
    }
    val reduceAnimation by com.music.bitchord.ui.player.PlayerSettings.reduceAnimation
        .collectAsStateWithLifecycle()
    val foreground = com.music.bitchord.ui.rememberIsForeground() &&
        LocalPageAnimationsEnabled.current
    val transition = rememberInfiniteTransition(label = "skeleton")
    val restingSweep = remember { mutableFloatStateOf(0f) }
    // animateFloat is only called while the sweep can actually be seen:
    // registering it is what makes the transition request frames.
    val sweep: State<Float> = if (reduceAnimation || !foreground) {
        restingSweep
    } else {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(SHIMMER_PERIOD_MS, easing = LinearEasing)),
            label = "sweep",
        )
    }
    CompositionLocalProvider(LocalShimmerSweep provides sweep) {
        content()
    }
}

/**
 * One placeholder block, with a highlight sweeping across it.
 *
 * The sweep is read inside the draw block rather than the composable body: a
 * screenful of these would otherwise recompose on every animation frame, and
 * all any of them needs per frame is a fresh gradient. The sweep itself is
 * shared by the whole skeleton subtree — see [ProvideShimmerSweep].
 */
@Composable
fun ShimmerBox(modifier: Modifier = Modifier, shape: Shape = BlockShape) {
    val sweep = LocalShimmerSweep.current
    if (sweep == null) {
        ProvideShimmerSweep { ShimmerBox(modifier, shape) }
        return
    }
    val base = MaterialTheme.colorScheme.surfaceVariant
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val highlight = remember(base, onSurfaceVariant) {
        onSurfaceVariant.copy(alpha = 0.16f).compositeOver(base)
    }
    Box(
        modifier
            .clip(shape)
            .drawWithCache {
                // The band travels from fully off one edge to fully off the
                // other, which leaves a beat of flat grey between passes rather
                // than a highlight permanently parked somewhere on the block.
                val band = size.width * 0.5f
                val startX = -band + sweep.value * (size.width + band * 2)
                val brush = Brush.horizontalGradient(
                    colors = listOf(base, highlight, base),
                    startX = startX,
                    endX = startX + band,
                )
                onDrawBehind { drawRect(brush) }
            },
    )
}

/** A placeholder for one line of text, sized as a fraction of its parent. */
@Composable
private fun SkeletonLine(fraction: Float, height: Dp, modifier: Modifier = Modifier) {
    ShimmerBox(
        modifier = modifier.fillMaxWidth(fraction).height(height),
        shape = LineShape,
    )
}

/**
 * Stands in for a section heading. Only the title line is drawn — most shelves
 * come back without a subtitle, and guessing wrong shifts everything under it.
 */
@Composable
private fun SectionHeaderSkeleton(index: Int = 0) {
    ProvideShimmerSweep {
    Column(Modifier.padding(horizontal = PAGE_GUTTER, vertical = 10.dp)) {
        SkeletonLine(fraction = TitleWidths[index % TitleWidths.size] * 0.7f, height = 18.dp)
    }
    }
}

/**
 * Stands in for one `SongRow`, down to the 52dp of artwork and the 20dp gutter.
 * [circular] matches the browse rows, where artists are drawn as circles.
 */
@Composable
fun SongRowSkeleton(index: Int = 0, circular: Boolean = false, modifier: Modifier = Modifier) {
    ProvideShimmerSweep {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShimmerBox(Modifier.size(52.dp), if (circular) CircleShape else RowArtShape)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            SkeletonLine(fraction = TitleWidths[index % TitleWidths.size], height = 14.dp)
            Spacer(Modifier.height(7.dp))
            SkeletonLine(fraction = SubtitleWidths[index % SubtitleWidths.size], height = 11.dp)
        }
    }
    }
}

/** A run of track-row placeholders, for search hits and release track lists. */
fun LazyListScope.songListSkeleton(
    count: Int = 8,
    keyPrefix: String = "skeleton:song",
    circular: Boolean = false,
    alpha: Float = 1f,
) {
    items(count, key = { "$keyPrefix:$it" }) { index ->
        Box(Modifier.graphicsLayer { this.alpha = alpha }) {
            SongRowSkeleton(index = index, circular = circular)
        }
    }
}

/**
 * The lead shelf on Home and Explore: near-page-width cards that page sideways.
 *
 * Both carousels below are built on a [LazyRow] with scrolling off rather than a
 * plain [Row], so a card running past the right edge is measured and clipped
 * exactly as the real shelf's is — which is the whole point of a skeleton.
 */
@Composable
private fun HeroShelfSkeleton() {
    ProvideShimmerSweep {
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeaderSkeleton()
        BoxWithConstraints {
            val cardWidth = heroCardWidth(maxWidth)
            LazyRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                userScrollEnabled = false,
            ) {
                items(2) {
                    ShimmerBox(
                        modifier = Modifier.width(cardWidth).aspectRatio(HERO_CARD_RATIO),
                        shape = HeroCardShape,
                    )
                }
            }
        }
    }
    }
}

/** Reserved at the top of Play while Recents loads, matching its saved layout. */
fun LazyListScope.recentlyPlayedSkeleton(listLayout: Boolean) {
    item(key = "skeleton:recently-played") {
        Column(Modifier.padding(bottom = 26.dp)) {
            RecentsHeaderSkeleton()
            if (listLayout) {
                BoxWithConstraints {
                    val columnWidth = trackColumnWidth(maxWidth)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        userScrollEnabled = false,
                    ) {
                        item {
                            Column(Modifier.width(columnWidth)) {
                                repeat(4) { index -> CompactSongRowSkeleton(index) }
                            }
                        }
                    }
                }
            } else {
                BoxWithConstraints {
                    val cardWidth = heroCardWidth(maxWidth)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        userScrollEnabled = false,
                    ) {
                        items(2) {
                            ShimmerBox(
                                modifier = Modifier.width(cardWidth).aspectRatio(HERO_CARD_RATIO),
                                shape = HeroCardShape,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Recents heading plus the adjacent list/grid toggle placeholder. */
@Composable
private fun RecentsHeaderSkeleton() {
    ProvideShimmerSweep {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            SkeletonLine(fraction = TitleWidths.first() * 0.7f, height = 18.dp)
        }
        Spacer(Modifier.width(8.dp))
        ShimmerBox(Modifier.size(32.dp), CircleShape)
    }
    }
}

/** The compact carousel of square cards used by every shelf below the first. */
@Composable
fun ShelfSkeleton(index: Int = 0, cardWidth: Dp = SHELF_CARD_WIDTH, cardCorner: Dp = 12.dp) {
    ProvideShimmerSweep {
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeaderSkeleton(index = index)
        LazyRow(
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            userScrollEnabled = false,
        ) {
            items(3) { card ->
                Column(Modifier.width(cardWidth)) {
                    ShimmerBox(
                        modifier = Modifier.width(cardWidth).aspectRatio(1f),
                        shape = remember(cardCorner) { RoundedCornerShape(cardCorner) },
                    )
                    Spacer(Modifier.height(12.dp))
                    SkeletonLine(fraction = TitleWidths[card % TitleWidths.size], height = 13.dp)
                    Spacer(Modifier.height(6.dp))
                    SkeletonLine(fraction = SubtitleWidths[card % SubtitleWidths.size], height = 11.dp)
                }
            }
        }
    }
    }
}

/** Home and Explore while the first page of shelves is still loading. */
fun LazyListScope.feedSkeleton(shelves: Int = 3, firstIsHero: Boolean = true) {
    if (firstIsHero) {
        item(key = "skeleton:hero") { HeroShelfSkeleton() }
        items(shelves - 1, key = { "skeleton:shelf:$it" }) { index ->
            ShelfSkeleton(index = index + 1)
        }
    } else {
        items(shelves, key = { "skeleton:shelf:$it" }) { index ->
            ShelfSkeleton(index = index)
        }
    }
}

/** Appended to the feed while a further page of shelves is on its way. */
fun LazyListScope.feedMoreSkeleton() {
    item(key = "skeleton:more") { ShelfSkeleton() }
}

/**
 * Individual placeholders for the generated/smart shelves still loading,
 * shown in the slot those shelves will occupy while the rest of the feed is
 * already on screen — instead of blocking the whole feed on them, or letting
 * them pop in and shove everything below down when they land.
 */
fun LazyListScope.smartShelfSkeletons(count: Int = 2) {
    items(count, key = { "skeleton:smart:$it" }) { index ->
        ShelfSkeleton(index = index)
    }
}

/**
 * The Library page's row of Replay cards while the listening history is still
 * being read — two cards at the real ones' 300dp width, credit-card ratio and
 * corner, so the row lands in place rather than pushing the shelves down.
 */
@Composable
fun ReplayCardRowSkeleton(modifier: Modifier = Modifier) {
    ProvideShimmerSweep {
    LazyRow(
        modifier = modifier.padding(vertical = 6.dp),
        contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        userScrollEnabled = false,
    ) {
        items(2) {
            ShimmerBox(
                modifier = Modifier.width(300.dp).aspectRatio(1.586f),
                shape = ReplayCardShape,
            )
        }
    }
    }
}

/** The signed-in library: saved collections, then the run of liked tracks. */
fun LazyListScope.librarySkeleton() {
    item(key = "skeleton:library:shelf") { ShelfSkeleton() }
    item(key = "skeleton:library:header") { SectionHeaderSkeleton(index = 1) }
    songListSkeleton(count = 7, keyPrefix = "skeleton:library:song")
}

/** The Play / Shuffle pair, which only appears once there is something to play. */
@Composable
private fun DetailActionsSkeleton(isArtist: Boolean) {
    ProvideShimmerSweep {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Matches the real pair's inset, height and corner, so the header
            // above them doesn't shift when the track list lands.
            .padding(horizontal = PAGE_GUTTER + 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
    ) {
        ShimmerBox(Modifier.size(50.dp), CircleShape)
        ShimmerBox(Modifier.width(130.dp).height(50.dp), CircleShape)
        if (!isArtist) {
            ShimmerBox(Modifier.size(50.dp), CircleShape)
        }
    }
    }
}

/**
 * An album, playlist or artist page below its header — the header itself is
 * drawn from what the row that was tapped already knew, so it never waits.
 */
fun LazyListScope.detailSkeleton(isArtist: Boolean) {
    if (isArtist) {
        item(key = "skeleton:detail:actions") {
            Column(Modifier.graphicsLayer { alpha = 0.4f }) {
                DetailActionsSkeleton(isArtist = true)
                Spacer(Modifier.height(22.dp))
            }
        }
        item(key = "skeleton:detail:top") {
            Column(Modifier.graphicsLayer { alpha = 0.4f }) {
                SectionHeaderSkeleton()
                // Top songs page four at a time — see [trackColumnWidth] for how
                // wide a page lands.
                BoxWithConstraints {
                    val columnWidth = trackColumnWidth(maxWidth)
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        userScrollEnabled = false,
                    ) {
                        item {
                            Column(Modifier.width(columnWidth)) {
                                repeat(4) { index -> CompactSongRowSkeleton(index) }
                            }
                        }
                    }
                }
            }
        }
        item(key = "skeleton:detail:sections") {
            Box(Modifier.graphicsLayer { alpha = 0.4f }) {
                ShelfSkeleton(index = 2, cardCorner = 10.dp)
            }
        }
        return
    }
    item(key = "skeleton:detail:actions") {
        Column(Modifier.graphicsLayer { alpha = 0.4f }) {
            DetailActionsSkeleton(isArtist = false)
            Spacer(Modifier.height(20.dp))
        }
    }
    songListSkeleton(count = 8, keyPrefix = "skeleton:detail:song", alpha = 0.4f)
}

/** The tighter row used inside the artist page's top-songs pager. */
@Composable
private fun CompactSongRowSkeleton(index: Int) {
    ProvideShimmerSweep {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShimmerBox(Modifier.size(44.dp), CompactArtShape)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            SkeletonLine(fraction = TitleWidths[index % TitleWidths.size], height = 14.dp)
            Spacer(Modifier.height(6.dp))
            SkeletonLine(fraction = SubtitleWidths[index % SubtitleWidths.size], height = 11.dp)
        }
    }
    }
}
