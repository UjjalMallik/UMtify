package com.music.bitchord.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.UUID

/**
 * Host side of Orpheon `webview.auth` (`myspoti.auth.open`).
 *
 * The approved UMtify design is stricter than upstream: a sign-in page
 * opens only after the user taps Verify / Sign in (or one of the
 * extension's own button settings) for that extension. A tap arms a
 * short-lived trigger window; `auth.open` calls outside it — at script
 * load, from a background hook, from an `online` event — are refused
 * with an error the scripts already catch. The page itself is shown by
 * the UI layer from [ExtensionManager.pendingAuth]; this file is the
 * pure registry / matching / state logic so it stays unit-testable.
 */

/** A sign-in page waiting for (or showing to) the user. */
data class PendingAuth(
    val id: String,
    val extensionId: String,
    val extensionName: String,
    val url: String,
    val callback: String,
    val createdAtMs: Long,
    val deadlineMs: Long,
)

/** Refusal the script sees as `auth.open: <message>`; scripts catch it. */
class AuthRefused(message: String) : IllegalStateException(message)

/** Outcome of the generic Verify / Sign in control for one extension. */
enum class VerifyOutcome {
    /** Trigger armed and the extension's declared verify button pressed. */
    STARTED,

    /** Declares `webview.auth` but no button setting UMtify can press. */
    NO_BUTTON,

    /** The extension is switched off; nothing was started. */
    DISABLED,

    /** No auth capability declared at all. */
    NOT_APPLICABLE,
}

/**
 * Persisted per-extension verification state. [verifiedAtMs] is set when
 * a sign-in page reaches the extension's declared callback; it is a
 * record that verification completed, not a promise the extension's own
 * session token is still valid (only the extension knows that).
 */
@Serializable
data class ExtensionAuthState(
    val verifiedAtMs: Long = 0L,
    val lastAttemptMs: Long = 0L,
    /** "success", "cancelled", "timed out", or the provider error. */
    val lastResult: String = "",
) {
    val verified: Boolean get() = verifiedAtMs > 0L

    fun withSuccess(nowMs: Long): ExtensionAuthState =
        copy(verifiedAtMs = nowMs, lastAttemptMs = nowMs, lastResult = "success")

    fun withFailure(nowMs: Long, result: String): ExtensionAuthState =
        copy(lastAttemptMs = nowMs, lastResult = result)
}

object ExtensionAuth {
    /** How long one user tap authorizes `auth.open` for that extension. */
    const val TRIGGER_WINDOW_MS = 120_000L

    /**
     * After a completed page, a chained verification (the next provider
     * in the same user-started flow) may open within this window.
     */
    const val CHAIN_WINDOW_MS = 60_000L

    /** A sign-in page left open this long is cancelled with an error. */
    const val AUTH_TIMEOUT_MS = 180_000L

    /** Minimum gap between two pages for the same extension. */
    const val MIN_OPEN_INTERVAL_MS = 2_000L

    /** Pages one trigger window may open (multi-provider chains). */
    const val MAX_OPENS_PER_WINDOW = 8

    // ---- Declared entry points -------------------------------------

    private val EXCLUDED_BUTTON_TOKENS = listOf(
        "forget", "clear", "logout", "signout", "sign_out", "remove",
        "delete", "reset", "show", "sync", "cache",
    )

    private fun buttonScore(setting: Setting): Int? {
        if (setting.type != "button") return null
        val key = setting.key.lowercase()
        if (EXCLUDED_BUTTON_TOKENS.any { it in key }) return null
        return when {
            key == "force_verify" -> 0
            key == "verify" -> 1
            key == "sign_in" || key == "signin" || key == "login" || key == "log_in" -> 2
            key == "verify_all" -> 3
            key.startsWith("verify_") || key.endsWith("_verify") -> 4
            "verify" in key -> 5
            "sign_in" in key || "signin" in key || "login" in key || "log_in" in key -> 6
            "auth" in key -> 7
            else -> {
                val label = setting.label.lowercase()
                if ("verify" in label || "sign in" in label || "log in" in label) 8 else null
            }
        }
    }

    /**
     * The extension's own declared verify / sign-in button setting, or
     * null. UMtify presses this; it never invents an auth URL or
     * callback of its own.
     */
    fun verifyButtonSetting(manifest: Manifest): Setting? =
        manifest.settings
            .mapNotNull { setting -> buttonScore(setting)?.let { score -> score to setting } }
            .minByOrNull { it.first }
            ?.second

    /**
     * Whether a Verify / Sign in control means anything for [manifest]:
     * only a pressable verify/sign-in button counts. Merely declaring
     * webview.auth (Lossless FLAC, whose login lives in its own web
     * page) must not surface a dead Sign in / Not verified section;
     * it works without login. FLAC Bridge declares a real button, so
     * its Verify stays.
     */
    fun isApplicable(manifest: Manifest): Boolean =
        verifyButtonSetting(manifest) != null

    // ---- Callback matching ------------------------------------------

    private fun parse(url: String): URI? = runCatching { URI(url.trim()) }.getOrNull()

    private fun pathOf(uri: URI): String = uri.path.orEmpty().ifEmpty { "/" }

    private fun pathsMatch(callbackPath: String, urlPath: String): Boolean {
        val a = callbackPath.removeSuffix("/")
        val b = urlPath.removeSuffix("/")
        return a == b
    }

    /**
     * True when [url] is the declared [callback] arriving: same scheme,
     * same host (and port for https), same path up to a trailing slash.
     * Query and fragment are the payload, never part of the match, so a
     * look-alike host or a longer path cannot impersonate the callback.
     */
    fun callbackMatches(callback: String, url: String): Boolean {
        val end = parse(callback) ?: return false
        val got = parse(url) ?: return false
        val scheme = end.scheme?.lowercase() ?: return false
        if (got.scheme?.lowercase() != scheme) return false
        val endHost = end.host?.lowercase()
        val gotHost = got.host?.lowercase()
        if (endHost == null || gotHost == null) {
            // Opaque custom scheme (scheme:token): compare the part
            // before any query/fragment exactly.
            if (endHost != null || gotHost != null) return false
            val endPart = end.rawSchemeSpecificPart.orEmpty()
                .substringBefore('?').substringBefore('#')
            val gotPart = got.rawSchemeSpecificPart.orEmpty()
                .substringBefore('?').substringBefore('#')
            return endPart.isNotEmpty() && endPart == gotPart
        }
        if (endHost != gotHost) return false
        if (scheme == "https") {
            val endPort = if (end.port == -1) 443 else end.port
            val gotPort = if (got.port == -1) 443 else got.port
            if (endPort != gotPort) return false
        }
        return pathsMatch(pathOf(end), pathOf(got))
    }

    private fun paramsOf(url: String): Map<String, String> {
        val uri = parse(url) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in listOf(uri.rawQuery, uri.rawFragment)) {
            if (part.isNullOrEmpty()) continue
            for (pair in part.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val key = runCatching {
                    URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                }.getOrDefault(pair.substring(0, eq))
                val value = runCatching {
                    URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                }.getOrDefault(pair.substring(eq + 1))
                out.putIfAbsent(key, value)
            }
        }
        return out
    }

    /** OAuth `code` from the callback query/fragment, when present. */
    fun callbackCode(url: String): String? =
        paramsOf(url)["code"]?.takeIf { it.isNotBlank() }

    /** Provider `error` from the callback query/fragment, when present. */
    fun callbackError(url: String): String? =
        paramsOf(url)["error"]?.takeIf { it.isNotBlank() }

    /**
     * The `auth` event payload scripts expect: `{id, url, error}` plus
     * `code` when the callback carried one (Lossless FLAC reads it).
     */
    fun eventJson(id: String, url: String?, error: String?): String {
        val fields = LinkedHashMap<String, JsonPrimitive>()
        fields["id"] = JsonPrimitive(id)
        if (url != null) fields["url"] = JsonPrimitive(url)
        val providerError = error ?: url?.let { callbackError(it) }
        if (providerError != null) fields["error"] = JsonPrimitive(providerError)
        url?.let { callbackCode(it) }?.let { fields["code"] = JsonPrimitive(it) }
        return JsonObject(fields).toString()
    }

    // ---- WebView profile ---------------------------------------------

    /**
     * Per-extension WebView profile name. Sanitized id plus a short hash
     * so two ids that sanitize alike still get separate profiles.
     */
    fun profileName(extensionId: String): String {
        val clean = extensionId.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)
            .ifEmpty { "extension" }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(extensionId.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(8)
        return "umtify_ext_${clean}_$hash"
    }

    // ---- Persisted state ---------------------------------------------

    private val statesSerializer = MapSerializer(
        String.serializer(),
        ExtensionAuthState.serializer(),
    )

    fun encodeStates(states: Map<String, ExtensionAuthState>): String =
        ExtJson.encodeToString(statesSerializer, states)

    fun decodeStates(raw: String?): Map<String, ExtensionAuthState> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { ExtJson.decodeFromString(statesSerializer, raw) }
            .getOrDefault(emptyMap())
    }
}

/**
 * Pending-auth registry plus the user-trigger gate. One page at a time
 * across all extensions (one overlay), one per extension by
 * construction. All entry points are synchronized: `auth.open` arrives
 * on script threads, completion and expiry on UI/IO threads.
 */
class ExtensionAuthRegistry(
    private val triggerWindowMs: Long = ExtensionAuth.TRIGGER_WINDOW_MS,
    private val chainWindowMs: Long = ExtensionAuth.CHAIN_WINDOW_MS,
    private val authTimeoutMs: Long = ExtensionAuth.AUTH_TIMEOUT_MS,
    private val minOpenIntervalMs: Long = ExtensionAuth.MIN_OPEN_INTERVAL_MS,
    private val maxOpensPerWindow: Int = ExtensionAuth.MAX_OPENS_PER_WINDOW,
) {
    private data class Trigger(val expiresAtMs: Long, var opensLeft: Int)

    private val triggers = HashMap<String, Trigger>()
    private val lastOpenAtMs = HashMap<String, Long>()
    private var pending: PendingAuth? = null

    /** A user tap authorizes the next pages from this extension. */
    @Synchronized
    fun armTrigger(extensionId: String, nowMs: Long) {
        triggers[extensionId] = Trigger(nowMs + triggerWindowMs, maxOpensPerWindow)
    }

    @Synchronized
    fun clearTrigger(extensionId: String) {
        triggers.remove(extensionId)
    }

    @Synchronized
    fun isArmed(extensionId: String, nowMs: Long): Boolean {
        val trigger = triggers[extensionId] ?: return false
        return nowMs <= trigger.expiresAtMs && trigger.opensLeft > 0
    }

    @Synchronized
    fun pending(): PendingAuth? = pending

    /**
     * Registers a page for [extensionId] or throws [AuthRefused]. The
     * hidden flag is deliberately not consulted here: a user-triggered
     * automatic flow (FLAC Bridge `verify_all`) opens hidden pages the
     * user asked for, while any open without a live trigger — hidden
     * or not — is refused before a WebView exists.
     */
    @Synchronized
    fun open(
        extensionId: String,
        extensionName: String,
        request: AuthRequest,
        nowMs: Long,
    ): PendingAuth {
        pending?.let { current ->
            throw AuthRefused(
                if (current.extensionId == extensionId) {
                    "a verification page is already open for this extension"
                } else {
                    "another extension's verification page is open"
                },
            )
        }
        val trigger = triggers[extensionId]
        if (trigger == null || nowMs > trigger.expiresAtMs) {
            triggers.remove(extensionId)
            throw AuthRefused(
                "sign-in pages open only after you tap Verify or Sign in " +
                    "for this extension in UMtify",
            )
        }
        if (trigger.opensLeft <= 0) {
            throw AuthRefused("too many sign-in pages from one tap; tap Verify again")
        }
        val last = lastOpenAtMs[extensionId]
        if (last != null && nowMs - last < minOpenIntervalMs) {
            throw AuthRefused("sign-in pages are opening too fast; wait a few seconds")
        }
        trigger.opensLeft -= 1
        lastOpenAtMs[extensionId] = nowMs
        val created = PendingAuth(
            id = UUID.randomUUID().toString(),
            extensionId = extensionId,
            extensionName = extensionName,
            url = request.url,
            callback = request.callback,
            createdAtMs = nowMs,
            deadlineMs = nowMs + authTimeoutMs,
        )
        pending = created
        return created
    }

    /**
     * Removes and returns the pending page with [id], or null when it
     * was already completed/expired (result delivery is once-only).
     * Success re-arms a short chain window so the handler can open the
     * next provider's page in the same user-started flow; cancel and
     * error clear the trigger so nothing pops up after a dismissal.
     */
    @Synchronized
    fun complete(id: String, success: Boolean, nowMs: Long): PendingAuth? {
        val current = pending ?: return null
        if (current.id != id) return null
        pending = null
        if (success) {
            triggers[current.extensionId] =
                Trigger(nowMs + chainWindowMs, maxOpensPerWindow)
        } else {
            triggers.remove(current.extensionId)
        }
        return current
    }

    /** Removes and returns the pending page when its deadline passed. */
    @Synchronized
    fun expire(nowMs: Long): PendingAuth? {
        val current = pending ?: return null
        if (nowMs < current.deadlineMs) return null
        pending = null
        triggers.remove(current.extensionId)
        return current
    }

    /** Drops any pending page for [extensionId] (uninstall/disable). */
    @Synchronized
    fun forget(extensionId: String): PendingAuth? {
        triggers.remove(extensionId)
        lastOpenAtMs.remove(extensionId)
        val current = pending
        if (current?.extensionId == extensionId) {
            pending = null
            return current
        }
        return null
    }
}
