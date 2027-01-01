package com.music.bitchord.extensions

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.URI

/**
 * Verified-session state for extensions that declare
 * `webview.auth` with a pressable verify button.
 *
 * Convention (the contract between an extension script and the
 * host UI): after the script itself has completed its session
 * exchange with its gateway — never merely after the WebView
 * callback returns — it writes one key into its own per-extension
 * storage:
 *
 *   key:   [STORAGE_KEY]
 *   value: {"v":1,"updatedAt":<epoch ms>,"providers":{
 *            "<provider>":{"status":"verified"|"needs-verify",
 *                          "verifiedAt":<epoch ms>,
 *                          "expiresAt":<epoch ms or null>}}}
 *
 * The host only reads it (detail sheet + list rows). The script
 * remains the authority on its session; a provider entry whose
 * stated expiry has passed reads as needs-verify here even if
 * the script has not rewritten the key yet, so the UI never
 * shows a stale "Verified".
 */
object ExtensionVerifyState {

    const val STORAGE_KEY = "umtify.verifyState.v1"

    enum class Overall { VERIFIED, NEEDS_VERIFY, UNKNOWN }

    data class ProviderState(
        val provider: String,
        val verified: Boolean,
        val verifiedAtMs: Long?,
        val expiresAtMs: Long?,
    )

    data class State(
        val providers: List<ProviderState>,
        val updatedAtMs: Long?,
        val overall: Overall,
    )

    val UNKNOWN = State(emptyList(), null, Overall.UNKNOWN)

    /**
     * Parses the raw per-extension `storage.json` file content
     * (a JSON object of key to JSON-string values, the
     * FileStorage format) into verify state. Pure, for tests.
     * Anything malformed reads as [UNKNOWN], never as verified.
     */
    fun parse(storageJson: String?, nowMs: Long): State {
        if (storageJson.isNullOrBlank()) return UNKNOWN
        val root = runCatching {
            ExtJson.parseToJsonElement(storageJson) as? JsonObject
        }.getOrNull() ?: return UNKNOWN
        val raw = (root[STORAGE_KEY] as? JsonPrimitive)
            ?.takeIf { it.isString }?.content ?: return UNKNOWN
        val doc = runCatching {
            ExtJson.parseToJsonElement(raw) as? JsonObject
        }.getOrNull() ?: return UNKNOWN
        val providersObj = doc["providers"] as? JsonObject
            ?: return UNKNOWN
        val providers = providersObj.entries.mapNotNull { (name, value) ->
            val entry = value as? JsonObject ?: return@mapNotNull null
            val status = (entry["status"] as? JsonPrimitive)
                ?.contentOrNull?.trim()?.lowercase()
            val expiresAt = (entry["expiresAt"] as? JsonPrimitive)
                ?.longOrNull?.takeIf { it > 0L }
            val verifiedAt = (entry["verifiedAt"] as? JsonPrimitive)
                ?.longOrNull?.takeIf { it > 0L }
            val verified = status == "verified" &&
                (expiresAt == null || expiresAt > nowMs)
            ProviderState(
                provider = name.take(40),
                verified = verified,
                verifiedAtMs = verifiedAt,
                expiresAtMs = expiresAt,
            )
        }.sortedBy { it.provider }
        if (providers.isEmpty()) return UNKNOWN
        val updatedAt = (doc["updatedAt"] as? JsonPrimitive)
            ?.longOrNull?.takeIf { it > 0L }
        return State(
            providers = providers,
            updatedAtMs = updatedAt,
            overall = if (providers.any { it.verified }) {
                Overall.VERIFIED
            } else {
                Overall.NEEDS_VERIFY
            },
        )
    }

    /**
     * Reads the state for one installed extension from its
     * storage file. The directory convention mirrors
     * ExtensionManager's private extensionDir: filesDir/extensions
     * plus the id with unsafe characters folded to underscores.
     */
    fun read(context: Context, extensionId: String): State {
        val dirName = extensionId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = File(
            File(File(context.filesDir, "extensions"), dirName),
            "storage.json",
        )
        val text = runCatching {
            if (file.isFile) file.readText() else null
        }.getOrNull()
        return parse(text, System.currentTimeMillis())
    }

    /** True when this manifest can be verified from the UI. */
    fun canVerify(manifest: Manifest): Boolean =
        manifest.declares(Action.WEBVIEW_AUTH) &&
            manifest.verifyButtonSetting() != null
}

/**
 * URL policy for the auth WebView, pure for tests.
 *
 * The callback is matched on scheme plus, when the declared
 * callback names a host, that host (and path prefix when one is
 * declared): a page must not be able to complete verification
 * by navigating to a lookalike scheme URL the script did not
 * ask for. Main-frame navigation stays on https on the auth
 * host or its subdomains; subresources (captcha widgets and
 * their assets) may load over https from other hosts, which
 * the WebView host enforces separately.
 */
object AuthUrlPolicy {

    fun isCallback(request: AuthRequest, url: String): Boolean {
        val declared = runCatching { URI(request.callback) }.getOrNull()
            ?: return false
        val actual = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = declared.scheme?.lowercase() ?: return false
        if (actual.scheme?.lowercase() != scheme) return false
        val declaredHost = declared.host?.lowercase()
        if (!declaredHost.isNullOrEmpty()) {
            if (actual.host?.lowercase() != declaredHost) return false
        }
        val declaredPath = declared.path.orEmpty()
        if (declaredPath.isNotEmpty() && declaredPath != "/") {
            val actualPath = actual.path.orEmpty()
            if (actualPath != declaredPath &&
                !actualPath.startsWith("$declaredPath/")
            ) {
                return false
            }
        }
        return true
    }

    fun navigationAllowed(authHost: String, url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.scheme?.lowercase() != "https") return false
        val host = uri.host?.lowercase() ?: return false
        val auth = authHost.lowercase()
        return host == auth || host.endsWith(".$auth")
    }

    fun subresourceAllowed(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme?.lowercase() == "https" &&
            !uri.host.isNullOrEmpty()
    }
}
