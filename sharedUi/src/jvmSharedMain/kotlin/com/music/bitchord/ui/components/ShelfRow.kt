package com.music.bitchord.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/**
 * What a sideways shelf is wrapped in, on top of the row itself.
 *
 * Nothing on the phone, where a finger drags the row. A window's mouse can't
 * swipe sideways, so the desktop wraps each row in the arrows it pages with,
 * the drag that pulls it, and the horizontal wheel.
 */
interface ShelfRowChrome {
    @Composable
    fun Wrap(state: LazyListState, row: @Composable () -> Unit)
}

private object NoShelfRowChrome : ShelfRowChrome {
    @Composable
    override fun Wrap(state: LazyListState, row: @Composable () -> Unit) = row()
}

val LocalShelfRowChrome = staticCompositionLocalOf<ShelfRowChrome> { NoShelfRowChrome }

/** A sideways-scrolling shelf, in whatever the platform wraps one in — see [ShelfRowChrome].
 *
 * Snaps to each cell rather than stopping mid-card: a fling always settles with
 * a column aligned to the leading edge instead of leaving items cut in half.
 *
 * The row state is saveable, keyed by [stateKey] (the shelf title) when the
 * caller gives one: a shelf scrolled sideways and then out of the vertical
 * viewport used to come back at its first card, because the plain
 * rememberLazyListState died with the lazy item. Callers without a key get
 * the position-keyed saveable state, which the enclosing lazy item's
 * SaveableStateHolder already scopes per item.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfRow(
    contentPadding: PaddingValues,
    horizontalArrangement: Arrangement.Horizontal,
    modifier: Modifier = Modifier,
    state: LazyListState? = null,
    stateKey: String? = null,
    content: LazyListScope.() -> Unit,
) {
    // A caller either always passes its own state or never does, so this
    // branch is stable for a given call site.
    val rowState = state ?: rememberSaveable(
        saver = LazyListState.Saver,
        key = stateKey?.let { "shelf-row-$it" },
    ) { LazyListState() }
    LocalShelfRowChrome.current.Wrap(rowState) {
        LazyRow(
            modifier = modifier,
            state = rowState,
            contentPadding = contentPadding,
            horizontalArrangement = horizontalArrangement,
            flingBehavior = rememberSnapFlingBehavior(lazyListState = rowState),
            content = content,
        )
    }
}
