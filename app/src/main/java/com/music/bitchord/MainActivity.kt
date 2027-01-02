package com.music.bitchord

import androidx.compose.material3.surfaceColorAtElevation
import com.music.bitchord.updater.AppUpdater
import com.music.bitchord.updater.UpdateDialog
import androidx.compose.runtime.collectAsState

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Sort
import com.music.bitchord.data.listentogether.ServerConnectionState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.music.bitchord.auth.DiscordLoginScreen
import com.music.bitchord.auth.SpotifyLoginScreen
import com.music.bitchord.auth.WebSessionMode
import com.music.bitchord.auth.YtMusicLoginScreen
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.OFFLINE_STAR_BROWSE_ID
import com.music.bitchord.data.OfflineStarLogic
import com.music.bitchord.data.OfflineStarStore
import com.music.bitchord.data.isOfflineStarEligible
import com.music.bitchord.data.listentogether.JamInviteLink
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.listentogether.partyQueueIndexOf
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isUnresolvedSpotify
import com.music.bitchord.data.model.hasShareableVideoId
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.SearchHistoryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.CustomFont
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.data.settings.ThemeMode
import com.music.bitchord.ui.components.AccountProfileSelector
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.ui.components.AddSongsToPlaylistSheet
import com.music.bitchord.ui.components.SpotifyImportAlert
import com.music.bitchord.ui.screens.WearOsScreen
import com.music.bitchord.ui.screens.AccountAndScrobblingScreen
import com.music.bitchord.ui.screens.DiscordDialog
import com.music.bitchord.ui.screens.DiscordDialogHost
import com.music.bitchord.ui.screens.DiscordScreen
import com.music.bitchord.ui.screens.EqualizerScreen
import com.music.bitchord.ui.screens.PlayerInterfaceLivePreviewSheet
import com.music.bitchord.ui.screens.SeekbarStyleSelectorDialog
import com.music.bitchord.ui.screens.HistoryScreen
import com.music.bitchord.ui.screens.LibraryReplayEntry
import com.music.bitchord.ui.screens.libraryDeviceItems
import com.music.bitchord.ui.screens.SPOTIFY_BROWSE_ID
import com.music.bitchord.ui.screens.libraryLinks
import com.music.bitchord.ui.screens.CACHE_FOLDER_BROWSE_ID
import com.music.bitchord.ui.screens.ListenTogetherScreen
import com.music.bitchord.ui.screens.PartyServerEditor
import com.music.bitchord.ui.screens.SignatureApiEditor
import com.music.bitchord.ui.screens.SettingsScreen
import com.music.bitchord.ui.screens.OfflineHomeScreen
import com.music.bitchord.ui.TAB_EXPLORE
import com.music.bitchord.ui.TAB_HOME
import com.music.bitchord.ui.TAB_LIBRARY
import com.music.bitchord.ui.TAB_SEARCH
import com.music.bitchord.ui.resolveOfflineToggleTransition
import com.music.bitchord.ui.accountCacheIdentity
import com.music.bitchord.ui.resolveTabTap
import com.music.bitchord.ui.screens.SourceEditorAlert
import com.music.bitchord.ui.screens.ExtensionsScreen
import com.music.bitchord.ui.screens.SourcesScreen
import com.music.bitchord.ui.screens.SpotifyCanvasAuthScreen
import com.music.bitchord.ui.screens.SpotifyLibraryScreen
import com.music.bitchord.data.spotify.SPOTIFY_PAGE_PREFIX
import com.music.bitchord.playback.LinkRequest
import com.music.bitchord.playback.MusicLink
import com.music.bitchord.playback.OriginalVersion
import com.music.bitchord.playback.PlayerDeepLink
import com.music.bitchord.playback.QueueCoordinator
import com.music.bitchord.playback.QueueCoordinator.asQueueEntry
import com.music.bitchord.playback.QueueShuffle
import com.music.bitchord.playback.QueueSource
import com.music.bitchord.playback.ReplayPlaybackResolver
import com.music.bitchord.playback.SleepTimer
import com.music.bitchord.playback.cast.CastController
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.playback.PlaybackService
import com.music.bitchord.playback.autoplayEnabledFor
import com.music.bitchord.playback.beginRadioQueue
import com.music.bitchord.playback.commitRadioQueue
import com.music.bitchord.playback.fromAutoplay
import com.music.bitchord.playback.hasYouTubeOriginal
import com.music.bitchord.playback.loadAutoplayTracks
import com.music.bitchord.playback.playSongs
import com.music.bitchord.playback.playBoundedContext
import com.music.bitchord.playback.contextEntryKey
import com.music.bitchord.playback.toMediaItem
import com.music.bitchord.playback.toSong
import com.music.bitchord.playback.toggleAutoplay
import com.music.bitchord.playback.toggleShuffle
import com.music.bitchord.playback.upgradeQuality
import com.music.bitchord.playback.revertToOriginal
import com.music.bitchord.playback.swapToVersion
import com.music.bitchord.playback.smart.VersionAudioAligner
import com.music.bitchord.download.DownloadSession
import com.music.bitchord.download.DownloadStore
import com.music.bitchord.download.MediaTagger
import com.music.bitchord.download.DownloadTarget
import com.music.bitchord.download.Downloads
import com.music.bitchord.ui.components.BrowseActionsSheet
import com.music.bitchord.ui.components.BrowseTarget
import com.music.bitchord.ui.components.ConfirmationAlert
import com.music.bitchord.ui.components.DownloadFormatSheet
import com.music.bitchord.ui.components.DownloadManagerSheet
import com.music.bitchord.ui.components.PlaylistPickerSheet
import com.music.bitchord.ui.components.ReorderPlaylistSheet
import com.music.bitchord.ui.components.LongPressOrigin
import com.music.bitchord.ui.components.SongActionsPresentation
import com.music.bitchord.ui.components.SongActionsSheet
import com.music.bitchord.ui.components.HeldContextMenu
import com.music.bitchord.ui.components.HeldItem
import androidx.media3.session.MediaController
import com.music.bitchord.playback.PlayerState
import com.music.bitchord.playback.QualityUpgrade
import com.music.bitchord.playback.rememberMediaController
import com.music.bitchord.playback.rememberPlayerState
import com.music.bitchord.playback.setQueueDragActive
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.FallbackSpec
import com.music.bitchord.ui.artistHintFromSubtitle
import com.music.bitchord.ui.isEntityFallbackPageId
import com.music.bitchord.ui.shelfItemTypeHint
import com.music.bitchord.ui.SearchSource
import com.music.bitchord.ui.components.BottomFadeScrim
import com.music.bitchord.ui.components.FloatingBarsTapGuard
import com.music.bitchord.ui.components.BottomTab
import com.music.bitchord.ui.components.FLOATING_BAR_MAX_WIDTH
import com.music.bitchord.ui.components.FloatingBottomBar
import com.music.bitchord.ui.components.GlassNavBar
import com.music.bitchord.ui.components.floatingtabbar.rememberFloatingTabBarScrollConnection
import com.music.bitchord.ui.components.FrostedTopBar
import com.music.bitchord.ui.components.LocalAppBackdrop
import com.music.bitchord.ui.components.LocalDynamicTheme
import com.music.bitchord.ui.components.LocalLiquidGlassEnabled
import com.music.bitchord.ui.components.LocalLowRamDevice
import com.music.bitchord.ui.components.LocalPageAnimationsEnabled
import com.music.bitchord.ui.components.backdrop.backdrops.LayerBackdrop
import com.music.bitchord.ui.components.backdrop.backdrops.layerBackdrop
import com.music.bitchord.ui.components.backdrop.backdrops.rememberBackdropRecordingGate
import com.music.bitchord.ui.components.backdrop.backdrops.rememberLayerBackdrop
import com.music.bitchord.ui.components.isGlassSupported
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.ui.components.ListenBrainzTokenAlert
import com.music.bitchord.ui.components.MiniPlayer
import com.music.bitchord.ui.components.QueueActionNotice
import com.music.bitchord.ui.components.QueueActionNoticeHost
import com.music.bitchord.ui.screens.SegmentedControl
import com.music.bitchord.ui.components.SearchField
import com.music.bitchord.sharedui.resources.Res as SharedRes
import com.music.bitchord.sharedui.resources.search_hint
import com.music.bitchord.sharedui.resources.search_addons_hint
import com.music.bitchord.sharedui.resources.search_library_hint
import com.music.bitchord.ui.components.optimizedHazeEffect
import com.music.bitchord.ui.components.topBarContentPadding
import com.music.bitchord.ui.components.AppLanguageDialog
import com.music.bitchord.ui.components.TranslationLanguageDialog
import com.music.bitchord.ui.components.LyricsSourcesDialog
import com.music.bitchord.ui.components.ServerEditorHost
import com.music.bitchord.ui.components.WebDavConflictAlert
import com.music.bitchord.ui.components.FieldConfig
import com.music.bitchord.ui.icons.BitChordIcons
import androidx.media3.common.Player
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.ui.player.EditSongInfoDialog
import com.music.bitchord.ui.player.NowPlayingScreen
import com.music.bitchord.ui.player.PlayerSheetMotion
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import com.music.bitchord.ui.components.MiniPlayerPull
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import com.music.bitchord.ui.player.LocalPlayerDock
import com.music.bitchord.ui.player.PlayerDock
import com.music.bitchord.ui.screens.DetailScreen
import com.music.bitchord.ui.screens.sortedForDetail
import com.music.bitchord.ui.screens.ExploreScreen
import com.music.bitchord.ui.screens.LocalFolder
import com.music.bitchord.ui.screens.LocalFolderState
import com.music.bitchord.ui.screens.releaseSelectionAllowed
import com.music.bitchord.ui.screens.LocalMusicRefreshButton
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.vector.ImageVector
import com.music.bitchord.ui.screens.localizedLabel
import com.music.bitchord.data.LocalGroups
import com.music.bitchord.data.settings.LibraryViewType
import com.music.bitchord.data.settings.LocalMusicSort
import com.music.bitchord.ui.screens.HomeScreen
import com.music.bitchord.ui.screens.LibraryGridPage
import com.music.bitchord.ui.screens.LibraryScreen
import com.music.bitchord.ui.screens.MoodGenrePlaylistsScreen
import com.music.bitchord.ui.screens.SearchScreen
import com.music.bitchord.data.settings.SongSort
import com.music.bitchord.ui.onboarding.OnboardingScreen
import com.music.bitchord.ui.replay.ReplayScreen
import com.music.bitchord.ui.replay.cards
import com.music.bitchord.ui.replay.ReplayShareSheet
import com.music.bitchord.ui.replay.ReplayStories
import com.music.bitchord.ui.replay.ReplayStoryPage
import com.music.bitchord.ui.replay.rememberReplayState
import com.music.bitchord.ui.theme.BitChordTheme
import com.music.bitchord.ui.theme.LocalAmoledBlack
import com.music.bitchord.ui.theme.ambientBackdropBrush
import com.music.bitchord.ui.theme.appTypography
import com.music.bitchord.ui.theme.customFontFamily
import com.music.bitchord.ui.theme.rememberCoverColorScheme
import com.music.bitchord.ui.theme.rememberColorSeedScheme
import com.music.bitchord.ui.theme.resolveVariantColor
import androidx.compose.ui.graphics.luminance
import com.music.bitchord.ui.theme.rememberArtworkPalette
import com.music.bitchord.data.canvas.AppleArtistArtRepository
import com.music.bitchord.data.canvas.keyColors
import com.music.bitchord.ui.theme.SystemBarIcons
import com.music.bitchord.ui.utils.guardSheetFromContentTouches
import com.music.bitchord.ui.utils.rememberIosOverscrollFactory
import com.music.bitchord.ui.performance.resolvePerformanceRefreshRate
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.util.Locale

/** A full first screen of a native YouTube Music radio before AutoPlay tops it up. */
/** How much of an artist page's header scrolls away before the top fade begins. */
private const val TOP_FADE_START = 0.55f

/** How much of the header's height the fade takes to reach full strength. */
private const val TOP_FADE_RAMP = 0.3f

private const val INITIAL_RADIO_TRACKS = 24

internal fun shouldSkipAfterDislike(
    previousStatus: LikeStatus,
    targetVideoId: String,
    currentVideoId: String?,
): Boolean = previousStatus != LikeStatus.DISLIKE && targetVideoId == currentVideoId


/** Hard ceiling on how long the launch window may stay up — see [MainActivity.onCreate]. */
private const val SPLASH_MAX_MS = 350L


class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // Held through the whole of [setContent] and released once the
        // cached Home snapshot has been decoded off the main thread
        // (Phase 5) — [MainViewModel] publishes it asynchronously, and
        // [com.music.bitchord.data.HomeCache.snapshotReady] says when. The
        // cap is the promise that a slow device never trades a launch for a
        // longer splash: past [SPLASH_MAX_MS] the window comes down
        // regardless, onto the loading state.
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        var splashHeld = true
        splashScreen.setKeepOnScreenCondition { splashHeld }
        android.os.Handler(android.os.Looper.getMainLooper())
            .postDelayed({ splashHeld = false }, SPLASH_MAX_MS)
        enableEdgeToEdge()
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        // Before the composition, so a cold launch from a widget's artwork has
        // the request already standing by when the app composition first reads it.
        PlayerDeepLink.consume(intent)
        JamInviteLink.consume(intent)
        // Likewise for a link tapped or shared from another app — see [MusicLink].
        MusicLink.consume(intent)
        com.music.bitchord.data.settings.AppSettings.runStorageMigrationIfNeeded(this)
        setContent {
            // The splash comes down onto the final layout rather than onto
            // a skeleton it then replaces: wait for the snapshot decode,
            // bounded by the same cap the handler above enforces.
            LaunchedEffect(Unit) {
                kotlinx.coroutines.withTimeoutOrNull(SPLASH_MAX_MS) {
                    com.music.bitchord.data.HomeCache.snapshotReady
                        .first { it }
                }
                splashHeld = false
            }
            // Recents shows the bitmap its task was given, not the launcher icon,
            // so the chosen variant has to be handed over here — and handed over
            // again the moment a pick in Settings changes it.
            val selectedIcon by AppIcon.selected.collectAsStateWithLifecycle()
            LaunchedEffect(selectedIcon) {
                AppIcon.refreshTaskDescription(this@MainActivity)
            }
            val theme by AppSettings.themeMode.collectAsStateWithLifecycle()
            val highPerformance by AppSettings.highPerformanceMode.collectAsStateWithLifecycle()
            val liquidGlassEnabled by AppSettings.liquidGlass.collectAsStateWithLifecycle()
            val iosOverscrollFactory = rememberIosOverscrollFactory()
            val performanceRefreshRate by AppSettings.performanceRefreshRate.collectAsStateWithLifecycle()
            val composeView = LocalView.current
            // The high-refresh request is scoped to the player (Phase 5):
            // static/list screens run at the display default with frame-rate
            // power savings balanced, and the request stands only while
            // Now Playing is up — the surface with continuous motion.
            // BitChordApp reports sheet visibility; the sheet's own window
            // gets the same request where it is composed.
            var playerVisible by remember { mutableStateOf(false) }
            LaunchedEffect(highPerformance, performanceRefreshRate, playerVisible, composeView) {
                applyPerformanceMode(
                    highPerformance && playerVisible,
                    performanceRefreshRate,
                    composeView,
                )
            }
            // Hoisted above the theme because the dynamic palette is built from
            // the current track: the whole app changes colour with the cover,
            // not only the player screen that already reads its tones.
            //
            // The bind itself is lazy. Binding a MediaController creates
            // PlaybackService, and its onCreate (two ExoPlayers, the DSP
            // chains, queue restore) runs on the main thread — measured as a
            // multi-second launch block when it rode along with first
            // composition. So a cold launch that only browses never creates
            // the service at all. It binds immediately only when creation is
            // not the cost: the service is already running (warm return, a
            // live or paused session — binding then is a session connect,
            // and the mini player is exactly as before), a widget/deep-link
            // asked for the player or a track, or a Cast session is live.
            // Otherwise the first playback action requests the bind and
            // awaits the connect (see awaitController below and the play
            // lambdas in BitChordApp): service creation restores the
            // persisted queue before the controller connects, so the pending
            // action replays against the restored session rather than being
            // dropped. The trade is deliberate: after process death the
            // restored mini player (and cover-tinted theme) appears on that
            // first playback interaction instead of at launch.
            val bindRequested = remember {
                mutableStateOf(
                    PlaybackService.isServiceRunning ||
                        PlayerDeepLink.pending.value ||
                        MusicLink.pending.value != null ||
                        CastController.state.value.casting,
                )
            }
            // A service started while the UI was away (widget, notification,
            // party) is picked up on return instead of leaving the UI
            // unbound beside a live session.
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME &&
                        PlaybackService.isServiceRunning
                    ) {
                        bindRequested.value = true
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            val controller = if (bindRequested.value) rememberMediaController() else null
            val controllerFlow = remember { MutableStateFlow<MediaController?>(null) }
            LaunchedEffect(controller) { controllerFlow.value = controller }
            val onControllerNeeded: () -> Unit = remember {
                { bindRequested.value = true }
            }
            // Requests the bind and suspends until the session connects, so
            // a first tap is replayed once the restored queue exists rather
            // than no-opping on a null controller. Bounded: a bind that
            // never connects answers null and the action is dropped, as it
            // was before, instead of hanging the tap forever.
            val awaitController: suspend () -> MediaController? = remember {
                {
                    bindRequested.value = true
                    kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                        controllerFlow.first { it != null }
                    }
                }
            }
            DisposableEffect(controller) {
                com.music.bitchord.ui.player.AndroidPlayerHost.activeController = controller
                onDispose {
                    com.music.bitchord.ui.player.AndroidPlayerHost.activeController = null
                }
            }
            val player = rememberPlayerState(controller)
            val dynamicVariant by AppSettings.dynamicThemeVariant.collectAsStateWithLifecycle()
            val variantColor = remember(dynamicVariant) { resolveVariantColor(dynamicVariant) }
            // Dark-only: night mode and the dark window floor are unconditional,
            // whatever the system setting or a legacy persisted theme says.
            LaunchedEffect(Unit) {
                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                    androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES,
                )
            }
            val dynamicScheme = if (theme == ThemeMode.DYNAMIC) {
                if (variantColor != null) {
                    rememberColorSeedScheme(variantColor)
                } else {
                    rememberCoverColorScheme(player.song)
                }
            } else {
                null
            }
            // Keyed on the stored name: a pick or a reset swaps the face under
            // every screen at once, since they all sit under this theme. The
            // file is re-checked here too — a preference that outlived its file
            // falls back to the app's own face instead of a blank one.
            val customFontName by AppSettings.customFont.collectAsStateWithLifecycle()
            val customFontRevision by AppSettings.customFontRevision.collectAsStateWithLifecycle()
            val typography = remember(customFontName, customFontRevision) {
                val file = customFontName?.let { CustomFont.existing(applicationContext) }
                appTypography(file?.let { customFontFamily(it) })
            }
            val amoledBlack by AppSettings.amoledBlack.collectAsState()
            // Window floor follows the resolved theme background (dynamic
            // slate / Dark slate / AMOLED #000000), not a fixed near-black.
            val windowFloor = dynamicScheme?.background
                ?: if (amoledBlack) Color.Black else Color(0xFF12161F)
            LaunchedEffect(windowFloor) {
                window.setBackgroundDrawable(
                    android.graphics.drawable.ColorDrawable(
                        android.graphics.Color.argb(
                            (windowFloor.alpha * 255).toInt(),
                            (windowFloor.red * 255).toInt(),
                            (windowFloor.green * 255).toInt(),
                            (windowFloor.blue * 255).toInt(),
                        ),
                    ),
                )
            }
            BitChordTheme(
                // The AMOLED toggle decides; Dark no longer forces pure
                // black over it (the pref defaults on, preserving the
                // previous Dark appearance until changed).
                amoledBlack = amoledBlack,
                colorScheme = dynamicScheme,
                typography = typography,
            ) {
                // The glass surfaces sample this layer, and a layer records only
                // what is drawn into it — which, for UMtify, is a page that
                // paints no background of its own. Everywhere a page is not
                // showing artwork the recording is transparent, so the glass had
                // nothing to blur there and you saw straight through it to the
                // sharp page underneath: album art came through the bar blurred
                // and text came through it untouched. The window's background is
                // the floor the pages have always been drawn against, so it is
                // laid down here too and the recording is opaque like the screen.
                // Ambient dynamic gradient floor (true #000000 only in Dark
                // AMOLED): the glass backdrop samples the same brush the
                // pages sit on, so it refracts colour rather than black.
                val scheme = MaterialTheme.colorScheme
                val amoledActive = LocalAmoledBlack.current
                val dynamicActive = theme == ThemeMode.DYNAMIC
                val ambientBrush = remember(scheme, amoledActive, dynamicActive) {
                    ambientBackdropBrush(scheme, amoledActive, dynamicActive)
                }
                val paintBackdrop: ContentDrawScope.() -> Unit = remember(ambientBrush) {
                    {
                        drawRect(brush = ambientBrush, size = size)
                        drawContent()
                    }
                }
                val appBackdrop = rememberLayerBackdrop(onDraw = paintBackdrop)
                // The app's own type and layout size, multiplied into the
                // density this window was given rather than put in place of it.
                //
                // `LocalDensity.current` here already carries whatever the phone
                // is set to — its font scale, its display size, the density of
                // the screen — so "Default" in Settings means "as the system has
                // it", and a phone set to large text keeps that instead of having
                // it taken back the moment UMtify draws a frame.
                //
                // Provided at the root, which is what makes the row live: every
                // dp, sp and font size under here is resolved through this object
                // at draw time, so the next frame after a change is already drawn
                // at the new size. Nothing here re-reads a preference on launch,
                // and nothing needs the process restarted.
                val systemDensity = LocalDensity.current
                val appFontScale by AppSettings.fontScale.collectAsStateWithLifecycle()
                val appDisplayScale by AppSettings.displayScale.collectAsStateWithLifecycle()
                val scaledDensity = remember(systemDensity, appFontScale, appDisplayScale) {
                    Density(
                        density = systemDensity.density * appDisplayScale,
                        fontScale = systemDensity.fontScale * appFontScale,
                    )
                }
                val lowRamDevice by AppSettings.isLowRamDevice.collectAsStateWithLifecycle()
                CompositionLocalProvider(
                    LocalOverscrollFactory provides iosOverscrollFactory,
                    LocalLiquidGlassEnabled provides liquidGlassEnabled,
                    LocalDynamicTheme provides (theme == ThemeMode.DYNAMIC),
                    LocalLowRamDevice provides lowRamDevice,
                    LocalAppBackdrop provides appBackdrop,
                    LocalDensity provides scaledDensity,
                ) {
                // The window's width, measured rather than asked for.
                //
                // `Configuration.screenWidthDp` is the wrong question here: in a
                // freeform or desktop window it can report the display rather
                // than the window it is actually in, and it lands a beat late
                // when that window is dragged. The layout downstream splits in
                // two on the strength of this number and sizes both halves from
                // it, so a stale one is a player pane sized for a window that no
                // longer exists and a page squeezed to a sliver to pay for it.
                // A measured constraint cannot be stale — it is the very width
                // the split is about to be laid out in.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // The cap on the floating bars is a physical width, but dp is
                    // the unit that stretches when the display size is set below
                    // 100%: a phone shrunk to 85% suddenly reports more dp than a
                    // tablet's limit, and its bars stop short of the page's edges
                    // instead of running to them. Counted back up by the same
                    // factor the density was counted down by, the limit stays the
                    // width it was drawn for at every scale.
                    BitChordApp(
                        windowWidth = maxWidth,
                        windowHeight = maxHeight,
                        floatingBarMaxWidth = FLOATING_BAR_MAX_WIDTH / appDisplayScale,
                        appBackdrop = appBackdrop,
                        controller = controller,
                        player = player,
                        onPlayerVisibilityChanged = { playerVisible = it },
                        onControllerNeeded = onControllerNeeded,
                        awaitController = awaitController,
                    )
                }
                }
            }
        }
    }

    /**
     * Requests a window refresh rate without forcing a display mode or
     * resolution. Android may still lower it for temperature, battery state or
     * hardware limits, which is why Settings describes this as a preference.
     */
    private fun applyPerformanceMode(enabled: Boolean, refreshRate: Int, composeView: View) {
        val supportedRefreshRate = composeView.display.resolvePerformanceRefreshRate(refreshRate)
        window.attributes = window.attributes.apply {
            preferredRefreshRate = if (enabled) supportedRefreshRate.toFloat() else 0f
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.setFrameRatePowerSavingsBalanced(!enabled)
            composeView.requestedFrameRate = if (enabled) {
                supportedRefreshRate.toFloat()
            } else {
                View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            }
        }
    }

    /**
     * The other half of the relay. This activity is `singleTask`, so once it is
     * running a second tap on the widget does not rebuild anything — it arrives
     * here, and [onCreate] never runs again.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Replaces what getIntent() returns, so the extra this consumes is the
        // one that just arrived and not the one the task was started with.
        setIntent(intent)
        PlayerDeepLink.consume(intent)
        JamInviteLink.consume(intent)
        MusicLink.consume(intent)
    }

    private var lastBackgroundSyncTime = 0L

    override fun onResume() {
        super.onResume()
        val appContext = applicationContext
        lifecycleScope.launch(Dispatchers.IO + CrashDiagnostics.handler("update-check")) {
            // Prefs read + directory listing + deletes: disk work that used
            // to run on the main thread on every resume.
            AppUpdater.cleanupOldUpdatesIfInstalled(appContext)
            AppUpdater.checkForUpdates(appContext, manual = false)
        }
        val now = System.currentTimeMillis()
        if (now - lastBackgroundSyncTime > 30_000L) {
            lastBackgroundSyncTime = now
            lifecycleScope.launch(Dispatchers.IO) {
                // Cold start fires onResume too: a full MediaStore scan
                // 1.2s in competed with Home's first load. Wait longer
                // and scan only when the dataset is actually stale
                // (Downloads.init already reconciles at startup).
                delay(5_000L)
                runCatching {
                    Downloads.reconcileIfStale(appContext)
                    LocalMediaRepository.refreshLocalMusic(appContext, onlyIfStale = true)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BitChordApp(
    /** The width of the window this is laid out in — see the call site. */
    windowWidth: Dp,
    /**
     * The window's height, measured the same way and for the same reason as
     * [windowWidth] — and needed alongside it for exactly one thing: telling
     * a portrait window apart from a landscape one. Width alone can't; a
     * big tablet's portrait width comfortably clears a phone's landscape
     * width, so the two-column player (see [landscapePlayerAvailable])
     * would fire in portrait too if it only ever asked about width.
     */
    windowHeight: Dp,
    /**
     * How wide the bars at the foot of the page may get, already corrected for
     * the app's display size — see the call site. Measured the same way as
     * [windowWidth] so the two are counted in the same dp and the bars can stop
     * short of a limit the page itself has already passed.
     */
    floatingBarMaxWidth: Dp,
    appBackdrop: LayerBackdrop,
    /** Bound above the theme so the dynamic scheme can read the current song. */
    controller: MediaController?,
    player: PlayerState,
    viewModel: MainViewModel = viewModel(),
    /** Reports Now Playing sheet visibility for refresh-rate scoping. */
    onPlayerVisibilityChanged: (Boolean) -> Unit = {},
    /** Requests the lazy PlaybackService bind; see the composition root. */
    onControllerNeeded: () -> Unit = {},
    /** Requests the bind and suspends until the session connects. */
    awaitController: suspend () -> MediaController? = { null },
) {
    val context = LocalContext.current
    val updateState by AppUpdater.state.collectAsState()
    UpdateDialog(
        state = updateState,
        onDismiss = { AppUpdater.dismiss() },
    )
    val clipboard = LocalClipboardManager.current
    val hazeState = remember { HazeState() }
    // Recording the backdrop layer costs a draw pass, so it only runs when a
    // liquid-glass surface (the nav bar or artwork-page back button) can sample it.
    val glassActive = LocalLiquidGlassEnabled.current && isGlassSupported()
    // "Reduce dynamic blur" keeps the glass bar's *shape* — the folding
    // now-playing-and-tabs component is a layout, not an effect, and dropping
    // back to the two stacked bars would be answering a question about material
    // with a different screen. What it drops is the sampling: the surfaces fill
    // solid (see [Modifier.liquidGlass]) and the whole-page layer recording
    // below goes with them, which is the part that costs a draw pass.
    val reduceDynamicBlur by AppSettings.effectiveReduceDynamicBlur.collectAsStateWithLifecycle()
    val glassSamplesBackdrop = glassActive && !reduceDynamicBlur
    // What folds [GlassNavBar] between its expanded and inline shapes. Held here
    // rather than inside the bar because the page's scroll is what drives it,
    // and the page is a sibling of the bar rather than a child.
    val navBarScroll = rememberFloatingTabBarScrollConnection()
    val selectedTabState = rememberSaveable { mutableIntStateOf(0) }
    var selectedTab by selectedTabState
    /**
     * Whether the player's sheet is up. The player is always a full-screen
     * take-over raised over the page, on every window size — the library
     * stays full-screen behind a mini player rather than losing a lane to a
     * permanent pane.
     */
    var showNowPlaying by remember { mutableStateOf(false) }
    LaunchedEffect(showNowPlaying) { onPlayerVisibilityChanged(showNowPlaying) }
    // Where the two ends of opening and closing the player meet: the mini
    // player's cover reports itself here, the sheet its offset, and the player
    // flies its artwork between them — see [PlayerDock].
    val playerDock = remember { PlayerDock() }
    // Who moves the player sheet when the app does rather than M3: a tap's
    // open, the pull up from the mini player, and every close — see
    // [PlayerSheetMotion].
    val playerSheetScope = rememberCoroutineScope { CrashDiagnostics.handler("playerSheet") }
    val playerSheetMotion = remember {
        PlayerSheetMotion(
            scope = playerSheetScope,
            dock = playerDock,
            shown = { showNowPlaying },
            setShown = { showNowPlaying = it },
        )
    }
    playerSheetMotion.windowInfo = LocalWindowInfo.current
    // "Reduce animation" keeps the player as it always was: M3's own slide up
    // and down, its own scrim and window animations, no pull from the mini
    // player and no artwork flying between the two. Everything below that
    // takes part in the docking asks for [activeDock] / this, never for the
    // dock or the motion directly.
    val reducePlayerMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val activeDock = playerDock.takeIf { !reducePlayerMotion }
    playerSheetMotion.flingVelocity = with(LocalDensity.current) { PLAYER_PULL_FLING_VELOCITY.toPx() }
    // How the app takes the player down, whatever for: a back press, or a page
    // opened from inside it. Set straight to false, the sheet left in one frame
    // on its window's own exit animation — the old fast drop, with a copy of the
    // artwork slipping down out of the mini player's cover after it.
    val dismissPlayer: () -> Unit = {
        if (reducePlayerMotion) showNowPlaying = false else playerSheetMotion.close()
    }
    // The far end of the relay from a widget's artwork. Cleared here rather than
    // where it was set, so the request is spent by being served — see
    // [PlayerDeepLink.handled]. The sheet itself is gated on there being a track,
    // so on a cold launch this simply arms it and it opens as the controller
    // connects.
    val openPlayerRequested by PlayerDeepLink.pending.collectAsStateWithLifecycle()
    LaunchedEffect(openPlayerRequested) {
        if (openPlayerRequested) {
            // The sheet is gated on a track, which only exists once the
            // (possibly restored) session is bound.
            onControllerNeeded()
            showNowPlaying = true
            PlayerDeepLink.handled()
        }
    }
    /**
     * What the in-app browser is open for, or null while it is closed —
     * signing in, or picking a channel in YouTube Music's own Accounts list.
     */
    val webSessionState = remember { mutableStateOf<WebSessionMode?>(null) }
    var webSession by webSessionState
    val showSettingsState = rememberSaveable { mutableStateOf(false) }
    var showSettings by showSettingsState
    // Replay: the page, the stories over it, and the share sheet over those.
    // Three states rather than one enum because they stack — the stories are
    // opened from the page and the share sheet from either, and closing one
    // has to reveal what it was opened from.
    var showReplay by rememberSaveable { mutableStateOf(false) }
    var showMixHub by rememberSaveable { mutableStateOf(false) }
    var showPlaylistsHub by rememberSaveable { mutableStateOf(false) }
    var seeAllShelf by remember { mutableStateOf<com.music.bitchord.data.model.HomeShelf?>(null) }
    // Library cards use the same Replay page as every other entry point, but
    // category cards ask it to start at their matching ranked section.
    var replayLandingPage by rememberSaveable { mutableStateOf(ReplayStoryPage.INTRO) }
    var replayStory by rememberSaveable { mutableStateOf<ReplayStoryPage?>(null) }
    var showReplayShare by rememberSaveable { mutableStateOf(false) }
    /** Which story card the share sheet is for, or null for the whole Replay. */
    var replaySharePage by rememberSaveable { mutableStateOf<ReplayStoryPage?>(null) }
    // Track which sub-screen was opened from Settings so AnimatedContent keeps
    // SettingsSheet mounted underneath and back navigation restores scroll.
    // null = no sub-screen overlay; non-null = that key is rendered as overlay.
    val settingsSubScreenState = rememberSaveable { mutableStateOf<String?>(null) }
    var settingsSubScreen by settingsSubScreenState
    val showAccountScrobblingState = rememberSaveable { mutableStateOf(false) }
    var showAccountScrobbling by showAccountScrobblingState
    var showSources by rememberSaveable { mutableStateOf(false) }
    var showExtensions by rememberSaveable { mutableStateOf(false) }
    var showListenTogether by rememberSaveable { mutableStateOf(false) }
    var showWearOs by rememberSaveable { mutableStateOf(false) }
    var showEqualizer by rememberSaveable { mutableStateOf(false) }
    // Where the equalizer was opened from. The player's shortcut sets this
    // and never enters Settings at all, so back can raise the player again
    // directly; the Settings row clears it, so back lands on the preserved
    // Settings page. Assigned at both entry points and reset on every pop
    // (see closeEqualizer), so a stale value can never misroute a later
    // visit. Saveable alongside showEqualizer so a restored equalizer
    // still knows where back goes.
    var equalizerFromPlayer by rememberSaveable { mutableStateOf(false) }
    // The one way out of the equalizer, shared by the top-bar arrow and
    // the system back handler so the two can never diverge. Player origin
    // re-raises the sheet with the same open every mini-player tap uses;
    // Settings origin just drops the overlay and reveals Settings beneath.
    val closeEqualizer: () -> Unit = {
        val fromPlayer = equalizerFromPlayer
        equalizerFromPlayer = false
        showEqualizer = false
        if (settingsSubScreen == "equalizer") settingsSubScreen = null
        if (fromPlayer) {
            if (reducePlayerMotion) showNowPlaying = true else playerSheetMotion.open()
        }
    }
    val showSpotifyCanvasAuthState = remember { mutableStateOf(false) }
    var showSpotifyCanvasAuth by showSpotifyCanvasAuthState

    // Hosted here rather than inside SourcesScreen so its frosted card has
    // something to blur: that screen is drawn inside the `hazeSource` subtree,
    // and a haze effect sampling the layer it is itself part of renders with no
    // background at all. Hosting it here also puts the scrim over the tab bar
    // and the mini player, like every other alert in the app.
    val editingSourceState = remember { mutableStateOf<SourceConfig?>(null) }
    var editingSource by editingSourceState
    val confirmJioSaavnState = remember { mutableStateOf(false) }
    var confirmJioSaavn by confirmJioSaavnState
    val editingPartyServerState = remember { mutableStateOf(false) }
    var editingPartyServer by editingPartyServerState
    val editingSignatureApiState = remember { mutableStateOf(false) }
    var editingSignatureApi by editingSignatureApiState
    var showHistory by remember { mutableStateOf(false) }
    var focusErroredDownloads by remember { mutableStateOf(false) }
    val likedPlaylistIds by viewModel.likedPlaylistIds.collectAsStateWithLifecycle()
    val savedPlaylists by viewModel.savedPlaylists.collectAsStateWithLifecycle()
    // The root reads only the derived count/error, distinct-filtered, so a
    // progress tick in Downloads.active does not recompose the whole app.
    // The full map is collected where it is actually drawn (the History
    // page below); the Downloads.active contract itself is unchanged.
    val downloadSummary by remember {
        com.music.bitchord.download.Downloads.active
            .map { active ->
                val count = active.values.count {
                    it is com.music.bitchord.download.DownloadState.Queued ||
                        it is com.music.bitchord.download.DownloadState.Running
                }
                val hasError = active.values.any {
                    it is com.music.bitchord.download.DownloadState.Failed
                }
                count to hasError
            }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(
        // Seeded from the current value so an already-running download
        // shows its badge on the first frame, as the direct collect did.
        initialValue = remember {
            val active = com.music.bitchord.download.Downloads.active.value
            val count = active.values.count {
                it is com.music.bitchord.download.DownloadState.Queued ||
                    it is com.music.bitchord.download.DownloadState.Running
            }
            val hasError = active.values.any {
                it is com.music.bitchord.download.DownloadState.Failed
            }
            count to hasError
        },
    )
    val activeDownloadsCount = downloadSummary.first
    val hasDownloadError = downloadSummary.second
    // Hoisted from its dialog below: whether a frosted alert is up decides
    // if the page records a haze source (see hazeRecording).
    val uploadConflict by com.music.bitchord.data.webdav.WebDavUploads.conflict
        .collectAsStateWithLifecycle()
    // A Library shelf's "Show all" — the shelf it was opened from, so its own
    // cards can be laid out again as a full-screen grid. See [LibraryGridPage].
    var libraryShowAll by remember { mutableStateOf<HomeShelf?>(null) }
    var detailActiveShelf by remember { mutableStateOf<HomeShelf?>(null) }
    var librarySortMenuOpen by remember { mutableStateOf(false) }
    val showLyricsSourcesState = remember { mutableStateOf(false) }
    var showLyricsSources by showLyricsSourcesState
    val showAppLanguageState = remember { mutableStateOf(false) }
    var showAppLanguage by showAppLanguageState
    val showTranslationLanguageState = remember { mutableStateOf(false) }
    var showTranslationLanguage by showTranslationLanguageState
    val showAccountSelectorState = remember { mutableStateOf(false) }
    var showAccountSelector by showAccountSelectorState
    val showListenBrainzLoginState = remember { mutableStateOf(false) }
    var showListenBrainzLogin by showListenBrainzLoginState
    val showWebDavEditorState = remember { mutableStateOf(false) }
    var showWebDavEditor by showWebDavEditorState
    val showSmbEditorState = remember { mutableStateOf(false) }
    var showSmbEditor by showSmbEditorState
    /**
     * Whether the download manager is open.
     *
     * Not [rememberSaveable]: the list behind it does not survive the process
     * either (see [com.music.bitchord.download.DownloadSession]), and a sheet
     * restored over an empty one would be a manager with nothing to manage.
     */
    val showDownloadManagerState = remember { mutableStateOf(false) }
    var showDownloadManager by showDownloadManagerState
    // Discord Rich Presence: its own page under Account & integrations, its own
    // full-screen sign-in, and one slot for whichever of its alerts is open.
    // The alerts live out here rather than on the page because their scrim has
    // to cover the tab bar and mini player, which are drawn after it.
    var showDiscord by remember { mutableStateOf(false) }
    var showSpotify by remember { mutableStateOf(false) }
    val showDiscordLoginState = remember { mutableStateOf(false) }
    var showDiscordLogin by showDiscordLoginState
    val showSpotifyLoginState = remember { mutableStateOf(false) }
    var showSpotifyLogin by showSpotifyLoginState
    val discordDialogState = remember { mutableStateOf<DiscordDialog?>(null) }
    var discordDialog by discordDialogState
    var songActions by remember { mutableStateOf<Song?>(null) }
    // The track whose title / artist / album / cover is being edited, or null
    // while the editor is shut. Separate from [songActions] because the menu
    // closes behind it — the editor is the next step, not a second sheet
    // stacked on the first.
    var editingSong by remember { mutableStateOf<Song?>(null) }
    var showLyricsOffset by remember { mutableStateOf(false) }
    // Player More-options quick buttons: the same selectors Settings opens.
    var showPlayerInterfacePicker by remember { mutableStateOf(false) }
    var showSeekbarStylePicker by remember { mutableStateOf(false) }
    /**
     * Whether the track menu that is up was opened from the player.
     *
     * Its copy of the menu carries rows nothing else offers — a sleep timer,
     * the track log, share — and until now "opened from the player" and "the
     * player is on screen" were the same sentence, because the player was a
     * sheet and nothing else could be up behind it. On a tablet the player is
     * never *the* thing on screen: it is always beside whatever is, so the
     * question has to be answered by whoever opened the menu.
     */
    var menuFromPlayer by remember { mutableStateOf(false) }
    /**
     * Whether the player's track menu should open on the sleep-timer choices
     * instead of its row list. The action bar's moon has no timer of its own:
     * it opens the same menu the three dots do, one step further in.
     */
    var songMenuStartsWithSleepTimer by remember { mutableStateOf(false) }
    /**
     * The row or card that was held to open the track menu, or null when it
     * was opened any other way. Non-null lifts that item into
     * [HeldContextMenu]; null keeps the bottom sheet — which is what the ⋮ on
     * the very same row still opens.
     */
    var songMenuOrigin by remember { mutableStateOf<HeldItem?>(null) }
    /** Holding a row anywhere but the player — the menu without the player's rows. */
    val openSongMenu: (Song) -> Unit = { song ->
        menuFromPlayer = false
        songMenuStartsWithSleepTimer = false
        songMenuOrigin = LongPressOrigin.consume()
        songActions = song
    }
    // Whether the player's album/artist lookup (below, for the current track)
    // is still in flight — read by the long-press sheet so it can show a
    // loading row instead of the two just being absent while it waits.
    var linksLoading by remember { mutableStateOf(false) }
    // Which track the playlist picker is adding, or null when it's closed.
    // Separate from [songActions] so the menu can close behind it — the picker
    // is the next step, not a second sheet stacked on the first.
    val playlistTargetState = remember { mutableStateOf<Song?>(null) }
    var playlistTarget by playlistTargetState
    /** Songs selected on an album/playlist page, waiting for a destination playlist. */
    val playlistSongsTargetState = remember { mutableStateOf<List<Song>?>(null) }
    var playlistSongsTarget by playlistSongsTargetState
    /** Playlist page being cloned, or null when the clone dialog is shut. */
    val cloneTargetState = remember { mutableStateOf<DetailPage?>(null) }
    var cloneTarget by cloneTargetState
    // The picker opened from the Library tab, where there is no track and
    // creating the playlist is the whole errand.
    val creatingPlaylistState = remember { mutableStateOf(false) }
    var creatingPlaylist by creatingPlaylistState
    val showSpotifyImportDialogState = remember { mutableStateOf(false) }
    var showSpotifyImportDialog by showSpotifyImportDialogState
    val addSongsTargetPageState = remember { mutableStateOf<DetailPage?>(null) }
    var addSongsTargetPage by addSongsTargetPageState
    // Which album or playlist the collection menu is open on, or null when it
    // is shut. One slot for every surface that can open it — the shelves on
    // three tabs, the search rows, the artist page's carousels, the release
    // page's own overflow — because only one of them can be held at a time.
    val browseActionsState = remember { mutableStateOf<BrowseTarget?>(null) }
    var browseActions by browseActionsState
    /** The card held to open [browseActions] — see [songMenuOrigin]. */
    val browseMenuOriginState = remember { mutableStateOf<HeldItem?>(null) }
    var browseMenuOrigin by browseMenuOriginState
    /** Rename asked for from the popup, which hands it on to the sheet's form. */
    val browseRenameInSheetState = remember { mutableStateOf(false) }
    var browseRenameInSheet by browseRenameInSheetState
    /** The playlist being rearranged, or null when the reorder sheet is shut. */
    val reorderTargetState = remember { mutableStateOf<UserPlaylist?>(null) }
    var reorderTarget by reorderTargetState
    /** Its entries as YouTube has them now — fetched fresh when the sheet opens. */
    val reorderEntriesState = remember { mutableStateOf<UiState<List<Song>>>(UiState.Loading) }
    var reorderEntries by reorderEntriesState
    val reorderSavingState = remember { mutableStateOf(false) }
    var reorderSaving by reorderSavingState
    /** Holding an album or playlist: the popup when it was a hold, else the sheet. */
    val openBrowseMenu: (BrowseTarget) -> Unit = { target ->
        browseMenuOrigin = LongPressOrigin.consume()
        browseRenameInSheet = false
        browseActions = target
    }
    val autoplay by AppSettings.autoplay.collectAsStateWithLifecycle()
    // Both halves of the timer: a countdown lives in [SleepTimer.minutes], a
    // pause-on-track-end in [SleepTimer.afterTrack]. Either one lights the key.
    val sleepTimerMinutes by SleepTimer.minutes.collectAsStateWithLifecycle()
    val sleepTimerAfterTrack by SleepTimer.afterTrack.collectAsStateWithLifecycle()
    val sleepTimerActive = sleepTimerMinutes != null || sleepTimerAfterTrack
    val partyState by ListenTogether.state.collectAsStateWithLifecycle()
    // PartySync lives in the playback service; joining a party is a
    // playback interaction, so it requests the lazy bind.
    LaunchedEffect(partyState.inParty) {
        if (partyState.inParty) onControllerNeeded()
    }
    // The same answer the playback service acts on, rather than a second one
    // derived here — see [autoplayEnabledFor]. Drawing the local preference in
    // a party made the toggle lie in both directions: a listener whose own
    // switch was on sat under "AutoPlay on" in a party that had it off, got no
    // suggestions, and pressing the button appeared to do nothing, because it
    // turned the party's setting on while the label already said so.
    val autoplayEnabled = autoplayEnabledFor(partyState, autoplay)
    val listenBrainzToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()
    // Set each time the search tab is tapped, which SearchScreen uses as a
    // signal to focus the input field.
    var searchFocusRequested by remember { mutableStateOf(false) }
    val searchFieldFocus = remember { FocusRequester() }
    var lastSearchTabTapMs by remember { mutableLongStateOf(0L) }
    // One tab handler across the whole app.
    val onTabSelected: (Int) -> Unit = { index ->
        val wasOnExplore = index == TAB_EXPLORE &&
            selectedTab == TAB_EXPLORE &&
            !showSettings &&
            !showAccountScrobbling &&
            !showSources &&
            !showListenTogether &&
            !showWearOs &&
            !showEqualizer &&
            !showReplay &&
            settingsSubScreen == null &&
            !showHistory &&
            libraryShowAll == null &&
            viewModel.selectedMoodGenre.value == null &&
            viewModel.detailStack.value.isEmpty()
        val nowMs = System.currentTimeMillis()
        val isSearchDoubleTap = index == TAB_EXPLORE && (nowMs - lastSearchTabTapMs) <= 300L
        lastSearchTabTapMs = if (index == TAB_EXPLORE) nowMs else 0L
        // Offline (Offline Mode on, or no connection), the Search button
        // bypasses Explore completely and lands directly on the active
        // offline search input; online it opens Explore first, exactly as
        // before. See resolveTabTap.
        val targetTab = resolveTabTap(
            tapped = index,
            selectedTab = selectedTab,
            isOffline = AppSettings.isOffline,
            exploreRetap = wasOnExplore,
            searchDoubleTap = isSearchDoubleTap,
        )

        viewModel.clearDetail()
        viewModel.closeMoodGenre()
        // A tab tap always lands on that tab's root. The hub / see-all
        // flags are Home-tab overlays; leaving them set trapped the
        // listener in the hub — tapping Home (or leaving and returning)
        // re-rendered Playlists/Mixes instead of Home, with system back
        // the only way out.
        showMixHub = false
        showPlaylistsHub = false
        seeAllShelf = null
        showSettings = false
        showAccountScrobbling = false
        showSources = false
        showListenTogether = false
        showWearOs = false
        showEqualizer = false
        showReplay = false
        settingsSubScreen = null
        showHistory = false
        libraryShowAll = null
        selectedTab = targetTab

        // Landing on the active search screen — re-tap/double-tap online, or
        // the Search button at all while offline — resets/focuses the field
        // (FocusRequester in the top bar) and opens the soft keyboard.
        if (targetTab == TAB_SEARCH) {
            viewModel.onQueryChange("")
            searchFocusRequested = true
        }
    }
    // Invalidates an in-flight radio lookup when a later play request wins.
    var playRequestGeneration by remember { mutableIntStateOf(0) }
    // Title of a Home card whose queue is still resolving over the
    // network; Home shows it as a loading pill so the tap answers at
    // once instead of looking ignored until playback starts.
    var pendingHomeTapTitle by remember { mutableStateOf<String?>(null) }
    // Starting radio from the item already playing must not replace that media
    // item just to add UI metadata. This temporary label covers that seed; all
    // following radio items carry radioName in their MediaItem extras.
    var activeRadioSeed by remember { mutableStateOf<Pair<String, String>?>(null) }

    // The modal player owns light status glyphs and its own contrast scrim.
    // Every surface is dark, so the glyphs are always the light ones.
    val onboardingComplete by AppSettings.onboardingComplete.collectAsStateWithLifecycle()
    // Held through the slide away as well, so the glyphs don't turn dark over
    // the mesh while it is still on its way off the screen.
    val onboardingShown = remember { MutableTransitionState(!onboardingComplete) }
    onboardingShown.targetState = !onboardingComplete
    SystemBarIcons(dark = false)


    // Home has two faces and the device decides which: no network takes it
    // offline by itself, and Settings can ask for the offline one while there is
    // a network to use. Either way the feed is read off disk, so the online one
    // is never even tried — there is no error to show underneath this page.
    val internetAvailable by AppSettings.internetAvailable.collectAsStateWithLifecycle()
    val offlineModeEnabled by AppSettings.offlineModeEnabled.collectAsStateWithLifecycle()
    val showOfflineHome = !internetAvailable || offlineModeEnabled
    // Hoisted in the view model, so the hub keeps its segment across detail
    // pages, tab switches, playback, deletions, and refreshes.
    // Read on the way in rather than once: a download that finished while the
    // listener was on another tab is on this page the moment they come back.
    LaunchedEffect(showOfflineHome, selectedTab) {
        if (showOfflineHome && (selectedTab == TAB_HOME || selectedTab == TAB_LIBRARY)) {
            viewModel.loadOfflineHome()
        } else if (!showOfflineHome && selectedTab == TAB_HOME) {
            if (viewModel.home.value !is UiState.Success) {
                viewModel.loadHome()
            }
        }
    }
    // Covers that failed while offline are not dead, just unreachable:
    // forget the failures when connectivity returns so rows retry them
    // (and advance past the ones that genuinely 404).
    LaunchedEffect(internetAvailable) {
        if (internetAvailable) {
            com.music.bitchord.ui.components.FailedArtworkCache.clear()
        }
    }
    // Switching Offline Mode on by hand — in Settings or the profile
    // selector — lands on Offline Home (Listen Now) from wherever the
    // listener was, closing detail/Settings/overlays and bringing the Now
    // Playing sheet down if it was up for a track that needs the network
    // (the service is stopping or advancing past that track at the same
    // moment; see PlaybackService.pruneQueueToOffline). Losing the
    // connection is not this effect: it keys on the manual switch only, so
    // a dropped network never yanks the listener off their page, and
    // switching back off keeps the current tab. The previous value starts
    // at the current one, so a cold start already in Offline Mode is not
    // treated as a fresh toggle.
    var previousOfflineModeEnabled by rememberSaveable {
        mutableStateOf(offlineModeEnabled)
    }
    LaunchedEffect(offlineModeEnabled) {
        val transition = resolveOfflineToggleTransition(
            // Only the listener's own switch navigates; a dropped
            // connection flipping the same flow must not yank them
            // off their page (the service still prunes/gates).
            manualToggle = AppSettings.isManualOfflineMode.value,
            enabled = offlineModeEnabled,
            wasEnabled = previousOfflineModeEnabled,
            selectedTab = selectedTab,
            detailOpen = viewModel.detailStack.value.isNotEmpty(),
            settingsOpen = showSettings || settingsSubScreen != null ||
                showAccountScrobbling || showSources || showListenTogether ||
                showWearOs || showEqualizer || showAccountSelector,
            playerOpen = showNowPlaying,
            currentTrackOnline = player.song?.let { song ->
                song.localUri.isNullOrBlank() && song.localPath.isNullOrBlank() &&
                    !song.videoId.startsWith("local:") &&
                    !song.videoId.startsWith("file://") &&
                    !song.videoId.startsWith("content://")
            },
        )
        previousOfflineModeEnabled = offlineModeEnabled
        if (transition.navigateToOfflineHome) {
            if (transition.dismissPlayer) dismissPlayer()
            if (transition.clearDetail) {
                viewModel.clearDetail()
                viewModel.closeMoodGenre()
            }
            if (transition.closeSettingsAndOverlays) {
                showSettings = false
                settingsSubScreen = null
                showAccountScrobbling = false
                showSources = false
                showListenTogether = false
                showWearOs = false
                showEqualizer = false
                showAccountSelector = false
            }
            showReplay = false
            replayStory = null
            showReplayShare = false
            showHistory = false
            libraryShowAll = null
            songActions = null
            browseActions = null
            // Download/playlist/web overlays hold live provider
            // jobs; they close with everything else instead of
            // resolving formats over Offline Home.
            showDownloadManager = false
            playlistTarget = null
            creatingPlaylist = false
            webSession = null
            selectedTab = transition.targetTab
            if (transition.refreshOfflineHome) viewModel.loadOfflineHome()
        } else if (!offlineModeEnabled && !AppSettings.isOffline) {
            if (viewModel.home.value !is UiState.Success) {
                viewModel.loadHome()
            }
        }
    }

    val selectedMoodGenre by viewModel.selectedMoodGenre.collectAsStateWithLifecycle()
    // (play request, row index) while a Most Played tap resolves its
    // selected entry; held as the state object so async completions
    // clear exactly their own request.
    val mostPlayedResolvingState = remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val signedIn by viewModel.signedIn.collectAsStateWithLifecycle()
    val incomingJamInvite by JamInviteLink.pending.collectAsStateWithLifecycle()
    var activeJamInviteCode by rememberSaveable { mutableStateOf<String?>(null) }
    var activeJamInviteServer by rememberSaveable { mutableStateOf<String?>(null) }

    // An invite is navigation and an action: reveal the Jam settings page now,
    // then let that page join once an account is available. Keeping the code
    // here lets a sign-in round trip return to the invite it started from.
    LaunchedEffect(incomingJamInvite) {
        val invite = incomingJamInvite ?: return@LaunchedEffect
        activeJamInviteCode = invite.code
        activeJamInviteServer = invite.serverUrl
        dismissPlayer()
        showReplay = false
        replayStory = null
        showReplayShare = false
        showAccountScrobbling = false
        showSources = false
        showEqualizer = false
        showHistory = false
        showDiscord = false
        showSpotify = false
        libraryShowAll = null
        viewModel.clearDetail()
        webSession = null
        showSettings = true
        showListenTogether = true
        JamInviteLink.handled()
    }
    LaunchedEffect(signedIn, activeJamInviteCode) {
        if (signedIn && activeJamInviteCode != null) {
            showSettings = true
            showListenTogether = true
        }
    }
    val account by viewModel.account.collectAsStateWithLifecycle()
    val selectedChannelName by viewModel.selectedChannelName.collectAsStateWithLifecycle()
    val googleAccounts by viewModel.googleAccounts.collectAsStateWithLifecycle()
    val activeAccountId by viewModel.activeAccountId.collectAsStateWithLifecycle()
    val activeProfileId by viewModel.activeProfileId.collectAsStateWithLifecycle()
    val detailStack by viewModel.detailStack.collectAsStateWithLifecycle()
    val detail = detailStack.lastOrNull()
    // Local Music, Downloads and the other device folders draw as release
    // pages, but they have no artwork to wash the top inset in, so they keep
    // the plain bar; their top bar trades the overflow for a sort-and-view
    // menu, and keeps the account photo.
    //
    // A downloaded playlist's page is under `local:` too and is none of that: it
    // has a cover and a track list, so it takes the bar every other release page
    // takes — as does an album or artist opened out of a folder. Hence the
    // folder question rather than the prefix.
    val isLocalDetail = detail?.browseId.isDeviceFolder()
    // An album or playlist page: the one whose top bar carries its search,
    // sort and overflow controls.
    val isReleaseDetail = detail != null && !isLocalDetail && detail.type != BrowseType.ARTIST
    // Not keyed on the browse id and not remembered here: each page's choice
    // lives in AppSettings keyed by that page — Spotify-style, one playlist's
    // order never imposes itself on another, and every page keeps its own
    // across visits.
    val detailSongSorts by AppSettings.detailSongSorts.collectAsStateWithLifecycle()
    val songSort = detail?.browseId?.let { detailSongSorts[it] } ?: SongSort.DEFAULT
    val songSortMenuOpenState = remember { mutableStateOf(false) }
    var songSortMenuOpen by songSortMenuOpenState
    // A device folder's equivalents — its sort and whether it is a grid —
    // kept apart for Downloads and shared by every other folder, as they
    // always were. Up here because both the page and the top bar's menu read
    // them.
    val downloadedMusicSort by AppSettings.downloadedMusicSort.collectAsStateWithLifecycle()
    val localMusicSort by AppSettings.localMusicSort.collectAsStateWithLifecycle()
    val downloadedMusicViewType by AppSettings.downloadedMusicViewType.collectAsStateWithLifecycle()
    val localMusicViewType by AppSettings.localMusicViewType.collectAsStateWithLifecycle()
    val folderSortOf: (String) -> LocalMusicSort = { id ->
        if (id == "local:downloads") downloadedMusicSort else localMusicSort
    }
    val folderViewTypeOf: (String) -> LibraryViewType = { id ->
        if (id == "local:downloads") downloadedMusicViewType else localMusicViewType
    }
    val folderMenuOpenState = remember { mutableStateOf(false) }
    var folderMenuOpen by folderMenuOpenState
    // Whether the open release page's filter box is up. Held out here with the
    // sort control because the button that opens it sits in the top bar beside
    // it, and reset with the page so a filter never follows you to the next one.
    var detailSearching by rememberSaveable(detail?.browseId) { mutableStateOf(false) }
    // Which tracks are being held on YouTube's own upload, so the player's menu
    // offers the way back out of a revert rather than the revert again.
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()

    // Settings has no tab of its own — it sits on top of whatever tab was
    // selected. A pushed album/artist page (from the player, search, etc.)
    // should surface above it rather than being hidden behind it.
    LaunchedEffect(detail) { if (detail != null) showSettings = false }
    LaunchedEffect(detail?.browseId) { detailActiveShelf = null }
    LaunchedEffect(showSettings) {
        if (!showSettings) {
            showAccountScrobbling = false
            showSpotify = false
        }
    }

    // The Downloads page is a snapshot of the folder, taken when it was opened.
    // Saving a track or deleting one while it is on screen changes what belongs
    // on it — and now that the page groups by artist and album, a stale list is
    // stale counts and a missing row in three places rather than one. So it is
    // taken again whenever the record of what's on disk changes.
    val savedDownloads by Downloads.saved.collectAsStateWithLifecycle()
    val offlineStarRecords by OfflineStarStore.records.collectAsStateWithLifecycle()
    val localMusicFolderUri by AppSettings.localMusicFolderUri.collectAsStateWithLifecycle()
    val localMusicCustomFolders by AppSettings.localMusicCustomFolders.collectAsStateWithLifecycle()
    val filterNonMusicAudio by AppSettings.filterNonMusicAudio.collectAsStateWithLifecycle()
    val webdavUrl by AppSettings.webdavUrl.collectAsStateWithLifecycle()
    val smbHost by AppSettings.smbHost.collectAsStateWithLifecycle()
    val librarySort by AppSettings.librarySort.collectAsStateWithLifecycle()
    // The releases those files were asked for as — read here rather than in the
    // page so the Downloads folder recomposes when one is added, the same way it
    // does when a file is.
    val savedCollections by Downloads.collections.collectAsStateWithLifecycle()
    // The playlists and albums among them, for the Library page's On Device
    // shelf. Read off both records: the collection record is what says a
    // release was downloaded whole, and what is on disk is what says it still
    // has anything left to open.
    val downloadedReleases = remember(savedCollections, savedDownloads) {
        Downloads.savedReleases()
    }
    // Playlists imported without (or instead of) a YouTube Music account live
    // in the app's own store, and sit on the same shelf as the downloaded ones.
    val localPlaylists by com.music.bitchord.data.spotify.LocalPlaylistStore.playlists.collectAsStateWithLifecycle()
    val localPlaylistItems = localPlaylists.map { playlist ->
        ShelfItem(
            title = playlist.title,
            subtitle = stringResource(R.string.local_playlist_subtitle, playlist.songs.size),
            thumbnailUrl = playlist.songs.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl,
            videoId = null,
            browseId = playlist.browseId,
        )
    }
    // What a browse id is recorded under in Downloads.collections, when it names
    // a release downloaded whole — see BrowseTarget.downloadId. A downloaded
    // playlist's own page and its card both carry the id under the
    // `local:playlist:` prefix; a release still reachable by its real id (an
    // album's own page, a search hit) is looked up directly under that instead.
    val downloadIdFor: (String?) -> String? = { id ->
        id?.let { Downloads.recordIdOf(it) ?: it }?.takeIf { it in savedCollections }
    }
    LaunchedEffect(savedDownloads, savedCollections, offlineStarRecords, detail?.browseId) {
        val openPage = detail ?: return@LaunchedEffect
        val open = openPage.browseId
        // A downloaded playlist's page is a snapshot of the same folder and goes
        // stale for the same reasons — and it is the one page a delete can empty
        // out entirely, which is worth saying rather than leaving rows behind
        // that play nothing.
        // An album or artist out of one of those folders goes stale with it.
        val folder = LocalGroups.folderOf(open) ?: open
        if (openPage.songs !is UiState.Loading &&
            (folder == "local:downloads" || folder == CACHE_FOLDER_BROWSE_ID || open == OFFLINE_STAR_BROWSE_ID ||
                Downloads.recordIdOf(open) != null ||
                com.music.bitchord.data.spotify.LocalPlaylistStore.getPlaylist(open) != null)
        ) {
            viewModel.reloadLocalDetail(open)
        }
    }
    LaunchedEffect(localMusicFolderUri, localMusicCustomFolders, filterNonMusicAudio) {
        val open = detail?.browseId
        if (open == "local:all" || LocalGroups.folderOf(open) == "local:all") {
            viewModel.reloadLocalDetail(open!!)
        }
    }
    LaunchedEffect(webdavUrl) {
        if (detail?.browseId == com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID) {
            viewModel.reloadLocalDetail(com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID)
        }
    }
    LaunchedEffect(smbHost) {
        if (detail?.browseId == com.music.bitchord.data.smb.SmbConfig.BROWSE_ID) {
            viewModel.reloadLocalDetail(com.music.bitchord.data.smb.SmbConfig.BROWSE_ID)
        }
    }
    // A resume in a party is performed on the instant the server schedules, not
    // when it was pressed, and nothing about the player moves in between — so
    // the transport spends that round trip drawn as though the tap never landed.
    // Folded into the buffering flag every play button already answers to, since
    // to a listener the two are the same fact: it is coming, wait.
    val awaitingPartyStart by ListenTogether.awaitingStart.collectAsStateWithLifecycle()
    val playPauseBusy = player.isLoading || awaitingPartyStart
    // Listening in a party whose host has taken the controls. Read once here
    // and handed to every surface, so the player, the mini player and the glass
    // bar can never disagree about whether this device may drive the music.
    val controlsLocked = partyState.controlsLocked
    var queueNotice by remember { mutableStateOf<QueueActionNotice?>(null) }
    var queueNoticeId by remember { mutableIntStateOf(0) }
    val showQueueNotice: (String) -> Unit = { message ->
        queueNoticeId += 1
        queueNotice = QueueActionNotice(queueNoticeId, message)
    }
    LaunchedEffect(queueNotice?.id) {
        val shown = queueNotice ?: return@LaunchedEffect
        delay(3_000)
        if (queueNotice?.id == shown.id) queueNotice = null
    }
    // Why a control did nothing, on the same strip above the mini player that
    // already answers "added to queue". Reached from every surface that had a
    // control taken away — see [ListenTogether.State.controlsLocked].
    val hostOnlyMessage = stringResource(R.string.listen_together_host_only_notice)
    val showHostOnlyNotice: () -> Unit = { showQueueNotice(hostOnlyMessage) }

    /**
     * Whether the host has taken the music, and say so if they have.
     *
     * Every way the app starts or reorders playback funnels through one of the
     * lambdas below, and each asks this first. Checked here rather than left to
     * the player: the service refuses these actions anyway, but by then the tap
     * has already been half-applied — a queue swapped with nothing to play it,
     * or a resume of whatever the party was on — which is what a listener saw
     * as the music flickering on and off.
     */
    val refusedByHost: () -> Boolean = {
        val locked = ListenTogether.state.value.controlsLocked
        if (locked) showHostOnlyNotice()
        locked
    }

    /**
     * The one play/pause every surface presses.
     *
     * In a locked party this still works — it stops and starts *this* device
     * without touching the party, which is the whole of what a listener is
     * left with. The exception is a party that is itself paused: there is
     * nothing to join and nothing to hold out of, so the tap says why instead
     * of starting a second of audio that [PartySync] then has to stop.
     */
    val toggleScope = rememberCoroutineScope { CrashDiagnostics.handler("toggle") }
    val togglePlayPause: () -> Unit = {
        val bound = controller
        if (bound != null) {
            val party = ListenTogether.state.value
            if (party.controlsLocked && !party.playback.isPlaying && !bound.isPlaying) {
                showHostOnlyNotice()
            } else if (bound.isPlaying) {
                bound.pause()
            } else {
                bound.play()
            }
        } else {
            // First interaction before the lazy bind: connect (restoring
            // the persisted queue in service creation), then toggle the
            // restored session instead of dropping the tap.
            toggleScope.launch {
                val c = awaitController() ?: return@launch
                val party = ListenTogether.state.value
                if (party.controlsLocked && !party.playback.isPlaying && !c.isPlaying) {
                    showHostOnlyNotice()
                } else if (c.isPlaying) {
                    c.pause()
                } else {
                    c.play()
                }
            }
        }
    }
    val shuffleEnabled by QueueShuffle.enabled.collectAsStateWithLifecycle()
    val preferMusicOnly by AppSettings.preferMusicOnly.collectAsStateWithLifecycle()
    // A conversion is deliberately scoped to the current listening session.
    // Keeping the complete original row here lets Revert restore the exact
    // video upload, including its title and playlist identity, rather than
    // trying to reconstruct it from the catalogue match.
    var convertedFromVideo by remember { mutableStateOf<Song?>(null) }
    var convertedAudioId by remember { mutableStateOf<String?>(null) }
    var switchingAudioVersion by remember { mutableStateOf(false) }
    // Revert is an explicit choice for this occurrence of the track. Without
    // remembering it, the automatic preference would see the restored video
    // as a fresh item and immediately convert it again.
    var keepVideoId by remember { mutableStateOf<String?>(null) }
    // Optimistically updated track for instant UI updates when switching versions
    var optimisticVersionSong by remember { mutableStateOf<Song?>(null) }
    // Track whether alternate (film/video vs release/audio) version exists for current track
    var hasAlternateVersion by remember { mutableStateOf(false) }

    // Lyrics follow whatever is playing; duration lands a beat after the track.
    // Keyed on the lyric settings too, so turning a source on or off applies to
    // the track already playing rather than only the next one.
    val syncedLyricsEnabled by AppSettings.syncedLyrics.collectAsStateWithLifecycle()
    val lyricsSources by AppSettings.lyricsSources.collectAsStateWithLifecycle()
    LaunchedEffect(player.song?.videoId, player.durationMs, syncedLyricsEnabled, lyricsSources) {
        player.song?.let {
            viewModel.loadLyrics(
                it.videoId,
                it.title,
                it.artist,
                // The player's own length, and the catalogue's where it has
                // none yet. Paused, ExoPlayer never finishes preparing the
                // track it was skipped to, so it reports no duration at all —
                // and a lookup that waits for one waits for ever, which left
                // the lyrics of a paused track loading until it was played.
                player.durationMs.takeIf { ms -> ms > 0L } ?: it.durationMillis(),
                it.albumName,
                it.localUri,
            )
        }
    }

    val homeListState = rememberLazyListState()
    // The offline Home is a second feed rather than the same one redrawn, and
    // the crossfade between them composes both for a moment — one list state
    // cannot be attached to two.
    val offlineHomeListState = rememberLazyListState()
    val exploreListState = rememberLazyListState()
    val moodGenreListState = rememberLazyListState()
    val libraryListState = rememberLazyListState()
    val historyListState = rememberLazyListState()
    val libraryShowAllGridState = rememberLazyGridState()
    val searchListState = rememberLazyListState()
    val currentListState = when (selectedTab) {
        TAB_HOME -> homeListState
        TAB_EXPLORE -> if (selectedMoodGenre == null) exploreListState else moodGenreListState
        TAB_LIBRARY -> libraryListState
        else -> searchListState
    }

    // Pull-to-refresh: the drag lives with the feed, but the indicator is the
    // line under the top bar, so the state has to be visible to both.
    val homePull = rememberPullToRefreshState()
    val explorePull = rememberPullToRefreshState()
    val libraryPull = rememberPullToRefreshState()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val currentFeed = when {
        showSettings || showAccountScrobbling || detail != null -> null
        selectedTab == TAB_HOME -> MainViewModel.Feed.HOME
        selectedTab == TAB_EXPLORE -> MainViewModel.Feed.EXPLORE
        selectedTab == TAB_LIBRARY -> MainViewModel.Feed.LIBRARY
        else -> null
    }
    // The lead shelf is listening history, so opening Home after playing
    // something is exactly when it needs re-fetching.
    LaunchedEffect(currentFeed) {
        if (currentFeed == MainViewModel.Feed.HOME) viewModel.onHomeShown()
        // Likewise for Library: a playlist created or a song liked since it
        // was last fetched is a change to exactly this page.
        if (currentFeed == MainViewModel.Feed.LIBRARY) viewModel.onLibraryShown()
        if (currentFeed == MainViewModel.Feed.EXPLORE) viewModel.onExploreShown()
    }

    val currentPull = when (currentFeed) {
        MainViewModel.Feed.HOME -> homePull
        MainViewModel.Feed.EXPLORE -> explorePull
        MainViewModel.Feed.LIBRARY -> libraryPull
        null -> null
    }
    val scrolled by remember(currentListState) {
        derivedStateOf {
            currentListState.firstVisibleItemIndex > 0 ||
                currentListState.firstVisibleItemScrollOffset > 24
        }
    }

    // A pushed album/artist/playlist page has a large header of its own — the
    // sleeve, or an artist's photo running edge to edge — which owns the title
    // until it is scrolled away, exactly as a tab's big heading does. The state
    // is hoisted because the bar lives beside that page rather than inside it,
    // and is rebuilt per page: pushing a second one must not inherit the
    // first's scroll offset.
    // As [detailListState], for Replay: its own large heading owns the title
    // until it is scrolled away, and the bar lives out here rather than on the
    // page. Rebuilt per opening so reopening starts at the top.
    val replayListState = remember(showReplay, replayLandingPage) { LazyListState() }
    val replayScrolled by remember(replayListState) {
        derivedStateOf {
            replayListState.firstVisibleItemIndex > 0 ||
                replayListState.firstVisibleItemScrollOffset > 24
        }
    }

    // AnimatedContent keeps the outgoing page composed during its fade. A
    // single state remembered from only the *current* detail id is therefore
    // handed to both the outgoing and incoming LazyColumns for that interval.
    // Compose lazy state is one-layout state: sharing it between those lists
    // can leave the incoming album attached to the disappearing artist/grid
    // layout and unable to consume scroll gestures. Keep one state per page
    // while it is on the navigation stack instead.
    val detailListStates = remember { mutableMapOf<String, LazyListState>() }
    val detailListState = detail?.browseId?.let { browseId ->
        detailListStates.getOrPut(browseId) { LazyListState() }
    } ?: remember { LazyListState() }
    // A device folder's tab and selection, kept the same way and for the same
    // reason: an album opened from the folder replaces its page until Back.
    // An album/playlist page's track selection lives in the same map under a
    // prefixed key, so it cannot collide with a folder state for the page.
    val localFolderStates = remember { mutableMapOf<String, LocalFolderState>() }
    // The one gate and the one state lookup for release track selection,
    // shared by the page (which draws the bar and the row ticks) and by the
    // root sheets (whose header overflow offers Select songs): albums and
    // playlists — YouTube, Spotify-synced and local/custom alike — but not
    // a device folder, which has its own selection, and not a release
    // downloaded whole, whose tracks are already in Music/UMtify. Explicitly
    // typed: a remembered/inferred lambda ending in a safe-call or a value
    // has bitten this file's CI before.
    val releaseSelectionFor: (DetailPage, Boolean) -> LocalFolderState? = { page, isFolder ->
        if (releaseSelectionAllowed(
                type = page.type,
                isFolder = isFolder,
                isDownloadedRecord = Downloads.recordIdOf(page.browseId) != null,
            )
        ) {
            localFolderStates.getOrPut(RELEASE_SELECTION_PREFIX + page.browseId) {
                LocalFolderState()
            }
        } else {
            null
        }
    }
    val formatPickerSongState = remember { mutableStateOf<Pair<Song, Set<String>>?>(null) }
    var formatPickerSong by formatPickerSongState
    /** A selected-tracks batch awaiting its quality choice: tracks to fetch,
     *  how many selected were already on the device, and the album/playlist
     *  they were picked from (for grouping in Downloads). */
    val batchPickerState = remember {
        mutableStateOf<Triple<List<Song>, Int, DownloadTarget?>?>(null)
    }
    var batchPicker by batchPickerState
    // The format/batch sheets are declared after the offline
    // transition effect above, so they get their own: switching
    // Offline Mode on dismisses them, ending their provider jobs
    // instead of leaving a live picker over Offline Home.
    LaunchedEffect(offlineModeEnabled) {
        if (offlineModeEnabled) {
            formatPickerSong = null
            batchPicker = null
        }
    }
    LaunchedEffect(detailStack.map { it.browseId }) {
        val open = detailStack.mapTo(HashSet()) { it.browseId }
        detailListStates.keys.retainAll(open)
        // Selection states are keyed by the prefixed page id, folder states
        // by the bare one: retaining only bare ids pruned a page's selection
        // on the next stack change, while its page was still open under the
        // one just pushed.
        localFolderStates.keys.retainAll { key ->
            key in open || key.removePrefix(RELEASE_SELECTION_PREFIX) in open
        }
    }
    val detailTitleDrop = with(LocalDensity.current) { DETAIL_TITLE_DROP.toPx() }
    val detailScrolled by remember(detailListState, detailTitleDrop) {
        derivedStateOf {
            detailListState.firstVisibleItemIndex > 0 ||
                detailListState.firstVisibleItemScrollOffset > detailTitleDrop
        }
    }

    // Held, not rebuilt. `listOf` hands back a new instance on every pass, and a
    // List is not a type the compiler can call stable, so under strong skipping
    // the bar this is handed to compares it by identity, never matches, and so
    // can never skip. This composable re-runs on every frame of a scroll — it
    // reads [scrolled] — which made the whole floating bar, both of its states
    // and every glass surface on them recompose once per frame for the length of
    // a fold. Keyed on the labels so a locale change still rebuilds it.
    val homeLabel = stringResource(R.string.home)
    val playLabel = stringResource(R.string.play)
    val exploreLabel = stringResource(R.string.explore)
    val libraryLabel = stringResource(R.string.library)
    val searchLabel = stringResource(R.string.search)
    val historyLabel = stringResource(R.string.history)
    val replayLabel = stringResource(R.string.replay)
    val queueLabel = stringResource(R.string.queue)
    val sharedLinkLabel = stringResource(R.string.shared_link)
    val tabs = remember(homeLabel, exploreLabel, libraryLabel, searchLabel) {
        // Home -> Library -> Search, profile avatar on the far right: the
        // fourth entry is the dummy slot both bars render as the profile
        // circle, and Search sits beside it for right-thumb reach. The
        // indices are TAB_HOME/TAB_LIBRARY/TAB_EXPLORE/TAB_SEARCH — see
        // TabNavigation.
        listOf(
            BottomTab(homeLabel, BitChordIcons.Home),
            BottomTab(libraryLabel, BitChordIcons.TabLibrary),
            BottomTab(searchLabel, BitChordIcons.TabSearch),
            BottomTab(searchLabel, BitChordIcons.TabSearch),
        )
    }

    val scope = rememberCoroutineScope { CrashDiagnostics.handler("play") }

    // Copies tracks to the WebDAV server, leaving the local files alone.
    // A clash suspends the batch on WebDavUploads.conflict until the dialog
    // above answers it, so this needs nothing more than the summary.
    fun uploadToWebDav(songs: List<Song>) {
        scope.launch {
            val summary = com.music.bitchord.data.webdav.WebDavUploads.upload(context, songs)
            if (summary.total > 0) {
                showQueueNotice(
                    context.getString(
                        R.string.webdav_upload_summary,
                        summary.uploaded,
                        summary.skipped,
                        summary.failed,
                    ),
                )
            }
            if (summary.uploaded > 0 &&
                detail?.browseId == com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID
            ) {
                viewModel.reloadLocalDetail(com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID)
            }
        }
    }

    /**
     * Resolve and apply the catalogue release without replacing the video row
     * up front. That makes the video's title/artwork visible immediately and
     * leaves it in place as the fallback if matching fails.
     *
     * Automatic requests temporarily hold playback because the music-only
     * preference is the version the listener asked to hear. Manual requests
     * preserve the old behaviour and let the video keep playing meanwhile.
     */
    suspend fun switchToMusicOnly(song: Song, pauseWhileResolving: Boolean) {
        val c = controller ?: return
        val index = c.currentMediaItemIndex
        if (index !in 0 until c.mediaItemCount ||
            c.currentMediaItem?.mediaId != song.videoId ||
            switchingAudioVersion
        ) return

        val resumeAfterResolution = pauseWhileResolving && c.playWhenReady
        switchingAudioVersion = true
        keepVideoId = null
        val holdUntilAligned = AppSettings.smartVersionAlignment.value
        if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = true
        if (pauseWhileResolving) c.pause()
        try {
            TrackLog.d("Player", "audio switch requested for '${song.title}'", song.videoId)
            val audio = runCatching { YtMusicRepository.resolveAudio(song) }.getOrNull()
            val stillCurrent = c.currentMediaItemIndex == index &&
                c.currentMediaItem?.mediaId == song.videoId

            if (!stillCurrent) {
                TrackLog.d("Player", "audio switch discarded; listener changed track", song.videoId)
                return
            }

            val resolvedAudio = if (audio != null && audio.videoId != song.videoId) {
                audio
            } else {
                song.copy(isVideo = false)
            }

            convertedFromVideo = song
            convertedAudioId = resolvedAudio.videoId
            TrackLog.d("Player", "audio switch applying '${resolvedAudio.title}' (${resolvedAudio.videoId})", song.videoId)
            val target = resolvedAudio.copy(
                isVideo = false,
                isVideoOrigin = song.isVideoOrigin,
                queueTier = song.queueTier,
                queueEntryId = song.queueEntryId,
                radioName = song.radioName,
                playbackSource = song.playbackSource,
                playbackSourceType = song.playbackSourceType,
                playbackSourceId = song.playbackSourceId,
            )
            if (!holdUntilAligned || VersionAudioAligner.getCachedOffsetMs(song.videoId, target.videoId) != null) {
                optimisticVersionSong = target
            }
            // Let go of the bar *before* the command goes out: the service
            // raises it again the moment its own job starts, and releasing
            // first is what makes the handover correct whichever way that
            // command dispatches — inline or on the next turn of the loop.
            // The same line in the finally is the catch-all for every path
            // that never got this far, where nothing else would release it.
            if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = false
            c.swapToVersion(target)
        } finally {
            if (holdUntilAligned) AppSettings.versionAlignmentInProgress.value = false
            switchingAudioVersion = false
        }
    }


    fun playFrom(
        allSongs: List<Song>,
        allIndex: Int,
        source: QueueSource,
        boundedContext: Boolean = false,
        continuationToken: String? = null,
        onQueueApplied: ((Boolean) -> Unit)? = null,
    ) {
        // A Spotify page lists songs it has not found on YouTube Music yet (or
        // never will); those can't be queued, so play the rest in their order.
        if (allSongs.getOrNull(allIndex)?.isUnresolvedSpotify == true) {
            onQueueApplied?.invoke(false)
            return
        }
        val songs = allSongs.filterNot { it.isUnresolvedSpotify }
        // Identity, not equality: duplicate identical rows must start
        // at the occurrence actually tapped, not the first equal one.
        val target = allSongs.getOrNull(allIndex)
        val index = songs.indexOfFirst { it === target }
            .takeIf { it >= 0 }
            ?: songs.indexOfFirst {
                it.videoId == target?.videoId && it.setVideoId == target?.setVideoId
            }.coerceAtLeast(0)
        val selectedSong = songs.getOrNull(index) ?: allSongs.getOrNull(allIndex)

        if (isSameSong(selectedSong, player.song)) {
            if (!player.isPlaying) controller?.play()
            if (reducePlayerMotion) showNowPlaying = true else playerSheetMotion.open()
            onQueueApplied?.invoke(false)
            return
        }

        val request = ++playRequestGeneration
        activeRadioSeed = null
        scope.launch {
            if (refusedByHost()) {
                onQueueApplied?.invoke(false)
                return@launch
            }
            // First tap on a cold, unbound launch: bind (service creation
            // restores the persisted queue) and replay this tap against it.
            // A newer play request supersedes a still-connecting one.
            val wasUnbound = controller == null
            val c = controller ?: awaitController()
            if (c == null) {
                onQueueApplied?.invoke(false)
                return@launch
            }
            if (request != playRequestGeneration) {
                onQueueApplied?.invoke(false)
                return@launch
            }
            // The tap named the track the restored session is already on:
            // resume it at its position and open the player, exactly as
            // the bound same-song path above does, instead of rebuilding
            // the queue and restarting it.
            if (wasUnbound && isSameSong(selectedSong, c.currentMediaItem?.toSong())) {
                if (!c.isPlaying) c.play()
                if (reducePlayerMotion) showNowPlaying = true else playerSheetMotion.open()
                onQueueApplied?.invoke(false)
                return@launch
            }
            val currentTimeline = player.queue.takeIf { it.size == c.mediaItemCount }
                ?: (0 until c.mediaItemCount).map { c.getMediaItemAt(it).toSong() }
            val currentIndex = c.currentMediaItemIndex

            if (ListenTogether.state.value.inParty) {
                val selectedSong = songs.getOrNull(index) ?: return@launch
                val party = ListenTogether.state.value
                val partyQueue = party.queue.items
                val partyIndex = partyQueueIndexOf(party.queue, party.playback, party.playback.track?.videoId)
                val upcomingPartyTracks = if (partyIndex >= 0) {
                    partyQueue.drop(partyIndex + 1)
                } else {
                    emptyList()
                }
                val timeline = QueueCoordinator.buildPartyPlaybackQueue(
                    tappedSong = selectedSong,
                    source = source,
                    upcomingPartyTracks = upcomingPartyTracks,
                )
                c.playSongs(timeline, 0)
            } else {
                // A Cast session still owns the full queue on the phone so the
                // receiver can follow its existing queue semantics. The bounded
                // service path is local-player-only; the service repeats this
                // guard for commands that race a newly connected receiver.
                if (boundedContext && !CastController.state.value.casting) {
                    c.playBoundedContext(songs, index, source, continuationToken)
                } else {
                    val result = QueueCoordinator.buildContextQueue(
                        currentTimeline = currentTimeline,
                        currentIndex = currentIndex,
                        newContextSongs = songs,
                        selectedIndex = index,
                        contextSource = source,
                    )
                    c.playSongs(result.timeline, result.startIndex)
                }
            }
            onQueueApplied?.invoke(true)
            // Start playback in the mini-player; the user opens the full view by tapping it.
        }
    }
    // Kept for entry points whose rows already carry their origin (notably a
    // collection action fetched before this callback). The explicit wrappers
    // below are preferred because a track's album is not necessarily where it
    // was played from.
    val play: (List<Song>, Int) -> Unit = { songs, index ->
        val first = songs.getOrNull(index)
        val source = QueueSource(
            title = first?.playbackSource ?: first?.albumName ?: queueLabel,
            type = first?.playbackSourceType ?: PlaybackSourceType.QUEUE,
            id = first?.playbackSourceId,
        )
        playFrom(songs, index, source)
    }
    LaunchedEffect(player.song?.videoId) {
        if (optimisticVersionSong?.videoId == player.song?.videoId ||
            (optimisticVersionSong != null && player.song?.videoId != convertedAudioId && player.song?.videoId != keepVideoId)
        ) {
            optimisticVersionSong = null
        }
        if (activeRadioSeed?.first != player.song?.videoId) activeRadioSeed = null
        if (keepVideoId != player.song?.videoId) keepVideoId = null
        if (player.song?.videoId != convertedAudioId) {
            convertedFromVideo = null
            convertedAudioId = null
            switchingAudioVersion = false
        }
    }

    // Start with the video MediaItem so the main player is populated at once,
    // then resolve its catalogue counterpart behind the loading indicators.
    // A failed/identical match simply resumes this untouched video.
    LaunchedEffect(player.song?.videoId, preferMusicOnly) {
        val song = player.song ?: return@LaunchedEffect
        if (preferMusicOnly && song.isVideo && song.videoId != keepVideoId) {
            switchToMusicOnly(song, pauseWhileResolving = true)
        }
    }

    // Check if alternate (video vs audio) version exists in background.
    // Skipped entirely in a Listen Together party: the track playing there is
    // shared by everyone in it, and a per-listener version switch would put
    // each member on their own cut of what is supposed to be one song — see
    // [ListenTogether] and the matching guard server-side in
    // [PlaybackService.smoothSwapCurrentTrackVersion].
    LaunchedEffect(player.song?.videoId, convertedAudioId, partyState.inParty) {
        val song = player.song
        if (song == null || partyState.inParty) {
            hasAlternateVersion = false
            return@LaunchedEffect
        }
        if (convertedFromVideo != null && convertedAudioId == song.videoId) {
            hasAlternateVersion = true
            return@LaunchedEffect
        }
        hasAlternateVersion = false
        val exists = withContext(Dispatchers.IO) {
            if (song.isVideo) {
                runCatching {
                    val resolved = YtMusicRepository.resolveAudio(song)
                    resolved.videoId != song.videoId
                }.getOrDefault(false)
            } else {
                runCatching {
                    YtMusicRepository.resolveVideo(song) != null
                }.getOrDefault(false)
            }
        }
        if (player.song?.videoId == song.videoId) {
            hasAlternateVersion = exists
        }
    }

    /**
     * A song picked on its own — off a home card or a search hit — starts a
     * station rather than queueing the list it was shown in. Searching
     * "Perfect" and tapping the top hit otherwise queues twenty covers and
     * remixes of the same song. Album, artist and playlist pages keep [play],
     * where the surrounding list *is* the thing the user asked for.
     */
    val playRadio: (Song, QueueSource) -> Unit = { song, source ->
        if (isSameSong(song, player.song)) {
            if (!player.isPlaying) controller?.play()
            if (reducePlayerMotion) showNowPlaying = true else playerSheetMotion.open()
        } else {
            val request = ++playRequestGeneration
            activeRadioSeed = null
            scope.launch {
                if (refusedByHost()) return@launch
                val wasUnbound = controller == null
                val c = controller ?: awaitController() ?: return@launch
                if (request != playRequestGeneration) return@launch
                if (wasUnbound && isSameSong(song, c.currentMediaItem?.toSong())) {
                    if (!c.isPlaying) c.play()
                    if (reducePlayerMotion) showNowPlaying = true else playerSheetMotion.open()
                    return@launch
                }
                val currentTimeline = player.queue.takeIf { it.size == c.mediaItemCount }
                    ?: (0 until c.mediaItemCount).map { c.getMediaItemAt(it).toSong() }
                val currentIndex = c.currentMediaItemIndex
                val oneOffQueue = QueueCoordinator.buildOneOffQueue(
                    currentTimeline = currentTimeline,
                    currentIndex = currentIndex,
                    tappedSong = song,
                    source = source,
                )
                c.playSongs(oneOffQueue, 0)
                // Start radio in the mini-player; the user opens the full view by tapping it.
            }
        }
    }

    /**
     * Appends a mix resolved after its seed already started playing
     * (seed-first Home taps): the exact resolved tracks land behind
     * the seed and any preserved user queue, as context entries, so
     * the queue order matches resolving first and playing after.
     * Waits briefly for the seed queue to apply; a newer play
     * request (generation moved) abandons the append.
     */
    val appendResolvedMix: (Song, List<Song>, QueueSource, Int) -> Unit =
        { seed, songs, source, request ->
            val tail = com.music.bitchord.data.model.homeMixTail(seed.videoId, songs)
            if (tail.isNotEmpty()) {
                scope.launch {
                    repeat(40) {
                        if (request != playRequestGeneration) return@launch
                        val c = controller
                        val currentSong = c?.currentMediaItem?.toSong()
                        if (c != null && currentSong?.videoId == seed.videoId &&
                            currentSong.playbackSourceType == PlaybackSourceType.HOME
                        ) {
                            c.addMediaItems(
                                c.mediaItemCount,
                                tail.map {
                                    it.copy(
                                        strictQueueContext = true,
                                        playbackSource = source.title,
                                        playbackSourceType = source.type,
                                        playbackSourceId = source.id,
                                    ).asQueueEntry(QueueTier.CONTEXT).toMediaItem()
                                },
                            )
                            return@launch
                        }
                        delay(250)
                    }
                }
            }
        }

    /**
     * A Replay tap, resolved against the device as it is now. The entry may
     * name a download that has since been deleted; resolving first means
     * the file plays when it exists, a stream (or a title + artist search)
     * takes over online, and offline a downloaded/local/cached copy is
     * found — never a dead URI and "File not found on device storage".
     * Only when nothing on the device can play it offline does the tap
     * answer with a notice instead of a track.
     */
    val playReplaySong: (Song) -> Unit = { song ->
        val request = ++playRequestGeneration
        scope.launch {
            val resolved = ReplayPlaybackResolver.resolve(context, song)
            if (request != playRequestGeneration) return@launch
            if (resolved == null) {
                Toast.makeText(
                    context,
                    if (AppSettings.isOffline) {
                        R.string.replay_unavailable_offline
                    } else {
                        R.string.couldnt_load_tracks
                    },
                    Toast.LENGTH_SHORT,
                ).show()
            } else {
                playRadio(resolved, QueueSource(replayLabel, PlaybackSourceType.REPLAY))
            }
        }
    }

    /**
     * Starts the explicit station offered by every song overflow menu.
     *
     * The related tracks come from YouTube Music's own RDAMVM watch queue.
     * Loading happens before the player is touched so a failed request cannot
     * destroy the queue already playing. Once ready, the whole old queue is
     * replaced in one Media3 operation.
     */
    /**
     * Most Played is the same history Replay reads, so it plays through
     * the same resolver: each entry is matched against the device as it
     * is now (deleted downloads stream or fall back to a copy, offline
     * entries with no copy drop out) and carries its cross-resolved
     * cover, instead of queueing the raw history rows with their dead
     * files and stale thumbnails.
     *
     * The selected entry resolves first and starts playing at once;
     * the rest of the chart resolves in the background against the
     * same device pools and is inserted around it in chart order
     * (earlier rows before it as history, later rows after any
     * preserved user queue, ahead of AutoPlay). A newer play request
     * abandons the insertion. In a party or while casting, background
     * insertion is not safe — the party queue is shared and the
     * receiver owns its queue semantics — so those keep the old
     * whole-queue resolution.
     */
    val playMostPlayed: (List<Song>, Int, Boolean) -> Unit = { songs, index, shuffle ->
        if (index in songs.indices) {
            val request = ++playRequestGeneration
            mostPlayedResolvingState.value = request to index
            scope.launch {
                try {
                    val source = QueueSource(
                        context.getString(R.string.most_played),
                        PlaybackSourceType.BROWSE,
                    )
                    if (ListenTogether.state.value.inParty ||
                        CastController.state.value.casting
                    ) {
                        val resolved =
                            ReplayPlaybackResolver.resolveQueue(context, songs, index)
                        if (request != playRequestGeneration) return@launch
                        if (resolved == null) {
                            Toast.makeText(
                                context,
                                if (AppSettings.isOffline) {
                                    R.string.replay_unavailable_offline
                                } else {
                                    R.string.couldnt_load_tracks
                                },
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            if (shuffle) {
                                QueueShuffle.enableForNextQueue()
                            } else {
                                AppSettings.setShuffleEnabled(false)
                                QueueShuffle.setEnabled(false)
                            }
                            playFrom(resolved.first, resolved.second, source)
                        }
                        return@launch
                    }
                    val session = ReplayPlaybackResolver.openSession(context)
                    val selected = ReplayPlaybackResolver.resolveSelected(
                        context,
                        session,
                        songs[index],
                    )
                    if (request != playRequestGeneration) return@launch
                    if (selected == null) {
                        Toast.makeText(
                            context,
                            if (AppSettings.isOffline) {
                                R.string.replay_unavailable_offline
                            } else {
                                R.string.couldnt_load_tracks
                            },
                            Toast.LENGTH_SHORT,
                        ).show()
                        return@launch
                    }
                    // Shuffle is baked into the insertion order below;
                    // the queue shuffler must not re-shuffle it.
                    AppSettings.setShuffleEnabled(false)
                    QueueShuffle.setEnabled(false)
                    val before = if (shuffle) emptyList() else songs.take(index)
                    val after = if (shuffle) {
                        songs.filterIndexed { i, _ -> i != index }.shuffled()
                    } else {
                        songs.drop(index + 1)
                    }
                    // playFrom bumps the generation once, synchronously,
                    // before its async queue build; the background
                    // insertion is valid only while that generation is
                    // still current.
                    val appliedGeneration = request + 1
                    playFrom(
                        listOf(selected),
                        0,
                        source,
                        onQueueApplied = { applied ->
                            if (!applied) return@playFrom
                            scope.launch {
                                val beforeResolved =
                                    ReplayPlaybackResolver.resolveEntries(
                                        context,
                                        session,
                                        before,
                                    )
                                val afterResolved =
                                    ReplayPlaybackResolver.resolveEntries(
                                        context,
                                        session,
                                        after,
                                    )
                                if (playRequestGeneration != appliedGeneration) {
                                    return@launch
                                }
                                val c = controller ?: return@launch
                                fun timeline(): List<Song> =
                                    player.queue.takeIf { it.size == c.mediaItemCount }
                                        ?: (0 until c.mediaItemCount).map {
                                            c.getMediaItemAt(it).toSong()
                                        }
                                fun selectedPosition(): Int? =
                                    timeline().withIndex()
                                        .filter { (_, song) ->
                                            song.videoId == selected.videoId &&
                                                song.playbackSource == source.title
                                        }
                                        .minByOrNull { (position, _) ->
                                            val diff =
                                                position - c.currentMediaItemIndex
                                            if (diff < 0) -diff else diff
                                        }?.index
                                fun queueItems(entries: List<Song>) = entries.map {
                                    it.copy(
                                        playbackSource = source.title,
                                        playbackSourceType = source.type,
                                        playbackSourceId = source.id,
                                    ).asQueueEntry(QueueTier.CONTEXT).toMediaItem()
                                }
                                val startPosition = selectedPosition()
                                    ?: return@launch
                                if (beforeResolved.isNotEmpty()) {
                                    c.addMediaItems(
                                        startPosition,
                                        queueItems(beforeResolved),
                                    )
                                }
                                if (afterResolved.isNotEmpty()) {
                                    val currentTimeline = timeline()
                                    val anchor = selectedPosition()
                                        ?: return@launch
                                    val at = QueueCoordinator
                                        .findUserQueueInsertionIndex(
                                            timeline = currentTimeline,
                                            currentIndex = anchor,
                                            isNext = false,
                                        )
                                    c.addMediaItems(at, queueItems(afterResolved))
                                }
                            }
                        },
                    )
                } finally {
                    if (mostPlayedResolvingState.value?.first == request) {
                        mostPlayedResolvingState.value = null
                    }
                }
            }
        }
    }

    val startRadio: (Song) -> Unit = { song ->
        if (!refusedByHost()) {
            val request = ++playRequestGeneration
            scope.launch {
                // Cold, unbound launch: bind first so the queue captured
                // below is the restored session's, as it was when the
                // service bound at launch.
                val originalController = controller ?: awaitController()
                    ?: return@launch
                if (request != playRequestGeneration) return@launch
                // Ignore AutoPlay's tail: it may legitimately grow while the
                // request is in flight and does not mean the listener chose a
                // different queue. A new album/song queue does.
                val originalManualQueue = (0 until originalController.mediaItemCount)
                    .map { originalController.getMediaItemAt(it) }
                    .filterNot { it.fromAutoplay }
                    .map { it.mediaId }
                val seed = song.copy(
                    radioName = song.title,
                    playbackSource = song.title,
                    playbackSourceType = PlaybackSourceType.SHARED_LINK,
                    playbackSourceId = song.videoId,
                )
                val related = loadAutoplayTracks(
                    existing = listOf(seed),
                    seedSong = seed,
                    limit = INITIAL_RADIO_TRACKS,
                ).getOrElse {
                    if (request == playRequestGeneration) {
                        Toast.makeText(context, R.string.couldnt_load_tracks, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                if (related.isEmpty()) {
                    if (request == playRequestGeneration) {
                        Toast.makeText(context, R.string.couldnt_load_tracks, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                // The session this request bound to; the captured
                // `controller` parameter is still the null from tap time
                // on a cold launch.
                val activeController = originalController
                val activeManualQueue = (0 until activeController.mediaItemCount)
                    .map { activeController.getMediaItemAt(it) }
                    .filterNot { it.fromAutoplay }
                    .map { it.mediaId }
                if (request != playRequestGeneration || activeManualQueue != originalManualQueue) {
                    return@launch
                }
                // Cancel any armed crossfade/AutoPlay work and erase the old
                // cold-start snapshot before the visible queue is replaced.
                activeController.beginRadioQueue()
                val currentIndex = activeController.currentMediaItemIndex
                val currentItem = activeController.currentMediaItem
                if (currentIndex >= 0 && currentItem?.mediaId == song.videoId) {
                    // Keep the current MediaItem itself untouched. Replacing it,
                    // even with the same song, reparses the source at position
                    // zero and audibly stops/restarts the track.
                    if (currentIndex + 1 < activeController.mediaItemCount) {
                        activeController.removeMediaItems(currentIndex + 1, activeController.mediaItemCount)
                    }
                    if (currentIndex > 0) activeController.removeMediaItems(0, currentIndex)
                    activeController.addMediaItems(1, related.map { it.toMediaItem() })
                    activeRadioSeed = song.videoId to song.title
                } else {
                    activeRadioSeed = null
                    activeController.playSongs(listOf(seed) + related, 0)
                }
                // Make this station — never the queue from before it — what a
                // fresh process restores, even if it is killed immediately.
                activeController.commitRadioQueue()
                Toast.makeText(
                    context,
                    context.getString(R.string.radio_started, song.title),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val addToQueue: (Song) -> Unit = { song ->
        scope.launch {
            if (refusedByHost()) return@launch
            // The end of what the user queued, not the end of the queue: a song
            // asked for by name outranks whatever AutoPlay lined up behind it.
            // Unbound cold launch: bind first, so the song queues behind
            // the restored session instead of vanishing.
            (controller ?: awaitController())?.let {
                if (ListenTogether.state.value.inParty) {
                    val upcoming = (it.mediaItemCount - (it.currentMediaItemIndex + 1)).coerceAtLeast(0)
                    if (upcoming >= 25) {
                        showQueueNotice(context.getString(R.string.party_queue_full, 25))
                        return@launch
                    }
                }
                val timeline = player.queue.takeIf { q -> q.size == it.mediaItemCount }
                    ?: (0 until it.mediaItemCount).map { idx -> it.getMediaItemAt(idx).toSong() }
                val at = QueueCoordinator.findUserQueueInsertionIndex(
                    timeline = timeline,
                    currentIndex = it.currentMediaItemIndex,
                    isNext = false,
                )
                // A hand-queued song keeps its own origin; copying the
                // current context onto it mislabels an outside song as a
                // member of this folder/playlist.
                val queued = song.copy(
                    strictQueueContext = false,
                    playbackSource = song.playbackSource ?: queueLabel,
                    playbackSourceType = song.playbackSourceType ?: PlaybackSourceType.QUEUE,
                ).asQueueEntry(QueueTier.USER_QUEUE)
                it.addMediaItem(at, queued.toMediaItem())
                showQueueNotice(context.getString(R.string.song_added_to_queue))
            }
        }
    }
    val playNext: (Song) -> Unit = { song ->
        scope.launch {
            if (refusedByHost()) return@launch
            (controller ?: awaitController())?.let {
                if (ListenTogether.state.value.inParty) {
                    val upcoming = (it.mediaItemCount - (it.currentMediaItemIndex + 1)).coerceAtLeast(0)
                    if (upcoming >= 25) {
                        showQueueNotice(context.getString(R.string.party_queue_full, 25))
                        return@launch
                    }
                }
                val timeline = player.queue.takeIf { q -> q.size == it.mediaItemCount }
                    ?: (0 until it.mediaItemCount).map { idx -> it.getMediaItemAt(idx).toSong() }
                val at = QueueCoordinator.findUserQueueInsertionIndex(
                    timeline = timeline,
                    currentIndex = it.currentMediaItemIndex,
                    isNext = true,
                )
                // A hand-queued song keeps its own origin; copying the
                // current context onto it mislabels an outside song as a
                // member of this folder/playlist.
                val queued = song.copy(
                    strictQueueContext = false,
                    playbackSource = song.playbackSource ?: queueLabel,
                    playbackSourceType = song.playbackSourceType ?: PlaybackSourceType.QUEUE,
                ).asQueueEntry(QueueTier.USER_QUEUE)
                it.addMediaItem(at, queued.toMediaItem())
                showQueueNotice(context.getString(R.string.song_will_play_next))
            }
        }
    }
    val onSongSwipe: (Song) -> Unit = { song ->
        if (AppSettings.swipeToPlayNext.value) playNext(song) else addToQueue(song)
    }

    /**
     * Replay's chart taps, shared by both places Replay is mounted. A chart
     * row is counted by *name* — a browse id rides along only when the row
     * that queued the track happened to have one — so both handlers open
     * by name through the ViewModel's resolver, which pushes the page
     * immediately and never answers with a toast or a similar-but-wrong
     * entity. See [MainViewModel.openEntity].
     */
    val openReplayArtist: (String?, String) -> Unit = { id, name ->
        settingsSubScreen = null
        showReplay = false
        viewModel.openArtist(name = name, browseId = id)
    }
    val openReplayAlbum: (String?, String, String?, String?) -> Unit = { id, title, artist, art ->
        settingsSubScreen = null
        showReplay = false
        viewModel.openAlbum(title = title, browseId = id, artist = artist, thumbnailUrl = art)
    }

    /**
     * Opens a shelf card as the entity it names. The card's stated type
     * wins, then its browse id's prefix, then its subtitle's type word;
     * with a type, a missing or dead id still opens a page that resolves
     * by name. A card with neither id nor type names nothing openable —
     * song cards are played by their callers before this is reached.
     */
    fun openShelfEntity(item: ShelfItem) {
        val id = item.browseId?.takeIf { it.isNotBlank() }
        val type = item.type
            ?: id?.let { viewModel.browseTypeOf(it) }?.takeIf { it != BrowseType.OTHER }
            ?: shelfItemTypeHint(item.subtitle)
        when {
            type != null && type != BrowseType.OTHER -> viewModel.openEntity(
                type = type,
                browseId = id,
                title = item.title,
                subtitle = item.subtitle,
                thumbnailUrl = item.thumbnailUrl,
            )
            id != null -> viewModel.openDetail(
                browseId = id,
                title = item.title,
                subtitle = item.subtitle,
                thumbnailUrl = item.thumbnailUrl,
            )
        }
    }

    /**
     * A whole album, playlist or library list onto the queue in one go.
     *
     * [next] picks which of the two positions the single-track menu already
     * offers it lands in — straight after the current track, or behind
     * everything else the user queued but still ahead of AutoPlay (see
     * [addToQueue]). The list keeps its own running order either way: this
     * *adds* a release, it doesn't start one, so [QueueShuffle] has no say here.
     *
     * There is usually nothing on screen to show for it — the queue panel is
     * shut, the current track carries on — so the count is said out loud, the
     * same way a batch download is.
     */
    val queueSongs: (List<Song>, Boolean) -> Unit = { songs, next ->
        if (songs.isNotEmpty()) {
            scope.launch {
                if (refusedByHost()) return@launch
                // Await the lazy bind before judging the queue empty: a
                // restored session is something to queue behind, not a
                // silent player to start over.
                val c = controller ?: awaitController()
                if (c == null || c.mediaItemCount == 0) {
                    // Nothing to queue behind. "Add to queue" on a silent
                    // player can only mean start here — and adding without
                    // preparing would leave the list sitting in a player that
                    // never gets round to it.
                    play(songs, 0)
                } else {
                    val toAdd = if (ListenTogether.state.value.inParty) {
                        val upcoming = (c.mediaItemCount - (c.currentMediaItemIndex + 1)).coerceAtLeast(0)
                        val slotsLeft = (25 - upcoming).coerceAtLeast(0)
                        if (slotsLeft <= 0) {
                            showQueueNotice(context.getString(R.string.party_queue_full, 25))
                            return@launch
                        }
                        songs.take(slotsLeft)
                    } else {
                        songs
                    }
                    val timeline = player.queue.takeIf { q -> q.size == c.mediaItemCount }
                        ?: (0 until c.mediaItemCount).map { idx -> c.getMediaItemAt(idx).toSong() }
                    val at = QueueCoordinator.findUserQueueInsertionIndex(
                        timeline = timeline,
                        currentIndex = c.currentMediaItemIndex,
                        isNext = next,
                    )
                    c.addMediaItems(
                        at,
                        toAdd.map {
                            it.copy(
                                strictQueueContext = false,
                                playbackSource = it.playbackSource ?: queueLabel,
                                playbackSourceType = it.playbackSourceType
                                    ?: PlaybackSourceType.QUEUE,
                            ).asQueueEntry(QueueTier.USER_QUEUE).toMediaItem()
                        },
                    )
                    val message = context.resources.getQuantityString(
                        if (next) R.plurals.songs_will_play_next else R.plurals.songs_added_to_queue,
                        toAdd.size,
                        toAdd.size,
                    )
                    showQueueNotice(message)
                }
            }
        }
    }
    val addSongsToQueue: (List<Song>) -> Unit = { songs -> queueSongs(songs, false) }
    val playSongsNext: (List<Song>) -> Unit = { songs -> queueSongs(songs, true) }

    // ---- Links from outside the app ----

    /**
     * A YouTube Music link tapped elsewhere on the device, a link shared into
     * UMtify, or "play something" said to the assistant — see [MusicLink].
     *
     * Keyed on the controller as well as the request, because a link is as
     * often as not what cold-starts the app: the session it has to play into is
     * still connecting the first time this runs, and returning empty-handed
     * without spending the request is what lets the second run serve it.
     */
    val linkRequest by MusicLink.pending.collectAsStateWithLifecycle()
    LaunchedEffect(linkRequest, controller) {
        val request = linkRequest ?: return@LaunchedEffect
        // Nothing here can be served without somewhere to play it — even the
        // branches that only push a page are a beat away from a tap on one of
        // its rows, and half-serving a request would spend it.
        val session = controller ?: run {
            // A link is a playback interaction: request the lazy bind and
            // let this effect rerun when the session connects, request
            // unspent, exactly as it did while the launch bind connected.
            onControllerNeeded()
            return@LaunchedEffect
        }
        when (request) {
            is LinkRequest.Track -> {
                val song = YtMusicRepository.trackLinks(request.videoId).getOrNull()
                if (song == null) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.couldnt_open_link),
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    // A link is one song named on purpose, which is exactly the
                    // case [playRadio] exists for: play it and let AutoPlay
                    // carry on, rather than queueing something around it.
                    playRadio(
                        song,
                        QueueSource(sharedLinkLabel, PlaybackSourceType.SHARED_LINK, song.videoId),
                    )
                }
            }
            is LinkRequest.Page -> {
                dismissPlayer()
                // Titled by the page itself once it lands — a link carries a
                // browse id and nothing else. See MainViewModel.openDetail.
                viewModel.openDetail(request.browseId, title = "")
            }
            is LinkRequest.Search -> {
                val songs = if (!request.play) null else {
                    YtMusicRepository.search(request.query, SearchFilter.SONGS).getOrNull()
                        ?.filterIsInstance<SearchResult.Track>()
                }
                val top = songs?.firstOrNull()?.song
                if (top != null) {
                    playRadio(top, QueueSource(searchLabel, PlaybackSourceType.SEARCH))
                } else {
                    // Either the link was a search to look at, or "play X"
                    // found nothing to start — and the results are a better
                    // answer to a spoken request than silence is.
                    dismissPlayer()
                    selectedTab = TAB_SEARCH
                    viewModel.searchFor(request.query)
                }
            }
            // "Play music", nothing named. The playback service restores its
            // bounded queue before the controller connects, so this resumes
            // both a live session and one recovered after process death.
            LinkRequest.Resume -> if (session.mediaItemCount > 0) session.play()
        }
        MusicLink.handled()
    }

    // ---- Album / playlist menu ----

    /**
     * Holding an album or playlist card, wherever one is drawn.
     *
     * Artists included: holding one offers Open (by name when unlinked) and
     * queueing their tracks, resolved the same way their page is.
     */
    val onBrowseLongPress: (ShelfItem) -> Unit = { item ->
        val id = item.browseId?.takeIf { it.isNotBlank() }
        val type = item.type
            ?: id?.let { viewModel.browseTypeOf(it) }?.takeIf { it != BrowseType.OTHER }
            ?: shelfItemTypeHint(item.subtitle)
            ?: BrowseType.OTHER
        // Artists included: the menu's Open row resolves by name, and its
        // queue rows collect the artist's tracks the same way. A card with
        // no id and no type names nothing the menu could act on.
        if (item.title.isNotBlank() && (id != null || type != BrowseType.OTHER)) {
            openBrowseMenu(
                BrowseTarget(
                    browseId = id,
                    title = item.title,
                    subtitle = item.subtitle,
                    thumbnailUrl = item.thumbnailUrl,
                    type = type,
                    downloadId = id?.let { downloadIdFor(it) },
                ),
            )
        }
    }

    /**
     * The track a song card stands for, or null if the card is a collection.
     *
     * The card's own subtitle is billed as "Song • Chelsea Wolfe"; only the
     * credit belongs in the field the player, mini player and everything
     * downstream read.
     */
    val shelfSong: (ShelfItem) -> Song? = { item ->
        // Blank videoId is not a track identity (local rows padded
        // into Listen again carried ""); local identity stands in.
        (item.videoId?.takeIf { it.isNotBlank() }
            ?: item.localUri?.takeIf { it.isNotBlank() }
            ?: item.localPath?.takeIf { it.isNotBlank() })?.let { videoId ->
            Song(
                videoId = videoId,
                title = item.title,
                artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                thumbnailUrl = item.thumbnailUrl,
                durationText = item.durationText,
                localUri = item.localUri,
                localPath = item.localPath,
            )
        }
    }

    /**
     * Holding a card on a feed whose shelves mix tracks with collections —
     * Quick picks and Recently played are songs, Listen again is either.
     *
     * [onBrowseLongPress] alone answered only half of them: a track card
     * carries a videoId and no browse id, so holding one fell through its
     * null check and nothing opened. Dispatched on the same test as the tap
     * below, so a card that plays a song offers the track menu and a card that
     * opens a page offers the album / playlist one.
     */
    val onShelfLongPress: (ShelfItem) -> Unit = { item ->
        val song = shelfSong(item)
        if (song != null) openSongMenu(song) else onBrowseLongPress(item)
    }

    /**
     * Hands [action] the target's whole track list.
     *
     * A card has no tracks behind it — its page was never opened — so the
     * listing is fetched first, all of it, and the menu that asked has already
     * closed by the time it lands. A release page's overflow passes the rows it
     * is already showing and this is immediate.
     *
     * Album rows arrive with no album name of their own, the same way they do on
     * the page (see `withAlbum` below), so the title is stamped on here too —
     * otherwise a track queued from an album card reaches the player and the
     * download folder with nothing to file it under.
     */
    val withBrowseSongs: (BrowseTarget, (List<Song>) -> Unit) -> Unit = { target, action ->
        val stamp: (List<Song>) -> Unit = { songs ->
            action(
                songs.map { song ->
                    song.copy(
                        albumName = if (target.type == BrowseType.ALBUM) {
                            song.albumName ?: target.title
                        } else {
                            song.albumName
                        },
                        playbackSource = target.title,
                        playbackSourceType = PlaybackSourceType.BROWSE,
                        playbackSourceId = target.browseId,
                    )
                },
            )
        }
        val spec = target.takeIf { it.type != BrowseType.OTHER && it.title.isNotBlank() }
            ?.let {
                FallbackSpec(
                    type = it.type,
                    name = it.title,
                    artistHint = artistHintFromSubtitle(it.subtitle, it.type),
                    seedSongs = it.songs,
                )
            }
        when {
            target.songs.isNotEmpty() -> stamp(target.songs)
            target.browseId == null && spec == null ->
                Toast.makeText(context, context.getString(R.string.no_tracks_here), Toast.LENGTH_SHORT).show()
            else -> viewModel.collectSongs(
                target.browseId ?: spec!!.syntheticPageId,
                target.thumbnailUrl,
                spec,
            ) { result ->
                result.fold(
                    onSuccess = stamp,
                    onFailure = {
                        val message = it.message ?: context.getString(R.string.couldnt_load_tracks)
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }

    // ---- Downloads ----
    // Two permissions, and never both on one device: writing to the shared
    // Music folder needs storage access below API 29 and none at all from
    // 29 on, where MediaStore grants an app its own rows; notifications are
    // only asked for from API 33. So the branches below are mutually exclusive
    // by SDK level, and nothing here can stack two dialogs on each other.
    val downloadPendingState = remember { mutableStateOf<List<Song>>(emptyList()) }
    var downloadPending by downloadPendingState
    /**
     * What the pending batch was asked for as, held alongside it for the same
     * reason: the storage-permission dialog is a round trip through another
     * process, and the release has to survive it or a whole album granted
     * permission arrives as forty loose tracks.
     */
    val downloadPendingFromState = remember { mutableStateOf<DownloadTarget?>(null) }
    var downloadPendingFrom by downloadPendingFromState
    /** Chosen formats for the pending batch, by videoId. Held across the
     *  storage-permission round trip like the songs themselves — dropping
     *  them (the old behaviour) silently re-queued at the Settings rung. */
    val downloadPendingOptionsState = remember {
        mutableStateOf<Map<String, com.music.bitchord.download.DownloadFormatOption>>(emptyMap())
    }
    var downloadPendingOptions by downloadPendingOptionsState
    val notifyPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Refusing costs the progress notification, not the download. */ }
    val storagePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val songs = downloadPending
        val from = downloadPendingFrom
        val options = downloadPendingOptions
        downloadPending = emptyList()
        downloadPendingFrom = null
        downloadPendingOptions = emptyMap()
        when {
            songs.isEmpty() -> Unit
            granted -> {
                songs.forEach {
                    Downloads.enqueue(context, it, from?.title, formatOption = options[it.videoId])
                }
                if (from != null && Downloads.shouldRecordCollection(from)) {
                    Downloads.markRequested(from.id, songs.map { it.videoId })
                }
            }
            // The one case where refusing is fatal: below API 29 there is no
            // other way to reach the Music folder.
            else -> Toast
                .makeText(context, context.getString(R.string.storage_required_save), Toast.LENGTH_SHORT)
                .show()
        }
    }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.reloadLocalDetail("local:all")
            viewModel.reloadLocalDetail("local:downloads")
            viewModel.loadLibrarySongs()
            viewModel.onOfflineAudioPermissionGranted()
        } else {
            Toast.makeText(context, context.getString(R.string.storage_required_read), Toast.LENGTH_SHORT).show()
        }
    }
    // ---- Delete from device (single + multi-select, Downloads + Local) ----
    // Files this app owns delete directly. A MediaStore row another app owns
    // (a local track, or a download adopted after a reinstall) needs the
    // system consent dialog: one createDeleteRequest for the whole batch on
    // API 30+, one RecoverableSecurityException sender per song on API 29
    // (each grant then permits retrying that song's delete). The pending
    // batch is saveable — rotation or process death while the system dialog
    // is up must not lose the index cleanup — so each record encodes the
    // consent uri plus the minimal Song fields cleanup needs.
    var consentDeleteRecords by rememberSaveable {
        mutableStateOf<ArrayList<String>>(arrayListOf())
    }
    var consentDeleteIsDownloads by rememberSaveable { mutableStateOf(false) }
    var consentDeleteApi29 by rememberSaveable { mutableStateOf(false) }
    var consentDeleteAttempts by rememberSaveable { mutableIntStateOf(0) }

    fun encodeConsentRecord(song: Song, uriString: String): String =
        listOf(
            uriString, song.videoId, song.localUri.orEmpty(),
            song.localPath.orEmpty(), song.title, song.artist,
        ).joinToString("\t") { java.net.URLEncoder.encode(it, "UTF-8") }

    fun decodeConsentRecord(record: String): Pair<Song, String> {
        val parts = record.split("\t").map {
            runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault("")
        }
        val song = Song(
            videoId = parts.getOrElse(1) { "" },
            title = parts.getOrElse(4) { "" },
            artist = parts.getOrElse(5) { "" },
            thumbnailUrl = null,
            localUri = parts.getOrElse(2) { "" }.ifBlank { null },
            localPath = parts.getOrElse(3) { "" }.ifBlank { null },
        )
        return song to parts.getOrElse(0) { "" }
    }

    /** Every surface a delete can stale, refreshed together. */
    fun refreshAfterDelete() {
        viewModel.reloadLocalDetail("local:all")
        viewModel.reloadLocalDetail("local:downloads")
        detailStack.forEach { page ->
            if (page.browseId.startsWith("local:")) {
                viewModel.reloadLocalDetail(page.browseId)
            }
        }
        viewModel.loadOfflineHome()
        viewModel.loadLibrarySongs()
    }

    fun toastTracksDeleted(count: Int) {
        if (count <= 0) return
        Toast.makeText(
            context,
            context.resources.getQuantityString(R.plurals.tracks_deleted, count, count),
            Toast.LENGTH_SHORT,
        ).show()
    }

    fun toastTracksDeleteFailed(count: Int) {
        if (count <= 0) return
        Toast.makeText(
            context,
            context.resources.getQuantityString(
                R.plurals.tracks_delete_failed, count, count,
            ),
            Toast.LENGTH_SHORT,
        ).show()
    }

    // The API 29 retry relaunches this same launcher from its own callback.
    var deleteConsentLauncherRef by remember {
        mutableStateOf<androidx.activity.compose.ManagedActivityResultLauncher<
            androidx.activity.result.IntentSenderRequest,
            androidx.activity.result.ActivityResult,
            >?>(null)
    }
    val deleteConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val records = consentDeleteRecords
        val isDownloads = consentDeleteIsDownloads
        val api29 = consentDeleteApi29
        consentDeleteRecords = arrayListOf()
        consentDeleteApi29 = false
        if (records.isEmpty()) return@rememberLauncherForActivityResult
        if (result.resultCode != android.app.Activity.RESULT_OK) {
            // Denied: nothing was deleted, nothing is forgotten.
            consentDeleteAttempts = 0
            toastTracksDeleteFailed(records.size)
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            if (api29 && !isDownloads) {
                // The grant permits the delete now — retry it. Remaining
                // songs throw their own recoverable exceptions, launched
                // in turn; the attempt cap stops a grant that never lands
                // from looping the dialog forever.
                val songs = records.map { decodeConsentRecord(it).first }
                val retry = LocalMediaRepository.deleteLocalSongs(context, songs)
                var failedCount = retry.failed.size + retry.consentSongs.size
                if (retry.recoverableDeletes.isNotEmpty() &&
                    consentDeleteAttempts <= songs.size + 1
                ) {
                    consentDeleteRecords = ArrayList(
                        retry.recoverableDeletes.map {
                            encodeConsentRecord(it.song, it.song.localUri.orEmpty())
                        },
                    )
                    consentDeleteIsDownloads = false
                    consentDeleteApi29 = true
                    consentDeleteAttempts += 1
                    refreshAfterDelete()
                    toastTracksDeleted(retry.deleted.size)
                    toastTracksDeleteFailed(failedCount)
                    deleteConsentLauncherRef?.launch(
                        androidx.activity.result.IntentSenderRequest.Builder(
                            retry.recoverableDeletes.first().sender,
                        ).build(),
                    )
                    return@launch
                }
                failedCount += retry.recoverableDeletes.size
                consentDeleteAttempts = 0
                refreshAfterDelete()
                toastTracksDeleted(retry.deleted.size)
                toastTracksDeleteFailed(failedCount)
            } else {
                consentDeleteAttempts = 0
                // RESULT_OK is not proof: verify each row is actually gone
                // before forgetting it or counting it deleted.
                val pairs = records.map { decodeConsentRecord(it) }
                val gone = withContext(Dispatchers.IO) {
                    pairs.filter { (_, uriString) ->
                        uriString.isBlank() ||
                            LocalMediaRepository.mediaRowGone(
                                context, android.net.Uri.parse(uriString),
                            )
                    }
                }
                if (isDownloads) {
                    Downloads.forgetUris(gone.map { android.net.Uri.parse(it.second) })
                } else {
                    LocalMediaRepository.forgetDeletedLocalSongs(
                        context, gone.map { it.first },
                    )
                }
                refreshAfterDelete()
                toastTracksDeleted(gone.size)
                toastTracksDeleteFailed(pairs.size - gone.size)
            }
        }
    }

    deleteConsentLauncherRef = deleteConsentLauncher

    fun deleteSelectedTracks(selected: List<Song>, isDownloads: Boolean) {
        if (selected.isEmpty()) return
        scope.launch {
            var deletedCount = 0
            var failedCount = 0
            if (isDownloads) {
                val result = Downloads.deleteMany(context, selected.map { it.videoId })
                deletedCount = result.deletedIds.size
                failedCount = result.failedIds.size
                if (result.consentUris.isNotEmpty() &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ) {
                    val consentSet = result.consentUris.toSet()
                    consentDeleteRecords = ArrayList(
                        selected.mapNotNull { song ->
                            val uriString = Downloads.saved.value[song.videoId]
                                ?: return@mapNotNull null
                            if (android.net.Uri.parse(uriString) in consentSet) {
                                encodeConsentRecord(song, uriString)
                            } else {
                                null
                            }
                        },
                    )
                    consentDeleteIsDownloads = true
                    consentDeleteApi29 = false
                    consentDeleteAttempts = 1
                    val pendingIntent = android.provider.MediaStore.createDeleteRequest(
                        context.contentResolver, result.consentUris.distinct(),
                    )
                    deleteConsentLauncher.launch(
                        androidx.activity.result.IntentSenderRequest.Builder(
                            pendingIntent.intentSender,
                        ).build(),
                    )
                }
            } else {
                val result = LocalMediaRepository.deleteLocalSongs(context, selected)
                deletedCount = result.deleted.size
                failedCount = result.failed.size
                when {
                    result.consentUris.isNotEmpty() &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                        consentDeleteRecords = ArrayList(
                            result.consentSongs.zip(result.consentUris).map { (song, uri) ->
                                encodeConsentRecord(song, uri.toString())
                            },
                        )
                        consentDeleteIsDownloads = false
                        consentDeleteApi29 = false
                        consentDeleteAttempts = 1
                        val pendingIntent = android.provider.MediaStore.createDeleteRequest(
                            context.contentResolver, result.consentUris.distinct(),
                        )
                        deleteConsentLauncher.launch(
                            androidx.activity.result.IntentSenderRequest.Builder(
                                pendingIntent.intentSender,
                            ).build(),
                        )
                    }
                    result.recoverableDeletes.isNotEmpty() -> {
                        consentDeleteRecords = ArrayList(
                            result.recoverableDeletes.map {
                                encodeConsentRecord(it.song, it.song.localUri.orEmpty())
                            },
                        )
                        consentDeleteIsDownloads = false
                        consentDeleteApi29 = true
                        consentDeleteAttempts = 1
                        deleteConsentLauncher.launch(
                            androidx.activity.result.IntentSenderRequest.Builder(
                                result.recoverableDeletes.first().sender,
                            ).build(),
                        )
                    }
                }
            }
            refreshAfterDelete()
            toastTracksDeleted(deletedCount)
            toastTracksDeleteFailed(failedCount)
        }
    }

    val mediaPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    // The Search tab's Library source reads the Local Music folder, so it asks
    // for the same permission opening that folder does.
    val onSearchSourceChange: (SearchSource) -> Unit = { source ->
        if (source == SearchSource.LIBRARY && !LocalMediaRepository.hasStoragePermission(context) && !LocalMediaRepository.hasCustomFolders()) {
            mediaPermissionLauncher.launch(mediaPermission)
        }
        viewModel.setSearchSource(source)
    }
    // Shared by the Library tab itself and by a shelf's "Show all" page, so a
    // card opens the same way from either.
    val onLibraryItemClick: (ShelfItem) -> Unit = { item ->
        val id = item.browseId?.takeIf { it.isNotBlank() }
        if (id == SPOTIFY_BROWSE_ID) {
            showSpotify = true
        } else {
            if ((id == "local:all" || id == "local:downloads") && !LocalMediaRepository.hasStoragePermission(context) && !LocalMediaRepository.hasCustomFolders()) {
                mediaPermissionLauncher.launch(mediaPermission)
            }
            openShelfEntity(item)
        }
        // Left set rather than cleared: a card opened from a shelf's
        // "Show all" page stacks a detail page over it exactly as one
        // opened from the Library tab stacks over that, so back from the
        // release lands on the grid rather than skipping past it. Every
        // place that reads `libraryShowAll` alongside `detail` favours
        // `detail` while both are set — see the AnimatedContent below.
        // A card with no browse id opens by name instead of doing nothing.
    }
    // Takes a list so a single tap on an album/playlist header can queue the
    // whole thing — the permission dance only needs to happen once for the
    // batch, not once per track.
    //
    // [from] is what the list *is*, when it is a release rather than a
    // selection: an album or a playlist. It is recorded whole, so the Downloads
    // page can offer the thing that was tapped back rather than the forty rows
    // it decomposed into — see [Downloads.rememberCollection]. Null for a single
    // track, which is not a release however many of them are asked for one at a
    // time.
    fun startDownload(
        requested: List<Song>,
        from: DownloadTarget?,
        formatOptions: Map<String, com.music.bitchord.download.DownloadFormatOption> = emptyMap(),
    ) {
        val saved = Downloads.saved.value
        // Already on disk, and already queued or running: neither needs asking
        // again. What's left is what a tap on "Download" actually means.
        //
        // The release's cover is stamped onto any row that hasn't got one, as a
        // last check before the tap becomes a file.
        //
        // An album page bills its artwork once, in the header — its track rows
        // carry no thumbnail at all, see [InnertubeParser.parseResponsiveListItem]
        // — and a row that reaches [MediaTagger.artworkFor] with a null url is a
        // track saved with no cover in the file and none in [SavedSongMetadata]
        // either, so nothing downstream can draw one afterwards.
        // `MainViewModel.withArtwork` normally fills those in as a page loads and
        // covers the usual route here; this is the backstop for a list that
        // reached this function some other way, and it is worth having precisely
        // because the failure is silent and permanent — the file is written
        // without a cover, and re-downloading adopts the untagged copy rather
        // than replacing it.
        val songs = requested
            .filter { it.videoId !in saved }
            .map { song ->
                val cover = from?.thumbnailUrl
                if (song.thumbnailUrl.isNullOrBlank() && !cover.isNullOrBlank()) {
                    song.copy(thumbnailUrl = cover)
                } else {
                    song
                }
            }
        // Asked here as well as inside [Downloads.enqueue] — not instead of it.
        // Enqueue is the invariant and has to refuse whoever calls it, including
        // the storage-permission continuation below, which resumes long enough
        // after this check for the connection to have changed under it. This is
        // the one place that knows the tap was for forty tracks and can say so
        // once, rather than leaving forty identical failed rows to be read.
        val blocked = songs.isNotEmpty() && !AppSettings.downloadsAllowedNow &&
            songs.none { com.music.bitchord.playback.AudioCache.isSongFullyCached(it.videoId) }
        if (songs.isNotEmpty() && !blocked) {
            val needsStorage = DownloadStore.needsLegacyPermission() &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) != PackageManager.PERMISSION_GRANTED

            // Asked for here rather than at launch because here is where it means
            // something: a download is the first thing this app does that the user
            // is expected to walk away from.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }

            if (needsStorage) {
                downloadPending = songs
                downloadPendingFrom = from
                downloadPendingOptions = formatOptions
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                songs.forEach {
                    Downloads.enqueue(context, it, from?.title, formatOption = formatOptions[it.videoId])
                }
                if (from != null) Downloads.markRequested(from.id, songs.map { it.videoId })
            }
        }
        // Recorded for everything that was asked for, not just what still has to
        // be fetched: a release whose tracks are already on the device is still
        // that release, and the point of the record is to group them. Skipped
        // only when the whole batch was refused, since then there will be
        // nothing on disk for it to group.
        if (from != null && !blocked && Downloads.shouldRecordCollection(from)) {
            Downloads.rememberCollection(from, requested)
            // A collection cover is not part of any audio file. Cache the
            // header image separately so its Downloads card still has artwork
            // with no connection, then atomically replace the remote URL in
            // the persisted collection record.
            if (!from.thumbnailUrl.isNullOrBlank()) {
                scope.launch(Dispatchers.IO) {
                    MediaTagger.cacheArtwork(context.applicationContext, from.thumbnailUrl)
                        ?.let { Downloads.rememberCollectionArtwork(from.id, it) }
                }
            }
        }
        when {
            // The row's own icon reports a queued download, so a single tap
            // normally needs no toast — but a refused one leaves the row exactly
            // as it was, and a button that visibly does nothing is worse than a
            // long message. So this one is said whatever the count.
            blocked -> Toast.makeText(
                context,
                context.getString(R.string.wifi_only_download_refusal),
                Toast.LENGTH_LONG,
            ).show()
            requested.size > 1 -> {
                val message = if (songs.isEmpty()) {
                    context.getString(R.string.already_downloaded)
                } else {
                    context.resources.getQuantityString(
                        R.plurals.downloading_song_count,
                        songs.size,
                        songs.size,
                    )
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
    /**
     * One track on its own, which is never a release.
     *
     * A track reached through AutoPlay or a radio queue often has no duration
     * string at all — YouTube's watch-queue rows don't always send
     * `lengthText` — while the player itself knows exactly how long the same
     * track runs once it has loaded. Backfilled from there when it's the song
     * on screen, so downloading it isn't handed a duration of zero and
     * silently skipped for lyrics — see [LyricsTag.forTrack].
     */
    val downloadSong: (Song) -> Unit = { song ->
        val withDuration = if (song.durationMillis() <= 0L &&
            player.song?.videoId == song.videoId && player.durationMs > 0L
        ) {
            song.copy(durationText = formatDurationText(player.durationMs))
        } else {
            song
        }
        val failedIds = Downloads.failedFormatIdsFor(song.videoId)
        formatPickerSong = withDuration to failedIds
    }

    // Content padding leaves room for the frosted bar above and the tab bar
    // (plus mini player) below, so nothing is ever trapped under the glass.
    //
    // The top is measured off the bar rather than guessed at: the bar is pinned
    // under the status bar inset, and that inset varies by device and by window,
    // so a fixed number only ever lines up on the one device it was picked on.
    // See [topBarContentPadding].
    val listPadding = PaddingValues(
        top = topBarContentPadding(),
        bottom = if (player.song != null) 210.dp else 140.dp,
    )
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val homeListPadding = PaddingValues(
        top = statusBarTop + 6.dp,
        bottom = listPadding.calculateBottomPadding(),
    )
    val floatingBarsHeight = remember { mutableIntStateOf(0) }

    // What colour the page currently under the bars is. The fades either end
    // of the screen are flat colour wherever their blur has least to say, so
    // handing them the theme's background puts a black band on a page that is
    // washed in an artwork's colour instead. Off a detail page this resolves
    // to the theme's background anyway, which is exactly right there.
    //
    // An artist page is coloured from Apple's art when it has some, so this has
    // to read the same source the page does or the bars stay the YouTube photo's
    // colour while the page beneath them has moved on.

    // One set of numbers for the cards, the page, the stories and the shared
    // picture, so they cannot disagree. Read while any of them is on screen —
    // which includes the Library tab, since the cards live at the top of it.
    // See [rememberReplayState].
    val replayOpen = showReplay || replayStory != null || showReplayShare ||
        (selectedTab == TAB_LIBRARY && detail == null && !showSettings)
    val (replay, setReplayPeriod) = rememberReplayState(replayOpen)
    val replayCards = remember(replay.summary) {
        replay.summary?.takeUnless { it.isEmpty }?.cards(context).orEmpty()
    }

    // ---- The track in the player ----
    // Whatever started this track knew its title and its artwork, but rarely
    // which album or artist page it belongs to. Fill that in while the player
    // is actually up — when the sheet is raised, so playing an album from the
    // mini player still costs nothing.
    val playerShowing = showNowPlaying
    var links by remember { mutableStateOf<Song?>(null) }
    LaunchedEffect(player.song?.videoId) {
        links = null
        linksLoading = false
        val current = player.song ?: return@LaunchedEffect
        val primaryName = current.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() }
            ?: current.artist.substringBefore(",").substringBefore("&").trim()
        if (primaryName.isNotBlank()) {
            com.music.bitchord.data.ArtistAvatarCache.resolveInBackground(primaryName)
        }
        if (current.albumId != null && current.artistId != null) return@LaunchedEffect
        linksLoading = true
        val resolved = YtMusicRepository.trackLinks(current.videoId).getOrNull()
        links = resolved
        val canonicalName = resolved?.artists?.firstOrNull()?.name?.takeIf { it.isNotBlank() }
            ?: resolved?.artist?.substringBefore(",")?.substringBefore("&")?.trim()
        if (!canonicalName.isNullOrBlank()) {
            com.music.bitchord.data.ArtistAvatarCache.resolveInBackground(canonicalName)
        }
        linksLoading = false
    }
    val playerSong = player.song?.let { current ->
        val extra = links?.takeIf { it.videoId == current.videoId } ?: return@let current
        val canonicalArtist = extra.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() }
            ?: extra.artist.takeIf { it.isNotBlank() }
        val canonicalArtistId = extra.artists.firstOrNull()?.browseId?.takeIf { it.isNotBlank() }
            ?: extra.artistId
        current.copy(
            artist = if (current.artist.isBlank() || (current.artistId == null && canonicalArtist != null)) {
                canonicalArtist ?: current.artist
            } else {
                current.artist
            },
            artistId = current.artistId ?: canonicalArtistId,
            artists = current.artists.ifEmpty { extra.artists },
            albumId = current.albumId ?: extra.albumId,
            albumName = current.albumName ?: extra.albumName,
        )
    }
    // The three-dot menu snapshots the track into songActions when it's opened,
    // so a menu opened before the lookup above resolves would otherwise be
    // stuck without album/artist rows even after the ids come in. Keep it in
    // sync while it's showing this track.
    LaunchedEffect(playerSong) {
        if (playerSong != null && songActions?.videoId == playerSong.videoId) {
            songActions = playerSong
        }
    }

    // The player's whole parameter list, kept apart from the sheet that
    // mounts it so the sheet's own setup reads on its own.
    val nowPlaying: @Composable (Song) -> Unit = { song ->
        // Lyrics state is the player's alone; collecting it in the root
        // recomposed the whole app on every lyrics emission.
        val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
        val lyricsSource by viewModel.lyricsSource.collectAsStateWithLifecycle()
        val lyricsChecked by viewModel.lyricsChecked.collectAsStateWithLifecycle()
        val lyricsProviderStates by viewModel.lyricsProviderStates
            .collectAsStateWithLifecycle()
        val likeStatuses by viewModel.likeStatuses.collectAsStateWithLifecycle()
        val effectiveSong = optimisticVersionSong?.takeIf {
            it.videoId == convertedAudioId || it.videoId == keepVideoId ||
            it.videoId == song.videoId ||
            it.videoId == YtMusicRepository.cachedAudioVersion(song.videoId)?.videoId
        } ?: song
        val displayedSong = activeRadioSeed
            ?.takeIf { (videoId, _) -> effectiveSong.radioName == null && videoId == effectiveSong.videoId }
            ?.let { (videoId, name) ->
                effectiveSong.copy(
                    radioName = name,
                    playbackSource = name,
                    playbackSourceType = PlaybackSourceType.SHARED_LINK,
                    playbackSourceId = videoId,
                )
            }
            ?: effectiveSong
        val playedBy = partyState
            .takeIf {
                it.inParty && it.playback.track?.videoId == displayedSong.videoId
            }
            ?.playback
            ?.let { playback ->
                playback.startedByName?.takeIf(String::isNotBlank)
                    ?: partyState.members.firstOrNull {
                        it.memberId == playback.startedBy
                    }?.displayName?.takeIf(String::isNotBlank)
            }
        NowPlayingScreen(
            song = displayedSong,
            playedBy = playedBy,
            accountName = account?.name,
            windowWidth = windowWidth,
            windowHeight = windowHeight,
            isPlaying = player.isPlaying,
            isLoading = playPauseBusy,
            position = player.position,
            durationMs = player.durationMs,
            audioVersionSwitching = switchingAudioVersion,
            qualityUpgraded = player.isQualityUpgraded,
            onPlayPause = { togglePlayPause() },
            onNext = { controller?.seekToNextMediaItem() },
            onPrevious = { controller?.seekToPrevious() },
            onBlockedControl = showHostOnlyNotice,
            onSeekFraction = { fraction ->
                controller?.let { player ->
                    // Read at the moment of the seek, not from the
                    // polled snapshot the screen draws with: a track
                    // change updates the current item before it updates
                    // the duration, so a fraction dropped seconds after
                    // a transition would otherwise be scaled by the
                    // previous song's length.
                    val duration = player.duration
                    if (duration > 0) {
                        player.seekTo(
                            (fraction * duration).toLong()
                                .coerceIn(0L, (duration - SEEK_END_GUARD_MS).coerceAtLeast(0L)),
                        )
                    }
                }
            },
            onSeek = { target ->
                controller?.let { player ->
                    // Clamped here rather than at each caller because
                    // not every caller can clamp. The scrubber's target
                    // is a fraction of the duration and cannot overrun,
                    // but a tapped lyric line seeks to a timestamp from
                    // whichever transcription matched on title, artist
                    // and duration — and a match against a slightly
                    // longer master puts every line late, so a tap near
                    // the end asks for a position past the end of this
                    // stream. Media3 answers that by clamping to the
                    // final millisecond, which ends the track and starts
                    // the next one: tapping the last line of a song
                    // skipped it.
                    val duration = player.duration
                    player.seekTo(
                        if (duration > 0) {
                            target.coerceIn(0L, (duration - SEEK_END_GUARD_MS).coerceAtLeast(0L))
                        } else {
                            target.coerceAtLeast(0L)
                        },
                    )
                }
            },
            queue = player.queue,
            queueIndex = player.queueIndex,
            hasPrevious = player.hasPrevious,
            hasNext = player.hasNext,
            repeatMode = player.repeatMode,
            shuffleEnabled = shuffleEnabled,
            autoplayEnabled = autoplayEnabled,
            signedIn = signedIn,
            likeStatus = likeStatuses[song.videoId] ?: LikeStatus.INDIFFERENT,
            onToggleLike = { viewModel.toggleLike(song.videoId) },
            // Offline Star is for permanent files only: Downloads and Local
            // Music show it, cached songs and online streams never do.
            starVisible = displayedSong.isOfflineStarEligible(),
            isStarred = OfflineStarLogic.isStarred(offlineStarRecords, displayedSong),
            onToggleStar = { viewModel.toggleOfflineStar(displayedSong) },
            // The service owns both the queue and the Shuffle state. Keeping
            // the toggle on that side prevents the UI from changing the icon
            // before its asynchronous reorder command has actually landed.
            onToggleShuffle = { controller?.toggleShuffle() },
            onCycleRepeat = {
                controller?.let {
                    val next = when (it.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                    // Persist the new repeat mode so it survives app restarts.
                    AppSettings.setRepeatMode(next)
                    // Nothing else to do here: PlaybackService watches the
                    // repeat mode itself and takes AutoPlay's tracks out of
                    // the queue for the duration of repeat-all — and, unlike
                    // this screen, is still around to put them back when the
                    // loop ends.
                    it.repeatMode = next
                }
            },
            onToggleAutoplay = {
                // PlaybackService owns the setting and queue extension so
                // this path and the notification use exactly one loader.
                controller?.toggleAutoplay()
            },
            onJumpTo = { index ->
                controller?.let { c ->
                    // The session applies the jump plan to its own player (see
                    // its seekTo override); editing the queue from here would
                    // round-trip every item through the controller and lose
                    // their bounded-window metadata. The session also settles
                    // playWhenReady after the jump, so a paused queue stays
                    // paused and a playing one carries on.
                    c.seekTo(index, 0L)
                }
            },
            onRemoveFromQueue = { controller?.removeMediaItem(it) },
            onMoveInQueue = { from, to -> controller?.moveMediaItem(from, to) },
            onQueueDragActiveChange = { active -> controller?.setQueueDragActive(active) },
            // The enriched copy, not player.song — otherwise the menu
            // hides the album and artist rows even once their browse
            // ids have been resolved.
            onOpenMenu = {
                menuFromPlayer = true
                songMenuStartsWithSleepTimer = false
                songMenuOrigin = null
                songActions = song
            },
            onShare = {
                // A device file's media-store URI is not a watch id. Guarding
                // here as well as at the button keeps a redirected tap from
                // sending a dead link.
                if (displayedSong.hasShareableVideoId) {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(
                            Intent.EXTRA_TEXT,
                            "https://music.youtube.com/watch?v=${displayedSong.videoId}",
                        )
                    }
                    context.startActivity(Intent.createChooser(sendIntent, displayedSong.title))
                }
            },
            onOpenSleepTimer = {
                menuFromPlayer = true
                songMenuStartsWithSleepTimer = true
                songMenuOrigin = null
                songActions = song
            },
            onOpenEqualizer = {
                // Straight to the equalizer page, but not through Settings:
                // no settingsSubScreen and no showSettings, so back returns
                // to the player with no Settings page in between (see
                // closeEqualizer). Whatever page the player was raised over
                // stays untouched underneath. The player comes down so the
                // page is not drawn under its sheet.
                equalizerFromPlayer = true
                showEqualizer = true
                dismissPlayer()
            },
            sleepTimerActive = sleepTimerActive,
            onOpenAlbum = { id ->
                // The page is pushed first (by id, or by album name when
                // unlinked); only then does the player come down, so the
                // tap never lands on a dismissed player and nothing else.
                viewModel.openAlbum(
                    title = song.albumName ?: song.title,
                    browseId = id,
                    artist = song.artist,
                    thumbnailUrl = song.thumbnailUrl,
                    seedSongs = listOf(song),
                )
                dismissPlayer()
                showReplay = false
                settingsSubScreen = null
            },
            // A credit opens its artist by channel id when it has one and
            // by exact name when it doesn't; either way the page is pushed
            // before the player dismisses, and a name that resolves to
            // nothing says so on its own page — never a toast over a
            // player that already went away.
            onOpenArtist = { id, name ->
                viewModel.openArtist(name = name, browseId = id, seedSongs = listOf(song))
                dismissPlayer()
                showReplay = false
                settingsSubScreen = null
            },
            onOpenPlaybackSource = openSource@{
                val sourceType = displayedSong.playbackSourceType ?: PlaybackSourceType.QUEUE
                val sourceTitle = displayedSong.playbackSource
                    ?: displayedSong.albumName
                    ?: queueLabel
                val sourceId = displayedSong.playbackSourceId

                // A context link is navigation, not another page stacked over
                // Now Playing. Clear the current route before restoring it.
                dismissPlayer()
                viewModel.clearDetail()
                showSettings = false
                showAccountScrobbling = false
                showSources = false
                showListenTogether = false
                showWearOs = false
                showEqualizer = false
                showReplay = false
                settingsSubScreen = null
                showHistory = false
                showDiscord = false
                showSpotify = false
                libraryShowAll = null

                when (sourceType) {
                    PlaybackSourceType.BROWSE -> {
                        viewModel.closeMoodGenre()
                        val id = sourceId?.takeIf { it.isNotBlank() }
                        val type = id?.let { viewModel.browseTypeOf(it) }
                            ?.takeIf { it != BrowseType.OTHER }
                        if (type != null) {
                            viewModel.openEntity(type, id, sourceTitle)
                        } else if (id != null) {
                            viewModel.openDetail(id, sourceTitle)
                        }
                    }
                    PlaybackSourceType.HOME -> {
                        viewModel.closeMoodGenre()
                        selectedTab = TAB_HOME
                    }
                    PlaybackSourceType.SEARCH -> {
                        viewModel.closeMoodGenre()
                        selectedTab = TAB_SEARCH
                    }
                    PlaybackSourceType.HISTORY -> showHistory = true
                    PlaybackSourceType.REPLAY -> {
                        replayLandingPage = ReplayStoryPage.INTRO
                        showReplay = true
                    }
                    PlaybackSourceType.EXPLORE -> selectedTab = TAB_EXPLORE
                    PlaybackSourceType.SHARED_LINK -> {
                        val id = sourceId ?: return@openSource
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("https://music.youtube.com/watch?v=$id"),
                            ),
                        )
                    }
                    // Handled inside NowPlayingScreen by opening its queue.
                    PlaybackSourceType.QUEUE -> Unit
                }
            },
            lyrics = lyrics,
            lyricsSource = lyricsSource,
            lyricsProviderStates = lyricsProviderStates,
            onSelectLyricsProvider = viewModel::selectLyricsProvider,
            lyricsUnavailable = lyricsChecked && lyrics.isNullOrEmpty(),
            lyricsOffsetOpen = showLyricsOffset,
            onDismissLyricsOffset = { showLyricsOffset = false },
            onListenTogether = {
                // The player is a sheet over the page, so it has to come down
                // for the page to be read at all.
                dismissPlayer()
                showSettings = true
                showListenTogether = true
            },
            onClearQueue = {
                // Keep what's playing and context/autoplay; drop user-queued tracks.
                controller?.let { c ->
                    QueueCoordinator.clearUserQueue(c)
                }
            },
        )
    }

    val rootColorScheme = MaterialTheme.colorScheme
    val rootAmoledBlack = LocalAmoledBlack.current
    val rootDynamicTheme = LocalDynamicTheme.current
    val rootAmbientBrush = remember(rootColorScheme, rootAmoledBlack, rootDynamicTheme) {
        ambientBackdropBrush(rootColorScheme, rootAmoledBlack, rootDynamicTheme)
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(rootAmbientBrush),
    ) {
        // A pushed album/artist/playlist page replaces the tab content but
        // leaves the tab bar and mini player in place.
        // Replay's three layers unwind in the order they were opened. Ahead of
        // every other handler because they are drawn over everything else.
        BackHandler(enabled = seeAllShelf != null) { seeAllShelf = null }
        BackHandler(enabled = showMixHub && seeAllShelf == null) { showMixHub = false }
        BackHandler(enabled = showPlaylistsHub && seeAllShelf == null) { showPlaylistsHub = false }
        BackHandler(enabled = showReplayShare) { showReplayShare = false }
        BackHandler(enabled = replayStory != null && !showReplayShare) { replayStory = null }
        BackHandler(
            enabled = showReplay && replayStory == null && !showReplayShare,
        ) {
            if (settingsSubScreen == "replay") {
                // Dismiss Replay overlay and return to SettingsSheet beneath.
                showReplay = false
                settingsSubScreen = null
            } else {
                showReplay = false
            }
        }
        BackHandler(
            enabled = detail != null && !showSettings && !showAccountScrobbling && !showSources && !showListenTogether && !showWearOs &&
                !showEqualizer && !showReplay,
        ) { viewModel.closeDetail() }
        BackHandler(enabled = selectedMoodGenre != null && detail == null && !showSettings && !showReplay) {
            viewModel.closeMoodGenre()
        }
        BackHandler(enabled = showDiscord) {
            showDiscord = false
        }
        BackHandler(enabled = showSpotify && detail == null) {
            showSpotify = false
        }
        BackHandler(enabled = showAccountScrobbling && !showDiscord && !showSpotify) {
            showAccountScrobbling = false
            if (settingsSubScreen == "account_scrobbling") settingsSubScreen = null
        }
        BackHandler(enabled = showSources && !showExtensions) {
            showSources = false
            if (settingsSubScreen == "sources") settingsSubScreen = null
        }
        BackHandler(enabled = showExtensions) { showExtensions = false }
        BackHandler(enabled = showListenTogether) {
            showListenTogether = false
            if (settingsSubScreen == "listen_together") settingsSubScreen = null
        }
        BackHandler(enabled = showWearOs) {
            showWearOs = false
            if (settingsSubScreen == "wear_os") settingsSubScreen = null
        }
        BackHandler(enabled = showEqualizer) { closeEqualizer() }
        // One back step out of Settings, or out of any tab but Home, lands on
        // Home rather than exiting — only Home itself hands back to the system,
        // which is what actually closes/minimizes the app.
        BackHandler(enabled = showSettings && !showSpotify && !showAccountScrobbling && !showSources && !showListenTogether && !showWearOs && !showEqualizer && !showReplay) {
            showSettings = false
            // Only when Settings was the whole of what was on screen. Opened
            // over Replay or over a release page, closing it reveals that again
            // rather than throwing both away.
            if (detail == null && !showReplay) selectedTab = TAB_HOME
        }
        BackHandler(
            enabled = detail == null && !showSettings && !showAccountScrobbling && !showSpotify &&
                !showSources && !showListenTogether && !showWearOs && !showEqualizer && !showReplay && selectedMoodGenre == null &&
                selectedTab != TAB_HOME,
        ) {
            selectedTab = TAB_HOME
        }
        BackHandler(enabled = showListenBrainzLogin) { showListenBrainzLogin = false }
        BackHandler(enabled = discordDialog != null) { discordDialog = null }
        BackHandler(enabled = editingSource != null) { editingSource = null }
        BackHandler(enabled = editingPartyServer) { editingPartyServer = false }
        BackHandler(enabled = editingSignatureApi) { editingSignatureApi = false }
        BackHandler(enabled = showHistory) { showHistory = false }
        // Disabled while a detail page is open over the grid: that one's own
        // BackHandler below has to close first, or back would skip past it
        // straight to Library. See [onLibraryItemClick].
        BackHandler(enabled = libraryShowAll != null && detail == null) { libraryShowAll = null }
        BackHandler(enabled = detailActiveShelf != null) { detailActiveShelf = null }

        // On a tablet the page and the player stand side by side rather than
        // one over the other: everything a phone stacks in a single column —
        // the feed, the frosted bars, the tab row — becomes the left half of
        // a row, and the player is the right. Off a tablet the row has the
        // one child it always had and changes nothing.
        // Which of the two page recordings runs. The Liquid Glass chrome
        // (GlassNavBar, floating top-bar surfaces, account selector) samples
        // the layerBackdrop; Haze surfaces are the non-glass chrome
        // (MiniPlayer, FloatingBottomBar, top-bar fallback) plus the
        // transient frosted dialogs/menus hosted at this root. Recording
        // both on every frame was the double-record: in glass mode no
        // persistent surface reads haze, so the haze source records only
        // while a transient frosted surface is up (plus a short tail for
        // its exit animation), and under Reduce dynamic blur every haze
        // consumer fills solid, so it never records at all. In non-glass
        // mode the backdrop layer is already off and haze is the one
        // recording, exactly as before.
        val transientHazeSurfaceOpen = songActions != null || browseActions != null ||
            showSpotifyImportDialog || showLyricsSources || songSortMenuOpen ||
            folderMenuOpen || showAccountSelector || showAppLanguage ||
            showTranslationLanguage || showListenBrainzLogin || showWebDavEditor ||
            showSmbEditor || uploadConflict != null || discordDialog != null ||
            editingPartyServer || editingSignatureApi || editingSource != null ||
            confirmJioSaavn
        var hazeExitTail by remember { mutableStateOf(false) }
        LaunchedEffect(transientHazeSurfaceOpen) {
            if (transientHazeSurfaceOpen) {
                hazeExitTail = true
            } else if (hazeExitTail) {
                delay(300L)
                hazeExitTail = false
            }
        }
        val hazeRecording = !reduceDynamicBlur &&
            (!glassActive || transientHazeSurfaceOpen || hazeExitTail)

        // Home callbacks, remembered once: inline lambdas at the HomeScreen
        // call site were recreated on every root recomposition (player
        // state ticks included), handing the whole feed fresh parameters
        // and defeating skipping shelf by shelf. The rememberUpdatedState
        // holders keep the latest body — with its current captures — while
        // the wrapper handed down never changes identity.
        val latestHomeItemClick by rememberUpdatedState<(ShelfItem, String) -> Unit>(
            { item, shelfTitle ->
            // Time-of-Day shelf only (never a card
            // whose title happens to match a slot):
            // exact tapped track, or that track
            // alone — never mix[0] by fallback.
            if (com.music.bitchord.playback.smart.RecommendationEngine.isTimeOfDayTitle(shelfTitle)) {
                val mix = com.music.bitchord.playback.smart.RecommendationEngine.getTimeOfDayTracks()
                val startIndex = mix.indexOfFirst { it.videoId == item.videoId }
                when {
                    startIndex >= 0 -> playFrom(
                        mix, startIndex,
                        QueueSource(shelfTitle, PlaybackSourceType.HOME),
                    )
                    shelfSong(item) != null -> playRadio(
                        shelfSong(item)!!,
                        QueueSource(shelfTitle, PlaybackSourceType.HOME),
                    )
                    else -> openShelfEntity(item)
                }
                return@rememberUpdatedState
            }
            if (shelfTitle.equals("Your favorite artists", ignoreCase = true) ||
                shelfTitle.equals("Your Top Artists", ignoreCase = true) ||
                shelfTitle.equals("Top Artists", ignoreCase = true)
            ) {
                viewModel.openFavoriteArtist(
                    name = com.music.bitchord.data.ArtistAvatarCache.getDisplayName(item.title) ?: item.title,
                    browseId = item.browseId
                        ?: com.music.bitchord.data.ArtistAvatarCache.getBrowseId(item.title),
                    thumbnailUrl = com.music.bitchord.data.ArtistAvatarCache.get(item.title) ?: item.thumbnailUrl,
                )
                return@rememberUpdatedState
            }
            // Exact card-to-action mapping: the
            // card's own identity decides, never
            // an index or recomputed taste.
            when (val action = com.music.bitchord.data.model.homeTapAction(item, shelfTitle)) {
                is com.music.bitchord.data.model.HomeTapAction.SmartCollection -> {
                    // Seed-first when the card carries
                    // its seed: the exact cover track
                    // starts now, the resolved mix
                    // appends behind it. Without a
                    // seed the loading pill answers
                    // while the collection resolves.
                    val identity = com.music.bitchord.playback.smart
                        .RecommendationEngine.parseSmartMix(action.browseId)
                    val seedSong = identity?.seedVideoId?.let { seedId ->
                        Song(
                            videoId = seedId,
                            title = identity.seedTitle ?: item.title,
                            artist = identity.seedArtist ?: identity.artist,
                            thumbnailUrl = item.thumbnailUrl,
                        )
                    }
                    if (seedSong != null) {
                        pendingHomeTapTitle = null
                        val generationBefore = playRequestGeneration
                        playFrom(
                            listOf(seedSong), 0,
                            QueueSource(item.title, PlaybackSourceType.HOME),
                        )
                        val request = playRequestGeneration
                        // Same song already playing from another context:
                        // playFrom early-returned, so this mix must not
                        // append itself to that foreign queue.
                        if (request != generationBefore) scope.launch {
                            val (resolvedTitle, songs) =
                                viewModel.resolveSmartCollection(action.browseId)
                            if (request != playRequestGeneration) return@launch
                            appendResolvedMix(
                                seedSong, songs,
                                QueueSource(
                                    resolvedTitle.ifBlank { item.title },
                                    PlaybackSourceType.HOME,
                                ),
                                request,
                            )
                        }
                    } else {
                        val request = ++playRequestGeneration
                        pendingHomeTapTitle = item.title
                        scope.launch {
                            val (resolvedTitle, songs) =
                                viewModel.resolveSmartCollection(action.browseId)
                            // A later tap wins: a slow
                            // resolve must not overwrite it.
                            if (request != playRequestGeneration) return@launch
                            pendingHomeTapTitle = null
                            if (songs.isNotEmpty()) {
                                playFrom(
                                    songs, 0,
                                    QueueSource(
                                        resolvedTitle.ifBlank { item.title },
                                        PlaybackSourceType.HOME,
                                    ),
                                )
                            }
                        }
                    }
                }
                is com.music.bitchord.data.model.HomeTapAction.RadioMix -> {
                    // Seed-first: the exact track the
                    // card displays starts at once;
                    // the mix appends behind it when
                    // the radio lookup lands.
                    val seedSong = shelfSong(item)?.takeIf {
                        it.videoId == action.seedVideoId
                    } ?: Song(
                        videoId = action.seedVideoId,
                        title = item.title,
                        artist = InnertubeParser.artistFromSubtitle(item.subtitle),
                        thumbnailUrl = item.thumbnailUrl,
                    )
                    pendingHomeTapTitle = null
                    val generationBefore = playRequestGeneration
                    playFrom(
                        listOf(seedSong), 0,
                        QueueSource(item.title, PlaybackSourceType.HOME),
                    )
                    val request = playRequestGeneration
                    if (request != generationBefore) scope.launch {
                        val mixSongs = withContext(Dispatchers.IO) {
                            YtMusicRepository.radio(
                                action.seedVideoId,
                                action.playlistId,
                            ).getOrNull().orEmpty()
                        }
                        if (request != playRequestGeneration) return@launch
                        appendResolvedMix(
                            seedSong, mixSongs,
                            QueueSource(item.title, PlaybackSourceType.HOME),
                            request,
                        )
                    }
                }
                is com.music.bitchord.data.model.HomeTapAction.PlayPlaylist -> {
                    val request = ++playRequestGeneration
                    pendingHomeTapTitle = item.title
                    viewModel.collectSongs(action.browseId, item.thumbnailUrl) { result ->
                        if (request != playRequestGeneration) return@collectSongs
                        pendingHomeTapTitle = null
                        val songs = result.getOrNull().orEmpty()
                        if (songs.isNotEmpty()) {
                            playFrom(
                                songs, 0,
                                QueueSource(item.title, PlaybackSourceType.HOME),
                            )
                        } else {
                            openShelfEntity(item)
                        }
                    }
                }
                is com.music.bitchord.data.model.HomeTapAction.PlayTrack -> {
                    pendingHomeTapTitle = null
                    val song = shelfSong(item)
                    if (song != null) {
                        playRadio(
                            song,
                            QueueSource(shelfTitle, PlaybackSourceType.HOME),
                        )
                    } else {
                        openShelfEntity(item)
                    }
                }
                is com.music.bitchord.data.model.HomeTapAction.OpenPage -> {
                    pendingHomeTapTitle = null
                    openShelfEntity(item)
                }
            }
            },
        )
        val homeItemClick = remember {
            { item: ShelfItem, shelfTitle: String -> latestHomeItemClick(item, shelfTitle) }
        }
        // onShelfLongPress/openSongMenu are plain vals rebuilt each root
        // recomposition; same latest-holder treatment.
        val latestOnShelfLongPress by rememberUpdatedState(onShelfLongPress)
        val homeOnItemLongPress = remember {
            { item: ShelfItem -> latestOnShelfLongPress(item) }
        }
        val latestOpenSongMenu by rememberUpdatedState(openSongMenu)
        val offlineOnSongMenu = remember { { song: Song -> latestOpenSongMenu(song) } }
        val homeWordmark: @Composable () -> Unit = remember {
            {
                val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
                com.music.bitchord.ui.components.UmifyBrand(
                    height = 36.dp,
                    color = if (isLight) Color(0xFF121212) else Color.White,
                )
            }
        }
        val homeOnSignIn: () -> Unit = remember { { webSession = WebSessionMode.SIGN_IN } }
        val homeOnRefresh = remember { { viewModel.refresh(MainViewModel.Feed.HOME) } }
        val latestOnTabSelected by rememberUpdatedState(onTabSelected)
        val homeOnSearchClick = remember { { latestOnTabSelected(TAB_SEARCH) } }
        val latestHasDownloadError by rememberUpdatedState(hasDownloadError)
        val homeOnHistoryClick = remember {
            {
                focusErroredDownloads = latestHasDownloadError
                showHistory = true
                viewModel.loadHistory()
            }
        }
        val homeOnListenTogetherClick: () -> Unit = remember {
            {
                settingsSubScreen = "listen_together"
                showListenTogether = true
            }
        }
        val homeOnCategoryOrderChanged = remember {
            { order: List<com.music.bitchord.ui.screens.HomeMusicCategory> ->
                viewModel.saveCustomHomeCategoryOrder(order.map { it.name })
            }
        }
        val homeOnPlayCategorySongs = remember {
            { songs: List<Song>, index: Int, label: String ->
                playFrom(songs, index, QueueSource(label, PlaybackSourceType.HOME))
            }
        }
        val latestHomeInstantMixClick by rememberUpdatedState<() -> Unit>({
            val request = ++playRequestGeneration
            pendingHomeTapTitle = "Auto Mix"
            scope.launch {
                val mix = viewModel.getInstantMixQueue()
                if (request != playRequestGeneration) return@launch
                pendingHomeTapTitle = null
                if (mix.isNotEmpty()) {
                    playFrom(
                        mix,
                        0,
                        QueueSource("Auto Mix", PlaybackSourceType.HOME),
                    )
                }
            }
        })
        val homeOnInstantMixClick = remember { { latestHomeInstantMixClick() } }
        val offlineOnExitOfflineMode = remember {
            { AppSettings.setOfflineModeEnabled(false) }
        }
        val offlineOnOpenFolder = remember {
            { browseId: String, folderTitle: String, subtitle: String ->
                viewModel.openDetail(browseId, folderTitle, subtitle)
            }
        }
        val offlineOnPlay = remember {
            { songs: List<Song>, index: Int, source: String ->
                if (songs.isNotEmpty() && index in songs.indices) {
                    playFrom(songs, index, QueueSource(source, PlaybackSourceType.HOME))
                }
            }
        }
        val offlineOnShuffleAll = remember {
            { songs: List<Song>, source: String ->
                if (songs.isNotEmpty()) {
                    // Shuffled on the way in, like every other
                    // shuffle here: the queue is built in the
                    // service's own order, not reordered after.
                    QueueShuffle.enableForNextQueue()
                    playFrom(
                        songs,
                        songs.indices.random(),
                        QueueSource(source, PlaybackSourceType.HOME),
                    )
                }
            }
        }
        // Per-page saveable state (tab pages, Settings, Sources) survives
        // disposal: a buried page under an overlay, or a tab switched away
        // from, does not stay composed just to keep its scroll/state.
        val pageStateHolder = rememberSaveableStateHolder()
        // Whole-page glass recording gate: paused while the player covers
        // the page, during a tab switch's first frames, while the page is
        // scrolling/flinging, and while a transient haze surface is up (so
        // dialog-open records once, via haze, not twice). Glass samples
        // the last recorded layer meanwhile; content still draws fresh.
        val backdropGate = rememberBackdropRecordingGate()
        var backdropTabPause by remember { mutableStateOf(false) }
        LaunchedEffect(selectedTab) {
            backdropTabPause = true
            delay(260L)
            backdropTabPause = false
        }
        // Keep recording paused through the sheet's close animation too:
        // showNowPlaying flips false at close start, and resuming whole-page
        // glass recording mid-slide was a visible hitch on the way down.
        var backdropPlayerTail by remember { mutableStateOf(false) }
        LaunchedEffect(showNowPlaying) {
            if (showNowPlaying) {
                backdropPlayerTail = true
            } else if (backdropPlayerTail) {
                delay(350L)
                backdropPlayerTail = false
            }
        }
        val backdropPaused = showNowPlaying || backdropPlayerTail || backdropTabPause ||
            transientHazeSurfaceOpen || currentListState.isScrollInProgress
        LaunchedEffect(backdropPaused) { backdropGate.paused = backdropPaused }
        // Strip recording geometry: top bar box + blur halo; measured
        // floating bars + margin for halo/press-scale/pull-lift.
        val backdropDensity = LocalDensity.current
        val backdropTopStripPx = with(backdropDensity) {
            (statusBarTop + 60.dp).roundToPx()
        }
        val backdropBottomMarginPx = with(backdropDensity) { 72.dp.roundToPx() }
        backdropGate.topStripPx = { backdropTopStripPx }
        backdropGate.bottomStripPx = {
            val measured = floatingBarsHeight.intValue
            if (measured <= 0) 0 else measured + backdropBottomMarginPx
        }
        // Account selector is the one mid-screen glass consumer: one
        // full record while it is up (plus exit tail), strips otherwise.
        LaunchedEffect(showAccountSelector) {
            if (showAccountSelector) {
                backdropGate.fullRecordOnce = true
            } else if (backdropGate.fullRecordOnce) {
                delay(300L)
                backdropGate.fullRecordOnce = false
            }
        }
        // Page animations pause once the player sheet covers the page
        // (400ms in, so nothing snaps during slide-up).
        var pageAnimationsEnabled by remember { mutableStateOf(true) }
        LaunchedEffect(showNowPlaying) {
            if (showNowPlaying) {
                delay(400L)
                pageAnimationsEnabled = false
            } else {
                pageAnimationsEnabled = true
            }
        }
        CompositionLocalProvider(
            LocalPageAnimationsEnabled provides pageAnimationsEnabled,
        ) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                AnimatedContent(
                    targetState = when {
                        // Player origin wins over whatever page the player
                        // was raised over, without clearing it: back pops
                        // the equalizer, re-raises the player, and that page
                        // is still there when the player later comes down.
                        // Settings origin keeps the settingsSubScreen route
                        // below, preserving the Settings scroll beneath.
                        showEqualizer && equalizerFromPlayer -> "equalizer"
                        showSpotify && detail == null -> "spotify"
                        showDiscord -> "discord"
                        showHistory -> "history"
                        // `&& detail == null`: a card opened from the grid
                        // stacks a detail page over it exactly as one opened
                        // from the Library tab does — see
                        // [onLibraryItemClick] — so with both set this must
                        // give way to the `detail != null` branch below it
                        // rather than keep showing the grid underneath.
                        libraryShowAll != null && detail == null -> "library_show_all"
                        // When a sub-screen overlay is active, keep SettingsSheet
                        // mounted so its scroll position survives.  The overlay is
                        // rendered below the AnimatedContent block.
                        settingsSubScreen != null -> "settings"
                        showAccountScrobbling -> "account_scrobbling"
                        showSources -> "sources"
                        showListenTogether -> "listen_together"
                        showWearOs -> "wear_os"
                        showEqualizer -> "equalizer"
                        // Above Replay, not below it. The top bar's account
                        // button sets `showSettings` from every page including
                        // this one, so with Replay winning the tie the button
                        // was live, hit, and changed nothing on screen.
                        showSettings -> "settings"
                        showReplay -> "replay"
                        detail != null -> detail.browseId
                        else -> "$TAB_KEY$selectedTab"
                    },
                    // Tabs swap outright; everything else crossfades.
                    //
                    // A tab is not a place you travel to — the bar is the whole
                    // navigation and it carries its own movement — so a fade
                    // between two of them only ever reads as a stutter. And it
                    // cannot read as anything else: neither page paints a
                    // background, so a crossfade dissolves both through to the
                    // window and the switch dips through a dimmer frame in the
                    // middle. Pushing a page or raising Settings is a real
                    // change of context and keeps the fade.
                    //
                    // "Show all" swapping with the Library tab underneath it is
                    // the same case as a tab swap, not a pushed page: it's still
                    // that tab, just laid out as a grid instead of a row, sharing
                    // its background rather than painting its own — so this one
                    // pair gets the tab's no-fade swap too, in both directions, or
                    // the dip through a dim frame shows up on every hold of a
                    // card there. A card opened *from* the grid is a real page
                    // and keeps the fade, same as one opened from the row.
                    transitionSpec = {
                        val libraryTabKey = "$TAB_KEY$TAB_LIBRARY"
                        val libraryShowAllSwap = (initialState == "library_show_all" && targetState == libraryTabKey) ||
                            (targetState == "library_show_all" && initialState == libraryTabKey)
                        // Tab to tab swaps outright, as the comment above
                        // always said: fading two full pages composed both
                        // at once and dipped through a dim frame. Only
                        // pushed/non-tab pages keep the fade below.
                        val tabToTab = initialState.startsWith(TAB_KEY) &&
                            targetState.startsWith(TAB_KEY)
                        // Pushed page -> tab (tab tap clears detail in the
                        // same frame): fading kept both full pages composed
                        // over a paused, stale backdrop — the overlap
                        // glitch. Swap outright like tab-to-tab.
                        val pushedToTab = targetState.startsWith(TAB_KEY) &&
                            !initialState.startsWith(TAB_KEY)
                        if (libraryShowAllSwap || tabToTab || pushedToTab || reducePlayerMotion) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            // Pushed pages resolve in one short fade. The old
                            // 180ms fade-plus-scale kept both full screens
                            // composing, laying out and recording into the
                            // glass backdrop under a scale layer; 120ms with
                            // no scale is the same surface resolving, sooner.
                            fadeIn(tween(120)) togetherWith fadeOut(tween(100))
                        }
                    },
                    modifier = Modifier
                        .then(
                            if (hazeRecording) Modifier.hazeSource(hazeState) else Modifier,
                        )
                        .then(
                            if (glassActive) {
                                Modifier
                                    // Not under "reduce dynamic blur": nothing
                                    // samples the layer then, and recording a
                                    // whole page into one for no reader is the
                                    // cost that setting exists to remove.
                                    .then(
                                        if (glassSamplesBackdrop) {
                                            Modifier.layerBackdrop(appBackdrop, backdropGate)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    // Every page's scroll passes through here, so
                                    // the glass bar collapses on all of them
                                    // without each one having to know about it.
                                    .nestedScroll(navBarScroll)
                            } else {
                                Modifier
                            },
                        ),
                    label = "content",
                ) { key ->
                    // Every branch below reads `key` rather than the state that
                    // produced it. The two are the same thing only for the page
                    // being entered: the one on its way out is still composed,
                    // and asking it what is selected *now* has it redraw itself
                    // as its own replacement — which then fades out from under
                    // the identical copy fading in behind it.
                    val live = detailStack.lastOrNull()?.takeIf {
                        it.browseId == key && key != "settings" && key != "account_scrobbling" &&
                            key != "discord" && key != "replay" && key != "history" &&
                            key != "library_show_all"
                    }
                    // Held for the same reason, one step further on: a popped
                    // page is off the stack before it has finished animating
                    // out, so `live` goes null under it and it would spend its
                    // exit drawing whatever is underneath instead of itself.
                    // Per slot, since each is remembered against its own key.
                    val held = remember(key) { mutableStateOf(live) }
                    if (live != null) held.value = live
                    val page = held.value
                    // This state belongs to this AnimatedContent slot, not to
                    // whichever detail happens to be at the top of the stack
                    // while the slot is fading out.
                    val pageDetailListState = remember(key) {
                        detailListStates.getOrPut(key) { LazyListState() }
                    }
                    if (key == "history") {
                        // Full progress map, collected only while this page
                        // is composed — see downloadSummary at the root.
                        val activeDownloads by com.music.bitchord.download.Downloads.active
                            .collectAsStateWithLifecycle()
                        val historyState by viewModel.history.collectAsStateWithLifecycle()
                        HistoryScreen(
                            state = historyState,
                            listState = historyListState,
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            activeDownloads = activeDownloads,
                            focusErroredDownloads = focusErroredDownloads,
                            onSongClick = { songs, index ->
                                playFrom(songs, index, QueueSource(historyLabel, PlaybackSourceType.HISTORY))
                            },
                            onSongLongPress = openSongMenu,
                            onSongSwipe = onSongSwipe,
                            onRetry = viewModel::loadHistory,
                            contentPadding = listPadding,
                        )
                    } else if (key == "library_show_all") {
                        libraryShowAll?.let { shelf ->
                            LibraryGridPage(
                                shelf = shelf,
                                gridState = libraryShowAllGridState,
                                onItemClick = onLibraryItemClick,
                                onItemLongPress = onBrowseLongPress,
                                // Only the Playlists shelf can grow one — see
                                // [PlaylistShelf].
                                onNewPlaylist = if (shelf.title == YtMusicRepository.PLAYLISTS_SHELF) {
                                    { creatingPlaylist = true }
                                } else {
                                    null
                                },
                                contentPadding = listPadding,
                            )
                        }
                    } else if (key == "replay") {
                        ReplayScreen(
                            state = replay,
                            holder = account?.name.orEmpty(),
                            onPeriodChange = setReplayPeriod,
                            onOpenStory = { replayStory = it },
                            // A track tapped on a chart is one the user already
                            // knows they like, so it starts a station off itself
                            // rather than queueing the chart it was on — the
                            // same reading [playRadio] makes of a search hit.
                            onPlaySong = playReplaySong,
                            onOpenArtist = openReplayArtist,
                            onOpenAlbum = openReplayAlbum,
                            onShare = {
                                replaySharePage = null
                                showReplayShare = true
                            },
                            contentPadding = listPadding,
                            listState = replayListState,
                            landingPage = replayLandingPage,
                        )
                    } else if (key == "spotify") {
                        SpotifyLibraryScreen(
                            onOpenPlaylist = { playlist ->
                                viewModel.openDetail(
                                    browseId = SPOTIFY_PAGE_PREFIX + playlist.id,
                                    title = playlist.name,
                                    subtitle = playlist.owner ?: context.getString(R.string.spotify),
                                    thumbnailUrl = playlist.imageUrl,
                                    type = BrowseType.PLAYLIST,
                                )
                            },
                            onOpenLogin = { showSpotifyLogin = true },
                            onOpenTokenSetup = { showSpotifyCanvasAuth = true },
                            onImportSpotifyPlaylist = { showSpotifyImportDialog = true },
                            contentPadding = listPadding,
                        )
                    } else if (key == "discord") {
                        DiscordScreen(
                            song = player.song,
                            positionMs = { player.position.positionMs },
                            durationMs = player.durationMs,
                            onOpenLogin = { showDiscordLogin = true },
                            onOpenDialog = { discordDialog = it },
                            contentPadding = listPadding,
                        )
                    } else if (key == "account_scrobbling") {
                        AccountAndScrobblingScreen(
                            signedIn = signedIn,
                            account = account,
                            channelName = selectedChannelName,
                            onSignIn = {
                                showAccountScrobbling = false
                                showSettings = false
                                webSession = WebSessionMode.SIGN_IN
                            },
                            onSwitchChannel = {
                                viewModel.loadChannels()
                                showAccountSelector = true
                            },
                            onSignOut = { viewModel.signOut() },
                            onOpenListenBrainzLogin = { showListenBrainzLogin = true },
                            onOpenDiscord = { showDiscord = true },
                            onOpenSpotify = { showSpotify = true },
                            contentPadding = listPadding,
                        )
                    } else if (key == "sources") {
                        // Extensions overlays this page opaquely; dispose
                        // Sources beneath it, holder keeps its state.
                        if (!showExtensions) {
                        pageStateHolder.SaveableStateProvider("sources") {
                        SourcesScreen(
                            contentPadding = listPadding,
                            onEditSource = { editingSource = it },
                            onEditWebDav = { showWebDavEditor = true },
                            onEditSmb = { showSmbEditor = true },
                            onConfirmJioSaavn = { confirmJioSaavn = true },
                            onOpenExtensions = { showExtensions = true },
                        )
                        }
                        }
                    } else if (key == "wear_os") {
                        WearOsScreen(contentPadding = listPadding)
                    } else if (key == "listen_together") {
                        ListenTogetherScreen(
                            signedIn = signedIn,
                            inviteCode = activeJamInviteCode,
                            inviteServer = activeJamInviteServer,
                            onInviteHandled = {
                                activeJamInviteCode = null
                                activeJamInviteServer = null
                            },
                            onSignIn = {
                                showListenTogether = false
                                showSettings = false
                                webSession = WebSessionMode.SIGN_IN
                            },
                            contentPadding = listPadding,
                            onEditServer = { editingPartyServer = true },
                        )
                    } else if (key == "equalizer") {
                        EqualizerScreen(contentPadding = listPadding)
                    } else if (key == "settings") {
                        // Buried under a sub-screen overlay: dispose the
                        // composition (its ~85 collects and scroll column)
                        // instead of keeping it live beneath an opaque
                        // surface; the holder restores its saveable state
                        // (scroll included) on pop.
                        if (settingsSubScreen == null) {
                        pageStateHolder.SaveableStateProvider("settings") {
                        SettingsScreen(
                            windowWidth = windowWidth,
                            previewSong = player.song,
                            signedIn = signedIn,
                            account = account,
                            onSignIn = {
                                showSettings = false
                                webSession = WebSessionMode.SIGN_IN
                            },
                            onAccountScrobbling = {
                                settingsSubScreen = "account_scrobbling"
                                showAccountScrobbling = true
                            },
                            onEqualizer = {
                                equalizerFromPlayer = false
                                settingsSubScreen = "equalizer"
                                showEqualizer = true
                            },
                            onOpenReplay = {
                                settingsSubScreen = "replay"
                                replayLandingPage = ReplayStoryPage.INTRO
                                showReplay = true
                            },
                            onLyricsSources = { showLyricsSources = true },
                            onTranslationLanguage = { showTranslationLanguage = true },
                            onSources = {
                                settingsSubScreen = "sources"
                                showSources = true
                            },
                            onListenTogether = {
                                settingsSubScreen = "listen_together"
                                showListenTogether = true
                            },
                            onWearOs = {
                                settingsSubScreen = "wear_os"
                                showWearOs = true
                            },
                            onSpotifyCanvasAuth = { showSpotifyCanvasAuth = true },
                            onAppLanguage = { showAppLanguage = true },
                            onEditSignatureApi = { editingSignatureApi = true },
                            onToggleAutoplay = {
                                val c = controller
                                if (c != null) {
                                    c.toggleAutoplay()
                                } else {
                                    AppSettings.setAutoplay(!AppSettings.autoplay.value)
                                }
                            },
                            contentPadding = listPadding,
                        )
                        }
                        }
                    } else if (page != null) {
                        val releaseLibrary by viewModel.releaseLibrary
                            .collectAsStateWithLifecycle()
                        // Local Music, Downloads and the other device folders are
                        // this same release page: the header any playlist has, then
                        // Songs / Artists / Albums under it. An album or artist
                        // picked there opens as a page of its own — see LocalGroups.
                        val folder = if (page.browseId.isDeviceFolder()) {
                            val isDownloads = page.browseId == "local:downloads"
                            val isLocalMusic = page.browseId == "local:all"
                            val folderSongs = (page.songs as? UiState.Success)?.data.orEmpty()
                            // Only the Downloads folder has releases behind it: Local
                            // Music is files this app never asked for, so there is
                            // nothing on record about how they were grouped. Keyed on
                            // the record as well as the list, so downloading an album
                            // while its folder is open adds the folder rather than
                            // waiting for the page to be reopened.
                            val downloadCollections = remember(folderSongs, savedCollections, isDownloads) {
                                if (isDownloads) Downloads.collectionsAmong(folderSongs) else emptyList()
                            }
                            LocalFolder(
                                state = localFolderStates.getOrPut(page.browseId) { LocalFolderState() },
                                sort = folderSortOf(page.browseId),
                                viewType = folderViewTypeOf(page.browseId),
                                collections = downloadCollections,
                                selectable = isDownloads || isLocalMusic,
                                onOpenGroup = viewModel::openLocalGroup,
                                onGroupLongPress = { group ->
                                    openBrowseMenu(
                                        BrowseTarget(
                                            browseId = group.browseId,
                                            title = group.title,
                                            subtitle = group.subtitle,
                                            thumbnailUrl = group.thumbnailUrl,
                                            type = group.type,
                                            songs = group.songs,
                                            downloadId = group.downloadId,
                                        ),
                                    )
                                },
                                onDelete = if (isDownloads || isLocalMusic) {
                                    { selected -> deleteSelectedTracks(selected, isDownloads) }
                                } else {
                                    null
                                },
                                onUpload = if (isDownloads &&
                                    com.music.bitchord.data.webdav.WebDavConfig.isConfigured(webdavUrl)
                                ) {
                                    { selected -> uploadToWebDav(selected) }
                                } else {
                                    null
                                },
                            )
                        } else {
                            null
                        }
                        // An album page's rows carry no album name of their own — the
                        // release is billed once, in the header the rows hang under — so
                        // the page title is stamped on as they leave for the download
                        // queue or the track menu. Without it every track saved from an
                        // album arrives in the Downloads folder with nothing to group it
                        // under, and its Albums tab stays empty however much is in it.
                        val withAlbum: (Song) -> Song = { song ->
                            if (page.type == BrowseType.ALBUM) {
                                song.copy(albumName = song.albumName ?: page.title)
                            } else {
                                song
                            }
                        }
                        // The visible list can be one render behind the page
                        // while fill-in is completing. For a local release
                        // handoff, cancel that fill and use the newest complete
                        // page snapshot; Cast deliberately keeps the old full
                        // queue path.
                        fun playDetailSongs(songs: List<Song>, index: Int) {
                            // Do not cancel a page's fill-in merely because a
                            // listener tapped while the host owns playback.
                            if (ListenTogether.state.value.controlsLocked) {
                                refusedByHost()
                                return
                            }
                            val selected = songs.getOrNull(index)
                            if (isSameSong(selected, player.song)) {
                                if (!player.isPlaying) controller?.play()
                                if (reducePlayerMotion) showNowPlaying = true else playerSheetMotion.open()
                                return
                            }
                            val pageSongs =
                                (page.songs as? UiState.Success)?.data.orEmpty()
                            val pageSongKeys = pageSongs.map { it.contextEntryKey() }
                            val inPage = selected?.contextEntryKey() in pageSongKeys
                            // A suggested row is not a member of this playlist:
                            // label it as suggested and claim no playlist id,
                            // so the queue never pretends it came from inside.
                            val source = if (inPage) {
                                QueueSource(
                                    page.title,
                                    PlaybackSourceType.BROWSE,
                                    page.browseId,
                                )
                            } else {
                                QueueSource(
                                    page.title + " \u00b7 " +
                                        context.getString(R.string.suggested),
                                    PlaybackSourceType.BROWSE,
                                    null,
                                )
                            }
                            // The displayed list is the context: a filtered,
                            // searched, sorted or top-20 view queues exactly
                            // what is on screen, never the whole page behind
                            // it. Only an unfiltered full-page tap may use
                            // the fresher snapshot and its continuation.
                            val displayedIsFullPage =
                                songs.map { it.contextEntryKey() } == pageSongKeys
                            val useBounded =
                                (page.type == BrowseType.ALBUM ||
                                    page.type == BrowseType.PLAYLIST ||
                                    page.type == BrowseType.ARTIST) &&
                                    inPage &&
                                    !CastController.state.value.casting
                            val latestPage = if (useBounded && displayedIsFullPage) {
                                viewModel.takePlaybackContext(page.browseId)
                            } else {
                                null
                            }
                            val latestSongs = latestPage
                                ?.let { (it.songs as? UiState.Success)?.data.orEmpty() }
                                ?.map(withAlbum)
                                ?.takeIf { it.isNotEmpty() }
                            val queue = latestSongs ?: songs.map(withAlbum)
                            if (queue.isEmpty()) return
                            val queueIndex = selected?.let { tapped ->
                                queue.indexOfFirst { it.contextEntryKey() == tapped.contextEntryKey() }
                            }?.takeIf { it >= 0 } ?: index
                            playFrom(
                                queue,
                                queueIndex.coerceIn(queue.indices),
                                source,
                                boundedContext = useBounded,
                                continuationToken = if (displayedIsFullPage) {
                                    latestPage?.continuation ?: page.continuation
                                } else {
                                    null
                                },
                            )
                        }
                        androidx.compose.runtime.key(page.browseId) {
                        DetailScreen(
                            page = page,
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            listState = pageDetailListState,
                            activeShelf = detailActiveShelf,
                            onActiveShelfChange = { detailActiveShelf = it },
                            // Album/playlist playback hands the page snapshot to
                            // the service, which then owns continuation loading.
                            onSongClick = ::playDetailSongs,
                            onSongLongPress = { openSongMenu(withAlbum(it)) },
                            onSongSwipe = { onSongSwipe(withAlbum(it)) },
                            onShuffle = { songs ->
                                if (songs.isNotEmpty()) {
                                    // Shuffle goes on first so the queue is built shuffled
                                    // as it is set — the random pick here only decides
                                    // which track leads it.
                                    QueueShuffle.enableForNextQueue()
                                    playDetailSongs(songs, songs.indices.random())
                                }
                            },
                            // A section card opens as what it is — album,
                            // playlist or artist by its own type/id/subtitle,
                            // by name when it carries no id — never forced
                            // to ALBUM and never a silent no-op.
                            onSectionItemClick = { item ->
                                val sectionSong = shelfSong(item)
                                if (sectionSong != null) {
                                    playRadio(
                                        sectionSong,
                                        QueueSource(page.title, PlaybackSourceType.BROWSE, page.browseId),
                                    )
                                } else {
                                    openShelfEntity(item)
                                }
                            },
                            onSectionItemLongPress = onBrowseLongPress,
                            // Only the page on its way in answers to the bar's
                            // search button; one fading out keeps its list whole.
                            searching = detailSearching && page.browseId == detail?.browseId,
                            onSearchingChange = { detailSearching = it },
                            onArtistClick = { id, name ->
                                viewModel.openArtist(name = name, browseId = id)
                            },
                            onAddSuggested = { song -> viewModel.addSuggestedSong(page.browseId, song) },
                            // Saving is an account action, so it isn't offered to a
                            // guest at all — same as the like and add-to-playlist rows
                            // in the track menu.
                            onToggleLibrary = if (signedIn) {
                                { viewModel.toggleLibrary(page.browseId) }
                            } else {
                                null
                            },
                            onAddSongs = if (
                                page.type == BrowseType.PLAYLIST &&
                                signedIn &&
                                page.library == null &&
                                !isEntityFallbackPageId(page.browseId) &&
                                !page.browseId.startsWith("spotify:") &&
                                !page.browseId.startsWith("local:")
                            ) {
                                { addSongsTargetPage = page }
                            } else {
                                null
                            },
                            isExternalLiked = page.browseId in likedPlaylistIds,
                            onToggleExternalLike = if (
                                page.type == BrowseType.PLAYLIST &&
                                !(signedIn && viewModel.playlistOwned.collectAsStateWithLifecycle().value[page.browseId] == true) &&
                                !isEntityFallbackPageId(page.browseId) &&
                                !page.browseId.startsWith("local:") &&
                                !page.browseId.startsWith("spotify:")
                            ) {
                                { viewModel.toggleLikePlaylist(page.browseId) }
                            } else {
                                null
                            },
                            isExternalSaved = savedPlaylists.any { it.id == page.browseId } ||
                                (com.music.bitchord.data.model.isGeneratedPlaylistId(page.browseId) &&
                                    localPlaylists.any {
                                        it.id == com.music.bitchord.data.model
                                            .snapshotLocalPlaylistId(page.browseId)
                                    }),
                            onToggleExternalSave = if (
                                page.type == BrowseType.PLAYLIST &&
                                !(signedIn && viewModel.playlistOwned.collectAsStateWithLifecycle().value[page.browseId] == true) &&
                                !isEntityFallbackPageId(page.browseId) &&
                                !page.browseId.startsWith("local:") &&
                                !page.browseId.startsWith("spotify:")
                            ) {
                                {
                                    // A generated playlist (Year Recap, mixes)
                                    // is a recipe, not a list: saving it
                                    // snapshots its current tracks locally
                                    // so they survive the source changing.
                                    if (com.music.bitchord.data.model
                                            .isGeneratedPlaylistId(page.browseId)
                                    ) {
                                        if (viewModel.isGeneratedSnapshotSaved(page.browseId)) {
                                            viewModel.removeGeneratedSnapshot(page.browseId)
                                        } else {
                                            viewModel.saveGeneratedSnapshot(
                                                browseId = page.browseId,
                                                title = page.title,
                                                subtitle = page.subtitle.orEmpty(),
                                                thumbnailUrl = page.thumbnailUrl,
                                            )
                                        }
                                    } else {
                                        viewModel.toggleSavePlaylist(
                                            browseId = page.browseId,
                                            title = page.title,
                                            subtitle = page.subtitle.orEmpty(),
                                            thumbnailUrl = page.thumbnailUrl,
                                            trackCount = (page.songs as? UiState.Success)?.data?.size ?: 0,
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            onClonePlaylist = if (
                                page.type == BrowseType.PLAYLIST &&
                                !isEntityFallbackPageId(page.browseId) &&
                                !page.browseId.startsWith("local:") &&
                                !page.browseId.startsWith("spotify:")
                            ) {
                                { cloneTarget = page }
                            } else {
                                null
                            },
                            // Same rule for the artist page's subscribe circle:
                            // a channel subscription is the account's, so a
                            // guest is never shown the button.
                            onToggleSubscription = if (signedIn) {
                                { viewModel.toggleSubscription(page.browseId) }
                            } else {
                                null
                            },
                            releaseLibrary = releaseLibrary,
                            onLoadReleaseLibrary = viewModel::loadReleaseLibrary,
                            onToggleReleaseLibrary = if (signedIn) {
                                viewModel::toggleReleaseLibrary
                            } else {
                                null
                            },
                            songSort = songSort,
                            folder = folder,
                            // Album/playlist track multi-select: entered by
                            // holding a track, or from the header overflow's
                            // Select songs. See releaseSelectionFor for the gate.
                            releaseSelection = releaseSelectionFor(page, folder != null),
                            onAddSelectedToPlaylist = { selected ->
                                // Album rows carry no album name of their own;
                                // stamp the page title on as they leave, as
                                // withAlbum does for the track menu.
                                playlistSongsTarget = selected.map(withAlbum)
                            },
                            onDownloadSelected = { selected ->
                                val stamped = selected.map(withAlbum)
                                val saved = Downloads.saved.value
                                val toFetch = stamped
                                    .distinctBy { it.videoId }
                                    .filter { it.videoId !in saved && it.localUri.isNullOrBlank() }
                                if (toFetch.isEmpty()) {
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.already_downloaded),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                } else {
                                    batchPicker = Triple(
                                        toFetch,
                                        stamped.distinctBy { it.videoId }.size - toFetch.size,
                                        DownloadTarget(
                                            id = page.browseId,
                                            title = page.title,
                                            subtitle = page.subtitle.orEmpty(),
                                            thumbnailUrl = page.thumbnailUrl,
                                            // Billed as what it was picked from:
                                            // an album selection is not a playlist.
                                            playlist = page.type == BrowseType.PLAYLIST,
                                            // A selection picked out of a release
                                            // is not the release: tracks save
                                            // flatly into Music/UMtify with no
                                            // playlist/album entry created.
                                            recordCollection = false,
                                        ),
                                    )
                                }
                            },
                            contentPadding = listPadding,
                        )
                        }
                    } else pageStateHolder.SaveableStateProvider(key) {
                    when (key.removePrefix(TAB_KEY).toIntOrNull() ?: selectedTab) {
                        // Online/offline is the same tab changing face,
                        // not a pushed page: swap outright instead of
                        // composing both feeds through a fade (which also
                        // compounded with the outer page transition).
                        TAB_HOME -> AnimatedContent(
                            targetState = showOfflineHome,
                            transitionSpec = {
                                EnterTransition.None togetherWith ExitTransition.None
                            },
                            label = "HomeFeed",
                        ) { offline ->
                            // Page-scoped collects: these StateFlows were
                            // collected in the root, so every Home emission
                            // re-executed the whole app body. Here only
                            // this tab slot recomposes.
                            val homeState by viewModel.home.collectAsStateWithLifecycle()
                            val homeLoadingMore by viewModel.homeLoadingMore
                                .collectAsStateWithLifecycle()
                            val homeRecentlyPlayedLoading by viewModel
                                .homeRecentlyPlayedLoading.collectAsStateWithLifecycle()
                            val homeSmartShelvesLoading by viewModel
                                .homeSmartShelvesLoading.collectAsStateWithLifecycle()
                            val offlineSegment by viewModel.offlineSegment
                                .collectAsStateWithLifecycle()
                            val offlineHome by viewModel.offlineHome
                                .collectAsStateWithLifecycle()
                            if (offline) {
                                OfflineHomeScreen(
                                    data = offlineHome,
                                    listState = offlineHomeListState,
                                    contentPadding = homeListPadding,
                                    title = stringResource(R.string.listen_now),
                                    networkAvailable = internetAvailable,
                                    manualOffline = offlineModeEnabled,
                                    onExitOfflineMode = offlineOnExitOfflineMode,
                                    onOpenFolder = offlineOnOpenFolder,
                                    onOpenOfflineStar = viewModel::openOfflineStar,
                                    onOpenGroup = viewModel::openLocalGroup,
                                    onPlay = offlineOnPlay,
                                    onShuffleAll = offlineOnShuffleAll,
                                    currentSong = player.song,
                                    isPlaying = player.isPlaying,
                                    segment = offlineSegment,
                                    onSegmentChange = viewModel::selectOfflineSegment,
                                    onSongMenu = offlineOnSongMenu,
                                    onAudioPermissionGranted =
                                        viewModel::onOfflineAudioPermissionGranted,
                                    onDismissRecoveryNotice =
                                        viewModel::dismissOfflineRecoveryNotice,
                                )
                            } else if (showMixHub || showPlaylistsHub || seeAllShelf != null) {
                                val hubData = (homeState as? com.music.bitchord.data.model.UiState.Success)
                                    ?.data.orEmpty()
                                val hubShelves = seeAllShelf?.let { listOf(it) }
                                    ?: if (showPlaylistsHub) {
                                        com.music.bitchord.ui.screens.playlistHubShelves(hubData)
                                    } else {
                                        com.music.bitchord.ui.screens.mixHubShelves(hubData)
                                    }
                                HomeScreen(
                                    // Never a blank page: skeleton while the
                                    // hub lane runs, honest empty + Retry
                                    // (hub lane, forced) when it found none.
                                    state = when {
                                        hubShelves.isNotEmpty() ->
                                            com.music.bitchord.data.model.UiState.Success(hubShelves)
                                        homeSmartShelvesLoading ->
                                            com.music.bitchord.data.model.UiState.Loading
                                        else -> com.music.bitchord.data.model.UiState.Error(
                                            stringResource(
                                                when {
                                                    seeAllShelf != null ->
                                                        R.string.auto_empty_playlists_subtitle
                                                    showPlaylistsHub ->
                                                        R.string.auto_empty_playlists_title
                                                    else -> R.string.auto_empty_mixes_title
                                                },
                                            ),
                                        )
                                    },
                                    listState = rememberLazyListState(),
                                    currentSong = player.song,
                                    isPlaying = player.isPlaying,
                                    title = seeAllShelf?.title ?: stringResource(
                                        if (showPlaylistsHub) R.string.playlists else R.string.mix_hub_title,
                                    ),
                                    wordmark = homeWordmark,
                                    signedIn = signedIn,
                                    onSignIn = homeOnSignIn,
                                    onItemClick = homeItemClick,
                                    onItemLongPress = homeOnItemLongPress,
                                    onRetry = { viewModel.ensureHubShelves(force = true) },
                                    // Hub pages never show the Home smart
                                    // skeletons: those hold the favorite-
                                    // artists slot, which hub pages do not
                                    // have, so they rendered as two grey
                                    // rows over already-loaded shelves.
                                    smartShelvesLoading = false,
                                    refreshing = MainViewModel.Feed.HOME in refreshing,
                                    onRefresh = { viewModel.refreshHub() },
                                    pullState = homePull,
                                    contentPadding = homeListPadding,
                                    categories = emptyList(),
                                    preserveShelfOrder = true,
                                    cacheIdentity = accountCacheIdentity(activeAccountId, activeProfileId),
                                    showTimeOfDayMixes = false,
                                    onInstantMixClick = homeOnInstantMixClick,
                                )
                            } else {
                                HomeScreen(
                                    state = homeState,
                                    listState = homeListState,
                                    currentSong = player.song,
                                    isPlaying = player.isPlaying,
                                    title = stringResource(R.string.listen_now),
                                    wordmark = homeWordmark,
                                    signedIn = signedIn,
                                    onSignIn = homeOnSignIn,
                                    onItemClick = homeItemClick,
                                    onItemLongPress = homeOnItemLongPress,
                                    onRetry = viewModel::loadHome,
                                    refreshing = MainViewModel.Feed.HOME in refreshing,
                                    onRefresh = homeOnRefresh,
                                    pullState = homePull,
                                    contentPadding = homeListPadding,
                                    onLoadMore = null,
                                    loadingMore = homeLoadingMore,
                                    recentlyPlayedLoading = homeRecentlyPlayedLoading,
                                    smartShelvesLoading = homeSmartShelvesLoading,
                                    pendingTapTitle = pendingHomeTapTitle,
                                    onSearchClick = homeOnSearchClick,
                                    onHistoryClick = homeOnHistoryClick,
                                    hasDownloadError = hasDownloadError,
                                    activeDownloadsCount = activeDownloadsCount,
                                    onListenTogetherClick = homeOnListenTogetherClick,
                                    categories = viewModel.rankedHomeCategories.collectAsStateWithLifecycle().value,
                                    showTimeOfDayMixes = AppSettings.showTimeOfDayMixes.collectAsStateWithLifecycle().value,
                                    onCategoryOrderChanged = homeOnCategoryOrderChanged,
                                    selectedCategory = viewModel.selectedHomeCategory.collectAsStateWithLifecycle().value,
                                    onCategorySelected = viewModel::selectHomeCategory,
                                    categorySongs = viewModel.homeCategorySongs.collectAsStateWithLifecycle().value,
                                    categoryLoading = viewModel.homeCategoryLoading.collectAsStateWithLifecycle().value,
                                    onPlayCategorySongs = homeOnPlayCategorySongs,
                                    onInstantMixClick = homeOnInstantMixClick,
                                    lightHome = true,
                                    onMixHubClick = {
                                        viewModel.ensureHubShelves()
                                        showMixHub = true
                                    },
                                    onPlaylistsClick = {
                                        viewModel.ensureHubShelves()
                                        showPlaylistsHub = true
                                    },
                                    onShelfSeeAll = { shelf -> seeAllShelf = shelf },
                                    cacheIdentity = accountCacheIdentity(activeAccountId, activeProfileId),
                                )
                            }
                        }
                        TAB_EXPLORE -> {
                            val exploreState by viewModel.explore
                                .collectAsStateWithLifecycle()
                            val exploreHomeState by viewModel.home.collectAsStateWithLifecycle()
                            val moodGenreShelves by viewModel.moodGenreShelves
                                .collectAsStateWithLifecycle()
                            val exploreOrder by AppSettings.exploreCardOrder
                                .collectAsStateWithLifecycle()
                            selectedMoodGenre?.let { category ->
                            MoodGenrePlaylistsScreen(
                                title = category.title,
                                state = moodGenreShelves,
                                listState = moodGenreListState,
                                onItemClick = { item ->
                                    val videoId = item.videoId
                                    if (videoId == null) {
                                        openShelfEntity(item)
                                    } else {
                                        // The queue is the filtered category
                                        // page itself, bounded: radio
                                        // continuation used to drift out of
                                        // the genre/language the card
                                        // promised within a few tracks.
                                        val pageSongs = (
                                            moodGenreShelves as?
                                                com.music.bitchord.data.model.UiState.Success
                                            )?.data.orEmpty()
                                            .flatMap { it.items }
                                            .filter { !it.videoId.isNullOrBlank() }
                                            .distinctBy { it.videoId }
                                            .map { row ->
                                                Song(
                                                    videoId = row.videoId.orEmpty(),
                                                    title = row.title,
                                                    artist = InnertubeParser
                                                        .artistFromSubtitle(row.subtitle),
                                                    thumbnailUrl = row.thumbnailUrl,
                                                    playbackSource = category.title,
                                                    playbackSourceType =
                                                        PlaybackSourceType.EXPLORE,
                                                    playbackSourceId = category.browseId,
                                                )
                                            }
                                        val index = pageSongs.indexOfFirst {
                                            it.videoId == videoId
                                        }
                                        if (index >= 0) {
                                            playFrom(
                                                pageSongs,
                                                index,
                                                QueueSource(
                                                    category.title,
                                                    PlaybackSourceType.EXPLORE,
                                                    category.browseId,
                                                ),
                                                boundedContext = true,
                                            )
                                        }
                                    }
                                },
                                onRetry = { viewModel.openMoodGenre(category) },
                                contentPadding = listPadding,
                            )
                        } ?: ExploreScreen(
                            state = exploreState,
                            listState = exploreListState,
                            onCategoryClick = viewModel::openMoodGenre,
                            onRetry = viewModel::loadExplore,
                            refreshing = MainViewModel.Feed.EXPLORE in refreshing,
                            onRefresh = { viewModel.refresh(MainViewModel.Feed.EXPLORE) },
                            pullState = explorePull,
                            contentPadding = homeListPadding,
                            customOrder = exploreOrder,
                            onReorder = AppSettings::setExploreCardOrder,
                            onSearchClick = { onTabSelected(TAB_SEARCH) },
                            extraShelves = com.music.bitchord.ui.screens.exploreShelves(
                                (exploreHomeState as? com.music.bitchord.data.model.UiState.Success)?.data.orEmpty(),
                            ),
                            onShelfItemClick = homeItemClick,
                        )
                        }
                        TAB_SEARCH -> {
                            val results by viewModel.results.collectAsStateWithLifecycle()
                            val searchLoadingMore by viewModel.searchLoadingMore
                                .collectAsStateWithLifecycle()
                            val searchScrollReset by viewModel.searchScrollReset
                                .collectAsStateWithLifecycle()
                            val searchHistory by viewModel.searchHistory
                                .collectAsStateWithLifecycle()
                            val searchSuggestions by viewModel.suggestions
                                .collectAsStateWithLifecycle()
                            val libraryResults by viewModel.libraryResults
                                .collectAsStateWithLifecycle()
                            val offlineSearch by viewModel.offlineSearch
                                .collectAsStateWithLifecycle()
                            val addonResults by viewModel.addonResults
                                .collectAsStateWithLifecycle()
                            val query by viewModel.query.collectAsStateWithLifecycle()
                            val filter by viewModel.filter.collectAsStateWithLifecycle()
                            val searchSource by viewModel.searchSource
                                .collectAsStateWithLifecycle()
                            SearchScreen(
                            query = query,
                            onQueryChange = viewModel::onQueryChange,
                            filter = filter,
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            onFilterChange = viewModel::onFilterChange,
                            results = results,
                            loadingMore = searchLoadingMore,
                            onLoadMore = viewModel::loadMoreSearchResults,
                            listState = searchListState,
                            scrollResetTrigger = searchScrollReset,
                            focusRequested = searchFocusRequested,
                            onFocusHandled = { searchFocusRequested = false },
                            // Search hits are alternatives to each other, not a running
                            // order — play the one tapped and build a station from it.
                            onSongClick = { songs, index ->
                                songs.getOrNull(index)?.let { song ->
                                    viewModel.recordEntity(SearchHistoryEntity(
                                        id = song.videoId,
                                        title = song.title,
                                        subtitle = song.artist.ifEmpty { "" },
                                        artworkUrl = song.thumbnailUrl,
                                        entityType = EntityType.TRACK,
                                    ))
                                    if (showOfflineHome || AppSettings.isOffline) {
                                        playFrom(
                                            songs,
                                            index,
                                            QueueSource(
                                                context.getString(R.string.offline_mode_on),
                                                PlaybackSourceType.SEARCH,
                                            ),
                                        )
                                    } else {
                                        playRadio(song, QueueSource(searchLabel, PlaybackSourceType.SEARCH))
                                    }
                                }
                            },
                            onSongLongPress = openSongMenu,
                            onSongSwipe = onSongSwipe,
                            onTopResultPlay = { song ->
                                viewModel.recordEntity(SearchHistoryEntity(
                                    id = song.videoId,
                                    title = song.title,
                                    subtitle = song.artist.ifEmpty { "" },
                                    artworkUrl = song.thumbnailUrl,
                                    entityType = EntityType.TRACK,
                                ))
                                if (showOfflineHome || AppSettings.isOffline) {
                                    playFrom(
                                        listOf(song),
                                        0,
                                        QueueSource(
                                            context.getString(R.string.offline_mode_on),
                                            PlaybackSourceType.SEARCH,
                                        ),
                                    )
                                } else {
                                    playRadio(song, QueueSource(searchLabel, PlaybackSourceType.SEARCH))
                                }
                            },
                            onTopResultPlaylist = { song ->
                                viewModel.recordEntity(SearchHistoryEntity(
                                    id = song.videoId,
                                    title = song.title,
                                    subtitle = song.artist.ifEmpty { "" },
                                    artworkUrl = song.thumbnailUrl,
                                    entityType = EntityType.TRACK,
                                ))
                                viewModel.loadPlaylists()
                                playlistTarget = song
                            },
                            onBrowseClick = { item ->
                                viewModel.recordEntity(SearchHistoryEntity(
                                    id = item.browseId ?: "",
                                    title = item.title,
                                    subtitle = item.subtitle.ifBlank { "" },
                                    artworkUrl = item.thumbnailUrl,
                                    entityType = when (item.type) {
                                        BrowseType.ALBUM -> EntityType.ALBUM
                                        BrowseType.ARTIST -> EntityType.ARTIST
                                        BrowseType.PLAYLIST -> EntityType.PLAYLIST
                                        else -> EntityType.TRACK
                                    },
                                ))
                                viewModel.openEntity(
                                    type = item.type,
                                    browseId = item.browseId,
                                    title = item.title,
                                    subtitle = item.subtitle,
                                    thumbnailUrl = item.thumbnailUrl,
                                )
                            },
                            onBrowseLongPress = { item ->
                                // A search row does say what it is, so its own type is
                                // better than what the browse id can be read to mean.
                                // Artists included, as on every other shelf.
                                openBrowseMenu(
                                    BrowseTarget(
                                        browseId = item.browseId,
                                        title = item.title,
                                        subtitle = item.subtitle,
                                        thumbnailUrl = item.thumbnailUrl,
                                        type = item.type,
                                        downloadId = downloadIdFor(item.browseId),
                                    ),
                                )
                            },
                            history = searchHistory,
                            suggestions = searchSuggestions,
                            typeaheadResults = viewModel.typeaheadResults.collectAsStateWithLifecycle().value,
                            onSubmit = viewModel::submitSearch,
                            onRetrySearch = viewModel::retrySearch,
                            // Suggestions land in search history via searchFor → recordSearch.
                            // History items (onHistoryClick) navigate/play without re-logging.
                            onSuggestionClick = viewModel::searchFor,
                            onHistoryClick = { entity ->
                                // Tap a history entity: navigate to it or play it directly.
                                // Do NOT recordEntity here — tapping an existing history item
                                // must not update its timestamp and push it to the top.
                                when (entity.entityType) {
                                    EntityType.TRACK -> {
                                        if (entity.id.isBlank()) {
                                            // No video id stored: search the
                                            // title instead of playing nothing.
                                            viewModel.searchFor(
                                                listOf(entity.title, entity.subtitle)
                                                    .filter { it.isNotBlank() }
                                                    .joinToString(" "),
                                            )
                                        } else {
                                        // Play the track by its video id
                                        val song = com.music.bitchord.data.model.Song(
                                            videoId = entity.id,
                                            title = entity.title,
                                            artist = entity.subtitle,
                                            thumbnailUrl = entity.artworkUrl,
                                        )
                                        if (showOfflineHome || AppSettings.isOffline) {
                                            playFrom(
                                                listOf(song),
                                                0,
                                                QueueSource(
                                                    context.getString(R.string.offline_mode_on),
                                                    PlaybackSourceType.SEARCH,
                                                ),
                                            )
                                        } else {
                                            playRadio(
                                                song,
                                                QueueSource(entity.title, PlaybackSourceType.SEARCH),
                                            )
                                        }
                                        }
                                    }
                                    EntityType.ALBUM, EntityType.ARTIST, EntityType.PLAYLIST -> {
                                        // A blank stored id opens by title
                                        // and stated type, not a dead page.
                                        viewModel.openEntity(
                                            type = when (entity.entityType) {
                                                EntityType.ALBUM -> BrowseType.ALBUM
                                                EntityType.ARTIST -> BrowseType.ARTIST
                                                else -> BrowseType.PLAYLIST
                                            },
                                            browseId = entity.id.takeIf { it.isNotBlank() },
                                            title = entity.title,
                                            subtitle = entity.subtitle,
                                            thumbnailUrl = entity.artworkUrl,
                                        )
                                    }
                                }
                            },
                            onHistoryRemove = viewModel::removeSearch,
                            onHistoryClear = viewModel::clearSearchHistory,
                            onTypeaheadLongPress = openSongMenu,
                            contentPadding = listPadding,
                            topPadding = topBarContentPadding(),
                            // The field is in the top bar; see the bar's accessory.
                            showField = false,
                            isOffline = showOfflineHome || AppSettings.isOffline,
                            // The settings page's own two-state selector, so the
                            // app has one look for "pick one of these".
                            sourceSwitcher = {
                                SegmentedControl(
                                    options = listOf(
                                        stringResource(R.string.search_source_youtube),
                                        stringResource(R.string.library),
                                        if (AppSettings.hasAnyBuiltInLossless()) "Lossless Sources" else stringResource(R.string.search_source_addons),
                                    ),
                                    selectedIndex = searchSource.ordinal,
                                    onSelect = { index -> onSearchSourceChange(SearchSource.entries[index]) },
                                )
                            },
                            searchingLibrary = searchSource == SearchSource.LIBRARY,
                            libraryResults = libraryResults,
                            searchingAddons = searchSource == SearchSource.ADDONS,
                            addonResults = addonResults,
                            addonHistory = viewModel.addonSearchHistory.collectAsStateWithLifecycle().value,
                            onAddonHistoryClick = { term ->
                                viewModel.onQueryChange(term)
                                viewModel.submitSearch()
                            },
                            onAddonHistoryRemove = viewModel::removeAddonSearch,
                            onAddonHistoryClear = viewModel::clearAddonSearchHistory,
                            // The same queue opening the Local Music folder and
                            // tapping the row there would give.
                            onLibrarySongClick = { songs, index ->
                                playFrom(
                                    songs,
                                    index,
                                    if (searchSource == SearchSource.ADDONS) {
                                        QueueSource(
                                            context.getString(R.string.search_source_addons),
                                            PlaybackSourceType.BROWSE,
                                            "addons:search",
                                        )
                                    } else {
                                        QueueSource(
                                            context.getString(R.string.local_music),
                                            PlaybackSourceType.BROWSE,
                                            "local:all",
                                        )
                                    },
                                )
                            },
                            // Offline Mode's answer, when it has one. A tapped
                            // row plays the running order of the group it was
                            // found in, the same queue the folder itself opens.
                            offlineResults = offlineSearch,
                            offlineHint = stringResource(R.string.offline_search_hint),
                            onOfflineSongClick = { songs, index ->
                                playFrom(
                                    songs,
                                    index,
                                    QueueSource(
                                        context.getString(R.string.offline_mode_on),
                                        PlaybackSourceType.SEARCH,
                                    ),
                                )
                            },
                        )
                        }
                        else -> {
                            val libraryState by viewModel.library
                                .collectAsStateWithLifecycle()
                            val mostPlayedTracks by ListeningStats.mostPlayedFlow
                                .collectAsStateWithLifecycle()
                            val mostPlayedLoaded by ListeningStats.mostPlayedLoaded
                                .collectAsStateWithLifecycle()
                            val mostPlayedByPeriod by ListeningStats.mostPlayedByPeriod
                                .collectAsStateWithLifecycle()
                            val mostPlayedPeriodsLoaded by ListeningStats
                                .mostPlayedPeriodsLoaded.collectAsStateWithLifecycle()
                            val librarySnapshotShelves by viewModel.librarySnapshotShelves
                                .collectAsStateWithLifecycle()
                            val offlineHome by viewModel.offlineHome
                                .collectAsStateWithLifecycle()
                            LibraryScreen(
                            isOffline = showOfflineHome,
                            signedIn = signedIn,
                            state = libraryState,
                            listState = libraryListState,
                            onShelfItemClick = onLibraryItemClick,
                            // Every shelf here has a menu behind it now — the account's
                            // own playlists get rename and delete on top of what a saved
                            // album or a Liked Music card gets. Holding an artist still
                            // does nothing; see [onBrowseLongPress].
                            onShelfItemLongPress = onBrowseLongPress,
                            onNewPlaylist = { creatingPlaylist = true },
                            onImportSpotifyPlaylist = { showSpotifyImportDialog = true },
                            onShowAll = { shelf -> libraryShowAll = shelf },
                            replay = {
                                LibraryReplayEntry(
                                    cards = replayCards,
                                    loading = replay.loading,
                                    holder = account?.name.orEmpty(),
                                    memberSince = replay.memberSince,
                                    onOpenReplay = { page ->
                                        replayLandingPage = page
                                        showReplay = true
                                    },
                                )
                            },
                            onSignIn = { webSession = WebSessionMode.SIGN_IN },
                            onRetry = viewModel::loadLibrary,
                            refreshing = MainViewModel.Feed.LIBRARY in refreshing,
                            onRefresh = { viewModel.refresh(MainViewModel.Feed.LIBRARY) },
                            pullState = libraryPull,
                            contentPadding = homeListPadding,
                            // Offline, only the on-device folders: WebDAV/SMB/
                            // Spotify links would need the network this mode
                            // promises not to use.
                            links = libraryLinks().let { all ->
                                if (showOfflineHome) {
                                    all.filter {
                                        it.item.browseId?.startsWith("local:") == true
                                    }
                                } else {
                                    all
                                }
                            },
                            deviceItems = libraryDeviceItems(downloadedReleases) + localPlaylistItems,
                            // All offline-available songs (Downloads + Local
                            // Music + Cached), playable directly on Library.
                            offlineSongs = if (showOfflineHome) {
                                offlineHome?.allSongs.orEmpty()
                            } else {
                                emptyList()
                            },
                            offlineSongsLoading = showOfflineHome && offlineHome == null,
                            offlineSongsLabel = stringResource(R.string.offline_all_songs),
                            currentSong = player.song,
                            isPlaying = player.isPlaying,
                            onPlayOfflineSongs = { songs, index ->
                                playFrom(
                                    songs,
                                    index,
                                    QueueSource(
                                        context.getString(R.string.offline_all_songs),
                                        PlaybackSourceType.BROWSE,
                                    ),
                                )
                            },
                            onOfflineSongMenu = openSongMenu,
                            mostPlayed = mostPlayedTracks,
                            mostPlayedLoaded = mostPlayedLoaded,
                            mostPlayedByPeriod = mostPlayedByPeriod,
                            mostPlayedPeriodsLoaded = mostPlayedPeriodsLoaded,
                            mostPlayedResolvingIndex =
                                mostPlayedResolvingState.value?.second,
                            snapshotShelves = librarySnapshotShelves,
                            cacheIdentity = accountCacheIdentity(activeAccountId, activeProfileId),
                            onMostPlayedSongMenu = openSongMenu,
                            onPlayMostPlayed = { songs, index ->
                                playMostPlayed(songs, index, false)
                            },
                            onShuffleMostPlayed = { songs ->
                                if (songs.isNotEmpty()) {
                                    playMostPlayed(songs, songs.indices.random(), true)
                                }
                            },
                        )
                        }
                    }
                    }
                }

                // ---- Settings sub-screen overlays ----
                // When a sub-screen is opened from Settings, AnimatedContent keeps
                // "settings" as target so SettingsSheet stays mounted with its scroll.
                // Each overlay is wrapped in an opaque Surface so it fully obscures
                // the preserved SettingsSheet beneath — without it, both screens bleed
                // through each other and text becomes unreadable.
                //
                // Composed ahead of the top bar, inside the page's own Box: out at
                // the root they were drawn over the bar and swallowed its taps, so
                // these pages had no status-bar scrim, title or back button, and
                // Discord (pushed over Account) was covered by the page it opened
                // from — hence skipped while it is up.
                // A player-origin equalizer is the AnimatedContent page
                // above, so a sub-screen the player happened to be raised
                // over must not cover it; it reappears untouched on pop.
                when (
                    settingsSubScreen.takeUnless {
                        showDiscord || showSpotify || (showEqualizer && equalizerFromPlayer)
                    }
                ) {
                    "account_scrobbling" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            AccountAndScrobblingScreen(
                                signedIn = signedIn,
                                account = account,
                                channelName = selectedChannelName,
                                onSignIn = {
                                    settingsSubScreen = null
                                    showSettings = false
                                    webSession = WebSessionMode.SIGN_IN
                                },
                                onSwitchChannel = {
                                    viewModel.loadChannels()
                                    showAccountSelector = true
                                },
                                onSignOut = { viewModel.signOut() },
                                onOpenListenBrainzLogin = { showListenBrainzLogin = true },
                                onOpenDiscord = { showDiscord = true },
                                onOpenSpotify = { showSpotify = true },
                                contentPadding = listPadding,
                            )
                        }
                    }
                    "sources" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            SourcesScreen(
                                contentPadding = listPadding,
                                onEditSource = { editingSource = it },
                                onEditWebDav = { showWebDavEditor = true },
                                onEditSmb = { showSmbEditor = true },
                                onConfirmJioSaavn = { confirmJioSaavn = true },
                            onOpenExtensions = { showExtensions = true },
                            )
                        }
                    }
                    "wear_os" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            WearOsScreen(contentPadding = listPadding)
                        }
                    }
                    "listen_together" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            ListenTogetherScreen(
                                signedIn = signedIn,
                                inviteCode = activeJamInviteCode,
                                inviteServer = activeJamInviteServer,
                                onInviteHandled = {
                                    activeJamInviteCode = null
                                    activeJamInviteServer = null
                                },
                                onSignIn = {
                                    settingsSubScreen = null
                                    showSettings = false
                                    webSession = WebSessionMode.SIGN_IN
                                },
                                contentPadding = listPadding,
                                onEditServer = { editingPartyServer = true },
                            )
                        }
                    }
                    "equalizer" -> {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.background,
                        ) {
                            EqualizerScreen(contentPadding = listPadding)
                        }
                    }
                    "replay" -> {
                        if (showReplay && !showReplayShare) {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = MaterialTheme.colorScheme.background,
                            ) {
                                ReplayScreen(
                                    state = replay,
                                    holder = account?.name.orEmpty(),
                                    onPeriodChange = setReplayPeriod,
                                    onOpenStory = { replayStory = it },
                                    onPlaySong = playReplaySong,
                                    onOpenArtist = openReplayArtist,
                                    onOpenAlbum = openReplayAlbum,
                                    onShare = {
                                        replaySharePage = null
                                        showReplayShare = true
                                    },
                                    contentPadding = listPadding,
                                    listState = replayListState,
                                    landingPage = replayLandingPage,
                                )
                            }
                        }
                    }
                }

                // The top-bar footprint is transparent on every page so the
                // shared app-level gradient is continuous; its controls float
                // as separate circles in both the glass and blur materials.
                val isDetailVisible = detail != null &&
                    (detail.type == BrowseType.ALBUM ||
                        detail.type == BrowseType.PLAYLIST ||
                        detail.type == BrowseType.ARTIST) &&
                    !isLocalDetail && !showDiscord && !showHistory && !showSettings &&
                    !showAccountScrobbling && !showSources && !showListenTogether && !showWearOs && !showEqualizer && !showReplay
                // This is the bottom floor itself turned upside down, not a
                // separately maintained approximation. Both edges therefore
                // share the same curve, height and page-aware colour — including
                // the white theme background in light mode.
                // On an artist page the photograph and logo run up under the status
                // bar, and a fade across them would only muddy them. It comes in as
                // the page scrolls past that header, when content starts passing
                // under the bar and needs the cover.
                val artistListState = detail
                    ?.takeIf { isDetailVisible && it.type == BrowseType.ARTIST }
                    ?.let { detailListStates.getOrPut(it.browseId) { LazyListState() } }
                val topFadeAlpha by remember(artistListState) {
                    derivedStateOf {
                        val list = artistListState ?: return@derivedStateOf 1f
                        if (list.firstVisibleItemIndex > 0) return@derivedStateOf 1f
                        val header = list.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.index == 0 }?.size?.toFloat()
                            ?: return@derivedStateOf 0f
                        ((list.firstVisibleItemScrollOffset - header * TOP_FADE_START) /
                            (header * TOP_FADE_RAMP)).coerceIn(0f, 1f)
                    }
                }
                DetailChromeColor(detail, isDetailVisible) { chromePageColor ->
                    BottomFadeScrim(
                        pageColor = chromePageColor,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .rotate(180f)
                            .graphicsLayer { alpha = topFadeAlpha },
                    )
                }

                if (showExtensions) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        ExtensionsScreen(contentPadding = listPadding)
                    }
                }

                FrostedTopBar(
                    title = when {
                        // Matches the page target above: a player-origin
                        // equalizer titles itself over the page beneath.
                        showEqualizer && equalizerFromPlayer -> stringResource(R.string.equalizer)
                        showSpotify && detail == null -> stringResource(R.string.spotify)
                        showDiscord -> "Discord"
                        showHistory -> stringResource(R.string.history)
                        libraryShowAll != null && detail == null -> libraryShowAll?.title.orEmpty()
                        showAccountScrobbling -> stringResource(R.string.account_scrobbling)
                        showExtensions -> stringResource(R.string.extensions_title)
                        showSources -> stringResource(R.string.sources)
                        showListenTogether -> stringResource(R.string.listen_together)
                        showWearOs -> stringResource(R.string.wear_os_page_title)
                        showEqualizer -> stringResource(R.string.equalizer)
                        showSettings -> stringResource(R.string.settings)
                        showReplay -> stringResource(R.string.replay)
                        detail != null && detailActiveShelf != null -> detailActiveShelf?.title.orEmpty()
                        detail != null -> detail.title
                        selectedMoodGenre != null -> selectedMoodGenre?.title.orEmpty()
                        else -> tabs[selectedTab].let {
                            if (it.label == "Play") stringResource(R.string.listen_now) else it.label
                        }
                    },
                    // Every page, in either material, uses separated floating
                    // circles over the shared gradient — no full-width pane.
                    transparentBackdrop = true,
                    artworkPageChrome = true,
                    backButtonHazeState = hazeState,
                    trailingTitle = if (detail != null && detailActiveShelf != null) detail.title else null,
                    // Search has no large in-list header to hand the title back to —
                    // the field takes that space — so its bar title is always up.
                    scrolled = when {
                        showSettings || showAccountScrobbling || showSources || showListenTogether || showWearOs ||
                            showEqualizer ||
                            showDiscord || showHistory ||
                            (libraryShowAll != null && detail == null) ||
                            (detail != null && detailActiveShelf != null) ||
                            selectedMoodGenre != null -> true
                        // The page leads with its own large "Replay", so the bar
                        // stays out of the way until that has been scrolled off.
                        showReplay -> replayScrolled
                        detail != null -> detailScrolled
                        else -> scrolled || selectedTab == TAB_SEARCH
                    },
                    refreshing = currentFeed != null && currentFeed in refreshing,
                    pullFraction = { currentPull?.distanceFraction ?: 0f },
                    onBack = when {
                        // Same shared pop as the system back handler.
                        showEqualizer && equalizerFromPlayer -> closeEqualizer
                        showSpotify && detail == null -> ({ showSpotify = false })
                        showDiscord -> ({ showDiscord = false })
                        showHistory -> ({ showHistory = false })
                        libraryShowAll != null && detail == null -> ({ libraryShowAll = null })
                        showAccountScrobbling -> ({
                            showAccountScrobbling = false
                            if (settingsSubScreen == "account_scrobbling") settingsSubScreen = null
                        })
                        showExtensions -> ({ showExtensions = false })
                        showSources -> ({
                            showSources = false
                            if (settingsSubScreen == "sources") settingsSubScreen = null
                        })
                        showListenTogether -> ({
                            showListenTogether = false
                            if (settingsSubScreen == "listen_together") settingsSubScreen = null
                        })
                        showWearOs -> ({
                            showWearOs = false
                            if (settingsSubScreen == "wear_os") settingsSubScreen = null
                        })
                        showEqualizer -> closeEqualizer
                        settingsSubScreen != null -> ({ settingsSubScreen = null })
                        showSettings -> ({ showSettings = false })
                        showReplay -> ({ showReplay = false })
                        detailActiveShelf != null -> ({ detailActiveShelf = null })
                        detail != null -> ({ viewModel.closeDetail(); Unit })
                        selectedMoodGenre != null -> ({ viewModel.closeMoodGenre(); Unit })
                        else -> null
                    },
                    modifier = Modifier.align(Alignment.TopCenter),
                    // Only on the Search tab itself, not on anything pushed over it.
                    accessory = if (
                        selectedTab == TAB_SEARCH && detail == null && selectedMoodGenre == null &&
                        libraryShowAll == null && !showSettings && !showAccountScrobbling &&
                        !showSources && !showListenTogether && !showWearOs && !showEqualizer && !showDiscord &&
                        !showHistory && !showReplay
                    ) {
                        {
                            // The search field lives up here in the bar, beside the
                            // account photo, so it answers the nav bar's Search tap
                            // itself: focus and keyboard, the way the page used to.
                            val query by viewModel.query.collectAsStateWithLifecycle()
                            val searchSource by viewModel.searchSource
                                .collectAsStateWithLifecycle()
                            val keyboard = LocalSoftwareKeyboardController.current
                            LaunchedEffect(searchFocusRequested) {
                                if (searchFocusRequested) {
                                    searchFieldFocus.requestFocus()
                                    keyboard?.show()
                                    searchFocusRequested = false
                                }
                            }
                            SearchField(
                                query = query,
                                onQueryChange = viewModel::onQueryChange,
                                onSubmit = viewModel::submitSearch,
                                focusRequester = searchFieldFocus,
                                placeholder = if (showOfflineHome) {
                                    // Direct offline search: say what it searches.
                                    stringResource(R.string.offline_search_hint)
                                } else org.jetbrains.compose.resources.stringResource(
                                    if (searchSource == SearchSource.LIBRARY) {
                                        SharedRes.string.search_library_hint
                                    } else if (searchSource == SearchSource.ADDONS) {
                                        SharedRes.string.search_addons_hint
                                    } else {
                                        SharedRes.string.search_hint
                                    },
                                ),
                            )
                        }
                    } else null,
                    actions = {
                        // This is intentionally scoped to Listen together: the
                        // round-trip time is meaningful while coordinating a
                        // party, but would be noise in the rest of the app.
                        if (showListenTogether) {
                            val partyServerStatus by ListenTogether
                                .serverConnectionState.collectAsStateWithLifecycle()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            ) {
                                when (val state = partyServerStatus) {
                                    is ServerConnectionState.CustomFallback -> {
                                        Icon(
                                            Icons.Rounded.CloudOff,
                                            contentDescription = stringResource(R.string.listen_together_top_bar_fallback, stringResource(R.string.listen_together_ping, state.latencyMs)),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 1,
                                        )
                                    }
                                    is ServerConnectionState.CustomOnline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                    is ServerConnectionState.DefaultOnline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_ping, state.latencyMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                    ServerConnectionState.Checking -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_server_checking),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                    ServerConnectionState.Offline -> {
                                        Text(
                                            text = stringResource(R.string.listen_together_server_offline_dash),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                        if (!showSettings && !showAccountScrobbling) {
                            if (showHistory && detail == null) {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 6.dp)
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                        .then(
                                            if (hasDownloadError) {
                                                Modifier.border(
                                                    width = 1.5.dp,
                                                    color = Color(0xFFFF4D4F),
                                                    shape = CircleShape,
                                                )
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .clickable {
                                            showDownloadManager = true
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (hasDownloadError) Icons.Rounded.ErrorOutline else Icons.Rounded.DownloadDone,
                                        contentDescription = stringResource(R.string.downloads),
                                        tint = if (hasDownloadError) Color(0xFFFF4D4F) else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    if (hasDownloadError) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(4.dp)
                                                .size(8.dp)
                                                .background(Color(0xFFFF4D4F), CircleShape),
                                        )
                                    } else if (activeDownloadsCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(4.dp)
                                                .size(8.dp)
                                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                                        )
                                    }
                                }
                            }
                            // Left of the account photo, and only on a Library
                            // "Show all" grid — the same control the Downloads
                            // folder offers (see `LocalSearchField`), adapted to
                            // the one thing a playlist or album card carries: a
                            // title.
                            if (libraryShowAll != null && detail == null) {
                                Box {
                                    IconButton(onClick = { librarySortMenuOpen = true }) {
                                        Icon(
                                            Icons.Rounded.Sort,
                                            contentDescription = stringResource(R.string.sort_library),
                                            tint = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = librarySortMenuOpen,
                                        onDismissRequest = { librarySortMenuOpen = false },
                                    ) {
                                        LibrarySort.entries.forEach { option ->
                                            DropdownMenuItem(
                                                text = { Text(option.localizedLabel()) },
                                                trailingIcon = if (option == librarySort) {
                                                    { Icon(Icons.Rounded.Check, contentDescription = null) }
                                                } else null,
                                                onClick = {
                                                    AppSettings.setLibrarySort(option)
                                                    librarySortMenuOpen = false
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            // Sort, only on an album or playlist page or a device
                            // folder — an artist page has no single track list to
                            // reorder. A folder's opens its own menu: its sort
                            // orders, and list or grid for its tabs.
                            //
                            // Search and the overflow flank it, as the share and
                            // "…" pair do on Apple Music's album page: the header
                            // below is left with just the sleeve, the title and
                            // Shuffle / Play / Add.
                            if ((isReleaseDetail || isLocalDetail) && detail != null) {
                                val releaseSongs = (detail.songs as? UiState.Success)?.data.orEmpty()
                                if (releaseSongs.isNotEmpty()) {
                                    IconButton(onClick = { detailSearching = !detailSearching }) {
                                        Icon(
                                            if (detailSearching) Icons.Rounded.Close else BitChordIcons.Search,
                                            contentDescription = stringResource(
                                                if (detailSearching) R.string.close_search else R.string.search_this_list,
                                            ),
                                            tint = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                                if (isLocalDetail) {
                                    LocalMusicRefreshButton()
                                }
                                // The menu itself is [FrostedSortMenu], composed
                                // with the app's other frosted overlays further
                                // down — in the main hierarchy, where the haze
                                // can see the content it blurs.
                                IconButton(
                                    onClick = { if (isLocalDetail) folderMenuOpen = true else songSortMenuOpen = true },
                                ) {
                                    Icon(
                                        Icons.Rounded.Sort,
                                        contentDescription = stringResource(
                                            if (isLocalDetail) R.string.sort_music else R.string.sort_songs,
                                        ),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (isReleaseDetail && releaseSongs.isNotEmpty()) {
                                    // The page's own tracks, in the order the page
                                    // shows them, so the sheet has them already and
                                    // Play, Shuffle and Open are the buttons beside
                                    // the one that opened it rather than rows on it.
                                    // Download lives in the sheet too — and the
                                    // tracks arrive stamped with the album they came
                                    // off, which is what the download record groups
                                    // them under.
                                    IconButton(
                                        onClick = {
                                            browseActions = BrowseTarget(
                                                browseId = detail.browseId,
                                                title = detail.title,
                                                subtitle = detail.subtitle,
                                                thumbnailUrl = detail.thumbnailUrl,
                                                type = detail.type,
                                                songs = releaseSongs.sortedForDetail(songSort).map { song ->
                                                    if (detail.type == BrowseType.ALBUM) {
                                                        song.copy(albumName = song.albumName ?: detail.title)
                                                    } else {
                                                        song
                                                    }
                                                },
                                                fromCard = false,
                                                downloadId = downloadIdFor(detail.browseId),
                                            )
                                        },
                                    ) {
                                        Icon(
                                            Icons.Rounded.MoreHoriz,
                                            contentDescription = stringResource(R.string.more),
                                            tint = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                }
                            }
                            // Left of the account photo, on an artist page: iOS's
                            // share glyph, sending the artist's channel link — the
                            // one YouTube Music itself shares for an artist.
                            if (detail != null && !isLocalDetail && detail.type == BrowseType.ARTIST &&
                                detailActiveShelf == null && detail.browseId.startsWith("UC")
                            ) {
                                IconButton(
                                    onClick = {
                                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(
                                                Intent.EXTRA_TEXT,
                                                "https://music.youtube.com/channel/${detail.browseId}",
                                            )
                                        }
                                        context.startActivity(Intent.createChooser(sendIntent, detail.title))
                                    },
                                ) {
                                    Icon(
                                        Icons.Rounded.IosShare,
                                        contentDescription = stringResource(R.string.share),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    },
                )

                // Drawn before the bars so their own glass reads on top of it.
                DetailChromeColor(detail, isDetailVisible) { chromePageColor ->
                    BottomFadeScrim(
                        withMiniPlayer = player.song != null,
                        // Not the wash: by the foot of the screen the page has
                        // finished easing out of it and into this, so this is
                        // what is actually under the tab bar.
                        pageColor = chromePageColor,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }

                // Whichever bar is drawing reports its height here, for the
                // guard to read at layout — never in composition, see the guard.
                FloatingBarsTapGuard(
                    barsHeight = { floatingBarsHeight.intValue },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                if (glassActive) Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .widthIn(max = floatingBarMaxWidth)
                        .fillMaxWidth()
                        .onSizeChanged { floatingBarsHeight.intValue = it.height },
                ) {
                    QueueActionNoticeHost(queueNotice)
                    // Liquid glass replaces the two stacked bars with the single
                    // component they are stacked to imitate: the now playing
                    // controls dock into the tab bar rather than riding above it,
                    // and the pair folds together on scroll. See [GlassNavBar].
                    GlassNavBar(
                        tabs = tabs,
                        selectedIndex = selectedTab,
                        onTabSelected = onTabSelected,
                        scrollConnection = navBarScroll,
                        song = player.song,
                        isPlaying = player.isPlaying,
                        isLoading = playPauseBusy,
                        onPlayPause = {
                            togglePlayPause()
                        },
                        onNext = { controller?.seekToNextMediaItem() },
                        onPrevious = { controller?.seekToPrevious() },
                        onExpand = if (reducePlayerMotion) {
                            { showNowPlaying = true }
                        } else {
                            playerSheetMotion::open
                        },
                        controlsLocked = controlsLocked,
                        onBlockedControl = showHostOnlyNotice,
                        account = account,
                        onProfileClick = {
                            if (signedIn) {
                                viewModel.loadChannels()
                                showAccountSelector = true
                            } else showSettings = true
                        },
                        dock = activeDock,
                        pull = playerSheetMotion.takeIf { !reducePlayerMotion },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        // Capped and centred rather than run to the page's edges
                        // — see [floatingBarMaxWidth]. It sits on the Column
                        // rather than on each bar so the two are held to the same
                        // width and keep the shared left and right edge they have
                        // on a phone. Before fillMaxWidth, so the fill has
                        // already been bounded by the time it is applied.
                        .widthIn(max = floatingBarMaxWidth)
                        .fillMaxWidth()
                        .onSizeChanged { floatingBarsHeight.intValue = it.height },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    QueueActionNoticeHost(queueNotice)
                    player.song?.let { song ->
                        MiniPlayer(
                            song = song,
                            isPlaying = player.isPlaying,
                            isLoading = playPauseBusy,
                            hazeState = hazeState,
                            onPlayPause = {
                                togglePlayPause()
                            },
                            onNext = { controller?.seekToNextMediaItem() },
                            onPrevious = { controller?.seekToPrevious() },
                            onExpand = if (reducePlayerMotion) {
                                { showNowPlaying = true }
                            } else {
                                playerSheetMotion::open
                            },
                            controlsLocked = controlsLocked,
                            onBlockedControl = showHostOnlyNotice,
                            dock = activeDock,
                            pull = playerSheetMotion.takeIf { !reducePlayerMotion },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    FloatingBottomBar(
                        tabs = tabs,
                        selectedIndex = selectedTab,
                        hazeState = hazeState,
                        account = account,
                        onProfileClick = {
                            if (signedIn) {
                                viewModel.loadChannels()
                                showAccountSelector = true
                            } else showSettings = true
                        },
                        onTabSelected = onTabSelected,
                    )
                }
            }

        }
        }

        val playerRaised = showNowPlaying && playerSong != null

        // ---- Now Playing ----
        if (playerRaised) {
            // What rememberModalBottomSheetState builds, but able to start open,
            // and with every hide routed through [playerSheetMotion] — a drag
            // released low, a back press, a tap on the scrim. Refused here and
            // carried out there, on a curve slow enough to watch the artwork
            // fly home on, rather than on the sheet's own.
            val sheetDensity = LocalDensity.current
            val confirmSheetValue: (SheetValue) -> Boolean = { value ->
                // Read when asked, not when the sheet was made: the setting
                // can change while the player is up.
                if (value == SheetValue.Hidden && !reducePlayerMotion) {
                    playerSheetMotion.close()
                    false
                } else {
                    true
                }
            }
            val nowPlayingSheetState = rememberSaveable(
                saver = SheetState.Saver(
                    skipPartiallyExpanded = true,
                    confirmValueChange = confirmSheetValue,
                    density = sheetDensity,
                    skipHiddenState = false,
                ),
            ) {
                SheetState(
                    skipPartiallyExpanded = true,
                    density = sheetDensity,
                    // Already open when the app is the one raising it: its
                    // content is held down, and slid up, by the motion.
                    initialValue = if (playerSheetMotion.holding) SheetValue.Expanded else SheetValue.Hidden,
                    confirmValueChange = confirmSheetValue,
                )
            }
            DisposableEffect(nowPlayingSheetState) {
                playerSheetMotion.sheet = nowPlayingSheetState
                playerDock.sheetOffset = playerSheetMotion::position
                onDispose {
                    playerDock.sheetOffset = null
                    playerSheetMotion.onSheetGone()
                }
            }
            ModalBottomSheet(
                onDismissRequest = { showNowPlaying = false },
                sheetState = nowPlayingSheetState,
                // None of M3's: it follows the sheet's own animation, which is
                // no longer what moves the player. The player draws its own,
                // off where the player actually is — see the content below.
                scrimColor = if (reducePlayerMotion) BottomSheetDefaults.ScrimColor else Color.Transparent,
                // The player fills the screen and paints its own background to
                // the very top, so the sheet's default 28.dp top corners would
                // only cut two notches out of the artwork behind the status bar.
                // Square, and not clipped along its top — see [PlayerSheetShape].
                shape = PlayerSheetShape,
                containerColor = Color.Transparent,
                dragHandle = null,
                contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
                // M3 caps a bottom sheet at [BottomSheetDefaults.SheetMaxWidth]
                // (640.dp) and centres it once the window is wider than that —
                // built for a sheet that's meant to look like a sheet next to
                // visible content either side. This one is the whole player;
                // capped at 640dp on a tablet it renders as a narrow card with
                // the page it's supposed to be covering visible down both
                // sides. Unspecified opts out of the cap entirely, so the
                // sheet always spans the full window this app draws it for.
                sheetMaxWidth = Dp.Unspecified,
                // Back is the app's to carry out, like every other close — see
                // the handler below. Left to M3, a back press is the one close
                // that never asks `confirmValueChange`: the sheet hides itself
                // straight away on its own curve, then the window leaves on its
                // exit animation with the artwork still drawn in it.
                properties = ModalBottomSheetProperties(shouldDismissOnBackPress = reducePlayerMotion),
            ) {
                // With M3's own back off, the dialog's dispatcher ends here.
                // Composed ahead of the player, so the player's own handlers —
                // the lyrics and the queue putting themselves away first — are
                // newer and are asked before this one.
                BackHandler(enabled = !reducePlayerMotion) { playerSheetMotion.close() }
                // Keeps a sheet still "settling" after a lyrics or queue
                // scroll from taking the next touch meant for that list.
                // See [PlayerSheetMotion.attachWindow].
                val sheetWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
                DisposableEffect(sheetWindow, reducePlayerMotion) {
                    if (!reducePlayerMotion) playerSheetMotion.attachWindow(sheetWindow)
                    onDispose { }
                }
                // The player is a dialog window of its own, so the activity
                // window's refresh request never reached it. While the sheet
                // is up it carries the high-performance request itself; the
                // window is discarded on dismiss, so there is nothing to
                // restore afterwards.
                val sheetHighPerformance by AppSettings.highPerformanceMode.collectAsStateWithLifecycle()
                val sheetRefreshRate by AppSettings.performanceRefreshRate.collectAsStateWithLifecycle()
                val sheetView = LocalView.current
                LaunchedEffect(sheetWindow, sheetHighPerformance, sheetRefreshRate) {
                    val target = sheetWindow ?: return@LaunchedEffect
                    val supported = sheetView.display
                        .resolvePerformanceRefreshRate(sheetRefreshRate)
                    target.attributes = target.attributes.apply {
                        preferredRefreshRate =
                            if (sheetHighPerformance) supported.toFloat() else 0f
                    }
                    if (android.os.Build.VERSION.SDK_INT >=
                        android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM
                    ) {
                        target.setFrameRatePowerSavingsBalanced(!sheetHighPerformance)
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        // GPU-accelerated slide transition with clean fixed top corner radius
                        .graphicsLayer {
                            val offset = playerSheetMotion.contentOffsetPx().toFloat()
                            translationY = offset
                            val isDragging = offset > 0f
                            val progress = if (playerDock.sheetTravel > 0f) {
                                (offset / playerDock.sheetTravel).coerceIn(0f, 1f)
                            } else 0f
                            alpha = 1f - 0.2f * progress
                            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
                            clip = isDragging
                        }
                        // The dim behind the player, from the window's top to
                        // its bottom whatever the player's offset, and as deep
                        // as the player is open.
                        .drawBehind {
                            val open = playerDock.openFraction()
                            // Not at all under a portrait player that is fully up:
                            // its own background is opaque, and a full-screen
                            // blend behind it is paid on every frame the window
                            // draws for nothing anyone can see.
                            if (!reducePlayerMotion && open > 0f && !(open >= 1f && playerDock.attached)) {
                                val top = playerSheetMotion.position().takeUnless { it.isNaN() } ?: 0f
                                drawRect(
                                    color = Color.Black.copy(alpha = PLAYER_SCRIM_ALPHA * open),
                                    topLeft = Offset(0f, -top.toInt().toFloat()),
                                    size = Size(size.width, size.height),
                                )
                            }
                        }
                        .guardSheetFromContentTouches(nowPlayingSheetState)
                        // The sheet fills the window, so its height is the
                        // whole of its travel: hidden sits that far down.
                        .onSizeChanged {
                            playerDock.sheetTravel = it.height.toFloat()
                            playerSheetMotion.laidOut = true
                        },
                ) {
                    CompositionLocalProvider(LocalPlayerDock provides activeDock) {
                        nowPlaying(playerSong)
                    }
                }
            }
        }

        // ---- Replay stories ----
        // Mounted out here rather than inside the pane above, because a story
        // covers the window: on a tablet the page is only the left half of the
        // row, and a story laid out inside it would run alongside the player
        // instead of over it.
        replayStory?.let { start ->
            replay.summary?.takeUnless { it.isEmpty }?.let { summary ->
                ReplayStories(
                    summary = summary,
                    start = start,
                    onClose = { replayStory = null },
                    onShare = { card ->
                        replaySharePage = card
                        showReplayShare = true
                    },
                    paused = showReplayShare,
                )
            }
        }

        // ---- Share the Replay ----
        if (showReplayShare) {
            replay.summary?.takeUnless { it.isEmpty }?.let { summary ->
                ModalBottomSheet(
                    onDismissRequest = { showReplayShare = false },
                    // Straight to full height. The sheet is a picture and two
                    // buttons, and half-open it showed the picture with both
                    // buttons below the fold — a sheet whose only two controls
                    // need a drag to reach.
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                    containerColor = MaterialTheme.colorScheme.background,
                ) {
                    ReplayShareSheet(
                        summary = summary,
                        holder = account?.name.orEmpty(),
                        memberSince = replay.memberSince,
                        page = replaySharePage,
                        onDismiss = { showReplayShare = false },
                    )
                }
            }
        }

        // ---- Album / playlist detail ----
        // ---- Long-press track actions ----
        // One body for both presentations of the track menu: the sheet the ⋮
        // and the player open, and the popup a held row lifts into. Every
        // callback below is the same in either; only the frame differs.
        val songMenuBody: @Composable (Song, SongActionsPresentation) -> Unit = { song, presentation ->
            // Set by whoever opened it — see [menuFromPlayer]. It cannot be
            // read off the player's own visibility any more, because on a
            // tablet the player is visible whatever the menu was opened from.
            val fromPlayer = menuFromPlayer
            val share: () -> Unit = {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "https://music.youtube.com/watch?v=${song.videoId}")
                }
                context.startActivity(Intent.createChooser(sendIntent, song.title))
                songActions = null
            }
            // Navigating has to take the player down with the sheet, or the
            // page it opens lands behind a still-covering player — but the
            // page is pushed first, by id or by name, so the tap always
            // lands somewhere. The track's cover stands in for an album's,
            // but never for an artist's picture — that page loads its own.
            val openPage: (String?, String, String?, BrowseType) -> Unit = { id, title, sub, type ->
                val art = song.thumbnailUrl.takeUnless { type == BrowseType.ARTIST }
                viewModel.openEntity(
                    type = type,
                    browseId = id,
                    title = title,
                    subtitle = sub,
                    thumbnailUrl = art,
                    seedSongs = listOf(song),
                )
                songActions = null
                dismissPlayer()
            }
            // The library toggle needs tokens only YouTube can mint, and the
            // rating it comes back with is more authoritative than anything
            // the library feed knew — so the menu asks as it opens.
            LaunchedEffect(song.videoId) { viewModel.loadSongMenu(song.videoId) }
            // "Remove from this playlist" is only a sentence on a playlist
            // page the account can actually edit, and only for a row that
            // carries the per-entry id a removal is expressed in.
            val editable = viewModel.editablePlaylist(detail?.browseId)
                ?.takeIf { !fromPlayer && song.setVideoId != null }
            // Scoped to the sheet: a lossless race ticking in the root
            // recomposed the whole app for one menu row's spinner.
            val qualityUpgradesInFlight by NerdStats.racingLossless
                .collectAsStateWithLifecycle()
            val likeStatuses by viewModel.likeStatuses.collectAsStateWithLifecycle()
            val pinnedToOriginal by OriginalVersion.pinned
                .collectAsStateWithLifecycle()
            SongActionsSheet(
                song = song,
                presentation = presentation,
                signedIn = signedIn,
                likeStatus = likeStatuses[song.videoId] ?: LikeStatus.INDIFFERENT,
                onPlayNext = { playNext(song); songActions = null },
                onAddToQueue = { addToQueue(song); songActions = null },
                onStartRadio = { startRadio(song); songActions = null },
                // The format picker is the next step, not a second sheet
                // stacked on this one — the same rule the playlist picker
                // follows. Leaving the menu composed underneath stacked
                // two ModalBottomSheets: the picker flashed over the menu,
                // and Back had to be pressed twice (once per sheet)
                // before the track list was reachable again. Close the
                // menu first so the picker is the only sheet and a single
                // Back closes it cleanly.
                onDownload = {
                    songActions = null
                    downloadSong(song)
                },
                // The other direction: a device file going up to the
                // server. Closed first, unlike a download — progress and
                // the summary notice live outside the sheet.
                onUploadToWebDav =
                    if (com.music.bitchord.data.webdav.WebDavConfig.isConfigured(webdavUrl) &&
                        com.music.bitchord.data.webdav.WebDavUploads.isUploadable(song)
                    ) {
                        {
                            songActions = null
                            uploadToWebDav(listOf(song))
                        }
                    } else {
                        null
                    },
                // The sheet stays up for a rating: it shows the new state
                // in place, and people often thumb a song and then queue it.
                onToggleLike = { viewModel.toggleLike(song.videoId) },
                onToggleDislike = {
                    val previousStatus = viewModel.toggleDislike(song.videoId)
                    if (
                        previousStatus != null &&
                        shouldSkipAfterDislike(
                            previousStatus = previousStatus,
                            targetVideoId = song.videoId,
                            currentVideoId = player.song?.videoId,
                        )
                    ) {
                        controller?.seekToNextMediaItem()
                    }
                },
                onAddToPlaylist = {
                    songActions = null
                    viewModel.loadPlaylists()
                    playlistTarget = song
                },
                onRemoveFromPlaylist = editable?.let {
                    {
                        songActions = null
                        viewModel.removeFromPlaylist(it.browseId, song)
                    }
                },
                onOpenAlbum = { id, albumName ->
                    openPage(
                        id,
                        albumName.ifBlank { song.albumName ?: song.title },
                        song.artist,
                        BrowseType.ALBUM,
                    )
                },
                onOpenArtist = { id, name ->
                    openPage(id, name, context.getString(R.string.artist), BrowseType.ARTIST)
                },
                // Only the player's copy of a track is ever missing these
                // and backfilling — a row opened from a list already has
                // whatever ids it's ever going to have.
                resolvingLinks = fromPlayer && linksLoading,
                showSleepTimer = fromPlayer,
                startWithSleepTimer = fromPlayer && songMenuStartsWithSleepTimer,
                // Offered for every playing track with a YouTube upload
                // behind it, not only for one an upgrade visibly swapped:
                // a source ranked above YouTube can be playing its own
                // idea of the song from the first second, and a wrong
                // match sounds like a wrong match whether or not anything
                // announced itself. See [Song.hasYouTubeOriginal].
                onRollbackToOriginal = if (fromPlayer &&
                    song.hasYouTubeOriginal() &&
                    // Nothing to revert *from*: the listener is hearing a
                    // file they saved, not a stream anything chose.
                    song.localUri == null &&
                    // Already there, and the menu says so with the row
                    // below instead.
                    song.videoId !in pinnedToOriginal &&
                    // And the same for a track that got back here without
                    // the listener asking: an upgrade that failed to prove
                    // itself is reverted automatically and pins nothing, so
                    // this row was being offered for a track already on
                    // YouTube's own stream, where it does nothing.
                    !playingYouTubesOwn(song.videoId, controller) &&
                    controller?.currentMediaItem?.mediaId == song.videoId
                ) {
                    {
                        controller?.revertToOriginal()
                        songActions = null
                    }
                } else {
                    null
                },
                // The way back, and for a pinned track the only one: it is
                // held off the automatic search on purpose, so nothing but
                // this will ever offer it a better copy again. Also shown
                // for a track whose upgrade failed and was reverted, which
                // is likewise sitting on YouTube's own stream with nothing
                // due to look at it again — [QualityUpgrade.refuseUpgrades]
                // takes a broken track off the automatic path for the rest
                // of the session, and `askByHand` is what clears that.
                onUpgradeQuality = if (fromPlayer &&
                    (
                        song.videoId in pinnedToOriginal ||
                            playingYouTubesOwn(song.videoId, controller)
                        ) &&
                    // A track playing off a file the listener saved is not
                    // playing a stream anything could upgrade — the pin on
                    // it is only waiting for the day it is streamed again.
                    song.localUri == null &&
                    controller?.currentMediaItem?.mediaId == song.videoId
                ) {
                    {
                        controller.upgradeQuality()
                        songActions = null
                    }
                } else {
                    null
                },
                upgradeQualityInProgress = fromPlayer && song.videoId in qualityUpgradesInFlight,
                // Hidden outright when there's no real YouTube id behind
                // this row to build a link from — SongActionsSheet already
                // drops it for a local file via `isOffline`, this catches
                // the rest.
                onShare = share.takeIf { song.hasShareableVideoId },
                // Offered for anything the sheet already treats as offline —
                // a file the listener holds, not a catalogue row. Closing the
                // menu first keeps the editor as the one thing on screen.
                onEditSong = {
                    songActions = null
                    editingSong = song
                },
                onCopyLog = if (fromPlayer) {
                    {
                        songActions = null
                        scope.launch {
                            // Stored crash/exit diagnostics ride along:
                            // the in-memory track log dies with the
                            // process, the exit reason does not.
                            val crashReport = kotlinx.coroutines.withContext(
                                kotlinx.coroutines.Dispatchers.IO,
                            ) { CrashDiagnostics.readReport(context) }
                            val text = TrackLog.forTrack(song, NerdStats.current.value) +
                                (crashReport?.let { "\n\n== crash diagnostics ==\n$it" } ?: "")
                            clipboard.setText(AnnotatedString(text))
                            // The line count, not just "copied": it is the
                            // one thing the system's own paste confirmation
                            // doesn't say, and an empty log is a real
                            // outcome worth seeing rather than a silent one.
                            Toast.makeText(
                                context,
                                context.resources.getQuantityString(
                                    R.plurals.log_copied_line_count,
                                    text.lineSequence().count(),
                                    text.lineSequence().count(),
                                ),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                } else {
                    null
                },
                onLyricsOffset = if (fromPlayer) {
                    {
                        songActions = null
                        showLyricsOffset = true
                    }
                } else {
                    null
                },
                onRemoveFromApp = if (song.localUri != null || song.localPath != null ||
                    song.videoId.startsWith("content://") || song.videoId.startsWith("file://") ||
                    LocalMediaRepository.allLocalSongsFlow.value.any { it.videoId == song.videoId }
                ) {
                    {
                        songActions = null
                        val allIds = listOfNotNull(song.localPath, song.localUri, song.videoId).filter { it.isNotBlank() }
                        AppSettings.excludeLocalSongs(allIds)
                        LocalMediaRepository.removeSong(context, song)
                        Toast.makeText(context, "Removed from app (file preserved in storage)", Toast.LENGTH_SHORT).show()
                    }
                } else null,
                // Delete the file itself, distinct from "Remove from app"
                // above which keeps it. A UMtify download routes through
                // Downloads (registry + consent); any other device file
                // through the local delete. The saved-uri match keeps a
                // local copy of a downloaded catalogue track from deleting
                // the download instead of itself.
                onOpenPlayerInterface = if (fromPlayer) {
                    {
                        songActions = null
                        showPlayerInterfacePicker = true
                    }
                } else {
                    null
                },
                onOpenSeekbarStyle = if (fromPlayer) {
                    {
                        songActions = null
                        showSeekbarStylePicker = true
                    }
                } else {
                    null
                },
                onDeleteFromDevice = run {
                    val savedUri = Downloads.saved.value[song.videoId]
                    val isDownload = savedUri != null &&
                        (song.localUri == savedUri || song.localUri == null)
                    val hasDeviceFile = isDownload || song.localUri != null ||
                        song.localPath != null ||
                        song.videoId.startsWith("content://") ||
                        song.videoId.startsWith("file://")
                    if (hasDeviceFile) {
                        {
                            songActions = null
                            deleteSelectedTracks(listOf(song), isDownloads = isDownload)
                        }
                    } else {
                        null
                    }
                },
            )
        }
        songActions?.takeIf { songMenuOrigin == null }?.let { song ->
            ModalBottomSheet(
                onDismissRequest = {
                    songActions = null
                    songMenuStartsWithSleepTimer = false
                },
                // The player's sheet opens fully expanded, anchored to
                // the bottom: with the default partially-expanded state
                // its tall content opened half-open and the footer row
                // sat clipped below the fold. List sheets keep the
                // default behaviour.
                sheetState = rememberModalBottomSheetState(
                    skipPartiallyExpanded = menuFromPlayer,
                ),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                containerColor = Color.Black.copy(alpha = 0.55f),
                dragHandle = null,
            ) {
                songMenuBody(song, SongActionsPresentation.Sheet)
            }
        }
        // Over everything, including the player and mini player, and with its
        // own scrim — the menu has already closed behind it.
        editingSong?.let { song ->
            EditSongInfoDialog(song = song, onDismiss = { editingSong = null })
        }
        if (showPlayerInterfacePicker) {
            val pickerInterfaceStyle by AppSettings.playerInterfaceStyle.collectAsStateWithLifecycle()
            val pickerColorVariant by AppSettings.playerColorVariant.collectAsStateWithLifecycle()
            val pickerSeekbarStyle by AppSettings.seekbarStyle.collectAsStateWithLifecycle()
            PlayerInterfaceLivePreviewSheet(
                selectedStyle = pickerInterfaceStyle,
                selectedColor = pickerColorVariant,
                previewSong = player.song,
                seekbarStyle = pickerSeekbarStyle,
                onDismiss = { showPlayerInterfacePicker = false },
                onApply = { style, color ->
                    AppSettings.setPlayerInterfaceStyle(style)
                    AppSettings.setPlayerColorVariant(color)
                    showPlayerInterfacePicker = false
                },
            )
        }
        if (showSeekbarStylePicker) {
            val pickerSeekbarStyle by AppSettings.seekbarStyle.collectAsStateWithLifecycle()
            SeekbarStyleSelectorDialog(
                selectedStyle = pickerSeekbarStyle,
                onDismiss = { showSeekbarStylePicker = false },
                onApply = { style ->
                    AppSettings.setSeekbarStyle(style)
                    showSeekbarStylePicker = false
                },
            )
        }
        // Drawn over everything, tab bar and mini player included, and kept
        // composed through its own exit — so it is not gated on songActions.
        HeldContextMenu(
            item = songActions,
            held = songMenuOrigin,
            hazeState = hazeState,
            onDismiss = { songActions = null },
            // Tapping the lifted track opens its album, as Apple Music's does.
            onPreviewClick = { song ->
                if (!song.albumId.isNullOrBlank() || !song.albumName.isNullOrBlank()) {
                    songActions = null
                    viewModel.openAlbum(
                        title = song.albumName ?: song.title,
                        browseId = song.albumId,
                        artist = song.artist,
                        thumbnailUrl = song.thumbnailUrl,
                        seedSongs = listOf(song),
                    )
                }
            },
        ) { song ->
            songMenuBody(song, SongActionsPresentation.Menu)
        }
        // A closed menu forgets where it was held, so whatever opens it next
        // — the ⋮, the player — starts from the sheet.
        LaunchedEffect(songActions == null) {
            if (songActions == null) songMenuOrigin = null
        }

        BitChordRootSheets(
            addSongsTargetPageState = addSongsTargetPageState,
            batchPickerState = batchPickerState,
            browseActionsState = browseActionsState,
            browseMenuOriginState = browseMenuOriginState,
            browseRenameInSheetState = browseRenameInSheetState,
            confirmJioSaavnState = confirmJioSaavnState,
            creatingPlaylistState = creatingPlaylistState,
            discordDialogState = discordDialogState,
            downloadPendingState = downloadPendingState,
            downloadPendingFromState = downloadPendingFromState,
            downloadPendingOptionsState = downloadPendingOptionsState,
            editingPartyServerState = editingPartyServerState,
            editingSignatureApiState = editingSignatureApiState,
            editingSourceState = editingSourceState,
            folderMenuOpenState = folderMenuOpenState,
            formatPickerSongState = formatPickerSongState,
            playlistTargetState = playlistTargetState,
            playlistSongsTargetState = playlistSongsTargetState,
            cloneTargetState = cloneTargetState,
            reorderEntriesState = reorderEntriesState,
            reorderSavingState = reorderSavingState,
            reorderTargetState = reorderTargetState,
            settingsSubScreenState = settingsSubScreenState,
            showAccountScrobblingState = showAccountScrobblingState,
            showAccountSelectorState = showAccountSelectorState,
            showAppLanguageState = showAppLanguageState,
            showDiscordLoginState = showDiscordLoginState,
            showDownloadManagerState = showDownloadManagerState,
            showListenBrainzLoginState = showListenBrainzLoginState,
            showLyricsSourcesState = showLyricsSourcesState,
            showSettingsState = showSettingsState,
            showSmbEditorState = showSmbEditorState,
            showSpotifyCanvasAuthState = showSpotifyCanvasAuthState,
            showSpotifyImportDialogState = showSpotifyImportDialogState,
            showSpotifyLoginState = showSpotifyLoginState,
            showTranslationLanguageState = showTranslationLanguageState,
            showWebDavEditorState = showWebDavEditorState,
            songSortMenuOpenState = songSortMenuOpenState,
            webSessionState = webSessionState,
            selectedTabState = selectedTabState,
            account = account,
            activeAccountId = activeAccountId,
            activeProfileId = activeProfileId,
            addSongsToQueue = addSongsToQueue,
            context = context,
            detail = detail,
            detailStack = detailStack,
            floatingBarMaxWidth = floatingBarMaxWidth,
            floatingBarsHeight = floatingBarsHeight,
            folderSortOf = folderSortOf,
            folderViewTypeOf = folderViewTypeOf,
            googleAccounts = googleAccounts,
            hazeState = hazeState,
            likedPlaylistIds = likedPlaylistIds,
            listenBrainzToken = listenBrainzToken,
            notifyPermission = notifyPermission,
            onboardingShown = onboardingShown,
            play = play,
            playSongsNext = playSongsNext,
            player = player,
            playlists = playlists,
            playlistsLoading = playlistsLoading,
            releaseSelectionFor = releaseSelectionFor,
            savedPlaylists = savedPlaylists,
            scope = scope,
            showQueueNotice = showQueueNotice,
            signedIn = signedIn,
            songSort = songSort,
            startDownload = { songs, from, options -> startDownload(songs, from, options) },
            storagePermission = storagePermission,
            uploadConflict = uploadConflict,
            viewModel = viewModel,
            withBrowseSongs = withBrowseSongs,
        )

    }
}

/**
 * The root-level sheets and dialogs that stack over the page, the tab bar
 * and the mini player: download manager and format/batch pickers, playlist
 * picker and collection actions, reorder, welcome and the sign-in WebViews,
 * and the frosted language/editor/conflict alerts.
 *
 * Split out of [BitChordApp] purely so that composable stays under the
 * JVM 64KB method limit; called unconditionally at the same position,
 * with the same state holders, so composition order, remember keys and
 * side effects are unchanged.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BitChordRootSheets(
    addSongsTargetPageState: MutableState<DetailPage?>,
    batchPickerState: MutableState<Triple<List<Song>, Int, DownloadTarget?>?>,
    browseActionsState: MutableState<BrowseTarget?>,
    browseMenuOriginState: MutableState<HeldItem?>,
    browseRenameInSheetState: MutableState<Boolean>,
    confirmJioSaavnState: MutableState<Boolean>,
    creatingPlaylistState: MutableState<Boolean>,
    discordDialogState: MutableState<DiscordDialog?>,
    downloadPendingState: MutableState<List<Song>>,
    downloadPendingFromState: MutableState<DownloadTarget?>,
    downloadPendingOptionsState: MutableState<Map<String, com.music.bitchord.download.DownloadFormatOption>>,
    editingPartyServerState: MutableState<Boolean>,
    editingSignatureApiState: MutableState<Boolean>,
    editingSourceState: MutableState<SourceConfig?>,
    folderMenuOpenState: MutableState<Boolean>,
    formatPickerSongState: MutableState<Pair<Song, Set<String>>?>,
    playlistTargetState: MutableState<Song?>,
    playlistSongsTargetState: MutableState<List<Song>?>,
    cloneTargetState: MutableState<DetailPage?>,
    reorderEntriesState: MutableState<UiState<List<Song>>>,
    reorderSavingState: MutableState<Boolean>,
    reorderTargetState: MutableState<UserPlaylist?>,
    settingsSubScreenState: MutableState<String?>,
    showAccountScrobblingState: MutableState<Boolean>,
    showAccountSelectorState: MutableState<Boolean>,
    showAppLanguageState: MutableState<Boolean>,
    showDiscordLoginState: MutableState<Boolean>,
    showDownloadManagerState: MutableState<Boolean>,
    showListenBrainzLoginState: MutableState<Boolean>,
    showLyricsSourcesState: MutableState<Boolean>,
    showSettingsState: MutableState<Boolean>,
    showSmbEditorState: MutableState<Boolean>,
    showSpotifyCanvasAuthState: MutableState<Boolean>,
    showSpotifyImportDialogState: MutableState<Boolean>,
    showSpotifyLoginState: MutableState<Boolean>,
    showTranslationLanguageState: MutableState<Boolean>,
    showWebDavEditorState: MutableState<Boolean>,
    songSortMenuOpenState: MutableState<Boolean>,
    webSessionState: MutableState<WebSessionMode?>,
    selectedTabState: androidx.compose.runtime.MutableIntState,
    account: com.music.bitchord.data.model.Account?,
    activeAccountId: String?,
    activeProfileId: String?,
    addSongsToQueue: (List<Song>) -> Unit,
    context: android.content.Context,
    detail: DetailPage?,
    detailStack: List<DetailPage>,
    floatingBarMaxWidth: Dp,
    floatingBarsHeight: androidx.compose.runtime.MutableIntState,
    folderSortOf: (String) -> LocalMusicSort,
    folderViewTypeOf: (String) -> LibraryViewType,
    googleAccounts: List<com.music.bitchord.auth.GoogleAccountSession>,
    hazeState: HazeState,
    likedPlaylistIds: Set<String>,
    listenBrainzToken: String,
    notifyPermission: androidx.activity.compose.ManagedActivityResultLauncher<String, Boolean>,
    onboardingShown: MutableTransitionState<Boolean>,
    play: (List<Song>, Int) -> Unit,
    playSongsNext: (List<Song>) -> Unit,
    player: PlayerState,
    playlists: List<UserPlaylist>,
    playlistsLoading: Boolean,
    releaseSelectionFor: (DetailPage, Boolean) -> LocalFolderState?,
    savedPlaylists: List<com.music.bitchord.data.settings.SavedPlaylistEntry>,
    scope: kotlinx.coroutines.CoroutineScope,
    showQueueNotice: (String) -> Unit,
    signedIn: Boolean,
    songSort: SongSort,
    startDownload: (List<Song>, DownloadTarget?, Map<String, com.music.bitchord.download.DownloadFormatOption>) -> Unit,
    storagePermission: androidx.activity.compose.ManagedActivityResultLauncher<String, Boolean>,
    uploadConflict: com.music.bitchord.data.webdav.WebDavUploads.ConflictRequest?,
    viewModel: MainViewModel,
    withBrowseSongs: (BrowseTarget, (List<Song>) -> Unit) -> Unit,
) {
    var addSongsTargetPage by addSongsTargetPageState
    var batchPicker by batchPickerState
    var browseActions by browseActionsState
    var browseMenuOrigin by browseMenuOriginState
    var browseRenameInSheet by browseRenameInSheetState
    var confirmJioSaavn by confirmJioSaavnState
    var creatingPlaylist by creatingPlaylistState
    var discordDialog by discordDialogState
    var downloadPending by downloadPendingState
    var downloadPendingFrom by downloadPendingFromState
    var downloadPendingOptions by downloadPendingOptionsState
    var editingPartyServer by editingPartyServerState
    var editingSignatureApi by editingSignatureApiState
    var editingSource by editingSourceState
    var folderMenuOpen by folderMenuOpenState
    var formatPickerSong by formatPickerSongState
    var playlistTarget by playlistTargetState
    var playlistSongsTarget by playlistSongsTargetState
    var cloneTarget by cloneTargetState
    var reorderEntries by reorderEntriesState
    var reorderSaving by reorderSavingState
    var reorderTarget by reorderTargetState
    var settingsSubScreen by settingsSubScreenState
    var showAccountScrobbling by showAccountScrobblingState
    var showAccountSelector by showAccountSelectorState
    var showAppLanguage by showAppLanguageState
    var showDiscordLogin by showDiscordLoginState
    var showDownloadManager by showDownloadManagerState
    var showListenBrainzLogin by showListenBrainzLoginState
    var showLyricsSources by showLyricsSourcesState
    var showSettings by showSettingsState
    var showSmbEditor by showSmbEditorState
    var showSpotifyCanvasAuth by showSpotifyCanvasAuthState
    var showSpotifyImportDialog by showSpotifyImportDialogState
    var showSpotifyLogin by showSpotifyLoginState
    var showTranslationLanguage by showTranslationLanguageState
    var showWebDavEditor by showWebDavEditorState
    var songSortMenuOpen by songSortMenuOpenState
    var webSession by webSessionState
    var selectedTab by selectedTabState

        // ---- Download manager ----
        // The batch view of what the top-bar indicator is counting. Dismissing
        // it is what marks the batch seen, and marking it on the way *out*
        // rather than on the way in is deliberate: it is the outcome the user is
        // signing off on, and while the sheet is up there may not be one yet.
        if (showDownloadManager) {
            val closeDownloadManager = {
                showDownloadManager = false
                DownloadSession.markSeen()
            }
            BackHandler(onBack = closeDownloadManager)
            ModalBottomSheet(
                onDismissRequest = closeDownloadManager,
                containerColor = MaterialTheme.colorScheme.background,
            ) {
                DownloadManagerSheet(
                    onDismiss = closeDownloadManager,
                    onPickAlternativeFormat = { song, failedIds ->
                        closeDownloadManager()
                        formatPickerSong = song to failedIds
                    },
                )
            }
        }

        formatPickerSong?.let { (song, failedIds) ->
            DownloadFormatSheet(
                song = song,
                failedFormatIds = failedIds,
                onDismiss = { formatPickerSong = null },
                onSelectFormat = { option ->
                    formatPickerSong = null
                    val needsStorage = DownloadStore.needsLegacyPermission() &&
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        ) != PackageManager.PERMISSION_GRANTED

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }

                    if (needsStorage) {
                        downloadPending = listOf(song)
                        downloadPendingFrom = null
                        downloadPendingOptions = mapOf(song.videoId to option)
                        storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        Downloads.enqueue(context, song, from = null, formatOption = option)
                    }
                },
            )
        }

        batchPicker?.let { (songs, alreadyCount, target) ->
            com.music.bitchord.ui.components.BatchDownloadFormatSheet(
                songs = songs,
                alreadyDownloadedCount = alreadyCount,
                onDismiss = { batchPicker = null },
                onSelectTier = { tier ->
                    batchPicker = null
                    // Covered tracks fetch the exact resolved format; any
                    // the tier couldn't cover enqueue at the Settings rung
                    // (the sheet said so) rather than being dropped.
                    startDownload(songs, target, tier.optionsByVideoId)
                },
            )
        }

        // ---- Add to playlist / new playlist ----
        // One sheet for both, because they are one decision: the list of
        // playlists with a way to make another. `creatingPlaylist` opens it
        // straight onto the form, which is what the Library tile means.
        if (playlistTarget != null || creatingPlaylist || playlistSongsTarget != null) {
            val target = playlistTarget
            val multiTarget = playlistSongsTarget
            val dismiss = {
                playlistTarget = null
                playlistSongsTarget = null
                creatingPlaylist = false
            }
            ModalBottomSheet(
                onDismissRequest = dismiss,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = MaterialTheme.colorScheme.background,
            ) {
                val localPlaylistsForPicker by com.music.bitchord.data.spotify
                    .LocalPlaylistStore.playlists.collectAsStateWithLifecycle()
                PlaylistPickerSheet(
                    playlists = playlists,
                    loading = playlistsLoading,
                    song = target,
                    startCreating = target == null && multiTarget == null,
                    songsCount = multiTarget?.size ?: 0,
                    localPlaylists = localPlaylistsForPicker,
                    onAddLocal = { local ->
                        val songsToAdd = multiTarget ?: listOfNotNull(target)
                        viewModel.addSongsToLocalPlaylist(local.id, songsToAdd) { added, already ->
                            showQueueNotice(
                                when {
                                    added > 0 -> context.getString(
                                        R.string.songs_added_to_playlist_count, added, local.title,
                                    )
                                    already > 0 -> context.getString(
                                        R.string.song_already_in_playlist,
                                    )
                                    else -> context.getString(R.string.failed)
                                },
                            )
                        }
                        dismiss()
                    },
                    onAdd = { picked ->
                        if (multiTarget != null) {
                            viewModel.addSongsToPlaylists(picked, multiTarget) { added, already, failed ->
                                showQueueNotice(
                                    when {
                                        added > 0 && failed == 0 -> context.getString(
                                            R.string.songs_added_to_playlist_count,
                                            added,
                                            picked.firstOrNull()?.title.orEmpty(),
                                        )
                                        added > 0 -> context.getString(
                                            R.string.songs_added_partial, added, failed,
                                        )
                                        already > 0 && failed == 0 -> context.getString(
                                            R.string.song_already_in_playlist,
                                        )
                                        else -> context.getString(R.string.failed)
                                    },
                                )
                            }
                        }
                        target?.let { song ->
                            viewModel.addToPlaylists(picked, song) { added, alreadyThere, failed ->
                                // One line for the whole batch, saying the
                                // outcome that matters most: what went in, else
                                // that it was all there already, else that it
                                // didn't work.
                                showQueueNotice(
                                    when {
                                        added > 1 -> context.resources.getQuantityString(
                                            R.plurals.added_to_playlists_notice, added, added,
                                        )
                                        added == 1 -> context.getString(R.string.song_added_to_playlist)
                                        alreadyThere > 0 && failed == 0 ->
                                            context.getString(R.string.song_already_in_playlist)
                                        else -> context.getString(R.string.failed)
                                    },
                                )
                            }
                        }
                        dismiss()
                    },
                    onCreate = { title, privacy ->
                        when {
                            multiTarget != null && signedIn ->
                                viewModel.createPlaylistWithVideoIds(
                                    title,
                                    privacy,
                                    multiTarget.map { it.videoId },
                                    multiTarget,
                                )
                            multiTarget != null ->
                                viewModel.createLocalPlaylist(title, multiTarget)
                            signedIn -> viewModel.createPlaylist(title, privacy, target)
                            target != null ->
                                viewModel.createLocalPlaylist(title, listOf(target))
                            else -> viewModel.createLocalPlaylist(title, emptyList())
                        }
                        dismiss()
                    },
                )
            }
        }

        cloneTarget?.let { clonePage ->
            var cloneName by remember(clonePage.browseId) {
                mutableStateOf(clonePage.title)
            }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { cloneTarget = null },
                title = { Text(stringResource(R.string.clone_playlist)) },
                text = {
                    Column {
                        Text(
                            stringResource(
                                if (signedIn) {
                                    R.string.clone_playlist_account_hint
                                } else {
                                    R.string.clone_playlist_local_hint
                                },
                            ),
                        )
                        Spacer(Modifier.height(12.dp))
                        androidx.compose.material3.OutlinedTextField(
                            value = cloneName,
                            onValueChange = { cloneName = it },
                            singleLine = true,
                            label = { Text(stringResource(R.string.playlist_name)) },
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val name = cloneName
                            cloneTarget = null
                            viewModel.clonePlaylist(clonePage.browseId, name)
                        },
                        enabled = cloneName.isNotBlank(),
                    ) {
                        Text(stringResource(R.string.clone_playlist))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { cloneTarget = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                },
            )
        }

        if (showSpotifyImportDialog) {
            BackHandler { showSpotifyImportDialog = false }
            SpotifyImportAlert(
                hazeState = hazeState,
                signedIn = signedIn,
                onBatch = { playlistId, title, songs ->
                    com.music.bitchord.data.spotify.LocalPlaylistStore.upsertPlaylistBatch(
                        id = "sp_$playlistId",
                        title = title,
                        songs = songs,
                    )
                },
                onImported = { playlistId, title, privacy, songs ->
                    viewModel.createPlaylistWithVideoIds(
                        title,
                        privacy,
                        songs.map { it.videoId },
                        songs,
                        localId = "sp_$playlistId",
                    ) { browseId, pTitle, savedLocally ->
                        showQueueNotice(
                            context.getString(
                                if (savedLocally && signedIn) R.string.spotify_import_local_fallback
                                else R.string.spotify_import_done,
                                pTitle,
                            ),
                        )
                        browseId?.let { id ->
                            viewModel.openDetail(id, pTitle, "${songs.size} songs", songs.firstOrNull()?.thumbnailUrl)
                        }
                    }
                },
                onDismiss = { showSpotifyImportDialog = false },
            )
        }

        addSongsTargetPage?.let { target ->
            val livePage = detailStack.lastOrNull { it.browseId == target.browseId } ?: target
            val existingSongs = (livePage.songs as? UiState.Success)?.data.orEmpty()
            AddSongsToPlaylistSheet(
                playlistTitle = livePage.title,
                existingVideoIds = existingSongs.map { it.videoId }.toSet(),
                suggestedSongs = livePage.suggestedSongs,
                librarySongs = emptyList(),
                onToggleSong = { song, currentlyInPlaylist ->
                    viewModel.toggleSongInPlaylist(livePage.browseId, song, currentlyInPlaylist)
                },
                onDismiss = { addSongsTargetPage = null },
            )
        }

        // ---- Album / playlist actions ----
        // Opened by holding a card on any tab, or from the release page's own
        // overflow. What a track's long-press menu is to one song, this is to
        // the whole release — the queue rows above all.
        // One body for the sheet and the popup alike — see songMenuBody.
        val browseMenuBody: @Composable (BrowseTarget, SongActionsPresentation) -> Unit = { target, presentation ->
            // Every row here closes the menu first: the tracks may still have to
            // be fetched, and leaving the sheet up over a request nothing on it
            // reports on reads as a tap that didn't land.
            val act: ((List<Song>) -> Unit) -> () -> Unit = { action ->
                {
                    browseActions = null
                    withBrowseSongs(target, action)
                }
            }
            // Whose playlist this is, asked here rather than carried in by
            // whatever opened the sheet.
            //
            // Only the playlist's own page states it (see
            // InnertubeParser.parsePlaylistOwned), so a card has to send for the
            // answer and the sheet is already up by the time it lands — hence
            // read as state rather than settled once when the target was built.
            // Rename and Delete are absent until the answer says they apply, so
            // the sheet's worst moment is a beat without them on the user's own
            // playlist, rather than offering to delete a stranger's.
            LaunchedEffect(target.browseId) {
                viewModel.resolvePlaylistOwnership(target.browseId)
            }
            // Spelt out here rather than left to MainViewModel.editablePlaylist,
            // which is the same rule over the same two lists: that reads them as
            // plain values, which is right for a click handler and invisible to
            // Compose. Both are read from collected state so this sheet actually
            // recomposes when the answer arrives.
            val ownedPlaylists by viewModel.playlistOwned.collectAsStateWithLifecycle()
            val playlist = target.browseId
                ?.takeIf { signedIn && ownedPlaylists[it] == true }
                ?.let { id -> playlists.firstOrNull { it.browseId == id } }
            // A synthetic fallback id is not a real page: no share link, no
            // pin/like/save against it. Queue and download still resolve
            // it by name through collectSongs.
            val synthetic = isEntityFallbackPageId(target.browseId)
            val remote = target.browseId != null && !synthetic &&
                target.browseId.startsWith("local:") == false
            val pinnedPlaylists by AppSettings.pinnedPlaylists.collectAsStateWithLifecycle()
            val pinnableId = target.browseId?.takeIf {
                target.type == BrowseType.PLAYLIST && !synthetic
            }
            val isUserOwnedTarget = target.type == BrowseType.PLAYLIST && (
                (signedIn && pinnableId != null && ownedPlaylists[pinnableId] == true) ||
                    pinnableId?.startsWith("local:") == true ||
                    pinnableId?.startsWith("spotify:") == true
                )
            val showExternalPlaylistActions = target.type == BrowseType.PLAYLIST && pinnableId != null && !isUserOwnedTarget
            BrowseActionsSheet(
                // The live answer, not the one the target was built with.
                target = target.copy(playlist = playlist),
                presentation = presentation,
                isLiked = pinnableId != null && pinnableId in likedPlaylistIds,
                onToggleLike = if (showExternalPlaylistActions) {
                    { viewModel.toggleLikePlaylist(pinnableId!!) }
                } else {
                    null
                },
                isSaved = pinnableId != null && savedPlaylists.any { it.id == pinnableId },
                onToggleSave = if (showExternalPlaylistActions) {
                    {
                        viewModel.toggleSavePlaylist(
                            browseId = pinnableId!!,
                            title = target.title,
                            subtitle = target.subtitle,
                            thumbnailUrl = target.thumbnailUrl,
                            trackCount = target.songs.size,
                        )
                    }
                } else {
                    null
                },
                onRenameInSheet = {
                    browseRenameInSheet = true
                    browseMenuOrigin = null
                },
                startRenaming = browseRenameInSheet,
                onPlayNext = act(playSongsNext),
                onAddToQueue = act(addSongsToQueue),
                onPlay = act { songs -> play(songs, 0) }.takeIf { target.fromCard },
                onShuffle = act { songs ->
                    // As on a release page: shuffle goes on before the queue
                    // is built, so it is built shuffled rather than played
                    // out of order.
                    QueueShuffle.enableForNextQueue()
                    play(songs, songs.indices.random())
                }.takeIf { target.fromCard },
                onOpen = if (target.fromCard &&
                    (target.browseId != null || target.type != BrowseType.OTHER)
                ) {
                    {
                        browseActions = null
                        viewModel.openEntity(
                            type = target.type,
                            browseId = target.browseId,
                            title = target.title,
                            subtitle = target.subtitle,
                            thumbnailUrl = target.thumbnailUrl,
                            seedSongs = target.songs,
                        )
                    }
                } else {
                    null
                },
                // The one place a whole release is asked for, from a card and
                // from the release's own page alike — its header spends that
                // spot on the search now. Nothing on this device needs
                // fetching to be on it, so a local page is the exception.
                // What the target carries that the tracks don't is the
                // release's own name and cover, which is exactly what the
                // record wants.
                onDownloadAll = act { songs ->
                    startDownload(
                        songs,
                        target.browseId
                            ?.takeIf { target.type != BrowseType.ARTIST && !synthetic }
                            ?.let { id ->
                                DownloadTarget(
                                    id = id,
                                    title = target.title,
                                    subtitle = target.subtitle,
                                    thumbnailUrl = target.thumbnailUrl,
                                    playlist = target.type == BrowseType.PLAYLIST,
                                )
                            },
                        emptyMap(),
                    )
                }.takeIf {
                    remote || synthetic ||
                        (target.browseId == null && target.type != BrowseType.OTHER)
                },
                // Select songs is the header overflow's alone: only there is
                // the track list it picks from on screen behind the sheet,
                // and only when the target is the page actually showing —
                // a card, or a stale target for a page already left, gets no
                // row. The gate/state lookup is the page's own helper, so a
                // downloaded-whole release or a folder offers nothing here
                // either. Closing first, then entering: the bar and the row
                // ticks are the feedback, at zero picked.
                onSelectSongs = if (!target.fromCard && detail != null &&
                    target.browseId == detail.browseId
                ) {
                    releaseSelectionFor(detail, detail.browseId.isDeviceFolder())
                        ?.let { selection ->
                            {
                                browseActions = null
                                selection.enterSelection()
                            }
                        }
                } else {
                    null
                },
                // The same link a share off YouTube Music's own overflow
                // gives — built from the browse id rather than fetched,
                // since nothing about it depends on the tracks or the
                // account. Left off an artist card (Share there is a
                // channel link, not a release, and nobody asked for it)
                // and off anything with no real browse id behind it.
                onShare = target.browseId
                    ?.takeIf { remote && (target.type == BrowseType.ALBUM || target.type == BrowseType.PLAYLIST) }
                    ?.let { id ->
                        {
                            val url = if (target.type == BrowseType.PLAYLIST) {
                                "https://music.youtube.com/playlist?list=${id.removePrefix("VL")}"
                            } else {
                                "https://music.youtube.com/browse/$id"
                            }
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, url)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, target.title))
                            browseActions = null
                        }
                    },
                isPinned = pinnableId != null && pinnableId in pinnedPlaylists,
                onTogglePin = pinnableId?.let { id ->
                    {
                        val nowPinned = AppSettings.togglePinnedPlaylist(id)
                        if (!nowPinned && id !in pinnedPlaylists) {
                            Toast.makeText(
                                context,
                                context.getString(
                                    R.string.pinned_playlist_limit,
                                    AppSettings.MAX_PINNED_PLAYLISTS,
                                ),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                        browseActions = null
                    }
                },
                onRename = playlist?.let { p ->
                    { name: String ->
                        browseActions = null
                        viewModel.renamePlaylist(p, name)
                    }
                },
                onReorder = playlist?.let { p ->
                    {
                        browseActions = null
                        reorderTarget = p
                        reorderEntries = UiState.Loading
                        reorderSaving = false
                        viewModel.loadPlaylistEntries(p) { result ->
                            if (reorderTarget != p) return@loadPlaylistEntries
                            reorderEntries = result.fold(
                                onSuccess = { UiState.Success(it) },
                                onFailure = { UiState.Error(context.getString(R.string.failed)) },
                            )
                        }
                    }
                },
                onDelete = playlist?.let { p ->
                    {
                        browseActions = null
                        viewModel.deletePlaylist(p)
                    }
                },
                onDeleteDownload = target.downloadId?.let { id ->
                    {
                        browseActions = null
                        scope.launch { Downloads.deleteCollection(context, id) }
                    }
                },
            )
        }
        browseActions?.takeIf { browseMenuOrigin == null }?.let { target ->
            ModalBottomSheet(
                onDismissRequest = { browseActions = null },
                containerColor = MaterialTheme.colorScheme.background,
            ) {
                browseMenuBody(target, SongActionsPresentation.Sheet)
            }
        }
        HeldContextMenu(
            item = browseActions,
            held = browseMenuOrigin,
            hazeState = hazeState,
            onDismiss = { browseActions = null },
            // Tapping the lifted card opens it, as a tap on it in the list
            // would have. Not for a Local Music grouping, which has no page.
            onPreviewClick = { target ->
                if (target.browseId != null || target.type != BrowseType.OTHER) {
                    browseActions = null
                    viewModel.openEntity(
                        type = target.type,
                        browseId = target.browseId,
                        title = target.title,
                        subtitle = target.subtitle,
                        thumbnailUrl = target.thumbnailUrl,
                        seedSongs = target.songs,
                    )
                }
            },
        ) { target ->
            browseMenuBody(target, SongActionsPresentation.Menu)
        }
        LaunchedEffect(browseActions == null) {
            if (browseActions == null) {
                browseMenuOrigin = null
                browseRenameInSheet = false
            }
        }

        // ---- Reorder playlist ----
        // Full height, and the list never hands its leftover scroll to the
        // sheet: every vertical drag inside it is meant for a row or the list,
        // and one that pulled the sheet down instead would throw the new order
        // away. (Material3 1.3 has no sheetGesturesEnabled; the row drags
        // consume their own events, so the list's overscroll is the only path.)
        reorderTarget?.let { target ->
            val close = { reorderTarget = null }
            val keepSheetStill = remember {
                object : NestedScrollConnection {
                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available
                    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available
                }
            }
            ModalBottomSheet(
                onDismissRequest = close,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = MaterialTheme.colorScheme.background,
            ) {
                ReorderPlaylistSheet(
                    modifier = Modifier.nestedScroll(keepSheetStill),
                    playlist = target,
                    entries = reorderEntries,
                    saving = reorderSaving,
                    onClose = close,
                    onSave = { reordered ->
                        val original = (reorderEntries as? UiState.Success)?.data.orEmpty()
                        reorderSaving = true
                        viewModel.reorderPlaylist(target, original, reordered) { saved ->
                            reorderSaving = false
                            showQueueNotice(
                                context.getString(if (saved) R.string.playlist_reordered else R.string.reorder_failed),
                            )
                            if (saved && reorderTarget == target) reorderTarget = null
                        }
                    },
                )
            }
        }

        // ---- Welcome (once; under the sign-in WebView it can open) ----
        // There from the first frame, so no way in; on the way out it drops
        // like a dismissed sheet onto the app it was standing in front of.
        AnimatedVisibility(
            visibleState = onboardingShown,
            enter = EnterTransition.None,
            exit = slideOutVertically(
                tween<IntOffset>(durationMillis = 560, easing = OnboardingDismissEasing),
            ) { it },
        ) {
            OnboardingScreen(
                signedIn = signedIn,
                initialName = remember {
                    ListenTogether.nickname().ifBlank { account?.name.orEmpty() }
                },
                onNameChosen = ListenTogether::setNickname,
                onSignIn = { webSession = WebSessionMode.SIGN_IN },
                onFinish = AppSettings::setOnboardingComplete,
            )
        }

        // ---- Google sign-in (full screen WebView) ----
        webSession?.let { mode ->
            BackHandler { webSession = null }
            // Raised by "Use this channel", read by the browser as "take the
            // session from the page as it now stands". A counter rather than a
            // flag so a second tap, after a failed first one, is still a new
            // request rather than a value that was already true.
            var captureRequest by remember(mode) { mutableIntStateOf(0) }
            var captureFailed by remember(mode) { mutableStateOf(false) }
            var pageReady by remember(mode) { mutableStateOf(false) }
            var confirmingProfile by remember(mode) { mutableStateOf(false) }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { webSession = null }) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.close),
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = when (mode) {
                                    WebSessionMode.SIGN_IN -> stringResource(R.string.sign_in_youtube_music)
                                    WebSessionMode.SWITCH_CHANNEL -> stringResource(R.string.choose_profile)
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            if (pageReady) {
                                Text(
                                    text = if (captureFailed) {
                                         stringResource(R.string.profile_unavailable)
                                     } else {
                                         stringResource(R.string.switch_profile_hint)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                )
                            }
                        }
                        if (pageReady) {
                            TextButton(onClick = {
                                captureFailed = false
                                confirmingProfile = true
                                captureRequest++
                            }, enabled = !confirmingProfile) {
                                Text(
                                    if (confirmingProfile) stringResource(R.string.checking)
                                    else stringResource(R.string.use_this_profile),
                                )
                            }
                        }
                    }
                    YtMusicLoginScreen(
                        mode = mode,
                        initialCookie = if (mode == WebSessionMode.SWITCH_CHANNEL) {
                            googleAccounts.firstOrNull { it.accountId == activeAccountId }?.cookie
                        } else null,
                        captureRequest = captureRequest,
                        onPageReady = { pageReady = it },
                        onCaptureUnavailable = {
                            confirmingProfile = false
                            captureFailed = true
                        },
                        onCaptured = { session ->
                            viewModel.onWebSession(session, mode) { accepted ->
                                confirmingProfile = false
                                if (accepted) {
                                    webSession = null
                                    if (mode == WebSessionMode.SIGN_IN) selectedTab = TAB_LIBRARY
                                } else {
                                    captureFailed = true
                                }
                            }
                        },
                    )
                }
            }
        }

        if (showLyricsSources) {
            BackHandler { showLyricsSources = false }
            LyricsSourcesDialog(
                hazeState = hazeState,
                onDismiss = { showLyricsSources = false },
            )
        }

        if (songSortMenuOpen) {
            BackHandler { songSortMenuOpen = false }
            FrostedSortMenu(
                hazeState = hazeState,
                selected = songSort,
                onSelect = { option ->
                    detail?.browseId?.let { AppSettings.setDetailSongSort(it, option) }
                    songSortMenuOpen = false
                },
                // Flipping the date direction deliberately leaves the menu up:
                // closing it here would cut the arrow's rotation animation off
                // before it played, and the open menu lets the direction flip
                // read against the list reordering behind the frost.
                onFlipDateDirection = {
                    detail?.browseId?.let { browseId ->
                        val next = when (songSort) {
                            SongSort.DATE_ADDED_DESC -> SongSort.DATE_ADDED_ASC
                            SongSort.DATE_ADDED_ASC -> SongSort.DATE_ADDED_DESC
                            else -> SongSort.DATE_ADDED_DESC
                        }
                        AppSettings.setDetailSongSort(browseId, next)
                    }
                },
                onDismiss = { songSortMenuOpen = false },
            )
        }

        val menuFolder = detail?.browseId?.takeIf { it.isDeviceFolder() }
        if (folderMenuOpen && menuFolder != null) {
            BackHandler { folderMenuOpen = false }
            val downloadsFolder = menuFolder == "local:downloads"
            val viewType = folderViewTypeOf(menuFolder)
            FrostedFolderMenu(
                hazeState = hazeState,
                sort = folderSortOf(menuFolder),
                viewType = viewType,
                onSort = { option ->
                    if (downloadsFolder) AppSettings.setDownloadedMusicSort(option)
                    else AppSettings.setLocalMusicSort(option)
                    folderMenuOpen = false
                },
                onToggleViewType = {
                    val next = if (viewType == LibraryViewType.GRID) LibraryViewType.LIST else LibraryViewType.GRID
                    if (downloadsFolder) AppSettings.setDownloadedMusicViewType(next)
                    else AppSettings.setLocalMusicViewType(next)
                    folderMenuOpen = false
                },
                onDismiss = { folderMenuOpen = false },
            )
        }

        AnimatedVisibility(
            visible = showAccountSelector,
            enter = fadeIn(animationSpec = tween(200)) + slideInVertically(
                animationSpec = tween(280, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)),
            ) { it },
            exit = fadeOut(animationSpec = tween(160)) + slideOutVertically(
                animationSpec = tween(220),
            ) { it },
        ) {
            BackHandler { showAccountSelector = false }
            val bottomBarsDp = with(LocalDensity.current) {
                if (floatingBarsHeight.intValue > 0) floatingBarsHeight.intValue.toDp()
                else if (player.song != null) 140.dp
                else 80.dp
            }
            AccountProfileSelector(
                accounts = googleAccounts,
                activeAccountId = activeAccountId,
                activeProfileId = activeProfileId,
                hazeState = hazeState,
                onSelect = { selected, profile -> viewModel.selectProfile(selected.accountId, profile.profileId) },
                onAddAccount = {
                    showAccountSelector = false
                    webSession = WebSessionMode.SIGN_IN
                },
                onRemoveAccount = { selected ->
                    viewModel.removeAccount(selected.accountId)
                    showAccountSelector = false
                },
                onOpenSettings = {
                    showAccountSelector = false
                    showSettings = true
                },
                onAccountIntegrations = {
                    showAccountSelector = false
                    settingsSubScreen = "account_scrobbling"
                    showAccountScrobbling = true
                },
                onDismiss = { showAccountSelector = false },
                bottomPadding = bottomBarsDp + 10.dp,
                maxWidth = floatingBarMaxWidth,
            )
        }

        if (showAppLanguage) {
            BackHandler { showAppLanguage = false }
            AppLanguageDialog(
                hazeState = hazeState,
                onDismiss = { showAppLanguage = false },
            )
        }

        if (showTranslationLanguage) {
            BackHandler { showTranslationLanguage = false }
            TranslationLanguageDialog(
                hazeState = hazeState,
                onDismiss = { showTranslationLanguage = false },
            )
        }

        if (showListenBrainzLogin) {
            var tokenInput by remember { mutableStateOf(listenBrainzToken) }
            ListenBrainzTokenAlert(
                hazeState = hazeState,
                tokenInput = tokenInput,
                onTokenInputChange = { tokenInput = it },
                onSave = {
                    AppSettings.setListenBrainzToken(tokenInput.trim())
                    showListenBrainzLogin = false
                },
                onDismiss = { showListenBrainzLogin = false },
            )
        }

        if (showWebDavEditor) {
            BackHandler { showWebDavEditor = false }
            ServerEditorHost(
                hazeState = hazeState,
                title = stringResource(R.string.webdav),
                description = stringResource(R.string.webdav_description),
                fields = listOf(
                    FieldConfig(
                        initial = AppSettings.webdavUrl.value,
                        placeholder = stringResource(R.string.webdav_server_url_hint),
                        keyboardType = KeyboardType.Uri,
                    ),
                    FieldConfig(
                        initial = AppSettings.webdavUsername.value,
                        placeholder = stringResource(R.string.username),
                    ),
                    FieldConfig(
                        initial = AppSettings.webdavPassword.value,
                        placeholder = stringResource(R.string.password),
                        keyboardType = KeyboardType.Password,
                        isPassword = true,
                    ),
                ),
                canSubmit = { it[0].isNotBlank() },
                testFailedRes = R.string.webdav_test_failed,
                onTest = { (url, username, password) ->
                    com.music.bitchord.data.webdav.WebDavRepository.testConnection(
                        url.trim(),
                        username.trim(),
                        password,
                    )
                },
                onSave = { (url, username, password) ->
                    AppSettings.setWebDavUrl(url.trim())
                    AppSettings.setWebDavUsername(username.trim())
                    AppSettings.setWebDavPassword(password)
                    showWebDavEditor = false
                },
                onDismiss = { showWebDavEditor = false },
            )
        }

        if (showSmbEditor) {
            BackHandler { showSmbEditor = false }
            ServerEditorHost(
                hazeState = hazeState,
                title = stringResource(R.string.smb),
                description = stringResource(R.string.smb_description),
                fields = listOf(
                    FieldConfig(
                        initial = AppSettings.smbHost.value,
                        placeholder = stringResource(R.string.smb_server_hint),
                        keyboardType = KeyboardType.Uri,
                    ),
                    FieldConfig(
                        initial = AppSettings.smbShare.value,
                        placeholder = stringResource(R.string.smb_share_hint),
                    ),
                    FieldConfig(
                        initial = AppSettings.smbBasePath.value,
                        placeholder = stringResource(R.string.smb_folder_hint),
                    ),
                    FieldConfig(
                        initial = AppSettings.smbUsername.value,
                        placeholder = stringResource(R.string.username),
                    ),
                    FieldConfig(
                        initial = AppSettings.smbPassword.value,
                        placeholder = stringResource(R.string.password),
                        keyboardType = KeyboardType.Password,
                        isPassword = true,
                    ),
                ),
                canSubmit = { it[0].isNotBlank() && it[1].isNotBlank() },
                testFailedRes = R.string.smb_test_failed,
                onTest = { (host, share, folder, username, password) ->
                    com.music.bitchord.data.smb.SmbRepository.testConnection(
                        host.trim(),
                        share.trim(),
                        folder.trim(),
                        username.trim(),
                        password,
                    )
                },
                onSave = { (host, share, folder, username, password) ->
                    AppSettings.setSmbHost(host.trim())
                    AppSettings.setSmbShare(share.trim())
                    AppSettings.setSmbBasePath(folder.trim())
                    AppSettings.setSmbUsername(username.trim())
                    AppSettings.setSmbPassword(password)
                    showSmbEditor = false
                },
                onDismiss = { showSmbEditor = false },
            )
        }

        // A clash mid-upload, answered here so the scrim covers the tab bar
        // and mini player like every other alert. Backing out is a skip —
        // leaving the batch suspended on a dismissed dialog would hang the
        // upload with no way to reach the question again.
        uploadConflict?.let { req ->
            var applyToAll by remember(req) { mutableStateOf(false) }
            val answer: (com.music.bitchord.data.webdav.WebDavUploads.Choice) -> Unit = { choice ->
                req.answer.complete(
                    com.music.bitchord.data.webdav.WebDavUploads.Resolution(choice, applyToAll),
                )
            }
            BackHandler { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.SKIP) }
            WebDavConflictAlert(
                hazeState = hazeState,
                fileName = req.fileName,
                showApplyToAll = req.remaining > 0,
                applyToAll = applyToAll,
                onApplyToAllChange = { applyToAll = it },
                onOverwrite = { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.OVERWRITE) },
                onKeepBoth = { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.KEEP_BOTH) },
                onSkip = { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.SKIP) },
                onDismiss = { answer(com.music.bitchord.data.webdav.WebDavUploads.Choice.SKIP) },
            )
        }

        // ---- Discord sign-in (full screen WebView) ----
        if (showDiscordLogin) {
            BackHandler { showDiscordLogin = false }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { showDiscordLogin = false }) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.close),
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        Text(
                            "Sign in to Discord",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    DiscordLoginScreen(
                        onTokenCaptured = { token ->
                            AppSettings.setDiscordToken(token)
                            showDiscordLogin = false
                        },
                    )
                }
            }
        }

        // ---- Spotify sign-in (full screen WebView) ----
        // Out here with Discord's rather than on the Spotify page itself: see
        // SpotifyLoginScreen for what the blurred content tree does to a WebView.
        if (showSpotifyLogin) {
            BackHandler { showSpotifyLogin = false }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { showSpotifyLogin = false }) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.close),
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        Text(
                            stringResource(R.string.spotify_sign_in),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    SpotifyLoginScreen(
                        modifier = Modifier.navigationBarsPadding(),
                        onConnected = { token ->
                            AppSettings.setSpotifySpdcToken(token)
                            showSpotifyLogin = false
                        },
                    )
                }
            }
        }

        if (showSpotifyCanvasAuth) {
            BackHandler { showSpotifyCanvasAuth = false }
            SpotifyCanvasAuthScreen(
                onNavigateUp = { showSpotifyCanvasAuth = false }
            )
        }


        discordDialog?.let { which ->
            DiscordDialogHost(
                which = which,
                hazeState = hazeState,
                onDismiss = { discordDialog = null },
            )
        }

        // At the root with the source editor, and for the same two reasons: it
        // is a haze card that has to sample the backdrop it is *not* inside,
        // and a full-window scrim that has to be full-window.
        if (editingPartyServer) {
            PartyServerEditor(
                hazeState = hazeState,
                onDismiss = { editingPartyServer = false },
            )
        }

        if (editingSignatureApi) {
            SignatureApiEditor(
                hazeState = hazeState,
                onDismiss = { editingSignatureApi = false },
            )
        }

        editingSource?.let { config ->
            SourceEditorAlert(
                hazeState = hazeState,
                config = config,
                onDismiss = { editingSource = null },
                onSaved = { editingSource = null },
                onDelete = {
                    SourceRegistry.remove(config.id)
                    editingSource = null
                },
                scope = scope,
            )
        }

        if (confirmJioSaavn) {
            ConfirmationAlert(
                hazeState = hazeState,
                title = stringResource(R.string.enable_jiosaavn),
                description = stringResource(R.string.jiosaavn_mismatch_warning),
                confirmLabel = stringResource(R.string.enable_anyway),
                onConfirm = {
                    SourceRegistry.configs.value
                        .firstOrNull { it.kind == SourceKind.JIOSAAVN }
                        ?.let { SourceRegistry.setEnabled(it.id, true) }
                    confirmJioSaavn = false
                },
                onDismiss = { confirmJioSaavn = false },
            )
        }
}

/** UIKit's sheet curve: leaves at once, settles long — a sheet let go of, not pushed. */
private val OnboardingDismissEasing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

private fun tween(durationMillis: Int) =
    androidx.compose.animation.core.tween<Float>(durationMillis)

@Composable
private fun LibrarySort.localizedLabel(): String = when (this) {
    LibrarySort.DEFAULT -> stringResource(R.string.sort_default)
    LibrarySort.TITLE_ASC -> stringResource(R.string.sort_title_ascending)
    LibrarySort.TITLE_DESC -> stringResource(R.string.sort_title_descending)
}

/**
 * The track-list sort menu, styled after the account switcher: a full-screen
 * scrim to catch the dismissal tap, and the options on a frosted panel that
 * blurs the page behind it. Composed here in the main hierarchy rather than
 * as a popup window — which is exactly what lets the haze see the content it
 * is blurring.
 */
@Composable
private fun FrostedSortMenu(
    hazeState: HazeState,
    selected: SongSort,
    onSelect: (SongSort) -> Unit,
    onFlipDateDirection: () -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss) {
        // Date added is one row, Spotify-style: the arrow on it shows
        // the direction — up for newest first, down for oldest — and
        // tapping flips it, the rotation animating the flip. Up is
        // also where a fresh activation lands, newest first being the
        // point of the feature.
        val dateActive = selected == SongSort.DATE_ADDED_ASC ||
            selected == SongSort.DATE_ADDED_DESC
        val arrowRotation by animateFloatAsState(
            targetValue = if (selected == SongSort.DATE_ADDED_ASC) 180f else 0f,
            animationSpec = tween(durationMillis = 200),
            label = "dateAddedArrow",
        )
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { onFlipDateDirection() }
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.sort_date_added_toggle),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            if (dateActive) {
                Icon(
                    Icons.Rounded.ArrowUpward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.rotate(arrowRotation),
                )
            }
        }
        SongSort.entries
            .filter { it != SongSort.DATE_ADDED_ASC && it != SongSort.DATE_ADDED_DESC }
            .forEach { option ->
                FrostedMenuRow(
                    label = option.localizedLabel(),
                    checked = option == selected,
                    onClick = { onSelect(option) },
                )
            }
    }
}

/**
 * A device folder's menu, off the same button: list or grid for its tabs, then
 * its sort orders — the Files app's arrangement, view first and order under it.
 */
@Composable
private fun FrostedFolderMenu(
    hazeState: HazeState,
    sort: LocalMusicSort,
    viewType: LibraryViewType,
    onSort: (LocalMusicSort) -> Unit,
    onToggleViewType: () -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss) {
        val grid = viewType == LibraryViewType.GRID
        FrostedMenuRow(
            label = stringResource(if (grid) R.string.switch_to_list_view else R.string.switch_to_grid_view),
            checked = false,
            onClick = onToggleViewType,
            icon = if (grid) BitChordIcons.ListView else BitChordIcons.GridView,
        )
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
        LocalMusicSort.entries.forEach { option ->
            FrostedMenuRow(
                label = option.localizedLabel(),
                checked = option == sort,
                onClick = { onSort(option) },
            )
        }
    }
}

/** The scrim and frosted panel both top-bar menus are drawn on. */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
private fun FrostedMenuPanel(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceDynamicBlur by AppSettings.effectiveReduceDynamicBlur.collectAsStateWithLifecycle()
    val shape = MaterialTheme.shapes.extraLarge
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = .48f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.TopEnd,
    ) {
        Surface(
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = shape,
            modifier = Modifier
                .padding(top = 56.dp, end = 20.dp)
                .width(IntrinsicSize.Max)
                .clip(shape)
                .then(
                    if (reduceDynamicBlur) {
                        Modifier.background(MaterialTheme.colorScheme.surface)
                    } else {
                        Modifier.optimizedHazeEffect(
                            state = hazeState,
                            style = HazeMaterials.thin(MaterialTheme.colorScheme.surface),
                        )
                    },
                )
                .clickable(onClick = {}),
        ) {
            Column(Modifier.padding(vertical = 8.dp), content = content)
        }
    }
}

/** One option on a frosted menu: its label, and a tick or [icon] at the end. */
@Composable
private fun FrostedMenuRow(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        if (checked) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        } else if (icon != null) {
            Spacer(Modifier.width(16.dp))
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SongSort.localizedLabel(): String = when (this) {
    SongSort.DEFAULT -> stringResource(R.string.sort_default)
    SongSort.TITLE_ASC -> stringResource(R.string.sort_title_ascending)
    SongSort.TITLE_DESC -> stringResource(R.string.sort_title_descending)
    SongSort.DATE_ADDED_ASC -> stringResource(R.string.sort_date_added_oldest)
    SongSort.DATE_ADDED_DESC -> stringResource(R.string.sort_date_added)
}

/** Map key prefix for an album/playlist page's track-selection state. */
private const val RELEASE_SELECTION_PREFIX = "selection:"

/**
 * Whether this page id is one of the device folders — `local:downloads`,
 * `local:all` and the rest, the pages with Songs / Artists / Albums tabs.
 *
 * Asked rather than `startsWith("local:")` because that prefix covers unlike
 * pages: a folder, one downloaded playlist, and an album or artist grouped out
 * of a folder — the last two plain track listings that want the same chrome
 * every other release page gets. See [Downloads.PLAYLIST_PREFIX] and
 * [LocalGroups.PREFIX] for why they share a namespace at all.
 */
private fun String?.isDeviceFolder(): Boolean =
    this != null && startsWith("local:") && this != OFFLINE_STAR_BROWSE_ID &&
        !startsWith(Downloads.PLAYLIST_PREFIX) && !startsWith(LocalGroups.PREFIX)

/**
 * Whether [videoId] is the track playing, and is known to be playing YouTube's
 * own copy — which decides whether the player menu leads with "Revert to
 * original" or with "Upgrade quality".
 *
 * See [QualityUpgrade.isKnownToBePlayingYouTubesOwn] for why "known" is doing
 * real work here: an unresolved track playing off the disk cache answers false,
 * and keeps the revert on offer.
 */
private fun playingYouTubesOwn(videoId: String, controller: MediaController?): Boolean {
    val item = controller?.currentMediaItem?.takeIf { it.mediaId == videoId } ?: return false
    return QualityUpgrade.isKnownToBePlayingYouTubesOwn(
        videoId,
        item.localConfiguration?.uri?.let(QualityUpgrade::cacheTag),
    )
}

/** `M:SS`/`H:MM:SS`, the same shape [String?.durationMillis] parses back. */
private fun formatDurationText(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(Locale.ROOT, minutes, seconds)
}

/**
 * How far short of the end a seek is allowed to land.
 *
 * Seeking to the final millisecond is indistinguishable from the track running
 * out, so it starts the next song — which is not what anyone dragging to the end
 * of the bar, or tapping the last line of a lyric, is asking for. A second back
 * from the end plays the outro instead.
 */
private const val SEEK_END_GUARD_MS = 1_000L

/**
 * How far a detail page scrolls before its title moves up into the bar.
 *
 * Roughly the height of the sleeve and the credit stacked above the Play pair,
 * so the two titles hand over as the header one leaves rather than sitting on
 * screen together. The bar cross-fades over 220ms, which absorbs the difference
 * between that estimate and a particular page's real header.
 */
private val DETAIL_TITLE_DROP = 320.dp

/**
 * How fast, a second, a mini-player pull has to be moving when the finger
 * lifts to decide open or closed on its own, wherever it got to — see
 * [MiniPlayerPull]. A flick is a whole gesture; only a slow pull is judged by
 * the distance it covered.
 */
private val PLAYER_PULL_FLING_VELOCITY = 400.dp

/** M3's own scrim strength, which the player's dim stands in for. */
private const val PLAYER_SCRIM_ALPHA = 0.32f

/**
 * The player sheet's shape: square, as [RectangleShape] was, but reaching a
 * whole sheet's height above the sheet's top edge.
 *
 * The sheet's Surface clips its content to this shape, and on the way down to
 * the mini player the artwork travels ahead of the sheet carrying it — up
 * above the sheet's top edge, where a plain rectangle cut it off mid-air,
 * leaving only its lower part to arrive in the bar. Nothing else is drawn
 * outside the sheet (its background is transparent and it casts no shadow),
 * so at rest this is the rectangle it replaces.
 */
private object PlayerSheetShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect(0f, -size.height, size.width, size.height))
}

private fun isSameSong(a: Song?, b: Song?): Boolean {
    if (a == null || b == null) return false
    val aId = a.videoId.trim()
    val bId = b.videoId.trim()
    if (aId.isNotEmpty() && aId == bId) return true

    val aUri = a.localUri?.trim()
    val bUri = b.localUri?.trim()
    if (!aUri.isNullOrEmpty() && (aUri == bUri || aUri == bId)) return true
    if (!bUri.isNullOrEmpty() && (bUri == aId || bUri == aUri)) return true

    val aPath = a.localPath?.trim()
    val bPath = b.localPath?.trim()
    if (!aPath.isNullOrEmpty() && (aPath == bPath || aPath == bUri || aPath == bId)) return true
    if (!bPath.isNullOrEmpty() && (bPath == aUri || bPath == aId)) return true

    // Title+artist fallback only when at least one side has no
    // catalogue id: tapping a cover/version (different videoId,
    // same title+artist — the Covers and remixes case) must play
    // that version, not resume the one already playing.
    if ((aId.isEmpty() || bId.isEmpty()) &&
        a.title.isNotBlank() && a.title.equals(b.title, ignoreCase = true) &&
        a.artist.isNotBlank() && a.artist.equals(b.artist, ignoreCase = true)
    ) {
        return true
    }
    return false
}


/**
 * Chrome tint for a detail page, computed in this leaf rather than the root.
 *
 * The palette crossfades over ~260ms and the Apple-art version flow ticks
 * whenever any artist art lands; collecting either in [BitChordApp] recomposed
 * the whole root on every animation frame / art fetch. Here only the scrim
 * that consumes the colour recomposes.
 */
@Composable
private fun DetailChromeColor(
    detail: DetailPage?,
    detailVisible: Boolean,
    content: @Composable (Color) -> Unit,
) {
    val appleArtVersion by AppleArtistArtRepository.updates.collectAsStateWithLifecycle()
    val detailApple = remember(detail?.title, detail?.type, appleArtVersion) {
        detail?.takeIf { it.type == BrowseType.ARTIST }
            ?.let { AppleArtistArtRepository.cached(it.title) }
    }
    val palette = rememberArtworkPalette(
        imageUrl = detailApple?.heroUrl ?: detail?.thumbnailUrl,
        keyColors = detailApple?.keyColors(),
    )
    content(
        if (detailVisible) palette.background
        else MaterialTheme.colorScheme.background,
    )
}

// Tab indices (TAB_HOME/TAB_LIBRARY/TAB_EXPLORE/TAB_SEARCH) live in
// ui/TabNavigation.kt, with the tap-routing rule.

/**
 * What a tab's key is prefixed with in the content switcher above.
 *
 * The index is read back off it there rather than off `selectedTab`, so the
 * prefix has to be the one thing both the writing and the reading agree on.
 */
private const val TAB_KEY = "tab:"
