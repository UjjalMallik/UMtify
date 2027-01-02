package com.music.bitchord.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.media3.session.MediaNotification
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.AudioFocusRequest
import android.media.audiofx.AudioEffect
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.IntentFilter
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.music.bitchord.CrashDiagnostics
import com.music.bitchord.data.TelemetryProvenance
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.music.bitchord.playback.audio.BitPerfectAudioSink
import com.music.bitchord.playback.audio.BitPerfectMode
import com.music.bitchord.playback.audio.usb.UsbDacManager
import com.music.bitchord.playback.audio.usb.UsbDirectManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.MediaMetadata
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.guava.future
import com.music.bitchord.playback.audio.DspChain
import com.music.bitchord.playback.audio.PipelineLabels
import com.music.bitchord.playback.audio.FadeGainProcessor
import com.music.bitchord.data.stats.RecentPlays
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.playback.cast.CastPlayback
import com.music.bitchord.playback.cast.CastSink
import com.music.bitchord.playback.cast.RemoteSpeaker
import com.music.bitchord.playback.cast.Speakers
import com.music.bitchord.playback.cast.CastStream
import com.music.bitchord.playback.audio.PrecisionAudioSink
import com.music.bitchord.playback.audio.DirectAudioProbe
import com.music.bitchord.playback.audio.OutputNegotiator
import com.music.bitchord.playback.audio.PcmEncoding
import com.music.bitchord.playback.audio.SourceDescriptor
import com.music.bitchord.playback.audio.bluetooth.BluetoothAudioTracker
import com.music.bitchord.MainActivity
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.listentogether.partyQueueIndexOf
import com.music.bitchord.data.listentogether.partyUpcomingAfter
import com.music.bitchord.R
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.matchesSearch
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.model.NOTIFICATION_ART_PX
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.data.sources.SourceLabels
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.download.DownloadReconciliation
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.Downloads
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import com.music.bitchord.data.Http
import com.music.bitchord.auth.SignedIn
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.LosslessAudioProvider
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.discord.DiscordRPC
import com.music.bitchord.data.discord.discordAudioQualityLine
import com.music.bitchord.data.innertube.PlaybackTracker
import com.music.bitchord.data.stats.ListeningRecorder
import com.music.bitchord.data.innertube.PlayerClient
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongContentFilter
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.model.isUnresolvedSpotify
import com.music.bitchord.data.scrobbling.ListenBrainzManager
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.EqualizerMode
import com.music.bitchord.data.sources.LosslessPolicy
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.smart.AutomixAnalysisSource
import com.music.bitchord.playback.smart.VersionAudioAligner
import com.music.bitchord.widget.MediaWidget
import com.music.bitchord.widget.MediaWidgetSnapshot
import com.music.bitchord.wear.WearBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.Protocol


/** Session command used by both the player UI and the media notification. */
const val ACTION_TOGGLE_AUTOPLAY = "com.music.bitchord.action.TOGGLE_AUTOPLAY"

/** Backoff before each retry of a failed bounded continuation page. */
private val BOUNDED_CONTINUATION_RETRIES_MS = longArrayOf(2_000L, 5_000L, 15_000L)

/** Session command used by album/playlist playback to install a bounded context. */
const val ACTION_START_BOUNDED_CONTEXT = "com.music.bitchord.action.START_BOUNDED_CONTEXT"
const val ACTION_CLEAR_BOUNDED_CONTEXT = "com.music.bitchord.action.CLEAR_BOUNDED_CONTEXT"
const val EXTRA_BOUNDED_CONTEXT_SONGS = "bitchord.boundedContext.songs"
const val EXTRA_BOUNDED_CONTEXT_START_INDEX = "bitchord.boundedContext.startIndex"
const val EXTRA_BOUNDED_CONTEXT_SOURCE_TITLE = "bitchord.boundedContext.sourceTitle"
const val EXTRA_BOUNDED_CONTEXT_SOURCE_TYPE = "bitchord.boundedContext.sourceType"
const val EXTRA_BOUNDED_CONTEXT_SOURCE_ID = "bitchord.boundedContext.sourceId"
const val EXTRA_BOUNDED_CONTEXT_CONTINUATION = "bitchord.boundedContext.continuation"

/** Session command used to smoothly swap the current track's version (film vs release). */
const val ACTION_SWAP_VERSION = "com.music.bitchord.action.SWAP_VERSION"
const val EXTRA_SWAP_MEDIA_ITEM = "bitchord.swap.media_item"

/** Session command used by the media notification's and the 4×1 widget's Favorite button. */
/** How long the service may stay in the foreground, paused, while the watch plays. */
private const val WATCH_SESSION_FOREGROUND_MS = 6 * 60 * 60 * 1000L

/**
 * Headroom between PlaybackService.onCreate returning and the deferred
 * non-essential init competing for the main thread, so first audio
 * starts first. See scheduleDeferredServiceInit.
 */
private const val DEFERRED_SERVICE_INIT_DELAY_MS = 150L

/** Coalescing window for output-reconfiguration requests; see requestOutputReconfiguration. */
private const val OUTPUT_RECONFIGURE_DEBOUNCE_MS = 300L

/** Longest an output rebuild waits for first-track buffering to settle. */
private const val OUTPUT_REBUILD_BUFFER_WAIT_MS = 5_000L

const val ACTION_TOGGLE_FAVORITE = "com.music.bitchord.action.TOGGLE_FAVORITE"

/** Session command used by the media notification's and the 4×1 widget's Shuffle button. */
const val ACTION_TOGGLE_SHUFFLE = "com.music.bitchord.action.TOGGLE_SHUFFLE"

/** Session command behind every widget's Repeat key: off → all → one → off. */
const val ACTION_TOGGLE_REPEAT = "com.music.bitchord.action.TOGGLE_REPEAT"

/** Session actions exposed to Android Auto for the track that is playing. */
const val ACTION_START_STATION = "com.music.bitchord.action.START_STATION"
const val ACTION_REVERT_TO_ORIGINAL = "com.music.bitchord.action.REVERT_TO_ORIGINAL"
const val ACTION_SWAP_TO_VERSION = "com.music.bitchord.action.SWAP_TO_VERSION"

/** Session commands bracketing an explicit radio queue replacement. */
const val ACTION_BEGIN_RADIO_QUEUE = "com.music.bitchord.action.BEGIN_RADIO_QUEUE"
const val ACTION_COMMIT_RADIO_QUEUE = "com.music.bitchord.action.COMMIT_RADIO_QUEUE"

/** Session command behind the player menu's "Upgrade quality". */
const val ACTION_UPGRADE_QUALITY = "com.music.bitchord.action.UPGRADE_QUALITY"

/**
 * App-side gate for explicit quality retries.
 *
 * Automatic upgrades never pass through this object. Returning the remaining
 * wait rather than a Boolean gives the log enough information to distinguish
 * a deliberate throttle from a search which failed to start.
 */
internal class ManualUpgradeThrottle(private val cooldownMs: Long) {
    private var lastAcceptedAtMs: Long? = null

    @Synchronized
    fun tryAcquire(nowMs: Long): Long {
        val previous = lastAcceptedAtMs
        if (previous != null) {
            val remaining = cooldownMs - (nowMs - previous)
            if (remaining > 0) return remaining
        }
        lastAcceptedAtMs = nowMs
        return 0L
    }
}


/**
 * Session command marking the span of a queue drag in the UI — see
 * [PartySync.beginQueueDrag]. Dragging a queue row sends a [Player.moveMediaItem]
 * per neighbour it crosses, same as before; what this brackets is only the
 * party publish those moves would otherwise trigger one at a time, so a jam
 * hears about the reorder once, when the row is dropped, not mid-drag.
 */
const val ACTION_QUEUE_DRAG = "com.music.bitchord.action.QUEUE_DRAG"
const val EXTRA_QUEUE_DRAG_ACTIVE = "bitchord.queueDrag.active"

/** A full first page for an explicitly requested station. */
private const val INITIAL_STATION_TRACKS = 24

/**
 * How long a version switch will sit on a not-yet-downloaded opening before
 * it gives up on the head — [com.music.bitchord.playback.AudioCache.awaitAnalysisHead]
 * both starts the fetch and waits on it, so this is the wait a listener sees
 * with the bar running. Shared by the two heads, which are fetched in
 * parallel, so it bounds the pair rather than being paid twice.
 */
private const val ALIGNMENT_HEAD_TIMEOUT_MS = 20_000L

/**
 * How long the cross-correlation itself may take once both heads are on disk.
 * It is pure computation over two forty-five second windows, so a run that
 * takes this long has run into contention rather than hard work, and the
 * caller swaps without a shift instead of holding the track any longer.
 *
 * The margin exists because a result that arrives *after* this deadline is
 * discarded whole: the field log showed a measurement succeed 10 ms past a
 * tighter budget, and the swap still went out with no shift even though the
 * offset had been computed and cached. Better a longer bar than a wrong
 * second.
 */
private const val ALIGNMENT_MEASURE_TIMEOUT_MS = 30_000L

private fun Song.canStartStation(): Boolean =
    videoId.isNotBlank() &&
        !videoId.startsWith("content://") &&
        !videoId.startsWith("file://")

/**
 * Background playback via Media3. A [MediaLibraryService] gives us the media
 * notification, lockscreen/Bluetooth controls, and Android Auto surface for
 * free; UI processes attach with a MediaController.
 *
 * Queue items carry a `bitchord://watch?v=<videoId>` URI. The actual stream
 * URL is resolved lazily by [ResolvingDataSource] the moment ExoPlayer opens
 * the item — stream URLs expire after a few hours, so resolving at play time
 * (on Media3's loader thread, hence runBlocking is safe) keeps queues valid.
 *
 * A single ExoPlayer owns the queue and backs the session for the service's
 * whole life; [CrossfadeController] rides on top of it as volume automation.
 */
/** Access-ordered, size-capped map for the service's song lookup cache. */
private class BoundedSongCache(private val maxEntries: Int) {
    private val map = object : LinkedHashMap<String, Song>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Song>?,
        ): Boolean = size > maxEntries
    }

    @Synchronized
    operator fun get(key: String): Song? = map[key]

    @Synchronized
    operator fun set(key: String, value: Song) {
        map[key] = value
    }

    @Synchronized
    fun containsKey(key: String): Boolean = map.containsKey(key)
}

@UnstableApi
class PlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
    private var currentNotification: android.app.Notification? = null
    private val NOTIFICATION_ID = 1001

    // No manual WakeLock: ExoPlayer's wake mode (see [updateWakeMode]) holds
    // CPU/Wi-Fi locks exactly while playWhenReady and buffering/ready, which
    // is the window that needs them. The old 24 h PARTIAL_WAKE_LOCK duplicated
    // that, released during buffering anyway, and — because it keyed off
    // isPlayingAnywhere() including Cast but was only refreshed from local
    // callbacks — could hold the phone CPU awake for a whole cast session.
    private val searchResults = ConcurrentHashMap<String, List<Song>>()
    private val searchBrowseResults = ConcurrentHashMap<String, List<BrowseItem>>()
    // Capped: every browsed/queued song landed here for the process life.
    private val songCache = BoundedSongCache(2_000)

    /**
     * [YtMusicRepository.home] cached briefly for Android Auto's browse tree.
     *
     * Recents and Quick Picks each read the same home feed, and Auto re-runs
     * `onGetChildren` every time either folder is opened — including just
     * backing out and back in. Without this, one glance at Quick Picks after
     * Recents paid for the full three-way home fetch twice in a row, which is
     * most of what read as lag browsing the car UI. The window is short
     * enough that a pull-to-refresh-style wait for genuinely new content
     * never has to wait this long for it.
     */
    /**
     * [YtMusicRepository.recents] cached for Android Auto's browse tree.
     */
    private var cachedRecents: Pair<Long, List<Song>>? = null
    private val recentsMutex = Mutex()
    private val RECENTS_CACHE_TTL_MS = 30_000L

    private suspend fun cachedRecentsSongs(): List<Song> = recentsMutex.withLock {
        cachedRecents?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < RECENTS_CACHE_TTL_MS && songs.isNotEmpty()) return songs
        }
        val songs = try {
            withTimeoutOrNull(4000L) {
                YtMusicRepository.recents().getOrNull()
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isNotEmpty()) {
            cachedRecents = SystemClock.elapsedRealtime() to songs
            songs.forEach { songCache[it.videoId] = it }
        }
        songs
    }

    /**
     * [YtMusicRepository.quickPicks] cached for Android Auto's browse tree.
     * Excludes listening history songs to guarantee strictly unique data.
     */
    private var cachedQuickPicks: Pair<Long, List<Song>>? = null
    private val quickPicksMutex = Mutex()
    private val QUICK_PICKS_CACHE_TTL_MS = 60_000L

    private suspend fun cachedQuickPicksSongs(): List<Song> = quickPicksMutex.withLock {
        cachedQuickPicks?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < QUICK_PICKS_CACHE_TTL_MS && songs.isNotEmpty()) return songs
        }
        val recentsIds = cachedRecents?.second?.mapTo(HashSet()) { it.videoId } ?: emptySet()
        val songs = try {
            withTimeoutOrNull(4000L) {
                YtMusicRepository.quickPicks(excludeSongIds = recentsIds).getOrNull()
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isNotEmpty()) {
            cachedQuickPicks = SystemClock.elapsedRealtime() to songs
            songs.forEach { songCache[it.videoId] = it }
        }
        songs
    }

    /**
     * [YtMusicRepository.browseSongs] for Liked Music cached for Android Auto's browse tree.
     */
    private var cachedLiked: Pair<Long, List<Song>>? = null
    private var cachedLikedCookie: String? = null
    private val likedMutex = Mutex()
    private val LIKED_CACHE_TTL_MS = 60_000L

    private suspend fun cachedLikedSongs(): List<Song> = likedMutex.withLock {
        val cookie = com.music.bitchord.data.innertube.Innertube.cookie
        if (cookie == null) {
            cachedLiked = null
            cachedLikedCookie = null
            return emptyList()
        }
        if (cachedLikedCookie != null && cachedLikedCookie != cookie) {
            cachedLiked = null
        }
        cachedLiked?.let { (at, songs) ->
            if (SystemClock.elapsedRealtime() - at < LIKED_CACHE_TTL_MS && songs.isNotEmpty()) return songs
        }
        val songs = try {
            withTimeoutOrNull(4000L) {
                YtMusicRepository.browseSongs(YtMusicRepository.LIKED_MUSIC).getOrNull()?.songs?.ifEmpty { null }
                    ?: YtMusicRepository.browseSongs("LM").getOrNull()?.songs?.ifEmpty { null }
                    ?: run {
                        val libPlaylists = YtMusicRepository.libraryPlaylists().getOrNull()
                        val likedCard = libPlaylists?.firstOrNull {
                            it.browseId == "VLLM" || it.title.contains("liked", ignoreCase = true)
                        }
                        val likedBrowseId = likedCard?.browseId
                        if (likedBrowseId != null) {
                            YtMusicRepository.browseSongs(likedBrowseId).getOrNull()?.songs
                        } else null
                    }
                    ?: YtMusicRepository.browseSongs("FEmusic_liked_videos").getOrNull()?.songs
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (songs.isNotEmpty()) {
            cachedLiked = SystemClock.elapsedRealtime() to songs
            cachedLikedCookie = cookie
            songs.forEach { songCache[it.videoId] = it }
            LikeState.seedLiked(songs.mapTo(HashSet()) { it.videoId })
        }
        songs
    }

    private var cachedHome: Pair<Long, com.music.bitchord.data.model.HomeFeed>? = null
    private val homeMutex = Mutex()
    private val HOME_CACHE_TTL_MS = 60_000L
    private val HOME_NETWORK_TIMEOUT_MS = 2_500L

    private suspend fun cachedHomeFeed(): com.music.bitchord.data.model.HomeFeed? = homeMutex.withLock {
        cachedHome?.let { (at, feed) ->
            if (SystemClock.elapsedRealtime() - at < HOME_CACHE_TTL_MS) return feed
        }
        val feed = try {
            withTimeoutOrNull(HOME_NETWORK_TIMEOUT_MS) {
                YtMusicRepository.home().getOrNull()
            }
        } catch (_: Exception) {
            null
        } ?: return null
        cachedHome = SystemClock.elapsedRealtime() to feed
        feed
    }

    private var cachedPlaylistCards: Pair<Long, List<ShelfItem>>? = null
    private var cachedPlaylistCookie: String? = null
    private val playlistsMutex = Mutex()
    private val PLAYLISTS_CACHE_TTL_MS = 60_000L

    private suspend fun fetchPlaylistCards(): List<ShelfItem> = try {
        withTimeoutOrNull(3_000L) {
            YtMusicRepository.libraryPlaylists().getOrNull()
                ?: YtMusicRepository.userPlaylists().getOrNull()?.map {
                    ShelfItem(
                        title = it.title,
                        subtitle = it.subtitle,
                        thumbnailUrl = it.thumbnailUrl,
                        videoId = null,
                        browseId = "VL${it.playlistId}",
                    )
                }
        } ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun cachedPlaylistCards(): List<ShelfItem> = playlistsMutex.withLock {
        val cookie = com.music.bitchord.data.innertube.Innertube.cookie
        if (cookie == null) {
            cachedPlaylistCards = null
            cachedPlaylistCookie = null
            return emptyList()
        }
        if (cachedPlaylistCookie != null && cachedPlaylistCookie != cookie) {
            cachedPlaylistCards = null
        }
        cachedPlaylistCards?.let { (at, cards) ->
            if (SystemClock.elapsedRealtime() - at < PLAYLISTS_CACHE_TTL_MS && cards.isNotEmpty()) return cards
        }
        val cards = fetchPlaylistCards()
        if (cards.isNotEmpty()) {
            cachedPlaylistCards = SystemClock.elapsedRealtime() to cards
            cachedPlaylistCookie = cookie
        }
        cards
    }

    private fun snapshotRecents(): List<Song> = cachedRecents?.second.orEmpty()
    private fun snapshotQuickPicks(): List<Song> = cachedQuickPicks?.second.orEmpty()
    private fun snapshotLiked(): List<Song> {
        val cookie = com.music.bitchord.data.innertube.Innertube.cookie
        return if (cookie != null && cookie == cachedLikedCookie) cachedLiked?.second.orEmpty() else emptyList()
    }
    private fun snapshotPlaylistCards(): List<ShelfItem> {
        val cookie = com.music.bitchord.data.innertube.Innertube.cookie
        return if (cookie != null && cookie == cachedPlaylistCookie) cachedPlaylistCards?.second.orEmpty() else emptyList()
    }
    private fun snapshotHome(): com.music.bitchord.data.model.HomeFeed? = cachedHome?.second

    private fun isFresh(at: Long, ttlMs: Long): Boolean =
        SystemClock.elapsedRealtime() - at < ttlMs

    private fun isRecentsFresh(): Boolean =
        cachedRecents?.let { (at, songs) -> songs.isNotEmpty() && isFresh(at, RECENTS_CACHE_TTL_MS) } ?: false

    private fun isQuickPicksFresh(): Boolean =
        cachedQuickPicks?.let { (at, songs) -> songs.isNotEmpty() && isFresh(at, QUICK_PICKS_CACHE_TTL_MS) } ?: false

    private fun isLikedFresh(): Boolean =
        snapshotLiked().isNotEmpty() && cachedLiked?.let { (at, _) -> isFresh(at, LIKED_CACHE_TTL_MS) } == true

    private fun isPlaylistsFresh(): Boolean =
        snapshotPlaylistCards().isNotEmpty() && cachedPlaylistCards?.let { (at, _) -> isFresh(at, PLAYLISTS_CACHE_TTL_MS) } == true

    private fun refreshFolderInBackground(
        session: MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        params: LibraryParams?,
        fetch: suspend () -> Int,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val freshCount = fetch()
                if (freshCount > 0) {
                    session.notifyChildrenChanged(browser, parentId, freshCount, params)
                }
            } catch (_: Exception) {
                // The existing snapshot remains usable when revalidation fails.
            }
        }
    }

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val bluetoothTracker by lazy { BluetoothAudioTracker.shared(this) }
    private var currentAudioInputFormat: Format? = null
    private val outputDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            // Inputs only (a mic/headset-mic appearing, a USB interface's
            // capture side) are not a new place to send music: forgetting
            // the listener's manual route for one silently un-picked
            // their output. Only a new sink moves the music.
            if (addedDevices.none { it.isSink }) return
            // Plugging something in moves the music to it. Always — a choice
            // made an hour ago about the speaker is not a standing instruction
            // to ignore the headphones now going in, and there is no row in the
            // picker for "go back to following the system", so a stuck choice
            // would be a picker that had quietly broken the obvious behaviour.
            AudioRouting.forget()
            requestOutputReconfiguration()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
            // A chosen output that has been unplugged is no longer a choice.
            // Left set, its id matches nothing — and ids are reused, so it
            // would eventually match whatever device the framework hands that
            // number to next. See [AudioRouting].
            if (removedDevices.any { it.id == AudioRouting.selectedId.value }) {
                AudioRouting.forget()
            }
            requestOutputReconfiguration()
        }
    }

    /**
     * The player the session is on. Swaps with [spare] at every crossfade — see
     * [adoptPlayer] — so anything reading it must read it *now* rather than
     * capturing it.
     */
    private var player: ExoPlayer? = null
        set(value) {
            field = value
            activeExoPlayer = value
        }


    /**
     * The idle player. Between transitions it holds nothing; to arm one,
     * [CrossfadeController] loads it with the queue positioned on the incoming
     * track.
     */
    private var spare: ExoPlayer? = null

    private var crossfade: CrossfadeController? = null

    /**
     * What the players currently in hand were built for.
     *
     * Read at construction rather than per buffer because it decides whether
     * Media3 may open a float AudioTrack at all, which cannot be changed under
     * a running renderer. Moving the setting therefore rebuilds both players.
     */
    private var configuredFloatOutput = false
    private var configuredOffloadEnabled = false
    private var outputReconfigureJob: Job? = null

    /**
     * One audio-processor set per player, because both carry per-sink state — a
     * delay line, filter memory — that two sinks cannot share.
     *
     * The `A`/`B` pair is fixed to the players that own them; [activeFilter] and
     * [spareFilter] are the *roles*, and they trade places at every handoff
     * along with the players. Everything downstream talks in roles.
     */
    private var spatialAudioProcessorA = SpatialAudioProcessor()
    private var spatialAudioProcessorB = SpatialAudioProcessor()

    /**
     * 3D Surround, one per player like every other stage: the in-chain
     * [Surround3dProcessor] replaced the platform
     * EnvironmentalReverb/DynamicsProcessing pair, whose voicing varied
     * by OEM and whose peaks the final limiter could not see. Both are
     * kept in lockstep by [applySurround3d] rather than tracked as
     * roles — the setting is the listener's, not the track's.
     */
    private var surround3dProcessorA = Surround3dProcessor()
    private var surround3dProcessorB = Surround3dProcessor()
    private var equalizerProcessorA = EqualizerProcessor()
    private var equalizerProcessorB = EqualizerProcessor()
    private var transitionFilterA = TransitionFilterProcessor()
    private var transitionFilterB = TransitionFilterProcessor()

    /**
     * Loudness normalization, one per player like the other stages — see
     * [LoudnessProcessor] for why it stopped being a single session effect.
     * Paired to the players through [activeFilter]'s role rather than tracked
     * as roles of their own: see [activeLoudness].
     */
    private var loudnessA = LoudnessProcessor().apply { gainFor = ::loudnessGainFor }
    private var loudnessB = LoudnessProcessor().apply { gainFor = ::loudnessGainFor }

    /**
     * Per-player in-chain fade gains (Phase 3): crossfade curves, pause /
     * resume and sleep fades all run through these, and player volume
     * stays at unity. Paired to players through [activeFilter]'s role,
     * like [loudnessA]/[loudnessB].
     */
    private var fadeA = FadeGainProcessor()
    private var fadeB = FadeGainProcessor()

    private fun activeFade(): FadeGainProcessor =
        if (activeFilter === transitionFilterA) fadeA else fadeB

    private fun spareFade(): FadeGainProcessor =
        if (activeFilter === transitionFilterA) fadeB else fadeA

    // ---- Audio focus, owned by the service for the player pair ----------
    //
    // Neither ExoPlayer handles focus itself. Media3's per-player
    // handling could only ever cover the session owner: mid-blend the
    // other half kept playing at full level through a duck, a call, or
    // a headphone unplug until the crossfade ticker mirrored
    // playWhenReady a tick later (and a duck never mirrored at all).
    // One request here covers both players symmetrically, and because
    // it never moves at a handoff there is no abandon/request gap for
    // another app to take and no self-steal pausing the outgoing track.

    private var audioFocusRequest: AudioFocusRequest? = null
    private var audioFocusHeld = false

    /** A transient loss (call, navigation prompt) paused us; resume on gain. */
    private var resumeOnFocusGain = false

    /** Exactly the players a focus pause stopped, so gain resumes those. */
    private var focusPausedPlayers: List<ExoPlayer> = emptyList()
    private var focusPauseJob: Job? = null

    /** Rebuilds pause the old pair without meaning "give focus up". */
    private var suppressFocusAbandon = false

    private var ducked = false
    private var duckReassertJob: Job? = null

    /** Last crossfade/version-swap headroom trim, before the duck factor. */
    private var lastBlendTrim = 1f

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        onAudioFocusChange(change)
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                // Unplugging pauses both halves of a blend, with no
                // auto-resume: the listener chooses when it comes
                // back. No anti-click ramp here — the audio has
                // already rerouted to the phone speaker, and every
                // millisecond of ramp is music blasting from it.
                pauseBothForFocus(resumeOnGain = false, antiClick = false)
            }
        }
    }
    private var noisyReceiverRegistered = false

    private fun registerBecomingNoisyReceiver() {
        if (noisyReceiverRegistered) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(becomingNoisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(becomingNoisyReceiver, filter)
        }
        noisyReceiverRegistered = true
    }

    private fun unregisterBecomingNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { unregisterReceiver(becomingNoisyReceiver) }
        noisyReceiverRegistered = false
    }

    private fun ensureAudioFocusRequest(): AudioFocusRequest =
        audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(
                audioFocusListener,
                Handler(Looper.getMainLooper()),
            )
            .build()
            .also { audioFocusRequest = it }

    /** Requests focus when either player is meant to be audible. */
    private fun requestAudioFocusIfPlaying() {
        if (player?.playWhenReady == true || spare?.playWhenReady == true) {
            requestAudioFocus()
        }
    }

    private fun requestAudioFocus() {
        if (audioFocusHeld) return
        val manager = audioManager ?: return
        when (manager.requestAudioFocus(ensureAudioFocusRequest())) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                audioFocusHeld = true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                // A call or another transient holder has it; we are
                // queued for gain. Stay silent until it arrives.
                pauseBothForFocus(resumeOnGain = true)
            }
            else -> {
                // Denied outright: playing over whoever holds focus
                // (a call, most likely) is not an option.
                pauseBothForFocus(resumeOnGain = false)
            }
        }
    }

    private fun abandonAudioFocus() {
        resumeOnFocusGain = false
        focusPausedPlayers = emptyList()
        if (ducked) {
            ducked = false
            applyDuckState()
        }
        val request = audioFocusRequest ?: return
        // Unconditionally: a delayed request is queued with the
        // system even though it was never granted, and leaving it
        // queued would resume playback the listener already paused.
        audioManager?.abandonAudioFocusRequest(request)
        audioFocusHeld = false
    }

    private fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                audioFocusHeld = true
                if (ducked) {
                    ducked = false
                    applyDuckState()
                }
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    val resume = focusPausedPlayers
                    focusPausedPlayers = emptyList()
                    // Exactly the players the loss paused: mid-blend
                    // that is both, so the blend resumes whole; the
                    // idle spare of an ordinary track stays idle.
                    resume.forEach { it.playWhenReady = true }
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // A call is the usual cause. Both players pause; the
                // request stays queued so gain can resume them, but
                // it is not held — a manual play during the call must
                // re-request (and be delayed/denied), not sail past
                // a stale "held" flag and play over the call.
                audioFocusHeld = false
                pauseBothForFocus(resumeOnGain = true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                ducked = true
                applyDuckState()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                audioFocusHeld = false
                pauseBothForFocus(resumeOnGain = false)
                abandonAudioFocus()
            }
        }
    }

    /**
     * Pauses every player that was meant to be audible, anti-click:
     * a short volume ramp on both before playWhenReady drops, so a
     * call interrupting a blend does not hard-cut two AudioTracks.
     * Player volume is the ramp because the fade processors are
     * carrying the crossfade's media-time curves mid-blend and must
     * freeze with the playhead untouched; volumes are restored to
     * their duck-aware level once paused, so resume is not silent.
     * Bit-Perfect hard-cuts, as its pause does everywhere.
     */
    private fun pauseBothForFocus(resumeOnGain: Boolean, antiClick: Boolean = true) {
        val targets = listOfNotNull(player, spare)
            .distinct()
            .filter { it.playWhenReady }
        if (targets.isEmpty()) return
        focusPausedPlayers = targets
        resumeOnFocusGain = resumeOnGain
        focusPauseJob?.cancel()
        if (!antiClick || isBitPerfectEffective() || targets.none { it.isPlaying }) {
            targets.forEach { it.playWhenReady = false }
            return
        }
        val startVolumes = targets.map { it.volume }
        focusPauseJob = scope.launch {
            val steps = 12
            for (step in 1..steps) {
                val factor = 1f - step.toFloat() / steps
                targets.forEachIndexed { index, target ->
                    target.volume = startVolumes[index] * factor
                }
                delay(FOCUS_PAUSE_RAMP_MS / steps)
            }
            targets.forEach { it.playWhenReady = false }
            applyDuckState()
        }
    }

    /** Volume half of the duck; the trim half is [duckTrimFactor]. */
    private fun duckVolumeFactor(): Float = if (ducked) DUCK_VOLUME_FACTOR else 1f

    /**
     * Trim half of the duck, applied through the loudness blend trim
     * both chains already glide. Mid-blend the crossfade owns player
     * volume (it resets it to unity every tick), so the trim is the
     * only gain that can duck both halves there; its 0.5 floor in
     * [LoudnessProcessor] is why the volume half exists for the
     * ordinary single-player case (0.5 x 0.4 = 0.2, Media3's duck).
     */
    private fun duckTrimFactor(): Float = if (ducked) DUCK_TRIM_FACTOR else 1f

    private fun applyDuckState() {
        val trim = lastBlendTrim * duckTrimFactor()
        loudnessA.setBlendTrim(trim)
        loudnessB.setBlendTrim(trim)
        if (crossfade?.isTransitioning() != true && versionSwapJob?.isActive != true) {
            eachPlayer { it.volume = duckVolumeFactor() }
        }
        // A blend starting or ending under a duck changes which half
        // of the duck can act; re-assert until the duck lifts.
        if (ducked && duckReassertJob?.isActive != true) {
            duckReassertJob = scope.launch {
                while (ducked) {
                    delay(DUCK_REASSERT_MS)
                    if (ducked) applyDuckState()
                }
            }
        }
    }
    private var loudnessRetryJob: Job? = null

    /** The platform audio session currently advertised to system audio tools. */
    private var advertisedAudioEffectSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    /**
     * Whether the format currently arriving at the active player's decoder
     * is Dolby Atmos (E-AC-3 JOC). Widening a JOC stream would fight the
     * object-based mix Dolby already spatializes, so the effect is forced
     * off for as long as this is true — see [applySpatialAudioEnabled].
     */
    private var activeTrackIsDolbyAtmos = false

    private var activeFilter: TransitionFilterProcessor = transitionFilterA
    private var spareFilter: TransitionFilterProcessor = transitionFilterB

    /**
     * The loudness stage on the session player. Read off [activeFilter]'s role,
     * which every handoff, version swap and rebuild already keeps right, so the
     * two can never disagree about which sink is which.
     */
    private fun activeLoudness(): LoudnessProcessor =
        if (activeFilter === transitionFilterA) loudnessA else loudnessB

    private fun spareLoudness(): LoudnessProcessor =
        if (activeFilter === transitionFilterA) loudnessB else loudnessA

    /** Automix's DSP analyzer — see [com.music.bitchord.playback.smart.TrackAnalyzer]. */
    private val trackAnalyzer = com.music.bitchord.playback.smart.TrackAnalyzer(this, AudioCache)

    /** Shared with the crossfade's tail player, so both read the same disk cache. */
    private var mediaSourceFactory: DefaultMediaSourceFactory? = null

    /** Last sampled position of the playing track, in seconds. */
    private var lastPositionSeconds = 0L

    /**
     * When the widget snapshot was last republished from the progress sampler.
     *
     * The widgets' seek bars are only as fresh as the last publish, and the
     * sampler below is the one loop that ticks while audio is coming out — so
     * it is where their drift is trimmed. The elapsed label does not need
     * this: it is a Chronometer the host runs itself between pushes.
     */
    private var lastWidgetProgressAt = 0L

    /** When the current track was chosen, for the time-to-first-audio log. */
    private var trackSelectedAt: Long? = null

    /**
     * The last track that actually made a sound, which is how [recoverFrom]
     * tells "this never started" from "this died in the middle".
     *
     * Deliberately a mediaId rather than a flag that gets cleared on every
     * transition. A retry *is* a seek, so a transition fires for it — the same
     * trap [recoveries] fell into — and a flag cleared there would make a track
     * that failed twenty seconds in look like a track that never began, which is
     * precisely the case that must not be skipped past. Holding the id instead
     * means the queue moving to a different track invalidates it for free, and
     * nothing has to be cleared anywhere.
     *
     * The one thing it is deliberately wrong about: a track played earlier in
     * the session and returned to — by repeat-one, by the previous button —
     * still counts as audible, so a later failure to start it is only retried
     * and not skipped. That errs towards leaving the listener where they are,
     * which is the safe direction for a queue.
     */
    private var audibleMediaId: String? = null

    /**
     * How many tracks in a row have been skipped for a plain playback error,
     * reset the moment anything actually plays — see [MAX_CONSECUTIVE_SKIPS].
     */
    private var consecutiveErrorSkips = 0

    private var listenBrainzSong: Song? = null

    private var listenBrainzStartMs: Long = 0L

    private var listenBrainzDurationMs: Long? = null

    /**
     * The gateway connection publishing what's playing to Discord, or null when
     * the feature is off or no account is connected. See [DiscordRPC].
     */
    private var discordRpc: DiscordRPC? = null

    /**
     * The in-flight presence push. Held so the next one can cancel it: the
     * pushes hit the network — the artwork has to be mirrored onto Discord's CDN
     * before the activity can name it — and a skipped-through queue would
     * otherwise land its presences in whatever order the requests happened to
     * finish in, leaving the profile on a track the listener passed seconds ago.
     */
    private var discordUpdateJob: Job? = null

    /**
     * Whether a presence has been published and not yet taken down.
     *
     * Tracked because [KizzyRPC.close] — which is what clears the card — opens a
     * gateway connection first if one isn't already up. Clearing unconditionally
     * would therefore dial Discord for the sole purpose of sending it nothing,
     * every time playback paused without a presence ever having been set.
     */
    private var discordPresenceUp = false

    /**
     * Last line of defence for every background job on [scope]: a failure in
     * a prefetch, sampler, artwork or upgrade coroutine is logged and
     * swallowed here instead of reaching the default handler and killing
     * the process mid-playback. Cancellation is control flow, never an
     * error, and is never swallowed. Jobs with a verdict to record (the
     * lossless upgrade, Stage 3) still catch explicitly at their own site;
     * this only guarantees nothing uncaught can take playback down.
     */
    private val scope = CoroutineScope(
        Dispatchers.Main + SupervisorJob() + CrashDiagnostics.handler("PlaybackService"),
    )

    private var pauseFadeJob: Job? = null
    private var playFadeJob: Job? = null

    @Volatile
    private var isFadingOutToPause: Boolean = false
    private var savedTargetVolume: Float = 1f

    /**
     * Cancels any transport fade in flight. With [restoreVolume] the active
     * chain's fade gain returns to unity at once — a seek or a new queue is
     * a discontinuity anyway, and leaving a half-finished pause fade in
     * place would keep the next track turned down. Mid-crossfade the
     * scheduled curves are left alone: they are a function of media time
     * and still correct.
     */
    private fun cancelTransportFades(restoreVolume: Boolean = true) {
        pauseFadeJob?.cancel()
        pauseFadeJob = null
        playFadeJob?.cancel()
        playFadeJob = null
        isFadingOutToPause = false
        if (restoreVolume && crossfade?.isTransitioning() != true) {
            activeFade().snapTo(1f)
            player?.let { it.volume = duckVolumeFactor() }
        }
    }

    /**
     * Sample-accurate 240 ms raised-cosine fade-out in the active player's
     * own DSP chain ([FadeGainProcessor]), then a silent drain so the
     * AudioTrack buffer empties before pausing. Player volume stays at
     * unity; the fade gain stays at zero while paused and
     * [performFadeInPlay] ramps it back on resume. This replaces the old
     * process-global fade controller both chains shared (Phase 3, M2).
     */
    private fun performFadeOutPause(target: Player, commitPause: () -> Unit) {
        // Bit-Perfect: no gain envelope at all — hard-cut pause at unity.
        if (isBitPerfectEffective()) {
            cancelTransportFades(restoreVolume = false)
            fadeA.snapTo(1f)
            fadeB.snapTo(1f)
            target.volume = 1f
            commitPause()
            return
        }
        if (crossfade?.isTransitioning() == true) {
            // Mid-blend pause: the scheduled fader curves are media-time
            // functions and freeze with the playhead, so they resume
            // correctly untouched. Hard pause, as before.
            cancelTransportFades(restoreVolume = false)
            commitPause()
            return
        }
        if (!target.playWhenReady && !target.isPlaying) {
            cancelTransportFades(restoreVolume = false)
            activeFade().snapTo(0f)
            commitPause()
            return
        }
        playFadeJob?.cancel()
        playFadeJob = null
        if (pauseFadeJob?.isActive == true) return

        isFadingOutToPause = true
        target.volume = duckVolumeFactor()
        activeFade().setTargetGain(0f, PAUSE_FADE_MS)
        var job: Job? = null
        job = scope.launch {
            try {
                // Fade duration + silent buffer drain. The chain writes
                // ahead of the speaker, so the drain also covers the
                // buffer lead the ramp is heard through.
                delay(PAUSE_FADE_MS + PAUSE_DRAIN_MS)
                if (player === target) {
                    commitPause()
                }
            } finally {
                isFadingOutToPause = false
                if (pauseFadeJob === job) {
                    pauseFadeJob = null
                }
            }
        }
        pauseFadeJob = job
    }

    /**
     * Cancels any pending pause fade-out immediately and ramps the active
     * chain's fade gain back to unity in-chain: from wherever a reversed
     * pause fade had reached, or from zero over 90 ms on a cold resume.
     */
    private fun performFadeInPlay(target: Player, commitPlay: () -> Unit) {
        // Bit-Perfect: start immediately at unity, no fade-in ramp.
        if (isBitPerfectEffective()) {
            cancelTransportFades(restoreVolume = false)
            fadeA.snapTo(1f)
            fadeB.snapTo(1f)
            target.volume = 1f
            commitPlay()
            return
        }
        val wasFadingOut = pauseFadeJob?.isActive == true
        pauseFadeJob?.cancel()
        pauseFadeJob = null
        isFadingOutToPause = false
        playFadeJob?.cancel()
        playFadeJob = null

        if (crossfade?.isTransitioning() == true) {
            // Scheduled blend curves resume with the playhead; touching
            // the fade gains would tear the blend's levels.
            commitPlay()
            return
        }

        target.volume = duckVolumeFactor()
        if (wasFadingOut) {
            activeFade().setTargetGain(1f, RESUME_FADE_MS)
        } else if (!target.playWhenReady || activeFade().currentGain <= 0f) {
            activeFade().snapTo(0f)
            activeFade().setTargetGain(1f, COLD_RESUME_FADE_MS)
        } else if (activeFade().currentGain < 1f) {
            activeFade().setTargetGain(1f, RESUME_FADE_MS)
        }
        commitPlay()
    }


    /** Canonical context owner for the active local bounded album/playlist. */
    private val boundedContextRegistry = ContextRegistry { snapshot ->
        scope.launch {
            val window = boundedContextWindow ?: return@launch
            if (snapshot.contextToken != boundedContextToken) return@launch
            window.extendTo(snapshot.songs.size)
            boundedContextRequest?.let { BoundedContextRequests.publish(it, snapshot) }
            player?.let(::saveBoundedContextSnapshot)
            scheduleBoundedContextTopUp()
        }
    }

    private var boundedContextWindow: QueueWindow? = null
    private var boundedContextToken: String? = null
    private var boundedContextSource: QueueSource? = null
    private var boundedContextRequest: BoundedContextRequests.Request? = null
    private var boundedContinuationJob: Job? = null
    private var boundedTopUpJob: Job? = null
    /** Coalesced bounded edits waiting for CrossfadeController settlement. */
    private var boundedEditState = BoundedQueueEditState()

    private val localBitrateCache = ConcurrentHashMap<String, Int>()

    /**
     * Live compressed-bitrate measurement state for the playing
     * stream, used only when no exact total/declared rate exists
     * (chunked response, DASH segments): a baseline sample of
     * (distinct bytes delivered, buffered media position) and the
     * slope-derived kbps once the window is steady. Keyed by the
     * exact stream identity so a source/track change can never
     * inherit the previous stream's measurement. See
     * [NerdStats.liveKbpsFromSlope].
     */
    private var liveBitrateKey: String? = null
    private var liveBaselineBytes: Long = 0L
    private var liveBaselineBufferedMs: Long = 0L
    private var liveMeasuredKbps: Int? = null
    private var measuringRepublishJob: Job? = null
    private var measuringKey: String? = null
    private var measuringAttempts: Int = 0

    /**
     * The stream resolver the player's own data source runs, kept so a Cast
     * receiver can be handed the URL it would have produced — see
     * [resolveForCast]. Null until [onCreate] has built it.
     */
    private var streamResolver: ResolvingDataSource.Resolver? = null

    /**
     * What plays on a Cast receiver, when the music is on one. The phone's
     * player keeps the queue and is held paused; this is what the session
     * player answers with in the meantime. See [CastPlayback].
     */
    private val castPlayback = CastPlayback(
        scope = scope,
        localPlayer = { player },
        resolve = ::resolveForCast,
        say = { message -> Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show() },
    )

    /**
     * The UMtify watch app as the speaker — the same model as Cast: the phone
     * keeps the queue paused, the watch plays it and owns the clock. See
     * [WearBridge.createSpeaker].
     */
    private val watchSpeaker by lazy {
        WearBridge.createSpeaker(this, scope, localPlayer = { player }, onChanged = { publishWidgetState() })
    }

    /** Every remote speaker, as the one the session player reports. */
    private val speakers by lazy { Speakers(listOf(castPlayback, watchSpeaker)) }

    /**
     * Binds playback to a Listen Together party, when there is one.
     *
     * Here rather than in the UI because a party has to outlive the app
     * being backgrounded and the screen going off — see [PartySync].
     */
    private var partySync: PartySync? = null

    /** Commands exposed as the secondary buttons on the media notification. */
    private val boundedContextCommand = SessionCommand(ACTION_START_BOUNDED_CONTEXT, Bundle.EMPTY)
    private val clearBoundedContextCommand = SessionCommand(ACTION_CLEAR_BOUNDED_CONTEXT, Bundle.EMPTY)
    private val favoriteCommand = SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY)
    private val autoplayCommand = SessionCommand(ACTION_TOGGLE_AUTOPLAY, Bundle.EMPTY)
    private val shuffleCommand = SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY)
    private val startStationCommand = SessionCommand(ACTION_START_STATION, Bundle.EMPTY)
    private val revertToOriginalCommand = SessionCommand(ACTION_REVERT_TO_ORIGINAL, Bundle.EMPTY)
    private val swapToVersionCommand = SessionCommand(ACTION_SWAP_TO_VERSION, Bundle.EMPTY)
    private val beginRadioQueueCommand = SessionCommand(ACTION_BEGIN_RADIO_QUEUE, Bundle.EMPTY)
    private val commitRadioQueueCommand = SessionCommand(ACTION_COMMIT_RADIO_QUEUE, Bundle.EMPTY)
    private val upgradeQualityCommand = SessionCommand(ACTION_UPGRADE_QUALITY, Bundle.EMPTY)
    private val swapVersionCommand = SessionCommand(ACTION_SWAP_VERSION, Bundle.EMPTY)
    private val queueDragCommand = SessionCommand(ACTION_QUEUE_DRAG, Bundle.EMPTY)

    private var favoriteActionJob: Job? = null
    private var stationActionJob: Job? = null
    private var autoplayLoadJob: Job? = null
    /** Rate limit for listener-requested retries; automatic upgrades do not touch it. */
    private val manualUpgradeThrottle = ManualUpgradeThrottle(MANUAL_UPGRADE_COOLDOWN_MS)
    /** Catalogue lookup that decides which rendition of the next video to warm. */
    private var preferredPrefetchJob: Job? = null
    /** Next-track stream pre-resolution; tracked so Offline Mode can end it. */
    private var nextPrefetchJob: Job? = null
    /** Logical queue request, before a video id is replaced by its audio counterpart. */
    private var preferredPrefetchRequest: Pair<Boolean, List<String>>? = null
    /** The queued track whose cover is being turned into metadata bytes. */
    private var artworkBytesJob: Job? = null
    /** Queue slot and cover address of that load, so one track is not asked twice. */
    private var artworkBytesTarget: Pair<Int, Uri>? = null
    /** Cover address of the *playing* track whose bytes are being turned into metadata. */
    private var currentArtworkBytesJob: Job? = null
    private var currentArtworkBytesTarget: Uri? = null
    /** Whether the cover in the playlist metadata is UMtify's own sleeve. */
    private var currentArtworkIsDefault = false
    private var autoplaySeed: String? = null

    /** Index in the live queue represented by entry zero of the persisted window. */
    private var persistedQueueStart = 0

    /**
     * What AutoPlay had queued when repeat-all was switched on, held so
     * switching it off again puts back the same tracks rather than a fresh
     * mix.
     *
     * Repeat-all loops the queue as it stands, so AutoPlay's endless supply of
     * new tracks comes out of it first — see [onRepeatModeChanged]. Fetching a
     * replacement mix afterwards is the obvious thing to do and the wrong one:
     * the track that was queued next has usually been analysed for the
     * transition into it by then (see
     * [com.music.bitchord.playback.smart.TrackAnalyzer]), and a different track
     * in its place means that several-second decode is spent again, on a song
     * that is now much closer than it was. Turning repeat on and back off
     * should leave the queue where it found it.
     */
    private var repeatAllStash: List<MediaItem> = emptyList()

    /**
     * The track that was playing when [repeatAllStash] was taken. The stash
     * describes what came after *that* track, so it is only put back if the
     * queue has not moved on in the meantime.
     */
    private var repeatAllStashSeed: String? = null

    /**
     * The last repeat mode seen, so [onRepeatModeChanged] can tell which
     * direction the change went in: the callback reports where the player has
     * arrived, and leaving repeat-all is the half that has to restore.
     */
    private var lastRepeatMode = Player.REPEAT_MODE_OFF

    /**
     * Every song AutoPlay has offered or played this service instance, kept
     * only so "don't repeat suggestions" has something to check against once
     * a song scrolls out of the live queue or the queue itself is replaced.
     * Never persisted — a fresh process means a fresh session.
     */
    private val sessionSongHistory = mutableListOf<Song>()

    /**
     * Caps [sessionSongHistory] at the newest
     * [MAX_SESSION_SONG_HISTORY] entries; called at every append site so
     * a long session cannot grow it without bound.
     */
    private fun trimSessionSongHistory() {
        if (sessionSongHistory.size > MAX_SESSION_SONG_HISTORY) {
            sessionSongHistory.subList(
                0,
                sessionSongHistory.size - MAX_SESSION_SONG_HISTORY,
            ).clear()
        }
    }

    private var serviceLyricsJob: Job? = null
    private var serviceLyrics: List<LyricLine>? = null
    private var lastPublishedSubtitle: String? = null
    private var lyricsTickerJob: Job? = null

    /**
     * Everything the service books against the player it is currently on.
     *
     * A field rather than an anonymous object registered once, because the
     * session moves between two players at every crossfade — see [adoptPlayer]
     * — and this has to move with it. It is attached to exactly one player at a
     * time: the one [player] names.
     */
    private val playbackListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val activePlayer = this@PlaybackService.player ?: return
            if (player === activePlayer) {
                updateAudioEffectSession(activePlayer)
            }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            // artworkData here has no provenance: it may be the file's
            // embedded picture, bytes fetched from an https thumbnail, a
            // folder-grouped system cover, or UMtify's own default sleeve
            // published for a coverless track. Persisting it as the
            // track's cover is how a sleeve/folder-mate cover became
            // permanent. So the bytes are only a hint to look: what gets
            // persisted is re-extracted strictly from this track's own
            // file (embedded picture only), and nothing is written when
            // the file carries none.
            if (mediaMetadata.artworkData?.isEmpty() != false) return
            val exoPlayer = player ?: return
            val currentMediaItem = exoPlayer.currentMediaItem ?: return
            val currentSong = currentMediaItem.toSong()
            val key = currentSong?.localUri ?: currentSong?.localPath
                ?: currentSong?.videoId ?: currentMediaItem.mediaId
            if (key == null ||
                !(key.startsWith("content://") || key.startsWith("/") ||
                    key.startsWith("file://")) ||
                com.music.bitchord.ui.components.isAlbumArtUri(key)
            ) {
                return
            }
            val mediaId = currentMediaItem.mediaId
            scope.launch(Dispatchers.IO) {
                val picBytes = com.music.bitchord.ui.components
                    .extractEmbeddedPictureBytes(this@PlaybackService, key)
                if (picBytes == null || picBytes.isEmpty()) {
                    // No embedded picture: fetch the original online cover
                    // by title + artist instead of persisting whatever
                    // artworkData happened to carry.
                    if (currentSong != null) {
                        com.music.bitchord.data.artwork.OnlineArtworkStore
                            .requestTrackArt(this@PlaybackService, currentSong, key)
                    }
                    return@launch
                }
                val artFile = com.music.bitchord.data.LocalMediaRepository
                    .getLocalArtFile(this@PlaybackService, key)
                if (!artFile.exists() || artFile.length() == 0L) {
                    runCatching {
                        val tmp = java.io.File(artFile.parentFile, "${artFile.name}.tmp")
                        tmp.writeBytes(picBytes!!)
                        if (!tmp.renameTo(artFile)) {
                            runCatching { tmp.copyTo(artFile, overwrite = true); tmp.delete() }
                        }
                    }
                }
                com.music.bitchord.ui.components.LocalArtworkCache.saveAndCacheThumbnail(
                    this@PlaybackService,
                    key,
                    picBytes,
                    title = currentSong?.title,
                    artist = currentSong?.artist,
                )
                currentSong?.videoId?.let { vId ->
                    if (vId != key) {
                        com.music.bitchord.ui.components.LocalArtworkCache
                            .saveAndCacheThumbnail(this@PlaybackService, vId, picBytes)
                    }
                }
                currentSong?.localUri?.let { lUri ->
                    if (lUri != key) {
                        com.music.bitchord.ui.components.LocalArtworkCache
                            .saveAndCacheThumbnail(this@PlaybackService, lUri, picBytes)
                    }
                }
                val artUri = "file://${artFile.absolutePath}"
                com.music.bitchord.ui.components.LocalArtworkCache.bumpArtworkVersion()
                // The full extracted picture is what history and the
                // local index keep — persisting the 128px thumbnail URI
                // here is what made Most Played/Replay rows blurry while
                // the full cover sat in local_art_full.
                // By track id only — never by title.
                com.music.bitchord.data.stats.ListeningStats.updateTrackArtwork(key, artUri)
                currentSong?.videoId?.let {
                    com.music.bitchord.data.stats.ListeningStats.updateTrackArtwork(it, artUri)
                }
                // A small embedded picture is an interim: ask online for
                // the real sleeve while it keeps drawing.
                val embeddedSide = com.music.bitchord.data.artwork.ArtworkDimensions
                    .longSideOfBytes(picBytes) ?: 0
                if (embeddedSide < com.music.bitchord.data.artwork.MIN_GOOD_ART_PX &&
                    currentSong != null
                ) {
                    com.music.bitchord.data.artwork.OnlineArtworkStore
                        .requestTrackArt(this@PlaybackService, currentSong, key)
                }
                val allLocal = com.music.bitchord.data.LocalMediaRepository.allLocalSongsFlow.value
                val matchIdx = allLocal.indexOfFirst {
                    it.videoId == currentSong?.videoId || it.localUri == key || it.localPath == key
                }
                if (matchIdx >= 0 &&
                    (allLocal[matchIdx].thumbnailUrl == null ||
                        !allLocal[matchIdx].thumbnailUrl!!.startsWith("file://"))
                ) {
                    val updated = allLocal.toMutableList()
                    updated[matchIdx] = updated[matchIdx].copy(thumbnailUrl = artUri)
                    com.music.bitchord.data.LocalMediaRepository.allLocalSongsFlow.value = updated
                    com.music.bitchord.data.LocalMediaRepository
                        .saveCachedIndex(this@PlaybackService, updated)
                }
                withContext(Dispatchers.Main) {
                    val active = player ?: return@withContext
                    if (active.currentMediaItem?.mediaId != mediaId) return@withContext
                    if (active.mediaMetadata.artworkUri == null ||
                        active.mediaMetadata.artworkUri?.scheme == "local_art"
                    ) {
                        val metaBuilder = active.mediaMetadata.buildUpon()
                            .setArtworkUri(android.net.Uri.parse(artUri))
                        val localBytes = loadLocalArtworkBytes(artFile.absolutePath)
                        if (localBytes != null) {
                            metaBuilder.setArtworkData(
                                localBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER,
                            )
                        }
                        active.playlistMetadata = metaBuilder.build()
                        triggerNotificationUpdate()
                    }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            // The only number that describes what a listener actually
            // waits through. Every other timing in this app measures one
            // leg of getting a track started — a resolve, a client walk, an
            // extraction — and a leg being fast has repeatedly turned out
            // to say nothing about whether sound arrived quickly, because
            // the legs that were measured were the ones running in the
            // background for tracks nobody was waiting on.
            if (isPlaying) {
                trackSelectedAt?.let {
                    TrackLog.d(
                        "BitChord",
                        "TIMING first audio: ${SystemClock.elapsedRealtime() - it}ms since track selected",
                        about = exoPlayer.currentMediaItem?.mediaId,
                    )
                    trackSelectedAt = null
                }
                // Sound is out of the speaker, so whatever happens to this track
                // from here is a failure mid-song. Also the one thing that can
                // say the queue is not simply unplayable end to end.
                audibleMediaId = exoPlayer.currentMediaItem?.mediaId
                consecutiveErrorSkips = 0
            }
            if (isPlaying) registerCurrentPlay()
            // Nothing to read ahead for while paused, and a pause is often
            // the last thing that happens before the process goes idle.
            if (isPlaying) prefetchAround(exoPlayer) else cancelPrefetch()
            if (isPlaying) lookForBetterCopy(exoPlayer)
            savePlaybackState(exoPlayer)
            val actuallyPlaying = !isFadingOutToPause &&
                exoPlayer.playWhenReady &&
                exoPlayer.playbackState != Player.STATE_ENDED &&
                (exoPlayer.playbackState != Player.STATE_IDLE || exoPlayer.playerError == null)
            publishWidgetState(playing = actuallyPlaying)

            val song = exoPlayer.currentMediaItem?.toSong()
            val durationMs = exoPlayer.duration.takeIf { it > 0 }

            if (isPlaying && song != null) {
                ListeningRecorder.onStarted(song, durationMs ?: 0L)
            }

            // Preserve accumulated listening across pauses and buffering, but
            // anchor the next sampler tick so the gap cannot count as audio.
            if (!isPlaying) {
                if (exoPlayer.playbackState == Player.STATE_IDLE ||
                    exoPlayer.playbackState == Player.STATE_ENDED
                ) {
                    ListeningRecorder.onStopped()
                } else {
                    ListeningRecorder.onPaused()
                }
            }

            // ListenBrainz: "now playing" on play/resume too, not just on
            // transition — a track started from idle or resumed from pause
            // otherwise stays silent on the site.
            if (isPlaying && song != null) {
                if (listenBrainzSong?.videoId != song.videoId || listenBrainzStartMs == 0L) {
                    listenBrainzSong = song
                    listenBrainzStartMs = System.currentTimeMillis()
                    listenBrainzDurationMs = durationMs
                } else if (listenBrainzDurationMs == null) {
                    listenBrainzDurationMs = durationMs
                }
                submitListenBrainzPlayingNow(song, exoPlayer.currentPosition, durationMs)
            }

            // Discord: a pause has to clear the presence, not just stop
            // refreshing it. Discord's countdown runs on its own clock from the
            // timestamps it was given, so a presence left up while paused goes
            // on advancing through a song that has stopped — and finishes it.
            if (isPlaying) {
                pushDiscordPresence(exoPlayer)
                startLyricsTicker()
            } else {
                clearDiscordPresence()
                stopLyricsTicker()
            }
        }

        /**
         * The one callback the home-screen widget can be driven from.
         *
         * `onIsPlayingChanged` is too late by seconds: this app resolves a
         * stream before it can buffer one, and for a YouTube track that means a
         * NewPipe extraction, all of which happens with `isPlaying` still false.
         * A widget keyed on that answers a tap on play by leaving the play glyph
         * exactly where it was — the control reads as broken, and the obvious
         * response is to tap it again. `playWhenReady` flips on the command, not
         * on the audio, which is what the media notification shows too.
         */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Focus follows the intent to be audible, for the pair:
            // play asks (a denial/delay pauses both players in
            // [requestAudioFocus]), a pause that is not a transient
            // focus loss waiting to resume gives the request up.
            if (playWhenReady) {
                focusPauseJob?.cancel()
                focusPauseJob = null
                resumeOnFocusGain = false
                focusPausedPlayers = emptyList()
                applyDuckState()
                requestAudioFocus()
            } else if (!resumeOnFocusGain && !suppressFocusAbandon) {
                abandonAudioFocus()
            }
            // A pause is the listener's "not now": the second look must not
            // keep searching, and must not swap a new stream in under a
            // player that is not playing. See [cancelUpgradeForStop].
            if (!playWhenReady) cancelUpgradeForStop()
            // Something started the phone's own player while a receiver is the
            // speaker — an internal path, since the session player's door
            // already sends a listener's play to the receiver. The phone goes
            // quiet again and the receiver is asked instead.
            if (playWhenReady) player?.let(speakers::onLocalStartedPlaying)
            val actuallyPlaying = !isFadingOutToPause &&
                playWhenReady &&
                (player?.let {
                    it.playbackState != Player.STATE_ENDED &&
                        (it.playbackState != Player.STATE_IDLE || it.playerError == null)
                } == true)
            publishWidgetState(playing = actuallyPlaying)
            // The only place the *reason* can be read. A party has to tell a
            // pause the listener asked for from one another app imposed, and
            // [Player] does not keep the answer around to be asked later.
            partySync?.onPlayWhenReadyChanged(playWhenReady, reason)
        }

        /**
         * A seek is the one change to a playing track that no other callback
         * reports, and the only one Discord cannot work out for itself: its bar
         * is drawn from two absolute instants, so moving the playhead without
         * sending new ones leaves the profile counting down from where the
         * listener no longer is.
         */
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val exoPlayer = player ?: return
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                if (exoPlayer.isPlaying) pushDiscordPresence(exoPlayer)
                updateLyricSubtitle()
                publishWidgetState()
                // The watch extrapolates its progress ring from the last
                // position it was given, the same way Discord does.
                WearBridge.republish(this@PlaybackService, exoPlayer)
            }
        }

        override fun onRenderedFirstFrame() {
            // Video rendering is handled on TextureView in AndroidPlayerHost
        }

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            // Video rendering is handled on TextureView in AndroidPlayerHost
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            if (mediaItem != null && !isValidQueueMediaItem(mediaItem)) {
                val nextIdx = nextValidQueueIndex(exoPlayer, exoPlayer.currentMediaItemIndex + 1, forward = true)
                if (nextIdx != null && nextIdx != exoPlayer.currentMediaItemIndex) {
                    exoPlayer.seekTo(nextIdx, 0L)
                    return
                }
            }
            // A quality swap replaces the playing item, which Media3
            // reports here as a playlist change — indistinguishable, from
            // this callback's point of view, from the queue moving on. It
            // is not the queue moving on: it is the same song, at the same
            // position, from a better source. Letting the bookkeeping below
            // run for it scrobbled the track twice, wrote a second history
            // entry, resubmitted it to ListenBrainz and closed out its
            // play count mid-play — all of which happened, and all of which
            // are invisible until someone reads their listening history.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                mediaItem?.mediaId != null &&
                mediaItem.mediaId == swappingMediaId
            ) {
                swappingMediaId = null
                // The replacement (swap/revert/fallback/version)
                // gets its own proof watchdog: without this a
                // stalling replacement buffered forever with no
                // owner. A mid-track upgrade swap is owned by
                // watchUpgrade, and the watchdog exits for it.
                armInitialAddonProof(mediaItem)
                return
            }

            // A receiver, if it is the speaker, is put on whatever became
            // current — or it is the one that moved, and this is the phone
            // catching up, which [CastPlayback] tells apart by track.
            speakers.onLocalTransition(mediaItem, reason)
            lastPrefetchedNearEndIndex = C.INDEX_UNSET

            // Record the track in Recents immediately the moment it becomes
            // current — do not wait for STATE_READY, which can lag by seconds
            // for online streams and never arrives for tracks that error out.
            // This is an upsert, so the duplicate write in onPlaybackStateChanged
            // (STATE_READY) is harmless and serves as a metadata refresh.
            if (mediaItem != null) {
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        mediaItem.toSong()
                            .takeIf { it.videoId.isNotBlank() }
                            ?.let { RecentPlays.markPlayed(it) }
                    }
                }
            }

            // No crossfade case to allow for here any more. A blended advance
            // never reaches this callback — the incoming track starts as the
            // *first* item of the other player — so it is booked by
            // [adoptPlayer] instead, and what is left arriving here is only ever
            // ExoPlayer moving the queue on by itself, a repeat, or a skip.
            onTrackBecameCurrent(
                mediaItem,
                previousEnded = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                reason = reason,
            )
            // Prune consumed USER_QUEUE entries when playback enters CONTEXT,
            // keeping the timeline clean and ensuring REPEAT_MODE_ALL loops only CONTEXT items.
            QueueCoordinator.consumePlayedUserQueue(exoPlayer)

            // The queue moving on by itself. Nobody pressed anything, but it
            // is still this device deciding what the party plays next, and no
            // other path reports it: an automatic advance never passes through
            // the session wrapper. A skip does pass through it, and is reported
            // there; publishing is debounced, so being told twice costs nothing.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                partySync?.onLocalIntent()
            }
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            loadAutoplayForCurrentTrack()
            loadLyricsForCurrentTrack()
            if (exoPlayer.isPlaying) startLyricsTicker()
            refreshCustomLayouts()
            prefetchNextQueueItem(exoPlayer)
        }

        /**
         * A failed stream is not a failed track: nothing else in this
         * service ever calls [Player.prepare] again, so before this
         * existed a single read error left the player in `STATE_IDLE` for
         * good. The notification kept the song on it, the play button kept
         * being pressed, and nothing happened — which is exactly what a
         * broken app looks like from the outside.
         */
        override fun onPlayerError(error: PlaybackException) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            recoverFrom(error, exoPlayer)
        }

        // Nothing follows the last track, so there is no transition to
        // pause on — the queue simply runs out and the timer is spent.
        override fun onPlaybackStateChanged(state: Int) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            // Recents are written when a track is actually ready to play, not
            // only after the sampler has ticked. Skipped mid-crossfade so an
            // armed spare cannot record the next track as though it had played.
            if (state == Player.STATE_READY && crossfade?.isTransitioning() != true) {
                runCatching {
                    exoPlayer.currentMediaItem
                        ?.toSong()
                        ?.takeIf { it.videoId.isNotBlank() }
                        ?.let { RecentPlays.markPlayed(it) }
                }
            }
            val actuallyPlaying = exoPlayer.isPlaying && state != Player.STATE_ENDED && state != Player.STATE_IDLE
            publishWidgetState(playing = actuallyPlaying)
            // READY is when duration is confirmed, which is the last
            // input exact size ÷ duration bitrate was waiting on;
            // publish now rather than at the next progress tick.
            if (state == Player.STATE_READY) publishNerdStats()
            if (state == Player.STATE_ENDED) {
                SleepTimer.cancel()
                // The queue ran dry, so no transition will ever close the last
                // track out. Without this its history entry keeps whatever
                // watchtime the 30-second sampler happened to have reported and
                // is never marked finished — so the one play most likely to be
                // a full, deliberate listen is the one recorded as abandoned.
                PlaybackTracker.onPlaybackFinished(lastPositionSeconds)
                lastPositionSeconds = 0
                // The last track finished with nothing after it, so no
                // transition will ever close it out. Scrobble it now.
                val lastSong = listenBrainzSong
                if (lastSong != null && listenBrainzStartMs > 0L) {
                    val lastStart = listenBrainzStartMs
                    val lastDuration = listenBrainzDurationMs
                        ?: exoPlayer.duration.takeIf { it > 0 }
                    submitListenBrainzFinished(lastSong, lastStart, lastDuration)
                }
                listenBrainzSong = null
                listenBrainzStartMs = 0L
                listenBrainzDurationMs = null
                // A missed/empty AutoPlay response can let the last queued
                // track finish before anything is appended. There will be no
                // item transition to run the ordinary refill path, so give the
                // still-enabled empty queue another chance here.
                refreshAutoplayIfQueueEmpty()
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            val previous = lastRepeatMode
            lastRepeatMode = repeatMode
            speakers.onLocalRepeatChanged(repeatMode)
            player?.let { WearBridge.republish(this@PlaybackService, it) }
            // Repeat-one makes the "next" track this one again.
            player?.let { activeLoudness().nextMediaId = nextMediaIdOf(it) }
            // Repeat-all loops the queue as it stands; AutoPlay's tracks are the
            // opposite of that — an endless supply of new ones — so they come
            // back out first, and native REPEAT_MODE_ALL then wraps a plain
            // queue exactly as it should. [loadAutoplayForCurrentTrack] leaves
            // it alone for as long as repeat-all stays on.
            //
            // Done here rather than in the UI that used to do it because this is
            // the only place that sees the *previous* mode, and taking the
            // tracks back is only half the job: they have to go in again when
            // the loop ends, or a listener who cycles repeat on and straight
            // back off is left with a queue that simply stops after the playing
            // track.
            when {
                repeatMode == Player.REPEAT_MODE_ALL -> {
                    stashAutoplayTracks()
                    // A bounded context may retain physical history before its
                    // final current item. Materialise the logical next cycle
                    // before native repeat-all can wrap into that history.
                    // The scheduler defers this append while crossfade owns
                    // the players and applies it at settlement.
                    if (boundedContextWindow != null) scheduleBoundedContextTopUp()
                }
                previous == Player.REPEAT_MODE_ALL -> restoreAutoplayTracks()
            }
            // Turning repeat-all back off can leave the current item at the end
            // of the queue, which is the same trigger as a normal transition.
            loadAutoplayForCurrentTrack()
            // The widgets draw the mode on their Repeat key, so a change made
            // from the player, the notification or a widget reaches all of them.
            publishWidgetState()
        }

        /**
         * AutoPlay appends to the queue after the transition that ran it
         * dry, so the track to read ahead for often only exists once the
         * timeline has changed.
         */
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // The player this fired on, which is by definition the one the
            // session is currently pointed at.
            val exoPlayer = player ?: return
            if (exoPlayer.isPlaying) prefetchAround(exoPlayer)
            // A queue edit can change what follows gaplessly, and the loudness
            // stage switches to that track on its own at the boundary.
            activeLoudness().nextMediaId = nextMediaIdOf(exoPlayer)
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                speakers.onLocalQueueChanged()
                saveQueueSnapshot(exoPlayer)
                refreshCustomLayouts()
                // Queue edits can remove AutoPlay's whole tail while leaving
                // its old seed memoized. Detect that state at its source and
                // make the current track eligible for a fresh load.
                refreshAutoplayIfQueueEmpty()
            }
        }
    }

    /** Registered alongside [playbackListener], and moved with it. */
    private val formatListener = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            // Taken off the event's own window rather than off the player,
            // so it names the track this format arrived for even if the
            // queue has moved on again since. See [audioFormatFor].
            audioFormatFor = eventTime.mediaId()
            // Ground truth for a real-device listening test: this is the
            // renderer's own Format, straight off the decoder with none of
            // the app's caching/upgrade logic in between, so it's the one
            // line that can prove a "hi-res" session never quietly slid
            // onto a lower-rate stream mid-track. `adb logcat -s DECODE:I`.
            val measured = format.measure()
            val khz = measured.sampleRateHz
                ?.let { "%.1fkHz".format(Locale.ROOT, it / 1000.0) } ?: "?kHz"
            val kbps = format.bitrate.takeIf { it > 0 }
                ?.let { "${it / 1000}kbps" } ?: "bitrate n/a"
            val depth = measured.bitDepth?.let { "${it}-bit" } ?: "?-bit"
            val channels = measured.channels?.let { "${it}ch" } ?: "?ch"
            TrackLog.i(
                "DECODE",
                "$audioFormatFor <- ${format.sampleMimeType} $khz $kbps $depth $channels",
                about = audioFormatFor,
            )
            currentAudioInputFormat = format
            activeTrackIsDolbyAtmos = NerdStats.isDolbyAtmosMime(format.sampleMimeType)
            applySpatialAudioEnabled()
            publishNerdStats(format)
            applyOutputRoute()
        }

        /**
         * The seam, measured rather than described. This fires when the
         * audio track starts putting samples out again after the sink was
         * flushed, which for a quality swap is the exact instant the music
         * comes back — and the gap between it and the swap is the only
         * number that says whether any of the work above paid off. Every
         * other timing here brackets a fetch, and a fetch being fast has
         * repeatedly said nothing about whether the listener heard a hole.
         */
        override fun onAudioPositionAdvancing(
            eventTime: AnalyticsListener.EventTime,
            playoutStartSystemTimeMs: Long,
        ) {
            val cutAt = swapCutAt ?: return
            swapCutAt = null
            TrackLog.d(
                "BitChord",
                "swap seam: ${SystemClock.elapsedRealtime() - cutAt}ms of silence",
                about = eventTime.mediaId(),
            )
        }

        /**
         * The three legs the seam breaks into, logged separately because
         * they have entirely different fixes: getting the new source
         * loaded and past the load control's gate, standing a decoder up,
         * and opening an audio track. Only the first is ours to shorten.
         */
        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            val cutAt = swapCutAt ?: return
            if (state == Player.STATE_READY) {
                TrackLog.d(
                    "BitChord",
                    "swap leg: ready ${SystemClock.elapsedRealtime() - cutAt}ms after the cut",
                    about = eventTime.mediaId(),
                )
            }
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            AudioOutputStatus.publishDecoder(decoderName)
            TrackLog.i(
                "AUDIO_OUT",
                "decoder=$decoderName initialized in ${initializationDurationMs}ms",
                about = eventTime.mediaId(),
            )
            val cutAt = swapCutAt ?: return
            TrackLog.d(
                "BitChord",
                "swap leg: $decoderName stood up in ${initializationDurationMs}ms, " +
                    "${SystemClock.elapsedRealtime() - cutAt}ms after the cut",
                about = eventTime.mediaId(),
            )
        }

        override fun onAudioTrackInitialized(
            eventTime: AnalyticsListener.EventTime,
            audioTrackConfig: AudioSink.AudioTrackConfig,
        ) {
            AudioOutputStatus.publishAudioTrack(
                encoding = audioTrackConfig.encoding,
                sampleRateHz = audioTrackConfig.sampleRate,
                bufferSize = audioTrackConfig.bufferSize,
            )
            TrackLog.i(
                "AUDIO_OUT",
                "AudioTrack ${audioTrackConfig.sampleRate}Hz encoding=${audioTrackConfig.encoding}",
                about = eventTime.mediaId(),
            )
        }

    }

    /**
     * Which track an analytics event is about, taken off the event's own window.
     *
     * The player has moved on by the time some of these arrive — a format
     * change for the outgoing track lands after the transition — so its
     * `currentMediaItem` names the wrong one. The event carries the timeline it
     * was raised against, which does not.
     */
    private fun AnalyticsListener.EventTime.mediaId(): String? = timeline
        .takeIf { windowIndex < it.windowCount }
        ?.getWindow(windowIndex, Timeline.Window())
        ?.mediaItem
        ?.mediaId

    override fun onCreate() {
        super.onCreate()
        // Deferred startup init (Phase 5) opens the audio cache, source
        // registry and extension store off the UI launch path. This used
        // to block here on StartupInit.awaitDeferred() — up to 3 s of
        // main-thread latch wait inside the first play tap, the Honor
        // audit's P0 hang hypothesis. It no longer blocks: when the
        // playback-critical group is still opening, playback proceeds
        // degraded (AudioCache streams straight through until it lands
        // and new data sources pick it up; source/extension lists
        // publish through StateFlows and are read at resolve time), and
        // the wait runs on IO only to log how long degraded mode lasted.
        if (!com.music.bitchord.StartupInit.isPlaybackCriticalReady()) {
            TrackLog.w(
                "BitChord",
                "first play before playback-critical init finished; proceeding degraded",
            )
            scope.launch(Dispatchers.IO) {
                val startedAt = SystemClock.elapsedRealtime()
                val ready = com.music.bitchord.StartupInit.awaitDeferred()
                TrackLog.i(
                    "BitChord",
                    "playback-critical init ready=$ready after " +
                        "${SystemClock.elapsedRealtime() - startedAt}ms (degraded window)",
                )
            }
        }
        isServiceRunning = true
        currentService = this
        playbackSpeedFlow.value = AppSettings.playbackSpeed.value

        if (com.music.bitchord.data.innertube.Innertube.cookie == null) {
            com.music.bitchord.data.innertube.Innertube.cookie = com.music.bitchord.auth.AuthStore(this).cookie
        }

        // First, because everything below assumes it is standing up fresh and
        // one of the two ways this service starts does not give it that.
        //
        // A cold start runs in a new process, where the session-scoped state
        // these two hold is empty anyway. A *warm* one doesn't: closing the app
        // destroys the service while Android keeps the process to reuse, so
        // without this a second service inherits the first one's idea of what
        // was playing and what has already been asked about. That cost the
        // reported bug all three of its symptoms — a badge reading "Lossless"
        // over a player holding no bytes, and a track that had been upgraded to
        // FLAC playing its cached Opus with no second look, permanently, because
        // its id was still recorded as answered. Both are documented where the
        // state lives.
        NerdStats.forgetLastSession()
        localBitrateCache.clear()
        StreamByteTelemetry.clear()
        QualityUpgrade.forgetLastSession()

        val defaultNotificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(CHANNEL_ID)
            .setChannelName(R.string.playback_channel_name)
            .build()
            .apply { setSmallIcon(R.drawable.ic_notification_logo) }

        setMediaNotificationProvider(object : MediaNotification.Provider {
            override fun createNotification(
                mediaSession: MediaSession,
                customLayout: ImmutableList<CommandButton>,
                actionFactory: MediaNotification.ActionFactory,
                onNotificationChangedCallback: MediaNotification.Provider.Callback,
            ): MediaNotification {
                val mediaNotification = defaultNotificationProvider.createNotification(
                    mediaSession,
                    customLayout,
                    actionFactory,
                    onNotificationChangedCallback,
                )
                currentNotification = mediaNotification.notification
                return mediaNotification
            }

            override fun handleCustomCommand(
                session: MediaSession,
                action: String,
                extras: Bundle,
            ): Boolean = defaultNotificationProvider.handleCustomCommand(session, action, extras)

            override fun getNotificationChannelInfo(): MediaNotification.Provider.NotificationChannelInfo =
                defaultNotificationProvider.notificationChannelInfo
        })

        // Both the player screen and notification route their Shuffle command
        // here. Observe its state so either surface's icon follows the queue
        // edit once that single service-side transaction has completed.
        scope.launch {
            QueueShuffle.enabled
                .collectLatest {
                    refreshCustomLayouts()
                    publishWidgetState()
                }
        }
        // While the watch is the speaker this process serves its audio, and a
        // paused service drops out of the foreground after ten minutes — after
        // which Android may freeze the process mid-stream. Held up for the
        // length of the session instead.
        scope.launch {
            WearBridge.watchSession.collect { onWatch ->
                setForegroundServiceTimeoutMs(
                    if (onWatch) WATCH_SESSION_FOREGROUND_MS else DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS,
                )
            }
        }
        // Signing in or out adds or removes Like everywhere at once.
        scope.launch {
            SignedIn.state(this@PlaybackService)
                .drop(1)
                .collectLatest {
                    refreshCustomLayouts()
                    publishWidgetState()
                }
        }
        scope.launch {
            LikeState.overrides
                .map { it[player?.currentMediaItem?.mediaId] }
                .distinctUntilChanged()
                .collectLatest {
                    refreshCustomLayouts()
                    publishWidgetState()
                }
        }

        scope.launch {
            bluetoothTracker.telemetry.collect {
                applyOutputRoute()
            }
        }
        // Bluetooth/USB registration and the first output-route probe
        // are deferred to scheduleDeferredServiceInit: none of them is
        // needed for the session or the first track, and each talks to
        // system services on what used to be the first-play main thread.

        val streamResolver = ResolvingDataSource.Resolver { dataSpec ->
            val scheme = dataSpec.uri.scheme
            val uriStr = dataSpec.uri.toString()
            if (scheme == "file" || scheme == "content" || scheme == "android.resource" ||
                uriStr.startsWith("file://") || uriStr.startsWith("content://") || uriStr.startsWith("/")
            ) {
                return@Resolver dataSpec
            }

            // Which track everything below is for, said once, because none of
            // it would otherwise know: this runs on ExoPlayer's loader thread
            // with a DataSpec and nothing else, and the work it starts — the
            // source ladder, the module sandbox, a client walk — logs from
            // places several layers deep that have no idea whose bytes they
            // are fetching. Read-ahead means the track being resolved here is
            // usually *not* the one playing, which is exactly why the lines
            // have to say. See [TrackLog.about].
            val about = TrackLog.about(mediaIdIn(dataSpec.uri))

            // A source-backed track is resolved by whichever source can serve
            // it, which is not necessarily the one it was queued from — see
            // [SourceResolver.resolve]. Handled ahead of the YouTube path
            // because these carry no `v` parameter and would otherwise fall
            // straight through unresolved.
            if (dataSpec.uri.authority == "source") {
                // An upgraded source-backed item carries the marker
                // and its stream is already parked — serve that exact
                // URL, as the watch path does below. Without this the
                // audition and the swap both reopened the pinned
                // source, so a source-backed track could never swap
                // to the FLAC the hunt found. Audition opens are not
                // recorded as playing (see the watch path).
                QualityUpgrade.forcedStream(dataSpec.uri)?.let { upgraded ->
                    val mediaId = mediaIdIn(dataSpec.uri)
                    val proving = QualityUpgrade.isAuditioning(mediaId)
                    val upgradedSourceName = upgraded.sourceName
                        ?: upgraded.sourceConfigId?.let {
                            SourceRegistry.config(it)?.displayName
                        }
                        ?: "Unknown"
                    if (!proving && mediaId != null) {
                        StreamChoice.remember(
                            mediaId,
                            upgraded.copy(sourceName = upgradedSourceName),
                            substituted = true,
                        )
                        NerdStats.onSourceStream(
                            mediaId, upgraded.format, upgradedSourceName,
                        )
                        NerdStats.recordSource(mediaId, upgradedSourceName)
                    }
                    TrackLog.d(
                        "BitChord",
                        "${if (proving) "auditioning" else "serving"} upgraded " +
                            "$mediaId from ${Uri.parse(upgraded.url).host} " +
                            "at ${dataSpec.position} (${upgraded.format.summary})",
                        about = mediaId,
                    )
                    val playable = SourceResolver.playbackStream(upgraded)
                    return@Resolver dataSpec.buildUpon()
                        .setUri(Uri.parse(playable.url))
                        .setHttpRequestHeaders(playable.headers)
                        .build()
                }
                val directYouTube =
                    dataSpec.uri.getQueryParameter(DIRECT_YOUTUBE_PARAMETER) == "1"
                // Whoever already fills this track's cache entry
                // keeps it, as on the watch path below. This
                // branch used to re-resolve on every open: each
                // continuation fetch at a cache gap re-ran the
                // ranked-above lossless race on the loader
                // thread while the buffer drained (the mid-song
                // stop, then stop again), and a race that
                // finally found FLAC spliced it into the AAC
                // entry at an AAC byte offset.
                if (!directYouTube) {
                    val pinKey = mediaIdIn(dataSpec.uri)
                    val pin = pinKey?.let { StreamChoice.of(it) }
                        ?: dataSpec.uri.getQueryParameter("t")
                            ?.let { StreamChoice.of(it) }
                    if (pin != null && LosslessPolicy.servePinnedSourceStream(
                            positionMs = dataSpec.position,
                            pinLossless = pin.format.isLossless == true,
                            pinAtmos = pin.format.isDolbyAtmos,
                            losslessAllowed =
                                SourceResolver.losslessAllowedNow(),
                            tierAllowed =
                                SourceResolver.tierAllowsNow(pin.format),
                            atmosAllowed = wantsDolbyAtmosNow(),
                        )
                    ) {
                        val playable = SourceResolver.playbackStream(pin)
                        return@Resolver dataSpec.buildUpon()
                            .setUri(Uri.parse(playable.url))
                            .setHttpRequestHeaders(playable.headers)
                            .build()
                    }
                }
                val stream = runBlocking(about) {
                    withTimeout(RESOLVE_TIMEOUT_MS) {
                        if (directYouTube) {
                            SourceResolver.youtubeFallback(SourceResolver.targetIn(dataSpec.uri))
                        } else {
                            SourceResolver.resolve(dataSpec.uri)
                        }
                    }
                } ?: throw java.io.IOException(
                    if (directYouTube) {
                        "No YouTube audio fallback matched ${dataSpec.uri.getQueryParameter("n")}"
                    } else {
                        "No enabled source could serve ${dataSpec.uri.getQueryParameter("n")}"
                    },
                )
                val configId = dataSpec.uri.getQueryParameter("s")
                val sourceName = if (directYouTube) {
                    "YouTube"
                } else {
                    stream.sourceName
                        ?: stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                        ?: configId?.let { SourceRegistry.config(it)?.displayName }
                        ?: "Unknown"
                }
                val trackParam = dataSpec.uri.getQueryParameter("t")
                val fullMediaId = mediaIdIn(dataSpec.uri)
                val rememberedKey = fullMediaId ?: trackParam
                val rememberedStream = stream.copy(
                    sourceConfigId = stream.sourceConfigId ?: configId,
                    sourceName = sourceName,
                )
                if (!rememberedKey.isNullOrBlank()) {
                    StreamChoice.remember(rememberedKey, rememberedStream, substituted = false)
                }
                NerdStats.onSourceStream(fullMediaId ?: trackParam, stream.format, sourceName)
                if (fullMediaId != null) {
                    NerdStats.recordSource(fullMediaId, sourceName)
                }
                NerdStats.recordSource(trackParam, sourceName)
                // Stage 2 for source-backed queues: a pinned lossy
                // stream (JioSaavn AAC from its own row) is not
                // final. Mark it settled-for-less so the unified
                // hunt — extensions included, via the same
                // upgradeCandidates entry the watch path uses —
                // looks for the lossless copy while it plays and
                // swaps at the exact position. Picked addon rows
                // stay strict, an already-lossless/Atmos stream has
                // nothing to gain, and a gate-closed connection
                // surfaces its exact reason instead of hunting.
                // couldStillUpgrade is the re-open guard: this
                // resolver runs on every continuation fetch, and a
                // settled verdict must not re-pend per fetch.
                if (!directYouTube && fullMediaId != null &&
                    stream.format.isLossless != true &&
                    !stream.format.isDolbyAtmos &&
                    !SourceResolver.isPickedAddonRow(dataSpec.uri) &&
                    !StreamChoice.substitutesRefused(fullMediaId)
                ) {
                    val gateReason = AppSettings.losslessGateClosedReason()
                    when {
                        gateReason != null -> {
                            NerdStats.setLosslessUpgradeStatus(
                                fullMediaId, gateReason,
                            )
                            NerdStats.setLosslessProviderDiagnostics(
                                fullMediaId,
                                listOf(gateReason) +
                                    SourceResolver
                                        .playbackExclusionReasons(),
                            )
                        }
                        QualityUpgrade.couldStillUpgrade(
                            fullMediaId, dataSpec.uri,
                        ) -> {
                            val pending = QualityUpgrade.settledForLess(
                                mediaId = fullMediaId,
                                target = SourceResolver.targetIn(dataSpec.uri),
                                playing = stream.format,
                                servedBy = stream.sourceConfigId ?: configId,
                            )
                            if (!pending) {
                                TrackLog.d(
                                    "BitChord",
                                    "source-backed Stage 2 not pending for " +
                                        "$fullMediaId (blank title/video or " +
                                        "no substitute source)",
                                    about = fullMediaId,
                                )
                                NerdStats.onLosslessRaceEnd(fullMediaId)
                            }
                        }
                    }
                }
                val playableStream = SourceResolver.playbackStream(stream)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(playableStream.url))
                    .setHttpRequestHeaders(
                        if (directYouTube) {
                            StreamResolver.mediaHeadersFor(playableStream.url)
                        } else {
                            playableStream.headers
                        },
                    )
                    .build()
            }
            val videoId = dataSpec.uri.getQueryParameter("v") ?: return@Resolver dataSpec

            // An explicit rollback is not a preference for a different
            // candidate: it means this exact YouTube rendition, immediately.
            // Answer it before StreamChoice, the module race and a pending
            // upgrade can put another source back under the listener.
            if (dataSpec.uri.getQueryParameter(DIRECT_YOUTUBE_PARAMETER) == "1") {
                QualityUpgrade.forget(videoId)
                StreamChoice.forget(videoId)
                NerdStats.clearDeclared(videoId)
                NerdStats.recordSource(videoId, "YouTube")
                val streamUrl = try {
                    runBlocking(about) {
                        withTimeout(RESOLVE_TIMEOUT_MS) { StreamResolver.resolve(videoId) }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw java.io.IOException("Direct YouTube resolution timed out for $videoId", e)
                }
                val headers = StreamResolver.mediaHeadersFor(streamUrl)
                TrackLog.d("BitChord", "serving original YouTube version for $videoId", about = videoId)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(streamUrl))
                    .setHttpRequestHeaders(headers)
                    .build()
            }
            // Automix owns a base-cache Opus rendition. It must bypass the
            // playback race winner (JioSaavn, a module, or a lossless upgrade)
            // and resolve directly to YouTube for this analysis-only request.
            if (AutomixAnalysisSource.requestsYouTubeOpus(
                    dataSpec.uri.getQueryParameter(AutomixAnalysisSource.OPUS_QUERY_PARAMETER),
                )
            ) {
                NerdStats.recordSource(videoId, "YouTube")
                val streamUrl = try {
                    runBlocking(about) {
                        withTimeout(RESOLVE_TIMEOUT_MS) { StreamResolver.resolve(videoId) }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw java.io.IOException("Automix Opus resolution timed out for $videoId", e)
                }
                val headers = StreamResolver.mediaHeadersFor(streamUrl)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(streamUrl))
                    .setHttpRequestHeaders(headers)
                    .build()
            }
            // An upgraded item carries a marker and its stream has already
            // been found — see [QualityUpgrade]. Answered before anything
            // else, and without re-resolving: this exact URL is what the
            // player was told it was getting when it agreed to the swap.
            QualityUpgrade.forcedStream(dataSpec.uri)?.let { upgraded ->
                // An audition opens this same stream before a note of the one
                // playing has been touched — see [auditionUpgrade] — so what it
                // is about to be handed describes a swap that has not happened
                // and may never. Recording it here would light "Lossless" over
                // the lossy stream still coming out of the speaker. The real
                // open, moments later, records it.
                val proving = QualityUpgrade.isAuditioning(videoId)
                val sourceName = upgraded.sourceName
                    ?: upgraded.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                    ?: "Unknown"
                if (!proving) {
                    StreamChoice.remember(videoId, upgraded.copy(sourceName = sourceName), substituted = true)
                    NerdStats.onSourceStream(videoId, upgraded.format, sourceName)
                    NerdStats.recordSource(videoId, sourceName)
                }
                // Logged because the alternative — a swap that silently never
                // reached its stream — is indistinguishable in the logs from
                // one that reached it and got nothing back, and the two have
                // opposite fixes.
                TrackLog.d(
                    "BitChord",
                    "${if (proving) "auditioning" else "serving"} upgraded $videoId " +
                        "from ${Uri.parse(upgraded.url).host} " +
                        "at ${dataSpec.position} (${upgraded.format.summary})",
                    about = videoId,
                )
                val playable = SourceResolver.playbackStream(upgraded)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(playable.url))
                    .setHttpRequestHeaders(playable.headers)
                    .build()
            }
            // A downloaded copy is *not* substituted here, deliberately. This
            // point is inside the HTTP-only half of the chain — below
            // DefaultDataSource, which has already given up on dispatching by
            // scheme, and below the cache bypass that keeps local files from
            // being written to disk a second time. A content:// URI returned
            // from here reaches OkHttp, which refuses it as a malformed URL.
            // Which copy of a track to play is settled where the item is built
            // instead: see [Song.toMediaItem].
            // Whoever is already filling this track's cache entry keeps it.
            // Everything below decides between servers holding *different
            // files*, and this method is called again for every re-open of a
            // track — including the continuation fetch when playback runs off
            // the end of the cached bytes. Deciding afresh each time is how
            // the middle of an MP4 ended up appended to a WebM. See
            // [StreamChoice].
            // Strict network-aware gating: lossless searches run only
            // when the active network's ceiling is Lossless and
            // Lossless streaming is on. On mobile data = High every
            // lossless source is bypassed. Atmos is decoupled from
            // that gate: it is a lossy E-AC-3 rendition the listener
            // explicitly switched on, so the switch alone decides —
            // mobile data = High still gets Atmos.
            val losslessAllowed = SourceResolver.losslessAllowedNow() &&
                !StreamChoice.substitutesRefused(videoId)
            val wantsLossless = losslessAllowed
            val wantsDolbyAtmos = wantsDolbyAtmosNow()
            val existingServing = StreamChoice.of(videoId)?.takeIf { stream ->
                // A lossless pin from Wi-Fi is not served for a fresh
                // play on capped mobile data; the race below re-resolves
                // lossy. An Atmos pin is not network-gated (see
                // wantsDolbyAtmos above) and is only dropped when the
                // Atmos switch itself is off. Continuation fetches
                // (position > 0) keep the pin so one cache entry never
                // mixes two files.
                if (dataSpec.position == 0L &&
                    ((stream.format.isLossless == true &&
                        !SourceResolver.losslessAllowedNow()) ||
                        (stream.format.isDolbyAtmos &&
                            !wantsDolbyAtmosNow()))
                ) {
                    StreamChoice.forget(videoId)
                    return@takeIf false
                }
                // A 24-bit pin made under Hi-Res Lossless is not served
                // for a fresh play after switching to plain Lossless
                // (16-bit only); the race below re-resolves. Continuation
                // fetches keep the pin so one cache entry never mixes
                // two files.
                if (dataSpec.position == 0L &&
                    stream.format.isLossless == true &&
                    !SourceResolver.tierAllowsNow(stream.format)
                ) {
                    StreamChoice.forget(videoId)
                    return@takeIf false
                }
                val cfgId = stream.sourceConfigId
                when {
                    cfgId != null && cfgId.startsWith("ext:") ->
                        com.music.bitchord.extensions.ExtensionManager
                            .streamingEnabledExtensions()
                            .any { it.id == cfgId.removePrefix("ext:") }
                    cfgId != null -> SourceRegistry.isSourceEnabled(cfgId)
                    StreamChoice.isSubstitute(videoId) -> SourceRegistry.isAnyAddonEnabledForStreaming()
                    else -> true
                }
            }

            // If we already have a chosen stream matching priority (Dolby Atmos or Lossless FLAC), serve it immediately
            if (existingServing != null &&
                ((wantsDolbyAtmos && existingServing.format.isDolbyAtmos) ||
                    (wantsLossless && existingServing.format.isLossless == true))
            ) {
                val sourceName = existingServing.sourceName
                    ?: existingServing.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                    ?: "Unknown"
                NerdStats.onSourceStream(videoId, existingServing.format, sourceName)
                NerdStats.recordSource(videoId, sourceName)
                val playable = SourceResolver.playbackStream(existingServing)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(playable.url))
                    .setHttpRequestHeaders(playable.headers)
                    .build()
            }

            // Instant-start progressive upgrade:
            //   Stage 1: start immediately from JioSaavn / YouTube Music
            //     (or a lossless answer that is already in hand) — never
            //     wait on the lossless search to make sound, so Next /
            //     Skip has no silence.
            //   Stage 2: the unified lossless resolver keeps running in
            //     the background inside its ~10-12s budget; when a valid
            //     FLAC lands, QualityUpgrade hot-swaps it in at the
            //     exact current position. On a capped connection there
            //     is no Stage 2 at all.
            if (existingServing == null &&
                !StreamChoice.substitutesRefused(videoId) &&
                (wantsDolbyAtmos || wantsLossless || SourceResolver.canSubstituteForYouTube())
            ) {
                val target = SourceResolver.targetIn(dataSpec.uri)
                if (target.title.isNotBlank()) {
                    fun serveSubstituted(stream: SourceStream, tag: String): DataSpec {
                        val sourceName = stream.sourceName
                            ?: stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                            ?: "Unknown"
                        NerdStats.onSourceStream(videoId, stream.format, sourceName)
                        NerdStats.recordSource(videoId, sourceName)
                        StreamChoice.remember(videoId, stream, substituted = true)
                        TrackLog.d("BitChord", "$tag ${stream.format.summary} for $videoId ($sourceName)", about = videoId)
                        val playable = SourceResolver.playbackStream(stream)
                        return dataSpec.buildUpon()
                            .setUri(Uri.parse(playable.url))
                            .setHttpRequestHeaders(playable.headers)
                            .build()
                    }

                    if (wantsDolbyAtmos || wantsLossless) {
                        SourceResolver.cachedIdealPlaybackStream(target, wantsDolbyAtmos, wantsLossless)?.let {
                            return@Resolver serveSubstituted(it, "cache hit")
                        }
                    }

                    val stage2TimeoutMs = SourceResolver.losslessUpgradeBudgetMs()
                    val losslessInFlight: Deferred<SourceStream?>? = if (wantsDolbyAtmos || wantsLossless) {
                        scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
                            runCatching {
                                SourceResolver.raceTopPlaybackSources(
                                    target = target,
                                    wantsDolbyAtmos = wantsDolbyAtmos,
                                    wantsLossless = wantsLossless,
                                    timeoutMs = stage2TimeoutMs,
                                    idealOnly = true,
                                    // Same hint the download sheet passes;
                                    // extension hooks key off it.
                                    trackIdHint = videoId,
                                )
                            }.getOrNull()
                        }
                    } else {
                        null
                    }
                    val fallbackInFlight: Deferred<SourceStream?> = scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
                        runCatching {
                            SourceResolver.raceFastFallbackSources(
                                target = target,
                                timeoutMs = 6_000L,
                                includeAllNonYouTube = !(wantsDolbyAtmos || wantsLossless),
                            )
                        }.getOrNull()
                    }
                    val youtubeInFlight: Deferred<Result<String>>? =
                        if (AppSettings.enableYouTubeMusic.value) {
                            scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
                                runCatching { withTimeout(RESOLVE_TIMEOUT_MS) { StreamResolver.resolve(videoId) } }
                            }
                        } else {
                            null
                        }

                    fun completedIdeal(): SourceStream? = losslessInFlight
                        ?.takeIf { it.isCompleted && !it.isCancelled }
                        ?.let { runCatching { it.getCompleted() }.getOrNull()?.takeIf { s -> s.url.isNotBlank() } }

                    // Stage 1: first playable stream wins the start.
                    // A lossless answer already in hand plays from the
                    // first note; otherwise JioSaavn (preferred, with a
                    // brief grace over a YouTube answer that lands
                    // first) or YouTube starts immediately while the
                    // lossless search continues in the background.
                    var stage1Youtube: Result<String>? = null
                    val (stage1Ideal, fallbackStream) = runBlocking(about) {
                        var fallbackDone = false
                        var fallbackResult: SourceStream? = null
                        var youtubeDone = youtubeInFlight == null
                        var youtubeReadyAtMs = 0L
                        while (true) {
                            completedIdeal()?.let { return@runBlocking it to null }
                            if (fallbackInFlight.isCompleted && !fallbackDone) {
                                fallbackDone = true
                                fallbackResult = runCatching { fallbackInFlight.getCompleted() }
                                    .getOrNull()?.takeIf { it.url.isNotBlank() }
                            }
                            fallbackResult?.let { return@runBlocking null to it }
                            if (youtubeInFlight != null && youtubeInFlight.isCompleted && !youtubeDone) {
                                youtubeDone = true
                                stage1Youtube = runCatching { youtubeInFlight.getCompleted() }
                                    .getOrNull()
                                youtubeReadyAtMs = SystemClock.elapsedRealtime()
                            }
                            val ytUrl = stage1Youtube?.getOrNull()?.takeIf { it.isNotBlank() }
                            if (ytUrl != null &&
                                (fallbackDone ||
                                    SystemClock.elapsedRealtime() - youtubeReadyAtMs >= 350L)
                            ) {
                                return@runBlocking null to null
                            }
                            if (fallbackDone && youtubeDone && ytUrl == null) {
                                // Nothing lossy can start this track; the
                                // lossless search is the last hope and
                                // gets its remaining budget.
                                val ideal = losslessInFlight?.let { lookup ->
                                    runCatching { lookup.await() }.getOrNull()
                                        ?.takeIf { it.url.isNotBlank() }
                                }
                                return@runBlocking ideal to null
                            }
                            withTimeoutOrNull(50L) {
                                select {
                                    losslessInFlight?.let { d -> d.onAwait { } }
                                    fallbackInFlight.onAwait { }
                                    youtubeInFlight?.let { d -> d.onAwait { } }
                                }
                            }
                        }
                        @Suppress("UNREACHABLE_CODE")
                        null to null
                    }

                    if (stage1Ideal != null) {
                        losslessInFlight?.cancel()
                        fallbackInFlight.cancel()
                        youtubeInFlight?.cancel()
                        return@Resolver serveSubstituted(stage1Ideal, "serving")
                    }

                    fun pendingHigherTier(): Deferred<SourceStream?>? {
                        val losslessPending = losslessInFlight?.takeIf { !it.isCompleted }
                        return losslessPending
                    }

                    if (fallbackStream != null) {
                        youtubeInFlight?.cancel()
                        val stillSearchingHigher = pendingHigherTier()
                        if (wantsDolbyAtmos || wantsLossless || stillSearchingHigher != null) {
                            val pending = QualityUpgrade.settledForLess(
                                mediaId = videoId,
                                target = target,
                                inFlight = stillSearchingHigher,
                                playing = fallbackStream.format,
                                servedBy = fallbackStream.sourceConfigId,
                            )
                            if (!pending) NerdStats.onLosslessRaceEnd(videoId)
                        } else {
                            NerdStats.onLosslessRaceEnd(videoId)
                        }
                        return@Resolver serveSubstituted(fallbackStream, "serving")
                    }

                    // Priority 3: YouTube Music (absolute last resort — only if no higher-priority source matched in Stage 1).
                    if (youtubeInFlight != null) {
                        val ytResult = stage1Youtube
                            ?: runBlocking(about) { youtubeInFlight.await() }
                        val lateIdeal = completedIdeal()
                        if (lateIdeal != null) {
                            fallbackInFlight.cancel()
                            return@Resolver serveSubstituted(lateIdeal, "serving")
                        }
                        val lateFallback = fallbackInFlight
                            .takeIf { it.isCompleted && !it.isCancelled }
                            ?.let { runCatching { it.getCompleted() }.getOrNull()?.takeIf { s -> s.url.isNotBlank() } }
                        if (lateFallback != null) {
                            val stillSearchingHigher = pendingHigherTier()
                            val pending = if (wantsDolbyAtmos || wantsLossless || stillSearchingHigher != null) {
                                QualityUpgrade.settledForLess(
                                    mediaId = videoId,
                                    target = target,
                                    inFlight = stillSearchingHigher,
                                    playing = lateFallback.format,
                                    servedBy = lateFallback.sourceConfigId,
                                )
                            } else {
                                false
                            }
                            if (!pending) NerdStats.onLosslessRaceEnd(videoId)
                            return@Resolver serveSubstituted(lateFallback, "serving")
                        }

                        ytResult.getOrNull()?.takeIf { it.isNotBlank() }?.let { streamUrl ->
                            val headers = StreamResolver.mediaHeadersFor(streamUrl)
                            NerdStats.clearDeclared(videoId)
                            NerdStats.recordSource(videoId, "YouTube")
                            StreamChoice.remember(videoId, SourceStream(streamUrl, headers = headers, sourceName = "YouTube"), substituted = false)
                            val higherInFlight = pendingHigherTier()
                            val stage2UpgradeInFlight: Deferred<SourceStream?>? =
                                if (higherInFlight != null || !fallbackInFlight.isCompleted) {
                                    scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
                                        if (higherInFlight == null) {
                                            runCatching { fallbackInFlight.await() }.getOrNull()?.takeIf { it.url.isNotBlank() }
                                        } else {
                                            select<SourceStream?> {
                                                higherInFlight.onAwait { ideal ->
                                                    if (ideal != null && ideal.url.isNotBlank()) {
                                                        fallbackInFlight.cancel()
                                                        ideal
                                                    } else {
                                                        runCatching { fallbackInFlight.await() }.getOrNull()?.takeIf { it.url.isNotBlank() }
                                                    }
                                                }
                                                fallbackInFlight.onAwait { fb ->
                                                    if (fb != null && fb.url.isNotBlank()) {
                                                        withTimeoutOrNull(100L) {
                                                            runCatching { higherInFlight.await() }.getOrNull()?.takeIf { it.url.isNotBlank() }
                                                        } ?: fb
                                                    } else {
                                                        runCatching { higherInFlight.await() }.getOrNull()?.takeIf { it.url.isNotBlank() }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    null
                                }
                            val pending = QualityUpgrade.settledForLess(
                                mediaId = videoId,
                                target = target,
                                inFlight = stage2UpgradeInFlight,
                                playing = NerdStats.pickedBitrateKbps(videoId)?.let { StreamFormat(kbps = it) },
                            )
                            if (!pending) NerdStats.onLosslessRaceEnd(videoId)
                            return@Resolver dataSpec.buildUpon()
                                .setUri(Uri.parse(streamUrl))
                                .setHttpRequestHeaders(headers)
                                .build()
                        }
                        losslessInFlight?.cancel()
                        fallbackInFlight.cancel()
                        ytResult.exceptionOrNull()?.let { err ->
                            if (err is TimeoutCancellationException) {
                                throw java.io.IOException("Stream resolution timed out for $videoId", err)
                            }
                        }
                        NerdStats.clearDeclared(videoId)
                    } else {
                        losslessInFlight?.cancel()
                        fallbackInFlight.cancel()
                        NerdStats.clearDeclared(videoId)
                    }
                }
            }

            existingServing?.let { serving ->
                val sourceName = serving.sourceName
                    ?: serving.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                    ?: if (StreamChoice.isSubstitute(videoId)) "Module" else "YouTube"
                if (serving.format != StreamFormat()) {
                    NerdStats.onSourceStream(videoId, serving.format, sourceName)
                }
                NerdStats.recordSource(videoId, sourceName)
                if (StreamChoice.isSubstitute(videoId) &&
                    serving.format.isLossless != true &&
                    QualityUpgrade.couldStillUpgrade(videoId, dataSpec.uri)
                ) {
                    val pending = QualityUpgrade.settledForLess(
                        mediaId = videoId,
                        target = SourceResolver.targetIn(dataSpec.uri),
                        playing = serving.format,
                        servedBy = serving.sourceConfigId,
                    )
                    if (!pending) NerdStats.onLosslessRaceEnd(videoId)
                }
                val playableServing = SourceResolver.playbackStream(serving)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(playableServing.url))
                    .setHttpRequestHeaders(playableServing.headers)
                    .build()
            }
            // A track queued from YouTube may be held by a source the user
            // ranked above it — see [SourceResolver.substituteForYouTube] and
            // [raceYouTubeOrModule]. Only worth the extra lookup when
            // something actually outranks YouTube; otherwise this is the
            // plain resolve every build before this one made.
            if (!SourceResolver.canSubstituteForYouTube()) {
                val streamUrl = try {
                    runBlocking(about) {
                        withTimeout(RESOLVE_TIMEOUT_MS) { StreamResolver.resolve(videoId) }
                    }
                } catch (e: TimeoutCancellationException) {
                    throw java.io.IOException("Stream resolution timed out for $videoId", e)
                }
                // googlevideo names the client that minted the URL inside the
                // URL itself, and compares it against the request that comes
                // back for the bytes. A mismatch is answered with a throttled
                // trickle or a 403 rather than an error worth the name, so the
                // fetch is dressed as whatever the URL says it should be.
                val headers = StreamResolver.mediaHeadersFor(streamUrl)
                // Recorded even though only one server can answer here: a
                // source enabled from Settings mid-track flips the branch
                // above under a half-filled cache entry, and the entry would
                // then be finished by a different file.
                NerdStats.recordSource(videoId, "YouTube")
                StreamChoice.remember(videoId, SourceStream(streamUrl, headers = headers, sourceName = "YouTube"), substituted = false)
                return@Resolver dataSpec.buildUpon()
                    .setUri(Uri.parse(streamUrl))
                    .setHttpRequestHeaders(headers)
                    .build()
            }
            val won = runBlocking(about) {
                resolveWithModulePriority(
                    videoId = videoId,
                    target = SourceResolver.targetIn(dataSpec.uri),
                )
            }
            when (won) {
                is Resolved.Module -> {
                    val sourceName = won.stream.sourceName
                        ?: won.stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                        ?: "Unknown"
                    NerdStats.onSourceStream(videoId, won.stream.format, sourceName)
                    NerdStats.recordSource(videoId, sourceName)
                    StreamChoice.remember(videoId, won.stream, substituted = true)
                    val playableWon = SourceResolver.playbackStream(won.stream)
                    dataSpec.buildUpon()
                        .setUri(Uri.parse(playableWon.url))
                        .setHttpRequestHeaders(playableWon.headers)
                        .build()
                }
                // A module could have served this and didn't — it missed, its
                // server was slow, or the lookup ran out of budget. The last
                // of those is worth chasing rather than accepting: measured
                // here, a module's stream URL arrived 66ms after the live path
                // gave up on it, and the difference between a FLAC and a
                // YouTube Opus stream came down to that. The second look has
                // no such deadline, so what was nearly in hand is asked for
                // again while the fallback plays.
                is Resolved.YouTube -> {
                    NerdStats.recordSource(videoId, "YouTube")
                    val headers = StreamResolver.mediaHeadersFor(won.url)
                    StreamChoice.remember(videoId, SourceStream(won.url, headers = headers, sourceName = "YouTube"), substituted = false)
                    dataSpec.buildUpon()
                        .setUri(Uri.parse(won.url))
                        .setHttpRequestHeaders(headers)
                        .build()
                }
            }
        }

        this.streamResolver = streamResolver

        // No user agent on the factory: the right one depends on which client
        // minted the URL, so it is set per request below. Setting it here as
        // well would not override that — OkHttpDataSource *appends* the
        // factory's agent after the request's, and the fetch would go out
        // carrying two contradictory User-Agent headers.
        // Media HTTP client derived from Http.client: shares warm HTTP/2 connection pool,
        // DNS/IP family binding (required by googlevideo) and WebDAV auth. The longer
        // read timeout keeps high-bitrate FLAC/ALAC ranges from failing during a
        // transient mobile-network stall while connect failures stay fast.
        // Guarded against private-address media targets: extension/
        // addon/module-returned URLs, their redirect hops, and DASH
        // BaseURL/segment URLs all fetch through this client (the
        // media source factory below), so DNS rebinding and
        // redirect-to-LAN are refused here. Hosts the user
        // configured themselves (WebDAV/addon/module endpoint on
        // the LAN) are exempt by exact host; local/downloaded
        // files never reach this client.
        val playbackHttpClient =
            com.music.bitchord.extensions.SafeNet.guardedClient(
                Http.client.newBuilder()
                    .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .writeTimeout(20, TimeUnit.SECONDS)
                    .build(),
                exemptHost = SourceRegistry::isUserConfiguredMediaHost,
            )
        val okHttpChunkedFactory = ChunkedDataSource.Factory(
            OkHttpDataSource.Factory(playbackHttpClient),
            STREAM_CHUNK_BYTES,
        )
        val fileUpstreamFactory = FileDataSource.Factory()
        val resolvedUpstreamFactory = DataSource.Factory {
            val httpSource by lazy(LazyThreadSafetyMode.NONE) { okHttpChunkedFactory.createDataSource() }
            val fileSource by lazy(LazyThreadSafetyMode.NONE) { fileUpstreamFactory.createDataSource() }
            var currentSource: DataSource? = null
            object : DataSource {
                // The exact resolved stream URL this open is reading,
                // for byte telemetry: this layer is the one that sees
                // the real HTTP response headers (Content-Length /
                // Content-Range total on 206), which is how a streamed
                // FLAC's exact size and compressed bitrate are known
                // instead of "Bitrate unknown" — see
                // [StreamByteTelemetry].
                private var telemetryKey: String? = null
                private var readPosition: Long = 0L

                override fun addTransferListener(transferListener: TransferListener) {
                    httpSource.addTransferListener(transferListener)
                    fileSource.addTransferListener(transferListener)
                }

                override fun open(dataSpec: DataSpec): Long {
                    val isLocal = dataSpec.uri.scheme == "file" || dataSpec.uri.toString().startsWith("/")
                    val delegate = if (isLocal) fileSource else httpSource
                    currentSource = delegate
                    val length = delegate.open(dataSpec)
                    telemetryKey = dataSpec.uri.toString()
                    readPosition = dataSpec.position
                    StreamByteTelemetry.recordOpen(
                        key = telemetryKey,
                        position = dataSpec.position,
                        returnedLength = length,
                        requestedLength = dataSpec.length
                            .takeIf { it != C.LENGTH_UNSET.toLong() },
                        responseHeaders = runCatching { delegate.responseHeaders }
                            .getOrDefault(emptyMap()),
                    )
                    // A total just learned for the playing stream is
                    // exactly what the pill was waiting on; republish
                    // now instead of at the next 15s progress tick.
                    // Posted, because open() runs on a loader thread
                    // and publishNerdStats reads the player.
                    if (StreamByteTelemetry.totalBytesFor(listOf(telemetryKey)) != null) {
                        scope.launch(Dispatchers.Main) { publishNerdStats() }
                    }
                    return length
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val read = currentSource?.read(buffer, offset, length)
                        ?: C.RESULT_END_OF_INPUT
                    if (read > 0) {
                        StreamByteTelemetry.recordRead(telemetryKey, readPosition, read)
                        readPosition += read
                    } else if (read == C.RESULT_END_OF_INPUT) {
                        StreamByteTelemetry.recordEnd(telemetryKey, readPosition)
                    }
                    return read
                }

                override fun getUri(): Uri? = currentSource?.uri

                override fun getResponseHeaders(): Map<String, List<String>> =
                    currentSource?.responseHeaders ?: emptyMap()

                override fun close() {
                    currentSource?.close()
                    currentSource = null
                    telemetryKey = null
                }
            }
        }
        val resolvingFactory = ResolvingDataSource.Factory(
            // Innermost, so it chunks the real googlevideo/HTTP URL the resolver
            // above has already substituted in — see [ChunkedDataSource] for
            // why an open-ended read of one is worth avoiding, while local `file://`
            resolvedUpstreamFactory,
        ) { dataSpec ->
            // Offline Mode is a promise about data, and this is the one seam
            // where a queued track becomes a URL. A track already on the device
            // never reaches it — [toMediaItem] hands the player its file or
            // content URI first — and one the cache can serve whole is read
            // above this factory, so arriving here with the switch on means the
            // bytes would have to come off a network. Refuse, and say why: the
            // gate is the switch, so nothing is lost by naming it.
            // A verified download behind a bitchord:// row (queued
            // before the download finished) is on the device: let
            // the resolver substitute its file. Everything else
            // that would touch a network — bitchord://, a direct
            // http(s):// addon/WebDAV row, smb:// — is refused, as
            // a permanent error so the loader does not retry the
            // refusal several times before retiring the row.
            val offlineVerifiedLocal = AppSettings.offlineModeEnabled.value &&
                dataSpec.uri.scheme == "bitchord" &&
                mediaIdIn(dataSpec.uri)?.let { mediaId ->
                    runCatching {
                        Downloads.verifiedSavedUri(mediaId) != null ||
                            AudioCache.isSongFullyCached(mediaId)
                    }.getOrDefault(false)
                } == true
            if (AppSettings.offlineModeEnabled.value && !offlineVerifiedLocal &&
                dataSpec.uri.scheme in OFFLINE_BLOCKED_SCHEMES
            ) {
                throw PlaybackException(
                    getString(R.string.offline_playback_blocked),
                    StreamResolver.PermanentlyUnplayableException(
                        "Offline Mode is on",
                    ),
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                )
            }
            // Wrapped rather than folded into the resolver above so the record
            // is made in one place for every branch of it, and made from what
            // the resolver *returned* rather than from what each branch meant
            // to return. Nothing above this line knows what is really on the
            // end of a `bitchord://` URI and nothing below it knows which
            // track's bytes it is fetching; this is the seam where both are in
            // hand. See [StreamContainer].
            streamResolver.resolveDataSpec(dataSpec).also { resolved ->
                // The switch may have flipped while the resolver was
                // blocked resolving: recheck what it returned before
                // a network open proceeds under Offline Mode.
                if (AppSettings.offlineModeEnabled.value &&
                    !offlineVerifiedLocal &&
                    resolved.uri.scheme in OFFLINE_BLOCKED_SCHEMES
                ) {
                    throw PlaybackException(
                        getString(R.string.offline_playback_blocked),
                        StreamResolver.PermanentlyUnplayableException(
                            "Offline Mode is on",
                        ),
                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    )
                }
                mediaIdIn(dataSpec.uri)?.let { StreamContainer.served(it, resolved.uri.toString()) }
                // The same seam tells the cache whose file it is writing, which
                // decides whether the entry outlives the track — see
                // [AudioCache.Origin].
                AudioCache.recordServed(dataSpec, resolved.uri.toString())
            }
        }
        // Read-ahead resolves streams through the same chain the player does.
        // smb:// tracks read straight off the share below the cache (so they
        // cache and seek like HTTP); everything else flows as before, and the
        // YouTube resolver never sees a scheme it cannot answer.
        val defaultDataSourceFactory = SmbDataSource.RoutingFactory(
            DefaultDataSource.Factory(this, resolvingFactory),
        )
        AudioCache.setUpstream(defaultDataSourceFactory)
        mediaSourceFactory = DefaultMediaSourceFactory(
            AudioCache.playbackFactory(defaultDataSourceFactory),
        )
            .setLoadErrorHandlingPolicy(PermanentAwareLoadErrorPolicy())
        // The watch, when it is the speaker, reads tracks through this same chain.
        WearBridge.attachStreams(AudioCache.playbackFactory(defaultDataSourceFactory))

        configuredFloatOutput = shouldEnableFloatOutput()
        val exoPlayer = buildPlayer(
            spatialAudioProcessorA,
            equalizerProcessorA,
            transitionFilterA,
            loudnessA,
            fadeA,
            surround3dProcessorA,
        )
        player = exoPlayer
        // The spare (crossfade) player is built in
        // scheduleDeferredServiceInit, after the session exists and
        // onCreate has returned: building a second ExoPlayer with its
        // DSP chain was half the synchronous first-play cost, and
        // nothing audible needs it until the first transition, version
        // swap or output rebuild — all of which already tolerate a
        // null spare (the crossfade standby lambda falls back to the
        // active player until it lands, a beat later).
        runCatching {
            audioManager?.registerAudioDeviceCallback(outputDeviceCallback, null)
        }.onFailure { TrackLog.w("BitChord", "audio device callback registration failed", it) }

        AppSettings.audioSessionId.value = exoPlayer.audioSessionId
        applySettings(exoPlayer)
        applySurround3d()
        applySpatialAudioEnabled()
        registerBecomingNoisyReceiver()
        observeSettings()
        // Discord presence observation is deferred with the rest of the
        // non-essential init (scheduleDeferredServiceInit).
        watchSleepTimer()
        watchUpgradeBadgeTimeout()
        // Contained: a corrupt persisted queue must degrade to an empty
        // queue the listener can refill, not crash the first play tap.
        val restored = runCatching {
            if (PartyPersonalQueueStash.hasStash()) {
                val stashed = PartyPersonalQueueStash.load()
                PartyPersonalQueueStash.clear()
                if (stashed != null && stashed.songs.isNotEmpty()) {
                    persistedQueueStart = 0
                    exoPlayer.setMediaItems(
                        stashed.songs.map { it.toMediaItem() },
                        stashed.index,
                        stashed.positionMs,
                    )
                    true
                } else {
                    restoreLastQueue(exoPlayer)
                }
            } else {
                restoreBoundedQueueOrLast(exoPlayer)
            }
        }.onFailure { error ->
            TrackLog.w("BitChord", "queue restore failed; starting empty", error)
            CrashDiagnostics.recordContained("PlaybackService.queueRestore", error)
        }.getOrDefault(false)
        // The widget publish that follows from [restored] is deferred:
        // it does disk IO (snapshot save) on what was the first-play
        // main thread, for a surface nobody is looking at yet.
        // History pings fire once a track is actually audible — both when
        // playback starts and when the queue moves on while already playing.
        lastRepeatMode = exoPlayer.repeatMode
        exoPlayer.addListener(playbackListener)
        // PartySync, its AutoPlay election collectors and the first
        // AutoPlay load are deferred (scheduleDeferredServiceInit): the
        // session wrapper reads partySync null-safely, so a play in the
        // first beat is a local play, exactly as with no party.

        // Only the analytics listener reports the format the audio renderer was
        // configured with. Treated as a trigger rather than a source: the
        // publisher reads the format off the player, so it can't go stale
        // against the track the bitrate is looked up for.
        exoPlayer.addAnalyticsListener(formatListener)

        reportProgress()
        watchLosslessUpgrade()

        val controller = createCrossfadeController()
        crossfade = controller
        QueueShuffle.isCrossfadeTransitioning = { crossfade?.isTransitioning() == true }
        controller.start()

        mediaSession = MediaLibrarySession.Builder(
            this,
            newSessionPlayer(exoPlayer, controller),
            MediaLibraryCallback(),
        )
            .setId(SESSION_ID)
            .setSessionActivity(sessionActivity())
            // The notification provider resolves the playing track's cover
            // through this, and Media3's own reads local files only — these
            // covers are https URLs, so without it the art never arrives.
            .setBitmapLoader(SessionArtworkLoader(applicationContext, scope))
            .build()
        runCatching { refreshCustomLayouts() }
            .onFailure { TrackLog.w("BitChord", "custom layout refresh failed", it) }

        // Everything non-essential — spare player, Cast, party, widget,
        // Bluetooth/USB registration, the first output-route probe,
        // Discord — runs after onCreate returns, each step contained.
        // The session, one player and the notification provider above
        // are all first play actually needs.
        scheduleDeferredServiceInit(restored)
    }

    /**
     * One non-essential init step, contained: a failure is logged and
     * recorded, the remaining steps still run, and playback — already
     * possible before this is called — is never taken down by an
     * accessory surface failing to start.
     */
    private fun nonEssentialInit(name: String, block: () -> Unit) {
        runCatching(block).onFailure { error ->
            TrackLog.w("BitChord", "deferred service init failed: $name", error)
            CrashDiagnostics.recordContained("PlaybackService.deferredInit.$name", error)
        }
    }

    /** Party sync + AutoPlay election, deferred; see scheduleDeferredServiceInit. */
    private fun startPartySync() {
        // The session's wrapper reports the user's actions to it; it
        // reads partySync null-safely until this deferred start lands.
        partySync = PartySync(scope) { player }.also { it.start() }
        // AutoPlay has one shared supplier in a party. The host supplies it
        // while connected; if they disappear, the lowest stable connected member
        // ID takes over. That election is deterministic on every phone, so two
        // listeners never append different recommendations at once.
        scope.launch {
            ListenTogether.state
                .map { state -> Triple(state.code, state.playback.autoplayEnabled, autoplaySupplierId(state)) }
                .distinctUntilChanged()
                .collectLatest { (code, enabled, supplierId) ->
                    if (code != null && enabled && supplierId == ListenTogether.state.value.you?.memberId) {
                        autoplayLoadJob?.cancel()
                        autoplayLoadJob = null
                        autoplaySeed = null
                        loadAutoplayForCurrentTrack()
                    }
                }
        }
        scope.launch {
            var wasInParty = ListenTogether.state.value.inParty
            ListenTogether.state
                .map { it.inParty }
                .distinctUntilChanged()
                .collect { inParty ->
                    if (wasInParty && !inParty) rebuildBoundedContextAfterParty()
                    wasInParty = inParty
                }
        }
        loadAutoplayForCurrentTrack()
    }

    /**
     * The deferred half of service creation (Honor audit P0): posted
     * after [onCreate] returns so the first play intent, the session
     * and startForeground are never queued behind a second ExoPlayer,
     * Cast discovery, party sync, widget disk IO or route probes. The
     * short delay lets audio actually start before this competes for
     * the main thread; every step is individually contained.
     */
    private fun scheduleDeferredServiceInit(queueRestored: Boolean) {
        scope.launch {
            delay(DEFERRED_SERVICE_INIT_DELAY_MS)
            if (player == null) return@launch
            nonEssentialInit("outputRoute") { applyOutputRoute() }
            nonEssentialInit("sparePlayer") {
                if (spare == null) {
                    val active = player ?: return@nonEssentialInit
                    val sparePlayer = buildPlayer(
                        spatialAudioProcessorB,
                        equalizerProcessorB,
                        transitionFilterB,
                        loudnessB,
                        fadeB,
                        surround3dProcessorB,
                    )
                    // Both sinks feed the same session id, so the system
                    // equalizer applies to whichever player is audible.
                    sparePlayer.audioSessionId = active.audioSessionId
                    spare = sparePlayer
                    applySettings(sparePlayer)
                    applySurround3d()
                    applySpatialAudioEnabled()
                }
            }
            nonEssentialInit("bluetooth") { bluetoothTracker.start() }
            nonEssentialInit("usbDac") {
                // USB DAC attach/detach/permission: refresh state and
                // re-evaluate routing + mixer pinning.
                UsbDacManager.register(this@PlaybackService) {
                    requestOutputReconfiguration()
                }
            }
            nonEssentialInit("widget") {
                if (queueRestored) {
                    publishWidgetState()
                } else {
                    MediaWidgetSnapshot.save(
                        this@PlaybackService,
                        MediaWidgetSnapshot.EMPTY,
                    )
                    MediaWidget.refresh(this@PlaybackService)
                }
            }
            nonEssentialInit("party") { startPartySync() }
            nonEssentialInit("discord") { observeDiscord() }
            nonEssentialInit("cast") {
                // A receiver that outlived the app is adopted by a
                // service whose queue is already restored.
                CastController.ensureStarted(this@PlaybackService)
                CastController.attach(castPlayback)
            }
        }
    }

    private fun newSessionPlayer(player: Player, crossfade: CrossfadeController) = SessionPlayer(
        player,
        crossfade,
        onUserIntent = { partySync?.onLocalIntent() },
        deferPlayToParty = { partySync?.shouldDeferPlay() == true },
        lockedTransport = { playing -> partySync?.onLockedTransport(playing) == true },
        cast = speakers,
        onFadePlay = ::performFadeInPlay,
        onFadePause = ::performFadeOutPause,
        onCancelFades = { cancelTransportFades(restoreVolume = true) },
    ) { lastPublishedSubtitle }

    /**
     * The stream a Cast receiver can open for [item], or null when there is none
     * it can: a file on this phone, or a source that needs headers the
     * receiver cannot send. Runs the same resolver the player's own data source
     * does, so the receiver is handed the URL the phone would have played.
     */
    private suspend fun resolveForCast(item: MediaItem): CastStream? = withContext(Dispatchers.IO) {
        val uri = item.localConfiguration?.uri ?: return@withContext null
        val resolver = streamResolver ?: return@withContext null
        val resolved = resolver.resolveDataSpec(DataSpec(uri)).uri
        if (resolved.scheme != "http" && resolved.scheme != "https") {
            null
        } else {
            CastStream(resolved.toString(), CastPlayback.mimeTypeOf(resolved))
        }
    }

    private fun createCrossfadeController() = CrossfadeController(
            scope,
            active = { requireNotNull(player) },
            // Null until the deferred spare build lands; the active
            // player stands in (distinct() in the controller makes
            // speed application a no-op for the missing half).
            standby = { spare ?: requireNotNull(player) },
            onHandoff = ::adoptPlayer,
            analysisFor = { item -> trackAnalyzer.analysisFor(item.mediaId) },
            requestAnalysis = { item, durationMs ->
                // Offline Mode ends analysis queueing too: a decode
                // pass (and its source resolution) for a transition
                // that cannot blend online rows is network/CPU spent
                // against the switch. TrackAnalyzer has no cancel
                // API for a pass already in flight — release() is
                // permanent — so in-flight work finishes, but
                // nothing new is queued while offline.
                if (!AppSettings.isOffline) {
                    item.localConfiguration?.uri?.let { uri ->
                        trackAnalyzer.request(item.mediaId, uri, durationMs / 1000.0)
                    }
                }
            },
            // "Incoming" and "outgoing" here are session roles, not players:
            // the session player's sink and the spare's. The controller maps
            // its two tracks onto them according to which side of the
            // mid-blend handoff it is on — so these read the role fields fresh
            // on every call rather than closing over an instance that will
            // have changed hands.
            filters = object : TransitionFilters {
                override fun incoming(lowPassHz: Float, highPassHz: Float) =
                    activeFilter.setCutoffs(lowPassHz, highPassHz)

                override fun outgoing(lowPassHz: Float, highPassHz: Float) =
                    spareFilter.setCutoffs(lowPassHz, highPassHz)

                override fun incomingLeadMs(): Long = activeFilter.leadUs / 1000

                override fun outgoingLeadMs(): Long = spareFilter.leadUs / 1000

                override fun incomingEcho(delaySeconds: Float, send: Float, dry: Float) =
                    activeFilter.setEcho(delaySeconds, send, dry)

                override fun outgoingEcho(delaySeconds: Float, send: Float, dry: Float) =
                    spareFilter.setEcho(delaySeconds, send, dry)

                override fun parkEchoes() {
                    transitionFilterA.parkEcho()
                    transitionFilterB.parkEcho()
                }
            },
            // Role-addressed like the filters above: incoming is the
            // session player's chain, outgoing the spare's.
            fades = object : CrossfadeFades {
                override fun incomingSchedule(startUs: Long, durationUs: Long, curve: (Float) -> Float) =
                    activeFade().scheduleCurve(startUs, durationUs, curve)

                override fun outgoingSchedule(startUs: Long, durationUs: Long, curve: (Float) -> Float) =
                    spareFade().scheduleCurve(startUs, durationUs, curve)

                override fun incomingSetTarget(gain: Float, durationMs: Long) =
                    activeFade().setTargetGain(gain, durationMs)

                override fun outgoingSetTarget(gain: Float, durationMs: Long) =
                    spareFade().setTargetGain(gain, durationMs)

                override fun incomingSnap(gain: Float) = activeFade().snapTo(gain)
                override fun outgoingSnap(gain: Float) = spareFade().snapTo(gain)
                override fun incomingGain(): Float = activeFade().currentGain
                override fun outgoingGain(): Float = spareFade().currentGain
            },
            analysisRunningFor = { item -> trackAnalyzer.isAnalysing(item.mediaId) },
            // The standby is still the spare when this runs — it only becomes
            // the session player at the handoff — so the incoming track is
            // levelled on its own sink before it renders a frame, and the
            // outgoing track keeps its own gain for the rest of the blend.
            onArmIncoming = { item, nextId -> spareLoudness().track(item.mediaId, nextId) },
            // Both sinks, not a role: the trim is about what the pair sums to.
            onBlendHeadroom = { trim ->
                // Remembered pre-duck, so lifting a duck mid-blend
                // restores the headroom the blend actually needs.
                lastBlendTrim = trim
                loudnessA.setBlendTrim(trim * duckTrimFactor())
                loudnessB.setBlendTrim(trim * duckTrimFactor())
            },
            onSettled = {
                if (boundedEditState.hasPendingEdits) {
                    scope.launch {
                        applyDeferredBoundedQueueEdit()
                    }
                }
            },
            versionSwapActive = { versionSwapJob?.isActive == true },
        )

    /**
     * Whether Like is offered for [item] — the player's own rule, so no surface
     * shows a heart the player doesn't: there has to be an account to record it
     * against, and a local file or a download has no YouTube identity to rate.
     */
    private fun canLike(item: MediaItem?): Boolean =
        item != null && SignedIn.state(this).value && item.toSong().localUri == null

    /** Favorite and Shuffle: the only actions shown on the phone notification. */
    private fun notificationButtons(): List<CommandButton> {
        val favorite = if (!canLike(player?.currentMediaItem)) null else CommandButton.Builder(
            if (LikeState.overrides.value[player?.currentMediaItem?.mediaId] == LikeStatus.LIKE) {
                CommandButton.ICON_HEART_FILLED
            } else {
                CommandButton.ICON_HEART_UNFILLED
            },
        )
            .setSessionCommand(favoriteCommand)
            .setDisplayName("Favorite")
            .build()
        val shuffleEnabled = QueueShuffle.enabled.value
        val shuffle = CommandButton.Builder(
            if (shuffleEnabled) {
                CommandButton.ICON_SHUFFLE_ON
            } else {
                CommandButton.ICON_SHUFFLE_OFF
            },
        )
            .setSessionCommand(shuffleCommand)
            .setDisplayName(if (shuffleEnabled) "Shuffle off" else "Shuffle on")
            .build()
        return listOfNotNull(favorite, shuffle)
    }

    /** Adds Radio/Revert for controllers with room for them, e.g. Android Auto. */
    private fun carButtons(): List<CommandButton> {
        val current = player?.currentMediaItem?.toSong()
        val station = current
            ?.takeIf { it.canStartStation() }
            ?.let {
                CommandButton.Builder(CommandButton.ICON_RADIO)
                    .setSessionCommand(startStationCommand)
                    .setDisplayName(getString(R.string.start_radio))
                    .build()
            }
        val revert = current
            ?.takeIf {
                it.hasYouTubeOriginal() &&
                    it.localUri == null &&
                    !OriginalVersion.isPinned(it.videoId)
            }
            ?.let {
                CommandButton.Builder(CommandButton.ICON_SYNC)
                    .setSessionCommand(revertToOriginalCommand)
                    .setDisplayName(getString(R.string.revert_to_original))
                    .build()
            }
        return notificationButtons() + listOfNotNull(station, revert)
    }

    /** Android Auto / Automotive controllers currently connected to the session. */
    private val carControllers = mutableSetOf<MediaSession.ControllerInfo>()

    /**
     * Pushes the current button state to every surface. The phone/lock-screen
     * notification is driven by Media3's own internal controller, so it gets
     * an explicit override limited to Favorite/Shuffle; every other connected
     * controller falls back to the broadcast layout, which also carries
     * Radio/Revert.
     *
     * Media3 mirrors the notification controller's layout into the platform
     * session's custom actions, and Android Auto reads the platform session,
     * not the broadcast layout. So while a car is connected the notification
     * override carries the car buttons too, or Radio/Revert vanish from Auto.
     */
    private fun refreshCustomLayouts() {
        val session = mediaSession ?: return
        val car = carButtons()
        session.setCustomLayout(car)
        session.getMediaNotificationControllerInfo()?.let {
            session.setCustomLayout(it, if (carControllers.isEmpty()) notificationButtons() else car)
        }
    }

    /**
     * Replaces everything around the current track with its YouTube Music
     * radio. The playing item itself is retained, so asking from Android Auto
     * does not restart the song or lose the current position.
     */
    private fun startStationFromSession() {
        val originalPlayer = player ?: return
        val currentItem = originalPlayer.currentMediaItem ?: return
        val seed = currentItem.toSong().takeIf { it.canStartStation() } ?: return
        val originalManualQueue = (0 until originalPlayer.mediaItemCount)
            .map { originalPlayer.getMediaItemAt(it) }
            .filterNot { it.fromAutoplay }
            .map { it.mediaId }

        stationActionJob?.cancel()
        stationActionJob = scope.launch {
            val radioSeed = seed.copy(radioName = seed.title)
            val related = loadAutoplayTracks(
                existing = listOf(radioSeed),
                seedSong = radioSeed,
                limit = INITIAL_STATION_TRACKS,
            ).getOrElse {
                TrackLog.w(
                    "BitChord",
                    "Android Auto station failed: ${it.message}",
                    about = seed.videoId,
                )
                return@launch
            }
            if (related.isEmpty()) return@launch

            val activePlayer = player ?: return@launch
            val activeManualQueue = (0 until activePlayer.mediaItemCount)
                .map { activePlayer.getMediaItemAt(it) }
                .filterNot { it.fromAutoplay }
                .map { it.mediaId }
            if (activePlayer.currentMediaItem?.mediaId != currentItem.mediaId ||
                activeManualQueue != originalManualQueue
            ) {
                return@launch
            }

            beginRadioQueue()
            val currentIndex = activePlayer.currentMediaItemIndex
            if (currentIndex + 1 < activePlayer.mediaItemCount) {
                activePlayer.removeMediaItems(currentIndex + 1, activePlayer.mediaItemCount)
            }
            if (currentIndex > 0) activePlayer.removeMediaItems(0, currentIndex)
            activePlayer.addMediaItems(1, related.map { it.toMediaItem() })
            saveQueueSnapshotImmediately(activePlayer)
        }
    }

    private var versionSwapJob: Job? = null
    private var versionSwapGeneration = 0

    /**
     * Seamlessly transitions between two versions/sources of the same track
     * (e.g. switching between YouTube film/video audio and release FLAC/streaming audio)
     * using a smooth equal-power crossfade across the two ExoPlayers so there is zero
     * audible stutter, gap, pause or loading hiccup.
     */
    private fun smoothSwapCurrentTrackVersion(
        targetMediaItem: MediaItem,
        onSwapCommitted: (() -> Unit)? = null,
    ) {
        val activePlayer = player ?: return
        val currentIndex = activePlayer.currentMediaItemIndex
        if (currentIndex !in 0 until activePlayer.mediaItemCount) return
        val currentItem = activePlayer.currentMediaItem ?: return
        // Listen Together plays the one track every member has, and a version
        // swap is a purely local choice about which cut of it to hear — see
        // [ListenTogether]'s own note on why Automix stays off in a party for
        // the same reason. The toggle is hidden client-side for this, but the
        // command can still arrive from a controller that predates the hide.
        if (ListenTogether.state.value.inParty) {
            TrackLog.d("UMtify", "version swap ignored: in a Listen Together party", about = currentItem.mediaId)
            return
        }
        // Never while Automix is mid-blend: both fades share the same
        // active/standby pair, and starting a version swap here would tear
        // the standby player away from a transition already using it. The
        // reverse — Automix arming while a version swap is running — is
        // guarded symmetrically in [createCrossfadeController].
        if (crossfade?.isTransitioning() == true) {
            TrackLog.d("BitChord", "version swap deferred: Automix is mid-transition", about = currentItem.mediaId)
            return
        }

        val sourceSong = currentItem.toSong()
        val targetSong = targetMediaItem.toSong()
        val smartAlignEnabled = AppSettings.smartVersionAlignment.value

        versionSwapJob?.cancel()
        val generation = ++versionSwapGeneration
        versionSwapJob = scope.launch(Dispatchers.Main) {
            val mediaId = targetMediaItem.mediaId
            swappingMediaId = mediaId
            if (smartAlignEnabled) {
                AppSettings.versionAlignmentInProgress.value = true
            }
            try {
                val startPosition = activePlayer.currentPosition
                val alignmentOffsetMs = if (smartAlignEnabled) {
                    prepareVersionAlignment(sourceSong, targetSong, startPosition)
                } else {
                    0L
                }

                if (player !== activePlayer ||
                    activePlayer.currentMediaItemIndex != currentIndex ||
                    activePlayer.currentMediaItem?.mediaId != sourceSong.videoId
                ) {
                    swappingMediaId = null
                    return@launch
                }

                val standbyPlayer = spare
                // Crossfade is unconditional except in Bit-Perfect mode,
                // where a volume morph would scale samples: there the swap
                // hard-cuts through the direct-replace path below.
                val canCrossfade = standbyPlayer != null &&
                    !isBitPerfectEffective() &&
                    (activePlayer.isPlaying || activePlayer.playbackState == Player.STATE_READY)

                if (!canCrossfade || standbyPlayer == null) {
                    val pos = (activePlayer.currentPosition + alignmentOffsetMs).coerceAtLeast(0L)
                    val wasPlaying = activePlayer.playWhenReady
                    activePlayer.replaceMediaItem(currentIndex, targetMediaItem)
                    activePlayer.seekTo(currentIndex, pos)
                    if (wasPlaying) activePlayer.play()
                    onSwapCommitted?.invoke()
                    refreshCustomLayouts()
                    swappingMediaId = null
                    return@launch
                }

                // Build replacement playlist for standby player
                val newItems = (0 until activePlayer.mediaItemCount).map { i ->
                    if (i == currentIndex) targetMediaItem else activePlayer.getMediaItemAt(i)
                }
                val wasPlaying = activePlayer.playWhenReady
                val alignedStartPos = (activePlayer.currentPosition + alignmentOffsetMs).coerceAtLeast(0L)

            // Reset and configure standby player
            standbyPlayer.stop()
            standbyPlayer.clearMediaItems()
            standbyPlayer.skipSilenceEnabled = activePlayer.skipSilenceEnabled
            standbyPlayer.repeatMode = activePlayer.repeatMode
            standbyPlayer.shuffleModeEnabled = activePlayer.shuffleModeEnabled
            // The listener's speed, not the active player's: straight after an
            // Advanced Automix blend the active player is still easing off its
            // beatmatch stretch, and copying that would keep it for good.
            standbyPlayer.setPlaybackSpeed(if (isBitPerfectEffective()) 1.0f else AppSettings.playbackSpeed.value)
            standbyPlayer.volume = 0f
            standbyPlayer.setMediaItems(newItems, currentIndex, alignedStartPos)
            spareLoudness().track(mediaId, nextMediaIdOf(standbyPlayer))
            standbyPlayer.playWhenReady = false
            standbyPlayer.prepare()

            // Wait for standby to buffer and reach STATE_READY in the background
            val timeoutAt = SystemClock.elapsedRealtime() + 7_000L
            var isReady = false
            while (isActive && SystemClock.elapsedRealtime() < timeoutAt) {
                if (player !== activePlayer ||
                    activePlayer.currentMediaItemIndex != currentIndex
                ) {
                    // Active player moved to another track or was changed
                    standbyPlayer.stop()
                    standbyPlayer.clearMediaItems()
                    standbyPlayer.volume = 1f
                    swappingMediaId = null
                    return@launch
                }

                if (standbyPlayer.playbackState == Player.STATE_READY) {
                    isReady = true
                    break
                }
                if (standbyPlayer.playbackState == Player.STATE_IDLE && standbyPlayer.playerError != null) {
                    break
                }
                delay(20)
            }

            if (!isReady) {
                TrackLog.w("BitChord", "version swap standby player failed to prepare, applying directly", about = mediaId)
                standbyPlayer.stop()
                standbyPlayer.clearMediaItems()
                standbyPlayer.volume = 1f
                swappingMediaId = null
                val pos = (activePlayer.currentPosition + alignmentOffsetMs).coerceAtLeast(0L)
                activePlayer.replaceMediaItem(currentIndex, targetMediaItem)
                activePlayer.seekTo(currentIndex, pos)
                if (wasPlaying) activePlayer.play()
                onSwapCommitted?.invoke()
                onTrackBecameCurrent(
                    targetMediaItem,
                    previousEnded = false,
                    reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                    alreadyAudible = true,
                )
                refreshCustomLayouts()
                return@launch
            }

            // Sync playback position with exact live position right before starting playback on standby
            val livePos = activePlayer.currentPosition
            val targetLivePos = (livePos + alignmentOffsetMs).coerceAtLeast(0L)
            standbyPlayer.seekTo(currentIndex, targetLivePos)

            val willPlay = wasPlaying && activePlayer.playWhenReady
            if (willPlay) {
                // Start it right away rather than waiting the seek out first:
                // the outgoing player keeps running through every one of these
                // steps, so each moment the incoming one spends frozen before
                // its audio actually starts is a moment it enters the fade
                // behind — a few hundred reads as a doubled word rather than
                // as an alignment.
                standbyPlayer.play()
                val runningTimeout = SystemClock.elapsedRealtime() + 600L
                while (isActive && !standbyPlayer.isPlaying && SystemClock.elapsedRealtime() < runningTimeout) {
                    delay(10)
                }
                if (standbyPlayer.isPlaying) {
                    // Now that it is producing audio — still at zero volume —
                    // put it exactly where the outgoing player is *now*. The
                    // near-seek lands inside the buffer it already holds, so
                    // the drift accumulated above collapses to this seek's own
                    // resume time, which is the one part that cannot go.
                    standbyPlayer.seekTo(
                        currentIndex,
                        (activePlayer.currentPosition + alignmentOffsetMs).coerceAtLeast(0L),
                    )
                    val resyncTimeout = SystemClock.elapsedRealtime() + 300L
                    while (isActive && standbyPlayer.playbackState != Player.STATE_READY && SystemClock.elapsedRealtime() < resyncTimeout) {
                        delay(10)
                    }
                }
            } else {
                // Paused swap: nothing is running on either side, so the first
                // seek is already exact — it only has to finish before the
                // fade adopts the player.
                val seekTimeout = SystemClock.elapsedRealtime() + 400L
                while (isActive && standbyPlayer.playbackState != Player.STATE_READY && SystemClock.elapsedRealtime() < seekTimeout) {
                    delay(10)
                }
            }

            // Smooth equal-power crossfade transition (~550ms audio morph)
            val swapCrossfadeMs = 550L
            val fadeStart = SystemClock.elapsedRealtime()
            if (!smartAlignEnabled) {
                AppSettings.smartMixInProgress.value = true
            }

            try {
                while (isActive) {
                    val elapsed = SystemClock.elapsedRealtime() - fadeStart
                    val progress = (elapsed.toFloat() / swapCrossfadeMs).coerceIn(0f, 1f)

                    if (player !== activePlayer || activePlayer.currentMediaItemIndex != currentIndex) {
                        standbyPlayer.stop()
                        standbyPlayer.clearMediaItems()
                        standbyPlayer.volume = 1f
                        activePlayer.volume = 1f
                        swappingMediaId = null
                        return@launch
                    }

                    if (standbyPlayer.playWhenReady != activePlayer.playWhenReady) {
                        standbyPlayer.playWhenReady = activePlayer.playWhenReady
                    }

                    val inGain = sin(progress * (PI / 2.0)).toFloat()
                    val outGain = cos(progress * (PI / 2.0)).toFloat()
                    standbyPlayer.volume = inGain * duckVolumeFactor()
                    activePlayer.volume = outGain * duckVolumeFactor()
                    // The same headroom a crossfade takes, and for the same
                    // reason — see [LoudnessProcessor]. More so here: two
                    // versions of one song line up peak for peak.
                    val swapTrim = blendHeadroomTrim(inGain, outGain)
                    lastBlendTrim = swapTrim
                    loudnessA.setBlendTrim(swapTrim * duckTrimFactor())
                    loudnessB.setBlendTrim(swapTrim * duckTrimFactor())

                    if (progress >= 1f) break
                    delay(16)
                }

                // Adopt incoming player cleanly
                adoptPlayerForVersionSwap(outgoing = activePlayer, incoming = standbyPlayer)
                onSwapCommitted?.invoke()
            } finally {
                lastBlendTrim = 1f
                loudnessA.setBlendTrim(duckTrimFactor())
                loudnessB.setBlendTrim(duckTrimFactor())
                if (!smartAlignEnabled) {
                    AppSettings.smartMixInProgress.value = false
                }
            }
            } finally {
                if (generation == versionSwapGeneration) {
                    AppSettings.versionAlignmentInProgress.value = false
                }
            }
        }
    }

    /**
     * Fetches the other cut's opening and measures its offset against the
     * playing one. Playback stays on the current version until this returns.
     *
     * Returns `0` — no shift — rather than refusing the switch: a swap landing
     * on the wrong second beats staying put. What it never does is return `0`
     * silently. [VersionAudioAligner.status] walks fetch → measure → result
     * the whole way through and stays at the result once the swap lands, so
     * stats for nerds can say which of the three happened and what the shift
     * came out as.
     */
    /**
     * One measurement per pair, shared by every caller that asks for it, and
     * launched on [scope] rather than on whichever caller asked first.
     *
     * That is the whole point: [versionSwapJob] gets cancelled every time a
     * newer switch outranks it or the listener backs out, and before this the
     * FFT pass cancelled with it — so backing out of a switch and asking for
     * it again a moment later paid for the decode and the correlation twice.
     * A caller that stops waiting now only stops *waiting*; the pass keeps
     * running here and still lands in [VersionAudioAligner]'s cache for
     * whoever asks next, including a caller that never existed yet when this
     * was started.
     */
    private val versionAlignmentMeasurements = ConcurrentHashMap<Pair<String, String>, Deferred<Long?>>()

    private fun measureVersionAlignmentAsync(sourceSong: Song, targetSong: Song): Deferred<Long?> {
        val sourceId = sourceSong.videoId
        val targetId = targetSong.videoId
        val key = sourceId to targetId
        VersionAudioAligner.getCachedOffsetMs(sourceId, targetId)?.let { return CompletableDeferred(it) }
        versionAlignmentMeasurements[key]?.let { return it }
        val deferred = scope.async(Dispatchers.Main) {
            try {
                val sourceUri = Uri.parse(sourceSong.localUri ?: AutomixAnalysisSource.opusUri(sourceId))
                val targetUri = Uri.parse(targetSong.localUri ?: AutomixAnalysisSource.opusUri(targetId))
                withContext(Dispatchers.IO) {
                    // Together rather than one after the other: two independent
                    // range reads that the sequential version made the listener pay
                    // for in series, on top of a wait they were already in.
                    val sourceHead = async {
                        sourceSong.localUri != null ||
                            AudioCache.awaitAnalysisHead(sourceUri, ALIGNMENT_HEAD_TIMEOUT_MS)
                    }
                    val targetHead = async {
                        targetSong.localUri != null ||
                            AudioCache.awaitAnalysisHead(targetUri, ALIGNMENT_HEAD_TIMEOUT_MS)
                    }
                    val sourceReady = sourceHead.await()
                    val targetReady = targetHead.await()
                    if (!sourceReady || !targetReady) {
                        // Carried on to the measurement anyway: the aligner opens
                        // whatever opening is largest on disk, and a short one
                        // still correlates better than not trying at all.
                        TrackLog.w(
                            "BitChord",
                            "version alignment head short on disk (source=$sourceReady, " +
                                "target=$targetReady) for '${sourceSong.title}'",
                            sourceId,
                        )
                    }
                }
                withTimeoutOrNull(ALIGNMENT_MEASURE_TIMEOUT_MS) {
                    VersionAudioAligner.findOffsetMs(
                        context = this@PlaybackService,
                        sourceSong = sourceSong,
                        targetSong = targetSong,
                    )
                }
            } finally {
                // The cache entry [VersionAudioAligner] wrote on success is the
                // one that matters from here on; this map only exists to fold
                // concurrent askers into the one pass actually running.
                versionAlignmentMeasurements.remove(key)
            }
        }
        versionAlignmentMeasurements[key] = deferred
        return deferred
    }

    private suspend fun prepareVersionAlignment(
        sourceSong: Song,
        targetSong: Song,
        currentPosMs: Long,
    ): Long {
        val sourceId = sourceSong.videoId
        val targetId = targetSong.videoId

        VersionAudioAligner.getCachedOffsetMs(sourceId, targetId)?.let { cached ->
            val cachedToken = VersionAudioAligner.beginAttempt(sourceId, targetId)
            VersionAudioAligner.publishPhase(
                cachedToken,
                VersionAudioAligner.CutPhase.ALIGNED,
                cached,
                fromCache = true,
            )
            return cached
        }

        val token = VersionAudioAligner.beginAttempt(sourceId, targetId)
        try {
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FETCHING)
            val deferred = measureVersionAlignmentAsync(sourceSong, targetSong)
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.MEASURING)
            val measured = deferred.await()
            if (measured == null) {
                TrackLog.w(
                    "BitChord",
                    "version alignment found nothing to measure for '${sourceSong.title}'; switching with no shift",
                    sourceId,
                )
                VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FAILED)
                return 0L
            }
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.ALIGNED, measured)
            return measured
        } catch (e: CancellationException) {
            // Outranked by a second switch, or the service went away mid-measure.
            // Left as it stands, the status line would keep reporting a swap
            // that is never going to land. The measurement itself is
            // unaffected — see [measureVersionAlignmentAsync].
            VersionAudioAligner.publishPhase(token, VersionAudioAligner.CutPhase.FAILED)
            throw e
        }
    }

    private fun adoptPlayerForVersionSwap(outgoing: ExoPlayer, incoming: ExoPlayer) {
        // Focus is the service's, held across the swap — see [adoptPlayer].
        requestAudioFocusIfPlaying()

        outgoing.removeListener(playbackListener)
        outgoing.removeAnalyticsListener(formatListener)

        player = incoming
        spare = outgoing

        val heldFilter = activeFilter
        activeFilter = spareFilter
        spareFilter = heldFilter

        incoming.addListener(playbackListener)
        incoming.addAnalyticsListener(formatListener)

        mediaSession?.player = newSessionPlayer(incoming, requireNotNull(crossfade))

        incoming.volume = 1f
        outgoing.stop()
        outgoing.clearMediaItems()
        outgoing.volume = 1f
        // The swap ramped player volume (same-track morph, not a crossfade
        // curve); make sure neither chain is left on a fade gain either.
        fadeA.snapTo(1f)
        fadeB.snapTo(1f)

        swappingMediaId = null
        refreshCustomLayouts()

        // Record the crossfade-adopted track in Recents immediately.
        // onMediaItemTransition is not called for a crossfade handoff, so
        // this is the only path that fires for blended advances.
        scope.launch(Dispatchers.IO) {
            runCatching {
                incoming.currentMediaItem
                    ?.toSong()
                    ?.takeIf { it.videoId.isNotBlank() }
                    ?.let { RecentPlays.markPlayed(it) }
            }
        }

        onTrackBecameCurrent(
            incoming.currentMediaItem,
            previousEnded = false,
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            alreadyAudible = true,
        )
    }

    /** Reopens the current song through YouTube and remembers that choice. */
    private fun revertCurrentToOriginal() {
        val activePlayer = player ?: return
        val index = activePlayer.currentMediaItemIndex
        if (index !in 0 until activePlayer.mediaItemCount) return
        val song = activePlayer.currentMediaItem?.toSong() ?: return
        if (!song.hasYouTubeOriginal() ||
            song.localUri != null ||
            OriginalVersion.isPinned(song.videoId)
        ) {
            return
        }

        OriginalVersion.pin(song.videoId)
        // A manual revert is the listener rejecting whatever the second look
        // was about to hand them; it has to stop now, and the badge with it.
        abandonUpgradeFor(song.videoId)
        val position = activePlayer.currentPosition
        val wasPlaying = activePlayer.isPlaying
        swappingMediaId = song.videoId
        activePlayer.replaceMediaItem(index, song.toDirectYouTubeMediaItem())
        activePlayer.seekTo(index, position)
        if (wasPlaying) activePlayer.play()
        refreshCustomLayouts()
    }

    /**
     * Swaps the current track to an alternate version (video/audio).
     * This is called from the UI when the user wants to switch between
     * video and audio versions of a track.
     */
    private fun swapCurrentToVersion(args: Bundle) {
        val activePlayer = player ?: return
        val index = activePlayer.currentMediaItemIndex
        if (index !in 0 until activePlayer.mediaItemCount) return
        val song = activePlayer.currentMediaItem?.toSong() ?: return

        val targetVideoId = args.getString("targetVideoId")
        val targetIsVideo = args.getBoolean("targetIsVideo", false)

        if (targetVideoId == null || targetVideoId == song.videoId) return

        val position = activePlayer.currentPosition
        val wasPlaying = activePlayer.isPlaying
        // The old track's second look is about the copy being left behind.
        abandonUpgradeFor(song.videoId)
        // The new item has a different id, so the transition callback must be
        // told to treat it as the same listen, not a new track to record.
        swappingMediaId = targetVideoId
        PlaybackTracker.onVersionSwapped(song.videoId, targetVideoId)

        // Create the target song with the appropriate flags
        val targetSong = song.copy(
            videoId = targetVideoId,
            isVideo = targetIsVideo,
            isVideoOrigin = if (targetIsVideo) false else song.isVideoOrigin,
        )

        activePlayer.replaceMediaItem(index, targetSong.toMediaItem())
        activePlayer.seekTo(index, position)
        if (wasPlaying) activePlayer.play()
        refreshCustomLayouts()
    }

    private fun toggleShuffleFromSession() {
        val window = boundedContextWindow
        if (window != null && !ListenTogether.state.value.inParty) {
            val target = !(boundedEditState.desiredShuffle ?: window.isShuffleEnabled)
            boundedEditState = BoundedQueueEdits.requestShuffle(
                boundedEditState,
                desiredShuffle = target,
            )
            if (crossfade?.isTransitioning() != true) applyDeferredBoundedQueueEdit()
            return
        }
        // A party's queue is the server's, not the album last played here.
        // A stale canonical order would let turning shuffle off splice that
        // album back in whenever the party plays one of its tracks.
        if (ListenTogether.state.value.inParty) QueueShuffle.clearCanonicalContext()
        player?.let(QueueShuffle::toggle)
        refreshCustomLayouts()
    }

    /**
     * The widget's Repeat key: off → all → one → off, the same cycle the player
     * screen runs. Persisted and applied through the session player, which
     * forwards to whichever player is actually the speaker, so a Cast or watch
     * session cycles on the device that is playing. [onRepeatModeChanged]
     * republishes the widgets with the new mode.
     */
    private fun toggleRepeatFromSession() {
        val current = mediaSession?.player?.repeatMode ?: player?.repeatMode ?: return
        val next = when (current) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        AppSettings.setRepeatMode(next)
        (mediaSession?.player ?: player)?.repeatMode = next
    }

    /**
     * Latest desired shuffle state wins. Nothing logical is mutated until the
     * actual crossfade settlement callback; thus the outgoing and standby
     * queues cannot be based on different generations of the logical order.
     */
    private fun applyDeferredBoundedQueueEdit() {
        val exoPlayer = player ?: return
        val window = boundedContextWindow ?: return
        if (ListenTogether.state.value.inParty || crossfade?.isTransitioning() == true) return
        val settlement = BoundedQueueEdits.settle(
            state = boundedEditState,
            settledGeneration = boundedEditState.contextGeneration,
        )
        val edit = settlement.edit ?: return
        boundedEditState = settlement.state
        boundedContextAnchor(exoPlayer)?.let { anchor ->
            if (window.currentCanonicalIndex != anchor) window.jumpTo(anchor)
        }
        if (edit.desiredShuffle != null) {
            window.setShuffle(edit.desiredShuffle)
            QueueShuffle.setEnabled(edit.desiredShuffle)
            AppSettings.setShuffleEnabled(edit.desiredShuffle)
            replaceBoundedUpcoming(exoPlayer, window)
        }
        if (edit.refresh) replaceBoundedUpcoming(exoPlayer, window)
        if (edit.topUp) {
            applyBoundedContextTopUp()
        }
        refreshCustomLayouts()
    }

    /** Replace only the bounded upcoming tail, retaining current/history and tiers. */
    private fun replaceBoundedUpcoming(exoPlayer: ExoPlayer, window: QueueWindow) {
        val snapshot = boundedContextRegistry.snapshot() ?: return
        if (snapshot.contextToken != boundedContextToken) return
        window.extendTo(snapshot.songs.size)
        val from = exoPlayer.currentMediaItemIndex + 1
        if (from < 0) return
        val existing = (from until exoPlayer.mediaItemCount).map(exoPlayer::getMediaItemAt)
        val users = existing.filter { it.queueTier == QueueTier.USER_QUEUE }
        val autoplay = existing.filter { it.queueTier == QueueTier.AUTOPLAY }
        val existingContext = existing.filter { it.queueTier == QueueTier.CONTEXT }
            .associateBy { QueueWindowEntry(it.canonicalIndex ?: -1, it.contextCycleId ?: window.cycleId) }
        val context = BoundedQueuePlanner.physicalUpcoming(
            window = window,
            repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL &&
                BoundedQueuePlanner.canRepeat(snapshot.continuationState),
        ).map { entry ->
            existingContext[entry] ?: boundedMediaItem(
                snapshot.songs[entry.canonicalIndex], entry.canonicalIndex, entry.cycleId,
            )
        }
        QueueShuffle.replaceChanged(exoPlayer, from, exoPlayer.mediaItemCount, users + context + autoplay)
    }

    /**
     * Installs the first bounded window for an album/playlist request.  The
     * complete list stays in [boundedContextRegistry]; only the bounded plan is
     * converted to Media3 items.  This command is intentionally handled by the
     * service so the physical edit uses the raw ExoPlayer and never trips the
     * PartySync user-intent path.
     */
    private fun startBoundedContext(args: Bundle) {
        val exoPlayer = player ?: return
        val requestToken = args.getString(EXTRA_BOUNDED_CONTEXT_SONGS) ?: return
        val request = BoundedContextRequests.take(requestToken) ?: return
        if (CastController.state.value.casting || castPlayback.active) {
            // MainActivity normally keeps Cast on the full-queue path. This
            // closes the race where a receiver connects after the tap but
            // before this session command is handled.
            BoundedContextRequests.discard(requestToken)
            return
        }
        BoundedContextPersistence.clearImmediately()
        boundedEditState = BoundedQueueEdits.invalidateContext(boundedEditState)

        val source = request.source
        val requestedSongs = request.songs
            .filterNot { it.isUnresolvedSpotify }
            .map { it.copy(
                queueTier = QueueTier.CONTEXT,
                strictQueueContext = true,
                playbackSource = source.title,
                playbackSourceType = source.type,
                playbackSourceId = source.id,
            ) }
        if (requestedSongs.isEmpty()) return

        val requestedIndex = request.startIndex
            .coerceIn(requestedSongs.indices)
        val selectedKey = requestedSongs[requestedIndex].contextEntryKey()
        val contextToken = "${source.type.name}:${source.id.orEmpty()}:${UUID.randomUUID()}"
        val registered = boundedContextRegistry.register(
            contextToken = contextToken,
            sourceKey = "${source.type.name}:${source.id.orEmpty()}",
            browseId = source.id,
            songs = requestedSongs,
            continuationToken = request.continuationToken,
        )
        val selectedIndex = registered.songs.indexOfFirst { it.contextEntryKey() == selectedKey }
            .takeIf { it >= 0 } ?: 0
        val shuffle = request.shuffle
        val window = QueueWindow(registered.songs.size).startAt(selectedIndex, shuffle)

        val previousBoundedSource = boundedContextSource
        boundedContinuationJob?.cancel()
        boundedContextWindow = window
        boundedContextToken = contextToken
        boundedContextSource = source
        boundedContextRequest = request
        BoundedContextRequests.publish(request, registered)

        val currentIndex = exoPlayer.currentMediaItemIndex
        val upcoming = if (currentIndex in 0 until exoPlayer.mediaItemCount) {
            (currentIndex + 1 until exoPlayer.mediaItemCount).map { exoPlayer.getMediaItemAt(it) }
        } else {
            emptyList()
        }
        // Strict context: hand-queued rows survive only inside the same
        // playlist/album/folder they were queued in; a previous AutoPlay
        // tail never follows into a bounded context.
        val sameBoundedContext = previousBoundedSource != null &&
            previousBoundedSource.type == source.type &&
            ((source.id != null && previousBoundedSource.id == source.id) ||
                (source.id == null && previousBoundedSource.title == source.title))
        val userQueue = if (sameBoundedContext) {
            upcoming.filter { it.queueTier == QueueTier.USER_QUEUE }.map(MediaItem::toSong)
        } else {
            emptyList()
        }
        val autoplay = emptyList<Song>()
        val repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL
        val plan = BoundedQueuePlanner.buildInitialPlan(
            contextSnapshot = registered,
            selectedIndex = selectedIndex,
            queueWindow = window,
            preservedUserQueue = userQueue,
            existingAutoplay = if (repeatAll) emptyList() else autoplay,
            repeatAll = repeatAll,
        )

        QueueShuffle.setCanonicalContext(
            registered.songs.mapIndexed { index, song ->
                val canonical = song.copy(queueEntryId = "context:$contextToken:$index")
                QueueShuffle.withQueueMetadata(
                    canonical.toMediaItem(),
                    newEntryId = canonical.queueEntryId,
                    newCanonicalIndex = index,
                    newTier = QueueTier.CONTEXT,
                )
            },
        )

        val items = boundedMediaItems(plan, window)
        val start = plan.history.size
        exoPlayer.setMediaItems(items, start.coerceIn(items.indices), 0L)
        saveBoundedContextSnapshot(exoPlayer)
        exoPlayer.prepare()
        performFadeInPlay(exoPlayer) { exoPlayer.play() }
        startBoundedContinuationLoading(contextToken)
    }

    /** Clears local bounded state before a non-context queue replaces the player. */
    private fun clearBoundedContext() {
        boundedEditState = BoundedQueueEdits.invalidateContext(boundedEditState)
        boundedContextRequest?.handoffToken?.let(BoundedContextRequests::discard)
        boundedContinuationJob?.cancel()
        boundedContinuationJob = null
        boundedTopUpJob?.cancel()
        boundedTopUpJob = null
        boundedContextRegistry.register(
            contextToken = "cleared:${UUID.randomUUID()}",
            sourceKey = "cleared",
            browseId = null,
            songs = emptyList(),
            continuationToken = null,
        )
        BoundedContextPersistence.clearImmediately()
        boundedContextWindow = null
        boundedContextToken = null
        boundedContextSource = null
        boundedContextRequest = null
        QueueShuffle.clearCanonicalContext()
    }

    /** Follows the continuation independently of the detail-page lifecycle. */
    private fun startBoundedContinuationLoading(contextToken: String) {
        // The rest of an album or playlist is a request away, and Offline Mode
        // says no requests. Without this the walk keeps appending rows the gate
        // refuses, and the top-up that mirrors the logical window into the player
        // puts back exactly what [pruneQueueToOffline] took out.
        if (AppSettings.isOffline) return
        boundedContinuationJob?.cancel()
        boundedContinuationJob = scope.launch {
            var failures = 0
            while (isActive && boundedContextToken == contextToken) {
                val request = boundedContextRegistry.claimContinuation(contextToken) ?: return@launch
                val page = withContext(Dispatchers.IO) {
                    YtMusicRepository.moreSongs(request.continuationToken).getOrNull()
                }
                if (page == null) {
                    // fail() leaves the token claimable. A single dropped
                    // request used to end loading for good, leaving both the
                    // queue and the page cut short; retry with backoff, then
                    // hand the walk back to the detail page.
                    boundedContextRegistry.fail(request)
                    if (++failures > BOUNDED_CONTINUATION_RETRIES_MS.size) {
                        boundedContextRequest?.handoffToken?.let(BoundedContextRequests::release)
                        return@launch
                    }
                    delay(BOUNDED_CONTINUATION_RETRIES_MS[failures - 1])
                    continue
                }
                failures = 0
                val source = boundedContextSource
                val songs = page.songs.map { song ->
                    if (source == null) song else song.copy(
                        queueTier = QueueTier.CONTEXT,
                        playbackSource = source.title,
                        playbackSourceType = source.type,
                        playbackSourceId = source.id,
                    )
                }
                val result = boundedContextRegistry.complete(
                    request,
                    ContinuationPage(songs = songs, continuationToken = page.continuation),
                )
                if (result.status != ContinuationResultStatus.COMPLETED) return@launch
            }
        }
    }

    private fun scheduleBoundedContextTopUp() {
        if (boundedContextWindow == null || boundedContextToken == null) return
        boundedEditState = BoundedQueueEdits.requestTopUp(boundedEditState)
        if (boundedTopUpJob?.isActive == true) return
        boundedTopUpJob = scope.launch {
            if (ListenTogether.state.value.inParty) return@launch
            if (crossfade?.isTransitioning() == true) {
                return@launch
            }
            applyBoundedContextTopUp()
            boundedEditState = boundedEditState.copy(topUpPending = false)
        }
    }

    private fun applyBoundedContextTopUp() {
        val exoPlayer = player ?: return
        val window = boundedContextWindow ?: return
        val snapshot = boundedContextRegistry.snapshot() ?: return
        if (snapshot.contextToken != boundedContextToken) return
        window.extendTo(snapshot.songs.size)
        val currentIndex = boundedContextAnchor(exoPlayer) ?: window.currentCanonicalIndex ?: return
        if (window.currentCanonicalIndex != currentIndex) {
            window.jumpTo(currentIndex)
        }
        val now = exoPlayer.currentMediaItemIndex
        val afterCurrent = if (now in 0 until exoPlayer.mediaItemCount) {
            (now + 1 until exoPlayer.mediaItemCount).map { exoPlayer.getMediaItemAt(it) }
        } else emptyList()
        val existingEntries = afterCurrent
            .filter { it.queueTier == QueueTier.CONTEXT }
            .mapNotNull { item ->
                val canonicalIndex = QueueShuffle.getCanonicalIndex(item) ?: return@mapNotNull null
                QueueWindowEntry(canonicalIndex, item.contextCycleId ?: window.cycleId)
            }
        val repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL &&
            BoundedQueuePlanner.canRepeat(snapshot.continuationState)
        val additions = BoundedQueuePlanner.topUpEntries(
            window = window,
            materialized = existingEntries,
            repeatAll = repeatAll,
        )
        if (additions.isEmpty()) return
        val autoplayIndex = (now + 1 until exoPlayer.mediaItemCount)
            .firstOrNull { exoPlayer.getMediaItemAt(it).queueTier == QueueTier.AUTOPLAY }
            ?: exoPlayer.mediaItemCount
        val items = additions.mapNotNull { entry ->
            val song = snapshot.songs.getOrNull(entry.canonicalIndex)
                ?: return@mapNotNull null
            // Offline, the top-up must not put back the online
            // context rows the prune just removed; only rows the
            // device can actually play are materialised.
            if (AppSettings.isOffline &&
                Downloads.verifiedSavedUri(song.videoId) == null &&
                !song.localUri.orEmpty().startsWith("file://") &&
                !song.localUri.orEmpty().startsWith("content://") &&
                song.localPath.isNullOrBlank()
            ) {
                return@mapNotNull null
            }
            boundedMediaItem(song, entry.canonicalIndex, entry.cycleId)
        }
        if (items.isEmpty()) return
        exoPlayer.addMediaItems(autoplayIndex, items)
    }

    private fun boundedContextAnchor(exoPlayer: ExoPlayer): Int? {
        val current = exoPlayer.currentMediaItem
        if (current?.queueTier == QueueTier.CONTEXT) {
            QueueShuffle.getCanonicalIndex(current)?.let { return it }
        }
        val currentIndex = exoPlayer.currentMediaItemIndex
        for (index in currentIndex - 1 downTo 0) {
            val item = exoPlayer.getMediaItemAt(index)
            if (item.queueTier == QueueTier.CONTEXT) {
                QueueShuffle.getCanonicalIndex(item)?.let { return it }
            }
        }
        return null
    }

    private fun syncBoundedContextCursor(exoPlayer: ExoPlayer, mediaItem: MediaItem?) {
        val window = boundedContextWindow ?: return
        if (ListenTogether.state.value.inParty) return
        if (mediaItem?.queueTier != QueueTier.CONTEXT) return
        val canonicalIndex = QueueShuffle.getCanonicalIndex(mediaItem) ?: return
        val cycle = mediaItem.contextCycleId
        if (cycle != null) {
            window.commit(QueueWindowEntry(canonicalIndex, cycle))
        } else if (window.currentCanonicalIndex != canonicalIndex) {
            window.jumpTo(canonicalIndex)
        }
    }

    /** Re-establishes the local bounded projection after PartySync gives up ownership. */
    private fun rebuildBoundedContextAfterParty() {
        val exoPlayer = player ?: return
        val window = boundedContextWindow ?: return
        val snapshot = boundedContextRegistry.snapshot() ?: return
        if (snapshot.contextToken != boundedContextToken) return
        val anchor = boundedContextAnchor(exoPlayer)
        if (anchor == null || anchor !in snapshot.songs.indices) {
            // The party may have replaced the queue with tracks that have no
            // local canonical identity. Preserve that queue rather than reset
            // playback into an unproven bounded reconstruction.
            clearBoundedContext()
            return
        }
        if (window.currentCanonicalIndex != anchor) window.jumpTo(anchor)
        // Shuffle toggled in the party cleared this; the projection needs it back.
        QueueShuffle.setCanonicalContext(
            snapshot.songs.mapIndexed { index, song ->
                val canonical = song.copy(queueEntryId = "context:${snapshot.contextToken}:$index")
                QueueShuffle.withQueueMetadata(
                    canonical.toMediaItem(),
                    newEntryId = canonical.queueEntryId,
                    newCanonicalIndex = index,
                    newTier = QueueTier.CONTEXT,
                )
            },
        )
        boundedEditState = BoundedQueueEdits.requestRefresh(boundedEditState)
        if (crossfade?.isTransitioning() != true) applyDeferredBoundedQueueEdit()
    }

    private fun boundedMediaItems(plan: BoundedContextPlan, window: QueueWindow): List<MediaItem> {
        val canonical = plan.canonicalContext
        val history = plan.history.map { song ->
            boundedMediaItem(song, canonical.indexOfFirst { it.contextEntryKey() == song.contextEntryKey() }, window.cycleId)
        }
        val current = boundedMediaItem(plan.current, plan.currentCanonicalIndex, window.cycleId)
        val user = plan.userQueue.map { it.copy(queueEntryId = it.queueEntryId ?: UUID.randomUUID().toString()).toMediaItem() }
        val context = plan.contextUpcoming.map { entry ->
            boundedMediaItem(canonical[entry.canonicalIndex], entry.canonicalIndex, entry.cycleId)
        }
        val autoplay = plan.autoplay.map { it.copy(queueEntryId = it.queueEntryId ?: UUID.randomUUID().toString()).toMediaItem() }
        return history + listOf(current) + user + context + autoplay
    }

    private fun boundedMediaItem(song: Song, canonicalIndex: Int, cycleId: Long): MediaItem {
        val entry = song.copy(
            queueTier = QueueTier.CONTEXT,
            queueEntryId = "window:${UUID.randomUUID()}",
        )
        return QueueShuffle.withQueueMetadata(
            entry.toMediaItem(),
            newEntryId = entry.queueEntryId,
            newCanonicalIndex = canonicalIndex,
            newTier = QueueTier.CONTEXT,
            newContextCycleId = cycleId,
        )
    }

    private fun toggleAutoplayFromNotification() {
        val party = ListenTogether.state.value
        val enabled = if (party.inParty) !party.playback.autoplayEnabled else !AppSettings.autoplay.value
        AppSettings.setAutoplay(enabled)
        if (party.inParty) {
            // The party owns this setting while connected. The state frame
            // wakes whichever connected member currently won the supplier
            // election, including after the host has become unreachable.
            ListenTogether.setAutoplay(enabled)
            refreshCustomLayouts()
            return
        }
        if (enabled) {
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            loadAutoplayForCurrentTrack()
        } else {
            autoplayLoadJob?.cancel()
            autoplayLoadJob = null
            autoplaySeed = null
            dropAutoplayTracksFromQueue()
            // Switching AutoPlay off is the listener saying they don't want
            // those tracks; leaving a stash behind would put them back the next
            // time repeat-all ended.
            repeatAllStash = emptyList()
            repeatAllStashSeed = null
        }
        refreshCustomLayouts()
    }

    /**
     * Tops the queue back up to [MAX_QUEUED_AUTOPLAY] AutoPlay-suggested tracks
     * ahead of whatever is currently playing. Run on every track change rather
     * than only once the queue runs dry, so a freshly played suggestion is
     * replaced by a new one appended after the ones still waiting instead of
     * everything arriving in one burst at the end of the queue.
     */
    private fun loadAutoplayForCurrentTrack() {
        val exoPlayer = player ?: return
        // Suggestions are fetched, and a suggestion is a track that is not on
        // this device yet. Offline Mode is not a network that might fail — it is
        // a promise that nothing is asked of one, so the radio stays off rather
        // than filling the queue with rows the gate is about to refuse.
        if (AppSettings.isOffline) return
        val party = ListenTogether.state.value
        if (!autoplayEnabled(party) ||
            exoPlayer.repeatMode == Player.REPEAT_MODE_ALL ||
            (party.inParty && autoplaySupplierId(party) != party.you?.memberId)
        ) {
            return
        }
        // Strict contexts (local folder, Downloads, playlist, album) play
        // only their own tracks: AutoPlay never tops them up. It remains
        // for single-song and radio starts.
        if (boundedContextWindow != null) return
        if ((0 until exoPlayer.mediaItemCount).any {
                val item = exoPlayer.getMediaItemAt(it)
                item.queueTier == QueueTier.CONTEXT && item.toSong().strictQueueContext
            }
        ) {
            return
        }
        val current = exoPlayer.currentMediaItem?.toSong() ?: return
        // An album, playlist or artist page owns the queue until its own
        // tracks have all played. Appending radio while unplayed context
        // remains is what used to mix a station into a playlist in the
        // middle; only an exhausted context may hand over to AutoPlay.
        if (hasUnplayedContextAhead(exoPlayer)) return
        if (AppSettings.dontRepeatSuggestions.value) {
            sessionSongHistory += current
            trimSessionSongHistory()
        }
        // In a party the server's queue is the one being topped up, and this
        // player's copy of it lags behind by however long reconcile is held off
        // — read from the copy, a batch that had already landed counted as
        // missing and the same station was sent again.
        val queuedAutoplay = partyAutoplayWaiting(party, current.videoId)
            ?: (exoPlayer.currentMediaItemIndex + 1 until exoPlayer.mediaItemCount)
                .count { exoPlayer.getMediaItemAt(it).fromAutoplay }
        val needed = MAX_QUEUED_AUTOPLAY - queuedAutoplay
        if (needed <= 0) return
        if (autoplaySeed == current.videoId) return
        autoplaySeed = current.videoId
        autoplayLoadJob = scope.launch {
            var remaining = needed
            var emptyRefreshesRemaining = MAX_AUTOPLAY_EMPTY_REFRESHES
            while (isActive) {
                val activePlayer = player ?: return@launch
                val activeParty = ListenTogether.state.value
                if (!autoplayEnabled(activeParty) ||
                    activePlayer.repeatMode == Player.REPEAT_MODE_ALL ||
                    activePlayer.currentMediaItem?.mediaId != current.videoId ||
                    (activeParty.inParty && autoplaySupplierId(activeParty) != activeParty.you?.memberId)
                ) {
                    return@launch
                }
                val queueSongs = (0 until activePlayer.mediaItemCount)
                    .map { activePlayer.getMediaItemAt(it).toSong() } +
                    activeParty.queue.items.takeIf { activeParty.inParty }.orEmpty().map { it.toSong() }
                val existing = if (AppSettings.dontRepeatSuggestions.value) {
                    queueSongs + sessionSongHistory
                } else {
                    queueSongs
                }
                val result = loadAutoplayTracks(existing, current, remaining)
                val resolved = result.getOrElse {
                    TrackLog.w(
                        "BitChord",
                        "notification autoplay failed: ${it.message}",
                        about = current.videoId,
                    )
                    emptyList()
                }
                val latestPlayer = player ?: return@launch
                val latestParty = ListenTogether.state.value
                if (AppSettings.isOffline ||
                    !autoplayEnabled(latestParty) ||
                    latestPlayer.repeatMode == Player.REPEAT_MODE_ALL ||
                    latestPlayer.currentMediaItem?.mediaId != current.videoId ||
                    (latestParty.inParty && autoplaySupplierId(latestParty) != latestParty.you?.memberId) ||
                    boundedContextWindow != null ||
                    hasUnplayedContextAhead(latestPlayer) ||
                    (0 until latestPlayer.mediaItemCount).any {
                        val item = latestPlayer.getMediaItemAt(it)
                        item.queueTier == QueueTier.CONTEXT && item.toSong().strictQueueContext
                    }
                ) {
                    return@launch
                }
                if (resolved.isNotEmpty()) {
                    if (latestParty.inParty) {
                        // Do not mutate ExoPlayer directly here. The server's
                        // state broadcast reconciles every device atomically,
                        // including this one, and keeps the AutoPlay section
                        // identical for all listeners.
                        val landed = topUpPartyAutoplay(current.videoId, resolved)
                        if (!landed) {
                            TrackLog.w(
                                "BitChord",
                                "party did not take AutoPlay's tracks; releasing the seed to retry",
                                about = current.videoId,
                            )
                            // Nothing was queued, so these are still unheard and
                            // must not be written off as already suggested.
                            autoplaySeed = null
                            return@launch
                        }
                    } else {
                        latestPlayer.addMediaItems(resolved.map { it.toMediaItem() })
                    }
                    if (AppSettings.dontRepeatSuggestions.value) {
                        sessionSongHistory += resolved
                        trimSessionSongHistory()
                    }
                    return@launch
                }

                // Empty and failed responses used to leave [autoplaySeed]
                // latched to this track, suppressing every later callback and
                // leaving AutoPlay visibly on with no queue. While the current
                // item is genuinely the end of the queue, make a delayed fresh
                // request. Keep it bounded: a radio with no usable unique songs
                // must not turn into a permanent background polling loop.
                val at = latestPlayer.currentMediaItemIndex
                if (at < 0 || at != latestPlayer.mediaItemCount - 1) return@launch
                if (emptyRefreshesRemaining-- <= 0) return@launch
                delay(AUTOPLAY_EMPTY_REFRESH_DELAY_MS)
                remaining = MAX_QUEUED_AUTOPLAY
            }
        }
    }

    /**
     * How many AutoPlay tracks the party already has waiting after [videoId],
     * or null outside a party or while its queue does not hold that track yet.
     */
    private fun partyAutoplayWaiting(party: ListenTogether.State, videoId: String): Int? {
        if (!party.inParty) return null
        if (partyQueueIndexOf(party.queue, party.playback, videoId) < 0) return null
        return partyUpcomingAfter(party.queue, party.playback, videoId).count { it.fromAutoplay }
    }

    /** One party top-up at a time; see [topUpPartyAutoplay]. */
    private val partyAutoplayLock = Mutex()

    /**
     * Sends [suggestions] to the party and waits for them to come back.
     *
     * A control is a request, not a write, and the server does refuse these: a
     * queue already at its upcoming limit, or a party locked to a host this
     * device is not. The refusal comes back on a frame nothing here is waiting
     * for, so the party's own copy of the queue is the only confirmation — and
     * what this returns.
     *
     * Serialised, and the send-and-wait not cancellable, because a track change
     * cancels the load in flight and starts another: the second used to read
     * the party before the first batch had echoed, find nothing waiting, and
     * send the same station again — every suggestion twice, on every device.
     * Holding the lock until the echo means the next top-up reads a queue that
     * already has these in it, and filters against it.
     */
    private suspend fun topUpPartyAutoplay(currentId: String, suggestions: List<Song>): Boolean =
        partyAutoplayLock.withLock {
            withContext(NonCancellable) {
                val party = ListenTogether.state.value
                val waiting = partyUpcomingAfter(party.queue, party.playback, currentId)
                val waitingIds = waiting.mapTo(HashSet()) { it.videoId }
                val room = MAX_QUEUED_AUTOPLAY - waiting.count { it.fromAutoplay }
                val fresh = suggestions.filterNot { it.videoId in waitingIds }.take(room.coerceAtLeast(0))
                if (fresh.isEmpty()) return@withContext true
                ListenTogether.queueAdd(fresh.map { it.toPartyTrack(0L) })
                val added = fresh.first().videoId
                withTimeoutOrNull(PARTY_QUEUE_ECHO_TIMEOUT_MS) {
                    ListenTogether.state.first { state -> state.queue.items.any { it.videoId == added } }
                } != null
            }
        }

    /** Re-arms AutoPlay when an external queue edit exposes an empty tail. */
    private fun refreshAutoplayIfQueueEmpty() {
        val exoPlayer = player ?: return
        if (!autoplayQueueNeedsRefresh(
                enabled = autoplayEnabled(ListenTogether.state.value),
                repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL,
                currentIndex = exoPlayer.currentMediaItemIndex,
                itemCount = exoPlayer.mediaItemCount,
                loadInProgress = autoplayLoadJob?.isActive == true,
            )
        ) {
            return
        }
        autoplayLoadJob = null
        autoplaySeed = null
        loadAutoplayForCurrentTrack()
    }

    /**
     * Whether the current track still has an unplayed album/playlist/artist
     * row after it. User-queued rows do not count — those are explicit
     * requests and may legitimately sit ahead of the context.
     */
    private fun hasUnplayedContextAhead(exoPlayer: ExoPlayer): Boolean {
        val start = exoPlayer.currentMediaItemIndex + 1
        if (start <= 0) return false
        return (start until exoPlayer.mediaItemCount).any {
            exoPlayer.getMediaItemAt(it).queueTier == QueueTier.CONTEXT
        }
    }

    /** @see autoplayEnabledFor — shared with the player, which draws the toggle. */
    private fun autoplayEnabled(party: ListenTogether.State): Boolean =
        autoplayEnabledFor(party, AppSettings.autoplay.value)

    /**
     * Takes back what AutoPlay queued and hasn't played yet — what switching
     * AutoPlay off means for a queue it has already been extending. Removed
     * from the bottom up so the indexes ahead of each removal still hold, and
     * handed back in queue order for the one caller that intends to put them
     * in again.
     */
    private fun dropAutoplayTracksFromQueue(): List<MediaItem> {
        val exoPlayer = player ?: return emptyList()
        val dropped = mutableListOf<MediaItem>()
        for (index in exoPlayer.mediaItemCount - 1 downTo exoPlayer.currentMediaItemIndex + 1) {
            val item = exoPlayer.getMediaItemAt(index)
            if (!item.fromAutoplay) continue
            dropped += item
            exoPlayer.removeMediaItem(index)
        }
        return dropped.reversed()
    }

    /** Clears the queue's AutoPlay tail for the duration of repeat-all, keeping it to put back. */
    private fun stashAutoplayTracks() {
        val exoPlayer = player ?: return
        // Only ever taken once per stretch of repeat-all: cycling
        // OFF -> ALL -> ONE -> OFF sets the mode three times, and the second
        // and third of those must not overwrite a full stash with the empty
        // queue tail the first one left behind.
        if (repeatAllStash.isNotEmpty()) return
        val dropped = dropAutoplayTracksFromQueue()
        if (dropped.isEmpty()) return
        repeatAllStash = dropped
        repeatAllStashSeed = exoPlayer.currentMediaItem?.mediaId
    }

    /**
     * Puts the stashed AutoPlay tracks back when repeat-all ends.
     *
     * Refused, rather than forced, in the cases where the stash no longer
     * describes the queue: AutoPlay switched off while the loop ran, or the
     * loop played on past the track the stash was taken behind. Both leave
     * [loadAutoplayForCurrentTrack] to fill the queue the ordinary way.
     */
    private fun restoreAutoplayTracks() {
        val exoPlayer = player ?: return
        val stashed = repeatAllStash
        val seed = repeatAllStashSeed
        repeatAllStash = emptyList()
        repeatAllStashSeed = null
        // The seed is stale now either way, so the queue can be topped up again
        // for this track — without this the guard in [loadAutoplayForCurrentTrack]
        // reads a track it has already loaded for and returns, which is how a
        // queue whose stash was refused ended up with nothing after it at all.
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        if (stashed.isEmpty() || !autoplayEnabled(ListenTogether.state.value)) return
        if (exoPlayer.currentMediaItem?.mediaId != seed) return
        // A track the listener queued by hand during the loop is not queued
        // twice for having been in the mix before it.
        val present = (0 until exoPlayer.mediaItemCount)
            .mapTo(mutableSetOf()) { exoPlayer.getMediaItemAt(it).mediaId }
        val restored = stashed.filter { it.mediaId !in present }
        if (restored.isEmpty()) return
        exoPlayer.addMediaItems(restored)
    }

    private fun toggleFavoriteFromNotification(videoId: String) {
        favoriteActionJob?.cancel()
        val previous = LikeState.overrides.value[videoId] ?: LikeStatus.INDIFFERENT
        val target = if (previous == LikeStatus.LIKE) {
            LikeStatus.INDIFFERENT
        } else {
            LikeStatus.LIKE
        }

        // Match the player UI: update both surfaces immediately, then reconcile
        // the optimistic state with YouTube in the background.
        LikeState.set(videoId, target)
        refreshCustomLayouts()
        favoriteActionJob = scope.launch {
            YtMusicRepository.rate(videoId, target)
                .onFailure {
                    LikeState.set(videoId, previous)
                    refreshCustomLayouts()
                    TrackLog.w("BitChord", "notification favorite failed: ${it.message}", about = videoId)
                }
        }
    }

    /**
     * Both players, built identically; focus is the service's, not
     * either player's (see [audioFocusListener]).
     *
     * They share the media source factory, so whichever one is arming reads from
     * the same on-disk cache the other is playing out of rather than
     * re-resolving a stream URL for audio that is already local.
     */
    private fun buildPlayer(
        spatial: SpatialAudioProcessor,
        equalizer: EqualizerProcessor,
        filter: TransitionFilterProcessor,
        loudness: LoudnessProcessor,
        fade: FadeGainProcessor,
        surround3d: Surround3dProcessor,
    ): ExoPlayer {
        val trackSelector = DefaultTrackSelector(this).apply {
            val offloadEnabled = shouldEnableOffload()
            configuredOffloadEnabled = offloadEnabled
            setParameters(
                buildUponParameters()
                    .setPreferredAudioMimeTypes("audio/opus", "audio/flac", "audio/mp4")
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .clearVideoSizeConstraints()
                    .setAudioOffloadPreferences(
                        TrackSelectionParameters.AudioOffloadPreferences.Builder()
                            .setAudioOffloadMode(
                                if (offloadEnabled) {
                                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                                } else {
                                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                                },
                            )
                            .setIsGaplessSupportRequired(offloadEnabled)
                            .setIsSpeedChangeSupportRequired(false)
                            .build()
                    )
            )
        }
        return ExoPlayer.Builder(this)
            .setTrackSelector(trackSelector)
            .setRenderersFactory(silenceSkippingRenderers(spatial, equalizer, filter, loudness, fade, surround3d))
            .setMediaSourceFactory(requireNotNull(mediaSourceFactory))
            .setLoadControl(farBufferingLoadControl())
            // Neither player handles focus/noisy itself: one
            // service-owned focus request covers the pair (see
            // [audioFocusListener]), so a duck/transient/call pause
            // lands on both halves of a blend symmetrically and the
            // handoff never has to move a focus request between
            // players — the move that made Media3 pause the outgoing
            // track when the incoming one asked.
            .setAudioAttributes(AUDIO_ATTRIBUTES, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(false)
            // Local until a track proves otherwise; [updateWakeMode]
            // promotes to NETWORK only for remote streams, so local and
            // downloaded playback never holds a Wi-Fi lock.
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // Back restarts the track once you're this far into it; only a
            // press before that steps to the previous one.
            .setMaxSeekToPreviousPositionMs(BACK_RESTARTS_AFTER_MS)
            .build()
    }

    /**
     * Moves the session onto the player the crossfade has just started the
     * incoming track on. This is the whole of the handoff: no seek, no
     * re-buffer, and no audio rendered twice.
     *
     * Focus does not move at all: the one service-owned request (see
     * [audioFocusListener]) covers both players for the whole blend,
     * so there is no abandon/request pair to order — the old
     * release-then-ask left a gap another app could take, and
     * ask-then-release would have had the incoming player's request
     * steal focus from the outgoing one and Media3 pause it mid-fade.
     * The request is (re)asserted here, before the session moves, so
     * the incoming track is never the audible one without focus held.
     */
    private fun adoptPlayer(outgoing: ExoPlayer, incoming: ExoPlayer) {
        requestAudioFocusIfPlaying()

        outgoing.removeListener(playbackListener)
        outgoing.removeAnalyticsListener(formatListener)
        // The fields move before the listeners are attached, so anything the
        // first callback reads already describes the new arrangement.
        player = incoming
        spare = outgoing
        val heldFilter = activeFilter
        activeFilter = spareFilter
        spareFilter = heldFilter
        incoming.addListener(playbackListener)
        incoming.addAnalyticsListener(formatListener)

        mediaSession?.player = newSessionPlayer(incoming, requireNotNull(crossfade))

        // The queue moving on used to arrive here as an item transition on the
        // one player that owned the queue. It cannot any more — the incoming
        // track started as its own player's *first* item, which fires on a
        // player nothing was listening to yet — so the bookkeeping that hung off
        // that callback is driven explicitly instead. Without this the crossfade
        // would silently stop scrobbling, stop writing history, stop honouring
        // "sleep after this song" and stop reading ahead.
        onTrackBecameCurrent(
            incoming.currentMediaItem,
            previousEnded = true,
            reason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            alreadyAudible = true,
        )

        // A crossfade starts the incoming item on the player that was idle, so
        // it never delivers onMediaItemTransition to playbackListener. Keep
        // AutoPlay's refill on the same track-change path as the ordinary
        // player transition: otherwise the initial suggestions are consumed
        // one by one and a long background session eventually runs dry.
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        loadAutoplayForCurrentTrack()
    }

    /**
     * Publishes the standard music-session lifecycle used by system and
     * third-party audio controllers. Keep the session open while playback is
     * preparing as well as while it is audible, so an effect can attach before
     * the first decoded buffer reaches the output device.
     */
    private fun updateAudioEffectSession(activePlayer: ExoPlayer) {
        val sessionId = activePlayer.audioSessionId
        // Advertise only: 3D Surround is in-chain now
        // ([Surround3dProcessor]), so nothing attaches here. The
        // open/close lifecycle stays so the system EQ panel and other
        // session tools can still find (and attach to) the session
        // while music is preparing or audible — Bit-Perfect excepted,
        // where no external effect may attach at all.
        val shouldAdvertise = activePlayer.playWhenReady &&
            (activePlayer.playbackState == Player.STATE_BUFFERING ||
                activePlayer.playbackState == Player.STATE_READY) &&
            !isBitPerfectEffective() &&
            sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0

        if (!shouldAdvertise) {
            closeAudioEffectSession()
            return
        }
        if (advertisedAudioEffectSessionId == sessionId) return

        closeAudioEffectSession()
        advertisedAudioEffectSessionId = sessionId
        sendBroadcast(
            Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            },
        )
    }

    private fun closeAudioEffectSession() {
        val sessionId = advertisedAudioEffectSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return

        advertisedAudioEffectSessionId = C.AUDIO_SESSION_ID_UNSET
        sendBroadcast(
            Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            },
        )
    }

    /**
     * Where a tap on the session lands. Media3 uses this both as the media
     * notification's contentIntent and as the session activity handed to the
     * platform MediaSession.
     *
     * This is not cosmetic on One UI: Samsung's Now Bar / Live Notification
     * chip is a launcher for the session, so a session that advertises nowhere
     * to go is skipped and only the plain shade notification survives. Same
     * reason the notification itself was previously un-tappable.
     */
    private fun sessionActivity(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            // MainActivity is singleTask, so this resumes the existing task
            // rather than stacking a second copy of the UI.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun registerCurrentPlay() {
        player?.currentMediaItem?.mediaId?.let(PlaybackTracker::onPlaying)
    }

    /**
     * Everything that has to happen when a different song becomes the one
     * playing: history, scrobbles, ListenBrainz, the sleep timer, read-ahead
     * and the second look for a better copy.
     *
     * Called from two places, and it has to be, because there are now two ways
     * for the current song to change. ExoPlayer's own item transition covers
     * the ordinary ones — the queue advancing, a skip, a repeat. A crossfade
     * covers none of them: the incoming track starts life as the *first* item
     * of the other player, which fires a transition on a player nothing is
     * listening to yet, so [adoptPlayer] calls this by hand at the handoff.
     * Before that split existed this logic lived inside the callback, and
     * moving to two players would have silently stopped every crossfaded track
     * from being scrobbled, recorded, or read ahead for.
     *
     * @param previousEnded whether the song being replaced ran to its end, as
     *   opposed to being skipped past. Only an ended song is a listen.
     * @param alreadyAudible whether the track was already sounding when it
     *   became current, which is only true of a crossfade handoff.
     */
    private fun isScreenInteractive(): Boolean =
        runCatching {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive
        }.getOrNull() ?: true

    /**
     * Wake mode follows the source: local/downloaded files (file/content/
     * android.resource URIs — downloads are substituted to file URIs when the
     * item is built) need only the CPU lock; anything remote also holds
     * Wi-Fi. Applied to both players, since the spare may be buffering the
     * next track while the active one plays a local file. Pure-Cast holds
     * nothing here: the local players are paused, and ExoPlayer only holds
     * its locks while playWhenReady and buffering/ready.
     */
    private fun updateWakeMode() {
        val schemes = listOfNotNull(player, spare).map { exo ->
            exo.currentMediaItem?.localConfiguration?.uri?.scheme
        }
        val mode = wakeModeFor(schemes)
        eachPlayer { it.setWakeMode(mode) }
    }

    private fun onTrackBecameCurrent(
        mediaItem: MediaItem?,
        previousEnded: Boolean,
        reason: Int,
        alreadyAudible: Boolean = false,
    ) {
        val exoPlayer = player ?: return
        updateWakeMode()
        syncBoundedContextCursor(exoPlayer, mediaItem)
        if (boundedContextWindow != null && !ListenTogether.state.value.inParty) {
            saveBoundedContextSnapshot(exoPlayer)
        }
        // A crossfade handoff lands on a decoder that is already
        // running: its Format is readable off the incoming player
        // right now, and publishing it immediately is what stops the
        // pill blanking (or wearing the outgoing track's figures)
        // for the whole incoming track — formatListener will not
        // fire again for a format reported during ARMING. The stale
        // audioFormatFor/negotiation of the outgoing track are
        // cleared either way: with no readable Format yet, honest
        // Unknown beats the previous track's numbers.
        val incomingFormat = if (alreadyAudible) exoPlayer.audioFormat else null
        currentAudioInputFormat = incomingFormat
        audioFormatFor = mediaItem?.mediaId?.takeIf { incomingFormat != null }
        NerdStats.onTrackTransition()
        AudioOutputStatus.onTrackTransition()
        if (incomingFormat != null) {
            activeTrackIsDolbyAtmos =
                NerdStats.isDolbyAtmosMime(incomingFormat.sampleMimeType)
            publishNerdStats(incomingFormat)
            applyOutputRoute()
        }
        // The entry this track is read from now counts as played — the only
        // kind the Cached songs folder lists. See [AudioCache.Origin].
        mediaItem?.let { AudioCache.notePlayed(it.toSong(), it.localConfiguration?.uri) }
        scheduleForeignCachePurge()
        mediaItem?.mediaId?.let { id ->
            resolveLocalBitrate(id, mediaItem)
        }

        // A crossfade handoff never fires [formatListener] for the entering
        // track — [CrossfadeController] starts its decoder during ARMING,
        // while the listener is still on the outgoing player, and it isn't
        // reattached until this handoff, by which point the format has
        // already been reported once and won't be again. The claim from
        // source resolution stands in until the decoder itself confirms or
        // corrects it — see [formatListener]'s onAudioInputFormatChanged.
        if (incomingFormat == null) {
            activeTrackIsDolbyAtmos =
                NerdStats.declaredFormat(mediaItem?.mediaId)?.isDolbyAtmos == true
        }
        applySpatialAudioEnabled()

        // A genuinely different track, so the gain is re-read for it. A
        // quality upgrade never reaches here — it returns early in
        // [Player.Listener.onMediaItemTransition] via [swappingMediaId] — which
        // is precisely what carries the applied gain across the swap.
        setupLoudness(mediaItem?.mediaId)
        scheduleLoudnessRetry(mediaItem?.mediaId)

        // Keep a real, bounded history in the player rather than merely hiding
        // old rows in Compose. MediaController mirrors the playlist across the
        // session boundary, persistence snapshots it, and crossfade duplicates
        // it onto the standby player, so letting completed entries accumulate
        // made every one of those paths progressively more expensive.
        val expiredHistory = queueHistoryTrimCount(exoPlayer.currentMediaItemIndex)
        if (expiredHistory > 0) {
            if (boundedContextWindow != null) {
                // In bounded mode the logical QueueWindow owns repeat/cycle
                // state. The player timeline only retains the recent history;
                // rotating expired rows would reintroduce them ahead of the
                // logical cursor and make a cycle look unconsumed.
                exoPlayer.removeMediaItems(0, expiredHistory)
            } else if (exoPlayer.repeatMode == Player.REPEAT_MODE_ALL) {
                // Repeat-all still means the whole queue. Rotate history that
                // has fallen out of the visible 25-song window to the end
                // instead of deleting it; it becomes upcoming again in the
                // same order and the loop can continue indefinitely.
                repeat(expiredHistory) {
                    exoPlayer.moveMediaItem(0, exoPlayer.mediaItemCount - 1)
                }
            } else {
                exoPlayer.removeMediaItems(0, expiredHistory)
            }
        }
        scheduleBoundedContextTopUp()
        // A *different* track is a clean slate for [recoverFrom], and so is the
        // same track becoming current for any reason other than that method's
        // own retry. The distinction is the whole of the reported loading loop.
        //
        // This was an unconditional clear, on the reasoning that the count exists
        // to stop one broken stream looping rather than to hold a grudge for the
        // session — and that reasoning is right about the listener pressing play
        // again, which is why it is kept below. What it missed is that "a track
        // became current" is not the same event as "something other than the
        // retry happened": ExoPlayer fires a transition for PLAYLIST_CHANGED and
        // for SEEK, and [recoverFrom]'s recovery *is* a seek — so the counter was
        // reset by the very retries it was counting. The report shows four resets
        // in 2m41s, each followed by a fresh "attempt 1", eight failures against
        // a budget of two, and roughly twenty-seven full resolve walks for one
        // unplayable track. [retryingMediaId] is the one case that must not
        // reset; everything else still does.
        val becameCurrent = mediaItem?.mediaId
        if (becameCurrent == null || becameCurrent != retryingMediaId) {
            recoveries.clear()
        }
        retryingMediaId = null

        // Where the wait starts, for the log in onIsPlayingChanged — unless
        // there was no wait. A crossfaded track has been audible for as long as
        // it has been current, so `onIsPlayingChanged` will never fire for it
        // and an armed timer would sit there until some unrelated buffering
        // blip tripped it, reporting a wait of seconds for a track that started
        // instantly. Measured one at 16871ms.
        trackSelectedAt = if (alreadyAudible) null else SystemClock.elapsedRealtime()
        if (alreadyAudible) {
            TrackLog.d(
                "BitChord",
                "TIMING first audio: 0ms, the crossfade covered it",
                about = mediaItem?.mediaId,
            )
            // The other way a track becomes audible. `onIsPlayingChanged` never
            // fires across a crossfade handoff — the incoming track has been
            // sounding since before it was current — so without this a blended
            // advance would leave every track looking like it never started.
            audibleMediaId = mediaItem?.mediaId
            consecutiveErrorSkips = 0
        }
        // And the same instant on the wall clock, which is the one
        // logcat stamps its lines with — see [TrackLog].
        mediaItem?.mediaId?.let(TrackLog::onTrackStarted)
        // A play beginning is what ends the last one's upgrade verdict. Here
        // rather than in [QualityUpgrade.forget] because that runs on the
        // failure and rollback paths, where a previous "no" is exactly what
        // should be kept.
        mediaItem?.mediaId?.let {
            QualityUpgrade.onPlaybackStarted(
                it,
                mediaItem.localConfiguration?.uri?.let(QualityUpgrade::cacheTag),
            )
        }
        TrackLog.d(
            "BitChord",
            "TIMING track selected: ${mediaItem?.mediaId} (reason=$reason)",
            about = mediaItem?.mediaId,
        )

        // currentPosition already belongs to the new item by now, so
        // the outgoing track is closed out on the last sampled value.
        PlaybackTracker.onTrackChanged(lastPositionSeconds)
        lastPositionSeconds = 0

        // Scrobbling: the outgoing track is closed out on the local record too,
        // which needs the transition even when the track id doesn't change:
        // repeat-one plays the same song again, and without this the second play
        // through is a continuation of the first and is never counted.
        ListeningRecorder.onStopped()
        val newSong = mediaItem?.toSong()
        val durationMs = exoPlayer.duration.takeIf { it > 0 }
        if (newSong != null && exoPlayer.isPlaying) {
            ListeningRecorder.onStarted(newSong, durationMs ?: 0L)
        }

        // ListenBrainz: submit finished for old song, playing_now for new song.
        // The finished listen only counts when the track actually ended —
        // an auto-advance, a repeat, or a crossfade at the very end. A
        // manual skip (SEEK) means the song wasn't listened to, so it must
        // not be scrobbled.
        val isOffline = AppSettings.isOffline
        val ended = previousEnded
        val prevSong = listenBrainzSong
        val prevStart = listenBrainzStartMs
        if (!isOffline && prevSong != null && ended && prevStart > 0L) {
            submitListenBrainzFinished(prevSong, prevStart, listenBrainzDurationMs)
        }
        listenBrainzSong = newSong
        listenBrainzStartMs = if (exoPlayer.isPlaying) System.currentTimeMillis() else 0L
        listenBrainzDurationMs = durationMs
        if (!isOffline && newSong != null && exoPlayer.isPlaying) {
            submitListenBrainzPlayingNow(newSong, 0L, durationMs)
        }

        // The renderer is still configured for the track that just ended at
        // this point. Clear its measurements before Discord takes its snapshot
        // too, otherwise a new lossy track briefly inherits the previous
        // track's Lossless/Atmos line and that stale network push can win the
        // race against the decoder's correction.
        NerdStats.current.value = null

        // Discord: the whole of "live updating" for a card whose bar Discord
        // draws itself. Only a track change needs a new presence; the countdown
        // in between is Discord's own arithmetic.
        if (exoPlayer.isPlaying && !isOffline) pushDiscordPresence(exoPlayer)

        // "Sleep after this song": the queue moving on by itself is the
        // moment the track the user meant has finished. REPEAT counts
        // too, or the timer would never fire with repeat-one on.
        if (ended && SleepTimer.afterTrack.value) {
            exoPlayer.pause()
            SleepTimer.cancel()
        }
        if (exoPlayer.isPlaying) registerCurrentPlay()
        savePlaybackState(exoPlayer)
        prefetchAround(exoPlayer)
        publishArtworkBytes(exoPlayer)
        publishCurrentArtworkBytes(exoPlayer)
        // The second look belongs to the track it was started for; the
        // queue moving on ends it — unless it is already proving what it
        // found, see [cancelStaleUpgradeJob] — and starts the new
        // track's own, which nothing else here would. The
        // track arriving has usually been resolved already, by
        // ExoPlayer preparing the next item while this one played, so
        // it is pending by now; the ones that aren't are picked up by
        // the sampler in [reportProgress].
        cancelStaleUpgradeJob()
        lookForBetterCopy(exoPlayer)
        // Covers crossfades too: a blended advance never reaches
        // onMediaItemTransition, and [adoptPlayer] calls this handler by hand.
        publishWidgetState()
        loadLyricsForCurrentTrack()
        if (exoPlayer.isPlaying) startLyricsTicker()
        armInitialAddonProof(mediaItem)
    }

    /** The background hunt for a better copy of whatever is playing. */
    private var upgradeJob: Job? = null

    /** Which track [upgradeJob] is hunting for — see [lookForBetterCopy]. */
    private var upgradeFor: String? = null

    /**
     * The silent Stage 3 (16-bit → 24-bit Hi-Res) check, kept apart
     * from [upgradeJob] so it can neither delay the fast 16-bit
     * start nor light the "Upgrading quality" badge: the badge
     * stays "Lossless" until a proved 24-bit stream swaps in.
     */
    private var stage3Job: Job? = null

    /** Which track [stage3Job] is checking — see [maybeStartStage3Upgrade]. */
    private var stage3For: String? = null

    /**
     * Cancels the Stage 3 check, if any, with [reason] in Audio
     * Pipeline. Cancellation is not a verdict: the check returns
     * to idle (a resume/replay may re-arm it), the displaced
     * 16-bit forced stream is restored, and no swap can land from
     * the cancelled job.
     */
    private fun cancelStage3Job(reason: String) {
        val mediaId = stage3For
        stage3Job?.cancel()
        stage3Job = null
        stage3For = null
        if (mediaId != null) QualityUpgrade.cancelStage3(mediaId, reason)
    }

    /**
     * Ends [upgradeJob] the moment the queue moves on, with no exception for a
     * search that has already found something.
     *
     * An audition used to be allowed to finish after a skip, so its proof could
     * be parked with [QualityUpgrade.shelve] for a return visit. That kept the
     * search alive under a track nobody was listening to, with the badge above
     * it, which is exactly the promise the hard `Stream search timeout` is
     * meant to keep. A track change is now a full stop: the job goes away, the
     * badge goes with it, and the next track starts its own look from scratch.
     */
    private fun cancelStaleUpgradeJob() {
        val mediaId = upgradeFor
        upgradeJob?.cancel()
        upgradeJob = null
        upgradeFor = null
        if (mediaId != null) {
            // Cancelling the job only cancels its await; the resolver
            // deferred behind it would keep searching under the new
            // track. Cancel that too — a stale upgrade must neither
            // spend radio nor ever hijack the song that replaced it.
            QualityUpgrade.cancelPending(mediaId)
            NerdStats.onLosslessRaceEnd(mediaId)
        }
        // The badge is also lit by the resolver/read-ahead before
        // any job exists, and those pendings were keyed to no job:
        // a skip left them searching (and lit) under the new track
        // until the badge prune. Cancel every pending except the
        // track now current, whose own look starts next.
        QualityUpgrade.cancelPendingExcept(player?.currentMediaItem?.mediaId)
        // Stage 3 belongs to the track it started on: a skip ends
        // it, and so does a repeat that reset its state under a
        // still-running job. A check genuinely running for the
        // track now current (this is the stale-Stage-2-job path)
        // is left alone.
        val stage3MediaId = stage3For
        if (stage3MediaId != null &&
            (stage3MediaId != player?.currentMediaItem?.mediaId ||
                !QualityUpgrade.isStage3Running(stage3MediaId))
        ) {
            cancelStage3Job("cancelled (queue moved on)")
        }
    }

    /**
     * Ends the second look because the listener paused or stopped the music.
     *
     * Unlike [cancelStaleUpgradeJob] this does not preserve a job that is
     * proving a stream. A pause is the listener saying "not now", and an
     * upgrade that swapped itself in while the player sat paused would be a
     * change they never asked to hear. Whatever had already been parked is
     * shelved, so resuming re-offers it without repeating the search; the
     * badge comes down with the job.
     */
    private fun cancelUpgradeForStop() {
        // No early return when no job exists: the resolver can light
        // the badge and start the in-flight search before (or
        // without) the upgrade job, and a pause must cancel that
        // too — otherwise the search runs on under a paused player
        // and the badge sits over silence until the prune.
        val job = upgradeJob
        val mediaId = upgradeFor ?: player?.currentMediaItem?.mediaId
        // Stage 3 first: while its audition runs, the parked forced
        // stream is the unproved 24-bit candidate, and shelving
        // that (below) would re-offer it through Stage 2 with no
        // throughput proof. Cancelling restores the playing 16-bit
        // stream; a resume re-arms the check.
        val stage3WasRunning = stage3For != null &&
            QualityUpgrade.isStage3Running(stage3For)
        if (stage3WasRunning) {
            cancelStage3Job("cancelled (paused/stopped)")
        }
        if (mediaId != null) {
            if (!stage3WasRunning) {
                QualityUpgrade.forcedForMediaId(mediaId)?.let { QualityUpgrade.shelve(mediaId, it) }
            }
            QualityUpgrade.cancelPending(mediaId)
            NerdStats.onLosslessRaceEnd(mediaId)
            if (!stage3WasRunning) {
                NerdStats.setLosslessUpgradeStatus(
                    mediaId,
                    "Fallback reason: upgrade cancelled (paused/stopped)",
                )
            }
        }
        job?.cancel()
        upgradeJob = null
        upgradeFor = null
    }

    /**
     * Abandons the second look for [mediaId] because the listener overruled
     * it — a revert to the original, or a switch to another version.
     *
     * Nothing is kept: the answer the search was looking for is the one being
     * rejected, and a shelved stream would be re-offered the moment the track
     * came back. [QualityUpgrade.forget] also drops the parked stream and the
     * badge, so this cannot leave "Upgrading quality" over a track that is
     * playing something else.
     */
    private fun abandonUpgradeFor(mediaId: String) {
        upgradeJob?.cancel()
        upgradeJob = null
        upgradeFor = null
        // The listener overruled the upgrade; the silent Hi-Res
        // check goes with it and stays settled for this playback.
        if (stage3For == mediaId) cancelStage3Job("cancelled (reverted)")
        QualityUpgrade.markStage3Settled(mediaId)
        QualityUpgrade.forget(mediaId)
        NerdStats.onLosslessRaceEnd(mediaId)
    }

    /**
     * Keeps the "Upgrading quality" badge inside the listener's own
     * `Stream search timeout`.
     *
     * The upgrade coroutine bounds itself (see [lookForBetterCopy]), but the
     * badge is also lit by the resolver before that coroutine exists — and by
     * read-ahead lookups for tracks that may never become current. A search
     * that dies without reporting back would otherwise leave the badge on
     * screen for the rest of the session. This watches the set and prunes any
     * entry past its deadline, so the guarantee does not depend on a
     * completion that may never arrive.
     */
    private fun watchUpgradeBadgeTimeout() {
        scope.launch {
            NerdStats.racingLossless.collect { racing ->
                if (racing.isEmpty()) return@collect
                while (true) {
                    // The same Stage 2 hard cap the job, retries and
                    // search all spend from — not a second, longer
                    // deadline stacked behind them.
                    NerdStats.pruneExpiredLosslessRaces(
                        com.music.bitchord.data.sources.LosslessPolicy.STAGE2_TOTAL_BUDGET_MS,
                    )
                    if (NerdStats.racingLossless.value.isEmpty()) break
                    delay(UPGRADE_BADGE_POLL_MS)
                }
            }
        }
    }

    /**
     * How many times each track has been picked up off the floor, so a stream
     * that fails the same way every time stops rather than loops. Reset when
     * the queue genuinely moves on, not when a track merely re-prepares.
     */
    private val recoveries = mutableMapOf<String, Int>()

    /**
     * The track [recoverFrom] is about to seek-and-prepare, so that the
     * transition its own retry may fire can be told from the queue moving on or
     * the listener asking again — see [onTrackBecameCurrent]. Cleared by the
     * transition it describes, the same way [swappingMediaId] is.
     */
    private var retryingMediaId: String? = null

    /**
     * Media3's retry budget, with one thing added: a load error that cannot
     * succeed on a second attempt does not get one.
     *
     * There was no policy here at all, which meant
     * [DefaultLoadErrorHandlingPolicy] — three tries at a 1s/2s/3s backoff,
     * against *any* IOException. Stacked on top of this service's own
     * [MAX_RECOVERIES] counter and read-ahead's independent resolves, that is
     * where the "infinite loading" came from: the app logged
     * "leaving it alone" after its third attempt, and then Media3 quietly
     * started a fourth on its own schedule — visible in the report as a full
     * resolve walk beginning with no track selection before it, forty seconds
     * after the app had given up. Nothing in the log named it, because nothing
     * in the app had asked for it.
     *
     * Only [StreamResolver.PermanentlyUnplayableException] is refused, and it is
     * refused rather than delayed because the resolver has already established
     * the answer cannot change — it is the type it uses to say exactly that.
     * Everything else keeps the default behaviour, which is right: a shaped
     * response or a dropped connection is worth another go.
     */
    private class PermanentAwareLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (isPermanent(loadErrorInfo.exception)) return C.TIME_UNSET
            return super.getRetryDelayMsFor(loadErrorInfo)
        }

        private fun isPermanent(error: Throwable?): Boolean {
            var cause = error
            var depth = 0
            while (cause != null && depth++ < CAUSE_DEPTH) {
                if (cause is StreamResolver.PermanentlyUnplayableException) return true
                cause = cause.cause?.takeIf { it !== cause }
            }
            return false
        }

        private companion object {
            /** Media3 and the coroutine machinery both wrap; nothing nests deeper than this. */
            const val CAUSE_DEPTH = 8
        }
    }

    /** Counts every byte a player reads, cache or network, progressive or DASH. */
    private class CountingBandwidthMeter(private val delegate: BandwidthMeter) : BandwidthMeter by delegate {
        val bytes = AtomicLong()

        private val counter = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferInitializing(source, dataSpec, isNetwork)
            }

            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferStart(source, dataSpec, isNetwork)
            }

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int,
            ) {
                bytes.addAndGet(bytesTransferred.toLong())
                delegate.transferListener?.onBytesTransferred(source, dataSpec, isNetwork, bytesTransferred)
            }

            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
                delegate.transferListener?.onTransferEnd(source, dataSpec, isNetwork)
            }
        }

        override fun getTransferListener(): TransferListener = counter
    }

    /**
     * Puts a track that died mid-read back on its feet.
     *
     * Two things get thrown away before trying again, because both have been
     * seen to be the actual fault and neither is visible from the exception:
     *
     *  - The cached bytes. An entry filled from two different files reads
     *    fine until playback reaches the seam and then throws forever, and no
     *    number of retries against the same entry will do anything else.
     *  - The choice of who serves the track. If the source that was picked is
     *    the one handing over something unreadable, resolving again from
     *    scratch is the only way to land anywhere else.
     *
     * The position is kept: this should look like a hiccup, not like the song
     * starting over.
     */
    private fun recoverFrom(error: PlaybackException, player: ExoPlayer) {
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        val uri = item.localConfiguration?.uri
        // Offline Mode refused this one, and everything below would re-prepare
        // the same refusal: the gate sits in the data source every recovery
        // passes through, so the attempts spend themselves and the track is
        // skipped by budget rather than by anything learned about it. Against a
        // queue of streamed rows that is the rapid-fire skipping the report
        // describes — [MAX_RECOVERIES] failures and a skip per song, in a few
        // seconds. Retiring the refused item is bounded: one removal per track,
        // and the queue shrinks toward what this device can actually play.
        if (AppSettings.offlineModeEnabled.value &&
            uri?.scheme in OFFLINE_BLOCKED_SCHEMES
        ) {
            retireOfflineBlockedItem(player, mediaId)
            return
        }
        // An error inside the direct-swap prove window is the
        // candidate failing, not the playing stream: revert to
        // the exact previous stream without spending the
        // previous stream's recovery budget. Counting these
        // parked the reverted AAC after a few dead candidates.
        swapProofs[mediaId]?.takeIf { !it.proved }?.let { proof ->
            revertSwap(
                mediaId, proof,
                "replacement stream failed (${error.errorCodeName})",
            )
            return
        }
        val position = player.currentPosition.coerceAtLeast(0L)
        val attempts = recoveries.getOrDefault(mediaId, 0) + 1
        recoveries[mediaId] = attempts
        TrackLog.w(
            "BitChord",
            "playback failed for $mediaId at ${position}ms (${error.errorCodeName}), attempt $attempts",
            error,
            about = mediaId,
        )
        // A local file that is not there is the one failure retrying cannot
        // touch, and the only one where the fix is to stop asking for the file.
        //
        // Everything below this point recovers a *stream*: it discards cached
        // bytes, releases the choice of who serves the track, and prepares the
        // same item again. Against `file:///…/Drake - Janice STFU.m4a` that is
        // all wasted — the uri is baked into the item already in the timeline,
        // so `prepare()` reopens the identical dead path and fails identically.
        // Observed as eight `ERROR_CODE_IO_FILE_NOT_FOUND`s in three seconds
        // against a download whose file had been deleted from a file manager,
        // ending in a track that simply refused to play.
        //
        // Rebuilding the item without its local uri is what turns that into a
        // stream, and dropping the record is what stops the next play walking
        // into the same hole. Deliberately ahead of the verdict and the attempt
        // budget below: this is not an attempt spent, it is a different source.
        val isMissingFile = error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ||
            error.cause is java.io.FileNotFoundException ||
            error.cause is SecurityException
        if (isMissingFile && restreamMissingLocalFile(player, item, uri, position)) {
            return
        }
        // A manifest read as audio is not a broken stream, and everything below
        // this line would treat it as one. Ahead of the verdict and the attempt
        // budget for the same reason as the local-file case above: this is not
        // an attempt spent on the same stream, it is the same stream opened
        // correctly for the first time.
        if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
            replayAsManifest(player, item, uri, position)
        ) {
            return
        }
        // An addon/JioSaavn stream gets one chance. If it fails after selection,
        // retrying the ordinary item only lets the same deterministic lookup win
        // again. Rebuild it as an explicit YouTube request instead. This also
        // clears a DASH/HLS MIME left on an upgraded item, which otherwise makes
        // Media3 parse YouTube's WebM bytes as a manifest forever.
        // An error inside the direct-swap prove window reverts to
        // the exact stream that was playing, at the live position,
        // instead of the generic recovery discarding it.
        swapProofs[mediaId]?.let { proof ->
            revertSwap(
                mediaId, proof,
                "replacement stream failed (${error.errorCodeName})",
            )
            return
        }
        if (fallbackFailedAlternativeToYouTube(item, uri, position)) return
        // Giving up on the *retry*, not on everything below it.
        //
        // A track that has exhausted its attempts is not finished with.
        // [recoveries] is cleared the moment any track becomes current, so the
        // listener who presses play again gets a fresh count — and used to get,
        // along with it, the exact URL that had just failed three times.
        // [StreamChoice] outlives this method by [StreamChoice.TTL_MS], and the
        // resolving factory reads it *before* it resolves anything, so the
        // replay failed instantly and in silence: no resolve logged, no lookup
        // attempted, and none of the refusals recorded below ever consulted,
        // because reaching them means getting as far as resolving. Fifteen
        // minutes of a track that cannot be played and does not even try, which
        // to the listener is a track that is permanently broken. Reported as
        // "sometimes songs don't play even if I've played it before", and the
        // 1.4 log of one shows it exactly — a selection, five seconds, a 404,
        // and not one resolver line in between.
        //
        // So everything from here to the discard runs either way, and only the
        // seek-and-prepare at the end is skipped.
        //
        // A verdict counts as exhausting the attempts immediately. The resolver
        // only throws [StreamResolver.PermanentlyUnplayableException] once it has
        // established that no client, no session and no extraction can serve the
        // track, so the two further attempts this would otherwise spend are two
        // more full walks for an answer already in hand — and in the report they
        // were exactly that, at roughly seventeen youtubei requests each.
        val verdict = permanentReason(error)
        val givingUp = verdict != null || attempts > MAX_RECOVERIES
        // A track that has never made a sound has *failed to start*, whatever
        // the error was, and the queue should move past it once the attempts are
        // spent — see [skipReason]. Read here rather than after the delay below,
        // because the seek-and-prepare of an unrelated recovery could move the
        // player on in between.
        val neverStarted = audibleMediaId != mediaId
        if (verdict != null) {
            TrackLog.w("BitChord", "$mediaId cannot be played: $verdict", about = mediaId)
        } else if (givingUp) {
            TrackLog.w("BitChord", "$mediaId has failed $attempts times; leaving it alone", about = mediaId)
        }
        // The upgraded rendition goes with the cache entry it lived in, so the
        // marker on the URI would otherwise point at nothing.
        QualityUpgrade.forget(mediaId)
        // A track that died on an upgraded URI died on the *upgrade*, and it
        // must not be offered that same swap again the moment it recovers.
        // Left unrecorded, the second look starts over on the retry, finds the
        // same FLAC at the same dead URL, cuts the audio for it again, and
        // fails again — twice more before [MAX_RECOVERIES] stops it. Observed
        // on a Tidal URL answering ERROR_CODE_IO_BAD_HTTP_STATUS.
        //
        // This is also the other half of what [StreamChoice.isSubstitute]
        // cannot see below: a track that started on YouTube and swapped to a
        // module mid-song (see [QualityUpgrade]) was remembered by
        // [StreamChoice] as an *un*substituted YouTube choice — the swap
        // never went through [StreamChoice.remember] at all — so a die on
        // this URI is invisible to the `isSubstitute` check even though it is
        // exactly the same failure: a module handed over a URL it cannot
        // actually serve. Left as it was, [resolveWithModulePriority] — the
        // only place that reads [StreamChoice.substitutesRefused] — kept
        // racing the same broken module on every single retry, because
        // nothing had ever told it to stop. Observed on a Tidal DASH manifest
        // that came back malformed 23 times in two minutes, once for every
        // tap of the play button.
        val diedOnModuleStream = uri?.let(QualityUpgrade::cacheTag)
            ?.let { it == "hifi" || it.startsWith("hifi-") } == true
        if (diedOnModuleStream) {
            QualityUpgrade.refuseUpgrades(mediaId)
        }
        // Whatever failed took its claimed format with it. The stream that
        // recovers is a different one and has not promised anything yet, so
        // leaving the old claim behind is how a badge earned by a FLAC ends up
        // sitting over the Opus that replaced it.
        NerdStats.clearDeclared(mediaId)
        uri?.getQueryParameter("v")?.let { NerdStats.clearDeclared(it) }
        // A track that died on a substituted stream died on the *substitution*,
        // and the retry must not be free to make the same one again. The lookup
        // behind it is deterministic and, by the second attempt, cached — so it
        // wins the race against YouTube by the same margin it won it the first
        // time and hands back the identical dead URL, until [MAX_RECOVERIES]
        // stops trying. That is a track that never plays at all while a working
        // YouTube URL sits in [StreamResolver]'s cache, resolved and unused.
        // The same reasoning as [QualityUpgrade.refuseUpgrades] above, for the
        // substitution that happens *before* the first note rather than after.
        // Read before the forget below, which is what clears the evidence.
        uri?.getQueryParameter("v")
            ?.takeIf { diedOnModuleStream || StreamChoice.isSubstitute(it) }
            ?.let { videoId ->
                StreamChoice.of(videoId)?.sourceConfigId?.let { cfgId ->
                    com.music.bitchord.data.sources.SourceHealthTracker.recordError(cfgId, "Stream playback failed")
                }
                StreamChoice.refuseSubstitutes(videoId)
                TrackLog.w(
                    "BitChord",
                    "$videoId broke on a substituted stream; YouTube serves it for now",
                    about = mediaId,
                )
                // And no swapping back to it mid-song either: the second look asks
                // the same catalogues the same question and would cut the audio that
                // just recovered to land on the same refusal.
                QualityUpgrade.refuseUpgrades(videoId)
            }
        uri?.getQueryParameter("v")?.let(StreamChoice::forget)
        scope.launch(TrackLog.about(mediaId)) {
            // Long enough for the released source to let go of the cache keys
            // about to be removed, short enough to read as a stutter.
            delay(RECOVERY_DELAY_MS)
            uri?.let { withContext(Dispatchers.IO) { AudioCache.discard(it) } }
            // The bytes go even when nothing is going to be prepared after
            // them. A half-filled entry whose owner has just been forgotten is
            // the seam this file's [StreamChoice] note is about: the next play
            // resolves freely, lands on a different source, and streams it into
            // the middle of the last one. Releasing the choice without dropping
            // the bytes would trade one stuck track for a corrupt one.
            if (givingUp) {
                // A track nobody can play must not leave the player parked in
                // IDLE on it. Nothing else in this service calls prepare() again,
                // so before this the queue simply stopped: the notification kept
                // showing the song, the play button kept doing nothing, and from
                // the outside that is indistinguishable from a hung app — which
                // is what the report describes and what "it was stuck on my
                // phone too" means. Moving on is the only honest answer.
                val reason = skipReason(verdict, error, neverStarted, attempts)
                withContext(Dispatchers.Main) {
                    if (reason != null) {
                        skipPastUnplayable(mediaId, reason)
                    } else {
                        // Giving up must never park IDLE in silence:
                        // mid-song exhaustion and the consecutive-
                        // skip cap stop here with the exact reason
                        // on screen instead of a dead 0:00 item.
                        parkWithReason(
                            mediaId,
                            "playback failed after $attempts attempts " +
                                "(${error.errorCodeName})",
                        )
                    }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                val player = this@PlaybackService.player ?: return@withContext
                if (player.currentMediaItem?.mediaId != mediaId) return@withContext
                TrackLog.d("BitChord", "retrying $mediaId from ${position}ms")
                // Claimed before the seek, so the transition it may fire is
                // recognised as this retry rather than read as a fresh start and
                // handed a fresh attempt budget.
                retryingMediaId = mediaId
                player.seekTo(player.currentMediaItemIndex, position)
                player.prepare()
            }
        }
    }

    /**
     * Replaces a failed addon/JioSaavn/quality-upgrade rendition with YouTube
     * audio and never offers the failed source again during this playback.
     */
    private fun fallbackFailedAlternativeToYouTube(
        item: MediaItem,
        uri: Uri?,
        position: Long,
    ): Boolean {
        val playbackUri = uri ?: return false
        // Source-backed extension/JioSaavn failures fall back to
        // YouTube too (PlaybackFallback already builds the direct-
        // YouTube source URI): parking the item IDLE because the
        // listener picked it from a source left only YouTube-queued
        // tracks playable when an extension stream died.
        val videoId = playbackUri.getQueryParameter("v")
        val substituted = videoId?.let(StreamChoice::isSubstitute) == true
        if (!PlaybackFallback.isAlternative(playbackUri.toString(), substituted)) return false
        val fallback = item.toYouTubeFallbackMediaItem() ?: return false
        val mediaId = item.mediaId
        val wasPlaying = player?.playWhenReady == true
        StreamChoice.clearDownloadCandidate(mediaId)
        videoId?.let(StreamChoice::clearDownloadCandidate)

        QualityUpgrade.forget(mediaId)
        QualityUpgrade.refuseUpgrades(mediaId)
        videoId?.let {
            StreamChoice.refuseSubstitutes(it)
            StreamChoice.forget(it)
        }
        NerdStats.clearDeclared(mediaId)
        uri?.getQueryParameter("v")?.let { NerdStats.clearDeclared(it) }
        recoveries.remove(mediaId)
        TrackLog.w(
            "BitChord",
            "$mediaId failed on a higher-quality source; falling back to YouTube audio",
            about = mediaId,
        )

        scope.launch(TrackLog.about(mediaId)) {
            delay(RECOVERY_DELAY_MS)
            withContext(Dispatchers.IO) { AudioCache.discard(playbackUri) }
            withContext(Dispatchers.Main) {
                val live = this@PlaybackService.player ?: return@withContext
                if (live.currentMediaItem?.mediaId != mediaId) return@withContext
                swappingMediaId = mediaId
                live.replaceMediaItem(live.currentMediaItemIndex, fallback)
                live.seekTo(
                    live.currentMediaItemIndex,
                    maxOf(position, live.currentPosition.coerceAtLeast(0L)),
                )
                live.prepare()
                if (wasPlaying) live.playWhenReady = true
            }
        }
        return true
    }

    /**
     * Swaps a track whose downloaded file has gone missing back onto a stream,
     * in place and at the same position.
     *
     * The file was downloaded and then deleted from under the app — a file
     * manager, a cleaner, a wiped SD card — leaving [Downloads]' record pointing
     * at nothing. [Song.toMediaItem] checks that record before it builds an
     * item, but only at build time: an item already sitting in the timeline was
     * built when the file was still there can retain that stale URI while it
     * waits in the live queue. This is the other end of that, and the only one
     * that can see the file is gone rather than guess.
     *
     * The record goes first, then the item is rebuilt from its own metadata with
     * the local uri stripped, which sends [Song.toMediaItem] down its streaming
     * branch. Position is kept, so this reads as the hiccup [recoverFrom] is
     * written around rather than the song starting over.
     *
     * When stripping the local uri changes nothing — a device-library track
     * whose mediaId *is* the missing file, the shape a Replay entry for a
     * deleted download takes — there is no stream id to fall back to, so the
     * track is resolved the way a Replay tap resolves it: another
     * downloaded/local/cached copy by identity or title + artist, a
     * catalogue search online, and only an offline-unavailable notice when
     * the device holds no copy at all. The same resolution runs offline for
     * a catalogue id, whose rebuilt stream the offline gate would only
     * refuse. Never "File not found on device storage" for a track the
     * catalogue or the cache could still play.
     *
     * @return false when this is not that situation and the caller should carry
     *   on with its ordinary stream recovery.
     */
    private fun restreamMissingLocalFile(
        player: ExoPlayer,
        item: MediaItem,
        uri: Uri?,
        position: Long,
    ): Boolean {
        val scheme = uri?.scheme
        if (scheme != "file" && scheme != "content") return false
        val mediaId = item.mediaId

        // A permission failure reaches here too (NO_PERMISSION /
        // SecurityException): restream either way, but only forget
        // the record and index row when the file is positively gone.
        // Unreadable records are what the offline permission banner
        // recovers once access is granted.
        val positivelyGone = uri == null ||
            DownloadStore.presence(this, uri) ==
            DownloadReconciliation.Presence.GONE
        if (positivelyGone) {
            Downloads.forgetMissing(mediaId)
            uri?.toString()?.let { Downloads.forgetUri(it) }
            LocalMediaRepository.removeSongFromCache(this, mediaId, uri?.toString())
        }
        val song = item.toSong()
        val restreamed = song.copy(localUri = null, localPath = null).toMediaItem()
        val needsResolution = restreamed.localConfiguration?.uri == uri ||
            (AppSettings.isOffline &&
                restreamed.localConfiguration?.uri?.scheme == "bitchord")
        if (needsResolution) {
            TrackLog.w(
                "BitChord",
                "$mediaId is a local file that is gone; resolving another source",
                about = mediaId,
            )
            val indexAtFailure = player.currentMediaItemIndex
            recoveries.remove(mediaId)
            scope.launch(Dispatchers.Main) {
                val resolved = ReplayPlaybackResolver.resolve(this@PlaybackService, song)
                // The listener may have moved on while this resolved; only
                // the item that failed gets swapped or retired.
                if (indexAtFailure !in 0 until player.mediaItemCount ||
                    player.getMediaItemAt(indexAtFailure).mediaId != mediaId
                ) {
                    return@launch
                }
                val replacement = resolved?.toMediaItem()
                    ?.takeUnless { it.localConfiguration?.uri == uri }
                if (replacement != null) {
                    player.replaceMediaItem(indexAtFailure, replacement)
                    player.seekTo(indexAtFailure, position)
                    player.prepare()
                } else {
                    player.removeMediaItem(indexAtFailure)
                    android.widget.Toast.makeText(
                        this@PlaybackService,
                        if (AppSettings.isOffline) {
                            R.string.replay_unavailable_offline
                        } else {
                            R.string.couldnt_load_tracks
                        },
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            return true
        }

        TrackLog.w(
            "BitChord",
            "$mediaId was downloaded but $uri is gone; streaming it instead",
            about = mediaId,
        )
        // Not claimed as [retryingMediaId], unlike the seek-and-prepare retry
        // below: that flag exists to stop a retry against the *same* stream
        // refilling its own attempt budget, and this is a different source
        // entirely. Letting the transition clear the count is the right answer
        // here — a stream that has never been tried deserves the full budget.
        recoveries.remove(mediaId)
        player.replaceMediaItem(player.currentMediaItemIndex, restreamed)
        player.seekTo(player.currentMediaItemIndex, position)
        player.prepare()
        return true
    }

    /**
     * Reopens a track whose stream turned out to be a manifest, with the type
     * declared this time.
     *
     * The net under everything else in this file that tries not to reach a
     * manifest through a progressive source — [StreamContainer] has the full
     * account of why one cannot be played that way and how it happens anyway.
     * The live path now declines to substitute one at all, but that is only the
     * `bitchord://watch?v=…` half: a track queued from a module's own search
     * results plays through `bitchord://source?…`, is resolved by that module
     * and by nothing else, and has no YouTube copy to start on. For those there
     * is no choice to make in advance, and this is the only place that can see
     * what actually came back.
     *
     * What makes it safe to act on is that the URL is not in doubt. The
     * resolving data source records what it served ([StreamContainer.served]),
     * so this is not an inference from an error code — the error only says
     * "nothing could read these bytes", and the record says the bytes were an
     * `.mpd`. Declaring the type is then most of the fix: same resolved URL,
     * same position, a `DashMediaSource` instead of a progressive one. The
     * virtual playback URI must also differ, because Media3 otherwise updates
     * the existing progressive source in place and never asks
     * [DefaultMediaSourceFactory] to build the DASH source.
     *
     * The cached bytes go first. They are the manifest, written under the
     * track's ordinary key by the read that failed, and leaving them there
     * invites the segments that follow to be appended to an index — the seam
     * this file's [StreamChoice] note is about, reached from a new direction.
     * [StreamChoice] itself is deliberately left alone: the whole point is to
     * come back to the *same* stream, and forgetting the pin would send the
     * reopen off to race for a different one.
     *
     * @return false when this is not that situation — no record, nothing
     *   manifest-shaped, or an item that already declares its type and so has
     *   failed for some other reason — and the caller should carry on with its
     *   ordinary stream recovery.
     */
    private fun replayAsManifest(
        player: ExoPlayer,
        item: MediaItem,
        uri: Uri?,
        position: Long,
    ): Boolean {
        val mediaId = item.mediaId
        // Already declared, and still unreadable: this is a real failure and
        // re-preparing the identical item would only spend the budget on it.
        if (item.localConfiguration?.mimeType != null) return false
        val mime = StreamContainer.manifestServing(mediaId) ?: return false
        val playbackUri = uri ?: return false
        val reopenedUri = StreamContainer.markedForManifestReopen(playbackUri.toString(), mime)
        if (reopenedUri == playbackUri.toString()) return false

        TrackLog.w(
            "BitChord",
            "$mediaId was served a manifest through a progressive source; reopening it as $mime",
            about = mediaId,
        )
        // Not claimed as [retryingMediaId], on the same reasoning as
        // [restreamMissingLocalFile]: that flag stops a retry against the same
        // stream refilling its own budget, and this is the first attempt this
        // stream has had that could possibly work.
        recoveries.remove(mediaId)
        val declared = item.buildUpon()
            // MIME selects DashMediaSource/HlsMediaSource; the marker makes
            // Media3 actually rebuild rather than update ProgressiveMediaSource.
            .setUri(reopenedUri)
            .setMimeType(mime)
            .build()
        scope.launch(TrackLog.about(mediaId)) {
            withContext(Dispatchers.IO) { AudioCache.discard(playbackUri) }
            withContext(Dispatchers.Main) {
                val live = this@PlaybackService.player ?: return@withContext
                // The queue can move while the discard runs, and replacing the
                // current item then would rewrite whatever the listener skipped
                // to instead.
                if (live.currentMediaItem?.mediaId != mediaId) return@withContext
                live.replaceMediaItem(live.currentMediaItemIndex, declared)
                live.seekTo(live.currentMediaItemIndex, position)
                live.prepare()
            }
        }
        return true
    }

    /**
     * Why a track that has run out of attempts should be left behind, or null
     * to park on it as the queue used to.
     *
     * Two things get past here.
     *
     * A [verdict] always does, unconditionally and exactly as it did before this
     * function existed: the resolver has established the track cannot be served
     * by anyone, and a playlist with a run of age-gated or region-locked tracks
     * in it should walk straight through them.
     *
     * Everything else gets past only when the track never made a sound. The
     * error itself is not consulted — a 403, a dead socket, a codec that will
     * not initialise and a cache entry that will not open are all, from the
     * listener's side, the same event: they pressed play and nothing happened.
     * Waiting for a *classification* of that is what left the queue parked on
     * tracks whose only sin was an error nobody had taught the service to name.
     * What is consulted is [neverStarted], because the one failure that must not
     * move the queue is the one in the middle of a song someone is listening to:
     * the attempts are spent, the recovery has already put them back where they
     * were twice, and jumping to the next track at that point would take the
     * song away rather than rescue it.
     *
     * [MAX_CONSECUTIVE_SKIPS] is the floor under the rest. Nothing here can tell
     * a broken track from a broken network, and offline every track in the queue
     * fails identically — so without a limit a dropped connection would quietly
     * walk to the end of the queue, spending a full attempt budget per track,
     * and hand back a queue the listener no longer recognises. Stopping instead
     * leaves the error on the player, which is what puts a message on screen,
     * and leaves the queue where it was. The count only resets when something
     * actually plays, so a working track anywhere in a bad patch restores the
     * full allowance. Verdicts are exempt: they are a statement about one track
     * rather than a guess, and their skipping is behaviour that already works.
     */
    private fun skipReason(
        verdict: String?,
        error: PlaybackException,
        neverStarted: Boolean,
        attempts: Int,
    ): String? {
        if (verdict != null) return verdict
        if (!neverStarted) return null
        if (consecutiveErrorSkips >= MAX_CONSECUTIVE_SKIPS) {
            TrackLog.w(
                "BitChord",
                "$MAX_CONSECUTIVE_SKIPS tracks in a row failed to start; " +
                    "this is the queue or the connection, not the track — stopping here",
            )
            return null
        }
        consecutiveErrorSkips++
        return "failed to start after $attempts attempts (${error.errorCodeName})"
    }

    /**
     * Take a track Offline Mode refused out of the queue and carry on.
     *
     * The opposite call from [skipPastUnplayable], and deliberately so: that one
     * leaves a stream that failed *now* queued, because a signature or a region
     * can change inside the hour. A refusal by the offline gate says nothing
     * about the stream and everything about the queue — this device has said it
     * will not fetch this track, and asking it again on the next play is the
     * same three seconds of skipping. Removal is what makes the queue converge
     * on the tracks Offline Mode was switched on for.
     *
     * Removing the playing item moves the player to the next one by itself, so
     * no seek and no prepare: the queue simply gets shorter, and the listener
     * hears the next song rather than an error tone.
     *
     * The last item is stopped and cleared in one guarded step: the
     * listener asked for Offline Home, and a parked error item left
     * the mini player up over it with a track that can never resume.
     */
    private fun retireOfflineBlockedItem(exoPlayer: ExoPlayer, mediaId: String) {
        val index = exoPlayer.currentMediaItemIndex
        if (index == C.INDEX_UNSET || exoPlayer.currentMediaItem?.mediaId != mediaId) return
        if (exoPlayer.mediaItemCount <= 1) {
            TrackLog.w("BitChord", "$mediaId refused by Offline Mode, and it is the only track queued; stopping", about = mediaId)
            crossfade?.onSkipRequested()
            exoPlayer.playWhenReady = false
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            return
        }
        TrackLog.w("BitChord", "$mediaId refused by Offline Mode; taking it out of the queue", about = mediaId)
        exoPlayer.removeMediaItem(index)
    }

    /**
     * Leave a track the resolver has ruled out and carry on down the queue.
     *
     * The item is left in place rather than removed: the listener queued it, and
     * the reason it cannot be played is usually temporary in a way this service
     * cannot see the end of — signing in clears an age gate, travelling clears a
     * region block, and a stream that 403s now resolves again in an hour.
     * Removing it would quietly rewrite a queue on the strength of a ten-minute
     * verdict.
     *
     * Whether a failure has earned this at all is [skipReason]'s decision, not
     * this method's; by here the answer is yes.
     *
     * With nothing after it there is nowhere to go, and stopping is then the
     * correct end state rather than a failure to recover: the error stays on the
     * player, which is what puts a message in front of the listener — see
     * `rememberPlayerState` in
     * [PlayerConnection][com.music.bitchord.playback.PlayerConnection].
     */
    private fun skipPastUnplayable(mediaId: String, reason: String) {
        val exoPlayer = player ?: return
        if (exoPlayer.currentMediaItem?.mediaId != mediaId) return
        if (!exoPlayer.hasNextMediaItem()) {
            TrackLog.w("BitChord", "$reason — and nothing after it in the queue", about = mediaId)
            parkWithReason(mediaId, reason)
            return
        }
        TrackLog.w("BitChord", "$reason — skipping to the next track", about = mediaId)
        exoPlayer.seekToNextMediaItem()
        // No play() here: an error does not clear playWhenReady, so prepare()
        // resumes exactly as far as the listener had asked for. Calling play()
        // would un-pause a queue they had paused.
        exoPlayer.prepare()
    }

    /**
     * Terminal state for a track nothing can play right now:
     * stopped, exact reason logged, in Audio Pipeline and on
     * screen, item left queued so pressing play retries from a
     * known state. The silent IDLE park this replaces — 0:00,
     * Play button, no reason — is the dead track the listener
     * reported. Main thread.
     */
    private fun parkWithReason(mediaId: String, reason: String) {
        val exoPlayer = player ?: return
        if (exoPlayer.currentMediaItem?.mediaId != mediaId) return
        TrackLog.w("BitChord", "$mediaId stopped: $reason", about = mediaId)
        NerdStats.setLosslessUpgradeStatus(mediaId, "Stopped: $reason")
        exoPlayer.playWhenReady = false
        exoPlayer.stop()
        android.widget.Toast.makeText(
            this,
            R.string.couldnt_load_tracks,
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    /**
     * Why [error] means "never", or null if it only means "not just now".
     *
     * Unwrapped by hand because the classification is the resolver's and the
     * exception has been through Media3's loader by the time it arrives:
     * `ExoPlaybackException` wrapping `Loader.UnexpectedLoaderException` wrapping
     * what the resolver actually threw. A shallow `is` check sees only the
     * outermost of those three.
     */
    private fun permanentReason(error: Throwable?): String? {
        var cause = error
        var depth = 0
        while (cause != null && depth++ < PERMANENT_CAUSE_DEPTH) {
            if (cause is StreamResolver.PermanentlyUnplayableException) {
                return cause.message ?: "This track cannot be played"
            }
            cause = cause.cause?.takeIf { it !== cause }
        }
        return null
    }

    /**
     * The track whose item this service is about to replace under it, so that
     * [Player.Listener.onMediaItemTransition] can tell a quality swap from the
     * queue actually moving on. Cleared by the transition it describes.
     */
    private var swappingMediaId: String? = null

    /** A direct swap still inside its prove window, for error routing + revert. */
    /** Proof verdict handed back to the swap caller. */
    private sealed interface ProofOutcome {
        data object Proved : ProofOutcome
        data class Reverted(val reason: String) : ProofOutcome
        data class Stopped(val reason: String) : ProofOutcome
    }

    private data class SwapProofContext(
        val previousUri: String,
        val swapPositionMs: Long,
        val previousDurationMs: Long,
        val previousFormat: StreamFormat?,
        val previousSource: String?,
        val wasPlaying: Boolean,
        val volumeBefore: Float,
        val upgradedUri: String,
        val streamUrl: String,
        val stream: SourceStream? = null,
        val recordedStream: SourceStream? = null,
        val hiResStage3: Boolean = false,
        val title: String = "",
        val artist: String = "",
        val outcome: CompletableDeferred<ProofOutcome> =
            CompletableDeferred(),
    ) {
        /** True once proof passed; the entry then only watches stalls. */
        @Volatile var proved: Boolean = false
    }

    /**
     * Decoder-measured codec verdict for a claimed stream:
     * false only on positive contradiction (lossy mime under
     * a lossless claim, wrong codec family, depth past the
     * plain-Lossless tier), null while unmeasured.
     */
    private fun measuredCodecOk(
        mediaId: String,
        claimed: StreamFormat?,
    ): Boolean? {
        if (claimed == null) return null
        if (audioFormatFor != mediaId) return null
        val format = player?.audioFormat ?: return null
        val mime = format.sampleMimeType ?: return null
        if (claimed.isLossless == true &&
            !NerdStats.isLosslessMime(mime)
        ) {
            return false
        }
        val claimedCodec = claimed.normalizedCodec
        if (claimedCodec != null && claimedCodec != "lossless" &&
            !com.music.bitchord.data.sources.SourceLabels
                .codecFamiliesMatch(claimedCodec, mime)
        ) {
            return false
        }
        if (claimed.isLossless == true) {
            // File depth, never carrier width: measure() nulls
            // the Float32 carrier and falls back to FLAC
            // STREAMINFO. Raw pcmEncoding read float as 32-bit,
            // so every genuine 16-bit swap reverted at the
            // first READY tick on a float-capable sink.
            val depth = format.measure().bitDepth
            if (LosslessPolicy.measuredDepthPastTier(
                    depth, SourceResolver.prefersHiResNow(),
                )
            ) {
                return false
            }
        }
        return true
    }

    private val swapProofs = mutableMapOf<String, SwapProofContext>()

    /** Initial-addon prove watchdog, one per current track. */
    private var initialProofJob: Job? = null
    private var initialProofFor: String? = null

    /**
     * When the audio was last cut for a quality swap, so the analytics listener
     * can say how long it stayed cut. Null except across a swap.
     */
    private var swapCutAt: Long? = null

    /**
     * The track [ExoPlayer.getAudioFormat] is currently describing.
     *
     * `audioFormat` is a property of the *renderer*, not of the queue item, and
     * it keeps naming the outgoing track's codec until the renderer has read a
     * sample of the incoming one. Anything that asks "what is playing right
     * now" in the moments after a transition is therefore told about the track
     * before it, and [adoptCachedTrack] is asked exactly there — a queue
     * advance is one of the places [lookForBetterCopy] runs from.
     *
     * Observed: 'Harleys In Hawaii' came up fifteen milliseconds after the
     * queue moved onto it, twenty seconds after the previous track had been
     * upgraded to FLAC. The renderer still said `audio/flac`, so a WebM Opus
     * stream — verified by the `1A 45 DF A3` on its cache entry — was written
     * off as "already lossless from cache" and, because that verdict is
     * recorded once and for good, never offered an upgrade again for the rest
     * of the session.
     */
    private var audioFormatFor: String? = null

    /**
     * Starts the silent Stage 3 check for the playing track, if it
     * is already on 16-bit lossless and a 24-bit Hi-Res copy might
     * exist — however the 16-bit got there (direct start, Stage 2
     * swap, format-picker cache reuse).
     *
     * Cheap to call from every [lookForBetterCopy] trigger: the
     * once-per-playback guard in [QualityUpgrade.beginStage3] and
     * the eligibility checks below return immediately for anything
     * that is not an online 16-bit lossless stream on unmetered
     * Wi-Fi with the Hi-Res tier selected. Local/downloaded files
     * are never replaced, a track nothing resolved this process
     * (pure disk-cache playback) has no resolver evidence to
     * upgrade from, and a Stage 2 hunt still running for the track
     * means the 16-bit has not landed yet — Stage 3 is re-offered
     * when that swap completes.
     */
    private fun maybeStartStage3Upgrade(player: ExoPlayer) {
        if (AppSettings.isOffline || !player.isPlaying) return
        if (stage3Job?.isActive == true) return
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        if (QualityUpgrade.isStage3Running(mediaId)) return
        // Settled is final — except a no-candidate settle, which
        // re-arms below if the picker cache has since listed a
        // 24-bit candidate (see QualityUpgrade.stage3CacheRearmable).
        if (QualityUpgrade.isStage3Settled(mediaId) &&
            !QualityUpgrade.isStage3CacheRearmable(mediaId)
        ) {
            return
        }
        if (upgradeJob?.isActive == true && upgradeFor == mediaId) return
        // Never start Stage 3 over an unproved swap.
        if (swapProofs[mediaId]?.proved == false) return
        val uri = item.localConfiguration?.uri ?: return
        if (uri.scheme == "file" || uri.scheme == "content" ||
            mediaId.startsWith("file://") || mediaId.startsWith("content://") ||
            isLocalPlayback(mediaId, item)
        ) {
            return
        }
        if (player.duration > 0 &&
            player.duration - player.currentPosition < UPGRADE_MIN_REMAINING_MS
        ) {
            return
        }
        // A shelved proved copy is Stage 2's to land first; Stage 3
        // starting over it would block that swap and audition
        // against a stream that is not playing yet.
        if (QualityUpgrade.shelvedFor(mediaId) != null) return
        // What is actually playing, from the strongest evidence:
        // the parked upgrade stream, the resolver's chosen stream,
        // then the declared format — corrected by the decoder's
        // measurement when a 24-bit claim is audibly 16-bit (see
        // LosslessPolicy.stage3PlayingFormat). A measured 16-bit
        // format alone is evidence enough: a fast 16-bit start
        // from cache must hunt 24-bit like any other, and the
        // local/downloaded exclusions above already ran.
        val forced = QualityUpgrade.forcedOnly(mediaId)
        val serving = StreamChoice.of(mediaId)
        val claimed = forced?.format?.takeIf { it.isLossless == true }
            ?: serving?.format?.takeIf { it.isLossless == true }
            ?: NerdStats.declaredFormat(mediaId)
                ?.takeIf { it.isLossless == true }
        val playing = LosslessPolicy.effectivePlayingFormat(
            claimed,
            NerdStats.measuredFormat(mediaId),
            measuredIsCurrent = audioFormatFor == mediaId,
        )
        if (playing == null) return
        if (!SourceResolver.stage3AllowedNow(playing)) {
            // Never silent when 16-bit is playing and Hi-Res
            // was asked for: the exact predicate term that
            // closed the gate (gate / metered / metered
            // unknown / tier / playing format), not a stale
            // status and not "metered" for an unknown state.
            if (LosslessPolicy.is16BitLossless(playing) &&
                SourceResolver.prefersHiResNow()
            ) {
                LosslessPolicy.stage3GateReason(
                    effectiveQuality = AppSettings.effectiveAudioQuality,
                    losslessStreamingEnabled =
                        AppSettings.enableLosslessStreaming.value,
                    metered = AppSettings.meteredConnection.value,
                    prefersHiRes = SourceResolver.prefersHiResNow(),
                    playing = playing,
                    losslessGateReason =
                        AppSettings.losslessGateClosedReason(),
                )?.let { reason ->
                    NerdStats.setLosslessUpgradeStatus(mediaId, reason)
                }
            }
            return
        }
        val uriTarget3 = SourceResolver.targetIn(uri)
        val target = if (uriTarget3.title.isNotBlank()) uriTarget3 else uriTarget3.copy(
            title = item.mediaMetadata.title?.toString().orEmpty(),
            artist = item.mediaMetadata.artist?.toString() ?: uriTarget3.artist,
        )
        if (target.title.isBlank() || target.isVideo) return
        val playingFormat = playing ?: return
        // A no-candidate settle re-arms only on new evidence:
        // the shared picker cache listing a 24-bit candidate
        // now. The hunt then reuses that candidate immediately
        // (hiResUpgradeCandidates checks the cache first) inside
        // the same bounded window. No new evidence, no re-search
        // loop on every sampler tick.
        if (QualityUpgrade.isStage3Settled(mediaId)) {
            if (SourceResolver.cachedHiResCandidatesNow(target).isEmpty()) {
                // Status, not log-only: the settled reason
                // stays current instead of going stale.
                NerdStats.setLosslessUpgradeStatus(
                    mediaId,
                    "Hi-Res check: staying on 16-bit Lossless " +
                        "(no 24-bit candidate in format-picker cache)",
                )
                TrackLog.d(
                    "BitChord",
                    "stage 3 re-arm refused for $mediaId: picker cache " +
                        "has no 24-bit candidate",
                    about = mediaId,
                )
                return
            }
            if (!QualityUpgrade.rearmStage3ForPickerCache(mediaId)) {
                TrackLog.d(
                    "BitChord",
                    "stage 3 re-arm refused for $mediaId: settle is " +
                        "not cache-rearmable",
                    about = mediaId,
                )
                return
            }
        }
        stage3For = mediaId
        TrackLog.d(
            "BitChord",
            "stage 3 hi-res check for $mediaId playing ${playingFormat.summary}",
            about = mediaId,
        )
        stage3Job = scope.launch(TrackLog.about(mediaId)) {
            try {
                runStage3Upgrade(mediaId, target, playingFormat)
            } catch (cancelled: CancellationException) {
                // Skip/pause/stop/offline: no verdict, no badge
                // residue, displaced 16-bit stream restored.
                QualityUpgrade.cancelStage3(mediaId, "cancelled")
                throw cancelled
            } catch (error: Exception) {
                // A failed check is a verdict, not a crash: settle on
                // 16-bit with the reason in Audio Pipeline, exactly as
                // an audition failure does, and keep playing.
                TrackLog.w("BitChord", "stage 3 hi-res check failed for $mediaId", error)
                QualityUpgrade.settleStage3(
                    mediaId,
                    "24-bit check failed: ${error.message ?: error.javaClass.simpleName}",
                )
            } finally {
                if (stage3For == mediaId) {
                    stage3Job = null
                    stage3For = null
                }
            }
        }
    }

    /**
     * The Stage 3 check itself, inside one hard
     * [LosslessPolicy.STAGE3_TOTAL_BUDGET_MS] window: search (picker
     * cache first), audition with a throughput proof, swap at the
     * exact position. Every exit either swaps to 24-bit or settles
     * on 16-bit with the reason in Audio Pipeline; the badge reads
     * "Lossless" throughout and "Hi-Res Lossless" only after the
     * swap, because [NerdStats.racingLossless] is never touched.
     */
    private suspend fun runStage3Upgrade(
        mediaId: String,
        target: TrackMatcher.Target,
        playing: StreamFormat,
    ) {
        val settled = withTimeoutOrNull(LosslessPolicy.STAGE3_TOTAL_BUDGET_MS) {
            val searchBudgetMs = LosslessPolicy.stage3SearchBudgetMs(
                LosslessPolicy.STAGE3_TOTAL_BUDGET_MS,
            )
            val candidates = withContext(Dispatchers.IO) {
                QualityUpgrade.lookForHiResCandidates(
                    mediaId = mediaId,
                    target = target,
                    playing = playing,
                    searchBudgetMs = searchBudgetMs,
                )
            }
            if (candidates.isEmpty()) return@withTimeoutOrNull true
            QualityUpgrade.tryStage3Candidates(
                mediaId, candidates,
                lateCandidates = {
                    SourceResolver.cachedHiResCandidatesNow(target)
                },
            ) { candidate ->
                swapIn(
                    mediaId,
                    candidate,
                    hiResStage3 = true,
                    remainingMs = { QualityUpgrade.stage3RemainingMs(mediaId) },
                )
            }
            true
        }
        if (settled == null) {
            QualityUpgrade.settleStage3(
                mediaId,
                "24-bit check exceeded the " +
                    "${LosslessPolicy.STAGE3_TOTAL_BUDGET_MS / 1000}s Hi-Res window",
            )
        }
    }

    /**
     * Starts the second look for the playing track, if it settled for less
     * than was asked for — see [QualityUpgrade].
     *
     * Runs at most once per track: [QualityUpgrade.lookAgain] drops the track
     * from its pending set whatever the answer, so the repeated calls this
     * gets cost nothing after the first. It needs to be called from several
     * places for that reason — a track becomes eligible at a different moment
     * depending on how it was reached. Called only from
     * `onIsPlayingChanged`, it fired for the first track of a session and for
     * nothing after it: the queue advancing while already playing is not a
     * change in `isPlaying`, so every track but the first kept a lookup that
     * had already found its FLAC and was never asked for it.
     *
     * Eligibility has two sources, because being resolved and being played are
     * not the same event. A track the resolver saw is already marked; a track
     * served from the disk cache was never resolved at all and is judged here
     * instead — see [adoptCachedTrack] and [QualityUpgrade.adoptUnresolved].
     */
    private fun lookForBetterCopy(player: ExoPlayer, manual: Boolean = false) {
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        val uri = item.localConfiguration?.uri
        val scheme = uri?.scheme
        if (scheme == "file" || scheme == "content" || mediaId.startsWith("file://") || mediaId.startsWith("content://")) return
        // Gate-closed is never silent. Offline/not-validated used
        // to return here with no trace, and a metered High tier
        // simply never lit the badge — "High quality" with FLAC
        // in the picker and no line saying why. The exact reason
        // (metered tier / streaming off / not validated) goes to
        // Audio Pipeline whenever the playing stream is not
        // already lossless; a hunt already running keeps its own
        // status, whose diagnostic carries the same reason.
        val playingFormat = LosslessPolicy.effectivePlayingFormat(
            StreamChoice.of(mediaId)?.format
                ?: NerdStats.declaredFormat(mediaId),
            NerdStats.measuredFormat(mediaId),
            measuredIsCurrent = audioFormatFor == mediaId,
        )
        val gateReason = AppSettings.losslessGateClosedReason()
        if (gateReason != null && playingFormat?.isLossless != true) {
            // Settled under a closed gate: reopen when it opens
            // mid-track instead of pinning this track to lossy.
            QualityUpgrade.markGateSettled(mediaId)
        }
        val gateReopened = gateReason == null &&
            SourceResolver.losslessAllowedNow() &&
            QualityUpgrade.reopenGateSettled(mediaId)
        if (gateReason != null && playingFormat?.isLossless != true &&
            !(upgradeJob?.isActive == true && upgradeFor == mediaId) &&
            // Never overwrite an exact audition/provider verdict
            // with the generic gate line on a later sampler tick.
            NerdStats.losslessUpgradeStatusFor(mediaId)
                ?.startsWith("Fallback reason: audition") != true
        ) {
            NerdStats.setLosslessUpgradeStatus(mediaId, gateReason)
        }
        // Manual Offline Mode blocks the hunt; an unvalidated
        // network alone does not (probe false-negative while
        // audio streams) — provider reasons name a dead network.
        // The merged offlineModeEnabled (auto state on unvalidated
        // 4G) must not block here: that was the silent no-hunt.
        if (AppSettings.isManualOfflineMode.value) return
        // Manual tap with the gate closed: exact reason, song
        // keeps playing, no hunt and no swap attempt.
        if (manual && gateReason != null &&
            playingFormat?.isLossless != true
        ) {
            NerdStats.setLosslessUpgradeStatus(mediaId, gateReason)
            return
        }
        // A paused skip must not start a search/audition/swap; a manual
        // upgrade request while paused is the listener asking, so it may.
        if (!manual && !player.isPlaying && !player.playWhenReady) return
        // Hunt yields while the playhead is actually buffering:
        // searching over the same link prolongs the stall it
        // is trying to rescue. The sampler re-offers once
        // playback is running again.
        if (!manual &&
            player.playbackState == Player.STATE_BUFFERING &&
            playheadStarvingNow()
        ) {
            return
        }
        // Already on 16-bit lossless? The silent 24-bit check is
        // the only upgrade left, and it must not race a Stage 2
        // hunt for the same track — two swaps in flight is how a
        // proved stream gets parked over another proved stream.
        maybeStartStage3Upgrade(player)
        if (QualityUpgrade.isStage3Running(mediaId)) return
        // Running hunt owns the track; picker re-arm under it would
        // stamp cooldown/clear retry then return unused (fix 1).
        if (upgradeJob?.isActive == true && upgradeFor == mediaId) return
        // An unproved swap owns the track too: the watcher
        // outlives the job that awaited it (timeout/pause), and
        // a second hunt swapping over a still-proving item
        // superseded the proof and relit the badge over it.
        if (swapProofs[mediaId]?.proved == false) return
        // Manual tap / gate reopen with no pending entry: seed the
        // hunt from the item target. Without this a resolved (not
        // cache-adopted) track launched a job that found no pending
        // entry, failed adoptCachedTrack, and never searched.
        if ((manual || gateReopened) &&
            !QualityUpgrade.isPending(mediaId) &&
            QualityUpgrade.shelvedFor(mediaId) == null &&
            playingFormat?.isLossless != true && uri != null
        ) {
            val seedTarget = SourceResolver.targetIn(uri).let { fromUri ->
                fromUri.copy(
                    title = fromUri.title.ifBlank {
                        item.mediaMetadata.title?.toString().orEmpty()
                    },
                    artist = fromUri.artist.ifBlank {
                        item.mediaMetadata.artist?.toString().orEmpty()
                    },
                )
            }
            if (!QualityUpgrade.seedPending(mediaId, seedTarget, playingFormat)) {
                NerdStats.setLosslessUpgradeStatus(
                    mediaId,
                    "Fallback reason: no title to match a lossless copy against",
                )
                if (manual) return
            }
        }
        val alreadyPending = QualityUpgrade.isPending(mediaId)
        val shelved = QualityUpgrade.shelvedFor(mediaId)
        // A shelved lossless copy proved on Wi-Fi is not swapped in
        // after a switch to capped mobile data; it stays shelved for
        // the next lossless connection instead of looping here. A
        // shelved Atmos copy is not network-gated — only the Atmos
        // switch holds it back.
        if (shelved != null && !alreadyPending &&
            ((shelved.format.isLossless == true &&
                !SourceResolver.losslessAllowedNow()) ||
                (shelved.format.isDolbyAtmos &&
                    !wantsDolbyAtmosNow()))
        ) {
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                gateReason
                    ?: "Fallback reason: lossless gate closed; " +
                    "proved copy shelved",
            )
            return
        }
        // Picker evidence first, before the retry backoff and
        // the settled check: the format picker may have listed
        // a lossless file for this exact track (shared picker
        // cache) while Stage 2 was pending in backoff or
        // already settled. A found lossless file must stream,
        // not only sit in the sheet while lossy keeps playing
        // (device: Qobuz 16/24-bit rows listed, lossy kept
        // playing). Re-arm per candidate (cooldown in
        // QualityUpgrade) and fall through to audition/swap.
        if (shelved == null && uri != null &&
            SourceResolver.losslessAllowedNow() &&
            (alreadyPending ||
                !QualityUpgrade.couldStillUpgrade(mediaId, uri))
        ) {
            val uriTarget = SourceResolver.targetIn(uri)
            // Queue URIs do not always carry title/artist; the
            // picker keyed its cache on the song metadata, so
            // fall back to the item metadata or the cache
            // lookup misses the row the sheet just listed.
            val metadataTarget = uriTarget.copy(
                title = item.mediaMetadata.title?.toString().orEmpty(),
                artist = item.mediaMetadata.artist?.toString()
                    ?: uriTarget.artist,
            )
            val targets = listOf(uriTarget, metadataTarget)
                .filter { it.title.isNotBlank() }
                .distinctBy { it.title.lowercase() to it.artist?.lowercase() }
            val target = targets.firstOrNull() ?: uriTarget
            val playing = playingFormat
            // URI spelling and picker metadata spelling can differ
            // (restored/edited queue); query both keys.
            val cachedByTarget = if (playing?.isLossless == true) {
                emptyList()
            } else {
                targets.flatMap { candidateTarget ->
                    SourceResolver.cachedLosslessCandidatesNow(
                        candidateTarget, playing,
                    ).map { candidateTarget to it }
                }.distinctBy { it.second.url }
            }
            val cachedCandidates = cachedByTarget.map { it.second }
            // Offer in audition order (Deezer 16 before Qobuz 24)
            // and try each URL: cooldown is per-URL, a fresh
            // candidate is new evidence.
            val rearmed = LosslessPolicy.auditionOrder(cachedCandidates)
                .any { candidate ->
                    val hitTarget = cachedByTarget
                        .first { it.second.url == candidate.url }.first
                    QualityUpgrade.rearmStage2ForPickerCache(
                        mediaId, hitTarget, playing, candidate.url,
                    )
                }
            if (!rearmed && playing?.isLossless != true &&
                cachedCandidates.isEmpty()
            ) {
                // Cache-empty refusal, named: the picker cache
                // holds no lossless candidate for this track, so
                // there is nothing to re-arm on. Logged always;
                // surfaced in Audio Pipeline only when no more
                // specific verdict (audition, search) already
                // explains the fallback for this track.
                TrackLog.d(
                    "BitChord",
                    "stage 2 re-arm refused for $mediaId: picker cache " +
                        "has no lossless candidate for '${target.title}'",
                    about = mediaId,
                )
                if (!alreadyPending) {
                    // Exact settled ban first (asked/refused),
                    // else the cache-empty reason — and not
                    // only when no status exists: a stale
                    // "Searching..." must not outlive the ban.
                    val settled = QualityUpgrade.settledReason(mediaId)
                    val existingStatus =
                        NerdStats.losslessUpgradeStatusFor(mediaId)
                    // Exact verdicts survive the sampler: a generic
                    // already-searched line must not erase the
                    // audition/provider reason within ~3s.
                    val exactVerdictStands = existingStatus != null &&
                        existingStatus.startsWith("Fallback reason:") &&
                        "already searched" !in existingStatus &&
                        "upgrades refused" !in existingStatus
                    if (!exactVerdictStands && (settled != null ||
                        existingStatus == null ||
                        existingStatus.startsWith("Searching"))
                    ) {
                        NerdStats.setLosslessUpgradeStatus(
                            mediaId,
                            settled
                                ?: ("Fallback reason: picker cache has " +
                                "no admitted lossless candidate for " +
                                "'${target.title}'" +
                                SourceResolver.playbackExclusionReasons()
                                    .takeIf { it.isNotEmpty() }
                                    ?.joinToString(
                                        "; ", prefix = " (", postfix = ")",
                                    ).orEmpty() +
                                "; staying on High quality"),
                        )
                    }
                }
            }
            if (!rearmed) {
                // No picker evidence: the ordinary gates decide.
                if (alreadyPending &&
                    !QualityUpgrade.retryDue(mediaId)
                ) return
                if (!alreadyPending) return
            }
        } else if (alreadyPending && shelved == null &&
            !QualityUpgrade.retryDue(mediaId)
        ) {
            // A failed search re-offers itself after its
            // backoff, not on every progress sample between.
            return
        } else if (shelved == null && !alreadyPending &&
            !QualityUpgrade.couldStillUpgrade(mediaId, uri)
        ) {
            // Settled and no picker evidence: nothing to look
            // for. A closed gate was already surfaced above with
            // its exact reason.
            return
        }
        if (upgradeJob?.isActive == true) {
            // Already hunting for this track. One left over from a track the
            // queue has moved past is a different matter: it can only come
            // back with an answer about a song nobody is listening to, and
            // until it does it holds the slot the current track needs.
            //
            // Unless it is proving a stream it already found, which
            // [cancelStaleUpgradeJob] leaves alone — the fields below are then
            // handed to this track while that one runs on unreferenced, which
            // is all it needs: it carries its own media id and ends itself by
            // shelving what it proved.
            if (upgradeFor == mediaId) return
            cancelStaleUpgradeJob()
        }
        upgradeFor = mediaId
        if (alreadyPending) {
            TrackLog.d("BitChord", "looking again for a better copy of $mediaId", about = mediaId)
        }
        upgradeJob = scope.launch(TrackLog.about(mediaId)) {
            // One hard ceiling over the whole second look — the catalogue
            // walk, the stream URL lookup, the audition that proves the
            // replacement, and the swap itself. "Upgrading quality" is a
            // promise about a search that is genuinely still running, and a
            // promise is only worth the deadline behind it: whatever has not
            // resolved within the listener's own `Stream search timeout` is
            // given up on instead of being left on screen indefinitely. See
            // [NerdStats.pruneExpiredLosslessRaces], which is the second half
            // of the same guarantee for badges lit before this job exists.
            // Search budget (~10-12s) plus audition/swap allowance, so
            // a FLAC found at the end of the search still gets proved
            // and swapped instead of dying with the search deadline.
            // One coherent deadline per phase: search budget, then a
            // full audition allowance from when a candidate is found
            // (with fall-through to the next candidate), instead of
            // budget+8s stacked over everything — which killed a
            // candidate found late in the search mid-audition.
            // Whatever of the one Stage 2 cap is left — the
            // clock started when the badge lit, which can predate
            // this job (resolver race, read-ahead).
            val budgetMs = minOf(
                LosslessPolicy.upgradeJobBudgetMs(
                    SourceResolver.losslessUpgradeBudgetMs(),
                    UPGRADE_AUDITION_MS,
                ),
                QualityUpgrade.stage2RemainingMs(mediaId)
                    .coerceAtLeast(1_000L),
            )
            var timedOut = false
            var swappedIn: SourceStream? = null
            try {
                // Boxed: a null swap is an answer, not a timeout.
                val result = withTimeoutOrNull(budgetMs) {
                    listOf(runQualityUpgrade(mediaId, uri, shelved))
                }
                timedOut = result == null
                swappedIn = result?.firstOrNull()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The search/audition/swap failed outright. Record it as
                // answered-with-reason (never silent, never a crash) and
                // let the finally below put the badge out; the track
                // keeps playing on the copy it already has.
                TrackLog.w("BitChord", "lossless upgrade failed for $mediaId", error)
                QualityUpgrade.giveUpAfterTimeout(mediaId)
                NerdStats.setLosslessUpgradeStatus(
                    mediaId,
                    "Fallback reason: upgrade failed: " +
                        (error.message ?: error.javaClass.simpleName),
                )
            } finally {
                // A genuine timeout is a verdict, not a cancellation: the
                // track is recorded as answered so the progress sampler does
                // not restart the same search every five seconds. A queue
                // that moved on leaves it pending, as it always has — see
                // [QualityUpgrade.lookAgain].
                if (timedOut) QualityUpgrade.giveUpAfterTimeout(mediaId)
                // Every exit — found, not found, timed out, or cancelled by a
                // queue that moved on — has to put the badge out. In `finally`
                // so a cancellation cannot skip it; see [QualityUpgrade.lookAgain]
                // for why a *yes* leaves the badge up until the swap lands.
                NerdStats.onLosslessRaceEnd(mediaId)
                // Re-offer a scheduled retry when its backoff
                // actually elapses, not on the next 15s progress
                // sample — sampler quantization turned a 2.5s
                // backoff into a badge re-lighting around 0:15/0:30
                // and ate the Stage 2 cap waiting. A shelved proved
                // copy (crossfade/gate stop) is re-offered on the
                // same short delay while cap remains. Cancellation
                // paths clear both states, so a skip/pause leaves
                // nothing here to schedule.
                val retryDelayMs = QualityUpgrade.retryDelayMs(mediaId)
                val shelvedReoffer = retryDelayMs == null &&
                    QualityUpgrade.shelvedFor(mediaId) != null &&
                    QualityUpgrade.stage2RemainingMs(mediaId) > 2_000L
                val reofferDelayMs = retryDelayMs ?: if (shelvedReoffer) 3_000L else null
                if (reofferDelayMs != null) {
                    scope.launch {
                        delay(reofferDelayMs)
                        val current = player ?: return@launch
                        if (current.currentMediaItem?.mediaId == mediaId &&
                            current.isPlaying &&
                            !AppSettings.isManualOfflineMode.value
                        ) {
                            lookForBetterCopy(current)
                        }
                    }
                }
                // Stage 2 just landed on 16-bit: hand over to the
                // silent Stage 3 check once this job releases the
                // slot, so the 24-bit look starts from the swap
                // rather than the next progress sample. A lossy
                // improvement is not Stage 3's starting point (the
                // lossless follow-up owns that), and a 24-bit swap
                // has nothing above it.
                if (swappedIn != null &&
                    LosslessPolicy.is16BitLossless(swappedIn.format)
                ) {
                    val firstPass = upgradeJob
                    scope.launch {
                        firstPass?.join()
                        val current = player ?: return@launch
                        if (current.currentMediaItem?.mediaId == mediaId &&
                            current.isPlaying
                        ) {
                            maybeStartStage3Upgrade(current)
                        }
                    }
                }
            }
        }
    }

    /**
     * The body of the second look, run by [lookForBetterCopy] under a single
     * hard [SourceResolver.streamSearchTimeoutMs] ceiling.
     *
     * Split out so the ceiling wraps *everything* that can take time — the
     * duration settle, the search, the audition and the swap — rather than the
     * search alone. The audition in particular used to be bounded only by
     * [UPGRADE_AUDITION_MS], which is longer than most listeners' timeout and
     * was enough on its own to keep the badge up past it.
     */
    /** @return the stream that swapped in, or null when none did. */
    private suspend fun runQualityUpgrade(
        mediaId: String,
        uri: Uri?,
        shelved: SourceStream?,
    ): SourceStream? {
        // A previous visit to this track already did all the expensive
        // parts and lost the swap to a skip. Nothing about the answer has
        // gone stale — the stream is still parked and its bytes are still
        // on disk — so this goes straight to the swap and skips the ten
        // seconds of catalogue searching it would otherwise repeat.
        if (shelved != null) {
            TrackLog.d("BitChord", "re-offering the upgrade already proved for $mediaId")
            NerdStats.onLosslessRaceStart(mediaId)
            val (outcome, reason) = swapIn(mediaId, shelved)
            when (outcome) {
                QualityUpgrade.CandidateOutcome.AUDITION_FAILED,
                QualityUpgrade.CandidateOutcome.CUT_REVERTED ->
                    QualityUpgrade.auditionFailed(
                        mediaId, reason ?: "audition failed",
                    )
                QualityUpgrade.CandidateOutcome.STOPPED,
                QualityUpgrade.CandidateOutcome.CANDIDATE_REFUSED ->
                    // Was dropped silently: shelved loop / blocked
                    // picker candidates for the rest of the track.
                    QualityUpgrade.upgradeStopped(
                        mediaId, reason ?: "swap stopped",
                    )
                QualityUpgrade.CandidateOutcome.SWAPPED -> Unit
            }
            return shelved.takeIf {
                outcome == QualityUpgrade.CandidateOutcome.SWAPPED
            }
        }
        // The runtime the decoder reports is the only measured evidence
        // about what is playing, and everything downstream weighs
        // candidates against it — so it is worth a short wait rather than
        // a null. It is genuinely not known yet at some of the moments
        // this is called from: a queue advance runs its transition before
        // the item it moved onto has finished preparing.
        //
        // Capped to a fraction of the upgrade budget: the settle is patience,
        // not the search, and letting it eat the whole ceiling meant a track
        // slow to report its length was given no time to be searched for at
        // all.
        val settleMs = minOf(DURATION_SETTLE_MS, 1_500L)
            .coerceAtLeast(UPGRADE_PROVE_STEP_MS)
        val playingSeconds = withTimeoutOrNull(settleMs) {
            while (true) {
                val ms = withContext(Dispatchers.Main) {
                    this@PlaybackService.player
                        ?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                        ?.duration
                        ?: 0L
                }
                if (ms > 0) return@withTimeoutOrNull (ms / 1000).toInt()
                delay(UPGRADE_PROVE_STEP_MS)
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        // Re-asked rather than carried down from above, because the wait
        // is long enough for the answer to have changed: the resolver runs
        // on the loader thread and marks a track pending as it opens the
        // source, which for a track being fetched is precisely what has to
        // happen before the decoder can report the runtime waited for just
        // above. Reading the flag from before the wait meant a freshly
        // resolved track arrived here looking un-resolved, was handed to
        // the cached-track path, was refused by it for being pending, and
        // lost its upgrade until the next progress sample came round.
        if (!QualityUpgrade.isPending(mediaId) &&
            (uri == null || !adoptCachedTrack(mediaId, uri, playingSeconds))
        ) {
            return null
        }
        val candidates = withContext(Dispatchers.IO) {
            QualityUpgrade.lookAgainCandidates(mediaId, playingSeconds)
        }
        if (candidates.isEmpty()) return null
        // Audition fall-through: one provider's dead URL tries the
        // next ranked candidate instead of abandoning the upgrade.
        // The gate is rechecked inside swapIn before every swap, so
        // a switch to capped mobile data mid-audition never swaps
        // lossless in, and STOPPED (skip/crossfade) ends the loop so
        // a stale search cannot hijack the new track. The swap
        // itself lands at the exact current position (swapPointFor
        // is re-read at swap time), never a restart to 0:00.
        var lastFailure: String? = null
        var stoppedReason: String? = null
        // Parallel range race at the live position: the serial
        // audition tries the measured-fastest candidate first
        // instead of catalogue order, so a huge slow file cannot
        // block a small fast FLAC behind it.
        val racePositionMs = withContext(Dispatchers.Main) {
            player?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                ?.currentPosition ?: 0L
        }
        // Late join: selection may settle past a slow
        // provider whose FLAC then lands in the shared
        // cache via background drain. If every settled
        // candidate fails its audition, those late rows
        // join the audition list here instead of waiting
        // for a retry/re-arm that may already be settled.
        var swapped: SourceStream? = null
        val triedUrls = mutableSetOf<String>()
        var roundCandidates = candidates
        var rounds = 0
        while (roundCandidates.isNotEmpty() && rounds < 3) {
            rounds++
            triedUrls += roundCandidates.map { it.url }
            // Rebuild: no range race / extra signed-URL opens.
            // Candidates go straight to swap in audition order.
            val raced = roundCandidates
            swapped = QualityUpgrade.tryUpgradeCandidatesCounted(
                raced,
                lastFailureReason = { lastFailure = it },
                lastStoppedReason = { stoppedReason = it },
            ) { candidate, remaining ->
                swapIn(mediaId, candidate, candidatesRemaining = remaining)
            }
            if (swapped != null || stoppedReason != null) break
            val lateTarget = uri?.let { SourceResolver.targetIn(it) }
            val latePlaying = LosslessPolicy.effectivePlayingFormat(
                StreamChoice.of(mediaId)?.format
                    ?: NerdStats.declaredFormat(mediaId),
                NerdStats.measuredFormat(mediaId),
                measuredIsCurrent = audioFormatFor == mediaId,
            )
            roundCandidates = if (
                lateTarget == null || lateTarget.title.isBlank() ||
                !SourceResolver.losslessAllowedNow()
            ) {
                emptyList()
            } else {
                LosslessPolicy.lateJoinCandidates(
                    SourceResolver.cachedLosslessCandidatesNow(
                        lateTarget, latePlaying,
                    ),
                    triedUrls,
                )
            }
            if (roundCandidates.isNotEmpty()) {
                TrackLog.d(
                    "BitChord",
                    "late lossless candidate(s) joined audition " +
                        "for $mediaId: " +
                        roundCandidates.joinToString {
                            it.sourceName ?: "source"
                        },
                    about = mediaId,
                )
                lastFailure = null
            }
        }
        if (swapped == null && lastFailure != null) {
            // The cached candidate URL just failed its
            // audition (expired signed URL is the usual
            // cause): evict it so the retry searches afresh
            // instead of re-auditioning the same dead URL
            // from the picker cache every attempt.
            uri?.let {
                val failedTarget = SourceResolver.targetIn(it)
                if (failedTarget.title.isNotBlank()) {
                    SourceResolver.evictTrackFromCache(
                        failedTarget.title, failedTarget.artist,
                    )
                }
            }
            QualityUpgrade.auditionFailed(mediaId, lastFailure!!)
        } else if (swapped == null && stoppedReason != null) {
            // STOPPED used to leak awaitingAudition state and
            // re-search on every sampler tick; land it explicitly.
            QualityUpgrade.upgradeStopped(mediaId, stoppedReason!!)
        }
        return swapped
    }

    /**
     * Goes looking for a better copy of the playing track because the listener
     * asked for one — the player menu's "Upgrade quality".
     *
     * The way back from a revert, and the only thing that clears one: a track
     * pinned to YouTube's own upload is pinned against the automatic path
     * precisely so a search cannot quietly undo what the listener chose, so the
     * request to search again has to come from the same place the revert did.
     * See [OriginalVersion].
     *
     * Nothing is replaced here, and that is the whole of the design. The
     * obvious version of this rebuilt the reverted item as the ordinary,
     * substitutable entry it would have been queued as, and let the automatic
     * path take it from there. It worked, and it cost two breaks in the audio
     * where the feature only justifies one: the rebuild stopped the track and
     * started it again on the very same YouTube stream, seconds before the
     * upgrade landed and stopped it a second time. The first of those bought
     * nothing — nothing better had even been found yet.
     *
     * So the item is left exactly as it is and the search runs under it. The
     * two things standing in the way of that are handled where they live:
     * [QualityUpgrade.askByHand] exempts a reverted item's rendition marker
     * from the rule that would otherwise read it as "already upgraded", and
     * [QualityUpgrade.upgradedUri] drops `direct_youtube` from the URI it
     * builds, so the swap — when there is something worth swapping to — is
     * served the copy that was found rather than the one being replaced. The
     * listener hears one cut, for the change they asked for.
     */
    private fun upgradeQualityNow() {
        val player = player ?: return
        val mediaId = player.currentMediaItem?.mediaId ?: return
        // Do not charge the manual cooldown for a command that merely arrived
        // while this track's automatic or manual upgrade was already running.
        // The UI disables the row too, but the service is the authoritative
        // boundary for controllers which do not use that UI.
        if (mediaId in NerdStats.racingLossless.value ||
            (upgradeJob?.isActive == true && upgradeFor == mediaId) ||
            QualityUpgrade.isStage3Running(mediaId)
        ) {
            TrackLog.d("BitChord", "manual upgrade ignored for $mediaId: upgrade already running", about = mediaId)
            return
        }
        // Gate closed: exact reason, song keeps playing, and
        // nothing is burned — no cooldown, no cleared settled
        // verdict that the sampler would turn into a lossy-only
        // hunt on a connection that cannot upgrade losslessly.
        val gateReason = AppSettings.losslessGateClosedReason()
        if (gateReason != null) {
            val playingFormat = LosslessPolicy.effectivePlayingFormat(
                StreamChoice.of(mediaId)?.format
                    ?: NerdStats.declaredFormat(mediaId),
                NerdStats.measuredFormat(mediaId),
                measuredIsCurrent = audioFormatFor == mediaId,
            )
            if (playingFormat?.isLossless != true) {
                QualityUpgrade.markGateSettled(mediaId)
                NerdStats.setLosslessUpgradeStatus(mediaId, gateReason)
                return
            }
        }
        val remaining = manualUpgradeThrottle.tryAcquire(SystemClock.elapsedRealtime())
        if (remaining > 0) {
            TrackLog.d(
                "BitChord",
                "manual upgrade ignored for $mediaId: ${remaining}ms cooldown remaining",
                about = mediaId,
            )
            return
        }
        OriginalVersion.unpin(mediaId)
        // A manual retry is a request for the addon's state *now*. In
        // particular, do not replay a successful empty search cached while one
        // of the addon's upstreams was unavailable or reuse an earlier stream
        // URL. Running calls are retained and joined; only completed track
        // answers are discarded. The manifest is intentionally unaffected.
        SourceRegistry.clearCompletedAddonTrackCalls()
        QualityUpgrade.askByHand(mediaId)
        TrackLog.d("BitChord", "upgrade asked for by hand for $mediaId", about = mediaId)
        lookForBetterCopy(player, manual = true)
    }

    /**
     * Decides whether a track nothing resolved is worth a second look, now that
     * the decoder has settled enough to say what it is playing.
     *
     * Two questions that need the player rather than the queue entry:
     *
     *  - **What codec is actually coming out.** A cache entry can already hold
     *    the FLAC a previous session upgraded to, and hunting a lossless copy
     *    of a track that is already lossless buys a break in the audio for
     *    nothing. An unknown codec is not read as "lossy": it means the
     *    renderer has not been configured yet, so the track is left un-adopted
     *    and the progress sampler asks again a few seconds later. A codec the
     *    renderer is reporting for *some other track* gets the same treatment,
     *    and has to, because it is indistinguishable from an answer — see
     *    [audioFormatFor] for what it cost to read one on trust.
     *  - **Whether the listener owns the file.** A downloaded track resolves to
     *    its own copy on disk — see the resolving data source above, which
     *    answers it before the module race is ever reached, so a download has
     *    never been a candidate for substitution. Reproduced here because this
     *    path skips that resolver entirely; without it the second look would
     *    spend data replacing a file the user deliberately saved.
     *
     * @param durationSec the runtime the decoder reports, waited for by the
     *   caller — needed here to turn the size of the cache entry into a
     *   bitrate. See [cachedFloor].
     */
    private suspend fun adoptCachedTrack(mediaId: String, uri: Uri, durationSec: Int?): Boolean {
        val format = withContext(Dispatchers.Main) {
            player
                ?.takeIf { it.currentMediaItem?.mediaId == mediaId && audioFormatFor == mediaId }
                ?.audioFormat
        } ?: return false
        val mime = format.sampleMimeType ?: return false
        // Watch tracks key on `v`; source-backed tracks have no
        // `v` and key on their source track key. Requiring `v`
        // here left every cache-served source-backed track
        // unadopted, so Stage 2 never ran for it.
        val videoId = uri.getQueryParameter("v")
            ?: mediaIdIn(uri)
            ?: return false
        val downloaded = com.music.bitchord.download.Downloads.savedUri(this, videoId) != null
        if (downloaded) return false
        val target = SourceResolver.targetIn(uri)
        val expectedSec = target.durationSec
        if (TrackMatcher.isSevereMismatch(expectedSec, durationSec)) {
            TrackLog.w(
                "BitChord",
                "cached rendition duration mismatch: playing ${durationSec}s vs catalogue ${expectedSec}s for $videoId; discarding cache rendition",
                about = mediaId,
            )
            withContext(Dispatchers.IO) { AudioCache.discardRendition(uri) }
        }
        return QualityUpgrade.adoptUnresolved(
            mediaId = mediaId,
            uri = uri,
            target = target,
            playingMime = mime,
            playing = withContext(Dispatchers.IO) { cachedFloor(uri, format, durationSec) },
        )
    }

    /**
     * How good the bytes already on disk are, in the only terms a track nothing
     * resolved can be measured in.
     *
     * Two measurements, in order of directness:
     *
     *  - **What the decoder says.** `Format.bitrate` is populated for the
     *    containers that carry the field, which for what UMtify plays means
     *    MP4/AAC — the 320kbps copy a module served last session reports itself
     *    exactly.
     *  - **What the cache entry weighs.** Opus in WebM, which is what YouTube
     *    serves and so what most base entries hold, states no bitrate at all;
     *    but the rendition's full length is recorded in the cache index, and
     *    bytes over seconds *is* a bitrate. Slightly high, because container
     *    overhead counts toward the byte total and not toward the audio — which
     *    errs toward leaving the track alone, the right direction for a figure
     *    that decides whether to cut into playing audio.
     *
     * Null only when neither is available: an entry whose content length was
     * never recorded, or a runtime the decoder never reported. That is the old
     * behaviour of this path, and it is now the exception rather than the rule.
     *
     * The codec is deliberately not filled in. [StreamFormat.isLossless] reads
     * it, and a name carried over from the decoder's mime type would have to be
     * translated to be recognised — where being wrong means claiming a cached
     * stream is already lossless and abandoning the upgrade. Only the bitrate
     * is wanted here; [QualityUpgrade.adoptUnresolved] settles the lossless
     * question separately, from the mime type itself.
     */
    private fun cachedFloor(uri: Uri, format: Format, durationSec: Int?): StreamFormat? {
        format.bitrate.takeIf { it != Format.NO_VALUE && it > 0 }?.let {
            return StreamFormat(kbps = it / 1000)
        }
        val seconds = durationSec?.takeIf { it > 0 } ?: return null
        val bytes = AudioCache.contentLengthOf(uri).takeIf { it > 0 } ?: return null
        return StreamFormat(kbps = (bytes * 8 / seconds / 1000).toInt())
    }

    /** Where the playing track stands, read off the player in one hop. */
    private class SwapPoint(
        val item: MediaItem,
        val uri: String,
        val position: Long,
        val duration: Long,
    )

    /**
     * Replaces the playing track's audio with [stream], keeping the position.
     *
     * The break this causes is the whole cost of the feature, so the guards
     * are worth more than the swap is:
     *
     *  - The track must still be the one the search was started for. A skip
     *    during the lookup makes the answer worthless, not merely late.
     *  - There has to be enough of it left to be worth interrupting. Cutting
     *    the last few seconds of a song to improve the last few seconds of a
     *    song is a straight loss.
     *  - **The replacement has to be ready before anything is taken away.**
     *    See [auditionUpgrade]; this is what the break costs, so it is what
     *    the cut is bought against.
     *
     * The mechanism is [MediaItem.buildUpon] with a marked URI rather than a
     * new item: Media3 only rebuilds a media source when the replacement's
     * playback URI differs, so an item rebuilt identically would be accepted
     * and quietly keep playing the old stream.
     */
    /**
     * @return the outcome for audition fall-through: SWAPPED,
     *   AUDITION_FAILED with the exact reason (try the next ranked
     *   candidate), or STOPPED (gate closed, queue moved on,
     *   crossfade, too little track left — never try another).
     */
    private suspend fun swapIn(
        mediaId: String,
        stream: SourceStream,
        /**
         * Stage 3 (16-bit → 24-bit Hi-Res): stricter gate (unmetered
         * only), a throughput proof after the audition, no shelving
         * (a shelved 24-bit copy would be re-offered through Stage 2
         * without that proof), the displaced 16-bit forced stream
         * restored on every non-swap exit, and one more marked
         * generation allowed — the once-per-playback Stage 3 state
         * is the loop guard the generation cap otherwise provides.
         */
        hiResStage3: Boolean = false,
        /** Budget clock for crossfade waits: Stage 2's cap, or Stage 3's. */
        remainingMs: () -> Long = { QualityUpgrade.stage2RemainingMs(mediaId) },
        candidatesRemaining: Int = 1,
    ): Pair<QualityUpgrade.CandidateOutcome, String?> {
        // Network switch mid-search: a lossless copy found on Wi-Fi is
        // not swapped in over capped mobile data. Shelved, so it is
        // re-offered when a lossless connection returns. Stage 3 is
        // never shelved and its gate is stricter: metered data at a
        // Lossless ceiling still refuses the heavy 24-bit file.
        // Tier recheck at swap time: plain Lossless (16-bit only)
        // refuses a stated-24-bit candidate however it was found —
        // shelved under Hi-Res, manual upgrade, or a mid-search tier
        // change. Dropped, not shelved: re-offering it under plain
        // would loop; switching back to Hi-Res re-searches.
        if (!hiResStage3 && !SourceResolver.tierAllowsNow(stream.format)) {
            QualityUpgrade.dropShelved(mediaId)
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Fallback reason: only 24-bit Hi-Res available; " +
                    "Lossless (16-bit) is selected",
            )
            return QualityUpgrade.CandidateOutcome.CANDIDATE_REFUSED to
                "24-bit refused under Lossless (16-bit) tier"
        }
        if (hiResStage3 && !SourceResolver.stage3GateNow()) {
            QualityUpgrade.restoreStage3Forced(mediaId)
            return QualityUpgrade.CandidateOutcome.STOPPED to
                "hi-res gate closed (metered or non-lossless connection)"
        }
        // Atmos is decoupled from the lossless network gate (only
        // the Atmos switch gates it); lossless still shelves here
        // when the gate has closed mid-search.
        if (!hiResStage3 &&
            ((stream.format.isLossless == true &&
                !SourceResolver.losslessAllowedNow()) ||
                (stream.format.isDolbyAtmos &&
                    !wantsDolbyAtmosNow()))
        ) {
            QualityUpgrade.shelve(mediaId, stream)
            val gateReason = AppSettings.losslessGateClosedReason()
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                gateReason
                    ?: "Fallback reason: Dolby Atmos is off; proved copy shelved",
            )
            TrackLog.d("BitChord", "upgrade shelved: lossless not allowed on active network", about = mediaId)
            return QualityUpgrade.CandidateOutcome.STOPPED to
                (gateReason?.removePrefix("Fallback reason: ")
                    ?: "lossless gate closed")
        }
        val at = withContext(Dispatchers.Main) {
            swapPointFor(mediaId, allowHiResSecondSwap = hiResStage3)
        }
            ?: return QualityUpgrade.CandidateOutcome.STOPPED to
                withContext(Dispatchers.Main) {
                    swapPointRefusal(mediaId, hiResStage3)
                }
        if (at.duration > 0 && at.duration - at.position < UPGRADE_MIN_REMAINING_MS) {
            TrackLog.d("BitChord", "upgrade abandoned: only ${at.duration - at.position}ms of the track left")
            return QualityUpgrade.CandidateOutcome.STOPPED to "too little track left"
        }

        // Cheap verify before the cut: one 1KB range probe.
        // A definitive rejection (dead URL, lossy body under a
        // lossless claim) fails this candidate without cutting
        // the audio, tombstones it, and falls through to the
        // next ranked candidate. Inconclusive probes keep the
        // candidate; the swap proof below decides.
        val swapTitle = at.item.mediaMetadata.title?.toString().orEmpty()
        val swapArtist = at.item.mediaMetadata.artist?.toString().orEmpty()
        if (SourceResolver.isFailedCandidate(swapTitle, swapArtist, stream.url)) {
            return QualityUpgrade.CandidateOutcome.AUDITION_FAILED to
                "candidate already failed playback proof"
        }
        val verify = SourceResolver.cheapVerify(stream)
        if (verify.verdict ==
            com.music.bitchord.data.sources.LosslessPolicy
                .ProbeVerdict.REJECTED
        ) {
            SourceResolver.evictCachedCandidate(
                swapTitle, swapArtist, stream.url,
            )
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Fallback reason: ${verify.reason}; trying next candidate",
            )
            return QualityUpgrade.CandidateOutcome.AUDITION_FAILED to
                verify.reason
        }

        val upgradedUri = QualityUpgrade.upgradedUri(at.uri)
        // Whether the rendition entry already holds *this* stream's bytes,
        // asked before [force] overwrites the record of what filled it. True
        // for a shelved upgrade being re-offered, and for a retry of the
        // same URL whose failed audition kept its entry (see
        // [QualityUpgrade.auditionCacheUrlFor]) — throwing either away
        // would mean paying for the same megabytes twice, and keeping it
        // is safe for the one reason the discard exists: the file under
        // that key came from this very URL. A different candidate still
        // discards the entry before writing.
        // Only the parked forced stream with this exact URL proves
        // the entry holds this file. A stale audition-cache URL
        // record must not skip the discard for a new candidate.
        val alreadyFilled =
            QualityUpgrade.forcedStream(Uri.parse(upgradedUri))?.url == stream.url
        // Parked before the audition rather than at the swap: the silent player
        // reaches its bytes through the same resolving data source the real one
        // does, and that is where a marked URI is turned back into a stream.
        // Park under the URI-derived id too: forcedStream
        // derives `v` / source `s`+`t` from the request
        // URI, and a queue mediaId spelling the track
        // differently made the parked FLAC unfindable
        // (resolver served lossy, audition mime-rejected).
        val upgradedUriParsed = Uri.parse(upgradedUri)
        val aliasId = QualityUpgrade.upgradeMediaId(
            videoId = upgradedUriParsed.getQueryParameter("v"),
            sourceConfigId = upgradedUriParsed.getQueryParameter("s"),
            sourceTrackId = upgradedUriParsed.getQueryParameter("t"),
        )
        if (hiResStage3) {
            QualityUpgrade.parkStage3Candidate(mediaId, stream, aliasId)
        } else {
            QualityUpgrade.force(mediaId, stream, aliasId)
        }
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            if (hiResStage3) {
                "Hi-Res check: auditioning ${stream.format.summary} from " +
                    "${stream.sourceName ?: "source"}..."
            } else {
                "Auditioning ${stream.format.summary} from " +
                    "${stream.sourceName ?: "source"}..."
            },
        )
        // Rebuild: direct swap. The old silent-player audition,
        // header warm, stall detectors and throughput proof were
        // the gates that stranded picker-proved FLAC while lossy
        // kept playing. Candidate identity/tier/gate already
        // checked; swap at exact position and let watchUpgrade
        // revert if the stream is dead/wrong. One open, by the
        // real player, like download.
        val discardSettled = if (alreadyFilled) {
            null
        } else {
            withContext(Dispatchers.IO) {
                AudioCache.discardRenditionSettled(
                    Uri.parse(upgradedUri), 2_000L,
                )
            }
        }
        if (LosslessPolicy.discardAbortsSwap(alreadyFilled, discardSettled)) {
            // Locked entry: splicing this candidate into bytes
            // another writer holds corrupts both. Keep playing,
            // shelve/stop with the exact reason, clear the
            // recorded download candidate for the unswapped stream.
            StreamChoice.clearDownloadCandidate(mediaId)
            if (hiResStage3) {
                QualityUpgrade.restoreStage3Forced(mediaId)
            } else {
                QualityUpgrade.shelve(mediaId, stream)
            }
            val reason = "rendition cache entry locked; swap aborted, " +
                "proved copy shelved"
            NerdStats.setLosslessUpgradeStatus(
                mediaId, "Fallback reason: $reason",
            )
            return QualityUpgrade.CandidateOutcome.STOPPED to reason
        }
        val warmedThrough = at.position
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Swapping to ${stream.format.summary} from " +
                "${stream.sourceName ?: "source"}...",
        )

        // There used to be an unconditional five-second hold here, keyed off the
        // track's own position, so that an upgrade arriving with the first note
        // could not cut the song a millisecond in. Its own reasoning said it was
        // "almost always already past by now", and that turned out to be the
        // whole story: by the time this line is reached the search, the stream
        // lookup and the audition have all run, and the audition alone spends
        // seconds on the network. So the guard was not usually deciding to wait
        // — it was adding its five seconds to whatever the swap had already
        // cost, on exactly the tracks that had been quickest to find a better
        // copy. Removed rather than shortened: it is the crossfade grace below
        // that protects the case an upgrade can genuinely spoil, and it does so
        // by asking whether a transition actually happened rather than assuming
        // one might have.
        //
        // Never cut into a crossfade in flight. `replaceMediaItem` tears the
        // session player's source down and rebuilds it — CrossfadeController
        // is either syncing its tail player's position against that same
        // source (arming), riding a ~90ms handoff between the two (lapping),
        // or ramping volume off the incoming track's own position (fading),
        // and all three read a session-player discontinuity as either an
        // unrecognised seek (bail, with an audible ramp-out) or a progress
        // calculation reset to whatever position the new source opens at.
        // Either way the blend breaks rather than merely waits.
        //
        // Bounded so a stuck flag can never leave the upgrade waiting forever;
        // past the timeout this falls through to the same check made again,
        // authoritatively, below — so an unusually long-running crossfade
        // still gets one more look rather than being forced through.
        //
        // This loop is only the coarse wait. [crossfade] is read again inside
        // the `withContext` below with no suspension between that read and
        // `replaceMediaItem` — both run on the same single-threaded Main
        // dispatcher [scope] does — so that second check is the one this
        // logic actually depends on for correctness, not this one.
        // Bounded by the Stage 2 cap as well as the crossfade
        // guard: waiting out a 20s crossfade timeout plus the 5s
        // settle below held the badge, with zero network, for
        // longer than the whole upgrade budget. Past the cap the
        // proved copy is shelved by the authoritative check below
        // and re-offered, instead of the job dying mid-wait.
        val crossfadeWaitCapMs = minOf(
            UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS,
            (remainingMs() - 1_000L).coerceAtLeast(0L),
        )
        var waitedForCrossfade = 0L
        while (withContext(Dispatchers.Main) { crossfade?.isTransitioning() } == true &&
            waitedForCrossfade < crossfadeWaitCapMs
        ) {
            delay(UPGRADE_CROSSFADE_POLL_MS)
            waitedForCrossfade += UPGRADE_CROSSFADE_POLL_MS
        }

        // Nor the instant one ends. The loop above releases on the tick the
        // blend completes, and a swap made there lands its cut a few hundred
        // milliseconds after the incoming track finally stood alone: the
        // listener hears the mix land and the music stop, in that order, which
        // reads as the transition having broken rather than as a track quietly
        // getting better. This is the one delay on this path, and it is why the
        // blanket one above it could go: a hold measured from the track's own
        // start never covered this case anyway, since an Automix hands over at a
        // cue point that can be well past it.
        //
        // Keyed off when a transition last ended rather than off whether the
        // loop above actually waited, so the same grace covers an upgrade
        // shelved by the check below and re-offered moments later — the same
        // swap, the same few seconds after the same blend, arriving by a
        // different route. And nothing is held back on a track nowhere near a
        // transition: the reading is then already long past the grace.
        withContext(Dispatchers.Main) { crossfade?.msSinceTransition() }?.let { since ->
            if (since < UPGRADE_AFTER_CROSSFADE_MS) {
                val settle = minOf(
                    UPGRADE_AFTER_CROSSFADE_MS - since,
                    (remainingMs() - 1_000L).coerceAtLeast(0L),
                )
                if (settle > 0L) {
                    TrackLog.d("BitChord", "upgrade for $mediaId holding ${settle}ms; a transition just ended")
                    delay(settle)
                }
            }
        }

        var swapped = false
        var swapStopReason: String? = null
        var stage3GateClosedAtSwap = false
        var proofOutcome: CompletableDeferred<ProofOutcome>? = null
        withContext(Dispatchers.Main) {
            val now = swapPointFor(mediaId, allowHiResSecondSwap = hiResStage3)
            if (crossfade?.isTransitioning() == true) {
                // Caught right before the swap that would have broken it —
                // everything spent proving this stream is still worth keeping
                // for next time rather than throwing away, exactly like the
                // "queue moved on" case just below.
                if (hiResStage3) {
                    QualityUpgrade.restoreStage3Forced(mediaId)
                } else {
                    QualityUpgrade.shelve(mediaId, stream)
                }
                swapStopReason = "crossfade still running; proved copy shelved"
                TrackLog.d("BitChord", "upgrade for $mediaId shelved: a crossfade was still running")
                return@withContext
            }
            if (AppSettings.isManualOfflineMode.value) {
                // Manual Offline Mode landed while the upgrade was being
                // proved: swapping an online stream in now would
                // re-insert exactly what the prune removed.
                if (hiResStage3) {
                    QualityUpgrade.restoreStage3Forced(mediaId)
                } else {
                    QualityUpgrade.shelve(mediaId, stream)
                }
                swapStopReason = "offline mode on; proved copy shelved"
                TrackLog.d("BitChord", "upgrade for $mediaId shelved: Offline Mode is on")
                return@withContext
            }
            if (now == null) {
                // The queue moved on between the upgrade being proved and the
                // swap being made — a skip, or a track that ran out. Everything
                // this cost is still in hand, so it goes on the shelf rather
                // than in the bin; see [QualityUpgrade.shelve]. Logged because
                // this used to be the one exit here that left no trace at all,
                // and from the logs "found a FLAC, cached it, swapped nothing"
                // was indistinguishable from never having looked.
                if (hiResStage3) {
                    QualityUpgrade.restoreStage3Forced(mediaId)
                } else {
                    QualityUpgrade.shelve(mediaId, stream)
                }
                swapStopReason = "queue moved on; proved copy shelved"
                TrackLog.d("BitChord", "upgrade for $mediaId proved but the queue moved on; shelved")
                return@withContext
            }
            val player = player ?: return@withContext
            if (now.duration > 0 && now.duration - now.position < UPGRADE_MIN_REMAINING_MS) {
                TrackLog.d("BitChord", "upgrade abandoned: only ${now.duration - now.position}ms of the track left")
                swapStopReason = "too little track left"
                if (hiResStage3) {
                    QualityUpgrade.restoreStage3Forced(mediaId)
                } else {
                    QualityUpgrade.forget(mediaId)
                }
                return@withContext
            }
            // The parked stream can be taken away underneath a swap in flight:
            // a playback failure on the *old* stream runs [recoverFrom], which
            // forgets the pending upgrade along with everything else it clears.
            // Swapping onto a marked URI with nothing parked behind it would
            // send the resolver off to find a stream of its own and write it
            // into the rendition entry the audition just filled — two files,
            // one key, which is the corruption the audition exists to avoid.
            if (QualityUpgrade.forcedStream(Uri.parse(upgradedUri)) == null) {
                swapStopReason = "swap refused: parked stream dropped"
                TrackLog.d("BitChord", "upgrade abandoned: its stream was dropped while it was being proved")
                return@withContext
            }
            // Not fatal, just slower than intended, and worth being able to see
            // in a log: the audition buffers ahead of a moving target and can
            // only lose that race on a connection that is barely keeping up.
            if (now.position > warmedThrough) {
                TrackLog.d(
                    "BitChord",
                    "upgrade landing at ${now.position}ms, past the ${warmedThrough}ms warmed for it",
                )
            }

            // Read before the swap overwrites it — see [watchUpgrade]'s
            // NerdStats cleanup for why the pre-upgrade claim has to be
            // captured here rather than looked up again on revert.
            val previousFormat = NerdStats.declaredFormat(mediaId)
            // The pre-swap source, captured with its format as one
            // candidate. Deriving it at revert time from
            // StreamChoice named the *upgrade* (Qobuz) over the
            // restored AAC stream — the stale-source pill.
            // Recorded source first: during a Stage 3 audition
            // the parked 24-bit candidate already sits in
            // `forced` behind the marked URI, so deriving the
            // name from the item would name the upgrade again.
            val previousSource = NerdStats.exactSourceFor(mediaId)
                ?: NerdStats.sourceFor(mediaId)
                ?: if (!hiResStage3) currentSourceName(mediaId, now.item) else null
            // No volume dip in Bit-Perfect mode: the swap hard-cuts at unity.
            val shouldRampSwap = crossfade?.isTransitioning() != true && player.isPlaying &&
                !isBitPerfectEffective()
            val swapTargetVolume = if (shouldRampSwap) {
                player.volume.takeIf { it > 0f } ?: savedTargetVolume.takeIf { it > 0f } ?: 1f
            } else {
                0f
            }
            var rampReachedSilence = false
            if (shouldRampSwap) {
                // Ultra-short 20ms dip to 0f at the swap frame, so the decoder
                // hand-off is click-free without being audible as a gap.
                try {
                    for (i in 1..UPGRADE_SWAP_RAMP_STEPS) {
                        if (player.currentMediaItem?.mediaId != mediaId) break
                        player.volume = (
                            swapTargetVolume * (1f - i.toFloat() / UPGRADE_SWAP_RAMP_STEPS)
                            ).coerceIn(0f, 1f)
                        delay(UPGRADE_SWAP_RAMP_STEP_MS)
                    }
                    player.volume = 0f
                    rampReachedSilence = true
                } finally {
                    // The hard upgrade timeout can land inside one of those
                    // delays. Leaving the player at whatever the last step set
                    // would turn "no upgrade" into "quiet track", so the
                    // volume goes back unless the ramp actually reached
                    // silence and the swap is about to take over from it.
                    if (!rampReachedSilence && !isFadingOutToPause && player.playWhenReady) {
                        player.volume = swapTargetVolume
                    }
                }
            }
            val swapTargetNow = swapPointFor(mediaId, allowHiResSecondSwap = hiResStage3)
            if (swapTargetNow == null || crossfade?.isTransitioning() == true) {
                if (shouldRampSwap && !isFadingOutToPause && player.playWhenReady) {
                    player.volume = swapTargetVolume
                }
                if (hiResStage3) {
                    QualityUpgrade.restoreStage3Forced(mediaId)
                } else {
                    QualityUpgrade.shelve(mediaId, stream)
                }
                return@withContext
            }
            // Last gate recheck, no suspension between it and the
            // swap: a handover to metered data during the audition
            // must not land a 50-125 MB stream on the data plan.
            if (hiResStage3 && !SourceResolver.stage3GateNow()) {
                if (shouldRampSwap && !isFadingOutToPause && player.playWhenReady) {
                    player.volume = swapTargetVolume
                }
                QualityUpgrade.restoreStage3Forced(mediaId)
                stage3GateClosedAtSwap = true
                return@withContext
            }
            swappingMediaId = mediaId
            swapCutAt = SystemClock.elapsedRealtime()
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Swapping to ${stream.format.summary} at " +
                    "${swapTargetNow.position / 1000}s...",
            )
            val upgradedMetadata = swapTargetNow.item.mediaMetadata.buildUpon()
                .setExtras(Bundle(swapTargetNow.item.mediaMetadata.extras ?: Bundle()).apply {
                    putBoolean(EXTRA_QUALITY_UPGRADED, true)
                })
                .build()
            // The renderer still names the outgoing codec until
            // it decodes the incoming stream; same mediaId means
            // audioFormatFor would keep vouching for the old
            // format and proof would revert a healthy FLAC as
            // lossy. Clear it: unmeasured until a post-swap
            // format event stamps it again.
            audioFormatFor = null
            currentAudioInputFormat = null
            val swapWasPlaying = player.playWhenReady
            player.replaceMediaItem(
                player.currentMediaItemIndex,
                swapTargetNow.item.buildUpon()
                    .setUri(upgradedUri)
                    .setMediaMetadata(upgradedMetadata)
                    .withResolvedStreamType(stream.url, stream.mimeType)
                    .build(),
            )
            val upgradedSourceName = stream.sourceConfigId?.let { SourceRegistry.config(it)?.displayName }
                ?: stream.sourceName
                ?: "UMtify"
            val recordedStream = stream.copy(sourceName = upgradedSourceName)
            player.seekTo(player.currentMediaItemIndex, swapTargetNow.position)
            player.prepare()
            // Re-assert the playing intent captured before the
            // cut: replace+prepare must never leave a playing
            // track parked on the Play glyph.
            if (player.playWhenReady != swapWasPlaying) {
                player.playWhenReady = swapWasPlaying
            }
            QualityUpgrade.unshelve(mediaId)
            swapped = true
            // Honest status: swapped-in is not proved. Source,
            // download candidate and onSwapSuccess are recorded
            // only when watchUpgrade proves cushion, rate and
            // codec; until then the pipeline says proving.
            NerdStats.setLosslessUpgradeStatus(
                mediaId,
                "Swapped to ${stream.format.summary} from " +
                    "$upgradedSourceName; proving playback...",
            )
            TrackLog.d("BitChord", "upgraded to ${stream.format.summary} at ${swapTargetNow.position}ms ($upgradedSourceName)")
            watchUpgrade(
                mediaId,
                SwapProofContext(
                    previousUri = swapTargetNow.uri,
                    swapPositionMs = swapTargetNow.position,
                    previousDurationMs = swapTargetNow.duration,
                    previousFormat = previousFormat,
                    previousSource = previousSource,
                    wasPlaying = swapWasPlaying,
                    volumeBefore = if (shouldRampSwap) {
                        swapTargetVolume
                    } else {
                        player.volume.takeIf { it > 0f } ?: 1f
                    },
                    upgradedUri = upgradedUri,
                    streamUrl = stream.url,
                    stream = stream,
                    recordedStream = recordedStream,
                    hiResStage3 = hiResStage3,
                    title = swapTitle,
                    artist = swapArtist,
                ).also { proofOutcome = it.outcome },
            )
            if (shouldRampSwap) {
                try {
                    for (i in 1..UPGRADE_SWAP_RAMP_STEPS) {
                        if (isFadingOutToPause || !player.playWhenReady) break
                        player.volume = (
                            swapTargetVolume * (i.toFloat() / UPGRADE_SWAP_RAMP_STEPS)
                            ).coerceIn(0f, 1f)
                        delay(UPGRADE_SWAP_RAMP_STEP_MS)
                    }
                } finally {
                    if (!isFadingOutToPause && player.playWhenReady) {
                        player.volume = swapTargetVolume
                    }
                }
            }
            // Lossy-swap follow-up and analysis-head warmRange
            // run only after watchUpgrade proves the swap.
            // proves the swap: a second writer racing the player's
            // first open of the upgraded entry could lock/splice it.
        }
        if (!swapped) {
            return when {
                stage3GateClosedAtSwap ->
                    QualityUpgrade.CandidateOutcome.STOPPED to
                        "hi-res gate closed (metered or non-lossless connection)"
                else -> QualityUpgrade.CandidateOutcome.STOPPED to
                    (swapStopReason ?: "swap did not land")
            }
        }
        // Direct swap fall-through: the candidate is not a
        // success until proof passes. A failed proof reverts
        // to the previous stream (watchUpgrade/revertSwap)
        // and this returns AUDITION_FAILED so the caller tries
        // the next ranked candidate instead of settling on
        // the revert. Queue-moved-on stops the loop.
        return when (val outcome = proofOutcome?.await()) {
            is ProofOutcome.Proved, null ->
                QualityUpgrade.CandidateOutcome.SWAPPED to null
            is ProofOutcome.Reverted ->
                QualityUpgrade.CandidateOutcome.CUT_REVERTED to
                    outcome.reason
            is ProofOutcome.Stopped ->
                QualityUpgrade.CandidateOutcome.STOPPED to outcome.reason
        }
    }

    /** Main thread. Null unless [mediaId] is still current and has another upgrade slot. */
    private fun swapPointFor(
        mediaId: String,
        allowHiResSecondSwap: Boolean = false,
    ): SwapPoint? {
        val player = player ?: return null
        val item = player.currentMediaItem ?: return null
        if (item.mediaId != mediaId) return null
        val uri = item.localConfiguration?.uri?.toString() ?: return null
        // One mid-track lossy improvement (typically Opus → JioSaavn) must not
        // prevent the requested lossless copy from replacing it. Two marked
        // URIs get distinct cache entries through [QualityUpgrade.upgradedUri].
        // Stage 3 is the one further generation allowed past that
        // (lossy → 16-bit → 24-bit, or 16-bit → 24-bit): its
        // once-per-playback state is the loop guard, and each
        // generation still gets its own cache entry.
        // Generation cap, repaired for restored queues: a
        // `q=hifi-2` item with nothing parked behind it
        // (previous process, lossy playing from cache) may
        // swap again onto the next generation instead of
        // returning null forever as a silent "queue moved
        // on". With a stream parked, the cap still holds.
        val marker = item.localConfiguration?.uri
            ?.getQueryParameter(QualityUpgrade.MARKER)
        if (QualityUpgrade.generationBlocksSwap(
                marker = marker,
                forcedPresent = QualityUpgrade.forcedOnly(mediaId) != null ||
                    item.localConfiguration?.uri?.let {
                        QualityUpgrade.forcedStream(it)
                    } != null,
                allowHiResSecondSwap = allowHiResSecondSwap,
            )
        ) {
            return null
        }
        // A track the listener is holding on YouTube's own upload is not a
        // candidate for anything, whatever was already in flight for it. The
        // revert can land in the middle of a hunt — that is when the "Upgrading
        // quality" badge makes it most tempting to press — and the search
        // behind it neither knows nor can be told.
        //
        // The pin is the test rather than the item's `direct_youtube`, because
        // those two come apart in exactly the case this must not block: an
        // upgrade asked for by hand leaves the reverted item in place and
        // unpins the track, and swapping against that item is the whole point.
        // See [OriginalVersion] and [QualityUpgrade.askByHand].
        if (OriginalVersion.isPinned(mediaId)) {
            TrackLog.d("BitChord", "no swap for $mediaId: it is held on the original", about = mediaId)
            return null
        }
        return SwapPoint(
            item,
            uri,
            player.currentPosition,
            // player.duration is unset until the old stream is
            // READY. Unknown (0) skips only the duration-agree
            // check; catalogue metadata length must not stand
            // in for the actual previous stream, or a
            // trim/live length difference reverts a healthy
            // swap.
            player.duration.takeIf { it > 0 } ?: 0L,
        )
    }

    /**
     * Why [swapPointFor] refused, exactly — "queue moved
     * on" used to cover the generation cap, the original
     * pin and a missing URI alike, so a restored
     * `q=hifi-2` item looked like a skip that never
     * happened. Main thread.
     */
    private fun swapPointRefusal(
        mediaId: String,
        allowHiResSecondSwap: Boolean = false,
    ): String {
        val player = player ?: return "queue moved on (no player)"
        val item = player.currentMediaItem
            ?: return "queue moved on (no current item)"
        if (item.mediaId != mediaId) return "queue moved on"
        val uri = item.localConfiguration?.uri
            ?: return "swap refused: queue item has no URI"
        if (OriginalVersion.isPinned(mediaId)) {
            return "swap refused: track held on the original version"
        }
        val marker = uri.getQueryParameter(QualityUpgrade.MARKER)
        if (QualityUpgrade.generationBlocksSwap(
                marker = marker,
                forcedPresent = QualityUpgrade.forcedOnly(mediaId) != null ||
                    QualityUpgrade.forcedStream(uri) != null,
                allowHiResSecondSwap = allowHiResSecondSwap,
            )
        ) {
            return "swap refused: upgrade generation cap " +
                "(item already q=$marker with a parked stream)"
        }
        return "queue moved on"
    }

    /**
     * Proves the upgraded stream on a second, silent player before a note of
     * the one playing is touched.
     *
     * This is the difference between a swap that is heard and one that is not.
     * `replaceMediaItem` + `prepare` tears the old source down first and builds
     * the new one from nothing: a connection to the CDN, a container header, a
     * range request for wherever the seek lands, a decoder configured, and only
     * then audio. Measured on this device that ran to about a second of silence
     * every time, and the whole of it was spent doing work that had no reason to
     * wait for the music to stop.
     *
     * So it doesn't. A throwaway player opens the same upgraded URI, seeked to
     * where the listener is, and fills the *same on-disk cache entry* the real
     * player will read from — [QualityUpgrade.MARKER] keys that entry apart from
     * the rendition being replaced, which is what makes this safe. When the swap
     * finally happens the bytes are already local, the container is already
     * known to parse, and what is left is a decoder init. The old stream plays
     * through all of it.
     *
     * The second thing it buys is that a failed upgrade stops costing anything.
     * Every way this can go wrong — a dead URL, a 403, a truncated body, a
     * catalogue that matched the wrong cut of the song, a source that promised
     * FLAC and serves Opus — now happens to a player nobody is listening to, and
     * the answer is simply that no swap occurs. Before, all of them were
     * discovered *after* the audio had been cut, and cost a break, several
     * seconds of silence in `STATE_BUFFERING`, and a second break putting the
     * old stream back. See [watchUpgrade], which is now the backstop for this
     * rather than the first line of defence.
     *
     * Silent by construction rather than by volume: with `playWhenReady` false
     * the renderers are enabled and decode — which is all the proof needed —
     * but nothing is started and no second `AudioTrack` is ever opened. It takes
     * no audio focus and backs no session, so nothing else in the app can see it.
     *
     * @return how far into the track the upgrade is buffered and ready, or null
     *   if it never got there.
     */
    /**
     * Audition outcome: buffered-through position, or the exact
     * failure. [bytesLoaded]/[elapsedMs] are the audition player's
     * own delivery measurement (header warm excluded) — Stage 3's
     * throughput proof reads them.
     */
    private class AuditionResult(
        val warmedThrough: Long?,
        val failureReason: String? = null,
        val bytesLoaded: Long = 0L,
        val elapsedMs: Long = 0L,
        /** Progress samples for Stage 3's dip-excluded throughput proof. */
        val samples: List<LosslessPolicy.ThroughputSample> = emptyList(),
        /**
         * The candidate was never auditioned (the cache entry
         * stayed locked through the settle budget): it must not
         * be evicted or tombstoned as if it had failed.
         */
        val untried: Boolean = false,
    )

    private suspend fun auditionUpgrade(
        mediaId: String,
        at: SwapPoint,
        upgradedUri: String,
        stream: SourceStream,
        renditionAlreadyFilled: Boolean,
        timeoutMs: Long = UPGRADE_AUDITION_MS,
        hiResStage3: Boolean = false,
    ): AuditionResult = try {
        auditionUpgradeClaimed(
            mediaId, at, upgradedUri, stream,
            renditionAlreadyFilled, timeoutMs, hiResStage3,
        )
    } catch (failure: Exception) {
        // A cancelled warm now propagates its cancellation
        // instead of being swallowed by the cache writer, so
        // the auditioning claim must be released here too --
        // the claimed body only ends it on paths it returns
        // from. Idempotent: paths that already ended it (the
        // audition loop's finally) remove an absent entry.
        QualityUpgrade.endAudition(mediaId)
        throw failure
    }

    private suspend fun auditionUpgradeClaimed(
        mediaId: String,
        at: SwapPoint,
        upgradedUri: String,
        stream: SourceStream,
        renditionAlreadyFilled: Boolean,
        timeoutMs: Long = UPGRADE_AUDITION_MS,
        hiResStage3: Boolean = false,
    ): AuditionResult {
        // Serialize against the other decoders: wait (bounded)
        // for no crossfade, no analyzer decode, and a ready
        // active player before opening a third decoder. The
        // wait is outside the audition allowance and capped by
        // AuditionGate, so it delays the proof by seconds at
        // most and never vetoes the upgrade.
        var waitedMs = 0L
        while (true) {
            val defer = withContext(Dispatchers.Main) {
                AuditionGate.shouldDefer(
                    crossfadeTransitioning =
                        crossfade?.isTransitioning() == true,
                    analyzerRunning = trackAnalyzer.isAnalysingAny(),
                    activePlayerReady =
                        player?.playbackState == Player.STATE_READY,
                    waitedMs = waitedMs,
                )
            }
            if (!defer) break
            delay(AuditionGate.POLL_MS)
            waitedMs += AuditionGate.POLL_MS
        }
        if (waitedMs > 0L) {
            TrackLog.d(
                "BitChord",
                "audition for $mediaId deferred ${waitedMs}ms " +
                    "for a stable decoder stack",
                about = mediaId,
            )
        }
        QualityUpgrade.beginAudition(mediaId)
        // Bytes actually read, since bufferedPosition can run far ahead of them on DASH.
        val meter = CountingBandwidthMeter(DefaultBandwidthMeter.getSingletonInstance(this))
        // The candidate's slice clock starts at the discard, not
        // after the warm: discard-settle, warm and audition are
        // one budget. An ordinary header warm spends from the
        // reserve auditionTimeoutWithinCap held back; a
        // range-ignoring contiguous fill spends from the slice
        // itself (see LosslessPolicy.auditionLeftAfterWarmMs), so
        // warm plus audition can never be two slices inside the
        // job deadline.
        val sliceStartedAt = SystemClock.elapsedRealtime()
        val rangeIgnoring = SourceResolver.isRangeIgnoring(stream.url)
        // A clean entry first, because `#hifi` names a *slot* and not a
        // file. Every audition is a fresh candidate — a different catalogue,
        // a different master, a different length — and anything left under
        // that key by an earlier attempt at the same track belongs to a
        // different one of those. Media3 will happily read the two as one
        // stream, which is how a whole contiguous 32MB entry ended up
        // decoding to this:
        //
        // ```
        //   Target buffer size reached with less than 500ms of buffered media
        //   IllegalStateException: Playback stuck buffering and not loading
        // ```
        //
        // — a spliced file that cost the swap, the recovery, and seven
        // seconds of silence. The cost of being wrong the other way is one
        // re-download of a track being upgraded twice in a session, which
        // is why a re-offered upgrade is exempt: there the bytes under the
        // key are known to have come from the URL about to be used again.
        val discardOk = if (renditionAlreadyFilled) {
            true
        } else {
            // Verified, waiting out whoever holds the entry: a
            // timed-out warm writer of ours first, then the
            // previous audition player's asynchronous release,
            // retrying the discard inside one bounded budget.
            // Proceeding on a failed discard writes this
            // candidate into the stale entry — the splice
            // corruption — and failing it after three fixed
            // 150ms retries evicted a candidate never tried.
            withContext(Dispatchers.IO) {
                AudioCache.discardRenditionSettled(
                    Uri.parse(upgradedUri),
                    LosslessPolicy.discardSettleBudgetMs(timeoutMs),
                )
            }
        }
        if (discardOk) {
            // From here the entry holds this URL's bytes
            // (or is empty awaiting them): a same-URL
            // retry may reuse it, a different candidate
            // discards it above.
            QualityUpgrade.noteAuditionCache(mediaId, stream.url)
        } else {
            QualityUpgrade.endAudition(mediaId)
            return AuditionResult(
                null,
                "cache rendition locked by a live reader; " +
                    "refusing to splice ${stream.format.summary} " +
                    "into the stale entry",
                untried = true,
            )
        }
        // Then the opening, on its own, because the audition will not cache
        // it: a progressive source parses the container from byte zero and
        // then *seeks away*, leaving behind only the handful of bytes it
        // read before jumping. The real player has to parse the same header
        // from scratch after the swap, and it was reaching the network to do
        // it — the one read nothing can start without. Ahead of the audition
        // rather than beside it, since Media3 locks a cache entry to a
        // single writer.
        // Fewer signed-URL opens: an already-filled entry
        // needs no warm open at all, and at position zero the
        // audition loads the opening itself. A range-ignoring
        // server gets one contiguous fill from byte 0 to
        // past the swap point (the bytes a seek would
        // otherwise download-and-discard), so the audition
        // and the swap both read cache.
        val contiguousFill = rangeIgnoring && at.position > 0
        val fillKbps = LosslessPolicy.effectiveKbps(stream)
        // Bytes from byte 0 to the swap point, and to eight
        // seconds past it: the fill target. Zero swapBytes when
        // no rate is stated -- the fill is then header-only and
        // the audition seek is the proof, as before.
        val swapBytes = if (fillKbps != Int.MAX_VALUE) {
            fillKbps.toLong() * at.position / 8L
        } else {
            0L
        }
        val fillTargetBytes = if (contiguousFill && fillKbps != Int.MAX_VALUE) {
            val pastSwap = fillKbps.toLong() * (at.position + 8_000L) / 8L
            val capped = stream.format.sizeBytes
                ?.takeIf { it > 0 }
                ?.let { minOf(pastSwap, it) }
                ?: pastSwap
            maxOf(capped, UPGRADE_HEADER_BYTES)
        } else {
            UPGRADE_HEADER_BYTES
        }
        val spentBeforeWarmMs =
            SystemClock.elapsedRealtime() - sliceStartedAt
        // One slice for warm plus audition. The fill cap leaves
        // the audition reserve inside the slice; it used to be
        // the whole slice, with a second whole slice auditioning
        // after it, so the job deadline cancelled the tail and
        // the candidate settled as a search timeout.
        val warmTimeoutMs = if (contiguousFill) {
            LosslessPolicy.rangeIgnoringWarmTimeoutMs(
                timeoutMs, spentBeforeWarmMs,
            )
        } else {
            LosslessPolicy.headerWarmTimeoutMs(timeoutMs)
        }
        val warmStartedAt = SystemClock.elapsedRealtime()
        val warmed = if (!LosslessPolicy.headerWarmNeeded(
                at.position, renditionAlreadyFilled,
            )
        ) {
            true
        } else if (warmTimeoutMs <= 0L) {
            null
        } else {
            // A warm timeout cancels the writer and does not
            // return until it has stopped and released the entry
            // (AudioCache.warmRange ownership), so the audition
            // below never opens against a lock the warm still
            // holds, and the prefix measured after it is final.
            withTimeoutOrNull(warmTimeoutMs) {
                AudioCache.warmRange(
                    Uri.parse(upgradedUri), 0, fillTargetBytes,
                    skipLockProbe = true,
                )
                true
            }
        }
        val warmElapsedMs = SystemClock.elapsedRealtime() - warmStartedAt
        // The contiguous prefix actually on disk, counted: it is
        // delivery already proved, first byte already arrived,
        // and bytes the audition reads from cache rather than
        // re-proving over the network.
        val prefixBytes = withContext(Dispatchers.IO) {
            AudioCache.cachedPrefixBytes(
                Uri.parse(upgradedUri), fillTargetBytes,
            )
        }
        val spentMs = SystemClock.elapsedRealtime() - sliceStartedAt
        val auditionLeftMs = LosslessPolicy.auditionLeftAfterWarmMs(
            sliceMs = timeoutMs,
            spentMs = spentMs,
            rangeIgnoring = contiguousFill,
        )
        if (warmed == null) {
            TrackLog.d(
                "BitChord",
                "header warm for $mediaId timed out after ${warmTimeoutMs}ms " +
                    "(writer stopped in ${warmElapsedMs}ms, prefix " +
                    "${prefixBytes}B of ${fillTargetBytes}B); auditioning " +
                    "${stream.format.summary} with ${auditionLeftMs}ms left",
                about = mediaId,
            )
        }
        if (contiguousFill && warmed == null &&
            !LosslessPolicy.rangeIgnoringFillCanReachSwap(
                prefixBytes = prefixBytes,
                swapBytes = swapBytes,
                fillElapsedMs = warmElapsedMs,
                auditionLeftMs = auditionLeftMs,
            )
        ) {
            // The seek would download-and-discard the same
            // missing bytes at the rate the fill just measured,
            // and cannot reach the swap point in the time left.
            // Fail with that exact reason and fall through to
            // the next candidate instead of burning the reserve
            // skipping.
            QualityUpgrade.endAudition(mediaId)
            return AuditionResult(
                null,
                "range-ignoring server: contiguous fill reached " +
                    "${prefixBytes}B of ${swapBytes}B to the swap " +
                    "point in ${warmElapsedMs}ms; cannot reach it " +
                    "in the ${auditionLeftMs}ms left " +
                    "(${stream.format.summary})",
                bytesLoaded = prefixBytes,
                elapsedMs = spentMs,
            )
        }
        // Throughput clock starts here, after the warm: charging
        // the header fetch to the delivery rate would refuse
        // connections that carry the file itself comfortably.
        // The slice clock above already charged the warm to the
        // budget; only the rate measurement excludes it.
        val startedAt = sliceStartedAt
        val auditionStartedAt = SystemClock.elapsedRealtime()
        val audition = withContext(Dispatchers.Main) {
            buildAuditionPlayer(meter).apply {
                setMediaItem(
                    at.item.buildUpon()
                        .setUri(upgradedUri)
                        .withResolvedStreamType(stream.url, stream.mimeType)
                        .build(),
                )
                seekTo(at.position)
                prepare()
            }
        }
        var failureReason: String? = null
        var readyAtMs = 0L
        val samples = mutableListOf<LosslessPolicy.ThroughputSample>()
        val warmedThrough: Long?
        try {
            // What is left of the slice after discard and warm
            // (auditionLeftAfterWarmMs): the full window for an
            // ordinary candidate, the reserve remainder for a
            // range-ignoring fill that spent its share loading.
            var lastBytesSeen = meter.bytes.get()
            var lastBufferedSeen = -1L
            var lastProgressAtMs = SystemClock.elapsedRealtime()
            var lastBufferedProgressAtMs = auditionStartedAt
            // First byte of this candidate, warm included: a
            // contiguous prefix already on disk is delivery
            // proved, so the no-first-byte clock must not kill
            // the audition for a byte that already arrived.
            // Until it arrives the audition window is the only
            // bound — slow TTFB is not a stall.
            var firstByteAtMs: Long? =
                if (prefixBytes > 0L) auditionStartedAt else null
            warmedThrough = withTimeoutOrNull(auditionLeftMs) {
                while (true) {
                    val verdict = withContext(Dispatchers.Main) {
                        auditionVerdict(
                            audition, at.duration, stream,
                            // Counted fill: the warm prefix is
                            // loaded bytes, not bytes to re-prove.
                            // max, not sum -- the audition re-reads
                            // the prefix from cache and the meter
                            // counts those reads too.
                            maxOf(meter.bytes.get(), prefixBytes),
                            at.position,
                            hiResStage3 = hiResStage3,
                            livePositionMs = player
                                ?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                                ?.currentPosition ?: at.position,
                        )
                    }
                    run {
                        val bufferedTo = when (verdict) {
                            is Audition.Ready -> verdict.bufferedTo
                            is Audition.Waiting -> verdict.bufferedTo
                            is Audition.Rejected -> -1L
                        }
                        samples += LosslessPolicy.ThroughputSample(
                            elapsedMs = SystemClock.elapsedRealtime() - auditionStartedAt,
                            bytesLoaded = meter.bytes.get(),
                            bufferedAdvanceMs =
                                (bufferedTo - at.position).coerceAtLeast(0L),
                        )
                    }
                    when (verdict) {
                        is Audition.Ready -> {
                            readyAtMs = SystemClock.elapsedRealtime()
                            return@withTimeoutOrNull verdict.bufferedTo
                        }
                        is Audition.Rejected -> {
                            TrackLog.w("BitChord", "upgrade dropped before it was heard: ${verdict.why}")
                            failureReason = verdict.why
                            return@withTimeoutOrNull null
                        }
                        is Audition.Waiting -> {
                            // Stall detection, progress-based: any
                            // byte or buffer movement resets the
                            // clock, and the clock only exists after
                            // the first byte. A candidate that then
                            // stops moving for the full stall
                            // allowance is dead — fail it and fall
                            // through to the next FLAC instead of
                            // burning the whole window. Before the
                            // first byte, slow TTFB is bounded by
                            // the audition window alone: the old 3s
                            // detector killed bursty/throttled
                            // candidates inside their stated
                            // 10-30s load window, every track.
                            val bytesNow = meter.bytes.get()
                            val nowMs = SystemClock.elapsedRealtime()
                            val bufferedProgressed =
                                verdict.bufferedTo > lastBufferedSeen
                            if (bufferedProgressed) {
                                lastBufferedProgressAtMs = nowMs
                            }
                            val progressed = bytesNow > lastBytesSeen ||
                                bufferedProgressed
                            if (progressed) {
                                if (firstByteAtMs == null && bytesNow > 0L) {
                                    firstByteAtMs = nowMs
                                }
                                lastBytesSeen = bytesNow
                                lastBufferedSeen = verdict.bufferedTo
                                lastProgressAtMs = nowMs
                            }
                            // Bytes alone are not progress forever:
                            // an unnoted range-ignoring server
                            // delivers megabytes the seek discards,
                            // byte progress kept resetting the stall
                            // clock, and the slice burned with the
                            // buffered position never moving. Note
                            // it so the retry fills contiguously,
                            // and fall through now.
                            if (StreamContainer.manifestMimeOf(stream.url) == null &&
                                LosslessPolicy.auditionSkipBurnSuspected(
                                    bytesLoaded = bytesNow,
                                    bufferedToMs = verdict.bufferedTo,
                                    swapPointMs = at.position,
                                    kbps = fillKbps,
                                    firstByteAtMs = firstByteAtMs,
                                    lastBufferedProgressAtMs =
                                        lastBufferedProgressAtMs,
                                    nowMs = nowMs,
                                )
                            ) {
                                SourceResolver.noteRangeIgnoring(stream.url)
                                failureReason =
                                    "range-ignoring server: ${bytesNow}B " +
                                        "delivered with buffered position " +
                                        "stuck at ${verdict.bufferedTo}ms " +
                                        "for ${LosslessPolicy.AUDITION_STALL_MS}ms; " +
                                        "seek is discarding bytes before " +
                                        "the swap point " +
                                        "(${stream.format.summary})"
                                return@withTimeoutOrNull null
                            }
                            if (!progressed &&
                                LosslessPolicy.auditionNoFirstByte(
                                    firstByteAtMs, auditionStartedAt, nowMs,
                                    auditionLeftMs,
                                )
                            ) {
                                failureReason =
                                    "no first byte in " +
                                        "${minOf(LosslessPolicy.AUDITION_NO_FIRST_BYTE_MS, auditionLeftMs)}ms " +
                                        "(${stream.format.summary})"
                                return@withTimeoutOrNull null
                            }
                            if (!progressed &&
                                LosslessPolicy.auditionStalled(
                                    firstByteAtMs, lastProgressAtMs, nowMs,
                                )
                            ) {
                                failureReason =
                                    "audition stalled: no bytes/buffer progress for " +
                                        "${LosslessPolicy.AUDITION_STALL_MS}ms " +
                                        "after first byte (${stream.format.summary})"
                                return@withTimeoutOrNull null
                            }
                            delay(UPGRADE_PROVE_STEP_MS)
                        }
                    }
                }
                @Suppress("UNREACHABLE_CODE") null
            }
            if (warmedThrough == null && failureReason == null) {
                failureReason =
                    "audition timed out after ${auditionLeftMs}ms of its " +
                        "${timeoutMs}ms slice (${stream.format.summary})"
            }
        } finally {
            // Not optional and not cancellable: a queue that moves on cancels
            // this job, and a player left behind holds an audio decoder and a
            // write lock on a cache entry for the rest of the session.
            withContext(NonCancellable + Dispatchers.Main) { audition.release() }
            QualityUpgrade.endAudition(mediaId)
        }
        val took = SystemClock.elapsedRealtime() - startedAt
        // Throughput elapsed ends at the Ready verdict, not after
        // player release: release/poll dead time is not delivery time
        // and charging it falsely rejected healthy Wi-Fi.
        val auditionElapsedMs = (
            (if (readyAtMs > 0L) readyAtMs else SystemClock.elapsedRealtime()) -
                auditionStartedAt
            ).coerceAtLeast(1L)
        val result = if (warmedThrough == null) {
            TrackLog.d("BitChord", "upgrade for $mediaId never proved itself in ${took}ms: $failureReason")
            AuditionResult(
                null, failureReason,
                bytesLoaded = maxOf(meter.bytes.get(), prefixBytes),
                elapsedMs = auditionElapsedMs,
                samples = samples,
            )
        } else {
            TrackLog.d(
                "BitChord",
                "upgrade to ${stream.format.summary} proved in ${took}ms, buffered through ${warmedThrough}ms",
            )
            AuditionResult(
                warmedThrough,
                bytesLoaded = maxOf(meter.bytes.get(), prefixBytes),
                elapsedMs = auditionElapsedMs,
                samples = samples,
            )
        }
        // Media3 locks a cache entry to one writer, and the audition lets go of
        // its hold as the sources are released rather than as `release()`
        // returns. Swapping onto a key still held would have the real player
        // stream bytes it has already paid to cache, or block behind the lock —
        // the stall [AudioCache]'s key factory documents. Free to wait for: the
        // old stream is still playing.
        //
        // Both paths settle, not just success: the failure path
        // used to return at once, so the next candidate's discard
        // raced this player's release, failed against the held
        // lock, and that untried candidate was evicted and
        // tombstoned. The discard's own settle budget is the
        // backstop when this delay is cancelled with the job.
        delay(AUDITION_RELEASE_MS)
        if (warmedThrough != null) {
            TrackLog.d("BitChord", AudioCache.cachedSummary(Uri.parse(upgradedUri)))
        }
        return result
    }

    /**
     * Tells Media3 the type of a stream found behind one of our virtual
     * `bitchord://` playback URIs.
     *
     * The resolver replaces that URI with the real URL only after
     * [DefaultMediaSourceFactory] has selected a source implementation. A
     * Tidal upgrade is a manifest, but its virtual URI has no manifest suffix,
     * so the factory otherwise locks it into a progressive source and fails to
     * parse the manifest as audio bytes.
     *
     * Which manifest kind arrives is the backend's choice and it has already
     * changed once — see [StreamContainer], which holds that reasoning and the
     * test itself now that three paths need it rather than this one.
     */
    private fun MediaItem.Builder.withResolvedStreamType(
        streamUrl: String,
        statedMime: String? = null,
    ): MediaItem.Builder =
        StreamContainer.manifestMimeOf(streamUrl, statedMime)
            ?.let(::setMimeType) ?: this

    /** How an audition in progress is coming along — see [auditionUpgrade]. */
    private sealed interface Audition {
        class Waiting(val bufferedTo: Long = -1L) : Audition

        /** Good, and buffered through this position in the track. */
        class Ready(val bufferedTo: Long) : Audition

        class Rejected(val why: String) : Audition
    }

    /** User-selected duration tolerance, exposed in seconds and applied here in milliseconds. */
    private val upgradeLengthSlackMs: Long
        get() = AppSettings.upgradeLengthSlackSeconds.value * 1_000L

    /** HTTP status buried in a player error's cause chain, if any. */
    private fun httpStatusOf(error: PlaybackException): Int? {
        var cause: Throwable? = error
        var depth = 0
        while (cause != null && depth++ < PERMANENT_CAUSE_DEPTH) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                return cause.responseCode
            }
            cause = cause.cause?.takeIf { it !== cause }
        }
        return null
    }

    /**
     * Main thread. Everything that has to be true before the audio is cut,
     * asked of the audition player rather than of the catalogue that made the
     * claims.
     */
    private fun auditionVerdict(
        audition: ExoPlayer,
        previousDuration: Long,
        stream: SourceStream,
        bytesLoaded: Long,
        swapPointMs: Long,
        hiResStage3: Boolean = false,
        livePositionMs: Long = swapPointMs,
    ): Audition {
        audition.playerError?.let {
            // Preserve the HTTP status from the cause chain:
            // errorCodeName alone (ERROR_CODE_IO_BAD_HTTP_STATUS)
            // never matches isHttpRefusalReason, so a dead signed
            // URL was tombstoned instead of re-resolved fresh.
            return Audition.Rejected(
                LosslessPolicy.auditionErrorReason(
                    it.errorCodeName, stream.format.summary, httpStatusOf(it),
                ),
            )
        }
        // The failure a mid-track swap cannot survive, and the one that never
        // raises an error: a replacement that came up short does not fail, it
        // reaches the end of what it has and reports the track as over. Caught
        // here it costs nothing at all; caught after the swap it costs the
        // listener their song. See [watchUpgrade].
        if (audition.playbackState == Player.STATE_ENDED) {
            return Audition.Rejected("replacement ended immediately")
        }
        if (audition.playbackState != Player.STATE_READY) {
            return Audition.Waiting(audition.bufferedPosition)
        }
        val length = audition.duration
        // Some containers never report a duration to the
        // audition decoder; waiting the whole window for
        // it timed out healthy FLAC whose runtime the
        // catalogue/probe already stated and which agrees
        // with the playing track. Rescue on that measured
        // duration; the mime/depth/buffer proofs below
        // still decide.
        if (length <= 0 && !LosslessPolicy.auditionDurationRescued(
                decoderDurationMs = length,
                previousDurationMs = previousDuration,
                candidateDurationSec = stream.durationSec,
                slackMs = upgradeLengthSlackMs,
            )
        ) {
            return Audition.Waiting(audition.bufferedPosition)
        }
        if (length > 0 && previousDuration > 0 &&
            abs(length - previousDuration) > upgradeLengthSlackMs
        ) {
            return Audition.Rejected("replacement is ${length}ms against ${previousDuration}ms")
        }
        // What the decoder was actually configured with, against what the
        // source said it was sending. The one failure mode a claim cannot
        // catch, because the claim is the thing that is wrong: a catalogue
        // advertising FLAC and serving a transcode buys a break in the audio
        // for no gain whatsoever.
        val mime = audition.audioFormat?.sampleMimeType
        if (mime != null && stream.format.isLossless == true && !NerdStats.isLosslessMime(mime)) {
            return Audition.Rejected("promised ${stream.format.summary}, decoder was handed $mime")
        }
        // Depth/rate against the tier, judged from the file
        // (STREAMINFO, else stated) — never the PCM carrier.
        // The stock audition renderer reports a 16-bit carrier
        // for genuine 24-bit FLAC and float decoders a 32-bit
        // carrier for plain 16-bit; reading the carrier as the
        // file rejected every claimed-24 candidate and, on
        // float decoders, every plain-Lossless 16-bit one.
        val audioFormat = audition.audioFormat
        val streamInfo = audioFormat?.flacStreamInfo()
        LosslessPolicy.auditionDepthRejection(
            claimed = stream.format,
            prefersHiRes = SourceResolver.prefersHiResNow(),
            streamInfoBitDepth = streamInfo?.bitDepth,
            streamInfoSampleRateHz = streamInfo?.sampleRateHz,
            decoderSampleRateHz = audioFormat?.sampleRate?.takeIf { it > 0 },
            pcmCarrierBitDepth = audioFormat?.pcmEncoding?.let { bitDepthOf(it) },
        )?.let { return Audition.Rejected(it) }
        val buffered = audition.bufferedPosition
        // The load proof is LosslessPolicy.auditionReady: real
        // bytes delivered and buffered ahead of the live position
        // (or far enough past the swap point). Demanding a fixed
        // 8-12s prebuffer inside the audition window is what
        // timed healthy FLAC out on ordinary Wi-Fi; the player
        // keeps loading after the swap. Stage 3 additionally
        // runs its sampled throughput proof after Ready.
        // The only reason to settle for less: there is no more track to buffer.
        //
        // `isLoading` was tried here as a second escape — "the loader has
        // stopped of its own accord, so this is as good as it gets" — and it
        // was wrong every single time. [ChunkedDataSource] closes and reopens
        // the upstream every two megabytes, and `isLoading` goes false in the
        // gap between one range finishing and the next being asked for. A poll
        // landing in that gap read it as a full buffer, so every upgrade was
        // declared ready with roughly one chunk in hand and the swap then
        // landed seconds past the end of it, back on the network:
        //
        // ```
        //   upgrade to FLAC proved in 8701ms, buffered through 32496ms
        //   upgrade landing at 39889ms, past the 32496ms warmed for it
        // ```
        if (audition.bufferedPercentage >= 100 ||
            LosslessPolicy.auditionReady(
                buffered, swapPointMs, livePositionMs, bytesLoaded,
            )
        ) {
            return Audition.Ready(buffered)
        }
        return Audition.Waiting(buffered)
    }

    /**
     * The throwaway player an upgrade is proved on.
     *
     * Shares the media source factory, and therefore the disk cache, with the
     * real one — which is the entire point: what this fetches is what the real
     * player reads a moment later. Deliberately plainer than the two players
     * [buildPlayer] builds, because nothing here is ever heard: stock
     * renderers, no spatial processor, no audio session, no focus, no session.
     *
     * The one thing it does not share is the load control. [farBufferingLoadControl]
     * stops at [FAR_BUFFER_BYTES], which is sized for a player that only has to
     * stay ahead of itself; this one has to buffer past a *moving* target —
     * [UPGRADE_PREBUFFER_MS] beyond wherever the listener has got to by the time
     * it finishes — and eight megabytes is under fifteen seconds of hi-res FLAC,
     * which the drift alone can eat. Held for seconds and then released with the
     * player.
     */
    private fun buildAuditionPlayer(meter: BandwidthMeter): ExoPlayer = ExoPlayer.Builder(this)
        .setMediaSourceFactory(requireNotNull(mediaSourceFactory))
        .setBandwidthMeter(meter)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ AUDITION_BUFFER_MS,
                    /* maxBufferMs = */ AUDITION_BUFFER_MS,
                    /* bufferForPlaybackMs = */ START_PLAYBACK_MS,
                    /* bufferForPlaybackAfterRebufferMs = */ START_PLAYBACK_MS,
                )
                .setTargetBufferBytes(
                    com.music.bitchord.ui.performance.HeapBudget
                        .auditionBufferBytes(Runtime.getRuntime().maxMemory()),
                )
                .build(),
        )
        .build()
        .apply {
            playWhenReady = false
            volume = 0f
        }

    /**
     * Prove window for a track that *starts* on an addon stream.
     *
     * Mid-track swaps always had [watchUpgrade]; a Stage 1 /
     * module winner had nothing — the YouTube leg was cancelled
     * at serve time, the pill recorded admission as if it were
     * playback, and a stall (no player error: trickling CDN,
     * range-ignoring 200, locked cache entry) parked the item
     * at 0:00 forever. This arms on every track becoming
     * current, waits to see whether an addon actually serves
     * it, and then requires the same proof a swap must pass —
     * READY + buffered + advancing — within [UPGRADE_PROVE_MS]
     * of trying to play. Timeout falls back to YouTube at the
     * live position (which also discards the poisoned cache
     * entry); no fallback available skips or stops with the
     * exact reason. A player error exits here because
     * [recoverFrom] owns that path, and a mid-track swap exits
     * because [watchUpgrade] owns it.
     */
    private fun armInitialAddonProof(mediaItem: MediaItem?) {
        initialProofJob?.cancel()
        initialProofJob = null
        initialProofFor = null
        val mediaId = mediaItem?.mediaId ?: return
        val uri = mediaItem.localConfiguration?.uri ?: return
        if (uri.scheme == "file" || uri.scheme == "content") return
        SourceResolver.playheadStarvingProbe = { playheadStarvingNow() }
        SourceResolver.noteCurrentPlayback(
            mediaItem.mediaMetadata.title?.toString().orEmpty(),
            mediaItem.mediaMetadata.artist?.toString().orEmpty(),
        )
        initialProofFor = mediaId
        initialProofJob = scope.launch(TrackLog.about(mediaId)) {
            var startPositionMs = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
            val expectedDurationMs = mediaItem.toSong().durationMillis()
            // The proof clock starts at actual serve/open, not at
            // track transition: extension resolve (15-20s lanes)
            // happens before any byte is requested and must not
            // count against the window. Expiry is progress-based:
            // buffered/position advance resets the stall clock,
            // so a slow-but-steady start is never killed. Only
            // time spent trying to play counts.
            var served = false
            var unservedPlayMs = 0L
            var noProgressPlayMs = 0L
            var anchorBufferedMs = Long.MIN_VALUE
            var anchorPositionMs = Long.MIN_VALUE
            var anchorAtMs = SystemClock.elapsedRealtime()
            var lastTickMs = anchorAtMs
            val armedAtMs = lastTickMs
            while (true) {
                delay(UPGRADE_PROVE_STEP_MS)
                if (initialProofFor != mediaId) return@launch
                val current = player
                    ?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                    ?: return@launch
                // Player error is owned by onPlayerError ->
                // recoverFrom (revert/fallback/retry), not here.
                if (current.playerError != null) return@launch
                if (swapProofs.containsKey(mediaId)) return@launch
                val nowMs = SystemClock.elapsedRealtime()
                val tickMs = nowMs - lastTickMs
                lastTickMs = nowMs
                val capExpired = nowMs - armedAtMs > INITIAL_PROOF_MAX_MS
                val item = current.currentMediaItem ?: return@launch
                val itemUri = item.localConfiguration?.uri
                val videoId = itemUri?.getQueryParameter("v")
                val substituted = StreamChoice.isSubstitute(mediaId) ||
                    (videoId != null && StreamChoice.isSubstitute(videoId))
                val alternativeServed = itemUri != null &&
                    PlaybackFallback.isAlternative(itemUri.toString(), substituted)
                // Repeat-one wrap or a seek back re-anchors the
                // proof instead of expiring against a start
                // position the playhead has legitimately left.
                if (current.currentPosition + 5_000L < startPositionMs) {
                    startPositionMs = current.currentPosition.coerceAtLeast(0L)
                    anchorBufferedMs = Long.MIN_VALUE
                    anchorPositionMs = Long.MIN_VALUE
                    anchorAtMs = nowMs
                    noProgressPlayMs = 0L
                }
                if (!served && LosslessPolicy.startProofServed(
                        bufferedMs = current.bufferedPosition,
                        positionMs = current.currentPosition,
                        durationMs = current.duration,
                        startPositionMs = startPositionMs,
                    )
                ) {
                    served = true
                    anchorBufferedMs = current.bufferedPosition
                    anchorPositionMs = current.currentPosition
                    anchorAtMs = nowMs
                }
                if (current.playWhenReady) {
                    if (!served) {
                        unservedPlayMs += tickMs
                    } else if (LosslessPolicy.stallProgressResets(
                            previousBufferedMs = anchorBufferedMs,
                            bufferedMs = current.bufferedPosition,
                            previousPositionMs = anchorPositionMs,
                            positionMs = current.currentPosition,
                            elapsedMs = nowMs - anchorAtMs,
                        )
                    ) {
                        anchorBufferedMs = current.bufferedPosition
                        anchorPositionMs = current.currentPosition
                        anchorAtMs = nowMs
                        noProgressPlayMs = 0L
                    } else {
                        noProgressPlayMs += tickMs
                    }
                }
                val verdict = LosslessPolicy.initialProof(
                    playerError = false,
                    stateReady =
                        current.playbackState == Player.STATE_READY,
                    stateEnded =
                        current.playbackState == Player.STATE_ENDED,
                    durationMs = current.duration,
                    expectedDurationMs = expectedDurationMs,
                    slackMs = upgradeLengthSlackMs,
                    bufferedMs = current.bufferedPosition,
                    positionMs = current.currentPosition,
                    startPositionMs = startPositionMs,
                    playWhenReady = current.playWhenReady,
                    codecOk = measuredCodecOk(
                        mediaId,
                        StreamChoice.of(mediaId)?.format
                            ?: NerdStats.declaredFormat(mediaId),
                    ),
                )
                if (verdict == LosslessPolicy.SwapProof.PROVED) {
                    if (!alternativeServed) return@launch
                    // Mid-track stall watchdog for a proved
                    // alternative stream: sustained starvation
                    // falls back to YouTube at the live
                    // position instead of stuttering on.
                    var windowStartMs = SystemClock.elapsedRealtime()
                    var windowBufferedMs = current.bufferedPosition
                    var windowPositionMs = current.currentPosition
                    while (initialProofFor == mediaId) {
                        delay(1_000L)
                        val live = player?.takeIf {
                            it.currentMediaItem?.mediaId == mediaId
                        } ?: return@launch
                        if (live.playbackState == Player.STATE_ENDED ||
                            live.playerError != null ||
                            swapProofs.containsKey(mediaId)
                        ) {
                            return@launch
                        }
                        if (live.duration > 0 &&
                            live.duration - live.currentPosition <
                            UPGRADE_MIN_REMAINING_MS
                        ) {
                            return@launch
                        }
                        val liveNowMs = SystemClock.elapsedRealtime()
                        val windowMs = liveNowMs - windowStartMs
                        if (windowMs < 10_000L) continue
                        val stalledMid = LosslessPolicy.midTrackStalled(
                            playWhenReady = live.playWhenReady,
                            cushionMs = live.bufferedPosition -
                                live.currentPosition,
                            bufferedAdvanceMs = live.bufferedPosition -
                                windowBufferedMs,
                            positionAdvanceMs = live.currentPosition -
                                windowPositionMs,
                            windowMs = windowMs,
                        )
                        windowStartMs = liveNowMs
                        windowBufferedMs = live.bufferedPosition
                        windowPositionMs = live.currentPosition
                        if (stalledMid) {
                            val reason = "stream stalled mid-track " +
                                "(cushion " +
                                "${live.bufferedPosition - live.currentPosition}ms, " +
                                "delivery under half rate)"
                            NerdStats.setLosslessUpgradeStatus(
                                mediaId,
                                "Fallback reason: $reason; " +
                                    "falling back to YouTube",
                            )
                            val liveItem = live.currentMediaItem
                            if (liveItem == null ||
                                !fallbackFailedAlternativeToYouTube(
                                    liveItem,
                                    liveItem.localConfiguration?.uri,
                                    live.currentPosition.coerceAtLeast(0L),
                                )
                            ) {
                                skipPastUnplayable(mediaId, reason)
                            }
                            return@launch
                        }
                    }
                    return@launch
                }
                val stalled = LosslessPolicy.addonStallExpired(
                    addonPlayMs = noProgressPlayMs,
                    proved = false,
                    windowMs = UPGRADE_PROVE_MS,
                )
                val resolveExpired = !served &&
                    unservedPlayMs >= START_RESOLVE_MAX_MS
                if (verdict == LosslessPolicy.SwapProof.REVERT ||
                    stalled || resolveExpired || capExpired
                ) {
                    // Audible guard: a track that has actually
                    // played well past its start is never skipped
                    // or parked by a proof technicality (thin
                    // cushion riding to the absolute cap).
                    if (current.playbackState == Player.STATE_READY &&
                        current.playWhenReady &&
                        current.currentPosition >
                        startPositionMs + 15_000L
                    ) {
                        return@launch
                    }
                    val position = current.currentPosition.coerceAtLeast(0L)
                    val reason = if (current.playbackState ==
                        Player.STATE_ENDED
                    ) {
                        "stream ended early at " +
                            "${current.currentPosition}ms"
                    } else if (capExpired && !stalled && !resolveExpired) {
                        "stream did not prove playback within " +
                            "${INITIAL_PROOF_MAX_MS / 1000}s"
                    } else if (resolveExpired) {
                        "stream did not open within " +
                            "${START_RESOLVE_MAX_MS / 1000}s of trying to play " +
                            "(state=${current.playbackState}, " +
                            "buffered=${current.bufferedPosition}ms, " +
                            "position=${position}ms)"
                    } else {
                        "stream made no playback progress for " +
                            "${UPGRADE_PROVE_MS / 1000}s after opening " +
                            "(state=${current.playbackState}, " +
                            "buffered=${current.bufferedPosition}ms, " +
                            "position=${position}ms)"
                    }
                    TrackLog.w(
                        "BitChord",
                        "$mediaId start failed: $reason",
                        about = mediaId,
                    )
                    // Every dead start exits through deadParkExit:
                    // alternative streams fall back to YouTube,
                    // plain YouTube (owned here too) skips or
                    // stops with the exact reason. No silent park.
                    when (LosslessPolicy.deadParkExit(
                        fallbackAvailable = alternativeServed,
                        givingUp = true,
                        skipAllowed = true,
                        hasNext = current.hasNextMediaItem(),
                    )) {
                        LosslessPolicy.DeadParkExit.FALLBACK -> {
                            NerdStats.setLosslessUpgradeStatus(
                                mediaId,
                                "Fallback reason: $reason; " +
                                    "falling back to YouTube",
                            )
                            if (!fallbackFailedAlternativeToYouTube(
                                    item, itemUri, position,
                                )
                            ) {
                                skipPastUnplayable(mediaId, reason)
                            }
                        }
                        LosslessPolicy.DeadParkExit.SKIP,
                        LosslessPolicy.DeadParkExit.STOP_WITH_REASON,
                        LosslessPolicy.DeadParkExit.RETRY ->
                            skipPastUnplayable(mediaId, reason)
                    }
                    return@launch
                }
            }
        }
    }

    /**
     * Puts the old stream back if the upgraded one turns out to be broken.
     *
     * Learned the hard way: a swapped-in source that comes up short — a
     * truncated body, a CDN that answers a range request with something other
     * than the file — does not raise an error. It reports no duration, plays
     * for a few seconds and hits end-of-stream, and ExoPlayer does the correct
     * thing with a track that has ended, which is to advance to the next one.
     * The listener's song simply vanishes eight seconds in. That is a far worse
     * outcome than the lossy stream this was trying to improve on, so the new
     * source has to prove itself against the length the old one already knew
     * before it is allowed to keep the track.
     */
    private fun watchUpgrade(mediaId: String, proof: SwapProofContext) {
        swapProofs[mediaId] = proof
        scope.launch(TrackLog.about(mediaId)) {
            var revertReason: String? = null
            var stoppedReason: String? = null
            var served = false
            var unservedPlayMs = 0L
            var noProgressPlayMs = 0L
            var servedPlayMs = 0L
            var anchorBufferedMs = Long.MIN_VALUE
            var anchorPositionMs = Long.MIN_VALUE
            var anchorAtMs = SystemClock.elapsedRealtime()
            var lastTickMs = anchorAtMs
            var proved: Boolean? = null
            while (proved == null) {
                delay(UPGRADE_PROVE_STEP_MS)
                if (swapProofs[mediaId] !== proof) {
                    // Superseded by a newer swap: not proved,
                    // not reverted by this watchdog.
                    proof.outcome.complete(
                        ProofOutcome.Stopped("swap superseded"),
                    )
                    return@launch
                }
                val current = player
                    ?.takeIf { it.currentMediaItem?.mediaId == mediaId }
                if (current == null) {
                    // Queue moved on: verdict is stopped, never
                    // proved. Success must not be recorded for
                    // a track nobody is hearing.
                    stoppedReason = "queue moved on during swap proof"
                    proved = false
                    break
                }
                val nowMs = SystemClock.elapsedRealtime()
                val tickMs = nowMs - lastTickMs
                lastTickMs = nowMs
                if (!served && LosslessPolicy.startProofServed(
                        bufferedMs = current.bufferedPosition,
                        positionMs = current.currentPosition,
                        durationMs = current.duration,
                        startPositionMs = proof.swapPositionMs,
                    )
                ) {
                    served = true
                    anchorBufferedMs = current.bufferedPosition
                    anchorPositionMs = current.currentPosition
                    anchorAtMs = nowMs
                }
                if (current.playWhenReady) {
                    if (!served) {
                        unservedPlayMs += tickMs
                    } else {
                        servedPlayMs += tickMs
                        // Rate-aware: only advance keeping up
                        // with real time resets the stall clock.
                        // A trickle no longer resets it forever.
                        if (LosslessPolicy.stallProgressResets(
                                previousBufferedMs = anchorBufferedMs,
                                bufferedMs = current.bufferedPosition,
                                previousPositionMs = anchorPositionMs,
                                positionMs = current.currentPosition,
                                elapsedMs = nowMs - anchorAtMs,
                            )
                        ) {
                            anchorBufferedMs = current.bufferedPosition
                            anchorPositionMs = current.currentPosition
                            anchorAtMs = nowMs
                            noProgressPlayMs = 0L
                        } else {
                            noProgressPlayMs += tickMs
                        }
                    }
                }
                val codecOk = measuredCodecOk(mediaId, proof.stream?.format)
                when (LosslessPolicy.swapProof(
                    playerError = current.playerError != null,
                    stateReady =
                        current.playbackState == Player.STATE_READY,
                    stateEnded =
                        current.playbackState == Player.STATE_ENDED,
                    durationMs = current.duration,
                    previousDurationMs = proof.previousDurationMs,
                    slackMs = upgradeLengthSlackMs,
                    bufferedMs = current.bufferedPosition,
                    positionMs = current.currentPosition,
                    swapPositionMs = proof.swapPositionMs,
                    playWhenReady = current.playWhenReady,
                    codecOk = codecOk,
                )) {
                    LosslessPolicy.SwapProof.PROVED -> proved = true
                    LosslessPolicy.SwapProof.REVERT -> {
                        revertReason = when {
                            current.playerError != null ->
                                "replacement stream failed (" +
                                    "${current.playerError?.errorCodeName})"
                            codecOk == false ->
                                "replacement codec does not match " +
                                    "claimed ${proof.stream?.format?.summary}"
                            current.playbackState ==
                                Player.STATE_ENDED ->
                                "replacement ended early at " +
                                    "${current.currentPosition}ms"
                            else ->
                                "replacement duration " +
                                    "${current.duration}ms disagrees " +
                                    "with ${proof.previousDurationMs}ms"
                        }
                        proved = false
                    }
                    LosslessPolicy.SwapProof.WAITING -> {
                        if (noProgressPlayMs >= UPGRADE_PROVE_MS ||
                            unservedPlayMs >= START_RESOLVE_MAX_MS ||
                            servedPlayMs >= SWAP_PROVE_MAX_MS
                        ) {
                            revertReason =
                                "replacement did not prove playback " +
                                    "(cushion/rate) within " +
                                    "${SWAP_PROVE_MAX_MS / 1000}s " +
                                    "(state=${current.playbackState}, " +
                                    "buffered=${current.bufferedPosition}ms, " +
                                    "position=${current.currentPosition}ms)"
                            proved = false
                        }
                    }
                }
            }
            if (swapProofs[mediaId] !== proof) {
                proof.outcome.complete(
                    ProofOutcome.Stopped("swap superseded"),
                )
                return@launch
            }
            if (stoppedReason != null) {
                swapProofs.remove(mediaId)
                proof.outcome.complete(ProofOutcome.Stopped(stoppedReason!!))
                return@launch
            }
            if (proved == true) {
                proof.proved = true
                // Success recorded only now: cushion, advance
                // rate and measured codec all proved.
                val recorded = proof.recordedStream
                if (recorded != null) {
                    StreamChoice.recordDownloadCandidate(mediaId, recorded)
                    NerdStats.onSourceStream(
                        mediaId, recorded.format,
                        recorded.sourceName ?: "UMtify",
                    )
                    NerdStats.recordSource(
                        mediaId, recorded.sourceName ?: "UMtify",
                    )
                    if (proof.hiResStage3) {
                        QualityUpgrade.onStage3SwapSuccess(mediaId, recorded)
                    } else {
                        QualityUpgrade.onSwapSuccess(mediaId, recorded)
                    }
                    QualityUpgrade.clearRefusal(mediaId)
                }
                proof.outcome.complete(ProofOutcome.Proved)
                if (!proof.hiResStage3 &&
                    QualityUpgrade.continueAfterLossySwap(mediaId)
                ) {
                    val firstPass = upgradeJob
                    scope.launch {
                        firstPass?.join()
                        player?.let { lookForBetterCopy(it) }
                    }
                }
                // Analysis head only now proved, and throttled
                // behind a starving playhead.
                if (!ListenTogether.state.value.inParty &&
                    !SourceResolver.isRangeIgnoring(proof.streamUrl)
                ) {
                    launch(Dispatchers.IO) {
                        var waitedMs = 0L
                        while (SourceResolver.backgroundWorkThrottled() &&
                            waitedMs < 30_000L
                        ) {
                            delay(2_000L)
                            waitedMs += 2_000L
                        }
                        if (!SourceResolver.backgroundWorkThrottled()) {
                            AudioCache.warmRange(
                                Uri.parse(proof.upgradedUri),
                                0, ANALYSIS_HEAD_BYTES,
                            )
                        }
                    }
                }
                // Mid-track stall watchdog: a proved stream can
                // still decay into the stutter loop. Monitor
                // cushion + delivery rate; sustained starvation
                // reverts to the previous stream instead of
                // stuttering to the end of the track.
                var windowStartMs = SystemClock.elapsedRealtime()
                var windowBufferedMs = player?.bufferedPosition ?: 0L
                var windowPositionMs = player?.currentPosition ?: 0L
                while (swapProofs[mediaId] === proof) {
                    delay(1_000L)
                    val current = player?.takeIf {
                        it.currentMediaItem?.mediaId == mediaId
                    } ?: break
                    if (current.playbackState == Player.STATE_ENDED) break
                    if (current.duration > 0 &&
                        current.duration - current.currentPosition <
                        UPGRADE_MIN_REMAINING_MS
                    ) {
                        break
                    }
                    val nowMs = SystemClock.elapsedRealtime()
                    val windowMs = nowMs - windowStartMs
                    if (windowMs < 10_000L) continue
                    val stalled = LosslessPolicy.midTrackStalled(
                        playWhenReady = current.playWhenReady,
                        cushionMs = current.bufferedPosition -
                            current.currentPosition,
                        bufferedAdvanceMs = current.bufferedPosition -
                            windowBufferedMs,
                        positionAdvanceMs = current.currentPosition -
                            windowPositionMs,
                        windowMs = windowMs,
                    )
                    windowStartMs = nowMs
                    windowBufferedMs = current.bufferedPosition
                    windowPositionMs = current.currentPosition
                    if (stalled) {
                        revertSwap(
                            mediaId, proof,
                            "replacement stalled mid-track " +
                                "(cushion ${current.bufferedPosition - current.currentPosition}ms, " +
                                "delivery under half rate)",
                        )
                        return@launch
                    }
                }
                if (swapProofs[mediaId] === proof) {
                    swapProofs.remove(mediaId)
                }
                return@launch
            }
            val player = player ?: run {
                swapProofs.remove(mediaId)
                proof.outcome.complete(
                    ProofOutcome.Stopped("player gone during swap proof"),
                )
                return@launch
            }
            revertReason = revertReason
                ?: "replacement made no playback progress for " +
                "${UPGRADE_PROVE_MS / 1000}s after opening (state=" +
                "${player.playbackState}, buffered=" +
                "${player.bufferedPosition}ms, position=" +
                "${player.currentPosition}ms)"
            revertSwap(mediaId, proof, revertReason!!)
        }
    }

    /**
     * Puts the pre-swap stream back at the live position, restoring
     * volume and playWhenReady, evicting the failed candidate and
     * naming the exact Fallback reason. Main thread (scope/recovery).
     */
    private fun revertSwap(
        mediaId: String,
        proof: SwapProofContext,
        reason: String,
    ) {
        if (swapProofs[mediaId] !== proof) return
        swapProofs.remove(mediaId)
        // Failed candidate tombstoned/evicted: picker cache and
        // fresh searches must not re-offer this exact URL and
        // loop the same broken swap.
        SourceResolver.evictCachedCandidate(
            proof.title, proof.artist, proof.streamUrl,
        )
        proof.outcome.complete(ProofOutcome.Reverted(reason))
        val player = player ?: return
        val item = player.currentMediaItem ?: return
        if (item.mediaId != mediaId) return
        val resumeMs = maxOf(
            proof.swapPositionMs,
            player.currentPosition.coerceAtLeast(0L),
        )
        TrackLog.w(
            "BitChord",
            "upgrade reverted for $mediaId: $reason; resuming " +
                "previous stream at ${resumeMs}ms",
            about = mediaId,
        )
        // Candidate-scoped clear only: forget() also wiped
        // attempts/clock/awaiting, unbounding the re-hunt loop.
        QualityUpgrade.candidateReverted(mediaId)
        // Candidate-scoped failure only: the URL is tombstoned
        // above, but the track is NOT refused for the session
        // and substitutes are NOT refused — the next ranked
        // provider (Qobuz after Deezer) must still get its
        // swap instead of inheriting one candidate's poison.
        item.localConfiguration?.uri?.getQueryParameter("v")?.let {
            StreamChoice.forget(it)
        }
        StreamChoice.clearDownloadCandidate(mediaId)
        item.localConfiguration?.uri?.getQueryParameter("v")
            ?.let(StreamChoice::clearDownloadCandidate)
        if (proof.previousFormat != null) {
            val prevSource = proof.previousSource
                ?: if (StreamChoice.isSubstitute(mediaId)) {
                    "Unknown"
                } else {
                    "YouTube"
                }
            NerdStats.onSourceStream(
                mediaId, proof.previousFormat, prevSource,
            )
        } else {
            NerdStats.clearDeclared(mediaId)
            item.localConfiguration?.uri?.getQueryParameter("v")
                ?.let { NerdStats.clearDeclared(it) }
        }
        NerdStats.setLosslessUpgradeStatus(
            mediaId,
            "Fallback reason: swap reverted: $reason; " +
                "staying on previous stream",
        )
        swappingMediaId = mediaId
        audioFormatFor = null
        currentAudioInputFormat = null
        val abandoned = item.localConfiguration?.uri
        player.replaceMediaItem(
            player.currentMediaItemIndex,
            item.buildUpon()
                .setUri(proof.previousUri)
                .setMimeType(null)
                .build(),
        )
        player.seekTo(player.currentMediaItemIndex, resumeMs)
        player.prepare()
        if (proof.wasPlaying) player.playWhenReady = true
        if (!isFadingOutToPause) player.volume = proof.volumeBefore
        abandoned?.let {
            scope.launch(Dispatchers.IO) {
                delay(RECOVERY_DELAY_MS)
                AudioCache.discardRendition(it)
            }
        }
    }

    /** What [resolveWithModulePriority] settled on. */
    private sealed interface Resolved {
        data class Module(val stream: SourceStream) : Resolved
        data class YouTube(val url: String) : Resolved
    }

    /**
     * Resolves a YouTube-queued track by racing the higher-ranked modules
     * against YouTube itself, and handing whatever the modules are still doing
     * to [QualityUpgrade] if YouTube gets there first.
     *
     * Nobody gets a head start. An earlier version gave the modules six
     * seconds of silence to answer in before the fallback was even *asked*
     * for, on the reasoning that a module answering inside that window plays
     * with no seam in it. What that actually bought, on every track the
     * modules were slow on, was six seconds of nothing followed by a YouTube
     * client walk starting from cold — the wait and the seam, rather than one
     * or the other. Starting both at once removes the first of those: the
     * track begins as soon as *anything* can serve it.
     *
     * The speculative resolve this reinstates was dropped once before, for a
     * real reason — it is several round trips to `youtubei.googleapis.com`
     * competing for the same radio and connection pool as the lookup beside
     * it, and on a track the modules do have, that work is thrown away. What
     * changed is that it is no longer speculative: YouTube is now the expected
     * outcome for anything the modules don't answer quickly, so its walk is on
     * the critical path rather than hedging one. It is also coalesced and
     * cached — see [StreamResolver.resolve] — so even a discarded walk warms
     * the URL this track will want if the upgrade later falls through.
     *
     * A module that wins the race outright still wins the track, which is the
     * one thing worth keeping from the old head start: the lossless copy plays
     * from the first note and there is no swap at all. That is a narrower
     * window than it sounds, and deliberately so — read-ahead warms the
     * YouTube URL for the queue (see [AudioCache.prefetchQueue]), so on a
     * track that was read ahead the fallback answers in milliseconds and
     * almost always wins. The swap is the ordinary path now; playing from the
     * first note is the prize for a module quick enough to beat a cached URL.
     *
     * A lookup that loses is not cancelled. It is handed over still running,
     * because it is not wrong, only late, and the thing it is about to return
     * is exactly the stream that would have played seamlessly had it been
     * quicker. It finishes on its own time and the track swaps up to it
     * mid-song, which is the trade this whole path exists to make: a short
     * break in the audio, in exchange for the listener hearing something now
     * rather than waiting in silence for the good copy.
     */
    private suspend fun resolveWithModulePriority(
        videoId: String,
        target: TrackMatcher.Target,
    ): Resolved {
        // A substitute already broke this track once — see
        // [StreamChoice.refuseSubstitutes]. Racing the modules again would find
        // the same catalogue holding the same unplayable URL, so there is
        // nothing to race: YouTube is the one answer here that hasn't failed.
        // Skipped entirely rather than merely deprioritised, because a lookup
        // that loses is handed to [QualityUpgrade] rather than dropped, and
        // handing over the search that just cost three attempts would only
        // schedule a fourth.
        if (StreamChoice.substitutesRefused(videoId)) {
            return Resolved.YouTube(StreamResolver.resolve(videoId))
        }
        NerdStats.onLosslessRaceStart(videoId)
        // Both legs are parented to the service's scope rather than to the
        // caller, so neither inherits whose track this is — see
        // [TrackLog.about]. Without it the module walk and the client walk both
        // log from a scope that knows nothing, which is most of what a resolve
        // has to say about itself.
        val lookup = scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
            withTimeoutOrNull(SUBSTITUTE_TIMEOUT_MS) {
                SourceResolver.substituteForYouTube(target, trackIdHint = videoId)
            }
        }
        // Started now rather than after the modules have had their say, and
        // wrapped rather than thrown from: it is awaited only on the paths
        // that need it, and an async that fails without ever being awaited is
        // an unhandled exception in this service's scope.
        val fallback = scope.async(Dispatchers.IO + TrackLog.about(videoId)) {
            runCatching { StreamResolver.resolve(videoId) }
        }

        // First past the post — except when Lossless was asked for, where the
        // add-on gets the first say rather than merely the same start. Its copy
        // is the one the listener wants and YouTube's Opus is the downgrade they
        // turned down, so [LOSSLESS_HEAD_START_MS] of its run is spent waiting
        // on the catalogue alone before any YouTube URL may win. A module that
        // has the file answers inside that and plays from the first frame; one
        // that doesn't costs a breath before the fallback is taken, and the
        // fallback still started at the same moment — so the miss is not made
        // slower by the priority, only the win is made certain.
        val losslessFirst = SourceResolver.requestForNow() is StreamRequest.Lossless
        val headStart = if (losslessFirst) {
            withTimeoutOrNull(LOSSLESS_HEAD_START_MS) { lookup.await() }
        } else null
        val quick: SourceStream? = when {
            headStart != null -> headStart
            // Answered inside the head start with nothing: the result is already
            // in hand, so take it instead of re-racing it against a completed
            // deferred. [select] picks at random between two ready clauses, and
            // a module miss that finished first would otherwise be able to lose
            // to a YouTube URL that was there all along.
            losslessFirst && lookup.isCompleted -> lookup.getCompleted()
            else -> select {
                lookup.onAwait { it }
                // A fallback that finished without a URL has not won anything.
                //
                // This clause used to yield null unconditionally, which treats "the
                // YouTube walk is over" as "YouTube has a URL" — true only while
                // failing was the slow outcome. It no longer is: [StreamResolver]
                // now answers a known-unplayable track immediately, so the losing
                // leg crosses the line first and, before this, took the track down
                // with it while a module lookup that was about to succeed was still
                // running. Exactly the case in the report — an age-gated track that
                // YouTube would never serve and a catalogue that had it all along.
                fallback.onAwait { resolved -> if (resolved.isSuccess) null else lookup.await() }
            }
        }

        // A manifest cannot be substituted here, however good it is. This
        // function runs on the loader thread, *inside* the open of a media
        // source that was built minutes ago from an extensionless
        // `bitchord://` URI — so the source is already progressive and cannot
        // be told otherwise, and handing it a manifest is a track that fails
        // at 0ms rather than a track that plays lossless. See [StreamContainer]
        // for the log of exactly that.
        //
        // Nothing is thrown away for it. What the modules found is passed to
        // the second look already answered, which is the same handover a lookup
        // that merely lost the race gets — and [QualityUpgrade]'s swap does
        // declare the type, so the manifest plays there. The cost is a seam a
        // few seconds in instead of a clean start, which is the trade this
        // whole path is built to make.
        if (quick != null && StreamContainer.isManifest(quick.url)) {
            val url = runCatching { fallback.await().getOrThrow() }.getOrNull()
            if (url != null) {
                TrackLog.d(
                    "BitChord",
                    "'${target.title}' was offered ${quick.format.summary} as a manifest; " +
                        "starting on YouTube and swapping to it under the music",
                    about = videoId,
                )
                val handed = QualityUpgrade.settledForLess(
                    mediaId = videoId,
                    target = target,
                    inFlight = CompletableDeferred(quick),
                    playing = NerdStats.pickedBitrateKbps(videoId)?.let { StreamFormat(kbps = it) },
                )
                if (!handed) NerdStats.onLosslessRaceEnd(videoId)
                return Resolved.YouTube(url)
            }
            // YouTube cannot serve it either, so there is nothing to start on
            // and nothing to swap from. The manifest goes out as it is: it will
            // fail its first read, and [replayAsManifest] rebuilds the item
            // with the type declared and prepares it again. A cut before the
            // first note beats a track that does not play at all.
            TrackLog.w(
                "BitChord",
                "'${target.title}' has only a manifest and YouTube cannot serve it; " +
                    "letting it fail once to declare its type",
                about = videoId,
            )
            NerdStats.onLosslessRaceEnd(videoId)
            return Resolved.Module(quick)
        }

        if (quick != null) {
            // The modules got there first, so the YouTube walk is genuinely
            // spare work now. Cancelling drops only this service's wait on it;
            // [StreamResolver] parents the walk itself elsewhere and lets it
            // finish into its own cache.
            fallback.cancel()
            // Everything that was asked for, ahead of the fallback: the
            // ordinary good case, and the one with no seam in it.
            if (!quick.belowRequest) {
                NerdStats.onLosslessRaceEnd(videoId)
                return Resolved.Module(quick)
            }
            // Less than was asked for — but a lossy copy from a module still
            // beats going back to YouTube for one. Worth a second look, and
            // with this lookup already finished that look starts from scratch.
            val settled = QualityUpgrade.settledForLess(
                mediaId = videoId,
                target = target,
                playing = quick.format,
                servedBy = quick.sourceConfigId,
            )
            if (!settled) NerdStats.onLosslessRaceEnd(videoId)
            return Resolved.Module(quick)
        }

        val url = fallback.await().getOrThrow()
        // Marked pending only here, with the fallback's own bitrate in hand:
        // that figure is the answer to "better than what?" the second look
        // measures candidates against, and it isn't known until the client
        // walk has picked a format. A lookup still running is handed over to
        // be waited on rather than repeated; one that already finished with
        // nothing leaves the second look to find its own candidates.
        val pending = QualityUpgrade.settledForLess(
            mediaId = videoId,
            target = target,
            inFlight = lookup.takeIf { lookup.isActive },
            playing = NerdStats.pickedBitrateKbps(videoId)?.let { StreamFormat(kbps = it) },
        )
        if (!pending) NerdStats.onLosslessRaceEnd(videoId)
        return Resolved.YouTube(url)
    }

    /**
     * Depth, rate and channel count for one stream, taken from the stream.
     *
     * Kept as a value rather than read field-by-field off [Format] because
     * for some containers the fields are not all in the same place — see
     * [measure].
     */
    private class Measured(
        val sampleRateHz: Int?,
        val channels: Int?,
        val bitDepth: Int?,
    ) {
        /**
         * What the samples cost per second once decoded, in kbps.
         *
         * `16-bit · 44.1 kHz · stereo` is 1411, `24-bit · 96 kHz · stereo` is
         * 4608 — the figures Tidal, Qobuz and Apple Music all put next to a
         * lossless track, and the only bitrate that means anything for one.
         * A FLAC's *compressed* rate is a property of how compressible that
         * particular recording was, so two copies of the same master at the
         * same quality report different numbers and the comparison the reader
         * is trying to make doesn't survive it.
         *
         * Null unless all three are known: two thirds of this product is not
         * a bitrate.
         */
        val pcmBitrateKbps: Int?
            get() {
                val depth = bitDepth ?: return null
                val rate = sampleRateHz ?: return null
                val ch = channels ?: return null
                return (depth.toLong() * rate * ch / 1000).toInt().takeIf { it > 0 }
            }
    }

    /**
     * What the renderer was handed, with the gaps its container left filled in
     * from the stream's own header.
     *
     * A container is free not to state any of this, and one in use here
     * doesn't: Tidal's FLAC arrives inside MP4, whose audio sample entry
     * carries the sample rate as a 16.16 fixed-point field and is written
     * zero, the escape the FLAC-in-ISOBMFF spec allows precisely because the
     * real figure lives in the `dfLa` box below it. Media3 passes that box
     * through as initialization data without folding it back into the
     * `Format`, so `sampleRate` reached the stats line as 0 and `pcmEncoding`
     * as unset — `audio/flac 0.0kHz ?-bit`, on a track that is plain
     * 16-bit/44.1kHz and displayed as such everywhere else.
     *
     * Every figure here still comes from the bytes being decoded. This is not
     * a fallback to what a source claimed; it is the same stream read at the
     * one layer that always states it, because a FLAC frame cannot be decoded
     * without it.
     */
    private fun Format.measure(): Measured {
        val streamInfo = flacStreamInfo()
        // The renderer's PCM encoding first: it is the one that would show a
        // 24-bit master being truncated on the way to the sink, which is the
        // whole reason the figure is on screen. STREAMINFO describes the file,
        // so it can only answer what the file holds.
        //
        // Float is the exception, and has to be, because it is a carrier
        // rather than a measurement. `MediaCodecAudioRenderer.getMediaFormat`
        // asks the decoder for float output whenever the sink reports it can
        // take one, so a plain 16-bit/44.1kHz file comes back through this
        // path reading 32-bit exactly as readily as a master does — and then
        // gets called Hi-Res Lossless, and wears the shine under the
        // transport, on the strength of the container it happened to travel
        // in. Nothing about a float buffer says how many bits were in the
        // samples poured into it, so it is not asked.
        val rendererDepth = if (pcmEncoding == C.ENCODING_PCM_FLOAT) null else bitDepthOf(pcmEncoding)
        return Measured(
            sampleRateHz = sampleRate.takeIf { it > 0 } ?: streamInfo?.sampleRateHz,
            channels = channelCount.takeIf { it > 0 } ?: streamInfo?.channels,
            bitDepth = rendererDepth ?: streamInfo?.bitDepth,
        )
    }

    /** Sample rate, channel count and bit depth as a FLAC STREAMINFO block states them. */
    private class FlacStreamInfo(val sampleRateHz: Int, val channels: Int, val bitDepth: Int)

    /**
     * The STREAMINFO block carried in this format's initialization data, for a
     * FLAC stream that has one.
     *
     * The offset is found rather than assumed. Media3 hands the block over
     * with a `fLaC` marker in front of it from both the MP4 and the raw path,
     * but that is its business and not something worth depending on, so all
     * three shapes — marker, bare block header, bare body — are recognised by
     * looking for the header itself: a metadata block type of 0 (STREAMINFO)
     * followed by a 24-bit length of 34.
     */
    private fun Format.flacStreamInfo(): FlacStreamInfo? {
        if (sampleMimeType != MimeTypes.AUDIO_FLAC) return null
        val data = initializationData.firstOrNull() ?: return null
        fun byteAt(i: Int) = data[i].toInt() and 0xFF
        fun headerAt(i: Int) = data.size > i + 3 &&
            (byteAt(i) and 0x7F) == 0 &&
            byteAt(i + 1) == 0 && byteAt(i + 2) == 0 && byteAt(i + 3) == STREAM_INFO_BYTES
        val body = when {
            data.size >= 4 && String(data, 0, 4, Charsets.US_ASCII) == "fLaC" ->
                if (headerAt(4)) 8 else 4
            headerAt(0) -> 4
            else -> 0
        }
        if (data.size < body + STREAM_INFO_BYTES) return null
        fun at(i: Int) = byteAt(body + i)
        // STREAMINFO opens with two 16-bit block sizes and two 24-bit frame
        // sizes — ten bytes — and then packs, without alignment, a 20-bit
        // sample rate, a 3-bit channel count and a 5-bit sample depth, the
        // last two both stored one less than they mean.
        val sampleRate = (at(10) shl 12) or (at(11) shl 4) or (at(12) shr 4)
        val channels = ((at(12) shr 1) and 0x07) + 1
        val bitDepth = (((at(12) and 0x01) shl 4) or (at(13) shr 4)) + 1
        return FlacStreamInfo(sampleRate, channels, bitDepth).takeIf { sampleRate > 0 }
    }

    /**
     * Publishes what the decoder is really being fed, for "stats for nerds"
     * and for the quality badge above it.
     *
     * Everything the badge is decided on is measured off the stream in hand —
     * see [Measured] and [NerdStats.Snapshot.isLossless]. What a source said
     * it was about to send is carried alongside as [NerdStats.Snapshot.claimed]
     * and used for nothing but the mismatch note, because a claim is the one
     * thing that stays true after the stream it described has stopped playing.
     *
     * Bitrate is the awkward one. A lossless stream gets the rate its samples
     * decode to, which is a product of three figures already measured and is
     * the number a listener can compare between tracks. A lossy one gets the
     * container's, when the container states it — YouTube's WebM and MP4 do
     * not, so [Format.bitrate] arrives as `NO_VALUE` and the honest figure is
     * whatever named this stream instead. The source's own figure comes ahead
     * of YouTube's because a track can have both: one resolved through YouTube
     * and then upgraded to a module stream mid-song has a stale 160 sitting in
     * [NerdStats.pickedBitrateKbps] describing audio that stopped playing
     * several seconds ago. Anything still unknown is left null for the UI to
     * omit — better a shorter line than a made-up number.
     */
    private fun isLocalPlayback(mediaId: String, mediaItem: MediaItem?): Boolean {
        if (mediaId.startsWith("content://") || mediaId.startsWith("file://") || mediaId.startsWith("/")) {
            return true
        }
        val uri = mediaItem?.localConfiguration?.uri
        if (uri != null && (uri.scheme == "file" || uri.scheme == "content")) {
            return true
        }
        val requestUri = mediaItem?.requestMetadata?.mediaUri
        if (requestUri != null && (requestUri.scheme == "file" || requestUri.scheme == "content")) {
            return true
        }
        val extras = mediaItem?.mediaMetadata?.extras
        val localUri = extras?.getString(EXTRA_LOCAL_URI)
        if (!localUri.isNullOrBlank() && (localUri.startsWith("content://") || localUri.startsWith("file://"))) {
            return true
        }
        val localPath = extras?.getString(EXTRA_LOCAL_PATH)
        if (!localPath.isNullOrBlank()) {
            return true
        }
        if (Downloads.verifiedSavedUri(mediaId) != null) {
            return true
        }
        return false
    }

    /**
     * The word the stats badge shows for [raw].
     *
     * The provider's own name is what pushed the badge past its width, and a
     * listener comparing two streams does not care which build answered — only
     * whether it was YouTube, the add-on, or the device. So the three routes the
     * app can actually take are named once, here, and anything else keeps the
     * name its manifest chose. An unknown route says nothing at all rather than
     * "Unknown", which is a stat about the app and not about the audio.
     */
    private fun providerLabel(raw: String?): String? {
        val name = raw?.trim()?.takeIf { it.isNotEmpty() && it != "Unknown" } ?: return null
        return when {
            name == "Local Storage" -> "Local"
            name.contains("youtube", ignoreCase = true) ||
                name.equals("InnerTube", ignoreCase = true) -> "YouTube"
            name.contains("umtify", ignoreCase = true) || name == "Module" -> "UMtify"
            else -> name
        }
    }

    private fun currentSourceName(mediaId: String?, mediaItem: MediaItem?): String? =
        currentSourceCandidate(mediaId, mediaItem).first

    /**
     * The active stream's source name with the format of the
     * candidate it came from, as one triple. The pill must never
     * pair a measured codec/bitrate with another candidate's
     * source (AAC over "Qobuz"), so publishNerdStats checks a
     * *claimed* name against the decoder before showing it: the
     * candidate must positively state a codec matching what is
     * actually decoding. The third element marks identity names —
     * local file, source-backed track key, the playing URL's own
     * host, virtual source URI, YouTube id — which describe the
     * item itself rather than a candidate's promise, and need no
     * format check. A recorded/forced/substituted name with no
     * stated codec is exactly how a stale "Qobuz" rode over AAC.
     */
    private fun currentSourceCandidate(
        mediaId: String?,
        mediaItem: MediaItem?,
    ): Triple<String?, StreamFormat?, Boolean> =
        currentSourceCandidates(mediaId, mediaItem).firstOrNull()
            ?.let { Triple(it.name, it.format, it.identity) }
            ?: Triple("Unknown", null, true)

    /**
     * Ordered pill candidates, best first. publishNerdStats picks
     * the first passing the codec gate + sanitization, so a stale
     * claimed candidate falls through to identity (YouTube watch
     * id / googlevideo host / source config / local) instead of
     * blanking to Unknown. YouTube identity is never minted for a
     * source-backed track: a substitute mismatch there is Unknown
     * or its source, not a fabricated YouTube.
     */
    private fun currentSourceCandidates(
        mediaId: String?,
        mediaItem: MediaItem?,
    ): List<LosslessPolicy.SourceCandidate> {
        val id = mediaId ?: return emptyList()
        val candidates = mutableListOf<LosslessPolicy.SourceCandidate>()
        fun add(
            name: String?,
            format: StreamFormat? = null,
            identity: Boolean = false,
            url: String? = null,
        ) {
            if (!name.isNullOrBlank()) {
                candidates += LosslessPolicy.SourceCandidate(
                    name, format, identity, url,
                )
            }
        }
        if (isLocalPlayback(id, mediaItem)) {
            add("Local Storage", identity = true)
            return candidates
        }
        val uri = mediaItem?.localConfiguration?.uri
        val sourceBacked = SourceRegistry.parseTrackKey(id) != null ||
            uri?.authority == "source"
        // 1. Forced upgrade stream on active playback URI
        if (uri != null) {
            QualityUpgrade.forcedStream(uri)?.let { upgraded ->
                add(
                    upgraded.sourceName ?: upgraded.sourceConfigId
                        ?.let { SourceRegistry.config(it)?.displayName },
                    upgraded.format, url = upgraded.url,
                )
            }
        }
        // 2. Exact recorded source, with its recorded format. A
        // recorded YouTube name is identity only off source-backed.
        val exactRecorded = NerdStats.exactSourceFor(id)
        if (!exactRecorded.isNullOrBlank()) {
            val yt = exactRecorded.equals("YouTube", true) ||
                exactRecorded.equals("YouTube Music", true)
            add(
                exactRecorded, NerdStats.declaredFormat(id),
                identity = yt && !sourceBacked,
            )
        }
        // 3. Source-backed track key identity
        val sourceTrack = SourceRegistry.parseTrackKey(id)
        if (sourceTrack != null) {
            val config = SourceRegistry.config(sourceTrack.first)
            add(config?.displayName ?: "Unknown", identity = true)
        }
        // 4. Stream substitution / serving choice
        StreamChoice.of(id)?.let { serving ->
            val name = serving.sourceName
                ?: serving.sourceConfigId
                    ?.let { SourceRegistry.config(it)?.displayName }
                ?: if (StreamChoice.isSubstitute(id)) "Unknown" else null
            val ytIdentity = !sourceBacked &&
                (name.equals("YouTube", true) ||
                    SourceLabels.providerFromUrl(serving.url) == "YouTube")
            add(
                if (ytIdentity) "YouTube" else name,
                serving.format, identity = ytIdentity, url = serving.url,
            )
        }
        // 5. Direct stream URL host identity (saavncdn/googlevideo/…)
        SourceLabels.providerFromUrl(uri?.toString())?.let { provider ->
            if (provider != "YouTube" || !sourceBacked) {
                add(provider, identity = true, url = uri?.toString())
            }
        }
        // 6. Virtual bitchord://source?s=... identity
        if (uri?.authority == "source") {
            val configId = uri.getQueryParameter("s")
            add(
                configId?.let { SourceRegistry.config(it)?.displayName }
                    ?: "Unknown",
                identity = true,
            )
        }
        // 7. Recorded source fallback
        add(NerdStats.sourceFor(id), NerdStats.declaredFormat(id))
        // 8. YouTube identity: watch v / 11-char id, never source-backed
        if (!sourceBacked &&
            (id.length == 11 || uri?.getQueryParameter("v") != null)
        ) {
            add("YouTube", identity = true)
        }
        add("Unknown", identity = true)
        return candidates
    }

    private fun resolveLocalUri(mediaId: String, mediaItem: MediaItem?): Uri? {
        val directUriStr = when {
            mediaId.startsWith("content://") || mediaId.startsWith("file://") -> mediaId
            mediaId.startsWith("/") -> "file://$mediaId"
            else -> null
        }
        if (directUriStr != null) return Uri.parse(directUriStr)

        val localConfigUri = mediaItem?.localConfiguration?.uri
        if (localConfigUri != null && (localConfigUri.scheme == "file" || localConfigUri.scheme == "content")) {
            return localConfigUri
        }

        val requestUri = mediaItem?.requestMetadata?.mediaUri
        if (requestUri != null && (requestUri.scheme == "file" || requestUri.scheme == "content")) {
            return requestUri
        }

        val extras = mediaItem?.mediaMetadata?.extras
        val localUriStr = extras?.getString(EXTRA_LOCAL_URI)
        if (!localUriStr.isNullOrBlank()) {
            return Uri.parse(localUriStr)
        }

        val localPath = extras?.getString(EXTRA_LOCAL_PATH)
        if (!localPath.isNullOrBlank()) {
            return Uri.fromFile(java.io.File(localPath))
        }

        val downloadedUri = Downloads.verifiedSavedUri(mediaId)
        if (downloadedUri != null) {
            return Uri.parse(downloadedUri)
        }

        return null
    }

    private fun resolveLocalBitrate(mediaId: String, mediaItem: MediaItem?) {
        if (!isLocalPlayback(mediaId, mediaItem)) return
        if (localBitrateCache.containsKey(mediaId)) return

        val uri = resolveLocalUri(mediaId, mediaItem) ?: return
        scope.launch(Dispatchers.IO) {
            val kbps = runCatching {
                val retriever = MediaMetadataRetriever()
                var bps: Long? = null
                var durMs: Long? = null
                try {
                    retriever.setDataSource(this@PlaybackService, uri)
                    bps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                    durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                } finally {
                    retriever.release()
                }

                if (bps != null && bps > 0) {
                    ((bps + 500L) / 1000L).toInt()
                } else if (durMs != null && durMs > 0) {
                    val sizeBytes = when (uri.scheme) {
                        "file" -> uri.path?.let { java.io.File(it).length() }
                        "content" -> contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
                        else -> null
                    }
                    if (sizeBytes != null && sizeBytes > 0) {
                        ((sizeBytes * 8000L) / durMs / 1000L).toInt().takeIf { it > 0 }
                    } else null
                } else null
            }.getOrNull()

            if (kbps != null && kbps > 0) {
                localBitrateCache[mediaId] = kbps
                withContext(Dispatchers.Main) {
                    if (player?.currentMediaItem?.mediaId == mediaId) {
                        publishNerdStats()
                    }
                }
            }
        }
    }

    /**
     * Known byte size of the playing item's own URI — local file,
     * content provider, or a `clen`/`contentLength` the stream URL
     * itself carries. Null when nobody stated it; never estimated.
     */
    private fun locationUriSizeBytes(mediaItem: MediaItem?): Long? {
        val uri = mediaItem?.localConfiguration?.uri?.toString() ?: return null
        return runCatching {
            val parsed = Uri.parse(uri)
            when (parsed.scheme) {
                "file" -> parsed.path?.let { java.io.File(it).takeIf { file -> file.isFile }?.length() }
                "content" -> contentResolver.query(parsed, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
                    }
                "http", "https" ->
                    parsed.getQueryParameter("clen")?.toLongOrNull()
                        ?: parsed.getQueryParameter("contentLength")?.toLongOrNull()
                else -> null
            }
        }.getOrNull()?.takeIf { it > 0L }
    }

    /**
     * Identity keys of the exact stream the decoder is reading, most
     * specific first: the active candidate's own URL (forced upgrade,
     * substituted/serving stream, or a direct http(s) item URI), then
     * the virtual playback URI bytes are delivered under above the
     * cache. Byte telemetry is keyed by these, so a size measured for
     * another candidate of the same track can never describe this
     * one — the zero-cross-source-bleed rule the pill already applies
     * to codec/source, extended to size/bitrate.
     */
    private fun activeStreamKeys(
        mediaId: String?,
        mediaItem: MediaItem?,
        measuredCodec: String? = null,
        measuredLossless: Boolean? = null,
    ): List<String?> {
        val uri = mediaItem?.localConfiguration?.uri
        val candidate = uri?.let { QualityUpgrade.forcedStream(it) }
            ?: mediaId?.let { StreamChoice.of(it) }
            ?: mediaId?.let { StreamChoice.downloadCandidateFor(it) }
        // A remembered candidate whose stated codec contradicts the
        // decoder is not the stream playing (fallback/revert left it
        // behind); its recorded size must not describe this audio.
        val candidateUrl = candidate?.takeIf { stream ->
            stream.format.normalizedCodec == null || measuredCodec == null ||
                LosslessPolicy.formatMatchesMeasured(
                    stream.format, measuredCodec, measuredLossless,
                )
        }?.url
            ?: uri?.takeIf { it.scheme == "http" || it.scheme == "https" }?.toString()
        return listOf(candidateUrl, uri?.toString())
    }

    /**
     * Live compressed kbps for [keys] from distinct bytes delivered
     * vs buffered media position, or null while the window is not
     * yet steady. Samples are taken on each publish; the baseline
     * resets whenever the stream identity changes, the buffered
     * position moves backwards (seek/transition), or a steady
     * measurement has just been taken (rolling window, so a VBR
     * stream's figure tracks its recent average rather than freezing
     * on the intro).
     */
    private fun liveMeasuredBitrateKbps(
        keys: List<String?>,
        bufferedMs: Long,
        durationMs: Long?,
    ): Int? {
        val key = keys.firstOrNull { !it.isNullOrBlank() } ?: return null
        val distinctBytes = StreamByteTelemetry.distinctBytesFor(keys)
        // Fully delivered (fast network buffered the whole track
        // before a slope window could form): distinct bytes over
        // the full duration is the exact average, manifest/init
        // overhead aside.
        if (durationMs != null && durationMs > 0L &&
            bufferedMs >= durationMs * 98 / 100 && distinctBytes > 0L
        ) {
            return NerdStats.compressedKbpsFromSize(distinctBytes, durationMs)
        }
        if (key != liveBitrateKey || bufferedMs < liveBaselineBufferedMs ||
            distinctBytes < liveBaselineBytes
        ) {
            liveBitrateKey = key
            liveBaselineBytes = distinctBytes
            liveBaselineBufferedMs = bufferedMs
            liveMeasuredKbps = null
            return null
        }
        val slope = NerdStats.liveKbpsFromSlope(
            deltaBytes = distinctBytes - liveBaselineBytes,
            deltaBufferedMs = bufferedMs - liveBaselineBufferedMs,
        )
        if (slope != null) {
            liveMeasuredKbps = slope
            liveBaselineBytes = distinctBytes
            liveBaselineBufferedMs = bufferedMs
        }
        return liveMeasuredKbps
    }

    private fun publishNerdStats(overrideFormat: Format? = null) {
        val player = player ?: return
        val mediaId = player.currentMediaItem?.mediaId
        val formatBelongsToCurrent = overrideFormat != null || audioFormatFor == null || audioFormatFor == mediaId
        val format = if (formatBelongsToCurrent) (overrideFormat ?: player.audioFormat) else null
        val measured = format?.measure()
        // A `dsd64`-style codec tag can still arrive in format metadata from
        // a source even though no DSD decoder is installed; when it does, the
        // DSD stream's own rate (2.8224 MHz for DSD64) is the honest figure
        // to show for the source.
        val dsd = format?.codecs?.takeIf { it.startsWith("dsd") }
        val dsdRateHz = dsd?.removePrefix("dsd")?.toIntOrNull()?.times(44_100)
        val rawFormatBitrate = when {
            format?.averageBitrate != null && format.averageBitrate > 0 -> (format.averageBitrate + 500) / 1000
            format?.bitrate != null && format.bitrate > 0 -> (format.bitrate + 500) / 1000
            else -> null
        }
        val isDolbyAtmos = NerdStats.isDolbyAtmosMime(format?.sampleMimeType)
        // Codec truth alone: a quiet FLAC under 450 kbps is still
        // lossless; the rate never overrules the decoder's mime.
        val isLossless = !isDolbyAtmos &&
            (dsd != null || NerdStats.isLosslessMime(format?.sampleMimeType))
        val isRawPcm = NerdStats.isRawPcm(format?.sampleMimeType)
        val pcmDataRate = measured?.pcmBitrateKbps

        val declared = NerdStats.declaredFormat(mediaId)
        // Codec, bitrate and source on the pill must describe
        // the same active candidate the decoder is measuring.
        // A claim from another candidate (FLAC declared over
        // measured AAC, AAC claimed over measured Opus) is
        // stale: its bitrate and source must not ride along.
        val measuredCodec = NerdStats.codecLabel(format?.sampleMimeType)
        val measuredLossless = format?.sampleMimeType?.let {
            !isDolbyAtmos && (dsd != null || NerdStats.isLosslessMime(it))
        }
        val validClaimed = if (!isLossless && format?.sampleMimeType != null && declared?.isLossless == true) {
            // Format claim only: deleting the recorded source name
            // here blanked the pill before candidate fallthrough.
            NerdStats.clearDeclaredFormatOnly(mediaId)
            null
        } else if (!LosslessPolicy.formatMatchesMeasured(
                declared, measuredCodec, measuredLossless,
            )
        ) {
            null
        } else {
            declared
        }
        // A claimed kbps that is exactly the PCM rate is not a
        // compressed bitrate measurement — providers state 1411 for
        // every 16-bit/44.1 kHz FLAC whatever the file compresses to.
        val validClaimedKbps = validClaimed?.kbps?.takeUnless { claimedKbps ->
            isLossless && !isRawPcm && NerdStats.isPcmRateKbps(
                claimedKbps,
                validClaimed.bitDepth ?: measured?.bitDepth,
                validClaimed.sampleRateHz ?: measured?.sampleRateHz,
                measured?.channels ?: 2,
            )
        }
        val pickedKbps = NerdStats.pickedBitrateKbps(mediaId)
        // Exact compressed bitrate, strict priority chain. The PCM
        // rate (1411/4608 kbps) is never a candidate here; it lives
        // only in the labelled PCM Data Rate row.
        //  1. Container/header average bitrate (Format.averageBitrate
        //     / bitrate when verified compressed, local retriever).
        //  2. Exact total bytes of this stream — HTTP Content-Length,
        //     Content-Range total on 206, cache/local/clen size —
        //     over the confirmed duration.
        //  3. The active candidate's own stated size/kbps (addon or
        //     format-picker cache for this exact URL).
        //  4. Live slope of distinct bytes delivered vs buffered
        //     media time (chunked/manifest streams with no total).
        val streamKeys = activeStreamKeys(
            mediaId, player.currentMediaItem, measuredCodec, measuredLossless,
        )
        val durationMs = player.duration.takeIf { it > 0L }
        val exactTotalBytes = StreamByteTelemetry.totalBytesFor(streamKeys)
            ?: locationUriSizeBytes(player.currentMediaItem)
            ?: validClaimed?.sizeBytes?.takeIf { it > 0L }
        val sizeKbps = NerdStats.compressedKbpsFromSize(exactTotalBytes, durationMs)
        val containerKbps = rawFormatBitrate?.takeUnless {
            isLossless && !isRawPcm && NerdStats.isPcmRateKbps(
                it, measured?.bitDepth, measured?.sampleRateHz,
                measured?.channels ?: 2,
            )
        }
        val localKbps = mediaId?.let { localBitrateCache[it] }
        val candidateKbps = validClaimedKbps
        val liveKbps = if (containerKbps == null && localKbps == null &&
            sizeKbps == null && candidateKbps == null
        ) {
            liveMeasuredBitrateKbps(
                streamKeys,
                player.bufferedPosition.coerceAtLeast(0L),
                durationMs,
            )
        } else {
            null
        }

        val (bitrate, provenance) = when {
            containerKbps != null ->
                Pair(containerKbps, TelemetryProvenance.AUTHORITATIVE)
            localKbps != null ->
                Pair(localKbps, TelemetryProvenance.AUTHORITATIVE)
            sizeKbps != null ->
                Pair(sizeKbps, TelemetryProvenance.MEASURED)
            // Candidate/picked figures are claims, not measurements:
            // UNKNOWN provenance renders them "(unverified)" (see
            // PipelineLabels.claimedBitrateText) instead of dressing
            // a catalogue's say-so as an authoritative rate. A picked
            // kbps may only ride when its candidate stated a codec
            // in the family the decoder is measuring — a JioSaavn
            // AAC pick must not describe a YouTube Opus fallback.
            candidateKbps != null ->
                Pair(candidateKbps, TelemetryProvenance.UNKNOWN)
            !isLossless && pickedKbps != null &&
                PipelineLabels.claimedKbpsMatchesMeasured(
                    declared?.codec, measuredCodec,
                ) ->
                Pair(pickedKbps, TelemetryProvenance.UNKNOWN)
            liveKbps != null ->
                Pair(liveKbps, TelemetryProvenance.MEASURED)
            // Raw PCM/WAV only: there the encoded rate really is the
            // PCM throughput. A compressed lossless stream with no
            // measured rate stays Unknown — substituting 1411 kbps
            // would fabricate a bitrate nobody measured.
            dsd == null && isRawPcm && pcmDataRate != null ->
                Pair(pcmDataRate, TelemetryProvenance.DERIVED)
            else ->
                Pair(null, TelemetryProvenance.UNKNOWN)
        }
        // "Measuring…" only while resolution is genuinely in flight:
        // a stream is open (bytes seen or a total known) but the
        // figure has not landed yet — duration unconfirmed, or the
        // live slope not yet steady. A stream with no byte facts at
        // all after that is honestly Unknown.
        val measuringIdentity = streamKeys.firstOrNull { !it.isNullOrBlank() }
        if (measuringIdentity != measuringKey) {
            measuringKey = measuringIdentity
            measuringAttempts = 0
        }
        if (bitrate != null) measuringAttempts = 0
        // Bounded: ~60s of 2s samples is far past any header/slope
        // landing; after that the honest answer is Unknown and the
        // republish loop stops.
        val bitrateMeasuring = bitrate == null && format != null &&
            measuringAttempts < 30 &&
            (exactTotalBytes != null ||
                StreamByteTelemetry.distinctBytesFor(streamKeys) > 0L ||
                player.playbackState == Player.STATE_BUFFERING)

        // Ordered fallthrough: first candidate passing the codec
        // gate + sanitization wins; identity always passes. A
        // stale FLAC claim over measured Opus falls through to
        // YouTube identity instead of Unknown.
        val pickedCandidate = LosslessPolicy.pickSourceCandidate(
            currentSourceCandidates(mediaId, player.currentMediaItem),
            measuredCodec, measuredLossless,
        )
        val candidateSourceName = pickedCandidate?.name
        val identitySource = pickedCandidate?.identity == true
        val rawSourceName = providerLabel(candidateSourceName ?: "Unknown")
        // Measured lossy playback never displays a lossless source
        // name: "Lossless FLAC · JioSaavn" reads "JioSaavn", a bare
        // "Lossless FLAC" / "Hi-Res FLAC" reads "Unknown" — never a
        // fabricated "YouTube". Genuine FLAC keeps its name.
        // Resolved from every piece of metadata in hand — stated
        // name, measured lossiness, and the active stream's URL
        // host — so a JioSaavn AAC rendition reads "JioSaavn" (or
        // "JioSaavn (Ext)" when an extension/addon handed it over)
        // instead of blanking to Unknown because its label was only
        // format words.
        val safeSourceName = SourceLabels.resolveDisplaySourceName(
            raw = rawSourceName,
            isLossless = isLossless,
            url = streamKeys.firstOrNull { !it.isNullOrBlank() },
            fromExtension = candidateSourceName != null &&
                !identitySource &&
                SourceLabels.providerFromUrl(
                    streamKeys.firstOrNull { !it.isNullOrBlank() },
                ) == "JioSaavn" &&
                !candidateSourceName.equals("JioSaavn", ignoreCase = true),
            fallback = "Unknown",
        ) ?: "Unknown"
        val currentMediaItem = player.currentMediaItem
        val locationUri = currentMediaItem?.localConfiguration?.uri?.toString()
        // Exact size from the stream actually read (Content-Length /
        // Content-Range / cache / candidate), not only local files:
        // TRACK INFO shows File Size for streamed tracks too.
        val fileSizeBytes = exactTotalBytes
        // The real audio session, read back from the player rather
        // than the value captured before any AudioTrack existed.
        if (player.audioSessionId > 0) {
            AppSettings.audioSessionId.value = player.audioSessionId
            AudioOutputStatus.publishAudioSessionId(player.audioSessionId)
        }

        NerdStats.current.value = NerdStats.Snapshot(
            mimeType = dsd?.let { "audio/$it" } ?: format?.sampleMimeType,
            bitrateKbps = bitrate,
            bitrateProvenance = provenance,
            pcmDataRateKbps = if (isLossless) pcmDataRate else null,
            sampleRateHz = dsdRateHz ?: measured?.sampleRateHz,
            channels = measured?.channels,
            bitDepth = if (dsd != null) 1 else if (isLossless) measured?.bitDepth else null,
            claimed = validClaimed,
            sourceName = safeSourceName,
            requestedQuality = AppSettings.effectiveAudioQuality,
            container = when (format?.containerMimeType) {
                "audio/x-dsf" -> "DSF"
                "audio/x-dff" -> "DFF"
                else -> null
            },
            trackTitle = currentMediaItem?.mediaMetadata?.title?.toString(),
            trackArtist = currentMediaItem?.mediaMetadata?.artist?.toString(),
            locationUri = locationUri,
            fileSizeBytes = fileSizeBytes,
            bitrateMeasuring = bitrateMeasuring,
        )
        NerdStats.onMeasuredFormat(
            mediaId,
            StreamFormat(
                // The decoder's own codec, never a hardcoded "flac":
                // an ALAC/WAV stream recorded as FLAC poisoned every
                // later family match against this measurement.
                codec = dsd ?: measuredCodec,
                kbps = bitrate,
                sampleRateHz = dsdRateHz ?: measured?.sampleRateHz,
                bitDepth = if (dsd != null) 1 else if (isLossless) measured?.bitDepth else null,
                sizeBytes = fileSizeBytes,
            ),
        )
        // While the bitrate is still measuring, sample again soon:
        // the live slope needs samples seconds apart, and a total
        // learned from headers should reach the pill promptly, not
        // at the 15s progress tick. One coalesced job, keyed to the
        // track it was scheduled for.
        if (bitrateMeasuring && measuringRepublishJob?.isActive != true) {
            measuringAttempts++
            val scheduledFor = mediaId
            measuringRepublishJob = scope.launch {
                delay(2_000L)
                if (player?.currentMediaItem?.mediaId == scheduledFor) {
                    publishNerdStats()
                }
            }
        }
    }

    /** Serialize only the bounded window needed for a future cold-start resume. */
    private fun saveQueueSnapshot(player: ExoPlayer) {
        if (ListenTogether.state.value.inParty) return
        if (player.mediaItemCount == 0) {
            persistedQueueStart = 0
            LastPlayed.clear()
            BoundedContextPersistence.clear()
            return
        }
        val range = LastPlayed.window(player.mediaItemCount, player.currentMediaItemIndex)
        if (range.isEmpty()) return
        persistedQueueStart = range.first
        LastPlayed.saveQueue(
            songs = range.map { player.getMediaItemAt(it).toSong() },
            index = player.currentMediaItemIndex - range.first,
        )
        saveBoundedContextSnapshot(player)
        savePlaybackState(player)
    }

    /** Make the newly installed radio queue the durable cold-start boundary. */
    private fun saveQueueSnapshotImmediately(player: ExoPlayer) {
        if (ListenTogether.state.value.inParty) return
        if (player.mediaItemCount == 0) {
            persistedQueueStart = 0
            LastPlayed.clearImmediately()
            BoundedContextPersistence.clearImmediately()
            return
        }
        val range = LastPlayed.window(player.mediaItemCount, player.currentMediaItemIndex)
        persistedQueueStart = range.first
        LastPlayed.saveQueueImmediately(
            songs = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).toSong() },
            index = player.currentMediaItemIndex,
            positionMs = player.currentPosition,
        )
        saveBoundedContextSnapshot(player, immediately = true)
    }

    /** Capture logical state and only the materialized bounded projection. */
    private fun saveBoundedContextSnapshot(player: ExoPlayer, immediately: Boolean = false) {
        if (ListenTogether.state.value.inParty) return
        val window = boundedContextWindow ?: return
        val context = boundedContextRegistry.snapshot() ?: return
        val source = boundedContextSource ?: return
        if (context.contextToken != boundedContextToken || context.songs.isEmpty()) return
        if (player.mediaItemCount == 0) return
        val currentIndex = player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1)
        val range = LastPlayed.window(player.mediaItemCount, currentIndex)
        if (range.isEmpty()) return
        val entries = range.map { index ->
            val item = player.getMediaItemAt(index)
            BoundedContextPersistence.Entry(
                song = item.toSong(),
                canonicalIndex = if (item.queueTier == QueueTier.CONTEXT) item.canonicalIndex else null,
                cycleId = if (item.queueTier == QueueTier.CONTEXT) item.contextCycleId else null,
            )
        }
        val state = BoundedContextPersistence.State(
            context = context,
            source = source,
            window = window.snapshot(),
            entries = entries,
            currentIndex = currentIndex - range.first,
            positionMs = player.currentPosition,
        )
        if (immediately) BoundedContextPersistence.saveImmediately(state) else BoundedContextPersistence.save(state)
    }

    /** Drop every service-side reference that could resurrect the former queue. */
    private fun beginRadioQueue() {
        crossfade?.onSkipRequested()
        clearBoundedContext()
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        repeatAllStash = emptyList()
        repeatAllStashSeed = null
        sessionSongHistory.clear()
        persistedQueueStart = 0
        LastPlayed.clearImmediately()
    }

    /** Persist index and position without touching or serializing queue contents. */
    private fun savePlaybackState(player: ExoPlayer) {
        if (player.mediaItemCount == 0) return
        if (boundedContextWindow != null && !ListenTogether.state.value.inParty) {
            BoundedContextPersistence.savePlaybackState(
                currentEntryId = player.currentMediaItem?.queueEntryId,
                positionMs = player.currentPosition,
            )
        }
        LastPlayed.savePlaybackState(
            index = player.currentMediaItemIndex - persistedQueueStart,
            positionMs = player.currentPosition,
        )
    }

    /** Restore the bounded queue without preparing or resolving a stream. */
    private fun restoreLastQueue(player: ExoPlayer): Boolean {
        val last = LastPlayed.load() ?: return false
        persistedQueueStart = 0
        player.setMediaItems(last.songs.map { it.toMediaItem() }, last.index, last.positionMs)
        return true
    }

    /**
     * Restore the logical bounded context first, falling back to the unchanged
     * LastPlayed physical snapshot when the new record is absent or unsafe.
     */
    private fun restoreBoundedQueueOrLast(player: ExoPlayer): Boolean {
        val persisted = BoundedContextPersistence.load()
        if (persisted != null && restoreBoundedQueue(player, persisted)) return true
        if (persisted != null) BoundedContextPersistence.clearImmediately()
        return restoreLastQueue(player)
    }

    private fun restoreBoundedQueue(
        exoPlayer: ExoPlayer,
        persisted: BoundedContextPersistence.State,
    ): Boolean {
        val projected = BoundedContextPersistence.restoreProjection(
            persisted,
            repeatAll = exoPlayer.repeatMode == Player.REPEAT_MODE_ALL,
        ) ?: return false
        val restoredWindow = runCatching { QueueWindow.restore(projected.window) }.getOrNull()
            ?: return false
        if (restoredWindow.canonicalSize != projected.context.songs.size) return false
        val restoredCurrent = restoredWindow.currentCanonicalIndex ?: return false
        if (projected.currentIndex !in projected.entries.indices) return false

        val restoredContext = runCatching {
            boundedContextRegistry.restore(projected.context)
        }.getOrNull() ?: return false
        if (restoredContext.songs.isEmpty()) return false

        val contextToken = restoredContext.contextToken
        val canonicalMediaItems = restoredContext.songs.mapIndexed { index, song ->
            val canonical = song.copy(queueEntryId = "context:$contextToken:$index")
            QueueShuffle.withQueueMetadata(
                canonical.toMediaItem(),
                newEntryId = canonical.queueEntryId,
                newCanonicalIndex = index,
                newTier = QueueTier.CONTEXT,
            )
        }
        QueueShuffle.setCanonicalContext(canonicalMediaItems)

        val items = projected.entries.map { entry ->
            val canonicalIndex = entry.canonicalIndex
            if (canonicalIndex == null) {
                entry.song.toMediaItem()
            } else {
                boundedMediaItem(
                    entry.song.copy(queueTier = QueueTier.CONTEXT),
                    canonicalIndex,
                    entry.cycleId ?: restoredWindow.cycleId,
                )
            }
        }
        if (items.size != projected.entries.size) return false

        boundedContextWindow = restoredWindow
        boundedContextToken = contextToken
        boundedContextSource = persisted.source
        boundedContextRequest = BoundedContextRequests.restore(
            BoundedContextRequests.Request(
                songs = restoredContext.songs,
                startIndex = restoredCurrent,
                source = persisted.source,
                continuationToken = restoredContext.continuationToken,
                shuffle = restoredWindow.isShuffleEnabled,
            ),
        )
        boundedEditState = BoundedQueueEdits.invalidateContext(boundedEditState)
        persistedQueueStart = 0
        exoPlayer.setMediaItems(items, projected.currentIndex, projected.positionMs)
        startBoundedContinuationLoading(contextToken)
        return true
    }

    /**
     * PCM sample depth the renderer settled on, in bits.
     *
     * This is the figure that decides whether a hi-res file is being played as
     * one. A 24-bit FLAC whose renderer reports 16-bit PCM has been truncated
     * somewhere between the decoder and the sink, and no other number on the
     * stats line would show it — the sample rate and the codec both survive
     * that unharmed.
     *
     * `ENCODING_INVALID` and `NO_VALUE` mean the renderer hasn't said, which is
     * common for pass-through and for formats decoded straight to float, and
     * is reported as unknown rather than as a failure.
     */
    private fun bitDepthOf(pcmEncoding: Int): Int? = when (pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
        C.ENCODING_PCM_FLOAT -> 32
        else -> null
    }

    /**
     * Tell the home-screen widgets what is playing.
     *
     * Kept out of [saveQueue] even though every caller does both: that one also
     * runs from the per-second sampler in [reportProgress], and pushing a bitmap
     * to the launcher once a second would be a lot of work to redraw the same
     * picture.
     *
     * [playing] overrides what the player reports, for the one caller that knows
     * better than it does — teardown, where the player is still nominally set to
     * play right up to the moment it is released.
     */
    private fun publishWidgetState(playing: Boolean? = null) {
        val exoPlayer = player
        val reported: Player? = mediaSession?.player ?: exoPlayer
        val actuallyPlaying = playing ?: (!isFadingOutToPause && (reported?.let {
            it.playWhenReady &&
                it.playbackState != Player.STATE_ENDED &&
                (it.playbackState != Player.STATE_IDLE || it.playerError == null)
        } ?: false))

        val song = reported?.currentMediaItem?.toSong() ?: exoPlayer?.currentMediaItem?.toSong()
        if (song == null) {
            MediaWidgetSnapshot.setPlaying(this, false)
            val baseSnapshot = MediaWidgetSnapshot.load(this).copy(isPlaying = false)
            MediaWidgetSnapshot.save(this, baseSnapshot, commitSync = false)
            MediaWidget.refresh(this)
            return
        }
        // LikeState only knows ratings this process has seen: a fresh service
        // started from the widget or a restart has none until something seeds
        // it. Unknown is not "not liked", so keep what was last published for
        // this same track rather than emptying a heart that was right.
        val liked = LikeState.overrides.value[song.videoId]?.let { it == LikeStatus.LIKE }
            ?: MediaWidgetSnapshot.load(this).takeIf { it.mediaId == song.videoId }?.isLiked
            ?: false
        val snapshot = MediaWidgetSnapshot(
            mediaId = song.videoId,
            title = song.title,
            artist = song.artist,
            artworkUrl = song.thumbnailUrl,
            isPlaying = actuallyPlaying,
            hasPrevious = exoPlayer?.hasPreviousMediaItem() ?: false,
            hasNext = exoPlayer?.hasNextMediaItem() ?: false,
            isLiked = liked,
            canLike = canLike(exoPlayer?.currentMediaItem),
            shuffleEnabled = QueueShuffle.enabled.value,
            // The clock on the widget's progress bar. Position is read through
            // the session player like everything else here, so a Cast or watch
            // speaker reports where it actually is rather than where this
            // process last left off. Unknown position reads as zero.
            positionMs = reported?.currentPosition?.coerceAtLeast(0L) ?: 0L,
            durationMs = reported?.duration?.coerceAtLeast(0L) ?: 0L,
        )
        // apply(), not commit(): this runs on play callbacks on the main
        // thread, and a synchronous disk write per event was churn. The
        // teardown publish keeps commitSync so the stopped state survives.
        if (snapshot != lastPublishedWidgetSnapshot) {
            lastPublishedWidgetSnapshot = snapshot
            MediaWidgetSnapshot.save(this, snapshot, commitSync = false)
            MediaWidget.refresh(this)
        }
        // The watch app follows the widget — same moments, same snapshot.
        reported?.let { WearBridge.publish(this, snapshot, it, actuallyPlaying) }
    }

    private var lastPublishedWidgetSnapshot: MediaWidgetSnapshot? = null
    private var lastDirectProbeKey: Triple<Int, Int, Int>? = null
    private var lastDirectProbeResult: DirectAudioProbe.DirectSupport =
        DirectAudioProbe.DirectSupport.NONE

    private var foreignCachePurgeJob: Job? = null

    /**
     * Lets go of whatever an addon or module served, and whatever Automix
     * downloaded only to analyse, for tracks the queue has moved past — see
     * [AudioCache.dropForeignEntries].
     *
     * Delayed so a crossfade has finished with the outgoing track, and a
     * run of skips collapses into one pass. The tracks around the playhead
     * are kept: they may still be read, seeked through or analysed.
     */
    private fun scheduleForeignCachePurge() {
        foreignCachePurgeJob?.cancel()
        foreignCachePurgeJob = scope.launch {
            delay(FOREIGN_CACHE_PURGE_DELAY_MS)
            val exoPlayer = player ?: return@launch
            val keep = buildSet {
                exoPlayer.currentMediaItem?.mediaId?.let(::add)
                val current = exoPlayer.currentMediaItemIndex
                if (current != C.INDEX_UNSET) {
                    val window = (current - 1)..(current + FOREIGN_CACHE_KEEP_AHEAD)
                    for (index in window) {
                        if (index in 0 until exoPlayer.mediaItemCount) add(exoPlayer.getMediaItemAt(index).mediaId)
                    }
                }
                spare?.currentMediaItem?.mediaId?.let(::add)
            }
            AudioCache.dropForeignEntries(keep)
        }
    }

    /**
     * Hands the cache the queue ahead of the one playing: [AudioCache.QUEUE_DEPTH]
     * tracks is more than it does anything with, but it decides that, not this.
     */
    private fun prefetchAround(player: ExoPlayer) {
        if (AppSettings.isOffline) return
        val nextIndex = player.nextMediaItemIndex
        val upcomingSongs = if (nextIndex != C.INDEX_UNSET) {
            val end = (nextIndex + AudioCache.QUEUE_DEPTH - 1).coerceAtMost(player.mediaItemCount - 1)
            (nextIndex..end).map { index -> player.getMediaItemAt(index).toSong() }
        } else {
            emptyList()
        }
        // So whatever read-ahead writes for these can be named in the Cached
        // songs folder; its own requests carry nothing but an id.
        AudioCache.noteSongs(upcomingSongs)
        val preferAudio = AppSettings.preferMusicOnly.value
        val request = preferAudio to upcomingSongs.map { it.videoId }
        if (request == preferredPrefetchRequest) return
        preferredPrefetchRequest = request
        preferredPrefetchJob?.cancel()

        fun warm(songs: List<Song>) {
            // Pre-resolve the next track's UMtify FLAC stream as soon as the queue enters this item.
            if (upcomingSongs.isNotEmpty()) {
                prefetchNextQueueItem(player)
            }
            AudioCache.prefetchQueue(
                songs.map { song ->
                    // The title, artist and runtime the item was built with —
                    // see [Song.toMediaItem]. Read from the queued item because
                    // read-ahead has no other way to reach this metadata.
                    AudioCache.Upcoming(
                        mediaId = song.videoId,
                        target = TrackMatcher.targetOf(song),
                    )
                },
            )
        }

        val next = upcomingSongs.firstOrNull()
        if (!preferAudio || next?.isVideo != true) {
            preferredPrefetchJob = null
            warm(upcomingSongs)
            return
        }

        // Do not warm the video's bytes while its catalogue lookup is in
        // flight: if that lookup succeeds, playback will ask for a different
        // media id and every byte spent on the video would be wasted. An
        // unchanged result is the fallback and is warmed on the same path.
        AudioCache.cancel()
        preferredPrefetchJob = scope.launch {
            val preferred = runCatching { YtMusicRepository.resolveAudio(next) }
                .onFailure {
                    TrackLog.d(
                        "BitChord",
                        "music-only queue warm-up fell back to video: ${it.message}",
                        about = next.videoId,
                    )
                }
                .getOrDefault(next)
            if (preferredPrefetchRequest != request) return@launch
            warm(listOf(preferred) + upcomingSongs.drop(1))
        }
    }

    /** Stops both rendition selection and byte read-ahead, and makes resume retry. */
    private fun cancelPrefetch() {
        preferredPrefetchRequest = null
        preferredPrefetchJob?.cancel()
        preferredPrefetchJob = null
        nextPrefetchJob?.cancel()
        nextPrefetchJob = null
        AudioCache.cancel()
    }

    /**
     * Attaches the next track's cover to its metadata as bytes, while it is
     * still queued rather than playing.
     *
     * The session publishes whatever the current [MediaItem] carries, and a
     * streamed item carries a `https` artwork URI. Surfaces that decode that
     * URI themselves — the notification, through the loader handed to the
     * session builder — get their cover; surfaces that only read the bitmap
     * Media3 puts in the legacy metadata bundle get nothing, because that
     * entry is made from `artworkData` and this app never had any. Which is
     * the difference between a lock screen that describes the track correctly
     * and an OEM pill that either shows no cover or does not appear.
     *
     * Doing it here, one track ahead of the playhead, is what keeps the cost
     * honest. [Player.replaceMediaItem] rebuilds that window's media source, so
     * applied to the *playing* item it re-runs the stream resolver and the
     * listener hears the gap; applied to a queued one it changes nothing the
     * player has committed to, and the cover is already in hand — decoded from
     * the same cache entry the row on screen filled — by the time the track
     * reaches the front. The first track of a session is the one exception
     * this cannot reach, and it keeps relying on the notification's loader.
     *
     * Skipped while another surface owns the queue: a party's copy and a Cast
     * receiver both track this playlist, and a metadata-only rewrite would
     * look to them like the listener edited the running order.
     */
    private fun publishArtworkBytes(exoPlayer: ExoPlayer) {
        if (ListenTogether.state.value.inParty || castPlayback.active) return
        if (crossfade?.isTransitioning() == true) return
        val index = exoPlayer.nextMediaItemIndex
        if (index == C.INDEX_UNSET || index !in 0 until exoPlayer.mediaItemCount) return
        val item = exoPlayer.getMediaItemAt(index)
        val artworkUri = item.mediaMetadata.artworkUri ?: return
        if (item.mediaMetadata.artworkData != null) return
        val target = index to artworkUri
        if (target == artworkBytesTarget) return
        artworkBytesTarget = target
        artworkBytesJob?.cancel()
        artworkBytesJob = scope.launch {
          try {
            val bytes = sessionArtworkBytes(applicationContext, artworkUri)
            if (artworkBytesTarget == target) artworkBytesTarget = null
            if (bytes == null) return@launch
            val active = player ?: return@launch
            // The queue moved on, or moved this track out of the slot it was
            // loaded for. Either way the bytes belong to nothing now.
            if (active.nextMediaItemIndex != index) return@launch
            val pending = active.getMediaItemAt(index)
            if (pending.mediaId != item.mediaId || pending.mediaMetadata.artworkData != null) {
                return@launch
            }
            active.replaceMediaItem(
                index,
                pending.buildUpon()
                    .setMediaMetadata(
                        pending.mediaMetadata.buildUpon()
                            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                            .build(),
                    )
                    .build(),
            )
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            TrackLog.w("BitChord", "next-track artwork bytes failed", error)
          }
        }
    }

    /**
     * Puts the *playing* track's cover into the session metadata as bytes.
     *
     * [publishArtworkBytes] can only reach the queue ahead of the playhead,
     * because rewriting the current window's `MediaItem` rebuilds its media
     * source and the listener hears the stream re-resolve. The playlist metadata
     * has no such hold on the audio: `Player.getMediaMetadata()` is the playlist
     * metadata with the current item's own fields written over it, and that
     * merge copies only the fields the item actually sets. So an item carrying
     * an `artworkUri` but no `artworkData` leaves ours in the merged result.
     *
     * That merged bitmap is what the legacy bundle the platform session publishes
     * is built from — `METADATA_KEY_ALBUM_ART` — which is the entry surfaces read
     * when they decline to fetch a URI themselves. It is also
     * the difference between a lock screen showing a cover and showing a note.
     *
     * The first track of a session used to have no route at all; now the queued
     * rewrite covers the tracks after it and this one covers the track under the
     * playhead, so the whole run has bytes from the moment it starts. A track
     * with no cover of its own gets the app's own sleeve through the same door,
     * which is also the only way the default reaches surfaces that read bytes
     * and never fetch a URI.
     */
    private fun publishCurrentArtworkBytes(exoPlayer: ExoPlayer) {
        if (ListenTogether.state.value.inParty || castPlayback.active) return
        val metadata = exoPlayer.currentMediaItem?.mediaMetadata
        if (metadata?.artworkData != null) return
        val artworkUri = metadata?.artworkUri
        if (artworkUri == null) {
            // A track with no cover of its own gets UMtify's sleeve. This branch
            // has to write even when the field is already filled, because what
            // fills it is the *previous* track's cover — the merged metadata the
            // notification is built from copies that onto a song which has none,
            // which is the stale-art bug this always had and the bare note glyph
            // on the surfaces that cleared it. One picture, put here, is the same
            // answer everywhere.
            if (currentArtworkIsDefault) return
            currentArtworkBytesJob?.cancel()
            currentArtworkBytesTarget = null
            currentArtworkBytesJob = scope.launch {
              try {
                val bytes = defaultSessionArtworkBytes(applicationContext) ?: return@launch
                val active = player ?: return@launch
                // The playhead moved to a track that does have a cover; the
                // sleeve belongs to nothing now.
                if (active.currentMediaItem?.mediaMetadata?.artworkUri != null) return@launch
                active.playlistMetadata = active.playlistMetadata.buildUpon()
                    .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                    .build()
                currentArtworkIsDefault = true
                triggerNotificationUpdate()
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (error: Exception) {
                TrackLog.w("BitChord", "default artwork bytes failed", error)
              }
            }
            return
        }
        // A repeat call for the track already being loaded is the one case worth
        // dropping; every other one means the playhead moved to a new cover.
        if (currentArtworkBytesTarget == artworkUri && currentArtworkBytesJob?.isActive == true) return
        currentArtworkBytesJob?.cancel()
        currentArtworkBytesTarget = artworkUri
        currentArtworkBytesJob = scope.launch {
          try {
            val bytes = sessionArtworkBytes(applicationContext, artworkUri)
            if (currentArtworkBytesTarget == artworkUri) currentArtworkBytesTarget = null
            if (bytes == null) return@launch
            val active = player ?: return@launch
            if (active.currentMediaItem?.mediaMetadata?.artworkUri != artworkUri) return@launch
            active.playlistMetadata = active.mediaMetadata.buildUpon()
                .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                .build()
            currentArtworkIsDefault = false
            // A metadata event alone does not redraw the notification — Media3
            // rebuilds it on playback-state, timeline and loading changes — so
            // ask for the repaint once the bytes are actually in hand.
            triggerNotificationUpdate()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            TrackLog.w("BitChord", "current artwork bytes failed", error)
          }
        }
    }

    /**
     * Fast backstop for the lossless pipeline. The 15s progress
     * sampler was the only periodic trigger, so picker evidence
     * (FLAC listed while lossy plays) or a pending hunt could sit
     * up to 15s before anyone looked again — most of the load
     * window spent waiting to start. Every gate inside
     * [lookForBetterCopy] is cheap and idempotent; 3s keeps the
     * normal -> 16-bit -> 24-bit pipeline moving without a
     * search storm (single-flight job + retry backoff govern).
     */
    private fun watchLosslessUpgrade() {
        scope.launch {
            while (isActive) {
                delay(3_000L)
                try {
                    val current = player
                    if (current != null && current.isPlaying &&
                        !AppSettings.isManualOfflineMode.value
                    ) {
                        lookForBetterCopy(current)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    TrackLog.w("BitChord", "lossless recheck tick failed", error)
                }
            }
        }
    }

    /**
     * Feeds played-seconds to [PlaybackTracker]. The tracker can't read the
     * player itself — ExoPlayer is confined to this thread — and a history
     * entry with no watchtime behind it barely registers as a listen, so the
     * sampling has to come from here.
     */
    private fun reportProgress() {
        scope.launch {
            while (isActive) {
              try {
                // Re-read every tick rather than captured once: the session
                // moves between two players, and a sampler pinned to the one
                // that happened to be first would go on reporting a player that
                // has been silent since the last crossfade.
                val player = this@PlaybackService.player
                if (player != null && player.isPlaying) {
                    lastPositionSeconds = player.currentPosition / 1000
                    player.currentMediaItem?.mediaId?.let {
                        PlaybackTracker.onProgress(it, lastPositionSeconds)
                    }
                    // The device's own listening record — see [ListeningRecorder],
                    // which counts wall-clock time between ticks rather than
                    // reading the position. This loop is the only place in the app
                    // that ticks exactly while audio is coming out, which is what
                    // makes it the right place to count from.
                    player.currentMediaItem?.toSong()?.let {
                        ListeningRecorder.onSample(it, player.duration)
                    }
                    // Only two primitive preference values. Queue JSON is
                    // written from onTimelineChanged, never from this loop.
                    savePlaybackState(player)
                    // The widgets' seek bars, at a coarser beat than the
                    // sampler: a widget push re-renders and ships a bitmap, and
                    // doing that every five seconds to move a bar a few pixels is
                    // more work than the accuracy is worth. The glass itself
                    // is cached against the track, so this costs a RemoteViews
                    // rebuild rather than a redraw.
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastWidgetProgressAt >= WIDGET_PROGRESS_MS) {
                        lastWidgetProgressAt = now
                        publishWidgetState()
                    }
                    // The renderer can settle on its format a moment after the
                    // track change, which no callback of ours follows up on.
                    publishNerdStats()
                    // The backstop for the second look. The callbacks that
                    // start it fire at moments a track may not be resolved
                    // yet — the resolve happens on the loader thread when the
                    // source is opened, which for a track skipped to directly
                    // is after its own transition has been and gone. Cheap to
                    // repeat: it returns immediately unless the track is
                    // pending and nothing is already looking.
                    lookForBetterCopy(player)
                    // Backstop for the near-end prefetch, whose primary driver
                    // is the lyrics ticker; deduped inside, so the overlap is
                    // free and a stopped lyrics ticker no longer changes
                    // prefetch timing.
                    checkNearEndPrefetch()
                }
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (error: Exception) {
                // One bad tick (a stats write, a widget push, a stale
                // player read) must not end the sampler for the rest
                // of the session; the next tick retries from live state.
                TrackLog.w("BitChord", "progress sampler tick failed", error)
              }
                delay(PROGRESS_SAMPLE_MS)
            }
        }
    }

    /**
     * Pause when the sleep timer runs out.
     *
     * `collectLatest` is what makes re-setting the timer work: the pending wait
     * is cancelled and restarted on the new deadline instead of both firing.
     */
    private fun watchSleepTimer() {
        scope.launch {
            SleepTimer.deadline.collectLatest { deadline ->
                if (deadline == null) return@collectLatest
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining > 0) delay(remaining)
                player?.let { p -> performFadeOutPause(p) { p.pause() } }
                SleepTimer.cancel()
            }
        }
    }

    /**
     * Buffers as far ahead as a whole track rather than a rolling window.
     *
     * Media3's audio default stops loading at 13 buffer segments — around 830kB,
     * or 40 seconds of a 160kbps stream — and everything past that is fetched
     * only as playback consumes it. Since the data source writes through to
     * [AudioCache], how far ahead the player loads is also how much of the
     * track ends up on disk, and a seek past the buffered part is the one that
     * has to wait on the network.
     *
     * This matters for the track playback *starts* on. Everything after it is
     * on disk in full before it is reached, read ahead while it was still the
     * queued track — a first track has had no such chance.
     *
     * The byte ceiling is what governs; the duration is set past any song so
     * that it never becomes the binding constraint.
     *
     * Two further departures from the defaults, both about how long the
     * listener waits for sound:
     *
     *  - **Back buffer.** Media3 keeps nothing behind the playhead, so a seek
     *    *backwards* drops the buffer and reloads, while a seek forwards lands
     *    in samples already held. Half a minute of history closes that gap for
     *    the seek people actually make — nudging back a few seconds to catch a
     *    lyric — and it is deliberately no longer than that. The byte ceiling
     *    above counts *everything* the player holds, history included, so a
     *    back buffer wide enough to keep a whole track would spend the entire
     *    read-ahead budget on audio already heard: past the ceiling, loading
     *    stops, and since every second played moves a second from the front of
     *    the buffer to the back, the total never falls again and it never
     *    restarts. Read-ahead collapses and the track stalls every couple of
     *    seconds for the rest of its length. Seeking further back than this
     *    window is a disk read anyway, not a network one — [AudioCache] has
     *    written every byte already played.
     *  - **Thresholds to (re)start playback.** The defaults — 2.5s of audio
     *    before starting, 5s before resuming after a rebuffer — are sized for
     *    streaming video over a network that might stall again. Here the bytes
     *    are usually already on disk, so those seconds are spent waiting on a
     *    buffer that fills instantly and are simply dead air after a seek.
     *    Resuming is given more room than starting: a stall means the network
     *    is genuinely struggling, and coming back with a second of audio in
     *    hand only buys the next stall.
     */
    private fun farBufferingLoadControl() = DefaultLoadControl.Builder()
        // Start/resume thresholds stay low: every swap, revert
        // and rebuffer pays them in silence, and 2.5s/6s turned
        // each into seconds of dead air on a paced link.
        .setBufferDurationsMs(
            /* minBufferMs = */ 30_000,
            /* maxBufferMs = */ 120_000,
            /* bufferForPlaybackMs = */ 1_200,
            /* bufferForPlaybackAfterRebufferMs = */ 2_500,
        )
        .setPrioritizeTimeOverSizeThresholds(false)
        .setTargetBufferBytes(
            com.music.bitchord.ui.performance.HeapBudget
                .playerBufferBytes(Runtime.getRuntime().maxMemory()),
        )
        .setBackBuffer(/* backBufferDurationMs = */ BACK_BUFFER_MS, /* retainBackBufferFromKeyframe = */ true)
        .build()

    private var lastPrefetchedNearEndIndex: Int = C.INDEX_UNSET
    private val prefetchedNextTracksAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Pre-resolves the next 2 tracks' stream URLs in the queue 15 seconds before the
     * current track ends so track transitions and skips start near-instantly.
     */
    private fun checkNearEndPrefetch() {
        val exoPlayer = player ?: return
        if (!exoPlayer.isPlaying) return
        // Starving playhead first; do not mark the index, so
        // the next tick retries once the cushion recovers.
        if (playheadStarvingNow()) return
        val duration = exoPlayer.duration
        val pos = exoPlayer.currentPosition
        if (duration > 0 && (duration - pos) <= 15_000L) {
            val nextIndex = exoPlayer.nextMediaItemIndex
            if (nextIndex != C.INDEX_UNSET && nextIndex != lastPrefetchedNearEndIndex) {
                lastPrefetchedNearEndIndex = nextIndex
                prefetchNextQueueItem(exoPlayer)
            }
        }
    }

    /**
     * Whether an Atmos rendition may be asked for right now:
     * the listener's switch (default and stored value
     * untouched) and a decoder that can render it — native
     * Atmos, plain E-AC-3, or the bundled FFmpeg renderer.
     * Without any decode path, asking only buys a
     * vendor-decoder failure at playback start. Not
     * network-gated: Atmos is a lossy rendition the switch
     * alone has always decided, including on mobile data.
     */
    private fun wantsDolbyAtmosNow(): Boolean =
        SourceResolver.atmosAskAllowedNow()

    /**
     * Whether the playing stream is starving: buffering, or
     * playing on a thin cushion. Background network work
     * (prefetch, drain, hunt, analysis) yields to it.
     */
    private fun playheadStarvingNow(): Boolean {
        // Player getters are Main-only; a future synchronous
        // off-main caller degrades to no-throttle, never crash.
        if (android.os.Looper.myLooper() !=
            android.os.Looper.getMainLooper()
        ) {
            return false
        }
        val exoPlayer = player ?: return false
        return LosslessPolicy.playheadStarving(
            playWhenReady = exoPlayer.playWhenReady,
            stateBuffering =
                exoPlayer.playbackState == Player.STATE_BUFFERING,
            bufferedMs = exoPlayer.bufferedPosition,
            positionMs = exoPlayer.currentPosition,
            durationMs = exoPlayer.duration,
        )
    }

    private fun prefetchNextQueueItem(exoPlayer: Player, forceRefresh: Boolean = false) {
        // Read-ahead is network work; Offline Mode ends it and no
        // listener re-arm during the prune may restart it.
        if (AppSettings.isOffline) return
        if (!forceRefresh && playheadStarvingNow()) return
        val upcomingSongs = collectUpcomingSongs(exoPlayer, limit = 2)
        if (upcomingSongs.isEmpty()) return

        val now = System.currentTimeMillis()
        val toPrefetch = upcomingSongs.filter { song ->
            val prevAt = prefetchedNextTracksAtMs[song.videoId] ?: 0L
            forceRefresh || (now - prevAt >= 120_000L)
        }
        if (toPrefetch.isEmpty()) return

        if (prefetchedNextTracksAtMs.size > 128) {
            val cutoff = now - 120_000L
            prefetchedNextTracksAtMs.entries.removeIf { it.value < cutoff }
        }
        toPrefetch.forEach { prefetchedNextTracksAtMs[it.videoId] = now }

        // Player state is captured here, on the caller's (main) thread:
        // ExoPlayer is main-thread confined, and reading the current item
        // from the IO job below was an off-main player access. The job
        // works from this snapshot; a queue that moves on mid-prefetch is
        // rechecked by the next prefetch, and remembering a substitute
        // for a track that has since become current is already guarded
        // by the upgrade-job check inside.
        val currentMediaId = exoPlayer.currentMediaItem?.mediaId

        nextPrefetchJob?.cancel()
        nextPrefetchJob = scope.launch(Dispatchers.IO) {
            try {
                prefetchNextQueueItems(toPrefetch, currentMediaId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Read-ahead is an optimisation; its failure must never
                // surface as a playback failure.
                TrackLog.w("BitChord", "next-track prefetch failed", error)
            }
        }
    }

    private suspend fun prefetchNextQueueItems(
        toPrefetch: List<Song>,
        currentMediaId: String?,
    ) {
        // Next-track prefetch must not contend with the current
        // track's lossless upgrade for the single extension JS
        // threads: a collect-all prefetch queued ahead of the
        // playing track's download hook starved the very upgrade
        // the listener was waiting on. The next track searches
        // for itself when it starts.
        if (upgradeJob?.isActive == true) return
        // Strict gating applies to prefetch too: on mobile data =
        // High no lossless source is searched for the next track.
        // Atmos prefetch follows the Atmos switch alone, matching
        // playback — it is not held by the lossless gate.
        val wantsLossless = SourceResolver.losslessAllowedNow()
        val wantsAtmos = wantsDolbyAtmosNow()

        for (nextItem in toPrefetch) {
            if (AppSettings.isOffline) return
            // A duplicate of the playing track later in the queue
            // is still the playing track: remembering a read-ahead
            // substitute under its id would overwrite the current
            // track's lossless-upgrade StreamChoice rows mid-hunt.
            // The upgrade job starting after this one began is
            // the same hazard for the current id, rechecked here
            // rather than only at job start.
            if (nextItem.videoId == currentMediaId) continue
            if (upgradeJob?.isActive == true) return
            if (nextItem.videoId in Downloads.saved.value) continue
            val target = TrackMatcher.targetOf(nextItem)
            var prefetched = false

            if (!prefetched && (wantsAtmos || wantsLossless)) {
                // Tier-ordered cache reuse: plain Lossless never
                // pins a cached 24-bit stream for the next track.
                val cached = SourceResolver.cachedIdealPlaybackStream(
                    target, wantsAtmos, wantsLossless,
                )
                if (cached != null) {
                    StreamChoice.remember(nextItem.videoId, cached, substituted = true)
                    prefetched = true
                } else {
                    val addonPair = runCatching {
                        SourceResolver.resolveAddonStreamsFor(
                            target, wantsAtmos, wantsLossless,
                            timeoutMs = 6_000L,
                            trackIdHint = nextItem.videoId,
                        )
                    }.getOrNull()
                    val atmosStream = addonPair?.first
                    val addonFlac = addonPair?.second

                    val chosenAddon = when {
                        wantsAtmos && atmosStream != null -> atmosStream
                        wantsLossless && addonFlac != null -> addonFlac
                        else -> null
                    }
                    if (chosenAddon != null) {
                        SourceResolver.rememberUMtifyStream(nextItem.title, nextItem.artist, chosenAddon)
                        StreamChoice.remember(nextItem.videoId, chosenAddon, substituted = true)
                        prefetched = true
                    } else if (wantsLossless && SourceRegistry.isAnyAddonEnabledForStreaming()) {
                        runCatching {
                            val durationSec = (nextItem.durationMillis() / 1000).toInt().takeIf { it > 0 } ?: 210
                            LosslessAudioProvider.resolveLosslessTrack(
                                title = nextItem.title,
                                artist = nextItem.artist,
                                durationSec = durationSec,
                                timeoutMs = 6_000L,
                                isrc = nextItem.isrc,
                            )
                        }.getOrNull()?.let { lossless ->
                            val flacHeaders = mapOf("User-Agent" to LosslessAudioProvider.BROWSER_USER_AGENT)
                            val sourceStream = SourceStream(
                                url = lossless.streamUrl,
                                format = StreamFormat(codec = "flac", bitDepth = lossless.bitDepth, sampleRateHz = lossless.sampleRate),
                                headers = flacHeaders,
                                sourceName = lossless.sourceName,
                            )
                            // Plain Lossless never pins a stated
                            // 24-bit/>48kHz mirror copy for direct
                            // start; unstated depth is verified by
                            // the decoder before any badge/swap.
                            if (!SourceResolver.tierAllowsNow(sourceStream.format)) {
                                return@let
                            }
                            SourceResolver.rememberUMtifyStream(nextItem.title, nextItem.artist, sourceStream)
                            StreamChoice.remember(nextItem.videoId, sourceStream, substituted = true)
                            prefetched = true
                        }
                    }
                }
            }
            if (!prefetched && SourceResolver.canSubstituteForYouTube()) {
                runCatching { SourceResolver.prefetchSubstitute(target) }
                    .getOrNull()
                    ?.also { StreamChoice.remember(nextItem.videoId, it, substituted = true) }
            }
            if (SourceRegistry.parseTrackKey(nextItem.videoId) == null) {
                runCatching { StreamResolver.resolve(nextItem.videoId) }
            }
        }
    }

    private fun collectUpcomingSongs(player: Player, limit: Int): List<Song> {
        val current = player.currentMediaItemIndex
        val timeline = player.currentTimeline
        if (timeline.isEmpty || current == C.INDEX_UNSET) return emptyList()
        val seen = HashSet<Int>(limit + 1).apply { add(current) }
        val out = ArrayList<Song>(limit)
        var cursor = current
        repeat(limit) {
            val nextIdx = timeline.getNextWindowIndex(cursor, player.repeatMode, player.shuffleModeEnabled)
            if (nextIdx == C.INDEX_UNSET || !seen.add(nextIdx)) return@repeat
            runCatching { player.getMediaItemAt(nextIdx).toSong() }.getOrNull()?.let { out.add(it) }
            cursor = nextIdx
        }
        return out
    }

    /**
     * Renderers whose audio sink only skips silence worth skipping.
     *
     * Media3's stock threshold is 100ms, which eats the breaths, rests and
     * pre-chorus beats *inside* a song — the setting reads as "make the music
     * sound rushed" rather than "trim dead air". A second-long floor leaves
     * musical pauses alone and still collapses the run-in and run-out of a
     * track. Everything else about the chain stays default, so
     * `skipSilenceEnabled` keeps driving it as before.
     */
    private fun silenceSkippingRenderers(
        spatial: SpatialAudioProcessor,
        equalizer: EqualizerProcessor,
        transition: TransitionFilterProcessor,
        loudness: LoudnessProcessor,
        fade: FadeGainProcessor,
        surround3d: Surround3dProcessor,
    ) = object : DefaultRenderersFactory(this) {
        init {
            setExtensionRendererMode(EXTENSION_RENDERER_MODE_PREFER)
            // Where the platform advertises a decoder for a format and it
            // cannot actually handle it — a vendor E-AC-3 blocklist entry, a
            // 24-bit FLAC the hardware refuses — take the next candidate
            // rather than failing the period. On this app that is how an Atmos
            // stream reaches the FFmpeg renderer below on the devices where
            // MediaCodec claims support it shouldn't; without it the track
            // skips itself silently, which is the failure mode
            // [com.music.bitchord.data.sources.DeviceCodecs] was first written
            // to avoid, and the reason the Atmos switch used to be greyed out.
            setEnableDecoderFallback(true)
            // Do not force PCM_FLOAT onto an OEM speaker mixer merely because
            // the preference asks for it. The selected route must advertise
            // the format; otherwise Media3 uses its stable PCM16 path.
            //
            // Which way this cuts is worth stating, because it reads backwards:
            // float is what *preserves* a hi-res source rather than what
            // embellishes it, since it is the only AudioTrack encoding Media3
            // will open that carries a 24-bit sample intact.
            setEnableAudioFloatOutput(configuredFloatOutput)
            // c2.sec.flac.decoder produces one extra 232.2ms timestamp
            // advance per decoded buffer when Media3 requests float PCM.
            // Decode FLAC through the platform software codec on affected Samsung devices.
            setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                val selector = if (mimeType == MimeTypes.AUDIO_FLAC) {
                    MediaCodecSelector.PREFER_SOFTWARE
                } else {
                    MediaCodecSelector.DEFAULT
                }
                val candidates = selector.getDecoderInfos(
                    mimeType,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder,
                )
                if (mimeType == MimeTypes.AUDIO_FLAC) {
                    candidates.filterNot { AudioOutputPolicy.isUnsafeFloatFlacDecoder(it.name) }
                } else {
                    candidates
                }
            }
        }

        // FFmpeg after the MediaCodec renderer, so it only gets a track no
        // platform decoder takes: ALAC everywhere, and AC-4 and Dolby Digital
        // (Plus, Atmos) on phones without Dolby's own decoder. Atmos then plays
        // as its 5.1 bed, folded down to stereo — the object layer needs
        // Dolby's decoder, which is the only thing that can read it.
        // Same sink as the MediaCodec renderer, so the DSP chain and the
        // precision path see no difference between the two.
        override fun buildAudioRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<Renderer>,
        ) {
            super.buildAudioRenderers(
                context,
                extensionRendererMode,
                mediaCodecSelector,
                enableDecoderFallback,
                audioSink,
                eventHandler,
                eventListener,
                out,
            )
            // Lazy: only register the FFmpeg renderer when its
            // native library actually loads. Constructing it
            // unconditionally attempted a native load on every
            // first play and left a dead renderer in the chain
            // on devices where the library is unavailable;
            // MediaCodec remains the primary renderer either way.
            if (runCatching { FfmpegLibrary.isAvailable() }
                    .getOrDefault(false)
            ) {
                out.add(
                    FfmpegAudioRenderer(
                        eventHandler, eventListener, audioSink,
                    ),
                )
            }
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink {
            val defaultSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                // Speed handled by the AudioTrack itself on a float-capable
                // route, rather than by Sonic. `DefaultAudioSink.configure`
                // appends `audioProcessorChain.getAudioProcessors()` — which is
                // where Sonic lives — only on its 16-bit branch; the float
                // branch gets the format converter and nothing else. With the
                // stock flag, changing speed on a float route therefore left
                // the audio playing at 1x while `getMediaDuration` went on
                // scaling, so the position clock drifted away from the sound.
                // AudioTrack's own playback params work on either branch.
                //
                // Silence skipping is in that same dropped chain and has no
                // such escape hatch; the equaliser screen says so, and the
                // equaliser itself is unaffected because it runs upstream in
                // [PrecisionAudioSink], not here.
                .setEnableAudioTrackPlaybackParams(true)
                .setAudioProcessorChain(
                    DefaultAudioSink.DefaultAudioProcessorChain(
                        // Clarity now runs inside [DspChain] on the Float32
                        // block, which every linear-PCM path reaches. Keeping
                        // a second instance here would double-process the
                        // 16-bit branch and still miss the float one.
                        arrayOf<androidx.media3.common.audio.AudioProcessor>(),
                        SilenceSkippingAudioProcessor(
                            MIN_SILENCE_US,
                            SilenceSkippingAudioProcessor.DEFAULT_SILENCE_RETENTION_RATIO,
                            SilenceSkippingAudioProcessor.DEFAULT_MAX_SILENCE_TO_KEEP_DURATION_US,
                            SilenceSkippingAudioProcessor.DEFAULT_MIN_VOLUME_TO_KEEP_PERCENTAGE,
                            SilenceSkippingAudioProcessor.DEFAULT_SILENCE_THRESHOLD_LEVEL,
                        ),
                        SonicAudioProcessor(),
                    ),
                )
                .build()

            // Transition filtering last of the three: widening is a
            // property of the track, and a bass swap that ran before it
            // would have its own low end fed back in by the crossfeed —
            // or, once the equaliser is in the chain, by whatever the
            // listener's low band was set to. The equaliser sits between
            // them for the same reason: it belongs to the listener and
            // the whole session, while the transition filter belongs to
            // one handoff and has to have the last word on it.
            val dspChain = DspChain(spatial, equalizer, transition, loudness, fade = fade, surround3d = surround3d)
            val precisionSink = PrecisionAudioSink(
                delegate = defaultSink,
                dspChain = dspChain,
                enableFloatOutput = enableFloatOutput,
                preferredOutputEncodingProvider = { format -> resolvePreferredOutputEncoding(format) },
                // Which of the two sinks the listener can hear, told by the
                // role its transition filter currently holds — [activeFilter]
                // and [spareFilter] trade places at every handoff. Only the
                // audible one writes telemetry, so the idle player's reset
                // cannot publish "not exact" over the playing track's verdict.
                isAudible = { transition === activeFilter },
            )
            return BitPerfectAudioSink(
                context = this@PlaybackService,
                delegate = precisionSink,
                isAudible = { transition === activeFilter },
                // Only the session-owning player's sink may engage the
                // direct bit-perfect path; the crossfade spare must not
                // open a second track into the same DAC (the HAL would mix
                // them). Roles trade at handoff, so eligibility follows
                // the same role test as audibility.
                directEligible = { transition === activeFilter },
            )
        }
    }

    /**
     * Push current settings onto a player. Called for both: whichever one is
     * idle right now is the one the next transition will start a song on, so it
     * cannot be left on stale settings.
     */
    private fun applySettings(player: ExoPlayer) {
        // Bit-Perfect isolation is re-enforced here, not only in the settings
        // collectors: a route-triggered player rebuild must not restore a
        // saved speed or skip-silence under an effective Bit-Perfect mode.
        val bitPerfect = isBitPerfectEffective()
        player.skipSilenceEnabled = if (bitPerfect) false else AppSettings.skipSilence.value
        player.setPlaybackSpeed(if (bitPerfect) 1.0f else AppSettings.playbackSpeed.value)
        // Restore persisted shuffle and repeat states on startup. Assign both
        // values: Android can destroy and recreate the service while retaining
        // this process, so QueueShuffle's process-wide object may still hold
        // the previous service instance's value. Only assigning `true` made a
        // stale enabled state consume the first tap meant to enable Shuffle.
        QueueShuffle.setEnabled(AppSettings.shuffleEnabled.value)
        player.repeatMode = AppSettings.repeatMode.value
    }

    /**
     * What the pipeline last reported, for when the live [Format] carries no
     * usable rate or channel count of its own. Guessing 48 kHz here is what made
     * a 176.4 kHz stream negotiate itself down, so the real last-known value is
     * worth reaching for before giving up.
     */
    private fun lastReportedSampleRateHz(): Int? {
        val status = AudioOutputStatus.current.value
        return NerdStats.current.value?.sampleRateHz?.takeIf { it > 0 }
            ?: status.actualSampleRateHz?.takeIf { it > 0 }
            ?: status.negotiationResult?.output?.sampleRateHz?.takeIf { it > 0 }
    }

    private fun lastReportedChannelCount(): Int? {
        val status = AudioOutputStatus.current.value
        return NerdStats.current.value?.channels?.takeIf { it > 0 }
            ?: status.negotiationResult?.output?.channelCount?.takeIf { it > 0 }
    }

    /**
     * The AudioFlinger mixing rate the framework actually reports, or null when
     * it does not state one. Used instead of assuming 48 kHz on USB — a
     * fabricated mixer rate is what made the pipeline sheet claim a conversion
     * that may not be happening.
     */
    private fun realSystemMixerRateHz(): Int? =
        audioManager?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()
            ?.takeIf { it > 0 }

    /**
     * Applies the user's USB-DAC preference through the public Android routing
     * API. This does not bypass the system USB driver: it intentionally lets
     * Android negotiate only formats the connected DAC actually advertises.
     */
    private fun applyOutputRoute() {
        val manager = audioManager ?: return
        // Keep the USB DAC state (capabilities, mixer read-back) current on
        // every route evaluation; registration alone only fires on
        // attach/detach/permission broadcasts.
        UsbDacManager.refresh(this)
        val usb = preferredUsbDevice()
        val chosen = AudioRouting.infoFor(manager, AudioRouting.selectedId.value)
        // Bit-Perfect auto-prefers an attached USB DAC: pinning a mixer on a
        // device the player is not routed to would be meaningless.
        val preferred = chosen ?: usb.takeIf {
            AppSettings.preferUsbDac.value || isBitPerfectEffective()
        }
        eachPlayer { it.setPreferredAudioDevice(preferred) }

        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)
        val directUsbProbe = if (routeKind == AudioRouting.Kind.USB) UsbDirectManager.probe(this) else null

        val format = currentAudioInputFormat
        val measured by lazy(LazyThreadSafetyMode.NONE) { format?.measure() }
        val sampleRate = format?.sampleRate?.takeIf { it > 0 }
            ?: measured?.sampleRateHz?.takeIf { it > 0 }
            ?: lastReportedSampleRateHz()
        val channels = format?.channelCount?.takeIf { it > 0 }
            ?: measured?.channels?.takeIf { it > 0 }
            ?: lastReportedChannelCount()
            ?: 2
        // Probe result is a pure function of rate/channels/device; caching
        // it keeps repeated route evaluations (every play event) off the
        // AudioManager IPC path.
        val probeKey = if (sampleRate != null) {
            Triple(sampleRate, channels, activeDevice?.id ?: -1)
        } else {
            null
        }
        val directSupport = if (sampleRate != null) {
            if (probeKey == lastDirectProbeKey) {
                lastDirectProbeResult
            } else {
                DirectAudioProbe.probeDirectSupport(
                    audioManager = manager,
                    sampleRateHz = sampleRate,
                    channelCount = channels,
                    activeDevice = activeDevice,
                ).also {
                    lastDirectProbeKey = probeKey
                    lastDirectProbeResult = it
                }
            }
        } else {
            DirectAudioProbe.DirectSupport.NONE
        }
        val btTelemetry = routedBluetoothTelemetry(routeKind, activeDevice)

        AudioOutputStatus.publish(
            manager = manager,
            requestedPcmMode = AppSettings.outputPcmMode.value,
            preferred = activeDevice,
            floatEnabled = shouldEnableFloatOutput(),
            routeKind = routeKind,
            directUsbProbe = directUsbProbe,
            directSupport = directSupport,
            bluetoothTelemetry = btTelemetry,
            systemMixerRateHz = if (routeKind == AudioRouting.Kind.BLUETOOTH) {
                null
            } else {
                realSystemMixerRateHz()
            },
        )
        publishPlaybackState()

        // Negotiate the encoding first: mixer pinning must match the
        // encoding the AudioTrack will actually use.
        val negotiatedEncoding = if (format != null) {
            resolvePreferredOutputEncoding(format)
        } else {
            null
        }
        if (routeKind == AudioRouting.Kind.USB) {
            applyPreferredMixerFormat(
                manager,
                activeDevice,
                sampleRate,
                channels,
                negotiatedEncoding,
                decoderEncoding = format?.let {
                    PrecisionAudioSink.mapToPcmEncoding(it.pcmEncoding)
                },
            )
        } else {
            // Leaving the USB route: no pin may survive onto another device.
            clearMixerPin()
            AudioOutputStatus.publishMixerPinDetail(null)
        }
    }

    /**
     * Android 14+ USB mixer pinning, exact-match only.
     *
     * A `MIXER_BEHAVIOR_BIT_PERFECT` format is pinned only when Bit-Perfect
     * is effective AND a supported bit-perfect format matches the track's
     * sample rate, channel mask and the encoding the AudioTrack will
     * actually use (see [UsbDacManager.selectMixerFormat]). In every other
     * case — non-Bit-Perfect, no exact match, unknown rate — any existing
     * pin is cleared and the outcome is published for the Pipeline sheet.
     * The applied format is read back from the framework, never assumed.
     *
     * Callers apply this before `prepare()` where feasible (service start,
     * route change, player rebuild); a mid-stream track-rate change
     * re-pins/clears for the new rate via [applyOutputRoute].
     */
    private fun applyPreferredMixerFormat(
        manager: AudioManager,
        device: AudioDeviceInfo?,
        sampleRateHz: Int?,
        channelCount: Int,
        negotiatedEncoding: PcmEncoding?,
        decoderEncoding: PcmEncoding? = null,
    ) {
        if (device == null) {
            AudioOutputStatus.publishMixerPinDetail(null)
            return
        }
        val bitPerfect = isBitPerfectEffective()
        val channelMask = when (channelCount) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> 0
        }
        // In Bit-Perfect mode the direct sink writes the decoder's encoding
        // unchanged, so the pin must match *that* (PCM24/32 included), not
        // the float/16 the precision delegate would have negotiated.
        // Outside Bit-Perfect nothing is pinned at all (selectMixerFormat
        // returns null), so the negotiated value only matters as the
        // fallback when the decoder encoding is not yet known.
        val effectiveEncoding = if (bitPerfect && decoderEncoding != null) {
            decoderEncoding
        } else {
            negotiatedEncoding
        }
        val trackEncoding = when (effectiveEncoding) {
            PcmEncoding.PCM_FLOAT -> AudioFormat.ENCODING_PCM_FLOAT
            PcmEncoding.PCM_24BIT_PACKED -> AudioFormat.ENCODING_PCM_24BIT_PACKED
            PcmEncoding.PCM_32BIT -> AudioFormat.ENCODING_PCM_32BIT
            else -> AudioFormat.ENCODING_PCM_16BIT
        }
        val supported = UsbDacManager.querySupportedMixerFormats(manager, device)
        val selected = if (channelMask != 0) {
            UsbDacManager.selectMixerFormat(
                supported = supported,
                sampleRateHz = sampleRateHz,
                channelMask = channelMask,
                encoding = trackEncoding,
                bitPerfectEffective = bitPerfect,
            )
        } else {
            null
        }
        if (selected != null) {
            UsbDacManager.setPreferredMixerFormat(manager, device, selected)
            val readBack = UsbDacManager.queryPreferredMixerFormat(manager, device)
            UsbDacManager.noteAppliedMixerFormat(readBack)
            AudioOutputStatus.publishMixerPinDetail(
                if (readBack == selected) {
                    "Bit-perfect mixer pinned: ${selected.label()}"
                } else {
                    "No bit-perfect mixer format for ${sampleRateHz ?: 0} Hz"
                },
            )
        } else {
            // Clear any stale pin from an earlier track/mode/route.
            UsbDacManager.setPreferredMixerFormat(manager, device, null)
            UsbDacManager.noteAppliedMixerFormat(
                UsbDacManager.queryPreferredMixerFormat(manager, device),
            )
            AudioOutputStatus.publishMixerPinDetail(
                if (bitPerfect && sampleRateHz != null) {
                    "No bit-perfect mixer format for $sampleRateHz Hz"
                } else {
                    null
                },
            )
        }
    }

    /** Clears any preferred-mixer pin on the attached USB DAC, if present. */
    private fun clearMixerPin() {
        val manager = audioManager ?: return
        val usb = preferredUsbDevice() ?: return
        UsbDacManager.setPreferredMixerFormat(manager, usb, null)
        UsbDacManager.noteAppliedMixerFormat(
            UsbDacManager.queryPreferredMixerFormat(manager, usb),
        )
    }

    /** Publishes crossfade/volume/speed for the bit-exact verdict. */
    private fun publishPlaybackState() {
        val active = player
        AudioOutputStatus.publishPlaybackState(
            crossfadeActive = crossfade?.isTransitioning() == true,
            playerVolume = active?.volume ?: 1f,
            playbackSpeed = if (isBitPerfectEffective()) {
                1f
            } else {
                AppSettings.playbackSpeed.value
            },
        )
    }

    private fun resolvePreferredOutputEncoding(format: Format): PcmEncoding? {
        val manager = audioManager ?: return null
        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)

        if (routeKind == AudioRouting.Kind.PHONE) {
            return PcmEncoding.PCM_16BIT
        }

        val inputFormat = currentAudioInputFormat ?: format
        val measuredFormat = format.measure()
        val measuredInput by lazy(LazyThreadSafetyMode.NONE) {
            if (inputFormat === format) measuredFormat else inputFormat.measure()
        }

        // No rate from the stream and none ever reported means nothing is known
        // yet: negotiating against a guessed rate would publish that guess as
        // fact. Leave the encoding to the sink's own fallback instead.
        val sampleRate = format.sampleRate.takeIf { it > 0 }
            ?: inputFormat.sampleRate.takeIf { it > 0 }
            ?: measuredFormat.sampleRateHz?.takeIf { it > 0 }
            ?: measuredInput.sampleRateHz?.takeIf { it > 0 }
            ?: lastReportedSampleRateHz()
            ?: return null

        val channels = format.channelCount.takeIf { it > 0 }
            ?: inputFormat.channelCount.takeIf { it > 0 }
            ?: measuredFormat.channels?.takeIf { it > 0 }
            ?: measuredInput.channels?.takeIf { it > 0 }
            ?: lastReportedChannelCount()
            ?: 2
        val bitDepth = measuredFormat.bitDepth
            ?: measuredInput.bitDepth
            ?: NerdStats.current.value?.bitDepth ?: when (inputFormat.pcmEncoding) {
            C.ENCODING_PCM_32BIT -> 32
            C.ENCODING_PCM_24BIT -> 24
            C.ENCODING_PCM_FLOAT -> 32
            else -> when (format.pcmEncoding) {
                C.ENCODING_PCM_32BIT -> 32
                C.ENCODING_PCM_24BIT -> 24
                C.ENCODING_PCM_FLOAT -> 32
                else -> 16
            }
        }

        val sourceEncoding = if (inputFormat.sampleMimeType != null && inputFormat.sampleMimeType != "audio/raw") {
            inputFormat.sampleMimeType!!
        } else {
            format.sampleMimeType ?: "audio/raw"
        }

        val source = SourceDescriptor(
            encoding = sourceEncoding,
            sampleRateHz = sampleRate,
            channelCount = channels,
            bitDepth = bitDepth,
        )

        val directSupport = DirectAudioProbe.probeDirectSupport(
            audioManager = manager,
            sampleRateHz = sampleRate,
            channelCount = channels,
            activeDevice = activeDevice,
        )
        val directUsbProbe = if (routeKind == AudioRouting.Kind.USB) UsbDirectManager.probe(this) else null
        val btTelemetry = routedBluetoothTelemetry(routeKind, activeDevice)

        val advertisedEncodings = activeDevice?.encodings?.toList() ?: emptyList()
        val advertisedSampleRates = activeDevice?.sampleRates?.toList() ?: emptyList()

        val negotiation = OutputNegotiator.negotiate(
            source = source,
            decoderName = AudioOutputStatus.current.value.decoderName,
            sampleRateHz = sampleRate,
            channelCount = channels,
            routeKind = routeKind,
            deviceName = activeDevice?.productName?.toString()?.ifBlank { null } ?: "System default",
            advertisedEncodings = advertisedEncodings,
            advertisedSampleRates = advertisedSampleRates,
            requestedMode = AppSettings.outputPcmMode.value,
            directUsbProbe = directUsbProbe,
            directSupport = directSupport,
            bluetoothTelemetry = btTelemetry,
            delegateSupportsFloat = shouldEnableFloatOutput(),
            // Never, on any route. `DefaultAudioSink.configure` inserts either
            // `ToFloatPcmAudioProcessor` or `ToInt16PcmAudioProcessor` for every
            // linear-PCM input encoding, so there is no packed-24-bit AudioTrack
            // to be had through it however loudly the device advertises one.
            // Claiming otherwise here selected a 24-bit path that Media3 then
            // silently re-converted, costing an extra quantization and leaving
            // this readout naming a bit depth that was never written.
            delegateSupportsPcm24 = false,
            knownSystemMixerRateHz = if (routeKind == AudioRouting.Kind.BLUETOOTH) {
                null
            } else {
                realSystemMixerRateHz()
            },
            isLosslessPreferred = isLosslessPreferred(),
        )

        AudioOutputStatus.publishNegotiation(negotiation)

        return negotiation.output.encoding
    }

    private fun requestOutputReconfiguration() {
        outputReconfigureJob?.cancel()
        outputReconfigureJob = scope.launch {
            try {
                // Debounce: route callbacks and settings collectors fire
                // in bursts around first play (Bluetooth telemetry, USB
                // registration, output settings landing), and each used
                // to rebuild both players synchronously on Main (audit
                // P1-8). Cancelling the previous job coalesces a burst
                // into one rebuild with the final requested state.
                delay(OUTPUT_RECONFIGURE_DEBOUNCE_MS)
                // Replacing two renderers during a blend would cut one half of it.
                // Wait for the short transition to settle, then swap the engine.
                while (crossfade?.isTransitioning() == true) delay(50)
                // Nor during first-track buffering: rebuilding both
                // players while the opening track is still loading is
                // main-thread work stacked on the exact moment the
                // listener is waiting for sound. Bounded, so a route
                // change on a track that never buffers still lands.
                var bufferWaitMs = 0L
                while (player?.playbackState == Player.STATE_BUFFERING &&
                    (player?.currentPosition ?: 0L) < 2_000L &&
                    bufferWaitMs < OUTPUT_REBUILD_BUFFER_WAIT_MS
                ) {
                    delay(250)
                    bufferWaitMs += 250
                }
                val requestedFloat = shouldEnableFloatOutput()
                val requestedOffload = shouldEnableOffload()
                if (requestedFloat == configuredFloatOutput &&
                    requestedOffload == configuredOffloadEnabled
                ) {
                    applyOutputRoute()
                } else {
                    rebuildPlayersForOutput(requestedFloat)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed rebuild must not take the service scope (and
                // playback with it) down; the old players keep playing
                // and the next settings/route change retries.
                TrackLog.w("AUDIO_OUT", "output reconfiguration failed", e)
            }
        }
    }

    /**
     * Rebuilds Media3's immutable AudioSink configuration without restarting
     * the app or service. Queue, item, position and play state are transferred
     * to the replacement player; the old AudioTrack is released only after the
     * MediaSession points at the new one.
     */
    private fun rebuildPlayersForOutput(enableFloat: Boolean) {
        // Pausing the old pair to rebuild is not the listener giving
        // focus up; the request stays held across the swap. Restored in
        // finally so a throw mid-rebuild cannot leave focus abandonment
        // suppressed for the rest of the session.
        suppressFocusAbandon = true
        try {
            rebuildPlayersForOutputInner(enableFloat)
        } finally {
            suppressFocusAbandon = false
        }
    }

    private fun rebuildPlayersForOutputInner(enableFloat: Boolean) {
        val oldActive = player ?: return
        val oldSpare = spare ?: return
        val items = List(oldActive.mediaItemCount) { oldActive.getMediaItemAt(it) }
        val index = oldActive.currentMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: 0
        val position = oldActive.currentPosition.coerceAtLeast(0L)
        val playWhenReady = oldActive.playWhenReady
        val repeatMode = oldActive.repeatMode
        val shuffleMode = oldActive.shuffleModeEnabled

        // Tuning that lives only in the old DSP instances, captured
        // before they are retired: fade targets (a paused fade-out
        // must stay silent on the new chain) and the blend/duck trim.
        // Everything else (EQ, spatial, 3D, loudness gain) is re-applied
        // from settings below.
        val activeFadeTarget = activeFade().targetGain
        val spareFadeTarget = spareFade().targetGain
        val blendTrim = lastBlendTrim * duckTrimFactor()

        oldActive.playWhenReady = false
        oldSpare.playWhenReady = false
        crossfade?.release()
        oldActive.removeListener(playbackListener)
        oldActive.removeAnalyticsListener(formatListener)

        configuredFloatOutput = enableFloat
        // Fresh DSP instances for the new pair. Reusing the old ones put
        // the same processor (delay lines, filter memory, fade state)
        // in two live sinks at once — the old pair is only released
        // after the new one prepares — so both audio threads mutated
        // one chain. The old instances die with the old players below.
        // Fields are only repointed once both players exist, so a throw
        // mid-build leaves the old pair and its tuning untouched.
        val freshSpatialA = SpatialAudioProcessor()
        val freshSpatialB = SpatialAudioProcessor()
        val freshSurroundA = Surround3dProcessor()
        val freshSurroundB = Surround3dProcessor()
        val freshEqualizerA = EqualizerProcessor()
        val freshEqualizerB = EqualizerProcessor()
        val freshFilterA = TransitionFilterProcessor()
        val freshFilterB = TransitionFilterProcessor()
        val freshLoudnessA = LoudnessProcessor().apply { gainFor = ::loudnessGainFor }
        val freshLoudnessB = LoudnessProcessor().apply { gainFor = ::loudnessGainFor }
        val freshFadeA = FadeGainProcessor()
        val freshFadeB = FadeGainProcessor()
        val newActive = buildPlayer(
            freshSpatialA,
            freshEqualizerA,
            freshFilterA,
            freshLoudnessA,
            freshFadeA,
            freshSurroundA,
        )
        val newSpare = buildPlayer(
            freshSpatialB,
            freshEqualizerB,
            freshFilterB,
            freshLoudnessB,
            freshFadeB,
            freshSurroundB,
        )
        spatialAudioProcessorA = freshSpatialA
        spatialAudioProcessorB = freshSpatialB
        surround3dProcessorA = freshSurroundA
        surround3dProcessorB = freshSurroundB
        equalizerProcessorA = freshEqualizerA
        equalizerProcessorB = freshEqualizerB
        transitionFilterA = freshFilterA
        transitionFilterB = freshFilterB
        loudnessA = freshLoudnessA
        loudnessB = freshLoudnessB
        fadeA = freshFadeA
        fadeB = freshFadeB
        activeFilter = transitionFilterA
        spareFilter = transitionFilterB
        player = newActive
        spare = newSpare
        newSpare.audioSessionId = newActive.audioSessionId
        AppSettings.audioSessionId.value = newActive.audioSessionId
        applySettings(newActive)
        applySettings(newSpare)
        newActive.repeatMode = repeatMode
        newActive.shuffleModeEnabled = shuffleMode
        applyEqualizer()
        // Also re-applies 3D Surround onto the fresh processors.
        applySpatialAudioEnabled()
        loudnessA.setBlendTrim(blendTrim)
        loudnessB.setBlendTrim(blendTrim)
        fadeA.snapTo(activeFadeTarget)
        fadeB.snapTo(spareFadeTarget)
        if (items.isNotEmpty()) {
            newActive.setMediaItems(items, index.coerceIn(items.indices), position)
            // By hand, because the listener is attached below this: the
            // transition `setMediaItems` fires lands before anything is
            // listening, so the ordinary setup path in [onTrackBecameCurrent]
            // never runs for the track the rebuild resumes on.
            setupLoudness(items.getOrNull(index.coerceIn(items.indices))?.mediaId)
        }
        newActive.addListener(playbackListener)
        newActive.addAnalyticsListener(formatListener)

        val newCrossfade = createCrossfadeController()
        crossfade = newCrossfade
        newCrossfade.start()
        mediaSession?.player = newSessionPlayer(newActive, newCrossfade)
        applyOutputRoute()
        if (items.isNotEmpty()) newActive.prepare()
        newActive.playWhenReady = playWhenReady
        // suppressFocusAbandon is restored by the wrapper's finally,
        // after the old pair is released below.
        requestAudioFocusIfPlaying()

        oldActive.release()
        oldSpare.release()
        TrackLog.i(
            "AUDIO_OUT",
            "live output switch: ${if (enableFloat) "PCM_FLOAT" else "PCM_16BIT"}",
            about = newActive.currentMediaItem?.mediaId,
        )
    }

    private fun preferredUsbDevice(): AudioDeviceInfo? = audioManager
        ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        ?.firstOrNull { device ->
            device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }

    private fun resolveActiveOutputDevice(): AudioDeviceInfo? {
        val manager = audioManager ?: return null
        val infos = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return null
        val chosen = AudioRouting.infoFor(manager, AudioRouting.selectedId.value)
        val preferred = chosen ?: preferredUsbDevice().takeIf {
            AppSettings.preferUsbDac.value || isBitPerfectEffective()
        }
        return preferred ?: AudioRouting.activeOf(infos, null)
    }

    private fun resolveActiveRouteKind(device: AudioDeviceInfo?): AudioRouting.Kind {
        if (device == null) return AudioRouting.Kind.PHONE
        return AudioRouting.kindOf(device.type) ?: AudioRouting.Kind.PHONE
    }

    /**
     * The Bluetooth codec reading that may describe the routed
     * device, or null: LE Audio routes never inherit an A2DP codec,
     * and with multipoint another device's codec is not this
     * route's — see [com.music.bitchord.playback.audio.bluetooth.BluetoothTelemetry.forRoutedDevice].
     */
    private fun routedBluetoothTelemetry(
        routeKind: AudioRouting.Kind,
        activeDevice: AudioDeviceInfo?,
    ) = if (routeKind == AudioRouting.Kind.BLUETOOTH && activeDevice != null) {
        bluetoothTracker.telemetry.value.forRoutedDevice(
            activeDevice.type,
            BluetoothAudioTracker.audioDeviceAddress(activeDevice),
            activeDevice.productName?.toString(),
        )
    } else {
        null
    }

    private fun shouldEnableFloatOutput(): Boolean {
        val activeDevice = resolveActiveOutputDevice()
        val routeKind = resolveActiveRouteKind(activeDevice)
        val advertisesFloat = activeDevice?.encodings?.contains(AudioFormat.ENCODING_PCM_FLOAT) == true
        val directFloatSupported = audioManager?.let { mgr ->
            DirectAudioProbe.probeDirectSupport(mgr, 48000, 2, activeDevice).supportsFloat
        } ?: false
        // Worth knowing which way this cuts for a hi-res stream: with float
        // off, Media3 downconverts *every* input encoding to 16-bit, because
        // float and 16-bit are the only two linear-PCM tracks its sink can
        // open. Float is what carries a 24-bit sample to the hardware intact,
        // so "32-bit float" in Output precision is the setting that preserves
        // a hi-res source, not the one that embellishes it.
        return AudioOutputPolicy.shouldUseFloatOutput(
            requestedMode = AppSettings.outputPcmMode.value,
            routeKind = routeKind,
            advertisesPcmFloat = advertisesFloat || directFloatSupported,
            isLosslessPreferred = isLosslessPreferred(),
        )
    }

    private fun isLosslessPreferred(): Boolean =
        AppSettings.effectiveAudioQuality == AudioQuality.LOSSLESS ||
            AppSettings.audioQualityWifi.value == AudioQuality.LOSSLESS ||
            AppSettings.audioQualityCellular.value == AudioQuality.LOSSLESS

    /**
     * Audio offload is only safe while the complete path is transparent:
     * no custom DSP, speed change, silence skipping or crossfade can be active.
     *
     * `AUDIO_OFFLOAD_MODE_ENABLED` intentionally allows PCM fallback. The
     * device can therefore keep the battery-saving hardware path when it
     * supports the format and automatically fall back to the software mixer
     * whenever a custom processor or route requires one.
     */
    private fun shouldEnableOffload(): Boolean {
        if (isBitPerfectEffective()) return false
        if (AppSettings.equalizerEnabled.value) return false
        if (AppSettings.spatialAudio.value || AppSettings.surround3d.value) return false
        if (AppSettings.loudnessNormalization.value) return false
        if (AppSettings.studioMasterClarity.value) return false
        if (AppSettings.skipSilence.value) return false
        if (AppSettings.crossfadeSeconds.value > 0) return false
        return AppSettings.playbackSpeed.value == 1f
    }

    /** Canonical definition lives in [BitPerfectMode]; this is a shorthand. */
    private fun isBitPerfectEffective(): Boolean = BitPerfectMode.isEffective()

    /** Runs [body] against both players, in whichever roles they currently hold. */
    private inline fun eachPlayer(body: (ExoPlayer) -> Unit) {
        player?.let(body)
        spare?.let(body)
    }

    /**
     * Bumped on every Offline Mode switch-on, so a prune still judging files
     * on IO when the listener toggles back off (or on again) can tell its
     * answer is stale and leave the queue alone.
     */
    private var offlinePruneGeneration = 0

    /**
     * The scan paused a playing current track and owes it a resume
     * if the plan keeps it. A field, not a local: a re-plan or a
     * toggle off/on during the IO hop must not lose the debt.
     */
    private var offlineScanResumePending = false

    /**
     * Leaves the live queue holding only what this device can play with the
     * network put away: a file or content URI, a download still where its record
     * says it is, or a track the read-ahead cache kept the bytes of.
     *
     * Run when Offline Mode is switched on, because a queue built a minute
     * earlier was built with the internet in mind and nothing else takes those
     * rows out. Left alone, the player walks into them one at a time — each a
     * refused resolve, a retry, and a skip, which is the sound of a phone
     * firing through a playlist in three seconds.
     *
     * The active player only: [CrossfadeController] rebuilds the standby from
     * this one at every handoff, so what is pruned here is what gets copied
     * there. A blend in flight is dropped ([CrossfadeController.onSkipRequested])
     * when the current track is one of the refused ones, rather than left to
     * hand off into it.
     *
     * What happens to the current track is [planOfflinePrune]'s decision:
     * advance to the next offline row when one follows, pause onto the first
     * offline row when they are all behind, and stop-and-clear in one step
     * when nothing queued can play offline. The old version removed every
     * unavailable row by index from a snapshot taken before an IO hop —
     * including the buffering current track and, for an all-online queue,
     * the whole timeline — while listeners mutated the queue re-entrantly
     * underneath the removal loop. That is the crash this replaces: the
     * plan is computed from, and revalidated against, the live timeline,
     * rows are judged per entry (not per media id, so duplicates with
     * different copies behind them are decided alone), and every removal
     * re-checks bounds and identity against the live count first.
     *
     * Everything in flight for the online queue is cancelled up front, on
     * this (the player's) thread: the lossless upgrade hunt, read-ahead,
     * autoplay and bounded-continuation loads, a version swap, and the
     * lyrics fetch. Left running, each would keep spending the network the
     * listener just put away, or put a refused row back into the cut queue.
     */
    private fun pruneQueueToOffline(retriesLeft: Int = 2) {
        // Generation first, unconditionally: a prune still judging
        // on IO from an earlier toggle must never land on a queue
        // that has since changed hands (party/cast included).
        val generation = ++offlinePruneGeneration
        boundedContinuationJob?.cancel()
        boundedContinuationJob = null
        boundedTopUpJob?.cancel()
        boundedTopUpJob = null
        cancelStaleUpgradeJob()
        // Offline Mode puts the network away; the Hi-Res check is
        // network work and ends with everything else in flight.
        cancelStage3Job("cancelled (offline mode)")
        cancelPrefetch()
        autoplayLoadJob?.cancel()
        autoplayLoadJob = null
        autoplaySeed = null
        versionSwapJob?.cancel()
        versionSwapJob = null
        // A cancelled version swap can leave its morph volumes
        // (standby at sin, active at cos) frozen on both players;
        // reset to unity, then let any duck re-apply its half.
        eachPlayer { it.volume = 1f }
        lastBlendTrim = 1f
        applyDuckState()
        stationActionJob?.cancel()
        stationActionJob = null
        serviceLyricsJob?.cancel()
        serviceLyricsJob = null
        serviceLyrics = null
        stopLyricsTicker()
        // Artwork byte loads and the measuring republish are
        // network-adjacent work for the online queue; they end too,
        // and their replaceMediaItem must not land mid-prune.
        artworkBytesJob?.cancel()
        artworkBytesJob = null
        artworkBytesTarget = null
        currentArtworkBytesJob?.cancel()
        currentArtworkBytesJob = null
        currentArtworkBytesTarget = null
        measuringRepublishJob?.cancel()
        measuringRepublishJob = null
        // No pending resolver search survives the switch — not even
        // the current track's, which cancelStaleUpgradeJob keeps.
        QualityUpgrade.cancelPendingExcept(null)
        val exoPlayer = player ?: return
        // Party/Cast own their running order, so their queue is not
        // pruned here — but Offline Mode still stops what this
        // device is sounding online: a blend in flight is bailed
        // (its online incoming must not hand off under the switch),
        // the standby copy is cleared, a cast session (an online
        // stream by construction) is disconnected, and an online
        // current track pauses instead of streaming on. A local
        // file/content current keeps playing, as everywhere else.
        if (ListenTogether.state.value.inParty || castPlayback.active) {
            if (crossfade?.isTransitioning() == true) {
                crossfade?.onSkipRequested()
            }
            spare?.let { standby ->
                standby.playWhenReady = false
                standby.stop()
                standby.clearMediaItems()
            }
            if (castPlayback.active) {
                CastController.disconnect(resumeHere = false)
            }
            val scheme = exoPlayer.currentMediaItem?.localConfiguration?.uri?.scheme
            if (scheme != "file" && scheme != "content") {
                exoPlayer.playWhenReady = false
            }
            return
        }
        // A blend in flight is bailed (its online incoming ramps
        // away and finish() retires the standby); an idle standby
        // still holding a copy of the online queue is cleared, so
        // no later handoff can hand that queue back. begin()
        // reloads the standby from the pruned active queue.
        if (crossfade?.isTransitioning() == true) {
            crossfade?.onSkipRequested()
        } else {
            spare?.let { standby ->
                standby.playWhenReady = false
                standby.stop()
                standby.clearMediaItems()
            }
        }
        val items = (0 until exoPlayer.mediaItemCount).map(exoPlayer::getMediaItemAt)
        if (items.isEmpty()) return
        // The current track does not keep streaming while its row is
        // judged on IO: unless it is plainly a local file/content
        // URI, pause it for the scan and resume it below if the
        // plan keeps it (a cached/downloaded bitchord:// row) or
        // advances past it. Left playing, an online current spent
        // the whole scan — and, on a slow disk, seconds after it —
        // doing exactly what the switch was flipped to stop.
        val currentScheme = exoPlayer.currentMediaItem?.localConfiguration?.uri?.scheme
        if (exoPlayer.playWhenReady &&
            currentScheme != "file" && currentScheme != "content"
        ) {
            exoPlayer.playWhenReady = false
            offlineScanResumePending = true
        }
        val pausedForScan = offlineScanResumePending
        fun entryKey(index: Int, item: MediaItem): String =
            item.queueEntryId ?: "pos:$index:${item.mediaId}"
        val snapshotKeys = items.mapIndexed { index, item -> entryKey(index, item) }
        scope.launch {
          try {
            // Read on the player's own thread, judged off it: what survives is a
            // question about files on disk. Per row, not per media id.
            // A row whose judgement throws (cache scan, download
            // record) counts as unavailable — it must never escape
            // this launch as an uncaught crash on the toggle.
            val available = withContext(Dispatchers.IO) {
                items.map { item ->
                    runCatching { isMediaItemAvailableOffline(item) }
                        .getOrDefault(false)
                }
            }
            // Back on the player's thread (scope is Main). The world may have
            // moved during the IO hop: Offline Mode toggled back off, a new
            // queue started, rows removed by an error retiring itself. Any of
            // those makes this snapshot somebody else's queue — leave it.
            if (generation != offlinePruneGeneration) return@launch
            if (!AppSettings.offlineModeEnabled.value) return@launch
            if (player !== exoPlayer) return@launch
            val liveItems = (0 until exoPlayer.mediaItemCount).map(exoPlayer::getMediaItemAt)
            val liveKeys = liveItems.mapIndexed { index, item -> entryKey(index, item) }
            if (liveKeys != snapshotKeys) {
                // The likeliest mover is the offline gate retiring the
                // buffering row itself mid-judgement; abandoning the prune
                // then would leave the rest of the online queue to be
                // error-skipped one by one. Re-plan against the new
                // timeline, bounded so a queue being actively rebuilt
                // cannot keep this looping.
                if (retriesLeft > 0) pruneQueueToOffline(retriesLeft - 1)
                return@launch
            }
            val plan = planOfflinePrune(
                items = liveItems.mapIndexed { index, item ->
                    OfflineQueueItem(
                        entryKey = liveKeys[index],
                        mediaId = item.mediaId,
                        availableOffline = available[index],
                    )
                },
                currentIndex = exoPlayer.currentMediaItemIndex,
            )
            if (plan.action == OfflinePruneAction.NONE) {
                if (pausedForScan) {
                    offlineScanResumePending = false
                    exoPlayer.playWhenReady = true
                }
                return@launch
            }
            TrackLog.i(
                "BitChord",
                "Offline Mode on: ${plan.action}, removing ${plan.removeIndices.size} " +
                    "of ${liveItems.size} queued rows",
            )
            if (plan.action == OfflinePruneAction.STOP_AND_CLEAR) {
                // One guarded step, not a row-by-row emptying under a
                // buffering player: pause, stop, clear — and the standby
                // copy with it, so no blend can hand the online queue back.
                crossfade?.onSkipRequested()
                exoPlayer.playWhenReady = false
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
                spare?.let { standby ->
                    standby.playWhenReady = false
                    standby.stop()
                    standby.clearMediaItems()
                }
                return@launch
            }
            if (plan.pauseFirst) exoPlayer.playWhenReady = false
            // Land on the offline row before taking anything out, so the
            // player never sits on a refused row waiting for the gate to
            // error it into the next one. A seek also drops any blend.
            plan.seekToIndex?.let { seekIndex ->
                if (seekIndex in 0 until exoPlayer.mediaItemCount &&
                    entryKey(seekIndex, exoPlayer.getMediaItemAt(seekIndex)) == liveKeys[seekIndex]
                ) {
                    exoPlayer.seekTo(seekIndex, 0L)
                    // Resume exactly as far as the listener had asked for:
                    // prepare() after an error/seek does not un-pause.
                    exoPlayer.prepare()
                }
            }
            // Back to front, so removing one never moves the index of the
            // next — and each removal re-checks the live timeline, because
            // listeners can mutate the queue re-entrantly while it shrinks.
            var removed = 0
            for (index in plan.removeIndices) {
                if (index !in 0 until exoPlayer.mediaItemCount) continue
                if (entryKey(index, exoPlayer.getMediaItemAt(index)) != liveKeys[index]) continue
                exoPlayer.removeMediaItem(index)
                removed++
            }
            // Resume what the scan paused, when the plan kept it
            // playing (current survived, or advanced to the next
            // offline row): pauseFirst/STOP plans stay paused.
            if (pausedForScan) {
                offlineScanResumePending = false
                if (!plan.pauseFirst &&
                    plan.action != OfflinePruneAction.STOP_AND_CLEAR
                ) {
                    exoPlayer.playWhenReady = true
                }
            }
            // Listeners mutating the queue re-entrantly can shift
            // indices so a planned removal is skipped; re-plan
            // (bounded) rather than leaving online rows to be
            // error-skipped one by one.
            if (removed < plan.removeIndices.size && retriesLeft > 0 &&
                AppSettings.offlineModeEnabled.value
            ) {
                pruneQueueToOffline(retriesLeft - 1)
            }
          } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
          } catch (failure: Exception) {
            // The transition boundary never crashes the process:
            // the gate still refuses online opens, and the next
            // toggle re-runs the prune from a clean snapshot.
            TrackLog.w(
                "BitChord",
                "Offline Mode prune failed; gate still guards playback",
                failure,
            )
          }
        }
    }

    private fun observeSettings() {
        scope.launch {
            AppSettings.skipSilence.collect { on ->
                eachPlayer { it.skipSilenceEnabled = on }
                requestOutputReconfiguration()
            }
        }
        scope.launch {
            // Flipping Offline Mode on is a promise about what plays next, and a
            // queue built while the network was up does not keep it: the rows
            // ahead of the playhead are URIs the gate in [streamResolver] now
            // refuses. Take them out at the switch instead of letting the player
            // discover them one error at a time.
            AppSettings.offlineModeEnabled.drop(1).collect { on ->
                if (on) {
                    pruneQueueToOffline()
                } else {
                    // Invalidate any prune still judging on IO.
                    offlinePruneGeneration++
                    if (offlineScanResumePending) {
                        offlineScanResumePending = false
                        player?.playWhenReady = true
                    }
                }
            }
        }
        scope.launch {
            // Re-evaluate the already queued next track immediately when this
            // preference changes, instead of waiting for another timeline event.
            AppSettings.preferMusicOnly.drop(1).collect {
                cancelPrefetch()
                player?.takeIf { it.isPlaying }?.let(::prefetchAround)
            }
        }
        scope.launch {
            AppSettings.preferUsbDac.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            AppSettings.disableDspOnPhoneSpeaker.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            AppSettings.bitPerfectMode.drop(1).collect { bitPerfect ->
                if (bitPerfect && isBitPerfectEffective()) {
                    UsbDacManager.requestPermissionIfNeeded(this@PlaybackService)
                    com.music.bitchord.playback.audio.StudioMasterClarityController.enabled = false
                    eachPlayer {
                        it.setPlaybackSpeed(1.0f)
                        it.skipSilenceEnabled = false
                        it.volume = 1.0f
                    }
                    // No external/system EQ may attach to the session while
                    // Bit-Perfect is effective.
                    closeAudioEffectSession()
                } else {
                    // Leaving Bit-Perfect: the mixer pin goes with it, and the
                    // effect session may reopen for the system EQ panel.
                    clearMixerPin()
                    AudioOutputStatus.publishMixerPinDetail(null)
                    player?.let(::updateAudioEffectSession)
                    com.music.bitchord.playback.audio.StudioMasterClarityController.enabled =
                        AppSettings.studioMasterClarity.value
                    eachPlayer { it.setPlaybackSpeed(AppSettings.playbackSpeed.value) }
                }
                requestOutputReconfiguration()
            }
        }
        scope.launch {
            AudioRouting.selectedId.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            AppSettings.outputPcmMode.drop(1).collect { requestOutputReconfiguration() }
        }
        scope.launch {
            // Not applied to a player mid-transition: [CrossfadeController]
            // stacks a beatmatch stretch on top of this setting, and writing the
            // raw value over it would drop the incoming track back to its own
            // tempo halfway through a blend. The controller re-reads the setting
            // when it restores the rate, so the change still lands.
            AppSettings.playbackSpeed.collect { speed ->
                if (isBitPerfectEffective()) {
                    eachPlayer { it.setPlaybackSpeed(1.0f) }
                    requestOutputReconfiguration()
                    return@collect
                }
                requestOutputReconfiguration()
                if (crossfade?.isTransitioning() == true) return@collect
                crossfade?.applyPlaybackSpeed(speed) ?: eachPlayer { it.setPlaybackSpeed(speed) }
            }
        }
        scope.launch {
            combine(
                AppSettings.syncedLyrics,
                AppSettings.lyricsSources,
                AppSettings.lyricsSourceOrder,
                AppSettings.prioritizeSyllableSync,
            ) { synced, sources, order, prio ->
                synced to sources
            }.distinctUntilChanged().collect {
                loadLyricsForCurrentTrack()
            }
        }
        scope.launch {
            AppSettings.studioMasterClarity.collect { enabled ->
                // The Float32 chain reads this live, so the switch is audible
                // on the next block with no engine rebuild.
                com.music.bitchord.playback.audio.StudioMasterClarityController.enabled =
                    enabled && !AppSettings.bitPerfectMode.value
                requestOutputReconfiguration()
            }
        }
        scope.launch {
            // The Atmos switch, as well as the spatial-audio one: on a device
            // with no Dolby decoder the second *is* the Atmos rendering, so
            // turning Atmos off has to take the widening back with it — see
            // [applySpatialAudioEnabled].
            combine(AppSettings.spatialAudio, AppSettings.dolbyAtmos) { spatial, atmos ->
                spatial to atmos
            }.collect {
                applySpatialAudioEnabled()
                requestOutputReconfiguration()
            }
        }
        scope.launch {
            // All five 3D controls in one collector: any of them
            // changing re-applies the whole voicing to both chains,
            // re-decides plain widening (3D wins while it is on), and
            // re-evaluates offload, which is gated on surround3d in
            // [shouldEnableOffload] — turning 3D on must rebuild the
            // players out of offload, not just start shaping.
            combine(
                AppSettings.surround3d,
                AppSettings.surround3dStrength,
                AppSettings.surround3dMode,
                AppSettings.surround3dCenterAnchor,
                AppSettings.surround3dSpeedSeconds,
            ) { on, strength, mode, anchor, speedSeconds ->
                listOf<Any>(on, strength, mode, anchor, speedSeconds)
            }.collect {
                applySurround3d()
                applySpatialAudioEnabled()
                requestOutputReconfiguration()
            }
        }
        scope.launch {
            AppSettings.loudnessNormalization.collect {
                setupLoudness(player?.currentMediaItem?.mediaId)
                requestOutputReconfiguration()
            }
        }
        scope.launch {
            // Same route the player's output caption reads, so "on speaker"
            // means the same thing here as there.
            combine(
                AppSettings.loudnessOffOnSpeaker,
                AudioOutputStatus.current.map { it.routeKind == AudioRouting.Kind.PHONE }.distinctUntilChanged(),
            ) { off, onSpeaker -> off && onSpeaker }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    setupLoudness(player?.currentMediaItem?.mediaId)
                    requestOutputReconfiguration()
                }
        }
        scope.launch {
            // Explicit <Any, _>: these flows have mixed element types, and
            // letting the reified vararg combine() infer T lands on an
            // intersection type. Nothing is read out of the array — the
            // equaliser reads the settings it wants directly — because seven
            // sources of one curve is seven chances to destructure them in the
            // wrong order.
            combine<Any, Unit>(
                AppSettings.equalizerEnabled,
                AppSettings.equalizerMode,
                AppSettings.equalizerToneX,
                AppSettings.equalizerToneY,
                AppSettings.equalizerFocused,
                AppSettings.equalizerBalance,
                AppSettings.equalizerPreampDb,
                AppSettings.equalizerBands,
                AppSettings.peqBands,
                AppSettings.peqAutoMakeup,
            ) { }.collect {
                applyEqualizer()
                requestOutputReconfiguration()
            }
        }
        scope.launch {
            AppSettings.crossfadeSeconds.drop(1).collect {
                requestOutputReconfiguration()
            }
        }
    }

    /**
     * Renders the equaliser settings into a curve and hands it to both
     * processors.
     *
     * Both, and not just the audible one, for the reason [applySettings] gives:
     * the idle player is the one the next transition starts a song on, and a
     * blend whose two halves were equalised differently would sweep the curve in
     * over the crossfade.
     *
     * The curve is built here rather than in the processor because working out
     * the make-up attenuation walks the whole response ([EqCurve]), and the
     * audio thread is the one place that must not do that.
     */
    private fun applyEqualizer() {
        val enabled = AppSettings.equalizerEnabled.value
        val curve = when (AppSettings.equalizerMode.value) {
            EqualizerMode.DYNAMIC -> toneCurve(
                x = AppSettings.equalizerToneX.value,
                y = AppSettings.equalizerToneY.value,
                focused = AppSettings.equalizerFocused.value,
            )
            EqualizerMode.MANUAL -> manualCurve(AppSettings.equalizerBands.value)
            EqualizerMode.PEQ -> peqCurve(
                bands = AppSettings.peqBands.value,
                autoMakeup = AppSettings.peqAutoMakeup.value,
            )
        }
        val balance = AppSettings.equalizerBalance.value
        val preampDb = AppSettings.equalizerPreampDb.value
        equalizerProcessorA.setTuning(enabled, curve, balance, preampDb)
        equalizerProcessorB.setTuning(enabled, curve, balance, preampDb)
    }

    /**
     * The effective spatial-audio state.
     *
     * Two cases, and they are opposites. Dolby's own mix (an Atmos stream on a
     * device with the licensed decoder) is object-based already, so widening it
     * would fight the mix — the effect holds off for the duration, and
     * [activeTrackIsDolbyAtmos] only ever describes the active player, see
     * [formatListener]. On a device *without* that decoder there is no Dolby
     * render to fight: FFmpeg hands back the bed as ordinary PCM, and this
     * widening is the whole of the "spatial" the listener switched on, so it
     * runs for exactly as long as an Atmos track does.
     *
     * Both processors are kept in lockstep rather than tracking a role swap.
     */
    private fun applySpatialAudioEnabled() {
        // 3D only suppresses plain widening while it is actually
        // shaping: switched on at 0% intensity it shapes nothing, so
        // widening (and the Atmos binaural fallback below) must not
        // be held for it. Strength changes reach here via the
        // surround combine collector, so crossing 0 re-decides this.
        val surroundShaping = AppSettings.surround3d.value &&
            AppSettings.surround3dStrength.value > 0
        val atmosFallback = activeTrackIsDolbyAtmos &&
            !DeviceCodecs.playsDolbyAtmos &&
            AppSettings.dolbyAtmos.value
        // The fallback term respects surround shaping too: while 3D
        // is shaping an Atmos bed, widening on top would double the
        // image — the same no-double-width rule as plain spatial.
        val enabled = !surroundShaping &&
            ((AppSettings.spatialAudio.value && !activeTrackIsDolbyAtmos) ||
                atmosFallback)
        spatialAudioProcessorA.enabled = enabled
        spatialAudioProcessorB.enabled = enabled
        // The Atmos verdict above is 3D's too, and this is called
        // from every place that verdict can change (format change,
        // track becoming current, settings), so 3D is re-applied
        // here rather than at each of those sites separately.
        applySurround3d()
    }

    /**
     * Renders the 3D Surround settings onto both chains' processors.
     *
     * Atmos mirrors [applySpatialAudioEnabled]: on a device with the
     * licensed Dolby decoder an Atmos track is already object-mixed,
     * so 3D holds off for its duration (the stored setting is
     * untouched and shaping resumes on the next non-Atmos track);
     * without that decoder the stream arrives as an ordinary PCM bed
     * and 3D is the spatial rendering the listener switched on, so it
     * runs. Bit-Perfect and phone-speaker bypass are the chain's own
     * gates ([com.music.bitchord.playback.audio.DspChain] flushes and
     * bypasses there), not duplicated here.
     */
    private fun applySurround3d() {
        val atmosHoldOff = activeTrackIsDolbyAtmos && DeviceCodecs.playsDolbyAtmos
        val enabled = AppSettings.surround3d.value && !atmosHoldOff
        val intensity = (AppSettings.surround3dStrength.value / 1000f).coerceIn(0f, 1f)
        val mode = AppSettings.surround3dMode.value
        val centerAnchor = AppSettings.surround3dCenterAnchor.value
        val speedSeconds = AppSettings.surround3dSpeedSeconds.value.toFloat()
        for (processor in listOf(surround3dProcessorA, surround3dProcessorB)) {
            processor.enabled = enabled
            processor.intensity = intensity
            processor.mode = mode
            processor.centerAnchor = centerAnchor
            processor.speedSeconds = speedSeconds
        }
    }

    /**
     * The linear gain [LoudnessProcessor] applies to [mediaId]: YouTube's own
     * normalization figure — see
     * [com.music.bitchord.data.innertube.StreamResolver.loudnessDbFor] —
     * bounded the way the platform effect this replaced was, or exactly 1 when
     * nothing is known yet or the setting is off.
     *
     * Called on the audio thread, so it only reads things that are safe there:
     * a StateFlow value and a ConcurrentHashMap.
     *
     * A track substituted to JioSaavn or an addon still carries a figure here
     * as long as it was queued from YouTube, because [StreamResolver] resolves
     * the YouTube stream alongside the substitute lookup rather than only when
     * one fails — see [StreamResolver.loudnessDbFor]'s own doc.
     */
    private fun loudnessGainFor(mediaId: String): Float = loudnessGainMb(mediaId)
        ?.let { 10.0.pow(it / 2000.0).toFloat() }
        ?: 1f

    private fun loudnessGainMb(mediaId: String?): Int? {
        if (!AppSettings.loudnessNormalization.value) return null
        if (AppSettings.loudnessOffOnSpeaker.value &&
            AudioOutputStatus.current.value.routeKind == AudioRouting.Kind.PHONE
        ) return null
        val id = mediaId?.takeIf { it.isNotBlank() } ?: return null
        val loudnessDb = StreamResolver.loudnessDbFor(id)?.takeIf { it.isFinite() && abs(it) < 1_000.0 } ?: return null
        return (-loudnessDb * 100.0).roundToInt().coerceIn(MIN_LOUDNESS_GAIN_MB, MAX_LOUDNESS_GAIN_MB)
    }

    /**
     * Points the session player's loudness stage at [mediaId] and the track
     * queued after it, and publishes the figure for the pipeline readout.
     *
     * Only the session player's: the spare is pointed at its own track when a
     * transition arms it — see [CrossfadeController]'s `onArmIncoming` — which
     * is the whole point of the stage being per player.
     */
    private fun setupLoudness(mediaId: String?) {
        val exoPlayer = player ?: return
        activeLoudness().track(mediaId, nextMediaIdOf(exoPlayer))
        publishLoudnessFor(mediaId)
    }

    /** The track [exoPlayer] will move onto gaplessly, if any. */
    private fun nextMediaIdOf(exoPlayer: ExoPlayer): String? {
        val next = exoPlayer.nextMediaItemIndex
        if (next == C.INDEX_UNSET || next !in 0 until exoPlayer.mediaItemCount) return null
        return exoPlayer.getMediaItemAt(next).mediaId
    }

    private fun publishLoudnessFor(mediaId: String?) {
        val gainMb = loudnessGainMb(mediaId)
        val lufs = mediaId?.takeIf { it.isNotBlank() }?.let(StreamResolver::loudnessDbFor)
        if (gainMb == null || lufs == null) {
            AudioOutputStatus.publishLoudness(gainDb = null, lufs = null)
        } else {
            AudioOutputStatus.publishLoudness(gainDb = gainMb / 100f, lufs = lufs.toFloat())
        }
    }

    /**
     * One re-read of the readout, a few seconds after a transition, for the
     * track whose YouTube figure had not resolved yet when [setupLoudness]
     * first ran — the substitute lookup that wins the race for a JioSaavn or
     * addon track is often quicker than the YouTube walk running alongside it.
     *
     * Only the readout: the gain itself is read lazily by [LoudnessProcessor]
     * and glides in on its own the moment the figure lands.
     */
    private fun scheduleLoudnessRetry(mediaId: String?) {
        loudnessRetryJob?.cancel()
        val id = mediaId?.takeIf { it.isNotBlank() } ?: return
        if (StreamResolver.loudnessDbFor(id) != null) return
        loudnessRetryJob = scope.launch {
            delay(LOUDNESS_RETRY_MS)
            if (player?.currentMediaItem?.mediaId == id) publishLoudnessFor(id)
        }
    }

    // ---- Discord Rich Presence -------------------------------------------------

    /**
     * Keeps the gateway connection in step with the settings that decide whether
     * there should be one, and re-pushes the presence when the settings that
     * decide what it *says* change.
     *
     * Two collectors rather than one because the two do different work. The
     * account and the master switch can only be honoured by building or tearing
     * down a connection; everything else is a field in a payload that can be
     * re-sent over the connection already open. Combining them would reconnect
     * the socket every time the user typed a character into a button label.
     */
    private fun observeDiscord() {
        scope.launch {
            combine(
                AppSettings.discordToken,
                AppSettings.discordRpcEnabled,
            ) { token, enabled -> token.takeIf { enabled && it.isNotBlank() } }
                .distinctUntilChanged()
                .collectLatest { token ->
                    // Torn down before anything is built, so switching accounts
                    // can't leave the old one's socket up publishing under a
                    // profile the user has just disconnected.
                    discordUpdateJob?.cancel()
                    discordRpc?.let { rpc ->
                        val wasUp = discordPresenceUp
                        discordPresenceUp = false
                        // On IO, not on this collector's main thread: the
                        // teardown closes a socket, and closing one gracefully
                        // — which is what flushes the presence-clear queued on
                        // the line above — blocks until the frame is away.
                        //
                        // Bounded, and that is the point rather than a
                        // precaution. This runs on the way to *replacing*
                        // [discordRpc], so for as long as it takes the field is
                        // null and the feature is off: a teardown that hung —
                        // which one waiting on an unreachable socket did — read
                        // to the user as a switch that had stopped working
                        // altogether until the app was restarted.
                        withContext(Dispatchers.IO + NonCancellable) {
                            withTimeoutOrNull(DISCORD_TEARDOWN_TIMEOUT_MS) {
                                if (wasUp) runCatching { rpc.close() }
                            }
                            runCatching { rpc.closeRPC() }
                        }
                    }
                    discordRpc = null

                    if (token == null) return@collectLatest
                    discordRpc = DiscordRPC(this@PlaybackService, token)
                    // A presence that only appeared at the next track change
                    // would make turning the switch on look like it had done
                    // nothing for the length of a song.
                    player?.takeIf { it.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // The card's own contents, plus the playback rate — which is not
        // cosmetic here: the timestamps are wall-clock instants with the rate
        // divided out, so a change to it invalidates a presence already up.
        scope.launch {
            // Explicit <Any, _> because these flows have mixed element types,
            // and the reified vararg combine() otherwise infers an intersection
            // type. Compared as a list rather than a
            // joined string so two different settings can't stringify alike.
            combine<Any, List<Any>>(
                AppSettings.discordUseDetails,
                AppSettings.discordStatus,
                AppSettings.discordActivityType,
                AppSettings.discordActivityName,
                AppSettings.discordButton1Text,
                AppSettings.discordButton1Visible,
                AppSettings.discordButton2Text,
                AppSettings.discordButton2Visible,
                AppSettings.playbackSpeed,
            ) { it.toList() }
                .distinctUntilChanged()
                // Dropped so the collector's first emission — which arrives at
                // startup, before anything is playing — isn't treated as a
                // change the user made.
                .drop(1)
                .collect {
                    player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // The first track push usually happens before Media3 has configured
        // its decoder, so measured quality arrives just afterwards. Re-send
        // only when the rendered premium line changes; the periodic stats
        // sampler creates fresh snapshots, but must not generate a Discord
        // network update every time when their visible values are identical.
        scope.launch {
            combine(
                NerdStats.current,
                AppSettings.discordShowAudioQuality,
            ) { stats, enabled ->
                discordAudioQualityLine(stats).takeIf { enabled }
            }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                }
        }

        // A network coming back, which is the other half of surviving a spell in
        // the background: the gateway heals itself, but its retry backoff climbs
        // to a minute, and a listener who walked back into Wi-Fi shouldn't watch
        // a blank profile for that long. Nudging it here collapses the wait.
        //
        // [AppSettings.meteredConnection] is null only while there is no active
        // network, so null -> non-null is exactly "we are online again". A
        // metered/unmetered flip is worth acting on too: the socket does not
        // survive a transport handover, and the old one may not have noticed yet.
        scope.launch {
            AppSettings.meteredConnection
                .drop(1)
                .collect { metered ->
                    if (metered == null) return@collect
                    val rpc = discordRpc ?: return@collect
                    withContext(Dispatchers.IO) { runCatching { rpc.wakeUp() } }
                    // Re-pushed rather than left to the gateway's own replay,
                    // because a handover can strand the socket in a state where
                    // it believes it is still connected: the push is what makes
                    // it prove otherwise.
                    if (discordPresenceUp) {
                        player?.takeIf { p -> p.isPlaying }?.let(::pushDiscordPresence)
                    }
                }
        }
    }

    /**
     * Publishes the track [exoPlayer] is on as the user's Discord presence.
     *
     * A no-op with no connection, which is the ordinary case — most people will
     * never connect an account, and this is called from the middle of every
     * track change.
     */
    private fun pushDiscordPresence(exoPlayer: ExoPlayer) {
        if (AppSettings.isOffline) return
        val rpc = discordRpc ?: return
        val song = exoPlayer.currentMediaItem?.toSong() ?: return
        // Read on the main thread, before the push is handed to IO: by the time
        // a coroutine gets to run, the queue may have moved on, and ExoPlayer's
        // state is only legal to read from the thread it was built on.
        val positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        val durationMs = exoPlayer.duration.takeIf { it > 0 } ?: 0L
        // The listener's own rate, not the player's instantaneous one.
        //
        // This is called from the middle of a track change, which is exactly
        // when [CrossfadeController] has a beatmatch stretch stacked on the
        // incoming player — so the player reads back 1.06x for the couple of
        // seconds the blend lasts. Discord only hears about a track when it
        // changes, so that transient rate got stamped into the title as
        // "Song [1.06x]" and stayed there for the rest of the song, over a
        // track that had already been put back on the listener's own tempo.
        // The setting is what the track plays at for all but the handoff, so
        // it is both the honest tag and the right divisor for the countdown.
        val speed = AppSettings.playbackSpeed.value
        val audioQuality = discordAudioQualityLine(NerdStats.current.value)
            .takeIf { AppSettings.discordShowAudioQuality.value }

        discordUpdateJob?.cancel()
        discordPresenceUp = true
        discordUpdateJob = scope.launch(Dispatchers.IO) {
            rpc.updateSong(
                song = song,
                currentPlaybackTimeMillis = positionMs,
                durationMillis = durationMs,
                playbackSpeed = speed,
                useDetails = AppSettings.discordUseDetails.value,
                status = AppSettings.discordStatus.value,
                button1Text = AppSettings.discordButton1Text.value,
                button1Visible = AppSettings.discordButton1Visible.value,
                button2Text = AppSettings.discordButton2Text.value,
                button2Visible = AppSettings.discordButton2Visible.value,
                activityType = AppSettings.discordActivityType.value,
                activityName = AppSettings.discordActivityName.value,
                audioQuality = audioQuality,
            ).onFailure {
                TrackLog.d("BitChord", "Discord presence failed: ${it.message}", about = song.videoId)
            }
        }
    }

    /**
     * Takes the presence down but leaves the socket up, so resuming doesn't pay
     * for a reconnect. Discord clears the card on an activity-less presence.
     */
    private fun clearDiscordPresence() {
        val rpc = discordRpc ?: return
        if (!discordPresenceUp) return
        discordPresenceUp = false
        discordUpdateJob?.cancel()
        discordUpdateJob = scope.launch(Dispatchers.IO) {
            runCatching { rpc.close() }
        }
    }

    /**
     * Submits a finished ListenBrainz listen, but only if the service is
     * actually scrobbling — the settings are read at call time so the helper
     * stays a no-op whenever ListenBrainz is switched off.
     */
    private fun submitListenBrainzFinished(song: Song, startMs: Long, durationMs: Long?) {
        val lbEnabled = AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
        val lbToken = AppSettings.listenBrainzToken.value
        if (!lbEnabled || lbToken.isBlank()) return
        val endMs = System.currentTimeMillis()
        scope.launch {
            ListenBrainzManager.submitFinished(lbToken, song, startMs, endMs, durationMs, AppSettings.listenBrainzPrimaryArtistOnly.value)
        }
    }

    /** Sends a ListenBrainz "now playing" update for the current track. */
    private fun submitListenBrainzPlayingNow(song: Song, positionMs: Long, durationMs: Long?) {
        val lbEnabled = AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
        val lbToken = AppSettings.listenBrainzToken.value
        if (!lbEnabled || lbToken.isBlank()) return
        scope.launch {
            ListenBrainzManager.submitPlayingNow(lbToken, song, positionMs, durationMs, AppSettings.listenBrainzPrimaryArtistOnly.value)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    /**
     * Called by Android when the user swipes this app's task away from the
     * recent apps screen.
     *
     * With [AppSettings.stopOnTaskRemoved] OFF (the default) a swipe is not
     * a stop request: the foreground service and media session stay alive
     * and playback runs on. With it ON the swipe means what the setting
     * says — "Stops playback when swiped away from recent apps" — so
     * playback stops even mid-track, after the queue snapshot and playback
     * state are saved for resume.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val hasActivePlayback = isPlayingAnywhere() || player?.playWhenReady == true
        if (!shouldStopOnTaskRemoved(AppSettings.stopOnTaskRemoved.value, hasActivePlayback)) {
            // Keep playback service running in the foreground so playback and
            // system notifications (including OriginOS Atomic Island) continue seamlessly.
            // DO NOT call super.onTaskRemoved(rootIntent) because Media3's default MediaSessionService
            // implementation calls pauseAllPlayersAndStopSelf()!
            val exoPlayer = player
            if (hasActivePlayback && exoPlayer != null) {
                // Synchronously commit exact position and state
                runCatching {
                    saveQueueSnapshotImmediately(exoPlayer)
                    savePlaybackState(exoPlayer)
                }
                val actuallyPlaying = exoPlayer.isPlaying && exoPlayer.playbackState != Player.STATE_ENDED && exoPlayer.playbackState != Player.STATE_IDLE
                publishWidgetState(playing = actuallyPlaying)
                runCatching {
                    currentNotification?.let { notif ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
                        } else {
                            startForeground(NOTIFICATION_ID, notif)
                        }
                    }
                }
            }
            return
        }
        // Setting ON: stop even while playing. Snapshot first so the
        // next launch resumes the queue at the exact position.
        player?.let { exoPlayer ->
            runCatching {
                saveQueueSnapshotImmediately(exoPlayer)
                savePlaybackState(exoPlayer)
            }
        }
        publishWidgetState(playing = false)
        // A receiver left playing with nothing on the phone to drive it
        // would run out its few queued tracks and stop on its own anyway;
        // better to say so now than leave the TV on a casting screen.
        if (castPlayback.active) CastController.disconnect(resumeHere = false)
        // Both, or a swipe-away mid-crossfade leaves the outgoing track
        // playing on its own out of a service that is on its way out.
        eachPlayer { it.stop() }
        // The stopped players' session id is stale the moment
        // they stop; nothing may attach to it afterwards.
        AppSettings.audioSessionId.value = 0
        closeAudioEffectSession()
        abandonAudioFocus()
        // Dismiss the media notification explicitly; relying on
        // onDestroy alone can leave it lingering on some OEMs.
        runCatching {
            stopForeground(android.app.Service.STOP_FOREGROUND_REMOVE)
        }
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE)
                as? android.app.NotificationManager)?.cancel(NOTIFICATION_ID)
        }
        currentNotification = null
        stopSelf()
        return
    }

    /**
     * Whether this device is putting sound out right now — locally or through a
     * cast receiver — as opposed to merely holding a queue it was told to play.
     */
    private fun isPlayingAnywhere(): Boolean =
        player?.isPlaying == true || spare?.isPlaying == true || castPlayback.isPlaying

    /**
     * Sheds re-fetchable caches under memory pressure. Only safe clears:
     * concurrent maps and nullable snapshot vars whose readers already
     * treat absence as a cache miss. Playback state, the queue and the
     * players are untouched. TRIM_MEMORY_BACKGROUND and above only —
     * lighter trims (UI hidden etc.) are routine while playing.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level < ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) return
        searchResults.clear()
        searchBrowseResults.clear()
        cachedRecents = null
        cachedQuickPicks = null
        localBitrateCache.clear()
        prefetchedNextTracksAtMs.clear()
    }

    override fun onDestroy() {
        // Every step is guarded: one throwing teardown step (a widget
        // push, a receiver unregister, a snapshot save) must not skip
        // the rest, and the finally backstop guarantees the scope,
        // session, both players and super.onDestroy() always run.
        try {
            runCatching {
                isServiceRunning = false
                currentService = null
                activeExoPlayer = null
            }
            runCatching {
                MediaWidgetSnapshot.setPlaying(this, false)
                val stoppedSnapshot = MediaWidgetSnapshot.load(this).copy(isPlaying = false)
                MediaWidgetSnapshot.save(this, stoppedSnapshot, commitSync = true)
                MediaWidget.pushSync(this, stoppedSnapshot)
            }
            runCatching {
                artworkBytesJob?.cancel()
                currentArtworkBytesJob?.cancel()
            }
            runCatching {
                WearBridge.attachStreams(null)
                WearBridge.releaseSpeaker()
            }
            // Let go of the receiver's player but leave its session alone: a
            // service that idles out while casting is not the listener choosing to
            // stop, and the next one picks the session up where it was.
            runCatching {
                CastController.detach(castPlayback)
                castPlayback.release()
            }
            runCatching {
                closeAudioEffectSession()
                // No stale session id may outlive the players: the system EQ
                // panel and pipeline sheet would attach to/read a dead session.
                AppSettings.audioSessionId.value = 0
            }
            runCatching {
                focusPauseJob?.cancel()
                duckReassertJob?.cancel()
                abandonAudioFocus()
                unregisterBecomingNoisyReceiver()
            }
            runCatching {
                // Don't leave a bit-perfect mixer pin behind for the next session.
                clearMixerPin()
                UsbDacManager.unregister(this)
            }
            runCatching {
                bluetoothTracker.stop()
                audioManager?.unregisterAudioDeviceCallback(outputDeviceCallback)
            }
            runCatching { partySync?.stop() }
            partySync = null
            runCatching {
                player?.let {
                    saveQueueSnapshot(it)
                    savePlaybackState(it)
                }
            }
            // And to leave the widgets showing a play button. Nothing else reports a
            // swipe-away, so a widget left on the home screen would sit there with a
            // pause glyph on a service that no longer exists.
            runCatching { publishWidgetState(playing = false) }
            runCatching {
                lyricsTickerJob?.cancel()
                serviceLyricsJob?.cancel()
            }
            lyricsTickerJob = null
            serviceLyricsJob = null
            serviceLyrics = null
            runCatching {
                cancelPrefetch()
                trackAnalyzer.release()
                loudnessRetryJob?.cancel()
            }
            // The YouTube Music history entry for whatever was playing, closed out
            // on the same terms as the ListenBrainz submit below: a swipe-away never
            // fires STATE_ENDED, and the tracker's own scope outlives this service,
            // so the ping still goes out after the service scope is cancelled.
            runCatching {
                PlaybackTracker.onPlaybackFinished(
                    player?.currentPosition?.div(1000) ?: lastPositionSeconds,
                )
            }
            // Also the last chance to close out the track that was playing — a
            // swipe-away or stop never fires STATE_ENDED, so the session would
            // otherwise end with an un-scrobbled song. This must not ride on the
            // service scope: it is cancelled a few lines down, and the request
            // should still reach ListenBrainz.
            runCatching {
                val lastSong = listenBrainzSong
                if (lastSong != null && listenBrainzStartMs > 0L) {
                    val lbEnabled =
                        AppSettings.scrobblingAvailable && AppSettings.listenBrainzEnabled.value
                    val lbToken = AppSettings.listenBrainzToken.value
                    if (lbEnabled && lbToken.isNotBlank()) {
                        val lastStart = listenBrainzStartMs
                        val lastDuration = player?.duration?.takeIf { it > 0 }
                        CoroutineScope(Dispatchers.IO + CrashDiagnostics.handler("listenbrainz-teardown")).launch {
                            ListenBrainzManager.submitFinished(
                                lbToken, lastSong, lastStart, System.currentTimeMillis(), lastDuration,
                                AppSettings.listenBrainzPrimaryArtistOnly.value,
                            )
                        }
                    }
                }
            }
            // Last chance to get the current track's minutes onto disk: the scope is
            // cancelled a few lines down and the sampler goes with it.
            runCatching { ListeningRecorder.onStopped() }
            // Discord, on the same terms as the ListenBrainz submit above: the
            // service scope is cancelled a few lines down, and a presence left up
            // would advertise a track that stopped when the process did — until
            // Discord noticed the socket had gone, which can take minutes.
            runCatching {
                discordRpc?.let { rpc ->
                    discordRpc = null
                    val wasUp = discordPresenceUp
                    discordPresenceUp = false
                    CoroutineScope(Dispatchers.IO + CrashDiagnostics.handler("discord-teardown")).launch {
                        withTimeoutOrNull(DISCORD_TEARDOWN_TIMEOUT_MS) {
                            if (wasUp) runCatching { rpc.close() }
                        }
                        runCatching { rpc.closeRPC() }
                    }
                }
            }
            runCatching { cancelTransportFades(restoreVolume = true) }
            runCatching { scope.cancel() }
            runCatching { QueueShuffle.isCrossfadeTransitioning = null }
            SourceResolver.playheadStarvingProbe = null
            runCatching { crossfade?.release() }
            crossfade = null
            runCatching { mediaSession?.release() }
            mediaSession = null
            runCatching {
                player?.removeListener(playbackListener)
                player?.removeAnalyticsListener(formatListener)
                player?.release()
            }
            player = null
            // Released too, and not conditionally: mid-crossfade it is holding a
            // decoder and an open audio track of its own, and the service going away
            // is not a reason to leave either behind.
            runCatching { spare?.release() }
            spare = null
            runCatching {
                AudioOutputStatus.reset()
                NerdStats.forgetLastSession()
                localBitrateCache.clear()
                StreamByteTelemetry.clear()
            }
        } finally {
            // Backstop: normally everything above already ran and these
            // are null/no-ops; if anything escaped a guard, the scope,
            // crossfade, session and both players are still released
            // exactly once (fields nulled before releasing) and
            // super.onDestroy() always runs.
            runCatching { scope.cancel() }
            val dyingCrossfade = crossfade
            crossfade = null
            runCatching { dyingCrossfade?.release() }
            val dyingSession = mediaSession
            mediaSession = null
            runCatching { dyingSession?.release() }
            val dyingPlayer = player
            player = null
            runCatching {
                dyingPlayer?.removeListener(playbackListener)
                dyingPlayer?.removeAnalyticsListener(formatListener)
                dyingPlayer?.release()
            }
            val dyingSpare = spare
            spare = null
            runCatching { dyingSpare?.release() }
            super.onDestroy()
        }
    }

    private fun loadLyricsForCurrentTrack() {
        val currentSong = player?.currentMediaItem?.toSong() ?: run {
            serviceLyrics = null
            stopLyricsTicker()
            return
        }

        if (!AppSettings.syncedLyrics.value) {
            serviceLyrics = null
            stopLyricsTicker()
            return
        }

        val trackDurationMs = (player?.duration ?: 0L).takeIf { it > 0 } ?: 0L

        serviceLyricsJob?.cancel()
        serviceLyricsJob = scope.launch(Dispatchers.IO) {
          try {
            val localUri = currentSong.localUri
            var lines: List<LyricLine>? = null
            if (localUri != null) {
                lines = EmbeddedLyrics.forUri(this@PlaybackService, localUri)
            }
            if (lines == null && !AppSettings.isOffline && !currentSong.videoId.startsWith("file://") && !currentSong.videoId.startsWith("content://")) {
                val found = LyricsRepository.lyrics(
                    videoId = currentSong.videoId,
                    title = currentSong.title,
                    artist = currentSong.artist,
                    durationMs = trackDurationMs,
                    album = currentSong.albumName,
                    sources = AppSettings.lyricsSources.value,
                    order = AppSettings.lyricsSourceOrder.value,
                    prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                )
                lines = found?.lines
            }
            withContext(Dispatchers.Main) {
                serviceLyrics = lines
                if (player?.isPlaying == true) {
                    updateLyricSubtitle()
                }
            }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            // No lyrics is a display state, not a playback failure.
            TrackLog.w("BitChord", "lyrics load failed", error)
          }
        }
    }

    private fun startLyricsTicker() {
        if (lyricsTickerJob?.isActive == true) return
        lyricsTickerJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
              try {
                updateLyricSubtitle()
                checkNearEndPrefetch()
                // Keeps the bit-exact verdict's crossfade/volume inputs live
                // while playing; publishPlaybackState no-ops when unchanged.
                publishPlaybackState()
                // The notification lyric subtitle is a lock-screen feature, so
                // this ticker deliberately keeps running screen-off — but a
                // lyric line changes on a seconds scale, so 1 s there is
                // plenty and halves the wakeups. Near-end prefetch also has
                // the progress sampler as a backstop.
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (error: Exception) {
                TrackLog.w("BitChord", "lyrics ticker tick failed", error)
              }
                delay(if (isScreenInteractive()) 500L else 1_000L)
            }
        }
    }

    private fun stopLyricsTicker() {
        lyricsTickerJob?.cancel()
        lyricsTickerJob = null
        updateLyricSubtitle()
    }

    private fun updateLyricSubtitle() {
        val exoPlayer = player ?: return
        val currentSong = exoPlayer.currentMediaItem?.toSong() ?: return
        val lines = serviceLyrics
        val pos = exoPlayer.currentPosition
        val subtitleText = if (lines != null && lines.isNotEmpty() && AppSettings.syncedLyrics.value) {
            val idx = lines.indexOfLast { it.timeMs <= pos }
            val currentLine = lines.getOrNull(idx)
            if (currentLine != null && !currentLine.isGap && currentLine.text.isNotBlank()) {
                "♪ ${currentLine.text}"
            } else {
                currentSong.artist
            }
        } else {
            currentSong.artist
        }

        if (subtitleText != lastPublishedSubtitle) {
            lastPublishedSubtitle = subtitleText
            // buildUpon() off the metadata that's already playing, not a fresh
            // Builder() — a synced lyric line can advance every second or two,
            // and re-stating setArtworkUri() on every tick made media3 treat
            // the cover as newly changed that often, racing its own artwork
            // decode/cache against the legacy MediaSession broadcast and
            // crashing with "cannot use a recycled source in createBitmap".
            // Carrying the existing artwork field forward keeps that field
            // untouched while still firing onMediaMetadataChanged for the
            // subtitle itself.
            exoPlayer.playlistMetadata = exoPlayer.mediaMetadata
                .buildUpon()
                .setSubtitle(subtitleText)
                .build()
        }
    }

    /**
     * What the MediaSession, and so every control surface, actually talks to.
     *
     * Two behaviours are grafted onto the player here rather than left to
     * ExoPlayer's defaults:
     *
     * **Back restarts the track.** ExoPlayer already implements
     * restart-then-skip in [Player.seekToPrevious], gated on
     * `maxSeekToPreviousPosition`. External surfaces don't use it:
     * [DefaultMediaNotificationProvider] binds its previous button to
     * `COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM`, which skips unconditionally. So
     * that command is redirected rather than left to behave differently
     * depending on which back button was pressed.
     *
     * **A skip cancels the crossfade.** Blending is for a track running out,
     * not for one being changed: told to move on, the listener wants the song
     * they were on to stop, not to keep playing over the one they asked for.
     * So every skip tells [CrossfadeController] to drop whatever is in flight
     * and then moves the queue plainly.
     *
     * Command availability is deliberately untouched — mutating it through a
     * [ForwardingPlayer] means intercepting listener callbacks too. The one
     * consequence is the first track of a queue, where ExoPlayer withholds
     * `COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM` for want of a previous item: back
     * stays inert on those surfaces, exactly as it already was. In the app it
     * restarts, since that path asks for `COMMAND_SEEK_TO_PREVIOUS`.
     */
    private class SessionPlayer(
        player: Player,
        private val crossfade: CrossfadeController,
        /**
         * Reports that what just came through here was the *user's* doing.
         *
         * This wrapper is the door every external surface knocks on — the
         * app, the notification, a headset button, Android Auto — while the
         * service's own programmatic moves go straight to the ExoPlayer
         * underneath it. That asymmetry is the whole reason a party can tell
         * a listener's action from its own corrections. See [PartySync].
         */
        private val onUserIntent: () -> Unit,
        /** @see PartySync.shouldDeferPlay */
        private val deferPlayToParty: () -> Boolean,
        /** @see PartySync.onLockedTransport */
        private val lockedTransport: (Boolean) -> Boolean,
        /** Cast or the watch, whichever is the speaker — its clock is what this reports. */
        private val cast: RemoteSpeaker,
        private val onFadePlay: (Player, () -> Unit) -> Unit,
        private val onFadePause: (Player, () -> Unit) -> Unit,
        private val onCancelFades: () -> Unit,
        private val getSubtitle: () -> String?,
    ) : ForwardingPlayer(player), CastSink {

        // The listeners registered through this wrapper, kept so the receiver's
        // changes can be announced to them. The phone's own player never
        // announces them — it is paused, and as far as it knows nothing is
        // happening.
        private val listeners = CopyOnWriteArraySet<Player.Listener>()
        private var reportedPlayWhenReady = false
        private var reportedPlaybackState = Player.STATE_IDLE
        private var reportedIsPlaying = false

        init {
            cast.sink = this
        }

        private companion object {
            val CAST_DEVICE: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
                .setMinVolume(0)
                .setMaxVolume(100)
                .build()

            /** A hardware key press, as a share of the receiver's range. */
            const val VOLUME_STEP = 0.05f
        }

        override fun addListener(listener: Player.Listener) {
            listeners += listener
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners -= listener
            super.removeListener(listener)
        }

        // While a receiver is the speaker the phone's player is paused and its
        // clock is stale, so everything that describes playback is the
        // receiver's. The queue, the metadata and the commands stay the
        // phone's.
        override fun getPlayWhenReady() = if (cast.active) cast.playWhenReady else super.getPlayWhenReady()

        override fun isPlaying() = if (cast.active) cast.isPlaying else super.isPlaying()

        override fun getPlaybackState() = if (cast.active) cast.playbackState else super.getPlaybackState()

        override fun getCurrentPosition() = if (cast.active) cast.positionMs else super.getCurrentPosition()

        override fun getContentPosition() = if (cast.active) cast.positionMs else super.getContentPosition()

        override fun getBufferedPosition() = if (cast.active) cast.positionMs else super.getBufferedPosition()

        override fun getContentBufferedPosition() =
            if (cast.active) cast.positionMs else super.getContentBufferedPosition()

        override fun getDuration(): Long =
            if (cast.active && cast.durationMs != C.TIME_UNSET) cast.durationMs else super.getDuration()

        override fun getContentDuration(): Long =
            if (cast.active && cast.durationMs != C.TIME_UNSET) cast.durationMs else super.getContentDuration()

        // The receiver is a remote output with a volume of its own, which is
        // what makes the hardware keys move it instead of the phone's.
        override fun getDeviceInfo(): DeviceInfo = if (cast.active) CAST_DEVICE else super.getDeviceInfo()

        override fun getDeviceVolume(): Int = if (cast.active) cast.deviceVolume else super.getDeviceVolume()

        override fun isDeviceMuted(): Boolean = if (cast.active) false else super.isDeviceMuted()

        override fun setDeviceVolume(volume: Int, flags: Int) {
            if (cast.active) cast.setVolume(volume / 100f) else super.setDeviceVolume(volume, flags)
        }

        @Suppress("DEPRECATION")
        override fun setDeviceVolume(volume: Int) {
            if (cast.active) cast.setVolume(volume / 100f) else super.setDeviceVolume(volume)
        }

        override fun increaseDeviceVolume(flags: Int) {
            if (cast.active) nudgeReceiverVolume(+VOLUME_STEP) else super.increaseDeviceVolume(flags)
        }

        @Suppress("DEPRECATION")
        override fun increaseDeviceVolume() {
            if (cast.active) nudgeReceiverVolume(+VOLUME_STEP) else super.increaseDeviceVolume()
        }

        override fun decreaseDeviceVolume(flags: Int) {
            if (cast.active) nudgeReceiverVolume(-VOLUME_STEP) else super.decreaseDeviceVolume(flags)
        }

        @Suppress("DEPRECATION")
        override fun decreaseDeviceVolume() {
            if (cast.active) nudgeReceiverVolume(-VOLUME_STEP) else super.decreaseDeviceVolume()
        }

        override fun setDeviceMuted(muted: Boolean, flags: Int) {
            if (!cast.active) super.setDeviceMuted(muted, flags)
        }

        @Suppress("DEPRECATION")
        override fun setDeviceMuted(muted: Boolean) {
            if (!cast.active) super.setDeviceMuted(muted)
        }

        private fun nudgeReceiverVolume(delta: Float) =
            cast.setVolume(cast.deviceVolume / 100f + delta)

        override fun onRemotePlaybackChanged() {
            val flags = FlagSet.Builder()
            val playWhenReady = getPlayWhenReady()
            val state = getPlaybackState()
            val playing = isPlaying()
            if (playWhenReady != reportedPlayWhenReady) {
                reportedPlayWhenReady = playWhenReady
                flags.add(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                listeners.forEach {
                    it.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
                }
            }
            if (state != reportedPlaybackState) {
                reportedPlaybackState = state
                flags.add(Player.EVENT_PLAYBACK_STATE_CHANGED)
                listeners.forEach { it.onPlaybackStateChanged(state) }
            }
            if (playing != reportedIsPlaying) {
                reportedIsPlaying = playing
                flags.add(Player.EVENT_IS_PLAYING_CHANGED)
                listeners.forEach { it.onIsPlayingChanged(playing) }
            }
            // Always: a controller extrapolates the position from the last one
            // it was given, and has to be re-anchored whenever the receiver
            // has been seeked, stalled or resumed.
            flags.add(Player.EVENT_POSITION_DISCONTINUITY)
            val position = Player.PositionInfo(
                null,
                currentMediaItemIndex,
                currentMediaItem,
                null,
                currentPeriodIndex,
                currentPosition,
                contentPosition,
                C.INDEX_UNSET,
                C.INDEX_UNSET,
            )
            listeners.forEach {
                it.onPositionDiscontinuity(position, position, Player.DISCONTINUITY_REASON_INTERNAL)
            }
            val events = Player.Events(flags.build())
            listeners.forEach { it.onEvents(this, events) }
        }

        override fun onRemoteRouteChanged() {
            val info = getDeviceInfo()
            listeners.forEach { it.onDeviceInfoChanged(info) }
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_DEVICE_INFO_CHANGED).build())
            listeners.forEach { it.onEvents(this, events) }
            onRemoteVolumeChanged()
        }

        override fun onRemoteVolumeChanged() {
            val volume = getDeviceVolume()
            val muted = isDeviceMuted()
            listeners.forEach { it.onDeviceVolumeChanged(volume, muted) }
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_DEVICE_VOLUME_CHANGED).build())
            listeners.forEach { it.onEvents(this, events) }
        }

        /** Back, on a receiver: restart past the first seconds, else the previous track. */
        private fun castPrevious() {
            if (cast.positionMs > wrappedPlayer.maxSeekToPreviousPosition || !wrappedPlayer.hasPreviousMediaItem()) {
                cast.seekTo(0L)
            } else {
                wrappedPlayer.seekToPreviousMediaItem()
            }
        }

        /**
         * What the listener had asked for before a track change.
         *
         * Read from the phone's own player, never the receiver's: a cast session
         * keeps the phone paused by design, and its playWhenReady says nothing
         * about whether skipping on the phone should start sound.
         */
        private fun intentToPlay(): Boolean =
            !cast.active && (super.getPlayWhenReady() || super.isPlaying())

        /**
         * Carries that intention onto whatever item the player was just moved
         * to. An online track is not ready the moment it becomes current — its
         * stream URL is resolved while Media3 prepares — so the intent is put
         * back as playWhenReady now and playback follows as soon as it is
         * prepared. A listener who skipped while paused gets the new track
         * loaded, but not started: playWhenReady stays false.
         */
        private fun settleAfterTrackChange(wasPlaying: Boolean) {
            if (cast.active) return
            if (super.getPlaybackState() == Player.STATE_IDLE) {
                super.prepare()
            }
            if (wasPlaying) {
                onFadePlay(wrappedPlayer) {
                    super.setPlayWhenReady(true)
                    super.play()
                }
            } else {
                super.setPlayWhenReady(false)
            }
        }

        /**
         * Whether this device is a listener in a party its host has taken
         * control of — see [ListenTogether.State.controlsLocked].
         *
         * Checked here, at the door, rather than only in the app: the
         * notification, a headset button and Android Auto all arrive through
         * this wrapper too, and a listener who can skip the party's track from
         * their lock screen is not restricted at all.
         *
         * What this is not is the enforcement. The server refuses these actions
         * from a listener independently; this is what stops a surface from
         * appearing to work and then being silently overruled.
         */
        private fun locked(): Boolean = ListenTogether.state.value.controlsLocked

        override fun play() {
            // Locked, this plays only here — the party carries on untouched and
            // this device rejoins it wherever it has got to. See
            // [PartySync.onLockedTransport], which owns that catch-up.
            if (lockedTransport(true)) return
            onUserIntent()
            // Held back only when a party will schedule the start for everyone
            // at once — see [PartySync.shouldDeferPlay], which starts the player
            // itself on the party's instant, and starts it anyway if the party
            // never answers. Outside a party this is an ordinary play().
            if (deferPlayToParty()) return
            if (cast.active) {
                cast.play()
                return
            }
            onFadePlay(wrappedPlayer) {
                // A parked track sits IDLE after stop(); play()
                // alone never re-prepares it, so the button was
                // dead. Prepare first, then play.
                if (LosslessPolicy.shouldPrepareOnPlay(
                        stateIdle =
                            super.getPlaybackState() == Player.STATE_IDLE,
                        hasCurrentItem = super.getCurrentMediaItem() != null,
                    )
                ) {
                    super.prepare()
                }
                super.play()
            }
        }

        override fun pause() {
            if (lockedTransport(false)) return
            onUserIntent()
            if (cast.active) {
                cast.pause()
                return
            }
            onFadePause(wrappedPlayer) { super.pause() }
        }

        // Not blocked when locked: stopping is this device going quiet, which
        // is the listener's own business, and the lifecycle paths that call it
        // are not asking to move the party.
        override fun stop() {
            if (locked()) { onCancelFades(); super.stop(); return }
            onUserIntent()
            onCancelFades()
            super.stop()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (lockedTransport(playWhenReady)) return
            onUserIntent()
            if (playWhenReady && deferPlayToParty()) return
            if (cast.active) {
                if (playWhenReady) cast.play() else cast.pause()
                return
            }
            if (playWhenReady) {
                onFadePlay(wrappedPlayer) {
                    if (LosslessPolicy.shouldPrepareOnPlay(
                            stateIdle =
                                super.getPlaybackState() == Player.STATE_IDLE,
                            hasCurrentItem =
                                super.getCurrentMediaItem() != null,
                        )
                    ) {
                        super.prepare()
                    }
                    super.setPlayWhenReady(true)
                }
            } else {
                onFadePause(wrappedPlayer) { super.setPlayWhenReady(false) }
            }
        }

        // The playhead belongs to the party while locked: it goes where the
        // host puts it, and a local seek would only be dragged back by the next
        // reconcile anyway.
        override fun seekTo(positionMs: Long) {
            if (locked()) return
            onUserIntent()
            if (cast.active) {
                cast.seekTo(positionMs)
                return
            }
            super.seekTo(positionMs)
        }

        override fun seekBack() {
            if (locked()) return
            onUserIntent()
            if (cast.active) {
                cast.seekTo(cast.positionMs - seekBackIncrement)
                return
            }
            super.seekBack()
        }

        override fun seekForward() {
            if (locked()) return
            onUserIntent()
            if (cast.active) {
                cast.seekTo(cast.positionMs + seekForwardIncrement)
                return
            }
            super.seekForward()
        }

        override fun seekToPrevious() {
            if (locked()) return
            onUserIntent()
            onCancelFades()
            if (cast.active) {
                castPrevious()
                return
            }
            val wasPlaying = intentToPlay()
            val prevIdx = if (wrappedPlayer.currentPosition <= wrappedPlayer.maxSeekToPreviousPosition) {
                nextValidQueueIndex(wrappedPlayer, wrappedPlayer.currentMediaItemIndex - 1, forward = false)
            } else null
            if (prevIdx != null && prevIdx != wrappedPlayer.currentMediaItemIndex - 1) {
                wrappedPlayer.seekTo(prevIdx, 0L)
            } else {
                super.seekToPrevious()
            }
            settleAfterTrackChange(wasPlaying)
        }

        override fun seekToDefaultPosition() {
            if (locked()) return
            onUserIntent()
            if (cast.active) {
                cast.seekTo(0L)
                return
            }
            super.seekToDefaultPosition()
        }

        override fun seekToDefaultPosition(mediaItemIndex: Int) {
            if (locked()) return
            // A stale controller index (queue shrank since it was read)
            // is dropped, never handed to ExoPlayer to throw on.
            if (mediaItemIndex !in 0 until wrappedPlayer.mediaItemCount) return
            onUserIntent()
            onCancelFades()
            val wasPlaying = intentToPlay()
            super.seekToDefaultPosition(mediaItemIndex)
            settleAfterTrackChange(wasPlaying)
        }

        override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
            if (locked()) return
            onUserIntent()
            val valid = mediaItems.filter(::isValidQueueMediaItem)
            if (valid.isEmpty()) return
            super.setMediaItems(valid, resetPosition)
        }

        override fun setMediaItems(
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ) {
            if (locked()) return
            onUserIntent()
            val target = mediaItems.getOrNull(startIndex)
            val valid = mediaItems.filter(::isValidQueueMediaItem)
            if (valid.isEmpty()) return
            val mappedIndex = target?.let { t ->
                valid.indexOfFirst { it.mediaId == t.mediaId }.takeIf { it >= 0 }
            } ?: startIndex.coerceIn(valid.indices)
            super.setMediaItems(valid, mappedIndex, startPositionMs)
        }

        // Every other way the running order can change from outside: Play next,
        // Add to queue, removing a row, dragging one. None of these move the
        // playhead, so before they were reported the party's copy of the queue
        // silently went stale and only caught up at the next track change.
        //
        // All refused while locked: the queue is what plays next, so a listener
        // who can reorder it is still choosing the music.
        override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
            if (locked()) return
            onUserIntent()
            val valid = mediaItems.filter(::isValidQueueMediaItem)
            if (valid.isEmpty()) return
            super.addMediaItems(index.coerceIn(0, wrappedPlayer.mediaItemCount), valid)
        }

        override fun addMediaItems(mediaItems: List<MediaItem>) {
            if (locked()) return
            onUserIntent()
            val valid = mediaItems.filter(::isValidQueueMediaItem)
            if (valid.isEmpty()) return
            super.addMediaItems(valid)
        }

        override fun removeMediaItem(index: Int) {
            if (locked()) return
            if (index !in 0 until wrappedPlayer.mediaItemCount) return
            onUserIntent()
            super.removeMediaItem(index)
        }

        override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
            if (locked()) return
            val count = wrappedPlayer.mediaItemCount
            val from = fromIndex.coerceIn(0, count)
            val to = toIndex.coerceIn(0, count)
            if (from >= to) return
            onUserIntent()
            super.removeMediaItems(from, to)
        }

        override fun moveMediaItem(currentIndex: Int, newIndex: Int) {
            if (locked()) return
            val count = wrappedPlayer.mediaItemCount
            if (currentIndex !in 0 until count) return
            onUserIntent()
            super.moveMediaItem(currentIndex, newIndex.coerceIn(0, count - 1))
        }

        override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {
            if (locked()) return
            val count = wrappedPlayer.mediaItemCount
            val from = fromIndex.coerceIn(0, count)
            val to = toIndex.coerceIn(0, count)
            if (from >= to) return
            onUserIntent()
            // newIndex addresses the list with the moved range removed.
            super.moveMediaItems(from, to, newIndex.coerceIn(0, count - (to - from)))
        }

        override fun replaceMediaItems(
            fromIndex: Int,
            toIndex: Int,
            mediaItems: List<MediaItem>,
        ) {
            if (locked()) return
            val valid = mediaItems.filter(::isValidQueueMediaItem)
            // An empty replacement is a deliberate range delete and
            // stays legal; a non-empty one whose every item is invalid
            // would delete by accident, so that edit is dropped whole,
            // as set/add already drop theirs.
            if (mediaItems.isNotEmpty() && valid.isEmpty()) return
            val count = wrappedPlayer.mediaItemCount
            val from = fromIndex.coerceIn(0, count)
            val to = toIndex.coerceIn(0, count)
            if (from > to) return
            onUserIntent()
            super.replaceMediaItems(from, to, valid)
        }

        override fun clearMediaItems() {
            if (locked()) return
            onUserIntent()
            super.clearMediaItems()
        }

        override fun getMediaMetadata(): MediaMetadata {
            val base = wrappedPlayer.mediaMetadata
            val subtitle = getSubtitle()
            return if (!subtitle.isNullOrBlank()) {
                base.buildUpon().setSubtitle(subtitle).build()
            } else {
                base
            }
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            if (locked()) return
            onUserIntent()
            onCancelFades()
            crossfade.onSkipRequested()
            if (mediaItemIndex !in 0 until wrappedPlayer.mediaItemCount) return
            // The track already on the receiver: a position in it is the
            // receiver's to seek, not the paused phone's.
            if (cast.active && mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
                cast.seekTo(positionMs)
                return
            }
            val wasPlaying = intentToPlay()
            if (mediaItemIndex <= wrappedPlayer.currentMediaItemIndex) {
                wrappedPlayer.seekTo(mediaItemIndex, positionMs)
                settleAfterTrackChange(wasPlaying)
                return
            }
            // A direct choice of a later queue row bypasses items between
            // current and target (and an AutoPlay row, even the next one,
            // becomes the new context). The in-app queue tap lands here too (as a
            // controller seek), so the notification, Auto, Wear and the app
            // all follow the one plan in [QueueTimeline.computeJumpOrder] —
            // in particular, bypassed USER_QUEUE rows are re-pinned after the
            // target rather than left behind the playhead, where
            // [QueueCoordinator.consumePlayedUserQueue] would delete them.
            QueueCoordinator.jumpToQueueItem(
                wrappedPlayer,
                mediaItemIndex,
                positionMs = positionMs,
                play = false,
            )
            // The jump plan prepares an idle player, but says nothing about
            // whether it should start: that remains the listener's intent.
            settleAfterTrackChange(wasPlaying)
        }

        override fun seekToPreviousMediaItem() {
            if (locked()) return
            onUserIntent()
            onCancelFades()
            crossfade.onSkipRequested()
            if (cast.active) {
                castPrevious()
                return
            }
            val wasPlaying = intentToPlay()
            val prevIdx = nextValidQueueIndex(wrappedPlayer, wrappedPlayer.currentMediaItemIndex - 1, forward = false)
            if (prevIdx != null && prevIdx != wrappedPlayer.currentMediaItemIndex - 1) {
                wrappedPlayer.seekTo(prevIdx, 0L)
            } else {
                wrappedPlayer.seekToPrevious()
            }
            settleAfterTrackChange(wasPlaying)
        }

        override fun seekToNextMediaItem() {
            if (locked()) return
            onUserIntent()
            onCancelFades()
            crossfade.onSkipRequested()
            val wasPlaying = intentToPlay()
            val nextIdx = nextValidQueueIndex(wrappedPlayer, wrappedPlayer.currentMediaItemIndex + 1, forward = true)
            if (nextIdx != null && nextIdx != wrappedPlayer.currentMediaItemIndex + 1) {
                wrappedPlayer.seekTo(nextIdx, 0L)
            } else {
                wrappedPlayer.seekToNextMediaItem()
            }
            settleAfterTrackChange(wasPlaying)
        }

        override fun seekToNext() {
            if (locked()) return
            onUserIntent()
            onCancelFades()
            crossfade.onSkipRequested()
            val wasPlaying = intentToPlay()
            val nextIdx = nextValidQueueIndex(wrappedPlayer, wrappedPlayer.currentMediaItemIndex + 1, forward = true)
            if (nextIdx != null && nextIdx != wrappedPlayer.currentMediaItemIndex + 1) {
                wrappedPlayer.seekTo(nextIdx, 0L)
            } else {
                wrappedPlayer.seekToNext()
            }
            settleAfterTrackChange(wasPlaying)
        }
    }

    /**
     * Handles browsing and content resolution for Android Auto and other MediaBrowser clients.
     */
    private inner class MediaLibraryCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(favoriteCommand)
                .add(boundedContextCommand)
                .add(clearBoundedContextCommand)
                .add(autoplayCommand)
                .add(shuffleCommand)
                .add(startStationCommand)
                .add(revertToOriginalCommand)
                .add(swapToVersionCommand)
                .add(beginRadioQueueCommand)
                .add(commitRadioQueueCommand)
                .add(upgradeQualityCommand)
                .add(swapVersionCommand)
                .add(queueDragCommand)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)) {
                carControllers += controller
                refreshCustomLayouts()
            }
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (carControllers.remove(controller)) refreshCustomLayouts()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_START_BOUNDED_CONTEXT -> startBoundedContext(args)
                ACTION_CLEAR_BOUNDED_CONTEXT -> clearBoundedContext()
                ACTION_TOGGLE_AUTOPLAY -> toggleAutoplayFromNotification()
                ACTION_TOGGLE_SHUFFLE -> toggleShuffleFromSession()
                ACTION_TOGGLE_REPEAT -> toggleRepeatFromSession()
                ACTION_START_STATION -> startStationFromSession()
                ACTION_REVERT_TO_ORIGINAL -> revertCurrentToOriginal()
                ACTION_SWAP_TO_VERSION -> swapCurrentToVersion(args)
                ACTION_BEGIN_RADIO_QUEUE -> beginRadioQueue()
                ACTION_COMMIT_RADIO_QUEUE -> player?.let(::saveQueueSnapshotImmediately)
                ACTION_UPGRADE_QUALITY -> upgradeQualityNow()
                ACTION_SWAP_VERSION -> {
                    val bundle = args.getBundle(EXTRA_SWAP_MEDIA_ITEM)
                    if (bundle != null) {
                        val targetSong = songFromBundle(bundle)
                        smoothSwapCurrentTrackVersion(targetSong.toMediaItem())
                    }
                }
                ACTION_QUEUE_DRAG -> {
                    if (args.getBoolean(EXTRA_QUEUE_DRAG_ACTIVE, false)) {
                        partySync?.beginQueueDrag()
                    } else {
                        partySync?.endQueueDrag()
                    }
                }
                // A widget or watch drawn before the track changed can still
                // send this for one the player offers no Like on.
                ACTION_TOGGLE_FAVORITE -> session.player.currentMediaItem
                    ?.takeIf(::canLike)
                    ?.mediaId
                    ?.let { toggleFavoriteFromNotification(it) }
                else -> return Futures.immediateFuture(
                    SessionResult(SessionError.ERROR_NOT_SUPPORTED),
                )
            }
            // The actual YouTube rating is asynchronous. The command itself has been accepted;
            // the notification is refreshed when the network write completes.
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val isRecent = params?.isRecent == true ||
                params?.extras?.getBoolean("android.service.media.extra.RECENT") == true ||
                params?.extras?.getBoolean("androidx.media.MediaBrowserCompat.EXTRA_RECENT") == true

            val rootId = if (isRecent) MEDIA_RECENTS_ID else MEDIA_ROOT_ID
            val rootExtras = buildContentStyleBundle(
                CONTENT_STYLE_GRID_ITEM_HINT_VALUE,
                CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
            )
            val rootItem = MediaItem.Builder()
                .setMediaId(rootId)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(getString(R.string.app_name))
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setFolderType(MediaMetadata.FOLDER_TYPE_MIXED)
                        .setExtras(rootExtras)
                        .build(),
                )
                .build()
            val rootParams = LibraryParams.Builder()
                .setExtras(rootExtras)
                .build()
            scope.launch(Dispatchers.IO) {
                // Offline Mode is a promise about data, and a car connecting is
                // not a reason to break it.
                if (AppSettings.isOffline) return@launch
                try {
                    cachedHomeFeed()
                } catch (_: Exception) {}
            }

            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.IO) {
            val isGridFolder = parentId == MEDIA_ROOT_ID || parentId == MEDIA_PLAYLISTS_ID
            val items: List<MediaItem> = when (parentId) {
                MEDIA_ROOT_ID -> listOf(
                    createFolderItem(MEDIA_QUICK_PICKS_ID, getString(R.string.auto_quick_picks), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS),
                    createFolderItem(MEDIA_RECENTS_ID, getString(R.string.auto_recents), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS),
                    createFolderItem(MEDIA_PLAYLISTS_ID, getString(R.string.playlists), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS, isGrid = true),
                    createFolderItem(MEDIA_LIKED_ID, getString(R.string.auto_liked), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS),
                    createFolderItem(MEDIA_MORE_ID, getString(R.string.more), folderType = MediaMetadata.FOLDER_TYPE_MIXED),
                )
                MEDIA_MORE_ID -> listOf(
                    createFolderItem(MEDIA_DOWNLOADS_ID, getString(R.string.downloads), folderType = MediaMetadata.FOLDER_TYPE_MIXED),
                    createFolderItem(MEDIA_LOCAL_MUSIC_ID, getString(R.string.local_music), folderType = MediaMetadata.FOLDER_TYPE_MIXED),
                )
                MEDIA_RECENTS_ID -> {
                    val snapshot = snapshotRecents()
                    val songs = if (snapshot.isNotEmpty()) {
                        if (!isRecentsFresh()) {
                            refreshFolderInBackground(session, browser, parentId, params) {
                                cachedRecentsSongs().size
                            }
                        }
                        snapshot
                    } else {
                        cachedRecentsSongs()
                    }
                    songs.forEach { songCache[it.videoId] = it }
                    if (songs.isNotEmpty()) songs.map { it.toMediaItem() } else listOf(
                        createInfoItem(
                            "msg:empty_recents",
                            getString(R.string.auto_empty_recents_title),
                            getString(R.string.auto_empty_recents_subtitle),
                        ),
                    )
                }
                MEDIA_QUICK_PICKS_ID -> {
                    val snapshot = snapshotQuickPicks()
                    val songs = if (snapshot.isNotEmpty()) {
                        if (!isQuickPicksFresh()) {
                            refreshFolderInBackground(session, browser, parentId, params) {
                                cachedQuickPicksSongs().size
                            }
                        }
                        snapshot
                    } else {
                        cachedQuickPicksSongs().ifEmpty {
                            snapshotHome()?.shelves?.flatMap { it.items }
                                ?.mapNotNull { it.toSongOrNull() }
                                ?.distinctBy { it.videoId }
                                .orEmpty()
                        }
                    }
                    songs.forEach { songCache[it.videoId] = it }
                    if (songs.isNotEmpty()) songs.map { it.toMediaItem() } else listOf(
                        createInfoItem(
                            "msg:empty_quick_picks",
                            getString(R.string.auto_empty_quick_picks_title),
                            getString(R.string.auto_empty_quick_picks_subtitle),
                        ),
                    )
                }
                MEDIA_LIKED_ID -> {
                    if (com.music.bitchord.data.innertube.Innertube.cookie == null) {
                        listOf(createLoginPromptItem())
                    } else {
                        val snapshot = snapshotLiked()
                        val songs = if (snapshot.isNotEmpty()) {
                            if (!isLikedFresh()) {
                                refreshFolderInBackground(session, browser, parentId, params) {
                                    cachedLikedSongs().size
                                }
                            }
                            snapshot
                        } else {
                            cachedLikedSongs()
                        }
                        songs.forEach { songCache[it.videoId] = it }
                        if (songs.isNotEmpty()) {
                            songs.map { it.toMediaItem() }
                        } else {
                            listOf(
                                createInfoItem(
                                    "msg:empty_liked",
                                    getString(R.string.auto_empty_liked_title),
                                    getString(R.string.auto_empty_liked_subtitle),
                                ),
                            )
                        }
                    }
                }
                MEDIA_DOWNLOADS_ID -> {
                    val downloaded = Downloads.getDownloadedSongs(this@PlaybackService)
                    downloaded.forEach { songCache[it.videoId] = it }
                    if (downloaded.isNotEmpty()) downloaded.map { it.toMediaItem() } else listOf(
                        createInfoItem(
                            "msg:empty_downloads",
                            getString(R.string.auto_empty_offline_title),
                            getString(R.string.auto_empty_offline_subtitle),
                        ),
                    )
                }
                MEDIA_PLAYLISTS_ID -> {
                    if (com.music.bitchord.data.innertube.Innertube.cookie == null) {
                        listOf(createLoginPromptItem())
                    } else {
                        val snapshot = snapshotPlaylistCards()
                        val playlists = if (snapshot.isNotEmpty()) {
                            if (!isPlaylistsFresh()) {
                                refreshFolderInBackground(session, browser, parentId, params) {
                                    cachedPlaylistCards().size
                                }
                            }
                            snapshot
                        } else {
                            cachedPlaylistCards()
                        }
                        if (playlists.isNotEmpty()) playlists.map(::shelfToGridPlaylistItem) else listOf(
                            createInfoItem(
                                "msg:empty_playlists",
                                getString(R.string.auto_empty_playlists_title),
                                getString(R.string.auto_empty_playlists_subtitle),
                            ),
                        )
                    }
                }
                MEDIA_LOCAL_MUSIC_ID -> {
                    val local = LocalMediaRepository.getLocalMusic(this@PlaybackService)
                    local.forEach { songCache[it.videoId] = it }
                    if (local.isNotEmpty()) local.map { it.toMediaItem() } else listOf(
                        createInfoItem(
                            "msg:empty_local",
                            getString(R.string.auto_empty_offline_title),
                            getString(R.string.auto_empty_offline_subtitle),
                        ),
                    )
                }
                else -> {
                    when {
                        parentId.startsWith("playlist:") -> {
                            val playlistId = parentId.removePrefix("playlist:")
                            val songs = try {
                                withTimeoutOrNull(2500L) {
                                    YtMusicRepository.browseSongs("VL$playlistId").getOrNull()?.songs
                                        ?: YtMusicRepository.browseSongs(playlistId).getOrNull()?.songs
                                } ?: emptyList()
                            } catch (_: Exception) {
                                emptyList()
                            }
                            songs.forEach { songCache[it.videoId] = it }
                            songs.map { it.toMediaItem() }
                        }
                        parentId.startsWith("browse:") -> {
                            val browseId = parentId.removePrefix("browse:")
                            val songs = try {
                                withTimeoutOrNull(2500L) {
                                    YtMusicRepository.browseSongs(browseId).getOrNull()?.songs
                                } ?: emptyList()
                            } catch (_: Exception) {
                                emptyList()
                            }
                            songs.forEach { songCache[it.videoId] = it }
                            songs.map { it.toMediaItem() }
                        }
                        else -> {
                            val cachedSong = songCache[parentId]
                            if (cachedSong != null) {
                                listOf(cachedSong.toMediaItem())
                            } else {
                                emptyList()
                            }
                        }
                    }
                }
            }
            val returnParams = LibraryParams.Builder().setExtras(
                buildContentStyleBundle(
                    if (isGridFolder) CONTENT_STYLE_GRID_ITEM_HINT_VALUE else CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
                    CONTENT_STYLE_LIST_ITEM_HINT_VALUE,
                ),
            ).build()
            LibraryResult.ofItemList(ImmutableList.copyOf(paginate(items, page, pageSize)), returnParams)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future(Dispatchers.IO) {
            val item = when (mediaId) {
                MEDIA_ROOT_ID -> MediaItem.Builder()
                    .setMediaId(MEDIA_ROOT_ID)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(getString(R.string.app_name))
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .setFolderType(MediaMetadata.FOLDER_TYPE_MIXED)
                            .build(),
                    ).build()
                MEDIA_RECENTS_ID -> createFolderItem(MEDIA_RECENTS_ID, getString(R.string.auto_recents), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS)
                MEDIA_QUICK_PICKS_ID -> createFolderItem(MEDIA_QUICK_PICKS_ID, getString(R.string.auto_quick_picks), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS)
                MEDIA_PLAYLISTS_ID -> createFolderItem(MEDIA_PLAYLISTS_ID, getString(R.string.playlists), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS, isGrid = true)
                MEDIA_MORE_ID -> createFolderItem(MEDIA_MORE_ID, getString(R.string.more), folderType = MediaMetadata.FOLDER_TYPE_MIXED)
                MEDIA_LIKED_ID -> createFolderItem(MEDIA_LIKED_ID, getString(R.string.auto_liked), folderType = MediaMetadata.FOLDER_TYPE_PLAYLISTS)
                MEDIA_DOWNLOADS_ID -> createFolderItem(MEDIA_DOWNLOADS_ID, getString(R.string.downloads))
                MEDIA_LOCAL_MUSIC_ID -> createFolderItem(MEDIA_LOCAL_MUSIC_ID, getString(R.string.local_music))
                "msg:login_required" -> createLoginPromptItem()
                else -> {
                    if (mediaId.startsWith("msg:")) {
                        createInfoItem(
                            mediaId,
                            getString(R.string.auto_unavailable_title),
                            getString(R.string.auto_unavailable_subtitle),
                        )
                    } else {
                        val cached = songCache[mediaId]
                        if (cached != null) {
                            cached.toMediaItem()
                        } else if (mediaId.startsWith("playlist:") || mediaId.startsWith("browse:")) {
                            createGridPlaylistItem(
                                mediaId = mediaId,
                                title = if (mediaId.contains("MPREb_")) "Album" else getString(R.string.playlists),
                                folderType = if (mediaId.contains("MPREb_")) MediaMetadata.FOLDER_TYPE_ALBUMS else MediaMetadata.FOLDER_TYPE_PLAYLISTS,
                            )
                        } else {
                            createInfoItem(
                                "msg:unavailable|$mediaId",
                                getString(R.string.auto_unavailable_title),
                                getString(R.string.auto_unavailable_subtitle),
                            )
                        }
                    }
                }
            }
            LibraryResult.ofItem(item, null)
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            // Player reads on Main (scope dispatcher); the IO
            // future crashed resumption with wrong-thread access.
            val activePlayer = player
            if (activePlayer != null && activePlayer.mediaItemCount > 0) {
                val currentItems = (0 until activePlayer.mediaItemCount).map { activePlayer.getMediaItemAt(it) }
                val startIndex = activePlayer.currentMediaItemIndex.coerceIn(0, currentItems.size - 1)
                val startPositionMs = activePlayer.currentPosition.coerceAtLeast(0L)
                return@future MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(currentItems),
                    startIndex,
                    startPositionMs,
                )
            }

            // 2. Fallback to local downloaded songs (offline-ready)
            val downloaded = withContext(Dispatchers.IO) {
                Downloads.getDownloadedSongs(this@PlaybackService)
            }
            if (downloaded.isNotEmpty()) {
                val items = downloaded.map { it.toMediaItem() }
                return@future MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(items),
                    0,
                    0L,
                )
            }

            // 3. Fallback to device local music
            val localSongs = withContext(Dispatchers.IO) {
                LocalMediaRepository.getLocalMusic(this@PlaybackService)
            }
            if (localSongs.isNotEmpty()) {
                val items = localSongs.map { it.toMediaItem() }
                return@future MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(items),
                    0,
                    0L,
                )
            }

            // 5. Fallback to Quick Picks / Home shelves
            val fallbackSongs = try {
                withTimeoutOrNull(2500L) {
                    val home = YtMusicRepository.home().getOrNull()
                    home?.shelves?.flatMap { shelf ->
                        shelf.items.mapNotNull { it.toMediaItemOrNull() }
                    }?.distinctBy { it.mediaId }
                } ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }

            if (fallbackSongs.isNotEmpty()) {
                return@future MediaSession.MediaItemsWithStartPosition(
                    ImmutableList.copyOf(fallbackSongs),
                    0,
                    0L,
                )
            }

            // Return empty instead of throwing an unhandled exception to prevent crash
            MediaSession.MediaItemsWithStartPosition(
                ImmutableList.of(),
                0,
                0L,
            )
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future(Dispatchers.IO) {
            val (songs, browses) = searchAll(query)
            storeSearchResults(query, songs, browses)
            session.notifySearchResultChanged(browser, query, songs.size + browses.size, params)
            LibraryResult.ofVoid(params)
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future(Dispatchers.IO) {
            val cachedSongs = searchResults[query]
            val cachedBrowses = searchBrowseResults[query]
            val (songs, browses) = if (cachedSongs != null || cachedBrowses != null) {
                cachedSongs.orEmpty() to cachedBrowses.orEmpty()
            } else {
                searchAll(query).also { storeSearchResults(query, it.first, it.second) }
            }
            songs.forEach { songCache[it.videoId] = it }
            val items = songs.map { it.toMediaItem() } + browses.map(::browseItemToGridItem)
            LibraryResult.ofItemList(ImmutableList.copyOf(paginate(items, page, pageSize)), params)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future(Dispatchers.IO) {
            val resolved = resolveMediaItems(mediaItems)
            val validIndex = startIndex.coerceIn(0, (resolved.size - 1).coerceAtLeast(0))
            MediaSession.MediaItemsWithStartPosition(
                ImmutableList.copyOf(resolved),
                validIndex,
                startPositionMs.coerceAtLeast(0L),
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = scope.future(Dispatchers.IO) {
            resolveMediaItems(mediaItems)
        }

        private suspend fun resolveMediaItems(mediaItems: List<MediaItem>): List<MediaItem> {
            val resolved = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                val id = item.mediaId
                val searchQuery = item.requestMetadata.searchQuery
                // Single lookup up front: a containsKey-then-get pair races
                // eviction and force-unwrapping the second get can crash.
                val cachedSong = songCache[id]
                when {
                    !searchQuery.isNullOrBlank() -> {
                        val cached = searchResults[searchQuery]
                        val songs = if (!cached.isNullOrEmpty()) {
                            cached
                        } else {
                            try {
                                withTimeoutOrNull(3000L) {
                                    YtMusicRepository.search(searchQuery, SearchFilter.SONGS).getOrNull()
                                        ?.mapNotNull { if (it is SearchResult.Track) it.song else null }
                                } ?: emptyList()
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                        songs.forEach { songCache[it.videoId] = it }
                        if (songs.isNotEmpty()) {
                            resolved.addAll(songs.map { it.toMediaItem() })
                        }
                    }
                    id.startsWith("playlist:") -> {
                        val playlistId = id.removePrefix("playlist:")
                        val songs = try {
                            withTimeoutOrNull(3000L) {
                                YtMusicRepository.browseSongs("VL$playlistId").getOrNull()?.songs
                                    ?: YtMusicRepository.browseSongs(playlistId).getOrNull()?.songs
                            } ?: emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                        songs.forEach { songCache[it.videoId] = it }
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id.startsWith("browse:") -> {
                        val browseId = id.removePrefix("browse:")
                        val songs = try {
                            withTimeoutOrNull(3000L) {
                                YtMusicRepository.browseSongs(browseId).getOrNull()?.songs
                            } ?: emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                        songs.forEach { songCache[it.videoId] = it }
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_ROOT_ID || id == MEDIA_RECENTS_ID -> {
                        val songs = cachedRecentsSongs()
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_QUICK_PICKS_ID -> {
                        val songs = cachedQuickPicksSongs()
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_LIKED_ID -> {
                        val songs = cachedLikedSongs()
                        if (songs.isNotEmpty()) {
                            resolved.addAll(songs.map { it.toMediaItem() })
                        }
                    }
                    id == MEDIA_DOWNLOADS_ID -> {
                        val downloaded = Downloads.getDownloadedSongs(this@PlaybackService)
                        downloaded.forEach { songCache[it.videoId] = it }
                        resolved.addAll(downloaded.map { it.toMediaItem() })
                    }
                    id == MEDIA_PLAYLISTS_ID -> {
                        val songs = try {
                            withTimeoutOrNull(2500L) {
                                val playlists = YtMusicRepository.userPlaylists().getOrNull() ?: emptyList()
                                val first = playlists.firstOrNull()
                                if (first != null) {
                                    YtMusicRepository.browseSongs("VL${first.playlistId}").getOrNull()?.songs
                                        ?: YtMusicRepository.browseSongs(first.playlistId).getOrNull()?.songs
                                } else null
                            } ?: emptyList()
                        } catch (_: Exception) {
                            emptyList()
                        }
                        songs.forEach { songCache[it.videoId] = it }
                        resolved.addAll(songs.map { it.toMediaItem() })
                    }
                    id == MEDIA_LOCAL_MUSIC_ID -> {
                        val local = LocalMediaRepository.getLocalMusic(this@PlaybackService)
                        local.forEach { songCache[it.videoId] = it }
                        resolved.addAll(local.map { it.toMediaItem() })
                    }
                    cachedSong != null -> {
                        resolved.add(cachedSong.toMediaItem())
                    }
                    item.localConfiguration != null -> {
                        resolved.add(item)
                    }
                    item.requestMetadata.mediaUri != null -> {
                        val uri = item.requestMetadata.mediaUri!!
                        val videoId = uri.getQueryParameter("v") ?: uri.lastPathSegment.orEmpty()
                        if (videoId.isNotEmpty() && !videoId.startsWith("http")) {
                            val cached = songCache[videoId]
                            if (cached != null) {
                                resolved.add(cached.toMediaItem())
                            } else {
                                resolved.add(Song(videoId = videoId, title = item.mediaMetadata.title?.toString() ?: "Track", artist = item.mediaMetadata.artist?.toString() ?: "Artist", thumbnailUrl = null).toMediaItem())
                            }
                        } else {
                            resolved.add(item.buildUpon().setUri(uri).build())
                        }
                    }
                    else -> {
                        val cached = songCache[id]
                        if (cached != null) {
                            resolved.add(cached.toMediaItem())
                        } else {
                            val song = item.toSong()
                            resolved.add(song.toMediaItem())
                        }
                    }
                }
            }
            return if (resolved.isEmpty()) mediaItems else resolved
        }
    }

    private fun buildContentStyleBundle(browsableHint: Int, playableHint: Int): Bundle =
        Bundle().apply {
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT, playableHint)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX, playableHint)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY, browsableHint)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY, playableHint)
            putInt("android.media.extras.CONTENT_STYLE_BROWSABLE_HINT", browsableHint)
            putInt("android.media.extras.CONTENT_STYLE_PLAYABLE_HINT", playableHint)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", browsableHint)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", playableHint)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED, true)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED_AX, true)
        }

    private fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (page < 0 || pageSize <= 0 || items.isEmpty()) return emptyList()
        val safePageSize = pageSize.coerceAtMost(MAX_AUTO_PAGE_SIZE)
        val fromLong = page.toLong() * safePageSize.toLong()
        if (fromLong >= items.size.toLong()) return emptyList()
        val from = fromLong.toInt()
        val to = (fromLong + safePageSize).coerceAtMost(items.size.toLong()).toInt()
        return items.subList(from, to)
    }

    private fun createGridPlaylistItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        artworkUrl: String? = null,
        folderType: Int = MediaMetadata.FOLDER_TYPE_PLAYLISTS,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setArtworkUri(artworkUrl?.artworkAt(NOTIFICATION_ART_PX)?.let(Uri::parse))
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setFolderType(folderType)
                .setExtras(buildContentStyleBundle(CONTENT_STYLE_GRID_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                .build(),
        )
        .build()

    private fun shelfToGridPlaylistItem(playlist: ShelfItem): MediaItem {
        val browseId = playlist.browseId ?: "VL${playlist.videoId}"
        val mediaId = if (browseId.startsWith("VL")) "playlist:${browseId.removePrefix("VL")}" else "browse:$browseId"
        return createGridPlaylistItem(
            mediaId = mediaId,
            title = playlist.title,
            subtitle = playlist.subtitle,
            artworkUrl = playlist.thumbnailUrl,
        )
    }

    private suspend fun searchAll(query: String): Pair<List<Song>, List<BrowseItem>> {
        val safeQuery = query.trim().take(MAX_AUTO_SEARCH_QUERY_CHARS)
        if (safeQuery.isEmpty()) return emptyList<Song>() to emptyList()
        // The car asks the same question the phone does, so Offline Mode answers
        // it the same way: off this device, with no request to make. Albums and
        // artists are YouTube's shapes; what is on disk is all tracks.
        if (AppSettings.isOffline) return offlineSearchSongs(safeQuery) to emptyList()
        val results = try {
            withTimeoutOrNull(3_500L) {
                YtMusicRepository.search(safeQuery, SearchFilter.ALL).getOrNull()
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val songs = results.mapNotNull {
            when (it) {
                is SearchResult.Track -> it.song
                is SearchResult.TopTrack -> it.song
                else -> null
            }
        }.distinctBy { it.videoId }
        val browses = results.mapNotNull { (it as? SearchResult.Browse)?.item }
            .distinctBy { it.browseId }
        return songs to browses
    }

    /**
     * The tracks this device can play without a network, narrowed by [query]
     * with the same match the on-device folders use. Downloads lead because a
     * download is a file this app put there on purpose, and the cache is what a
     * stream left behind — MediaStore's own library sits between them.
     */
    private suspend fun offlineSearchSongs(query: String): List<Song> {
        val downloaded = runCatching { Downloads.getDownloadedSongs(this) }.getOrDefault(emptyList())
        val local = if (LocalMediaRepository.hasStoragePermission(this)) {
            runCatching { LocalMediaRepository.getLocalMusic(this) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val cached = runCatching { AudioCache.cachedSongs().map { it.song } }.getOrDefault(emptyList())
        return (downloaded + local + cached)
            .filter { it.matchesSearch(query) }
            .distinctBy { it.videoId }
    }

    private fun storeSearchResults(query: String, songs: List<Song>, browses: List<BrowseItem>) {
        while (searchResults.size >= MAX_AUTO_SEARCH_CACHE_ENTRIES) {
            val key = searchResults.keys.firstOrNull() ?: break
            searchResults.remove(key)
            searchBrowseResults.remove(key)
        }
        searchResults[query] = songs
        searchBrowseResults[query] = browses
        songs.forEach { songCache[it.videoId] = it }
    }

    private fun browseItemToGridItem(item: BrowseItem): MediaItem = createGridPlaylistItem(
        mediaId = "browse:${item.browseId}",
        title = item.title,
        subtitle = item.subtitle,
        artworkUrl = item.thumbnailUrl,
        folderType = if (item.browseId.startsWith("MPREb_")) MediaMetadata.FOLDER_TYPE_ALBUMS else MediaMetadata.FOLDER_TYPE_PLAYLISTS,
    )

    private fun createFolderItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        folderType: Int = MediaMetadata.FOLDER_TYPE_MIXED,
        isGrid: Boolean = false,
    ): MediaItem {
        val style = if (isGrid) CONTENT_STYLE_GRID_ITEM_HINT_VALUE else CONTENT_STYLE_LIST_ITEM_HINT_VALUE
        val extras = buildContentStyleBundle(style, CONTENT_STYLE_LIST_ITEM_HINT_VALUE)
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setFolderType(if (isGrid && folderType == MediaMetadata.FOLDER_TYPE_MIXED) MediaMetadata.FOLDER_TYPE_ALBUMS else folderType)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private fun MediaItem.withGridStyle(): MediaItem {
        val currentExtras = mediaMetadata.extras ?: Bundle()
        val newExtras = Bundle(currentExtras).apply {
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt(EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY, CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt("android.media.extras.CONTENT_STYLE_BROWSABLE_HINT", CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt("android.media.extras.CONTENT_STYLE_PLAYABLE_HINT", CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", CONTENT_STYLE_GRID_ITEM_HINT_VALUE)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED, true)
            putBoolean(EXTRA_CONTENT_STYLE_SUPPORTED_AX, true)
        }
        return buildUpon()
            .setMediaMetadata(
                mediaMetadata.buildUpon()
                    .setIsBrowsable(true)
                    .setIsPlayable(true)
                    .setFolderType(MediaMetadata.FOLDER_TYPE_ALBUMS)
                    .setExtras(newExtras)
                    .build(),
            )
            .build()
    }

    private fun ShelfItem.toMediaItemOrNull(): MediaItem? {
        val vid = videoId
        if (vid != null) {
            val song = Song(
                videoId = vid,
                title = title,
                artist = InnertubeParser.artistFromSubtitle(subtitle),
                thumbnailUrl = thumbnailUrl,
            )
            songCache[vid] = song
            return song.toMediaItem()
        }
        val bid = browseId
        if (bid != null) {
            return MediaItem.Builder()
                .setMediaId("browse:$bid")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .setArtworkUri(thumbnailUrl.artworkAt(NOTIFICATION_ART_PX)?.let { Uri.parse(it) })
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setFolderType(MediaMetadata.FOLDER_TYPE_ALBUMS)
                        .build(),
                )
                .build()
        }
        return null
    }

    private fun ShelfItem.toSongOrNull(): Song? {
        val id = videoId ?: return null
        return Song(
            videoId = id,
            title = title,
            artist = InnertubeParser.artistFromSubtitle(subtitle),
            thumbnailUrl = thumbnailUrl,
        )
    }

    private fun createLoginPromptItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId("msg:login_required")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(getString(R.string.auto_login_title))
                    .setSubtitle(getString(R.string.auto_login_subtitle))
                    .setIsBrowsable(false)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()

    private fun createInfoItem(mediaId: String, title: String, subtitle: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(false)
                    .setIsPlayable(false)
                    .setExtras(buildContentStyleBundle(CONTENT_STYLE_LIST_ITEM_HINT_VALUE, CONTENT_STYLE_LIST_ITEM_HINT_VALUE))
                    .build(),
            )
            .build()

    companion object {
        @Volatile
        var isServiceRunning: Boolean = false
            internal set
        @Volatile
        var activeExoPlayer: ExoPlayer? = null
            internal set
        @Volatile
        internal var currentService: PlaybackService? = null

        val playbackSpeedFlow = MutableStateFlow(1.0f)
        val playbackPitchFlow = MutableStateFlow(1.0f)
        val artworkVersionFlow = com.music.bitchord.ui.components.LocalArtworkCache.artworkVersionFlow

        fun setPlaybackParameters(speed: Float = 1.0f, pitch: Float = 1.0f) {
            playbackSpeedFlow.value = 1.0f
            playbackPitchFlow.value = 1.0f
            AppSettings.setPlaybackSpeed(1.0f)
            val params = PlaybackParameters(1.0f, 1.0f)
            val mainPlayer = activeExoPlayer ?: com.music.bitchord.ui.player.AndroidPlayerHost.activeController
            mainPlayer?.playbackParameters = params
            currentService?.let { s ->
                s.player?.playbackParameters = params
                s.spare?.playbackParameters = params
                s.crossfade?.applyPlaybackSpeed(1.0f)
            }
        }

        private const val PAUSE_FADE_STEPS = 6
        private const val PAUSE_FADE_STEP_MS = 10L
        private const val PAUSE_DRAIN_DELAY_MS = 40L
        /** Pause fade-out length, in-chain; plus drain before committing the pause. */
        private const val PAUSE_FADE_MS = 240L
        private const val PAUSE_DRAIN_MS = 120L
        private const val RESUME_FADE_MS = 100L
        private const val COLD_RESUME_FADE_MS = 90L
        /** Anti-click ramp before a focus pause drops playWhenReady. */
        private const val FOCUS_PAUSE_RAMP_MS = 120L
        /** Duck halves: trim (blend-safe) x volume (single-player). */
        private const val DUCK_TRIM_FACTOR = 0.5f
        private const val DUCK_VOLUME_FACTOR = 0.4f
        private const val DUCK_REASSERT_MS = 200L
        private const val WIDGET_SEEK_STEP_MS = 10_000L

        fun isEffectivelyPlayingForWidget(): Boolean {
            val s = currentService ?: return false
            if (s.isFadingOutToPause) return false
            val p = s.mediaSession?.player ?: s.player ?: return false
            return p.playWhenReady && p.playbackState != Player.STATE_ENDED &&
                (p.playbackState != Player.STATE_IDLE || p.playerError == null)
        }

        /**
         * Whether a Recents swipe-away stops playback. The setting alone
         * decides: ON stops even while a track is playing (that is the
         * case the label promises), OFF keeps the service alive.
         * [hasActivePlayback] is accepted so call sites state it
         * explicitly and tests pin that it never vetoes the setting.
         */
        fun shouldStopOnTaskRemoved(
            stopOnTaskRemoved: Boolean,
            hasActivePlayback: Boolean,
        ): Boolean = stopOnTaskRemoved

        fun handleWidgetTransport(action: String): Boolean {
            val s = currentService ?: return false
            val sessionPlayer = s.mediaSession?.player ?: return false
            if (sessionPlayer.mediaItemCount == 0) return false
            when (action) {
                com.music.bitchord.widget.MediaWidgetActions.ACTION_TOGGLE -> {
                    if (s.isFadingOutToPause) {
                        if (sessionPlayer.playbackState == Player.STATE_IDLE) sessionPlayer.prepare()
                        sessionPlayer.play()
                    } else if (sessionPlayer.playWhenReady) {
                        sessionPlayer.pause()
                    } else {
                        if (sessionPlayer.playbackState == Player.STATE_ENDED) sessionPlayer.seekTo(0L)
                        if (sessionPlayer.playbackState == Player.STATE_IDLE) sessionPlayer.prepare()
                        sessionPlayer.play()
                    }
                    return true
                }
                com.music.bitchord.widget.MediaWidgetActions.ACTION_NEXT -> {
                    sessionPlayer.seekToNextMediaItem()
                    if (sessionPlayer.playbackState == Player.STATE_IDLE) sessionPlayer.prepare()
                    return true
                }
                com.music.bitchord.widget.MediaWidgetActions.ACTION_PREVIOUS -> {
                    sessionPlayer.seekToPreviousMediaItem()
                    if (sessionPlayer.playbackState == Player.STATE_IDLE) sessionPlayer.prepare()
                    return true
                }
                com.music.bitchord.widget.MediaWidgetActions.ACTION_WIDGET_SEEK_BACK_10S -> {
                    val target = (sessionPlayer.currentPosition - WIDGET_SEEK_STEP_MS).coerceAtLeast(0L)
                    sessionPlayer.seekTo(target)
                    s.publishWidgetState()
                    return true
                }
                com.music.bitchord.widget.MediaWidgetActions.ACTION_WIDGET_SEEK_FORWARD_10S -> {
                    val dur = sessionPlayer.duration
                    val raw = sessionPlayer.currentPosition + WIDGET_SEEK_STEP_MS
                    val target = if (dur > 0L) raw.coerceAtMost(dur) else raw
                    sessionPlayer.seekTo(target)
                    s.publishWidgetState()
                    return true
                }
                else -> return false
            }
        }

        fun play() {
            (currentService?.mediaSession?.player ?: activeExoPlayer ?: com.music.bitchord.ui.player.AndroidPlayerHost.activeController)?.play()
        }

        fun pause() {
            (currentService?.mediaSession?.player ?: activeExoPlayer ?: com.music.bitchord.ui.player.AndroidPlayerHost.activeController)?.pause()
        }

        fun togglePlayPause() {
            val s = currentService
            val mp = s?.mediaSession?.player ?: activeExoPlayer ?: com.music.bitchord.ui.player.AndroidPlayerHost.activeController
            if (mp != null) {
                if (s?.isFadingOutToPause == true) {
                    mp.play()
                } else if (mp.isPlaying) {
                    mp.pause()
                } else {
                    mp.play()
                }
            }
        }

        fun seekTo(positionMs: Long) {
            (activeExoPlayer ?: com.music.bitchord.ui.player.AndroidPlayerHost.activeController)?.seekTo(positionMs)
        }

        fun currentPosition(): Long {
            return (activeExoPlayer ?: com.music.bitchord.ui.player.AndroidPlayerHost.activeController)?.currentPosition ?: 0L
        }
        const val MEDIA_ROOT_ID = "root"
        const val MEDIA_RECENTS_ID = "recents"
        const val MEDIA_QUICK_PICKS_ID = "quick_picks"
        const val MEDIA_PLAYLISTS_ID = "playlists"
        const val MEDIA_MORE_ID = "more"
        const val MEDIA_LIKED_ID = "liked"
        /** See [scheduleForeignCachePurge]: comfortably past the longest crossfade. */
        const val FOREIGN_CACHE_PURGE_DELAY_MS = 30_000L
        /** How many upcoming tracks [scheduleForeignCachePurge] leaves alone for read-ahead and Automix. */
        const val FOREIGN_CACHE_KEEP_AHEAD = 3
        const val MEDIA_DOWNLOADS_ID = "downloads"
        const val MEDIA_LOCAL_MUSIC_ID = "local_music"
        const val MAX_AUTO_PAGE_SIZE = 50
        const val MAX_AUTO_SEARCH_QUERY_CHARS = 200
        const val MAX_AUTO_SEARCH_CACHE_ENTRIES = 20

        val ROOT_CHILDREN: List<String> = listOf(
            MEDIA_QUICK_PICKS_ID,
            MEDIA_RECENTS_ID,
            MEDIA_PLAYLISTS_ID,
            MEDIA_LIKED_ID,
            MEDIA_MORE_ID,
        )

        // Android Auto Content Style Hints
        const val EXTRA_CONTENT_STYLE_SUPPORTED = "android.media.browse.extra.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_CONTENT_STYLE_SUPPORTED_AX = "androidx.media.contentstyle.CONTENT_STYLE_SUPPORTED"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.extra.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.extra.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT_AX = "androidx.media.contentstyle.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT_AX = "androidx.media.contentstyle.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_CONTENT_STYLE_BROWSABLE_HINT_LEGACY = "androidx.media.utils.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE_HINT_LEGACY = "androidx.media.utils.CONTENT_STYLE_PLAYABLE_HINT"
        const val CONTENT_STYLE_LIST_ITEM_HINT_VALUE = 1
        const val CONTENT_STYLE_GRID_ITEM_HINT_VALUE = 4
        /**
         * Shared by both players. Identical on purpose: they take turns being
         * the session, and a difference here would be an audible change of
         * routing at the handoff.
         */
        val AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        /** Length of a FLAC STREAMINFO block, which the format fixes at 34 bytes. */
        const val STREAM_INFO_BYTES = 34

        const val CHANNEL_ID = "umtify_playback"
        const val SESSION_ID = "UMtifyPlayback"

        /** How often played-seconds are sampled off the player. */
        const val PROGRESS_SAMPLE_MS = 15_000L

        /**
         * ExoPlayer wake mode for the URI schemes currently loaded across
         * both players. NETWORK only when something remote is in play;
         * local/downloaded/cached-file playback stays LOCAL so no Wi-Fi
         * lock is held. Unknown/empty is LOCAL — the mode is re-evaluated
         * on every track change, before the new track is audible.
         */
        internal fun wakeModeFor(schemes: Collection<String?>): Int =
            if (schemes.any { it != null && it !in LOCAL_SCHEMES }) {
                C.WAKE_MODE_NETWORK
            } else {
                C.WAKE_MODE_LOCAL
            }

        private val LOCAL_SCHEMES = setOf("file", "content", "android.resource")

        /**
         * How often the progress sampler republishes the widget, which is what
         * moves the widgets' seek bars. Slower than the sample itself: see the
         * comment at the call site.
         */
        const val WIDGET_PROGRESS_MS = 15_000L

        /** Safe normalization gain bounds: never boost above +2 dB. */
        const val MIN_LOUDNESS_GAIN_MB = -1500
        const val MAX_LOUDNESS_GAIN_MB = 200

        /** How long [scheduleLoudnessRetry] waits for a still-resolving figure. */
        const val LOUDNESS_RETRY_MS = 6_000L

        /**
         * How long a Discord teardown may spend clearing the presence before the
         * socket is closed out from under it.
         *
         * Closing the gateway ends the session, which clears the card on
         * Discord's side anyway — the explicit clear only makes it immediate. So
         * this is a bound on politeness, not on correctness, and it is short
         * because whatever is tearing down is waiting on it.
         */
        const val DISCORD_TEARDOWN_TIMEOUT_MS = 3_000L

        /** Upper bound per range; [PlayerClient.rangeBytesFor] narrows it per client. */
        const val STREAM_CHUNK_BYTES = 1L * 1024 * 1024

        /** Shortest gap "skip silence" is allowed to touch. */
        const val MIN_SILENCE_US = 1_000_000L

        /** Past any song, so the byte ceiling is what stops loading. */
        const val FAR_BUFFER_MS = 15 * 60 * 1000

        /**
         * Ceiling for the per-player buffer; the actual target is
         * heap-derived (HeapBudget) so two players plus artwork
         * caches cannot claim most of a 256MB heap.
         */
        const val FAR_BUFFER_BYTES = 32 * 1024 * 1024

        /**
         * A short nudge backwards, and no more: this shares the byte ceiling
         * above with the read-ahead it would otherwise starve. Halved from
         * 30s to 15s: the back buffer is retained decoded/queued audio on
         * both players, and 15s still covers a seek-back nudge (anything
         * further is a disk read from the cache anyway) at half the
         * resident memory under background pressure.
         */
        const val BACK_BUFFER_MS = 15 * 1000

        /** Newest session songs kept for dont-repeat-suggestions. */
        const val MAX_SESSION_SONG_HISTORY = 500

        /** Enough to cover the decoder's own latency, not seconds of dead air. */
        const val START_PLAYBACK_MS = 500

        /** More room after a stall than at the start — see the load control. */
        const val RESUME_PLAYBACK_MS = 2_000

        /**
         * Outer cap on stream resolution. Individual client calls and probes
         * have their own timeouts, but iterating all seven plus the NewPipe
         * fallback can accumulate far beyond what a listener should wait.
         *
         * The NewPipe fallback alone — a scrape of the watch page, shaped
         * harder than anything else this app asks Google for — routinely
         * takes 45-90s on its own when every player client is bot-checked, a
         * state that has become the common case rather than the rare one. A
         * cap shorter than that doesn't bound the wait; it cancels the
         * resolve just as it was about to succeed, and the retry that
         * follows restarts the same slow walk from zero, so the listener
         * waits *longer* under a tighter cap than a looser one.
         */
        const val RESOLVE_TIMEOUT_MS = 120_000L

        /**
         * Cap on offering a YouTube track to a higher-ranked source.
         *
         * Nothing like [RESOLVE_TIMEOUT_MS], because the two are not the same
         * kind of wait: that one bounds the only way to hear the track, this
         * one bounds an optional upgrade over a stream YouTube will serve
         * anyway. Generous enough for a cold module — index fetch, JS
         * download, engine init, search, then the stream URL — and short
         * enough that a dead server costs a pause rather than a stall.
         */
        const val SUBSTITUTE_TIMEOUT_MS = 20_000L

        /**
         * How long a Lossless request waits on the add-on alone before a YouTube
         * URL is allowed to win the race.
         *
         * Long enough for a catalogue that has the file — its search and its
         * stream URL both come off one connection that is already warm — and
         * short enough that a catalogue that hasn't is a pause rather than a
         * stall. Beyond it the ordinary first-past-the-post rules apply, with
         * [QualityUpgrade]'s mid-track swap as the route back up.
         */
        const val LOSSLESS_HEAD_START_MS = 0L

        /**
         * How much of a track has to be left for a mid-track quality swap to
         * be worth the break in the audio it costs.
         */
        const val UPGRADE_MIN_REMAINING_MS = 20_000L

        /** Minimum interval between accepted listener-requested quality retries. */
        const val MANUAL_UPGRADE_COOLDOWN_MS = 30_000L

        /** How often to recheck [CrossfadeController.isTransitioning] while an upgrade waits on one. */
        const val UPGRADE_CROSSFADE_POLL_MS = 250L

        /**
         * How often the badge watchdog re-checks the races it is guarding.
         * Small enough that the configured timeout is the only wait a listener
         * can observe, large enough to cost nothing while it runs.
         */
        const val UPGRADE_BADGE_POLL_MS = 250L

        /**
         * The cross-ramp around a hot swap, in milliseconds and in steps.
         *
         * Twenty milliseconds is the whole of it: the replacement has already
         * been proved and pre-buffered on a warmed data source, so the seam is
         * a decoder init rather than a round trip. Long enough to hide the
         * click at the swap frame, short enough that nothing is heard as a gap.
         */
        const val UPGRADE_SWAP_RAMP_MS = 20L
        const val UPGRADE_SWAP_RAMP_STEPS = 4
        const val UPGRADE_SWAP_RAMP_STEP_MS = 5L

        /**
         * Longest an upgrade waits on a crossfade before giving up and
         * checking once more, authoritatively, right at the swap point. Well
         * past the longest transition either mode plans — 12s for a manual
         * crossfade, or a Automix's own beat-bounded overlap, plus its arm
         * lead — so this is a guard against something stuck, not a limit
         * expected to bind in the ordinary case.
         */
        const val UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS = 20_000L

        /**
         * How long a transition has to have been over before an upgrade may cut
         * into the track it handed to.
         *
         * Not a second guard on the same thing as
         * [UPGRADE_CROSSFADE_WAIT_TIMEOUT_MS]'s loop, which only keeps the swap
         * out of a blend *in flight*. This is about the moment just after one:
         * the mix resolves, and the music stops a quarter of a second later for
         * a rebuild the listener has no reason to connect to bitrate. Long
         * enough for the new track to have established itself as the thing
         * playing, short enough that an upgrade is not being meaningfully
         * delayed — and it applies only where a transition actually ran, so the
         * ordinary swap, minutes from any blend, is as immediate as it was.
         */
        const val UPGRADE_AFTER_CROSSFADE_MS = 5_000L

        /**
         * How long a replacement gets to report a length before it is
         * disbelieved.
         *
         * This is silence, not patience: the swap has already cut the audio,
         * and the track sits in `STATE_BUFFERING` for the whole of it before
         * the old stream comes back. It was cut from eight seconds to two and
         * a half on the strength of "a replacement that works reports its
         * length in well under a tenth of this" — which was true of what the
         * swap landed on at the time, and is not true of a FLAC. Measured
         * here, an upgrade to a 16-bit Qobuz stream was still buffering its
         * first chunk when the window closed:
         *
         * ```
         *   upgrade reverted: replacement reports -9223372036854775807ms
         *     against 259141ms (state=2, buffered=5002ms)
         * ```
         *
         * — a working FLAC thrown away for being slower to open than a lossy
         * MP4, which is the one thing this feature exists to fetch. The
         * failure the short window was protecting against is caught by state
         * now rather than by the clock (see [watchUpgrade]), so the ceiling
         * only bounds the genuinely stuck case, and can afford to be long
         * enough for a large file over a phone connection.
         */
        const val UPGRADE_PROVE_MS = 10_000L
        const val SWAP_PROVE_MAX_MS = 60_000L

        /** Wall-clock bound for the initial-addon watchdog poll. */
        const val INITIAL_PROOF_MAX_MS = 600_000L
        /** Resolve/open cap before serve evidence; resolve budget is 120s. */
        const val START_RESOLVE_MAX_MS = 120_000L
        const val UPGRADE_PROVE_STEP_MS = 200L

        /**
         * How long one candidate gets to prove itself — the
         * listener's 10-30s load window, header warm outside it —
         * before the next ranked candidate is tried. The Stage 2
         * cap bounds the sum across fall-through candidates, and
         * stall detection (below) fails a dead candidate sooner.
         */
        const val UPGRADE_AUDITION_MS =
            com.music.bitchord.data.sources.LosslessPolicy.AUDITION_TIMEOUT_MS

        /**
         * No bytes/buffer progress for this long *after the first
         * byte* fails the candidate. See
         * [com.music.bitchord.data.sources.LosslessPolicy.auditionStalled].
         */
        const val AUDITION_STALL_MS =
            com.music.bitchord.data.sources.LosslessPolicy.AUDITION_STALL_MS

        /**
         * How far past the listener an upgrade has to be buffered before it is
         * allowed to take over.
         *
         * This is the number that makes the swap inaudible. Everything inside
         * this window is on disk by the time the real player asks for it, so
         * the seam is a decoder init rather than a round trip to a CDN. It has
         * to cover the drift as well: the track keeps playing while the
         * audition buffers, so the swap lands some seconds past where the
         * audition started, and a window shorter than the audition takes would
         * put the swap point back on the network. Twelve seconds is comfortably
         * more than either.
         */
        const val UPGRADE_PREBUFFER_MS = 12_000L

        /** Stage 3 audition media target — see auditionVerdict. */
        const val STAGE3_PREBUFFER_MS = 8_000L

        /** Stage 3 swap must land at least this far ahead of live. */
        const val STAGE3_MIN_AHEAD_MS = 6_000L

        /**
         * How much of the upgraded file's opening is fetched before the
         * audition starts — see [AudioCache.warmRange] for why the audition
         * cannot be relied on to leave it behind.
         *
         * 256KB because a FLAC header is not a header: STREAMINFO is 34
         * bytes, but the seek table, the tags and an embedded cover in front of
         * the first audio frame routinely run to hundreds of kilobytes, and a
         * range that stops short of the first frame buys nothing at all.
         */
        const val UPGRADE_HEADER_BYTES = 256L * 1024

        /** Loaded media bytes an audition needs before its buffered position is believed. */
        const val MIN_PROVEN_LOAD_BYTES = UPGRADE_HEADER_BYTES

        /**
         * Opening fetched after an upgrade so the track stays analysable. Four
         * megabytes is a little over twelve seconds of lossless — the shortest
         * window Automix's head pass accepts — and many times that for a
         * compressed rendition, which simply finishes sooner.
         */
        const val ANALYSIS_HEAD_BYTES = 4L * 1024 * 1024

        /**
         * The audition's own buffer, in time and in bytes.
         *
         * Both well past [FAR_BUFFER_MS]'s byte ceiling, and deliberately: this
         * player has to end up [UPGRADE_PREBUFFER_MS] ahead of a position that
         * keeps moving while it works, so what it needs is the window plus
         * however long it took to fill — and at 4.6Mbit/s a hi-res FLAC eats
         * eight megabytes in under fifteen seconds. Transient, and freed with
         * the player a moment later.
         */
        const val AUDITION_BUFFER_MS = 40_000

        const val AUDITION_BUFFER_BYTES = 24 * 1024 * 1024

        /**
         * The pause between releasing the audition player and swapping onto
         * what it cached. Same reason as [RECOVERY_DELAY_MS] — Media3 lets go
         * of a cache entry as the source is released, not as the call returns —
         * and free here, because the old stream is still playing.
         */
        const val AUDITION_RELEASE_MS = 250L

        /**
         * How long the second look waits for the playing track to report its
         * own length before giving up and going on the claimed one.
         *
         * Costs nothing when it isn't needed — a prepared track answers on the
         * first poll — and it runs with the music still playing, so what it
         * spends is patience rather than silence.
         */
        const val DURATION_SETTLE_MS = 8_000L

        /** How many times one track is picked up off the floor — see [recoverFrom]. */
        const val MAX_RECOVERIES = 2

        /**
         * How many tracks in a row may be skipped for a plain playback error
         * before the queue is left alone — see [skipReason]. Sized to walk a
         * short run of broken tracks without walking an entire queue that is
         * only failing because there is no connection behind it.
         */
        const val MAX_CONSECUTIVE_SKIPS = 4

        /**
         * How far into an exception's causes a resolver verdict is looked for.
         * Media3 wraps twice on this path and the coroutine machinery may add
         * one; nothing nests deeper. See [permanentReason].
         */
        const val PERMANENT_CAUSE_DEPTH = 8

        /**
         * The pause before a retry. Media3 refuses to remove a cache entry a
         * reader still holds, and the reader is let go asynchronously as the
         * failed source is released, so the discard needs a moment to land
         * before the same track is asked for again.
         */
        const val RECOVERY_DELAY_MS = 350L

        /** Avoid hammering the radio endpoint while an empty AutoPlay queue heals. */
        const val AUTOPLAY_EMPTY_REFRESH_DELAY_MS = 2_000L

        /** One fresh request is the fallback; normal track/queue changes re-arm it. */
        const val MAX_AUTOPLAY_EMPTY_REFRESHES = 1

        /**
         * How long AutoPlay waits for the party to echo back the tracks it just
         * sent, before assuming they were refused.
         *
         * A queue control is applied and broadcast in the same handler, so the
         * echo is one round trip — generous here because the cost of being
         * wrong is only a retry, while being impatient on a slow connection
         * would throw away a top-up that did land.
         */
        const val PARTY_QUEUE_ECHO_TIMEOUT_MS = 5_000L
    }
}

private fun isValidQueueMediaItem(item: MediaItem): Boolean {
    val song = item.toSong() ?: return true
    return com.music.bitchord.data.model.SongContentFilter.isAllowed(song)
}

/** URI schemes that would touch a network; refused under Offline Mode. */
private val OFFLINE_BLOCKED_SCHEMES = setOf("bitchord", "http", "https", "smb", "ftp")

private fun isMediaItemAvailableOffline(item: MediaItem): Boolean {
    val mediaId = item.mediaId
    val scheme = item.localConfiguration?.uri?.scheme
    // A local: id alone is not proof: a deleted local file keeps its
    // id behind a bitchord:// item URI, which the gate then refuses.
    // The file/content URI, a verified download, or a fully cached
    // copy is the proof.
    if (scheme == "file" || scheme == "content") return true
    if (Downloads.verifiedSavedUri(mediaId) != null) return true
    return AudioCache.isSongFullyCached(mediaId)
}

private fun nextValidQueueIndex(player: Player, startIndex: Int, forward: Boolean): Int? {
    val count = player.mediaItemCount
    if (count <= 0) return null
    val offline = AppSettings.isOffline
    var idx = startIndex
    while (idx in 0 until count) {
        val item = player.getMediaItemAt(idx)
        if (isValidQueueMediaItem(item) && (!offline || isMediaItemAvailableOffline(item))) return idx
        idx += if (forward) 1 else -1
    }
    return null
}
