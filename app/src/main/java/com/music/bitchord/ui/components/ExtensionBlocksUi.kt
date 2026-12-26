package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.Song
import com.music.bitchord.extensions.ExtBlock
import com.music.bitchord.extensions.ExtBlockGroup
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.Hook
import com.music.bitchord.extensions.TrackInfo
import com.music.bitchord.playback.ExtensionPlaybackBridge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Draws extension blocks on the surfaces Patch B wired: Home
 * sections, track-menu entries, player buttons and track-info
 * cards. Every surface queries through [ExtensionManager.queryBlocks]
 * (parallel, budgeted, cached, fail-soft), so a slow or broken
 * extension renders as nothing here and never delays the surface
 * around it. No blur on these scrolling rows; dark surfaces only,
 * from the theme.
 */

@Composable
private fun rememberBlockGroups(
    hook: Hook,
    surface: String,
    inputJson: String,
): List<ExtBlockGroup> {
    val installed by ExtensionManager.installed.collectAsStateWithLifecycle()
    val refresh by ExtensionManager.blockRefresh.collectAsStateWithLifecycle()
    val generation = refresh[surface] ?: 0
    val installedKey = remember(installed) {
        installed.filter { it.enabled }.joinToString(",") { it.id }
    }
    var groups by remember(hook, surface, inputJson) {
        mutableStateOf<List<ExtBlockGroup>>(emptyList())
    }
    LaunchedEffect(hook, surface, inputJson, generation, installedKey) {
        groups = ExtensionManager.queryBlocks(hook, surface, inputJson)
    }
    return groups
}

private fun trackInput(track: TrackInfo): String = track.toJson()

private fun menuInput(track: TrackInfo): String {
    val fields = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
    fields["kind"] = JsonPrimitive("track")
    fields["uri"] = JsonPrimitive(track.uri)
    fields["title"] = JsonPrimitive(track.title)
    fields["track"] =
        com.music.bitchord.extensions.ExtensionPlaybackJson.trackObject(track)
    return JsonObject(fields).toString()
}

private fun blockIcon(name: String?): ImageVector = when (name?.lowercase()) {
    "block", "ban", "never", "skip" -> Icons.Rounded.Block
    "heart", "favorite", "like" -> Icons.Rounded.Favorite
    "star" -> Icons.Rounded.Star
    "info" -> Icons.Rounded.Info
    "refresh", "sync" -> Icons.Rounded.Refresh
    "check", "done" -> Icons.Rounded.Check
    "music", "track", "song" -> Icons.Rounded.MusicNote
    else -> Icons.Rounded.Extension
}

private fun onBlockTap(
    group: ExtBlockGroup,
    block: ExtBlock,
    surface: String,
    track: TrackInfo?,
    onPlayTrack: ((ExtBlock) -> Unit)?,
) {
    if (block.videoId != null && onPlayTrack != null) {
        onPlayTrack(block)
        return
    }
    val action = block.action ?: return
    ExtensionManager.tapBlock(group.extensionId, action, surface, track)
}

/** Home sections from `home.sections` extensions (Fresh Home). */
@Composable
fun HomeExtensionSections(
    onPlayTrack: (ExtBlock) -> Unit,
    modifier: Modifier = Modifier,
) {
    val groups = rememberBlockGroups(Hook.HOME, "home", "{}")
    if (groups.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        groups.forEach { group ->
            group.blocks.forEach { block ->
                HomeBlock(group, block, onPlayTrack)
            }
        }
    }
}

@Composable
private fun HomeBlock(
    group: ExtBlockGroup,
    block: ExtBlock,
    onPlayTrack: (ExtBlock) -> Unit,
) {
    if (block.type == "section" || block.children.isNotEmpty()) {
        if (block.title.isNotEmpty()) {
            Text(
                text = block.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            itemsIndexed(
                items = block.children,
                key = { index, child ->
                    "ext-home-${group.extensionId}-$index-" +
                        (child.uri ?: child.action ?: child.title)
                },
            ) { _, child ->
                HomeCard(group, child, onPlayTrack)
            }
        }
        Spacer(Modifier.height(8.dp))
    } else {
        BlockRow(group, block, "home", null, onPlayTrack)
    }
}

@Composable
private fun HomeCard(
    group: ExtBlockGroup,
    block: ExtBlock,
    onPlayTrack: (ExtBlock) -> Unit,
) {
    Column(
        modifier = Modifier
            .width(140.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = block.tappable) {
                onBlockTap(group, block, "home", null, onPlayTrack)
            }
            .padding(4.dp),
    ) {
        if (block.image != null) {
            AsyncImage(
                model = block.image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(132.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = blockIcon(block.icon),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(36.dp),
                )
            }
        }
        if (block.title.isNotEmpty()) {
            Text(
                text = block.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (block.subtitle.isNotEmpty()) {
            Text(
                text = block.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Menu entries (`menu.items`) and song-detail cards
 * (`trackinfo.provide`) for one track, drawn at the foot of the
 * track sheet. UMtify has no separate details sheet; this is where
 * a track's details live.
 */
@Composable
fun TrackExtensionBlocks(
    song: Song,
    modifier: Modifier = Modifier,
) {
    val track = remember(song.videoId, song.title, song.artist) {
        ExtensionPlaybackBridge.trackInfo(song)
    }
    val menuGroups = rememberBlockGroups(Hook.MENU, "menu", menuInput(track))
    val infoGroups =
        rememberBlockGroups(Hook.TRACK_INFO, "trackinfo", trackInput(track))
    if (menuGroups.isEmpty() && infoGroups.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        menuGroups.forEach { group ->
            group.blocks.forEach { block ->
                BlockTree(group, block, "menu", track)
            }
        }
        infoGroups.forEach { group ->
            group.blocks.forEach { block ->
                BlockTree(group, block, "trackinfo", track)
            }
        }
    }
}

@Composable
private fun BlockTree(
    group: ExtBlockGroup,
    block: ExtBlock,
    surface: String,
    track: TrackInfo?,
) {
    if (block.type == "section" || block.children.isNotEmpty()) {
        if (block.title.isNotEmpty()) {
            Text(
                text = block.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = 20.dp,
                    vertical = 8.dp,
                ),
            )
        }
        block.children.forEach { child ->
            BlockTree(group, child, surface, track)
        }
    } else {
        BlockRow(group, block, surface, track, null)
    }
}

@Composable
private fun BlockRow(
    group: ExtBlockGroup,
    block: ExtBlock,
    surface: String,
    track: TrackInfo?,
    onPlayTrack: ((ExtBlock) -> Unit)?,
) {
    val headline = block.title.ifEmpty { block.text }
    if (headline.isEmpty()) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = block.tappable) {
                onBlockTap(group, block, surface, track, onPlayTrack)
            }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        if (block.image != null) {
            AsyncImage(
                model = block.image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
            Spacer(Modifier.width(12.dp))
        } else if (block.type == "button" || block.action != null) {
            Icon(
                imageVector = blockIcon(block.icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(14.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = headline,
                style = if (block.type == "text") {
                    MaterialTheme.typography.bodySmall
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                color = if (block.type == "text") {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            val detail = block.subtitle.ifEmpty {
                if (block.title.isNotEmpty()) block.text else ""
            }
            if (detail.isNotEmpty()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Player buttons (`player.buttons`) for the playing track. */
@Composable
fun PlayerExtensionButtons(
    song: Song,
    modifier: Modifier = Modifier,
) {
    val track = remember(song.videoId, song.title, song.artist) {
        ExtensionPlaybackBridge.trackInfo(song)
    }
    val groups = rememberBlockGroups(Hook.PLAYER, "player", trackInput(track))
    val buttons = groups.flatMap { group ->
        group.blocks.flatMap { block ->
            if (block.children.isNotEmpty()) {
                block.children.map { group to it }
            } else {
                listOf(group to block)
            }
        }
    }.take(MAX_PLAYER_BUTTONS)
    if (buttons.isEmpty()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(
            8.dp,
            Alignment.CenterHorizontally,
        ),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    ) {
        buttons.forEach { (group, block) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant
                            .copy(alpha = 0.55f),
                    )
                    .clickable(enabled = block.tappable) {
                        onBlockTap(group, block, "player", track, null)
                    }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Icon(
                    imageVector = blockIcon(block.icon),
                    contentDescription = block.title.ifEmpty { group.extensionName },
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
                val label = block.title.ifEmpty { block.text }
                if (label.isNotEmpty()) {
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private const val MAX_PLAYER_BUTTONS = 4
