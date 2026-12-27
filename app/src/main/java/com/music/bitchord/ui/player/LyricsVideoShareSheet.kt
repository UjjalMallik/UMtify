package com.music.bitchord.ui.player

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.music.bitchord.R
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.replay.ShareAction
import com.music.bitchord.ui.replay.loadBitmap
import dev.chrisbanes.haze.HazeState
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The lyrics-video sheet, organised top to bottom as the reader uses it:
 * a live 9:16 preview of the chosen theme beside the passage facts and the
 * Create / Save / Share actions, then the theme grid with a mini preview of
 * every theme. Video only — there is no image mode.
 */
@Composable
internal fun LyricsVideoShareSheet(
    hazeState: HazeState,
    request: LyricsShareRequest,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()

    var theme by remember(request) { mutableStateOf(LyricsVideoTheme.AMBIENT_BLUR) }
    var style by remember(request) { mutableStateOf(LyricsVideoStyle.DEFAULT) }
    var cover by remember(request) { mutableStateOf<Bitmap?>(null) }
    var progress by remember(request) { mutableStateOf<Float?>(null) }
    var videoFile by remember(request) { mutableStateOf<File?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    var saved by remember(request) { mutableStateOf(false) }
    var renderJob by remember(request) { mutableStateOf<Job?>(null) }
    val plan = remember(request) { LyricsVideoPlan.plan(request.lines) }

    LaunchedEffect(request) {
        cover = request.artworkUrl?.let { loadBitmap(context, it) }
    }
    DisposableEffect(request) {
        onDispose { renderJob?.cancel() }
    }

    PlayerDrawer(
        hazeState = hazeState,
        title = stringResource(R.string.lyrics_share_title),
        onDismiss = onDismiss,
        modifier = modifier,
        titleGap = 10.dp,
        // Opens near full-screen, expanded from the first frame: preview,
        // styles and themes are all in reach without dragging the sheet up
        // first, and the rest scrolls inside it.
        heightFraction = 0.96f,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── Preview + facts + actions ────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                VideoPreview(
                    theme = theme,
                    style = style,
                    request = request,
                    cover = cover,
                    durationMs = plan.durationMs,
                    modifier = Modifier
                        .width(172.dp)
                        .aspectRatio(9f / 16f),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = request.song.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Clip,
                    )
                    Text(
                        text = request.song.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.72f),
                        maxLines = 2,
                        overflow = TextOverflow.Clip,
                    )
                    Text(
                        text = stringResource(
                            R.string.lyrics_video_duration,
                            ((plan.durationMs + 500L) / 1_000L).toInt().coerceAtLeast(1),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(theme.accent),
                        fontWeight = FontWeight.SemiBold,
                    )
                    when {
                        plan.trimmed -> Text(
                            text = stringResource(R.string.lyrics_video_trimmed),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.72f),
                        )
                        !plan.timed -> Text(
                            text = stringResource(R.string.lyrics_video_untimed),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.72f),
                        )
                    }
                    Text(
                        text = theme.label + " · " +
                            stringResource(styleLabelRes(style)),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.9f),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    val activeProgress = progress
                    val created = videoFile
                    when {
                        activeProgress != null -> {
                            LinearProgressIndicator(
                                progress = { activeProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = Color(theme.accent),
                            )
                            Text(
                                text = stringResource(
                                    R.string.lyrics_video_rendering,
                                    (activeProgress * 100).toInt(),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.8f),
                            )
                            ShareAction(
                                label = stringResource(R.string.cancel),
                                icon = Icons.Rounded.Close,
                                accent = false,
                                enabled = true,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { renderJob?.cancel() },
                            )
                        }
                        created == null -> ShareAction(
                            label = stringResource(R.string.lyrics_video_create),
                            icon = Icons.Rounded.PlayArrow,
                            accent = true,
                            enabled = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                failed = false
                                saved = false
                                progress = 0f
                                val chosenTheme = theme
                                val chosenStyle = style
                                renderJob = scope.launch {
                                    try {
                                        val result = LyricsVideoRenderer.render(
                                            context, request, chosenTheme, chosenStyle,
                                        ) { progress = it }
                                        videoFile = result.file
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        failed = true
                                    } finally {
                                        progress = null
                                    }
                                }
                            },
                        )
                        else -> {
                            ShareAction(
                                label = stringResource(R.string.lyrics_video_save),
                                icon = Icons.Rounded.Download,
                                accent = false,
                                enabled = true,
                                modifier = Modifier.fillMaxWidth(),
                                saved = saved,
                                savedLabel = stringResource(R.string.saved_bang),
                                onClick = {
                                    scope.launch {
                                        saved = LyricsVideoRenderer.saveToGallery(
                                            context, created, request.song.title,
                                        )
                                    }
                                },
                            )
                            ShareAction(
                                label = stringResource(R.string.lyrics_video_share),
                                icon = Icons.Rounded.IosShare,
                                accent = true,
                                enabled = true,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        created,
                                    )
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "video/mp4"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(
                                        Intent.createChooser(
                                            intent,
                                            context.getString(R.string.lyrics_video_share),
                                        ),
                                    )
                                },
                            )
                        }
                    }
                    if (failed) {
                        Text(
                            text = stringResource(R.string.lyrics_video_no_audio),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            // ── Lyric style ──────────────────────────────────────────────
            Text(
                text = stringResource(R.string.lyrics_video_style),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier.padding(start = 2.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LyricsVideoStyle.entries.forEach { candidate ->
                    StyleChip(
                        style = candidate,
                        theme = theme,
                        selected = candidate == style,
                        onClick = {
                            if (candidate != style && progress == null) {
                                haptics.play(Haptic.Select)
                                style = candidate
                                // As with a theme change, the created file
                                // is the old style's video.
                                videoFile = null
                                saved = false
                                failed = false
                            }
                        },
                    )
                }
            }

            // ── Theme grid ───────────────────────────────────────────────
            Text(
                text = stringResource(R.string.lyrics_video_theme),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier.padding(start = 2.dp),
            )
            LyricsVideoTheme.entries.chunked(3).forEach { rowThemes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowThemes.forEach { candidate ->
                        ThemeTile(
                            theme = candidate,
                            cover = cover,
                            title = request.song.title,
                            artist = request.song.artist,
                            sampleLines = request.lines.take(2).map { it.text },
                            selected = candidate == theme,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                if (candidate != theme && progress == null) {
                                    haptics.play(Haptic.Select)
                                    theme = candidate
                                    // The created file is the old theme's
                                    // video; it must not be saved or shared
                                    // as if it were the new one.
                                    videoFile = null
                                    saved = false
                                    failed = false
                                }
                            },
                        )
                    }
                    repeat(3 - rowThemes.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** The string naming a lyric style, for the facts column and the chips. */
private fun styleLabelRes(style: LyricsVideoStyle): Int = when (style) {
    LyricsVideoStyle.MULTICOLOR_KARAOKE -> R.string.lyrics_video_style_multicolor
    LyricsVideoStyle.ELEGANT_SERIF -> R.string.lyrics_video_style_serif
    LyricsVideoStyle.BOLD_POSTER -> R.string.lyrics_video_style_poster
    LyricsVideoStyle.SOFT_GLOW -> R.string.lyrics_video_style_glow
    LyricsVideoStyle.UNDERLINE_SWEEP -> R.string.lyrics_video_style_underline
}

/**
 * The preview's sung line in the chosen style, part-sung so the sweep reads
 * at a glance: multicolor words in the player's palette, an accent sweep
 * for serif and glow, a poster highlight, an accent underline. The rest of
 * the line stays soft neutral, as it does in the video.
 */
private fun styledPreviewLine(
    style: LyricsVideoStyle,
    theme: LyricsVideoTheme,
    text: String,
    lineStartMs: Long,
) = buildAnnotatedString {
    val neutral = Color(theme.text).copy(alpha = 0.55f)
    val accent = Color(theme.accent)
    val shown = if (style == LyricsVideoStyle.BOLD_POSTER) text.uppercase() else text
    val sungChars = (shown.length * 0.62f).toInt().coerceAtLeast(1)
    if (style == LyricsVideoStyle.MULTICOLOR_KARAOKE) {
        var wordIndex = 0
        var cursor = 0
        for (match in Regex("\\S+|\\s+").findAll(shown)) {
            val token = match.value
            if (token.isBlank()) {
                append(token)
            } else {
                val sung = cursor < sungChars
                withStyle(
                    SpanStyle(
                        color = if (sung) {
                            Color(lyricsVideoWordColor(lineStartMs, wordIndex))
                        } else {
                            neutral
                        },
                    ),
                ) { append(token) }
                wordIndex++
            }
            cursor += token.length
        }
        return@buildAnnotatedString
    }
    val sungStyle = when (style) {
        LyricsVideoStyle.BOLD_POSTER -> SpanStyle(
            color = Color(theme.bottom),
            background = accent,
        )
        LyricsVideoStyle.SOFT_GLOW -> SpanStyle(
            color = accent,
            shadow = Shadow(color = accent.copy(alpha = 0.75f), blurRadius = 12f),
        )
        LyricsVideoStyle.UNDERLINE_SWEEP -> SpanStyle(
            color = Color(theme.text),
            textDecoration = TextDecoration.Underline,
        )
        else -> SpanStyle(color = accent)
    }
    withStyle(sungStyle) { append(shown.take(sungChars)) }
    withStyle(SpanStyle(color = neutral)) { append(shown.drop(sungChars)) }
}

/** One lyric style in the picker: the style itself, on the chosen theme. */
@Composable
private fun StyleChip(
    style: LyricsVideoStyle,
    theme: LyricsVideoTheme,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(96.dp)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(theme.top), Color(theme.mid), Color(theme.bottom),
                        ),
                    ),
                )
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) {
                        Color(theme.accent)
                    } else {
                        Color.White.copy(alpha = 0.14f)
                    },
                    shape = RoundedCornerShape(14.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = styledPreviewLine(style, theme, "Aa lyric", 0L),
                    fontSize = 15.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = if (style == LyricsVideoStyle.ELEGANT_SERIF) {
                        FontFamily.Serif
                    } else {
                        FontFamily.Default
                    },
                    fontStyle = if (style == LyricsVideoStyle.ELEGANT_SERIF) {
                        FontStyle.Italic
                    } else {
                        FontStyle.Normal
                    },
                    maxLines = 1,
                )
                if (style == LyricsVideoStyle.MULTICOLOR_KARAOKE) {
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        LYRICS_VIDEO_VIVID_PALETTE.forEach { color ->
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(Color(color)),
                            )
                        }
                    }
                }
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color(theme.accent)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color.Black.copy(alpha = 0.8f),
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
        Text(
            text = stringResource(styleLabelRes(style)),
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The elegant inner border frame every theme wears in the video — a
 * gradient outer hairline just inside the edges, a quieter inner
 * hairline, and a small accent diamond on each corner — mirrored in the
 * preview and the tiles so the miniature is the frame in small. Drawn
 * over the artwork but inside the content padding, so it never crosses
 * a lyric.
 */
@Composable
private fun InnerBorderFrame(
    theme: LyricsVideoTheme,
    modifier: Modifier = Modifier,
    inset: Dp = 5.dp,
    cornerRadius: Dp = 13.dp,
    diamond: Dp = 5.dp,
) {
    Box(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(inset)
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(theme.accent).copy(alpha = 0.8f),
                            Color(theme.secondary).copy(alpha = 0.45f),
                            Color(theme.accent).copy(alpha = 0.8f),
                        ),
                    ),
                    shape = RoundedCornerShape(cornerRadius),
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(inset + 3.dp)
                .border(
                    width = 0.75.dp,
                    color = Color(theme.text).copy(alpha = 0.28f),
                    shape = RoundedCornerShape(cornerRadius - 3.dp),
                ),
        )
        // Corner diamonds sitting on the outer hairline.
        listOf(
            Alignment.TopStart, Alignment.TopEnd,
            Alignment.BottomStart, Alignment.BottomEnd,
        ).forEach { corner ->
            Box(
                modifier = Modifier
                    .align(corner)
                    .offset(
                        x = if (corner == Alignment.TopStart ||
                            corner == Alignment.BottomStart
                        ) {
                            inset - diamond / 2
                        } else {
                            diamond / 2 - inset
                        },
                        y = if (corner == Alignment.TopStart ||
                            corner == Alignment.TopEnd
                        ) {
                            inset - diamond / 2
                        } else {
                            diamond / 2 - inset
                        },
                    )
                    .size(diamond)
                    .rotate(45f)
                    .background(Color(theme.accent).copy(alpha = 0.9f)),
            )
        }
    }
}

/** Elapsed/total label for the preview seekbar, as the video draws it. */
private fun previewTimeLabel(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1_000L).toInt()
    return "%d:%02d".format(Locale.ROOT, totalSeconds / 60, totalSeconds % 60)
}

/**
 * The video's seekbar in miniature: halo bed, gradient fill, glowing
 * thumb with a bright core, and — in the large preview — the elapsed
 * and total labels under the track ends. Part-sung, like the preview
 * line, so the fill and thumb read at a glance.
 */
@Composable
private fun PreviewSeekbar(
    theme: LyricsVideoTheme,
    fraction: Float,
    durationMs: Long?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val trackHeight = if (compact) 3.dp else 4.dp
    val thumb = if (compact) 7.dp else 10.dp
    Column(modifier = modifier.fillMaxWidth()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 11.dp else 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val thumbX = maxWidth * fraction.coerceIn(0f, 1f) - thumb / 2
            // Halo bed under the whole track.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight + 4.dp)
                    .clip(CircleShape)
                    .background(Color(theme.accent).copy(alpha = 0.14f)),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .clip(CircleShape)
                    .background(Color(theme.text).copy(alpha = 0.24f)),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(trackHeight)
                    .clip(CircleShape)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color(theme.secondary), Color(theme.accent),
                            ),
                        ),
                    ),
            )
            // Glowing thumb: halo, accent ring, bright core.
            Box(
                modifier = Modifier
                    .offset(x = thumbX - thumb / 2)
                    .size(thumb * 2)
                    .clip(CircleShape)
                    .background(Color(theme.accent).copy(alpha = 0.3f)),
            )
            Box(
                modifier = Modifier
                    .offset(x = thumbX)
                    .size(thumb)
                    .clip(CircleShape)
                    .background(Color(theme.accent)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(thumb * 0.38f)
                        .clip(CircleShape)
                        .background(Color(theme.text)),
                )
            }
        }
        if (!compact && durationMs != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = previewTimeLabel((durationMs * fraction).toLong()),
                    fontSize = 8.sp,
                    lineHeight = 10.sp,
                    color = Color(theme.text).copy(alpha = 0.75f),
                )
                Text(
                    text = previewTimeLabel(durationMs),
                    fontSize = 8.sp,
                    lineHeight = 10.sp,
                    color = Color(theme.text).copy(alpha = 0.75f),
                )
            }
        }
    }
}

/** The cover thumb shared by the preview header and the tile miniature. */
@Composable
private fun CoverThumb(
    theme: LyricsVideoTheme,
    cover: Bitmap?,
    size: Dp,
    radius: Dp,
) {
    if (cover != null) {
        Image(
            bitmap = cover.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(radius))
                .border(
                    1.dp,
                    Color(theme.accent).copy(alpha = 0.55f),
                    RoundedCornerShape(radius),
                ),
        )
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(radius))
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(theme.mid), Color(theme.bottom)),
                    ),
                )
                .border(
                    1.dp,
                    Color(theme.accent).copy(alpha = 0.55f),
                    RoundedCornerShape(radius),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(size * 0.3f)
                    .clip(CircleShape)
                    .background(Color(theme.accent)),
            )
        }
    }
}

/**
 * The live 9:16 preview, composed as the full frame is: cover wash
 * under the theme veil, a compact header (cover left, title and artist
 * beside it), the passage owning the tall viewport below with its first
 * line in the chosen style, the seekbar with its thumb and time labels,
 * the UMtify footer, and the double inner border frame over it all.
 * Nothing is drawn across the lyrics — the editorial theme's old rules
 * are gone from the artwork, as they are from the video.
 */
@Composable
private fun VideoPreview(
    theme: LyricsVideoTheme,
    style: LyricsVideoStyle,
    request: LyricsShareRequest,
    cover: Bitmap?,
    durationMs: Long,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(18.dp)),
    ) {
        ThemeArtwork(theme = theme, modifier = Modifier.fillMaxSize())
        val coverBitmap = cover
        if (coverBitmap != null) {
            Image(
                bitmap = coverBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.3f,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(theme.top).copy(alpha = 0.45f),
                                Color(theme.mid).copy(alpha = 0.38f),
                                Color(theme.bottom).copy(alpha = 0.62f),
                            ),
                        ),
                    ),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 15.dp, vertical = 14.dp),
        ) {
            // ── Header: cover left, title and artist beside it ──────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                CoverThumb(theme = theme, cover = coverBitmap, size = 46.dp, radius = 10.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = request.song.title,
                        fontSize = 12.5.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(theme.text),
                        maxLines = 2,
                        overflow = TextOverflow.Clip,
                    )
                    Text(
                        text = request.song.artist,
                        fontSize = 9.5.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(theme.accent).copy(alpha = 0.92f),
                        maxLines = 2,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            // ── Lyric viewport: the passage owns the tall middle ────────
            val align = if (theme.leftAligned) TextAlign.Start else TextAlign.Center
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .then(
                        if (theme.glassPanel) {
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.Black.copy(alpha = 0.26f))
                                .border(
                                    1.dp,
                                    Color(theme.accent).copy(alpha = 0.32f),
                                    RoundedCornerShape(14.dp),
                                )
                                .padding(horizontal = 10.dp, vertical = 12.dp)
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = if (theme.leftAligned) {
                    Alignment.CenterStart
                } else {
                    Alignment.Center
                },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = if (theme.leftAligned) {
                        Alignment.Start
                    } else {
                        Alignment.CenterHorizontally
                    },
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    request.lines.take(4).forEachIndexed { index, line ->
                        if (index == 0) {
                            Text(
                                text = styledPreviewLine(
                                    style, theme, line.text, line.startMs ?: 0L,
                                ),
                                fontSize = 16.5.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.ExtraBold,
                                fontFamily = if (style == LyricsVideoStyle.ELEGANT_SERIF) {
                                    FontFamily.Serif
                                } else {
                                    FontFamily.Default
                                },
                                fontStyle = if (style == LyricsVideoStyle.ELEGANT_SERIF) {
                                    FontStyle.Italic
                                } else {
                                    FontStyle.Normal
                                },
                                letterSpacing = (theme.letterSpacing * 14).sp,
                                textAlign = align,
                                maxLines = 3,
                                overflow = TextOverflow.Clip,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Text(
                                text = line.text,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(theme.text).copy(alpha = 0.52f),
                                textAlign = align,
                                maxLines = 2,
                                overflow = TextOverflow.Clip,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            PreviewSeekbar(
                theme = theme,
                fraction = 0.62f,
                durationMs = durationMs,
            )
            Spacer(Modifier.height(7.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Color(theme.accent)),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "UMtify",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                    color = Color(theme.text),
                )
            }
        }
        InnerBorderFrame(theme = theme)
    }
}

/**
 * One theme in the grid: a gorgeous miniature of the real composition,
 * not flat bars — cover wash, header with cover thumb and the song's own
 * title and artist, the passage's first lines in the theme's colours,
 * the seekbar, the UMtify footer and the double inner border frame, all
 * at tile scale so the tile is the video in small.
 */
@Composable
private fun ThemeTile(
    theme: LyricsVideoTheme,
    cover: Bitmap?,
    title: String,
    artist: String,
    sampleLines: List<String>,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier.clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(152.dp)
                .clip(RoundedCornerShape(14.dp))
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) {
                        Color(theme.accent)
                    } else {
                        Color.White.copy(alpha = 0.16f)
                    },
                    shape = RoundedCornerShape(14.dp),
                ),
        ) {
            ThemeArtwork(theme = theme, modifier = Modifier.fillMaxSize())
            if (cover != null) {
                Image(
                    bitmap = cover.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.24f,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color(theme.top).copy(alpha = 0.5f),
                                    Color(theme.bottom).copy(alpha = 0.66f),
                                ),
                            ),
                        ),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 11.dp, vertical = 10.dp),
            ) {
                // Header miniature: cover thumb, title, artist.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CoverThumb(theme = theme, cover = cover, size = 27.dp, radius = 7.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            fontSize = 8.5.sp,
                            lineHeight = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(theme.text),
                            maxLines = 2,
                            overflow = TextOverflow.Clip,
                        )
                        Text(
                            text = artist,
                            fontSize = 7.sp,
                            lineHeight = 8.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(theme.accent).copy(alpha = 0.92f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(9.dp))
                // The passage in the theme's colours, owning the middle.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .then(
                            if (theme.glassPanel) {
                                Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(Color.Black.copy(alpha = 0.26f))
                                    .border(
                                        0.75.dp,
                                        Color(theme.accent).copy(alpha = 0.32f),
                                        RoundedCornerShape(9.dp),
                                    )
                                    .padding(horizontal = 6.dp, vertical = 7.dp)
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = if (theme.leftAligned) {
                        Alignment.CenterStart
                    } else {
                        Alignment.Center
                    },
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (theme.leftAligned) {
                            Alignment.Start
                        } else {
                            Alignment.CenterHorizontally
                        },
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        sampleLines.forEachIndexed { index, line ->
                            Text(
                                text = line,
                                fontSize = if (index == 0) 9.5.sp else 8.5.sp,
                                lineHeight = if (index == 0) 12.sp else 10.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (theme.letterSpacing * 8).sp,
                                color = if (index == 0) {
                                    Color(theme.accent)
                                } else {
                                    Color(theme.text).copy(alpha = 0.58f)
                                },
                                textAlign = if (theme.leftAligned) {
                                    TextAlign.Start
                                } else {
                                    TextAlign.Center
                                },
                                maxLines = if (index == 0) 3 else 2,
                                overflow = TextOverflow.Clip,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(7.dp))
                PreviewSeekbar(
                    theme = theme,
                    fraction = 0.62f,
                    durationMs = null,
                    compact = true,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(Color(theme.accent)),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = "UMtify",
                        fontSize = 7.sp,
                        lineHeight = 8.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        color = Color(theme.text),
                    )
                }
            }
            InnerBorderFrame(
                theme = theme,
                inset = 4.dp,
                cornerRadius = 10.dp,
                diamond = 4.dp,
            )
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color(theme.accent)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color.Black.copy(alpha = 0.8f),
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
        }
        Text(
            text = theme.label,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A theme's background in miniature — the same palette and decoration the
 * renderer draws at full size, simplified to what reads at tile scale.
 */
@Composable
private fun ThemeArtwork(theme: LyricsVideoTheme, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val canvasW = size.width
        val canvasH = size.height
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(theme.top), Color(theme.mid), Color(theme.bottom)),
            ),
        )
        drawCircle(
            color = Color(theme.glow).copy(alpha = 0.4f),
            radius = canvasW * 0.72f,
            center = Offset(canvasW / 2f, canvasH * 0.36f),
        )
        when (theme.decoration) {
            LyricsVideoDecoration.COVER_BLUR,
            LyricsVideoDecoration.GLASS_PANEL,
            -> {
                // A soft panel wash behind the lyric viewport only; the
                // border frame is drawn by the composition, and no
                // stroke crosses the cover or the words.
                drawRoundRect(
                    color = Color(theme.accent).copy(alpha = 0.1f),
                    topLeft = Offset(canvasW * 0.07f, canvasH * 0.3f),
                    size = Size(canvasW * 0.86f, canvasH * 0.48f),
                    cornerRadius = CornerRadius(canvasW * 0.08f, canvasW * 0.08f),
                )
                drawCircle(
                    color = Color(theme.secondary).copy(alpha = 0.22f),
                    radius = canvasW * 0.42f,
                    center = Offset(canvasW * 0.82f, canvasH * 0.14f),
                )
            }
            LyricsVideoDecoration.MINIMAL_RULES -> {
                for (row in 0..3) {
                    for (col in 0..4) {
                        drawCircle(
                            color = Color(theme.text).copy(alpha = 0.22f),
                            radius = 1.6f,
                            center = Offset(
                                canvasW * (0.16f + col * 0.17f),
                                canvasH * (0.24f + row * 0.17f),
                            ),
                        )
                    }
                }
            }
            LyricsVideoDecoration.AURORA_RIBBONS -> {
                for (band in 0..2) {
                    drawCircle(
                        color = Color(if (band == 1) theme.secondary else theme.accent)
                            .copy(alpha = 0.2f),
                        radius = canvasW * 0.62f,
                        center = Offset(
                            canvasW * (0.24f + band * 0.27f),
                            canvasH * (0.18f + band * 0.13f),
                        ),
                    )
                }
            }
            LyricsVideoDecoration.NEON_GRID -> {
                val horizon = canvasH * 0.88f
                drawLine(
                    color = Color(theme.accent).copy(alpha = 0.85f),
                    start = Offset(0f, horizon),
                    end = Offset(canvasW, horizon),
                    strokeWidth = 1.6f,
                )
                for (i in -3..3) {
                    drawLine(
                        color = Color(theme.secondary).copy(alpha = 0.5f),
                        start = Offset(canvasW / 2f + i * canvasW * 0.05f, horizon),
                        end = Offset(canvasW / 2f + i * canvasW * 0.24f, canvasH),
                        strokeWidth = 1.2f,
                    )
                }
            }
            LyricsVideoDecoration.SUNSET_SUN -> {
                drawCircle(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(theme.accent).copy(alpha = 0.55f),
                            Color(theme.secondary).copy(alpha = 0.55f),
                        ),
                    ),
                    radius = canvasW * 0.3f,
                    center = Offset(canvasW / 2f, canvasH * 0.34f),
                )
            }
            LyricsVideoDecoration.OCEAN_WAVES -> {
                for (layer in 0..2) {
                    drawArc(
                        color = Color(if (layer == 0) theme.accent else theme.secondary)
                            .copy(alpha = 0.35f + layer * 0.16f),
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = Offset(-canvasW * 0.2f, canvasH * (0.8f + layer * 0.07f)),
                        size = Size(canvasW * 1.4f, canvasH * 0.3f),
                        style = Stroke(width = 2.4f),
                    )
                }
            }
            LyricsVideoDecoration.ROSE_PETALS -> {
                for (i in 0 until 9) {
                    drawOval(
                        color = Color(if (i % 2 == 0) theme.accent else theme.secondary)
                            .copy(alpha = 0.4f),
                        topLeft = Offset(
                            canvasW * ((i * 37 % 84) / 100f),
                            canvasH * ((i * 53 % 78) / 100f),
                        ),
                        size = Size(canvasW * 0.17f, canvasW * 0.09f),
                    )
                }
            }
            LyricsVideoDecoration.EDITORIAL_RULES -> {
                // No rules: the old vertical line sat exactly where the
                // left-aligned passage starts and crossed every lyric,
                // in the preview and the tile alike. Editorial dress is
                // the left-aligned type, the wide tracking and a quiet
                // folio diamond in the header corner, clear of the words.
                val cx = canvasW * 0.88f
                val cy = canvasH * 0.055f
                val r = canvasW * 0.028f
                drawLine(
                    color = Color(theme.accent).copy(alpha = 0.55f),
                    start = Offset(cx, cy - r), end = Offset(cx + r, cy),
                    strokeWidth = 1.4f,
                )
                drawLine(
                    color = Color(theme.accent).copy(alpha = 0.55f),
                    start = Offset(cx + r, cy), end = Offset(cx, cy + r),
                    strokeWidth = 1.4f,
                )
                drawLine(
                    color = Color(theme.accent).copy(alpha = 0.55f),
                    start = Offset(cx, cy + r), end = Offset(cx - r, cy),
                    strokeWidth = 1.4f,
                )
                drawLine(
                    color = Color(theme.accent).copy(alpha = 0.55f),
                    start = Offset(cx - r, cy), end = Offset(cx, cy - r),
                    strokeWidth = 1.4f,
                )
            }
            LyricsVideoDecoration.STARFIELD -> {
                for (i in 0 until 42) {
                    drawCircle(
                        color = Color(if (i % 8 == 0) theme.secondary else theme.text)
                            .copy(alpha = 0.55f + (i % 5) * 0.09f),
                        radius = if (i % 10 == 0) 2f else 1.2f,
                        center = Offset(
                            canvasW * ((i * 41 % 96) / 100f),
                            canvasH * ((i * 61 % 94) / 100f),
                        ),
                    )
                }
            }
            LyricsVideoDecoration.MIST_LAYERS -> {
                for (layer in 0..2) {
                    drawOval(
                        color = Color(theme.accent).copy(alpha = 0.16f + layer * 0.05f),
                        topLeft = Offset(
                            canvasW * (0.02f + layer * 0.14f),
                            canvasH * (0.3f + layer * 0.2f),
                        ),
                        size = Size(canvasW * 0.86f, canvasH * 0.24f),
                    )
                }
            }
            LyricsVideoDecoration.STAGE_BEAMS -> {
                drawLine(
                    color = Color(theme.accent).copy(alpha = 0.3f),
                    start = Offset(canvasW * 0.08f, 0f),
                    end = Offset(canvasW * 0.42f, canvasH * 0.9f),
                    strokeWidth = canvasW * 0.1f,
                )
                drawLine(
                    color = Color(theme.secondary).copy(alpha = 0.26f),
                    start = Offset(canvasW * 0.92f, 0f),
                    end = Offset(canvasW * 0.6f, canvasH * 0.9f),
                    strokeWidth = canvasW * 0.1f,
                )
            }
        }
    }
}
