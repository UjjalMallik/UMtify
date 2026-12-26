package com.music.bitchord

import com.music.bitchord.extensions.Action
import com.music.bitchord.extensions.BlockQueryCache
import com.music.bitchord.extensions.ExtBlock
import com.music.bitchord.extensions.ExtBlockGroup
import com.music.bitchord.extensions.ExtensionEventMapper
import com.music.bitchord.extensions.ActionRequest
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.ExtensionPlaybackJson
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Manifest
import com.music.bitchord.extensions.PendingExtensionInstall
import com.music.bitchord.extensions.PlaybackSnapshot
import com.music.bitchord.extensions.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Patch B (playback events/control + blocks): snapshot-to-event
 * mapping with dedupe/throttling, the nowPlaying payload, block
 * parsing caps and fail-soft shapes, the block cache, and badge
 * honesty for the actions this patch wires.
 */
class ExtensionPlaybackBlocksTest {

    private fun track(id: String) = TrackInfo(
        id = id,
        uri = "umtify:track:$id",
        title = "Song $id",
        artist = "Artist",
        artists = listOf("Artist"),
        album = "Album",
        durationMs = 200_000L,
    )

    private fun snapshot(
        id: String? = "a",
        playing: Boolean = true,
        positionMs: Long = 0L,
        state: String = "ready",
        atMs: Long = 1_000L,
        queue: List<TrackInfo> = emptyList(),
        queueIndex: Int = 0,
    ) = PlaybackSnapshot(
        track = id?.let(::track),
        isPlaying = playing,
        positionMs = positionMs,
        durationMs = 200_000L,
        state = state,
        queue = queue,
        queueIndex = queueIndex,
        atMs = atMs,
    )

    // ---- Event mapping ----------------------------------------------

    @Test
    fun `track start emits track playback and queue once`() {
        val mapper = ExtensionEventMapper()
        val events = mapper.onSnapshot(
            snapshot(queue = listOf(track("a"), track("b"))),
        )
        assertEquals(
            listOf("track", "playback", "queue"),
            events.map { it.name },
        )
        assertTrue(events[0].json.contains("\"state\":\"started\""))
        assertTrue(events[0].json.contains("\"title\":\"Song a\""))
        assertTrue(events[1].json.contains("\"state\":\"playing\""))
        assertTrue(events[2].json.contains("\"currentIndex\":0"))
        // The same snapshot again is not a transition.
        assertTrue(
            mapper.onSnapshot(
                snapshot(queue = listOf(track("a"), track("b"))),
            ).isEmpty(),
        )
    }

    @Test
    fun `pause resume seek and end are distinct playback states`() {
        val mapper = ExtensionEventMapper()
        mapper.onSnapshot(snapshot(atMs = 1_000L))
        val paused = mapper.onSnapshot(
            snapshot(playing = false, positionMs = 5_000L, atMs = 6_000L),
        )
        assertEquals(1, paused.size)
        assertTrue(paused[0].json.contains("\"state\":\"paused\""))
        // Buffering is not a pause.
        assertTrue(
            mapper.onSnapshot(
                snapshot(
                    playing = false,
                    positionMs = 5_000L,
                    state = "buffering",
                    atMs = 7_000L,
                ),
            ).isEmpty(),
        )
        val resumed = mapper.onSnapshot(
            snapshot(positionMs = 5_000L, atMs = 8_000L),
        )
        assertTrue(resumed[0].json.contains("\"state\":\"playing\""))
        val seeked = mapper.onSnapshot(
            snapshot(positionMs = 60_000L, atMs = 9_000L),
        )
        assertTrue(seeked[0].json.contains("\"state\":\"seeked\""))
        val ended = mapper.onSnapshot(
            snapshot(
                playing = false,
                positionMs = 200_000L,
                state = "ended",
                atMs = 10_000L,
            ),
        )
        assertTrue(ended[0].json.contains("\"state\":\"ended\""))
    }

    @Test
    fun `changing track early is a skip and carries the previous track`() {
        val mapper = ExtensionEventMapper()
        mapper.onSnapshot(snapshot(atMs = 1_000L))
        val events = mapper.onSnapshot(
            snapshot(id = "b", positionMs = 0L, atMs = 31_000L),
        )
        val skipped = events.first { it.name == "playback" }
        assertTrue(skipped.json.contains("\"state\":\"skipped\""))
        assertTrue(skipped.json.contains("\"skipped\":true"))
        val started = events.first { it.name == "track" }
        assertTrue(started.json.contains("\"previousTrack\""))
        assertTrue(started.json.contains("Song a"))
    }

    @Test
    fun `position ticks are throttled and stop when paused`() {
        val mapper = ExtensionEventMapper(positionTickMs = 15_000L)
        mapper.onSnapshot(snapshot(atMs = 1_000L))
        assertNull(mapper.positionTick(10_000L))
        val tick = mapper.positionTick(16_500L)
        assertTrue(tick != null && tick.json.contains("\"state\":\"position\""))
        assertTrue(tick!!.json.contains("\"positionMs\":15500"))
        assertNull(mapper.positionTick(20_000L))
        mapper.onSnapshot(
            snapshot(playing = false, positionMs = 20_000L, atMs = 21_000L),
        )
        assertNull(mapper.positionTick(60_000L))
    }

    @Test
    fun `queue shape changes emit queue but position drift does not`() {
        val mapper = ExtensionEventMapper()
        mapper.onSnapshot(
            snapshot(queue = listOf(track("a")), atMs = 1_000L),
        )
        assertTrue(
            mapper.onSnapshot(
                snapshot(
                    positionMs = 1_000L,
                    queue = listOf(track("a")),
                    atMs = 2_000L,
                ),
            ).isEmpty(),
        )
        val changed = mapper.onSnapshot(
            snapshot(
                positionMs = 2_000L,
                queue = listOf(track("a"), track("b")),
                atMs = 3_000L,
            ),
        )
        assertEquals(listOf("queue"), changed.map { it.name })
    }

    @Test
    fun `nowPlaying carries flat and nested track with live position`() {
        val json = ExtensionPlaybackJson.nowPlaying(
            snapshot(positionMs = 42_000L),
        )
        assertTrue(json != null)
        assertTrue(json!!.contains("\"title\":\"Song a\""))
        assertTrue(json.contains("\"track\":{"))
        assertTrue(json.contains("\"positionMs\":42000"))
        assertTrue(json.contains("\"state\":\"playing\""))
        assertNull(
            ExtensionPlaybackJson.nowPlaying(snapshot(id = null)),
        )
    }

    // ---- Blocks ------------------------------------------------------

    @Test
    fun `trackinfo section card and text blocks parse`() {
        val blocks = ExtBlock.parseList(
            """
            [{"type":"section","title":"Lossless FLAC","blocks":[
              {"type":"card","title":"Audio: Qobuz","subtitle":"FLAC · 16-bit"},
              {"type":"text","style":"caption","text":"ISRC traccia: X"}
            ]}]
            """.trimIndent(),
        )
        assertEquals(1, blocks.size)
        assertEquals("section", blocks[0].type)
        assertEquals(2, blocks[0].children.size)
        assertEquals("Audio: Qobuz", blocks[0].children[0].title)
        assertEquals("ISRC traccia: X", blocks[0].children[1].text)
    }

    @Test
    fun `menu and player button blocks keep their tap action`() {
        val blocks = ExtBlock.parseList(
            """{"blocks":[{"type":"button","label":"Never play this","action":"never.toggle","icon":"block"}]}""",
        )
        assertEquals(1, blocks.size)
        assertEquals("Never play this", blocks[0].title)
        assertEquals("never.toggle", blocks[0].action)
        assertTrue(blocks[0].tappable)
    }

    @Test
    fun `malformed answers are no blocks never an exception`() {
        assertTrue(ExtBlock.parseList(null).isEmpty())
        assertTrue(ExtBlock.parseList("not json").isEmpty())
        assertTrue(ExtBlock.parseList("""{"nope":1}""").isEmpty())
        assertTrue(ExtBlock.parseList("""[1,"x",null,{}]""").isEmpty())
    }

    @Test
    fun `only playable uris yield a video id`() {
        assertEquals(
            "dQw4w9WgXcQ",
            ExtBlock.videoIdFromUri("umtify:track:dQw4w9WgXcQ"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            ExtBlock.videoIdFromUri(
                "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=x",
            ),
        )
        assertNull(
            ExtBlock.videoIdFromUri("spotify:track:4uLU6hMCjMI75M1A2tKUQC"),
        )
        assertNull(ExtBlock.videoIdFromUri("https://example.com/song"))
    }

    @Test
    fun `block cache honours ttl and bounds its size`() {
        val cache = BlockQueryCache(ttlMs = 1_000L, maxEntries = 2)
        val groups = listOf(ExtBlockGroup("e", "E", emptyList()))
        cache.put("a", groups, nowMs = 0L)
        assertEquals(groups, cache.get("a", nowMs = 500L))
        assertNull(cache.get("a", nowMs = 1_500L))
        cache.put("a", groups, nowMs = 2_000L)
        cache.put("b", groups, nowMs = 2_000L)
        cache.put("c", groups, nowMs = 2_000L)
        assertNull(cache.get("a", nowMs = 2_100L))
        assertEquals(groups, cache.get("c", nowMs = 2_100L))
    }

    @Test
    fun `control and events require declared granted and enabled`() {
        fun ext(granted: Set<String>, enabled: Boolean = true) =
            InstalledExtension(
                id = "example.control",
                manifest = Manifest(
                    id = "example.control",
                    name = "Example",
                    version = "1.0",
                    author = "test",
                    actions = listOf(
                        ActionRequest("playback.control"),
                        ActionRequest("playback.events"),
                    ),
                ),
                grantedKeys = granted,
                enabled = enabled,
            )
        assertTrue(
            ExtensionManager.isGranted(
                ext(setOf("playback.control")),
                Action.PLAYBACK_CONTROL,
            ),
        )
        assertFalse(
            ExtensionManager.isGranted(
                ext(setOf("playback.events")),
                Action.PLAYBACK_CONTROL,
            ),
        )
        assertFalse(
            ExtensionManager.isGranted(
                ext(setOf("playback.control"), enabled = false),
                Action.PLAYBACK_CONTROL,
            ),
        )
        // Legacy grant spellings migrate.
        assertTrue(
            ExtensionManager.isGranted(
                ext(setOf("player.control")),
                Action.PLAYBACK_CONTROL,
            ),
        )
    }

    // ---- Badge honesty ----------------------------------------------

    @Test
    fun `wired actions are unbadged and unported ones stay badged`() {
        val unported = PendingExtensionInstall.UNPORTED_ACTIONS
        for (action in listOf(
            Action.PLAYBACK_EVENTS,
            Action.PLAYBACK_CONTROL,
            Action.HOME_SECTIONS,
            Action.MENU_ITEMS,
            Action.PLAYER_BUTTONS,
            Action.TRACKINFO_PROVIDE,
            Action.WEBVIEW_AUTH,
        )) {
            assertFalse("$action still badged", action in unported)
        }
        for (action in listOf(
            Action.SEARCH_PROVIDE,
            Action.WEBVIEW_PAGE,
            Action.UI_STYLE,
            Action.ATTEST,
        )) {
            assertTrue("$action lost its badge", action in unported)
        }
    }
}
