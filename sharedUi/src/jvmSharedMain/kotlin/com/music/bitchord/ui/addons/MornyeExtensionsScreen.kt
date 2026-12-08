package com.music.bitchord.ui.addons

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics

/**
 * Mornye extensions manager screen: Installed extensions (with Verify, Settings,
 * Update, Remove, enable switch), Available catalog (From file..., Refresh,
 * Install), and Advanced -> Repositories management.
 */
@Composable
fun MornyeExtensionsScreen(
    state: MornyeExtensionsUiState,
    onToggleExtension: (id: String, enabled: Boolean) -> Unit,
    onVerifyExtension: (id: String) -> Unit,
    onSignOutExtension: (id: String) -> Unit,
    onSaveSettings: (id: String, values: Map<String, String>) -> Unit,
    onRunAction: (extId: String, actionId: String) -> Unit,
    onUpdateExtension: (id: String) -> Unit,
    onRemoveExtension: (id: String) -> Unit,
    onInstallFromCatalogue: (MornyeCatalogueUiItem) -> Unit,
    onImportFromFile: () -> Unit,
    onRefreshCatalog: () -> Unit,
    onAddRepository: (url: String) -> Unit,
    onRemoveRepository: (url: String) -> Unit,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 24.dp,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    var settingsTarget by remember { mutableStateOf<MornyeInstalledUiItem?>(null) }
    var removeConfirmTarget by remember { mutableStateOf<MornyeInstalledUiItem?>(null) }
    var reposExpanded by remember { mutableStateOf(false) }
    var repoLinkInput by remember { mutableStateOf("") }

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
        state.bannerMessage?.let { banner ->
            item("mornye-banner") {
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

        // ── INSTALLED ────────────────────────────────────────────────────────
        item("installed-section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MornyeSectionHeader(title = "Installed")

                MornyeGlassCard {
                    if (state.installed.isEmpty()) {
                        Text(
                            text = "No extensions installed. Install from Available below or load a .sflx file.",
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassMutedText,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                        )
                    } else {
                        state.installed.forEachIndexed { index, item ->
                            InstalledExtensionCardRow(
                                item = item,
                                onToggle = { enabled ->
                                    haptics.play(if (enabled) Haptic.ToggleOn else Haptic.ToggleOff)
                                    onToggleExtension(item.id, enabled)
                                },
                                onVerify = {
                                    haptics.play(Haptic.Tap)
                                    onVerifyExtension(item.id)
                                },
                                onSignOut = {
                                    haptics.play(Haptic.Tap)
                                    onSignOutExtension(item.id)
                                },
                                onOpenSettings = {
                                    haptics.play(Haptic.Tap)
                                    settingsTarget = item
                                },
                                onUpdate = {
                                    haptics.play(Haptic.Tap)
                                    onUpdateExtension(item.id)
                                },
                                onRemove = {
                                    haptics.play(Haptic.Tap)
                                    removeConfirmTarget = item
                                },
                            )
                            if (index < state.installed.lastIndex) {
                                MornyeGlassDivider()
                            }
                        }
                    }
                }
            }
        }

        // ── AVAILABLE ────────────────────────────────────────────────────────
        item("available-section") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "AVAILABLE",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = GlassMutedText,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MornyeGlassPillButton(
                            text = if (state.isImportingFile) "Importing..." else "From file...",
                            icon = Icons.Rounded.FolderOpen,
                            enabled = !state.isImportingFile,
                            onClick = {
                                haptics.play(Haptic.Tap)
                                onImportFromFile()
                            },
                        )
                        MornyeGlassPillButton(
                            text = if (state.isRefreshing) "Refreshing" else "Refresh",
                            icon = Icons.Rounded.Refresh,
                            enabled = !state.isRefreshing,
                            onClick = {
                                haptics.play(Haptic.Tap)
                                onRefreshCatalog()
                            },
                        )
                    }
                }

                MornyeGlassCard {
                    if (state.available.isEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (state.isRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = "Loading Mornye extension registry...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = GlassMutedText,
                                )
                            } else {
                                Text(
                                    text = "No catalog extensions found. Tap Refresh or add a repository below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = GlassMutedText,
                                )
                            }
                        }
                    } else {
                        state.available.forEachIndexed { index, entry ->
                            AvailableExtensionRow(
                                item = entry,
                                onInstall = {
                                    haptics.play(Haptic.Tap)
                                    onInstallFromCatalogue(entry)
                                },
                            )
                            if (index < state.available.lastIndex) {
                                MornyeGlassDivider()
                            }
                        }
                    }
                }
            }
        }

        // ── ADVANCED -> REPOSITORIES ─────────────────────────────────────────
        item("advanced-repositories") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MornyeSectionHeader(title = "Advanced")

                MornyeGlassCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                haptics.play(Haptic.Tap)
                                reposExpanded = !reposExpanded
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Repositories",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                            )
                            val primaryRepo = state.repositories.firstOrNull()
                            val subtitle = if (primaryRepo != null && primaryRepo.isBuiltIn) {
                                "${primaryRepo.name} · ${primaryRepo.extensionCount} extensions · built in"
                            } else {
                                "${state.repositories.size} repositories configured"
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = GlassMutedText,
                            )
                        }
                        Icon(
                            imageVector = if (reposExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (reposExpanded) "Collapse" else "Expand",
                            tint = GlassMutedText,
                        )
                    }

                    AnimatedVisibility(visible = reposExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            MornyeGlassDivider()
                            state.repositories.forEach { repo ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        val line = if (repo.isBuiltIn) {
                                            "${repo.name} · ${repo.extensionCount} extensions · built in"
                                        } else {
                                            "${repo.name} · ${repo.extensionCount} extensions"
                                        }
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            color = Color.White,
                                        )
                                        Text(
                                            text = repo.url,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = GlassMutedText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (!repo.lastError.isNullOrBlank()) {
                                            Text(
                                                text = repo.lastError,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color(0xFFFF6B6B),
                                            )
                                        }
                                    }
                                    if (!repo.isBuiltIn) {
                                        IconButton(
                                            onClick = {
                                                haptics.play(Haptic.Tap)
                                                onRemoveRepository(repo.url)
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = "Remove repository",
                                                tint = Color(0xFFFF6B6B),
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                MornyeGlassTextField(
                                    value = repoLinkInput,
                                    onValueChange = { repoLinkInput = it },
                                    placeholder = "Repository link",
                                    modifier = Modifier.weight(1f),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Done,
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onDone = {
                                            val trimmed = repoLinkInput.trim()
                                            if (trimmed.isNotBlank()) {
                                                onAddRepository(trimmed)
                                                repoLinkInput = ""
                                            }
                                        },
                                    ),
                                )
                                MornyeGlassPillButton(
                                    text = "Add",
                                    icon = Icons.Rounded.Add,
                                    enabled = repoLinkInput.isNotBlank(),
                                    onClick = {
                                        haptics.play(Haptic.Tap)
                                        val trimmed = repoLinkInput.trim()
                                        if (trimmed.isNotBlank()) {
                                            onAddRepository(trimmed)
                                            repoLinkInput = ""
                                        }
                                    },
                                )
                            }

                            if (!state.repoInputError.isNullOrBlank()) {
                                Text(
                                    text = state.repoInputError,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFF6B6B),
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    settingsTarget?.let { activeItem ->
        val freshItem = state.installed.find { it.id == activeItem.id } ?: activeItem
        MornyeExtensionSettingsDialog(
            item = freshItem,
            onDismiss = { settingsTarget = null },
            onSave = { values ->
                onSaveSettings(freshItem.id, values)
                settingsTarget = null
            },
            onRunAction = { actionId ->
                onRunAction(freshItem.id, actionId)
            },
        )
    }

    removeConfirmTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeConfirmTarget = null },
            containerColor = Color(0xFF0E0E13),
            titleContentColor = Color.White,
            textContentColor = GlassSubtleText,
            title = {
                Text(
                    text = "Remove ${target.name}?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
            },
            text = {
                Text(
                    text = "This removes the extension files, verification tokens, and saved settings from this phone.",
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassMutedText,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRemoveExtension(target.id)
                        removeConfirmTarget = null
                    },
                ) {
                    Text("Remove", color = Color(0xFFFF6B6B), fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { removeConfirmTarget = null }) {
                    Text("Cancel", color = GlassMutedText)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledExtensionCardRow(
    item: MornyeInstalledUiItem,
    onToggle: (Boolean) -> Unit,
    onVerify: () -> Unit,
    onSignOut: () -> Unit,
    onOpenSettings: () -> Unit,
    onUpdate: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MornyeExtensionIcon(
                name = item.name,
                iconUrl = item.iconUrl,
                accentHex = item.accentHex,
                size = 44.dp,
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
                val metaLine = buildString {
                    append("v${item.version}")
                    if (item.author.isNotBlank()) {
                        append(" · ${item.author}")
                    }
                }
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = GlassMutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            MornyeSwitch(
                checked = item.enabled,
                onCheckedChange = onToggle,
            )
        }

        if (item.description.isNotBlank()) {
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodySmall,
                color = GlassSubtleText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (item.needsVerify || item.needsSignIn) {
                MornyeGlassPillButton(
                    text = item.verifyLabel.ifBlank { if (item.needsSignIn) "Sign in" else "Verify" },
                    icon = Icons.Rounded.VerifiedUser,
                    accent = WarnAmber,
                    onClick = onVerify,
                )
            }
            if (item.canSignOut) {
                MornyeGlassPillButton(
                    text = "Sign out",
                    onClick = onSignOut,
                )
            }
            if (item.settingsSchema.isNotEmpty() || item.actions.isNotEmpty()) {
                MornyeGlassPillButton(
                    text = "Settings",
                    icon = Icons.Rounded.Settings,
                    onClick = onOpenSettings,
                )
            }
            if (item.hasUpdate) {
                MornyeGlassPillButton(
                    text = if (item.isUpdating) "Updating..." else "Update ${item.updateVersion.orEmpty()}",
                    icon = Icons.Rounded.SystemUpdateAlt,
                    enabled = !item.isUpdating,
                    accent = MaterialTheme.colorScheme.primary,
                    onClick = onUpdate,
                )
            }
            MornyeGlassPillButton(
                text = "Remove",
                icon = Icons.Rounded.DeleteOutline,
                destructive = true,
                onClick = onRemove,
            )
        }
    }
}

@Composable
private fun AvailableExtensionRow(
    item: MornyeCatalogueUiItem,
    onInstall: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MornyeExtensionIcon(
            name = item.name,
            iconUrl = item.iconUrl,
            accentHex = item.accentHex,
            size = 42.dp,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = "v${item.version}",
                    style = MaterialTheme.typography.labelSmall,
                    color = GlassMutedText,
                )
            }
            if (item.description.isNotBlank()) {
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = GlassMutedText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        when {
            item.isInstalling -> {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0x16FFFFFF))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val progress = item.installProgress
                    if (progress != null) {
                        CircularProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = "Installing",
                        style = MaterialTheme.typography.labelMedium,
                        color = GlassSubtleText,
                    )
                }
            }
            item.hasUpdate -> {
                MornyeGlassPillButton(
                    text = "Update",
                    icon = Icons.Rounded.SystemUpdateAlt,
                    accent = MaterialTheme.colorScheme.primary,
                    onClick = onInstall,
                )
            }
            item.isInstalled -> {
                MornyeGlassPillButton(
                    text = "Installed",
                    enabled = false,
                    onClick = {},
                )
            }
            else -> {
                MornyeGlassPillButton(
                    text = "Install",
                    icon = Icons.Rounded.Download,
                    accent = MaterialTheme.colorScheme.primary,
                    onClick = onInstall,
                )
            }
        }
    }
}

@Composable
private fun MornyeExtensionSettingsDialog(
    item: MornyeInstalledUiItem,
    onDismiss: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
    onRunAction: (String) -> Unit,
) {
    val draftValues = remember(item.id) {
        mutableStateMapOf<String, String>().apply {
            item.settingsSchema.forEach { field ->
                put(field.key, field.currentValue.ifEmpty { field.defaultValue })
            }
        }
    }
    val revealedPasswords = remember(item.id) { mutableStateMapOf<String, Boolean>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF0E0E13),
        titleContentColor = Color.White,
        textContentColor = GlassSubtleText,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${item.name} settings",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = "v${item.version}",
                    style = MaterialTheme.typography.labelSmall,
                    color = GlassMutedText,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item.settingsSchema.forEach { field ->
                    val current = draftValues[field.key].orEmpty()
                    when (field.type.lowercase()) {
                        "toggle", "boolean", "checkbox" -> {
                            val checked = current.equals("true", ignoreCase = true) || current == "1"
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = field.label,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Color.White,
                                    )
                                    if (!field.description.isNullOrBlank()) {
                                        Text(
                                            text = field.description,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = GlassMutedText,
                                        )
                                    }
                                }
                                MornyeSwitch(
                                    checked = checked,
                                    onCheckedChange = { draftValues[field.key] = if (it) "true" else "false" },
                                )
                            }
                        }

                        "select", "enum" -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = field.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = Color.White,
                                )
                                if (!field.description.isNullOrBlank()) {
                                    Text(
                                        text = field.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GlassMutedText,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    field.options.forEach { opt ->
                                        val selected = current == opt.value
                                        Surface(
                                            shape = CircleShape,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
                                            } else {
                                                Color(0x14FFFFFF)
                                            },
                                            border = BorderStroke(
                                                0.75.dp,
                                                if (selected) MaterialTheme.colorScheme.primary else GlassCardBorder,
                                            ),
                                            onClick = { draftValues[field.key] = opt.value },
                                        ) {
                                            Text(
                                                text = opt.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (selected) Color.White else GlassSubtleText,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        "password", "secret" -> {
                            val revealed = revealedPasswords[field.key] == true
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(
                                    text = field.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = Color.White,
                                )
                                if (!field.description.isNullOrBlank()) {
                                    Text(
                                        text = field.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GlassMutedText,
                                    )
                                }
                                MornyeGlassTextField(
                                    value = current,
                                    onValueChange = { draftValues[field.key] = it },
                                    placeholder = field.placeholder ?: "Enter ${field.label.lowercase()}",
                                    visualTransformation = if (revealed) {
                                        VisualTransformation.None
                                    } else {
                                        PasswordVisualTransformation()
                                    },
                                    trailing = {
                                        Icon(
                                            imageVector = if (revealed) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            contentDescription = if (revealed) "Hide" else "Show",
                                            tint = GlassMutedText,
                                            modifier = Modifier
                                                .size(18.dp)
                                                .clickable { revealedPasswords[field.key] = !revealed },
                                        )
                                    },
                                )
                            }
                        }

                        else -> {
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(
                                    text = field.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    color = Color.White,
                                )
                                if (!field.description.isNullOrBlank()) {
                                    Text(
                                        text = field.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GlassMutedText,
                                    )
                                }
                                MornyeGlassTextField(
                                    value = current,
                                    onValueChange = { draftValues[field.key] = it },
                                    placeholder = field.placeholder ?: field.defaultValue.ifBlank { "Value" },
                                )
                            }
                        }
                    }
                }

                if (item.actions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Actions",
                            style = MaterialTheme.typography.labelMedium,
                            color = GlassMutedText,
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item.actions.forEach { action ->
                                MornyeGlassPillButton(
                                    text = if (action.busy) "${action.label}..." else action.label,
                                    enabled = !action.busy,
                                    destructive = action.variant == "danger" || action.variant == "destructive",
                                    onClick = { onRunAction(action.id) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draftValues.toMap()) }) {
                Text("Save", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = GlassMutedText)
            }
        },
    )
}
