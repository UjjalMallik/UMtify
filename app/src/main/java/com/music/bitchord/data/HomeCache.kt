package com.music.bitchord.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.model.HomeShelf
import kotlinx.coroutines.Dispatchers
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
 */
object HomeCache {
    private const val HOME_CACHE_SCHEMA_VERSION = 4

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    @Serializable
    private data class Snapshot(
        val versionCode: Int,
        val schemaVersion: Int,
        val shelves: List<HomeShelf>,
    )

    private const val FILE_NAME = "umtify_cached_home_feed.json"
    private const val CACHE_MAX_AGE_MS = 30 * 60 * 1000L // 30 minutes

    @Volatile
    private var inMemory: Snapshot? = null
    private val writeMutex = Mutex()

    fun isCacheFresh(context: Context): Boolean {
        return runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (!file.exists() || load(context) == null) return false
            val age = System.currentTimeMillis() - file.lastModified()
            age in 0..CACHE_MAX_AGE_MS
        }.getOrDefault(false)
    }

    fun load(context: Context): List<HomeShelf>? {
        inMemory?.takeIf(::isCurrent)?.let { return it.shelves }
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
        if (decoded == null || !isCurrent(decoded)) {
            inMemory = null
            return null
        }
        val validShelves = decoded.shelves.filter { it.title.isNotBlank() && it.items.isNotEmpty() }
        if (validShelves.isEmpty()) {
            inMemory = null
            return null
        }
        val validSnapshot = decoded.copy(shelves = validShelves)
        inMemory = validSnapshot
        return validShelves
    }

    suspend fun save(context: Context, shelves: List<HomeShelf>) = withContext(Dispatchers.IO) {
        val validShelves = shelves.filter { it.title.isNotBlank() && it.items.isNotEmpty() }.take(16)
        if (validShelves.isEmpty()) return@withContext
        val snapshot = Snapshot(
            versionCode = BuildConfig.VERSION_CODE,
            schemaVersion = HOME_CACHE_SCHEMA_VERSION,
            shelves = validShelves,
        )
        writeMutex.withLock {
            val atomicFile = AtomicFile(File(context.filesDir, FILE_NAME))
            var stream: FileOutputStream? = null
            runCatching {
                val output = atomicFile.startWrite()
                stream = output
                output.write(json.encodeToString(snapshot).toByteArray(Charsets.UTF_8))
                atomicFile.finishWrite(output)
                stream = null
                inMemory = snapshot
            }.onFailure {
                stream?.let(atomicFile::failWrite)
                Log.w("HomeCache", "Unable to save Home snapshot", it)
            }
        }
    }

    private fun isCurrent(snapshot: Snapshot): Boolean =
        snapshot.schemaVersion == HOME_CACHE_SCHEMA_VERSION

}
