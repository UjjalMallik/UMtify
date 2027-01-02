package com.music.bitchord.data.stats

import android.content.Context
import android.net.Uri
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.SearchHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The whole of what this app knows about you, as one JSON file you own.
 *
 * Two errands, and they are the same errand: moving to a new phone, and being
 * able to see what is being kept. Everything Replay counts lives only on this
 * device, which is the point of it — and the flip side of that is that a factory
 * reset takes it with no way back, so there has to be a way out.
 *
 * ## What is in it
 *
 * Every preference except credentials (see [AppSettings.exportPrefs]), and every
 * month of listening. Not the audio cache, the downloads or the artwork: those
 * are megabytes that re-fetch themselves, and a backup that is mostly cache is
 * one nobody keeps.
 *
 * ## Typed values rather than a JSON object
 *
 * Preferences come off Android as `Map<String, Any?>` and go back the same way,
 * where the *type* decides which `put` is called. Written as plain JSON, `0.5`
 * comes back a Double and lands in a Float preference as a class-cast crash the
 * first time it is read — weeks later, in a settings screen, with nothing
 * pointing at the import. So each value carries its type and is parsed back into
 * exactly the type it left as, and anything unrecognised is skipped rather than
 * guessed at.
 */
object Backup {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** A suggested filename, dated so successive exports don't collide. */
    fun suggestedName(): String =
        "umtify-backup-${DateTimeFormatter.ofPattern("yyyy-MM-dd").format(
            Instant.now().atZone(ZoneId.systemDefault()),
        )}.json"

    /**
     * Writes a backup to [target], a document the user picked.
     *
     * Through the content resolver rather than a [java.io.File] because the
     * destination is wherever they chose — Drive, a USB stick, a folder this app
     * has no path to and no permission for. The picker grants access to that one
     * document and nothing else, which is the correct amount.
     */
    suspend fun exportTo(context: Context, target: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val buckets = ListeningStats.exportAll()
            val file = BackupFile(
                versionName = BuildConfig.VERSION_NAME,
                exportedAt = Instant.now().toString(),
                settings = AppSettings.exportPrefs().mapNotNull { (key, value) ->
                    PrefValue.of(value)?.let { key to it }
                }.toMap(),
                listening = buckets,
            )
            // Fully encoded (and size-checked) before the target is
            // touched: "wt" truncates first, so an encode failure
            // used to destroy the previous backup at that document.
            val bytes = json.encodeToString(BackupFile.serializer(), file)
                .toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_BACKUP_BYTES) { "Backup is too large" }
            writeDocument(context, target, bytes)
            buckets.size
        }
    }

    /**
     * Reads [source] and replaces this device's settings and listening with it.
     *
     * Validated before anything is written: a file that isn't one of ours, or is
     * from a schema this build can't read, is refused whole. A half-applied
     * import is worse than a refused one — it leaves settings from two devices
     * mixed together with nothing to say which came from where.
     */
    suspend fun importFrom(context: Context, source: Uri): Result<Summary> = withContext(Dispatchers.IO) {
        runCatching {
            // Bounded read: readBytes() on a user-picked document is
            // an OOM waiting for a large enough file.
            val bytes = context.contentResolver.openInputStream(source)
                ?.use { readBounded(it, MAX_BACKUP_BYTES) }
                ?: error("Couldn't open that file")
            val file = runCatching {
                json.decodeFromString(
                    BackupFile.serializer(), bytes.decodeToString(),
                )
            }.getOrElse { error("That doesn't look like a UMtify backup") }
            validate(file)?.let { error(it) }

            // Snapshot both halves first; any failure after the first
            // write rolls both back, so an import is never half in.
            val previousListening = ListeningStats.exportAll()
            val previousSettings = AppSettings.exportPrefs()
            try {
                ListeningStats.importAll(file.listening)
                val committed = AppSettings.importPrefs(
                    file.settings.mapValues { it.value.decoded() },
                )
                check(committed) { "Couldn't write the imported settings" }
            } catch (failure: Throwable) {
                runCatching {
                    val previousMonths = previousListening.map { it.month }.toSet()
                    ListeningStats.deleteMonths(
                        file.listening.map { it.month }
                            .filter { it !in previousMonths },
                    )
                    ListeningStats.importAll(previousListening)
                }
                runCatching { AppSettings.importPrefs(previousSettings) }
                throw failure
            }
            // Shares AppSettings' preference file, so it has already been
            // overwritten by the line above — it just doesn't know yet.
            SearchHistory.reload()
            Summary(
                months = file.listening.size,
                settings = file.settings.size,
                from = file.versionName,
                at = file.exportedAt,
            )
        }
    }

    /** At most [maxBytes] from [input]; one byte more is an error. */
    internal fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= maxBytes) { "That backup is too large" }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * Write [bytes] to a picked document without truncating it
     * first where the provider allows random access: overwrite in
     * place, then truncate to the new length. Providers that refuse
     * "rw" fall back to truncate-and-write of the already-encoded
     * bytes.
     */
    private fun writeDocument(context: Context, target: Uri, bytes: ByteArray) {
        val descriptor = runCatching {
            context.contentResolver.openFileDescriptor(target, "rw")
        }.getOrNull()
        if (descriptor != null) {
            descriptor.use { pfd ->
                java.io.FileOutputStream(pfd.fileDescriptor).use { stream ->
                    stream.write(bytes)
                    stream.flush()
                    stream.channel.truncate(bytes.size.toLong())
                    stream.channel.force(true)
                }
            }
            return
        }
        context.contentResolver.openOutputStream(target, "wt")
            ?.use { it.write(bytes) }
            ?: error("Couldn't open that file for writing")
    }

    /**
     * Whole-file validation before anything is written, including
     * bounds a hostile/corrupt file could otherwise use to exhaust
     * memory or the preference file. Returns an error or null.
     */
    internal fun validate(file: BackupFile): String? {
        if (file.app != APP_TAG && file.app != "bitchord") {
            return "That backup is from another app"
        }
        if (file.version > SCHEMA_VERSION) {
            return "That backup was written by a newer version of UMtify"
        }
        if (file.version < 0) return "That doesn't look like a UMtify backup"
        if (file.settings.size > MAX_SETTINGS) return "That backup is too large"
        if (file.listening.size > MAX_MONTHS) return "That backup is too large"
        for ((key, value) in file.settings) {
            if (key.isBlank() || key.length > MAX_KEY_CHARS) {
                return "That doesn't look like a UMtify backup"
            }
            if ((value.value?.length ?: 0) > MAX_VALUE_CHARS ||
                value.values.size > MAX_SET_VALUES ||
                value.values.any { it.length > MAX_VALUE_CHARS }
            ) {
                return "That backup is too large"
            }
        }
        for (bucket in file.listening) {
            if (bucket.tracks.size > MAX_BUCKET_ENTRIES ||
                bucket.artists.size > MAX_BUCKET_ENTRIES ||
                bucket.albums.size > MAX_BUCKET_ENTRIES ||
                bucket.hours.size > 24 ||
                bucket.days.size > 31
            ) {
                return "That backup is too large"
            }
        }
        return null
    }

    // Generous against real backups (36 kept months, each bucket
    // capped well under 100KB, a few hundred preferences) and far
    // below anything that can exhaust memory by being read.
    internal const val MAX_BACKUP_BYTES = 16 * 1024 * 1024
    private const val MAX_SETTINGS = 5_000
    private const val MAX_MONTHS = 120
    private const val MAX_BUCKET_ENTRIES = 5_000
    private const val MAX_KEY_CHARS = 256
    private const val MAX_VALUE_CHARS = 256 * 1024
    private const val MAX_SET_VALUES = 5_000

    /** What an import turned out to contain, for the line shown afterwards. */
    data class Summary(
        val months: Int,
        val settings: Int,
        val from: String,
        val at: String,
    )

    private const val APP_TAG = "umtify"

    /**
     * Bump when the shape below stops being readable by an older build. A file
     * from a *newer* schema is refused rather than partially read; one from an
     * older schema is read as-is, since every field has a default.
     */
    private const val SCHEMA_VERSION = 1

    @Serializable
    data class BackupFile(
        val app: String = APP_TAG,
        val version: Int = SCHEMA_VERSION,
        /** Which build wrote it — for the reader, not for any logic here. */
        val versionName: String = "",
        val exportedAt: String = "",
        val settings: Map<String, PrefValue> = emptyMap(),
        val listening: List<StoredBucket> = emptyList(),
    )

    /** One preference, with the type it has to be restored as. */
    @Serializable
    data class PrefValue(
        val type: String,
        val value: String? = null,
        val values: List<String> = emptyList(),
    ) {
        fun decoded(): Any? = when (type) {
            BOOLEAN -> value?.toBooleanStrictOrNull()
            INT -> value?.toIntOrNull()
            LONG -> value?.toLongOrNull()
            // "NaN"/"Infinity" parse as floats; neither is a setting.
            FLOAT -> value?.toFloatOrNull()?.takeIf { it.isFinite() }
            STRING -> value
            STRING_SET -> values.toSet()
            else -> null
        }

        companion object {
            /**
             * Numbers go out as strings on purpose. JSON has one number type and
             * every parser picks its own Kotlin type back off it, which is
             * exactly the ambiguity this whole class exists to remove.
             */
            fun of(value: Any?): PrefValue? = when (value) {
                is Boolean -> PrefValue(BOOLEAN, value.toString())
                is Int -> PrefValue(INT, value.toString())
                is Long -> PrefValue(LONG, value.toString())
                is Float -> PrefValue(FLOAT, value.toString())
                is String -> PrefValue(STRING, value)
                is Set<*> -> PrefValue(STRING_SET, values = value.filterIsInstance<String>())
                else -> null
            }

            private const val BOOLEAN = "bool"
            private const val INT = "int"
            private const val LONG = "long"
            private const val FLOAT = "float"
            private const val STRING = "string"
            private const val STRING_SET = "stringSet"
        }
    }
}
