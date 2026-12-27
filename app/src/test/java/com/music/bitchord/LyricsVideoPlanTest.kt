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
        // Compact horizontal header; the lyric viewport owns the full
        // remaining height, roughly two thirds of the frame.
        assertTrue(layout.headerFraction <= 0.15f)
        assertTrue(layout.viewportFraction >= 0.64f)
        assertTrue(layout.filledFraction >= 0.9f)
        // Bands stack in order: header, lyrics, seekbar, time, brand,
        // with only small breathing gaps between them.
        assertTrue(layout.HEADER_TOP + layout.COVER_SIZE == layout.HEADER_BOTTOM)
        assertTrue(layout.HEADER_BOTTOM < layout.VIEWPORT_TOP)
        assertTrue(layout.VIEWPORT_TOP - layout.HEADER_BOTTOM <= 64f)
        assertTrue(layout.VIEWPORT_BOTTOM < layout.SEEK_Y)
        assertTrue(layout.SEEK_Y - layout.VIEWPORT_BOTTOM <= 64f)
        assertTrue(layout.SEEK_Y + layout.SEEK_HEIGHT < layout.TIME_LABEL_BASELINE)
        assertTrue(layout.TIME_LABEL_BASELINE < layout.FOOTER_BASELINE)
        assertTrue(layout.FOOTER_BASELINE < layout.HEIGHT - layout.BORDER_INSET)
    }

    @Test
    fun `inner border frame sits inside the edges around all content`() {
        val layout = LyricsVideoFrameLayout
        // Outer hairline inside the frame edge, inner hairline inside it,
        // and every content band inside the inner hairline.
        assertTrue(layout.BORDER_INSET in 16f..40f)
        assertTrue(layout.BORDER_INNER_INSET > layout.BORDER_INSET)
        assertTrue(layout.BORDER_INNER_INSET < layout.MARGIN_X)
        assertTrue(layout.BORDER_INNER_INSET < layout.HEADER_TOP)
        assertTrue(layout.FOOTER_BASELINE < layout.HEIGHT - layout.BORDER_INNER_INSET)
        assertTrue(layout.seekLeft > layout.BORDER_INNER_INSET)
        assertTrue(layout.seekRight < layout.WIDTH - layout.BORDER_INNER_INSET)
        assertTrue(layout.BORDER_RADIUS > layout.BORDER_INNER_RADIUS)
    }

    @Test
    fun `seekbar geometry is thick rounded and clamped`() {
        val layout = LyricsVideoFrameLayout
        // Thicker than the old 8px plain bar, thumb larger than the track.
        assertTrue(layout.SEEK_HEIGHT >= 14f)
        assertTrue(layout.SEEK_THUMB_RADIUS * 2 > layout.SEEK_HEIGHT)
        assertTrue(layout.SEEK_GLOW_RADIUS > layout.SEEK_THUMB_RADIUS)
        // Thumb travels the full track and clamps outside 0..1.
        assertEquals(layout.seekLeft, layout.seekThumbCenterX(0f), 0.01f)
        assertEquals(layout.seekRight, layout.seekThumbCenterX(1f), 0.01f)
        assertEquals(layout.seekLeft, layout.seekThumbCenterX(-0.5f), 0.01f)
        assertEquals(layout.seekRight, layout.seekThumbCenterX(1.5f), 0.01f)
        assertTrue(layout.seekThumbCenterX(0.25f) < layout.seekThumbCenterX(0.75f))
        // Fill: nothing at zero, at least a rounded cap once playing,
        // the whole track at the end.
        assertEquals(0f, layout.seekFillWidth(0f), 0.01f)
        assertTrue(layout.seekFillWidth(0.001f) >= layout.SEEK_HEIGHT)
        assertEquals(layout.seekWidth, layout.seekFillWidth(1f), 0.01f)
        // Thumb and glow stay inside the border frame vertically.
        assertTrue(layout.seekCenterY - layout.SEEK_GLOW_RADIUS > layout.VIEWPORT_BOTTOM)
        assertTrue(
            layout.seekCenterY + layout.SEEK_GLOW_RADIUS <
                layout.HEIGHT - layout.BORDER_INNER_INSET,
        )
    }

    @Test
    fun `few lines distribute across the full viewport height`() {
        val viewport = LyricsVideoFrameLayout.viewportHeight
        // Four single-row blocks at poster size: the gap grows so the
        // passage spans viewport top to bottom exactly.
        val blockH = 106f * 1.2f
        val gap = LyricsVideoLayout.distributedGap(
            blocksHeight = blockH * 4,
            viewportHeight = viewport,
            blockCount = 4,
            baseGap = 106f * 0.52f,
            maxGap = 106f * 2.7f,
        )
        assertTrue(gap > 106f * 0.52f)
        assertEquals(viewport, blockH * 4 + gap * 3, 0.5f)
        // A passage already taller than the viewport keeps the base gap.
        assertEquals(
            50f,
            LyricsVideoLayout.distributedGap(2000f, viewport, 9, 50f, 300f),
            0.01f,
        )
        // Two short lines hit the cap instead of drifting absurdly apart.
        assertEquals(
            300f,
            LyricsVideoLayout.distributedGap(240f, viewport, 2, 50f, 300f),
            0.01f,
        )
        // One line has no gap to distribute.
        assertEquals(
            50f,
            LyricsVideoLayout.distributedGap(120f, viewport, 1, 50f, 300f),
            0.01f,
        )
    }

    @Test
    fun `scroll clamps so lyrics fill top to bottom with active centred`() {
        val layout = LyricsVideoFrameLayout
        val top = layout.VIEWPORT_TOP
        val bottom = layout.VIEWPORT_BOTTOM
        val centre = (top + bottom) / 2f
        val content = 2400f // taller than the viewport: it scrolls
        // First line: passage top flush with the viewport top, no dead
        // band above it.
        assertEquals(
            top,
            LyricsVideoLayout.scrollOffset(80f, content, top, bottom),
            0.01f,
        )
        // Middle line: sung line centred in the viewport.
        val midFocus = 1200f
        assertEquals(
            centre - midFocus,
            LyricsVideoLayout.scrollOffset(midFocus, content, top, bottom),
            0.01f,
        )
        // Last line: passage bottom flush with the viewport bottom.
        assertEquals(
            bottom - content,
            LyricsVideoLayout.scrollOffset(content - 80f, content, top, bottom),
            0.01f,
        )
        // Short passage is centred as one group inside the viewport.
        val short = 600f
        val offset = LyricsVideoLayout.scrollOffset(300f, short, top, bottom)
        assertEquals(top + (layout.viewportHeight - short) / 2f, offset, 0.01f)
    }

    @Test
    fun `seek time labels read as minutes and seconds`() {
        assertEquals("0:00", LyricsVideoLayout.seekTimeLabel(0))
        assertEquals("0:07", LyricsVideoLayout.seekTimeLabel(7_400))
        assertEquals("0:30", LyricsVideoLayout.seekTimeLabel(30_000))
        assertEquals("1:23", LyricsVideoLayout.seekTimeLabel(83_000))
        assertEquals("0:00", LyricsVideoLayout.seekTimeLabel(-5_000))
    }

    @Test
    fun `lyric type runs poster large in the tall viewport`() {
        // Typical selections now sing far larger than the old 68-88px cap.
        assertTrue(LyricsVideoLayout.activeFontSize(24, 4) >= 100f)
        assertTrue(LyricsVideoLayout.activeFontSize(30, 6) >= 92f)
        assertTrue(LyricsVideoLayout.activeFontSize(40, 9) >= 80f)
    }

    @Test
    fun `render runs at twenty four frames per second`() {
        assertEquals(24, LyricsVideoFrameLayout.FPS)
    }
}
