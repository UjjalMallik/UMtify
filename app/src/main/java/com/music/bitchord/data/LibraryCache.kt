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
 * Last-known Library shelves on disk (stale-while-revalidate), the
 * Library twin of [HomeCache]: the tab renders real shelves on the
 * first frame while the fresh library page loads silently behind
 * them. Shelves only — liked/library songs are never seeded from
 * disk, so like-state and taste ingestion only ever read the fresh
 * page. Identity-keyed and version-checked like [HomeCache].
 */
object LibraryCache {
    private const val SCHEMA_VERSION = 1
    private const val FILE_NAME = "umtify_cached_library_shelves.json"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    @Serializable
    internal data class Snapshot(
        val versionCode: Int,
        val schemaVersion: Int,
        val identityKey: String?,
        val savedAtMs: Long,
        val shelves: List<HomeShelf>,
    )

    internal fun isUsable(
        snapshot: Snapshot,
        identityKey: String?,
        versionCode: Int = BuildConfig.VERSION_CODE,
    ): Boolean =
        snapshot.schemaVersion == SCHEMA_VERSION &&
            snapshot.versionCode == versionCode &&
            snapshot.identityKey == identityKey

    @Volatile
    private var inMemory: Snapshot? = null
    private val writeMutex = Mutex()

    suspend fun loadAsync(context: Context, identityKey: String?): List<HomeShelf>? =
        withContext(Dispatchers.IO) { load(context, identityKey) }

    fun load(context: Context, identityKey: String?): List<HomeShelf>? {
        inMemory?.takeIf { isUsable(it, identityKey) }?.let { return it.shelves }
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) {
            inMemory = null
            return null
        }
        val decoded = runCatching {
            val text = AtomicFile(file).openRead().bufferedReader().use { it.readText() }
            if (text.isBlank()) null else json.decodeFromString<Snapshot>(text)
        }.onFailure { Log.w("LibraryCache", "Discarding unreadable library snapshot", it) }
            .getOrNull()
        if (decoded == null || !isUsable(decoded, identityKey)) {
            if (decoded != null) runCatching { file.delete() }
            inMemory = null
            return null
        }
        val valid = decoded.shelves.filter { it.title.isNotBlank() && it.items.isNotEmpty() }
        if (valid.isEmpty()) {
            inMemory = null
            return null
        }
        inMemory = decoded.copy(shelves = valid)
        return valid
    }

    suspend fun save(
        context: Context,
        shelves: List<HomeShelf>,
        identityKey: String?,
    ) = withContext(Dispatchers.IO) {
        val valid = shelves.filter { it.title.isNotBlank() && it.items.isNotEmpty() }.take(16)
        if (valid.isEmpty()) return@withContext
        val snapshot = Snapshot(
            versionCode = BuildConfig.VERSION_CODE,
            schemaVersion = SCHEMA_VERSION,
            identityKey = identityKey,
            savedAtMs = System.currentTimeMillis(),
            shelves = valid,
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
                Log.w("LibraryCache", "Unable to save library snapshot", it)
            }
        }
    }

    fun clear(context: Context) {
        inMemory = null
        runCatching { File(context.filesDir, FILE_NAME).delete() }
        runCatching { File(context.filesDir, "$FILE_NAME.bak").delete() }
    }
}
