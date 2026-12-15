package com.music.bitchord.download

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
    val isLossless: Boolean = false,
    val isDolbyAtmos: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val sourceName: String? = null,
)
