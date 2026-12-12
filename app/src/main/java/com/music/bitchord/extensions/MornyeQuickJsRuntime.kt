package com.music.bitchord.extensions

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.FunctionBinding
import com.dokar.quickjs.binding.define
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.DebugLog as Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sandboxed QuickJS execution engine for Mornye `.sflx` extensions.
 *
 * Uses UMtify's already-bundled `io.github.dokar3:quickjs-kt-android` (`libquickjs.so`)
 * with Mornye's full JS host prelude (`registerExtension`, `settings`, `storage`,
 * `credentials`, `http`, `fetch`, `auth`, `session`, `file`, `gobackend`, `matching`,
 * `url`, `utils`, `btoa`/`atob`, `TextEncoder`/`TextDecoder`, `URL`/`URLSearchParams`).
 */
class MornyeQuickJsRuntime(
    private val context: Context,
    private val extensionId: String,
    private val manifest: MornyeParsedManifest,
    private val script: String,
    private val filesRoot: File,
    private val cacheWorkRoot: File,
) : AutoCloseable {

    private val storagePrefs: SharedPreferences by lazy {
        EncryptedPrefs.open(
            context.applicationContext,
            "mornye_storage_${extensionId.replace(Regex("[^a-zA-Z0-9._-]"), "_")}",
            "mornye_storage_plain_${extensionId.replace(Regex("[^a-zA-Z0-9._-]"), "_")}",
        )
    }

    private val rng = SecureRandom()
    private val vmMutex = Mutex()
    private var qjs: QuickJs? = null
    private var initializedSettingsHash: Int = 0
    @Volatile var exportedMethods: Set<String> = emptySet()
        private set

    private data class CaptureContext(
        val streamOnly: Boolean,
        val cancelled: AtomicBoolean,
        val startedMs: Long = System.currentTimeMillis(),
        val resolutionBudgetMs: Long = 60_000L,
        var capturedDirectUrl: String? = null,
        var capturedHeaders: Map<String, String> = emptyMap(),
        var capturedTotalBytes: Long = -1L,
        var usedSegmentsOrTransform: Boolean = false,
        var stubbedFileSizes: MutableMap<String, Long> = ConcurrentHashMap(),
        val activeGrants: MutableList<File> = mutableListOf(),
    )

    private val currentCapture = ThreadLocal<CaptureContext?>()

    init {
        filesRoot.mkdirs()
        cacheWorkRoot.mkdirs()
    }

    suspend fun ensureLoaded(settingsJson: JsonObject, timeoutMs: Long = 15_000L): Result<Set<String>> =
        withContext(Dispatchers.Default) {
            runCatching {
                val res = withTimeoutOrNull(timeoutMs) {
                    vmMutex.withLock {
                        ensureEngineLocked(settingsJson)
                    }
                } ?: throw IllegalStateException("Extension initialization timed out")
                res
            }
        }

    private suspend fun ensureEngineLocked(settingsJson: JsonObject): Set<String> {
        val settingsHash = settingsJson.toString().hashCode()
        val existing = qjs
        if (existing != null && initializedSettingsHash == settingsHash) {
            return exportedMethods
        }
        existing?.let { runCatching { it.close() } }
        qjs = null

        val engine = QuickJs.create(Dispatchers.Default)
        engine.maxStackSize = 1024 * 1024L
        try {
            engine.define("__mornyeBridge") {
                function("call", object : FunctionBinding<String> {
                    override fun invoke(args: Array<Any?>): String {
                        val method = args.getOrNull(0)?.toString().orEmpty()
                        val rawArgs = args.getOrNull(1)?.toString() ?: "[]"
                        return handleBridgeCall(method, rawArgs)
                    }
                })
            }

            val configJson = buildJsonObject {
                put("permissions", buildJsonObject {
                    put("network", buildJsonArray { manifest.permissions.networkHosts.forEach { add(JsonPrimitive(it)) } })
                    put("storage", manifest.permissions.storage)
                    put("file", manifest.permissions.file)
                })
                put("signedSession", manifest.signedSessionRaw ?: JsonNull)
                put("settings", settingsJson)
                put("rawFfmpeg", manifest.capabilities["rawFfmpeg"] ?: JsonNull)
            }.toString()

            engine.evaluate<String>(
                """
                var __mornyeRuntime = ($MORNYE_PRELUDE)(function(m, a) { return __mornyeBridge.call(m, a); }, $configJson);
                'ok';
                """.trimIndent()
            )

            engine.evaluate<String>(
                """
                var __mornye_load_error = null;
                try {
                    $script
                } catch (e) {
                    __mornye_load_error = (e && e.stack) ? String(e.stack) : String(e && e.message ? e.message : e);
                }
                'loaded';
                """.trimIndent()
            )

            val loadErr = engine.evaluate<String>("__mornye_load_error || ''")
            if (loadErr.isNotBlank()) {
                throw IllegalStateException("Script error: ${loadErr.take(300)}")
            }

            val methodsRaw = engine.evaluate<String>("__mornyeRuntime.methods()")
            val methods = runCatching {
                (MornyeJson.parseToJsonElement(methodsRaw) as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    ?.toSet()
                    .orEmpty()
            }.getOrDefault(emptySet())

            if ("initialize" in methods) {
                val initCtx = buildJsonObject {
                    settingsJson.forEach { (k, v) -> put(k, v) }
                    if (!settingsJson.containsKey("appVersion")) put("appVersion", "5.3.0")
                    manifest.signedSession?.let { ss ->
                        put("session", MornyeSessionManager.sessionStatus(extensionId, ss))
                    }
                }
                val initArg = JsonArray(listOf(initCtx)).toString()
                invokeOnEngine(engine, "initialize", initArg)
            }

            qjs = engine
            exportedMethods = methods
            initializedSettingsHash = settingsHash
            return methods
        } catch (e: Throwable) {
            runCatching { engine.close() }
            throw e
        }
    }

    suspend fun callFunction(
        functionName: String,
        args: List<JsonElement>,
        settingsJson: JsonObject,
        timeoutMs: Long = 25_000L,
        streamOnly: Boolean = false,
        workDir: File? = null,
    ): Result<JsonElement> = withContext(Dispatchers.Default) {
        val cancelled = AtomicBoolean(false)
        val capture = CaptureContext(
            streamOnly = streamOnly,
            cancelled = cancelled,
            resolutionBudgetMs = timeoutMs,
        )
        if (workDir != null) {
            workDir.mkdirs()
            capture.activeGrants.add(workDir)
        }
        try {
            val result = withTimeoutOrNull(timeoutMs) {
                vmMutex.withLock {
                    val engine = qjs
                    val needInit = engine == null || initializedSettingsHash != settingsJson.toString().hashCode()
                    if (needInit) {
                        ensureEngineLocked(settingsJson)
                    }
                    val activeEngine = qjs ?: error("Runtime not initialized")
                    currentCapture.set(capture)
                    try {
                        val packedArgs = JsonArray(args).toString()
                        val raw = invokeOnEngine(activeEngine, functionName, packedArgs)
                        MornyeJson.parseToJsonElement(raw)
                    } finally {
                        currentCapture.remove()
                    }
                }
            } ?: run {
                cancelled.set(true)
                return@withContext Result.failure(IllegalStateException("$extensionId.$functionName timed out"))
            }
            Result.success(result)
        } catch (e: CancellationException) {
            cancelled.set(true)
            throw e
        } catch (e: Throwable) {
            cancelled.set(true)
            Result.failure(e)
        }
    }

    /**
     * Resolves a track to either a direct stream URL + headers or a ready local file on disk.
     */
    suspend fun resolveStream(
        queryTitle: String,
        queryArtist: String,
        isrc: String?,
        durationSec: Int?,
        settingsJson: JsonObject,
        wantsLossless: Boolean,
        wantsAtmos: Boolean,
        streamOnly: Boolean,
        timeoutMs: Long,
        album: String? = null,
    ): Result<MornyeResolvedStream?> {
        val methodsRes = ensureLoaded(settingsJson, timeoutMs = minOf(timeoutMs, 10_000L))
        if (methodsRes.isFailure) return Result.failure(methodsRes.exceptionOrNull()!!)
        val methods = methodsRes.getOrThrow()

        val searchQueries = buildList {
            if (!isrc.isNullOrBlank()) add(isrc.trim())
            val combined = "$queryTitle $queryArtist".trim()
            if (combined.isNotEmpty()) add(combined)
            if (queryTitle.isNotBlank() && queryTitle != combined) add(queryTitle)
        }

        var matchedTrack: MornyeTrack? = null
        for (q in searchQueries) {
            if (matchedTrack == null && "searchTracks" in methods) {
                val r = callFunction(
                    "searchTracks",
                    listOf(JsonPrimitive(q), JsonPrimitive(12)),
                    settingsJson,
                    timeoutMs = minOf(timeoutMs, 10_000L),
                )
                if (r.isFailure) {
                    val msg = r.exceptionOrNull()?.message.orEmpty()
                    if ("VERIFY_REQUIRED" in msg) return Result.failure(r.exceptionOrNull()!!)
                } else {
                    val tracks = parseTracks(r.getOrThrow())
                    matchedTrack = pickBestTrack(tracks, queryTitle, queryArtist, isrc, durationSec)
                }
            }
            if (matchedTrack == null && "customSearch" in methods) {
                val r = callFunction(
                    "customSearch",
                    listOf(JsonPrimitive(q)),
                    settingsJson,
                    timeoutMs = minOf(timeoutMs, 10_000L),
                )
                if (r.isFailure) {
                    val msg = r.exceptionOrNull()?.message.orEmpty()
                    if ("VERIFY_REQUIRED" in msg) return Result.failure(r.exceptionOrNull()!!)
                } else {
                    val tracks = parseTracks(r.getOrThrow())
                    matchedTrack = pickBestTrack(tracks, queryTitle, queryArtist, isrc, durationSec)
                }
            }
            if (matchedTrack == null && "search" in methods) {
                val r = callFunction(
                    "search",
                    listOf(JsonPrimitive(q)),
                    settingsJson,
                    timeoutMs = minOf(timeoutMs, 10_000L),
                )
                if (r.isFailure) {
                    val msg = r.exceptionOrNull()?.message.orEmpty()
                    if ("VERIFY_REQUIRED" in msg) return Result.failure(r.exceptionOrNull()!!)
                } else {
                    val tracks = parseTracks(r.getOrThrow())
                    matchedTrack = pickBestTrack(tracks, queryTitle, queryArtist, isrc, durationSec)
                }
            }
            if (matchedTrack != null) break
        }
        if (matchedTrack == null && "matchTrack" in methods) {
            val matchRes = callFunction(
                "matchTrack",
                listOf(
                    buildJsonObject {
                        put("title", queryTitle)
                        put("artist", queryArtist)
                        album?.takeIf { it.isNotBlank() }?.let { put("album", it) }
                        durationSec?.let {
                            put("duration", it)
                            put("duration_ms", it * 1000L)
                        }
                        isrc?.let { put("isrc", it) }
                    },
                ),
                settingsJson,
                timeoutMs = minOf(timeoutMs, 10_000L),
            )
            if (matchRes.isFailure) {
                val msg = matchRes.exceptionOrNull()?.message.orEmpty()
                if ("VERIFY_REQUIRED" in msg) return Result.failure(matchRes.exceptionOrNull()!!)
            } else {
                val tracks = parseTracks(matchRes.getOrThrow())
                matchedTrack = pickBestTrack(tracks, queryTitle, queryArtist, isrc, durationSec) ?: tracks.firstOrNull()
            }
        }

        val track = matchedTrack ?: return Result.success(null)
        val rawTrackObj = if (track.raw.isNotEmpty()) track.raw else buildJsonObject {
            put("id", track.id)
            put("name", track.title)
            put("artists", track.artists)
            track.durationMs?.let { put("duration_ms", it) }
            track.isrc?.let { put("isrc", it) }
            put("provider_id", manifest.name)
        }

        var effectiveTrackObj = rawTrackObj
        var effectiveTrackId = track.id
        var nativeTrackArg: JsonElement = if (track.nativeIndex >= 0) {
            buildJsonObject { put("__mornyeNativeTrackIdx", track.nativeIndex) }
        } else {
            effectiveTrackObj
        }
        var preparedContext = JsonObject(emptyMap())
        var lastStep2Diagnostic: String? = null

        val providerKeyLower = manifest.providerKey.lowercase(Locale.ROOT)
        val isQobuzProvider = "qobuz" in providerKeyLower
        val isAmazonProvider = providerKeyLower.startsWith("amazon")

        fun cleanProviderTrackId(rawId: String, obj: JsonObject): String {
            return when {
                isQobuzProvider -> {
                    val candidate = obj.str("qobuz_id")
                        ?: obj.str("track_id")
                        ?: obj.str("trackId")
                        ?: rawId
                    val stripped = candidate.substringAfterLast(':')
                    Regex("""\d+""").find(stripped)?.value ?: stripped
                }
                isAmazonProvider -> {
                    obj.str("asin")?.takeIf { it.isNotBlank() }
                        ?: rawId.substringAfterLast(':').takeIf { it.isNotBlank() }
                        ?: rawId
                }
                else -> rawId
            }
        }

        effectiveTrackId = cleanProviderTrackId(effectiveTrackId, effectiveTrackObj)

        // Hydrate via getTrack if exported and matched item lacks full stream metadata
        if ("getTrack" in methods && !hasStreamMetadata(effectiveTrackObj)) {
            val getTrackArgsCandidates = buildList {
                if (isQobuzProvider) {
                    effectiveTrackId.toLongOrNull()?.let { add(listOf(JsonPrimitive(it))) }
                }
                if (effectiveTrackId.isNotBlank()) add(listOf(JsonPrimitive(effectiveTrackId)))
                add(listOf(nativeTrackArg))
            }
            var hydratedRaw: JsonObject? = null
            for (gtArgs in getTrackArgsCandidates) {
                val res = callFunction("getTrack", gtArgs, settingsJson, timeoutMs = minOf(timeoutMs, 8_000L)).getOrNull() as? JsonObject
                if (res != null && res.isNotEmpty()) {
                    hydratedRaw = res
                    break
                }
            }
            val hydratedObj = (hydratedRaw?.get("track") as? JsonObject) ?: hydratedRaw
            if (hydratedObj != null && hydratedObj.isNotEmpty()) {
                effectiveTrackObj = mergeTrack(effectiveTrackObj, hydratedObj)
                (hydratedObj.str("id") ?: hydratedObj.str("trackId") ?: hydratedObj.str("asin"))
                    ?.takeIf { it.isNotBlank() }
                    ?.let { effectiveTrackId = cleanProviderTrackId(it, hydratedObj) }
                nativeTrackArg = buildJsonObject { put("__mornyeHydratedTrack", true) }
            }
        }

        if ("checkAvailability" in methods) {
            val availOpts = buildAvailabilityOptions(effectiveTrackObj, effectiveTrackId)
            val availRes = callFunction(
                "checkAvailability",
                listOf(
                    JsonPrimitive(effectiveTrackObj.str("isrc").orEmpty()),
                    JsonPrimitive(effectiveTrackObj.str("name") ?: track.title),
                    JsonPrimitive(extractArtistsText(effectiveTrackObj).ifBlank { track.artists }),
                    availOpts,
                ),
                settingsJson,
                timeoutMs = minOf(timeoutMs, 12_000L),
            )
            var availObj = availRes.getOrNull() as? JsonObject
            if (availObj?.bool("available") != true && "enrichTrack" in methods) {
                val enriched = callFunction("enrichTrack", listOf(nativeTrackArg), settingsJson, timeoutMs = 8_000L).getOrNull() as? JsonObject
                if (enriched != null && enriched.isNotEmpty()) {
                    effectiveTrackObj = mergeTrack(effectiveTrackObj, enriched)
                    availObj = callFunction(
                        "checkAvailability",
                        listOf(
                            JsonPrimitive(effectiveTrackObj.str("isrc").orEmpty()),
                            JsonPrimitive(effectiveTrackObj.str("name") ?: track.title),
                            JsonPrimitive(extractArtistsText(effectiveTrackObj).ifBlank { track.artists }),
                            buildAvailabilityOptions(effectiveTrackObj, effectiveTrackId),
                        ),
                        settingsJson,
                        timeoutMs = minOf(timeoutMs, 10_000L),
                    ).getOrNull() as? JsonObject
                }
            }
            if (availObj?.bool("available") != true) {
                val diag = extractJsDiagnostic(availObj) ?: "checkAvailability returned unavailable"
                return Result.failure(IllegalStateException(diag))
            }
            availObj.str("track_id")?.takeIf { it.isNotBlank() }?.let { effectiveTrackId = it }
            availObj.str("trackId")?.takeIf { it.isNotBlank() }?.let { effectiveTrackId = it }
            val prep = (availObj["prepared_context"] as? JsonObject) ?: (availObj["preparedContext"] as? JsonObject)
            if (prep != null) preparedContext = prep
        }

        val chosenQuality = chooseQuality(wantsLossless, wantsAtmos, settingsJson)

        if ("validateTrackForDownload" in methods) {
            val validRes = callFunction(
                "validateTrackForDownload",
                listOf(nativeTrackArg),
                settingsJson,
                timeoutMs = minOf(timeoutMs, 8_000L),
            )
            if (validRes.isFailure) {
                val msg = validRes.exceptionOrNull()?.message.orEmpty()
                if ("VERIFY_REQUIRED" in msg) return Result.failure(validRes.exceptionOrNull()!!)
                lastStep2Diagnostic = msg.take(140)
            } else {
                val vEl = validRes.getOrNull()
                val isValid = when (vEl) {
                    is JsonPrimitive -> vEl.booleanOrNull ?: true
                    is JsonObject -> vEl.bool("valid") || (vEl["valid"] == null && vEl["canDownload"] != JsonPrimitive(false))
                    else -> true
                }
                if (!isValid) {
                    val diag = extractJsDiagnostic(vEl) ?: "validateTrackForDownload returned false"
                    return Result.failure(IllegalStateException(diag))
                }
            }
        }

        val qualityCandidates = buildQualityCandidates(chosenQuality, wantsLossless, settingsJson)
        val step2DeadlineMs = System.currentTimeMillis() + timeoutMs
        val idPrimitives: List<JsonPrimitive> = buildList {
            if (isQobuzProvider) {
                effectiveTrackId.toLongOrNull()?.let { add(JsonPrimitive(it)) }
            }
            add(JsonPrimitive(effectiveTrackId))
            if (track.id.isNotBlank() && track.id != effectiveTrackId) {
                add(JsonPrimitive(track.id))
            }
        }.distinct()

        // Step 2a: getDownloadUrl across Mornye 5.3.0 signatures and quality identifiers
        if ("getDownloadUrl" in methods) {
            for (qCandidate in qualityCandidates) {
                val remaining = step2DeadlineMs - System.currentTimeMillis()
                if (remaining < 400L) break
                val argVariants = buildList {
                    add(listOf(nativeTrackArg, JsonPrimitive(qCandidate)))
                    add(listOf(nativeTrackArg, buildJsonObject { put("quality", qCandidate) }))
                    for (idPrim in idPrimitives) {
                        add(listOf(idPrim, JsonPrimitive(qCandidate)))
                    }
                }
                for (argsVariant in argVariants) {
                    val rem = step2DeadlineMs - System.currentTimeMillis()
                    if (rem < 400L) break
                    val directCall = callFunction(
                        "getDownloadUrl",
                        argsVariant,
                        settingsJson,
                        timeoutMs = minOf(rem, 8_000L),
                    )
                    if (directCall.isFailure) {
                        val err = directCall.exceptionOrNull()?.message.orEmpty()
                        if ("VERIFY_REQUIRED" in err) return Result.failure(directCall.exceptionOrNull()!!)
                        if (err.isNotBlank()) lastStep2Diagnostic = err.take(140)
                        continue
                    }
                    val directRes = directCall.getOrNull() ?: continue
                    val extracted = extractStreamUrlFromJson(directRes)
                    if (extracted != null) {
                        return Result.success(
                            buildResolvedStreamFromInfo(
                                extracted = extracted,
                                rootObj = directRes as? JsonObject,
                                track = track,
                                effectiveTrackId = effectiveTrackId,
                                qualityId = qCandidate,
                                wantsAtmos = wantsAtmos,
                                durationSec = durationSec,
                            ),
                        )
                    } else {
                        extractJsDiagnostic(directRes)?.let { lastStep2Diagnostic = it }
                    }
                }
            }
            // Also try getDownloadUrl(track) with no quality arg once
            val remNoArg = step2DeadlineMs - System.currentTimeMillis()
            if (remNoArg >= 400L) {
                val noArgCall = callFunction(
                    "getDownloadUrl",
                    listOf(nativeTrackArg),
                    settingsJson,
                    timeoutMs = minOf(remNoArg, 8_000L),
                )
                if (noArgCall.isFailure) {
                    val err = noArgCall.exceptionOrNull()?.message.orEmpty()
                    if ("VERIFY_REQUIRED" in err) return Result.failure(noArgCall.exceptionOrNull()!!)
                    if (err.isNotBlank()) lastStep2Diagnostic = err.take(140)
                } else {
                    val directRes = noArgCall.getOrNull()
                    val extracted = extractStreamUrlFromJson(directRes)
                    if (extracted != null) {
                        return Result.success(
                            buildResolvedStreamFromInfo(
                                extracted = extracted,
                                rootObj = directRes as? JsonObject,
                                track = track,
                                effectiveTrackId = effectiveTrackId,
                                qualityId = chosenQuality,
                                wantsAtmos = wantsAtmos,
                                durationSec = durationSec,
                            ),
                        )
                    } else {
                        extractJsDiagnostic(directRes)?.let { lastStep2Diagnostic = it }
                    }
                }
            }
        }

        if ("download" !in methods) {
            return Result.failure(IllegalStateException(lastStep2Diagnostic ?: "no stream URL returned"))
        }

        val workDir = File(cacheWorkRoot, "job_${System.nanoTime()}").apply { mkdirs() }
        val extHint = manifest.capabilities.str("downloadOutputExtension")?.trimStart('.') ?: "flac"
        val outFile = File(workDir, "audio.$extHint")
        val mergedPrepared = buildJsonObject {
            preparedContext.forEach { (k, v) -> put(k, v) }
            put("host_track", effectiveTrackObj)
            if (manifest.providerKey.startsWith("amazon")) {
                put("web_metadata", effectiveTrackObj)
            }
        }
        val dlOptions = buildJsonObject {
            put("preparedContext", mergedPrepared)
            put("resolutionTimeoutMs", timeoutMs)
        }

        val capture = CaptureContext(
            streamOnly = streamOnly,
            cancelled = AtomicBoolean(false),
            resolutionBudgetMs = timeoutMs,
        )
        capture.activeGrants.add(workDir)

        val dlRawElement = withContext(Dispatchers.Default) {
            withTimeoutOrNull(minOf(timeoutMs, (step2DeadlineMs - System.currentTimeMillis()).coerceAtLeast(1_500L))) {
                vmMutex.withLock {
                    val engine = qjs ?: return@withLock null
                    currentCapture.set(capture)
                    try {
                        val packed = JsonArray(
                            listOf(
                                JsonPrimitive(effectiveTrackId),
                                JsonPrimitive(chosenQuality),
                                JsonPrimitive(outFile.absolutePath),
                                dlOptions,
                            )
                        ).toString()
                        val raw = invokeOnEngine(engine, "download", packed)
                        MornyeJson.parseToJsonElement(raw)
                    } finally {
                        currentCapture.remove()
                    }
                }
            }
        }
        val dlResult = dlRawElement as? JsonObject

        // Check if download() returned a direct playable URL (either via file.download capture or JSON return)
        val directUrlFromCapture = capture.capturedDirectUrl
        if (streamOnly && !directUrlFromCapture.isNullOrBlank() && !capture.usedSegmentsOrTransform) {
            runCatching { workDir.deleteRecursively() }
            val codec = normalizeCodec(dlResult?.str("audio_codec") ?: dlResult?.str("actual_container") ?: track.codec)
            return Result.success(
                MornyeResolvedStream(
                    extensionId = extensionId,
                    extensionName = manifest.displayName,
                    trackId = effectiveTrackId,
                    url = directUrlFromCapture,
                    headers = capture.capturedHeaders,
                    codec = codec,
                    bitDepth = dlResult?.intVal("bit_depth")?.takeIf { it > 0 } ?: track.bitDepth,
                    sampleRateHz = dlResult?.intVal("sample_rate")?.takeIf { it > 0 } ?: track.sampleRateHz,
                    durationSec = track.durationMs?.let { (it / 1000L).toInt() } ?: durationSec,
                    isAtmos = dlResult?.bool("atmos") == true || (wantsAtmos && track.isAtmos),
                    isLossless = codec == "flac" || codec == "alac" || manifest.isLosslessCapable,
                    qualityId = chosenQuality,
                )
            )
        }

        val extractedFromDl = extractStreamUrlFromJson(dlRawElement)
        if (extractedFromDl != null) {
            runCatching { workDir.deleteRecursively() }
            return Result.success(
                buildResolvedStreamFromInfo(
                    extracted = extractedFromDl,
                    rootObj = dlResult,
                    track = track,
                    effectiveTrackId = effectiveTrackId,
                    qualityId = chosenQuality,
                    wantsAtmos = wantsAtmos,
                    durationSec = durationSec,
                ),
            )
        }

        val decryptionKey = dlResult?.str("decryption_key")?.takeIf { it.isNotBlank() }
            ?: (dlResult?.get("decryption") as? JsonObject)?.str("key")?.takeIf { it.isNotBlank() }
        if (decryptionKey != null) {
            runCatching { workDir.deleteRecursively() }
            return Result.failure(IllegalStateException("Stream requires FFmpeg decryption key"))
        }

        if (dlResult != null && dlResult.bool("success")) {
            val producedPath = dlResult.str("file_path") ?: dlResult.str("filePath") ?: dlResult.str("path") ?: outFile.absolutePath
            val producedFile = resolveSandboxedPath(producedPath, capture)
            if (producedFile != null && producedFile.isFile && producedFile.length() > 0L) {
                val playCacheDir = File(context.cacheDir, "mornye_streams").apply { mkdirs() }
                pruneOldStreamFiles(playCacheDir)
                val extName = producedFile.extension.ifBlank { extHint }
                val stableFile = File(playCacheDir, "${extensionId}_${effectiveTrackId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_${System.currentTimeMillis()}.$extName")
                if (!producedFile.renameTo(stableFile)) {
                    producedFile.copyTo(stableFile, overwrite = true)
                    producedFile.delete()
                }
                runCatching { workDir.deleteRecursively() }

                val probe = probeAudioFile(stableFile)
                val codec = normalizeCodec(dlResult.str("audio_codec") ?: probe.str("codec") ?: track.codec ?: extName)
                return Result.success(
                    MornyeResolvedStream(
                        extensionId = extensionId,
                        extensionName = manifest.displayName,
                        trackId = effectiveTrackId,
                        url = stableFile.toURI().toString(),
                        localFilePath = stableFile.absolutePath,
                        codec = codec,
                        bitDepth = dlResult.intVal("bit_depth")?.takeIf { it > 0 } ?: probe.intVal("bitDepth") ?: track.bitDepth,
                        sampleRateHz = dlResult.intVal("sample_rate")?.takeIf { it > 0 } ?: probe.intVal("sampleRate") ?: track.sampleRateHz,
                        durationSec = probe.intVal("duration")?.takeIf { it > 0 } ?: track.durationMs?.let { (it / 1000L).toInt() } ?: durationSec,
                        isAtmos = dlResult.bool("atmos") || (wantsAtmos && track.isAtmos),
                        isLossless = codec == "flac" || codec == "alac",
                        qualityId = chosenQuality,
                    )
                )
            }
        }

        runCatching { workDir.deleteRecursively() }
        val errType = dlResult?.str("error_type").orEmpty()
        val errMsg = dlResult?.str("error_message") ?: dlResult?.str("error").orEmpty()
        if (errType == "verification_required" || "VERIFY_REQUIRED" in errMsg) {
            return Result.failure(IllegalStateException("VERIFY_REQUIRED: $errMsg"))
        }
        extractJsDiagnostic(dlRawElement)?.let { lastStep2Diagnostic = it }

        // Step 2b: Try download() across Mornye 5.3.0 URL-returning signatures
        for (qCandidate in qualityCandidates) {
            val remaining = step2DeadlineMs - System.currentTimeMillis()
            if (remaining < 400L) break
            val argVariants = buildList {
                add(listOf(nativeTrackArg, JsonPrimitive(qCandidate)))
                add(listOf(nativeTrackArg, buildJsonObject { put("quality", qCandidate) }))
                for (idPrim in idPrimitives) {
                    add(listOf(idPrim, JsonPrimitive(qCandidate)))
                }
            }
            for (argsVariant in argVariants) {
                val rem = step2DeadlineMs - System.currentTimeMillis()
                if (rem < 400L) break
                val dlCall = callFunction(
                    "download",
                    argsVariant,
                    settingsJson,
                    timeoutMs = minOf(rem, 8_000L),
                    streamOnly = streamOnly,
                )
                if (dlCall.isFailure) {
                    val err = dlCall.exceptionOrNull()?.message.orEmpty()
                    if ("VERIFY_REQUIRED" in err) return Result.failure(dlCall.exceptionOrNull()!!)
                    if (err.isNotBlank()) lastStep2Diagnostic = err.take(140)
                    continue
                }
                val resEl = dlCall.getOrNull() ?: continue
                val extracted = extractStreamUrlFromJson(resEl)
                if (extracted != null) {
                    return Result.success(
                        buildResolvedStreamFromInfo(
                            extracted = extracted,
                            rootObj = resEl as? JsonObject,
                            track = track,
                            effectiveTrackId = effectiveTrackId,
                            qualityId = qCandidate,
                            wantsAtmos = wantsAtmos,
                            durationSec = durationSec,
                        ),
                    )
                } else {
                    extractJsDiagnostic(resEl)?.let { lastStep2Diagnostic = it }
                }
            }
        }
        val remDlNoArg = step2DeadlineMs - System.currentTimeMillis()
        if (remDlNoArg >= 400L) {
            val dlNoArg = callFunction(
                "download",
                listOf(nativeTrackArg),
                settingsJson,
                timeoutMs = minOf(remDlNoArg, 8_000L),
                streamOnly = streamOnly,
            )
            if (dlNoArg.isSuccess) {
                val resEl = dlNoArg.getOrNull()
                val extracted = extractStreamUrlFromJson(resEl)
                if (extracted != null) {
                    return Result.success(
                        buildResolvedStreamFromInfo(
                            extracted = extracted,
                            rootObj = resEl as? JsonObject,
                            track = track,
                            effectiveTrackId = effectiveTrackId,
                            qualityId = chosenQuality,
                            wantsAtmos = wantsAtmos,
                            durationSec = durationSec,
                        ),
                    )
                } else {
                    extractJsDiagnostic(resEl)?.let { lastStep2Diagnostic = it }
                }
            }
        }

        return Result.failure(IllegalStateException(lastStep2Diagnostic ?: "no stream URL returned"))
    }

    suspend fun getLyrics(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        isrc: String?,
        settingsJson: JsonObject,
        timeoutMs: Long = 8_000L,
    ): Result<MornyeLyricsResult?> {
        val methods = ensureLoaded(settingsJson).getOrElse { return Result.failure(it) }
        val fnName = when {
            "fetchLyrics" in methods -> "fetchLyrics"
            "getLyrics" in methods -> "getLyrics"
            else -> return Result.success(null)
        }
        val trackObj = buildJsonObject {
            put("name", title)
            put("title", title)
            put("artists", artist)
            put("artist", artist)
            album?.let { put("album_name", it) }
            durationMs?.let { put("duration_ms", it) }
            isrc?.let { put("isrc", it) }
        }
        val res = callFunction(fnName, listOf(trackObj), settingsJson, timeoutMs = timeoutMs)
            .getOrNull() as? JsonObject ?: return Result.success(null)
        val lrc = res.str("lrc") ?: res.str("synced") ?: res.str("syncedLyrics")
        val plain = res.str("lyrics") ?: res.str("plain") ?: res.str("plainLyrics")
        if (lrc.isNullOrBlank() && plain.isNullOrBlank()) return Result.success(null)
        return Result.success(
            MornyeLyricsResult(
                extensionId = extensionId,
                extensionName = manifest.displayName,
                syncedLrc = lrc?.takeIf { it.isNotBlank() },
                plainLyrics = plain?.takeIf { it.isNotBlank() },
            )
        )
    }

    private suspend fun invokeOnEngine(engine: QuickJs, fnName: String, argsJson: String): String {
        val escapedArgs = JsonPrimitive(argsJson).toString()
        val escapedFn = JsonPrimitive(fnName).toString()
        engine.evaluate<String>(
            """
            var __mornye_call_out = null;
            var __mornye_call_err = null;
            (async function() {
                try {
                    var res = await __mornyeRuntime.invoke($escapedFn, $escapedArgs);
                    __mornye_call_out = (res === undefined) ? 'null' : ((typeof res === 'string') ? res : JSON.stringify(res));
                } catch (e) {
                    __mornye_call_err = (e && e.message) ? String(e.message) : String(e);
                }
            })();
            'pending';
            """.trimIndent()
        )
        val err = engine.evaluate<String>("__mornye_call_err || ''")
        if (err.isNotBlank()) throw IllegalStateException(err)
        return engine.evaluate<String>("(__mornye_call_out === null || __mornye_call_out === undefined) ? 'null' : __mornye_call_out")
    }

    // ---- Host bridge dispatch ----

    private fun handleBridgeCall(method: String, rawArgsJson: String): String {
        return try {
            val args = (runCatching { MornyeJson.parseToJsonElement(rawArgsJson) as? JsonArray }.getOrNull())
                ?: JsonArray(emptyList())
            val value = dispatchHostMethod(method, args)
            buildJsonObject { put("value", value) }.toString()
        } catch (t: Throwable) {
            buildJsonObject { put("failure", t.message ?: "Host call failed") }.toString()
        }
    }

    private fun dispatchHostMethod(method: String, args: JsonArray): JsonElement {
        val cap = currentCapture.get()
        if (cap?.cancelled?.get() == true) {
            throw IllegalStateException("Extension operation cancelled")
        }
        val dot = method.indexOf('.')
        val ns = if (dot >= 0) method.substring(0, dot) else method
        val action = if (dot >= 0) method.substring(dot + 1) else ""

        return when (ns) {
            "log" -> {
                val lvl = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: "info"
                val parts = (args.getOrNull(1) as? JsonArray)?.joinToString(" ") {
                    (it as? JsonPrimitive)?.contentOrNull ?: it.toString()
                }.orEmpty()
                Log.d("Mornye[$extensionId]", "[$lvl] $parts")
                JsonPrimitive(true)
            }
            "progress" -> JsonPrimitive(true)
            "encode" -> {
                val text = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
                val bytes = text.toByteArray(Charsets.UTF_8)
                buildJsonObject {
                    put("__bytes", buildJsonArray { bytes.forEach { add(JsonPrimitive(it.toInt() and 0xFF)) } })
                }
            }
            "decode" -> {
                val bytes = decodeByteArg(args.getOrNull(0))
                JsonPrimitive(bytes.toString(Charsets.UTF_8))
            }
            "base64Bytes" -> {
                val bytes = decodeByteArg(args.getOrNull(0))
                JsonPrimitive(Base64.encodeToString(bytes, Base64.NO_WRAP))
            }
            "decodeBase64Bytes" -> {
                val b64 = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
                val decoded = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrDefault(ByteArray(0))
                buildJsonArray { decoded.forEach { add(JsonPrimitive(it.toInt() and 0xFF)) } }
            }
            "storage" -> handleStorage(action, args)
            "credentials" -> handleCredentials(action, args)
            "http" -> handleHttp(action, args)
            "session" -> handleSession(action, args)
            "auth" -> MornyeSessionManager.authCall(extensionId, action, args)
            "file" -> handleFile(action, args, cap)
            "ffmpeg" -> buildJsonObject {
                put("success", false)
                put("error", "FFmpeg CLI is not bundled")
            }
            "gobackend" -> handleGoBackend(action, args, cap)
            "matching" -> handleMatching(action, args)
            "url" -> handleUrl(action, args)
            "utils" -> handleUtils(action, args, cap)
            else -> throw IllegalStateException("Unsupported host API: $method")
        }
    }

    private fun handleStorage(action: String, args: JsonArray): JsonElement {
        if (!manifest.permissions.storage) throw IllegalStateException("Storage permission denied")
        val key = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (action) {
            "get" -> {
                val raw = storagePrefs.getString("k_$key", null)
                if (raw == null) {
                    buildJsonObject { put("found", false); put("value", JsonNull) }
                } else {
                    val el = runCatching { MornyeJson.parseToJsonElement(raw) }.getOrDefault(JsonPrimitive(raw))
                    buildJsonObject { put("found", true); put("value", el) }
                }
            }
            "set" -> {
                val value = args.getOrNull(1) ?: JsonNull
                storagePrefs.edit().putString("k_$key", value.toString()).apply()
                buildJsonObject { put("success", true) }
            }
            "remove" -> {
                storagePrefs.edit().remove("k_$key").apply()
                buildJsonObject { put("success", true) }
            }
            "clear" -> {
                storagePrefs.edit().clear().apply()
                buildJsonObject { put("success", true) }
            }
            else -> buildJsonObject { put("success", false) }
        }
    }

    private fun handleCredentials(action: String, args: JsonArray): JsonElement {
        if (!manifest.permissions.storage) throw IllegalStateException("Storage permission denied")
        val key = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (action) {
            "get" -> {
                val found = MornyeSessionManager.getCredential(extensionId, key)
                buildJsonObject {
                    put("found", found != null)
                    put("value", found ?: JsonNull)
                }
            }
            "set" -> {
                MornyeSessionManager.setCredential(extensionId, key, args.getOrNull(1) ?: JsonNull)
                buildJsonObject { put("success", true) }
            }
            "remove" -> {
                MornyeSessionManager.removeCredential(extensionId, key)
                buildJsonObject { put("success", true) }
            }
            else -> buildJsonObject { put("success", false) }
        }
    }

    private fun handleHttp(action: String, args: JsonArray): JsonElement {
        if (action == "clearCookies") {
            MornyeSessionManager.clearCookies(extensionId)
            return JsonPrimitive(true)
        }
        val url = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
        val opts = args.getOrNull(1) as? JsonObject
        val method = opts?.str("method")?.uppercase(Locale.ROOT) ?: "GET"
        val body = opts?.str("body").orEmpty()
        val asFetch = opts?.bool("asFetch") == true
        val headers = extractStringMap(opts?.get("headers"))

        val parsedUri = runCatching { URI(url) }.getOrNull()
        val host = parsedUri?.host?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty() || !isAllowedNetworkHost(host, parsedUri?.scheme)) {
            return buildJsonObject {
                put("ok", false)
                put("status", 0)
                put("statusText", "Forbidden")
                put("url", url)
                put("headers", buildJsonObject {})
                put("body", "")
                put("error", "Host not permitted: $host")
            }
        }

        val reqBuilder = Request.Builder().url(url)
        var hasUa = false
        var hasContentType = false
        var hasAccept = false
        headers.forEach { (k, v) ->
            reqBuilder.header(k, v)
            if (k.equals("user-agent", ignoreCase = true)) hasUa = true
            if (k.equals("content-type", ignoreCase = true)) hasContentType = true
            if (k.equals("accept", ignoreCase = true)) hasAccept = true
        }
        if (!hasUa) reqBuilder.header("User-Agent", DEFAULT_USER_AGENT)
        if (!hasAccept) reqBuilder.header("Accept", "application/json, text/plain, */*")
        if (!asFetch && (body.isNotEmpty() || method == "POST") && !hasContentType) {
            reqBuilder.header("Content-Type", "application/json")
        }

        when (method) {
            "POST", "PUT", "PATCH" -> reqBuilder.method(method, body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            "DELETE" -> if (body.isNotEmpty()) reqBuilder.delete(body.toRequestBody("application/json; charset=utf-8".toMediaType())) else reqBuilder.delete()
            "HEAD" -> reqBuilder.head()
            else -> reqBuilder.get()
        }

        return runCatching {
            val timeoutSec = manifest.capabilities.intVal("networkTimeoutSeconds")?.toLong() ?: 30L
            MornyeSessionManager.httpClientFor(extensionId, timeoutSec).newCall(reqBuilder.build()).execute().use { resp ->
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                val text = bytes.decodeToString()
                val hdrsObj = buildJsonObject {
                    resp.headers.names().forEach { name ->
                        put(name.lowercase(Locale.ROOT), resp.headers[name].orEmpty())
                    }
                }
                buildJsonObject {
                    put("ok", resp.isSuccessful)
                    put("status", resp.code)
                    put("statusText", resp.message.ifBlank { if (resp.isSuccessful) "OK" else "HTTP ${resp.code}" })
                    put("url", resp.request.url.toString())
                    put("headers", hdrsObj)
                    put("body", text)
                    if (asFetch) {
                        put("binary", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    }
                    if (!resp.isSuccessful) put("error", "HTTP ${resp.code}")
                }
            }
        }.getOrElse { err ->
            buildJsonObject {
                put("ok", false)
                put("status", 0)
                put("statusText", err.message ?: "Network error")
                put("url", url)
                put("headers", buildJsonObject {})
                put("body", "")
                put("error", err.message ?: "Network error")
            }
        }
    }

    private fun handleSession(action: String, args: JsonArray): JsonElement {
        val ss = manifest.signedSession ?: throw IllegalStateException("Signed sessions are not configured")
        return when (action) {
            "status" -> MornyeSessionManager.sessionStatus(extensionId, ss)
            "clear" -> {
                MornyeSessionManager.clearSession(extensionId, manifest)
                buildJsonObject { put("success", true) }
            }
            "completeGrant" -> {
                val grant = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull
                MornyeSessionManager.completeGrant(extensionId, ss, grant)
                    .getOrElse { err -> buildJsonObject { put("success", false); put("error", err.message ?: "Grant failed") } }
            }
            "signedFetch" -> {
                val method = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: "GET"
                val path = (args.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: "/"
                val body = (args.getOrNull(2) as? JsonPrimitive)?.contentOrNull.orEmpty()
                val headers = extractStringMap(args.getOrNull(3))
                MornyeSessionManager.signedFetch(extensionId, ss, method, path, body, headers)
            }
            else -> throw IllegalStateException("Unsupported session API: $action")
        }
    }

    private fun handleFile(action: String, args: JsonArray, cap: CaptureContext?): JsonElement {
        if (!manifest.permissions.file) {
            return buildJsonObject { put("success", false); put("error", "File permission denied") }
        }
        return runCatching {
            when (action) {
                "download" -> {
                    val url = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val destRaw = (args.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val opts = args.getOrNull(2) as? JsonObject
                    val headers = extractStringMap(opts?.get("headers"))
                    val dest = resolveSandboxedPath(destRaw, cap)
                        ?: error("File path is outside sandbox: $destRaw")
                    dest.parentFile?.mkdirs()

                    cap?.capturedDirectUrl = url
                    cap?.capturedHeaders = headers

                    val needsFullDownload = cap == null ||
                        !cap.streamOnly ||
                        "patternedFileTransform" in (manifest.raw["requiredRuntimeFeatures"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ||
                        manifest.providerKey == "deezer" ||
                        manifest.providerKey == "apple-music" ||
                        manifest.providerKey.startsWith("amazon")

                    if (!needsFullDownload && cap != null) {
                        // Fast range probe (first 64 KB) for header probing + direct streaming via ExoPlayer
                        val reqBuilder = Request.Builder().url(url).header("Range", "bytes=0-65535")
                        var hasUa = false
                        headers.forEach { (k, v) ->
                            reqBuilder.header(k, v)
                            if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                        }
                        if (!hasUa) reqBuilder.header("User-Agent", DEFAULT_USER_AGENT)
                        MornyeSessionManager.httpClientFor(extensionId, 20L).newCall(reqBuilder.build()).execute().use { resp ->
                            if (!resp.isSuccessful) error("Download returned HTTP ${resp.code}")
                            val contentRange = resp.header("Content-Range")
                            val totalBytes = contentRange?.substringAfterLast('/')?.toLongOrNull()
                                ?: resp.header("Content-Length")?.toLongOrNull()
                                ?: -1L
                            val bytes = resp.body?.bytes() ?: ByteArray(0)
                            dest.writeBytes(bytes)
                            cap.capturedTotalBytes = if (totalBytes > 0) totalBytes else bytes.size.toLong()
                            cap.stubbedFileSizes[dest.absolutePath] = cap.capturedTotalBytes
                        }
                        buildJsonObject {
                            put("success", true)
                            put("path", destRaw)
                            put("bytes_downloaded", cap.capturedTotalBytes)
                        }
                    } else {
                        val reqBuilder = Request.Builder().url(url)
                        var hasUa = false
                        headers.forEach { (k, v) ->
                            reqBuilder.header(k, v)
                            if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                        }
                        if (!hasUa) reqBuilder.header("User-Agent", DEFAULT_USER_AGENT)
                        MornyeSessionManager.httpClientFor(extensionId, 60L).newCall(reqBuilder.build()).execute().use { resp ->
                            if (!resp.isSuccessful) error("Download returned HTTP ${resp.code}")
                            val total = resp.body?.contentLength() ?: -1L
                            val buf = ByteArray(32 * 1024)
                            var written = 0L
                            dest.outputStream().use { out ->
                                resp.body?.byteStream()?.use { stream ->
                                    while (true) {
                                        if (cap?.cancelled?.get() == true) error("Cancelled")
                                        val n = stream.read(buf)
                                        if (n < 0) break
                                        out.write(buf, 0, n)
                                        written += n
                                    }
                                }
                            }
                            cap?.capturedTotalBytes = if (total > 0) total else written
                        }
                        buildJsonObject {
                            put("success", true)
                            put("path", destRaw)
                            put("bytes_downloaded", dest.length())
                        }
                    }
                }
                "downloadSegments" -> {
                    cap?.usedSegmentsOrTransform = true
                    val list = args.getOrNull(0) as? JsonArray ?: error("Segments array expected")
                    val destRaw = (args.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val opts = args.getOrNull(2) as? JsonObject
                    val sharedHeaders = extractStringMap(opts?.get("headers"))
                    val dest = resolveSandboxedPath(destRaw, cap) ?: error("File path is outside sandbox")
                    dest.parentFile?.mkdirs()
                    val client = MornyeSessionManager.httpClientFor(extensionId, 45L)
                    val poolSize = (opts?.intVal("maxParallel") ?: 4).coerceIn(1, 6)
                    val pool = Executors.newFixedThreadPool(poolSize)
                    try {
                        val parts = list.map { seg ->
                            pool.submit<ByteArray> {
                                if (cap?.cancelled?.get() == true) error("Cancelled")
                                val segUrl = when (seg) {
                                    is JsonPrimitive -> seg.content
                                    is JsonObject -> seg.str("url").orEmpty()
                                    else -> ""
                                }
                                val segHeaders = sharedHeaders + (if (seg is JsonObject) extractStringMap(seg["headers"]) else emptyMap())
                                val req = Request.Builder().url(segUrl).apply {
                                    var hasUa = false
                                    segHeaders.forEach { (k, v) ->
                                        header(k, v)
                                        if (k.equals("user-agent", true)) hasUa = true
                                    }
                                    if (!hasUa) header("User-Agent", DEFAULT_USER_AGENT)
                                }.build()
                                client.newCall(req).execute().use { r ->
                                    if (!r.isSuccessful) error("Segment HTTP ${r.code}")
                                    r.body?.bytes() ?: ByteArray(0)
                                }
                            }
                        }
                        dest.outputStream().buffered().use { out ->
                            for (f in parts) {
                                out.write(f.get())
                            }
                        }
                    } finally {
                        pool.shutdownNow()
                    }
                    buildJsonObject {
                        put("success", true)
                        put("path", destRaw)
                        put("bytes_downloaded", dest.length())
                    }
                }
                "transformPatternedBlocks" -> {
                    cap?.usedSegmentsOrTransform = true
                    val inRaw = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val outRaw = (args.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val opts = args.getOrNull(2) as? JsonObject ?: JsonObject(emptyMap())
                    val src = resolveSandboxedPath(inRaw, cap) ?: error("Invalid input path")
                    val dst = resolveSandboxedPath(outRaw, cap) ?: error("Invalid output path")
                    dst.parentFile?.mkdirs()

                    val segSize = (opts.intVal("segmentSize") ?: 2048).coerceAtLeast(1)
                    val every = (opts.intVal("transformEvery") ?: 1).coerceAtLeast(1)
                    val offset = (opts.intVal("transformOffset") ?: 0).coerceIn(0, every - 1)
                    val partial = opts.bool("transformPartial")
                    val encrypt = opts.str("operation") == "encrypt"
                    val algo = opts.str("algorithm") ?: "blowfish"
                    val mode = opts.str("mode") ?: "cbc"
                    val padding = if (opts.str("padding") == "pkcs7") "PKCS5Padding" else "NoPadding"
                    val keyBytes = decodeEncodedBytes(opts["key"], opts.str("keyEncoding") ?: "utf8")
                    val ivBytes = decodeEncodedBytes(opts["iv"], opts.str("ivEncoding") ?: "utf8")

                    val cipherName = when (algo.lowercase(Locale.ROOT)) {
                        "blowfish" -> "Blowfish/${mode.uppercase(Locale.ROOT)}/$padding"
                        else -> "AES/${mode.uppercase(Locale.ROOT)}/$padding"
                    }
                    val secretKey = SecretKeySpec(keyBytes, if (algo.equals("blowfish", true)) "Blowfish" else "AES")
                    val ivSpec = IvParameterSpec(ivBytes)

                    val buf = ByteArray(segSize)
                    var index = 0L
                    var processed = 0L
                    var transformed = 0L
                    src.inputStream().buffered().use { input ->
                        dst.outputStream().buffered().use { output ->
                            while (true) {
                                var readTotal = 0
                                while (readTotal < segSize) {
                                    val n = input.read(buf, readTotal, segSize - readTotal)
                                    if (n < 0) break
                                    readTotal += n
                                }
                                if (readTotal == 0) break
                                val block = if (readTotal == segSize) buf else buf.copyOf(readTotal)
                                if ((index % every) == offset.toLong() && (readTotal == segSize || partial)) {
                                    val cipher = Cipher.getInstance(cipherName)
                                    cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, secretKey, ivSpec)
                                    output.write(cipher.doFinal(block))
                                    transformed++
                                } else {
                                    output.write(block)
                                }
                                processed += readTotal
                                index++
                            }
                        }
                    }
                    buildJsonObject {
                        put("success", true)
                        put("path", outRaw)
                        put("bytes_processed", processed)
                        put("segments_processed", index)
                        put("segments_transformed", transformed)
                    }
                }
                "exists" -> {
                    val p = resolveSandboxedPath((args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap)
                    JsonPrimitive(p?.exists() == true)
                }
                "getSize" -> {
                    val p = resolveSandboxedPath((args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap)
                        ?: error("Invalid path")
                    val stubSize = cap?.stubbedFileSizes?.get(p.absolutePath)
                    val len = stubSize ?: if (p.isFile) p.length() else error("File does not exist")
                    buildJsonObject { put("success", true); put("size", len) }
                }
                "delete" -> {
                    val p = resolveSandboxedPath((args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap)
                    if (p != null && p.isFile) p.delete()
                    buildJsonObject { put("success", true) }
                }
                "copy", "move" -> {
                    val src = resolveSandboxedPath((args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap) ?: error("Invalid src")
                    val dst = resolveSandboxedPath((args.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap) ?: error("Invalid dst")
                    dst.parentFile?.mkdirs()
                    if (action == "copy") src.copyTo(dst, overwrite = true) else {
                        if (!src.renameTo(dst)) {
                            src.copyTo(dst, overwrite = true)
                            src.delete()
                        }
                    }
                    buildJsonObject { put("success", true) }
                }
                "read" -> {
                    val src = resolveSandboxedPath((args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap) ?: error("Invalid path")
                    val txt = src.readText()
                    buildJsonObject { put("success", true); put("data", txt); put("size", src.length()); put("eof", true) }
                }
                "readBytes" -> {
                    val src = resolveSandboxedPath((args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap) ?: error("Invalid path")
                    val opts = args.getOrNull(1) as? JsonObject
                    val offset = (opts?.longVal("offset") ?: 0L).coerceAtLeast(0L)
                    val length = (opts?.intVal("length") ?: 4 * 1024 * 1024).coerceIn(0, 16 * 1024 * 1024)
                    val encoding = opts?.str("encoding") ?: "base64"
                    val size = src.length()
                    val toRead = (size - offset).coerceIn(0L, length.toLong()).toInt()
                    val dataBytes = ByteArray(toRead)
                    RandomAccessFile(src, "r").use { raf ->
                        raf.seek(offset)
                        raf.readFully(dataBytes)
                    }
                    buildJsonObject {
                        put("success", true)
                        put("data", encodeBytes(dataBytes, encoding))
                        put("offset", offset)
                        put("size", size)
                        put("eof", offset + toRead >= size)
                        put("bytes_read", toRead)
                    }
                }
                "write" -> {
                    val dst = resolveSandboxedPath((args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap) ?: error("Invalid path")
                    val txt = (args.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty()
                    dst.parentFile?.mkdirs()
                    dst.writeText(txt)
                    buildJsonObject { put("success", true); put("bytes_written", txt.toByteArray().size) }
                }
                "writeBytes" -> {
                    val dst = resolveSandboxedPath((args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty(), cap) ?: error("Invalid path")
                    val opts = args.getOrNull(2) as? JsonObject
                    val encoding = opts?.str("encoding") ?: "base64"
                    val data = decodeEncodedBytes(args.getOrNull(1), encoding)
                    dst.parentFile?.mkdirs()
                    val append = opts?.bool("append") == true
                    if (append) dst.appendBytes(data) else dst.writeBytes(data)
                    buildJsonObject { put("success", true); put("bytes_written", data.size) }
                }
                else -> error("Unknown file API: $action")
            }
        }.getOrElse { err ->
            if (action == "exists") JsonPrimitive(false)
            else buildJsonObject {
                put("success", false)
                put("error", err.message ?: "File operation failed")
                put("error_type", if (cap?.cancelled?.get() == true) "cancelled" else "download_error")
            }
        }
    }

    private fun handleGoBackend(action: String, args: JsonArray, cap: CaptureContext?): JsonElement {
        return when (action) {
            "sanitizeFilename" -> {
                val raw = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
                val clean = raw.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_").trimEnd('.', ' ').take(180)
                JsonPrimitive(clean)
            }
            "buildFilename" -> {
                val tpl = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
                val vals = args.getOrNull(1) as? JsonObject
                var out = tpl
                vals?.forEach { (k, v) ->
                    val s = (v as? JsonPrimitive)?.contentOrNull.orEmpty()
                    out = out.replace("{$k}", s)
                }
                JsonPrimitive(out.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_").trimEnd('.', ' ').take(180))
            }
            "getLocalTime" -> {
                val now = ZonedDateTime.now()
                buildJsonObject {
                    put("hour", now.hour)
                    put("minute", now.minute)
                    put("second", now.second)
                    put("timezone", now.zone.id)
                    put("offset", now.offset.totalSeconds)
                }
            }
            "getAudioQuality" -> {
                val rawPath = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
                val file = resolveSandboxedPath(rawPath, cap)
                if (file == null || !file.isFile) {
                    buildJsonObject { put("error", "File not found") }
                } else {
                    probeAudioFile(file)
                }
            }
            "checkISRCExists" -> buildJsonObject { put("exists", false); put("file_path", "") }
            "addToISRCIndex" -> buildJsonObject { put("success", true) }
            "getLyricsLRC" -> buildJsonObject { put("lyrics", ""); put("lrc", "") }
            else -> JsonNull
        }
    }

    private fun handleMatching(action: String, args: JsonArray): JsonElement {
        val a = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (action == "normalizeString") {
            val cleaned = a.lowercase(Locale.ROOT)
                .replace(Regex("\\s*[(\\[](?:feat\\.?|ft\\.?|with|remaster(?:ed)?|official).*?[)\\]]"), " ")
                .replace(Regex("[^a-z0-9 ]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            return JsonPrimitive(cleaned)
        }
        val b = (args.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty()
        return JsonPrimitive(levenshteinSimilarity(a.trim().lowercase(Locale.ROOT), b.trim().lowercase(Locale.ROOT)))
    }

    private fun handleUrl(action: String, args: JsonArray): JsonElement {
        return when (action) {
            "parse" -> {
                val raw = (args.getOrNull(0) as? JsonPrimitive)?.contentOrNull.orEmpty()
                val base = (args.getOrNull(1) as? JsonPrimitive)?.contentOrNull
                val uri = if (base != null) URI(base).resolve(raw) else URI(raw)
                val scheme = uri.scheme.orEmpty()
                val hostName = uri.host.orEmpty()
                val port = if (uri.port > 0) uri.port.toString() else ""
                val host = if (port.isNotEmpty()) "$hostName:$port" else hostName
                val pathname = uri.rawPath.orEmpty().ifEmpty { if (hostName.isNotEmpty()) "/" else "" }
                val search = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
                val hash = uri.rawFragment?.takeIf { it.isNotEmpty() }?.let { "#$it" }.orEmpty()
                buildJsonObject {
                    put("href", uri.toString())
                    put("origin", if (hostName.isNotEmpty()) "$scheme://$host" else "null")
                    put("protocol", "$scheme:")
                    put("host", host)
                    put("hostname", hostName)
                    put("port", port)
                    put("pathname", pathname)
                    put("search", search)
                    put("hash", hash)
                    put("username", "")
                    put("password", "")
                }
            }
            "query" -> {
                val init = args.getOrNull(0)
                val pairs = mutableListOf<Pair<String, String>>()
                when (init) {
                    is JsonArray -> init.forEach { el ->
                        val pair = el as? JsonArray
                        if (pair != null && pair.size >= 2) {
                            pairs.add(((pair[0] as? JsonPrimitive)?.contentOrNull.orEmpty()) to ((pair[1] as? JsonPrimitive)?.contentOrNull.orEmpty()))
                        }
                    }
                    is JsonObject -> init.forEach { (k, v) -> pairs.add(k to ((v as? JsonPrimitive)?.contentOrNull.orEmpty())) }
                    else -> {
                        val raw = (init as? JsonPrimitive)?.contentOrNull.orEmpty().removePrefix("?")
                        raw.split('&').filter { it.isNotEmpty() }.forEach { part ->
                            val idx = part.indexOf('=')
                            if (idx >= 0) {
                                pairs.add(urlDec(part.substring(0, idx)) to urlDec(part.substring(idx + 1)))
                            } else {
                                pairs.add(urlDec(part) to "")
                            }
                        }
                    }
                }
                buildJsonArray {
                    pairs.forEach { (k, v) -> add(buildJsonArray { add(JsonPrimitive(k)); add(JsonPrimitive(v)) }) }
                }
            }
            "encode" -> {
                val list = args.getOrNull(0) as? JsonArray ?: JsonArray(emptyList())
                val str = list.mapNotNull { el ->
                    val p = el as? JsonArray ?: return@mapNotNull null
                    if (p.size < 2) null
                    else {
                        val k = (p[0] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val v = (p[1] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        "${urlEnc(k)}=${urlEnc(v)}"
                    }
                }.joinToString("&")
                JsonPrimitive(str)
            }
            else -> JsonNull
        }
    }

    private fun handleUtils(action: String, args: JsonArray, cap: CaptureContext?): JsonElement {
        val first = args.getOrNull(0)
        val second = args.getOrNull(1)
        val s1 = (first as? JsonPrimitive)?.contentOrNull.orEmpty()
        val s2 = (second as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (action) {
            "isDownloadCancelled", "isRequestCancelled" -> JsonPrimitive(cap?.cancelled?.get() == true)
            "appVersion" -> JsonPrimitive("5.3.0")
            "appUserAgent" -> JsonPrimitive("UMtify/1.0 Mornye-compatible/5.3.0")
            "randomUserAgent" -> JsonPrimitive(DEFAULT_USER_AGENT)
            "setDownloadStatus" -> JsonPrimitive(true)
            "getResolutionRemainingMs" -> {
                val spent = if (cap != null) (System.currentTimeMillis() - cap.startedMs).coerceAtLeast(0L) else 0L
                val rem = ((cap?.resolutionBudgetMs ?: 60_000L) - spent).coerceAtLeast(0L)
                JsonPrimitive(rem)
            }
            "sleep" -> {
                val ms = ((first as? JsonPrimitive)?.longOrNull ?: 0L).coerceIn(0L, 60_000L)
                Thread.sleep(ms)
                JsonPrimitive(true)
            }
            "base64Encode" -> JsonPrimitive(Base64.encodeToString(s1.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            "base64Decode" -> JsonPrimitive(runCatching { Base64.decode(s1, Base64.DEFAULT).toString(Charsets.UTF_8) }.getOrDefault(""))
            "md5" -> JsonPrimitive(digestHex("MD5", s1.toByteArray(Charsets.UTF_8)))
            "sha256" -> JsonPrimitive(digestHex("SHA-256", s1.toByteArray(Charsets.UTF_8)))
            "hmacSHA256" -> JsonPrimitive(hmacBytes("HmacSHA256", s2.toByteArray(Charsets.UTF_8), s1.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) })
            "hmacSHA256Base64" -> JsonPrimitive(Base64.encodeToString(hmacBytes("HmacSHA256", s2.toByteArray(Charsets.UTF_8), s1.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
            "hmacSHA1" -> {
                val k = decodeByteArg(first)
                val d = decodeByteArg(second)
                val mac = hmacBytes("HmacSHA1", k, d)
                buildJsonArray { mac.forEach { add(JsonPrimitive(it.toInt() and 0xFF)) } }
            }
            "generateKey" -> {
                val len = ((first as? JsonPrimitive)?.intOrNull ?: 32).coerceIn(1, 4096)
                val bytes = ByteArray(len)
                rng.nextBytes(bytes)
                buildJsonObject {
                    put("success", true)
                    put("key", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    put("hex", bytes.joinToString("") { "%02x".format(it) })
                }
            }
            "encrypt", "decrypt" -> {
                runCatching {
                    val keyBytes = MessageDigest.getInstance("SHA-256").digest(s2.toByteArray(Charsets.UTF_8))
                    val keySpec = SecretKeySpec(keyBytes, "AES")
                    if (action == "encrypt") {
                        val iv = ByteArray(16).also { rng.nextBytes(it) }
                        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                        cipher.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(iv))
                        val enc = cipher.doFinal(s1.toByteArray(Charsets.UTF_8))
                        val combined = iv + enc
                        buildJsonObject { put("success", true); put("data", Base64.encodeToString(combined, Base64.NO_WRAP)) }
                    } else {
                        val raw = Base64.decode(s1, Base64.DEFAULT)
                        val iv = raw.copyOfRange(0, 16)
                        val enc = raw.copyOfRange(16, raw.size)
                        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                        cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
                        buildJsonObject { put("success", true); put("data", cipher.doFinal(enc).toString(Charsets.UTF_8)) }
                    }
                }.getOrElse { err -> buildJsonObject { put("success", false); put("error", err.message ?: "Cipher error") } }
            }
            "encryptBlockCipher", "decryptBlockCipher" -> {
                val opts = second as? JsonObject ?: JsonObject(emptyMap())
                runCatching {
                    val input = decodeEncodedBytes(first, opts.str("inputEncoding") ?: "base64")
                    val algo = opts.str("algorithm") ?: "aes"
                    val mode = opts.str("mode") ?: "cbc"
                    val padding = if (opts.str("padding") == "pkcs7") "PKCS5Padding" else "NoPadding"
                    val key = decodeEncodedBytes(opts["key"], opts.str("keyEncoding") ?: "utf8")
                    val iv = decodeEncodedBytes(opts["iv"], opts.str("ivEncoding") ?: "utf8")
                    val cipherName = if (algo.equals("blowfish", true)) "Blowfish/${mode.uppercase(Locale.ROOT)}/$padding" else "AES/${mode.uppercase(Locale.ROOT)}/$padding"
                    val cipher = Cipher.getInstance(cipherName)
                    val keySpec = SecretKeySpec(key, if (algo.equals("blowfish", true)) "Blowfish" else "AES")
                    cipher.init(if (action == "encryptBlockCipher") Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
                    val out = cipher.doFinal(input)
                    buildJsonObject {
                        put("success", true)
                        put("data", encodeBytes(out, opts.str("outputEncoding") ?: "base64"))
                    }
                }.getOrElse { err -> buildJsonObject { put("success", false); put("error", err.message ?: "Block cipher failed") } }
            }
            "decryptCTRSegments" -> {
                val opts = second as? JsonObject ?: JsonObject(emptyMap())
                runCatching {
                    val data = decodeEncodedBytes(first, opts.str("inputEncoding") ?: "base64").copyOf()
                    val key = decodeEncodedBytes(opts["key"], opts.str("keyEncoding") ?: "hex")
                    val segments = opts["segments"] as? JsonArray ?: JsonArray(emptyList())
                    val keySpec = SecretKeySpec(key, "AES")
                    var count = 0
                    for (segEl in segments) {
                        val seg = segEl as? JsonObject ?: continue
                        val off = seg.intVal("offset") ?: continue
                        val sz = seg.intVal("size") ?: continue
                        if (off < 0 || sz <= 0 || off + sz > data.size) continue
                        val ivRaw = decodeEncodedBytes(seg["iv"], opts.str("ivEncoding") ?: "base64")
                        val iv = ByteArray(16).also { ivRaw.copyInto(it, 0, 0, minOf(ivRaw.size, 16)) }
                        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
                        val dec = cipher.doFinal(data, off, sz)
                        dec.copyInto(data, off)
                        count++
                    }
                    buildJsonObject {
                        put("success", true)
                        put("data", encodeBytes(data, opts.str("outputEncoding") ?: "base64"))
                        put("segments_processed", count)
                    }
                }.getOrElse { err -> buildJsonObject { put("success", false); put("error", err.message ?: "CTR decrypt failed") } }
            }
            else -> JsonNull
        }
    }

    // ---- Helpers ----

    private fun isAllowedNetworkHost(host: String, scheme: String?): Boolean {
        if (scheme == null) return false
        if (!scheme.equals("https", true) && !(scheme.equals("http", true) && (manifest.permissions.allowHttp || isPrivateOrCustomHost(host)))) {
            return false
        }
        val allowed = manifest.permissions.networkHosts
        if (allowed.isEmpty() || "*" in allowed) return true
        val ssHost = manifest.signedSession?.baseUrl?.let { runCatching { URI(it).host?.lowercase(Locale.ROOT) }.getOrNull() }
        if (ssHost != null && host == ssHost) return true
        return allowed.any { pattern ->
            val p = pattern.lowercase(Locale.ROOT).trim()
            when {
                p == "*" -> true
                p.startsWith("*.") -> {
                    val base = p.removePrefix("*.")
                    host == base || host.endsWith(".$base")
                }
                else -> host == p || host.endsWith(".$p")
            }
        } || isPrivateOrCustomHost(host)
    }

    private fun isPrivateOrCustomHost(host: String): Boolean =
        manifest.settings.any { it.grantsNetwork } && host.isNotBlank()

    private fun resolveSandboxedPath(raw: String, cap: CaptureContext?): File? {
        if (raw.isBlank() || '\u0000' in raw) return null
        val f = File(raw)
        val candidate = if (f.isAbsolute) f.canonicalFile else File(filesRoot, raw).canonicalFile
        val bases = listOf(filesRoot.canonicalFile) + cap?.activeGrants.orEmpty().map { it.canonicalFile }
        val allowed = bases.any { base ->
            candidate.path == base.path || candidate.path.startsWith(base.path + File.separator)
        }
        return if (allowed) candidate else null
    }

    private fun probeAudioFile(file: File): JsonObject {
        val header = ByteArray(4096)
        val n = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(0)
        if (n >= 42 && header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() && header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()) {
            // FLAC STREAMINFO starts at byte 8 (4-byte fLaC + 4-byte block header)
            val sr = ((header[18].toInt() and 0xFF) shl 12) or
                ((header[19].toInt() and 0xFF) shl 4) or
                ((header[20].toInt() and 0xF0) ushr 4)
            val bps = (((header[20].toInt() and 0x01) shl 4) or ((header[21].toInt() and 0xF0) ushr 4)) + 1
            val totalSamples = ((header[21].toLong() and 0x0F) shl 32) or
                ((header[22].toLong() and 0xFF) shl 24) or
                ((header[23].toLong() and 0xFF) shl 16) or
                ((header[24].toLong() and 0xFF) shl 8) or
                (header[25].toLong() and 0xFF)
            val durSec = if (sr > 0 && totalSamples > 0) (totalSamples / sr).toDouble() else 0.0
            return buildJsonObject {
                put("success", true)
                put("codec", "flac")
                put("format", "flac")
                put("bitDepth", bps)
                put("bit_depth", bps)
                put("sampleRate", sr)
                put("sample_rate", sr)
                put("totalSamples", totalSamples)
                if (durSec > 0.0) put("duration", durSec)
            }
        }
        val ext = file.extension.lowercase(Locale.ROOT)
        val codec = when (ext) {
            "m4a", "mp4" -> "aac"
            "mp3" -> "mp3"
            "opus", "ogg" -> "opus"
            else -> ext.ifBlank { "unknown" }
        }
        return buildJsonObject {
            put("success", true)
            put("codec", codec)
            put("format", ext.ifBlank { "isomp4" })
        }
    }

    private data class ExtractedStreamUrl(
        val url: String,
        val containerObj: JsonObject?,
    )

    private fun hasStreamMetadata(obj: JsonObject): Boolean {
        val urlKeys = listOf("url", "streamUrl", "stream_url", "downloadUrl", "download_url", "audioUrl", "fileUrl", "cdnUrl")
        if (urlKeys.any { obj.str(it)?.startsWith("http", ignoreCase = true) == true }) return true
        if (obj["streams"] is JsonArray || obj["formats"] is JsonArray || obj["links"] is JsonArray) return true
        return false
    }

    private fun extractStreamUrlFromJson(
        el: JsonElement?,
        parentObj: JsonObject? = null,
        depth: Int = 0,
    ): ExtractedStreamUrl? {
        if (depth > 8 || el == null || el is JsonNull) return null
        return when (el) {
            is JsonPrimitive -> {
                val s = el.contentOrNull?.trim()
                if (s != null && (s.startsWith("https://", ignoreCase = true) || s.startsWith("http://", ignoreCase = true))) {
                    ExtractedStreamUrl(s, parentObj)
                } else null
            }
            is JsonArray -> {
                for (item in el) {
                    extractStreamUrlFromJson(item, parentObj, depth + 1)?.let { return it }
                }
                null
            }
            is JsonObject -> {
                val urlKeys = listOf(
                    "url", "streamUrl", "stream_url", "downloadUrl", "download_url",
                    "audioUrl", "fileUrl", "cdnUrl", "uri", "href", "src",
                )
                for (key in urlKeys) {
                    val v = (el[key] as? JsonPrimitive)?.contentOrNull?.trim()
                    if (v != null && (v.startsWith("https://", ignoreCase = true) || v.startsWith("http://", ignoreCase = true))) {
                        return ExtractedStreamUrl(v, el)
                    }
                }
                val containerKeys = listOf("links", "streams", "formats", "data", "result", "stream", "download")
                for (key in containerKeys) {
                    el[key]?.let { nested ->
                        extractStreamUrlFromJson(nested, el, depth + 1)?.let { return it }
                    }
                }
                for ((k, v) in el) {
                    if (k in urlKeys || k in containerKeys) continue
                    if (v is JsonObject || v is JsonArray || (v is JsonPrimitive && v.isString)) {
                        extractStreamUrlFromJson(v, el, depth + 1)?.let { return it }
                    }
                }
                null
            }
        }
    }

    private fun extractJsDiagnostic(el: JsonElement?): String? {
        if (el == null || el is JsonNull) return null
        return when (el) {
            is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.take(140)
            is JsonObject -> {
                val msg = el.str("error_message")
                    ?: el.str("error")
                    ?: el.str("message")
                    ?: el.str("reason")
                    ?: el.str("error_type")
                    ?: el.str("status")
                (msg?.takeIf { it.isNotBlank() } ?: el.toString()).take(140)
            }
            is JsonArray -> el.toString().take(140)
        }
    }

    private fun buildResolvedStreamFromInfo(
        extracted: ExtractedStreamUrl,
        rootObj: JsonObject?,
        track: MornyeTrack,
        effectiveTrackId: String,
        qualityId: String,
        wantsAtmos: Boolean,
        durationSec: Int?,
    ): MornyeResolvedStream {
        val meta = extracted.containerObj ?: rootObj
        val hdrs = (meta?.get("headers") ?: rootObj?.get("headers"))?.let(::extractStringMap).orEmpty()
        val srRaw = meta?.intVal("sampleRate")
            ?: meta?.intVal("sample_rate")
            ?: rootObj?.intVal("sampleRate")
            ?: rootObj?.intVal("sample_rate")
        val srHz = if (srRaw != null && srRaw in 1..384) srRaw * 1000 else srRaw
        val bd = meta?.intVal("bitDepth")
            ?: meta?.intVal("bit_depth")
            ?: rootObj?.intVal("bitDepth")
            ?: rootObj?.intVal("bit_depth")
        val br = meta?.intVal("bitrate")
            ?: meta?.intVal("bitrateKbps")
            ?: rootObj?.intVal("bitrate")
            ?: rootObj?.intVal("bitrateKbps")
        val codecStr = normalizeCodec(
            meta?.str("format")
                ?: meta?.str("codec")
                ?: meta?.str("audio_codec")
                ?: meta?.str("mimeType")
                ?: rootObj?.str("format")
                ?: rootObj?.str("codec")
                ?: rootObj?.str("audio_codec"),
        ) ?: track.codec
        val urlLower = extracted.url.substringBefore('?').lowercase(Locale.ROOT)
        val isLosslessStream = codecStr in setOf("flac", "alac", "wav", "aiff") ||
            urlLower.endsWith(".flac") ||
            ((codecStr == null || codecStr !in setOf("aac", "mp4a", "opus", "mp3", "ogg", "vorbis")) &&
                (qualityId.contains("LOSSLESS", ignoreCase = true) ||
                    qualityId.contains("HI_RES", ignoreCase = true) ||
                    qualityId.equals("FLAC", ignoreCase = true)))
        return MornyeResolvedStream(
            extensionId = extensionId,
            extensionName = manifest.displayName,
            trackId = effectiveTrackId,
            url = extracted.url,
            headers = hdrs,
            codec = codecStr,
            bitDepth = bd ?: track.bitDepth,
            sampleRateHz = srHz ?: track.sampleRateHz,
            bitrateKbps = br,
            durationSec = track.durationMs?.let { (it / 1000L).toInt() } ?: durationSec,
            isAtmos = (meta?.bool("atmos") == true || rootObj?.bool("atmos") == true) || (wantsAtmos && track.isAtmos),
            isLossless = isLosslessStream,
            qualityId = qualityId,
        )
    }

    private fun parseTracks(el: JsonElement): List<MornyeTrack> {
        val arr = when (el) {
            is JsonArray -> el
            is JsonObject -> {
                val tracksObj = el["tracks"] as? JsonObject
                val dataObj = el["data"] as? JsonObject
                (el["tracks"] as? JsonArray)
                    ?: (tracksObj?.get("items") as? JsonArray)
                    ?: (el["items"] as? JsonArray)
                    ?: (el["results"] as? JsonArray)
                    ?: (el["data"] as? JsonArray)
                    ?: (dataObj?.get("items") as? JsonArray)
                    ?: (dataObj?.get("tracks") as? JsonArray)
                    ?: ((el["album"] as? JsonObject)?.get("tracks") as? JsonArray)
                    ?: ((el["artist"] as? JsonObject)?.get("top_tracks") as? JsonArray)
                    ?: (el["track"] as? JsonObject)?.let { JsonArray(listOf(it)) }
                    ?: if (
                        el.containsKey("id") || el.containsKey("asin") || el.containsKey("trackId")
                    ) JsonArray(listOf(el)) else null
            }
            else -> null
        } ?: return emptyList()

        return arr.mapIndexedNotNull { idx, item ->
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null
            val itemType = obj.str("item_type")
            if (itemType != null && itemType != "track") return@mapIndexedNotNull null
            val id = obj.str("id") ?: obj.str("asin") ?: obj.str("trackId") ?: obj.str("url") ?: return@mapIndexedNotNull null
            val name = obj.str("name") ?: obj.str("title") ?: return@mapIndexedNotNull null
            val artists = extractArtistsText(obj)
            val durMs = obj.longVal("duration_ms") ?: obj.longVal("durationMs") ?: obj.longVal("duration")?.let { it * 1000L }
            val srRaw = obj.intVal("sample_rate") ?: obj.intVal("sampleRate")
            val srHz = if (srRaw != null && srRaw in 1..384) srRaw * 1000 else srRaw
            val qStr = obj.str("audio_quality") ?: obj.str("audioQuality") ?: obj.str("quality")
            val atmos = qStr?.contains("ATMOS", true) == true || obj.str("audio_mode")?.contains("ATMOS", true) == true
            MornyeTrack(
                id = id,
                title = name,
                artists = artists,
                album = obj.str("album_name") ?: obj.str("albumName") ?: (obj["album"] as? JsonObject)?.str("name") ?: obj.str("album"),
                durationMs = durMs,
                isrc = obj.str("isrc")?.takeIf { it.isNotBlank() },
                quality = qStr,
                codec = normalizeCodec(obj.str("codec") ?: obj.str("audio_codec")),
                bitDepth = obj.intVal("bit_depth") ?: obj.intVal("bitDepth"),
                sampleRateHz = srHz,
                artworkUrl = obj.str("cover_url") ?: obj.str("artwork") ?: obj.str("cover"),
                isAtmos = atmos,
                raw = obj,
                nativeIndex = idx,
            )
        }
    }

    private fun pickBestTrack(
        candidates: List<MornyeTrack>,
        targetTitle: String,
        targetArtist: String,
        targetIsrc: String?,
        targetDurSec: Int?,
    ): MornyeTrack? {
        if (candidates.isEmpty()) return null
        if (!targetIsrc.isNullOrBlank()) {
            candidates.firstOrNull { it.isrc.equals(targetIsrc, ignoreCase = true) }?.let { return it }
        }
        val normTitle = normalizeMatchText(targetTitle)
        val normArtist = normalizeMatchText(targetArtist)
        return candidates.mapNotNull { cand ->
            val candDurSec = cand.durationMs?.let { (it / 1000L).toInt() }
            if (targetDurSec != null && candDurSec != null && kotlin.math.abs(targetDurSec - candDurSec) > 12) {
                return@mapNotNull null
            }
            val tSim = levenshteinSimilarity(normTitle, normalizeMatchText(cand.title))
            val aSim = if (normArtist.isBlank() || cand.artists.isBlank()) 0.5 else levenshteinSimilarity(normArtist, normalizeMatchText(cand.artists))
            val score = tSim * 0.65 + aSim * 0.35
            if (tSim >= 0.55) cand to score else null
        }.maxByOrNull { it.second }?.first
    }

    private fun buildAvailabilityOptions(track: JsonObject, trackId: String): JsonObject {
        val provider = manifest.providerKey
        return buildJsonObject {
            put("track", track)
            put("duration_ms", track["duration_ms"] ?: JsonPrimitive(0))
            for (field in listOf("spotify_id", "deezer_id", "qobuz_id", "tidal_id")) {
                track.str(field)?.takeIf { it.isNotBlank() }?.let { put(field, it) }
            }
            if (provider in listOf("qobuz", "tidal")) {
                put("${provider}_id", trackId)
            } else if (provider in listOf("soundcloud", "ytmusic-spotiflac") || provider.startsWith("amazon")) {
                put("spotify_id", trackId)
            } else if (provider == "deezer") {
                put("deezer_id", trackId)
            }
        }
    }

    private fun mergeTrack(base: JsonObject, extra: JsonObject): JsonObject = buildJsonObject {
        base.forEach { (k, v) -> put(k, v) }
        extra.forEach { (k, v) ->
            if (v !is JsonNull && (v !is JsonPrimitive || !v.isString || v.content.isNotBlank())) {
                put(k, v)
            }
        }
    }

    private fun chooseQuality(wantsLossless: Boolean, wantsAtmos: Boolean, settings: JsonObject): String {
        val options = manifest.qualityOptions
        if (options.isEmpty()) return "LOSSLESS"
        if (wantsAtmos) {
            options.firstOrNull { it.isSpatial }?.let { return it.id }
        }
        val configured = settings.str("downloadQuality")
        if (!configured.isNullOrBlank()) {
            val mapped = providerQualityAlias(configured)
            if (options.any { it.id.equals(mapped, ignoreCase = true) && (!it.isSpatial || wantsAtmos) }) {
                return mapped
            }
        }
        val stereo = options.filterNot { it.isSpatial }
        if (wantsLossless) {
            stereo.firstOrNull { it.id.equals("HI_RES_LOSSLESS", true) }?.let { return it.id }
            stereo.firstOrNull { it.id.equals("LOSSLESS", true) }?.let { return it.id }
            stereo.firstOrNull { it.isLossless }?.let { return it.id }
        } else {
            stereo.firstOrNull { !it.isLossless }?.let { return it.id }
        }
        return stereo.firstOrNull()?.id ?: options.first().id
    }

    private fun providerQualityAlias(raw: String): String {
        val value = raw.trim().uppercase(Locale.ROOT)
        val provider = manifest.providerKey.lowercase(Locale.ROOT)
        return when {
            "apple" in provider -> when (value) {
                "ALAC", "FLAC", "LOSSLESS", "HI_RES", "HI_RES_LOSSLESS" -> "ALAC_LOSSLESS"
                "ATMOS", "DOLBY", "DOLBY_ATMOS" -> "DOLBY_ATMOS"
                "AC3", "AC-3", "DOLBY_DIGITAL" -> "DOLBY_DIGITAL"
                "AAC", "HIGH", "LOSSY", "AAC_256" -> "AAC_256"
                else -> value
            }
            "qobuz" in provider -> when (value) {
                "27", "HI_RES_MAX", "HI_RES_LOSSLESS", "MAX" -> "HI_RES_LOSSLESS"
                "7", "HI_RES", "24_BIT" -> "HI_RES"
                "6", "LOSSLESS", "CD", "FLAC" -> "LOSSLESS"
                else -> value
            }
            "tidal" in provider -> when (value) {
                "HI_RES", "FLAC", "HI_RES_FLAC" -> "HI_RES_LOSSLESS"
                "LOSSLESS", "CD" -> "LOSSLESS"
                "HIGH", "LOW", "DOLBY_ATMOS" -> value
                else -> value
            }
            "jiosaavn" in provider -> when (value) {
                "320", "320KBPS" -> "AAC_320"
                "160", "160KBPS" -> "AAC_160"
                "96", "96KBPS" -> "AAC_96"
                "48", "48KBPS" -> "AAC_48"
                "12", "12KBPS" -> "AAC_12"
                else -> value
            }
            "soundcloud" in provider -> "aac_160"
            provider.startsWith("amazon") -> when (value) {
                "BEST", "ULTRA_HD", "HD", "LOSSLESS", "FLAC", "HI_RES", "HI_RES_LOSSLESS" -> "best"
                "OPUS", "HIGH" -> "opus"
                "EAC3", "DOLBY_DIGITAL_PLUS" -> "eac3"
                "AC4", "DOLBY_ATMOS" -> "ac4"
                else -> value
            }
            else -> value
        }
    }

    private fun buildQualityCandidates(chosenQuality: String, wantsLossless: Boolean, settings: JsonObject): List<String> {
        val provider = manifest.providerKey.lowercase(Locale.ROOT)
        val manifestIds = manifest.qualityOptions
            .filterNot { it.isSpatial }
            .let { opts -> if (wantsLossless) opts.sortedByDescending { it.isLossless } else opts }
            .map { it.id }
        val configuredIds = listOfNotNull(
            settings.str("downloadQuality"),
            settings.str("quality"),
            settings.str("audioQuality"),
            settings.str("streamQuality"),
        ).filter { it.isNotBlank() }
        val providerFallbacks = when {
            "apple" in provider -> listOf(
                "ALAC_LOSSLESS",
                "DOLBY_ATMOS",
                "DOLBY_DIGITAL",
                "AAC_256",
                "ALAC",
                "AAC",
            )
            "qobuz" in provider -> listOf(
                "HI_RES_LOSSLESS",
                "HI_RES",
                "LOSSLESS",
                "27",
                "7",
                "6",
            )
            "tidal" in provider -> listOf(
                "HI_RES_LOSSLESS",
                "LOSSLESS",
                "HIGH",
                "LOW",
                "DOLBY_ATMOS",
            )
            "soundcloud" in provider -> listOf("aac_160", "AAC_160", "HIGH", "STANDARD")
            "jiosaavn" in provider -> listOf(
                "AAC_320",
                "AAC_160",
                "AAC_96",
                "AAC_48",
                "AAC_12",
            )
            provider.startsWith("amazon") -> listOf("best", "opus", "eac3", "ac4")
            else -> listOf("HI_RES_LOSSLESS", "LOSSLESS", "FLAC", "HIGH")
        }
        return (listOf(chosenQuality) + configuredIds + manifestIds + providerFallbacks)
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun extractArtistsText(obj: JsonObject): String {
        val arr = obj["artists"] as? JsonArray
        if (arr != null) {
            return arr.mapNotNull { el ->
                when (el) {
                    is JsonPrimitive -> el.contentOrNull
                    is JsonObject -> el.str("name")
                    else -> null
                }
            }.filter { it.isNotBlank() }.joinToString(", ")
        }
        return obj.str("artists") ?: (obj["artist"] as? JsonObject)?.str("name") ?: obj.str("artist").orEmpty()
    }

    private fun extractStringMap(el: JsonElement?): Map<String, String> {
        val obj = el as? JsonObject ?: return emptyMap()
        return obj.entries.mapNotNull { (k, v) ->
            (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
        }.toMap()
    }

    private fun normalizeCodec(raw: String?): String? {
        val t = raw?.lowercase(Locale.ROOT)?.trim() ?: return null
        return when {
            "flac" in t -> "flac"
            "alac" in t -> "alac"
            "opus" in t -> "opus"
            "vorbis" in t -> "vorbis"
            "eac3" in t || "ec-3" in t || "e-ac-3" in t -> "eac3"
            "aac" in t || "mp4a" in t || "m4a" in t -> "aac"
            "mp3" in t || "mpeg" in t -> "mp3"
            else -> t.takeIf { it.isNotBlank() }
        }
    }

    private fun normalizeMatchText(s: String): String =
        s.lowercase(Locale.ROOT)
            .replace(Regex("\\s*[(\\[](?:feat\\.?|ft\\.?|with|remaster(?:ed)?|official).*?[)\\]]"), " ")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun levenshteinSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return 1.0 - prev[b.length].toDouble() / maxOf(a.length, b.length)
    }

    private fun decodeByteArg(el: JsonElement?): ByteArray {
        return when (el) {
            is JsonArray -> ByteArray(el.size) { i -> ((el[i] as? JsonPrimitive)?.intOrNull ?: 0).toByte() }
            is JsonObject -> {
                val arr = el["__bytes"] as? JsonArray ?: return ByteArray(0)
                ByteArray(arr.size) { i -> ((arr[i] as? JsonPrimitive)?.intOrNull ?: 0).toByte() }
            }
            is JsonPrimitive -> el.contentOrNull.orEmpty().toByteArray(Charsets.UTF_8)
            else -> ByteArray(0)
        }
    }

    private fun decodeEncodedBytes(el: JsonElement?, encoding: String): ByteArray {
        if (el == null || el is JsonNull) return ByteArray(0)
        if (el is JsonArray || el is JsonObject) return decodeByteArg(el)
        val str = (el as? JsonPrimitive)?.contentOrNull.orEmpty()
        return when (encoding.lowercase(Locale.ROOT)) {
            "hex" -> str.chunked(2).mapNotNull { it.toIntOrNull(16)?.toByte() }.toByteArray()
            "base64" -> runCatching { Base64.decode(str, Base64.DEFAULT) }.getOrDefault(ByteArray(0))
            else -> str.toByteArray(Charsets.UTF_8)
        }
    }

    private fun encodeBytes(bytes: ByteArray, encoding: String): JsonElement = when (encoding.lowercase(Locale.ROOT)) {
        "hex" -> JsonPrimitive(bytes.joinToString("") { "%02x".format(it) })
        "utf8", "utf-8" -> JsonPrimitive(bytes.toString(Charsets.UTF_8))
        else -> JsonPrimitive(Base64.encodeToString(bytes, Base64.NO_WRAP))
    }

    private fun digestHex(algo: String, data: ByteArray): String =
        MessageDigest.getInstance(algo).digest(data).joinToString("") { "%02x".format(it) }

    private fun hmacBytes(algo: String, key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance(algo)
        mac.init(SecretKeySpec(key, algo))
        return mac.doFinal(data)
    }

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun urlDec(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun pruneOldStreamFiles(dir: File) {
        val files = dir.listFiles() ?: return
        if (files.size <= 12) return
        files.sortedBy { it.lastModified() }
            .take(files.size - 10)
            .forEach { runCatching { it.delete() } }
    }

    override fun close() {
        val closing = qjs
        qjs = null
        closing?.let { runCatching { it.close() } }
    }

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

        private val MORNYE_PRELUDE = """
(function(bridge, config) {
  'use strict';
  const stringify = JSON.stringify, parse = JSON.parse;
  const callbacks = new Map(); let nextCallback = 0, extension;
  function pack(value, seen = []) {
    if (value == null) return null;
    if (typeof value === 'function') { const id = ++nextCallback; callbacks.set(id, value); return {__callback:id}; }
    if (value instanceof ArrayBuffer) return {__bytes:Array.from(new Uint8Array(value)), __buffer:true};
    if (ArrayBuffer.isView(value)) return {__bytes:Array.from(new Uint8Array(value.buffer, value.byteOffset, value.byteLength))};
    if (typeof value !== 'object') return value;
    if (seen.length > 100 || seen.includes(value)) throw Error('Cyclic or deeply nested value');
    if (Array.isArray(value)) return value.map(v => pack(v, [...seen,value]));
    const out = Object.create(null);
    for (const k of Object.keys(value)) out[k] = pack(value[k], [...seen,value]);
    return out;
  }
  function extractTrackArray(res) {
    if (!res) return [];
    if (Array.isArray(res)) return res;
    if (typeof res === 'object') {
      if (Array.isArray(res.tracks)) return res.tracks;
      if (res.tracks && typeof res.tracks === 'object' && Array.isArray(res.tracks.items)) return res.tracks.items;
      if (Array.isArray(res.items)) return res.items;
      if (Array.isArray(res.results)) return res.results;
      if (Array.isArray(res.data)) return res.data;
      if (res.data && typeof res.data === 'object' && Array.isArray(res.data.items)) return res.data.items;
      if (res.data && typeof res.data === 'object' && Array.isArray(res.data.tracks)) return res.data.tracks;
      if (res.album && typeof res.album === 'object' && Array.isArray(res.album.tracks)) return res.album.tracks;
      if (res.artist && typeof res.artist === 'object' && Array.isArray(res.artist.top_tracks)) return res.artist.top_tracks;
      if (res.track && typeof res.track === 'object') return [res.track];
      if ('id' in res || 'asin' in res || 'trackId' in res) return [res];
    }
    return [];
  }
  function unpack(value) {
    if (!value || typeof value !== 'object') return value;
    if (typeof value.__mornyeNativeTrackIdx === 'number') {
      const arr = globalThis.__mornyeMatchedTracks;
      if (Array.isArray(arr) && value.__mornyeNativeTrackIdx >= 0 && value.__mornyeNativeTrackIdx < arr.length) return arr[value.__mornyeNativeTrackIdx];
    }
    if (value.__mornyeHydratedTrack === true && globalThis.__mornyeHydratedTrack && typeof globalThis.__mornyeHydratedTrack === 'object') {
      return globalThis.__mornyeHydratedTrack;
    }
    if (value.__bytes) { const bytes = new Uint8Array(value.__bytes); return value.__buffer ? bytes.buffer : bytes; }
    if (value.__callback) return (...args) => call('callback', [value.__callback,args]);
    if (Array.isArray(value)) return value.map(unpack);
    const out = {}; for (const k of Object.keys(value)) Object.defineProperty(out,k,{value:unpack(value[k]),writable:true,enumerable:true,configurable:true}); return out;
  }
  function call(method, args = []) {
    const result = parse(bridge(method, stringify(pack(args))));
    if (result.failure) throw Error(result.failure);
    return unpack(result.value);
  }
  function goJSON(value) {
    function convert(v, seen = []) {
      if (v == null) return null;
      if (v instanceof Uint8Array) return call('base64Bytes',[Array.from(v)]);
      if (typeof v === 'number' && !Number.isFinite(v)) throw Error('Unsupported JSON number');
      if (typeof v !== 'object') { if (typeof v === 'function' || typeof v === 'bigint' || typeof v === 'symbol') throw Error('Unsupported JSON value'); return v; }
      if (seen.includes(v) || seen.length > 100) throw Error('Cyclic JSON');
      if (v instanceof Date) return v.toISOString();
      if (Array.isArray(v)) return v.map(x => convert(x,[...seen,v]));
      const out = Object.create(null); for (const k of Object.keys(v).sort()) out[k] = convert(v[k],[...seen,v]); return out;
    }
    return stringify(convert(value)).replace(/[<>&\u2028\u2029]/g, c => '\\u'+c.charCodeAt(0).toString(16).padStart(4,'0'));
  }
  globalThis.registerExtension = value => { extension = value; globalThis.extension = value; };
  globalThis.settings = unpack(config.settings || {});
  if (config.permissions && config.permissions.storage) {
    globalThis.storage = {
      get: (key,fallback) => { const r=call('storage.get',[String(key)]); return r.found ? r.value : fallback; },
      set: (key,value) => call('storage.set',[String(key),parse(goJSON(value))]).success,
      remove: key => call('storage.remove',[String(key)]).success,
      clear: () => call('storage.clear').success,
    };
    globalThis.storage.getItem = globalThis.storage.get;
    globalThis.storage.setItem = globalThis.storage.set;
    globalThis.storage.removeItem = globalThis.storage.remove;
    globalThis.credentials = {
      get: (key,fallback) => { const r=call('credentials.get',[String(key)]); return r.found ? r.value : fallback; },
      store: (key,value) => call('credentials.set',[String(key),parse(goJSON(value))]),
      remove: key => call('credentials.remove',[String(key)]).success,
      has: key => call('credentials.get',[String(key)]).found,
    };
  }
  function request(url,method,body,headers,asFetch) {
    body = body == null ? '' : typeof body === 'object' ? goJSON(body) : String(body);
    const r = call('http.request',[String(url),{method,body,headers:headers || {},asFetch:!!asFetch}]) || {};
    const statusNum = Number(r.status != null ? r.status : 0);
    r.status = Number.isFinite(statusNum) ? statusNum : 0;
    r.statusCode = r.status;
    r.ok = Boolean(r.status >= 200 && r.status < 300);
    r.statusText = String(r.statusText || (r.ok ? 'OK' : ''));
    r.url = String(r.url || url);
    r.body = r.body != null ? String(r.body) : '';
    r.data = r.body;
    const rawHeaders = (r.headers && typeof r.headers === 'object') ? r.headers : {};
    const lowerHeaders = {};
    for (const k of Object.keys(rawHeaders)) { lowerHeaders[k.toLowerCase()] = rawHeaders[k]; }
    const hdrObj = Object.assign({}, lowerHeaders);
    Object.defineProperty(hdrObj, 'get', { value: k => { const lk = String(k).toLowerCase(); return lk in lowerHeaders ? lowerHeaders[lk] : null; }, enumerable: false });
    Object.defineProperty(hdrObj, 'has', { value: k => String(k).toLowerCase() in lowerHeaders, enumerable: false });
    Object.defineProperty(hdrObj, 'entries', { value: () => Object.entries(lowerHeaders), enumerable: false });
    Object.defineProperty(hdrObj, 'forEach', { value: fn => Object.entries(lowerHeaders).forEach(([k,v]) => fn(v,k,hdrObj)), enumerable: false });
    r.headers = hdrObj;
    if (!asFetch) return r;
    r.bodyUsed = false;
    r.text = () => { r.bodyUsed = true; return r.body; };
    r.json = () => { r.bodyUsed = true; try { return parse(r.body); } catch (e) { throw Error('Invalid JSON response: ' + e.message); } };
    r.arrayBuffer = () => call('decodeBase64Bytes',[r.binary || '']);
    r.clone = () => Object.assign({}, r, { bodyUsed:false });
    return r;
  }
  if (config.permissions && config.permissions.network && config.permissions.network.length) {
    globalThis.http = {
      get:(url,headers)=>request(url,'GET',null,headers), delete:(url,headers)=>request(url,'DELETE',null,headers),
      post:(url,body,headers)=>request(url,'POST',body,headers), put:(url,body,headers)=>request(url,'PUT',body,headers),
      patch:(url,body,headers)=>request(url,'PATCH',body,headers),
      request:(url,opts={})=>request(url,opts.method || 'GET',opts.body,opts.headers),
      clearCookies:()=>call('http.clearCookies'),
    };
    globalThis.httpGet=(url,headers)=>globalThis.http.get(url,headers);
    globalThis.httpPost=(url,body,headers)=>globalThis.http.post(url,body,headers);
    globalThis.httpRequest=(url,opts={})=>globalThis.http.request(url,opts);
    globalThis.fetch = (url,opts={})=>request(url,opts.method || 'GET',opts.body,opts.headers,true);
    globalThis.auth = {};
    for (const name of ['openAuthUrl','getAuthCode','setAuthCode','getTokens','isAuthenticated','clearAuth','getPKCE','startOAuthWithPKCE','exchangeCodeWithPKCE']) auth[name]=(...args)=>call('auth.'+name,args);
    auth.generatePKCE = length => call('auth.generatePKCE',[(Number.isInteger(length) && length>=43 && length<=128) ? Math.trunc(length) : 64]);
    if (config.signedSession) {
      globalThis.session = {};
      for (const name of ['status','clear','completeGrant']) session[name]=(...args)=>call('session.'+name,args);
      session.signedFetch = (method,path,body,headers)=>call('session.signedFetch',[method,path,body == null ? '' : typeof body === 'object' ? goJSON(body) : String(body),headers || {}]);
    }
  }
  if (config.permissions && config.permissions.file) {
    globalThis.file = {};
    for (const name of ['exists','read','write','delete','copy','move','getSize','readBytes','writeBytes','download','downloadSegments','transformPatternedBlocks']) file[name]=(...args)=>call('file.'+name,args);
    globalThis.ffmpeg = {getInfo:path=>call('ffmpeg.getInfo',[path]), convert:(...args)=>call('ffmpeg.convert',args)};
    if (config.rawFfmpeg) ffmpeg.execute=()=>({success:false,error:'Raw FFmpeg execution is disabled; use ffmpeg.convert'});
  }
  globalThis.log = {}; for (const level of ['debug','info','warn','error']) log[level]=(...args)=>call('log',[level,args.map(v=>typeof v === 'object' ? '<object>' : String(v)).slice(0,8)]);
  globalThis.console={log:log.info,warn:log.warn,error:log.error};
  globalThis.matching={compareStrings:(a,b)=>call('matching.compareStrings',[String(a),String(b)]),compareDuration:(a,b,t=3000)=>Math.abs(Number(a)-Number(b))<=t,normalizeString:v=>call('matching.normalizeString',[String(v)])};
  globalThis.gobackend = {}; for (const name of ['sanitizeFilename','buildFilename','getLocalTime','getAudioQuality','getLyricsLRC','checkISRCExists','addToISRCIndex']) gobackend[name]=(...args)=>call('gobackend.'+name,args);
  globalThis.utils = {};
  for (const name of ['isDownloadCancelled','isRequestCancelled','randomUserAgent','appVersion','appUserAgent','setDownloadStatus','getResolutionRemainingMs','encrypt','decrypt','generateKey','encryptBlockCipher','decryptBlockCipher','decryptCTRSegments','base64Encode','base64Decode','md5','sha256','hmacSHA256','hmacSHA256Base64','hmacSHA1','sleep']) utils[name]=(...args)=>call('utils.'+name,args);
  utils.parseJSON=v=>{try{return parse(goJSON(parse(String(v))));}catch{}};
  utils.stringifyJSON=v=>{try{return goJSON(v);}catch{return '';}};
  globalThis.btoa=v=>utils.base64Encode(String(v)); globalThis.atob=v=>utils.base64Decode(String(v));
  globalThis.TextEncoder=function(){this.encoding='utf-8';this.encode=v=>call('encode',[String(v ?? '')]);this.encodeInto=v=>{const n=this.encode(v).length;return {read:n,written:n};};};
  globalThis.TextDecoder=function(encoding='utf-8'){this.encoding=encoding;this.decode=v=>typeof v==='string'?v:call('decode',[Array.from(v || [])]);};
  globalThis.URL=function(input,base){const parsed=call('url.parse',[String(input),base == null ? null : String(base)]);Object.assign(this,parsed);this.searchParams=new URLSearchParams(parsed.search,encoded=>{const before=parsed.href.split('?')[0],hash=parsed.hash || '';parsed.search=encoded?'?'+encoded:'';parsed.href=before+parsed.search+hash;this.search=parsed.search;this.href=parsed.href;});this.toString=this.toJSON=()=>parsed.href;};
  globalThis.URLSearchParams=function(init='',onChange){
    const entries=call('url.query',[init]);
    const changed=()=>onChange?.(call('url.encode',[entries]));
    this.get=k=>entries.find(e=>e[0]===String(k))?.[1] ?? null;
    this.getAll=k=>entries.filter(e=>e[0]===String(k)).map(e=>e[1]);this.has=k=>entries.some(e=>e[0]===String(k));
    this.append=(k,v)=>{entries.push([String(k),String(v)]);changed();};
    this.delete=k=>{for(let i=entries.length-1;i>=0;i--)if(entries[i][0]===String(k))entries.splice(i,1);changed();};
    this.set=(k,v)=>{for(let i=entries.length-1;i>=0;i--)if(entries[i][0]===String(k))entries.splice(i,1);entries.push([String(k),String(v)]);changed();};
    this.entries=()=>entries.map(e=>[e[0],e[1]]);
    this.forEach=fn=>entries.forEach(e=>fn(e[1],e[0],this));
    this.keys=()=>entries.map(e=>e[0]);
    this.values=()=>entries.map(e=>e[1]);
    this.toString=()=>call('url.encode',[entries]);
  };
  return {
    registered:()=>!!extension && typeof extension==='object',
    methods:()=>stringify(Object.keys(extension || {}).filter(k=>typeof extension[k]==='function')),
    callback:(id,args)=>{const fn=callbacks.get(id);if(fn)return fn(...unpack(parse(args)));},
    invoke:(name,args)=>{
      args=unpack(parse(args));
      if(name==='getPlaylist' && !extension.getPlaylist)name='getAlbum';
      if(name==='handleUrl' && !extension.handleUrl && extension.handleURL)name='handleURL';
      if(name==='download')args.splice(3,0,value=>call('progress',[Math.max(0,Math.min(100,Number(value)||0))]));
      if(name==='postProcessV2' && !extension.postProcessV2){name='postProcess';args[0]=args[0].path;}
      const fn=(extension && extension[name]) || globalThis[name];
      const result=typeof fn==='function'?fn.apply(extension,args):name==='completeGrant' && config.signedSession?session.completeGrant(...args):null;
      const isSearch=(name==='searchTracks'||name==='customSearch'||name==='search'||name==='matchTrack');
      const isGetTrack=(name==='getTrack');
      const finish=v=>{
        if(isSearch){globalThis.__mornyeMatchedTracks=extractTrackArray(v);globalThis.__mornyeHydratedTrack=null;}
        else if(isGetTrack && v && typeof v==='object'){globalThis.__mornyeHydratedTrack=(v.track && typeof v.track==='object')?v.track:v;}
        return stringify(pack(v));
      };
      if(result && typeof result.then==='function')return result.then(finish);
      return finish(result);
    },
  };
})
        """.trimIndent()
    }
}
