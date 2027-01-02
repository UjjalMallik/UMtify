package com.music.bitchord.download

import com.music.bitchord.data.sources.SourceLabels

/**
 * A downloadable audio format with resolved stream metadata, bitrate, and size.
 */
data class DownloadFormatOption(
    val id: String,
    val label: String,
    val codec: String,
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val sizeBytes: Long? = null,
    /** True when [sizeBytes] is a duration × bitrate estimate rather than a
     *  probed content length. Kept as a flag, not only as the `~` in
     *  [formattedSize], so batch totals can stay honest. */
    val isEstimatedSize: Boolean = false,
    val formattedSize: String,
    val streamUrl: String,
    val fileExtension: String,
    /**
     * Codec truth (stated FLAC/ALAC/WAV…), never a bitrate
     * verdict: a genuine FLAC under 450 kbps stays lossless,
     * and an M4A/AAC row is lossy at any kbps.
     */
    val isLossless: Boolean = false,
    val isDolbyAtmos: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val sourceName: String? = null,
    /**
     * Stable identity of the source that produced this row
     * (`ext:<id>`, a source config id), when known. Display labels
     * are not identity: one extension's two hooks label themselves
     * "Qobuz" and "Lossless FLAC" for the identical file, and
     * dedupe keyed on the label listed it twice.
     */
    val sourceConfigId: String? = null,
    /**
     * True when this row is the recorded active/download
     * candidate from an earlier resolve, injected before
     * the provider walk — not a fresh answer from this
     * walk. The sheet labels it, so a provider line like
     * "Lossless FLAC: lossy" beside its 24-bit row does
     * not read as a contradiction. A fresh twin merging
     * with it clears the flag: the row is then proven by
     * this walk too.
     */
    val isRecordedCandidate: Boolean = false,
    /** Stated recording duration / absolute URL expiry, when known. */
    val durationSec: Int? = null,
    val expiresAtMs: Long? = null,
) {
    /**
     * The source label as the sheet may show it, resolved from
     * the row's own metadata (stated name, codec lossiness, URL
     * host, extension identity) so a JioSaavn AAC row reads
     * "JioSaavn" / "JioSaavn (Ext)" and never "Unknown" or
     * "Lossless FLAC". Cached rows built before the sanitizer
     * are cleaned here too.
     */
    val displaySourceName: String?
        get() = SourceLabels.resolveDisplaySourceName(
            raw = sourceName,
            isLossless = isLossless,
            url = streamUrl,
            fromExtension = sourceConfigId != null,
            fallback = null,
        )
}
