package com.music.bitchord.data

import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistent cache and background resolver for real official artist profile photos.
 * Stores normalizedArtistName -> officialPhotoUrl so Top Artists (Home, Replay, Share Cards)
 * always display official artist profile portraits instead of individual song sleeves.
 */
object ArtistAvatarCache {

    private val cache = ConcurrentHashMap<String, String>()
    private val browseIdCache = ConcurrentHashMap<String, String>()
    private val canonicalNameCache = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /**
     * Resolves are network searches (YouTube Music, then Deezer); a shelf
     * of unknown artists must not fan out into dozens at once. Three at a
     * time still fills a screen of avatars quickly. [fetchAndStore] runs
     * on this same dispatcher — switching to plain [Dispatchers.IO] there
     * would release the limited slot while the fetch ran unlimited.
     */
    private val resolveDispatcher = Dispatchers.IO.limitedParallelism(3)
    private val scope = CoroutineScope(SupervisorJob() + resolveDispatcher)
    @Volatile
    private var cacheFile: File? = null
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Guards [init]: repeat calls must not reload or spawn more savers. */
    private val initialized = AtomicBoolean(false)

    /**
     * Dirty tracking as a generation: [save] only marks the generation it
     * actually wrote as saved, so a put landing mid-save (or a failed
     * write) stays dirty and is retried on the next tick.
     */
    private val dirtyGeneration = AtomicLong(0)
    private val savedGeneration = AtomicLong(0)
    private val saveLock = Any()

    private fun markDirty() {
        dirtyGeneration.incrementAndGet()
    }

    /** Hard cap so a long-lived install cannot grow the maps/file unbounded. */
    private const val MAX_ENTRIES = 1_000

    private fun trimToCap(keepKey: String? = null) {
        fun <V> trim(map: ConcurrentHashMap<String, V>) {
            if (map.size <= MAX_ENTRIES) return
            val iterator = map.keys.iterator()
            while (map.size > MAX_ENTRIES && iterator.hasNext()) {
                val key = iterator.next()
                if (key != keepKey) iterator.remove()
            }
        }
        trim(cache)
        trim(browseIdCache)
        trim(canonicalNameCache)
    }

    /**
     * Negative cache: normalized name -> when its resolve last came back
     * empty. Without it every recomposition of a shelf holding an
     * unresolvable artist re-ran the full search chain. Retried after
     * [FAILURE_TTL_MS] in case the failure was transient (offline, 5xx).
     */
    private val failures = ConcurrentHashMap<String, Long>()

    private const val FAILURE_TTL_MS = 30 * 60 * 1000L

    // Hoisted: these were recompiled on every Deezer fallback.
    private val PICTURE_XL_REGEX = Regex(""""picture_xl"\s*:\s*"([^"]+)"""")
    private val PICTURE_BIG_REGEX = Regex(""""picture_big"\s*:\s*"([^"]+)"""")
    private val PICTURE_MEDIUM_REGEX = Regex(""""picture_medium"\s*:\s*"([^"]+)"""")

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun clearVolatilePortrait(artist: String?) {
        val key = normalize(artist)
        if (key.isEmpty()) return
        cache.remove(key)
    }

    fun init(cacheDir: File) {
        if (!initialized.compareAndSet(false, true)) return
        cacheFile = File(cacheDir, "artist_avatar_cache.json")
        load()
        scope.launch {
            while (true) {
                delay(5_000L)
                save()
            }
        }
    }

    fun normalize(name: String?): String {
        if (name.isNullOrBlank()) return ""
        return name.trim().lowercase(Locale.ROOT)
    }

    fun get(artist: String?): String? {
        val key = normalize(artist)
        if (key.isEmpty()) return null
        return cache[key]
    }

    fun getBrowseId(artist: String?): String? {
        val key = normalize(artist)
        if (key.isEmpty()) return null
        return browseIdCache[key]
    }

    fun getDisplayName(artist: String?): String? {
        val key = normalize(artist)
        if (key.isEmpty()) return null
        return canonicalNameCache[key]
    }

    fun put(artist: String?, photoUrl: String?, browseId: String? = null) {
        val key = normalize(artist)
        if (key.isEmpty() || photoUrl.isNullOrBlank()) return
        if (photoUrl.startsWith("local_art://") || photoUrl.startsWith("file://") || photoUrl.startsWith("content://")) return

        val oldPhoto = cache[key]
        val oldBrowseId = browseIdCache[key]
        var changed = false

        if (oldPhoto != photoUrl) {
            cache[key] = photoUrl
            changed = true
        }
        if (browseId != null && oldBrowseId != browseId) {
            browseIdCache[key] = browseId
            changed = true
        }

        if (changed) {
            failures.remove(key)
            trimToCap(keepKey = key)
            markDirty()
            _revision.value++
        }
    }

    fun resolveInBackground(artist: String?) {
        val key = normalize(artist)
        if (key.isEmpty() || key.length > 100) return
        if (cache.containsKey(key)) return
        val failedAt = failures[key]
        if (failedAt != null) {
            if (System.currentTimeMillis() - failedAt < FAILURE_TTL_MS) return
            failures.remove(key, failedAt)
        }
        if (!inFlight.add(key)) return

        scope.launch {
            try {
                fetchAndStore(artist!!.trim())
            } finally {
                inFlight.remove(key)
            }
        }
    }

    suspend fun fetchAndStore(artist: String): String? = withContext(resolveDispatcher) {
        val key = normalize(artist)
        if (key.isEmpty()) return@withContext null
        cache[key]?.let { return@withContext it }

        val cleanName = artist.trim()

        var photoUrl: String? = null
        var canonicalName: String? = null
        var browseId: String? = null

        // YouTube Music artist lookup (resolves browseId so clicking opens Artist page + official portrait)
        val searchResult = runCatching {
            YtMusicRepository.search(cleanName, SearchFilter.ARTISTS).getOrNull()
        }.getOrNull()

        val candidate = searchResult
            ?.filterIsInstance<SearchResult.Browse>()
            ?.firstOrNull { browse ->
                val titleNorm = normalize(browse.item.title)
                titleNorm == key || titleNorm.contains(key) || key.contains(titleNorm) ||
                    (cleanName.contains(',') && titleNorm == normalize(cleanName.substringBefore(',')))
            }
            ?.item

        if (canonicalName.isNullOrBlank()) {
            canonicalName = candidate?.title?.takeIf { it.isNotBlank() }
        }
        if (browseId.isNullOrBlank()) {
            browseId = candidate?.browseId?.takeIf { it.isNotBlank() }
        }
        if (photoUrl.isNullOrBlank()) {
            photoUrl = candidate?.thumbnailUrl?.takeIf { it.isNotBlank() }
        }

        if (photoUrl.isNullOrBlank() && !browseId.isNullOrBlank()) {
            runCatching {
                YtMusicRepository.artistPage(browseId).getOrNull()?.let { page ->
                    if (!page.thumbnailUrl.isNullOrBlank()) {
                        photoUrl = page.thumbnailUrl
                    }
                }
            }
        }

        if (browseId.isNullOrBlank() || photoUrl.isNullOrBlank()) {
            val foundId = browseId ?: runCatching { YtMusicRepository.findArtistPageId(cleanName).getOrNull() }.getOrNull()
            if (!foundId.isNullOrBlank()) {
                browseId = foundId
                if (photoUrl.isNullOrBlank()) {
                    runCatching {
                        YtMusicRepository.artistPage(foundId).getOrNull()?.let { page ->
                            if (!page.thumbnailUrl.isNullOrBlank()) {
                                photoUrl = page.thumbnailUrl
                            }
                        }
                    }
                }
            }
        }

        // Deezer / Public Music API fallback for official high-resolution artist portraits
        if (photoUrl.isNullOrBlank()) {
            runCatching {
                val encoded = URLEncoder.encode(cleanName, "UTF-8")
                val req = Request.Builder()
                    .url("https://api.deezer.com/search/artist?q=$encoded&limit=1")
                    .header("User-Agent", "UMtify/1.0")
                    .build()
                Http.client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val pic = PICTURE_XL_REGEX.find(body)?.groupValues?.get(1)
                            ?: PICTURE_BIG_REGEX.find(body)?.groupValues?.get(1)
                            ?: PICTURE_MEDIUM_REGEX.find(body)?.groupValues?.get(1)
                        if (!pic.isNullOrBlank()) {
                            photoUrl = pic.replace("\\/", "/")
                        }
                    }
                }
            }
        }

        if (!photoUrl.isNullOrBlank()) {
            failures.remove(key)
            cache[key] = photoUrl!!
            candidate?.title?.let { cache[normalize(it)] = photoUrl!! }
            canonicalName?.let {
                canonicalNameCache[key] = it
                canonicalNameCache[normalize(it)] = it
            }
            if (!browseId.isNullOrBlank()) {
                browseIdCache[key] = browseId!!
                candidate?.title?.let { browseIdCache[normalize(it)] = browseId!! }
            }
            trimToCap(keepKey = key)
            markDirty()
            _revision.value++
            photoUrl
        } else {
            // Remember the miss so shelves stop re-searching this name
            // until the TTL lapses. Prune expired entries opportunistically
            // so a long session cannot grow the map without bound.
            val now = System.currentTimeMillis()
            if (failures.size > 512) {
                failures.entries.removeIf { now - it.value >= FAILURE_TTL_MS }
            }
            failures[key] = now
            if (!browseId.isNullOrBlank()) {
                browseIdCache[key] = browseId!!
                trimToCap(keepKey = key)
                markDirty()
            }
            null
        }
    }

    private fun load() {
        val f = cacheFile ?: return
        if (!f.exists()) return
        runCatching {
            val stored = json.decodeFromString(StoredAvatarData.serializer(), f.readText())
            stored.entries.take(MAX_ENTRIES).forEach { entry ->
                cache[entry.key] = entry.photoUrl
                entry.browseId?.let { browseIdCache[entry.key] = it }
                entry.displayName?.let { canonicalNameCache[entry.key] = it }
            }
        }
    }

    private fun save() {
        val f = cacheFile ?: return
        synchronized(saveLock) {
            val generation = dirtyGeneration.get()
            if (generation == savedGeneration.get()) return
            runCatching {
                val entries = cache.entries.take(MAX_ENTRIES).map { (k, v) ->
                    StoredAvatarEntry(
                        key = k,
                        photoUrl = v,
                        browseId = browseIdCache[k],
                        displayName = canonicalNameCache[k],
                    )
                }
                val stored = StoredAvatarData(entries = entries)
                // Atomic: write a sibling temp file, then rename over the
                // cache so a crash mid-write cannot truncate it.
                val parent = f.parentFile
                parent?.mkdirs()
                val tmp = File(parent, f.name + ".tmp")
                tmp.writeText(json.encodeToString(StoredAvatarData.serializer(), stored))
                if (!tmp.renameTo(f)) {
                    // Some filesystems refuse rename-over-existing.
                    f.delete()
                    check(tmp.renameTo(f)) { "rename of ${tmp.name} failed" }
                }
                // Only the generation actually written counts as saved;
                // anything marked dirty during the write stays pending.
                savedGeneration.set(generation)
            }
        }
    }

    @Serializable
    private data class StoredAvatarData(
        val version: Int = 1,
        val entries: List<StoredAvatarEntry> = emptyList(),
    )

    @Serializable
    private data class StoredAvatarEntry(
        val key: String,
        val photoUrl: String,
        val browseId: String? = null,
        val displayName: String? = null,
    )
}
