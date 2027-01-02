/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/Host.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit

interface Host {
    /**
     * Script HTTP. [validateRedirect] re-checks every redirect hop
     * against the caller's policy (manifest allowlist, scheme,
     * private/Spotify hosts) and returns a refusal reason or null;
     * a hop must never escape the policy the first URL passed.
     */
    fun http(
        extensionId: String,
        request: HttpRequest,
        validateRedirect: (String) -> String? = { null },
    ): HttpResponse = BasicHttp.send(
        request, userAgent(extensionId), validateRedirect = validateRedirect,
    )
    fun log(extensionId: String, message: String)
    fun sleep(millis: Long) = Thread.sleep(millis)
    fun storage(extensionId: String): Storage
    fun setting(extensionId: String, key: String): String?
    fun metered(): Boolean = false
    fun nowPlaying(): String? = null
    fun locale(): String = java.util.Locale.getDefault().toLanguageTag()
    fun control(extensionId: String, action: String, argument: Long?): Boolean = false
    fun notify(extensionId: String, text: String) = log(extensionId, "notify: $text")
    fun refresh(extensionId: String, surface: String) {}
    fun postToPage(extensionId: String, json: String) {}
    suspend fun confirm(extensionId: String, text: String): Boolean = false
    /**
     * Website verification page (webview.auth), user-triggered
     * only: the runtime refuses it while a script loads. Blocks
     * the script thread until the declared callback URL arrives,
     * the user cancels, or the page times out; the script then
     * validates the callback and exchanges it for a session
     * itself. See [ExtensionAuthHost] for the isolation and
     * navigation policy.
     */
    fun openAuth(extensionId: String, request: AuthRequest): String =
        ExtensionAuthHost.open(extensionId, request)
    fun whenOnline(extensionId: String) {}
    fun attestation(): Attestation? = null
    fun userAgent(extensionId: String) = "UMtify-Extension/$API_VERSION ($extensionId)"
}

interface Storage {
    fun get(key: String): String?
    fun set(key: String, json: String)
    fun remove(key: String)
    fun size(): Int
}

class MemoryStorage : Storage {
    private val values = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun get(key: String) = values[key]
    override fun set(key: String, json: String) { values[key] = json }
    override fun remove(key: String) { values.remove(key) }
    override fun size() = values.entries.sumOf { it.key.length + it.value.length }
    fun snapshot(): Map<String, String> = values.toMap()
}

@Serializable
data class AuthRequest(val url: String, val callback: String, val hidden: Boolean = false) {
    fun checked(): AuthRequest {
        val start = runCatching { URI(url) }.getOrNull() ?: throw IllegalArgumentException("auth.open: not a URL: $url")
        require(start.scheme == "https" && !start.host.isNullOrEmpty()) { "auth.open: the url must be https" }
        require(!SpotifyHosts.isSpotify(start.host.lowercase())) { "auth.open: not on a Spotify address" }
        require(!AppSessionHosts.isAppSessionHost(start.host.lowercase())) { "auth.open: not on a Google/YouTube address" }
        val end = runCatching { URI(callback) }.getOrNull() ?: throw IllegalArgumentException("auth.open: not a URL: $callback")
        val scheme = end.scheme?.lowercase() ?: throw IllegalArgumentException("auth.open: the callback needs a scheme")
        require(scheme !in UNSAFE_SCHEMES) { "auth.open: a $scheme: callback is not allowed" }
        if (scheme == "https") require(!end.host.isNullOrEmpty() && !SpotifyHosts.isSpotify(end.host.lowercase()) && !AppSessionHosts.isAppSessionHost(end.host.lowercase())) { "auth.open: the callback must name a host that is not Spotify's or Google's" }
        else require(scheme.matches(Regex("[a-z][a-z0-9+.-]{1,40}"))) { "auth.open: the callback is https or a custom scheme" }
        require(url.length <= 8_192 && callback.length <= 1_024) { "auth.open: address too long" }
        return this
    }

    companion object {
        private val UNSAFE_SCHEMES = setOf("http", "javascript", "data", "file", "content", "intent", "about", "blob", "filesystem", "ws", "wss")
    }
}

@Serializable
data class HttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val timeout: Int = 15_000,
)

@Serializable
data class HttpResponse(val status: Int, val headers: Map<String, String>, val body: String)

object BasicHttp {
    const val MAX_BODY = 5 * 1024 * 1024
    const val MAX_REDIRECTS = 5
    // Slack past a Range probe's requested bytes before the read
    // stops. 64 KB let a trickling Range-ignoring CDN burn the
    // whole probe timeout delivering bytes that were then thrown
    // away; the requested head is what a probe judges, so a small
    // slack for one socket read is enough.
    internal const val RANGE_SLACK = 4 * 1024
    private val METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
    private val FORBIDDEN_HEADERS = setOf("host", "content-length", "connection", "cookie", "transfer-encoding", "proxy-authorization", "upgrade")
    private val CREDENTIAL_HEADER = Regex("(?i)(api[-_]?key|token|secret|password)")

    /**
     * Bytes a closed single Range asks for, when early-stop is safe:
     * the range fits the body cap and either starts at 0 (a CDN
     * ignoring Range streams the full file from byte 0, so the head
     * is the requested slice) or the server honoured it (206).
     * Open-ended, suffix, multi-range and malformed ranges are not
     * capped this way. Pure, for tests.
     */
    internal fun rangeCap(rangeHeader: String?, status: Int): Int? {
        val value = rangeHeader?.trim() ?: return null
        val match = Regex("(?i)bytes\\s*=\\s*(\\d+)\\s*-\\s*(\\d+)")
            .matchEntire(value) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        if (end < start) return null
        val wanted = end - start + 1
        if (wanted > MAX_BODY) return null
        if (start != 0L && status != 206) return null
        return wanted.toInt()
    }

    /**
     * Script HTTP with redirect following. Each hop is a fresh call
     * on a client derived from [client], so SafeNet's checked DNS
     * and host interceptor re-apply; [validateRedirect] re-checks
     * the hop against the manifest policy, https-to-http downgrade
     * is always refused, credential headers are stripped
     * cross-origin (Range survives: probes depend on it), and one
     * deadline covers all hops. A Range probe against a CDN that
     * ignores Range stops after the requested bytes instead of
     * dying on the body cap (which read as status 0 and cooled the
     * provider down); a non-Range body over the cap returns 413
     * instead of throwing, for the same reason.
     */
    /**
     * The timeout a request actually runs with. The floor is
     * 250 ms, not 1 s: a host-capped request near a hook deadline
     * must end when the cap says, not overshoot it by up to a
     * second of zombie thread eating the next hook's budget.
     */
    internal fun effectiveTimeoutMs(requestedMs: Int): Int =
        requestedMs.coerceIn(250, 20_000)

    /**
     * Whether a transport failure is worth one fresh-connection
     * retry: a reset/refused/TLS blip on an idempotent read.
     * Timeouts already spent the budget, a SafeNet policy refusal
     * must never be retried around, and a protocol error will
     * repeat identically. Pure, for tests.
     */
    internal fun isRetryableTransport(failure: Throwable): Boolean =
        failure is java.io.IOException &&
            failure !is java.net.SocketTimeoutException &&
            failure !is java.io.InterruptedIOException &&
            failure !is SafeNet.LocalAddress &&
            // A name that does not resolve (NXDOMAIN-dead proxy
            // host) will not resolve 200ms later on a fresh
            // connection; retrying only burns the hook budget
            // that a failover lane could spend. The circuit
            // breaker benches the host on this evidence.
            failure !is java.net.UnknownHostException &&
            failure !is java.net.ProtocolException

    fun send(
        request: HttpRequest,
        userAgent: String,
        client: okhttp3.OkHttpClient = SafeNet.client,
        validateRedirect: (String) -> String? = { null },
        // Host policy seam: production always SafeNet's private-
        // address refusal; tests inject a no-op for loopback
        // MockWebServer URLs the production check rightly refuses.
        checkHost: (String) -> Unit = SafeNet::checkUrlHost,
    ): HttpResponse {
        val startedMs = System.currentTimeMillis()
        return try {
            sendOnce(request, userAgent, client, validateRedirect, checkHost)
        } catch (failure: java.io.IOException) {
            // SafeNet's client disables OkHttp's connection-failure
            // retry, so one stale pooled connection (an idle
            // fly.dev proxy closing its side between tracks) read
            // as status 0 in the script and the provider answered
            // a bare "proxy http error" on every track — the Qobuz
            // shape. One retry on a fresh connection, inside the
            // original timeout, for idempotent reads only: a POST
            // may already have reached the server.
            val method = request.method.uppercase()
            val remainingMs = effectiveTimeoutMs(request.timeout) -
                (System.currentTimeMillis() - startedMs)
            if ((method != "GET" && method != "HEAD") ||
                !isRetryableTransport(failure) ||
                remainingMs < 500L
            ) {
                throw failure
            }
            sendOnce(
                request.copy(timeout = remainingMs.toInt()),
                userAgent, client, validateRedirect, checkHost,
            )
        }
    }

    private fun sendOnce(
        request: HttpRequest,
        userAgent: String,
        client: okhttp3.OkHttpClient,
        validateRedirect: (String) -> String?,
        checkHost: (String) -> Unit,
    ): HttpResponse {
        var method = request.method.uppercase()
        require(method in METHODS) { "method $method is not allowed" }
        var url = request.url.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("not a URL: ${request.url}")
        checkHost(url.host)
        val timeout = effectiveTimeoutMs(request.timeout).toLong()
        val deadlineMs = System.currentTimeMillis() + timeout
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = userAgent
        var contentType: String? = null
        request.headers.forEach { (k, v) ->
            if (k.lowercase() in FORBIDDEN_HEADERS) return@forEach
            if (k.equals("Content-Type", true)) contentType = v
            headers[k] = v
        }
        var bodyText: String? = request.body
        var hops = 0
        while (true) {
            val remaining = deadlineMs - System.currentTimeMillis()
            if (remaining <= 0) {
                throw IllegalStateException("host-timeout: http deadline exceeded")
            }
            val hopTimeout = minOf(timeout, remaining)
            val body = when {
                method == "GET" || method == "HEAD" -> null
                bodyText != null -> bodyText.toByteArray().toRequestBody(
                    (contentType ?: "application/x-www-form-urlencoded")
                        .toMediaTypeOrNull(),
                )
                method == "DELETE" -> null
                else -> ByteArray(0).toRequestBody(null)
            }
            val builder = okhttp3.Headers.Builder()
            headers.forEach { (k, v) -> builder.set(k, v) }
            val call = client.newBuilder()
                .connectTimeout(hopTimeout, TimeUnit.MILLISECONDS)
                .readTimeout(hopTimeout, TimeUnit.MILLISECONDS)
                .callTimeout(hopTimeout, TimeUnit.MILLISECONDS)
                .build()
                .newCall(
                    okhttp3.Request.Builder().url(url)
                        .headers(builder.build()).method(method, body).build(),
                )
            val response = call.execute()
            val location = response.header("Location")
            val isRedirect = response.code in setOf(301, 302, 303, 307, 308) &&
                !location.isNullOrBlank()
            if (!isRedirect) {
                response.use { r ->
                    val cap = rangeCap(
                        headers.entries.firstOrNull {
                            it.key.equals("Range", true)
                        }?.value,
                        r.code,
                    )
                    val out = ByteArrayOutputStream()
                    var oversize = false
                    r.body.source().let { src ->
                        val buf = ByteArray(16 * 1024)
                        val readLimit = cap?.plus(RANGE_SLACK) ?: MAX_BODY
                        while (true) {
                            val n = src.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > readLimit) {
                                if (cap == null) oversize = true
                                break
                            }
                        }
                    }
                    val responseHeaders = r.headers.names().associate {
                        it.lowercase() to r.headers.values(it).joinToString(", ")
                    }
                    if (oversize) {
                        return HttpResponse(
                            413,
                            responseHeaders,
                            "host-oversize: response larger than " +
                                "${MAX_BODY / 1024 / 1024} MB",
                        )
                    }
                    val bytes = out.toByteArray()
                    val kept = if (cap != null && bytes.size > cap) {
                        bytes.copyOf(cap)
                    } else {
                        bytes
                    }
                    return HttpResponse(
                        r.code,
                        responseHeaders,
                        kept.toString(Charsets.UTF_8),
                    )
                }
            }
            val next = url.resolve(location!!)
            response.close()
            if (next == null) {
                throw IllegalStateException(
                    "host-redirect: unparseable Location: $location",
                )
            }
            hops += 1
            if (hops > MAX_REDIRECTS) {
                throw IllegalStateException(
                    "host-redirect: more than $MAX_REDIRECTS redirects",
                )
            }
            if (next.username.isNotEmpty() || next.password.isNotEmpty()) {
                throw IllegalStateException(
                    "host-redirect: credentials in redirect URL refused",
                )
            }
            if (url.isHttps && !next.isHttps) {
                throw IllegalStateException(
                    "host-redirect: https to http downgrade refused " +
                        "for ${next.host}",
                )
            }
            checkHost(next.host)
            validateRedirect(next.toString())?.let { reason ->
                throw IllegalStateException("host-redirect: $reason")
            }
            val crossOrigin = next.scheme != url.scheme ||
                next.host != url.host || next.port != url.port
            if (crossOrigin) {
                headers.keys.removeAll { key ->
                    key.equals("Authorization", true) ||
                        CREDENTIAL_HEADER.containsMatchIn(key)
                }
            }
            when (response.code) {
                303 -> if (method != "HEAD") {
                    method = "GET"
                    bodyText = null
                    headers.keys.removeAll {
                        it.equals("Content-Type", true)
                    }
                    contentType = null
                }
                301, 302 -> if (method == "POST") {
                    method = "GET"
                    bodyText = null
                    headers.keys.removeAll {
                        it.equals("Content-Type", true)
                    }
                    contentType = null
                }
            }
            url = next
        }
    }
}
