package com.music.bitchord.playback.audio

import com.music.bitchord.data.sources.SourceLabels

/**
 * Wording for the Audio Pipeline sheet's stage rows, as pure
 * functions of one consistent snapshot.
 *
 * The contradictions these fix were all presentation, not audio:
 * `I/O Rate: 44.1 kHz → 44.1 kHz` printed directly above
 * `Type: System mixer 48 kHz` (the I/O row showed the AudioTrack's
 * requested rate while the type row showed the mixer's), a 96 kHz
 * track through a 48 kHz speaker mixer presented as unresampled
 * 96 kHz hardware output, `DECODER 16-bit PCM (internal processing)`
 * jumping to `DSP PCM Format: Float32` while Runtime DSP was
 * bypassed on the speaker, and `Active AudioTrack PCM16` with no
 * hint which rate was requested vs actually output. Each row now
 * names the stage it describes, from the same snapshot values.
 */
object PipelineLabels {

    /**
     * Resampler I/O rate: source rate → actual destination rate.
     * The destination is the downstream rate that will really
     * render the samples (pinned USB mixer, Bluetooth codec, or
     * system mixer) when known; only when no downstream rate is
     * reported does the AudioTrack's own rate stand in — and then
     * the type/quality rows say downstream is unverified, so the
     * pair never contradicts itself.
     */
    fun resamplerIoRateText(
        inRateHz: Int?,
        audioTrackRateHz: Int?,
        downstreamRateHz: Int?,
        rateText: (Int) -> String,
    ): String {
        val destinationHz = downstreamRateHz ?: audioTrackRateHz
        return when {
            inRateHz != null && destinationHz != null ->
                "${rateText(inRateHz)} \u2192 ${rateText(destinationHz)}"
            inRateHz != null -> "${rateText(inRateHz)} \u2192 Not reported"
            destinationHz != null -> "Not reported \u2192 ${rateText(destinationHz)}"
            else -> "Not reported"
        }
    }

    /** Whether samples are resampled anywhere between source and destination. */
    fun isResampled(
        inRateHz: Int?,
        audioTrackRateHz: Int?,
        downstreamRateHz: Int?,
    ): Boolean {
        if (inRateHz == null) return false
        val destinationHz = downstreamRateHz ?: audioTrackRateHz ?: return false
        return destinationHz != inRateHz ||
            (audioTrackRateHz != null && audioTrackRateHz != inRateHz)
    }

    /**
     * Decoder output encoding in the same vocabulary as the
     * AudioTrack row (PCM16/PCM24/PCM32/Float32), so the chain
     * reads consistently stage to stage. This is the decoder's
     * actual output PCM encoding as configured into the sink —
     * not the source's bit depth and not the DSP block format.
     */
    fun decoderFormatText(decoderOutputEncoding: String?): String =
        when (decoderOutputEncoding?.trim()) {
            null, "" -> "Not reported"
            "16-bit PCM" -> "PCM16 (decoder output)"
            "24-bit PCM" -> "PCM24 (decoder output)"
            "32-bit PCM" -> "PCM32 (decoder output)"
            "Float32" -> "Float32 (decoder output)"
            else -> "$decoderOutputEncoding (decoder output)"
        }

    /**
     * DSP stage PCM format. When Runtime DSP is bypassed (speaker
     * bypass, bit-perfect, or no DSP stage enabled) the honest
     * answer is passthrough — the internal float block existing in
     * the sink does not mean Float32 processing is happening.
     * Only an actually-active DSP chain reports its block format.
     */
    fun dspPcmFormatText(
        dspFormat: String,
        dspBypassed: Boolean,
        dspActive: Boolean,
    ): String = when {
        dspBypassed -> "Bypassed (passthrough)"
        dspActive -> "$dspFormat (internal DSP block)"
        else -> "Bypassed (passthrough)"
    }

    /**
     * Active AudioTrack row, distinguishing the rate requested of
     * the AudioTrack from the actual output/mixer rate downstream.
     * A 96 kHz track routed through a 48 kHz speaker mixer reads
     * `PCM16 / requested 96 kHz \u2192 mixer 48 kHz`, never bare
     * `PCM16 / 96 kHz` implying unresampled hardware output. On a
     * verified direct path the requested rate is the output rate.
     */
    fun audioTrackText(
        encodingLabel: String?,
        audioTrackRateHz: Int?,
        mixerRateHz: Int?,
        directVerified: Boolean,
        rateText: (Int) -> String,
    ): String {
        val ratePart = when {
            audioTrackRateHz != null && mixerRateHz != null &&
                mixerRateHz != audioTrackRateHz && !directVerified ->
                "requested ${rateText(audioTrackRateHz)} \u2192 mixer ${rateText(mixerRateHz)}"
            audioTrackRateHz != null -> rateText(audioTrackRateHz)
            mixerRateHz != null -> "mixer ${rateText(mixerRateHz)}"
            else -> null
        }
        return listOfNotNull(encodingLabel, ratePart)
            .joinToString(" / ")
            .ifEmpty { "Not reported" }
    }

    /**
     * Whether the decoder's mime names a lossless codec — codec
     * truth with no bitrate floor. A genuine quiet FLAC under
     * 450 kbps is still lossless; gating `isLossless` on
     * `kbps >= 450` reclassified it as lossy, stripped its
     * source label, and dropped its badge. See
     * [SourceLabels.isLosslessCodecOrMime].
     */
    fun isLosslessByMime(mimeType: String?): Boolean =
        SourceLabels.isLosslessCodecOrMime(mimeType)

    /**
     * A candidate-claimed kbps (what a source said it would
     * serve, or the resolver's picked figure) as the pipeline
     * may state it: a claim, never an authoritative measurement.
     * Only container/header rates, exact size ÷ duration, and
     * live byte slopes are measured; a claim that has not been
     * corroborated by one of those reads "(unverified)".
     */
    fun claimedBitrateText(kbps: Int?): String =
        kbps?.takeIf { it > 0 }?.let { "$it kbps (unverified)" }
            ?: "Unknown"

    /**
     * Whether a picked/claimed kbps may describe the stream the
     * decoder is measuring: only when the candidate positively
     * stated a codec in the same family as the measured one.
     * A picked 320 from a JioSaavn AAC candidate must not ride
     * over a YouTube Opus fallback (or vice versa) just because
     * both are lossy.
     */
    fun claimedKbpsMatchesMeasured(
        claimedCodec: String?,
        measuredCodec: String?,
    ): Boolean = SourceLabels.codecFamiliesMatch(claimedCodec, measuredCodec)
}
