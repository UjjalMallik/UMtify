/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/SafeNet.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

object SafeNet {
    fun isPrivateHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase()
        if (h.isEmpty()) return true
        // An encoded or otherwise non-canonical host is refused, never
        // decoded-and-trusted: percent-escapes in a host are how a
        // literal private address hides from a string check while a
        // lenient resolver still honours it. (A zone id on a link-local
        // IPv6 literal arrives percent-encoded too, and is refused by
        // the address check below either way.)
        if (h.any { it == '%' || it.isWhitespace() || it.isISOControl() }) {
            // Zone ids (fe80::1%eth0, fe80::1%25eth0) still get the
            // address verdict; anything else encoded is refused.
            val bare = h.removePrefix("[").removeSuffix("]")
            if (!bare.contains(':')) return true
            literal(bare)?.let { return isPrivateAddress(it) ?: true }
            return true
        }
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return true
        literal(h)?.let { return isPrivateAddress(it) ?: true }
        return false
    }

    fun literal(host: String): ByteArray? {
        val h = host.removePrefix("[").removeSuffix("]")
        if (h.contains(':')) return v6(h.substringBefore('%'))
        return v4(h)
    }

    private fun v4(h: String): ByteArray? {
        val parts = h.split('.')
        if (parts.size !in 1..4 || parts.any { it.isEmpty() }) return null
        val nums = parts.map { p ->
            val n = when {
                p.startsWith("0x") || p.startsWith("0X") -> p.substring(2).takeIf { it.isNotEmpty() && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }?.toLongOrNull(16)
                p.length > 1 && p.startsWith("0") -> p.takeIf { it.all { c -> c in '0'..'7' } }?.toLongOrNull(8)
                else -> p.takeIf { it.all { c -> c.isDigit() } }?.toLongOrNull()
            } ?: return null
            if (n < 0) return null
            n
        }
        val last = nums.last()
        val limit = 1L shl (8 * (5 - nums.size))
        if (last >= limit) return null
        if (nums.dropLast(1).any { it > 255 }) return null
        var value = last
        nums.dropLast(1).forEachIndexed { i, n -> value += n shl (8 * (3 - i)) }
        return ByteArray(4) { i -> (value shr (8 * (3 - i))).toByte() }
    }

    private fun v6(h: String): ByteArray? = try {
        InetAddress.getByName(h).address
    } catch (_: Exception) { null }

    fun isPrivateAddress(address: ByteArray): Boolean? {
        fun u(i: Int) = address[i].toInt() and 0xff
        if (address.size == 4) {
            val a = u(0); val b = u(1)
            return a == 0 || a == 10 || a == 127 || a >= 224 ||
                (a == 100 && b in 64..127) || (a == 169 && b == 254) || (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) || (a == 192 && b == 0 && u(2) == 0) || (a == 198 && b in 18..19) ||
                // Documentation ranges are not public media hosts either.
                (a == 192 && b == 0 && u(2) == 2) || (a == 198 && b == 51 && u(2) == 100) ||
                (a == 203 && b == 0 && u(2) == 113)
        }
        if (address.size != 16) return null
        if ((0..9).all { address[it].toInt() == 0 }) {
            val mapped = u(10) == 0xff && u(11) == 0xff
            val compat = u(10) == 0 && u(11) == 0
            if (mapped || compat) return isPrivateAddress(address.copyOfRange(12, 16))
        }
        val first = (u(0) shl 8) or u(1)
        if (first == 0x0064 && u(2) == 0xff && u(3) == 0x9b) return isPrivateAddress(address.copyOfRange(12, 16))
        if (first == 0x2002) return isPrivateAddress(address.copyOfRange(2, 6))
        return (first and 0xfe00) == 0xfc00 ||
            (first and 0xffc0) == 0xfe80 ||
            (first and 0xffc0) == 0xfec0 ||
            (first and 0xff00) == 0xff00 ||
            (first == 0x2001 && u(2) == 0x0d && u(3) == 0xb8) ||
            first == 0x0100 && (0..5).all { address[2 + it].toInt() == 0 }
    }

    class LocalAddress(message: String) : UnknownHostException(message)

    class CheckedDns(
        private val upstream: Dns = Dns.SYSTEM,
        /**
         * Hosts the user configured themselves (their WebDAV server,
         * their addon/module endpoint): a LAN address there is the
         * user's own choice, not an extension's. Exact-host only, as
         * supplied by the caller.
         */
        private val exemptHost: (String) -> Boolean = { false },
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (exemptHost(hostname)) return upstream.lookup(hostname)
            if (isPrivateHost(hostname)) throw LocalAddress("$hostname is a local address")
            val all = upstream.lookup(hostname)
            for (a in all) {
                if (a is Inet4Address || a is Inet6Address) {
                    if (isPrivateAddress(a.address) != false) throw LocalAddress("$hostname resolves to a local address")
                }
            }
            return all
        }
    }

    val SafeDns: Dns = CheckedDns()

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(SafeDns)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                checkUrlHost(chain.request().url.host)
                chain.proceed(chain.request())
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** Per-call state the redirect hops share through the request tag. */
    private class GuardState(val initialScheme: String, val initialExempt: Boolean)

    /**
     * [base] with the private-address guard on every hop, for media
     * fetches (playback, downloads, probes, manifest segments).
     *
     * Three checks, because each alone has a hole: [CheckedDns]
     * refuses a public name resolving to a private address (DNS
     * rebinding); the network interceptor refuses a private literal
     * host on any redirect hop and — load-bearing when [base] shares
     * a connection pool with an unguarded client — refuses a pooled
     * connection whose actual remote address is private, whatever
     * name it was opened for; and an https-to-http redirect downgrade
     * is refused so extension-supplied headers never leak onto a
     * plaintext hop.
     *
     * [exemptHost] names hosts the user configured themselves (their
     * WebDAV/addon/module endpoint may legitimately be on the LAN).
     * The exemption only applies when the call *started* at an exempt
     * host: a public or extension-supplied URL redirecting onto the
     * user's LAN server is refused like any other private target, so
     * the exemption cannot be borrowed by a redirect.
     */
    fun guardedClient(
        base: OkHttpClient,
        exemptHost: (String) -> Boolean = { false },
    ): OkHttpClient = base.newBuilder()
        .dns(CheckedDns(exemptHost = exemptHost))
        .addInterceptor { chain ->
            val request = chain.request()
            val tagged = request.newBuilder()
                .tag(
                    GuardState::class.java,
                    GuardState(request.url.scheme, exemptHost(request.url.host)),
                )
                .build()
            chain.proceed(tagged)
        }
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val state = request.tag(GuardState::class.java)
            val exempt = state?.initialExempt == true && exemptHost(request.url.host)
            if (!exempt) {
                checkUrlHost(request.url.host)
                val remote = chain.connection()?.route()?.socketAddress()?.address
                if (remote != null && isPrivateAddress(remote.address) != false) {
                    throw LocalAddress("${request.url.host} resolves to a local address")
                }
            }
            if (state != null && state.initialScheme == "https" && !request.url.isHttps) {
                throw LocalAddress("redirect from https to http refused for ${request.url.host}")
            }
            chain.proceed(request)
        }
        .build()

    fun checkUrlHost(host: String) {
        if (isPrivateHost(host)) throw LocalAddress("$host is a local address")
    }

    fun isRefusal(e: Throwable): Boolean {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth++ < 8) {
            if (t is LocalAddress) return true
            t = t.cause
        }
        return false
    }

    fun redact(url: HttpUrl): String =
        "${url.scheme}://${url.host}${if (url.port != HttpUrl.defaultPort(url.scheme)) ":${url.port}" else ""}${url.encodedPath}"
}
