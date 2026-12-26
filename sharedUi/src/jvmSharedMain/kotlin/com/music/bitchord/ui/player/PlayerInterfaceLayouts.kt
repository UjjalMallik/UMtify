package com.music.bitchord.ui.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import com.music.bitchord.ui.rememberIsForeground
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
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
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import kotlin.math.PI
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
    likeStatus: LikeStatus,
    artwork: @Composable (Modifier) -> Unit,
    qualityPill: @Composable () -> Unit,
    lyricsPreview: @Composable () -> Unit,
    seekbar: @Composable (Modifier) -> Unit,
    volumeBar: @Composable (Modifier) -> Unit,
    playerActions: @Composable (PlayerInterfaceStyle) -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    /** Offline Star — Downloads/Local Music only; see NowPlayingScreen. */
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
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
            starVisible = starVisible, isStarred = isStarred, onToggleStar = onToggleStar,
        )
        PlayerInterfaceStyle.CASSETTE_DECK -> CassetteDeckPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
            starVisible = starVisible, isStarred = isStarred, onToggleStar = onToggleStar,
        )
        PlayerInterfaceStyle.SYNTH_VINYL -> SynthVinylPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
            starVisible = starVisible, isStarred = isStarred, onToggleStar = onToggleStar,
        )
        PlayerInterfaceStyle.HALO_ARCH -> HaloArchPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading,
            likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
            starVisible = starVisible, isStarred = isStarred, onToggleStar = onToggleStar,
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
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
) {
    val isLiked = likeStatus == LikeStatus.LIKE
    // One favourite key, never two: permanent on-device files show the
    // Offline Star in the heart's place; online streams show the Heart.
    val favActive = if (starVisible) isStarred else isLiked
    val favIcon = when {
        starVisible && isStarred -> Icons.Rounded.Star
        starVisible -> Icons.Rounded.StarBorder
        isLiked -> Icons.Rounded.Favorite
        else -> Icons.Rounded.FavoriteBorder
    }
    val favDescription = when {
        starVisible && isStarred -> "Remove from Offline Star"
        starVisible -> "Add to Offline Star"
        isLiked -> "Unlike"
        else -> "Like"
    }
    val favOnClick = if (starVisible) onToggleStar else onToggleLike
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
                        .background(if (favActive) colors.primaryAccent.copy(alpha = 0.22f) else colors.controlSurface)
                        .border(
                            width = 1.dp,
                            color = colors.primaryAccent.copy(alpha = if (favActive) 0.9f else 0.45f),
                            shape = rightWingShape,
                        )
                        .clickable(onClick = favOnClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        favIcon,
                        favDescription,
                        tint = if (favActive) colors.primaryAccent else colors.onControlSurface,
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
                        .background(if (favActive) colors.primaryAccent.copy(alpha = 0.22f) else colors.controlSurface)
                        .border(
                            width = 1.dp,
                            brush = if (isLiked) {
                                Brush.verticalGradient(listOf(colors.primaryAccent, colors.secondaryAccent))
                            } else {
                                keyBorder
                            },
                            shape = keyShape,
                        )
                        .clickable(onClick = favOnClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        favIcon,
                        favDescription,
                        tint = if (favActive) colors.primaryAccent else colors.onControlSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            PlayerInterfaceStyle.SYNTH_VINYL,
            PlayerInterfaceStyle.HALO_ARCH,
            PlayerInterfaceStyle.UMTIFY_DEFAULT -> {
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
                            if (favActive) colors.primaryAccent.copy(alpha = 0.24f)
                            else colors.controlSurface.copy(alpha = 0.85f),
                        )
                        .border(1.5.dp, neonRing, CircleShape)
                        .clickable(onClick = favOnClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        favIcon,
                        favDescription,
                        tint = if (favActive) colors.primaryAccent else colors.onControlSurface,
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
            PlayerInterfaceStyle.HALO_ARCH -> {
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
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
) {
    val artShape: Shape = when (style) {
        PlayerInterfaceStyle.ARCH_DROP, PlayerInterfaceStyle.SYNTH_VINYL -> CircleShape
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
        ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike, starVisible, isStarred, onToggleStar)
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
            PlayerInterfaceStyle.HALO_ARCH -> {
                HaloArchTransportRow(
                    colors, isPlaying, isLoading,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
            }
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
    val foreground = rememberIsForeground()
    LaunchedEffect(isPlaying, degreesPerSecond, foreground) {
        if (!isPlaying || !foreground) return@LaunchedEffect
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
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
) {
    val isLiked = likeStatus == LikeStatus.LIKE
    // One favourite key, never two: Star for on-device files, Heart online.
    val favActive = if (starVisible) isStarred else isLiked
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onShare, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Rounded.Share, "Share", tint = colors.iconTint.copy(alpha = 0.85f), modifier = Modifier.size(19.dp))
        }
        IconButton(
            onClick = if (starVisible) onToggleStar else onToggleLike,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(
                when {
                    starVisible && isStarred -> Icons.Rounded.Star
                    starVisible -> Icons.Rounded.StarBorder
                    isLiked -> Icons.Rounded.Favorite
                    else -> Icons.Rounded.FavoriteBorder
                },
                when {
                    starVisible && isStarred -> "Remove from Offline Star"
                    starVisible -> "Add to Offline Star"
                    isLiked -> "Unlike"
                    else -> "Like"
                },
                tint = if (favActive) colors.primaryAccent else colors.iconTint.copy(alpha = 0.85f),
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
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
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
                ) {
                    artwork(Modifier.fillMaxSize())
                    com.music.bitchord.ui.components.CoverQualityBadge(
                        song = song,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(24.dp),
                        size = 48.dp,
                    )
                }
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
                    starVisible = starVisible,
                    isStarred = isStarred,
                    onToggleStar = onToggleStar,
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
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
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
            ) {
                artwork(Modifier.fillMaxSize())
                    com.music.bitchord.ui.components.CoverQualityBadge(
                        song = song,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                        size = 48.dp,
                    )
            }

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
                    starVisible = starVisible,
                    isStarred = isStarred,
                    onToggleStar = onToggleStar,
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
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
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
                    com.music.bitchord.ui.components.CoverQualityBadge(
                        song = song,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                        size = 48.dp,
                    )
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
                    starVisible = starVisible,
                    isStarred = isStarred,
                    onToggleStar = onToggleStar,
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
private fun HaloArchPlayerLayout(
    colors: PlayerResolvedColors,
    song: Song,
    queueSubtitle: String,
    statsText: String?,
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
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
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
                    com.music.bitchord.ui.components.CoverQualityBadge(
                        song = song,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
                        size = 48.dp,
                    )
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().wrapContentHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(7.dp * uiScale),
            ) {
                BespokeStatsWithActionsRow(
                    statsText, PlayerInterfaceStyle.HALO_ARCH, colors, likeStatus, onShare, onToggleLike,
                    starVisible = starVisible, isStarred = isStarred, onToggleStar = onToggleStar,
                )
                TrackTitle(song, colors)
                qualityPill()
                seekbar(Modifier.fillMaxWidth())
                // Exactly three keys: Shuffle and Repeat live in the action
                // bar in the dock below, not flanking the transport.
                HaloArchTransportRow(
                    colors, isPlaying, isLoading,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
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

/**
 * The transport for the active custom interface, shared by the portrait
 * layouts, the lyrics footer and the landscape player so a style's keys look
 * the same however the phone is held. [PlayerInterfaceStyle.UMTIFY_DEFAULT]
 * is the caller's own [TransportRow], so it draws nothing here.
 */
@Composable
internal fun CustomTransportRow(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    isPlaying: Boolean,
    isLoading: Boolean,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    scale: Float = 1f,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        when (style) {
            PlayerInterfaceStyle.UMTIFY_DEFAULT -> Unit
            PlayerInterfaceStyle.HALO_ARCH -> HaloArchTransportRow(
                colors, isPlaying, isLoading,
                onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                scale = scale,
            )
            PlayerInterfaceStyle.ARCH_DROP -> Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(40.dp))
                    .background(colors.cardSurface)
                    .border(1.dp, colors.cardBorder, RoundedCornerShape(40.dp))
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                TransportButtonsRow(
                    colors, isPlaying, isLoading,
                    playButtonSize = 58.dp * scale, sideButtonSize = 42.dp * scale,
                    onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
                )
            }
            PlayerInterfaceStyle.CASSETTE_DECK -> TransportButtonsRow(
                colors, isPlaying, isLoading,
                playButtonSize = 60.dp * scale, sideButtonSize = 46.dp * scale,
                playShape = RoundedCornerShape(16.dp), sideShape = RoundedCornerShape(14.dp),
                onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
            )
            PlayerInterfaceStyle.SYNTH_VINYL -> TransportButtonsRow(
                colors, isPlaying, isLoading,
                playButtonSize = 66.dp * scale, sideButtonSize = 46.dp * scale,
                outlinedSides = true,
                onPrevious = onPrevious, onPlayPause = onPlayPause, onNext = onNext,
            )
        }
    }
}

/**
 * Halo Arch's transport: a split-arch triptych echoing the arched sleeve.
 *
 * Exactly three keys — Shuffle and Repeat live in the action bar below.
 * The centre Play/Pause key is a sculpted arch/stadium pill whose top
 * corners spring between a taller arch while playing and a softer stadium
 * while paused. The Previous/Next wing keys are mirrored half-arches:
 * fully rounded on the outer edge, nearly flat on the edge facing the
 * centre, so the three read as one architectural archway. Corners are
 * start/end based, so in RTL the wings mirror with the row instead of
 * pointing the wrong way. No blur or shader — tonal fills and hairlines
 * only, so it stays cheap at 120 Hz.
 */
@Composable
internal fun HaloArchTransportRow(
    colors: PlayerResolvedColors,
    isPlaying: Boolean,
    isLoading: Boolean,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    scale: Float = 1f,
) {
    // Floored so every key keeps a 48 dp touch target on short screens:
    // at 0.88 the wings are 51x49 dp and the centre 67x55 dp, and the
    // whole row is ~185 dp wide, clear of a 360 dp window.
    val keyScale = scale.coerceIn(0.88f, 1.06f)
    val haptics = rememberHaptics()
    val archTop by animateDpAsState(
        targetValue = if (isPlaying) 30.dp else 20.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "haloArchTopRadius",
    )
    val centreShape = RoundedCornerShape(
        topStart = archTop,
        topEnd = archTop,
        bottomStart = 20.dp,
        bottomEnd = 20.dp,
    )
    val centreInteraction = remember { MutableInteractionSource() }
    val centrePressed by centreInteraction.collectIsPressedAsState()
    val centrePressScale by animateFloatAsState(
        targetValue = if (centrePressed) 0.92f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "haloArchCentrePressScale",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp * keyScale),
    ) {
        HaloArchWingKey(
            colors = colors,
            icon = Icons.Rounded.SkipPrevious,
            contentDescription = "Previous",
            outerIsStart = true,
            scale = keyScale,
            onClick = {
                haptics.play(Haptic.SkipPrevious)
                onPrevious()
            },
        )
        Box(
            modifier = Modifier
                .size(width = 76.dp * keyScale, height = 62.dp * keyScale)
                .graphicsLayer {
                    scaleX = centrePressScale
                    scaleY = centrePressScale
                }
                .shadow(10.dp, centreShape, clip = false)
                .clip(centreShape)
                .background(
                    Brush.verticalGradient(
                        listOf(colors.primaryAccent, colors.secondaryAccent),
                    ),
                )
                .border(
                    width = 1.dp,
                    brush = Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.55f),
                            Color.White.copy(alpha = 0.08f),
                        ),
                    ),
                    shape = centreShape,
                )
                .clickable(
                    interactionSource = centreInteraction,
                    indication = ripple(color = Color.White.copy(alpha = 0.25f)),
                    onClick = {
                        haptics.play(if (isPlaying) Haptic.Pause else Haptic.Resume)
                        onPlayPause()
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = colors.onPrimaryAccent,
                    strokeWidth = 2.5.dp,
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = colors.onPrimaryAccent,
                    modifier = Modifier.size(32.dp * keyScale),
                )
            }
        }
        HaloArchWingKey(
            colors = colors,
            icon = Icons.Rounded.SkipNext,
            contentDescription = "Next",
            outerIsStart = false,
            scale = keyScale,
            onClick = {
                haptics.play(Haptic.SkipNext)
                onNext()
            },
        )
    }
}

/** One half-arch wing of [HaloArchTransportRow]; see its note on RTL. */
@Composable
private fun HaloArchWingKey(
    colors: PlayerResolvedColors,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    /** True for Previous: the rounded outer edge is the start edge. */
    outerIsStart: Boolean,
    scale: Float,
    onClick: () -> Unit,
) {
    val outer = 28.dp * scale
    val inner = 11.dp * scale
    val shape = if (outerIsStart) {
        RoundedCornerShape(
            topStart = outer,
            bottomStart = outer,
            topEnd = inner,
            bottomEnd = inner,
        )
    } else {
        RoundedCornerShape(
            topStart = inner,
            bottomStart = inner,
            topEnd = outer,
            bottomEnd = outer,
        )
    }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "haloArchWingPressScale",
    )
    Box(
        modifier = Modifier
            .size(width = 58.dp * scale, height = 56.dp * scale)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        colors.controlSurface.copy(alpha = 0.92f),
                        colors.controlSurface.copy(alpha = 0.72f),
                    ),
                ),
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.28f),
                        colors.primaryAccent.copy(alpha = 0.22f),
                    ),
                ),
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White.copy(alpha = 0.20f)),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = colors.onControlSurface,
            modifier = Modifier.size(27.dp * scale),
        )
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

/* -------------------------------------------------------------------------- */
