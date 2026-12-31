package com.music.bitchord

import com.music.bitchord.extensions.BasicHttp
import com.music.bitchord.extensions.HttpRequest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Script HTTP (2026-12-26): redirect following with per-hop policy
 * re-validation, and a Range-aware body cap so a probe against a
 * Range-ignoring CDN returns the requested head instead of dying
 * on the 5 MB cap (status 0, provider cooldown). Production host
 * policy is SafeNet's private-address refusal; tests inject a
 * no-op host check and a plain client for loopback servers.
 */
class BasicHttpTest {

    private lateinit var server: MockWebServer

    private val plainClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun send(
        request: HttpRequest,
        validateRedirect: (String) -> String? = { null },
    ) = BasicHttp.send(
        request, "UMtify-Test",
        client = plainClient,
        validateRedirect = validateRedirect,
        checkHost = {},
    )

    /** Synthetic transport: records requests, answers from [handler]. */
    private fun fakeTransport(
        seen: MutableList<Request>,
        handler: (Request) -> Response,
    ): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(
            Interceptor { chain ->
                val request = chain.request()
                synchronized(seen) { seen += request }
                handler(request)
            },
        )
        .build()

    private fun fakeResponse(
        request: Request,
        code: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
    ): Response {
        val builder = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .body(body.toResponseBody())
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder.build()
    }

    private fun sendFake(
        request: HttpRequest,
        client: OkHttpClient,
        validateRedirect: (String) -> String? = { null },
    ) = BasicHttp.send(
        request, "UMtify-Test",
        client = client,
        validateRedirect = validateRedirect,
        checkHost = {},
    )

    // ---- Range cap arithmetic ------------------------------------------

    @Test
    fun `range cap only for closed ranges that are safe to truncate`() {
        assertEquals(42, BasicHttp.rangeCap("bytes=0-41", 200))
        assertEquals(42, BasicHttp.rangeCap("bytes=100-141", 206))
        // Non-zero start the server ignored (200): the head is not
        // the requested slice, so no truncation.
        assertNull(BasicHttp.rangeCap("bytes=100-141", 200))
        assertNull(BasicHttp.rangeCap("bytes=0-", 200))
        assertNull(BasicHttp.rangeCap("bytes=-500", 206))
        assertNull(BasicHttp.rangeCap("bytes=0-41,100-141", 206))
        assertNull(BasicHttp.rangeCap("bytes=41-0", 206))
        assertNull(BasicHttp.rangeCap(null, 200))
        assertNull(BasicHttp.rangeCap("nonsense", 200))
        // Wanted larger than the whole body cap: not a probe.
        assertNull(
            BasicHttp.rangeCap(
                "bytes=0-${BasicHttp.MAX_BODY}", 200,
            ),
        )
    }

    // ---- Redirects over a real server ----------------------------------

    @Test
    fun `relative redirect is followed`() {
        server.enqueue(
            MockResponse().setResponseCode(302)
                .setHeader("Location", "/final"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("done"))
        val response = send(HttpRequest(server.url("/start").toString()))
        assertEquals(200, response.status)
        assertEquals("done", response.body)
        assertEquals("/start", server.takeRequest().path)
        assertEquals("/final", server.takeRequest().path)
    }

    @Test
    fun `redirect method semantics match http`() {
        // 302 POST -> GET, body dropped.
        server.enqueue(
            MockResponse().setResponseCode(302)
                .setHeader("Location", "/a"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("a"))
        send(
            HttpRequest(
                server.url("/start").toString(),
                method = "POST", body = "x=1",
            ),
        )
        server.takeRequest()
        val after302 = server.takeRequest()
        assertEquals("GET", after302.method)
        assertEquals(0L, after302.bodySize)

        // 307 POST keeps method and body.
        server.enqueue(
            MockResponse().setResponseCode(307)
                .setHeader("Location", "/b"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("b"))
        send(
            HttpRequest(
                server.url("/start").toString(),
                method = "POST", body = "x=1",
            ),
        )
        server.takeRequest()
        val after307 = server.takeRequest()
        assertEquals("POST", after307.method)
        assertEquals("x=1", after307.body.readUtf8())

        // 303 PUT -> GET.
        server.enqueue(
            MockResponse().setResponseCode(303)
                .setHeader("Location", "/c"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("c"))
        send(
            HttpRequest(
                server.url("/start").toString(),
                method = "PUT", body = "x=1",
            ),
        )
        server.takeRequest()
        assertEquals("GET", server.takeRequest().method)

        // HEAD stays HEAD across 302.
        server.enqueue(
            MockResponse().setResponseCode(302)
                .setHeader("Location", "/d"),
        )
        server.enqueue(MockResponse().setResponseCode(200))
        send(
            HttpRequest(
                server.url("/start").toString(), method = "HEAD",
            ),
        )
        server.takeRequest()
        assertEquals("HEAD", server.takeRequest().method)
    }

    @Test
    fun `non-followed statuses return as-is`() {
        server.enqueue(MockResponse().setResponseCode(304))
        assertEquals(
            304, send(HttpRequest(server.url("/a").toString())).status,
        )
        // Redirect code without a Location is the answer.
        server.enqueue(MockResponse().setResponseCode(302).setBody("here"))
        val noLocation = send(HttpRequest(server.url("/b").toString()))
        assertEquals(302, noLocation.status)
        assertEquals("here", noLocation.body)
    }

    @Test
    fun `redirect loop stops at the hop cap`() {
        repeat(BasicHttp.MAX_REDIRECTS + 1) {
            server.enqueue(
                MockResponse().setResponseCode(302)
                    .setHeader("Location", "/loop"),
            )
        }
        val failure = runCatching {
            send(HttpRequest(server.url("/loop").toString()))
        }
        assertTrue(failure.isFailure)
        assertTrue(
            failure.exceptionOrNull()?.message
                ?.contains("host-redirect") == true,
        )
    }

    @Test
    fun `one deadline covers all hops`() {
        server.enqueue(
            MockResponse().setResponseCode(302)
                .setHeader("Location", "/slow")
                .setHeadersDelay(600, TimeUnit.MILLISECONDS),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("late")
                .setHeadersDelay(600, TimeUnit.MILLISECONDS),
        )
        val failure = runCatching {
            send(
                HttpRequest(
                    server.url("/start").toString(), timeout = 1_000,
                ),
            )
        }
        assertTrue(failure.isFailure)
    }

    // ---- Redirect policy (synthetic transport) -------------------------

    @Test
    fun `https to http downgrade is refused`() {
        val seen = mutableListOf<Request>()
        val client = fakeTransport(seen) { request ->
            fakeResponse(
                request, 302,
                headers = mapOf(
                    "Location" to "http://cdn.example.com/track.flac",
                ),
            )
        }
        val failure = runCatching {
            sendFake(
                HttpRequest("https://api.example.com/start"), client,
            )
        }
        assertTrue(failure.isFailure)
        assertTrue(
            failure.exceptionOrNull()?.message
                ?.contains("downgrade") == true,
        )
        assertEquals(1, seen.size)
    }

    @Test
    fun `validator refusal stops the hop before it is requested`() {
        val seen = mutableListOf<Request>()
        val client = fakeTransport(seen) { request ->
            fakeResponse(
                request, 302,
                headers = mapOf(
                    "Location" to "https://evil.example.net/track.flac",
                ),
            )
        }
        val failure = runCatching {
            sendFake(
                HttpRequest("https://api.example.com/start"), client,
                validateRedirect = { url ->
                    if ("evil" in url) "host not allowlisted" else null
                },
            )
        }
        assertTrue(failure.isFailure)
        assertTrue(
            failure.exceptionOrNull()?.message
                ?.contains("host-redirect") == true,
        )
        assertEquals(1, seen.size)
    }

    @Test
    fun `credential redirect url is refused`() {
        val seen = mutableListOf<Request>()
        val client = fakeTransport(seen) { request ->
            fakeResponse(
                request, 302,
                headers = mapOf(
                    "Location" to
                        "https://user:pass@cdn.example.com/track.flac",
                ),
            )
        }
        val failure = runCatching {
            sendFake(
                HttpRequest("https://api.example.com/start"), client,
            )
        }
        assertTrue(failure.isFailure)
        assertEquals(1, seen.size)
    }

    @Test
    fun `credentials strip cross-origin and range survives`() {
        val seen = mutableListOf<Request>()
        val client = fakeTransport(seen) { request ->
            if (request.url.host == "api.example.com") {
                fakeResponse(
                    request, 302,
                    headers = mapOf(
                        "Location" to "https://cdn.example.net/track.flac",
                    ),
                )
            } else {
                fakeResponse(request, 206, body = "head")
            }
        }
        val response = sendFake(
            HttpRequest(
                "https://api.example.com/start",
                headers = mapOf(
                    "Authorization" to "Bearer secret",
                    "X-Api-Key" to "secret",
                    "Range" to "bytes=0-41",
                ),
            ),
            client,
        )
        assertEquals(206, response.status)
        assertEquals(2, seen.size)
        assertNull(seen[1].header("Authorization"))
        assertNull(seen[1].header("X-Api-Key"))
        assertEquals("bytes=0-41", seen[1].header("Range"))

        // Same-origin hops keep credentials.
        val seenSame = mutableListOf<Request>()
        val sameClient = fakeTransport(seenSame) { request ->
            if (request.url.encodedPath == "/start") {
                fakeResponse(
                    request, 302,
                    headers = mapOf("Location" to "/final"),
                )
            } else {
                fakeResponse(request, 200, body = "ok")
            }
        }
        sendFake(
            HttpRequest(
                "https://api.example.com/start",
                headers = mapOf("Authorization" to "Bearer secret"),
            ),
            sameClient,
        )
        assertEquals(
            "Bearer secret", seenSame[1].header("Authorization"),
        )
    }

    // ---- Transport retry (Qobuz proxy shape) ---------------------------

    @Test
    fun `get retries once on a transport reset`() {
        // SafeNet disables OkHttp's connection-failure retry, so a
        // stale pooled connection to an idle proxy read as status
        // 0 and Qobuz answered "proxy http error" on every track.
        val seen = mutableListOf<Request>()
        var attempts = 0
        val client = fakeTransport(seen) { request ->
            attempts += 1
            if (attempts == 1) {
                throw java.net.SocketException("Connection reset")
            }
            fakeResponse(request, 200, body = "ok")
        }
        val response = sendFake(
            HttpRequest("https://qbz-api.fly.dev/qobuz/search/tracks?q=x"),
            client,
        )
        assertEquals(200, response.status)
        assertEquals("ok", response.body)
        assertEquals(2, seen.size)
    }

    @Test
    fun `post and timeout never retry`() {
        val seenPost = mutableListOf<Request>()
        val postClient = fakeTransport(seenPost) {
            throw java.net.SocketException("Connection reset")
        }
        val postFailure = runCatching {
            sendFake(
                HttpRequest(
                    "https://api.example.com/submit",
                    method = "POST", body = "x=1",
                ),
                postClient,
            )
        }
        assertTrue(postFailure.isFailure)
        assertEquals(1, seenPost.size)

        val seenTimeout = mutableListOf<Request>()
        val timeoutClient = fakeTransport(seenTimeout) {
            throw java.net.SocketTimeoutException("timeout")
        }
        val timeoutFailure = runCatching {
            sendFake(
                HttpRequest("https://api.example.com/slow"),
                timeoutClient,
            )
        }
        assertTrue(timeoutFailure.isFailure)
        assertEquals(1, seenTimeout.size)
    }

    @Test
    fun `second transport failure throws`() {
        val seen = mutableListOf<Request>()
        val client = fakeTransport(seen) {
            throw java.net.SocketException("Connection reset")
        }
        val failure = runCatching {
            sendFake(
                HttpRequest("https://qbz-api.fly.dev/qobuz/search/tracks?q=x"),
                client,
            )
        }
        assertTrue(failure.isFailure)
        assertEquals(2, seen.size)
        assertTrue(
            BasicHttp.isRetryableTransport(
                java.net.SocketException("Connection reset"),
            ),
        )
        assertEquals(
            false,
            BasicHttp.isRetryableTransport(
                java.net.SocketTimeoutException("timeout"),
            ),
        )
        // DNS-dead name: a fresh connection resolves the same
        // NXDOMAIN; retrying only burns the failover budget.
        assertEquals(
            false,
            BasicHttp.isRetryableTransport(
                java.net.UnknownHostException(
                    "Unable to resolve host",
                ),
            ),
        )
        val seenDns = mutableListOf<Request>()
        val dnsClient = fakeTransport(seenDns) {
            throw java.net.UnknownHostException("Unable to resolve host")
        }
        val dnsFailure = runCatching {
            sendFake(
                HttpRequest("https://qbz-api.fly.dev/qobuz/search/tracks?q=x"),
                dnsClient,
            )
        }
        assertTrue(dnsFailure.isFailure)
        assertEquals(1, seenDns.size)
    }

    // ---- Range probe against a Range-ignoring CDN ----------------------

    @Test
    fun `range probe returns the head instead of dying on the cap`() {
        val big = "a".repeat(BasicHttp.MAX_BODY + 1024 * 1024)
        server.enqueue(MockResponse().setResponseCode(200).setBody(big))
        val response = send(
            HttpRequest(
                server.url("/track.flac").toString(),
                headers = mapOf("Range" to "bytes=0-41"),
            ),
        )
        assertEquals(200, response.status)
        assertEquals(42, response.body.length)
        // Original headers verbatim: the probe's size logic reads
        // the real content-length, not the truncated head's.
        assertEquals(
            big.length.toString(), response.headers["content-length"],
        )
    }

    @Test
    fun `honoured range keeps status and content-range`() {
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 100-141/6000000")
                .setBody("b".repeat(100_000)),
        )
        val response = send(
            HttpRequest(
                server.url("/track.flac").toString(),
                headers = mapOf("Range" to "bytes=100-141"),
            ),
        )
        assertEquals(206, response.status)
        assertEquals(42, response.body.length)
        assertEquals(
            "bytes 100-141/6000000", response.headers["content-range"],
        )
    }

    @Test
    fun `oversize without a truncatable range returns 413 not a throw`() {
        val big = "a".repeat(BasicHttp.MAX_BODY + 1024)
        // No Range at all.
        server.enqueue(MockResponse().setResponseCode(200).setBody(big))
        val plain = send(HttpRequest(server.url("/a").toString()))
        assertEquals(413, plain.status)
        assertTrue(plain.body.contains("host-oversize"))
        // Non-zero Range the server ignored: head is not the slice.
        server.enqueue(MockResponse().setResponseCode(200).setBody(big))
        val ignored = send(
            HttpRequest(
                server.url("/b").toString(),
                headers = mapOf("Range" to "bytes=100-141"),
            ),
        )
        assertEquals(413, ignored.status)
        // Open-ended Range is not a probe.
        server.enqueue(MockResponse().setResponseCode(200).setBody(big))
        val open = send(
            HttpRequest(
                server.url("/c").toString(),
                headers = mapOf("Range" to "bytes=0-"),
            ),
        )
        assertEquals(413, open.status)
        // Small bodies are untouched.
        server.enqueue(MockResponse().setResponseCode(200).setBody("small"))
        val small = send(HttpRequest(server.url("/d").toString()))
        assertEquals(200, small.status)
        assertEquals("small", small.body)
    }
}
