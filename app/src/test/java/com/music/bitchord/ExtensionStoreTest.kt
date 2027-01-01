package com.music.bitchord

import com.music.bitchord.extensions.Action
import com.music.bitchord.extensions.Catalog
import com.music.bitchord.extensions.CuratedCatalog
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.ExtensionPackage
import com.music.bitchord.extensions.ExtensionRuntime
import com.music.bitchord.extensions.CodeHost
import com.music.bitchord.extensions.Discovery
import com.music.bitchord.extensions.ExtensionStore
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.extensions.RateLimitBackoff
import com.music.bitchord.extensions.Category
import com.music.bitchord.extensions.LyricsResult
import com.music.bitchord.extensions.Store
import com.music.bitchord.extensions.StoreAction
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
              "actions": [
                { "name": "lyrics.provide", "why": "Synced lyrics" },
                { "name": "audio.source", "why": "Streams songs" }
              ],
              "category": "playback"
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
        assertTrue(Store.matches(entry, "example synced", Category.PLAYBACK))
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
              {"key":"b","name":"Never Play","version":"1.1.0","tier":"optional","actions":["menu.items","player.buttons","webview.page"]}
            ]}""",
        )
        assertEquals(2, catalog.entries.size)
        assertFalse(catalog.entries[0].needsFutureUpdate())
        assertTrue(catalog.entries[1].needsFutureUpdate())
        assertTrue(CuratedCatalog.matches(catalog.entries[1], "never", null))
        // Denylist reversal (2027-01-01): Solid Source and Echo
        // FLAC Bridge are curated bundled entries now.
        assertFalse(CuratedCatalog.isDeniedCommunity("Solid Source"))
        assertFalse(CuratedCatalog.isDeniedCommunity("Echo FLAC Bridge"))
        assertFalse(CuratedCatalog.isDeniedCommunity("Qobuz"))
        // 2026-12-23 removals: broken/redundant extensions stay out of
        // curated, community and index lists alike.
        assertTrue(CuratedCatalog.isDeniedCommunity("Melzo — Spotify Pro"))
        assertTrue(CuratedCatalog.isDeniedCommunity("Stream Bridge"))
        assertTrue(CuratedCatalog.isDeniedCommunity("NullBeat"))
        assertTrue(CuratedCatalog.isDeniedCommunity("Soundlink"))
        assertTrue(CuratedCatalog.isDeniedCommunity("SoundCloud for Scadify"))
        // The old FLAC Bridge Multi package stays out of every
        // list (its id is refused at install too); that name
        // does not match the new Echo FLAC Bridge.
        assertTrue(CuratedCatalog.isDeniedCommunity("FLAC Bridge Multi"))
        assertFalse(CuratedCatalog.isDeniedCommunity("Lossless FLAC"))
        assertFalse(CuratedCatalog.isDeniedCommunity("Never Play"))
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
        // Only the two reliably-lossless bundled extensions seed;
        // Echo FLAC Bridge (needs user-started verification) and
        // Solid Source (niche CC catalogue) are bundled but not
        // seeded until device-proven. SoundCloud for Scadify was
        // removed (built-in SoundCloud already covers it, its
        // search hook is unported).
        assertEquals(
            setOf(
                "io.github.you.qobuz",
                "audio.lossless.flac",
            ),
            ExtensionManager.BUNDLED_SEED_IDS,
        )
        // Discovery is explicit-only: entry never starts it, however stale
        // the cached snapshot is; Browse Community / Check for updates do.
        assertFalse(ExtensionStore.shouldDiscover(false))
        assertTrue(ExtensionStore.shouldDiscover(true))
    }

    @Test
    fun `failed host keeps its cached entries when another host succeeds`() {
        val base = Catalog.parse(index).extensions.single()
        val githubOld = base.copy(id = "example.github", name = "GitHub Old", repo = "you/old")
        val codebergOld = base.copy(
            id = "example.codeberg", name = "Codeberg Old", repo = "codeberg:you/old",
        )
        val githubNew = base.copy(id = "example.github", name = "GitHub New", repo = "you/old")
        val merged = ExtensionStore.mergeHostEntries(
            previous = listOf(githubOld, codebergOld),
            freshByHost = mapOf(CodeHost.GITHUB to listOf(githubNew)),
            failedHosts = setOf(CodeHost.CODEBERG),
        )
        // Fresh GitHub row wins its id; failed Codeberg keeps its cached row.
        assertEquals(listOf("GitHub New", "Codeberg Old"), merged.map { it.name })
        // A host that answered fresh with nothing drops its old rows.
        val emptied = ExtensionStore.mergeHostEntries(
            previous = listOf(githubOld, codebergOld),
            freshByHost = mapOf(CodeHost.GITHUB to emptyList(), CodeHost.CODEBERG to emptyList()),
            failedHosts = emptySet(),
        )
        assertTrue(emptied.isEmpty())
    }

    @Test
    fun `blocked hides only the repository own rows`() {
        val catalog = Catalog.parse(index)
        val withBlockedRow = catalog.copy(
            extensions = catalog.extensions + catalog.extensions.single().copy(
                id = "example.bad", name = "Bad", sha256 = "deadbeef",
            ),
        )
        val shown = withBlockedRow.withoutBlockedEntries()
        assertEquals(listOf("example.lyrics"), shown.extensions.map { it.id })
        // The blocked list itself is preserved for parsing compatibility;
        // nothing here touches installed extensions.
        assertEquals(1, shown.blocked.size)
    }

    @Test
    fun `index checksum is required and must match`() {
        val entry = Catalog.parse(index).extensions.single()
        val bytes = "package-bytes".toByteArray()
        // Empty sha256 refuses instead of skipping verification.
        assertTrue(
            runCatching { ExtensionManager.checkIndexChecksum(entry.copy(sha256 = ""), bytes) }
                .isFailure,
        )
        // Mismatch refuses; the real hash passes.
        assertTrue(
            runCatching { ExtensionManager.checkIndexChecksum(entry, bytes) }.isFailure,
        )
        ExtensionManager.checkIndexChecksum(
            entry.copy(sha256 = ExtensionPackage.sha256(bytes)), bytes,
        )
    }

    @Test
    fun `catalog row is bound to package version and actions`() {
        val entry = Catalog.parse(index).extensions.single()
        // Exact match passes.
        ExtensionManager.checkEntryBinding(entry, entry.preview())
        // Version drift refuses.
        assertTrue(
            runCatching {
                ExtensionManager.checkEntryBinding(entry, entry.preview().copy(versionCode = 13))
            }.isFailure,
        )
        // A package declaring more actions than its row refuses.
        assertTrue(
            runCatching {
                ExtensionManager.checkEntryBinding(
                    entry,
                    entry.preview().copy(
                        actions = entry.actions +
                            com.music.bitchord.extensions.ActionRequest("network", "calls home"),
                    ),
                )
            }.isFailure,
        )
        // A row that declares no actions cannot hide any: the install
        // prompt shows the real manifest, so binding still passes.
        ExtensionManager.checkEntryBinding(entry.copy(actions = emptyList()), entry.preview())
    }

    @Test
    fun `queue event registers under playback events instead of crashing`() {
        // NullBeat died at load on unknown event "queue" (prelude
        // mayListen). Registration is still accepted under the
        // declared playback.events action so scripts load, but
        // extensions are audio-only now: no playback events are
        // emitted, so the action is honestly badged unported.
        assertEquals(
            Action.PLAYBACK_EVENTS,
            ExtensionRuntime.EVENTS[ExtensionRuntime.EVENT_QUEUE],
        )
        assertEquals("queue", ExtensionRuntime.EVENT_QUEUE)
        assertTrue(
            Action.PLAYBACK_EVENTS in
                com.music.bitchord.extensions.PendingExtensionInstall.UNPORTED_ACTIONS,
        )
    }
}
