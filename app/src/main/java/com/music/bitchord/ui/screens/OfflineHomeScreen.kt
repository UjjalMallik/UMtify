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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.music.bitchord.ui.components.MessageState
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.SongRow
import com.music.bitchord.ui.components.liquidGlassCard
import com.music.bitchord.ui.player.MeshGradientBackground
import com.music.bitchord.ui.player.MeshPalette

/** ic_umtify_wordmark's viewport, 800 x 275 — the same wordmark the online feed leads with. */
private const val WORDMARK_ASPECT = 800f / 275f

/** The hub's four ways into the device, one segmented control, no repeats. */
private enum class OfflineSegment { ALL_SONGS, ALBUMS, DOWNLOADS, LOCAL_FOLDERS }

/**
 * Home when there is nothing to stream: one offline hub.
 *
 * A single quick-access row (Liked collage, Downloads, Local, Cached — each
 * once), then a segmented [All Songs | Albums | Downloads | Local Folders]
 * browser with in-place search over everything on the device. It never asks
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
    onOpenGroup: (LocalGroup) -> Unit,
    onPlay: (songs: List<Song>, index: Int, source: String) -> Unit,
    /** The shuffle glyph: the queue is built shuffled, so only the track that leads it is picked here. */
    onShuffleAll: (songs: List<Song>, source: String) -> Unit,
    currentSong: Song?,
    isPlaying: Boolean,
    onSearchClick: (() -> Unit)? = null,
    /** Row ⋮ / long-press menu. Null hides the affordance until wired. */
    onSongMenu: ((Song) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val downloadsLabel = stringResource(R.string.downloads)
    val localLabel = stringResource(R.string.local_music)
    val cachedLabel = stringResource(R.string.cached_songs)
    val likedLabel = stringResource(R.string.offline_liked_music)
    val allSongsLabel = stringResource(R.string.offline_all_songs)
    val albumsLabel = stringResource(R.string.albums)
    val foldersLabel = stringResource(R.string.offline_local_folders)
    val nothingLabel = stringResource(R.string.offline_nothing_yet)

    var segmentName by rememberSaveable { mutableStateOf(OfflineSegment.ALL_SONGS.name) }
    val segment = OfflineSegment.entries.firstOrNull { it.name == segmentName }
        ?: OfflineSegment.ALL_SONGS
    var query by rememberSaveable { mutableStateOf("") }

    val offlineHomeBg = MaterialTheme.colorScheme.surfaceColorAtElevation(1.dp)
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .background(offlineHomeBg),
        contentPadding = contentPadding,
    ) {
        item(key = "offline-title", contentType = "header") { OfflineTitle(title, onSearchClick) }
        item(key = "offline-network-chip") {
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

        if (snapshot.allSongs.isEmpty()) {
            item(key = "offline-empty") { MessageState(nothingLabel) }
            return@LazyColumn
        }

        // One quick-access row, each destination exactly once.
        item(key = "offline-quick-access", contentType = "quick_access") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(bottom = 16.dp),
            ) {
                item(key = "quick-liked") {
                    LikedQuickCard(
                        label = likedLabel,
                        songs = snapshot.likedOffline,
                        onClick = {
                            if (snapshot.likedOffline.isNotEmpty()) {
                                onPlay(snapshot.likedOffline, 0, likedLabel)
                            }
                        },
                    )
                }
                item(key = "quick-downloads") {
                    QuickCard(
                        label = downloadsLabel,
                        count = snapshot.downloads.size,
                        icon = Icons.Rounded.Download,
                        songs = snapshot.downloads,
                        onClick = { segmentName = OfflineSegment.DOWNLOADS.name },
                    )
                }
                item(key = "quick-local") {
                    QuickCard(
                        label = localLabel,
                        count = snapshot.local.size,
                        icon = Icons.Rounded.Folder,
                        songs = snapshot.local,
                        onClick = { segmentName = OfflineSegment.LOCAL_FOLDERS.name },
                    )
                }
                item(key = "quick-cached") {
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

        item(key = "offline-search", contentType = "search") {
            OfflineSearchField(
                query = query,
                onQueryChange = { query = it },
                modifier = Modifier
                    .padding(horizontal = PAGE_GUTTER)
                    .padding(bottom = 12.dp),
            )
        }

        item(key = "offline-segments", contentType = "segments") {
            OfflineSegmentedControl(
                segment = segment,
                labels = mapOf(
                    OfflineSegment.ALL_SONGS to allSongsLabel,
                    OfflineSegment.ALBUMS to albumsLabel,
                    OfflineSegment.DOWNLOADS to downloadsLabel,
                    OfflineSegment.LOCAL_FOLDERS to foldersLabel,
                ),
                onSelect = { segmentName = it.name },
                modifier = Modifier
                    .padding(horizontal = PAGE_GUTTER)
                    .padding(bottom = 12.dp),
            )
        }

        val segmentSongs = when (segment) {
            OfflineSegment.ALL_SONGS -> snapshot.allSongs
            OfflineSegment.DOWNLOADS -> snapshot.downloads
            else -> emptyList()
        }
        val filteredSongs = OfflineHomeDerivation.filterSongs(segmentSongs, query)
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
                    MessageState(stringResource(R.string.search_offline_no_results, query.trim()))
                }
            } else {
                val isCurrent = playingRowMatcher(filteredSongs, currentSong)
                itemsIndexed(
                    items = filteredSongs,
                    key = { index, song ->
                        "song-${OfflineHomeDerivation.identityKey(song)}-$index"
                    },
                    contentType = { _, _ -> "offline_song_row" },
                ) { index, song ->
                    SongRow(
                        song = song,
                        onClick = { onPlay(filteredSongs, index, sourceLabel) },
                        onLongPress = onSongMenu?.let { menu -> { menu(song) } },
                        onMore = onSongMenu?.let { menu -> { menu(song) } },
                        isCurrent = isCurrent(song),
                        isPlaying = isCurrent(song) && isPlaying,
                    )
                }
            }
        }

        if (segment == OfflineSegment.ALBUMS) {
            val term = query.trim()
            val albums = if (term.isEmpty()) {
                snapshot.albums
            } else {
                snapshot.albums.filter {
                    it.title.contains(term, ignoreCase = true) ||
                        it.subtitle.contains(term, ignoreCase = true)
                }
            }
            if (albums.isEmpty()) {
                item(key = "offline-albums-empty") {
                    MessageState(
                        if (term.isEmpty()) nothingLabel
                        else stringResource(R.string.search_offline_no_results, term),
                    )
                }
            } else {
                items(
                    items = albums.chunked(2),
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
            val term = query.trim()
            val folders = if (term.isEmpty()) {
                snapshot.folders
            } else {
                snapshot.folders.filter {
                    it.name.contains(term, ignoreCase = true) ||
                        it.path.contains(term, ignoreCase = true)
                }
            }
            if (folders.isEmpty()) {
                item(key = "offline-folders-empty") {
                    MessageState(
                        if (term.isEmpty()) nothingLabel
                        else stringResource(R.string.search_offline_no_results, term),
                    )
                }
            } else {
                items(
                    items = folders.chunked(2),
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

/** In-place search over the hub, glass pill like the header's. */
@Composable
private fun OfflineSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .liquidGlassCard(shape = RoundedCornerShape(percent = 50), isLight = isLight)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.offline_search_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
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

/** Liked Music as a dynamic 2x2 collage of the liked songs on this device. */
@Composable
private fun LikedQuickCard(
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
                else -> {
                    // Only an empty Liked gets the mesh placeholder.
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
                        imageVector = Icons.Rounded.Favorite,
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
                    imageVector = Icons.Rounded.Favorite,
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
            val art = group.thumbnailUrl.artworkAt(CARD_ART_PX)
            if (!art.isNullOrBlank()) {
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
    val art = song.thumbnailUrl ?: song.artworkAt(CARD_ART_PX)
    Box(
        modifier = modifier
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (!art.isNullOrBlank()) {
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
private fun OfflineTitle(title: String, onSearchClick: (() -> Unit)? = null) {
    val style = MaterialTheme.typography.displayLarge
    val pillShape = RoundedCornerShape(percent = 50)
    Column(Modifier.padding(horizontal = PAGE_GUTTER).padding(top = 2.dp, bottom = 8.dp)) {
        Row(
            modifier = Modifier
                .padding(bottom = 14.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
            Image(
                painter = painterResource(R.drawable.ic_umtify_wordmark),
                contentDescription = null,
                colorFilter = ColorFilter.tint(if (isLight) Color(0xFF121212) else Color.White),
                contentScale = ContentScale.FillHeight,
                modifier = Modifier
                    .height(36.dp)
                    .aspectRatio(WORDMARK_ASPECT),
            )
            if (onSearchClick != null) {
                Spacer(Modifier.width(12.dp))
                val searchBorder = remember(isLight) {
                    if (isLight) {
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.18f),
                                Color.Black.copy(alpha = 0.10f),
                            ),
                        )
                    } else {
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.45f),
                                Color.White.copy(alpha = 0.12f),
                            ),
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .liquidGlassCard(shape = pillShape, isLight = isLight)
                        .clickable(onClick = onSearchClick)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = if (isLight) Color(0xFF1E1E1E) else Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.offline_search_hint),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = if (isLight) Color(0xFF1E1E1E) else Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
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

    val infiniteTransition = rememberInfiniteTransition(label = "offlinePulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseAlpha",
    )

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

