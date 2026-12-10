package com.music.bitchord.extensions

import kotlinx.coroutines.awaitAll

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.DebugLog as Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Central manager for Mornye `.sflx` extensions in UMtify:
 * - Unpacks packages into `filesDir/mornye_extensions/<id>/`
 * - Persists enabled toggles, Play Order priority, verification state, and per-extension settings
 * - Manages [MornyeQuickJsRuntime] instances and resolves streams/lyrics strictly in Play Order
 */
object MornyeExtensionManager {

    private const val TAG = "MornyeExtMgr"
    private const val PREFS_ENC = "mornye_extensions_enc"
    private const val PREFS_PLAIN = "mornye_extensions_plain"
    private const val KEY_INSTALLED = "installed_v1"
    private const val KEY_PLAY_ORDER = "play_order_v1"

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var rootDir: File
    private lateinit var workDir: File

    private val runtimes = ConcurrentHashMap<String, MornyeQuickJsRuntime>()
    private val runtimeLock = Any()
    @Volatile private var lastStartupRefreshMs: Long = 0L
    @Volatile var onSilentReverifyNeeded: ((String) -> Unit)? = null

    private val _installed = MutableStateFlow<List<MornyeInstalledExtension>>(emptyList())
    val installed: StateFlow<List<MornyeInstalledExtension>> = _installed.asStateFlow()

    private val _playOrder = MutableStateFlow<List<String>>(emptyList())
    val playOrder: StateFlow<List<String>> = _playOrder.asStateFlow()

    sealed interface VerifyStart {
        data object Ready : VerifyStart
        data class Page(val url: String) : VerifyStart
        data object Refused : VerifyStart
        data class Failed(val reason: String) : VerifyStart
    }

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        rootDir = File(appContext.filesDir, "mornye_extensions").apply { mkdirs() }
        workDir = File(appContext.cacheDir, "mornye_work").apply { mkdirs() }
        prefs = EncryptedPrefs.open(appContext, PREFS_ENC, PREFS_PLAIN)
        MornyeSessionManager.init(appContext)
        MornyeRepositoryManager.init(appContext)

        val stored = decodeInstalled()
        val storedOrder = decodeOrder()
        val loaded = stored.mapNotNull { record ->
            val dir = extensionDir(record.id)
            val mFile = File(dir, "manifest.json")
            val jsFile = File(dir, "index.js")
            if (!mFile.isFile || !jsFile.isFile) return@mapNotNull null
            val manifest = runCatching { MornyeParsedManifest.parse(mFile.readText()) }.getOrNull() ?: return@mapNotNull null
            val settings = loadRawSettings(record.id, manifest)
            val access = MornyeSessionManager.accessState(record.id, manifest, settings)
            MornyeInstalledExtension(
                record = record,
                manifest = manifest,
                access = access,
                exportedMethods = runtimes[record.id]?.exportedMethods.orEmpty(),
            )
        }
        val orderedIds = reconcileOrder(storedOrder, loaded.map { it.id })
        _playOrder.value = orderedIds
        _installed.value = sortByOrder(loaded, orderedIds)
    }

    private fun extensionDir(id: String): File =
        File(rootDir, id.replace(Regex("[^a-zA-Z0-9._-]"), "_"))

    private fun decodeInstalled(): List<MornyeInstalledRecord> {
        if (!::prefs.isInitialized) return emptyList()
        val raw = prefs.getString(KEY_INSTALLED, null) ?: return emptyList()
        return runCatching {
            MornyeJson.decodeFromString(ListSerializer(MornyeInstalledRecord.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun decodeOrder(): List<String> {
        if (!::prefs.isInitialized) return emptyList()
        val raw = prefs.getString(KEY_PLAY_ORDER, null) ?: return emptyList()
        return runCatching {
            MornyeJson.decodeFromString(ListSerializer(String.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun reconcileOrder(saved: List<String>, installedIds: List<String>): List<String> {
        val valid = installedIds.toSet()
        val existing = saved.filter { it in valid }.distinct()
        val missing = installedIds.filterNot { it in existing.toSet() }
        return existing + missing
    }

    private fun sortByOrder(list: List<MornyeInstalledExtension>, order: List<String>): List<MornyeInstalledExtension> {
        val idx = order.withIndex().associate { it.value to it.index }
        return list.sortedWith(compareBy<MornyeInstalledExtension> { idx[it.id] ?: Int.MAX_VALUE }.thenBy { it.displayName })
    }

    private fun persistState(list: List<MornyeInstalledExtension>, order: List<String> = _playOrder.value) {
        val reconciledOrder = reconcileOrder(order, list.map { it.id })
        val sorted = sortByOrder(list, reconciledOrder).mapIndexed { i, ext ->
            ext.copy(record = ext.record.copy(playOrder = i))
        }
        _playOrder.value = reconciledOrder
        _installed.value = sorted
        if (::prefs.isInitialized) {
            prefs.edit()
                .putString(KEY_INSTALLED, MornyeJson.encodeToString(ListSerializer(MornyeInstalledRecord.serializer()), sorted.map { it.record }))
                .putString(KEY_PLAY_ORDER, MornyeJson.encodeToString(ListSerializer(String.serializer()), reconciledOrder))
                .apply()
        }
    }

    fun refreshAccessStates() {
        val updated = _installed.value.map { ext ->
            val settings = loadRawSettings(ext.id, ext.manifest)
            ext.copy(
                access = MornyeSessionManager.accessState(ext.id, ext.manifest, settings),
                exportedMethods = runtimes[ext.id]?.exportedMethods ?: ext.exportedMethods,
            )
        }
        _installed.value = updated
    }

    suspend fun installFromCatalogue(repositoryId: String, extensionId: String): Result<MornyeInstalledExtension> =
        withContext(Dispatchers.IO) {
            runCatching {
                val entry = MornyeRepositoryManager.findEntry(repositoryId, extensionId)
                    ?: throw IllegalArgumentException("Extension not found in repository")
                val bytes = MornyeRepositoryManager.downloadPackage(entry.downloadUrl, entry.sha256).getOrThrow()
                val unpacked = MornyePackageParser.read(bytes)
                installUnpacked(unpacked, repositoryId = repositoryId, iconUrl = entry.iconUrl)
            }
        }

    suspend fun installFromUrl(url: String): Result<MornyeInstalledExtension> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = MornyeRepositoryManager.downloadPackage(url, expectedSha256 = null).getOrThrow()
            val unpacked = MornyePackageParser.read(bytes)
            installUnpacked(unpacked, repositoryId = null, iconUrl = null)
        }
    }

    suspend fun installFromUri(uri: Uri): Result<MornyeInstalledExtension> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MornyePackageParser.MAX_PACKAGE_BYTES) {
                        throw IllegalArgumentException("Package exceeds 32 MB")

import kotlinx.coroutines.awaitAll
                    }
                }
                out.toByteArray()
            } ?: throw IllegalStateException("Could not open selected package file")

import kotlinx.coroutines.awaitAll
            val unpacked = MornyePackageParser.read(bytes)
            installUnpacked(unpacked, repositoryId = null, iconUrl = null)
        }
    }

    private suspend fun installUnpacked(
        pkg: MornyeUnpackedPackage,
        repositoryId: String?,
        iconUrl: String?,
    ): MornyeInstalledExtension {
        val id = pkg.manifest.name
        closeRuntime(id)
        val dir = extensionDir(id)
        if (dir.exists()) {
            // Preserve data/files subfolder if updating
            File(dir, "manifest.json").delete()
            File(dir, "index.js").delete()
        }
        dir.mkdirs()
        File(dir, "manifest.json").writeText(pkg.manifestJson)
        File(dir, "index.js").writeText(pkg.script)
        pkg.extraFiles.forEach { (rel, bytes) ->
            val target = File(dir, rel)
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
        }

        val existing = _installed.value.firstOrNull { it.id == id }
        val record = MornyeInstalledRecord(
            id = id,
            name = pkg.manifest.name,
            displayName = pkg.manifest.displayName,
            version = pkg.manifest.version,
            description = pkg.manifest.description,
            enabled = existing?.enabled ?: true,
            playOrder = existing?.record?.playOrder ?: _installed.value.size,
            sha256 = pkg.sha256,
            repositoryId = repositoryId ?: existing?.record?.repositoryId,
            iconUrl = iconUrl ?: existing?.record?.iconUrl,
            installedAtMs = System.currentTimeMillis(),
        )

        val settings = loadRawSettings(id, pkg.manifest)
        // Warm runtime to extract exported method list
        val rt = getOrCreateRuntime(id, pkg.manifest, pkg.script)
        val methods = rt?.ensureLoaded(settings)?.getOrDefault(emptySet()).orEmpty()

        // Proactively try signed-session bootstrap once if silent bootstrap succeeds
        pkg.manifest.signedSession?.let { ss ->
            runCatching { MornyeSessionManager.bootstrapSignedSession(id, ss) }
        }

        val access = MornyeSessionManager.accessState(id, pkg.manifest, settings)
        val installedExt = MornyeInstalledExtension(
            record = record,
            manifest = pkg.manifest,
            access = access,
            exportedMethods = methods,
        )

        val nextList = _installed.value.filterNot { it.id == id } + installedExt
        val nextOrder = if (id in _playOrder.value) _playOrder.value else (_playOrder.value + id)
        persistState(nextList, nextOrder)
        return installedExt
    }

    fun setEnabled(id: String, enabled: Boolean) {
        if (!enabled) closeRuntime(id)
        val updated = _installed.value.map { ext ->
            if (ext.id == id) ext.copy(record = ext.record.copy(enabled = enabled)) else ext
        }
        persistState(updated)
    }

    fun setPlayOrder(orderedIds: List<String>) {
        val updated = reconcileOrder(orderedIds, _installed.value.map { it.id })
        persistState(_installed.value, updated)
    }

    fun movePlayOrder(id: String, toIndex: Int) {
        val current = _playOrder.value.toMutableList()
        val from = current.indexOf(id)
        if (from < 0) return
        val clamped = toIndex.coerceIn(0, current.lastIndex)
        if (from == clamped) return
        val moved = current.removeAt(from)
        current.add(clamped, moved)
        setPlayOrder(current)
    }

    fun nudgePlayOrder(id: String, up: Boolean) {
        val current = _playOrder.value
        val idx = current.indexOf(id)
        if (idx < 0) return
        val target = if (up) idx - 1 else idx + 1
        if (target !in current.indices) return
        movePlayOrder(id, target)
    }

    fun remove(id: String) {
        closeRuntime(id)
        _installed.value.firstOrNull { it.id == id }?.let { ext ->
            MornyeSessionManager.clearSession(id, ext.manifest)
        }
        runCatching { extensionDir(id).deleteRecursively() }
        if (::prefs.isInitialized) {
            prefs.edit().remove("settings_$id").apply()
        }
        val remaining = _installed.value.filterNot { it.id == id }
        val nextOrder = _playOrder.value.filterNot { it == id }
        persistState(remaining, nextOrder)
    }

    // ---- Per-extension settings & actions ----

    fun loadRawSettings(id: String, manifest: MornyeParsedManifest): JsonObject {
        val defaults = LinkedHashMap<String, JsonElement>()
        for (field in manifest.settings) {
            if (field.type == MornyeSettingField.FieldType.BUTTON) continue
            field.defaultValue?.let { defaults[field.key] = it }
        }
        if (::prefs.isInitialized) {
            val raw = prefs.getString("settings_$id", null)
            val savedObj = raw?.let { runCatching { MornyeJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            savedObj?.forEach { (k, v) ->
                val isBlankStr = (v as? JsonPrimitive)?.isString == true && v.content.isBlank()
                if (!isBlankStr) {
                    defaults[k] = v
                }
            }
        }
        if (manifest.providerKey.contains("tidal", ignoreCase = true)) {
            if (!defaults.containsKey("countryCode")) {
                defaults["countryCode"] = JsonPrimitive("US")
            }
            val defaultHifiApi = "https://triton.squid.wtf"
            for (field in manifest.settings) {
                if (field.secret || field.type == MornyeSettingField.FieldType.CHECKBOX || field.type == MornyeSettingField.FieldType.NUMBER || field.type == MornyeSettingField.FieldType.BUTTON) continue
                val keyLower = field.key.lowercase(Locale.ROOT)
                if ("endpoint" in keyLower || "api" in keyLower || "url" in keyLower || "instance" in keyLower || "host" in keyLower) {
                    val cur = (defaults[field.key] as? JsonPrimitive)?.content?.trim().orEmpty()
                    if (cur.isBlank()) {
                        val fallbackVal = field.options.firstOrNull { it.value.isNotBlank() }?.value ?: defaultHifiApi
                        defaults[field.key] = JsonPrimitive(fallbackVal)
                    }
                }
            }
        }
        return JsonObject(defaults)
    }

    fun getSettingValues(id: String): Map<String, String> {
        val ext = _installed.value.firstOrNull { it.id == id } ?: return emptyMap()
        val obj = loadRawSettings(id, ext.manifest)
        val out = LinkedHashMap<String, String>()
        for (field in ext.manifest.settings) {
            val el = obj[field.key]
            out[field.key] = when {
                el == null || el is JsonNull -> ""
                el is JsonPrimitive -> el.content
                else -> el.toString()
            }
        }
        obj.str("downloadQuality")?.let { out["downloadQuality"] = it }
        return out
    }

    fun saveSettings(id: String, updates: Map<String, String>) {
        val ext = _installed.value.firstOrNull { it.id == id } ?: return
        val merged = loadRawSettings(id, ext.manifest).toMutableMap()
        val fieldsByKey = ext.manifest.settings.associateBy { it.key }
        updates.forEach { (k, rawVal) ->
            val field = fieldsByKey[k]
            if (field?.secret == true && rawVal.isEmpty()) {
                // Keep saved secret if left untouched
                return@forEach
            }
            merged[k] = when (field?.type) {
                MornyeSettingField.FieldType.CHECKBOX -> JsonPrimitive(rawVal.equals("true", true))
                MornyeSettingField.FieldType.NUMBER -> {
                    val d = rawVal.trim().toDoubleOrNull()
                    if (d != null) {
                        if (d % 1.0 == 0.0) JsonPrimitive(d.toLong()) else JsonPrimitive(d)
                    } else JsonPrimitive(rawVal)
                }
                else -> JsonPrimitive(rawVal)
            }
        }
        if (::prefs.isInitialized) {
            prefs.edit().putString("settings_$id", JsonObject(merged).toString()).apply()
        }
        closeRuntime(id)
        refreshAccessStates()
    }

    suspend fun runAction(id: String, actionName: String): Result<String?> = withContext(Dispatchers.IO) {
        val ext = _installed.value.firstOrNull { it.id == id }
            ?: return@withContext Result.failure(IllegalStateException("Extension not found"))
        val settings = loadRawSettings(id, ext.manifest)
        val rt = getOrCreateRuntime(id, ext.manifest)
            ?: return@withContext Result.failure(IllegalStateException("Extension files missing"))
        rt.ensureLoaded(settings).getOrElse { return@withContext Result.failure(it) }
        val res = rt.callFunction(actionName, emptyList(), settings, timeoutMs = 20_000L)
            .getOrElse { return@withContext Result.failure(it) }
        refreshAccessStates()
        val obj = res as? JsonObject
        val openAuth = obj?.str("open_auth_url")
        if (!openAuth.isNullOrBlank()) {
            Result.success("OPEN_AUTH:$openAuth")
        } else {
            val ok = obj?.get("success")?.let { (it as? JsonPrimitive)?.booleanOrNull } != false
            val msg = if (ok) obj?.str("message") else (obj?.str("error") ?: obj?.str("message"))
            if (ok) Result.success(msg) else Result.failure(IllegalStateException(msg ?: "Action failed"))
        }
    }

    /**
     * Runs a fast live diagnostic probe against [id] using a reference query
     * and returns a human-readable status message or exact failure root cause.
     */
    suspend fun testExtension(id: String): Result<String> = withContext(Dispatchers.IO) {
        val ext = _installed.value.firstOrNull { it.id == id }
            ?: return@withContext Result.failure(IllegalStateException("Extension not found"))
        val settings = loadRawSettings(id, ext.manifest)
        val rt = getOrCreateRuntime(id, ext.manifest)
            ?: return@withContext Result.failure(IllegalStateException("Extension files missing"))
        val startedMs = System.currentTimeMillis()
        rt.ensureLoaded(settings).getOrElse { err ->
            return@withContext Result.failure(IllegalStateException("JS load error: ${err.message ?: "unknown"}"))
        }
        val (searchFn, searchArgs) = when {
            "customSearch" in rt.exportedMethods -> "customSearch" to listOf(
                JsonPrimitive("Daft Punk Get Lucky"),
            )
            "matchTrack" in rt.exportedMethods -> "matchTrack" to listOf(
                buildJsonObject {
                    put("title", "Get Lucky")
                    put("artist", "Daft Punk")
                    put("album", "Random Access Memories")
                    put("duration", 248)
                    put("duration_ms", 248_000)
                },
            )
            "searchTracks" in rt.exportedMethods -> "searchTracks" to listOf(
                JsonPrimitive("Daft Punk Get Lucky"),
                JsonPrimitive(10),
            )
            "search" in rt.exportedMethods -> "search" to listOf(
                JsonPrimitive("Daft Punk Get Lucky"),
            )
            else -> return@withContext Result.failure(
                IllegalStateException("No search/searchTracks/customSearch/matchTrack export found (${rt.exportedMethods.joinToString()})"),
            )
        }
        val res = rt.callFunction(
            searchFn,
            searchArgs,
            settings,
            timeoutMs = 15_000L,
        ).getOrElse { err ->
            val msg = err.message.orEmpty()
            val diagnosed = when {
                msg.contains("401") || msg.contains("403") -> "Auth error (401/403) — tap Verify"
                msg.contains("timeout", ignoreCase = true) -> "Network timeout"
                else -> "JS error: ${msg.ifBlank { "unknown" }}"
            }
            return@withContext Result.failure(IllegalStateException(diagnosed))
        }
        fun countTracks(el: JsonElement?): Int = when (el) {
            is JsonArray -> el.size
            is JsonObject -> {
                val tracksObj = el["tracks"] as? JsonObject
                (el["tracks"] as? JsonArray)?.size
                    ?: (tracksObj?.get("items") as? JsonArray)?.size
                    ?: (el["items"] as? JsonArray)?.size
                    ?: (el["results"] as? JsonArray)?.size
                    ?: (el["data"] as? JsonArray)?.size
                    ?: if (el["track"] is JsonObject) 1 else null
                    ?: if (
                        el.containsKey("id") || el.containsKey("asin") ||
                        el.containsKey("trackId") || el.containsKey("name") || el.containsKey("title")
                    ) 1 else 0
            }
            else -> 0
        }
        var count = countTracks(res)
        if (count == 0 && searchFn != "matchTrack" && "matchTrack" in rt.exportedMethods) {
            val matchRes = rt.callFunction(
                "matchTrack",
                listOf(
                    buildJsonObject {
                        put("title", "Get Lucky")
                        put("artist", "Daft Punk")
                        put("album", "Random Access Memories")
                        put("duration", 248)
                        put("duration_ms", 248_000)
                    },
                ),
                settings,
                timeoutMs = 15_000L,
            ).getOrNull()
            count = countTracks(matchRes)
        }
        if (count == 0 && searchFn != "search" && "search" in rt.exportedMethods) {
            val sRes = rt.callFunction(
                "search",
                listOf(JsonPrimitive("Daft Punk Get Lucky")),
                settings,
                timeoutMs = 15_000L,
            ).getOrNull()
            count = countTracks(sRes)
        }
        if (count > 0) {
            val streamRes = runCatching {
                rt.resolveStream(
                    queryTitle = "Get Lucky",
                    queryArtist = "Daft Punk",
                    isrc = null,
                    durationSec = 248,
                    settingsJson = settings,
                    wantsLossless = true,
                    wantsAtmos = false,
                    streamOnly = true,
                    timeoutMs = 15_000L,
                )
            }.getOrElse { Result.failure(it) }
            val totalElapsedSec = (System.currentTimeMillis() - startedMs) / 1000.0
            val stream = streamRes.getOrNull()
            if (stream != null && (stream.url.isNotBlank() || !stream.localFilePath.isNullOrBlank())) {
                val fmtLabel = buildString {
                    append((stream.codec ?: if (stream.isLossless) "FLAC" else "STREAM").uppercase(Locale.ROOT))
                    stream.bitDepth?.let { append(" ${it}bit") }
                    stream.sampleRateHz?.let { append(" ${it / 1000}kHz") }
                }
                Result.success("OK · Matched $count track(s) · Stream ready ($fmtLabel) in ${"%.1f".format(totalElapsedSec)}s")
            } else {
                val step2Err = streamRes.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "no stream URL returned"
                Result.failure(IllegalStateException("Matched $count track(s), but stream failed: $step2Err"))
            }
        } else {
            Result.failure(IllegalStateException("No search results returned"))
        }
    }

    // ---- Verification flow ----

    suspend fun beginVerification(id: String): VerifyStart = withContext(Dispatchers.IO) {
        val ext = _installed.value.firstOrNull { it.id == id }
            ?: return@withContext VerifyStart.Failed("Extension not found")
        val urlRes = MornyeSessionManager.getVerifyUrl(id, ext.manifest)
        val url = urlRes.getOrElse { err ->
            return@withContext VerifyStart.Failed(err.message ?: "Verification could not start")
        }
        if (url == null) {
            refreshAccessStates()
            return@withContext VerifyStart.Ready
        }
        if (!url.startsWith("https://", ignoreCase = true)) {
            return@withContext VerifyStart.Refused
        }
        VerifyStart.Page(url)
    }

    fun isVerifyCallback(id: String, url: String): Boolean =
        MornyeSessionManager.isCallbackUrl(id, url)

    suspend fun completeVerification(
        id: String,
        callbackUrl: String?,
        capturedCookies: Map<String, String> = emptyMap(),
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        val ext = _installed.value.firstOrNull { it.id == id }
            ?: return@withContext Result.failure(IllegalStateException("Extension not found"))
        capturedCookies.forEach { (pageUrl, cookieHeader) ->
            MornyeSessionManager.saveWebViewCookies(id, pageUrl, cookieHeader)
        }
        val res = if (!callbackUrl.isNullOrBlank()) {
            MornyeSessionManager.handleCallbackUrl(id, ext.manifest, callbackUrl)
        } else {
            // Even when closed without callback redirect, re-check if session became valid
            Result.success(MornyeSessionManager.isVerified(id, ext.manifest))
        }
        refreshAccessStates()
        res
    }

    fun signOut(id: String) {
        val ext = _installed.value.firstOrNull { it.id == id } ?: return
        MornyeSessionManager.clearSession(id, ext.manifest)
        closeRuntime(id)
        refreshAccessStates()
    }

    // ---- Playback & Download resolution in Play Order ----

    fun readyPlayableExtensions(): List<MornyeInstalledExtension> {
        val ready = _installed.value.filter { it.enabled && it.access.ready && it.isPlayable }
        val unified = com.music.bitchord.data.sources.SourceRegistry.unifiedOrder.value
        if (unified.isEmpty()) return ready
        val idx = unified.withIndex().associate { it.value to it.index }
        return ready.sortedBy { idx["${com.music.bitchord.data.sources.SourceRegistry.MORNYE_KEY_PREFIX}${it.id}"] ?: Int.MIN_VALUE }
    }

    fun readyLyricsExtensions(): List<MornyeInstalledExtension> =
        _installed.value.filter { it.enabled && it.access.ready && it.manifest.isLyricsProvider }

    /**
     * Unified stream resolver used by `Test`, [SourceResolver] (live playback & upgrade),
     * and [DownloadFormatResolver] (`Select Audio Format & Size` sheet).
     * Runs all enabled & Ready Mornye extensions (or [extension] if specified) in parallel
     * through the exact same Step-1 + Step-2 pipeline and invokes [onStreamResolved] as each finishes.
     */
    suspend fun resolveStreamsForSong(
        title: String,
        artist: String,
        album: String? = null,
        durationSec: Int? = null,
        isrc: String? = null,
        wantsLossless: Boolean = true,
        wantsAtmos: Boolean = false,
        forDownload: Boolean = true,
        timeoutPerExtensionMs: Long = 11_000L,
        extension: MornyeInstalledExtension? = null,
        onStreamResolved: (suspend (MornyeResolvedStream) -> Unit)? = null,
    ): List<MornyeResolvedStream> = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext emptyList()
        val candidates = if (extension != null) listOf(extension) else readyPlayableExtensions()
        if (candidates.isEmpty()) return@withContext emptyList()

        coroutineScope {
            candidates.map { ext ->
                async(Dispatchers.IO) {
                    val stream = withTimeoutOrNull(timeoutPerExtensionMs + 500L) {
                        resolveStreamForExtension(
                            ext = ext,
                            title = title,
                            artist = artist,
                            album = album,
                            isrc = isrc,
                            durationSec = durationSec,
                            wantsLossless = wantsLossless,
                            wantsAtmos = wantsAtmos,
                            forDownload = forDownload,
                            timeoutMs = timeoutPerExtensionMs,
                        )
                    }
                    if (stream != null && stream.url.isNotBlank()) {
                        onStreamResolved?.invoke(stream)
                        stream
                    } else {
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    /**
     * Races all enabled and Ready Mornye extensions concurrently in parallel, returning
     * as soon as the fastest provider produces a valid stream (cancelling slower ones).
     * Falls back sequentially only if needed; skips unverified/disabled extensions.
     */
    suspend fun resolveFastestStreamInParallel(
        title: String,
        artist: String,
        isrc: String?,
        durationSec: Int?,
        wantsLossless: Boolean,
        wantsAtmos: Boolean,
        forDownload: Boolean,
        timeoutPerExtensionMs: Long = 4_500L,
    ): MornyeResolvedStream? = withContext(Dispatchers.IO) {
        val candidates = readyPlayableExtensions()
        if (candidates.isEmpty() || title.isBlank()) return@withContext null
        if (candidates.size == 1) {
            return@withContext resolveStreamForExtension(
                ext = candidates.first(),
                title = title,
                artist = artist,
                isrc = isrc,
                durationSec = durationSec,
                wantsLossless = wantsLossless,
                wantsAtmos = wantsAtmos,
                forDownload = forDownload,
                timeoutMs = timeoutPerExtensionMs,
            )
        }

        withTimeoutOrNull(timeoutPerExtensionMs) {
            coroutineScope {
                val results = Channel<Pair<Int, MornyeResolvedStream?>>(candidates.size)
                candidates.forEachIndexed { idx, ext ->
                    launch(Dispatchers.IO) {
                        val stream = resolveStreamForExtension(
                            ext = ext,
                            title = title,
                            artist = artist,
                            isrc = isrc,
                            durationSec = durationSec,
                            wantsLossless = wantsLossless,
                            wantsAtmos = wantsAtmos,
                            forDownload = forDownload,
                            timeoutMs = timeoutPerExtensionMs,
                        )
                        results.trySend(idx to stream)
                    }
                }
                var bestFallback: MornyeResolvedStream? = null
                repeat(candidates.size) {
                    val (_, stream) = results.receive()
                    if (stream != null && stream.url.isNotBlank()) {
                        val isIdeal = !wantsLossless || stream.isLossless || stream.isAtmos
                        if (isIdeal) {
                            coroutineContext.cancelChildren()
                            return@coroutineScope stream
                        }
                        if (bestFallback == null) bestFallback = stream
                    }
                }
                bestFallback
            }
        }
    }

    /**
     * Runs once per foreground session (debounced to 90s): refreshes Mornye repositories
     * and silently re-verifies any enabled extension whose session expired or needs Turnstile.
     */
    suspend fun runStartupRefreshAndReverify(
        onRequestSilentWebView: suspend (extId: String, pageUrl: String) -> Boolean,
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (now - lastStartupRefreshMs < 90_000L) return@withContext
        lastStartupRefreshMs = now

        runCatching { MornyeRepositoryManager.refreshAll() }

        val enabledExts = _installed.value.filter { it.enabled }
        for (ext in enabledExts) {
            val ss = ext.manifest.signedSession
            if (ss != null && (!ext.access.ready || !MornyeSessionManager.isVerified(ext.id, ext.manifest))) {
                val bootOk = runCatching {
                    MornyeSessionManager.bootstrapSignedSession(ext.id, ss).getOrDefault(false)
                }.getOrDefault(false)
                if (!bootOk) {
                    when (val start = beginVerification(ext.id)) {
                        is VerifyStart.Page -> runCatching { onRequestSilentWebView(ext.id, start.url) }
                        else -> Unit
                    }
                }
            }
        }
        refreshAccessStates()
    }

    /**
     * Queries enabled and Ready Mornye extensions strictly in Play Order (top to bottom).
     * Stops at the first extension that returns a playable stream; seamlessly skips unverified,
     * disabled, or failing extensions.
     */
    suspend fun resolveStreamInPlayOrder(
        title: String,
        artist: String,
        isrc: String?,
        durationSec: Int?,
        wantsLossless: Boolean,
        wantsAtmos: Boolean,
        forDownload: Boolean,
        timeoutPerExtensionMs: Long = 12_000L,
    ): MornyeResolvedStream? = withContext(Dispatchers.IO) {
        val candidates = readyPlayableExtensions()
        if (candidates.isEmpty() || title.isBlank()) return@withContext null

        for (ext in candidates) {
            val stream = resolveStreamForExtension(
                ext = ext,
                title = title,
                artist = artist,
                isrc = isrc,
                durationSec = durationSec,
                wantsLossless = wantsLossless,
                wantsAtmos = wantsAtmos,
                forDownload = forDownload,
                timeoutMs = timeoutPerExtensionMs,
            )
            if (stream != null && stream.url.isNotBlank()) {
                return@withContext stream
            }
        }
        null
    }

    suspend fun resolveStreamForExtension(
        ext: MornyeInstalledExtension,
        title: String,
        artist: String,
        isrc: String?,
        durationSec: Int?,
        wantsLossless: Boolean,
        wantsAtmos: Boolean,
        forDownload: Boolean,
        timeoutMs: Long = 12_000L,
        album: String? = null,
    ): MornyeResolvedStream? = withContext(Dispatchers.IO) {
        if (!ext.enabled || !ext.access.ready || !ext.isPlayable || title.isBlank()) return@withContext null
        try {
            val settings = loadRawSettings(ext.id, ext.manifest)
            val rt = getOrCreateRuntime(ext.id, ext.manifest) ?: return@withContext null
            val res = rt.resolveStream(
                queryTitle = title,
                queryArtist = artist,
                isrc = isrc,
                durationSec = durationSec,
                settingsJson = settings,
                wantsLossless = wantsLossless,
                wantsAtmos = wantsAtmos,
                streamOnly = !forDownload,
                timeoutMs = timeoutMs,
                album = album,
            )
            if (res.isFailure) {
                val err = res.exceptionOrNull()?.message.orEmpty()
                if ("VERIFY_REQUIRED" in err || "401" in err || "403" in err) {
                    refreshAccessStates()
                    onSilentReverifyNeeded?.invoke(ext.id)
                }
                Log.w(TAG, "Extension ${ext.id} failed for '$title': $err")
                null
            } else {
                res.getOrNull()?.takeIf { it.url.isNotBlank() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Extension ${ext.id} threw for '$title': ${e.message}")
            null
        }
    }

    suspend fun resolveLyricsInPlayOrder(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        isrc: String?,
        timeoutMs: Long = 7_000L,
    ): MornyeLyricsResult? = withContext(Dispatchers.IO) {
        val candidates = readyLyricsExtensions()
        if (candidates.isEmpty() || title.isBlank()) return@withContext null
        for (ext in candidates) {
            val res = runCatching {
                val settings = loadRawSettings(ext.id, ext.manifest)
                val rt = getOrCreateRuntime(ext.id, ext.manifest) ?: return@runCatching null
                rt.getLyrics(title, artist, album, durationMs, isrc, settings, timeoutMs).getOrNull()
            }.getOrNull()
            if (res != null) return@withContext res
        }
        null
    }

    // ---- Runtime lifecycle ----

    private fun getOrCreateRuntime(
        id: String,
        manifest: MornyeParsedManifest,
        scriptOverride: String? = null,
    ): MornyeQuickJsRuntime? {
        runtimes[id]?.let { return it }
        synchronized(runtimeLock) {
            runtimes[id]?.let { return it }
            val script = scriptOverride ?: runCatching {
                File(extensionDir(id), "index.js").takeIf { it.isFile }?.readText()
            }.getOrNull() ?: return null
            val rt = MornyeQuickJsRuntime(
                context = appContext,
                extensionId = id,
                manifest = manifest,
                script = script,
                filesRoot = File(extensionDir(id), "files"),
                cacheWorkRoot = File(workDir, id),
            )
            runtimes[id] = rt
            return rt
        }
    }

    fun closeRuntime(id: String) {
        runtimes.remove(id)?.let { runCatching { it.close() } }
    }
}
