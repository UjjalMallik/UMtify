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

        /**
         * The declared category wins when it fits the declared
         * actions: Qobuz declares `playback` and must not be filed
         * under Tools merely for also providing downloads. Only an
         * absent or non-fitting declaration falls back to deriving
         * from actions, where a download-only extension is a tool
         * and a playback-events-only one is stats (scrobbling);
         * events with control/audio is playback. STATS matching
         * `playback.events` is meaningful now that events are wired.
         */
        fun of(declared: String?, actions: Set<Action>): Category {
            declared?.let(::of)?.takeIf { it.fits(actions) }?.let { return it }
            return when {
                Action.LYRICS_PROVIDE in actions ||
                    Action.LYRICS_ROMANIZE in actions -> LYRICS
                Action.HOME_SECTIONS in actions ||
                    Action.SEARCH_PROVIDE in actions -> DISCOVERY
                Action.AUDIO_SOURCE in actions ||
                    Action.PLAYBACK_CONTROL in actions ||
                    Action.PLAYER_BUTTONS in actions -> PLAYBACK
                Action.PLAYBACK_EVENTS in actions -> STATS
                Action.MENU_ITEMS in actions ||
                    Action.TRACKINFO_PROVIDE in actions ||
                    Action.WEBVIEW_PAGE in actions ||
                    Action.UI_STYLE in actions -> LOOK
                Action.DOWNLOAD_SOURCE in actions -> TOOLS
                else -> OTHER
            }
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

/** The one button of a store row. */
enum class StoreAction { INSTALL, UPDATE, INSTALLED, INCOMPATIBLE }

/** What the store shows, without Android: a row's button, the update count, the search. */
object Store {
    /**
     * The button for [entry] when [installedVersionCode] is on the phone (null: not installed),
     * in a UMtify named [appVersion]. A version this app cannot run is [StoreAction.INCOMPATIBLE]
     * (as an update too); what is installed and not older stays [StoreAction.INSTALLED].
     */
    fun action(entry: Catalog.Entry, installedVersionCode: Int?, appVersion: String): StoreAction = when {
        installedVersionCode != null && entry.versionCode <= installedVersionCode -> StoreAction.INSTALLED
        !entry.compatible(appVersion) -> StoreAction.INCOMPATIBLE
        installedVersionCode != null -> StoreAction.UPDATE
        else -> StoreAction.INSTALL
    }

    /** The newest entry of each extension across [catalogs] (the first repository wins a tie). */
    fun newest(catalogs: List<Pair<String, Catalog>>): Map<String, Pair<String, Catalog.Entry>> {
        val out = LinkedHashMap<String, Pair<String, Catalog.Entry>>()
        catalogs.forEach { (url, c) -> c.extensions.forEach { e -> if ((out[e.id]?.second?.versionCode ?: Int.MIN_VALUE) < e.versionCode) out[e.id] = url to e } }
        return out
    }

    /** The installed extensions (id → versionCode) a repository has a version of that this app can install. */
    fun updates(catalogs: List<Pair<String, Catalog>>, installed: Map<String, Int>, appVersion: String): Set<String> =
        newest(catalogs).filter { (id, p) -> installed[id]?.let { action(p.second, it, appVersion) == StoreAction.UPDATE } == true }.keys

    /**
     * Actions for the P1 badge: the entry's own plus every same-id twin's
     * (discovered, curated, installed). A repository index entry that omits
     * or misspells `actions` must not hide a twin's unported actions.
     */
    fun mergedActions(entry: Catalog.Entry, twins: List<Set<Action>>): Set<Action> =
        mergedActions(entry.preview().actionSet(), twins)

    /** Same twin merge for curated rows, whose actions come from the catalog. */
    fun mergedActions(actions: Set<Action>, twins: List<Set<Action>>): Set<Action> =
        actions + twins.flatten()

    /** True when neither the entry nor any twin declares usable actions. */
    fun actionsUnknown(entry: Catalog.Entry, twins: List<Set<Action>>): Boolean =
        mergedActions(entry, twins).isEmpty()

    /** Whether [entry] is in [category] (null: any) and every word of [query] is in its name, author, description, id or tags. */
    fun matches(entry: Catalog.Entry, query: String, category: Category?): Boolean {
        if (category != null && category != entry.category()) return false
        val hay = listOf(entry.name, entry.author, entry.description, entry.id, entry.tags.joinToString(" ")).joinToString(" ").lowercase()
        return query.lowercase().split(' ').filter { it.isNotBlank() }.all { it in hay }
    }
}
