package com.music.bitchord

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.ui.player.lyricsLineEstimateMs
import com.music.bitchord.ui.player.lyricsRangeAfterTap
import com.music.bitchord.ui.player.lyricsRangeAfterTapCapped
import com.music.bitchord.ui.player.lyricsSelectionDurationMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The continuous-range selection rule: no skipped lines ever, and no
 * extension past the 30-second video cap.
 */
class LyricsSelectionTest {
    private fun timed(count: Int, eachMs: Long = 4_000L): List<LyricLine> =
        (0 until count).map { LyricLine(timeMs = (it + 1) * eachMs, text = "line $it") }

    @Test
    fun `first tap selects one line`() {
        assertEquals(3..3, lyricsRangeAfterTap(null, 3))
    }

    @Test
    fun `tapping a distant line fills every line between`() {
        assertEquals(2..6, lyricsRangeAfterTap(2..2, 6))
        assertEquals(1..6, lyricsRangeAfterTap(2..6, 1))
    }

    @Test
    fun `tapping an endpoint shrinks the range from that end`() {
        assertEquals(3..6, lyricsRangeAfterTap(2..6, 2))
        assertEquals(2..5, lyricsRangeAfterTap(2..6, 6))
    }

    @Test
    fun `tapping an interior line shrinks the range to end there`() {
        assertEquals(2..4, lyricsRangeAfterTap(2..6, 4))
    }

    @Test
    fun `tapping the only selected line clears the selection`() {
        assertNull(lyricsRangeAfterTap(4..4, 4))
    }

    @Test
    fun `timed duration is the sung span plus lead and tail`() {
        // Lines at 4s, 8s, 12s; the third sings until the fourth at 16s.
        assertEquals(13_000L, lyricsSelectionDurationMs(timed(6), 0..2))
    }

    @Test
    fun `extension past thirty seconds is refused and the range is kept`() {
        val lines = timed(12)
        val current = 0..5 // 4s..28s sung span + 1s = 25s
        assertEquals(25_000L, lyricsSelectionDurationMs(lines, current))
        val result = lyricsRangeAfterTapCapped(lines, current, 8)
        assertTrue(result.refusedForCap)
        assertEquals(current, result.range)
    }

    @Test
    fun `extension landing exactly on the cap is allowed`() {
        val lines = timed(12)
        // 0..6 spans 4s..32s = 28s sung + 1s lead/tail = 29s; one more
        // 1s-spaced line lands on exactly 30s.
        val dense = (0 until 40).map { LyricLine(timeMs = (it + 1) * 1_000L, text = "l$it") }
        val result = lyricsRangeAfterTapCapped(dense, 0..27, 28)
        assertFalse(result.refusedForCap)
        assertEquals(0..28, result.range)
        assertEquals(30_000L, lyricsSelectionDurationMs(dense, 0..28))
        assertTrue(lyricsRangeAfterTapCapped(lines, 0..6, 7).refusedForCap)
    }

    @Test
    fun `shrinking is allowed even when the current range is over the cap`() {
        val lines = timed(12)
        val result = lyricsRangeAfterTapCapped(lines, 0..10, 10)
        assertFalse(result.refusedForCap)
        assertEquals(0..9, result.range)
    }

    @Test
    fun `a single line longer than the cap may still be picked alone`() {
        val lines = listOf(
            LyricLine(timeMs = 1_000L, text = "held note", sungUntilMs = 45_000L),
            LyricLine(timeMs = 46_000L, text = "next"),
        )
        val result = lyricsRangeAfterTapCapped(lines, null, 0)
        assertFalse(result.refusedForCap)
        assertEquals(0..0, result.range)
        // But extending from it is still refused.
        assertTrue(lyricsRangeAfterTapCapped(lines, 0..0, 1).refusedForCap)
    }

    @Test
    fun `untimed duration sums per-line estimates and the cap applies`() {
        val lines = (0 until 12).map { LyricLine(timeMs = 0L, text = "x".repeat(40)) }
        val each = lyricsLineEstimateMs("x".repeat(40))
        assertEquals(each * 3, lyricsSelectionDurationMs(lines, 0..2))
        val within = (30_000L / each).toInt() // whole lines that fit
        val ok = lyricsRangeAfterTapCapped(lines, 0..(within - 2), within - 1)
        assertFalse(ok.refusedForCap)
        val refused = lyricsRangeAfterTapCapped(lines, 0..(within - 1), within)
        assertTrue(refused.refusedForCap)
        assertEquals(0..(within - 1), refused.range)
    }

    @Test
    fun `blank instrumental lines inside a timed range cost their real time`() {
        val lines = listOf(
            LyricLine(timeMs = 2_000L, text = "before"),
            LyricLine(timeMs = 5_000L, text = ""),
            LyricLine(timeMs = 11_000L, text = "after"),
            LyricLine(timeMs = 14_000L, text = "next"),
        )
        // 2s..14s sung span + 1s lead/tail, the 6s break included.
        assertEquals(13_000L, lyricsSelectionDurationMs(lines, 0..2))
    }
}
