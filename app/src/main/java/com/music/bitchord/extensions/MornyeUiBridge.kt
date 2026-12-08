package com.music.bitchord.extensions

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.music.bitchord.ui.addons.AddOnsUiState
import com.music.bitchord.ui.addons.MornyeActionUi
import com.music.bitchord.ui.addons.MornyeCatalogueUiItem
import com.music.bitchord.ui.addons.MornyeExtensionStatus
import com.music.bitchord.ui.addons.MornyeExtensionsUiState
import com.music.bitchord.ui.addons.MornyeInstalledUiItem
import com.music.bitchord.ui.addons.MornyeRepositoryUiItem
import com.music.bitchord.ui.addons.MornyeSettingFieldUi
import com.music.bitchord.ui.addons.MornyeSettingOptionUi
import com.music.bitchord.ui.addons.PlayOrderExtensionItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

/**
 * Bridges [MornyeExtensionManager] and [MornyeRepositoryManager] into pure-KMP
 * Compose UI state flows for `AddOnsScreen` and `MornyeExtensionsScreen`,
 * and handles user actions including SAF imports and WebView verification.
 */
object MornyeUiBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _installingCatalogIds = MutableStateFlow<Set<String>>(emptySet())
    private val _updatingIds = MutableStateFlow<Set<String>>(emptySet())
    private val _busyActions = MutableStateFlow<Set<String>>(emptySet())
    private val _isRefreshing = MutableStateFlow(false)
    private val _isImportingFile = MutableStateFlow(false)
    private val _isInstallingLink = MutableStateFlow(false)
    private val _linkError = MutableStateFlow<String?>(null)
    private val _repoInputError = MutableStateFlow<String?>(null)
    private val _bannerMessage = MutableStateFlow<String?>(null)
    private val _verifyTarget = MutableStateFlow<Pair<String, String>?>(null)
    private val _silentVerifyTarget = MutableStateFlow<Pair<String, String>?>(null)
    private var silentVerifySignal: CompletableDeferred<Boolean>? = null

    val verifyTarget: StateFlow<Pair<String, String>?> = _verifyTarget.asStateFlow()
    val silentVerifyTarget: StateFlow<Pair<String, String>?> = _silentVerifyTarget.asStateFlow()

    init {
        MornyeExtensionManager.onSilentReverifyNeeded = { extId ->
            scope.launch(Dispatchers.IO) {
                when (val start = MornyeExtensionManager.beginVerification(extId)) {
                    is MornyeExtensionManager.VerifyStart.Page -> runSilentWebView(extId, start.url)
                    else -> Unit
                }
            }
        }
    }

    fun onAppForeground() {
        scope.launch(Dispatchers.IO) {
            MornyeExtensionManager.runStartupRefreshAndReverify { extId, url ->
                runSilentWebView(extId, url)
            }
        }
    }

    private suspend fun runSilentWebView(extId: String, pageUrl: String): Boolean {
        if (_silentVerifyTarget.value != null || _verifyTarget.value != null) return false
        val signal = CompletableDeferred<Boolean>()
        silentVerifySignal = signal
        _silentVerifyTarget.value = extId to pageUrl
        return try {
            signal.await()
        } finally {
            if (silentVerifySignal === signal) {
                silentVerifySignal = null
                _silentVerifyTarget.value = null
            }
        }
    }

    fun completeSilentVerification(
        id: String,
        callbackUrl: String?,
        capturedCookies: Map<String, String>,
    ) {
        _silentVerifyTarget.value = null
        scope.launch {
            val ok = MornyeExtensionManager.completeVerification(id, callbackUrl, capturedCookies)
                .getOrDefault(false)
            silentVerifySignal?.complete(ok)
        }
    }

    fun dismissSilentVerification() {
        _silentVerifyTarget.value = null
        silentVerifySignal?.complete(false)
    }

    private data class TransientState(
        val installingIds: Set<String> = emptySet(),
        val updatingIds: Set<String> = emptySet(),
        val busyActions: Set<String> = emptySet(),
        val isRefreshing: Boolean = false,
        val isImportingFile: Boolean = false,
        val isInstallingLink: Boolean = false,
        val linkError: String? = null,
        val repoInputError: String? = null,
        val bannerMessage: String? = null,
    )

    private val transientPartA = combine(
        _installingCatalogIds,
        _updatingIds,
        _busyActions,
        _isRefreshing,
        _isImportingFile,
    ) { installing, updating, busyActions, refreshing, importing ->
        TransientState(
            installingIds = installing,
            updatingIds = updating,
            busyActions = busyActions,
            isRefreshing = refreshing,
            isImportingFile = importing,
        )
    }

    private val transientPartB = combine(
        transientPartA,
        _isInstallingLink,
        _linkError,
        _repoInputError,
        _bannerMessage,
    ) { base, installingLink, linkErr, repoErr, banner ->
        base.copy(
            isInstallingLink = installingLink,
            linkError = linkErr,
            repoInputError = repoErr,
            bannerMessage = banner,
        )
    }

    val addOnsUiState: StateFlow<AddOnsUiState> = combine(
        MornyeExtensionManager.installed,
        transientPartB,
    ) { installed, transient ->
        val orderItems = installed.map { ext ->
            val (status, label) = resolveStatus(ext)
            PlayOrderExtensionItem(
                id = ext.id,
                name = ext.displayName,
                version = ext.version,
                description = ext.manifest.description,
                enabled = ext.enabled,
                status = status,
                statusLabel = label,
                iconUrl = ext.record.iconUrl,
                accentHex = accentFor(ext.id),
            )
        }
        AddOnsUiState(
            extensions = orderItems,
            isInstallingLink = transient.isInstallingLink,
            linkError = transient.linkError,
            statusBanner = transient.bannerMessage,
        )
    }.stateIn(scope, SharingStarted.Eagerly, AddOnsUiState())

    val mornyeUiState: StateFlow<MornyeExtensionsUiState> = combine(
        MornyeExtensionManager.installed,
        MornyeRepositoryManager.repositories,
        transientPartB,
    ) { installed, repos, transient ->
        val installedById = installed.associateBy { it.id }
        val installedByName = installed.associateBy { it.manifest.name }

        // Map catalog entry by id (or manifest name) for update detection
        val catalogById = LinkedHashMap<String, Pair<MornyeRepositoryRecord, MornyeRegistryEntry>>()
        for (repo in repos) {
            for (entry in repo.entries) {
                catalogById.putIfAbsent(entry.id, repo to entry)
            }
        }

        val installedItems = installed.map { ext ->
            val (status, label) = resolveStatus(ext)
            val needsVerify = ext.access.kind == MornyeAccessKind.VERIFICATION && !ext.access.verified
            val needsSignIn = ext.access.kind == MornyeAccessKind.LOGIN && !ext.access.verified
            val canSignOut = ext.access.verified && (
                ext.access.kind == MornyeAccessKind.VERIFICATION ||
                    ext.access.kind == MornyeAccessKind.LOGIN ||
                    ext.manifest.signedSession != null
                )
            val catalogMatch = catalogById[ext.id]?.second
            val hasUpdate = catalogMatch != null && isNewerVersion(catalogMatch.version, ext.version)
            val savedSettings = MornyeExtensionManager.getSettingValues(ext.id)

            val settingsUi = ext.manifest.settings
                .filter { it.type != MornyeSettingField.FieldType.BUTTON }
                .map { field ->
                    val defaultStr = (field.defaultValue as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val currentStr = savedSettings[field.key].orEmpty()
                    MornyeSettingFieldUi(
                        key = field.key,
                        label = field.label,
                        type = when (field.type) {
                            MornyeSettingField.FieldType.PASSWORD -> "password"
                            MornyeSettingField.FieldType.SELECT -> "select"
                            MornyeSettingField.FieldType.CHECKBOX -> "checkbox"
                            else -> "text"
                        },
                        description = field.description,
                        placeholder = field.placeholder,
                        defaultValue = defaultStr,
                        currentValue = if (field.secret && currentStr.isNotBlank()) "" else currentStr,
                        required = field.required,
                        options = field.options.map { opt ->
                            MornyeSettingOptionUi(label = opt.label, value = opt.value)
                        },
                    )
                }

            val buttonActions = ext.manifest.settings
                .filter { it.type == MornyeSettingField.FieldType.BUTTON && !it.action.isNullOrBlank() }
                .map { field ->
                    val actionId = field.action!!
                    MornyeActionUi(
                        id = actionId,
                        label = field.label,
                        busy = "${ext.id}:$actionId" in transient.busyActions,
                    )
                }
            val globalActions = ext.manifest.globalActions.map { act ->
                MornyeActionUi(
                    id = act.action,
                    label = act.label,
                    busy = "${ext.id}:${act.action}" in transient.busyActions,
                )
            }
            val allActions = (buttonActions + globalActions).distinctBy { it.id }

            MornyeInstalledUiItem(
                id = ext.id,
                name = ext.displayName,
                version = ext.version,
                description = ext.manifest.description,
                author = ext.manifest.homepage ?: "",
                enabled = ext.enabled,
                status = status,
                statusLabel = label,
                iconUrl = ext.record.iconUrl ?: catalogMatch?.iconUrl,
                verifyLabel = if (needsSignIn) "Sign in" else "Verify",
                needsVerify = needsVerify,
                needsSignIn = needsSignIn,
                canSignOut = canSignOut,
                hasUpdate = hasUpdate,
                updateVersion = if (hasUpdate) catalogMatch?.version else null,
                isUpdating = ext.id in transient.updatingIds,
                isBusy = ext.id in transient.installingIds || ext.id in transient.updatingIds,
                settingsSchema = settingsUi,
                actions = allActions,
                accentHex = accentFor(ext.id),
            )
        }

        val availableItems = catalogById.values.map { (repo, entry) ->
            val inst = installedById[entry.id] ?: installedByName[entry.id]
            val hasUpdate = inst != null && isNewerVersion(entry.version, inst.version)
            MornyeCatalogueUiItem(
                id = "${repo.id}::${entry.id}",
                name = entry.label,
                version = entry.version,
                description = entry.description,
                iconUrl = entry.iconUrl,
                repositoryName = repo.name.ifBlank { "Mornye" },
                isInstalled = inst != null,
                installedVersion = inst?.version,
                hasUpdate = hasUpdate,
                isInstalling = entry.id in transient.installingIds || entry.id in transient.updatingIds,
                accentHex = accentFor(entry.id),
            )
        }

        val repoItems = repos.map { repo ->
            MornyeRepositoryUiItem(
                url = repo.url,
                name = repo.name.ifBlank { if (repo.builtIn) "Mornye" else "Repository" },
                extensionCount = repo.entries.size,
                isBuiltIn = repo.builtIn,
                lastError = repo.lastError,
            )
        }

        MornyeExtensionsUiState(
            installed = installedItems,
            available = availableItems,
            repositories = repoItems,
            isRefreshing = transient.isRefreshing,
            isImportingFile = transient.isImportingFile,
            repoInputError = transient.repoInputError,
            bannerMessage = transient.bannerMessage,
        )
    }.stateIn(scope, SharingStarted.Eagerly, MornyeExtensionsUiState())

    fun refreshCatalogIfEmpty() {
        val current = MornyeRepositoryManager.repositories.value
        val hasAnyEntries = current.any { it.entries.isNotEmpty() }
        if (!hasAnyEntries && !_isRefreshing.value) {
            refreshCatalog()
        }
    }

    fun refreshCatalog() {
        if (_isRefreshing.value) return
        scope.launch {
            _isRefreshing.value = true
            _repoInputError.value = null
            MornyeRepositoryManager.refreshAll()
            _isRefreshing.value = false
        }
    }

    fun toggleExtension(id: String, enabled: Boolean) {
        MornyeExtensionManager.setEnabled(id, enabled)
    }

    fun movePlayOrder(fromIndex: Int, toIndex: Int) {
        val current = MornyeExtensionManager.playOrder.value
        val targetId = current.getOrNull(fromIndex) ?: return
        MornyeExtensionManager.movePlayOrder(targetId, toIndex)
    }

    fun clearLinkError() {
        _linkError.value = null
    }

    fun addFromLink(rawUrl: String, context: Context) {
        val url = rawUrl.trim()
        if (url.isBlank() || _isInstallingLink.value) return
        scope.launch {
            _isInstallingLink.value = true
            _linkError.value = null
            val looksLikePackage = url.substringBefore('?').endsWith(".sflx", ignoreCase = true) ||
                url.substringBefore('?').endsWith(".zip", ignoreCase = true)
            if (looksLikePackage) {
                val res = MornyeExtensionManager.installFromUrl(url)
                _isInstallingLink.value = false
                res.fold(
                    onSuccess = { ext ->
                        showBanner("Installed ${ext.displayName} v${ext.version}.")
                        showToast(context, "Installed ${ext.displayName}.")
                    },
                    onFailure = { err ->
                        _linkError.value = err.message ?: "Could not install extension from link."
                    },
                )
            } else {
                val res = MornyeRepositoryManager.addRepository(url)
                _isInstallingLink.value = false
                res.fold(
                    onSuccess = { repo ->
                        showBanner("Added repository ${repo.name} (${repo.entries.size} extensions).")
                        showToast(context, "Added ${repo.name}.")
                    },
                    onFailure = { err ->
                        // Fallback: maybe URL serves a direct .sflx package without extension in path
                        _isInstallingLink.value = true
                        val pkgFallback = MornyeExtensionManager.installFromUrl(url)
                        _isInstallingLink.value = false
                        pkgFallback.fold(
                            onSuccess = { ext ->
                                _linkError.value = null
                                showBanner("Installed ${ext.displayName} v${ext.version}.")
                                showToast(context, "Installed ${ext.displayName}.")
                            },
                            onFailure = {
                                _linkError.value = err.message ?: "Could not load repository or package link."
                            },
                        )
                    },
                )
            }
        }
    }

    fun installFromCatalogue(item: MornyeCatalogueUiItem, context: Context) {
        val parts = item.id.split("::", limit = 2)
        val repoId = parts.getOrNull(0) ?: return
        val extId = parts.getOrNull(1) ?: return
        if (extId in _installingCatalogIds.value) return
        scope.launch {
            _installingCatalogIds.value = _installingCatalogIds.value + extId
            val res = MornyeExtensionManager.installFromCatalogue(repoId, extId)
            _installingCatalogIds.value = _installingCatalogIds.value - extId
            res.fold(
                onSuccess = { ext ->
                    showBanner("Installed ${ext.displayName} v${ext.version}.")
                    showToast(context, "Installed ${ext.displayName}.")
                },
                onFailure = { err ->
                    showToast(context, err.message ?: "Failed to install ${item.name}.")
                },
            )
        }
    }

    fun importFromUri(uri: Uri, context: Context) {
        if (_isImportingFile.value) return
        scope.launch {
            _isImportingFile.value = true
            val res = MornyeExtensionManager.installFromUri(uri)
            _isImportingFile.value = false
            res.fold(
                onSuccess = { ext ->
                    showBanner("Imported ${ext.displayName} v${ext.version}.")
                    showToast(context, "Installed ${ext.displayName}.")
                },
                onFailure = { err ->
                    showToast(context, err.message ?: "Could not import .sflx package.")
                },
            )
        }
    }

    fun updateExtension(id: String, context: Context) {
        if (id in _updatingIds.value) return
        val match = MornyeRepositoryManager.allCatalogEntries()
            .firstOrNull { (_, entry) -> entry.id == id }
        if (match == null) {
            showToast(context, "No update available in configured repositories.")
            return
        }
        val (repo, entry) = match
        scope.launch {
            _updatingIds.value = _updatingIds.value + id
            val res = MornyeExtensionManager.installFromCatalogue(repo.id, entry.id)
            _updatingIds.value = _updatingIds.value - id
            res.fold(
                onSuccess = { ext ->
                    showBanner("Updated ${ext.displayName} to v${ext.version}.")
                    showToast(context, "Updated ${ext.displayName}.")
                },
                onFailure = { err ->
                    showToast(context, err.message ?: "Update failed.")
                },
            )
        }
    }

    fun removeExtension(id: String, context: Context) {
        MornyeExtensionManager.remove(id)
        showToast(context, "Extension removed.")
    }

    fun saveSettings(id: String, values: Map<String, String>, context: Context) {
        MornyeExtensionManager.saveSettings(id, values)
        showToast(context, "Settings saved.")
    }

    fun runAction(extId: String, actionId: String, context: Context) {
        val key = "$extId:$actionId"
        if (key in _busyActions.value) return
        scope.launch {
            _busyActions.value = _busyActions.value + key
            val res = MornyeExtensionManager.runAction(extId, actionId)
            _busyActions.value = _busyActions.value - key
            res.fold(
                onSuccess = { msg ->
                    if (msg != null && msg.startsWith("OPEN_AUTH:")) {
                        val url = msg.removePrefix("OPEN_AUTH:")
                        if (url.startsWith("https://", ignoreCase = true)) {
                            _verifyTarget.value = extId to url
                        } else {
                            showToast(context, "Unsupported auth URL.")
                        }
                    } else if (!msg.isNullOrBlank()) {
                        showToast(context, msg)
                    } else {
                        showToast(context, "Done.")
                    }
                },
                onFailure = { err ->
                    showToast(context, err.message ?: "Action failed.")
                },
            )
        }
    }

    fun startVerification(id: String, context: Context) {
        scope.launch {
            when (val start = MornyeExtensionManager.beginVerification(id)) {
                is MornyeExtensionManager.VerifyStart.Ready -> {
                    showToast(context, "Verified.")
                    showBanner("Verified.")
                }
                is MornyeExtensionManager.VerifyStart.Page -> {
                    _verifyTarget.value = id to start.url
                }
                is MornyeExtensionManager.VerifyStart.Refused -> {
                    showToast(context, "Verification URL must use HTTPS.")
                }
                is MornyeExtensionManager.VerifyStart.Failed -> {
                    showToast(context, start.reason)
                }
            }
        }
    }

    fun isVerifyCallback(id: String, url: String): Boolean =
        MornyeExtensionManager.isVerifyCallback(id, url)

    fun completeVerification(
        id: String,
        callbackUrl: String?,
        capturedCookies: Map<String, String>,
        context: Context,
    ) {
        _verifyTarget.value = null
        scope.launch {
            val res = MornyeExtensionManager.completeVerification(id, callbackUrl, capturedCookies)
            val verified = res.getOrDefault(false)
            if (verified) {
                showBanner("Verified.")
                showToast(context, "Verified.")
            } else {
                res.exceptionOrNull()?.message?.let { msg ->
                    showToast(context, msg)
                }
            }
        }
    }

    fun dismissVerification() {
        _verifyTarget.value = null
    }

    fun signOut(id: String, context: Context) {
        MornyeExtensionManager.signOut(id)
        showToast(context, "Signed out.")
    }

    fun addRepository(url: String, context: Context) {
        scope.launch {
            _repoInputError.value = null
            val res = MornyeRepositoryManager.addRepository(url)
            res.fold(
                onSuccess = { repo ->
                    showBanner("Added ${repo.name} (${repo.entries.size} extensions).")
                    showToast(context, "Repository added.")
                },
                onFailure = { err ->
                    _repoInputError.value = err.message ?: "Could not add repository."
                },
            )
        }
    }

    fun removeRepository(url: String) {
        val repo = MornyeRepositoryManager.repositories.value.firstOrNull { it.url == url } ?: return
        MornyeRepositoryManager.removeRepository(repo.id)
    }

    private fun resolveStatus(ext: MornyeInstalledExtension): Pair<MornyeExtensionStatus, String> {
        if (!ext.enabled) return MornyeExtensionStatus.Disabled to "Disabled"
        if (ext.access.ready) return MornyeExtensionStatus.Ready to "Ready"
        return when (ext.access.kind) {
            MornyeAccessKind.LOGIN -> MornyeExtensionStatus.NeedsSignIn to "Needs sign in"
            MornyeAccessKind.SETTINGS -> MornyeExtensionStatus.NeedsSignIn to "Setup needed"
            MornyeAccessKind.VERIFICATION -> MornyeExtensionStatus.NeedsVerifying to "Needs verifying"
            MornyeAccessKind.NONE -> MornyeExtensionStatus.Ready to "Ready"
        }
    }

    private fun showBanner(message: String) {
        _bannerMessage.value = message
        mainHandler.postDelayed({
            if (_bannerMessage.value == message) {
                _bannerMessage.value = null
            }
        }, 4_000L)
    }

    private fun showToast(context: Context, message: String) {
        mainHandler.post {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun isNewerVersion(candidate: String, installed: String): Boolean {
        val cParts = candidate.trim().removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        val iParts = installed.trim().removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        val count = maxOf(cParts.size, iParts.size)
        for (idx in 0 until count) {
            val c = cParts.getOrElse(idx) { 0 }
            val i = iParts.getOrElse(idx) { 0 }
            if (c != i) return c > i
        }
        return false
    }

    private fun accentFor(id: String): Long {
        val lower = id.lowercase(Locale.ROOT)
        return when {
            "qobuz" in lower -> 0xFF3B82F6
            "tidal" in lower -> 0xFF22D3EE
            "deezer" in lower -> 0xFFA855F7
            "apple" in lower -> 0xFFFB7185
            "amazon" in lower -> 0xFF38BDF8
            "soundcloud" in lower -> 0xFFF97316
            "beatport" in lower -> 0xFF10B981
            "youtube" in lower -> 0xFFEF4444
            "jellyfin" in lower -> 0xFF818CF8
            "spotify" in lower -> 0xFF22C55E
            else -> 0xFF7B61FF
        }
    }
}
