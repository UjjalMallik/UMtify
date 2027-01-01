package com.music.bitchord.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.extensions.Action
import com.music.bitchord.extensions.Catalog
import com.music.bitchord.extensions.CuratedAction
import com.music.bitchord.extensions.CuratedCatalog
import com.music.bitchord.extensions.CuratedMatch
import com.music.bitchord.extensions.CuratedStore
import com.music.bitchord.extensions.ExtensionBadge
import com.music.bitchord.extensions.ExtensionBadgeKind
import com.music.bitchord.extensions.ExtensionHealth
import com.music.bitchord.extensions.LyricsDiagnostic
import com.music.bitchord.extensions.Category
import com.music.bitchord.extensions.PackageCheck
import com.music.bitchord.extensions.ExtensionAuthHost
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.ExtensionVerifyState
import com.music.bitchord.extensions.ExtensionStore
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.extensions.Level
import com.music.bitchord.extensions.PendingExtensionInstall
import com.music.bitchord.extensions.RepositoryState
import com.music.bitchord.extensions.Setting
import com.music.bitchord.extensions.Store
import com.music.bitchord.extensions.StoreAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Extension Store + Installed, in UMtify branding. Entry is instant and
 * offline: curated catalog plus the cached discovery snapshot, no network.
 * Repository indexes and topic discovery run only from the explicit
 * Check for updates / Browse Community controls (ratings are still P1).
 * Extensions needing unported hooks are badged, never silently presented
 * as fully working.
 */
@Composable
fun ExtensionsScreen(contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val installed by ExtensionManager.installed.collectAsStateWithLifecycle()
    val repositories by ExtensionStore.repositories.collectAsStateWithLifecycle()
    val community by ExtensionStore.community.collectAsStateWithLifecycle()
    val refreshing by ExtensionStore.refreshing.collectAsStateWithLifecycle()
    val lyricsDiagnostics by ExtensionManager.lyricsDiagnostics.collectAsStateWithLifecycle()
    val healthById by ExtensionManager.health.collectAsStateWithLifecycle()
    val downloadFailed = stringResource(R.string.extensions_download_failed)
    val inspectFailed = stringResource(R.string.extensions_inspect_failed)
    val packageCheckFailed = stringResource(R.string.extensions_package_check_failed)
    val invalidRepositoryUrl = stringResource(R.string.extensions_invalid_repository_url)
    val scope = rememberCoroutineScope()
    val screenContext = LocalContext.current
    LaunchedEffect(screenContext) { ExtensionAuthHost.attach(screenContext) }

    var tab by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<Category?>(null) }
    var pendingInstall by remember { mutableStateOf<PendingExtensionInstall?>(null) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showAddRepo by remember { mutableStateOf(false) }
    var showInstallUrl by remember { mutableStateOf(false) }
    var uninstallTarget by remember { mutableStateOf<InstalledExtension?>(null) }
    var packageStatus by remember {
        mutableStateOf<Map<String, PackageCheck>>(emptyMap())
    }
    // Curated catalog ships in assets: first frame, no network.
    val curated = remember { ExtensionManager.curatedCatalog() }

    LaunchedEffect(Unit) { ExtensionStore.loadCached() }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            busyId = "file"
            scope.launch {
                ExtensionManager.prepareFromUri(uri).fold(
                    onSuccess = { pendingInstall = it },
                    onFailure = { error = it.message ?: inspectFailed },
                )
                busyId = null
            }
        }
    }

    val updates = remember(repositories, installed) {
        Store.updates(
            ExtensionStore.catalogs(),
            installed.associate { it.id to it.manifest.versionCode },
            ExtensionManager.appVersion,
        )
    }

    Column(modifier = modifier.fillMaxSize().padding(contentPadding)) {
        TabRow(selectedTabIndex = tab) {
            Tab(
                selected = tab == 0,
                onClick = { tab = 0 },
                text = { Text(stringResource(R.string.extensions_tab_store)) },
            )
            Tab(
                selected = tab == 1,
                onClick = { tab = 1 },
                text = {
                    Text(
                        stringResource(R.string.extensions_tab_installed) +
                            if (updates.isNotEmpty()) " (${updates.size})" else "",
                    )
                },
            )
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            placeholder = { Text(stringResource(R.string.extensions_search_hint)) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
        )
        CategoryChips(category = category, onSelect = { category = it })
        error?.let { message ->
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        // Lyrics-hook outcomes live in each extension's detail
        // sheet, timestamped and clearable, not as a stale line
        // above both tabs.
        if (tab == 0) {
            StoreTab(
                repositories = repositories.filter { ExtensionStore.visible(it) },
                community = community,
                installed = installed,
                query = query,
                category = category,
                refreshing = refreshing,
                busyId = busyId,
                curated = curated,
                packageStatus = packageStatus,
                onCheckUpdates = {
                    scope.launch { ExtensionStore.refresh(force = true, includeDiscovery = true) }
                },
                onBrowseCommunity = {
                    scope.launch { ExtensionStore.refresh(force = true, includeDiscovery = true) }
                },
                onCuratedAction = { entry, action ->
                    val installedCopy = installed.firstOrNull {
                        (entry.id != null && it.id == entry.id) ||
                            it.manifest.name.equals(entry.name, true)
                    }
                    when (action) {
                        CuratedAction.INSTALL_BUNDLED,
                        CuratedAction.UPDATE_BUNDLED -> {
                            busyId = entry.key
                            error = null
                            scope.launch {
                                ExtensionManager.prepareFromBundled(entry).fold(
                                    onSuccess = { pendingInstall = it },
                                    onFailure = { error = it.message ?: downloadFailed },
                                )
                                busyId = null
                            }
                        }
                        else -> if (installedCopy != null) {
                            detailId = installedCopy.id
                        }
                    }
                },
                onCuratedFoundAction = { match ->
                    busyId = match.entry.id
                    error = null
                    scope.launch {
                        val prepared = if (match.repositoryUrl != null) {
                            ExtensionManager.prepareFromCatalog(
                                match.repositoryUrl, match.entry,
                            )
                        } else {
                            ExtensionManager.prepareFromDiscovery(match.entry)
                        }
                        prepared.fold(
                            onSuccess = { pendingInstall = it },
                            onFailure = { error = it.message ?: downloadFailed },
                        )
                        busyId = null
                    }
                },
                onCheckPackage = { entry ->
                    busyId = entry.key
                    scope.launch {
                        val result = ExtensionManager.verifyCurated(entry)
                        result.fold(
                            onSuccess = { check ->
                                packageStatus = packageStatus + (entry.key to check)
                            },
                            onFailure = { error = it.message ?: packageCheckFailed },
                        )
                        busyId = null
                    }
                },
                onAddRepository = { showAddRepo = true },
                onInstallFile = { zipPicker.launch("*/*") },
                onInstallUrl = { showInstallUrl = true },
                onRemoveRepository = { url ->
                    ExtensionManager.removeRepository(url)
                    ExtensionStore.forgetRepository(url)
                },
                onOpenDetail = { detailId = it },
                onCommunityAction = { entry ->
                    busyId = entry.id
                    error = null
                    scope.launch {
                        ExtensionManager.prepareFromDiscovery(entry).fold(
                            onSuccess = { pendingInstall = it },
                            onFailure = { error = it.message ?: downloadFailed },
                        )
                        busyId = null
                    }
                },
                onEntryAction = { repo, entry ->
                    busyId = entry.id
                    error = null
                    scope.launch {
                        ExtensionManager.prepareFromCatalog(repo.url, entry).fold(
                            onSuccess = { pendingInstall = it },
                            onFailure = { error = it.message ?: downloadFailed },
                        )
                        busyId = null
                    }
                },
            )
        } else {
            InstalledTab(
                installed = installed,
                query = query,
                category = category,
                updates = updates,
                busyId = busyId,
                onOpenDetail = { detailId = it },
                onUpdate = { ext ->
                    val newest = Store.newest(ExtensionStore.catalogs())[ext.id]
                    if (newest != null) {
                        busyId = ext.id
                        error = null
                        scope.launch {
                            val prepared = if (newest.second.repo != null) {
                                ExtensionManager.prepareFromDiscovery(newest.second)
                            } else {
                                ExtensionManager.prepareFromCatalog(newest.first, newest.second)
                            }
                            prepared.fold(
                                onSuccess = { pendingInstall = it },
                                onFailure = { error = it.message ?: downloadFailed },
                            )
                            busyId = null
                        }
                    }
                },
            )
        }
    }

    pendingInstall?.let { pending ->
        ExtensionInstallDialog(
            pending = pending,
            onDismiss = { pendingInstall = null },
            onConfirm = {
                pendingInstall = null
                scope.launch { ExtensionManager.confirmInstall(pending) }
            },
        )
    }

    detailId?.let { id ->
        installed.firstOrNull { it.id == id }?.let { ext ->
            LaunchedEffect(ext.id) { ExtensionManager.refreshHealth(ext.id) }
            ExtensionDetailSheet(
                ext = ext,
                health = healthById[ext.id],
                lyricsDiagnostic = LyricsDiagnostic.visible(
                    lyricsDiagnostics, System.currentTimeMillis(),
                ).firstOrNull { it.extensionId == ext.id },
                onClearLyricsDiagnostic = {
                    ExtensionManager.clearLyricsDiagnostic(ext.id)
                },
                onDismiss = { detailId = null },
                onUninstall = {
                    detailId = null
                    uninstallTarget = ext
                },
            )
        }
    }

    uninstallTarget?.let { ext ->
        AlertDialog(
            onDismissRequest = { uninstallTarget = null },
            title = { Text(stringResource(R.string.extensions_uninstall) + " \"${ext.manifest.name}\"?") },
            text = { Text(stringResource(R.string.extensions_uninstall_body)) },
            confirmButton = {
                Button(onClick = {
                    uninstallTarget = null
                    scope.launch { ExtensionManager.uninstall(ext.id) }
                }) { Text(stringResource(R.string.extensions_uninstall)) }
            },
            dismissButton = {
                TextButton(onClick = { uninstallTarget = null }) {
                    Text(stringResource(R.string.extensions_cancel))
                }
            },
        )
    }

    if (showAddRepo) {
        UrlEntryDialog(
            title = stringResource(R.string.extensions_add_repository),
            hint = stringResource(R.string.extensions_add_repository_hint),
            warning = stringResource(R.string.extensions_add_repository_warning),
            confirmLabel = stringResource(R.string.extensions_add),
            onDismiss = { showAddRepo = false },
            onConfirm = { url ->
                ExtensionManager.addRepository(url).fold(
                    onSuccess = {
                        showAddRepo = false
                        error = null
                        scope.launch { ExtensionStore.refresh(includeDiscovery = false) }
                    },
                    onFailure = { error = it.message ?: invalidRepositoryUrl },
                )
            },
        )
    }

    if (showInstallUrl) {
        UrlEntryDialog(
            title = stringResource(R.string.extensions_install_url),
            hint = stringResource(R.string.extensions_install_url_hint),
            warning = null,
            confirmLabel = stringResource(R.string.extensions_install),
            onDismiss = { showInstallUrl = false },
            onConfirm = { url ->
                showInstallUrl = false
                busyId = "url"
                error = null
                scope.launch {
                    ExtensionManager.prepareFromUrl(url).fold(
                        onSuccess = { pendingInstall = it },
                        onFailure = { error = it.message ?: downloadFailed },
                    )
                    busyId = null
                }
            },
        )
    }
}

@Composable
private fun CategoryChips(category: Category?, onSelect: (Category?) -> Unit) {
    // Audio-only: only categories an audio/download extension can
    // land in. Lyrics/Discovery/Stats/Look/Social would be empty.
    val labels = listOf(
        null to R.string.extensions_category_all,
        Category.PLAYBACK to R.string.extensions_category_playback,
        Category.TOOLS to R.string.extensions_category_tools,
        Category.OTHER to R.string.extensions_category_other,
    )
    LazyRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(labels) { (value, labelRes) ->
            FilterChip(
                selected = category == value,
                onClick = { onSelect(value) },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }
}

@Composable
private fun StoreTab(
    curated: CuratedCatalog,
    packageStatus: Map<String, PackageCheck>,
    onCheckUpdates: () -> Unit,
    onBrowseCommunity: () -> Unit,
    onCuratedAction: (CuratedCatalog.Entry, CuratedAction) -> Unit,
    onCuratedFoundAction: (CuratedMatch) -> Unit,
    onCheckPackage: (CuratedCatalog.Entry) -> Unit,
    repositories: List<RepositoryState>,
    community: ExtensionStore.CommunityState,
    installed: List<InstalledExtension>,
    query: String,
    category: Category?,
    refreshing: Boolean,
    busyId: String?,
    onAddRepository: () -> Unit,
    onInstallFile: () -> Unit,
    onInstallUrl: () -> Unit,
    onRemoveRepository: (String) -> Unit,
    onEntryAction: (RepositoryState, Catalog.Entry) -> Unit,
    onCommunityAction: (Catalog.Entry) -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    val installedCodes = installed.associate { it.id to it.manifest.versionCode }
    // An id listed by a repository index is shown there (sha256-checked);
    // the discovered copy of the same id is not listed twice.
    val indexIds = repositories.flatMap { it.catalog?.extensions.orEmpty() }.map { it.id }.toSet()
    val curatedIds = curated.entries.mapNotNull { it.id }.toSet()
    // Non-bundled curated entries have no id to dedupe by; a found
    // copy is offered from its curated row, not listed twice.
    val curatedBrowseOnlyNames = curated.entries
        .filter { it.bundledAsset == null }
        .map { it.name.lowercase() }
        .toSet()
    val communityEntries = community.entries
        .filter {
            it.id !in indexIds && it.id !in curatedIds &&
                it.name.lowercase() !in curatedBrowseOnlyNames &&
                !CuratedCatalog.isDeniedCommunity(it.name) && it.isAudioExtension() &&
                Store.matches(it, query, category)
        }
    // Already-loaded real entries a non-bundled curated row can
    // install from. Reading these is local; finding more still
    // needs the explicit Browse Community / Check for updates tap.
    val curatedCandidates: List<CuratedMatch> =
        community.entries.filter { it.isAudioExtension() }.map { CuratedMatch(it, null) } +
            repositories.flatMap { repo ->
                repo.catalog?.extensions.orEmpty()
                    .filter { it.isAudioExtension() }
                    .map { CuratedMatch(it, repo.url) }
            }
    // Same-id twins whose declared actions must merge into every badge, so an
    // index entry omitting actions cannot hide unported hooks.
    val twinActions: Map<String, List<Set<com.music.bitchord.extensions.Action>>> = buildMap {
        fun add(id: String?, actions: Set<com.music.bitchord.extensions.Action>) {
            if (id != null) put(id, (get(id).orEmpty() + listOf(actions)))
        }
        community.entries.forEach { add(it.id, it.preview().actionSet()) }
        repositories.forEach { repo ->
            repo.catalog?.extensions.orEmpty()
                .forEach { add(it.id, it.preview().actionSet()) }
        }
        curated.entries.forEach { add(it.id, it.actionSet()) }
        installed.forEach { add(it.id, it.manifest.actionSet()) }
    }
    val curatedShown = curated.entries.filter { it.isAudioExtension() && CuratedCatalog.matches(it, query, category) }
    val indexShown = repositories.sumOf { repo ->
        repo.catalog?.extensions.orEmpty().count {
            // Denylisted removals stay out of repository lists too,
            // not only discovery: an index row resurfaced Melzo.
            !CuratedCatalog.isDeniedCommunity(it.name) &&
                it.name.lowercase() !in curatedBrowseOnlyNames &&
                it.isAudioExtension() && Store.matches(it, query, category)
        }
    }
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onAddRepository) {
                    Text(stringResource(R.string.extensions_add_repository))
                }
                IconButton(onClick = onCheckUpdates, enabled = !refreshing) {
                    if (refreshing) {
                        CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp))
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.extensions_refresh))
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onInstallFile) {
                    Text(stringResource(R.string.extensions_install_file))
                }
                OutlinedButton(onClick = onInstallUrl) {
                    Text(stringResource(R.string.extensions_install_url))
                }
            }
        }
        item(key = "curated:controls") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onCheckUpdates, enabled = !refreshing) {
                    Text(stringResource(R.string.extensions_check_updates))
                }
                OutlinedButton(onClick = onBrowseCommunity, enabled = !refreshing) {
                    Text(stringResource(R.string.extensions_browse_community))
                }
            }
            Text(
                text = when {
                    community.loading -> stringResource(R.string.extensions_discovering)
                    community.updatedAtMs > 0 -> stringResource(
                        R.string.extensions_community_updated,
                        ((System.currentTimeMillis() - community.updatedAtMs) / 3600_000L)
                            .coerceAtLeast(0).toString(),
                    )
                    else -> stringResource(R.string.extensions_curated_hint)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item(key = "curated:header") {
            Text(
                text = stringResource(R.string.extensions_curated),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp),
            )
        }
        items(curatedShown, key = { "curated:" + it.key }) { entry ->
            val installedCopy = installed.firstOrNull {
                (entry.id != null && it.id == entry.id) ||
                    it.manifest.name.equals(entry.name, true)
            }
            val found = CuratedStore.match(entry, curatedCandidates)
            val curatedAction = CuratedStore.action(
                curated = entry,
                installedId = installedCopy?.id,
                installedVersionCode = installedCopy?.manifest?.versionCode,
                found = found,
            )
            // Curated badge merges same-id twins like every other
            // row, plus the installed/found copy of a non-bundled
            // entry, so it never understates missing features.
            val badge = ExtensionBadge.of(
                Store.mergedActions(
                    entry.actionSet(),
                    listOfNotNull(
                        entry.id?.let { twinActions[it] }?.flatten()?.toSet(),
                        installedCopy?.manifest?.actionSet(),
                        found?.entry?.preview()?.actionSet(),
                    ),
                ),
            )
            val curatedContext = LocalContext.current
            val curatedVerifySetting = installedCopy
                ?.takeIf { ExtensionVerifyState.canVerify(it.manifest) }
                ?.manifest?.verifyButtonSetting()
            val curatedVerifyState = if (curatedVerifySetting != null) {
                ExtensionVerifyState.read(
                    curatedContext, installedCopy!!.id,
                )
            } else {
                null
            }
            ExtensionEntryRow(
                name = entry.name,
                subtitle = "v${entry.version} · ${entry.author} · " + stringResource(
                    when (entry.tier) {
                        "optional" -> R.string.extensions_tier_optional
                        else -> R.string.extensions_tier_recommended
                    },
                ),
                description = if (curatedAction == CuratedAction.BROWSE_TO_INSTALL) {
                    entry.note + "\n" +
                        stringResource(R.string.extensions_not_bundled_note)
                } else {
                    entry.note
                },
                badge = badge,
                actionLabel = stringResource(
                    when (curatedAction) {
                        CuratedAction.INSTALL_BUNDLED,
                        CuratedAction.INSTALL_FOUND -> R.string.extensions_install
                        CuratedAction.UPDATE_BUNDLED,
                        CuratedAction.UPDATE_FOUND -> R.string.extensions_update
                        CuratedAction.INSTALLED -> R.string.extensions_installed
                        CuratedAction.BROWSE_TO_INSTALL ->
                            R.string.extensions_browse_to_install
                    },
                ),
                actionEnabled = busyId != entry.key &&
                    !(curatedAction == CuratedAction.BROWSE_TO_INSTALL && refreshing),
                busy = busyId != null &&
                    (busyId == entry.key || busyId == found?.entry?.id),
                onAction = {
                    when (curatedAction) {
                        CuratedAction.BROWSE_TO_INSTALL -> onBrowseCommunity()
                        CuratedAction.INSTALL_FOUND,
                        CuratedAction.UPDATE_FOUND ->
                            found?.let(onCuratedFoundAction)
                        else -> onCuratedAction(entry, curatedAction)
                    }
                },
                onClick = if (installedCopy != null) {
                    { onOpenDetail(installedCopy.id) }
                } else {
                    null
                },
                trailing = null,
                // A bundled entry gets the labelled package check;
                // a non-bundled entry gets Install from file, so
                // no curated row is a dead end. An installed copy
                // whose lane needs website verification gets its
                // Verify or Re-verify press here instead.
                secondaryLabel = when {
                    curatedVerifySetting != null -> stringResource(
                        if (
                            curatedVerifyState?.overall ==
                            ExtensionVerifyState.Overall.VERIFIED
                        ) {
                            R.string.ext_reverify
                        } else {
                            R.string.ext_verify
                        },
                    )
                    installedCopy == null && entry.bundledAsset != null ->
                        stringResource(R.string.extensions_check_package)
                    installedCopy == null ->
                        stringResource(R.string.extensions_install_file)
                    else -> null
                },
                onSecondary = {
                    when {
                        curatedVerifySetting != null &&
                            installedCopy != null ->
                            ExtensionManager.pressSettingButton(
                                installedCopy, curatedVerifySetting,
                            )
                        entry.bundledAsset != null && installedCopy == null ->
                            onCheckPackage(entry)
                        installedCopy == null -> onInstallFile()
                        else -> Unit
                    }
                },
                statusText = packageStatus[entry.key]
                    ?.let { packageCheckText(it) }
                    ?: curatedVerifyState?.let { state ->
                        stringResource(
                            if (
                                state.overall ==
                                ExtensionVerifyState.Overall.VERIFIED
                            ) {
                                R.string.ext_verified
                            } else {
                                R.string.ext_verify_needed
                            },
                        )
                    },
            )
        }
        if (community.loading && community.entries.isEmpty()) {
            item(key = "discovering") {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp))
                    Text(
                        text = stringResource(R.string.extensions_discovering),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        repositories.forEach { repo ->
            item(key = "repo:" + repo.url) {
                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = repo.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = stringResource(
                                if (repo.isOfficial) R.string.extensions_official
                                else R.string.extensions_added_by_you,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (!repo.isOfficial) {
                            IconButton(onClick = { onRemoveRepository(repo.url) }) {
                                Icon(
                                    Icons.Rounded.Delete,
                                    contentDescription = stringResource(R.string.extensions_remove_repository),
                                )
                            }
                        }
                    }
                    Text(
                        text = repo.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    repo.error?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (repo.loading && repo.catalog == null) {
                        Text(
                            text = stringResource(R.string.extensions_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val entries = repo.catalog?.extensions.orEmpty()
                .filter {
                    !CuratedCatalog.isDeniedCommunity(it.name) &&
                        it.name.lowercase() !in curatedBrowseOnlyNames &&
                        it.isAudioExtension() && Store.matches(it, query, category)
                }
            items(entries, key = { repo.url + ":" + it.id }) { entry ->
                val action = Store.action(entry, installedCodes[entry.id], ExtensionManager.appVersion)
                ExtensionEntryRow(
                    name = entry.name,
                    subtitle = "v${entry.version} · ${entry.author}",
                    description = entry.description,
                    badge = ExtensionBadge.of(
                        Store.mergedActions(entry, twinActions[entry.id].orEmpty()),
                    ),
                    actionLabel = stringResource(
                        when (action) {
                            StoreAction.INSTALL -> R.string.extensions_install
                            StoreAction.UPDATE -> R.string.extensions_update
                            StoreAction.INSTALLED -> R.string.extensions_installed
                            StoreAction.INCOMPATIBLE -> R.string.extensions_incompatible
                        },
                    ),
                    actionEnabled = action != StoreAction.INCOMPATIBLE && busyId != entry.id,
                    busy = busyId == entry.id,
                    onAction = {
                        if (action == StoreAction.INSTALLED) onOpenDetail(entry.id)
                        else onEntryAction(repo, entry)
                    },
                    onClick = if (action == StoreAction.INSTALLED) {
                        { onOpenDetail(entry.id) }
                    } else {
                        null
                    },
                    trailing = null,
                )
            }
        }
        item(key = "community:header") {
            Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp)) {
                Text(
                    text = stringResource(R.string.extensions_community),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                community.warnings.forEach { warning ->
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (community.loading && community.entries.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.extensions_discovering),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        items(communityEntries, key = { "community:" + it.id }) { entry ->
            val action = Store.action(entry, installedCodes[entry.id], ExtensionManager.appVersion)
            ExtensionEntryRow(
                name = entry.name,
                subtitle = "v${entry.version} · ${entry.author}" +
                    (entry.repo?.let { " · $it" } ?: ""),
                description = entry.description,
                badge = ExtensionBadge.of(
                    Store.mergedActions(entry, twinActions[entry.id].orEmpty()),
                ),
                actionLabel = stringResource(
                    when (action) {
                        StoreAction.INSTALL -> R.string.extensions_install
                        StoreAction.UPDATE -> R.string.extensions_update
                        StoreAction.INSTALLED -> R.string.extensions_installed
                        StoreAction.INCOMPATIBLE -> R.string.extensions_incompatible
                    },
                ),
                actionEnabled = action != StoreAction.INCOMPATIBLE && busyId != entry.id,
                busy = busyId == entry.id,
                onAction = {
                    if (action == StoreAction.INSTALLED) onOpenDetail(entry.id)
                    else onCommunityAction(entry)
                },
                onClick = if (action == StoreAction.INSTALLED) {
                    { onOpenDetail(entry.id) }
                } else {
                    null
                },
                trailing = null,
            )
        }
        if (!community.loading && indexShown == 0 && communityEntries.isEmpty() && curatedShown.isEmpty()) {
            item(key = "store:empty") {
                Text(
                    text = stringResource(R.string.extensions_no_extensions_found),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun InstalledTab(
    installed: List<InstalledExtension>,
    query: String,
    category: Category?,
    updates: Set<String>,
    busyId: String?,
    onOpenDetail: (String) -> Unit,
    onUpdate: (InstalledExtension) -> Unit,
) {
    val shown = installed.filter { ext ->
        (category == null || ext.manifest.category() == category) &&
            (query.isBlank() || listOf(
                ext.manifest.name, ext.manifest.author, ext.manifest.description, ext.id,
            ).joinToString(" ").lowercase().contains(query.lowercase()))
    }
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (shown.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.extensions_empty_installed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        items(shown, key = { it.id }) { ext ->
            val rowContext = LocalContext.current
            val verifyState = if (
                ExtensionVerifyState.canVerify(ext.manifest)
            ) {
                ExtensionVerifyState.read(rowContext, ext.id)
            } else {
                null
            }
            ExtensionEntryRow(
                name = ext.manifest.name,
                subtitle = "v${ext.manifest.version} · ${ext.manifest.author}",
                description = ext.manifest.description,
                badge = ExtensionBadge.of(ext.manifest.actionSet()),
                actionLabel = if (ext.id in updates) stringResource(R.string.extensions_update) else null,
                actionEnabled = busyId != ext.id,
                busy = busyId == ext.id,
                onAction = { onUpdate(ext) },
                onClick = { onOpenDetail(ext.id) },
                statusText = verifyState?.let { state ->
                    stringResource(
                        if (
                            state.overall ==
                            ExtensionVerifyState.Overall.VERIFIED
                        ) {
                            R.string.ext_verified
                        } else {
                            R.string.ext_verify_needed
                        },
                    )
                },
                trailing = {
                    Switch(
                        checked = ext.enabled,
                        onCheckedChange = { ExtensionManager.setEnabled(ext.id, it) },
                    )
                },
            )
        }
    }
}

/** Localized label for every action UMtify can name to the user. */
private fun actionLabelRes(action: Action): Int = when (action) {
    Action.PLAYBACK_CONTROL -> R.string.extensions_action_playback_control
    Action.PLAYBACK_EVENTS -> R.string.extensions_action_playback_events
    Action.LYRICS_PROVIDE -> R.string.extensions_action_lyrics_provide
    Action.LYRICS_ROMANIZE -> R.string.extensions_action_lyrics_romanize
    Action.TRACKINFO_PROVIDE -> R.string.extensions_action_trackinfo_provide
    Action.AUDIO_SOURCE -> R.string.extensions_action_audio_source
    Action.DOWNLOAD_SOURCE -> R.string.extensions_action_download_source
    Action.HOME_SECTIONS -> R.string.extensions_action_home_sections
    Action.SEARCH_PROVIDE -> R.string.extensions_action_search_provide
    Action.MENU_ITEMS -> R.string.extensions_action_menu_items
    Action.PLAYER_BUTTONS -> R.string.extensions_action_player_buttons
    Action.SETTINGS_PAGE -> R.string.extensions_action_settings_page
    Action.NOTIFY -> R.string.extensions_action_notify
    Action.NETWORK -> R.string.extensions_action_network
    Action.WEBVIEW_PAGE -> R.string.extensions_action_webview_page
    Action.WEBVIEW_AUTH -> R.string.extensions_action_webview_auth
    Action.STORAGE -> R.string.extensions_action_storage
    Action.UI_STYLE -> R.string.extensions_action_ui_style
    Action.ATTEST -> R.string.extensions_action_attest
}

/**
 * The honest badge line, naming the missing features: core works
 * with extras missing, or needs a future update to work at all.
 * Null when every declared action is ported.
 */
@Composable
private fun badgeText(badge: ExtensionBadge, detail: Boolean = false): String? {
    val missing = badge.missing
        .map { stringResource(actionLabelRes(it)) }
        .joinToString()
    return when (badge.kind) {
        ExtensionBadgeKind.NONE -> null
        ExtensionBadgeKind.UNKNOWN ->
            stringResource(R.string.extensions_actions_unknown)
        ExtensionBadgeKind.CORE_WORKS_OPTIONAL_EXTRAS ->
            if (detail) {
                stringResource(R.string.extensions_badge_optional_extras, missing)
            } else {
                null
            }
        ExtensionBadgeKind.CORE_WORKS_EXTRA_MISSING ->
            stringResource(R.string.extensions_badge_core_works, missing)
        ExtensionBadgeKind.NEEDS_UPDATE_TO_WORK ->
            stringResource(R.string.extensions_badge_needs_update, missing)
    }
}

@Composable
private fun packageCheckText(check: PackageCheck): String = when (check) {
    is PackageCheck.BundledOk ->
        stringResource(R.string.extensions_package_ok, check.version)
    is PackageCheck.Installed -> stringResource(
        R.string.extensions_package_installed,
        check.installedVersion,
        check.catalogVersion,
    )
    PackageCheck.NotBundled ->
        stringResource(R.string.extensions_package_not_bundled)
    is PackageCheck.Mismatch -> stringResource(
        R.string.extensions_package_mismatch,
        check.catalogVersion,
        check.packageVersion,
    )
}

@Composable
private fun ExtensionEntryRow(
    name: String,
    subtitle: String,
    description: String,
    badge: ExtensionBadge,
    actionLabel: String?,
    actionEnabled: Boolean,
    busy: Boolean,
    onAction: () -> Unit,
    onClick: (() -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    statusText: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Extension,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            badgeText(badge)?.let { badgeLine ->
                Text(
                    text = badgeLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Column(horizontalAlignment = Alignment.End) {
            if (actionLabel != null) {
                OutlinedButton(onClick = onAction, enabled = actionEnabled) { Text(actionLabel) }
            }
            if (secondaryLabel != null && onSecondary != null) {
                TextButton(onClick = onSecondary, enabled = !busy) { Text(secondaryLabel) }
            }
            statusText?.let { status ->
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Permission prompt: real action labels, critical highlighting, accept-risk gate. */
@Composable
fun ExtensionInstallDialog(
    pending: PendingExtensionInstall,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val manifest = pending.pkg.manifest
    var accepted by remember(pending) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.extensions_install_title, manifest.name))
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.extensions_version_by, manifest.version, manifest.author),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (manifest.description.isNotBlank()) {
                    Text(text = manifest.description, style = MaterialTheme.typography.bodySmall)
                }
                pending.sourceUrl?.let { url ->
                    Text(
                        text = stringResource(R.string.extensions_source, url),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.extensions_permissions_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                manifest.asks().forEach { ask ->
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .padding(8.dp),
                    ) {
                        Text(
                            text = ask.action?.let {
                                stringResource(actionLabelRes(it))
                            } ?: ask.key,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (ask.level == Level.CRITICAL) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                        if (ask.hosts.isNotEmpty()) {
                            Text(
                                text = ask.hosts.joinToString(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = ask.why.ifBlank { ask.key },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                ExtensionManager.minAppVersionWarning(manifest)?.let { warning ->
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                val installBadge = ExtensionBadge.of(manifest.actionSet())
                badgeText(installBadge, detail = true)?.let { badgeLine ->
                    Text(
                        text = badgeLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (
                            installBadge.kind ==
                            ExtensionBadgeKind.CORE_WORKS_OPTIONAL_EXTRAS
                        ) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = accepted, onCheckedChange = { accepted = it })
                    Text(
                        text = stringResource(R.string.extensions_accept_risk),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.clickable { accepted = !accepted },
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = accepted) {
                Text(stringResource(R.string.extensions_install))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.extensions_cancel)) }
        },
    )
}

@Composable
private fun UrlEntryDialog(
    title: String,
    hint: String,
    warning: String?,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (warning != null) {
                    Text(text = warning, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    placeholder = { Text(hint) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(url.trim()) }, enabled = url.isNotBlank()) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.extensions_cancel)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtensionDetailSheet(
    ext: InstalledExtension,
    health: ExtensionHealth?,
    lyricsDiagnostic: LyricsDiagnostic?,
    onClearLyricsDiagnostic: () -> Unit,
    onDismiss: () -> Unit,
    onUninstall: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = ext.manifest.name,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(
                    R.string.extensions_version_by, ext.manifest.version, ext.manifest.author,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            if (ext.manifest.description.isNotBlank()) {
                Text(text = ext.manifest.description, style = MaterialTheme.typography.bodySmall)
            }
            val detailBadge = ExtensionBadge.of(ext.manifest.actionSet())
            badgeText(detailBadge, detail = true)?.let { badgeLine ->
                Text(
                    text = badgeLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (
                        detailBadge.kind ==
                        ExtensionBadgeKind.CORE_WORKS_OPTIONAL_EXTRAS
                    ) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
            ToggleRow(
                label = stringResource(R.string.extensions_enabled),
                checked = ext.enabled,
                onCheckedChange = { ExtensionManager.setEnabled(ext.id, it) },
            )
            if (ext.hasAudioSource) {
                ToggleRow(
                    label = stringResource(R.string.extensions_audio_streaming),
                    checked = ext.audioEnabled,
                    onCheckedChange = { ExtensionManager.setAudioEnabled(ext.id, it) },
                )
            }
            if (ext.hasDownloadSource) {
                ToggleRow(
                    label = stringResource(R.string.extensions_downloads),
                    checked = ext.downloadEnabled,
                    onCheckedChange = { ExtensionManager.setDownloadEnabled(ext.id, it) },
                )
            }
            ExtensionHealthSection(
                ext = ext,
                health = health,
                lyricsDiagnostic = lyricsDiagnostic,
                onClearLyricsDiagnostic = onClearLyricsDiagnostic,
            )
            if (ExtensionVerifyState.canVerify(ext.manifest)) {
                ExtensionVerifySection(ext = ext)
            }
            Text(
                text = stringResource(R.string.extensions_settings),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (ext.manifest.settings.isEmpty()) {
                Text(
                    text = stringResource(R.string.extensions_no_settings),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ext.manifest.settings.forEach { setting ->
                ExtensionSettingEditor(ext = ext, setting = setting)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onUninstall, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.extensions_uninstall),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * Verification state for an extension whose lossless lane needs
 * a website challenge (webview.auth + a verify button setting).
 * The state shown is the one the script wrote after its session
 * exchange completed ([ExtensionVerifyState]); pressing the
 * button presses the extension's own verify setting, which runs
 * the whole bootstrap, challenge page and exchange in the
 * script. Polled while the sheet is open so a completed
 * verification flips the label without reopening the sheet.
 */
@Composable
private fun ExtensionVerifySection(ext: InstalledExtension) {
    val context = LocalContext.current
    var state by remember(ext.id) {
        mutableStateOf(ExtensionVerifyState.read(context, ext.id))
    }
    LaunchedEffect(ext.id) {
        while (true) {
            delay(1_000L)
            state = ExtensionVerifyState.read(context, ext.id)
        }
    }
    val verifySetting = ext.manifest.verifyButtonSetting()
    val onVerify: () -> Unit = {
        verifySetting?.let { setting ->
            ExtensionManager.pressSettingButton(ext, setting)
        }
        Unit
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(
                when (state.overall) {
                    ExtensionVerifyState.Overall.VERIFIED ->
                        R.string.ext_verified
                    ExtensionVerifyState.Overall.NEEDS_VERIFY,
                    ExtensionVerifyState.Overall.UNKNOWN ->
                        R.string.ext_verify_needed
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = if (
                state.overall == ExtensionVerifyState.Overall.VERIFIED
            ) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.error
            },
        )
        state.providers.forEach { provider ->
            Text(
                text = provider.provider + ": " + stringResource(
                    if (provider.verified) {
                        R.string.ext_verified
                    } else {
                        R.string.ext_verify_needed
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(
            onClick = onVerify,
            enabled = ext.enabled && verifySetting != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(
                    if (
                        state.overall ==
                        ExtensionVerifyState.Overall.VERIFIED
                    ) {
                        R.string.ext_reverify
                    } else {
                        R.string.ext_verify
                    },
                ),
            )
        }
    }
}

/**
 * Per-extension status in the detail sheet: enabled state, last
 * error, quarantine, granted permissions, denylist explanation
 * and the timestamped lyrics diagnostic.
 */
@Composable
private fun ExtensionHealthSection(
    ext: InstalledExtension,
    health: ExtensionHealth?,
    lyricsDiagnostic: LyricsDiagnostic?,
    onClearLyricsDiagnostic: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.status),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            text = stringResource(
                if (ext.enabled) {
                    R.string.extensions_enabled
                } else {
                    R.string.extensions_disabled
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val lastError = health?.lastError
        if (health?.quarantined == true) {
            Text(
                text = stringResource(
                    R.string.extensions_health_quarantine,
                    health?.quarantineReason.orEmpty(),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (lastError != null) {
            Text(
                text = stringResource(
                    R.string.extensions_health_last_error, lastError,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else {
            Text(
                text = stringResource(R.string.extensions_health_no_errors),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (CuratedCatalog.isDeniedCommunity(ext.manifest.name)) {
            Text(
                text = stringResource(R.string.extensions_denylisted_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.extensions_granted_title),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        val granted = Action.entries.filter {
            it.key in ext.grantedKeys ||
                (it == Action.NETWORK && Action.NETWORK_ANY in ext.grantedKeys)
        }
        if (granted.isEmpty()) {
            Text(
                text = stringResource(R.string.extensions_granted_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            granted.forEach { action ->
                Text(
                    text = stringResource(actionLabelRes(action)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        lyricsDiagnostic?.let { diagnostic ->
            val time = java.text.DateFormat
                .getTimeInstance(java.text.DateFormat.SHORT)
                .format(java.util.Date(diagnostic.atMs))
            val outcome = when (diagnostic.kind) {
                LyricsDiagnostic.Kind.RETURNED ->
                    stringResource(R.string.extensions_diag_returned)
                LyricsDiagnostic.Kind.NONE ->
                    stringResource(R.string.extensions_diag_none)
                LyricsDiagnostic.Kind.TIMEOUT ->
                    stringResource(R.string.extensions_diag_timeout)
                LyricsDiagnostic.Kind.ERROR,
                LyricsDiagnostic.Kind.UNAVAILABLE -> stringResource(
                    R.string.extensions_diag_error, diagnostic.detail,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.extensions_diag_line, time, outcome,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClearLyricsDiagnostic) {
                    Text(stringResource(R.string.clear))
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ExtensionSettingEditor(ext: InstalledExtension, setting: Setting) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (setting.type != "toggle" && setting.type != "button") {
            Text(text = setting.label, style = MaterialTheme.typography.bodyLarge)
            if (setting.description.isNotBlank()) {
                Text(
                    text = setting.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (setting.splitsByNetwork) {
            SettingCellEditor(
                ext = ext,
                setting = setting,
                storedKey = setting.key,
                cellLabel = stringResource(R.string.extensions_wifi_value),
            )
            SettingCellEditor(
                ext = ext,
                setting = setting,
                storedKey = Setting.cellKey(setting.key),
                cellLabel = stringResource(R.string.extensions_mobile_value),
            )
        } else {
            SettingCellEditor(ext = ext, setting = setting, storedKey = setting.key, cellLabel = null)
        }
    }
}

@Composable
private fun SettingCellEditor(
    ext: InstalledExtension,
    setting: Setting,
    storedKey: String,
    cellLabel: String?,
) {
    val stored = remember(ext.id, storedKey) { ExtensionManager.storedSetting(ext, setting, storedKey) }
    val currentJson = stored ?: setting.default?.toString()
    if (cellLabel != null) {
        Text(
            text = cellLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    when (setting.type) {
        "toggle" -> {
            var checked by remember(ext.id, storedKey) {
                mutableStateOf(parseJsonBoolean(currentJson) ?: false)
            }
            ToggleRow(
                label = if (cellLabel == null) setting.label else cellLabel,
                checked = checked,
                onCheckedChange = { value ->
                    checked = value
                    ExtensionManager.setSetting(ext, setting, storedKey, value.toString())
                },
            )
            if (cellLabel == null && setting.description.isNotBlank()) {
                Text(
                    text = setting.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        "button" -> {
            OutlinedButton(
                onClick = { ExtensionManager.pressSettingButton(ext, setting) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(setting.label) }
            if (setting.description.isNotBlank()) {
                Text(
                    text = setting.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        "choice" -> {
            var selected by remember(ext.id, storedKey) {
                mutableStateOf(parseJsonString(currentJson) ?: setting.options.firstOrNull().orEmpty())
            }
            setting.options.forEach { option ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable {
                        selected = option
                        ExtensionManager.setSetting(
                            ext, setting, storedKey, JsonPrimitive(option).toString(),
                        )
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = selected == option,
                        onClick = {
                            selected = option
                            ExtensionManager.setSetting(
                                ext, setting, storedKey, JsonPrimitive(option).toString(),
                            )
                        },
                    )
                    Text(text = setting.optionLabel(option), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        else -> {
            // text / secret / number
            var text by remember(ext.id, storedKey) {
                mutableStateOf(
                    when (setting.type) {
                        "number" -> parseJsonNumber(currentJson)?.let { formatNumber(it) }.orEmpty()
                        else -> parseJsonString(currentJson).orEmpty()
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    singleLine = setting.type != "text",
                    visualTransformation = if (setting.type == "secret") {
                        PasswordVisualTransformation()
                    } else {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = when (setting.type) {
                            "number" -> KeyboardType.Number
                            "secret" -> KeyboardType.Password
                            else -> KeyboardType.Text
                        },
                    ),
                )
                Button(onClick = {
                    val json = when (setting.type) {
                        "number" -> text.toDoubleOrNull()?.let { formatNumber(it) }
                        else -> JsonPrimitive(text).toString()
                    }
                    ExtensionManager.setSetting(ext, setting, storedKey, json)
                }) { Text(stringResource(R.string.extensions_save)) }
            }
        }
    }
}

private fun parseJsonString(json: String?): String? =
    json?.let {
        runCatching {
            (kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonPrimitive)?.contentOrNull
        }.getOrNull()
    }

private fun parseJsonBoolean(json: String?): Boolean? =
    json?.let {
        runCatching {
            (kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonPrimitive)?.booleanOrNull
        }.getOrNull()
    }

private fun parseJsonNumber(json: String?): Double? =
    json?.let {
        runCatching {
            (kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonPrimitive)?.doubleOrNull
        }.getOrNull()
    }

private fun formatNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
