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
    fun http(extensionId: String, request: HttpRequest): HttpResponse = BasicHttp.send(request, userAgent(extensionId))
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
    fun openAuth(extensionId: String, request: AuthRequest): String = throw UnsupportedOperationException("auth pages are not supported here")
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
        val end = runCatching { URI(callback) }.getOrNull() ?: throw IllegalArgumentException("auth.open: not a URL: $callback")
        val scheme = end.scheme?.lowercase() ?: throw IllegalArgumentException("auth.open: the callback needs a scheme")
        require(scheme !in UNSAFE_SCHEMES) { "auth.open: a $scheme: callback is not allowed" }
        if (scheme == "https") require(!end.host.isNullOrEmpty() && !SpotifyHosts.isSpotify(end.host.lowercase())) { "auth.open: the callback must name a host that is not Spotify's" }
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
    private val METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
    private val FORBIDDEN_HEADERS = setOf("host", "content-length", "connection", "cookie", "transfer-encoding", "proxy-authorization", "upgrade")

    fun send(request: HttpRequest, userAgent: String, client: okhttp3.OkHttpClient = SafeNet.client): HttpResponse {
        val method = request.method.uppercase()
        require(method in METHODS) { "method $method is not allowed" }
        val url = request.url.toHttpUrlOrNull() ?: throw IllegalArgumentException("not a URL: ${request.url}")
        SafeNet.checkUrlHost(url.host)
        val timeout = request.timeout.coerceIn(1_000, 20_000).toLong()
        val headers = okhttp3.Headers.Builder().add("User-Agent", userAgent)
        var contentType: String? = null
        request.headers.forEach { (k, v) ->
            if (k.lowercase() in FORBIDDEN_HEADERS) return@forEach
            if (k.equals("Content-Type", true)) contentType = v
            headers.set(k, v)
        }
        val body = when {
            method == "GET" || method == "HEAD" -> null
            request.body != null -> request.body.toByteArray().toRequestBody((contentType ?: "application/x-www-form-urlencoded").toMediaTypeOrNull())
            method == "DELETE" -> null
            else -> ByteArray(0).toRequestBody(null)
        }
        val call = client.newBuilder()
            .connectTimeout(timeout, TimeUnit.MILLISECONDS)
            .readTimeout(timeout, TimeUnit.MILLISECONDS)
            .callTimeout(timeout * 2, TimeUnit.MILLISECONDS)
            .build()
            .newCall(okhttp3.Request.Builder().url(url).headers(headers.build()).method(method, body).build())
        call.execute().use { r ->
            val out = ByteArrayOutputStream()
            r.body.source().let { src ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BODY) throw IllegalStateException("response larger than ${MAX_BODY / 1024 / 1024} MB")
                }
            }
            val responseHeaders = r.headers.names().associate { it.lowercase() to r.headers.values(it).joinToString(", ") }
            return HttpResponse(r.code, responseHeaders, out.toString(Charsets.UTF_8.name()))
        }
    }
}
