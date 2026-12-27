package com.music.bitchord

import com.music.bitchord.ui.player.LyricsShareLine
import com.music.bitchord.ui.player.LyricsVideoLayout
import com.music.bitchord.ui.player.LYRICS_VIDEO_VIVID_PALETTE
import com.music.bitchord.ui.player.LyricsVideoFrameLayout
import com.music.bitchord.ui.player.LyricsVideoStyle
import com.music.bitchord.ui.player.LyricsVideoTheme
import com.music.bitchord.ui.player.lyricsVideoWordColor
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
    fun `untimed lines hold for their estimated sung length`() {
        val plan = LyricsVideoPlan.plan(
            listOf(
                LyricsShareLine("short", null),
                LyricsShareLine("a much longer line that takes longer to sing", null),
            ),
        )
        assertFalse(plan.timed)
        assertFalse(plan.trimmed)
        assertTrue(plan.lines[1].endMs - plan.lines[1].startMs >
            plan.lines[0].endMs - plan.lines[0].startMs)
        assertTrue(plan.durationMs <= LyricsVideoPlan.MAX_DURATION_MS)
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

    @Test
    fun `wrap keeps every word and never ellipsises`() {
        val text = "Dance Basanti dance with me tonight under the silver " +
            "moonlight and the city lights are shining bright for you"
        // Fake measure: 10px per character, 220px rows.
        val rows = LyricsVideoLayout.wrap(text, 220f) { it.length * 10f }
        assertTrue(rows.size > 1)
        assertTrue(rows.all { it.text.length * 10f <= 220f })
        assertEquals(text.split(" "), rows.flatMap { it.text.split(" ") })
        assertTrue(rows.none { it.text.contains("\u2026") || it.text.contains("...") })
        // Row offsets point back into the original line for the sweep.
        rows.forEach { row ->
            assertEquals(row.text, text.substring(row.startChar, row.startChar + row.text.length))
        }
    }

    @Test
    fun `wrap splits a single over-wide word instead of cutting it`() {
        val word = "supercalifragilisticexpialidocious"
        val rows = LyricsVideoLayout.wrap(word, 100f) { it.length * 10f }
        assertEquals(word, rows.joinToString("") { it.text })
        assertTrue(rows.all { it.text.length <= 10 })
    }

    @Test
    fun `wrap handles spaceless scripts by character`() {
        val text = "\u3042".repeat(50)
        val rows = LyricsVideoLayout.wrap(text, 120f) { it.length * 10f }
        assertEquals(text, rows.joinToString("") { it.text })
    }

    @Test
    fun `font size shrinks for longer lines and larger passages`() {
        assertTrue(
            LyricsVideoLayout.activeFontSize(12, 2) >
                LyricsVideoLayout.activeFontSize(60, 2),
        )
        assertTrue(
            LyricsVideoLayout.activeFontSize(12, 2) >
                LyricsVideoLayout.activeFontSize(12, 9),
        )
        assertTrue(LyricsVideoLayout.activeFontSize(200, 20) >= 36f)
    }

    @Test
    fun `at least ten genuinely distinct video themes`() {
        val themes = LyricsVideoTheme.entries
        assertTrue(themes.size >= 10)
        assertEquals(themes.size, themes.map { it.label }.distinct().size)
        assertEquals(themes.size, themes.map { it.accent }.distinct().size)
        assertEquals(themes.size, themes.map { it.top to it.bottom }.distinct().size)
        assertEquals(themes.size, themes.map { it.decoration }.distinct().size)
        // Richer palettes: every theme carries its own three-stop gradient.
        assertEquals(
            themes.size,
            themes.map { Triple(it.top, it.mid, it.bottom) }.distinct().size,
        )
        assertTrue(themes.all { it.mid != it.top && it.mid != it.bottom })
    }

    @Test
    fun `five lyric styles with multicolor karaoke the default`() {
        assertTrue(LyricsVideoStyle.entries.size >= 4)
        assertEquals(5, LyricsVideoStyle.entries.size)
        assertEquals(LyricsVideoStyle.MULTICOLOR_KARAOKE, LyricsVideoStyle.DEFAULT)
        assertEquals(LyricsVideoStyle.DEFAULT, LyricsVideoStyle.entries.first())
    }

    @Test
    fun `multicolor palette is the in-app vivid palette`() {
        assertEquals(8, LYRICS_VIDEO_VIVID_PALETTE.size)
        assertEquals(8, LYRICS_VIDEO_VIVID_PALETTE.distinct().size)
        assertEquals(0xFFFF3B5C, LYRICS_VIDEO_VIVID_PALETTE.first())
        assertEquals(0xFFFF4FD8, LYRICS_VIDEO_VIVID_PALETTE.last())
        // The player's rule: (lineSeed * 3 + wordIndex) % 8, lineSeed in
        // whole seconds of the line start.
        assertEquals(
            LYRICS_VIDEO_VIVID_PALETTE[(5 * 3 + 2) % 8],
            lyricsVideoWordColor(5_400, 2),
        )
        assertEquals(
            LYRICS_VIDEO_VIVID_PALETTE[0],
            lyricsVideoWordColor(0, 8),
        )
    }

    @Test
    fun `frame layout fills the height with no dead band`() {
        val layout = LyricsVideoFrameLayout
        assertEquals(1080, layout.WIDTH)
        assertEquals(1920, layout.HEIGHT)
        // Large cover, tall lyric viewport, bands spanning the frame.
        assertTrue(layout.coverFraction >= 0.27f)
        assertTrue(layout.viewportFraction >= 0.36f)
        assertTrue(layout.filledFraction >= 0.9f)
        // Bands stack in order without overlap or a gaping hole.
        assertTrue(layout.COVER_TOP + layout.COVER_SIZE <= layout.TITLE_TOP)
        assertTrue(layout.TITLE_TOP < layout.VIEWPORT_TOP)
        assertTrue(layout.VIEWPORT_BOTTOM < layout.PROGRESS_Y)
        assertTrue(layout.PROGRESS_Y < layout.FOOTER_BASELINE)
        assertTrue(layout.FOOTER_BASELINE < layout.HEIGHT)
        assertTrue(layout.VIEWPORT_TOP - layout.TITLE_TOP <= layout.HEIGHT * 0.16f)
    }

    @Test
    fun `render runs at twenty four frames per second`() {
        assertEquals(24, LyricsVideoFrameLayout.FPS)
    }
}
