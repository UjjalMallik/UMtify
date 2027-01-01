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
import kotlinx.serialization.json.JsonElement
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

/**
 * Per-lane policy for a host-side provider race child runtime:
 * in-memory setting overrides (single-provider priority), a
 * request-timeout floor for slow hosts of this lane, shared
 * quota, the dead-host circuit breaker, and an HTTP observer
 * feeding per-lane diagnostics. Default = legacy behaviour.
 */
data class LanePolicy(
    val settingOverrides: Map<String, String> = emptyMap(),
    val requestFloorMs: Int = 0,
    val requestFloorHosts: Set<String> = emptySet(),
    val quota: SharedQuota? = null,
    val circuitBreaker: HostCircuitBreaker? = null,
    val httpObserver: ((LaneHttpEvent) -> Unit)? = null,
    /**
     * Invocation key shared by every lane of one race, so the
     * circuit breaker counts one track once across lanes. Null
     * mints a fresh process-unique key per hook call.
     */
    val invocationKey: String? = null,
    /** Explicit user ask: circuit allows one probe through. */
    val explicitProbe: Boolean = false,
)

class ExtensionRuntime(
    val manifest: Manifest,
    private val script: String,
    private val host: Host,
    grantedKeys: Set<String>,
    private val limits: Limits = Limits(),
    private val guard: SurfaceGuard = SurfaceGuard.app,
    private val raceChild: Boolean = false,
    private val lane: LanePolicy = LanePolicy(),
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
    // The hook currently executing on the JS thread and the budget
    // it was given: the soft-deadline network policy keys off both.
    // Null outside hook calls (load, events), where the policy does
    // not apply and behaviour is unchanged.
    @Volatile private var activeHook: Hook? = null
    @Volatile private var activeBudgetMs: Long = 0L

    /**
     * Identity of the hook invocation currently executing, for
     * the circuit breaker's per-track counting: every request
     * one invocation (one track query) makes to the same host
     * counts once there, however many search/url/probe calls it
     * takes. Race lanes share the race's key (see
     * [LanePolicy.invocationKey]); every other call mints a
     * process-unique key via [InvocationKeys]. A per-runtime
     * counter here handed every fresh lane child the same first
     * key, so the breaker deduped every race as one track and
     * failures never accumulated into a bench.
     */
    @Volatile private var activeInvocationKey: String? = null

    /**
     * Explicit-ask circuit probe allowance for the invocation
     * currently executing on the JS thread only. Set from the
     * call's own parameter when its task starts and cleared
     * when it ends — the old runtime-wide flag, set by the
     * manager before submitting and never cleared, leaked the
     * picker probe allowance to every later background call
     * sharing this runtime.
     */
    @Volatile private var activeCircuitProbe: Boolean = false
    @Volatile private var loading = false

    @Volatile var lastError: String? = null
        private set

    /**
     * Host-caused network deaths during the last audio/download
     * hook (deadline/quota refusals, host-capped timeouts), naming
     * the host that died. Rides the diagnostics beside a lossy-only
     * answer so the picker can say which leg the host cut instead
     * of a bare "returned lossy only".
     */
    @Volatile var lastHostNote: String? = null
        private set

    private val hostNotes = java.util.Collections.synchronizedList(
        mutableListOf<String>(),
    )

    private fun noteHostDeath(url: String, reason: String) {
        val hostName = runCatching { URI(url).host }.getOrNull() ?: "?"
        val note = "$hostName $reason"
        synchronized(hostNotes) {
            if (note !in hostNotes && hostNotes.size < 8) hostNotes += note
            lastHostNote = hostNotes.joinToString(", ")
        }
    }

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

    fun call(
        hook: Hook,
        inputJson: String,
        timeoutMs: Long,
        explicitProbe: Boolean = false,
    ): String? {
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
            hook = hook, explicitProbe = explicitProbe,
        ) { cx -> dispatch(cx, "hook", hook.key, withBudgetMs(inputJson, timeoutMs)) }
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

    /**
     * The hook's real budget, stated in its input as `budgetMs` so a
     * script can pace its own walk against the deadline the host
     * will actually enforce instead of an assumed one. Additive:
     * an existing `budgetMs` field is never overwritten, and a
     * non-object input passes through untouched.
     */
    private fun withBudgetMs(inputJson: String, timeoutMs: Long): String {
        val obj = runCatching {
            ExtJson.parseToJsonElement(inputJson) as? JsonObject
        }.getOrNull() ?: return inputJson
        if (obj.containsKey("budgetMs")) return inputJson
        return JsonObject(obj + ("budgetMs" to JsonPrimitive(timeoutMs)))
            .toString()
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
        hook: Hook? = null,
        explicitProbe: Boolean = false,
        block: (Context) -> T,
    ): T {
        val pause = Pause()
        val began = AtomicLong(0)
        val submittedAt = System.nanoTime()
        val task = thread.submit<T> {
            began.set(System.nanoTime())
            activePause = pause
            if (HookSoftDeadline.appliesTo(hook)) {
                synchronized(hostNotes) { hostNotes.clear() }
                lastHostNote = null
            }
            activeHook = hook
            activeCircuitProbe = explicitProbe
            activeBudgetMs = timeoutMs
            activeInvocationKey = lane.invocationKey
                ?: InvocationKeys.next(id)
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
                activeCircuitProbe = false
                activeHook = null
                activeBudgetMs = 0L
                activeInvocationKey = null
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
            // Race-lane overrides win over stored values and over
            // per-network cells, and are never persisted: the
            // user's own settings are untouched by a lane.
            lane.settingOverrides[key]?.let { return@def it }
            lane.settingOverrides[Setting.baseKey(key)]
                ?.let { return@def it }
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
                "auth.open: verification pages are user-triggered " +
                    "only and cannot open while the extension loads",
            )
            val request = try { AuthRequest(str(a, 0), str(a, 1), hidden = a.getOrNull(2) == true).checked() } catch (e: IllegalArgumentException) { throw error(e.message ?: "auth.open: refused") }
            // A person completing a challenge page is not script
            // run time: pause both the caller's wait (Pause) and
            // this thread's instruction deadline for exactly the
            // time the page is open, then hand the script back
            // the budget it had. Without this the 30s setting
            // budget killed every verification mid-page.
            val pause = activePause
            val beganNs = System.nanoTime()
            pause?.begin()
            try {
                runCatching { host.openAuth(id, request) }
                    .getOrElse {
                        throw error(
                            "auth.open: ${it.message ?: it.javaClass.simpleName}",
                        )
                    }
            } finally {
                val elapsedNs = System.nanoTime() - beganNs
                if (deadline != Long.MAX_VALUE) deadline += elapsedNs
                pause?.end(elapsedNs)
            }
        }
        def("attestEnroll", 1) { a -> attestEnroll(str(a, 0)) }
        def("attestPublicKey", 0) { attest().let { at -> ExtJson.encodeToString(String.serializer().nullable, at.publicKey(id)) } }
        def("attestSign", 1) { a -> attestSign(str(a, 0)) }
        def("attestReset", 0) { attest().reset(id); null }
        def("whenOnline", 0) { need(Action.NETWORK); host.whenOnline(id); null }
        def("log", 1) { a -> host.log(id, str(a, 0).take(2_000)); null }
        def("timeLeft", 0) {
            // Honest remaining hook budget; -1 when no hook deadline
            // is running (script load), which the prelude maps to null.
            if (deadline == Long.MAX_VALUE) -1L
            else TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                .coerceAtLeast(0L)
        }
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

    /** Raw milliseconds to the hard deadline; never throws. */
    private fun rawRemainingMs(): Long =
        TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())

    private fun softDeadlineActive(): Boolean =
        HookSoftDeadline.appliesTo(activeHook)

    private fun hostNameOf(url: String): String =
        runCatching { URI(url).host?.lowercase() }.getOrNull() ?: "?"

    /** Lane request floor for this URL's host, 0 when none applies. */
    private fun laneFloorMs(url: String): Int =
        if (lane.requestFloorMs > 0 &&
            (lane.requestFloorHosts.isEmpty() ||
                hostNameOf(url) in lane.requestFloorHosts)
        ) {
            lane.requestFloorMs
        } else {
            0
        }

    /**
     * One gated network request: circuit-breaker check first (a
     * dead host is answered locally, no quota burned), then the
     * real request, then breaker + observer recording of the
     * outcome. Returns the response, or throws the transport
     * failure for the caller to map.
     */
    private fun gatedHttp(
        request: HttpRequest,
        scriptAskMs: Int,
    ): HttpResponse {
        val hostName = hostNameOf(request.url)
        lane.circuitBreaker?.check(
            id, hostName,
            invocationKey = activeInvocationKey,
            explicitProbe = lane.explicitProbe ||
                activeCircuitProbe,
        )?.let { reason ->
            noteHostDeath(request.url, "host-$reason")
            lane.httpObserver?.invoke(
                LaneHttpEvent(hostName, 408, "host-$reason"),
            )
            return HookSoftDeadline.refusalResponse(reason)
        }
        // A timeout counts against the host only when the server
        // got at least the script's own ask. When the deadline
        // reserve shrank the granted timeout below the ask, the
        // host cap ended the request, not the server — benching
        // a slow-but-working host for that was the 2026-12-27
        // GDStudio failure. A lane floor above the ask (16s for
        // GDStudio) counts normally: the server had its time.
        val hostCapped = request.timeout <
            HookSoftDeadline.scriptTimeoutMs(scriptAskMs)
        return try {
            val response = host.http(
                id, request,
                validateRedirect = { url -> refusal(HttpRequest(url)) },
            )
            lane.circuitBreaker?.record(
                id, hostName, response.status, null,
                invocationKey = activeInvocationKey,
                hostCapped = hostCapped,
            )
            lane.httpObserver?.invoke(
                LaneHttpEvent(hostName, response.status, null),
            )
            response
        } catch (failure: Exception) {
            lane.circuitBreaker?.record(
                id, hostName, null, failure,
                invocationKey = activeInvocationKey,
                hostCapped = hostCapped,
            )
            lane.httpObserver?.invoke(
                LaneHttpEvent(
                    hostName, null,
                    if (HookSoftDeadline.isHostTimeout(failure)) {
                        "host-timeout"
                    } else {
                        "transport"
                    },
                ),
            )
            // Name the exact transport cause beside the script's
            // status-0 answer: "proxy http error" alone cannot
            // tell a dead proxy from DNS/TLS/reset. Cancellation
            // and policy refusals are not host evidence and stay
            // unnoted, matching the circuit breaker.
            if (!HookSoftDeadline.isHostTimeout(failure) &&
                failure !is kotlinx.coroutines.CancellationException &&
                failure !is InterruptedException &&
                failure !is IllegalArgumentException &&
                !SafeNet.isRefusal(failure)
            ) {
                noteHostDeath(
                    request.url,
                    LaneDiagnostics.transportText(failure),
                )
            }
            throw failure
        }
    }

    private fun http(json: String): String {
        val r = runCatching { ExtJson.decodeFromString(HttpRequest.serializer(), json) }.getOrElse { throw error("http: unreadable request") }
        refusal(r)?.let { throw error(it) }
        if (!softDeadlineActive()) {
            throttle()
            // Through the same gate as the soft path: a lyrics
            // call to a benched host used to bypass the circuit
            // breaker entirely (no check, no record, no exact
            // transport note), so Qobuz lyrics kept burning the
            // dead proxy and its failure named nothing.
            val response = runCatching {
                gatedHttp(
                    r.copy(timeout = r.timeout.coerceAtMost(remainingMs())),
                    scriptAskMs = r.timeout,
                )
            }
                .getOrElse { throw error("http: ${it.message ?: it.javaClass.simpleName}") }
            return ExtJson.encodeToString(HttpResponse.serializer(), response)
        }
        // Audio/download hooks run against a soft network deadline:
        // each request is capped so it ends with an unwind reserve
        // still on the clock, and a request that cannot usefully
        // start inside that reserve is refused at once with a 408
        // response instead of being allowed to run into the hard
        // kill. The script then returns whatever fallback it has
        // already collected instead of losing everything to the
        // timeout. A 408 is also what quota and host-capped
        // timeouts map to: a throw reads as status 0 in scripts and
        // cools providers down for a host decision, while 408 is
        // below every bundled script's cooldown trigger (0, 401,
        // 403, 429, 5xx).
        val cap = HookSoftDeadline.requestCapMs(
            r.timeout, rawRemainingMs(), activeBudgetMs,
            floorMs = laneFloorMs(r.url),
            downloadHook = activeHook == Hook.DOWNLOAD_SOURCE,
        ) ?: run {
            noteHostDeath(r.url, "host-deadline")
            lane.httpObserver?.invoke(
                LaneHttpEvent(hostNameOf(r.url), 408, "host-deadline"),
            )
            return ExtJson.encodeToString(
                HttpResponse.serializer(),
                HookSoftDeadline.refusalResponse("deadline"),
            )
        }
        if (!allowRequest()) {
            noteHostDeath(r.url, "host-quota")
            lane.httpObserver?.invoke(
                LaneHttpEvent(hostNameOf(r.url), 408, "host-quota"),
            )
            return ExtJson.encodeToString(
                HttpResponse.serializer(),
                HookSoftDeadline.refusalResponse("quota"),
            )
        }
        val response = runCatching {
            gatedHttp(r.copy(timeout = cap), scriptAskMs = r.timeout)
        }.getOrElse { failure ->
            // Every soft-path timeout is host-enforced (cap or
            // floor), so it maps to 408, never a status-0 throw
            // that cools the provider down.
            if (HookSoftDeadline.isHostTimeout(failure)) {
                noteHostDeath(r.url, "host-timeout")
                HookSoftDeadline.refusalResponse("deadline")
            } else {
                throw error(
                    "http: ${failure.message ?: failure.javaClass.simpleName}",
                )
            }
        }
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
        val soft = softDeadlineActive()
        // One batch job: either an immediate answer (policy error
        // or a soft-deadline 408 refusal) or a running request.
        class BatchJob(
            val immediate: JsonElement?,
            val future: java.util.concurrent.Future<HttpResponse>?,
            val url: String? = null,
        )
        fun errorItem(message: String): BatchJob = BatchJob(
            JsonObject(mapOf("error" to JsonPrimitive(message))), null,
        )
        fun refusalItem(reason: String, url: String? = null): BatchJob {
            // Host refusals are diagnostic events too: without
            // this a deadline/quota cut left the lane's last
            // event as an earlier real answer and the refusal
            // reason never reached the picker.
            if (url != null) {
                noteHostDeath(url, "host-$reason")
                lane.httpObserver?.invoke(
                    LaneHttpEvent(hostNameOf(url), 408, "host-$reason"),
                )
            }
            return BatchJob(
                ExtJson.encodeToJsonElement(
                    HttpResponse.serializer(),
                    HookSoftDeadline.refusalResponse(reason),
                ),
                null,
                url,
            )
        }
        val jobs = items.map { e ->
            val r = runCatching { ExtJson.decodeFromJsonElement(HttpRequest.serializer(), e) }.getOrNull()
                ?: return@map errorItem("http: unreadable request")
            refusal(r)?.let { return@map errorItem(it) }
            if (soft) {
                val cap = HookSoftDeadline.requestCapMs(
                    r.timeout, rawRemainingMs(), activeBudgetMs,
                    floorMs = laneFloorMs(r.url),
                    downloadHook = activeHook == Hook.DOWNLOAD_SOURCE,
                ) ?: return@map refusalItem("deadline", r.url)
                if (!allowRequest()) {
                    return@map refusalItem("quota", r.url)
                }
                val sent = r.copy(timeout = cap)
                BatchJob(
                    null,
                    parallel().submit<HttpResponse> {
                        gatedHttp(sent, scriptAskMs = r.timeout)
                    },
                    r.url,
                )
            } else {
                if (!allowRequest()) {
                    return@map errorItem(
                        "more than ${limits.requestsPerMinute} requests in a minute",
                    )
                }
                val sent = r.copy(timeout = r.timeout.coerceAtMost(remainingMs()))
                BatchJob(
                    null,
                    parallel().submit<HttpResponse> {
                        host.http(id, sent, validateRedirect = { url ->
                            refusal(HttpRequest(url))
                        })
                    },
                )
            }
        }
        try {
            val answers = jobs.map { job ->
                job.immediate?.let { return@map it }
                val future = job.future ?: return@map errorItem("http: no job").immediate!!
                try {
                    // Soft-deadline batches wait only to the reserve
                    // boundary (plus a small overshoot grace): a
                    // straggler becomes a 408 item the script can
                    // unwind from, not a hard kill that discards
                    // the whole hook answer. Other hooks keep the
                    // exact previous wait-and-kill behaviour.
                    val waitMs = if (soft) {
                        (rawRemainingMs() -
                            HookSoftDeadline.reserveMs(activeBudgetMs) + 250L)
                            .coerceAtLeast(1L)
                    } else {
                        leftMs()
                    }
                    ExtJson.encodeToJsonElement(
                        HttpResponse.serializer(),
                        future.get(waitMs, TimeUnit.MILLISECONDS),
                    )
                } catch (e: TimeoutException) {
                    if (soft) {
                        refusalItem("deadline", job.url).immediate!!
                    } else {
                        throw TimeLimit()
                    }
                } catch (e: java.util.concurrent.ExecutionException) {
                    val cause = e.cause ?: e
                    when {
                        cause is TimeLimit -> throw TimeLimit()
                        cause is InterruptedException -> throw cause
                        soft &&
                            HookSoftDeadline.isHostTimeout(cause) ->
                            refusalItem("deadline", job.url).immediate!!
                        else -> errorItem(
                            cause.message ?: cause.javaClass.simpleName,
                        ).immediate!!
                    }
                }
            }
            return JsonArray(answers).toString()
        } finally {
            jobs.forEach { it.future?.cancel(true) }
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
                // Quota is a host decision: a 408 response, not a
                // throw the lane script reads as status 0 and cools
                // the provider down for. The lane child's own
                // soft-deadline cap has already bounded the timeout
                // against its deadline, so it passes through as-is
                // instead of being re-capped against this runtime's
                // deadline (which threw TimeLimit into the lane).
                if (!allowRequest()) {
                    return HookSoftDeadline.refusalResponse("quota")
                }
                return host.http(
                    extensionId,
                    request.copy(
                        timeout = request.timeout.coerceIn(250, 20_000),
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
        // Race lanes share one quota with each other instead of
        // multiplying the per-minute allowance by the lane count.
        if (times === requestTimes) {
            lane.quota?.let { return it.allow() }
        }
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
            if (softDeadlineActive()) {
                // A sleep must not eat the unwind reserve: cap it
                // at the soft deadline and hand control back so the
                // script can return its collected fallback. Past
                // the hard deadline the instruction observer still
                // kills the hook, exactly as before.
                if (rawRemainingMs() <= 0L) throw TimeLimit()
                val capped = minOf(
                    millis,
                    (rawRemainingMs() -
                        HookSoftDeadline.reserveMs(activeBudgetMs))
                        .coerceAtLeast(0L),
                )
                try {
                    if (capped > 0L) host.sleep(capped)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw TimeLimit()
                }
                return ""
            }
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

/**
 * Soft network deadline for the audio/download hooks.
 *
 * Those hooks get a hard budget (the picker's 12s download / 3s
 * audio split, a shorter upgrade split) while scripts pace
 * themselves against a far larger assumed budget and walk their
 * providers sequentially, returning any collected fallback only at
 * the very end. Capping each request at the remaining time alone
 * meant the last request ran into the hard kill and everything
 * collected was discarded. Instead each request must end with an
 * unwind reserve still on the clock, no single request may take
 * more than [PER_REQUEST_CAP_MS], and a request that cannot
 * usefully start inside the reserve is refused immediately with a
 * 408 response the script can unwind from.
 *
 * Scoped to audio/download only: small-budget hooks (lyrics,
 * blocks, status) keep their exact previous behaviour, so a short
 * lyrics budget is never eaten by a reserve sized for a provider
 * walk. The reserve scales with the budget (an eighth, clamped) so
 * the 3s audio tail keeps most of its window while the 12s picker
 * download hook reserves a full unwind.
 */
internal object HookSoftDeadline {
    const val PER_REQUEST_CAP_MS = 3_000
    const val MIN_USEFUL_MS = 250L

    /**
     * Floor for a provider-leg request in a roomy budget. Bundled
     * legs ask 2.2-2.8s, but a live leg measured 2026-12-26
     * (Monochrome search, after its 308 redirect) needs ~3s, so
     * the script's own timeout killed a healthy provider before
     * the host cap ever bound. Only legs asking at least 1.5s are
     * floored; tiny probes keep their exact timeout.
     */
    const val LEG_TIMEOUT_FLOOR_MS = 3_500
    const val LEG_FLOOR_MIN_ASK_MS = 1_500
    const val LEG_FLOOR_MIN_BUDGET_MS = 8_000L

    fun appliesTo(hook: Hook?): Boolean =
        hook == Hook.AUDIO_SOURCE || hook == Hook.DOWNLOAD_SOURCE

    /** Unwind reserve kept after the last network request ends. */
    fun reserveMs(budgetMs: Long): Long =
        (budgetMs / 8).coerceIn(250L, 1_500L)
            .coerceAtMost((budgetMs / 3).coerceAtLeast(0L))

    /** The script's requested timeout, normalised as BasicHttp sees it. */
    fun scriptTimeoutMs(requestedMs: Int): Int =
        requestedMs.coerceIn(250, 20_000)

    /**
     * The timeout one request may actually run with, or null when
     * it must be refused at once: less than [MIN_USEFUL_MS] of
     * usable time before the reserve boundary cannot produce a
     * useful answer, only burn the unwind.
     */
    /**
     * Per-request ceiling, scaled with the hook budget. The
     * download hook gets two thirds of its budget (floored at
     * 4s, capped at 12s): it is the lossless hunt, and a
     * single-provider script pacing itself at 12-28s per request
     * (the Qobuz proxy) was host-cut at the old budget/3 cap
     * (~4s in the picker's 12s download split) and answered
     * `proxy http 408` for a healthy-but-slow proxy. Legs asking
     * little (the Lossless FLAC providers ask 2.2-3.4s, floored
     * to 3.5s) are still bounded by their own ask, so a dead leg
     * fails exactly as fast as before; usable time and the
     * unwind reserve still bound every request. The audio hook
     * keeps budget/3 — it is the short duplicate tail.
     */
    fun perRequestCapMs(
        budgetMs: Long,
        downloadHook: Boolean = false,
    ): Long = if (downloadHook) {
        // Budget minus unwind reserve: the old 2/3 cap host-cut
        // a healthy-but-slow Qobuz proxy leg at 8s on LTE and
        // the script answered proxy-408 with seconds unused.
        (budgetMs - reserveMs(budgetMs))
            .coerceIn(4_000L, 20_000L)
    } else {
        (budgetMs / 3).coerceIn(PER_REQUEST_CAP_MS.toLong(), 4_500L)
    }

    fun requestCapMs(
        requestedMs: Int,
        remainingMs: Long,
        budgetMs: Long,
        floorMs: Int = 0,
        downloadHook: Boolean = false,
    ): Int? {
        val usableMs = remainingMs - reserveMs(budgetMs)
        if (usableMs < MIN_USEFUL_MS) return null
        val asked = scriptTimeoutMs(requestedMs)
        val legFloored = if (
            budgetMs >= LEG_FLOOR_MIN_BUDGET_MS &&
            asked >= LEG_FLOOR_MIN_ASK_MS
        ) {
            maxOf(asked, LEG_TIMEOUT_FLOOR_MS)
        } else {
            asked
        }
        // A lane floor inflates the granted timeout above the
        // script's ask for a known-slow host (GDStudio needs
        // 11-13s, the script asks 3.4s): cap rises to the floor,
        // usable time still bounds everything.
        val floored = maxOf(legFloored, floorMs)
        return minOf(
            floored.toLong(),
            maxOf(
                perRequestCapMs(budgetMs, downloadHook),
                floorMs.toLong(),
            ),
            usableMs,
        ).toInt()
    }

    /**
     * A host refusal as a response, never a throw: scripts read a
     * throw as status 0 and cool the provider down, while 408 sits
     * below the bundled scripts' cooldown triggers (0, 401, 403,
     * 429, 5xx). The reason rides in a header and the body so logs
     * and diagnostics can still name it.
     */
    fun refusalResponse(reason: String): HttpResponse = HttpResponse(
        408,
        mapOf("x-umtify-host-refusal" to reason),
        "host-$reason: refused by the host deadline policy",
    )

    /** Whether [failure] is a transport timeout, not a real answer. */
    fun isHostTimeout(failure: Throwable): Boolean {
        var cause: Throwable? = failure
        while (cause != null) {
            if (cause is java.net.SocketTimeoutException) return true
            val message = cause.message.orEmpty()
            // OkHttp spells a call timeout as a plain
            // InterruptedIOException("timeout"); the same type
            // with any other message is cancellation-shaped
            // (lane cancelled on winner), not a server timeout.
            if (cause is java.io.InterruptedIOException &&
                "timeout" in message.lowercase()
            ) {
                return true
            }
            if ("host-timeout" in message) return true
            cause = cause.cause
        }
        return false
    }
}
