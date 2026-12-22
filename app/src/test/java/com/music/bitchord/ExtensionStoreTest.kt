package com.music.bitchord

import com.music.bitchord.extensions.Action
import com.music.bitchord.extensions.Catalog
import com.music.bitchord.extensions.CuratedCatalog
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.CodeHost
import com.music.bitchord.extensions.Discovery
import com.music.bitchord.extensions.ExtensionStore
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.extensions.RateLimitBackoff
import com.music.bitchord.extensions.Category
import com.music.bitchord.extensions.LyricsResult
import com.music.bitchord.extensions.Romanize
import com.music.bitchord.extensions.Store
import com.music.bitchord.extensions.StoreAction
import com.music.bitchord.extensions.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionStoreTest {

    private val index = """
        {
          "format": 1,
          "name": "Test Pack",
          "extensions": [
            {
              "id": "example.lyrics",
              "name": "Example Lyrics",
              "version": "1.2.0",
              "versionCode": 12,
              "author": "Tester",
              "description": "Synced lyrics",
              "url": "example-lyrics.zip",
              "sha256": "abc123",
              "actions": [{ "name": "lyrics.provide", "why": "Synced lyrics" }],
              "category": "lyrics"
            }
          ],
          "blocked": [{ "id": "example.bad", "sha256": ["deadbeef"], "reason": "broken" }]
        }
    """.trimIndent()

    @Test
    fun `catalog parses and resolves relative urls`() {
        val catalog = Catalog.parse(index)
        assertEquals("Test Pack", catalog.name)
        assertEquals(1, catalog.extensions.size)
        assertEquals(
            "https://example.com/pack/example-lyrics.zip",
            Catalog.resolve("https://example.com/pack/index.json", catalog.extensions[0].url),
        )
        assertTrue(catalog.blocks("example.bad", "deadbeef") != null)
        assertFalse(catalog.blocks("example.bad", "other") != null)
    }

    @Test
    fun `store action covers install update installed incompatible`() {
        val entry = Catalog.parse(index).extensions.single()
        assertEquals(StoreAction.INSTALL, Store.action(entry, null, "2.9"))
        assertEquals(StoreAction.UPDATE, Store.action(entry, 11, "2.9"))
        assertEquals(StoreAction.INSTALLED, Store.action(entry, 12, "2.9"))
        assertEquals(
            StoreAction.INCOMPATIBLE,
            Store.action(entry.copy(apiVersion = 99), null, "2.9"),
        )
    }

    @Test
    fun `store matches search words and category`() {
        val entry = Catalog.parse(index).extensions.single()
        assertTrue(Store.matches(entry, "example synced", Category.LYRICS))
        assertFalse(Store.matches(entry, "example missing", null))
        assertFalse(Store.matches(entry, "", Category.STATS))
    }

    @Test
    fun `lyrics result parses synced plain and empty`() {
        val synced = LyricsResult.parse(
            """{"provider":"X","lines":[{"time":1000,"text":"hello","words":[{"time":1000,"end":1500,"text":"hello"}]}]}""",
            "Fallback",
        )
        assertEquals("X", synced?.provider)
        assertTrue(synced?.wordSynced == true)
        val plain = LyricsResult.parse("""{"plain":"one\ntwo"}""", "Fallback")
        assertEquals(2, plain?.lines?.size)
        assertFalse(plain?.synced ?: true)
        assertNull(LyricsResult.parse("""{"plain":"  "}""", "Fallback"))
    }

    @Test
    fun `romanize wanted request and parse`() {
        val lines = listOf("hello", "こんにちは", "already")
        val wanted = Romanize.wanted(lines, { it }, { it == "already" })
        assertEquals(mapOf(1 to "こんにちは"), wanted)
        val request = Romanize.request(
            TrackInfo("id", "", "T", "A", listOf("A"), "", 1000),
            "ja",
            wanted,
        )
        assertEquals(wanted, Romanize.asked(request))
        assertEquals(
            mapOf(1 to "konnichiwa"),
            Romanize.parse("""{"lines":[{"index":1,"romanization":" konnichiwa "},{"index":1,"romanization":"dupe"}]}"""),
        )
    }

    @Test
    fun `discovery parses github gitlab codeberg searches`() {
        val github = Discovery.parse(
            CodeHost.GITHUB,
            """{"items":[{"full_name":"you/qobuz","owner":{"login":"you","id":7},"description":"d","html_url":"https://github.com/you/qobuz","default_branch":"main","id":42}]}""",
        )
        assertEquals("you/qobuz", github.single().repo?.slug)
        assertEquals(
            "https://raw.githubusercontent.com/you/qobuz/main/manifest.json",
            github.single().manifestUrl(),
        )
        val gitlab = Discovery.parse(
            CodeHost.GITLAB,
            """[{"path_with_namespace":"group/sub/ext","web_url":"https://gitlab.com/group/sub/ext","default_branch":"main","id":9,"namespace":{"id":3}}]""",
        )
        assertEquals("gitlab:group/sub/ext", gitlab.single().repo?.slug)
        val codeberg = Discovery.parse(
            CodeHost.CODEBERG,
            """{"data":[{"full_name":"you/ext","html_url":"https://codeberg.org/you/ext","default_branch":"main","id":5,"owner":{"id":2}}]}""",
        )
        assertEquals("codeberg:you/ext", codeberg.single().repo?.slug)
    }

    @Test
    fun `discovery entry carries repo slug and archive url`() {
        val found = Discovery.parse(
            CodeHost.GITHUB,
            """{"items":[{"full_name":"you/qobuz","owner":{"login":"you","id":7},"default_branch":"main","id":42}]}""",
        ).single()
        val manifest = Manifest.parse(
            """{"id":"io.github.you.qobuz","name":"Qobuz","version":"1.0.4","versionCode":5,"author":"you","actions":[{"name":"audio.source","why":"plays"}]}""",
        )
        val entry = Discovery.entry(found, manifest)
        assertEquals("you/qobuz", entry.repo)
        assertEquals("https://codeload.github.com/you/qobuz/zip/refs/heads/main", entry.url)
        assertEquals("", entry.sha256)
    }

    @Test
    fun `rate limit backoff honors host hints and clamps them`() {
        val now = 1_700_000_000_000L
        // Retry-After seconds win, clamped to [1 min, 6 h].
        assertEquals(120_000L, RateLimitBackoff.hintMs("120", null, now))
        assertEquals(RateLimitBackoff.MIN_MS, RateLimitBackoff.hintMs("5", null, now))
        assertEquals(RateLimitBackoff.MAX_MS, RateLimitBackoff.hintMs("99999999", null, now))
        // GitHub's reset epoch is the fallback hint.
        assertEquals(600_000L, RateLimitBackoff.hintMs(null, ((now / 1000) + 600).toString(), now))
        assertEquals(RateLimitBackoff.MIN_MS, RateLimitBackoff.hintMs(null, "1", now))
        // No usable hint: caller falls back to the 30-minute default.
        assertNull(RateLimitBackoff.hintMs(null, null, now))
        assertNull(RateLimitBackoff.hintMs("soon", "never", now))
        assertEquals(30 * 60_000L, RateLimitBackoff.DEFAULT_MS)
    }

    @Test
    fun `rate limit backoff marker round trips and says when to retry`() {
        val until = 1_700_000_000_000L
        assertEquals(until to 429, RateLimitBackoff.decode(RateLimitBackoff.encode(until, 429)))
        assertNull(RateLimitBackoff.decode("garbage"))
        assertNull(RateLimitBackoff.decode(""))
        assertEquals(
            "rate limited (429), retry in ~25 min",
            RateLimitBackoff.reason(429, until, until - 25 * 60_000L),
        )
        assertEquals(
            "rate limited (403), retry in ~1 min",
            RateLimitBackoff.reason(403, until, until - 30_000L),
        )
    }

    @Test
    fun `discovery snapshot round trips and corrupt text is ignored`() {
        val entry = Catalog.parse(index).extensions.single()
        val snapshot = ExtensionStore.DiscoverySnapshot(
            entries = listOf(entry),
            warnings = listOf("Codeberg: rate limited (429), retry in ~25 min (showing cached)"),
            savedAtMs = 1_700_000_000_000L,
        )
        assertEquals(snapshot, ExtensionStore.decodeSnapshot(ExtensionStore.encodeSnapshot(snapshot)))
        assertNull(ExtensionStore.decodeSnapshot(null))
        assertNull(ExtensionStore.decodeSnapshot("{not json"))
    }

    @Test
    fun `fresh discovery is skipped on entry but never when forced or empty`() {
        val now = 1_700_000_000_000L
        val hour = 3600_000L
        assertTrue(ExtensionStore.discoveryFresh(false, 20, now - hour, now))
        assertFalse(ExtensionStore.discoveryFresh(true, 20, now - hour, now))
        assertFalse(ExtensionStore.discoveryFresh(false, 20, now - 7 * hour, now))
        assertFalse(ExtensionStore.discoveryFresh(false, 0, now - hour, now))
        assertFalse(ExtensionStore.discoveryFresh(false, 20, 0, now))
        assertFalse(ExtensionStore.discoveryFresh(false, 20, now + hour, now))
    }

    @Test
    fun `curated catalog parses dedupes and badges honestly`() {
        val catalog = CuratedCatalog.parse(
            """{"format":1,"entries":[
              {"key":"a","id":"x.a","name":"A","version":"1.0","tier":"recommended","actions":["audio.source"]},
              {"key":"a","name":"A dupe","version":"1.0"},
              {"key":"b","name":"Never Play","version":"1.1.0","tier":"optional","actions":["menu.items","player.buttons"]}
            ]}""",
        )
        assertEquals(2, catalog.entries.size)
        assertFalse(catalog.entries[0].needsFutureUpdate())
        assertTrue(catalog.entries[1].needsFutureUpdate())
        assertTrue(CuratedCatalog.matches(catalog.entries[1], "never", null))
        assertTrue(CuratedCatalog.isDeniedCommunity("Solid Source"))
        assertFalse(CuratedCatalog.isDeniedCommunity("Qobuz"))
    }

    @Test
    fun `index entry without actions inherits twin badge`() {
        val entry = Catalog.parse(index).extensions.single().copy(actions = emptyList())
        val twins = listOf(setOf(Action.MENU_ITEMS, Action.PLAYER_BUTTONS))
        assertTrue(Action.MENU_ITEMS in Store.mergedActions(entry, twins))
        assertFalse(Store.actionsUnknown(entry, twins))
        assertTrue(Store.actionsUnknown(entry, emptyList()))
    }

    @Test
    fun `minAppVersion warns but never blocks install`() {
        val entry = Catalog.parse(index).extensions.single()
            .copy(minAppVersion = "99.0.0")
        assertEquals(StoreAction.INSTALL, Store.action(entry, null, "2.9"))
        assertTrue(entry.minAppVersionWarning("2.9") != null)
        assertNull(entry.copy(minAppVersion = "1.0").minAppVersionWarning("2.9"))
        // checkInstallable must not throw for a Myspoti-numbered minimum.
        ExtensionManager.checkInstallable(entry.preview())
    }

    @Test
    fun `seed list is explicit and discovery is not unsolicited`() {
        assertEquals(
            setOf(
                "io.github.you.qobuz",
                "audio.lossless.flac",
                "io.github.tscadden.scadify.soundcloud",
            ),
            ExtensionManager.BUNDLED_SEED_IDS,
        )
        val now = 1_700_000_000_000L
        val hour = 3600_000L
        // First visit: no snapshot, no discovery until Browse Community.
        assertFalse(ExtensionStore.shouldDiscover(false, false, 0, 0, now))
        assertTrue(ExtensionStore.shouldDiscover(true, false, 0, 0, now))
        // Fresh snapshot: no background discovery. Stale snapshot: refresh.
        assertFalse(ExtensionStore.shouldDiscover(false, true, 20, now - hour, now))
        assertTrue(ExtensionStore.shouldDiscover(false, true, 20, now - 7 * hour, now))
    }
}
