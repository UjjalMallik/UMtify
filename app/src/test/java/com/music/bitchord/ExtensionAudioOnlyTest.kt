package com.music.bitchord

import com.music.bitchord.extensions.ActionRequest
import com.music.bitchord.extensions.Catalog
import com.music.bitchord.extensions.CodeHost
import com.music.bitchord.extensions.CuratedCatalog
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.ExtensionStore
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audio-only policy (2026-12-26): only extensions that stream or
 * download songs stay, install, or surface. Qobuz (audio + lyrics)
 * and FLAC Bridge (audio + manual Verify) stay; Fresh Home, Never
 * Play, Last.fm and Lyrics Romanizer are removed everywhere.
 */
class ExtensionAudioOnlyTest {

    private fun manifest(
        id: String,
        actions: List<String>,
        provides: List<String> = emptyList(),
    ) = Manifest(
        id = id,
        name = id,
        version = "1.0",
        author = "test",
        actions = actions.map { ActionRequest(it) },
        provides = provides,
    )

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
    fun `install gate refuses non audio and allows audio`() {
        ExtensionManager.checkInstallable(
            manifest("community.spotiflacbridge", listOf("audio.source", "webview.auth")),
        )
        val refused = runCatching {
            ExtensionManager.checkInstallable(
                manifest("example.never", listOf("menu.items", "playback.control")),
            )
        }
        assertTrue(refused.isFailure)
        assertTrue(
            refused.exceptionOrNull()?.message?.contains("only installs audio") == true,
        )
    }

    @Test
    fun `migration selector removes non audio and keeps audio data`() {
        fun installed(id: String, actions: List<String>) = InstalledExtension(
            id = id,
            manifest = manifest(id, actions),
            grantedKeys = emptySet(),
        )
        val doomed = ExtensionManager.nonAudioInstalledIds(
            listOf(
                installed("io.github.you.qobuz", listOf("lyrics.provide", "audio.source")),
                installed("audio.lossless.flac", listOf("audio.source", "trackinfo.provide")),
                installed("community.spotiflacbridge", listOf("audio.source", "webview.auth")),
                installed("example.freshhome", listOf("home.sections")),
                installed("example.neverplay", listOf("menu.items", "playback.events")),
                installed("example.lastfm", listOf("playback.events", "trackinfo.provide")),
            ),
        )
        assertEquals(
            listOf("example.freshhome", "example.neverplay", "example.lastfm"),
            doomed,
        )
        // Idempotent: a second pass over the survivors removes none.
        assertTrue(
            ExtensionManager.nonAudioInstalledIds(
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
