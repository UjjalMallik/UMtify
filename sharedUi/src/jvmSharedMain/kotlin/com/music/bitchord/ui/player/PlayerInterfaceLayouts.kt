package com.music.bitchord.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Composable
fun CustomPlayerInterfaceLayout(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    realStatsForNerdsText: String?,
    isPlaying: Boolean,
    isLoading: Boolean,
    durationMs: Long,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable (PlayerInterfaceStyle) -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (style) {
        PlayerInterfaceStyle.UMTIFY_DEFAULT -> Unit
        PlayerInterfaceStyle.ARCH_DROP -> ArchDropPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.CASSETTE_DECK -> CassetteDeckPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.SYNTH_VINYL -> SynthVinylPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.HALO_ARCH -> HaloArchPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading,
            shuffleEnabled, repeatMode, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, onToggleShuffle,
            onCycleRepeat, modifier,
        )
        PlayerInterfaceStyle.HALF_DISC_VINYL -> HalfDiscVinylPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
    }
}

@Composable
private fun BespokeStatsWithActionsRow(
    statsText: String?,
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    likeStatus: LikeStatus,
    onShare: () -> Unit,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLiked = likeStatus == LikeStatus.LIKE
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when (style) {
            PlayerInterfaceStyle.ARCH_DROP -> {
                val leftWingShape = RoundedCornerShape(
                    topStartPercent = 50,
                    bottomStartPercent = 50,
                    topEndPercent = 22,
                    bottomEndPercent = 22,
                )
                val rightWingShape = RoundedCornerShape(
                    topStartPercent = 22,
                    bottomStartPercent = 22,
                    topEndPercent = 50,
                    bottomEndPercent = 50,
                )
                Box(
                    modifier = Modifier
                        .size(width = 42.dp, height = 36.dp)
                        .clip(leftWingShape)
                        .background(colors.controlSurface)
                        .border(
                            width = 1.dp,
                            brush = Brush.horizontalGradient(
                                listOf(
                                    colors.primaryAccent.copy(alpha = 0.45f),
                                    colors.secondaryAccent.copy(alpha = 0.25f),
                                ),
                            ),
                            shape = leftWingShape,
                        )
                        .clickable(onClick = onShare),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Share, "Share", tint = colors.onControlSurface, modifier = Modifier.size(17.dp))
                }
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    BespokeStatsPill(statsText, style, colors)
                }
                Box(
                    modifier = Modifier
                        .size(width = 42.dp, height = 36.dp)
                        .clip(rightWingShape)
                        .background(if (isLiked) colors.primaryAccent.copy(alpha = 0.22f) else colors.controlSurface)
                        .border(
                            width = 1.dp,
                            color = colors.primaryAccent.copy(alpha = if (isLiked) 0.9f else 0.45f),
                            shape = rightWingShape,
                        )
                        .clickable(onClick = onToggleLike),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (isLiked) "Unlike" else "Like",
                        tint = if (isLiked) colors.primaryAccent else colors.onControlSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            PlayerInterfaceStyle.CASSETTE_DECK -> {
                val keyShape = RoundedCornerShape(10.dp)
                val keyBorder = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.22f), colors.primaryAccent.copy(alpha = 0.35f)),
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(keyShape)
                        .background(colors.controlSurface)
                        .border(1.dp, keyBorder, keyShape)
                        .clickable(onClick = onShare),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Share, "Share", tint = colors.onControlSurface, modifier = Modifier.size(17.dp))
                }
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    BespokeStatsPill(statsText, style, colors)
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(keyShape)
                        .background(if (isLiked) colors.primaryAccent.copy(alpha = 0.22f) else colors.controlSurface)
                        .border(
                            width = 1.dp,
                            brush = if (isLiked) {
                                Brush.verticalGradient(listOf(colors.primaryAccent, colors.secondaryAccent))
                            } else {
                                keyBorder
                            },
                            shape = keyShape,
                        )
                        .clickable(onClick = onToggleLike),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (isLiked) "Unlike" else "Like",
                        tint = if (isLiked) colors.primaryAccent else colors.onControlSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            PlayerInterfaceStyle.SYNTH_VINYL,
            PlayerInterfaceStyle.HALO_ARCH,
            PlayerInterfaceStyle.UMTIFY_DEFAULT,
            PlayerInterfaceStyle.HALF_DISC_VINYL -> {
                val neonRing = Brush.sweepGradient(
                    listOf(colors.primaryAccent, colors.secondaryAccent, colors.primaryAccent),
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .shadow(6.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .background(colors.controlSurface.copy(alpha = 0.85f))
                        .border(1.5.dp, neonRing, CircleShape)
                        .clickable(onClick = onShare),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Share, "Share", tint = colors.onControlSurface, modifier = Modifier.size(17.dp))
                }
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    BespokeStatsPill(statsText, style, colors)
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .shadow(6.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .background(
                            if (isLiked) colors.primaryAccent.copy(alpha = 0.24f)
                            else colors.controlSurface.copy(alpha = 0.85f),
                        )
                        .border(1.5.dp, neonRing, CircleShape)
                        .clickable(onClick = onToggleLike),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (isLiked) "Unlike" else "Like",
                        tint = if (isLiked) colors.primaryAccent else colors.onControlSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BespokeStatsPill(
    text: String?,
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    modifier: Modifier = Modifier,
) {
    val cleanText = text?.takeIf { it.isNotBlank() } ?: return
    BespokeStatsPillContainer(style = style, colors = colors, modifier = modifier) {
        Text(
            text = cleanText,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = colors.onPillSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BespokeStatsPillContainer(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides colors.onPillSurface) {
        when (style) {
            PlayerInterfaceStyle.UMTIFY_DEFAULT -> content()
            PlayerInterfaceStyle.ARCH_DROP -> {
                Box(
                    modifier = modifier
                        .clip(CircleShape)
                        .background(colors.pillSurface)
                        .border(1.dp, colors.primaryAccent.copy(alpha = 0.28f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) { content() }
            }
            PlayerInterfaceStyle.CASSETTE_DECK -> {
                Box(
                    modifier = modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.pillSurface)
                        .border(1.dp, colors.primaryAccent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) { content() }
            }
            PlayerInterfaceStyle.SYNTH_VINYL,
            PlayerInterfaceStyle.HALO_ARCH,
            PlayerInterfaceStyle.HALF_DISC_VINYL -> {
                Box(
                    modifier = modifier
                        .clip(CircleShape)
                        .background(colors.pillSurface.copy(alpha = 0.72f))
                        .border(
                            1.dp,
                            Brush.horizontalGradient(listOf(colors.primaryAccent.copy(alpha = 0.75f), colors.secondaryAccent.copy(alpha = 0.75f))),
                            CircleShape,
                        )
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                ) { content() }
            }
        }
    }
}

@Composable
fun CustomLyricsHeader(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    song: Song,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    onShare: () -> Unit,
    onToggleLike: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val artShape: Shape = when (style) {
        PlayerInterfaceStyle.ARCH_DROP, PlayerInterfaceStyle.SYNTH_VINYL, PlayerInterfaceStyle.HALF_DISC_VINYL -> CircleShape
        else -> RoundedCornerShape(10.dp)
    }
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(artShape)
                .border(1.5.dp, colors.primaryAccent.copy(alpha = 0.55f), artShape),
        ) { artwork(Modifier.fillMaxSize()) }
        Column(modifier = Modifier.weight(1f)) {
            Text(song.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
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
    playerActions: @Composable (PlayerInterfaceStyle) -> Unit,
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
            PlayerInterfaceStyle.SYNTH_VINYL -> {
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
            else -> {
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 60.dp, sideButtonSize = 44.dp,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
            }
        }
        volumeBar(Modifier.fillMaxWidth())
        BespokePlayerUtilityDock(style, colors) { playerActions(style) }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun BespokePlayerUtilityDock(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (style == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
        content()
        return
    }

    CompositionLocalProvider(LocalContentColor provides colors.onDockSurface) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}

@Composable
private fun rememberSpinAngle(isPlaying: Boolean, degreesPerSecond: Float = 24f): State<Float> {
    val angle = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying, degreesPerSecond) {
        if (!isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nanos ->
                if (lastNanos != 0L) {
                    val dt = ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    angle.floatValue = (angle.floatValue + degreesPerSecond * dt) % 360f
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
            Icon(
                Icons.Rounded.SkipPrevious,
                "Previous",
                tint = if (borderless || outlinedSides) colors.iconTint else colors.onControlSurface,
                modifier = Modifier.size(28.dp),
            )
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
                    color = if (borderless) colors.primaryAccent else colors.onPrimaryAccent,
                    strokeWidth = 2.5.dp,
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = if (borderless) colors.primaryAccent else colors.onPrimaryAccent,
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
            Icon(
                Icons.Rounded.SkipNext,
                "Next",
                tint = if (borderless || outlinedSides) colors.iconTint else colors.onControlSurface,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 1. ARCH DROP (Title/Artist/Share/Heart Moved Below Arch)                   */
/* -------------------------------------------------------------------------- */

@Composable
private fun ArchDropPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    realStatsForNerdsText: String?,
    isPlaying: Boolean,
    isLoading: Boolean,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable (PlayerInterfaceStyle) -> Unit,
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
            .playerInterfaceBackground(colors),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val artSize = (275.dp * uiScale).coerceIn(210.dp, 285.dp)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStartPercent = 50, bottomEndPercent = 50))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(bottomStartPercent = 50, bottomEndPercent = 50))
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = (24.dp + 36.dp) * uiScale),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(22.dp * uiScale))
                Box(
                    modifier = Modifier
                        .size(artSize)
                        .shadow(16.dp, CircleShape, clip = false)
                        .clip(CircleShape)
                        .border(2.dp, colors.primaryAccent.copy(alpha = 0.6f), CircleShape),
                ) { artwork(Modifier.fillMaxSize()) }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                BespokeStatsWithActionsRow(
                    statsText = realStatsForNerdsText,
                    style = PlayerInterfaceStyle.ARCH_DROP,
                    colors = colors,
                    likeStatus = likeStatus,
                    onShare = onShare,
                    onToggleLike = onToggleLike,
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = (19 * uiScale).sp), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
                lyricsPreview()
                qualityPill()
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
                BespokePlayerUtilityDock(PlayerInterfaceStyle.ARCH_DROP, colors) {
                    playerActions(PlayerInterfaceStyle.ARCH_DROP)
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 2. CASSETTE DECK (1:1 Larger Cover + Dual-Deck Metallic Console Bar)       */
/* -------------------------------------------------------------------------- */

@Composable
private fun CassetteDeckPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    realStatsForNerdsText: String?,
    isPlaying: Boolean,
    isLoading: Boolean,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable (PlayerInterfaceStyle) -> Unit,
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
            .playerInterfaceBackground(colors)
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val artSize = (maxWidth - 20.dp).coerceAtMost(maxHeight * 0.44f)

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
                BespokeStatsWithActionsRow(
                    statsText = realStatsForNerdsText,
                    style = PlayerInterfaceStyle.CASSETTE_DECK,
                    colors = colors,
                    likeStatus = likeStatus,
                    onShare = onShare,
                    onToggleLike = onToggleLike,
                )
                qualityPill()
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                BespokePlayerUtilityDock(PlayerInterfaceStyle.CASSETTE_DECK, colors) {
                    playerActions(PlayerInterfaceStyle.CASSETTE_DECK)
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 3. SYNTH VINYL                                                             */
/* -------------------------------------------------------------------------- */

@Composable
private fun SynthVinylPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    realStatsForNerdsText: String?,
    isPlaying: Boolean,
    isLoading: Boolean,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable (PlayerInterfaceStyle) -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spinAngle = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 26f)
    val waveAngle = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 90f)
    val strandPath = remember { Path() }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .playerInterfaceBackground(colors)
            .statusBarsPadding(),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val vinylSize = (maxWidth - 52.dp).coerceAtMost(310.dp * uiScale)

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
                Canvas(modifier = Modifier.fillMaxWidth().height(32.dp)) {
                    val midY = size.height / 2f
                    val wavePhase = waveAngle.value * (PI.toFloat() / 180f)
                    val strands = listOf(
                        Triple(colors.primaryAccent, 10.dp.toPx(), 0f),
                        Triple(colors.secondaryAccent, 7.dp.toPx(), 1.4f),
                        Triple(colors.primaryAccent.copy(alpha = 0.45f), 12.dp.toPx(), 2.8f),
                    )
                    strands.forEach { (strandColor, amp, phaseOffset) ->
                        strandPath.reset()
                        val steps = 48
                        for (i in 0..steps) {
                            val x = (i / steps.toFloat()) * size.width
                            val y = midY + sin((i / steps.toFloat()) * 4f * PI.toFloat() + wavePhase + phaseOffset) * amp
                            if (i == 0) strandPath.moveTo(x, y) else strandPath.lineTo(x, y)
                        }
                        drawPath(strandPath, strandColor, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
                    }
                }
            }

            Box(modifier = Modifier.size(vinylSize), contentAlignment = Alignment.Center) {
                // Dual-ring luminous outer halo + iridescent dual-sweep holographic disc + synth arcs
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { rotationZ = spinAngle.value }
                        .clip(CircleShape)
                        .background(Color(0xFF0E1016))
                        .border(3.dp, Brush.sweepGradient(listOf(colors.primaryAccent, colors.secondaryAccent, colors.primaryAccent)), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        // Iridescent dual-sweep holographic sheen
                        drawCircle(
                            brush = Brush.sweepGradient(
                                listOf(
                                    colors.primaryAccent.copy(alpha = 0.22f),
                                    Color.White.copy(alpha = 0.14f),
                                    Color.Transparent,
                                    colors.secondaryAccent.copy(alpha = 0.22f),
                                    Color.White.copy(alpha = 0.12f),
                                    Color.Transparent,
                                    colors.primaryAccent.copy(alpha = 0.22f),
                                ),
                            ),
                            radius = r * 0.96f,
                        )
                        // 28 fine concentric micro-grooves
                        for (i in 1..28) {
                            drawCircle(Color.White.copy(alpha = if (i % 2 == 0) 0.08f else 0.035f), r * (0.54f + i * 0.015f), style = Stroke(0.75.dp.toPx()))
                        }
                        // Two subtle concentric glowing synth rings mid-disc
                        drawCircle(colors.primaryAccent.copy(alpha = 0.28f), r * 0.68f, style = Stroke(1.2.dp.toPx()))
                        drawCircle(colors.secondaryAccent.copy(alpha = 0.24f), r * 0.84f, style = Stroke(1.2.dp.toPx()))
                        // Segmented 270-degree outer equalizer/frequency tick arc
                        for (s in 0 until 24) {
                            val segStart = -135f + s * 11.25f
                            drawArc(
                                color = if (s % 2 == 0) colors.primaryAccent.copy(alpha = 0.72f) else colors.secondaryAccent.copy(alpha = 0.55f),
                                startAngle = segStart,
                                sweepAngle = 6.5f,
                                useCenter = false,
                                style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(vinylSize * 0.52f)
                            .clip(CircleShape)
                            .border(2.5.dp, Brush.linearGradient(listOf(colors.primaryAccent, colors.secondaryAccent)), CircleShape),
                    ) { artwork(Modifier.fillMaxSize()) }
                }

                PrecisionTonearm(colors, isPlaying, Modifier.fillMaxSize())
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp * uiScale),
            ) {
                BespokeStatsWithActionsRow(
                    statsText = realStatsForNerdsText,
                    style = PlayerInterfaceStyle.SYNTH_VINYL,
                    colors = colors,
                    likeStatus = likeStatus,
                    onShare = onShare,
                    onToggleLike = onToggleLike,
                )
                qualityPill()
                seekbar(Modifier.fillMaxWidth())
                Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.primaryAccent, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
                lyricsPreview()
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 66.dp * uiScale, sideButtonSize = 46.dp * uiScale,
                    outlinedSides = true,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
                volumeBar(Modifier.fillMaxWidth())
            }

            BespokePlayerUtilityDock(PlayerInterfaceStyle.SYNTH_VINYL, colors) {
                playerActions(PlayerInterfaceStyle.SYNTH_VINYL)
            }
        }
    }
}

@Composable
private fun HalfDiscVinylPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    realStatsForNerdsText: String?,
    isPlaying: Boolean,
    isLoading: Boolean,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable (PlayerInterfaceStyle) -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spinAngle = rememberSpinAngle(isPlaying, degreesPerSecond = 20f)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .playerInterfaceBackground(colors)
            .statusBarsPadding(),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val discCanvasHeight = (365.dp * uiScale).coerceAtMost(maxHeight * 0.47f)
        val discRadius = maxWidth * 0.56f
        val discDiameter = discRadius * 2f
        val discCenterX = maxWidth * 0.13f
        val discCenterY = discCanvasHeight * 0.45f

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerDragHandle(colors)
                Text(
                    queueSubtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(discCanvasHeight)
                    .clipToBounds(),
            ) {
                Box(
                    modifier = Modifier
                        .offset(x = discCenterX - discRadius, y = discCenterY - discRadius)
                        .size(discDiameter)
                        .graphicsLayer { rotationZ = spinAngle.value }
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                0f to Color(0xFF19191D),
                                0.68f to Color(0xFF0D0D0F),
                                0.94f to Color(0xFF17171B),
                                1f to Color(0xFF08080A),
                            ),
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    HalfDiscVinylDetails(Modifier.fillMaxSize())
                    Box(
                        modifier = Modifier
                            .size(discDiameter * 0.48f)
                            .clip(CircleShape)
                            .background(colors.pillSurface)
                            .border(2.dp, Color.White.copy(alpha = 0.55f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        artwork(Modifier.fillMaxSize())
                        Box(
                            Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(Color(0xFF858A92), Color(0xFF17181B), Color(0xFF050506)),
                                    ),
                                )
                                .border(1.dp, Color(0xFFB8BBC1), CircleShape),
                        )
                    }
                }

                HalfDiscPrecisionTonearm(
                    colors = colors,
                    isPlaying = isPlaying,
                    modifier = Modifier.fillMaxSize(),
                    discCenterX = discCenterX,
                    discCenterY = discCenterY,
                    discRadius = discRadius,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp * uiScale),
                ) {
                    BespokeStatsPill(
                        realStatsForNerdsText,
                        PlayerInterfaceStyle.HALF_DISC_VINYL,
                        colors,
                    )
                    qualityPill()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                song.title,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                song.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
                    }
                    lyricsPreview()
                }
                Spacer(Modifier.weight(1f))
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp * uiScale),
                ) {
                    seekbar(Modifier.fillMaxWidth())
                    TransportButtonsRow(
                        colors = colors,
                        isPlaying = isPlaying,
                        isLoading = isLoading,
                        playButtonSize = 62.dp * uiScale,
                        sideButtonSize = 44.dp * uiScale,
                        outlinedSides = true,
                        onPrevious = onPrevious,
                        onPlayPause = onPlayPause,
                        onNext = onNext,
                    )
                }
                Spacer(Modifier.weight(1f))
                volumeBar(Modifier.fillMaxWidth())
            }

            BespokePlayerUtilityDock(PlayerInterfaceStyle.HALF_DISC_VINYL, colors) {
                playerActions(PlayerInterfaceStyle.HALF_DISC_VINYL)
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 5-8. SIGNATURE PLAYER INTERFACES                                           */
/* -------------------------------------------------------------------------- */

@Composable
private fun HaloArchPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    statsText: String?,
    isPlaying: Boolean,
    isLoading: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable (PlayerInterfaceStyle) -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .playerInterfaceBackground(colors)
            .statusBarsPadding()
            .padding(horizontal = 18.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.06f)
        val archShape = RoundedCornerShape(
            topStart = 20.dp,
            topEnd = 20.dp,
            bottomStart = 180.dp,
            bottomEnd = 180.dp,
        )
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = 12.dp, bottom = 4.dp)
                        .shadow(18.dp, archShape, clip = false)
                        .clip(archShape)
                        .background(colors.cardSurface)
                        .border(
                            1.5.dp,
                            Brush.verticalGradient(
                                listOf(colors.primaryAccent.copy(alpha = 0.72f), colors.secondaryAccent.copy(alpha = 0.18f)),
                            ),
                            archShape,
                        ),
                ) {
                    artwork(Modifier.fillMaxSize())
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(7.dp * uiScale),
            ) {
                BespokeStatsWithActionsRow(
                    statsText, PlayerInterfaceStyle.HALO_ARCH, colors, likeStatus, onShare, onToggleLike,
                )
                TrackTitle(song, colors)
                qualityPill()
                seekbar(Modifier.fillMaxWidth())
                SignatureTransportRow(
                    colors, isPlaying, isLoading, shuffleEnabled, repeatMode,
                    onToggleShuffle, onPrevious, onPlayPause, onNext, onCycleRepeat,
                    scale = uiScale,
                )
                lyricsPreview()
                volumeBar(Modifier.fillMaxWidth())
                BespokePlayerUtilityDock(PlayerInterfaceStyle.HALO_ARCH, colors) {
                    playerActions(PlayerInterfaceStyle.HALO_ARCH)
                }
            }
        }
    }
}

@Composable
private fun TrackTitle(song: Song, colors: PlayerResolvedColors) {
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            song.title,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            song.artist,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SignatureTransportRow(
    colors: PlayerResolvedColors,
    isPlaying: Boolean,
    isLoading: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    onToggleShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onCycleRepeat: () -> Unit,
    scale: Float,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        IconButton(onClick = onToggleShuffle, modifier = Modifier.size(44.dp * scale)) {
            Icon(Icons.Rounded.Shuffle, "Shuffle", tint = if (shuffleEnabled) colors.primaryAccent else colors.textSecondary, modifier = Modifier.size(19.dp))
        }
        IconButton(onClick = onPrevious, modifier = Modifier.size(44.dp * scale)) {
            Icon(Icons.Rounded.SkipPrevious, "Previous", tint = colors.iconTint, modifier = Modifier.size(24.dp))
        }
        Box(
            modifier = Modifier
                .size(58.dp * scale)
                .shadow(10.dp, CircleShape, clip = false)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(colors.primaryAccent, colors.secondaryAccent)))
                .clickable(onClick = onPlayPause),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading) {
                CircularProgressIndicator(Modifier.size(24.dp), color = colors.onPrimaryAccent, strokeWidth = 2.5.dp)
            } else {
                Icon(
                    if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (isPlaying) "Pause" else "Play",
                    tint = colors.onPrimaryAccent,
                    modifier = Modifier.size(31.dp),
                )
            }
        }
        IconButton(onClick = onNext, modifier = Modifier.size(44.dp * scale)) {
            Icon(Icons.Rounded.SkipNext, "Next", tint = colors.iconTint, modifier = Modifier.size(24.dp))
        }
        IconButton(onClick = onCycleRepeat, modifier = Modifier.size(44.dp * scale)) {
            Icon(Icons.Rounded.Repeat, "Repeat", tint = if (repeatMode != 0) colors.primaryAccent else colors.textSecondary, modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
private fun VinylGrooves(
    colors: PlayerResolvedColors,
    modifier: Modifier = Modifier,
    accentRing: Boolean,
) {
    Canvas(modifier) {
        val radius = size.minDimension / 2f
        drawCircle(
            brush = Brush.sweepGradient(
                listOf(
                    colors.primaryAccent.copy(alpha = 0.18f),
                    Color.White.copy(alpha = 0.12f),
                    Color.Transparent,
                    colors.secondaryAccent.copy(alpha = 0.16f),
                    Color.White.copy(alpha = 0.08f),
                    Color.Transparent,
                    colors.primaryAccent.copy(alpha = 0.18f),
                ),
            ),
            radius = radius * 0.98f,
        )
        for (groove in 1..36) {
            val ringRadius = radius * (0.50f + groove * 0.013f)
            drawCircle(
                Color.White.copy(alpha = if (groove % 3 == 0) 0.105f else 0.045f),
                ringRadius,
                style = Stroke(if (groove % 3 == 0) 0.8.dp.toPx() else 0.45.dp.toPx()),
            )
        }
        drawCircle(
            colors.secondaryAccent.copy(alpha = 0.30f),
            radius * 0.48f,
            style = Stroke(1.dp.toPx()),
        )
        if (accentRing) {
            drawCircle(
                colors.primaryAccent.copy(alpha = 0.50f),
                radius * 0.94f,
                style = Stroke(1.2.dp.toPx()),
            )
        }
    }
}

@Composable
private fun PrecisionTonearm(
    colors: PlayerResolvedColors,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val armAngleDegrees by animateFloatAsState(
        targetValue = if (isPlaying) 20f else 90f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 190f),
        label = "rigid-tonearm-angle",
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val pivot = Offset(w * 0.94f, h * 0.08f)
        val armLength = size.minDimension * 0.87f
        val armEnd = Offset(pivot.x, pivot.y + armLength)
        val metal = Brush.linearGradient(
            listOf(Color(0xFF555C66), Color(0xFFF0F2F5), Color(0xFF7A828D), colors.secondaryAccent, Color(0xFF414750)),
            start = pivot,
            end = armEnd,
        )

        withTransform({ rotate(degrees = armAngleDegrees, pivot = pivot) }) {
            val counterweightTop = Offset(pivot.x, pivot.y - 36.dp.toPx())
            drawLine(
                Color.Black.copy(alpha = 0.55f),
                counterweightTop + Offset(2.dp.toPx(), 3.dp.toPx()),
                pivot + Offset(2.dp.toPx(), 3.dp.toPx()),
                16.dp.toPx(),
                StrokeCap.Round,
            )
            drawLine(metal, counterweightTop, pivot, 13.dp.toPx(), StrokeCap.Round)
            for (groove in 1..5) {
                val y = counterweightTop.y + (pivot.y - counterweightTop.y) * (groove / 6f)
                drawLine(Color(0xFF343941), Offset(pivot.x - 6.dp.toPx(), y), Offset(pivot.x + 6.dp.toPx(), y), 0.8.dp.toPx())
            }

            drawLine(
                Color.Black.copy(alpha = 0.46f),
                pivot + Offset(3.dp.toPx(), 4.dp.toPx()),
                armEnd + Offset(3.dp.toPx(), 4.dp.toPx()),
                8.dp.toPx(),
                StrokeCap.Round,
            )
            drawLine(metal, pivot, armEnd, 5.dp.toPx(), StrokeCap.Round)
            drawLine(Color.White.copy(alpha = 0.78f), pivot, armEnd, 0.8.dp.toPx(), StrokeCap.Round)

            val headshell = Path().apply {
                moveTo(armEnd.x - 9.dp.toPx(), armEnd.y - 3.dp.toPx())
                lineTo(armEnd.x + 8.dp.toPx(), armEnd.y - 5.dp.toPx())
                lineTo(armEnd.x + 5.dp.toPx(), armEnd.y + 8.dp.toPx())
                lineTo(armEnd.x - 7.dp.toPx(), armEnd.y + 7.dp.toPx())
                close()
            }
            drawPath(headshell, Brush.linearGradient(listOf(Color(0xFF242930), Color(0xFFD4D8DE), Color(0xFF3B424B))))
            drawCircle(Color(0xFFE8EBEF), 1.4.dp.toPx(), Offset(armEnd.x - 4.dp.toPx(), armEnd.y))
            drawCircle(Color(0xFFE8EBEF), 1.4.dp.toPx(), Offset(armEnd.x + 4.dp.toPx(), armEnd.y - 1.dp.toPx()))
            drawLine(
                Color(0xFFE0E4E9),
                Offset(armEnd.x, armEnd.y + 3.dp.toPx()),
                Offset(armEnd.x - 1.dp.toPx(), armEnd.y + 8.dp.toPx()),
                1.2.dp.toPx(),
                StrokeCap.Round,
            )
        }

        drawCircle(Color.Black.copy(alpha = 0.48f), 18.dp.toPx(), pivot + Offset(3.dp.toPx(), 4.dp.toPx()))
        drawCircle(
            brush = Brush.radialGradient(listOf(Color(0xFF747B85), Color(0xFF272B32), Color(0xFF08090C))),
            radius = 17.dp.toPx(),
            center = pivot,
        )
        drawCircle(Color(0xFFB9C0CA), 16.dp.toPx(), pivot, style = Stroke(1.2.dp.toPx()))
        drawCircle(colors.secondaryAccent.copy(alpha = 0.72f), 10.dp.toPx(), pivot, style = Stroke(0.9.dp.toPx()))
        drawCircle(Color(0xFFE0E4E9), 4.dp.toPx(), pivot)
    }
}

@Composable
private fun HalfDiscVinylDetails(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val radius = size.minDimension / 2f
        drawCircle(
            Color(0xFF26262B),
            radius = radius * 0.985f,
            style = Stroke(1.2.dp.toPx()),
        )
        drawCircle(
            Color.Black.copy(alpha = 0.78f),
            radius = radius * 0.965f,
            style = Stroke(1.4.dp.toPx()),
        )
        for (groove in 0 until 22) {
            val grooveRadius = radius * (0.51f + groove * 0.0205f)
            val grooveColor = if (groove % 2 == 0) {
                Color.White.copy(alpha = 0.09f)
            } else {
                Color.Black.copy(alpha = 0.62f)
            }
            drawCircle(
                grooveColor,
                radius = grooveRadius,
                style = Stroke(if (groove % 4 == 0) 0.8.dp.toPx() else 0.45.dp.toPx()),
            )
        }
        drawRect(
            Brush.linearGradient(
                colors = listOf(
                    Color.Transparent,
                    Color.White.copy(alpha = 0.12f),
                    Color.White.copy(alpha = 0.025f),
                    Color.Transparent,
                ),
                start = Offset(size.width * 0.10f, size.height * 0.10f),
                end = Offset(size.width * 0.92f, size.height * 0.76f),
            ),
        )
    }
}

@Composable
private fun HalfDiscPrecisionTonearm(
    colors: PlayerResolvedColors,
    isPlaying: Boolean,
    discCenterX: Dp,
    discCenterY: Dp,
    discRadius: Dp,
    modifier: Modifier = Modifier,
) {
    val armOffsetDegrees by animateFloatAsState(
        targetValue = if (isPlaying) 0f else -26f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 190f),
        label = "half-disc-tonearm-angle",
    )
    Canvas(modifier) {
        val pivot = Offset(size.width - 36.dp.toPx(), 52.dp.toPx())
        val center = Offset(discCenterX.toPx(), discCenterY.toPx())
        val targetRadius = discRadius.toPx() * 0.74f
        val targetAngle = 36f * PI.toFloat() / 180f
        val target = Offset(
            center.x + targetRadius * cos(targetAngle),
            center.y + targetRadius * sin(targetAngle),
        )
        val armLength = hypot(target.x - pivot.x, target.y - pivot.y)
        val playingAngle = atan2(target.y - pivot.y, target.x - pivot.x) * 180f / PI.toFloat()
        val armAngle = playingAngle + armOffsetDegrees
        val chrome = Brush.linearGradient(
            listOf(Color(0xFF555B64), Color(0xFFF4F5F7), Color(0xFF8A9099), Color(0xFF464B53)),
            start = pivot,
            end = target,
        )
        val housingTop = Offset(pivot.x - 23.dp.toPx(), pivot.y - 47.dp.toPx())
        val housingSize = Size(46.dp.toPx(), 94.dp.toPx())
        val housingRadius = CornerRadius(23.dp.toPx())

        drawRoundRect(
            Color.Black.copy(alpha = 0.38f),
            topLeft = housingTop + Offset(2.dp.toPx(), 4.dp.toPx()),
            size = housingSize,
            cornerRadius = housingRadius,
        )

        withTransform({ rotate(degrees = armAngle, pivot = pivot) }) {
            val armStart = pivot + Offset(5.dp.toPx(), 0f)
            val tubeEnd = pivot + Offset(armLength - 39.dp.toPx(), 0f)
            drawLine(
                Color.Black.copy(alpha = 0.5f),
                armStart + Offset(1.5.dp.toPx(), 2.dp.toPx()),
                tubeEnd + Offset(1.5.dp.toPx(), 2.dp.toPx()),
                8.dp.toPx(),
                StrokeCap.Round,
            )
            drawLine(chrome, armStart, tubeEnd, 6.5.dp.toPx(), StrokeCap.Round)
            drawLine(
                Color.White.copy(alpha = 0.88f),
                armStart + Offset(0f, -1.5.dp.toPx()),
                tubeEnd + Offset(0f, -1.5.dp.toPx()),
                0.8.dp.toPx(),
                StrokeCap.Round,
            )

            val jBend = Path().apply {
                moveTo(tubeEnd.x, tubeEnd.y)
                cubicTo(
                    pivot.x + armLength - 31.dp.toPx(),
                    pivot.y + 2.dp.toPx(),
                    pivot.x + armLength - 31.dp.toPx(),
                    pivot.y + 12.dp.toPx(),
                    pivot.x + armLength - 23.dp.toPx(),
                    pivot.y + 5.dp.toPx(),
                )
            }
            drawPath(jBend, chrome, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))

            val headshellTop = pivot + Offset(armLength - 30.dp.toPx(), -7.dp.toPx())
            drawRoundRect(
                Color.Black.copy(alpha = 0.55f),
                topLeft = headshellTop + Offset(1.dp.toPx(), 2.dp.toPx()),
                size = Size(30.dp.toPx(), 14.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
            drawRoundRect(
                Brush.linearGradient(
                    listOf(Color(0xFF27292D), Color(0xFF08090B), Color(0xFF1E2024)),
                    start = headshellTop,
                    end = headshellTop + Offset(30.dp.toPx(), 14.dp.toPx()),
                ),
                topLeft = headshellTop,
                size = Size(30.dp.toPx(), 14.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
            drawRoundRect(
                Color.White.copy(alpha = 0.28f),
                topLeft = headshellTop,
                size = Size(30.dp.toPx(), 14.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx()),
                style = Stroke(0.7.dp.toPx()),
            )
            drawCircle(Color(0xFFDCE0E5), 1.1.dp.toPx(), pivot + Offset(armLength - 24.dp.toPx(), -3.dp.toPx()))
            drawCircle(Color(0xFFDCE0E5), 1.1.dp.toPx(), pivot + Offset(armLength - 10.dp.toPx(), 3.dp.toPx()))

            drawLine(
                Color(0xFFBFC4CB),
                pivot + Offset(armLength - 2.dp.toPx(), 4.dp.toPx()),
                pivot + Offset(armLength, 0f),
                1.2.dp.toPx(),
                StrokeCap.Round,
            )
            drawCircle(Color.White, 1.7.dp.toPx(), pivot + Offset(armLength, 0f))
            if (isPlaying) {
                drawArc(
                    color = Color.White.copy(alpha = 0.75f),
                    startAngle = 205f,
                    sweepAngle = 82f,
                    useCenter = false,
                    topLeft = pivot + Offset(armLength - 10.dp.toPx(), -10.dp.toPx()),
                    size = Size(20.dp.toPx(), 20.dp.toPx()),
                    style = Stroke(0.8.dp.toPx()),
                )
            }
        }

        drawRoundRect(
            Brush.linearGradient(
                listOf(Color(0xFF0B0B0D), Color(0xFF222226), Color(0xFF111114)),
                start = housingTop,
                end = housingTop + Offset(housingSize.width, housingSize.height),
            ),
            topLeft = housingTop,
            size = housingSize,
            cornerRadius = housingRadius,
        )
        drawRoundRect(
            Color.White.copy(alpha = 0.17f),
            topLeft = housingTop,
            size = housingSize,
            cornerRadius = housingRadius,
            style = Stroke(1.dp.toPx()),
        )

        drawLine(
            Brush.linearGradient(listOf(Color(0xFF555B64), Color(0xFFE8EBEF), Color(0xFF737982))),
            Offset(pivot.x + 7.dp.toPx(), pivot.y - 35.dp.toPx()),
            Offset(pivot.x + 32.dp.toPx(), pivot.y - 42.dp.toPx()),
            8.dp.toPx(),
            StrokeCap.Round,
        )
        drawLine(
            Color.White.copy(alpha = 0.7f),
            Offset(pivot.x + 9.dp.toPx(), pivot.y - 37.dp.toPx()),
            Offset(pivot.x + 30.dp.toPx(), pivot.y - 43.dp.toPx()),
            0.9.dp.toPx(),
            StrokeCap.Round,
        )

        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0xFFE3E6EA), Color(0xFF858B94), Color(0xFF343941)),
                center = pivot,
                radius = 16.dp.toPx(),
            ),
            radius = 16.dp.toPx(),
            center = pivot,
        )
        drawCircle(Color(0xFFD6DAE0), 16.dp.toPx(), pivot, style = Stroke(1.dp.toPx()))
        drawCircle(Color(0xFF17191D), 9.dp.toPx(), pivot)
        drawCircle(Color(0xFF656B74), 8.dp.toPx(), pivot, style = Stroke(0.8.dp.toPx()))
        drawCircle(Color(0xFFB9BEC6), 1.5.dp.toPx(), pivot + Offset(-13.dp.toPx(), -29.dp.toPx()))
        drawCircle(Color(0xFFB9BEC6), 1.5.dp.toPx(), pivot + Offset(13.dp.toPx(), 29.dp.toPx()))
    }
}

/* -------------------------------------------------------------------------- */
