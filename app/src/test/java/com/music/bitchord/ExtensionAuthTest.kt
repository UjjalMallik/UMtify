package com.music.bitchord

import com.music.bitchord.extensions.ActionRequest
import com.music.bitchord.extensions.AuthRefused
import com.music.bitchord.extensions.AuthRequest
import com.music.bitchord.extensions.ExtensionAuth
import com.music.bitchord.extensions.ExtensionAuthRegistry
import com.music.bitchord.extensions.ExtensionAuthState
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.extensions.PendingExtensionInstall
import com.music.bitchord.extensions.Setting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Patch A (Verify + openAuth): callback matching, the user-trigger
 * gate, the pending-auth registry, verified-state persistence, and
 * declared verify-button selection.
 */
class ExtensionAuthTest {

    private fun manifest(
        actions: List<String> = listOf("webview.auth"),
        settings: List<Setting> = emptyList(),
    ) = Manifest(
        id = "example.auth",
        name = "Example",
        version = "1.0",
        author = "test",
        actions = actions.map { ActionRequest(it) },
        settings = settings,
    )

    private fun button(key: String, label: String = key) =
        Setting(key = key, type = "button", label = label)

    private fun request(hidden: Boolean = false) = AuthRequest(
        url = "https://provider.example/login?state=abc",
        callback = "spotiflac://session-grant",
        hidden = hidden,
    )

    // ---- Callback matching ------------------------------------------

    @Test
    fun `custom scheme callback matches exactly`() {
        assertTrue(
            ExtensionAuth.callbackMatches(
                "spotiflac://session-grant",
                "spotiflac://session-grant?grant=g1&state=abc",
            ),
        )
        assertTrue(
            ExtensionAuth.callbackMatches(
                "spotiflac://session-grant",
                "spotiflac://session-grant#grant=g1",
            ),
        )
        assertFalse(
            ExtensionAuth.callbackMatches(
                "spotiflac://session-grant",
                "spotiflac://session-grant.evil.example?grant=g1",
            ),
        )
        assertFalse(
            ExtensionAuth.callbackMatches(
                "spotiflac://session-grant",
                "spotiflac://other?grant=g1",
            ),
        )
        assertFalse(
            ExtensionAuth.callbackMatches(
                "spotiflac://session-grant",
                "https://session-grant?grant=g1",
            ),
        )
    }

    @Test
    fun `https callback matches host port and path only`() {
        val callback = "https://tidal.com/android/login/auth"
        assertTrue(
            ExtensionAuth.callbackMatches(
                callback, "https://tidal.com/android/login/auth?code=c1&state=s",
            ),
        )
        assertTrue(
            ExtensionAuth.callbackMatches(
                callback, "https://TIDAL.com:443/android/login/auth/?code=c1",
            ),
        )
        assertFalse(
            ExtensionAuth.callbackMatches(
                callback, "https://tidal.com.evil.example/android/login/auth?code=c1",
            ),
        )
        assertFalse(
            ExtensionAuth.callbackMatches(
                callback, "https://tidal.com/android/login/auth/extra?code=c1",
            ),
        )
        assertFalse(
            ExtensionAuth.callbackMatches(
                callback, "https://tidal.com:8443/android/login/auth?code=c1",
            ),
        )
        assertFalse(
            ExtensionAuth.callbackMatches(
                callback, "http://tidal.com/android/login/auth?code=c1",
            ),
        )
    }

    @Test
    fun `event json carries id url code and provider error`() {
        val ok = ExtensionAuth.eventJson(
            "id-1", "https://tidal.com/android/login/auth?code=c%201", null,
        )
        assertTrue(ok.contains("\"id\":\"id-1\""))
        assertTrue(ok.contains("\"code\":\"c 1\""))
        assertFalse(ok.contains("\"error\""))

        val denied = ExtensionAuth.eventJson(
            "id-2", "https://tidal.com/android/login/auth?error=access_denied", null,
        )
        assertTrue(denied.contains("\"error\":\"access_denied\""))

        val cancelled = ExtensionAuth.eventJson("id-3", null, "cancelled")
        assertTrue(cancelled.contains("\"error\":\"cancelled\""))
        assertFalse(cancelled.contains("\"url\""))
    }

    // ---- User-trigger gate and registry ------------------------------

    @Test
    fun `open without a user tap is refused hidden or not`() {
        val registry = ExtensionAuthRegistry()
        for (hidden in listOf(true, false)) {
            try {
                registry.open("example.auth", "Example", request(hidden), nowMs = 1_000L)
                fail("open without trigger must be refused")
            } catch (expected: AuthRefused) {
                assertTrue(expected.message.orEmpty().contains("tap Verify"))
            }
        }
        assertNull(registry.pending())
    }

    @Test
    fun `armed trigger opens one page and returns its id`() {
        val registry = ExtensionAuthRegistry()
        registry.armTrigger("example.auth", nowMs = 0L)
        // A user-triggered automatic flow may open hidden pages.
        val pending = registry.open(
            "example.auth", "Example", request(hidden = true), nowMs = 1_000L,
        )
        assertTrue(pending.id.isNotBlank())
        assertEquals("example.auth", pending.extensionId)
        assertEquals(pending, registry.pending())
        assertEquals(1_000L + ExtensionAuth.AUTH_TIMEOUT_MS, pending.deadlineMs)

        // One at a time, for this and for any other extension.
        try {
            registry.open("example.auth", "Example", request(), nowMs = 5_000L)
            fail("second page for same extension must be refused")
        } catch (expected: AuthRefused) {
            assertTrue(expected.message.orEmpty().contains("already open"))
        }
        registry.armTrigger("other.auth", nowMs = 5_000L)
        try {
            registry.open("other.auth", "Other", request(), nowMs = 5_000L)
            fail("page for another extension must be refused while one is open")
        } catch (expected: AuthRefused) {
            assertTrue(expected.message.orEmpty().contains("another extension"))
        }
    }

    @Test
    fun `trigger window expires and is per extension`() {
        val registry = ExtensionAuthRegistry()
        registry.armTrigger("example.auth", nowMs = 0L)
        assertTrue(registry.isArmed("example.auth", nowMs = 1_000L))
        assertFalse(registry.isArmed("other.auth", nowMs = 1_000L))
        assertFalse(
            registry.isArmed(
                "example.auth", nowMs = ExtensionAuth.TRIGGER_WINDOW_MS + 1,
            ),
        )
        try {
            registry.open(
                "example.auth", "Example", request(),
                nowMs = ExtensionAuth.TRIGGER_WINDOW_MS + 1,
            )
            fail("expired trigger must be refused")
        } catch (expected: AuthRefused) {
            assertTrue(expected.message.orEmpty().contains("tap Verify"))
        }
    }

    @Test
    fun `success re-arms a chain window cancel clears the trigger`() {
        val registry = ExtensionAuthRegistry()
        registry.armTrigger("example.auth", nowMs = 0L)
        val first = registry.open("example.auth", "Example", request(), nowMs = 1_000L)
        assertEquals(first, registry.complete(first.id, success = true, nowMs = 60_000L))
        // Once-only: completing again delivers nothing.
        assertNull(registry.complete(first.id, success = true, nowMs = 61_000L))
        // The handler may open the next provider page in the chain.
        val second = registry.open("example.auth", "Example", request(), nowMs = 63_000L)
        assertEquals(second, registry.complete(second.id, success = false, nowMs = 70_000L))
        assertFalse(registry.isArmed("example.auth", nowMs = 71_000L))
        try {
            registry.open("example.auth", "Example", request(), nowMs = 73_000L)
            fail("open after cancel must need a new tap")
        } catch (expected: AuthRefused) {
            assertTrue(expected.message.orEmpty().contains("tap Verify"))
        }
    }

    @Test
    fun `opens are rate limited within a window`() {
        val registry = ExtensionAuthRegistry()
        registry.armTrigger("example.auth", nowMs = 0L)
        val first = registry.open("example.auth", "Example", request(), nowMs = 1_000L)
        registry.complete(first.id, success = true, nowMs = 1_500L)
        try {
            registry.open("example.auth", "Example", request(), nowMs = 2_000L)
            fail("pages opening too fast must be refused")
        } catch (expected: AuthRefused) {
            assertTrue(expected.message.orEmpty().contains("too fast"))
        }
    }

    @Test
    fun `expiry removes the page and clears the trigger`() {
        val registry = ExtensionAuthRegistry()
        registry.armTrigger("example.auth", nowMs = 0L)
        val pending = registry.open("example.auth", "Example", request(), nowMs = 1_000L)
        assertNull(registry.expire(nowMs = pending.deadlineMs - 1))
        assertEquals(pending, registry.expire(nowMs = pending.deadlineMs))
        assertNull(registry.pending())
        assertFalse(registry.isArmed("example.auth", nowMs = pending.deadlineMs))
    }

    // ---- Verified state persistence ----------------------------------

    @Test
    fun `verified state survives an encode decode round trip`() {
        val states = mapOf(
            "example.auth" to ExtensionAuthState()
                .withSuccess(nowMs = 123_456L),
            "other.auth" to ExtensionAuthState()
                .withFailure(nowMs = 99L, result = "cancelled"),
        )
        val decoded = ExtensionAuth.decodeStates(ExtensionAuth.encodeStates(states))
        assertEquals(states, decoded)
        assertTrue(decoded.getValue("example.auth").verified)
        assertFalse(decoded.getValue("other.auth").verified)
        assertEquals("cancelled", decoded.getValue("other.auth").lastResult)
    }

    @Test
    fun `failure keeps an earlier verified record`() {
        val state = ExtensionAuthState()
            .withSuccess(nowMs = 1_000L)
            .withFailure(nowMs = 2_000L, result = "timed out")
        assertTrue(state.verified)
        assertEquals(1_000L, state.verifiedAtMs)
        assertEquals("timed out", state.lastResult)
        assertEquals(emptyMap<String, ExtensionAuthState>(), ExtensionAuth.decodeStates(null))
        assertEquals(emptyMap<String, ExtensionAuthState>(), ExtensionAuth.decodeStates("junk"))
    }

    // ---- Declared verify button selection ----------------------------

    @Test
    fun `flac bridge style buttons pick force verify`() {
        val m = manifest(
            settings = listOf(
                Setting(key = "auto_verify", type = "toggle", label = "Auto"),
                button("show_waits"),
                button("force_verify"),
                button("verify_all"),
                button("verify_tidal"),
                button("forget"),
            ),
        )
        assertEquals("force_verify", ExtensionAuth.verifyButtonSetting(m)?.key)
        assertTrue(ExtensionAuth.isApplicable(m))
    }

    @Test
    fun `lossless style manifest has no pressable sign in button`() {
        val m = manifest(
            actions = listOf("audio.source", "webview.page", "webview.auth"),
            settings = listOf(
                Setting(key = "tidal_enabled", type = "toggle", label = "Tidal"),
                button("btn_sync_pool"),
                button("btn_clear_cache"),
            ),
        )
        assertNull(ExtensionAuth.verifyButtonSetting(m))
        // Audio-only fix: no pressable button, no dead Sign in UI.
        // Lossless FLAC works without login.
        assertFalse(ExtensionAuth.isApplicable(m))
    }

    @Test
    fun `forget and clear buttons are never the verify button`() {
        val m = manifest(
            actions = listOf("audio.source"),
            settings = listOf(button("forget_session"), button("clear_auth")),
        )
        assertNull(ExtensionAuth.verifyButtonSetting(m))
        assertFalse(ExtensionAuth.isApplicable(m))
    }

    @Test
    fun `webview auth is no longer badged as unported`() {
        assertFalse(
            com.music.bitchord.extensions.Action.WEBVIEW_AUTH in
                PendingExtensionInstall.UNPORTED_ACTIONS,
        )
        assertTrue(
            com.music.bitchord.extensions.Action.WEBVIEW_PAGE in
                PendingExtensionInstall.UNPORTED_ACTIONS,
        )
    }

    @Test
    fun `profile names are stable distinct and sanitized`() {
        val a = ExtensionAuth.profileName("community.spotiflacbridge")
        assertEquals(a, ExtensionAuth.profileName("community.spotiflacbridge"))
        assertNotEquals(a, ExtensionAuth.profileName("audio.lossless.flac"))
        assertTrue(a.matches(Regex("[a-z0-9_]+")))
    }
}
