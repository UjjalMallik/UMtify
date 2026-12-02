package com.music.bitchord.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.model.LikeStatus
import com.music.bitchord.model.Song
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
fun CustomPlayerInterfaceLayout(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: PlaybackPosition,
    durationMs: Long,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable () -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (style) {
        PlayerInterfaceStyle.UMTIFY_DEFAULT -> Unit
        PlayerInterfaceStyle.ARCH_DROP -> ArchDropPlayerLayout(
            colors = colors,
            song = song,
            isPlaying = isPlaying,
            isLoading = isLoading,
            position = position,
            durationMs = durationMs,
            likeStatus = likeStatus,
            artwork = artwork,
            qualityPill = qualityPill,
            lyricsPreview = lyricsPreview,
            seekbar = seekbar,
            volumeBar = volumeBar,
            playerActions = playerActions,
            onToggleLike = onToggleLike,
            onShare = onShare,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            modifier = modifier,
        )
        PlayerInterfaceStyle.VINYL_SLEEVE -> VinylSleevePlayerLayout(
            colors = colors,
            song = song,
            isPlaying = isPlaying,
            isLoading = isLoading,
            position = position,
            durationMs = durationMs,
            likeStatus = likeStatus,
            artwork = artwork,
            qualityPill = qualityPill,
            lyricsPreview = lyricsPreview,
            seekbar = seekbar,
            volumeBar = volumeBar,
            playerActions = playerActions,
            onToggleLike = onToggleLike,
            onShare = onShare,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            modifier = modifier,
        )
        PlayerInterfaceStyle.NEUMORPHIC_HALO -> NeumorphicHaloPlayerLayout(
            colors = colors,
            song = song,
            isPlaying = isPlaying,
            isLoading = isLoading,
            position = position,
            durationMs = durationMs,
            likeStatus = likeStatus,
            artwork = artwork,
            qualityPill = qualityPill,
            lyricsPreview = lyricsPreview,
            seekbar = seekbar,
            volumeBar = volumeBar,
            playerActions = playerActions,
            onToggleLike = onToggleLike,
            onShare = onShare,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            onSeekFraction = onSeekFraction,
            modifier = modifier,
        )
        PlayerInterfaceStyle.TEARDROP_CARD -> TeardropCardPlayerLayout(
            colors = colors,
            song = song,
            isPlaying = isPlaying,
            isLoading = isLoading,
            position = position,
            durationMs = durationMs,
            likeStatus = likeStatus,
            artwork = artwork,
            qualityPill = qualityPill,
            lyricsPreview = lyricsPreview,
            seekbar = seekbar,
            volumeBar = volumeBar,
            playerActions = playerActions,
            onToggleLike = onToggleLike,
            onShare = onShare,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            modifier = modifier,
        )
        PlayerInterfaceStyle.AURA_ORBIT -> AuraOrbitPlayerLayout(
            colors = colors,
            song = song,
            isPlaying = isPlaying,
            isLoading = isLoading,
            position = position,
            durationMs = durationMs,
            likeStatus = likeStatus,
            artwork = artwork,
            qualityPill = qualityPill,
            lyricsPreview = lyricsPreview,
            volumeBar = volumeBar,
            playerActions = playerActions,
            onToggleLike = onToggleLike,
            onShare = onShare,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            onSeekFraction = onSeekFraction,
            modifier = modifier,
        )
        PlayerInterfaceStyle.OBSIDIAN_DIAL -> ObsidianDialPlayerLayout(
            colors = colors,
            song = song,
            isPlaying = isPlaying,
            isLoading = isLoading,
            position = position,
            durationMs = durationMs,
            likeStatus = likeStatus,
            artwork = artwork,
            qualityPill = qualityPill,
            lyricsPreview = lyricsPreview,
            seekbar = seekbar,
            volumeBar = volumeBar,
            playerActions = playerActions,
            onToggleLike = onToggleLike,
            onShare = onShare,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onPrevious = onPrevious,
            onSeekFraction = onSeekFraction,
            modifier = modifier,
        )
    }
}

@Composable
private fun rememberSpinAngle(isPlaying: Boolean, degreesPerSecond: Float = 24f): Float {
    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos != 0L) {
                    val dt = ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    angle = (angle + degreesPerSecond * dt) % 360f
                }
                lastNanos = nanos
            }
        }
    }
    return angle
}

@Composable
private fun PlayerDragHandle(colors: PlayerResolvedColors) {
    Box(
        modifier = Modifier
            .padding(top = 10.dp, bottom = 6.dp)
            .width(38.dp)
            .height(4.dp)
            .clip(CircleShape)
            .background(colors.textSecondary.copy(alpha = 0.42f)),
    )
}

@Composable
private fun ShareAndLikeRow(
    colors: PlayerResolvedColors,
    likeStatus: LikeStatus,
    onShare: () -> Unit,
    onToggleLike: () -> Unit,
) {
    val isLiked = likeStatus == LikeStatus.LIKED
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        IconButton(onClick = onShare, modifier = Modifier.size(38.dp)) {
            Icon(
                imageVector = Icons.Rounded.Share,
                contentDescription = "Share",
                tint = colors.iconTint.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp),
            )
        }
        IconButton(onClick = onToggleLike, modifier = Modifier.size(38.dp)) {
            Icon(
                imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = if (isLiked) "Unlike" else "Like",
                tint = if (isLiked) colors.primaryAccent else colors.iconTint.copy(alpha = 0.85f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun TransportButtonsRow(
    colors: PlayerResolvedColors,
    isPlaying: Boolean,
    isLoading: Boolean,
    playButtonSize: Dp = 64.dp,
    sideButtonSize: Dp = 46.dp,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Box(
            modifier = Modifier
                .size(sideButtonSize)
                .clip(CircleShape)
                .background(colors.controlSurface)
                .clickable(onClick = onPrevious),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = "Previous",
                tint = colors.iconTint,
                modifier = Modifier.size(28.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(playButtonSize)
                .shadow(10.dp, CircleShape, clip = false)
                .clip(CircleShape)
                .background(colors.primaryAccent)
                .clickable(onClick = onPlayPause),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    color = if (colors.isLightSurface) Color.White else Color(0xFF0E1015),
                    strokeWidth = 2.5.dp,
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = if (colors.isLightSurface) Color.White else Color(0xFF0E1015),
                    modifier = Modifier.size(32.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .size(sideButtonSize)
                .clip(CircleShape)
                .background(colors.controlSurface)
                .clickable(onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = "Next",
                tint = colors.iconTint,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun InteractiveOrbitalRing(
    progress: Float,
    colors: PlayerResolvedColors,
    startAngle: Float = -90f,
    sweepAngle: Float = 360f,
    strokeWidth: Dp = 4.dp,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val clampedProgress = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .pointerInput(startAngle, sweepAngle) {
                detectTapGestures { offset ->
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val deg = (atan2(offset.y - cy, offset.x - cx) * 180f / PI.toFloat() + 360f) % 360f
                    val normStart = (startAngle + 360f) % 360f
                    val rel = (deg - normStart + 360f) % 360f
                    onSeekFraction((rel / sweepAngle).coerceIn(0f, 1f))
                }
            }
            .pointerInput(startAngle, sweepAngle) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val deg = (atan2(change.position.y - cy, change.position.x - cx) * 180f / PI.toFloat() + 360f) % 360f
                    val normStart = (startAngle + 360f) % 360f
                    val rel = (deg - normStart + 360f) % 360f
                    onSeekFraction((rel / sweepAngle).coerceIn(0f, 1f))
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx * 1.6f
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
            val topLeft = Offset(inset, inset)

            drawArc(
                color = colors.textSecondary.copy(alpha = 0.22f),
                startAngle = startAngle,
                sweepAngle = sweepAngle,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            drawArc(
                color = colors.primaryAccent,
                startAngle = startAngle,
                sweepAngle = sweepAngle * clampedProgress,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )

            val rad = ((startAngle + sweepAngle * clampedProgress) * PI / 180.0)
            val radius = arcSize.width / 2f
            val thumbCenter = Offset(
                x = size.width / 2f + (radius * cos(rad)).toFloat(),
                y = size.height / 2f + (radius * sin(rad)).toFloat(),
            )
            drawCircle(
                color = colors.primaryAccent.copy(alpha = 0.35f),
                radius = strokePx * 2.2f,
                center = thumbCenter,
            )
            drawCircle(
                color = colors.primaryAccent,
                radius = strokePx * 1.25f,
                center = thumbCenter,
            )
        }
    }
}

private fun formatPlayerTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "${min.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
}

/* -------------------------------------------------------------------------- */
/* 1. ARCH DROP                                                               */
/* -------------------------------------------------------------------------- */

@Composable
private fun ArchDropPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: PlaybackPosition,
    durationMs: Long,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable () -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom))),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val artSize = (min(maxWidth.value, maxHeight.value * 0.32f) * 0.72f).dp.coerceIn(160.dp, 250.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top inverted-arch panel
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 180.dp, bottomEnd = 180.dp))
                    .background(colors.cardSurface)
                    .border(
                        width = 1.dp,
                        color = colors.cardBorder,
                        shape = RoundedCornerShape(bottomStart = 180.dp, bottomEnd = 180.dp),
                    )
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 22.dp * uiScale),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerDragHandle(colors)
                Text(
                    text = "Playing from UMtify",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
                Spacer(Modifier.height(6.dp * uiScale))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(Modifier.width(76.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = (20 * uiScale).sp,
                            ),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = song.artistDisplay,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
                Spacer(Modifier.height(14.dp * uiScale))
                Box(
                    modifier = Modifier
                        .size(artSize)
                        .shadow(16.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .border(3.dp, colors.primaryAccent.copy(alpha = 0.55f), CircleShape),
                ) {
                    artwork(Modifier.fillMaxSize())
                }
            }

            Spacer(Modifier.height(10.dp * uiScale))
            qualityPill()
            Spacer(Modifier.height(4.dp * uiScale))
            Box(modifier = Modifier.padding(horizontal = 20.dp)) { lyricsPreview() }

            Spacer(Modifier.weight(1f))

            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                seekbar(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(10.dp * uiScale))

            // Rounded pill housing for transport
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(40.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(40.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            ) {
                TransportButtonsRow(
                    colors = colors,
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    playButtonSize = 58.dp * uiScale,
                    sideButtonSize = 42.dp * uiScale,
                    onPrevious = onPrevious,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                )
            }

            Spacer(Modifier.height(8.dp * uiScale))
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                volumeBar(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(6.dp * uiScale))
            playerActions()
            Spacer(Modifier.height(10.dp))
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 2. VINYL SLEEVE                                                            */
/* -------------------------------------------------------------------------- */

@Composable
private fun VinylSleevePlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: PlaybackPosition,
    durationMs: Long,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable () -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spinAngle = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 28f)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val sleeveSize = (min(maxWidth.value, maxHeight.value * 0.36f) * 0.68f).dp.coerceIn(170.dp, 248.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PlayerDragHandle(colors)
            Text(
                text = "Playing from UMtify",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )

            Spacer(Modifier.height(18.dp * uiScale))

            // Sleeve + peeking spinning vinyl record
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(sleeveSize + 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                // Vinyl disc shifted right
                Box(
                    modifier = Modifier
                        .offset(x = sleeveSize * 0.28f)
                        .size(sleeveSize * 0.92f)
                        .graphicsLayer { rotationZ = spinAngle }
                        .clip(CircleShape)
                        .background(Color(0xFF141418))
                        .border(2.dp, Color.White.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        for (i in 1..5) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.07f),
                                radius = r * (0.42f + i * 0.1f),
                                style = Stroke(width = 1.2.dp.toPx()),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(sleeveSize * 0.30f)
                            .clip(CircleShape)
                            .background(colors.primaryAccent)
                            .border(3.dp, Color(0xFF141418), CircleShape),
                    )
                }

                // Square album sleeve shifted left
                Box(
                    modifier = Modifier
                        .offset(x = -sleeveSize * 0.14f)
                        .size(sleeveSize)
                        .shadow(18.dp, RoundedCornerShape(20.dp), clip = false)
                        .clip(RoundedCornerShape(20.dp))
                        .border(1.5.dp, colors.cardBorder, RoundedCornerShape(20.dp)),
                ) {
                    artwork(Modifier.fillMaxSize())
                }
            }

            Spacer(Modifier.height(14.dp * uiScale))
            qualityPill()
            Spacer(Modifier.height(8.dp * uiScale))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = song.artistDisplay,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
            }

            Spacer(Modifier.height(6.dp * uiScale))
            lyricsPreview()
            Spacer(Modifier.weight(1f))

            seekbar(Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp * uiScale))

            TransportButtonsRow(
                colors = colors,
                isPlaying = isPlaying,
                isLoading = isLoading,
                playButtonSize = 64.dp * uiScale,
                sideButtonSize = 46.dp * uiScale,
                onPrevious = onPrevious,
                onPlayPause = onPlayPause,
                onNext = onNext,
            )

            Spacer(Modifier.height(10.dp * uiScale))
            volumeBar(Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp * uiScale))
            playerActions()
            Spacer(Modifier.height(10.dp))
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 3. NEUMORPHIC HALO                                                         */
/* -------------------------------------------------------------------------- */

@Composable
private fun NeumorphicHaloPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: PlaybackPosition,
    durationMs: Long,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable () -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = if (durationMs > 0L) (position.ms.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgBottom)))
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val ringSize = (min(maxWidth.value, maxHeight.value * 0.36f) * 0.78f).dp.coerceIn(190.dp, 268.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PlayerDragHandle(colors)
            Text(
                text = "Playing from UMtify",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )

            Spacer(Modifier.height(14.dp * uiScale))

            // Sculpted concentric halo + interactive circular progress ring
            Box(
                modifier = Modifier.size(ringSize),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(colors.cardSurface)
                        .border(2.dp, colors.cardBorder, CircleShape),
                )
                InteractiveOrbitalRing(
                    progress = progress,
                    colors = colors,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    strokeWidth = 5.dp,
                    onSeekFraction = onSeekFraction,
                    modifier = Modifier.fillMaxSize().padding(6.dp),
                )
                Box(
                    modifier = Modifier
                        .size(ringSize - 34.dp)
                        .shadow(12.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .border(2.dp, colors.cardBorder, CircleShape),
                ) {
                    artwork(Modifier.fillMaxSize())
                }
            }

            Spacer(Modifier.height(12.dp * uiScale))
            qualityPill()
            Spacer(Modifier.height(6.dp * uiScale))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Spacer(Modifier.width(76.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = song.artistDisplay,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
                ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
            }

            Spacer(Modifier.height(4.dp * uiScale))
            lyricsPreview()
            Spacer(Modifier.weight(1f))

            seekbar(Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp * uiScale))

            TransportButtonsRow(
                colors = colors,
                isPlaying = isPlaying,
                isLoading = isLoading,
                playButtonSize = 64.dp * uiScale,
                sideButtonSize = 48.dp * uiScale,
                onPrevious = onPrevious,
                onPlayPause = onPlayPause,
                onNext = onNext,
            )

            Spacer(Modifier.height(10.dp * uiScale))
            volumeBar(Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp * uiScale))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(24.dp))
                    .padding(vertical = 6.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    playerActions()
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 4. TEARDROP CARD                                                           */
/* -------------------------------------------------------------------------- */

@Composable
private fun TeardropCardPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: PlaybackPosition,
    durationMs: Long,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable () -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val teardropShape = RoundedCornerShape(
        topStartPercent = 50,
        topEnd = 16.dp,
        bottomStartPercent = 50,
        bottomEndPercent = 50,
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .padding(horizontal = 16.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val artSize = (min(maxWidth.value, maxHeight.value * 0.30f) * 0.72f).dp.coerceIn(154.dp, 224.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PlayerDragHandle(colors)

            // Elevated Hero Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .shadow(14.dp, RoundedCornerShape(30.dp), clip = false)
                    .clip(RoundedCornerShape(30.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(30.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp * uiScale),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Playing from UMtify",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
                Spacer(Modifier.height(10.dp * uiScale))

                Box(
                    modifier = Modifier
                        .size(artSize)
                        .shadow(12.dp, teardropShape, clip = false)
                        .clip(teardropShape)
                        .border(2.5.dp, colors.primaryAccent.copy(alpha = 0.65f), teardropShape),
                ) {
                    artwork(Modifier.fillMaxSize())
                }

                Spacer(Modifier.height(10.dp * uiScale))
                qualityPill()
                Spacer(Modifier.height(6.dp * uiScale))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(Modifier.width(76.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = song.artistDisplay,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }

                Spacer(Modifier.height(4.dp * uiScale))
                lyricsPreview()
                Spacer(Modifier.height(8.dp * uiScale))
                seekbar(Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp * uiScale))

                TransportButtonsRow(
                    colors = colors,
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    playButtonSize = 58.dp * uiScale,
                    sideButtonSize = 42.dp * uiScale,
                    onPrevious = onPrevious,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                )
            }

            Spacer(Modifier.weight(1f))
            volumeBar(Modifier.fillMaxWidth().padding(horizontal = 8.dp))
            Spacer(Modifier.height(8.dp * uiScale))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(28.dp))
                    .padding(vertical = 6.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    playerActions()
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 5. AURA ORBIT                                                              */
/* -------------------------------------------------------------------------- */

@Composable
private fun AuraOrbitPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: PlaybackPosition,
    durationMs: Long,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable () -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = if (durationMs > 0L) (position.ms.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val orbitSize = (min(maxWidth.value, maxHeight.value * 0.38f) * 0.80f).dp.coerceIn(196.dp, 272.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PlayerDragHandle(colors)
            Text(
                text = "Playing from UMtify",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(8.dp * uiScale))
            Text(
                text = song.title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Text(
                text = song.artistDisplay,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp * uiScale))
            qualityPill()
            Spacer(Modifier.height(4.dp * uiScale))
            Text(
                text = "${formatPlayerTime(position.ms)}  |  ${formatPlayerTime(durationMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = colors.primaryAccent,
            )

            Spacer(Modifier.height(12.dp * uiScale))

            // 300-degree luminous orbital progress ring around circular art
            Box(
                modifier = Modifier.size(orbitSize),
                contentAlignment = Alignment.Center,
            ) {
                InteractiveOrbitalRing(
                    progress = progress,
                    colors = colors,
                    startAngle = 120f,
                    sweepAngle = 300f,
                    strokeWidth = 4.5.dp,
                    onSeekFraction = onSeekFraction,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .size(orbitSize - 30.dp)
                        .shadow(16.dp, CircleShape, clip = false)
                        .clip(CircleShape),
                ) {
                    artwork(Modifier.fillMaxSize())
                }
            }

            Spacer(Modifier.height(10.dp * uiScale))
            lyricsPreview()
            Spacer(Modifier.weight(1f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onShare, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Share",
                        tint = colors.iconTint.copy(alpha = 0.85f),
                        modifier = Modifier.size(20.dp),
                    )
                }
                TransportButtonsRow(
                    colors = colors,
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    playButtonSize = 62.dp * uiScale,
                    sideButtonSize = 44.dp * uiScale,
                    onPrevious = onPrevious,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                )
                val isLiked = likeStatus == LikeStatus.LIKED
                IconButton(onClick = onToggleLike, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (isLiked) "Unlike" else "Like",
                        tint = if (isLiked) colors.primaryAccent else colors.iconTint.copy(alpha = 0.85f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Spacer(Modifier.height(10.dp * uiScale))
            volumeBar(Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp * uiScale))
            playerActions()
            Spacer(Modifier.height(10.dp))
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 6. OBSIDIAN DIAL                                                           */
/* -------------------------------------------------------------------------- */

@Composable
private fun ObsidianDialPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    isPlaying: Boolean,
    isLoading: Boolean,
    position: PlaybackPosition,
    durationMs: Long,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable () -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spinAngle = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 18f)
    val progress = if (durationMs > 0L) (position.ms.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val dialSize = (min(maxWidth.value, maxHeight.value * 0.36f) * 0.80f).dp.coerceIn(194.dp, 268.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PlayerDragHandle(colors)
            Text(
                text = "Playing from UMtify",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )

            Spacer(Modifier.height(12.dp * uiScale))

            // Concentric dotted tachometer rings + rotating circular art + glowing arc
            Box(
                modifier = Modifier.size(dialSize),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2f
                    drawCircle(
                        color = colors.textSecondary.copy(alpha = 0.25f),
                        radius = r - 2.dp.toPx(),
                        style = Stroke(
                            width = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 10f), 0f),
                        ),
                    )
                    drawCircle(
                        color = colors.primaryAccent.copy(alpha = 0.22f),
                        radius = r - 14.dp.toPx(),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
                InteractiveOrbitalRing(
                    progress = progress,
                    colors = colors,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    strokeWidth = 4.5.dp,
                    onSeekFraction = onSeekFraction,
                    modifier = Modifier.fillMaxSize().padding(4.dp),
                )
                Box(
                    modifier = Modifier
                        .size(dialSize - 38.dp)
                        .graphicsLayer { rotationZ = spinAngle }
                        .clip(CircleShape)
                        .border(2.dp, colors.cardBorder, CircleShape),
                ) {
                    artwork(Modifier.fillMaxSize())
                }
            }

            Spacer(Modifier.height(12.dp * uiScale))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = song.title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = song.artistDisplay,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
            }

            Spacer(Modifier.height(6.dp * uiScale))
            qualityPill()
            Spacer(Modifier.height(4.dp * uiScale))
            lyricsPreview()
            Spacer(Modifier.weight(1f))

            seekbar(Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp * uiScale))

            // Stadium pill transport deck
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(44.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(44.dp))
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                TransportButtonsRow(
                    colors = colors,
                    isPlaying = isPlaying,
                    isLoading = isLoading,
                    playButtonSize = 60.dp * uiScale,
                    sideButtonSize = 44.dp * uiScale,
                    onPrevious = onPrevious,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                )
            }

            Spacer(Modifier.height(8.dp * uiScale))
            volumeBar(Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp * uiScale))
            playerActions()
            Spacer(Modifier.height(10.dp))
        }
    }
}
