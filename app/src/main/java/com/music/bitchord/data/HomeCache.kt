package com.music.bitchord.data

import android.content.Context
import android.util.Log
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.model.HomeShelf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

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
        if (!file.exists()) {
            inMemory = null
            return null
        }
        val decoded = runCatching {
            val text = file.readText()
            if (text.isBlank()) null else json.decodeFromString<Snapshot>(text)
        }.onFailure { Log.w("HomeCache", "Discarding unreadable Home snapshot", it) }
            .getOrNull()
        if (decoded == null || !isCurrent(decoded)) {
            clearSnapshot(context)
            return null
        }
        if (decoded.shelves.isEmpty()) return null
        inMemory = decoded
        return decoded.shelves
    }

    suspend fun save(context: Context, shelves: List<HomeShelf>) = withContext(Dispatchers.IO) {
        if (shelves.isEmpty()) return@withContext
        val snapshot = Snapshot(
            versionCode = BuildConfig.VERSION_CODE,
            schemaVersion = HOME_CACHE_SCHEMA_VERSION,
            shelves = shelves,
        )
        inMemory = snapshot
        val persisted = snapshot.copy(shelves = shelves.take(16))
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            val text = json.encodeToString(persisted)
            file.writeText(text)
        }.onFailure { Log.w("HomeCache", "Unable to save Home snapshot", it) }
    }

    private fun isCurrent(snapshot: Snapshot): Boolean =
        snapshot.versionCode == BuildConfig.VERSION_CODE &&
            snapshot.schemaVersion == HOME_CACHE_SCHEMA_VERSION

    private fun clearSnapshot(context: Context) {
        inMemory = null
        val file = File(context.filesDir, FILE_NAME)
        if (file.exists() && !file.delete()) {
            Log.w("HomeCache", "Unable to remove stale Home snapshot: ${file.name}")
        }
    }
}
