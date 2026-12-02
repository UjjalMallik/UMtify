package com.music.bitchord.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

@Composable
fun CustomPlayerInterfaceLayout(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
    when (style) {
        PlayerInterfaceStyle.UMTIFY_DEFAULT -> Unit
        PlayerInterfaceStyle.ARCH_DROP -> ArchDropPlayerLayout(
            colors, song, queueSubtitle, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.VINYL_SLEEVE -> VinylSleevePlayerLayout(
            colors, song, queueSubtitle, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.EDITORIAL_GLASS -> EditorialGlassPlayerLayout(
            colors, song, queueSubtitle, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.MINIMAL_STUDIO -> MinimalStudioPlayerLayout(
            colors, song, queueSubtitle, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.CASSETTE_DECK -> CassetteDeckPlayerLayout(
            colors, song, queueSubtitle, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.PHANTOM_TURNTABLE -> PhantomTurntablePlayerLayout(
            colors, song, queueSubtitle, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.SYNTH_VINYL -> SynthVinylPlayerLayout(
            colors, song, queueSubtitle, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.VINYL_RISING -> VinylRisingPlayerLayout(
            colors, song, queueSubtitle, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
    }
}

@Composable
fun CustomLyricsControlsFooter(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    isPlaying: Boolean,
    isLoading: Boolean,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        seekbar(Modifier.fillMaxWidth())
        when (style) {
            PlayerInterfaceStyle.PHANTOM_TURNTABLE -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Tactile3DCircleButton(50.dp, colors, false, onPrevious) {
                        Icon(Icons.Rounded.SkipPrevious, "Previous", tint = colors.iconTint, modifier = Modifier.size(26.dp))
                    }
                    Tactile3DCircleButton(66.dp, colors, true, onPlayPause) {
                        if (isLoading) {
                            CircularProgressIndicator(Modifier.size(24.dp), color = colors.onAccent, strokeWidth = 2.5.dp)
                        } else {
                            Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play", tint = colors.onAccent, modifier = Modifier.size(32.dp))
                        }
                    }
                    Tactile3DCircleButton(50.dp, colors, false, onNext) {
                        Icon(Icons.Rounded.SkipNext, "Next", tint = colors.iconTint, modifier = Modifier.size(26.dp))
                    }
                }
            }
            PlayerInterfaceStyle.SYNTH_VINYL, PlayerInterfaceStyle.VINYL_SLEEVE -> {
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 62.dp, sideButtonSize = 44.dp,
                    outlinedSides = true,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
            }
            PlayerInterfaceStyle.CASSETTE_DECK -> {
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 58.dp, sideButtonSize = 44.dp,
                    playShape = RoundedCornerShape(16.dp), sideShape = RoundedCornerShape(14.dp),
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
            }
            PlayerInterfaceStyle.MINIMAL_STUDIO -> {
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 60.dp, sideButtonSize = 44.dp,
                    borderless = true,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
            }
            else -> {
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 60.dp, sideButtonSize = 44.dp,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
            }
        }
        volumeBar(Modifier.fillMaxWidth())
        AdaptivePlayerActionDock(style.dockStyle, colors) { playerActions() }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun AdaptivePlayerActionDock(
    dockStyle: ActionDockStyle,
    colors: PlayerResolvedColors,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    when (dockStyle) {
        ActionDockStyle.BORDERLESS_MINIMAL -> {
            Column(
                modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { content() }
        }
        ActionDockStyle.SOFT_CAPSULE_PILL -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(28.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { content() }
        }
        ActionDockStyle.SCULPTED_NEUMORPHIC -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .shadow(8.dp, RoundedCornerShape(26.dp), clip = false)
                    .clip(RoundedCornerShape(26.dp))
                    .background(colors.controlSurface)
                    .border(1.5.dp, colors.cardBorder, RoundedCornerShape(26.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { content() }
        }
        ActionDockStyle.HAIRLINE_OUTLINE -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.dp, colors.textSecondary.copy(alpha = 0.24f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { content() }
        }
        ActionDockStyle.DECK_SEGMENTED -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.cardSurface.copy(alpha = 0.92f))
                    .border(1.dp, colors.primaryAccent.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { content() }
        }
        ActionDockStyle.GLASS_RIBBON -> {
            Column(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(colors.cardSurface.copy(alpha = 0.65f))
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { content() }
        }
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
            .padding(top = 8.dp, bottom = 4.dp)
            .width(36.dp)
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
    val isLiked = likeStatus == LikeStatus.LIKE
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onShare, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Rounded.Share, "Share", tint = colors.iconTint.copy(alpha = 0.85f), modifier = Modifier.size(19.dp))
        }
        IconButton(onClick = onToggleLike, modifier = Modifier.size(36.dp)) {
            Icon(
                if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (isLiked) "Unlike" else "Like",
                tint = if (isLiked) colors.primaryAccent else colors.iconTint.copy(alpha = 0.85f),
                modifier = Modifier.size(21.dp),
            )
        }
    }
}

@Composable
private fun TransportButtonsRow(
    colors: PlayerResolvedColors,
    isPlaying: Boolean,
    isLoading: Boolean,
    playButtonSize: Dp = 62.dp,
    sideButtonSize: Dp = 44.dp,
    playShape: Shape = CircleShape,
    sideShape: Shape = CircleShape,
    borderless: Boolean = false,
    outlinedSides: Boolean = false,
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
                .clip(sideShape)
                .then(
                    when {
                        borderless -> Modifier
                        outlinedSides -> Modifier.border(1.5.dp, colors.textSecondary.copy(alpha = 0.45f), sideShape)
                        else -> Modifier.background(colors.controlSurface)
                    },
                )
                .clickable(onClick = onPrevious),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.SkipPrevious, "Previous", tint = colors.iconTint, modifier = Modifier.size(28.dp))
        }

        Box(
            modifier = Modifier
                .size(playButtonSize)
                .then(if (borderless) Modifier else Modifier.shadow(8.dp, playShape, clip = false))
                .clip(playShape)
                .then(if (borderless) Modifier else Modifier.background(colors.primaryAccent))
                .clickable(onClick = onPlayPause),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    color = if (borderless) colors.primaryAccent else colors.onAccent,
                    strokeWidth = 2.5.dp,
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = if (borderless) colors.primaryAccent else colors.onAccent,
                    modifier = Modifier.size(if (borderless) 38.dp else 32.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .size(sideButtonSize)
                .clip(sideShape)
                .then(
                    when {
                        borderless -> Modifier
                        outlinedSides -> Modifier.border(1.5.dp, colors.textSecondary.copy(alpha = 0.45f), sideShape)
                        else -> Modifier.background(colors.controlSurface)
                    },
                )
                .clickable(onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.SkipNext, "Next", tint = colors.iconTint, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
private fun Tactile3DCircleButton(
    size: Dp,
    colors: PlayerResolvedColors,
    isPrimary: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val fill = if (isPrimary) colors.primaryAccent else colors.controlSurface
    Box(
        modifier = Modifier
            .size(size)
            .drawBehind {
                val r = this.size.minDimension / 2f
                drawCircle(
                    color = Color.Black.copy(alpha = 0.55f),
                    radius = r,
                    center = Offset(center.x + 4.dp.toPx(), center.y + 5.dp.toPx()),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.12f),
                    radius = r,
                    center = Offset(center.x - 2.dp.toPx(), center.y - 2.dp.toPx()),
                )
            }
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    listOf(fill.copy(alpha = 1f), fill.copy(alpha = 0.82f)),
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/* -------------------------------------------------------------------------- */
/* 1. ARCH DROP                                                               */
/* -------------------------------------------------------------------------- */

@Composable
private fun ArchDropPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
        val artSize = (265.dp * uiScale).coerceIn(210.dp, 275.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 175.dp, bottomEnd = 175.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(bottomStart = 175.dp, bottomEnd = 175.dp))
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp * uiScale),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp * uiScale))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(Modifier.width(72.dp))
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = (19 * uiScale).sp), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
                Spacer(Modifier.height(14.dp * uiScale))
                Box(
                    modifier = Modifier
                        .size(artSize)
                        .shadow(16.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .border(2.5.dp, colors.primaryAccent.copy(alpha = 0.55f), CircleShape),
                ) { artwork(Modifier.fillMaxSize()) }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                qualityPill()
                lyricsPreview()
                seekbar(Modifier.fillMaxWidth())
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(40.dp))
                        .background(colors.cardSurface)
                        .border(1.dp, colors.cardBorder, RoundedCornerShape(40.dp))
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    TransportButtonsRow(
                        colors, isPlaying, isLoading,
                        playButtonSize = 58.dp * uiScale, sideButtonSize = 42.dp * uiScale,
                        onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                    )
                }
                volumeBar(Modifier.fillMaxWidth())
                AdaptivePlayerActionDock(ActionDockStyle.SOFT_CAPSULE_PILL, colors) { playerActions() }
                Spacer(Modifier.height(6.dp))
            }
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
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
            .statusBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val sleeveSize = (min(maxWidth.value, maxHeight.value * 0.42f) * 0.72f).dp.coerceIn(195.dp, 265.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
            }

            Box(
                modifier = Modifier.fillMaxWidth().height(sleeveSize + 8.dp),
                contentAlignment = Alignment.Center,
            ) {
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
                            drawCircle(Color.White.copy(alpha = 0.07f), r * (0.42f + i * 0.1f), style = Stroke(1.2.dp.toPx()))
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
                Box(
                    modifier = Modifier
                        .offset(x = -sleeveSize * 0.14f)
                        .size(sleeveSize)
                        .shadow(18.dp, RoundedCornerShape(20.dp), clip = false)
                        .clip(RoundedCornerShape(20.dp))
                        .border(1.5.dp, colors.cardBorder, RoundedCornerShape(20.dp)),
                ) { artwork(Modifier.fillMaxSize()) }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                qualityPill()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
                lyricsPreview()
                seekbar(Modifier.fillMaxWidth())
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 62.dp * uiScale, sideButtonSize = 44.dp * uiScale,
                    outlinedSides = true,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
                volumeBar(Modifier.fillMaxWidth())
                AdaptivePlayerActionDock(ActionDockStyle.HAIRLINE_OUTLINE, colors) { playerActions() }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 3. EDITORIAL GLASS                                                         */
/* -------------------------------------------------------------------------- */

@Composable
private fun EditorialGlassPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .statusBarsPadding(),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxWidth().weight(0.54f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerDragHandle(colors)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
                        .clip(RoundedCornerShape(22.dp)),
                ) { artwork(Modifier.fillMaxSize()) }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.46f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .padding(horizontal = 20.dp, vertical = 12.dp * uiScale),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1, modifier = Modifier.weight(1f))
                    qualityPill()
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
                lyricsPreview()
                seekbar(Modifier.fillMaxWidth())
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 58.dp * uiScale, sideButtonSize = 42.dp * uiScale,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
                volumeBar(Modifier.fillMaxWidth())
                AdaptivePlayerActionDock(ActionDockStyle.GLASS_RIBBON, colors) { playerActions() }
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 4. MINIMAL STUDIO                                                          */
/* -------------------------------------------------------------------------- */

@Composable
private fun MinimalStudioPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgBottom)))
            .statusBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val artSize = ((maxWidth - 40.dp) * 0.88f).coerceAtMost(maxHeight * 0.44f)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
            }

            Box(
                modifier = Modifier
                    .size(artSize)
                    .shadow(20.dp, RoundedCornerShape(14.dp), clip = false)
                    .clip(RoundedCornerShape(14.dp)),
            ) { artwork(Modifier.fillMaxSize()) }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                qualityPill()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
                lyricsPreview()
                seekbar(Modifier.fillMaxWidth())
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 62.dp * uiScale, sideButtonSize = 46.dp * uiScale,
                    borderless = true,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
                volumeBar(Modifier.fillMaxWidth())
                AdaptivePlayerActionDock(ActionDockStyle.BORDERLESS_MINIMAL, colors) { playerActions() }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 5. CASSETTE DECK                                                           */
/* -------------------------------------------------------------------------- */

@Composable
private fun CassetteDeckPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .statusBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val artSize = (285.dp * uiScale).coerceAtMost(maxWidth - 48.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
            }

            Box(
                modifier = Modifier
                    .size(artSize)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.cardSurface)
                    .border(1.5.dp, colors.primaryAccent.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                    .padding(6.dp)
                    .clip(RoundedCornerShape(14.dp)),
            ) { artwork(Modifier.fillMaxSize()) }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                qualityPill()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
                lyricsPreview()
                seekbar(Modifier.fillMaxWidth())
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 60.dp * uiScale, sideButtonSize = 46.dp * uiScale,
                    playShape = RoundedCornerShape(16.dp), sideShape = RoundedCornerShape(14.dp),
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
                volumeBar(Modifier.fillMaxWidth())
                AdaptivePlayerActionDock(ActionDockStyle.DECK_SEGMENTED, colors) { playerActions() }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 6. PHANTOM TURNTABLE                                                       */
/* -------------------------------------------------------------------------- */

@Composable
private fun PhantomTurntablePlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
    val spinAngle = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 18f)
    val armAngle by animateFloatAsState(targetValue = if (isPlaying) 0f else -24f, animationSpec = tween(480))

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .statusBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val platterSize = (285.dp * uiScale).coerceAtMost(maxWidth - 32.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(Modifier.width(72.dp))
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
            }

            // 3D Matte Platter Well + Spinning 24-Groove Vinyl + Articulated Metallic Tonearm
            Box(modifier = Modifier.size(platterSize), contentAlignment = Alignment.Center) {
                // Recessed platter well
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .border(1.5.dp, Color.White.copy(alpha = 0.08f), CircleShape),
                )
                // Spinning vinyl disc
                Box(
                    modifier = Modifier
                        .size(platterSize - 14.dp)
                        .graphicsLayer { rotationZ = spinAngle }
                        .clip(CircleShape)
                        .background(Color(0xFF0E0F12)),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        for (i in 1..24) {
                            val ratio = 0.44f + (i / 24f) * 0.52f
                            drawCircle(
                                color = Color.White.copy(alpha = if (i % 2 == 0) 0.08f else 0.04f),
                                radius = r * ratio,
                                style = Stroke(0.8.dp.toPx()),
                            )
                        }
                        drawCircle(
                            brush = Brush.sweepGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.14f),
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.12f),
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.14f),
                                ),
                            ),
                            radius = r * 0.96f,
                        )
                    }
                    // Center HD album label + metallic spindle
                    Box(
                        modifier = Modifier
                            .size((platterSize - 14.dp) * 0.40f)
                            .clip(CircleShape)
                            .border(2.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        artwork(Modifier.fillMaxSize())
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFD0D4DC)),
                        )
                    }
                }

                // 3D Metallic Articulated Tonearm (top-right gimbal pivot)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pivot = Offset(size.width * 0.88f, size.height * 0.14f)
                    // Gimbal base
                    drawCircle(Color.Black.copy(alpha = 0.55f), 14.dp.toPx(), center = Offset(pivot.x + 2.dp.toPx(), pivot.y + 3.dp.toPx()))
                    drawCircle(Color(0xFF2B2E36), 13.dp.toPx(), center = pivot)
                    drawCircle(Color(0xFF8C92A0), 13.dp.toPx(), center = pivot, style = Stroke(1.5.dp.toPx()))

                    rotate(degrees = armAngle, pivot = pivot) {
                        val elbow = Offset(pivot.x - size.width * 0.06f, pivot.y + size.height * 0.34f)
                        val tip = Offset(pivot.x - size.width * 0.24f, pivot.y + size.height * 0.52f)
                        val armPath = Path().apply {
                            moveTo(pivot.x, pivot.y)
                            quadraticTo(elbow.x, elbow.y, tip.x, tip.y)
                        }
                        drawPath(armPath, Color.Black.copy(alpha = 0.45f), style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
                        drawPath(armPath, Color(0xFFB4BAC6), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
                        drawPath(armPath, Color.White.copy(alpha = 0.65f), style = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round))
                        drawCircle(colors.primaryAccent, 4.dp.toPx(), center = tip)
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                qualityPill()
                lyricsPreview()
                seekbar(Modifier.fillMaxWidth())
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Tactile3DCircleButton(52.dp * uiScale, colors, false, onPrevious) {
                        Icon(Icons.Rounded.SkipPrevious, "Previous", tint = colors.iconTint, modifier = Modifier.size(26.dp))
                    }
                    Tactile3DCircleButton(72.dp * uiScale, colors, true, onPlayPause) {
                        if (isLoading) {
                            CircularProgressIndicator(Modifier.size(26.dp), color = colors.onAccent, strokeWidth = 2.5.dp)
                        } else {
                            Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play", tint = colors.onAccent, modifier = Modifier.size(34.dp))
                        }
                    }
                    Tactile3DCircleButton(52.dp * uiScale, colors, false, onNext) {
                        Icon(Icons.Rounded.SkipNext, "Next", tint = colors.iconTint, modifier = Modifier.size(26.dp))
                    }
                }
                volumeBar(Modifier.fillMaxWidth())
                AdaptivePlayerActionDock(ActionDockStyle.SCULPTED_NEUMORPHIC, colors) { playerActions() }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 7. SYNTH VINYL                                                             */
/* -------------------------------------------------------------------------- */

@Composable
private fun SynthVinylPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
    val spinAngle = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 26f)
    val wavePhase = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 90f) * (PI.toFloat() / 180f)
    val armAngle by animateFloatAsState(targetValue = if (isPlaying) 0f else 18f, animationSpec = tween(420))

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .statusBarsPadding(),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val vinylSize = (255.dp * uiScale).coerceAtMost(maxWidth - 40.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
                // 3 Animated Multi-Strand Sine-Wave Ribbons
                Canvas(modifier = Modifier.fillMaxWidth().height(34.dp)) {
                    val midY = size.height / 2f
                    val strands = listOf(
                        Triple(colors.primaryAccent, 10.dp.toPx(), 0f),
                        Triple(colors.secondaryAccent, 7.dp.toPx(), 1.4f),
                        Triple(colors.primaryAccent.copy(alpha = 0.45f), 12.dp.toPx(), 2.8f),
                    )
                    strands.forEach { (strandColor, amp, phaseOffset) ->
                        val path = Path()
                        val steps = 48
                        for (i in 0..steps) {
                            val x = (i / steps.toFloat()) * size.width
                            val y = midY + sin((i / steps.toFloat()) * 4f * PI.toFloat() + wavePhase + phaseOffset) * amp
                            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(path, strandColor, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                    }
                }
            }

            // Neon-Rim Spinning Vinyl + Horizontal Glowing Tonearm
            Box(modifier = Modifier.size(vinylSize), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { rotationZ = spinAngle }
                        .clip(CircleShape)
                        .background(Color(0xFF0E1016))
                        .border(3.dp, Brush.sweepGradient(listOf(colors.primaryAccent, colors.secondaryAccent, colors.primaryAccent)), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        for (i in 1..14) {
                            drawCircle(Color.White.copy(alpha = 0.06f), r * (0.56f + i * 0.03f), style = Stroke(0.9.dp.toPx()))
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(vinylSize * 0.52f)
                            .clip(CircleShape)
                            .border(2.dp, colors.primaryAccent.copy(alpha = 0.6f), CircleShape),
                    ) { artwork(Modifier.fillMaxSize()) }
                }

                // Horizontal curved glowing tonearm (bottom-right)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pivot = Offset(size.width * 0.92f, size.height * 0.84f)
                    drawCircle(colors.primaryAccent, 7.dp.toPx(), center = pivot)
                    rotate(degrees = armAngle, pivot = pivot) {
                        val tip = Offset(size.width * 0.58f, size.height * 0.78f)
                        drawLine(colors.secondaryAccent, pivot, tip, strokeWidth = 3.5.dp.toPx(), cap = StrokeCap.Round)
                        drawCircle(colors.primaryAccent, 5.dp.toPx(), center = tip)
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                seekbar(Modifier.fillMaxWidth())
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Spacer(Modifier.width(72.dp))
                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.primaryAccent, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
                qualityPill()
                lyricsPreview()
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 68.dp * uiScale, sideButtonSize = 48.dp * uiScale,
                    outlinedSides = true,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
                volumeBar(Modifier.fillMaxWidth())
            }

            // Full-width luminous gradient-tinted bottom strip
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(colors.primaryAccent.copy(alpha = 0.20f), colors.secondaryAccent.copy(alpha = 0.14f)),
                        ),
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    playerActions()
                }
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 8. VINYL RISING                                                            */
/* -------------------------------------------------------------------------- */

@Composable
private fun VinylRisingPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    isPlaying: Boolean,
    isLoading: Boolean,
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
    val spinAngle = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 24f)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .statusBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val sleeveSize = (265.dp * uiScale).coerceAtMost(maxWidth - 48.dp)
        val vinylSize = (255.dp * uiScale).coerceAtMost(sleeveSize - 8.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
            }

            // Top-peeking spinning vinyl behind elevated 1:1 square HD sleeve
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(sleeveSize + vinylSize * 0.34f),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .size(vinylSize)
                        .graphicsLayer { rotationZ = spinAngle }
                        .clip(CircleShape)
                        .background(Color(0xFF101115))
                        .border(1.5.dp, Color.White.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        for (i in 1..10) {
                            drawCircle(Color.White.copy(alpha = 0.07f), r * (0.45f + i * 0.05f), style = Stroke(1.dp.toPx()))
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(vinylSize * 0.34f)
                            .clip(CircleShape)
                            .background(colors.primaryAccent),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(sleeveSize)
                        .shadow(22.dp, RoundedCornerShape(20.dp), clip = false)
                        .clip(RoundedCornerShape(20.dp)),
                ) { artwork(Modifier.fillMaxSize()) }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                qualityPill()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                }
                lyricsPreview()
                seekbar(Modifier.fillMaxWidth())
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 62.dp * uiScale, sideButtonSize = 44.dp * uiScale,
                    borderless = false,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
                volumeBar(Modifier.fillMaxWidth())
                AdaptivePlayerActionDock(ActionDockStyle.BORDERLESS_MINIMAL, colors) { playerActions() }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}
