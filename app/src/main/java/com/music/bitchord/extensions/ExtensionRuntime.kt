/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/kotlin/app/myspoti/extensions/ExtensionRuntime.kt, GPL-3.0.
 */
package com.music.bitchord.extensions

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.mozilla.javascript.Callable
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.LambdaFunction
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

open class ExtensionException(message: String, cause: Throwable? = null) : Exception(message, cause)

class ExtensionTimeout(message: String, cause: Throwable? = null) : ExtensionException(message, cause)

class ExtensionFault(message: String, cause: Throwable? = null) : ExtensionException(message, cause)

class ExtensionBusy(message: String) : ExtensionException(message)

class ExtensionRuntime(
    val manifest: Manifest,
    private val script: String,
    private val host: Host,
    grantedKeys: Set<String>,
    private val limits: Limits = Limits(),
    private val guard: SurfaceGuard = SurfaceGuard.app,
    private val raceChild: Boolean = false,
) : AutoCloseable {
    private val granted: Set<String> = Action.migrateGranted(grantedKeys)
    private val declared: Set<Action> = manifest.actionSet()

    fun has(a: Action): Boolean = a in declared && (a.key in granted || (a == Action.NETWORK && Action.NETWORK_ANY in granted))

    private val QUEUE_MS = 30_000L

    data class Limits(
        val loadMs: Long = 3_000,
        val compileMs: Long = 20_000,
        val requestsPerMinute: Int = 120,
        val confirmMs: Long = 120_000,
        val storageChars: Int = 512 * 1024,
        val attestSignsPerMinute: Int = 120,
        val attestEnrollsPerHour: Int = 5,
    )

    private val id = manifest.id
    private val thread: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ext-$id").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }
    private var scope: ScriptableObject? = null
    @Volatile private var deadline = Long.MAX_VALUE
    private val requestTimes = ArrayDeque<Long>()
    private val notifyTimes = ArrayDeque<Long>()
    private val attestSignTimes = ArrayDeque<Long>()
    private val attestEnrollTimes = ArrayDeque<Long>()
    @Volatile private var activePause: Pause? = null
    @Volatile private var loading = false

    @Volatile var lastError: String? = null
        private set

    fun start() {
        val (prelude, main) = run(limits.compileMs) { cx ->
            cx.compileString(PRELUDE, "prelude.js", 1, null) to cx.compileString(script, manifest.main, 1, null)
        }
        run(limits.loadMs) { cx ->
            val s = cx.initSafeStandardObjects(null, false)
            ScriptableObject.putProperty(s, "__host", hostObject(cx, s))
            prelude.exec(cx, s)
            scope = s
            // Sign-in pages are user-triggered only; a page opened
            // while the script loads is by definition unprompted.
            loading = true
            try {
                main.exec(cx, s)
            } finally {
                loading = false
            }
            null
        }
    }

    fun provides(hook: Hook): Boolean = hook.free || (hook.action?.let(::has) ?: Action.BLOCKS.any(::has))

    fun call(hook: Hook, inputJson: String, timeoutMs: Long): String? {
        faulted?.let { throw ExtensionFault("turned off: $it") }
        if (!provides(hook)) return null
        if (hook.drawn && guard.suspended) return null
        // A hook call still queued when its own budget expires is
        // dropped before dispatch, not run late: a cancelled/stale
        // search (next-track prefetch, a skipped track's audio hook)
        // used to sit in this single thread's queue for timeout+30s
        // and then execute anyway, holding the thread the current
        // track's download hook was waiting for.
        // Queue time counts toward the call's timeout: waiting up
        // to timeoutMs in the single JS thread's queue and then
        // executing for another timeoutMs doubled every hook
        // budget and held Stage 2 past its deadline with no
        // network moving. One deadline, from submit.
        val out = run(
            timeoutMs, maxQueueMs = timeoutMs, queueCountsTowardTimeout = true,
        ) { cx -> dispatch(cx, "hook", hook.key, inputJson) }
        if (out != null) checkMedia(hook, out)
        return out
    }

    @Volatile var faulted: String? = null
        private set

    private fun checkMedia(hook: Hook, json: String) {
        val images = hook.action in Action.BLOCKS
        val sources = hook == Hook.AUDIO_SOURCE || hook == Hook.DOWNLOAD_SOURCE
        if (!images && !sources) return
        if (sources && manifest.media == null) return
        val tree = runCatching { ExtJson.parseToJsonElement(json) }.getOrNull() ?: return
        val allowed = manifest.hosts() + manifest.mediaHosts().orEmpty()
        val any = Action.NETWORK_ANY in granted && "*" in manifest.hosts() && Action.NETWORK in declared
        fun verify(url: String) {
            val h = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return
            if (any || allowed.any { it != "*" && hostMatches(it, h) }) return
            fail("${hook.key}: $h is not one of the hosts this extension declared (network hosts, or media.hosts in the manifest)", null)
        }
        // Every key spelling the hook parsers accept for a media
        // URL, not only "url": a streamUrl to an undeclared host
        // bypassed the media.hosts allowlist entirely.
        val urlKeys = setOf(
            "url", "image", "streamUrl", "stream_url", "streamURL",
            "audioUrl", "downloadUrl",
        )
        fun walk(e: kotlinx.serialization.json.JsonElement, key: String?) {
            when (e) {
                is JsonObject -> e.forEach { (k, v) -> if (k != "headers") walk(v, k) }
                is JsonArray -> e.forEach { walk(it, key) }
                is JsonPrimitive -> if (e.isString) when {
                    key in urlKeys -> if (e.content.startsWith("http", ignoreCase = true)) verify(e.content)
                    key == "manifest" && sources -> {
                        // Base64 MPD (data: wrapper tolerated): every
                        // resolved reference — BaseURL chain, segment
                        // templates, SegmentURL, Location — is held
                        // to the declared hosts. A manifest that is
                        // itself a URL is verified as one (and refused
                        // later by the parser's base64 contract).
                        val mpd = DashManifest.decodeBase64(e.content)
                        if (mpd != null) {
                            runCatching { DashManifest.resolvedReferences(hook.key, mpd) }
                                .getOrDefault(emptyList())
                                .forEach(::verify)
                        } else if (e.content.startsWith("http", ignoreCase = true)) {
                            verify(e.content)
                        }
                    }
                }
            }
        }
        walk(tree, null)
    }

    private val listening: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun listens(event: String): Boolean = event in listening && EVENTS[event]?.let(::has) == true

    fun emit(event: String, inputJson: String, timeoutMs: Long = 3_000) {
        if (faulted != null) return
        if (EVENTS[event]?.let(::has) != true) return
        runCatching { run(timeoutMs, quietWhileQueued = true) { cx -> dispatch(cx, "event", event, inputJson) } }
    }

    val closed: Boolean get() = thread.isShutdown

    override fun close() {
        thread.shutdownNow()
        pool?.shutdownNow()
    }

    private fun dispatch(cx: Context, kind: String, name: String, input: String): String? {
        val s = scope ?: throw ExtensionException("not started")
        val fn = ScriptableObject.getProperty(s, "__dispatch") as Callable
        val out = fn.call(cx, s, s, arrayOf(kind, name, input))
        return if (out == null || out is Undefined) null else Context.toString(out)
    }

    private fun <T> run(
        timeoutMs: Long,
        quietWhileQueued: Boolean = false,
        maxQueueMs: Long = timeoutMs + QUEUE_MS,
        queueCountsTowardTimeout: Boolean = false,
        block: (Context) -> T,
    ): T {
        val pause = Pause()
        val began = AtomicLong(0)
        val submittedAt = System.nanoTime()
        val task = thread.submit<T> {
            began.set(System.nanoTime())
            activePause = pause
            deadline = (if (queueCountsTowardTimeout) submittedAt else System.nanoTime()) +
                TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            try {
                val out = FACTORY.call { cx -> block(cx) }
                // A success clears any stale error (e.g. an old
                // prefetch timeout) so the detail sheet stops
                // showing it as current health.
                lastError = null
                out
            } catch (e: TimeLimit) {
                throw e
            } catch (e: Error) {
                throw ExtensionFault(
                    when (e) {
                        is OutOfMemoryError -> "ran out of memory"
                        is StackOverflowError -> "overflowed the stack"
                        else -> "crashed the sandbox (${e.javaClass.simpleName})"
                    },
                    e,
                )
            } finally {
                deadline = Long.MAX_VALUE
                activePause = null
            }
        }
        val queued = System.nanoTime()
        return try {
            while (began.get() == 0L) {
                val waited = System.nanoTime() - queued
                if (quietWhileQueued && waited > TimeUnit.MILLISECONDS.toNanos(timeoutMs)) {
                    task.cancel(false)
                    if (began.get() == 0L) throw ExtensionException("dropped: the extension was busy")
                    break
                }
                if (waited > TimeUnit.MILLISECONDS.toNanos(maxQueueMs)) {
                    task.cancel(false)
                    if (began.get() == 0L) throw ExtensionBusy("busy with earlier calls: not run")
                    break
                }
                try { return task.get(10, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { }
            }
            await(
                task, timeoutMs,
                if (queueCountsTowardTimeout) submittedAt else began.get(),
                pause,
            )
        } catch (e: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: TimeoutException) {
            task.cancel(true)
            fail("took longer than $timeoutMs ms", e, timeout = true)
        } catch (e: java.util.concurrent.ExecutionException) {
            val c = e.cause
            when (c) {
                is TimeLimit -> fail("took longer than $timeoutMs ms", c, timeout = true)
                is ExtensionFault -> {
                    faulted = c.message
                    fail(c.message ?: "crashed", c, fault = true)
                }
                is RhinoException -> fail("${c.details()} (${c.sourceName()}:${c.lineNumber()})", c)
                is ExtensionException -> fail(c.message ?: "failed", c)
                else -> fail(c?.toString() ?: "failed", c)
            }
        }
    }

    private fun <T> await(task: java.util.concurrent.Future<T>, timeoutMs: Long, started: Long, pause: Pause): T {
        while (true) {
            val left = TimeUnit.MILLISECONDS.toNanos(timeoutMs + 500) + pause.nanos() - (System.nanoTime() - started)
            if (left <= 0) throw TimeoutException()
            try { return task.get(left, TimeUnit.NANOSECONDS) } catch (_: TimeoutException) { }
        }
    }

    private fun fail(message: String, cause: Throwable?, timeout: Boolean = false, fault: Boolean = false): Nothing {
        if (closed) throw ExtensionException("stopped", cause)
        lastError = message
        host.log(id, if (fault) "turned off: $message" else "failed: $message")
        throw if (fault) ExtensionFault(message, cause) else if (timeout) ExtensionTimeout(message, cause) else ExtensionException(message, cause)
    }

    private fun hostObject(cx: Context, s: Scriptable): Scriptable {
        val o = cx.newObject(s)
        fun def(name: String, length: Int, fn: (Array<Any?>) -> Any?) =
            ScriptableObject.putProperty(o, name, LambdaFunction(s, name, length) { _, _, _, args -> fn(args) ?: Undefined.instance })
        fun str(args: Array<Any?>, i: Int): String = args.getOrNull(i)?.takeUnless { it is Undefined }?.let { Context.toString(it) }.orEmpty()

        def("info", 0) {
            // Attestation is reported only when the host can
            // actually make hardware-backed keys; granted-but-
            // unbacked used to read true while every attest call
            // threw.
            ExtJson.encodeToString(
                Info.serializer(),
                Info(
                    manifest.id, manifest.name, manifest.version,
                    has(Action.ATTEST) && host.attestation() != null,
                ),
            )
        }
        def("locale", 0) { runCatching { host.locale() }.getOrNull()?.takeIf { it.isNotBlank() } ?: java.util.Locale.getDefault().toLanguageTag() }
        def("mayProvide", 1) { a ->
            val key = str(a, 0)
            val hook = Hook.of(key) ?: throw error("unknown hook \"$key\"")
            val action = hook.action
            if (hook.free) return@def null
            if (action == null) {
                if (Action.BLOCKS.none { it in declared }) throw error("provide(\"tap\") needs a blocks action")
            } else if (action !in declared) throw error("provide(\"$key\") needs the ${action.key} action in the manifest")
            null
        }
        def("mayListen", 1) { a ->
            val event = str(a, 0)
            val action = EVENTS[event] ?: throw error("unknown event \"$event\"")
            if (action !in declared) throw error("on(\"$event\") needs the ${action.key} action")
            listening += event
            null
        }
        def("http", 1) { a -> http(str(a, 0)) }
        def("httpAll", 1) { a -> httpAll(str(a, 0)) }
        def("sourceRace", 3) { a -> sourceRace(str(a, 0), str(a, 1), str(a, 2)) }
        def("storageGet", 1) { a -> need(Action.STORAGE); host.storage(id).get(str(a, 0)) }
        def("storageSet", 2) { a ->
            need(Action.STORAGE)
            val store = host.storage(id)
            val key = str(a, 0)
            val value = str(a, 1)
            val after = store.size() - (store.get(key)?.let { it.length + key.length } ?: 0) + key.length + value.length
            if (after > limits.storageChars) throw error("storage full (${limits.storageChars / 1024} KB)")
            store.set(key, value)
            null
        }
        def("storageRemove", 1) { a -> need(Action.STORAGE); host.storage(id).remove(str(a, 0)); null }
        def("setting", 1) { a ->
            val key = str(a, 0)
            val st = manifest.settings.firstOrNull { it.key == key }
            if (st == null) host.setting(id, key) else st.value({ host.setting(id, it) }, st.splitsByNetwork && host.metered())
        }
        def("nowPlaying", 0) { need(Action.PLAYBACK_EVENTS); host.nowPlaying() }
        def("control", 2) { a ->
            need(Action.PLAYBACK_CONTROL)
            val action = str(a, 0)
            if (action !in CONTROLS) throw error("unknown player action \"$action\"")
            val arg = (a.getOrNull(1) as? Number)?.toLong()?.takeIf { it >= 0 }
            host.control(id, action, arg)
        }
        def("notify", 1) { a ->
            need(Action.NOTIFY)
            if (!allowRequest(notifyTimes, MAX_NOTIFY_PER_HOUR, 3_600_000L)) throw error("notify: at most $MAX_NOTIFY_PER_HOUR messages an hour")
            host.notify(id, str(a, 0).take(200)); null
        }
        def("refresh", 1) { a ->
            val surface = Surface.entries.firstOrNull { it.key == str(a, 0) || it.key.substringBefore('.') == str(a, 0) }
                ?: throw error("ui.refresh: unknown place \"${str(a, 0)}\"")
            need(surface.action)
            host.refresh(id, surface.key.substringBefore('.'))
            null
        }
        def("pagePost", 1) { a ->
            need(Action.WEBVIEW_PAGE)
            val json = str(a, 0)
            if (json.length > MAX_PAGE_MESSAGE) throw error("page.post: message over ${MAX_PAGE_MESSAGE / 1024} KB")
            if (!guard.suspended) host.postToPage(id, json)
            null
        }
        def("authOpen", 2) { a ->
            need(Action.WEBVIEW_AUTH)
            if (loading) throw error(
                "auth.open: website sign-in is not supported; " +
                    "UMtify keeps login-free extensions only",
            )
            val request = try { AuthRequest(str(a, 0), str(a, 1), hidden = a.getOrNull(2) == true).checked() } catch (e: IllegalArgumentException) { throw error(e.message ?: "auth.open: refused") }
            runCatching { host.openAuth(id, request) }.getOrElse { throw error("auth.open: ${it.message ?: it.javaClass.simpleName}") }
        }
        def("attestEnroll", 1) { a -> attestEnroll(str(a, 0)) }
        def("attestPublicKey", 0) { attest().let { at -> ExtJson.encodeToString(String.serializer().nullable, at.publicKey(id)) } }
        def("attestSign", 1) { a -> attestSign(str(a, 0)) }
        def("attestReset", 0) { attest().reset(id); null }
        def("whenOnline", 0) { need(Action.NETWORK); host.whenOnline(id); null }
        def("log", 1) { a -> host.log(id, str(a, 0).take(2_000)); null }
        def("util", 2) { a -> util(str(a, 0), str(a, 1)) }
        return o
    }

    private fun need(a: Action) {
        if (!has(a)) throw error(
            if (a in declared) "the user did not grant ${a.key}"
            else "${a.key} is not in this extension's manifest (actions)",
        )
    }

    private fun attest(): Attestation {
        need(Action.ATTEST)
        return host.attestation() ?: throw error("attest: this app cannot make hardware-backed keys here")
    }

    private fun attestEnroll(challenge: String): String {
        val at = attest()
        val bytes = challenge.toByteArray()
        if (bytes.isEmpty() || bytes.size > Attestation.MAX_CHALLENGE_BYTES) throw error("attest.enroll: the challenge is 1 to ${Attestation.MAX_CHALLENGE_BYTES} bytes")
        if (!allowRequest(attestEnrollTimes, limits.attestEnrollsPerHour, 3_600_000L)) throw error("attest.enroll: at most ${limits.attestEnrollsPerHour} an hour")
        val enrollment = runCatching { at.enroll(id, bytes) }.getOrElse { throw error("attest.enroll: ${it.message ?: it.javaClass.simpleName}") }
        return ExtJson.encodeToString(Enrollment.serializer(), enrollment)
    }

    private fun attestSign(text: String): String {
        val at = attest()
        val bytes = text.toByteArray()
        if (bytes.size > Attestation.MAX_SIGN_BYTES) throw error("attest.sign: text over ${Attestation.MAX_SIGN_BYTES / 1024} KB")
        throttle(attestSignTimes, limits.attestSignsPerMinute, "attest.sign calls")
        return runCatching { at.sign(id, bytes) }.getOrElse { throw error("attest.sign: ${it.message ?: it.javaClass.simpleName}") }
    }

    private fun http(json: String): String {
        val r = runCatching { ExtJson.decodeFromString(HttpRequest.serializer(), json) }.getOrElse { throw error("http: unreadable request") }
        refusal(r)?.let { throw error(it) }
        throttle()
        val response = runCatching {
            host.http(
                id,
                r.copy(timeout = r.timeout.coerceAtMost(remainingMs())),
                validateRedirect = { url -> refusal(HttpRequest(url)) },
            )
        }
            .getOrElse { throw error("http: ${it.message ?: it.javaClass.simpleName}") }
        return ExtJson.encodeToString(HttpResponse.serializer(), response)
    }

    private fun refusal(r: HttpRequest): String? {
        val uri = runCatching { URI(r.url) }.getOrElse { return "http: not a URL: ${r.url}" }
        val hostName = uri.host?.lowercase() ?: return "http: no host in ${r.url}"
        if (isPrivate(hostName)) return "http: $hostName is a local address"
        if (SpotifyHosts.isSpotify(hostName)) return "http: $hostName is one of Spotify's servers, not open to extensions"
        val listed = manifest.hosts()
        val anyHost = Action.NETWORK_ANY in granted && "*" in listed && Action.NETWORK in declared
        val named = listed.any { it != "*" && hostMatches(it, hostName) }
        if (!(anyHost || (Action.NETWORK.key in granted && Action.NETWORK in declared && named)))
            return "http: $hostName is not in this extension's network hosts"
        val exact = listed.any { it == hostName }
        if (uri.scheme != "https" && !(uri.scheme == "http" && exact)) return "http: https only (or http to a host the manifest names exactly)"
        return null
    }

    @Volatile private var pool: ExecutorService? = null
    private fun parallel(): ExecutorService = pool ?: synchronized(this) {
        pool ?: Executors.newFixedThreadPool(MAX_PARALLEL) { r -> Thread(r, "ext-$id-http").apply { isDaemon = true } }.also { pool = it }
    }

    private fun httpAll(json: String): String {
        val items = runCatching { ExtJson.parseToJsonElement(json) as JsonArray }.getOrElse { throw error("http.all: unreadable requests") }
        if (items.size > MAX_PARALLEL) throw error("http.all: at most $MAX_PARALLEL requests at once")
        val jobs = items.map { e ->
            val r = runCatching { ExtJson.decodeFromJsonElement(HttpRequest.serializer(), e) }.getOrNull()
                ?: return@map Result.failure<java.util.concurrent.Future<HttpResponse>>(IllegalArgumentException("http: unreadable request"))
            val why = refusal(r) ?: if (!allowRequest()) "more than ${limits.requestsPerMinute} requests in a minute" else null
            if (why != null) return@map Result.failure(IllegalArgumentException(why))
            val sent = r.copy(timeout = r.timeout.coerceAtMost(remainingMs()))
            Result.success(
                parallel().submit<HttpResponse> {
                    host.http(id, sent, validateRedirect = { url ->
                        refusal(HttpRequest(url))
                    })
                },
            )
        }
        try {
            val answers = jobs.map { job ->
                job.mapCatching { f ->
                    try { f.get(leftMs(), TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
                }.fold(
                    { ExtJson.encodeToJsonElement(HttpResponse.serializer(), it) },
                    { e ->
                        if (e is TimeoutException || e is TimeLimit) throw TimeLimit()
                        if (e is InterruptedException) throw e
                        JsonObject(mapOf("error" to JsonPrimitive(e.message ?: e.javaClass.simpleName)))
                    },
                )
            }
            return JsonArray(answers).toString()
        } finally {
            jobs.forEach { it.getOrNull()?.cancel(true) }
        }
    }

    private fun sourceRace(hookName: String, query: String, sources: String): String? {
        if (raceChild) throw error("sources.race: nested races are not allowed")
        val hook = Hook.of(hookName)?.takeIf { it == Hook.AUDIO_SOURCE || it == Hook.DOWNLOAD_SOURCE }
            ?: throw error("sources.race: audio-source or download-source only")
        hook.action?.let(::need)
        val input = ExtJson.parseToJsonElement(query) as? JsonObject ?: throw error("sources.race: query must be an object")
        val lanes = (ExtJson.parseToJsonElement(sources) as? JsonArray)?.map {
            (it as? JsonPrimitive)?.content ?: throw error("sources.race: invalid lane")
        }?.distinct() ?: throw error("sources.race: lanes must be an array")
        if (lanes.isEmpty() || lanes.size > 4 || lanes.any { !it.matches(Regex("[a-zA-Z0-9_-]{1,40}")) })
            throw error("sources.race: one to four named lanes")
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(leftMs())
        val sharedHost = object : Host by host {
            override fun http(
                extensionId: String,
                request: HttpRequest,
                validateRedirect: (String) -> String?,
            ): HttpResponse {
                refusal(request)?.let { throw IllegalArgumentException(it) }
                if (!allowRequest()) {
                    throw IllegalArgumentException("host-quota: HTTP quota exceeded")
                }
                return host.http(
                    extensionId,
                    request.copy(
                        timeout = request.timeout.coerceAtMost(remainingMs()),
                    ),
                    validateRedirect = { url -> refusal(HttpRequest(url)) },
                )
            }
            override fun notify(extensionId: String, text: String) {
                if (allowRequest(notifyTimes, MAX_NOTIFY_PER_HOUR, 3_600_000L)) host.notify(extensionId, text)
            }
        }
        val children = java.util.concurrent.ConcurrentLinkedQueue<ExtensionRuntime>()
        val completion = java.util.concurrent.ExecutorCompletionService<String?>(parallel())
        val keys = granted.intersect(setOf("download.source", "audio.source", "network", "network.any", "storage", "notify"))
        val jobs = lanes.map { lane ->
            completion.submit(java.util.concurrent.Callable {
                val child = ExtensionRuntime(manifest, script, sharedHost, keys, limits, guard, raceChild = true)
                children.add(child)
                try {
                    if (Thread.currentThread().isInterrupted) return@Callable null
                    child.start()
                    val left = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime())
                    if (left <= 0 || Thread.currentThread().isInterrupted) return@Callable null
                    val out = child.call(hook, JsonObject(input + ("source" to JsonPrimitive(lane))).toString(), left)
                        ?: return@Callable null
                    if (hook == Hook.DOWNLOAD_SOURCE) {
                        val files = DownloadFile.parseList(out)
                        val lossless = (input["quality"] as? JsonPrimitive)?.content != "small"
                        if (files.isEmpty() || (lossless && files.any { !it.lossless })) null else out
                    } else if (AudioStream.parse(out) == null) null else out
                } catch (_: Exception) { null } finally { child.close() }
            })
        }
        try {
            repeat(jobs.size) {
                val result = completion.poll(leftMs(), TimeUnit.MILLISECONDS)?.get()
                if (result != null) return result
            }
            return null
        } finally {
            jobs.forEach { it.cancel(true) }
            children.forEach { it.close() }
        }
    }

    private fun throttle(times: ArrayDeque<Long> = requestTimes, max: Int = limits.requestsPerMinute, what: String = "requests") {
        if (!allowRequest(times, max)) throw error("more than $max $what in a minute")
    }

    private fun allowRequest(times: ArrayDeque<Long> = requestTimes, max: Int = limits.requestsPerMinute, windowMs: Long = 60_000): Boolean {
        val now = System.currentTimeMillis()
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() > windowMs) times.removeFirst()
            if (times.size >= max) return false
            times.addLast(now)
            return true
        }
    }

    private fun leftMs(): Long {
        val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        if (left <= 0) throw TimeLimit()
        return left
    }

    private fun remainingMs(): Int = leftMs().coerceAtMost(20_000).toInt()

    private class Pause {
        private val done = AtomicLong()
        @Volatile private var since = 0L
        fun begin() { since = System.nanoTime() }
        fun end(nanos: Long) { done.addAndGet(nanos); since = 0L }
        fun nanos(): Long = done.get() + since.let { if (it == 0L) 0L else System.nanoTime() - it }
    }

    private fun util(op: String, input: String): String = when (op) {
        "sleep" -> {
            val millis = input.toLongOrNull()?.takeIf { it >= 0 }?.coerceAtMost(MAX_SLEEP_MS)
                ?: throw error("util.sleep: a non-negative integer number of milliseconds")
            if (millis >= leftMs()) throw TimeLimit()
            try {
                host.sleep(millis)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw TimeLimit()
            }
            leftMs()
            ""
        }
        "base64Encode" -> java.util.Base64.getEncoder().encodeToString(input.toByteArray())
        "base64Decode" -> runCatching { String(java.util.Base64.getDecoder().decode(input)) }.getOrElse { throw error("base64Decode: not base64") }
        "md5" -> hex(MessageDigest.getInstance("MD5").digest(input.toByteArray()))
        "sha1" -> hex(MessageDigest.getInstance("SHA-1").digest(input.toByteArray()))
        "sha256" -> hex(MessageDigest.getInstance("SHA-256").digest(input.toByteArray()))
        "hmacSha256" -> {
            val key = input.substringBefore('\u0000')
            val text = input.substringAfter('\u0000')
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
            hex(mac.doFinal(text.toByteArray()))
        }
        else -> throw error("unknown util $op")
    }

    @kotlinx.serialization.Serializable
    private data class Info(val id: String, val name: String, val version: String, val attest: Boolean = false)

    private class TimeLimit : Error("time limit")
    private class LimitedContext(f: ContextFactory) : Context(f)

    companion object {
        const val EVENT_TRACK = "track"
        const val EVENT_PLAYBACK = "playback"
        const val EVENT_QUEUE = "queue"
        const val EVENT_AUTH = "auth"
        const val EVENT_ONLINE = "online"
        const val EVENT_SETTING = "setting"
        val EVENTS: Map<String, Action> = mapOf(
            EVENT_TRACK to Action.PLAYBACK_EVENTS,
            EVENT_PLAYBACK to Action.PLAYBACK_EVENTS,
            // Queue changes are playback events, emitted by the
            // playback layer under the declared playback.events
            // action, like track/playback.
            EVENT_QUEUE to Action.PLAYBACK_EVENTS,
            EVENT_AUTH to Action.WEBVIEW_AUTH,
            EVENT_ONLINE to Action.NETWORK,
            EVENT_SETTING to Action.SETTINGS_PAGE,
        )
        private const val MAX_PAGE_MESSAGE = 64 * 1024
        const val MAX_NOTIFY_PER_HOUR = 5
        const val MAX_PARALLEL = 4
        const val MAX_SLEEP_MS = 2_000L
        private val CONTROLS = setOf("play", "pause", "next", "previous", "seek")

        private val PRELUDE: String =
            (ExtensionRuntime::class.java.getResource("prelude.js")?.readText()
                ?: ExtensionRuntime::class.java.classLoader
                    ?.getResourceAsStream("com/music/bitchord/extensions/prelude.js")
                    ?.bufferedReader()?.use { it.readText() }
                ?: throw IllegalStateException("prelude.js not found on classpath"))

        private val FACTORY = object : ContextFactory() {
            override fun makeContext(): Context = LimitedContext(this).apply {
                isInterpretedMode = true
                languageVersion = Context.VERSION_ES6
                instructionObserverThreshold = 5_000
                setMaximumInterpreterStackDepth(800)
                setClassShutter { false }
            }

            override fun observeInstructionCount(cx: Context, instructionCount: Int) {
                val runtime = RUNNING.get() ?: return
                if (System.nanoTime() > runtime.deadline || Thread.currentThread().isInterrupted) throw TimeLimit()
            }
        }

        private val RUNNING = ThreadLocal<ExtensionRuntime>()

        private fun error(message: String): RuntimeException = ScriptRuntime.constructError("Error", message)
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        internal fun hostMatches(pattern: String, host: String): Boolean = when {
            pattern == "*" -> true
            pattern.startsWith("*.") -> host == pattern.removePrefix("*.") || host.endsWith(pattern.removePrefix("*"))
            else -> host == pattern
        }

        internal fun isPrivate(host: String): Boolean = SafeNet.isPrivateHost(host)
    }

    init {
        thread.submit { RUNNING.set(this) }
    }
}
