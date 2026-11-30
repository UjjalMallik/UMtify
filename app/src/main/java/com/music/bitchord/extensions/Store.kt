/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Store.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

enum class Category(val key: String) {
    LYRICS("lyrics"),
    PLAYBACK("playback"),
    DISCOVERY("discovery"),
    STATS("stats"),
    LOOK("look"),
    SOCIAL("social"),
    TOOLS("tools"),
    OTHER("other");

    val needs: Set<Action>
        get() = when (this) {
            LYRICS -> setOf(Action.LYRICS_PROVIDE, Action.LYRICS_ROMANIZE, Action.TRACKINFO_PROVIDE)
            PLAYBACK -> setOf(Action.PLAYBACK_CONTROL, Action.PLAYBACK_EVENTS, Action.AUDIO_SOURCE, Action.PLAYER_BUTTONS)
            DISCOVERY -> setOf(Action.HOME_SECTIONS, Action.SEARCH_PROVIDE)
            STATS -> setOf(Action.PLAYBACK_EVENTS)
            LOOK -> Action.BLOCKS + Action.WEBVIEW_PAGE + Action.UI_STYLE
            SOCIAL -> setOf(Action.NETWORK)
            TOOLS, OTHER -> emptySet()
        }

    fun fits(actions: Set<Action>): Boolean = needs.isEmpty() || needs.any { it in actions }

    companion object {
        private val OLD = mapOf("audio-source" to PLAYBACK, "player" to PLAYBACK, "spotify" to OTHER, "downloads" to TOOLS)

        fun of(key: String): Category? = entries.firstOrNull { it.key == key } ?: OLD[key]

        fun of(declared: String?, actions: Set<Action>): Category = when {
            Action.DOWNLOAD_SOURCE in actions -> TOOLS
            else -> declared?.let(::of)?.takeIf { it.fits(actions) } ?: OTHER
        }
    }
}

object AppVersion {
    private val FORMAT = Regex("^v?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:-([0-9A-Za-z.-]+))?$")

    data class Parsed(val core: List<Int>, val pre: List<String>)

    fun parse(s: String): Parsed? {
        val m = FORMAT.matchEntire(s.trim()) ?: return null
        val core = (1..3).map { m.groupValues[it].ifEmpty { "0" }.toIntOrNull() ?: return null }
        val pre = m.groupValues[4].takeIf { it.isNotEmpty() }?.split('.').orEmpty()
        return Parsed(core, pre)
    }

    fun compare(a: String, b: String): Int {
        val x = parse(a) ?: return if (parse(b) == null) 0 else -1
        val y = parse(b) ?: return 1
        for (i in 0..2) x.core[i].compareTo(y.core[i]).let { if (it != 0) return it }
        if (x.pre.isEmpty() || y.pre.isEmpty()) return y.pre.size.coerceAtMost(1) - x.pre.size.coerceAtMost(1)
        for (i in 0 until minOf(x.pre.size, y.pre.size)) {
            val p = x.pre[i]
            val q = y.pre[i]
            val pn = p.toIntOrNull()
            val qn = q.toIntOrNull()
            val c = when {
                pn != null && qn != null -> pn.compareTo(qn)
                pn != null -> -1
                qn != null -> 1
                else -> p.compareTo(q)
            }
            if (c != 0) return c
        }
        return x.pre.size.compareTo(y.pre.size)
    }

    const val MYSPOTI_LAST = "2.4.0"

    fun atLeast(app: String, min: String?): Boolean {
        if (min.isNullOrBlank() || parse(app) == null) return true
        val m = parse(min) ?: return compare(app, min) >= 0
        val orpheon = parse(app)!!.core[0] < 2
        if (orpheon && m.core[0] >= 2) return compare(MYSPOTI_LAST, min) >= 0
        return compare(app, min) >= 0
    }
}
