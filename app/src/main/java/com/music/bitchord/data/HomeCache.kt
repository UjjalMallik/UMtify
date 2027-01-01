package com.music.bitchord.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.model.HomeShelf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream

/**
 * Persists the most recent Home feed to local disk so the home screen
 * renders instantly on app launch with zero blank shimmer / skeleton delay.
 *
 * Stale-while-revalidate: the snapshot renders on the first frame
 * however old it is, and the fresh legs replace shelves silently as
 * they land. The snapshot is identity-keyed (account:profile, or
 * "signed-out") and version-checked: after sign-out or an account
 * switch the previous listener's personalised shelves must never
 * render, and a schema/app upgrade discards rather than misreads.
 */
object HomeCache {
    // v5: identityKey + savedAtMs; ShelfItem gained playlistId/seedVideoId.
    private const val HOME_CACHE_SCHEMA_VERSION = 5

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = false
    }

    @Serializable
    internal data class Snapshot(
        val versionCode: Int,
        val schemaVersion: Int,
        val shelves: List<HomeShelf>,
        val identityKey: String? = null,
        val savedAtMs: Long = 0L,
    )

    /**
     * Whether [snapshot] may render for [identityKey] on this build.
     * Pure, so identity/version rejection is unit-testable. Age is
     * deliberately not a rejection: stale shelves render while the
     * refresh runs (SWR); age only informs refresh urgency.
     */
    internal fun isUsable(
        snapshot: Snapshot,
        identityKey: String?,
        // Kept for call-site compatibility; deliberately unused. A plain
        // app update must not cold-start Home: only a schema change (or a
        // different listener) invalidates the snapshot.
        @Suppress("UNUSED_PARAMETER") versionCode: Int = BuildConfig.VERSION_CODE,
    ): Boolean =
        snapshot.schemaVersion == HOME_CACHE_SCHEMA_VERSION &&
            snapshot.identityKey == identityKey

    /** Age of the in-memory snapshot, or null when none has loaded/saved. */
    fun snapshotAgeMs(nowMs: Long = System.currentTimeMillis()): Long? =
        inMemory?.savedAtMs?.takeIf { it > 0L }?.let { (nowMs - it).coerceAtLeast(0L) }

    /** Freshness gate: a just-saved snapshot skips full regeneration. */
    fun isSnapshotFresh(maxAgeMs: Long): Boolean =
        snapshotAgeMs()?.let { it <= maxAgeMs } == true

    private const val FILE_NAME = "umtify_cached_home_feed.json"
    private const val CACHE_MAX_AGE_MS = 30 * 60 * 1000L // 30 minutes
    private const val MAX_ITEMS_PER_SHELF = 20

    /**
     * Shelf cap for the snapshot. The old 16 cut the ordered tail —
     * exactly where the Playlists/Mix hub shelves sit — so those pages
     * cold-started empty and reloaded behind skeletons even though the
     * shelves had been generated and saved the session before. 40
     * covers Home + taste + hub with headroom; the per-shelf item cap
     * above keeps the decode bounded.
     */
    private const val MAX_SHELVES = 40

    @Volatile
    private var inMemory: Snapshot? = null
    private val writeMutex = Mutex()

    /**
     * Clear/save race guard: [clear] bumps [generation] under [stateLock];
     * a save/load that started before the clear sees a stale generation at
     * commit time and must not resurrect the snapshot (file or memory).
     */
    private val stateLock = Any()

    @Volatile
    private var generation = 0L

    private val _snapshotReady = MutableStateFlow(false)

    /**
     * True once the on-disk snapshot has been decoded (or found absent).
     * MainActivity holds the splash on this — within its existing cap — so
     * moving the decode off the main thread (Phase 5) does not trade launch
     * jank for a skeleton-then-content flicker.
     */
    val snapshotReady: StateFlow<Boolean> = _snapshotReady.asStateFlow()

    /**
     * [load] on IO. The JSON decode used to run synchronously in
     * MainViewModel's constructor, on the main thread, before first frame.
     */
    suspend fun loadAsync(
        context: Context,
        identityKey: String? = null,
    ): List<HomeShelf>? =
        try {
            withContext(Dispatchers.IO) { load(context, identityKey) }
        } finally {
            _snapshotReady.value = true
        }

    fun isCacheFresh(context: Context): Boolean =
        isSnapshotFresh(CACHE_MAX_AGE_MS)

    fun load(context: Context, identityKey: String? = null): List<HomeShelf>? {
        val startGeneration = generation
        inMemory?.takeIf { isUsable(it, identityKey) }?.let { return it.shelves }
        val file = File(context.filesDir, FILE_NAME)
        val backup = File(context.filesDir, "$FILE_NAME.bak")
        if (!file.exists() && !backup.exists()) {
            inMemory = null
            return null
        }
        val decoded = runCatching {
            val text = AtomicFile(file).openRead().bufferedReader().use { it.readText() }
            if (text.isBlank()) null else json.decodeFromString<Snapshot>(text)
        }.onFailure { Log.w("HomeCache", "Discarding unreadable Home snapshot", it) }
            .getOrNull()
        if (decoded == null || !isUsable(decoded, identityKey)) {
            // Corrupt/blank/unreadable, or identity/version mismatch:
            // delete (with the AtomicFile backup) so it is not re-read on
            // every launch and another listener's shelves cannot render
            // later either. Skip while a save holds the write mutex, so
            // the delete cannot tear an in-flight AtomicFile write.
            if (writeMutex.tryLock()) {
                try {
                    runCatching { file.delete() }
                    runCatching { backup.delete() }
                } finally {
                    writeMutex.unlock()
                }
            }
            synchronized(stateLock) {
                if (generation == startGeneration) inMemory = null
            }
            return null
        }
        val validShelves = decoded.shelves.filter { it.title.isNotBlank() && it.items.isNotEmpty() }
        if (validShelves.isEmpty()) {
            if (writeMutex.tryLock()) {
                try {
                    runCatching { file.delete() }
                    runCatching { backup.delete() }
                } finally {
                    writeMutex.unlock()
                }
            }
            synchronized(stateLock) {
                if (generation == startGeneration) inMemory = null
            }
            return null
        }
        val validSnapshot = decoded.copy(shelves = validShelves)
        synchronized(stateLock) {
            // A clear() during the decode wins: do not resurrect.
            if (generation != startGeneration) return null
            inMemory = validSnapshot
        }
        return validShelves
    }

    suspend fun save(
        context: Context,
        shelves: List<HomeShelf>,
        identityKey: String? = null,
    ) = withContext(Dispatchers.IO) {
        val startGeneration = generation
        val validShelves = shelves.filter { it.title.isNotBlank() && it.items.isNotEmpty() }
            .take(MAX_SHELVES)
            .map { it.copy(items = it.items.take(MAX_ITEMS_PER_SHELF)) }
        if (validShelves.isEmpty()) return@withContext
        val snapshot = Snapshot(
            versionCode = BuildConfig.VERSION_CODE,
            schemaVersion = HOME_CACHE_SCHEMA_VERSION,
            shelves = validShelves,
            identityKey = identityKey,
            savedAtMs = System.currentTimeMillis(),
        )
        writeMutex.withLock {
            // A clear() since this save started wins; write nothing.
            if (generation != startGeneration) return@withLock
            val atomicFile = AtomicFile(File(context.filesDir, FILE_NAME))
            var stream: FileOutputStream? = null
            runCatching {
                val output = atomicFile.startWrite()
                stream = output
                output.write(json.encodeToString(snapshot).toByteArray(Charsets.UTF_8))
                atomicFile.finishWrite(output)
                stream = null
                synchronized(stateLock) {
                    if (generation == startGeneration) {
                        inMemory = snapshot
                        _snapshotReady.value = true
                    } else {
                        // Cleared mid-write: remove what was just written
                        // rather than resurrecting the snapshot.
                        runCatching { File(context.filesDir, FILE_NAME).delete() }
                        runCatching { File(context.filesDir, "$FILE_NAME.bak").delete() }
                        inMemory = null
                    }
                }
            }.onFailure {
                stream?.let(atomicFile::failWrite)
                Log.w("HomeCache", "Unable to save Home snapshot", it)
            }
        }
    }

    /** Drops the snapshot (sign-out / account removal). */
    fun clear(context: Context) {
        // Bump the generation first, under the same lock save/load commit
        // under, so an in-flight save/load cannot resurrect afterwards.
        synchronized(stateLock) {
            generation++
            inMemory = null
            runCatching { File(context.filesDir, FILE_NAME).delete() }
            runCatching { File(context.filesDir, "$FILE_NAME.bak").delete() }
        }
    }
}
