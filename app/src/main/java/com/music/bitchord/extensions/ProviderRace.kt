package com.music.bitchord.extensions

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Host-side parallel provider race (2026-12-26, user decision).
 *
 * Some extensions walk their upstream providers sequentially inside
 * one hook (Lossless FLAC: NetEase, Monochrome/Tidal, Qobuz, …).
 * One slow or dead leg then starves every later leg, and the leg
 * that could actually return lossless never gets its real time.
 * The user requirement: search ALL providers, pick lossless from
 * whichever returns a file — including providers a future version
 * of the extension adds to its priority list.
 *
 * Generic mechanism, no provider names hardcoded in the race
 * itself: an extension whose manifest exposes a text setting with
 * "priority" in its key whose value parses to two or more provider
 * codes gets one child-runtime lane per code, each lane's priority
 * setting overridden (in memory only) to that single code and
 * every other code's `<code>_enabled` toggle overridden off — the
 * toggle suppression matters because scripts may auto-insert a
 * favourite provider when it is absent from the list. Lanes run
 * concurrently with the full hook budget each; first lossless
 * wins, lossy answers are held as fallback.
 */

/** One provider lane of a race. */
internal data class ProviderLane(
    /** Provider code, or several codes joined for a grouped tail lane. */
    val code: String,
    /** Setting key to JSON-text overrides, in-memory only. */
    val overrides: Map<String, String>,
    /** Request-timeout floor for slow hosts of this lane, 0 = none. */
    val requestFloorMs: Int = 0,
    /** Hosts the floor applies to; empty = all hosts. */
    val requestFloorHosts: Set<String> = emptySet(),
)

internal object ProviderLanes {
    /**
     * Lane ceiling; providers past it share one grouped tail lane.
     * Nine, not eight: the shipped priority list has nine
     * providers, and grouping the tail (amazon+youtube) made one
     * lane walk two providers sequentially inside one budget —
     * the grouped lane host-timed-out while each provider alone
     * would have had its own lane and budget.
     */
    const val MAX_LANES = 9

    private val CODE = Regex("[a-z0-9][a-z0-9_-]{0,39}")

    /** Parses a priority-list value into ordered distinct codes. */
    fun parseCodes(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        // Stored values are JSON text: a string arrives quoted.
        val unquoted = runCatching {
            (ExtJson.parseToJsonElement(raw) as? JsonPrimitive)
                ?.takeIf { it.isString }?.content
        }.getOrNull() ?: raw
        return unquoted.split(',')
            .map { it.trim().lowercase() }
            .filter { it.matches(CODE) }
            .distinct()
    }

    /**
     * The priority setting of [manifest], or null when the
     * extension exposes no provider-priority list (Qobuz: only
     * quality choices — legacy single-runtime path, unchanged).
     */
    fun prioritySetting(manifest: Manifest): Setting? =
        manifest.settings.firstOrNull { setting ->
            setting.type == "text" &&
                "priority" in setting.key.lowercase() &&
                parseCodes(setting.default?.toString()).size >= 2
        }

    /**
     * Lanes for [manifest] given the effective stored priority
     * value ([storedPriorityJson] is JSON text or null) and a
     * lookup for other stored settings. Null when there is no
     * priority setting or fewer than two providers remain — the
     * caller then uses the legacy single-runtime path.
     *
     * The user's own list is raced exactly as kept: providers they
     * removed stay removed, a provider whose `<code>_enabled`
     * toggle is effectively false — stored false, or absent with
     * a manifest default of false — gets no lane, and future
     * providers added to the list automatically get lanes.
     */
    fun lanes(
        manifest: Manifest,
        storedPriorityJson: String?,
        storedSetting: (String) -> String?,
    ): List<ProviderLane>? {
        val priority = prioritySetting(manifest) ?: return null
        val allCodes = parseCodes(storedPriorityJson)
            .ifEmpty { parseCodes(priority.default?.toString()) }
        val codes = allCodes.filter { code ->
            val toggle = manifest.settings.firstOrNull {
                it.key == "${code}_enabled"
            } ?: return@filter true
            // The effective toggle value decides: an explicit
            // stored value wins, otherwise the manifest default
            // is in force. Ignoring a default-false toggle raced
            // qobuz_backup (disabled by default in the manifest)
            // on every track until the user stored a value.
            val stored = storedSetting(toggle.key)
            if (stored != null) {
                !toggleOff(stored)
            } else {
                !toggleOff(toggle.default?.toString())
            }
        }
        if (codes.size < 2) return null
        val groups: List<List<String>> = if (codes.size <= MAX_LANES) {
            codes.map { listOf(it) }
        } else {
            codes.take(MAX_LANES - 1).map { listOf(it) } +
                listOf(codes.drop(MAX_LANES - 1))
        }
        return groups.map { group ->
            val overrides = mutableMapOf<String, String>()
            overrides[priority.key] =
                "\"" + group.joinToString(",") + "\""
            // Suppress every non-lane provider's toggle so a script
            // auto-inserting a favourite leg cannot re-walk it in
            // every lane. Sub-toggles not matching a code (e.g.
            // monochrome_enabled inside the tidal leg) stay alone.
            // Suppress over every listed code, including ones
            // filtered out above (disabled by default or by the
            // user): a lane must never re-walk a provider that
            // has no lane of its own in this race.
            allCodes.filter { it !in group }.forEach { other ->
                val toggleKey = "${other}_enabled"
                if (manifest.settings.any { it.key == toggleKey }) {
                    overrides[toggleKey] = "false"
                }
            }
            ProviderLane(code = group.joinToString("+"), overrides = overrides)
        }
    }

    /** Toggle JSON text (or a quoted spelling) stating off. */
    private fun toggleOff(raw: String?): Boolean =
        raw?.trim()?.trim('"')?.lowercase(Locale.ROOT) == "false"
}

/**
 * Unique hook-invocation keys for the circuit breaker's
 * per-track counting. The sequence is process-wide, never
 * per-runtime: race-lane children are fresh runtimes, so a
 * per-runtime counter handed every race the same first key
 * (`<id>#1`) and the breaker deduped every later race's
 * failures as the same track — failures never accumulated and
 * a dead host was never benched. One race mints one key and
 * shares it across its lanes (same track, count once); the
 * next race mints a new one (next track, count again).
 */
internal object InvocationKeys {
    private val sequence = AtomicLong(0)

    fun next(extensionId: String): String =
        "$extensionId#${sequence.incrementAndGet()}"
}

/**
 * What one lane's answer is, for race ranking and diagnostics.
 * [UNVERIFIED_LOSSLESS] is a lossless answer whose identity the
 * gate could neither accept nor reject (identity-less or exact
 * title-only): it must outrank a lossy fallback so the host
 * duration probe gets to judge it, instead of being labelled
 * lossy and shadowed by an earlier lossy lane. It never wins
 * outright — only a probe pass (or a verified lane) plays it.
 */
internal enum class LaneAnswerKind(val rank: Int, val label: String) {
    NONE(0, "none"),
    LOSSY(1, "lossy"),
    UNKNOWN_CODEC(1, "unknown-codec"),
    UNVERIFIED_LOSSLESS(2, "lossless-unverified (host probe)"),
    VERIFIED_LOSSLESS(3, "lossless"),
}

/** Candidate order for a finished race, pure for testing. */
internal object LaneRaceRanking {
    /**
     * Indices into [kindsInPriorityOrder] (one per lane, in user
     * priority order) in the order candidates should be tried:
     * verified lossless, then unverified lossless (probe first),
     * then lossy/unknown fallbacks, priority order inside each
     * tier. Lanes with no answer are excluded. Trying the next
     * candidate when a probe fails keeps the lossy fallback
     * instead of losing it to a rejected identity-less file.
     */
    fun candidateOrder(
        kindsInPriorityOrder: List<LaneAnswerKind>,
    ): List<Int> = kindsInPriorityOrder.indices
        .filter { kindsInPriorityOrder[it].rank > 0 }
        .sortedWith(
            compareByDescending<Int> { kindsInPriorityOrder[it].rank }
                .thenBy { it },
        )
}

/** Per-lane diagnostic wording, pure for testing. */
internal object LaneDiagnostics {
    /**
     * Exact transport cause for diagnostics: exception class and
     * message, bounded. A bare "proxy http error" (the script's
     * status-0 spelling) cannot distinguish a dead proxy from a
     * DNS failure from a TLS reset, and every audit then guesses.
     */
    fun transportText(failure: Throwable): String {
        val message = failure.message
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.take(120)
            ?.takeIf { it.isNotEmpty() }
        return if (message == null) {
            "transport (${failure.javaClass.simpleName})"
        } else {
            "transport (${failure.javaClass.simpleName}: $message)"
        }
    }

    /** Elapsed at tenth-of-a-second precision, never a bare 0s. */
    fun elapsedText(elapsedMs: Long): String =
        if (elapsedMs < 100L) {
            "<0.1s"
        } else {
            String.format(
                Locale.ROOT, "%.1fs",
                elapsedMs.coerceAtLeast(0L) / 1_000.0,
            )
        }

    /**
     * Why a lane produced no (usable) answer: the script's named
     * reason, the last three HTTP events (host refusals included,
     * so a circuit-open/deadline/quota cut names itself), and the
     * lane failure when it adds anything. A lane that made no
     * request at all says so — that is the not-configured /
     * cooled-down / no-match-before-network shape, which used to
     * render as an unexplained `[none]` at 0s.
     */
    fun fateText(
        namedReason: String?,
        failure: String?,
        events: List<LaneHttpEvent>,
    ): String {
        val parts = mutableListOf<String>()
        namedReason?.takeIf { it.isNotBlank() }?.let { parts += it }
        if (events.isNotEmpty()) {
            parts += events.takeLast(3)
                .joinToString(" > ") { it.describe() }
        }
        failure?.takeIf { it.isNotBlank() }?.let { text ->
            // "host cut: <host> <reason>" restates the refusal
            // event already shown; keep only new information.
            val core = text.removePrefix("host cut: ")
            if (parts.none { core in it || it in text }) {
                parts += text
            }
        }
        if (events.isEmpty() && namedReason.isNullOrBlank()) {
            // Exact fact only: conflating not-configured /
            // cooled-down / no-match hid the real cause and
            // sent every audit guessing. A named reason from
            // the script stands alone.
            parts += "no request made (provider returned " +
                "empty before network)"
        }
        return parts.joinToString("; ")
    }
}

/**
 * Which lane failures are runtime faults worth quarantining.
 *
 * A lane that returns no answer because a provider was down,
 * slow, or had no match is ordinary race weather and must
 * never quarantine the extension. A lane whose child runtime
 * faulted — sandbox Error (OOM, stack overflow), an
 * [ExtensionFault], or a failure to even start (compile/load)
 * — is the same evidence the main runtime path quarantines
 * on, and race children used to discard it: the extension was
 * recompiled and re-crashed on every track with no backoff.
 * Cancellation is never a fault; it is rethrown by the lane.
 */
internal object LaneFaults {
    /** True for failures that must propagate, never be recorded. */
    fun isCancellation(failure: Throwable): Boolean =
        failure is kotlinx.coroutines.CancellationException ||
            failure is InterruptedException

    /**
     * True when this lane failure should record one quarantine
     * fault for the extension. [started] is false when the
     * child never finished starting; [childFaulted] is the
     * child runtime's own fault record, when it set one.
     */
    fun isQuarantineFault(
        started: Boolean,
        failure: Throwable,
        childFaulted: String?,
    ): Boolean = when {
        isCancellation(failure) -> false
        childFaulted != null -> true
        failure is ExtensionFault -> true
        failure is Error -> true
        !started -> true
        else -> false
    }

    /** Bounded fault reason for the quarantine diagnostic. */
    fun reason(
        laneCode: String,
        failure: Throwable,
        childFaulted: String?,
    ): String {
        val core = childFaulted
            ?: failure.message?.takeIf { it.isNotBlank() }
            ?: failure.javaClass.simpleName
        return "lane $laneCode faulted: ${core.take(160)}"
    }
}

/** Quota shared by a main runtime and all its race lanes. */
class SharedQuota(private val maxPerMinute: Int) {
    private val times = ArrayDeque<Long>()

    fun allow(nowMs: Long = System.currentTimeMillis()): Boolean {
        synchronized(times) {
            while (times.isNotEmpty() && nowMs - times.first() > 60_000L) {
                times.removeFirst()
            }
            if (times.size >= maxPerMinute) return false
            times.addLast(nowMs)
            return true
        }
    }
}

/** One HTTP outcome observed inside a lane, for diagnostics. */
data class LaneHttpEvent(
    val host: String,
    val status: Int?,
    val reason: String?,
) {
    fun describe(): String = when {
        reason != null -> "$host $reason"
        status != null -> "$host $status"
        else -> host
    }
}

/**
 * Per extension+host circuit breaker. A host that keeps failing
 * is answered locally with a synthetic 408 for a while instead
 * of re-burning lane budget on every track. 408 never cools a
 * script provider down and never counts as a failure itself;
 * 404 and other per-track 4xx do not count either (the host
 * answered, so they clear the streak). Half-open: after the
 * open window one probe is let through; an answer closes,
 * a counted failure reopens with backoff.
 *
 * Reform (2026-12-27, after GDStudio — the slow-but-working
 * NetEase leg, 11-13s answers — was benched for whole sessions):
 * the breaker was tuned for dead hosts and treated slow ones
 * the same. Now:
 * - Counting is per hook invocation (one track query), not per
 *   request: search+url+probe failures inside one invocation
 *   count once, via [record]'s invocation key.
 * - A timeout the host cap caused (granted timeout below the
 *   script's own ask, so the deadline reserve ended the
 *   request, not the server) never counts. A timeout after the
 *   server got at least the script's ask — including a lane
 *   floor above the ask, e.g. GDStudio's 16s — is real evidence.
 * - Thresholds are higher (5 transient failures / 4 timeouts,
 *   across distinct tracks) so a slow host with occasional
 *   503s keeps serving; successes clear the streak.
 * - Auth-gated hosts (401/403/429 — Monochrome's session gate)
 *   still open at 3 and keep the long 5min-doubling-to-30min
 *   backoff. Transient opens (timeout/transport/5xx) back off
 *   60s doubling to a 2min cap, so a bad patch costs at most
 *   ~2min of benching, never most of a session.
 * - Only auth-gated state persists across restarts (see
 *   [snapshot]); a transient open from yesterday must not
 *   bench today's first tracks.
 * - [check]'s refusal names the remaining bench time and the
 *   last counted reason, e.g. "circuit-open 90s last http-503",
 *   so diagnostics say how long and why instead of a bare
 *   host-circuit-open.
 */
class HostCircuitBreaker(
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    internal data class Record(
        var failures: Int = 0,
        var timeouts: Int = 0,
        var authFailures: Int = 0,
        var openUntilMs: Long = 0L,
        var authBackoffMs: Long = OPEN_MS,
        var transientBackoffMs: Long = TRANSIENT_OPEN_MS,
        var probeClaimedAtMs: Long = 0L,
        var probeInvocationKey: String? = null,
        var lastFailureAtMs: Long = 0L,
        val countedKeys: LinkedHashSet<String> = linkedSetOf(),
        var lastReason: String = "",
        /** True when the current open (or streak) is auth-gated. */
        var authGated: Boolean = false,
        /** Invocation key of the last counted failure. */
        var lastCountedKey: String? = null,
    )

    private val records = mutableMapOf<String, Record>()

    /**
     * Non-null refusal reason when the circuit is open, naming
     * the remaining bench seconds and the last counted reason:
     * "circuit-open 90s last http-503".
     */
    @Synchronized
    fun check(
        extensionId: String,
        host: String,
        invocationKey: String? = null,
        explicitProbe: Boolean = false,
    ): String? {
        val record = records[key(extensionId, host)] ?: return null
        if (record.openUntilMs <= 0L) return null
        val now = nowMs()
        // An explicit probe without an invocation identity
        // cannot hold a lease scoped to one ask; it is treated
        // as an ordinary call rather than letting every null-key
        // caller through the bench.
        if (explicitProbe && invocationKey != null) {
            // A 429 bench is a real per-network budget (arcod:
            // 14 searches/min), not a stale verdict: even an
            // explicit picker probe must not spend another
            // search inside it, or every picker open re-trips
            // the limit it is waiting out.
            if (record.lastReason == "http-429" &&
                record.openUntilMs > now
            ) {
                return refusal(record, record.openUntilMs - now)
            }
            // Explicit user ask (format picker): one probe
            // invocation goes through now instead of waiting
            // out the bench; its outcome records normally.
            if (record.probeClaimedAtMs > 0L &&
                now - record.probeClaimedAtMs < PROBE_LEASE_MS &&
                invocationKey != null &&
                invocationKey != record.probeInvocationKey
            ) {
                return refusal(
                    record,
                    record.probeClaimedAtMs + PROBE_LEASE_MS - now,
                )
            }
            record.probeClaimedAtMs = now
            record.probeInvocationKey = invocationKey
            return null
        }
        if (record.openUntilMs <= now) {
            // Half-open: one probe at a time, with a lease so a
            // cancelled probe cannot wedge the circuit forever.
            if (record.probeClaimedAtMs > 0L &&
                now - record.probeClaimedAtMs < PROBE_LEASE_MS &&
                !(invocationKey != null &&
                    invocationKey == record.probeInvocationKey)
            ) {
                return refusal(
                    record,
                    record.probeClaimedAtMs + PROBE_LEASE_MS - now,
                )
            }
            record.probeClaimedAtMs = now
            record.probeInvocationKey = invocationKey
            return null
        }
        return refusal(record, record.openUntilMs - now)
    }

    private fun refusal(record: Record, remainingMs: Long): String {
        val seconds = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
        return if (record.lastReason.isBlank()) {
            "circuit-open ${seconds}s"
        } else {
            "circuit-open ${seconds}s last ${record.lastReason}"
        }
    }

    /**
     * Records one request outcome. [invocationKey] identifies
     * the hook invocation (one track query): repeated counted
     * failures for the same extension+host inside one invocation
     * count once. Null keys never dedupe (legacy callers/tests).
     * [hostCapped] marks a timeout the host deadline cap caused
     * (granted below the script's ask); it never counts.
     */
    @Synchronized
    fun record(
        extensionId: String,
        host: String,
        status: Int?,
        failure: Throwable?,
        invocationKey: String? = null,
        hostCapped: Boolean = false,
    ) {
        val record = records.getOrPut(key(extensionId, host)) { Record() }
        if (status == 408) {
            // Host refusal, never evidence — but it must release
            // a probe lease it consumed, or everyone else is
            // refused up to a minute on zero evidence.
            record.probeClaimedAtMs = 0L
            record.probeInvocationKey = null
            return
        }
        // Cancellation / policy refusal is not host evidence:
        // a cancelled lane or a SafeNet refusal used to count
        // as "transport" and bench healthy hosts.
        if (failure is kotlinx.coroutines.CancellationException ||
            failure is InterruptedException ||
            failure is IllegalArgumentException ||
            // InterruptedIOException that is not a timeout
            // spelling is a cancelled lane, not host evidence.
            (failure is java.io.InterruptedIOException &&
                !HookSoftDeadline.isHostTimeout(failure))
        ) {
            record.probeClaimedAtMs = 0L
            record.probeInvocationKey = null
            return
        }
        val now = nowMs()
        // Streak decay: failures spread over a whole process
        // lifetime must not open the circuit on a rare host.
        if (record.openUntilMs <= now &&
            (record.failures > 0 || record.timeouts > 0 ||
                record.authFailures > 0) &&
            now - record.lastFailureAtMs > STREAK_DECAY_MS
        ) {
            clear(record)
        }
        val timeout = failure != null &&
            HookSoftDeadline.isHostTimeout(failure)
        if (timeout && hostCapped) {
            record.probeClaimedAtMs = 0L
            record.probeInvocationKey = null
            return // host decision, not the server's
        }
        // DNS-dead host (UnknownHostException, e.g. the
        // NXDOMAIN qbz-api.fly.dev): the name no longer
        // exists, so five tracks of evidence only burn five
        // tracks. One strike opens the flat transient bench;
        // the picker explicit probe still pierces it, and a
        // probe success closes it. SafeNet's LocalAddress is
        // a policy refusal subclass and never counts.
        val dnsDead = failure is java.net.UnknownHostException &&
            failure !is SafeNet.LocalAddress
        // 429 is a rate budget, not an auth gate: one answer
        // opens a flat short bench shared by every extension
        // hitting this host (Lossless FLAC's Qobuz lane and
        // the Qobuz extension share arcod.xyz), never the
        // 5min-doubling auth bench that kept lossless away
        // for 203s after the minute window had reset. Not
        // persisted: the budget is per minute, not per day.
        if (status == 429) {
            if (invocationKey != null &&
                invocationKey in record.countedKeys
            ) {
                return
            }
            record.failures += 1
            record.lastFailureAtMs = now
            record.lastReason = "http-429"
            record.authGated = false
            record.openUntilMs = now + RATE_LIMIT_OPEN_MS
            record.probeClaimedAtMs = 0L
            record.probeInvocationKey = null
            if (invocationKey != null) {
                record.countedKeys += invocationKey
                while (record.countedKeys.size > 16) {
                    record.countedKeys.remove(record.countedKeys.first())
                }
            }
            return
        }
        val auth = status != null && status in COUNTED_STATUSES
        val counted = when {
            failure != null -> true
            status == null -> false
            auth -> true
            status >= 500 -> true
            else -> false
        }
        if (!counted) {
            // Any real HTTP answer that is not a counted failure
            // proves the host is alive — including a per-track
            // 404 during a half-open probe, which used to leave
            // the probe lease held and refuse the rest of the
            // invocation.
            if (status != null) {
                // A 2xx search answer must not erase an auth
                // streak earned at the stream endpoint (the
                // Monochrome 200-search/401-stream shape made
                // the auth bench unreachable). A probe success
                // (circuit was open) clears everything.
                val wasOpen = record.openUntilMs > 0L
                val authStreak = record.authFailures
                clear(record)
                if (!wasOpen && authStreak > 0) {
                    record.authFailures = authStreak
                    record.authGated = true
                    record.lastFailureAtMs = now
                }
            }
            return
        }
        if (invocationKey != null &&
            invocationKey in record.countedKeys
        ) {
            // Same track, same host: already counted once. Keep
            // the freshest reason for diagnostics, change nothing
            // else (in particular, no second backoff doubling).
            record.lastReason = reason(
                timeout, failure, status,
                failure is java.net.UnknownHostException &&
                    failure !is SafeNet.LocalAddress,
            )
            return
        }
        record.lastCountedKey = invocationKey
        if (invocationKey != null) {
            record.countedKeys += invocationKey
            while (record.countedKeys.size > 16) {
                record.countedKeys.remove(
                    record.countedKeys.first(),
                )
            }
        }
        record.lastFailureAtMs = now
        record.failures += 1
        if (timeout) record.timeouts += 1
        if (auth) record.authFailures += 1
        record.authGated = auth
        record.lastReason = reason(timeout, failure, status, dnsDead)
        val wasProbe = record.openUntilMs > 0L &&
            record.probeClaimedAtMs > 0L
        val authOpen = record.authFailures >= MAX_AUTH_FAILURES
        val transientOpen = record.timeouts >= MAX_TIMEOUTS ||
            record.failures >= MAX_FAILURES
        val shouldOpen = wasProbe || authOpen || transientOpen || dnsDead
        if (!shouldOpen) return
        // Backoff by the threshold actually met, not by the
        // latest failure: 4x503 + 1x401 used to earn the
        // 5-30min auth bench and persistence.
        if (authOpen) {
            record.openUntilMs = now + record.authBackoffMs
            record.authBackoffMs =
                (record.authBackoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        } else {
            record.openUntilMs = now + record.transientBackoffMs
            record.transientBackoffMs = (record.transientBackoffMs * 2)
                .coerceAtMost(TRANSIENT_MAX_BACKOFF_MS)
        }
        record.probeClaimedAtMs = 0L
        record.probeInvocationKey = null
    }

    private fun reason(
        timeout: Boolean,
        failure: Throwable?,
        status: Int?,
        dnsDead: Boolean = false,
    ): String = when {
        dnsDead -> "dns"
        timeout -> "host-timeout"
        failure != null -> "transport"
        else -> "http-$status"
    }

    private fun clear(record: Record) {
        record.failures = 0
        record.timeouts = 0
        record.authFailures = 0
        record.openUntilMs = 0L
        record.authBackoffMs = OPEN_MS
        record.transientBackoffMs = TRANSIENT_OPEN_MS
        record.probeClaimedAtMs = 0L
        record.probeInvocationKey = null
        record.authGated = false
        record.lastCountedKey = null
        record.lastFailureAtMs = 0L
        record.countedKeys.clear()
    }

    /** User reset (Sources screen): every circuit closes now. */
    @Synchronized
    fun clearAll() {
        records.clear()
    }

    /**
     * Snapshot for persistence: key to compact record text.
     * Only auth-gated records persist — a session-gated host is
     * still gated after a restart, while a transient open
     * (timeout/transport/5xx) is exactly the state that must
     * not bench the next launch's first tracks.
     */
    @Synchronized
    fun snapshot(): Map<String, String> = records
        .filterValues {
            it.authFailures >= MAX_AUTH_FAILURES &&
                it.openUntilMs > nowMs()
        }
        .mapValues { (_, r) ->
            listOf(
                r.failures, r.timeouts, r.openUntilMs,
                r.authBackoffMs, r.lastReason, r.authFailures,
                r.transientBackoffMs, 1,
            ).joinToString(" ")
        }

    @Synchronized
    fun restore(snapshot: Map<String, String>) {
        snapshot.forEach { (key, text) ->
            val parts = text.split(' ')
            if (parts.size < 4) return@forEach
            val lastReason = parts.getOrNull(4).orEmpty()
            // Pre-reform snapshots persisted transient opens too;
            // drop those on upgrade instead of restoring the
            // bench. Auth reasons (http-401/403/429) restore.
            val authGated = parts.getOrNull(7)?.toIntOrNull() == 1 ||
                lastReason in AUTH_REASONS
            if (!authGated) return@forEach
            records[key.substringAfterLast('|')] = Record(
                failures = parts[0].toIntOrNull() ?: 0,
                timeouts = parts[1].toIntOrNull() ?: 0,
                authFailures = parts.getOrNull(5)?.toIntOrNull()
                    ?: (parts[0].toIntOrNull() ?: 0),
                openUntilMs = parts[2].toLongOrNull() ?: 0L,
                authBackoffMs = parts[3].toLongOrNull() ?: OPEN_MS,
                transientBackoffMs = parts.getOrNull(6)?.toLongOrNull()
                    ?: TRANSIENT_OPEN_MS,
                lastReason = lastReason,
                authGated = true,
            )
        }
    }

    // Per host, shared across extensions: two extensions
    // walking the same upstream (arcod.xyz via Lossless
    // FLAC's Qobuz lane and via the Qobuz extension) share
    // one rate budget and one bench, so one tripping 429
    // stops the other spending searches into the same wall.
    @Suppress("UNUSED_PARAMETER")
    private fun key(extensionId: String, host: String) = host

    companion object {
        /** Transient failures (distinct tracks) before opening. */
        const val MAX_FAILURES = 5

        /** Timeouts (distinct tracks) before opening. */
        const val MAX_TIMEOUTS = 4

        /** 401/403/429 answers before opening (gated host). */
        const val MAX_AUTH_FAILURES = 3

        /** First auth-gated open window. */
        const val OPEN_MS = 5 * 60_000L

        /** Auth-gated backoff ceiling. */
        const val MAX_BACKOFF_MS = 30 * 60_000L

        /** First transient open window. */
        const val TRANSIENT_OPEN_MS = 60_000L

        /**
         * Transient ceiling = first window: a probe failure
         * reopens flat 60s, never doubling into a session-long
         * bench one failure every two minutes.
         */
        const val TRANSIENT_MAX_BACKOFF_MS = 60_000L

        /** Failure streaks older than this decay away. */
        const val STREAK_DECAY_MS = 10 * 60_000L

        const val PROBE_LEASE_MS = 60_000L
        private val COUNTED_STATUSES = setOf(401, 403)
        /** Flat 429 bench: just past the per-minute budget window. */
        const val RATE_LIMIT_OPEN_MS = 65_000L
        private val AUTH_REASONS =
            setOf("http-401", "http-403")
    }
}

/**
 * Copy-on-write storage overlay for one race lane: seeded from a
 * snapshot of the real store (cooldowns and caches honoured),
 * writes stay private until the race merges them, so concurrent
 * lanes cannot tear the shared file or lose each other's
 * read-modify-write updates.
 */
internal class OverlayStorage(
    seed: Map<String, String>,
) : Storage {
    private val map = java.util.concurrent.ConcurrentHashMap(seed)
    private val dirty = mutableMapOf<String, String?>()

    override fun get(key: String): String? = map[key]

    override fun set(key: String, json: String) {
        map[key] = json
        synchronized(dirty) { dirty[key] = json }
    }

    override fun remove(key: String) {
        map.remove(key)
        synchronized(dirty) { dirty[key] = null }
    }

    override fun size(): Int =
        map.entries.sumOf { it.key.length + it.value.length }

    /** Keys this lane wrote; null value = removed. */
    fun dirtyEntries(): Map<String, String?> =
        synchronized(dirty) { dirty.toMap() }
}

/**
 * Merges lane overlays back into the real store after a race:
 * the winner lane's writes land, and `health.cooldowns` is
 * union-merged from every lane (per-key latest expiry) because
 * benching evidence from losing lanes is exactly what should
 * persist. Pure given the current stored cooldown text.
 */
internal object LaneStorageMerge {
    const val COOLDOWNS_KEY = "health.cooldowns"
    const val VERIFY_STATE_KEY = "umtify.verifyState.v1"

    /**
     * Storage keys a race lane writes about its own provider
     * whose evidence must survive losing the race: a cleared
     * dead session, a needs-verify mark, the lane diagnostic,
     * a catalogue hit cache for the audio hook, renewal and
     * rate-limit bookkeeping. Each lane writes only its own
     * provider's keys, so applying every lane's dirty entries
     * cannot tear another lane's state; the one key every
     * lane writes, [VERIFY_STATE_KEY], is merged per
     * provider instead (see [mergeVerifyStates]).
     */
    fun isLaneSharedKey(key: String): Boolean =
        key.endsWith("_session") ||
            key.startsWith("diag_") ||
            key.startsWith("hit_cache_") ||
            key.startsWith("renew_checked_") ||
            key.startsWith("renew_attempt_") ||
            key == "verify_limit_until" ||
            key == "verify_server_limit_until" ||
            key == "qobuz_unavailable_until"

    /**
     * Per-provider union of verify-state texts: a provider
     * any lane marked needs-verify stays needs-verify (a
     * dead session cleared in a losing lane must not be
     * overwritten by the winner lane's stale verified copy),
     * otherwise the latest verifiedAt wins. Null when no
     * text parses — the caller leaves the stored state
     * untouched.
     */
    fun mergeVerifyStates(texts: List<String?>): String? {
        val providers = mutableMapOf<String, JsonObject>()
        var updatedAt = 0L
        var sawAny = false
        texts.forEach { text ->
            if (text.isNullOrBlank()) return@forEach
            val obj = runCatching {
                ExtJson.parseToJsonElement(text) as? JsonObject
            }.getOrNull() ?: return@forEach
            val entries = obj["providers"] as? JsonObject
                ?: return@forEach
            sawAny = true
            val at = (obj["updatedAt"] as? JsonPrimitive)
                ?.content?.toLongOrNull() ?: 0L
            if (at > updatedAt) updatedAt = at
            entries.forEach { (key, value) ->
                val entry = value as? JsonObject ?: return@forEach
                val current = providers[key]
                providers[key] = when {
                    current == null -> entry
                    verifyStatus(entry) == "needs-verify" &&
                        verifyStatus(current) != "needs-verify" -> entry
                    verifyStatus(current) == "needs-verify" &&
                        verifyStatus(entry) != "needs-verify" -> current
                    verifyAt(entry) >= verifyAt(current) -> entry
                    else -> current
                }
            }
        }
        if (!sawAny || providers.isEmpty()) return null
        return JsonObject(
            mapOf(
                "v" to JsonPrimitive(1),
                "updatedAt" to JsonPrimitive(updatedAt),
                "providers" to JsonObject(providers),
            ),
        ).toString()
    }

    private fun verifyStatus(entry: JsonObject): String? =
        (entry["status"] as? JsonPrimitive)?.content

    private fun verifyAt(entry: JsonObject): Long =
        (entry["verifiedAt"] as? JsonPrimitive)
            ?.content?.toLongOrNull() ?: 0L

    /**
     * Cooldown entries as scripts actually store them: an object
     * per key (`{"until":<epoch-ms>,"reason":"..."}` — the
     * Lossless FLAC shape) or, legacy, a bare epoch-ms number.
     * The winning (latest-expiry) entry is preserved verbatim,
     * reason included. Parsing only numbers merged every real
     * cooldown map to `{}` and wrote that back, wiping the
     * script's cooldowns after every race. No valid entry in
     * any text returns null — the caller leaves the stored map
     * untouched instead of overwriting it with an empty one.
     */
    fun mergeCooldowns(texts: List<String?>): String? {
        val merged = mutableMapOf<String, Pair<Long, JsonElement>>()
        texts.forEach { text ->
            if (text.isNullOrBlank()) return@forEach
            val obj = runCatching {
                ExtJson.parseToJsonElement(text) as? JsonObject
            }.getOrNull() ?: return@forEach
            obj.forEach { (key, value) ->
                val expiry = expiryOf(value) ?: return@forEach
                val current = merged[key]
                if (current == null || expiry > current.first) {
                    merged[key] = expiry to value
                }
            }
        }
        if (merged.isEmpty()) return null
        return JsonObject(
            merged.mapValues { it.value.second },
        ).toString()
    }

    private fun expiryOf(value: JsonElement): Long? {
        val raw = when (value) {
            is JsonPrimitive -> value.content
            is JsonObject ->
                (value["until"] as? JsonPrimitive)?.content
            else -> null
        } ?: return null
        return raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
    }
}
