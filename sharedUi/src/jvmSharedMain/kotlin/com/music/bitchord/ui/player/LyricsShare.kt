package com.music.bitchord.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.cancel
import com.music.bitchord.sharedui.resources.create_lyrics_video
import com.music.bitchord.sharedui.resources.lyrics_share_pick_limit
import com.music.bitchord.sharedui.resources.lyrics_video_selected_duration
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.Haptics
import com.music.bitchord.ui.haptics.rememberHaptics
import org.jetbrains.compose.resources.stringResource

/**
 * One picked line, with the timing the synced video needs.
 *
 * @property subText The romanization or translation drawn small underneath, or
 * null when the panel was showing the original alone.
 * @property startMs Sung start in the track; null for untimed lyrics.
 * @property endMs Sung end where known (the line's own end, else the next
 * line's start); null for untimed lyrics.
 */
data class LyricsShareWord(val text: String, val startMs: Long, val endMs: Long)

data class LyricsShareLine(
    val text: String,
    val subText: String?,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val words: List<LyricsShareWord> = emptyList(),
)

/**
 * Everything the platform's video renderer needs, gathered once by the player.
 * The lines are always one continuous passage — the picker cannot produce a
 * selection with skipped lines in the middle.
 */
data class LyricsShareRequest(
    val song: Song,
    /** Resolved sleeve — remote URL or local file, whatever the player found. */
    val artworkUrl: String?,
    val lines: List<LyricsShareLine>,
)

/** Longest passage one lyrics video may hold, lead-in and tail included. */
const val LYRICS_VIDEO_MAX_MS = 30_000L

/** Lead-in before the first line plus tail after the last, inside the cap. */
const val LYRICS_VIDEO_LEAD_TAIL_MS = 1_000L

/**
 * How long an untimed line is estimated to take to sing, from its length.
 * The picker caps untimed selections with this and the video plan spreads
 * untimed lines by it, so the counter the reader sees is the video they get.
 */
fun lyricsLineEstimateMs(text: String): Long =
    (1_400L + text.trim().length * 85L).coerceIn(1_800L, 4_500L)

/**
 * The video length of the continuous passage [range] over [lines]: sung span
 * plus lead-in and tail for timed lyrics, the sum of per-line estimates for
 * untimed ones. Blank (instrumental) lines inside the range cost their real
 * time when timed and nothing when untimed, matching what is rendered.
 */
fun lyricsSelectionDurationMs(lines: List<LyricLine>, range: IntRange): Long {
    if (lines.isEmpty() || range.isEmpty()) return 0L
    val first = range.first.coerceIn(lines.indices)
    val last = range.last.coerceIn(lines.indices)
    if (last < first) return 0L
    val synced = lines.any { it.timeMs > 0 }
    if (!synced) {
        return (first..last).sumOf { index ->
            val text = lines[index].text
            if (text.isBlank()) 0L else lyricsLineEstimateMs(text)
        }
    }
    val startMs = lines[first].timeMs
    val lastLine = lines[last]
    val endMs = lastLine.sungUntilMs?.takeIf { it > lastLine.timeMs }
        ?: lines.getOrNull(last + 1)?.timeMs?.takeIf { it > lastLine.timeMs }
        ?: (lastLine.timeMs + lyricsLineEstimateMs(lastLine.text))
    return (endMs - startMs + LYRICS_VIDEO_LEAD_TAIL_MS).coerceAtLeast(0L)
}

/**
 * The continuous range one tap produces — never a set with holes.
 *
 * No selection yet: the tapped line alone. Tapping outside the range extends
 * it to the tapped line, filling every line between. Tapping an endpoint
 * shrinks the range from that end (the only line tapped away clears the
 * selection). Tapping an interior line shrinks the range to end there.
 */
fun lyricsRangeAfterTap(current: IntRange?, tapped: Int): IntRange? = when {
    current == null || current.isEmpty() -> tapped..tapped
    tapped < current.first -> tapped..current.last
    tapped > current.last -> current.first..tapped
    current.first == current.last -> null
    tapped == current.first -> (current.first + 1)..current.last
    tapped == current.last -> current.first..(current.last - 1)
    else -> current.first..tapped
}

/** The outcome of one tap: the range to keep, and whether the cap refused it. */
data class LyricsRangeResult(val range: IntRange?, val refusedForCap: Boolean)

/**
 * [lyricsRangeAfterTap] with the 30-second cap applied. Extending past the cap
 * is refused and the previous range is kept whole; shrinking is always
 * allowed, and a single line longer than the cap may still be picked alone
 * (the video trims it and says so) rather than being unpickable.
 */
fun lyricsRangeAfterTapCapped(
    lines: List<LyricLine>,
    current: IntRange?,
    tapped: Int,
    maxMs: Long = LYRICS_VIDEO_MAX_MS,
): LyricsRangeResult {
    val candidate = lyricsRangeAfterTap(current, tapped)
        ?: return LyricsRangeResult(null, refusedForCap = false)
    val expanding = current == null ||
        candidate.first < current.first || candidate.last > current.last
    if (expanding && candidate.count() > 1 &&
        lyricsSelectionDurationMs(lines, candidate) > maxMs
    ) {
        return LyricsRangeResult(current, refusedForCap = true)
    }
    return LyricsRangeResult(candidate, refusedForCap = false)
}

/**
 * Whether a lyrics video can be made here at all. Reading false on a platform
 * keeps the pick mode off a desktop: there is nowhere to render the video.
 */
val lyricsShareAvailable: Boolean
    get() = PlayerPlatform.host.lyricsShareAvailable

/**
 * The pick mode: one continuous range of lines, how long it runs, and what
 * can be done with it.
 */
internal class LyricsPicker(
    /** Whether the reader is choosing lines for a lyrics video. */
    val picking: Boolean,
    /** The chosen continuous range, as indices into the panel's own list. */
    val picks: Set<Int>,
    /** Length of the chosen passage in milliseconds, for the 30s counter. */
    val selectedDurationMs: Long,
    /** Long-press on a line: start picking, or fold that line into the range. */
    val pick: (Int) -> Unit,
    /** Tap while picking: extend or shrink the continuous range. */
    val toggle: (Int) -> Unit,
    val cancel: () -> Unit,
    /** Hands the chosen passage over as a video request. */
    val share: () -> Unit,
    /** Header share button: enter picking with nothing preselected. */
    val beginPicking: () -> Unit,
)

/**
 * The pick mode's state machine. The selection is a single [IntRange] so a
 * skipped line in the middle is unrepresentable, and every extension is
 * checked against the 30-second video cap before it lands.
 */
@Composable
internal fun rememberLyricsPicker(
    song: Song,
    /** The panel's lines, index for index with the picks. */
    lines: List<LyricLine>?,
    /** The translation or romanization drawn under each line, if any. */
    subLines: List<LyricLine>?,
    artworkUrl: String?,
    haptics: Haptics,
    /** Where the finished request goes; never called on a platform that has none. */
    onCard: (LyricsShareRequest) -> Unit,
): LyricsPicker {
    val capMessage = stringResource(Res.string.lyrics_share_pick_limit)

    var picking by remember { mutableStateOf(false) }
    var range by remember { mutableStateOf<IntRange?>(null) }

    // The range indexes into [lines], and the panel outlives changes to it —
    // another track or a re-fetched verse would otherwise leave a stale range
    // pointing at lines that are no longer there.
    LaunchedEffect(song.videoId, lines) {
        picking = false
        range = null
    }

    val toggle: (Int) -> Unit = { index ->
        val source = lines.orEmpty()
        val line = source.getOrNull(index)
        // An instrumental blank cannot start a passage, but one inside or at
        // the end of a range is part of the passage's real time.
        if (line != null && !(range == null && line.text.isBlank())) {
            val result = lyricsRangeAfterTapCapped(source, range, index)
            if (result.refusedForCap) {
                haptics.play(Haptic.Tap)
                PlayerPlatform.host.showMessage(capMessage)
            } else {
                // Shrinking can leave only an instrumental blank; that is
                // no passage at all, so the selection clears instead.
                val candidate = result.range
                range = if (candidate != null &&
                    candidate.all { source.getOrNull(it)?.text.isNullOrBlank() }
                ) {
                    null
                } else {
                    candidate
                }
            }
        }
    }
    // The only way in, so it has to open the mode *and* — once the mode is
    // open — behave exactly as a tap does.
    val pick: (Int) -> Unit = { index ->
        if (picking) {
            toggle(index)
        } else {
            haptics.play(Haptic.Select)
            picking = true
            range = null
            toggle(index)
        }
    }
    val cancel: () -> Unit = {
        picking = false
        range = null
    }
    // Header share button: the same mode a long-press opens, but with nothing
    // preselected — the header names no line, so there is nothing to fold in.
    val beginPicking: () -> Unit = {
        if (!picking) {
            haptics.play(Haptic.Select)
            picking = true
            range = null
        }
    }
    val share: () -> Unit = {
        val source = lines.orEmpty()
        val chosen = range
        // Synced lyrics stamp every line, including one sung from 0:00; only
        // a verse with no stamps at all is untimed.
        val synced = source.any { it.timeMs > 0 }
        val picked = if (chosen == null) {
            emptyList()
        } else {
            chosen.mapNotNull { index ->
                val line = source.getOrNull(index) ?: return@mapNotNull null
                if (line.text.isBlank()) return@mapNotNull null
                val sub = subLines?.getOrNull(index)?.text
                val nextStart = source.getOrNull(index + 1)?.timeMs
                LyricsShareLine(
                    text = line.text,
                    subText = sub?.takeIf { it.isNotBlank() && it != line.text },
                    startMs = if (synced) line.timeMs else null,
                    endMs = if (synced) {
                        line.sungUntilMs ?: nextStart?.takeIf { it > line.timeMs }
                    } else {
                        null
                    },
                    words = line.words.map {
                        LyricsShareWord(it.text, it.startMs, it.endMs)
                    },
                )
            }
        }
        if (picked.isNotEmpty()) {
            onCard(LyricsShareRequest(song = song, artworkUrl = artworkUrl, lines = picked))
        }
        cancel()
    }

    val currentRange = range
    return LyricsPicker(
        picking = picking,
        picks = currentRange?.toSet() ?: emptySet(),
        selectedDurationMs = if (currentRange == null) {
            0L
        } else {
            lyricsSelectionDurationMs(lines.orEmpty(), currentRange)
        },
        pick = pick,
        toggle = toggle,
        cancel = cancel,
        share = share,
        beginPicking = beginPicking,
    )
}

/**
 * The floating bar while lines are being picked: Cancel, the selected-length
 * counter against the 30-second cap, and Create video.
 */
@Composable
internal fun LyricsPickBar(
    /** False until something is picked. */
    shareEnabled: Boolean,
    /** Length of the current continuous selection, for the counter. */
    selectedDurationMs: Long,
    onCancel: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    val selectedSeconds = ((selectedDurationMs + 500L) / 1_000L).toInt()
    val fraction = (selectedDurationMs.toFloat() / LYRICS_VIDEO_MAX_MS)
        .coerceIn(0f, 1f)
    Row(
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF141414).copy(alpha = 0.92f))
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PickAction(
            label = stringResource(Res.string.cancel),
            icon = Icons.Rounded.Close,
            accent = false,
            enabled = true,
            modifier = Modifier.weight(1f),
            onClick = {
                haptics.play(Haptic.Tap)
                onCancel()
            },
        )
        Column(
            modifier = Modifier.width(88.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = stringResource(
                    Res.string.lyrics_video_selected_duration,
                    selectedSeconds,
                ),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.W700,
                color = if (fraction >= 1f) {
                    Color(0xFFFFC46B)
                } else {
                    Color.White.copy(alpha = 0.9f)
                },
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.18f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            if (fraction >= 1f) {
                                Color(0xFFFFC46B)
                            } else {
                                Color.White.copy(alpha = 0.9f)
                            },
                        ),
                )
            }
        }
        PickAction(
            label = stringResource(Res.string.create_lyrics_video),
            icon = Icons.Rounded.Share,
            accent = true,
            enabled = shareEnabled,
            modifier = Modifier.weight(1.2f),
            onClick = {
                haptics.play(Haptic.Select)
                onShare()
            },
        )
    }
}

/** One button of [LyricsPickBar], in the player's own colours. */
@Composable
private fun RowScope.PickAction(
    label: String,
    icon: ImageVector,
    /** The one that sends it, which is the one that should be reached for. */
    accent: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val background = if (accent) {
        Color.White.copy(alpha = if (enabled) 1f else 0.3f)
    } else {
        Color.White.copy(alpha = if (enabled) 0.10f else 0.05f)
    }
    val foreground = if (accent) {
        Color(0xFF121212).copy(alpha = if (enabled) 1f else 0.4f)
    } else {
        Color.White.copy(alpha = if (enabled) 0.85f else 0.4f)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 15.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = foreground,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.W700,
            color = foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
