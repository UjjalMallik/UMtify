package com.music.bitchord.download

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.music.bitchord.data.DebugLog as Log
import androidx.core.content.ContextCompat
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.LosslessAudioProvider
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.StreamChoice
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.extensions.DashFlacRemux
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.TrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.OutputStream
import java.io.File
import java.util.Locale

/** Where a track is between "not on this device" and "on it". */
sealed interface DownloadState {

    /** Accepted, waiting for the one in front of it. */
    data object Queued : DownloadState

    /** [fraction] is 0f until the length is known, which is the first thing asked for. */
    data class Running(val fraction: Float) : DownloadState

    data class Failed(
        val reason: String,
        val failedFormatIds: Set<String> = emptySet(),
    ) : DownloadState
}

/**
 * The download queue, and the record of what came out of it.
 *
 * Split deliberately into two pieces of state that look similar and behave
 * nothing alike:
 *
 *  - [active] is what is happening now — queued, running, just failed. It lives
 *    in memory, is driven by [DownloadService], and is empty on a cold start
 *    because a download interrupted by the process dying did not happen.
 *  - [saved] is what exists on disk, keyed by videoId and remembered across
 *    launches. It is the only way the app can answer "do I already have this?"
 *    without a media-store query per row, and the only way it knows *which*
 *    file a track corresponds to when asked to delete it.
 *
 * [saved] is a claim about a folder this app does not own. The user is expected
 * to manage Downloads with a file manager, so an entry here can outlive the
 * file it names — which is why every read of it goes through [savedUri], and
 * why that verifies before it answers.
 */
object Downloads {

    private const val TAG = "BitChord"
    private const val KEY_SAVED_METADATA = "downloaded_tracks_metadata"
    private const val KEY_SAVED_COLLECTIONS = "downloaded_collections"

    /**
     * The downloads registry lives in its own preference file, not in
     * `umtify_settings`: the three JSON maps below are by far the largest
     * values either file holds, and sharing a file meant every settings
     * read/write paid to load and rewrite them too (and the reverse).
     * Same keys as before, so migration is a copy, not a conversion.
     * See [openPrefs] for how existing installs are moved over.
     */
    private const val PREFS_NAME = "umtify_downloads"
    private const val CORRUPT_BACKUP_SUFFIX = "_corrupt_backup"
    private const val LEGACY_SETTINGS_PREFS = "umtify_settings"
    private const val LEGACY_BITCHORD_PREFS = "bitchord_settings"

    private lateinit var prefs: SharedPreferences
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), String.serializer())
    private val metadataSerializer = MapSerializer(String.serializer(), SavedSongMetadata.serializer())
    private val collectionSerializer = MapSerializer(String.serializer(), SavedCollection.serializer())

    private val _active = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val active: StateFlow<Map<String, DownloadState>> = _active.asStateFlow()

    private val chosenFormatForTrack = java.util.concurrent.ConcurrentHashMap<String, DownloadFormatOption>()
    private val failedFormatsForTrack = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    fun failedFormatIdsFor(videoId: String): Set<String> = failedFormatsForTrack[videoId] ?: emptySet()

    /**
     * Ids asked for as part of a release's own download tap, by the browseId
     * that was tapped.
     *
     * [active] is one flat map for the whole app — a track queued from one
     * release is still the same row if it happens to sit in another release
     * too, and correctly so. But that means a release page can't tell "one of
     * my tracks is queued" apart from "one of my tracks is queued *because I
     * was asked for*" just by scanning [active] for its own ids: two releases
     * that happen to share a track would both read as downloading the moment
     * either one is. This is what lets a release's header ask the narrower
     * question instead — never pruned explicitly, since a stale id here is
     * harmless once it drops out of [active].
     */
    private val _requested = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val requested: StateFlow<Map<String, Set<String>>> = _requested.asStateFlow()

    /** Record that [videoIds] were asked for as [browseId]'s own release. */
    fun markRequested(browseId: String, videoIds: Collection<String>) {
        if (videoIds.isEmpty()) return
        _requested.update { it + (browseId to (it[browseId].orEmpty() + videoIds)) }
    }

    private val _saved = MutableStateFlow<Map<String, String>>(emptyMap())

    /** videoId to the uri of the file saved for it. */
    val saved: StateFlow<Map<String, String>> = _saved.asStateFlow()

    private val _savedMetadata = MutableStateFlow<Map<String, SavedSongMetadata>>(emptyMap())

    private val _collections = MutableStateFlow<Map<String, SavedCollection>>(emptyMap())

    /**
     * The releases that were downloaded *as* releases, by the id they were asked
     * for under.
     *
     * Read by the Downloads page so a batch download reads back as the thing
     * that was tapped. Exposed rather than kept private because the page is a
     * snapshot and has to be retaken when this changes — see
     * [collectionsAmong], which is what turns it into something drawable.
     */
    val collections: StateFlow<Map<String, SavedCollection>> = _collections.asStateFlow()

    /**
     * Downloads adopted into an empty registry by the last
     * reconciliation — the flavor-switch / reinstall recovery. Held
     * until the offline page's notice is dismissed, so a refresh does
     * not make the explanation vanish before it is read.
     */
    @Volatile
    var recoveryAdoptedCount: Int = 0
        private set

    fun dismissRecoveryNotice() {
        recoveryAdoptedCount = 0
    }

    /** Waiting, in the order asked for. Guarded by [lock]. */
    private val pending = LinkedHashMap<String, Song>()

    private val lock = Any()

    /**
     * The tracks taken off the queue and not yet finished, to the job fetching
     * each — null in the gap between a worker claiming a track and its job
     * existing.
     *
     * A map rather than the single slot this used to be, because several
     * downloads run at once now. That plurality is the only reason it is here:
     * [cancel] has to find *this* track's job among several, and a worker
     * claiming the next track must not be able to step on another worker's.
     * Guarded by [lock].
     */
    private val running = LinkedHashMap<String, Job?>()

    /**
     * Opens [PREFS_NAME], migrating the registry out of the settings file
     * on installs that predate the split.
     *
     * Per key, the new file wins when it has a value; otherwise the value
     * is taken from `umtify_settings`, or from the pre-rename
     * `bitchord_settings` if this runs before AppSettings has folded that
     * file into the new settings one. Migrated values are written to the
     * new file with a synchronous commit, and the settings-file copies are
     * removed only after that commit succeeds — a failed commit or a
     * process death in between leaves the legacy copies in place, and the
     * next launch simply fills the still-missing keys from them again.
     * Nothing is deleted from `bitchord_settings`: AppSettings owns that
     * file's migration and may still need it whole.
     *
     * Backup compatibility: AppSettings keeps these three keys in its
     * DEVICE_LOCAL set, so they were never exported and an old backup
     * carrying them has them filtered out on import; an import's
     * clear-and-rewrite of `umtify_settings` no longer touches the
     * registry at all, which is exactly the device-local behaviour the
     * DEVICE_LOCAL entry existed to protect.
     *
     * @return the raw JSON per key, already merged across the files.
     */
    private fun openPrefs(context: Context): Map<String, String?> {
        val downloadsPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = downloadsPrefs
        val legacySettings =
            context.getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
        val legacyBitchord =
            context.getSharedPreferences(LEGACY_BITCHORD_PREFS, Context.MODE_PRIVATE)
        fun stored(file: SharedPreferences, key: String): String? =
            runCatching { file.getString(key, null) }.getOrNull()
        val keys = listOf(KEY_SAVED, KEY_SAVED_METADATA, KEY_SAVED_COLLECTIONS)
        val raw = HashMap<String, String?>()
        val toMigrate = HashMap<String, String>()
        for (key in keys) {
            val current = stored(downloadsPrefs, key)
            if (current != null) {
                raw[key] = current
            } else {
                val legacy = stored(legacySettings, key) ?: stored(legacyBitchord, key)
                raw[key] = legacy
                if (legacy != null) toMigrate[key] = legacy
            }
        }
        if (toMigrate.isNotEmpty()) {
            val editor = downloadsPrefs.edit()
            toMigrate.forEach { (key, value) -> editor.putString(key, value) }
            if (!editor.commit()) {
                Log.w(TAG, "downloads prefs migration commit failed; legacy copies kept")
            }
        }
        // Drop each settings-file copy once the new file verifiably holds
        // that key, so settings stops carrying the registry. Checked per
        // key on every launch rather than only right after migrating: an
        // apply() lost to process death is retried next time, and a key
        // whose migration commit failed keeps its legacy copy as the
        // fallback the merge above reads from.
        val cleanup = legacySettings.edit()
        var removedAny = false
        for (key in keys) {
            if (legacySettings.contains(key) && stored(downloadsPrefs, key) != null) {
                cleanup.remove(key)
                removedAny = true
            }
        }
        if (removedAny) cleanup.apply()
        return raw
    }

    fun init(context: Context) {
        rememberLocalFileRoots(context)
        val raw = openPrefs(context)
        // A value that fails to decode is backed up verbatim before
        // anything can overwrite it. Treating it as empty and then
        // persisting that empty map (the cleaned write below, or the
        // next record()) turned one corrupt read into permanent loss
        // of the whole registry; the backup keeps recovery possible.
        fun <T> decodeRegistry(key: String, decode: (String) -> T, empty: T): T {
            val value = raw[key] ?: return empty
            val result = runCatching { decode(value) }
            if (DownloadReconciliation.shouldBackupCorruptRegistry(
                    value, result.isSuccess,
                )
            ) {
                Log.w(TAG, "downloads registry $key failed to decode; backing it up")
                prefs.edit().putString(key + CORRUPT_BACKUP_SUFFIX, value).apply()
            }
            return result.getOrDefault(empty)
        }
        val rawSaved = decodeRegistry(KEY_SAVED, { json.decodeFromString(serializer, it) }, emptyMap())
        val rawMeta = decodeRegistry(
            KEY_SAVED_METADATA,
            { json.decodeFromString(metadataSerializer, it) },
            emptyMap(),
        )
        val rawCollections = decodeRegistry(
            KEY_SAVED_COLLECTIONS,
            { json.decodeFromString(collectionSerializer, it) },
            emptyMap(),
        )

        val cleanedMeta = deduplicateMetadataEntries(rawMeta)
        val validUris = cleanedMeta.values.map { it.uri }.toSet()
        val cleanedSaved = rawSaved.filter { (_, uri) -> uri in validUris }

        _saved.value = cleanedSaved
        _savedMetadata.value = cleanedMeta
        // Auto playlists (Liked Music and friends) never become a downloaded
        // collection card — purge any record an earlier build wrote, so the
        // "Liked Music (Auto playlist)" card leaves Library's On Device
        // shelf and the Offline Albums segment for good. The tracks
        // themselves stay flat in Music/UMtify, untouched.
        val cleanedCollections = rawCollections.filterValues { record ->
            !isAutoPlaylistCollection(record.id, record.title, record.subtitle)
        }
        _collections.value = cleanedCollections

        if (cleanedMeta.size != rawMeta.size || cleanedSaved.size != rawSaved.size ||
            cleanedCollections.size != rawCollections.size
        ) {
            prefs.edit()
                .putString(KEY_SAVED, json.encodeToString(serializer, cleanedSaved))
                .putString(KEY_SAVED_METADATA, json.encodeToString(metadataSerializer, cleanedMeta))
                .putString(
                    KEY_SAVED_COLLECTIONS,
                    json.encodeToString(collectionSerializer, cleanedCollections),
                )
                .apply()
        }

        // Startup reconciliation: prune ghosts and migrate anything recorded
        // outside Music/UMtify before the Library badge is first read, so the
        // count starts out matching the folder. Async — first frame does not
        // wait on a folder scan; the saved flows update when it lands.
        val appContext = context.applicationContext
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            runCatching { reconcileIfStale(appContext, force = true) }
                .onFailure { Log.w(TAG, "startup reconciliation failed: ${it.message}") }
        }
    }

    // ---- Asking -------------------------------------------------------------

    /**
     * Queue [song], and make sure something is draining the queue.
     *
     * A track already saved, queued or running is left alone rather than
     * doubled — the menu row shows which of those it is, but a second tap
     * before the sheet updates should still be a no-op.
     *
     * The Wi-Fi-only check is here rather than only at the tap because this is
     * the one door into the queue, and a setting that can be bypassed by a
     * caller that forgot about it is not a setting. Callers that can say
     * something better than a failed row — a single toast for a whole album, say
     * — check [AppSettings.downloadsAllowedNow] themselves first; this is what
     * catches the rest.
     *
     * @param from what release this track was asked for as part of, when it was
     *   one of many. Carried no further than [DownloadSession], which is the
     *   only thing that has to say *why* forty tracks are in the queue.
     */
    fun enqueue(
        context: Context,
        song: Song,
        from: String? = null,
        formatOption: DownloadFormatOption? = null,
    ) {
        val id = song.videoId
        if (formatOption != null) {
            chosenFormatForTrack[id] = formatOption
        }
        val isCached = AudioCache.isSongFullyCached(id)
        if (!AppSettings.downloadsAllowedNow && !isCached) {
            // Distinct from the duplicate-tap no-op below: nothing is in flight
            // here to leave alone, and a refusal nobody is told about reads as a
            // dead button. A download already queued or running started on a
            // connection that allowed it and is none of this check's business.
            val inFlight = _active.value[id]
            if (inFlight !is DownloadState.Queued && inFlight !is DownloadState.Running) {
                DownloadSession.queued(song, from)
                fail(id, WIFI_ONLY_REFUSAL)
            }
            return
        }
        synchronized(lock) {
            if (id in pending || id in running) return
            pending[id] = song
        }
        _active.update { it + (id to DownloadState.Queued) }
        DownloadSession.queued(song, from)

        val app = context.applicationContext
        runCatching {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        }.onFailure {
            // Refused only when the app has no window and no exemption, which
            // means the queue has nothing to drain it and would sit there
            // looking accepted forever.
            Log.w(TAG, "could not start the download service: ${it.message}")
            synchronized(lock) { pending.remove(id) }
            fail(id, "Downloads can't start right now")
        }
    }

    /**
     * Drop [videoId] from the queue, or stop it if it is one of the ones
     * running.
     *
     * Dropping it from [running] is what makes this safe in the gap between a
     * track being dequeued and its job existing: a cancel landing in that
     * window finds no job to stop, but [onRunning] then finds the id it was
     * told to run is no longer wanted, and stops it on arrival.
     */
    fun cancel(videoId: String) {
        val job = synchronized(lock) {
            pending.remove(videoId)
            if (videoId !in running) return@synchronized null
            running.remove(videoId)
        }
        job?.cancel()
        clear(videoId)
        // A download the user called off is not something they need reminding to
        // check on, so it leaves the manager rather than sitting in it as a
        // permanent "cancelled" row.
        DownloadSession.forget(videoId)
    }

    // ---- The record ---------------------------------------------------------

    /**
     * The file saved for [videoId], or null — pruning the record if the file
     * has been deleted from under it.
     *
     * Touches the filesystem, so call it off the main thread.
     */
    suspend fun savedUri(context: Context, videoId: String): Uri? = withContext(Dispatchers.IO) {
        val recorded = _saved.value[videoId] ?: return@withContext null
        val uri = recorded.toUri()
        when (DownloadStore.presence(context, uri)) {
            DownloadReconciliation.Presence.EXISTS -> uri
            DownloadReconciliation.Presence.GONE -> {
                Log.d(TAG, "$videoId was downloaded but the file is gone; forgetting it")
                forget(videoId)
                null
            }
            // Unreadable is not gone: keep the record for when the
            // permission arrives, answer as not playable for now.
            DownloadReconciliation.Presence.UNREADABLE -> null
        }
    }

    /**
     * True when [uriString] names a `file://` path that is not there.
     *
     * Deliberately answers only for `file://`, and deliberately cheaply: this is
     * called from [Song.toMediaItem], which runs on the main thread once per
     * item for a whole queue. A `stat` is a few microseconds and safe at that
     * rate; the `openFileDescriptor` a `content://` uri would need is a binder
     * round trip, and three hundred of those while building a queue is a frame
     * budget gone. Stale `content://` records are left to
     * [PlaybackService.recoverFrom], which catches every scheme at the moment a
     * read actually fails and costs nothing until then.
     *
     * False for anything unparseable, which keeps "I could not tell" out of the
     * "the file is missing" answer — the caller drops a uri on a true here.
     */
    fun isMissingLocalFile(uriString: String): Boolean {
        if (!uriString.startsWith("file://")) return false
        val path = runCatching { uriString.toUri().path }.getOrNull() ?: return false
        return !File(path).exists()
    }

    /**
     * As [savedUri], but synchronous and without a [Context] parameter — for
     * [Song.toMediaItem], which builds a [MediaItem] on whatever thread that
     * happens to run on and has neither a suspend context nor a [Context] in
     * hand to reach [DownloadStore.exists] with.
     *
     * Without this, a record surviving the file it names — deleted by a file
     * manager, or a folder wiped out from under the app — sent the player a
     * `file://` uri to a path that is simply not there. Nothing downstream
     * checks that either: [AudioCache.playbackFactory] hands `file://` and
     * `content://` uris straight to [androidx.media3.datasource.FileDataSource],
     * which fails with `ERROR_CODE_IO_FILE_NOT_FOUND` — retried a handful of
     * times and then given up on, so the track just refuses to play, with
     * nothing to say why.
     *
     * Prunes the record on the way past, the same as [savedUri]: a claim that
     * has just been shown to be false is not worth keeping to be shown false
     * again on the next play.
     */
    fun verifiedSavedUri(videoId: String): String? {
        val recorded = _saved.value[videoId] ?: return null
        if (!isMissingLocalFile(recorded)) return recorded
        Log.d(TAG, "$videoId was downloaded but the file is gone; forgetting it")
        forget(videoId)
        return null
    }

    /**
     * Delete the file saved for [videoId] and forget it — every id filed
     * under that file, not just this one, or the alias keeps the badge and
     * the menus claiming a download that is gone.
     *
     * The record is only forgotten when the file is actually deleted or was
     * already missing. Forgetting unconditionally (the old behaviour) left
     * the file in Music/UMtify for the next reconciliation to re-adopt, so
     * delete appeared to undo itself.
     */
    suspend fun delete(context: Context, videoId: String): Boolean = withContext(Dispatchers.IO) {
        val uriString = _saved.value[videoId] ?: return@withContext false
        val uri = uriString.toUri()
        val deleted = DownloadStore.delete(context, uri) ||
            DownloadStore.presence(context, uri) == DownloadReconciliation.Presence.GONE
        if (deleted) forgetUri(uriString)
        deleted
    }

    /** Forget every id recorded against [uriString]. */
    fun forgetUri(uriString: String) {
        val ids = _saved.value.filterValues { it == uriString }.keys +
            _savedMetadata.value.filterValues { it.uri == uriString }.keys
        if (ids.isEmpty()) return
        record(
            saved = { it - ids },
            meta = { it - ids },
        )
    }

    /** Outcome of a batch delete: what went, what needs the system consent
     *  dialog (`MediaStore.createDeleteRequest`, API 30+), what failed. */
    data class BatchDeleteResult(
        val deletedIds: List<String>,
        val consentUris: List<Uri>,
        val failedIds: List<String>,
    )

    /**
     * Delete the downloads for [videoIds] in one pass. Files the app owns
     * delete directly; a row another app owns (adopted from the folder, or
     * written before a reinstall) refuses on API 30+ and is handed back in
     * [BatchDeleteResult.consentUris] for one system consent dialog covering
     * the whole batch — after consent, call [forgetUris].
     */
    suspend fun deleteMany(context: Context, videoIds: Collection<String>): BatchDeleteResult =
        withContext(Dispatchers.IO) {
            val deleted = mutableListOf<String>()
            val consent = mutableListOf<Uri>()
            val failed = mutableListOf<String>()
            val byUri = videoIds.distinct().groupBy { _saved.value[it] }
            for ((uriString, ids) in byUri) {
                if (uriString == null) {
                    failed += ids
                    continue
                }
                val uri = uriString.toUri()
                val gone = DownloadStore.delete(context, uri) ||
                    DownloadStore.presence(context, uri) ==
                    DownloadReconciliation.Presence.GONE
                when {
                    gone -> {
                        forgetUri(uriString)
                        deleted += ids
                    }
                    uri.scheme == "content" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                        consent += uri
                    else -> failed += ids
                }
            }
            BatchDeleteResult(deleted, consent, failed)
        }

    /** Forget the records for [uris] after a consent delete succeeded. */
    fun forgetUris(uris: Collection<Uri>) {
        uris.forEach { forgetUri(it.toString()) }
    }

    private fun forget(videoId: String) {
        record(saved = { it - videoId }, meta = { it - videoId })
    }

    /**
     * Drop the record for [videoId] because a read of the file it names has
     * just failed.
     *
     * The public counterpart to [forget], for [PlaybackService.recoverFrom] —
     * the one caller that does not need to check anything first, because the
     * player has already done better than a check: it opened the file and got
     * `ENOENT`. That covers the `content://` records [isMissingLocalFile]
     * deliberately declines to answer for, which is the whole reason this is
     * reachable from outside.
     *
     * Named for what it asserts rather than what it does, so a caller that has
     * *not* established the file is missing has no business calling it.
     */
    fun forgetMissing(videoId: String) {
        if (videoId !in _saved.value) return
        Log.d(TAG, "$videoId could not be opened; forgetting the download")
        forget(videoId)
    }

    // ---- Releases -----------------------------------------------------------

    /**
     * Remember that [songs] were asked for as one release rather than one at a
     * time.
     *
     * The reason this exists at all: a batch download used to be indistinguishable
     * from forty separate ones the moment it finished. What reached the Downloads
     * page was forty rows, and the only thing that could group them back up was
     * whatever album tag each row happened to carry — which an album page's rows
     * don't carry at all (the release is billed once, in the header) and a
     * playlist's rows *never* can, because a playlist is not an album and its
     * tracks are off forty different ones. So the thing the user tapped was the
     * one thing not written down anywhere.
     *
     * Recorded at the tap rather than on completion, and keyed by the id that
     * was tapped, so re-downloading the same release updates one entry instead
     * of accumulating near-duplicates. The order is the running order the page
     * had, which is what makes the entry read back as the release rather than as
     * a bag of tracks.
     *
     * Nothing here asserts the files exist. That is deliberate and matches
     * [saved]: this is a record of what was *asked* for, and which of those
     * tracks is actually on disk is answered where it is read — see
     * [collectionsAmong].
     */
    /**
     * True for a YouTube auto playlist — Liked Music (`LM`/`VLLM`) and the
     * generated mixes (`SE…`, `RD…`, with or without the `VL` browse
     * prefix) — or anything YouTube bills as an "Auto playlist".
     *
     * Such a list is not a release the listener chose to keep whole, so
     * downloading tracks from it must not create a playlist/album card:
     * the tracks save flatly into `Music/UMtify` like every other download,
     * with no auto-playlist entry grouping them. Matched on id/subtitle,
     * never title alone — a genuine user playlist may be called
     * "Liked Music", and real playlists (`VLPL…`) and albums (`MPRE…`)
     * keep grouping exactly as before.
     */
    fun isAutoPlaylistCollection(id: String, title: String, subtitle: String): Boolean {
        if (subtitle.trim().equals("Auto playlist", ignoreCase = true)) return true
        val bare = id.trim().uppercase(Locale.ROOT).removePrefix("VL")
        return bare == "LM" || bare.startsWith("SE") && bare.length <= 4 ||
            bare.startsWith("RD")
    }

    /**
     * Whether [target] should be recorded as a downloaded collection at
     * all: whole releases yes, auto playlists never, and a batch
     * *selection* from a playlist no — picking some tracks out of a list
     * is not downloading the list, so no playlist entry is created for it.
     */
    fun shouldRecordCollection(target: DownloadTarget): Boolean =
        target.recordCollection &&
            !isAutoPlaylistCollection(target.id, target.title, target.subtitle)

    fun rememberCollection(target: DownloadTarget, songs: List<Song>) {
        if (songs.isEmpty()) return
        if (!shouldRecordCollection(target)) return
        val ids = songs.map { it.videoId }.distinct()
        recordCollections { current ->
            val existing = current[target.id]
            val record = SavedCollection(
                id = target.id,
                title = target.title,
                subtitle = target.subtitle,
                // Once the remote cover has been cached, do not replace it with
                // the YouTube URL when the same collection is downloaded again.
                thumbnailUrl = existing?.thumbnailUrl?.takeIf(::isLocalArtwork)
                    ?: target.thumbnailUrl
                    ?: existing?.thumbnailUrl,
                playlist = target.playlist,
                // A release fetched in pages can be downloaded twice from two
                // different depths of the same page, so the two asks are merged
                // rather than the second replacing the first — but the new order
                // leads, since it is the one just seen on screen.
                videoIds = (ids + (existing?.videoIds ?: emptyList())).distinct(),
            )
            current + (target.id to record)
        }
    }

    /** Replace a collection's remote artwork URL with its durable local copy. */
    fun rememberCollectionArtwork(id: String, thumbnailUrl: String) {
        recordCollections { current ->
            val existing = current[id] ?: return@recordCollections current
            if (existing.thumbnailUrl == thumbnailUrl) current
            else current + (id to existing.copy(thumbnailUrl = thumbnailUrl))
        }
    }

    private fun isLocalArtwork(url: String): Boolean =
        url.startsWith("file:") || url.startsWith("content:")

    /** Drop a release from the record without touching the files under it. */
    fun forgetCollection(id: String) {
        if (id !in _collections.value) return
        recordCollections { it - id }
    }

    /**
     * Delete every file downloaded for release [id] and drop the record of it.
     *
     * The counterpart to [forgetCollection]: that one is for a record whose
     * files are already gone, this one is what actually takes them off the
     * device — the "delete download" a whole album or playlist card offers,
     * where a single track only ever offers [delete].
     */
    suspend fun deleteCollection(context: Context, id: String): Boolean {
        val record = _collections.value[id] ?: return false
        var any = false
        record.videoIds.forEach { videoId -> if (delete(context, videoId)) any = true }
        forgetCollection(id)
        return any
    }

    /**
     * How one downloaded playlist is addressed as a page of its own.
     *
     * Under `local:` deliberately: that prefix is how the rest of the app asks
     * "is this already on the device?", and it is what keeps the download button
     * off such a page's header and out of its menu. What it must not be taken
     * for is one of the two device *folders* — `local:downloads` and `local:all`
     * open the tabbed Songs / Artists / Albums view, and this opens a plain
     * track listing — so it gets a segment of its own rather than an id in the
     * same namespace.
     *
     * Built for playlists, which is why the word is in the prefix: a playlist's
     * tracks are off forty different releases and no tag on any of them names
     * it, so it is the one that needs a page. A downloaded album opens through
     * it as well, from its card on the Library's On Device shelf — the record
     * is the same either way — though the Albums tab still groups one up on
     * its own.
     */
    const val PLAYLIST_PREFIX = "local:playlist:"

    /** The page id for the release recorded under [id]. */
    fun pageIdFor(id: String): String = PLAYLIST_PREFIX + id

    /** The release [pageIdFor] built [browseId] from, or null if it didn't. */
    fun recordIdOf(browseId: String): String? =
        browseId.removePrefix(PLAYLIST_PREFIX).takeIf { it != browseId && it.isNotEmpty() && !it.startsWith("sp_local_") }

    /**
     * The playlists and albums downloaded whole, in name order, without their
     * tracks.
     *
     * What the Library page's On Device shelf draws a card from. Unlike
     * [collectionsAmong] there is no track list here to prune against — that
     * page never reads the folder — so this prunes against [onDisk] instead,
     * which drops a playlist once the last file recorded for it has been deleted
     * *through this app* and keeps the rest. That is the same claim [saved] makes
     * everywhere else, and opening the card is what settles it either way.
     *
     * It is also what keeps a playlist off the shelf between the tap that queues
     * it and the first track landing: [rememberCollection] writes the record at
     * the tap, and a playlist with nothing downloaded yet is not on the device.
     *
     * [onDisk] is a parameter for the same reason [collectionsAmong] takes its
     * songs: the rule is worth stating on a known folder rather than only on
     * whatever this process happens to have recorded.
     */
    fun savedReleases(onDisk: Map<String, String> = _saved.value): List<SavedCollection> {
        if (_collections.value.isEmpty()) return emptyList()
        return _collections.value.values
            .filter { record ->
                !isAutoPlaylistCollection(record.id, record.title, record.subtitle)
            }
            .filter { record -> record.videoIds.any { it in onDisk } }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    /**
     * The releases at least one of [songs] belongs to, each with its own tracks
     * picked out of that list.
     *
     * Given the page's own songs rather than reading the disk itself, because
     * the page has already done that work — every row in it is a file that was
     * there when it was taken — and a release is only worth drawing for the
     * tracks that survived. A release whose files have all been deleted from a
     * file manager therefore disappears from the page without anything having to
     * notice it went.
     *
     * The lookup goes through [saved] as well as by id because one file answers
     * to two of them: a music video is swapped for its catalogue track on the
     * way down (see [remember]) and the page keeps whichever of the pair it
     * listed first, which is not necessarily the id the release named.
     */
    fun collectionsAmong(songs: List<Song>): List<DownloadedCollection> {
        if (songs.isEmpty() || _collections.value.isEmpty()) return emptyList()
        val byId = songs.associateBy { it.videoId }
        val byUri = songs.mapNotNull { song -> song.localUri?.let { it to song } }.toMap()
        val uris = _saved.value
        return _collections.value.values
            .filter { record ->
                !isAutoPlaylistCollection(record.id, record.title, record.subtitle)
            }
            .mapNotNull { record ->
                val tracks = record.videoIds
                    .mapNotNull { id -> byId[id] ?: uris[id]?.let(byUri::get) }
                    .distinctBy { it.localUri ?: it.videoId }
                if (tracks.isEmpty()) {
                    null
                } else {
                    DownloadedCollection(
                        id = record.id,
                        title = record.title,
                        subtitle = record.subtitle,
                        thumbnailUrl = record.thumbnailUrl ?: tracks.firstNotNullOfOrNull { it.thumbnailUrl },
                        playlist = record.playlist,
                        songs = tracks,
                    )
                }
            }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    private fun recordCollections(update: (Map<String, SavedCollection>) -> Map<String, SavedCollection>) {
        synchronized(collectionLock) {
            val map = update(_collections.value)
            _collections.value = map
            if (::prefs.isInitialized) {
                prefs.edit()
                    .putString(KEY_SAVED_COLLECTIONS, json.encodeToString(collectionSerializer, map))
                    .apply()
            }
        }
    }

    private val collectionLock = Any()

    /**
     * Record one file under every id it could be asked about.
     *
     * [asked] is the row the user tapped and [fetched] is what was actually
     * downloaded, and for a music video those are two different tracks. Filing
     * it under both is what lets the same song, found later through search,
     * still know it is already on the device. A stale id costs nothing: the
     * verification in [savedUri] prunes whichever one stops resolving.
     */
    private fun remember(
        asked: Song,
        fetched: Song,
        uri: Uri,
        downloadFormat: String? = null,
        artworkUri: String? = null,
    ) {
        val ids = setOf(asked.videoId, fetched.videoId)
        failedFormatsForTrack.remove(asked.videoId)
        failedFormatsForTrack.remove(fetched.videoId)
        chosenFormatForTrack.remove(asked.videoId)
        chosenFormatForTrack.remove(fetched.videoId)
        // MediaStore supplies this for exported downloads, but app-private and
        // legacy file:// downloads never pass through that index. Keep the
        // creation time in our own record so "Date added" remains stable if a
        // file is subsequently retagged or otherwise modified. An adopted file
        // predating this field falls back to its last-modified time.
        val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
            ?.path
            ?.let(::File)
            ?.lastModified()
            ?.takeIf { it > 0 }
        val existingAdded = ids.firstNotNullOfOrNull { _savedMetadata.value[it]?.dateAddedSeconds }
        val dateAddedSeconds = resolvedDownloadDates(existingAdded, fileModifiedMillis).first
            ?: System.currentTimeMillis() / 1_000
        // HLS packages cannot carry MP4 tags. Point the app's own metadata at
        // the cover saved beside their playlist so Downloads remains fully
        // offline even though another player cannot open that package.
        val savedArtwork = uri.takeIf { it.scheme == "file" && it.lastPathSegment == "playlist.m3u8" }
            ?.path?.let(::File)?.parentFile
            ?.listFiles()?.firstOrNull { it.nameWithoutExtension == "cover" }
            ?.let(Uri::fromFile)?.toString()
        // Either row may be the one that knew the release: a music video is
        // swapped for the catalogue track before this, and it is the catalogue
        // row that usually carries the album — but a search hit tapped directly
        // is both, and an album page's rows are neither.
        val album = fetched.albumName?.takeIf { it.isNotBlank() }
            ?: asked.albumName?.takeIf { it.isNotBlank() }
        // Never downgrade a saved per-track sidecar to a remote URL:
        // adoption (already-on-disk) reaches here with no artwork of its
        // own, and overwriting the sidecar URI is what orphaned covers
        // that were sitting in download-artwork/ all along.
        val existingSidecar = ids.firstNotNullOfOrNull { id ->
            _savedMetadata.value[id]?.thumbnailUrl?.takeIf(::isLocalArtwork)
        }
        val metaAsked = SavedSongMetadata(
            videoId = asked.videoId,
            title = asked.title,
            artist = asked.artist,
            thumbnailUrl = savedArtwork ?: artworkUri ?: existingSidecar
                ?: asked.thumbnailUrl,
            durationText = asked.durationText,
            albumName = album,
            uri = uri.toString(),
            downloadFormat = downloadFormat,
            dateAddedSeconds = dateAddedSeconds,
        )
        val metaFetched = SavedSongMetadata(
            videoId = fetched.videoId,
            title = fetched.title,
            artist = fetched.artist,
            thumbnailUrl = savedArtwork ?: artworkUri ?: existingSidecar
                ?: fetched.thumbnailUrl,
            durationText = fetched.durationText,
            albumName = album,
            uri = uri.toString(),
            downloadFormat = downloadFormat,
            dateAddedSeconds = dateAddedSeconds,
        )
        record(
            saved = { it + ids.associateWith { id -> uri.toString() } },
            meta = {
                it + mapOf(asked.videoId to metaAsked, fetched.videoId to metaFetched)
            },
        )
    }

    /**
     * Apply [saved] and [meta] to the two records and write the result down.
     *
     * Takes transforms rather than finished maps because several downloads
     * finish at once now, and "read the map, add my track, store it back" run
     * from two threads loses one of the two tracks — silently, and permanently,
     * since this is the only record that a file was written. Both flows are
     * updated compare-and-set, and the persist is serialised so the copy that
     * reaches disk is never older than one already written.
     */
    private fun record(
        saved: (Map<String, String>) -> Map<String, String>,
        meta: (Map<String, SavedSongMetadata>) -> Map<String, SavedSongMetadata>,
    ) {
        // Update and persist under the same lock. Capturing the maps first
        // and locking only around the write let two finishing downloads
        // persist out of order — the older capture landing last and
        // silently un-recording the newer track on disk.
        synchronized(recordLock) {
            val savedMap = _saved.updateAndGet(saved)
            val metaMap = _savedMetadata.updateAndGet(meta)
            if (!::prefs.isInitialized) return
            prefs.edit()
                .putString(KEY_SAVED, json.encodeToString(serializer, savedMap))
                .putString(KEY_SAVED_METADATA, json.encodeToString(metadataSerializer, metaMap))
                .apply()
        }
    }

    private val recordLock = Any()

    /**
     * Registry cleanup at load: drop only entries that name nothing.
     *
     * The old pass deduplicated by uri, videoId and filename, keeping
     * one scored winner — and persisted the loss. Alias ids (the music
     * video and the catalogue track filed under one file) lost their
     * metadata, and two distinct files sharing a filename or a videoId
     * (FLAC beside M4A, same-named tracks in different folders) lost a
     * whole record before reconciliation — the one pass with presence
     * and location evidence — ever saw them. Aliases and distinct
     * files are both legitimate registry state; counting is by file
     * downstream, and duplicate *files* are reconciliation's call.
     */
    internal fun deduplicateMetadataEntries(
        rawMeta: Map<String, SavedSongMetadata>,
    ): Map<String, SavedSongMetadata> =
        rawMeta.filter { (key, meta) -> key.isNotBlank() && meta.uri.isNotBlank() }

    private fun isAudioFileName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.endsWith(".mp3") || lower.endsWith(".m4a") ||
            lower.endsWith(".flac") || lower.endsWith(".wav") ||
            lower.endsWith(".ogg") || lower.endsWith(".opus") ||
            lower.endsWith(".aac") || lower.endsWith(".webm")
    }

    // ---- Reconciliation -----------------------------------------------------
    //
    // Music/UMtify is the single canonical download folder, and the Downloads
    // list/count must be exactly the playable files in it. That was not true:
    // the registry also held app-private fallback files, offline HLS/DASH
    // packages, legacy Music/BitChord files and anything whose path merely
    // contained "UMtify", alias ids inflated the seeded badge, and the
    // filename dedup silently never fired for MediaStore uris (their last
    // path segment is a row id, not a name) — so the badge could read 49
    // over a folder holding 16 files. Reconciliation is the fix: prune
    // ghosts, migrate hidden files into the folder, delete hidden duplicates
    // of files already there, adopt canonical files no record names.

    private val reconcileMutex = Mutex()
    @Volatile private var lastReconcileMillis = 0L

    /**
     * Reconcile if the last pass is older than [minIntervalMillis]. Called on
     * app startup (forced), whenever the Downloads screen or the Library
     * Downloads count loads, and on resume. The throttle exists because the
     * record changes reconciliation makes re-trigger those very loads.
     */
    suspend fun reconcileIfStale(
        context: Context,
        force: Boolean = false,
        minIntervalMillis: Long = 10_000L,
    ): List<Song> {
        // Serialized, never answered stale: the old flag made a second
        // caller (including a forced one) read the registry mid-migration
        // through getDownloadedSongs, whose gone-pruning then raced the
        // migration's own record writes. Waiting costs one scan; the
        // throttle recheck inside the lock keeps the wait from becoming
        // a second scan when the first just finished.
        return reconcileMutex.withLock {
            val now = System.currentTimeMillis()
            if (!force && now - lastReconcileMillis < minIntervalMillis) {
                return@withLock getDownloadedSongs(context)
            }
            val songs = syncPublicDownloadsFolderLocked(context)
            lastReconcileMillis = System.currentTimeMillis()
            songs
        }
    }

    /** One playable file found in the canonical folder, with scanner tags. */
    private data class CanonicalScan(
        val uri: String,
        val displayName: String,
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationMs: Long,
        val dateAddedSeconds: Long,
        val sizeBytes: Long? = null,
    ) {
        val identityKey: String
            get() = DownloadReconciliation.identityWithSize(
                DownloadReconciliation.canonicalIdentity(displayName), sizeBytes,
            )
    }

    /** Every playable audio file in exactly `Music/UMtify`. */
    private fun scanCanonicalFolder(context: Context): List<CanonicalScan> {
        val found = LinkedHashMap<String, CanonicalScan>()
        // MediaStore, exact relative path only. Without READ_MEDIA_AUDIO this
        // returns only this app's own rows, which is still positive evidence
        // for adoption; pruning below never relies on a file being *absent*
        // from this scan, only on its recorded uri failing to open.
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATE_ADDED,
                    MediaStore.MediaColumns.SIZE,
                )
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                        "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                    arrayOf(DownloadStore.RELATIVE_PATH, "${DownloadStore.RELATIVE_PATH}/"),
                    null,
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                    val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                    val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(nameCol) ?: continue
                        if (!isAudioFileName(name)) continue
                        val sizeBytes = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                            cursor.getLong(sizeCol)
                        } else {
                            -1L
                        }
                        // Zero-byte rows are stubs, not downloads to adopt.
                        if (sizeBytes == 0L) continue
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol),
                        ).toString()
                        val scan = CanonicalScan(
                            uri = uri,
                            displayName = name,
                            title = cursor.getString(titleCol),
                            artist = cursor.getString(artistCol),
                            album = cursor.getString(albumCol),
                            durationMs = cursor.getLong(durationCol),
                            dateAddedSeconds = cursor.getLong(dateAddedCol)
                                .takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000L),
                            sizeBytes = sizeBytes.takeIf { it > 0L },
                        )
                        if (scan.identityKey !in found) found[scan.identityKey] = scan
                    }
                }
            }
        }.onFailure { Log.w(TAG, "canonical MediaStore scan failed: ${it.message}") }

        // Direct folder listing: the only route before API 29, and a second
        // witness after it when the permission allows. Identity-keyed, so a
        // file seen both ways is still one file.
        runCatching {
            val folder = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                DownloadStore.FOLDER,
            )
            folder.listFiles()?.forEach { file ->
                if (!file.isFile || file.length() <= 0 || !isAudioFileName(file.name)) return@forEach
                val identity = DownloadReconciliation.identityWithSize(
                    DownloadReconciliation.canonicalIdentity(file.name), file.length(),
                )
                if (identity in found) return@forEach
                val meta = LocalMediaRepository.extractMetadataAndArt(
                    context, Uri.fromFile(file), Uri.fromFile(file).toString(),
                )
                found[identity] = CanonicalScan(
                    uri = Uri.fromFile(file).toString(),
                    displayName = file.name,
                    title = meta?.title,
                    artist = meta?.artist,
                    album = meta?.album,
                    durationMs = meta?.durationMs ?: 0L,
                    dateAddedSeconds = file.lastModified().takeIf { it > 0 }?.div(1000L)
                        ?: (System.currentTimeMillis() / 1000L),
                    sizeBytes = file.length().takeIf { it > 0L },
                )
            }
        }.onFailure { Log.w(TAG, "canonical folder scan failed: ${it.message}") }

        return found.values.toList()
    }

    /** The filename a record's file will carry in the canonical folder. */
    private fun migrationName(meta: SavedSongMetadata, location: DownloadReconciliation.Location): String {
        if (location == DownloadReconciliation.Location.PACKAGED) {
            val extension = if (meta.downloadFormat?.contains("FLAC", ignoreCase = true) == true) {
                "flac"
            } else {
                "m4a"
            }
            return DownloadStore.fileNameFor(
                Song(videoId = meta.videoId, title = meta.title, artist = meta.artist, thumbnailUrl = meta.thumbnailUrl),
                extension,
            )
        }
        val uri = meta.uri.toUri()
        val existingName = when (uri.scheme) {
            "file" -> uri.path?.let { File(it).name }
            else -> null
        }
        return existingName?.takeIf { isAudioFileName(it) }
            ?: DownloadStore.fileNameFor(
                Song(videoId = meta.videoId, title = meta.title, artist = meta.artist, thumbnailUrl = meta.thumbnailUrl),
                "m4a",
            )
    }

    /**
     * Move one non-canonical download into `Music/UMtify`, returning the new
     * uri, or null when it could not be moved (the record then stays, hidden
     * from the count/list, rather than the download being destroyed).
     */
    private fun migrateIntoCanonicalFolder(
        context: Context,
        meta: SavedSongMetadata,
        location: DownloadReconciliation.Location,
    ): Uri? = runCatching {
        val song = Song(
            videoId = meta.videoId, title = meta.title, artist = meta.artist,
            thumbnailUrl = meta.thumbnailUrl, albumName = meta.albumName,
        )
        val name = migrationName(meta, location)
        val sourceUri = meta.uri.toUri()
        val newUri = when (location) {
            DownloadReconciliation.Location.PACKAGED -> {
                val playlist = File(sourceUri.path ?: error("package has no path"))
                val root = playlist.parentFile ?: error("package has no folder")
                val segments = root.listFiles()
                    ?.filter { it.name.startsWith("segment-") && it.name.endsWith(".m4s") }
                    ?.sortedBy { it.name }
                    .orEmpty()
                if (segments.size < 2) error("package has no segments to assemble")
                val extension = name.substringAfterLast('.')
                val pending = DownloadStore.begin(
                    context, name, DownloadStore.mimeForExtension(extension), song,
                )
                try {
                    pending.openStream().use { sink ->
                        ManifestFile.assemble(
                            context.cacheDir, extension,
                            segments.first().readBytes(),
                            segments.drop(1).asSequence().map { it.readBytes() },
                            sink,
                        )
                    }
                    pending.commit()
                } catch (e: Throwable) {
                    pending.abort()
                    throw e
                }
            }
            DownloadReconciliation.Location.MIGRATABLE_FILE -> {
                val source = File(sourceUri.path ?: error("file has no path"))
                // A legacy file already named for the folder but sitting in
                // Music/BitChord still copies: MediaStore owns the canonical
                // row, and the source is deleted by the caller afterwards.
                DownloadStore.importFile(context, source, name, song)
            }
            DownloadReconciliation.Location.OTHER_CONTENT -> {
                val displayName = DownloadStore.mediaStoreNameAndPath(context, sourceUri).first
                DownloadStore.importUri(
                    context, sourceUri,
                    displayName?.takeIf { isAudioFileName(it) } ?: name, song,
                )
            }
            DownloadReconciliation.Location.CANONICAL -> sourceUri
        }
        // The copy is recorded before the hidden original goes, so a crash
        // between the two leaves a duplicate reconciliation will clean, not
        // a lost download.
        if (location == DownloadReconciliation.Location.PACKAGED ||
            location == DownloadReconciliation.Location.MIGRATABLE_FILE
        ) {
            DownloadStore.delete(context, sourceUri)
        }
        newUri
    }.onFailure {
        Log.w(TAG, "could not migrate ${meta.uri} into ${DownloadStore.RELATIVE_PATH}: ${it.message}")
    }.getOrNull()

    /**
     * Reconcile the Downloads registry against `Music/UMtify`, the single
     * canonical download folder, and return the reconciled list.
     *
     * Ghost records (file gone) are pruned, hidden files (private fallback,
     * offline packages, legacy folder) are migrated in, hidden duplicates of
     * files already there are deleted, and canonical files no record names
     * (restored after clear-data, added by hand) are adopted. Afterwards the
     * Downloads count and list are exactly the playable files in the folder.
     */
    suspend fun syncPublicDownloadsFolder(context: Context): List<Song> =
        reconcileMutex.withLock { syncPublicDownloadsFolderLocked(context) }

    private suspend fun syncPublicDownloadsFolderLocked(
        context: Context,
    ): List<Song> = withContext(Dispatchers.IO) {
        if (!::prefs.isInitialized) init(context)

        val canonical = scanCanonicalFolder(context)
        val metaMap = _savedMetadata.value
        val savedMap = _saved.value
        val registryWasEmpty = metaMap.isEmpty() && savedMap.isEmpty()

        // Group every id by the file it claims; aliases reconcile as one.
        val idsByUri = LinkedHashMap<String, MutableList<String>>()
        savedMap.forEach { (id, uri) -> idsByUri.getOrPut(uri) { mutableListOf() } += id }
        metaMap.forEach { (id, meta) ->
            val ids = idsByUri.getOrPut(meta.uri) { mutableListOf() }
            if (id !in ids) ids += id
        }

        val groups = idsByUri.map { (uriString, ids) ->
            val uri = uriString.toUri()
            val location = DownloadStore.classify(context, uri)
            val meta = ids.firstNotNullOfOrNull { metaMap[it] }
            val baseIdentity = when (location) {
                DownloadReconciliation.Location.CANONICAL -> when (uri.scheme) {
                    "file" -> DownloadReconciliation.identityKeyForPath(uri.path.orEmpty())
                    else -> DownloadStore.mediaStoreNameAndPath(context, uri).first
                        ?.let { DownloadReconciliation.canonicalIdentity(it) }
                        ?: uriString.lowercase(Locale.ROOT)
                }
                else -> meta?.let {
                    DownloadReconciliation.identityKeyForName(migrationName(it, location))
                } ?: uriString.lowercase(Locale.ROOT)
            }
            // Same filename, different size = different files; filename
            // alone pruned the second track's record as a duplicate.
            val identity = DownloadReconciliation.identityWithSize(
                baseIdentity, DownloadStore.sizeBytes(context, uri),
            )
            DownloadReconciliation.RecordGroup(
                ids = ids,
                uri = uriString,
                identityKey = identity,
                location = location,
                presence = DownloadStore.presence(context, uri),
            )
        }

        val plan = DownloadReconciliation.plan(
            groups,
            canonical.map { DownloadReconciliation.CanonicalFile(it.uri, it.identityKey) },
        )

        // Apply: prune ghosts and duplicate records, delete hidden duplicate
        // files (never another app's content row), migrate the rest.
        // Every apply step re-checks the live registry: the snapshot this
        // plan was built from is a scan old, and a download that finished
        // meanwhile may have re-recorded an id at a new uri — pruning by
        // bare id deleted that fresh record.
        val activeIds = _active.value.entries
            .filter { it.value is DownloadState.Running || it.value is DownloadState.Queued }
            .map { it.key }.toSet()
        if (plan.pruneIds.isNotEmpty()) {
            val prunePairs = groups
                .flatMap { group -> group.ids.map { id -> id to group.uri } }
                .filter { (id, _) -> id in plan.pruneIds && id !in activeIds }
                .toMap()
            record(
                saved = { current ->
                    current.filterNot { (id, uri) -> prunePairs[id] == uri }
                },
                meta = { current ->
                    current.filterNot { (id, meta) -> prunePairs[id] == meta.uri }
                },
            )
        }
        plan.duplicateHidden.forEach { group ->
            if (group.ids.any { it in activeIds }) return@forEach
            // Still recorded at this uri, and still present, before the
            // file goes: a re-recorded id names a different file now.
            if (_saved.value.values.none { it == group.uri } &&
                _savedMetadata.value.values.none { it.uri == group.uri }
            ) return@forEach
            if (DownloadStore.presence(context, group.uri.toUri()) !=
                DownloadReconciliation.Presence.EXISTS
            ) return@forEach
            if (group.location != DownloadReconciliation.Location.OTHER_CONTENT) {
                DownloadStore.delete(context, group.uri.toUri())
            }
            forgetUri(group.uri)
        }
        plan.migrate.forEach { group ->
            if (group.ids.any { it in activeIds }) return@forEach
            val meta = group.ids.firstNotNullOfOrNull { _savedMetadata.value[it] } ?: return@forEach
            val newUri = migrateIntoCanonicalFolder(context, meta, group.location)
                ?: return@forEach // stays recorded, hidden from count/list
            record(
                saved = { current -> current + group.ids.associateWith { newUri.toString() } },
                meta = { current ->
                    current + group.ids.mapNotNull { id ->
                        current[id]?.copy(uri = newUri.toString())?.let { id to it }
                    }.toMap()
                },
            )
        }

        // Adopt canonical files no surviving record names.
        val scanByIdentity = canonical.associateBy { it.identityKey }
        val adopted = plan.adopt.mapNotNull { file ->
            val scan = scanByIdentity[file.identityKey] ?: return@mapNotNull null
            val (title, artist) = LocalMediaRepository.resolveTitleAndArtist(
                scan.title, scan.artist, scan.displayName,
            )
            val durationText = scan.durationMs.takeIf { it > 0 }?.let { ms ->
                String.format(Locale.ROOT, "%d:%02d", ms / 60_000, (ms / 1000) % 60)
            }
            // Full extracted art, never the 128px thumbnail URI: the
            // thumbnail persisted here is what rows then drew blurry.
            val artwork = LocalMediaRepository.getCachedLocalArtUri(context, scan.uri)
                ?.takeUnless { it.contains("local_art_thumb") }
                ?: LocalMediaRepository.extractAndCacheLocalArt(context, scan.uri, scan.uri)
            scan.uri to SavedSongMetadata(
                videoId = scan.uri,
                title = title,
                artist = artist,
                thumbnailUrl = artwork,
                durationText = durationText,
                albumName = scan.album?.takeUnless { it.isBlank() || it == "<unknown>" },
                uri = scan.uri,
                downloadFormat = "OFFLINE",
                dateAddedSeconds = scan.dateAddedSeconds,
            )
        }.toMap()
        if (adopted.isNotEmpty()) {
            record(
                saved = { it + adopted.mapValues { (_, meta) -> meta.uri } },
                meta = { it + adopted },
            )
            val recovered = DownloadReconciliation.recoveryAdoptedCount(
                registryWasEmpty, adopted.size,
            )
            if (recovered > 0) recoveryAdoptedCount = recovered
        }

        sweepHiddenOrphans(context, canonical.map { it.displayName.lowercase(Locale.ROOT) }.toSet())
        getDownloadedSongs(context)
    }

    /**
     * Delete hidden leftovers no record names: private-fallback files whose
     * name already sits in the canonical folder, and offline packages no
     * record points at. Skipped while a download is in flight, since a
     * package being written is not yet recorded.
     */
    private fun sweepHiddenOrphans(context: Context, canonicalNames: Set<String>) {
        fun busy() = _active.value.values.any {
            it is DownloadState.Running || it is DownloadState.Queued
        }
        if (busy()) return
        // Age guard as well as the busy check: a package being written
        // is unrecorded until it finishes, and a download can start
        // after the busy check above. Orphans are housekeeping; an
        // hour-old unrecorded file is one, a fresh one may be in flight.
        val orphanBefore = System.currentTimeMillis() - ORPHAN_MIN_AGE_MS
        runCatching {
            val recordedUris = _saved.value.values.toSet()
            DownloadStore.legacyPrivateDir(context).listFiles()?.forEach { file ->
                if (busy()) return@runCatching
                if (file.isFile && file.lastModified() in 1 until orphanBefore &&
                    file.name.lowercase(Locale.ROOT) in canonicalNames &&
                    Uri.fromFile(file).toString() !in recordedUris
                ) {
                    file.delete()
                }
            }
            DownloadStore.offlinePackageDir(context).listFiles()?.forEach { root ->
                if (busy()) return@runCatching
                val playlist = File(root, "playlist.m3u8")
                if (root.isDirectory && root.lastModified() in 1 until orphanBefore &&
                    Uri.fromFile(playlist).toString() !in recordedUris
                ) {
                    root.deleteRecursively()
                }
            }
        }.onFailure { Log.w(TAG, "hidden-orphan sweep failed: ${it.message}") }
    }

    private const val ORPHAN_MIN_AGE_MS = 60L * 60L * 1000L

    /**
     * All downloaded songs: exactly the playable files in `Music/UMtify`
     * that the registry names, one row per file. Records pointing elsewhere
     * are reconciliation's to migrate and are not listed (or counted) here;
     * records whose file is gone are pruned on the way past.
     */
    suspend fun getDownloadedSongs(context: Context): List<Song> = withContext(Dispatchers.IO) {
        val metaMap = _savedMetadata.value
        val result = mutableListOf<Song>()
        val seenIdentities = mutableSetOf<String>()
        val migratedAddedByUri = mutableMapOf<String, Long>()
        val migratedFormatByUri = mutableMapOf<String, String>()

        // One row per distinct file; alias ids share a uri.
        for ((uriString, metas) in metaMap.values.groupBy { it.uri }) {
            val meta = metas.first()
            val uri = uriString.toUri()
            when (DownloadStore.presence(context, uri)) {
                DownloadReconciliation.Presence.GONE -> {
                    // Re-probe before forgetting: a file recreated (or a
                    // download re-recorded at this uri) since the first
                    // probe must not lose its record to the stale verdict.
                    if (DownloadStore.presence(context, uri) ==
                        DownloadReconciliation.Presence.GONE
                    ) {
                        forgetUri(uriString)
                    }
                    continue
                }
                // Kept, not listed: the offline page's permission
                // banner explains the zero instead of the record
                // being destroyed before permission is granted.
                // Classify is not consulted here either — an
                // unreadable row classifies as OTHER_CONTENT, which
                // used to hide it the same way.
                DownloadReconciliation.Presence.UNREADABLE -> continue
                DownloadReconciliation.Presence.EXISTS -> Unit
            }
            if (!DownloadStore.isCanonical(context, uri)) continue
            val baseIdentity = when (uri.scheme) {
                "file" -> DownloadReconciliation.identityKeyForPath(uri.path.orEmpty())
                else -> DownloadStore.mediaStoreNameAndPath(context, uri).first
                    ?.let { DownloadReconciliation.canonicalIdentity(it) }
                    ?: uriString.lowercase(Locale.ROOT)
            }
            val identity = DownloadReconciliation.identityWithSize(
                baseIdentity, DownloadStore.sizeBytes(context, uri),
            )
            if (!seenIdentities.add(identity)) continue

            val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
                ?.path?.let(::File)?.lastModified()?.takeIf { it > 0 }
            val (dateAddedSeconds, dateModifiedSeconds) = resolvedDownloadDates(
                persistedAddedSeconds = meta.dateAddedSeconds,
                fileModifiedMillis = fileModifiedMillis,
            )
            if (meta.dateAddedSeconds == null && dateAddedSeconds != null) {
                migratedAddedByUri[meta.uri] = dateAddedSeconds
            }
            val downloadFormat = meta.downloadFormat
                ?: legacyYoutubeDownloadBadge(context, uri)?.also {
                    migratedFormatByUri[meta.uri] = it
                }
            result.add(
                Song(
                    videoId = meta.videoId,
                    title = meta.title,
                    artist = meta.artist,
                    // Sidecar first: repair rows whose metadata kept only
                    // the remote URL (or nothing) while the cover sits in
                    // download-artwork/ — see MediaTagger.sidecarFor.
                    thumbnailUrl = meta.thumbnailUrl?.takeIf(::isLocalArtwork)
                        ?: MediaTagger.sidecarFor(context, meta.thumbnailUrl, meta.videoId)
                        ?: meta.thumbnailUrl,
                    durationText = meta.durationText,
                    albumName = meta.albumName,
                    localUri = meta.uri,
                    downloadFormat = downloadFormat,
                    localDateAddedSeconds = dateAddedSeconds,
                    localDateModifiedSeconds = dateModifiedSeconds,
                    audioCodec = meta.audioCodec,
                    audioBitDepth = meta.audioBitDepth,
                    audioSampleRateHz = meta.audioSampleRateHz,
                    audioKbps = meta.audioKbps,
                )
            )
        }
        if (migratedAddedByUri.isNotEmpty() || migratedFormatByUri.isNotEmpty()) {
            record(
                saved = { it },
                meta = { current ->
                    current.mapValues { (_, saved) ->
                        saved.copy(
                            dateAddedSeconds = saved.dateAddedSeconds
                                ?: migratedAddedByUri[saved.uri],
                            downloadFormat = saved.downloadFormat
                                ?: migratedFormatByUri[saved.uri],
                        )
                    }
                },
            )
        }
        withProbedDownloadQuality(context, result)
    }

    /**
     * Fill in factual quality for downloaded rows that have none yet, by
     * probing the file itself — the same probe Local Music enrichment
     * uses — and persist it on the download record, so the Downloads,
     * Offline and collection rows draw the same quality badge Local rows
     * do. Without this a download only ever had its [Song.downloadFormat]
     * string, and the many records stating just "OFFLINE" (cache exports,
     * adopted files, anything predating the badge string) or naming a
     * provider without a codec drew no badge at all, while the identical
     * file in Local Music did.
     *
     * Only rows never probed pay, four at a time on IO inside the list
     * load that already verifies every file; the result (including the
     * "unknown" negative cache) is persisted, so scrolling and later
     * loads never probe. Nothing is guessed from the extension: an m4a
     * download badges as whatever the extractor actually finds in it.
     */
    private suspend fun withProbedDownloadQuality(
        context: Context,
        songs: List<Song>,
    ): List<Song> {
        val unprobed = songs.filter { it.audioCodec == null && it.localUri != null }
            .distinctBy { it.localUri }
        if (unprobed.isEmpty()) return songs
        val dispatcher = Dispatchers.IO.limitedParallelism(4)
        val probedByUri = coroutineScope {
            unprobed.map { song ->
                async(dispatcher) {
                    val uriString = song.localUri.orEmpty()
                    val uri = uriString.toUri()
                    val directPath = uri.takeIf { it.scheme == "file" }?.path
                    uriString to try {
                        LocalMediaRepository.probeAudioQuality(context, uri, directPath)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        null
                    }
                }
            }.awaitAll().toMap()
        }
        record(
            saved = { it },
            meta = { current ->
                current.mapValues { (_, saved) ->
                    if (saved.audioCodec != null || saved.uri !in probedByUri) {
                        saved
                    } else {
                        val probed = probedByUri[saved.uri]
                        saved.copy(
                            audioCodec = probed?.codec ?: "unknown",
                            audioBitDepth = probed?.bitDepth,
                            audioSampleRateHz = probed?.sampleRateHz,
                            audioKbps = probed?.kbps,
                        )
                    }
                }
            },
        )
        return songs.map { song ->
            if (song.audioCodec != null) {
                song
            } else {
                val probed = probedByUri[song.localUri]
                song.copy(
                    audioCodec = probed?.codec ?: "unknown",
                    audioBitDepth = probed?.bitDepth,
                    audioSampleRateHz = probed?.sampleRateHz,
                    audioKbps = probed?.kbps,
                )
            }
        }
    }

    /**
     * Returns the available files for one downloaded collection, in its saved
     * running order.
     *
     * Opening one downloaded playlist used to call [getDownloadedSongs] and
     * then build every saved collection merely to discard all but this one.
     * That makes the cost of opening a ten-track playlist proportional to the
     * listener's entire Downloads folder, including a ContentResolver open for
     * every recorded id.  The collection record already says exactly which
     * files can belong here, so only those files need to be verified.
     */
    suspend fun getCollectionSongs(context: Context, collectionId: String): List<Song> =
        withContext(Dispatchers.IO) {
            val record = _collections.value[collectionId] ?: return@withContext emptyList()
            val metadata = _savedMetadata.value
            val saved = _saved.value
            val metadataByUri = metadata.values.associateBy { it.uri }
            val seenUris = HashSet<String>()

            record.videoIds.mapNotNull { videoId ->
                val uriString = saved[videoId] ?: metadata[videoId]?.uri ?: return@mapNotNull null
                if (!seenUris.add(uriString)) return@mapNotNull null
                val uri = uriString.toUri()
                when (DownloadStore.presence(context, uri)) {
                    DownloadReconciliation.Presence.GONE -> {
                        // Both a video id and its catalogue replacement can
                        // name this file. Prune every alias now that the
                        // one disk check has established the file is gone.
                        saved.filterValues { it == uriString }.keys.forEach(::forget)
                        return@mapNotNull null
                    }
                    // Permission, not absence, is what is missing:
                    // keep every alias, list nothing for now.
                    DownloadReconciliation.Presence.UNREADABLE ->
                        return@mapNotNull null
                    DownloadReconciliation.Presence.EXISTS -> Unit
                }

                val meta = metadata[videoId] ?: metadataByUri[uriString] ?: return@mapNotNull null
                val fileModifiedMillis = uri.takeIf { it.scheme == "file" }
                    ?.path
                    ?.let(::File)
                    ?.lastModified()
                    ?.takeIf { it > 0 }
                val (dateAddedSeconds, dateModifiedSeconds) = resolvedDownloadDates(
                    persistedAddedSeconds = meta.dateAddedSeconds,
                    fileModifiedMillis = fileModifiedMillis,
                )
                Song(
                    videoId = videoId,
                    title = meta.title,
                    artist = meta.artist,
                    thumbnailUrl = meta.thumbnailUrl?.takeIf(::isLocalArtwork)
                        ?: MediaTagger.sidecarFor(context, meta.thumbnailUrl, videoId)
                        ?: meta.thumbnailUrl,
                    durationText = meta.durationText,
                    albumName = meta.albumName,
                    localUri = uriString,
                    downloadFormat = meta.downloadFormat ?: legacyYoutubeDownloadBadge(context, uri),
                    localDateAddedSeconds = dateAddedSeconds,
                    localDateModifiedSeconds = dateModifiedSeconds,
                    audioCodec = meta.audioCodec,
                    audioBitDepth = meta.audioBitDepth,
                    audioSampleRateHz = meta.audioSampleRateHz,
                    audioKbps = meta.audioKbps,
                )
            }.distinctBy { it.localUri ?: it.videoId }
                .let { withProbedDownloadQuality(context, it) }
        }

    private fun String.toUri(): Uri = Uri.parse(this)

    // ---- Driven by DownloadService -----------------------------------------

    /**
     * The next track to fetch, or null when the queue is empty.
     *
     * Claims it as running under the same lock that removed it, so there is no
     * instant where a track is in neither the queue nor the running slot and a
     * [cancel] for it would quietly do nothing.
     */
    internal fun takeNext(): Song? = synchronized(lock) {
        val entry = pending.entries.firstOrNull() ?: return null
        pending.remove(entry.key)
        running[entry.key] = null
        entry.value
    }

    /** Attach the job fetching [videoId], unless it has been cancelled meanwhile. */
    internal fun onRunning(videoId: String, job: Job) {
        val cancelled = synchronized(lock) {
            if (videoId !in running) return@synchronized true
            running[videoId] = job
            false
        }
        if (cancelled) job.cancel()
    }

    /** [videoId] is finished, one way or another, and no longer holds a worker. */
    internal fun onIdle(videoId: String) {
        synchronized(lock) { running.remove(videoId) }
    }

    /** Whether anything is still queued or in flight — see [DownloadService]'s workers. */
    internal fun busy(): Boolean = synchronized(lock) { pending.isNotEmpty() || running.isNotEmpty() }

    /**
     * The service is gone, so nothing is running any more.
     *
     * Distinct from [onIdle], which is one worker reporting one finished track.
     * This is the whole drain going away at once — every claim in [running] is
     * void, and leaving one behind would have [enqueue] refuse that track
     * forever as already in flight.
     */
    internal fun onStopped() {
        synchronized(lock) { running.clear() }
    }

    /**
     * Fetch one track, start to finish.
     *
     * Two halves, and the split is what lets a queue go at any speed: [prepare]
     * decides where the bytes come from and [transfer] moves them. Everything
     * that can go wrong past the point of reserving a destination has to
     * unreserve it — a cancelled or failed download must not leave a partial
     * file behind pretending to be a whole one, which is what
     * [DownloadStore.Pending] exists to make hard to get wrong.
     *
     * Pinned to [Dispatchers.IO] here rather than trusted to arrive on it.
     * Resolving a stream blocks on HTTP and runs YouTube's player JavaScript
     * through Rhino, and [DownloadService] drives this from a main-thread scope
     * so its notification work stays where it belongs — inheriting that would
     * put every network call in the resolve on the main thread, where they
     * don't fail loudly so much as fail *uniformly*: `NetworkOnMainThreadException`
     * is caught by the same per-client `runCatching` that exists to tolerate a
     * client being turned away, so every client appears to be refused and the
     * whole thing reads as a network outage.
     *
     * Several of these run at once — see [DownloadService]. Nothing in here is
     * shared between them but the two state flows, and both are written through
     * atomic updates for exactly that reason.
     */
    internal suspend fun run(context: Context, song: Song) = withContext(Dispatchers.IO) {
        val id = song.videoId
        // Set before the lookup, not after it. Resolving where a lossless track
        // comes from is the long part of a download, and leaving the row on
        // "Queued" for all of it reads as a queue that has stopped rather than
        // one that is working.
        _active.update { it + (id to DownloadState.Running(0f)) }
        DownloadSession.running(id, 0f)

        val maxRetries = 3
        val retryDelaysMs = longArrayOf(1_000L, 2_000L, 3_500L)
        var cachedPlan: Prepared? = null
        var lastError: Exception? = null
        var discardPartOnNextAttempt = true
        val hadExplicitLossless = chosenFormatForTrack[id]?.isLossless == true

        for (attempt in 0..maxRetries) {
            try {
                // Retry on expired/forbidden URLs (401/403/404/410/416), corrupt headers, or attempt >= 2
                // evicts stale caches and fetches a fresh FLAC URL before surfacing any error.
                val needsFreshUrl = lastError?.isExpiredOrForbiddenUrl() == true ||
                    lastError is InvalidFlacHeaderException ||
                    attempt >= 2
                if (needsFreshUrl) {
                    invalidateStaleUrlsFor(song)
                }
                val needsFreshPlan = cachedPlan == null || needsFreshUrl
                val plan = if (needsFreshPlan) {
                    val overrideQuality = if (needsFreshUrl && hadExplicitLossless) DownloadQuality.LOSSLESS else null
                    prepare(context, song, overrideQuality).also {
                        cachedPlan = it
                        // The manager is showing the row that was tapped, which for a music
                        // video is the wrong title and the wrong cover for the file actually
                        // being written. Corrected here rather than left to disagree with
                        // the notification and with the Downloads page afterwards.
                        DownloadSession.retitle(id, it.track)
                    }
                } else {
                    cachedPlan!!
                }
                val reusePart = attempt > 0 && !discardPartOnNextAttempt
                transfer(
                    context = context,
                    song = song,
                    plan = plan,
                    reuseExistingPart = reusePart,
                )
                return@withContext
            } catch (e: CancellationException) {
                cachedPlan?.let { p ->
                    p.route?.let {
                        DownloadStore.discardPart(
                            context, DownloadStore.fileNameFor(p.track, it.extension), partToken = id,
                        )
                    }
                }
                clear(id)
                throw e
            } catch (e: Exception) {
                lastError = e
                val willRetry = attempt < maxRetries && e.isTransientDownloadFailure()
                if (willRetry) {
                    discardPartOnNextAttempt = e is InvalidFlacHeaderException ||
                        (e is DownloadHttpException && e.code == 416)
                    val waitMs = retryDelaysMs[attempt]
                    Log.w(TAG, "transient download failure for $id (attempt ${attempt + 1}/${maxRetries + 1}), retrying silently in ${waitMs}ms: ${e.message}")
                    delay(waitMs)
                } else {
                    cachedPlan?.let { p ->
                        p.route?.let {
                            DownloadStore.discardPart(
                                context, DownloadStore.fileNameFor(p.track, it.extension), partToken = id,
                            )
                        }
                    }
                    Log.w(TAG, "download failed for $id after ${attempt + 1} attempt(s): ${e.message}", e)
                    fail(id, e.friendly())
                    return@withContext
                }
            } catch (e: Throwable) {
                // An Error (OOM in a tagger, a linkage failure in a module),
                // not an Exception: retrying it would likely repeat it, but
                // letting it escape kills the worker job and leaves the row
                // on "Running" forever. Fail the row like any other dead
                // download; cancellation is caught above and rethrown.
                cachedPlan?.let { p ->
                    p.route?.let {
                        DownloadStore.discardPart(
                            context, DownloadStore.fileNameFor(p.track, it.extension), partToken = id,
                        )
                    }
                }
                Log.w(TAG, "download failed for $id with ${e.javaClass.simpleName}: ${e.message}", e)
                fail(id, "Download failed — check your connection")
                return@withContext
            }
        }
    }

    private fun invalidateStaleUrlsFor(song: Song) {
        SourceRegistry.clearCompletedAddonTrackCalls()
        SourceResolver.evictTrackFromCache(song.title, song.artist)
        LosslessAudioProvider.evictTrack(song.title, song.artist)
        StreamChoice.forget(song.videoId)
        chosenFormatForTrack.remove(song.videoId)
    }

    private fun Throwable.isExpiredOrForbiddenUrl(): Boolean {
        if (this is DownloadHttpException && code in setOf(401, 403, 404, 410, 416)) return true
        val msg = message.orEmpty()
        return msg.contains("HTTP 403", ignoreCase = true) ||
            msg.contains("HTTP 401", ignoreCase = true) ||
            msg.contains("HTTP 410", ignoreCase = true) ||
            msg.contains("HTTP 404", ignoreCase = true) ||
            msg.contains("HTTP 416", ignoreCase = true)
    }

    private fun Throwable.isTransientDownloadFailure(): Boolean {
        if (this is InvalidFlacHeaderException) return true
        if (this is DownloadHttpException && code in setOf(401, 403, 404, 410, 416, 429, 500, 502, 503, 504)) {
            return true
        }
        if (this is java.io.IOException ||
            this is java.net.SocketTimeoutException ||
            this is java.net.SocketException ||
            this is java.net.UnknownHostException ||
            this is java.io.EOFException
        ) {
            return true
        }
        val msg = message.orEmpty()
        return msg.contains("timeout", ignoreCase = true) ||
            msg.contains("reset", ignoreCase = true) ||
            msg.contains("stopped at", ignoreCase = true) ||
            msg.contains("incomplete", ignoreCase = true) ||
            msg.contains("nothing was sent", ignoreCase = true) ||
            msg.contains("fLaC header", ignoreCase = true) ||
            msg.contains("HTTP 401", ignoreCase = true) ||
            msg.contains("HTTP 403", ignoreCase = true) ||
            msg.contains("HTTP 404", ignoreCase = true) ||
            msg.contains("HTTP 410", ignoreCase = true) ||
            msg.contains("HTTP 416", ignoreCase = true) ||
            msg.contains("HTTP 429", ignoreCase = true) ||
            msg.contains("HTTP 5", ignoreCase = true)
    }

    /**
     * Everything that has to be known before a byte can be asked for, and
     * nothing that touches the destination.
     *
     * Split out of [run] so it *can* be done ahead of time. Nothing does yet —
     * [DownloadService] still calls it inline, and the overlap that used to be
     * the point of the split is bought by running four workers instead. Kept
     * apart anyway, because the split is what makes the expensive half
     * separately measurable and separately cancellable.
     *
     * On a lossless queue this is the expensive half by a wide margin: a module
     * search fans out across a whole index and then a stream endpoint is
     * opened, tens of seconds against the few the transfer itself takes on a
     * fast connection. Run between transfers, as it used to be, that time was
     * simply the connection standing idle once per track, which is what a long
     * queue spent most of its life doing.
     *
     * Nothing here writes to [_active] or to [DownloadSession]. It may be
     * running for a track that is still queued — or for one that gets cancelled
     * before its turn — and a preparation is not a download.
     */
    private data class DetectedFormat(val extension: String, val mimeType: String)

    private fun detectAudioFormat(file: File): DetectedFormat {
        return runCatching {
            val header = ByteArray(16)
            file.inputStream().use { it.read(header) }
            when {
                // ID3 tag or MP3 frame
                (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) ||
                    (header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0) ->
                    DetectedFormat("mp3", "audio/mpeg")

                // ftyp (MP4 / M4A)
                header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() && header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte() ->
                    DetectedFormat("m4a", "audio/mp4")

                // fLaC
                header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() && header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte() ->
                    DetectedFormat("flac", "audio/flac")

                // OggS (Opus or Vorbis)
                header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() && header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte() ->
                    DetectedFormat("ogg", "audio/ogg")

                // RIFF WAV
                header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() && header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() ->
                    DetectedFormat("wav", "audio/wav")

                // EBML (WebM / Opus)
                header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() && header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte() ->
                    DetectedFormat("ogg", "audio/ogg")

                else -> DetectedFormat("m4a", "audio/mp4")
            }
        }.getOrDefault(DetectedFormat("m4a", "audio/mp4"))
    }

    internal suspend fun prepare(
        context: Context,
        song: Song,
        qualityOverride: DownloadQuality? = null,
    ): Prepared = withContext(Dispatchers.IO) {
        // Downloads preserve the exact item the listener picked. Catalogue
        // matching is a manual playback action and must not silently change a
        // download or its filename.
        val track = song
        // Read once, here, for the whole of this track. Both routes below
        // and the re-resolve inside [Downloader.fetch] have to agree on
        // which rung they are fetching, and re-reading the setting per call
        // would let a change made mid-download splice two renditions into
        // one file.
        val quality = qualityOverride ?: AppSettings.downloadQuality.value

        // Asked before the lookup rather than after it, unlike the check on the
        // route's own filename below. A file already sitting in Music under a
        // lossless extension is the answer to the whole question, and spending
        // a twenty-second module search to arrive at a name we could have
        // guessed is the difference between re-running a 300-track queue in
        // seconds and re-running it in hours. Only the extensions that can only
        // be lossless are worth guessing at: an `.m4a` may be this app's ALAC
        // or its AAC, and adopting the wrong one would quietly answer a request
        // for lossless with a transcode.
        if (quality.keepsLossless) {
            LOSSLESS_EXTENSIONS.firstNotNullOfOrNull { extension ->
                adoptableExisting(
                    context, DownloadStore.fileNameFor(track, extension), track, song.videoId,
                )
            }?.let { uri ->
                return@withContext Prepared(song.videoId, track, route = null, alreadyAt = uri)
            }
        }

        val explicitOption = chosenFormatForTrack[song.videoId]

        // 0. Check if track is 100% cached in AudioCache -> export directly without network,
        // unless the user explicitly picked a different format (e.g. FLAC over cached Opus).
        val cachedEntry = AudioCache.findFullyCachedEntry(song.videoId)
        if (cachedEntry != null && cachedEntry.spans.isNotEmpty()) {
            val format = detectAudioFormat(cachedEntry.spans.first())
            val matchesExplicit = explicitOption == null ||
                (explicitOption.isLossless == (format.extension == "flac"))
            if (matchesExplicit) {
                val effectiveTrack = track.copy(
                    title = track.title.takeIf { it.isNotBlank() && it != "Unknown Title" } ?: cachedEntry.title ?: track.title,
                    artist = track.artist.takeIf { it.isNotBlank() && it != "Unknown Artist" } ?: cachedEntry.artist ?: track.artist,
                    albumName = track.albumName ?: cachedEntry.album,
                    thumbnailUrl = track.thumbnailUrl ?: cachedEntry.artUri,
                )
                val route = Route(
                    extension = format.extension,
                    mimeType = format.mimeType,
                    describe = "Offline cache export (${cachedEntry.totalBytes / 1024} KB)",
                    downloadFormat = "OFFLINE",
                    taggable = true,
                    write = { sink, onProgress ->
                        var written = 0L
                        val total = cachedEntry.totalBytes.coerceAtLeast(1L)
                        val buffer = ByteArray(64 * 1024)
                        for (file in cachedEntry.spans) {
                            file.inputStream().use { input ->
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    sink.write(buffer, 0, read)
                                    written += read
                                    onProgress(written, total)
                                }
                            }
                        }
                    }
                )
                return@withContext Prepared(song.videoId, effectiveTrack, route = route, alreadyAt = null, isFromCache = true)
            }
        }

        val route = if (explicitOption != null) {
            routeForOption(context, track, explicitOption)
        } else {
            routeFor(context, track, quality)
        }
        Log.d(TAG, "downloading ${song.videoId} as .${route.extension} (${route.describe}, ${quality.label})")
        Prepared(song.videoId, track, route = route, alreadyAt = null)
    }

    /**
     * What [prepare] worked out, ready for a transfer to be run against it.
     *
     * [videoId] rides along so a look-ahead can be checked against the track
     * actually taken off the queue: the two diverge whenever something is
     * cancelled while its route is being resolved, and a plan applied to the
     * wrong track would write one song's bytes under another's name.
     */
    internal class Prepared(
        val videoId: String,
        /** The catalogue track behind the row, which may not be the row. */
        val track: Song,
        /** Null when [alreadyAt] answered the question instead. */
        val route: Route?,
        /** A file already in Music that is this download, if there is one. */
        val alreadyAt: Uri?,
        val isFromCache: Boolean = false,
    )

    /**
     * Whether an existing file may be adopted as [trackIds]' download.
     * A file recorded under other ids belongs to that track, however
     * well its filename matches this one. An unrecorded file (registry
     * lost) is adoptable unless its duration positively disagrees with
     * the track's — same artist/title, different recording.
     */
    internal fun adoptionDecision(
        recordedIds: Set<String>,
        trackIds: Set<String>,
        expectedDurationMs: Long?,
        fileDurationMs: Long?,
    ): Boolean {
        if (recordedIds.isNotEmpty()) return recordedIds.any { it in trackIds }
        val expected = expectedDurationMs?.takeIf { it > 0L } ?: return true
        val actual = fileDurationMs?.takeIf { it > 0L } ?: return true
        val tolerance = maxOf(3_000L, expected / 50L)
        return kotlin.math.abs(actual - expected) <= tolerance
    }

    private fun fileDurationMs(context: Context, uri: Uri): Long? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            if (uri.scheme == "file") {
                retriever.setDataSource(uri.path)
            } else {
                retriever.setDataSource(context, uri)
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0L }
        } finally {
            retriever.release()
        }
    }.getOrNull()

    /** [uri] if it may be adopted for this track, else null. */
    private fun adoptable(
        context: Context,
        uri: Uri,
        trackIds: Set<String>,
        expectedDurationMs: Long?,
    ): Uri? {
        val uriString = uri.toString()
        val recordedIds = _saved.value.filterValues { it == uriString }.keys +
            _savedMetadata.value.filterValues { it.uri == uriString }.keys
        val fileDuration = if (recordedIds.isEmpty()) {
            fileDurationMs(context, uri)
        } else {
            null
        }
        return uri.takeIf {
            adoptionDecision(recordedIds, trackIds, expectedDurationMs, fileDuration)
        }
    }

    /**
     * The existing file that is this download under [plainName] or its
     * disambiguated form, if either may be adopted.
     */
    private fun adoptableExisting(
        context: Context,
        plainName: String,
        track: Song,
        askedId: String,
    ): Uri? {
        val trackIds = setOf(askedId, track.videoId)
        val expected = track.durationMillis().takeIf { it > 0L }
        val names = listOf(
            plainName,
            DownloadStore.disambiguatedFileName(plainName, track.videoId),
        )
        return names.firstNotNullOfOrNull { name ->
            DownloadStore.existing(context, name)?.let { uri ->
                adoptable(context, uri, trackIds, expected)
            }
        }
    }

    /**
     * Fetch the bytes [plan] points at and publish them.
     *
     * Owns the destination from end to end: every exit out of here either
     * commits or aborts, so a caller is free to call it a second time with a
     * freshly resolved plan without the first attempt leaving anything behind.
     */
    private suspend fun transfer(
        context: Context,
        song: Song,
        plan: Prepared,
        reuseExistingPart: Boolean = false,
    ) {
        val id = song.videoId
        val track = plan.track

        // Already there from a previous run the record lost track of — adopt it
        // rather than writing a second copy beside it.
        plan.alreadyAt?.let { uri ->
            currentCoroutineContext().ensureActive()
            remember(song, track, uri)
            if (plan.isFromCache) {
                AudioCache.discardMediaId(id)
            }
            DownloadSession.done(id)
            clear(id)
            return
        }
        val route = plan.route ?: error("Nothing to download")

        var pending: DownloadStore.Pending? = null
        var lyrics: Deferred<LyricsTag.Embeddable?>? = null
        var artwork: Deferred<MediaTagger.Artwork?>? = null
        try {
            coroutineScope {
                // Started before the transfer rather than after it, so four lyric
                // services are being raced while the bytes are already moving. Done
                // after the commit instead, every download would pay the slowest of
                // them in dead time — and it is a *suspending* wait, so it would sit
                // in the one stretch of this function that has no way back: past the
                // commit, [pending] is null and a cancellation there would abandon a
                // finished file that nothing has recorded yet. Awaited below while
                // there is still a pending destination to abort.
                //
                // [LyricsTag.forTrack] is contracted not to throw for anything but
                // cancellation, and that contract is load-bearing here: this is a
                // plain child of the scope, so a failure inside it would cancel the
                // download it was only meant to decorate.
                // HLS has no tag container, but its private offline package has
                // sidecars for exactly the same lyrics and full-resolution cover.
                if (route.taggable && MediaTagger.carriesTags(route.extension)) {
                    lyrics = async { LyricsTag.forTrack(track) }
                }
                // Artwork is fetched for every route, taggable or not: an
                // Opus/MP3 download cannot carry the cover in a container
                // Android reliably reads back, so the per-track sidecar
                // persisted below is the only cover its row will ever
                // have offline. Gating this on carriesTags is what left
                // downloaded Opus tracks with a generic note.
                if (!track.thumbnailUrl.isNullOrBlank()) {
                    artwork = async { MediaTagger.artworkFor(context, track) }
                }

                val plainName = DownloadStore.fileNameFor(track, route.extension)
                val alreadyThere = adoptableExisting(context, plainName, track, id)
                if (alreadyThere != null) {
                    val name = plainName
                    Log.d(TAG, "$name is already in Music; adopting it")
                    currentCoroutineContext().ensureActive()
                    remember(song, track, alreadyThere)
                    if (plan.isFromCache) {
                        AudioCache.discardMediaId(id)
                    }
                    DownloadSession.done(id)
                    clear(id)
                    return@coroutineScope
                }

                // Plain name free, or taken by a different track: in the
                // second case write beside it under the identity token,
                // never adopt or overwrite the other track's file.
                val name = generateSequence(0) { it + 1 }
                    .map { attempt ->
                        when (attempt) {
                            0 -> plainName
                            1 -> DownloadStore.disambiguatedFileName(
                                plainName, track.videoId,
                            )
                            else -> DownloadStore.disambiguatedFileName(
                                plainName, track.videoId + ":" + attempt,
                            )
                        }
                    }
                    .first { DownloadStore.existing(context, it) == null }
                val destination = DownloadStore.begin(
                    context = context,
                    name = name,
                    mimeType = route.mimeType,
                    song = track,
                    reuseExistingPart = reuseExistingPart && route.directUrl != null,
                    // Stable per track across attempts (so a retry can
                    // resume its own partial), distinct per videoId (so a
                    // same-named track downloading beside it cannot share
                    // or truncate the staging file).
                    partToken = id,
                )
                pending = destination
                // Distinct + throttled at the publish site, on top of
                // Downloader's own coalescing: routes that write through
                // here without Downloader (cache copies, HLS packages)
                // can call back per buffer, and every publish copies the
                // active map and republishes the session list. A publish
                // is due on the first callback, on completion, when the
                // fraction moves at least half a percent, or after 200ms
                // so a slow transfer still ticks. Completion, failure
                // (fail()) and removal (clear()) bypass this entirely and
                // publish immediately, as before.
                var lastPublishedFraction = -1f
                var lastPublishedAtNanos = 0L
                val onProgress: (Long, Long) -> Unit = { written, total ->
                    val fraction = if (total > 0L) (written.toFloat() / total).coerceIn(0f, 1f) else 0f
                    val now = System.nanoTime()
                    val due = lastPublishedFraction < 0f ||
                        fraction >= 1f ||
                        fraction < lastPublishedFraction ||
                        fraction - lastPublishedFraction >= 0.005f ||
                        now - lastPublishedAtNanos >= 200_000_000L
                    if (due && fraction != lastPublishedFraction) {
                        lastPublishedFraction = fraction
                        lastPublishedAtNanos = now
                        _active.update { it + (id to DownloadState.Running(fraction)) }
                        DownloadSession.running(id, fraction)
                    }
                }
                if (route.directUrl != null) {
                    Downloader.fetchDirectToPart(
                        url = route.directUrl,
                        headers = route.directHeaders,
                        partFile = destination.partFile,
                        expectedExtension = route.extension,
                        onProgress = onProgress,
                    )
                } else {
                    destination.openStream().use { sink ->
                        route.write(sink, onProgress)
                    }
                    Downloader.verifyAudioPartFile(destination.partFile, route.extension)
                }
                val words = bestEffort { lyrics?.await() }.getOrNull()
                val cover = bestEffort { artwork?.await() }.getOrNull()
                // Post-download tagging & artwork persistence are best-effort:
                // if OEM storage or tagger fails at 95%, keep the downloaded audio file.
                bestEffort {
                    MediaTagger.embed(context, destination.tagUri, track, route.extension, words, cover)
                }.onFailure { err ->
                    Log.w(TAG, "post-download tagging failed for $name (keeping audio): ${err.message}")
                }
                val artworkUri = bestEffort {
                    MediaTagger.persistArtwork(context, track.thumbnailUrl, cover, track.videoId)
                }.getOrNull()
                // Last cancellation point before publish: commit+record
                // then run together, so a cancel cannot land between a
                // published file and the record that names it.
                currentCoroutineContext().ensureActive()
                val savedUri = destination.commit()
                pending = null
                remember(song, track, savedUri, route.downloadFormat, artworkUri)
                if (plan.isFromCache) {
                    AudioCache.discardMediaId(id)
                }
                DownloadSession.done(id)
                clear(id)
                Log.d(TAG, "saved $name")
            }
        } catch (e: Throwable) {
            val keepPartial = e !is CancellationException &&
                e !is InvalidFlacHeaderException &&
                !(e is DownloadHttpException && e.code == 416) &&
                e.isTransientDownloadFailure()
            pending?.abort(keepPartial = keepPartial)
            throw e
        } finally {
            // Every exit needs this, not just the failing ones: the adopt-it
            // path above returns with the lookup still in flight, and
            // [coroutineScope] does not return while a child of it is running —
            // so an unwaited job would hold the whole queue up for the length of
            // a lyrics search per already-downloaded track.
            lyrics?.cancel()
            artwork?.cancel()
        }
    }

    /**
     * One resolved download: what to call the file, what to tell the store it
     * is, and how to fill it.
     *
     * Exists so [run] has one linear body rather than two nearly-identical
     * ones. Everything after the bytes are chosen — the duplicate check, the
     * pending row, the commit, the tagging, the abort on failure — is the same
     * work whichever server the audio came from, and the two routes differ only
     * in these four answers.
     */
    internal class Route(
        val extension: String,
        val mimeType: String,
        /** For the log line, so a download's provenance is on the record. */
        val describe: String,
        /** Short premium-rendition badge shown only in UMtify's Downloads list. */
        val downloadFormat: String? = null,
        val taggable: Boolean = true,
        val directUrl: String? = null,
        val directHeaders: Map<String, String> = emptyMap(),
        val write: suspend (OutputStream, (written: Long, total: Long) -> Unit) -> Unit,
    )

    /**
     * Where this download's bytes are coming from.
     *
     * A configured source gets asked first, and YouTube is what happens when
     * none of them can serve it — see [SourceResolver.forDownload] for what
     * "can" means, which is narrower here than it is for playback.
     *
     * @param quality read once by the caller and passed down, so that a setting
     *   changed while this track is in the queue applies to the next one rather
     *   than to the middle of this one. [Downloader.fetch] resolves again after
     *   a mid-download refusal and has to ask for the same rung it started on.
     */
    private suspend fun routeFor(context: Context, track: Song, quality: DownloadQuality): Route {
        val sourceAnswer = fromSources(track, quality)
        // A source naming a local file outside the app's own roots is
        // declined outright (falling through to the other routes), never
        // copied and never handed to the HTTP fetcher as a file:// URL.
        val sourceLocalFile = sourceAnswer?.first?.url
            ?.takeIf { isLocalDownloadUrl(it) }
            ?.let { allowedLocalFile(context, it) }
        val sourceLocalRejected = sourceAnswer != null &&
            isLocalDownloadUrl(sourceAnswer.first.url) && sourceLocalFile == null
        if (sourceLocalRejected) {
            Log.w(TAG, "declining local file outside app storage for ${track.videoId}")
        }
        if (!sourceLocalRejected && sourceAnswer != null && (sourceAnswer.first.format.isDolbyAtmos || sourceAnswer.first.format.isLossless == true)) {
            val (stream, storable) = sourceAnswer
            if (isLocalDownloadUrl(stream.url)) {
                val localFile = sourceLocalFile!!
                return Route(
                    extension = storable.extension,
                    mimeType = storable.mimeType,
                    describe = stream.format.summary,
                    downloadFormat = stream.format.downloadBadge(),
                    taggable = true,
                    write = { sink, onProgress ->
                        copyLocalFile(localFile, sink, onProgress)
                    },
                )
            }
            val dash = OfflineDash.handles(stream.url)
            val hls = stream.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
            val packaged = hls || dash
            if (packaged && storable.extension in ManifestFile.EXTENSIONS) {
                return Route(
                    extension = storable.extension,
                    mimeType = storable.mimeType,
                    describe = "${stream.format.summary} (assembled from ${if (dash) "DASH" else "HLS"})",
                    downloadFormat = stream.format.downloadBadge(),
                    write = { sink, onProgress ->
                        ManifestFile.write(
                            context.cacheDir, stream.url, stream.headers, dash,
                            storable.extension, sink, onProgress,
                        )
                    },
                )
            }
            if (packaged) {
                // Music/UMtify is the only destination, and a manifest whose
                // codec the assembler can't file has no single-file form to
                // put there. Decline it and let the routes below answer,
                // rather than saving a private package the folder (and the
                // Downloads count) would never see.
                Log.d(TAG, "can't file a .${storable.extension} manifest in ${DownloadStore.RELATIVE_PATH}; falling through for ${track.videoId}")
            } else {
                return Route(
                    extension = storable.extension,
                    mimeType = storable.mimeType,
                    describe = stream.format.summary,
                    downloadFormat = stream.format.downloadBadge(),
                    taggable = true,
                    directUrl = stream.url,
                    directHeaders = stream.headers,
                    write = { sink, onProgress ->
                        Downloader.fetchDirect(stream.url, stream.headers, sink, onProgress)
                    },
                )
            }
        }
        if (quality.keepsLossless && SourceRegistry.isAnyAddonEnabledForDownload()) {
            val lossless = bestEffort {
                withTimeoutOrNull(6000L) {
                    LosslessAudioProvider.resolveLosslessTrack(
                        title = track.title,
                        artist = track.artist,
                        durationSec = (track.durationMillis() / 1000).toInt().takeIf { it > 0 },
                        forDownload = true,
                        isrc = track.isrc,
                    )
                }
            }.getOrNull()
            if (lossless != null && lossless.streamUrl.isNotBlank()) {
                val streamFormat = StreamFormat(
                    codec = "flac",
                    bitDepth = lossless.bitDepth,
                    sampleRateHz = lossless.sampleRate,
                )
                val dash = OfflineDash.handles(lossless.streamUrl)
                val hls = lossless.streamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
                val packaged = hls || dash
                if (isLocalDownloadUrl(lossless.streamUrl)) {
                    val localFile = allowedLocalFile(context, lossless.streamUrl)
                    if (localFile != null) {
                        return Route(
                            extension = "flac",
                            mimeType = "audio/flac",
                            describe = streamFormat.summary,
                            downloadFormat = streamFormat.downloadBadge(),
                            taggable = true,
                            write = { sink, onProgress ->
                                copyLocalFile(localFile, sink, onProgress)
                            },
                        )
                    }
                    Log.w(TAG, "declining lossless local file outside app storage for ${track.videoId}")
                } else if (packaged) {
                    return Route(
                        extension = "flac",
                        mimeType = "audio/flac",
                        describe = "${streamFormat.summary} (assembled from ${if (dash) "DASH" else "HLS"})",
                        downloadFormat = streamFormat.downloadBadge(),
                        write = { sink, onProgress ->
                            ManifestFile.write(
                                context.cacheDir, lossless.streamUrl, emptyMap(), dash,
                                "flac", sink, onProgress,
                            )
                        },
                    )
                } else {
                    return Route(
                        extension = "flac",
                        mimeType = "audio/flac",
                        describe = streamFormat.summary,
                        downloadFormat = streamFormat.downloadBadge(),
                        taggable = true,
                        directUrl = lossless.streamUrl,
                        write = { sink, onProgress ->
                            Downloader.fetchDirect(lossless.streamUrl, emptyMap(), sink, onProgress)
                        },
                    )
                }
            }
        }
        if (quality.keepsLossless && ExtensionManager.activeDownloadExtensions().isNotEmpty()) {
            val extStream = bestEffort {
                withTimeoutOrNull(6000L) {
                    val trackInfo = TrackInfo(
                        id = track.isrc ?: track.videoId,
                        uri = "",
                        title = LosslessAudioProvider.cleanTrackTitle(track.title),
                        artist = LosslessAudioProvider.primaryArtistName(LosslessAudioProvider.cleanTrackTitle(track.artist)),
                        artists = track.artist.split(',', '&').map { it.trim() }.filter { it.isNotBlank() },
                        album = track.albumName.orEmpty(),
                        durationMs = track.durationMillis(),
                        isrc = track.isrc,
                    )
                    ExtensionManager.queryDownloadSources(
                        trackInfo, quality = "hi-res", timeoutMs = 5500L,
                        onDiagnostic = { line ->
                            Log.w(TAG, "extension download: $line")
                        },
                    )
                }
            }.getOrNull()?.let { answers -> bestExtensionDownloadFile(answers) }
            if (extStream != null) {
                val manifest = extStream.manifest
                val url = extStream.url
                if (extStream.format == "dash-flac" && !manifest.isNullOrBlank()) {
                    // Parser-validated base64 MPD only; a manifest
                    // URL is never passed verbatim to a fetcher.
                    val streamUrl = "data:application/dash+xml;base64,$manifest"
                    val badge = extensionFileBadge(extStream)
                    return Route(
                        extension = "flac",
                        mimeType = "audio/flac",
                        describe = "FLAC (DASH remux from extension)",
                        downloadFormat = badge,
                        taggable = true,
                        write = { sink, onProgress ->
                            val tmpFile = File.createTempFile("dashflac-", ".flac", context.cacheDir)
                            try {
                                val ok = DashFlacRemux.download(
                                    streamUrlOrManifest = streamUrl,
                                    outFile = tmpFile,
                                    headers = extStream.headers,
                                    onProgress = { frac -> onProgress((frac * tmpFile.length()).toLong(), tmpFile.length()) },
                                )
                                if (!ok || !tmpFile.isFile || tmpFile.length() < 44) throw IllegalStateException("DASH FLAC remux failed")
                                tmpFile.inputStream().use { input ->
                                    val buf = ByteArray(64 * 1024)
                                    val total = tmpFile.length()
                                    var written = 0L
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        sink.write(buf, 0, n)
                                        written += n
                                        onProgress(written, total)
                                    }
                                }
                            } finally {
                                tmpFile.delete()
                            }
                        },
                    )
                } else if (!url.isNullOrBlank()) {
                    // Format-true badge/extension/mime: an ALAC or
                    // WAV or claimed-lossless file is never filed
                    // or badged as FLAC.
                    val badge = extensionFileBadge(extStream)
                    val fileExt = extensionFileExtension(extStream, url)
                    val fileMime = DownloadStore.mimeForExtension(fileExt)
                    if (isLocalDownloadUrl(url)) {
                        val localFile = allowedLocalFile(context, url)
                        if (localFile != null) {
                            return Route(
                                extension = fileExt,
                                mimeType = fileMime,
                                describe = "$badge from extension",
                                downloadFormat = badge,
                                taggable = true,
                                write = { sink, onProgress ->
                                    copyLocalFile(localFile, sink, onProgress)
                                },
                            )
                        }
                        Log.w(TAG, "declining extension local file outside app storage for ${track.videoId}")
                    } else {
                        return Route(
                            extension = fileExt,
                            mimeType = fileMime,
                            describe = "$badge from extension",
                            downloadFormat = badge,
                            taggable = true,
                            directUrl = url,
                            directHeaders = extStream.headers,
                            write = { sink, onProgress ->
                                Downloader.fetchDirect(url, extStream.headers, sink, onProgress)
                            },
                        )
                    }
                }
            }
        }
        sourceAnswer?.let { (stream, storable) ->
            if (sourceLocalRejected) return@let
            if (isLocalDownloadUrl(stream.url)) {
                val localFile = sourceLocalFile!!
                return Route(
                    extension = storable.extension,
                    mimeType = storable.mimeType,
                    describe = stream.format.summary,
                    downloadFormat = stream.format.downloadBadge(),
                    taggable = true,
                    write = { sink, onProgress ->
                        copyLocalFile(localFile, sink, onProgress)
                    },
                )
            }
            // A manifest is an index, not audio. Whichever kind it is, fetching
            // it as a file writes the index into something named `.flac` —
            // which is exactly what a `.mpd` did until [OfflineDash] existed:
            // a 2.7 KB download that reported success and could never play.
            // Read off the URL rather than off `stream.format`, which describes
            // the audio inside and says nothing about the envelope.
            val dash = OfflineDash.handles(stream.url)
            val hls = stream.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
            val packaged = hls || dash
            // A manifest's segments are joined back into one ordinary file —
            // see [ManifestFile] — exported or not, so a lossless download is
            // a `.flac` wherever it lands. Exports used to decline manifests
            // instead, which meant YouTube: Tidal serves every lossless tier
            // as a manifest, so an exporting user heard FLAC and saved 131kbps
            // AAC. Only a codec the assembler can't file falls through to
            // YouTube below: Music/UMtify is the only destination, and a
            // private package is not a file in it.
            if (packaged && storable.extension in ManifestFile.EXTENSIONS) {
                return Route(
                    extension = storable.extension,
                    mimeType = storable.mimeType,
                    describe = "${stream.format.summary} (assembled from ${if (dash) "DASH" else "HLS"})",
                    downloadFormat = stream.format.downloadBadge(),
                    write = { sink, onProgress ->
                        ManifestFile.write(
                            context.cacheDir, stream.url, stream.headers, dash,
                            storable.extension, sink, onProgress,
                        )
                    },
                )
            }
            if (packaged) {
                Log.d(TAG, "can't file a .${storable.extension} manifest in ${DownloadStore.RELATIVE_PATH}; taking YouTube for ${track.videoId}")
                return@let
            }
            return Route(
                extension = storable.extension,
                mimeType = storable.mimeType,
                describe = stream.format.summary,
                downloadFormat = stream.format.downloadBadge(),
                taggable = true,
                directUrl = stream.url,
                directHeaders = stream.headers,
                write = { sink, onProgress ->
                    Downloader.fetchDirect(stream.url, stream.headers, sink, onProgress)
                },
            )
        }
        // MediaStore.Audio refuses audio/webm on affected Android versions.
        // Pin downloads to AAC-in-MP4 so public storage / MediaStore works cleanly.
        val requireM4a = true
        val stream = StreamResolver.resolveForDownload(track.videoId, quality.maxKbps, requireM4a)
        return Route(
            extension = stream.downloadExtension,
            mimeType = stream.downloadMimeType,
            describe = "${stream.kbps}kbps ${stream.mimeType}",
            downloadFormat = youtubeDownloadBadge(stream.downloadExtension, stream.kbps),
            write = { sink, onProgress ->
                Downloader.fetch(track.videoId, stream, quality.maxKbps, requireM4a, sink, onProgress)
            },
        )
    }

    /**
     * [runCatching] that does not swallow cancellation. A cancelled
     * download whose lyrics/artwork/provider lookup was wrapped in plain
     * runCatching carried on to commit and record a file the user had
     * called off; only genuine failures are best-effort here.
     */
    private suspend inline fun <T> bestEffort(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }

    /**
     * The best lossless extension download file across every
     * answer, by the existing quality rules ([LosslessPolicy]
     * tier rank, then installed order, then format comparison) —
     * not the first lossless file in installed order. The bulk
     * query already keeps completed answers when one extension
     * hangs; this picks the winner among them.
     */
    internal fun bestExtensionDownloadFile(
        answers: List<Pair<
            com.music.bitchord.extensions.InstalledExtension,
            List<com.music.bitchord.extensions.DownloadFile>,
            >>,
    ): com.music.bitchord.extensions.DownloadFile? {
        val candidates = answers.flatMapIndexed { index, (_, files) ->
            files.filter { it.lossless }.map { file ->
                com.music.bitchord.data.sources.LosslessPolicy.Candidate(
                    stream = SourceStream(
                        url = file.url ?: file.manifest.orEmpty(),
                        format = StreamFormat(
                            codec = if (file.format == "dash-flac") {
                                "flac"
                            } else {
                                file.format
                            },
                            kbps = file.bitrateKbps,
                            bitDepth = file.bitDepth,
                            sampleRateHz = file.sampleRate,
                            sizeBytes = file.sizeHint,
                        ),
                    ),
                    sourceRank = index,
                ) to file
            }
        }
        if (candidates.isEmpty()) return null
        val best = com.music.bitchord.data.sources.LosslessPolicy.best(
            candidates.map { it.first },
            wantsAtmos = false,
            prefersHiRes = true,
        ) ?: return null
        return candidates.first { it.first === best }.second
    }

    /** Format-true badge for an extension download file. */
    internal fun extensionFileBadge(
        file: com.music.bitchord.extensions.DownloadFile,
    ): String {
        val codecBadge = when (file.format) {
            "dash-flac" -> "FLAC"
            "lossless" -> "Lossless"
            else -> file.format.uppercase(java.util.Locale.ROOT)
        }
        val parts = mutableListOf(codecBadge)
        file.bitDepth?.takeIf { it in 8..64 }?.let { parts += "$it-bit" }
        file.sampleRate?.takeIf { it in 8_000..768_000 }?.let {
            val khz = it / 1000f
            parts += if (khz % 1f == 0f) "${khz.toInt()} kHz" else "$khz kHz"
        }
        if (parts.size == 1) {
            file.bitrateKbps?.takeIf { it in 8..20_000 }?.let { parts += "$it kbps" }
        }
        return parts.joinToString(" · ")
    }

    /** File extension for an extension download file, format-true. */
    internal fun extensionFileExtension(
        file: com.music.bitchord.extensions.DownloadFile,
        url: String,
    ): String = when (file.format) {
        "dash-flac" -> "flac"
        "alac" -> "m4a"
        "lossless" -> url.substringBefore('?')
            .substringAfterLast('.', "")
            .lowercase(java.util.Locale.ROOT)
            .takeIf { it in setOf("flac", "m4a", "wav", "aiff", "ape", "wv") }
            ?: "lossless"
        else -> file.format
    }

    /** Whether [raw] names a local file rather than a network stream. */
    internal fun isLocalDownloadUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.startsWith("file://", ignoreCase = true) || trimmed.startsWith("/")
    }

    /**
     * Canonical roots a provider-supplied local file may live under: the
     * app's own cache/files (internal and external) and the canonical
     * download folder. Captured at [init] because the format resolver,
     * which lists provider rows, has no Context of its own. Empty until
     * then, which rejects every local file — the safe direction.
     */
    @Volatile
    private var localFileRoots: List<File> = emptyList()

    @Suppress("DEPRECATION")
    private fun rememberLocalFileRoots(context: Context) {
        val roots = mutableListOf<File>()
        roots += context.cacheDir
        roots += context.filesDir
        context.externalCacheDir?.let { roots += it }
        runCatching { context.getExternalFilesDirs(null) }
            .getOrNull()?.filterNotNull()?.let { roots += it }
        runCatching { context.externalMediaDirs }
            .getOrNull()?.filterNotNull()?.let { roots += it }
        roots += File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            DownloadStore.FOLDER,
        )
        localFileRoots = roots.mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
            .distinctBy { it.path }
    }

    /**
     * The file [rawUrl] names, only when its canonical path sits strictly
     * inside an allowed root. An addon/extension/option URL is provider
     * input: without this, `file:///data/data/...` (or a symlink or `..`
     * escaping the cache) would be copied into Music/UMtify on its say-so.
     * The internal AudioCache export never passes through here — it copies
     * cache spans the app itself wrote.
     */
    internal fun allowedLocalFile(rawUrl: String): File? {
        val trimmed = rawUrl.trim()
        val file = when {
            trimmed.startsWith("file://", ignoreCase = true) -> runCatching {
                val uri = java.net.URI(trimmed)
                val host = uri.host
                if (!host.isNullOrEmpty() && !host.equals("localhost", ignoreCase = true)) {
                    return null
                }
                File(uri)
            }.getOrNull() ?: return null
            trimmed.startsWith("/") -> File(trimmed)
            else -> return null
        }
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return null
        val roots = localFileRoots
        if (roots.isEmpty()) return null
        return canonical.takeIf { candidate ->
            roots.any { root -> candidate.path.startsWith(root.path + File.separator) }
        }
    }

    private fun allowedLocalFile(context: Context, rawUrl: String): File? {
        rememberLocalFileRoots(context)
        return allowedLocalFile(rawUrl)
    }

    private fun copyLocalFile(file: File, sink: OutputStream, onProgress: (Long, Long) -> Unit) {
        if (!file.isFile || file.length() <= 0L) {
            throw IllegalStateException("Extension stream file not found")
        }
        val total = file.length()
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var written = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                sink.write(buf, 0, n)
                written += n
                onProgress(written, total)
            }
        }
    }

    /**
     * The stream to keep for [track] from a configured source, with how to file
     * it — or null, which is not a failure, just YouTube's turn.
     *
     * Usually a bit-exact one; not always. [SourceResolver.forDownload] falls
     * back to the best lossy copy any enabled source holds when nothing has the
     * recording losslessly, and only gives up on the sources entirely when what
     * they offer would not beat YouTube's own AAC. Which of those happened is
     * the resolver's business — from here it is a URL and a codec either way.
     *
     * Bounded, because a module search waits on every backend it has (see
     * `ModuleSource.SEARCH_PATIENT_MS`) and does that once per query the matcher
     * offers. For a track no module holds, that is the whole queue stopped for
     * the better part of a minute on the way to a download that was always
     * going to be YouTube's. `PlaybackService.SUBSTITUTE_TIMEOUT_MS` bounds the
     * same search for the same reason.
     *
     * The [DownloadStore.storable] check belongs here rather than inside the
     * resolver: the resolver's job is finding the best audio, and whether this
     * device will keep a file of that codec is a question about Android.
     *
     * @param quality pinned by [run] for the whole of this track. Passed on to
     *   the resolver rather than left to it, so that the twenty seconds this may
     *   spend searching cannot be a window in which the setting changes and the
     *   two halves of one decision disagree.
     */
    private suspend fun fromSources(
        track: Song,
        quality: DownloadQuality,
    ): Pair<SourceStream, DownloadStore.Storable>? {
        // Wrapped so the two ways this can come back empty stay apart in the
        // log. `withTimeoutOrNull` collapses them into one null, and the
        // difference is the whole diagnosis: "no enabled source holds this
        // recording" is a fact about the track, and "the clock ran out" is a
        // fact about [SOURCE_LOOKUP_MS] — which is what silently sent a whole
        // Lossless queue to YouTube's AAC while the log said nothing at all.
        var timedOut = true
        val stream = withTimeoutOrNull(SOURCE_LOOKUP_MS) {
            try {
                SourceResolver.forDownload(
                    TrackMatcher.targetOf(track),
                    SourceResolver.requestForDownload(quality),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "source lookup failed for ${track.videoId}: ${e.message}")
                null
            }.also { timedOut = false }
        }
        if (stream == null) {
            if (timedOut) {
                Log.w(
                    TAG,
                    "source lookup for ${track.videoId} ran past ${SOURCE_LOOKUP_MS}ms; " +
                        "downloading it from YouTube instead of ${quality.label}",
                )
            }
            return null
        }

        val storable = DownloadStore.storable(stream.format.codec)
        if (storable == null) {
            Log.d(TAG, "nothing to file a '${stream.format.codec}' as; taking YouTube for ${track.videoId}")
            return null
        }
        return stream to storable
    }

    /** Back to "not downloaded" — used for success, where [saved] takes over, and for cancellation. */
    private fun clear(videoId: String) {
        chosenFormatForTrack.remove(videoId)
        _active.update { it - videoId }
    }

    private fun fail(videoId: String, reason: String) {
        val failedOption = chosenFormatForTrack[videoId]
        val prev = failedFormatsForTrack[videoId] ?: emptySet()
        val updated = if (failedOption != null) prev + failedOption.id else prev
        failedFormatsForTrack[videoId] = updated
        _active.update { it + (videoId to DownloadState.Failed(reason, updated)) }
        DownloadSession.failed(videoId, reason, updated)
    }

    private fun routeForOption(context: Context, track: Song, option: DownloadFormatOption): Route {
        val streamUrl = com.music.bitchord.data.LosslessAudioProvider.forceHttps(option.streamUrl)
        val manifestMime = com.music.bitchord.playback.StreamContainer.manifestMimeOf(streamUrl)
        val dash = OfflineDash.handles(streamUrl) || manifestMime == androidx.media3.common.MimeTypes.APPLICATION_MPD
        val hls = streamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
            manifestMime == androidx.media3.common.MimeTypes.APPLICATION_M3U8
        val packaged = hls || dash
        val ext = option.fileExtension
        // Per-extension, from the one table: mp3/wav/aiff/ogg used to fall
        // through to audio/webm here and be filed under a type they are not.
        val mime = DownloadStore.mimeForExtension(ext)
        val badge = when {
            option.isDolbyAtmos || option.id.startsWith("dolby_atmos") -> "Dolby Atmos"
            // Codec-true: ALAC/WAV/claimed-lossless never badge FLAC,
            // and a depth is named only when stated.
            option.isLossless -> {
                val codecBadge = when (option.codec.lowercase(java.util.Locale.ROOT)) {
                    "lossless" -> "Lossless"
                    else -> option.codec.uppercase(java.util.Locale.ROOT)
                }
                val parts = mutableListOf(codecBadge)
                option.bitDepth?.takeIf { it in 8..64 }?.let { parts += "$it-bit" }
                option.sampleRateHz?.takeIf { it in 8_000..768_000 }?.let {
                    val khz = it / 1000f
                    parts += if (khz % 1f == 0f) "${khz.toInt()} kHz" else "$khz kHz"
                }
                parts.joinToString(" · ")
            }
            // Known kbps only; never stamp a default rate on a
            // file whose bitrate nobody measured.
            ext == "m4a" -> option.bitrateKbps?.takeIf { it > 0 }
                ?.let { "AAC · $it kbps" } ?: "AAC"
            else -> option.bitrateKbps?.takeIf { it > 0 }
                ?.let { "OPUS · $it kbps" } ?: "OPUS"
        }
        val effectiveHeaders = when {
            option.headers.isNotEmpty() -> if (option.headers.any { it.key.equals("User-Agent", ignoreCase = true) }) {
                option.headers
            } else {
                option.headers + ("User-Agent" to com.music.bitchord.data.LosslessAudioProvider.BROWSER_USER_AGENT)
            }
            streamUrl.contains("googlevideo.com") -> StreamResolver.mediaHeadersFor(streamUrl)
            else -> mapOf("User-Agent" to com.music.bitchord.data.LosslessAudioProvider.BROWSER_USER_AGENT)
        }
        if (isLocalDownloadUrl(streamUrl)) {
            val localFile = allowedLocalFile(context, streamUrl)
                ?: error("This format points at a local file outside app storage")
            return Route(
                extension = ext,
                mimeType = mime,
                describe = option.label,
                downloadFormat = badge,
                taggable = true,
                write = { sink, onProgress ->
                    copyLocalFile(localFile, sink, onProgress)
                },
            )
        }
        // Extension dash-flac: assemble FLAC segments with DashFlacRemux into standard unencrypted .flac
        if (streamUrl.startsWith("data:application/dash+xml;base64,") || (streamUrl.contains("<MPD") && ext == "flac")) {
            return Route(
                extension = "flac",
                mimeType = "audio/flac",
                describe = "FLAC (DASH remux from ${option.sourceName ?: "extension"})",
                downloadFormat = badge,
                taggable = true,
                write = { sink, onProgress ->
                    val tmpFile = File.createTempFile("dashflac-", ".flac", context.cacheDir)
                    try {
                        val ok = DashFlacRemux.download(
                            streamUrlOrManifest = streamUrl,
                            outFile = tmpFile,
                            headers = effectiveHeaders,
                            onProgress = { frac -> onProgress((frac * tmpFile.length()).toLong(), tmpFile.length()) },
                        )
                        if (!ok || !tmpFile.isFile || tmpFile.length() < 44) throw IllegalStateException("DASH FLAC remux failed")
                        tmpFile.inputStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            val total = tmpFile.length()
                            var written = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                sink.write(buf, 0, n)
                                written += n
                                onProgress(written, total)
                            }
                        }
                    } finally {
                        tmpFile.delete()
                    }
                },
            )
        }
        if (packaged) {
            return Route(
                extension = ext,
                mimeType = mime,
                describe = "${option.label} (assembled from ${if (dash) "DASH" else "HLS"})",
                downloadFormat = badge,
                write = { sink, onProgress ->
                    ManifestFile.write(
                        context.cacheDir, streamUrl, effectiveHeaders, dash,
                        ext, sink, onProgress,
                    )
                },
            )
        } else {
            return Route(
                extension = ext,
                mimeType = mime,
                describe = option.label,
                downloadFormat = badge,
                taggable = true,
                directUrl = streamUrl,
                directHeaders = effectiveHeaders,
                write = { sink, onProgress ->
                    Downloader.fetchDirect(streamUrl, effectiveHeaders, sink, onProgress)
                },
            )
        }
    }

    /**
     * A failure a user can read. The message on an [error] raised in this
     * package is already written for them; anything else is a network fault
     * with a class name for a message.
     *
     * [IllegalArgumentException] is in here because of one that wasn't: the
     * media store throws it for a MIME type it won't accept, and for a while
     * every download on this device failed that way and reported itself as a
     * connection problem. The message it carries is not written for a user, but
     * `Unsupported MIME type audio/webm` at least sends someone looking in the
     * right direction.
     */
    private fun Exception.friendly(): String = when {
        (this is IllegalStateException || this is IllegalArgumentException) &&
            !message.isNullOrBlank() -> message!!
        else -> "Download failed — check your connection"
    }

    /**
     * How long the source lookup may hold a download up before it goes to
     * YouTube regardless.
     *
     * **This has to clear `ModuleSource.SEARCH_PATIENT_MS`, and for a long time
     * it didn't.** It was 20s against a patient window of 25s, which made the
     * arithmetic decide the outcome: [SourceResolver.forDownload] asks every
     * source with `waitForAll = true`, that flag buys each module the full 25s
     * patient window, and this timeout fired five seconds before the window it
     * was waiting on could even close. Every track whose modules were not
     * unusually quick came back null — not "no source has it", but "nobody was
     * asked for long enough" — and null here means YouTube. So a Lossless
     * setting reliably produced YouTube's AAC, and it looked like a bulk-only
     * fault because it *was* one: a single download runs with the engines to
     * itself and lands inside 20s, while four workers sharing three interpreter
     * engines per module (`QuickJsExecutor.ENGINES_PER_MODULE`) do not.
     *
     * Sized off what it actually bounds, therefore, rather than off the playback
     * timeout it used to be matched to. One patient search is 25s, the matcher
     * offers up to three queries (`TrackMatcher.queries` — the third only for a
     * kana title, in the other script), and [streamBest] may then open up to
     * `STREAM_ATTEMPTS` stream endpoints on the winner. Eighty-five seconds
     * covers a slow-but-working index; it is still finite, because the
     * alternative is the queue stalled per track on modules that simply do not
     * have the recording.
     *
     * The comparison with playback is no longer the right one and is worth
     * stating plainly: `PlaybackService.SUBSTITUTE_TIMEOUT_MS` is short because
     * a listener is staring at a paused player. Nothing is waiting here, the
     * answer becomes a permanent file, and re-fetching it later costs the whole
     * download again.
     *
     * It bounds the lossy half of that lookup too, which is why
     * [SourceResolver.forDownload] runs both halves at once rather than in
     * turn: a fast source queued behind a slow one would spend this budget
     * waiting for a module and never be asked.
     */
    private const val SOURCE_LOOKUP_MS = 85_000L

    /**
     * The extensions a file in Music can carry that say, on their own, that a
     * lossless request has already been answered.
     *
     * `m4a` is deliberately absent even though [DownloadStore.storable] files
     * ALAC as one: an `.m4a` in this folder is just as likely to be the AAC a
     * download at the High rung wrote, and there is nothing in the name to
     * separate them. Guessing wrong there would answer a request for lossless
     * with a transcode and never fetch the real thing.
     */
    private val LOSSLESS_EXTENSIONS = listOf("flac", "wav")

    /**
     * Why a download didn't start, when the reason is a setting rather than a
     * fault.
     *
     * Names the switch, because a refusal that only says no leaves the user
     * looking for a network problem that isn't there. Shared with the callers
     * that show it as a toast so the two cannot drift apart.
     */
    internal const val WIFI_ONLY_REFUSAL = "Downloads are set to Wi-Fi only"

    /** Dropped when the sheet is reopened; a failure is worth showing once. */
    fun dismissFailure(videoId: String) {
        if (_active.value[videoId] is DownloadState.Failed) clear(videoId)
    }

    private const val KEY_SAVED = "downloaded_tracks"
}

@kotlinx.serialization.Serializable
internal data class SavedSongMetadata(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null,
    val durationText: String? = null,
    /**
     * What release this track is off, when the row it was downloaded from knew.
     *
     * Added after the fact and defaulted, so a record written before it existed
     * still decodes — those entries come back with a null album and are filled
     * in from the file's own tags instead, see LocalMediaRepository.
     */
    val albumName: String? = null,
    val uri: String,
    val downloadFormat: String? = null,
    /** Stable creation time for downloads that MediaStore does not index. */
    val dateAddedSeconds: Long? = null,
    /**
     * Factual quality probed from the downloaded file itself, the same
     * fields Local Music persists in its index, so Downloads rows draw the
     * same quality badge. Null until first probed (every record written
     * before these existed); "unknown" is the negative cache — probed
     * once, could not read it, do not re-probe every refresh. See
     * [Downloads.withProbedDownloadQuality].
     */
    val audioCodec: String? = null,
    val audioBitDepth: Int? = null,
    val audioSampleRateHz: Int? = null,
    val audioKbps: Int? = null,
)

/**
 * Dates for a downloaded file-backed row.
 *
 * Old metadata has no persisted creation time, so the file timestamp is the
 * only honest migration value. From then on the persisted value stays fixed,
 * while modified time continues to follow the file on disk.
 */
internal fun resolvedDownloadDates(
    persistedAddedSeconds: Long?,
    fileModifiedMillis: Long?,
): Pair<Long?, Long?> {
    val modifiedSeconds = fileModifiedMillis?.takeIf { it > 0 }?.div(1_000)
    return (persistedAddedSeconds ?: modifiedSeconds) to modifiedSeconds
}

/**
 * Premium source labels used in UMtify's Downloads list. Keeps every figure
 * the source stated — bit depth, sample rate, lossy kbps — because this
 * string is the only quality record a download persists, and the square
 * quality badge reads exactly what it states. Nothing is inferred.
 */
private fun StreamFormat.downloadBadge(): String? {
    if (isDolbyAtmos) return "DOLBY"
    val name = when (normalizedCodec) {
        "flac" -> "FLAC"
        "alac" -> "ALAC"
        "wav" -> "WAV"
        "aiff" -> "AIFF"
        "ape" -> "APE"
        "wv" -> "WV"
        "dsf", "dff" -> "DSD"
        "lossless" -> "Lossless"
        "opus" -> "OPUS"
        "aac", "mp4a", "mp4a-latm" -> "AAC"
        "mp3", "mpeg" -> "MP3"
        "ogg", "vorbis" -> "OGG"
        else -> return null
    }
    val parts = mutableListOf(name)
    if (isLossless == true) {
        bitDepth?.takeIf { it in 8..64 }?.let { parts += "$it-bit" }
        sampleRateHz?.takeIf { it in 8_000..768_000 }?.let {
            val khz = it / 1000f
            parts += if (khz % 1f == 0f) "${khz.toInt()} kHz" else "$khz kHz"
        }
    } else {
        kbps?.takeIf { it in 8..20_000 }?.let { parts += "$it kbps" }
    }
    return parts.joinToString(" · ")
}

/**
 * YouTube does not expose a named quality tier once the resolved file has been
 * saved, so retain the concrete codec/container choice and bitrate alongside
 * the download. This is display metadata only: the bytes are still the exact
 * WebM/Opus or MP4/AAC rendition returned by YouTube.
 */
internal fun youtubeDownloadBadge(extension: String, kbps: Int): String? {
    if (kbps <= 0) return null
    val codec = if (extension.equals("m4a", ignoreCase = true)) "AAC" else "OPUS"
    return "$codec · $kbps kbps"
}

/** Recover display metadata for private YouTube downloads made before it was persisted. */
private fun legacyYoutubeDownloadBadge(context: Context, uri: Uri): String? {
    if (!uri.lastPathSegment.orEmpty().substringBefore('?').endsWith(".webm", ignoreCase = true)) {
        return null
    }
    val bitsPerSecond = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
        } finally {
            retriever.release()
        }
    }.getOrNull() ?: return null
    val kbps = ((bitsPerSecond + 500L) / 1_000L).toInt()
    return youtubeDownloadBadge("webm", kbps)
}

/**
 * What a batch download was asked for as a whole.
 *
 * Built by whichever surface the tap came from — a release page's own download
 * button, a shelf card's menu — because that surface is the only thing that
 * knows the answer, and by the time the tracks reach the queue they are forty
 * unrelated rows. Null everywhere a single track is downloaded on its own,
 * which is the honest answer there: one song off an album is not the album.
 */
data class DownloadTarget(
    /**
     * What this release is filed under: its browse id where it has one, so the
     * same album downloaded twice is one entry rather than two.
     */
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    /** Playlists and albums are grouped alike but not billed alike. */
    val playlist: Boolean = false,
    /**
     * Whether this ask should be recorded as a downloaded collection.
     * False for a batch selection picked out of an album/playlist: those tracks
     * save flatly into `Music/UMtify` with no playlist/album entry, while
     * the target still carries the cover used to stamp rows that lack one.
     */
    val recordCollection: Boolean = true,
)

/**
 * A release the record says was downloaded whole, as it is written down.
 *
 * Only the tracks' ids, not the tracks: a [Song] is a wide row full of things
 * that go stale — like state, autoplay provenance, a resolved local path — and
 * a second copy of one per release is a second copy to keep in step. The songs
 * are looked up out of what the Downloads page already read off disk instead;
 * see [Downloads.collectionsAmong].
 */
@kotlinx.serialization.Serializable
data class SavedCollection(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val thumbnailUrl: String? = null,
    val playlist: Boolean = false,
    /** In the order the page listed them, which is the order to play them in. */
    val videoIds: List<String> = emptyList(),
)

/** A [SavedCollection] with its surviving tracks attached, ready to draw. */
data class DownloadedCollection(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val playlist: Boolean,
    val songs: List<Song>,
)
