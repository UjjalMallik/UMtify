package com.music.bitchord.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.Downloads
import com.music.bitchord.ui.components.LocalArtworkCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.coroutines.resume

object LocalMediaRepository {

    private const val TAG = "BitChord"
    private const val MIN_LOCAL_MUSIC_DURATION_MS = 30_000L

    // `mp4` only ever reaches this list as an audio row — MediaStore files a
    // video .mp4 under Video, not Audio — so it is the audio-only MP4s Dolby
    // and Apple music downloads come as (AC-4, E-AC-3, ALAC). DSD containers
    // (`dsf`/`dff`) are deliberately absent: no DSD decoder is installed, so
    // listing them would offer tracks that cannot play.
    private val localMusicExtensions = setOf(
        "mp3", "m4a", "mp4", "flac", "ogg", "opus", "aac", "webm",
    )

    private val nonMusicPathSegments = listOf(
        "/alarms/",
        "/notifications/",
        "/ringtones/",
        "/podcasts/",
        "/audiobooks/",
        "/recordings/",
        "/voice recorder/",
        "/sound_recorder/",
        "/soundrecorder/",
        "/call_rec/",
        "/call recordings/",
        "/call/",
        "/voice notes/",
        "/whatsapp voice notes/",
        "/whatsapp audio/",
        "/telegram audio/",
        "/android/media/",
        "/android/data/",
        "/.cache/",
        "/.thumbnails/",
        "/system/",
    )

    fun isIgnoredAudioFolder(folderPath: String?): Boolean {
        if (folderPath.isNullOrBlank()) return true
        if (isUmtifyPath(folderPath)) return true
        val lower = folderPath.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        val folderName = lower.substringAfterLast('/')
        val ignoredNames = setOf(
            "umtify", "bitchord", "alarms", "notifications", "ringtones",
            "podcasts", "audiobooks", "recordings", "voice recorder",
            "sound_recorder", "soundrecorder", "call_rec", "call recordings",
            "call", "voice notes", "whatsapp voice notes", "whatsapp audio",
            "telegram audio", "media", "data", ".thumbnails", ".cache",
        )
        if (folderName in ignoredNames) return true
        return nonMusicPathSegments.any { lower.contains(it) }
    }

    fun isUmtifyPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val lower = path.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        return lower.endsWith("/umtify") ||
            lower.endsWith("/bitchord") ||
            lower.contains("/music/umtify") ||
            lower.contains("/music/bitchord") ||
            lower.contains("/music%2fumtify") ||
            lower.contains("/music%2fbitchord") ||
            lower.contains("/storage/emulated/0/music/umtify") ||
            lower.contains("/storage/emulated/0/music/bitchord") ||
            (lower.contains("umtify") && (lower.contains("music") || lower.contains("audio") || lower.contains("download")))
    }

    /** Check if storage/audio permission is granted to query device local music. */
    fun hasStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    /** What MediaStore writes into a column it has nothing for. */
    private fun String?.cleanTag(): String? =
        takeUnless { it.isNullOrBlank() || it == "<unknown>" }

    /**
     * A way for a build to look beyond MediaStore — the Android TV app reads USB
     * drives MediaStore does not index. Handed what MediaStore found (nothing,
     * without the storage permission) and returns the list to use. Null on the
     * phone, where MediaStore is the whole story.
     */
    @Volatile
    var extraLocalMusic: (suspend (Context, List<Song>) -> List<Song>)? = null

    data class DeviceFolder(
        val name: String,
        val path: String,
        /** Included (playable) tracks in this folder. */
        val songCount: Int,
        val isCustom: Boolean = false,
        /**
         * Every discovered track in this folder, excluded ones included.
         * Defaults to [songCount] when the total is not known separately
         * (pre-scan MediaStore counts); the manager shows
         * `included/total` (e.g. `0/32`) whenever some tracks are
         * excluded, so an all-excluded folder never reads as empty.
         */
        val totalSongCount: Int = songCount,
    )

    typealias LocalAudioFolder = DeviceFolder

    // ── Folder identity (pure; unit-tested) ────────────────────────────────
    //
    // A folder is identified by where it is, never by its display name:
    // two different "Music" folders are two folders, and removing one
    // must not hide the other. SAF tree/document URIs, their plain
    // storage paths and legacy path entries for the same directory all
    // canonicalize to one identity key.

    /** Canonical identity for a folder path or SAF tree/document URI. */
    fun folderIdentityKey(pathOrUri: String?): String {
        val raw = pathOrUri?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        // '+' is a literal plus in a path/document id, never a space
        // (spaces arrive as %20); shield it from form decoding.
        val decoded = runCatching {
            java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(raw)
        val lower = decoded.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        if (lower.startsWith("content://")) {
            // …/tree/<documentId>[/document/<documentId>] — the document
            // id is the identity, the provider/route is not.
            val docId = when {
                "/document/" in lower -> lower.substringAfterLast("/document/")
                "/tree/" in lower -> lower.substringAfterLast("/tree/")
                    .substringBefore("/document/")
                else -> lower.substringAfterLast('/')
            }.trim('/')
            return documentIdIdentityKey(docId)
        }
        if (lower.startsWith("file://")) {
            return lower.removePrefix("file://").trimEnd('/')
        }
        return lower
    }

    /** `primary:Music/X` → `/storage/emulated/0/music/x`, etc. */
    internal fun documentIdIdentityKey(documentId: String): String {
        val docId = documentId.trim().trim('/').lowercase(Locale.ROOT)
        if (docId.startsWith("raw:")) {
            return docId.removePrefix("raw:").trimEnd('/')
        }
        val volume = docId.substringBefore(':', "")
        val relative = docId.substringAfter(':', "").trim('/')
        if (volume.isEmpty()) return docId
        val root = if (volume == "primary") {
            "/storage/emulated/0"
        } else {
            "/storage/$volume"
        }
        return listOf(root, relative).filter { it.isNotBlank() }.joinToString("/")
    }

    /**
     * Legacy removed/excluded entries stored only a display name
     * ("music"). A name identifies nothing — it must never block a
     * same-named folder elsewhere — so name-only entries match nothing
     * and are cleaned up when the folder is re-added.
     */
    internal fun isNameOnlyFolderEntry(entry: String): Boolean {
        val trimmed = entry.trim()
        return trimmed.isNotEmpty() &&
            '/' !in trimmed && '\\' !in trimmed && ':' !in trimmed
    }

    /** Whether a stored removed/excluded [entry] names [pathOrUri]. */
    internal fun folderEntryMatches(entry: String, pathOrUri: String?): Boolean {
        if (isNameOnlyFolderEntry(entry)) return false
        val identity = folderIdentityKey(pathOrUri)
        return identity.isNotEmpty() && folderIdentityKey(entry) == identity
    }

    /** Identity-based removed/excluded test; display names never block. */
    internal fun isFolderBlocked(
        pathOrUri: String?,
        excludedFolders: Set<String>,
        removedFolders: Set<String>,
    ): Boolean =
        excludedFolders.any { folderEntryMatches(it, pathOrUri) } ||
            removedFolders.any { folderEntryMatches(it, pathOrUri) }

    /** Dedupe folders by identity, keeping the custom/higher-count row. */
    internal fun dedupeDeviceFolders(folders: List<DeviceFolder>): List<DeviceFolder> {
        val byIdentity = LinkedHashMap<String, DeviceFolder>()
        for (folder in folders) {
            val identity = folderIdentityKey(folder.path)
                .ifBlank { folder.path.lowercase(Locale.ROOT) }
            val existing = byIdentity[identity]
            byIdentity[identity] = when {
                existing == null -> folder
                folder.isCustom && !existing.isCustom -> folder.copy(
                    songCount = maxOf(folder.songCount, existing.songCount),
                    totalSongCount = maxOf(folder.totalSongCount, existing.totalSongCount),
                )
                folder.songCount > existing.songCount -> existing.copy(
                    songCount = folder.songCount,
                    totalSongCount = maxOf(folder.totalSongCount, existing.totalSongCount),
                )
                else -> existing.copy(
                    totalSongCount = maxOf(folder.totalSongCount, existing.totalSongCount),
                )
            }
        }
        return byIdentity.values.toList()
    }

    /**
     * Canonical identity for one song key, so the copies of one file
     * that different scan legs produce recognise each other: a SAF
     * document URI, its plain storage path and a MediaStore row whose
     * DATA column was null (path derived from RELATIVE_PATH + display
     * name, see [mediaStoreDerivedPath]) all canonicalize to the same
     * lower-case storage path. A MediaStore content URI has no path in
     * it and stays itself; catalogue ids stay themselves.
     */
    internal fun canonicalSongKey(key: String): String {
        val raw = key.trim()
        if (raw.isEmpty()) return raw
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("content://") &&
                ("/document/" in lower || "/tree/" in lower) ->
                folderIdentityKey(raw)
            lower.startsWith("file://") -> folderIdentityKey(raw)
            // Plain paths are already literal: no URL decoding, so a
            // filename containing %20 or + keeps its identity and
            // matches the decoded SAF document id.
            raw.startsWith("/") -> raw.normalizedPath()
            else -> raw
        }
    }

    internal fun canonicalSongKeys(keys: Collection<String>): Set<String> =
        keys.filter { it.isNotBlank() }.map { canonicalSongKey(it) }.toSet()

    /**
     * Every identity a song can be excluded/selected under: the raw
     * triple plus each key's canonical form, so an exclusion recorded
     * against the SAF copy also matches the MediaStore copy (and the
     * reverse, via [isSongExcluded] canonicalizing both sides).
     */
    internal fun songIdentityKeys(song: Song): Set<String> {
        val raw = listOfNotNull(song.videoId, song.localUri, song.localPath)
            .filter { it.isNotBlank() }
        return (raw + raw.map { canonicalSongKey(it) }).toSet()
    }

    /** One stable key per file, for merging copies of the same track. */
    internal fun primarySongKey(song: Song): String =
        listOfNotNull(song.localPath, song.localUri, song.videoId)
            .firstOrNull { it.isNotBlank() }
            ?.let { canonicalSongKey(it) }
            ?: song.videoId

    internal fun isSongExcluded(song: Song, excludedSongs: Set<String>): Boolean =
        excludedSongs.isNotEmpty() &&
            canonicalSongKeys(songIdentityKeys(song))
                .any { it in canonicalSongKeys(excludedSongs) }

    /** [isSongExcluded] with the excluded set already canonicalized. */
    internal fun isSongExcludedCanonical(
        song: Song,
        canonicalExcludedSongs: Set<String>,
    ): Boolean =
        canonicalExcludedSongs.isNotEmpty() &&
            songIdentityKeys(song).any { canonicalSongKey(it) in canonicalExcludedSongs }

    /**
     * Excluded songs survive a refresh: pruning may only drop entries
     * whose file was not discovered at all this scan. (Pruning against
     * the post-exclusion song list — the old behaviour — deleted every
     * exclusion, because excluded songs are by construction absent
     * from that list, so they reappeared on the next scan and could
     * never be re-included from the drill-down.)
     */
    internal fun retainExcludedSongs(
        excludedSongs: Set<String>,
        discoveredSongKeys: Set<String>,
    ): Set<String> {
        val discoveredCanonical = canonicalSongKeys(discoveredSongKeys)
        return excludedSongs
            .filter { canonicalSongKey(it) in discoveredCanonical }
            .toSet()
    }

    /**
     * Prune exclusions after a scan, safely:
     * - Only entries that already existed when the scan started
     *   ([snapshotAtScanStart]) may be pruned, and only those the scan
     *   did not discover. An exclusion the user made mid-scan is not in
     *   the snapshot, so it always survives (the old code pruned the
     *   fresh set against a stale scan, snapping the checkbox back).
     * - An incomplete scan prunes nothing: `All audio folders` OFF
     *   (device folders deliberately unscanned), a blocked/removed
     *   folder, a failed SAF leg or a missing permission all mean
     *   "not discovered" does not mean "gone". Toggling scan mode can
     *   therefore never delete a song exclusion.
     */
    internal fun pruneExcludedSongs(
        snapshotAtScanStart: Set<String>,
        currentExcludedSongs: Set<String>,
        discoveredSongKeys: Set<String>,
        scanComplete: Boolean,
    ): Set<String> {
        if (!scanComplete || snapshotAtScanStart.isEmpty()) {
            return currentExcludedSongs
        }
        val discoveredCanonical = canonicalSongKeys(discoveredSongKeys)
        val undiscoveredSnapshotEntries = snapshotAtScanStart
            .filter { canonicalSongKey(it) !in discoveredCanonical }
            .toSet()
        return currentExcludedSongs - undiscoveredSnapshotEntries
    }

    /**
     * Merge two song lists into one dataset, deduped by canonical file
     * identity (a SAF copy and a MediaStore copy of one file are one
     * song). [existing] rows win over [incoming] copies of the same
     * file, so enriched metadata is never regressed by a fresh scan
     * row; genuinely new songs are appended.
     */
    internal fun mergeDiscoveredSongs(
        existing: List<Song>,
        incoming: List<Song>,
    ): List<Song> {
        if (incoming.isEmpty()) return existing
        val seenCanonical = HashSet<String>()
        val merged = ArrayList<Song>(existing.size + incoming.size)
        for (song in existing) {
            val keys = canonicalSongKeys(songIdentityKeys(song))
            if (keys.any { it in seenCanonical }) continue
            seenCanonical.addAll(keys)
            merged.add(song)
        }
        for (song in incoming) {
            val keys = canonicalSongKeys(songIdentityKeys(song))
            if (keys.any { it in seenCanonical }) continue
            seenCanonical.addAll(keys)
            merged.add(song)
        }
        return merged
    }

    /**
     * Whether [song] lives in [folderPath] (plain path or SAF tree),
     * recursively. Checks the file path, the document URI and the
     * containing-folder record — a MediaStore row with a null DATA
     * path still belongs to its RELATIVE_PATH folder, including when
     * that folder sits inside a picked custom folder.
     */
    internal fun songInFolder(song: Song, folderPath: String): Boolean =
        folderEntryMatches(folderPath, song.folderUri) ||
            isInSelectedFolder(song.localPath, folderPath) ||
            isInSelectedFolder(song.localUri, folderPath) ||
            isInSelectedFolder(song.folderUri, folderPath)

    /**
     * The storage path of a MediaStore row whose DATA column is null
     * (scoped storage): RELATIVE_PATH + display name. Identity only —
     * playback still goes through the content URI — but it lets the
     * row match its SAF copy and its picked folder.
     */
    internal fun mediaStoreDerivedPath(
        relativePath: String?,
        displayName: String?,
    ): String? {
        val relative = relativePath?.trim('/')?.takeIf { it.isNotBlank() } ?: return null
        val name = displayName?.takeIf { it.isNotBlank() } ?: return null
        return "/storage/emulated/0/$relative/$name"
    }

    /**
     * A cached index row is dropped only when nothing playable remains:
     * a `content://` URI (SAF grant or MediaStore row) plays fine even
     * when the derived plain path is not File-accessible under scoped
     * storage — dropping those rows seeded the manager's zero counts.
     */
    internal fun shouldDropCachedSong(
        localPath: String?,
        localUri: String?,
        videoId: String,
        localPathExists: Boolean,
    ): Boolean {
        if (localPath.isNullOrBlank() || !localPath.startsWith("/")) return false
        if (localPathExists) return false
        val hasContentUri = listOfNotNull(localUri, videoId)
            .any { it.startsWith("content://") }
        return !hasContentUri
    }

    /**
     * Whether a refresh result may replace the persisted index. A
     * refresh that could not run its MediaStore leg (no permission)
     * or whose scan failed proves nothing about the files it did not
     * see; persisting its empty/shrunken result is how one
     * permission-less refresh wiped the local index for good.
     */
    internal fun shouldPersistRefreshedIndex(
        hasPermission: Boolean,
        mediaStoreLegNeeded: Boolean,
        scanSucceeded: Boolean,
    ): Boolean = scanSucceeded && (hasPermission || !mediaStoreLegNeeded)

    /**
     * Whether a refresh result may replace the previous dataset
     * wholesale. Any leg that was needed but did not complete —
     * MediaStore query failed/null, permission missing for a needed
     * leg, a SAF folder failed, a selected song failed — makes the
     * collected list a partial view, and publishing it as the whole
     * library (and persisting that shrink) is the data loss. Partial
     * results merge the previous rows for the failed legs instead.
     */
    internal fun scanIsPartial(
        mediaStoreLegNeeded: Boolean,
        mediaStoreLegFailed: Boolean,
        hasPermission: Boolean,
        failedSafFolders: Int,
        failedSelectedSongs: Int,
    ): Boolean =
        failedSafFolders > 0 || failedSelectedSongs > 0 ||
            (mediaStoreLegNeeded && (mediaStoreLegFailed || !hasPermission))

    /**
     * Picked SAF folders whose persisted read grant is gone (flavor
     * switch, reinstall, provider reset). They scan as zero; the UI
     * surfaces a re-pick hint instead of a silent empty library.
     */
    fun safFoldersMissingGrant(context: Context): List<String> =
        getCustomFolderUris().filter { entry ->
            entry.startsWith("content://") && !hasPersistedReadGrant(context, entry)
        }

    /** `0/32` when some tracks are excluded, plain `32` otherwise. */
    internal fun formatFolderSongCount(included: Int, total: Int): String =
        if (total > included) "$included/$total" else "$included"

    /**
     * Custom folders are chosen but no collected song belongs to any
     * of them — the dataset is stale (cache seeded before the folder
     * was added, SAF rows dropped, settings changed) and a refresh is
     * owed before counts or the Local list can be trusted. A folder
     * whose songs are all excluded still has discovered songs, so it
     * does not count as missing.
     */
    internal fun customFoldersMissingSongs(
        customFolders: Set<String>,
        discoveredSongs: List<Song>,
    ): Boolean =
        customFolders.isNotEmpty() &&
            discoveredSongs.none { song ->
                customFolders.any { folder -> songInFolder(song, folder) }
            }

    /**
     * Scan-mode gate, pure: `All audio folders` OFF means custom/selected
     * folders and individually selected songs only — nothing discovered
     * device-wide survives, however it got into the list. ON keeps all.
     */
    internal fun filterSongsForScanMode(
        songs: List<Song>,
        scanAll: Boolean,
        customFolders: Set<String>,
        selectedSongs: Set<String>,
    ): List<Song> {
        if (scanAll) return songs
        if (customFolders.isEmpty() && selectedSongs.isEmpty()) return emptyList()
        val canonicalSelected = canonicalSongKeys(selectedSongs)
        return songs.filter { song ->
            songIdentityKeys(song).any { canonicalSongKey(it) in canonicalSelected } ||
                customFolders.any { folder -> songInFolder(song, folder) }
        }
    }

    /**
     * Folder counts, keyed by folder identity. A custom (picked) folder
     * counts every song it contains, recursively — child device
     * folders inside it must not steal its tracks, or the picked
     * folder's card reads 0 while its drill-down lists 32. Device
     * folders keep the most-specific assignment across all folders, so
     * a device parent and child never double-count, and tracks owned
     * by a more specific custom folder do not inflate the device row.
     */
    internal fun assignFolderSongCounts(
        folders: List<DeviceFolder>,
        songs: List<Song>,
    ): Map<String, Int> {
        val counts = HashMap<String, Int>()
        if (folders.isEmpty() || songs.isEmpty()) return counts
        val identities = folders.map { folderIdentityKey(it.path) }
        for (song in songs) {
            var bestIndex = -1
            var bestLength = -1
            val countedCustomIdentities = HashSet<String>()
            folders.forEachIndexed { index, folder ->
                if (!songInFolder(song, folder.path)) return@forEachIndexed
                if (folder.isCustom && countedCustomIdentities.add(identities[index])) {
                    // Recursive contained count for picked folders.
                    val identity = identities[index]
                    counts[identity] = (counts[identity] ?: 0) + 1
                }
                if (identities[index].length > bestLength) {
                    bestIndex = index
                    bestLength = identities[index].length
                }
            }
            // Most-specific assignment feeds device rows only; custom
            // rows were counted recursively above.
            if (bestIndex >= 0 && !folders[bestIndex].isCustom) {
                val identity = identities[bestIndex]
                counts[identity] = (counts[identity] ?: 0) + 1
            }
        }
        return counts
    }

    /**
     * SAF eligibility parity with the MediaStore gate: the same audio
     * extensions, never a video container, whatever the provider's MIME
     * type claims.
     */
    internal fun isEligibleSafAudioFile(name: String, mimeType: String?): Boolean {
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (mimeType?.startsWith("video/", ignoreCase = true) == true) return false
        if (extension !in localMusicExtensions) return false
        // mp4/webm are audio only when the provider says so; MediaStore
        // files the video ones under Video, a picked folder does not.
        if (extension == "mp4" || extension == "webm") {
            return mimeType?.startsWith("audio/", ignoreCase = true) == true
        }
        return true
    }

    data class ExtractedMeta(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val durationMs: Long? = null,
        val trackNumber: Int? = null,
        val artworkUri: String? = null,
        /** Probed from the file itself; null when the probe could not read it. */
        val audioCodec: String? = null,
        val audioBitDepth: Int? = null,
        val audioSampleRateHz: Int? = null,
        val audioKbps: Int? = null,
    )

    val detectedAudioFolders = MutableStateFlow<List<DeviceFolder>>(emptyList())
    val activeAudioFoldersFlow = MutableStateFlow<List<DeviceFolder>>(emptyList())
    val allLocalSongsFlow = MutableStateFlow<List<Song>>(emptyList())

    /**
     * Every song the last scan discovered, excluded ones included. The
     * manager's drill-down lists from here so an excluded track stays
     * visible (unchecked) and can be re-included; [allLocalSongsFlow]
     * remains the included-only list the library plays from.
     */
    val discoveredLocalSongsFlow = MutableStateFlow<List<Song>>(emptyList())
    val isScanningFlow = MutableStateFlow<Boolean>(false)

    private const val LOCAL_TRACKS_INDEX_FILE = "local_tracks_index.json"
    private const val LOCAL_TRACKS_INDEX_VERSION = 3

    fun getIndexFile(context: Context): File = File(context.filesDir, LOCAL_TRACKS_INDEX_FILE)

    fun resolveTitleAndArtist(
        rawTitle: String?,
        rawArtist: String?,
        fileNameOrPath: String,
    ): Pair<String, String> {
        val baseName = fileNameOrPath
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringBeforeLast('.')
            .trim()

        val cleanTitle = rawTitle?.cleanTag()?.removeAudioExtension()?.trim()
        val cleanArtist = rawArtist?.cleanTag()?.trim()

        val hasValidTitle = !cleanTitle.isNullOrBlank() && !cleanTitle.equals(baseName, ignoreCase = true)
        val hasValidArtist = !cleanArtist.isNullOrBlank() && !cleanArtist.equals("Unknown Artist", ignoreCase = true)

        // 1. Prioritize Embedded Audio Tags First:
        if (hasValidTitle && hasValidArtist) {
            return cleanTitle to cleanArtist
        }

        // 2. If title tag contains " - " and artist is missing/unknown:
        if (!cleanTitle.isNullOrBlank() && cleanTitle.contains(" - ") && !hasValidArtist) {
            return splitCompound(cleanTitle)
        }

        // 3. Fallback to filename parsing: "Song Title - Artist Name"
        if (baseName.contains(" - ")) {
            val (fileTitle, fileArtist) = splitCompound(baseName)
            val finalTitle = if (hasValidTitle) cleanTitle!! else fileTitle
            val finalArtist = if (hasValidArtist) cleanArtist!! else fileArtist
            return finalTitle to finalArtist
        }

        // 4. Default fallback when no " - " exists
        val finalTitle = cleanTitle?.ifBlank { null } ?: baseName.ifBlank { "Unknown Title" }
        val finalArtist = cleanArtist?.ifBlank { null } ?: "Unknown Artist"
        return finalTitle to finalArtist
    }

    fun splitCompound(text: String): Pair<String, String> {
        if (!text.contains(" - ")) {
            return text.trim() to "Unknown Artist"
        }
        val parts = text.split(" - ", limit = 2)
        val title = parts[0].trim()
        val artist = parts[1].trim()
        return (if (title.isNotBlank()) title else "Unknown Title") to
            (if (artist.isNotBlank()) artist else "Unknown Artist")
    }

    fun loadCachedIndex(context: Context): List<Song> {
        return runCatching {
            val file = getIndexFile(context)
            if (!file.exists() || file.length() == 0L) return emptyList()
            val text = file.readText().trim()
            if (!text.startsWith("{")) {
                // Version 1 (legacy unversioned array) -> invalidate to re-scan and fix swapped metadata
                file.delete()
                return emptyList()
            }
            val root = org.json.JSONObject(text)
            val version = root.optInt("version", 1)
            if (version < LOCAL_TRACKS_INDEX_VERSION) {
                file.delete()
                return emptyList()
            }
            val jsonArray = root.optJSONArray("tracks") ?: return emptyList()
            val list = ArrayList<Song>(jsonArray.length())
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val videoId = obj.optString("id").ifBlank { obj.optString("videoId") }
                if (videoId.isBlank()) continue
                val localUri = obj.optString("localUri").takeIf { it.isNotBlank() } ?: videoId
                val localPath = obj.optString("localPath").takeIf { it.isNotBlank() }
                val folderUri = obj.optString("folderUri").takeIf { it.isNotBlank() }
                if (isUmtifyPath(localUri) || isUmtifyPath(localPath) || isUmtifyPath(folderUri)) continue
                // SAF/MediaStore rows keep their content URI even when
                // the plain path is not File-accessible (scoped
                // storage); only a path-only row with a missing file
                // is dropped.
                if (shouldDropCachedSong(
                        localPath = localPath,
                        localUri = localUri,
                        videoId = videoId,
                        localPathExists = localPath?.let { File(it).exists() } ?: false,
                    )
                ) continue
                val cachedSong = Song(
                    videoId = videoId,
                    title = obj.optString("title", "Unknown Title"),
                    artist = obj.optString("artist", "Unknown Artist"),
                    thumbnailUrl = obj.optString("thumbnailUrl").takeIf { it.isNotBlank() },
                    durationText = obj.optString("durationText").takeIf { it.isNotBlank() },
                    albumName = obj.optString("albumName").takeIf { it.isNotBlank() },
                    localUri = localUri,
                    localPath = localPath,
                    localDateAddedSeconds = if (obj.has("dateAdded")) obj.optLong("dateAdded") else null,
                    localDateModifiedSeconds = if (obj.has("dateModified")) obj.optLong("dateModified") else null,
                    trackNumber = if (obj.has("trackNumber")) obj.optInt("trackNumber") else null,
                    folderUri = folderUri,
                    audioCodec = obj.optString("audioCodec").takeIf { it.isNotBlank() },
                    audioBitDepth = if (obj.has("audioBitDepth")) obj.optInt("audioBitDepth") else null,
                    audioSampleRateHz = if (obj.has("audioSampleRateHz")) obj.optInt("audioSampleRateHz") else null,
                    audioKbps = if (obj.has("audioKbps")) obj.optInt("audioKbps") else null,
                )
                if (!com.music.bitchord.data.model.SongContentFilter.isAllowed(cachedSong)) continue
                list.add(cachedSong)
            }
            list
        }.getOrDefault(emptyList())
    }

    fun removeSongFromCache(context: Context, songOrUriOrId: String, optionalUri: String? = null) {
        val current = allLocalSongsFlow.value
        val canonicalTargets = canonicalSongKeys(
            listOfNotNull(songOrUriOrId, optionalUri),
        )
        val updated = current.filterNot { song ->
            songIdentityKeys(song).any { canonicalSongKey(it) in canonicalTargets }
        }
        if (updated.size != current.size) {
            allLocalSongsFlow.value = updated
            saveCachedIndex(context, updated)
        }
    }

    fun removeSong(context: Context, song: Song) {
        removeSongFromCache(context, song.videoId, song.localUri ?: song.localPath)
    }

    /** One API 29 track awaiting its RecoverableSecurityException grant. */
    data class RecoverableDelete(
        val song: Song,
        val sender: android.content.IntentSender,
    )

    /** Outcome of a batch local delete. [consentUris] are MediaStore rows
     *  another app owns: on API 30+ one `MediaStore.createDeleteRequest`
     *  dialog covers them all, after which [forgetDeletedLocalSongs] cleans
     *  the index. [recoverableDeletes] is the API 29 equivalent — one sender
     *  per song, launched in turn, each grant permitting a retry of that
     *  song's delete. [consentSongs] pairs 1:1, in order, with
     *  [consentUris]. */
    data class LocalDeleteResult(
        val deleted: List<Song>,
        val consentUris: List<Uri>,
        val consentSongs: List<Song>,
        val recoverableDeletes: List<RecoverableDelete>,
        val failed: List<Song>,
    )

    private fun localUriOf(song: Song): String? =
        song.localUri ?: song.localPath
            ?: song.videoId.takeIf { it.startsWith("content://") || it.startsWith("file://") || it.startsWith("/") }

    private sealed interface MediaRowDelete {
        data object Deleted : MediaRowDelete
        data object StillExists : MediaRowDelete
        data class Recoverable(val sender: android.content.IntentSender) : MediaRowDelete
    }

    /** Try deleting one MediaStore row directly; classify what remains. */
    private fun tryDeleteMediaRow(context: Context, uri: Uri): MediaRowDelete {
        return try {
            val rows = context.contentResolver.delete(uri, null, null)
            if (rows > 0 || !mediaRowExists(context, uri)) {
                MediaRowDelete.Deleted
            } else {
                MediaRowDelete.StillExists
            }
        } catch (error: Exception) {
            when {
                Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
                    error is android.app.RecoverableSecurityException ->
                    MediaRowDelete.Recoverable(error.userAction.actionIntent.intentSender)
                !mediaRowExists(context, uri) -> MediaRowDelete.Deleted
                else -> {
                    Log.w(TAG, "media row delete refused for $uri: ${error.message}")
                    MediaRowDelete.StillExists
                }
            }
        }
    }

    /**
     * Delete local tracks from device storage and from the app's index.
     * Routes by uri kind (see [LocalDeleteClassifier]): MediaStore rows
     * through the content resolver, SAF documents through DocumentsContract,
     * plain paths through File. A row another app owns refuses the direct
     * delete on API 30+ (0 rows / SecurityException) — that is not a
     * failure, it queues for the one `createDeleteRequest` consent dialog,
     * exactly as Downloads.deleteMany does. SAF/file deletes that are
     * refused fall back to the file's MediaStore row for the same consent.
     * Deleted tracks leave the in-memory index, the persisted index, and
     * the selected/excluded sets immediately, so lists and Library counts
     * refresh without a rescan.
     */
    suspend fun deleteLocalSongs(context: Context, songs: List<Song>): LocalDeleteResult =
        withContext(Dispatchers.IO) {
            val deleted = mutableListOf<Song>()
            val consentUris = mutableListOf<Uri>()
            val consentSongs = mutableListOf<Song>()
            val recoverableDeletes = mutableListOf<RecoverableDelete>()
            val failed = mutableListOf<Song>()

            // Queue [song] behind MediaStore row [row] per the decision
            // table; returns true when the song is accounted for.
            fun escalate(song: Song, row: Uri?, outcome: MediaRowDelete?): Boolean {
                if (outcome is MediaRowDelete.Recoverable) {
                    recoverableDeletes += RecoverableDelete(song, outcome.sender)
                    return true
                }
                val decision = LocalDeleteClassifier.decide(
                    sdkInt = Build.VERSION.SDK_INT,
                    deleteSucceeded = outcome is MediaRowDelete.Deleted,
                    rowStillExists = outcome !is MediaRowDelete.Deleted,
                    hasMediaStoreRow = row != null,
                )
                return when (decision) {
                    LocalDeleteClassifier.Decision.DELETED -> {
                        deleted += song
                        true
                    }
                    LocalDeleteClassifier.Decision.CONSENT -> {
                        consentUris += row!!
                        consentSongs += song
                        true
                    }
                    // API 29 without a sender in hand: the direct delete
                    // returned 0 without throwing, so there is no grant to
                    // ask for; report it rather than queue a dead consent.
                    LocalDeleteClassifier.Decision.RECOVERABLE,
                    LocalDeleteClassifier.Decision.FAILED -> false
                }
            }

            // SAF/file refusal: find the MediaStore row and escalate on it.
            fun escalateViaPath(song: Song, path: String?): Boolean {
                val file = path?.let(::File) ?: return false
                val row = mediaRowForPath(context, file) ?: return false
                return escalate(song, row, tryDeleteMediaRow(context, row))
            }

            val batch = songs.distinctBy {
                LocalDeleteClassifier.identityKey(it.videoId, it.localUri, it.localPath)
            }
            for (song in batch) {
                val uriString = localUriOf(song)
                val handled = runCatching {
                    when (LocalDeleteClassifier.targetFor(uriString)) {
                        LocalDeleteClassifier.Target.MEDIA_STORE -> {
                            val uri = Uri.parse(uriString)
                            escalate(song, uri, tryDeleteMediaRow(context, uri))
                        }
                        LocalDeleteClassifier.Target.SAF -> {
                            val uri = Uri.parse(uriString)
                            val docDeleted = runCatching {
                                DocumentsContract.deleteDocument(context.contentResolver, uri)
                            }.getOrDefault(false) || runCatching {
                                DocumentFile.fromSingleUri(context, uri)?.delete() == true
                            }.getOrDefault(false)
                            // Read-only grant: never hand the SAF uri to
                            // createDeleteRequest — resolve the MediaStore
                            // row from the path and ask consent for that.
                            docDeleted || escalateViaPath(
                                song,
                                song.localPath
                                    ?: LocalDeleteClassifier.safDocumentPath(uriString),
                            )
                        }
                        LocalDeleteClassifier.Target.FILE -> {
                            val path = if (uriString!!.startsWith("file://")) {
                                Uri.parse(uriString).path
                            } else {
                                uriString
                            }
                            val file = path?.let(::File)
                            when {
                                file == null -> false
                                !file.exists() -> true
                                file.delete() -> true
                                else -> escalateViaPath(song, file.absolutePath)
                            }
                        }
                        LocalDeleteClassifier.Target.NONE -> false
                    }
                }.onFailure { error ->
                    Log.w(TAG, "local delete failed for $uriString: ${error.message}")
                }.getOrDefault(false)

                // escalate() already filed deleted/consent/recoverable;
                // a bare true from the SAF/file branches means deleted.
                val filed = deleted.lastOrNull() === song ||
                    consentSongs.lastOrNull() === song ||
                    recoverableDeletes.lastOrNull()?.song === song
                when {
                    filed -> Unit
                    handled -> deleted += song
                    else -> failed += song
                }
            }

            if (deleted.isNotEmpty()) forgetDeletedLocalSongs(context, deleted)
            LocalDeleteResult(deleted, consentUris, consentSongs, recoverableDeletes, failed)
        }

    /**
     * Whether the MediaStore row still exists, by query rather than by
     * opening the file: a row whose file is already gone still needs the
     * row deleted, and a consent result is verified against the row.
     * An inconclusive query counts as existing, so nothing is forgotten
     * from the index on a guess.
     */
    fun mediaRowExists(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns._ID),
            null,
            null,
            null,
        )?.use { it.moveToFirst() } ?: false
    }.getOrDefault(true)

    /** True once a consent delete has actually removed the row. */
    fun mediaRowGone(context: Context, uri: Uri): Boolean = !mediaRowExists(context, uri)

    /**
     * The MediaStore row for a plain path. Matched on the full DATA path
     * first; failing that, the full RELATIVE_PATH + display name (+ size
     * when the file is readable), so deep folders and same-named files in
     * sibling folders resolve to the right row.
     */
    private fun mediaRowForPath(context: Context, file: File): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        fun query(selection: String, args: Array<String>): Uri? = runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID),
                selection,
                args,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) null
                else ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0),
                )
            }
        }.getOrNull()

        query(
            "${MediaStore.MediaColumns.DATA} = ?",
            arrayOf(file.absolutePath),
        )?.let { return it }

        val relative = LocalDeleteClassifier.relativePathFor(file.absolutePath)
            ?: return null
        val size = runCatching { file.length() }.getOrDefault(0L)
        if (size > 0L) {
            query(
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND " +
                    "${MediaStore.MediaColumns.SIZE} = ?",
                arrayOf(file.name, relative, size.toString()),
            )?.let { return it }
        }
        return query(
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(file.name, relative),
        )
    }

    /** Drop deleted tracks from the index and the selected/excluded sets. */
    fun forgetDeletedLocalSongs(context: Context, songs: List<Song>) {
        if (songs.isEmpty()) return
        // One index rewrite for the whole batch, not one per song.
        // Canonical matching removes whichever scan leg's copy is in
        // the dataset, not just the copy that was deleted.
        val canonicalKeys = canonicalSongKeys(
            songs.flatMap { songIdentityKeys(it) },
        )
        fun Song.isDeleted(): Boolean =
            songIdentityKeys(this).any { canonicalSongKey(it) in canonicalKeys }
        val current = allLocalSongsFlow.value
        val updated = current.filterNot { it.isDeleted() }
        if (updated.size != current.size) {
            allLocalSongsFlow.value = updated
            saveCachedIndex(context, updated)
        }
        // A deleted file is gone from discovery too (unlike an excluded
        // one, which stays listed in the drill-down).
        discoveredLocalSongsFlow.value =
            discoveredLocalSongsFlow.value.filterNot { it.isDeleted() }
        val selected = AppSettings.localMusicSelectedSongs.value
        val keptSelected = selected.filterNot {
            canonicalSongKey(it) in canonicalKeys
        }.toSet()
        if (keptSelected.size != selected.size) {
            AppSettings.setLocalMusicSelectedSongs(keptSelected)
        }
        val excluded = AppSettings.localMusicExcludedSongs.value
        val keptExcluded = excluded.filterNot {
            canonicalSongKey(it) in canonicalKeys
        }.toSet()
        if (keptExcluded.size != excluded.size) {
            AppSettings.setLocalMusicExcludedSongs(keptExcluded)
        }
    }

    fun saveCachedIndex(context: Context, songs: List<Song>) {
        runCatching {
            val file = getIndexFile(context)
            val root = org.json.JSONObject()
            root.put("version", LOCAL_TRACKS_INDEX_VERSION)
            val jsonArray = org.json.JSONArray()
            for (song in songs) {
                val obj = org.json.JSONObject()
                obj.put("id", song.videoId)
                obj.put("title", song.title)
                obj.put("artist", song.artist)
                song.thumbnailUrl?.let { obj.put("thumbnailUrl", it) }
                song.durationText?.let { obj.put("durationText", it) }
                song.albumName?.let { obj.put("albumName", it) }
                song.localUri?.let { obj.put("localUri", it) }
                song.localPath?.let { obj.put("localPath", it) }
                song.localDateAddedSeconds?.let { obj.put("dateAdded", it) }
                song.localDateModifiedSeconds?.let { obj.put("dateModified", it) }
                song.trackNumber?.let { obj.put("trackNumber", it) }
                song.folderUri?.let { obj.put("folderUri", it) }
                song.audioCodec?.let { obj.put("audioCodec", it) }
                song.audioBitDepth?.let { obj.put("audioBitDepth", it) }
                song.audioSampleRateHz?.let { obj.put("audioSampleRateHz", it) }
                song.audioKbps?.let { obj.put("audioKbps", it) }
                jsonArray.put(obj)
            }
            root.put("tracks", jsonArray)
            val tmp = File(context.filesDir, "$LOCAL_TRACKS_INDEX_FILE.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "Failed saving local tracks index: ${it.message}") }
    }

    fun init(context: Context) {
        if (allLocalSongsFlow.value.isEmpty()) {
            val cached = loadCachedIndex(context)
            if (cached.isNotEmpty()) {
                // The cache may predate the current scan mode: with
                // `All audio folders` OFF, device-wide rows from an older
                // scan must not resurrect before the first refresh.
                val gated = filterSongsForScanMode(
                    cached,
                    scanAll = AppSettings.scanAllAudioFolders.value,
                    customFolders = getCustomFolderUris(),
                    selectedSongs = AppSettings.localMusicSelectedSongs.value,
                ).filterNot {
                    isSongExcluded(it, AppSettings.localMusicExcludedSongs.value) ||
                        isFolderBlocked(
                            it.folderUri,
                            AppSettings.localMusicExcludedFolders.value,
                            AppSettings.removedAudioFolders.value,
                        )
                }
                discoveredLocalSongsFlow.value = gated
                allLocalSongsFlow.value = gated
                updateActiveFolders(context, gated)
            }
        }
        // Picked folders with no collected song belonging to them mean
        // the cache predates the pick (or dropped its SAF rows): owe a
        // repository-owned refresh so counts and Local settle without
        // waiting for some screen to ask.
        if (customFoldersMissingSongs(
                getCustomFolderUris(),
                discoveredLocalSongsFlow.value,
            )
        ) {
            requestRefresh(context)
        }
        registerContentObserver(context.applicationContext)
    }

    private val scanMutex = Mutex()
    // Supervisor: one failed scan/enrichment must not cancel the scope
    // (and with it every later refresh) for the rest of the process.
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var enrichmentJob: Job? = null
    private var debounceJob: Job? = null
    @Volatile
    private var isObserverRegistered = false
    private val activeScansCount = java.util.concurrent.atomic.AtomicInteger(0)

    private suspend fun <T> withScanning(block: suspend () -> T): T {
        activeScansCount.incrementAndGet()
        isScanningFlow.value = true
        try {
            return block()
        } finally {
            if (activeScansCount.decrementAndGet() <= 0) {
                isScanningFlow.value = false
            }
        }
    }

    // ── One dataset, repository-owned refresh ────────────────────────
    //
    // discoveredLocalSongsFlow is the single dataset (excluded tracks
    // included); allLocalSongsFlow is always its gated derivation.
    // Refreshes run on repositoryScope, never on a caller's scope: a
    // dialog dismissing (Done) must not cancel a queued scan, which
    // used to leave the card/Local at 0 while the drill-down — which
    // scanned the folder itself — showed the tracks.

    private val refreshLock = Any()
    private var refreshJob: Job? = null
    private var refreshQueued = false
    private var queuedForceRescan = false
    private var refreshDebounceJob: Job? = null

    /**
     * Ask for a refresh without owning it. Requests arriving while a
     * scan runs coalesce into one rerun afterwards, so settings
     * changed mid-scan are always rescanned with a fresh snapshot.
     */
    fun requestRefresh(context: Context, forceRescan: Boolean = false) {
        val appContext = context.applicationContext
        synchronized(refreshLock) {
            val active = refreshJob
            if (active != null && active.isActive) {
                refreshQueued = true
                queuedForceRescan = queuedForceRescan || forceRescan
                return
            }
            refreshJob = repositoryScope.launch {
                var force = forceRescan
                var again = true
                while (again) {
                    runCatching {
                        if (force) {
                            forceRescanLocalMusic(appContext)
                        } else {
                            refreshLocalMusic(appContext)
                        }
                    }.onFailure {
                        Log.w(TAG, "Local music refresh failed: ${it.message}")
                    }
                    synchronized(refreshLock) {
                        again = refreshQueued
                        force = queuedForceRescan
                        refreshQueued = false
                        queuedForceRescan = false
                        if (!again) refreshJob = null
                    }
                }
            }
        }
    }

    /**
     * Debounced [requestRefresh] for rapid toggles: the local dataset
     * is updated immediately (see [applyExclusionChangeLocally]), the
     * confirming rescan runs once, on the repository scope, even if
     * the dialog that toggled is long dismissed.
     */
    fun requestRefreshDebounced(context: Context, delayMs: Long = 800L) {
        val appContext = context.applicationContext
        synchronized(refreshLock) {
            refreshDebounceJob?.cancel()
            refreshDebounceJob = repositoryScope.launch {
                delay(delayMs)
                requestRefresh(appContext)
            }
        }
    }

    /**
     * Fingerprint of the settings a scan's result depends on (song
     * exclusions excluded — those apply locally). A change since the
     * last completed refresh means the dataset is stale.
     */
    internal fun localSettingsFingerprint(
        scanAll: Boolean,
        customFolders: Set<String>,
        selectedSongs: Set<String>,
        excludedFolders: Set<String>,
        removedFolders: Set<String>,
        filterNonMusic: Boolean,
    ): String = listOf(
        scanAll.toString(),
        customFolders.map { folderIdentityKey(it) }.sorted().joinToString(","),
        canonicalSongKeys(selectedSongs).sorted().joinToString(","),
        excludedFolders.map { folderIdentityKey(it) }.sorted().joinToString(","),
        removedFolders.map { folderIdentityKey(it) }.sorted().joinToString(","),
        filterNonMusic.toString(),
    ).joinToString("|")

    private fun currentSettingsFingerprint(): String = localSettingsFingerprint(
        scanAll = AppSettings.scanAllAudioFolders.value,
        customFolders = getCustomFolderUris(),
        selectedSongs = AppSettings.localMusicSelectedSongs.value,
        excludedFolders = AppSettings.localMusicExcludedFolders.value,
        removedFolders = AppSettings.removedAudioFolders.value,
        filterNonMusic = AppSettings.filterNonMusicAudio.value,
    )

    @Volatile
    private var lastRefreshFingerprint: String? = null

    /**
     * Whether the in-memory dataset cannot answer for the current
     * settings: scan settings changed since the last completed
     * refresh, or no refresh has run yet and picked folders have no
     * collected song (cache seeded before the pick). A picked folder
     * that a completed refresh found empty is an accurate zero, not
     * stale — it must not trigger a rescan on every read.
     */
    private fun datasetStale(
        customFolders: Set<String>,
        discoveredSongs: List<Song>,
    ): Boolean {
        val last = lastRefreshFingerprint
        return if (last != null) {
            last != currentSettingsFingerprint()
        } else {
            customFoldersMissingSongs(customFolders, discoveredSongs)
        }
    }

    /** Included = discovered, scan-mode gated, exclusions applied. */
    private fun gatedIncluded(songs: List<Song>): List<Song> {
        val canonicalExcluded =
            canonicalSongKeys(AppSettings.localMusicExcludedSongs.value)
        val excludedFolders = AppSettings.localMusicExcludedFolders.value
        val removedFolders = AppSettings.removedAudioFolders.value
        return filterSongsForScanMode(
            songs,
            scanAll = AppSettings.scanAllAudioFolders.value,
            customFolders = getCustomFolderUris(),
            selectedSongs = AppSettings.localMusicSelectedSongs.value,
        ).filterNot { song ->
            isSongExcludedCanonical(song, canonicalExcluded) ||
                isFolderBlocked(song.folderUri, excludedFolders, removedFolders)
        }
    }

    /**
     * Publish [discovered] as the one dataset and derive everything
     * else from it: included list, persisted index, folder counts
     * (included/total). Returns the included list.
     */
    private val datasetLock = Any()

    private fun publishDataset(
        context: Context,
        discovered: List<Song>,
        persistIndex: Boolean = true,
    ): List<Song> =
        synchronized(datasetLock) {
            val included = gatedIncluded(discovered)
            discoveredLocalSongsFlow.value = discovered
            allLocalSongsFlow.value = included
            if (persistIndex) saveCachedIndex(context, included)
            updateActiveFolders(context, included)
            included
        }

    /**
     * Apply a song include/exclude toggle to the dataset immediately —
     * flows, counts and the persisted index move now, without a full
     * rescan per tap. Pair with [requestRefreshDebounced] for the
     * confirming scan. The union with the included list keeps songs
     * that only exist there (enriched rows) in the dataset.
     */
    fun applyExclusionChangeLocally(context: Context) {
        // Repository scope: publishing writes the index and recounts
        // folders, neither of which belongs on the caller's (UI)
        // thread, and the update must survive the dialog dismissing.
        val appContext = context.applicationContext
        repositoryScope.launch {
            val base = mergeDiscoveredSongs(
                allLocalSongsFlow.value,
                discoveredLocalSongsFlow.value,
            )
            publishDataset(appContext, base)
        }
    }

    fun registerContentObserver(context: Context) {
        if (isObserverRegistered) return
        val appContext = context.applicationContext
        if (!hasStoragePermission(appContext)) return

        synchronized(this) {
            if (isObserverRegistered) return
            runCatching {
                val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        super.onChange(selfChange, uri)
                        debounceJob?.cancel()
                        debounceJob = repositoryScope.launch {
                            delay(1500L)
                            requestRefresh(appContext)
                        }
                    }
                }
                appContext.contentResolver.registerContentObserver(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    true,
                    observer,
                )
                isObserverRegistered = true
            }.onFailure { Log.w(TAG, "Failed registering MediaStore ContentObserver: ${it.message}") }
        }
    }

    private const val LOCAL_ART_DIR = "local_art_full"
    private const val LOCAL_ART_THUMB_DIR = "local_art_thumb"

    fun getLocalArtFile(context: Context, key: String): File {
        return com.music.bitchord.ui.components.localFullArtFile(context, key)
    }

    fun getLocalArtThumbFile(context: Context, key: String): File {
        return com.music.bitchord.ui.components.localThumbFile(context, key)
    }

    fun getCachedLocalArtThumbUri(context: Context, key: String): String? {
        val file = getLocalArtThumbFile(context, key)
        return if (file.exists() && file.length() > 0) {
            "file://${file.absolutePath}"
        } else {
            null
        }
    }

    /**
     * Cached-art verdicts by track key: rows ask during composition,
     * and each ask statted the full and thumb files (plus legacy
     * migration checks). Invalidated when extraction writes art for
     * the key; TTL bounds outside-the-app changes, and the resolver's
     * exists check catches a stale positive.
     */
    private val cachedArtVerdicts =
        java.util.concurrent.ConcurrentHashMap<String, Pair<String?, Long>>()

    fun getCachedLocalArtUri(context: Context, key: String): String? {
        val now = System.currentTimeMillis()
        cachedArtVerdicts[key]?.let { (uri, at) ->
            if (now - at < 30_000L) return uri
        }
        // One-time purge of pre-fix folder-grouped art cached per-track.
        LocalArtworkCache.ensureArtCacheVersion(context)
        val file = getLocalArtFile(context, key)
        val uri = if (file.exists() && file.length() > 0) {
            "file://${file.absolutePath}"
        } else {
            getCachedLocalArtThumbUri(context, key)
        }
        if (cachedArtVerdicts.size > 1024) cachedArtVerdicts.clear()
        cachedArtVerdicts[key] = uri to now
        return uri
    }

    fun extractAndCacheLocalArt(context: Context, audioUriStr: String, key: String): String? {
        val cached = getCachedLocalArtUri(context, key)
        if (cached != null) return cached

        val parsedUri = Uri.parse(audioUriStr)
        val meta = extractMetadataAndArt(context, parsedUri, key)
        cachedArtVerdicts.remove(key)
        return meta?.artworkUri ?: getCachedLocalArtUri(context, key)
    }

    fun extractMetadataAndArt(context: Context, fileUri: Uri, trackKey: String): ExtractedMeta? {
        val uriStr = fileUri.toString()
        val directPath = if (uriStr.startsWith("/")) uriStr else safUriToStoragePath(fileUri)
        val localFile = directPath?.let { File(it) }?.takeIf { it.exists() }

        var metaTitle: String? = null
        var metaArtist: String? = null
        var metaAlbum: String? = null
        var metaDur: Long? = null
        var metaTrack: String? = null
        var picBytes: ByteArray? = null

        // If localFile exists, try direct path first
        if (localFile != null) {
            runCatching {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(localFile.path)
                    metaTitle = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    metaArtist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    metaAlbum = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    metaDur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    metaTrack = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                    picBytes = r.embeddedPicture
                } finally {
                    r.release()
                }
            }
        }

        // 1. Try context.contentResolver.openFileDescriptor(audioUri, "r")?.use { pfd -> retriever.setDataSource(pfd.fileDescriptor) } -> retriever.embeddedPicture
        if (picBytes == null && !uriStr.startsWith("/")) {
            runCatching {
                context.contentResolver.openFileDescriptor(fileUri, "r")?.use { pfd ->
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(pfd.fileDescriptor)
                        if (metaTitle == null) metaTitle = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        if (metaArtist == null) metaArtist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        if (metaAlbum == null) metaAlbum = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                        if (metaDur == null) metaDur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        if (metaTrack == null) metaTrack = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                        picBytes = r.embeddedPicture
                    } finally {
                        r.release()
                    }
                }
            }
        }

        // 2. If null, try retriever.setDataSource(context, audioUri) -> retriever.embeddedPicture
        if (picBytes == null && !uriStr.startsWith("/")) {
            runCatching {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(context, fileUri)
                    if (metaTitle == null) metaTitle = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    if (metaArtist == null) metaArtist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    if (metaAlbum == null) metaAlbum = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    if (metaDur == null) metaDur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    if (metaTrack == null) metaTrack = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                    picBytes = r.embeddedPicture
                } finally {
                    r.release()
                }
            }
        }

        // 3. Lightweight FLAC Picture Block Extractor fallback (handles 24-bit Hi-Res FLAC & ID3v2 APIC)
        if (picBytes == null || picBytes.isEmpty()) {
            picBytes = com.music.bitchord.ui.components.extractFlacPicture(context, fileUri, directPath)
        }

        // 3b. Tag-parser fallback (ID3/FLAC/MP4/Ogg-Opus Vorbis picture) for
        // files whose embedded art MediaMetadataRetriever does not expose —
        // still strictly this file's own picture, read from its own path.
        if (picBytes == null || picBytes.isEmpty()) {
            picBytes = com.music.bitchord.ui.components.extractEmbeddedPictureBytes(context, uriStr)
        }

        // No loadThumbnail / albumart fallback here: both are folder-grouped
        // (one album_id for everything in Music/UMtify), and this path
        // persists what it finds under the track's own key — that is what
        // stuck the first downloaded track's cover on every later track.
        // Only the file's own embedded picture is cached per-track; system
        // folder art is forbidden for every local file.

        // 4. Write bytes atomically to filesDir/local_art_full/<hash>.jpg and filesDir/local_art_thumb/<hash>.jpg
        val artworkBytes = picBytes?.takeIf {
            it.isNotEmpty() && it.size <= com.music.bitchord.data.remote.EmbeddedArt.MAX_PICTURE_BYTES
        }
        var artUri: String? = null
        val artFile = getLocalArtFile(context, trackKey)
        val thumbFile = getLocalArtThumbFile(context, trackKey)

        if (artFile.exists() && artFile.length() > 0) {
            artUri = "file://${artFile.absolutePath}"
        } else if (artworkBytes != null) {
            LocalArtworkCache.saveFullArtIfMissing(context, trackKey, artworkBytes)
            if (artFile.exists() && artFile.length() > 0) artUri = "file://${artFile.absolutePath}"
        } else if (thumbFile.exists() && thumbFile.length() > 0) {
            artUri = "file://${thumbFile.absolutePath}"
        }

        // Generate tiny 128x128 disk thumbnail (~5KB) permanently in filesDir/local_art_thumb
        if (!thumbFile.exists() || thumbFile.length() == 0L) {
            runCatching {
                val rawBytes = artworkBytes ?: artFile.takeIf {
                    it.exists() && it.length() in 1..com.music.bitchord.data.remote.EmbeddedArt.MAX_PICTURE_BYTES.toLong()
                }?.readBytes()
                if (rawBytes != null && rawBytes.isNotEmpty()) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                    val sampleSize = com.music.bitchord.ui.components.calculateInSampleSize(bounds.outWidth, bounds.outHeight, 128)
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
                    if (bmp != null) {
                        val scaled = if (bmp.width > 128 || bmp.height > 128) {
                            Bitmap.createScaledBitmap(bmp, 128, 128, true)
                        } else {
                            bmp
                        }
                        val tmpThumb = File(thumbFile.parentFile, "${thumbFile.name}.tmp")
                        FileOutputStream(tmpThumb).use { out ->
                            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                        }
                        if (scaled != bmp) bmp.recycle()
                        scaled.recycle()
                        if (!tmpThumb.renameTo(thumbFile)) {
                            tmpThumb.copyTo(thumbFile, overwrite = true)
                            tmpThumb.delete()
                        }
                        if (artUri == null) artUri = "file://${thumbFile.absolutePath}"
                    }
                }
            }
        }

        val resolvedTitle = metaTitle?.cleanTag()
        val resolvedArtist = metaArtist?.cleanTag()
        // No title-keyed (meta/universal) cache writes: keyed by title alone,
        // they served one track's cover for same-titled tracks.

        if (artUri != null) {
            runCatching {
                cachedArtVerdicts.remove(trackKey)
                LocalArtworkCache.removeNoArt(context, trackKey)
                LocalArtworkCache.removeNoArt(context, uriStr)
                if (directPath != null) LocalArtworkCache.removeNoArt(context, directPath)
                LocalArtworkCache.prewarm(artUri, 160, context)
            }
        }

        val quality = probeAudioQuality(context, fileUri, directPath)
        return ExtractedMeta(
            title = resolvedTitle,
            artist = resolvedArtist,
            album = metaAlbum?.cleanTag(),
            durationMs = metaDur,
            trackNumber = trackNumberFromTag(metaTrack),
            artworkUri = artUri,
            audioCodec = quality?.codec,
            audioBitDepth = quality?.bitDepth,
            audioSampleRateHz = quality?.sampleRateHz,
            audioKbps = quality?.kbps,
        )
    }


    internal class ProbedQuality(
        val codec: String?,
        val bitDepth: Int?,
        val sampleRateHz: Int?,
        val kbps: Int?,
    )

    /**
     * Factual quality of one on-device file, probed from the file itself:
     * MediaExtractor track format for codec/sample-rate/bitrate, plus the
     * FLAC STREAMINFO / WAV fmt header for exact bit depth (the extractor
     * does not state it). Bounded: one extractor open and at most 256 KB
     * of head bytes. Runs only inside background enrichment passes (Local
     * Music here, Downloads in Downloads) and the result is persisted, so
     * scrolling never probes.
     */
    internal fun probeAudioQuality(context: Context, fileUri: Uri, directPath: String?): ProbedQuality? {
        var codec: String? = null
        var sampleRateHz: Int? = null
        var kbps: Int? = null
        runCatching {
            val extractor = MediaExtractor()
            try {
                val file = directPath?.let { File(it) }?.takeIf { it.exists() }
                if (file != null) extractor.setDataSource(file.path)
                else extractor.setDataSource(context, fileUri, null)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!mime.startsWith("audio/")) continue
                    codec = when (mime.lowercase(Locale.ROOT)) {
                        "audio/flac", "audio/x-flac" -> "flac"
                        "audio/alac" -> "alac"
                        "audio/mp4a-latm", "audio/aac" -> "aac"
                        "audio/mpeg" -> "mp3"
                        "audio/opus" -> "opus"
                        "audio/vorbis" -> "ogg"
                        "audio/eac3-joc", "audio/ac4" -> "dolby"
                        "audio/eac3" -> "eac3"
                        "audio/raw", "audio/wav", "audio/x-wav" -> "wav"
                        else -> null
                    }
                    sampleRateHz = runCatching {
                        format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }.getOrNull()?.takeIf { it > 0 }
                    kbps = runCatching {
                        format.getInteger(MediaFormat.KEY_BIT_RATE)
                    }.getOrNull()?.takeIf { it > 0 }?.let { (it + 500) / 1000 }
                    break
                }
            } finally {
                extractor.release()
            }
        }
        var bitDepth: Int? = null
        if (codec == "flac" || codec == "wav" || codec == null) {
            val head = runCatching {
                val file = directPath?.let { File(it) }?.takeIf { it.exists() }
                val stream = if (file != null) file.inputStream()
                    else context.contentResolver.openInputStream(fileUri)
                stream?.use { input ->
                        val buffer = ByteArray(262_144)
                        var total = 0
                        while (total < buffer.size) {
                            val read = input.read(buffer, total, buffer.size - total)
                            if (read <= 0) break
                            total += read
                        }
                        buffer.copyOf(total)
                    }
            }.getOrNull()
            if (head != null) {
                fun at(i: Int) = head[i].toInt() and 0xFF
                // FLAC STREAMINFO: sample rate 20-bit, depth 5-bit (+1),
                // packed after ten bytes of block/frame sizes.
                var flacAt = -1
                for (i in 0..head.size - 4) {
                    if (head[i] == 'f'.code.toByte() && head[i + 1] == 'L'.code.toByte() &&
                        head[i + 2] == 'a'.code.toByte() && head[i + 3] == 'C'.code.toByte()
                    ) { flacAt = i; break }
                }
                if (flacAt >= 0 && head.size >= flacAt + 8 + 34) {
                    val body = flacAt + 8
                    val rate = (at(body + 10) shl 12) or (at(body + 11) shl 4) or (at(body + 12) shr 4)
                    val depth = (((at(body + 12) and 0x01) shl 4) or (at(body + 13) shr 4)) + 1
                    if (rate > 0 && depth in 8..32) {
                        codec = "flac"
                        sampleRateHz = rate
                        bitDepth = depth
                    }
                } else if (head.size >= 44 &&
                    String(head, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(head, 8, 4, Charsets.US_ASCII) == "WAVE"
                ) {
                    // fmt chunk: channels 22, sample rate 24, bits 34 (LE).
                    val rate = at(24) or (at(25) shl 8) or (at(26) shl 16) or (at(27) shl 24)
                    val depth = at(34) or (at(35) shl 8)
                    if (rate > 0 && depth in 8..64) {
                        codec = "wav"
                        sampleRateHz = rate
                        bitDepth = depth
                    }
                }
            }
        }
        if (codec == null) return null
        // Lossy kbps from the container is factual; lossless kbps is not
        // shown on the badge, so do not carry a misleading figure.
        val lossless = codec in setOf("flac", "alac", "wav")
        return ProbedQuality(codec, bitDepth, sampleRateHz, if (lossless) null else kbps)
    }

    private fun triggerEnrichmentPass(context: Context, songs: List<Song>) {
        val appContext = context.applicationContext
        enrichmentJob?.cancel()
        enrichmentJob = repositoryScope.launch {
            val toEnrich = songs.filter { song ->
                val uriStr = song.localUri ?: song.videoId
                val cachedArt = getCachedLocalArtUri(appContext, uriStr)
                cachedArt == null || song.durationText == null || song.albumName == null ||
                    song.audioCodec == null ||
                    song.thumbnailUrl?.startsWith("file://") != true
            }
            if (toEnrich.isEmpty()) return@launch

            val dispatcher = Dispatchers.IO.limitedParallelism(4)

            // Batch in chunks of 8 so the UI receives fast progressive updates
            for (chunk in toEnrich.chunked(8)) {
                if (!isActive) break

                val batchResults = coroutineScope {
                    chunk.map { song ->
                        async(dispatcher) {
                            if (!isActive) return@async null
                            val uriStr = song.localUri ?: song.videoId
                            val parsedUri = Uri.parse(uriStr)
                            // One bad file must not fail the whole batch:
                            // awaitAll would otherwise drop every other
                            // song's enrichment in the chunk.
                            val meta = try {
                                extractMetadataAndArt(appContext, parsedUri, uriStr)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                null
                            }
                            if (meta != null) {
                                val (resolvedTitle, resolvedArtist) = resolveTitleAndArtist(
                                    meta.title,
                                    meta.artist,
                                    song.localPath ?: song.localUri ?: song.title,
                                )
                                val newTitle = resolvedTitle
                                val newArtist = resolvedArtist
                                val newAlbum = meta.album ?: song.albumName
                                val newDuration = meta.durationMs?.takeIf { it > 0 }?.let(::formatDuration) ?: song.durationText
                                val newArt = meta.artworkUri ?: song.thumbnailUrl
                                val newTrackNum = meta.trackNumber ?: song.trackNumber

                                val enriched = song.copy(
                                    title = newTitle,
                                    artist = newArtist,
                                    albumName = newAlbum,
                                    durationText = newDuration,
                                    thumbnailUrl = newArt,
                                    trackNumber = newTrackNum,
                                    // "unknown" is the negative cache: probed once,
                                    // could not read it, do not re-probe every refresh.
                                    audioCodec = meta.audioCodec ?: song.audioCodec ?: "unknown",
                                    audioBitDepth = meta.audioBitDepth ?: song.audioBitDepth,
                                    audioSampleRateHz = meta.audioSampleRateHz ?: song.audioSampleRateHz,
                                    audioKbps = meta.audioKbps ?: song.audioKbps,
                                )
                                if (enriched != song) song.videoId to enriched else null
                            } else null
                        }
                    }.awaitAll().filterNotNull().toMap()
                }

                if (batchResults.isNotEmpty() && isActive) {
                    // SAF rows arrive without a duration; once enrichment
                    // knows one, the same sub-30s non-music gate the
                    // MediaStore scan applies removes notification-length
                    // files from picked folders too.
                    fun enrichedList(current: List<Song>): List<Song> = current
                        .map { batchResults[it.videoId] ?: it }
                        .filter { song ->
                            com.music.bitchord.data.model.SongContentFilter.isAllowed(song) &&
                                !(AppSettings.filterNonMusicAudio.value &&
                                    (durationTextMillis(song.durationText)
                                        ?.let { it in 1 until MIN_LOCAL_MUSIC_DURATION_MS }
                                        == true))
                        }
                    val current = allLocalSongsFlow.value
                    val hasChanges = current.any { batchResults.containsKey(it.videoId) && batchResults[it.videoId] != it }
                    if (hasChanges) {
                        val updated = enrichedList(current)
                        allLocalSongsFlow.value = updated
                        saveCachedIndex(appContext, updated)
                    }
                    val discovered = discoveredLocalSongsFlow.value
                    if (discovered.any { batchResults.containsKey(it.videoId) }) {
                        discoveredLocalSongsFlow.value = enrichedList(discovered)
                    }
                }
            }
        }
    }

    fun hasCustomFolders(): Boolean =
        getCustomFolderUris().isNotEmpty() ||
            AppSettings.localMusicSelectedSongs.value.isNotEmpty()

    /**
     * Every user-chosen folder: SAF picks, the legacy single-folder
     * selection and legacy folder entries, deduplicated by identity
     * (a SAF URI wins over a plain path for the same directory, since
     * only the URI carries a persistable grant).
     */
    fun getCustomFolderUris(): Set<String> {
        val all = (
            AppSettings.localMusicCustomFolders.value +
                AppSettings.localMusicFolders.value +
                listOf(AppSettings.localMusicFolderUri.value)
            ).filter { it.isNotBlank() }
        val byIdentity = LinkedHashMap<String, String>()
        for (entry in all.sortedByDescending { it.startsWith("content://") }) {
            byIdentity.putIfAbsent(folderIdentityKey(entry), entry)
        }
        return byIdentity.values.toSet()
    }

    /**
     * Identity-based exclusion: [name] is accepted for call-site
     * compatibility but never consulted — a removed "Music" folder must
     * not hide every other folder that happens to share the name.
     */
    fun isFolderExcludedOrRemoved(path: String?, name: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return isFolderBlocked(
            path,
            AppSettings.localMusicExcludedFolders.value,
            AppSettings.removedAudioFolders.value,
        )
    }

    /**
     * Whether the persisted SAF read grant for [uriString] is still
     * held. A custom folder whose grant was lost (provider reset, card
     * swap) scans as an accurate zero and is restored by re-picking it
     * through Add folder, which re-takes the grant.
     */
    fun hasPersistedReadGrant(context: Context, uriString: String): Boolean {
        if (!uriString.startsWith("content://")) return true
        val identity = folderIdentityKey(uriString)
        return runCatching {
            context.contentResolver.persistedUriPermissions.any { permission ->
                permission.isReadPermission &&
                    folderIdentityKey(permission.uri.toString()) == identity
            }
        }.getOrDefault(false)
    }

    fun getFolderDisplayName(context: Context, uriOrPath: String): String {
        if (uriOrPath.startsWith("content://")) {
            val treeUri = Uri.parse(uriOrPath)
            val docName = runCatching { DocumentFile.fromTreeUri(context, treeUri)?.name }.getOrNull()
            if (!docName.isNullOrBlank()) return docName

            val docId = runCatching {
                if (uriOrPath.contains("/document/")) DocumentsContract.getDocumentId(treeUri)
                else DocumentsContract.getTreeDocumentId(treeUri)
            }.getOrNull()
            if (!docId.isNullOrBlank()) {
                val segment = docId.substringAfterLast(':').substringAfterLast('/')
                if (segment.isNotBlank()) return Uri.decode(segment)
            }
            val lastPath = treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')
            if (!lastPath.isNullOrBlank()) return Uri.decode(lastPath)
            return "Custom Folder"
        }
        return uriOrPath.substringAfterLast('/').ifBlank { "Storage" }
    }

    internal fun safUriToStoragePath(uri: Uri): String? = runCatching {
        val uriStr = uri.toString()
        val docId = if (uriStr.contains("/document/")) {
            DocumentsContract.getDocumentId(uri)
        } else {
            DocumentsContract.getTreeDocumentId(uri)
        }
        if (docId.startsWith("raw:")) {
            return@runCatching docId.removePrefix("raw:")
        }
        val volume = docId.substringBefore(':')
        val relative = docId.substringAfter(':', "").trim('/')
        val volumeRoot = if (volume.equals("primary", ignoreCase = true)) {
            "/storage/emulated/0"
        } else {
            "/storage/$volume"
        }
        listOf(volumeRoot, relative).filter { it.isNotBlank() }.joinToString("/")
    }.getOrNull()

    /**
     * Whether a subdirectory of a picked folder is a non-music bucket
     * (alarms, recordings, …) that the MediaStore gate would also skip.
     * The picked root itself is always scanned — the user chose it.
     */
    private fun isIgnoredSafSubfolder(name: String): Boolean =
        isIgnoredAudioFolder("/picked/$name")

    fun scanSafFolderFast(context: Context, treeUriString: String): List<Song> =
        scanSafFolderFastResult(context, treeUriString).first

    /**
     * [scanSafFolderFast] plus whether the scan actually completed.
     * A lost grant / provider failure returning zero songs must not be
     * mistaken for an empty folder — exclusion pruning keys off this.
     */
    private fun scanSafFolderFastResult(
        context: Context,
        treeUriString: String,
    ): Pair<List<Song>, Boolean> {
        if (!treeUriString.startsWith("content://")) return emptyList<Song>() to false
        val songs = mutableListOf<Song>()
        var queryFailed = false
        // Dedupe by document identity only: two different files that
        // share a name and size are two songs.
        val seenDocuments = mutableSetOf<String>()
        val visitedDirs = mutableSetOf<String>()

        runCatching {
            val treeUri = Uri.parse(treeUriString)
            val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val queue = ArrayDeque<String>()
            queue.add(parentDocId)
            visitedDirs.add(parentDocId)

            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )

            while (queue.isNotEmpty()) {
                val curDocId = queue.removeFirst()
                val curChildrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, curDocId)
                val childrenCursor = context.contentResolver
                    .query(curChildrenUri, projection, null, null, null)
                if (childrenCursor == null) queryFailed = true
                childrenCursor?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(idCol) ?: continue
                        val mime = cursor.getString(mimeCol).orEmpty()
                        val name = cursor.getString(nameCol).orEmpty()

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (isIgnoredSafSubfolder(name)) continue
                            if (visitedDirs.add(docId)) {
                                queue.add(docId)
                            }
                        } else if (isEligibleSafAudioFile(name, mime)) {
                            val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            if (!seenDocuments.add(fileUri.toString())) continue
                            val modTime = if (modCol >= 0 && !cursor.isNull(modCol)) cursor.getLong(modCol) / 1000 else null
                            songs.add(buildSongFast(context, fileUri, docId, name, modTime, folderUri = treeUriString))
                        }
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "Fast SAF query failed for $treeUriString: ${it.message}")
            queryFailed = true
            if (songs.isEmpty()) {
                val (fallbackSongs, fallbackOk) =
                    scanSafTreeFallback(context, treeUriString)
                songs.addAll(fallbackSongs)
                if (fallbackOk) queryFailed = false
            }
        }

        return songs to !queryFailed
    }

    fun scanSafTree(context: Context, treeUriString: String): List<Song> {
        return scanSafFolderFast(context, treeUriString)
    }

    private fun scanSafTreeFallback(
        context: Context,
        treeUriString: String,
    ): Pair<List<Song>, Boolean> {
        val uri = Uri.parse(treeUriString)
        val root = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
            ?: return emptyList<Song>() to false
        val songs = mutableListOf<Song>()
        val seenDocuments = mutableSetOf<String>()
        val visitedDirs = mutableSetOf<String>()
        val queue = ArrayDeque<DocumentFile>()
        queue.add(root)
        visitedDirs.add(root.uri.toString())

        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            val files = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (file in files) {
                if (file.isDirectory) {
                    if (isIgnoredSafSubfolder(file.name.orEmpty())) continue
                    if (visitedDirs.add(file.uri.toString())) queue.add(file)
                } else if (file.isFile) {
                    val name = file.name.orEmpty()
                    if (!isEligibleSafAudioFile(name, file.type)) continue
                    if (!seenDocuments.add(file.uri.toString())) continue

                    val modified = file.lastModified().takeIf { it > 0 }?.div(1000)
                    songs.add(buildSongFast(context, file.uri, file.uri.toString(), name, modified, folderUri = treeUriString))
                }
            }
        }
        // listFiles() cannot tell an empty folder from a lost grant;
        // only a non-empty fallback proves the scan worked.
        return songs to songs.isNotEmpty()
    }

    private fun buildSongFast(
        context: Context,
        fileUri: Uri,
        docId: String,
        fileName: String,
        modifiedSeconds: Long?,
        folderUri: String? = null,
    ): Song {
        val uriStr = fileUri.toString()
        val (title, artist) = resolveTitleAndArtist(null, null, fileName)

        val directPath = safUriToStoragePath(fileUri)
        val cachedArt = getCachedLocalArtUri(context, uriStr)
        val artworkUrl = cachedArt ?: "local_art://$uriStr"

        return Song(
            videoId = uriStr,
            title = title,
            artist = artist,
            thumbnailUrl = artworkUrl,
            durationText = null,
            albumName = null,
            localUri = uriStr,
            localPath = directPath ?: uriStr,
            localDateAddedSeconds = modifiedSeconds,
            localDateModifiedSeconds = modifiedSeconds,
            trackNumber = null,
            folderUri = folderUri,
        )
    }

    fun getFileNameFromUri(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    suspend fun refreshFoldersAndSongs(context: Context): List<Song> =
        refreshLocalMusic(context)

    suspend fun forceRescanLocalMusic(context: Context): List<Song> = withScanning {
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            registerContentObserver(appContext)

            val targetDirs = mutableSetOf<File>()
            val scanAll = AppSettings.scanAllAudioFolders.value
            val customFolders = getCustomFolderUris()

            if (scanAll) {
                // 1. Standard public music dirs
                runCatching {
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)?.takeIf { it.exists() }?.let {
                        targetDirs.add(it)
                    }
                }
                runCatching {
                    val root = Environment.getExternalStorageDirectory()
                    if (root != null && root.exists()) {
                        listOf("Music", "My Music", "Download", "Audio").forEach { sub ->
                            val dir = File(root, sub)
                            if (dir.exists() && dir.isDirectory) targetDirs.add(dir)
                        }
                    }
                }

                // 2. Active and detected device folders
                (activeAudioFoldersFlow.value + detectedAudioFolders.value).forEach { folder ->
                    if (folder.path.startsWith("/")) {
                        val f = File(folder.path)
                        if (f.exists() && f.isDirectory) targetDirs.add(f)
                    }
                }
            }

            // Custom folders are always rescanned; with `All audio
            // folders` OFF they are the *only* directories touched, so a
            // force rescan never re-indexes the whole device behind the
            // user's back.
            customFolders.forEach { entry ->
                val path = if (entry.startsWith("content://")) {
                    runCatching { safUriToStoragePath(Uri.parse(entry)) }.getOrNull()
                } else {
                    entry
                }
                if (path != null && path.startsWith("/")) {
                    val f = File(path)
                    if (f.exists() && f.isDirectory) targetDirs.add(f)
                }
            }

            // 3. Known song parent folders, gated by the same scan mode
            filterSongsForScanMode(
                allLocalSongsFlow.value,
                scanAll = scanAll,
                customFolders = customFolders,
                selectedSongs = AppSettings.localMusicSelectedSongs.value,
            ).forEach { song ->
                val p = song.localPath
                if (p != null && p.startsWith("/")) {
                    val parent = File(p).parentFile
                    if (parent != null && parent.exists() && parent.isDirectory) {
                        targetDirs.add(parent)
                    }
                }
            }

            // Collect all audio files in targetDirs (skip ignored & umtify folders)
            val filesToScan = mutableListOf<String>()
            val dirPathsToScan = mutableListOf<String>()

            for (dir in targetDirs) {
                if (isIgnoredAudioFolder(dir.absolutePath) || isUmtifyPath(dir.absolutePath)) continue
                dirPathsToScan.add(dir.absolutePath)
                runCatching {
                    dir.walkTopDown()
                        .maxDepth(5)
                        .filter { file ->
                            file.isFile && isAudioFileName(file.name) &&
                                !isUmtifyPath(file.absolutePath) &&
                                !isIgnoredAudioFolder(file.parent)
                        }
                        .forEach { file ->
                            filesToScan.add(file.absolutePath)
                        }
                }
            }

            val allPaths = (dirPathsToScan + filesToScan).distinct()
            if (allPaths.isNotEmpty()) {
                runCatching {
                    withTimeoutOrNull(6000L) {
                        suspendCancellableCoroutine<Unit> { cont ->
                            var remaining = allPaths.size
                            val lock = Any()
                            MediaScannerConnection.scanFile(
                                appContext,
                                allPaths.toTypedArray(),
                                null,
                            ) { _, _ ->
                                synchronized(lock) {
                                    remaining--
                                    if (remaining <= 0) {
                                        if (cont.isActive) {
                                            cont.resume(Unit)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            refreshLocalMusic(appContext)
        }
    }

    suspend fun getLocalMusic(context: Context): List<Song> = withContext(Dispatchers.IO) {
        val customUris = getCustomFolderUris()
        val current = allLocalSongsFlow.value
        val discovered = discoveredLocalSongsFlow.value
        if (current.isNotEmpty() || discovered.isNotEmpty()) {
            // The in-memory dataset is only trusted when it covers the
            // current settings. Picked folders with no collected song
            // belonging to them, or scan settings changed since the
            // last completed refresh, mean it is stale — the old code
            // returned the gated remainder forever, so Local stayed at
            // 0 while the manager drill-down listed the tracks.
            if (datasetStale(customUris, discovered)) {
                return@withContext refreshLocalMusic(context, onlyIfStale = true)
            }
            // OFF with no custom folders/selected songs gates to empty —
            // the old code only filtered when custom folders existed, so
            // turning `All audio folders` off kept the whole library.
            val filtered = gatedIncluded(
                mergeDiscoveredSongs(current, discovered),
            )
            if (filtered != current) {
                allLocalSongsFlow.value = filtered
                // An empty gate result without permission may be a
                // settings reset, not an empty device: never persist
                // it over the cached index.
                if (filtered.isNotEmpty() || hasStoragePermission(context)) {
                    saveCachedIndex(context, filtered)
                }
                updateActiveFolders(context, filtered)
            }
            return@withContext filtered
        }
        val cached = loadCachedIndex(context)
        if (cached.isNotEmpty()) {
            // A cache with nothing from the picked folders cannot
            // answer for them; refresh instead of seeding zero counts.
            if (customFoldersMissingSongs(customUris, cached)) {
                return@withContext refreshLocalMusic(context, onlyIfStale = true)
            }
            val toUse = gatedIncluded(cached)
            discoveredLocalSongsFlow.value = toUse
            allLocalSongsFlow.value = toUse
            updateActiveFolders(context, toUse)
            return@withContext toUse
        }
        refreshLocalMusic(context)
    }

    /**
     * Every discovered track in one folder, excluded ones included, for
     * the manager drill-down. One dataset: a SAF folder is scanned and
     * merged into the discovered/included flows (respecting scan-mode
     * gates and exclusions) instead of returning a private list the
     * card and Local never see — that split is how the drill-down
     * showed 32 tracks over a 0-track card. Plain device folders rely
     * on the refresh dataset, refreshing first when it has none of
     * the folder's tracks.
     */
    suspend fun getFolderSongsRaw(context: Context, folderPath: String): List<Song> =
        withContext(Dispatchers.IO) {
            if (folderPath.startsWith("content://")) {
                val scanned = scanSafFolderFast(context, folderPath)
                    .filterNot {
                        isUmtifyPath(it.localPath) || isUmtifyPath(it.localUri)
                    }
                if (scanned.isNotEmpty()) {
                    // Scan-mode gate only: excluded tracks stay in the
                    // discovered dataset so they can be re-included.
                    val gatedScanned = filterSongsForScanMode(
                        scanned,
                        scanAll = AppSettings.scanAllAudioFolders.value,
                        customFolders = getCustomFolderUris(),
                        selectedSongs = AppSettings.localMusicSelectedSongs.value,
                    ).filterNot { song ->
                        isFolderBlocked(
                            song.folderUri,
                            AppSettings.localMusicExcludedFolders.value,
                            AppSettings.removedAudioFolders.value,
                        )
                    }
                    val base = mergeDiscoveredSongs(
                        allLocalSongsFlow.value,
                        discoveredLocalSongsFlow.value,
                    )
                    val merged = mergeDiscoveredSongs(base, gatedScanned)
                    publishDataset(context, merged)
                    return@withContext merged.filter { songInFolder(it, folderPath) }
                }
                // Scan found nothing (empty folder or lost grant): fall
                // through to whatever the dataset already holds.
            }
            val discovered = discoveredLocalSongsFlow.value
                .filter { songInFolder(it, folderPath) }
            if (discovered.isNotEmpty()) return@withContext discovered
            refreshLocalMusic(context)
            discoveredLocalSongsFlow.value.filter { songInFolder(it, folderPath) }
        }

    suspend fun refreshLocalMusic(
        context: Context,
        onlyIfStale: Boolean = false,
    ): List<Song> = scanMutex.withLock {
        // Rechecked under the mutex: concurrent readers that all saw
        // a stale dataset queue here, but only the first rescans —
        // the rest return the dataset that scan just published.
        if (onlyIfStale &&
            !datasetStale(getCustomFolderUris(), discoveredLocalSongsFlow.value)
        ) {
            return@withLock gatedIncluded(
                mergeDiscoveredSongs(
                    allLocalSongsFlow.value,
                    discoveredLocalSongsFlow.value,
                ),
            )
        }
        withScanning {
            withContext(Dispatchers.IO) {
                registerContentObserver(context.applicationContext)
                val hasPerm = hasStoragePermission(context)
            // Snapshot every setting this scan depends on, up front.
            // Exclusions in particular: pruning may only consider the
            // snapshot, so a toggle made mid-scan can never be pruned
            // away by the scan that predates it (checkbox snap-back).
            val customUris = getCustomFolderUris()
            val scanAll = AppSettings.scanAllAudioFolders.value
            val selectedIndividualSongs = AppSettings.localMusicSelectedSongs.value
            val excludedSongsAtScanStart =
                AppSettings.localMusicExcludedSongs.value
            val excludedFolders = AppSettings.localMusicExcludedFolders.value
            val removedFolders = AppSettings.removedAudioFolders.value
            val filterNonMusic = AppSettings.filterNonMusicAudio.value
            val fingerprintAtScanStart = localSettingsFingerprint(
                scanAll = scanAll,
                customFolders = customUris,
                selectedSongs = selectedIndividualSongs,
                excludedFolders = excludedFolders,
                removedFolders = removedFolders,
                filterNonMusic = filterNonMusic,
            )

            if (!scanAll && customUris.isEmpty() && selectedIndividualSongs.isEmpty()) {
                // `All audio folders` OFF with nothing chosen means an
                // empty local library. The old early-return resurrected
                // whatever folders/songs were already in memory, so
                // turning the switch off changed nothing.
                activeAudioFoldersFlow.value = emptyList()
                detectedAudioFolders.value = emptyList()
                discoveredLocalSongsFlow.value = emptyList()
                allLocalSongsFlow.value = emptyList()
                // Without permission this empty may be a settings
                // reset (flavor switch / clear data), not a choice:
                // keep the persisted index so granting permission and
                // re-enabling scan-all brings the library back.
                if (shouldPersistRefreshedIndex(
                        hasPermission = hasPerm,
                        mediaStoreLegNeeded = true,
                        scanSucceeded = true,
                    )
                ) {
                    saveCachedIndex(context, emptyList())
                }
                lastRefreshFingerprint = fingerprintAtScanStart
                return@withContext emptyList()
            }
            if (!hasPerm && customUris.isEmpty() && selectedIndividualSongs.isEmpty()) {
                // No permission proves nothing about the device: keep
                // the cached index and flows exactly as they were.
                // The old code published empty and persisted it, so
                // Local stayed 0 even after permission was granted
                // until a full rescan happened to run.
                val preserved = mergeDiscoveredSongs(
                    allLocalSongsFlow.value,
                    discoveredLocalSongsFlow.value,
                ).ifEmpty { gatedIncluded(loadCachedIndex(context)) }
                val extra = extraLocalMusic?.invoke(context, preserved)
                    ?: preserved
                discoveredLocalSongsFlow.value = extra
                allLocalSongsFlow.value = gatedIncluded(extra)
                // Only a genuinely successful extra scan (TV/USB) may
                // write, and only the merged result, never empty.
                if (extra.isNotEmpty() && extra !== preserved) {
                    saveCachedIndex(context, gatedIncluded(extra))
                }
                lastRefreshFingerprint = fingerprintAtScanStart
                return@withContext gatedIncluded(extra)
            }

            // Prune phantom custom entries: UMtify's own downloads folder
            // and legacy plain paths that no longer exist. A SAF folder
            // with a lost grant is kept — it lists at an accurate zero
            // and re-picking it restores access.
            val currentCustom = AppSettings.localMusicCustomFolders.value
            val cleanedCustom = currentCustom
                .filterNot { entry ->
                    isUmtifyPath(entry) ||
                        (entry.startsWith("/") && !File(entry).exists())
                }
                .distinctBy { folderIdentityKey(it) }
                .toSet()
            if (cleanedCustom != currentCustom) {
                AppSettings.setLocalMusicCustomFolders(cleanedCustom)
            }
            val currentFolders = AppSettings.localMusicFolders.value
            val cleanedFolders = currentFolders
                .filterNot { entry ->
                    isUmtifyPath(entry) ||
                        (entry.startsWith("/") && !File(entry).exists())
                }
                .distinctBy { folderIdentityKey(it) }
                .toSet()
            if (cleanedFolders != currentFolders) {
                AppSettings.setLocalMusicFolders(cleanedFolders)
            }

            // Discovered = everything found, excluded included; the
            // included list is derived at the end. Excluded songs stay
            // discovered so their exclusion survives and the drill-down
            // can offer them back.
            val collectedSongs = mutableListOf<Song>()
            // Canonical-identity dedupe across scan legs: the SAF copy
            // and the MediaStore copy of one file are one song.
            val seenCanonicalKeys = mutableSetOf<String>()
            fun collect(song: Song): Boolean {
                val keys = canonicalSongKeys(songIdentityKeys(song))
                if (keys.any { it in seenCanonicalKeys }) return false
                seenCanonicalKeys.addAll(keys)
                collectedSongs.add(song)
                return true
            }
            // Pruning exclusions is only safe after a complete scan:
            // device-wide leg run, permission held, no folder blocked,
            // no leg failed. Anything less and "not discovered" does
            // not mean "gone" (see pruneExcludedSongs).
            var scanComplete = scanAll && hasPerm &&
                excludedFolders.isEmpty() && removedFolders.isEmpty()
            // Legacy plain-path folders are served from MediaStore rows
            // under that path (below), not by pretending the path is a
            // SAF tree.
            val plainPathFolders = customUris.filter { it.startsWith("/") }
            val safFolders = customUris.filter { it.startsWith("content://") }
            val failedSafFolders = mutableListOf<String>()
            var mediaStoreLegFailed = false
            var failedSelectedSongs = 0

            // 1. Scan custom SAF folders. An explicitly picked folder is
            // scanned even if its name is a non-music bucket elsewhere
            // (the user chose it); only UMtify's own folder and an
            // identity-matched removal/exclusion block it. A lost grant
            // scans as zero and the folder still lists at zero.
            for (uriStr in safFolders) {
                if (isFolderBlocked(uriStr, excludedFolders, removedFolders)) {
                    scanComplete = false
                    continue
                }
                if (isUmtifyPath(uriStr)) continue
                val (safSongs, safScanOk) =
                    scanSafFolderFastResult(context, uriStr)
                if (!safScanOk) {
                    scanComplete = false
                    failedSafFolders += uriStr
                }
                for (safSong in safSongs) {
                    if (isUmtifyPath(safSong.localPath) ||
                        isUmtifyPath(safSong.localUri)
                    ) continue
                    collect(safSong)
                }
            }

            // 2. Individually selected songs: extra inclusions on top of
            // whatever folders provide, never a whitelist over them.
            for (songUriStr in selectedIndividualSongs) {
                if (isUmtifyPath(songUriStr)) continue
                if (canonicalSongKey(songUriStr) in seenCanonicalKeys) continue

                runCatching {
                    val uri = Uri.parse(songUriStr)
                    val fileName = getFileNameFromUri(context, uri) ?: "Selected Track"
                    val song = buildSongFast(context, uri, songUriStr, fileName, null, folderUri = null)
                    collect(song)
                }.onFailure {
                    scanComplete = false
                    failedSelectedSongs++
                }
            }

            // 3. Scan MediaStore when `All audio folders` is on, or to
            // serve legacy plain-path custom folders (rows outside those
            // folders are dropped below when scanAll is off).
            if ((scanAll || plainPathFolders.isNotEmpty()) && hasPerm) {
                val videoIdByUri = Downloads.saved.value.entries.associate { (id, uri) -> uri to id }
                val projection = mutableListOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATA,
                    MediaStore.Audio.Media.DATE_ADDED,
                    MediaStore.Audio.Media.DATE_MODIFIED,
                    MediaStore.Audio.Media.TRACK,
                    MediaStore.Audio.Media.BUCKET_DISPLAY_NAME,
                ).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        add(MediaStore.Audio.Media.RELATIVE_PATH)
                    }
                }.toTypedArray()

                val selection = if (filterNonMusic) {
                    buildString {
                        append("${MediaStore.Audio.Media.IS_MUSIC} != 0")
                        append(
                            " AND (${MediaStore.Audio.Media.DURATION} >= ?" +
                                " OR ${MediaStore.Audio.Media.DURATION} <= 0" +
                                " OR ${MediaStore.Audio.Media.DURATION} IS NULL)",
                        )
                        append(" AND ${MediaStore.Audio.Media.IS_ALARM} = 0")
                        append(" AND ${MediaStore.Audio.Media.IS_NOTIFICATION} = 0")
                        append(" AND ${MediaStore.Audio.Media.IS_RINGTONE} = 0")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            append(" AND ${MediaStore.Audio.Media.IS_PODCAST} = 0")
                        }
                    }
                } else {
                    "${MediaStore.Audio.Media.IS_MUSIC} != 0"
                }
                val selectionArgs = if (filterNonMusic) {
                    arrayOf(MIN_LOCAL_MUSIC_DURATION_MS.toString())
                } else {
                    null
                }
                val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"

                runCatching {
                    context.contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        selection,
                        selectionArgs,
                        sortOrder,
                    ).also {
                        if (it == null) {
                            scanComplete = false
                            mediaStoreLegFailed = true
                        }
                    }
                        ?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                        val displayNameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                        val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                        val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                        val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                        val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                        val dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                        val dateModifiedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                        val trackCol = cursor.getColumnIndex(MediaStore.Audio.Media.TRACK)
                        val bucketNameCol = cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                        val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                        } else -1

                        // Per-track art only (local_art://<contentUri> below);
                        // never the folder-grouped albumart/<album_id> URI.
                        while (cursor.moveToNext()) {
                            val id = cursor.getLong(idCol)
                            val displayName = cursor.getString(displayNameCol).orEmpty()
                            val rawTitle = cursor.getString(titleCol)
                            val rawArtist = cursor.getString(artistCol)
                            val rawAlbum = cursor.getString(albumCol)
                            val durationMs = cursor.getLong(durationCol)
                            val dataPath = cursor.getString(dataCol)
                            val bucketName = if (bucketNameCol >= 0 && !cursor.isNull(bucketNameCol)) cursor.getString(bucketNameCol) else null
                            val relPath = if (relPathCol >= 0 && !cursor.isNull(relPathCol)) cursor.getString(relPathCol) else null
                            // DATA is null under scoped storage; derive
                            // the path from RELATIVE_PATH + display name
                            // so this row matches its SAF copy, its
                            // picked folder and any exclusion recorded
                            // against either copy.
                            val path = dataPath
                                ?: mediaStoreDerivedPath(relPath, displayName)

                            if (isUmtifyPath(path) || isUmtifyPath(relPath) || bucketName.equals("UMtify", ignoreCase = true) || bucketName.equals("BitChord", ignoreCase = true)) continue
                            if (filterNonMusic && !isEligibleLocalMusic(durationMs, displayName, path)) continue

                            val folderPath = path?.let { File(it).parent }
                                ?: relPath?.let { "/storage/emulated/0/${it.trim('/')}" }
                                ?: bucketName
                            // With scanAll OFF this query exists only for
                            // legacy plain-path custom folders.
                            val inPlainCustomFolder = plainPathFolders.any { folder ->
                                isInSelectedFolder(path, folder) ||
                                    isInSelectedFolder(folderPath, folder)
                            }
                            if (!scanAll && !inPlainCustomFolder) continue
                            if (folderPath != null) {
                                if (isFolderBlocked(folderPath, excludedFolders, removedFolders)) {
                                    continue
                                }
                                // Non-music buckets stay out of a device-wide
                                // scan; an explicitly chosen folder is kept.
                                if (!inPlainCustomFolder && isIgnoredAudioFolder(folderPath)) {
                                    continue
                                }
                            }

                            val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString()

                            // Already collected via a SAF/selected leg
                            // under a canonical identity: one song.
                            if (canonicalSongKey(contentUri) in seenCanonicalKeys) continue
                            if (path != null &&
                                canonicalSongKey(path) in seenCanonicalKeys
                            ) continue

                            val videoId = videoIdByUri[contentUri] ?: contentUri

                            val (title, artist) = resolveTitleAndArtist(rawTitle, rawArtist, path ?: displayName)
                            if (durationMs in 1 until MIN_LOCAL_MUSIC_DURATION_MS) continue
                            if (com.music.bitchord.data.model.SongContentFilter.isBlockedShortOrTeaser(title, null, durationMs)) continue
                            val albumName = rawAlbum.takeUnless { it.isNullOrBlank() || it == "<unknown>" }
                            val cachedArt = getCachedLocalArtUri(context, contentUri)
                            val artworkUrl = cachedArt ?: "local_art://$contentUri"
                            val durationText = durationMs.takeIf { it > 0 }?.let(::formatDuration)
                            val trackNumber = if (trackCol >= 0 && !cursor.isNull(trackCol)) {
                                trackNumberFromMediaStore(cursor.getInt(trackCol))
                            } else {
                                null
                            }

                            val song = Song(
                                videoId = videoId,
                                title = title,
                                artist = artist,
                                thumbnailUrl = artworkUrl,
                                durationText = durationText,
                                albumName = albumName,
                                localUri = contentUri,
                                localPath = path,
                                localDateAddedSeconds = cursor.getLong(dateAddedCol),
                                localDateModifiedSeconds = cursor.getLong(dateModifiedCol),
                                trackNumber = trackNumber,
                                folderUri = folderPath,
                            )
                            collect(song)
                        }
                    }
                }.onFailure {
                    scanComplete = false
                    mediaStoreLegFailed = true
                    Log.w(TAG, "Failed scanning device local music: ${it.message}")
                }
            }

            // Prune only snapshot exclusions a complete scan did not
            // discover at all. Discovered includes excluded songs, so
            // a live exclusion always survives its own refresh, and a
            // mid-scan toggle is never in the snapshot to be pruned.
            val currentExcluded = AppSettings.localMusicExcludedSongs.value
            if (currentExcluded.isNotEmpty() && collectedSongs.isNotEmpty()) {
                val discoveredKeys = collectedSongs
                    .flatMap { songIdentityKeys(it) }
                    .toSet()
                val retained = pruneExcludedSongs(
                    snapshotAtScanStart = excludedSongsAtScanStart,
                    currentExcludedSongs = currentExcluded,
                    discoveredSongKeys = discoveredKeys,
                    scanComplete = scanComplete,
                )
                if (retained.size != currentExcluded.size) {
                    AppSettings.setLocalMusicExcludedSongs(retained)
                }
            }

            // Rows a leg could not see are not rows that are gone:
            // without permission the MediaStore leg never ran, and a
            // SAF folder whose grant was lost scanned as zero. Merge
            // the previous dataset's rows for exactly those legs back
            // in, so publishing cannot wipe the index; the next
            // permitted/successful scan replaces them for real.
            val previousDiscovered = mergeDiscoveredSongs(
                allLocalSongsFlow.value,
                discoveredLocalSongsFlow.value,
            )
            var toPublish: List<Song> = collectedSongs
            val mediaStoreLegNeeded = scanAll || plainPathFolders.isNotEmpty()
            val partial = scanIsPartial(
                mediaStoreLegNeeded = mediaStoreLegNeeded,
                mediaStoreLegFailed = mediaStoreLegFailed,
                hasPermission = hasPerm,
                failedSafFolders = failedSafFolders.size,
                failedSelectedSongs = failedSelectedSongs,
            )
            if (mediaStoreLegNeeded && (mediaStoreLegFailed || !hasPerm)) {
                // The device-wide / plain-folder leg did not answer:
                // its previous rows are not gone, they are unseen.
                // (The old merge covered only no-permission+scanAll,
                // so a failed query — or plain folders without
                // permission — published and persisted the shrink.)
                toPublish = mergeDiscoveredSongs(toPublish, previousDiscovered)
            }
            if (failedSafFolders.isNotEmpty()) {
                val preservedSaf = previousDiscovered.filter { song ->
                    failedSafFolders.any { folder -> songInFolder(song, folder) }
                }
                toPublish = mergeDiscoveredSongs(toPublish, preservedSaf)
            }
            if (failedSelectedSongs > 0) {
                val preservedSelected = previousDiscovered.filter { song ->
                    selectedIndividualSongs.any { selected ->
                        canonicalSongKey(selected) in
                            canonicalSongKeys(songIdentityKeys(song))
                    }
                }
                toPublish = mergeDiscoveredSongs(toPublish, preservedSelected)
            }

            // One dataset: discovered (excluded included) published,
            // included derived with the freshest exclusions — a toggle
            // made mid-scan applies to this result, not the next one.
            // A partial scan publishes the merged view but does not
            // persist it as the index and does not claim the
            // fingerprint: the next refresh must retry the failed leg
            // instead of treating the shrink as settled.
            val includedSongs = publishDataset(
                context, toPublish, persistIndex = !partial,
            )
            if (!partial) {
                lastRefreshFingerprint = fingerprintAtScanStart
            }

            // Trigger background Pass 2 enrichment
            triggerEnrichmentPass(context, includedSongs)

            extraLocalMusic?.invoke(context, includedSongs) ?: includedSongs
        }
    }
}

    fun computeActiveFolders(
        context: Context,
        songs: List<Song>,
        discoveredSongs: List<Song> = discoveredLocalSongsFlow.value,
    ): List<DeviceFolder> {
        val customFolders = getCustomFolderUris()
        val scanAll = AppSettings.scanAllAudioFolders.value
        val hasPerm = hasStoragePermission(context)
        val excludedFolders = AppSettings.localMusicExcludedFolders.value
        val removedFolders = AppSettings.removedAudioFolders.value

        val candidates = mutableListOf<DeviceFolder>()

        // 1. Custom folders always list — including at an accurate zero
        // when the SAF grant was lost or the folder is empty — deduped
        // by identity, never by display name. Legacy plain paths that
        // no longer exist are phantoms and do not list.
        for (uri in customFolders) {
            if (isFolderBlocked(uri, excludedFolders, removedFolders)) continue
            if (isUmtifyPath(uri)) continue
            if (uri.startsWith("/") && !File(uri).exists()) continue
            candidates.add(
                DeviceFolder(
                    name = getFolderDisplayName(context, uri),
                    path = uri,
                    songCount = 0,
                    isCustom = true,
                ),
            )
        }

        // 2. Device folders from the discovered songs themselves —
        // only when `All audio folders` is ON. OFF lists custom
        // folders only; individually selected songs create no folder
        // rows. Discovered (not included) so an all-excluded folder
        // still lists at 0/total and can be re-included.
        if (scanAll) {
            val groupedPaths = LinkedHashMap<String, String>()
            for (song in discoveredSongs.ifEmpty { songs }) {
                val fPath = song.folderUri?.takeIf { !it.startsWith("content://") }
                    ?: song.localPath?.takeIf { it.startsWith("/") }
                        ?.let { File(it).parent }
                    ?: continue
                if (isFolderBlocked(fPath, excludedFolders, removedFolders)) continue
                if (isIgnoredAudioFolder(fPath)) continue
                groupedPaths.putIfAbsent(folderIdentityKey(fPath), fPath)
            }
            for (fPath in groupedPaths.values) {
                candidates.add(
                    DeviceFolder(
                        name = fPath.substringAfterLast('/').ifBlank { "Storage" },
                        path = fPath,
                        songCount = 0,
                        isCustom = false,
                    ),
                )
            }

            // 3. Device folders MediaStore knows about even before/without
            // a song scan (counts reconciled below).
            if (hasPerm) {
                for (df in queryDeviceAudioFolders(context)) {
                    if (isFolderBlocked(df.path, excludedFolders, removedFolders)) continue
                    if (isIgnoredAudioFolder(df.path)) continue
                    candidates.add(df)
                }
            }
        }

        val deduped = dedupeDeviceFolders(candidates)
        // Counts from the one dataset: included songs for songCount,
        // discovered songs (excluded included) for totalSongCount, so
        // an all-excluded folder reads 0/32, never a bare 0. Custom
        // folders count recursively; device folders most-specific
        // (see assignFolderSongCounts). Pre-scan (no dataset yet) a
        // device folder keeps its MediaStore count.
        val hasDataset = songs.isNotEmpty() || discoveredSongs.isNotEmpty()
        val assignedIncluded = assignFolderSongCounts(deduped, songs)
        val assignedTotal = assignFolderSongCounts(
            deduped,
            discoveredSongs.ifEmpty { songs },
        )
        val counted = deduped.map { folder ->
            val identity = folderIdentityKey(folder.path)
            val included = when {
                hasDataset -> assignedIncluded[identity] ?: 0
                folder.isCustom -> 0
                else -> folder.songCount
            }
            val total = if (hasDataset) {
                maxOf(assignedTotal[identity] ?: 0, included)
            } else {
                included
            }
            folder.copy(songCount = included, totalSongCount = total)
        }
        return counted.sortedWith(
            compareByDescending<DeviceFolder> { it.isCustom }
                .thenByDescending { maxOf(it.songCount, it.totalSongCount) }
                .thenBy { it.name.lowercase(Locale.ROOT) }
                .thenBy { folderIdentityKey(it.path) },
        )
    }

    fun updateActiveFolders(context: Context, songs: List<Song>) {
        val computed = computeActiveFolders(context, songs)
        activeAudioFoldersFlow.value = computed
        detectedAudioFolders.value = computed
    }

    fun getVisibleFolders(context: Context): List<DeviceFolder> {
        val scanAll = AppSettings.scanAllAudioFolders.value
        val active = activeAudioFoldersFlow.value
        if (active.isNotEmpty()) {
            // A stale device-wide list must not show with scanAll OFF.
            return if (scanAll) {
                active
            } else {
                dedupeDeviceFolders(active.filter { it.isCustom })
            }
        }
        val computed = computeActiveFolders(context, allLocalSongsFlow.value)
        if (computed.isNotEmpty()) {
            activeAudioFoldersFlow.value = computed
            return computed
        }
        // Device-wide discovery is a scanAll-only surface.
        return if (scanAll) queryDeviceAudioFolders(context) else emptyList()
    }

    fun queryDeviceAudioFolders(context: Context): List<DeviceFolder> {
        // Device-wide discovery belongs to `All audio folders` ON only.
        if (!AppSettings.scanAllAudioFolders.value) return emptyList()
        if (!hasStoragePermission(context)) return emptyList()
        val foldersMap = mutableMapOf<String, Int>()
        val folderPathsMap = mutableMapOf<String, String>()
        val folderNamesMap = mutableMapOf<String, String>()
        val excludedFolders = AppSettings.localMusicExcludedFolders.value
        val removedFolders = AppSettings.removedAudioFolders.value
        val filterNonMusic = AppSettings.filterNonMusicAudio.value

        val projection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.BUCKET_DISPLAY_NAME,
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            }
        }.toTypedArray()

        val selection = if (filterNonMusic) {
            buildString {
                append("${MediaStore.Audio.Media.IS_MUSIC} != 0")
                append(" AND (${MediaStore.Audio.Media.DURATION} >= ? OR ${MediaStore.Audio.Media.DURATION} <= 0 OR ${MediaStore.Audio.Media.DURATION} IS NULL)")
                append(" AND ${MediaStore.Audio.Media.IS_ALARM} = 0")
                append(" AND ${MediaStore.Audio.Media.IS_NOTIFICATION} = 0")
                append(" AND ${MediaStore.Audio.Media.IS_RINGTONE} = 0")
            }
        } else {
            "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        }
        val selectionArgs = if (filterNonMusic) arrayOf(MIN_LOCAL_MUSIC_DURATION_MS.toString()) else null

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val durCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val bucketCol = cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else -1

                while (cursor.moveToNext()) {
                    val path = if (dataCol >= 0 && !cursor.isNull(dataCol)) cursor.getString(dataCol) else null
                    val durationMs = if (durCol >= 0 && !cursor.isNull(durCol)) cursor.getLong(durCol) else 0L
                    val bucketName = if (bucketCol >= 0 && !cursor.isNull(bucketCol)) cursor.getString(bucketCol) else null
                    val relPath = if (relPathCol >= 0 && !cursor.isNull(relPathCol)) cursor.getString(relPathCol) else null

                    if (isUmtifyPath(path) || isUmtifyPath(relPath) || bucketName.equals("UMtify", ignoreCase = true) || bucketName.equals("BitChord", ignoreCase = true)) continue
                    if (durationMs in 1 until MIN_LOCAL_MUSIC_DURATION_MS) continue
                    val trackTitleFromFile = (path?.substringAfterLast('/') ?: bucketName.orEmpty()).substringBeforeLast('.')
                    if (com.music.bitchord.data.model.SongContentFilter.isBlockedShortOrTeaser(trackTitleFromFile, null, durationMs)) continue
                    if (filterNonMusic && !isEligibleLocalMusic(durationMs, path?.substringAfterLast('/') ?: bucketName.orEmpty(), path)) continue

                    val folderPath = path?.let { File(it).parent }
                        ?: relPath?.let { "/storage/emulated/0/${it.trim('/')}" }
                        ?: bucketName
                    if (folderPath.isNullOrBlank() || isIgnoredAudioFolder(folderPath)) continue
                    val displayName = bucketName
                        ?: folderPath.substringAfterLast('/').ifBlank { "Storage" }
                    if (isIgnoredAudioFolder(displayName)) continue

                    if (isFolderBlocked(folderPath, excludedFolders, removedFolders)) {
                        continue
                    }

                    // Keyed by identity: same-name folders in different
                    // places are distinct rows with distinct counts.
                    val identity = folderIdentityKey(folderPath)
                    foldersMap[identity] = (foldersMap[identity] ?: 0) + 1
                    folderPathsMap.putIfAbsent(identity, folderPath)
                    folderNamesMap.putIfAbsent(identity, displayName)
                }
            }
        }

        val result = foldersMap.map { (identity, count) ->
            val path = folderPathsMap[identity] ?: identity
            DeviceFolder(
                name = folderNamesMap[identity]
                    ?: path.substringAfterLast('/').ifBlank { "Storage" },
                path = path,
                songCount = count,
                isCustom = false,
            )
        }.sortedByDescending { it.songCount }

        if (result.isNotEmpty() && detectedAudioFolders.value.isEmpty()) {
            detectedAudioFolders.value = result
        }
        return result
    }

    suspend fun getAllDeviceAudioFolders(context: Context): List<DeviceFolder> = withContext(Dispatchers.IO) {
        val current = detectedAudioFolders.value
        val gated = if (AppSettings.scanAllAudioFolders.value) {
            current
        } else {
            current.filter { it.isCustom }
        }
        if (gated.isNotEmpty()) gated else {
            refreshLocalMusic(context)
            if (AppSettings.scanAllAudioFolders.value) {
                detectedAudioFolders.value
            } else {
                detectedAudioFolders.value.filter { it.isCustom }
            }
        }
    }

    suspend fun getAllLocalSongsRaw(context: Context): List<Song> = withContext(Dispatchers.IO) {
        val current = allLocalSongsFlow.value
        if (current.isNotEmpty()) {
            filterSongsForScanMode(
                current,
                scanAll = AppSettings.scanAllAudioFolders.value,
                customFolders = getCustomFolderUris(),
                selectedSongs = AppSettings.localMusicSelectedSongs.value,
            )
        } else {
            refreshLocalMusic(context)
        }
    }

    /** Human-readable path for the folder setting without exposing provider internals. */
    fun selectedFolderLabel(treeUri: String): String? =
        selectedFolder(treeUri)?.label ?: runCatching {
            val docId = DocumentsContract.getTreeDocumentId(Uri.parse(treeUri))
            Uri.decode(docId.substringAfterLast(':').substringAfterLast('/'))
        }.getOrNull()

    fun foldersSummaryLabel(folderUris: Set<String>, singleUri: String): String? {
        val customFolders = AppSettings.localMusicCustomFolders.value
        val all = (folderUris + singleUri + customFolders)
            .filter { it.isNotBlank() }
            .distinctBy { folderIdentityKey(it) }
        if (all.isEmpty()) return null
        if (all.size == 1) {
            val item = all.first()
            return if (item.startsWith("/")) item.substringAfterLast('/') else selectedFolderLabel(item)
        }
        return "${all.size} folders"
    }

    /**
     * Whether [path] (plain path, file/content URI) is [treeUri] or
     * inside it, on a path-segment boundary: `/Music2` is not inside
     * `/Music`, and `primary:Music2` is not inside `primary:Music`.
     * Identity canonicalization makes a SAF folder and its plain path
     * interchangeable here.
     */
    internal fun isInSelectedFolder(path: String?, treeUri: String): Boolean {
        if (treeUri.isBlank() || path.isNullOrBlank()) return false
        val folderIdentity = folderIdentityKey(treeUri)
        if (folderIdentity.isEmpty()) return false
        val candidateIdentity = folderIdentityKey(path)
        if (candidateIdentity == folderIdentity ||
            candidateIdentity.startsWith("$folderIdentity/")
        ) {
            return true
        }
        // A document URI inside the tree whose provider id does not
        // canonicalize to a storage path: compare document ids on a
        // segment boundary.
        if (path.startsWith("content://") && treeUri.startsWith("content://")) {
            val treeId = runCatching {
                DocumentsContract.getTreeDocumentId(Uri.parse(treeUri))
            }.getOrNull()?.lowercase(Locale.ROOT)
            val docId = runCatching {
                DocumentsContract.getDocumentId(Uri.parse(path))
            }.getOrNull()?.lowercase(Locale.ROOT)
            if (treeId != null && docId != null &&
                (docId == treeId || docId.startsWith("$treeId/"))
            ) {
                return true
            }
        }
        return false
    }

    fun isInSelectedFolders(path: String?, folderUris: Set<String>, singleUri: String): Boolean {
        val all = (folderUris + singleUri + getCustomFolderUris())
            .filter { it.isNotBlank() }
            .distinctBy { folderIdentityKey(it) }
        if (all.isEmpty()) {
            // Nothing chosen: only a device-wide scan includes the path.
            return AppSettings.scanAllAudioFolders.value
        }
        if (path.isNullOrBlank()) return false
        return all.any { uriOrPath -> isInSelectedFolder(path, uriOrPath) }
    }



    private data class SelectedFolder(val absolutePath: String, val label: String)

    private fun selectedFolder(treeUri: String): SelectedFolder? = runCatching {
        val documentId = DocumentsContract.getTreeDocumentId(Uri.parse(treeUri))
        if (documentId.startsWith("raw:")) {
            val path = documentId.removePrefix("raw:").normalizedPath()
            return@runCatching SelectedFolder(path, path.substringAfterLast('/'))
        }
        val volume = documentId.substringBefore(':')
        val relative = documentId.substringAfter(':', "").trim('/')
        val volumeRoot = if (volume.equals("primary", ignoreCase = true)) {
            "/storage/emulated/0"
        } else {
            "/storage/$volume"
        }
        SelectedFolder(
            absolutePath = listOf(volumeRoot, relative).filter { it.isNotBlank() }.joinToString("/").normalizedPath(),
            label = relative.ifBlank { volume },
        )
    }.getOrNull()

    private fun String.normalizedPath(): String =
        replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)

    /**
     * MediaStore's `IS_MUSIC` flag is advisory and often includes notification
     * sounds, voice notes and recorder output. Keep this second gate independent
     * of scanner metadata so the same bad rows stay out across Android vendors.
     */
    internal fun isEligibleLocalMusic(durationMs: Long, displayName: String, path: String?): Boolean {
        if (isUmtifyPath(path) || displayName.equals("UMtify", ignoreCase = true) || displayName.equals("BitChord", ignoreCase = true)) return false
        if (durationMs in 1 until MIN_LOCAL_MUSIC_DURATION_MS) return false
        val nameForFilter = path?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }
            ?: displayName.substringBeforeLast('.')
        if (com.music.bitchord.data.model.SongContentFilter.isBlockedShortOrTeaser(nameForFilter, null, durationMs)) return false

        val fileName = path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: displayName
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension !in localMusicExtensions) return false

        val normalizedPath = path
            ?.replace('\\', '/')
            ?.lowercase(Locale.ROOT)
            ?: return true
        return nonMusicPathSegments.none(normalizedPath::contains)
    }

    private fun String.removeAudioExtension(): String {
        val extension = substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (extension in localMusicExtensions || extension == "wav") {
            substringBeforeLast('.').ifBlank { this }
        } else {
            this
        }
    }

    private fun isAudioFileName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT) in localMusicExtensions

    /** `m:ss` / `h:mm:ss` back to milliseconds; null when unparseable. */
    internal fun durationTextMillis(durationText: String?): Long? {
        val parts = durationText?.trim()?.split(':') ?: return null
        if (parts.size !in 2..3) return null
        val values = parts.map { it.toLongOrNull() ?: return null }
        val seconds = if (values.size == 2) {
            values[0] * 60 + values[1]
        } else {
            values[0] * 3600 + values[1] * 60 + values[2]
        }
        return seconds * 1000
    }

    /**
     * MediaStore packs the disc into the same int (`disc * 1000 + track`), so
     * 1003 is disc 1 track 3 rather than track 1003. Unpacks it; null when the
     * scanner wrote nothing usable.
     */
    internal fun trackNumberFromMediaStore(raw: Int?): Int? {
        if (raw == null || raw <= 0) return null
        val track = if (raw >= 1000) raw % 1000 else raw
        return track.takeIf { it in 1..999 }
    }

    /**
     * `CD_TRACK_NUMBER` arrives as `"3"` or `"3/12"`. Takes the head; null when
     * it isn't a number.
     */
    internal fun trackNumberFromTag(raw: String?): Int? {
        val head = raw?.substringBefore('/')?.trim() ?: return null
        return head.toIntOrNull()?.takeIf { it in 1..999 }
    }

    private fun formatDuration(ms: Long): String {
        val totalSecs = ms / 1000
        val minutes = totalSecs / 60
        val secs = totalSecs % 60
        return String.format(Locale.ROOT, "%d:%02d", minutes, secs)
    }
}
