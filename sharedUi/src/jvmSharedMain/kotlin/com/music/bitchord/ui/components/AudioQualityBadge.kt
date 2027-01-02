package com.music.bitchord.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.badge_dolby_atmos
import com.music.bitchord.sharedui.resources.badge_hires_audio
import org.jetbrains.compose.resources.painterResource
import com.music.bitchord.data.model.Song

/**
 * "Type Only" audio-quality badge: no box or chip, just a vertical accent
 * bar beside stacked type — bold format over a letter-spaced spec. Gold for
 * lossless, gold bar with white type for Dolby/DSD, silver for lossy. An
 * original design; it never uses the JAS Hi-Res Audio logo.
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

/** Which artwork renders the badge: the user's glossy supplied badges for
 * genuine Hi-Res and Dolby Atmos, Type Only for everything else. */
enum class QualityBadgeKind { TYPE_ONLY, HI_RES, DOLBY_ATMOS }

data class QualityBadgeInfo(
    val title: String,
    val subtitle: String,
    val style: QualityBadgeStyle,
    val kind: QualityBadgeKind = QualityBadgeKind.TYPE_ONLY,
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
            QualityBadgeInfo("Dolby", "ATMOS", QualityBadgeStyle.BLACK_GOLD, QualityBadgeKind.DOLBY_ATMOS)
        c in setOf("dsf", "dff", "dsd") ->
            QualityBadgeInfo(
                "DSD",
                // DSD64 is 64 x 44.1 kHz (2.8224 MHz); the multiple itself
                // is the label. Snap to a real DSD rate (44.1k or 48k
                // family) so an odd rate never invents a DSD number.
                sampleRateHz?.let { rate ->
                    listOf(64, 128, 256, 512).firstOrNull { multiple ->
                        rate == 44_100 * multiple || rate == 48_000 * multiple
                    }?.let { "DSD$it" }
                } ?: "AUDIO",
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
                        // Show the spec that actually qualifies as Hi-Res:
                        // depth only past 16-bit, else the sample rate
                        // (16-bit/96 kHz reads "FLAC 96K", not "FLAC 16").
                        depth?.takeIf { it > 16 }?.toString() ?: rate?.let(::rateLabel),
                    ).joinToString(" ").ifBlank { "AUDIO" },
                    QualityBadgeStyle.GOLD,
                    QualityBadgeKind.HI_RES,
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
        "DOLBY" in upper && "ATMOS" in upper -> "dolby"
        "DOLBY" in upper -> "eac3"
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

/**
 * Type Only badge. [size] is the old square badge's footprint and only
 * scales the type: list rows pass 40.dp (12sp format), covers 48-54.dp
 * (about 17-19sp). [onArtwork] switches to white format type with a strong
 * shadow over a soft borderless dark fade, so it stays readable on light
 * cover art without a visible box.
 */
@Composable
fun AudioQualityBadge(
    info: QualityBadgeInfo,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    onArtwork: Boolean = false,
) {
    if (info.kind != QualityBadgeKind.TYPE_ONLY) {
        // Supplied glossy artwork, aspect preserved: Hi-Res is near-square,
        // Dolby Atmos is wide, so it is sized by a shorter height to keep a
        // similar footprint. Small on the cover, smaller in list rows.
        val badgeHeight = when (info.kind) {
            QualityBadgeKind.HI_RES -> if (onArtwork) size * 0.82f else size * 0.85f
            else -> if (onArtwork) size * 0.56f else size * 0.55f
        }
        Image(
            painter = painterResource(
                if (info.kind == QualityBadgeKind.HI_RES) {
                    Res.drawable.badge_hires_audio
                } else {
                    Res.drawable.badge_dolby_atmos
                },
            ),
            contentDescription = "${info.title} ${info.subtitle}",
            modifier = modifier.height(badgeHeight).aspectRatio(
                if (info.kind == QualityBadgeKind.HI_RES) 512f / 484f else 640f / 250f,
            ),
        )
        return
    }
    val barColor = when (info.style) {
        QualityBadgeStyle.PLATINUM -> Color(0xFFCFD4DA)
        else -> Color(0xFFF3C95C)
    }
    val formatColor = when {
        onArtwork || info.style == QualityBadgeStyle.BLACK_GOLD -> Color.White
        info.style == QualityBadgeStyle.GOLD -> Color(0xFFF3C95C)
        else -> Color(0xFFEEF2F6)
    }
    val specColor = when (info.style) {
        QualityBadgeStyle.GOLD -> if (onArtwork) Color(0xFFFFD98A) else Color(0xFFC9B18C)
        QualityBadgeStyle.BLACK_GOLD -> Color(0xFFE9C860)
        QualityBadgeStyle.PLATINUM -> if (onArtwork) Color(0xFFDFE5EC) else Color(0xFFAEB6BF)
    }
    val formatSize = (size.value * if (onArtwork) 0.35f else 0.30f).sp
    val specSize = (size.value * 0.17f).sp
    val shadow = if (onArtwork) {
        Shadow(color = Color.Black.copy(alpha = 0.65f), offset = Offset(0f, 2f), blurRadius = 8f)
    } else {
        null
    }
    val scrim = if (onArtwork) {
        Modifier.drawBehind {
            drawRect(
                Brush.radialGradient(
                    colors = listOf(Color.Black.copy(alpha = 0.38f), Color.Transparent),
                    center = center,
                    radius = maxOf(this.size.width, this.size.height) * 0.72f,
                ),
            )
        }
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .clearAndSetSemantics {
                contentDescription = "${info.title} ${info.subtitle}"
            }
            .then(scrim)
            .padding(
                horizontal = if (onArtwork) 8.dp else 0.dp,
                vertical = if (onArtwork) 5.dp else 0.dp,
            ),
    ) {
        Row(Modifier.height(IntrinsicSize.Min).widthIn(max = size * 2.1f)) {
            Box(
                Modifier
                    .width(if (onArtwork && size >= 48.dp) 4.dp else 3.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(percent = 50))
                    .background(barColor),
            )
            Spacer(Modifier.width(if (onArtwork) 8.dp else 7.dp))
            Column {
                Text(
                    text = info.title,
                    style = TextStyle(
                        color = formatColor,
                        fontSize = formatSize,
                        fontWeight = FontWeight.Black,
                        lineHeight = formatSize * 1.05f,
                        letterSpacing = 0.5.sp,
                        shadow = shadow,
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = info.subtitle,
                    style = TextStyle(
                        color = specColor,
                        fontSize = specSize,
                        fontWeight = FontWeight.Bold,
                        lineHeight = specSize * 1.15f,
                        letterSpacing = 2.sp,
                        shadow = shadow,
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
        AudioQualityBadge(info, modifier = modifier, size = size, onArtwork = true)
    }
}
