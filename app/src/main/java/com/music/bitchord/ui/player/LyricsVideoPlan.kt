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
        val real = lines.filter { !it.isGap && it.text.isNotBlank() }
        if (real.isEmpty()) return Plan(0, 0, emptyList(), false, false)
        val timed = real.all { it.startMs != null }
        if (!timed) {
            // Untimed lyrics: spread lines evenly inside the cap so the
            // video still highlights in order; audio starts at 0 and the
            // sheet warns sync is approximate.
            val each = minOf(DEFAULT_LINE_MS, MAX_DURATION_MS / real.size)
            val spread = real.mapIndexed { i, line ->
                TimedLine(line, i * each, (i + 1) * each)
            }
            return Plan(0, spread.last().endMs, spread, false, false)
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
