package com.music.bitchord.ui.addons

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics

/**
 * Add-ons settings screen displaying the Mornye extension Play Order and
 * links to install add-ons from a URL or open the Mornye extensions manager.
 */
@Composable
fun AddOnsScreen(
    state: AddOnsUiState,
    onToggleExtension: (id: String, enabled: Boolean) -> Unit,
    onMoveExtension: (fromIndex: Int, toIndex: Int) -> Unit,
    onAddFromLink: (url: String) -> Unit,
    onClearLinkError: () -> Unit,
    onOpenMornyeExtensions: () -> Unit,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 24.dp,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    var showAddLinkDialog by remember { mutableStateOf(false) }

    val rowHeights = remember { mutableStateMapOf<Int, Int>() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragDeltaY by remember { mutableFloatStateOf(0f) }
    var currentDragIndex by remember { mutableIntStateOf(-1) }
    val latestExtensions by rememberUpdatedState(state.extensions)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = topPadding + 12.dp,
            bottom = bottomPadding + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        state.statusBanner?.let { banner ->
            item("status-banner") {
                MornyeGlassCard {
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.bodySmall,
                        color = ReadyGreen,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }

        item("play-order-section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MornyeSectionHeader(
                    title = "Play order",
                    subtitle = "UMtify asks these for a song from top to bottom. Drag or reorder to change the order.",
                )

                MornyeGlassCard {
                    if (state.extensions.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    haptics.play(Haptic.Tap)
                                    onOpenMornyeExtensions()
                                }
                                .padding(horizontal = 18.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "No Mornye extensions installed yet",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                            )
                            Text(
                                text = "Tap Mornye extensions below to install providers or load a .sflx archive.",
                                style = MaterialTheme.typography.bodySmall,
                                color = GlassMutedText,
                            )
                        }
                    } else {
                        state.extensions.forEachIndexed { index, item ->
                            val isDragging = draggingId == item.id
                            val rowShape = RoundedCornerShape(14.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .zIndex(if (isDragging) 1f else 0f)
                                    .graphicsLayer {
                                        translationY = if (isDragging) dragDeltaY else 0f
                                        scaleX = if (isDragging) 1.02f else 1f
                                        scaleY = if (isDragging) 1.02f else 1f
                                    }
                                    .clip(rowShape)
                                    .background(if (isDragging) Color(0x26FFFFFF) else Color.Transparent)
                                    .onGloballyPositioned { coords ->
                                        rowHeights[index] = coords.size.height.coerceAtLeast(1)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                // Drag handle (`=`)
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .pointerInput(item.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    val idx = latestExtensions.indexOfFirst { it.id == item.id }
                                                    if (idx < 0) return@detectDragGestures
                                                    draggingId = item.id
                                                    currentDragIndex = idx
                                                    dragDeltaY = 0f
                                                    haptics.play(Haptic.Tick)
                                                },
                                                onDrag = { change, dragAmount ->
                                                    if (draggingId != item.id) return@detectDragGestures
                                                    change.consume()
                                                    dragDeltaY += dragAmount.y
                                                    val idx = currentDragIndex
                                                    val h = (rowHeights[idx] ?: 160).toFloat()
                                                    if (dragDeltaY > h * 0.55f && idx < latestExtensions.lastIndex) {
                                                        onMoveExtension(idx, idx + 1)
                                                        currentDragIndex = idx + 1
                                                        dragDeltaY -= h
                                                        haptics.play(Haptic.Tick)
                                                    } else if (dragDeltaY < -h * 0.55f && idx > 0) {
                                                        onMoveExtension(idx, idx - 1)
                                                        currentDragIndex = idx - 1
                                                        dragDeltaY += h
                                                        haptics.play(Haptic.Tick)
                                                    }
                                                },
                                                onDragEnd = {
                                                    draggingId = null
                                                    currentDragIndex = -1
                                                    dragDeltaY = 0f
                                                },
                                                onDragCancel = {
                                                    draggingId = null
                                                    currentDragIndex = -1
                                                    dragDeltaY = 0f
                                                },
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DragHandle,
                                        contentDescription = "Reorder",
                                        tint = GlassMutedText,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }

                                MornyeExtensionIcon(
                                    name = item.name,
                                    iconUrl = item.iconUrl,
                                    accentHex = item.accentHex,
                                    size = 40.dp,
                                )

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = item.name,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (item.enabled) Color.White else GlassMutedText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        MornyeStatusBadge(
                                            status = item.status,
                                            label = item.statusLabel,
                                        )
                                    }
                                    Text(
                                        text = "Priority ${index + 1} · v${item.version}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GlassMutedText,
                                        maxLines = 1,
                                    )
                                }

                                // Accessible up/down reorder buttons alongside drag handle
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy((-6).dp),
                                ) {
                                    IconButton(
                                        onClick = {
                                            if (index > 0) {
                                                haptics.play(Haptic.Tick)
                                                onMoveExtension(index, index - 1)
                                            }
                                        },
                                        enabled = index > 0,
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowUp,
                                            contentDescription = "Move up",
                                            tint = if (index > 0) GlassSubtleText else DisabledMuted.copy(alpha = 0.25f),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            if (index < state.extensions.lastIndex) {
                                                haptics.play(Haptic.Tick)
                                                onMoveExtension(index, index + 1)
                                            }
                                        },
                                        enabled = index < state.extensions.lastIndex,
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = "Move down",
                                            tint = if (index < state.extensions.lastIndex) GlassSubtleText else DisabledMuted.copy(alpha = 0.25f),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }

                                MornyeSwitch(
                                    checked = item.enabled,
                                    onCheckedChange = { enabled ->
                                        haptics.play(if (enabled) Haptic.ToggleOn else Haptic.ToggleOff)
                                        onToggleExtension(item.id, enabled)
                                    },
                                )
                            }
                            if (index < state.extensions.lastIndex) {
                                MornyeGlassDivider()
                            }
                        }
                    }
                }

                Text(
                    text = "When none of these has a song: JioSaavn, then YouTube.",
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassMutedText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }

        item("get-addons-section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MornyeSectionHeader(title = "Get add-ons")

                MornyeGlassCard {
                    AddOnNavigationRow(
                        icon = Icons.Rounded.AddLink,
                        title = "Add from a link",
                        subtitle = "Paste a Mornye repository URL or direct .sflx package link",
                        onClick = {
                            haptics.play(Haptic.Tap)
                            onClearLinkError()
                            showAddLinkDialog = true
                        },
                    )
                    MornyeGlassDivider()
                    AddOnNavigationRow(
                        icon = Icons.Rounded.Extension,
                        title = "Mornye extensions",
                        subtitle = "Install, sign in to and set up extensions that run on this phone",
                        onClick = {
                            haptics.play(Haptic.Tap)
                            onOpenMornyeExtensions()
                        },
                    )
                }
            }
        }
    }

    if (showAddLinkDialog) {
        AddFromLinkDialog(
            isBusy = state.isInstallingLink,
            error = state.linkError,
            onDismiss = {
                if (!state.isInstallingLink) {
                    onClearLinkError()
                    showAddLinkDialog = false
                }
            },
            onSubmit = { url ->
                onAddFromLink(url)
            },
        )
    }
}

@Composable
private fun AddOnNavigationRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x16FFFFFF)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = GlassMutedText,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = GlassMutedText,
        )
    }
}

@Composable
private fun AddFromLinkDialog(
    isBusy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var link by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(isBusy, error, submitted) {
        if (submitted && !isBusy && error == null) {
            onDismiss()
        }
        if (!isBusy && error != null) {
            submitted = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF0E0E13),
        titleContentColor = Color.White,
        textContentColor = GlassSubtleText,
        title = {
            Text(
                text = "Add from a link",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Enter a Mornye repository JSON link or direct .sflx archive link.",
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassMutedText,
                )
                MornyeGlassTextField(
                    value = link,
                    onValueChange = { link = it },
                    placeholder = "https://.../registry.json or extension.sflx",
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (link.isNotBlank() && !isBusy) {
                                submitted = true
                                onSubmit(link.trim())
                            }
                        },
                    ),
                )
                AnimatedVisibility(visible = !error.isNullOrBlank()) {
                    Text(
                        text = error.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFF6B6B),
                    )
                }
                if (isBusy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Fetching and installing...",
                            style = MaterialTheme.typography.labelSmall,
                            color = GlassMutedText,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    submitted = true
                    onSubmit(link.trim())
                },
                enabled = link.isNotBlank() && !isBusy,
            ) {
                Text("Add", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isBusy,
            ) {
                Text("Cancel", color = GlassMutedText)
            }
        },
    )
}
