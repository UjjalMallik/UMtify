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
        assertEquals(
            "circuit-open",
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
    fun `circuit breaker opens faster on timeouts`() {
        var now = 0L
        val breaker = HostCircuitBreaker { now }
        val timeout = java.net.SocketTimeoutException("host-timeout")
        breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
        assertNull(breaker.check("ext", "music-api.gdstudio.xyz"))
        breaker.record("ext", "music-api.gdstudio.xyz", null, timeout)
        assertEquals(
            "circuit-open",
            breaker.check("ext", "music-api.gdstudio.xyz"),
        )
        now += 1
        assertTrue(now > 0)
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
