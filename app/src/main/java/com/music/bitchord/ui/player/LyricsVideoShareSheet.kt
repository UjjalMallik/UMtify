package com.music.bitchord.ui.player

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
                    request = request,
                    cover = cover,
                    modifier = Modifier
                        .width(148.dp)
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
                        text = theme.label,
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
                                renderJob = scope.launch {
                                    try {
                                        val result = LyricsVideoRenderer.render(
                                            context, request, chosenTheme,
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

/** The live 9:16 preview: theme art, header, first lines, UMtify footer. */
@Composable
private fun VideoPreview(
    theme: LyricsVideoTheme,
    request: LyricsShareRequest,
    cover: Bitmap?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(18.dp)),
    ) {
        ThemeArtwork(theme = theme, modifier = Modifier.fillMaxSize())
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val coverBitmap = cover
                if (coverBitmap != null) {
                    Image(
                        bitmap = coverBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.14f)),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = request.song.title,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(theme.text),
                        maxLines = 2,
                        overflow = TextOverflow.Clip,
                    )
                    Text(
                        text = request.song.artist,
                        fontSize = 9.sp,
                        lineHeight = 11.sp,
                        color = Color(theme.text).copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .width(34.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(Color(theme.accent)),
            )
            Spacer(Modifier.weight(1f))
            val align = if (theme.leftAligned) TextAlign.Start else TextAlign.Center
            request.lines.take(3).forEachIndexed { index, line ->
                Text(
                    text = line.text,
                    fontSize = if (index == 0) 15.sp else 12.sp,
                    lineHeight = if (index == 0) 19.sp else 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (theme.letterSpacing * 14).sp,
                    color = if (index == 0) {
                        Color(theme.accent)
                    } else {
                        Color(theme.text).copy(alpha = 0.62f)
                    },
                    textAlign = align,
                    maxLines = 3,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(5.dp))
            }
            Spacer(Modifier.weight(1f))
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
    }
}

/** One theme in the grid: mini artwork, sample lines, name, selected ring. */
@Composable
private fun ThemeTile(
    theme: LyricsVideoTheme,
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
                .height(96.dp)
                .clip(RoundedCornerShape(14.dp))
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) {
                        Color(theme.accent)
                    } else {
                        Color.White.copy(alpha = 0.14f)
                    },
                    shape = RoundedCornerShape(14.dp),
                ),
        ) {
            ThemeArtwork(theme = theme, modifier = Modifier.fillMaxSize())
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = if (theme.leftAligned) {
                    Alignment.Start
                } else {
                    Alignment.CenterHorizontally
                },
            ) {
                listOf(0.82f, 0.58f, 0.7f).forEachIndexed { index, widthFraction ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(widthFraction)
                            .height(if (index == 0) 7.dp else 5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(
                                if (index == 0) {
                                    Color(theme.accent)
                                } else {
                                    Color(theme.text).copy(alpha = 0.55f)
                                },
                            ),
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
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
                colors = listOf(Color(theme.top), Color(theme.bottom)),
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
            -> drawRoundRect(
                color = Color(theme.accent).copy(alpha = 0.55f),
                topLeft = Offset(canvasW * 0.09f, canvasH * 0.2f),
                size = Size(canvasW * 0.82f, canvasH * 0.62f),
                cornerRadius = CornerRadius(canvasW * 0.08f, canvasW * 0.08f),
                style = Stroke(width = 1.5f),
            )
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
                val horizon = canvasH * 0.8f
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
                        colors = listOf(Color(theme.accent), Color(theme.secondary)),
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
                        topLeft = Offset(-canvasW * 0.2f, canvasH * (0.66f + layer * 0.1f)),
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
                drawLine(
                    color = Color(theme.accent).copy(alpha = 0.9f),
                    start = Offset(canvasW * 0.13f, canvasH * 0.18f),
                    end = Offset(canvasW * 0.13f, canvasH * 0.86f),
                    strokeWidth = 2.4f,
                )
                drawLine(
                    color = Color(theme.text).copy(alpha = 0.3f),
                    start = Offset(canvasW * 0.13f, canvasH * 0.18f),
                    end = Offset(canvasW * 0.88f, canvasH * 0.18f),
                    strokeWidth = 1.2f,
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
                    color = Color(theme.accent).copy(alpha = 0.55f),
                    start = Offset(canvasW * 0.08f, 0f),
                    end = Offset(canvasW * 0.42f, canvasH * 0.9f),
                    strokeWidth = canvasW * 0.13f,
                )
                drawLine(
                    color = Color(theme.secondary).copy(alpha = 0.45f),
                    start = Offset(canvasW * 0.92f, 0f),
                    end = Offset(canvasW * 0.6f, canvasH * 0.9f),
                    strokeWidth = canvasW * 0.13f,
                )
            }
        }
    }
}
