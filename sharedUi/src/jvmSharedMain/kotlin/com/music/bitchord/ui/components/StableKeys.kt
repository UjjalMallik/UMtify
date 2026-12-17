package com.music.bitchord.ui.components

/**
 * Stable lazy-list keys from item ids, occurrence-suffixed only where an
 * id repeats.
 *
 * The id is what survives a refresh — a track that is still the same track
 * keeps its scroll position, row state and already-decoded thumbnail.
 * Prefixing every key with its position also prevents duplicate-key
 * crashes (a feed can show one video twice in a carousel), but at the cost
 * of defeating identity for every row below any insert/remove/reorder:
 * thumbnails reload and row state is thrown away. Occurrence suffixes
 * keep duplicates distinct while unique items key purely by id, so keys
 * are always unique within the list and stable across reordering.
 */
fun <T> stableOccurrenceKeys(items: List<T>, idOf: (T) -> String): List<String> {
    val totals = HashMap<String, Int>()
    items.forEach { val id = idOf(it); totals[id] = (totals[id] ?: 0) + 1 }
    val seen = HashMap<String, Int>()
    return items.map { item ->
        val id = idOf(item)
        if ((totals[id] ?: 0) <= 1) {
            id
        } else {
            val occurrence = seen[id] ?: 0
            seen[id] = occurrence + 1
            "$id#$occurrence"
        }
    }
}
