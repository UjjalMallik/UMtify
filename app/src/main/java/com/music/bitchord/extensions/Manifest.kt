/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Manifest.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

const val API_VERSION = 1

internal val ExtJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

@Serializable
data class Manifest(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int = 1,
    val apiVersion: Int = API_VERSION,
    val author: String,
    val description: String = "",
    val homepage: String? = null,
    val main: String = "main.js",
    val actions: List<ActionRequest> = emptyList(),
    val media: Media? = null,
    val provides: List<String> = emptyList(),
    val permissions: List<PermissionRequest> = emptyList(),
    val settings: List<Setting> = emptyList(),
    val icon: String? = null,
    val category: String? = null,
    val tags: List<String> = emptyList(),
    val minAppVersion: String? = null,
    val changelog: String = "",
    val welcome: Welcome? = null,
    val replaces: List<String> = emptyList(),
    val conflictsWith: List<String> = emptyList(),
    val ui: UiStyle? = null,
    val translations: Map<String, Translation> = emptyMap(),
    @Transient private val written: Manifest? = null,
    @Transient val shownIn: String? = null,
) {
    val isLegacy: Boolean get() = actions.isEmpty() && (provides.isNotEmpty() || permissions.isNotEmpty())

    fun declared(): List<ActionRequest> {
        if (!isLegacy) return actions
        val out = LinkedHashMap<String, ActionRequest>()
        fun put(a: Action, why: String, hosts: List<String> = emptyList()) {
            val before = out[a.key]
            out[a.key] = ActionRequest(a.key, (before?.why?.ifBlank { null } ?: why).take(Action.WHY_MAX), (before?.hosts.orEmpty() + hosts).distinct())
        }
        provides.forEach { h -> Action.LEGACY[h]?.forEach { put(it, why(h)) } }
        permissions.forEach { p -> Action.LEGACY[p.name]?.takeIf { Hook.ofLegacy(p.name) == null }?.forEach { put(it, p.why, if (it == Action.NETWORK) p.hosts else emptyList()) } }
        if (settings.isNotEmpty()) put(Action.SETTINGS_PAGE, "")
        put(Action.STORAGE, "")
        return out.values.toList()
    }

    fun actionSet(): Set<Action> = declared().mapNotNull { Action.of(it.name) }.toSet()

    fun declares(a: Action): Boolean = declared().any { it.name == a.key }

    /**
     * Audio-only policy (2026-12-26): UMtify keeps only extensions
     * that stream or download songs. Hybrid audio extensions stay
     * (Qobuz also provides lyrics); anything without an audio or
     * download source is removed and cannot be installed.
     */
    fun isAudioExtension(): Boolean =
        declares(Action.AUDIO_SOURCE) || declares(Action.DOWNLOAD_SOURCE)

    /**
     * Whether this extension's path needs a website
     * verification/sign-in page: it declares `webview.auth`
     * AND a pressable verify/sign-in button setting (Echo
     * FLAC Bridge). Merely declaring `webview.auth` is not
     * enough: Lossless FLAC declares it for an optional
     * Tidal login in its own unported page, has no pressable
     * button, and works login-free. A verify button without
     * the auth action cannot open a page either.
     *
     * This is a factual shape test for the verify UI, not an
     * install refusal: the 2026-12-26 login-free-only rule
     * was reversed 2027-01-01 (user decision) — verification
     * is allowed where it works, with a re-verify path when
     * it expires. Only [REMOVED_EXTENSION_IDS] stay refused.
     */
    fun requiresWebsiteSignIn(): Boolean =
        declares(Action.WEBVIEW_AUTH) && verifyButtonSetting() != null

    /** A package removed from UMtify; refused whatever it declares. */
    fun isRemovedExtension(): Boolean =
        id in REMOVED_EXTENSION_IDS ||
            name.trim().lowercase() in REMOVED_EXTENSION_NAMES

    /**
     * Audio extension UMtify may install and keep: it streams
     * or downloads songs and is not a removed package.
     * Verification-needing extensions are allowed (see
     * [requiresWebsiteSignIn]); non-audio extensions are not.
     */
    fun isInstallableAudioExtension(): Boolean =
        isAudioExtension() && !isRemovedExtension()

    /**
     * Legacy name kept for callers written under the
     * login-free-only rule; since the 2027-01-01 reversal it
     * means exactly [isInstallableAudioExtension] — a
     * verify-button extension passes, a removed id does not.
     */
    fun isLoginFreeAudioExtension(): Boolean = isInstallableAudioExtension()

    /** The declared verify / sign-in button setting, if any. */
    fun verifyButtonSetting(): Setting? =
        settings
            .mapNotNull { setting ->
                verifyButtonScore(setting)?.let { score -> score to setting }
            }
            .minByOrNull { it.first }
            ?.second

    fun mediaHosts(): List<String>? = media?.hosts

    fun hosts(): List<String> = declared().firstOrNull { it.name == Action.NETWORK.key }?.hosts.orEmpty()

    fun asks(): List<Ask> = declared().mapNotNull { r ->
        val a = Action.of(r.name) ?: return@mapNotNull null
        if (a == Action.NETWORK && r.hosts.any { it == "*" }) Ask(Action.NETWORK_ANY, Level.CRITICAL, r.why, r.hosts, a)
        else Ask(a.key, a.level, r.why, r.hosts + (if (a == Action.AUDIO_SOURCE || a == Action.DOWNLOAD_SOURCE) media?.hosts.orEmpty() else emptyList()), a)
    }

    fun localized(tag: String): Manifest {
        val base = written ?: this
        val t = base.translationFor(tag) ?: return if (written == null) this else base
        return base.copy(
            name = t.name?.takeIf { it.isNotBlank() } ?: base.name,
            description = t.description ?: base.description,
            changelog = t.changelog ?: base.changelog,
            welcome = t.welcome ?: base.welcome,
            settings = base.settings.map { s ->
                val st = t.settings[s.key] ?: return@map s
                s.copy(
                    label = st.label?.takeIf { it.isNotBlank() } ?: s.label,
                    description = st.description ?: s.description,
                    optionLabels = st.options.takeIf { it.size == s.options.size }.orEmpty(),
                )
            },
            written = base,
            shownIn = tag,
        )
    }

    fun whyShown(r: ActionRequest): String =
        shownIn?.let { (written ?: this).translationFor(it) }?.actions?.get(r.name)?.takeIf { it.isNotBlank() } ?: r.why

    private fun translationFor(tag: String): Translation? {
        if (translations.isEmpty() || tag.isBlank()) return null
        val byTag = translations.entries.associate { it.key.lowercase() to it.value }
        val wanted = tag.lowercase().replace('_', '-')
        val lang = wanted.substringBefore('-')
        return byTag[wanted] ?: byTag[lang] ?: byTag.entries.firstOrNull { it.key.substringBefore('-') == lang }?.value
    }

    fun asksShown(): List<Ask> {
        val byName = declared().associateBy { it.name }
        return asks().map { a -> byName[a.action?.key ?: a.key]?.let { a.copy(why = whyShown(it)) } ?: a }
    }

    fun isCritical(): Boolean = asks().any { it.level == Level.CRITICAL }

    private fun why(key: String) = permissions.firstOrNull { it.name == key }?.why.orEmpty()

    fun problems(): List<String> = buildList {
        if (!ID.matches(id)) add("id \"$id\": lower case, reverse-domain, at least two parts (io.github.you.name)")
        if (name.isBlank() || name.length > 40) add("name: 1 to 40 characters")
        if (version.isBlank() || version.length > 20) add("version: 1 to 20 characters")
        if (versionCode < 1) add("versionCode: 1 or more")
        if (apiVersion < 1 || apiVersion > API_VERSION) add("apiVersion $apiVersion: supported API is $API_VERSION")
        if (author.isBlank() || author.length > 60) add("author: 1 to 60 characters")
        if (description.length > 500) add("description: 500 characters at most")
        if (!main.endsWith(".js") || main.contains("/") || main.contains("\\")) add("main \"$main\": a .js file at the root of the package")
        if (actions.isNotEmpty() && (provides.isNotEmpty() || permissions.isNotEmpty()))
            add("actions: list everything there; provides and permissions are the old format and cannot be mixed with it")
        if (isLegacy) legacyProblems() else actionProblems()
        settings.forEach { s ->
            if (!KEY.matches(s.key)) add("setting \"${s.key}\": letters, digits and _ only")
            if (s.type !in Setting.TYPES) add("setting \"${s.key}\": type ${s.type} unknown (${Setting.TYPES.joinToString()})")
            if (s.type == "choice" && s.options.isEmpty()) add("setting \"${s.key}\": a choice needs options")
            if (s.type == "button" && s.default != null) add("setting \"${s.key}\": a button has no default")
            if (s.label.isBlank()) add("setting \"${s.key}\": a label")
        }
        if (settings.size != settings.map { it.key }.toSet().size) add("settings: a key listed twice")
        icon?.let { if (!it.endsWith(".png") || it.contains("/") || it.contains("\\") || it == main) add("icon \"$it\": a .png file at the root of the package") }
        if (tags.size > 8) add("tags: 8 at most")
        tags.filterNot { TAG.matches(it) }.forEach { add("tag \"$it\": 1 to 24 characters, lower case letters, digits, spaces and -") }
        minAppVersion?.let { if (AppVersion.parse(it) == null) add("minAppVersion \"$it\": a version like 2.0.2 or 2.0.2-beta.4") }
        if (changelog.length > 2000) add("changelog: 2000 characters at most")
        welcome?.let { w ->
            if (w.message.isBlank() && w.steps.isEmpty()) add("welcome: a message or steps")
            if (w.message.length > 600) add("welcome.message: 600 characters at most")
            if (w.steps.size > 5) add("welcome.steps: 5 at most")
            if (w.steps.any { it.isBlank() || it.length > 160 }) add("welcome.steps: each 1 to 160 characters")
        }
        for ((field, ids) in listOf("replaces" to replaces, "conflictsWith" to conflictsWith)) {
            if (ids.size > 10) add("$field: 10 ids at most")
            ids.filterNot { ID.matches(it) }.forEach { add("$field \"$it\": an extension id (io.github.you.name)") }
            if (id in ids) add("$field: not its own id")
        }
        if (translations.size > 80) add("translations: 80 languages at most")
        val actionNames = declared().map { it.name }.toSet()
        translations.forEach { (tag, t) ->
            val at = "translations \"$tag\""
            if (!LANG.matches(tag)) add("$at: a language tag like fr or pt-BR")
            t.name?.let { if (it.length > 40) add("$at.name: 40 characters at most") }
            t.description?.let { if (it.length > 500) add("$at.description: 500 characters at most") }
            t.changelog?.let { if (it.length > 2000) add("$at.changelog: 2000 characters at most") }
            t.welcome?.let { w ->
                if (w.message.length > 600) add("$at.welcome.message: 600 characters at most")
                if (w.steps.size > 5 || w.steps.any { it.isBlank() || it.length > 160 }) add("$at.welcome.steps: 5 at most, each 1 to 160 characters")
            }
            t.actions.forEach { (name, why) ->
                if (name !in actionNames) add("$at.actions \"$name\": not an action of this manifest")
                if (why.length > Action.WHY_MAX) add("$at.actions \"$name\": ${Action.WHY_MAX} characters at most")
            }
            t.settings.forEach { (key, st) ->
                val s = settings.firstOrNull { it.key == key }
                if (s == null) add("$at.settings \"$key\": not a setting of this manifest")
                else if (st.options.isNotEmpty() && st.options.size != s.options.size) add("$at.settings \"$key\".options: one label per option (${s.options.size})")
            }
        }
    }

    private fun MutableList<String>.actionProblems() {
        if (actions.isEmpty()) add("actions: at least one (known: ${Action.entries.joinToString { it.key }})")
        actions.forEach { r ->
            val a = Action.of(r.name)
            when {
                a == null -> add("action \"${r.name}\": unknown (known: ${Action.entries.joinToString { it.key }})")
                r.why.isBlank() -> add("action \"${r.name}\": say why the extension needs it in \"why\" (1 to ${Action.WHY_MAX} characters)")
                r.why.length > Action.WHY_MAX -> add("action \"${r.name}\": \"why\" is ${r.why.length} characters, ${Action.WHY_MAX} at most")
            }
            if (a == Action.NETWORK) {
                if (r.hosts.isEmpty()) add("network: list the hosts it calls (\"api.example.com\", \"*.example.com\", or \"*\" for any)")
                r.hosts.filterNot { HOST.matches(it) }.forEach { add("network host \"$it\": a host name, *.domain, or *") }
                r.hosts.filter { it != "*" && SpotifyHosts.isSpotify(it.removePrefix("*.")) }.forEach { add("network host \"$it\": Spotify's servers are not open to extensions") }
            } else if (a != null && r.hosts.isNotEmpty()) add("action \"${r.name}\": only network takes hosts")
        }
        media?.let { m ->
            if (m.hosts.size > 20) add("media: 20 hosts at most")
            m.hosts.filter { it == "*" || !HOST.matches(it) }.forEach { add("media host \"$it\": a host name or *.domain (not *)") }
            m.hosts.filter { SpotifyHosts.isSpotify(it.removePrefix("*.")) }.forEach { add("media host \"$it\": Spotify's servers are not open to extensions") }
        }
        if (actions.size != actions.map { it.name }.toSet().size) add("actions: an action listed twice")
        if (settings.isNotEmpty() && actions.none { it.name == Action.SETTINGS_PAGE.key }) add("settings: add the settings.page action to have a settings page")
        if (actions.any { it.name == Action.UI_STYLE.key }) {
            if (ui == null) add("ui.style: describe the look in \"ui\"")
            else addAll(ui.problems())
        }
    }

    private fun MutableList<String>.legacyProblems() {
        if (provides.isEmpty() && permissions.none { it.name == "player.read" }) add("provides: at least one of ${Hook.LEGACY_KEYS.joinToString()}")
        provides.filter { Hook.ofLegacy(it) == null }.forEach { add("provides \"$it\": unknown (known: ${Hook.LEGACY_KEYS.joinToString()})") }
        if (provides.size != provides.toSet().size) add("provides: listed twice")
        permissions.forEach { p ->
            val known = p.name in Action.LEGACY
            val hook = Hook.ofLegacy(p.name)
            when {
                !known -> add("permission \"${p.name}\": unknown")
                hook != null && hook.key !in provides -> add("permission \"${p.name}\": a justification for a hook the extension does not provide")
                p.name == "network" && p.hosts.isEmpty() -> add("network: list the hosts it calls")
                p.name == "network" -> p.hosts.filterNot { HOST.matches(it) }.forEach { add("network host \"$it\": a host name, *.domain, or *") }
            }
        }
        if (permissions.size != permissions.map { it.name }.toSet().size) add("permissions: a name listed twice")
        asks().filter { it.level == Level.CRITICAL && it.why.trim().length < 15 }
            .forEach { add("\"${it.key}\" is a critical action: say why the extension needs it in \"why\" (15 to 80 characters)") }
    }

    fun settingsIn(section: SettingSection): List<Setting> = settings.filter { it.sectionOf == section }
    fun qualitySetting(section: SettingSection): Setting? = settingsIn(section).firstOrNull { it.isQuality }
    fun category(): Category = Category.of(category, actionSet())

    companion object {
        private val ID = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")
        private val HOST = Regex("^(\\*|(\\*\\.)?[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+)$")
        private val KEY = Regex("^[A-Za-z0-9_]{1,40}$")
        private val TAG = Regex("^[a-z0-9][a-z0-9 -]{0,23}$")
        private val LANG = Regex("^[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8}){0,2}$")

        /**
         * Packages removed from UMtify and refused on every
         * surface; installed copies are purged by the
         * migration in ExtensionManager. The old FLAC Bridge
         * Multi (2026-12-26). Echo FLAC Bridge and Solid
         * Source (2027-01-01 device audit): Echo's verified
         * gateway session expired within a day and every
         * lane errored on four tracks (Deezer 428, Tidal
         * 401, Qobuz no match, Amazon no path) while the
         * bundled Qobuz lane delivered; Solid Source only
         * ever answered none for mainstream tracks (CC/PD
         * catalogue, duplicating the built-in Internet
         * Archive source).
         */
        val REMOVED_EXTENSION_IDS: Set<String> = setOf(
            "community.spotiflacbridge",
            "io.gitlab.solidsnakeater.echoflacbridge",
            "io.gitlab.solidsnakeater.solidsource",
        )

        /**
         * Removed by display name where the package id was
         * never bundled or catalogued: Ima-flow returned
         * lossy-only on every audited track, duplicating
         * the JioSaavn rows already supplied by built-in
         * and bundled sources (2027-01-01 device audit).
         */
        val REMOVED_EXTENSION_NAMES: Set<String> = setOf(
            "ima-flow",
        )

        private val EXCLUDED_BUTTON_TOKENS = listOf(
            "forget", "clear", "logout", "signout", "sign_out", "remove",
            "delete", "reset", "show", "sync", "cache",
        )

        private fun verifyButtonScore(setting: Setting): Int? {
            if (setting.type != "button") return null
            val key = setting.key.lowercase()
            if (EXCLUDED_BUTTON_TOKENS.any { it in key }) return null
            return when {
                key == "force_verify" -> 0
                key == "verify" -> 1
                key == "sign_in" || key == "signin" ||
                    key == "login" || key == "log_in" -> 2
                key == "verify_all" -> 3
                key.startsWith("verify_") || key.endsWith("_verify") -> 4
                "verify" in key -> 5
                "sign_in" in key || "signin" in key ||
                    "login" in key || "log_in" in key -> 6
                "auth" in key -> 7
                else -> {
                    val label = setting.label.lowercase()
                    if ("verify" in label || "sign in" in label ||
                        "log in" in label
                    ) {
                        8
                    } else {
                        null
                    }
                }
            }
        }

        fun parse(text: String): Manifest = ExtJson.decodeFromString(serializer(), text)
    }
}

@Serializable
data class Translation(
    val name: String? = null,
    val description: String? = null,
    val changelog: String? = null,
    val welcome: Welcome? = null,
    val actions: Map<String, String> = emptyMap(),
    val settings: Map<String, SettingText> = emptyMap(),
)

@Serializable
data class SettingText(val label: String? = null, val description: String? = null, val options: List<String> = emptyList())

@Serializable
data class Welcome(val message: String = "", val steps: List<String> = emptyList())

@Serializable
data class Media(val hosts: List<String> = emptyList())

@Serializable
data class PermissionRequest(
    val name: String,
    val hosts: List<String> = emptyList(),
    val why: String = "",
)

@Serializable
data class Setting(
    val key: String,
    val type: String = "text",
    val label: String,
    val description: String = "",
    val default: JsonElement? = null,
    val options: List<String> = emptyList(),
    val section: String? = null,
    val role: String? = null,
    val perNetwork: Boolean = false,
    @Transient val optionLabels: List<String> = emptyList(),
) {
    fun optionLabel(value: String): String = optionLabels.getOrNull(options.indexOf(value))?.takeIf { it.isNotBlank() } ?: value
    val sectionOf: SettingSection? get() = SettingSection.of(section)
    val isQuality: Boolean get() = role == ROLE_QUALITY && type == "choice" && sectionOf != null
    val splitsByNetwork: Boolean get() = perNetwork && type in NETWORK_TYPES

    fun value(stored: (String) -> String?, metered: Boolean): String? =
        (if (metered && splitsByNetwork) stored(cellKey(key)) else null) ?: stored(key) ?: default?.toString()

    companion object {
        val TYPES = listOf("text", "secret", "toggle", "number", "choice", "button")
        const val ROLE_QUALITY = "quality"
        val ROLES = listOf(ROLE_QUALITY)
        val NETWORK_TYPES = listOf("choice", "toggle", "number", "text")
        private const val CELL = "@cell"
        fun cellKey(key: String) = key + CELL
        fun baseKey(stored: String) = stored.removeSuffix(CELL)
    }
}

enum class SettingSection(val key: String, val action: Action) {
    PLAYBACK("playback", Action.AUDIO_SOURCE),
    DOWNLOADS("downloads", Action.DOWNLOAD_SOURCE);

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key }
    }
}

data class Ask(val key: String, val level: Level, val why: String = "", val hosts: List<String> = emptyList(), val action: Action? = Action.of(key)) {
    val critical: Boolean get() = level == Level.CRITICAL
}

enum class Hook(val key: String, val action: Action?) {
    LYRICS("lyrics", Action.LYRICS_PROVIDE),
    LYRICS_ROMANIZE("lyrics-romanize", Action.LYRICS_ROMANIZE),
    AUDIO_SOURCE("audio-source", Action.AUDIO_SOURCE),
    DOWNLOAD_SOURCE("download-source", Action.DOWNLOAD_SOURCE),
    TRACK_INFO("trackinfo", Action.TRACKINFO_PROVIDE),
    HOME("home", Action.HOME_SECTIONS),
    SEARCH("search", Action.SEARCH_PROVIDE),
    MENU("menu", Action.MENU_ITEMS),
    PLAYER("player", Action.PLAYER_BUTTONS),
    PAGE("page", Action.WEBVIEW_PAGE),
    MESSAGE("message", Action.WEBVIEW_PAGE),
    TAP("tap", null),
    STATUS("status", null);

    val drawn: Boolean get() = action in Action.BLOCKS || action == Action.WEBVIEW_PAGE || this == TAP
    val free: Boolean get() = this == STATUS

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }
        val LEGACY_KEYS = listOf(LYRICS.key, AUDIO_SOURCE.key, DOWNLOAD_SOURCE.key)
        fun ofLegacy(key: String) = if (key in LEGACY_KEYS) of(key) else null
    }
}
