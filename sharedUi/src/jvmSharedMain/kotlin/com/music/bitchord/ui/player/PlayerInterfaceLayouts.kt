package com.music.bitchord.ui.player

import androidx.compose.animation.core.FastOutSlowInEasing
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
import kotlin.math.cos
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
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.EDITORIAL_GLASS -> EditorialGlassPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.CASSETTE_DECK -> CassetteDeckPlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.PHANTOM_TURNTABLE -> PhantomTurntablePlayerLayout(
            colors, song, queueSubtitle, realStatsForNerdsText, isPlaying, isLoading, likeStatus,
            artwork, qualityPill, lyricsPreview, seekbar, volumeBar, playerActions,
            onToggleLike, onShare, onPlayPause, onNext, onPrevious, modifier,
        )
        PlayerInterfaceStyle.SYNTH_VINYL -> SynthVinylPlayerLayout(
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

            PlayerInterfaceStyle.EDITORIAL_GLASS -> {
                val glassBorder = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.34f), colors.primaryAccent.copy(alpha = 0.28f)),
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(colors.controlSurface)
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(1.dp, glassBorder, CircleShape)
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
                        .clip(CircleShape)
                        .background(if (isLiked) colors.primaryAccent.copy(alpha = 0.22f) else colors.controlSurface)
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(
                            width = 1.dp,
                            brush = if (isLiked) {
                                Brush.verticalGradient(listOf(colors.primaryAccent, colors.secondaryAccent))
                            } else {
                                glassBorder
                            },
                            shape = CircleShape,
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

            PlayerInterfaceStyle.PHANTOM_TURNTABLE -> {
                val podShape = RoundedCornerShape(12.dp)
                val podBorder = Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.28f), colors.primaryAccent.copy(alpha = 0.35f)),
                )
                Box(
                    modifier = Modifier
                        .size(width = 38.dp, height = 36.dp)
                        .shadow(4.dp, podShape, clip = false)
                        .clip(podShape)
                        .background(colors.controlSurface)
                        .border(1.dp, podBorder, podShape)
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
                        .size(width = 38.dp, height = 36.dp)
                        .shadow(4.dp, podShape, clip = false)
                        .clip(podShape)
                        .background(if (isLiked) colors.primaryAccent.copy(alpha = 0.22f) else colors.controlSurface)
                        .border(
                            width = 1.dp,
                            brush = if (isLiked) {
                                Brush.linearGradient(listOf(colors.primaryAccent, colors.secondaryAccent))
                            } else {
                                podBorder
                            },
                            shape = podShape,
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

            PlayerInterfaceStyle.SYNTH_VINYL, PlayerInterfaceStyle.UMTIFY_DEFAULT -> {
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
            PlayerInterfaceStyle.EDITORIAL_GLASS -> {
                Box(
                    modifier = modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.pillSurface.copy(alpha = 0.78f))
                        .border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(10.dp))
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
            PlayerInterfaceStyle.PHANTOM_TURNTABLE -> {
                Row(
                    modifier = modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.pillSurface)
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(colors.primaryAccent))
                    content()
                }
            }
            PlayerInterfaceStyle.SYNTH_VINYL -> {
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
        PlayerInterfaceStyle.ARCH_DROP, PlayerInterfaceStyle.PHANTOM_TURNTABLE, PlayerInterfaceStyle.SYNTH_VINYL -> CircleShape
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
        if (style == PlayerInterfaceStyle.PHANTOM_TURNTABLE) {
            PhantomHardwareKeyRow(colors, likeStatus, onShare, onToggleLike)
        } else {
            ShareAndLikeRow(colors, likeStatus, onShare, onToggleLike)
        }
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
                        Icon(Icons.Rounded.SkipPrevious, "Previous", tint = colors.onControlSurface, modifier = Modifier.size(26.dp))
                    }
                    Tactile3DCircleButton(66.dp, colors, true, onPlayPause) {
                        if (isLoading) {
                            CircularProgressIndicator(Modifier.size(24.dp), color = colors.onPrimaryAccent, strokeWidth = 2.5.dp)
                        } else {
                            Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play", tint = colors.onPrimaryAccent, modifier = Modifier.size(32.dp))
                        }
                    }
                    Tactile3DCircleButton(50.dp, colors, false, onNext) {
                        Icon(Icons.Rounded.SkipNext, "Next", tint = colors.onControlSurface, modifier = Modifier.size(26.dp))
                    }
                }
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
    CompositionLocalProvider(LocalContentColor provides colors.onDockSurface) {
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
                        .background(colors.dockSurface)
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
                        .background(colors.dockSurface)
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
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.dockSurface)
                        .border(1.dp, colors.primaryAccent.copy(alpha = 0.28f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { content() }
            }
            ActionDockStyle.GLASS_RIBBON -> {
                Column(
                    modifier = modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(colors.dockSurface.copy(alpha = 0.78f))
                        .border(1.dp, colors.cardBorder, RoundedCornerShape(22.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { content() }
            }
        }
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
private fun PhantomHardwareKeyRow(
    colors: PlayerResolvedColors,
    likeStatus: LikeStatus,
    onShare: () -> Unit,
    onToggleLike: () -> Unit,
) {
    val isLiked = likeStatus == LikeStatus.LIKE
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.controlSurface)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                .clickable(onClick = onShare),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Share, "Share", tint = colors.onControlSurface, modifier = Modifier.size(18.dp))
        }
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (isLiked) colors.primaryAccent.copy(alpha = 0.22f) else colors.controlSurface)
                .border(1.dp, if (isLiked) colors.primaryAccent else Color.White.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                .clickable(onClick = onToggleLike),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                "Like",
                tint = if (isLiked) colors.primaryAccent else colors.onControlSurface,
                modifier = Modifier.size(18.dp),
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
                drawCircle(Color.Black.copy(alpha = 0.55f), r, center = Offset(center.x + 4.dp.toPx(), center.y + 5.dp.toPx()))
                drawCircle(Color.White.copy(alpha = 0.12f), r, center = Offset(center.x - 2.dp.toPx(), center.y - 2.dp.toPx()))
            }
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(fill.copy(alpha = 1f), fill.copy(alpha = 0.84f))))
            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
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
                AdaptivePlayerActionDock(ActionDockStyle.SOFT_CAPSULE_PILL, colors) { playerActions() }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 2. EDITORIAL GLASS                                                         */
/* -------------------------------------------------------------------------- */

@Composable
private fun EditorialGlassPlayerLayout(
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
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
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
                BespokeStatsWithActionsRow(
                    statsText = realStatsForNerdsText,
                    style = PlayerInterfaceStyle.EDITORIAL_GLASS,
                    colors = colors,
                    likeStatus = likeStatus,
                    onShare = onShare,
                    onToggleLike = onToggleLike,
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(song.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold), color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artist, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                lyricsPreview()
                seekbar(Modifier.fillMaxWidth())
                qualityPill()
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
/* 3. CASSETTE DECK (1:1 Larger Cover + Dual-Deck Metallic Console Bar)       */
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
                AdaptivePlayerActionDock(ActionDockStyle.DECK_SEGMENTED, colors) { playerActions() }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
/* 4. PHANTOM TURNTABLE (Larger Plinth, 56% Cover, Pitch Rail, Contrast-Safe) */
/* -------------------------------------------------------------------------- */

@Composable
private fun PhantomTurntablePlayerLayout(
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
    playerActions: @Composable () -> Unit,
    onToggleLike: () -> Unit,
    onShare: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spinAngle = rememberSpinAngle(isPlaying = isPlaying, degreesPerSecond = 20f)
    val armAngle by animateFloatAsState(targetValue = if (isPlaying) 0f else -22f, animationSpec = tween(480))

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
            .statusBarsPadding()
            .padding(horizontal = 12.dp),
    ) {
        val uiScale = (maxHeight / 780.dp).coerceIn(0.76f, 1.08f)
        val plinthSize = (maxWidth - 24.dp).coerceAtMost(maxHeight * 0.42f)
        val platterSize = plinthSize - 22.dp

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PlayerDragHandle(colors)
                Text(queueSubtitle, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1)
            }

            // Two-tone Brushed Titanium & Matte Obsidian Plinth + Pitch Rail + 56% Cover Platter
            Box(
                modifier = Modifier
                    .size(plinthSize)
                    .shadow(20.dp, RoundedCornerShape(32.dp), clip = false)
                    .clip(RoundedCornerShape(32.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF23262E), Color(0xFF121418))))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(32.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val m = 14.dp.toPx()
                    listOf(Offset(m, m), Offset(size.width - m, m), Offset(m, size.height - m), Offset(size.width - m, size.height - m)).forEach { c ->
                        drawCircle(Color(0xFF343842), 3.dp.toPx(), center = c)
                    }

                    val strobeRadius = (platterSize.toPx() / 2f) + 5.dp.toPx()
                    for (i in 0 until 48) {
                        val rad = (i * (360.0 / 48.0)) * PI / 180.0
                        val dotPos = Offset(center.x + (strobeRadius * cos(rad)).toFloat(), center.y + (strobeRadius * sin(rad)).toFloat())
                        drawCircle(colors.primaryAccent.copy(alpha = 0.50f), 1.3.dp.toPx(), center = dotPos)
                    }
                }

                Box(
                    modifier = Modifier
                        .size(platterSize)
                        .graphicsLayer { rotationZ = spinAngle.value }
                        .clip(CircleShape)
                        .background(Brush.radialGradient(listOf(Color(0xFF1A1D24), Color(0xFF0C0D11))))
                        .border(1.5.dp, Color.White.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val r = size.minDimension / 2f
                        for (i in 1..16) {
                            drawCircle(Color.White.copy(alpha = if (i % 2 == 0) 0.07f else 0.03f), r * (0.58f + i * 0.024f), style = Stroke(0.8.dp.toPx()))
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(platterSize * 0.56f)
                            .clip(CircleShape)
                            .border(2.5.dp, Color(0xFFB6BCC8), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        artwork(Modifier.fillMaxSize())
                        Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFE0E4EC)))
                    }
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pivot = Offset(size.width * 0.87f, size.height * 0.15f)
                    drawCircle(Color(0xFF282C34), 14.dp.toPx(), center = pivot)
                    drawCircle(Color(0xFF9EA4B0), 14.dp.toPx(), center = pivot, style = Stroke(1.5.dp.toPx()))
                    rotate(degrees = armAngle, pivot = pivot) {
                        val counterEnd = Offset(pivot.x + 12.dp.toPx(), pivot.y - 12.dp.toPx())
                        drawLine(Color(0xFF7B8290), pivot, counterEnd, strokeWidth = 8.dp.toPx(), cap = StrokeCap.Butt)
                        val tip = Offset(pivot.x - size.width * 0.24f, pivot.y + size.height * 0.48f)
                        drawLine(Color.Black.copy(alpha = 0.45f), Offset(pivot.x + 2.dp.toPx(), pivot.y + 3.dp.toPx()), Offset(tip.x + 2.dp.toPx(), tip.y + 3.dp.toPx()), strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
                        drawLine(Color(0xFFC2C8D4), pivot, tip, strokeWidth = 3.8.dp.toPx(), cap = StrokeCap.Round)
                        drawCircle(colors.primaryAccent, 4.5.dp.toPx(), center = tip)
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp * uiScale),
            ) {
                BespokeStatsWithActionsRow(
                    statsText = realStatsForNerdsText,
                    style = PlayerInterfaceStyle.PHANTOM_TURNTABLE,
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Tactile3DCircleButton(52.dp * uiScale, colors, false, onPrevious) {
                        Icon(Icons.Rounded.SkipPrevious, "Previous", tint = colors.onControlSurface, modifier = Modifier.size(26.dp))
                    }
                    Tactile3DCircleButton(70.dp * uiScale, colors, true, onPlayPause) {
                        if (isLoading) {
                            CircularProgressIndicator(Modifier.size(26.dp), color = colors.onPrimaryAccent, strokeWidth = 2.5.dp)
                        } else {
                            Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play", tint = colors.onPrimaryAccent, modifier = Modifier.size(34.dp))
                        }
                    }
                    Tactile3DCircleButton(52.dp * uiScale, colors, false, onNext) {
                        Icon(Icons.Rounded.SkipNext, "Next", tint = colors.onControlSurface, modifier = Modifier.size(26.dp))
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
/* 5. SYNTH VINYL                                                             */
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
    playerActions: @Composable () -> Unit,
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
    val armAngle by animateFloatAsState(targetValue = if (isPlaying) 0f else 18f, animationSpec = tween(420))

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.bgTop, colors.bgMid, colors.bgBottom)))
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

                // Articulated 3D Futuristic Synth Tonearm (bottom-right gimbal + dual-beam shaft + prism headshell)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pivot = Offset(size.width * 0.90f, size.height * 0.84f)
                    // 3D layered gimbal pivot base
                    drawCircle(Color.Black.copy(alpha = 0.55f), 14.dp.toPx(), center = Offset(pivot.x + 2.dp.toPx(), pivot.y + 3.dp.toPx()))
                    drawCircle(Color(0xFF232732), 13.dp.toPx(), center = pivot)
                    drawCircle(colors.primaryAccent.copy(alpha = 0.85f), 13.dp.toPx(), center = pivot, style = Stroke(1.5.dp.toPx()))
                    drawCircle(Color(0xFFD0D6E2), 5.dp.toPx(), center = pivot)
                    rotate(degrees = armAngle, pivot = pivot) {
                        val counterEnd = Offset(pivot.x + 11.dp.toPx(), pivot.y + 8.dp.toPx())
                        drawLine(Color(0xFF6B7282), pivot, counterEnd, strokeWidth = 7.dp.toPx(), cap = StrokeCap.Butt)
                        val tip = Offset(size.width * 0.56f, size.height * 0.77f)
                        drawLine(Color.Black.copy(alpha = 0.45f), Offset(pivot.x + 2.dp.toPx(), pivot.y + 3.dp.toPx()), Offset(tip.x + 2.dp.toPx(), tip.y + 3.dp.toPx()), strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
                        drawLine(Color(0xFFC0C6D4), pivot, tip, strokeWidth = 3.8.dp.toPx(), cap = StrokeCap.Round)
                        drawLine(colors.secondaryAccent.copy(alpha = 0.85f), pivot, tip, strokeWidth = 1.4.dp.toPx(), cap = StrokeCap.Round)
                        // Prism cartridge headshell + glowing stylus tip
                        drawCircle(Color(0xFF1A1D24), 6.dp.toPx(), center = tip)
                        drawCircle(colors.primaryAccent, 3.5.dp.toPx(), center = tip)
                    }
                }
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

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(Brush.horizontalGradient(listOf(colors.primaryAccent.copy(alpha = 0.20f), colors.secondaryAccent.copy(alpha = 0.14f))))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) { playerActions() }
            }
        }
    }
}

/* -------------------------------------------------------------------------- */
