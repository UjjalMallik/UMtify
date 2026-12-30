package com.music.bitchord

import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.ArtistNameIndex
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPagingTest {

    @Test
    fun `podcast search drops ordinary music rows`() {
        fun row(videoId: String, title: String, subtitle: String) = """
          {
            "musicResponsiveListItemRenderer": {
              "playlistItemData": { "videoId": "$videoId" },
              "flexColumns": [
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "$title" }] }
                } },
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "$subtitle" }] }
                } }
              ]
            }
          }
        """.trimIndent()
        val json = """{ "contents": [${row("music", "Ordinary Song", "Song • Artist • 3:10")},
            ${row("episode", "Episode 12", "Episode • Daily Tech Podcast • 45:00")}] }"""

        val page = InnertubeParser.parseSearchPage(
            Json.parseToJsonElement(json).jsonObject,
            filter = SearchFilter.PODCASTS,
        )

        val episode = page.rows.filterIsInstance<SearchResult.Track>().single().song
        assertEquals("episode", episode.videoId)
        assertTrue(episode.isPodcast)
    }

    @Test
    fun `videos tab returns video rows and songs tab does not leak browse cards`() {
        val json = """
        { "contents": [
          { "musicResponsiveListItemRenderer": {
              "playlistItemData": { "videoId": "vid1" },
              "navigationEndpoint": { "watchEndpoint": { "videoId": "vid1",
                "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig":
                  { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } },
              "flexColumns": [
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "Official Video" }] } } },
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "Video \u2022 Artist \u2022 3:10" }] } } }
              ] } },
          { "musicTwoRowItemRenderer": {
              "title": { "runs": [{ "text": "Some Album" }] },
              "subtitle": { "runs": [{ "text": "Album \u2022 2024" }] },
              "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb123" } }
          } },
          { "musicResponsiveListItemRenderer": {
              "navigationEndpoint": { "browseEndpoint": { "browseId": "UCartist1" } },
              "flexColumns": [
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "Artist One" }] } } },
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "Artist" }] } } }
              ] } }
        ] }
        """.trimIndent()
        val root = Json.parseToJsonElement(json).jsonObject
        val videos = InnertubeParser.parseSearchPage(root, SearchFilter.VIDEOS)
        assertEquals(listOf("vid1"), videos.rows.filterIsInstance<SearchResult.Track>().map { it.song.videoId })
        // Two-row grid album (alternate lane shape) + prefix-inferred type.
        val albums = InnertubeParser.parseSearchPage(root, SearchFilter.ALBUMS)
        assertEquals(listOf("MPREb123"), albums.rows.filterIsInstance<SearchResult.Browse>().map { it.item.browseId })
        assertEquals(BrowseType.ALBUM, albums.rows.filterIsInstance<SearchResult.Browse>().single().item.type)
        // Artist row without pageType is inferred from the UC prefix.
        val artists = InnertubeParser.parseSearchPage(root, SearchFilter.ARTISTS)
        assertEquals(listOf("UCartist1"), artists.rows.filterIsInstance<SearchResult.Browse>().map { it.item.browseId })
    }

    @Test
    fun `two row track cards parse as tracks on songs and videos`() {
        // The ANDROID_MUSIC guest lane serves grid cards; a card whose
        // navigation is a watchEndpoint is a track. It used to be
        // dropped whole, emptying Songs/Videos on a grid answer.
        val json = """
        { "contents": [
          { "musicTwoRowItemRenderer": {
              "title": { "runs": [{ "text": "Grid Song" }] },
              "subtitle": { "runs": [{ "text": "Song \u2022 Grid Artist \u2022 3:10" }] },
              "navigationEndpoint": { "watchEndpoint": { "videoId": "grid1",
                "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig":
                  { "musicVideoType": "MUSIC_VIDEO_TYPE_ATV" } } } },
              "thumbnailRenderer": { "musicThumbnailRenderer": { "thumbnail":
                { "thumbnails": [{ "url": "https://example.com/sq.jpg",
                  "width": 120, "height": 120 }] } } }
          } },
          { "musicTwoRowItemRenderer": {
              "title": { "runs": [{ "text": "Grid Video" }] },
              "subtitle": { "runs": [{ "text": "Video \u2022 Grid Artist \u2022 4:00" }] },
              "navigationEndpoint": { "watchEndpoint": { "videoId": "grid2",
                "watchEndpointMusicSupportedConfigs": { "watchEndpointMusicConfig":
                  { "musicVideoType": "MUSIC_VIDEO_TYPE_OMV" } } } }
          } },
          { "musicTwoRowItemRenderer": {
              "title": { "runs": [{ "text": "Grid Album" }] },
              "subtitle": { "runs": [{ "text": "Album \u2022 2024" }] },
              "navigationEndpoint": { "browseEndpoint": { "browseId": "MPREb999" } },
              "thumbnailOverlay": { "musicItemThumbnailOverlayRenderer": {
                "content": { "musicPlayButtonRenderer": {
                  "playNavigationEndpoint": { "watchEndpoint":
                    { "videoId": "album-first-track" } } } } } }
          } },
          { "musicTwoRowItemRenderer": {
              "title": { "runs": [{ "text": "Grid Song" }] },
              "subtitle": { "runs": [{ "text": "Song \u2022 Grid Artist \u2022 3:10" }] },
              "navigationEndpoint": { "watchEndpoint": { "videoId": "grid1" } }
          } }
        ] }
        """.trimIndent()
        val root = Json.parseToJsonElement(json).jsonObject
        val songs = InnertubeParser.parseSearchPage(root, SearchFilter.SONGS)
        // Deduped: grid1 once, plus the video card; album stays out.
        assertEquals(
            listOf("grid1", "grid2"),
            songs.rows.filterIsInstance<SearchResult.Track>().map { it.song.videoId },
        )
        val gridSong = songs.rows.filterIsInstance<SearchResult.Track>()
            .first { it.song.videoId == "grid1" }.song
        assertEquals("Grid Artist", gridSong.artist)
        assertFalse(gridSong.isVideoOrigin)
        // Videos tab keeps only the video-origin card.
        val videos = InnertubeParser.parseSearchPage(root, SearchFilter.VIDEOS)
        assertEquals(
            listOf("grid2"),
            videos.rows.filterIsInstance<SearchResult.Track>().map { it.song.videoId },
        )
        assertTrue(
            videos.rows.filterIsInstance<SearchResult.Track>().single().song.isVideoOrigin,
        )
        // The album card is still a browse item, not its first track.
        val albums = InnertubeParser.parseSearchPage(root, SearchFilter.ALBUMS)
        assertEquals(
            listOf("MPREb999"),
            albums.rows.filterIsInstance<SearchResult.Browse>().map { it.item.browseId },
        )
        assertTrue(albums.rows.filterIsInstance<SearchResult.Track>().isEmpty())
    }

    @Test
    fun `track titled like a bot check is not a refusal`() {
        val json = """
        { "contents": [{ "musicResponsiveListItemRenderer": {
            "playlistItemData": { "videoId": "x1" },
            "flexColumns": [
              { "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Sign in to confirm you are not a bot" }] } } },
              { "musicResponsiveListItemFlexColumnRenderer": {
                "text": { "runs": [{ "text": "Song \u2022 Artist \u2022 3:10" }] } } }
            ] } }] }
        """.trimIndent()
        val page = InnertubeParser.parseSearchPage(Json.parseToJsonElement(json).jsonObject)
        assertEquals(1, page.rows.size)
    }

    @Test
    fun `search song keeps artists that have no browse link`() {
        val json = """
        {
          "contents": [{
            "musicResponsiveListItemRenderer": {
              "playlistItemData": { "videoId": "pull-me-closer" },
              "flexColumns": [
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "Pull Me Closer (feat. JDP)" }] }
                } },
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [
                    { "text": "Song" }, { "text": " • " },
                    { "text": "BBYX", "navigationEndpoint": { "browseEndpoint": {
                      "browseId": "UC_BBYX", "browseEndpointContextSupportedConfigs": {
                        "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                      }
                    } } },
                    { "text": ", " },
                    { "text": "Kenny Can't Dance", "navigationEndpoint": { "browseEndpoint": {
                      "browseId": "UC_KENNY", "browseEndpointContextSupportedConfigs": {
                        "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                      }
                    } } },
                    { "text": ", " }, { "text": "Carla Frigo" },
                    { "text": " & " }, { "text": "Vinny Vibe" },
                    { "text": " • " }, { "text": "3:03" }
                  ] }
                } }
              ]
            }
          }]
        }
        """.trimIndent()

        val song = InnertubeParser.parseSearchSongs(Json.parseToJsonElement(json).jsonObject).single()

        assertEquals("BBYX, Kenny Can't Dance, Carla Frigo, Vinny Vibe", song.artist)
        assertEquals("UC_BBYX", song.artistId)
    }

    @Test
    fun `promoted song keeps every artist in a partially linked credit`() {
        val json = """
        {
          "contents": [{ "musicCardShelfRenderer": {
            "title": { "runs": [{ "text": "Pull Me Closer (feat. JDP)" }] },
            "subtitle": { "runs": [
              { "text": "Song" }, { "text": " • " },
              { "text": "BBYX", "navigationEndpoint": { "browseEndpoint": {
                "browseId": "UC_BBYX", "browseEndpointContextSupportedConfigs": {
                  "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                }
              } } },
              { "text": ", " }, { "text": "Kenny Can't Dance" },
              { "text": ", " }, { "text": "Carla Frigo" },
              { "text": " & " }, { "text": "Vinny Vibe" },
              { "text": " • " }, { "text": "3:03" }
            ] },
            "onTap": { "watchEndpoint": { "videoId": "pull-me-closer" } }
          } }]
        }
        """.trimIndent()

        val song = InnertubeParser.parseSearchPage(Json.parseToJsonElement(json).jsonObject)
            .rows.filterIsInstance<SearchResult.TopTrack>().single().song

        assertEquals("BBYX, Kenny Can't Dance, Carla Frigo, Vinny Vibe", song.artist)
    }

    @Test
    fun `shelf subtitle conversion preserves the complete artist segment`() {
        assertEquals(
            "BBYX, Kenny Can't Dance, Carla Frigo & Vinny Vibe",
            InnertubeParser.artistFromSubtitle(
                "Song • BBYX, Kenny Can't Dance, Carla Frigo & Vinny Vibe • 3:03",
            ),
        )
    }

    @Test
    fun `album rows inherit every artist from the release header`() {
        val json = """
        {
          "header": { "musicResponsiveHeaderRenderer": {
            "title": { "runs": [{ "text": "Pull Me Closer" }] },
            "straplineTextOne": { "runs": [
              { "text": "BBYX", "navigationEndpoint": { "browseEndpoint": {
                "browseId": "UC_BBYX", "browseEndpointContextSupportedConfigs": {
                  "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                }
              } } },
              { "text": ", " }, { "text": "Kenny Can't Dance" },
              { "text": ", " }, { "text": "Carla Frigo" },
              { "text": " & " }, { "text": "Vinny Vibe" }
            ] },
            "subtitle": { "runs": [
              { "text": "Album" }, { "text": " • " }, { "text": "2026" }
            ] }
          } },
          "contents": [{ "musicResponsiveListItemRenderer": {
            "playlistItemData": { "videoId": "pull-me-closer" },
            "flexColumns": [{ "musicResponsiveListItemFlexColumnRenderer": {
              "text": { "runs": [{ "text": "Pull Me Closer (feat. JDP)" }] }
            } }]
          } }]
        }
        """.trimIndent()

        val song = InnertubeParser.collectSongsDeep(Json.parseToJsonElement(json)).single()

        assertEquals("BBYX, Kenny Can't Dance, Carla Frigo, Vinny Vibe", song.artist)
        assertEquals("UC_BBYX", song.artistId)
    }

    @Test
    fun `watch queue keeps the full artist byline for autoplay and link lookup`() {
        val json = """
        {
          "contents": [{ "playlistPanelVideoRenderer": {
            "videoId": "pull-me-closer",
            "title": { "runs": [{ "text": "Pull Me Closer (feat. JDP)" }] },
            "longBylineText": { "runs": [
              { "text": "BBYX" }, { "text": ", " },
              { "text": "Kenny Can't Dance" }, { "text": ", " },
              { "text": "Carla Frigo" }, { "text": " & " },
              { "text": "Vinny Vibe" }, { "text": " • " },
              { "text": "Pull Me Closer" }
            ] },
            "lengthText": { "runs": [{ "text": "3:03" }] },
            "thumbnail": { "thumbnails": [{ "url": "https://example.test/cover.jpg" }] }
          } }]
        }
        """.trimIndent()

        val song = InnertubeParser.parseWatchQueue(Json.parseToJsonElement(json)).single()

        assertEquals("BBYX, Kenny Can't Dance, Carla Frigo & Vinny Vibe", song.artist)
    }

    @Test
    fun `a byline that links every artist keeps every channel`() {
        // The whole point: the byline states one endpoint per artist, and
        // taking only the first is what left every other credit with no page of
        // its own — so its name had to be searched for, and a search for a name
        // finds whoever else answers to it.
        fun artistRun(name: String, id: String) = """
          { "text": "$name", "navigationEndpoint": { "browseEndpoint": {
            "browseId": "$id", "browseEndpointContextSupportedConfigs": {
              "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
            }
          } } }
        """.trimIndent()
        val json = """
        {
          "contents": [{ "playlistPanelVideoRenderer": {
            "videoId": "pull-me-closer",
            "title": { "runs": [{ "text": "Pull Me Closer" }] },
            "longBylineText": { "runs": [
              ${artistRun("BedeoSa", "UC_BEDEO")}, { "text": ", " },
              ${artistRun("2115", "UC_2115")}, { "text": " & " },
              ${artistRun("Flexxy", "UC_FLEXXY")}, { "text": " • " },
              { "text": "Pull Me Closer", "navigationEndpoint": { "browseEndpoint": {
                "browseId": "MPREb_pull", "browseEndpointContextSupportedConfigs": {
                  "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ALBUM" }
                }
              } } }
            ] },
            "lengthText": { "runs": [{ "text": "3:03" }] },
            "thumbnail": { "thumbnails": [{ "url": "https://example.test/cover.jpg" }] }
          } }]
        }
        """.trimIndent()

        val song = InnertubeParser.parseWatchQueue(Json.parseToJsonElement(json)).single()

        assertEquals(listOf("BedeoSa", "2115", "Flexxy"), song.artists.map { it.name })
        assertEquals(
            listOf("UC_BEDEO", "UC_2115", "UC_FLEXXY"),
            song.artists.map { it.browseId },
        )
        // The first one is still the track's own artist id, which the rest of
        // the app reads.
        assertEquals("UC_BEDEO", song.artistId)
    }

    @Test
    fun `a partly linked byline keeps the linked artists and no others`() {
        // Nothing may be completed from what a previous test happened to parse,
        // or this would be asserting on another test's rows.
        ArtistNameIndex.forget()
        fun artistRun(name: String, id: String) = """
          { "text": "$name", "navigationEndpoint": { "browseEndpoint": {
            "browseId": "$id", "browseEndpointContextSupportedConfigs": {
              "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
            }
          } } }
        """.trimIndent()
        val json = """
        {
          "contents": [{ "playlistPanelVideoRenderer": {
            "videoId": "pull-me-closer",
            "title": { "runs": [{ "text": "Pull Me Closer" }] },
            "longBylineText": { "runs": [
              ${artistRun("BedeoSa", "UC_BEDEO")}, { "text": " & " },
              { "text": "2115" }
            ] },
            "lengthText": { "runs": [{ "text": "3:03" }] },
            "thumbnail": { "thumbnails": [{ "url": "https://example.test/cover.jpg" }] }
          } }]
        }
        """.trimIndent()

        val song = InnertubeParser.parseWatchQueue(Json.parseToJsonElement(json)).single()

        // "2115" is not credited here, because YouTube did not credit it — it
        // only named it. Inventing a credit for it would put a link on the wrong
        // row, and a name is not an identity.
        assertEquals(listOf("BedeoSa"), song.artists.map { it.name })
        assertEquals("BedeoSa & 2115", song.artist)
    }

    @Test
    fun `a name a row named but did not link is filled from what another row linked`() {
        // The real shape of this bug: one album links two of three names and
        // another album states the third. The gap is in the response, not in the
        // artist, so the credit the reader is missing is recovered from the rows
        // that did link it.
        ArtistNameIndex.forget()
        fun artistRun(name: String, id: String) = """
          { "text": "$name", "navigationEndpoint": { "browseEndpoint": {
            "browseId": "$id", "browseEndpointContextSupportedConfigs": {
              "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
            }
          } } }
        """.trimIndent()

        fun watchQueue(byline: String) = """
        {
          "contents": [{ "playlistPanelVideoRenderer": {
            "videoId": "pull-me-closer",
            "title": { "runs": [{ "text": "Pull Me Closer" }] },
            "longBylineText": { "runs": [$byline] },
            "lengthText": { "runs": [{ "text": "3:03" }] },
            "thumbnail": { "thumbnails": [{ "url": "https://example.test/cover.jpg" }] }
          } }]
        }
        """.trimIndent()

        // Another album, where every name is linked.
        InnertubeParser.parseWatchQueue(
            Json.parseToJsonElement(
                watchQueue("${artistRun("CBW", "UC_CBW")}, { \"text\": \", \" }, ${artistRun("White 2115", "UC_WHITE")}"),
            ),
        )

        val song = InnertubeParser.parseWatchQueue(
            Json.parseToJsonElement(
                watchQueue("${artistRun("CBW", "UC_CBW")}, { \"text\": \", \" }, { \"text\": \"White 2115\" }"),
            ),
        ).single()

        assertEquals(listOf("CBW", "White 2115"), song.artists.map { it.name })
        assertEquals("UC_WHITE", song.artists.first { it.name == "White 2115" }.browseId)
    }

    @Test
    fun `YouTube explicit badge is carried onto the song`() {
        fun row(id: String, badge: String) = """
          {
            "musicResponsiveListItemRenderer": {
              "playlistItemData": { "videoId": "$id" },
              "flexColumns": [
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "Starboy" }] }
                } },
                { "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "The Weeknd" }, { "text": " • " }, { "text": "3:50" }] }
                } }
              ],
              "badges": $badge
            }
          }
        """.trimIndent()
        val explicitBadge = """[{"musicInlineBadgeRenderer":{"icon":{"iconType":"MUSIC_EXPLICIT_BADGE"}}}]"""
        val json = """{"contents":[${row("explicit", explicitBadge)},${row("clean", "[]") }]}"""

        val songs = InnertubeParser.parseSearchSongs(Json.parseToJsonElement(json).jsonObject)

        assertTrue(songs.first { it.videoId == "explicit" }.isExplicit == true)
        // No badge is not proof of a clean edition: several YouTube renderer
        // shapes simply omit badges altogether.
        assertNull(songs.first { it.videoId == "clean" }.isExplicit)
    }

    /**
     * Searching an artist promotes them to a card and hangs three of their
     * songs off it. Those rows state only "Song • 3:16" — the credit is on the
     * card, said once — so each one used to come back as "Unknown artist".
     */
    @Test
    fun `songs under an artist card inherit the card's credit`() {
        val json = """
        {
          "contents": [
            {
              "musicCardShelfRenderer": {
                "title": { "runs": [{ "text": "MC STAN" }] },
                "subtitle": { "runs": [{ "text": "Artist • 12.3M monthly audience" }] },
                "onTap": {
                  "browseEndpoint": {
                    "browseId": "UCXPnAUkxJtng8M_5yWuSTjw",
                    "browseEndpointContextSupportedConfigs": {
                      "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                    }
                  }
                },
                "contents": [
                  {
                    "musicResponsiveListItemRenderer": {
                      "playlistItemData": { "videoId": "basti" },
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [{ "text": "Basti Ka Hasti" }] }
                        } },
                        { "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [{ "text": "Song" }, { "text": " • " }, { "text": "3:16" }] }
                        } }
                      ]
                    }
                  }
                ]
              }
            }
          ]
        }
        """.trimIndent()

        val page = InnertubeParser.parseSearchPage(Json.parseToJsonElement(json).jsonObject)

        val artist = (page.rows.first { it is SearchResult.Browse } as SearchResult.Browse).item
        assertEquals(BrowseType.ARTIST, artist.type)
        val song = page.rows.filterIsInstance<SearchResult.Track>().single().song
        assertEquals("basti", song.videoId)
        assertEquals("MC STAN", song.artist)
        assertEquals("UCXPnAUkxJtng8M_5yWuSTjw", song.artistId)
        // The card names who, never off which release — see [cardShelfCredit].
        assertNull(song.albumId)
    }

    /**
     * The other card shape lists *related* uploads rather than its own — a
     * dance cover, a choreography video — so the promoted track's credit must
     * not be lent to rows that carry their own.
     */
    @Test
    fun `rows under a song card keep their own credit`() {
        val json = """
        {
          "contents": [
            {
              "musicCardShelfRenderer": {
                "title": { "runs": [{ "text": "Shape of You" }] },
                "subtitle": { "runs": [
                  { "text": "Song" }, { "text": " • " },
                  { "text": "Ed Sheeran", "navigationEndpoint": { "browseEndpoint": {
                    "browseId": "UC_ED",
                    "browseEndpointContextSupportedConfigs": {
                      "browseEndpointContextMusicConfig": { "pageType": "MUSIC_PAGE_TYPE_ARTIST" }
                    }
                  } } },
                  { "text": " • " }, { "text": "4:24" }
                ] },
                "onTap": { "watchEndpoint": { "videoId": "shape" } },
                "contents": [
                  {
                    "musicResponsiveListItemRenderer": {
                      "playlistItemData": { "videoId": "cover" },
                      "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [{ "text": "Shape of you (Classical Dance)" }] }
                        } },
                        { "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [
                            { "text": "Pratibimb Productions" }, { "text": " • " }, { "text": "3:37" }
                          ] }
                        } }
                      ]
                    }
                  }
                ]
              }
            }
          ]
        }
        """.trimIndent()

        val page = InnertubeParser.parseSearchPage(Json.parseToJsonElement(json).jsonObject)

        val songs = page.rows.filterIsInstance<SearchResult.Track>().map { it.song } +
            page.rows.filterIsInstance<SearchResult.TopTrack>().map { it.song }
        assertEquals("Ed Sheeran", songs.first { it.videoId == "shape" }.artist)
        assertEquals("Pratibimb Productions", songs.first { it.videoId == "cover" }.artist)
        assertNull(songs.first { it.videoId == "cover" }.artistId)
    }

    @Test
    fun `search page keeps rows and next continuation`() {
        val json = """
        {
          "contents": {
            "sectionListRenderer": {
              "contents": [
                {
                  "musicShelfRenderer": {
                    "contents": [
                      {
                        "musicResponsiveListItemRenderer": {
                          "navigationEndpoint": {
                            "browseEndpoint": {
                              "browseId": "VLPL123",
                              "browseEndpointContextSupportedConfigs": {
                                "browseEndpointContextMusicConfig": {
                                  "pageType": "MUSIC_PAGE_TYPE_PLAYLIST"
                                }
                              }
                            }
                          },
                          "flexColumns": [
                            {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": "One hundred songs" }] }
                              }
                            },
                            {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": "Playlist" }] }
                              }
                            }
                          ],
                          "thumbnail": {
                            "musicThumbnailRenderer": {
                              "thumbnail": { "thumbnails": [{ "url": "https://example.test/art.jpg" }] }
                            }
                          }
                        }
                      }
                    ]
                  }
                },
                {
                  "continuationItemRenderer": {
                    "continuationEndpoint": {
                      "continuationCommand": { "token": "SEARCH_MORE" }
                    }
                  }
                }
              ]
            }
          }
        }
        """.trimIndent()

        val page = InnertubeParser.parseSearchPage(Json.parseToJsonElement(json).jsonObject)

        assertEquals("SEARCH_MORE", page.continuation)
        assertEquals(1, page.rows.size)
        val item = (page.rows.single() as SearchResult.Browse).item
        assertEquals("VLPL123", item.browseId)
        assertEquals("One hundred songs", item.title)
        assertEquals(BrowseType.PLAYLIST, item.type)
    }

    @Test
    fun `search page deduplicates repeated rows before pagination`() {
        val row = """
        {
          "musicResponsiveListItemRenderer": {
            "navigationEndpoint": {
              "browseEndpoint": {
                "browseId": "VLPL123",
                "browseEndpointContextSupportedConfigs": {
                  "browseEndpointContextMusicConfig": {
                    "pageType": "MUSIC_PAGE_TYPE_PLAYLIST"
                  }
                }
              }
            },
            "flexColumns": [
              {
                "musicResponsiveListItemFlexColumnRenderer": {
                  "text": { "runs": [{ "text": "Repeated playlist" }] }
                }
              }
            ]
          }
        }
        """.trimIndent()
        val json = """
        {
          "contents": [ $row, $row ],
          "continuations": [
            { "nextContinuationData": { "continuation": "NEXT_PAGE" } }
          ]
        }
        """.trimIndent()

        val page = InnertubeParser.parseSearchPage(Json.parseToJsonElement(json).jsonObject)

        assertEquals("NEXT_PAGE", page.continuation)
        assertEquals(1, page.rows.size)
        assertTrue(page.rows.single() is SearchResult.Browse)
    }

    @Test
    fun `playlist continuation rows are real tracks even without set video ids`() {
        val json = """
        {
          "continuationContents": {
            "musicPlaylistShelfContinuation": {
              "contents": [
                {
                  "musicResponsiveListItemRenderer": {
                    "playlistItemData": { "videoId": "song-2" },
                    "flexColumns": [
                      {
                        "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [{ "text": "Second page song" }] }
                        }
                      },
                      {
                        "musicResponsiveListItemFlexColumnRenderer": {
                          "text": { "runs": [{ "text": "Artist" }, { "text": " • " }, { "text": "3:21" }] }
                        }
                      }
                    ]
                  }
                }
              ],
              "continuations": [
                { "nextContinuationData": { "continuation": "PLAYLIST_MORE" } }
              ]
            }
          }
        }
        """.trimIndent()

        val page = InnertubeParser.parsePlaylistShelf(Json.parseToJsonElement(json).jsonObject)

        requireNotNull(page)
        assertEquals(listOf("song-2"), page.songs.map { it.videoId })
        assertEquals(emptyList<String>(), page.suggested.map { it.videoId })
        assertEquals("PLAYLIST_MORE", page.continuation)
    }

    @Test
    fun `album backing playlist comes from the header instead of recommendation shelves`() {
        val json = """
        {
          "contents": {
            "musicResponsiveHeaderRenderer": {
              "title": { "runs": [{ "text": "Full album" }] },
              "buttons": [{
                "musicPlayButtonRenderer": {
                  "playNavigationEndpoint": {
                    "watchPlaylistEndpoint": { "playlistId": "OLAK5uy_album" }
                  }
                }
              }]
            },
            "musicCarouselShelfRenderer": {
              "contents": [{
                "musicPlayButtonRenderer": {
                  "playNavigationEndpoint": {
                    "watchPlaylistEndpoint": { "playlistId": "OLAK5uy_recommendation" }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

        assertEquals(
            "OLAK5uy_album",
            InnertubeParser.parseAlbumPlaylistId(Json.parseToJsonElement(json).jsonObject),
        )
    }

    @Test
    fun `album backing playlist falls back to its canonical url`() {
        val json = """
        {
          "microformat": {
            "microformatDataRenderer": {
              "urlCanonical": "https://music.youtube.com/playlist?list=OLAK5uy_complete&feature=share"
            }
          }
        }
        """.trimIndent()

        assertEquals(
            "OLAK5uy_complete",
            InnertubeParser.parseAlbumPlaylistId(Json.parseToJsonElement(json).jsonObject),
        )
    }

    @Test
    fun `library item page keeps saved cards and next continuation`() {
        val json = """
        {
          "contents": [
            {
              "musicTwoRowItemRenderer": {
                "title": { "runs": [{ "text": "Road songs" }] },
                "subtitle": { "runs": [{ "text": "Playlist" }] },
                "navigationEndpoint": { "browseEndpoint": { "browseId": "VLPLROAD" } },
                "thumbnailRenderer": {
                  "musicThumbnailRenderer": {
                    "thumbnail": { "thumbnails": [{ "url": "https://example.test/road.jpg" }] }
                  }
                }
              }
            }
          ],
          "continuations": [
            { "nextContinuationData": { "continuation": "LIBRARY_MORE" } }
          ]
        }
        """.trimIndent()

        val page = InnertubeParser.parseLibraryItemPage(Json.parseToJsonElement(json).jsonObject)

        assertEquals("LIBRARY_MORE", page.continuation)
        assertEquals(1, page.items.size)
        assertEquals("VLPLROAD", page.items.single().browseId)
        assertEquals("Road songs", page.items.single().title)
    }

    @Test
    fun `user playlists filter still excludes non editable auto playlists after paging`() {
        val playlists = InnertubeParser.parseUserPlaylists(
            listOf(
                ShelfItem("Road songs", "Playlist", null, null, "VLPLROAD"),
                ShelfItem("Liked Music", "Auto playlist", null, null, "VLLM"),
                ShelfItem("Album", "Album", null, null, "MPREb_album"),
            ),
        )

        assertEquals(listOf("PLROAD"), playlists.map { it.playlistId })
    }

    @Test
    fun `podcast episode in musicMultiRowListItemRenderer is parsed with show title and duration`() {
        val json = """
        {
          "contents": [{
            "musicMultiRowListItemRenderer": {
              "title": { "runs": [{ "text": "Episode 123 - The Future of AI" }] },
              "subtitle": { "runs": [
                { "text": "2 Cents Podcast" }, { "text": " • " },
                { "text": "Jan 2026" }, { "text": " • " },
                { "text": "1:15:30" }
              ] },
              "onTap": { "watchEndpoint": { "videoId": "podcast_ep_123" } },
              "thumbnail": { "musicThumbnailRenderer": {
                "thumbnail": { "thumbnails": [{ "url": "https://example.test/ep.jpg" }] }
              } }
            }
          }]
        }
        """.trimIndent()

        val songs = InnertubeParser.collectSongsDeep(Json.parseToJsonElement(json))
        assertEquals(1, songs.size)
        val ep = songs.single()
        assertEquals("podcast_ep_123", ep.videoId)
        assertEquals("Episode 123 - The Future of AI", ep.title)
        assertEquals("2 Cents Podcast", ep.artist)
        assertEquals("1:15:30", ep.durationText)
        assertTrue(ep.isPodcast)
        assertFalse(ep.isVideo)
    }

    @Test
    fun `parsePlaylistShelf parses podcast episodes inside musicShelfRenderer`() {
        val json = """
        {
          "contents": {
            "singleColumnBrowseResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [{
                        "musicShelfRenderer": {
                          "title": { "runs": [{ "text": "Episodes" }] },
                          "contents": [{
                            "musicMultiRowListItemRenderer": {
                              "title": { "runs": [{ "text": "Every Episode of 2 Cents Podcast - Ep 1" }] },
                              "subtitle": { "runs": [{ "text": "2 Cents Podcast • 45:10" }] },
                              "onTap": { "watchEndpoint": { "videoId": "ep_1_vid" } }
                            }
                          }]
                        }
                      }]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

        val page = InnertubeParser.parsePlaylistShelf(Json.parseToJsonElement(json))
        org.junit.Assert.assertNotNull(page)
        assertEquals(1, page?.songs?.size)
        assertEquals("ep_1_vid", page?.songs?.single()?.videoId)
        assertEquals("Every Episode of 2 Cents Podcast - Ep 1", page?.songs?.single()?.title)
    }

    @Test
    fun `error shaped search response is a typed refusal not no results`() {
        val json = """{ "error": { "code": 400, "message": "Request blocked", "status": "FAILED_PRECONDITION" } }"""
        val response = Json.parseToJsonElement(json).jsonObject
        assertEquals("Request blocked", InnertubeParser.searchRefusalMessage(response))
        var thrown = false
        try {
            InnertubeParser.parseSearchPage(response)
        } catch (expected: InnertubeParser.SearchRefusedException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun `bot check message is a refusal and a real empty answer is not`() {
        val bot = Json.parseToJsonElement(
            """{ "contents": [{ "messageRenderer": { "text": { "runs": [{ "text": "Sign in to confirm you're not a bot" }] } } }] }""",
        ).jsonObject
        assertTrue(InnertubeParser.searchRefusalMessage(bot) != null)
        val empty = Json.parseToJsonElement(
            """{ "contents": [{ "messageRenderer": { "text": { "runs": [{ "text": "No results found" }] } } }] }""",
        ).jsonObject
        assertNull(InnertubeParser.searchRefusalMessage(empty))
    }

    @Test
    fun `search cache key carries locale auth mode and normalized query and entries expire`() {
        val policy = com.music.bitchord.ui.SearchCachePolicy
        assertEquals(
            policy.key("  Arijit   Singh ", SearchFilter.SONGS, "en"),
            policy.key("arijit singh", SearchFilter.SONGS, "en"),
        )
        assertTrue(
            policy.key("arijit singh", SearchFilter.SONGS, "en") !=
                policy.key("arijit singh", SearchFilter.SONGS, "bn"),
        )
        // An anonymous page must not answer an authenticated search, or
        // the reverse: the modes are different cache identities.
        assertTrue(
            policy.key("arijit singh", SearchFilter.SONGS, "en", anonymous = true) !=
                policy.key("arijit singh", SearchFilter.SONGS, "en", anonymous = false),
        )
        assertTrue(policy.isFresh(1_000L, 1_000L + policy.TTL_MS - 1))
        assertFalse(policy.isFresh(1_000L, 1_000L + policy.TTL_MS))
    }
}
