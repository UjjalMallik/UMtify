package com.music.bitchord

import com.music.bitchord.ui.player.LyricsShareLine
import com.music.bitchord.ui.player.LyricsShareWord
import com.music.bitchord.ui.player.LyricsVideoPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsVideoPlanTest {
    private fun line(text: String, start: Long, end: Long) =
        LyricsShareLine(text, null, startMs = start, endMs = end)

    @Test
    fun `window covers selected lines with lead and tail`() {
        val plan = LyricsVideoPlan.plan(
            listOf(line("a", 10_000, 13_000), line("b", 13_000, 16_000)),
        )
        assertEquals(9_650, plan.windowStartMs)
        assertEquals(16_650, plan.windowEndMs)
        assertFalse(plan.trimmed)
        assertTrue(plan.timed)
    }

    @Test
    fun `selection over thirty seconds trims and drops late lines`() {
        val lines = (0..10).map { line("l$it", it * 4_000L, it * 4_000L + 4_000) }
        val plan = LyricsVideoPlan.plan(lines)
        assertEquals(30_000, plan.durationMs)
        assertTrue(plan.trimmed)
        assertTrue(plan.lines.all { it.startMs < plan.windowEndMs })
    }

    @Test
    fun `untimed lines spread evenly inside cap`() {
        val plan = LyricsVideoPlan.plan(
            listOf(LyricsShareLine("a", null), LyricsShareLine("b", null)),
        )
        assertFalse(plan.timed)
        assertEquals(7_000, plan.durationMs)
    }

    @Test
    fun `active line and word progress follow timing`() {
        val timed = LyricsShareLine(
            "hello world", null, startMs = 1_000, endMs = 3_000,
            words = listOf(
                LyricsShareWord("hello", 1_000, 2_000),
                LyricsShareWord("world", 2_000, 3_000),
            ),
        )
        val plan = LyricsVideoPlan.plan(listOf(timed, line("next", 3_000, 5_000)))
        assertEquals(0, LyricsVideoPlan.activeIndex(plan, 1_500))
        assertEquals(1, LyricsVideoPlan.activeIndex(plan, 3_500))
        val progress = LyricsVideoPlan.lineProgress(plan.lines[0], 2_000)
        assertTrue(progress in 0.4f..0.6f)
        assertEquals(1f, LyricsVideoPlan.lineProgress(plan.lines[0], 3_000))
    }
}
