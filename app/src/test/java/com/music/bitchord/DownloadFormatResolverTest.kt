package com.music.bitchord

import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.download.FormatManifestCache
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.download.FormatSizeEstimator
import com.music.bitchord.data.sources.SourceLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic coverage for the download-sheet speedups: the format-manifest
 * cache (TTL/keying, never caching failures) and the emit-first size
 * estimator (`clen` parsing, duration × bitrate estimates, and which
 * options still need an asynchronous probe after emission).
 */
class DownloadFormatResolverTest {

    private fun option(id: String) = DownloadFormatOption(
        id = id,
        label = id,
        codec = "flac",
        bitrateKbps = 1411,
        sampleRateHz = 44100,
        bitDepth = 16,
        sizeBytes = 30_000_000,
        isEstimatedSize = true,
        formattedSize = "~28.6 MB",
        streamUrl = "https://example.invalid/$id.flac",
        fileExtension = "flac",
        isLossless = true,
    )

    // ---- Manifest cache -------------------------------------------------

    @Test
    fun `cached manifest is returned within TTL and expires after it`() {
        var now = 1_000_000L
        val cache = FormatManifestCache(clock = { now })
        val formats = listOf(option("a"))
        cache.put("k", formats)

        now += FormatManifestCache.TTL_MS - 1
        assertEquals(formats, cache.get("k"))

        now += 1
        assertNull(cache.get("k"))
        // Expired entries are evicted, not just hidden.
        assertEquals(0, cache.size())
    }

    @Test
    fun `empty or failed resolutions are never cached`() {
        val cache = FormatManifestCache(clock = { 0L })
        cache.put("k", emptyList())
        assertNull(cache.get("k"))
        assertEquals(0, cache.size())
    }

    @Test
    fun `invalidate and clear drop entries`() {
        val cache = FormatManifestCache(clock = { 0L })
        cache.put("a", listOf(option("a")))
        cache.put("b", listOf(option("b")))
        cache.invalidate("a")
        assertNull(cache.get("a"))
        assertEquals(1, cache.size())
        cache.clear()
        assertNull(cache.get("b"))
        assertEquals(0, cache.size())
    }

    @Test
    fun `cache evicts least recently used beyond capacity`() {
        val cache = FormatManifestCache(maxEntries = 2, clock = { 0L })
        cache.put("a", listOf(option("a")))
        cache.put("b", listOf(option("b")))
        cache.get("a") // touch: b is now least recently used
        cache.put("c", listOf(option("c")))
        assertNull(cache.get("b"))
        assertEquals(2, cache.size())
    }

    @Test
    fun `cache key normalizes title and artist but separates atmos and providers`() {
        val base = FormatManifestCache.key(
            videoId = "vid1",
            title = "Elo Elo (Official Video)",
            artist = "  Some   Artist ",
            allowAtmos = true,
            providerFingerprint = "addon:1",
        )
        val sameTrack = FormatManifestCache.key(
            videoId = "vid1",
            title = "elo elo official video",
            artist = "some artist",
            allowAtmos = true,
            providerFingerprint = "addon:1",
        )
        assertEquals(base, sameTrack)

        val noAtmos = FormatManifestCache.key(
            "vid1", "Elo Elo (Official Video)", "Some Artist",
            allowAtmos = false, providerFingerprint = "addon:1",
        )
        assertTrue(base != noAtmos)

        val otherProviders = FormatManifestCache.key(
            "vid1", "Elo Elo (Official Video)", "Some Artist",
            allowAtmos = true, providerFingerprint = "addon:2",
        )
        assertTrue(base != otherProviders)

        val otherTrack = FormatManifestCache.key(
            "vid2", "Elo Elo (Official Video)", "Some Artist",
            allowAtmos = true, providerFingerprint = "addon:1",
        )
        assertTrue(base != otherTrack)
    }

    @Test
    fun `normalize keeps non-Latin scripts`() {
        assertEquals("এলো এলো", FormatManifestCache.normalize("এলো, এলো!"))
    }

    // ---- clen parsing ---------------------------------------------------

    @Test
    fun `parseClen reads exact googlevideo content length`() {
        assertEquals(
            4_123_456L,
            FormatSizeEstimator.parseClen(
                "https://rr1---sn.googlevideo.com/videoplayback?expire=1&clen=4123456&mime=audio%2Fwebm",
            ),
        )
        assertEquals(
            99L,
            FormatSizeEstimator.parseClen("https://example.invalid/a?clen=99"),
        )
    }

    @Test
    fun `parseClen rejects missing invalid and lookalike params`() {
        assertNull(FormatSizeEstimator.parseClen("https://example.invalid/a.flac"))
        assertNull(FormatSizeEstimator.parseClen("https://example.invalid/a?x=1"))
        assertNull(FormatSizeEstimator.parseClen("https://example.invalid/a?clen=abc"))
        assertNull(FormatSizeEstimator.parseClen("https://example.invalid/a?clen=0"))
        assertNull(FormatSizeEstimator.parseClen("https://example.invalid/a?clen=-5"))
        assertNull(FormatSizeEstimator.parseClen("https://example.invalid/a?xclen=123"))
        assertNull(FormatSizeEstimator.parseClen("https://example.invalid/a?clenx=123"))
    }

    // ---- Emit-first sizes ----------------------------------------------

    @Test
    fun `initial size prefers clen as exact over estimate`() {
        val size = FormatSizeEstimator.initialSize(
            isLossless = false,
            bitDepth = 16,
            declaredKbps = 160,
            durationSec = 210,
            streamUrl = "https://rr.googlevideo.com/videoplayback?clen=4200000",
        )
        assertEquals(4_200_000L, size.bytes)
        assertFalse(size.isEstimated)
        assertEquals(160, size.kbps)
    }

    @Test
    fun `initial size estimates from duration and bitrate without clen`() {
        val lossy = FormatSizeEstimator.initialSize(
            isLossless = false, bitDepth = 16, declaredKbps = 320,
            durationSec = 200, streamUrl = "https://example.invalid/a.m4a",
        )
        assertEquals(320_000L / 8 * 200, lossy.bytes)
        assertTrue(lossy.isEstimated)

        // Lossless with no declared kbps uses the canonical CD rate,
        // hi-res the 24-bit rate — same estimates as before the speedup.
        val flac = FormatSizeEstimator.initialSize(
            isLossless = true, bitDepth = 16, declaredKbps = 0,
            durationSec = 200, streamUrl = "https://example.invalid/a.flac",
        )
        assertEquals(1411, flac.kbps)
        assertEquals(1411_000L / 8 * 200, flac.bytes)
        assertTrue(flac.isEstimated)

        val hiRes = FormatSizeEstimator.initialSize(
            isLossless = true, bitDepth = 24, declaredKbps = 0,
            durationSec = 200, streamUrl = "https://example.invalid/a.flac",
        )
        assertEquals(2304, hiRes.kbps)
    }

    @Test
    fun `estimated bytes floors bitrate and duration`() {
        assertEquals(64_000L / 8 * 30, FormatSizeEstimator.estimatedBytes(0, 5))
    }

    // ---- Probe decision -------------------------------------------------

    @Test
    fun `only lossless or unknown-bitrate remote options are probed after emit`() {
        // Lossless, size unknown: probe (real kbps + mislabel guard).
        assertTrue(
            FormatSizeEstimator.needsProbe(
                isLossless = true, declaredKbps = 1411,
                streamUrl = "https://example.invalid/a.flac",
            ),
        )
        // Lossy with known kbps: never probed, emit is final.
        assertFalse(
            FormatSizeEstimator.needsProbe(
                isLossless = false, declaredKbps = 160,
                streamUrl = "https://rr.googlevideo.com/videoplayback?id=1",
            ),
        )
        assertFalse(
            FormatSizeEstimator.needsProbe(
                isLossless = false, declaredKbps = 320,
                streamUrl = "https://example.invalid/a.m4a",
            ),
        )
        // clen already gives the exact size: nothing to probe.
        assertFalse(
            FormatSizeEstimator.needsProbe(
                isLossless = true, declaredKbps = 1411,
                streamUrl = "https://example.invalid/a.flac?clen=30000000",
            ),
        )
        // Local files and inline manifests cannot be HEAD-probed.
        assertFalse(
            FormatSizeEstimator.needsProbe(true, 1411, "file:///storage/a.flac"),
        )
        assertFalse(
            FormatSizeEstimator.needsProbe(true, 1411, "/storage/a.flac"),
        )
        assertFalse(
            FormatSizeEstimator.needsProbe(
                true, 1411, "data:application/dash+xml;base64,AAAA",
            ),
        )
        // Unknown-bitrate remote option still gets sized by probe.
        assertTrue(
            FormatSizeEstimator.needsProbe(
                isLossless = false, declaredKbps = 0,
                streamUrl = "https://example.invalid/a.m4a",
            ),
        )
    }

    // ---- Mislabel guard -------------------------------------------------

    @Test
    fun `mislabeled lossless under 450 kbps is dropped, real flac kept`() {
        // ~160 kbps Opus-sized file masquerading as FLAC over 210 s.
        assertTrue(
            FormatSizeEstimator.isMislabeledLossless(
                isLossless = true, probedBytes = 4_200_000, durationSec = 210,
            ),
        )
        // Genuine 16-bit FLAC size.
        assertFalse(
            FormatSizeEstimator.isMislabeledLossless(
                isLossless = true, probedBytes = 37_000_000, durationSec = 210,
            ),
        )
        // No probe result / not lossless: guard does not fire.
        assertFalse(
            FormatSizeEstimator.isMislabeledLossless(true, null, 210),
        )
        assertFalse(
            FormatSizeEstimator.isMislabeledLossless(false, 4_200_000, 210),
        )
        // Codec-aware: a stated lossless codec is never dropped for
        // size alone — a quiet/sparse genuine FLAC compresses under
        // 450 kbps. The guard only fires when no lossless codec was
        // stated (label-only claim, or a stated lossy codec).
        assertFalse(
            FormatSizeEstimator.isMislabeledLossless(
                isLossless = true, probedBytes = 4_200_000, durationSec = 210,
                codec = "flac",
            ),
        )
        assertFalse(
            FormatSizeEstimator.isMislabeledLossless(
                isLossless = true, probedBytes = 4_200_000, durationSec = 210,
                codec = "audio/alac",
            ),
        )
        assertTrue(
            FormatSizeEstimator.isMislabeledLossless(
                isLossless = true, probedBytes = 4_200_000, durationSec = 210,
                codec = "aac",
            ),
        )
    }

    @Test
    fun `kbps from probed bytes`() {
        assertEquals(1411, FormatSizeEstimator.kbpsFromBytes(1411_000L / 8 * 200, 200))
        assertEquals(0, FormatSizeEstimator.kbpsFromBytes(1_000_000, 0))
    }

    @Test
    fun `format size marks estimates with tilde`() {
        assertEquals("~28.6 MB", FormatSizeEstimator.formatSize(30_000_000, true))
        assertEquals("28.6 MB", FormatSizeEstimator.formatSize(30_000_000, false))
    }
    // ---- Duplicate AAC row (Hips Don't Lie) ---------------------------

    private fun aacOption(
        id: String,
        source: String,
        codec: String = "aac",
        kbps: Int = 320,
        sizeBytes: Long = 8_000_000L,
        url: String = "https://example.invalid/$id.m4a",
        sourceConfigId: String? = null,
    ) = DownloadFormatOption(
        id = id,
        label = id,
        codec = codec,
        bitrateKbps = kbps,
        sampleRateHz = 44_100,
        bitDepth = 16,
        sizeBytes = sizeBytes,
        formattedSize = "8.0 MB",
        streamUrl = url,
        fileExtension = "m4a",
        isLossless = false,
        sourceName = source,
        sourceConfigId = sourceConfigId,
    )

    @Test
    fun `duplicate 320 kbps aac rows collapse to the plain provider row`() {
        // Hips Don't Lie: JioSaavn's own M4A/AAC 320 kbps row
        // beside a hook row labelled "Lossless FLAC \u00b7 JioSaavn"
        // pointing at the same ~8.0 MB AAC stream.
        val jioSaavn = aacOption("jiosaavn", "JioSaavn")
        val hookRow = aacOption(
            "hook", "Lossless FLAC \u00b7 JioSaavn",
            codec = "m4a", sourceConfigId = "ext:lossless",
        )
        for (rows in listOf(listOf(jioSaavn, hookRow), listOf(hookRow, jioSaavn))) {
            val deduped = DownloadFormatResolver.dedupeDownloadOptions(rows)
            assertEquals(1, deduped.size)
            assertEquals("JioSaavn", deduped[0].sourceName)
            assertEquals(320, deduped[0].bitrateKbps)
            assertEquals(8_000_000L, deduped[0].sizeBytes)
        }
        // Truncated hook label, same stream.
        val truncated = aacOption("trunc", "Lossless FLAC \u00b7 JioSa\u2026")
        assertEquals(
            1,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(jioSaavn, truncated),
            ).size,
        )
    }

    @Test
    fun `distinct provider aac rows at the same size stay separate`() {
        val jioSaavn = aacOption("jiosaavn", "JioSaavn")
        val other = aacOption("other", "Lossless FLAC \u00b7 NetEase")
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(jioSaavn, other),
            ).size,
        )
        // Same provider, genuinely different size: two renditions.
        val bigger = aacOption(
            "bigger", "Lossless FLAC \u00b7 JioSaavn", sizeBytes = 12_000_000L,
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(jioSaavn, bigger),
            ).size,
        )
    }

    // ---- Lossy source label (Ganaraya M4A/AAC row) --------------------

    @Test
    fun `lossy rows never display lossless format words as source`() {
        // Ganaraya: M4A/AAC 338 kbps from the "Lossless FLAC"
        // extension, upstream JioSaavn.
        assertEquals(
            "JioSaavn",
            SourceLabels.displaySourceName(
                "Lossless FLAC · JioSaavn", isLossless = false,
            ),
        )
        assertEquals(
            "Qobuz",
            SourceLabels.displaySourceName(
                "Lossless FLAC (Qobuz)", isLossless = false,
            ),
        )
        // No distinct upstream: clean fallback, never the words.
        assertEquals(
            "Extension",
            SourceLabels.displaySourceName(
                "Lossless FLAC", isLossless = false, fallback = "Extension",
            ),
        )
        assertEquals(
            "Unknown",
            SourceLabels.displaySourceName(
                "Hi-Res FLAC", isLossless = false, fallback = "Unknown",
            ),
        )
        assertEquals(
            "Extension",
            SourceLabels.displaySourceName(
                "Lossless FLA…", isLossless = false, fallback = "Extension",
            ),
        )
        // Honest provider names on lossy rows are untouched.
        assertEquals(
            "JioSaavn",
            SourceLabels.displaySourceName("JioSaavn", isLossless = false),
        )
        assertEquals(
            "Deezer",
            SourceLabels.displaySourceName("Deezer", isLossless = false),
        )
    }

    @Test
    fun `genuine lossless rows keep their source name verbatim`() {
        assertEquals(
            "Lossless FLAC · NetEase",
            SourceLabels.displaySourceName(
                "Lossless FLAC · NetEase", isLossless = true,
            ),
        )
        assertEquals(
            "Qobuz",
            SourceLabels.displaySourceName("Qobuz", isLossless = true),
        )
        // Unknown codec is not stripped on suspicion.
        assertEquals(
            "Lossless FLAC",
            SourceLabels.displaySourceName("Lossless FLAC", isLossless = null),
        )
    }

    // ---- Same-source twin 24-bit rows (Ganaraya 96 vs 48 kHz) ---------

    private fun flac24Option(
        id: String,
        source: String,
        sampleRateHz: Int?,
        kbps: Int = 2753,
        sizeBytes: Long = 44_000_000L,
        sourceConfigId: String? = "ext:lossless",
        isEstimatedSize: Boolean = false,
        formattedSize: String = "44.0 MB",
    ) = DownloadFormatOption(
        id = id,
        label = listOfNotNull(
            "FLAC",
            "24-bit",
            sampleRateHz?.let { "${it / 1000} kHz" },
            "$kbps kbps",
        ).joinToString(" • ") + " ($source)",
        codec = "flac",
        bitrateKbps = kbps,
        sampleRateHz = sampleRateHz,
        bitDepth = 24,
        sizeBytes = sizeBytes,
        isEstimatedSize = isEstimatedSize,
        formattedSize = formattedSize,
        streamUrl = "https://example.invalid/$id.flac",
        fileExtension = "flac",
        isLossless = true,
        sourceName = source,
        sourceConfigId = sourceConfigId,
    )

    @Test
    fun `same source 96 and 48 khz twins collapse keeping 96 khz`() {
        // Ganaraya: Lossless FLAC · NetEase listed the identical
        // 44.0 MB / 2753 kbps 24-bit file at 96 kHz and 48 kHz.
        val real = flac24Option("real", "Lossless FLAC · NetEase", 96_000)
        val defaulted = flac24Option("defaulted", "Lossless FLAC · NetEase", 48_000)
        for (rows in listOf(listOf(real, defaulted), listOf(defaulted, real))) {
            val deduped = DownloadFormatResolver.dedupeDownloadOptions(rows)
            assertEquals(1, deduped.size)
            assertEquals(96_000, deduped[0].sampleRateHz)
            assertEquals(2753, deduped[0].bitrateKbps)
            assertEquals(44_000_000L, deduped[0].sizeBytes)
            assertTrue(deduped[0].label.contains("96 kHz"))
        }
    }

    @Test
    fun `distinct providers and distinct renditions are not twins`() {
        val netEase = flac24Option("netease", "Lossless FLAC · NetEase", 96_000)
        // Qobuz's own 48 kHz row is a different source, kept.
        val qobuz = flac24Option(
            "qobuz", "Qobuz", 48_000, sourceConfigId = "qobuz-config",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(netEase, qobuz),
            ).size,
        )
        // Same source, genuinely smaller 48 kHz rendition: kept.
        val smaller = flac24Option(
            "smaller", "Lossless FLAC · NetEase", 48_000,
            kbps = 1400, sizeBytes = 22_000_000L,
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(netEase, smaller),
            ).size,
        )
    }

    @Test
    fun `cross extension qobuz twins collapse on measured proof`() {
        // Gach Laage / Kesari (Licence): Lossless FLAC's Qobuz lane and
        // the Qobuz extension listed the identical 64.4 MB / 2967 kbps
        // 24-bit 96 kHz file, plus a generic-labelled twin.
        val viaLossless = flac24Option(
            "via", "Lossless FLAC \u00b7 Qobuz", 96_000,
            kbps = 2967, sizeBytes = 64_400_000L,
            sourceConfigId = "ext:lossless-flac", formattedSize = "64.4 MB",
        )
        val qobuz = flac24Option(
            "qobuz", "Qobuz", 96_000,
            kbps = 2967, sizeBytes = 64_400_000L,
            sourceConfigId = "ext:qobuz", formattedSize = "64.4 MB",
        )
        val generic = flac24Option(
            "generic", "FLAC \u00b7 24-bit \u00b7 96 kHz", 96_000,
            kbps = 2967, sizeBytes = 64_400_000L,
            sourceConfigId = null, formattedSize = "64.4 MB",
        )
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(viaLossless, qobuz, generic),
        )
        assertEquals(1, deduped.size)
        assertEquals("Qobuz", deduped[0].sourceName)
    }

    @Test
    fun `cross extension estimated twins collapse only on same provider`() {
        val estimatedA = flac24Option(
            "a", "Lossless FLAC \u00b7 Qobuz", 96_000,
            kbps = 2967, sizeBytes = 64_400_000L,
            sourceConfigId = "ext:lossless-flac", isEstimatedSize = true,
        )
        val estimatedB = flac24Option(
            "b", "Qobuz", 96_000,
            kbps = 2967, sizeBytes = 64_400_000L,
            sourceConfigId = "ext:qobuz", isEstimatedSize = true,
        )
        // Same upstream provider identity at identical
        // depth/rate/size: one catalogue file listed by two
        // extensions, estimated on both sides (Ji Ji Re Ji
        // ~95.0 MB both rows, 2027-01-01).
        val estimated = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(estimatedA, estimatedB),
        )
        assertEquals(1, estimated.size)
        assertEquals("Qobuz", estimated[0].sourceName)
        // kbps unstated on both sides (the device rows) too.
        val unstatedA = estimatedA.copy(bitrateKbps = null)
        val unstatedB = estimatedB.copy(bitrateKbps = null)
        assertEquals(
            1,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(unstatedA, unstatedB),
            ).size,
        )
        // A generic label with only estimates still proves
        // nothing about the provider: kept separate.
        val genericEstimated = flac24Option(
            "g", "FLAC \u00b7 24-bit \u00b7 96 kHz", 96_000,
            kbps = 2967, sizeBytes = 64_400_000L,
            sourceConfigId = null, isEstimatedSize = true,
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(genericEstimated, estimatedB),
            ).size,
        )
        // The ~50 MB variant is not the same file.
        val smaller = flac24Option(
            "c", "Lossless FLAC \u00b7 Qobuz", 96_000,
            kbps = 2967, sizeBytes = 50_000_000L,
            sourceConfigId = "ext:lossless-flac", isEstimatedSize = true,
        )
        val measured = flac24Option(
            "d", "Qobuz", 96_000,
            kbps = 2967, sizeBytes = 64_400_000L,
            sourceConfigId = "ext:qobuz",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(smaller, measured),
            ).size,
        )
        // Distinct named providers never collapse, identical figures
        // or not.
        val netEase = flac24Option(
            "e", "Lossless FLAC \u00b7 NetEase", 96_000,
            kbps = 2967, sizeBytes = 64_400_000L,
            sourceConfigId = "ext:lossless-flac",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(netEase, measured),
            ).size,
        )
    }

    @Test
    fun `pcm rate twins at two sample rates collapse to compressed rate`() {
        val pcm96 = flac24Option(
            "pcm96", "Lossless FLAC · NetEase", 96_000, kbps = 4608,
        )
        val pcm48 = flac24Option(
            "pcm48", "Lossless FLAC · NetEase", 48_000, kbps = 2304,
        )
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(pcm48, pcm96),
        )
        assertEquals(1, deduped.size)
        assertEquals(96_000, deduped[0].sampleRateHz)
    }

    // ---- Same-source 48 kHz vs unstated-rate twins (Qobuz) ------------

    @Test
    fun `same source 48 khz and unstated rate twins collapse keeping 48 khz`() {
        // Qobuz's audio and download hooks listed the identical
        // 37.2 MB file twice: one row stating 48 kHz, the other
        // stating no rate, same codec/depth/kbps/size.
        val stated = flac24Option(
            "stated", "Qobuz", 48_000,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:qobuz", formattedSize = "37.2 MB",
        )
        val unstated = flac24Option(
            "unstated", "Qobuz", null,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:qobuz", formattedSize = "37.2 MB",
        )
        for (rows in listOf(listOf(stated, unstated), listOf(unstated, stated))) {
            val deduped = DownloadFormatResolver.dedupeDownloadOptions(rows)
            assertEquals(1, deduped.size)
            assertEquals(48_000, deduped[0].sampleRateHz)
            assertEquals(1400, deduped[0].bitrateKbps)
            assertEquals(37_200_000L, deduped[0].sizeBytes)
            // Even when the unstated row is the survivor, the
            // merged label gains the stated rate instead of
            // silently dropping it.
            assertEquals(
                "FLAC • 24-bit • 48 kHz • 1400 kbps (Qobuz)",
                deduped[0].label,
            )
        }
    }

    @Test
    fun `unstated rate row from a distinct provider is not a twin`() {
        val qobuz = flac24Option(
            "qobuz", "Qobuz", 48_000,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:qobuz", formattedSize = "37.2 MB",
        )
        // Distinct enabled source, identical figures: kept. The
        // distinct-source gate returns before any twin proof.
        val netEase = flac24Option(
            "netease", "Lossless FLAC · NetEase", null,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:lossless", formattedSize = "37.2 MB",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(qobuz, netEase),
            ).size,
        )
        // Same display name, different source id: still distinct.
        val otherQobuz = flac24Option(
            "other-qobuz", "Qobuz", null,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:other", formattedSize = "37.2 MB",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(qobuz, otherQobuz),
            ).size,
        )
        // No source ids, different provider names: kept.
        val deezer = flac24Option(
            "deezer", "Deezer", null,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = null, formattedSize = "37.2 MB",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(qobuz.copy(sourceConfigId = null), deezer),
            ).size,
        )
    }

    @Test
    fun `unstated rate rows with different size or kbps are not twins`() {
        val stated = flac24Option(
            "stated", "Qobuz", 48_000,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:qobuz", formattedSize = "37.2 MB",
        )
        // Same source, genuinely smaller unstated rendition: kept.
        val smaller = flac24Option(
            "smaller", "Qobuz", null,
            kbps = 1400, sizeBytes = 22_000_000L,
            sourceConfigId = "ext:qobuz", formattedSize = "22.0 MB",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(stated, smaller),
            ).size,
        )
        // Same size, genuinely different kbps: kept.
        val slower = flac24Option(
            "slower", "Qobuz", null,
            kbps = 700, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:qobuz", formattedSize = "37.2 MB",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(stated, slower),
            ).size,
        )
    }

    @Test
    fun `unstated rate twins need a non-estimated size on one side`() {
        // Two estimated sizes agree by construction (duration
        // times the same kbps), so they cannot prove one file.
        val stated = flac24Option(
            "stated", "Qobuz", 48_000,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:qobuz",
            isEstimatedSize = true, formattedSize = "~37.2 MB",
        )
        val unstated = flac24Option(
            "unstated", "Qobuz", null,
            kbps = 1400, sizeBytes = 37_200_000L,
            sourceConfigId = "ext:qobuz",
            isEstimatedSize = true, formattedSize = "~37.2 MB",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(stated, unstated),
            ).size,
        )
        // Once one side carries a probed/stated size, the pair
        // collapses and the merged row keeps that size.
        val probed = unstated.copy(
            isEstimatedSize = false,
            formattedSize = "37.2 MB",
        )
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(stated, probed),
        )
        assertEquals(1, deduped.size)
        assertEquals(48_000, deduped[0].sampleRateHz)
        assertFalse(deduped[0].isEstimatedSize)
        assertTrue(deduped[0].label.contains("48 kHz"))
    }

    // ---- Cross-source lossy twin (2026-12-26) ---------------------------

    private fun lossyOption(
        id: String,
        sourceName: String?,
        sourceConfigId: String?,
        url: String,
        codec: String = "aac",
        kbps: Int? = 320,
        size: Long? = 8_000_000L,
        estimated: Boolean = false,
        atmos: Boolean = false,
        lossless: Boolean = false,
    ) = DownloadFormatOption(
        id = id, label = id, codec = codec, bitrateKbps = kbps,
        sampleRateHz = 44_100, bitDepth = null, sizeBytes = size,
        isEstimatedSize = estimated, formattedSize = "8.0 MB",
        streamUrl = url, fileExtension = "m4a", isLossless = lossless,
        isDolbyAtmos = atmos, sourceName = sourceName,
        sourceConfigId = sourceConfigId,
    )

    @Test
    fun `identical jiosaavn ext rows from distinct extensions collapse`() {
        // Lossless FLAC and Ima-flow both hand over the same
        // saavncdn AAC file; both rows render "JioSaavn (Ext)".
        val a = lossyOption(
            "a", "Lossless FLAC", "ext:audio.lossless.flac",
            "https://aac.saavncdn.com/123/track_320.mp4?sig=one",
        )
        val b = lossyOption(
            "b", "Ima-flow", "ext:imaflow",
            "https://aac.saavncdn.com/123/track_320.mp4?sig=two",
        )
        assertEquals("JioSaavn (Ext)", a.displaySourceName)
        assertEquals("JioSaavn (Ext)", b.displaySourceName)
        assertTrue(DownloadFormatResolver.isCrossSourceLossyTwin(a, b))
        assertEquals(
            1, DownloadFormatResolver.dedupeDownloadOptions(listOf(a, b)).size,
        )
        assertEquals(
            1, DownloadFormatResolver.dedupeDownloadOptions(listOf(b, a)).size,
        )
        // The survivor is the probed row, not the estimated one.
        val estimated = lossyOption(
            "est", "JioSaavn (Ext)", "ext:one",
            "https://aac.saavncdn.com/123/track_320.mp4?sig=est",
            estimated = true,
        )
        val probed = lossyOption(
            "probed", "JioSaavn (Ext)", "ext:two",
            "https://aac.saavncdn.com/123/track_320.mp4?sig=probed",
        )
        val merged = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(estimated, probed),
        )
        assertEquals(1, merged.size)
        assertEquals(probed.streamUrl, merged[0].streamUrl)
        assertFalse(merged[0].isEstimatedSize)
    }

    @Test
    fun `cross-source collapse stays narrow`() {
        val base = lossyOption(
            "a", "Lossless FLAC", "ext:audio.lossless.flac",
            "https://aac.saavncdn.com/123/track_320.mp4",
        )
        fun kept(other: DownloadFormatOption) = assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(base, other),
            ).size,
        )
        // Different host, same rendered label.
        kept(
            lossyOption(
                "b", "Ima-flow", "ext:imaflow",
                "https://cdn.saavncdn.com/123/track_320.mp4",
            ),
        )
        // Different label, same host.
        val labelA = lossyOption(
            "l1", "Provider One", "ext:one",
            "https://cdn.example.com/track.m4a",
        )
        val labelB = lossyOption(
            "l2", "Provider Two", "ext:two",
            "https://cdn.example.com/track.m4a",
        )
        assertFalse(
            DownloadFormatResolver.isCrossSourceLossyTwin(labelA, labelB),
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(labelA, labelB),
            ).size,
        )
        // No positive same-file figures on one side.
        kept(base.copy(id = "b", sourceConfigId = "ext:imaflow", bitrateKbps = 0))
        kept(base.copy(id = "b", sourceConfigId = "ext:imaflow", sizeBytes = 0L))
        kept(base.copy(id = "b", sourceConfigId = "ext:imaflow", sizeBytes = null))
        // Unknown codec is not known-lossy.
        kept(
            base.copy(
                id = "b", sourceConfigId = "ext:imaflow", codec = "bin",
            ),
        )
        // Atmos never collapses across sources.
        kept(
            base.copy(
                id = "b", sourceConfigId = "ext:imaflow",
                codec = "eac3", isDolbyAtmos = true,
            ).copy(isDolbyAtmos = true),
        )
        // Different rendition: kbps and size both disagree.
        kept(
            base.copy(
                id = "b", sourceConfigId = "ext:imaflow",
                bitrateKbps = 128, sizeBytes = 3_200_000L,
            ),
        )
        // Generic format label carries no provider identity.
        val genericA = lossyOption(
            "g1", "FLAC", "ext:one", "https://cdn.example.com/a.m4a",
        )
        val genericB = lossyOption(
            "g2", "FLAC", "ext:two", "https://cdn.example.com/a.m4a",
        )
        assertFalse(
            DownloadFormatResolver.isCrossSourceLossyTwin(genericA, genericB),
        )
        // Same upstream (NetEase) via two extensions with identical
        // measured figures is one file listed twice and collapses
        // (2027-01-01 rule); distinct named providers still never do.
        val flacA = lossyOption(
            "f1", "NetEase", "ext:one",
            "https://cdn.example.com/a.flac",
            codec = "flac", kbps = 1007, size = 30_000_000L,
            lossless = true,
        ).copy(bitDepth = 16)
        val flacB = flacA.copy(id = "f2", sourceConfigId = "ext:two")
        assertFalse(
            DownloadFormatResolver.isCrossSourceLossyTwin(flacA, flacB),
        )
        assertEquals(
            1,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(flacA, flacB),
            ).size,
        )
    }

    @Test
    fun `jiosaavn ext and built-in identical rows collapse`() {
        val ext = lossyOption(
            "ext", "Lossless FLAC", "ext:audio.lossless.flac",
            "https://aac.saavncdn.com/123/track_320.mp4?sig=ext",
        )
        val builtIn = lossyOption(
            "builtin", "JioSaavn", null,
            "https://aac.saavncdn.com/123/track_320.mp4?sig=builtin",
        ).copy(sampleRateHz = null)
        val deduped = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(ext, builtIn),
        )
        assertEquals(1, deduped.size)
        assertEquals("JioSaavn", deduped[0].displaySourceName)
    }

    // ---- Estimated-size tolerance (2026-12-27 screenshots) -------------

    private fun jioSaavnExtRow(kbps: Int, size: Long) = lossyOption(
        "ext", "Lossless FLAC", "ext:audio.lossless.flac",
        "https://aac.saavncdn.com/123/track_320.mp4?sig=ext",
        kbps = kbps, size = size,
    ).copy(
        label = "M4A / AAC • 44.1 kHz • $kbps kbps (JioSaavn (Ext))",
        formattedSize = "${size / 1_000_000}.${(size / 100_000) % 10} MB",
    )

    private fun jioSaavnBuiltInRow(
        kbps: Int = 320,
        size: Long,
        estimated: Boolean = true,
        url: String =
            "https://aac.saavncdn.com/123/track_320.mp4?sig=builtin",
    ) = lossyOption(
        "builtin", "JioSaavn", null, url,
        kbps = kbps, size = size, estimated = estimated,
    ).copy(
        sampleRateHz = null,
        label = "M4A / AAC • $kbps kbps (JioSaavn)",
        formattedSize = (if (estimated) "~" else "") +
            "${size / 1_000_000}.${(size / 100_000) % 10} MB",
    )

    @Test
    fun `jiosaavn ext measured and built-in estimated rows collapse`() {
        // 2026-12-27 screenshots: the extension row measured
        // 329 kbps / 44.1 kHz / 7.7 MB (330 / 8.6 MB on the second
        // track) beside the built-in row's nominal 320 kbps with
        // a duration-times-bitrate size estimate (~7.4 / ~8.3 MB).
        // The 4% size gap is the estimate's own drift, not a
        // second rendition.
        for ((extKbps, extSize, estSize) in listOf(
            Triple(329, 7_700_000L, 7_400_000L),
            Triple(330, 8_600_000L, 8_300_000L),
        )) {
            val ext = jioSaavnExtRow(extKbps, extSize)
            val builtIn = jioSaavnBuiltInRow(size = estSize)
            assertEquals("JioSaavn (Ext)", ext.displaySourceName)
            for (rows in listOf(listOf(ext, builtIn), listOf(builtIn, ext))) {
                val deduped =
                    DownloadFormatResolver.dedupeDownloadOptions(rows)
                assertEquals(1, deduped.size)
                // Survivor is the built-in row carrying the
                // measured figures, never the estimate beside a
                // measured size no duration reconciles.
                assertEquals("JioSaavn", deduped[0].displaySourceName)
                assertEquals(extKbps, deduped[0].bitrateKbps)
                assertEquals(extSize, deduped[0].sizeBytes)
                assertFalse(deduped[0].isEstimatedSize)
                assertEquals(44_100, deduped[0].sampleRateHz)
                assertTrue(deduped[0].label.contains("$extKbps kbps"))
                assertTrue(deduped[0].label.contains("44.1 kHz"))
            }
        }
    }

    @Test
    fun `estimated tolerance does not collapse distinct renditions`() {
        val ext = jioSaavnExtRow(329, 7_700_000L)
        // A genuinely smaller rendition: 160 kbps at half the
        // estimated size stays its own row.
        val smaller = jioSaavnBuiltInRow(kbps = 160, size = 3_700_000L)
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(ext, smaller),
            ).size,
        )
        // Estimated, but more than 6% from the measured size:
        // not the same file described two ways.
        val farEstimate = jioSaavnBuiltInRow(size = 7_000_000L)
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(ext, farEstimate),
            ).size,
        )
    }

    @Test
    fun `measured sizes keep the tight tolerance`() {
        // Both sides probed: a 4% gap between two measurements
        // is a different file, estimate or no estimate elsewhere.
        val ext = jioSaavnExtRow(329, 7_700_000L)
        val builtInMeasured = jioSaavnBuiltInRow(
            size = 7_400_000L, estimated = false,
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(ext, builtInMeasured),
            ).size,
        )
    }

    @Test
    fun `estimated lossy tolerance needs the same host`() {
        // Same provider label and near-equal figures from a
        // different host may be a different file: no widened
        // tolerance, rows stay separate.
        val ext = jioSaavnExtRow(329, 7_700_000L)
        val otherHost = jioSaavnBuiltInRow(
            size = 7_400_000L,
            url = "https://cdn.saavncdn.com/123/track_320.mp4?sig=builtin",
        )
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(ext, otherHost),
            ).size,
        )
    }

    @Test
    fun `estimated tolerance never collapses distinct lossless providers`() {
        // Qobuz estimated vs NetEase measured, figures 3% apart:
        // distinct providers are distinct choices however close
        // an estimate lands to another provider's measurement.
        val qobuz = lossyOption(
            "qobuz", "Qobuz", "ext:qobuz",
            "https://cdn.example.com/q.flac",
            codec = "flac", kbps = 1007, size = 30_000_000L,
            estimated = true, lossless = true,
        ).copy(bitDepth = 16)
        val netEase = lossyOption(
            "netease", "Lossless FLAC · NetEase", "ext:lossless",
            "https://cdn.example.com/n.flac",
            codec = "flac", kbps = 1010, size = 31_000_000L,
            lossless = true,
        ).copy(bitDepth = 16)
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(qobuz, netEase),
            ).size,
        )
        // Same figures with no source ids: provider identity
        // still keeps them apart.
        assertEquals(
            2,
            DownloadFormatResolver.dedupeDownloadOptions(
                listOf(
                    qobuz.copy(sourceConfigId = null),
                    netEase.copy(sourceConfigId = null),
                ),
            ).size,
        )
    }

    @Test
    fun `recorded candidate label clears when a fresh twin proves the row`() {
        // Believer shape: the recorded 24-bit candidate lists
        // while this walk's provider answers lossy/none. The
        // row stays labelled recorded until a fresh twin of
        // the same file merges with it.
        val recorded = option("recorded").copy(
            sourceName = "Lossless FLAC \u00b7 Qobuz",
            sourceConfigId = "ext:audio.lossless.flac",
            isRecordedCandidate = true,
        )
        val fresh = option("fresh").copy(
            sourceName = "Lossless FLAC \u00b7 Qobuz",
            sourceConfigId = "ext:audio.lossless.flac",
        )
        val merged = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(recorded, fresh),
        )
        assertEquals(1, merged.size)
        assertFalse(merged.single().isRecordedCandidate)

        // Recorded alone keeps the label, and the diagnostic
        // names it as an earlier resolve, not this walk.
        val alone = DownloadFormatResolver.dedupeDownloadOptions(
            listOf(recorded),
        )
        assertTrue(alone.single().isRecordedCandidate)
        assertEquals(
            "Recorded candidate: earlier resolve " +
                "(Lossless FLAC \u00b7 Qobuz, not this walk)",
            DownloadFormatResolver.recordedCandidateDiagnostic(
                "Lossless FLAC \u00b7 Qobuz",
            ),
        )
        assertEquals(
            "Recorded candidate: earlier resolve (not this walk)",
            DownloadFormatResolver.recordedCandidateDiagnostic(null),
        )
    }
}
