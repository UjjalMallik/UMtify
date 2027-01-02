package com.music.bitchord

import android.app.Application
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.request.allowHardware
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.DebugLog
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.SongEditStore
import com.music.bitchord.data.lyrics.LyricsTranslation
import androidx.appcompat.app.AppCompatDelegate
import com.music.bitchord.ui.player.AndroidPlayerHost
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.data.canvas.CanvasCache
import com.music.bitchord.data.local.LocalAudioCoverFetcher
import com.music.bitchord.data.smb.SmbCoverFetcher
import com.music.bitchord.data.webdav.WebDavCoilAuth
import com.music.bitchord.image.DefaultCoverFallback
import com.music.bitchord.data.canvas.SpotifyToken
import com.music.bitchord.data.spotify.SpotifyLibrary
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.playback.LastPlayed
import com.music.bitchord.playback.BoundedContextPersistence
import com.music.bitchord.playback.OriginalVersion
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.innertube.AndroidStreamHooks
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.SearchHistory
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.data.stats.ArtistFacts
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.download.Downloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

class BitChordApplication : Application(), SingletonImageLoader.Factory {

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        // First, so even a startup crash leaves a stack + TrackLog tail
        // on disk, and the previous process's exit reason (ANR/native
        // included) is captured off the main thread. See CrashDiagnostics.
        CrashDiagnostics.install(this)
        CoroutineScope(Dispatchers.IO + CrashDiagnostics.handler("previous-exit"))
            .launch { CrashDiagnostics.capturePreviousExit(this@BitChordApplication) }
        // One-time purge of folder-grouped artwork cached per-track before
        // the provenance fix (stuck download covers). Marker-guarded, so
        // this is a single file-exists check on every later launch.
        com.music.bitchord.ui.components.LocalArtworkCache.ensureArtCacheVersion(this)
        // Debug only: surface main-thread disk/network work during
        // development instead of discovering it as launch jank later.
        // Log-only penalties — a debug build that crashes on a prefs read
        // teaches people to turn StrictMode off, not to fix the read.
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build(),
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectLeakedRegistrationObjects()
                    .penaltyLog()
                    .build(),
            )
        }
        // The player is drawn by the shared UI module; this is what it reads
        // underneath — settings, the Canvas decoder, outputs, the party.
        AndroidStreamHooks.installEarly()
        // Independent synchronous opens, overlapped with the encrypted-auth
        // and settings chain below and joined before onCreate returns, so
        // every init-semantics guarantee the serial order gave still holds
        // at first composition — only the wall-clock cost changes. Each of
        // these opens one or two preferences files (a `.all` read blocks on
        // the XML parse) or talks to PackageManager, and none of them reads
        // AppSettings, AuthStore, or each other:
        //  - SongEditStore: before the player, because its host reads a
        //    track's custom cover on the first composition — a reopened
        //    player must show the listener's artwork rather than the
        //    source's for a frame. Deferring it past first frame would
        //    flash the source cover and leave set/clear racing a lateinit
        //    prefs, so it is parallelised, not deferred.
        //  - AppIcon.ensureValid: a removed icon alias leaves every known
        //    alias disabled; repair that before anything reads the current
        //    icon, so the launcher entry survives.
        //  - The queue-restore prefs (LastPlayed, BoundedContextPersistence,
        //    PartyPersonalQueueStash, OriginalVersion): PlaybackService and
        //    the restart snapshot read them as facts, with no flow to arrive
        //    late on, so they stay synchronous — just not serial.
        // What deliberately stays on the main thread below: AuthStore's
        // encrypted open and AppSettings.init (its readAll, PEQ profile and
        // presets included). First frame reads theme, quality and cookie
        // as facts, setters write through a lateinit prefs, and the
        // encrypted stores must not race the shared keystore master key's
        // creation; splitting readAll so the PEQ parse can defer is an
        // AppSettings change, not a startup-order one.
        val editsAndIconInit = ParallelInit("startup-edits-icon") {
            SongEditStore.init(this)
            AppIcon.ensureValid(this)
        }
        val queuePrefsInit = ParallelInit("startup-queue-prefs") {
            LastPlayed.init(this)
            BoundedContextPersistence.init(this)
            com.music.bitchord.playback.PartyPersonalQueueStash.init(this)
            OriginalVersion.init(this)
        }
        PlayerPlatform.install(AndroidPlayerHost(this))
        com.music.bitchord.ui.AppUi.install(com.music.bitchord.ui.AndroidAppUiHost)
        // The shared data layer (lyrics, the YouTube Music client) logs to
        // logcat on debug builds only, as the app's own DebugLog always has.
        if (BuildConfig.DEBUG) {
            DebugLog.sink = DebugLog.Sink { level, tag, message, error ->
                when (level) {
                    'D' -> android.util.Log.d(tag, message, error)
                    'I' -> android.util.Log.i(tag, message, error)
                    'W' -> android.util.Log.w(tag, message, error)
                    else -> android.util.Log.e(tag, message, error)
                }
            }
        }
        // The Spotify library and import live in the shared module; the tokens are the WebView's.
        SpotifyLibrary.auth = SpotifyLibrary.Auth {
            SpotifyToken.accessToken()?.let { SpotifyLibrary.Tokens(it, SpotifyToken.clientToken()) }
        }
        // The per-app language picker, which YouTube Music's `hl` follows.
        // Full tag (zh-Hant / zh-Hans preserved); Innertube maps to hl/gl.
        Innertube.appLanguage = { AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag() }
        Innertube.tasteLanguage = {
            com.music.bitchord.data.stats.UserTasteEngine.primaryLanguage()
        }
        migrateScriptOnlyAppLocale()
        LyricsTranslation.cacheDir = cacheDir
        // PlaybackService shares this process, so seeding the cookie here means
        // stream resolution is authenticated from the first play onwards.
        authStore = AuthStore(this)
        // The deferred half of startup is started at the end of onCreate —
        // see [startDeferredInit] and [StartupInit] for what is synchronous
        // here and why. It starts only once [AuthStore] exists, because the
        // encrypted stores share one keystore master key and a first launch
        // must not have two threads racing to create it.
        // Migration-safe: an old single cookie becomes the first encrypted
        // session, while newer installs restore the profile the listener chose.
        val restoredSession = authStore.activeSession
        if (restoredSession != null && authStore.activeAccountId == null) {
            authStore.select(restoredSession.accountId, restoredSession.activeProfileId)
        }
        authStore.cookie = restoredSession?.cookie
        Innertube.cookie = restoredSession?.cookie
        // Which account that cookie actually acts as. Read here rather than on
        // demand so the answer is usually in hand before the first request needs
        // it: a play registered under the wrong account is indistinguishable, to
        // the listener, from one that was never registered at all. Fire and
        // forget — every caller works without it, just less precisely.
        if (restoredSession != null) {
            // After the cookie, never before: setting the cookie clears any
            // channel the last session was acting as, so restoring the choice
            // first would restore it into the value about to be wiped.
            restoredSession.profiles.firstOrNull { it.profileId == restoredSession.activeProfileId }
                ?.let { Innertube.selectChannel(it.pageId, it.dataSyncId, it.authUser) }
            CoroutineScope(Dispatchers.IO + CrashDiagnostics.handler("session-scope")).launch { Innertube.ensureSessionScope() }
        }
        AppSettings.init(this, authStore)
        // Before anything resolves a track: an addon with `checkValidLossless`
        // is gated on this, and the gate reads "no" until it has looked.
        com.music.bitchord.playback.audio.LosslessOutput.init(this)
        // Restores a party this device is still a member of, so a process death
        // mid-session is something the rest of the party never sees. The socket
        // and the clock offset are not restored — both are re-established on
        // the next connect, which is the only way to be sure they are current.
        ListenTogether.init(this)
        // Queue-restore prefs (including OriginalVersion, read by
        // Song.toMediaItem before the restart snapshot is turned back into
        // queue items) are opening on queuePrefsInit above; joined below.
        // The offscreen WebView that mints a Spotify access token from the
        // listener's own session cookie needs a Context, and nothing in the
        // suspend call chain that reaches it (a track's canvas lookup) has
        // one to hand — see SpotifyToken's doc for why. Just stores the
        // context; nothing is opened.
        SpotifyToken.init(this)
        // Loads the persisted mirror ranking + last-benchmark time (one tiny
        // prefs file) so the network-change callback AppSettings just armed
        // can apply the benchmark TTL from the first callback, not after
        // deferred init. The benchmark itself is gated inside the provider.
        com.music.bitchord.data.LosslessAudioProvider.init(this)
        // The public "apps open right now" count; see Presence. Synchronous
        // because the lifecycle observer has to be registered before the
        // first onStart or this launch never counts as open.
        com.music.bitchord.data.presence.AndroidPresence.install(this)
        // Everything the serial order guaranteed is in hand before the
        // deferred groups (which assume AppSettings and the queue prefs
        // are up) and before the first Activity composes.
        // Bounded joins: these groups open prefs files / talk to
        // PackageManager, and an unbounded join let one wedged open
        // park the main thread into an ANR before first frame. Past
        // the budget startup proceeds degraded — the group keeps
        // running and lands a beat later — rather than not at all.
        editsAndIconInit.join(STARTUP_JOIN_BUDGET_MS)
        queuePrefsInit.join(STARTUP_JOIN_BUDGET_MS)
        startDeferredInit()
    }

    /**
     * Everything first frame does not need, off the main thread and NOT
     * joined (Phase 5), in parallel groups instead of one serial thread.
     *
     * The playback-critical group — AudioCache, the source registry, the
     * extension list, the InnerTubeX hooks — runs first on its own
     * prioritised thread, because first play reads exactly that group
     * (degraded until it lands — PlaybackService no longer blocks on it)
     * and must not queue behind Downloads' JSON or listening stats. The remaining stores
     * split across two background threads by ordering constraint:
     * ListeningStats before UserTasteEngine's backfill and the
     * recommendation engine that reads both, everything else independent.
     * Each consumer of the background groups reads a StateFlow that simply
     * fills in a beat later.
     *
     * Ordering that mattered is preserved: AppSettings is already up
     * (ArtistFacts/AudioCache read it), ExtensionManager seeds after it
     * opens, and the version wipe runs after AudioCache opens — on the
     * critical thread, before playback can be told the cache is ready, so
     * a first play after an update cannot read stale-format bytes the
     * wipe was about to drop. The encrypted source/extension stores stay
     * sequential with each other; AuthStore already created the shared
     * master key synchronously, so they do not race its creation.
     */
    @OptIn(UnstableApi::class)
    private fun startDeferredInit() {
        val critical = thread(
            name = "startup-init-critical",
            priority = Thread.NORM_PRIORITY + 2,
        ) {
            try {
                // Each step is isolated (see [deferredStep]): one store
                // failing to open must not take every later store down
                // with it — previously a throw from the first init left
                // Downloads, stats and the audio cache unopened for the
                // whole process, with only the finally below running.
                //
                // AudioCache first, with one retry: it is the store first
                // play cannot do without, and its init is idempotent and
                // unlatched on failure (a throw before the cache is
                // assigned leaves a later call free to retry), so a
                // transient open failure — a locked database file from a
                // just-killed process — gets a second chance here rather
                // than leaving playback cacheless for the whole process.
                // One cache directory can only be opened once per process,
                // and PlaybackService shares this one — so it's opened
                // here, not there.
                if (!deferredStep("AudioCache.init") { AudioCache.init(this) }) {
                    Thread.sleep(AUDIO_CACHE_RETRY_DELAY_MS)
                    deferredStep("AudioCache.init (retry)") { AudioCache.init(this) }
                }
                // A sideloaded update is just a new APK over the old one, so
                // app data — including whatever the old build left in these
                // caches — survives it untouched. Wipe both on the first
                // launch of a higher versionCode so a format or key change
                // between builds can't serve stale or mismatched bytes from
                // a cache the new code didn't write.
                deferredStep("version-update cache wipe") {
                    if (AppSettings.consumeVersionUpdate(BuildConfig.VERSION_CODE)) {
                        // Audio bytes only. Coil disk keys are URL-based;
                        // wiping them on every versionCode bump made the
                        // first open after each update re-download every
                        // cover. Manual clear stays in Settings.
                        AudioCache.clear()
                    }
                }
                // The slowest opens at startup — SourceRegistry's encrypted
                // store most of all. `configs`/`installed` publish through
                // StateFlows, so the UI tolerates them arriving late; the
                // persist paths already guard an unopened prefs. Playback
                // reads both as facts, which is why they are in this
                // group and not a background one.
                deferredStep("SourceRegistry.init") { SourceRegistry.init(this) }
                deferredStep("ExtensionManager.init") { ExtensionManager.init(this) }
                deferredStep("ExtensionManager.seedBundledExtensionsIfNeeded") {
                    ExtensionManager.seedBundledExtensionsIfNeeded()
                }
                deferredStep("AndroidStreamHooks.initInnerTubeX") {
                    AndroidStreamHooks.initInnerTubeX(this)
                }
            } finally {
                StartupInit.markPlaybackCriticalComplete()
            }
        }
        val backgroundStores = thread(
            name = "startup-init-stores",
            priority = Thread.NORM_PRIORITY - 1,
        ) {
            deferredStep("LocalMediaRepository.init") { LocalMediaRepository.init(this) }
            deferredStep("RecentPlays.init") {
                com.music.bitchord.data.stats.RecentPlays.init(this)
            }
            // Its own directory: canvas clips are looping video, not
            // audio, and belong in a cache AudioCache's own limit and
            // eviction policy were never sized for. Until this opens,
            // CanvasCache falls back to plain streaming.
            deferredStep("CanvasCache.init") { CanvasCache.init(this) }
            deferredStep("SearchHistory.init") { SearchHistory.init(this) }
            // What's already saved to Downloads, so the song menu can
            // say so without a media-store query per row. JSON decode of
            // three maps — exactly what first frame should not wait on;
            // the saved-set flows fill in when it lands.
            deferredStep("Downloads.init") { Downloads.init(this) }
        }
        val backgroundStats = thread(
            name = "startup-init-stats",
            priority = Thread.NORM_PRIORITY - 1,
        ) {
            // The device's own listening record. Opened here rather than
            // in PlaybackService because the Replay page reads it from
            // the UI side and both live in this process — one owner, one
            // directory.
            deferredStep("ListeningStats.init") { ListeningStats.init(this) }
            deferredStep("UserTasteEngine.init") {
                com.music.bitchord.data.stats.UserTasteEngine.init(this)
            }
            deferredStep("RecommendationEngine.init") {
                com.music.bitchord.playback.smart.RecommendationEngine.init(this)
            }
            // After AppSettings, whose switch decides whether half of it runs.
            deferredStep("ArtistFacts.init") { ArtistFacts.init(this) }
            deferredStep("ArtistAvatarCache.init") {
                com.music.bitchord.data.ArtistAvatarCache.init(filesDir)
            }
        }
        // Coordinator: releases the all-deferred gate once every group has
        // finished, then kicks the benchmark that needs the addon sources
        // warmed. Joins happen here, never on the main thread.
        thread(name = "startup-init-coordinator", priority = Thread.NORM_PRIORITY - 1) {
            try {
                critical.join()
                backgroundStores.join()
                backgroundStats.join()
            } finally {
                StartupInit.markDeferredComplete()
            }
            // Smart connection-aware benchmark across enabled lossless
            // mirrors and custom addons — but only when lossless is
            // actually enabled and the persisted ranking is older than the
            // TTL; the provider decides. After deferred init because it
            // warms enabled addon sources from SourceRegistry.
            deferredStep("LosslessAudioProvider.benchmarkTopServers") {
                CoroutineScope(Dispatchers.IO + CrashDiagnostics.handler("lossless-benchmark")).launch {
                    com.music.bitchord.data.LosslessAudioProvider.benchmarkTopServers("startup")
                }
            }
        }
    }

    /**
     * One deferred-init step, isolated: a failure is logged and the
     * remaining steps still run, in order. The stores opened here
     * publish through StateFlows (or guard their unopened state), so a
     * step that failed leaves its feature empty rather than crashing
     * startup or silently disabling everything queued after it.
     */
    /** @return true when the step ran without throwing. */
    private fun deferredStep(name: String, block: () -> Unit): Boolean =
        runCatching(block).onFailure { error ->
            Log.e("BitChord", "Deferred startup init step failed: $name", error)
        }.isSuccess

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Partial trim by level, not a full clear at UI-hidden: clearing
        // forced every visible cover to re-decode on each return to the
        // app. See ImageCachePolicy for the retention table.
        runCatching {
            val cache = SingletonImageLoader.get(this).memoryCache ?: return
            val target = com.music.bitchord.ui.performance.ImageCachePolicy
                .trimTargetBytes(level, cache.maxSize) ?: return
            if (target <= 0L) cache.clear() else cache.trimToSize(target)
        }
    }

    /**
     * Coil's own transport, separate from [Http][com.music.bitchord.data.Http]'s
     * playback-tuned client.
     *
     * Wikimedia (which serves signature art) answers generic clients with
     * HTTP 403 under its User-Agent policy, so every image request carries an
     * identifying agent. Anything else falls through to Coil's own fetchers.
     */
    private val coilHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // Covers concentrate on 1-2 Google hosts; OkHttp's default
            // 5 requests/host queued them. Match the main client.
            .dispatcher(
                okhttp3.Dispatcher().apply { maxRequestsPerHost = 16 },
            )
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header(
                            "User-Agent",
                            "UMtify/${BuildConfig.VERSION_NAME} (Android; +https://github.com/UjjalMallik/UMtify)",
                        )
                        .build(),
                )
            }
            .build()
    }

    /**
     * Keep artwork caches bounded so scrolling does not compete excessively
     * with playback and the rest of the app for memory or disk space.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            // Covers on the WebDAV server need the credential or every one
            // of them 401s — which reads as "this track has no artwork".
            // Coil's own transport never sees Http.client's interceptor, so
            // the header is attached per request instead. See WebDavCoilAuth.
            .components {
                add(WebDavCoilAuth())
                // Embedded cover art from local audio files (SAF & MediaStore)
                add(LocalAudioCoverFetcher.Factory(context))
                add(LocalAudioCoverFetcher.UriFactory(context))
                // Covers filed on the SMB share; anything else falls
                // through to Coil's own fetchers. See SmbCoverFetcher.
                add(SmbCoverFetcher.Factory())
                // Artist signatures are usually SVG, which Coil can't
                // decode without this. See ArtistSignatureRepository.
                add(SvgDecoder.Factory())
                // Wikimedia 403s Coil's default client; see [coilHttpClient].
                add(OkHttpNetworkFetcherFactory(callFactory = { coilHttpClient }))
                // Last, so it decorates the requests the others shaped: every
                // cover in the app now fails over to UMtify's own sleeve
                // instead of a blank box. See DefaultCoverFallback.
                add(DefaultCoverFallback())
            }
            .memoryCache {
                MemoryCache.Builder()
                    // min(20% of heap, 96 MB): the percentage alone let a
                    // large-heap phone hold several hundred MB of artwork.
                    .maxSizeBytes(
                        com.music.bitchord.ui.performance.ImageCachePolicy.memoryCacheCapBytes(
                            maxHeapBytes = Runtime.getRuntime().maxMemory(),
                            lowRamDevice = context.isLowRamDevice(),
                        ),
                    )
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(100L * 1024 * 1024)
                    .build()
            }
            // Hardware bitmaps avoid allocating large software byte-arrays in Java/Kotlin heap,
            // and crossfade(false) guarantees instant frame presentation without jank on 120Hz displays.
            .allowHardware(true)
            .allowRgb565(true)
            .crossfade(false)
            .build()

    /**
     * One group of independent synchronous inits running beside the main
     * startup chain. [join] rethrows whatever the group threw, so a failed
     * open fails startup exactly as it did when it ran serially on the main
     * thread, instead of dying quietly on a background thread while the
     * app composes against half-open stores.
     */
    private class ParallelInit(name: String, block: () -> Unit) {
        @Volatile
        private var failure: Throwable? = null

        private val thread = thread(name = name) {
            try {
                block()
            } catch (error: Throwable) {
                failure = error
            }
        }

        fun join(timeoutMs: Long) {
            thread.join(timeoutMs)
            if (thread.isAlive) {
                Log.w(
                    "BitChord",
                    "startup init group still running after ${timeoutMs}ms; " +
                        "proceeding degraded",
                )
                return
            }
            failure?.let { throw it }
        }
    }

    companion object {
        /** Brief pause before the one AudioCache.init retry; see startDeferredInit. */
        private const val AUDIO_CACHE_RETRY_DELAY_MS = 250L

        /** Main-thread budget for each parallel startup group; see onCreate. */
        private const val STARTUP_JOIN_BUDGET_MS = 2_500L

        lateinit var authStore: AuthStore
            private set

        /**
         * One-time move from region-less script tags to regional ones.
         *
         * Early builds of the Simplified/Traditional picker stored `zh-Hant` /
         * `zh-Hans`. Android Views resolve those (script qualifiers), but the
         * shared Compose resources only match language + region — so Settings
         * read Traditional while the player read Simplified. Regional tags
         * match on both systems. Bare `zh` is left alone: it historically
         * meant Simplified.
         */
        private fun migrateScriptOnlyAppLocale() {
            val current = AppCompatDelegate.getApplicationLocales().get(0)?.toLanguageTag()
            val replacement = when (current) {
                "zh-Hant" -> "zh-TW"
                "zh-Hans" -> "zh-CN"
                else -> return
            }
            AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.forLanguageTags(replacement),
            )
        }
    }
}
