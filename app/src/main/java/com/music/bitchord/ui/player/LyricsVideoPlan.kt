package com.music.bitchord.ui.player

/** Pure timing plan for a synced lyrics video: window, trim, active line. */
internal object LyricsVideoPlan {
    const val MAX_DURATION_MS = 30_000L
    const val LEAD_IN_MS = 350L
    const val TAIL_MS = 650L
    const val DEFAULT_LINE_MS = 3_500L

    data class TimedLine(
        val line: LyricsShareLine,
        val startMs: Long,
        val endMs: Long,
    )

    data class Plan(
        val windowStartMs: Long,
        val windowEndMs: Long,
        val lines: List<TimedLine>,
        val trimmed: Boolean,
        val timed: Boolean,
    ) {
        val durationMs: Long get() = windowEndMs - windowStartMs
    }

    fun plan(lines: List<LyricsShareLine>): Plan {
        val real = lines.filter { it.text.isNotBlank() }
        if (real.isEmpty()) return Plan(0, 0, emptyList(), false, false)
        val timed = real.all { it.startMs != null }
        if (!timed) {
            // Untimed lyrics: each line holds for its estimated sung length
            // (the same estimate the picker capped the selection with), so
            // the highlight advances in order; audio starts at 0 and the
            // sheet warns sync is approximate. The selection cap keeps the
            // total inside MAX_DURATION_MS; a single over-long line trims.
            var cursor = 0L
            var trimmedUntimed = false
            val spread = real.mapNotNull { line ->
                if (cursor >= MAX_DURATION_MS) {
                    trimmedUntimed = true
                    return@mapNotNull null
                }
                val end = minOf(cursor + lyricsLineEstimateMs(line.text), MAX_DURATION_MS)
                if (end - cursor < lyricsLineEstimateMs(line.text)) trimmedUntimed = true
                TimedLine(line, cursor, end).also { cursor = end }
            }
            return Plan(0, spread.last().endMs, spread, trimmedUntimed, false)
        }
        val sorted = real.sortedBy { it.startMs }
        val start = (sorted.first().startMs!! - LEAD_IN_MS).coerceAtLeast(0)
        var end = sorted.maxOf { it.endMs ?: (it.startMs!! + DEFAULT_LINE_MS) } + TAIL_MS
        var trimmed = false
        if (end - start > MAX_DURATION_MS) {
            end = start + MAX_DURATION_MS
            trimmed = true
        }
        val kept = sorted.mapNotNull { line ->
            val s = line.startMs!!
            if (s >= end) {
                trimmed = true
                return@mapNotNull null
            }
            val e = minOf(line.endMs ?: (s + DEFAULT_LINE_MS), end)
            TimedLine(line, s, maxOf(e, s + 1))
        }
        return Plan(start, end, kept, trimmed, true)
    }

    /** Index of the line being sung at [positionMs] (track time), or -1. */
    fun activeIndex(plan: Plan, positionMs: Long): Int {
        var active = -1
        plan.lines.forEachIndexed { i, line ->
            if (positionMs >= line.startMs) active = i
        }
        return active
    }

    /** 0..1 sung fraction of [line] at [positionMs], word-aware. */
    fun lineProgress(line: TimedLine, positionMs: Long): Float {
        val words = line.line.words
        if (words.isNotEmpty() && line.line.text.isNotEmpty()) {
            var sungChars = 0f
            var totalChars = 0
            for (word in words) {
                totalChars += word.text.length + 1
                sungChars += when {
                    positionMs >= word.endMs -> word.text.length + 1f
                    positionMs <= word.startMs -> 0f
                    else -> (word.text.length + 1f) *
                        (positionMs - word.startMs).toFloat() /
                        maxOf(1L, word.endMs - word.startMs)
                }
            }
            if (totalChars > 0) return (sungChars / totalChars).coerceIn(0f, 1f)
        }
        val span = maxOf(1L, line.endMs - line.startMs)
        return ((positionMs - line.startMs).toFloat() / span).coerceIn(0f, 1f)
    }
}

/**
 * Pure text layout for the video frame: wrapping that never truncates.
 *
 * Every word of a line is placed — a row break is the only thing added, and
 * a single word wider than the frame is split across rows by character
 * rather than ellipsised. The renderer supplies real paint measurements;
 * tests supply a fake measure and check no word is lost.
 */
internal object LyricsVideoLayout {
    /** One wrapped row: its text and where it starts in the trimmed line. */
    data class WrappedRow(val text: String, val startChar: Int)

    fun wrap(text: String, maxWidth: Float, measure: (String) -> Float): List<WrappedRow> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return listOf(WrappedRow("", 0))
        val rows = mutableListOf<WrappedRow>()
        var rowText = ""
        var rowStart = 0
        fun flush() {
            if (rowText.isNotEmpty()) rows += WrappedRow(rowText, rowStart)
            rowText = ""
        }
        for (match in Regex("\\S+").findAll(trimmed)) {
            var word = match.value
            var wordStart = match.range.first
            // A word wider than the frame on its own is split by character;
            // scripts without spaces take this path for the whole line.
            while (measure(word) > maxWidth && word.length > 1) {
                flush()
                var take = word.length - 1
                while (take > 1 && measure(word.substring(0, take)) > maxWidth) take--
                rows += WrappedRow(word.substring(0, take), wordStart)
                word = word.substring(take)
                wordStart += take
            }
            val candidate = if (rowText.isEmpty()) word else "$rowText $word"
            if (rowText.isNotEmpty() && measure(candidate) > maxWidth) {
                flush()
                rowText = word
                rowStart = wordStart
            } else {
                if (rowText.isEmpty()) rowStart = wordStart
                rowText = candidate
            }
        }
        flush()
        return rows.ifEmpty { listOf(WrappedRow(trimmed, 0)) }
    }

    /**
     * Active-line font size for the 1080-wide frame, from the longest line
     * and how many lines share the passage. The lyric viewport now owns
     * roughly two thirds of the frame height, so type runs poster-large;
     * long lines wrap to more rows at a smaller size instead of being cut,
     * and the count only tempers the size — the passage scrolls, so it
     * never forces truncation.
     */
    fun activeFontSize(longestLineChars: Int, lineCount: Int): Float {
        val byLength = when {
            longestLineChars <= 16 -> 124f
            longestLineChars <= 22 -> 114f
            longestLineChars <= 30 -> 102f
            longestLineChars <= 38 -> 92f
            longestLineChars <= 48 -> 82f
            longestLineChars <= 62 -> 72f
            else -> 64f
        }
        val byCount = when {
            lineCount <= 2 -> 124f
            lineCount <= 3 -> 116f
            lineCount <= 4 -> 106f
            lineCount <= 6 -> 96f
            lineCount <= 9 -> 88f
            else -> 80f
        }
        return minOf(byLength, byCount)
    }

    /**
     * Gap between lyric blocks. When the whole passage is shorter than the
     * viewport the spare height is shared between the blocks, so a few-line
     * selection is distributed from the top of the viewport to the bottom
     * instead of clustering in the middle with dead zones around it. The
     * gap is capped so two short lines do not drift absurdly far apart;
     * any height left over after the cap is centred by [scrollOffset].
     * [blocksHeight] is the sum of block heights without gaps.
     */
    fun distributedGap(
        blocksHeight: Float,
        viewportHeight: Float,
        blockCount: Int,
        baseGap: Float,
        maxGap: Float,
    ): Float {
        if (blockCount <= 1) return baseGap
        val filling = (viewportHeight - blocksHeight) / (blockCount - 1)
        return filling.coerceIn(baseGap, maxOf(baseGap, maxGap))
    }

    /**
     * Vertical offset of the passage (added to block tops) for a focus
     * centre. The sung line is centred while the passage scrolls, but the
     * offset is clamped so the first line starts at the viewport top and
     * the last ends at the viewport bottom — the lyrics always fill the
     * frame top-to-bottom, never leaving an empty band at either end.
     * A passage shorter than the viewport is centred as one group.
     */
    fun scrollOffset(
        focusCenter: Float,
        contentHeight: Float,
        viewportTop: Float,
        viewportBottom: Float,
    ): Float {
        val viewportHeight = viewportBottom - viewportTop
        if (contentHeight <= viewportHeight) {
            return viewportTop + (viewportHeight - contentHeight) / 2f
        }
        val centred = (viewportTop + viewportBottom) / 2f - focusCenter
        return centred.coerceIn(viewportBottom - contentHeight, viewportTop)
    }

    /** Seekbar time label: `0:07`, `1:23`. Negative input reads as zero. */
    fun seekTimeLabel(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1000L).toInt()
        val seconds = (totalSeconds % 60).toString().padStart(2, '0')
        return "${totalSeconds / 60}:$seconds"
    }
}

/**
 * The 1080x1920 frame's composition, as plain numbers both the renderer and
 * the tests can read. An elegant double border frames the whole picture
 * inside the edges; a compact horizontal header (cover left, title and
 * artist beside it) sits at the top; the lyric viewport owns the full
 * remaining height down to a thick gradient seekbar with time labels and
 * the brand at the bottom. Every band is spoken for and the gaps between
 * bands are small, so there is no dead zone for the lyrics to sink into.
 */
internal object LyricsVideoFrameLayout {
    const val WIDTH = 1080
    const val HEIGHT = 1920

    /** 24fps: lyric sweeps stay smooth, a fifth fewer frames than 30. */
    const val FPS = 24

    /** Outer hairline of the inner border frame, inset from every edge. */
    const val BORDER_INSET = 26f

    /** Inner hairline of the border frame, inside [BORDER_INSET]. */
    const val BORDER_INNER_INSET = 40f
    const val BORDER_RADIUS = 40f
    const val BORDER_INNER_RADIUS = 30f

    const val MARGIN_X = 88f
    const val HEADER_TOP = 72f
    const val COVER_SIZE = 252f
    const val HEADER_BOTTOM = HEADER_TOP + COVER_SIZE
    const val VIEWPORT_TOP = 372f
    const val VIEWPORT_BOTTOM = 1640f

    /** Thick rounded seekbar track; the fill and thumb ride on it. */
    const val SEEK_Y = 1684f
    const val SEEK_HEIGHT = 16f
    const val SEEK_THUMB_RADIUS = 17f
    const val SEEK_GLOW_RADIUS = 30f
    const val TIME_LABEL_BASELINE = 1760f
    const val FOOTER_BASELINE = 1844f

    val contentWidth: Float get() = WIDTH - MARGIN_X * 2
    val viewportHeight: Float get() = VIEWPORT_BOTTOM - VIEWPORT_TOP
    val viewportFraction: Float get() = viewportHeight / HEIGHT
    val headerFraction: Float get() = (HEADER_BOTTOM - HEADER_TOP) / HEIGHT

    /** Share of the height from the header's top to the brand baseline. */
    val filledFraction: Float get() = (FOOTER_BASELINE - HEADER_TOP) / HEIGHT

    val seekLeft: Float get() = MARGIN_X
    val seekRight: Float get() = WIDTH - MARGIN_X
    val seekWidth: Float get() = seekRight - seekLeft
    val seekCenterY: Float get() = SEEK_Y + SEEK_HEIGHT / 2f

    /** X of the seekbar thumb centre for a 0..1 playback fraction. */
    fun seekThumbCenterX(fraction: Float): Float =
        seekLeft + seekWidth * fraction.coerceIn(0f, 1f)

    /**
     * Width of the gradient fill. Any progress at all shows at least one
     * rounded cap's worth, so the fill never reads as a sliver.
     */
    fun seekFillWidth(fraction: Float): Float {
        val f = fraction.coerceIn(0f, 1f)
        return if (f <= 0f) 0f else maxOf(SEEK_HEIGHT, seekWidth * f)
    }
}
