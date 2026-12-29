package com.music.bitchord.playback

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A bounded queue snapshot for restoring playback after process death.
 *
 * Queue contents are serialized only when Media3 reports that the playlist
 * changed. The frequently changing index and position are stored separately as
 * primitives, so progress sampling never walks or serializes the song list.
 */
object LastPlayed {

    class Snapshot(val songs: List<Song>, val index: Int, val positionMs: Long)

    private lateinit var prefs: SharedPreferences

    /**
     * The high-frequency scalars (index/position) live in their own tiny file:
     * [SharedPreferences.apply] rewrites the whole XML, so sampling progress
     * into the queue-JSON file rewrote tens of KB every few seconds.
     */
    private lateinit var progressPrefs: SharedPreferences
    private val json = Json { ignoreUnknownKeys = true }

    fun init(context: Context) {
        val legacy = context.getSharedPreferences("bitchord_last_played", Context.MODE_PRIVATE)
        val newPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (newPrefs.all.isEmpty() && legacy.all.isNotEmpty()) {
            val editor = newPrefs.edit()
            legacy.all.forEach { (k, v) ->
                when (v) {
                    is String -> editor.putString(k, v)
                    is Long -> editor.putLong(k, v)
                    is Int -> editor.putInt(k, v)
                }
            }
            editor.apply()
        }
        prefs = newPrefs
        progressPrefs = context.getSharedPreferences(PROGRESS_PREFS_NAME, Context.MODE_PRIVATE)
        // One-time migration: scalars written beside the queue JSON by older
        // builds seed the progress file, so the restored index/position
        // survives the upgrade. The old keys are left in place (harmless,
        // and a downgrade still reads them); only new writes go to the
        // small file.
        if (progressPrefs.all.isEmpty() && (newPrefs.contains(KEY_INDEX) || newPrefs.contains(KEY_POSITION))) {
            progressPrefs.edit()
                .putInt(KEY_INDEX, newPrefs.getInt(KEY_INDEX, 0))
                .putLong(KEY_POSITION, newPrefs.getLong(KEY_POSITION, 0L))
                .apply()
        }
    }

    internal fun window(size: Int, index: Int): IntRange {
        if (size <= 0) return IntRange.EMPTY
        val safeIndex = index.coerceIn(0, size - 1)
        val start = (safeIndex - MAX_QUEUE_HISTORY).coerceAtLeast(0)
        return start until (safeIndex + 1 + KEEP_AHEAD).coerceAtMost(size)
    }

    /** Persist at most 25 previous entries, the current one, and 50 upcoming entries. */
    fun saveQueue(songs: List<Song>, index: Int) {
        if (songs.isEmpty()) {
            clear()
            return
        }
        val safeIndex = index.coerceIn(songs.indices)
        val bounds = window(songs.size, safeIndex)
        val stored = StoredQueue(
            tracks = songs.subList(bounds.first, bounds.last + 1).map { StoredTrack.from(it) },
        )
        val encoded = runCatching {
            json.encodeToString(StoredQueue.serializer(), stored)
        }.getOrNull() ?: return
        prefs.edit()
            .putString(KEY_QUEUE, encoded)
            .apply()
        progressPrefs.edit()
            .putInt(KEY_INDEX, safeIndex - bounds.first)
            .apply()
    }

    /**
     * Atomically replaces the restart snapshot and waits until it reaches disk.
     * Used at an explicit queue boundary, where restoring the queue from before
     * that boundary would be worse than the small cost of a synchronous write.
     */
    fun saveQueueImmediately(songs: List<Song>, index: Int, positionMs: Long) {
        if (songs.isEmpty()) {
            clearImmediately()
            return
        }
        val safeIndex = index.coerceIn(songs.indices)
        val bounds = window(songs.size, safeIndex)
        val stored = StoredQueue(
            tracks = songs.subList(bounds.first, bounds.last + 1).map { StoredTrack.from(it) },
        )
        val encoded = runCatching {
            json.encodeToString(StoredQueue.serializer(), stored)
        }.getOrNull() ?: return
        prefs.edit()
            .putString(KEY_QUEUE, encoded)
            .commit()
        progressPrefs.edit()
            .putInt(KEY_INDEX, safeIndex - bounds.first)
            .putLong(KEY_POSITION, positionMs.coerceAtLeast(0L))
            .commit()
    }

    /** Update only cheap scalar state; this performs no queue conversion or JSON work. */
    fun savePlaybackState(index: Int, positionMs: Long) {
        if (!prefs.contains(KEY_QUEUE)) return
        progressPrefs.edit()
            .putInt(KEY_INDEX, index.coerceAtLeast(0))
            .putLong(KEY_POSITION, positionMs.coerceAtLeast(0L))
            .apply()
    }

    fun load(): Snapshot? {
        // Typed reads under runCatching throughout: a prefs file written
        // by another build (or corrupted) can hold the wrong type under a
        // key, and getString/getInt/getLong then throw ClassCastException
        // instead of returning the default. A bad snapshot must read as
        // "no snapshot", never crash service start.
        val raw = runCatching { prefs.getString(KEY_QUEUE, null) }.getOrNull()
            ?: return null
        // Cap before decoding: saveQueue windows to at most
        // MAX_QUEUE_HISTORY + 1 + KEEP_AHEAD tracks, so anything vastly
        // larger is corrupt or foreign and not worth the decode.
        if (raw.length > MAX_STORED_QUEUE_CHARS) return null
        val stored = runCatching { json.decodeFromString<StoredQueue>(raw) }.getOrNull()
            ?: return null
        if (stored.tracks.isEmpty()) return null
        val index = runCatching {
            if (progressPrefs.contains(KEY_INDEX)) progressPrefs.getInt(KEY_INDEX, 0) else null
        }.getOrNull() ?: runCatching {
            if (prefs.contains(KEY_INDEX)) prefs.getInt(KEY_INDEX, 0) else null
        }.getOrNull() ?: stored.legacyIndex ?: 0
        val positionMs = runCatching {
            if (progressPrefs.contains(KEY_POSITION)) {
                progressPrefs.getLong(KEY_POSITION, 0L)
            } else {
                null
            }
        }.getOrNull() ?: runCatching {
            if (prefs.contains(KEY_POSITION)) prefs.getLong(KEY_POSITION, 0L) else null
        }.getOrNull() ?: stored.legacyPositionMs ?: 0L
        // Drop blank-id rows (unplayable, and they would shift the index)
        // and exact duplicates, keeping original positions so the stored
        // index can be re-mapped onto what survives. Dedupe keys on the
        // queue entry id when there is one, so a legitimately repeated
        // song (distinct entries) survives; entry-less repeats collapse
        // to their first occurrence.
        val seen = HashSet<String>()
        val cleaned = stored.tracks.withIndex().filter { (_, track) ->
            track.id.isNotBlank() &&
                seen.add(track.entryId?.takeIf { it.isNotBlank() } ?: track.id)
        }
        if (cleaned.isEmpty()) return null
        val safeStoredIndex = index.coerceIn(stored.tracks.indices)
        val cleanedIndex = cleaned.indexOfFirst { it.index == safeStoredIndex }
            .takeIf { it >= 0 }
            ?: cleaned.count { it.index < safeStoredIndex }.coerceIn(cleaned.indices)
        // Window around the current track exactly as saveQueue does, so
        // an oversized legacy/foreign snapshot is capped on load too.
        val bounds = window(cleaned.size, cleanedIndex)
        val windowed = cleaned.subList(bounds.first, bounds.last + 1)
        return Snapshot(
            songs = windowed.map { it.value.toSong() },
            index = cleanedIndex - bounds.first,
            positionMs = positionMs.coerceAtLeast(0L),
        )
    }

    fun clear() {
        prefs.edit().clear().apply()
        progressPrefs.edit().clear().apply()
    }

    /** Remove a stale queue before another one is installed. */
    fun clearImmediately() {
        prefs.edit().clear().commit()
        progressPrefs.edit().clear().commit()
    }

    @Serializable
    private data class StoredQueue(
        val tracks: List<StoredTrack>,
        /** Compatibility with queue snapshots written before scalar state was separated. */
        val index: Int? = null,
        /** Compatibility with queue snapshots written before scalar state was separated. */
        val positionMs: Long? = null,
    ) {
        val legacyIndex: Int? get() = index
        val legacyPositionMs: Long? get() = positionMs
    }

    @Serializable
    private data class StoredTrack(
        val id: String,
        val title: String,
        val artist: String,
        val artwork: String? = null,
        val auto: Boolean = false,
        val tier: String? = null,
        val entryId: String? = null,
        val local: String? = null,
        val path: String? = null,
        val duration: String? = null,
        val album: String? = null,
        val explicit: Boolean? = null,
        val video: Boolean = false,
        val radio: String? = null,
        val source: String? = null,
        val sourceType: String? = null,
        val sourceId: String? = null,
        val strict: Boolean = false,
    ) {
        fun toSong(): Song {
            val resolvedTier = when (tier) {
                "USER_QUEUE" -> com.music.bitchord.data.model.QueueTier.USER_QUEUE
                "CONTEXT" -> com.music.bitchord.data.model.QueueTier.CONTEXT
                "AUTOPLAY" -> com.music.bitchord.data.model.QueueTier.AUTOPLAY
                else -> if (auto) com.music.bitchord.data.model.QueueTier.AUTOPLAY else com.music.bitchord.data.model.QueueTier.CONTEXT
            }
            return Song(
                videoId = id,
                title = title,
                artist = artist,
                thumbnailUrl = artwork,
                durationText = duration,
                albumName = album,
                isExplicit = explicit,
                isVideo = video,
                queueTier = resolvedTier,
                strictQueueContext = strict,
                queueEntryId = entryId,
                radioName = radio,
                playbackSource = source,
                playbackSourceType = sourceType?.let {
                    runCatching { com.music.bitchord.data.model.PlaybackSourceType.valueOf(it) }.getOrNull()
                },
                playbackSourceId = sourceId,
                localUri = local,
                localPath = path,
            )
        }

        companion object {
            fun from(song: Song) = StoredTrack(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                artwork = song.thumbnailUrl,
                auto = song.fromAutoplay,
                tier = song.queueTier.name,
                entryId = song.queueEntryId,
                local = song.localUri,
                path = song.localPath,
                duration = song.durationText,
                album = song.albumName,
                explicit = song.isExplicit,
                video = song.isVideo,
                radio = song.radioName,
                source = song.playbackSource,
                sourceType = song.playbackSourceType?.name,
                sourceId = song.playbackSourceId,
                strict = song.strictQueueContext,
            )
        }
    }

    private const val KEEP_AHEAD = 50

    /** Generous ceiling for the stored queue JSON; see [load]. */
    private const val MAX_STORED_QUEUE_CHARS = 8_000_000
    private const val PREFS_NAME = "umtify_last_played"
    private const val PROGRESS_PREFS_NAME = "umtify_last_played_progress"
    private const val KEY_QUEUE = "queue"
    private const val KEY_INDEX = "index"
    private const val KEY_POSITION = "position"
}
