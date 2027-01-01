package com.music.bitchord

import com.music.bitchord.extensions.AuthRequest
import com.music.bitchord.extensions.AuthUrlPolicy
import com.music.bitchord.extensions.ExtensionVerifyState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verify-state machine: the UI may show Verified only for a
 * provider entry the script wrote after a completed session
 * exchange, and only until its stated expiry. Malformed or
 * absent state is unknown, never verified. The auth URL policy
 * beside it pins callback matching and navigation confinement
 * for the verification WebView.
 */
class ExtensionVerifyStateTest {

    private fun storageJson(inner: String): String {
        val escaped = inner.replace("\\", "\\\\").replace("\"", "\\\"")
        return "{\"${ExtensionVerifyState.STORAGE_KEY}\":\"$escaped\"}"
    }

    @Test
    fun `verified provider before expiry reads verified`() {
        val state = ExtensionVerifyState.parse(
            storageJson(
                "{\"v\":1,\"updatedAt\":1000,\"providers\":{" +
                    "\"tidal\":{\"status\":\"verified\"," +
                    "\"verifiedAt\":900,\"expiresAt\":5000}}}",
            ),
            nowMs = 2_000L,
        )
        assertEquals(ExtensionVerifyState.Overall.VERIFIED, state.overall)
        assertEquals(1, state.providers.size)
        assertTrue(state.providers[0].verified)
        assertEquals(5_000L, state.providers[0].expiresAtMs)
    }

    @Test
    fun `verified provider at expiry reads needs verify`() {
        val state = ExtensionVerifyState.parse(
            storageJson(
                "{\"v\":1,\"providers\":{\"tidal\":{" +
                    "\"status\":\"verified\",\"expiresAt\":5000}}}",
            ),
            nowMs = 5_000L,
        )
        assertEquals(
            ExtensionVerifyState.Overall.NEEDS_VERIFY, state.overall,
        )
        assertFalse(state.providers[0].verified)
    }

    @Test
    fun `one verified provider carries the overall state`() {
        val state = ExtensionVerifyState.parse(
            storageJson(
                "{\"v\":1,\"providers\":{" +
                    "\"tidal\":{\"status\":\"needs-verify\"}," +
                    "\"qobuz\":{\"status\":\"verified\"," +
                    "\"expiresAt\":9000}}}",
            ),
            nowMs = 2_000L,
        )
        assertEquals(ExtensionVerifyState.Overall.VERIFIED, state.overall)
        assertEquals(
            listOf("qobuz", "tidal"),
            state.providers.map { it.provider },
        )
    }

    @Test
    fun `absent and malformed state read unknown`() {
        assertEquals(
            ExtensionVerifyState.Overall.UNKNOWN,
            ExtensionVerifyState.parse(null, 1_000L).overall,
        )
        assertEquals(
            ExtensionVerifyState.Overall.UNKNOWN,
            ExtensionVerifyState.parse("{}", 1_000L).overall,
        )
        assertEquals(
            ExtensionVerifyState.Overall.UNKNOWN,
            ExtensionVerifyState.parse("not json", 1_000L).overall,
        )
        assertEquals(
            ExtensionVerifyState.Overall.UNKNOWN,
            ExtensionVerifyState.parse(
                storageJson("{\"v\":1,\"providers\":{}}"), 1_000L,
            ).overall,
        )
        // A status the script never writes must not verify.
        assertEquals(
            ExtensionVerifyState.Overall.NEEDS_VERIFY,
            ExtensionVerifyState.parse(
                storageJson(
                    "{\"v\":1,\"providers\":{\"tidal\":{" +
                        "\"status\":\"probably\"}}}",
                ),
                1_000L,
            ).overall,
        )
    }

    @Test
    fun `callback matches scheme host and path only`() {
        val request = AuthRequest(
            url = "https://api.zarz.moe/v2/challenge?id=x",
            callback = "spotiflac://session-grant",
        )
        assertTrue(
            AuthUrlPolicy.isCallback(
                request,
                "spotiflac://session-grant?grant=g&state=s",
            ),
        )
        assertFalse(
            AuthUrlPolicy.isCallback(
                request, "spotiflac://other?grant=g&state=s",
            ),
        )
        assertFalse(
            AuthUrlPolicy.isCallback(
                request, "https://api.zarz.moe/v2/challenge",
            ),
        )
        assertFalse(
            AuthUrlPolicy.isCallback(request, "not a url"),
        )
    }

    @Test
    fun `navigation stays on the auth host over https`() {
        assertTrue(
            AuthUrlPolicy.navigationAllowed(
                "api.zarz.moe", "https://api.zarz.moe/v2/challenge",
            ),
        )
        assertTrue(
            AuthUrlPolicy.navigationAllowed(
                "api.zarz.moe", "https://cdn.api.zarz.moe/widget",
            ),
        )
        assertFalse(
            AuthUrlPolicy.navigationAllowed(
                "api.zarz.moe", "https://evil.example/challenge",
            ),
        )
        assertFalse(
            AuthUrlPolicy.navigationAllowed(
                "api.zarz.moe", "http://api.zarz.moe/v2/challenge",
            ),
        )
        assertTrue(
            AuthUrlPolicy.subresourceAllowed(
                "https://challenges.example/widget.js",
            ),
        )
        assertFalse(
            AuthUrlPolicy.subresourceAllowed(
                "http://challenges.example/widget.js",
            ),
        )
    }
}
