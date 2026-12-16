package com.music.bitchord.data.local

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.remote.EmbeddedArt
import com.music.bitchord.ui.components.ArtworkProvenance
import com.music.bitchord.ui.components.isAlbumArtUri
import com.music.bitchord.ui.components.isUmtifyDownloadMedia
import com.music.bitchord.ui.components.mayPersistArtwork
import com.music.bitchord.ui.components.mayUseSystemArtwork
import com.music.bitchord.ui.components.LocalArtworkCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.buffer
import okio.source
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Lazy, cached Coil fetcher for real embedded cover art from local audio files (MP3, FLAC, M4A, etc.).
 *
 * Avoids reading heavy embedded picture bytes during library/folder scanning, reading metadata only
 * when Coil requests the image for display. Coil automatically caches the decoded bitmap in MemoryCache
 * and DiskCache.
 */
class LocalAudioCoverFetcher(
    private val context: Context,
    private val rawData: String,
) : Fetcher {

    override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
        // A folder-grouped albumart URI is never a track's cover.
        if (isAlbumArtUri(rawData)) return@withContext null
        LocalArtworkCache.ensureArtCacheVersion(context)
        val cleanPath = when {
            rawData.startsWith(SCHEME_PREFIX) -> rawData.removePrefix(SCHEME_PREFIX)
            rawData.startsWith("file://") -> rawData.removePrefix("file://")
            else -> rawData
        }

        // 1. If direct image file exists on disk, load it immediately
        val directFile = File(cleanPath)
        if (directFile.exists() && directFile.length() > 0 &&
            (cleanPath.endsWith(".jpg", ignoreCase = true) || cleanPath.endsWith(".jpeg", ignoreCase = true) ||
             cleanPath.endsWith(".png", ignoreCase = true) || cleanPath.endsWith(".webp", ignoreCase = true))
        ) {
            val mime = when {
                cleanPath.endsWith(".png", ignoreCase = true) -> "image/png"
                cleanPath.endsWith(".webp", ignoreCase = true) -> "image/webp"
                else -> "image/jpeg"
            }
            return@withContext SourceFetchResult(
                source = ImageSource(directFile.source().buffer(), FileSystem.SYSTEM),
                mimeType = mime,
                dataSource = DataSource.DISK,
            )
        }

        // 2. Check if cached .jpg exists on disk
        val artFile = LocalMediaRepository.getLocalArtFile(context, cleanPath)
        if (artFile.exists() && artFile.length() > 0) {
            return@withContext SourceFetchResult(
                source = ImageSource(artFile.source().buffer(), FileSystem.SYSTEM),
                mimeType = "image/jpeg",
                dataSource = DataSource.DISK,
            )
        }

        // 3. Prefer newly extracted embedded art over a previously cached small thumbnail.
        val extracted = extractEmbeddedPicture(context, cleanPath)
        val bytes = extracted?.bytes?.takeIf { it.isNotEmpty() }
        if (bytes == null) {
            val thumb = LocalMediaRepository.getCachedLocalArtThumbUri(context, cleanPath)
                ?.removePrefix("file://")
                ?.let(::File)
                ?.takeIf { it.exists() && it.length() > 0 }
                ?: return@withContext null
            return@withContext SourceFetchResult(
                source = ImageSource(thumb.source().buffer(), FileSystem.SYSTEM),
                mimeType = "image/jpeg",
                dataSource = DataSource.DISK,
            )
        }
        // Persist only embedded art; system-thumbnail bytes are display-only.
        if (extracted != null && mayPersistArtwork(extracted.provenance)) {
            LocalArtworkCache.saveFullArtIfMissing(context, cleanPath, bytes)
        }

        val mime = detectMimeType(bytes) ?: "image/jpeg"
        SourceFetchResult(
            source = ImageSource(bytes.inputStream().source().buffer(), FileSystem.SYSTEM),
            mimeType = mime,
            dataSource = DataSource.DISK,
        )
    }

    private fun detectMimeType(bytes: ByteArray): String? {
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg"
        }
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) {
            return "image/png"
        }
        if (bytes.size >= 4 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) {
            return "image/webp"
        }
        return null
    }

    companion object {
        const val SCHEME_PREFIX = "local_art://"

        fun isLocalAudioArt(data: String): Boolean {
            if (data.startsWith(SCHEME_PREFIX)) return true
            if (data.startsWith("file://") || data.startsWith("/")) {
                val path = data.removePrefix("file://")
                val file = File(path)
                if (file.exists() && (path.endsWith(".jpg", ignoreCase = true) || path.endsWith(".jpeg", ignoreCase = true) ||
                    path.endsWith(".png", ignoreCase = true) || path.endsWith(".webp", ignoreCase = true))
                ) {
                    return true
                }
                val lower = path.lowercase(java.util.Locale.ROOT)
                return lower.endsWith(".mp3") || lower.endsWith(".flac") || lower.endsWith(".m4a") ||
                    lower.endsWith(".ogg") || lower.endsWith(".opus") || lower.endsWith(".wav") ||
                    lower.endsWith(".aac")
            }
            if (data.startsWith("content://")) {
                return true
            }
            return false
        }

        /** Extracted cover bytes plus where they came from. */
        data class ExtractedArt(val bytes: ByteArray, val provenance: ArtworkProvenance)

        /**
         * The track's own embedded picture, strictly per file. Folder-grouped
         * system art (`loadThumbnail`/`albumart`) is only a transient
         * fallback for ordinary local files — never for `Music/UMtify`
         * downloads, where one `album_id` covers the whole folder — and is
         * tagged [ArtworkProvenance.SYSTEM_THUMBNAIL] so callers never
         * persist it under the track's key.
         */
        fun extractEmbeddedPicture(context: Context, audioUriStr: String): ExtractedArt? {
            if (isAlbumArtUri(audioUriStr)) return null
            return runCatching {
                val uri = Uri.parse(audioUriStr)
                val directPath = if (audioUriStr.startsWith("/")) audioUriStr else LocalMediaRepository.safUriToStoragePath(uri)
                val localFile = directPath?.let { File(it) }?.takeIf { it.exists() }
                fun retrieve(readDataSource: (MediaMetadataRetriever) -> Unit): ByteArray? {
                    val retriever = MediaMetadataRetriever()
                    return try {
                        readDataSource(retriever)
                        retriever.embeddedPicture
                    } finally {
                        retriever.release()
                    }
                }

                var pic = when {
                    localFile != null -> runCatching { retrieve { it.setDataSource(localFile.path) } }.getOrNull()
                    audioUriStr.startsWith("/") -> runCatching { retrieve { it.setDataSource(audioUriStr) } }.getOrNull()
                    else -> runCatching { retrieve { it.setDataSource(context, uri) } }.getOrNull()
                }
                if ((pic == null || pic.isEmpty()) && localFile == null && !audioUriStr.startsWith("/")) {
                    pic = runCatching {
                        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            retrieve { it.setDataSource(pfd.fileDescriptor) }
                        }
                    }.getOrNull()
                }
                if (pic != null && pic.isNotEmpty()) {
                    return@runCatching ExtractedArt(pic, ArtworkProvenance.EMBEDDED)
                }

                // Pure tag parser: MediaMetadataRetriever misses embedded
                // covers in some Opus/Ogg and FLAC files (downloaded tracks
                // especially), which is what pushed extraction onto the
                // folder-grouped fallbacks below.
                pic = extractWithEmbeddedArt(context, uri, localFile)
                if (pic != null && pic.isNotEmpty()) {
                    return@runCatching ExtractedArt(pic, ArtworkProvenance.EMBEDDED)
                }

                if (!mayUseSystemArtwork(isUmtifyDownloadMedia(context, audioUriStr))) {
                    return@runCatching null
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !audioUriStr.startsWith("/")) {
                    runCatching {
                        val bitmap = context.contentResolver.loadThumbnail(uri, Size(1024, 1024), null)
                        try {
                            val stream = ByteArrayOutputStream()
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
                            pic = stream.toByteArray().takeIf { it.isNotEmpty() }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                pic?.takeIf { it.isNotEmpty() }
                    ?.let { ExtractedArt(it, ArtworkProvenance.SYSTEM_THUMBNAIL) }
            }.getOrNull()
        }

        /** [EmbeddedArt] over a local file or a content descriptor (`pread`). */
        private fun extractWithEmbeddedArt(context: Context, uri: Uri, localFile: File?): ByteArray? =
            runCatching {
                if (localFile != null) {
                    java.io.RandomAccessFile(localFile, "r").use { raf ->
                        val reader = object : EmbeddedArt.Reader {
                            override val size: Long get() = raf.length()
                            override fun read(offset: Long, length: Int): ByteArray {
                                if (offset < 0 || length <= 0 || offset >= raf.length()) return ByteArray(0)
                                val wanted = minOf(length.toLong(), raf.length() - offset).toInt()
                                val out = ByteArray(wanted)
                                raf.seek(offset)
                                raf.readFully(out)
                                return out
                            }
                        }
                        return@runCatching EmbeddedArt.extract(reader)?.bytes
                    }
                }
                if (uri.scheme != "content") return@runCatching null
                val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: return@runCatching null
                descriptor.use { pfd ->
                    val fileSize = pfd.statSize
                    if (fileSize <= 0L) return@use null
                    val reader = object : EmbeddedArt.Reader {
                        override val size: Long get() = fileSize
                        override fun read(offset: Long, length: Int): ByteArray {
                            if (offset < 0 || length <= 0 || offset >= fileSize) return ByteArray(0)
                            val wanted = minOf(length.toLong(), fileSize - offset).toInt()
                            val out = ByteArray(wanted)
                            var read = 0
                            while (read < wanted) {
                                val n = android.system.Os.pread(
                                    pfd.fileDescriptor, out, read, wanted - read, offset + read,
                                )
                                if (n <= 0) break
                                read += n
                            }
                            return out.copyOf(read)
                        }
                    }
                    EmbeddedArt.extract(reader)?.bytes
                }
            }.getOrNull()
    }

    class Factory(private val context: Context) : Fetcher.Factory<String> {
        override fun create(data: String, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (isLocalAudioArt(data)) LocalAudioCoverFetcher(context, data) else null
    }

    class UriFactory(private val context: Context) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val str = data.toString()
            return if (isLocalAudioArt(str) || data.scheme == "file") LocalAudioCoverFetcher(context, str) else null
        }
    }
}
