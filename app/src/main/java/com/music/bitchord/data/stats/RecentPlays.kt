package com.music.bitchord.data.stats

import android.content.Context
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

/**
 * The device's own chronological playback history, newest first.
 *
 * YouTube's account history is only available to signed-in listeners and can
 * lag a play by minutes, so the Home "Recents" shelf used to freeze or vanish
 * exactly when someone was not signed in. This store is written locally the
 * moment a track is played, which makes the shelf honest for guests, for local
 * files, and for the first seconds after a play.
 *
 * Records are upserted by [Song.videoId]: a track played again moves to the
 * front and replaces its old metadata rather than appearing twice. The file is
 * small (bounded to [MAX_ENTRIES]) and is written off the audio thread by a
 * process-scoped, non-cancellable writer, so a service teardown mid-write
 * cannot drop the entry.
 */
object RecentPlays {

    private const val FILE_NAME = "umtify_recent_plays.json"
    private const val MAX_ENTRIES = 100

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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var appContext: Context? = null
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
            loaded = true
            records = read(context)
            _songs.value = records.map { it.toSong() }
        }
    }

    /**
     * Adds or refreshes [song] at the head of the history. Metadata is taken
     * from the queue row, so a local file keeps its URI and can be played
     * straight from the Recents shelf.
     */
    fun markPlayed(song: Song) {
        if (song.videoId.isBlank()) return
        ensureLoaded()
        scope.launch {
            synchronized(lock) {
                val now = System.currentTimeMillis()
                val updated = ArrayList<Record>(records.size + 1)
                updated.add(Record.from(song, now))
                for (record in records) {
                    if (record.videoId != song.videoId) updated.add(record)
                    if (updated.size >= MAX_ENTRIES) break
                }
                records = updated
                _songs.value = records.map { it.toSong() }
                appContext?.let { persist(it) }
            }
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
        return runCatching {
            val file = File(context.filesDir, FILE_NAME)
            if (!file.exists()) return@runCatching emptyList()
            val text = file.readText()
            if (text.isBlank()) return@runCatching emptyList()
            json.decodeFromString<List<Record>>(text)
                .sortedByDescending { it.lastPlayedAt }
                .distinctBy { it.videoId }
                .take(MAX_ENTRIES)
        }.getOrDefault(emptyList())
    }

    private fun persist(context: Context) {
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            file.writeText(json.encodeToString(records))
        }
    }
}
