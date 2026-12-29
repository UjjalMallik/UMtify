package com.music.bitchord.data.spotify

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class LocalPlaylist(
    val id: String,
    val title: String,
    val songs: List<Song>,
) {
    val browseId: String get() = "local:playlist:$id"
}

object LocalPlaylistStore {
    private const val PREF_NAME = "umtify_local_playlists"
    private const val KEY_PLAYLISTS = "playlists_json"

    private lateinit var prefs: SharedPreferences

    private val _playlists = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    val playlists = _playlists.asStateFlow()

    /**
     * Single-threaded IO for load and persist: the playlists JSON carries
     * every song of every imported playlist, and parsing/encoding it used
     * to run on the caller's thread — init is called from AppSettings.init
     * on the main thread during Application.onCreate, and rename/delete
     * persist from the UI. One thread also keeps persists in call order,
     * so an older snapshot can never land after a newer one.
     */
    private val ioScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1),
    )

    /** Counted down once the initial load has published (or failed). */
    private val loadDone = java.util.concurrent.CountDownLatch(1)

    @Volatile
    private var loadStarted = false

    fun init(context: Context) {
        if (loadStarted) return
        loadStarted = true
        val appContext = context.applicationContext
        prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        ioScope.launch {
            try {
                val legacy = appContext.getSharedPreferences(
                    "bitchord_local_playlists",
                    Context.MODE_PRIVATE,
                )
                if (prefs.all.isEmpty() && legacy.all.isNotEmpty()) {
                    val editor = prefs.edit()
                    legacy.all.forEach { (k, v) ->
                        if (v is String) editor.putString(k, v)
                    }
                    editor.apply()
                }
                load()
            } finally {
                loadDone.countDown()
            }
        }
    }

    /**
     * Mutations wait for the initial load: computing an updated list from
     * the still-empty flow and persisting it would erase every stored
     * playlist, and the load publishing afterwards would clobber the
     * mutation. Mutations are user actions, so the wait is bounded by one
     * JSON parse that is normally long finished; reads ([getPlaylist],
     * the [playlists] flow) never wait — they simply see the list a beat
     * after startup, like every other deferred store.
     */
    private fun awaitLoaded() {
        if (!loadStarted) return
        runCatching { loadDone.await() }
    }

    private fun load() {
        if (!this::prefs.isInitialized) return
        val raw = prefs.getString(KEY_PLAYLISTS, null) ?: return
        runCatching {
            val list = mutableListOf<LocalPlaylist>()
            val jsonArray = JSONArray(raw)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val id = obj.getString("id")
                val title = obj.getString("title")
                val songsArray = obj.getJSONArray("songs")
                val songs = mutableListOf<Song>()
                for (j in 0 until songsArray.length()) {
                    val sObj = songsArray.getJSONObject(j)
                    val song = Song(
                        videoId = sObj.optString("videoId", ""),
                        title = sObj.optString("title", ""),
                        artist = sObj.optString("artist", ""),
                        thumbnailUrl = sObj.optString("thumbnailUrl", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        durationText = sObj.optString("durationText", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        artistId = sObj.optString("artistId", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        albumId = sObj.optString("albumId", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        albumName = sObj.optString("albumName", null).takeIf { !it.isNullOrBlank() && it != "null" },
                        isVideo = sObj.optBoolean("isVideo", false),
                    )
                    songs.add(song)
                }
                list.add(LocalPlaylist(id, title, songs))
            }
            _playlists.value = list
        }
    }

    fun savePlaylist(title: String, songs: List<Song>): LocalPlaylist {
        awaitLoaded()
        val id = "sp_local_" + System.currentTimeMillis()
        val playlist = LocalPlaylist(id = id, title = title, songs = songs)
        val updated = listOf(playlist) + _playlists.value.filterNot { it.id == id }
        _playlists.value = updated
        persist(updated)
        return playlist
    }

    fun upsertPlaylist(id: String, title: String, songs: List<Song>): LocalPlaylist {
        awaitLoaded()
        val cleanId = id.removePrefix("local:playlist:").removePrefix("VL")
        val playlist = LocalPlaylist(
            id = cleanId,
            title = title,
            songs = deduplicate(songs),
        )
        val updated = listOf(playlist) + _playlists.value.filterNot {
            it.id == cleanId || it.browseId == id
        }
        _playlists.value = updated
        persist(updated)
        return playlist
    }

    fun upsertPlaylistBatch(id: String, title: String, songs: List<Song>): LocalPlaylist {
        awaitLoaded()
        val cleanId = id.removePrefix("local:playlist:").removePrefix("VL")
        val existing = _playlists.value.firstOrNull {
            it.id == cleanId || it.browseId == id
        }
        val playlist = LocalPlaylist(
            id = cleanId,
            title = title,
            songs = deduplicate((existing?.songs.orEmpty() + songs)),
        )
        val updated = listOf(playlist) + _playlists.value.filterNot {
            it.id == cleanId || it.browseId == id
        }
        _playlists.value = updated
        persist(updated)
        return playlist
    }

    private fun deduplicate(songs: List<Song>): List<Song> {
        val seenIds = mutableSetOf<String>()
        val seenSignatures = mutableSetOf<String>()
        return songs.filter { song ->
            val id = song.videoId.trim()
            val signature = "${song.title.lowercase(Locale.ROOT).trim()}|" +
                song.artist.lowercase(Locale.ROOT).trim()
            val idUnique = id.isBlank() || seenIds.add(id)
            val signatureUnique = seenSignatures.add(signature)
            idUnique && signatureUnique
        }
    }

    /** Adds [songs] not already present; returns how many were added. */
    fun addSongs(id: String, songs: List<Song>): Int {
        awaitLoaded()
        val existing = getPlaylist(id) ?: return 0
        val present = existing.songs.mapTo(HashSet()) { it.videoId }
        val fresh = songs.filter { it.videoId.isNotBlank() && it.videoId !in present }
            .distinctBy { it.videoId }
        if (fresh.isEmpty()) return 0
        val updatedPlaylist = existing.copy(songs = existing.songs + fresh)
        val updated = _playlists.value.map {
            if (it.id == existing.id) updatedPlaylist else it
        }
        _playlists.value = updated
        persist(updated)
        return fresh.size
    }

    fun deletePlaylist(id: String) {
        awaitLoaded()
        val updated = _playlists.value.filterNot { it.id == id || it.browseId == id || it.id == id.removePrefix("local:playlist:") }
        _playlists.value = updated
        persist(updated)
    }

    fun renamePlaylist(id: String, newTitle: String) {
        awaitLoaded()
        val cleanId = id.removePrefix("local:playlist:").removePrefix("VL")
        val updated = _playlists.value.map {
            if (it.id == cleanId || it.id == id || it.browseId == id) {
                it.copy(title = newTitle)
            } else it
        }
        _playlists.value = updated
        persist(updated)
    }

    fun getPlaylist(id: String): LocalPlaylist? {
        val cleanId = id.removePrefix("local:playlist:").removePrefix("VL")
        return _playlists.value.firstOrNull { it.id == cleanId || it.id == id || it.browseId == id }
    }

    private fun persist(list: List<LocalPlaylist>) {
        if (!this::prefs.isInitialized) return
        // Encode + write on the single IO thread (see ioScope); the flow
        // was already updated synchronously by the caller, so the UI
        // never waits on this.
        ioScope.launch {
            runCatching {
                val jsonArray = JSONArray()
                for (playlist in list) {
                    val pObj = JSONObject()
                    pObj.put("id", playlist.id)
                    pObj.put("title", playlist.title)
                    val songsArray = JSONArray()
                    for (song in playlist.songs) {
                        val sObj = JSONObject()
                        sObj.put("videoId", song.videoId)
                        sObj.put("title", song.title)
                        sObj.put("artist", song.artist)
                        sObj.put("thumbnailUrl", song.thumbnailUrl)
                        sObj.put("durationText", song.durationText)
                        sObj.put("artistId", song.artistId)
                        sObj.put("albumId", song.albumId)
                        sObj.put("albumName", song.albumName)
                        sObj.put("isVideo", song.isVideo)
                        songsArray.put(sObj)
                    }
                    pObj.put("songs", songsArray)
                    jsonArray.put(pObj)
                }
                prefs.edit().putString(KEY_PLAYLISTS, jsonArray.toString()).apply()
            }
        }
    }
}
