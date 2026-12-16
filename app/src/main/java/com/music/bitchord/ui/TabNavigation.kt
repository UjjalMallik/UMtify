package com.music.bitchord.ui

/**
 * Bottom-navigation tab indices, in the order the bar draws them.
 *
 * The visible bar is Home -> Library -> Search (profile avatar on the far
 * right, drawn by the bars themselves as a standalone circle rather than a
 * tab). Library sits in the middle and Search on the right, where a
 * right-handed thumb reaches it without stretching across the bar.
 *
 * [TAB_EXPLORE] is the visible Search button: online it opens Explore first
 * and the search input is one more tap on Explore's search bar.
 * [TAB_SEARCH] is the hidden fourth state — the active search input screen —
 * and is never drawn as a button of its own; the bars receive a dummy entry
 * in that slot and render the profile circle there instead.
 */
const val TAB_HOME = 0
const val TAB_LIBRARY = 1
const val TAB_EXPLORE = 2
const val TAB_SEARCH = 3

/** The visible bottom-bar tabs, left to right: Home, Library, Search. */
val BOTTOM_TAB_ORDER: List<Int> = listOf(TAB_HOME, TAB_LIBRARY, TAB_EXPLORE)

/**
 * Where a bottom-bar tap lands.
 *
 * Online, the Search button ([TAB_EXPLORE]) opens Explore; only a re-tap
 * while already on Explore ([exploreRetap]) or a quick double-tap
 * ([searchDoubleTap]) goes straight to the active search input, as before.
 *
 * Offline — Offline Mode switched on, or no connection at all — Explore has
 * nothing to show that does not need the network, so the Search button
 * bypasses it completely and lands directly on the active offline search
 * input ([TAB_SEARCH]), whose field the caller then focuses with the soft
 * keyboard up.
 */
fun resolveTabTap(
    tapped: Int,
    selectedTab: Int,
    isOffline: Boolean,
    exploreRetap: Boolean,
    searchDoubleTap: Boolean,
): Int = if (
    tapped == TAB_EXPLORE &&
    (isOffline || (selectedTab == TAB_EXPLORE && exploreRetap) || searchDoubleTap)
) {
    TAB_SEARCH
} else {
    tapped
}
