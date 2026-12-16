package com.music.bitchord

import com.music.bitchord.ui.BOTTOM_TAB_ORDER
import com.music.bitchord.ui.TAB_EXPLORE
import com.music.bitchord.ui.TAB_HOME
import com.music.bitchord.ui.TAB_LIBRARY
import com.music.bitchord.ui.TAB_SEARCH
import com.music.bitchord.ui.resolveTabTap
import org.junit.Assert.assertEquals
import org.junit.Test

class TabNavigationTest {

    @Test
    fun `bottom bar order is Home Library Search`() {
        assertEquals(listOf(TAB_HOME, TAB_LIBRARY, TAB_EXPLORE), BOTTOM_TAB_ORDER)
        // Indices are the left-to-right positions; the profile avatar is
        // drawn after Search by the bars themselves.
        assertEquals(0, TAB_HOME)
        assertEquals(1, TAB_LIBRARY)
        assertEquals(2, TAB_EXPLORE)
    }

    @Test
    fun `online Search opens Explore first`() {
        assertEquals(
            TAB_EXPLORE,
            resolveTabTap(
                tapped = TAB_EXPLORE,
                selectedTab = TAB_HOME,
                isOffline = false,
                exploreRetap = false,
                searchDoubleTap = false,
            ),
        )
        assertEquals(
            TAB_EXPLORE,
            resolveTabTap(
                tapped = TAB_EXPLORE,
                selectedTab = TAB_LIBRARY,
                isOffline = false,
                exploreRetap = false,
                searchDoubleTap = false,
            ),
        )
    }

    @Test
    fun `online re-tap or double-tap still opens the search input`() {
        assertEquals(
            TAB_SEARCH,
            resolveTabTap(TAB_EXPLORE, TAB_EXPLORE, isOffline = false, exploreRetap = true, searchDoubleTap = false),
        )
        assertEquals(
            TAB_SEARCH,
            resolveTabTap(TAB_EXPLORE, TAB_HOME, isOffline = false, exploreRetap = false, searchDoubleTap = true),
        )
    }

    @Test
    fun `offline Search bypasses Explore straight to the search input`() {
        for (from in listOf(TAB_HOME, TAB_LIBRARY, TAB_EXPLORE, TAB_SEARCH)) {
            assertEquals(
                TAB_SEARCH,
                resolveTabTap(
                    tapped = TAB_EXPLORE,
                    selectedTab = from,
                    isOffline = true,
                    exploreRetap = false,
                    searchDoubleTap = false,
                ),
            )
        }
    }

    @Test
    fun `other tabs are unaffected online or offline`() {
        for (offline in listOf(false, true)) {
            assertEquals(
                TAB_HOME,
                resolveTabTap(TAB_HOME, TAB_LIBRARY, offline, exploreRetap = false, searchDoubleTap = false),
            )
            assertEquals(
                TAB_LIBRARY,
                resolveTabTap(TAB_LIBRARY, TAB_HOME, offline, exploreRetap = false, searchDoubleTap = false),
            )
        }
    }
}
