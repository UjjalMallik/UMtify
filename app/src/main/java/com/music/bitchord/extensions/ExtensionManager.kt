/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon), GPL-3.0.
 */
package com.music.bitchord.extensions

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
data class InstalledExtension(
    val id: String,
    val manifest: Manifest,
    val grantedKeys: Set<String>,
    val audioEnabled: Boolean = true,
    val downloadEnabled: Boolean = true,
    /** Master switch for every hook, not just audio/download. Older stored entries decode as enabled. */
    val enabled: Boolean = true,
    val order: Int = 0,
    val sha256: String = "",
    val sourceUrl: String? = null,
    /** Repository slug (`owner/name`, `gitlab:…`, `codeberg:…`) when installed from discovery. */
    val originRepo: String? = null,
    val installedAtMs: Long = System.currentTimeMillis(),
) {
    val hasAudioSource: Boolean get() = manifest.declares(Action.AUDIO_SOURCE)
    val hasDownloadSource: Boolean get() = manifest.declares(Action.DOWNLOAD_SOURCE)
    val hasLyrics: Boolean get() = manifest.declares(Action.LYRICS_PROVIDE)
    val hasRomanize: Boolean get() = manifest.declares(Action.LYRICS_ROMANIZE)

    /** Whether the sandbox may run at all; audio/download keep their own sub-toggles. */
    val isAnyEnabled: Boolean get() = enabled
}

data class PendingExtensionInstall(
    val pkg: ExtensionPackage,
    val sourceUrl: String? = null,
    val replacesExisting: Boolean = false,
    val originRepo: String? = null,
) {
    /** Actions this package needs that UMtify cannot run yet (P1), for an honest install prompt. */
    val unportedActions: List<Action> get() = pkg.manifest.actionSet().filter { it in UNPORTED_ACTIONS }

    companion object {
        // Playback events/control and the home/menu/player/trackinfo
        // blocks are wired (Patch B) and no longer badged. What
        // remains genuinely unported: search results, webview pages,
        // ui.style and attestation.
        val UNPORTED_ACTIONS: Set<Action> = setOf(
            Action.SEARCH_PROVIDE, Action.WEBVIEW_PAGE,
            Action.UI_STYLE, Action.ATTEST,
        )
    }
}

/**
 * Manages third-party Orpheon-compatible sandboxed extensions:
 *  - Installs from local `.zip` files or URLs into app-private storage (`filesDir/extensions/<id>/`).
 *  - Persists metadata, granted permissions, order, and audio/download ON/OFF toggles.
 *  - Lazily starts and reuses [ExtensionRuntime] instances and closes disabled/uninstalled ones.
 */
object ExtensionManager {
    private const val TAG = "ExtensionManager"
    private const val PREFS_NAME = "umtify_extensions"
    private const val PREFS_PLAIN = "umtify_extensions_plain"
    private const val KEY_INSTALLED = "installed_extensions"
    private const val KEY_UNINSTALLED_BUNDLED = "uninstalled_bundled_extensions"
    private const val KEY_REPOSITORIES = "extension_repositories"
    private const val KEY_AUTH_STATES = "extension_auth_states"
    private const val SECRET_PREFIX = "ext_secret:"
    private const val MAX_INDEX_BYTES = 1024 * 1024

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var rootDir: File

    private val _installed = MutableStateFlow<List<InstalledExtension>>(emptyList())
    val installed: StateFlow<List<InstalledExtension>> = _installed.asStateFlow()
    private val uninstalledBundledIds = ConcurrentHashMap.newKeySet<String>()

    private val _authStates =
        MutableStateFlow<Map<String, ExtensionAuthState>>(emptyMap())
    /** Persisted verified/session state per extension id. */
    val authStates: StateFlow<Map<String, ExtensionAuthState>> =
        _authStates.asStateFlow()

    private val authRegistry = ExtensionAuthRegistry()
    private val _pendingAuth = MutableStateFlow<PendingAuth?>(null)
    /** The sign-in page the UI overlay should show, if any. */
    val pendingAuth: StateFlow<PendingAuth?> = _pendingAuth.asStateFlow()

    private val runtimes = ConcurrentHashMap<String, ExtensionRuntime>()
    private val storages = ConcurrentHashMap<String, FileStorage>()
    private val settingsStores = ConcurrentHashMap<String, FileStorage>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** This UMtify's versionName, for `minAppVersion`; set in [init]. */
    @Volatile var appVersion: String = "1.0"
        private set

    private val _repositories = MutableStateFlow<List<String>>(emptyList())
    /** User-added repository index URLs, in the order added (official index is added by [ExtensionStore]). */
    val repositories: StateFlow<List<String>> = _repositories.asStateFlow()
    /**
     * One start lock per extension id. The single global lock this
     * replaces held across script read + compile + load for ALL
     * extensions, so one slow first start (up to the compile/load
     * budgets) blocked every other extension's first query despite
     * parallel dispatch. Lock ordering: at most one per-extension
     * lock is ever held, and no other lock is taken inside it
     * (closeRuntime is lock-free), so there is no ordering to
     * deadlock on.
     */
    private val runtimeLocks = ConcurrentHashMap<String, Any>()

    /** Fault quarantine per extension id — see [RuntimeQuarantine]. */
    private val quarantine =
        ConcurrentHashMap<String, RuntimeQuarantine.Record>()

    /** Why the last start attempt for an id failed, for diagnostics. */
    private val startErrors = ConcurrentHashMap<String, String>()

    private val _lyricsDiagnostics =
        MutableStateFlow<List<LyricsDiagnostic>>(emptyList())

    /**
     * Per-extension lyrics-hook outcomes from the most recent
     * lyrics query, timestamped. Lyrics failures used to be
     * log-only; the extension detail sheet renders the fresh
     * outcome for that extension (clearable), instead of a stale
     * line above both Store tabs indefinitely.
     */
    val lyricsDiagnostics: StateFlow<List<LyricsDiagnostic>> =
        _lyricsDiagnostics.asStateFlow()

    /** Clears one extension's lyrics diagnostic from the detail sheet. */
    fun clearLyricsDiagnostic(extensionId: String) {
        _lyricsDiagnostics.value =
            LyricsDiagnostic.cleared(_lyricsDiagnostics.value, extensionId)
    }

    private val _health =
        MutableStateFlow<Map<String, ExtensionHealth>>(emptyMap())

    /** Per-extension last error / quarantine state for the detail sheet. */
    val health: StateFlow<Map<String, ExtensionHealth>> =
        _health.asStateFlow()

    /** Recomputes one extension's health (detail sheet entry). */
    fun refreshHealth(id: String) {
        val record = quarantine[id]
        val snapshot = ExtensionHealth.of(
            quarantineReason = record?.reason,
            retryAtMs = record?.retryAtMs ?: 0L,
            startError = startErrors[id],
            runtimeError = runtimes[id]?.lastError ?: runtimes[id]?.faulted,
            nowMs = System.currentTimeMillis(),
        )
        _health.value = _health.value + (id to snapshot)
    }

    private val mediaHttp = ExtensionMediaHttp(log = { Log.d(TAG, it) })

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        rootDir = File(appContext.filesDir, "extensions").apply { mkdirs() }
        prefs = EncryptedPrefs.open(appContext, PREFS_NAME, PREFS_PLAIN)
        uninstalledBundledIds.clear()
        prefs.getStringSet(KEY_UNINSTALLED_BUNDLED, null)?.let { uninstalledBundledIds.addAll(it) }
        appVersion = com.music.bitchord.BuildConfig.VERSION_NAME.takeIf { it.isNotBlank() } ?: "1.0"
        _repositories.value = prefs.getString(KEY_REPOSITORIES, null)?.let { raw ->
            runCatching { ExtJson.decodeFromString(ListSerializer(String.serializer()), raw) }.getOrDefault(emptyList())
        }.orEmpty()
        val stored = prefs.getString(KEY_INSTALLED, null)?.let(::decodeStored) ?: emptyList()
        val valid = stored.filter { ext ->
            val dir = extensionDir(ext.id)
            File(dir, ext.manifest.main).isFile
        }.sortedBy { it.order }
        _installed.value = valid
        _authStates.value =
            ExtensionAuth.decodeStates(prefs.getString(KEY_AUTH_STATES, null))
    }

    private fun extensionDir(id: String): File = File(rootDir, id.replace(Regex("[^a-zA-Z0-9._-]"), "_"))

    private fun decodeStored(raw: String): List<InstalledExtension> =
        runCatching { ExtJson.decodeFromString(ListSerializer(InstalledExtension.serializer()), raw) }
            .getOrDefault(emptyList())

    private fun persist(list: List<InstalledExtension>) {
        val sorted = list.mapIndexed { idx, item -> item.copy(order = idx) }
        _installed.value = sorted
        if (::prefs.isInitialized) {
            prefs.edit()
                .putString(KEY_INSTALLED, ExtJson.encodeToString(ListSerializer(InstalledExtension.serializer()), sorted))
                .apply()
        }
    }

    /** Downloads and parses an extension `.zip` from [url] without installing yet, so UI can prompt permissions. */
    suspend fun prepareFromUrl(rawUrl: String): Result<PendingExtensionInstall> = withContext(Dispatchers.IO) {
        runCatching {
            val url = rawUrl.trim()
            requireInstallUrl(url)
            val bytes = downloadPackageBytes(url)
            val pkg = ExtensionPackage.read(bytes)
            checkInstallable(pkg.manifest)
            val existing = _installed.value.any { it.id == pkg.manifest.id }
            PendingExtensionInstall(pkg = pkg, sourceUrl = url, replacesExisting = existing)
        }
    }

    /** Reads and parses an extension `.zip` from a local [Uri] without installing yet. */
    suspend fun prepareFromUri(uri: Uri): Result<PendingExtensionInstall> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > ExtensionPackage.MAX_ZIP) {
                        throw ExtensionException("Package larger than ${ExtensionPackage.MAX_ZIP / 1024 / 1024} MB")
                    }
                }
                out.toByteArray()
            } ?: throw ExtensionException("Could not open selected file")
            val pkg = ExtensionPackage.read(bytes)
            checkInstallable(pkg.manifest)
            val existing = _installed.value.any { it.id == pkg.manifest.id }
            PendingExtensionInstall(pkg = pkg, sourceUrl = null, replacesExisting = existing)
        }
    }

    /** Remote installs are https-only, except plain http to this device itself (local testing). */
    fun requireInstallUrl(url: String) {
        val uri = runCatching { java.net.URI(url) }.getOrNull()
            ?: throw ExtensionException("Enter an https:// extension .zip URL")
        val host = uri.host?.lowercase()
        val loopback = host == "localhost" || host == "127.0.0.1" || host == "::1"
        require(uri.scheme.equals("https", true) || (uri.scheme.equals("http", true) && loopback)) {
            "Extension URLs must use https:// (plain http is only allowed to localhost)"
        }
    }

    /**
     * Install gate: only an unsupported extension API blocks. Community
     * `minAppVersion` values are Myspoti/Orpheon numbers and must not
     * false-block against UMtify versioning; they surface as the
     * non-blocking [minAppVersionWarning] in the install prompt instead.
     */
    fun checkInstallable(manifest: Manifest) {
        if (manifest.apiVersion < 1 || manifest.apiVersion > API_VERSION) {
            throw ExtensionException(
                "\"${manifest.name}\" needs extension API ${manifest.apiVersion} (this UMtify supports $API_VERSION)",
            )
        }
    }

    /** Warning shown (never enforced) when a manifest declares a newer-looking minimum. */
    fun minAppVersionWarning(manifest: Manifest): String? =
        if (AppVersion.atLeast(appVersion, manifest.minAppVersion)) null
        else "Declares minAppVersion ${manifest.minAppVersion} (a Myspoti/Orpheon number); installing anyway on UMtify $appVersion."

    internal fun downloadBytes(url: String, maxBytes: Int, callTimeoutMs: Int = 30_000): ByteArray {
        requireInstallUrl(url)
        mediaHttp.open(
            url = url,
            fixed = mapOf("User-Agent" to "UMtify-ExtensionInstaller/1.0"),
            timeoutMs = 20_000,
            callTimeoutMs = callTimeoutMs,
        ).use { opened ->
            if (opened.response.code !in 200..299) {
                throw ExtensionException("Download failed: HTTP ${opened.response.code}")
            }
            val out = ByteArrayOutputStream()
            opened.response.body.source().let { src ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) {
                        throw ExtensionException("Download larger than ${maxBytes / 1024 / 1024} MB")
                    }
                }
            }
            return out.toByteArray()
        }
    }

    private fun downloadPackageBytes(url: String): ByteArray =
        downloadBytes(url, ExtensionPackage.MAX_ZIP, callTimeoutMs = 120_000)

    /**
     * Completes installation after the user explicitly approves all
     * requested permissions. File writes and prefs encoding run on
     * [Dispatchers.IO], never on the caller's (Main) thread.
     */
    suspend fun confirmInstall(pending: PendingExtensionInstall): InstalledExtension =
        withContext(Dispatchers.IO) { confirmInstallBlocking(pending) }

    /** Blocking core of [confirmInstall]; seeding already runs off Main. */
    private fun confirmInstallBlocking(pending: PendingExtensionInstall): InstalledExtension {
        val pkg = pending.pkg
        val id = pkg.manifest.id
        // A replaced package must not inherit a pending sign-in page.
        authRegistry.forget(id)
        if (_pendingAuth.value?.extensionId == id) _pendingAuth.value = null
        closeRuntime(id)
        // Reinstall/update is a quarantine recovery event: the new
        // package gets a clean start attempt.
        quarantine.remove(id)
        startErrors.remove(id)
        refreshHealth(id)

        val dir = extensionDir(id).apply { mkdirs() }
        File(dir, "manifest.json").writeText(ExtJson.encodeToString(Manifest.serializer(), pkg.manifest))
        File(dir, pkg.manifest.main).writeText(pkg.script)
        pkg.icon?.let { File(dir, "icon.png").writeBytes(it) }

        val granted = pkg.manifest.asks().map { it.key }.toSet()
        val current = _installed.value.toMutableList()
        val existingIdx = current.indexOfFirst { it.id == id }
        val previous = current.getOrNull(existingIdx)
        val entry = InstalledExtension(
            id = id,
            manifest = pkg.manifest,
            grantedKeys = granted,
            audioEnabled = previous?.audioEnabled ?: pkg.manifest.declares(Action.AUDIO_SOURCE),
            downloadEnabled = previous?.downloadEnabled ?: pkg.manifest.declares(Action.DOWNLOAD_SOURCE),
            enabled = previous?.enabled ?: true,
            order = previous?.order ?: current.size,
            sha256 = pkg.sha256,
            sourceUrl = pending.sourceUrl ?: previous?.sourceUrl,
            originRepo = pending.originRepo ?: previous?.originRepo,
        )
        if (existingIdx >= 0) current[existingIdx] = entry else current.add(entry)
        if (uninstalledBundledIds.remove(id) && ::prefs.isInitialized) {
            prefs.edit().putStringSet(KEY_UNINSTALLED_BUNDLED, uninstalledBundledIds.toSet()).apply()
        }
        persist(current)
        if (entry.enabled) startEventExtension(entry)
        return entry
    }

    /**
     * One-time / version-aware seeding of pre-packaged `.zip` extensions from `assets/extensions/`.
     * Safe to call off the main thread during app startup.
     */
    fun seedBundledExtensionsIfNeeded() {
        if (!::appContext.isInitialized) return
        // Warm the curated catalog here (background startup) so Store entry
        // reads the cache instead of parsing assets on the Main thread.
        curatedCatalog()
        val assetFiles = runCatching { appContext.assets.list("extensions") }.getOrNull() ?: return
        for (fileName in assetFiles) {
            if (!fileName.endsWith(".zip", ignoreCase = true)) continue
            runCatching {
                val bytes = appContext.assets.open("extensions/$fileName").use { it.readBytes() }
                val pkg = ExtensionPackage.read(bytes)
                val id = pkg.manifest.id
                if (id !in BUNDLED_SEED_IDS) return@runCatching
                if (id in uninstalledBundledIds) return@runCatching
                val existing = _installed.value.firstOrNull { it.id == id }
                val shouldInstall = when {
                    existing == null -> true
                    existing.sha256 != pkg.sha256 && compareVersions(pkg.manifest.version, existing.manifest.version) > 0 -> true
                    else -> false
                }
                if (shouldInstall) {
                    val prevAudio = existing?.audioEnabled
                    val prevDownload = existing?.downloadEnabled
                    val installed = confirmInstallBlocking(
                        PendingExtensionInstall(
                            pkg = pkg,
                            sourceUrl = null,
                            replacesExisting = existing != null,
                        )
                    )
                    if (existing != null) {
                        val updated = _installed.value.map { ext ->
                            if (ext.id == installed.id) {
                                ext.copy(
                                    audioEnabled = prevAudio ?: ext.audioEnabled,
                                    downloadEnabled = prevDownload ?: ext.downloadEnabled,
                                )
                            } else ext
                        }
                        persist(updated)
                    }
                    Log.d(TAG, "Seeded bundled extension $id (${pkg.manifest.version}) from $fileName")
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to seed bundled extension $fileName: ${err.message}")
            }
        }
    }

    /**
     * The explicit first-run seed list: exactly these bundled packages
     * auto-install — the two that reliably return lossless. FLAC Bridge
     * Multi ships unseeded; installing it from the Store and tapping
     * Verify opens its website verification inside UMtify.
     * SoundCloud for Scadify was removed 2026-12-23: its search hook is
     * unported and its audio/download hooks duplicate the built-in
     * SoundCloud source. Anything else in `assets/extensions/` is
     * ignored here, and a copy already installed (seeded or by hand)
     * is a normal install that persists across restarts.
     */
    internal val BUNDLED_SEED_IDS: Set<String> = setOf(
        "io.github.you.qobuz",
        "audio.lossless.flac",
    )

    @Volatile private var curatedCache: CuratedCatalog? = null

    /** Curated catalog from assets; tiny and local, safe for the first frame. */
    fun curatedCatalog(): CuratedCatalog {
        curatedCache?.let { return it }
        val loaded = runCatching {
            val text = appContext.assets.open("extensions/${CuratedCatalog.ASSET_NAME}")
                .use { it.readBytes().decodeToString() }
            CuratedCatalog.parse(text)
        }.getOrDefault(CuratedCatalog())
        curatedCache = loaded
        return loaded
    }

    /** Prepares a curated bundled zip for the normal permission prompt. */
    suspend fun prepareFromBundled(entry: CuratedCatalog.Entry): Result<PendingExtensionInstall> =
        withContext(Dispatchers.IO) {
            runCatching {
                val asset = entry.bundledAsset
                    ?: throw ExtensionException("\"${entry.name}\" is not bundled with UMtify")
                val bytes = appContext.assets.open("extensions/$asset").use { it.readBytes() }
                val pkg = ExtensionPackage.read(bytes)
                if (entry.id != null) {
                    require(pkg.manifest.id == entry.id) {
                        "Bundled package id ${pkg.manifest.id} does not match catalog entry ${entry.id}"
                    }
                }
                checkInstallable(pkg.manifest)
                PendingExtensionInstall(
                    pkg = pkg,
                    sourceUrl = null,
                    replacesExisting = _installed.value.any { it.id == pkg.manifest.id },
                )
            }
        }

    /**
     * Package check for a curated entry against what UMtify actually has:
     * the bundled package's manifest for shipped entries, the installed
     * copy otherwise. This is not sign-in verification — that is
     * [verifyExtension], which presses the extension's own declared
     * verify button. Local only; network checks are Browse Community /
     * Check for updates.
     */
    suspend fun verifyCurated(entry: CuratedCatalog.Entry): Result<PackageCheck> =
        withContext(Dispatchers.IO) {
            runCatching {
                val asset = entry.bundledAsset
                if (asset != null) {
                    val bytes = appContext.assets.open("extensions/$asset").use { it.readBytes() }
                    val manifest = ExtensionPackage.read(bytes).manifest
                    if ((entry.id != null && manifest.id != entry.id) ||
                        manifest.version != entry.version
                    ) {
                        PackageCheck.Mismatch(entry.version, manifest.version)
                    } else {
                        PackageCheck.BundledOk(manifest.version)
                    }
                } else {
                    val installedCopy = entry.id?.let { id -> _installed.value.firstOrNull { it.id == id } }
                        ?: _installed.value.firstOrNull { it.manifest.name.equals(entry.name, true) }
                    if (installedCopy != null) {
                        PackageCheck.Installed(
                            installedCopy.manifest.version, entry.version,
                        )
                    } else {
                        PackageCheck.NotBundled
                    }
                }
            }
        }

    private fun compareVersions(a: String, b: String): Int {
        val partsA = a.trim().split('.').map { it.toIntOrNull() ?: 0 }
        val partsB = b.trim().split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val va = partsA.getOrElse(i) { 0 }
            val vb = partsB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    /** Master switch: off stops the sandbox and every hook; on lets it start on next use. */
    fun setEnabled(id: String, enabled: Boolean) {
        persist(_installed.value.map { ext -> if (ext.id == id) ext.copy(enabled = enabled) else ext })
        if (!enabled) {
            authRegistry.forget(id)
            if (_pendingAuth.value?.extensionId == id) _pendingAuth.value = null
            closeRuntime(id)
        } else {
            // Toggling back on is a quarantine recovery event.
            quarantine.remove(id)
            startErrors.remove(id)
            refreshHealth(id)
            // An event/block extension must be listening before the
            // next track starts, not started lazily by a query that
            // for it may never come.
            _installed.value.firstOrNull { it.id == id }?.let(::startEventExtension)
        }
    }

    fun setAudioEnabled(id: String, enabled: Boolean) {
        if (enabled) {
            quarantine.remove(id)
            startErrors.remove(id)
            refreshHealth(id)
        }
        val updated = _installed.value.map { ext ->
            if (ext.id == id) ext.copy(audioEnabled = enabled) else ext
        }
        persist(updated)
        val target = updated.firstOrNull { it.id == id }
        if (target == null || !target.isAnyEnabled) {
            closeRuntime(id)
        }
    }

    fun setDownloadEnabled(id: String, enabled: Boolean) {
        if (enabled) {
            quarantine.remove(id)
            startErrors.remove(id)
            refreshHealth(id)
        }
        val updated = _installed.value.map { ext ->
            if (ext.id == id) ext.copy(downloadEnabled = enabled) else ext
        }
        persist(updated)
        val target = updated.firstOrNull { it.id == id }
        if (target == null || !target.isAnyEnabled) {
            closeRuntime(id)
        }
    }

    fun reorder(orderedIds: List<String>) {
        val byId = _installed.value.associateBy { it.id }
        val reordered = orderedIds.mapNotNull { byId[it] }
        val missing = _installed.value.filter { it.id !in orderedIds.toSet() }
        persist(reordered + missing)
    }

    /** Removes an extension; recursive delete and prefs work run on [Dispatchers.IO]. */
    suspend fun uninstall(id: String) = withContext(Dispatchers.IO) { uninstallBlocking(id) }

    private fun uninstallBlocking(id: String) {
        authRegistry.forget(id)
        if (_pendingAuth.value?.extensionId == id) _pendingAuth.value = null
        updateAuthState(id) { null }
        deleteAuthProfile(id)
        closeRuntime(id)
        quarantine.remove(id)
        startErrors.remove(id)
        _health.value = _health.value - id
        clearLyricsDiagnostic(id)
        runtimeLocks.remove(id)
        storages.remove(id)
        settingsStores.remove(id)
        if (::prefs.isInitialized) {
            val editor = prefs.edit()
            _installed.value.firstOrNull { it.id == id }?.manifest?.settings?.forEach { s ->
                editor.remove(SECRET_PREFIX + id + ":" + s.key)
                editor.remove(SECRET_PREFIX + id + ":" + Setting.cellKey(s.key))
            }
            editor.apply()
        }
        runCatching { extensionDir(id).deleteRecursively() }
        uninstalledBundledIds.add(id)
        if (::prefs.isInitialized) {
            prefs.edit().putStringSet(KEY_UNINSTALLED_BUNDLED, uninstalledBundledIds.toSet()).apply()
        }
        persist(_installed.value.filterNot { it.id == id })
    }

    fun activeAudioExtensions(): List<InstalledExtension> =
        _installed.value.filter { it.enabled && it.hasAudioSource && it.audioEnabled }

    fun activeDownloadExtensions(): List<InstalledExtension> =
        _installed.value.filter { it.enabled && it.hasDownloadSource && it.downloadEnabled }

    fun activeLyricsExtensions(): List<InstalledExtension> =
        _installed.value.filter { it.enabled && it.hasLyrics }

    fun activeRomanizeExtensions(): List<InstalledExtension> =
        _installed.value.filter { it.enabled && it.hasRomanize }

    /**
     * Extensions the listener enabled for streaming (Group 1), whichever
     * hooks they declare. Playback queries both hooks of these: an
     * extension whose `audio.source` answer is lossy or empty while its
     * `download.source` answer is the FLAC the download picker lists is
     * one enabled source, and playback must not be blind to half of it.
     * An extension enabled only for downloads is not in this list and
     * is never queried for playback.
     */
    fun streamingEnabledExtensions(): List<InstalledExtension> =
        _installed.value.filter {
            it.enabled && it.audioEnabled && (it.hasAudioSource || it.hasDownloadSource)
        }

    /**
     * The diagnostic for an extension whose runtime is unavailable
     * (quarantined or failed to start), or null. Query outcomes
     * surface this instead of a generic "failed to start".
     */
    internal fun runtimeUnavailableReason(id: String): String? =
        RuntimeQuarantine.diagnostic(quarantine[id], System.currentTimeMillis())
            ?: startErrors[id]

    private fun recordFault(id: String, reason: String) {
        val record = RuntimeQuarantine.onFault(
            quarantine[id], reason, System.currentTimeMillis(),
        )
        quarantine[id] = record
        startErrors[id] = RuntimeQuarantine.diagnostic(
            record, System.currentTimeMillis(),
        ) ?: reason
        refreshHealth(id)
        Log.w(TAG, "Extension $id faulted (${record.consecutiveFaults}x): $reason")
    }

    private fun getOrStartRuntime(ext: InstalledExtension): ExtensionRuntime? {
        if (!ext.isAnyEnabled) return null
        runtimes[ext.id]?.let { existing ->
            if (!existing.closed && existing.faulted == null) return existing
            // A faulted runtime is quarantined with backoff instead
            // of being silently restarted (recompiled and re-crashed)
            // on the next query. Only the thread that actually
            // removes it records the fault, so racing queries do
            // not double-count one crash.
            if (runtimes.remove(ext.id, existing)) {
                existing.faulted?.let { recordFault(ext.id, it) }
                runCatching { existing.close() }
            }
        }
        if (RuntimeQuarantine.isQuarantined(
                quarantine[ext.id], System.currentTimeMillis(),
            )
        ) {
            return null
        }
        // Per-extension lock: this extension's compile/load never
        // blocks another extension's first start.
        val lock = runtimeLocks.computeIfAbsent(ext.id) { Any() }
        synchronized(lock) {
            runtimes[ext.id]?.let { existing ->
                if (!existing.closed && existing.faulted == null) return existing
                if (runtimes.remove(ext.id, existing)) {
                    existing.faulted?.let { recordFault(ext.id, it) }
                    runCatching { existing.close() }
                }
            }
            if (RuntimeQuarantine.isQuarantined(
                    quarantine[ext.id], System.currentTimeMillis(),
                )
            ) {
                return null
            }
            val scriptFile = File(extensionDir(ext.id), ext.manifest.main)
            if (!scriptFile.isFile) {
                startErrors[ext.id] = "extension script file is missing"
                refreshHealth(ext.id)
                return null
            }
            val script = runCatching { scriptFile.readText() }.getOrNull()
                ?: run {
                    startErrors[ext.id] = "extension script could not be read"
                    refreshHealth(ext.id)
                    return null
                }
            val runtime = ExtensionRuntime(
                manifest = ext.manifest,
                script = script,
                host = hostImpl,
                grantedKeys = ext.grantedKeys,
            )
            return try {
                runtime.start()
                // The extension may have been disabled/uninstalled
                // while it compiled (closeRuntime is lock-free so a
                // toggle never blocks behind a start): do not
                // resurrect a runtime nobody wants.
                val current = _installed.value.firstOrNull { it.id == ext.id }
                if (current == null || !current.isAnyEnabled) {
                    runCatching { runtime.close() }
                    return null
                }
                runtimes[ext.id] = runtime
                // The quarantine record stays (its backoff has
                // expired) so a runtime that faults again on its
                // first call continues the backoff streak instead
                // of resetting to the shortest wait every search.
                startErrors.remove(ext.id)
                refreshHealth(ext.id)
                runtime
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start extension ${ext.id}: ${e.message}")
                runCatching { runtime.close() }
                recordFault(ext.id, e.message ?: "failed to start")
                null
            }
        }
    }

    fun closeRuntime(id: String) {
        runtimes.remove(id)?.let { rt ->
            runCatching { rt.close() }
        }
    }

    fun closeAll() {
        runtimes.keys.toList().forEach(::closeRuntime)
    }

    /**
     * Queries one extension's `audio.source` hook. Split out from the
     * bulk query so the unified lossless resolver can race extensions
     * individually and take a fast answer without waiting on the
     * slowest enabled extension (or losing every answer to one hang).
     */
    suspend fun queryAudioSource(
        ext: InstalledExtension,
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean = false,
    ): AudioStream? = queryAudioSourceOutcome(ext, track, timeoutMs, ahead).first

    /**
     * [queryAudioSource] with the failure reason kept: a hook that
     * throws, times out, answers an Outcome (rate-limited, sign-in…)
     * or returns unparseable JSON used to collapse into the same
     * silent null as a genuine no-match, so an enabled extension
     * could vanish from every list with nothing anywhere saying why.
     * The reason feeds the per-addon diagnostics; null reason with a
     * null stream is a clean no-match.
     */
    suspend fun queryAudioSourceOutcome(
        ext: InstalledExtension,
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean = false,
    ): Pair<AudioStream?, String?> = withContext(Dispatchers.IO) {
        if (!ext.enabled || !ext.hasAudioSource || !ext.audioEnabled) {
            return@withContext null to "audio hook not enabled"
        }
        val queryJson = AudioQuery.toJson(track, ahead = ahead)
        // Floor low enough to honour a caller's sub-budget (the
        // audio hook's cap beside the download hook) instead of
        // silently inflating it past the search deadline.
        val perExtTimeout = timeoutMs.coerceIn(500L, HookBudgets.AUDIO)
        var failure: String? = null
        val startedMs = System.currentTimeMillis()
        val stream = withTimeoutOrNull(perExtTimeout + 250L) {
            val rt = getOrStartRuntime(ext) ?: run {
                failure = runtimeUnavailableReason(ext.id)
                    ?: "extension runtime failed to start"
                return@withTimeoutOrNull null
            }
            val out = runCatching {
                rt.call(Hook.AUDIO_SOURCE, queryJson, perExtTimeout)
            }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                failure = error.message ?: "audio hook failed"
                null
            } ?: return@withTimeoutOrNull null
            Outcome.parse(Hook.AUDIO_SOURCE, out)
                ?.takeIf { it !is Outcome.Found }?.let { outcome ->
                    failure = outcome.detail?.takeIf { it.isNotBlank() }
                        ?.let { "${outcome.key}: $it" } ?: outcome.key
                    return@withTimeoutOrNull null
                }
            runCatching { AudioStream.parse(out) }.getOrElse { error ->
                failure = error.message ?: "audio hook answer unparseable"
                null
            }?.copy(providerId = ext.id)
        }
        if (stream == null && failure == null &&
            System.currentTimeMillis() - startedMs >= perExtTimeout
        ) {
            failure = "timeout after ${perExtTimeout}ms"
        }
        stream to failure
    }

    /**
     * Queries one extension's `download.source` hook — see
     * [queryAudioSource] for why this is per-extension. [forStreaming]
     * queries the download hook of a streaming-enabled extension on
     * behalf of playback; the default requires the download toggle.
     */
    suspend fun queryDownloadSource(
        ext: InstalledExtension,
        track: TrackInfo,
        quality: String = "hi-res",
        timeoutMs: Long = HookBudgets.DOWNLOAD,
        forStreaming: Boolean = false,
    ): List<DownloadFile> =
        queryDownloadSourceOutcome(ext, track, quality, timeoutMs, forStreaming).first

    /** [queryDownloadSource] with the failure reason kept — see [queryAudioSourceOutcome]. */
    suspend fun queryDownloadSourceOutcome(
        ext: InstalledExtension,
        track: TrackInfo,
        quality: String = "hi-res",
        timeoutMs: Long = HookBudgets.DOWNLOAD,
        forStreaming: Boolean = false,
    ): Pair<List<DownloadFile>, String?> = withContext(Dispatchers.IO) {
        val enabled = ext.enabled && if (forStreaming) ext.audioEnabled else ext.downloadEnabled
        if (!ext.hasDownloadSource || !enabled) {
            return@withContext emptyList<DownloadFile>() to "download hook not enabled"
        }
        val queryJson = DownloadQuery.toJson(track, quality = quality)
        val perExtTimeout = timeoutMs.coerceIn(500L, HookBudgets.DOWNLOAD)
        var failure: String? = null
        val startedMs = System.currentTimeMillis()
        val files = withTimeoutOrNull(perExtTimeout + 250L) {
            val rt = getOrStartRuntime(ext) ?: run {
                failure = runtimeUnavailableReason(ext.id)
                    ?: "extension runtime failed to start"
                return@withTimeoutOrNull null
            }
            val out = runCatching {
                rt.call(Hook.DOWNLOAD_SOURCE, queryJson, perExtTimeout)
            }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                failure = error.message ?: "download hook failed"
                null
            } ?: return@withTimeoutOrNull null
            Outcome.parse(Hook.DOWNLOAD_SOURCE, out)
                ?.takeIf { it !is Outcome.Found }?.let { outcome ->
                    failure = outcome.detail?.takeIf { it.isNotBlank() }
                        ?.let { "${outcome.key}: $it" } ?: outcome.key
                    return@withTimeoutOrNull null
                }
            runCatching { DownloadFile.parseList(out) }.getOrElse { error ->
                failure = error.message ?: "download hook answer unparseable"
                null
            }?.takeIf { it.isNotEmpty() }
        }
        if (files.isNullOrEmpty() && failure == null &&
            System.currentTimeMillis() - startedMs >= perExtTimeout
        ) {
            failure = "timeout after ${perExtTimeout}ms"
        }
        files.orEmpty() to failure
    }

    /**
     * Collects [deferreds] until all complete or [timeoutMs]
     * passes, keeping every answer that did complete. The
     * `awaitAll` + timeout this replaces discarded all answers
     * when one extension hung: a fast Qobuz answer vanished
     * because a slow extension never returned. Incomplete
     * deferreds are cancelled and reported through [onTimeout]
     * with their index, so the caller can name the extension.
     */
    internal suspend fun <T> awaitPartial(
        deferreds: List<kotlinx.coroutines.Deferred<T>>,
        timeoutMs: Long,
        onTimeout: (Int) -> Unit = {},
    ): List<T> {
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        while (deferreds.any { !it.isCompleted }) {
            val leftMs = deadlineMs - System.currentTimeMillis()
            if (leftMs <= 0L) break
            kotlinx.coroutines.delay(minOf(leftMs, 25L))
        }
        val completed = mutableListOf<T>()
        deferreds.forEachIndexed { index, deferred ->
            if (deferred.isCompleted && !deferred.isCancelled) {
                // A completed-but-failed deferred rethrows here;
                // per-extension queries already convert failures
                // to outcomes, so anything reaching this is a bug
                // in one extension's job and must not lose the rest.
                runCatching { deferred.getCompleted() }
                    .onSuccess { completed += it }
            } else {
                deferred.cancel()
                onTimeout(index)
            }
        }
        return completed
    }

    /**
     * Queries all enabled `audio.source` extensions in parallel
     * within [timeoutMs], keeping completed answers when one
     * hangs (see [awaitPartial]). Disabled extensions are never
     * called. [onDiagnostic] receives one line per extension
     * that timed out or errored, keyed by id.
     */
    suspend fun queryAudioSources(
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean = false,
        onDiagnostic: ((String) -> Unit)? = null,
    ): List<Pair<InstalledExtension, AudioStream>> = withContext(Dispatchers.IO) {
        val enabled = activeAudioExtensions()
        if (enabled.isEmpty()) return@withContext emptyList()
        kotlinx.coroutines.supervisorScope {
            val deferreds = enabled.map { ext ->
                async {
                    val (stream, error) =
                        queryAudioSourceOutcome(ext, track, timeoutMs, ahead)
                    if (stream == null && error != null) {
                        onDiagnostic?.invoke(
                            "${ext.manifest.name} (${ext.id}): $error",
                        )
                    }
                    stream?.let { ext to it }
                }
            }
            awaitPartial(deferreds, timeoutMs + 250L) { index ->
                val ext = enabled[index]
                onDiagnostic?.invoke(
                    "${ext.manifest.name} (${ext.id}): " +
                        "timeout after ${timeoutMs / 1000}s",
                )
            }.filterNotNull()
        }
    }

    /**
     * Queries all enabled `download.source` extensions in
     * parallel within [timeoutMs], keeping completed answers
     * when one hangs (see [awaitPartial]). Disabled extensions
     * are never called.
     */
    suspend fun queryDownloadSources(
        track: TrackInfo,
        quality: String = "hi-res",
        timeoutMs: Long = HookBudgets.DOWNLOAD,
        onDiagnostic: ((String) -> Unit)? = null,
    ): List<Pair<InstalledExtension, List<DownloadFile>>> =
        withContext(Dispatchers.IO) {
            val enabled = activeDownloadExtensions()
            if (enabled.isEmpty()) return@withContext emptyList()
            kotlinx.coroutines.supervisorScope {
                val deferreds = enabled.map { ext ->
                    async {
                        val (files, error) = queryDownloadSourceOutcome(
                            ext, track, quality, timeoutMs,
                        )
                        if (files.isEmpty() && error != null) {
                            onDiagnostic?.invoke(
                                "${ext.manifest.name} (${ext.id}): $error",
                            )
                        }
                        files.takeIf { it.isNotEmpty() }?.let { ext to it }
                    }
                }
                awaitPartial(deferreds, timeoutMs + 250L) { index ->
                    val ext = enabled[index]
                    onDiagnostic?.invoke(
                        "${ext.manifest.name} (${ext.id}): " +
                            "timeout after ${timeoutMs / 1000}s",
                    )
                }.filterNotNull()
            }
        }



    /**
     * One HTTP answer: status kept, so rate limits can keep stale cache
     * instead of wiping lists; [retryAfterMs] is the host's own backoff
     * hint on a 403/429, when it sent one.
     */
    internal data class HttpAnswer(val status: Int, val body: ByteArray?, val retryAfterMs: Long? = null)

    internal fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Int = 30_000): HttpAnswer {
        requireInstallUrl(url)
        mediaHttp.open(
            url = url,
            fixed = mapOf(
                "User-Agent" to "UMtify-ExtensionStore/1.0",
                "Accept" to "application/vnd.github+json, application/json",
            ),
            timeoutMs = 20_000,
            callTimeoutMs = callTimeoutMs,
        ).use { opened ->
            val code = opened.response.code
            if (code !in 200..299) {
                val hint = if (code == 403 || code == 429) {
                    RateLimitBackoff.hintMs(
                        opened.response.header("Retry-After"),
                        opened.response.header("X-RateLimit-Reset"),
                        System.currentTimeMillis(),
                    )
                } else {
                    null
                }
                return HttpAnswer(code, null, hint)
            }
            val out = ByteArrayOutputStream()
            opened.response.body.source().let { src ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) {
                        throw ExtensionException("Download larger than ${maxBytes / 1024 / 1024} MB")
                    }
                }
            }
            return HttpAnswer(code, out.toByteArray())
        }
    }

    /** A cached text answer; [staleReason] is set when a rate limit/failure kept the old copy. */
    data class CachedText(val text: String?, val staleReason: String? = null)

    /**
     * Orpheon's 6-hour disk cache with 403/429 stale-keep: a rate limit keeps
     * the old copy even on a forced refresh, and says so instead of failing.
     * A 403/429 also persists a per-URL backoff marker (the host's
     * Retry-After / rate-limit reset when sent, else 30 minutes); until it
     * expires the host is not re-hit at all — forced refresh included — so
     * re-entering the store cannot prolong a rate limit. Blocking: callers
     * must already be off the Main thread ([ExtensionStore.refresh] is).
     */
    fun cachedText(url: String, maxAgeMs: Long, maxBytes: Int, force: Boolean): CachedText {
        val dir = File(rootDir, "cache").apply { mkdirs() }
        val file = File(dir, ExtensionPackage.sha256(url.toByteArray()).take(24))
        val backoffFile = File(dir, file.name + ".backoff")
        val now = System.currentTimeMillis()
        val fresh = file.isFile && now - file.lastModified() < maxAgeMs
        if (!force && fresh) return CachedText(file.readText().ifEmpty { null })
        val backoff = runCatching {
            if (backoffFile.isFile) RateLimitBackoff.decode(backoffFile.readText()) else null
        }.getOrNull()
        if (backoff != null && now < backoff.first) {
            val reason = RateLimitBackoff.reason(backoff.second, backoff.first, now)
            if (file.isFile) return CachedText(file.readText().ifEmpty { null }, staleReason = reason)
            throw ExtensionException(reason)
        }
        val answer = runCatching { fetchBytes(url, maxBytes) }.getOrElse { error ->
            if (file.isFile) {
                return CachedText(
                    file.readText().ifEmpty { null },
                    staleReason = error.message ?: "network error",
                )
            }
            throw error
        }
        if (answer.status == 404) {
            runCatching { backoffFile.delete() }
            writeCache(file, "")
            return CachedText(null)
        }
        if (answer.status !in 200..299) {
            val limited = answer.status == 403 || answer.status == 429
            val reason = if (limited) {
                val until = System.currentTimeMillis() +
                    (answer.retryAfterMs ?: RateLimitBackoff.DEFAULT_MS)
                writeCache(backoffFile, RateLimitBackoff.encode(until, answer.status))
                RateLimitBackoff.reason(answer.status, until, System.currentTimeMillis())
            } else {
                "answered ${answer.status}"
            }
            if (file.isFile) {
                return CachedText(file.readText().ifEmpty { null }, staleReason = reason)
            }
            val host = runCatching { java.net.URI(url).host }.getOrNull() ?: "the host"
            throw ExtensionException(if (limited) reason else "$host $reason")
        }
        runCatching { backoffFile.delete() }
        val text = answer.body?.decodeToString().orEmpty()
        writeCache(file, text)
        return CachedText(text)
    }

    /** A small persisted store document (the discovery snapshot); null when absent/unreadable. */
    internal fun readStoreCache(name: String): String? {
        if (!::rootDir.isInitialized) return null
        val file = File(File(rootDir, "cache"), "store-$name")
        return runCatching { if (file.isFile) file.readText().ifEmpty { null } else null }.getOrNull()
    }

    internal fun writeStoreCache(name: String, text: String) {
        if (!::rootDir.isInitialized) return
        val dir = File(rootDir, "cache").apply { mkdirs() }
        writeCache(File(dir, "store-$name"), text)
    }

    private fun writeCache(file: File, text: String) {
        runCatching {
            // Unique tmp name: parallel discovery writes distinct cache files,
            // and a duplicate URL must not tear another writer's tmp file.
            val tmp = File(file.parentFile, file.name + ".tmp-" + System.nanoTime())
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }

    /**
     * Downloads a discovered repository's archive, cuts it to a package with
     * [ExtensionPackage.packFiles] (via [Archive]), and runs the same checks
     * as every other install. The repo slug is kept for update matching.
     */
    suspend fun prepareFromDiscovery(entry: Catalog.Entry): Result<PendingExtensionInstall> =
        withContext(Dispatchers.IO) {
            runCatching {
                requireInstallUrl(entry.url)
                val answer = fetchBytes(entry.url, GitHub.MAX_ARCHIVE, callTimeoutMs = 180_000)
                if (answer.status !in 200..299 || answer.body == null) {
                    throw ExtensionException("Archive download failed: HTTP ${answer.status}")
                }
                val pkg = ExtensionPackage.read(Archive.toPackage(answer.body))
                // No sha256 exists for a host-built archive, so bind the row
                // to the package by id, version and declared actions: a
                // repository that changed since discovery must be re-browsed,
                // not silently installed as the row the user tapped.
                checkEntryBinding(entry, pkg.manifest)
                checkInstallable(pkg.manifest)
                PendingExtensionInstall(
                    pkg = pkg,
                    sourceUrl = entry.url,
                    replacesExisting = _installed.value.any { it.id == pkg.manifest.id },
                    originRepo = entry.repo,
                )
            }
        }

    // ---- Repositories (index.json packs) ----

    fun addRepository(url: String): Result<Unit> = runCatching {
        val clean = url.trim()
        requireInstallUrl(clean)
        require(clean.startsWith("https://", ignoreCase = true)) { "Repository index must be an https:// URL" }
        if (clean !in _repositories.value) {
            _repositories.value = _repositories.value + clean
            persistRepositories()
        }
    }

    fun removeRepository(url: String) {
        _repositories.value = _repositories.value.filterNot { it == url }
        persistRepositories()
    }

    private fun persistRepositories() {
        if (::prefs.isInitialized) {
            prefs.edit().putString(
                KEY_REPOSITORIES,
                ExtJson.encodeToString(ListSerializer(String.serializer()), _repositories.value),
            ).apply()
        }
    }

    /**
     * Fetches and parses one repository `index.json` (https only, 1 MB cap).
     *
     * A repository's `blocked` list only hides that repository's own rows
     * ([Catalog.withoutBlockedEntries]). It never disables an installed or
     * hand-installed extension: no repository, official or user-added, has
     * a silent kill-switch over the user's installs. Turning an extension
     * off stays the user's own toggle in Installed.
     */
    suspend fun fetchCatalog(indexUrl: String): Result<Catalog> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = downloadBytes(indexUrl, MAX_INDEX_BYTES)
            Catalog.parse(bytes.decodeToString()).withoutBlockedEntries()
        }
    }

    /**
     * Binds a store row to the package actually downloaded: same id, same
     * version/versionCode, and, when the row declares actions, exactly
     * those actions. A mismatch refuses the install instead of presenting
     * a different package than the row the user tapped.
     */
    internal fun checkEntryBinding(entry: Catalog.Entry, manifest: Manifest) {
        require(manifest.id == entry.id) {
            "Package id ${manifest.id} does not match catalog entry ${entry.id}"
        }
        require(manifest.versionCode == entry.versionCode && manifest.version == entry.version) {
            "Package ${manifest.name} v${manifest.version} (${manifest.versionCode}) does not match " +
                "catalog entry v${entry.version} (${entry.versionCode}); check for updates and try again"
        }
        val rowActions = entry.preview().actionSet()
        if (rowActions.isNotEmpty()) {
            // A legacy manifest implicitly declares settings/storage, which
            // its row (built without settings) cannot show; accept either
            // representation, refuse anything else.
            val manifestActions = manifest.actionSet()
            val withoutImplicit = manifestActions - setOf(Action.SETTINGS_PAGE, Action.STORAGE)
            require(manifestActions == rowActions || withoutImplicit == rowActions) {
                "Package ${manifest.name} declares different actions than its catalog entry; " +
                    "check for updates and try again"
            }
        }
    }

    /** Index installs require a checksum: an empty sha256 is a refusal, not a skip. */
    internal fun checkIndexChecksum(entry: Catalog.Entry, bytes: ByteArray) {
        require(entry.sha256.isNotBlank()) {
            "\"${entry.name}\" has no sha256 in its repository index, so UMtify cannot verify " +
                "the download; refusing to install it from the index"
        }
        val actual = ExtensionPackage.sha256(bytes)
        require(actual.equals(entry.sha256, ignoreCase = true)) {
            "Package checksum mismatch for \"${entry.name}\" (index says ${entry.sha256.take(12)}…, got ${actual.take(12)}…)"
        }
    }

    /** Downloads a catalog entry's package, verifying sha256 and id before the install prompt. */
    suspend fun prepareFromCatalog(indexUrl: String, entry: Catalog.Entry): Result<PendingExtensionInstall> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(entry.sha256.isNotBlank()) {
                    "\"${entry.name}\" has no sha256 in its repository index, so UMtify cannot " +
                        "verify the download; refusing to install it from the index"
                }
                val url = Catalog.resolve(indexUrl, entry.url)
                requireInstallUrl(url)
                val bytes = downloadBytes(url, ExtensionPackage.MAX_ZIP, callTimeoutMs = 120_000)
                checkIndexChecksum(entry, bytes)
                val pkg = ExtensionPackage.read(bytes)
                checkEntryBinding(entry, pkg.manifest)
                checkInstallable(pkg.manifest)
                PendingExtensionInstall(
                    pkg = pkg,
                    sourceUrl = url,
                    replacesExisting = _installed.value.any { it.id == pkg.manifest.id },
                )
            }
        }

    // ---- Per-extension settings ----

    private fun settingsStore(id: String): FileStorage =
        settingsStores.getOrPut(id) { FileStorage(File(extensionDir(id), "settings.json")) }

    private fun secretPrefsKey(id: String, storedKey: String) = SECRET_PREFIX + id + ":" + storedKey

    /** Stored JSON text for one setting cell, or null. Secrets live in encrypted prefs. */
    fun storedSetting(ext: InstalledExtension, setting: Setting, storedKey: String = setting.key): String? =
        if (setting.type == "secret") {
            if (::prefs.isInitialized) prefs.getString(secretPrefsKey(ext.id, storedKey), null) else null
        } else {
            settingsStore(ext.id).get(storedKey)
        }

    /** Persists one setting cell (JSON text, null clears) and notifies the extension. */
    fun setSetting(ext: InstalledExtension, setting: Setting, storedKey: String, jsonValue: String?) {
        // A settings change is a user gesture for this extension (for
        // example switching its automatic verification on), so a page
        // it opens in response is user-triggered.
        armAuthTrigger(ext.id)
        if (setting.type == "secret") {
            if (::prefs.isInitialized) {
                val editor = prefs.edit()
                if (jsonValue == null) editor.remove(secretPrefsKey(ext.id, storedKey))
                else editor.putString(secretPrefsKey(ext.id, storedKey), jsonValue)
                editor.apply()
            }
        } else if (jsonValue == null) {
            settingsStore(ext.id).remove(storedKey)
        } else {
            settingsStore(ext.id).set(storedKey, jsonValue)
        }
        emitSettingEvent(ext, setting.key, pressed = false, cell = storedKey != setting.key)
    }

    /** A `button` setting has no value: pressing it is the event. */
    fun pressSettingButton(ext: InstalledExtension, setting: Setting) {
        // Pressing the extension's own button authorizes a sign-in
        // page it opens in response (see ExtensionAuthRegistry).
        armAuthTrigger(ext.id)
        emitSettingEvent(ext, setting.key, pressed = true, cell = false)
    }

    private fun emitSettingEvent(ext: InstalledExtension, key: String, pressed: Boolean, cell: Boolean) {
        if (!ext.enabled) return
        scope.launch {
            val rt = getOrStartRuntime(ext) ?: return@launch
            val json = buildString {
                append("{\"key\":\"").append(key).append("\"")
                if (pressed) append(",\"pressed\":true")
                if (cell) append(",\"network\":\"cell\"")
                append("}")
            }
            runCatching { rt.emit(ExtensionRuntime.EVENT_SETTING, json, HookBudgets.SETTING) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    // ---- Lyrics hooks ----

    /**
     * Every enabled `lyrics` provider, in installed order; first
     * usable answer per extension. Each provider's outcome is
     * recorded in [lyricsDiagnostics] (keyed by id) instead of
     * being log-only, and one hanging provider no longer loses
     * the answers that completed.
     */
    suspend fun queryLyrics(track: TrackInfo): List<Pair<InstalledExtension, LyricsResult>> =
        withContext(Dispatchers.IO) {
            val providers = activeLyricsExtensions()
            if (providers.isEmpty()) {
                _lyricsDiagnostics.value = emptyList()
                return@withContext emptyList()
            }
            val outcomes = ConcurrentHashMap<String, LyricsDiagnostic>()
            val answers = kotlinx.coroutines.supervisorScope {
                val deferreds = providers.map { ext ->
                    async {
                        fun note(kind: LyricsDiagnostic.Kind, detail: String = "") {
                            outcomes[ext.id] = LyricsDiagnostic(
                                extensionId = ext.id,
                                kind = kind,
                                detail = detail,
                                atMs = System.currentTimeMillis(),
                            )
                        }
                        val rt = getOrStartRuntime(ext) ?: run {
                            note(
                                LyricsDiagnostic.Kind.UNAVAILABLE,
                                runtimeUnavailableReason(ext.id)
                                    ?: "runtime failed to start",
                            )
                            return@async null
                        }
                        val out = runCatching {
                            rt.call(Hook.LYRICS, track.toJson(), HookBudgets.LYRICS)
                        }.getOrElse { e ->
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Log.w(TAG, "${ext.manifest.name} lyrics hook: ${e.message}")
                            note(LyricsDiagnostic.Kind.ERROR, e.message ?: "lyrics hook failed")
                            null
                        } ?: run {
                            if (!outcomes.containsKey(ext.id)) note(LyricsDiagnostic.Kind.NONE)
                            return@async null
                        }
                        val outcome = Outcome.parse(Hook.LYRICS, out)
                        if (outcome != null && outcome !is Outcome.Found) {
                            note(
                                LyricsDiagnostic.Kind.ERROR,
                                outcome.detail?.takeIf { it.isNotBlank() }
                                    ?.let { "${outcome.key}: $it" }
                                    ?: outcome.key,
                            )
                            return@async null
                        }
                        val parsed = runCatching {
                            LyricsResult.parse(out, ext.manifest.name)
                        }.getOrElse { e ->
                            note(LyricsDiagnostic.Kind.ERROR, e.message ?: "unparseable lyrics")
                            null
                        }
                        if (parsed == null) {
                            if (!outcomes.containsKey(ext.id)) note(LyricsDiagnostic.Kind.NONE)
                            null
                        } else {
                            note(LyricsDiagnostic.Kind.RETURNED)
                            ext to parsed
                        }
                    }
                }
                awaitPartial(deferreds, HookBudgets.LYRICS + 1_000L) { index ->
                    val ext = providers[index]
                    outcomes[ext.id] = LyricsDiagnostic(
                        extensionId = ext.id,
                        kind = LyricsDiagnostic.Kind.TIMEOUT,
                        atMs = System.currentTimeMillis(),
                    )
                }.filterNotNull()
            }
            _lyricsDiagnostics.value =
                providers.mapNotNull { outcomes[it.id] }
            answers
        }

    /**
     * `lyrics-romanize` post-pass: providers run in installed order, each
     * asked only for lines still missing a romanization.
     */
    suspend fun queryRomanize(
        track: TrackInfo,
        language: String?,
        wanted: Map<Int, String>,
    ): Map<Int, String> = withContext(Dispatchers.IO) {
        if (wanted.isEmpty()) return@withContext emptyMap()
        val answers = LinkedHashMap<Int, String>()
        for (ext in activeRomanizeExtensions()) {
            val missing = wanted.filterKeys { it !in answers }
            if (missing.isEmpty()) break
            val rt = getOrStartRuntime(ext) ?: continue
            val out = runCatching {
                rt.call(Hook.LYRICS_ROMANIZE, Romanize.request(track, language, missing), HookBudgets.ROMANIZE)
            }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "${ext.manifest.name} romanize hook: ${e.message}")
                null
            } ?: continue
            val parsed = runCatching { Romanize.parse(out) }.getOrNull() ?: continue
            parsed.forEach { (index, text) ->
                if (index in missing && text != missing[index]) answers.putIfAbsent(index, text)
            }
        }
        answers
    }

    // ---- Website sign-in (webview.auth) ----

    /** A user tap on Verify / Sign in (or a settings gesture) arms this. */
    fun armAuthTrigger(extensionId: String) {
        authRegistry.armTrigger(extensionId, System.currentTimeMillis())
    }

    /**
     * The generic Verify / Sign in control. Arms the user-trigger
     * window and presses the extension's own declared verify button
     * setting; UMtify never invents an auth URL or callback. When the
     * extension declares `webview.auth` but no button UMtify can press
     * (Lossless FLAC's Tidal login lives in its own unported page), the
     * trigger stays armed for its settings buttons and the UI says so
     * honestly instead of faking a page.
     */
    fun verifyExtension(ext: InstalledExtension): VerifyOutcome {
        if (!ExtensionAuth.isApplicable(ext.manifest)) {
            return VerifyOutcome.NOT_APPLICABLE
        }
        if (!ext.enabled) return VerifyOutcome.DISABLED
        armAuthTrigger(ext.id)
        val button = ExtensionAuth.verifyButtonSetting(ext.manifest)
            ?: return VerifyOutcome.NO_BUTTON
        pressSettingButton(ext, button)
        return VerifyOutcome.STARTED
    }

    /**
     * `Host.openAuth`: registers the page for the UI overlay and
     * returns its id synchronously, as scripts expect. The result is
     * delivered later as an `auth` event, so the calling hook's budget
     * never includes the user's time on the page — auth is detached
     * from the hook deadline by design, not paused inside it.
     */
    private fun openAuth(extensionId: String, request: AuthRequest): String {
        val ext = _installed.value.firstOrNull { it.id == extensionId }
            ?: throw AuthRefused("extension is not installed")
        if (!ext.enabled) throw AuthRefused("extension is turned off")
        if (!::appContext.isInitialized ||
            !ProcessLifecycleOwner.get().lifecycle.currentState
                .isAtLeast(Lifecycle.State.STARTED)
        ) {
            throw AuthRefused("sign-in pages open only while UMtify is in the foreground")
        }
        val pending = authRegistry.open(
            extensionId = extensionId,
            extensionName = ext.manifest.name,
            request = request,
            nowMs = System.currentTimeMillis(),
        )
        _pendingAuth.value = pending
        scope.launch {
            delay(ExtensionAuth.AUTH_TIMEOUT_MS + 1_000L)
            expireAuth(pending.id)
        }
        Log.d(TAG, "Extension $extensionId opened a sign-in page")
        return pending.id
    }

    /** The page reached the declared callback; deliver the result once. */
    fun completeAuth(id: String, url: String) {
        val pending = authRegistry.complete(
            id, success = ExtensionAuth.callbackError(url) == null,
            nowMs = System.currentTimeMillis(),
        ) ?: return
        if (_pendingAuth.value?.id == id) _pendingAuth.value = null
        val providerError = ExtensionAuth.callbackError(url)
        updateAuthState(pending.extensionId) { current ->
            val base = current ?: ExtensionAuthState()
            if (providerError == null) {
                base.withSuccess(System.currentTimeMillis())
            } else {
                base.withFailure(System.currentTimeMillis(), providerError)
            }
        }
        deliverAuthResult(pending, url = url, error = null)
    }

    /** Cancel/back, page error, or WebView unavailable. */
    fun cancelAuth(id: String, error: String) {
        val pending = authRegistry.complete(
            id, success = false, nowMs = System.currentTimeMillis(),
        ) ?: return
        if (_pendingAuth.value?.id == id) _pendingAuth.value = null
        updateAuthState(pending.extensionId) { current ->
            (current ?: ExtensionAuthState())
                .withFailure(System.currentTimeMillis(), error)
        }
        deliverAuthResult(pending, url = null, error = error)
    }

    private fun expireAuth(id: String) {
        val pending = authRegistry.expire(System.currentTimeMillis()) ?: return
        if (pending.id != id) return
        if (_pendingAuth.value?.id == id) _pendingAuth.value = null
        updateAuthState(pending.extensionId) { current ->
            (current ?: ExtensionAuthState())
                .withFailure(System.currentTimeMillis(), "timed out")
        }
        deliverAuthResult(pending, url = null, error = "timed out")
    }

    /**
     * Emits the `auth` event to the requesting extension only, starting
     * its runtime first when needed (the page can complete after the
     * runtime was closed). The handler usually exchanges the grant or
     * code over HTTP, so it gets the full [HookBudgets.AUTH] budget.
     */
    private fun deliverAuthResult(pending: PendingAuth, url: String?, error: String?) {
        scope.launch {
            val ext = _installed.value.firstOrNull { it.id == pending.extensionId }
                ?: return@launch
            if (!ext.enabled) return@launch
            val runtime = getOrStartRuntime(ext) ?: run {
                Log.w(TAG, "Auth result for ${ext.id} not delivered: runtime unavailable")
                return@launch
            }
            runtime.emit(
                ExtensionRuntime.EVENT_AUTH,
                ExtensionAuth.eventJson(pending.id, url, error),
                HookBudgets.AUTH,
            )
        }
    }

    /**
     * Clear sign-in session: drops the Verified label and deletes the
     * extension's isolated WebView profile (cookies/storage). Tokens
     * the extension itself stored are its own; its forget/sign-out
     * button, when it declares one, clears those.
     */
    fun clearAuthSession(ext: InstalledExtension) {
        authRegistry.clearTrigger(ext.id)
        updateAuthState(ext.id) { null }
        deleteAuthProfile(ext.id)
    }

    private fun updateAuthState(
        extensionId: String,
        transform: (ExtensionAuthState?) -> ExtensionAuthState?,
    ) {
        val next = _authStates.value.toMutableMap()
        val updated = transform(next[extensionId])
        if (updated == null) next.remove(extensionId) else next[extensionId] = updated
        _authStates.value = next
        if (::prefs.isInitialized) {
            prefs.edit()
                .putString(KEY_AUTH_STATES, ExtensionAuth.encodeStates(next))
                .apply()
        }
    }

    /**
     * Deletes the per-extension WebView profile on the main thread.
     * Best-effort: where the WebView has no multi-profile support there
     * is no isolated profile to delete, and a profile still held by a
     * living WebView refuses deletion until that view is gone.
     */
    private fun deleteAuthProfile(extensionId: String) {
        if (!::appContext.isInitialized) return
        Handler(Looper.getMainLooper()).post {
            runCatching {
                if (androidx.webkit.WebViewFeature.isFeatureSupported(
                        androidx.webkit.WebViewFeature.MULTI_PROFILE,
                    )
                ) {
                    androidx.webkit.ProfileStore.getInstance()
                        .deleteProfile(ExtensionAuth.profileName(extensionId))
                }
            }.onFailure { error ->
                Log.w(TAG, "Could not delete auth profile for $extensionId: ${error.message}")
            }
        }
    }


    // ---- Playback events, control and blocks ----

    /** Actions whose extensions must be running before anything happens. */
    private val eventActions = setOf(
        Action.PLAYBACK_EVENTS, Action.PLAYBACK_CONTROL,
        Action.HOME_SECTIONS, Action.MENU_ITEMS,
        Action.PLAYER_BUTTONS, Action.TRACKINFO_PROVIDE,
    )

    /** Declared, granted by the user, and switched on. */
    internal fun isGranted(ext: InstalledExtension, action: Action): Boolean =
        ext.enabled && ext.manifest.declares(action) &&
            action.key in Action.migrateGranted(ext.grantedKeys)

    private fun needsEagerStart(ext: InstalledExtension): Boolean =
        ext.enabled && eventActions.any { isGranted(ext, it) }

    /**
     * Starts every enabled event/block extension, bounded to two
     * script loads at a time off the main thread, so their listeners
     * exist before the first track. Called after seeding at app
     * start; enable/install start the one extension concerned.
     * Quarantine applies exactly as for a lazy start.
     */
    fun startEventExtensions() {
        val targets = _installed.value.filter(::needsEagerStart)
        if (targets.isEmpty()) return
        scope.launch {
            val gate = kotlinx.coroutines.sync.Semaphore(2)
            targets.map { ext ->
                async {
                    gate.acquire()
                    try {
                        getOrStartRuntime(ext)
                    } finally {
                        gate.release()
                    }
                }
            }.forEach { runCatching { it.await() } }
        }
    }

    private fun startEventExtension(ext: InstalledExtension) {
        if (!needsEagerStart(ext)) return
        scope.launch { getOrStartRuntime(ext) }
    }

    private val eventMapper = ExtensionEventMapper()
    @Volatile private var lastSnapshot: PlaybackSnapshot? = null
    @Volatile private var positionTicker: kotlinx.coroutines.Job? = null

    /**
     * The playback layer's snapshot feed. Deduplication, transition
     * detection and position throttling live in [ExtensionEventMapper];
     * this only fans the resulting events out to enabled, granted
     * `playback.events` extensions that actually listen for them.
     * Called on the player's thread: it must stay cheap, so all
     * script work is launched onto [scope].
     */
    fun onPlaybackSnapshot(snapshot: PlaybackSnapshot) {
        lastSnapshot = snapshot
        val events = eventMapper.onSnapshot(snapshot)
        if (events.isNotEmpty()) emitPlaybackEvents(events)
        if (snapshot.isPlaying && snapshot.track != null) {
            ensurePositionTicker()
        }
    }

    private fun ensurePositionTicker() {
        if (positionTicker?.isActive == true) return
        positionTicker = scope.launch {
            while (true) {
                delay(ExtensionEventMapper.POSITION_TICK_MS)
                val snapshot = lastSnapshot ?: break
                if (!snapshot.isPlaying || snapshot.track == null) break
                eventMapper.positionTick(System.currentTimeMillis())
                    ?.let { emitPlaybackEvents(listOf(it)) }
            }
        }
    }

    private fun emitPlaybackEvents(events: List<ExtensionEvent>) {
        val targets = _installed.value.filter {
            isGranted(it, Action.PLAYBACK_EVENTS)
        }
        if (targets.isEmpty()) return
        for (ext in targets) {
            scope.launch {
                val runtime = getOrStartRuntime(ext) ?: return@launch
                for (event in events) {
                    if (runtime.listens(event.name)) {
                        runtime.emit(event.name, event.json, HookBudgets.EVENT)
                    }
                }
            }
        }
    }

    /**
     * Registered by the playback layer; runs the transport action on
     * the player's own thread and reports whether it was accepted.
     * Null until the service exists, which is a refusal, not a
     * silent false.
     */
    @Volatile
    var playbackControlHandler: ((action: String, argumentMs: Long?) -> Boolean)? =
        null

    private fun controlPlayback(
        extensionId: String,
        action: String,
        argumentMs: Long?,
    ): Boolean {
        val ext = _installed.value.firstOrNull { it.id == extensionId }
        if (ext == null || !isGranted(ext, Action.PLAYBACK_CONTROL)) {
            Log.w(TAG, "Extension $extensionId control $action refused: not granted")
            return false
        }
        if (RuntimeQuarantine.isQuarantined(
                quarantine[extensionId], System.currentTimeMillis(),
            )
        ) {
            Log.w(TAG, "Extension $extensionId control $action refused: quarantined")
            return false
        }
        val handler = playbackControlHandler
        if (handler == null) {
            Log.w(TAG, "Extension $extensionId control $action refused: no player")
            return false
        }
        val accepted = runCatching { handler(action, argumentMs) }
            .getOrElse { error ->
                Log.w(
                    TAG,
                    "Extension $extensionId control $action failed: ${error.message}",
                )
                false
            }
        if (!accepted) {
            Log.w(TAG, "Extension $extensionId control $action refused by player")
        }
        return accepted
    }

    private val _blockRefresh = MutableStateFlow<Map<String, Int>>(emptyMap())
    /** Per-surface refresh generation, bumped by `myspoti.ui.refresh`. */
    val blockRefresh: StateFlow<Map<String, Int>> = _blockRefresh.asStateFlow()

    private fun refreshSurface(extensionId: String, surface: String) {
        val ext = _installed.value.firstOrNull { it.id == extensionId } ?: return
        val action = Surface.entries
            .firstOrNull { it.key.substringBefore('.') == surface }?.action
        if (action == null || !isGranted(ext, action)) {
            Log.w(TAG, "Extension $extensionId refresh $surface refused")
            return
        }
        _blockRefresh.value = _blockRefresh.value +
            (surface to ((_blockRefresh.value[surface] ?: 0) + 1))
    }

    private val blockCache = BlockQueryCache()
    private val blockInFlight =
        ConcurrentHashMap<String, kotlinx.coroutines.Deferred<List<ExtBlockGroup>>>()

    /**
     * Asks every enabled, granted extension for [hook]'s blocks.
     * Parallel, bounded by [HookBudgets.BLOCKS], fail-soft: a
     * timeout, error or malformed answer is simply no blocks from
     * that extension, never a broken surface. Answers are cached
     * and coalesced per surface+input+refresh generation so
     * recomposition and scrolling never re-run scripts.
     */
    suspend fun queryBlocks(
        hook: Hook,
        surface: String,
        inputJson: String,
    ): List<ExtBlockGroup> {
        val action = hook.action ?: return emptyList()
        val targets = _installed.value.filter { isGranted(it, action) }
        if (targets.isEmpty()) return emptyList()
        val generation = _blockRefresh.value[surface] ?: 0
        val key = buildString {
            append(surface).append('|').append(generation).append('|')
            append(targets.joinToString(",") { it.id }).append('|')
            append(inputJson.hashCode())
        }
        blockCache.get(key, System.currentTimeMillis())?.let { return it }
        val deferred = blockInFlight.computeIfAbsent(key) {
            scope.async { queryBlocksUncached(hook, targets, inputJson) }
        }
        return try {
            val groups = deferred.await()
            blockCache.put(key, groups, System.currentTimeMillis())
            groups
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            Log.w(TAG, "Block query $surface failed: ${error.message}")
            emptyList()
        } finally {
            blockInFlight.remove(key, deferred)
        }
    }

    private suspend fun queryBlocksUncached(
        hook: Hook,
        targets: List<InstalledExtension>,
        inputJson: String,
    ): List<ExtBlockGroup> = withContext(Dispatchers.IO) {
        kotlinx.coroutines.supervisorScope {
            val deferreds = targets.map { ext ->
                async {
                    val runtime = getOrStartRuntime(ext)
                        ?: return@async null
                    val out = runCatching {
                        runtime.call(hook, inputJson, HookBudgets.BLOCKS)
                    }.getOrElse { error ->
                        if (error is kotlinx.coroutines.CancellationException) {
                            throw error
                        }
                        Log.w(
                            TAG,
                            "${ext.manifest.name} ${hook.key} hook: ${error.message}",
                        )
                        null
                    } ?: return@async null
                    val blocks = ExtBlock.parseList(out)
                    if (blocks.isEmpty()) {
                        null
                    } else {
                        ExtBlockGroup(ext.id, ext.manifest.name, blocks)
                    }
                }
            }
            awaitPartial(deferreds, HookBudgets.BLOCKS + 250L)
                .filterNotNull()
        }
    }

    /**
     * A tapped block reaches its extension's `tap` hook with the
     * action it named and the surface it was drawn on; the surface
     * then refreshes so state the tap changed (a Never Play entry,
     * a refreshed track-info card) redraws from a fresh query.
     */
    fun tapBlock(
        extensionId: String,
        action: String,
        surface: String,
        track: TrackInfo? = null,
    ) {
        val ext = _installed.value.firstOrNull { it.id == extensionId } ?: return
        if (!ext.enabled) return
        scope.launch {
            val runtime = getOrStartRuntime(ext) ?: return@launch
            val fields = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
            fields["action"] =
                kotlinx.serialization.json.JsonPrimitive(action)
            fields["surface"] =
                kotlinx.serialization.json.JsonPrimitive(surface)
            track?.let {
                fields["track"] = ExtensionPlaybackJson.trackObject(it)
            }
            runCatching {
                runtime.call(
                    Hook.TAP,
                    kotlinx.serialization.json.JsonObject(fields).toString(),
                    HookBudgets.BLOCKS,
                )
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w(TAG, "${ext.manifest.name} tap hook: ${error.message}")
            }
            _blockRefresh.value = _blockRefresh.value +
                (surface to ((_blockRefresh.value[surface] ?: 0) + 1))
        }
    }

    private val hostImpl = object : Host {
        override fun log(extensionId: String, message: String) {
            Log.d("Ext[$extensionId]", message)
        }

        override fun storage(extensionId: String): Storage =
            storages.getOrPut(extensionId) { FileStorage(File(extensionDir(extensionId), "storage.json")) }

        override fun setting(extensionId: String, key: String): String? {
            val ext = _installed.value.firstOrNull { it.id == extensionId } ?: return null
            val setting = ext.manifest.settings.firstOrNull { it.key == Setting.baseKey(key) } ?: return null
            return storedSetting(ext, setting, key)
        }

        override fun notify(extensionId: String, text: String) {
            Log.d("Ext[$extensionId]", "notify: $text")
            if (!::appContext.isInitialized) return
            val name = _installed.value.firstOrNull { it.id == extensionId }?.manifest?.name ?: extensionId
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    Toast.makeText(appContext, "$name: ${text.take(200)}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        override fun metered(): Boolean = AppSettings.meteredConnection.value ?: false

        override fun openAuth(extensionId: String, request: AuthRequest): String =
            this@ExtensionManager.openAuth(extensionId, request)

        override fun nowPlaying(): String? =
            lastSnapshot?.let { ExtensionPlaybackJson.nowPlaying(it) }

        override fun control(
            extensionId: String,
            action: String,
            argument: Long?,
        ): Boolean = controlPlayback(extensionId, action, argument)

        override fun refresh(extensionId: String, surface: String) {
            refreshSurface(extensionId, surface)
        }
    }

    private class FileStorage(private val file: File) : Storage {
        private val map = ConcurrentHashMap<String, String>()
        private val ser = MapSerializer(String.serializer(), String.serializer())

        init {
            if (file.isFile) {
                runCatching {
                    val loaded = ExtJson.decodeFromString(ser, file.readText())
                    map.putAll(loaded)
                }
            }
        }

        override fun get(key: String): String? = map[key]

        override fun set(key: String, json: String) {
            map[key] = json
            flush()
        }

        override fun remove(key: String) {
            map.remove(key)
            flush()
        }

        override fun size(): Int = map.entries.sumOf { it.key.length + it.value.length }

        private fun flush() {
            runCatching {
                file.parentFile?.mkdirs()
                file.writeText(ExtJson.encodeToString(ser, map.toMap()))
            }
        }
    }
}

/**
 * Persisted 403/429 backoff for store discovery: how long to leave a
 * rate-limited host alone, and how to say so. The host's own hint wins
 * (`Retry-After` seconds, else GitHub's `X-RateLimit-Reset` epoch seconds),
 * clamped so a bogus hint can neither hammer the host nor lock discovery
 * out for longer than the 6-hour cache it protects.
 */
internal object RateLimitBackoff {
    const val DEFAULT_MS = 30 * 60_000L
    const val MIN_MS = 60_000L
    const val MAX_MS = 6 * 3600_000L

    /** The host's backoff hint in milliseconds, or null when it sent none usable. */
    fun hintMs(retryAfter: String?, rateLimitReset: String?, nowMs: Long): Long? {
        retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let { seconds ->
            if (seconds >= MAX_MS / 1000) return MAX_MS
            return (seconds * 1000).coerceIn(MIN_MS, MAX_MS)
        }
        rateLimitReset?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { resetEpochSec ->
            if (resetEpochSec >= (nowMs + MAX_MS) / 1000) return MAX_MS
            return (resetEpochSec * 1000 - nowMs).coerceIn(MIN_MS, MAX_MS)
        }
        return null
    }

    fun encode(untilMs: Long, status: Int): String = "$untilMs $status"

    /** (retry-at epoch ms, HTTP status), or null when the marker is unreadable. */
    fun decode(text: String): Pair<Long, Int>? {
        val parts = text.trim().split(' ')
        if (parts.size != 2) return null
        val until = parts[0].toLongOrNull() ?: return null
        val status = parts[1].toIntOrNull() ?: return null
        return until to status
    }

    fun reason(status: Int, untilMs: Long, nowMs: Long): String {
        val minutes = ((untilMs - nowMs).coerceAtLeast(0) + 59_999) / 60_000
        return "rate limited ($status), retry in ~$minutes min"
    }
}
