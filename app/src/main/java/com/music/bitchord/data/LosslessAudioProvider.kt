package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.LruCache
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.SourceRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

data class LosslessStreamResult(
    val streamUrl: String,
    val mimeType: String = "audio/flac",
    /** Stated/measured only; null when the mirror did not say. */
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val fileExtension: String = "flac",
    val sourceName: String = "Hi-Res FLAC",
    val durationSec: Int = 0,
    /** Exact file size when stated or read from a probe's Content-Range. */
    val sizeBytes: Long? = null,
    /** Stated compressed bitrate only; never the PCM rate dressed as one. */
    val bitrateKbps: Int? = null,
    /**
     * The lossless codec as stated/probed (`flac`, `alac`, `wav`,
     * `aiff`) — never a hardcoded `flac` stamped over an ALAC/WAV
     * answer. Defaults to FLAC only for the direct-binary probe
     * that verified the `fLaC` magic itself.
     */
    val codec: String = "flac",
)

object LosslessAudioProvider {
    private const val TAG = "LosslessAudioProvider"

    private const val BENCHMARK_PREFS = "umtify_lossless_benchmark"
    private const val KEY_LAST_BENCHMARK_AT = "last_benchmark_at_ms"
    private const val KEY_RANKED_MIRRORS = "ranked_mirrors"

    /** How long a persisted mirror ranking is trusted across cold starts. */
    internal const val BENCHMARK_TTL_MS = 24L * 60 * 60 * 1000

    const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    data class ExtensionTrackSummary(
        val encodedId: String,
        val title: String,
        val artist: String,
        val durationSec: Int,
        val quality: String,
    )

    val BUILTIN_ENDPOINTS = listOf(
        "https://tracks.monochrome.st",
        "https://dab.yeet.su",
        "https://squid.wtf",
        "https://triton.squid.wtf",
        "https://api.zarz.moe",
        "https://tidal.kinoko.eu.org",
        "https://api.monochrome.tf",
        "https://hifi.monochrome.tf",
        "https://trident.monochrome.tf",
        "https://wolf.qqdl.site",
        "https://maus.qqdl.site",
        "https://katze.qqdl.site",
        "https://hund.qqdl.site",
        "https://vogel.qqdl.site",
        "https://dabmusic.xyz",
    )

    @Volatile
    private var lastHealthyEndpoint: String? = null

    private val mirrorLatencies = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val mirrorFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val fastestMirrorPerProvider = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val isrcCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun cachedIsrcFor(title: String, artist: String): String? =
        isrcCache["${normalize(cleanTitle(title))}|${normalize(cleanTitle(artist))}"]
    @Volatile
    private var benchmarkedTopMirrors: List<String> = emptyList()
    @Volatile
    private var lastBenchmarkAtMs: Long = 0L
    private val isBenchmarking = AtomicBoolean(false)

    @Volatile
    private var benchmarkPrefs: SharedPreferences? = null

    /**
     * Loads the persisted mirror ranking and last-benchmark time. Called
     * synchronously from Application.onCreate (one tiny prefs file) so the
     * TTL gate in [shouldBenchmark] is armed before the first
     * network-change callback can fire a benchmark.
     */
    fun init(context: Context) {
        if (benchmarkPrefs != null) return
        val prefs = context.applicationContext
            .getSharedPreferences(BENCHMARK_PREFS, Context.MODE_PRIVATE)
        benchmarkPrefs = prefs
        lastBenchmarkAtMs = prefs.getLong(KEY_LAST_BENCHMARK_AT, 0L)
        val ranked = prefs.getString(KEY_RANKED_MIRRORS, null)
            ?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        if (ranked.isNotEmpty()) {
            benchmarkedTopMirrors = ranked
            lastHealthyEndpoint = ranked.first()
        }
    }

    /**
     * Whether lossless playback is actually in play on the connection in
     * hand: its ceiling is Lossless *and* the Lossless streaming switch
     * is on — the same gate the playback resolver applies. On mobile
     * data capped at High this is false, so no mirror benchmark (or any
     * other background lossless search) spends metered data.
     */
    fun losslessEnabled(): Boolean =
        com.music.bitchord.data.sources.LosslessPolicy.losslessAllowed(
            AppSettings.effectiveAudioQuality,
            AppSettings.enableLosslessStreaming.value,
        )

    /**
     * Pure benchmark decision (Phase 5), unit-tested:
     * - manual: always (the listener asked);
     * - lossless disabled: never, whatever the trigger;
     * - network-change: yes — latencies from the old connection are stale
     *   (AppSettings already de-duplicates unchanged connections);
     * - startup: only when the persisted ranking is older than [TTL].
     */
    internal fun shouldBenchmark(
        reason: String,
        losslessEnabled: Boolean,
        lastBenchmarkAtMs: Long,
        nowMs: Long,
    ): Boolean = when {
        reason == "manual" -> true
        !losslessEnabled -> false
        reason == "network-change" -> true
        else -> lastBenchmarkAtMs <= 0L || nowMs - lastBenchmarkAtMs >= BENCHMARK_TTL_MS
    }

    fun recordMirrorSuccess(endpoint: String, latencyMs: Long) {
        mirrorLatencies[endpoint] = latencyMs
        mirrorFailures[endpoint] = 0
    }

    fun recordMirrorFailure(endpoint: String) {
        val fails = (mirrorFailures[endpoint] ?: 0) + 1
        mirrorFailures[endpoint] = fails
        if (fails >= 2) {
            mirrorLatencies[endpoint] = 99999L
        }
    }

    /** Returns the top [limit] fastest servers chosen by smart connection benchmarking (ignoring list position). */
    fun getTopBenchmarkedServers(limit: Int = 3): List<String> {
        val benchmarked = benchmarkedTopMirrors
        if (benchmarked.isNotEmpty()) return benchmarked.take(limit)
        return getCandidateEndpoints().take(limit)
    }

    /**
     * Benchmarks all enabled lossless mirrors & custom addons in parallel (2s cap) on Dispatchers.IO,
     * ranking the top 2–3 fastest healthy servers for the current Wi-Fi / Mobile Data connection.
     */
    suspend fun benchmarkTopServers(reason: String = "manual"): List<String> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!shouldBenchmark(reason, losslessEnabled(), lastBenchmarkAtMs, now)) {
            return@withContext benchmarkedTopMirrors
        }
        // In-process de-duplication on top of the TTL: startup and the
        // first network callback can land within the same second.
        if (reason != "network-change" && now - lastBenchmarkAtMs < 3_000L && benchmarkedTopMirrors.isNotEmpty()) {
            return@withContext benchmarkedTopMirrors
        }
        if (!isBenchmarking.compareAndSet(false, true)) {
            return@withContext benchmarkedTopMirrors
        }
        try {
            val candidates = getCandidateEndpoints()
            val probeClient = httpClient.newBuilder()
                .connectTimeout(1500, TimeUnit.MILLISECONDS)
                .readTimeout(1500, TimeUnit.MILLISECONDS)
                .callTimeout(1800, TimeUnit.MILLISECONDS)
                .build()

            val results = withTimeoutOrNull(2000L) {
                coroutineScope {
                    // Warm custom UMtify & enabled AddonSource health in parallel
                    SourceRegistry.activeAddonSources().forEach { addon ->
                        launch { runCatching { addon.health() } }
                    }

                    candidates.map { endpoint ->
                        async {
                            val base = endpoint.trimEnd('/')
                            val urls = listOf(
                                "$base/v1/health",
                                "$base/health",
                                "$base/v1/search?q=test",
                                "$base/search/?s=test",
                            )
                            val start = System.currentTimeMillis()
                            var latency: Long? = null
                            for (u in urls) {
                                val ok = runCatching {
                                    // Builder inside: a malformed endpoint URL
                                    // throws here, and must read as a failed
                                    // probe, not take the benchmark down.
                                    val req = Request.Builder()
                                        .url(u)
                                        .header("User-Agent", "UMtify/1.0 (Android; SmartBenchmark)")
                                        .header("Accept", "application/json")
                                        .build()
                                    probeClient.newCall(req).execute().use { resp ->
                                        if (!resp.isSuccessful) false
                                        else {
                                            val text = resp.body?.string()?.trim().orEmpty()
                                            text.startsWith("{") || text.startsWith("[") || text == "ok"
                                        }
                                    }
                                }.getOrDefault(false)
                                if (ok) {
                                    latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                    break
                                }
                            }
                            if (latency != null) {
                                recordMirrorSuccess(endpoint, latency)
                                endpoint to latency
                            } else {
                                recordMirrorFailure(endpoint)
                                null
                            }
                        }
                    }.awaitAll().filterNotNull()
                }
            }.orEmpty()

            val rankedTop = results.sortedBy { it.second }.take(3).map { it.first }
            // The attempt time is persisted even when every mirror failed:
            // otherwise a dead network re-probes on every cold start, which
            // is the radio wakeup the TTL exists to prevent. The previous
            // ranking stands until a probe actually replaces it.
            lastBenchmarkAtMs = System.currentTimeMillis()
            if (rankedTop.isNotEmpty()) {
                benchmarkedTopMirrors = rankedTop
                lastHealthyEndpoint = rankedTop.first()
                Log.i(TAG, "Smart benchmark ($reason) selected top servers: $rankedTop")
            }
            benchmarkPrefs?.edit()
                ?.putLong(KEY_LAST_BENCHMARK_AT, lastBenchmarkAtMs)
                ?.putString(KEY_RANKED_MIRRORS, benchmarkedTopMirrors.joinToString(","))
                ?.apply()
            benchmarkedTopMirrors
        } finally {
            isBenchmarking.set(false)
        }
    }

    private data class CacheEntry(val result: LosslessStreamResult, val timestamp: Long)
    private val memoryCache = object : LruCache<String, CacheEntry>(150) {}
    private const val CACHE_TTL_MS = 15 * 60 * 1000L // 15 minutes

    private val httpClient: OkHttpClient by lazy {
        Http.client.newBuilder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun forceHttps(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true)) {
            "https://" + trimmed.substring(7)
        } else {
            trimmed
        }
    }

    private fun getCandidateEndpoints(): List<String> {
        val custom = forceHttps(AppSettings.customLosslessEndpoint.value.trim().trimEnd('/'))
        val endpoints = mutableListOf<String>()
        if (custom.isNotBlank()) {
            endpoints.add(custom)
        }
        val healthy = lastHealthyEndpoint?.let(::forceHttps)
        if (healthy != null && healthy !in endpoints) {
            endpoints.add(healthy)
        }
        BUILTIN_ENDPOINTS.forEach { raw ->
            val ep = forceHttps(raw)
            if (ep !in endpoints) endpoints.add(ep)
        }
        // Drop anything OkHttp cannot parse (e.g. a malformed custom
        // endpoint) before it reaches a Request.Builder; valid
        // endpoints pass through unchanged.
        return endpoints
            .filter { it.toHttpUrlOrNull() != null }
            .sortedBy { mirrorLatencies[it] ?: 400L }
    }

    internal fun cleanTrackTitle(raw: String): String =
        raw.replace(
            Regex(
                """\s*[\(\[](?:[^)\]]*(?:version|ver\.?|official|video|audio|lyric|lyrics|visualizer|remaster|deluxe|explicit|clean|from|edit|mix|ost|soundtrack|live|acoustic|bonus|feat\.?|ft\.?)[^)\]]*)[\)\]]""",
                RegexOption.IGNORE_CASE,
            ),
        ) { match ->
            // A qualified version is identity, not packaging:
            // stripping "(Arabic Version)" erased the recording
            // from the extension query and collided its cache key
            // with the plain title. Neutral qualifiers (album,
            // original, radio...) still strip with the segment.
            val segment = match.value.lowercase(java.util.Locale.ROOT)
            val qualifiedVersion = Regex(
                """\b(?!album\b|original\b|single\b|radio\b|stereo\b|mono\b|studio\b|full\b|standard\b|deluxe\b|explicit\b|official\b)[a-z]+\s+version\b""",
            ).containsMatchIn(segment)
            if (qualifiedVersion) match.value else ""
        }
            .replace(Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+[-–—]\s+(?:official|lyric|audio|video|remastered|from).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .ifBlank { raw.trim() }

    internal fun primaryArtistName(raw: String): String =
        raw.split(Regex("""\s*(?:,|&|/|;|\bfeat\.?\b|\bft\.?\b|\bx\b)\s*""", RegexOption.IGNORE_CASE))
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?: raw.trim()

    private fun cleanTitle(raw: String): String =
        cleanTrackTitle(raw)
            .replace(Regex("""[-_]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    internal fun normalize(s: String): String {
        // Letters/marks/digits of every script: [^a-z0-9] erased
        // Bangla titles to "" (and vowel signs are marks), so
        // every Bangla candidate compared equal-empty.
        return s.lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N}\p{M}\u200C\u200D]"""), "")
    }

    private data class TrackCandidate(
        val id: String,
        val title: String,
        val artist: String,
        val durationSec: Int,
        val quality: String,
        val score: Int,
        val isrc: String? = null,
    )

    fun clearMemoryCache() {
        synchronized(memoryCache) {
            memoryCache.evictAll()
        }
    }

    /** Drops any cached FLAC result for [title] / [artist] so an expired URL is re-fetched cleanly. */
    fun evictTrack(title: String, artist: String) {
        if (title.isBlank()) return
        val prefix = mirrorCacheKey(title, artist, "", "")
            .substringBeforeLast("||")
        synchronized(memoryCache) {
            memoryCache.snapshot().keys.forEach { key ->
                if (key.startsWith(prefix)) memoryCache.remove(key)
            }
        }
    }

    /** Cleaned-identity mirror cache key (see resolveLosslessTrack). */
    internal fun mirrorCacheKey(
        title: String,
        artist: String,
        qualityTier: String,
        scopeTag: String,
    ): String =
        "${normalize(cleanTitle(title))}|" +
            "${normalize(primaryArtistName(cleanTitle(artist)))}|" +
            "$qualityTier|$scopeTag"

    /**
     * A stated candidate duration more than 20s from the target
     * is a different recording, not a scoring nudge: it vetoes
     * the candidate (and a cached result) outright. Unstated on
     * either side cannot veto.
     */
    internal fun durationVetoed(
        candidateSec: Int?,
        targetSec: Int?,
    ): Boolean =
        candidateSec != null && candidateSec > 0 &&
            targetSec != null && targetSec > 0 &&
            abs(candidateSec - targetSec) > 20

    suspend fun resolveLosslessTrack(
        title: String,
        artist: String,
        durationSec: Int? = null,
        preferredQuality: String? = null,
        timeoutMs: Long = 2500L,
        endpointsOverride: List<String>? = null,
        sourceLabel: String? = null,
        forDownload: Boolean = false,
        isrc: String? = null,
    ): LosslessStreamResult? = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext null
        val addonAllowed = if (forDownload) {
            com.music.bitchord.data.sources.SourceRegistry.isAnyAddonEnabledForDownload()
        } else {
            com.music.bitchord.data.sources.SourceRegistry.isAnyAddonEnabledForStreaming()
        }
        if (endpointsOverride == null && !addonAllowed) {
            clearMemoryCache()
            return@withContext null
        }
        val qualityTier = preferredQuality ?: if (
            AppSettings.losslessQualityTier.value.equals("HI_RES_LOSSLESS", ignoreCase = true)
        ) {
            "HI_RES_LOSSLESS"
        } else {
            "LOSSLESS"
        }
        val effectiveIsrc = isrc?.takeIf { it.isNotBlank() } ?: cachedIsrcFor(title, artist)
        // One key per recording+tier, built from the cleaned
        // identity every caller shares. The old key carried the
        // raw title/artist plus a per-caller scope tag (source
        // label / first endpoint), so the picker, playback and
        // prefetch each minted their own entry and the mirror
        // cache was effectively never reused. Endpoint-scoped
        // asks (tests/extension mirrors) keep their own key.
        val scopeTag = endpointsOverride?.firstOrNull()?.let { "ep:$it" }
            ?: "auto"
        val cacheKey = mirrorCacheKey(title, artist, qualityTier, scopeTag)
        synchronized(memoryCache) {
            val cached = memoryCache.get(cacheKey)
            if (cached != null &&
                System.currentTimeMillis() - cached.timestamp < CACHE_TTL_MS &&
                !durationVetoed(cached.result.durationSec, durationSec)
            ) {
                return@withContext cached.result
            }
            if (cached != null) memoryCache.remove(cacheKey)
        }

        val cleanedTitle = cleanTitle(title)
        val cleanedArtist = primaryArtistName(cleanTitle(artist))
        val query = "$cleanedTitle $cleanedArtist".trim()
        val matcherQueries = com.music.bitchord.data.sources.TrackMatcher.queries(
            com.music.bitchord.data.sources.TrackMatcher.Target(
                title = title,
                artist = artist,
                durationSec = durationSec,
                isrc = effectiveIsrc,
            ),
        )
        val encodedQueries = matcherQueries
            .ifEmpty { listOf(query) }
            .map { q -> runCatching { URLEncoder.encode(q, "UTF-8") }.getOrDefault(q) }
            .distinct()

        val normTitle = normalize(cleanedTitle)
        val normArtist = normalize(cleanedArtist)

        val endpoints = endpointsOverride?.takeIf { it.isNotEmpty() } ?: getCandidateEndpoints()
        val topBenchmarked = if (endpointsOverride != null) endpoints.take(3) else getTopBenchmarkedServers(3)

        // 1. Fast Parallel Racing over the Top 3 fastest servers
        val probeEndpoints = if (endpointsOverride != null) {
            endpoints.distinct().take(3)
        } else {
            (listOfNotNull(lastHealthyEndpoint) + topBenchmarked + endpoints)
                .distinct()
                .take(3)
        }
        val resultDeferred = CompletableDeferred<LosslessStreamResult?>()
        val atomicFinished = AtomicBoolean(false)

        try {
            coroutineScope {
                probeEndpoints.forEach { ep ->
                    launch {
                        try {
                            val res = probeSingleMirror(
                                endpoint = ep,
                                encodedQueries = encodedQueries,
                                normTitle = normTitle,
                                normArtist = normArtist,
                                durationSec = durationSec,
                                qualityTier = qualityTier,
                                sourceLabel = sourceLabel,
                                rawTitle = cleanedTitle,
                                rawArtist = cleanedArtist,
                                targetIsrc = effectiveIsrc,
                            )
                            if (res != null && atomicFinished.compareAndSet(false, true)) {
                                if (endpointsOverride == null) lastHealthyEndpoint = ep
                                if (!sourceLabel.isNullOrBlank()) {
                                    fastestMirrorPerProvider[sourceLabel.lowercase(Locale.ROOT)] = forceHttps(ep).trimEnd('/')
                                }
                                resultDeferred.complete(res)
                                coroutineContext.cancelChildren() // Cancel all slower in-flight mirror requests immediately
                            }
                        } catch (e: Exception) {
                            // mirror probe failed
                        }
                    }
                }

                withTimeoutOrNull(timeoutMs) {
                    resultDeferred.await()
                }?.let { winningResult ->
                    coroutineContext.cancelChildren()
                    synchronized(memoryCache) {
                        memoryCache.put(cacheKey, CacheEntry(winningResult, System.currentTimeMillis()))
                    }
                    Log.d(TAG, "Race won by ${sourceLabel ?: lastHealthyEndpoint}: ${winningResult.streamUrl}")
                    return@coroutineScope winningResult
                }
                // Stage timeout elapsed without a winner; cancel remaining mirror coroutines so coroutineScope exits immediately.
                coroutineContext.cancelChildren()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Parallel mirror race timed out or failed: ${e.message}")
        }

        if (resultDeferred.isCompleted) {
            val res = resultDeferred.getCompleted()
            if (res != null) {
                synchronized(memoryCache) {
                    memoryCache.put(cacheKey, CacheEntry(res, System.currentTimeMillis()))
                }
                return@withContext res
            }
        }

        null
    }

    fun getPreferredEndpointsForExtension(extensionId: String, extraEndpoints: List<String> = emptyList()): List<String> {
        val key = extensionId.lowercase(Locale.ROOT)
        val cached = fastestMirrorPerProvider[key]
        return (listOfNotNull(cached) + extraEndpoints + endpointsForExtension(extensionId))
            .map { forceHttps(it).trimEnd('/') }
            .filter { it.startsWith("https://") }
            .distinct()
            .sortedBy { if (it == cached) -1L else (mirrorLatencies[it] ?: 400L) }
    }

    suspend fun resolveMultiTierForExtension(
        title: String,
        artist: String,
        durationSec: Int? = null,
        endpointsOverride: List<String>,
        sourceLabel: String,
        timeoutMs: Long = 4500L,
    ): List<LosslessStreamResult> = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext emptyList()
        val cleanedTitle = cleanTitle(title)
        val cleanedArtist = primaryArtistName(cleanTitle(artist))
        val query = "$cleanedTitle $cleanedArtist".trim()
        val encodedQuery = runCatching { URLEncoder.encode(query, "UTF-8") }.getOrDefault(query)
        val normTitle = normalize(cleanedTitle)
        val normArtist = normalize(cleanedArtist)
        val epList = endpointsOverride.distinct().take(4)
        if (epList.isEmpty()) return@withContext emptyList()

        val found = mutableListOf<LosslessStreamResult>()
        val seenUrls = HashSet<String>()

        withTimeoutOrNull(timeoutMs) {
            coroutineScope {
                epList.take(2).map { ep ->
                    async {
                        val candidates = searchAllCandidates(ep, encodedQuery, normTitle, normArtist, durationSec, cleanedTitle, cleanedArtist)
                        if (candidates.isEmpty()) return@async emptyList<LosslessStreamResult>()
                        val best = candidates.take(2)
                        val tierJobs = mutableListOf<kotlinx.coroutines.Deferred<LosslessStreamResult?>>()
                        for (c in best) {
                            tierJobs += async { fetchStream(ep, c.id, "HI_RES_LOSSLESS", sourceLabel) }
                            tierJobs += async { fetchStream(ep, c.id, "LOSSLESS", sourceLabel) }
                            tierJobs += async { fetchStream(ep, c.id, "HIGH", sourceLabel) }
                        }
                        tierJobs.awaitAll().filterNotNull()
                    }
                }.awaitAll().flatten().forEach { res ->
                    val sig = "${res.bitDepth}_${res.sampleRate}_${res.fileExtension}_${res.streamUrl}"
                    if (seenUrls.add(sig)) {
                        found.add(res)
                    }
                }
            }
        }
        found
    }

    fun endpointsForExtension(extensionId: String): List<String> {
        val id = extensionId.lowercase(Locale.ROOT)
        val raw = when {
            "tidal" in id -> listOf(
                "https://tracks.monochrome.st",
                "https://tidal.kinoko.eu.org",
                "https://api.monochrome.tf",
                "https://hifi.monochrome.tf",
                "https://trident.monochrome.tf",
                "https://wolf.qqdl.site",
                "https://maus.qqdl.site",
            )
            "qobuz" in id -> listOf(
                "https://tracks.monochrome.st",
                "https://dab.yeet.su",
                "https://dabmusic.xyz",
                "https://squid.wtf",
                "https://api.zarz.moe",
            )
            "deezer" in id -> listOf(
                "https://tracks.monochrome.st",
                "https://api.zarz.moe",
                "https://squid.wtf",
                "https://dab.yeet.su",
            )
            "amazon" in id || "beatport" in id -> listOf(
                "https://tracks.monochrome.st",
                "https://dab.yeet.su",
                "https://squid.wtf",
                "https://api.zarz.moe",
            )
            else -> BUILTIN_ENDPOINTS.take(5)
        }
        return raw.map(::forceHttps)
    }

    suspend fun probeEndpointHealth(endpoints: List<String>, providerKey: String? = null): Result<Long> = withContext(Dispatchers.IO) {
        val cachedFastest = providerKey?.let { fastestMirrorPerProvider[it.lowercase(Locale.ROOT)] }
        val safeEndpoints = (listOfNotNull(cachedFastest) + endpoints + BUILTIN_ENDPOINTS.take(4))
            .map { forceHttps(it).trimEnd('/') }
            .filter { it.startsWith("https://") }
            .distinct()
        if (safeEndpoints.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Unavailable"))
        }
        val probeClient = httpClient.newBuilder()
            .connectTimeout(1800, TimeUnit.MILLISECONDS)
            .readTimeout(2000, TimeUnit.MILLISECONDS)
            .callTimeout(2400, TimeUnit.MILLISECONDS)
            .build()

        val winner = CompletableDeferred<Result<Long>>()
        val won = AtomicBoolean(false)

        try {
            withTimeoutOrNull(2500L) {
                coroutineScope {
                    safeEndpoints.take(6).forEach { base ->
                        launch {
                            val searchUrls = listOf(
                                "$base/search?q=Blinding+Lights",
                                "$base/api/search?q=Blinding+Lights",
                                "$base/v1/search?q=Blinding+Lights",
                                "$base/search/?s=Blinding+Lights",
                            )
                            val start = System.currentTimeMillis()
                            for (u in searchUrls) {
                                val req = Request.Builder()
                                    .url(forceHttps(u))
                                    .header("User-Agent", BROWSER_USER_AGENT)
                                    .header("Accept", "application/json")
                                    .build()
                                val candidate = runCatching {
                                    probeClient.newCall(req).execute().use { resp ->
                                        if (!resp.isSuccessful) return@use null
                                        val text = resp.body?.string()?.trim().orEmpty()
                                        if (!text.startsWith("{") && !text.startsWith("[")) return@use null
                                        parseSearchResults(text, "blindinglights", "theweeknd", null, "Blinding Lights", "The Weeknd").firstOrNull()
                                    }
                                }.getOrNull()
                                if (candidate != null) {
                                    val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                    recordMirrorSuccess(base, latency)
                                    if (providerKey != null) {
                                        fastestMirrorPerProvider[providerKey.lowercase(Locale.ROOT)] = base
                                    }
                                    if (won.compareAndSet(false, true)) {
                                        winner.complete(Result.success(latency))
                                        coroutineContext.cancelChildren()
                                    }
                                    return@launch
                                }
                            }
                            recordMirrorFailure(base)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Handled cleanly via winner check
        }

        if (winner.isCompleted) {
            return@withContext winner.getCompleted()
        }
        Result.failure(IllegalStateException("Unavailable"))
    }

    suspend fun searchTracksForExtension(
        query: String,
        endpointsOverride: List<String>,
        limit: Int = 10,
    ): List<ExtensionTrackSummary> = searchTracksForExtensionChecked(query, endpointsOverride, limit).first

    suspend fun searchTracksForExtensionChecked(
        query: String,
        endpointsOverride: List<String>,
        limit: Int = 10,
    ): Pair<List<ExtensionTrackSummary>, String?> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList<ExtensionTrackSummary>() to null
        if (endpointsOverride.isEmpty()) return@withContext emptyList<ExtensionTrackSummary>() to "No streaming endpoint"
        val encodedQuery = runCatching { URLEncoder.encode(query.trim(), "UTF-8") }.getOrDefault(query.trim())
        val normTitle = normalize(cleanTitle(query))
        var anyHttp200 = false
        var lastError: String? = null
        for (ep in endpointsOverride.take(4)) {
            val base = forceHttps(ep.trimEnd('/'))
            val searchUrls = listOf(
                "$base/v1/search?q=$encodedQuery",
                "$base/search/?s=$encodedQuery",
                "$base/search?q=$encodedQuery",
                "$base/api/search?q=$encodedQuery",
            )
            for (url in searchUrls) {
                try {
                    // Builder inside the try: an unparseable endpoint URL
                    // throws here and must read as "Unavailable", not crash.
                    val request = Request.Builder()
                        .url(forceHttps(url))
                        .header("User-Agent", BROWSER_USER_AGENT)
                        .header("Accept", "application/json")
                        .build()
                    httpClient.newCall(request).execute().use { resp ->
                        if (resp.isSuccessful) {
                            anyHttp200 = true
                            val body = resp.body?.string()
                            if (!body.isNullOrBlank()) {
                                val parsed = parseSearchResults(body, normTitle, "", null, cleanTitle(query), "")
                                    .sortedByDescending { it.score }
                                    .take(limit)
                                if (parsed.isNotEmpty()) {
                                    return@withContext parsed.map { c ->
                                        ExtensionTrackSummary(
                                            encodedId = "$base|${c.id}",
                                            title = c.title,
                                            artist = c.artist,
                                            durationSec = c.durationSec,
                                            quality = c.quality,
                                        )
                                    } to null
                                }
                            }
                        } else {
                            lastError = "Unavailable"
                        }
                    }
                } catch (e: Exception) {
                    lastError = when (e) {
                        is java.net.SocketTimeoutException -> "Timeout"
                        else -> "Unavailable"
                    }
                }
            }
        }
        val errorToReport = if (anyHttp200) null else (lastError ?: "Unavailable")
        emptyList<ExtensionTrackSummary>() to errorToReport
    }

    suspend fun fetchStreamForExtension(
        encodedTrackId: String,
        fallbackEndpoints: List<String>,
        qualityTier: String,
        sourceLabel: String,
    ): LosslessStreamResult? = withContext(Dispatchers.IO) {
        val parts = encodedTrackId.split('|', limit = 2)
        val endpoint = if (parts.size == 2) parts[0] else fallbackEndpoints.firstOrNull() ?: return@withContext null
        val trackId = if (parts.size == 2) parts[1] else encodedTrackId
        fetchStream(endpoint, trackId, qualityTier, sourceLabel)
    }

    private fun probeSingleMirror(
        endpoint: String,
        encodedQueries: List<String>,
        normTitle: String,
        normArtist: String,
        durationSec: Int?,
        qualityTier: String,
        sourceLabel: String? = null,
        rawTitle: String = normTitle,
        rawArtist: String = normArtist,
        targetIsrc: String? = null,
    ): LosslessStreamResult? {
        val start = System.currentTimeMillis()
        // Strict FLAC order: Hi-Res 24-bit first -> 16-bit Lossless -> FLAC alias, never AAC/lossy.
        val tiers = when (qualityTier.uppercase(Locale.ROOT)) {
            "LOSSLESS", "FLAC" -> listOf("LOSSLESS", "FLAC")
            else -> listOf("HI_RES_LOSSLESS", "LOSSLESS", "FLAC")
        }
        for (encodedQuery in encodedQueries) {
            val candidates = searchAllCandidates(
                endpoint,
                encodedQuery,
                normTitle,
                normArtist,
                durationSec,
                rawTitle,
                rawArtist,
                targetIsrc,
            ).take(2)
            for (candidate in candidates) {
                for (tier in tiers) {
                    val streamResult = fetchStream(endpoint, candidate.id, tier, sourceLabel) ?: continue
                    // Plain Lossless is 16-bit only: a stated-24-bit /
                    // >48kHz answer to a plain request is refused and
                    // the next tier/candidate gets its turn.
                    if (qualityTier.uppercase(Locale.ROOT) in setOf("LOSSLESS", "FLAC") &&
                        ((streamResult.bitDepth ?: 0) > 16 ||
                            (streamResult.sampleRate ?: 0) > 48000)
                    ) {
                        continue
                    }
                    if (isStreamUrlPlayable(streamResult.streamUrl)) {
                        recordMirrorSuccess(endpoint, System.currentTimeMillis() - start)
                        return if (streamResult.durationSec <= 0 && candidate.durationSec > 0) {
                            streamResult.copy(durationSec = candidate.durationSec)
                        } else {
                            streamResult
                        }
                    }
                }
            }
        }
        recordMirrorFailure(endpoint)
        return null
    }

    private fun searchAllCandidates(
        endpoint: String,
        encodedQuery: String,
        normTitle: String,
        normArtist: String,
        targetDurationSec: Int?,
        rawTitle: String = normTitle,
        rawArtist: String = normArtist,
        targetIsrc: String? = null,
    ): List<TrackCandidate> {
        val base = forceHttps(endpoint.trimEnd('/'))
        val searchUrls = listOf(
            "$base/search?q=$encodedQuery",
            "$base/api/search?q=$encodedQuery",
            "$base/v1/search?q=$encodedQuery",
            "$base/search/?s=$encodedQuery",
            "$base/search?s=$encodedQuery",
            "$base/search/?q=$encodedQuery",
        )

        for (url in searchUrls) {
            val request = Request.Builder()
                .url(forceHttps(url))
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "application/json")
                .build()

            val response = runCatching { httpClient.newCall(request).execute() }.getOrNull() ?: continue
            val body = response.use { if (it.isSuccessful) it.body?.string() else null } ?: continue
            val trimmed = body.trim()
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) continue
            val candidates = parseSearchResults(trimmed, normTitle, normArtist, targetDurationSec, rawTitle, rawArtist, targetIsrc)
            if (candidates.isNotEmpty()) {
                return candidates.sortedByDescending { it.score }
            }
        }

        // Fast Deezer public search fallback only for Zarz/Squid/Yeet endpoints
        if (endpoint.contains("zarz") || endpoint.contains("squid") || endpoint.contains("yeet")) {
            val deezerUrl = "https://api.deezer.com/search?q=$encodedQuery"
            val deezerRequest = Request.Builder()
                .url(deezerUrl)
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "application/json")
                .build()
            val deezerResponse = runCatching { httpClient.newCall(deezerRequest).execute() }.getOrNull()
            val deezerBody = deezerResponse?.use { if (it.isSuccessful) it.body?.string() else null }
            if (deezerBody != null) {
                val deezerCandidates = parseSearchResults(deezerBody, normTitle, normArtist, targetDurationSec, rawTitle, rawArtist, targetIsrc)
                if (deezerCandidates.isNotEmpty()) {
                    return deezerCandidates.sortedByDescending { it.score }
                }
            }
        }

        return emptyList()
    }

    private fun parseSearchResults(
        body: String,
        normTitle: String,
        normArtist: String,
        targetDurationSec: Int?,
        rawTitle: String = normTitle,
        rawArtist: String = normArtist,
        targetIsrc: String? = null,
    ): List<TrackCandidate> {
        val list = mutableListOf<TrackCandidate>()
        runCatching {
            val trimmed = body.trim()
            val itemsArray: JSONArray = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> {
                    val root = JSONObject(trimmed)
                    when {
                        root.has("results") -> {
                            val results = root.optJSONArray("results")
                            val combined = JSONArray()
                            if (results != null) {
                                for (j in 0 until results.length()) {
                                    val rObj = results.optJSONObject(j) ?: continue
                                    val items = rObj.optJSONArray("items") ?: continue
                                    for (k in 0 until items.length()) {
                                        items.optJSONObject(k)?.let { combined.put(it) }
                                    }
                                }
                            }
                            combined
                        }
                        root.has("data") -> {
                            val data = root.get("data")
                            if (data is JSONArray) data
                            else if (data is JSONObject && data.has("items")) data.getJSONArray("items")
                            else if (data is JSONObject && data.has("tracks")) data.getJSONArray("tracks")
                            else JSONArray()
                        }
                        root.has("items") -> root.getJSONArray("items")
                        root.has("tracks") -> {
                            val tracks = root.get("tracks")
                            if (tracks is JSONArray) tracks
                            else if (tracks is JSONObject && tracks.has("items")) tracks.getJSONArray("items")
                            else JSONArray()
                        }
                        else -> JSONArray()
                    }
                }
                else -> JSONArray()
            }

            for (i in 0 until itemsArray.length()) {
                val item = itemsArray.optJSONObject(i) ?: continue
                val id = item.optString("id").ifBlank { item.optString("trackId") }.ifBlank { item.optString("track_id") }
                if (id.isBlank()) continue
                val title = item.optString("title").ifBlank { item.optString("name") }
                val artistObj = item.opt("artist")
                val artist = when {
                    artistObj is JSONObject -> artistObj.optString("name")
                    artistObj is String -> artistObj
                    item.optJSONArray("artistNames")?.length() ?: 0 > 0 ->
                        item.optJSONArray("artistNames")?.optString(0).orEmpty()
                    else -> item.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty()
                }
                val rawDur = item.optInt("duration", 0)
                val duration = when {
                    rawDur > 10_000 -> rawDur / 1000
                    rawDur > 0 -> rawDur
                    else -> (item.optInt("duration_ms", 0) / 1000).takeIf { it > 0 } ?: 0
                }
                if (duration > 0 && com.music.bitchord.data.model.SongContentFilter.isBlockedShortOrTeaser(title, null, duration * 1000L)) {
                    continue
                }
                val isrc = item.optString("isrc").takeIf { it.isNotBlank() }
                if (isrc != null && title.isNotBlank()) {
                    isrcCache["${normalize(cleanTitle(title))}|${normalize(cleanTitle(artist))}"] = isrc
                }
                val quality = item.optString("audioQuality").ifBlank {
                    item.optString("quality", "LOSSLESS")
                }

                val cNormTitle = normalize(cleanTitle(title))
                val cNormArtist = normalize(artist)

                val wantedParts = com.music.bitchord.data.sources.TrackMatcher.parseTitle(
                    rawTitle.ifBlank { normTitle },
                    rawArtist.ifBlank { normArtist },
                )
                val gotParts = com.music.bitchord.data.sources.TrackMatcher.parseTitle(title, artist)
                val wantedSet = wantedParts.words.toSet()
                val gotSet = gotParts.words.toSet()
                val wordOverlapRatio = if (wantedSet.isNotEmpty() && gotSet.isNotEmpty()) {
                    (2.0 * wantedSet.intersect(gotSet).size) / (wantedSet.size + gotSet.size)
                } else 0.0
                val exactNorm = cNormTitle == normTitle && normTitle.isNotBlank()
                val guardedContainment = if (normTitle.length >= 4 && cNormTitle.length >= 4) {
                    val minLen = minOf(cNormTitle.length, normTitle.length)
                    val maxLen = maxOf(cNormTitle.length, normTitle.length)
                    (cNormTitle.contains(normTitle) || normTitle.contains(cNormTitle)) &&
                        (minLen.toDouble() / maxLen.toDouble()) >= 0.80
                } else false
                val allPrimaryWordsMatch = wantedSet.isNotEmpty() && gotSet.containsAll(wantedSet) &&
                    gotSet.size <= wantedSet.size + 1
                val strongTitleMatch = exactNorm || allPrimaryWordsMatch || wordOverlapRatio >= 0.80 || guardedContainment

                val artistAgreed = if (normArtist.isNotBlank() && cNormArtist.isNotBlank()) {
                    cNormArtist == normArtist ||
                        cNormArtist.contains(normArtist) ||
                        normArtist.contains(cNormArtist) ||
                        com.music.bitchord.data.sources.TrackMatcher.sharesArtist(
                            rawArtist.ifBlank { normArtist },
                            artist,
                        )
                } else {
                    normArtist.isBlank()
                }

                val isrcMatched = !targetIsrc.isNullOrBlank() &&
                    !isrc.isNullOrBlank() &&
                    targetIsrc.replace("-", "").equals(isrc.replace("-", ""), ignoreCase = true)

                // When resolving a specific track (normArtist present), strictly discard any candidate
                // that fails title match OR fails primary artist match (unless exact ISRC matches).
                if (!isrcMatched && normArtist.isNotBlank() && (!strongTitleMatch || !artistAgreed)) {
                    continue
                }
                if (!isrcMatched && normArtist.isBlank() && normTitle.isNotBlank() && !strongTitleMatch &&
                    !cNormTitle.contains(normTitle) && !(cNormTitle.length >= 4 && normTitle.contains(cNormTitle))
                ) {
                    continue
                }

                var score = 0
                if (isrcMatched) {
                    score += 80
                }
                if (exactNorm) {
                    score += 60
                } else if (allPrimaryWordsMatch || wordOverlapRatio >= 0.80) {
                    score += 45
                } else if (guardedContainment) {
                    score += 30
                }

                if (normArtist.isNotBlank() && artistAgreed) {
                    if (cNormArtist == normArtist) {
                        score += 30
                    } else {
                        score += 20
                    }
                }

                // Duration veto: 20s+ from the target is another
                // recording however well title/artist read (an
                // exact ISRC match is the one exception — edition
                // timing differs). This used to be score -= 30,
                // which a strong title match simply outscored.
                if (!isrcMatched && durationVetoed(duration, targetDurationSec)) {
                    continue
                }
                val toleranceSec = AppSettings.upgradeLengthSlackSeconds.value.coerceAtLeast(3)
                if (targetDurationSec != null && targetDurationSec > 0 && duration > 0) {
                    val diff = abs(duration - targetDurationSec)
                    when {
                        diff <= 3 -> score += 40
                        diff <= toleranceSec -> score += 25
                        diff <= toleranceSec + 4 -> score += 10
                    }
                }

                if (quality.contains("HI_RES", ignoreCase = true) || item.optInt("maximum_bit_depth", 0) >= 24) {
                    score += 15
                } else if (quality.contains("LOSSLESS", ignoreCase = true) || item.optInt("maximum_bit_depth", 0) >= 16) {
                    score += 10
                }

                list.add(TrackCandidate(id, title, artist, duration, quality, score, isrc))
            }
        }
        return list
    }

    private fun fetchStream(
        endpoint: String,
        trackId: String,
        qualityTier: String,
        sourceLabel: String? = null,
    ): LosslessStreamResult? {
        val base = forceHttps(endpoint.trimEnd('/'))

        // Direct binary FLAC endpoint support (e.g. https://tracks.monochrome.st/track/<id>)
        if (qualityTier != "LOW") {
            val directTrackUrl = forceHttps("$base/track/$trackId?quality=$qualityTier")
            val directPlainUrl = forceHttps("$base/track/$trackId")
            for (directUrl in listOf(directTrackUrl, directPlainUrl).distinct()) {
                val req = Request.Builder()
                    .url(directUrl)
                    .header("User-Agent", BROWSER_USER_AGENT)
                    .header("Range", "bytes=0-63")
                    .build()
                val directResult = runCatching {
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful && resp.code != 206) return@use null
                        val ct = resp.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                        val bytes = resp.body?.bytes() ?: return@use null
                        if (ct.contains("application/json")) {
                            val jsonText = String(bytes, Charsets.UTF_8)
                            val parsed = parseTrackResponse(jsonText, qualityTier, sourceLabel)
                            if (parsed != null && isStreamUrlPlayable(parsed.streamUrl)) return@use parsed
                            return@use null
                        }
                        if (bytes.size >= 22 && bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() && bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte()) {
                            val v = ((bytes[18].toInt() and 0xFF) shl 24) or
                                ((bytes[19].toInt() and 0xFF) shl 16) or
                                ((bytes[20].toInt() and 0xFF) shl 8) or
                                (bytes[21].toInt() and 0xFF)
                            val sampleRate = (v ushr 12) and 0xFFFFF
                            val bitDepth = ((v ushr 4) and 0x1F) + 1
                            val label = sourceLabel?.takeIf { it.isNotBlank() }
                                ?: if ((bitDepth ?: 0) > 16 || (sampleRate ?: 0) > 48000) "Hi-Res FLAC" else "FLAC Lossless"
                            return@use LosslessStreamResult(
                                streamUrl = directUrl,
                                mimeType = "audio/flac",
                                bitDepth = bitDepth.takeIf { it in 8..32 },
                                sampleRate = sampleRate.takeIf { it in 8000..384000 },
                                fileExtension = "flac",
                                sourceName = label,
                                // The Range probe's 206 already states
                                // the exact total; keep it instead of
                                // making playback rediscover it.
                                sizeBytes = NerdStats.parseContentRangeTotal(
                                    resp.header("Content-Range"),
                                ),
                            )
                        }
                        null
                    }
                }.getOrNull()
                if (directResult != null) return directResult
            }
        }

        val trackUrls = listOf(
            "$base/api/stream?trackId=$trackId&quality=$qualityTier",
            "$base/api/stream?trackId=$trackId",
            "$base/track/?id=$trackId&quality=$qualityTier",
            "$base/track?id=$trackId&quality=$qualityTier",
            "$base/v1/track?id=$trackId&quality=$qualityTier",
            "$base/download-url/$trackId?quality=$qualityTier",
            "$base/api/download-url/$trackId?quality=$qualityTier",
            "$base/dl/dzr?id=$trackId",
            "$base/dl/tid?id=$trackId",
        )

        for (url in trackUrls) {
            val request = Request.Builder()
                .url(forceHttps(url))
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", "application/json")
                .build()

            val response = runCatching { httpClient.newCall(request).execute() }.getOrNull() ?: continue
            val body = response.use { if (it.isSuccessful) it.body?.string() else null } ?: continue

            val result = parseTrackResponse(body, qualityTier, sourceLabel)
            if (result != null && isStreamUrlPlayable(result.streamUrl)) return result
        }
        return null
    }

    private fun parseTrackResponse(
        body: String,
        qualityTier: String,
        sourceLabel: String? = null,
    ): LosslessStreamResult? {
        return runCatching {
            val root = JSONObject(body)
            val dataObj = root.optJSONObject("data") ?: root

            // Check common direct stream & download URL keys (Tidal, Qobuz, DAB, Deezer)
            var streamUrl = dataObj.optString("url").takeIf { it.isNotBlank() }
                ?: dataObj.optString("OriginalTrackUrl").takeIf { it.isNotBlank() }
                ?: dataObj.optString("flacUrl").takeIf { it.isNotBlank() }
                ?: dataObj.optString("streamUrl").takeIf { it.isNotBlank() }
                ?: dataObj.optString("stream_url").takeIf { it.isNotBlank() }
                ?: dataObj.optString("downloadUrl").takeIf { it.isNotBlank() }
                ?: dataObj.optString("download_url").takeIf { it.isNotBlank() }
                ?: dataObj.optString("directURL").takeIf { it.isNotBlank() }
                ?: dataObj.optString("playbackUrl").takeIf { it.isNotBlank() }
                ?: root.optString("url").takeIf { it.isNotBlank() }
                ?: root.optString("OriginalTrackUrl").takeIf { it.isNotBlank() }
                ?: root.optString("flacUrl").takeIf { it.isNotBlank() }
                ?: root.optString("streamUrl").takeIf { it.isNotBlank() }
                ?: root.optString("stream_url").takeIf { it.isNotBlank() }
                ?: root.optString("downloadUrl").takeIf { it.isNotBlank() }
                ?: root.optString("download_url").takeIf { it.isNotBlank() }
                ?: root.optString("directURL").takeIf { it.isNotBlank() }
                ?: root.optString("playbackUrl").takeIf { it.isNotBlank() }

            val manifestStr = dataObj.optString("manifest").takeIf { it.isNotBlank() }
                ?: root.optString("manifest").takeIf { it.isNotBlank() }
                ?: dataObj.optJSONObject("track")?.optString("manifest")?.takeIf { it.isNotBlank() }

            // Unstated depth/rate stay unknown: the requested tier is
            // not evidence of the file's tier, maximum_* describes the
            // catalogue ceiling rather than this file, and fabricating
            // 16/44.1 badged actual 24-bit files as plain Lossless
            // (and let them direct-start under the plain tier).
            var bitDepth: Int? = null
            var sampleRate: Int? = null

            if (dataObj.has("bitDepth")) {
                bitDepth = dataObj.optInt("bitDepth", 0).takeIf { it in 8..32 }
            } else if (dataObj.has("bit_depth")) {
                bitDepth = dataObj.optInt("bit_depth", 0).takeIf { it in 8..32 }
            }

            if (dataObj.has("sampleRate")) {
                sampleRate = dataObj.optInt("sampleRate", 0)
                    .takeIf { it in 8_000..768_000 }
            } else if (dataObj.has("sample_rate")) {
                val sr = dataObj.optDouble("sample_rate", 0.0)
                sampleRate = (if (sr in 8.0..768.0) (sr * 1000).toInt() else sr.toInt())
                    .takeIf { it in 8_000..768_000 }
            }

            // Tidal Base64 manifest decoding
            if (streamUrl == null && manifestStr != null) {
                val decoded = runCatching {
                    String(Base64.decode(manifestStr, Base64.DEFAULT), Charsets.UTF_8)
                }.getOrNull()

                if (decoded != null) {
                    if (decoded.startsWith("{")) {
                        val manifestJson = JSONObject(decoded)
                        val urls = manifestJson.optJSONArray("urls")
                        if (urls != null && urls.length() > 0) {
                            streamUrl = urls.optString(0).takeIf { it.isNotBlank() }
                        } else {
                            streamUrl = manifestJson.optString("url").takeIf { it.isNotBlank() }
                                ?: manifestJson.optString("flacUrl").takeIf { it.isNotBlank() }
                                ?: manifestJson.optString("streamUrl").takeIf { it.isNotBlank() }
                        }
                        if (manifestJson.has("bitDepth")) {
                            bitDepth = manifestJson.optInt("bitDepth", 0)
                                .takeIf { it in 8..32 } ?: bitDepth
                        }
                        if (manifestJson.has("sampleRate")) {
                            sampleRate = manifestJson.optInt("sampleRate", 0)
                                .takeIf { it in 8_000..768_000 } ?: sampleRate
                        }
                    } else if (decoded.contains("<BaseURL>")) {
                        val base = decoded.substringAfter("<BaseURL>").substringBefore("</BaseURL>").trim()
                        if (base.startsWith("http")) {
                            streamUrl = base
                        }
                    }
                }
            }

            val statedQuality = dataObj.optString("audioQuality")
                .ifBlank { dataObj.optString("quality") }
                .uppercase(Locale.ROOT)
            val statedCodec = dataObj.optString("codec")
                .ifBlank { dataObj.optString("mimeType") }
                .lowercase(Locale.ROOT)
            val statedBitrateRaw = dataObj.optInt("bitrate", 0).let {
                if (it > 3_000) it / 1000 else it
            }

            if (streamUrl != null && streamUrl.startsWith("http", ignoreCase = true)) {
                streamUrl = forceHttps(streamUrl)
                val pathLower = streamUrl.substringBefore('?').lowercase(Locale.ROOT)
                val explicitlyLossyExt = pathLower.endsWith(".mp3") ||
                    pathLower.endsWith(".aac") ||
                    pathLower.endsWith(".opus") ||
                    pathLower.endsWith(".ogg") ||
                    pathLower.endsWith(".webm") ||
                    ((pathLower.endsWith(".m4a") || pathLower.endsWith(".mp4")) &&
                        !statedCodec.contains("alac") && !statedCodec.contains("flac"))
                val explicitlyLossyCodec = statedCodec.contains("mp3") ||
                    statedCodec.contains("mpeg") ||
                    statedCodec.contains("aac") ||
                    statedCodec.contains("mp4a") ||
                    statedCodec.contains("opus") ||
                    statedCodec.contains("vorbis")
                // Codec truth, stated or in the path: ALAC/WAV/AIFF
                // are lossless exactly as FLAC is, and a genuine
                // quiet lossless file can state under 450 kbps.
                // The old gate exempted only FLAC, so a low-bitrate
                // ALAC/WAV answer was rejected as lossy — and one
                // that survived was relabelled FLAC below.
                val losslessCodec = when {
                    statedCodec.contains("alac") || pathLower.endsWith(".alac") -> "alac"
                    statedCodec.contains("wav") || pathLower.endsWith(".wav") -> "wav"
                    statedCodec.contains("aiff") || pathLower.endsWith(".aiff") -> "aiff"
                    statedCodec.contains("flac") || pathLower.endsWith(".flac") -> "flac"
                    else -> null
                }
                val explicitlyLossyQuality = (statedQuality in setOf("LOW", "MEDIUM", "NORMAL", "HIGH", "320", "256", "192", "128", "96") ||
                    statedBitrateRaw in 1..449) &&
                    losslessCodec == null
                if (explicitlyLossyExt || explicitlyLossyCodec || explicitlyLossyQuality) {
                    return@runCatching null
                }

                val codec = losslessCodec ?: "flac"
                val hiRes = (bitDepth ?: 0) > 16 || (sampleRate ?: 0) > 48000
                val sourceName = sourceLabel?.takeIf { it.isNotBlank() }
                    ?: when (codec) {
                        "alac" -> if (hiRes) "Hi-Res ALAC" else "ALAC Lossless"
                        "wav" -> if (hiRes) "Hi-Res WAV" else "WAV Lossless"
                        "aiff" -> if (hiRes) "Hi-Res AIFF" else "AIFF Lossless"
                        else -> if (hiRes) "Hi-Res FLAC" else "FLAC Lossless"
                    }
                LosslessStreamResult(
                    streamUrl = streamUrl,
                    mimeType = when (codec) {
                        "alac" -> "audio/alac"
                        "wav" -> "audio/wav"
                        "aiff" -> "audio/aiff"
                        else -> "audio/flac"
                    },
                    bitDepth = bitDepth,
                    sampleRate = sampleRate,
                    fileExtension = if (codec == "alac") "m4a" else codec,
                    sourceName = sourceName,
                    codec = codec,
                    sizeBytes = listOf(
                        "sizeBytes", "size", "fileSize", "contentLength",
                    ).firstNotNullOfOrNull { key ->
                        dataObj.optLong(key, 0L).takeIf { it > 0L }
                    },
                    // The stated rate as a candidate claim, kept
                    // even under 450 kbps when a lossless codec was
                    // stated (a quiet FLAC/ALAC compresses there);
                    // PCM-rate claims are filtered downstream where
                    // depth/rate are measured, and provenance stays
                    // "unverified" until bytes corroborate it.
                    bitrateKbps = statedBitrateRaw.takeIf {
                        it > 0 && (it >= 450 || losslessCodec != null)
                    },
                )
            } else null
        }.getOrNull()
    }

    private fun isStreamUrlPlayable(url: String): Boolean {
        val safeUrl = forceHttps(url)
        if (!safeUrl.startsWith("https://")) return false
        val req = Request.Builder()
            .url(safeUrl)
            .header("User-Agent", BROWSER_USER_AGENT)
            .header("Range", "bytes=0-1024")
            .build()
        val probeClient = httpClient.newBuilder()
            .connectTimeout(2000, TimeUnit.MILLISECONDS)
            .readTimeout(2000, TimeUnit.MILLISECONDS)
            .build()
        return runCatching {
            probeClient.newCall(req).execute().use { resp ->
                val ok = resp.isSuccessful || resp.code in 200..206 || resp.code in 301..308 || resp.code == 416
                if (!ok) return@use false
                val ct = resp.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                val rejectedLossyType = ct.startsWith("audio/mpeg") ||
                    ct.startsWith("audio/mp3") ||
                    ct.startsWith("audio/aac") ||
                    ct.startsWith("audio/opus") ||
                    ct.startsWith("audio/ogg") ||
                    ct.startsWith("audio/webm") ||
                    ct.startsWith("text/html") ||
                    ct.startsWith("application/json")
                !rejectedLossyType
            }
        }.getOrDefault(false)
    }

    suspend fun testEndpoint(endpointUrl: String? = null): Boolean = withContext(Dispatchers.IO) {
        val target = (endpointUrl?.trim()?.trimEnd('/') ?: AppSettings.customLosslessEndpoint.value.trim().trimEnd('/'))
            .ifBlank { BUILTIN_ENDPOINTS.first() }

        val testUrls = listOf(
            "$target/v1/health",
            "$target/health",
            "$target/api/health",
            "$target/search/?s=test",
            "$target/search?s=test",
            "$target/search/?q=test",
            "$target/search?q=test",
            "$target/",
        )
        for (url in testUrls) {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("Accept", "application/json")
                .build()
            val ok = runCatching {
                httpClient.newCall(request).execute().use { resp ->
                    resp.isSuccessful || resp.code in 200..399
                }
            }.getOrDefault(false)
            if (ok) return@withContext true
        }
        false
    }
}
