package com.music.bitchord

import com.music.bitchord.auth.InMemorySharedPreferences
import com.music.bitchord.data.canvas.SpotifyToken
import com.music.bitchord.data.settings.decodeExploreCardOrder
import com.music.bitchord.data.settings.encodeExploreCardOrder
import com.music.bitchord.extensions.AppSessionHosts
import com.music.bitchord.extensions.Archive
import com.music.bitchord.extensions.AuthRequest
import com.music.bitchord.extensions.ExtensionException
import com.music.bitchord.extensions.ExtensionPackage
import com.music.bitchord.ui.accountCacheIdentity
import com.music.bitchord.updater.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Regression tests for the 2027-01-02 UI/security/CI P0+P1 batch. */
class UiSecP0P1Test {

    @Test
    fun `cache identity separates accounts profiles and signed out`() {
        assertEquals("signed-out", accountCacheIdentity(null, null))
        assertEquals("signed-out", accountCacheIdentity("", "p1"))
        assertEquals("a:p1", accountCacheIdentity("a", "p1"))
        assertTrue(accountCacheIdentity("a", "p1") != accountCacheIdentity("a", "p2"))
        assertTrue(accountCacheIdentity("a", "p1") != accountCacheIdentity("b", "p1"))
    }

    @Test
    fun `updater hash must be a full sha256`() {
        assertTrue(AppUpdater.isValidSha256("a".repeat(64)))
        assertTrue(AppUpdater.isValidSha256("0123456789ABCDEF".repeat(4)))
        assertFalse(AppUpdater.isValidSha256(null))
        assertFalse(AppUpdater.isValidSha256(""))
        assertFalse(AppUpdater.isValidSha256("a".repeat(63)))
        assertFalse(AppUpdater.isValidSha256("g".repeat(64)))
    }

    @Test
    fun `in-memory prefs store and notify without persisting`() {
        val prefs = InMemorySharedPreferences()
        val seen = mutableListOf<String?>()
        prefs.registerOnSharedPreferenceChangeListener { _, key -> seen += key }
        prefs.edit().putString("cookie", "secret").putBoolean("flag", true).apply()
        assertEquals("secret", prefs.getString("cookie", null))
        assertTrue(prefs.getBoolean("flag", false))
        assertEquals(listOf("cookie", "flag"), seen.sortedBy { it })
        prefs.edit().remove("cookie").commit()
        assertFalse(prefs.contains("cookie"))
        prefs.edit().clear().apply()
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun `explore order encoding survives commas and reads legacy`() {
        val titles = listOf("Rock, Paper", "Jazz", "Chill")
        assertEquals(titles, decodeExploreCardOrder(encodeExploreCardOrder(titles)))
        assertEquals(listOf("Rock", "Jazz"), decodeExploreCardOrder("Rock,Jazz"))
        assertEquals(emptyList<String>(), decodeExploreCardOrder(null))
        assertEquals(emptyList<String>(), decodeExploreCardOrder("  "))
    }

    @Test
    fun `extension auth refuses google and youtube hosts`() {
        for (url in listOf(
            "https://accounts.google.com/signin",
            "https://music.youtube.com/",
            "https://www.googleapis.com/auth",
        )) {
            try {
                AuthRequest(url, "umtify://callback").checked()
                fail("expected refusal for $url")
            } catch (expected: IllegalArgumentException) {
                // refused, as required
            }
        }
        // A normal provider challenge host still passes.
        AuthRequest("https://api.example.com/challenge", "umtify://callback").checked()
        assertTrue(AppSessionHosts.isAppSessionHost("accounts.google.com"))
        assertFalse(AppSessionHosts.isAppSessionHost("google.com.evil.example"))
        assertFalse(AppSessionHosts.isAppSessionHost("notgoogle.com"))
    }

    @Test
    fun `spotify harvest url is spotify https only`() {
        assertTrue(SpotifyToken.isSpotifyHarvestUrl("https://open.spotify.com/"))
        assertTrue(SpotifyToken.isSpotifyHarvestUrl("https://accounts.spotify.com/login"))
        assertFalse(SpotifyToken.isSpotifyHarvestUrl("http://open.spotify.com/"))
        assertFalse(SpotifyToken.isSpotifyHarvestUrl("https://spotify.com.evil.example/"))
        assertFalse(SpotifyToken.isSpotifyHarvestUrl("https://evil.example/"))
        assertFalse(SpotifyToken.isSpotifyHarvestUrl(null))
        assertFalse(SpotifyToken.isSpotifyHarvestUrl("javascript:alert(1)"))
    }

    private fun zipOf(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private val manifest =
        """{"id":"io.example.ext","name":"Ext","version":"1.0","author":"you","main":"main.js","actions":[{"name":"audio.source","why":"plays"}]}"""

    @Test
    fun `package total decompressed size is bounded`() {
        // Three 900 KB entries: each under the per-file cap, together
        // over the 2 MB total budget.
        val filler = ByteArray(900 * 1024) { 1 }
        val zip = zipOf(
            mapOf(
                "manifest.json" to manifest.toByteArray(),
                "main.js" to filler,
                "README.md" to filler,
                "LICENSE" to filler,
            ),
        )
        try {
            ExtensionPackage.read(zip)
            fail("expected total-size refusal")
        } catch (expected: ExtensionException) {
            assertTrue(expected.message.orEmpty().contains("expands"))
        }
    }

    @Test
    fun `archive keeps only package files however many root files it has`() {
        val entries = LinkedHashMap<String, ByteArray>()
        entries["repo-main/manifest.json"] = manifest.toByteArray()
        entries["repo-main/main.js"] = "export default {}".toByteArray()
        // 200 unrelated 100 KB root files (20 MB expanded) must be
        // skipped, not stored: the package still builds from the two
        // files it keeps.
        repeat(200) { index ->
            entries["repo-main/filler-$index.bin"] = ByteArray(100 * 1024) { 2 }
        }
        val pkg = ExtensionPackage.read(Archive.fromArchive(zipOf(entries)))
        assertEquals("io.example.ext", pkg.manifest.id)
    }

    @Test
    fun `archive without manifest is refused`() {
        val zip = zipOf(mapOf("repo-main/main.js" to "x".toByteArray()))
        try {
            Archive.fromArchive(zip)
            fail("expected missing-manifest refusal")
        } catch (expected: ExtensionException) {
            assertTrue(expected.message.orEmpty().contains("manifest"))
        }
    }
}
