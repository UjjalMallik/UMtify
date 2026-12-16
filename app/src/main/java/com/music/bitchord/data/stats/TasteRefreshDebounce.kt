package com.music.bitchord.data.stats

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/** How long taste actions must stay quiet before the shelves re-score. */
const val TASTE_REFRESH_DEBOUNCE_MS = 2_000L

/**
 * The taste-action revisions that should actually refresh the smart shelves.
 *
 * The revision flow is a [kotlinx.coroutines.flow.StateFlow], so collecting
 * it replays the current value: that first emission is where the listener
 * already was, not something they just did, and must not trigger a refresh
 * on every start. After that, rapid actions — liking three tracks, skipping
 * down a queue — coalesce: only the last revision of a burst is emitted,
 * once [timeoutMs] of quiet has passed, so one smooth background re-score
 * replaces a refresh per tap.
 */
@OptIn(FlowPreview::class)
fun Flow<Long>.debouncedTasteActions(
    timeoutMs: Long = TASTE_REFRESH_DEBOUNCE_MS,
): Flow<Long> = drop(1)
    .distinctUntilChanged()
    .debounce(timeoutMs)
