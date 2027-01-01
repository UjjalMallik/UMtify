package com.music.bitchord

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.playback.smart.RecommendationEngine
import com.music.bitchord.ui.HomeRefreshPolicy
import com.music.bitchord.ui.screens.recentHistoryItems
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HomeRefreshAndRecentsTest {

    private fun item(id: String, title: String = "Song $id") = ShelfItem(
        title = title,
        subtitle = "Artist $id",
        thumbnailUrl = null,
        videoId = id,
        browseId = null,
    )

    @Test
    fun recentHistoryKeepsSingleAndOddItems() {
        assertEquals(0, recentHistoryItems(emptyList()).size)
        // The old even-truncation turned one survivor into an empty body.
        assertEquals(1, recentHistoryItems(listOf(item("a"))).size)
        assertEquals(3, recentHistoryItems(listOf(item("a"), item("b"), item("c"))).size)
        assertEquals(18, recentHistoryItems((1..30).map { item("$it") }).size)
    }

    @Test
    fun timeOfDayPillDoesNotCannibaliseRecents() {
        val recents = (1..6).map { item("v$it") }
        val shelves = listOf(
            HomeShelf("Evening Chill", recents.take(4), "time of day"),
            HomeShelf("Recents", recents, "recently played"),
            HomeShelf("Mixed for you", recents.take(3) + item("fresh"), "mix"),
        )
        val out = RecommendationEngine.deduplicateAndFilterHomeShelves(shelves)
        val recentsOut = out.first { it.title == "Recents" }
        assertEquals(6, recentsOut.items.size)
        // Later generated shelves still dedupe against Recents.
        val mixed = out.firstOrNull { it.title == "Mixed for you" }
        assertTrue(mixed == null || mixed.items.none { it.videoId in setOf("v1", "v2", "v3") })
    }

    @Test
    fun recentsWithLocalIdentitySurviveDedupe() {
        val local = ShelfItem(
            title = "Local Song",
            subtitle = "Local Artist",
            thumbnailUrl = null,
            videoId = "content://media/external/audio/media/42",
            browseId = null,
        )
        val out = RecommendationEngine.deduplicateAndFilterHomeShelves(
            listOf(HomeShelf("Recents", listOf(local), "")),
        )
        assertEquals(1, out.first().items.size)
    }

    @Test
    fun timedReturnsNullOnTimeoutAndFailure() = runTest {
        assertEquals("ok", HomeRefreshPolicy.timed(1_000) { "ok" })
        assertNull(HomeRefreshPolicy.timed(50) { delay(10_000); "late" })
        assertNull(HomeRefreshPolicy.timed<String>(1_000) { error("boom") })
    }

    @Test
    fun timedPropagatesCallerCancellation() = runTest {
        val job = async {
            try {
                HomeRefreshPolicy.timed(10_000) { delay(10_000); "x" }
                fail("expected cancellation")
            } catch (expected: CancellationException) {
                throw expected
            }
        }
        job.cancel()
        try {
            job.await()
            fail("expected cancellation")
        } catch (expected: CancellationException) {
            // expected
        }
    }

    @Test
    fun refreshingFlagAlwaysResets() = runTest {
        val states = mutableListOf<Boolean>()
        HomeRefreshPolicy.runRefreshing(states::add) { }
        assertEquals(listOf(true, false), states)

        states.clear()
        try {
            HomeRefreshPolicy.runRefreshing(states::add) { error("boom") }
            fail("expected failure")
        } catch (expected: IllegalStateException) {
            // expected
        }
        assertEquals(listOf(true, false), states)
    }

    @Test
    fun boundedRefreshingReleasesIndicatorWhileWorkContinues() = runTest {
        val states = mutableListOf<Boolean>()
        var finished = false
        HomeRefreshPolicy.runRefreshingBounded(
            scope = backgroundScope,
            setRefreshing = states::add,
            budgetMs = 1_000,
        ) {
            delay(10_000)
            finished = true
        }
        // Indicator released at the budget, work not cancelled.
        assertEquals(listOf(true, false), states)
        assertEquals(false, finished)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(true, finished)
    }
}
