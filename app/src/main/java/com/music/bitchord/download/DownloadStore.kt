package com.music.bitchord.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.settings.AppSettings
import androidx.annotation.RequiresApi
import com.music.bitchord.data.model.Song
import java.io.File
import java.io.OutputStream
import java.util.Locale

/**
 * Where a downloaded track goes, and how it gets there.
 *
 * The destination is the device's own public Music folder, in a `UMtify`
 * subfolder ("Music/UMtify/") — somewhere the file manager lists, other players can open,
 * and a user can access, play, share or backup directly without going through this app.
 *
 *  - **API 29+ (Android 10+)** writes to the public `Music/UMtify/` folder through [MediaStore].
 *    `IS_PENDING` keeps the row invisible to everything else until the bytes are all there.
 *    `TITLE`, `ARTIST`, `ALBUM`, and `IS_MUSIC = 1` are set on the record.
 *  - **API 26–28 (Android 9 and below)** writes directly to `File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "UMtify")`
 *    and triggers [MediaScannerConnection.scanFile] upon completion so files appear immediately
 *    in device file managers and external music players.
 */
object DownloadStore {

    private const val TAG = "UMtify"

    /** The subfolder of Music that everything lands in. */
    const val FOLDER = "UMtify"

    /** `Music/UMtify` — the single canonical download folder. Every
     *  download lands here and nowhere else; reconciliation migrates or
     *  prunes anything recorded elsewhere. */
    const val RELATIVE_PATH = "Music/$FOLDER"

    private val relativePath = "${Environment.DIRECTORY_MUSIC}/$FOLDER"

    fun needsLegacyPermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    // ---- Naming -------------------------------------------------------------

    /**
     * What the file is called: `Artist - Title.ext`.
     *
     * Artist first because a Music folder is sorted by name and nothing
     * else — no tags to group by — so leading with the artist is the only thing
     * that puts an album back together in the listing.
     */
    fun fileNameFor(song: Song, extension: String): String {
        val artist = sanitise(song.artist)
        val title = sanitise(song.title)
        val stem = when {
            artist.isEmpty() -> title
            title.isEmpty() -> artist
            else -> "$artist - $title"
        }.ifEmpty { sanitise(song.videoId).ifEmpty { "track" } }
        val cleanExt = extension.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]"""), "").ifEmpty { "m4a" }
        return "${stem.take(MAX_STEM_CHARS).trimEnd('.', ' ')}.$cleanExt"
    }

    /**
     * Strictly sanitizes any full filename (including extension) before creating
     * a local [File] or `MediaStore.Audio.Media.DISPLAY_NAME`.
     */
    fun sanitiseFileName(raw: String): String {
        val trimmed = raw.trim()
        val dot = trimmed.lastIndexOf('.')
        return if (dot > 0 && dot < trimmed.length - 1) {
            val stem = sanitise(trimmed.substring(0, dot)).ifEmpty { "track" }
            val ext = trimmed.substring(dot + 1).lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]"""), "").ifEmpty { "m4a" }
            "${stem.take(MAX_STEM_CHARS).trimEnd('.', ' ')}.$ext"
        } else {
            sanitise(trimmed).take(MAX_STEM_CHARS).trimEnd('.', ' ').ifEmpty { "track" }
        }
    }

    private fun sanitise(raw: String): String = raw
        .replace(ILLEGAL, " ")
        .replace(WHITESPACE, " ")
        .trim()
        .trim('.')

    private val ILLEGAL = Regex("""[\\/:*?"<>|\x00-\x1F\x7F]""")
    private val WHITESPACE = Regex("""\s+""")

    /** Long enough for anything real, short of the 255-byte filename ceiling. */
    private const val MAX_STEM_CHARS = 120

    /** What a file of some codec is called and what the store is told it is. */
    class Storable(val extension: String, val mimeType: String)

    fun storable(codec: String?): Storable? = when (codec?.lowercase(Locale.ROOT)?.trim()) {
        "flac", "x-flac" -> Storable("flac", "audio/flac")
        "wav", "x-wav", "wave" -> Storable("wav", "audio/x-wav")
        "alac", "m4a", "mp4", "eac3-joc", "ec3-joc", "dolby-atmos", "ac4", "ac-4", "eac3", "ec-3" ->
            Storable("m4a", "audio/mp4")
        "mp3" -> Storable("mp3", "audio/mpeg")
        "ogg" -> Storable("ogg", "audio/ogg")
        else -> null
    }

    // ---- Lookup -------------------------------------------------------------

    fun existing(context: Context, name: String): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val entry = mediaStoreEntry(context, name)
            if (entry != null) return entry
        }
        val legacy = legacyFile(name)
        if (legacy.exists() && legacy.length() > 0) return Uri.fromFile(legacy)
        // Deliberately no app-private fallback: a hidden copy in
        // files/downloads is not a download in Music/UMtify, and adopting it
        // is how the Downloads count drifted away from the folder.
        return null
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun mediaStoreEntry(context: Context, name: String): Uri? = runCatching {
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND (" +
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?)",
            arrayOf(name, RELATIVE_PATH, "$RELATIVE_PATH/"),
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0))
        }
    }.onFailure { Log.w(TAG, "media store lookup failed for $name: ${it.message}") }.getOrNull()

    fun exists(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") return uri.path?.let { File(it).exists() } == true
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true } == true
    }.getOrDefault(false)

    fun delete(context: Context, uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") {
            uri.path?.let { path ->
                val file = File(path)
                if (file.name == "playlist.m3u8" && file.parentFile?.parentFile?.name == "offline-hls") {
                    file.parentFile?.deleteRecursively() == true
                } else file.delete()
            } == true
        } else {
            context.contentResolver.delete(uri, null, null) > 0
        }
    }.onFailure { Log.w(TAG, "could not delete $uri: ${it.message}") }.getOrDefault(false)

    // ---- Writing ------------------------------------------------------------

    class Pending internal constructor(
        private val context: Context,
        val uri: Uri,
        val name: String,
        val mimeType: String,
        val partFile: File,
        private val target: File?,
        private val song: Song? = null,
    ) {
        val tagUri: Uri get() = Uri.fromFile(partFile)

        fun openStream(): OutputStream = partFile.outputStream()

        /** @return the public uri the finished file can be reached at. */
        fun commit(): Uri {
            val localTarget = target
            if (localTarget != null) {
                movePartToTarget(partFile, localTarget)
                return Uri.fromFile(localTarget)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$FOLDER")
                    song?.title?.takeIf { it.isNotBlank() }?.let { put(MediaStore.Audio.Media.TITLE, sanitise(it)) }
                    song?.artist?.takeIf { it.isNotBlank() }?.let { put(MediaStore.Audio.Media.ARTIST, sanitise(it)) }
                    song?.albumName?.takeIf { it.isNotBlank() }?.let { put(MediaStore.Audio.Media.ALBUM, sanitise(it)) }
                    put(MediaStore.Audio.Media.IS_MUSIC, 1)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val inserted = runCatching {
                    context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                }.onFailure { cause ->
                    Log.w(TAG, "MediaStore refused $mimeType for $name: ${cause.message}")
                }.getOrNull()

                if (inserted != null) {
                    val copied = runCatching {
                        val out = context.contentResolver.openOutputStream(inserted)
                            ?: error("Could not open MediaStore stream for $name")
                        out.use { sink ->
                            partFile.inputStream().use { src -> src.copyTo(sink, 64 * 1024) }
                            sink.flush()
                        }
                        true
                    }.onFailure { err ->
                        Log.w(TAG, "MediaStore write failed for $name: ${err.message}")
                        runCatching { context.contentResolver.delete(inserted, null, null) }
                    }.getOrDefault(false)

                    if (copied) {
                        partFile.delete()
                        val publishValues = ContentValues().apply {
                            put(MediaStore.Audio.Media.IS_PENDING, 0)
                            song?.title?.takeIf { it.isNotBlank() }?.let { put(MediaStore.Audio.Media.TITLE, sanitise(it)) }
                            song?.artist?.takeIf { it.isNotBlank() }?.let { put(MediaStore.Audio.Media.ARTIST, sanitise(it)) }
                            song?.albumName?.takeIf { it.isNotBlank() }?.let { put(MediaStore.Audio.Media.ALBUM, sanitise(it)) }
                            put(MediaStore.Audio.Media.IS_MUSIC, 1)
                        }
                        runCatching {
                            context.contentResolver.update(inserted, publishValues, null, null)
                        }.onFailure { err ->
                            Log.w(TAG, "MediaStore commit update failed for $name (keeping downloaded file): ${err.message}")
                        }
                        return inserted
                    }
                }
            }
            // No private-storage fallback. Music/UMtify is the only
            // destination; a download that cannot land there fails (and the
            // queue retries it) instead of silently becoming a hidden file
            // the Downloads count includes but the folder does not.
            throw java.io.IOException("Could not save $name to $RELATIVE_PATH")
        }

        private fun movePartToTarget(src: File, dest: File) {
            dest.parentFile?.mkdirs()
            if (!src.renameTo(dest)) {
                src.copyTo(dest, overwrite = true)
                src.delete()
            }
            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(dest.absolutePath),
                    null,
                    null,
                )
            }
        }

        fun abort(keepPartial: Boolean = false) {
            if (!keepPartial) {
                partFile.delete()
            }
        }
    }

    /**
     * Stages a download in a local `.part` file first (supporting HTTP Range resume and FLAC header
     * verification) before atomically publishing to public "Music/UMtify/" via [Pending.commit].
     */
    fun begin(
        context: Context,
        name: String,
        mimeType: String,
        song: Song? = null,
        reuseExistingPart: Boolean = false,
    ): Pending {
        val safeName = sanitiseFileName(name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val partDir = File(context.cacheDir, "dl_parts").apply { mkdirs() }
            val stagingPart = File(partDir, "$safeName.part")
            if (!reuseExistingPart) {
                stagingPart.delete()
            }
            return Pending(
                context = context,
                uri = Uri.fromFile(stagingPart),
                name = safeName,
                mimeType = mimeType,
                partFile = stagingPart,
                target = null,
                song = song,
            )
        }

        val target = legacyFile(safeName)
        val folder = target.parentFile ?: error("No Music folder on this device")
        if (!folder.exists() && !folder.mkdirs()) error("Could not create ${folder.path}")
        val part = File(folder, "$safeName.part")
        if (!reuseExistingPart) {
            part.delete()
        }
        return Pending(context, Uri.fromFile(target), safeName, mimeType, partFile = part, target = target, song = song)
    }

    fun discardPart(context: Context, name: String) {
        val safeName = sanitiseFileName(name)
        File(File(context.cacheDir, "dl_parts"), "$safeName.part").delete()
        File(legacyFile(safeName).parentFile ?: return, "$safeName.part").delete()
    }

    @Suppress("DEPRECATION")
    private fun legacyFile(name: String) = File(
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), FOLDER),
        name,
    )

    /** The app-private folder older builds fell back to. Read only by
     *  reconciliation, which migrates its files into [RELATIVE_PATH] and
     *  deletes hidden duplicates; nothing writes here any more. */
    fun legacyPrivateDir(context: Context): File = File(context.filesDir, "downloads")

    /** The private offline-package root older builds wrote HLS/DASH into. */
    fun offlinePackageDir(context: Context): File = File(context.filesDir, "offline-hls")

    fun mimeForExtension(extension: String): String = when (extension.lowercase(Locale.ROOT)) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/x-wav"
        "aac" -> "audio/aac"
        else -> "audio/mp4"
    }

    /**
     * Copy an existing file (a private fallback, a legacy `Music/BitChord`
     * file, an assembled package) into the canonical folder, returning its
     * public uri. The source is left for the caller to delete once the copy
     * is recorded.
     */
    fun importFile(context: Context, source: File, name: String, song: Song? = null): Uri {
        val extension = name.substringAfterLast('.', "m4a")
        val pending = begin(context, name, mimeForExtension(extension), song)
        try {
            pending.openStream().use { sink ->
                source.inputStream().use { it.copyTo(sink, 64 * 1024) }
            }
            return pending.commit()
        } catch (e: Throwable) {
            pending.abort()
            throw e
        }
    }

    /** As [importFile], for a `content://` row outside the canonical folder. */
    fun importUri(context: Context, source: Uri, name: String, song: Song? = null): Uri {
        val extension = name.substringAfterLast('.', "m4a")
        val pending = begin(context, name, mimeForExtension(extension), song)
        try {
            val input = context.contentResolver.openInputStream(source)
                ?: throw java.io.IOException("Could not open $source")
            pending.openStream().use { sink -> input.use { it.copyTo(sink, 64 * 1024) } }
            return pending.commit()
        } catch (e: Throwable) {
            pending.abort()
            throw e
        }
    }

    /** Display name + relative path of a MediaStore row, or nulls when the
     *  row cannot be read (no permission, row gone). */
    fun mediaStoreNameAndPath(context: Context, uri: Uri): Pair<String?, String?> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null to null
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                ),
                null, null, null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null to null
                cursor.getString(0) to cursor.getString(1)
            } ?: (null to null)
        }.getOrDefault(null to null)
    }

    /** Where [uri] lives, for reconciliation. */
    internal fun classify(context: Context, uri: Uri): DownloadReconciliation.Location = when (uri.scheme) {
        "file" -> DownloadReconciliation.classifyFilePath(
            uri.path.orEmpty(), context.filesDir.absolutePath,
        )
        "content" -> {
            val (_, relativePath) = mediaStoreNameAndPath(context, uri)
            if (DownloadReconciliation.isCanonicalRelativePath(relativePath)) {
                DownloadReconciliation.Location.CANONICAL
            } else {
                DownloadReconciliation.Location.OTHER_CONTENT
            }
        }
        else -> DownloadReconciliation.Location.OTHER_CONTENT
    }

    fun isCanonical(context: Context, uri: Uri): Boolean =
        classify(context, uri) == DownloadReconciliation.Location.CANONICAL
}
