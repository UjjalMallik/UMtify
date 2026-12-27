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
     * and how many lines share the passage. Long lines wrap to more rows at
     * a smaller size instead of being cut; the focus layout scrolls, so the
     * count only tempers the size, it never forces truncation.
     */
    fun activeFontSize(longestLineChars: Int, lineCount: Int): Float {
        val byLength = when {
            longestLineChars <= 18 -> 96f
            longestLineChars <= 26 -> 88f
            longestLineChars <= 34 -> 78f
            longestLineChars <= 44 -> 68f
            longestLineChars <= 58 -> 60f
            else -> 52f
        }
        val byCount = when {
            lineCount <= 3 -> 96f
            lineCount <= 5 -> 88f
            lineCount <= 7 -> 78f
            else -> 68f
        }
        return minOf(byLength, byCount)
    }
}

/**
 * The 1080x1920 frame's composition, as plain numbers both the renderer and
 * the tests can read. The cover is large and near the top, title and artist
 * sit under it, the passage is centred in the tall viewport below, and the
 * progress track and brand close the frame — every band is spoken for, so
 * there is no dead half for the lyrics to sink into. Fractions are of the
 * frame height; the bands together fill it.
 */
internal object LyricsVideoFrameLayout {
    const val WIDTH = 1080
    const val HEIGHT = 1920

    /** 24fps: lyric sweeps stay smooth, a fifth fewer frames than 30. */
    const val FPS = 24

    const val MARGIN_X = 80f
    const val COVER_TOP = 64f
    const val COVER_SIZE = 536f
    const val TITLE_TOP = 632f
    const val VIEWPORT_TOP = 916f
    const val VIEWPORT_BOTTOM = 1652f
    const val PROGRESS_Y = 1704f
    const val FOOTER_BASELINE = 1808f

    val coverFraction: Float get() = COVER_SIZE / HEIGHT
    val viewportFraction: Float get() = (VIEWPORT_BOTTOM - VIEWPORT_TOP) / HEIGHT

    /** Share of the height from the cover's top to the brand baseline. */
    val filledFraction: Float get() = (FOOTER_BASELINE - COVER_TOP) / HEIGHT
}
