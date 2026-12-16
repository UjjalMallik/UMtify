package com.music.bitchord.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.DefaultCoverTile
import com.music.bitchord.ui.components.LocalArtworkImage
import com.music.bitchord.ui.components.isLocalArtUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalMusicManagerDialog(
    onDismiss: () -> Unit,
    onAddFolder: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isBn = remember { Locale.getDefault().language == "bn" }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val scanAllAudioFolders by AppSettings.scanAllAudioFolders.collectAsStateWithLifecycle()
    val customFolders by AppSettings.localMusicCustomFolders.collectAsStateWithLifecycle()
    val localFolders by AppSettings.localMusicFolders.collectAsStateWithLifecycle()
    val singleFolderUri by AppSettings.localMusicFolderUri.collectAsStateWithLifecycle()
    val excludedSongs by AppSettings.localMusicExcludedSongs.collectAsStateWithLifecycle()
    val excludedFolders by AppSettings.localMusicExcludedFolders.collectAsStateWithLifecycle()

    val detectedFolders by LocalMediaRepository.detectedAudioFolders.collectAsStateWithLifecycle()
    val activeFolders by LocalMediaRepository.activeAudioFoldersFlow.collectAsStateWithLifecycle()
    val allLocalSongs by LocalMediaRepository.allLocalSongsFlow.collectAsStateWithLifecycle()
    val discoveredSongs by LocalMediaRepository.discoveredLocalSongsFlow.collectAsStateWithLifecycle()
    val isScanning by LocalMediaRepository.isScanningFlow.collectAsStateWithLifecycle()

    val infiniteTransition = rememberInfiniteTransition(label = "scanning_rotation")
    val rotationAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "scanning_angle",
    )

    var folderSongSearchQuery by remember { mutableStateOf("") }
    var drilledFolder by remember { mutableStateOf<LocalMediaRepository.DeviceFolder?>(null) }

    val storagePermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            scope.launch(Dispatchers.IO) {
                LocalMediaRepository.refreshLocalMusic(context)
            }
        }
    }

    // Fallback picker when the host did not supply one: same SAF flow —
    // persist the grant (read+write, read-only retry), never add an
    // unpersisted folder, scan immediately.
    val folderPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { folder ->
        if (folder == null) return@rememberLauncherForActivityResult
        val persisted = try {
            context.contentResolver.takePersistableUriPermission(
                folder,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            true
        } catch (_: SecurityException) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    folder,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                true
            } catch (_: SecurityException) {
                false
            }
        }
        if (!persisted) {
            Toast.makeText(
                context,
                if (isBn) "এই ফোল্ডারের অনুমতি রাখা যায়নি। আবার বেছে নিন।"
                else "Couldn't keep access to that folder. Please pick it again.",
                Toast.LENGTH_LONG,
            ).show()
            return@rememberLauncherForActivityResult
        }
        AppSettings.addLocalMusicCustomFolder(folder.toString())
        scope.launch(Dispatchers.IO) {
            LocalMediaRepository.refreshLocalMusic(context)
        }
    }
    val addFolder: () -> Unit = {
        val hostAddFolder = onAddFolder
        if (hostAddFolder != null) hostAddFolder() else folderPickerLauncher.launch(null)
    }

    // One toggle path for the row and the switch, so they can never
    // disagree about side effects. Enabling clears removed/excluded
    // folders inside AppSettings.setScanAllAudioFolders.
    fun setScanAll(enabled: Boolean) {
        AppSettings.setScanAllAudioFolders(enabled)
        if (enabled && !LocalMediaRepository.hasStoragePermission(context)) {
            storagePermissionLauncher.launch(storagePermission)
        }
        scope.launch(Dispatchers.IO) {
            LocalMediaRepository.refreshLocalMusic(context)
        }
    }

    LaunchedEffect(Unit) {
        if (scanAllAudioFolders && !LocalMediaRepository.hasStoragePermission(context)) {
            storagePermissionLauncher.launch(storagePermission)
        }
        LocalMediaRepository.refreshLocalMusic(context)
    }

    // Display folders: identity-deduped, scan-mode gated (OFF shows
    // custom folders only, never a stale device-wide list).
    val displayFolders = remember(activeFolders, customFolders, localFolders, singleFolderUri, detectedFolders, scanAllAudioFolders, allLocalSongs, excludedFolders) {
        val folders = if (activeFolders.isNotEmpty()) {
            activeFolders
        } else {
            LocalMediaRepository.getVisibleFolders(context)
        }
        LocalMediaRepository.dedupeDeviceFolders(
            if (scanAllAudioFolders) folders else folders.filter { it.isCustom },
        )
    }
    val duplicateFolderNames = remember(displayFolders) {
        displayFolders.groupingBy { it.name.lowercase(Locale.ROOT) }
            .eachCount()
            .filterValues { it > 1 }
            .keys
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF141923),
        tonalElevation = 16.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.35f))
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .padding(horizontal = 20.dp),
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = if (isBn) "লোকাল মিউজিক ম্যানেজার" else "Local Music Manager",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = if (isBn) "পছন্দের ফোল্ডার ও গান নির্বাচন করুন" else "Select folders & filter individual tracks",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.65f),
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                LocalMediaRepository.forceRescanLocalMusic(context)
                            }
                        },
                        enabled = !isScanning,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f)),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Rescan Local Music",
                            tint = if (isScanning) MaterialTheme.colorScheme.primary else Color.White,
                            modifier = Modifier
                                .size(20.dp)
                                .graphicsLayer { rotationZ = if (isScanning) rotationAngle else 0f },
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f)),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Add folder lives in the header, the empty state and the
            // footer, in both scan modes — it is the primary action of
            // this manager, not a hidden host callback.
            AddFolderButton(
                isBn = isBn,
                onClick = addFolder,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(10.dp))

            val currentDrill = drilledFolder
            if (currentDrill != null) {
                // Folder Drill-Down View (Songs checklist). Lists every
                // discovered track in the folder — excluded ones included,
                // shown unchecked so they can be re-included. (Listing
                // from the included-only flow made excluded tracks vanish
                // from the one place that could bring them back.)
                var scannedFolderSongs by remember(currentDrill) {
                    mutableStateOf<List<Song>>(emptyList())
                }
                LaunchedEffect(currentDrill) {
                    val loaded = withContext(Dispatchers.IO) {
                        LocalMediaRepository.getFolderSongsRaw(context, currentDrill.path)
                    }
                    scannedFolderSongs = loaded
                }
                val localFolderSongs = remember(discoveredSongs, scannedFolderSongs, currentDrill) {
                    val inFolder = discoveredSongs.filter { song ->
                        LocalMediaRepository.folderEntryMatches(currentDrill.path, song.folderUri) ||
                            LocalMediaRepository.isInSelectedFolder(song.localPath, currentDrill.path) ||
                            LocalMediaRepository.isInSelectedFolder(song.localUri, currentDrill.path)
                    }
                    (inFolder + scannedFolderSongs)
                        .distinctBy { it.localUri ?: it.localPath ?: it.videoId }
                        .sortedBy { it.title.lowercase(Locale.ROOT) }
                }
                val includedFolderCount = remember(localFolderSongs, excludedSongs) {
                    localFolderSongs.count { song ->
                        setOfNotNull(song.localPath, song.localUri, song.videoId)
                            .none { it in excludedSongs }
                    }
                }

                val filteredFolderSongs = remember(localFolderSongs, folderSongSearchQuery) {
                    if (folderSongSearchQuery.isBlank()) localFolderSongs else {
                        localFolderSongs.filter {
                            it.title.contains(folderSongSearchQuery, ignoreCase = true) ||
                            it.artist.contains(folderSongSearchQuery, ignoreCase = true)
                        }
                    }
                }

                // Drill-Down Top Navigation
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    IconButton(
                        onClick = {
                            drilledFolder = null
                            folderSongSearchQuery = ""
                        },
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f)),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back to Folders",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = currentDrill.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (includedFolderCount == localFolderSongs.size) {
                                "${localFolderSongs.size} ${if (isBn) "টি গান" else "tracks"}"
                            } else {
                                "$includedFolderCount/${localFolderSongs.size} " +
                                    (if (isBn) "টি গান চালু" else "tracks included")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.55f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Folder Song Search
                OutlinedTextField(
                    value = folderSongSearchQuery,
                    onValueChange = { folderSongSearchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp)),
                    placeholder = {
                        Text(
                            if (isBn) "এই ফোল্ডারের গান খুঁজুন..." else "Search tracks in this folder...",
                            color = Color.White.copy(alpha = 0.45f),
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.6f),
                        )
                    },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Color.White.copy(alpha = 0.06f),
                        unfocusedContainerColor = Color.White.copy(alpha = 0.04f),
                        focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                        unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                )

                Spacer(Modifier.height(8.dp))

                // Actions: Select All / Deselect All in this folder
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${filteredFolderSongs.size} ${if (isBn) "টি গান" else "tracks"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.60f),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = {
                                val keys = filteredFolderSongs.flatMap { listOfNotNull(it.localPath, it.localUri, it.videoId) }
                                AppSettings.includeLocalSongs(keys)
                                scope.launch(Dispatchers.IO) {
                                    LocalMediaRepository.refreshLocalMusic(context)
                                }
                            },
                        ) {
                            Text(
                                if (isBn) "সব চালু" else "Select All",
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 12.sp,
                            )
                        }
                        TextButton(
                            onClick = {
                                val keys = filteredFolderSongs.flatMap { listOfNotNull(it.localPath, it.localUri, it.videoId) }
                                AppSettings.excludeLocalSongs(keys)
                                scope.launch(Dispatchers.IO) {
                                    LocalMediaRepository.refreshLocalMusic(context)
                                }
                            },
                        ) {
                            Text(
                                if (isBn) "সব বাদ" else "Deselect All",
                                color = Color.White.copy(alpha = 0.60f),
                                fontSize = 12.sp,
                            )
                        }
                    }
                }

                // List of songs in the drilled folder
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(filteredFolderSongs, key = { it.localPath ?: it.localUri ?: it.videoId }) { song ->
                        val songKeys = setOfNotNull(song.localPath, song.localUri, song.videoId)
                        // Included = not excluded. Individually selected
                        // songs are extra inclusions, not a whitelist that
                        // unchecks every folder track.
                        val isIncluded = songKeys.none { it in excludedSongs }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White.copy(alpha = if (isIncluded) 0.07f else 0.02f))
                                .border(0.6.dp, Color.White.copy(alpha = if (isIncluded) 0.20f else 0.06f), RoundedCornerShape(14.dp))
                                .clickable {
                                    if (isIncluded) {
                                        AppSettings.excludeLocalSongs(songKeys)
                                        LocalMediaRepository.removeSong(context, song)
                                    } else {
                                        AppSettings.includeLocalSongs(songKeys)
                                    }
                                    scope.launch(Dispatchers.IO) {
                                        LocalMediaRepository.refreshLocalMusic(context)
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color.White.copy(alpha = 0.08f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        val songArt = song.thumbnailUrl
                                        val localUri = song.localUri ?: song.localPath
                                        val isLocal = isLocalArtUrl(songArt) || !localUri.isNullOrBlank()
                                        if (isLocal) {
                                            LocalArtworkImage(
                                                url = songArt ?: localUri.orEmpty(),
                                                localUri = localUri,
                                                title = song.title,
                                                artist = song.artist,
                                                contentDescription = null,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop,
                                                maxSizePx = 96,
                                                fallback = {
                                                    DefaultCoverTile(
                                                        modifier = Modifier.fillMaxSize(),
                                                        title = song.title,
                                                    )
                                                },
                                            )
                                        } else if (!songArt.isNullOrBlank()) {
                                            AsyncImage(
                                                model = songArt,
                                                contentDescription = null,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            DefaultCoverTile(
                                                modifier = Modifier.fillMaxSize(),
                                                title = song.title,
                                            )
                                        }
                                    }
                                    Column {
                                        Text(
                                            text = song.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isIncluded) Color.White else Color.White.copy(alpha = 0.45f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${song.artist}${if (!song.durationText.isNullOrBlank()) " · ${song.durationText}" else ""}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White.copy(alpha = 0.45f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Checkbox(
                                    checked = isIncluded,
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            AppSettings.includeLocalSongs(songKeys)
                                        } else {
                                            AppSettings.excludeLocalSongs(songKeys)
                                            LocalMediaRepository.removeSong(context, song)
                                        }
                                        scope.launch(Dispatchers.IO) {
                                            LocalMediaRepository.refreshLocalMusic(context)
                                        }
                                    },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = MaterialTheme.colorScheme.primary,
                                        checkmarkColor = Color.White,
                                    ),
                                )
                            }
                        }
                    }
                }
            } else {
                // "All audio folders" Master Switch
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .border(0.8.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                        .clickable { setScanAll(!scanAllAudioFolders) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Column {
                                Text(
                                    text = stringResource(R.string.all_audio_folders),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                                Text(
                                    text = when {
                                        isScanning ->
                                            if (isBn) "স্ক্যান চলছে…" else "Scanning…"
                                        scanAllAudioFolders ->
                                            if (isBn) "সকল ডিভাইস ফোল্ডার স্ক্যান করবে"
                                            else "Scan and include all device audio folders"
                                        else ->
                                            if (isBn) "শুধু যুক্ত করা ফোল্ডার স্ক্যান হবে"
                                            else "Only folders you add are scanned"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.60f),
                                )
                            }
                        }
                        Switch(
                            checked = scanAllAudioFolders,
                            onCheckedChange = { checked -> setScanAll(checked) },
                            colors = SwitchDefaults.colors(
                                checkedTrackColor = MaterialTheme.colorScheme.primary,
                                checkedBorderColor = MaterialTheme.colorScheme.primary,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = if (scanAllAudioFolders) {
                        if (isBn) "সকল অডিও ফোল্ডারসমূহ" else "Audio Folders"
                    } else {
                        if (isBn) "যুক্ত করা ফোল্ডারসমূহ" else "Selected Storage Folders"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.50f),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )

                // List of folders. While a scan is running an empty list
                // is a loading state, not an empty state — no flash of
                // "no folders" between adding a folder and its tracks
                // landing.
                if (displayFolders.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier.padding(horizontal = 24.dp),
                        ) {
                            if (isScanning) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .graphicsLayer { rotationZ = rotationAngle },
                                )
                                Text(
                                    text = if (isBn) "ফোল্ডার স্ক্যান চলছে…"
                                    else "Scanning folders…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.65f),
                                    textAlign = TextAlign.Center,
                                )
                            } else {
                                Text(
                                    text = when {
                                        scanAllAudioFolders ->
                                            if (isBn) "কোনো অডিও ফোল্ডার পাওয়া যায়নি। একটি ফোল্ডার যুক্ত করুন।"
                                            else "No audio folders found. Add a folder to get started."
                                        else ->
                                            if (isBn) "এখনো কোনো ফোল্ডার যুক্ত করা হয়নি। আপনার গানের ফোল্ডার যুক্ত করুন।"
                                            else "No folders added yet. Add the folder your music lives in."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.5f),
                                    textAlign = TextAlign.Center,
                                )
                                AddFolderButton(isBn = isBn, onClick = addFolder)
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    ) {
                        items(displayFolders, key = { it.path }) { folder ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { drilledFolder = folder },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Folder,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(24.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = folder.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color.White,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val grantLost = folder.isCustom &&
                                                folder.path.startsWith("content://") &&
                                                !LocalMediaRepository.hasPersistedReadGrant(
                                                    context, folder.path,
                                                )
                                            Text(
                                                text = when {
                                                    grantLost ->
                                                        if (isBn) "অনুমতি হারিয়ে গেছে · ফিরে পেতে 'ফোল্ডার যুক্ত করুন' দিয়ে আবার বেছে নিন"
                                                        else "Access lost · re-pick via Add folder to restore"
                                                    folder.name.lowercase(Locale.ROOT) in duplicateFolderNames ->
                                                        "${folder.songCount} ${if (isBn) "টি গান" else "tracks"} · " +
                                                            LocalMediaRepository.folderIdentityKey(folder.path)
                                                    else ->
                                                        "${folder.songCount} ${if (isBn) "টি গান" else "tracks"} · ${if (isBn) "গান দেখতে স্পর্শ করুন" else "tap to view tracks"}"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (grantLost) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    Color.White.copy(alpha = 0.55f)
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight,
                                            contentDescription = "View tracks",
                                            tint = Color.White.copy(alpha = 0.40f),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    IconButton(
                                        onClick = {
                                            if (folder.isCustom &&
                                                folder.path.startsWith("content://")
                                            ) {
                                                // Release both halves of the
                                                // persisted grant.
                                                runCatching {
                                                    context.contentResolver.releasePersistableUriPermission(
                                                        Uri.parse(folder.path),
                                                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                                                    )
                                                }
                                                runCatching {
                                                    context.contentResolver.releasePersistableUriPermission(
                                                        Uri.parse(folder.path),
                                                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                                    )
                                                }
                                            }
                                            if (folder.isCustom) {
                                                AppSettings.removeLocalMusicCustomFolder(folder.path)
                                            }
                                            AppSettings.removeLocalMusicFolder(folder.path)
                                            // Identity only — never the display
                                            // name, which would hide same-named
                                            // folders elsewhere. Re-adding this
                                            // folder clears both records.
                                            AppSettings.addRemovedAudioFolder(folder.path)
                                            AppSettings.addLocalMusicExcludedFolder(folder.path)
                                            scope.launch(Dispatchers.IO) {
                                                LocalMediaRepository.refreshLocalMusic(context)
                                            }
                                        },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteOutline,
                                            contentDescription = if (isBn) "মুছে ফেলুন" else "Remove",
                                            tint = Color.White.copy(alpha = 0.6f),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Footer: Add folder beside Done (Done alone in drill-down).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (drilledFolder == null) {
                    AddFolderButton(
                        isBn = isBn,
                        onClick = addFolder,
                        modifier = Modifier.weight(1f),
                    )
                }
                Button(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            LocalMediaRepository.refreshLocalMusic(context)
                        }
                        onDismiss()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                    ),
                ) {
                    Text(
                        text = stringResource(R.string.done),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black,
                    )
                }
            }
        }
    }
}

/** The manager's primary action, shared by header, empty state and footer. */
@Composable
private fun AddFolderButton(
    isBn: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White.copy(alpha = 0.10f),
            contentColor = Color.White,
        ),
        border = androidx.compose.foundation.BorderStroke(
            0.8.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
        ),
    ) {
        Icon(
            imageVector = Icons.Rounded.Add,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Rounded.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (isBn) "ফোল্ডার যুক্ত করুন" else "Add folder",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
    }
}
