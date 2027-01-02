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

/**
 * What the UI does when Offline Mode is switched on by hand.
 *
 * Toggling Offline Mode on — from Settings or the profile selector — is a
 * deliberate "take me to what's on this device", so it lands on Offline
 * Home (Listen Now) whatever was open: detail pages, Settings and its
 * sub-screens, and overlays close, and the Now Playing sheet comes down if
 * it was raised for a track that needs the network (that track is being
 * stopped or advanced past by the playback service at the same moment).
 * A track already on the device keeps its sheet.
 *
 * Two non-events deliberately do nothing: losing the connection (not a
 * manual toggle — the listener did not ask to move) and switching Offline
 * Mode back off (stay on the current tab; the online feed returns under
 * Home by itself).
 */
data class OfflineToggleTransition(
    /** Tab to select; the current one when nothing moves. */
    val targetTab: Int,
    val navigateToOfflineHome: Boolean,
    val clearDetail: Boolean,
    val closeSettingsAndOverlays: Boolean,
    val dismissPlayer: Boolean,
    val refreshOfflineHome: Boolean,
)

fun resolveOfflineToggleTransition(
    /** True only for the listener flipping the Offline Mode switch. */
    manualToggle: Boolean,
    /** The switch's new value. */
    enabled: Boolean,
    /** The switch's previous value, so a cold start already offline is no event. */
    wasEnabled: Boolean,
    selectedTab: Int,
    detailOpen: Boolean,
    settingsOpen: Boolean,
    playerOpen: Boolean,
    /** Null when nothing is loaded; unknown counts as online for dismissal. */
    currentTrackOnline: Boolean?,
): OfflineToggleTransition {
    val switchingOn = manualToggle && enabled && !wasEnabled
    if (!switchingOn) {
        return OfflineToggleTransition(
            targetTab = selectedTab,
            navigateToOfflineHome = false,
            clearDetail = false,
            closeSettingsAndOverlays = false,
            dismissPlayer = false,
            refreshOfflineHome = false,
        )
    }
    return OfflineToggleTransition(
        targetTab = TAB_HOME,
        navigateToOfflineHome = true,
        clearDetail = detailOpen,
        closeSettingsAndOverlays = settingsOpen,
        dismissPlayer = playerOpen && currentTrackOnline != false,
        refreshOfflineHome = true,
    )
}

/**
 * Identity key for account-scoped screen caches (Home/Library
 * stale-while-revalidate slots). Account and profile both count — two
 * profiles of one account have different shelves — and signed-out is
 * its own identity, never a wildcard that matches a signed-in cache.
 */
fun accountCacheIdentity(accountId: String?, profileId: String?): String =
    if (accountId.isNullOrBlank()) {
        "signed-out"
    } else {
        "$accountId:${profileId.orEmpty()}"
    }
