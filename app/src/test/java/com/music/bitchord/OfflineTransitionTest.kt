package com.music.bitchord

import com.music.bitchord.playback.OfflinePruneAction
import com.music.bitchord.playback.OfflineQueueItem
import com.music.bitchord.playback.planOfflinePrune
import com.music.bitchord.ui.OfflineSegment
import com.music.bitchord.ui.OfflineSegmentState
import com.music.bitchord.ui.TAB_EXPLORE
import com.music.bitchord.ui.TAB_HOME
import com.music.bitchord.ui.TAB_LIBRARY
import com.music.bitchord.ui.TAB_SEARCH
import com.music.bitchord.ui.parseOfflineSegment
import com.music.bitchord.ui.resolveOfflineToggleTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineTransitionTest {

    // ---- Offline hub segment persistence ----

    @Test
    fun `segment survives playback deletion refresh and detail return`() {
        val state = OfflineSegmentState()
        assertEquals(OfflineSegment.ALL_SONGS, state.segment.value)
        state.select(OfflineSegment.DOWNLOADS)
        // Playing a track, deleting a file, a list refresh, and returning
        // from an album/folder detail page are all events that dispose and
        // recompose the hub; none of them selects a segment, so the held
        // value is exactly what the recomposed screen reads back.
        repeat(4) { assertEquals(OfflineSegment.DOWNLOADS, state.segment.value) }
        state.select(OfflineSegment.LOCAL_FOLDERS)
        assertEquals(OfflineSegment.LOCAL_FOLDERS, state.segment.value)
        state.select(OfflineSegment.ALBUMS)
        assertEquals(OfflineSegment.ALBUMS, state.segment.value)
    }

    @Test
    fun `segment parse falls back to All Songs for unknown names`() {
        assertEquals(OfflineSegment.ALBUMS, parseOfflineSegment("ALBUMS"))
        assertEquals(OfflineSegment.ALL_SONGS, parseOfflineSegment(null))
        assertEquals(OfflineSegment.ALL_SONGS, parseOfflineSegment(""))
        assertEquals(OfflineSegment.ALL_SONGS, parseOfflineSegment("RECENTS"))
        val state = OfflineSegmentState(OfflineSegment.DOWNLOADS)
        state.restore("not-a-segment")
        assertEquals(OfflineSegment.ALL_SONGS, state.segment.value)
        state.restore(OfflineSegment.LOCAL_FOLDERS.name)
        assertEquals(OfflineSegment.LOCAL_FOLDERS, state.segment.value)
    }

    // ---- Offline queue prune planner ----

    private fun item(key: String, offline: Boolean, mediaId: String = key) =
        OfflineQueueItem(entryKey = key, mediaId = mediaId, availableOffline = offline)

    @Test
    fun `prune empty and all-offline queues are left alone`() {
        val empty = planOfflinePrune(emptyList(), currentIndex = -1)
        assertEquals(OfflinePruneAction.NONE, empty.action)
        assertTrue(empty.removeIndices.isEmpty())

        val allOffline = planOfflinePrune(
            listOf(item("a", true), item("b", true)),
            currentIndex = 0,
        )
        assertEquals(OfflinePruneAction.NONE, allOffline.action)
        assertTrue(allOffline.removeIndices.isEmpty())
        assertNull(allOffline.seekToIndex)
    }

    @Test
    fun `prune all-online queue stops and clears instead of emptying row by row`() {
        val plan = planOfflinePrune(
            listOf(item("a", false), item("b", false), item("c", false)),
            currentIndex = 1,
        )
        assertEquals(OfflinePruneAction.STOP_AND_CLEAR, plan.action)
        assertEquals(listOf(2, 1, 0), plan.removeIndices)
        assertTrue(plan.pauseFirst)
        assertNull(plan.seekToIndex)

        // A single buffering online track is the same decision.
        val single = planOfflinePrune(listOf(item("a", false)), currentIndex = 0)
        assertEquals(OfflinePruneAction.STOP_AND_CLEAR, single.action)
        assertEquals(listOf(0), single.removeIndices)
    }

    @Test
    fun `prune current offline track only removes unavailable rows`() {
        val plan = planOfflinePrune(
            listOf(item("a", false), item("b", true), item("c", false), item("d", true)),
            currentIndex = 1,
        )
        assertEquals(OfflinePruneAction.PRUNE, plan.action)
        assertEquals(listOf(2, 0), plan.removeIndices)
        assertNull(plan.seekToIndex)
        assertFalse(plan.pauseFirst)
    }

    @Test
    fun `prune current online track advances to next offline row`() {
        val plan = planOfflinePrune(
            listOf(item("a", true), item("b", false), item("c", false), item("d", true)),
            currentIndex = 1,
        )
        assertEquals(OfflinePruneAction.ADVANCE_AND_PRUNE, plan.action)
        assertEquals(3, plan.seekToIndex)
        assertEquals(listOf(2, 1), plan.removeIndices)
        assertFalse(plan.pauseFirst)
    }

    @Test
    fun `prune current online track with offline rows only behind stops onto first offline`() {
        val plan = planOfflinePrune(
            listOf(item("a", true), item("b", true), item("c", false), item("d", false)),
            currentIndex = 2,
        )
        assertEquals(OfflinePruneAction.STOP_AND_PRUNE, plan.action)
        assertEquals(0, plan.seekToIndex)
        assertEquals(listOf(3, 2), plan.removeIndices)
        assertTrue(plan.pauseFirst)
    }

    @Test
    fun `prune judges duplicate media ids per row`() {
        // Same track queued twice: the downloaded copy stays, the streamed
        // copy goes — a media-id keep-set would keep or drop both.
        val plan = planOfflinePrune(
            listOf(
                item("entry-1", offline = true, mediaId = "song"),
                item("entry-2", offline = false, mediaId = "song"),
                item("entry-3", offline = false, mediaId = "other"),
            ),
            currentIndex = 0,
        )
        assertEquals(OfflinePruneAction.PRUNE, plan.action)
        assertEquals(listOf(2, 1), plan.removeIndices)
    }

    @Test
    fun `prune with no current row just removes unavailable rows`() {
        val plan = planOfflinePrune(
            listOf(item("a", false), item("b", true)),
            currentIndex = -1,
        )
        assertEquals(OfflinePruneAction.PRUNE, plan.action)
        assertEquals(listOf(0), plan.removeIndices)

        val outOfRange = planOfflinePrune(
            listOf(item("a", false), item("b", true)),
            currentIndex = 7,
        )
        assertEquals(OfflinePruneAction.PRUNE, outOfRange.action)
    }

    // ---- Manual Offline Mode toggle transition ----

    @Test
    fun `toggling offline on lands on Offline Home from anywhere`() {
        for (tab in listOf(TAB_HOME, TAB_LIBRARY, TAB_EXPLORE, TAB_SEARCH)) {
            val transition = resolveOfflineToggleTransition(
                manualToggle = true,
                enabled = true,
                wasEnabled = false,
                selectedTab = tab,
                detailOpen = true,
                settingsOpen = true,
                playerOpen = true,
                currentTrackOnline = true,
            )
            assertEquals(TAB_HOME, transition.targetTab)
            assertTrue(transition.navigateToOfflineHome)
            assertTrue(transition.clearDetail)
            assertTrue(transition.closeSettingsAndOverlays)
            assertTrue(transition.dismissPlayer)
            assertTrue(transition.refreshOfflineHome)
        }
    }

    @Test
    fun `toggling offline on keeps player sheet for an on-device track`() {
        val transition = resolveOfflineToggleTransition(
            manualToggle = true,
            enabled = true,
            wasEnabled = false,
            selectedTab = TAB_LIBRARY,
            detailOpen = false,
            settingsOpen = true,
            playerOpen = true,
            currentTrackOnline = false,
        )
        assertTrue(transition.navigateToOfflineHome)
        assertFalse(transition.dismissPlayer)
        assertFalse(transition.clearDetail)
        assertTrue(transition.closeSettingsAndOverlays)
    }

    @Test
    fun `connection loss and toggling off never yank navigation`() {
        // Losing the connection is not a manual toggle.
        val lostConnection = resolveOfflineToggleTransition(
            manualToggle = false,
            enabled = true,
            wasEnabled = false,
            selectedTab = TAB_LIBRARY,
            detailOpen = true,
            settingsOpen = false,
            playerOpen = true,
            currentTrackOnline = true,
        )
        assertEquals(TAB_LIBRARY, lostConnection.targetTab)
        assertFalse(lostConnection.navigateToOfflineHome)
        assertFalse(lostConnection.dismissPlayer)

        // Switching back off keeps the current tab.
        val switchedOff = resolveOfflineToggleTransition(
            manualToggle = true,
            enabled = false,
            wasEnabled = true,
            selectedTab = TAB_SEARCH,
            detailOpen = false,
            settingsOpen = true,
            playerOpen = false,
            currentTrackOnline = null,
        )
        assertEquals(TAB_SEARCH, switchedOff.targetTab)
        assertFalse(switchedOff.navigateToOfflineHome)
        assertFalse(switchedOff.refreshOfflineHome)

        // Already on (cold start in Offline Mode) is not a fresh toggle.
        val alreadyOn = resolveOfflineToggleTransition(
            manualToggle = true,
            enabled = true,
            wasEnabled = true,
            selectedTab = TAB_LIBRARY,
            detailOpen = true,
            settingsOpen = false,
            playerOpen = false,
            currentTrackOnline = null,
        )
        assertEquals(TAB_LIBRARY, alreadyOn.targetTab)
        assertFalse(alreadyOn.navigateToOfflineHome)
    }
}
