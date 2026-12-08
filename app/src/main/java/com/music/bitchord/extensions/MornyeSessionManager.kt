package com.music.bitchord.extensions

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.music.bitchord.auth.EncryptedPrefs
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Manages per-extension Mornye signed sessions (`SignedSession`, e.g. `ZARZ-HMAC-V1`),
 * OAuth2 / PKCE flows (`auth.*`), encrypted credentials (`credentials.*`), and persistent
 * HTTP cookies (including `cf_clearance` captured from the in-app Verify WebView).
 */
object MornyeSessionManager {

    private const val PREFS_ENC = "mornye_sessions_enc"
    private const val PREFS_PLAIN = "mornye_sessions_plain"
    private const val CALLBACK_MAX_AGE_MS = 5 * 60 * 1000L
    private const val REFRESH_WITHIN_MS = 60 * 60 * 1000L
    private const val DEFAULT_COOLDOWN_SEC = 60L

    private lateinit var prefs: SharedPreferences
    private val rng = SecureRandom()

    @Serializable
    data class StoredSession(
        val installId: String = "",
        val sessionId: String? = null,
        val sessionSecret: String? = null,
        val expiresAt: String? = null,
        val expiresAtMs: Long? = null,
        val rateLimitUntilMs: Long = 0L,
    ) {
        fun isUsable(nowMs: Long = System.currentTimeMillis()): Boolean =
            !sessionId.isNullOrBlank() &&
                !sessionSecret.isNullOrBlank() &&
                (expiresAtMs == null || expiresAtMs > nowMs)
    }

    @Serializable
    data class StoredCookie(
        val name: String,
        val value: String,
        val expiresAt: Long,
        val domain: String,
        val path: String,
        val secure: Boolean,
        val httpOnly: Boolean,
        val hostOnly: Boolean,
    ) {
        fun toOkHttpCookie(): Cookie =
            Cookie.Builder()
                .name(name)
                .value(value)
                .expiresAt(expiresAt)
                .apply {
                    if (hostOnly) hostOnlyDomain(domain) else domain(domain)
                }
                .path(path)
                .apply {
                    if (secure) secure()
                    if (httpOnly) httpOnly()
                }
                .build()

        companion object {
            fun from(c: Cookie): StoredCookie = StoredCookie(
                name = c.name,
                value = c.value,
                expiresAt = c.expiresAt,
                domain = c.domain,
                path = c.path,
                secure = c.secure,
                httpOnly = c.httpOnly,
                hostOnly = c.hostOnly,
            )
        }
    }

    data class PendingChallenge(
        val url: String,
        val state: String,
        val createdMs: Long,
        val callbackUrl: String,
        val isOAuth: Boolean = false,
    )

    private val pendingChallenges = ConcurrentHashMap<String, PendingChallenge>()
    private val pendingGrants = ConcurrentHashMap<String, String>()
    private val blockedSessions = ConcurrentHashMap<String, Boolean>()
    private val authRecords = ConcurrentHashMap<String, MutableMap<String, JsonElement>>()
    private val cookieStores = ConcurrentHashMap<String, PersistentCookieJar>()
    private val httpClients = ConcurrentHashMap<String, OkHttpClient>()
    private val sessionLocks = ConcurrentHashMap<String, Any>()

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = EncryptedPrefs.open(context.applicationContext, PREFS_ENC, PREFS_PLAIN)
    }

    private fun lockFor(key: String): Any = sessionLocks.getOrPut(key) { Any() }

    private fun sessionNamespace(extensionId: String, config: MornyeSignedSessionConfig): String {
        val owner = config.namespace?.takeIf { it.isNotBlank() } ?: extensionId
        val input = listOf(owner, config.baseUrl, config.appVersion, config.platform).joinToString("\n")
        return sha256Hex(input.toByteArray(Charsets.UTF_8))
    }

    private fun loadSession(ns: String): StoredSession {
        if (!::prefs.isInitialized) return StoredSession(installId = randomHex(16))
        val raw = prefs.getString("session_$ns", null)
        val parsed = raw?.let { runCatching { MornyeJson.decodeFromString(StoredSession.serializer(), it) }.getOrNull() }
        if (parsed != null && parsed.installId.isNotBlank()) return parsed
        val created = (parsed ?: StoredSession()).copy(installId = randomHex(16))
        saveSession(ns, created)
        return created
    }

    private fun saveSession(ns: String, session: StoredSession) {
        if (!::prefs.isInitialized) return
        prefs.edit().putString("session_$ns", MornyeJson.encodeToString(StoredSession.serializer(), session)).apply()
    }

    /**
     * Persists captured session tokens and cookies directly into the extension's JS `storage`
     * namespace so `.sflx` scripts see valid credentials immediately on the next call.
     */
    fun bindSessionToExtensionStorage(
        context: Context,
        extensionId: String,
        sessionToken: String? = null,
        cookieHeader: String? = null,
    ) {
        val sanitized = extensionId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val storagePrefs = EncryptedPrefs.open(
            context.applicationContext,
            "mornye_storage_$sanitized",
            "mornye_storage_plain_$sanitized",
        )
        val editor = storagePrefs.edit()
        if (!sessionToken.isNullOrBlank()) {
            editor.putString("session_token", sessionToken)
            editor.putString("jwt", sessionToken)
            editor.putString("token", sessionToken)
        }
        if (!cookieHeader.isNullOrBlank()) {
            editor.putString("cookie", cookieHeader)
            editor.putString("cookies", cookieHeader)
        }
        editor.putString("verified", "true")
        editor.apply()
    }

    fun cookieJarFor(extensionId: String): PersistentCookieJar =
        cookieStores.getOrPut(extensionId) { PersistentCookieJar(extensionId) }

    fun httpClientFor(extensionId: String, timeoutSec: Long = 30L): OkHttpClient =
        httpClients.getOrPut("$extensionId:$timeoutSec") {
            OkHttpClient.Builder()
                .cookieJar(cookieJarFor(extensionId))
                .connectTimeout(timeoutSec.coerceIn(5L, 120L), TimeUnit.SECONDS)
                .readTimeout(timeoutSec.coerceIn(5L, 120L), TimeUnit.SECONDS)
                .writeTimeout(timeoutSec.coerceIn(5L, 120L), TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

    fun clearCookies(extensionId: String) {
        cookieJarFor(extensionId).clear()
    }

    fun isVerified(extensionId: String, manifest: MornyeParsedManifest): Boolean {
        val ss = manifest.signedSession
        if (ss != null) {
            val ns = sessionNamespace(extensionId, ss)
            val record = loadSession(ns)
            return record.isUsable() && blockedSessions[extensionId] != true
        }
        val hasLoginAction = manifest.globalActions.any { act ->
            val text = "${act.action} ${act.label}".lowercase(Locale.ROOT)
            "login" in text || "signin" in text || "sign_in" in text || "auth" in text || "connect" in text
        }
        if (hasLoginAction) {
            val auth = loadAuthMap(extensionId)
            val creds = loadCredentialsMap(extensionId)
            val hasToken = listOf("access_token", "refresh_token", "code").any { k ->
                val v = auth[k]
                v != null && v !is JsonNull && (v as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
            }
            return hasToken || creds.isNotEmpty() || cookieJarFor(extensionId).hasAnyCookies()
        }
        return true
    }

    fun accessState(extensionId: String, manifest: MornyeParsedManifest, settings: Map<String, JsonElement>): MornyeAccessState {
        val missing = manifest.settings
            .filter { field ->
                field.required && field.type != MornyeSettingField.FieldType.BUTTON &&
                    settings[field.key].let { v ->
                        v == null || v is JsonNull || ((v as? JsonPrimitive)?.contentOrNull?.isBlank() == true)
                    }
            }
            .map { it.label }

        val ss = manifest.signedSession
        if (ss != null) {
            val verified = isVerified(extensionId, manifest)
            return MornyeAccessState(
                kind = MornyeAccessKind.VERIFICATION,
                verified = verified,
                missingSettings = missing,
                ready = verified && missing.isEmpty(),
            )
        }
        val hasLoginAction = manifest.globalActions.any { act ->
            val text = "${act.action} ${act.label}".lowercase(Locale.ROOT)
            "login" in text || "signin" in text || "sign_in" in text || "auth" in text || "connect" in text
        }
        if (hasLoginAction) {
            val verified = isVerified(extensionId, manifest)
            return MornyeAccessState(
                kind = MornyeAccessKind.LOGIN,
                verified = verified,
                missingSettings = missing,
                ready = verified && missing.isEmpty(),
            )
        }
        if (missing.isNotEmpty()) {
            return MornyeAccessState(
                kind = MornyeAccessKind.SETTINGS,
                verified = true,
                missingSettings = missing,
                ready = false,
            )
        }
        return MornyeAccessState(
            kind = MornyeAccessKind.NONE,
            verified = true,
            missingSettings = emptyList(),
            ready = true,
        )
    }

    fun sessionStatus(extensionId: String, config: MornyeSignedSessionConfig): JsonObject {
        val ns = sessionNamespace(extensionId, config)
        val record = loadSession(ns)
        val pending = pendingChallenges[extensionId]
        val authenticated = record.isUsable() && blockedSessions[extensionId] != true
        return buildJsonObject {
            put("authenticated", authenticated)
            put("verification_required", pending != null)
            put("expires_at", record.expiresAt ?: "")
            put("session_id", record.sessionId ?: "")
            put("install_id", record.installId)
            put("app_version", config.appVersion)
            put("platform", config.platform)
            put("auth_url", pending?.url ?: "")
            put("open_auth_url", pending?.url ?: "")
        }
    }

    fun clearSession(extensionId: String, manifest: MornyeParsedManifest) {
        manifest.signedSession?.let { config ->
            val ns = sessionNamespace(extensionId, config)
            val prev = loadSession(ns)
            saveSession(ns, StoredSession(installId = prev.installId.ifBlank { randomHex(16) }))
        }
        pendingChallenges.remove(extensionId)
        pendingGrants.remove(extensionId)
        blockedSessions.remove(extensionId)
        authRecords.remove(extensionId)
        if (::prefs.isInitialized) {
            prefs.edit()
                .remove("auth_$extensionId")
                .remove("creds_$extensionId")
                .apply()
        }
        clearCookies(extensionId)
    }

    /**
     * Contacts the signed-session bootstrap endpoint to obtain a session or challenge URL.
     * Returns true if already authenticated/bootstrapped without challenge; false if WebView verification is needed.
     */
    fun bootstrapSignedSession(extensionId: String, config: MornyeSignedSessionConfig): Result<Boolean> = synchronized(lockFor(extensionId)) {
        runCatching {
            val ns = sessionNamespace(extensionId, config)
            val record = loadSession(ns)
            if (record.isUsable() && blockedSessions[extensionId] != true) {
                return@runCatching true
            }
            val url = buildEndpointUrl(config.baseUrl, config.bootstrapPath)
                .toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("app_version", config.appVersion)
                ?.addQueryParameter("install_id", record.installId)
                ?.build()
                ?: error("Invalid bootstrap URL")

            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "UMtify/1.0 Mornye-compatible/5.3.0")
                .build()
            val (code, bodyStr) = httpClientFor(extensionId).newCall(req).execute().use { resp ->
                resp.code to (resp.body?.string().orEmpty())
            }
            if (code !in 200..299) {
                error("Signed-session bootstrap returned HTTP $code")
            }
            val body = MornyeJson.parseToJsonElement(bodyStr) as? JsonObject
                ?: error("Signed-session bootstrap returned invalid JSON")

            val sid = body.str("session_id")
            val ssec = body.str("session_secret")
            val expEl = body["expires_at"]
            if (!sid.isNullOrBlank() && !ssec.isNullOrBlank() && expEl != null && expEl !is JsonNull) {
                val expMs = parseExpiryMs(expEl)
                val updated = record.copy(
                    sessionId = sid,
                    sessionSecret = ssec,
                    expiresAt = (expEl as? JsonPrimitive)?.contentOrNull ?: expEl.toString(),
                    expiresAtMs = expMs,
                )
                saveSession(ns, updated)
                pendingChallenges.remove(extensionId)
                blockedSessions.remove(extensionId)
                return@runCatching true
            }

            var stateToken = randomBase64Url(24)
            var authUrl = body.str("auth_url")?.takeIf { it.isNotBlank() }
                ?: body.str("challenge_url")?.takeIf { it.isNotBlank() }

            if (authUrl == null) {
                val challengeId = body.str("challenge_id")?.takeIf { it.isNotBlank() }
                if (challengeId != null) {
                    val cb = config.callbackUrl.toHttpUrlOrNull()?.newBuilder()
                        ?.addQueryParameter("cb_version", "v2grant")
                        ?.addQueryParameter("state", stateToken)
                        ?.build()?.toString()
                        ?: run {
                            val sep = if ('?' in config.callbackUrl) "&" else "?"
                            "${config.callbackUrl}${sep}cb_version=v2grant&state=${urlEnc(stateToken)}"
                        }
                    val chBase = buildEndpointUrl(config.baseUrl, config.challengePath)
                    val chUrl = chBase.toHttpUrlOrNull()?.newBuilder()
                        ?.addQueryParameter("id", challengeId)
                        ?.addQueryParameter("cb", cb)
                        ?.build()?.toString()
                        ?: "$chBase?id=${urlEnc(challengeId)}&cb=${urlEnc(cb)}"
                    authUrl = chUrl
                }
            }

            val pageUrl = authUrl ?: error("Signed-session bootstrap gave no verification URL")
            val pageUri = URI(pageUrl)
            val ownState = queryParam(pageUri, "state")
            val nestedState = listOf("cb", "callback_url", "redirect_uri")
                .firstNotNullOfOrNull { k -> queryParam(pageUri, k)?.let { runCatching { queryParam(URI(it), "state") }.getOrNull() } }
            val finalUrl = if (ownState == null && nestedState == null) {
                val sep = if ('?' in pageUrl) "&" else "?"
                "$pageUrl${sep}state=${urlEnc(stateToken)}"
            } else {
                stateToken = ownState ?: nestedState ?: stateToken
                pageUrl
            }

            pendingChallenges[extensionId] = PendingChallenge(
                url = finalUrl,
                state = stateToken,
                createdMs = System.currentTimeMillis(),
                callbackUrl = config.callbackUrl,
                isOAuth = false,
            )
            false
        }
    }

    fun getVerifyUrl(extensionId: String, manifest: MornyeParsedManifest): Result<String?> = runCatching {
        val ss = manifest.signedSession
        if (ss != null) {
            val ready = bootstrapSignedSession(extensionId, ss).getOrThrow()
            if (ready) null else pendingChallenges[extensionId]?.url
        } else {
            pendingChallenges[extensionId]?.url
        }
    }

    fun registerPendingAuthPage(extensionId: String, url: String, callbackUrl: String, state: String) {
        pendingChallenges[extensionId] = PendingChallenge(
            url = url,
            state = state,
            createdMs = System.currentTimeMillis(),
            callbackUrl = callbackUrl,
            isOAuth = true,
        )
    }

    fun isCallbackUrl(extensionId: String, rawUrl: String): Boolean {
        val pending = pendingChallenges[extensionId] ?: return false
        val target = resolveCallbackTarget(pending.callbackUrl, rawUrl)
        return target != null
    }

    fun handleCallbackUrl(extensionId: String, manifest: MornyeParsedManifest, rawUrl: String): Result<Boolean> {
        val pending = pendingChallenges[extensionId]
            ?: return Result.failure(IllegalStateException("No pending verification challenge"))
        if (System.currentTimeMillis() - pending.createdMs > CALLBACK_MAX_AGE_MS) {
            return Result.failure(IllegalStateException("Verification callback expired"))
        }
        val targetUri = resolveCallbackTarget(pending.callbackUrl, rawUrl)
            ?: return Result.failure(IllegalStateException("Invalid verification callback URL"))
        val returnedState = queryParam(targetUri, "state")
        if (returnedState != null && returnedState != pending.state) {
            return Result.failure(IllegalStateException("Verification state mismatch"))
        }
        if (pending.isOAuth) {
            val code = queryParam(targetUri, "code").orEmpty()
            val auth = loadAuthMap(extensionId)
            auth["code"] = JsonPrimitive(code)
            saveAuthMap(extensionId, auth)
            pendingChallenges.remove(extensionId)
            return Result.success(true)
        }
        val grant = queryParam(targetUri, "grant")?.takeIf { it.isNotBlank() }
            ?: queryParam(targetUri, "code")?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Verification callback returned no grant"))

        pendingGrants[extensionId] = grant
        val ss = manifest.signedSession
            ?: return Result.failure(IllegalStateException("Extension has no signedSession configuration"))
        return completeGrant(extensionId, ss, grant).map { true }
    }

    /**
     * Saves cookies captured by WebView (such as `cf_clearance`) into the extension's persistent OkHttp cookie jar,
     * and if no signed-session challenge callback was used, marks WebView verification as completed when valid cookies exist.
     */
    fun saveWebViewCookies(extensionId: String, url: String, rawCookieHeader: String) {
        if (rawCookieHeader.isBlank()) return
        val httpUrl = url.toHttpUrlOrNull() ?: return
        val jar = cookieJarFor(extensionId)
        val parsed = rawCookieHeader.split(';')
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null
                else {
                    val name = part.substring(0, idx).trim()
                    val value = part.substring(idx + 1).trim()
                    if (name.isEmpty()) null
                    else Cookie.Builder()
                        .name(name)
                        .value(value)
                        .domain(httpUrl.host)
                        .path("/")
                        .apply { if (httpUrl.isHttps) secure() }
                        .build()
                }
            }
        if (parsed.isNotEmpty()) {
            jar.saveFromResponse(httpUrl, parsed)
        }
    }

    fun completeGrant(extensionId: String, config: MornyeSignedSessionConfig, grantOverride: String? = null): Result<JsonObject> =
        synchronized(lockFor(extensionId)) {
            runCatching {
                val grant = grantOverride?.takeIf { it.isNotBlank() }
                    ?: pendingGrants[extensionId]
                    ?: error("No pending verification grant")
                val ns = sessionNamespace(extensionId, config)
                val record = loadSession(ns)
                val url = buildEndpointUrl(config.baseUrl, config.exchangePath)
                val payload = buildJsonObject {
                    put("grant", grant)
                    put("install_id", record.installId)
                    put("app_version", config.appVersion)
                    put("platform", config.platform)
                }.toString()

                val req = Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "UMtify/1.0 Mornye-compatible/5.3.0")
                    .build()
                val (code, bodyStr) = httpClientFor(extensionId).newCall(req).execute().use { resp ->
                    resp.code to (resp.body?.string().orEmpty())
                }
                if (code !in 200..299) {
                    error("Session exchange returned HTTP $code")
                }
                val issued = MornyeJson.parseToJsonElement(bodyStr) as? JsonObject
                    ?: error("Session exchange returned invalid JSON")
                val sid = issued.str("session_id") ?: error("Session exchange omitted session_id")
                val ssec = issued.str("session_secret") ?: error("Session exchange omitted session_secret")
                val expEl = issued["expires_at"] ?: error("Session exchange omitted expires_at")
                val updated = record.copy(
                    sessionId = sid,
                    sessionSecret = ssec,
                    expiresAt = (expEl as? JsonPrimitive)?.contentOrNull ?: expEl.toString(),
                    expiresAtMs = parseExpiryMs(expEl),
                )
                saveSession(ns, updated)
                pendingChallenges.remove(extensionId)
                pendingGrants.remove(extensionId)
                blockedSessions.remove(extensionId)
                buildJsonObject { put("success", true) }
            }
        }

    fun signedFetch(
        extensionId: String,
        config: MornyeSignedSessionConfig,
        method: String,
        path: String,
        body: String,
        headers: Map<String, String>,
    ): JsonObject {
        val ns = sessionNamespace(extensionId, config)
        var record = loadSession(ns)
        val now = System.currentTimeMillis()
        if (record.rateLimitUntilMs > now) {
            val sec = ((record.rateLimitUntilMs - now + 999L) / 1000L).coerceAtLeast(1L)
            return buildJsonObject {
                put("ok", false)
                put("status", 429)
                put("error", "Rate limited. Retry after $sec seconds")
                put("retry_after_seconds", sec)
                put("retryAfterSeconds", sec)
            }
        }

        if (!record.isUsable(now) || blockedSessions[extensionId] == true) {
            val boot = bootstrapSignedSession(extensionId, config)
            if (boot.isFailure) {
                return buildJsonObject {
                    put("ok", false)
                    put("status", 0)
                    put("error", boot.exceptionOrNull()?.message ?: "Signed-session bootstrap failed")
                }
            }
            if (boot.getOrNull() != true) {
                return verificationRequiredJson(extensionId)
            }
            record = loadSession(ns)
        }

        // Refresh proactively if within 1 hour of expiry
        val expMs = record.expiresAtMs
        if (expMs != null && expMs - now <= REFRESH_WITHIN_MS && !config.refreshPath.isNullOrBlank()) {
            tryRefreshSession(extensionId, config, ns, record)
            record = loadSession(ns)
        }

        for (attempt in 0..2) {
            val resp = executeSignedRequest(extensionId, config, record, method, path, body, headers)
            val status = resp.intVal("status") ?: 0
            if (status == 429) {
                val retryAfter = (resp["retry_after_seconds"] as? JsonPrimitive)?.longOrNull ?: DEFAULT_COOLDOWN_SEC
                saveSession(ns, record.copy(rateLimitUntilMs = System.currentTimeMillis() + retryAfter * 1000L))
                return resp
            }
            val bodyStr = resp.str("body").orEmpty()
            val contract = runCatching { MornyeJson.parseToJsonElement(bodyStr) as? JsonObject }.getOrNull()
            val code = contract?.str("code")?.uppercase(Locale.ROOT).orEmpty()
            val origin = contract?.str("origin")
            val action = contract?.str("action")
            val retryable = contract?.bool("retryable") == true

            if (status == 503 && origin == "provider" && code == "PROVIDER_UNAVAILABLE" && retryable && attempt < 2) {
                val waitSec = ((contract["retry_after_seconds"] as? JsonPrimitive)?.longOrNull ?: 1L).coerceIn(1L, 15L)
                Thread.sleep(waitSec * 1000L)
                continue
            }

            val reset = status == 401 && origin == "gateway" && code == "SESSION_INVALID" && action == "bootstrap_session"
            val verify = status == 428 && origin == "gateway" && code == "VERIFY_REQUIRED" && action == "verify"
            if ((reset || verify) && attempt < 1) {
                if (reset) {
                    saveSession(ns, StoredSession(installId = record.installId))
                } else {
                    blockedSessions[extensionId] = true
                }
                val boot = bootstrapSignedSession(extensionId, config)
                if (boot.getOrNull() != true) {
                    return verificationRequiredJson(extensionId)
                }
                record = loadSession(ns)
                continue
            }

            return buildJsonObject {
                resp.forEach { (k, v) -> put(k, v) }
                put("code", code)
                put("retryable", retryable && contract?.str("retry_mode") != "none")
                put("retryMode", contract?.str("retry_mode") ?: if (status in 400..499 && status != 408 && status != 429) "none" else "")
                val retrySec = (contract?.get("retry_after_seconds") as? JsonPrimitive)?.doubleOrNull ?: 0.0
                put("retryAfterSeconds", retrySec)
                put("needsVerification", status == 428 || code == "VERIFY_REQUIRED")
                if (code.isNotEmpty()) {
                    put("error_code", code)
                    put("error_origin", contract?.get("origin") ?: JsonNull)
                    put("error_action", contract?.get("action") ?: JsonNull)
                    put("retry_after_seconds", retrySec)
                }
            }
        }
        return buildJsonObject {
            put("ok", false)
            put("status", 0)
            put("error", "Signed request failed")
        }
    }

    private fun tryRefreshSession(
        extensionId: String,
        config: MornyeSignedSessionConfig,
        ns: String,
        record: StoredSession,
    ) {
        val refreshPath = config.refreshPath ?: return
        runCatching {
            val payload = buildJsonObject { put("install_id", record.installId) }.toString()
            val resp = executeSignedRequest(extensionId, config, record, "POST", refreshPath, payload, emptyMap())
            if (resp.bool("ok")) {
                val body = MornyeJson.parseToJsonElement(resp.str("body").orEmpty()) as? JsonObject ?: return
                val sid = body.str("session_id") ?: record.sessionId
                val ssec = body.str("session_secret") ?: record.sessionSecret
                val expEl = body["expires_at"]
                val updated = record.copy(
                    sessionId = sid,
                    sessionSecret = ssec,
                    expiresAt = (expEl as? JsonPrimitive)?.contentOrNull ?: record.expiresAt,
                    expiresAtMs = expEl?.let(::parseExpiryMs) ?: record.expiresAtMs,
                )
                saveSession(ns, updated)
            }
        }
    }

    private fun executeSignedRequest(
        extensionId: String,
        config: MornyeSignedSessionConfig,
        record: StoredSession,
        method: String,
        path: String,
        body: String,
        extraHeaders: Map<String, String>,
    ): JsonObject {
        val targetUrl = buildEndpointUrl(config.baseUrl, path)
        val httpUrl = targetUrl.toHttpUrlOrNull()
            ?: return buildJsonObject {
                put("ok", false)
                put("status", 0)
                put("error", "Invalid signed URL: $targetUrl")
            }
        val sid = record.sessionId.orEmpty()
        val ssec = record.sessionSecret.orEmpty()
        val nowMs = System.currentTimeMillis()
        val timestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(nowMs).atOffset(ZoneOffset.UTC))
        val bodyHash = sha256Hex(body.toByteArray(Charsets.UTF_8))
        val window = Math.floorDiv(Math.floorDiv(nowMs, 1000L), config.timeWindowSeconds.coerceAtLeast(1L))
        val rollingKey = base64UrlNoPad(hmacSha256(ssec.toByteArray(Charsets.UTF_8), "$window:$sid".toByteArray(Charsets.UTF_8)))
        val upperMethod = method.uppercase(Locale.ROOT)
        val nonce = randomHex(16)
        val canonical = listOf(
            config.schemeLabel,
            upperMethod,
            httpUrl.encodedPath,
            "",
            bodyHash,
            timestamp,
            nonce,
            sid,
            config.appVersion,
            config.platform,
        ).joinToString("\n")
        val signature = base64UrlNoPad(hmacSha256(rollingKey.toByteArray(Charsets.UTF_8), canonical.toByteArray(Charsets.UTF_8)))
        val prefix = config.headerPrefix

        val reqBuilder = Request.Builder().url(httpUrl)
        reqBuilder.header("Content-Type", "application/json")
        extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
        reqBuilder.header("${prefix}Session", sid)
        reqBuilder.header("${prefix}Timestamp", timestamp)
        reqBuilder.header("${prefix}Nonce", nonce)
        reqBuilder.header("${prefix}Body-SHA256", bodyHash)
        reqBuilder.header("${prefix}Signature", signature)
        reqBuilder.header("${prefix}App-Version", config.appVersion)
        reqBuilder.header("${prefix}Platform", config.platform)

        when (upperMethod) {
            "POST", "PUT", "PATCH" -> reqBuilder.method(upperMethod, body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            "DELETE" -> if (body.isNotEmpty()) reqBuilder.delete(body.toRequestBody("application/json; charset=utf-8".toMediaType())) else reqBuilder.delete()
            else -> reqBuilder.get()
        }

        return runCatching {
            httpClientFor(extensionId).newCall(reqBuilder.build()).execute().use { resp ->
                val respBytes = resp.body?.bytes() ?: ByteArray(0)
                val respText = respBytes.decodeToString()
                val headersObj = buildJsonObject {
                    resp.headers.names().forEach { name ->
                        put(name.lowercase(Locale.ROOT), resp.headers[name].orEmpty())
                    }
                }
                val retryAfterSec = resp.header("Retry-After")?.trim()?.toLongOrNull()
                buildJsonObject {
                    put("ok", resp.isSuccessful)
                    put("status", resp.code)
                    put("statusText", resp.message)
                    put("headers", headersObj)
                    put("body", respText)
                    if (retryAfterSec != null) put("retry_after_seconds", retryAfterSec)
                    if (!resp.isSuccessful) put("error", "HTTP ${resp.code}")
                }
            }
        }.getOrElse { err ->
            buildJsonObject {
                put("ok", false)
                put("status", 0)
                put("error", err.message ?: "Network error")
            }
        }
    }

    private fun verificationRequiredJson(extensionId: String): JsonObject {
        val url = pendingChallenges[extensionId]?.url.orEmpty()
        return buildJsonObject {
            put("ok", false)
            put("status", 428)
            put("needsVerification", true)
            put("error", "VERIFY_REQUIRED")
            put("auth_url", url)
            put("open_auth_url", url)
        }
    }

    // ---- OAuth / auth.* & credentials.* ----

    fun authCall(extensionId: String, action: String, args: JsonArray): JsonElement {
        val auth = loadAuthMap(extensionId)
        val first = args.getOrNull(0)
        return when (action) {
            "getAuthCode" -> auth["code"] ?: JsonNull
            "getTokens" -> buildJsonObject {
                put("access_token", (auth["access_token"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                put("refresh_token", (auth["refresh_token"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                put("expires_at", auth["expires_at"] ?: JsonNull)
            }
            "isAuthenticated" -> {
                val tok = (auth["access_token"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val exp = (auth["expires_at"] as? JsonPrimitive)?.longOrNull
                JsonPrimitive(tok.isNotBlank() && (exp == null || exp > System.currentTimeMillis()))
            }
            "clearAuth" -> {
                auth.clear()
                saveAuthMap(extensionId, auth)
                JsonPrimitive(true)
            }
            "setAuthCode" -> {
                when (first) {
                    is JsonPrimitive -> auth["code"] = first
                    is JsonObject -> first.forEach { (k, v) -> auth[k] = v }
                    else -> Unit
                }
                saveAuthMap(extensionId, auth)
                JsonPrimitive(true)
            }
            "generatePKCE" -> {
                val len = (first as? JsonPrimitive)?.longValOrNull()?.toInt()?.coerceIn(43, 128) ?: 64
                val verifier = randomBase64Url(96).take(len)
                val challenge = base64UrlNoPad(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.UTF_8)))
                val pkce = buildJsonObject {
                    put("verifier", verifier)
                    put("challenge", challenge)
                    put("method", "S256")
                }
                auth["pkce"] = pkce
                saveAuthMap(extensionId, auth)
                pkce
            }
            "getPKCE" -> (auth["pkce"] as? JsonObject) ?: JsonObject(emptyMap())
            "openAuthUrl", "startOAuthWithPKCE" -> {
                val withPkce = action == "startOAuthWithPKCE"
                val cfg = when (first) {
                    is JsonObject -> first
                    else -> buildJsonObject {
                        if (first != null) put("authUrl", first)
                        args.getOrNull(1)?.let { put("redirectUri", it) }
                    }
                }
                val rawAuthUrl = cfg.str("authUrl").orEmpty()
                val redirectUri = cfg.str("redirectUri").orEmpty()
                val state = randomBase64Url(24)
                val builder = rawAuthUrl.toHttpUrlOrNull()?.newBuilder()
                    ?: return buildJsonObject { put("success", false); put("error", "Invalid authUrl") }
                builder.setQueryParameter("state", state)
                if (withPkce) {
                    val verifier = randomBase64Url(96).take(64)
                    val challenge = base64UrlNoPad(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.UTF_8)))
                    auth["pkce"] = buildJsonObject {
                        put("verifier", verifier)
                        put("challenge", challenge)
                        put("method", "S256")
                    }
                    saveAuthMap(extensionId, auth)
                    cfg.str("clientId")?.let { builder.setQueryParameter("client_id", it) }
                    if (redirectUri.isNotEmpty()) builder.setQueryParameter("redirect_uri", redirectUri)
                    builder.setQueryParameter("response_type", "code")
                    val scopeStr = cfg.str("scope")
                        ?: (cfg["scopes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(" ")
                    if (!scopeStr.isNullOrBlank()) builder.setQueryParameter("scope", scopeStr)
                    builder.setQueryParameter("code_challenge", challenge)
                    builder.setQueryParameter("code_challenge_method", "S256")
                    (cfg["extraParams"] as? JsonObject)?.forEach { (k, v) ->
                        (v as? JsonPrimitive)?.contentOrNull?.let { builder.setQueryParameter(k, it) }
                    }
                }
                val openUrl = builder.build().toString()
                registerPendingAuthPage(extensionId, openUrl, redirectUri, state)
                buildJsonObject {
                    put("success", true)
                    put("open_auth_url", openUrl)
                    put("message", "Sign in on the page opened by UMtify.")
                }
            }
            "exchangeCodeWithPKCE" -> {
                val cfg = (first as? JsonObject) ?: JsonObject(emptyMap())
                val code = cfg.str("code") ?: (auth["code"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val verifier = ((auth["pkce"] as? JsonObject)?.str("verifier")).orEmpty()
                val clientId = cfg.str("clientId").orEmpty()
                val tokenUrl = cfg.str("tokenUrl").orEmpty()
                val formPairs = linkedMapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to clientId,
                    "code" to code,
                    "code_verifier" to verifier,
                )
                cfg.str("redirectUri")?.let { formPairs["redirect_uri"] = it }
                (cfg["extraParams"] as? JsonObject)?.forEach { (k, v) ->
                    (v as? JsonPrimitive)?.contentOrNull?.let { formPairs[k] = it }
                }
                val encodedBody = formPairs.entries.joinToString("&") { (k, v) -> "${urlEnc(k)}=${urlEnc(v)}" }
                val req = Request.Builder()
                    .url(tokenUrl)
                    .post(encodedBody.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .build()
                val (respCode, respBody) = httpClientFor(extensionId).newCall(req).execute().use { r ->
                    r.code to (r.body?.string().orEmpty())
                }
                if (respCode !in 200..299) {
                    buildJsonObject { put("success", false); put("error", "OAuth exchange returned HTTP $respCode") }
                } else {
                    val tokens = runCatching { MornyeJson.parseToJsonElement(respBody) as? JsonObject }.getOrNull()
                    if (tokens != null) {
                        tokens.forEach { (k, v) -> auth[k] = v }
                        val lifetime = (tokens["expires_in"] as? JsonPrimitive)?.longValOrNull() ?: 3600L
                        auth["expires_at"] = JsonPrimitive(System.currentTimeMillis() + lifetime * 1000L)
                        saveAuthMap(extensionId, auth)
                        buildJsonObject { put("success", true) }
                    } else {
                        buildJsonObject { put("success", false); put("error", "Invalid OAuth token response") }
                    }
                }
            }
            else -> JsonNull
        }
    }

    fun getCredential(extensionId: String, key: String): JsonElement? = loadCredentialsMap(extensionId)[key]

    fun setCredential(extensionId: String, key: String, value: JsonElement) {
        val map = loadCredentialsMap(extensionId).toMutableMap()
        map[key] = value
        saveCredentialsMap(extensionId, map)
    }

    fun removeCredential(extensionId: String, key: String) {
        val map = loadCredentialsMap(extensionId).toMutableMap()
        map.remove(key)
        saveCredentialsMap(extensionId, map)
    }

    private fun loadAuthMap(extensionId: String): MutableMap<String, JsonElement> {
        return authRecords.getOrPut(extensionId) {
            if (!::prefs.isInitialized) mutableMapOf()
            else {
                val raw = prefs.getString("auth_$extensionId", null)
                val obj = raw?.let { runCatching { MornyeJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                obj?.toMutableMap() ?: mutableMapOf()
            }
        }
    }

    private fun saveAuthMap(extensionId: String, map: Map<String, JsonElement>) {
        if (!::prefs.isInitialized) return
        prefs.edit().putString("auth_$extensionId", JsonObject(map).toString()).apply()
    }

    private fun loadCredentialsMap(extensionId: String): Map<String, JsonElement> {
        if (!::prefs.isInitialized) return emptyMap()
        val raw = prefs.getString("creds_$extensionId", null) ?: return emptyMap()
        return runCatching { MornyeJson.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: emptyMap()
    }

    private fun saveCredentialsMap(extensionId: String, map: Map<String, JsonElement>) {
        if (!::prefs.isInitialized) return
        prefs.edit().putString("creds_$extensionId", JsonObject(map).toString()).apply()
    }

    // ---- Helpers ----

    private fun buildEndpointUrl(baseUrl: String, path: String): String {
        if (path.startsWith("https://", ignoreCase = true) || path.startsWith("http://", ignoreCase = true)) {
            return path
        }
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = path.trimStart('/')
        return "$cleanBase/$cleanPath"
    }

    private fun resolveCallbackTarget(expectedRaw: String, actualRaw: String): URI? {
        if (expectedRaw.isBlank()) return null
        val expected = runCatching { URI(expectedRaw) }.getOrNull() ?: return null
        val actual = runCatching { URI(actualRaw) }.getOrNull() ?: return null
        fun sameBase(a: URI, b: URI): Boolean =
            a.scheme.equals(b.scheme, ignoreCase = true) &&
                (a.authority ?: "").equals(b.authority ?: "", ignoreCase = true) &&
                (a.path ?: "").trimEnd('/') == (b.path ?: "").trimEnd('/')
        if (sameBase(expected, actual)) return actual
        val wrapped = queryParam(actual, "cb")?.let { runCatching { URI(it) }.getOrNull() } ?: return null
        val hasGrant = !queryParam(wrapped, "grant").isNullOrBlank() || !queryParam(wrapped, "code").isNullOrBlank()
        return if (sameBase(expected, wrapped) && hasGrant) wrapped else null
    }

    private fun queryParam(uri: URI, key: String): String? {
        val q = uri.rawQuery ?: return null
        for (part in q.split('&')) {
            val eq = part.indexOf('=')
            val k = if (eq >= 0) part.substring(0, eq) else part
            if (urlDec(k) == key) {
                return if (eq >= 0) urlDec(part.substring(eq + 1)) else ""
            }
        }
        return null
    }

    private fun urlEnc(v: String): String = URLEncoder.encode(v, "UTF-8")
    private fun urlDec(v: String): String = java.net.URLDecoder.decode(v, "UTF-8")

    private fun parseExpiryMs(el: JsonElement): Long? {
        val prim = el as? JsonPrimitive ?: return null
        if (prim.isString) {
            return runCatching { Instant.parse(prim.content).toEpochMilli() }.getOrNull()
        }
        val num = prim.doubleOrNull ?: return null
        return if (kotlin.math.abs(num) < 1e11) (num * 1000.0).toLong() else num.toLong()
    }

    private fun JsonPrimitive.longValOrNull(): Long? = longOrNull ?: doubleOrNull?.toLong()

    private fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun randomBase64Url(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        rng.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    private fun base64UrlNoPad(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    class PersistentCookieJar(private val extensionId: String) : CookieJar {
        private val lock = Any()
        private var loaded = false
        private val cookies = ArrayList<StoredCookie>()

        private fun ensureLoaded() {
            if (loaded) return
            loaded = true
            if (!::prefs.isInitialized) return
            val raw = prefs.getString("cookies_$extensionId", null) ?: return
            val list = runCatching {
                MornyeJson.decodeFromString(ListSerializer(StoredCookie.serializer()), raw)
            }.getOrDefault(emptyList())
            val now = System.currentTimeMillis()
            cookies.addAll(list.filter { it.expiresAt > now })
        }

        private fun flush() {
            if (!::prefs.isInitialized) return
            val now = System.currentTimeMillis()
            val persistent = cookies.filter { it.expiresAt > now && it.expiresAt != Long.MAX_VALUE }
            prefs.edit()
                .putString("cookies_$extensionId", MornyeJson.encodeToString(ListSerializer(StoredCookie.serializer()), persistent))
                .apply()
        }

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            synchronized(lock) {
                ensureLoaded()
                val now = System.currentTimeMillis()
                for (c in cookies) {
                    this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                    if (c.expiresAt > now) {
                        this.cookies.add(StoredCookie.from(c))
                    }
                }
                flush()
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            synchronized(lock) {
                ensureLoaded()
                val now = System.currentTimeMillis()
                val expiredRemoved = cookies.removeAll { it.expiresAt <= now }
                if (expiredRemoved) flush()
                return cookies.map { it.toOkHttpCookie() }.filter { it.matches(url) }
            }
        }

        fun hasAnyCookies(): Boolean = synchronized(lock) {
            ensureLoaded()
            cookies.isNotEmpty()
        }

        fun clear() = synchronized(lock) {
            cookies.clear()
            loaded = true
            if (::prefs.isInitialized) {
                prefs.edit().remove("cookies_$extensionId").apply()
            }
        }
    }
}
