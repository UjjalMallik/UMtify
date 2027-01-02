package com.music.bitchord.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.async
import com.music.bitchord.R
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.download.DownloadFormatOption
import com.music.bitchord.download.DownloadFormatResolver
import com.music.bitchord.ui.player.rememberEditedSong

/**
 * The sheet's lossless/Atmos rows as shared-cache candidates.
 * Every progress emission (and a manifest-cache hit seeding the
 * first frame) writes these through
 * [SourceResolver.rememberUMtifyStreams], so playback re-arm sees
 * the FLAC the picker lists even when the sheet closes before the
 * provider walk ends. Lossy rows, local files and non-stream URLs
 * never become playback candidates; an estimated size is not
 * carried as an exact one. Duration stays unknown rather than
 * borrowing the song's, which would make the reader's duration
 * check tautological. Pure, for tests.
 */
internal fun pickerCandidatesToCache(
    formats: List<DownloadFormatOption>,
): List<SourceStream> = formats
    .filter { it.isLossless || it.isDolbyAtmos }
    .filter { option ->
        val url = option.streamUrl.trim()
        url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("data:application/dash+xml", ignoreCase = true)
    }
    .map { option ->
        SourceStream(
            url = option.streamUrl.trim(),
            format = StreamFormat(
                codec = option.codec,
                kbps = option.bitrateKbps?.takeIf { it > 0 },
                sampleRateHz = option.sampleRateHz,
                bitDepth = option.bitDepth,
                sizeBytes = option.sizeBytes?.takeIf {
                    it > 0L && !option.isEstimatedSize
                },
            ),
            headers = option.headers,
            sourceConfigId = option.sourceConfigId,
            sourceName = option.sourceName,
            durationSec = option.durationSec,
            expiresAtMs = option.expiresAtMs,
        )
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadFormatSheet(
    song: Song,
    failedFormatIds: Set<String> = emptySet(),
    onDismiss: () -> Unit,
    onSelectFormat: (DownloadFormatOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val display = rememberEditedSong(song)
    val art = rememberRemoteArtworkUrl(song)

    // Seed from the resolver's manifest cache so reopening the sheet for a
    // just-resolved track renders its formats on the first frame.
    val cachedFormats = remember(song.videoId) {
        DownloadFormatResolver.peekCachedFormats(song)
    }
    var formats by remember(song.videoId) {
        mutableStateOf(cachedFormats ?: emptyList())
    }
    var pendingProviders by remember(song.videoId) { mutableStateOf<List<String>>(emptyList()) }
    var providerDiagnostics by remember(song.videoId) { mutableStateOf<List<String>>(emptyList()) }
    var diagnosticsExpanded by remember(song.videoId) { mutableStateOf(false) }
    var isComplete by remember(song.videoId) { mutableStateOf(cachedFormats != null) }

    LaunchedEffect(song.videoId) {
        if (cachedFormats == null) {
            formats = emptyList()
            pendingProviders = emptyList()
            providerDiagnostics = emptyList()
            isComplete = false
        }
        // Cache picker evidence incrementally: a manifest-cache
        // hit writes the shared cache before any walk (reopening
        // the sheet used to list instant FLAC playback never saw),
        // and each progress emission writes as rows arrive, so
        // closing the sheet early cannot strand them. Only a
        // changed URL set is re-written. The write is what the
        // playback sampler's picker-cache re-arm reads.
        var cachedCandidateUrls: Set<String> = emptySet()
        fun cachePickerCandidates(rows: List<DownloadFormatOption>) {
            val candidates = pickerCandidatesToCache(rows)
            val urls = candidates.map { it.url }.toSet()
            if (urls.isEmpty() || urls == cachedCandidateUrls) return
            cachedCandidateUrls = urls
            SourceResolver.rememberUMtifyStreams(
                song.title, song.artist, candidates,
            )
        }
        cachedFormats?.let(::cachePickerCandidates)
        try {
            DownloadFormatResolver.resolveFormatsFlow(song).collect { progress ->
                // Progressive snapshots are cumulative: rows already
                // shown are never wiped by a later provider answering.
                formats = progress.formats
                pendingProviders = progress.pendingProviders
                providerDiagnostics = progress.providerDiagnostics
                isComplete = progress.isComplete
                cachePickerCandidates(progress.formats)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Sheet dismissed (e.g. Offline Mode switched on): the
            // resolver jobs end with the sheet, and no state is
            // written into a composition that is going away.
            throw cancelled
        } catch (failure: Exception) {
            // Provider failures already surface as diagnostics /
            // incomplete rows; the sheet settles below either way.
        }
        isComplete = true
        pendingProviders = emptyList()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f))
            )
        },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            // Header: Artwork + Track details + Close
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val localUri = song.localUri ?: song.localPath
                val isLocal = isLocalArtUrl(art) || !localUri.isNullOrBlank()
                if (isLocal) {
                    LocalArtworkImage(
                        url = art ?: localUri.orEmpty(),
                        localUri = localUri,
                        contentDescription = null,
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentScale = ContentScale.Crop,
                        fallback = {
                            DefaultCoverTile(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop,
                            )
                        },
                    )
                } else {
                    AsyncImage(
                        model = art?.artworkAt(ROW_ART_PX),
                        contentDescription = null,
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentScale = ContentScale.Crop,
                    )
                }

                Spacer(Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = display.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = display.artist.ifBlank { stringResource(R.string.unknown_artist) },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cancel),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Subtitle / Banner
            if (failedFormatIds.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                    border = androidx.compose.foundation.BorderStroke(
                        0.8.dp,
                        MaterialTheme.colorScheme.error.copy(alpha = 0.5f),
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Download failed • Tap a workable format below to retry",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            } else {
                Text(
                    text = stringResource(R.string.select_audio_format_size),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                modifier = Modifier.padding(bottom = 12.dp),
            )

            // Providers still resolving (e.g. lossless addons): shown as a
            // slim status row only — formats below stay tappable meanwhile.
            if (pendingProviders.isNotEmpty() && formats.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = pendingProvidersLabel(pendingProviders),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Per-addon outcomes: which enabled sources returned a
            // file, and the real timeout/error reason for any that
            // did not — never a silently missing provider. Shown
            // live as each provider finishes (the still-waiting
            // names ride the pending row above), not held back
            // until every provider completes.
            // Waiting lines always hide: main-window completion can
            // land while a late provider lane is still checking,
            // and the pending row already names it.
            val visibleDiagnostics = providerDiagnostics.filterNot {
                it.endsWith(": waiting")
            }
            if (visibleDiagnostics.isNotEmpty()) {
                // Compact by default: one summary line per provider
                // outcome, full exact reasons one tap away. The raw
                // lines (lane-by-lane errors) used to wall off half
                // the sheet above the formats themselves.
                Column(modifier = Modifier.padding(bottom = 10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                diagnosticsExpanded = !diagnosticsExpanded
                            }
                            .padding(vertical = 2.dp),
                    ) {
                        Text(
                            text = compactDiagnosticSummary(visibleDiagnostics),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.more) +
                                if (diagnosticsExpanded) " \u25b4" else " \u25be",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (diagnosticsExpanded) {
                        visibleDiagnostics.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }

            // Formats list or loading
            if (formats.isEmpty() && !isComplete) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(FORMAT_LIST_MIN_HEIGHT),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(34.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 3.dp,
                        )
                        Text(
                            text = if (pendingProviders.isEmpty()) {
                                "Loading audio formats..."
                            } else {
                                pendingProvidersLabel(pendingProviders)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (formats.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FORMAT_LIST_MIN_HEIGHT)
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No downloadable formats found for this track.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                // Sort workable formats first, failed formats last, and
                // guarantee unique LazyColumn keys whatever a cached or
                // merged snapshot handed us — a duplicate key throws
                // inside the sheet and takes the whole picker down.
                val sortedFormats = remember(formats, failedFormatIds) {
                    downloadFormatRows(formats, failedFormatIds)
                }

                // A stable height band, not weight(1f, fill = false):
                // with a wrap-content column the sheet's expanded anchor
                // is measured off the content, so rows arriving (or the
                // loading box swapping for the list) changed the content
                // height under an already-expanded sheet and left it
                // anchored part-way down — formats flashed, then the
                // sheet sat hidden below its own anchor. A fixed band
                // keeps the anchor still while rows update in place.
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(
                            min = FORMAT_LIST_MIN_HEIGHT,
                            max = FORMAT_LIST_MAX_HEIGHT,
                        ),
                ) {
                    items(sortedFormats, key = { it.id }) { option ->
                        val isFailed = option.id in failedFormatIds
                        FormatOptionRow(
                            option = option,
                            isFailed = isFailed,
                            onClick = {
                                onSelectFormat(option)
                                onDismiss()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** "Still checking Lossless…" — addon providers are the lossless source. */
private fun pendingProvidersLabel(pendingProviders: List<String>): String {
    val names = pendingProviders
        .map { if (it == "UMtify") "Lossless" else it }
        .distinct()
    return "Still checking ${names.joinToString(", ")}…"
}

@Composable
private fun FormatOptionRow(
    option: DownloadFormatOption,
    isFailed: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val badgeColor = when {
        option.isDolbyAtmos || option.id.startsWith("dolby_atmos") -> Color(0xFF9C27B0) // Deep Spatial Purple
        option.isLossless && ((option.bitDepth ?: 16) > 16 || option.id.startsWith("flac_hires")) -> Color(0xFFFFB300) // Amber / Gold
        option.isLossless -> Color(0xFF26C6DA) // Cyan / Teal
        option.codec == "opus" -> Color(0xFFAB47BC) // Violet
        else -> Color(0xFF42A5F5) // Blue
    }

    val badgeText = when {
        option.isDolbyAtmos || option.id.startsWith("dolby_atmos") -> "ATMOS"
        option.isLossless && ((option.bitDepth ?: 16) > 16 || option.id.startsWith("flac_hires")) -> "HI-RES"
        option.isLossless -> "LOSSLESS"
        option.codec == "opus" -> "OPUS"
        else -> "M4A"
    }

    val alpha = if (isFailed) 0.5f else 1.0f

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = if (isFailed) 0.3f else 0.55f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (isFailed) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            },
        ),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Quality Badge
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeColor.copy(alpha = 0.16f * alpha))
                    .border(
                        0.8.dp,
                        badgeColor.copy(alpha = 0.6f * alpha),
                        RoundedCornerShape(8.dp),
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = badgeText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor.copy(alpha = alpha),
                )
            }

            Spacer(Modifier.width(12.dp))

            // Line 1 (Bold quality title) & Line 2 (Clean specs + Provider)
            Column(modifier = Modifier.weight(1f)) {
                val bitDepth = option.bitDepth ?: 16
                val qualityTitle = when {
                    option.isDolbyAtmos || option.id.startsWith("dolby_atmos") -> "Dolby Atmos • E-AC-3"
                    option.isLossless && (bitDepth > 16 || (option.sampleRateHz ?: 44100) > 48000) ->
                        "FLAC • $bitDepth-bit Hi-Res"
                    option.isLossless -> "FLAC • $bitDepth-bit Lossless"
                    // No fabricated tier defaults: a kbps nobody
                    // measured is omitted, never stamped 160/320
                    // over a file whose size says ~128.
                    option.codec.equals("opus", ignoreCase = true) ->
                        option.bitrateKbps?.takeIf { it > 0 }
                            ?.let { "Opus • $it kbps" } ?: "Opus"
                    else -> option.bitrateKbps?.takeIf { it > 0 }
                        ?.let { "M4A / AAC • $it kbps" } ?: "M4A / AAC"
                }
                Text(
                    text = qualityTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                // Last line of defence for cached rows built before
                // the sanitizer: a lossy row never displays
                // "Lossless FLAC" / "Hi-Res" as its source.
                // Resolved from the row's own metadata (stated name,
                // codec lossiness, URL host, extension identity): a
                // JioSaavn AAC row reads "JioSaavn"/"JioSaavn (Ext)"
                // even when its stated name was only format words.
                val sourceLabel = option.displaySourceName
                    ?: if (option.sourceName.isNullOrBlank()) {
                        "YouTube Music"
                    } else {
                        "Extension"
                    }
                val khzPart = option.sampleRateHz?.takeIf { it > 0 }?.let { sr ->
                    val khzVal = sr / 1000.0
                    if (sr % 1000 == 0) "${sr / 1000} kHz" else java.lang.String.format(java.util.Locale.US, "%.1f kHz", khzVal)
                }
                val kbpsPart = option.bitrateKbps?.takeIf { it > 0 }?.let { "$it kbps" }
                // A recorded candidate from an earlier resolve
                // is labelled as such: this walk may honestly
                // report its provider as lossy/none (rate
                // limited) while the earlier lossless row
                // still lists, and the two must not read as a
                // contradiction.
                val recordedPart = if (option.isRecordedCandidate) {
                    stringResource(R.string.download_recorded_candidate)
                } else {
                    null
                }
                val subtext = listOfNotNull(
                    khzPart, kbpsPart, sourceLabel, recordedPart,
                ).joinToString(" • ")
                Text(
                    text = subtext,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(8.dp))

            // Size pill or Failed badge
            if (isFailed) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.15f),
                    border = androidx.compose.foundation.BorderStroke(0.6.dp, MaterialTheme.colorScheme.error),
                ) {
                    Text(
                        text = "Failed",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    border = androidx.compose.foundation.BorderStroke(
                        0.5.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = option.formattedSize,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The batch counterpart of [DownloadFormatSheet]: the same quality/format
 * choices, priced for the whole selection. Tracks already in the
 * resolver's manifest cache seed instantly; the rest resolve with bounded
 * parallelism and the tiers aggregate progressively — combined size per
 * quality, from exact content lengths (`clen`/probed) where known and
 * duration × bitrate estimates (kept `~`-honest) where not.
 *
 * [songs] is what will actually be fetched: already-downloaded tracks are
 * filtered by the caller and reported in [alreadyDownloadedCount]. A tier
 * that cannot cover every track says so; the uncovered tracks enqueue at
 * the Settings download quality rather than being silently dropped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchDownloadFormatSheet(
    songs: List<Song>,
    alreadyDownloadedCount: Int = 0,
    onDismiss: () -> Unit,
    onSelectTier: (com.music.bitchord.download.BatchDownloadOptions.Tier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val distinct = remember(songs) { songs.distinctBy { it.videoId } }

    // Seed synchronously from the manifest cache: tracks priced moments
    // ago (single sheet or an overlapping batch) count as resolved on the
    // first frame and are not re-resolved at all.
    val distinctIds = distinct.map { it.videoId }
    val cachedSeed = remember(distinctIds) {
        distinct.mapNotNull { song ->
            DownloadFormatResolver.peekCachedFormats(song)?.let { song.videoId to it }
        }.toMap()
    }
    var optionsByTrack by remember(distinctIds) { mutableStateOf(cachedSeed) }
    var resolvedCount by remember(distinctIds) { mutableStateOf(cachedSeed.size) }
    var isComplete by remember(distinctIds) {
        mutableStateOf(distinct.isNotEmpty() && cachedSeed.size == distinct.size)
    }

    LaunchedEffect(distinctIds) {
        // Re-seed: the cache may have filled since composition.
        val seed = distinct.mapNotNull { song ->
            DownloadFormatResolver.peekCachedFormats(song)?.let { song.videoId to it }
        }.toMap()
        optionsByTrack = seed
        resolvedCount = seed.size
        val uncached = distinct.filter { it.videoId !in seed }
        if (uncached.isEmpty()) {
            isComplete = true
            return@LaunchedEffect
        }
        isComplete = false
        // Per-track resolution is cheap now (manifest cache, no blocking
        // size probes), so price more tracks in parallel.
        val semaphore = kotlinx.coroutines.sync.Semaphore(6)
        kotlinx.coroutines.coroutineScope {
            uncached.map { song ->
                async {
                    var counted = false
                    var acquired = false
                    var released = false
                    var cancelled = false
                    try {
                        semaphore.acquire()
                        acquired = true
                        try {
                            DownloadFormatResolver.resolveFormatsFlow(song).collect { progress ->
                                optionsByTrack = optionsByTrack + (song.videoId to progress.formats)
                                // Count on soft-complete: usable formats
                                // are in and only the slow unified walk
                                // may still add rows, so the spinner
                                // settles instead of holding the batch
                                // hostage to the slowest provider. Rows
                                // keep streaming into optionsByTrack
                                // afterwards. The semaphore slot frees
                                // only on true completion, so settled
                                // tracks do not spawn unbounded extra
                                // concurrent provider walks.
                                if ((progress.isSettled ||
                                        progress.isComplete) && !counted
                                ) {
                                    counted = true
                                    resolvedCount += 1
                                    if (resolvedCount >= distinct.size) isComplete = true
                                }
                                if (progress.isComplete && !released) {
                                    released = true
                                    semaphore.release()
                                }
                            }
                        } catch (failure: Exception) {
                            if (failure is kotlinx.coroutines.CancellationException) throw failure
                            // Provider failures surface as diagnostics /
                            // incomplete rows; the finally below still
                            // counts the track so the batch can settle.
                        }
                    } catch (cancellation: kotlinx.coroutines.CancellationException) {
                        // Sheet dismissed: never swallow cancellation —
                        // the old runCatching let this async complete
                        // normally and keep writing state into a
                        // composition that was going away.
                        cancelled = true
                        throw cancellation
                    } finally {
                        // Release only a permit actually acquired (a
                        // cancelled acquire holds none, and releasing
                        // anyway would inflate the semaphore past 6).
                        if (acquired && !released) semaphore.release()
                        if (!counted && !cancelled) resolvedCount += 1
                    }
                }
            }.forEach { it.await() }
        }
        isComplete = true
    }

    val tiers = remember(distinct, optionsByTrack) {
        com.music.bitchord.download.BatchDownloadOptions.aggregate(distinct, optionsByTrack)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f))
            )
        },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = androidx.compose.ui.res.pluralStringResource(
                            R.plurals.batch_download_title, distinct.size, distinct.size,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (alreadyDownloadedCount > 0) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = androidx.compose.ui.res.pluralStringResource(
                                R.plurals.batch_download_already,
                                alreadyDownloadedCount, alreadyDownloadedCount,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cancel),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.select_audio_format_size),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            if (!isComplete) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            R.string.batch_download_resolving, resolvedCount, distinct.size,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                modifier = Modifier.padding(vertical = 12.dp),
            )

            if (tiers.isEmpty() && isComplete) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.batch_download_no_formats),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(
                            min = FORMAT_LIST_MIN_HEIGHT,
                            max = FORMAT_LIST_MAX_HEIGHT,
                        ),
                ) {
                    items(tiers, key = { it.kind.name }) { tier ->
                        BatchTierRow(
                            tier = tier,
                            onClick = {
                                onSelectTier(tier)
                                onDismiss()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchTierRow(
    tier: com.music.bitchord.download.BatchDownloadOptions.Tier,
    onClick: () -> Unit,
) {
    val badgeColor = when (tier.kind) {
        com.music.bitchord.download.BatchDownloadOptions.TierKind.ATMOS -> Color(0xFF9C27B0)
        com.music.bitchord.download.BatchDownloadOptions.TierKind.HI_RES_LOSSLESS -> Color(0xFFFFB300)
        com.music.bitchord.download.BatchDownloadOptions.TierKind.LOSSLESS -> Color(0xFF26C6DA)
        com.music.bitchord.download.BatchDownloadOptions.TierKind.OPUS_HIGH,
        com.music.bitchord.download.BatchDownloadOptions.TierKind.OPUS -> Color(0xFFAB47BC)
        else -> Color(0xFF42A5F5)
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(badgeColor.copy(alpha = 0.16f))
                    .border(0.8.dp, badgeColor.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = tier.badge,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tier.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (tier.isComplete) {
                        androidx.compose.ui.res.pluralStringResource(
                            R.plurals.batch_download_total,
                            tier.totalTracks, tier.totalTracks, tier.formattedTotal,
                        )
                    } else {
                        stringResource(
                            R.string.batch_download_partial,
                            tier.coveredTracks, tier.totalTracks, tier.formattedTotal,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                border = androidx.compose.foundation.BorderStroke(
                    0.5.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = tier.formattedTotal,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** Stable height band for the format list; see the LazyColumn above. */
private val FORMAT_LIST_MIN_HEIGHT = 240.dp
private val FORMAT_LIST_MAX_HEIGHT = 440.dp

/**
 * Rows as the sheet lists them: workable formats first, failed ones last,
 * and at most one row per id. The resolver already mints unique ids, but
 * a cached snapshot or a merged progressive update must never be able to
 * hand the LazyColumn a duplicate key.
 */
internal fun downloadFormatRows(
    formats: List<DownloadFormatOption>,
    failedFormatIds: Set<String>,
): List<DownloadFormatOption> =
    formats
        .distinctBy { it.id }
        .sortedBy { if (it.id in failedFormatIds) 1 else 0 }

/**
 * One-line provider outcome summary: "Lossless FLAC: 24-bit · Qobuz:
 * 24-bit · JioSaavn: lossy". The full diagnostic lines stay available
 * expanded; nothing is dropped, only folded.
 */
internal fun compactDiagnosticSummary(lines: List<String>): String =
    lines.joinToString(" \u00b7 ") { line ->
        val name = line.substringBefore(':').trim()
        val rest = line.substringAfter(':', "").trim()
        val status = when {
            rest.startsWith("returned 24-bit") -> "24-bit"
            rest.startsWith("returned 16-bit") -> "16-bit"
            rest.startsWith("returned lossless") -> "lossless"
            rest.startsWith("returned lossy") -> "lossy"
            rest.startsWith("returned") -> "returned"
            rest.startsWith("none") -> "none"
            rest.contains("timeout", ignoreCase = true) -> "timeout"
            rest.contains("error", ignoreCase = true) -> "error"
            else -> rest.substringBefore(';').substringBefore('(').trim()
                .take(24)
        }
        if (name.isBlank() || status.isBlank()) line.take(40) else "$name: $status"
    }
