package com.music.bitchord

import com.music.bitchord.extensions.Catalog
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
}
