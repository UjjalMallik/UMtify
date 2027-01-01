package com.music.bitchord

import com.music.bitchord.extensions.ActionRequest
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.HostCircuitBreaker
import com.music.bitchord.extensions.HookSoftDeadline
import com.music.bitchord.extensions.InvocationKeys
import com.music.bitchord.extensions.LaneAnswerKind
import com.music.bitchord.extensions.LaneDiagnostics
import com.music.bitchord.extensions.LaneHttpEvent
import com.music.bitchord.extensions.LaneRaceRanking
import com.music.bitchord.extensions.LaneStorageMerge
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.extensions.ProviderLanes
import com.music.bitchord.extensions.Setting
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parallel provider race (2026-12-26, user decision): all
 * providers in an extension's priority list are searched
 * concurrently, whichever returns lossless is picked, future
 * providers in the list get lanes automatically, and the slow
 * NetEase/GDStudio lane gets a real 15-20s allowance.
 */
class ProviderRaceTest {

    private fun losslessManifest() = Manifest(
        id = "audio.lossless.flac",
        name = "Lossless FLAC",
        version = "1.1.0",
        author = "test",
        actions = listOf(
            ActionRequest("audio.source"),
            ActionRequest("download.source"),
            ActionRequest("network"),
        ),
        settings = listOf(
            Setting(
                key = "audio_priority",
                type = "text",
                label = "Priority",
                default = JsonPrimitive(
                    "netease,tidal,qobuz,deezer,qobuz_backup," +
                        "jiosaavn,qqmusic,amazon,youtube",
                ),
            ),
            Setting(
                key = "netease_enabled", type = "toggle",
                label = "NetEase", default = JsonPrimitive(true),
            ),
            Setting(
                key = "tidal_enabled", type = "toggle",
                label = "Tidal", default = JsonPrimitive(true),
            ),
            Setting(key = "monochrome_enabled", type = "toggle", label = "Mono"),
            Setting(
                key = "qobuz_backup_enabled", type = "toggle",
                label = "Qobuz backup", default = JsonPrimitive(false),
            ),
            Setting(key = "jiosaavn_enabled", type = "toggle", label = "Jio"),
            Setting(
                key = "amazon_enabled", type = "toggle",
                label = "Amazon", default = JsonPrimitive(true),
            ),
            Setting(
                key = "youtube_enabled", type = "toggle",
                label = "YouTube", default = JsonPrimitive(true),
            ),
        ),
    )

    @Test
    fun `every enabled provider gets its own lane`() {
        val lanes = ProviderLanes.lanes(
            losslessManifest(), null,
        ) { null } ?: throw AssertionError("lanes expected")
        // qobuz_backup is disabled by manifest default and gets
        // no lane; amazon and youtube are separate lanes, never
        // one grouped sequential walk.
        assertEquals(
            listOf(
                "netease", "tidal", "qobuz", "deezer",
                "jiosaavn", "qqmusic", "amazon", "youtube",
            ),
            lanes.map { it.code },
        )
    }

    @Test
    fun `manifest default false is honoured and stored value wins`() {
        // Absent stored value: the default-false provider is out,
        // and every other lane suppresses its toggle explicitly.
        val byDefault = ProviderLanes.lanes(
            losslessManifest(), null,
        ) { null } ?: throw AssertionError("lanes expected")
        assertFalse(byDefault.any { it.code == "qobuz_backup" })
        assertEquals(
            "false",
            byDefault.first { it.code == "tidal" }
                .overrides["qobuz_backup_enabled"],
        )
        // Stored true re-enables it: all nine providers race,
        // each in its own lane (no grouped tail).
        val storedOn = ProviderLanes.lanes(
            losslessManifest(), null,
        ) { key -> if (key == "qobuz_backup_enabled") "true" else null }
            ?: throw AssertionError("lanes expected")
        assertEquals(9, storedOn.size)
        assertEquals(
            listOf(
                "netease", "tidal", "qobuz", "deezer",
                "qobuz_backup", "jiosaavn", "qqmusic",
                "amazon", "youtube",
            ),
            storedOn.map { it.code },
        )
        // Stored false beats a default-true toggle.
        val storedOff = ProviderLanes.lanes(
            losslessManifest(), null,
        ) { key -> if (key == "amazon_enabled") "false" else null }
            ?: throw AssertionError("lanes expected")
        assertFalse(storedOff.any { it.code == "amazon" })
        assertTrue(storedOff.any { it.code == "youtube" })
    }

    @Test
    fun `future providers added to the list get lanes automatically`() {
        val lanes = ProviderLanes.lanes(
            losslessManifest(),
            "\"netease,newprovider,tidal\"",
        ) { null } ?: throw AssertionError("lanes expected")
        assertEquals(
            listOf("netease", "newprovider", "tidal"),
            lanes.map { it.code },
        )
        assertEquals(
            "\"newprovider\"",
            lanes[1].overrides["audio_priority"],
        )
    }

    @Test
    fun `lane overrides suppress other providers including auto-insert`() {
        val lanes = ProviderLanes.lanes(
            losslessManifest(), null,
        ) { null } ?: throw AssertionError("lanes expected")
        val tidal = lanes.first { it.code == "tidal" }
        assertEquals("\"tidal\"", tidal.overrides["audio_priority"])
        // NetEase auto-inserts itself when absent; its toggle must
        // be off in every other lane.
        assertEquals("false", tidal.overrides["netease_enabled"])
        assertEquals("false", tidal.overrides["jiosaavn_enabled"])
        // Sub-toggle inside the tidal leg stays alone.
        assertFalse(tidal.overrides.containsKey("monochrome_enabled"))
        assertFalse(tidal.overrides.containsKey("tidal_enabled"))
    }

    @Test
    fun `removed and disabled providers get no lane`() {
        val lanes = ProviderLanes.lanes(
            losslessManifest(),
            "\"tidal,jiosaavn,netease\"",
        ) { key -> if (key == "jiosaavn_enabled") "false" else null }
            ?: throw AssertionError("lanes expected")
        assertEquals(listOf("tidal", "netease"), lanes.map { it.code })
    }

    @Test
    fun `extension without priority list keeps legacy path`() {
        val qobuz = Manifest(
            id = "io.github.you.qobuz",
            name = "Qobuz",
            version = "1.0.4",
            author = "test",
            actions = listOf(ActionRequest("audio.source")),
            settings = listOf(
                Setting(
                    key = "quality", type = "choice", label = "Quality",
                    default = JsonPrimitive("hi-res"),
                ),
            ),
        )
        assertNull(ProviderLanes.lanes(qobuz, null) { null })
    }

    @Test
    fun `lane floor gives GDStudio its real time`() {
        // Script asks 3.4s, lane floor 16s, 17s download budget:
        // granted timeout reaches the floor, bounded by usable.
        assertEquals(
            15_500,
            HookSoftDeadline.requestCapMs(
                requestedMs = 3_400,
                remainingMs = 17_000L,
                budgetMs = 17_000L,
                floorMs = 16_000,
            ),
        )
        // Without the floor the leg floor (3.5s) still binds.
        assertEquals(
            3_500,
            HookSoftDeadline.requestCapMs(
                requestedMs = 3_400,
                remainingMs = 17_000L,
                budgetMs = 17_000L,
            ),
        )
    }

    @Test
    fun `circuit breaker opens on session gate and half opens`() {
        var now = 1_000_000L
        val breaker = HostCircuitBreaker { now }
        repeat(3) {
            breaker.record("ext", "tracks.monochrome.st", 401, null)
        }
        // Diagnostic names remaining bench time and last reason.
        assertEquals(
            "circuit-open 300s last http-401",
            breaker.check("ext", "tracks.monochrome.st"),
        )
        // Per-track 404s and host 408s never count.
        repeat(5) {
            breaker.record("ext", "music.163.com", 404, null)
            breaker.record("ext", "music.163.com", 408, null)
        }
        assertNull(breaker.check("ext", "music.163.com"))
        // After the open window one probe is let through; success
        // closes the circuit.
        now += HostCircuitBreaker.OPEN_MS + 1
        assertNull(breaker.check("ext", "tracks.monochrome.st"))
        breaker.record("ext", "tracks.monochrome.st", 200, null)
        assertNull(breaker.check("ext", "tracks.monochrome.st"))
    }

    @Test
    fun `dns dead host benches on one strike and probe pierces`() {
        var now = 0L
        val breaker = HostCircuitBreaker { now }
        // NXDOMAIN-dead proxy (qbz-api.fly.dev shape): one
        // UnknownHostException is conclusive, not five tracks
        // of burned budget.
        breaker.record(
            "qobuz", "qbz-api.fly.dev", null,
            java.net.UnknownHostException(
                "Unable to resolve host \"qbz-api.fly.dev\"",
            ),
            invocationKey = "track-1",
        )
        assertEquals(
            "circuit-open 60s last dns",
            breaker.check("qobuz", "qbz-api.fly.dev"),
        )
        // Per-host: the failover host is untouched.
        assertNull(breaker.check("qobuz", "arcod.xyz"))
        // Explicit picker probe still pierces the bench.
        assertNull(
            breaker.check(
                "qobuz", "qbz-api.fly.dev",
                invocationKey = "track-2",
                explicitProbe = true,
            ),
        )
        // Probe success (host back) closes the circuit.
        breaker.record("qobuz", "qbz-api.fly.dev", 200, null)
        assertNull(breaker.check("qobuz", "qbz-api.fly.dev"))
    }

    @Test
    fun `timeouts need four tracks and bench flat sixty seconds`() {
        var now = 0L
        val breaker = HostCircuitBreaker { now }
        val timeout = java.net.SocketTimeoutException("host-timeout")
        // Slow-but-working: two or three timed-out tracks (the
        // old threshold was two requests) must not bench it.
        repeat(3) {
            breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
            assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
        }
        breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
        assertEquals(
            "circuit-open 60s last host-timeout",
            breaker.check("ext", "music-api.gdstudio.xyz"),
        )
        // Probe failure reopens flat 60s, never doubling.
        now += 60_001L
        assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
        breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
        assertEquals(
            "circuit-open 60s last host-timeout",
            breaker.check("ext", "music-api.gdstudio.xyz"),
        )
        now += 60_001L
        assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
        breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
        assertEquals(
            "circuit-open 60s last host-timeout",
            breaker.check("ext", "music-api.gdstudio.xyz"),
        )
    }

    @Test
    fun `failures count per invocation not per request`() {
        var now = 0L
        val breaker = HostCircuitBreaker { now }
        // One track making search+url+probe requests that all
        // 503 counts once, however many requests it makes.
        repeat(6) {
            breaker.record(
                "ext", "music-api.gdstudio.xyz", 503, null,
                invocationKey = "ext#1",
            )
        }
        assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
        // Distinct tracks accumulate to the threshold.
        repeat(3) { i ->
            breaker.record(
                "ext", "music-api.gdstudio.xyz", 503, null,
                invocationKey = "ext#${i + 2}",
            )
            assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
        }
        breaker.record(
            "ext", "music-api.gdstudio.xyz", 503, null,
            invocationKey = "ext#5",
        )
        assertEquals(
            "circuit-open 60s last http-503",
            breaker.check("ext", "music-api.gdstudio.xyz"),
        )
        now += 1
        assertTrue(now > 0)
    }

    @Test
    fun `host capped timeouts never count`() {
        val breaker = HostCircuitBreaker { 0L }
        val timeout = java.net.SocketTimeoutException("host-timeout")
        // The deadline reserve ended these requests below the
        // script's ask; the server never got its time.
        repeat(10) { i ->
            breaker.record(
                "ext", "music-api.gdstudio.xyz", null, timeout,
                invocationKey = "ext#$i", hostCapped = true,
            )
        }
        assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
    }

    @Test
    fun `success and per track 404 clear the streak and probe`() {
        var now = 0L
        val breaker = HostCircuitBreaker { now }
        repeat(4) { i ->
            breaker.record(
                "ext", "h", 503, null, invocationKey = "ext#$i",
            )
        }
        breaker.record("ext", "h", 200, null)
        repeat(4) { i ->
            breaker.record(
                "ext", "h", 503, null, invocationKey = "ext#${i + 10}",
            )
        }
        assertNull(breaker.check("ext", "h"))
        breaker.record("ext", "h", 503, null, invocationKey = "ext#99")
        assertTrue(breaker.check("ext", "h")!!.startsWith("circuit-open"))
        // Half-open probe answering 404 proves the host alive:
        // circuit closes instead of wedging on the probe lease.
        now += 60_001L
        assertNull(breaker.check("ext", "h"))
        breaker.record("ext", "h", 404, null)
        assertNull(breaker.check("ext", "h"))
    }

    @Test
    fun `only auth gated state persists across restarts`() {
        var now = 0L
        val breaker = HostCircuitBreaker { now }
        val timeout = java.net.SocketTimeoutException("host-timeout")
        repeat(4) {
            breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
        }
        repeat(3) { breaker.record("ext", "tracks.monochrome.st", 401, null) }
        val snapshot = breaker.snapshot()
        assertFalse(snapshot.keys.any { "gdstudio" in it })
        assertTrue(snapshot.keys.any { "monochrome" in it })
        val restored = HostCircuitBreaker { now }
        restored.restore(snapshot)
        assertNull(restored.check("ext", "music-api.gdstudio.xyz"))
        assertEquals(
            "circuit-open 300s last http-401",
            restored.check("ext", "tracks.monochrome.st"),
        )
        // Pre-reform snapshots persisted transient opens; those
        // are dropped on restore, auth opens kept.
        val legacy = HostCircuitBreaker { now }
        legacy.restore(
            mapOf(
                "ext|music-api.gdstudio.xyz" to
                    "3 2 300000 300000 host-timeout",
                "ext|tracks.monochrome.st" to
                    "3 0 300000 300000 http-401",
            ),
        )
        assertNull(legacy.check("ext", "music-api.gdstudio.xyz"))
        assertTrue(
            legacy.check("ext", "tracks.monochrome.st")!!
                .startsWith("circuit-open"),
        )
        now += 1
        assertTrue(now > 0)
    }

    @Test
    fun `429 benches flat shared by host and never persists`() {
        var now = 0L
        val breaker = HostCircuitBreaker { now }
        breaker.record("qobuz", "arcod.xyz", 429, null, invocationKey = "t1")
        // One answer opens it, flat 65s (per-minute budget),
        // not the 5min-doubling auth bench.
        assertEquals(
            "circuit-open 65s last http-429",
            breaker.check("qobuz", "arcod.xyz"),
        )
        // Shared across extensions on the same upstream:
        // Lossless FLAC's Qobuz lane is benched too.
        assertEquals(
            "circuit-open 65s last http-429",
            breaker.check("lossless-flac", "arcod.xyz"),
        )
        // Explicit picker probe does not spend another
        // search inside a real rate budget.
        assertEquals(
            "circuit-open 65s last http-429",
            breaker.check(
                "qobuz", "arcod.xyz",
                invocationKey = "t2", explicitProbe = true,
            ),
        )
        // Not persisted across restarts.
        assertFalse(breaker.snapshot().keys.any { "arcod" in it })
        now += 65_001L
        assertNull(breaker.check("qobuz", "arcod.xyz"))
    }

    @Test
    fun `clearAll is the user reset`() {
        val breaker = HostCircuitBreaker { 0L }
        repeat(3) { breaker.record("ext", "tracks.monochrome.st", 429, null) }
        assertTrue(
            breaker.check("ext", "tracks.monochrome.st")!!
                .startsWith("circuit-open"),
        )
        breaker.clearAll()
        assertNull(breaker.check("ext", "tracks.monochrome.st"))
        assertTrue(breaker.snapshot().isEmpty())
    }

    @Test
    fun `cooldown union merge keeps latest expiry per key`() {
        val merged = LaneStorageMerge.mergeCooldowns(
            listOf(
                """{"mono":100,"netease":50}""",
                """{"mono":300}""",
                null,
                "not json",
            ),
        ) ?: throw AssertionError("merged expected")
        assertTrue(merged.contains("\"mono\":300"))
        assertTrue(merged.contains("\"netease\":50"))
    }

    @Test
    fun `cooldown merge parses object entries and never wipes`() {
        // The shape the script actually stores: {until, reason}
        // objects. Latest expiry wins, reason preserved, legacy
        // numeric entries still merge beside them.
        val merged = LaneStorageMerge.mergeCooldowns(
            listOf(
                """{"mono":{"until":100,"reason":"http-401"},""" +
                    """"netease":50}""",
                """{"mono":{"until":300,"reason":"http-403"}}""",
                """{"qq":{"until":"200","reason":"timeout"}}""",
            ),
        ) ?: throw AssertionError("merged expected")
        assertTrue(merged.contains("\"until\":300"))
        assertTrue(merged.contains("http-403"))
        assertFalse(merged.contains("http-401"))
        assertTrue(merged.contains("\"netease\":50"))
        assertTrue(merged.contains("\"qq\""))
        // An empty or unreadable map never overwrites the stored
        // one: null means leave it untouched, not write {}.
        assertNull(LaneStorageMerge.mergeCooldowns(listOf("{}")))
        assertNull(
            LaneStorageMerge.mergeCooldowns(listOf("not json", null)),
        )
        val kept = LaneStorageMerge.mergeCooldowns(
            listOf(
                """{"mono":{"until":300,"reason":"http-403"}}""",
                "{}",
            ),
        ) ?: throw AssertionError("merged expected")
        assertTrue(kept.contains("http-403"))
    }

    @Test
    fun `verify state merge keeps needs-verify from a losing lane`() {
        // Echo shape: the qobuz lane cleared its dead session
        // and marked needs-verify; the winning tidal lane's
        // overlay still carries the stale all-verified copy.
        // The merged state must keep qobuz needs-verify.
        val stale = """{"v":1,"updatedAt":100,"providers":{
            "tidal":{"status":"verified","verifiedAt":90},
            "qobuz":{"status":"verified","verifiedAt":90}}}"""
        val cleared = """{"v":1,"updatedAt":200,"providers":{
            "tidal":{"status":"verified","verifiedAt":90},
            "qobuz":{"status":"needs-verify","verifiedAt":null}}}"""
        val merged = LaneStorageMerge.mergeVerifyStates(
            listOf(stale, cleared),
        ) ?: throw AssertionError("merged expected")
        assertTrue(merged.contains("\"qobuz\""))
        assertTrue(merged.contains("needs-verify"))
        // Order does not matter: needs-verify beats verified.
        val reversed = LaneStorageMerge.mergeVerifyStates(
            listOf(cleared, stale),
        ) ?: throw AssertionError("merged expected")
        assertTrue(reversed.contains("needs-verify"))
        assertNull(
            LaneStorageMerge.mergeVerifyStates(listOf("not json", null)),
        )
        // Lane-shared keys: own-provider evidence only.
        assertTrue(LaneStorageMerge.isLaneSharedKey("qobuz_session"))
        assertTrue(LaneStorageMerge.isLaneSharedKey("diag_tidal"))
        assertTrue(LaneStorageMerge.isLaneSharedKey("hit_cache_deezer"))
        assertFalse(LaneStorageMerge.isLaneSharedKey("health.cooldowns"))
        assertFalse(
            LaneStorageMerge.isLaneSharedKey(
                LaneStorageMerge.VERIFY_STATE_KEY,
            ),
        )
    }

    @Test
    fun `echo shaped priority setting gets one lane per provider`() {
        val manifest = Manifest(
            id = "io.gitlab.solidsnakeater.echoflacbridge",
            name = "Echo FLAC Bridge",
            version = "1.0.1",
            author = "test",
            actions = listOf(
                ActionRequest("audio.source"),
                ActionRequest("download.source"),
                ActionRequest("network"),
            ),
            settings = listOf(
                Setting(
                    key = "provider_priority",
                    type = "text",
                    label = "Provider priority",
                    default = JsonPrimitive("tidal,qobuz,deezer,amazon"),
                ),
            ),
        )
        val lanes = ProviderLanes.lanes(manifest, null) { null }
            ?: throw AssertionError("lanes expected")
        assertEquals(
            listOf("tidal", "qobuz", "deezer", "amazon"),
            lanes.map { it.code },
        )
        // Each lane sees only its own code in the priority
        // setting, which is how the script knows its lane.
        assertEquals(
            "\"qobuz\"",
            lanes.first { it.code == "qobuz" }
                .overrides["provider_priority"],
        )
    }

    @Test
    fun `invocation keys are unique per race and shared within it`() {
        val first = InvocationKeys.next("audio.lossless.flac")
        val second = InvocationKeys.next("audio.lossless.flac")
        assertFalse(first == second)
        // Three races against a session-gated host: two lanes of
        // each race hit it (same key, counts once per race), and
        // the third race benches it. With the old per-runtime
        // counter every race presented the same first key and
        // the failures never accumulated.
        val breaker = HostCircuitBreaker { 0L }
        repeat(3) {
            val raceKey = InvocationKeys.next("audio.lossless.flac")
            repeat(2) {
                breaker.record(
                    "audio.lossless.flac", "tracks.monochrome.st",
                    401, null, invocationKey = raceKey,
                )
            }
        }
        assertEquals(
            "circuit-open 300s last http-401",
            breaker.check("audio.lossless.flac", "tracks.monochrome.st"),
        )
    }

    @Test
    fun `unverified lossless outranks lossy fallback`() {
        // qqmusic's identity-less FLAC behind an earlier lossy
        // lane: probe candidate first, lossy kept as fallback,
        // no-answer lanes excluded, priority inside each tier.
        assertEquals(
            listOf(2, 0, 3),
            LaneRaceRanking.candidateOrder(
                listOf(
                    LaneAnswerKind.LOSSY,
                    LaneAnswerKind.NONE,
                    LaneAnswerKind.UNVERIFIED_LOSSLESS,
                    LaneAnswerKind.UNKNOWN_CODEC,
                ),
            ),
        )
        assertEquals(
            listOf(1, 0),
            LaneRaceRanking.candidateOrder(
                listOf(
                    LaneAnswerKind.UNVERIFIED_LOSSLESS,
                    LaneAnswerKind.VERIFIED_LOSSLESS,
                ),
            ),
        )
        assertEquals(
            "lossless-unverified (host probe)",
            LaneAnswerKind.UNVERIFIED_LOSSLESS.label,
        )
    }

    @Test
    fun `lane diagnostics name no-request last events and tenths`() {
        assertEquals("<0.1s", LaneDiagnostics.elapsedText(40L))
        assertEquals("0.4s", LaneDiagnostics.elapsedText(400L))
        assertEquals("5.2s", LaneDiagnostics.elapsedText(5_210L))
        // Not-configured lane: no request, said out loud instead
        // of a bare [none] at 0s.
        val noRequest = LaneDiagnostics.fateText(null, null, emptyList())
        assertTrue(noRequest.startsWith("no request made"))
        // No conflation: an unnamed empty lane must not claim
        // a cause it does not know.
        assertFalse(noRequest.contains("not configured"))
        // Last three events, host refusal included; the first
        // event and the restated host-cut note drop out.
        val fate = LaneDiagnostics.fateText(
            namedReason = null,
            failure = "host cut: api.example host-deadline",
            events = listOf(
                LaneHttpEvent("old.example", 200, null),
                LaneHttpEvent("api.example", 401, null),
                LaneHttpEvent("api.example", 521, null),
                LaneHttpEvent("api.example", 408, "host-deadline"),
            ),
        )
        assertFalse(fate.contains("old.example"))
        assertTrue(fate.contains("api.example 401"))
        assertTrue(fate.contains("api.example 521"))
        assertTrue(fate.contains("api.example host-deadline"))
        assertFalse(fate.contains("host cut:"))
        // A named reason rides beside the events.
        val named = LaneDiagnostics.fateText(
            "rejected wrong track: title differs", null,
            listOf(LaneHttpEvent("api.example", 200, null)),
        )
        assertTrue(named.contains("rejected wrong track"))
        assertTrue(named.contains("api.example 200"))
        // Exact transport cause, bounded: a bare "proxy http
        // error" cannot tell a dead proxy from DNS/TLS/reset.
        assertEquals(
            "transport (SocketException: Connection reset)",
            LaneDiagnostics.transportText(
                java.net.SocketException("Connection reset"),
            ),
        )
        assertEquals(
            "transport (UnknownHostException)",
            LaneDiagnostics.transportText(
                java.net.UnknownHostException(),
            ),
        )
    }

    @Test
    fun `migration v2 tolerates variants and preserves custom order`() {
        assertEquals(
            "\"" + ExtensionManager.LOSSLESS_TIDAL_FIRST_PRIORITY + "\"",
            ExtensionManager.reorderedLosslessPriorityV2(
                "\"netease, tidal, qobuz, deezer, qobuz_backup, " +
                    "jiosaavn, qqmusic, amazon, youtube\"",
            ),
        )
        assertNull(
            ExtensionManager.reorderedLosslessPriorityV2(
                "\"jiosaavn,netease,tidal\"",
            ),
        )
    }

    @Test
    fun `search 200 does not erase stream auth streak`() {
        val breaker = HostCircuitBreaker { 0L }
        repeat(3) { i ->
            breaker.record("ext", "tracks.monochrome.st", 200, null)
            breaker.record(
                "ext", "tracks.monochrome.st", 401, null,
                invocationKey = "ext#$i",
            )
        }
        assertEquals(
            "circuit-open 300s last http-401",
            breaker.check("ext", "tracks.monochrome.st"),
        )
        // Explicit user ask probes through the bench.
        assertNull(
            breaker.check(
                "ext", "tracks.monochrome.st",
                invocationKey = "ext#picker",
                explicitProbe = true,
            ),
        )
    }

    @Test
    fun `mixed streak earns transient not auth bench`() {
        val breaker = HostCircuitBreaker { 0L }
        repeat(4) { i ->
            breaker.record(
                "ext", "h", 503, null, invocationKey = "ext#$i",
            )
        }
        breaker.record("ext", "h", 401, null, invocationKey = "ext#9")
        assertEquals(
            "circuit-open 60s last http-401",
            breaker.check("ext", "h"),
        )
        assertTrue(breaker.snapshot().isEmpty())
    }

    @Test
    fun `stale streak decays and cancellation never counts`() {
        var now = 0L
        val breaker = HostCircuitBreaker { now }
        repeat(4) { i ->
            breaker.record(
                "ext", "h", 503, null, invocationKey = "ext#$i",
            )
        }
        now += HostCircuitBreaker.STREAK_DECAY_MS + 1
        breaker.record("ext", "h", 503, null, invocationKey = "ext#9")
        assertNull(breaker.check("ext", "h"))
        repeat(6) { i ->
            breaker.record(
                "ext", "h", null,
                java.io.InterruptedIOException("cancelled"),
                invocationKey = "ext#c$i",
            )
        }
        assertNull(breaker.check("ext", "h"))
    }

    @Test
    fun `named empty reason stands without conflation`() {
        assertEquals(
            "not configured",
            LaneDiagnostics.fateText("not configured", null, emptyList()),
        )
        assertTrue(
            LaneDiagnostics.fateText(null, null, emptyList())
                .startsWith("no request made"),
        )
    }
}
