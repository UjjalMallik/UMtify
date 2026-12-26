package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.Song

/**
 * Square premium audio-quality badge: gold for lossless, black-gold for DSD,
 * platinum for lossy. An original design in the shape of a certification
 * mark; it never uses the JAS Hi-Res Audio logo.
 *
 * Accuracy rules, in order:
 *  - structured fields on [Song] (probed from the file, or stated by the
 *    source at download time) win;
 *  - the persisted download badge string is parsed for what it states;
 *  - a file extension is container truth only for unambiguous containers
 *    (flac/wav/dsf/dff/mp3/opus/ogg/aac) and never proves bit depth,
 *    sample rate or kbps — m4a/mp4/webm say nothing (AAC vs ALAC vs E-AC-3);
 *  - "Hi-Res" only for genuine lossless past 16-bit or 48 kHz;
 *  - unknown quality gets no badge at all.
 */
enum class QualityBadgeStyle { GOLD, BLACK_GOLD, PLATINUM }

data class QualityBadgeInfo(
    val title: String,
    val subtitle: String,
    val style: QualityBadgeStyle,
)

private val LOSSLESS_CODECS = setOf(
    "flac", "alac", "wav", "aiff", "ape", "wv", "dsf", "dff", "dsd", "lossless",
)

private fun normalizeCodec(raw: String?): String? =
    raw?.trim()?.lowercase()?.substringBefore(';')?.substringAfterLast('/')
        ?.removePrefix("x-")?.replace('_', '-')?.ifBlank { null }

private fun rateLabel(sampleRateHz: Int): String {
    val khz = sampleRateHz / 1000f
    return if (khz % 1f == 0f) "${khz.toInt()}K" else "${khz}K"
}

/** Badge from stated/probed/measured facts; null when nothing factual is known. */
fun qualityBadgeInfo(
    codec: String?,
    bitDepth: Int? = null,
    sampleRateHz: Int? = null,
    kbps: Int? = null,
): QualityBadgeInfo? {
    val c = normalizeCodec(codec) ?: return null
    val depth = bitDepth?.takeIf { it in 8..64 }
    val rate = sampleRateHz?.takeIf { it in 8_000..768_000 }
    val rateKbps = kbps?.takeIf { it in 8..20_000 }
    return when {
        c in setOf("eac3-joc", "ec3-joc", "dolby-atmos", "ac4", "ac-4", "dolby") ->
            QualityBadgeInfo("Dolby", "ATMOS", QualityBadgeStyle.BLACK_GOLD)
        c in setOf("dsf", "dff", "dsd") ->
            QualityBadgeInfo(
                "DSD",
                sampleRateHz?.takeIf { it >= 1_000_000 }?.let { "DSD${(it / 44_100).coerceAtLeast(1) * 64}" } ?: "AUDIO",
                QualityBadgeStyle.BLACK_GOLD,
            )
        c in LOSSLESS_CODECS -> {
            val name = if (c == "lossless") "Lossless" else c.uppercase()
            val hiRes = (depth ?: 0) > 16 || (rate ?: 0) > 48_000
            if (hiRes) {
                QualityBadgeInfo(
                    "Hi-Res",
                    listOfNotNull(
                        name.takeUnless { c == "lossless" },
                        depth?.toString() ?: rate?.let(::rateLabel),
                    ).joinToString(" ").ifBlank { "AUDIO" },
                    QualityBadgeStyle.GOLD,
                )
            } else {
                QualityBadgeInfo(
                    name,
                    depth?.let { "$it-BIT" } ?: rate?.let(::rateLabel) ?: "AUDIO",
                    QualityBadgeStyle.GOLD,
                )
            }
        }
        c in setOf("mp3", "aac", "opus", "ogg", "vorbis", "m4a", "eac3", "ec3") ->
            QualityBadgeInfo(
                when (c) {
                    "vorbis" -> "Ogg"
                    "opus" -> "Opus"
                    "m4a" -> "AAC"
                    "eac3", "ec3" -> "Dolby"
                    else -> c.uppercase()
                },
                rateKbps?.toString() ?: if (c in setOf("eac3", "ec3")) "DIGITAL+" else "AUDIO",
                QualityBadgeStyle.PLATINUM,
            )
        else -> null
    }
}

private val BIT_DEPTH_RE = Regex("""(\d{1,2})-bit""", RegexOption.IGNORE_CASE)
private val SAMPLE_RATE_RE = Regex("""(\d+(?:\.\d+)?)\s*kHz""", RegexOption.IGNORE_CASE)
private val KBPS_RE = Regex("""(\d{2,4})\s*kbps""", RegexOption.IGNORE_CASE)

/** Parse a persisted download badge string for exactly what it states. */
fun qualityBadgeFromDownloadFormat(downloadFormat: String?): QualityBadgeInfo? {
    val text = downloadFormat?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (text.equals("OFFLINE", ignoreCase = true)) return null
    val depth = BIT_DEPTH_RE.find(text)?.groupValues?.get(1)?.toIntOrNull()
    val rate = SAMPLE_RATE_RE.find(text)?.groupValues?.get(1)?.toFloatOrNull()
        ?.let { (it * 1000).toInt() }
    val kbps = KBPS_RE.find(text)?.groupValues?.get(1)?.toIntOrNull()
    val upper = text.uppercase()
    val codec = when {
        "DOLBY" in upper -> "dolby"
        "FLAC" in upper -> "flac"
        "ALAC" in upper -> "alac"
        "WAV" in upper -> "wav"
        "DSD" in upper || "DSF" in upper -> "dsd"
        "LOSSLESS" in upper -> "lossless"
        "OPUS" in upper -> "opus"
        "AAC" in upper -> "aac"
        "MP3" in upper -> "mp3"
        "OGG" in upper -> "ogg"
        else -> null
    } ?: return null
    return qualityBadgeInfo(codec, depth, rate, kbps)
}

private val UNAMBIGUOUS_EXTENSIONS = mapOf(
    "flac" to "flac", "wav" to "wav", "aiff" to "aiff", "aif" to "aiff",
    "ape" to "ape", "wv" to "wv", "dsf" to "dsf", "dff" to "dff",
    "mp3" to "mp3", "opus" to "opus", "ogg" to "ogg", "aac" to "aac",
)

/** Container truth from an unambiguous extension; never depth/rate/kbps. */
fun qualityBadgeFromExtension(pathOrUri: String?): QualityBadgeInfo? {
    val ext = pathOrUri?.substringBefore('?')?.substringAfterLast('.', "")
        ?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
    return UNAMBIGUOUS_EXTENSIONS[ext]?.let { qualityBadgeInfo(it) }
}

/** Badge for a list row: structured facts, then download badge, then container. */
fun Song.qualityBadge(): QualityBadgeInfo? =
    qualityBadgeInfo(audioCodec, audioBitDepth, audioSampleRateHz, audioKbps)
        ?: qualityBadgeFromDownloadFormat(downloadFormat)
        ?: qualityBadgeFromExtension(localPath ?: localUri)

/** Badge from decoder-measured truth for the Now Playing cover. */
fun qualityBadgeFromMeasured(
    mimeType: String?,
    bitDepth: Int?,
    sampleRateHz: Int?,
    kbps: Int?,
    container: String?,
): QualityBadgeInfo? {
    val codec = when {
        container.equals("DSF", true) || container.equals("DFF", true) -> "dsd"
        else -> when (normalizeCodec(mimeType)) {
            "flac" -> "flac"
            "alac", "mp4a-latm" -> if (mimeType?.contains("alac", true) == true) "alac" else "aac"
            "mpeg" -> "mp3"
            "opus" -> "opus"
            "vorbis" -> "ogg"
            "aac", "mp4a" -> "aac"
            "eac3-joc", "ac4" -> "dolby"
            "eac3" -> "eac3"
            "raw", "wav", "x-wav" -> "wav"
            else -> normalizeCodec(mimeType)
        }
    }
    return qualityBadgeInfo(codec, bitDepth, sampleRateHz, kbps)
}

@Composable
fun AudioQualityBadge(
    info: QualityBadgeInfo,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    val shape = RoundedCornerShape(size * 0.2f)
    val brush = when (info.style) {
        QualityBadgeStyle.GOLD -> Brush.linearGradient(
            listOf(Color(0xFFFFF3C4), Color(0xFFF0CD5E), Color(0xFFB8860B), Color(0xFFE9C860)),
        )
        QualityBadgeStyle.BLACK_GOLD -> Brush.linearGradient(
            listOf(Color(0xFF3D3520), Color(0xFF14110A), Color(0xFF000000)),
        )
        QualityBadgeStyle.PLATINUM -> Brush.linearGradient(
            listOf(Color(0xFFFFFFFF), Color(0xFFD9D9DE), Color(0xFF9A9AA2)),
        )
    }
    val titleColor = when (info.style) {
        QualityBadgeStyle.BLACK_GOLD -> Color(0xFFF2D06B)
        QualityBadgeStyle.GOLD -> Color(0xFF241A02)
        QualityBadgeStyle.PLATINUM -> Color(0xFF17171C)
    }
    val subtitleColor = when (info.style) {
        QualityBadgeStyle.BLACK_GOLD -> Color(0xFFE9C860)
        QualityBadgeStyle.GOLD -> Color(0xFF4A3505)
        QualityBadgeStyle.PLATINUM -> Color(0xFF3C3C44)
    }
    val borderColor = when (info.style) {
        QualityBadgeStyle.BLACK_GOLD -> Color(0xFFD4AF37)
        QualityBadgeStyle.GOLD -> Color(0xFFFFEDB0)
        QualityBadgeStyle.PLATINUM -> Color(0xFFFFFFFF)
    }
    val waveColor = when (info.style) {
        QualityBadgeStyle.BLACK_GOLD -> Color(0xFFD4AF37)
        else -> Color(0xFF14100A)
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(brush)
            .border(1.dp, borderColor, shape),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = size * 0.08f),
        ) {
            Text(
                text = info.title,
                color = titleColor,
                fontSize = (size.value * 0.23f).sp,
                fontWeight = FontWeight.Black,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = size * 0.04f)
                    .height((size.value * 0.07f).coerceAtLeast(2f).dp)
                    .clip(RoundedCornerShape(topStartPercent = 50, topEndPercent = 50))
                    .background(waveColor),
            )
            Text(
                text = info.subtitle,
                color = subtitleColor,
                fontSize = (size.value * 0.135f).sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 1.sp,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Cover-art badge for Now Playing: decoder-measured truth first
 * ([com.music.bitchord.data.NerdStats.current]), falling back to the
 * song's own factual fields for local/download rows before the decoder
 * configures. Online rows show nothing until measured — a source claim
 * never lights this badge.
 */
@Composable
fun CoverQualityBadge(
    song: Song,
    modifier: Modifier = Modifier,
    size: Dp = 54.dp,
) {
    val snapshot by com.music.bitchord.data.NerdStats.current.collectAsStateWithLifecycle()
    val info = snapshot?.let {
        qualityBadgeFromMeasured(
            mimeType = it.mimeType,
            bitDepth = it.bitDepth,
            sampleRateHz = it.sampleRateHz,
            kbps = it.bitrateKbps,
            container = it.container,
        )
    } ?: song.qualityBadge()
    if (info != null) {
        AudioQualityBadge(info, modifier = modifier, size = size)
    }
}
