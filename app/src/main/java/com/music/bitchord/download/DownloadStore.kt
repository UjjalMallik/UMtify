package com.music.bitchord.download

import android.content.ContentUris
import android.content.ContentValues
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.settings.AppSettings
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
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

    /** Suffix of the resume-identity sidecar beside a `.part` file. */
    const val RESUME_SIDECAR_SUFFIX = ".resume"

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
        return "${truncateToUtf8Bytes(stem, MAX_STEM_BYTES).trimEnd('.', ' ')}.${cleanExtension(extension)}"
    }

    /**
     * [name] with a stable identity token before the extension:
     * `Artist - Title [a1b2c3d4].flac`. Used only when the plain name
     * already belongs to a different track — filename alone is not
     * identity, and adopting/overwriting the other track's file is
     * how a download silently became the wrong song.
     */
    fun disambiguatedFileName(name: String, identity: String): String {
        val token = java.security.MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8))
            .take(4).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val safe = sanitiseFileName(name)
        val dot = safe.lastIndexOf('.')
        return if (dot > 0) {
            safe.substring(0, dot) + " [" + token + "]" + safe.substring(dot)
        } else {
            "$safe [$token]"
        }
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
            "${truncateToUtf8Bytes(stem, MAX_STEM_BYTES).trimEnd('.', ' ')}.${cleanExtension(trimmed.substring(dot + 1))}"
        } else {
            truncateToUtf8Bytes(sanitise(trimmed), MAX_STEM_BYTES).trimEnd('.', ' ').ifEmpty { "track" }
        }
    }

    private fun sanitise(raw: String): String = raw
        .replace(FORMAT_CONTROLS, "")
        .replace(ILLEGAL, " ")
        .replace(WHITESPACE, " ")
        .trim()
        .trim('.')

    /**
     * An extension worth filing under: short, alphanumeric, and containing
     * a letter. Anything else a provider invents (a 200-char "extension",
     * a bare number, punctuation) becomes `m4a` rather than part of the
     * filename — an unbounded extension could push the whole name past
     * the filesystem ceiling the stem cap exists to respect.
     */
    private fun cleanExtension(raw: String): String {
        val cleaned = raw.lowercase(Locale.ROOT)
            .replace(Regex("""[^a-z0-9]"""), "")
            .take(MAX_EXTENSION_CHARS)
        return cleaned.takeIf { it.isNotEmpty() && it.any { c -> c in 'a'..'z' } } ?: "m4a"
    }

    private const val MAX_EXTENSION_CHARS = 8

    /** A MediaStore metadata field: sanitised and length-capped, so a
     *  provider's multi-kilobyte "title" is not filed verbatim. */
    private fun metadataField(raw: String): String =
        truncateToUtf8Bytes(sanitise(raw), MAX_METADATA_BYTES).trim()

    private const val MAX_METADATA_BYTES = 512

    private val ILLEGAL = Regex("""[\\/:*?"<>|\x00-\x1F\x7F-\x9F]""")

    /** Bidi overrides/isolates, zero-width and other format controls:
     *  invisible in a listing, able to disguise what a filename says. */
    private val FORMAT_CONTROLS = Regex(
        "[\\u00AD\\u061C\\u180E\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFEFF]",
    )
    private val WHITESPACE = Regex("""\s+""")

    /**
     * Long enough for anything real, short of the 255-byte filename ceiling.
     *
     * Bytes, not chars: the ceiling is in bytes, and 120 chars of Bengali,
     * Devanagari or CJK is ~360 UTF-8 bytes — a name the filesystem refuses
     * outright (ENAMETOOLONG) and MediaStore may mangle. 120 bytes of stem
     * also leaves room for the extension and the `.part` staging suffix.
     */
    private const val MAX_STEM_BYTES = 120

    /** [value] cut to at most [maxBytes] UTF-8 bytes, never mid-code-point. */
    private fun truncateToUtf8Bytes(value: String, maxBytes: Int): String {
        if (value.toByteArray(Charsets.UTF_8).size <= maxBytes) return value
        val out = StringBuilder()
        var bytes = 0
        var index = 0
        while (index < value.length) {
            val codePoint = Character.codePointAt(value, index)
            val codePointBytes = when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (bytes + codePointBytes > maxBytes) break
            out.appendCodePoint(codePoint)
            bytes += codePointBytes
            index += Character.charCount(codePoint)
        }
        return out.toString()
    }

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
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND (" +
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?)",
            arrayOf(name, RELATIVE_PATH, "$RELATIVE_PATH/"),
            null,
        )?.use { cursor ->
            // A zero-byte row (interrupted publish, another app's stub)
            // is not an existing download: adopting it marked the track
            // downloaded with nothing playable behind the record.
            val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
            while (cursor.moveToNext()) {
                val size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                    cursor.getLong(sizeCol)
                } else {
                    -1L
                }
                if (size == 0L) continue
                return@use ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0),
                )
            }
            null
        }
    }.onFailure { Log.w(TAG, "media store lookup failed for $name: ${it.message}") }.getOrNull()

    fun exists(context: Context, uri: Uri): Boolean =
        presence(context, uri) == DownloadReconciliation.Presence.EXISTS

    private fun hasAudioReadPermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * Tri-state existence. The old Boolean collapsed "file is gone" and
     * "this install may not read the file" (no Music and audio
     * permission; the file belongs to the other UMtify build or a
     * previous install) into one false, and every caller that pruned
     * on false then persisted that guess. Only [Presence.GONE] is
     * positive evidence of absence; anything ambiguous is
     * [Presence.UNREADABLE] and must keep the record.
     */
    internal fun presence(context: Context, uri: Uri): DownloadReconciliation.Presence {
        if (uri.scheme == "file") {
            val path = uri.path ?: return DownloadReconciliation.Presence.GONE
            val file = File(path)
            if (file.exists()) {
                // Zero bytes is positive evidence of no playable file,
                // not an unreadable one.
                return if (file.length() > 0L) {
                    DownloadReconciliation.Presence.EXISTS
                } else {
                    DownloadReconciliation.Presence.GONE
                }
            }
            // App-private paths are always readable by their owner, so
            // absence there is real. A public path without the audio
            // permission proves nothing: scoped storage hides other
            // apps' files exactly like deleted ones.
            val privateRoot = context.filesDir.absolutePath
            val cacheRoot = context.cacheDir.absolutePath
            val isPrivate = path.startsWith(privateRoot) || path.startsWith(cacheRoot)
            return if (isPrivate || hasAudioReadPermission(context)) {
                DownloadReconciliation.Presence.GONE
            } else {
                DownloadReconciliation.Presence.UNREADABLE
            }
        }
        return try {
            val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            if (descriptor == null) {
                DownloadReconciliation.Presence.UNREADABLE
            } else {
                val size = descriptor.use { it.statSize }
                if (size == 0L) {
                    DownloadReconciliation.Presence.GONE
                } else {
                    DownloadReconciliation.Presence.EXISTS
                }
            }
        } catch (e: java.io.FileNotFoundException) {
            DownloadReconciliation.Presence.GONE
        } catch (e: SecurityException) {
            DownloadReconciliation.Presence.UNREADABLE
        } catch (e: Exception) {
            // Unknown failure is not evidence the file is gone.
            Log.w(TAG, "presence check failed for $uri: ${e.message}")
            DownloadReconciliation.Presence.UNREADABLE
        }
    }

    /** Byte size of [uri], or null when the provider will not say. */
    fun sizeBytes(context: Context, uri: Uri): Long? {
        if (uri.scheme == "file") {
            val file = uri.path?.let(::File) ?: return null
            return file.length().takeIf { file.exists() && it > 0L }
        }
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use {
                it.statSize.takeIf { size -> size > 0L }
            }
        }.getOrNull()
    }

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
                File(partFile.path + RESUME_SIDECAR_SUFFIX).delete()
                return Uri.fromFile(localTarget)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Another track claimed this name while we transferred.
                // Inserting anyway makes MediaStore rename ours to
                // "name (1).ext" — a filename identity nobody chose —
                // or, worse, leaves two rows one identity. Fail; the
                // caller's retry adopts or disambiguates.
                if (existing(context, name) != null) {
                    throw java.io.IOException(
                        "$name already exists in $RELATIVE_PATH",
                    )
                }
                val partBytes = partFile.length()
                if (partBytes <= 0L) {
                    throw java.io.IOException("Could not save $name to $RELATIVE_PATH: staging file is empty")
                }
                val title = song?.title?.takeIf { it.isNotBlank() }?.let(::metadataField)
                val artist = song?.artist?.takeIf { it.isNotBlank() }?.let(::metadataField)
                val album = song?.albumName?.takeIf { it.isNotBlank() }?.let(::metadataField)
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$FOLDER")
                    title?.let { put(MediaStore.Audio.Media.TITLE, it) }
                    artist?.let { put(MediaStore.Audio.Media.ARTIST, it) }
                    album?.let { put(MediaStore.Audio.Media.ALBUM, it) }
                    put(MediaStore.Audio.Media.IS_MUSIC, 1)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val inserted = runCatching {
                    context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                }.onFailure { cause ->
                    Log.w(TAG, "MediaStore refused $mimeType for $name: ${cause.message}")
                }.getOrNull()

                if (inserted != null) {
                    // Publish is all-or-nothing: the pending row is deleted
                    // and the staging part kept on any failure, so a retry
                    // still has the bytes and no invisible/truncated row
                    // is left for reconciliation to trip over. The part
                    // goes only once the row is actually published.
                    try {
                        val copiedBytes = context.contentResolver.openOutputStream(inserted)
                            ?.use { sink ->
                                partFile.inputStream().use { src -> src.copyTo(sink, 64 * 1024) }
                                    .also { sink.flush() }
                            }
                            ?: error("Could not open MediaStore stream for $name")
                        if (copiedBytes != partBytes) {
                            throw java.io.IOException(
                                "MediaStore copy of $name stopped at ${copiedBytes}B of ${partBytes}B",
                            )
                        }
                        val publishValues = ContentValues().apply {
                            put(MediaStore.Audio.Media.IS_PENDING, 0)
                            title?.let { put(MediaStore.Audio.Media.TITLE, it) }
                            artist?.let { put(MediaStore.Audio.Media.ARTIST, it) }
                            album?.let { put(MediaStore.Audio.Media.ALBUM, it) }
                            put(MediaStore.Audio.Media.IS_MUSIC, 1)
                        }
                        val updated = context.contentResolver.update(inserted, publishValues, null, null)
                        if (updated != 1) {
                            throw java.io.IOException(
                                "MediaStore publish of $name updated $updated rows",
                            )
                        }
                    } catch (err: Throwable) {
                        Log.w(TAG, "MediaStore publish failed for $name: ${err.message}")
                        runCatching { context.contentResolver.delete(inserted, null, null) }
                        throw err
                    }
                    partFile.delete()
                    File(partFile.path + RESUME_SIDECAR_SUFFIX).delete()
                    return inserted
                }
            }
            // No private-storage fallback. Music/UMtify is the only
            // destination; a download that cannot land there fails (and the
            // queue retries it) instead of silently becoming a hidden file
            // the Downloads count includes but the folder does not.
            throw java.io.IOException("Could not save $name to $RELATIVE_PATH")
        }

        private fun movePartToTarget(src: File, dest: File) {
            // renameTo would silently overwrite a same-named file that
            // appeared during the transfer — another track's download.
            if (dest.exists() && dest.length() > 0L) {
                throw java.io.IOException(
                    "$name already exists in $RELATIVE_PATH",
                )
            }
            dest.parentFile?.mkdirs()
            val expectedBytes = src.length()
            if (expectedBytes <= 0L) {
                throw java.io.IOException("Could not save $name to $RELATIVE_PATH: staging file is empty")
            }
            if (!src.renameTo(dest)) {
                // Cross-filesystem fallback: the part is deleted only once
                // the copy is verified whole; a short copy leaves the part
                // for a retry and no truncated file at the destination.
                val copiedBytes = src.inputStream().use { input ->
                    dest.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
                if (copiedBytes != expectedBytes || dest.length() != expectedBytes) {
                    dest.delete()
                    throw java.io.IOException(
                        "Copy of $name stopped at ${copiedBytes}B of ${expectedBytes}B",
                    )
                }
                src.delete()
            }
            if (dest.length() != expectedBytes) {
                throw java.io.IOException(
                    "Saved $name is ${dest.length()}B, expected ${expectedBytes}B",
                )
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
                File(partFile.path + RESUME_SIDECAR_SUFFIX).delete()
            }
        }
    }

    /**
     * Stages a download in a local `.part` file first (supporting HTTP Range resume and FLAC header
     * verification) before atomically publishing to public "Music/UMtify/" via [Pending.commit].
     *
     * The staging file is `name.<token>.part`, never just `name.part`: two
     * tracks that sanitise to the same filename (same artist and title,
     * different videoIds) download concurrently now, and a shared `.part`
     * means each deletes/truncates the other's bytes. [partToken] is the
     * caller's stable identity for the attempt series — the download queue
     * passes the videoId, so retries of one track still find (and, with
     * [reuseExistingPart], resume) their own partial, while no other track
     * can touch it. Callers with no series to resume (imports, migration)
     * pass nothing and get a fresh unique token per call, so concurrent
     * imports of one filename cannot collide either. [Pending] holds the
     * exact file, so commit/abort always act on the right partial.
     */
    fun begin(
        context: Context,
        name: String,
        mimeType: String,
        song: Song? = null,
        reuseExistingPart: Boolean = false,
        partToken: String? = null,
    ): Pending {
        val safeName = sanitiseFileName(name)
        val partName = "$safeName.${partSuffix(partToken)}.part"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val partDir = File(context.cacheDir, "dl_parts").apply { mkdirs() }
            val stagingPart = File(partDir, partName)
            if (!reuseExistingPart) {
                stagingPart.delete()
                File(stagingPart.path + RESUME_SIDECAR_SUFFIX).delete()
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
        val part = File(folder, partName)
        if (!reuseExistingPart) {
            part.delete()
            File(part.path + RESUME_SIDECAR_SUFFIX).delete()
        }
        return Pending(context, Uri.fromFile(target), safeName, mimeType, partFile = part, target = target, song = song)
    }

    /**
     * Delete the staging partial for [name]. Pass the same [partToken] the
     * [begin] call used; with no token this only clears the legacy
     * untokenised `name.part` older builds left behind.
     */
    fun discardPart(context: Context, name: String, partToken: String? = null) {
        val safeName = sanitiseFileName(name)
        val partName = if (partToken == null) {
            "$safeName.part"
        } else {
            "$safeName.${partSuffix(partToken)}.part"
        }
        File(File(context.cacheDir, "dl_parts"), partName).delete()
        File(File(context.cacheDir, "dl_parts"), partName + RESUME_SIDECAR_SUFFIX).delete()
        legacyFile(safeName).parentFile?.let {
            File(it, partName).delete()
            File(it, partName + RESUME_SIDECAR_SUFFIX).delete()
        }
    }

    private val partCounter = java.util.concurrent.atomic.AtomicLong(0)

    /**
     * A filesystem-safe, collision-resistant form of [partToken], or a fresh
     * unique token when the caller has none. The hash suffix keeps tokens
     * that sanitise to the same string (`a:b` vs `a_b`) apart, and is stable
     * across calls so a retry series resolves to the same partial.
     */
    private fun partSuffix(partToken: String?): String {
        val token = partToken?.takeIf { it.isNotBlank() }
            ?: return "u${System.currentTimeMillis().toString(36)}-${partCounter.incrementAndGet()}"
        val safe = token.replace(Regex("""[^A-Za-z0-9_-]"""), "_").take(48)
        return "$safe-${Integer.toHexString(token.hashCode())}"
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

    /**
     * The MIME type a file with this extension is filed under. Every
     * extension a download route can produce needs its own entry: falling
     * through to a wrong type (an MP3 or WAV filed as `audio/webm`, say)
     * is how MediaStore refuses the row or other players misread the file.
     */
    fun mimeForExtension(extension: String): String = when (extension.lowercase(Locale.ROOT).trim().trimStart('.')) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        "wav" -> "audio/x-wav"
        "aiff", "aif" -> "audio/aiff"
        "aac" -> "audio/aac"
        "webm" -> "audio/webm"
        "m4a", "mp4", "alac" -> "audio/mp4"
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
            val expectedBytes = source.length()
            val copiedBytes = pending.openStream().use { sink ->
                source.inputStream().use { it.copyTo(sink, 64 * 1024) }
            }
            if (copiedBytes != expectedBytes) {
                throw java.io.IOException("Import of $name stopped at ${copiedBytes}B of ${expectedBytes}B")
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
