package com.music.bitchord

import com.music.bitchord.extensions.ActionRequest
import com.music.bitchord.extensions.Catalog
import com.music.bitchord.extensions.CodeHost
import com.music.bitchord.extensions.CuratedCatalog
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.ExtensionStore
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.extensions.Setting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audio-only policy (2026-12-26) plus the 2027-01-01
 * device audit: only extensions that stream or download
 * songs stay, install, or surface, and removed packages
 * are refused and purged. Qobuz (audio + lyrics) and
 * Lossless FLAC (declares webview.auth, no pressable
 * button, works login-free) stay; Echo FLAC Bridge
 * (verified session expired, every lane errored), Solid
 * Source (none-only CC catalogue), Ima-flow (lossy-only
 * JioSaavn duplicate), Fresh Home, Never Play, Last.fm,
 * Lyrics Romanizer and the old FLAC Bridge Multi package
 * are removed.
 */
class ExtensionAudioOnlyTest {

    private fun manifest(
        id: String,
        actions: List<String>,
        provides: List<String> = emptyList(),
        settings: List<Setting> = emptyList(),
    ) = Manifest(
        id = id,
        name = id,
        version = "1.0",
        author = "test",
        actions = actions.map { ActionRequest(it) },
        provides = provides,
        settings = settings,
    )

    private fun button(key: String, label: String = key) =
        Setting(key = key, type = "button", label = label)

    @Test
    fun `predicate keeps audio and download hybrids only`() {
        assertTrue(
            manifest("io.github.you.qobuz", listOf("lyrics.provide", "audio.source", "download.source"))
                .isAudioExtension(),
        )
        assertTrue(manifest("example.dl", listOf("download.source")).isAudioExtension())
        assertFalse(manifest("example.romanizer", listOf("lyrics.romanize")).isAudioExtension())
        assertFalse(
            manifest(
                "example.lastfm",
                listOf("playback.events", "webview.page", "webview.auth", "trackinfo.provide"),
            ).isAudioExtension(),
        )
        assertFalse(manifest("example.home", listOf("home.sections")).isAudioExtension())
        assertFalse(manifest("example.unknown", listOf("made.up")).isAudioExtension())
        assertFalse(manifest("example.none", emptyList()).isAudioExtension())
    }

    @Test
    fun `predicate reads legacy provides`() {
        assertTrue(
            manifest("example.legacy", emptyList(), provides = listOf("audio-source"))
                .isAudioExtension(),
        )
        assertFalse(
            manifest("example.legacylyrics", emptyList(), provides = listOf("lyrics"))
                .isAudioExtension(),
        )
    }

    @Test
    fun `install gate refuses non audio and removed, allows verify-button auth`() {
        // Audio stays: Qobuz shape, Lossless FLAC shape
        // (webview.auth declared, only sync/clear-cache buttons),
        // a verify button with no auth action (cannot open a
        // page, so it cannot be a sign-in path), and the Echo
        // FLAC Bridge shape (webview.auth + pressable verify
        // button), allowed since the 2027-01-01 reversal.
        ExtensionManager.checkInstallable(
            manifest("io.github.you.qobuz", listOf("lyrics.provide", "audio.source")),
        )
        ExtensionManager.checkInstallable(
            manifest(
                "audio.lossless.flac",
                listOf("audio.source", "download.source", "webview.auth", "webview.page"),
                settings = listOf(button("btn_sync_pool"), button("btn_clear_cache")),
            ),
        )
        ExtensionManager.checkInstallable(
            manifest(
                "example.localverify",
                listOf("audio.source"),
                settings = listOf(button("force_verify")),
            ),
        )
        // Removed 2027-01-01: refused whatever they declare.
        for (removedId in listOf(
            "io.gitlab.solidsnakeater.echoflacbridge",
            "io.gitlab.solidsnakeater.solidsource",
        )) {
            val refused = runCatching {
                ExtensionManager.checkInstallable(
                    manifest(
                        removedId,
                        listOf("audio.source", "download.source", "webview.auth", "storage", "network"),
                        settings = listOf(button("force_verify")),
                    ),
                )
            }
            assertTrue(refused.isFailure)
            assertTrue(
                refused.exceptionOrNull()?.message
                    ?.contains("was removed") == true,
            )
        }
        val nonAudio = runCatching {
            ExtensionManager.checkInstallable(
                manifest("example.never", listOf("menu.items", "playback.control")),
            )
        }
        assertTrue(nonAudio.isFailure)
        assertTrue(
            nonAudio.exceptionOrNull()?.message
                ?.contains("only installs audio") == true,
        )
        // The known removed id is refused whatever it declares,
        // verify button or not.
        val removedId = runCatching {
            ExtensionManager.checkInstallable(
                manifest(
                    "community.spotiflacbridge",
                    listOf("audio.source", "download.source", "webview.auth"),
                    settings = listOf(button("force_verify")),
                ),
            )
        }
        assertTrue(removedId.isFailure)
        assertTrue(
            removedId.exceptionOrNull()?.message
                ?.contains("was removed") == true,
        )
    }

    @Test
    fun `sign-in predicate needs auth action and pressable button`() {
        assertTrue(
            manifest(
                "example.bridge",
                listOf("audio.source", "webview.auth"),
                settings = listOf(button("verify_qobuz")),
            ).requiresWebsiteSignIn(),
        )
        assertFalse(
            manifest(
                "audio.lossless.flac",
                listOf("audio.source", "webview.auth"),
                settings = listOf(button("btn_sync_pool"), button("btn_clear_cache")),
            ).requiresWebsiteSignIn(),
        )
        assertFalse(
            manifest(
                "example.localverify",
                listOf("audio.source"),
                settings = listOf(button("force_verify")),
            ).requiresWebsiteSignIn(),
        )
        // The removed id alone is not a sign-in shape; it is
        // refused by identity, not by its declared actions.
        val removed = manifest("community.spotiflacbridge", listOf("audio.source"))
        assertFalse(removed.requiresWebsiteSignIn())
        assertTrue(removed.isRemovedExtension())
        assertFalse(removed.isInstallableAudioExtension())
        // Echo's shape is a sign-in shape, but the package is
        // removed, so it is not installable either way.
        val echo = manifest(
            "io.gitlab.solidsnakeater.echoflacbridge",
            listOf("audio.source", "webview.auth"),
            settings = listOf(button("force_verify")),
        )
        assertTrue(echo.requiresWebsiteSignIn())
        assertTrue(echo.isRemovedExtension())
        assertFalse(echo.isInstallableAudioExtension())
        assertFalse(echo.isLoginFreeAudioExtension())
        // Ima-flow is removed by display name (id never bundled).
        val imaFlow = manifest("example.whatever", listOf("audio.source"))
            .copy(name = "Ima-flow")
        assertTrue(imaFlow.isRemovedExtension())
        assertFalse(imaFlow.isInstallableAudioExtension())
    }

    @Test
    fun `migration selector removes non audio and removed, keeps working audio`() {
        fun installed(
            id: String,
            actions: List<String>,
            settings: List<Setting> = emptyList(),
        ) = InstalledExtension(
            id = id,
            manifest = manifest(id, actions, settings = settings),
            grantedKeys = emptySet(),
        )
        val doomed = ExtensionManager.removableInstalledIds(
            listOf(
                installed("io.github.you.qobuz", listOf("lyrics.provide", "audio.source")),
                installed(
                    "audio.lossless.flac",
                    listOf("audio.source", "webview.auth", "trackinfo.provide"),
                    settings = listOf(button("btn_clear_cache")),
                ),
                // Removed 2027-01-01: purged on upgrade.
                InstalledExtension(
                    id = "example.imaflow",
                    manifest = manifest(
                        "example.imaflow",
                        listOf("audio.source", "download.source"),
                    ).copy(name = "Ima-flow"),
                    grantedKeys = emptySet(),
                ),
                installed(
                    "io.gitlab.solidsnakeater.echoflacbridge",
                    listOf("audio.source", "download.source", "webview.auth", "storage"),
                    settings = listOf(button("force_verify")),
                ),
                installed(
                    "io.gitlab.solidsnakeater.solidsource",
                    listOf("audio.source", "download.source", "network"),
                ),
                installed(
                    "community.spotiflacbridge",
                    listOf("audio.source", "webview.auth"),
                    settings = listOf(button("force_verify")),
                ),
                installed("example.freshhome", listOf("home.sections")),
                installed("example.neverplay", listOf("menu.items", "playback.events")),
                installed("example.lastfm", listOf("playback.events", "trackinfo.provide")),
            ),
        )
        assertEquals(
            listOf(
                "example.imaflow",
                "io.gitlab.solidsnakeater.echoflacbridge",
                "io.gitlab.solidsnakeater.solidsource",
                "community.spotiflacbridge", "example.freshhome",
                "example.neverplay", "example.lastfm",
            ),
            doomed,
        )
        // Idempotent: a second pass over the survivors removes none.
        assertTrue(
            ExtensionManager.removableInstalledIds(
                listOf(installed("io.github.you.qobuz", listOf("audio.source"))),
            ).isEmpty(),
        )
    }

    @Test
    fun `catalog and discovery filters fail closed`() {
        fun entry(id: String, actions: List<String>) = Catalog.Entry(
            id = id,
            name = id,
            version = "1.0",
            versionCode = 1,
            author = "test",
            actions = actions.map { ActionRequest(it) },
            url = "https://example.com/$id.zip",
            sha256 = "",
            repo = "you/$id",
        )
        val catalog = Catalog(
            name = "Pack",
            extensions = listOf(
                entry("example.audio", listOf("audio.source")),
                entry(
                    "io.gitlab.solidsnakeater.echoflacbridge",
                    listOf("audio.source", "download.source", "webview.auth"),
                ),
                entry("community.spotiflacbridge", listOf("audio.source", "webview.auth")),
                entry("example.stats", listOf("playback.events")),
                entry("example.unknown", emptyList()),
            ),
        )
        assertEquals(
            listOf("example.audio"),
            catalog.audioOnly().extensions.map { it.id },
        )
        val merged = ExtensionStore.mergeHostEntries(
            previous = listOf(entry("example.oldstats", listOf("playback.events"))),
            freshByHost = mapOf(
                CodeHost.GITHUB to listOf(
                    entry("example.audio", listOf("download.source")),
                    entry("example.home", listOf("home.sections")),
                ),
            ),
            failedHosts = setOf(CodeHost.CODEBERG),
        )
        assertEquals(listOf("example.audio"), merged.map { it.id })
    }

    @Test
    fun `curated predicate matches the shipped two`() {
        fun curated(key: String, actions: List<String>) = CuratedCatalog.Entry(
            key = key,
            name = key,
            version = "1.0",
            actions = actions,
        )
        assertTrue(curated("qobuz", listOf("lyrics.provide", "audio.source")).isAudioExtension())
        assertTrue(curated("lossless", listOf("audio.source", "webview.page")).isAudioExtension())
        // Removed ids fail the curated predicate too.
        assertFalse(
            CuratedCatalog.Entry(
                key = "echo-flac-bridge",
                id = "io.gitlab.solidsnakeater.echoflacbridge",
                name = "Echo FLAC Bridge",
                version = "1.0.1",
                actions = listOf("audio.source", "download.source"),
            ).isAudioExtension(),
        )
        assertFalse(curated("romanizer", listOf("lyrics.romanize")).isAudioExtension())
        assertFalse(curated("unknown", emptyList()).isAudioExtension())
    }

    @Test
    fun `shipped curated catalog has two bundled entries`() {
        // Mirrors assets/extensions/curated-catalog.json; the
        // bundled zips carry the same id/version/actions.
        val catalog = CuratedCatalog.parse(
            """{"format":1,"entries":[
              {"key":"qobuz","id":"io.github.you.qobuz","name":"Qobuz","version":"1.2.1","versionCode":13,"author":"You","tier":"recommended","bundledAsset":"Qobuz.zip","actions":["lyrics.provide","audio.source","download.source","settings.page","network"]},
              {"key":"lossless-flac","id":"audio.lossless.flac","name":"Lossless FLAC","version":"1.1.6","versionCode":8,"author":"Lossless Audio","tier":"recommended","bundledAsset":"Lossless FLAC.zip","actions":["audio.source","download.source","trackinfo.provide","webview.page","webview.auth","settings.page","storage","notify","network"]}
            ]}""",
        )
        assertEquals(2, catalog.entries.size)
        assertEquals(
            listOf("io.github.you.qobuz", "audio.lossless.flac"),
            catalog.entries.map { it.id },
        )
        assertTrue(catalog.entries.all { it.isAudioExtension() })
        assertTrue(catalog.entries.all { it.bundledAsset != null })
        assertEquals(
            listOf("recommended", "recommended"),
            catalog.entries.map { it.tier },
        )
        // Removed entries are denylisted by name and not seeded.
        assertTrue(CuratedCatalog.isDeniedCommunity("Echo FLAC Bridge"))
        assertTrue(CuratedCatalog.isDeniedCommunity("Solid Source"))
        assertTrue(CuratedCatalog.isDeniedCommunity("Ima-flow"))
        assertFalse(
            "io.gitlab.solidsnakeater.echoflacbridge" in
                ExtensionManager.BUNDLED_SEED_IDS,
        )
        assertFalse(
            "io.gitlab.solidsnakeater.solidsource" in
                ExtensionManager.BUNDLED_SEED_IDS,
        )
    }
}
