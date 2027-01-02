package com.music.bitchord

import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.ui.components.pickerCandidatesToCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Picker-cache stranding (P0-1) and silent admission exclusion
 * (P0-6): incremental cache evidence, mirrors/download-only
 * admission, exact exclusion reasons, failed-URL eviction.
 */
class PickerCacheAdmissionTest {

    private fun option(
        id: String,
        codec: String,
        url: String,
        isLossless: Boolean = false,
        isDolbyAtmos: Boolean = false,
        bitDepth: Int? = null,
        sizeBytes: Long? = null,
        isEstimatedSize: Boolean = false,
        sourceConfigId: String? = null,
    ) = DownloadFormatOption(
        id = id,
        label = id,
        codec = codec,
        bitrateKbps = 1008,
        sampleRateHz = 44_100,
        bitDepth = bitDepth,
        sizeBytes = sizeBytes,
        isEstimatedSize = isEstimatedSize,
        formattedSize = "30 MB",
        streamUrl = url,
        fileExtension = codec,
        isLossless = isLossless,
        isDolbyAtmos = isDolbyAtmos,
        sourceName = "Deezer",
        sourceConfigId = sourceConfigId,
    )

    @Test
    fun `sheet rows cache lossless and atmos only`() {
        val candidates = pickerCandidatesToCache(
            listOf(
                option(
                    "flac", "flac", "https://x/deezer.flac",
                    isLossless = true, bitDepth = 16,
                    sizeBytes = 30_000_000L, isEstimatedSize = true,
                    sourceConfigId = "deezer-addon",
                ),
                option("aac", "aac", "https://x/song.m4a"),
                option(
                    "atmos", "eac3-joc", "https://x/atmos.m4a",
                    isDolbyAtmos = true, sizeBytes = 12_000_000L,
                ),
                option(
                    "local", "flac", "file:///sdcard/song.flac",
                    isLossless = true, bitDepth = 16,
                ),
            ),
        )
        // AAC and the local file never become playback candidates.
        assertEquals(
            listOf("https://x/deezer.flac", "https://x/atmos.m4a"),
            candidates.map { it.url },
        )
        val flac = candidates[0]
        assertEquals("deezer-addon", flac.sourceConfigId)
        assertEquals(16, flac.format.bitDepth)
        // Estimated size is not carried as an exact size.
        assertNull(flac.format.sizeBytes)
        assertTrue(candidates[1].format.isDolbyAtmos)
        assertEquals(12_000_000L, candidates[1].format.sizeBytes)
    }

    @Test
    fun `checkValidLossless addon excluded only without lossless output`() {
        val deezer = SourceConfig(
            id = "deezer-addon",
            kind = SourceKind.ADDON,
            label = "Deezer",
            baseUrl = "https://example.invalid/deezer",
            enabled = true,
            checkValidLossless = true,
        )
        val reason = SourceRegistry.playbackExclusionReason(
            deezer, losslessOutputCapable = false,
        )
        assertTrue(reason!!.contains("checkValidLossless"))
        assertTrue(reason.contains("lossless output"))
        // Admission parity: an open lossless gate admits the
        // addon on speaker/SBC too — picker FLAC must audition.
        assertNull(
            SourceRegistry.playbackExclusionReason(
                deezer, losslessOutputCapable = false,
                losslessGateOpen = true,
            ),
        )
        assertTrue(
            SourceRegistry.playbackAdmitted(
                deezer, losslessOutputCapable = false,
                losslessGateOpen = true,
            ),
        )
        assertFalse(
            SourceRegistry.playbackAdmitted(
                deezer, losslessOutputCapable = false,
                losslessGateOpen = false,
            ),
        )
        // A capable output admits it: no exclusion, active() asks it.
        assertNull(
            SourceRegistry.playbackExclusionReason(
                deezer, losslessOutputCapable = true,
            ),
        )
        // Switched off is not an exclusion diagnostic: the picker
        // excludes it too.
        assertNull(
            SourceRegistry.playbackExclusionReason(
                deezer.copy(enabled = false),
                losslessOutputCapable = false,
            ),
        )
        // An ordinary addon is never excluded by this gate.
        assertNull(
            SourceRegistry.playbackExclusionReason(
                deezer.copy(checkValidLossless = false),
                losslessOutputCapable = false,
            ),
        )
    }

    @Test
    fun `download hook only extension admitted to playback`() {
        // No audio hook: audioEnabled defaulted off at install,
        // download toggle on. Admitted, no exclusion reason.
        assertTrue(
            SourceResolver.extensionAdmittedForPlayback(
                enabled = true, audioEnabled = false,
                downloadEnabled = true,
                hasAudioSource = false, hasDownloadSource = true,
            ),
        )
        assertNull(
            SourceResolver.extensionExclusionReason(
                enabled = true, audioEnabled = false,
                downloadEnabled = true,
                hasAudioSource = false, hasDownloadSource = true,
            ),
        )
        // Both hooks with the streaming toggle off was a choice:
        // excluded, with the exact reason.
        assertFalse(
            SourceResolver.extensionAdmittedForPlayback(
                enabled = true, audioEnabled = false,
                downloadEnabled = true,
                hasAudioSource = true, hasDownloadSource = true,
            ),
        )
        val reason = SourceResolver.extensionExclusionReason(
            enabled = true, audioEnabled = false,
            downloadEnabled = true,
            hasAudioSource = true, hasDownloadSource = true,
        )
        assertTrue(reason!!.contains("download-enabled only"))
        // Streaming toggle on admits either hook shape.
        assertTrue(
            SourceResolver.extensionAdmittedForPlayback(
                enabled = true, audioEnabled = true,
                downloadEnabled = false,
                hasAudioSource = false, hasDownloadSource = true,
            ),
        )
        // Master switch off admits nothing and needs no reason.
        assertFalse(
            SourceResolver.extensionAdmittedForPlayback(
                enabled = false, audioEnabled = true,
                downloadEnabled = true,
                hasAudioSource = true, hasDownloadSource = true,
            ),
        )
        assertNull(
            SourceResolver.extensionExclusionReason(
                enabled = false, audioEnabled = false,
                downloadEnabled = true,
                hasAudioSource = true, hasDownloadSource = true,
            ),
        )
    }

    @Test
    fun `cached mirrors candidate admitted by reader`() {
        val playback = SourceResolver.CachedSourceFacts(
            forDownload = false, mirrorsAllowed = true,
        )
        assertTrue(
            SourceResolver.cachedSourceAllowed(
                SourceResolver.MIRRORS_CONFIG_ID, playback,
            ),
        )
        assertFalse(
            SourceResolver.cachedSourceAllowed(
                SourceResolver.MIRRORS_CONFIG_ID,
                playback.copy(mirrorsAllowed = false),
            ),
        )
    }

    @Test
    fun `cached deezer candidate waits for lossless output`() {
        // Facts while no lossless output is connected: playback
        // gate closed, download gate open.
        val awaiting = SourceResolver.CachedSourceFacts(
            forDownload = false,
            configEnabledForPlayback = false,
            configEnabledForDownload = true,
        )
        assertFalse(
            SourceResolver.cachedSourceAllowed("deezer-addon", awaiting),
        )
        assertTrue(
            SourceResolver.cachedSourceAllowed(
                "deezer-addon", awaiting.copy(forDownload = true),
            ),
        )
        // Capable output connected: playback reuse admitted.
        assertTrue(
            SourceResolver.cachedSourceAllowed(
                "deezer-addon",
                awaiting.copy(configEnabledForPlayback = true),
            ),
        )
        // Unknown config id is never admitted.
        assertFalse(
            SourceResolver.cachedSourceAllowed(
                "gone-addon",
                SourceResolver.CachedSourceFacts(forDownload = false),
            ),
        )
    }

    @Test
    fun `failed candidate evicted tombstoned and not recached`() {
        val title = "Eviction Test Track 20270102"
        val artist = "Eviction Artist"
        val dead = SourceStream(
            url = "https://x/dead.flac",
            format = StreamFormat(codec = "flac", bitDepth = 16),
            sourceConfigId = SourceResolver.MIRRORS_CONFIG_ID,
            sourceName = "Lossless mirrors",
        )
        SourceResolver.rememberUMtifyStreams(title, artist, listOf(dead))
        assertTrue(
            SourceResolver.evictCachedCandidate(title, artist, dead.url),
        )
        assertTrue(
            SourceResolver.isFailedCandidate(title, artist, dead.url),
        )
        // The picker re-listing the same row cannot resurrect it:
        // remember refuses the tombstoned URL, so a second eviction
        // finds nothing cached.
        SourceResolver.rememberUMtifyStreams(title, artist, listOf(dead))
        assertFalse(
            SourceResolver.evictCachedCandidate(title, artist, dead.url),
        )
        // A fresh search's different URL caches and evicts normally.
        val fresh = dead.copy(url = "https://x/fresh.flac")
        assertFalse(
            SourceResolver.isFailedCandidate(title, artist, fresh.url),
        )
        SourceResolver.rememberUMtifyStreams(title, artist, listOf(fresh))
        assertTrue(
            SourceResolver.evictCachedCandidate(title, artist, fresh.url),
        )
    }

    @Test
    fun `rewriting identical urls does not extend cache life`() {
        // Manifest hit / progress re-emission: same set, old stamp.
        assertEquals(
            1_000L,
            SourceResolver.mergedCacheTimestampMs(
                previousUrls = setOf("https://x/a.flac"),
                mergedUrls = setOf("https://x/a.flac"),
                previousAtMs = 1_000L,
                nowMs = 9_000L,
            ),
        )
        // A genuinely new URL earns the new stamp.
        assertEquals(
            9_000L,
            SourceResolver.mergedCacheTimestampMs(
                previousUrls = setOf("https://x/a.flac"),
                mergedUrls = setOf("https://x/a.flac", "https://x/b.flac"),
                previousAtMs = 1_000L,
                nowMs = 9_000L,
            ),
        )
        // No previous entry: now.
        assertEquals(
            9_000L,
            SourceResolver.mergedCacheTimestampMs(
                previousUrls = emptySet(),
                mergedUrls = setOf("https://x/a.flac"),
                previousAtMs = null,
                nowMs = 9_000L,
            ),
        )
    }
}
