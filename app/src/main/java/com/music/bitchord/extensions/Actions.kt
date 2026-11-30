/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Actions.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import kotlinx.serialization.Serializable

/**
 * How much an action can cost the user. A critical one is shown in the warning colour, the user
 * ticks "I accept the risk" before it is granted, and the app frames it at run time.
 */
enum class Level { NORMAL, CRITICAL }

/**
 * Where an action acts in the app.
 */
enum class Area(val key: String) {
    PLAYBACK("playback"),
    LYRICS("lyrics"),
    AUDIO("audio"),
    HOME("home"),
    MENUS("menus"),
    OTHER("other");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }
    }
}

/**
 * What an extension can do, as the user sees it: a closed catalogue defined by the app.
 */
enum class Action(
    val key: String,
    val level: Level,
    val area: Area?,
    val icon: String,
    val label: String,
    val api: String,
    val takeover: Boolean = false,
) {
    PLAYBACK_CONTROL(
        "playback.control", Level.NORMAL, Area.PLAYBACK, "PlayCircle", "Control playback",
        "myspoti.player.play/pause/next/previous/seek",
    ),
    PLAYBACK_EVENTS(
        "playback.events", Level.NORMAL, Area.PLAYBACK, "GraphicEq", "Know what you play",
        "myspoti.player.current(); myspoti.on('track' | 'playback')",
    ),
    LYRICS_PROVIDE(
        "lyrics.provide", Level.NORMAL, Area.LYRICS, "Lyrics", "Provide lyrics",
        "myspoti.provide('lyrics', fn(track) → lyrics)", takeover = true,
    ),
    LYRICS_ROMANIZE(
        "lyrics.romanize", Level.NORMAL, Area.LYRICS, "Abc", "Romanize lyrics",
        "myspoti.provide('lyrics-romanize', fn({ track, language, lines }) → { lines: [{ index, romanization }] })", takeover = true,
    ),
    TRACKINFO_PROVIDE(
        "trackinfo.provide", Level.NORMAL, Area.LYRICS, "Info", "Add song details",
        "myspoti.provide('trackinfo', fn(track) → blocks)", takeover = true,
    ),
    AUDIO_SOURCE(
        "audio.source", Level.CRITICAL, Area.AUDIO, "Headphones", "Play audio from elsewhere",
        "myspoti.provide('audio-source', fn(track) → { url })", takeover = true,
    ),
    DOWNLOAD_SOURCE(
        "download.source", Level.CRITICAL, Area.AUDIO, "Download", "Provide downloads",
        "myspoti.provide('download-source', fn(query) → files)", takeover = true,
    ),
    HOME_SECTIONS(
        "home.sections", Level.NORMAL, Area.HOME, "Dashboard", "Add home sections",
        "myspoti.provide('home', fn() → sections of blocks)", takeover = true,
    ),
    SEARCH_PROVIDE(
        "search.provide", Level.NORMAL, Area.HOME, "ManageSearch", "Add search results",
        "myspoti.provide('search', fn({ query }) → blocks)", takeover = true,
    ),
    MENU_ITEMS(
        "menu.items", Level.NORMAL, Area.MENUS, "MoreHoriz", "Add menu entries",
        "myspoti.provide('menu', fn({ kind, uri, title }) → menu blocks)", takeover = true,
    ),
    PLAYER_BUTTONS(
        "player.buttons", Level.NORMAL, Area.MENUS, "SmartButton", "Add player buttons",
        "myspoti.provide('player', fn(track) → button blocks)", takeover = true,
    ),
    SETTINGS_PAGE(
        "settings.page", Level.NORMAL, null, "Tune", "Its own settings",
        "manifest \"settings\"; myspoti.settings.get(key)", takeover = true,
    ),
    NOTIFY(
        "notify", Level.NORMAL, null, "Notifications", "Show short messages",
        "myspoti.notify(text)",
    ),
    NETWORK(
        "network", Level.NORMAL, null, "Public", "Use the internet",
        "myspoti.http to the hosts listed (\"*\": any host, critical)",
    ),
    WEBVIEW_PAGE(
        "webview.page", Level.CRITICAL, Area.OTHER, "Web", "Its own web page",
        "myspoti.provide('page', fn() → { title, html })", takeover = true,
    ),
    WEBVIEW_AUTH(
        "webview.auth", Level.CRITICAL, Area.OTHER, "Key", "Sign in on a website",
        "myspoti.auth.open({ url, callback }) → myspoti.on('auth')",
    ),
    STORAGE(
        "storage", Level.NORMAL, null, "Save", "Keep its own data",
        "myspoti.storage get/set/remove (512 KB)",
    ),
    UI_STYLE(
        "ui.style", Level.NORMAL, Area.OTHER, "Palette", "Change the look",
        "manifest \"ui\"", takeover = true,
    ),
    ATTEST(
        "attest", Level.NORMAL, null, "Fingerprint", "Prove app identity",
        "myspoti.attest enroll/publicKey/sign/reset",
    );

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }

        const val NETWORK_ANY = "network.any"

        val BLOCKS: Set<Action> = setOf(TRACKINFO_PROVIDE, HOME_SECTIONS, SEARCH_PROVIDE, MENU_ITEMS, PLAYER_BUTTONS)

        const val WHY_MAX = 80

        val LEGACY: Map<String, List<Action>> = mapOf(
            "lyrics" to listOf(LYRICS_PROVIDE),
            "audio-source" to listOf(AUDIO_SOURCE),
            "download-source" to listOf(DOWNLOAD_SOURCE),
            "network" to listOf(NETWORK),
            "notify" to listOf(NOTIFY),
            "player.read" to listOf(PLAYBACK_EVENTS),
            "player.control" to listOf(PLAYBACK_CONTROL),
        )

        fun migrateGranted(granted: Set<String>): Set<String> {
            if (granted.none { it in LEGACY }) return granted
            return buildSet {
                granted.forEach { k -> LEGACY[k]?.forEach { add(it.key) } ?: add(k) }
                add(STORAGE.key)
                add(SETTINGS_PAGE.key)
            }
        }
    }
}

@Serializable
data class ActionRequest(
    val name: String,
    val why: String = "",
    val hosts: List<String> = emptyList(),
)

enum class ProtectedSurface(val key: String) {
    SUPPORT("support"),
    UPDATE("update"),
    INSTALL("install"),
    CONFIRM("confirm"),
    REPORT("report"),
    ABOUT("about"),
}

enum class Surface(val key: String, val action: Action) {
    HOME("home", Action.HOME_SECTIONS),
    SEARCH("search", Action.SEARCH_PROVIDE),
    TRACK_MENU("menu.track", Action.MENU_ITEMS),
    ALBUM_MENU("menu.album", Action.MENU_ITEMS),
    PLAYLIST_MENU("menu.playlist", Action.MENU_ITEMS),
    ARTIST_MENU("menu.artist", Action.MENU_ITEMS),
    PLAYER("player", Action.PLAYER_BUTTONS),
    TRACK_INFO("trackinfo", Action.TRACKINFO_PROVIDE),
    PAGE("page", Action.WEBVIEW_PAGE),
}

class SurfaceGuard {
    private val showing = java.util.concurrent.ConcurrentHashMap<ProtectedSurface, Int>()
    private val _state = kotlinx.coroutines.flow.MutableStateFlow<Set<ProtectedSurface>>(emptySet())
    val state: kotlinx.coroutines.flow.StateFlow<Set<ProtectedSurface>> get() = _state

    fun shown(s: ProtectedSurface) {
        showing.merge(s, 1) { a, b -> a + b }
        _state.value = showing.keys.toSet()
    }

    fun hidden(s: ProtectedSurface) {
        showing.computeIfPresent(s) { _, n -> if (n <= 1) null else n - 1 }
        _state.value = showing.keys.toSet()
    }

    val suspended: Boolean get() = showing.isNotEmpty()

    companion object {
        val app = SurfaceGuard()
    }
}
