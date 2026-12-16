package com.music.bitchord

import com.music.bitchord.data.artwork.ArtworkCandidate
import com.music.bitchord.data.artwork.ArtworkSource
import com.music.bitchord.data.artwork.OnlineArtworkStore
import com.music.bitchord.data.artwork.albumNeedsOnlineArt
import com.music.bitchord.data.artwork.artworkNeedsUpgrade
import com.music.bitchord.data.artwork.artworkRenditionFallback
import com.music.bitchord.data.artwork.chooseAlbumArt
import com.music.bitchord.data.artwork.chooseArtworkCandidate
import com.music.bitchord.data.artwork.highResArtworkUrl
import com.music.bitchord.data.artwork.httpArtworkLongSideHint
import com.music.bitchord.data.artwork.isCatalogueVideoId
import com.music.bitchord.data.artwork.orderArtworkCandidates
import com.music.bitchord.data.artwork.videoIdArtworkUrl
import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.ReplaySourceResolution
import com.music.bitchord.ui.components.FailedArtworkCache
import com.music.bitchord.ui.components.chooseInitialLocalArtwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared artwork candidate chain: precedence, stale/small/failed
 * classification, video-id eligibility, the album online gate, the
 * online store's upgrade/negative decisions, and the rendition fallback.
 * These are the cases that left Most Played/Replay rows blank or blurry:
 * a deleted download's file, a dead thumbnail, a 128px thumb, and a
 * local_art attempt for a file with no picture all counted as "has art".
 */
class ArtworkCandidatesTest {

    private fun candidate(
        url: String?,
        source: ArtworkSource,
        longSidePx: Int? = null,
        exists: Boolean = true,
        decodable: Boolean? = null,
        failed: Boolean = false,
    ) = ArtworkCandidate(url, source, longSidePx, exists, decodable, failed)

    @Test
    fun `precedence is custom sidecar embedded online matched video search small entry`() {
        val ordered = orderArtworkCandidates(
            listOf(
                candidate("https://example.com/entry=w544-h544.jpg", ArtworkSource.ENTRY_HTTP),
                candidate("file:///data/local_art_thumb/abc.jpg", ArtworkSource.EMBEDDED),
                candidate("https://example.com/search=w544-h544.jpg", ArtworkSource.ONLINE_SEARCH),
                candidate(
                    "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg",
                    ArtworkSource.VIDEO_ID,
                ),
                candidate("https://example.com/matched=w544-h544.jpg", ArtworkSource.MATCHED_COPY),
                candidate("file:///data/online-art/abc.jpg", ArtworkSource.CACHED_ONLINE, 544),
                candidate("file:///data/local_art_full/abc.jpg", ArtworkSource.EMBEDDED, 800),
                candidate("file:///data/download-artwork/abc.jpg", ArtworkSource.SIDECAR, 544),
                candidate("file:///data/custom_covers/abc.jpg", ArtworkSource.CUSTOM, 200),
            ),
        )
        assertEquals(
            listOf(
                ArtworkSource.CUSTOM,
                ArtworkSource.SIDECAR,
                ArtworkSource.EMBEDDED,
                ArtworkSource.CACHED_ONLINE,
                ArtworkSource.MATCHED_COPY,
                ArtworkSource.VIDEO_ID,
                ArtworkSource.ONLINE_SEARCH,
                ArtworkSource.EMBEDDED, // small thumb interim
                ArtworkSource.ENTRY_HTTP,
            ),
            ordered.map { it.source },
        )
    }

    @Test
    fun `stale dead and unverified art is missing so the chain advances`() {
        // Deleted download sidecar + dead entry thumbnail + local_art
        // attempt with no embedded picture: the video thumbnail draws.
        val chosen = chooseArtworkCandidate(
            listOf(
                candidate(
                    "file:///data/download-artwork/gone.jpg",
                    ArtworkSource.SIDECAR, exists = false,
                ),
                candidate(
                    "local_art://content://media/external/audio/media/42",
                    ArtworkSource.EMBEDDED, decodable = false,
                ),
                candidate(
                    "https://example.com/dead=w544-h544.jpg",
                    ArtworkSource.ENTRY_HTTP, failed = true,
                ),
                candidate(videoIdArtworkUrl("abcdefghijk"), ArtworkSource.VIDEO_ID),
            ),
        )
        assertEquals(ArtworkSource.VIDEO_ID, chosen?.source)
        assertTrue(artworkNeedsUpgrade(chosen))

        // Folder-grouped albumart and cache paths never draw.
        assertNull(
            chooseArtworkCandidate(
                listOf(
                    candidate(
                        "content://media/external/audio/albumart/999",
                        ArtworkSource.MATCHED_COPY,
                    ),
                    candidate("file:///data/cache/cover.jpg", ArtworkSource.SIDECAR, 544),
                ),
            ),
        )
    }

    @Test
    fun `small art draws as interim but asks for an upgrade`() {
        val smallSidecar = candidate(
            "file:///data/download-artwork/small.jpg", ArtworkSource.SIDECAR, 128,
        )
        val online = candidate(
            "file:///data/online-art/abc.jpg", ArtworkSource.CACHED_ONLINE, 544,
        )
        // Cached online >=320 beats a small sidecar/embedded.
        assertEquals(
            online,
            chooseArtworkCandidate(listOf(smallSidecar, online)),
        )
        // Alone, the small cover still draws (never blank while fetching)
        // and an upgrade is requested.
        assertEquals(smallSidecar, chooseArtworkCandidate(listOf(smallSidecar)))
        assertTrue(artworkNeedsUpgrade(smallSidecar))
        assertFalse(artworkNeedsUpgrade(online))
        // Custom and good embedded never upgrade.
        assertFalse(
            artworkNeedsUpgrade(
                candidate("file:///data/custom.jpg", ArtworkSource.CUSTOM, 100),
            ),
        )
        assertFalse(
            artworkNeedsUpgrade(
                candidate("file:///data/full.jpg", ArtworkSource.EMBEDDED, 800),
            ),
        )
        assertTrue(artworkNeedsUpgrade(null))
    }

    @Test
    fun `video id artwork only for catalogue ids`() {
        assertTrue(isCatalogueVideoId("abcdefghijk"))
        assertTrue(isCatalogueVideoId("aB3-_xY9zQ0"))
        assertEquals(
            "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg",
            videoIdArtworkUrl("abcdefghijk"),
        )
        for (id in listOf(
            "content://media/external/audio/media/42",
            "/storage/emulated/0/Music/song.mp3",
            "file:///storage/song.mp3",
            "webdav:abcdefghijk",
            "smb:abcdefghijk",
            "local:abcdefghijk",
            "source:abcdefghijk",
            "short",
            "waytoolongvideoid",
            "",
            null,
        )) {
            assertFalse("id=$id", isCatalogueVideoId(id))
            assertNull(videoIdArtworkUrl(id))
        }
    }

    @Test
    fun `http size hints and rendition fallback`() {
        assertEquals(544, httpArtworkLongSideHint("https://example.com/w544-h544.jpg"))
        assertEquals(120, httpArtworkLongSideHint("https://example.com/w120-h120.jpg"))
        assertEquals(480, httpArtworkLongSideHint("https://i.ytimg.com/vi/x/hqdefault.jpg"))
        assertEquals(120, httpArtworkLongSideHint("https://i.ytimg.com/vi/x/default.jpg"))
        assertNull(httpArtworkLongSideHint("https://example.com/cover.jpg"))
        assertNull(httpArtworkLongSideHint("file:///data/cover.jpg"))

        assertEquals(
            "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg",
            artworkRenditionFallback(
                "https://i.ytimg.com/vi/abcdefghijk/maxresdefault.jpg",
            ),
        )
        assertEquals(
            "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg",
            artworkRenditionFallback("https://i.ytimg.com/vi/abcdefghijk/sddefault.jpg"),
        )
        assertNull(
            artworkRenditionFallback("https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"),
        )
        assertNull(artworkRenditionFallback("https://example.com/cover.jpg"))

        // Fetched art: Google at 1080, ytimg capped at hqdefault.
        assertTrue(
            highResArtworkUrl("https://lh3.googleusercontent.com/abc=w120-h120")
                .contains("w1080-h1080"),
        )
        assertTrue(
            highResArtworkUrl("https://i.ytimg.com/vi/abcdefghijk/default.jpg")
                .contains("hqdefault"),
        )
    }

    @Test
    fun `album gate asks online for stale small failed and offline art`() {
        assertTrue(albumNeedsOnlineArt(null))
        assertTrue(albumNeedsOnlineArt(""))
        assertTrue(albumNeedsOnlineArt("content://media/external/audio/albumart/9"))
        assertTrue(albumNeedsOnlineArt("local_art://content://media/1"))
        assertTrue(
            albumNeedsOnlineArt("file:///data/gone.jpg", rowArtExists = false),
        )
        assertTrue(
            albumNeedsOnlineArt("file:///data/local_art_thumb/abc.jpg"),
        )
        assertTrue(
            albumNeedsOnlineArt("file:///data/small.jpg", rowArtLongSidePx = 128),
        )
        assertTrue(
            albumNeedsOnlineArt(
                "https://example.com/w544-h544.jpg", isOffline = true,
            ),
        )
        assertTrue(
            albumNeedsOnlineArt(
                "https://example.com/w544-h544.jpg", rowArtFailed = true,
            ),
        )
        // Good art does not ask.
        assertFalse(
            albumNeedsOnlineArt("file:///data/download-artwork/abc.jpg", rowArtLongSidePx = 544),
        )
        assertFalse(albumNeedsOnlineArt("https://example.com/w544-h544.jpg"))
    }

    @Test
    fun `fetched online art replaces stale album art but not a good sleeve`() {
        val online = "file:///data/online-art/album.jpg"
        assertEquals(
            online,
            chooseAlbumArt("file:///data/gone.jpg", online, rowArtExists = false),
        )
        assertEquals(
            online,
            chooseAlbumArt("file:///data/small.jpg", online, rowArtLongSidePx = 128),
        )
        assertEquals(
            "file:///data/download-artwork/album.jpg",
            chooseAlbumArt(
                "file:///data/download-artwork/album.jpg", online, rowArtLongSidePx = 544,
            ),
        )
        assertEquals(online, chooseAlbumArt(null, online))
        assertNull(chooseAlbumArt(null, null))
    }

    @Test
    fun `online store accepts only good fetched art and upgrades small cache`() {
        assertTrue(OnlineArtworkStore.isAcceptableFetchedArt(544, 544))
        assertTrue(OnlineArtworkStore.isAcceptableFetchedArt(480, 360))
        // The ytimg missing-thumbnail placeholder and tiny renditions.
        assertFalse(OnlineArtworkStore.isAcceptableFetchedArt(120, 90))
        assertFalse(OnlineArtworkStore.isAcceptableFetchedArt(128, 128))
        assertFalse(OnlineArtworkStore.isAcceptableFetchedArt(0, 0))

        assertTrue(OnlineArtworkStore.cachedArtNeedsUpgrade(128))
        assertTrue(OnlineArtworkStore.cachedArtNeedsUpgrade(null))
        assertFalse(OnlineArtworkStore.cachedArtNeedsUpgrade(544))

        // Replacement only with something larger and good.
        assertTrue(OnlineArtworkStore.shouldReplaceCachedArt(128, 544))
        assertTrue(OnlineArtworkStore.shouldReplaceCachedArt(null, 544))
        assertFalse(OnlineArtworkStore.shouldReplaceCachedArt(544, 480))
        assertFalse(OnlineArtworkStore.shouldReplaceCachedArt(128, 200))
    }

    @Test
    fun `negative stamp only for confident misses while online`() {
        assertTrue(
            OnlineArtworkStore.shouldStampNegative(
                OnlineArtworkStore.FetchOutcome.CONFIDENT_MISS, isOffline = false,
            ),
        )
        assertFalse(
            OnlineArtworkStore.shouldStampNegative(
                OnlineArtworkStore.FetchOutcome.CONFIDENT_MISS, isOffline = true,
            ),
        )
        assertFalse(
            OnlineArtworkStore.shouldStampNegative(
                OnlineArtworkStore.FetchOutcome.TRANSIENT, isOffline = false,
            ),
        )
        assertFalse(
            OnlineArtworkStore.shouldStampNegative(
                OnlineArtworkStore.FetchOutcome.FOUND, isOffline = false,
            ),
        )
        // Shorter than the old week.
        assertTrue(OnlineArtworkStore.NEGATIVE_TTL_MS < 7L * 24 * 60 * 60 * 1000)
        // Video-id key exists only for catalogue ids.
        assertTrue(OnlineArtworkStore.videoKey("abcdefghijk") != null)
        assertNull(OnlineArtworkStore.videoKey("content://media/42"))
    }

    @Test
    fun `failed artwork cache expires and clears`() {
        val url = "https://example.com/dead.jpg"
        FailedArtworkCache.clear()
        FailedArtworkCache.markFailed(url, nowMs = 1_000L)
        assertTrue(FailedArtworkCache.isFailed(url, nowMs = 2_000L))
        assertFalse(
            FailedArtworkCache.isFailed(url, nowMs = 1_000L + FailedArtworkCache.TTL_MS + 1),
        )
        FailedArtworkCache.markFailed(url, nowMs = 5_000L)
        FailedArtworkCache.clear()
        assertFalse(FailedArtworkCache.isFailed(url, nowMs = 6_000L))
        // Local art is never marked failed.
        FailedArtworkCache.markFailed("file:///data/cover.jpg", nowMs = 1_000L)
        assertFalse(FailedArtworkCache.isFailed("file:///data/cover.jpg", nowMs = 2_000L))
    }

    @Test
    fun `initial local artwork prefers online over small cached extraction`() {
        val online = "file:///data/files/online-art/abc.jpg"
        assertEquals(
            online,
            chooseInitialLocalArtwork(
                null, null,
                "file:///data/files/local_art_thumb/abc.jpg",
                "content://media/1",
                onlineArt = online,
            ),
        )
        assertEquals(
            online,
            chooseInitialLocalArtwork(
                null, null, "file:///data/files/local_art_full/abc.jpg",
                "content://media/1",
                onlineArt = online,
                cachedLocalLongSidePx = 128,
            ),
        )
        // Full-size cached extraction and custom still win over online.
        assertEquals(
            "file:///data/files/local_art_full/abc.jpg",
            chooseInitialLocalArtwork(
                null, null, "file:///data/files/local_art_full/abc.jpg",
                "content://media/1",
                onlineArt = online,
                cachedLocalLongSidePx = 800,
            ),
        )
        assertEquals(
            "file:///custom.jpg",
            chooseInitialLocalArtwork(
                "file:///custom.jpg", null,
                "file:///data/files/local_art_thumb/abc.jpg",
                "content://media/1",
                onlineArt = online,
            ),
        )
    }

    @Test
    fun `cross resolved thumbnail carries sidecar online or video art`() {
        val entry = Song(
            videoId = "abcdefghijk", title = "Patola", artist = "Artist",
            thumbnailUrl = "local_art://content://media/42",
        )
        val streamed = entry.copy(thumbnailUrl = null)
        // No sidecar/online: the catalogue video thumbnail, not the
        // local_art attempt the history entry stored.
        assertEquals(
            "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg",
            ReplaySourceResolution.crossResolvedThumbnail(entry, streamed),
        )
        assertEquals(
            "file:///data/download-artwork/abcdefghijk.jpg",
            ReplaySourceResolution.crossResolvedThumbnail(
                entry, streamed,
                sidecar = "file:///data/download-artwork/abcdefghijk.jpg",
            ),
        )
        assertEquals(
            "file:///data/online-art/abc.jpg",
            ReplaySourceResolution.crossResolvedThumbnail(
                entry, streamed,
                cachedOnline = "file:///data/online-art/abc.jpg",
            ),
        )
        // Offline, http candidates do not draw; the online-art file does.
        assertEquals(
            "file:///data/online-art/abc.jpg",
            ReplaySourceResolution.crossResolvedThumbnail(
                entry, streamed,
                cachedOnline = "file:///data/online-art/abc.jpg",
                isOffline = true,
            ),
        )
        assertNull(
            ReplaySourceResolution.crossResolvedThumbnail(
                entry, streamed, isOffline = true,
            ),
        )
    }
}
