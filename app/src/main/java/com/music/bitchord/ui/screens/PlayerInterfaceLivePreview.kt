package com.music.bitchord.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.SeekbarStyle
import com.music.bitchord.ui.components.DefaultCoverTile
import com.music.bitchord.ui.player.CustomPlayerInterfaceLayout
import com.music.bitchord.ui.player.PlayerColorVariant
import com.music.bitchord.ui.player.PlayerInterfaceStyle
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.ui.player.PlayerResolvedColors
import com.music.bitchord.ui.player.rememberEditedSong
import com.music.bitchord.ui.player.resolvePlayerColors
import kotlin.math.abs
import kotlin.math.sin

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerInterfaceLivePreviewSheet(
    selectedStyle: PlayerInterfaceStyle,
    selectedColor: PlayerColorVariant,
    previewSong: Song?,
    seekbarStyle: SeekbarStyle,
    onDismiss: () -> Unit,
    onApply: (PlayerInterfaceStyle, PlayerColorVariant) -> Unit,
) {
    var pendingColor by remember(selectedColor) { mutableStateOf(selectedColor) }
    val styles = remember { PlayerInterfaceStyle.entries }
    val initialPage = styles.indexOf(selectedStyle).coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = initialPage) { styles.size }
    val currentStyle = styles[pagerState.currentPage]
    val colorsEnabled = currentStyle != PlayerInterfaceStyle.UMTIFY_DEFAULT
    val song = rememberEditedSong(previewSong ?: fallbackSong)
    val artworkUrl = PlayerPlatform.host.rememberRemoteArtworkUrl(song) ?: song.thumbnailUrl

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(maxHeight * 0.92f)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Player Interface & Colors",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    )
                    Text(
                        text = "Swipe to preview each player style",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = currentStyle.displayName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = styleSubtitle(currentStyle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                HorizontalPager(
                    state = pagerState,
                    pageSize = PageSize.Fill,
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    pageSpacing = 12.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                ) { page ->
                    val style = styles[page]
                    val pageDistance = abs(
                        pagerState.currentPage - page + pagerState.currentPageOffsetFraction,
                    )
                    val pageColors = resolvePlayerColors(
                        if (style == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
                            PlayerColorVariant.DYNAMIC_COVER
                        } else {
                            pendingColor
                        },
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val distance = pageDistance.coerceIn(0f, 1f)
                                val scale = 1f - distance * 0.055f
                                scaleX = scale
                                scaleY = scale
                                alpha = 1f - distance * 0.16f
                                shadowElevation = (18f * (1f - distance)).dp.toPx()
                            },
                        shape = RoundedCornerShape(24.dp),
                        color = if (style == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
                            MaterialTheme.colorScheme.background
                        } else {
                            pageColors.bgBottom
                        },
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (style == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
                                MaterialTheme.colorScheme.outlineVariant
                            } else {
                                pageColors.cardBorder
                            },
                        ),
                    ) {
                        LivePlayerStylePreview(
                            style = style,
                            colors = pageColors,
                            song = song,
                            artworkUrl = artworkUrl,
                            seekbarStyle = seekbarStyle,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    styles.indices.forEach { index ->
                        val selected = pagerState.currentPage == index
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 3.dp)
                                .size(if (selected) 7.dp else 5.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f),
                                ),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = if (colorsEnabled) "Color Theme · ${pendingColor.displayName}" else "Color Theme",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = if (colorsEnabled) 1f else 0.55f),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .height(58.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerColorVariant.entries.forEach { variant ->
                            val selected = colorsEnabled && pendingColor == variant
                            Column(
                                modifier = Modifier
                                    .width(58.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .alpha(if (colorsEnabled) 1f else 0.38f)
                                    .clickable(enabled = colorsEnabled) { pendingColor = variant }
                                    .padding(vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(31.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(variant.previewSecondary, variant.previewPrimary),
                                            ),
                                        )
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary
                                            else Color.White.copy(alpha = 0.24f),
                                            shape = CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (selected) {
                                        Box(
                                            Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(Color.White),
                                        )
                                    }
                                }
                                Text(
                                    text = variant.displayName,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (!colorsEnabled) {
                        Text(
                            text = "Color customization is off for UMtify (Default)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(onClick = { onApply(currentStyle, pendingColor) }) { Text("Apply") }
                }
            }
        }
    }
}

@Composable
private fun LivePlayerStylePreview(
    style: PlayerInterfaceStyle,
    colors: PlayerResolvedColors,
    song: Song,
    artworkUrl: String?,
    seekbarStyle: SeekbarStyle,
    modifier: Modifier = Modifier,
) {
    if (style == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
        DefaultPlayerStylePreview(song, artworkUrl, seekbarStyle, modifier)
        return
    }

    val previewProgress = 0.42f
    CustomPlayerInterfaceLayout(
        style = style,
        colors = colors,
        song = song,
        queueSubtitle = "Now playing",
        realStatsForNerdsText = null,
        isPlaying = true,
        isLoading = false,
        playbackProgress = { previewProgress },
        durationMs = 218_000L,
        shuffleEnabled = false,
        repeatMode = 0,
        likeStatus = LikeStatus.INDIFFERENT,
        artwork = { artModifier ->
            if (!artworkUrl.isNullOrBlank()) {
                AsyncImage(
                    model = artworkUrl,
                    contentDescription = song.title,
                    contentScale = ContentScale.Crop,
                    modifier = artModifier,
                )
            } else {
                DefaultCoverTile(modifier = artModifier, title = song.title)
            }
        },
        qualityPill = {},
        lyricsPreview = {},
        seekbar = { seekModifier ->
            SeekbarStyleMiniature(
                style = seekbarStyle,
                primary = colors.primaryAccent,
                track = colors.textSecondary.copy(alpha = 0.45f),
                modifier = seekModifier.height(24.dp),
                progress = previewProgress,
            )
        },
        volumeBar = {},
        playerActions = {},
        onToggleLike = {},
        onShare = {},
        onPlayPause = {},
        onNext = {},
        onPrevious = {},
        onToggleShuffle = {},
        onCycleRepeat = {},
        onSeekFraction = {},
        onSeekFinished = {},
        modifier = modifier,
    )
}

@Composable
private fun DefaultPlayerStylePreview(
    song: Song,
    artworkUrl: String?,
    seekbarStyle: SeekbarStyle,
    modifier: Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .background(
                MaterialTheme.colorScheme.background,
            )
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        val artSize = (maxHeight * 0.48f).coerceIn(110.dp, 210.dp)
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly,
        ) {
            Box(
                modifier = Modifier
                    .size(artSize)
                    .clip(RoundedCornerShape(18.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp)),
            ) {
                if (!artworkUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = artworkUrl,
                        contentDescription = song.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    DefaultCoverTile(modifier = Modifier.fillMaxSize(), title = song.title)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = song.title,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = song.artist,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SeekbarStyleMiniature(
                style = seekbarStyle,
                primary = MaterialTheme.colorScheme.primary,
                track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f),
                progress = 0.42f,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.FastRewind, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary)
                }
                Icon(Icons.Rounded.FastForward, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
internal fun SeekbarStyleMiniature(
    style: SeekbarStyle,
    primary: Color,
    track: Color,
    modifier: Modifier = Modifier,
    progress: Float = 0.58f,
) {
    Canvas(modifier.fillMaxWidth().height(22.dp)) {
        val centerY = size.height / 2f
        val splitX = size.width * progress.coerceIn(0f, 1f)
        val stroke = 2.dp.toPx()
        val inactive = track.copy(alpha = 0.75f)
        when (style) {
            SeekbarStyle.CLASSIC_WAVY -> {
                val path = Path().apply {
                    moveTo(0f, centerY)
                    for (step in 0..40) {
                        val x = splitX * step / 40f
                        lineTo(x, centerY + sin(x * 0.22f) * 3.dp.toPx())
                    }
                }
                drawPath(path, primary, style = Stroke(stroke, cap = StrokeCap.Round))
                drawLine(inactive, androidx.compose.ui.geometry.Offset(splitX, centerY), androidx.compose.ui.geometry.Offset(size.width, centerY), strokeWidth = stroke)
                drawCircle(primary, 3.dp.toPx(), androidx.compose.ui.geometry.Offset(splitX, centerY))
            }
            SeekbarStyle.FLUID_WAVEFORM, SeekbarStyle.SPECTRUM_EQUALIZER -> {
                val bars = if (style == SeekbarStyle.SPECTRUM_EQUALIZER) 24 else 14
                val step = size.width / bars
                repeat(bars) { index ->
                    val x = index * step + step * 0.5f
                    val wave = abs(sin(index * 0.82f))
                    val height = (4.dp.toPx() + wave * 12.dp.toPx())
                    val elapsed = x <= splitX
                    drawLine(
                        if (elapsed) primary else inactive,
                        androidx.compose.ui.geometry.Offset(x, centerY - height / 2f),
                        androidx.compose.ui.geometry.Offset(x, centerY + height / 2f),
                        strokeWidth = if (style == SeekbarStyle.SPECTRUM_EQUALIZER) 2.4.dp.toPx() else 2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
                drawLine(primary.copy(alpha = 0.35f), androidx.compose.ui.geometry.Offset(splitX, centerY - 8.dp.toPx()), androidx.compose.ui.geometry.Offset(splitX, centerY + 8.dp.toPx()), strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
                drawLine(primary, androidx.compose.ui.geometry.Offset(splitX, centerY - 8.dp.toPx()), androidx.compose.ui.geometry.Offset(splitX, centerY + 8.dp.toPx()), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            SeekbarStyle.DOUBLE_HELIX -> {
                for (direction in listOf(-1f, 1f)) {
                    val path = Path().apply {
                        moveTo(0f, centerY)
                        for (step in 0..40) {
                            val x = splitX * step / 40f
                            lineTo(x, centerY + sin(x * 0.22f) * 4.dp.toPx() * direction)
                        }
                    }
                    drawPath(path, primary.copy(alpha = if (direction < 0f) 0.48f else 1f), style = Stroke(stroke, cap = StrokeCap.Round))
                }
                drawLine(inactive, androidx.compose.ui.geometry.Offset(splitX, centerY), androidx.compose.ui.geometry.Offset(size.width, centerY), strokeWidth = 1.5.dp.toPx())
                drawCircle(primary, 3.dp.toPx(), androidx.compose.ui.geometry.Offset(splitX, centerY))
            }
            SeekbarStyle.HEARTBEAT_MONITOR, SeekbarStyle.HEARTBEAT_PULSE -> {
                val path = Path().apply {
                    moveTo(0f, centerY)
                    lineTo(splitX * 0.35f, centerY)
                    lineTo(splitX * 0.43f, centerY - 6.dp.toPx())
                    lineTo(splitX * 0.5f, centerY + 5.dp.toPx())
                    lineTo(splitX * 0.58f, centerY - 8.dp.toPx())
                    lineTo(splitX * 0.66f, centerY + 4.dp.toPx())
                    lineTo(splitX * 0.74f, centerY)
                    lineTo(splitX, centerY)
                }
                drawPath(path, primary, style = Stroke(stroke, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                drawLine(inactive, androidx.compose.ui.geometry.Offset(splitX, centerY), androidx.compose.ui.geometry.Offset(size.width, centerY), strokeWidth = 1.5.dp.toPx())
                drawCircle(primary, 3.dp.toPx(), androidx.compose.ui.geometry.Offset(splitX, centerY))
            }
            SeekbarStyle.NEON_DASH -> {
                val step = size.width / 8f
                repeat(8) { index ->
                    val startX = index * step
                    drawLine(if (startX <= splitX) primary else inactive, androidx.compose.ui.geometry.Offset(startX, centerY), androidx.compose.ui.geometry.Offset(startX + step * 0.62f, centerY), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                }
                drawLine(primary, androidx.compose.ui.geometry.Offset(splitX, centerY - 5.dp.toPx()), androidx.compose.ui.geometry.Offset(splitX, centerY + 5.dp.toPx()), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            SeekbarStyle.LIQUID_CAPSULE -> {
                val barHeight = 7.dp.toPx()
                drawRoundRect(Color.White.copy(alpha = 0.16f), topLeft = androidx.compose.ui.geometry.Offset(0f, centerY - barHeight / 2), size = androidx.compose.ui.geometry.Size(size.width, barHeight), cornerRadius = androidx.compose.ui.geometry.CornerRadius(barHeight / 2))
                drawRoundRect(primary.copy(alpha = 0.85f), topLeft = androidx.compose.ui.geometry.Offset(0f, centerY - barHeight / 2), size = androidx.compose.ui.geometry.Size(splitX, barHeight), cornerRadius = androidx.compose.ui.geometry.CornerRadius(barHeight / 2))
                drawLine(Color.White, androidx.compose.ui.geometry.Offset(splitX, centerY - 6.dp.toPx()), androidx.compose.ui.geometry.Offset(splitX, centerY + 6.dp.toPx()), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            }
            SeekbarStyle.LASER_COMET -> {
                drawLine(inactive.copy(alpha = 0.5f), androidx.compose.ui.geometry.Offset(0f, centerY), androidx.compose.ui.geometry.Offset(size.width, centerY), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(primary.copy(alpha = 0.28f), androidx.compose.ui.geometry.Offset(0f, centerY), androidx.compose.ui.geometry.Offset(splitX, centerY), strokeWidth = 8.dp.toPx(), cap = StrokeCap.Round)
                drawLine(primary, androidx.compose.ui.geometry.Offset(0f, centerY), androidx.compose.ui.geometry.Offset(splitX, centerY), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(primary.copy(alpha = 0.3f), 7.dp.toPx(), androidx.compose.ui.geometry.Offset(splitX, centerY))
                drawCircle(Color.White, 3.dp.toPx(), androidx.compose.ui.geometry.Offset(splitX, centerY))
            }
            SeekbarStyle.VINYL_GROOVE, SeekbarStyle.TACTILE_RULER -> {
                drawLine(inactive, androidx.compose.ui.geometry.Offset(0f, centerY), androidx.compose.ui.geometry.Offset(size.width, centerY), strokeWidth = 2.dp.toPx())
                val ticks = 36
                repeat(ticks + 1) { index ->
                    val x = size.width * index / ticks
                    val major = if (style == SeekbarStyle.TACTILE_RULER) index % 4 == 0 else index % 2 == 0
                    val height = if (major) 7.dp.toPx() else 3.dp.toPx()
                    drawLine(
                        if (x <= splitX) primary else inactive,
                        androidx.compose.ui.geometry.Offset(x, centerY - height / 2),
                        androidx.compose.ui.geometry.Offset(x, centerY + height / 2),
                        strokeWidth = if (style == SeekbarStyle.VINYL_GROOVE) 0.7.dp.toPx() else 1.2.dp.toPx(),
                    )
                }
                if (style == SeekbarStyle.VINYL_GROOVE) {
                    val radius = 4.dp.toPx()
                    val diamond = Path().apply {
                        moveTo(splitX, centerY - radius)
                        lineTo(splitX + radius, centerY)
                        lineTo(splitX, centerY + radius)
                        lineTo(splitX - radius, centerY)
                        close()
                    }
                    drawPath(diamond, primary)
                } else {
                    drawRoundRect(Color.White.copy(alpha = 0.9f), topLeft = androidx.compose.ui.geometry.Offset(splitX - 2.dp.toPx(), centerY - 8.dp.toPx()), size = androidx.compose.ui.geometry.Size(4.dp.toPx(), 16.dp.toPx()), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
                }
            }
            SeekbarStyle.NEON_ZIGZAG -> {
                val path = Path().apply {
                    moveTo(0f, centerY)
                    val teeth = 12
                    repeat(teeth) { index ->
                        val x = splitX * (index + 1) / teeth
                        lineTo(x - splitX / teeth * 0.5f, centerY + if (index % 2 == 0) -4.dp.toPx() else 4.dp.toPx())
                        lineTo(x, centerY)
                    }
                }
                drawPath(path, primary.copy(alpha = 0.32f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                drawPath(path, primary, style = Stroke(stroke, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                drawLine(inactive, androidx.compose.ui.geometry.Offset(splitX, centerY), androidx.compose.ui.geometry.Offset(size.width, centerY), strokeWidth = 1.5.dp.toPx())
                drawCircle(primary, 3.dp.toPx(), androidx.compose.ui.geometry.Offset(splitX, centerY))
            }
            SeekbarStyle.ORBITAL_BEADS -> {
                val beads = 28
                repeat(beads + 1) { index ->
                    val x = size.width * index / beads
                    val played = x <= splitX
                    val radius = if (played) 2.3.dp.toPx() else 1.3.dp.toPx()
                    if (played) drawCircle(primary.copy(alpha = 0.22f), radius * 2.2f, androidx.compose.ui.geometry.Offset(x, centerY))
                    drawCircle(if (played) primary else inactive, radius, androidx.compose.ui.geometry.Offset(x, centerY))
                }
                drawCircle(primary, radius = 5.dp.toPx(), center = androidx.compose.ui.geometry.Offset(splitX, centerY), style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

private val fallbackSong = Song(
    videoId = "player-preview",
    title = "Your music, your style",
    artist = "UMtify Player Preview",
    thumbnailUrl = null,
)

private fun styleSubtitle(style: PlayerInterfaceStyle): String = when (style) {
    PlayerInterfaceStyle.UMTIFY_DEFAULT -> "The original UMtify player"
    PlayerInterfaceStyle.ARCH_DROP -> "Sculpted arch with a circular sleeve"
    PlayerInterfaceStyle.EDITORIAL_GLASS -> "Editorial typography and layered glass"
    PlayerInterfaceStyle.CASSETTE_DECK -> "A tactile cassette-inspired control deck"
    PlayerInterfaceStyle.PHANTOM_TURNTABLE -> "Dark vinyl with a precision tonearm"
    PlayerInterfaceStyle.SYNTH_VINYL -> "Neon-lit synthwave turntable"
    PlayerInterfaceStyle.HALO_ARCH -> "Soft halo framing and curved progress"
    PlayerInterfaceStyle.CHRONO_PILLAR -> "Vertical pillar with a sculpted timeline"
    PlayerInterfaceStyle.ORBIT_GROOVE -> "Orbiting vinyl grooves and radial controls"
    PlayerInterfaceStyle.MASTER_TURNTABLE -> "Studio-grade turntable control surface"
}
