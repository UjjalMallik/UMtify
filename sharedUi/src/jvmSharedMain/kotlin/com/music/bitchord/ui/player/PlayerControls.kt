package com.music.bitchord.ui.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.isSpecified
import com.music.bitchord.data.model.ArtistCredit
import com.music.bitchord.data.model.CreditSegment
import com.music.bitchord.data.model.creditSegments
import com.music.bitchord.sharedui.resources.*

import org.jetbrains.compose.resources.DrawableResource
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.rememberIsForeground
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.theme.PlayerTones
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.listentogether.PartyMember
import com.music.bitchord.data.settings.TrackAnalysisState
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.model.Song
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * How long the shuffle glyph ignores further taps after one lands.
 *
 * Toggling shuffle replaces the upcoming stretch of the live queue. A second
 * tap while that command is crossing the session boundary could otherwise ask
 * to undo work that has not landed yet. One tap is all a toggle can usefully
 * mean in that window, so the rest are dropped rather than queued behind it.
 */
private const val SHUFFLE_TAP_WINDOW_MS = 400L
/**
 * The same gate for AutoPlay, held longer because its work is heavier: the
 * toggle crosses to the playback service, tears down the in-flight suggestion
 * load, and then either strips AutoPlay's tracks out of the queue or goes back
 * to the network for a fresh set of them.
 */
private const val AUTOPLAY_TAP_WINDOW_MS = 700L

/**
 * "Playing from …", "Played by …" or the radio station — what the player is
 * playing *out of*, in the words the caption uses.
 */
@Composable
private fun localizeOriginSource(source: String?): String? {
    if (source == null) return null
    return when {
        source.equals("Recents", ignoreCase = true) -> stringResource(Res.string.shelf_recents)
        source.equals("Listen again", ignoreCase = true) -> stringResource(Res.string.shelf_listen_again)
        source.equals("Quick picks", ignoreCase = true) -> stringResource(Res.string.shelf_quick_picks)
        source.equals("For you", ignoreCase = true) -> stringResource(Res.string.shelf_for_you)
        source.equals("Mixed for you", ignoreCase = true) -> stringResource(Res.string.shelf_mixed_for_you)
        source.equals("Downloads", ignoreCase = true) -> stringResource(Res.string.downloaded)
        source.equals("On Device", ignoreCase = true) || source.equals("Local Music", ignoreCase = true) -> stringResource(Res.string.on_device)
        source.equals("Charts", ignoreCase = true) -> stringResource(Res.string.shelf_charts)
        source.equals("Trending", ignoreCase = true) -> stringResource(Res.string.shelf_trending)
        source.equals("New releases", ignoreCase = true) -> stringResource(Res.string.shelf_new_releases)
        else -> source
    }
}

@Composable
internal fun playbackOriginText(song: Song, playedBy: String?): String =
    playedBy?.let {
        stringResource(Res.string.played_by, it)
    } ?: song.radioName?.let {
        stringResource(Res.string.playing_radio, it)
    } ?: stringResource(
        Res.string.playing_from,
        localizeOriginSource(song.playbackSource) ?: song.albumName ?: stringResource(Res.string.queue),
    )

/**
 * The small caption naming what the player is playing out of — see
 * [playbackOriginText]. Tappable, back to that place.
 */
@Composable
internal fun PlaybackOriginCaption(
    text: String,
    onClick: () -> Unit,
    textAlign: TextAlign,
    /** Inside the touch target, so it widens what a finger can hit. */
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            shadow = Shadow(
                color = Color.Black.copy(alpha = 0.55f),
                offset = Offset(0f, 1f),
                blurRadius = 4f,
            ),
        ),
        color = LocalPlayerTint.current,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(contentPadding),
    )
}

/**
 * The seek bar, with elapsed and total labels below it and an optional label
 * drawn over its center.
 */
@Composable
private fun StyledSeekBar(
    styleName: String,
    value: () -> Float,
    durationMs: Long,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    isPlaying: Boolean,
) {
    val tint = LocalPlayerTint.current
    val trackColor = tint.copy(alpha = 0.22f)
    val activeColor = tint
    var isDragging by remember { mutableStateOf(false) }
    val thumbScale by animateFloatAsState(
        targetValue = if (isDragging) 1.25f else 1f,
        animationSpec = spring(stiffness = 500f),
        label = "seekThumbScale",
    )
    val isHeartbeatMonitor = styleName == "HEARTBEAT_MONITOR"
    // Foreground + playing only: composition outlives screen-off, and the
    // heartbeat loop otherwise ran forever while composed, even paused.
    val foreground = rememberIsForeground()
    androidx.compose.runtime.DisposableEffect(isHeartbeatMonitor, foreground, isPlaying) {
        PlayerSettings.setSeekbarTelemetryListening(isHeartbeatMonitor && foreground && isPlaying)
        onDispose { PlayerSettings.setSeekbarTelemetryListening(false) }
    }
    var phase by remember { mutableFloatStateOf(0f) }
    var ecgPulse by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying, isDragging, isHeartbeatMonitor, foreground) {
        if (!(foreground && isPlaying && !isDragging)) {
            // Rest flat rather than freezing mid-pulse.
            ecgPulse = 0f
        } else {
            var last = 0L
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (last == 0L) 0f else ((nanos - last) / 1_000_000_000f).coerceIn(0f, 0.04f)
                    last = nanos
                    if (isPlaying && !isDragging) {
                        phase += dt * 3.2f
                    }
                    if (isHeartbeatMonitor) {
                        val target = if (isPlaying) {
                            (0.25f + PlayerSettings.bassEnergy() * 0.45f + PlayerSettings.beatIntensity() * 0.55f).coerceIn(0f, 1.2f)
                        } else 0f
                        ecgPulse += (target - ecgPulse) * 0.28f
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onValueChange(fraction)
                    onValueChangeFinished()
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onValueChange(fraction)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onValueChange(fraction)
                    },
                    onDragEnd = {
                        isDragging = false
                        onValueChangeFinished()
                    },
                    onDragCancel = {
                        isDragging = false
                        onValueChangeFinished()
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (isDragging) {
            val frac = value().coerceIn(0f, 1f)
            val scrubMs = (frac * durationMs).toLong()
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val xDp = (maxWidth * frac - 22.dp).coerceIn(0.dp, (maxWidth - 44.dp).coerceAtLeast(0.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Black.copy(alpha = 0.72f),
                    border = androidx.compose.foundation.BorderStroke(0.75.dp, Color.White.copy(alpha = 0.25f)),
                    modifier = Modifier.offset(x = xDp, y = (-26).dp),
                ) {
                    Text(
                        text = formatTime(scrubMs),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp),
        ) {
            val cy = size.height / 2f
            val progress = value().coerceIn(0f, 1f)
            val splitX = size.width * progress
            val motionAmp = if (isPlaying && !isDragging) 1f else 0.35f

            when (styleName) {
                "DOUBLE_HELIX" -> {
                    drawLine(trackColor, Offset(splitX, cy), Offset(size.width, cy), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                    val p1 = Path().apply { moveTo(0f, cy) }
                    val p2 = Path().apply { moveTo(0f, cy) }
                    var x = 0f
                    while (x <= splitX) {
                        val s = kotlin.math.sin(x * 0.11f - phase) * 5.5.dp.toPx() * motionAmp
                        p1.lineTo(x, cy + s)
                        p2.lineTo(x, cy - s)
                        x += 3f
                    }
                    drawPath(p2, color = activeColor.copy(alpha = 0.45f), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
                    drawPath(p1, color = activeColor, style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round))
                    // Glowing diamond thumb
                    val r = 5.5.dp.toPx() * thumbScale
                    val diamond = Path().apply {
                        moveTo(splitX, cy - r)
                        lineTo(splitX + r, cy)
                        lineTo(splitX, cy + r)
                        lineTo(splitX - r, cy)
                        close()
                    }
                    drawPath(diamond, color = activeColor)
                }
                "HEARTBEAT_MONITOR" -> {
                    drawLine(trackColor, Offset(splitX, cy), Offset(size.width, cy), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                    val ecg = Path().apply { moveTo(0f, cy) }
                    val baseAmp = if (isPlaying) (0.45f + ecgPulse * 0.80f) * 9.5.dp.toPx() else 0f
                    var cursorX = 0f
                    var beatIdx = 0
                    while (cursorX < splitX) {
                        // Deterministic pseudo-random per-beat morphology & spacing
                        val h1 = ((beatIdx * 1103515245 + 12345) ushr 16) and 0xFF
                        val h2 = ((beatIdx * 214013 + 2531011) ushr 16) and 0xFF
                        val gapScale = 0.65f + (h1 / 255f) * 0.90f
                        val clusterW = (36.dp.toPx() * gapScale).coerceAtLeast(22.dp.toPx())
                        val rScale = 0.42f + (h2 / 255f) * 0.58f
                        val isDoubleBeat = (h1 % 5 == 0)
                        val amp = baseAmp * rScale * (0.82f + 0.18f * kotlin.math.sin(phase * 0.8f + beatIdx))

                        val p1 = cursorX + clusterW * 0.15f
                        val qX = cursorX + clusterW * 0.30f
                        val rX = cursorX + clusterW * 0.36f
                        val sX = cursorX + clusterW * 0.43f
                        val tX = cursorX + clusterW * 0.60f
                        val endX = (cursorX + clusterW).coerceAtMost(splitX)

                        if (p1 <= splitX) ecg.lineTo(p1, cy - amp * 0.16f)
                        if (qX <= splitX) ecg.lineTo(qX, cy + amp * 0.22f)
                        if (rX <= splitX) ecg.lineTo(rX, cy - amp)
                        if (sX <= splitX) ecg.lineTo(sX, cy + amp * 0.36f)
                        if (tX <= splitX) ecg.lineTo(tX, cy - amp * 0.24f)
                        if (isDoubleBeat && cursorX + clusterW * 0.78f <= splitX) {
                            ecg.lineTo(cursorX + clusterW * 0.74f, cy - amp * 0.62f)
                            ecg.lineTo(cursorX + clusterW * 0.80f, cy + amp * 0.25f)
                        }
                        ecg.lineTo(endX, cy)
                        cursorX += clusterW
                        beatIdx++
                    }
                    drawPath(ecg, color = activeColor.copy(alpha = 0.28f), style = Stroke(width = 5.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(ecg, color = activeColor, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawCircle(activeColor.copy(alpha = 0.35f), radius = 7.5.dp.toPx() * thumbScale, center = Offset(splitX, cy))
                    drawCircle(Color.White, radius = 3.5.dp.toPx() * thumbScale, center = Offset(splitX, cy))
                }
                "LIQUID_CAPSULE" -> {
                    // LIQUID_CAPSULE ("Minimal Capsule")
                    val barH = 10.dp.toPx()
                    val top = cy - barH / 2f
                    val corner = CornerRadius(barH / 2f, barH / 2f)
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.14f),
                        topLeft = Offset(0f, top),
                        size = Size(size.width, barH),
                        cornerRadius = corner,
                    )
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.24f),
                        topLeft = Offset(0f, top),
                        size = Size(size.width, barH),
                        cornerRadius = corner,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    if (splitX > 0f) {
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = 0.45f), activeColor),
                                startY = top,
                                endY = top + barH,
                            ),
                            topLeft = Offset(0f, top),
                            size = Size(splitX, barH),
                            cornerRadius = corner,
                        )
                    }
                    // Vertical rounded capsule indicator
                    drawLine(
                        color = Color.White.copy(alpha = 0.32f),
                        start = Offset(splitX, cy - 10.dp.toPx() * thumbScale),
                        end = Offset(splitX, cy + 10.dp.toPx() * thumbScale),
                        strokeWidth = 8.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(splitX, cy - 9.5.dp.toPx() * thumbScale),
                        end = Offset(splitX, cy + 9.5.dp.toPx() * thumbScale),
                        strokeWidth = 4.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
                "HEARTBEAT_PULSE" -> {
                    drawLine(trackColor, Offset(splitX, cy), Offset(size.width, cy), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                    val ecg = Path().apply { moveTo(0f, cy) }
                    val zoneStart = (splitX - 56.dp.toPx()).coerceAtLeast(0f)
                    if (zoneStart > 0f) ecg.lineTo(zoneStart, cy)
                    var x = zoneStart
                    while (x <= splitX) {
                        val t = (x - zoneStart) / (splitX - zoneStart).coerceAtLeast(1f)
                        val env = kotlin.math.sin(t * kotlin.math.PI.toFloat())
                        val spike = kotlin.math.sin(x * 0.35f - phase * 1.4f) * 8.dp.toPx() * env * motionAmp
                        ecg.lineTo(x, cy + spike)
                        x += 2.5f
                    }
                    drawPath(ecg, color = activeColor, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))
                    drawCircle(activeColor.copy(alpha = 0.32f), radius = 7.5.dp.toPx() * thumbScale, center = Offset(splitX, cy))
                    drawCircle(activeColor, radius = 3.5.dp.toPx() * thumbScale, center = Offset(splitX, cy))
                }
                "NEON_DASH" -> {
                    val segs = 18
                    val segW = size.width / segs
                    val dashW = segW * 0.65f
                    for (i in 0 until segs) {
                        val sx = i * segW
                        drawLine(
                            color = if (sx <= splitX) activeColor else trackColor,
                            start = Offset(sx, cy),
                            end = Offset((sx + dashW).coerceAtMost(size.width), cy),
                            strokeWidth = 4.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                    drawLine(activeColor, Offset(splitX, cy - 7.dp.toPx() * thumbScale), Offset(splitX, cy + 7.dp.toPx() * thumbScale), strokeWidth = 3.2.dp.toPx(), cap = StrokeCap.Round)
                }
                "SPECTRUM_EQUALIZER" -> {
                    val bars = 42
                    val step = size.width / bars
                    for (i in 0 until bars) {
                        val x = i * step + step * 0.5f
                        val envelope = 0.2f + 0.8f * abs(sin(i * 0.61f + phase * 1.35f))
                        val height = (3.dp.toPx() + envelope * 13.dp.toPx()) *
                            if (isPlaying && !isDragging) 1f else 0.72f
                        drawLine(
                            color = if (x <= splitX) activeColor else trackColor,
                            start = Offset(x, cy - height / 2f),
                            end = Offset(x, cy + height / 2f),
                            strokeWidth = 2.2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                    drawLine(
                        activeColor.copy(alpha = 0.3f),
                        Offset(splitX, cy - 10.dp.toPx() * thumbScale),
                        Offset(splitX, cy + 10.dp.toPx() * thumbScale),
                        strokeWidth = 8.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        activeColor,
                        Offset(splitX, cy - 9.dp.toPx() * thumbScale),
                        Offset(splitX, cy + 9.dp.toPx() * thumbScale),
                        strokeWidth = 2.6.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
                "ORBITAL_BEADS" -> {
                    val beads = (size.width / 9.dp.toPx()).toInt().coerceIn(12, 72)
                    for (i in 0..beads) {
                        val x = size.width * i / beads
                        val elapsed = x <= splitX
                        val pulse = if (elapsed && isPlaying && !isDragging) {
                            1f + 0.18f * sin(phase * 2f + i * 0.35f)
                        } else 1f
                        val radius = if (elapsed) 2.6.dp.toPx() else 1.6.dp.toPx()
                        if (elapsed) {
                            drawCircle(
                                color = activeColor.copy(alpha = 0.2f),
                                radius = radius * 2.2f * pulse,
                                center = Offset(x, cy),
                            )
                        }
                        drawCircle(
                            color = if (elapsed) activeColor else trackColor,
                            radius = radius * pulse,
                            center = Offset(x, cy),
                        )
                    }
                    drawCircle(
                        color = activeColor.copy(alpha = 0.22f),
                        radius = 9.dp.toPx() * thumbScale,
                        center = Offset(splitX, cy),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 5.dp.toPx() * thumbScale,
                        center = Offset(splitX, cy),
                        style = Stroke(width = 1.6.dp.toPx()),
                    )
                    drawCircle(activeColor, 1.5.dp.toPx(), Offset(splitX, cy))
                }
                "TACTILE_RULER" -> {
                    val tickCount = (size.width / 5.dp.toPx()).toInt().coerceAtLeast(1)
                    drawLine(trackColor.copy(alpha = 0.55f), Offset(0f, cy), Offset(size.width, cy), strokeWidth = 1.5.dp.toPx())
                    for (i in 0..tickCount) {
                        val x = size.width * i / tickCount
                        val major = i % 5 == 0
                        val medium = i % 5 == 2
                        val tickHeight = when {
                            major -> 10.dp.toPx()
                            medium -> 7.dp.toPx()
                            else -> 4.dp.toPx()
                        }
                        drawLine(
                            color = if (x <= splitX) activeColor else trackColor,
                            start = Offset(x, cy - tickHeight / 2f),
                            end = Offset(x, cy + tickHeight / 2f),
                            strokeWidth = if (major) 1.4.dp.toPx() else 0.8.dp.toPx(),
                        )
                    }
                    drawRoundRect(
                        color = Color.Black.copy(alpha = 0.3f),
                        topLeft = Offset(splitX - 4.dp.toPx() * thumbScale, cy - 8.dp.toPx() * thumbScale + 1.dp.toPx()),
                        size = Size(8.dp.toPx() * thumbScale, 16.dp.toPx() * thumbScale),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            listOf(Color.White, activeColor.copy(alpha = 0.85f), activeColor.copy(alpha = 0.55f)),
                            startY = cy - 8.dp.toPx() * thumbScale,
                            endY = cy + 8.dp.toPx() * thumbScale,
                        ),
                        topLeft = Offset(splitX - 3.dp.toPx() * thumbScale, cy - 8.dp.toPx() * thumbScale),
                        size = Size(6.dp.toPx() * thumbScale, 16.dp.toPx() * thumbScale),
                        cornerRadius = CornerRadius(2.dp.toPx()),
                    )
                    drawLine(
                        Color.White.copy(alpha = 0.8f),
                        Offset(splitX, cy - 5.dp.toPx() * thumbScale),
                        Offset(splitX, cy + 5.dp.toPx() * thumbScale),
                        strokeWidth = 0.7.dp.toPx(),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerScrubber(
    /**
     * Where the handle is. Read inside the bar's draw and inside the elapsed
     * label, never during this composable's own composition, so a position tick
     * redraws the rail and rewrites one timestamp instead of recomposing the
     * scrubber or the player it sits in.
     */
    shown: () -> Float,
    durationMs: Long,
    /** The wave flows while the music does, and settles flat when it stops. */
    isPlaying: Boolean,
    /** A version switch's wait, drawn along the rail — see [WavySeekBar.loading]. */
    loading: Boolean,
    /** An analysed Automix handoff, whose pulse claims the bar. */
    mixing: Boolean,
    transitionWindow: ClosedFloatingPointRange<Float>?,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    centerLabel: @Composable BoxScope.() -> Unit = {},
) {
    // Held as a State and read only inside the bar's draw: the blend republishes
    // every fade tick, and collecting it by value here would recompose the
    // scrubber and its labels thirty times a second for a change only the
    // canvas needs.
    val mixBlend = PlayerSettings.smartMixBlend.collectAsStateWithLifecycle()
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val seekbarStyleName by PlayerSettings.seekbarStyleName.collectAsStateWithLifecycle()
    // One clock for the bar and the "Mixing" label, so they breathe on the same beat.
    val mixPulse = rememberMixPulse({ mixBlend.value }, enabled = !reduceAnimation)
    Column(Modifier.fillMaxWidth()) {
        if (seekbarStyleName != "CLASSIC_WAVY") {
            StyledSeekBar(
                styleName = seekbarStyleName,
                value = shown,
                durationMs = durationMs,
                onValueChange = onScrub,
                onValueChangeFinished = onScrubFinished,
                isPlaying = isPlaying,
            )
        } else {
            WavySeekBar(
                value = shown,
                onValueChange = onScrub,
                onValueChangeFinished = onScrubFinished,
                isPlaying = isPlaying,
                loading = loading,
                mixing = mixing,
                mixPulse = mixPulse,
                transitionWindow = transitionWindow,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ElapsedTime(shown, durationMs)
                Text(
                    text = formatTime(durationMs),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFeatureSettings = "tnum",
                    ),
                    modifier = Modifier.widthIn(min = 42.dp),
                    color = LocalPlayerTint.current.copy(alpha = 0.55f),
                    textAlign = TextAlign.End,
                )
            }
            // Pinned to the box's own centre rather than squeezed into the gap
            // between the two timestamps: that gap's width changes by a digit's
            // worth every time a minute rolls over. Cross-faded with "Mixing"
            // for as long as a blend holds the bar.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = 1f - mixPulse.cover },
            ) {
                centerLabel()
            }
            val mixingShown by remember { derivedStateOf { mixPulse.cover > 0f } }
            if (mixingShown) {
                MixingLabel(mixPulse, Modifier.align(Alignment.Center))
            }
        }
    }
}

/**
 * The elapsed timestamp under the bar.
 *
 * Its own composable, and the reason is the position tick: the text changes
 * once a second, and if the formatting happened in [PlayerScrubber] every tick
 * would recompose the scrubber — and with it the wavy bar — several times a
 * second for a timestamp that had not changed yet. Here only this one `Text`
 * is rebuilt, and only when the formatted string actually differs.
 */
@Composable
private fun ElapsedTime(shown: () -> Float, durationMs: Long) {
    val elapsed by remember(shown, durationMs) {
        derivedStateOf {
            formatTime((shown().coerceIn(0f, 1f) * durationMs).toLong())
        }
    }
    Text(
        text = elapsed,
        style = MaterialTheme.typography.labelMedium.copy(
            fontFeatureSettings = "tnum",
        ),
        modifier = Modifier.widthIn(min = 42.dp),
        color = LocalPlayerTint.current.copy(alpha = 0.55f),
        textAlign = TextAlign.Start,
    )
}

/**
 * "Mixing", in the quality badge's place while an Automix blend runs, breathing on the same
 * beat as the bar above it. Its opacity is read in a graphics layer, so the pulse redraws the
 * label every frame without recomposing it. Plain text in the badge's own type, no icon and
 * no glow: over artwork, a white haze reads as grey fog rather than light.
 */
@Composable
private fun MixingLabel(pulse: MixPulse, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(Res.string.mixing),
        modifier = modifier.graphicsLayer { alpha = pulse.cover * pulse.alpha(1f, restShare = MIXING_LABEL_REST) },
        style = MaterialTheme.typography.labelMedium.copy(
            fontWeight = FontWeight.Medium,
            fontSize = (MaterialTheme.typography.labelMedium.fontSize.value + BADGE_SIZE_BUMP).sp,
        ),
        color = LocalPlayerTint.current.copy(alpha = 0.85f),
        maxLines = 1,
    )
}

/** How far "Upgrading quality" fades between breaths, and how long each half takes. */
private const val UPGRADING_PULSE_LOW = 0.4f
private const val UPGRADING_PULSE_MS = 900

/** The label dips only to half between beats: text fading further stops reading as a word. */
private const val MIXING_LABEL_REST = 0.5f

/**
 * Sp over labelMedium for the quality badge and what stands in for it. Was a
 * whole point at SemiBold, which shouted next to the timestamps either side.
 */
private const val BADGE_SIZE_BUMP = 0.5f

/**
 * The colour every secondary line and glyph in the player is set in — artist,
 * timestamps, quality badge, the lyrics/output/queue row, the menu glyphs.
 *
 * Apple Music sets those in the sleeve's own colour lifted pale rather than a
 * translucent white — see [com.music.bitchord.ui.theme.rememberPlayerTint].
 * Provided at the top of the player; white anywhere it isn't, while the
 * sleeve is still being read, and while a Spotify Canvas fills the screen,
 * where there is no sleeve colour to echo. The title, transport, seek and
 * volume bars stay white on purpose.
 */
internal val LocalPlayerTint = compositionLocalOf { Color.White }

/**
 * The artwork-derived tonal fills for the transport, the action keys and the
 * share/like buttons — see [com.music.bitchord.ui.theme.rememberPlayerTones].
 *
 * Provided at the same point in the player as [LocalPlayerTint], so both
 * layouts and every control inside them draw from one set of colours that
 * change with the record. Neutral wherever it is not provided.
 */
internal val LocalPlayerTones = compositionLocalOf { PlayerTones.Neutral }

/**
 * The quality badge between the timestamps — "Lossless", "Hi-Res", a loading
 * shimmer while a lossless source is still being looked for.
 */
@Composable
internal fun PlaybackQualityLabel(
    song: Song,
    isLoading: Boolean,
    modifier: Modifier = Modifier,
) {
    if (song.isVideo) return
    val wifiQuality by PlayerSettings.audioQualityWifi.collectAsStateWithLifecycle()
    val cellularQuality by PlayerSettings.audioQualityCellular.collectAsStateWithLifecycle()
    val metered by PlayerSettings.meteredConnection.collectAsStateWithLifecycle()
    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    // Whether this playback session is even asking for a lossless stream — the
    // same computation SourceResolver.requestForNow() makes, mirrored here so
    // "Loading lossless" only appears when a lossless fetch is actually in
    // flight, not on every buffering YouTube track.
    val effectiveQuality = if (metered == true) cellularQuality else wifiQuality
    // Whether a module is still racing YouTube for this exact track — see
    // [NerdStats.racingLossless]. YouTube can win that race and already be
    // playing while the module lookup is still running detached, and the badge
    // should keep saying "loading" through that stretch rather than going
    // blank only to possibly say "loading" again a moment later.
    val racingLossless by NerdStats.racingLossless.collectAsStateWithLifecycle()
    LosslessOrStats(
        isLoading = isLoading,
        stillRacing = song.videoId in racingLossless,
        losslessRequested = effectiveQuality == AudioQuality.LOSSLESS,
        requestedQuality = effectiveQuality,
        isLocal = !song.localUri.isNullOrBlank() ||
            !song.localPath.isNullOrBlank() ||
            song.downloadFormat != null,
        nerdStats = nerdStats,
        modifier = modifier,
    )
}

/**
 * The pill's height, reserved by the layouts that place it.
 *
 * Its line is 10sp inside a 16sp line box, plus the 4dp the pill pads above and
 * below. Anything shorter and the clip would shave the glyphs.
 */
internal val NERD_STATS_BADGE_HEIGHT = 24.dp

/**
 * Stats for nerds as a whisper of glass: the measured stream and, when Automix
 * is on, what its analysis is doing. Nothing at all while the setting is off.
 *
 * Small enough to be read once and then ignored. The surface is a barely-there
 * white wash over the theme surface rather than a filled chip, and its hairline
 * is the only thing that separates it from the artwork behind it, so the badge
 * belongs to the sleeve without competing with it.
 */
@Composable
internal fun NerdStatsBadge(song: Song, modifier: Modifier = Modifier) {
    val showNerdStats by PlayerSettings.showNerdStats.collectAsStateWithLifecycle()
    if (!showNerdStats) return
    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    val smartFadeOn by PlayerSettings.smartFadeEnabled.collectAsStateWithLifecycle()
    val smartAnalysis by PlayerSettings.smartAnalysis.collectAsStateWithLifecycle()
    // A party doesn't mix, and doesn't analyse for one either — see
    // [com.music.bitchord.playback.CrossfadeController]. So the two flows above
    // simply stop moving there, and the stats line has to say why rather than
    // leave their last values on screen as if they still described something.
    //
    // Read off the party rather than published as a third flow: it is the same
    // fact the controller and the analyzer each read for themselves, and a
    // mirror of it could only ever disagree.
    val inParty by remember {
        PlayerPlatform.host.party.map { it.inParty }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = PlayerPlatform.host.party.value.inParty)
    val measured = nerdStats?.describe()
    // Only when Automix is actually switched on: otherwise this would report
    // on analysis nothing is going to use, which is noise rather than a stat.
    val automix = if (!smartFadeOn) {
        null
    } else {
        when {
            // Ahead of the video case because it is the broader one: in a party
            // nothing is analysed for any song, video or not, so naming the
            // video limitation there would describe a rule that is not the one
            // in force.
            inParty -> stringResource(Res.string.automix_stopped_in_party)
            song.isVideoOrigin -> stringResource(Res.string.automix_not_supported_video)
            else -> stringResource(
                Res.string.automix_analysis_status,
                smartAnalysis.current.localizedLabel(),
                smartAnalysis.next.localizedLabel(),
            )
        }
    }
    val line = listOfNotNull(measured, automix)
        .joinToString(" · ")
        .takeIf { it.isNotEmpty() }
        ?: return

    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .padding(horizontal = 12.dp)
            .widthIn(max = 360.dp)
            .wrapContentWidth()
            .heightIn(min = NERD_STATS_BADGE_HEIGHT)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.16f))
            .background(Color.White.copy(alpha = 0.08f))
            .border(0.5.dp, Color.White.copy(alpha = 0.16f), shape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            modifier = Modifier.size(12.dp),
        )
        Spacer(Modifier.width(5.dp))
        // Plain ellipsised text, never the marquee: the marquee draws the
        // line twice so it can crawl, and in a column narrower than the
        // line (the landscape sleeve column) the second copy's head sat
        // visible at the pill's trailing edge — a duplicated "FLAC ·"
        // after the real one. One line, cut cleanly, reads as a badge.
        Text(
            text = line,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = 10.sp,
                letterSpacing = 0.3.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/** How far a skip glyph slides on tap, and how long the slide takes. */
private const val SKIP_NUDGE_DP = 4f
private const val SKIP_NUDGE_MS = 120

/** The crossfade between the play and pause contents. */
private const val PLAY_STATE_FADE_MS = 220

/** How long the liquid takes to flatten after a pause. */
private const val WAVE_SETTLE_MS = 350

private const val TAU = 6.2831855f

/**
 * How long the wave clock runs before it is folded, in seconds — twelve and a
 * half minutes, or 120 whole turns of phase.
 *
 * [rememberWavePhase] advances forever rather than looping a 0..1 cycle, so
 * layers whose speeds are not whole numbers of turns never jump at a seam. A
 * `Float` still runs out of resolution after hours, so the clock is folded
 * here; every angular speed used below, times 120, is a whole number, so the
 * fold shifts each harmonic by an exact multiple of TAU and cannot be seen.
 */
private const val WAVE_PHASE_WRAP = 120f * TAU

/**
 * A wave clock that advances only while [isPlaying] and never snaps back to
 * the start of a loop.
 *
 * This replaces the bounded `infiniteTransition` float the waves used to read:
 * a 0..1 cycle restarting every few seconds is invisible only while every
 * multiplier is whole, and a counter-flowing layer at 0.55 or 1.9 turns is
 * not. Accumulating real elapsed time lets each `phaseSeconds * speed`
 * harmonic flow straight through, with the fold at [WAVE_PHASE_WRAP] leaving
 * no seam. The coroutine stops with playback, so a paused player requests no
 * frames.
 */
@Composable
private fun rememberWavePhase(isPlaying: Boolean): MutableFloatState {
    val phaseSeconds = remember { mutableFloatStateOf(0f) }
    val foreground = rememberIsForeground()
    LaunchedEffect(isPlaying, foreground) {
        if (!isPlaying || !foreground) return@LaunchedEffect
        var previous = 0L
        while (true) {
            withFrameNanos { now ->
                if (previous != 0L) {
                    val next = phaseSeconds.floatValue + (now - previous) / 1_000_000_000f
                    phaseSeconds.floatValue = if (next > WAVE_PHASE_WRAP) {
                        next % WAVE_PHASE_WRAP
                    } else {
                        next
                    }
                }
                previous = now
            }
        }
    }
    return phaseSeconds
}

/**
 * The clear glass body: white only. The catchlight at the top edge, a quiet
 * upper mid, then a sharp drop to a near-clear body at the 42% gloss horizon —
 * that step is what reads as a curved wet-glass reflection rather than a flat
 * white wash. The lower body stays almost clear and the bottom edge catches the
 * light again.
 *
 * The sleeve's accent is deliberately absent here; see [glassAccentVeil]. One
 * tinted full-size layer at even a quarter opacity is what turned these buttons
 * solid purple, brown or red on a bright cover.
 */
private fun glassBody(): Brush =
    Brush.verticalGradient(
        colorStops = arrayOf(
            0f to Color.White.copy(alpha = 0.34f),
            0.38f to Color.White.copy(alpha = 0.12f),
            0.42f to Color.White.copy(alpha = 0.04f),
            0.85f to Color.White.copy(alpha = 0.06f),
            1f to Color.White.copy(alpha = 0.20f),
        ),
    )

/**
 * The sleeve's own hue, at the barest whisper in the lower body. Five percent
 * is the ceiling: enough that the glass belongs to the cover, never enough to
 * paint over it.
 */
private fun glassAccentVeil(accent: Color): Brush =
    Brush.verticalGradient(
        colorStops = arrayOf(
            0f to Color.Transparent,
            0.55f to Color.Transparent,
            0.85f to accent.copy(alpha = 0.05f),
            1f to accent.copy(alpha = 0.03f),
        ),
    )

/**
 * The crystal's specular rim: a hard 90% catchlight along the top arc, a thin
 * bright line down the sides and a second, softer reflection at the bottom
 * curve. Drawn inset by half its width so the whole stroke stays inside the
 * clipped shape.
 */
private fun glassRim(): Brush =
    Brush.verticalGradient(
        colorStops = arrayOf(
            0f to Color.White.copy(alpha = 0.90f),
            0.35f to Color.White.copy(alpha = 0.22f),
            0.70f to Color.White.copy(alpha = 0.12f),
            1f to Color.White.copy(alpha = 0.55f),
        ),
    )

/**
 * One pass of the button's glass, confined to its own clipped shape: the clear
 * white body, a whisper of the sleeve in its lower fifth, the waves when the
 * pill is playing, and one crisp 1.5dp specular rim. There is no inset ring,
 * radial gradient, nested circle or full-size accent fill.
 */
private fun DrawScope.drawTransportGlass(
    accent: Color,
    cornerRadius: Float,
    borderWidth: Float,
    waveLevel: Float = 0f,
    phaseSeconds: Float = 0f,
) {
    val radius = CornerRadius(cornerRadius, cornerRadius)
    drawRoundRect(brush = glassBody(), cornerRadius = radius)
    drawRoundRect(brush = glassAccentVeil(accent), cornerRadius = radius)
    drawLiquidWaves(accent = accent, level = waveLevel, phaseSeconds = phaseSeconds)
    val inset = borderWidth / 2f
    drawRoundRect(
        brush = glassRim(),
        topLeft = Offset(inset, inset),
        size = Size(size.width - borderWidth, size.height - borderWidth),
        cornerRadius = CornerRadius(cornerRadius - inset, cornerRadius - inset),
        style = Stroke(width = borderWidth),
    )
}

/**
 * Two slow sine waves filling the lower half of the pill: clear liquid sloshing
 * inside crystal. The back wave is plain white at 18%, and the front one
 * carries the sleeve's accent at 30% with a thin white crest along its top —
 * enough that the liquid reads as lit colour inside the glass rather than as a
 * faint wash. [level] is the animated amplitude: at 0 the liquid is gone and
 * the glass reads clear.
 *
 * [phaseSeconds] comes from [rememberWavePhase]; the speeds here are radians
 * per second, so the slosh is continuous rather than timed to a loop.
 */
private fun DrawScope.drawLiquidWaves(accent: Color, level: Float, phaseSeconds: Float) {
    if (level <= 0.01f) return
    val w = size.width
    val h = size.height
    val backBase = h * 0.66f
    val frontBase = h * 0.74f
    val amplitude = h * 0.11f * level

    fun wavePath(
        cycles: Float,
        offset: Float,
        speed: Float,
        baseline: Float,
        closed: Boolean,
    ): Path {
        val path = Path()
        fun yAt(x: Float): Float =
            baseline + sin((x / w) * cycles * TAU + offset + phaseSeconds * speed) * amplitude
        path.moveTo(0f, yAt(0f))
        val step = w / 64f
        var x = step
        while (x <= w) {
            path.lineTo(x, yAt(x))
            x += step
        }
        if (closed) {
            path.lineTo(w, h)
            path.lineTo(0f, h)
            path.close()
        }
        return path
    }

    drawPath(
        path = wavePath(
            cycles = 1.6f,
            offset = 0f,
            speed = 1.9f,
            baseline = backBase,
            closed = true,
        ),
        brush = Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.18f * level),
            1f to Color.Transparent,
            startY = backBase - amplitude,
            endY = h,
        ),
    )
    drawPath(
        path = wavePath(
            cycles = 1.25f,
            offset = 2.1f,
            speed = -1.9f,
            baseline = frontBase,
            closed = true,
        ),
        brush = Brush.verticalGradient(
            0f to accent.copy(alpha = 0.30f * level),
            1f to Color.Transparent,
            startY = frontBase - amplitude,
            endY = h,
        ),
    )
    drawPath(
        path = wavePath(
            cycles = 1.25f,
            offset = 2.1f,
            speed = -1.9f,
            baseline = frontBase,
            closed = false,
        ),
        color = Color.White.copy(alpha = 0.18f * level),
        style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round),
    )
}

/** Three slim bars that dance with the same phase as the waves. */
private fun DrawScope.drawEqualizer(level: Float, phaseSeconds: Float) {
    if (level <= 0.01f) return
    val barWidth = size.width * 0.22f
    val gap = (size.width - barWidth * 3f) / 2f
    repeat(3) { index ->
        val pulse = (sin(phaseSeconds * 3.9f + index * 2.1f) + 1f) / 2f
        val barHeight = size.height * (0.22f + 0.78f * pulse) * level
        drawRoundRect(
            color = Color.White.copy(alpha = 0.9f * level),
            topLeft = Offset(index * (barWidth + gap), size.height - barHeight),
            size = Size(barWidth, barHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
        )
    }
}

/**
 * Previous, play/pause, next, in the Material 3 shape the player rests on:
 * two tonal discs flanking a wide filled pill that names what the middle
 * button will do.
 *
 * [compact] is the landscape player on a phone, where the portrait player's
 * 64dp discs are a third of the window's height on their own; it shrinks the
 * whole row rather than only the glyphs, so the three still read as one set.
 */
@Composable
internal fun TransportRow(
    isPlaying: Boolean,
    /** While the stream resolves and buffers, the play glyph would be a lie. */
    isLoading: Boolean,
    /**
     * Lit whenever back has something to do — a track to step to, or enough
     * elapsed to restart this one. Faded and inert, not removed, while a party
     * host holds the controls: the transport keeps its shape either way.
     */
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    compact: Boolean = false,
    buttonHeight: Dp = if (compact) 44.dp else 54.dp,
    progress: () -> Float = { 0f },
) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(buttonHeight)) {
        val disc = buttonHeight
        val gap = if (compact) 8.dp else 14.dp
        // The pill takes what the two discs leave it, up to a measure where a
        // label still reads as a button rather than a bar. On a narrow phone
        // the gap wins first, then the pill, so the row never overflows.
        val pill = (maxWidth - disc * 2 - gap * 2)
            .coerceAtMost(if (compact) 124.dp else 200.dp)
            .coerceAtLeast(96.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TransportDisc(
                icon = Res.drawable.ic_player_previous,
                contentDescription = stringResource(Res.string.widget_previous),
                size = disc,
                enabled = previousEnabled,
                onClick = onPrevious,
                haptic = Haptic.SkipPrevious,
                nudgeDirection = -1f,
            )
            PlayPausePill(
                isPlaying = isPlaying,
                isLoading = isLoading,
                width = pill,
                height = disc,
                compact = compact,
                progress = progress,
                onClick = onPlayPause,
            )
            TransportDisc(
                icon = Res.drawable.ic_player_next,
                contentDescription = stringResource(Res.string.widget_next),
                size = disc,
                enabled = nextEnabled,
                onClick = onNext,
                haptic = Haptic.SkipNext,
                nudgeDirection = 1f,
            )
        }
    }
}

/** The ribbon strip's drawn height between the transport and the controls below. */
private val TRANSPORT_WAVE_HEIGHT = 44.dp

/**
 * The music-reactive ribbon between the transport and the action row: two
 * overlapping fills and three flowing lines, all shaped by a bell envelope that
 * pins them to a flat centre at both edges.
 *
 * Nothing here is a loop. [rememberWavePhase] hands the draw an ever-advancing
 * clock, so the layers — which counter-flow at speeds that are not whole turns
 * — never meet a seam. [level] is the animated amplitude *and* opacity:
 * pausing eases it to zero over 350ms, after which the strip draws nothing at
 * all and the frame clock stops.
 */
@Composable
internal fun TransportWaveVisualizer(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = TRANSPORT_WAVE_HEIGHT,
) {
    val tones = LocalPlayerTones.current
    val level by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = tween(durationMillis = 350),
        label = "transportWaveLevel",
    )
    val phaseSeconds = rememberWavePhase(isPlaying)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .padding(horizontal = 24.dp)
            .drawBehind {
                drawLiquidRibbon(
                    accent = tones.accent,
                    secondary = tones.secondaryContainer,
                    level = level,
                    phaseSeconds = phaseSeconds.floatValue,
                )
            },
    )
}

/**
 * The ribbon itself, in four layers: two translucent bodies filled between a
 * crest and its mirrored counter-phase trough, then the accent, secondary and
 * white lines weaving through them.
 *
 * Every displacement is multiplied by `sin(x/w * PI)^1.4`, a smooth bell that
 * leaves the wave flat at both edges, and by a two-tone swell that makes the
 * whole ribbon breathe. The wave clock shapes that breathing too, so the
 * ribbon never looks metronomic.
 * [phaseSeconds] must come from [rememberWavePhase]: the speeds below are
 * radians per second and [WAVE_PHASE_WRAP] was chosen to fold them cleanly.
 */
private fun DrawScope.drawLiquidRibbon(
    accent: Color,
    secondary: Color,
    level: Float,
    phaseSeconds: Float,
) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return

    fun edgeFade(color: Color): Brush = Brush.horizontalGradient(
        0f to Color.Transparent,
        0.16f to color,
        0.84f to color,
        1f to Color.Transparent,
    )

    val centre = h / 2f
    // Paused or stopped: the strip is completely empty. Not even the old calm
    // baseline is drawn — the canvas stays transparent until playback resumes.
    if (level <= 0.01f) return

    // Two-tone swell: the ribbon breathes rather than holding one amplitude.
    val beat = 0.72f + 0.28f * sin(phaseSeconds * 3.1f) * cos(phaseSeconds * 1.7f)
    val swing = h * 0.30f * level * beat

    fun envelopeAt(x: Float): Float {
        val t = (x / w).coerceIn(0f, 1f)
        return sin(t * PI.toFloat()).coerceAtLeast(0f).pow(1.4f)
    }

    fun yAt(x: Float, cycles: Float, speed: Float, offset: Float, scale: Float): Float {
        val turn = (x / w) * cycles * TAU + phaseSeconds * speed + offset
        return centre +
            (sin(turn) + 0.2f * cos(turn * 2f)) * swing * scale * envelopeAt(x)
    }

    fun linePath(cycles: Float, speed: Float, offset: Float, scale: Float): Path {
        val path = Path()
        val samples = 96
        for (index in 0..samples) {
            val x = w * index / samples
            val y = yAt(x, cycles, speed, offset, scale)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        return path
    }

    /** A crest traced left to right, then a counter-phase trough back to the left. */
    fun ribbonPath(
        cycles: Float,
        speed: Float,
        offset: Float,
        troughScale: Float,
        troughCycles: Float,
    ): Path {
        val path = Path()
        val samples = 96
        for (index in 0..samples) {
            val x = w * index / samples
            val y = yAt(x, cycles, speed, offset, 1f)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        for (index in samples downTo 0) {
            val x = w * index / samples
            val y = centre -
                (yAt(x, troughCycles, -speed, offset + 1.35f, troughScale) - centre)
            path.lineTo(x, y)
        }
        path.close()
        return path
    }

    // Layer 1: the accent body, widest and softest.
    drawPath(
        path = ribbonPath(
            cycles = 1.35f,
            speed = 1.9f,
            offset = 0f,
            troughScale = 0.82f,
            troughCycles = 1.15f,
        ),
        brush = edgeFade(accent.copy(alpha = 0.24f * level)),
    )
    // Layer 2: the secondary body, flowing the other way.
    drawPath(
        path = ribbonPath(
            cycles = 2.05f,
            speed = -1.5f,
            offset = 2.1f,
            troughScale = 0.72f,
            troughCycles = 1.7f,
        ),
        brush = edgeFade(secondary.copy(alpha = 0.18f * level)),
    )

    /** A bright line with a wide, faint pass beneath it so it reads as lit. */
    fun glowLine(path: Path, color: Color, width: Float) {
        drawPath(
            path = path,
            brush = edgeFade(color.copy(alpha = color.alpha * 0.22f)),
            style = Stroke(width = width * 3f, cap = StrokeCap.Round),
        )
        drawPath(
            path = path,
            brush = edgeFade(color),
            style = Stroke(width = width, cap = StrokeCap.Round),
        )
    }

    // Layer 3: the primary accent line, warmed a touch towards white.
    glowLine(
        path = linePath(cycles = 1.1f, speed = 1.5f, offset = 0.6f, scale = 1f),
        color = lerp(accent, Color.White, 0.18f).copy(alpha = 0.85f * level),
        width = 2.2.dp.toPx(),
    )
    // Layer 4: the counter-flowing secondary line, lighter than its body.
    glowLine(
        path = linePath(cycles = 1.65f, speed = -1.9f, offset = 2.6f, scale = 0.78f),
        color = lerp(secondary, Color.White, 0.35f).copy(alpha = 0.65f * level),
        width = 1.6.dp.toPx(),
    )
    // The specular crest: one thin white highlight weaving down the middle.
    drawPath(
        path = linePath(cycles = 0.9f, speed = 2.4f, offset = 4.1f, scale = 0.52f),
        brush = edgeFade(Color.White.copy(alpha = 0.80f * level)),
        style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round),
    )
}

/**
 * A disc of clear crystal glass for one end of the transport: a white glass
 * body with a sharp gloss horizon, a whisper of the sleeve low down and one
 * crisp specular rim, all drawn inside the clipped circle. There are no
 * shadows, radial gradients or inner circles, so the interior stays one even
 * piece of glass. The glyph stays crisp white, and a tap slides it a few dps in
 * the skip direction before it settles back.
 */
@Composable
private fun TransportDisc(
    icon: DrawableResource,
    contentDescription: String,
    size: Dp,
    enabled: Boolean,
    onClick: () -> Unit,
    haptic: Haptic,
    /** -1 for a back slide, +1 for a forward one. */
    nudgeDirection: Float,
) {
    val haptics = rememberHaptics()
    val tones = LocalPlayerTones.current
    val contentAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.38f,
        label = "transportDiscAlpha",
    )
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "transportDiscPressScale",
    )
    var nudging by remember { mutableStateOf(false) }
    val nudge by animateFloatAsState(
        targetValue = if (nudging) 1f else 0f,
        animationSpec = tween(durationMillis = SKIP_NUDGE_MS),
        label = "transportDiscNudge",
    )
    LaunchedEffect(nudging) {
        if (nudging) {
            delay(SKIP_NUDGE_MS.toLong())
            nudging = false
        }
    }
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(CircleShape)
            .drawBehind {
                drawTransportGlass(
                    accent = tones.accent,
                    cornerRadius = this.size.height / 2f,
                    borderWidth = 1.5.dp.toPx(),
                )
            }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White.copy(alpha = 0.25f)),
                enabled = enabled,
            ) {
                haptics.play(haptic)
                nudging = true
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = contentDescription,
            tint = Color.White.copy(alpha = contentAlpha),
            modifier = Modifier
                .size(size * 0.42f)
                .graphicsLayer {
                    translationX = nudge * nudgeDirection * SKIP_NUDGE_DP.dp.toPx()
                },
        )
    }
}

/**
 * The wide play/pause button: the one filled control on the screen, carrying
 * its own verb so the middle of the transport never has to be inferred from a
 * triangle.
 *
 * The same solid frosted glass as the skip discs, stretched into a capsule.
 * While music plays, two slow waves fill its lower half and a three-bar figure
 * dances beside the label; pausing settles both to rest, leaving the glass
 * around the word "Play". The icon and label are always rendered at full size,
 * including while a stream is buffering or switching.
 */
@Composable
private fun PlayPausePill(
    isPlaying: Boolean,
    isLoading: Boolean,
    width: Dp,
    height: Dp,
    compact: Boolean,
    progress: () -> Float = { 0f },
    onClick: () -> Unit,
) {
    val haptics = rememberHaptics()
    val tones = LocalPlayerTones.current
    val label = stringResource(if (isPlaying) Res.string.pause else Res.string.play)
    val shape = RoundedCornerShape(50)
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "playPillPressScale",
    )
    val waveLevel = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = tween(durationMillis = WAVE_SETTLE_MS),
        label = "playPillWaveLevel",
    )
    // A continuous clock rather than a repeating transition: the slosh is
    // counter-flowing at speeds that are not whole turns, so a looping 0..1
    // float would visibly snap every few seconds.
    val wavePhase = rememberWavePhase(isPlaying)
    // The playhead arrives as a lambda and is read only here, in this
    // leaf: snapshotFlow turns the 4x/s position poll into animation
    // targets without recomposing the transport row (or the deck above
    // it) on every tick. The 220ms linear chase is the smoothing the
    // old animateFloatAsState target gave, minus the recomposition.
    val smoothProgress = remember { Animatable(progress().coerceIn(0f, 1f)) }
    LaunchedEffect(progress) {
        androidx.compose.runtime.snapshotFlow { progress() }
            .collect { target ->
                smoothProgress.animateTo(
                    target.coerceIn(0f, 1f),
                    animationSpec = tween(durationMillis = 220, easing = LinearEasing),
                )
            }
    }
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(shape)
            .drawBehind {
                drawTransportGlass(
                    accent = tones.accent,
                    cornerRadius = this.size.height / 2f,
                    borderWidth = 1.5.dp.toPx(),
                    waveLevel = waveLevel.value,
                    phaseSeconds = wavePhase.floatValue,
                )
                if (smoothProgress.value > 0.005f) {
                    val w = size.width
                    val h = size.height
                    val fillTopY = h * (1f - smoothProgress.value)
                    val edgeFactor = sin(smoothProgress.value * PI.toFloat()).coerceIn(0.15f, 1f)
                    val waveAmp = 4.5.dp.toPx() * edgeFactor
                    val phase = wavePhase.floatValue * 2.6f
                    val steps = 28

                    fun buildBottomUpWavePath(
                        freq: Float,
                        phaseVal: Float,
                        ampScale: Float,
                    ): Path {
                        val path = Path()
                        path.moveTo(0f, h)
                        for (i in 0..steps) {
                            val t = i.toFloat() / steps
                            val x = w * t
                            val y = (fillTopY + sin(t * PI.toFloat() * freq + phaseVal) * waveAmp * ampScale)
                                .coerceIn(0f, h)
                            path.lineTo(x, y)
                        }
                        path.lineTo(w, h)
                        path.close()
                        return path
                    }

                    val backPath = buildBottomUpWavePath(freq = 2.4f, phaseVal = -phase * 0.85f, ampScale = 0.8f)
                    drawPath(
                        path = backPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                tones.secondaryContainer.copy(alpha = 0.24f),
                                tones.accent.copy(alpha = 0.08f),
                            ),
                            startY = fillTopY,
                            endY = h,
                        ),
                    )

                    val frontPath = buildBottomUpWavePath(freq = 2.0f, phaseVal = phase, ampScale = 1.0f)
                    drawPath(
                        path = frontPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                tones.accent.copy(alpha = 0.34f),
                                tones.secondaryContainer.copy(alpha = 0.16f),
                                Color.White.copy(alpha = 0.07f),
                            ),
                            startY = fillTopY,
                            endY = h,
                        ),
                    )

                    if (smoothProgress.value < 0.99f) {
                        val crestPath = Path()
                        for (i in 0..steps) {
                            val t = i.toFloat() / steps
                            val x = w * t
                            val y = (fillTopY + sin(t * PI.toFloat() * 2.0f + phase) * waveAmp)
                                .coerceIn(0f, h)
                            if (i == 0) crestPath.moveTo(x, y) else crestPath.lineTo(x, y)
                        }
                        drawPath(
                            path = crestPath,
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    tones.accent.copy(alpha = 0.55f),
                                    Color.White.copy(alpha = 0.72f),
                                    tones.secondaryContainer.copy(alpha = 0.65f),
                                ),
                            ),
                            style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White.copy(alpha = 0.25f)),
                enabled = !isLoading,
            ) {
                haptics.play(if (isPlaying) Haptic.Pause else Haptic.Resume)
                onClick()
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(
            targetState = isPlaying,
            animationSpec = tween(durationMillis = PLAY_STATE_FADE_MS),
            label = "playPauseContent",
        ) { playing ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(
                        if (playing) Res.drawable.ic_player_pause else Res.drawable.ic_player_play,
                    ),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(if (compact) 22.dp else 26.dp),
                )
                Spacer(Modifier.width(if (compact) 7.dp else 9.dp))
                Text(
                    text = stringResource(if (playing) Res.string.pause else Res.string.play),
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                    ),
                    maxLines = 1,
                )
                if (playing) {
                    Spacer(Modifier.width(if (compact) 6.dp else 8.dp))
                    Spacer(
                        Modifier
                            .width(13.dp)
                            .height(15.dp)
                            .drawBehind {
                                drawEqualizer(
                                    level = waveLevel.value,
                                    phaseSeconds = wavePhase.floatValue,
                                )
                            },
                    )
                }
            }
        }
    }
}

/** The volume bar between its two speaker glyphs. */
@Composable
internal fun VolumeRow(
    /**
     * Read inside the row, so the level's tween recomposes the row alone rather
     * than the whole player around it.
     */
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.AutoMirrored.Rounded.VolumeDown,
            contentDescription = null,
            tint = LocalPlayerTint.current.copy(alpha = 0.5f),
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        ThinSlider(
            value = value(),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            idleHeight = 6.dp,
            activeHeight = 10.dp,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        Icon(
            Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = null,
            tint = LocalPlayerTint.current.copy(alpha = 0.5f),
            modifier = Modifier.size(20.dp),
        )
    }
}

/** State-isolated Player Volume Bar: eliminates screen shaking and recomposition loops. */
@Composable
internal fun PlayerVolumeBar(
    modifier: Modifier = Modifier,
    height: Dp = 36.dp,
) {
    val system = PlayerPlatform.host.volume
    val systemVolume by system.level.collectAsStateWithLifecycle()
    val volumeLevel = remember { Animatable(systemVolume) }
    var isDragging by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(systemVolume) {
        if (!isDragging && kotlin.math.abs(volumeLevel.value - systemVolume) > 0.01f) {
            volumeLevel.animateTo(
                targetValue = systemVolume,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.Center,
    ) {
        VolumeRow(
            value = { volumeLevel.value },
            onValueChange = { newLevel ->
                isDragging = true
                scope.launch { volumeLevel.snapTo(newLevel) }
                system.set(newLevel)
            },
            onValueChangeFinished = {
                isDragging = false
            },
        )
    }
}

/**
 * Which keys the bottom action row shows. Every key is on by default; the
 * listener can narrow the row from Settings, and the row re-centres the keys
 * that remain rather than leaving holes where the hidden ones were.
 */
internal data class PlayerActionVisibility(
    val queue: Boolean = true,
    val sleepTimer: Boolean = true,
    val shuffle: Boolean = true,
    val lyrics: Boolean = true,
    val repeat: Boolean = true,
    val more: Boolean = true,
    val equalizer: Boolean = true,
) {
    /** How many keys survive the filter. */
    val shownCount: Int
        get() = listOf(queue, sleepTimer, shuffle, lyrics, repeat, more, equalizer).count { it }

    /** Nothing left to draw means the caller hides the row entirely. */
    val showsAnything: Boolean get() = shownCount > 0
}

/**
 * The row at the end of each player layout: queue, sleep timer, shuffle,
 * lyrics, repeat, equalizer, and the more menu. Each custom interface supplies its own
 * key treatment; the default style keeps the original glass-key appearance.
 *
 * The playback modes are always here, not swapped in only while the queue is
 * up: shuffle and repeat are things people reach for while a song is playing,
 * and hiding them behind a panel made them look like queue settings.
 *
 * AutoPlay lives in the queue panel, where its tracks are.
 *
 * [visibility] filters the keys and the whole row is always one line: each key
 * is measured against the width the row was actually given, so seven keys, four,
 * or one all fit without ever wrapping onto a second line.
 */
@Composable
internal fun PlayerActionBar(
    interfaceStyle: PlayerInterfaceStyle,
    playerColors: PlayerResolvedColors?,
    lyricsOpen: Boolean,
    queueOpen: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenEqualizer: () -> Unit = {},
    /** Briefly an undo arrow after a quality upgrade. */
    menuIcon: ImageVector = Icons.Rounded.MoreHoriz,
    /** A sleep timer is armed — either a countdown or "after this track". */
    sleepTimerActive: Boolean = false,
    visibility: PlayerActionVisibility = PlayerActionVisibility(),
    modifier: Modifier = Modifier,
    barHeight: Dp = 42.dp,
) {
    val interfaceAccent = playerColors?.primaryAccent ?: MaterialTheme.colorScheme.primary
    BoxWithConstraints(modifier.fillMaxWidth().height(barHeight)) {
        val gap = when (interfaceStyle) {
            PlayerInterfaceStyle.ARCH_DROP -> 8.dp
            PlayerInterfaceStyle.HALO_ARCH -> 10.dp
            else -> 6.dp
        }
        // Measured first so every key below can size its own glyph.
        val measuredKeyWidth = if (interfaceStyle == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
            ((maxWidth - gap * (visibility.shownCount - 1)) /
                visibility.shownCount.coerceAtLeast(1))
                .coerceIn(36.dp, 48.dp)
        } else {
            ((maxWidth - 32.dp) / visibility.shownCount.coerceAtLeast(1))
                .coerceIn(36.dp, 44.dp)
        }
        val keyWidth = if (interfaceStyle == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
            measuredKeyWidth
        } else {
            measuredKeyWidth.coerceAtMost(barHeight)
        }
        val keyHeight = if (interfaceStyle == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
            (keyWidth * 0.88f).coerceIn(34.dp, barHeight)
        } else {
            keyWidth
        }
        val iconSize = (keyWidth * 0.42f).coerceIn(16.dp, 20.dp)
        val queue: @Composable (Modifier) -> Unit = { m ->
            PlayerTonalKey(
                icon = BitChordIcons.Queue,
                contentDescription = stringResource(Res.string.queue),
                active = queueOpen,
                onClick = onToggleQueue,
                haptic = if (queueOpen) Haptic.Tap else Haptic.Expand,
                iconSize = iconSize,
                interfaceStyle = interfaceStyle,
                accentColor = interfaceAccent,
                modifier = m,
            )
        }
        val sleep: @Composable (Modifier) -> Unit = { m ->
            PlayerTonalKey(
                icon = Icons.Rounded.Bedtime,
                contentDescription = stringResource(Res.string.sleep_timer),
                active = sleepTimerActive,
                onClick = onOpenSleepTimer,
                iconSize = iconSize,
                interfaceStyle = interfaceStyle,
                accentColor = interfaceAccent,
                modifier = m,
            )
        }
        val shuffle: @Composable (Modifier) -> Unit = { m ->
            PlayerTonalKey(
                icon = BitChordIcons.Shuffle,
                contentDescription = stringResource(
                    if (shuffleEnabled) Res.string.shuffle_on else Res.string.shuffle_off,
                ),
                active = shuffleEnabled,
                onClick = onToggleShuffle,
                haptic = if (shuffleEnabled) Haptic.ToggleOff else Haptic.ToggleOn,
                tapWindowMs = SHUFFLE_TAP_WINDOW_MS,
                iconSize = iconSize,
                interfaceStyle = interfaceStyle,
                accentColor = interfaceAccent,
                modifier = m,
            )
        }
        val lyrics: @Composable (Modifier) -> Unit = { m ->
            PlayerTonalKey(
                icon = BitChordIcons.LyricsQuote,
                contentDescription = stringResource(
                    if (lyricsOpen) Res.string.close_lyrics else Res.string.open_lyrics,
                ),
                active = lyricsOpen,
                onClick = onToggleLyrics,
                iconSize = iconSize,
                interfaceStyle = interfaceStyle,
                accentColor = interfaceAccent,
                modifier = m,
            )
        }
        val repeat: @Composable (Modifier) -> Unit = { m ->
            PlayerTonalKey(
                icon = if (repeatMode == RepeatModes.ONE) null else BitChordIcons.Repeat,
                label = if (repeatMode == RepeatModes.ONE) "1" else null,
                contentDescription = when (repeatMode) {
                    RepeatModes.ONE -> stringResource(Res.string.repeat_one)
                    RepeatModes.ALL -> stringResource(Res.string.repeat_all)
                    else -> stringResource(Res.string.repeat_off)
                },
                active = repeatMode != RepeatModes.OFF,
                onClick = onCycleRepeat,
                haptic = when (repeatMode) {
                    RepeatModes.OFF -> Haptic.ToggleOn
                    RepeatModes.ONE -> Haptic.ToggleOff
                    else -> Haptic.Select
                },
                iconSize = iconSize,
                interfaceStyle = interfaceStyle,
                accentColor = interfaceAccent,
                modifier = m,
            )
        }
        val equalizer: @Composable (Modifier) -> Unit = { m ->
            PlayerTonalKey(
                icon = Icons.Rounded.Tune,
                contentDescription = stringResource(Res.string.equalizer),
                active = false,
                onClick = onOpenEqualizer,
                iconSize = iconSize,
                interfaceStyle = interfaceStyle,
                accentColor = interfaceAccent,
                modifier = m,
            )
        }
        val more: @Composable (Modifier) -> Unit = { m ->
            PlayerTonalKey(
                icon = menuIcon,
                contentDescription = stringResource(Res.string.more),
                active = false,
                onClick = onOpenMenu,
                iconSize = iconSize,
                interfaceStyle = interfaceStyle,
                accentColor = interfaceAccent,
                modifier = m,
            )
        }
        val keys = listOfNotNull(
            queue.takeIf { visibility.queue },
            sleep.takeIf { visibility.sleepTimer },
            shuffle.takeIf { visibility.shuffle },
            lyrics.takeIf { visibility.lyrics },
            repeat.takeIf { visibility.repeat },
            equalizer.takeIf { visibility.equalizer },
            more.takeIf { visibility.more },
        )
        if (keys.isEmpty()) return@BoxWithConstraints
        Row(
            modifier = if (interfaceStyle == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
                Modifier.fillMaxWidth()
            } else {
                Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            },
            horizontalArrangement = if (interfaceStyle == PlayerInterfaceStyle.UMTIFY_DEFAULT) {
                Arrangement.spacedBy(gap, Alignment.CenterHorizontally)
            } else {
                Arrangement.SpaceEvenly
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            keys.forEach { key -> key(Modifier.size(keyWidth, keyHeight)) }
        }
    }
}

/**
 * One key in the action bar, rendered with the active interface's surface,
 * shape, and state indicator.
 */
@Composable
private fun PlayerTonalKey(
    icon: ImageVector?,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    haptic: Haptic = Haptic.Tap,
    /** The same tap window as the queue's heavy toggles. */
    tapWindowMs: Long = 0L,
    /** Scales with the key's width so a narrow row keeps its glyphs balanced. */
    iconSize: Dp = 20.dp,
    interfaceStyle: PlayerInterfaceStyle = PlayerInterfaceStyle.UMTIFY_DEFAULT,
    accentColor: Color = MaterialTheme.colorScheme.primary,
) {
    val haptics = rememberHaptics()
    val lastTap = remember { mutableLongStateOf(-tapWindowMs) }
    val tones = LocalPlayerTones.current
    val accent = accentColor
    val container by animateColorAsState(
        targetValue = when (interfaceStyle) {
            PlayerInterfaceStyle.UMTIFY_DEFAULT -> if (active) tones.secondaryContainer.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.08f)
            PlayerInterfaceStyle.ARCH_DROP -> if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f)
            PlayerInterfaceStyle.CASSETTE_DECK -> if (active) accent.copy(alpha = 0.25f) else Color(0xFF202127)
            PlayerInterfaceStyle.SYNTH_VINYL -> if (active) accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.06f)
            PlayerInterfaceStyle.HALO_ARCH -> if (active) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.07f)
        },
        animationSpec = tween(180),
        label = "actionKeyContainer",
    )
    val content by animateColorAsState(
        targetValue = if (active) accent else tones.onGlass.copy(alpha = 0.82f),
        animationSpec = tween(180),
        label = "actionKeyContent",
    )
    val edge by animateColorAsState(
        targetValue = when (interfaceStyle) {
            PlayerInterfaceStyle.CASSETTE_DECK -> if (active) accent.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.16f)
            PlayerInterfaceStyle.UMTIFY_DEFAULT -> if (active) accent.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.12f)
            else -> if (active) accent.copy(alpha = 0.40f) else Color.White.copy(alpha = 0.12f)
        },
        animationSpec = tween(180),
        label = "actionKeyEdge",
    )
    val shape = when (interfaceStyle) {
        PlayerInterfaceStyle.ARCH_DROP,
        PlayerInterfaceStyle.HALO_ARCH -> CircleShape
        PlayerInterfaceStyle.CASSETTE_DECK -> RoundedCornerShape(8.dp)
        PlayerInterfaceStyle.SYNTH_VINYL -> RoundedCornerShape(50)
        PlayerInterfaceStyle.UMTIFY_DEFAULT -> RoundedCornerShape(16.dp)
    }
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                when (interfaceStyle) {
                    PlayerInterfaceStyle.ARCH_DROP -> Brush.radialGradient(
                        listOf(
                            accent.copy(alpha = if (active) 0.30f else 0.12f),
                            container,
                        ),
                    )
                    PlayerInterfaceStyle.CASSETTE_DECK -> Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.22f), container, container),
                    )
                    else -> Brush.verticalGradient(listOf(container, container))
                },
            )
            .border(
                width = 0.5.dp,
                color = edge,
                shape = shape,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                val now = uptimeMillis()
                if (now - lastTap.longValue >= tapWindowMs) {
                    lastTap.longValue = now
                    haptics.play(haptic)
                    onClick()
                }
            }
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = content, modifier = Modifier.size(iconSize))
        } else if (label != null) {
            Text(text = label, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = content)
        }
        if (active && interfaceStyle == PlayerInterfaceStyle.CASSETTE_DECK) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 2.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
        }
    }
}

/**
 * The two round, tonally filled keys beside the credits — share and like.
 *
 * A guest, a local file and a finished download all pass no like key; the
 * caller decides that before this is ever composed. [active] is the filled
 * secondary-container state, which is what makes a liked track readable at a
 * glance without a colour change of the glyph alone.
 */
@Composable
internal fun PlayerSurfaceButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    haptic: Haptic = Haptic.Tap,
) {
    val haptics = rememberHaptics()
    val tones = LocalPlayerTones.current
    val container by animateColorAsState(
        targetValue = if (active) {
            tones.secondaryContainer
        } else {
            tones.glass
        },
        animationSpec = tween(180),
        label = "surfaceButtonContainer",
    )
    val content by animateColorAsState(
        targetValue = if (active) tones.onSecondaryContainer else tones.onGlass,
        animationSpec = tween(180),
        label = "surfaceButtonContent",
    )
    val outline by animateColorAsState(
        targetValue = if (active) {
            tones.onSecondaryContainer.copy(alpha = 0.14f)
        } else {
            tones.outline
        },
        animationSpec = tween(180),
        label = "surfaceButtonOutline",
    )
    Box(
        modifier = modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(container)
            .border(1.dp, outline, CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                haptics.play(haptic)
                onClick()
            }
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * The line under the transport: normally the output, and the party's name
 * whenever there is one.
 *
 * A glass capsule with an output icon and a chevron, because the line is also
 * the way into the output switcher — the shape says so before the caption is
 * read. A party overrides the output rather than sitting beside it because the
 * two are not the same kind of fact. "Kushagra's Phone" answers which speaker
 * in this room; once there are four devices playing the same song, the room is
 * no longer what the listener is checking. The capsule opens the audio output
 * switcher, while the headphone control beside it handles Listen Together and
 * its member list.
 */
@Composable
internal fun OutputCaption(
    accountName: String?,
    onOpenAudioOutput: () -> Unit,
    /** Who's in it, before the settings page — see [ListenTogetherMembersSheet]. */
    onOpenMembers: () -> Unit,
    /**
     * Starts a party when there isn't one. The headphones beside the capsule
     * are the only way in when there isn't a party to open, so this is a real
     * control rather than a convenience.
     */
    onListenTogether: () -> Unit = {},
    interfaceStyle: PlayerInterfaceStyle = PlayerInterfaceStyle.UMTIFY_DEFAULT,
    playerColors: PlayerResolvedColors? = null,
) {
    val badge = rememberPartyBadge()
    val outputName = rememberAudioOutputName(accountName)
    val outputFormat by PlayerPlatform.host.outputFormat.collectAsStateWithLifecycle()
    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    // What the route is *capable* of, read off the negotiated AudioTrack —
    // the same figure the Audio Pipeline dialog states as fact, not what the
    // source merely claims.
    //
    // On its own this is a claim about the container, not about the music.
    // A float-capable route opens a float track for everything that plays
    // through it, so a 128kbps Opus scored exactly as high here as a studio
    // master and wore the same shine — which is what this used to do.
    val routeCarriesHiRes = outputFormat.carriesHiRes
    // So the stream has to be worth the container. Measured on the decoder's
    // own format rather than the source's advertised rung — the same figures
    // the Hi-Res Lossless badge below the seek bar reads, and for the same
    // reason: confirmed, not advertised.
    //
    // Both halves, because either alone says something the shine does not
    // mean. A hi-res file on the built-in speaker is capped at 16-bit before
    // it leaves the app, and a lossy stream stays lossy however wide the
    // track under it is. The shine means the device is receiving this music
    // at the quality it was sent in.
    val streamIsHiRes = nerdStats?.isHiRes == true
    val isHiResOutput = streamIsHiRes && routeCarriesHiRes
    // The host's first name, exactly as the output line already shortens the
    // account's — "Kushagra's Jam" alongside "Kushagra's Phone".
    val jamName = badge.hostFirstName
        ?.let { stringResource(Res.string.listen_together_jam, it) }
        ?: stringResource(Res.string.listen_together_jam_unnamed)
    // A pill rather than a bare line: the output is a control, and the icon,
    // name and chevron together say so before anything is tapped. Both halves
    // share one glass capsule so the switcher reads as a single destination.
    //
    // Keep the 48 dp touch target transparent around the compact glass capsule.
    val accent = playerColors?.primaryAccent ?: MaterialTheme.colorScheme.primary
    val badgeShape = when (interfaceStyle) {
        PlayerInterfaceStyle.CASSETTE_DECK -> RoundedCornerShape(8.dp)
        else -> RoundedCornerShape(50)
    }
    val listenTogetherDescription = stringResource(Res.string.listen_together)
    Row(
        modifier = Modifier.fillMaxWidth(0.86f),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .zIndex(12f)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onOpenAudioOutput,
                )
                .padding(vertical = 10.dp, horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .height(28.dp)
                    .widthIn(max = 240.dp)
                    .clip(badgeShape)
                    .background(
                        when (interfaceStyle) {
                            PlayerInterfaceStyle.CASSETTE_DECK -> Brush.verticalGradient(
                                listOf(accent.copy(alpha = 0.22f), Color.White.copy(alpha = 0.10f)),
                            )
                            PlayerInterfaceStyle.SYNTH_VINYL -> Brush.verticalGradient(
                                listOf(accent.copy(alpha = 0.12f), accent.copy(alpha = 0.08f)),
                            )
                            PlayerInterfaceStyle.HALO_ARCH -> Brush.verticalGradient(
                                listOf(accent.copy(alpha = 0.10f), accent.copy(alpha = 0.06f)),
                            )
                            else -> Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.10f)),
                            )
                        },
                    )
                    .border(
                        if (interfaceStyle == PlayerInterfaceStyle.SYNTH_VINYL) 1.dp else 0.5.dp,
                        when (interfaceStyle) {
                            PlayerInterfaceStyle.ARCH_DROP,
                            PlayerInterfaceStyle.HALO_ARCH,
                            PlayerInterfaceStyle.SYNTH_VINYL -> accent.copy(alpha = 0.42f)
                            PlayerInterfaceStyle.CASSETTE_DECK -> accent.copy(alpha = 0.55f)
                            else -> Color.White.copy(alpha = 0.18f)
                        },
                        badgeShape,
                    )
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = when {
                        badge.inParty -> Icons.Rounded.GraphicEq
                        interfaceStyle == PlayerInterfaceStyle.UMTIFY_DEFAULT -> Icons.Rounded.Speaker
                        else -> Icons.Rounded.Headphones
                    },
                    contentDescription = null,
                    tint = if (playerColors != null) accent.copy(alpha = 0.88f)
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                    modifier = Modifier.size(12.dp),
                )
                Spacer(Modifier.width(6.dp))
                if (!badge.inParty && isHiResOutput) {
                    ShimmerText(
                        text = outputName,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                        ),
                    )
                } else {
                    Text(
                        text = if (badge.inParty) jamName else outputName,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = playerColors?.onPillSurface
                            ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = if (playerColors != null) accent.copy(alpha = 0.74f)
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    modifier = Modifier.size(12.dp),
                )
            }
        }
        Spacer(Modifier.width(2.dp))
        val tones = LocalPlayerTones.current
        // The headphone control starts/joins a party, or opens its members
        // when already in one. Keep its full 48 dp target reachable on phones.
        Box(
            modifier = Modifier
                .size(48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = if (badge.inParty) onOpenMembers else onListenTogether,
                )
                .semantics { contentDescription = listenTogetherDescription },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(
                        if (playerColors != null) accent.copy(alpha = 0.12f)
                        else tones.primaryContainer.copy(alpha = 0.12f),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Headphones,
                    contentDescription = null,
                    tint = if (playerColors != null) accent.copy(alpha = 0.82f)
                    else tones.onSecondaryContainer.copy(alpha = 0.62f),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** The three fields of a party the player caption draws. */
private data class PartyBadge(
    val inParty: Boolean,
    val members: Int,
    val hostFirstName: String?,
)

private fun PartyUi.badge(): PartyBadge = PartyBadge(
    inParty = inParty,
    members = members.size,
    hostFirstName = members.firstOrNull(PartyMember::isHost)
        ?.displayName
        ?.trim()
        ?.split(Regex("\\s+"))
        ?.firstOrNull()
        ?.takeIf { it.isNotBlank() },
)

/**
 * Whether the host has taken control of the party this device is listening in.
 *
 * Same `distinctUntilChanged` treatment as [rememberPartyBadge], and for the
 * same reason: this answer changes about twice a party, while the state it is
 * read from is replaced every few seconds.
 *
 * @see ListenTogether.State.controlsLocked
 */
@Composable
internal fun rememberControlsLocked(): Boolean {
    val locked = remember {
        PlayerPlatform.host.party.map { it.controlsLocked }.distinctUntilChanged()
    }
    return locked
        .collectAsStateWithLifecycle(initialValue = PlayerPlatform.host.party.value.controlsLocked)
        .value
}

/**
 * [PartyBadge] as it changes, and only when it actually does.
 *
 * `distinctUntilChanged` is the point of this: the party's own state is
 * replaced on every heartbeat and every position report, none of which move any
 * of these three fields.
 */
@Composable
private fun rememberPartyBadge(): PartyBadge {
    val badges = remember {
        PlayerPlatform.host.party.map { it.badge() }.distinctUntilChanged()
    }
    return badges
        .collectAsStateWithLifecycle(initialValue = PlayerPlatform.host.party.value.badge())
        .value
}

/** A credit that links somewhere, when [browseId] is known. */
internal fun Modifier.opensPage(browseId: String?, onOpen: (String) -> Unit): Modifier =
    if (browseId == null) {
        this
    } else {
        clip(LinkPressShape).clickable { onOpen(browseId) }
    }

/**
 * The title's album link: tappable whenever the track names an album, id
 * or not — the host opens it by name when YouTube never linked one, the
 * same never-dead-end rule the artist credits beside it already follow.
 */
internal fun Modifier.opensAlbum(song: Song, onOpen: (String?) -> Unit): Modifier =
    if (song.albumId.isNullOrBlank() && song.albumName.isNullOrBlank()) {
        this
    } else {
        clip(LinkPressShape).clickable { onOpen(song.albumId) }
    }

/**
 * The press shape of anything in the player that links somewhere.
 *
 * Shared with [opensPage] so a credited name inside the artist line and a whole
 * title row above it answer a finger the same way, rather than one drawing a
 * rounded ripple and the other a square one.
 */
private val LinkPressShape = RoundedCornerShape(6.dp)

/** How fast the title/artist marquee crawls — unhurried, not a ticker. */
private const val MARQUEE_DP_PER_SEC = 26f

/** Clear air between the tail of the line and the copy chasing it round. */
private val MARQUEE_GAP = 48.dp

/** How long a line sits back at its start before the next pass — the "5 seconds" rest. */
private const val MARQUEE_REST_MS = 5_000L

/** Artist's head start is ceded to the title when both are scrolling, so they don't start as one block. */
internal const val MARQUEE_ARTIST_STAGGER_MS = 3_000L

/**
 * A single line of text that scrolls in place, only when it is too long for
 * [modifier]'s width to show in full.
 *
 * Idle text never animates — the scroll only kicks in once measurement proves
 * an ellipsis would otherwise be needed. When it does, the line is drawn twice
 * with [MARQUEE_GAP] between the copies and the pair is crawled leftwards by
 * exactly one copy-plus-gap: the trailing copy chases the leading one in from
 * the right and lands precisely where it started, so the offset reset at the
 * end of the pass falls under a copy already in position and cannot be seen.
 * The line therefore only ever travels one way — right to left, round and back
 * to its resting place — rather than bouncing back the way it came.
 *
 * A pass is: wait [startDelayMillis] (used to stagger the artist line behind
 * the title), crawl one full loop, then rest [MARQUEE_REST_MS] at the start
 * before going again. [onOverflowChange] reports whether this line is scrolling
 * at all, so a sibling line can decide whether it needs to stagger behind it.
 *
 * With [enabled] false the line is a plain ellipsised one — no copies, no
 * animation, nothing left running off screen.
 */
@Composable
internal fun MarqueeText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    startDelayMillis: Long = 0L,
    leading: (@Composable () -> Unit)? = null,
    onOverflowChange: (Boolean) -> Unit = {},
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(6.dp))
        }
        if (!enabled) {
            Text(
                text = text,
                style = style,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            return@Row
        }
        BoxWithConstraints(Modifier.weight(1f, fill = false).clipToBounds()) {
            val maxWidthPx = constraints.maxWidth
            val layout = remember(text, style, maxWidthPx) {
                textMeasurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
            }
            val overflowing = layout.size.width > maxWidthPx
            LaunchedEffect(overflowing) { onOverflowChange(overflowing) }

            // One whole copy plus the gap behind it: that is the distance at
            // which the second copy is sitting exactly where the first was.
            val travelPx = if (overflowing) {
                layout.size.width + with(density) { MARQUEE_GAP.roundToPx() }
            } else {
                0
            }

            val offsetX = remember { Animatable(0f) }
            // No crawl while backgrounded or under reduce-animation: the
            // loop's delay()s would otherwise wake for text nobody sees.
            val foreground = rememberIsForeground()
            val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
            LaunchedEffect(text, travelPx, startDelayMillis, foreground, reduceAnimation) {
                offsetX.snapTo(0f)
                if (travelPx <= 0 || !foreground || reduceAnimation) return@LaunchedEffect
                val pxPerMs = with(density) { MARQUEE_DP_PER_SEC.dp.toPx() } / 1000f
                val scrollMs = (travelPx / pxPerMs).roundToInt().coerceAtLeast(400)
                delay(startDelayMillis)
                while (true) {
                    offsetX.animateTo(-travelPx.toFloat(), tween(scrollMs, easing = LinearEasing))
                    // Invisible: the trailing copy has arrived at the leading
                    // one's starting mark, so the line is already back where
                    // this puts it.
                    offsetX.snapTo(0f)
                    delay(MARQUEE_REST_MS)
                }
            }

            Row(
                // Measured unbounded so the copies actually lay out at their
                // full width, wider than the clipped box around them — bounded,
                // the text is truncated during its own measurement and sliding
                // it sideways just moves an already-cut string.
                modifier = Modifier
                    .wrapContentWidth(align = Alignment.Start, unbounded = true)
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MarqueeLine(text = text, style = style, color = color)
                if (overflowing) {
                    Spacer(Modifier.width(MARQUEE_GAP))
                    MarqueeLine(text = text, style = style, color = color)
                }
            }
        }
    }
}

/** One copy of a marquee's line, laid out at its full width rather than clipped. */
@Composable
private fun MarqueeLine(text: String, style: TextStyle, color: Color) {
    Text(
        text = text,
        style = style,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Clip,
    )
}

/**
 * The artist line: [MarqueeText] again, with every credited name in it tappable.
 *
 * ## Why not a scrolling row of links
 *
 * It was tried, and it is the obvious thing to reach for. It cannot be made to
 * work: a scroll state has to mutate to move the text, and every mutation
 * cancels whatever the finger was doing. With the crawl advancing the row every
 * frame, a tap that landed was a tap on whatever name the crawl had moved a name
 * into the finger's place — tapping "Blacha 2115" opened "Bedoes 2115". The
 * crawl also ran a scroll mutation per frame, which is what stopped a drag from
 * ever holding the row still.
 *
 * [MarqueeText] has neither problem, because it never scrolls anything. It
 * measures the string, draws it twice, and slides the pair with an
 * `Animatable` — no scroll state, no pointer interaction, and a tap lands on the
 * name that is under it. So this is that component, unchanged in every respect
 * that can be seen: same measurement, same clip, same two copies with the same
 * gap, same travel, same pace, same rest, same stagger, same ellipsis-free
 * clipping.
 *
 * The only difference is inside the copies, where the single line of text is now
 * the stretches [creditSegments] cut it into. The stretches are laid out back to
 * back with no gap of their own, so the line measures and draws the same; only
 * the stretches that are credited carry a tap target, and a credit with no
 * channel behind it carries none.
 */
@Composable
internal fun ArtistCreditsMarquee(
    /** The credit line as the source spelled it — this is what gets drawn. */
    text: String,
    credits: List<ArtistCredit>,
    style: TextStyle,
    color: Color,
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    startDelayMillis: Long = 0L,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val segments = remember(text, credits) { creditSegments(text, credits) }

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (!enabled) {
            CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist)
            return@Row
        }
        BoxWithConstraints(Modifier.weight(1f, fill = false).clipToBounds()) {
            val maxWidthPx = constraints.maxWidth
            // Measured as one string, exactly as the single-line version measured
            // it, so the line starts crawling at the same moment and travels the
            // same distance.
            val layout = remember(text, style, maxWidthPx) {
                textMeasurer.measure(text = text, style = style, maxLines = 1, softWrap = false)
            }
            val overflowing = layout.size.width > maxWidthPx
            val travelPx = if (overflowing) {
                layout.size.width + with(density) { MARQUEE_GAP.roundToPx() }
            } else {
                0
            }

            val offsetX = remember { Animatable(0f) }
            // No crawl while backgrounded or under reduce-animation: the
            // loop's delay()s would otherwise wake for text nobody sees.
            val foreground = rememberIsForeground()
            val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
            LaunchedEffect(text, travelPx, startDelayMillis, foreground, reduceAnimation) {
                offsetX.snapTo(0f)
                if (travelPx <= 0 || !foreground || reduceAnimation) return@LaunchedEffect
                val pxPerMs = with(density) { MARQUEE_DP_PER_SEC.dp.toPx() } / 1000f
                val scrollMs = (travelPx / pxPerMs).roundToInt().coerceAtLeast(400)
                delay(startDelayMillis)
                while (true) {
                    offsetX.animateTo(-travelPx.toFloat(), tween(scrollMs, easing = LinearEasing))
                    // Invisible, for the reason the single-line version's is: the
                    // trailing copy has arrived where the leading one started.
                    offsetX.snapTo(0f)
                    delay(MARQUEE_REST_MS)
                }
            }

            Row(
                modifier = Modifier
                    .wrapContentWidth(align = Alignment.Start, unbounded = true)
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist)
                if (overflowing) {
                    Spacer(Modifier.width(MARQUEE_GAP))
                    CreditLine(segments = segments, style = style, color = color, onOpenArtist = onOpenArtist)
                }
            }
        }
    }
}

/**
 * One copy of the credit line: its stretches laid end to end, each credited one
 * tappable.
 *
 * No padding and no gap around a name, because any air of the project's own
 * would be air the single-line version never had — a name's tap target is its
 * glyphs, which is what the title above it does too.
 */
@Composable
private fun CreditLine(
    segments: List<CreditSegment>,
    style: TextStyle,
    color: Color,
    onOpenArtist: (browseId: String?, name: String) -> Unit,
) {
    segments.forEach { segment ->
        val credit = segment.credit
        Text(
            text = segment.text,
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            modifier = if (credit == null) {
                Modifier
            } else {
                Modifier
                    // The same shape a whole linked row presses with, so a name
                    // answers a finger the way the title above it does.
                    .clip(LinkPressShape)
                    // Tappable even with no channel behind it. YouTube links the
                    // credited artists inconsistently — the same album leaves
                    // one name linked and another not — so a name without an id
                    // is a name the reader still expects to be able to open, and
                    // the host resolves it by asking for that exact name and
                    // opening only what answers to it exactly.
                    .clickable { onOpenArtist(credit.browseId, credit.name) }
            },
        )
    }
}

/**
 * Measure a child wider than its slot by [gutter] on each side and place it back
 * over that margin, still reporting the original width to the parent.
 *
 * The lists are the only things in the player you can scroll, and the side
 * padding left a strip of bare sheet down each edge. A finger that drifted into
 * one scrolled nothing and closed the player instead. Matching content padding
 * puts every row back exactly where it was drawn, so this is invisible.
 */
internal fun Modifier.bleedHorizontally(gutter: Dp): Modifier = layout { measurable, constraints ->
    val extra = gutter.roundToPx() * 2
    val widened = if (constraints.hasBoundedWidth) {
        constraints.copy(
            minWidth = constraints.minWidth + extra,
            maxWidth = constraints.maxWidth + extra,
        )
    } else {
        constraints
    }
    val placeable = measurable.measure(widened)
    val width = (placeable.width - extra).coerceAtLeast(0)
    layout(width, placeable.height) {
        placeable.place(-(placeable.width - width) / 2, 0)
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val minutes = TimeUnit.MILLISECONDS.toMinutes(ms)
    val seconds = TimeUnit.MILLISECONDS.toSeconds(ms) % 60
    return "%d:%02d".format(Locale.ROOT, minutes, seconds)
}

/**
 * Every state the quality badge between the timestamps can be in. There is
 * deliberately no blank state: a track that is loading, switching sources,
 * playing a medium/low lossy stream, or playing from a local file whose
 * format was never measured still names its quality, instead of leaving
 * the gap empty and reading as if quality were unknown or broken.
 */
internal enum class PlaybackQualityBadge {
    UPGRADING,
    HI_RES_LOSSLESS,
    LOSSLESS,
    DOLBY_ATMOS,
    HIGH,
    MEDIUM,
    DATA_SAVER,
    LOCAL,
}

/**
 * Which badge to show, measured truth first.
 *
 * A measured snapshot always wins over intent: lossless/hi-res/Atmos only
 * from the decoder-fed [NerdStats.Snapshot] (never from a source claim, so
 * a lossy stream can never wear a lossless label), then the measured lossy
 * tiers. Only when nothing has been measured yet — loading, a source
 * switch with the snapshot nulled, a local file with no snapshot — does
 * the badge fall back to what was asked for ([requestedQuality]), or to
 * [PlaybackQualityBadge.LOCAL] for an on-device file. That fallback is a
 * statement of intent and is replaced the moment a measurement lands.
 */
internal fun playbackQualityBadge(
    isLoading: Boolean,
    stillRacing: Boolean,
    losslessRequested: Boolean,
    requestedQuality: AudioQuality,
    isLocal: Boolean,
    nerdStats: NerdStats.Snapshot?,
): PlaybackQualityBadge = when {
    // Still resolving a possible lossless copy: either a module is racing
    // YouTube for this track in the background (see
    // [NerdStats.racingLossless]) even though YouTube already won and is
    // audible, or the player is buffering a track lossless was requested
    // for with nothing measured yet. [stillRacing] is not gated on the
    // lossless preference: a module outranks YouTube on source order
    // alone, so the lookup runs — and can come back lossless — with that
    // switch off. The [isLoading] half is gated on `nerdStats == null`
    // rather than `nerdStats?.isLossless != true`: `isLoading` is just
    // STATE_BUFFERING, which a seek trips for a track whose quality
    // question was already settled, and gating on `!= true` flashed
    // "Upgrading Quality" over a track already known to be lossy.
    (stillRacing && nerdStats?.isLossless != true) ||
        (isLoading && losslessRequested && nerdStats == null) ->
        PlaybackQualityBadge.UPGRADING
    nerdStats?.isLossless == true ->
        if (nerdStats.isHiRes) PlaybackQualityBadge.HI_RES_LOSSLESS
        else PlaybackQualityBadge.LOSSLESS
    nerdStats?.isDolbyAtmos == true -> PlaybackQualityBadge.DOLBY_ATMOS
    nerdStats?.isHiQuality == true -> PlaybackQualityBadge.HIGH
    nerdStats?.isMediumQuality == true -> PlaybackQualityBadge.MEDIUM
    nerdStats?.isLowQuality == true -> PlaybackQualityBadge.DATA_SAVER
    // Nothing measured (or a snapshot with no usable rate): never blank.
    isLocal -> PlaybackQualityBadge.LOCAL
    else -> when (requestedQuality) {
        AudioQuality.LOW -> PlaybackQualityBadge.DATA_SAVER
        AudioQuality.MEDIUM -> PlaybackQualityBadge.MEDIUM
        AudioQuality.HIGH -> PlaybackQualityBadge.HIGH
        // Lossless was asked for but no race/buffering state above caught
        // it (e.g. playing a fallback while the hunt continues detached):
        // keep saying so calmly rather than claiming a tier not measured.
        AudioQuality.LOSSLESS -> PlaybackQualityBadge.UPGRADING
    }
}

/**
 * The gap between the two timestamps under the seek bar: the quality
 * badge, always. The stats line lives inside the sleeve (see the
 * bottom-centre overlay on the artwork Box above); the two say the same
 * thing at different resolutions, both read off the stream being decoded
 * rather than off what a source offered to send.
 */
@Composable
private fun LosslessOrStats(
    isLoading: Boolean,
    stillRacing: Boolean,
    losslessRequested: Boolean,
    requestedQuality: AudioQuality,
    isLocal: Boolean,
    nerdStats: NerdStats.Snapshot?,
    modifier: Modifier = Modifier,
) {
    val badge = playbackQualityBadge(
        isLoading = isLoading,
        stillRacing = stillRacing,
        losslessRequested = losslessRequested,
        requestedQuality = requestedQuality,
        isLocal = isLocal,
        nerdStats = nerdStats,
    )
    when (badge) {
        PlaybackQualityBadge.UPGRADING -> LosslessLabel(
            text = stringResource(Res.string.upgrading_quality),
            iconPainter = painterResource(Res.drawable.ic_lossless),
            // Breathes for as long as the search runs: a wait, not a result,
            // and the one badge state that is still going to change.
            pulsing = true,
            animated = false,
            modifier = modifier,
        )
        PlaybackQualityBadge.HI_RES_LOSSLESS,
        PlaybackQualityBadge.LOSSLESS -> LosslessLabel(
            // Same line Tidal, Qobuz and Apple Music draw it at — see
            // [NerdStats.Snapshot.isHiRes].
            text = stringResource(
                if (badge == PlaybackQualityBadge.HI_RES_LOSSLESS) {
                    Res.string.hi_res_lossless
                } else {
                    Res.string.lossless
                },
            ),
            iconPainter = painterResource(Res.drawable.ic_lossless),
            // Shimmer is reserved for the thing that was asked for and
            // confirmed. It is what makes the badge read as an achievement
            // rather than a label, which only one of these two is.
            animated = true,
            modifier = modifier,
        )
        PlaybackQualityBadge.DOLBY_ATMOS -> LosslessLabel(
            text = "Dolby Atmos",
            animated = true,
            iconPainter = painterResource(Res.drawable.ic_dolby_atmos),
            modifier = modifier,
        )
        // The lossy tiers and the local fallback: named plainly, never
        // dressed as lossless. A module's 320kbps tier, YouTube's ~160kbps
        // Opus, a data-saver stream and an unmeasured local file each say
        // what they are instead of leaving the badge blank.
        PlaybackQualityBadge.HIGH,
        PlaybackQualityBadge.MEDIUM,
        PlaybackQualityBadge.DATA_SAVER,
        PlaybackQualityBadge.LOCAL -> LosslessLabel(
            text = stringResource(
                when (badge) {
                    PlaybackQualityBadge.HIGH -> Res.string.high_quality
                    PlaybackQualityBadge.MEDIUM -> Res.string.medium_quality
                    PlaybackQualityBadge.DATA_SAVER -> Res.string.data_saver
                    else -> Res.string.local_quality
                },
            ),
            animated = false,
            iconPainter = rememberVectorPainter(Icons.Rounded.Headphones),
            // A Material glyph's own size is 24dp; the badge's are drawn small.
            iconSize = 13.dp,
            modifier = modifier,
        )
    }
}

/** A quality glyph ahead of the status label. */
@Composable
private fun LosslessLabel(
    text: String,
    animated: Boolean,
    iconPainter: Painter,
    modifier: Modifier = Modifier,
    /** Fades the whole label in and out, for a state that is still in progress. */
    pulsing: Boolean = false,
    /** Unspecified draws [iconPainter] at its own size. */
    iconSize: Dp = Dp.Unspecified,
) {
    // Only while asked for, and not at all under "Reduce animation": the
    // label then just holds still, which says "waiting" well enough.
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val pulse = if (pulsing && !reduceAnimation) {
        rememberInfiniteTransition(label = "upgradingPulse").animateFloat(
            initialValue = 1f,
            targetValue = UPGRADING_PULSE_LOW,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = UPGRADING_PULSE_MS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "upgradingPulseAlpha",
        )
    } else {
        null
    }
    Row(
        // Read in the layer, so a frame of the pulse is a redraw of this one
        // label — no recomposition, no relayout. ModulateAlpha fades each draw
        // call in place rather than through an offscreen buffer: the glyph and
        // the word never overlap, so there is nothing a buffer would fix.
        modifier = modifier.graphicsLayer {
            alpha = pulse?.value ?: 1f
            compositingStrategy = CompositingStrategy.ModulateAlpha
        },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = LocalPlayerTint.current.copy(alpha = if (animated) 0.7f else 0.45f)
        // At the drawable's own size — the wave is wide, the double-D
        // nearly square, and one box squashed one of them.
        Icon(
            painter = iconPainter,
            contentDescription = null,
            tint = tint,
            modifier = if (iconSize.isSpecified) Modifier.size(iconSize) else Modifier,
        )
        Spacer(Modifier.width(4.dp))
        if (animated) {
            ShimmerText(text = text)
        } else {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = (MaterialTheme.typography.labelMedium.fontSize.value + BADGE_SIZE_BUMP).sp,
                ),
                color = LocalPlayerTint.current.copy(alpha = 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * "Lossless", with a highlight band sweeping left to right across it every
 * three seconds — confirmed, not just claimed, so it's worth the shine.
 *
 * The band's width is measured off the text itself via [onSizeChanged]
 * rather than assumed, so the sweep always clears the word fully at both
 * ends instead of being sized for whatever length happened to be typical.
 *
 * [style] and [baseAlpha] default to the quality badge's own look; the output
 * caption under the transport passes its own so the same sweep can run across
 * a differently-sized, centred line without the badge's styling leaking in.
 */
@Composable
private fun ShimmerText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.Medium,
        fontSize = (MaterialTheme.typography.labelMedium.fontSize.value + BADGE_SIZE_BUMP).sp,
    ),
    baseAlpha: Float = 0.55f,
) {
    // The sweep ran for the whole track, paused included. It now exists
    // only while motion is allowed and the app is RESUMED; otherwise the
    // band rests off-text and the badge is plain.
    val reduceAnimation by PlayerSettings.reduceAnimation.collectAsStateWithLifecycle()
    val foreground = rememberIsForeground()
    val transition = rememberInfiniteTransition(label = "lossless-shimmer")
    val restingProgress = remember { mutableFloatStateOf(0f) }
    val progress: androidx.compose.runtime.State<Float> =
        if (!reduceAnimation && foreground) {
            transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 3_000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "lossless-shimmer-progress",
            )
        } else {
            restingProgress
        }
    val tint = LocalPlayerTint.current
    val baseColor = tint.copy(alpha = baseAlpha)
    // The glyphs are laid out and drawn once, in the plain tint, and the moving
    // band is painted over them in the draw phase with SrcIn — which keeps the
    // glyphs' coverage and takes the gradient's colour, the same pixels a
    // brush in the text style draws. As a brush the band was part of the
    // style, so every frame of the sweep recomposed the text for the whole
    // length of a lossless track.
    Text(
        text = text,
        style = style,
        color = tint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val width = size.width
                val band = width * 0.6f
                val center = -band + progress.value * (width + 2 * band)
                drawRect(
                    brush = Brush.linearGradient(
                        colorStops = arrayOf(0f to baseColor, 0.5f to tint, 1f to baseColor),
                        start = Offset(center - band, 0f),
                        end = Offset(center + band, 0f),
                    ),
                    blendMode = BlendMode.SrcIn,
                )
            },
    )
}

/**
 * "FLAC · 24-bit · 96.0 kHz · 2898 kbps · Qobuz" — whichever of those the
 * player has actually reported, all from the exact active candidate.
 *
 * Bitrate is the encoded stream's real compressed rate (container /
 * Content-Length over duration — ~1007 kbps for a 16-bit FLAC), never
 * the uncompressed PCM rate its samples decode to (1411 kbps), which
 * belongs only in Audio Pipeline's labelled PCM Data Rate row. When the
 * compressed rate was not measured the pill says so instead of
 * substituting the PCM figure. Bit depth is a lossless source property;
 * a lossy stream never shows the decoder's internal PCM depth here.
 */
@Composable
internal fun NerdStats.Snapshot.describe(): String? {
    val parts = buildList {
        val codec = when {
            isDolbyAtmos -> "E-AC-3 Atmos"
            isLossless -> codecLabel(mimeType) ?: "FLAC"
            else -> codecLabel(mimeType)
                ?: claimed?.codec?.uppercase(Locale.ROOT)?.takeIf { !it.equals("FLAC", ignoreCase = true) }
        }
        codec?.let(::add)
        if (isLossless) {
            bitDepth?.let { add(stringResource(Res.string.bit_depth, it)) }
        }
        sampleRateHz?.let { add(NerdStats.megahertzLabel(it) ?: "%.1f kHz".format(Locale.ROOT, it / 1000f)) }
        val encodedKbps = encodedBitrateKbps
        if (encodedKbps != null) {
            add("$encodedKbps kbps")
        } else if (isLossless) {
            // Briefly, while Content-Length / the live byte
            // measurement is still landing; "unknown" only when
            // every source genuinely had nothing.
            add(if (bitrateMeasuring) "Measuring\u2026" else "Bitrate unknown")
        }
        sourceName?.trim()
            ?.removePrefix("via ")
            ?.removePrefix("Via ")
            // A source label that already carries the codec as its own
            // token ("NetEase Hi-Res · FLAC") would repeat the codec part
            // above; drop that exact token, keep the provider wording.
            ?.split(" · ")
            ?.filterNot { token -> codec != null && token.equals(codec, ignoreCase = true) }
            ?.joinToString(" · ")
            ?.takeIf { it.isNotBlank() }
            ?.let(::add)
    }
    return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
}

/** The codec under its usual name rather than its MIME type. */
private fun codecLabel(mimeType: String?): String? = NerdStats.codecLabel(mimeType)

/** Wording for the stats line; see [TrackAnalysisState]. */
@Composable
private fun TrackAnalysisState.localizedLabel(): String = when (this) {
    TrackAnalysisState.ANALYSED -> stringResource(Res.string.analysis_complete)
    TrackAnalysisState.REFINING -> stringResource(Res.string.analysis_refining)
    TrackAnalysisState.ANALYSING -> stringResource(Res.string.analysis_in_progress)
    TrackAnalysisState.WAITING -> stringResource(Res.string.waiting)
    TrackAnalysisState.FAILED -> stringResource(Res.string.failed)
}
