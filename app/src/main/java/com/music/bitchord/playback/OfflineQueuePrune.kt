package com.music.bitchord.playback

/**
 * One queue row as the offline prune sees it. [entryKey] is the row's own
 * identity (queue entry id, falling back to a positional key), never just
 * the media id: the same track can be queued twice with different copies
 * behind it — one downloaded, one streamed — and each row is judged alone.
 */
data class OfflineQueueItem(
    val entryKey: String,
    val mediaId: String,
    val availableOffline: Boolean,
)

enum class OfflinePruneAction {
    /** Nothing to take out. */
    NONE,

    /** Take out the unavailable rows; the current row survives. */
    PRUNE,

    /**
     * The current row needs the network but an offline row follows it:
     * seek to that row first, then take the unavailable rows out, so the
     * listener lands on music instead of an error.
     */
    ADVANCE_AND_PRUNE,

    /**
     * The current row needs the network and offline rows exist only behind
     * it: pause onto the first offline row and take the unavailable rows
     * out. Replaying history unasked would be worse than stopping.
     */
    STOP_AND_PRUNE,

    /**
     * Nothing in the queue can play offline: stop and clear in one guarded
     * step rather than leaving a buffering online row for the offline gate
     * to refuse into an error loop.
     */
    STOP_AND_CLEAR,
}

data class OfflinePrunePlan(
    val action: OfflinePruneAction,
    /** Original-timeline indices to remove, highest first. */
    val removeIndices: List<Int>,
    /** Original-timeline index to seek to before removing, if any. */
    val seekToIndex: Int?,
    /** Pause before seeking/removing (the stop actions). */
    val pauseFirst: Boolean,
)

/**
 * Plans what switching Offline Mode on does to the live queue.
 *
 * Pure, so the cases that used to crash — an all-online queue emptied row
 * by row under a buffering player, duplicate rows judged by media id —
 * are decided here and unit-tested, and the service only executes the
 * plan against a revalidated timeline.
 */
fun planOfflinePrune(items: List<OfflineQueueItem>, currentIndex: Int): OfflinePrunePlan {
    if (items.isEmpty()) {
        return OfflinePrunePlan(OfflinePruneAction.NONE, emptyList(), null, pauseFirst = false)
    }
    val unavailable = items.indices.filter { !items[it].availableOffline }
    if (unavailable.isEmpty()) {
        return OfflinePrunePlan(OfflinePruneAction.NONE, emptyList(), null, pauseFirst = false)
    }
    val removeDescending = unavailable.sortedDescending()
    val firstOffline = items.indexOfFirst { it.availableOffline }
    if (firstOffline < 0) {
        return OfflinePrunePlan(
            action = OfflinePruneAction.STOP_AND_CLEAR,
            removeIndices = items.indices.sortedDescending(),
            seekToIndex = null,
            pauseFirst = true,
        )
    }
    val current = currentIndex.takeIf { it in items.indices }
    if (current == null || items[current].availableOffline) {
        return OfflinePrunePlan(
            action = OfflinePruneAction.PRUNE,
            removeIndices = removeDescending,
            seekToIndex = null,
            pauseFirst = false,
        )
    }
    val nextOffline = (current + 1 until items.size).firstOrNull { items[it].availableOffline }
    return if (nextOffline != null) {
        OfflinePrunePlan(
            action = OfflinePruneAction.ADVANCE_AND_PRUNE,
            removeIndices = removeDescending,
            seekToIndex = nextOffline,
            pauseFirst = false,
        )
    } else {
        OfflinePrunePlan(
            action = OfflinePruneAction.STOP_AND_PRUNE,
            removeIndices = removeDescending,
            seekToIndex = firstOffline,
            pauseFirst = true,
        )
    }
}
