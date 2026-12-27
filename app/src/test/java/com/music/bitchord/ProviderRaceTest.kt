package com.music.bitchord

import com.music.bitchord.extensions.ActionRequest
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.HostCircuitBreaker
import com.music.bitchord.extensions.HookSoftDeadline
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
            Setting(key = "netease_enabled", type = "toggle", label = "NetEase"),
            Setting(key = "tidal_enabled", type = "toggle", label = "Tidal"),
            Setting(key = "monochrome_enabled", type = "toggle", label = "Mono"),
            Setting(key = "jiosaavn_enabled", type = "toggle", label = "Jio"),
        ),
    )

    @Test
    fun `every provider in the list gets a lane`() {
        val lanes = ProviderLanes.lanes(
            losslessManifest(), null,
        ) { null } ?: throw AssertionError("lanes expected")
        assertEquals(
            listOf(
                "netease", "tidal", "qobuz", "deezer",
                "qobuz_backup", "jiosaavn", "qqmusic",
                "amazon+youtube",
            ),
            lanes.map { it.code },
        )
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
    fun `timeouts need four tracks and bench at most two minutes`() {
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
        // Probe failure doubles once, then caps at ~2min.
        now += 60_001L
        assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
        breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
        assertEquals(
            "circuit-open 120s last host-timeout",
            breaker.check("ext", "music-api.gdstudio.xyz"),
        )
        now += 120_001L
        assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
        breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
        assertEquals(
            "circuit-open 120s last host-timeout",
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
}
