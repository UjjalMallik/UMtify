/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/ExtensionMediaHttp.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.TimeUnit

class ExtensionMediaHttp(
    private val transport: Transport = DefaultTransport,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    fun interface Transport {
        @Throws(IOException::class)
        fun execute(request: Request, timeoutMs: Int, callTimeoutMs: Int): Response
    }

    class Opened(val response: Response, val url: HttpUrl, val redirects: Int, val elapsedMs: Long) : Closeable {
        override fun close() = response.close()
    }

    class Refused(message: String) : IOException(message)

    /**
     * [timeoutMs] bounds each connect/read stall; [callTimeoutMs] bounds the
     * whole call (DNS, connect, TLS, headers and body) so a slow-drip host
     * cannot hold a thread indefinitely. Zero derives twice [timeoutMs].
     * Each redirect hop is its own call with its own budget.
     */
    @Throws(IOException::class)
    fun open(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        fixed: Map<String, String> = emptyMap(),
        timeoutMs: Int = 15_000,
        callTimeoutMs: Int = 0,
    ): Opened {
        val callBudgetMs = if (callTimeoutMs > 0) callTimeoutMs else timeoutMs * 2
        val t0 = clock()
        var current = url.toHttpUrlOrNull() ?: throw refuse(null, "not an http(s) address")
        var sent = headers
        var hops = 0
        while (true) {
            checkHop(current)
            val request = Request.Builder().url(current).method(method, null).headers(build(sent, fixed)).build()
            val response = try {
                transport.execute(request, timeoutMs, callBudgetMs)
            } catch (e: IOException) {
                if (SafeNet.isRefusal(e)) log("media: refused ${SafeNet.redact(current)}: ${e.message}")
                throw e
            }
            val location = response.header("Location")
            if (response.code !in REDIRECTS || location == null) return Opened(response, current, hops, clock() - t0)
            response.close()
            if (hops >= MAX_REDIRECTS) throw refuse(current, "more than $MAX_REDIRECTS redirects")
            val next = current.resolve(location) ?: throw refuse(current, "bad redirect")
            if (current.isHttps && !next.isHttps) throw refuse(next, "redirect from https to http")
            if (!sameOrigin(current, next)) sent = emptyMap()
            hops++
            current = next
        }
    }

    private fun checkHop(url: HttpUrl) {
        if (url.scheme != "https" && url.scheme != "http") throw refuse(url, "not http(s)")
        if (SafeNet.isPrivateHost(url.host)) throw refuse(url, "${url.host} is a local address")
    }

    private fun refuse(url: HttpUrl?, why: String): Refused {
        log("media: refused ${url?.let(SafeNet::redact) ?: "an address"}: $why")
        return Refused(why)
    }

    companion object {
        const val MAX_REDIRECTS = 5
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean = a.host.equals(b.host, ignoreCase = true) && a.port == b.port

        internal fun build(headers: Map<String, String>, fixed: Map<String, String>): Headers {
            val b = Headers.Builder()
            headers.forEach { (k, v) -> b.set(k, v) }
            fixed.forEach { (k, v) -> b.set(k, v) }
            if (b.get("Accept-Encoding") == null) b.set("Accept-Encoding", "identity")
            return b.build()
        }

        val DefaultTransport = Transport { request, timeoutMs, callTimeoutMs ->
            SafeNet.client.newBuilder()
                .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .callTimeout(callTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
                .newCall(request).execute()
        }
    }
}
