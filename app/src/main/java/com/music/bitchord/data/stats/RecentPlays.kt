package com.music.bitchord.data.stats

import android.content.Context
import com.music.bitchord.CrashDiagnostics
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

/**
 * The device's own chronological playback history, newest first.
 *
 * YouTube's account history is only available to signed-in listeners and can
 * lag a play by minutes, so the Home "Recents" shelf used to freeze or vanish
 * exactly when someone was not signed in. This store is written locally the
 * moment a track is played, which makes the shelf honest for guests, for local
 * files, and for the first seconds after a play.
 *
 * ## Append, never replace
 *
 * A play is an *upsert*: an existing row for the same recording keeps its
 * place in the history, its metadata and its count, and only gains a newer
 * `lastPlayedAt` (and `playCount + 1`). The list is rebuilt from the previous
 * list with the played row moved to the head; it is never truncated to the
 * in-memory window before the write. That is what keeps older tracks below the
 * ones just played instead of the shelf collapsing to the last three songs.
 *
 * ## Survives an update
 *
 * The file lives in `filesDir`, which an APK install does not touch, and is
 * written atomically (temp file + rename) with the previous version kept as a
 * backup. A kill mid-write therefore leaves a readable history rather than a
 * truncated one, and an unreadable primary falls back to the backup instead of
 * starting from empty and overwriting what was there.
 */
object RecentPlays {

    private const val FILE_NAME = "umtify_recent_plays.json"
    private const val BACKUP_NAME = "umtify_recent_plays.json.bak"
    private const val TEMP_NAME = "umtify_recent_plays.json.tmp"

    /** How much history is kept on disk. Home only ever draws the newest slice. */
    private const val MAX_ENTRIES = 300

    @Serializable
    private data class Record(
        val videoId: String,
        val title: String,
        val artist: String,
        val thumbnailUrl: String? = null,
        val durationText: String? = null,
        val artistId: String? = null,
        val albumId: String? = null,
        val albumName: String? = null,
        val isVideo: Boolean = false,
        val localUri: String? = null,
        val localPath: String? = null,
        val sourceQuality: String? = null,
        val sourceHiRes: Boolean = false,
        val playbackSource: String? = null,
        val playbackSourceType: String? = null,
        val playbackSourceId: String? = null,
        val folderUri: String? = null,
        /** When this recording was first seen. Kept across upserts. */
        val firstPlayedAt: Long = 0L,
        /** How many times the device has played this recording. */
        val playCount: Int = 1,
        val lastPlayedAt: Long = 0L,
    ) {
        fun toSong(): Song = Song(
            videoId = videoId,
            title = title,
            artist = artist,
            thumbnailUrl = thumbnailUrl,
            durationText = durationText,
            artistId = artistId,
            albumId = albumId,
            albumName = albumName,
            isVideo = isVideo,
            isVideoOrigin = isVideo,
            localUri = localUri,
            localPath = localPath,
            sourceQuality = sourceQuality,
            sourceHiRes = sourceHiRes,
            playbackSource = playbackSource,
            playbackSourceType = playbackSourceType
                ?.let { runCatching { PlaybackSourceType.valueOf(it) }.getOrNull() },
            playbackSourceId = playbackSourceId,
            folderUri = folderUri,
        )

        /**
         * Identity used for upserts and de-duplication: the catalogue id when
         * there is one, otherwise the canonical title + primary artist. A local
         * file and its catalogue twin therefore collapse to one row.
         */
        fun canonicalKey(): String {
            val id = videoId.trim()
            if (id.isNotBlank() && !id.startsWith("local:")) return "id:$id"
            return "sig:${normalizeTitle(title)}|${normalizePrimaryArtist(artist)}"
        }

        companion object {
            fun from(song: Song, playedAt: Long): Record = Record(
                videoId = song.videoId,
                title = song.title,
                artist = song.artist,
                thumbnailUrl = song.thumbnailUrl,
                durationText = song.durationText,
                artistId = song.artistId,
                albumId = song.albumId,
                albumName = song.albumName,
                isVideo = song.isVideo,
                localUri = song.localUri,
                localPath = song.localPath,
                sourceQuality = song.sourceQuality,
                sourceHiRes = song.sourceHiRes,
                playbackSource = song.playbackSource,
                playbackSourceType = song.playbackSourceType?.name,
                playbackSourceId = song.playbackSourceId,
                folderUri = song.folderUri,
                firstPlayedAt = playedAt,
                playCount = 1,
                lastPlayedAt = playedAt,
            )
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    /**
     * Its own supervisor job rather than the playback service's scope: an
     * upsert belongs to the process, not to one service instance, and must
     * survive a service stop that lands between the play and the disk write.
     */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CrashDiagnostics.handler("RecentPlays"),
    )

    private var appContext: Context? = null
    @Volatile
    private var loaded = false
    private var records: List<Record> = emptyList()

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    fun init(context: Context) {
        appContext = context.applicationContext
        ensureLoaded()
    }

    private fun ensureLoaded() {
        val context = appContext ?: return
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            // Marked only after the read completes. Setting it first let a
            // second caller see "loaded" over an empty list and write that
            // empty list back, which is how a history could vanish on launch.
            records = read(context)
            loaded = true
            _songs.value = records.map { it.toSong() }
        }
    }

    /**
     * Adds or refreshes [song] at the head of the history.
     *
     * Metadata is taken from the queue row, so a local file keeps its URI and
     * can be played straight from the Recents shelf. An existing row is never
     * dropped to make room for the new one — it is moved, with its play count
     * incremented, and everything else keeps its order underneath.
     */
    fun markPlayed(song: Song) {
        if (song.videoId.isBlank() && song.title.isBlank()) return
        ensureLoaded()
        scope.launch {
            synchronized(lock) {
                val now = System.currentTimeMillis()
                val fresh = Record.from(song, now)
                val key = fresh.canonicalKey()
                val existing = records.firstOrNull { it.canonicalKey() == key }

                val merged = if (existing == null) {
                    fresh
                } else {
                    fresh.copy(
                        thumbnailUrl = fresh.thumbnailUrl ?: existing.thumbnailUrl,
                        durationText = fresh.durationText ?: existing.durationText,
                        artistId = fresh.artistId ?: existing.artistId,
                        albumId = fresh.albumId ?: existing.albumId,
                        albumName = fresh.albumName ?: existing.albumName,
                        localUri = fresh.localUri ?: existing.localUri,
                        localPath = fresh.localPath ?: existing.localPath,
                        sourceQuality = fresh.sourceQuality ?: existing.sourceQuality,
                        sourceHiRes = fresh.sourceHiRes || existing.sourceHiRes,
                        playbackSource = fresh.playbackSource ?: existing.playbackSource,
                        playbackSourceType = fresh.playbackSourceType ?: existing.playbackSourceType,
                        playbackSourceId = fresh.playbackSourceId ?: existing.playbackSourceId,
                        folderUri = fresh.folderUri ?: existing.folderUri,
                        firstPlayedAt = existing.firstPlayedAt.takeIf { it > 0L } ?: existing.lastPlayedAt,
                        playCount = existing.playCount + 1,
                    )
                }

                val updated = ArrayList<Record>(records.size + 1)
                updated.add(merged)
                for (record in records) {
                    if (record.canonicalKey() == key) continue
                    updated.add(record)
                    if (updated.size >= MAX_ENTRIES) break
                }
                records = updated
                _songs.value = records.map { it.toSong() }
                appContext?.let { persist(it) }
            }
        }
    }

    /**
     * The most-played tracks, for the "Listen again" shelf and the Auto Mix
     * queue. Ties fall back to the most recently played.
     */
    fun frequentSongs(limit: Int): List<Song> {
        ensureLoaded()
        if (limit <= 0) return emptyList()
        return synchronized(lock) {
            records
                .sortedWith(
                    compareByDescending<Record> { it.playCount }
                        .thenByDescending { it.lastPlayedAt },
                )
                .take(limit)
                .map { it.toSong() }
        }
    }

    /** The most recent [limit] track ids, for smart shuffle's recency weighting. */
    fun recentIds(limit: Int = 30): Set<String> {
        ensureLoaded()
        if (limit <= 0) return emptySet()
        return synchronized(lock) {
            records.take(limit).mapTo(HashSet()) { it.videoId }
        }
    }

    private fun read(context: Context): List<Record> {
        val primary = decode(File(context.filesDir, FILE_NAME))
        val decoded = primary ?: decode(File(context.filesDir, BACKUP_NAME)) ?: emptyList()
        if (decoded.isEmpty()) return emptyList()

        // Newest first, then fold duplicates that an older build stored under a
        // different id for the same recording. The counts are added rather than
        // one copy being kept, so nothing about the history is lost.
        val merged = LinkedHashMap<String, Record>()
        decoded.sortedByDescending { it.lastPlayedAt }.forEach { record ->
            val key = record.canonicalKey()
            val previous = merged[key]
            merged[key] = if (previous == null) {
                record
            } else {
                previous.copy(
                    playCount = previous.playCount + record.playCount,
                    firstPlayedAt = minOf(
                        previous.firstPlayedAt.takeIf { it > 0L } ?: previous.lastPlayedAt,
                        record.firstPlayedAt.takeIf { it > 0L } ?: record.lastPlayedAt,
                    ),
                )
            }
        }
        return merged.values.take(MAX_ENTRIES)
    }

    private fun decode(file: File): List<Record>? {
        if (!file.exists() || file.length() <= 0L) return null
        return runCatching {
            val decoded = json.decodeFromString<List<Record>>(file.readText())
            if (decoded.isEmpty()) null else decoded
        }.getOrNull()
    }

    /**
     * Writes the full history, aside and renamed.
     *
     * The previous file is copied to the backup first: if the rename lands on a
     * device that cannot replace an existing file, the delete + retry can still
     * fail, and the backup is what the next launch reads instead of no history
     * at all.
     */
    private fun persist(context: Context) {
        runCatching {
            val primary = File(context.filesDir, FILE_NAME)
            val backup = File(context.filesDir, BACKUP_NAME)
            val temporary = File(context.filesDir, TEMP_NAME)
            temporary.writeText(json.encodeToString(records))
            if (primary.exists()) {
                runCatching { primary.copyTo(backup, overwrite = true) }
            }
            if (!temporary.renameTo(primary)) {
                if (primary.delete() && temporary.renameTo(primary)) Unit else temporary.delete()
            }
        }
    }

}

/** Canonical title form used for de-duplication: case-folded, bracket-free. */
private fun normalizeTitle(title: String): String =
    title.lowercase(Locale.ROOT)
        .replace(Regex("""\s*[\[(][^\])]*[)\]]"""), "")
        .replace(Regex("""\s+"""), " ")
        .trim()

/** Canonical lead-artist form: first credit, case-folded, feature suffixes gone. */
private fun normalizePrimaryArtist(artist: String): String =
    artist.substringBefore(",")
        .substringBefore("&")
        .substringBefore(" x ")
        .substringBefore(" X ")
        .lowercase(Locale.ROOT)
        .replace(Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+.*$"""), "")
        .trim()
