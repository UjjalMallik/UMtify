package com.music.bitchord

import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeTapAction
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.homeMixTail
import com.music.bitchord.data.model.homeTapAction
import com.music.bitchord.playback.QueueShuffle
import com.music.bitchord.playback.QueueTimeline
import com.music.bitchord.playback.smart.RecommendationEngine
import com.music.bitchord.ui.screens.shelfItemId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue 3: a Home card plays exactly what it displays — same track,
 * same mix, same seed head — across Song mixes, Listen again, Covers
 * and remixes, and Trending songs for you.
 */
class HomeTapTargetTest {

    private fun item(
        title: String = "Song",
        subtitle: String = "Song • Artist",
        videoId: String? = null,
        browseId: String? = null,
        type: BrowseType? = null,
        playlistId: String? = null,
        seedVideoId: String? = null,
        localUri: String? = null,
        localPath: String? = null,
    ) = ShelfItem(
        title = title,
        subtitle = subtitle,
        thumbnailUrl = "https://img/cover.jpg",
        videoId = videoId,
        browseId = browseId,
        type = type,
        playlistId = playlistId,
        seedVideoId = seedVideoId,
        localUri = localUri,
        localPath = localPath,
    )

    @Test
    fun `track card plays its exact videoId`() {
        val action = homeTapAction(
            item(videoId = "coverVersion123"),
            "Covers and remixes",
        )
        assertEquals(HomeTapAction.PlayTrack("coverVersion123"), action)
        assertEquals(
            HomeTapAction.PlayTrack("trending9"),
            homeTapAction(item(videoId = "trending9"), "Trending songs for you"),
        )
    }

    @Test
    fun `smart mix card resolves its encoded identity`() {
        val browseId = RecommendationEngine.encodeSmartMix(
            RecommendationEngine.SmartMixIdentity(
                kind = "artist",
                label = "Artist A Mix",
                artist = "Artist A",
                seedVideoId = "seedA",
                seedTitle = "Seed Song",
                seedArtist = "Artist A",
            ),
        )
        val action = homeTapAction(
            item(title = "Artist A Mix", browseId = browseId, seedVideoId = "seedA"),
            "Song mixes",
        )
        assertEquals(HomeTapAction.SmartCollection(browseId), action)
    }

    @Test
    fun `smart mix identity round-trips and legacy keys have none`() {
        val identity = RecommendationEngine.SmartMixIdentity(
            kind = "chill",
            label = "Chill Mix",
            artist = "Arijit Singh & Friends",
            seedVideoId = "abc:123",
            seedTitle = "Tum Hi Ho (Live)",
            seedArtist = "Arijit Singh",
        )
        val parsed = RecommendationEngine.parseSmartMix(
            RecommendationEngine.encodeSmartMix(identity),
        )
        assertEquals(identity, parsed)
        // Legacy generic keys carried no identity at all — the root
        // cause of "displayed Artist A, played Artist B".
        assertNull(RecommendationEngine.parseSmartMix("smart:mix:top_artist"))
        assertNull(RecommendationEngine.parseSmartMix("smart:mix:vibe_cluster"))
        assertNull(RecommendationEngine.parseSmartMix("smart:mix:artist:Artist A"))
    }

    @Test
    fun `mix queue head is the card seed and duplicates collapse behind it`() {
        val seed = Song(videoId = "seedA", title = "Seed Song", artist = "Artist A", thumbnailUrl = null)
        val candidates = listOf(
            Song(videoId = "other1", title = "Other", artist = "B", thumbnailUrl = null),
            Song(videoId = "seedA", title = "Seed Song", artist = "Artist A", thumbnailUrl = null),
            Song(videoId = "other1", title = "Other", artist = "B", thumbnailUrl = null),
            Song(videoId = "", title = "Blank", artist = "B", thumbnailUrl = null),
            Song(videoId = "other2", title = "Other 2", artist = "C", thumbnailUrl = null),
        )
        val queue = RecommendationEngine.mixQueue(seed, candidates)
        assertEquals(listOf("seedA", "other1", "other2"), queue.map { it.videoId })
    }

    @Test
    fun `remote mix card plays its exact playlist seeded by its seed`() {
        val action = homeTapAction(
            item(
                title = "Artist A Mix",
                videoId = "seedA",
                playlistId = "RDTMAK5uy_example",
                seedVideoId = "seedA",
            ),
            "Song mixes",
        )
        assertEquals(
            HomeTapAction.RadioMix("seedA", "RDTMAK5uy_example"),
            action,
        )
        // Seed falls back to the card's own videoId.
        assertEquals(
            HomeTapAction.RadioMix("seedB", "RDAMVMseedB"),
            homeTapAction(item(videoId = "seedB", playlistId = "RDAMVMseedB"), "Song mixes"),
        )
    }

    @Test
    fun `curated playlist plays inside Song mixes and opens elsewhere`() {
        val playlist = item(
            title = "Chill Hits",
            subtitle = "Playlist • YouTube Music",
            browseId = "VLPLchill",
            type = BrowseType.PLAYLIST,
        )
        assertEquals(
            HomeTapAction.PlayPlaylist("VLPLchill"),
            homeTapAction(playlist, "Song mixes"),
        )
        assertEquals(
            HomeTapAction.OpenPage("VLPLchill"),
            homeTapAction(playlist, "Recommended playlists"),
        )
    }

    @Test
    fun `album and artist cards open their page even with a stray videoId`() {
        assertEquals(
            HomeTapAction.OpenPage("MPREb_album"),
            homeTapAction(
                item(videoId = "stray", browseId = "MPREb_album", type = BrowseType.ALBUM),
                "New releases",
            ),
        )
        assertEquals(
            HomeTapAction.OpenPage("UCartist"),
            homeTapAction(
                item(videoId = "stray", browseId = "UCartist", type = BrowseType.ARTIST),
                "Your favorite artists",
            ),
        )
    }

    @Test
    fun `blank videoId local row plays its file identity`() {
        val action = homeTapAction(
            item(
                videoId = "",
                localUri = "content://media/external/audio/media/42",
            ),
            "Listen again",
        )
        assertEquals(
            HomeTapAction.PlayTrack("content://media/external/audio/media/42"),
            action,
        )
        // No identity at all: never Song(videoId = "").
        assertEquals(
            HomeTapAction.OpenPage(null),
            homeTapAction(item(videoId = ""), "Listen again"),
        )
    }

    @Test
    fun `parser preserves mix playlistId and seed from watch endpoint`() {
        val json = """
        {
          "musicCarouselShelfRenderer": {
            "header": {
              "musicCarouselShelfBasicHeaderRenderer": {
                "title": { "runs": [{ "text": "Song mixes" }] }
              }
            },
            "contents": [
              {
                "musicTwoRowItemRenderer": {
                  "title": { "runs": [{ "text": "Artist A Mix" }] },
                  "subtitle": { "runs": [{ "text": "Mix" }] },
                  "navigationEndpoint": {
                    "watchEndpoint": {
                      "videoId": "seedA",
                      "playlistId": "RDTMAK5uy_example"
                    }
                  },
                  "thumbnailRenderer": {
                    "musicThumbnailRenderer": {
                      "thumbnail": {
                        "thumbnails": [
                          { "url": "https://img/mix.jpg", "width": 544, "height": 544 }
                        ]
                      }
                    }
                  }
                }
              }
            ]
          }
        }
        """.trimIndent()
        val parsed = InnertubeParser.parseHomeContinuation(
            Json.parseToJsonElement(json),
        ).single().items.single()
        assertEquals("seedA", parsed.videoId)
        assertEquals("RDTMAK5uy_example", parsed.playlistId)
        assertEquals("seedA", parsed.seedVideoId)
        assertEquals(
            HomeTapAction.RadioMix("seedA", "RDTMAK5uy_example"),
            homeTapAction(parsed, "Song mixes"),
        )
    }

    @Test
    fun `shelf keys change when the card identity changes`() {
        val a = item(title = "Artist A Mix", browseId = "smart:mix:v2:a", seedVideoId = "seedA")
        val b = item(title = "Artist B Mix", browseId = "smart:mix:v2:b", seedVideoId = "seedB")
        assertNotEquals(shelfItemId(a), shelfItemId(b))
        // Same seed, different mix playlist: distinct cards, distinct keys.
        val mix1 = item(videoId = "seedA", playlistId = "RDTMone", seedVideoId = "seedA")
        val mix2 = item(videoId = "seedA", playlistId = "RDTMtwo", seedVideoId = "seedA")
        assertNotEquals(shelfItemId(mix1), shelfItemId(mix2))
        assertEquals(shelfItemId(a), shelfItemId(a.copy()))
    }

    @Test
    fun `shuffled starting order keeps the tapped track at the head`() {
        val songs = (1..10).map {
            Song(videoId = "v$it", title = "Song $it", artist = "Artist $it", thumbnailUrl = null)
        }
        val order = QueueShuffle.startingOrder(songs, startIndex = 3)
        assertEquals("v4", order.first().videoId)
        assertEquals(songs.map { it.videoId }.toSet(), order.map { it.videoId }.toSet())
    }

    @Test
    fun `context queue starts at the exact selected occurrence`() {
        val duplicate = Song(videoId = "dup", title = "Dup", artist = "A", thumbnailUrl = null)
        val songs = listOf(
            Song(videoId = "first", title = "First", artist = "A", thumbnailUrl = null),
            duplicate,
            Song(videoId = "mid", title = "Mid", artist = "A", thumbnailUrl = null),
            duplicate.copy(),
        )
        val result = QueueTimeline.buildContextQueue(
            currentTimeline = emptyList(),
            currentIndex = 0,
            newContextSongs = songs,
            selectedIndex = 3,
            contextSource = com.music.bitchord.playback.QueueSource(
                "Song mixes",
                com.music.bitchord.data.model.PlaybackSourceType.HOME,
            ),
        )
        assertEquals(3, result.startIndex)
        assertEquals("dup", result.timeline[result.startIndex].videoId)
        assertTrue(result.timeline.size >= 4)
    }

    @Test
    fun `seed-first mix tail drops only the seed and keeps order`() {
        val songs = listOf("seed", "a", "b", "seed", "c").map {
            Song(videoId = it, title = it, artist = "Artist", thumbnailUrl = null)
        }
        assertEquals(listOf("a", "b", "c"), homeMixTail("seed", songs).map { it.videoId })
        assertEquals(emptyList<Song>(), homeMixTail("seed", songs.take(1)))
    }
}
