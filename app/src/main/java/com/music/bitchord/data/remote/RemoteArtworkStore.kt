package com.music.bitchord.data.remote

import android.content.Context
import android.net.Uri
import com.music.bitchord.data.model.Song
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/**
 * Embedded covers for remote tracks, extracted lazily and cached.
 *
 * Listings never touch audio bytes, so a track whose art lives inside the
 * file arrives with no thumbnail. The first surface that wants to draw it —
 * a row, an album card, the player — asks here instead: memory first, then
 * a disk cache of extracted pictures, and only then the bounded ranged
 * reads that pull the picture out of the file. Concurrent asks for one
 * track share a single extraction.
 *
 * Disk names are content-blind hashes of the track id: ids embed full URLs
 * with slashes and escapes that must never reach the filesystem. A
 * server-side overwrite keeps serving the stale copy — accepted, since
 * revalidating would cost a request per row per list.
 */
object RemoteArtworkStore {

    private const val MAX_DIR_BYTES = 100L * 1024 * 1024
    private const val MAX_MEMORY_ENTRIES = 512
    private const val NEGATIVE_TTL_MS = 5 * 60 * 1000L

    private val memory = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap<String, Deferred<String?>>()
    private val negative = ConcurrentHashMap<String, Long>()

    /**
     * Owns shared extraction: previously the claiming caller ran it, so
     * that row scrolling off cancelled the work for every waiter.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * A drawable art URI for [song]: its own thumbnail when it has one, else
     * the extracted embedded picture, else null. Never throws.
     */
    suspend fun resolveArt(context: Context, song: Song): String? {
        song.thumbnailUrl?.let { return it }
        val key = song.videoId
        memory[key]?.let { return it }
        if ((negative[key] ?: 0L) > System.currentTimeMillis()) return null
        val appContext = context.applicationContext
        // diskHit lists a directory; never on the caller's (main) thread.
        withContext(Dispatchers.IO) { diskHit(appContext, key) }?.let {
            remember(key, it)
            return it
        }
        val job = inFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    extractAndStore(appContext, song, key)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    null
                }
            }
        }
        job.invokeOnCompletion { inFlight.remove(key, job) }
        val resolved = runCatching { job.await() }.getOrNull()
        if (resolved != null) {
            remember(key, resolved)
        } else {
            if (negative.size > MAX_MEMORY_ENTRIES) negative.clear()
            negative[key] = System.currentTimeMillis() + NEGATIVE_TTL_MS
        }
        return resolved
    }

    private fun remember(key: String, uri: String) {
        if (memory.size > MAX_MEMORY_ENTRIES) memory.clear()
        memory[key] = uri
        negative.remove(key)
    }

    private suspend fun extractAndStore(context: Context, song: Song, key: String): String? =
        withContext(Dispatchers.IO) {
            val url = song.localUri?.takeIf { it.startsWith("http") || it.startsWith("smb://") }
                ?: return@withContext null
            val picture = RemoteArtReader.picture(url, url.startsWith("smb://"))
                ?: return@withContext null
            val dir = File(context.cacheDir, "remote_art").apply { mkdirs() }
            val file = File(dir, "${cacheKey(key)}.${extensionFor(picture.mime)}")
            runCatching {
                file.outputStream().use { it.write(picture.bytes) }
                evict(dir)
            }.getOrNull() ?: return@withContext null
            Uri.fromFile(file).toString()
        }

    private fun diskHit(context: Context, key: String): String? {
        val dir = File(context.cacheDir, "remote_art")
        if (!dir.isDirectory) return null
        // The extension depends on the sniffed mime, so match by stem.
        val match = dir.listFiles { _, name -> name.startsWith("${cacheKey(key)}.") }
            ?.filter { it.isFile && it.length() > 0 }
            ?.maxByOrNull { it.lastModified() }
        return match?.let { Uri.fromFile(it).toString() }
    }

    private fun extensionFor(mime: String): String = when (mime.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/bmp" -> "bmp"
        else -> "bin"
    }

    private fun cacheKey(videoId: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        return digest.digest(videoId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun evict(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DIR_BYTES) return
        files.sortedBy { it.lastModified() }.forEach {
            if (total <= MAX_DIR_BYTES) return
            total -= it.length()
            it.delete()
        }
    }
}
