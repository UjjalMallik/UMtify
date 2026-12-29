package com.music.bitchord.data

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Page id of the Offline Star playlist — a `local:` page, but playlist chrome. */
const val OFFLINE_STAR_BROWSE_ID = "local:star:offline"

private val YOUTUBE_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

/**
 * Whether this track is playing from a permanent on-device file — a
 * **Download** or a **Local Music** file — and may therefore be starred.
 *
 * The gate is the file the player actually opened, not the page the queue
 * came from: a downloaded track tapped in Search, Recents or Offline Star
 * itself still plays its download file (the queue builder injects the saved
 * URI), so it can be starred and un-starred from wherever it is heard.
 * Cached songs and online streams carry no [Song.localUri] at all — the
 * cache is temporary, so they never show the star — and a WebDAV/SMB row's
 * `localUri` is an http(s) stream URL, which is not a file on this device
 * either. Only `content://`, `file://` and raw paths count.
 */
fun Song.isOfflineStarEligible(): Boolean {
    val uri = localUri?.takeIf { it.isNotBlank() }
    if (uri != null) {
        return uri.startsWith("content://") || uri.startsWith("file://") || uri.startsWith("/")
    }
    // A MediaStore row whose URI was dropped on the way through playback can
    // still name its file by path; a cached/streamed row has neither.
    return localPath?.startsWith("/") == true
}

/**
 * One starred track, as it was when starred. The full snapshot is kept so
 * the playlist can still name (and re-match) the track after the file's URI
 * changes under it — a re-download, a MediaStore re-scan — while the
 * resolved playlist rows always come from the device's current copies.
 */
@Serializable
data class OfflineStarRecord(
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
    val folderUri: String? = null,
    val trackNumber: Int? = null,
    /** When the listener starred it; the playlist reads newest first. */
    val starredAt: Long = 0L,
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
        folderUri = folderUri,
        trackNumber = trackNumber,
    )

    companion object {
        /** Queue state (source, tier, entry id, set-video-id) is not identity. */
        fun from(song: Song, starredAt: Long): OfflineStarRecord = OfflineStarRecord(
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
            folderUri = song.folderUri,
            trackNumber = song.trackNumber,
            starredAt = starredAt,
        )
    }
}

/**
 * The pure rules behind Offline Star, kept out of the store so the
 * visibility, identity and playlist-resolution behaviour is unit-testable
 * without Android.
 */
object OfflineStarLogic {

    /**
     * Whether [record] is [song]: the same file by URI or path, the same
     * device row named from the other side (a local file's URI is its
     * `videoId` on one surface and its `localUri` on another), or the same
     * catalogue track — the last only against a permanent-file copy, so a
     * deleted download revives on re-download while a cached copy of the
     * same track never counts as the starred file.
     */
    fun matches(record: OfflineStarRecord, song: Song): Boolean {
        val recordUri = record.localUri?.takeIf { it.isNotBlank() }
        val songUri = song.localUri?.takeIf { it.isNotBlank() }
        if (recordUri != null && (recordUri == songUri || recordUri == song.videoId)) return true
        if (songUri != null && songUri == record.videoId) return true
        val recordPath = record.localPath?.takeIf { it.isNotBlank() }
        if (recordPath != null && recordPath == song.localPath) return true
        return song.isOfflineStarEligible() &&
            YOUTUBE_VIDEO_ID.matches(record.videoId) &&
            record.videoId == song.videoId
    }

    fun isStarred(records: List<OfflineStarRecord>, song: Song): Boolean =
        records.any { matches(it, song) }

    /**
     * Star [song], or un-star it if it already is. Starring is refused for
     * anything that is not a permanent on-device file (cached, streamed,
     * remote) — the player hides the button for those, and the store keeps
     * the same promise if asked anyway. Un-starring is always allowed, so a
     * record can be removed even after its file is gone.
     *
     * Returns the new list, newest-starred first.
     */
    fun toggle(
        records: List<OfflineStarRecord>,
        song: Song,
        now: Long,
    ): List<OfflineStarRecord> {
        // Removal matches by identity alone, without the permanent-file
        // requirement [matches] puts on catalogue ids: a record whose file
        // was deleted must still be removable. (Starring below keeps the
        // strict eligibility gate, and [isStarred] stays strict, so a
        // cached copy never shows as starred.)
        val existing = records.filter { record ->
            matches(record, song) ||
                (YOUTUBE_VIDEO_ID.matches(record.videoId) &&
                    record.videoId == song.videoId) ||
                record.localUri == song.videoId ||
                record.videoId == song.localUri
        }
        if (existing.isNotEmpty()) return records - existing.toSet()
        if (!song.isOfflineStarEligible()) return records
        return listOf(OfflineStarRecord.from(song, now)) + records
    }

    /**
     * The Offline Star playlist as it can be played right now: each record
     * resolved against the device's **Downloads and Local Music only** —
     * never the song cache — newest-starred first, each file once. A record
     * whose file was deleted is kept in the store (it revives if the track
     * is downloaded again) but is neither counted nor shown here.
     */
    fun resolve(
        records: List<OfflineStarRecord>,
        downloads: List<Song>,
        local: List<Song>,
    ): List<Song> {
        val pool = (downloads + local)
            .filter { it.isOfflineStarEligible() }
            .distinctBy { it.localUri ?: it.localPath ?: it.videoId }
        val resolved = ArrayList<Song>(records.size)
        val seen = HashSet<String>()
        for (record in records.sortedByDescending { it.starredAt }) {
            val song = pool.firstOrNull { matches(record, it) } ?: continue
            val key = song.localUri ?: song.localPath ?: song.videoId
            if (seen.add(key)) resolved.add(song)
        }
        return resolved
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(records: List<OfflineStarRecord>): String = json.encodeToString(records)

    fun decode(raw: String?): List<OfflineStarRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<OfflineStarRecord>>(raw) }
            .getOrDefault(emptyList())
    }
}

/**
 * Offline Star's persistence: device-scoped (signing out of YouTube must not
 * take the listener's starred files with it), one JSON list in its own
 * preferences file, published as a flow so the player, the offline hub and
 * the playlist page all read the same truth the moment a star is tapped.
 */
object OfflineStarStore {
    private const val PREF_NAME = "umtify_offline_star"
    private const val KEY_RECORDS = "records_json"

    private var prefs: SharedPreferences? = null

    private val _records = MutableStateFlow<List<OfflineStarRecord>>(emptyList())
    val records: StateFlow<List<OfflineStarRecord>> = _records.asStateFlow()

    private val loadDone = java.util.concurrent.CountDownLatch(1)
    @Volatile
    private var loadStarted = false

    fun init(context: Context) {
        if (loadStarted) return
        loadStarted = true
        val store = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs = store
        // Decode off the main thread; toggle/isStarred await it so an
        // early tap cannot erase stored stars (LocalPlaylistStore pattern).
        kotlin.concurrent.thread(
            name = "startup-offline-star",
            priority = Thread.NORM_PRIORITY - 1,
        ) {
            try {
                _records.value =
                    OfflineStarLogic.decode(store.getString(KEY_RECORDS, null))
            } finally {
                loadDone.countDown()
            }
        }
    }

    private fun awaitLoaded() {
        if (loadStarted) runCatching { loadDone.await() }
    }

    fun isStarred(song: Song): Boolean {
        awaitLoaded()
        return OfflineStarLogic.isStarred(_records.value, song)
    }

    /**
     * Flip [song]'s starred state and persist it immediately. Returns the
     * new state: true when the track joined Offline Star.
     */
    fun toggle(song: Song): Boolean {
        awaitLoaded()
        val before = _records.value
        val after = OfflineStarLogic.toggle(before, song, System.currentTimeMillis())
        if (after != before) {
            _records.value = after
            prefs?.edit()?.putString(KEY_RECORDS, OfflineStarLogic.encode(after))?.apply()
        }
        return OfflineStarLogic.isStarred(after, song)
    }
}
