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
 * Audio-only + login-free policy (2026-12-26): only extensions
 * that stream or download songs without login/verification stay,
 * install, or surface. Qobuz (audio + lyrics) and Lossless FLAC
 * (declares webview.auth, no pressable button, works login-free)
 * stay; Fresh Home, Never Play, Last.fm, Lyrics Romanizer and
 * FLAC Bridge Multi (website verification) are removed.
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
    fun `install gate refuses non audio and sign-in extensions`() {
        // Login-free audio stays: Qobuz shape, Lossless FLAC shape
        // (webview.auth declared, only sync/clear-cache buttons),
        // and a verify button with no auth action (cannot open a
        // page, so it cannot be a sign-in path).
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
        // FLAC Bridge shape: webview.auth + pressable verify button.
        val bridge = runCatching {
            ExtensionManager.checkInstallable(
                manifest(
                    "example.bridge",
                    listOf("audio.source", "download.source", "webview.auth"),
                    settings = listOf(button("force_verify"), button("verify_all")),
                ),
            )
        }
        assertTrue(bridge.isFailure)
        assertTrue(
            bridge.exceptionOrNull()?.message
                ?.contains("login-free") == true,
        )
        // The known removed id is refused whatever it declares.
        val removedId = runCatching {
            ExtensionManager.checkInstallable(
                manifest("community.spotiflacbridge", listOf("audio.source")),
            )
        }
        assertTrue(removedId.isFailure)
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
        assertTrue(
            manifest("community.spotiflacbridge", listOf("audio.source"))
                .requiresWebsiteSignIn(),
        )
    }

    @Test
    fun `migration selector removes non audio and sign-in, keeps login-free`() {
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
                installed("example.imaflow", listOf("audio.source", "download.source")),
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
        assertFalse(curated("romanizer", listOf("lyrics.romanize")).isAudioExtension())
        assertFalse(curated("unknown", emptyList()).isAudioExtension())
    }
}
