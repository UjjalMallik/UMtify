package com.music.bitchord.extensions

import kotlinx.serialization.json.JsonPrimitive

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
    /** Lane ceiling; providers past it share one grouped tail lane. */
    const val MAX_LANES = 8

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
     * toggle is explicitly stored false gets no lane, and future
     * providers added to the list automatically get lanes.
     */
    fun lanes(
        manifest: Manifest,
        storedPriorityJson: String?,
        storedSetting: (String) -> String?,
    ): List<ProviderLane>? {
        val priority = prioritySetting(manifest) ?: return null
        val codes = parseCodes(storedPriorityJson)
            .ifEmpty { parseCodes(priority.default?.toString()) }
            .filter { code ->
                val toggle = manifest.settings.firstOrNull {
                    it.key == "${code}_enabled"
                } ?: return@filter true
                // Explicit stored false (JSON text) removes the lane;
                // absent keeps the manifest default in force.
                val stored = storedSetting(toggle.key)?.trim()
                stored == null || stored != "false"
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
            codes.filter { it !in group }.forEach { other ->
                val toggleKey = "${other}_enabled"
                if (manifest.settings.any { it.key == toggleKey }) {
                    overrides[toggleKey] = "false"
                }
            }
            ProviderLane(code = group.joinToString("+"), overrides = overrides)
        }
    }
}

/** Quota shared by a main runtime and all its race lanes. */
internal class SharedQuota(private val maxPerMinute: Int) {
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
internal data class LaneHttpEvent(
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
 * (timeout, transport error, 401/403/429/5xx — Monochrome's
 * session gate is exactly this) is answered locally with a
 * synthetic 408 for a while instead of re-burning lane budget on
 * every track. 408 never cools a script provider down and never
 * counts as a failure itself; 404 and other per-track 4xx do not
 * count either. Half-open: after the open window one probe is
 * let through; success closes, failure reopens with backoff.
 */
internal class HostCircuitBreaker(
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    internal data class Record(
        var failures: Int = 0,
        var timeouts: Int = 0,
        var openUntilMs: Long = 0L,
        var backoffMs: Long = OPEN_MS,
        var probeClaimedAtMs: Long = 0L,
        var lastReason: String = "",
    )

    private val records = mutableMapOf<String, Record>()

    /** Non-null refusal reason when the circuit is open. */
    @Synchronized
    fun check(extensionId: String, host: String): String? {
        val record = records[key(extensionId, host)] ?: return null
        val now = nowMs()
        if (record.openUntilMs <= now) {
            // Half-open: one probe at a time, with a lease so a
            // cancelled probe cannot wedge the circuit forever.
            if (record.openUntilMs > 0L &&
                now - record.probeClaimedAtMs < PROBE_LEASE_MS &&
                record.probeClaimedAtMs > 0L
            ) {
                return "circuit-open"
            }
            if (record.openUntilMs > 0L) record.probeClaimedAtMs = now
            return null
        }
        return "circuit-open"
    }

    @Synchronized
    fun record(
        extensionId: String,
        host: String,
        status: Int?,
        failure: Throwable?,
    ) {
        if (status == 408) return // host refusal, never evidence
        val record = records.getOrPut(key(extensionId, host)) { Record() }
        val now = nowMs()
        val counted = when {
            failure != null -> true
            status == null -> false
            status < 400 -> false
            status in COUNTED_STATUSES -> true
            status >= 500 -> true
            else -> false
        }
        if (!counted) {
            if (status != null && status < 400) {
                record.failures = 0
                record.timeouts = 0
                record.openUntilMs = 0L
                record.backoffMs = OPEN_MS
                record.probeClaimedAtMs = 0L
            }
            return
        }
        val timeout = failure != null &&
            HookSoftDeadline.isHostTimeout(failure)
        record.failures += 1
        if (timeout) record.timeouts += 1
        record.lastReason = when {
            timeout -> "host-timeout"
            failure != null -> "transport"
            else -> "http-$status"
        }
        val wasOpen = record.openUntilMs > 0L &&
            record.probeClaimedAtMs > 0L
        if (wasOpen || record.failures >= MAX_FAILURES ||
            record.timeouts >= MAX_TIMEOUTS
        ) {
            record.openUntilMs = now + record.backoffMs
            record.backoffMs =
                (record.backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
            record.probeClaimedAtMs = 0L
        }
    }

    /** Snapshot for persistence: key to compact record text. */
    @Synchronized
    fun snapshot(): Map<String, String> = records.mapValues { (_, r) ->
        listOf(
            r.failures, r.timeouts, r.openUntilMs, r.backoffMs,
            r.lastReason,
        ).joinToString(" ")
    }

    @Synchronized
    fun restore(snapshot: Map<String, String>) {
        snapshot.forEach { (key, text) ->
            val parts = text.split(' ')
            if (parts.size < 4) return@forEach
            records[key] = Record(
                failures = parts[0].toIntOrNull() ?: 0,
                timeouts = parts[1].toIntOrNull() ?: 0,
                openUntilMs = parts[2].toLongOrNull() ?: 0L,
                backoffMs = parts[3].toLongOrNull() ?: OPEN_MS,
                lastReason = parts.getOrNull(4).orEmpty(),
            )
        }
    }

    private fun key(extensionId: String, host: String) =
        "$extensionId|$host"

    companion object {
        const val MAX_FAILURES = 3
        const val MAX_TIMEOUTS = 2
        const val OPEN_MS = 5 * 60_000L
        const val MAX_BACKOFF_MS = 30 * 60_000L
        const val PROBE_LEASE_MS = 60_000L
        private val COUNTED_STATUSES = setOf(401, 403, 429)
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

    /** Cooldown map expiry values are epoch-ms numbers in JSON. */
    fun mergeCooldowns(texts: List<String?>): String? {
        val merged = mutableMapOf<String, Long>()
        var sawAny = false
        texts.forEach { text ->
            if (text.isNullOrBlank()) return@forEach
            val obj = runCatching {
                ExtJson.parseToJsonElement(text)
                    as? kotlinx.serialization.json.JsonObject
            }.getOrNull() ?: return@forEach
            sawAny = true
            obj.forEach { (key, value) ->
                val expiry = (value as? JsonPrimitive)
                    ?.content?.toLongOrNull() ?: return@forEach
                val current = merged[key]
                if (current == null || expiry > current) {
                    merged[key] = expiry
                }
            }
        }
        if (!sawAny) return null
        return merged.entries.joinToString(
            prefix = "{", postfix = "}",
        ) { (key, expiry) -> "\"$key\":$expiry" }
    }
}
