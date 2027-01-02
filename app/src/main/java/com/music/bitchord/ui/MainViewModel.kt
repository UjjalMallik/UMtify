package com.music.bitchord.ui

import kotlinx.coroutines.Deferred
import com.music.bitchord.data.sources.builtin.InternetArchiveProvider
import com.music.bitchord.data.sources.builtin.JamendoProvider
import com.music.bitchord.data.sources.builtin.SoundCloudProvider
import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.music.bitchord.R
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.auth.SignedIn
import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.YouTubeProfile
import com.music.bitchord.auth.profileId
import com.music.bitchord.auth.sessionId
import com.music.bitchord.auth.adjacentProfile
import com.music.bitchord.data.HomeCache
import com.music.bitchord.data.LibraryCache
import com.music.bitchord.data.ExploreCategoryFilter
import com.music.bitchord.data.LanguageTrackFilter
import com.music.bitchord.data.LocalGroup
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.SearchAuthModeTracker
import com.music.bitchord.data.SearchAuthPolicy
import com.music.bitchord.data.SearchRetryBudget
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.SPOTIFY_MISSING_PREFIX
import com.music.bitchord.data.model.SPOTIFY_PENDING_PREFIX
import com.music.bitchord.data.spotify.SPOTIFY_PAGE_PREFIX
import com.music.bitchord.data.spotify.SpotifyImporter
import com.music.bitchord.data.spotify.SpotifyLibrary
import com.music.bitchord.data.spotify.SpotifyTrack
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.innertube.PlaybackTracker
import com.music.bitchord.playback.smart.RecommendationEngine
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.auth.CapturedSession
import com.music.bitchord.auth.WebSessionMode
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.model.AccountChannel
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.withoutRepeatsOf
import com.music.bitchord.data.model.isGeneratedHomeShelf
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.LibraryState
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.MoodGenre
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.PodcastContentFilter
import com.music.bitchord.data.model.OfflineSearchGroup
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongContentFilter
import com.music.bitchord.data.model.SongMenu
import com.music.bitchord.data.model.SubscriptionState
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.settings.SearchHistory
import com.music.bitchord.download.Downloads
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.music.bitchord.data.sources.AddonSource
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.BoundedContextRequests
import com.music.bitchord.playback.contextEntryKey
import com.music.bitchord.playback.StreamChoice
import com.music.bitchord.ui.screens.CACHE_FOLDER_BROWSE_ID
import com.music.bitchord.data.LocalGroups
import com.music.bitchord.data.OFFLINE_STAR_BROWSE_ID
import com.music.bitchord.data.OfflineStarLogic
import com.music.bitchord.data.OfflineStarStore
import com.music.bitchord.data.matchesSearch
import com.music.bitchord.data.stats.debouncedTasteActions
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What the Search tab searches: YouTube Music, or the Local Music folder on this device. */
enum class SearchSource { YOUTUBE, LIBRARY, ADDONS }

/**
 * Everything Home can show when there is nothing to stream: the three folders
 * on this device, the releases their files group into, and the song cache in
 * the order it was last heard.
 *
 * A snapshot rather than three flows, because the offline page reads them all
 * at once and a half-loaded one would draw a shelf that is about to move.
 */
// All-val snapshot; lists are built fresh in readOfflineHome and replaced
// whole, never mutated after publishing.
@androidx.compose.runtime.Immutable
data class OfflineHome(
    val downloads: List<Song>,
    /** Playlists and albums downloaded whole, merged with what the files' own tags say. */
    val downloadedAlbums: List<LocalGroup>,
    /** Most recently played first — the cache's own running order. */
    val cached: List<Song>,
    val local: List<Song>,
    val localAlbums: List<LocalGroup>,
    /** Every offline song once, keyed by file identity — see [OfflineHomeDerivation]. */
    val allSongs: List<Song> = emptyList(),
    /** Downloaded + local releases merged, each once. */
    val albums: List<LocalGroup> = emptyList(),
    /** Local folders derived from the local songs' own locations. */
    val folders: List<OfflineFolder> = emptyList(),
    /** Starred Downloads/Local Music files, as their current on-device copies. */
    val starred: List<Song> = emptyList(),
    /** No Music and audio permission, and it is hiding downloads/local. */
    val needsAudioPermission: Boolean = false,
    /** Downloads adopted into an empty registry (flavor switch/reinstall). */
    val recoveredDownloads: Int = 0,
    /** Local empty because no folder was ever chosen (scan-all off). */
    val needsLocalSetup: Boolean = false,
    /** A picked SAF folder lost its grant and needs re-picking. */
    val needsSafRepick: Boolean = false,
)

/** Normalized shelf-title identity: one form everywhere (trim + lowercase). */
internal fun homeTitleKey(title: String): String = title.trim().lowercase(Locale.ROOT)

/**
 * Search-cache identity and freshness. The key carries locale, auth mode
 * and a normalized query, and entries expire: before this, one partial
 * page (LTE flap, duration-filtered) was served for that query for the
 * whole process lifetime on every anonymous path, a language switch kept
 * serving the old language's rows, and an anonymous page could answer an
 * authenticated search (or the reverse) as if the modes were one.
 */
internal object SearchCachePolicy {
    const val TTL_MS = 10 * 60_000L

    fun normalize(query: String): String =
        query.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    fun key(
        query: String,
        filter: SearchFilter,
        localeTag: String,
        anonymous: Boolean = true,
    ): String =
        "$localeTag:${if (anonymous) "anon" else "auth"}:${filter.name}:${normalize(query)}"

    fun isFresh(storedAtMs: Long, nowMs: Long): Boolean =
        nowMs - storedAtMs in 0 until TTL_MS
}

/**
 * Which shelves survive the stale prune after a completed Home
 * generation. Generated/smart shelves are exempt by title: they arrive
 * from smart generation, which settles after the feed legs, so at
 * prune time their absence from the generation proves nothing — that
 * exemption missing is what deleted "Your favorite artists" on first
 * open and persisted the deletion in the snapshot.
 */
internal object HomeShelfPrunePolicy {
    fun keep(
        shelf: HomeShelf,
        generationTitles: Set<String>,
        smartTitles: Set<String>,
        recentsKey: String,
        listenAgainKey: String,
        isTimeOfDay: Boolean,
        isPopulation: Boolean,
    ): Boolean {
        if (shelf.isGeneratedHomeShelf) return true
        val key = homeTitleKey(shelf.title)
        return key in generationTitles || key in smartTitles ||
            key == recentsKey || key == listenAgainKey ||
            isTimeOfDay || isPopulation
    }
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    /**
     * viewModelScope with containment: an uncaught throw in any of the
     * ~78 launch sites (search, lyrics, play resolution) used to kill
     * the process — tap, hang, kicked out. Contained failures are
     * recorded to crash diagnostics instead; cancellation still
     * propagates normally.
     */
    private val guardedScope: kotlinx.coroutines.CoroutineScope
        get() = kotlinx.coroutines.CoroutineScope(
            viewModelScope.coroutineContext +
                com.music.bitchord.CrashDiagnostics.handler("MainViewModel"),
        )

    private val authStore = AuthStore(app)

    /**
     * Bumped by every identity change and every candidate validation.
     * A validation that finishes after a newer sign-in/switch/remove
     * must not persist its candidate over the newer identity, and a
     * cancelled validation must restore the previous session instead
     * of leaving the unvalidated candidate installed in Innertube.
     */
    private val authValidationGeneration =
        java.util.concurrent.atomic.AtomicLong(0L)

    // Process-wide, so the playback service offers Like on the same tracks.
    private val _signedIn = SignedIn.state(app)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    /**
     * The local Recents shelf, written whenever a track has actually played.
     * It outranks YouTube's account history (which a guest does not have and a
     * signed-in listener can see lag behind) and is rebuilt into every home
     * emission so a play is reflected without a refresh.
     */
    @Volatile
    private var localRecentsShelf: HomeShelf? = null

    /** Device music shown only when neither local nor remote history exists. */
    @Volatile
    private var mediaStoreRecentsShelf: HomeShelf? = null

    // Loading until the cached snapshot lands: the JSON decode runs on IO
    // (Phase 5) instead of synchronously in this constructor on the main
    // thread. MainActivity holds the splash on HomeCache.snapshotReady
    // (within its cap), so first visible frame still carries the snapshot
    // rather than a skeleton it then replaces.
    private val _home = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val home: StateFlow<UiState<List<HomeShelf>>> = _home.asStateFlow()

    private val _offlineHome = MutableStateFlow<OfflineHome?>(null)
    val offlineHome: StateFlow<OfflineHome?> = _offlineHome.asStateFlow()

    /** The in-flight [loadOfflineHome] read, so a newer one supersedes it. */
    private var offlineHomeJob: Job? = null

    /**
     * Which offline-hub segment (All Songs / Albums / Downloads / Local
     * Folders) is selected. Lives here, not in the screen: the hub is
     * disposed whenever a detail page, tab, or Settings replaces it, and a
     * screen-local segment reset to All Songs on return — after playing or
     * deleting from another segment included. See [OfflineSegmentState].
     */
    private val offlineSegmentState = OfflineSegmentState()
    val offlineSegment: StateFlow<OfflineSegment> = offlineSegmentState.segment

    fun selectOfflineSegment(segment: OfflineSegment) = offlineSegmentState.select(segment)
    val isOfflineMode: StateFlow<Boolean> get() = AppSettings.offlineModeEnabled

    /**
     * Offline Mode's answer to a search: the device's own tracks, in the three
     * homes they come from. Null whenever the app is not in Offline Mode — that
     * null is what the Search page reads as "show the online feed", and the
     * pipelines below read [AppSettings.isOffline] as "do not open a socket".
     */
    private val _offlineSearch = MutableStateFlow<UiState<List<OfflineSearchGroup>>?>(null)
    val offlineSearch: StateFlow<UiState<List<OfflineSearchGroup>>?> = _offlineSearch.asStateFlow()

    /** Every track this device can play without a network, read straight off disk. */
    private suspend fun readOfflineHome(): OfflineHome = withContext(Dispatchers.IO) {
        val context = getApplication<Application>()
        // Reconcile on Offline entry too (throttled inside): adoption
        // of Music/UMtify files used to run only at startup and on
        // Library/Downloads loads, so a user who went straight to
        // Offline Mode after switching builds saw zero forever.
        val rawDownloads = runCatching { Downloads.reconcileIfStale(context) }
            .getOrDefault(emptyList())
            .filter { it.videoId.isNotBlank() && SongContentFilter.isAllowed(it) }
        val downloads = rawDownloads.distinctBy { song ->
            val tKey = (song.title.orEmpty().trim().lowercase() + "|" + song.artist.orEmpty().trim().lowercase()).takeIf { it != "|" }
            val fName = song.localUri?.substringAfterLast('/')?.substringAfterLast('%')?.lowercase()
            val realId = song.videoId.takeUnless { it.startsWith("content://") || it.startsWith("file://") }
            realId ?: (tKey ?: (fName ?: song.videoId))
        }
        val cached = runCatching { AudioCache.cachedSongs().map { it.song } }.getOrDefault(emptyList())
            .filter { it.videoId.isNotBlank() && SongContentFilter.isAllowed(it) }
        // Unpermitted is not the same as empty: the snapshot says so
        // (needsAudioPermission) and the page offers the request
        // instead of a bare zero.
        val hasPermission = LocalMediaRepository.hasStoragePermission(context)
        val local = if (hasPermission || LocalMediaRepository.hasCustomFolders()) {
            runCatching { LocalMediaRepository.getLocalMusic(context) }.getOrDefault(emptyList())
                .filter { it.videoId.isNotBlank() && SongContentFilter.isAllowed(it) }
        } else {
            emptyList()
        }
        val downloadedAlbums = LocalGroups.albumsOf(
            "local:downloads",
            downloads,
            Downloads.collectionsAmong(downloads),
        )
        val localAlbums = LocalGroups.albumsOf("local:all", local, emptyList())
        val allSongs = OfflineHomeDerivation.allSongs(downloads, cached, local)
        OfflineHome(
            downloads = downloads,
            downloadedAlbums = downloadedAlbums,
            cached = cached,
            local = local,
            localAlbums = localAlbums,
            allSongs = allSongs,
            albums = OfflineHomeDerivation.albums(downloadedAlbums, localAlbums),
            folders = OfflineHomeDerivation.folders(local),
            // Downloads + Local only, never the cache: a star names a
            // permanent file, and a cached copy must not resurrect it.
            starred = OfflineStarLogic.resolve(OfflineStarStore.records.value, downloads, local),
            needsAudioPermission = OfflineRecoveryPolicy.needsAudioPermission(
                hasPermission = hasPermission,
                downloadsCount = downloads.size,
                localCount = local.size,
            ),
            recoveredDownloads = Downloads.recoveryAdoptedCount,
            needsLocalSetup = OfflineRecoveryPolicy.needsLocalSetup(
                hasPermission = hasPermission,
                scanAll = AppSettings.scanAllAudioFolders.value,
                hasCustomOrSelected = LocalMediaRepository.hasCustomFolders(),
                localCount = local.size,
            ),
            needsSafRepick = OfflineRecoveryPolicy.needsSafRepick(
                runCatching {
                    LocalMediaRepository.safFoldersMissingGrant(context).size
                }.getOrDefault(0),
            ),
        )
    }

    /**
     * When the current offline snapshot was read, and the cheap fingerprint
     * of everything it was read from. Entry points ask for a reload on
     * every tab return and mode flip; the snapshot already on screen is
     * the answer until an input actually changed or it ages out, so the
     * disk scan (downloads, cache, MediaStore, album/folder derivation)
     * only runs then. A file added outside the app is caught by the age
     * limit; downloads, deletions, cache writes, stars and local-music
     * settings move the fingerprint at once.
     */
    private var offlineHomeReadAtMs = 0L
    private var offlineHomeFingerprint: List<Any?>? = null

    private fun offlineInputsFingerprint(): List<Any?> = listOf(
        Downloads.saved.value,
        Downloads.collections.value,
        AudioCache.contentsChanged.value,
        OfflineStarStore.records.value,
        System.identityHashCode(LocalMediaRepository.allLocalSongsFlow.value),
        LocalMediaRepository.allLocalSongsFlow.value.size,
        AppSettings.localMusicFolders.value,
        AppSettings.localMusicFolderUri.value,
        AppSettings.localMusicCustomFolders.value,
        AppSettings.localMusicExcludedSongs.value,
        AppSettings.localMusicSelectedSongs.value,
        AppSettings.scanAllAudioFolders.value,
        AppSettings.localMusicExcludedFolders.value,
        AppSettings.removedAudioFolders.value,
        AppSettings.filterNonMusicAudio.value,
    )

    private fun offlineHomeIsFresh(): Boolean =
        _offlineHome.value != null &&
            System.currentTimeMillis() - offlineHomeReadAtMs < OFFLINE_HOME_FRESH_MS &&
            offlineHomeFingerprint == offlineInputsFingerprint()

    /** The snapshot if it is still true, else a fresh read that becomes it. */
    private suspend fun readOfflineHomeCached(force: Boolean = false): OfflineHome {
        if (!force && offlineHomeIsFresh()) return _offlineHome.value!!
        val snapshot = readOfflineHome()
        _offlineHome.value = snapshot
        // Fingerprinted after the read: the read itself publishes the
        // local dataset it scanned, and a before-read fingerprint would
        // differ from that on every entry and rescan forever.
        offlineHomeFingerprint = offlineInputsFingerprint()
        offlineHomeReadAtMs = System.currentTimeMillis()
        return snapshot
    }

    /**
     * The offline page's permission banner was granted: reconcile
     * (adopt Music/UMtify), rescan local, and republish — counts
     * return in place, no restart or cache clear.
     */
    fun onOfflineAudioPermissionGranted() {
        offlineHomeJob?.cancel()
        offlineHomeJob = guardedScope.launch {
            val context = getApplication<Application>()
            withContext(Dispatchers.IO) {
                runCatching { Downloads.reconcileIfStale(context, force = true) }
                runCatching { LocalMediaRepository.refreshLocalMusic(context) }
            }
            readOfflineHomeCached(force = true)
        }
    }

    fun dismissOfflineRecoveryNotice() {
        Downloads.dismissRecoveryNotice()
        loadOfflineHome(force = true)
    }

    /**
     * Reads this device for the offline Home. Null until the first read lands,
     * and the previous snapshot stays on screen while a later one is taken —
     * the page is drawn from files, so a refresh must never blank it.
     * Unforced calls (tab returns, mode flips) keep a fresh snapshot
     * instead of rescanning; [force] is for the mutations and explicit
     * refreshes that know the device changed under it.
     */
    fun loadOfflineHome(force: Boolean = false) {
        if (!force) {
            if (offlineHomeJob?.isActive == true) return
            if (offlineHomeIsFresh()) return
        }
        // Cancel the previous read: two overlapping disk scans race, and
        // the slower (older) one landing last would overwrite the newer
        // snapshot with stale contents. Cancellation also stops the
        // superseded scan's result from being published at all.
        offlineHomeJob?.cancel()
        offlineHomeJob = guardedScope.launch { readOfflineHomeCached(force) }
    }

    /**
     * The player's star: flip [song] in Offline Star, persist it at once,
     * and refresh every surface that lists it — the offline hub's card and,
     * when it is open, the Offline Star playlist page itself.
     */
    fun toggleOfflineStar(song: Song) {
        OfflineStarStore.toggle(song)
        loadOfflineHome(force = true)
        if (_detailStack.value.any { it.browseId == OFFLINE_STAR_BROWSE_ID }) {
            reloadLocalDetail(OFFLINE_STAR_BROWSE_ID)
        }
    }

    /** Open the Offline Star playlist, empty state and all. */
    fun openOfflineStar() {
        openDetail(
            OFFLINE_STAR_BROWSE_ID,
            text(R.string.offline_star),
            "",
            _offlineHome.value?.starred?.firstOrNull()?.thumbnailUrl,
            BrowseType.PLAYLIST,
        )
    }

    /**
     * The offline groups for [term], each narrowed by the same match a folder's
     * own filter box uses. A file is often in more than one home — downloaded
     * and cached and scanned by MediaStore — so a track is kept only in the
     * first of them, which is what makes three groups readable as three
     * different facts rather than one list said thrice.
     *
     * The match runs off the main thread: the readers below already do, but they
     * hand back to the caller's dispatcher when they return, and filtering every
     * file on the device is exactly the work that must not land on a keystroke.
     */
    private suspend fun offlineGroups(term: String): List<OfflineSearchGroup> {
        // Read the labels before leaving the caller's thread — that is a
        // resource lookup and the work below is not.
        val labels = listOf(
            text(R.string.downloads),
            text(R.string.local_music),
            text(R.string.cached_songs),
        )
        return withContext(Dispatchers.IO) {
            val snapshot = readOfflineHomeCached()
            val seen = mutableSetOf<String>()
            fun matched(songs: List<Song>): List<Song> = songs
                .filter { it.matchesSearch(term) }
                .filter { seen.add(it.videoId) }
            labels.zip(
                listOf(matched(snapshot.downloads), matched(snapshot.local), matched(snapshot.cached)),
            ) { label, songs -> OfflineSearchGroup(label, songs) }
                .filter { it.songs.isNotEmpty() }
        }
    }

    /**
     * Answers [query] from the device alone. There is nothing to wait for
     * beyond the disk, so the request is never put on a server's hands: no
     * continuation, no page, no source fan-out, and no entry in the online
     * result cache that a later search could mistake for a network answer.
     */
    private fun publishOfflineSearch(query: String, requestId: Long) {
        guardedScope.launch {
            val groups = runCatching { offlineGroups(query) }.getOrDefault(emptyList())
            // Superseded by a keystroke or by going back online — either way the
            // online pipeline owns the screen now and this must not land on it.
            if (requestId != newestRequestId.get() || !AppSettings.isOffline) return@launch
            searchSession = null
            _searchLoadingMore.value = false
            _results.value = null
            _offlineSearch.value = if (groups.isEmpty()) {
                UiState.Error(text(R.string.search_offline_no_results, query))
            } else {
                UiState.Success(groups)
            }
        }
    }

    /**
     * Completions made of what is on this device: titles and artists already
     * downloaded, cached or scanned, which is all Offline Mode can honestly
     * suggest. The typed text still leads, exactly as the online pipeline puts
     * it first.
     */
    private suspend fun localSuggestions(input: String, limit: Int = 8): List<String> {
        val term = input.trim()
        // Asked before the device is read, not after: an emptied field is the
        // common case and the scan is the expensive one.
        if (term.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            val snapshot = runCatching { readOfflineHomeCached() }.getOrNull()
                ?: return@withContext emptyList()
            val seen = mutableSetOf<String>()
            val words = mutableListOf<String>()
            fun offer(value: String?) {
                val word = value?.trim().orEmpty()
                if (word.isNotEmpty() &&
                    word.contains(term, ignoreCase = true) &&
                    seen.add(word.lowercase(Locale.ROOT))
                ) {
                    words += word
                }
            }
            // Three walks rather than one list built out of the three homes:
            // this answers every keystroke, and concatenating every file on the
            // device to find eight words is the whole cost of doing it naively.
            fun offerFrom(songs: List<Song>) {
                for (song in songs) {
                    offer(song.title)
                    offer(song.artist)
                    if (words.size >= limit) return
                }
            }
            offerFrom(snapshot.downloads)
            offerFrom(snapshot.local)
            offerFrom(snapshot.cached)
            words
        }
    }

    /**
     * Token for the next page of Home shelves; null once there's nothing
     * more. Declared here rather than by [loadMoreHome] because [init] calls
     * [loadHome] synchronously up to its first suspension point — a property
     * declared after [init] would still be null when that runs.
     */
    private var homeContinuation: String? = null

    /** Titles already on screen, so a later page can't repeat a shelf. */
    // Mutated from parallel IO legs; synchronized so concurrent
    // publishes cannot corrupt or double-admit a shelf title.
    private val homeSeenTitles: MutableSet<String> =
        java.util.Collections.synchronizedSet(HashSet<String>())

    private fun titleKey(title: String): String = homeTitleKey(title)

    private var homeLoadJob: Job? = null
    private var reconnectJob: Job? = null

    /** Debounced Home snapshot save, rescheduled on every publish. */
    private var homeSnapshotSaveJob: kotlinx.coroutines.Job? = null
    private var homeSnapshotSaveKey: Pair<String, Long>? = null

    /**
     * First-frame gate: feed legs must not publish a Home page before
     * the snapshot decode + local favorite-artists seed settle, or the
     * first page lacks the artists shelf and a later publish inserts
     * it, pushing everything down ("first one page, then it changes").
     * Early leg results buffer here and flush as one publish; the seed
     * is bounded, so this never holds Home hostage.
     */
    @Volatile
    private var homeInitialSeedDone = false
    private val homeInitialSeedBuffer = mutableListOf<HomeShelf>()

    /** Completed when snapshot decode+seed settle; smart gate waits on it. */
    private val homeInitialSeedSettled = kotlinx.coroutines.CompletableDeferred<Unit>()

    private fun smartShelvesFreshEnough(): Boolean =
        HomeCache.isSnapshotFresh(HOME_FRESH_SNAPSHOT_MS) &&
            RecommendationEngine.getSmartShelves().isNotEmpty() &&
            RecommendationEngine.hasResolvedFavoriteArtists()
    private var homeSmartRetryJob: kotlinx.coroutines.Job? = null

    private fun finishHomeInitialSeed() {
        val buffered: List<HomeShelf>
        synchronized(homeInitialSeedBuffer) {
            if (homeInitialSeedDone) return
            homeInitialSeedDone = true
            buffered = homeInitialSeedBuffer.toList()
            homeInitialSeedBuffer.clear()
        }
        if (buffered.isNotEmpty()) publishMergedHomeShelves(buffered)
        if (!homeInitialSeedSettled.isCompleted) homeInitialSeedSettled.complete(Unit)
    }

    /**
     * Auto-refresh safety net: if smart generation settles without a
     * resolved favorite-artists shelf (LTE timeouts), retry in the
     * background with backoff instead of staying incomplete until a
     * manual pull-refresh. Updates land in place via re-injection.
     */
    private fun scheduleSmartAutoRetry(identity: String?) {
        if (RecommendationEngine.hasResolvedFavoriteArtists()) return
        if (homeSmartRetryJob?.isActive == true) return
        homeSmartRetryJob = guardedScope.launch(Dispatchers.IO) {
            for (backoffMs in listOf(6_000L, 18_000L, 45_000L)) {
                kotlinx.coroutines.delay(backoffMs)
                if (AppSettings.isOffline) return@launch
                if (identity != listenerKey()) return@launch
                if (RecommendationEngine.hasResolvedFavoriteArtists()) return@launch
                smartShelvesRefreshStarted()
                try {
                    HomeRefreshPolicy.timed(HomeRefreshPolicy.SMART_SHELF_TIMEOUT_MS) {
                        RecommendationEngine.refreshSmartShelves(getApplication())
                    }
                } finally {
                    smartShelvesRefreshFinished()
                }
                refreshHomeWithRecents()
                scheduleHomeSnapshotSave()
                if (RecommendationEngine.hasResolvedFavoriteArtists()) return@launch
            }
        }
    }

    /**
     * Identity snapshots are keyed by: account:profile when known,
     * the account alone before a profile resolves, else signed-out.
     * A snapshot from another listener never renders.
     */
    private fun snapshotIdentity(): String =
        listenerKey() ?: _activeAccountId.value ?: "signed-out"

    /**
     * Persists the current Home shelves shortly after each publish,
     * so supplements/smart shelves that land after the base feed are
     * in the snapshot too — previously the save waited for smart
     * generation (up to 20s) and killing the app before it left a
     * stale or absent snapshot for the next launch.
     */
    private fun scheduleHomeSnapshotSave() {
        // Capture identity + generation now: saving whatever _home holds
        // 800ms later under whatever identity then returns wrote the old
        // listener's shelves under the new identity after an account
        // switch inside the window.
        val identity = snapshotIdentity()
        val generation = homeLoadGeneration.get()
        // Dedupe: an active save for same identity+generation reads _home
        // at fire time, so restarting only starves the debounce.
        if (homeSnapshotSaveJob?.isActive == true &&
            homeSnapshotSaveKey == identity to generation
        ) {
            return
        }
        homeSnapshotSaveKey = identity to generation
        homeSnapshotSaveJob?.cancel()
        homeSnapshotSaveJob = guardedScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(800L)
            // Never persist a smart-pending state: that is how a pruned
            // artist shelf became the next cold start's snapshot. Wait
            // (bounded) for generation to land, then save the full set.
            var waitedMs = 0L
            while (homeSmartShelvesInFlight.get() > 0 && waitedMs < 25_000L) {
                kotlinx.coroutines.delay(500L)
                waitedMs += 500L
            }
            if (identity != snapshotIdentity()) return@launch
            if (generation != homeLoadGeneration.get()) return@launch
            val current = (_home.value as? UiState.Success)?.data
                ?.takeIf { it.isNotEmpty() } ?: return@launch
            // Re-inject at save time: a publish that raced ahead of
            // smart generation must not persist a snapshot without the
            // favorite-artists shelf the engine already holds.
            val shelves = injectSmartShelves(current)
            HomeCache.save(getApplication(), shelves, identity)
        }
    }

    private val _homeLoadingMore = MutableStateFlow(false)

    /**
     * Requests still filling out the first Play page. The core feed and each
     * supplement browse run in parallel and publish as they land, so the list
     * goes Success while several shelves are still on the wire — counted here
     * so the feed can say more is coming instead of just ending mid-load.
     */
    private val _homePendingShelves = MutableStateFlow(0)

    /** True whenever shelves are still due at the end of the feed, from either source. */
    val homeLoadingMore: StateFlow<Boolean> =
        combine(_homeLoadingMore, _homePendingShelves) { paging, pending -> paging || pending > 0 }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _homeRecentlyPlayedLoading = MutableStateFlow(false)

    /**
     * Generated/smart shelves are still loading. Home holds their slot with
     * per-shelf skeletons while none is on screen yet, instead of blocking
     * the feed or letting them pop in. Counted, because load, refresh and
     * the library collector can all have a smart refresh in flight at once
     * and the first to finish must not clear the flag for the rest.
     */
    private val _homeSmartShelvesLoading = MutableStateFlow(false)
    val homeSmartShelvesLoading: StateFlow<Boolean> = _homeSmartShelvesLoading.asStateFlow()
    private val homeSmartShelvesInFlight = java.util.concurrent.atomic.AtomicInteger(0)

    private fun smartShelvesRefreshStarted() {
        _homeSmartShelvesLoading.value = homeSmartShelvesInFlight.incrementAndGet() > 0
    }

    private fun smartShelvesRefreshFinished() {
        _homeSmartShelvesLoading.value =
            homeSmartShelvesInFlight.updateAndGet { (it - 1).coerceAtLeast(0) } > 0
    }

    private val _selectedHomeCategory = MutableStateFlow(com.music.bitchord.ui.screens.HomeMusicCategory.ALL)
    val selectedHomeCategory: StateFlow<com.music.bitchord.ui.screens.HomeMusicCategory> = _selectedHomeCategory.asStateFlow()

    private val _homeCategorySongs = MutableStateFlow<List<Song>>(emptyList())
    val homeCategorySongs: StateFlow<List<Song>> = _homeCategorySongs.asStateFlow()

    private val _homeCategoryLoading = MutableStateFlow(false)
    val homeCategoryLoading: StateFlow<Boolean> = _homeCategoryLoading.asStateFlow()

    private var categoryJob: Job? = null
    private val moodCategoryCache = ConcurrentHashMap<String, Pair<List<Song>, Long>>()
    @Volatile
    private var podcastCategoryCache: List<Song>? = null

    fun selectHomeCategory(category: com.music.bitchord.ui.screens.HomeMusicCategory) {
        _selectedHomeCategory.value = category
        categoryJob?.cancel()
        if (category == com.music.bitchord.ui.screens.HomeMusicCategory.ALL) {
            _homeCategorySongs.value = emptyList()
            _homeCategoryLoading.value = false
            return
        }
        AppSettings.recordHomeCategoryInteraction(category.id, weight = 2)
        if (category == com.music.bitchord.ui.screens.HomeMusicCategory.PODCASTS) {
            val cachedPodcasts = podcastCategoryCache
            _homeCategorySongs.value = cachedPodcasts.orEmpty()
            _homeCategoryLoading.value = cachedPodcasts == null
            if (cachedPodcasts != null) return

            categoryJob = guardedScope.launch(Dispatchers.IO) {
                val result = YtMusicRepository.podcasts()
                currentCoroutineContext().ensureActive()
                val podcasts = result.getOrNull()
                    ?.filter { PodcastContentFilter.isPodcastSong(it) }
                    ?.distinctBy { it.videoId }
                if (podcasts != null) podcastCategoryCache = podcasts
                if (_selectedHomeCategory.value == category) {
                    _homeCategorySongs.value = podcasts.orEmpty()
                    _homeCategoryLoading.value = false
                }
            }
            return
        }
        val liked = (_library.value as? UiState.Success)?.data?.likedSongs.orEmpty()
        val recentHistory = (_history.value as? UiState.Success)?.data.orEmpty()
        val cachedMood = moodCategoryCache[category.id]
            ?.takeIf { System.currentTimeMillis() - it.second < 15 * 60 * 1000L }
            ?.first
            ?.takeIf {
                com.music.bitchord.ui.screens.MoodFilterRules
                    .isCacheableCategoryResult(it.size)
            }
        _homeCategorySongs.value = cachedMood.orEmpty()
        _homeCategoryLoading.value = cachedMood == null
        if (cachedMood != null) return
        categoryJob = guardedScope.launch(Dispatchers.Default) {
            val localPool = (liked + recentHistory +
                com.music.bitchord.data.stats.UserTasteEngine.recommendationHistorySongs(40))
                .distinctBy { it.videoId }
            val localMatches = localPool.filter { song ->
                com.music.bitchord.ui.screens.MoodFilterRules.matches(
                    category = category, title = song.title, artist = song.artist,
                )
            }
            currentCoroutineContext().ensureActive()
            if (_selectedHomeCategory.value == category && localMatches.isNotEmpty()) {
                _homeCategorySongs.value = localMatches
            }
            val topArtists = com.music.bitchord.data.stats.UserTasteEngine.topArtistNames(2)
            val languageLabel = com.music.bitchord.data.stats.UserTasteEngine.allowedLanguages()
                .firstOrNull { it != "global" }
                ?.let { com.music.bitchord.data.LanguageTrackFilter.labelFor(it) }
            val waves = com.music.bitchord.ui.screens.MoodFilterRules.queryWaves(
                category, languageLabel, topArtists,
            )
            val disliked = com.music.bitchord.data.stats.UserTasteEngine.dislikedIds()
            var merged: List<Song> = localMatches
            for (wave in waves) {
                currentCoroutineContext().ensureActive()
                val online: List<Song> = supervisorScope {
                    wave.map { query ->
                        async(Dispatchers.IO) {
                            HomeRefreshPolicy.timed(8_000) {
                                YtMusicRepository.searchPage(query, SearchFilter.SONGS)
                                    .getOrNull()?.rows.orEmpty()
                                    .filterIsInstance<SearchResult.Track>()
                                    .map { it.song }
                            }.orEmpty()
                        }
                    }.awaitAll().flatten()
                }.filter { song ->
                    com.music.bitchord.ui.screens.MoodFilterRules.passesNegativeGuardrail(
                        category = category, title = song.title, artist = song.artist,
                    ) && song.videoId !in disliked
                }
                currentCoroutineContext().ensureActive()
                merged = (merged + online)
                    .filter { com.music.bitchord.data.model.SongContentFilter.isAllowed(it) }
                    .distinctBy { it.videoId }
                    .distinctBy { it.title.trim().lowercase() }
                    .sortedByDescending { song ->
                        com.music.bitchord.data.stats.UserTasteEngine.affinityFor(song) +
                            com.music.bitchord.ui.screens.MoodFilterRules.positiveHits(
                                category, song.title, song.artist,
                            ) * 0.75
                    }
                    .take(30)
                if (_selectedHomeCategory.value == category && merged.isNotEmpty()) {
                    _homeCategorySongs.value = merged
                }
                if (merged.size >= 18) break
            }
            currentCoroutineContext().ensureActive()
            // Never cache an empty/thin result: one slow LTE tap used to
            // pin Sleep empty for 15 minutes.
            if (com.music.bitchord.ui.screens.MoodFilterRules
                    .isCacheableCategoryResult(merged.size)
            ) {
                moodCategoryCache[category.id] = merged to System.currentTimeMillis()
            }
            if (_selectedHomeCategory.value == category) {
                _homeCategorySongs.value = merged
                _homeCategoryLoading.value = false
            }
        }
    }
    val homeRecentlyPlayedLoading: StateFlow<Boolean> = _homeRecentlyPlayedLoading.asStateFlow()
    private val homeLoadGeneration = AtomicLong(0L)

    private val _explore = MutableStateFlow<UiState<List<MoodGenreSection>>>(UiState.Loading)
    val explore: StateFlow<UiState<List<MoodGenreSection>>> = _explore.asStateFlow()

    private val _selectedMoodGenre = MutableStateFlow<MoodGenre?>(null)
    val selectedMoodGenre: StateFlow<MoodGenre?> = _selectedMoodGenre.asStateFlow()

    private val _moodGenreShelves = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val moodGenreShelves: StateFlow<UiState<List<HomeShelf>>> = _moodGenreShelves.asStateFlow()

    // Explore fetch/artwork and mood-genre page generations: a slow
    // earlier request must never overwrite the page the listener has
    // since moved to (open card A, back, open card B, A's shelves land
    // under B's title).
    private val exploreGeneration = AtomicLong(0L)
    private val moodGenreGeneration = AtomicLong(0L)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _results = MutableStateFlow<UiState<List<SearchResult>>?>(null)
    val results: StateFlow<UiState<List<SearchResult>>?> = _results.asStateFlow()

    /** The mixed YouTube Music result page is the fast, useful default. */
    private val _filter = MutableStateFlow(SearchFilter.ALL)
    val filter: StateFlow<SearchFilter> = _filter.asStateFlow()

    private val _searchLoadingMore = MutableStateFlow(false)
    val searchLoadingMore: StateFlow<Boolean> = _searchLoadingMore.asStateFlow()

    /** Increments once per first-page request so the UI can reset its list. */
    private val _searchScrollReset = MutableStateFlow(0)
    val searchScrollReset: StateFlow<Int> = _searchScrollReset.asStateFlow()

    /** True while a committed search is in flight — gates suggestion/media callbacks. */
    private var searchSubmitted = false

    /**
     * What the search page offers while a query is being typed, led by the
     * query itself.
     *
     * Non-empty *is* the signal that the field is mid-edit, so the screen
     * needs no second flag: these rows are shown in place of the results
     * whenever there are any, and cleared the moment a search is actually run
     * — see [submitSearch], [searchFor].
     *
     * Element 0 is always the raw text as typed. It's put there by the
     * keystroke itself rather than taken from the response, so the row the
     * thumb is already heading for is correct before the network answers, and
     * stays correct if it never does — YouTube's list never contains the
     * half-typed text, only completions of it.
     */
    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    /**
     * Live media results shown alongside typeahead suggestions. Populated by a
     * lightweight search that runs in parallel with text completions; the UI
     * renders these as playable track cards and browse items below the text
     * suggestion rows. Cleared when the user commits to a search or empties
     * the field.
     */
    private val _typeaheadResults = MutableStateFlow<List<SearchResult>>(emptyList())
    val typeaheadResults: StateFlow<List<SearchResult>> = _typeaheadResults.asStateFlow()

    /** Where the Search tab looks — see [setSearchSource]. */
    private val _searchSource = MutableStateFlow(SearchSource.YOUTUBE)
    val searchSource: StateFlow<SearchSource> = _searchSource.asStateFlow()

    /**
     * The Addons source's answer for the submitted query: every enabled addon
     * searched at once and their rows interleaved. Null until something has
     * been submitted. These songs carry source track keys, so a tap plays the
     * addon's own stream with no YouTube lookup in between.
     */
    private val _addonResults = MutableStateFlow<UiState<List<Song>>?>(null)
    val addonResults: StateFlow<UiState<List<Song>>?> = _addonResults.asStateFlow()
    private var addonSearchJob: Job? = null

    /** The words typed into the Addons search before, newest first. */
    val addonSearchHistory: StateFlow<List<String>> = SearchHistory.addonRecent

    fun removeAddonSearch(query: String) = SearchHistory.removeAddonQuery(query)

    fun clearAddonSearchHistory() = SearchHistory.clearAddonQueries()

    /** Every track in the Local Music folder, read when the Library source is picked. */
    private val _librarySongs = MutableStateFlow<UiState<List<Song>>>(UiState.Loading)

    /**
     * The Library source's answer for the current query: the Local Music
     * folder narrowed by the same match its own filter box uses, so the two
     * places never disagree about what is on the device. Null while the field
     * is empty — there is nothing asked yet.
     */
    val libraryResults: StateFlow<UiState<List<Song>>?> = combine(_librarySongs, _query) { state, query ->
        val term = query.trim()
        when {
            term.isEmpty() -> null
            state is UiState.Success -> UiState.Success(state.data.filter { it.matchesSearch(term) })
            else -> state
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // The search pipeline's own state. Declared here, above [init], because
    // that is where the collector is started from and a property declared
    // below it would still be null when it runs. See [startSearchPipeline].

    /**
     * Buffered so an emission is never lost to a collector that happens to be
     * mid-search, and [BufferOverflow.DROP_OLDEST] because when two arrive
     * together the later one is the one meant.
     */
    private val searchRequests = MutableSharedFlow<SearchRequest>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * The same arrangement as [searchRequests], for the typeahead — where the
     * drop policy earns its keep rather than just being safe: this one really
     * does take a keystroke each, and a fast typist's backlog should collapse
     * to the prefix they ended on instead of being worked through a letter at
     * a time.
     */
    private val suggestRequests = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private val newestRequestId = AtomicLong(0L)

    // Handles for the work a new committed search must stop rather than
    // share the connection with: the previous search's top-result
    // prefetch, its in-flight continuation page, and the typeahead /
    // suggestion pipelines (restarted on commit so an in-flight keystroke
    // lookup is cancelled, not merely unpublished).
    private var prefetchJob: Job? = null
    private var continuationJob: Job? = null
    private var suggestPipelineJob: Job? = null
    private var typeaheadPipelineJob: Job? = null
    private var searchPipelineJob: Job? = null

    /**
     * Results of recent searches, so a query searched before is answered
     * without asking again. That covers the two ways a query is repeated most:
     * a filter tab, which re-runs the same text against a different tab and
     * then usually goes back, and a term tapped out of the recent searches.
     *
     * Its other half is [prefixMatch], which is what the typeahead makes worth
     * keeping: picking "coldplay yellow" off a list is normally preceded by
     * having searched "coldplay", and those results are close enough to leave
     * up for the moment the narrower one takes rather than blanking the page
     * to a spinner.
     */
    private data class SearchCacheEntry(
        val rows: List<SearchResult>,
        val continuation: String?,
        val storedAtMs: Long = System.currentTimeMillis(),
        val normalizedQuery: String = "",
        val filter: SearchFilter = SearchFilter.ALL,
        val localeTag: String = "",
        val anonymous: Boolean = true,
        val guestAlternate: Boolean = false,
    )

    private data class SearchSession(
        val key: String,
        val requestId: Long,
        val filter: SearchFilter,
        val continuation: String?,
        val anonymous: Boolean = true,
        val query: String = "",
        val guestAlternate: Boolean = false,
        val failedToken: String? = null,
        val failedAtMs: Long = 0L,
    )

    private val searchCache = LruCache<String, SearchCacheEntry>(SEARCH_CACHE_ENTRIES)
    private var searchSession: SearchSession? = null

    /**
     * Auth mode of the last search the user ran. A filter tab re-runs that
     * search in this mode; defaulting the tab to anonymous downgraded an
     * authenticated submit and anonymous Albums/Playlists came back 401.
     */
    private val searchAuthMode = SearchAuthModeTracker()

    /**
     * Cached pages belong to the identity (and auth mode) that fetched
     * them, so sign-out and every account/channel switch drop them rather
     * than serving one listener's answers to the next.
     */
    private fun clearSearchCache(clearHistory: Boolean = false) {
        searchCache.evictAll()
        searchSession = null
        // Identity changed: an in-flight search started under the old
        // identity must not publish, re-cache or install its
        // continuation under the new one. Bumping the request id makes
        // its completion stale; cancelling stops the work itself.
        newestRequestId.incrementAndGet()
        continuationJob?.cancel()
        prefetchJob?.cancel()
        // The committed-search pipeline itself must stop, not just
        // unpublished: an in-flight authenticated search reads the
        // cookie at POST time, so leaving it running across a
        // switch/sign-out could credit the old listener's query to
        // the new identity's history. Restarting cancels it.
        if (searchPipelineJob != null) {
            searchPipelineJob?.cancel()
            searchPipelineJob = startSearchPipeline()
        }
        _searchLoadingMore.value = false
        searchAuthMode.record(anonymous = true)
        _results.value = null
        // The suggest/typeahead/addon pipelines are identity-scoped
        // too: an in-flight lookup started for the previous listener
        // must not publish its rows under the new one, and the lists
        // already on screen are theirs, not the new listener's.
        // Restarting the pipelines cancels the in-flight request;
        // typing again re-emits into the new ones.
        addonSearchJob?.cancel()
        _addonResults.value = null
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        if (suggestPipelineJob != null) {
            suggestPipelineJob?.cancel()
            suggestPipelineJob = startSuggestPipeline()
        }
        if (typeaheadPipelineJob != null) {
            typeaheadPipelineJob?.cancel()
            typeaheadPipelineJob = startTypeaheadMediaPipeline()
        }
        // Local search history is not stored per account, so on a
        // switch or any sign-out the previous listener's queries
        // would stand in the new listener's recents. First sign-in
        // keeps the guest's own history (clearHistory false there).
        if (clearHistory) {
            SearchHistory.clear()
            SearchHistory.clearAddonQueries()
        }
    }

    /**
     * The field/source moved on: nothing started for the old text may
     * publish over the new state. Without this, submit q1 then type q2
     * (or clear, or switch source) and q1's completion passed the only
     * generation check and landed under q2.
     */
    private fun invalidateSearchInFlight() {
        newestRequestId.incrementAndGet()
        continuationJob?.cancel()
        prefetchJob?.cancel()
        addonSearchJob?.cancel()
        searchSession = null
        _searchLoadingMore.value = false
    }

    /** Synced lyrics for whatever is playing; null while unknown or absent. */
    private val _lyrics = MutableStateFlow<List<LyricLine>?>(null)
    val lyrics: StateFlow<List<LyricLine>?> = _lyrics.asStateFlow()

    /** Which of the four databases [lyrics] came from, for the panel's credit. */
    private val _lyricsSource = MutableStateFlow<LyricsSource?>(null)
    val lyricsSource: StateFlow<LyricsSource?> = _lyricsSource.asStateFlow()

    /**
     * Whether the lookup for the current track has finished. [lyrics] alone
     * can't tell "still looking" apart from "looked, found nothing" — both
     * are null — and the player needs that distinction to show "Lyrics not
     * available" only once it actually means that.
     */
    private val _lyricsChecked = MutableStateFlow(false)
    val lyricsChecked: StateFlow<Boolean> = _lyricsChecked.asStateFlow()

    private var lyricsJob: Job? = null
    private val manualLyricsJobs = mutableMapOf<LyricsSource, Job>()

    private val _lyricsProviderStates = MutableStateFlow(
        LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED },
    )
    val lyricsProviderStates: StateFlow<Map<LyricsSource, LyricsProviderState>> =
        _lyricsProviderStates.asStateFlow()

    /** Completed hits are retained for the playing track so choosing one is instant. */
    private val lyricsProviderResults = ConcurrentHashMap<LyricsSource, LyricsRepository.Result>()

    private data class LyricsRequest(
        val videoId: String,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val album: String?,
    )

    private var currentLyricsRequest: LyricsRequest? = null
    private var lyricsGeneration = 0L
    private var selectedLyricsSource: LyricsSource? = null

    /**
     * What the loaded lyrics are for. Both the track *and* the settings that
     * chose them, so switching a source on or off re-runs the lookup rather
     * than leaving the last answer sitting on a player that would now find a
     * different one.
     */
    private var lyricsFor: Pair<String, Set<LyricsSource>>? = null

    /**
     * Called as the playing track changes; cheap no-op when already loaded.
     *
     * [localUri] is the file this track plays from when it is on the device,
     * and it is tried before the network: a downloaded track had its lyrics
     * fetched once already and written into its own file (see `LyricsTag`), so
     * asking the same servers again is a round trip to arrive at a string that
     * is on disk — and one that fails outright with the connection off, which
     * is what made a downloaded song show nothing offline.
     */
    fun loadLyrics(
        videoId: String,
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        localUri: String? = null,
    ) {
        val sources = if (AppSettings.syncedLyrics.value) {
            AppSettings.lyricsSources.value
        } else {
            emptySet()
        }
        val key = videoId to sources
        if (lyricsFor == key) return
        // The duration lands a beat after the track, and a database match needs
        // it. Turned away here rather than inside the job below: claiming the
        // lookup first and giving it up asynchronously means the very re-trigger
        // that carries the duration can arrive while the claim still stands, be
        // dropped as a duplicate, and leave the track marked as being looked up
        // by nobody — which is what left a paused track loading for ever, since
        // pausing is when the duration is most likely to arrive a frame late.
        if (localUri == null && durationMs <= 0L) return
        lyricsFor = key
        lyricsGeneration += 1
        val generation = lyricsGeneration
        currentLyricsRequest = LyricsRequest(videoId, title, artist, durationMs, album)
        selectedLyricsSource = null
        manualLyricsJobs.values.forEach(Job::cancel)
        manualLyricsJobs.clear()
        lyricsProviderResults.clear()
        _lyricsProviderStates.value =
            LyricsSource.entries.associateWith { LyricsProviderState.NOT_FETCHED }
        _lyrics.value = null
        _lyricsSource.value = null
        lyricsJob?.cancel()
        if (sources.isEmpty()) {
            // Switched off, or every source unticked. Nothing to look up, and
            // nothing to say about it — the player drops the lyric strip
            // rather than reporting a track with no lyrics.
            _lyricsChecked.value = true
            return
        }
        _lyricsChecked.value = false
        lyricsJob = guardedScope.launch {
          try {
            // Stagger behind audio start: lyrics are never what the
            // first play tap is waiting on, and eight provider lanes
            // starting in the same frame as service creation and Now
            // Playing composition is exactly the first-play pile-up the
            // Honor audit flagged. A track change cancels this job, so
            // the delay cannot deliver stale lyrics.
            delay(LYRICS_START_DELAY_MS)
            // The file first, and without the duration gate below: a length is
            // only needed to *match* a track against a stranger's database, and
            // nothing is being matched here — these lyrics were written into
            // this exact file, for this exact recording.
            if (localUri != null) {
                EmbeddedLyrics.forUri(getApplication(), localUri)?.let { embedded ->
                    _lyrics.value = embedded
                    // No source to name: what the file records is the lyrics,
                    // not which of the eight services they came from months ago.
                    _lyricsSource.value = null
                    _lyricsChecked.value = true
                    return@launch
                }
            }
            if (durationMs <= 0L) {
                // Duration arrives a beat after the track does; wait for it.
                lyricsFor = null
                return@launch
            }
            val found = LyricsRepository.lyrics(
                videoId, title, artist, durationMs, album, sources,
                AppSettings.lyricsSourceOrder.value, AppSettings.prioritizeSyllableSync.value,
                onSourceStarted = { source -> providerStarted(generation, source) },
                onSourceResult = { source, result ->
                    providerFinished(generation, source, result)
                },
                onSourceCancelled = { source -> providerCancelled(generation, source) },
                extensionLyrics = { isrc ->
                    com.music.bitchord.extensions.ExtensionLyrics.lyrics(
                        com.music.bitchord.extensions.ExtensionLyrics.trackInfo(
                            id = videoId, title = title, artist = artist,
                            album = album, durationMs = durationMs, isrc = isrc,
                            uri = localUri.orEmpty(),
                        ),
                    )
                },
            )
            val selected = selectedLyricsSource?.let(lyricsProviderResults::get) ?: found
            _lyrics.value = selected?.lines
            _lyricsSource.value = selected?.source
            _lyricsChecked.value = true
          } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            // Contained: a lyrics failure is a missing lyric strip,
            // never a process death at play time (audit P1-2).
            com.music.bitchord.CrashDiagnostics.recordContained("MainViewModel.lyrics", error)
            if (generation == lyricsGeneration) _lyricsChecked.value = true
          }
        }
    }

    /**
     * Selects a provider from the player drawer. Completed hits are applied
     * from memory; misses are inert; only an untouched provider goes online.
     */
    fun selectLyricsProvider(source: LyricsSource) {
        val request = currentLyricsRequest ?: return
        when (_lyricsProviderStates.value[source]) {
            LyricsProviderState.FOUND -> {
                selectedLyricsSource = source
                lyricsProviderResults[source]?.let(::showLyricsResult)
            }
            LyricsProviderState.FETCHING -> {
                // Apply it as soon as the already-running automatic attempt completes.
                selectedLyricsSource = source
            }
            LyricsProviderState.NOT_FETCHED, null -> {
                selectedLyricsSource = source
                fetchLyricsProvider(request, lyricsGeneration, source)
            }
            LyricsProviderState.NOT_FOUND -> Unit
        }
    }

    private fun fetchLyricsProvider(
        request: LyricsRequest,
        generation: Long,
        source: LyricsSource,
    ) {
        if (manualLyricsJobs[source]?.isActive == true) return
        manualLyricsJobs[source] = guardedScope.launch {
          try {
            LyricsRepository.lyrics(
                videoId = request.videoId,
                title = request.title,
                artist = request.artist,
                durationMs = request.durationMs,
                album = request.album,
                sources = setOf(source),
                order = listOf(source),
                prioritizeSyllableSync = false,
                onSourceStarted = { provider -> providerStarted(generation, provider) },
                onSourceResult = { provider, result ->
                    providerFinished(generation, provider, result)
                },
                onSourceCancelled = { provider -> providerCancelled(generation, provider) },
                extensionLyrics = { isrc ->
                    com.music.bitchord.extensions.ExtensionLyrics.lyrics(
                        com.music.bitchord.extensions.ExtensionLyrics.trackInfo(
                            id = request.videoId, title = request.title, artist = request.artist,
                            album = request.album, durationMs = request.durationMs, isrc = isrc,
                        ),
                    )
                },
            )
          } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            com.music.bitchord.CrashDiagnostics.recordContained(
                "MainViewModel.lyricsProvider",
                error,
            )
            if (generation == lyricsGeneration) {
                _lyricsProviderStates.update { it + (source to LyricsProviderState.NOT_FOUND) }
            }
          }
        }
    }

    private fun providerStarted(generation: Long, source: LyricsSource) {
        if (generation != lyricsGeneration) return
        _lyricsProviderStates.update { it + (source to LyricsProviderState.FETCHING) }
    }

    private fun providerFinished(
        generation: Long,
        source: LyricsSource,
        result: LyricsRepository.Result?,
    ) {
        if (generation != lyricsGeneration) return
        if (result == null) {
            _lyricsProviderStates.update { it + (source to LyricsProviderState.NOT_FOUND) }
            return
        }
        lyricsProviderResults[source] = result
        _lyricsProviderStates.update { it + (source to LyricsProviderState.FOUND) }
        if (selectedLyricsSource == source) showLyricsResult(result)
    }

    private fun providerCancelled(generation: Long, source: LyricsSource) {
        if (generation != lyricsGeneration) return
        _lyricsProviderStates.update { states ->
            if (states[source] == LyricsProviderState.FETCHING) {
                states + (source to LyricsProviderState.NOT_FETCHED)
            } else {
                states
            }
        }
        // A tap may have selected a provider while the priority race was still
        // using it. If that race then cancels the loser, honour the tap with a
        // dedicated request instead of leaving the row stuck at "Fetching".
        if (selectedLyricsSource == source) {
            currentLyricsRequest?.let { fetchLyricsProvider(it, generation, source) }
        }
    }

    private fun showLyricsResult(result: LyricsRepository.Result) {
        _lyrics.value = result.lines
        _lyricsSource.value = result.source
        _lyricsChecked.value = true
    }

    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account.asStateFlow()

    /**
     * The channels this login can act as. Empty until the picker asks for
     * them — it is one more request per sign-in and nothing else on the
     * settings page needs the answer.
     */
    private val _channels = MutableStateFlow<List<AccountChannel>>(emptyList())
    val channels: StateFlow<List<AccountChannel>> = _channels.asStateFlow()

    private val _channelsLoading = MutableStateFlow(false)
    val channelsLoading: StateFlow<Boolean> = _channelsLoading.asStateFlow()

    /**
     * The chosen channel's [AccountChannel.key], or null while the app is
     * acting as whichever channel YouTube Music serves by default.
     */
    private val _selectedChannelKey = MutableStateFlow(
        authStore.activeSession?.activeProfileId ?: authStore.channelPageId ?: authStore.channelDataSyncId,
    )
    val selectedChannelKey: StateFlow<String?> = _selectedChannelKey.asStateFlow()

    private val _selectedChannelName = MutableStateFlow(
        authStore.activeSession?.profiles?.firstOrNull { it.profileId == authStore.activeProfileId }?.name
            ?: authStore.channelName,
    )
    val selectedChannelName: StateFlow<String?> = _selectedChannelName.asStateFlow()

    /** Source of truth for Google sessions and their YouTube identities. */
    private val _googleAccounts = MutableStateFlow(authStore.sessions)
    val googleAccounts: StateFlow<List<GoogleAccountSession>> = _googleAccounts.asStateFlow()
    private val _activeAccountId = MutableStateFlow(authStore.activeSession?.accountId)
    val activeAccountId: StateFlow<String?> = _activeAccountId.asStateFlow()
    private val _activeProfileId = MutableStateFlow(authStore.activeProfileId)
    val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()

    private val _history = MutableStateFlow<UiState<List<Song>>>(UiState.Loading)
    val history: StateFlow<UiState<List<Song>>> = _history.asStateFlow()

    private val _library = MutableStateFlow<UiState<LibraryPage>>(UiState.Loading)
    val library: StateFlow<UiState<LibraryPage>> = _library.asStateFlow()

    /** Last-known Library shelves (SWR), rendered while the page loads. */
    private val _librarySnapshotShelves =
        MutableStateFlow<List<HomeShelf>>(emptyList())
    val librarySnapshotShelves: StateFlow<List<HomeShelf>> =
        _librarySnapshotShelves.asStateFlow()
    val likedPlaylistIds: StateFlow<Set<String>> = AppSettings.likedPlaylistIds
    val savedPlaylists: StateFlow<List<com.music.bitchord.data.settings.SavedPlaylistEntry>> = AppSettings.savedPlaylists

    val rankedHomeCategories: StateFlow<List<com.music.bitchord.ui.screens.HomeMusicCategory>> =
        combine(
            AppSettings.homeCategoryAffinity,
            AppSettings.customHomeCategoryOrder,
            _library,
            _history,
        ) { affinity, customOrder, lib, hist ->
            val ranked = runCatching {
                val likedTexts = (lib as? UiState.Success)?.data?.likedSongs.orEmpty()
                    .take(80)
                    .map { "${it.title} ${it.artist}" }
                val historyTexts = (hist as? UiState.Success)?.data.orEmpty()
                    .take(80)
                    .map { "${it.title} ${it.artist}" }
                val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                com.music.bitchord.ui.screens.MoodFilterRules.rankCategories(
                    affinityScores = affinity,
                    recentAndLikedTexts = likedTexts + historyTexts,
                    currentHour = hour,
                )
            }.getOrDefault(com.music.bitchord.ui.screens.HomeMusicCategory.entries)
            if (customOrder.isEmpty()) {
                ranked
            } else {
                val byName = com.music.bitchord.ui.screens.HomeMusicCategory.entries.associateBy { it.name }
                val ordered = customOrder.mapNotNull { byName[it] }
                    .filter { it != com.music.bitchord.ui.screens.HomeMusicCategory.ALL }
                val remaining = ranked.filter {
                    it != com.music.bitchord.ui.screens.HomeMusicCategory.ALL && it !in ordered
                }
                listOf(com.music.bitchord.ui.screens.HomeMusicCategory.ALL) + ordered + remaining
            }
        }.flowOn(Dispatchers.Default)
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                com.music.bitchord.ui.screens.HomeMusicCategory.entries,
            )

    fun saveCustomHomeCategoryOrder(order: List<String>) {
        AppSettings.saveCustomHomeCategoryOrder(order)
    }

    /** In-memory cache is partitioned by account and profile; it is never shared. */
    private data class ListenerSnapshot(
        val account: Account?, val library: UiState<LibraryPage>,
        val history: UiState<List<Song>>, val playlists: List<UserPlaylist>,
        val owned: Map<String, Boolean>,
    )
    private val listenerCache = mutableMapOf<String, ListenerSnapshot>()

    /**
     * Album / artist / playlist pages, as a stack — opening an artist from an
     * album page and pressing back returns to the album, not to search.
     */
    private val _detailStack = MutableStateFlow<List<DetailPage>>(emptyList())
    val detailStack: StateFlow<List<DetailPage>> = _detailStack.asStateFlow()

    /** UI-side continuation fetches that can be handed to the playback service. */
    private val fillInJobs = mutableMapOf<String, Job>()

    private val _releaseLibrary = MutableStateFlow<Map<String, LibraryState>>(emptyMap())

    /**
     * Library state of releases that are only a card on some page — the artist
     * page's top release — keyed by browse id. They have no page of their own on
     * the stack to carry it, so it is read off the release and kept here.
     */
    val releaseLibrary: StateFlow<Map<String, LibraryState>> = _releaseLibrary.asStateFlow()

    /** Reads whether the release [browseId] is saved, once; a no-op if already known. */
    fun loadReleaseLibrary(browseId: String) {
        if (browseId in _releaseLibrary.value) return
        guardedScope.launch {
            YtMusicRepository.releaseLibraryState(browseId).getOrNull()?.let { state ->
                _releaseLibrary.value += (browseId to state)
            }
        }
    }

    /** Saves the release [browseId] to the library or takes it out, as [toggleLibrary] does for a page. */
    fun toggleReleaseLibrary(browseId: String) {
        if (!requireSignIn()) return
        guardedScope.launch {
            val current = _releaseLibrary.value[browseId]
                ?: YtMusicRepository.releaseLibraryState(browseId).getOrNull()
                ?: return@launch
            val target = !current.saved
            _releaseLibrary.value += (browseId to current.copy(saved = target))
            if (YtMusicRepository.setSaved(current.playlistId, target).isSuccess) {
                libraryStale = true
            } else {
                _releaseLibrary.value += (browseId to current)
            }
        }
    }


    // ---- Ratings, library and playlists -------------------------------------

    /**
     * Ratings this session has set, which win over whatever the library feed
     * last said.
     *
     * Kept apart from the library rather than folded into it because the two
     * answer different questions: Liked Music is what YouTube knew when the
     * page was fetched, and this is what the user has done since. Layering
     * them ([likeStatuses]) means a tap shows immediately without the library
     * having to be re-fetched, and a later refresh can't undo it.
     */
    /** Every rating known for this account: the library's, then this session's. */
    val likeStatuses: StateFlow<Map<String, LikeStatus>> =
        combine(_library, LikeState.overrides) { library, overrides ->
            val liked = (library as? UiState.Success)?.data?.likedSongs
                ?.associate { it.videoId to LikeStatus.LIKE }
                .orEmpty()
            liked + overrides
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    fun likeStatusOf(videoId: String): LikeStatus =
        likeStatuses.value[videoId] ?: LikeStatus.INDIFFERENT

    /**
     * Sets (or clears) the thumbs rating on [videoId].
     *
     * Written to the screen first and rolled back if YouTube refuses. A rating
     * is a one-tap, low-stakes action taken while a song is playing; waiting
     * on a round trip before the heart fills reads as the tap not having
     * registered, and people tap again.
     */
    fun setLike(videoId: String, status: LikeStatus) {
        val previous = likeStatusOf(videoId)
        if (previous == status) return
        LikeState.set(videoId, status)
        when (status) {
            LikeStatus.LIKE ->
                com.music.bitchord.data.stats.UserTasteEngine.recordExplicitEngagement(videoId)
            // Dislikes and un-likes are taste signals too: previously a
            // dislike never reached the profile and an un-like kept its
            // +5 anchor forever.
            LikeStatus.DISLIKE ->
                com.music.bitchord.data.stats.UserTasteEngine.recordNegativeEngagement(videoId)
            LikeStatus.INDIFFERENT -> if (previous == LikeStatus.LIKE) {
                com.music.bitchord.data.stats.UserTasteEngine.removeExplicitEngagement(videoId)
            }
        }
        if (!_signedIn.value) {
            if (status != LikeStatus.LIKE) dropFromLikedLists(videoId)
            return
        }
        guardedScope.launch {
            YtMusicRepository.rate(videoId, status).fold(
                onSuccess = {
                    // Liked Music is now out of date either way.
                    libraryStale = true
                    if (status != LikeStatus.LIKE) dropFromLikedLists(videoId)
                    // Clearing the heart means forgetting the song, not
                    // demoting it — see [forgetFromLibrary].
                    val unliked = previous == LikeStatus.LIKE &&
                        status == LikeStatus.INDIFFERENT
                    if (unliked) forgetFromLibrary(videoId)
                },
                onFailure = {
                    LikeState.set(videoId, previous)
                },
            )
        }
    }

    /**
     * Takes an un-liked track out of the library as well, and reports whether
     * it did.
     *
     * Liking and saving are two independent flags on YouTube's side, and
     * clearing only the first leaves the song saved — still feeding the
     * Library tab's Artists shelf, still in the library feeds, with nowhere
     * left in this app to reach it and finish the job. Clearing the heart
     * reads as "forget this song", so it clears both.
     *
     * The token is fetched here rather than taken from [songMenu] because the
     * heart in the player never opens a menu, so there is often nothing
     * cached to take. One extra request, on an action nobody performs in bulk.
     * A song that was never saved has no removal token and this is a no-op.
     */
    private suspend fun forgetFromLibrary(videoId: String): Boolean {
        val menu = YtMusicRepository.songMenu(videoId).getOrNull() ?: return false
        val token = menu.removeFromLibraryToken?.takeIf { menu.inLibrary } ?: return false
        if (YtMusicRepository.setLibraryStatus(token).isFailure) return false
        // The menu may be the one on screen; don't leave it offering a
        // removal that has already happened.
        _songMenu.value = _songMenu.value?.copy(inLibrary = false)
        return true
    }

    /**
     * Takes an un-liked track out of the lists that exist *because* it was
     * liked — the Library tab's Liked Music section, and the Liked Music page
     * itself if it happens to be open.
     *
     * Marking the library stale isn't enough on its own: that only acts when
     * the tab is next opened, and un-liking is nearly always done from inside
     * one of these two lists, looking straight at the row. Leaving it there
     * reads as the tap not having worked — the menu says "Like" again while
     * the song sits in Liked Music.
     *
     * Only ever removes. A track liked from somewhere else doesn't get spliced
     * into a list that YouTube orders for itself; the next fetch places it.
     */
    private fun dropFromLikedLists(videoId: String) {
        val library = (_library.value as? UiState.Success)?.data
        if (library != null && library.likedSongs.any { it.videoId == videoId }) {
            _library.value = UiState.Success(
                library.copy(likedSongs = library.likedSongs.filterNot { it.videoId == videoId }),
            )
        }
        _detailStack.value = _detailStack.value.map { page ->
            val songs = (page.songs as? UiState.Success)?.data
            if (page.browseId != YtMusicRepository.LIKED_MUSIC || songs == null) {
                page
            } else {
                page.copy(songs = UiState.Success(songs.filterNot { it.videoId == videoId }))
            }
        }
    }

    /** The heart: liked becomes neutral, anything else becomes liked. */
    fun toggleLike(videoId: String) = setLike(
        videoId,
        if (likeStatusOf(videoId) == LikeStatus.LIKE) LikeStatus.INDIFFERENT else LikeStatus.LIKE,
    )

    private fun emitMessage(message: String) {
        android.widget.Toast.makeText(getApplication(), message, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun toggleLikePlaylist(playlistId: String) {
        val nowLiked = AppSettings.toggleLikePlaylist(playlistId)
        emitMessage(if (nowLiked) "Liked playlist" else "Removed like")
    }

    fun toggleSavePlaylist(
        browseId: String,
        title: String,
        subtitle: String,
        thumbnailUrl: String?,
        trackCount: Int = 0,
    ) {
        val entry = com.music.bitchord.data.settings.SavedPlaylistEntry(
            id = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            trackCount = trackCount,
        )
        val nowSaved = AppSettings.toggleSavePlaylist(entry)
        editPlaylistShelf { items ->
            if (nowSaved) {
                if (items.any { it.browseId == browseId }) items
                else listOf(
                    ShelfItem(
                        title = title,
                        subtitle = subtitle.ifBlank { text(R.string.playlist) },
                        thumbnailUrl = thumbnailUrl,
                        videoId = null,
                        browseId = browseId,
                    ),
                ) + items
            } else {
                items.filterNot { it.browseId == browseId }
            }
        }
        emitMessage(if (nowSaved) "Saved to Playlists" else "Removed from Playlists")
    }

    /** As [toggleLike], for the thumb-down. */
    fun toggleDislike(videoId: String): LikeStatus? {
        if (!requireSignIn()) return null
        val previous = likeStatusOf(videoId)
        setLike(
            videoId,
            if (previous == LikeStatus.DISLIKE) {
                LikeStatus.INDIFFERENT
            } else {
                LikeStatus.DISLIKE
            },
        )
        return previous
    }

    /**
     * Saves the album or playlist [browseId] to the library, or takes it out.
     *
     * Written to the screen first and rolled back if YouTube refuses, for the
     * same reason [setLike] is: it is one tap on a page the user is looking at,
     * and a control that waits on a round trip before it changes reads as a tap
     * that missed.
     *
     * A page with no [DetailPage.library] is one YouTube never offered to save
     * — a local page, an auto-playlist, a generated mix — and the UI has no
     * control on it to have been tapped, so this is a no-op rather than a guess.
     */
    fun toggleLibrary(browseId: String) {
        if (!requireSignIn()) return
        val current = _detailStack.value.firstOrNull { it.browseId == browseId }?.library ?: return
        val target = !current.saved
        setSavedOnPage(browseId, target)
        guardedScope.launch {
            if (YtMusicRepository.setSaved(current.playlistId, target).isSuccess) {
                // The Library tab's Albums/Playlists shelf is now out of date.
                libraryStale = true
            } else {
                setSavedOnPage(browseId, current.saved)
            }
        }
    }

    /**
     * Subscribes to the artist page [browseId]'s channel, or unsubscribes.
     *
     * The release equivalent is [toggleLibrary], and this behaves the same way:
     * optimistic, rolled back on refusal, and a no-op on a page whose header
     * never offered a subscribe button — a signed-out response among them.
     */
    fun toggleSubscription(browseId: String) {
        if (!requireSignIn()) return
        val current = _detailStack.value
            .firstOrNull { it.browseId == browseId }?.subscription ?: return
        val target = !current.subscribed
        setSubscribedOnPage(browseId, target)
        guardedScope.launch {
            if (YtMusicRepository.setSubscribed(current.channelId, target).isSuccess) {
                // The Library tab's Subscriptions shelf is now out of date.
                libraryStale = true
            } else {
                setSubscribedOnPage(browseId, current.subscribed)
            }
        }
    }

    /** As [setSavedOnPage], for the artist header's subscribe button. */
    private fun setSubscribedOnPage(browseId: String, subscribed: Boolean) {
        _detailStack.value = _detailStack.value.map { page ->
            val subscription = page.subscription
            if (page.browseId != browseId || subscription == null) {
                page
            } else {
                page.copy(subscription = subscription.copy(subscribed = subscribed))
            }
        }
    }

    /**
     * Restates whether a page is saved. By id rather than by index: the user may
     * have pushed or popped pages while the write was in flight.
     */
    private fun setSavedOnPage(browseId: String, saved: Boolean) {
        _detailStack.value = _detailStack.value.map { page ->
            val library = page.library
            if (page.browseId != browseId || library == null) {
                page
            } else {
                page.copy(library = library.copy(saved = saved))
            }
        }
    }

    /**
     * The open track menu's account state, or null while it is still being
     * fetched. Only one menu can be open at a time, so one slot is enough.
     */
    private val _songMenu = MutableStateFlow<SongMenu?>(null)
    val songMenu: StateFlow<SongMenu?> = _songMenu.asStateFlow()

    private var songMenuJob: Job? = null

    /** In-flight liked-library continuation sync — see [syncLikedMusic]. */
    private var likedSyncJob: Job? = null

    /**
     * Loads the account state behind an opening track menu — the library
     * tokens, and any rating the response happens to state.
     *
     * The rating is only ever taken when it *adds* something: a LIKE or a
     * DISLIKE the library couldn't have told us, such as a disliked track or
     * one liked past the tenth page of Liked Music. An INDIFFERENT is
     * discarded.
     *
     * That asymmetry is not fussiness. This lookup reads a watch queue, and a
     * watch queue routinely renders a liked track with no rating on it at all;
     * believing that silence downgraded songs sitting in Liked Music to
     * "not liked" a beat after their menu opened — the label changing under
     * the user, with no request sent and nothing removed.
     */
    fun loadSongMenu(videoId: String?) {
        songMenuJob?.cancel()
        _songMenu.value = null
        if (videoId == null || !_signedIn.value) return
        songMenuJob = guardedScope.launch {
            val menu = YtMusicRepository.songMenu(videoId).getOrNull() ?: return@launch
            _songMenu.value = menu
            LikeState.rememberStated(videoId, menu.likeStatus)
        }
    }

    /** The account's own playlists, for the picker and the library tab. */
    private val _playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    private val _playlistsLoading = MutableStateFlow(false)
    val playlistsLoading: StateFlow<Boolean> = _playlistsLoading.asStateFlow()

    /** When [loadPlaylists] last landed, and for whom; see its stale gate. */
    private var playlistsFetchedAtMs = 0L
    private var playlistsFetchedFor: String? = null

    /**
     * Re-fetched rather than cached for the session: playlists are edited
     * here. But not on every Library tab return: a list fetched moments
     * ago for the same listener is still the answer (in-app edits update
     * it in place), so unforced calls inside [PLAYLISTS_FRESH_MS] keep
     * it. [force] is for account changes and a stale-marked library.
     */
    fun loadPlaylists(force: Boolean = false) {
        // Offline Library reads off disk only; no network dependency.
        if (AppSettings.isOffline) return
        if (!_signedIn.value || _playlistsLoading.value) return
        val identity = listenerKey()
        if (!force &&
            playlistsFetchedFor == identity &&
            System.currentTimeMillis() - playlistsFetchedAtMs < PLAYLISTS_FRESH_MS
        ) {
            return
        }
        _playlistsLoading.value = true
        guardedScope.launch {
            YtMusicRepository.userPlaylists().onSuccess {
                if (identity == listenerKey()) {
                    _playlists.value = it
                    playlistsFetchedAtMs = System.currentTimeMillis()
                    playlistsFetchedFor = identity
                }
            }
            if (identity == listenerKey()) _playlistsLoading.value = false
        }
    }

    /**
     * The library feed's Playlists shelf, rewritten by [edit].
     *
     * Every playlist edit has to do this by hand, because the library tab reads
     * `_library` and nothing else — [playlists] is the picker's list, not the
     * tab's — so a rename that only updated that list left the card on screen
     * still bearing the old name.
     *
     * Re-fetching instead is what this replaces, and it did not work: YouTube's
     * `FEmusic_liked_playlists` is eventually consistent, and a fetch fired the
     * moment an edit returns reliably answers with the state from *before* it.
     * So the edit was applied, the feed denied it, and the denial is what
     * reached the screen — the bug this exists to fix. The re-fetch still
     * happens, via [libraryStale], once the tab is next opened and the feed has
     * caught up.
     *
     * A shelf that isn't there yet is created by [edit] returning rows for it
     * (a first playlist has no shelf to add to), and one left empty is dropped —
     * see [LibraryScreen], which draws the create tile with or without a shelf.
     */
    private fun editPlaylistShelf(edit: (List<ShelfItem>) -> List<ShelfItem>) {
        val page = (_library.value as? UiState.Success)?.data ?: return
        val existing = page.shelves.firstOrNull { it.title == YtMusicRepository.PLAYLISTS_SHELF }
        val items = edit(existing?.items.orEmpty())
        if (items == existing?.items) return
        val shelves = when {
            existing == null && items.isEmpty() -> return
            // No shelf yet: this is the account's first playlist, so the feed
            // has never had one to send. Leads the page, as the feed orders it.
            existing == null ->
                listOf(HomeShelf(YtMusicRepository.PLAYLISTS_SHELF, items)) + page.shelves
            // Emptied by deleting the last playlist. Dropped rather than left as
            // a heading over nothing; the create tile is drawn either way.
            items.isEmpty() -> page.shelves.filterNot { it === existing }
            else -> page.shelves.map { if (it === existing) existing.copy(items = items) else it }
        }
        _library.value = UiState.Success(page.copy(shelves = shelves))
    }

    /**
     * Restates a playlist's name everywhere it is currently drawn: its card in
     * the library, the picker's list, and its own open page — header and top
     * bar both, which read [DetailPage.title].
     */
    private fun setPlaylistTitle(playlist: UserPlaylist, title: String) {
        _playlists.value = _playlists.value.map {
            if (it.playlistId == playlist.playlistId) it.copy(title = title) else it
        }
        editPlaylistShelf { items ->
            items.map { if (it.browseId == playlist.browseId) it.copy(title = title) else it }
        }
        _detailStack.value = _detailStack.value.map {
            if (it.browseId == playlist.browseId) it.copy(title = title) else it
        }
    }

    /**
     * Adds [song] to every playlist in [playlists] — the picker's ticked rows —
     * and reports how each went, once, when they all have.
     *
     * Not optimistic, unlike a rating: the picker closes on the tap and there is
     * nothing left of it to update, and a playlist that shows a track it turned
     * out not to have taken is worse than one that shows it a moment late. The
     * playlist's own page is the exception — see [addOne].
     *
     * YouTube itself has no objection to a duplicate row, so whether the track
     * is already there is checked here, against the playlist's open page or a
     * fresh fetch of it, and a real duplicate is never sent.
     *
     * One at a time rather than all at once: each check reads the playlist it
     * is about, and a burst of parallel edits is exactly what YouTube answers
     * with a rate limit. The duplicate check is per playlist, so a track
     * already in one of them is skipped there and still added to the rest.
     */
    fun addToPlaylists(
        playlists: List<UserPlaylist>,
        song: Song,
        onResult: (added: Int, alreadyThere: Int, failed: Int) -> Unit = { _, _, _ -> },
    ) {
        if (!requireSignIn() || playlists.isEmpty()) return
        guardedScope.launch {
            val outcomes = playlists.map { addOne(it, song) }
            onResult(
                outcomes.count { it == AddOutcome.ADDED },
                outcomes.count { it == AddOutcome.ALREADY_THERE },
                outcomes.count { it == AddOutcome.FAILED },
            )
        }
    }

    private enum class AddOutcome { ADDED, ALREADY_THERE, FAILED }

    private suspend fun addOne(playlist: UserPlaylist, song: Song): AddOutcome {
        val openSongs = (_detailStack.value.firstOrNull { it.browseId == playlist.browseId }
            ?.songs as? UiState.Success)?.data
        val known = openSongs
            ?: YtMusicRepository.allSongs(playlist.browseId).getOrNull()
        if (known?.any { it.videoId == song.videoId } == true) return AddOutcome.ALREADY_THERE
        return YtMusicRepository.addToPlaylist(playlist.playlistId, listOf(song.videoId)).fold(
            onSuccess = { added ->
                com.music.bitchord.data.stats.UserTasteEngine.recordExplicitEngagement(song)
                libraryStale = true
                // The playlist's page may be open behind the picker — it is
                // reachable from a row's own menu on it — so the track goes
                // into it for the same reason [addSuggestedSong] does.
                appendToOpenPlaylist(playlist.browseId, song, added[song.videoId])
                AddOutcome.ADDED
            },
            onFailure = { AddOutcome.FAILED },
        )
    }

    /**
     * Creates a playlist, seeded with [song] when the flow started from a
     * track's menu — one request, so it can't half-succeed into an empty
     * playlist the user has to add to again.
     */
    fun createPlaylist(title: String, privacy: PlaylistPrivacy, song: Song? = null) {
        if (!requireSignIn()) return
        val name = title.trim().ifBlank { text(R.string.new_playlist) }
        guardedScope.launch {
            YtMusicRepository.createPlaylist(
                title = name,
                privacy = privacy,
                videoIds = listOfNotNull(song?.videoId),
            ).fold(
                onSuccess = { playlistId ->
                    // Nothing to look up for a playlist this account has just
                    // made: it is the owner by construction, so its card is
                    // editable the moment it appears rather than one request
                    // after someone holds it.
                    setPlaylistOwned("VL$playlistId", true)
                    libraryStale = true
                    val created = UserPlaylist(
                        playlistId = playlistId,
                        title = name,
                        // Only what this request itself establishes. Both
                        // surfaces that draw it leave a blank one out, so an
                        // unseeded playlist gets a card of just its name rather
                        // than a guess at what the feed will call it.
                        subtitle = if (song != null) "1 song" else "",
                        thumbnailUrl = song?.thumbnailUrl,
                    )
                    // Drawn from what was just sent rather than waited for: the
                    // library feed does not have this playlist yet, and the
                    // fetch that used to run here answered without it — see
                    // [editPlaylistShelf]. Leads the shelf because it is the
                    // newest, which is the order the feed itself comes in.
                    _playlists.value = listOf(created) +
                        _playlists.value.filterNot { it.playlistId == created.playlistId }
                    editPlaylistShelf { items ->
                        listOf(
                            ShelfItem(
                                title = created.title,
                                subtitle = created.subtitle,
                                thumbnailUrl = created.thumbnailUrl,
                                videoId = null,
                                browseId = created.browseId,
                            ),
                        ) + items.filterNot { it.browseId == created.browseId }
                    }
                },
                onFailure = {},
            )
        }
    }

    fun createPlaylistWithVideoIds(
        title: String,
        privacy: PlaylistPrivacy,
        videoIds: List<String>,
        songs: List<Song> = emptyList(),
        localId: String? = null,
        /** [savedLocally] is true when the playlist went to this device, not YouTube Music. */
        onResult: ((browseId: String?, title: String, savedLocally: Boolean) -> Unit)? = null,
    ) {
        val name = title.trim().ifBlank { text(R.string.new_playlist) }
        guardedScope.launch {
            songs.forEach {
                com.music.bitchord.data.stats.UserTasteEngine.recordExplicitEngagement(it)
            }
            if (authStore.isSignedIn) {
                val initialBatch = videoIds.take(50)
                YtMusicRepository.createPlaylist(
                    title = name,
                    privacy = privacy,
                    videoIds = initialBatch,
                ).fold(
                    onSuccess = { playlistId ->
                        var addedCount = initialBatch.size
                        if (videoIds.size > 50) {
                            videoIds.drop(50).chunked(50).forEach { chunk ->
                                if (YtMusicRepository.addToPlaylist(playlistId, chunk).isSuccess) {
                                    addedCount += chunk.size
                                }
                            }
                        }
                        if (addedCount < videoIds.size) {
                            emitMessage(
                                text(R.string.playlist_clone_partial, addedCount, videoIds.size),
                            )
                        }
                        setPlaylistOwned("VL$playlistId", true)
                        libraryStale = true
                        val created = UserPlaylist(
                            playlistId = playlistId,
                            title = name,
                            subtitle = "$addedCount songs",
                            thumbnailUrl = null,
                        )
                        _playlists.value = listOf(created) +
                            _playlists.value.filterNot { it.playlistId == created.playlistId }
                        editPlaylistShelf { items ->
                            listOf(
                                ShelfItem(
                                    title = created.title,
                                    subtitle = created.subtitle,
                                    thumbnailUrl = created.thumbnailUrl,
                                    videoId = null,
                                    browseId = created.browseId,
                                ),
                            ) + items.filterNot { it.browseId == created.browseId }
                        }
                        onResult?.invoke(created.browseId, created.title, false)
                    },
                    onFailure = {
                        val local = localId?.let {
                            com.music.bitchord.data.spotify.LocalPlaylistStore.upsertPlaylist(it, name, songs)
                        } ?: com.music.bitchord.data.spotify.LocalPlaylistStore.savePlaylist(name, songs)
                        onResult?.invoke(local.browseId, local.title, true)
                    },
                )
            } else {
                val local = localId?.let {
                    com.music.bitchord.data.spotify.LocalPlaylistStore.upsertPlaylist(it, name, songs)
                } ?: com.music.bitchord.data.spotify.LocalPlaylistStore.savePlaylist(name, songs)
                onResult?.invoke(local.browseId, local.title, true)
            }
        }
    }

    /**
     * Clones another playlist (or a YouTube-generated one) into the
     * listener's own: every track, following continuations, deduped.
     * Signed in it becomes an account playlist; signed out, a local one.
     * A generated source is snapshotted as it stands now, so the copy
     * survives the source changing or disappearing.
     */
    fun clonePlaylist(
        browseId: String,
        title: String,
        privacy: PlaylistPrivacy = PlaylistPrivacy.PRIVATE,
        onResult: ((browseId: String?, title: String, savedLocally: Boolean) -> Unit)? = null,
    ) {
        val name = title.trim().ifBlank { text(R.string.new_playlist) }
        emitMessage(text(R.string.playlist_clone_started, name))
        guardedScope.launch {
            val fetched = YtMusicRepository.allSongs(browseId).getOrNull()
                ?: (_detailStack.value.firstOrNull { it.browseId == browseId }
                    ?.songs as? UiState.Success)?.data
            val songs = com.music.bitchord.data.model.dedupeSongsForClone(fetched.orEmpty())
            if (songs.isEmpty()) {
                emitMessage(text(R.string.playlist_clone_failed))
                onResult?.invoke(null, name, false)
                return@launch
            }
            createPlaylistWithVideoIds(
                title = name,
                privacy = privacy,
                videoIds = songs.map { it.videoId },
                songs = songs,
                onResult = { createdId, createdTitle, savedLocally ->
                    emitMessage(
                        text(
                            if (savedLocally) {
                                R.string.playlist_cloned_local
                            } else {
                                R.string.playlist_cloned_account
                            },
                            createdTitle,
                            songs.size,
                        ),
                    )
                    onResult?.invoke(createdId, createdTitle, savedLocally)
                },
            )
        }
    }

    /**
     * Saves a generated playlist as a local snapshot under a deterministic
     * id, labelled with its source, plus a Playlists-shelf entry pointing
     * at the snapshot. Returns false when nothing could be fetched.
     */
    fun saveGeneratedSnapshot(
        browseId: String,
        title: String,
        subtitle: String,
        thumbnailUrl: String?,
    ) {
        guardedScope.launch {
            val fetched = YtMusicRepository.allSongs(browseId).getOrNull()
                ?: (_detailStack.value.firstOrNull { it.browseId == browseId }
                    ?.songs as? UiState.Success)?.data
            val songs = com.music.bitchord.data.model.dedupeSongsForClone(fetched.orEmpty())
            if (songs.isEmpty()) {
                emitMessage(text(R.string.playlist_clone_failed))
                return@launch
            }
            val local = com.music.bitchord.data.spotify.LocalPlaylistStore.upsertPlaylist(
                com.music.bitchord.data.model.snapshotLocalPlaylistId(browseId),
                title,
                songs,
            )
            val entry = com.music.bitchord.data.settings.SavedPlaylistEntry(
                id = local.browseId,
                title = title,
                subtitle = subtitle.ifBlank { text(R.string.playlist_snapshot_source) },
                thumbnailUrl = thumbnailUrl,
                trackCount = songs.size,
            )
            AppSettings.savePlaylist(entry)
            editPlaylistShelf { items ->
                if (items.any { it.browseId == local.browseId }) items
                else listOf(
                    ShelfItem(
                        title = title,
                        subtitle = entry.subtitle,
                        thumbnailUrl = thumbnailUrl,
                        videoId = null,
                        browseId = local.browseId,
                    ),
                ) + items
            }
            emitMessage(text(R.string.playlist_snapshot_saved, title, songs.size))
        }
    }

    fun removeGeneratedSnapshot(browseId: String) {
        val localId = com.music.bitchord.data.model.snapshotLocalPlaylistId(browseId)
        com.music.bitchord.data.spotify.LocalPlaylistStore.deletePlaylist(localId)
        AppSettings.unsavePlaylist("local:playlist:$localId")
        editPlaylistShelf { items ->
            items.filterNot { it.browseId == "local:playlist:$localId" }
        }
        emitMessage(text(R.string.playlist_snapshot_removed))
    }

    fun isGeneratedSnapshotSaved(browseId: String): Boolean =
        com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(
            com.music.bitchord.data.model.snapshotLocalPlaylistId(browseId),
        ) != null

    /**
     * Adds many selected songs to the listener's account playlists:
     * deduped against each target, chunked, partial failures counted
     * rather than hidden.
     */
    fun addSongsToPlaylists(
        playlists: List<UserPlaylist>,
        songs: List<Song>,
        onResult: (added: Int, alreadyThere: Int, failed: Int) -> Unit = { _, _, _ -> },
    ) {
        if (!requireSignIn() || playlists.isEmpty() || songs.isEmpty()) return
        val wanted = com.music.bitchord.data.model.dedupeSongsForClone(songs)
        guardedScope.launch {
            var added = 0
            var alreadyThere = 0
            var failed = 0
            for (playlist in playlists) {
                val known = (_detailStack.value.firstOrNull { it.browseId == playlist.browseId }
                    ?.songs as? UiState.Success)?.data
                    ?: YtMusicRepository.allSongs(playlist.browseId).getOrNull()
                val present = known?.mapTo(HashSet()) { it.videoId }.orEmpty()
                val fresh = wanted.filter { it.videoId !in present }
                alreadyThere += wanted.size - fresh.size
                for (chunk in fresh.chunked(50)) {
                    val result = YtMusicRepository.addToPlaylist(
                        playlist.playlistId,
                        chunk.map { it.videoId },
                    )
                    if (result.isSuccess) {
                        added += chunk.size
                        libraryStale = true
                        chunk.forEach { song ->
                            appendToOpenPlaylist(
                                playlist.browseId,
                                song,
                                result.getOrNull()?.get(song.videoId),
                            )
                        }
                    } else {
                        failed += chunk.size
                    }
                }
            }
            onResult(added, alreadyThere, failed)
        }
    }

    /** Adds selected songs to a local playlist; returns via [onResult]. */
    fun addSongsToLocalPlaylist(
        localPlaylistId: String,
        songs: List<Song>,
        onResult: (added: Int, alreadyThere: Int) -> Unit = { _, _ -> },
    ) {
        val wanted = com.music.bitchord.data.model.dedupeSongsForClone(songs)
        val added = com.music.bitchord.data.spotify.LocalPlaylistStore
            .addSongs(localPlaylistId, wanted)
        onResult(added, wanted.size - added)
    }

    /** Creates a local playlist from selected songs (signed-out path). */
    fun createLocalPlaylist(title: String, songs: List<Song>) {
        val name = title.trim().ifBlank { text(R.string.new_playlist) }
        val wanted = com.music.bitchord.data.model.dedupeSongsForClone(songs)
        com.music.bitchord.data.spotify.LocalPlaylistStore.savePlaylist(name, wanted)
        emitMessage(text(R.string.playlist_cloned_local, name, wanted.size))
    }

    /**
     * Drops [song] from the playlist page it is being read on, and takes the
     * row out from under the reader rather than waiting for a re-fetch.
     */
    fun removeFromPlaylist(browseId: String, song: Song) {
        val setVideoId = song.setVideoId ?: return
        if (!requireSignIn()) return
        val playlistId = browseId.removePrefix("VL")
        guardedScope.launch {
            YtMusicRepository.removeFromPlaylist(
                playlistId,
                listOf(setVideoId to song.videoId),
            ).fold(
                onSuccess = {
                    libraryStale = true
                    _detailStack.value = _detailStack.value.map { page ->
                        val songs = (page.songs as? UiState.Success)?.data
                        if (page.browseId != browseId || songs == null) {
                            page
                        } else {
                            page.copy(
                                songs = UiState.Success(
                                    songs.filterNot { it.setVideoId == setVideoId },
                                ),
                            )
                        }
                    }
                },
                onFailure = {},
            )
        }
    }

    /**
     * Adds one of [DetailPage.suggestedSongs] to the playlist it was suggested
     * for: out of that section, and into the track list above it.
     *
     * Both halves, because either alone is a worse answer than doing nothing.
     * Only removing it — which is what this used to do — reads as the track
     * having been discarded rather than added: it leaves the Suggested list and
     * turns up nowhere, and the playlist it was added to looks unchanged until
     * the page is closed and reopened. Only adding it would leave YouTube still
     * suggesting a track that is now in the playlist.
     *
     * The row goes in complete, per-entry id included, because
     * [YtMusicRepository.addToPlaylist] reports the one it was just filed
     * under — so "Remove from this playlist" works on it immediately rather
     * than after a re-fetch. A response that named no id still adds the row;
     * it just can't offer to take it back out yet.
     */
    fun addSuggestedSong(browseId: String, song: Song) {
        if (!requireSignIn()) return
        val playlistId = browseId.removePrefix("VL")
        guardedScope.launch {
            YtMusicRepository.addToPlaylist(playlistId, listOf(song.videoId)).fold(
                onSuccess = { added ->
                    libraryStale = true
                    _detailStack.value = _detailStack.value.map { page ->
                        if (page.browseId != browseId) {
                            page
                        } else {
                            page.copy(
                                suggestedSongs = page.suggestedSongs
                                    .filterNot { it.videoId == song.videoId },
                            )
                        }
                    }
                    appendToOpenPlaylist(browseId, song, added[song.videoId])
                },
                onFailure = {},
            )
        }
    }

    fun toggleSongInPlaylist(browseId: String, song: Song, currentlyInPlaylist: Boolean) {
        if (currentlyInPlaylist) {
            removeFromPlaylist(browseId, song)
        } else {
            addSuggestedSong(browseId, song)
        }
    }

    /**
     * Puts [song] at the end of the playlist page at [browseId], if that page
     * is open — where YouTube itself puts it, so the order survives the next
     * fetch.
     *
     * An empty playlist counts as open: it renders as an empty-state message, and the
     * first track added to one has to replace that message rather than be
     * dropped for want of a list to join. Only that message, though — any other
     * error is a page that failed to load, whose real contents are unknown, and
     * answering it with a one-track listing would be a playlist invented out of
     * a network failure. A page still loading is left alone too: the fetch in
     * flight is newer than this and will land with the addition already in it.
     */
    private fun appendToOpenPlaylist(browseId: String, song: Song, setVideoId: String?) {
        val added = song.copy(setVideoId = setVideoId)
        _detailStack.value = _detailStack.value.map { page ->
            if (page.browseId != browseId) return@map page
            val songs = when (val state = page.songs) {
                is UiState.Success -> state.data
                is UiState.Error -> if (state.message == text(R.string.no_tracks_here)) emptyList() else return@map page
                UiState.Loading -> return@map page
            }
            // Already there — a track added twice is two real entries on
            // YouTube's side, but a duplicate row from a double tap is not
            // something the user asked for.
            if (songs.any { it.videoId == song.videoId }) return@map page
            page.copy(
                songs = UiState.Success(
                    songs + added.copy(
                        thumbnailUrl = added.thumbnailUrl ?: page.thumbnailUrl,
                    ),
                ),
            )
        }
    }

    /**
     * Renames a playlist, and says so everywhere it is named — see
     * [setPlaylistTitle]. Renaming is nearly always done from the playlist's
     * own page or its card, so there is always something on screen still
     * showing the old name.
     */
    fun renamePlaylist(playlist: UserPlaylist, title: String) {
        if (!requireSignIn()) return
        val name = title.trim()
        if (name.isBlank() || name == playlist.title) return
        guardedScope.launch {
            YtMusicRepository.renamePlaylist(playlist.playlistId, name).fold(
                onSuccess = {
                    setPlaylistTitle(playlist, name)
                    libraryStale = true
                },
                onFailure = {},
            )
        }
    }

    /**
     * The playlist's entries as they stand on YouTube, for the reorder sheet —
     * see [YtMusicRepository.playlistEntries] for why not the open page's list.
     */
    fun loadPlaylistEntries(playlist: UserPlaylist, onResult: (Result<List<Song>>) -> Unit) {
        if (!requireSignIn()) return onResult(Result.failure(IllegalStateException("signed out")))
        guardedScope.launch {
            onResult(YtMusicRepository.playlistEntries(playlist.browseId))
        }
    }

    /**
     * Saves a new running order for [playlist], sent as the fewest moves that
     * get from [original] to [reordered], and puts the open page — if this
     * playlist's is — into that order straight away rather than after a
     * re-fetch the feed may answer with the old order.
     */
    fun reorderPlaylist(
        playlist: UserPlaylist,
        original: List<Song>,
        reordered: List<Song>,
        onResult: (Boolean) -> Unit = {},
    ) {
        if (!requireSignIn()) return onResult(false)
        guardedScope.launch {
            YtMusicRepository.reorderPlaylist(
                playlist.playlistId,
                current = original.mapNotNull { it.setVideoId },
                target = reordered.mapNotNull { it.setVideoId },
            ).fold(
                onSuccess = {
                    libraryStale = true
                    _detailStack.value = _detailStack.value.map { page ->
                        if (page.browseId != playlist.browseId || page.songs !is UiState.Success) {
                            page
                        } else {
                            page.copy(songs = UiState.Success(reordered.withArtwork(page.thumbnailUrl)))
                        }
                    }
                    onResult(true)
                },
                onFailure = { onResult(false) },
            )
        }
    }

    fun deletePlaylist(playlist: UserPlaylist) {
        if (!requireSignIn()) return
        guardedScope.launch {
            YtMusicRepository.deletePlaylist(playlist.playlistId).fold(
                onSuccess = {
                    _playlists.value = _playlists.value
                        .filterNot { it.playlistId == playlist.playlistId }
                    // The card in the library tab, which is the surface the
                    // deletion was almost certainly ordered from — and which the
                    // re-fetch that used to stand in for this left in place; see
                    // [editPlaylistShelf].
                    editPlaylistShelf { items ->
                        items.filterNot { it.browseId == playlist.browseId }
                    }
                    // Its page may be the one open; a deleted playlist has
                    // nothing left to show.
                    _detailStack.value = _detailStack.value
                        .filterNot { it.browseId == playlist.browseId }
                    libraryStale = true
                },
                onFailure = {},
            )
        }
    }

    /**
     * Whether [browseId] is a playlist this account can be asked to edit.
     *
     * Only ever yes for a playlist [playlistOwned] has confirmed the account
     * made. "In this account's library" is not the same thing and cannot stand
     * in for it: `FEmusic_liked_playlists` lists a playlist saved from someone
     * else in exactly the shape it lists one this account created, so a lookup
     * in [playlists] alone called a stranger's playlist editable and the menus
     * offered Rename and Delete on it — neither of which YouTube would have
     * honoured.
     *
     * Strict rather than permissive-until-proven, so that every surface gives
     * the same answer for the same playlist. The permissive version was right on
     * a playlist's own page — where the page load supplies the answer — and
     * wrong on a card until that page had been opened once, which is a menu that
     * changes its mind about what a playlist is depending on where it is held.
     */
    fun editablePlaylist(browseId: String?): UserPlaylist? {
        if (browseId == null || _playlistOwned.value[browseId] != true) return null
        return _playlists.value.firstOrNull { it.browseId == browseId }
    }

    /**
     * Which playlists in this account's library the account actually made, by
     * browse id — see
     * [com.music.bitchord.data.innertube.InnertubeParser.parsePlaylistOwned].
     * An id absent from the map is one nothing has asked about yet, which is not
     * the same as a no.
     *
     * Observable, because the answer routinely arrives after whatever wanted it
     * is already on screen: a card's menu opens with nothing fetched, and the
     * rows that depend on this appear as [resolvePlaylistOwnership] answers.
     */
    private val _playlistOwned = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val playlistOwned: StateFlow<Map<String, Boolean>> = _playlistOwned.asStateFlow()

    /**
     * Finds out who made the playlist at [browseId], if it isn't already known.
     *
     * Only the playlist's own page states this, so a surface that has no page —
     * a card in the library, a search result — has to ask for one. Which is why
     * this is on demand rather than swept up front: the alternative is a request
     * per playlist every time the library loads, for a question most of them
     * will never be asked.
     *
     * Silent about anything that isn't a playlist in this account's library.
     * Nothing else can be renamed or deleted whatever the answer, so asking
     * would be a request spent to rule out what was never on offer.
     */
    fun resolvePlaylistOwnership(browseId: String?) {
        if (!_signedIn.value || browseId == null) return
        if (browseId in _playlistOwned.value || browseId in ownershipInFlight) return
        if (_playlists.value.none { it.browseId == browseId }) return
        ownershipInFlight += browseId
        guardedScope.launch {
            YtMusicRepository.playlistOwned(browseId).onSuccess { owned ->
                if (owned != null) setPlaylistOwned(browseId, owned)
            }
            // Released either way. A failed lookup that stayed marked would
            // never be retried, leaving Rename off the user's own playlist for
            // the rest of the session over one dropped request.
            ownershipInFlight -= browseId
        }
    }

    /** Guards against a second lookup while the first is still out. */
    private val ownershipInFlight = mutableSetOf<String>()

    private fun setPlaylistOwned(browseId: String, owned: Boolean) {
        _playlistOwned.value = _playlistOwned.value + (browseId to owned)
    }


    /**
     * Guards every account write. All of them are signed-in-only, and the UI
     * hides them for guests — this is the backstop for a session that expired
     * between the menu opening and the tap.
     */
    private fun requireSignIn(): Boolean = _signedIn.value

    /**
     * Whether the library needs re-fetching. Set by every write above and
     * acted on when the tab is next opened, for the same reason [homeStale]
     * exists: rearranging a page under whoever is reading it is worse than
     * showing it a moment out of date.
     */
    private var libraryStale = false

    /**
     * Explore/Library loads deferred behind Home at startup (and on
     * reconnect): both tabs used to fetch in the same breath as Home,
     * competing with the feed the listener is actually looking at for
     * the same Innertube client. They are scheduled a beat later and
     * flushed immediately when their tab is shown, so the deferral is
     * invisible unless the tab is opened inside the delay — in which
     * case the flush starts the load then, exactly as the old eager
     * load would have been still running. The timed fallback keeps
     * both tabs warm even if never opened.
     */
    private var deferredExploreJob: Job? = null
    private var deferredLibraryJob: Job? = null

    private fun scheduleDeferredExplore() {
        deferredExploreJob?.cancel()
        deferredExploreJob = guardedScope.launch {
            delay(DEFERRED_EXPLORE_DELAY_MS)
            deferredExploreJob = null
            loadExplore()
        }
    }

    private fun scheduleDeferredLibrary() {
        deferredLibraryJob?.cancel()
        deferredLibraryJob = guardedScope.launch {
            delay(DEFERRED_LIBRARY_DELAY_MS)
            deferredLibraryJob = null
            loadLibrary()
        }
    }

    /** Call when the explore tab becomes visible. */
    fun onExploreShown() {
        ensureExploreShelves()
        if (deferredExploreJob == null) return
        deferredExploreJob?.cancel()
        deferredExploreJob = null
        loadExplore()
    }

    /** Call when the library tab becomes visible. */
    fun onLibraryShown() {
        // A stale-marked library (a playlist edit landed since) or the
        // deferred first load forces the playlist refetch; a plain tab
        // return keeps the fresh list instead of re-asking YouTube.
        loadPlaylists(force = libraryStale || deferredLibraryJob != null)
        if (deferredLibraryJob != null) {
            // The deferred first load is the freshest answer available;
            // it supersedes any stale-refresh the tab was owed.
            deferredLibraryJob?.cancel()
            deferredLibraryJob = null
            libraryStale = false
            loadLibrary()
            return
        }
        if (!libraryStale) return
        libraryStale = false
        if (_library.value is UiState.Success) refresh(Feed.LIBRARY)
    }

    init {
        // Per-generator publish: re-inject as soon as any smart shelf
        // lands (favorite artists first, local-only), even if the
        // caller's 20s wrapper already fired.
        RecommendationEngine.onSmartShelvesUpdated = {
            guardedScope.launch(Dispatchers.Default) {
                refreshHomeWithRecents()
                scheduleHomeSnapshotSave()
            }
        }
        // Library listening snapshot + shelves load in parallel with
        // Home, so the Library head has real values on first frame
        // whenever the tab is first opened.
        com.music.bitchord.data.stats.ListeningStats.loadSnapshotAsync(getApplication())
        guardedScope.launch(Dispatchers.IO) {
            LibraryCache.loadAsync(getApplication(), snapshotIdentity())
                ?.takeIf { it.isNotEmpty() }
                ?.let { _librarySnapshotShelves.value = it }
        }
        guardedScope.launch(Dispatchers.IO) {
            // Publish the decoded snapshot immediately (seed first, so
            // smart shelves never vanish on the first feed publish);
            // favorite-artists generation continues behind it and
            // injects into its reserved skeleton slot in place.
            // Strict shelf ordering keeps every section in its final
            // position, so early publish cannot reorder the page.
            val identity = snapshotIdentity()
            smartShelvesRefreshStarted()
            try {
                val cached = kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                    HomeCache.loadAsync(getApplication(), identity)
                }?.filterValidDurationShelves().orEmpty()
                if (cached.isNotEmpty()) {
                    RecommendationEngine.seedSmartShelvesFromSnapshot(cached)
                    _home.update { state ->
                        val existing =
                            (state as? UiState.Success)?.data.orEmpty()
                        val merged = if (existing.isEmpty()) {
                            cached
                        } else {
                            mergeNonEmptyHomeShelves(cached, existing)
                        }
                        UiState.Success(injectSmartShelves(merged))
                    }
                }
                finishHomeInitialSeed()
                if (!RecommendationEngine.hasFavoriteArtistsShelf()) {
                    com.music.bitchord.data.stats.UserTasteEngine
                        .awaitProfileLoaded(1_500L)
                    kotlinx.coroutines.withTimeoutOrNull(2_500L) {
                        RecommendationEngine.generateTopArtistsShelf(
                            getApplication(),
                        )
                    }?.takeIf { it.items.isNotEmpty() }
                        ?.let { shelf ->
                            if (identity == snapshotIdentity()) {
                                RecommendationEngine.seedTopArtistsShelf(shelf)
                                refreshHomeWithRecents()
                                scheduleHomeSnapshotSave()
                            }
                        }
                }
            } finally {
                smartShelvesRefreshFinished()
                finishHomeInitialSeed()
                scheduleSmartAutoRetry(listenerKey())
                scheduleHubPreload()
            }
        }
        guardedScope.launch(Dispatchers.IO) {
            combine(
                _library,
                com.music.bitchord.data.spotify.LocalPlaylistStore.playlists,
            ) { libState, importedPlaylists ->
                val lib = (libState as? UiState.Success)?.data
                Triple(
                    lib?.likedSongs.orEmpty(),
                    lib?.librarySongs.orEmpty(),
                    importedPlaylists to lib?.shelves.orEmpty(),
                )
            }.distinctUntilChanged()
                .debounce(1_500L)
                .collect { (liked, libSongs, playlistsAndShelves) ->
                val (imported, shelves) = playlistsAndShelves
                if (liked.isNotEmpty() || libSongs.isNotEmpty() || imported.isNotEmpty() || shelves.isNotEmpty()) {
                    com.music.bitchord.data.stats.UserTasteEngine.ingestLibraryAnchors(
                        likedSongs = liked,
                        librarySongs = libSongs,
                        importedPlaylists = imported,
                        savedShelves = shelves,
                    )
                    homeInitialSeedSettled.await()
                    if (smartShelvesFreshEnough()) return@collect
                    smartShelvesRefreshStarted()
                    com.music.bitchord.playback.smart.RecommendationEngine.refreshSmartShelvesAsync(
                        context = getApplication(),
                    ) {
                        smartShelvesRefreshFinished()
                        _home.update { state ->
                            val current = (state as? UiState.Success)?.data.orEmpty()
                            if (current.isEmpty()) {
                                state
                            } else {
                                UiState.Success(injectSmartShelves(current))
                            }
                        }
                        scheduleHomeSnapshotSave()
                    }
                }
            }
        }
        searchPipelineJob = startSearchPipeline()
        suggestPipelineJob = startSuggestPipeline()
        typeaheadPipelineJob = startTypeaheadMediaPipeline()
        startTasteRefreshPipeline()
        // Offline Mode is a switch that can be thrown with a query already on
        // screen, and a connection can drop under one too. Either way the page
        // has to be re-answered by whichever half owns it now: the same words
        // find the device's copies offline, and YouTube's again online.
        guardedScope.launch {
            combine(AppSettings.offlineModeEnabled, AppSettings.internetAvailable) { manual, live ->
                manual || !live
            }
                .distinctUntilChanged()
                .drop(1)
                .collect { isOffline ->
                    val hadOfflineResults = _offlineSearch.value != null
                    _offlineSearch.value = null
                    if (isOffline) {
                        // Lyrics fetches are network work; embedded
                        // lyrics still load from the file itself.
                        lyricsJob?.cancel()
                        lyricsJob = null
                        manualLyricsJobs.values.forEach { it.cancel() }
                        manualLyricsJobs.clear()
                        _results.value = null
                        _addonResults.value = null
                        _suggestions.value = emptyList()
                        _typeaheadResults.value = emptyList()
                        deferredExploreJob?.cancel()
                        deferredExploreJob = null
                        deferredLibraryJob?.cancel()
                        deferredLibraryJob = null
                        loadOfflineHome()
                    } else {
                        com.music.bitchord.data.Http.evictIdleConnections()
                        // Debounce reconnect storms: fluctuating LTE used
                        // to re-run the full fan-out (and prune) on every
                        // flap. Only a connection still up after the
                        // quiet window reloads Home.
                        reconnectJob?.cancel()
                        reconnectJob = guardedScope.launch {
                            delay(1_500L)
                            if (!AppSettings.isOffline) loadHome()
                        }
                        scheduleDeferredExplore()
                        if (_signedIn.value) {
                            scheduleDeferredLibrary()
                            loadAccount()
                            loadPlaylists()
                        }
                    }
                    when {
                        // Re-running the visible search after an offline
                        // flip keeps its auth mode, like a filter tab;
                        // hardcoding anonymous here downgraded it again.
                        (hadOfflineResults || searchSubmitted) && _query.value.isNotBlank() ->
                            runSearch(
                                anonymous = searchAuthMode.forFilterChange(),
                                allowFreshCache = true,
                            )
                        _query.value.isNotBlank() -> suggestRequests.tryEmit(_query.value)
                    }
                }
        }
        if (AppSettings.isOffline) {
            loadOfflineHome()
        } else {
            loadHome()
            scheduleDeferredExplore()
            if (_signedIn.value) {
                scheduleDeferredLibrary()
                loadAccount()
                loadPlaylists()
            }
        }
        guardedScope.launch {
            // Every setting that changes what Local/Offline contains:
            // scan mode and folder exclusion/removal were missing, so
            // toggling `All audio folders` or removing a folder left
            // Library/Offline showing the old dataset.
            combine(
                AppSettings.localMusicFolders,
                AppSettings.localMusicFolderUri,
                AppSettings.localMusicCustomFolders,
                AppSettings.localMusicExcludedSongs,
                AppSettings.localMusicSelectedSongs,
                AppSettings.scanAllAudioFolders,
                AppSettings.localMusicExcludedFolders,
                AppSettings.removedAudioFolders,
            ) { _ -> Unit }
                .drop(1)
                .collect {
                    loadOfflineHome(force = true)
                    loadLibrary()
                    loadLibrarySongs()
                    if (_detailStack.value.any { page -> page.browseId == "local:all" }) {
                        reloadLocalDetail("local:all")
                    }
                }
        }
        guardedScope.launch {
            // drop(1): the current value is just the count so far, not a play.
            PlaybackTracker.registeredPlays.drop(1).collect { homeStale = true }
        }
        guardedScope.launch {
            // The local history is the shelf's first source: it exists for
            // guests, for local files, and updates the instant a play is
            // recorded instead of waiting for the network feed.
            com.music.bitchord.data.stats.RecentPlays.init(getApplication())
            // songs is a StateFlow: flowOn on it is a deprecated error and
            // would have no effect anyway, so the inject/dedupe work moves
            // to Default inside collect instead.
            com.music.bitchord.data.stats.RecentPlays.songs
                .collect { songs ->
                    if (songs.isNotEmpty()) {
                        withContext(Dispatchers.Default) { publishLocalRecents(songs) }
                    }
                }
        }
        guardedScope.launch(Dispatchers.IO) {
            // Last resort, only when there is no local or remote history to
            // show: recent device audio, newest first. Permission may be
            // missing, in which case this deliberately leaves the shelf alone.
            com.music.bitchord.data.stats.RecentPlays.init(getApplication())
            if (com.music.bitchord.data.stats.RecentPlays.songs.value.isNotEmpty()) return@launch
            val context = getApplication<android.app.Application>()
            if (!LocalMediaRepository.hasStoragePermission(context)) return@launch
            val local = LocalMediaRepository.getAllLocalSongsRaw(context)
                .sortedByDescending {
                    it.localDateAddedSeconds ?: it.localDateModifiedSeconds ?: 0L
                }
                .take(30)
            if (local.isNotEmpty()) {
                withContext(Dispatchers.Default) { publishMediaStoreRecents(local) }
            }
        }
        guardedScope.launch {
            BoundedContextRequests.snapshot.collect { snapshot ->
                snapshot?.let(::applyBoundedContextSnapshot)
            }
        }
        guardedScope.launch {
            AppSettings.filterNonMusicAudio.drop(1).collect {
                if (_detailStack.value.any { page -> page.browseId == "local:all" }) {
                    reloadLocalDetail("local:all")
                }
            }
        }
        guardedScope.launch {
            // Emptied from Settings while the folder sits open underneath.
            AudioCache.contentsChanged.drop(1).collect {
                if (_detailStack.value.any { page -> page.browseId == CACHE_FOLDER_BROWSE_ID }) {
                    reloadLocalDetail(CACHE_FOLDER_BROWSE_ID)
                }
            }
        }
        guardedScope.launch {
            AppSettings.webdavUrl.drop(1).collect {
                reloadRemoteDetail(com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID)
            }
        }
        guardedScope.launch {
            combine(
                AppSettings.smbHost,
                AppSettings.smbShare,
                AppSettings.smbBasePath,
                AppSettings.smbUsername,
                AppSettings.smbPassword,
            ) { fields -> fields.toList() }
                .drop(1)
                .debounce(300)
                .collect { reloadRemoteDetail(com.music.bitchord.data.smb.SmbConfig.BROWSE_ID) }
        }
    }

    /**
     * Re-scores the smart shelves after the listener likes, un-likes,
     * dislikes or skips — debounced, so a burst of taps coalesces into one
     * smooth background update instead of a refresh (and a feed reshuffle)
     * per tap. The shelves already on screen stay up throughout; the new
     * generation is injected over them when it lands, exactly as the
     * library collector's refresh does. A plain `collect`, not
     * `collectLatest`: a refresh already running finishes, and actions
     * taken during it queue exactly one more debounced pass.
     */
    private fun startTasteRefreshPipeline() {
        guardedScope.launch(Dispatchers.IO) {
            com.music.bitchord.data.stats.UserTasteEngine.tasteActionRevision
                .debouncedTasteActions()
                .collect {
                    smartShelvesRefreshStarted()
                    try {
                        // coalesce = false: the action that triggered this
                        // landed after any in-flight generation started
                        // reading the taste profile, so joining that run
                        // would drop the action's effect. It queues the
                        // engine's single follow-up instead.
                        HomeRefreshPolicy.timed(25_000L) {
                            RecommendationEngine.refreshSmartShelves(
                                getApplication(),
                                coalesce = false,
                            )
                        }
                    } finally {
                        smartShelvesRefreshFinished()
                    }
                    _home.update { state ->
                        val current = (state as? UiState.Success)?.data.orEmpty()
                        if (current.isEmpty()) {
                            state
                        } else {
                            UiState.Success(injectSmartShelves(current))
                        }
                    }
                    scheduleHomeSnapshotSave()
                }
        }
    }

    /**
     * Whether a play has been registered since the home feed was last fetched.
     *
     * The feed leads with listening history, so it's out of date the moment a
     * track starts — but re-fetching there would rearrange the page under
     * whoever is reading it, and the tab is usually in the background anyway.
     * It's re-fetched when the tab is next opened instead.
     */
    private var homeStale = false

    /** Call when the home tab becomes visible. */
    fun onHomeShown() {
        if (!homeStale) return
        homeStale = false
        // Returning after a play refreshes Recents/feed only: seed rotation
        // is reserved for an explicit pull-to-refresh, so a routine tab
        // return no longer costs a full regeneration.
        if (_home.value is UiState.Success) refresh(Feed.HOME, rotateSeeds = false)
    }

    /**
     * Explore opened: generate the full taste set lazily (Covers and
     * remixes is a FULL-scope shelf). The hub lane is deliberately not
     * triggered here any more: Recommended playlists and the other
     * hub playlist shelves live on the Playlists/Mix pages, which load
     * the hub lane on open (plus the silent preload), so opening
     * Explore no longer pays for ~40 playlist searches it never shows.
     */
    fun ensureExploreShelves() {
        if (AppSettings.isOffline) return
        guardedScope.launch(Dispatchers.IO) {
            smartShelvesRefreshStarted()
            try {
                HomeRefreshPolicy.timed(HomeRefreshPolicy.SMART_SHELF_TIMEOUT_MS) {
                    RecommendationEngine.refreshSmartShelves(
                        getApplication(),
                        scope = com.music.bitchord.playback.smart.SmartShelfScope.FULL,
                    )
                }
            } finally {
                smartShelvesRefreshFinished()
            }
            refreshHomeWithRecents()
            scheduleHomeSnapshotSave()
        }
    }

    /**
     * Playlists/Mixes hub opened (or its Retry tapped): hub lane only.
     * [silent] preloads run without the smart-loading flag, so Home
     * never shows skeletons for background hub work.
     */
    fun ensureHubShelves(force: Boolean = false, silent: Boolean = false) {
        if (AppSettings.isOffline) return
        guardedScope.launch(Dispatchers.IO) {
            if (!silent) smartShelvesRefreshStarted()
            try {
                RecommendationEngine.refreshHubShelves(getApplication(), force = force)
            } finally {
                if (!silent) smartShelvesRefreshFinished()
            }
            refreshHomeWithRecents()
            scheduleHomeSnapshotSave()
        }
    }

    /**
     * Pull-to-refresh on the Playlists/Mix hub: hub lane only,
     * forced, indicator bounded like Home. The hub used to reuse
     * the full Home refresh (feed + smart generation) with the
     * indicator hardcoded off, so a pull felt like a hang and
     * refreshed everything except what was on screen first.
     */
    fun refreshHub() {
        if (Feed.HOME in _refreshing.value) return
        if (AppSettings.isOffline) return
        guardedScope.launch {
            HomeRefreshPolicy.runRefreshingBounded(
                scope = guardedScope,
                setRefreshing = { active ->
                    _refreshing.value =
                        if (active) _refreshing.value + Feed.HOME
                        else _refreshing.value - Feed.HOME
                },
            ) {
                RecommendationEngine.refreshHubShelves(
                    getApplication(), force = true,
                )
                refreshHomeWithRecents()
                scheduleHomeSnapshotSave()
            }
        }
    }

    private var hubPreloadJob: Job? = null

    /**
     * Preloads the Playlists/Mix hub shortly after the snapshot seed,
     * so opening either page finds real shelves instead of starting
     * generation behind skeletons. Bounded and silent: one delayed
     * run, skipped offline and skipped when a fresh snapshot already
     * carries hub shelves; the hub lane itself is single-flight and
     * freshness-gated, and its searches share the global budget, so
     * it cannot compete with first paint or playback.
     */
    private fun scheduleHubPreload() {
        if (hubPreloadJob?.isActive == true) return
        hubPreloadJob = guardedScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(2_500L)
            if (AppSettings.isOffline) return@launch
            if (HomeCache.isSnapshotFresh(HOME_FRESH_SNAPSHOT_MS) &&
                RecommendationEngine.hasHubShelves()
            ) {
                return@launch
            }
            ensureHubShelves(silent = true)
        }
    }

    private fun loadAccount() {
        val identity = listenerKey()
        guardedScope.launch {
            val account = YtMusicRepository.account().getOrNull()
            if (identity != listenerKey()) return@launch
            _account.value = account
            // A channel picked in the in-app browser arrives as ids and nothing
            // else — the page's `ytcfg` never says what the channel is called.
            // The account menu, asked *as* that channel, answers with its name,
            // which is what the settings row needs to show.
            if (account != null && _selectedChannelKey.value != null) {
                _selectedChannelName.value = account.name
                val accountId = _activeAccountId.value
                val profileId = _activeProfileId.value
                val session = accountId?.let { id -> authStore.sessions.firstOrNull { it.accountId == id } }
                val updated = session?.let { saved -> saved.copy(
                    name = account.name, email = account.email,
                    profiles = saved.profiles.map { profile ->
                        if (profile.profileId == profileId) profile.copy(
                            name = account.name, handle = account.email, avatar = account.thumbnailUrl,
                        ) else profile
                    },
                ) }
                if (updated != null) {
                    authStore.upsertSession(updated, activate = false)
                    _googleAccounts.value = authStore.sessions
                }
            }
        }
    }

    /**
     * A feed that can be pulled down to refresh. Tracked per feed rather than
     * as one flag: a pull on Library while Home is still refreshing in the
     * background shouldn't leave the wrong tab showing a loader.
     */
    enum class Feed { HOME, EXPLORE, LIBRARY }

    private val _refreshing = MutableStateFlow(emptySet<Feed>())
    val refreshing: StateFlow<Set<Feed>> = _refreshing.asStateFlow()

    /**
     * Re-fetches [feed] in place. Unlike the `load*` entry points this leaves
     * the current content on screen rather than dropping back to the loading
     * state — a refresh that swapped the page for a spinner would be a worse
     * experience than the stale content it replaces.
     */
    fun refresh(feed: Feed, rotateSeeds: Boolean = true) {
        if (feed in _refreshing.value) return
        if (AppSettings.isOffline) {
            if (feed == Feed.HOME) {
                loadOfflineHome(force = true)
            }
            return
        }
        if (feed == Feed.LIBRARY && !_signedIn.value) return
        val identity = listenerKey()
        guardedScope.launch {
            // finally-reset: an exception/cancellation must never leave the
            // indicator spinning — the guard above would then block every
            // future refresh for the rest of the session.
            // Indicator hard-bounded: legs publish progressively
            // and keep running past the budget, but a leg stuck in
            // blocking IO must not hold the spinner at the top.
            HomeRefreshPolicy.runRefreshingBounded(
                scope = guardedScope,
                setRefreshing = { active ->
                    _refreshing.value =
                        if (active) _refreshing.value + feed else _refreshing.value - feed
                },
            ) {
                when (feed) {
                    Feed.HOME -> refreshHome(identity, rotateSeeds = rotateSeeds)
                    Feed.EXPLORE -> fetchExplore()
                    Feed.LIBRARY -> fetchLibrary(identity)
                }
            }
        }
    }

    fun loadExplore() {
        deferredExploreJob?.cancel()
        deferredExploreJob = null
        if (AppSettings.isOffline) {
            _explore.value = UiState.Error(text(R.string.offline_mode))
            return
        }
        _explore.value = UiState.Loading
        guardedScope.launch { fetchExplore() }
    }

    private suspend fun fetchExplore() {
        val generation = exploreGeneration.incrementAndGet()
        if (AppSettings.isOffline) {
            _explore.value = UiState.Error(text(R.string.offline_mode))
            return
        }
        val state = YtMusicRepository.moodAndGenres().fold(
            onSuccess = { sections ->
                if (sections.isEmpty()) {
                    UiState.Error(text(R.string.nothing_to_explore))
                } else {
                    UiState.Success(sections)
                }
            },
            onFailure = { UiState.Error(it.friendly()) },
        )
        if (generation != exploreGeneration.get()) return
        _explore.value = state
        (state as? UiState.Success)?.data?.let { loadMoodGenreArtwork(it, generation) }
    }

    /**
     * Category buttons do not carry thumbnails themselves. Resolve a small
     * number at a time from the shelves they open, so the grid gains real art
     * without saturating the browse client or delaying the category list.
     */
    private fun loadMoodGenreArtwork(sections: List<MoodGenreSection>, generation: Long) {
        guardedScope.launch {
            val limiter = Semaphore(4)
            coroutineScope {
                sections.flatMap(MoodGenreSection::items).forEach { item ->
                    launch {
                        val artwork = limiter.withPermit {
                            val shelves = YtMusicRepository
                                .moodGenreShelves(item.browseId, item.params)
                                .getOrNull()
                                .orEmpty()
                            // The cover is part of the card's promise:
                            // only a row matching the category may lend
                            // its artwork, never the first row whatever
                            // it is. No matching row, no cover.
                            ExploreCategoryFilter.coverUrl(item.title, shelves)
                        } ?: return@launch
                        if (generation != exploreGeneration.get()) return@launch
                        val current = (_explore.value as? UiState.Success)?.data ?: return@launch
                        _explore.value = UiState.Success(current.map { section ->
                            section.copy(items = section.items.map { currentItem ->
                                if (currentItem.browseId == item.browseId && currentItem.params == item.params) {
                                    currentItem.copy(thumbnailUrl = artwork)
                                } else {
                                    currentItem
                                }
                            })
                        })
                    }
                }
            }
        }
    }

    fun openMoodGenre(item: MoodGenre) {
        val generation = moodGenreGeneration.incrementAndGet()
        _selectedMoodGenre.value = item
        _moodGenreShelves.value = UiState.Loading
        guardedScope.launch {
            try {
                val shelves = exploreCategoryShelves(item)
                    .filterValidDurationShelves()
                if (generation != moodGenreGeneration.get()) return@launch
                _moodGenreShelves.value = if (shelves.isEmpty()) {
                    UiState.Error(text(R.string.nothing_to_explore))
                } else {
                    UiState.Success(shelves)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (generation == moodGenreGeneration.get()) {
                    _moodGenreShelves.value = UiState.Error(e.friendly())
                }
            }
        }
    }

    /**
     * Shelves behind one Explore card, filtered to the card's promise
     * by [ExploreCategoryFilter]. Bengali/Hindi are built from
     * language-specific searches (the browse page for those cards is
     * the polluted one); every other card starts from its own browse
     * page and widens with category-specific searches only when the
     * filtered page is thin. A thin card shows fewer songs; it is
     * never backfilled with mismatched tracks.
     */
    private suspend fun exploreCategoryShelves(item: MoodGenre): List<HomeShelf> {
        val isBn = java.util.Locale.getDefault().language == "bn"
        return when {
            LanguageTrackFilter.isBengaliCategory(item.title) ->
                bengaliCategoryShelves(isBn)
            LanguageTrackFilter.isHindiCategory(item.title) ->
                hindiCategoryShelves(isBn)
            else -> {
                val primary = runCatching {
                    YtMusicRepository.moodGenreShelves(item.browseId, item.params)
                        .getOrNull()
                }.getOrNull()
                    ?.let { ExploreCategoryFilter.filterShelves(item.title, it) }
                    .orEmpty()
                if (primary.sumOf { it.items.size } >= EXPLORE_CATEGORY_MIN_ITEMS) {
                    primary
                } else {
                    dedupeExploreShelves(primary + fallbackCategoryShelves(item))
                }
            }
        }
    }

    private suspend fun bengaliCategoryShelves(isBn: Boolean): List<HomeShelf> {
        // Each leg's label names its own query. The old mapping was
        // rotated: the band/indie query fed the Rabindra shelf and the
        // Rabindra query fed a "Featured Bangla Playlists" shelf of
        // songs, so the page broke its own labels.
        val legs = listOf(
            Triple(
                "বাংলা গান Bangla New Hit Songs",
                if (isBn) "সেরা বাংলা গান" else "Top Bangla Songs & Essentials",
                if (isBn) "জনপ্রিয় গান ও চার্ট টপার" else "Popular tracks & essentials",
            ),
            Triple(
                "Kolkata Bangla Movie & Modern Songs SVF",
                if (isBn) "বাংলা আধুনিক ও সিনেমার গান" else "Bengali Modern & Movie Songs",
                if (isBn) "অনুপম রায়, অরিজিৎ সিং ও এসভিএফ" else "Anupam Roy, Arijit Singh Bangla & SVF",
            ),
            Triple(
                "Bangladesh Band & Indie Bangla Songs",
                if (isBn) "বাংলা ব্যান্ড ও ইন্ডি" else "Bangla Band & Indie",
                if (isBn) "ফসিলস, ওয়ারফেজ ও আর্টসেল" else "Fossils, Warfaze, Artcell & more",
            ),
            Triple(
                "রবীন্দ্রসংগীত Rabindra Sangeet Bangla",
                if (isBn) "রবীন্দ্র সংগীত ও চিরসবুজ গান" else "Rabindra Sangeet & Bengali Classics",
                if (isBn) "শান্ত সুর ও শাস্ত্রীয় ধারা" else "Soulful & classical heritage",
            ),
        )
        return languageCategoryShelves("Bengali", legs)
    }

    private suspend fun hindiCategoryShelves(isBn: Boolean): List<HomeShelf> {
        val legs = listOf(
            Triple(
                "Bollywood Hindi Top Hit Songs",
                if (isBn) "বলিউড ব্লকবাস্টার হিট" else "Bollywood Blockbuster Hits",
                if (isBn) "শীর্ষ জনপ্রিয় হিন্দি গান" else "Chartbusters & essentials",
            ),
            Triple(
                "Hindi Romantic Songs Arijit Shreya",
                if (isBn) "রোমান্টিক হিন্দি মেলোডি" else "Romantic Hindi Melodies",
                if (isBn) "অরিজিৎ সিং ও শ্রেয়া ঘোষাল" else "Love ballads & duets",
            ),
            Triple(
                "Hindi Pop Indie Melodies",
                if (isBn) "হিন্দি পপ ও ইন্ডি ভাইব" else "Hindi Pop & Indie Hits",
                if (isBn) "আধুনিক রিফ্রেশিং সুর" else "Refreshing indie sounds",
            ),
        )
        val (songShelves, playlistRows) = coroutineScope {
            val shelvesDef = async { languageCategoryShelves("Hindi", legs) }
            val playlistsDef = async {
                searchExploreItems(
                    "Bollywood Hindi Playlist Hits",
                    SearchFilter.PLAYLISTS,
                )
            }
            shelvesDef.await() to playlistsDef.await()
        }
        val shelves = songShelves.toMutableList()
        val playlists = playlistRows.filter {
            ExploreCategoryFilter.matches("Hindi", it.title, it.subtitle, provenance = true)
        }
        if (playlists.isNotEmpty()) {
            shelves += HomeShelf(
                title = if (isBn) "বাছাইকৃত হিন্দি প্লেলিস্ট" else "Featured Hindi Playlists",
                subtitle = if (isBn) "হিট কালেকশন ও মিক্স" else "Curated collections & mixes",
                items = playlists,
            )
        }
        return dedupeExploreShelves(shelves)
    }

    /** Parallel language-search legs, each filtered to the language. */
    private suspend fun languageCategoryShelves(
        categoryTitle: String,
        legs: List<Triple<String, String, String>>,
    ): List<HomeShelf> {
        val results = coroutineScope {
            legs.map { (query, _, _) ->
                async { searchExploreItems(query, SearchFilter.SONGS) }
            }.map { it.await() }
        }
        val shelves = legs.zip(results).mapNotNull { (leg, rows) ->
            val items = rows.filter {
                ExploreCategoryFilter.matches(
                    categoryTitle, it.title, it.subtitle, provenance = true,
                )
            }
            if (items.isEmpty()) {
                null
            } else {
                HomeShelf(title = leg.second, subtitle = leg.third, items = items)
            }
        }
        return dedupeExploreShelves(shelves)
    }

    /**
     * Category-specific searches used to widen a thin category page.
     * Every leg is filtered to the category on provenance; the second
     * song query runs only when the first left the card thin.
     */
    private suspend fun fallbackCategoryShelves(item: MoodGenre): List<HomeShelf> {
        val queries = ExploreCategoryFilter.fallbackSongQueries(item.title)
        val (songs, playlists, albums) = coroutineScope {
            val songsDef = async {
                searchExploreItems(queries.first(), SearchFilter.SONGS)
            }
            val playlistsDef = async {
                searchExploreItems("${item.title} playlist", SearchFilter.PLAYLISTS)
            }
            val albumsDef = async {
                searchExploreItems(item.title, SearchFilter.ALBUMS)
            }
            Triple(songsDef.await(), playlistsDef.await(), albumsDef.await())
        }
        fun matching(rows: List<ShelfItem>): List<ShelfItem> = rows.filter {
            ExploreCategoryFilter.matches(item.title, it.title, it.subtitle, provenance = true)
        }
        var songItems = matching(songs)
        if (songItems.size < 3 && queries.size > 1) {
            val widened = matching(searchExploreItems(queries[1], SearchFilter.SONGS))
            val seen = songItems.mapTo(HashSet()) { exploreItemIdentity(it) }
            songItems = songItems + widened.filter { seen.add(exploreItemIdentity(it)) }
        }
        return buildList {
            if (songItems.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Top ${item.title} Songs",
                        subtitle = "Popular tracks & essentials",
                        items = songItems,
                    ),
                )
            }
            val playlistItems = matching(playlists)
            if (playlistItems.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Featured ${item.title} Playlists",
                        subtitle = "Curated collections & mixes",
                        items = playlistItems,
                    ),
                )
            }
            val albumItems = matching(albums)
            if (albumItems.isNotEmpty()) {
                add(
                    HomeShelf(
                        title = "Popular ${item.title} Releases",
                        subtitle = "Albums, EPs & Singles",
                        items = albumItems,
                    ),
                )
            }
        }
    }

    private suspend fun searchExploreItems(
        query: String,
        filter: SearchFilter,
    ): List<ShelfItem> = runCatching {
        YtMusicRepository.searchPage(query, filter).getOrNull()?.rows.orEmpty()
    }.getOrDefault(emptyList()).mapNotNull { row ->
        when (row) {
            is SearchResult.Track -> ShelfItem(
                row.song.title, row.song.artist, row.song.thumbnailUrl,
                row.song.videoId, null,
            )
            is SearchResult.TopTrack -> ShelfItem(
                row.song.title, row.song.artist, row.song.thumbnailUrl,
                row.song.videoId, null,
            )
            is SearchResult.Browse -> ShelfItem(
                row.item.title, row.item.subtitle, row.item.thumbnailUrl,
                null, row.item.browseId, type = row.item.type,
            )
        }
    }

    private fun exploreItemIdentity(item: ShelfItem): String =
        item.videoId ?: item.browseId
            ?: "${item.title.lowercase()}|${item.subtitle.lowercase()}"

    /**
     * One row, one place on the category page: the same track returned
     * by two legs keeps its first shelf. Identity is the video/browse
     * id, so distinct songs that merely share a title (common in the
     * Bangla catalogue) never collapse into each other.
     */
    private fun dedupeExploreShelves(shelves: List<HomeShelf>): List<HomeShelf> {
        val seen = HashSet<String>()
        return shelves.mapNotNull { shelf ->
            val items = shelf.items.filter { seen.add(exploreItemIdentity(it)) }
            if (items.isEmpty()) null else shelf.copy(items = items)
        }
    }

    fun closeMoodGenre(): Boolean {
        if (_selectedMoodGenre.value == null) return false
        // Invalidate any in-flight page load so its late result cannot
        // land under the next card opened.
        moodGenreGeneration.incrementAndGet()
        _selectedMoodGenre.value = null
        return true
    }

    /** Tapping a tab should leave any pushed page behind. */
    fun clearDetail() {
        if (_detailStack.value.isNotEmpty()) _detailStack.value = emptyList()
    }

    fun loadHome(forceRefresh: Boolean = false) {
        if (AppSettings.isOffline) {
            loadOfflineHome()
            return
        }
        val identity = listenerKey()
        val hasCachedHome = (_home.value as? UiState.Success)?.data?.isNotEmpty() == true
        // Freshness gate: a snapshot saved moments ago plus shelves on
        // screen does not need the full fan-out again (cold start,
        // reconnect flap and tab return all used to re-run it).
        if (!forceRefresh && hasCachedHome && smartShelvesFreshEnough()) {
            return
        }
        // Cancel the superseded load: its legs kept competing for the
        // same struggling link and claiming shelf titles.
        homeLoadJob?.cancel()
        val generation = homeLoadGeneration.incrementAndGet()
        // Cached shelves render immediately and stay on screen while fresh
        // legs land; only a cold start with nothing cached shows Loading.
        if (!hasCachedHome) {
            _home.value = UiState.Loading
        }
        homeContinuation = null
        homeSeenTitles.clear()
        _homeLoadingMore.value = false
        _homeRecentlyPlayedLoading.value = _signedIn.value && !hasCachedHome
        _homePendingShelves.value = 1 + YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.size +
            if (_signedIn.value) 1 else 0
        homeLoadJob = guardedScope.launch(Dispatchers.IO) {
            // Titles this generation actually produced, for the stale prune
            // at the end: a shelf absent from a completed generation is
            // dropped instead of being retained forever.
            val generationTitles = java.util.Collections.synchronizedSet(HashSet<String>())
            var homeSucceeded = false
            // Per-leg outcome: a supplement that timed out/failed is not
            // "legitimately absent", and its snapshot shelf must not be
            // pruned. Prune only when every leg actually answered.
            val supplementLegsAnswered = java.util.concurrent.atomic.AtomicInteger(0)
            val supplementLegCount = YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.size
            try {
                supervisorScope {
                    // Every leg in parallel, each with a strict 6s budget: a
                    // stalled supplement or smart-shelf search can no longer
                    // hold the whole feed (or the spinner) hostage.
                    val homeDeferred = async {
                        HomeRefreshPolicy.timed { YtMusicRepository.home() }
                    }
                    val recentDeferred = if (_signedIn.value) {
                        async {
                            HomeRefreshPolicy.timed { YtMusicRepository.homeRecentlyPlayed() }
                        }
                    } else {
                        null
                    }
                    val supplementDeferreds =
                        YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.map { browseId ->
                            async {
                                HomeRefreshPolicy.timed {
                                    YtMusicRepository.homeSupplement(browseId)
                                }
                            }
                        }
                    // Smart shelves refresh off the publish path and
                    // re-inject when they land. Detached from this
                    // supervisorScope so the finally below (prune +
                    // snapshot save) is not gated on up to 20s of
                    // smart generation.
                    guardedScope.launch(Dispatchers.IO) {
                        // Decide after snapshot decode+seed, not racing it:
                        // cold start gate could never pass before.
                        homeInitialSeedSettled.await()
                        if (!forceRefresh && smartShelvesFreshEnough()) {
                            return@launch
                        }
                        smartShelvesRefreshStarted()
                        try {
                            HomeRefreshPolicy.timed(HomeRefreshPolicy.SMART_SHELF_TIMEOUT_MS) {
                                RecommendationEngine.refreshSmartShelves(getApplication())
                            }
                        } finally {
                            smartShelvesRefreshFinished()
                        }
                        if (isCurrentHomeLoad(identity, generation)) {
                            refreshHomeWithRecents()
                            scheduleHomeSnapshotSave()
                        }
                        scheduleSmartAutoRetry(identity)
                    }

                    // Recents/supplement collectors are created BEFORE
                    // the base feed is awaited: legs already run in
                    // parallel, and an arrived supplement must publish
                    // progressively instead of sitting unpublished
                    // behind a slow (up to 6s) base feed.
                    if (recentDeferred != null) launch {
                        val recentShelf = recentDeferred.await()?.getOrNull()
                        if (isCurrentHomeLoad(identity, generation)) {
                            _homeRecentlyPlayedLoading.value = false
                            if (recentShelf != null && recentShelf.items.isNotEmpty()) {
                                generationTitles.add(RECENTS_KEY)
                                publishMergedHomeShelves(listOf(recentShelf))
                            }
                        }
                        homeShelfRequestSettled(identity, generation)
                    }
                    supplementDeferreds.forEach { deferred ->
                        launch {
                            val result = deferred.await()
                            if (result?.isSuccess == true) {
                                supplementLegsAnswered.incrementAndGet()
                            }
                            // Generation check BEFORE claiming titles: a
                            // stale load used to claim titles and block
                            // the new load's same-title shelf.
                            if (isCurrentHomeLoad(identity, generation)) {
                                val shelves = result?.getOrNull().orEmpty()
                                    .filterValidDurationShelves()
                                    .filter { homeSeenTitles.add(titleKey(it.title)) }
                                if (shelves.isNotEmpty()) {
                                    shelves.forEach {
                                        generationTitles.add(titleKey(it.title))
                                    }
                                    publishMergedHomeShelves(shelves)
                                }
                            }
                            homeShelfRequestSettled(identity, generation)
                        }
                    }

                    // Publish the base feed as soon as it lands.
                    val homeResult = homeDeferred.await()
                    if (!isCurrentHomeLoad(identity, generation)) {
                        homeShelfRequestSettled(identity, generation)
                        return@supervisorScope
                    }
                    if (homeResult == null) {
                        if (_home.value !is UiState.Success) {
                            _home.value = UiState.Error("Home timed out. Pull to retry.")
                        }
                    } else {
                        homeResult.onSuccess { feed ->
                            homeContinuation = feed.continuation
                            val baseShelves = feed.shelves.filterValidDurationShelves()
                                .withoutRepeatsOf(emptyList())
                                .filter { homeSeenTitles.add(titleKey(it.title)) }
                            if (baseShelves.isEmpty()) {
                                if (_home.value !is UiState.Success) {
                                    _home.value =
                                        UiState.Error("No valid Home sections were returned.")
                                }
                                return@onSuccess
                            }
                            // Only a non-empty base counts as success:
                            // an empty base used to prune everything.
                            homeSucceeded = true
                            baseShelves.forEach {
                                generationTitles.add(titleKey(it.title))
                            }
                            publishMergedHomeShelves(
                                baseShelves.filterNot {
                                    it.title.equals(RECENTS_TITLE, ignoreCase = true)
                                },
                            )
                        }.onFailure { failure ->
                            if (_home.value !is UiState.Success) {
                                _home.value = UiState.Error(failure.friendly())
                            }
                        }
                    }
                    homeShelfRequestSettled(identity, generation)
                }
            } finally {
                if (isCurrentHomeLoad(identity, generation)) {
                    _homeRecentlyPlayedLoading.value = false
                    _homePendingShelves.value = 0
                    if (homeSucceeded &&
                        supplementLegsAnswered.get() >= supplementLegCount
                    ) {
                        pruneStaleHomeShelves(generationTitles)
                    }
                    // Scheduled (smart-pending-aware) save, never a direct
                    // save of a possibly pruned/smart-pending state.
                    if (homeSucceeded) scheduleHomeSnapshotSave()
                }
            }
        }
    }

    /** Merges [updates] into the current Home shelves and re-injects smart/Recents. */
    private fun publishMergedHomeShelves(updates: List<HomeShelf>) {
        if (updates.isEmpty()) return
        if (!homeInitialSeedDone &&
            (_home.value as? UiState.Success)?.data.isNullOrEmpty()
        ) {
            // Buffer behind the first-frame seed; flushed as one
            // publish by finishHomeInitialSeed.
            synchronized(homeInitialSeedBuffer) {
                if (!homeInitialSeedDone) {
                    homeInitialSeedBuffer += updates
                    return
                }
            }
        }
        var changed = false
        _home.update { state ->
            val existing = (state as? UiState.Success)?.data.orEmpty()
            val merged = mergeNonEmptyHomeShelves(existing, updates)
            val withSmart = injectSmartShelves(merged)
            if (withSmart.isEmpty() || withSmart == existing) {
                state
            } else {
                changed = true
                UiState.Success(withSmart)
            }
        }
        if (changed) scheduleHomeSnapshotSave()
    }

    /**
     * Drops feed shelves a completed generation did not produce. History and
     * generated smart shelves are exempt (they are re-injected from their own
     * sources); everything else that vanished from the feed vanishes here,
     * instead of being retained in its old position forever.
     */
    private fun pruneStaleHomeShelves(generationTitles: Set<String>) {
        val current = (_home.value as? UiState.Success)?.data ?: return
        val smartTitles = RecommendationEngine.getSmartShelves()
            .mapTo(HashSet()) { titleKey(it.title) }
        val kept = current.filter { shelf ->
            HomeShelfPrunePolicy.keep(
                shelf = shelf,
                generationTitles = generationTitles,
                smartTitles = smartTitles,
                recentsKey = RECENTS_KEY,
                listenAgainKey = titleKey(LISTEN_AGAIN_TITLE),
                isTimeOfDay = RecommendationEngine.isTimeOfDayTitle(shelf.title),
                isPopulation = RecommendationEngine.isHomePopulationShelf(shelf.title),
            )
        }
        if (kept.size != current.size && kept.isNotEmpty()) {
            _home.update { state ->
                val latest = (state as? UiState.Success)?.data.orEmpty()
                val stillKept = latest.filter { it in kept || it.isGeneratedHomeShelf }
                if (stillKept.isEmpty()) {
                    state
                } else {
                    UiState.Success(injectSmartShelves(stillKept))
                }
            }
        }
    }

    private fun mergeNonEmptyHomeShelves(
        current: List<HomeShelf>,
        refreshed: List<HomeShelf>,
    ): List<HomeShelf> {
        val incoming = refreshed
            .filterValidDurationShelves()
            .associateByTo(LinkedHashMap()) { titleKey(it.title) }
        val merged = current.map { existing ->
            incoming.remove(titleKey(existing.title)) ?: existing
        }.toMutableList()
        merged += incoming.values
        return merged
    }

    /**
     * One of the parallel first-page requests has finished. Ignored once a newer
     * load has taken over, which has already reset the count for its own fan-out.
     */
    private fun homeShelfRequestSettled(identity: String?, generation: Long) {
        if (!isCurrentHomeLoad(identity, generation)) return
        _homePendingShelves.update { (it - 1).coerceAtLeast(0) }
    }

    private fun isCurrentHomeLoad(identity: String?, generation: Long) =
        identity == listenerKey() && generation == homeLoadGeneration.get()

    private fun List<Song>.filterValidDuration(): List<Song> =
        filter { SongContentFilter.isAllowed(it) }

    private fun List<HomeShelf>.filterValidDurationShelves(): List<HomeShelf> =
        mapNotNull { shelf ->
            val filtered = shelf.items.filter { SongContentFilter.isAllowed(it) }
            if (filtered.isEmpty()) null else shelf.copy(items = filtered)
        }

    private fun List<SearchResult>.filterValidDurationResults(): List<SearchResult> =
        filter { row ->
            when (row) {
                is SearchResult.TopTrack -> SongContentFilter.isAllowed(row.song)
                is SearchResult.Track -> SongContentFilter.isAllowed(row.song)
                is SearchResult.Browse -> SongContentFilter.isAllowed(row.item)
            }
        }

    suspend fun resolveSmartCollection(browseId: String): Pair<String, List<Song>> {
        return com.music.bitchord.playback.smart.RecommendationEngine.resolveSmartCollection(browseId)
    }

    suspend fun getInstantMixQueue(): List<Song> {
        return com.music.bitchord.playback.smart.RecommendationEngine.getInstantMixTracks(getApplication())
            .filterValidDuration()
    }

    /**
     * Rebuilds a home feed with the best available Recents shelf. Priority is
     * local history, then the account's history, then the device-music
     * fallback — so a guest or an offline listener still sees what they played,
     * and a signed-in listener is never shown unrelated device audio while
     * YouTube history exists.
     */
    private fun injectSmartShelves(shelves: List<HomeShelf>): List<HomeShelf> {
        val smartShelves = com.music.bitchord.playback.smart.RecommendationEngine.getSmartShelves()
        val combined = mutableListOf<HomeShelf>()
        val seenTitles = HashSet<String>()
        val remoteRecents = shelves.firstOrNull { it.title.equals(RECENTS_TITLE, ignoreCase = true) }
        val recents = localRecentsShelf?.takeIf { it.items.isNotEmpty() }
            ?: remoteRecents
            ?: mediaStoreRecentsShelf?.takeIf { it.items.isNotEmpty() }
        if (recents != null) {
            seenTitles.add(RECENTS_KEY)
            combined.add(recents)
        }
        // Generated population shelves are merged with their feed counterparts before
        // filtering, so the feed remains a fallback rather than replacing personalization.
        for (smartShelf in smartShelves) {
            if (smartShelf.title.equals(RECENTS_TITLE, ignoreCase = true)) continue
            val shelfKey = titleKey(smartShelf.title)
            val remoteFallback = if (
                com.music.bitchord.playback.smart.RecommendationEngine.isHomePopulationShelf(smartShelf.title)
            ) {
                shelves.firstOrNull {
                    com.music.bitchord.playback.smart.RecommendationEngine.homePopulationShelfKey(it.title) ==
                        com.music.bitchord.playback.smart.RecommendationEngine.homePopulationShelfKey(smartShelf.title)
                }
            } else {
                null
            }
            val shelf = if (remoteFallback != null) {
                smartShelf.copy(
                    items = (smartShelf.items + remoteFallback.items).distinctBy { item ->
                        item.videoId?.takeIf { it.isNotBlank() }?.let { "video:$it" }
                            ?: item.browseId?.takeIf { it.isNotBlank() }?.let { "browse:$it" }
                            ?: "title:${titleKey(item.title)}|${item.subtitle.trim().lowercase(Locale.ROOT)}"
                    },
                )
            } else {
                smartShelf
            }
            if (seenTitles.add(shelfKey)) {
                combined.add(shelf)
                remoteFallback?.let { seenTitles.add(titleKey(it.title)) }
            }
        }
        for (shelf in shelves) {
            if (!shelf.title.equals(RECENTS_TITLE, ignoreCase = true) &&
                seenTitles.add(titleKey(shelf.title))
            ) {
                combined.add(shelf)
            }
        }
        val ordered = com.music.bitchord.ui.screens.orderHomeShelvesStrictly(
            combined.filterValidDurationShelves(),
            showTimeOfDayMixes = AppSettings.showTimeOfDayMixes.value,
        )
        val deduplicated = com.music.bitchord.playback.smart.RecommendationEngine.deduplicateAndFilterHomeShelves(ordered)
        return padListenAgain(deduplicated)
    }

    private fun publishLocalRecents(songs: List<Song>) {
        val previous = localRecentsShelf?.items.orEmpty().map { item ->
            Song(
                videoId = item.videoId.orEmpty(),
                title = item.title,
                artist = item.subtitle,
                thumbnailUrl = item.thumbnailUrl,
                durationText = item.durationText,
                localUri = item.localUri,
                localPath = item.localPath,
            )
        }
        val shelf = recentsShelf(songs + previous) ?: return
        localRecentsShelf = shelf
        refreshHomeWithRecents()
    }

    private fun publishMediaStoreRecents(songs: List<Song>) {
        val shelf = recentsShelf(songs) ?: return
        mediaStoreRecentsShelf = shelf
        refreshHomeWithRecents()
    }

    private fun refreshHomeWithRecents() {
        _home.update { state ->
            val current = (state as? UiState.Success)?.data.orEmpty()
            if (current.isEmpty()) {
                state
            } else {
                val injected = injectSmartShelves(current)
                if (injected == current) state else UiState.Success(injected)
            }
        }
    }

    private fun recentsShelf(songs: List<Song>): HomeShelf? {
        // Deduplicated by canonical id first, then by normalized title +
        // primary artist: the same recording arrives under a video id from the
        // feed and under a local URI from disk, and Recents must show it once.
        val seen = HashSet<String>()
        val items = songs.asSequence()
            .filter { it.videoId.isNotBlank() || it.title.isNotBlank() }
            .filter { seen.add(recentsKey(it)) }
            .take(RECENTS_LIMIT)
            .map { song ->
                ShelfItem(
                    title = song.title,
                    subtitle = song.artist,
                    thumbnailUrl = song.thumbnailUrl,
                    // Never blank: a local/downloaded row's file identity
                    // stands in for a catalogue id, or dedupe drops the row.
                    videoId = song.videoId.ifBlank { song.localUri ?: song.localPath ?: "" },
                    browseId = null,
                    durationText = song.durationText,
                    localUri = song.localUri,
                    localPath = song.localPath,
                )
            }
            .toList()
        if (items.isEmpty()) return null
        return HomeShelf(title = RECENTS_TITLE, items = items)
    }

    /**
     * Identity for one Recents row. A catalogue id is authoritative; a local
     * file falls back to the same normalized title + primary artist signature
     * the taste engine uses, so it collapses with its catalogue twin.
     */
    private fun recentsKey(song: Song): String {
        val id = song.videoId.trim()
        if (id.isNotBlank() && !id.startsWith("local:")) return "id:$id"
        return "sig:" + com.music.bitchord.data.stats.UserTasteEngine.trackSignature(song.title, song.artist)
    }

    /**
     * Tops "Listen again" up to [LISTEN_AGAIN_LIMIT] from the device's own
     * most-played history.
     *
     * YouTube's shelf is ranked by frequency rather than recency and is often
     * only half a page; without this the grid was capped at whatever the feed
     * returned. Rows already on another shelf are skipped so the pad cannot
     * re-introduce the cross-shelf duplicates the dedupe pass just removed.
     */
    private fun padListenAgain(shelves: List<HomeShelf>): List<HomeShelf> {
        val index = shelves.indexOfFirst { it.title.trim().equals(LISTEN_AGAIN_TITLE, ignoreCase = true) }
        val base = shelves.getOrNull(index)
        val items = base?.items.orEmpty().toMutableList()
        if (items.size >= LISTEN_AGAIN_LIMIT) {
            return if (index >= 0) {
                shelves.toMutableList().also { it[index] = base!!.copy(items = items.take(LISTEN_AGAIN_LIMIT)) }
            } else {
                shelves
            }
        }

        val used = HashSet<String>()
        shelves.forEach { shelf ->
            if (shelf === base) return@forEach
            shelf.items.forEach { item ->
                item.videoId?.takeIf { it.isNotBlank() }?.let(used::add)
                (item.localUri ?: item.localPath)?.let(used::add)
            }
        }
        items.forEach { item ->
            item.videoId?.takeIf { it.isNotBlank() }?.let(used::add)
            (item.localUri ?: item.localPath)?.let(used::add)
        }

        val frequent = runCatching {
            com.music.bitchord.data.stats.RecentPlays.frequentSongs(LISTEN_AGAIN_LIMIT * 3)
        }.getOrDefault(emptyList())
        for (song in frequent) {
            if (items.size >= LISTEN_AGAIN_LIMIT) break
            val key = song.videoId.takeIf { it.isNotBlank() }
                ?: song.localUri ?: song.localPath ?: song.title
            if (!used.add(key)) continue
            items.add(
                ShelfItem(
                    title = song.title,
                    subtitle = song.artist,
                    thumbnailUrl = song.thumbnailUrl,
                    // Local rows may have a blank catalogue id; the
                    // file identity is the tap target, never "".
                    videoId = song.videoId.takeIf { it.isNotBlank() }
                        ?: song.localUri ?: song.localPath,
                    browseId = null,
                    durationText = song.durationText,
                    localUri = song.localUri,
                    localPath = song.localPath,
                ),
            )
        }
        if (items.isEmpty()) return shelves

        val padded = HomeShelf(
            title = base?.title ?: LISTEN_AGAIN_TITLE,
            subtitle = base?.subtitle ?: "Your most played tracks",
            items = items.take(LISTEN_AGAIN_LIMIT),
        )
        val withPadded = if (index >= 0) {
            shelves.toMutableList().also { it[index] = padded }
        } else {
            shelves + padded
        }
        // Re-applied because a shelf that was dropped by the dedupe pass (all
        // its rows were already in Recents) is re-created at the tail above;
        // the ordering pass puts it back in its fixed slot.
        return com.music.bitchord.ui.screens.orderHomeShelvesStrictly(
            withPadded,
            showTimeOfDayMixes = AppSettings.showTimeOfDayMixes.value,
        )
    }

    private suspend fun refreshHome(identity: String?, rotateSeeds: Boolean = true) {
        // Cached shelves stay on screen throughout. Feed + Recents run in
        // parallel with a strict per-request budget and publish as they
        // land; smart shelves and supplements refresh in the background and
        // re-inject — the pull-to-refresh indicator (reset in refresh()'s
        // finally) never waits on the slowest recommendation search.
        homeLoadJob?.cancel()
        val generation = homeLoadGeneration.incrementAndGet()
        val generationTitles = java.util.Collections.synchronizedSet(HashSet<String>())
        val basePublished = java.util.concurrent.atomic.AtomicBoolean(false)
        val supplementLegsAnswered = java.util.concurrent.atomic.AtomicInteger(0)
        // Rebuild seen titles from what is on screen so a later
        // loadMore cannot repeat a shelf this refresh kept.
        homeSeenTitles.clear()
        (_home.value as? UiState.Success)?.data.orEmpty()
            .forEach { homeSeenTitles.add(titleKey(it.title)) }
        _homePendingShelves.value =
            YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.size + 1 +
                if (_signedIn.value) 1 else 0
        guardedScope.launch(Dispatchers.IO) {
            smartShelvesRefreshStarted()
            try {
                HomeRefreshPolicy.timed(HomeRefreshPolicy.SMART_SHELF_TIMEOUT_MS) {
                    RecommendationEngine.refreshSmartShelves(
                        context = getApplication(),
                        rotateSeeds = rotateSeeds,
                    )
                }
            } finally {
                smartShelvesRefreshFinished()
            }
            if (isCurrentHomeLoad(identity, generation)) refreshHomeWithRecents()
            scheduleSmartAutoRetry(identity)
        }
        guardedScope.launch(Dispatchers.IO) {
            supervisorScope {
                YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.map { browseId ->
                    async {
                        HomeRefreshPolicy.timed { YtMusicRepository.homeSupplement(browseId) }
                    }
                }.forEach { deferred ->
                    launch {
                        val result = deferred.await()
                        if (result?.isSuccess == true) {
                            supplementLegsAnswered.incrementAndGet()
                        }
                        val shelves = result?.getOrNull().orEmpty()
                            .filterValidDurationShelves()
                        if (shelves.isNotEmpty() &&
                            isCurrentHomeLoad(identity, generation)
                        ) {
                            shelves.forEach {
                                generationTitles.add(titleKey(it.title))
                                homeSeenTitles.add(titleKey(it.title))
                            }
                            publishMergedHomeShelves(shelves)
                        }
                        homeShelfRequestSettled(identity, generation)
                    }
                }
            }
            // Only prune once the base feed of this generation is in, or
            // the prune would drop feed shelves it simply hasn't seen yet.
            if (isCurrentHomeLoad(identity, generation) && basePublished.get() &&
                generationTitles.isNotEmpty() &&
                supplementLegsAnswered.get() >=
                YtMusicRepository.HOME_SUPPLEMENT_BROWSE_IDS.size
            ) {
                pruneStaleHomeShelves(generationTitles)
                scheduleHomeSnapshotSave()
            }
        }
        supervisorScope {
            val recentDeferred = if (_signedIn.value) {
                async(Dispatchers.IO) {
                    HomeRefreshPolicy.timed { YtMusicRepository.homeRecentlyPlayed() }
                }
            } else {
                null
            }
            // Recents publishes as soon as it lands, not after the
            // base feed: progressive per-shelf rendering.
            if (recentDeferred != null) launch(Dispatchers.IO) {
                val recentShelf = recentDeferred.await()?.getOrNull()
                if (recentShelf != null && recentShelf.items.isNotEmpty() &&
                    isCurrentHomeLoad(identity, generation)
                ) {
                    generationTitles.add(RECENTS_KEY)
                    publishMergedHomeShelves(listOf(recentShelf))
                }
                homeShelfRequestSettled(identity, generation)
            }
            val homeResult = withContext(Dispatchers.IO) {
                HomeRefreshPolicy.timed { YtMusicRepository.home() }
            }
            homeResult?.onSuccess { feed ->
                if (!isCurrentHomeLoad(identity, generation)) return@onSuccess
                homeContinuation = feed.continuation
                val shelves = feed.shelves.filterValidDurationShelves()
                    .withoutRepeatsOf(emptyList())
                    .filter { it.items.isNotEmpty() }
                if (shelves.isEmpty()) return@onSuccess
                shelves.forEach {
                    generationTitles.add(titleKey(it.title))
                    homeSeenTitles.add(titleKey(it.title))
                }
                publishMergedHomeShelves(shelves)
                basePublished.set(true)
                scheduleHomeSnapshotSave()
            }
            homeShelfRequestSettled(identity, generation)
        }
    }

    /**
     * Called as the Home list nears its end. A no-op while a page is already
     * in flight, once the feed is exhausted, or before the first page has
     * loaded — [homeContinuation] covers all three by construction.
     */
    fun loadMoreHome() {
        val token = homeContinuation ?: return
        if (_homeLoadingMore.value) return
        val identity = listenerKey()
        val generation = homeLoadGeneration.get()
        _homeLoadingMore.value = true
        guardedScope.launch(Dispatchers.IO) {
            YtMusicRepository.moreHome(token).onSuccess { feed ->
                if (isCurrentHomeLoad(identity, generation)) {
                    val existing = (_home.value as? UiState.Success)?.data ?: emptyList()
                    val added = feed.shelves.filterValidDurationShelves().withoutRepeatsOf(existing)
                        .filter { homeSeenTitles.add(titleKey(it.title)) }
                    // A page with nothing new signals the feed has looped back on
                    // itself rather than run dry with a token still attached —
                    // treat it the same as exhausted so scrolling can't spin here.
                    homeContinuation = feed.continuation.takeIf { added.isNotEmpty() }
                    if (added.isNotEmpty()) {
                        // No whole-feed dedupe here: it ran on Main
                        // while scrolling and could shrink shelves
                        // already on screen. Existing shelves are
                        // already deduped; order the merged set only.
                        _home.update { state ->
                            val latest = (state as? UiState.Success)?.data.orEmpty()
                            if (latest.isEmpty()) {
                                state
                            } else {
                                UiState.Success(
                                    com.music.bitchord.ui.screens.orderHomeShelvesStrictly(
                                        latest + added.filter { shelf ->
                                            latest.none { titleKey(it.title) == titleKey(shelf.title) }
                                        },
                                        showTimeOfDayMixes = AppSettings.showTimeOfDayMixes.value,
                                    ),
                                )
                            }
                        }
                        scheduleHomeSnapshotSave()
                    }
                }
            }
            if (isCurrentHomeLoad(identity, generation)) _homeLoadingMore.value = false
        }
    }

    fun loadLibrary() {
        deferredLibraryJob?.cancel()
        deferredLibraryJob = null
        if (AppSettings.isOffline) return
        if (!_signedIn.value) return
        val identity = listenerKey()
        // Stale-while-revalidate: an existing page (or snapshot
        // shelves) stays on screen while the fresh page loads;
        // Loading only when there is nothing to show.
        if (_library.value !is UiState.Success) {
            _library.value = UiState.Loading
        }
        guardedScope.launch { fetchLibrary(identity) }
    }

    /**
     * Folds the listener's saved external playlists into the Playlists
     * shelf of [page], creating that shelf when the account has none.
     * Applied to partial pages too, so the shelf does not pop in only
     * when the final page lands.
     */
    private fun mergeSavedPlaylists(page: LibraryPage): LibraryPage {
        val savedEntries = AppSettings.savedPlaylists.value
        if (savedEntries.isEmpty()) return page.copy(likedContinuation = null)
        val existingShelf = page.shelves.firstOrNull {
            it.title == YtMusicRepository.PLAYLISTS_SHELF
        }
        val existingIds = existingShelf?.items?.mapTo(HashSet()) { it.browseId }.orEmpty()
        val extraItems = savedEntries.filter { it.id !in existingIds }.map { entry ->
            ShelfItem(
                title = entry.title,
                subtitle = entry.subtitle.ifBlank { text(R.string.playlist) },
                thumbnailUrl = entry.thumbnailUrl,
                videoId = null,
                browseId = entry.id,
            )
        }
        val updatedShelves = when {
            extraItems.isEmpty() -> page.shelves
            existingShelf == null ->
                listOf(HomeShelf(YtMusicRepository.PLAYLISTS_SHELF, extraItems)) + page.shelves
            else -> page.shelves.map {
                if (it === existingShelf) {
                    existingShelf.copy(items = extraItems + existingShelf.items)
                } else {
                    it
                }
            }
        }
        return page.copy(shelves = updatedShelves, likedContinuation = null)
    }

    /**
     * Publishes one progressive [LibraryPage] snapshot from
     * [YtMusicRepository.library]. A partial page never blanks what is
     * already showing: song lists and shelves that have not landed yet
     * keep their previous values, and an empty partial publishes nothing
     * (the final page decides between content and the empty error).
     * No liked-music sync and no snapshot-cache save here — both belong
     * to the final page, whose continuation token partials do not carry.
     */
    private fun publishPartialLibrary(identity: String?, partial: LibraryPage) {
        if (identity != listenerKey()) return
        val merged = mergeSavedPlaylists(partial)
        if (merged.isEmpty) return
        val existing = (_library.value as? UiState.Success)?.data
        val page = if (existing == null) {
            merged
        } else {
            val partialTitles = merged.shelves.mapTo(HashSet()) { it.title }
            merged.copy(
                likedSongs = merged.likedSongs.ifEmpty { existing.likedSongs },
                librarySongs = merged.librarySongs.ifEmpty { existing.librarySongs },
                shelves = merged.shelves +
                    existing.shelves.filterNot { it.title in partialTitles },
            )
        }
        _library.value = UiState.Success(page)
    }

    private suspend fun fetchLibrary(identity: String?) {
        // Bounded: one hung paged feed must not gate the tab forever;
        // snapshot/existing shelves stay up on timeout. Legs that land
        // inside the bound publish progressively via onPartial, so a
        // timeout after Liked Music arrived still leaves a usable page.
        val result = HomeRefreshPolicy.timed(HomeRefreshPolicy.LIBRARY_TIMEOUT_MS) {
            YtMusicRepository.library { partial ->
                publishPartialLibrary(identity, partial)
            }
        }
        if (result == null) {
            if (identity == listenerKey() &&
                _library.value !is UiState.Success &&
                _librarySnapshotShelves.value.isEmpty()
            ) {
                _library.value = UiState.Error(text(R.string.library_empty))
            }
            return
        }
        val next = result.fold(
            onSuccess = { page ->
                // Liked Music is published with just its first page on the tab;
                // the rest of the collection is synced into LikeState here, in
                // this ViewModel's scope, so it is cancelled with the screen and
                // a liked track past the first page still reads as liked.
                page.likedContinuation?.let { token -> syncLikedMusic(identity, token) }
                val mergedPage = mergeSavedPlaylists(page)
                if (mergedPage.isEmpty) UiState.Error(text(R.string.library_empty))
                else UiState.Success(mergedPage)
            },
            onFailure = { UiState.Error(it.friendly()) },
        )
        if (identity == listenerKey()) {
            // A failed refresh never blanks a page already showing.
            if (next is UiState.Success || _library.value !is UiState.Success) {
                _library.value = next
            }
            (next as? UiState.Success)?.data?.shelves
                ?.takeIf { it.isNotEmpty() }
                ?.let { shelves ->
                    _librarySnapshotShelves.value = shelves
                    guardedScope.launch(Dispatchers.IO) {
                        LibraryCache.save(
                            getApplication(), shelves, snapshotIdentity(),
                        )
                    }
                }
        }
    }

    /**
     * Follows Liked Music's continuation chain to exhaustion, seeding each
     * page's ids into [LikeState] so every liked track reads as liked.
     *
     * Scoped to [viewModelScope] — a re-fetch of the library cancels and
     * replaces it, and it dies with the screen. It only ever seeds ids, never
     * retaining the full songs for pages already behind the tab.
     *
     * [identity] is the listener this token belongs to, checked before every
     * page: [LikeState] is a single shared map, not scoped per account, so a
     * sync still in flight when the listener switches must stop rather than
     * go on seeding the old account's likes into the new one's session.
     */
    private fun syncLikedMusic(identity: String?, token: String) {
        likedSyncJob?.cancel()
        likedSyncJob = guardedScope.launch {
            YtMusicRepository.syncLikedMusic(token) { next ->
                if (identity != listenerKey()) null else YtMusicRepository.moreSongs(next).getOrNull()
            }
        }
    }

    /**
     * The account's listening history.
     *
     * Loaded on each visit rather than cached: it is a page whose whole subject
     * is what happened most recently, and one that opened showing the state it
     * was in last time would be answering a different question. Guests get the
     * signed-out message straight away, since there is no account to have a
     * history on.
     */
    fun loadHistory() {
        if (!_signedIn.value) {
            _history.value = UiState.Error(text(R.string.history_sign_in_required))
            return
        }
        val identity = listenerKey()
        _history.value = UiState.Loading
        guardedScope.launch {
            val next = YtMusicRepository.history().fold(
                onSuccess = { songs ->
                    val validSongs = songs.filterValidDuration()
                    if (validSongs.isEmpty()) UiState.Error(text(R.string.history_empty))
                    else UiState.Success(validSongs)
                },
                onFailure = { UiState.Error(it.friendly()) },
            )
            if (identity == listenerKey()) _history.value = next
        }
    }

    /** Recent searches, kept on device as rich entity records. */
    val searchHistory: StateFlow<List<SearchHistoryEntity>> = SearchHistory.recent

    /**
     * Records a full entity payload in the history — used when the user taps
     * a suggestion, result row, or typeahead card so the recents list shows
     * real artwork and metadata instead of raw text.
     */
    fun recordEntity(entity: SearchHistoryEntity) = SearchHistory.record(entity)

    /**
     * Records a track entity from a search hit.
     * Checks _typeaheadResults first (live media while typing), then _results
     * (committed search). Falls back to recording the raw query if no song data
     * is available.
     */
    fun recordSearch() {
        val q = _query.value.trim()
        if (q.isEmpty()) return
        // Prefer typeahead results — they are live and always available while typing.
        val fromTypeahead = _typeaheadResults.value.firstOrNull {
            it is SearchResult.TopTrack || it is SearchResult.Track
        }
        if (fromTypeahead is SearchResult.Track) {
            recordEntity(SearchHistoryEntity(
                id = fromTypeahead.song.videoId,
                title = fromTypeahead.song.title,
                subtitle = listOfNotNull(fromTypeahead.song.artist).joinToString(" · "),
                artworkUrl = fromTypeahead.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
            return
        }
        if (fromTypeahead is SearchResult.TopTrack) {
            recordEntity(SearchHistoryEntity(
                id = fromTypeahead.song.videoId,
                title = fromTypeahead.song.title,
                subtitle = listOfNotNull(fromTypeahead.song.artist).joinToString(" · "),
                artworkUrl = fromTypeahead.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
            return
        }
        // Fall back to committed search results.
        val topResult = (_results.value as? UiState.Success)?.data?.firstOrNull {
            it is SearchResult.TopTrack || it is SearchResult.Track
        }
        if (topResult is SearchResult.Track) {
            recordEntity(SearchHistoryEntity(
                id = topResult.song.videoId,
                title = topResult.song.title,
                subtitle = listOfNotNull(topResult.song.artist).joinToString(" · "),
                artworkUrl = topResult.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
        } else if (topResult is SearchResult.TopTrack) {
            recordEntity(SearchHistoryEntity(
                id = topResult.song.videoId,
                title = topResult.song.title,
                subtitle = listOfNotNull(topResult.song.artist).joinToString(" · "),
                artworkUrl = topResult.song.thumbnailUrl,
                entityType = EntityType.TRACK,
            ))
        } else {
            // Fallback: record as a raw-text entity for backwards compatibility
            recordEntity(SearchHistoryEntity(
                id = "q:$q",
                title = q,
                subtitle = "",
                artworkUrl = null,
                entityType = EntityType.TRACK,
            ))
        }
    }

    /**
     * Runs a term the user picked out of a list rather than typed — a recent
     * search, or one of [suggestions] — and floats it to the top of the
     * history. Picking is as deliberate as submitting, so it searches on the
     * spot.
     *
     * Recording happens downstream via [recordSearch] when the user actually
     * interacts with a result (taps a song, album, or artist card), which
     * ensures the saved entity carries real artwork and metadata instead of
     * a blank placeholder.
     */
    fun searchFor(term: String) {
        // The typeahead rows for the text just picked are real results;
        // keep them up as the placeholder instead of blanking to a
        // skeleton for the whole network latency.
        val placeholder = _typeaheadResults.value
        _query.value = term
        searchSubmitted = true
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        if (AppSettings.isOffline) {
            _results.value = null
            _addonResults.value = null
        }
        // Picking a suggestion or history item is deliberate, but it must NOT
        // pollute the user's YTMusic server-side search history — only an
        // explicit keyboard submission should do that.  Use the anonymous
        // endpoint so YouTube does not log this query against the account.
        runSearch(anonymous = true, placeholderRows = placeholder)
    }

    fun removeSearch(id: String) = SearchHistory.remove(id)

    fun clearSearchHistory() = SearchHistory.clear()

    fun onQueryChange(newValue: String) {
        // A new, unsubmitted query has not been submitted, so a filter tab
        // must not carry it into the account history in the previous
        // search's authenticated mode. Submitting records authenticated
        // again; picking a suggestion records anonymous.
        if (newValue != _query.value) {
            searchAuthMode.record(anonymous = true)
            invalidateSearchInFlight()
        }
        _query.value = newValue
        if (newValue.isBlank()) {
            searchSubmitted = false
            _suggestions.value = emptyList()
            _typeaheadResults.value = emptyList()
            _results.value = null
            _offlineSearch.value = null
            addonSearchJob?.cancel()
            _addonResults.value = null
            // The list is about to switch from search results to recent
            // searches (or the empty state) — without this it can keep
            // whatever scroll offset the results list was left at, landing
            // the new, much shorter list somewhere other than the top.
            _searchScrollReset.value += 1
            return
        }
        // Reset the submission gate so typeahead pipelines fire again.
        searchSubmitted = false
        // Rows/suggestions from the previous query must not stand in
        // for this one: submit captures typeahead rows as placeholder,
        // and stale query-1 rows masked a failing second search as a
        // silent success with no error or retry. Pipelines refill for
        // the text now in the field.
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        if (AppSettings.isOffline) {
            _results.value = null
            _addonResults.value = null
            suggestRequests.tryEmit(newValue)
            return
        }
        // The Library source answers from the device on every keystroke (see
        // [libraryResults]); YouTube's completions have nothing to add to it.
        if (_searchSource.value != SearchSource.YOUTUBE) return
        // While typing, surface text completions — the pipeline already feeds
        // them through [suggestRequests] and publishes results via typeahead.
        suggestRequests.tryEmit(newValue)
    }

    /**
     * Commits the current query text: clears suggestions/typeahead, runs the
     * full search, and records the term in history for future recall.
     */
    fun submitSearch() {
        val q = _query.value.trim()
        if (q.isEmpty()) return
        if (AppSettings.isOffline) {
            searchSubmitted = true
            _suggestions.value = emptyList()
            _typeaheadResults.value = emptyList()
            _results.value = null
            _addonResults.value = null
            runSearch(anonymous = true)
            return
        }
        if (_searchSource.value == SearchSource.LIBRARY) return
        val placeholder = _typeaheadResults.value
        searchSubmitted = true
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        if (_searchSource.value == SearchSource.ADDONS) {
            runAddonSearch(q)
            return
        }
        // No account added: submit as a guest. The authenticated lane
        // without a cookie never minted a visitor id and adopted the
        // first response's, which poisoned every later search; the
        // guest lane mints fresh per search and needs no Gmail.
        runSearch(
            anonymous = !com.music.bitchord.data.innertube.Innertube.hasUsableSession,
            placeholderRows = placeholder,
        )
    }

    /**
     * Re-runs the visible search after an error, in the auth mode it was
     * run in, always reaching the network — a fresh cache page answering
     * a retry would just re-show what the listener already rejected.
     */
    fun retrySearch() {
        if (_query.value.isBlank() || AppSettings.isOffline) return
        searchSubmitted = true
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        runSearch(anonymous = searchAuthMode.forFilterChange(), forceNetwork = true)
    }

    /**
     * Asks every enabled addon for [q] in parallel. A slow or failing addon
     * only costs its own rows; the list is the rest of them, round-robin so
     * no single catalogue buries the others.
     */
    private fun runAddonSearch(q: String) {
        SearchHistory.recordAddonQuery(q)
        addonSearchJob?.cancel()
        _searchScrollReset.value += 1
        // An addon is a server, offline or not. The device's own tracks answer
        // instead, on the same page the YouTube tab would have shown.
        if (AppSettings.isOffline) {
            _addonResults.value = null
            runSearch(anonymous = true)
            return
        }
        val addons = SourceRegistry.active().filterIsInstance<AddonSource>()
        val jioSaavnSource = SourceRegistry.active().firstOrNull { it.kind == SourceKind.JIOSAAVN }
        val hasBuiltIn = AppSettings.hasAnyBuiltInLossless()
        if (addons.isEmpty() && !hasBuiltIn) {
            _addonResults.value = UiState.Error(text(R.string.search_addons_none))
            return
        }
        _addonResults.value = UiState.Loading
        addonSearchJob = guardedScope.launch {
            val perSource = coroutineScope {
                val addonJobs = addons.map { addon ->
                    async {
                        withTimeoutOrNull(ADDON_SEARCH_TIMEOUT_MS) {
                            runCatching { addon.search(q, limit = ADDON_SEARCH_LIMIT) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                }

                val jioSaavnJob: Deferred<List<Song>>? = if (jioSaavnSource != null) {
                    async {
                        withTimeoutOrNull(ADDON_SEARCH_TIMEOUT_MS) {
                            runCatching { jioSaavnSource.search(q, limit = ADDON_SEARCH_LIMIT) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                } else null

                val archiveJob: Deferred<List<Song>>? = if (InternetArchiveProvider.isEnabled) {
                    async {
                        withTimeoutOrNull(ADDON_SEARCH_TIMEOUT_MS) {
                            runCatching { InternetArchiveProvider.searchTracks(q, limit = ADDON_SEARCH_LIMIT) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                } else null

                val jamendoJob: Deferred<List<Song>>? = if (JamendoProvider.isEnabled) {
                    async {
                        withTimeoutOrNull(ADDON_SEARCH_TIMEOUT_MS) {
                            runCatching { JamendoProvider.searchTracks(q, limit = ADDON_SEARCH_LIMIT) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                } else null

                val soundcloudJob: Deferred<List<Song>>? = if (SoundCloudProvider.isEnabled) {
                    async {
                        withTimeoutOrNull(ADDON_SEARCH_TIMEOUT_MS) {
                            runCatching { SoundCloudProvider.searchTracks(q, limit = ADDON_SEARCH_LIMIT) }.getOrDefault(emptyList())
                        } ?: emptyList()
                    }
                } else null

                buildList {
                    addAll(addonJobs.map { it.await() })
                    jioSaavnJob?.await()?.let { add(it) }
                    archiveJob?.await()?.let { add(it) }
                    jamendoJob?.await()?.let { add(it) }
                    soundcloudJob?.await()?.let { add(it) }
                }
            }
            val merged = buildList {
                val longest = perSource.maxOfOrNull { it.size } ?: 0
                for (i in 0 until longest) perSource.forEach { rows -> rows.getOrNull(i)?.let(::add) }
            }.filterValidDuration()
            _addonResults.value = UiState.Success(merged)
        }
    }

    /**
     * Points the Search tab at YouTube Music or at the Local Music folder.
     *
     * The query carries over: whatever is in the field is answered again by
     * the source just picked, so flipping is a way to compare the two rather
     * than a reset.
     */
    fun setSearchSource(source: SearchSource) {
        if (_searchSource.value == source) return
        invalidateSearchInFlight()
        _searchSource.value = source
        _suggestions.value = emptyList()
        _typeaheadResults.value = emptyList()
        _searchScrollReset.value += 1
        when (source) {
            // The folder's own page answers this one, live off the last read, so
            // the grouped offline page stands down rather than cover it.
            SearchSource.LIBRARY -> {
                _offlineSearch.value = null
                loadLibrarySongs()
            }
            SearchSource.YOUTUBE -> submitSearch()
            SearchSource.ADDONS -> if (_query.value.isNotBlank()) submitSearch()
        }
    }

    /**
     * Reads the Local Music folder for the Library source. Re-read on every
     * switch to it, so files added since — or a permission granted since —
     * are in the next answer; the last list stays up meanwhile.
     */
    fun loadLibrarySongs() {
        guardedScope.launch {
            val context = getApplication<Application>()
            val hasCustom = LocalMediaRepository.hasCustomFolders()
            _librarySongs.value = if (!LocalMediaRepository.hasStoragePermission(context) && !hasCustom) {
                UiState.Error(text(R.string.storage_required_read))
            } else {
                runCatching { LocalMediaRepository.getLocalMusic(context) }.fold(
                    onSuccess = { songs ->
                        if (songs.isEmpty()) UiState.Error(text(R.string.no_local_audio_found))
                        else UiState.Success(songs)
                    },
                    onFailure = { UiState.Error(text(R.string.no_local_audio_found)) },
                )
            }
        }
    }

    fun onFilterChange(value: SearchFilter) {
        if (_filter.value == value) return
        _filter.value = value
        searchSubmitted = true
        // Same search, different tab: keep the auth mode it was run in.
        // A fresh cached page may answer a tab switch; only an explicit
        // submit has to reach the server to record history.
        runSearch(anonymous = searchAuthMode.forFilterChange(), allowFreshCache = true)
    }

    /**
     * A search asked for, as a request the pipeline below decides what to do
     * with.
     *
     * [requestId] is what makes a late answer harmless: a response is only
     * written to the screen if its id is still the newest one asked for.
     */
    private data class SearchRequest(
        val query: String,
        val filter: SearchFilter,
        val requestId: Long,
        val anonymous: Boolean = true,
        val allowFreshCache: Boolean = false,
        /** Retry after an error: no fresh-cache shortcut. */
        val forceNetwork: Boolean = false,
        /** Typeahead rows kept up while the committed page loads. */
        val placeholderRows: List<SearchResult> = emptyList(),
    )

    private fun cacheKey(query: String, filter: SearchFilter, anonymous: Boolean) =
        SearchCachePolicy.key(query, filter, Locale.getDefault().toLanguageTag(), anonymous)

    /**
     * The results of the longest earlier query this one starts with — near
     * enough to leave up while the narrower search runs.
     */
    private fun prefixMatch(
        query: String,
        filter: SearchFilter,
        anonymous: Boolean,
    ): List<SearchResult>? {
        val normalized = SearchCachePolicy.normalize(query)
        val localeTag = Locale.getDefault().toLanguageTag()
        return searchCache.snapshot().values
            .filter {
                it.filter == filter && it.localeTag == localeTag &&
                    it.anonymous == anonymous &&
                    SearchCachePolicy.isFresh(
                        it.storedAtMs,
                        System.currentTimeMillis(),
                    ) &&
                    it.normalizedQuery.length >= 3 &&
                    normalized.startsWith(it.normalizedQuery)
            }
            .maxByOrNull { it.normalizedQuery.length }
            ?.rows
    }

    private fun runSearch(
        anonymous: Boolean = true,
        allowFreshCache: Boolean = false,
        forceNetwork: Boolean = false,
        placeholderRows: List<SearchResult> = emptyList(),
    ) {
        val query = _query.value
        if (query.isBlank()) {
            // Nothing in flight can still be waiting to overwrite this: the
            // id it would be checked against has already moved past it.
            newestRequestId.incrementAndGet()
            searchSession = null
            _searchLoadingMore.value = false
            _results.value = null
            _offlineSearch.value = null
            return
        }
        val id = newestRequestId.incrementAndGet()
        _searchScrollReset.value += 1
        searchSession = null
        _searchLoadingMore.value = false
        // The previous search's leftovers stop here: its top-result
        // prefetch and continuation page were sharing this connection
        // with the search the listener is now waiting on, and an
        // in-flight typeahead/suggestion lookup is for text already
        // committed past. Restarting the two pipelines cancels their
        // in-flight request; typing again re-emits into the new ones.
        prefetchJob?.cancel()
        continuationJob?.cancel()
        suggestPipelineJob?.cancel()
        typeaheadPipelineJob?.cancel()
        suggestPipelineJob = startSuggestPipeline()
        typeaheadPipelineJob = startTypeaheadMediaPipeline()
        if (AppSettings.isOffline) {
            // Offline answers carry no auth mode; recording one here would
            // let an offline submit downgrade the next online tab switch.
            _results.value = null
            _addonResults.value = null
            publishOfflineSearch(query, id)
            return
        }
        searchAuthMode.record(anonymous)
        searchRequests.tryEmit(
            SearchRequest(
                query = query,
                filter = _filter.value,
                requestId = id,
                anonymous = anonymous,
                allowFreshCache = allowFreshCache,
                forceNetwork = forceNetwork,
                // Typeahead rows are the unfiltered page; under a filter
                // tab they would be the wrong shape to stand in.
                placeholderRows = if (_filter.value == SearchFilter.ALL) {
                    placeholderRows
                } else {
                    emptyList()
                },
            ),
        )
    }

    /**
     * The search pipeline, started once and left running for the lifetime of
     * the view model.
     *
     * The point of it being one long-lived collector is that a new search no
     * longer cancels the request before it out of a fresh coroutine.
     * Cancelling a call mid-flight tears down its socket, and on a pooled HTTP
     * client that is felt by whatever picks that connection up next — which is
     * how one search could end in "Software caused connection abort" for a
     * request that was never itself in any trouble.
     *
     * There is no debounce here any more, and nothing to absorb: a search is
     * only ever asked for by a deliberate act — the search button, a
     * suggestion or history row, a filter tab — so the request that arrives is
     * already the one the user meant, and making them wait out a timer for it
     * would be a delay with nothing behind it. Typing asks
     * [startSuggestPipeline] for completions instead and leaves the results
     * alone.
     */
    private fun startSearchPipeline() = guardedScope.launch {
        searchRequests
            .collectLatest { request ->
                // Guard: one escaping exception must not kill the collector
                // for the process lifetime, leaving every later search on
                // the skeleton. Cancellation is collectLatest doing its
                // job and passes through.
                try {
                    runSearchRequest(request)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w("BitChord", "search pipeline failure: ${failure.message}")
                    if (request.requestId == newestRequestId.get()) {
                        _results.value = UiState.Error(text(R.string.something_went_wrong))
                    }
                }
            }
    }

    /** One committed search, inside [startSearchPipeline]'s guard. */
    private suspend fun runSearchRequest(request: SearchRequest) {
        // Offline Mode answers from the device and opens no socket —
        // see [publishOfflineSearch]. Checked here rather than only at
        // the callers because this is the one place a search can reach
        // the network: a keystroke, a filter tab, a suggestion or the
        // switch flipping mid-flight all arrive as a request.
        if (AppSettings.isOffline) {
            publishOfflineSearch(request.query, request.requestId)
            return
        }
        _offlineSearch.value = null
        val key = cacheKey(request.query, request.filter, request.anonymous)
        // Something to look at immediately: the exact answer if this
        // query has been run before in this auth mode, otherwise the
        // closest earlier one. Only fall back to a spinner with neither.
        val exact = searchCache.get(key)
        val exactFresh = exact?.takeIf {
            SearchCachePolicy.isFresh(it.storedAtMs, System.currentTimeMillis())
        }
        val cached = exactFresh?.rows
            ?: prefixMatch(request.query, request.filter, request.anonymous)
            // Typeahead rows for this very text stand in rather than a
            // skeleton; the committed page replaces them when it lands.
            ?: request.placeholderRows.takeIf { it.isNotEmpty() }
        _results.value = cached?.let { UiState.Success(it) } ?: UiState.Loading
        // An explicit submit still has to reach the server even when
        // an earlier lookup cached the same query: that call is what
        // records it in the account's history. A filter-tab switch
        // records nothing new, so a fresh page may answer it.
        if (exact != null && !request.forceNetwork &&
            (request.anonymous || request.allowFreshCache) &&
            SearchCachePolicy.isFresh(exact.storedAtMs, System.currentTimeMillis())
        ) {
            searchSession = SearchSession(
                key = key,
                requestId = request.requestId,
                filter = request.filter,
                continuation = exact.continuation,
                anonymous = exact.anonymous,
                query = request.query,
                guestAlternate = exact.guestAlternate,
            )
            return
        }

        // Search is YouTube's alone. A module is a *substitution*
        // layer, not a catalogue to browse: it never has cover art,
        // radio, related tracks or an album page, so its rows arrived
        // in the results list looking like YouTube's and then behaved
        // nothing like them. Every track found here takes the ordinary
        // YouTube path and is handed to the module at playback time —
        // see [SourceResolver.substituteForYouTube] — which upgrades
        // the ones it holds without any of them having to be a
        // separate row to pick between.
        if (!AppSettings.enableYouTubeMusic.value) {
            _results.value = UiState.Error("YouTube Music is disabled in Sources.")
            return
        }
        // This pipeline only ever runs searches the user asked for
        // (submit, suggestion/history pick, filter tab), so it is
        // the one caller allowed the authenticated fallback when an
        // anonymous search is refused.
        // Overall deadline for a search the listener is watching: the
        // retry layers are budgeted to four POSTs, and this caps the
        // whole chain — visitor mints and scope refresh included — so
        // a stalled connection ends in an honest error with a retry
        // instead of minutes of skeleton. Background shelf searches
        // never come through here and keep their own timing.
        val result = withTimeoutOrNull(SearchRetryBudget.USER_SEARCH_DEADLINE_MS) {
            YtMusicRepository.searchPage(
                request.query,
                request.filter,
                request.anonymous,
                userInitiated = true,
            )
        }
        // A search that has been superseded shouldn't land on screen,
        // whether it succeeded or failed.
        if (request.requestId != newestRequestId.get()) return
        if (result == null) {
            Log.w(
                "BitChord",
                "search deadline filter=${request.filter.name} " +
                    "anonymous=${request.anonymous}",
            )
            // Only an exact cached page for this query may stand in
            // for a failed search. Prefix/typeahead placeholder rows
            // retained silently made a failing second search look
            // like it did nothing — no error, no retry.
            if (exactFresh == null) {
                _results.value = UiState.Error(text(R.string.search_timed_out))
            }
            return
        }
        _results.value = result.fold(
            onSuccess = { page -> published(page, request) },
            onFailure = { failure ->
                Log.w(
                    "BitChord",
                    "search failed filter=${request.filter.name} " +
                        "anonymous=${request.anonymous} status=" +
                        SearchAuthPolicy.statusLabel(
                            failure.message,
                            refused = failure is InnertubeParser.SearchRefusedException,
                        ) + ": ${failure.message}",
                )
                // Same rule as the deadline: only exact cached rows
                // for this query outrank the honest error.
                exactFresh?.rows?.let { UiState.Success(it) }
                    ?: UiState.Error(failure.friendly(request.anonymous))
            },
        )
    }

    /**
     * Continues the visible search only when the list reaches its end. This is
     * deliberately separate from the first-page request: waiting for every
     * continuation was the reason a search sat on a spinner for seconds.
     */
    fun loadMoreSearchResults() {
        // Offline Mode answers a query in one read of the disk; there is no
        // further page to ask for, and nothing to ask with.
        if (AppSettings.isOffline || !AppSettings.enableYouTubeMusic.value) return
        val session = searchSession ?: return
        val token = session.continuation ?: return
        if (_searchLoadingMore.value) return
        // A failed page must not auto-retry in a tight loop while the
        // list sits at the bottom; one attempt per token per window.
        if (session.failedToken == token &&
            System.currentTimeMillis() - session.failedAtMs < 15_000L
        ) return
        _searchLoadingMore.value = true
        continuationJob = guardedScope.launch {
            val next = withTimeoutOrNull(SearchRetryBudget.USER_SEARCH_DEADLINE_MS) {
                YtMusicRepository.searchContinuation(
                    token,
                    session.filter,
                    anonymous = session.anonymous,
                    userInitiated = true,
                    guestAlternate = session.guestAlternate,
                    query = session.query,
                )
            } ?: Result.failure(IllegalStateException("search continuation timed out"))
            val stillCurrent = searchSession == session && session.requestId == newestRequestId.get()
            if (stillCurrent) {
                next.onSuccess { page ->
                    val current = (_results.value as? UiState.Success)?.data.orEmpty()
                    val merged = (current + page.rows.filterValidDurationResults()).distinctBy(::searchResultKey)
                    val previous = searchCache.get(session.key)
                    // Cache and page on in the answering mode (the
                    // token's issuing lane; continuations never cross
                    // lanes, so this is the session's own mode).
                    val key = if (session.query.isNotEmpty()) {
                        cacheKey(session.query, session.filter, page.anonymous)
                    } else {
                        session.key
                    }
                    searchCache.put(
                        key,
                        SearchCacheEntry(
                            rows = merged,
                            continuation = page.continuation,
                            storedAtMs = previous?.storedAtMs
                                ?: System.currentTimeMillis(),
                            normalizedQuery = previous?.normalizedQuery
                                ?: SearchCachePolicy.normalize(session.query),
                            filter = session.filter,
                            localeTag = previous?.localeTag
                                ?: Locale.getDefault().toLanguageTag(),
                            anonymous = page.anonymous,
                            guestAlternate = page.guestAlternate,
                        ),
                    )
                    searchAuthMode.record(page.anonymous)
                    val progressed = merged.size > current.size &&
                        page.continuation != null && page.continuation != token
                    searchSession = session.copy(
                        key = key,
                        continuation = if (progressed) page.continuation else null,
                        anonymous = page.anonymous,
                        guestAlternate = page.guestAlternate,
                        failedToken = null,
                    )
                    _results.value = UiState.Success(merged)
                }
                next.onFailure { failure ->
                    searchSession = session.copy(
                        failedToken = token,
                        failedAtMs = System.currentTimeMillis(),
                    )
                    Log.w(
                        "BitChord",
                        "search continuation failed filter=${session.filter.name} " +
                            "anonymous=${session.anonymous} status=" +
                            SearchAuthPolicy.statusLabel(
                                failure.message,
                                refused = failure is InnertubeParser.SearchRefusedException,
                            ) + ": ${failure.message}",
                    )
                }
            }
            // Always release the latch, even when superseded: a stuck
            // true silently disabled pagination for the next search.
            _searchLoadingMore.value = false
        }
    }

    /**
     * The typeahead pipeline, alongside [startSearchPipeline] and for the same
     * structural reason — one long-lived collector rather than a coroutine per
     * keystroke, so a lookup the user has typed past doesn't take a pooled
     * socket down with it.
     *
     * This one *does* debounce, and that isn't the timer that was taken off the
     * search. It's two orders of magnitude shorter, and it's paid for by the
     * request behind it being a few hundred bytes rather than a full page of
     * results — a burst of keystrokes shouldn't each cost a round trip, but the
     * gap has to be short enough that the list is up before the next letter is
     * typed. Nothing is waiting on it either way: the row the user typed is
     * already on screen from the keystroke itself.
     *
     * A failure is left on the floor. There is no worthwhile way to report
     * "couldn't suggest anything" in a list of suggestions, and the typed text
     * is standing there as a working first row regardless.
     */
    @OptIn(FlowPreview::class)
    private fun startSuggestPipeline() = guardedScope.launch {
        // Whether a list for [input] is still wanted. False once the field has
        // moved on: typed further, or searched — which empties [_suggestions],
        // and a late answer writing to it would reopen the suggestions over
        // the results the user is by then reading.
        fun stillWanted(input: String) = _query.value == input && !searchSubmitted

        suggestRequests
            .debounce(SUGGEST_DEBOUNCE_MS)
            .collectLatest { input ->
                if (!stillWanted(input)) return@collectLatest
                // Offline Mode still gets a dropdown, made of this device's own
                // titles and artists; only the round trip is gone.
                val fetched = if (AppSettings.isOffline) {
                    localSuggestions(input)
                } else if (!AppSettings.enableYouTubeMusic.value) {
                    emptyList()
                } else {
                    YtMusicRepository.searchSuggestions(input).getOrNull() ?: return@collectLatest
                }
                // Asked again on the way back; the field is live throughout.
                if (!stillWanted(input)) return@collectLatest
                _suggestions.value = listOf(input) +
                    fetched.filterNot { it.equals(input, ignoreCase = true) }
            }
    }

    /**
     * Parallel pipeline that fetches live media results (tracks, artists,
     * albums) for the current query text. Runs alongside [startSuggestPipeline]
     * with its own debounce so a fast typist doesn't saturate the network.
     */
    @OptIn(FlowPreview::class)
    private fun startTypeaheadMediaPipeline() = guardedScope.launch {
        suggestRequests
            .debounce(TYPEAHEAD_MEDIA_DEBOUNCE_MS)
            .collectLatest { input ->
                if (input.isBlank() || !AppSettings.enableYouTubeMusic.value) {
                    _typeaheadResults.value = emptyList()
                    return@collectLatest
                }
                // Only show media results while the user is still typing — not
                // reading committed search results. The query-text check on its
                // own isn't enough: a late suggestion callback can repopulate
                // _suggestions after submission, and we must not re-open the
                // typeahead dropdown under an already-committed search.
                if (searchSubmitted) {
                    _typeaheadResults.value = emptyList()
                    return@collectLatest
                }
                // The media half of the dropdown is YouTube's, so offline it is
                // answered from the disk instead — the same rows, only nearer.
                if (AppSettings.isOffline) {
                    _typeaheadResults.value = runCatching { offlineGroups(input) }
                        .getOrDefault(emptyList())
                        .flatMap { it.songs }
                        .filterValidDuration()
                        .distinctBy { it.videoId }
                        .take(TYPEAHEAD_MAX_RESULTS)
                        .map { SearchResult.Track(it) }
                    return@collectLatest
                }
                val result = YtMusicRepository.searchTypeahead(input).getOrNull()
                // If the field moved on or the search was committed
                // meanwhile, drop the result silently — late rows must
                // not reopen typeahead over committed results or be
                // captured as the next search's placeholder.
                if (_query.value != input || searchSubmitted) {
                    _typeaheadResults.value = emptyList()
                    return@collectLatest
                }
                // Cap results so the dropdown doesn't grow unbounded.
                _typeaheadResults.value = result?.rows.orEmpty()
                    .filterValidDurationResults()
                    .take(TYPEAHEAD_MAX_RESULTS)
            }
    }

    /** Caches and publishes the initial result page without waiting for later pages. */
    private fun published(
        page: YtMusicRepository.SearchPage,
        request: SearchRequest,
    ): UiState<List<SearchResult>> {
        val rows = page.rows.filterValidDurationResults()
        if (rows.isEmpty()) return UiState.Error(text(R.string.no_results))
        // Cache, page and switch tabs in the mode that actually answered:
        // after an authenticated fallback that is not the mode asked for,
        // and re-asking anonymously on the next tab would just be refused
        // and fall back again.
        val key = cacheKey(request.query, request.filter, page.anonymous)
        searchCache.put(
            key,
            SearchCacheEntry(
                rows = rows,
                continuation = page.continuation,
                normalizedQuery = SearchCachePolicy.normalize(request.query),
                filter = request.filter,
                localeTag = Locale.getDefault().toLanguageTag(),
                anonymous = page.anonymous,
                guestAlternate = page.guestAlternate,
            ),
        )
        searchAuthMode.record(page.anonymous)
        searchSession = SearchSession(
            key = key,
            requestId = request.requestId,
            filter = request.filter,
            continuation = page.continuation,
            anonymous = page.anonymous,
            query = request.query,
            guestAlternate = page.guestAlternate,
        )
        prefetchTopResult(rows)
        return UiState.Success(rows)
    }

    private fun searchResultKey(row: SearchResult): String = when (row) {
        is SearchResult.TopTrack -> "v:${row.song.videoId}"
        is SearchResult.Track -> "v:${row.song.videoId}"
        is SearchResult.Browse -> "b:${row.item.browseId}"
    }

    /**
     * The enabled non-YouTube sources, asked at the same time and returned
     * split at YouTube's own place in the order.
     *
     * The split is what makes the Sources screen's ordering visible where it
     * matters most. A library server ranked above YouTube puts its own copies
     * at the top of the results — which is the whole point of ranking it there —
     * and one ranked below appears under them instead.
     *
     * Only the Songs filter fans out: albums, artists and playlists are
     * browse-shaped, and [MusicSource] deliberately answers for tracks only.
     *
     * Asked of the playback list rather than every enabled source, so a result
     * offered here is one this connection's ceiling would actually let play —
     * a row that can only be tapped into a YouTube stream is a lie about where
     * the track is coming from.
     */
    private suspend fun sourceResults(
        query: String,
        filter: SearchFilter,
    ): Pair<List<SearchResult>, List<SearchResult>> = coroutineScope {
        if (filter != SearchFilter.SONGS) return@coroutineScope emptyList<SearchResult>() to emptyList()
        val active = SourceRegistry.activeForPlayback()
        val youtubeRank = active.indexOfFirst { it.kind == SourceKind.YOUTUBE }
            .let { if (it < 0) active.size else it }

        val answers = active
            .filter { it.kind != SourceKind.YOUTUBE }
            .map { source ->
                source to async {
                    // Per-source, so one slow or unreachable server delays the
                    // results by at most this much rather than for as long as
                    // its socket takes to give up.
                    runCatching {
                        withTimeout(SOURCE_SEARCH_TIMEOUT_MS) { source.search(query, SOURCE_SEARCH_LIMIT) }
                    }.getOrDefault(emptyList())
                }
            }

        val above = mutableListOf<SearchResult>()
        val below = mutableListOf<SearchResult>()
        answers.forEach { (source, job) ->
            val rows = job.await().filterValidDuration().map { SearchResult.Track(it) }
            val rank = active.indexOfFirst { it.configId == source.configId }
            if (rank in 0 until youtubeRank) above += rows else below += rows
        }
        above to below
    }

    /**
     * Warms the stream URL for the top song result the instant results land,
     * not when it's tapped. [AudioCache] gives a head start to whatever's
     * already queued; a fresh search has nothing queued yet, and the top
     * result is overwhelmingly what gets tapped — see [play][MainActivity.play].
     * The exact search result is warmed because video tracks now play their
     * own audio by default; catalogue matching is only requested manually.
     */
    private fun prefetchTopResult(rows: List<SearchResult>) {
        val song = rows.firstNotNullOfOrNull {
            when (it) {
                is SearchResult.TopTrack -> it.song
                is SearchResult.Track -> it.song
                is SearchResult.Browse -> null
            }
        } ?: return
        prefetchJob?.cancel()
        prefetchJob = guardedScope.launch {
            runCatching {
                val audio = song
                // A source-backed row resolves through its own source already
                // and never takes the YouTube path — warming either half of
                // this for one would be work nothing asks for.
                if (SourceRegistry.parseTrackKey(audio.videoId) != null) return@runCatching
                // JioSaavn first, on the same reasoning as the queue's
                // read-ahead: it is the copy that will actually be played if it
                // has the track, so warming YouTube's URL instead warms the one
                // that loses. Pinned through [StreamChoice] so playback opens
                // this very stream rather than racing for it again — see
                // [SourceResolver.prefetchSubstitute], which requires it.
                val warmed = SourceResolver.prefetchSubstitute(
                    TrackMatcher.Target(
                        title = audio.title,
                        artist = audio.artist,
                        durationSec = TrackMatcher.secondsOf(audio.durationText),
                        album = audio.albumName,
                        isExplicit = audio.isExplicit,
                        isVideo = audio.isVideo,
                    ),
                )
                if (warmed != null) {
                    StreamChoice.remember(audio.videoId, warmed, substituted = true)
                    return@runCatching
                }
                // Disabled, or hasn't got it: the tap path falls back to
                // YouTube, so that is what is worth having ready.
                StreamResolver.resolve(audio.videoId)
            }
        }
    }

    companion object {
        /** Startup deferral for the Explore/Library first loads; see scheduleDeferredExplore. */
        private const val DEFERRED_LIBRARY_DELAY_MS = 800L

        /** Lyrics start this long after the track does; see the lyrics job. */
        private const val LYRICS_START_DELAY_MS = 350L
        private const val DEFERRED_EXPLORE_DELAY_MS = 1_600L

        /**
         * Below this many matching rows an Explore category page widens
         * with category-specific searches instead of standing thin.
         */
        private const val EXPLORE_CATEGORY_MIN_ITEMS = 6

        private const val HOME_FRESH_SNAPSHOT_MS = 5 * 60 * 1000L

        /** How long an offline snapshot answers tab returns without a rescan. */
        private const val OFFLINE_HOME_FRESH_MS = 30 * 1000L

        /** How long the playlist list answers tab returns without a refetch. */
        private const val PLAYLISTS_FRESH_MS = 60 * 1000L
        private const val RECENTS_TITLE = "Recents"
        private const val RECENTS_KEY = "recents"
        /** How many history rows the Recents 3×6 grid draws. The store keeps 300. */
        private const val RECENTS_LIMIT = 18

        private const val LISTEN_AGAIN_TITLE = "Listen again"
        /** The 3-row grid draws 20 rows, six per viewport. */
        private const val LISTEN_AGAIN_LIMIT = 20

        /** Per-addon budget for the Addons search tab; a slow addon is left out, not waited on. */
        private const val ADDON_SEARCH_TIMEOUT_MS = 12_000L
        private const val ADDON_SEARCH_LIMIT = 20

        /** How many Spotify tracks are looked up on YouTube Music at once. */
        private const val SPOTIFY_MATCH_PARALLELISM = 6

        /**
         * How long a keystroke waits before the typeahead is asked about it.
         *
         * Not the search's timer — searches aren't on a timer any more. This
         * one only stops a fast typist spending a round trip per letter, so it
         * wants to be as short as it can be while still collapsing a burst:
         * long enough that "cold" isn't four lookups, short enough that the
         * list is up by the time the thumb has left the key.
         */
        const val SUGGEST_DEBOUNCE_MS = 180L

        /**
         * Debounce for the parallel media-search pipeline. Slightly longer than
         * text suggestions so it doesn't fire on every single keystroke — a
         * full search is heavier than a suggestion request, and the UI only
         * needs a few results to fill the dropdown.
         */
        const val TYPEAHEAD_MEDIA_DEBOUNCE_MS = 350L

        /**
         * Maximum number of live media results shown in the typeahead dropdown.
         * Enough to give variety without making the list unscrollable.
         */
        const val TYPEAHEAD_MAX_RESULTS = 15


        const val SEARCH_CACHE_ENTRIES = 100

        /**
         * How long any one source gets to answer a search.
         *
         * Short on purpose: these run alongside the YouTube search, and their
         * only job is to be *there* when it lands. A home server reached over
         * a VPN that takes eight seconds has effectively not answered, and
         * holding the whole result list for it would make search feel worse
         * for the sake of results the user can still get by searching again.
         */
        const val SOURCE_SEARCH_TIMEOUT_MS = 4000L

        /** Enough to be worth scrolling, short enough not to bury YouTube's own rows. */
        const val SOURCE_SEARCH_LIMIT = 12

        /**
         * What a page with an empty listing says.
         *
         * Named because it is a state one can be got *out* of, not just a
         * message: an own playlist with nothing in it lands here, and adding the
         * first track to it has to be able to tell "this page is empty" apart
         * from "this page failed to load" — see [appendToOpenPlaylist].
         */

        /**
         * What a downloaded playlist's page says once the files under it are
         * gone.
         *
         * A record here outlives the folder it names — the user is expected to
         * manage Downloads with a file manager — so this is a state its page has
         * to be able to reach, not an error. Named because three places say it:
         * the page, its refresh, and the long-press menu that queues it without
         * opening it.
         */

        fun browseTypeOf(browseId: String, fallback: BrowseType = BrowseType.OTHER): BrowseType = when {
            // Built for playlists, but an album downloaded whole opens through
            // the same prefix, and its page should read as the album it is.
            browseId.startsWith(Downloads.PLAYLIST_PREFIX) ->
                Downloads.recordIdOf(browseId)
                    ?.let { Downloads.collections.value[it] }
                    ?.takeIf { !it.playlist }
                    ?.let { BrowseType.ALBUM }
                    ?: BrowseType.PLAYLIST
            browseId == OFFLINE_STAR_BROWSE_ID -> BrowseType.PLAYLIST
            browseId.startsWith(ARTIST_FALLBACK_PAGE_PREFIX) -> BrowseType.ARTIST
            browseId.startsWith(ALBUM_FALLBACK_PAGE_PREFIX) -> BrowseType.ALBUM
            browseId.startsWith(PLAYLIST_FALLBACK_PAGE_PREFIX) -> BrowseType.PLAYLIST
            browseId.startsWith(LocalGroups.PREFIX) -> LocalGroups.typeOf(browseId) ?: fallback
            browseId.startsWith("UC") -> BrowseType.ARTIST
            browseId.startsWith("MPREb") || browseId.startsWith("VLOLAK") || browseId.startsWith("OLAK") -> BrowseType.ALBUM
            browseId.startsWith("VL") || browseId.startsWith("PL") || browseId.startsWith("MPSP") -> BrowseType.PLAYLIST
            else -> fallback
        }
    }

    /**
     * A remote file library behind a `local:` page: how to list it and what
     * an empty listing says. One entry per library keeps the detail loader,
     * the refresher and the queue collector from each repeating the switch —
     * a third library adds one line here and nothing anywhere else.
     */
    private data class RemoteLibrary(
        val emptyRes: Int,
        val songs: suspend () -> List<Song>,
    )

    private fun remoteLibrary(browseId: String): RemoteLibrary? = when (browseId) {
        com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID ->
            RemoteLibrary(
                R.string.webdav_empty,
                com.music.bitchord.data.webdav.WebDavRepository::getSongs,
            )
        com.music.bitchord.data.smb.SmbConfig.BROWSE_ID ->
            RemoteLibrary(
                R.string.smb_empty,
                com.music.bitchord.data.smb.SmbRepository::getSongs,
            )
        else -> null
    }

    private suspend fun remoteSongsState(remote: RemoteLibrary): UiState<List<Song>> =
        com.music.bitchord.data.remote.RemoteListing.state(runCatching { remote.songs() }, text(remote.emptyRes))

    /**
     * Re-reads an open remote-library page after its server settings change.
     * A no-op when the page isn't open — the next visit lists fresh anyway.
     */
    private fun reloadRemoteDetail(browseId: String) {
        if (_detailStack.value.any { page -> page.browseId == browseId }) {
            reloadLocalDetail(browseId)
        }
    }

    /**
     * Opens an artist, album or playlist page from whatever the tap knew:
     * a real browse id, a dead one, or only a name. The page is pushed
     * immediately either way — under the real id when there is one, under a
     * synthetic `*-fallback:` id when there is not — and resolves itself
     * from there (see [resolveEntityFallback]). Navigation never waits on
     * a search and never answers with a toast: a name that resolves to
     * nothing says so on its own page, where the user can see what was
     * asked for.
     */
    fun openEntity(
        type: BrowseType,
        browseId: String?,
        title: String,
        subtitle: String? = null,
        thumbnailUrl: String? = null,
        seedSongs: List<Song> = emptyList(),
    ) {
        val name = title.trim()
        val id = browseId?.takeIf { it.isNotBlank() }
        if (name.isEmpty()) {
            // A link carries an id and nothing else; the page titles itself.
            if (id != null) openDetail(id, title = "")
            return
        }
        val spec = if (type == BrowseType.OTHER) {
            null
        } else {
            FallbackSpec(
                type = type,
                name = name,
                artistHint = artistHintFromSubtitle(subtitle, type)
                    ?: seedSongs.firstOrNull()?.artist?.takeIf {
                        type == BrowseType.ALBUM && it.isNotBlank()
                    },
                seedSongs = seedSongs,
            )
        }
        openDetail(
            browseId = id ?: spec?.syntheticPageId ?: return,
            title = name,
            subtitle = subtitle?.takeIf { it.isNotBlank() } ?: text(
                when (type) {
                    BrowseType.ARTIST -> R.string.artist
                    BrowseType.ALBUM -> R.string.album
                    else -> R.string.playlist
                },
            ),
            thumbnailUrl = thumbnailUrl,
            type = type,
            fallbackSpec = spec,
        )
    }

    fun openArtist(
        name: String,
        browseId: String?,
        thumbnailUrl: String? = null,
        seedSongs: List<Song> = emptyList(),
    ) = openEntity(BrowseType.ARTIST, browseId, name, null, thumbnailUrl, seedSongs)

    fun openAlbum(
        title: String,
        browseId: String?,
        artist: String? = null,
        thumbnailUrl: String? = null,
        seedSongs: List<Song> = emptyList(),
    ) = openEntity(BrowseType.ALBUM, browseId, title, artist, thumbnailUrl, seedSongs)

    fun openPlaylist(
        title: String,
        browseId: String?,
        subtitle: String? = null,
        thumbnailUrl: String? = null,
        seedSongs: List<Song> = emptyList(),
    ) = openEntity(BrowseType.PLAYLIST, browseId, title, subtitle, thumbnailUrl, seedSongs)

    /**
     * Opens an artist from "Your favorite artists", where a row may have no
     * channel id at all (it was built from local tags and taste evidence)
     * and a stored id may no longer answer. The original never-dead-end
     * tap; now simply [openArtist], which every artist tap shares.
     */
    fun openFavoriteArtist(
        name: String,
        browseId: String?,
        thumbnailUrl: String? = null,
    ) = openArtist(name, browseId, thumbnailUrl)

    /** What a fallback page ended up showing. */
    private data class EntityFallbackResult(
        val songs: List<Song>,
        /** The real browse id, when search resolved one; null keeps the page's own id. */
        val browseId: String? = null,
        val sections: List<HomeShelf> = emptyList(),
        val name: String? = null,
        val subtitle: String? = null,
        val artwork: String? = null,
        val description: String? = null,
        val subscriberCountText: String? = null,
        val monthlyListenerCount: String? = null,
        val subscription: SubscriptionState? = null,
        val library: LibraryState? = null,
        val continuation: String? = null,
        val suggested: List<Song> = emptyList(),
    )

    /**
     * Resolves [spec] after its page id was missing, failed, or came back
     * empty. Search first — an exact hit of the right type (title, plus
     * artist/owner when known) is the real page, validated non-empty
     * before its id is swapped in, and an artist's id is cached so the
     * next tap goes straight there. Failing that, the page is populated
     * from the tracks already known to belong to it: seeds, local files,
     * downloads and the song cache, then streaming search hits and
     * listening history. All sources run in parallel and each is allowed
     * to fail or time out on its own; offline, only the device sources
     * run. Null means even the fallback found nothing.
     */
    private suspend fun resolveEntityFallback(
        spec: FallbackSpec,
        failedBrowseId: String,
    ): EntityFallbackResult? {
        val context = getApplication<Application>()
        val offline = AppSettings.isOffline
        val query = listOfNotNull(spec.name, spec.artistHint).joinToString(" ")
        return coroutineScope {
            val candidate = async {
                if (offline) {
                    null
                } else {
                    val filter = when (spec.type) {
                        BrowseType.ARTIST -> SearchFilter.ARTISTS
                        BrowseType.ALBUM -> SearchFilter.ALBUMS
                        else -> SearchFilter.PLAYLISTS
                    }
                    withTimeoutOrNull(6_000) {
                        YtMusicRepository.search(query, filter)
                            .getOrNull()
                            ?.filterIsInstance<SearchResult.Browse>()
                            ?.map { it.item }
                    }?.let { items ->
                        selectEntityFallbackCandidate(items, spec, failedBrowseId)
                    }
                }
            }
            val streaming = async {
                if (offline || spec.type == BrowseType.PLAYLIST) {
                    emptyList()
                } else {
                    withTimeoutOrNull(6_000) {
                        YtMusicRepository.search(query, SearchFilter.SONGS)
                            .getOrNull()
                            .orEmpty()
                            .mapNotNull { row ->
                                when (row) {
                                    is SearchResult.TopTrack -> row.song
                                    is SearchResult.Track -> row.song
                                    is SearchResult.Browse -> null
                                }
                            }
                    }.orEmpty()
                }
            }
            val local = async(Dispatchers.IO) {
                runCatching { LocalMediaRepository.getLocalMusic(context) }
                    .getOrDefault(emptyList())
            }
            val downloaded = async(Dispatchers.IO) {
                if (spec.type == BrowseType.PLAYLIST) {
                    // Only a downloaded collection of exactly this title may
                    // stand in for the playlist; loose downloads are never
                    // guessed into it.
                    Downloads.collections.value.values
                        .filter {
                            com.music.bitchord.data.model.isExactArtistMatch(it.title, spec.name)
                        }
                        .flatMap { collection ->
                            runCatching {
                                Downloads.getCollectionSongs(context, collection.id)
                            }.getOrDefault(emptyList())
                        }
                } else {
                    runCatching { Downloads.getDownloadedSongs(context) }
                        .getOrDefault(emptyList()) +
                        runCatching { AudioCache.cachedSongs().map { it.song } }
                            .getOrDefault(emptyList())
                }
            }

            candidate.await()?.let { hit ->
                if (spec.type == BrowseType.ARTIST) {
                    val page = withTimeoutOrNull(10_000) {
                        YtMusicRepository.artistPage(hit.browseId).getOrNull()
                    }
                    val validSongs = page?.songs?.filterValidDuration().orEmpty()
                    if (page != null && validSongs.isNotEmpty()) {
                        val resolvedName = page.name?.takeIf { it.isNotBlank() } ?: hit.title
                        val artwork = page.thumbnailUrl ?: hit.thumbnailUrl
                        if (!artwork.isNullOrBlank()) {
                            com.music.bitchord.data.ArtistAvatarCache.put(
                                resolvedName,
                                artwork,
                                hit.browseId,
                            )
                        }
                        return@coroutineScope EntityFallbackResult(
                            songs = validSongs,
                            browseId = hit.browseId,
                            sections = page.sections,
                            name = resolvedName,
                            artwork = artwork,
                            description = page.description,
                            subscriberCountText = page.subscriberCountText,
                            monthlyListenerCount = page.monthlyListenerCount,
                            subscription = page.subscription,
                        )
                    }
                } else {
                    val page = withTimeoutOrNull(10_000) {
                        YtMusicRepository.browseSongs(hit.browseId).getOrNull()
                    }
                    val validSongs = page?.songs?.filterValidDuration().orEmpty()
                    if (page != null && validSongs.isNotEmpty()) {
                        page.owned?.let { setPlaylistOwned(hit.browseId, it) }
                        val artwork = page.header?.thumbnailUrl ?: hit.thumbnailUrl
                        return@coroutineScope EntityFallbackResult(
                            songs = validSongs.withArtwork(artwork),
                            browseId = hit.browseId,
                            name = page.header?.title?.takeIf { it.isNotBlank() } ?: hit.title,
                            subtitle = page.header?.subtitle?.takeIf { it.isNotBlank() }
                                ?: hit.subtitle.takeIf { it.isNotBlank() },
                            artwork = artwork,
                            description = page.description,
                            library = page.library,
                            continuation = page.continuation,
                            suggested = page.suggested.filterValidDuration().withArtwork(artwork),
                        )
                    }
                }
            }

            val tracks = mergeFallbackTracks(
                spec = spec,
                local = local.await(),
                downloaded = downloaded.await(),
                streaming = streaming.await() +
                    com.music.bitchord.data.stats.RecentPlays.songs.value,
                limit = if (spec.type == BrowseType.ARTIST) 50 else 100,
            ).filterValidDuration()
            if (tracks.isEmpty()) {
                null
            } else {
                EntityFallbackResult(songs = tracks, name = spec.name)
            }
        }
    }

    fun openDetail(
        browseId: String,
        title: String,
        subtitle: String = "",
        thumbnailUrl: String? = null,
        type: BrowseType = BrowseType.OTHER,
        /**
         * Set when this page must never dead-end: if [browseId] is a
         * synthetic fallback id, fails, or returns no tracks, the page
         * resolves the named entity through search or populates itself
         * from matching local/downloaded/streaming tracks instead of
         * showing an error. Derived automatically for a titled
         * artist/album/playlist page and re-derived from a synthetic id,
         * so direct callers are covered too; pass it to carry seed songs
         * or a hint the subtitle doesn't state.
         */
        fallbackSpec: FallbackSpec? = null,
    ) {
        // A fast double tap used to push two identical loading pages and launch
        // two identical browse requests. Besides wasting the connection, both
        // completions then raced to update every matching browse id in the
        // stack. The page is pushed synchronously, so this closes that window
        // without suppressing a deliberate revisit after the first page loads.
        if (_detailStack.value.lastOrNull()?.let {
                it.browseId == browseId && it.songs is UiState.Loading
            } == true
        ) return
        if (browseId.startsWith(SPOTIFY_PAGE_PREFIX)) {
            openSpotifyPage(browseId, title, subtitle, thumbnailUrl)
            return
        }
        val resolved = when {
            browseId.startsWith(ARTIST_FALLBACK_PAGE_PREFIX) -> BrowseType.ARTIST
            browseId.startsWith(ALBUM_FALLBACK_PAGE_PREFIX) -> BrowseType.ALBUM
            browseId.startsWith(PLAYLIST_FALLBACK_PAGE_PREFIX) -> BrowseType.PLAYLIST
            else -> browseTypeOf(browseId, type)
        }
        // A synthetic id carries no page behind it, but reopening one (from
        // "Playing from", say) arrives with only the id and the entity's
        // name as its title, so the spec is re-derived here rather than
        // depending on the first caller. A direct artist/album/playlist
        // page derives one from its own title/subtitle, so a dead id
        // rescues itself the same way. Device folders, Spotify pages and
        // generated collections are excluded: their titles ("Downloads",
        // a mix name) are not entities a search may stand in for.
        val spec = fallbackSpec
            ?: fallbackSpecFromSyntheticId(browseId, title, subtitle)
            ?: title.trim().takeIf {
                it.isNotEmpty() &&
                    resolved != BrowseType.OTHER &&
                    !browseId.startsWith("local:") &&
                    !browseId.startsWith("smart:") &&
                    !browseId.startsWith("app:") &&
                    !browseId.startsWith("addons:")
            }?.let { name ->
                FallbackSpec(
                    type = resolved,
                    name = name,
                    artistHint = artistHintFromSubtitle(subtitle, resolved),
                )
            }
        val initialThumb = if (resolved == BrowseType.ARTIST) {
            com.music.bitchord.data.ArtistAvatarCache.get(title) ?: thumbnailUrl
        } else {
            thumbnailUrl
        }
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = initialThumb,
            songs = UiState.Loading,
            type = resolved,
        )
        guardedScope.launch {
            var sections = emptyList<HomeShelf>()
            // Callers that open an artist from a track — the player, the
            // long-press menu — only have that track's cover art and its full
            // credit ("A, B & C") to hand, so the page swaps in the artist's
            // own picture and name once they arrive.
            var artwork: String? = null
            var name: String? = null
            /**
             * The credit line, when the page had to supply its own.
             *
             * Only a link tapped outside the app arrives with neither — see
             * [com.music.bitchord.playback.MusicLink]. Every other caller was
             * looking at a card that already said this.
             */
            var credit: String? = null
            /** Set when the track list carries on past its first response. */
            var more: String? = null
            /** Tracks YouTube offers to round the playlist out — see [DetailPage.suggestedSongs]. */
            var suggested: List<Song> = emptyList()
            /** Whether this release is already saved — see [DetailPage.library]. */
            var library: LibraryState? = null
            /** YouTube's own "About" blurb — see [DetailPage.description]. */
            var description: String? = null
            /** Artist header stats — see [DetailPage.subscriberCountText]. */
            var subscriberCountText: String? = null
            var monthlyListenerCount: String? = null
            /** Whether this artist is subscribed to — see [DetailPage.subscription]. */
            var subscription: SubscriptionState? = null
            val localPlaylist = com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(browseId)
            val remote = remoteLibrary(browseId)
            // A release downloaded whole and opened by its YouTube id — the
            // Playlists shelf, a search hit — used to wait on the network for
            // tracks already on the device, and showed an error with no
            // connection at all. Its downloaded copy goes up first; the
            // online listing replaces it if and when that arrives.
            val onDevice = if (localPlaylist == null && remote == null && !browseId.startsWith("local:")) {
                downloadedCopyOf(browseId)
            } else {
                emptyList()
            }
            if (onDevice.isNotEmpty()) {
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId && it.songs is UiState.Loading) it.copy(songs = UiState.Success(onDevice)) else it
                }
            }
            if (localPlaylist != null) {
                name = localPlaylist.title
                credit = getApplication<Application>().getString(R.string.local_playlist_subtitle, localPlaylist.songs.size)
                artwork = localPlaylist.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
            }
            val local = localPageState(browseId)
            // Swapped for the real browse id if the fallback below
            // resolves one through search.
            var pageBrowseId = browseId
            var state: UiState<List<Song>> = when {
                local != null -> local
                AppSettings.isOffline -> {
                    if (onDevice.isNotEmpty()) UiState.Success(onDevice)
                    else UiState.Error(text(R.string.offline_mode))
                }
                // No page behind this id to ask; the fallback below is
                // the whole load.
                isEntityFallbackPageId(browseId) ->
                    UiState.Error(text(R.string.no_tracks_here))
                resolved == BrowseType.ARTIST -> {
                    YtMusicRepository.artistPage(browseId).fold(
                        onSuccess = { page ->
                            sections = page.sections
                            val resolvedName = page.name?.takeIf { it.isNotBlank() } ?: title
                            name = resolvedName
                            artwork = page.thumbnailUrl
                                ?: com.music.bitchord.data.ArtistAvatarCache.get(resolvedName)
                            description = page.description
                            subscriberCountText = page.subscriberCountText
                            monthlyListenerCount = page.monthlyListenerCount
                            subscription = page.subscription
                            if (!page.name.isNullOrBlank() && !page.thumbnailUrl.isNullOrBlank()) {
                                com.music.bitchord.data.ArtistAvatarCache.put(page.name, page.thumbnailUrl, browseId)
                            }
                            val validSongs = page.songs.filterValidDuration()
                            if (validSongs.isEmpty()) {
                                UiState.Error(text(R.string.no_tracks_here))
                            } else {
                                // Preserve each track's authoritative artwork & artist metadata
                                UiState.Success(validSongs)
                            }
                        },
                        onFailure = { UiState.Error(it.friendly()) },
                    )
                }
                else -> {
                    YtMusicRepository.browseSongs(browseId).fold(
                        onSuccess = { page ->
                            // Free here — the page that returned these rows is
                            // the one thing that states who made the playlist,
                            // so its own menu never has to go and ask. Recorded
                            // even when the listing came back empty.
                            page.owned?.let { setPlaylistOwned(browseId, it) }
                            // Only for the caller that had nothing: a card's own
                            // title is what the user just tapped, and must not
                            // be swapped for the header's wording underneath them.
                            page.header?.let { header ->
                                if (title.isBlank()) name = header.title
                                // Album cards often only carry the artist, while
                                // the page header also carries the release year.
                                // Prefer that richer line so the year appears
                                // directly below the artist on the album page.
                                if (resolved == BrowseType.ALBUM && header.subtitle.isNotBlank()) {
                                    credit = header.subtitle
                                } else if (subtitle.isBlank()) {
                                    credit = header.subtitle
                                }
                                if (thumbnailUrl == null) artwork = header.thumbnailUrl
                            }
                            description = page.description
                            val validSongs = page.songs.filterValidDuration()
                            if (validSongs.isEmpty()) {
                                UiState.Error(text(R.string.no_tracks_here))
                            } else {
                                more = page.continuation
                                suggested = page.suggested.filterValidDuration().withArtwork(thumbnailUrl ?: artwork)
                                library = page.library
                                UiState.Success(validSongs.withArtwork(thumbnailUrl ?: artwork))
                            }
                        },
                        onFailure = { UiState.Error(it.friendly()) },
                    )
                }
            }
            // A named entity must never dead-end: a missing, failed or
            // empty page resolves through search, or populates itself from
            // matching local/downloaded/streaming tracks, instead of
            // landing on the error above. Only when even that finds
            // nothing does the page say so — in place, naming what was
            // asked for, never as a toast over whatever is underneath.
            if (state is UiState.Error && spec != null) {
                val fallback = resolveEntityFallback(spec, browseId)
                if (fallback != null) {
                    state = UiState.Success(fallback.songs)
                    fallback.browseId?.let { pageBrowseId = it }
                    sections = fallback.sections
                    name = fallback.name ?: name
                    credit = fallback.subtitle ?: credit
                    artwork = fallback.artwork ?: artwork
                    description = fallback.description ?: description
                    subscriberCountText =
                        fallback.subscriberCountText ?: subscriberCountText
                    monthlyListenerCount =
                        fallback.monthlyListenerCount ?: monthlyListenerCount
                    subscription = fallback.subscription ?: subscription
                    library = fallback.library ?: library
                    more = fallback.continuation ?: more
                    suggested = fallback.suggested.ifEmpty { suggested }
                } else if (onDevice.isEmpty()) {
                    state = UiState.Error(text(R.string.couldnt_find, spec.name))
                }
            }
            // Update by id — the user may have pushed another page meanwhile.
            // A page showing its downloaded copy takes only a real listing: a
            // failed or empty fetch leaves the downloaded tracks up.
            _detailStack.value = _detailStack.value.map {
                if (it.browseId == browseId &&
                    (it.songs is UiState.Loading || (onDevice.isNotEmpty() && state is UiState.Success))
                ) {
                    it.copy(
                        browseId = pageBrowseId,
                        songs = state,
                        sections = sections,
                        thumbnailUrl = artwork ?: it.thumbnailUrl,
                        title = name ?: it.title,
                        subtitle = credit ?: it.subtitle,
                        suggestedSongs = suggested,
                        continuation = more,
                        library = library,
                        description = description,
                        subscriberCountText = subscriberCountText,
                        monthlyListenerCount = monthlyListenerCount,
                        subscription = subscription,
                    )
                } else {
                    it
                }
            }
            // Only once the first page is on screen: [fillIn] appends to it,
            // and has nothing to append to before this.
            more?.let { fillIn(pageBrowseId, it, thumbnailUrl ?: artwork) }
        }
    }

    /**
     * A Spotify playlist opened as an ordinary playlist page.
     *
     * Spotify's rows go up as soon as they are read, each marked as still
     * waiting on its YouTube Music version (see [isMatchPending]); the matches
     * then arrive in order and swap the rows in place, so the page is usable
     * before the last song has been found.
     */
    private fun openSpotifyPage(browseId: String, title: String, subtitle: String, thumbnailUrl: String?) {
        _detailStack.value += DetailPage(
            browseId = browseId,
            title = title,
            subtitle = subtitle,
            thumbnailUrl = thumbnailUrl,
            songs = UiState.Loading,
            type = BrowseType.PLAYLIST,
        )
        guardedScope.launch {
            val playlistId = browseId.removePrefix(SPOTIFY_PAGE_PREFIX)
            fun open() = _detailStack.value.any { it.browseId == browseId }
            fun setSongs(songs: UiState<List<Song>>) {
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId) it.copy(songs = songs) else it
                }
            }
            // The list only had a thumbnail; the full-size cover replaces it
            // once this page has asked for it.
            launch {
                val cover = runCatching { SpotifyLibrary.cover(playlistId) }.getOrNull() ?: return@launch
                _detailStack.value = _detailStack.value.map {
                    if (it.browseId == browseId) it.copy(thumbnailUrl = cover) else it
                }
            }
            // A Spotify page that cannot be read still names a playlist:
            // resolve it by title (exact search hit, or a downloaded
            // collection of that title) before giving up in place.
            suspend fun fallbackOrError() {
                val spec = FallbackSpec(
                    type = BrowseType.PLAYLIST,
                    name = title,
                    artistHint = artistHintFromSubtitle(subtitle, BrowseType.PLAYLIST)
                        ?.takeUnless { it.equals(text(R.string.spotify), ignoreCase = true) },
                )
                val fallback = title.takeIf { it.isNotBlank() }
                    ?.let { resolveEntityFallback(spec, browseId) }
                if (fallback != null) {
                    _detailStack.value = _detailStack.value.map {
                        if (it.browseId == browseId) {
                            it.copy(
                                browseId = fallback.browseId ?: it.browseId,
                                songs = UiState.Success(fallback.songs),
                                thumbnailUrl = fallback.artwork ?: it.thumbnailUrl,
                            )
                        } else {
                            it
                        }
                    }
                } else {
                    setSongs(UiState.Error(text(R.string.couldnt_find, title)))
                }
            }
            val tracks = runCatching {
                SpotifyLibrary.tracks(playlistId) { soFar ->
                    setSongs(UiState.Success(soFar.map { it.asPendingSong() }))
                }
            }.getOrNull()
            if (tracks == null) {
                fallbackOrError()
                return@launch
            }
            if (tracks.isEmpty()) {
                fallbackOrError()
                return@launch
            }
            val gate = Semaphore(SPOTIFY_MATCH_PARALLELISM)
            coroutineScope {
                tracks.forEachIndexed { index, track ->
                    launch {
                        gate.withPermit {
                            if (!open()) return@withPermit
                            val match = runCatching { SpotifyImporter.matchTrack(track) }.getOrNull()
                            val found = match?.copy(
                                thumbnailUrl = match.thumbnailUrl ?: track.imageUrl,
                                isrc = track.isrc?.takeIf { it.isNotBlank() } ?: match.isrc,
                            ) ?: track.asPendingSong().let {
                                it.copy(videoId = SPOTIFY_MISSING_PREFIX + track.id)
                            }
                            _detailStack.value = _detailStack.value.map { page ->
                                val list = (page.songs as? UiState.Success<List<Song>>)?.data
                                if (page.browseId == browseId && list != null && index < list.size) {
                                    page.copy(songs = UiState.Success(list.toMutableList().also { it[index] = found }))
                                } else page
                            }
                        }
                    }
                }
            }
        }
    }

    private fun SpotifyTrack.asPendingSong() = Song(
        videoId = SPOTIFY_PENDING_PREFIX + id,
        title = title,
        artist = artist,
        thumbnailUrl = imageUrl,
        durationText = durationMs.takeIf { it > 0 }?.let { ms ->
            "%d:%02d".format(ms / 60000, ms / 1000 % 60)
        },
        albumName = album,
        isrc = isrc,
    )

    /**
     * Pushes one album, playlist or artist out of a device folder as a page of
     * its own, with the rows the folder already had in hand — so it opens on
     * its tracks rather than on a skeleton while the folder is read again.
     * [reloadLocalDetail] keeps it current from there, like any `local:` page.
     */
    fun openLocalGroup(group: LocalGroup) {
        if (_detailStack.value.lastOrNull()?.browseId == group.browseId) return
        val validSongs = group.songs.filterValidDuration()
        _detailStack.value += DetailPage(
            browseId = group.browseId,
            title = group.title,
            subtitle = group.subtitle,
            thumbnailUrl = group.thumbnailUrl,
            songs = if (validSongs.isEmpty()) UiState.Error(text(R.string.no_tracks_here)) else UiState.Success(validSongs),
            type = group.type,
        )
    }

    fun reloadLocalDetail(browseId: String) {
        guardedScope.launch {
            val state = localPageState(browseId) ?: return@launch
            _detailStack.value = _detailStack.value.map {
                if (it.browseId == browseId) {
                    it.copy(songs = state)
                } else it
            }
        }
    }

    /**
     * The listing behind a page whose tracks come from this device or a file
     * server rather than YouTube — a device folder, a release downloaded whole,
     * a playlist in the app's own store, a remote library, or one album or
     * artist grouped out of a folder — or null for every other page.
     *
     * The one place each of those is read, so opening a page, refreshing it
     * and queueing it from a menu can't disagree about what is on it.
     */
    private suspend fun localPageState(browseId: String): UiState<List<Song>>? {
        // A synthetic fallback id has no listing of its own to read; the
        // page loader and collectSongs resolve it through
        // resolveEntityFallback, which can also swap in the real id and
        // sections a bare track list here could not.
        if (isEntityFallbackPageId(browseId)) return null
        val context = getApplication<Application>()
        fun nonEmpty(songs: List<Song>, empty: () -> String): UiState<List<Song>> =
            if (songs.isEmpty()) UiState.Error(empty()) else UiState.Success(songs)

        com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(browseId)?.let { playlist ->
            return nonEmpty(playlist.songs.filterValidDuration()) { text(R.string.spotify_import_empty_playlist) }
        }
        remoteLibrary(browseId)?.let { return remoteSongsState(it) }
        LocalGroups.folderOf(browseId)?.let { folderId ->
            // Read off a fresh listing of the folder it came from: a grouping
            // has nothing of its own to read, and whatever the folder says
            // when it can't be listed is what this page says too.
            return when (val folder = localPageState(folderId)) {
                is UiState.Success -> nonEmpty(LocalGroups.songsOf(browseId, folder.data)) { text(R.string.no_tracks_here) }
                null -> UiState.Error(text(R.string.no_tracks_here))
                else -> folder
            }
        }
        return when {
            browseId == OFFLINE_STAR_BROWSE_ID -> {
                // Resolved fresh from Downloads + Local Music, so a file
                // deleted since it was starred drops out of the playlist
                // (its record stays, ready to revive on re-download) and a
                // cached copy never stands in for the permanent file.
                val snapshot = readOfflineHome()
                nonEmpty(snapshot.starred) { text(R.string.offline_star_empty) }
            }
            Downloads.recordIdOf(browseId) != null ->
                nonEmpty(downloadedPlaylist(browseId)) { text(R.string.downloaded_playlist_empty) }
            browseId == "local:downloads" -> {
                // Opening Downloads reconciles the registry against
                // Music/UMtify first, and the list is that reconciled set
                // as-is — no duration filter or title dedup on top, or the
                // list and the Library count (and the folder) disagree.
                val songs = runCatching {
                    Downloads.reconcileIfStale(context)
                }.getOrDefault(emptyList())
                nonEmpty(songs) { "No downloaded tracks" }
            }
            browseId == CACHE_FOLDER_BROWSE_ID -> cachedSongsState()
            browseId == "local:all" -> {
                val hasPerm = LocalMediaRepository.hasStoragePermission(context)
                val hasCustom = LocalMediaRepository.hasCustomFolders()
                if (!hasPerm && !hasCustom && !AppSettings.scanAllAudioFolders.value) {
                    UiState.Error(text(R.string.storage_required_read))
                } else {
                    val songs = runCatching { LocalMediaRepository.getLocalMusic(context) }.getOrDefault(emptyList())
                        .filterValidDuration()
                    nonEmpty(songs) { text(R.string.no_local_audio_found) }
                }
            }
            else -> null
        }
    }

    /**
     * The tracks of the downloaded playlist [browseId] names that are still on
     * disk, in the order the playlist had.
     *
     * The download record already names those files, so opening this page must
     * not scan every unrelated download first. [Downloads.getCollectionSongs]
     * verifies only this collection and still collapses aliases that point to
     * the same saved file.
     *
     * Empty is the honest answer for a record whose files have all been deleted
     * from under it, and callers turn that into an empty-state message rather than
     * into a blank page.
     */
    private suspend fun downloadedPlaylist(browseId: String): List<Song> {
        val id = Downloads.recordIdOf(browseId) ?: return emptyList()
        return Downloads.getCollectionSongs(getApplication(), id)
            .filter { com.music.bitchord.data.model.SongContentFilter.isAllowed(it) }
    }

    /**
     * The downloaded copy of the release YouTube calls [browseId], if there
     * is one. A playlist is filed under whichever id it was downloaded from,
     * which may or may not carry the `VL` its page id does.
     */
    private suspend fun downloadedCopyOf(browseId: String): List<Song> {
        val bare = browseId.removePrefix("VL")
        val id = Downloads.collections.value.keys.firstOrNull { it.removePrefix("VL") == bare } ?: return emptyList()
        return Downloads.getCollectionSongs(getApplication(), id)
            .filter { com.music.bitchord.data.model.SongContentFilter.isAllowed(it) }
    }

    /**
     * The Cached songs folder: the YouTube and JioSaavn tracks the song cache
     * is holding, most recently played first. See [AudioCache.cachedSongs].
     */
    private suspend fun cachedSongsState(): UiState<List<Song>> {
        val songs = AudioCache.cachedSongs()
            .map { it.song }
            .filter { com.music.bitchord.data.model.SongContentFilter.isAllowed(it) }
        return if (songs.isEmpty()) UiState.Error(text(R.string.cached_songs_empty)) else UiState.Success(songs)
    }

    /**
     * Follows a detail page's continuations in the background, appending each
     * page to what is already being read.
     *
     * A playlist of a few hundred tracks is several round trips, and taking
     * them before showing anything meant a spinner for all of them. Growing
     * the list underneath the reader is also what makes it safe to keep
     * following continuations however deep the playlist runs — nobody is
     * waiting on the last one — so a playlist past YouTube's ~1000-track,
     * ten-page shelf still loads to the end instead of stopping there.
     *
     * Stops the moment the page leaves the stack: there is no one to append
     * for. A page that adds nothing new (below) is the other exit, for a feed
     * that loops back on itself instead of running dry.
     */
    private fun fillIn(browseId: String, token: String, artworkFallback: String?) {
        fillInJobs[browseId]?.cancel()
        fillInJobs[browseId] = guardedScope.launch {
            // Publish and draw the first response before spending the shared
            // connection on page two. On a long playlist the continuation can
            // otherwise start in the same main-loop turn as the state update,
            // making a ready first screen feel as if it were still loading.
            delay(150)
            var next: String? = token
            while (next != null) {
                val fetched = YtMusicRepository.moreSongs(next).getOrNull() ?: return@launch
                // Repository calls may finish after cancellation. Do not let
                // an in-flight UI page append after the playback service has
                // taken the continuation over.
                currentCoroutineContext().ensureActive()
                // The same page can be on the stack twice (opened again from
                // inside itself). One walk per browseId grows every copy; a
                // second walk replaces the first, so each copy merges by key
                // and only takes a token from a page that taught it something.
                val stack = _detailStack.value
                if (stack.none { it.browseId == browseId }) return@launch
                var progressed = false
                val updated = stack.map { current ->
                    if (current.browseId != browseId) return@map current
                    val existing = (current.songs as? UiState.Success)?.data ?: return@map current
                    val known = existing.mapTo(HashSet()) { it.contextEntryKey() }
                    val added = fetched.songs
                        .filterValidDuration()
                        .filter { known.add(it.contextEntryKey()) }
                        .withArtwork(artworkFallback)
                    val knownVideoIds = (existing + added).mapTo(HashSet()) { it.videoId }
                    // Suggestions can arrive on a later page than the real
                    // tracks, once the playlist's own continuation runs dry —
                    // see parsePlaylistShelf — so they're tracked separately
                    // rather than folded into [known].
                    val knownSuggested = current.suggestedSongs.mapTo(HashSet()) { it.videoId }
                    val addedSuggested = fetched.suggested
                        .filterValidDuration()
                        .filter { it.videoId !in knownVideoIds && knownSuggested.add(it.videoId) }
                        .withArtwork(artworkFallback)
                    if (added.isEmpty() && addedSuggested.isEmpty()) return@map current
                    progressed = true
                    current.copy(
                        songs = UiState.Success(existing + added),
                        suggestedSongs = current.suggestedSongs + addedSuggested,
                        continuation = fetched.continuation,
                    )
                }
                // A page with nothing new for any copy means the feed has looped
                // back rather than run dry with a token still attached.
                if (!progressed) return@launch
                _detailStack.value = updated
                next = fetched.continuation
            }
        }.also { job ->
            job.invokeOnCompletion {
                if (fillInJobs[browseId] === job) fillInJobs.remove(browseId)
            }
        }
    }

    /**
     * Applies the service-owned canonical context to its matching open page.
     *
     * The service only materialises a small queue window, while its registry
     * keeps the complete canonical list. Mirroring that registry here avoids a
     * page that appears to stop growing as soon as playback starts.
     */
    private fun applyBoundedContextSnapshot(snapshot: BoundedContextRequests.Snapshot) {
        val browseId = snapshot.request.source.id ?: return
        val stack = _detailStack.value
        val index = stack.indexOfLast { it.browseId == browseId }
        if (index < 0) return
        val page = stack[index]
        if (page.type != BrowseType.ALBUM &&
            page.type != BrowseType.PLAYLIST &&
            page.type != BrowseType.ARTIST
        ) {
            return
        }
        // Exactly one loader walks the continuation. While the service owns
        // it the page's own fill-in stops; when the service gives up (or never
        // took it — a party, a Cast race) the page resumes from the newest token.
        if (snapshot.serviceOwned) {
            if (snapshot.continuationToken != null) fillInJobs.remove(browseId)?.cancel()
        } else if (snapshot.released && snapshot.continuationToken != null &&
            fillInJobs[browseId]?.isActive != true
        ) {
            fillIn(browseId, snapshot.continuationToken, page.thumbnailUrl)
        }
        val existing = (page.songs as? UiState.Success)?.data ?: return
        val known = existing.mapTo(HashSet()) { it.contextEntryKey() }
        val added = snapshot.songs
            .filter { known.add(it.contextEntryKey()) }
            .withArtwork(page.thumbnailUrl)
        // Never move the page's token backwards: a page whose own fill-in is
        // ahead of the service would otherwise hand a later tap a token for
        // songs it already has, which the registry rejects as a duplicate page.
        val continuation = if (snapshot.songs.size >= existing.size) snapshot.continuationToken else page.continuation
        if (added.isEmpty() && page.continuation == continuation) return
        _detailStack.value = stack.toMutableList().also {
            it[index] = page.copy(
                songs = UiState.Success(existing + added),
                continuation = continuation,
            )
        }
    }

    /**
     * Returns the newest page snapshot for a bounded playback handoff. The
     * page's own fill-in keeps running until the service reports that it has
     * taken the continuation over (see [applyBoundedContextSnapshot]); the
     * tap may yet go down another path, and cancelling here left the page
     * permanently cut short whenever it did.
     */
    fun takePlaybackContext(browseId: String): DetailPage? {
        val stack = _detailStack.value
        val index = stack.indexOfLast { it.browseId == browseId }
        if (index < 0) return null
        val mirrored = BoundedContextRequests.snapshot.value
            ?.takeIf { it.request.source.id == browseId }
        if (mirrored != null) {
            applyBoundedContextSnapshot(mirrored)
            return _detailStack.value.getOrNull(index)
        }
        return stack[index]
    }

    /**
     * An album's track listing doesn't repeat the cover on every row — the
     * page carries it once — so rows arrive with no artwork and stay blank
     * through to the queue and the notification. Fall back to the page's.
     */
    private fun List<Song>.withArtwork(fallback: String?): List<Song> {
        if (fallback == null) return this
        return map { if (it.thumbnailUrl == null) it.copy(thumbnailUrl = fallback) else it }
    }

    /**
     * Home and Explore cards don't say what they point at, and an artist
     * fetched as an album only yields the five songs on its landing page.
     * YouTube's browse ids are prefixed by kind, so use that.
     *
     * Public because the long-press menus ask the same question of a card
     * before offering to queue what is behind it — an artist is not a running
     * order, so it gets no queue actions.
     */
    fun browseTypeOf(browseId: String, fallback: BrowseType = BrowseType.OTHER): BrowseType =
        Companion.browseTypeOf(browseId, fallback)

    /**
     * Every track behind an album or playlist, handed to [onResult] once it is
     * all in.
     *
     * What a long-press on a card is acting on. A card has nothing but a browse
     * id — its page was never opened, so there is no track list anywhere to
     * read — and "add this album to the queue" means the whole album, so this
     * follows continuations to the end rather than taking the first page.
     *
     * Runs in [viewModelScope], not the caller's: the sheet the tap came from
     * closes immediately, and a three-hundred-track playlist must not be
     * abandoned halfway because of it.
     */
    fun collectSongs(
        browseId: String,
        artworkFallback: String? = null,
        /**
         * The entity behind a synthetic fallback id (or a dead real one),
         * so queueing/downloading it resolves by name exactly as opening
         * its page does. Re-derived from a synthetic id when not passed.
         */
        fallbackSpec: FallbackSpec? = null,
        onResult: (Result<List<Song>>) -> Unit,
    ) {
        guardedScope.launch {
            val spec = fallbackSpec
                ?: fallbackSpecFromSyntheticId(browseId, title = "", subtitle = null)
            val result = when {
                // No page behind a synthetic id to ask; the resolver is
                // the whole listing, seeds and device tracks included.
                isEntityFallbackPageId(browseId) && spec != null ->
                    resolveEntityFallback(spec, browseId)
                        ?.let { Result.success(it.songs) }
                        ?: Result.failure(
                            IllegalStateException(text(R.string.couldnt_find, spec.name)),
                        )
                else -> when (val local = localPageState(browseId)) {
                    is UiState.Success -> Result.success(local.data)
                    is UiState.Error -> Result.failure(IllegalStateException(local.message))
                    UiState.Loading -> Result.failure(IllegalStateException(text(R.string.no_tracks_here)))
                    null -> YtMusicRepository.allSongs(browseId).recoverCatching { error ->
                        // A dead real id with a name behind it queues what
                        // the name resolves to, not an error.
                        if (spec == null) throw error
                        resolveEntityFallback(spec, browseId)?.songs
                            ?: throw IllegalStateException(
                                text(R.string.couldnt_find, spec.name),
                            )
                    }
                }
            }
            onResult(result.map { it.withArtwork(artworkFallback) })
        }
    }

    /** Pops one page; returns false when there was nothing to pop. */
    fun closeDetail(): Boolean {
        val stack = _detailStack.value
        if (stack.isEmpty()) return false
        _detailStack.value = stack.dropLast(1)
        return true
    }

    /**
     * Loads the channel list, unless it is already in hand.
     *
     * @param force refetch even if it is — after a switch, since the list
     *   itself reports which channel is active.
     */
    fun loadChannels(force: Boolean = false) {
        if (!_signedIn.value) return
        if (_channelsLoading.value) return
        if (!force && _channels.value.isNotEmpty()) return
        guardedScope.launch {
            _channelsLoading.value = true
            YtMusicRepository.accountChannels()
                .onSuccess {
                    _channels.value = it
                    persistDetectedProfiles(it)
                }
            _channelsLoading.value = false
        }
    }

    /**
     * Acts as [channel] from here on.
     *
     * Everything already on screen belongs to the channel being left — its
     * library, its hearts, its playlists — so the switch clears them and
     * refetches rather than letting the new identity's pages arrive one at a
     * time on top of the old one's.
     */
    fun selectChannel(channel: AccountChannel) {
        val accountId = _activeAccountId.value ?: return
        val profile = YouTubeProfile(
            profileId = profileId(channel.pageId, channel.dataSyncId, channel.name),
            name = channel.name, handle = channel.subtitle, avatar = channel.thumbnailUrl,
            pageId = channel.pageId, dataSyncId = channel.dataSyncId,
            isBrandAccount = channel.pageId != null,
        )
        selectProfile(accountId, profile.profileId, profile)
    }

    /**
     * A session lifted out of the in-app browser — a fresh sign-in, or the same
     * login now pointed at a different channel.
     *
     * One path for both because they differ in exactly one thing: whether the
     * cookie is new. What follows — adopt the identity the captured page
     * reported, remember it, and refetch everything that belongs to a listener
     * — is the same work either way.
     */
    fun onWebSession(
        session: CapturedSession,
        mode: WebSessionMode,
        onComplete: (Boolean) -> Unit = {},
    ) {
        if (!session.loggedIn) {
            onComplete(false)
            return
        }
        val oldAccountId = _activeAccountId.value
        val oldProfileId = _activeProfileId.value
        val generation = authValidationGeneration.incrementAndGet()
        guardedScope.launch {
          var committed = false
          var installed = false
          try {
            // Identity is about to change under validation: drop the
            // old listener's search cache/rows and cancel in-flight
            // search work BEFORE the candidate cookie is installed,
            // so nothing old renders or publishes during the
            // validation window and no old query can be credited to
            // the candidate identity. First sign-in keeps guest
            // history; a switch clears it like any identity change.
            clearSearchCache(clearHistory = oldAccountId != null)
            // Validate the exact cookie/profile pair before installing
            // or writing any of it, through a request that carries the
            // candidate identity explicitly. Installing first meant
            // concurrent requests acted as the unvalidated candidate,
            // and a half-finished channel chooser became a durable
            // broken "Personal" account.
            val account = withTimeoutOrNull(20_000L) {
                var result = YtMusicRepository.accountWith(
                    cookie = session.cookie,
                    pageId = session.pageId,
                    dataSyncId = session.dataSyncId,
                    authUser = session.authUser,
                    visitorData = session.visitorData,
                    clientVersion = session.clientVersion,
                )
                if (result.isFailure) {
                    delay(750L)
                    result = YtMusicRepository.accountWith(
                        cookie = session.cookie,
                        pageId = session.pageId,
                        dataSyncId = session.dataSyncId,
                        authUser = session.authUser,
                        visitorData = session.visitorData,
                        clientVersion = session.clientVersion,
                    )
                }
                result.getOrNull()
            }
            if (account == null ||
                generation != authValidationGeneration.get()
            ) {
                onComplete(false)
                return@launch
            }

            // A channel switch is another identity under the same Google
            // login, never a new Google account. For a fresh sign-in, matching
            // a non-empty email upgrades the existing entry instead of adding
            // a duplicate after cookies rotate.
            val accountId = when (mode) {
                WebSessionMode.SWITCH_CHANNEL -> oldAccountId
                WebSessionMode.SIGN_IN -> authStore.sessions.firstOrNull {
                    account.email.isNotBlank() && it.email.equals(account.email, ignoreCase = true)
                }?.accountId ?: sessionId(session.cookie, null)
            }
            if (accountId == null ||
                generation != authValidationGeneration.get()
            ) {
                onComplete(false)
                return@launch
            }
            val previous = authStore.sessions.firstOrNull { it.accountId == accountId }
            val selectedProfileId = profileId(session.pageId, session.dataSyncId, account.name)
            val profile = YouTubeProfile(
                profileId = selectedProfileId,
                name = account.name,
                handle = account.email,
                avatar = account.thumbnailUrl,
                pageId = session.pageId,
                dataSyncId = session.dataSyncId,
                authUser = session.authUser,
                isBrandAccount = session.pageId != null,
            )
            val hasRealIdentity = profile.pageId != null || profile.dataSyncId != null
            val profiles = previous?.profiles.orEmpty().filterNot { known ->
                known.profileId == profile.profileId ||
                    (hasRealIdentity && known.profileId.startsWith("profile:"))
            } + profile
            val stored = GoogleAccountSession(
                accountId = accountId,
                cookie = session.cookie,
                name = account.name,
                email = account.email,
                profiles = profiles,
                activeProfileId = profile.profileId,
            )

            // Validation passed: now install, then persist.
            Innertube.cookie = session.cookie
            installed = true
            Innertube.adoptSessionScope(
                pageId = session.pageId,
                dataSyncId = session.dataSyncId,
                authUser = session.authUser,
                visitorData = session.visitorData,
                clientVersion = session.clientVersion,
                loggedIn = true,
            )
            Innertube.selectChannel(session.pageId, session.dataSyncId, session.authUser)
            val wasSignedIn = _signedIn.value
            if (wasSignedIn) cacheCurrentListener()
            committed = true
            authStore.upsertSession(stored)
            authStore.cookie = session.cookie // legacy compatibility only
            _googleAccounts.value = authStore.sessions
            _activeAccountId.value = accountId
            _activeProfileId.value = profile.profileId
            _selectedChannelKey.value = profile.profileId
            _selectedChannelName.value = account.name
            _account.value = account
            _channels.value = emptyList()
            _signedIn.value = true

            // Every resolver verdict and personalised page belongs to the
            // identity that was active before validation succeeded.
            StreamResolver.onSessionChanged()
            if (wasSignedIn) clearListenerState() else clearSearchCache()
            reloadForAccount()
            loadChannels(force = true)
            onComplete(true)
          } catch (cancelled: kotlinx.coroutines.CancellationException) {
            onComplete(false)
            throw cancelled
          } finally {
            // Rejected, timed out, superseded or cancelled: the
            // candidate was installed in Innertube for validation and
            // must not stay there acting as the session. A superseded
            // validation does not restore — the newer identity owns
            // the install now.
            if (!committed && installed &&
                generation == authValidationGeneration.get()
            ) {
                restoreActiveSession(oldAccountId, oldProfileId)
            }
          }
        }
    }

    /** Put request signing back exactly as it was after a rejected candidate. */
    private fun restoreActiveSession(accountId: String?, selectedProfileId: String?) {
        val account = authStore.sessions.firstOrNull { it.accountId == accountId }
        val profile = account?.profiles?.firstOrNull { it.profileId == selectedProfileId }
        // Candidate-era search state goes first: rows/cache fetched
        // under the rejected identity must not stand for the
        // restored one. Setting the cookie back clears scope and
        // visitor (cookie setter), so the shell is re-read for the
        // restored session instead of keeping candidate scope.
        clearSearchCache(clearHistory = accountId != null)
        Innertube.cookie = account?.cookie
        Innertube.selectChannel(profile?.pageId, profile?.dataSyncId, profile?.authUser)
        StreamResolver.onSessionChanged()
    }

    /** Selects an identity without ever allowing a response to replace it. */
    fun selectProfile(accountId: String, selectedProfileId: String, supplied: YouTubeProfile? = null) {
        authValidationGeneration.incrementAndGet()
        val source = _googleAccounts.value.firstOrNull { it.accountId == accountId } ?: return
        val profile = supplied ?: source.profiles.firstOrNull { it.profileId == selectedProfileId } ?: return
        if (accountId == _activeAccountId.value && profile.profileId == _activeProfileId.value) return
        cacheCurrentListener()
        val index = source.profiles.indexOfFirst { it.profileId == profile.profileId }
        val updatedProfiles = if (index >= 0) {
            source.profiles.toMutableList().apply { set(index, profile) }
        } else {
            source.profiles + profile
        }
        val updated = source.copy(
            profiles = updatedProfiles,
            activeProfileId = profile.profileId,
        )
        authStore.upsertSession(updated)
        authStore.select(accountId, profile.profileId)
        _googleAccounts.value = authStore.sessions
        _activeAccountId.value = accountId
        _activeProfileId.value = profile.profileId
        authStore.cookie = updated.cookie
        Innertube.cookie = updated.cookie
        Innertube.selectChannel(profile.pageId, profile.dataSyncId, profile.authUser)
        _selectedChannelKey.value = profile.profileId
        _selectedChannelName.value = profile.name
        StreamResolver.onSessionChanged()
        clearListenerState(restoreCached = true)
        reloadForAccount()
    }

    /** Returns false at an edge, allowing the avatar to play its elastic cue. */
    fun stepProfile(forward: Boolean): Boolean {
        val target = adjacentProfile(_googleAccounts.value, _activeAccountId.value, _activeProfileId.value, forward)
            ?: return false
        selectProfile(target.first, target.second)
        return true
    }

    fun removeAccount(accountId: String) {
        authValidationGeneration.incrementAndGet()
        val wasActive = accountId == _activeAccountId.value
        val fallback = authStore.removeAccount(accountId)
        _googleAccounts.value = authStore.sessions
        if (!wasActive) return
        if (fallback == null) { signOut(); return }
        // A fallback with no profiles used to return here, leaving
        // the removed account installed in Innertube and named as
        // active while the store pointed at the fallback. Give it a
        // provisional profile so the switch actually happens.
        val fallbackProfile = fallback.profiles.firstOrNull {
            it.profileId == fallback.activeProfileId
        } ?: fallback.profiles.firstOrNull() ?: YouTubeProfile(
            profileId = profileId(null, null, fallback.name.ifBlank { "Personal" }),
            name = fallback.name.ifBlank { "Personal" },
            handle = fallback.email,
        )
        selectProfile(fallback.accountId, fallbackProfile.profileId, fallbackProfile)
    }

    private fun persistDetectedProfiles(channels: List<AccountChannel>) {
        val accountId = _activeAccountId.value ?: return
        val current = authStore.sessions.firstOrNull { it.accountId == accountId } ?: return
        val detected = channels.map { channel -> YouTubeProfile(
            profileId(channel.pageId, channel.dataSyncId, channel.name), channel.name, channel.subtitle,
            channel.thumbnailUrl, channel.pageId, channel.dataSyncId,
            isBrandAccount = channel.pageId != null,
        ) }
        // A profile captured before its channel existed carries a provisional,
        // name-hash id (see profileId()) rather than the pageId/dataSyncId Google
        // reports here once the channel is live. Once Google actually reports a
        // channel, that placeholder is stale — it would have been listed here
        // too if it still lacked real ids — and it's dropped rather than kept
        // alongside the identity it was standing in for. An empty response
        // (channel not created yet, or a transient miss) must never drop it.
        val stalePlaceholder = if (detected.isEmpty()) emptySet() else current.profiles
            .filter { it.profileId.startsWith("profile:") }
            .map { it.profileId }
            .toSet()
        // Keep the captured active identity if Google's endpoint temporarily
        // omits it; an empty/partial response must never erase a selection.
        val profiles = (current.profiles.filter { known ->
            known.profileId !in stalePlaceholder && detected.none { it.profileId == known.profileId }
        } + detected)
        val selected = when {
            current.activeProfileId != null && current.activeProfileId !in stalePlaceholder -> current.activeProfileId
            current.activeProfileId in stalePlaceholder -> detected.singleOrNull()?.profileId
            else -> null
        } ?: profiles.firstOrNull()?.profileId
        authStore.upsertSession(current.copy(profiles = profiles, activeProfileId = selected), activate = false)
        _googleAccounts.value = authStore.sessions
    }

    /**
     * Drops everything on screen that belongs to the identity being left.
     *
     * The hearts, the playlists and the library are all answers to "who is
     * asking", so keeping them across a switch shows the new channel the old
     * one's music until each page happens to be refetched.
     */
    private fun cacheCurrentListener() {
        val key = listenerKey() ?: return
        listenerCache[key] = ListenerSnapshot(
            _account.value, _library.value, _history.value, _playlists.value, _playlistOwned.value,
        )
    }

    private fun listenerKey(): String? = _activeAccountId.value?.let { accountId ->
        _activeProfileId.value?.let { profileId -> "$accountId:$profileId" }
    }

    private fun clearListenerState(restoreCached: Boolean = false) {
        clearSearchCache(clearHistory = true)
        _account.value = null
        likedSyncJob?.cancel()
        LikeState.clear()
        _playlistsLoading.value = false
        _playlists.value = emptyList()
        _playlistOwned.value = emptyMap()
        ownershipInFlight.clear()
        _songMenu.value = null
        _library.value = UiState.Loading
        _history.value = UiState.Loading
        // Previous listener's snapshot shelves never render for the
        // next identity; reloadForAccount refills identity-checked.
        _librarySnapshotShelves.value = emptyList()
        localRecentsShelf = null
        mediaStoreRecentsShelf = null
        _home.value = UiState.Loading
        homeSeenTitles.clear()
        if (restoreCached) listenerCache[listenerKey()]?.let { cached ->
            _account.value = cached.account
            _library.value = cached.library
            _history.value = cached.history
            _playlists.value = cached.playlists
            _playlistOwned.value = cached.owned
        }
    }

    /**
     * Everything that is "the signed-in listener's", refetched.
     *
     * The scope comes first, and inside one coroutine rather than beside them:
     * which channel the session acts as decides what "the library" and "the
     * history" even refer to, so loading them first and scoping second shows
     * the listener the wrong account's music and then silently disagrees with
     * itself.
     */
    private fun reloadForAccount() {
        guardedScope.launch {
            Innertube.ensureSessionScope()
            loadHome()
            loadLibrary()
            loadAccount()
            loadPlaylists(force = true)
        }
    }

    fun signOut() {
        authValidationGeneration.incrementAndGet()
        // In a multi-account install, sign out removes only the current Google
        // session and restores another one. A legacy single-account install
        // retains the familiar full sign-out behaviour.
        val current = _activeAccountId.value
        if (current != null && authStore.sessions.size > 1) {
            removeAccount(current)
            return
        }
        authStore.signOut()
        clearSearchCache(clearHistory = true)
        listenerCache.clear()
        Innertube.cookie = null
        // The mirror image: verdicts reached with a session in hand say nothing
        // about what an anonymous walk will be told, and the clients stood down
        // for refusing the session deserve a fresh hearing without it.
        StreamResolver.onSessionChanged()
        _signedIn.value = false
        _account.value = null
        Innertube.selectChannel(null, null)
        _channels.value = emptyList()
        _selectedChannelKey.value = null
        _selectedChannelName.value = null
        _googleAccounts.value = emptyList()
        _activeAccountId.value = null
        _activeProfileId.value = null
        _library.value = UiState.Loading
        _librarySnapshotShelves.value = emptyList()
        localRecentsShelf = null
        mediaStoreRecentsShelf = null
        _home.value = UiState.Loading
        homeSeenTitles.clear()
        HomeCache.clear(getApplication())
        LibraryCache.clear(getApplication())
        // Ratings and playlists belong to the account that just left; keeping
        // them would show the next signed-in user someone else's hearts.
        likedSyncJob?.cancel()
        LikeState.clear()
        _playlists.value = emptyList()
        _playlistOwned.value = emptyMap()
        ownershipInFlight.clear()
        _songMenu.value = null
        loadHome()
    }

    /**
     * [anonymous] is the mode the failing request ran in; non-search
     * callers ran authenticated and keep that default. "Sign in again" is
     * only shown for an authenticated 401 with a cookie in play — an
     * anonymous Albums tab refused with 401 used to tell a signed-in
     * listener their sign-in was broken.
     */
    private fun Throwable.friendly(anonymous: Boolean = false): String {
        if (message?.contains("resolve host", true) == true ||
            message?.contains("Unable to resolve", true) == true
        ) {
            return text(R.string.no_internet_connection)
        }
        val kind = SearchAuthPolicy.failureKind(
            message,
            refused = this is InnertubeParser.SearchRefusedException,
        )
        return when (
            SearchAuthPolicy.errorKind(
                anonymous = anonymous,
                hasCookie = Innertube.hasUsableSession,
                kind = kind,
            )
        ) {
            SearchAuthPolicy.ErrorKind.SIGN_IN_AGAIN ->
                text(R.string.youtube_request_rejected)
            SearchAuthPolicy.ErrorKind.GENERIC_REFUSAL ->
                text(R.string.youtube_request_refused)
            SearchAuthPolicy.ErrorKind.OTHER ->
                message ?: text(R.string.something_went_wrong)
        }
    }

    private fun text(id: Int): String = getApplication<Application>().getString(id)

    private fun text(id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)
}
