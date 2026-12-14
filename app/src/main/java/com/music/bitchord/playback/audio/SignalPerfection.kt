package com.music.bitchord.playback.audio

import android.media.AudioFormat
import com.music.bitchord.data.NerdStats
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.AudioRouting

data class SignalPerfection(
    val percentage: Int,
    val descriptor: String,
    val breakdown: String,
)

/** Scores only decoder and negotiated-output facts already observed by the player. */
fun signalPerfection(
    source: NerdStats.Snapshot?,
    output: AudioOutputStatus.Snapshot,
    bitPerfectRequested: Boolean,
    dspActive: Boolean,
): SignalPerfection {
    val bitrate = source?.bitrateKbps
    val sourceScore = when {
        source?.isLossless == true -> 100
        bitrate == null -> 50
        bitrate >= 320 -> 88
        bitrate >= 256 -> 82
        bitrate >= 128 -> 68
        else -> 40
    }

    val sourceDepth = source?.bitDepth
    val precisionScore = when (output.actualEncoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> 100
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_24BIT_PACKED -> 96
        AudioFormat.ENCODING_PCM_16BIT -> when {
            sourceDepth == null -> 70
            sourceDepth <= 16 -> 92
            else -> 60
        }
        else -> 50
    }
    val inputRate = source?.sampleRateHz
    val outputRate = output.actualSampleRateHz
    val passthrough = inputRate != null && outputRate != null && inputRate == outputRate
    val resamplerScore = when {
        passthrough -> 100
        inputRate != null && outputRate != null -> 62
        else -> 50
    }
    val direct = output.transportType == TransportType.DIRECT_USB || output.directPlaybackActual
    val bitPerfect = bitPerfectRequested && output.outputExact && direct && passthrough &&
        !dspActive && source?.mimeType?.startsWith("audio/dsd") != true
    val dspScore = when {
        bitPerfect -> 100
        bitPerfectRequested && output.outputExact -> 86
        dspActive -> 72
        output.outputExact -> 96
        else -> 65
    }
    val routeScore = when (output.routeKind) {
        AudioRouting.Kind.USB -> if (direct) 100 else 88
        AudioRouting.Kind.WIRED -> if (direct) 98 else 92
        AudioRouting.Kind.BLUETOOTH -> 74
        AudioRouting.Kind.HDMI -> if (direct) 96 else 84
        AudioRouting.Kind.PHONE -> 52
        AudioRouting.Kind.OTHER -> 65
    }

    val score = (
        sourceScore * 0.30f +
            precisionScore * 0.25f +
            resamplerScore * 0.20f +
            dspScore * 0.15f +
            routeScore * 0.10f
        ).toInt().coerceIn(0, 100)
    val codec = NerdStats.codecLabel(source?.mimeType) ?: "Source unknown"
    val sourceLabel = when {
        source?.isLossless == true -> "Lossless $codec"
        bitrate != null -> "$codec ${bitrate} kbps"
        else -> codec
    }
    val rateLabel = when {
        passthrough -> "1:1 Passthrough"
        inputRate != null && outputRate != null -> "Resampled ${inputRate}→${outputRate} Hz"
        else -> "Rate unreported"
    }
    val formatLabel = when (output.actualEncoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> "Float32"
        AudioFormat.ENCODING_PCM_32BIT -> "PCM32"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM24"
        AudioFormat.ENCODING_PCM_16BIT -> "PCM16"
        else -> "Output format unreported"
    }
    val dspLabel = when {
        bitPerfect -> "Bit-perfect direct"
        bitPerfectRequested && output.outputExact -> "Bit-transparent"
        dspActive -> "DSP active"
        output.outputExact && output.actualEncoding == AudioFormat.ENCODING_PCM_FLOAT -> "Zero-clip Float32"
        output.outputExact -> "Exact output"
        else -> output.outputExactDetail ?: "System path"
    }
    val device = output.deviceName.takeIf { it.isNotBlank() } ?: "Output unreported"
    val descriptor = when {
        bitPerfect -> "BIT-PERFECT"
        dspActive && output.actualEncoding == AudioFormat.ENCODING_PCM_FLOAT -> "STUDIO FLOAT32"
        direct -> "HI-FI DIRECT"
        else -> "SYSTEM MIXED"
    }
    val detail = listOf(sourceLabel, rateLabel, "$formatLabel · $dspLabel", device).joinToString(" · ")
    return SignalPerfection(score, descriptor, detail)
}
