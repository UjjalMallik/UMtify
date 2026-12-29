package com.music.bitchord.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.LocalGroup
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.playingRowMatcher
import com.music.bitchord.ui.OfflineFolder
import com.music.bitchord.ui.OfflineHome
import com.music.bitchord.ui.OfflineHomeDerivation
import com.music.bitchord.ui.OfflineSegment
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.stableOccurrenceKeys
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.LocalArtworkImage
import com.music.bitchord.ui.components.MOSAIC_ART_MAX_PX
import com.music.bitchord.ui.components.SongRow
import com.music.bitchord.ui.components.isLocalArtUrl
import com.music.bitchord.ui.components.rememberRemoteArtworkUrl
import com.music.bitchord.ui.components.rememberOnlineAlbumArtworkUrl
import com.music.bitchord.ui.components.liquidGlassCard
import com.music.bitchord.ui.player.MeshGradientBackground
import com.music.bitchord.ui.player.MeshPalette


/**
 * Home when there is nothing to stream: one offline hub.
 *
 * A single quick-access row (Offline Star collage, Downloads, Local, Cached — each
 * once), then a segmented [All Songs | Albums | Downloads | Local Folders]
 * browser. There is deliberately no search bar on this screen — the bottom
 * navigation's Search button opens the offline search input directly. It
 * never asks
 * for the network; every list is read off disk by
 * [com.music.bitchord.ui.MainViewModel.loadOfflineHome].
 */
@Composable
fun OfflineHomeScreen(
    data: OfflineHome?,
    listState: LazyListState,
    contentPadding: PaddingValues,
    title: String,
    /** Whether the device can reach the internet, which decides if the chip can be dismissed. */
    networkAvailable: Boolean,
    /** Whether the listener switched Offline mode on themselves in Settings. */
    manualOffline: Boolean,
    onExitOfflineMode: () -> Unit,
    onOpenFolder: (browseId: String, title: String, subtitle: String) -> Unit,
    /** The Offline Star card: opens its playlist, empty state and all. */
    onOpenOfflineStar: () -> Unit,
    onOpenGroup: (LocalGroup) -> Unit,
    onPlay: (songs: List<Song>, index: Int, source: String) -> Unit,
    /** The shuffle glyph: the queue is built shuffled, so only the track that leads it is picked here. */
    onShuffleAll: (songs: List<Song>, source: String) -> Unit,
    currentSong: Song?,
    isPlaying: Boolean,
    /**
     * The selected segment, hoisted to the view model so playing, deleting,
     * refreshing, or returning from a detail page never resets it to
     * All Songs — see [com.music.bitchord.ui.OfflineSegmentState].
     */
    segment: OfflineSegment,
    onSegmentChange: (OfflineSegment) -> Unit,
    /** Row ⋮ / long-press menu. Null hides the affordance until wired. */
    onSongMenu: ((Song) -> Unit)? = null,
    /** Audio permission granted from the banner: reconcile + rescan. */
    onAudioPermissionGranted: () -> Unit = {},
    onDismissRecoveryNotice: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showLocalManager by remember { mutableStateOf(false) }
    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            onAudioPermissionGranted()
        } else {
            Toast.makeText(
                context,
                context.getString(R.string.storage_required_read),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    if (showLocalManager) {
        LocalMusicManagerDialog(
            onDismiss = { showLocalManager = false },
        )
    }
    val downloadsLabel = stringResource(R.string.downloads)
    val localLabel = stringResource(R.string.local_music)
    val cachedLabel = stringResource(R.string.cached_songs)
    val starLabel = stringResource(R.string.offline_star)
    val allSongsLabel = stringResource(R.string.offline_all_songs)
    val albumsLabel = stringResource(R.string.albums)
    val foldersLabel = stringResource(R.string.offline_local_folders)
    val nothingLabel = stringResource(R.string.offline_nothing_yet)

    val offlineHomeBg = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp)
    // Builder prep cached on snapshot identity: the LazyColumn DSL
    // below re-runs on every recomposition (playback state included),
    // and the occurrence keys, grid chunking and playing-row matcher
    // are all O(n) over the whole device library. Identity, not
    // remember(data): data-class equality would walk every song on
    // every recomposition to decide nothing changed.
    val prep = remember { OfflinePrepCache() }
    if (prep.data !== data || prep.segment != segment) {
        prep.data = data
        prep.segment = segment
        prep.segmentSongs = when (segment) {
            OfflineSegment.ALL_SONGS -> data?.allSongs.orEmpty()
            OfflineSegment.DOWNLOADS -> data?.downloads.orEmpty()
            else -> emptyList()
        }
        prep.segmentSongKeys = stableOccurrenceKeys(prep.segmentSongs) {
            "song-${OfflineHomeDerivation.identityKey(it)}"
        }
        prep.albumRows = data?.albums.orEmpty().chunked(2)
        prep.folderRows = data?.folders.orEmpty().chunked(2)
        prep.matcherSongs = null
    }
    if (prep.matcherSongs !== prep.segmentSongs || prep.matcherCurrent != currentSong) {
        prep.matcherSongs = prep.segmentSongs
        prep.matcherCurrent = currentSong
        prep.isCurrentSegmentSong = playingRowMatcher(prep.segmentSongs, currentSong)
    }
    val segmentSongs = prep.segmentSongs
    val segmentSongKeys = prep.segmentSongKeys
    val isCurrentSegmentSong = prep.isCurrentSegmentSong
    val albumRows = prep.albumRows
    val folderRows = prep.folderRows
    val segmentLabels = remember(allSongsLabel, albumsLabel, downloadsLabel, foldersLabel) {
        mapOf(
            OfflineSegment.ALL_SONGS to allSongsLabel,
            OfflineSegment.ALBUMS to albumsLabel,
            OfflineSegment.DOWNLOADS to downloadsLabel,
            OfflineSegment.LOCAL_FOLDERS to foldersLabel,
        )
    }
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .background(offlineHomeBg),
        contentPadding = contentPadding,
    ) {
        item(key = "offline-title", contentType = "header") { OfflineTitle(title) }
        item(key = "offline-network-chip", contentType = "network_chip") {
            OfflineChip(
                networkAvailable = networkAvailable,
                manualOffline = manualOffline,
                onExit = onExitOfflineMode,
                modifier = Modifier
                    .padding(horizontal = PAGE_GUTTER)
                    .padding(bottom = 14.dp),
            )
        }
        val snapshot = data ?: return@LazyColumn

        // Recovery affordances instead of a bare zero: permission,
        // recovered downloads, local setup, lost SAF grant.
        if (snapshot.needsAudioPermission) {
            item(key = "offline-permission-banner", contentType = "banner") {
                OfflineBanner(
                    title = stringResource(R.string.offline_permission_title),
                    body = stringResource(R.string.offline_permission_body),
                    actionLabel = stringResource(R.string.offline_permission_allow),
                    onAction = { audioPermissionLauncher.launch(audioPermission) },
                )
            }
        }
        if (snapshot.recoveredDownloads > 0) {
            item(key = "offline-recovered-banner", contentType = "banner") {
                OfflineBanner(
                    title = stringResource(
                        R.string.offline_recovered_title,
                        snapshot.recoveredDownloads,
                    ),
                    body = stringResource(R.string.offline_recovered_body),
                    actionLabel = stringResource(R.string.offline_recovered_dismiss),
                    onAction = onDismissRecoveryNotice,
                )
            }
        }
        if (snapshot.needsLocalSetup) {
            item(key = "offline-local-setup-banner", contentType = "banner") {
                OfflineBanner(
                    title = stringResource(R.string.offline_local_setup_title),
                    body = stringResource(R.string.offline_local_setup_body),
                    actionLabel = stringResource(R.string.offline_local_setup_open),
                    onAction = { showLocalManager = true },
                )
            }
        }
        if (snapshot.needsSafRepick) {
            item(key = "offline-saf-banner", contentType = "banner") {
                OfflineBanner(
                    title = stringResource(R.string.offline_saf_lost_title),
                    body = stringResource(R.string.offline_saf_lost_body),
                    actionLabel = stringResource(R.string.offline_local_setup_open),
                    onAction = { showLocalManager = true },
                )
            }
        }

        // One quick-access row, each destination exactly once.
        item(key = "offline-quick-access", contentType = "quick_access") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(bottom = 16.dp),
            ) {
                item(key = "quick-offline-star", contentType = "quick_access_card") {
                    StarQuickCard(
                        label = starLabel,
                        songs = snapshot.starred,
                        onClick = onOpenOfflineStar,
                    )
                }
                item(key = "quick-downloads", contentType = "quick_access_card") {
                    QuickCard(
                        label = downloadsLabel,
                        count = snapshot.downloads.size,
                        icon = Icons.Rounded.Download,
                        songs = snapshot.downloads,
                        onClick = { onSegmentChange(OfflineSegment.DOWNLOADS) },
                    )
                }
                item(key = "quick-local", contentType = "quick_access_card") {
                    QuickCard(
                        label = localLabel,
                        count = snapshot.local.size,
                        icon = Icons.Rounded.Folder,
                        songs = snapshot.local,
                        onClick = { onSegmentChange(OfflineSegment.LOCAL_FOLDERS) },
                    )
                }
                item(key = "quick-cached", contentType = "quick_access_card") {
                    QuickCard(
                        label = cachedLabel,
                        count = snapshot.cached.size,
                        icon = Icons.Rounded.Bolt,
                        songs = snapshot.cached,
                        onClick = { onOpenFolder(CACHE_FOLDER_BROWSE_ID, cachedLabel, "") },
                    )
                }
            }
        }

        item(key = "offline-segments", contentType = "segments") {
            OfflineSegmentedControl(
                segment = segment,
                labels = segmentLabels,
                onSelect = onSegmentChange,
                modifier = Modifier
                    .padding(horizontal = PAGE_GUTTER)
                    .padding(bottom = 12.dp),
            )
        }

        val filteredSongs = segmentSongs
        val sourceLabel = if (segment == OfflineSegment.DOWNLOADS) downloadsLabel else allSongsLabel

        if (segment == OfflineSegment.ALL_SONGS || segment == OfflineSegment.DOWNLOADS) {
            if (filteredSongs.isNotEmpty()) {
                item(key = "offline-play-shuffle", contentType = "actions") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PAGE_GUTTER)
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OfflineActionPill(
                            label = stringResource(R.string.offline_play_all),
                            icon = Icons.Rounded.PlayArrow,
                            onClick = { onPlay(filteredSongs, 0, sourceLabel) },
                            modifier = Modifier.weight(1f),
                        )
                        OfflineActionPill(
                            label = stringResource(R.string.offline_shuffle_all),
                            icon = Icons.Rounded.Shuffle,
                            onClick = { onShuffleAll(filteredSongs, sourceLabel) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            if (filteredSongs.isEmpty()) {
                item(key = "offline-no-results") {
                    MessageState(nothingLabel)
                }
            } else {
                itemsIndexed(
                    items = filteredSongs,
                    key = { index, _ -> segmentSongKeys[index] },
                    contentType = { _, _ -> "offline_song_row" },
                ) { index, song ->
                    SongRow(
                        song = song,
                        onClick = { onPlay(filteredSongs, index, sourceLabel) },
                        onLongPress = onSongMenu?.let { menu -> { menu(song) } },
                        onMore = onSongMenu?.let { menu -> { menu(song) } },
                        isCurrent = isCurrentSegmentSong(song),
                        isPlaying = isCurrentSegmentSong(song) && isPlaying,
                        showQualityBadge = true,
                    )
                }
            }
        }

        if (segment == OfflineSegment.ALBUMS) {
            val albums = snapshot.albums
            if (albums.isEmpty()) {
                item(key = "offline-albums-empty") {
                    MessageState(nothingLabel)
                }
            } else {
                items(
                    items = albumRows,
                    key = { row -> "album-row-" + row.joinToString("|") { it.browseId } },
                    contentType = { "offline_album_row" },
                ) { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PAGE_GUTTER)
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        row.forEach { group ->
                            AlbumCard(
                                group = group,
                                onClick = { onOpenGroup(group) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        if (segment == OfflineSegment.LOCAL_FOLDERS) {
            val folders = snapshot.folders
            if (folders.isEmpty()) {
                item(key = "offline-folders-empty") {
                    MessageState(nothingLabel)
                }
            } else {
                items(
                    items = folderRows,
                    key = { row -> "folder-row-" + row.joinToString("|") { it.key } },
                    contentType = { "offline_folder_row" },
                ) { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PAGE_GUTTER)
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        row.forEach { folder ->
                            FolderCard(
                                folder = folder,
                                onClick = {
                                    onOpenGroup(
                                        LocalGroup(
                                            browseId = "local:folder:${folder.key}",
                                            title = folder.name,
                                            subtitle = folder.path,
                                            thumbnailUrl = folder.coverSongs
                                                .firstNotNullOfOrNull { it.thumbnailUrl },
                                            type = BrowseType.OTHER,
                                            songs = folder.songs,
                                        ),
                                    )
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        item(key = "offline-bottom-spacer") { Spacer(Modifier.height(24.dp)) }
    }
}

/** [All Songs | Albums | Downloads | Local Folders], one glass track. */
@Composable
private fun OfflineSegmentedControl(
    segment: OfflineSegment,
    labels: Map<OfflineSegment, String>,
    onSelect: (OfflineSegment) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Row(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassCard(shape = RoundedCornerShape(percent = 50), isLight = isLight)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OfflineSegment.entries.forEach { entry ->
            val selected = entry == segment
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(
                        if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
                        } else {
                            Color.Transparent
                        },
                    )
                    .clickable { onSelect(entry) }
                    .padding(horizontal = 6.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = labels[entry].orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun OfflineActionPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Row(
        modifier = modifier
            .liquidGlassCard(shape = RoundedCornerShape(percent = 50), isLight = isLight)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One mosaic cell: a starred cover, or a star placeholder while fewer than four are starred. */
@Composable
private fun StarMosaicTile(song: Song?, modifier: Modifier = Modifier) {
    if (song != null) {
        MosaicTile(song, modifier)
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Offline Star as a dynamic 2x2 collage of the starred songs on this device. */
@Composable
private fun StarQuickCard(
    label: String,
    songs: List<Song>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Column(
        modifier = modifier
            .width(132.dp)
            .liquidGlassCard(shape = RoundedCornerShape(20.dp), isLight = isLight)
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            val covers = songs.take(4)
            when {
                covers.isNotEmpty() -> Column(Modifier.fillMaxSize()) {
                    Row(Modifier.weight(1f)) {
                        StarMosaicTile(covers.getOrNull(0), Modifier.weight(1f))
                        StarMosaicTile(covers.getOrNull(1), Modifier.weight(1f))
                    }
                    Row(Modifier.weight(1f)) {
                        StarMosaicTile(covers.getOrNull(2), Modifier.weight(1f))
                        StarMosaicTile(covers.getOrNull(3), Modifier.weight(1f))
                    }
                }
                else -> {
                    // Only an empty Offline Star gets the mesh placeholder.
                    MeshGradientBackground(
                        palette = MeshPalette(
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.secondary,
                                MaterialTheme.colorScheme.tertiary,
                                MaterialTheme.colorScheme.primaryContainer,
                            ),
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(36.dp)
                            .align(Alignment.Center),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${songs.size} ${stringResource(R.string.songs)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One quick-access destination: mosaic cover, name, count. */
@Composable
private fun QuickCard(
    label: String,
    count: Int,
    icon: ImageVector,
    songs: List<Song>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Column(
        modifier = modifier
            .width(132.dp)
            .liquidGlassCard(shape = RoundedCornerShape(20.dp), isLight = isLight)
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val covers = songs.take(4)
            when {
                covers.size >= 4 -> Column(Modifier.fillMaxSize()) {
                    Row(Modifier.weight(1f)) {
                        MosaicTile(covers[0], Modifier.weight(1f))
                        MosaicTile(covers[1], Modifier.weight(1f))
                    }
                    Row(Modifier.weight(1f)) {
                        MosaicTile(covers[2], Modifier.weight(1f))
                        MosaicTile(covers[3], Modifier.weight(1f))
                    }
                }
                covers.isNotEmpty() -> MosaicTile(covers.first(), Modifier.fillMaxSize())
                else -> Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = if (count == 0) {
                stringResource(R.string.offline_no_songs_yet)
            } else {
                "$count ${stringResource(R.string.songs)}"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** An album/playlist release card in the Albums segment. */
@Composable
private fun AlbumCard(
    group: LocalGroup,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Column(
        modifier = modifier
            .liquidGlassCard(shape = RoundedCornerShape(18.dp), isLight = isLight)
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val groupArt = group.thumbnailUrl.artworkAt(CARD_ART_PX)
            val hasConcreteArt = !groupArt.isNullOrBlank() &&
                !groupArt.startsWith("local_art://")
            // No concrete cover of its own: fetch the original album art
            // online by album title + artist (persisted in online-art/).
            val onlineArt = rememberOnlineAlbumArtworkUrl(
                title = group.title,
                artist = group.subtitle,
                needsOnlineArt = !hasConcreteArt && group.type == BrowseType.ALBUM,
            )
            val art = if (hasConcreteArt) groupArt else onlineArt ?: groupArt
            if (!art.isNullOrBlank() && isLocalArtUrl(art)) {
                // Saved sidecar / embedded extraction, not a Coil URL.
                // The localUri is the track whose art this is, not blindly
                // the group's first track.
                val artSong = group.songs.firstOrNull { it.thumbnailUrl == group.thumbnailUrl }
                    ?: group.songs.firstOrNull {
                        !it.thumbnailUrl.isNullOrBlank() &&
                            !it.thumbnailUrl!!.startsWith("local_art://")
                    }
                    ?: group.songs.firstOrNull()
                LocalArtworkImage(
                    url = art,
                    localUri = artSong?.localUri ?: artSong?.localPath,
                    title = group.title,
                    artist = group.subtitle,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (!art.isNullOrBlank()) {
                AsyncImage(
                    model = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = group.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = group.subtitle.ifBlank { "${group.songs.size} ${stringResource(R.string.songs)}" },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A local folder card: mosaic, name, count, path. */
@Composable
private fun FolderCard(
    folder: OfflineFolder,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Column(
        modifier = modifier
            .liquidGlassCard(shape = RoundedCornerShape(18.dp), isLight = isLight)
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.4f)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val covers = folder.coverSongs
            when {
                covers.size >= 4 -> Column(Modifier.fillMaxSize()) {
                    Row(Modifier.weight(1f)) {
                        MosaicTile(covers[0], Modifier.weight(1f))
                        MosaicTile(covers[1], Modifier.weight(1f))
                    }
                    Row(Modifier.weight(1f)) {
                        MosaicTile(covers[2], Modifier.weight(1f))
                        MosaicTile(covers[3], Modifier.weight(1f))
                    }
                }
                covers.isNotEmpty() -> MosaicTile(covers.first(), Modifier.fillMaxSize())
                else -> Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = folder.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = "${folder.songCount} ${stringResource(R.string.songs)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = folder.path,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MosaicTile(song: Song, modifier: Modifier = Modifier) {
    // Same resolver as track rows: sidecar -> embedded -> high-res remote.
    val art = rememberRemoteArtworkUrl(song)?.artworkAt(MOSAIC_ART_MAX_PX)
    Box(
        modifier = modifier
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (!art.isNullOrBlank() && isLocalArtUrl(art)) {
            LocalArtworkImage(
                url = art,
                maxSizePx = MOSAIC_ART_MAX_PX,
                localUri = song.localUri ?: song.localPath,
                title = song.title,
                artist = song.artist,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (!art.isNullOrBlank()) {
            AsyncImage(
                model = art,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.LibraryMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun OfflineTitle(title: String) {
    val style = MaterialTheme.typography.displayLarge
    Column(Modifier.padding(horizontal = PAGE_GUTTER).padding(top = 2.dp, bottom = 8.dp)) {
        // Wordmark only — no search pill beside it. Offline search lives
        // behind the bottom navigation's Search button, which opens the
        // search input directly.
        val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
        com.music.bitchord.ui.components.UmifyBrand(
            height = 36.dp,
            color = if (isLight) Color(0xFF121212) else Color.White,
            modifier = Modifier.padding(bottom = 14.dp),
        )
        Text(text = title, style = style, color = MaterialTheme.colorScheme.onBackground)
    }
}

/**
 * Striking, prominent Liquid Glass Status Bar / Pill Card across the top of Listen Now.
 */
@Composable
private fun OfflineChip(
    networkAvailable: Boolean,
    manualOffline: Boolean,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val surfaceHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val surfaceContainer = MaterialTheme.colorScheme.surfaceContainer
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val barShape = RoundedCornerShape(22.dp)

    // Pulse only while visible and motion is allowed; otherwise the
    // chip sits at a static mid alpha instead of recomposing per frame
    // (the alpha is read in composition for the background/border).
    val reduceAnimation by com.music.bitchord.data.settings.AppSettings.reduceAnimation
        .collectAsStateWithLifecycle()
    val foreground = com.music.bitchord.ui.rememberIsForeground()
    val infiniteTransition = rememberInfiniteTransition(label = "offlinePulse")
    val pulseAlpha = if (!reduceAnimation && foreground) {
        infiniteTransition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "pulseAlpha",
        ).value
    } else {
        0.8f
    }

    val backgroundGradient = remember(primary, surfaceHigh, surfaceContainer, isLight) {
        if (isLight) {
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.95f),
                    primary.copy(alpha = 0.12f),
                    Color.White.copy(alpha = 0.85f),
                ),
                start = Offset.Zero,
                end = Offset.Infinite,
            )
        } else {
            Brush.linearGradient(
                listOf(
                    surfaceHigh.copy(alpha = 0.82f),
                    primary.copy(alpha = 0.20f),
                    surfaceContainer.copy(alpha = 0.60f),
                ),
                start = Offset.Zero,
                end = Offset.Infinite,
            )
        }
    }

    val borderBrush = remember(primary, isLight) {
        if (isLight) {
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.70f),
                    primary.copy(alpha = 0.35f),
                    Color.Black.copy(alpha = 0.12f),
                ),
                start = Offset.Zero,
                end = Offset.Infinite,
            )
        } else {
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.45f),
                    primary.copy(alpha = 0.40f),
                    Color.White.copy(alpha = 0.12f),
                ),
                start = Offset.Zero,
                end = Offset.Infinite,
            )
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(barShape)
            .background(backgroundGradient)
            .drawWithContent {
                drawContent()
                if (!isLight) {
                    val sheenHeight = size.height * 0.40f
                    drawRect(
                        brush = Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                            startY = 0f,
                            endY = sheenHeight,
                        ),
                        size = Size(size.width, sheenHeight),
                    )
                }
            }
            .border(1.2.dp, borderBrush, barShape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Pulsing offline badge icon
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(primary.copy(alpha = 0.18f * pulseAlpha))
                .border(1.dp, primary.copy(alpha = 0.38f * pulseAlpha), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.CloudOff,
                contentDescription = null,
                tint = primary,
                modifier = Modifier.size(20.dp),
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.offline_mode_on),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (!networkAvailable && !manualOffline) {
                    stringResource(R.string.offline_mode_no_internet)
                } else {
                    stringResource(R.string.offline_on_device_storage)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Tactile glass toggle switch pill "Turn Off"
        if (manualOffline || networkAvailable) {
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .height(44.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                primary.copy(alpha = 0.45f),
                                primary.copy(alpha = 0.28f),
                            ),
                        ),
                    )
                    .border(
                        1.5.dp,
                        Brush.linearGradient(
                            listOf(
                                Color.White.copy(alpha = 0.70f),
                                primary.copy(alpha = 0.85f),
                                Color.White.copy(alpha = 0.30f),
                            ),
                        ),
                        CircleShape,
                    )
                    .clickable(onClick = onExit)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2ECC71)),
                    )
                    Text(
                        text = stringResource(R.string.offline_mode_turn_off),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}


/** Identity-keyed builder prep for [OfflineHomeScreen]; main thread only. */
private class OfflinePrepCache {
    var data: OfflineHome? = null
    var segment: OfflineSegment? = null
    var segmentSongs: List<Song> = emptyList()
    var segmentSongKeys: List<String> = emptyList()
    var albumRows: List<List<LocalGroup>> = emptyList()
    var folderRows: List<List<OfflineFolder>> = emptyList()
    var matcherSongs: List<Song>? = null
    var matcherCurrent: Song? = null
    var isCurrentSegmentSong: (Song) -> Boolean = { false }
}

/** One recovery banner: explanation plus the single action that fixes it. */
@Composable
private fun OfflineBanner(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = 12.dp)
            .liquidGlassCard(shape = RoundedCornerShape(20.dp), isLight = isLight)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(percent = 50))
                .background(MaterialTheme.colorScheme.primary)
                .clickable(onClick = onAction)
                .padding(horizontal = 18.dp, vertical = 9.dp),
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
