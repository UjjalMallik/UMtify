package com.music.bitchord

import com.music.bitchord.extensions.Action
import com.music.bitchord.extensions.ActionRequest
import com.music.bitchord.extensions.Catalog
import com.music.bitchord.extensions.Category
import com.music.bitchord.extensions.CuratedAction
import com.music.bitchord.extensions.CuratedCatalog
import com.music.bitchord.extensions.CuratedMatch
import com.music.bitchord.extensions.CuratedStore
import com.music.bitchord.extensions.ExtensionBadge
import com.music.bitchord.extensions.ExtensionBadgeKind
import com.music.bitchord.extensions.ExtensionHealth
import com.music.bitchord.extensions.LyricsDiagnostic
import com.music.bitchord.extensions.PendingExtensionInstall
import com.music.bitchord.extensions.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Patch C: badge honesty, curated Store actions, categories, diagnostics. */
class ExtensionBadgeStoreCleanupTest {

    @Test
    fun `badge distinguishes core works from needs update to work`() {
        // Lossless FLAC shape: working audio/download core, page missing.
        val core = ExtensionBadge.of(
            setOf(
                Action.AUDIO_SOURCE, Action.DOWNLOAD_SOURCE,
                Action.TRACKINFO_PROVIDE, Action.WEBVIEW_PAGE,
                Action.WEBVIEW_AUTH,
            ),
        )
        // Audio core + only optional non-audio extras (trackinfo,
        // own page, website sign-in): working as intended under
        // the audio-only + login-free policy, no scary badge.
        assertEquals(ExtensionBadgeKind.CORE_WORKS_OPTIONAL_EXTRAS, core.kind)
        assertEquals(
            listOf(
                Action.TRACKINFO_PROVIDE, Action.WEBVIEW_PAGE,
                Action.WEBVIEW_AUTH,
            ),
            core.missing,
        )
        assertFalse(core.needsFutureUpdate)

        // Audio core plus a genuinely missing extra still badges.
        val mixed = ExtensionBadge.of(
            setOf(Action.AUDIO_SOURCE, Action.WEBVIEW_PAGE, Action.SEARCH_PROVIDE),
        )
        assertEquals(ExtensionBadgeKind.CORE_WORKS_EXTRA_MISSING, mixed.kind)
        assertTrue(mixed.needsFutureUpdate)

        // Lyrics-only plus an optional extra is not suppressed:
        // suppression is for the audio/download core.
        val lyricsOnly = ExtensionBadge.of(
            setOf(Action.LYRICS_PROVIDE, Action.WEBVIEW_PAGE),
        )
        assertEquals(ExtensionBadgeKind.CORE_WORKS_EXTRA_MISSING, lyricsOnly.kind)

        // Optional extras with no core at all still cannot work.
        val extrasOnly = ExtensionBadge.of(
            setOf(
                Action.TRACKINFO_PROVIDE, Action.WEBVIEW_PAGE,
                Action.WEBVIEW_AUTH,
            ),
        )
        assertEquals(ExtensionBadgeKind.NEEDS_UPDATE_TO_WORK, extrasOnly.kind)

        // Search-only shape: no ported core hook at all.
        val dead = ExtensionBadge.of(
            setOf(Action.SEARCH_PROVIDE, Action.SETTINGS_PAGE, Action.STORAGE),
        )
        assertEquals(ExtensionBadgeKind.NEEDS_UPDATE_TO_WORK, dead.kind)
        assertEquals(listOf(Action.SEARCH_PROVIDE), dead.missing)

        // Sign-in alone is support, not a working core.
        val authOnly = ExtensionBadge.of(
            setOf(Action.WEBVIEW_AUTH, Action.UI_STYLE, Action.SETTINGS_PAGE),
        )
        assertEquals(ExtensionBadgeKind.NEEDS_UPDATE_TO_WORK, authOnly.kind)
        assertEquals(
            listOf(Action.WEBVIEW_AUTH, Action.UI_STYLE),
            authOnly.missing,
        )

        // Last.fm shape after audio-only removal: no ported core
        // hook remains, so it cannot work at all.
        val lastFm = ExtensionBadge.of(
            setOf(
                Action.PLAYBACK_EVENTS, Action.WEBVIEW_PAGE,
                Action.WEBVIEW_AUTH, Action.TRACKINFO_PROVIDE,
            ),
        )
        assertEquals(ExtensionBadgeKind.NEEDS_UPDATE_TO_WORK, lastFm.kind)
        assertEquals(
            listOf(
                Action.PLAYBACK_EVENTS, Action.TRACKINFO_PROVIDE,
                Action.WEBVIEW_PAGE, Action.WEBVIEW_AUTH,
            ),
            lastFm.missing,
        )

        // Romanize machinery was removed; a romanize-only shape
        // cannot work (and cannot install) any more.
        val clean = ExtensionBadge.of(
            setOf(Action.LYRICS_ROMANIZE),
        )
        assertEquals(ExtensionBadgeKind.NEEDS_UPDATE_TO_WORK, clean.kind)
        assertTrue(clean.needsFutureUpdate)

        assertEquals(
            ExtensionBadgeKind.UNKNOWN,
            ExtensionBadge.of(emptySet()).kind,
        )
        // Missing list is in catalogue order, not set order.
        val many = ExtensionBadge.of(
            setOf(Action.ATTEST, Action.UI_STYLE, Action.SEARCH_PROVIDE),
        )
        assertEquals(
            listOf(Action.SEARCH_PROVIDE, Action.UI_STYLE, Action.ATTEST),
            many.missing,
        )
    }

    @Test
    fun `curated badge merges twin actions like other rows`() {
        // Catalog lists only a working hook; the installed twin
        // declares an unported one the badge must not hide.
        val merged = Store.mergedActions(
            setOf(Action.AUDIO_SOURCE),
            listOf(setOf(Action.WEBVIEW_PAGE), setOf(Action.NETWORK)),
        )
        val badge = ExtensionBadge.of(merged)
        assertEquals(ExtensionBadgeKind.CORE_WORKS_OPTIONAL_EXTRAS, badge.kind)
        assertFalse(badge.needsFutureUpdate)
        assertEquals(listOf(Action.WEBVIEW_PAGE), badge.missing)
        // The unported set: removed Patch B hooks, removed website
        // sign-in, plus the never-ported actions. Qobuz lyrics
        // stays ported.
        assertEquals(
            setOf(
                Action.PLAYBACK_EVENTS, Action.PLAYBACK_CONTROL,
                Action.HOME_SECTIONS, Action.MENU_ITEMS,
                Action.PLAYER_BUTTONS, Action.TRACKINFO_PROVIDE,
                Action.LYRICS_ROMANIZE,
                Action.SEARCH_PROVIDE, Action.WEBVIEW_PAGE, Action.WEBVIEW_AUTH,
                Action.UI_STYLE, Action.ATTEST,
            ),
            PendingExtensionInstall.UNPORTED_ACTIONS,
        )
    }

    private fun curated(
        key: String = "x",
        id: String? = null,
        name: String = "X",
        versionCode: Int = 0,
        bundled: Boolean = false,
    ) = CuratedCatalog.Entry(
        key = key,
        id = id,
        name = name,
        version = "1.0",
        versionCode = versionCode,
        bundledAsset = if (bundled) "X.zip" else null,
    )

    private fun found(
        id: String,
        name: String,
        versionCode: Int,
        repositoryUrl: String? = null,
    ) = CuratedMatch(
        entry = Catalog.Entry(
            id = id,
            name = name,
            version = "1.0",
            versionCode = versionCode,
            author = "Tester",
            actions = listOf(ActionRequest("audio.source")),
            url = "https://example.com/x.zip",
            sha256 = "",
        ),
        repositoryUrl = repositoryUrl,
    )

    @Test
    fun `curated bundled update only when catalog versionCode is newer`() {
        val entry = curated(id = "x.a", versionCode = 5, bundled = true)
        assertEquals(
            CuratedAction.INSTALL_BUNDLED,
            CuratedStore.action(entry, null, null, null),
        )
        // Newer catalog than installed: update via the bundled zip.
        assertEquals(
            CuratedAction.UPDATE_BUNDLED,
            CuratedStore.action(entry, "x.a", 4, null),
        )
        // Equal and older catalog: installed, no update offered.
        assertEquals(
            CuratedAction.INSTALLED,
            CuratedStore.action(entry, "x.a", 5, null),
        )
        assertEquals(
            CuratedAction.INSTALLED,
            CuratedStore.action(entry, "x.a", 6, null),
        )
        // A name-only copy with a different id is never replaced.
        assertEquals(
            CuratedAction.INSTALLED,
            CuratedStore.action(entry, "other.id", 1, null),
        )
    }

    @Test
    fun `non-bundled curated row browses or installs the found entry`() {
        val romanizer = curated(key = "lyrics-romanizer", name = "Lyrics Romanizer")
        // Nothing found yet: honest browse route, never a dead end.
        assertEquals(
            CuratedAction.BROWSE_TO_INSTALL,
            CuratedStore.action(romanizer, null, null, null),
        )
        assertNull(CuratedStore.match(romanizer, emptyList()))

        // A browsed community copy matches by exact name and installs.
        val match = CuratedStore.match(
            romanizer,
            listOf(
                found("other.ext", "Something Else", 9),
                found("example.romanizer", "lyrics romanizer", 4),
                found("example.romanizer", "Lyrics Romanizer", 7),
            ),
        )
        assertEquals(7, match?.entry?.versionCode)
        // On a versionCode tie the repository entry wins.
        val tied = CuratedStore.match(
            romanizer,
            listOf(
                found("example.romanizer", "Lyrics Romanizer", 7),
                found(
                    "example.romanizer", "Lyrics Romanizer", 7,
                    repositoryUrl = "https://example.com/index.json",
                ),
            ),
        )
        assertEquals("https://example.com/index.json", tied?.repositoryUrl)
        assertEquals(
            CuratedAction.INSTALL_FOUND,
            CuratedStore.action(romanizer, null, null, match),
        )

        // Installed copy: newer found entry of the same id updates,
        // equal/older or a different id stays installed.
        assertEquals(
            CuratedAction.UPDATE_FOUND,
            CuratedStore.action(romanizer, "example.romanizer", 6, match),
        )
        assertEquals(
            CuratedAction.INSTALLED,
            CuratedStore.action(romanizer, "example.romanizer", 7, match),
        )
        assertEquals(
            CuratedAction.INSTALLED,
            CuratedStore.action(romanizer, "hand.installed", 1, match),
        )

        // Denylisted names never match, even by exact name.
        val freshHome = curated(key = "fresh-home", name = "Fresh Home")
        assertNull(
            CuratedStore.match(
                freshHome,
                listOf(found("example.fresh", "Fresh Home", 3)),
            ),
        )
        // Bundled entries match by verified id, not by name.
        val qobuz = curated(id = "io.github.you.qobuz", name = "Qobuz", bundled = true)
        assertNull(
            CuratedStore.match(
                qobuz,
                listOf(found("impostor.qobuz", "Qobuz", 99)),
            ),
        )
        assertEquals(
            "io.github.you.qobuz",
            CuratedStore.match(
                qobuz,
                listOf(found("io.github.you.qobuz", "Qobuz", 5)),
            )?.entry?.id,
        )
    }

    @Test
    fun `declared category wins over the download tools override`() {
        // Qobuz declares playback and also provides downloads.
        assertEquals(
            Category.PLAYBACK,
            Category.of(
                "playback",
                setOf(
                    Action.LYRICS_PROVIDE, Action.AUDIO_SOURCE,
                    Action.DOWNLOAD_SOURCE,
                ),
            ),
        )
        // Lossless FLAC declares tools: respected as declared.
        assertEquals(
            Category.TOOLS,
            Category.of(
                "tools",
                setOf(Action.AUDIO_SOURCE, Action.DOWNLOAD_SOURCE),
            ),
        )
        // Last.fm declares stats and playback.events is wired now.
        assertEquals(
            Category.STATS,
            Category.of(
                "stats",
                setOf(Action.PLAYBACK_EVENTS, Action.TRACKINFO_PROVIDE),
            ),
        )
        // A declared category that does not fit falls back to actions.
        assertEquals(
            Category.LYRICS,
            Category.of("stats", setOf(Action.LYRICS_PROVIDE)),
        )
        // Undeclared derivation: events-only is stats, events with
        // control is playback, download-only is tools.
        assertEquals(
            Category.STATS,
            Category.of(null, setOf(Action.PLAYBACK_EVENTS, Action.NETWORK)),
        )
        assertEquals(
            Category.PLAYBACK,
            Category.of(
                null,
                setOf(Action.PLAYBACK_EVENTS, Action.PLAYBACK_CONTROL),
            ),
        )
        assertEquals(
            Category.TOOLS,
            Category.of(null, setOf(Action.DOWNLOAD_SOURCE, Action.NETWORK)),
        )
        assertEquals(
            Category.DISCOVERY,
            Category.of(null, setOf(Action.HOME_SECTIONS)),
        )
        assertEquals(Category.OTHER, Category.of(null, setOf(Action.NETWORK)))
        assertEquals(Category.OTHER, Category.of("bogus", emptySet()))
    }

    @Test
    fun `lyrics diagnostics go stale and clear per extension`() {
        val now = 1_700_000_000_000L
        val fresh = LyricsDiagnostic(
            "a.ext", LyricsDiagnostic.Kind.RETURNED, atMs = now - 60_000L,
        )
        val stale = LyricsDiagnostic(
            "b.ext", LyricsDiagnostic.Kind.ERROR, "boom",
            atMs = now - LyricsDiagnostic.MAX_AGE_MS - 1L,
        )
        val future = LyricsDiagnostic(
            "c.ext", LyricsDiagnostic.Kind.NONE, atMs = now + 60_000L,
        )
        assertEquals(
            listOf(fresh),
            LyricsDiagnostic.visible(listOf(fresh, stale, future), now),
        )
        assertEquals(
            listOf(stale),
            LyricsDiagnostic.cleared(listOf(fresh, stale), "a.ext"),
        )
        assertTrue(LyricsDiagnostic.cleared(listOf(fresh), "a.ext").isEmpty())
    }

    @Test
    fun `health prefers runtime error and reports quarantine window`() {
        val now = 1_700_000_000_000L
        val quarantined = ExtensionHealth.of(
            quarantineReason = "crashed",
            retryAtMs = now + 30_000L,
            startError = "start failed",
            runtimeError = null,
            nowMs = now,
        )
        assertTrue(quarantined.quarantined)
        assertEquals("crashed", quarantined.quarantineReason)
        assertEquals("start failed", quarantined.lastError)

        val recovered = ExtensionHealth.of(
            quarantineReason = "crashed",
            retryAtMs = now - 1L,
            startError = null,
            runtimeError = "hook threw",
            nowMs = now,
        )
        assertFalse(recovered.quarantined)
        assertEquals("hook threw", recovered.lastError)

        val clean = ExtensionHealth.of(null, 0L, null, "  ", now)
        assertNull(clean.lastError)
        assertFalse(clean.quarantined)
    }
}
