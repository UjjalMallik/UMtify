package com.music.bitchord.download

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import java.util.Locale

/**
 * Batch download quality tiers: the same format options the single-song
 * sheet shows, grouped across many tracks so one choice can price the whole
 * selection ("9 tracks • Opus — ~63 MB total").
 *
 * Option ids cannot group anything — they are provider-slug-prefixed and
 * index-dependent (`umtify_flac_16_addon_0`), so the same FLAC tier arrives
 * under a different id for every track. A tier is therefore keyed by what
 * the listener is actually choosing: Atmos, hi-res/lossless, or a lossy
 * codec family at a bitrate rung. Per track and tier the best concrete
 * option wins (exact size over estimate, then bitrate), and the tier's size
 * is the sum of those options' resolved `contentLength`s, falling back to
 * duration × bitrate where probing failed — flagged estimated, with the
 * `~` kept honest.
 *
 * Pure logic, no Android: the aggregation rules are unit-tested directly.
 */
object BatchDownloadOptions {

    enum class TierKind { ATMOS, HI_RES_LOSSLESS, LOSSLESS, OPUS_HIGH, OPUS, AAC_HIGH, AAC, MP3, OTHER }

    data class Tier(
        val kind: TierKind,
        /** e.g. "FLAC Lossless", "Opus • 160 kbps", "M4A / AAC • 320 kbps". */
        val label: String,
        val badge: String,
        /** Tracks (of [totalTracks]) this tier could actually fetch. */
        val coveredTracks: Int,
        val totalTracks: Int,
        /** Combined size of the covered tracks at this tier. */
        val totalBytes: Long,
        /** True when any covered size is a duration × bitrate estimate. */
        val anyEstimated: Boolean,
        /** The concrete option to enqueue per covered track, by videoId. */
        val optionsByVideoId: Map<String, DownloadFormatOption>,
    ) {
        val formattedTotal: String get() = formatBytes(totalBytes, anyEstimated)
        val isComplete: Boolean get() = coveredTracks == totalTracks
    }

    fun tierKindOf(option: DownloadFormatOption): TierKind = when {
        option.isDolbyAtmos || option.id.startsWith("dolby_atmos") -> TierKind.ATMOS
        option.isLossless && ((option.bitDepth ?: 0) > 16 || (option.sampleRateHz ?: 0) > 48_000) ->
            TierKind.HI_RES_LOSSLESS
        option.isLossless -> TierKind.LOSSLESS
        option.codec.equals("opus", ignoreCase = true) ->
            if ((option.bitrateKbps ?: 0) >= 192) TierKind.OPUS_HIGH else TierKind.OPUS
        option.codec.equals("aac", ignoreCase = true) ||
            option.codec.equals("m4a", ignoreCase = true) ||
            option.fileExtension.equals("m4a", ignoreCase = true) ->
            if ((option.bitrateKbps ?: 0) >= 256) TierKind.AAC_HIGH else TierKind.AAC
        option.codec.equals("mp3", ignoreCase = true) -> TierKind.MP3
        else -> TierKind.OTHER
    }

    private fun labelFor(kind: TierKind, representative: DownloadFormatOption?): String = when (kind) {
        TierKind.ATMOS -> "Dolby Atmos • E-AC-3"
        // Codec-true, stated depth only: ALAC/WAV/claimed-lossless
        // never label FLAC, and Hi-Res by stated rate alone does
        // not invent a 24-bit depth.
        TierKind.HI_RES_LOSSLESS -> {
            val codec = representative?.codec?.uppercase(java.util.Locale.ROOT)
                ?.takeIf { it != "LOSSLESS" } ?: "Lossless"
            representative?.bitDepth?.takeIf { it > 16 }
                ?.let { "$codec • $it-bit Hi-Res" } ?: "$codec Hi-Res"
        }
        TierKind.LOSSLESS -> {
            val codec = representative?.codec?.uppercase(java.util.Locale.ROOT)
            if (codec == null || codec == "LOSSLESS") {
                "Lossless"
            } else {
                "$codec Lossless"
            }
        }
        // Representative kbps only when actually known; a tier
        // label must never stamp a fabricated 160/256/320.
        TierKind.OPUS_HIGH, TierKind.OPUS ->
            representative?.bitrateKbps?.takeIf { it > 0 }
                ?.let { "Opus • $it kbps" } ?: "Opus"
        TierKind.AAC_HIGH, TierKind.AAC ->
            representative?.bitrateKbps?.takeIf { it > 0 }
                ?.let { "M4A / AAC • $it kbps" } ?: "M4A / AAC"
        TierKind.MP3 -> representative?.bitrateKbps?.takeIf { it > 0 }
            ?.let { "MP3 • $it kbps" } ?: "MP3"
        TierKind.OTHER -> representative?.label ?: "Audio"
    }

    private fun badgeFor(kind: TierKind): String = when (kind) {
        TierKind.ATMOS -> "ATMOS"
        TierKind.HI_RES_LOSSLESS -> "HI-RES"
        TierKind.LOSSLESS -> "LOSSLESS"
        TierKind.OPUS_HIGH, TierKind.OPUS -> "OPUS"
        TierKind.AAC_HIGH, TierKind.AAC -> "M4A"
        TierKind.MP3 -> "MP3"
        TierKind.OTHER -> "AUDIO"
    }

    /** Size of one option: resolved content length, else duration × bitrate. */
    fun sizeOf(song: Song, option: DownloadFormatOption): Pair<Long, Boolean> {
        option.sizeBytes?.takeIf { it > 0 }?.let { return it to option.isEstimatedSize }
        val kbps = option.bitrateKbps?.takeIf { it > 0 }
            ?: if (option.isLossless) 1411 else 160
        val durationSec = (song.durationMillis() / 1000).takeIf { it > 0 } ?: 210L
        return (kbps * 1000L / 8L * durationSec) to true
    }

    /**
     * Aggregate [optionsByVideoId] (resolved options per track) over [songs]
     * into tiers, best quality first. Tracks with no options yet simply
     * lower every tier's coverage, which is what lets the sheet fill in
     * progressively while resolution runs.
     */
    fun aggregate(
        songs: List<Song>,
        optionsByVideoId: Map<String, List<DownloadFormatOption>>,
    ): List<Tier> {
        val distinct = songs.distinctBy { it.videoId }
        if (distinct.isEmpty()) return emptyList()

        // Best option per (track, tier): exact size first, then bitrate.
        val best = mutableMapOf<TierKind, MutableMap<String, DownloadFormatOption>>()
        for (song in distinct) {
            val options = optionsByVideoId[song.videoId].orEmpty()
            for ((kind, tierOptions) in options.groupBy { tierKindOf(it) }) {
                val winner = tierOptions.maxWithOrNull(
                    compareBy<DownloadFormatOption> { !it.isEstimatedSize }
                        .thenBy { it.bitrateKbps ?: 0 }
                        .thenBy { it.sizeBytes ?: 0L },
                ) ?: continue
                best.getOrPut(kind) { mutableMapOf() }[song.videoId] = winner
            }
        }

        return best.entries
            .sortedBy { it.key.ordinal }
            .map { (kind, byTrack) ->
                var total = 0L
                var estimated = false
                for (song in distinct) {
                    val option = byTrack[song.videoId] ?: continue
                    val (bytes, isEstimated) = sizeOf(song, option)
                    total += bytes
                    estimated = estimated || isEstimated
                }
                // Representative bitrate: the median covered track's, so the
                // label says what most of the batch will actually get.
                val representative = byTrack.values
                    .sortedBy { it.bitrateKbps ?: 0 }
                    .getOrNull(byTrack.size / 2)
                Tier(
                    kind = kind,
                    label = labelFor(kind, representative),
                    badge = badgeFor(kind),
                    coveredTracks = byTrack.size,
                    totalTracks = distinct.size,
                    totalBytes = total,
                    anyEstimated = estimated,
                    optionsByVideoId = byTrack.toMap(),
                )
            }
    }

    /** "~63 MB", "112 MB", "1.2 GB" — the sheet's combined-size wording. */
    fun formatBytes(bytes: Long, estimated: Boolean): String {
        val prefix = if (estimated) "~" else ""
        return when {
            bytes >= 1_000_000_000L ->
                prefix + String.format(Locale.US, "%.1f GB", bytes / 1_000_000_000.0)
            bytes >= 1_000_000L ->
                prefix + String.format(Locale.US, "%.0f MB", bytes / 1_000_000.0)
            bytes >= 1_000L ->
                prefix + String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
            else -> "$prefix$bytes B"
        }
    }
}
