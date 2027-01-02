package com.music.bitchord.data.settings

import com.music.bitchord.data.webdav.update
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.music.bitchord.isBlurConstrainedDevice
import com.music.bitchord.isLowRamDevice
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.Player
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.canvas.SpotifyToken
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.playback.EqLayout
import com.music.bitchord.playback.EqualizerPreset
import com.music.bitchord.playback.PeqBand
import com.music.bitchord.playback.PeqLimits
import com.music.bitchord.playback.PeqProfile
import com.music.bitchord.playback.PeqProfileCodec
import com.music.bitchord.playback.Surround3dMode
import com.music.bitchord.playback.defaultPeqBands
import com.music.bitchord.playback.peqCurve
import com.music.bitchord.ui.player.PlayerColorVariant
import com.music.bitchord.ui.performance.BlurTierPolicy
import com.music.bitchord.ui.player.PlayerInterfaceStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch


/**
 * Whether a stream started under this ceiling may be served by [kind].
 *
 * Asked per stream rather than written into
 * [SourceConfig.enabled][com.music.bitchord.data.sources.SourceConfig.enabled],
 * which is what this used to do — an `applyQualityPreset` call flipped the
 * module and JioSaavn switches the moment a rung was picked. Two things
 * were wrong with that and both were reported together: picking a rung for
 * *mobile data* turned the sources off while sitting on Wi-Fi, and nothing
 * turned them back on when the connection changed, so a Wi-Fi ceiling of
 * Lossless still had no lossless source to reach. A ceiling is a property
 * of the connection in force; the switches on the Sources screen are the
 * user's standing choice. Storing the first in the second lost the second.
 *
 * [SourceKind.YOUTUBE] is permitted on every rung: it is what [maxKbps]
 * caps, and it is the only source that can answer at all when the ones
 * above it are skipped.
 */
fun AudioQuality.permits(kind: SourceKind): Boolean = when (this) {
    AudioQuality.LOSSLESS -> true
    AudioQuality.HIGH, AudioQuality.MEDIUM, AudioQuality.LOW ->
        kind == SourceKind.JIOSAAVN || kind == SourceKind.YOUTUBE
}

/**
 * PCM format requested from Media3's AudioTrack sink.
 *
 * FLOAT_32 is not a cosmetic "hi-res" switch: it makes Media3 convert
 * high-resolution integer PCM to IEEE-754 float and configure AudioTrack for
 * PCM_FLOAT. Android may still route/resample it according to the selected
 * output device, which is why the player exposes the negotiated format.
 */
enum class OutputPcmMode(val label: String) {
    PCM_16("16-bit PCM"),
    FLOAT_32("32-bit float"),
}

/**
 * What to keep when a track is saved to the device.
 *
 * Deliberately not [AudioQuality]. That enum budgets a *stream*, and is priced
 * per hour because the same bytes are spent again on every replay. A download is
 * the opposite trade — paid for once, kept, played from disk forever after — so
 * the figure that decides it is what one track costs, and the rung worth
 * defaulting to is the top one rather than the cheap one.
 *
 * The rungs themselves differ too. On the YouTube fallback path a download is
 * Opus-in-WebM (see
 * [StreamResolver.resolveForDownload][com.music.bitchord.data.innertube.StreamResolver.resolveForDownload]),
 * while configured sources can supply their own AAC or lossless copy. And
 * [LOSSLESS] has no streaming counterpart at all: it is the only rung that lets
 * a configured source's bit-exact file end up as a file on disk.
 */
enum class DownloadQuality(
    /** Ceiling for the YouTube Opus ladder. [Int.MAX_VALUE] means "whichever rung is best". */
    val maxKbps: Int,
    val label: String,
    val detail: String,
    /** Roughly what one four-minute track costs at this rung, sans unit context. */
    val perTrack: String,
    /** Whether a source's bit-exact file is worth keeping, or a transcode will do. */
    val keepsLossless: Boolean,
) {
    STANDARD(128, "Standard", "~128 kbps Opus · fits more on the device", "~4 MB", false),
    HIGH(Int.MAX_VALUE, "High", "Best audio on offer; source quality first", "~8 MB", false),
    LOSSLESS(
        Int.MAX_VALUE,
        "Lossless",
        "Bit-exact if a source has it, best Opus if not",
        "~35 MB",
        true,
    ),
}

data class SavedPlaylistEntry(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val trackCount: Int = 0,
)

/** Dark-only: there is no light or system-following mode. A legacy persisted
 * "LIGHT"/"SYSTEM" value no longer resolves and falls back to [DARK] on load. */
enum class ThemeMode(val label: String) {
    DARK("Dark"), DYNAMIC("Dynamic")
}

/**
 * Which of the equaliser's two tabs is driving the sound.
 *
 * One at a time rather than both at once: they are two ways of describing the
 * same curve, and summing them would mean a tone pad sitting at dead centre
 * still quietly altering whatever the sliders said.
 */
enum class EqualizerMode {
    /** The tone pad: tilt, contour, and how wide each is. */
    DYNAMIC,

    /** Seven sliders and a preset list. */
    MANUAL,

    /** Full parametric EQ: 1-20 free bands with freq/gain/Q/type each. */
    PEQ,
}

/** Stable persisted ordering for each on-device music library. */
enum class LocalMusicSort {
    TITLE_ASC,
    TITLE_DESC,
    DATE_ADDED,
    DATE_MODIFIED,
}

/**
 * Ordering for the track list on an album or playlist page — the same idea as
 * the Downloads folder's sort, with a date option for the one thing a
 * catalogue row can still be dated by: the position it sits at. A playlist's
 * running order is the order songs were added in — YouTube Music appends each
 * addition at the foot — so read backwards it *is* a date order, newest first.
 * DetailScreen.kt holds the sort itself. Persisted app-wide rather than per
 * page: one choice, kept until the user makes another.
 */
enum class SongSort {
    DEFAULT,
    TITLE_ASC,
    TITLE_DESC,
    DATE_ADDED_ASC,
    DATE_ADDED_DESC,
}

/**
 * App settings, backed by SharedPreferences and exposed as flows.
 *
 * PlaybackService runs in the same process as the UI, so it observes these
 * same flows and applies changes to the live ExoPlayer instance immediately —
 * no restart, no rebinding.
 */
enum class SeekbarStyle(val displayName: String) {
    CLASSIC_WAVY("Classic Wavy"),
    DOUBLE_HELIX("DNA Helix"),
    HEARTBEAT_PULSE("Pulse ECG"),
    NEON_DASH("Segmented Dash"),
    HEARTBEAT_MONITOR("Heartbeat Monitor"),
    LIQUID_CAPSULE("Minimal Capsule"),
    SPECTRUM_EQUALIZER("Spectrum Equalizer"),
    ORBITAL_BEADS("Orbital Beads"),
    TACTILE_RULER("Tactile Ruler"),
}

object AppSettings {

    private lateinit var prefs: SharedPreferences
    private var lowRamDevice = false

    /**
     * OEM-declared low-RAM only, for the blur gate/default. Distinct from
     * [lowRamDevice] (which also treats a <=256 MB heap class as low-RAM for
     * image sizing): that clause falsely dropped capable Android 12+ phones
     * into the opaque blur fallback.
     */
    private var blurConstrainedDevice = false

    /** Only for the Discord, WebDAV and SMB secrets — everything else on here is plain prefs. */
    private lateinit var authStore: AuthStore

    /**
     * Quality ceilings, one per kind of connection — the point of the split is
     * that Wi-Fi can stay on Lossless while mobile data is capped. Both
     * default to Lossless; the mobile plan is the user's to budget, not ours
     * to assume.
     */
    val audioQualityWifi = MutableStateFlow(AudioQuality.LOSSLESS)
    val audioQualityCellular = MutableStateFlow(AudioQuality.LOSSLESS)

    /** Allowed duration difference when replacing a playing stream with one from a source. */
    val upgradeLengthSlackSeconds = MutableStateFlow(DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS)

    /** Maximum duration to search in the background for a lossless FLAC stream (4s–15s). */
    val streamSearchTimeoutSeconds = MutableStateFlow(DEFAULT_STREAM_SEARCH_TIMEOUT_SECONDS)

    /**
     * What a saved file should be, answered on its own terms.
     *
     * Kept apart from the two ceilings above on purpose. Those are about what
     * this minute's connection costs, and a download outlives the minute it was
     * started in — capping a permanent file at whichever network happened to be
     * in hand bakes a temporary decision into a lasting artefact, and the
     * reverse (a High ceiling on Wi-Fi implying 35MB FLACs of everything) is
     * just as wrong in the other direction.
     *
     * Data spend on a download is [wifiOnlyDownloads]' problem, not this
     * setting's, which is what lets this one be purely about the file.
     *
     * Defaults to [DownloadQuality.LOSSLESS] because that is what the download
     * path already did on an uncapped connection, and [migrateDownloadQuality]
     * keeps it that way for the people it didn't.
     */
    val downloadQuality = MutableStateFlow(DownloadQuality.LOSSLESS)

    /**
     * Refuse to start a download while the connection charges for data.
     *
     * Metered rather than literally-Wi-Fi, the same test [effectiveAudioQuality]
     * makes, because the thing worth protecting is the bill and not the radio: a
     * tethered hotspot is Wi-Fi that costs money, and an unmetered home
     * connection is worth using whether or not it arrives over Wi-Fi.
     *
     * On by default, and that is a deliberate change of behaviour for anyone
     * updating. [downloadQuality] defaulting to Lossless means a tap that used
     * to spend four megabytes of mobile data can now spend thirty-five, and of
     * the two ways to get that wrong — silently overspending a data plan, or
     * refusing with a sentence naming the switch that would allow it — only the
     * second is recoverable by the person it happens to.
     */
    val wifiOnlyDownloads = MutableStateFlow(true)

    /**
     * The listener's word that the signed-in YouTube account has Premium,
     * declared on the Account screen. Off by default: nothing here can
     * verify an entitlement, and the ~256 kbps rungs (itag 774 Opus,
     * 141 AAC) are only offered to a signed-in Premium account anyway —
     * see [YoutubePremiumPolicy][com.music.bitchord.data.innertube.YoutubePremiumPolicy].
     * Declaring it on a free account costs one signed-in ask per track
     * that returns the free ladder (251, then 140) and plays that.
     * Carried in backups like any other configuration.
     */
    val youtubePremiumAudio = MutableStateFlow(false)

    /**
     * A Premium rung was actually seen for the account signed in here,
     * so the Premium ask no longer rests on the declaration alone.
     * Reset on every account switch or sign-out, and kept out of
     * backups ([DEVICE_LOCAL]): it describes this account on this
     * device, and restoring it onto another account would declare
     * Premium nobody proved.
     */
    val youtubePremiumEvidence = MutableStateFlow(false)

    // Downloads always land in the canonical Music/UMtify folder now; the
    // old export/private toggle is gone rather than left as a no-op.

    /** Whether the active network charges for data. `null` while offline. */
    val meteredConnection = MutableStateFlow<Boolean?>(null)

    /**
     * Whether a network that can actually reach the internet is up.
     *
     * Stricter than [meteredConnection] being non-null, which only says the
     * framework has an active network: a Wi-Fi association with no upstream —
     * a plane's, a hotel's, a captive portal's — is active and un-metered and
     * will fail every request. This one needs the system's own
     * `INTERNET` + `VALIDATED` verdict, which is a probe the platform already
     * runs, so it costs nothing to trust.
     *
     * Starts true rather than false: the first callback lands a frame after
     * [init], and Home asking for the feed is better than Home showing an
     * offline library to somebody with a connection.
     */
    val internetAvailable = MutableStateFlow(true)

    /**
     * Manual Offline Mode: Home shows only what is already on this device.
     *
     * Deliberately independent of [internetAvailable] — the point of the switch
     * is to get the offline screen *with* a connection, to stop Home spending
     * data on a train, or to read a download on a plane without the feed
     * half-loading behind it. Home answers `!internetAvailable || this`, so a
     * lost connection is enough on its own and the switch only ever adds.
     */
    val offlineModeEnabled = MutableStateFlow(false)
    val isOfflineMode: StateFlow<Boolean> get() = offlineModeEnabled
    val isManualOfflineMode = MutableStateFlow(false)
    val customHomeCategoryOrder = MutableStateFlow<List<String>>(emptyList())

    /**
     * Whether the app should keep off the network right now — asked for with
     * [offlineModeEnabled], or forced by [internetAvailable] going false.
     *
     * This is the gate for things that *cost* data, like search: either half is
     * a reason not to ask a server, and a dead connection makes the question
     * unanswerable anyway. [offlineModeEnabled] read on its own is the gate for
     * things that are worth a promise instead of a guess — the player refuses an
     * online stream only when the switch is on, because a false negative from
     * `NET_CAPABILITY_VALIDATED` (a network that blocks the platform's own
     * connectivity probe) would then silence a working connection.
     */
    val isOffline: Boolean get() = offlineModeEnabled.value || !internetAvailable.value

    // `losslessAudio` used to live here, behind a "Prefer lossless" switch on
    // the Sources screen. It is gone: sources are asked for their best and each
    // degrades on its own terms, so the switch's only real effect was to ask a
    // module for a worse file than it was holding. See
    // [SourceResolver.requestForNow][com.music.bitchord.data.sources.SourceResolver.requestForNow],
    // which now reads [effectiveAudioQuality] and nothing else.

    val crossfadeSeconds = MutableStateFlow(0)

    /**
     * Lets Automix's analyzer decide the transition's timing and length
     * from each track's tempo, energy and structure, replacing the fixed
     * [crossfadeSeconds] window rather than needing it set to anything first
     * — [crossfadeSeconds] only matters here as a fallback while a pair is
     * still being analysed. Off by default: analysis costs a background
     * decode per track.
     *
     * See [com.music.bitchord.playback.smart.TransitionPlanner].
     */
    val smartFadeEnabled = MutableStateFlow(false)

    /** The CPU budget used by Automix's heuristic background analysis. */
    val automixPerformanceMode = MutableStateFlow(AutomixPerformanceMode.BALANCED)
    val skipSilence = MutableStateFlow(false)

    /** Requested PCM representation at the Android AudioTrack boundary. */
    val outputPcmMode = MutableStateFlow(OutputPcmMode.FLOAT_32)

    /** Prefer an attached USB audio output over the system's normal route. */
    val preferUsbDac = MutableStateFlow(true)

    /** Bypass all software DSP, EQ, ReplayGain, and mixer resampling when possible. */
    val bitPerfectMode = MutableStateFlow(false)
    /** Preserve the selected DSP settings while bypassing them on the built-in speaker route. */
    val disableDspOnPhoneSpeaker = MutableStateFlow(true)

    /**
     * Level every track to the same loudness, using YouTube's own
     * normalization figure for it — see
     * [com.music.bitchord.playback.PlaybackService.setupLoudnessEnhancer].
     *
     * On by default, which is the one genuinely contentious thing about it.
     * The case for it: a queue drawn from several sources is a queue of
     * several mastering eras, and the gap between a 1980s CD transfer and a
     * modern master is routinely fifteen decibels — loud enough that the
     * listener's own volume control is the wrong tool, because the setting
     * that suits one track hurts at the next. Every streaming service
     * normalizes by default for the same reason.
     *
     * The case against it is that a constant gain is still a multiplication,
     * so this is the first thing in UMtify that is *on* out of the box and
     * alters samples. Rather than hide that, the Audio Pipeline readout names
     * it: its Bit-exact row reports the first stage in the chain that is
     * altering samples, and switching this off is the first thing a listener
     * chasing an untouched signal would do.
     */
    val loudnessNormalization = MutableStateFlow(false)

    /** Skip loudness normalization while the active output is the phone's own speaker. */
    val loudnessOffOnSpeaker = MutableStateFlow(true)

    /**
     * Whether a source offering a Dolby Atmos rendition is allowed to serve it.
     *
     * On by default: where the device can decode it, Atmos is the premium
     * rendition the catalogue holds and the one most people are paying a
     * subscription for.
     *
     * Off is a real preference and not just a safety valve. Atmos is E-AC-3,
     * which is *lossy* — a track with an Atmos master is frequently also held
     * as a FLAC, and someone listening on wired headphones may well prefer the
     * bit-exact stereo copy to a spatial mix their output can't render. Turning
     * this off is how they say so; see
     * [ModuleSource.unplayable][com.music.bitchord.data.sources.ModuleSource],
     * which is where the refusal is applied.
     *
     * Independent of whether the device has a Dolby decoder of its own — that
     * question is
     * [DeviceCodecs.playsDolbyAtmos][com.music.bitchord.data.sources.DeviceCodecs],
     * and the two are deliberately not folded together: this one is the
     * listener's answer, is persisted, and must survive being read on a phone
     * that cannot honour it (a restored backup, a swapped device) without
     * quietly rewriting itself. Since the FFmpeg decoder took over the
     * rendering on those devices, this alone decides whether an Atmos rendition
     * is asked for — see
     * [DeviceCodecs.offersDolbyAtmos][com.music.bitchord.data.sources.DeviceCodecs.offersDolbyAtmos]
     * — and the switch is therefore enabled on every device rather than greyed
     * out where Dolby's own decoder is missing.
     */
    val dolbyAtmos = MutableStateFlow(true)

    /**
     * Widens stereo output via [com.music.bitchord.playback.SpatialAudioProcessor],
     * a stereo widening + cross-feed effect running inside ExoPlayer's own
     * pipeline. Not true object-based spatial audio — YouTube only ever hands
     * us a stereo stream, so there's no Atmos-style source to render.
     */
    val spatialAudio = MutableStateFlow(false)
    val studioMasterClarity = MutableStateFlow(true)

    /**
     * Master switch for 3D Surround, UMtify's own Float32 DSP chain
     * ([com.music.bitchord.playback.Surround3dProcessor]: anchored-bass
     * widening, crossfeed, early reflections and a diffuse tail). No
     * native Android reverb effect is involved.
     */
    val surround3d = MutableStateFlow(false)

    /**
     * 3D Surround intensity, 0..1000 promille. The spec default is
     * 600 (60%); a stored value is always preserved, so this only
     * decides what a listener who never moved the slider hears.
     */
    val surround3dStrength = MutableStateFlow(600)

    /**
     * Seconds per full LFO cycle for the moving 3D Surround modes
     * (Orbit 8D / Wave Drift / Twin Wave), 6..20. Voicing only, like
     * [surround3dMode]: the static modes ignore it, and changing it
     * never turns anything else off.
     */
    val surround3dSpeedSeconds = MutableStateFlow(12)

    /** Voicing for 3D Surround; independent of Clarity/Atmos exclusivity. */
    val surround3dMode = MutableStateFlow(Surround3dMode.STUDIO)

    /**
     * Hold the centre image (vocals, dialogue) against the widening.
     * Independent of Clarity/Atmos exclusivity, like [surround3dMode]:
     * these describe how the effect sounds when it runs, not whether it
     * may run.
     */
    val surround3dCenterAnchor = MutableStateFlow(true)

    /**
     * The app's own equaliser, master switch.
     *
     * Separate from the system equaliser row beside it, which is still there and
     * still opens the device's panel. The two stack rather than compete — this
     * one runs inside ExoPlayer before the sink, that one hangs off the audio
     * session after it — so someone who prefers their OEM's can leave this off
     * and lose nothing.
     */
    val equalizerEnabled = MutableStateFlow(false)

    /** Which tab is driving it. */
    val equalizerMode = MutableStateFlow(EqualizerMode.DYNAMIC)

    /** Tone pad, horizontal: warm at -5, bright at +5. */
    val equalizerToneX = MutableStateFlow(0)

    /** Tone pad, vertical: scooped at -5, mid-forward at +5. */
    val equalizerToneY = MutableStateFlow(0)

    /** Tone pad bandwidth: Broad when false, Focused when true. */
    val equalizerFocused = MutableStateFlow(false)

    /** Left/right trim, -1 hard left to +1 hard right. Applies to both tabs. */
    val equalizerBalance = MutableStateFlow(0f)

    /**
     * User headroom trim for the *current* [equalizerMode], applied after
     * the curve's automatic anti-clip attenuation. Each mode keeps its own
     * stored value (see [preampKeyFor]): an AutoEQ import's explicit
     * preamp (often -6..-12 dB) belongs to PEQ alone and must not follow
     * the listener into Manual/Dynamic, where it left a flat curve
     * rendering -and playing- at that offset. This flow always carries
     * the active mode's value, so DSP and UI readers need no mode check.
     */
    val equalizerPreampDb = MutableStateFlow(0f)

    /** The manual tab's seven gains, in decibels, low to high. */
    val equalizerBands = MutableStateFlow(EqualizerPreset.FLAT.bands)

    /**
     * Which preset the bands currently are, or [EqualizerPreset.CUSTOM].
     *
     * Derived from [equalizerBands] rather than independent of it — see
     * [setEqualizerBands] — so a slider dragged back to where a preset left it
     * makes the row say that preset's name again instead of "Custom" forever.
     */
    val equalizerPreset = MutableStateFlow(EqualizerPreset.FLAT)
    /** One locally saved custom curve, independent of the built-in presets. */
    val savedEqualizerPreset = MutableStateFlow<List<Float>?>(null)

    /** The PEQ tab's live bands (1-20), clamped to [PeqLimits]. */
    val peqBands = MutableStateFlow(defaultPeqBands())

    /** Name of the PEQ profile currently loaded, for UI and Audio Pipeline. */
    val peqProfileName = MutableStateFlow("PEQ")

    /**
     * Whether the PEQ curve carries its own auto make-up attenuation. Off
     * after an AutoEQ import that supplied an explicit preamp, so the two
     * never double-penalise; the listener can toggle it back on.
     */
    val peqAutoMakeup = MutableStateFlow(true)

    /** Named custom PEQ presets, independent of the legacy 7-band slot. */
    val savedPeqPresets = MutableStateFlow<List<PeqProfile>>(emptyList())

    /**
     * True when the live bands/preamp/make-up no longer match the named
     * profile in [peqProfileName] (edited after load/save, or that preset
     * was deleted). UI and Audio Pipeline mark the name as modified.
     */
    val peqProfileDirty = MutableStateFlow(false)

    /** Session-only band identity counter; see [PeqBand.id]. */
    private var nextPeqBandId = 1L

    /**
     * Coalesces [setPeqBands] persistence: a band drag fires it per
     * pointer move, and each persist re-derives the profile (peqCurve),
     * re-encodes its JSON and rewrites prefs. The runnable reads the
     * live flows when it fires, so it can never write a stale profile;
     * every immediate [persistPeqProfile] cancels a pending one. Lazy
     * so merely loading this object never touches the main looper.
     */
    private val peqPersistHandlerDelegate = lazy { Handler(Looper.getMainLooper()) }
    private val peqPersistHandler by peqPersistHandlerDelegate
    private val peqPersistRunnable = Runnable { persistPeqProfile() }

    /** Gives every band a unique stable id, preserving ones already set. */
    private fun ensurePeqBandIds(bands: List<PeqBand>): List<PeqBand> {
        val seen = HashSet<Long>()
        return bands.map { band ->
            if (band.id != 0L && seen.add(band.id)) {
                band
            } else {
                val fresh = nextPeqBandId++
                seen.add(fresh)
                band.copy(id = fresh)
            }
        }
    }

    val playbackSpeed = MutableStateFlow(1.0f)
    val themeMode = MutableStateFlow(ThemeMode.DARK)
    val amoledBlack = MutableStateFlow(true)
    val showTimeOfDayMixes = MutableStateFlow(true)

    val likedPlaylistIds = MutableStateFlow<Set<String>>(emptySet())
    val savedPlaylists = MutableStateFlow<List<SavedPlaylistEntry>>(emptyList())
    val dynamicThemeVariant = MutableStateFlow("EMERALD_GLASS")
    val customDynamicColors = MutableStateFlow<List<Int>>(emptyList())
    val replayGlassTheme = MutableStateFlow("AUTO")

    /** Keep playing similar music once the queue runs out. */
    val autoplay = MutableStateFlow(true)

    /** Whether the queue is held in shuffled order (Mix button). */
    val shuffleEnabled = MutableStateFlow(false)

    /** Repeat mode for the player — Off, All, or One. */
    val repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)

    /** Put the playing track's codec, bitrate and sample rate on the player. */
    val showNerdStats = MutableStateFlow(true)

    /**
     * Stream 16-bit/24-bit FLAC when available, auto-fallback to standard.
     *
     * Defaults on, and an absent preference reads as on: this switch used
     * to be decorative (lossless substitution ran off the quality ceiling
     * alone), so installs that never touched it were already streaming
     * lossless on a Lossless ceiling. Defaulting it off now that it
     * actually gates the search would silently take FLAC away from every
     * one of them. An explicitly stored off is preserved.
     */
    val enableLosslessStreaming = MutableStateFlow(true)

    /** Quality tier for lossless requests: "LOSSLESS" (16-bit) or "HI_RES_LOSSLESS" (24-bit). */
    val losslessQualityTier = MutableStateFlow("HI_RES_LOSSLESS")

    /** Custom Hi-Res API endpoint URL. Empty string uses the built-in pool. */
    val customLosslessEndpoint = MutableStateFlow("")

    /** Display name of the listener's imported .ttf/.otf, or null for the app's own face. */
    val customFont = MutableStateFlow<String?>(null)

    /** Bumped by every import, so picking a newer file under the same name re-sets the theme. */
    val customFontRevision = MutableStateFlow(0)

    /**
     * Freezes the main player's mesh gradient instead of letting it drift/crossfade.
     * Defaults on low-RAM devices unless the listener has saved a preference.
     */
    val reduceAnimation = MutableStateFlow(false)

    /**
     * Whether the welcome pages (party name, then YouTube sign-in) have been
     * through. Absent rather than true for anyone updating from a build that
     * had no onboarding, so they get it once too — they have no party name yet.
     */
    val onboardingComplete = MutableStateFlow(false)

    /** Requests a sustained high-refresh UI. Off keeps Android's automatic policy. */
    val highPerformanceMode = MutableStateFlow(false)

    /** Preferred UI refresh rate while [highPerformanceMode] is enabled. */
    val performanceRefreshRate = MutableStateFlow(DEFAULT_PERFORMANCE_REFRESH_RATE)

    /** Stop playback when the app is swiped away from the recent apps screen. */
    val stopOnTaskRemoved = MutableStateFlow(false)

    /** Hides the volume slider on the main player, leaving the rest of the layout to reflow. */
    val hideVolumeBar = MutableStateFlow(false)

    /**
     * The bottom action row — queue, sleep timer, shuffle, lyrics, repeat and
     * more — as a master switch plus one switch per key.
     *
     * The master is the only way to remove the row outright; the seven per-key
     * switches narrow it, and hiding every key empties it just the same. The
     * row re-centres whatever survives rather than leaving the gaps where the
     * hidden keys were.
     */
    val showPlayerBottomToolbar = MutableStateFlow(true)
    val showQueueButton = MutableStateFlow(true)
    val showSleepTimerButton = MutableStateFlow(true)
    val showShuffleButton = MutableStateFlow(true)
    val showLyricsButton = MutableStateFlow(true)
    val showRepeatButton = MutableStateFlow(true)
    val showMoreButton = MutableStateFlow(true)
    val showEqualizerButton = MutableStateFlow(true)

    /** Hides the device status bar (clock, battery, notifications) while the main player is open. */
    val hideStatusBarInPlayer = MutableStateFlow(false)

    /** Hides the "Playing from" / "Played by" caption at the top of the main player. */
    val hideSongStatus = MutableStateFlow(false)

    val showQueueHistory = MutableStateFlow(false)

    /** Swiping a song row plays it next instead of adding it to the end of the queue. */
    val swipeToPlayNext = MutableStateFlow(true)

    /** Once a song has been suggested or played this session, AutoPlay won't offer it again. */
    val dontRepeatSuggestions = MutableStateFlow(false)

    /**
     * Prefer the catalogue audio release when the selected result is a music
     * video. The video itself is still handed to the player first so its
     * metadata appears immediately while the catalogue match is resolved.
     */
    val preferMusicOnly = MutableStateFlow(false)

    /** Analyzes audio waveform/envelope to align matching playback moment between versions. */
    val smartVersionAlignment = MutableStateFlow(true)

    /**
     * Drops haze blur (status bar, mini player, bottom fade, lyrics focus) for a solid-fill look.
     * Defaults on low-RAM devices unless the listener has saved a preference.
     */
    val reduceDynamicBlur = MutableStateFlow(false)

    /**
     * What surfaces actually obey: [reduceDynamicBlur] widened by
     * [BlurTierPolicy] — low-RAM hardware, Android < 12 and Power Saver all
     * force the translucent fallback even when the setting itself is off.
     * The Settings toggle keeps reading/writing the stored setting above;
     * every rendering surface reads this. Starts reduced so nothing blurs
     * before [init] has priced the device.
     */
    val effectiveReduceDynamicBlur = MutableStateFlow(true)

    /** Whether this is a low-RAM device, for image/animation sizing gates. */
    val isLowRamDevice = MutableStateFlow(false)

    /** Live Power Saver state, feeding [effectiveReduceDynamicBlur]. */
    private val powerSaveMode = MutableStateFlow(false)
    private var watchingPowerSaver = false

    private fun refreshEffectiveReduceDynamicBlur() {
        effectiveReduceDynamicBlur.value = BlurTierPolicy.reduceBlur(
            reduceDynamicBlurSetting = reduceDynamicBlur.value,
            lowRamDevice = blurConstrainedDevice,
            sdkInt = Build.VERSION.SDK_INT,
            powerSaveMode = powerSaveMode.value,
        )
    }

    private fun watchPowerSaver(context: Context) {
        val power = context.getSystemService(PowerManager::class.java)
        powerSaveMode.value = power?.isPowerSaveMode == true
        refreshEffectiveReduceDynamicBlur()
        if (watchingPowerSaver) return
        watchingPowerSaver = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                powerSaveMode.value =
                    (receiverContext.getSystemService(PowerManager::class.java))
                        ?.isPowerSaveMode == true
                refreshEffectiveReduceDynamicBlur()
            }
        }
        runCatching {
            context.applicationContext.registerReceiver(
                receiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            )
        }
    }

    /** Real backdrop-sampled glass (blur, lens refraction) on the floating nav bar, Android 12+ only. */
    val liquidGlass = MutableStateFlow(true)

    /**
     * Type size, multiplied into whatever the *system* font scale already is.
     *
     * Applied at the root of the UI, where [androidx.compose.ui.platform.LocalDensity]
     * is handed a density built from these two — see
     * [com.music.bitchord.MainActivity]. A root override like that is read on
     * every recomposition, which is why the row in Settings takes effect in the
     * frame after it is moved rather than on the next launch.
     *
     * Multiplied rather than replacing, because a phone already set to its own
     * large-text mode is the exact device this is meant to go further on, not one
     * to quietly reset.
     */
    val fontScale = MutableStateFlow(1f)

    /**
     * Layout size — the dp-to-px step, so spacing, icon and tile sizes as well as
     * the text inside them. Android's own "Display size", but for this app only
     * and without the restart the system setting asks for.
     */
    val displayScale = MutableStateFlow(0.90f)

    /** Blurs unfocused lyric lines, keeping the active line sharp. */
    val lyricsBlur = MutableStateFlow(true)
    val colorSyncedFloatingLyrics = MutableStateFlow(true)

    /** Positive values delay synced lyrics; negative values bring them forward. */
    val lyricsOffsetMs = MutableStateFlow(0)

    /**
     * Which language the lyrics translate button translates *into*.
     *
     * Blank — the default — means "whatever the app is set to", and is stored
     * as blank rather than resolved once: someone who has never touched this
     * has expressed no preference, and switching the app to Spanish should
     * carry their lyrics with it rather than leaving them on the English they
     * happened to be reading the day the setting was written.
     */
    val translationLanguage = MutableStateFlow("")

    /**
     * Plays a looping video behind the cover art on the player when one is
     * published for the track — Spotify's Canvas, Apple's motion artwork.
     *
     * Costs a video stream on top of the audio one and reaches three
     * services that have nothing to do with playback, so it stays a switch —
     * but it is the better default, and most tracks resolve to no canvas at
     * all. See [CanvasRepository][com.music.bitchord.data.canvas.CanvasRepository].
     */
    val animatedCanvas = MutableStateFlow(false)

    /**
     * Whether [animatedCanvas] is allowed to actually stream on a metered
     * connection, as distinct from the switch that turns the feature off
     * altogether.
     *
     * Off by default. A canvas clip loops for as long as its track plays,
     * and every loop past the first re-fetches the same few seconds of video
     * — see [CanvasCache][com.music.bitchord.data.canvas.CanvasCache] for why
     * that costs network at all rather than being answered from a buffer —
     * so a few-second clip behind a four-minute track on cellular is not a
     * flat video cost, it is that cost repeated dozens of times per song.
     * That is the shape of the reported 8GB day: still art costs nothing
     * here and stays up regardless of this setting.
     */
    val canvasOverCellular = MutableStateFlow(false)

    /** Automatically collapses the lower controls after Spotify Canvas settles. */
    val spotifyCanvasAutoHide = MutableStateFlow(true)

    /** Tries Spotify before Apple Music and the other animated-art providers. */
    val prioritizeSpotifyCanvas = MutableStateFlow(false)

    /**
     * Secondary artist art: a user-hosted artist-signature API used only when
     * Apple Music has no title logo. Blank URL means unconfigured and the
     * lookup is skipped entirely — there is no hosted default.
     */
    val signatureApiEnabled = MutableStateFlow(true)
    val signatureApiUrl = MutableStateFlow("")

    /** Persistent toggle for YouTube Music source. Permanently enabled. */
    val enableYouTubeMusic = MutableStateFlow(true)

    /** Built-in Lossless audio providers: Internet Archive, Jamendo (disabled by default). */
    val enableInternetArchiveLossless = MutableStateFlow(false)
    val enableJamendoLossless = MutableStateFlow(false)
    val jamendoClientId = MutableStateFlow("")

    fun hasAnyBuiltInLossless(): Boolean =
        effectiveAudioQuality == AudioQuality.LOSSLESS ||
        enableInternetArchiveLossless.value ||
        enableJamendoLossless.value ||
        com.music.bitchord.data.sources.builtin.SoundCloudProvider.isEnabled

    /**
     * Blows the player's cover art out to a full-bleed banner running off the
     * top of the screen, rather than sitting it in a square card.
     *
     * The treatment motion artwork has always had, applied to still sleeves too.
     * Off restores the card: the sleeve keeps its corners, its shadow and its
     * shrink-while-paused, and only a clip goes full-bleed. Phones only either
     * way — see the hero notes in
     * [NowPlayingScreen][com.music.bitchord.ui.player.NowPlayingScreen].
     */
    val fullBleedArtwork = MutableStateFlow(false)
    val rotatingBackground = MutableStateFlow(false)
    val beatSyncedFluidMotion = MutableStateFlow(false)
    val seekbarStyle = MutableStateFlow(SeekbarStyle.CLASSIC_WAVY)
    val playerInterfaceStyle = MutableStateFlow(PlayerInterfaceStyle.UMTIFY_DEFAULT)
    val playerColorVariant = MutableStateFlow(PlayerColorVariant.DYNAMIC_COVER)

    /**
     * Puts v1.5's backdrop back on the player: four quantised blobs drifting
     * behind the whole screen, rather than the artwork's own colours hung off
     * the sleeve's bottom edge.
     *
     * Off by default, because the current backdrop replaced it for two reasons
     * that have not gone away — see [ArtworkMesh][com.music.bitchord.ui.player.ArtworkMesh]
     * for the colour one (a cover that is nine-tenths black with a red stripe
     * comes back from the quantiser as a red screen) and
     * [ArtworkMeshBackdrop][com.music.bitchord.ui.player.ArtworkMeshBackdrop]
     * for the cost one (blobs that drift are a full-screen blur redrawn while
     * they move, where a mesh is drawn once per track and then composited).
     * Kept as a switch because people asked for the old look back, and neither
     * reason is one a listener has to agree with.
     */
    val legacyMeshGradient = MutableStateFlow(true)

    /** Restores the expanded player to the surface the listener left open. */
    val lastPlayerScreen = MutableStateFlow(LastPlayerScreen.MAIN)

    /**
     * Time-synced lyrics on the player, lit up as they are sung.
     *
     * On by default — it is most of the point of the player screen — but it
     * reaches third-party lyric databases for every track played, so it stays
     * a switch, and [lyricsSources] narrows which of them get asked.
     */
    val syncedLyrics = MutableStateFlow(true)

    /** The databases [syncedLyrics] may ask. Empty is the same as off. */
    val lyricsSources = MutableStateFlow(LyricsSource.offered.toSet())

    /**
     * The order [lyricsSources] are asked in — see [LyricsRepository][com.music.bitchord.data.lyrics.LyricsRepository]:
     * every enabled source is asked at once, but a higher-priority one still
     * pending is never preempted by a lower one that happened to answer first.
     * Reordered from Settings, so this is a full permutation of
     * [LyricsSource.offered] rather than a subset — enabling and ordering are
     * independent choices.
     */
    val lyricsSourceOrder = MutableStateFlow<List<LyricsSource>>(LyricsSource.offered)

    /**
     * Off, the highest-priority source to answer at all is taken as the
     * lyrics, word-synced or not. On, a merely line-synced answer is held as
     * a fallback while the rest of [lyricsSourceOrder] is still checked for a
     * word-synced one — worth the extra network calls to some, not to others,
     * which is why it defaults off rather than being how [LyricsRepository]
     * always behaved.
     */
    val prioritizeSyllableSync = MutableStateFlow(false)

    /** User-issued credential required by api.paxsenix.org. */
    val paxSenixApiKey = MutableStateFlow("")

    /**
     * Disk budget for cached audio. [AudioCache][com.music.bitchord.playback.AudioCache]
     * evicts past it, and empties the cache — keeping the track that is playing —
     * once the directory reaches it. [UNLIMITED_CACHE_LIMIT_BYTES] means no
     * ceiling of the app's own.
     */
    val audioCacheLimitBytes = MutableStateFlow(DEFAULT_CACHE_LIMIT_BYTES)

    /**
     * Whether Library's "On device" shelf carries the Cached songs folder —
     * the completely cached YouTube and JioSaavn tracks held on disk. Enabled by default.
     */
    val showCacheFolder = MutableStateFlow(true)

    // ── Library ─────────────────────────────────────────────────────────────

    /** Hides short clips, recorder output and non-music formats from Local Music. */
    val filterNonMusicAudio = MutableStateFlow(true)

    val localMusicSort = MutableStateFlow(LocalMusicSort.TITLE_ASC)
    val downloadedMusicSort = MutableStateFlow(LocalMusicSort.TITLE_ASC)
    val localMusicViewType = MutableStateFlow(LibraryViewType.LIST)
    val downloadedMusicViewType = MutableStateFlow(LibraryViewType.LIST)
    /** Layout used by the Recents shelf on Play; compact tracks are the default. */
    val homeRecentsViewType = MutableStateFlow(LibraryViewType.LIST)
    val librarySort = MutableStateFlow(LibrarySort.DEFAULT)

    /**
     * Each album/playlist page's track-list order, keyed by browse id —
     * Spotify-style, every page keeps its own. A page never touched reads as
     * [SongSort.DEFAULT].
     */
    val detailSongSorts = MutableStateFlow<Map<String, SongSort>>(emptyMap())

    /** Empty means every MediaStore folder; otherwise this is a persisted SAF tree URI. */
    val localMusicFolderUri = MutableStateFlow("")

    /** Multi-folder selection: set of persisted SAF tree URIs or local absolute folder paths. */
    val localMusicFolders = MutableStateFlow<Set<String>>(emptySet())

    /** Persisted SAF custom folders: set of custom storage tree URIs added by user. */
    val localMusicCustomFolders = MutableStateFlow<Set<String>>(emptySet())

    /** Whether to automatically scan all device MediaStore audio folders. Defaults to false. */
    val scanAllAudioFolders = MutableStateFlow(false)

    /** Explicitly selected local songs (empty means all are eligible unless in excluded set). */
    val localMusicSelectedSongs = MutableStateFlow<Set<String>>(emptySet())
    val localMusicIndividualFiles: MutableStateFlow<Set<String>> get() = localMusicSelectedSongs

    /** Explicitly excluded local songs. */
    val localMusicExcludedSongs = MutableStateFlow<Set<String>>(emptySet())

    /** Explicitly excluded local device folders. */
    val localMusicExcludedFolders = MutableStateFlow<Set<String>>(emptySet())

    /** Explicitly removed local audio folders (by path or name). */
    val removedAudioFolders = MutableStateFlow<Set<String>>(emptySet())

    const val CURRENT_STORAGE_MIGRATION_VERSION = 1
    val storageMigrationVersion = MutableStateFlow(0)

    // ── WebDAV ────────────────────────────────────────────────────────────

    /**
     * Remote music library over WebDAV (e.g. Nextcloud's Music folder).
     *
     * The URL and username live in plain prefs like every other setting; the
     * password is mirrored out of [AuthStore] so it stays encrypted at rest
     * and out of backup exports — see [exportPrefs]. Empty URL means
     * unconfigured, and the library simply reads as empty.
     */
    val webdavUrl = MutableStateFlow("")
    val webdavUsername = MutableStateFlow("")
    val webdavPassword = MutableStateFlow("")

    // ── SMB ───────────────────────────────────────────────────────────────

    /**
     * Remote music library on an SMB file share (a NAS, a Windows box).
     *
     * Stored like the WebDAV settings: host, share, base folder and username
     * in plain prefs, the password mirrored out of [AuthStore] so it stays
     * encrypted at rest and out of backup exports. Empty host or share means
     * unconfigured, and the library simply reads as empty.
     */
    val smbHost = MutableStateFlow("")
    val smbShare = MutableStateFlow("")
    val smbBasePath = MutableStateFlow("")
    val smbUsername = MutableStateFlow("")
    val smbPassword = MutableStateFlow("")

    /**
     * Browse ids of the playlists pinned to the top of the Library tab, in the
     * order they were pinned.
     *
     * A [List] rather than a [Set]: pin order is part of what a pin means here —
     * the whole point is a small, hand-picked front row, and a set would leave
     * that order to hash iteration. Capped at [MAX_PINNED_PLAYLISTS] by
     * [togglePinnedPlaylist], the only way this is ever written.
     */
    val pinnedPlaylists = MutableStateFlow<List<String>>(emptyList())

    /** How many playlists [pinnedPlaylists] can hold at once. */
    const val MAX_PINNED_PLAYLISTS = 5

    // ── Scrobbling ──────────────────────────────────────────────────────

    /** One release gate shared by the settings UI and the playback service. */
    val scrobblingAvailable = true

    val listenBrainzEnabled = MutableStateFlow(false)
    val listenBrainzToken = MutableStateFlow("")
    val listenBrainzPrimaryArtistOnly = MutableStateFlow(false)
    val spotifySpdcToken = MutableStateFlow("")

    // ── Discord Rich Presence ───────────────────────────────────────────

    /**
     * The connected Discord account's token, mirrored out of [AuthStore] so
     * [PlaybackService][com.music.bitchord.playback.PlaybackService] can pick
     * up a login without polling for one. Empty means not connected.
     *
     * Only the mirror is here — the persisted copy is encrypted, because unlike
     * a scrobbler key this one is the account itself.
     */
    val discordToken = MutableStateFlow("")

    /**
     * Who the token belongs to, cached at login. Kept so the settings screen
     * can show the account without a round trip every time it opens, and can
     * still show it offline.
     */
    val discordUsername = MutableStateFlow("")
    val discordName = MutableStateFlow("")
    val discordAvatar = MutableStateFlow("")

    val discordRpcEnabled = MutableStateFlow(true)

    /** Put the track title on the bold profile line, in place of the artist. */
    val discordUseDetails = MutableStateFlow(false)

    /** Show measured Hi-Res, Lossless, or Dolby specs on the presence card. */
    val discordShowAudioQuality = MutableStateFlow(true)

    /** Reveals the presence-shape controls: status, activity type/name, buttons. */
    val discordAdvancedMode = MutableStateFlow(false)

    val discordStatus = MutableStateFlow("online")
    val discordActivityType = MutableStateFlow("listening")

    /** Overrides the "Listening to ___" line; empty means the app's own name. */
    val discordActivityName = MutableStateFlow("")

    val discordButton1Text = MutableStateFlow("")
    val discordButton1Visible = MutableStateFlow(true)
    val discordButton2Text = MutableStateFlow("")
    val discordButton2Visible = MutableStateFlow(true)

    /** The notice about what connecting an account actually does has been read. */
    val discordInfoDismissed = MutableStateFlow(false)

    /** Published by PlaybackService so the UI can open the system equalizer. */
    val audioSessionId = MutableStateFlow(0)

    /**
     * True only while a Automix transition that is actually *mixing* is
     * audible — one that beat-matched, cued the incoming track into its
     * arrangement, or rode a filter.
     *
     * Deliberately not "a crossfade is running". The fallback case, where
     * neither track was analysed in time and the incoming one starts from 0:00
     * under a plain equal-power fade, is exactly what this must stay dark for:
     * the whole point is that seeing it means the analysis landed and did
     * something a plain crossfade could not.
     */
    val smartMixInProgress = MutableStateFlow(false)

    /**
     * The Automix blend in flight — its progress and the beat it runs on — or
     * null between blends. Published by the crossfade controller every fade
     * tick; read it in draw, not in composition.
     */
    val smartMixBlend = MutableStateFlow<MixBlend?>(null)

    /**
     * True while a version switch is fetching and analysing the other cut
     * before playback actually moves. Drains into the loading bar drawn along
     * the scrubber itself — `ThinSlider.loading` — so the wait reads as work
     * in progress rather than as a player frozen on a version that is about to
     * change, and lights the toggle button's spinner through the half of the
     * switch that has nothing else showing.
     */
    val versionAlignmentInProgress = MutableStateFlow(false)

    /**
     * How much of the *upcoming* transition has been analysed, for stats for
     * nerds. Published by the crossfade controller, which is the only thing
     * that knows which two tracks the next transition is between.
     */
    val smartAnalysis = MutableStateFlow(SmartAnalysis())

    /**
     * Where on the *playing* track the next transition is planned to happen, as
     * fractions of its duration, or null when there is nothing worth drawing.
     *
     * Only published once both tracks are measured. Before that the planner is
     * still working from a fallback window that moves as evidence arrives, and
     * a marker that slides around the bar would be worse than no marker.
     */
    val smartTransitionWindow = MutableStateFlow<TransitionWindow?>(null)

    /**
     * A temporary cap on [effectiveAudioQuality], for as long as something other
     * than this phone's own speaker is playing — the UMtify watch app, whose
     * audio goes over a Bluetooth link that cannot keep up with lossless. Never
     * persisted, never shown: the listener's own settings are untouched, and
     * apply again the moment the phone takes the music back.
     */
    val streamCeilingOverride = MutableStateFlow<AudioQuality?>(null)

    /**
     * The ceiling that applies to a stream started right now.
     *
     * Metered decides, not the transport: a metered connection
     * reads the mobile tier even over Wi-Fi (hotspot, VPN over
     * cellular, a metered default network behind an unvalidated
     * Wi-Fi association), because the tier exists to protect the
     * data cap. [losslessGateClosedReason] says so in those
     * words whenever this closes the lossless gate.
     */
    val effectiveAudioQuality: AudioQuality
        get() {
            val chosen = if (meteredConnection.value == true) {
                audioQualityCellular.value
            } else {
                audioQualityWifi.value
            }
            val cap = streamCeilingOverride.value ?: return chosen
            return if (chosen.ordinal > cap.ordinal) cap else chosen
        }

    /**
     * Why lossless may not run on the connection in hand, as one
     * exact Audio Pipeline line — null when the gate is open.
     * Assembled here, where every input lives, so every caller
     * (resolver trigger, upgrade sampler, picker re-arm) surfaces
     * the same reason instead of a silent "High quality". See
     * [com.music.bitchord.data.sources.LosslessPolicy.losslessGateClosedReason].
     */
    fun losslessGateClosedReason(): String? =
        com.music.bitchord.data.sources.LosslessPolicy.losslessGateClosedReason(
            metered = meteredConnection.value,
            wifiTier = audioQualityWifi.value,
            cellularTier = audioQualityCellular.value,
            effectiveTier = effectiveAudioQuality,
            losslessStreamingEnabled = enableLosslessStreaming.value,
            manualOfflineMode = isManualOfflineMode.value,
            internetValidated = internetAvailable.value,
        )

    /**
     * Whether a download may start on the connection in hand.
     *
     * A null [meteredConnection] means there is no active network, and that is
     * deliberately allowed through: a download with nothing to download over
     * fails on the network and says so, which is true, where refusing it here
     * would blame a Wi-Fi setting for an outage.
     */
    val downloadsAllowedNow: Boolean
        get() = !wifiOnlyDownloads.value || meteredConnection.value != true

    /**
     * [authStore] is the application's own, passed in rather than opened again:
     * each open of the encrypted store is a keystore round trip, and a second
     * one here was a measurable slice of cold start.
     */
    fun init(context: Context, authStore: AuthStore) {
        val legacy = context.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE)
        val newPrefs = context.getSharedPreferences("umtify_settings", Context.MODE_PRIVATE)
        if (newPrefs.all.isEmpty() && legacy.all.isNotEmpty()) {
            val editor = newPrefs.edit()
            legacy.all.forEach { (k, v) ->
                when (v) {
                    is Boolean -> editor.putBoolean(k, v)
                    is Int -> editor.putInt(k, v)
                    is Long -> editor.putLong(k, v)
                    is Float -> editor.putFloat(k, v)
                    is String -> editor.putString(k, v)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") editor.putStringSet(k, v as Set<String>)
                }
            }
            editor.apply()
        }
        prefs = newPrefs
        this.authStore = authStore
        lowRamDevice = context.isLowRamDevice()
        blurConstrainedDevice = context.isBlurConstrainedDevice()
        isLowRamDevice.value = lowRamDevice
        // Async inside: the playlists JSON parse runs off this (main)
        // thread and publishes through its flow when it lands.
        com.music.bitchord.data.spotify.LocalPlaylistStore.init(context)
        com.music.bitchord.data.OfflineStarStore.init(context)
        readAll()
        scheduleDeferredSettings()
        watchConnection(context)
        watchPowerSaver(context)
    }

    /**
     * Re-reads every setting off disk.
     *
     * The one caller is an import ([Backup][com.music.bitchord.data.stats.Backup]),
     * which writes the whole preference file underneath these flows. Nothing
     * else in the app changes a preference without going through the setter
     * beside it, so nothing else has a reason to ask.
     *
     * Deliberately not re-registering the network callback: that watches the
     * device, not the preferences, and a second one would have both firing.
     */
    fun reload() {
        if (!this::prefs.isInitialized) return
        ensureDeferredSettingsLoaded()
        readAll()
        readDeferredSettings()
    }

    private val deferredSettingsDone = java.util.concurrent.CountDownLatch(1)
    @Volatile
    private var deferredSettingsStarted = false

    /**
     * PEQ profile/presets + saved playlists JSON parses, off the main
     * thread: first frame needs theme/quality/cookie, not these.
     * Mutators await [ensureDeferredSettingsLoaded] first so an early
     * toggle cannot overwrite stored values with flow defaults
     * (same pattern as LocalPlaylistStore.awaitLoaded).
     */
    private fun readDeferredSettings() {
        val storedPeq = prefs.getString(KEY_EQ_PEQ_PROFILE, null)
            ?.let { PeqProfileCodec.parseJson(it).profile }
        if (storedPeq != null) {
            peqBands.value = ensurePeqBandIds(storedPeq.bands)
            peqProfileName.value = storedPeq.name
        }
        savedPeqPresets.value = prefs.getString(KEY_EQ_PEQ_PRESETS, null)
            ?.let { PeqProfileCodec.parseProfilesJson(it) }
            ?: emptyList()
        savedPlaylists.value = runCatching {
            val raw = prefs.getString(KEY_SAVED_PLAYLISTS, null).orEmpty()
            if (raw.isBlank()) {
                emptyList()
            } else {
                val arr = org.json.JSONArray(raw)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val id = obj.optString("id")
                        if (id.isNotBlank()) {
                            add(
                                SavedPlaylistEntry(
                                    id = id,
                                    title = obj.optString("title"),
                                    subtitle = obj.optString("subtitle"),
                                    thumbnailUrl = obj.optString("thumbnailUrl").takeIf { it.isNotBlank() },
                                    trackCount = obj.optInt("trackCount", 0),
                                ),
                            )
                        }
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun scheduleDeferredSettings() {
        if (deferredSettingsStarted) return
        deferredSettingsStarted = true
        kotlin.concurrent.thread(
            name = "startup-deferred-settings",
            priority = Thread.NORM_PRIORITY - 1,
        ) {
            try {
                readDeferredSettings()
            } finally {
                deferredSettingsDone.countDown()
            }
        }
    }

    fun ensureDeferredSettingsLoaded() {
        if (deferredSettingsStarted) {
            runCatching { deferredSettingsDone.await() }
        }
    }

    private fun readAll() {
        migrateSingleQuality()
        audioQualityWifi.value = readQuality(KEY_QUALITY_WIFI)
        audioQualityCellular.value = readQuality(KEY_QUALITY_CELLULAR)
        upgradeLengthSlackSeconds.value = prefs.getInt(
            KEY_UPGRADE_LENGTH_SLACK_SECONDS,
            DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS,
        ).coerceIn(MIN_UPGRADE_LENGTH_SLACK_SECONDS, MAX_UPGRADE_LENGTH_SLACK_SECONDS)
        streamSearchTimeoutSeconds.value = prefs.getInt(
            KEY_STREAM_SEARCH_TIMEOUT_SECONDS,
            DEFAULT_STREAM_SEARCH_TIMEOUT_SECONDS,
        ).coerceIn(MIN_STREAM_SEARCH_TIMEOUT_SECONDS, MAX_STREAM_SEARCH_TIMEOUT_SECONDS)
        migrateDownloadQuality()
        downloadQuality.value = readDownloadQuality()
        enableLosslessStreaming.value = prefs.getBoolean(KEY_ENABLE_LOSSLESS_STREAMING, true)
        losslessQualityTier.value = prefs.getString(KEY_LOSSLESS_QUALITY_TIER, "HI_RES_LOSSLESS") ?: "HI_RES_LOSSLESS"
        customLosslessEndpoint.value = prefs.getString(KEY_CUSTOM_LOSSLESS_ENDPOINT, "") ?: ""
        wifiOnlyDownloads.value = prefs.getBoolean(KEY_WIFI_ONLY_DOWNLOADS, true)
        youtubePremiumAudio.value = prefs.getBoolean(KEY_YOUTUBE_PREMIUM_AUDIO, false)
        youtubePremiumEvidence.value = prefs.getBoolean(KEY_YOUTUBE_PREMIUM_EVIDENCE, false)
        crossfadeSeconds.value = prefs.getInt(KEY_CROSSFADE, 0)
        smartFadeEnabled.value = prefs.getBoolean(KEY_SMART_FADE, false)
        automixPerformanceMode.value = runCatching {
            AutomixPerformanceMode.valueOf(
                prefs.getString(KEY_AUTOMIX_PERFORMANCE_MODE, null) ?: AutomixPerformanceMode.BALANCED.name,
            )
        }.getOrDefault(AutomixPerformanceMode.BALANCED)
        skipSilence.value = prefs.getBoolean(KEY_SKIP_SILENCE, false)
        outputPcmMode.value = runCatching {
            OutputPcmMode.valueOf(
                prefs.getString(KEY_OUTPUT_PCM_MODE, OutputPcmMode.FLOAT_32.name)
                    ?: OutputPcmMode.FLOAT_32.name,
            )
        }.getOrDefault(OutputPcmMode.FLOAT_32)
        preferUsbDac.value = prefs.getBoolean(KEY_PREFER_USB_DAC, true)
        bitPerfectMode.value = prefs.getBoolean(KEY_BIT_PERFECT_MODE, false)
        if (bitPerfectMode.value) {
            // Snapshot the stored DSP choices NOW, before the Clarity
            // default migration and the Clarity exclusion below rewrite
            // them in prefs. Taken where the Bit-Perfect block further
            // down used to take it, the snapshot captured the already-
            // normalised values, so a stored EQ/Spatial/Loudness choice
            // that merely coexisted with Clarity (legacy prefs, a backup
            // import) was lost for good instead of restored when
            // Bit-Perfect is switched off. Read from prefs directly:
            // several of these flows have not been loaded yet.
            snapshotDspSettingsFromPrefsIfAbsent()
        }
        disableDspOnPhoneSpeaker.value = prefs.getBoolean(KEY_DISABLE_DSP_ON_PHONE_SPEAKER, true)
        loudnessNormalization.value = prefs.getBoolean(KEY_LOUDNESS_NORMALIZATION, false)
        loudnessOffOnSpeaker.value = prefs.getBoolean(KEY_LOUDNESS_OFF_ON_SPEAKER, true)
        dolbyAtmos.value = prefs.getBoolean(KEY_DOLBY_ATMOS, true)
        spatialAudio.value = prefs.getBoolean(KEY_SPATIAL_AUDIO, false)
        if (!prefs.getBoolean("studio_master_clarity_default_v1_applied", false)) {
            prefs.edit()
                .putBoolean("studio_master_clarity_default_v1_applied", true)
                .putBoolean(KEY_STUDIO_MASTER_CLARITY, true)
                .putBoolean(KEY_DOLBY_ATMOS, false)
                .putBoolean(KEY_SPATIAL_AUDIO, false)
                .putBoolean(KEY_LOUDNESS_NORMALIZATION, false)
                .putBoolean(KEY_SKIP_SILENCE, false)
                .putBoolean(KEY_EQ_ENABLED, false)
                .apply()
        }
        studioMasterClarity.value = prefs.getBoolean(KEY_STUDIO_MASTER_CLARITY, true)
        com.music.bitchord.playback.audio.StudioMasterClarityController.enabled = studioMasterClarity.value
        if (studioMasterClarity.value) {
            // Clarity is exclusive with these processors. Persist the
            // exclusion: forcing the flows off in memory only meant the
            // switches silently flipped back on the next restart (and the
            // stored values disagreed with what was playing).
            dolbyAtmos.value = false
            spatialAudio.value = false
            surround3d.value = false
            loudnessNormalization.value = false
            skipSilence.value = false
            equalizerEnabled.value = false
            prefs.edit()
                .putBoolean(KEY_DOLBY_ATMOS, false)
                .putBoolean(KEY_SPATIAL_AUDIO, false)
                .putBoolean(KEY_SURROUND_3D, false)
                .putBoolean(KEY_LOUDNESS_NORMALIZATION, false)
                .putBoolean(KEY_SKIP_SILENCE, false)
                .putBoolean(KEY_EQ_ENABLED, false)
                .apply()
        }
        // Loaded after the Clarity exclusion above: never revive either
        // of them there. The EQ load was unguarded, so it relied on the
        // exclusion's apply() having already landed in the in-memory
        // prefs map; guard it explicitly like Surround, so Clarity and
        // EQ can never both come up enabled from stored values.
        surround3d.value = !studioMasterClarity.value &&
            prefs.getBoolean(KEY_SURROUND_3D, false)
        surround3dStrength.value = prefs.getInt(KEY_SURROUND_3D_STRENGTH, 600).coerceIn(0, 1000)
        surround3dSpeedSeconds.value =
            prefs.getInt(KEY_SURROUND_3D_SPEED_SECONDS, 12).coerceIn(6, 20)
        // Mode and centre anchor load unguarded: they are voicing, not
        // enablement, so Clarity/Atmos/Bit-Perfect forcing the effect
        // off must not erase how the listener had it voiced.
        surround3dMode.value = runCatching {
            Surround3dMode.valueOf(
                prefs.getString(KEY_SURROUND_3D_MODE, null) ?: Surround3dMode.STUDIO.name,
            )
        }.getOrDefault(Surround3dMode.STUDIO)
        surround3dCenterAnchor.value =
            prefs.getBoolean(KEY_SURROUND_3D_CENTER_ANCHOR, true)
        equalizerEnabled.value = !studioMasterClarity.value &&
            prefs.getBoolean(KEY_EQ_ENABLED, false)
        equalizerMode.value = runCatching {
            EqualizerMode.valueOf(prefs.getString(KEY_EQ_MODE, null) ?: EqualizerMode.DYNAMIC.name)
        }.getOrDefault(EqualizerMode.DYNAMIC)
        equalizerToneX.value = prefs.getInt(KEY_EQ_TONE_X, 0).coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
        equalizerToneY.value = prefs.getInt(KEY_EQ_TONE_Y, 0).coerceIn(-EqLayout.TONE_STEPS, EqLayout.TONE_STEPS)
        equalizerFocused.value = prefs.getBoolean(KEY_EQ_FOCUSED, false)
        // coerceIn passes NaN straight through (every comparison with it is
        // false), so a corrupt/imported NaN would poison the DSP chain.
        equalizerBalance.value = sanitizeEqValue(prefs.getFloat(KEY_EQ_BALANCE, 0f), -1f, 1f)
        // Per-mode preamp: the active mode's own key wins. A pre-split
        // install/backup only has the legacy shared key; that value is
        // adopted by the mode that was active when it was stored (the
        // mode just loaded above) and the other modes start at 0, so an
        // imported PEQ preamp no longer leaks into a flat Manual curve.
        equalizerPreampDb.value = readPreampDb(equalizerMode.value)
        if (!prefs.contains(preampKeyFor(equalizerMode.value))) {
            // Pin the migrated legacy value to this mode now, so leaving
            // and returning to the tab reads it back instead of 0.
            prefs.edit()
                .putFloat(preampKeyFor(equalizerMode.value), equalizerPreampDb.value)
                .apply()
        }
        equalizerBands.value = readEqualizerBands()
        equalizerPreset.value = EqualizerPreset.matching(equalizerBands.value)
        savedEqualizerPreset.value = readSavedEqualizerPreset()
        peqProfileDirty.value = prefs.getBoolean(KEY_EQ_PEQ_DIRTY, false)
        peqAutoMakeup.value = prefs.getBoolean(KEY_EQ_PEQ_AUTO_MAKEUP, true)
        if (bitPerfectMode.value) {
            // The snapshot is normally already taken at the top of the
            // DSP load, before Clarity normalisation rewrites the stored
            // values (see snapshotDspSettingsFromPrefsIfAbsent); this is
            // only a fallback. Never overwrite an existing snapshot,
            // which holds the pre-Bit-Perfect values across restarts.
            if (!prefs.getBoolean(KEY_BP_SNAPSHOT_PRESENT, false)) {
                snapshotDspSettings()
            }
            forceDspOffForBitPerfect()
            prefs.edit()
                .putBoolean(KEY_EQ_ENABLED, false)
                .putBoolean(KEY_STUDIO_MASTER_CLARITY, false)
                .putBoolean(KEY_SPATIAL_AUDIO, false)
                .putBoolean(KEY_SURROUND_3D, false)
                .putBoolean(KEY_DOLBY_ATMOS, false)
                .putBoolean(KEY_LOUDNESS_NORMALIZATION, false)
                .putBoolean(KEY_SKIP_SILENCE, false)
                .putInt(KEY_CROSSFADE, 0)
                .putBoolean(KEY_SMART_FADE, false)
                .apply()
        } else if (dolbyAtmos.value && (spatialAudio.value || surround3d.value)) {
            spatialAudio.value = false
            surround3d.value = false
            prefs.edit()
                .putBoolean(KEY_SPATIAL_AUDIO, false)
                .putBoolean(KEY_SURROUND_3D, false)
                .apply()
        }
        // Spatial Audio (widening) and 3D Surround (Float32 DSP) are
        // independent toggles with separate switches; load each as stored.
        // Both on is a valid state: surround wins in the processor enable
        // condition, so there is no double width.
        playbackSpeed.value = sanitizePlaybackSpeed(prefs.getFloat(KEY_SPEED, 1.0f))
        // Dark-only: purge the orphaned light-theme opt-in from older installs.
        if (prefs.contains("allow_light_theme")) {
            prefs.edit().remove("allow_light_theme").apply()
        }
        showTimeOfDayMixes.value = prefs.getBoolean(KEY_SHOW_TIME_OF_DAY_MIXES, true)
        // Listening-history counting is automatic; purge the orphaned
        // pause opt-in so a previously paused install counts again.
        if (prefs.contains("listening_counting_paused")) {
            prefs.edit().remove("listening_counting_paused").apply()
        }
        likedPlaylistIds.value = prefs.getStringSet(KEY_LIKED_PLAYLIST_IDS, emptySet())?.toSet() ?: emptySet()
        // A legacy "LIGHT"/"SYSTEM" value throws here and resolves to DARK.
        themeMode.value = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME, null) ?: "DARK")
        }.getOrDefault(ThemeMode.DARK)
        amoledBlack.value = prefs.getBoolean(KEY_AMOLED_BLACK, true)
        val savedDynamicVariant = prefs.getString(KEY_DYNAMIC_THEME_VARIANT, null)
        dynamicThemeVariant.value = if (savedDynamicVariant.isNullOrBlank()) {
            "EMERALD_GLASS"
        } else {
            savedDynamicVariant
        }
        customDynamicColors.value = readCustomDynamicColors()
        replayGlassTheme.value = prefs.getString(KEY_REPLAY_GLASS_THEME, "AUTO") ?: "AUTO"
        autoplay.value = prefs.getBoolean(KEY_AUTOPLAY, true)
        shuffleEnabled.value = prefs.getBoolean(KEY_SHUFFLE_ENABLED, false)
        repeatMode.value = prefs.getInt(KEY_REPEAT_MODE, Player.REPEAT_MODE_OFF)
        showNerdStats.value = prefs.getBoolean(KEY_NERD_STATS, true)
        customFont.value = prefs.getString(KEY_CUSTOM_FONT, null)
        reduceAnimation.value = prefs.getBoolean(KEY_REDUCE_ANIMATION, lowRamDevice)
        onboardingComplete.value = prefs.getBoolean(KEY_ONBOARDING_COMPLETE, false)
        highPerformanceMode.value = prefs.getBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        performanceRefreshRate.value = normalizePerformanceRefreshRate(
            prefs.getInt(KEY_PERFORMANCE_REFRESH_RATE, DEFAULT_PERFORMANCE_REFRESH_RATE),
        )
        stopOnTaskRemoved.value = prefs.getBoolean(KEY_STOP_ON_TASK_REMOVED, false)
        hideVolumeBar.value = prefs.getBoolean(KEY_HIDE_VOLUME_BAR, false)
        showPlayerBottomToolbar.value = prefs.getBoolean(KEY_SHOW_PLAYER_BOTTOM_TOOLBAR, true)
        showQueueButton.value = prefs.getBoolean(KEY_SHOW_QUEUE_BUTTON, true)
        showSleepTimerButton.value = prefs.getBoolean(KEY_SHOW_SLEEP_TIMER_BUTTON, true)
        showShuffleButton.value = prefs.getBoolean(KEY_SHOW_SHUFFLE_BUTTON, true)
        showLyricsButton.value = prefs.getBoolean(KEY_SHOW_LYRICS_BUTTON, true)
        showRepeatButton.value = prefs.getBoolean(KEY_SHOW_REPEAT_BUTTON, true)
        showMoreButton.value = prefs.getBoolean(KEY_SHOW_MORE_BUTTON, true)
        showEqualizerButton.value = prefs.getBoolean(KEY_SHOW_EQUALIZER_BUTTON, true)
        hideStatusBarInPlayer.value = prefs.getBoolean(KEY_HIDE_STATUS_BAR_IN_PLAYER, false)
        hideSongStatus.value = prefs.getBoolean(KEY_HIDE_SONG_STATUS, false)
        showQueueHistory.value = prefs.getBoolean(KEY_SHOW_QUEUE_HISTORY, false)
        swipeToPlayNext.value = prefs.getBoolean(KEY_SWIPE_TO_PLAY_NEXT, true)
        dontRepeatSuggestions.value = prefs.getBoolean(KEY_DONT_REPEAT_SUGGESTIONS, false)
        preferMusicOnly.value = prefs.getBoolean(KEY_PREFER_MUSIC_ONLY, false)
        smartVersionAlignment.value = prefs.getBoolean(KEY_SMART_VERSION_ALIGNMENT, true)
        reduceDynamicBlur.value = prefs.getBoolean(KEY_REDUCE_BLUR, blurConstrainedDevice)
        liquidGlass.value = prefs.getBoolean(KEY_LIQUID_GLASS, true)
        fontScale.value = prefs.getFloat(KEY_FONT_SCALE, 1f).coerceIn(MIN_INTERFACE_SCALE, MAX_INTERFACE_SCALE)
        displayScale.value = prefs.getFloat(KEY_DISPLAY_SCALE, 0.90f).coerceIn(MIN_INTERFACE_SCALE, MAX_INTERFACE_SCALE)
        lyricsBlur.value = prefs.getBoolean(KEY_LYRICS_BLUR, true)
        colorSyncedFloatingLyrics.value = prefs.getBoolean(KEY_COLOR_SYNCED_FLOATING_LYRICS, true)
        lyricsOffsetMs.value = prefs.getInt(KEY_LYRICS_OFFSET_MS, 0)
            .coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        translationLanguage.value = prefs.getString(KEY_TRANSLATION_LANGUAGE, "").orEmpty()
        if (highPerformanceMode.value) {
            reduceAnimation.value = false
            reduceDynamicBlur.value = false
        }
        refreshEffectiveReduceDynamicBlur()
        animatedCanvas.value = prefs.getBoolean(KEY_ANIMATED_CANVAS, false)
        canvasOverCellular.value = prefs.getBoolean(KEY_CANVAS_OVER_CELLULAR, false)
        spotifyCanvasAutoHide.value = prefs.getBoolean(KEY_SPOTIFY_CANVAS_AUTO_HIDE, true)
        prioritizeSpotifyCanvas.value = prefs.getBoolean(KEY_PRIORITIZE_SPOTIFY_CANVAS, false)
        signatureApiEnabled.value = prefs.getBoolean(KEY_SIGNATURE_API_ENABLED, true)
        signatureApiUrl.value = normalizeSignatureApiUrl(prefs.getString(KEY_SIGNATURE_API_URL, "").orEmpty())
        enableYouTubeMusic.value = true
        enableInternetArchiveLossless.value = prefs.getBoolean(KEY_ENABLE_INTERNET_ARCHIVE_LOSSLESS, false)
        enableJamendoLossless.value = prefs.getBoolean(KEY_ENABLE_JAMENDO_LOSSLESS, false)
        jamendoClientId.value = prefs.getString(KEY_JAMENDO_CLIENT_ID, "") ?: ""
        fullBleedArtwork.value = prefs.getBoolean(KEY_FULL_BLEED_ARTWORK, false)
        rotatingBackground.value = prefs.getBoolean("rotating_background", false)
        beatSyncedFluidMotion.value = prefs.getBoolean("beat_synced_fluid_motion", false)
        // Deliberately no AudioBeatTelemetry write here: the tap is armed by
        // the visible player surface (foreground + playing), not by the
        // setting existing. Arming it at init ran the DSP tap from process
        // start, screen off, even if Now Playing was never opened.
        seekbarStyle.value = when (val saved = prefs.getString("seekbar_style", null)) {
            "MINIMAL_GLOW", "MINIMAL_CAPSULE" -> SeekbarStyle.LIQUID_CAPSULE
            "ZIGZAG_SPARK" -> SeekbarStyle.HEARTBEAT_MONITOR
            null -> SeekbarStyle.CLASSIC_WAVY
            else -> runCatching { SeekbarStyle.valueOf(saved) }.getOrDefault(SeekbarStyle.CLASSIC_WAVY)
        }
        playerInterfaceStyle.value = PlayerInterfaceStyle.fromName(prefs.getString(KEY_PLAYER_INTERFACE_STYLE, null))
        playerColorVariant.value = PlayerColorVariant.fromName(prefs.getString(KEY_PLAYER_COLOR_VARIANT, null))
        legacyMeshGradient.value = prefs.getBoolean(KEY_LEGACY_MESH_GRADIENT, true)
        lastPlayerScreen.value = runCatching {
            LastPlayerScreen.valueOf(
                prefs.getString(KEY_LAST_PLAYER_SCREEN, null) ?: LastPlayerScreen.MAIN.name,
            )
        }.getOrDefault(LastPlayerScreen.MAIN)
        syncedLyrics.value = prefs.getBoolean(KEY_SYNCED_LYRICS, true)
        lyricsSources.value = readLyricsSources()
        lyricsSourceOrder.value = readLyricsSourceOrder()
        exploreCardOrder.value = readExploreCardOrder()
        _homeCategoryAffinity.value = readHomeCategoryAffinity()
        prioritizeSyllableSync.value = prefs.getBoolean(KEY_PRIORITIZE_SYLLABLE_SYNC, false)
        paxSenixApiKey.value = prefs.getString(KEY_PAXSENIX_API_KEY, "").orEmpty()
        com.music.bitchord.data.lyrics.PaxSenix.setApiKey(paxSenixApiKey.value)
        audioCacheLimitBytes.value = clampCacheLimit(prefs.getLong(KEY_CACHE_LIMIT, DEFAULT_CACHE_LIMIT_BYTES))
        showCacheFolder.value = prefs.getBoolean(KEY_SHOW_CACHE_FOLDER, true)
        // offlineModeEnabled is the MANUAL switch only. Older builds merged
        // the auto (unvalidated-network) state into it and persisted the
        // merge, so a validation flap pruned the online queue like a manual
        // toggle and an auto-offline process death left the switch stuck on
        // at next launch. The manual key is the only truth; a stored merged
        // value that disagrees is stale auto state and is cleared, never
        // adopted. Network loss still shows Offline Home and gates data
        // through internetAvailable / isOffline.
        val manualOffline = prefs.getBoolean(KEY_MANUAL_OFFLINE_MODE, false)
        isManualOfflineMode.value = manualOffline
        offlineModeEnabled.value = manualOffline
        if (prefs.getBoolean(KEY_OFFLINE_MODE, false) != manualOffline) {
            prefs.edit().putBoolean(KEY_OFFLINE_MODE, manualOffline).apply()
        }
        customHomeCategoryOrder.value = prefs.getString(KEY_CUSTOM_HOME_CATEGORY_ORDER, "")
            ?.split(",")
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        listenBrainzEnabled.value = prefs.getBoolean(KEY_LISTENBRAINZ_ENABLED, false)
        listenBrainzToken.value = prefs.getString(KEY_LISTENBRAINZ_TOKEN, "").orEmpty()
        listenBrainzPrimaryArtistOnly.value = prefs.getBoolean(KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY, false)
        spotifySpdcToken.value = prefs.getString(KEY_SPOTIFY_SPDC_TOKEN, "").orEmpty()
        filterNonMusicAudio.value = prefs.getBoolean(KEY_FILTER_NON_MUSIC_AUDIO, true)
        localMusicSort.value = readLocalMusicSort(KEY_LOCAL_MUSIC_SORT)
        downloadedMusicSort.value = readLocalMusicSort(KEY_DOWNLOADED_MUSIC_SORT)
        localMusicViewType.value = readLibraryViewType(KEY_LOCAL_MUSIC_VIEW_TYPE)
        downloadedMusicViewType.value = readLibraryViewType(KEY_DOWNLOADED_MUSIC_VIEW_TYPE)
        homeRecentsViewType.value = readLibraryViewType(KEY_HOME_RECENTS_VIEW_TYPE)
        librarySort.value = prefs.getString(KEY_LIBRARY_SORT, null)
            ?.let { saved -> LibrarySort.entries.firstOrNull { it.name == saved } }
            ?: LibrarySort.DEFAULT
        detailSongSorts.value = readDetailSongSorts()
        localMusicFolderUri.value = prefs.getString(KEY_LOCAL_MUSIC_FOLDER_URI, "").orEmpty()
        localMusicFolders.value = prefs.getStringSet(KEY_LOCAL_MUSIC_FOLDERS, emptySet()).orEmpty()
        localMusicCustomFolders.value = prefs.getStringSet(KEY_LOCAL_MUSIC_CUSTOM_FOLDERS, emptySet()).orEmpty()
        scanAllAudioFolders.value = prefs.getBoolean(KEY_SCAN_ALL_AUDIO_FOLDERS, false)
        localMusicSelectedSongs.value = prefs.getStringSet(KEY_LOCAL_MUSIC_SELECTED_SONGS, emptySet()).orEmpty()
        localMusicExcludedSongs.value = prefs.getStringSet(KEY_LOCAL_MUSIC_EXCLUDED_SONGS, emptySet()).orEmpty()
        localMusicExcludedFolders.value = prefs.getStringSet(KEY_LOCAL_MUSIC_EXCLUDED_FOLDERS, emptySet()).orEmpty()
        removedAudioFolders.value = prefs.getStringSet(KEY_REMOVED_AUDIO_FOLDERS, emptySet()).orEmpty()
        storageMigrationVersion.value = prefs.getInt(KEY_STORAGE_MIGRATION_VERSION, 0)
        webdavUrl.value = prefs.getString(KEY_WEBDAV_URL, "").orEmpty()
        webdavUsername.value = prefs.getString(KEY_WEBDAV_USERNAME, "").orEmpty()
        webdavPassword.value = authStore.webdavPassword.orEmpty()
        smbHost.value = prefs.getString(KEY_SMB_HOST, "").orEmpty()
        smbShare.value = prefs.getString(KEY_SMB_SHARE, "").orEmpty()
        smbBasePath.value = prefs.getString(KEY_SMB_BASE_PATH, "").orEmpty()
        smbUsername.value = prefs.getString(KEY_SMB_USERNAME, "").orEmpty()
        smbPassword.value = authStore.smbPassword.orEmpty()
        com.music.bitchord.data.smb.SmbAuth.update(
            smbHost.value,
            smbShare.value,
            smbBasePath.value,
            smbUsername.value,
            smbPassword.value,
        )
        com.music.bitchord.data.webdav.WebDavAuth.update(
            webdavUrl.value,
            webdavUsername.value,
            webdavPassword.value,
        )
        pinnedPlaylists.value = readPinnedPlaylists()
        discordToken.value = authStore.discordToken.orEmpty()
        discordUsername.value = prefs.getString(KEY_DISCORD_USERNAME, "").orEmpty()
        discordName.value = prefs.getString(KEY_DISCORD_NAME, "").orEmpty()
        discordAvatar.value = prefs.getString(KEY_DISCORD_AVATAR, "").orEmpty()
        discordRpcEnabled.value = prefs.getBoolean(KEY_DISCORD_RPC_ENABLED, true)
        discordUseDetails.value = prefs.getBoolean(KEY_DISCORD_USE_DETAILS, false)
        discordShowAudioQuality.value = prefs.getBoolean(KEY_DISCORD_SHOW_AUDIO_QUALITY, true)
        discordAdvancedMode.value = prefs.getBoolean(KEY_DISCORD_ADVANCED_MODE, false)
        discordStatus.value = prefs.getString(KEY_DISCORD_STATUS, "online").orEmpty()
        discordActivityType.value = prefs.getString(KEY_DISCORD_ACTIVITY_TYPE, "listening").orEmpty()
        discordActivityName.value = prefs.getString(KEY_DISCORD_ACTIVITY_NAME, "").orEmpty()
        discordButton1Text.value = prefs.getString(KEY_DISCORD_BUTTON_1_TEXT, "").orEmpty()
        discordButton1Visible.value = prefs.getBoolean(KEY_DISCORD_BUTTON_1_VISIBLE, true)
        discordButton2Text.value = prefs.getString(KEY_DISCORD_BUTTON_2_TEXT, "").orEmpty()
        discordButton2Visible.value = prefs.getBoolean(KEY_DISCORD_BUTTON_2_VISIBLE, true)
        discordInfoDismissed.value = prefs.getBoolean(KEY_DISCORD_INFO_DISMISSED, false)
    }

    /**
     * True the first time this is called after [currentVersionCode] rises above
     * whatever was last recorded — i.e. once per update, on the first launch
     * after it installs. A fresh install has nothing to compare against, so
     * the very first call seeds the stored value from [currentVersionCode]
     * rather than reporting an update.
     *
     * UMtify ships sideloaded, so installing a new APK over the old one is the
     * only "update" there is — app data, this pref included, survives it
     * exactly like a Play Store
     * update. Call once per process start, before anything reads a cache that
     * an update should invalidate.
     */
    fun consumeVersionUpdate(currentVersionCode: Int): Boolean {
        // Seed on first sight: defaulting to currentVersionCode without
        // storing it meant a fresh install never recorded its version, so
        // the first real update also read as "same version" and the cache
        // wipe it gates never ran.
        if (!prefs.contains(KEY_LAST_VERSION_CODE)) {
            prefs.edit().putInt(KEY_LAST_VERSION_CODE, currentVersionCode).apply()
            return false
        }
        val last = prefs.getInt(KEY_LAST_VERSION_CODE, currentVersionCode)
        if (last != currentVersionCode) {
            prefs.edit().putInt(KEY_LAST_VERSION_CODE, currentVersionCode).apply()
        }
        return currentVersionCode > last
    }

    /**
     * A ceiling saved when there was only one applies to both connections.
     * Someone who picked Low to protect a data plan would not thank us for
     * quietly putting Wi-Fi *and* mobile back on High.
     */
    private fun migrateSingleQuality() {
        val legacy = prefs.getString(KEY_QUALITY_LEGACY, null) ?: return
        prefs.edit()
            .putString(KEY_QUALITY_WIFI, legacy)
            .putString(KEY_QUALITY_CELLULAR, legacy)
            .remove(KEY_QUALITY_LEGACY)
            .apply()
    }

    private fun readQuality(key: String): AudioQuality {
        val stored = prefs.getString(key, null) ?: return AudioQuality.LOSSLESS
        return runCatching { AudioQuality.valueOf(stored) }.getOrDefault(AudioQuality.LOSSLESS)
    }

    /**
     * Write down what the download path was already doing, before it starts
     * being asked instead.
     *
     * Download quality used to be derived rather than chosen: a lossless copy
     * was kept when `SourceResolver.requestForNow()` said Lossless, which meant
     * a download quietly turned on the lossless preference and off again with
     * it. Someone who switched that off on the Sources screen was getting AAC
     * downloads on purpose, and defaulting them to Lossless now would answer a
     * question they had already answered — with thirty-five megabytes a track.
     *
     * The ceilings are deliberately *not* consulted. They were only in that
     * derivation because there was nowhere else to say "not on mobile data",
     * and [wifiOnlyDownloads] is now where that is said.
     */
    private fun migrateDownloadQuality() {
        if (prefs.contains(KEY_QUALITY_DOWNLOAD)) return
        // Was derived from the old `losslessAudio` switch, which defaulted to
        // on; LOSSLESS is what that produced for all but the few installs that
        // had turned it off, and is the default a fresh install gets anyway.
        prefs.edit().putString(KEY_QUALITY_DOWNLOAD, DownloadQuality.LOSSLESS.name).apply()
    }

    private fun readDownloadQuality(): DownloadQuality {
        val stored = prefs.getString(KEY_QUALITY_DOWNLOAD, null) ?: return DownloadQuality.LOSSLESS
        return runCatching { DownloadQuality.valueOf(stored) }.getOrDefault(DownloadQuality.LOSSLESS)
    }

    /**
     * Track the active network so [effectiveAudioQuality] can answer without
     * touching ConnectivityManager. Stream resolution happens off the main
     * thread mid-playback; a callback keeps that lookup off the hot path and
     * lets the settings page show which ceiling is currently in force.
     *
     * The same callback publishes [internetAvailable]. It reads the
     * capabilities the framework just handed it where it has them —
     * `onCapabilitiesChanged` is precisely the "this network turned out to be
     * validated" event — and re-queries the active network otherwise, because
     * after an `onLost` the answer is whichever network replaced the one that
     * went, which is not the one the callback names.
     */
    private fun watchConnection(context: Context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        var lastBenchmarkedConnection: Pair<Boolean, Boolean?>? = null
        val refresh: (NetworkCapabilities?) -> Unit = { capabilities ->
            val caps = capabilities
                ?: runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }.getOrNull()
            val available = caps != null &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

            internetAvailable.value = available
            applyAutoNetworkOfflineState(available)

            val isMetered = runCatching {
                if (manager.activeNetwork == null) null else manager.isActiveNetworkMetered
            }.getOrNull()
            meteredConnection.value = isMetered

            val currentKey = available to isMetered
            if (available && currentKey != lastBenchmarkedConnection) {
                lastBenchmarkedConnection = currentKey
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    com.music.bitchord.data.LosslessAudioProvider.benchmarkTopServers("network-change")
                }
            } else if (!available) {
                lastBenchmarkedConnection = currentKey
            }
        }
        refresh(null)
        runCatching {
            manager.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = refresh(null)
                    override fun onLost(network: Network) {
                        internetAvailable.value = false
                        applyAutoNetworkOfflineState(false)
                        refresh(null)
                    }
                    override fun onUnavailable() {
                        internetAvailable.value = false
                        applyAutoNetworkOfflineState(false)
                        refresh(null)
                    }
                    override fun onCapabilitiesChanged(
                        network: Network,
                        capabilities: NetworkCapabilities,
                    ) = refresh(capabilities)
                },
            )
        }
    }

    fun setAutoplay(value: Boolean) {
        autoplay.value = value
        prefs.edit().putBoolean(KEY_AUTOPLAY, value).apply()
    }

    fun setShuffleEnabled(value: Boolean) {
        shuffleEnabled.value = value
        prefs.edit().putBoolean(KEY_SHUFFLE_ENABLED, value).apply()
    }

    fun setRepeatMode(value: Int) {
        repeatMode.value = value
        prefs.edit().putInt(KEY_REPEAT_MODE, value).apply()
    }

    fun setAudioQualityWifi(value: AudioQuality) {
        audioQualityWifi.value = value
        prefs.edit().putString(KEY_QUALITY_WIFI, value.name).apply()
    }

    fun setAudioQualityCellular(value: AudioQuality) {
        audioQualityCellular.value = value
        prefs.edit().putString(KEY_QUALITY_CELLULAR, value.name).apply()
    }

    fun setUpgradeLengthSlackSeconds(value: Int) {
        val normalized = value.coerceIn(
            MIN_UPGRADE_LENGTH_SLACK_SECONDS,
            MAX_UPGRADE_LENGTH_SLACK_SECONDS,
        )
        upgradeLengthSlackSeconds.value = normalized
        prefs.edit().putInt(KEY_UPGRADE_LENGTH_SLACK_SECONDS, normalized).apply()
    }

    fun setStreamSearchTimeoutSeconds(value: Int) {
        val normalized = value.coerceIn(
            MIN_STREAM_SEARCH_TIMEOUT_SECONDS,
            MAX_STREAM_SEARCH_TIMEOUT_SECONDS,
        )
        streamSearchTimeoutSeconds.value = normalized
        prefs.edit().putInt(KEY_STREAM_SEARCH_TIMEOUT_SECONDS, normalized).apply()
    }

    fun setDownloadQuality(value: DownloadQuality) {
        downloadQuality.value = value
        prefs.edit().putString(KEY_QUALITY_DOWNLOAD, value.name).apply()
    }

    fun setWifiOnlyDownloads(value: Boolean) {
        wifiOnlyDownloads.value = value
        prefs.edit().putBoolean(KEY_WIFI_ONLY_DOWNLOADS, value).apply()
    }

    fun setYoutubePremiumAudio(value: Boolean) {
        youtubePremiumAudio.value = value
        prefs.edit().putBoolean(KEY_YOUTUBE_PREMIUM_AUDIO, value).apply()
    }

    /** A Premium rung was seen for this account; remember it. Called off the UI thread. */
    fun noteYoutubePremiumEvidence() {
        if (youtubePremiumEvidence.value || !this::prefs.isInitialized) return
        youtubePremiumEvidence.value = true
        prefs.edit().putBoolean(KEY_YOUTUBE_PREMIUM_EVIDENCE, true).apply()
    }

    /** The account changed; its Premium evidence does not carry over. */
    fun clearYoutubePremiumEvidence() {
        if (!youtubePremiumEvidence.value && !this::prefs.isInitialized) return
        youtubePremiumEvidence.value = false
        if (this::prefs.isInitialized) {
            prefs.edit().putBoolean(KEY_YOUTUBE_PREMIUM_EVIDENCE, false).apply()
        }
    }

    fun setCrossfadeSeconds(value: Int) {
        val normalized = value.coerceAtLeast(0)
        if (normalized > 0) {
            disableBitPerfectForProcessing()
            smartFadeEnabled.value = false
        }
        crossfadeSeconds.value = normalized
        prefs.edit()
            .putInt(KEY_CROSSFADE, normalized)
            .putBoolean(KEY_SMART_FADE, smartFadeEnabled.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
    }

    fun setSmartFadeEnabled(value: Boolean) {
        if (value) {
            disableBitPerfectForProcessing()
            crossfadeSeconds.value = 0
        }
        smartFadeEnabled.value = value
        prefs.edit()
            .putBoolean(KEY_SMART_FADE, value)
            .putInt(KEY_CROSSFADE, crossfadeSeconds.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
    }

    fun setAutomixPerformanceMode(value: AutomixPerformanceMode) {
        automixPerformanceMode.value = value
        prefs.edit().putString(KEY_AUTOMIX_PERFORMANCE_MODE, value.name).apply()
    }

    fun setSkipSilence(value: Boolean) {
        if (value) {
            disableBitPerfectForProcessing()
            disableClarityForProcessing()
        }
        skipSilence.value = value
        prefs.edit()
            .putBoolean(KEY_SKIP_SILENCE, value)
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
    }

    private fun disableBitPerfectForProcessing() {
        if (!bitPerfectMode.value) return
        bitPerfectMode.value = false
        // Restore the pre-Bit-Perfect DSP choices first; the setter that
        // triggered this then applies the listener's explicit change on top.
        restoreDspSnapshot()
        prefs.edit().putBoolean(KEY_BIT_PERFECT_MODE, false).apply()
    }

    /**
     * Turns Clarity off because the listener just enabled a processor it is
     * exclusive with. The exclusion is symmetric and persisted: enabling
     * Clarity turns those processors off, and enabling any of them turns
     * Clarity off — neither direction is a silent in-memory override that
     * a restart undoes.
     */
    private fun disableClarityForProcessing() {
        if (!studioMasterClarity.value) return
        studioMasterClarity.value = false
        com.music.bitchord.playback.audio.StudioMasterClarityController.enabled = false
    }

    /**
     * Load-time counterpart of [snapshotDspSettings]: saves the DSP
     * choices exactly as stored, before the Clarity default migration
     * and Clarity exclusion in [readAll] normalise them away, so
     * Bit-Perfect can restore what was actually stored. Defaults match
     * the ones [readAll] loads each value with. A snapshot that already
     * exists holds the pre-Bit-Perfect values across process restarts
     * and is never overwritten.
     */
    private fun snapshotDspSettingsFromPrefsIfAbsent() {
        if (prefs.getBoolean(KEY_BP_SNAPSHOT_PRESENT, false)) return
        prefs.edit()
            .putBoolean(KEY_BP_SNAPSHOT_PRESENT, true)
            .putBoolean(KEY_BP_SNAPSHOT_EQ, prefs.getBoolean(KEY_EQ_ENABLED, false))
            .putBoolean(
                KEY_BP_SNAPSHOT_CLARITY,
                prefs.getBoolean(KEY_STUDIO_MASTER_CLARITY, true),
            )
            .putBoolean(KEY_BP_SNAPSHOT_SPATIAL, prefs.getBoolean(KEY_SPATIAL_AUDIO, false))
            .putBoolean(KEY_BP_SNAPSHOT_SURROUND, prefs.getBoolean(KEY_SURROUND_3D, false))
            .putBoolean(KEY_BP_SNAPSHOT_ATMOS, prefs.getBoolean(KEY_DOLBY_ATMOS, true))
            .putBoolean(
                KEY_BP_SNAPSHOT_LOUDNESS,
                prefs.getBoolean(KEY_LOUDNESS_NORMALIZATION, false),
            )
            .putBoolean(KEY_BP_SNAPSHOT_SKIP_SILENCE, prefs.getBoolean(KEY_SKIP_SILENCE, false))
            .putInt(KEY_BP_SNAPSHOT_CROSSFADE, prefs.getInt(KEY_CROSSFADE, 0))
            .putBoolean(KEY_BP_SNAPSHOT_SMART_FADE, prefs.getBoolean(KEY_SMART_FADE, false))
            .apply()
    }

    /** Saves the current DSP choices so Bit-Perfect can restore them later. */
    private fun snapshotDspSettings() {
        prefs.edit()
            .putBoolean(KEY_BP_SNAPSHOT_PRESENT, true)
            .putBoolean(KEY_BP_SNAPSHOT_EQ, equalizerEnabled.value)
            .putBoolean(KEY_BP_SNAPSHOT_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_BP_SNAPSHOT_SPATIAL, spatialAudio.value)
            .putBoolean(KEY_BP_SNAPSHOT_SURROUND, surround3d.value)
            .putBoolean(KEY_BP_SNAPSHOT_ATMOS, dolbyAtmos.value)
            .putBoolean(KEY_BP_SNAPSHOT_LOUDNESS, loudnessNormalization.value)
            .putBoolean(KEY_BP_SNAPSHOT_SKIP_SILENCE, skipSilence.value)
            .putInt(KEY_BP_SNAPSHOT_CROSSFADE, crossfadeSeconds.value)
            .putBoolean(KEY_BP_SNAPSHOT_SMART_FADE, smartFadeEnabled.value)
            .apply()
    }

    /**
     * Restores the snapshot taken by [snapshotDspSettings], writing fields
     * and prefs directly (never via the setters, which would re-enter
     * [disableBitPerfectForProcessing]). Returns false when no snapshot
     * exists, leaving current values untouched.
     */
    private fun restoreDspSnapshot(): Boolean {
        if (!prefs.getBoolean(KEY_BP_SNAPSHOT_PRESENT, false)) return false
        equalizerEnabled.value = prefs.getBoolean(KEY_BP_SNAPSHOT_EQ, false)
        studioMasterClarity.value = prefs.getBoolean(KEY_BP_SNAPSHOT_CLARITY, false)
        com.music.bitchord.playback.audio.StudioMasterClarityController.enabled =
            studioMasterClarity.value
        spatialAudio.value = prefs.getBoolean(KEY_BP_SNAPSHOT_SPATIAL, false)
        surround3d.value = prefs.getBoolean(KEY_BP_SNAPSHOT_SURROUND, false)
        dolbyAtmos.value = prefs.getBoolean(KEY_BP_SNAPSHOT_ATMOS, false)
        loudnessNormalization.value = prefs.getBoolean(KEY_BP_SNAPSHOT_LOUDNESS, false)
        skipSilence.value = prefs.getBoolean(KEY_BP_SNAPSHOT_SKIP_SILENCE, false)
        crossfadeSeconds.value = prefs.getInt(KEY_BP_SNAPSHOT_CROSSFADE, 0)
        smartFadeEnabled.value = prefs.getBoolean(KEY_BP_SNAPSHOT_SMART_FADE, false)
        if (studioMasterClarity.value) {
            // A snapshot taken before the exclusion was symmetric can hold
            // Clarity and its conflicts together; Clarity wins, as at load.
            equalizerEnabled.value = false
            spatialAudio.value = false
            surround3d.value = false
            dolbyAtmos.value = false
            loudnessNormalization.value = false
            skipSilence.value = false
        } else if (dolbyAtmos.value && (spatialAudio.value || surround3d.value)) {
            // Mirror the load-time normalisation: Atmos is exclusive
            // with Spatial and 3D Surround. The prefs write below
            // persists the normalised values, not the snapshot's.
            spatialAudio.value = false
            surround3d.value = false
        }
        prefs.edit()
            .putBoolean(KEY_BP_SNAPSHOT_PRESENT, false)
            .putBoolean(KEY_EQ_ENABLED, equalizerEnabled.value)
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_SPATIAL_AUDIO, spatialAudio.value)
            .putBoolean(KEY_SURROUND_3D, surround3d.value)
            .putBoolean(KEY_DOLBY_ATMOS, dolbyAtmos.value)
            .putBoolean(KEY_LOUDNESS_NORMALIZATION, loudnessNormalization.value)
            .putBoolean(KEY_SKIP_SILENCE, skipSilence.value)
            .putInt(KEY_CROSSFADE, crossfadeSeconds.value)
            .putBoolean(KEY_SMART_FADE, smartFadeEnabled.value)
            .apply()
        return true
    }

    /** Forces every DSP/transition flow off for Bit-Perfect (flows only). */
    private fun forceDspOffForBitPerfect() {
        equalizerEnabled.value = false
        studioMasterClarity.value = false
        com.music.bitchord.playback.audio.StudioMasterClarityController.enabled = false
        spatialAudio.value = false
        surround3d.value = false
        dolbyAtmos.value = false
        loudnessNormalization.value = false
        skipSilence.value = false
        crossfadeSeconds.value = 0
        smartFadeEnabled.value = false
    }

    fun setDolbyAtmos(value: Boolean) {
        if (value) {
            disableBitPerfectForProcessing()
            disableClarityForProcessing()
            spatialAudio.value = false
            surround3d.value = false
        }
        dolbyAtmos.value = value
        prefs.edit()
            .putBoolean(KEY_DOLBY_ATMOS, value)
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_SPATIAL_AUDIO, spatialAudio.value)
            .putBoolean(KEY_SURROUND_3D, surround3d.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
    }

    fun setSpatialAudio(value: Boolean) {
        if (value) {
            disableBitPerfectForProcessing()
            disableClarityForProcessing()
            dolbyAtmos.value = false
        }
        // Independent of 3D Surround: widening alone, surround alone, or
        // both stored on (surround suppresses widening downstream).
        spatialAudio.value = value
        prefs.edit()
            .putBoolean(KEY_SPATIAL_AUDIO, value)
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_SURROUND_3D, surround3d.value)
            .putBoolean(KEY_DOLBY_ATMOS, dolbyAtmos.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
    }

    fun setStudioMasterClarity(value: Boolean) {
        if (value) {
            disableBitPerfectForProcessing()
            // Exclusive with these processors; say so by turning their
            // switches off (persisted), not by overriding them silently.
            dolbyAtmos.value = false
            spatialAudio.value = false
            surround3d.value = false
            loudnessNormalization.value = false
            skipSilence.value = false
            equalizerEnabled.value = false
        }
        com.music.bitchord.playback.audio.StudioMasterClarityController.enabled = value
        studioMasterClarity.value = value
        prefs.edit()
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, value)
            .putBoolean(KEY_DOLBY_ATMOS, dolbyAtmos.value)
            .putBoolean(KEY_SPATIAL_AUDIO, spatialAudio.value)
            .putBoolean(KEY_SURROUND_3D, surround3d.value)
            .putBoolean(KEY_LOUDNESS_NORMALIZATION, loudnessNormalization.value)
            .putBoolean(KEY_SKIP_SILENCE, skipSilence.value)
            .putBoolean(KEY_EQ_ENABLED, equalizerEnabled.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .putBoolean("clarity_snapshot_active", false)
            .apply()
    }

    fun setSurround3d(value: Boolean) {
        if (value) {
            disableBitPerfectForProcessing()
            disableClarityForProcessing()
            dolbyAtmos.value = false
        }
        surround3d.value = value
        prefs.edit()
            .putBoolean(KEY_SURROUND_3D, value)
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_SPATIAL_AUDIO, spatialAudio.value)
            .putBoolean(KEY_DOLBY_ATMOS, dolbyAtmos.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
    }

    /**
     * Sets the 3D Surround intensity. The slider calls this with
     * [persist] false while dragging — the flow (and so the processor)
     * follows live without a prefs write per drag frame — and once
     * with [persist] true on release.
     */
    fun setSurround3dStrength(value: Int, persist: Boolean = true) {
        val clamped = value.coerceIn(0, 1000)
        surround3dStrength.value = clamped
        if (persist) {
            prefs.edit().putInt(KEY_SURROUND_3D_STRENGTH, clamped).apply()
        }
    }

    /**
     * Sets the moving-mode LFO period, mirroring
     * [setSurround3dStrength]: [persist] false while the slider drags
     * (the flow, and so the processors, follow live), true on release.
     * Voicing only — no Clarity/Atmos/Bit-Perfect exclusivity.
     */
    fun setSurround3dSpeedSeconds(value: Int, persist: Boolean = true) {
        val clamped = value.coerceIn(6, 20)
        surround3dSpeedSeconds.value = clamped
        if (persist) {
            prefs.edit().putInt(KEY_SURROUND_3D_SPEED_SECONDS, clamped).apply()
        }
    }

    /**
     * Voicing only: deliberately no Clarity/Atmos/Bit-Perfect
     * exclusivity, so picking a mode never turns anything else off
     * (and is not blocked by Clarity being on — it applies when
     * 3D Surround next runs).
     */
    fun setSurround3dMode(value: Surround3dMode) {
        surround3dMode.value = value
        prefs.edit().putString(KEY_SURROUND_3D_MODE, value.name).apply()
    }

    /** Voicing only, like [setSurround3dMode]: no exclusivity. */
    fun setSurround3dCenterAnchor(value: Boolean) {
        surround3dCenterAnchor.value = value
        prefs.edit().putBoolean(KEY_SURROUND_3D_CENTER_ANCHOR, value).apply()
    }

    fun setEqualizerEnabled(value: Boolean) {
        if (value) {
            disableBitPerfectForProcessing()
            disableClarityForProcessing()
        }
        equalizerEnabled.value = value
        prefs.edit()
            .putBoolean(KEY_EQ_ENABLED, value)
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
    }

    fun setEqualizerMode(value: EqualizerMode) {
        if (value == equalizerMode.value) return
        // Read before switching: readPreampDb's legacy fallback keys off
        // the still-current mode, and must not adopt it into this one.
        // The outgoing mode's value is already persisted under its key
        // by setEqualizerPreampDb.
        val preampDb = readPreampDb(value)
        equalizerMode.value = value
        equalizerPreampDb.value = preampDb
        prefs.edit()
            .putString(KEY_EQ_MODE, value.name)
            .putFloat(KEY_EQ_PREAMP_DB, equalizerPreampDb.value)
            .apply()
    }

    /** Stored preamp key for [mode]; the legacy shared key is a mirror. */
    private fun preampKeyFor(mode: EqualizerMode): String = when (mode) {
        EqualizerMode.DYNAMIC -> KEY_EQ_PREAMP_DB_DYNAMIC
        EqualizerMode.MANUAL -> KEY_EQ_PREAMP_DB_MANUAL
        EqualizerMode.PEQ -> KEY_EQ_PREAMP_DB_PEQ
    }

    /**
     * [mode]'s stored preamp. Falls back to the legacy shared key only
     * for the mode active at load (migration); other modes read 0 until
     * the listener sets a preamp there.
     */
    private fun readPreampDb(mode: EqualizerMode): Float {
        val key = preampKeyFor(mode)
        val stored = when {
            prefs.contains(key) -> prefs.getFloat(key, 0f)
            mode == equalizerMode.value -> prefs.getFloat(KEY_EQ_PREAMP_DB, 0f)
            else -> 0f
        }
        return sanitizeEqValue(stored, PeqLimits.MIN_PREAMP_DB, PeqLimits.MAX_PREAMP_DB)
    }

    fun setEqualizerTone(x: Int, y: Int) {
        val steps = EqLayout.TONE_STEPS
        val clampedX = x.coerceIn(-steps, steps)
        val clampedY = y.coerceIn(-steps, steps)
        equalizerToneX.value = clampedX
        equalizerToneY.value = clampedY
        prefs.edit().putInt(KEY_EQ_TONE_X, clampedX).putInt(KEY_EQ_TONE_Y, clampedY).apply()
    }

    fun setEqualizerFocused(value: Boolean) {
        equalizerFocused.value = value
        prefs.edit().putBoolean(KEY_EQ_FOCUSED, value).apply()
    }

    fun setEqualizerBalance(value: Float) {
        val clamped = sanitizeEqValue(value, -1f, 1f)
        equalizerBalance.value = clamped
        prefs.edit().putFloat(KEY_EQ_BALANCE, clamped).apply()
    }

    fun setEqualizerPreampDb(value: Float) {
        val clamped = sanitizeEqValue(value, PeqLimits.MIN_PREAMP_DB, PeqLimits.MAX_PREAMP_DB)
        if (clamped != 0f) disableBitPerfectForProcessing()
        val inPeq = equalizerMode.value == EqualizerMode.PEQ
        if (inPeq && clamped != equalizerPreampDb.value) {
            peqProfileDirty.value = true
        }
        equalizerPreampDb.value = clamped
        prefs.edit()
            .putFloat(preampKeyFor(equalizerMode.value), clamped)
            // Legacy mirror of the active mode, for older readers/backups.
            .putFloat(KEY_EQ_PREAMP_DB, clamped)
            .putBoolean(KEY_EQ_PEQ_DIRTY, peqProfileDirty.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
        // The saved profile JSON carries the user preamp too; keep it in
        // step (debounced: the slider fires per drag frame).
        if (inPeq) schedulePeqPersist()
    }

    fun saveEqualizerCustomPreset() {
        val bands = equalizerBands.value.map {
            sanitizeEqValue(it, -EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
        }
        savedEqualizerPreset.value = bands
        prefs.edit().putString(KEY_EQ_CUSTOM_BANDS, bands.joinToString(",")).apply()
    }

    fun applySavedEqualizerPreset() {
        savedEqualizerPreset.value?.let {
            setEqualizerMode(EqualizerMode.MANUAL)
            setEqualizerBands(it)
        }
    }

    /**
     * Writes the manual tab's seven gains, and renames the preset row to suit.
     *
     * Stored as text rather than seven keys of their own so that a backup
     * carries them: [exportPrefs] copies the preference file as it stands, and
     * one string is one thing to keep in step rather than seven.
     */
    fun setEqualizerBands(values: List<Float>) {
        val clamped = List(EqLayout.MANUAL_COUNT) {
            sanitizeEqValue(
                values.getOrElse(it) { 0f },
                -EqLayout.MANUAL_RANGE_DB,
                EqLayout.MANUAL_RANGE_DB,
            )
        }
        equalizerBands.value = clamped
        equalizerPreset.value = EqualizerPreset.matching(clamped)
        prefs.edit().putString(KEY_EQ_BANDS, clamped.joinToString(",")).apply()
    }

    /**
     * Applies a preset's curve. [EqualizerPreset.CUSTOM] carries none, so
     * it does nothing. [EqualizerPreset.FLAT] also zeroes the Manual
     * preamp: Flat (and the Reset row, which lands here) must mean a
     * true 0 dB line, not flat bands under a leftover headroom trim.
     * Other presets keep the listener's Manual preamp.
     */
    fun setEqualizerPreset(preset: EqualizerPreset) {
        if (preset == EqualizerPreset.CUSTOM) return
        setEqualizerMode(EqualizerMode.MANUAL)
        setEqualizerBands(preset.bands)
        if (preset == EqualizerPreset.FLAT) setEqualizerPreampDb(0f)
    }

    // ---- Parametric EQ ------------------------------------------------------

    /**
     * The live PEQ tuning as a profile. User preamp and auto make-up are
     * stored separately (lossless round-trip at any preamp); [PeqProfile.preampDb]
     * carries the folded value only for `.txt`/older readers.
     */
    fun currentPeqProfile(): PeqProfile {
        ensureDeferredSettingsLoaded()
        val makeup = if (peqAutoMakeup.value) peqCurve(peqBands.value, autoMakeup = true).preampDb else 0f
        // The live flow carries the active mode's preamp; outside PEQ
        // mode that is another tab's trim, so read PEQ's own stored one.
        val userPreampDb = if (equalizerMode.value == EqualizerMode.PEQ) {
            equalizerPreampDb.value
        } else {
            readPreampDb(EqualizerMode.PEQ)
        }
        return PeqProfile(
            name = peqProfileName.value,
            preampDb = userPreampDb + makeup,
            bands = peqBands.value,
            userPreampDb = userPreampDb,
            autoMakeUpEnabled = peqAutoMakeup.value,
        ).clamped()
    }

    fun setPeqBands(bands: List<PeqBand>) {
        ensureDeferredSettingsLoaded()
        val clamped = bands.take(PeqLimits.MAX_BANDS).map { it.clamped() }
            .ifEmpty { defaultPeqBands() }
        peqBands.value = ensurePeqBandIds(clamped)
        peqProfileDirty.value = true
        schedulePeqPersist()
    }

    /**
     * Debounced profile persist: drags call this per pointer move (see
     * [peqPersistHandlerDelegate]). Discrete actions — apply, save,
     * reset, rename, delete — still persist immediately, and the EQ
     * screen flushes on dispose so leaving inside the debounce window
     * cannot lose the last edit.
     */
    private fun schedulePeqPersist() {
        peqPersistHandler.removeCallbacks(peqPersistRunnable)
        peqPersistHandler.postDelayed(peqPersistRunnable, PEQ_PERSIST_DEBOUNCE_MS)
    }

    /** Lands any debounced PEQ persist now (screen dispose, tab exit). */
    fun flushPeqPersist() {
        ensureDeferredSettingsLoaded()
        if (peqPersistHandlerDelegate.isInitialized()) {
            peqPersistHandler.removeCallbacks(peqPersistRunnable)
        }
        persistPeqProfile()
    }

    fun setPeqAutoMakeup(value: Boolean) {
        ensureDeferredSettingsLoaded()
        if (value != peqAutoMakeup.value) peqProfileDirty.value = true
        peqAutoMakeup.value = value
        prefs.edit()
            .putBoolean(KEY_EQ_PEQ_AUTO_MAKEUP, value)
            .putBoolean(KEY_EQ_PEQ_DIRTY, peqProfileDirty.value)
            .apply()
        // Keep the profile JSON's make-up flag in step with its key.
        persistPeqProfile()
    }

    /**
     * Loads an imported or saved profile into the PEQ tab and turns the EQ
     * on (disabling Clarity/Bit-Perfect via [setEqualizerEnabled]) so the
     * result is immediately audible. A lossless profile restores its user
     * preamp and make-up flag separately; an explicit preamp (AutoEQ)
     * becomes the user preamp with auto make-up off, applied exactly once;
     * without one, auto make-up guards the boost.
     */
    fun applyPeqProfile(profile: PeqProfile, hasExplicitPreamp: Boolean) {
        ensureDeferredSettingsLoaded()
        val clamped = profile.clamped()
        peqBands.value = ensurePeqBandIds(clamped.bands)
        peqProfileName.value = clamped.name
        setEqualizerMode(EqualizerMode.PEQ)
        val userPreamp = clamped.userPreampDb
        val autoMakeup = clamped.autoMakeUpEnabled
        if (userPreamp != null && autoMakeup != null) {
            peqAutoMakeup.value = autoMakeup
            setEqualizerPreampDb(userPreamp)
        } else {
            peqAutoMakeup.value = !hasExplicitPreamp
            setEqualizerPreampDb(if (hasExplicitPreamp) clamped.preampDb else 0f)
        }
        peqProfileDirty.value = false
        prefs.edit()
            .putString(KEY_EQ_MODE, EqualizerMode.PEQ.name)
            .putBoolean(KEY_EQ_PEQ_AUTO_MAKEUP, peqAutoMakeup.value)
            .apply()
        persistPeqProfile()
        setEqualizerEnabled(true)
    }

    /**
     * Flat PEQ bands, default name, auto make-up on, and the PEQ preamp
     * zeroed: "Reset PEQ to flat" must land on a true 0 dB line, not
     * flat bands under an imported profile's leftover preamp. Other
     * modes' preamps are untouched.
     */
    fun resetPeqFlat() {
        ensureDeferredSettingsLoaded()
        peqBands.value = ensurePeqBandIds(defaultPeqBands())
        peqProfileName.value = "PEQ"
        peqAutoMakeup.value = true
        if (equalizerMode.value == EqualizerMode.PEQ) {
            setEqualizerPreampDb(0f)
        } else {
            prefs.edit().putFloat(KEY_EQ_PREAMP_DB_PEQ, 0f).apply()
        }
        peqProfileDirty.value = false
        prefs.edit().putBoolean(KEY_EQ_PEQ_AUTO_MAKEUP, true).apply()
        persistPeqProfile()
    }

    /** Saves (or overwrites, by name) the live PEQ tuning as a named preset. */
    fun savePeqPreset(name: String) {
        ensureDeferredSettingsLoaded()
        val trimmed = name.trim().ifBlank { return }
        val profile = currentPeqProfile().copy(name = trimmed)
        val updated = savedPeqPresets.value.filterNot {
            it.name.equals(trimmed, ignoreCase = true)
        } + profile
        savedPeqPresets.value = updated
        peqProfileName.value = trimmed
        peqProfileDirty.value = false
        persistPeqPresets()
        persistPeqProfile()
    }

    fun renamePeqPreset(oldName: String, newName: String) {
        ensureDeferredSettingsLoaded()
        val trimmed = newName.trim().ifBlank { return }
        if (savedPeqPresets.value.none { it.name.equals(oldName, ignoreCase = true) }) return
        savedPeqPresets.value = savedPeqPresets.value
            .filterNot { it.name.equals(trimmed, ignoreCase = true) && !it.name.equals(oldName, ignoreCase = true) }
            .map { if (it.name.equals(oldName, ignoreCase = true)) it.copy(name = trimmed) else it }
        if (peqProfileName.value.equals(oldName, ignoreCase = true)) {
            peqProfileName.value = trimmed
            persistPeqProfile()
        }
        persistPeqPresets()
    }

    fun deletePeqPreset(name: String) {
        ensureDeferredSettingsLoaded()
        savedPeqPresets.value = savedPeqPresets.value.filterNot {
            it.name.equals(name, ignoreCase = true)
        }
        if (peqProfileName.value.equals(name, ignoreCase = true)) {
            // The live tuning no longer has a saved namesake.
            peqProfileDirty.value = true
            persistPeqProfile()
        }
        persistPeqPresets()
    }

    fun applySavedPeqPreset(name: String) {
        ensureDeferredSettingsLoaded()
        val profile = savedPeqPresets.value.firstOrNull {
            it.name.equals(name, ignoreCase = true)
        } ?: return
        // Lossless presets restore user preamp + make-up separately; legacy
        // presets only carry a folded preamp, applied explicitly.
        applyPeqProfile(profile, hasExplicitPreamp = profile.userPreampDb == null)
    }

    private fun persistPeqProfile() {
        // An immediate persist supersedes any debounced one still pending.
        if (peqPersistHandlerDelegate.isInitialized()) {
            peqPersistHandler.removeCallbacks(peqPersistRunnable)
        }
        // Lossless JSON (user preamp + make-up flag separate); the live
        // preamp/make-up also persist under their own keys and win on load.
        prefs.edit()
            .putString(KEY_EQ_PEQ_PROFILE, PeqProfileCodec.toJson(currentPeqProfile()))
            .putBoolean(KEY_EQ_PEQ_DIRTY, peqProfileDirty.value)
            .apply()
    }

    private fun persistPeqPresets() {
        prefs.edit()
            .putString(KEY_EQ_PEQ_PRESETS, PeqProfileCodec.profilesToJson(savedPeqPresets.value))
            .apply()
    }

    private fun readEqualizerBands(): List<Float> {
        val stored = prefs.getString(KEY_EQ_BANDS, null)
            ?.split(",")
            ?.mapNotNull { it.trim().toFloatOrNull() }
            .orEmpty()
        // Padded rather than rejected: a backup written by a build with a
        // different number of bands should restore the ones it does have.
        return List(EqLayout.MANUAL_COUNT) {
            sanitizeEqValue(
                stored.getOrElse(it) { 0f },
                -EqLayout.MANUAL_RANGE_DB,
                EqLayout.MANUAL_RANGE_DB,
            )
        }
    }

    private fun readSavedEqualizerPreset(): List<Float>? {
        val stored = prefs.getString(KEY_EQ_CUSTOM_BANDS, null)
            ?.split(",")
            ?.mapNotNull { it.trim().toFloatOrNull() }
            ?: return null
        if (stored.size != EqLayout.MANUAL_COUNT) return null
        return stored.map {
            sanitizeEqValue(it, -EqLayout.MANUAL_RANGE_DB, EqLayout.MANUAL_RANGE_DB)
        }
    }

    /**
     * Manual-EQ values (balance, preamp, band gains) clamped to
     * [min]..[max], with any non-finite value read as flat/centred 0.
     * `coerceIn` alone passes NaN through untouched, and a stored
     * "NaN" band or an imported NaN float would otherwise reach the
     * DSP chain and silence or poison every sample after it. 0 is
     * inside every range this is used with.
     */
    private fun sanitizeEqValue(value: Float, min: Float, max: Float): Float =
        if (value.isFinite()) value.coerceIn(min, max) else 0f

    /**
     * A stored or caller-supplied speed must be finite and in a sane
     * range before it reaches ExoPlayer: NaN/Infinity (corrupt prefs)
     * would poison every playback-speed computation downstream.
     */
    private fun sanitizePlaybackSpeed(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0.25f, 3f) else 1f

    fun setPlaybackSpeed(value: Float) {
        val sanitized = sanitizePlaybackSpeed(value)
        playbackSpeed.value = sanitized
        prefs.edit().putFloat(KEY_SPEED, sanitized).apply()
    }

    fun setShowNerdStats(value: Boolean) {
        showNerdStats.value = value
        prefs.edit().putBoolean(KEY_NERD_STATS, value).apply()
    }

    fun setEnableLosslessStreaming(value: Boolean) {
        enableLosslessStreaming.value = value
        prefs.edit().putBoolean(KEY_ENABLE_LOSSLESS_STREAMING, value).apply()
        runCatching {
            com.music.bitchord.data.sources.SourceRegistry.syncLosslessSource(value)
        }
    }


    fun setLosslessQualityTier(value: String) {
        losslessQualityTier.value = value
        prefs.edit().putString(KEY_LOSSLESS_QUALITY_TIER, value).apply()
    }

    fun setCustomLosslessEndpoint(value: String) {
        customLosslessEndpoint.value = value.trim()
        prefs.edit().putString(KEY_CUSTOM_LOSSLESS_ENDPOINT, value.trim()).apply()
    }

    fun setCustomFont(value: String?) {
        customFont.value = value
        customFontRevision.value++
        prefs.edit().putString(KEY_CUSTOM_FONT, value).apply()
    }

    fun setThemeMode(value: ThemeMode) {
        themeMode.value = value
        prefs.edit().putString(KEY_THEME, value.name).apply()
    }

    fun setAmoledBlack(enabled: Boolean) {
        amoledBlack.value = enabled
        prefs.edit().putBoolean(KEY_AMOLED_BLACK, enabled).apply()
    }

    fun setShowTimeOfDayMixes(enabled: Boolean) {
        showTimeOfDayMixes.value = enabled
        prefs.edit().putBoolean(KEY_SHOW_TIME_OF_DAY_MIXES, enabled).apply()
    }

    fun toggleLikePlaylist(playlistId: String): Boolean {
        val next = likedPlaylistIds.value.toMutableSet()
        val nowLiked = if (playlistId in next) {
            next.remove(playlistId)
            false
        } else {
            next.add(playlistId)
            true
        }
        likedPlaylistIds.value = next
        prefs.edit().putStringSet(KEY_LIKED_PLAYLIST_IDS, next).apply()
        return nowLiked
    }

    fun isPlaylistSaved(playlistId: String): Boolean {
        ensureDeferredSettingsLoaded()
        return savedPlaylists.value.any { it.id == playlistId }
    }

    fun savePlaylist(entry: SavedPlaylistEntry) {
        ensureDeferredSettingsLoaded()
        if (savedPlaylists.value.any { it.id == entry.id }) return
        val next = listOf(entry) + savedPlaylists.value
        persistSavedPlaylists(next)
    }

    fun unsavePlaylist(playlistId: String) {
        ensureDeferredSettingsLoaded()
        val next = savedPlaylists.value.filterNot { it.id == playlistId }
        if (next.size != savedPlaylists.value.size) {
            persistSavedPlaylists(next)
        }
    }

    fun toggleSavePlaylist(entry: SavedPlaylistEntry): Boolean {
        return if (isPlaylistSaved(entry.id)) {
            unsavePlaylist(entry.id)
            false
        } else {
            savePlaylist(entry)
            true
        }
    }

    private fun persistSavedPlaylists(list: List<SavedPlaylistEntry>) {
        savedPlaylists.value = list
        val arr = org.json.JSONArray()
        list.forEach { item ->
            arr.put(
                org.json.JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("subtitle", item.subtitle)
                    put("thumbnailUrl", item.thumbnailUrl.orEmpty())
                    put("trackCount", item.trackCount)
                },
            )
        }
        prefs.edit().putString(KEY_SAVED_PLAYLISTS, arr.toString()).apply()
    }

    fun setDynamicThemeVariant(variant: String) {
        dynamicThemeVariant.value = variant
        prefs.edit().putString(KEY_DYNAMIC_THEME_VARIANT, variant).apply()
    }

    fun setReplayGlassTheme(themeId: String) {
        replayGlassTheme.value = themeId
        prefs.edit().putString(KEY_REPLAY_GLASS_THEME, themeId).apply()
    }

    fun addCustomDynamicColor(colorArgb: Int) {
        val current = customDynamicColors.value.toMutableList()
        if (!current.contains(colorArgb)) {
            current.add(colorArgb)
            customDynamicColors.value = current
            writeCustomDynamicColors(current)
        }
    }

    fun removeCustomDynamicColor(colorArgb: Int) {
        val current = customDynamicColors.value.toMutableList()
        if (current.remove(colorArgb)) {
            customDynamicColors.value = current
            writeCustomDynamicColors(current)
            if (dynamicThemeVariant.value == "CUSTOM_$colorArgb") {
                setDynamicThemeVariant("EMERALD_GLASS")
            }
        }
    }

    private fun readCustomDynamicColors(): List<Int> {
        val raw = prefs.getString(KEY_CUSTOM_DYNAMIC_COLORS, null) ?: return emptyList()
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }
    }

    private fun writeCustomDynamicColors(colors: List<Int>) {
        prefs.edit().putString(KEY_CUSTOM_DYNAMIC_COLORS, colors.joinToString(",")).apply()
    }

    fun setReduceAnimation(value: Boolean) {
        reduceAnimation.value = value
        if (value) highPerformanceMode.value = false
        val editor = prefs.edit().putBoolean(KEY_REDUCE_ANIMATION, value)
        if (value) editor.putBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        editor.apply()
    }

    fun setOnboardingComplete() {
        onboardingComplete.value = true
        prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETE, true).apply()
    }

    fun setStopOnTaskRemoved(value: Boolean) {
        stopOnTaskRemoved.value = value
        prefs.edit().putBoolean(KEY_STOP_ON_TASK_REMOVED, value).apply()
    }

    fun setHideVolumeBar(value: Boolean) {
        hideVolumeBar.value = value
        prefs.edit().putBoolean(KEY_HIDE_VOLUME_BAR, value).apply()
    }

    fun setShowPlayerBottomToolbar(value: Boolean) {
        showPlayerBottomToolbar.value = value
        prefs.edit().putBoolean(KEY_SHOW_PLAYER_BOTTOM_TOOLBAR, value).apply()
    }

    fun setShowQueueButton(value: Boolean) {
        showQueueButton.value = value
        prefs.edit().putBoolean(KEY_SHOW_QUEUE_BUTTON, value).apply()
    }

    fun setShowSleepTimerButton(value: Boolean) {
        showSleepTimerButton.value = value
        prefs.edit().putBoolean(KEY_SHOW_SLEEP_TIMER_BUTTON, value).apply()
    }

    fun setShowShuffleButton(value: Boolean) {
        showShuffleButton.value = value
        prefs.edit().putBoolean(KEY_SHOW_SHUFFLE_BUTTON, value).apply()
    }

    fun setShowLyricsButton(value: Boolean) {
        showLyricsButton.value = value
        prefs.edit().putBoolean(KEY_SHOW_LYRICS_BUTTON, value).apply()
    }

    fun setShowRepeatButton(value: Boolean) {
        showRepeatButton.value = value
        prefs.edit().putBoolean(KEY_SHOW_REPEAT_BUTTON, value).apply()
    }

    fun setShowMoreButton(value: Boolean) {
        showMoreButton.value = value
        prefs.edit().putBoolean(KEY_SHOW_MORE_BUTTON, value).apply()
    }

    fun setShowEqualizerButton(value: Boolean) {
        showEqualizerButton.value = value
        prefs.edit().putBoolean(KEY_SHOW_EQUALIZER_BUTTON, value).apply()
    }

    fun setHideStatusBarInPlayer(value: Boolean) {
        hideStatusBarInPlayer.value = value
        prefs.edit().putBoolean(KEY_HIDE_STATUS_BAR_IN_PLAYER, value).apply()
    }

    fun setHideSongStatus(value: Boolean) {
        hideSongStatus.value = value
        prefs.edit().putBoolean(KEY_HIDE_SONG_STATUS, value).apply()
    }

    fun setShowQueueHistory(value: Boolean) {
        showQueueHistory.value = value
        prefs.edit().putBoolean(KEY_SHOW_QUEUE_HISTORY, value).apply()
    }

    fun setSwipeToPlayNext(value: Boolean) {
        swipeToPlayNext.value = value
        prefs.edit().putBoolean(KEY_SWIPE_TO_PLAY_NEXT, value).apply()
    }

    fun setDontRepeatSuggestions(value: Boolean) {
        dontRepeatSuggestions.value = value
        prefs.edit().putBoolean(KEY_DONT_REPEAT_SUGGESTIONS, value).apply()
    }

    fun setPreferMusicOnly(value: Boolean) {
        preferMusicOnly.value = value
        prefs.edit().putBoolean(KEY_PREFER_MUSIC_ONLY, value).apply()
    }

    fun setSmartVersionAlignment(value: Boolean) {
        smartVersionAlignment.value = value
        prefs.edit().putBoolean(KEY_SMART_VERSION_ALIGNMENT, value).apply()
    }

    fun setReduceDynamicBlur(value: Boolean) {
        reduceDynamicBlur.value = value
        refreshEffectiveReduceDynamicBlur()
        if (value) highPerformanceMode.value = false
        val editor = prefs.edit().putBoolean(KEY_REDUCE_BLUR, value)
        if (value) editor.putBoolean(KEY_HIGH_PERFORMANCE_MODE, false)
        editor.apply()
    }

    fun setLiquidGlass(value: Boolean) {
        liquidGlass.value = value
        prefs.edit().putBoolean(KEY_LIQUID_GLASS, value).apply()
    }

    /**
     * Type size as a multiplier on the system's own. Out-of-range values land on
     * the nearest end rather than being dropped, so a slider dragged past 1.35
     * stops at 1.35 and stays there when the row is next read.
     */
    fun setFontScale(value: Float) {
        val clamped = value.coerceIn(MIN_INTERFACE_SCALE, MAX_INTERFACE_SCALE)
        fontScale.value = clamped
        prefs.edit().putFloat(KEY_FONT_SCALE, clamped).apply()
    }

    /** Layout size as a multiplier on the system's own. See [setFontScale]. */
    fun setDisplayScale(value: Float) {
        val clamped = value.coerceIn(MIN_INTERFACE_SCALE, MAX_INTERFACE_SCALE)
        displayScale.value = clamped
        prefs.edit().putFloat(KEY_DISPLAY_SCALE, clamped).apply()
    }

    /** Both multipliers back to 1.0, which is "whatever the phone is set to". */
    fun resetInterfaceScale() {
        setFontScale(1f)
        setDisplayScale(0.90f)
    }

    fun setHighPerformanceMode(value: Boolean) {
        highPerformanceMode.value = value
        if (value) {
            reduceAnimation.value = false
            reduceDynamicBlur.value = false
            refreshEffectiveReduceDynamicBlur()
        }
        val editor = prefs.edit().putBoolean(KEY_HIGH_PERFORMANCE_MODE, value)
        if (value) {
            editor.putBoolean(KEY_REDUCE_ANIMATION, false)
            editor.putBoolean(KEY_REDUCE_BLUR, false)
        }
        editor.apply()
    }

    fun setPerformanceRefreshRate(value: Int) {
        val normalized = normalizePerformanceRefreshRate(value)
        performanceRefreshRate.value = normalized
        prefs.edit().putInt(KEY_PERFORMANCE_REFRESH_RATE, normalized).apply()
    }

    fun setLyricsBlur(value: Boolean) {
        lyricsBlur.value = value
        prefs.edit().putBoolean(KEY_LYRICS_BLUR, value).apply()
    }

    fun setColorSyncedFloatingLyrics(value: Boolean) {
        colorSyncedFloatingLyrics.value = value
        prefs.edit().putBoolean(KEY_COLOR_SYNCED_FLOATING_LYRICS, value).apply()
    }

    fun setLyricsOffsetMs(value: Int) {
        val normalized = value.coerceIn(MIN_LYRICS_OFFSET_MS, MAX_LYRICS_OFFSET_MS)
        if (lyricsOffsetMs.value == normalized) return
        lyricsOffsetMs.value = normalized
        prefs.edit().putInt(KEY_LYRICS_OFFSET_MS, normalized).apply()
    }

    /** Blank restores "follow the app language"; see [translationLanguage]. */
    fun setTranslationLanguage(value: String) {
        translationLanguage.value = value
        prefs.edit().putString(KEY_TRANSLATION_LANGUAGE, value).apply()
    }

    fun setSyncedLyrics(value: Boolean) {
        syncedLyrics.value = value
        prefs.edit().putBoolean(KEY_SYNCED_LYRICS, value).apply()
    }

    fun setLyricsSources(value: Set<LyricsSource>) {
        lyricsSources.value = value
        prefs.edit()
            .putString(KEY_LYRICS_SOURCES, value.joinToString(",") { it.name })
            // Everything that was on the list this choice was made from, so a
            // later build can tell a source the user turned off from one they
            // have never been shown. See [readLyricsSources].
            .putString(KEY_LYRICS_SOURCES_SEEN, LyricsSource.offered.joinToString(",") { it.name })
            .apply()
    }

    /**
     * Stored as a joined list of names rather than a string set: a name that
     * no longer exists — a source dropped in a later build — has to fall out
     * quietly, and the default when nothing has been saved is "all of them",
     * which a missing key and an empty set would otherwise be unable to tell
     * apart.
     *
     * A source *added* by an upgrade is enabled rather than left out. Absence
     * from a saved list is a decision only about the sources that list was
     * chosen from; a new one was never on it, so its absence says nothing, and
     * treating it as "off" would ship a source nobody could discover without
     * first going and looking for it. [KEY_LYRICS_SOURCES_SEEN] is what makes
     * the two cases distinguishable — before it existed, [LEGACY_SOURCES]
     * stands in as the list of everything there was to have an opinion about.
     */
    private fun readLyricsSources(): Set<LyricsSource> {
        val stored = prefs.getString(KEY_LYRICS_SOURCES, null)
            ?: return LyricsSource.offered.toSet()
        val chosen = stored.split(",").toSources()
        val seen = prefs.getString(KEY_LYRICS_SOURCES_SEEN, null)
            ?.split(",")?.toSources()
            ?: LEGACY_SOURCES
        return (chosen + LyricsSource.entries.filter { it !in seen }).filterNot { it.hidden }.toSet()
    }

    private fun List<String>.toSources(): Set<LyricsSource> =
        mapNotNull { name -> LyricsSource.entries.firstOrNull { it.name == name } }.toSet()

    /**
     * The sources that existed before [KEY_LYRICS_SOURCES_SEEN] was written.
     * Fixed forever: it describes what an old build could have saved, so it
     * does not grow when [LyricsSource] does.
     */
    private val LEGACY_SOURCES = setOf(
        LyricsSource.LYRICS_PLUS,
        LyricsSource.PAXSENIX,
        LyricsSource.BETTER_LYRICS,
        LyricsSource.SIMP_MUSIC,
        LyricsSource.KUGOU,
        LyricsSource.LRCLIB,
        LyricsSource.MUSIXMATCH,
        LyricsSource.GENIUS,
    )

    fun setLyricsSourceOrder(value: List<LyricsSource>) {
        lyricsSourceOrder.value = value
        prefs.edit().putString(KEY_LYRICS_SOURCE_ORDER, value.joinToString(",") { it.name }).apply()
    }

    /**
     * A named source dropped from the stored order — an upgrade removed or
     * hid it since it was saved — falls out on read; one added since slots in
     * after its declared neighbour (see [LyricsSource.ordered]), so a fresh
     * install and an upgraded one agree on where a new source lands until the
     * user says otherwise.
     */
    private fun readLyricsSourceOrder(): List<LyricsSource> {
        val stored = prefs.getString(KEY_LYRICS_SOURCE_ORDER, null)
            ?: return LyricsSource.offered
        val saved = stored.split(",")
            .mapNotNull { name -> LyricsSource.entries.firstOrNull { it.name == name } }
        return LyricsSource.ordered(saved)
    }

    val exploreCardOrder = MutableStateFlow<List<String>>(emptyList())

    fun setExploreCardOrder(value: List<String>) {
        exploreCardOrder.value = value
        // Newline-joined: card titles may contain commas, and the old
        // comma join split those titles into phantom cards on read,
        // destroying the saved order. Reads still accept the legacy
        // comma form (see readExploreCardOrder).
        prefs.edit().putString(KEY_EXPLORE_CARD_ORDER, encodeExploreCardOrder(value)).apply()
    }

    private val _homeCategoryAffinity = MutableStateFlow<Map<String, Int>>(emptyMap())
    val homeCategoryAffinity: StateFlow<Map<String, Int>> get() = _homeCategoryAffinity

    fun recordHomeCategoryInteraction(categoryId: String, weight: Int = 1) {
        if (categoryId == "all" || weight <= 0) return
        val updated = _homeCategoryAffinity.value.toMutableMap()
        updated[categoryId] = (updated[categoryId] ?: 0) + weight
        _homeCategoryAffinity.value = updated
        if (::prefs.isInitialized) {
            val encoded = updated.entries.joinToString(",") { "${it.key}:${it.value}" }
            prefs.edit().putString(KEY_HOME_CATEGORY_AFFINITY, encoded).apply()
        }
    }

    private fun readHomeCategoryAffinity(): Map<String, Int> {
        if (!::prefs.isInitialized) return emptyMap()
        return runCatching {
            val stored = prefs.getString(KEY_HOME_CATEGORY_AFFINITY, null) ?: return@runCatching emptyMap()
            if (stored.isBlank()) return@runCatching emptyMap()
            stored.split(",")
                .mapNotNull { entry ->
                    val parts = entry.split(":")
                    if (parts.size == 2) {
                        val key = parts[0].trim()
                        val score = parts[1].trim().toIntOrNull()
                        if (key.isNotEmpty() && score != null && score > 0) key to score else null
                    } else {
                        null
                    }
                }
                .toMap()
        }.getOrDefault(emptyMap())
    }

    private fun readExploreCardOrder(): List<String> =
        decodeExploreCardOrder(prefs.getString(KEY_EXPLORE_CARD_ORDER, null))

    fun setPrioritizeSyllableSync(value: Boolean) {
        prioritizeSyllableSync.value = value
        prefs.edit().putBoolean(KEY_PRIORITIZE_SYLLABLE_SYNC, value).apply()
    }

    fun setPaxSenixApiKey(value: String) {
        val normalized = com.music.bitchord.data.lyrics.normalizePaxSenixApiKey(value)
        paxSenixApiKey.value = normalized
        prefs.edit().putString(KEY_PAXSENIX_API_KEY, normalized).apply()
        com.music.bitchord.data.lyrics.PaxSenix.setApiKey(normalized)
    }

    /**
     * Puts the source list, its order and [prioritizeSyllableSync] back the
     * way a fresh install finds them. [syncedLyrics] itself is left alone —
     * this is "start over on *which* lyrics", not "turn lyrics off".
     */
    fun resetLyricsSourceSettings() {
        setLyricsSources(LyricsSource.offered.toSet())
        setLyricsSourceOrder(LyricsSource.offered)
        setPrioritizeSyllableSync(false)
    }

    fun setAnimatedCanvas(value: Boolean) {
        animatedCanvas.value = value
        prefs.edit().putBoolean(KEY_ANIMATED_CANVAS, value).apply()
    }

    fun setCanvasOverCellular(value: Boolean) {
        canvasOverCellular.value = value
        prefs.edit().putBoolean(KEY_CANVAS_OVER_CELLULAR, value).apply()
    }

    fun setSpotifyCanvasAutoHide(value: Boolean) {
        spotifyCanvasAutoHide.value = value
        prefs.edit().putBoolean(KEY_SPOTIFY_CANVAS_AUTO_HIDE, value).apply()
    }

    fun setPrioritizeSpotifyCanvas(value: Boolean) {
        prioritizeSpotifyCanvas.value = value
        prefs.edit().putBoolean(KEY_PRIORITIZE_SPOTIFY_CANVAS, value).apply()
    }

    fun setSignatureApiEnabled(value: Boolean) {
        signatureApiEnabled.value = value
        prefs.edit().putBoolean(KEY_SIGNATURE_API_ENABLED, value).apply()
    }

    /** Normalizes (trim + strip trailing slash); blank forgets the provider. */
    fun setSignatureApiUrl(value: String) {
        val normalized = normalizeSignatureApiUrl(value)
        signatureApiUrl.value = normalized
        prefs.edit().putString(KEY_SIGNATURE_API_URL, normalized).apply()
    }

    fun setEnableYouTubeMusic(value: Boolean) {
        // YouTube Music is permanently enabled
        enableYouTubeMusic.value = true
        prefs.edit().putBoolean(KEY_ENABLE_YOUTUBE_MUSIC, true).apply()
    }

    fun setEnableInternetArchiveLossless(value: Boolean) {
        enableInternetArchiveLossless.value = value
        prefs.edit().putBoolean(KEY_ENABLE_INTERNET_ARCHIVE_LOSSLESS, value).apply()
    }

    fun setEnableJamendoLossless(value: Boolean) {
        enableJamendoLossless.value = value
        prefs.edit().putBoolean(KEY_ENABLE_JAMENDO_LOSSLESS, value).apply()
    }

    fun setJamendoClientId(value: String) {
        val trimmed = value.trim()
        jamendoClientId.value = trimmed
        prefs.edit().putString(KEY_JAMENDO_CLIENT_ID, trimmed).apply()
    }

    fun setFullBleedArtwork(value: Boolean) {
        fullBleedArtwork.value = value
        prefs.edit().putBoolean(KEY_FULL_BLEED_ARTWORK, value).apply()
    }

    fun setRotatingBackground(value: Boolean) {
        rotatingBackground.value = value
        prefs.edit().putBoolean("rotating_background", value).apply()
    }

    fun setBeatSyncedFluidMotion(value: Boolean) {
        beatSyncedFluidMotion.value = value
        // The player surface observes this flow and arms/disarms the tap
        // itself (gated on foreground + playing); see AudioBeatTelemetry.
        if (!value) com.music.bitchord.playback.AudioBeatTelemetry.reset()
        prefs.edit().putBoolean("beat_synced_fluid_motion", value).apply()
    }

    fun setSeekbarStyle(style: SeekbarStyle) {
        seekbarStyle.value = style
        prefs.edit().putString("seekbar_style", style.name).apply()
    }

    fun setPlayerInterfaceStyle(style: PlayerInterfaceStyle) {
        val prevStyle = playerInterfaceStyle.value
        playerInterfaceStyle.value = style
        prefs.edit().putString(KEY_PLAYER_INTERFACE_STYLE, style.name).apply()

        if (style != PlayerInterfaceStyle.UMTIFY_DEFAULT) {
            if (prevStyle == PlayerInterfaceStyle.UMTIFY_DEFAULT &&
                !prefs.getBoolean(KEY_HAS_DEFAULT_PLAYER_VISUAL_SNAPSHOT, false)
            ) {
                prefs.edit()
                    .putBoolean(KEY_SNAPSHOT_FULL_BLEED_ARTWORK, fullBleedArtwork.value)
                    .putBoolean(KEY_SNAPSHOT_ROTATING_BACKGROUND, rotatingBackground.value)
                    .putBoolean(KEY_SNAPSHOT_BEAT_SYNCED_FLUID_MOTION, beatSyncedFluidMotion.value)
                    .putBoolean(KEY_SNAPSHOT_LEGACY_MESH_GRADIENT, legacyMeshGradient.value)
                    .putBoolean(KEY_SNAPSHOT_ANIMATED_CANVAS, animatedCanvas.value)
                    .putBoolean(KEY_HAS_DEFAULT_PLAYER_VISUAL_SNAPSHOT, true)
                    .apply()
            }
            setFullBleedArtwork(false)
            setRotatingBackground(false)
            setBeatSyncedFluidMotion(false)
            setLegacyMeshGradient(false)
            setAnimatedCanvas(false)
        } else if (prefs.getBoolean(KEY_HAS_DEFAULT_PLAYER_VISUAL_SNAPSHOT, false)) {
            setFullBleedArtwork(prefs.getBoolean(KEY_SNAPSHOT_FULL_BLEED_ARTWORK, false))
            setRotatingBackground(prefs.getBoolean(KEY_SNAPSHOT_ROTATING_BACKGROUND, false))
            setBeatSyncedFluidMotion(prefs.getBoolean(KEY_SNAPSHOT_BEAT_SYNCED_FLUID_MOTION, false))
            setLegacyMeshGradient(prefs.getBoolean(KEY_SNAPSHOT_LEGACY_MESH_GRADIENT, true))
            setAnimatedCanvas(prefs.getBoolean(KEY_SNAPSHOT_ANIMATED_CANVAS, false))
            prefs.edit().putBoolean(KEY_HAS_DEFAULT_PLAYER_VISUAL_SNAPSHOT, false).apply()
        }
    }

    fun setPlayerColorVariant(variant: PlayerColorVariant) {
        playerColorVariant.value = variant
        prefs.edit().putString(KEY_PLAYER_COLOR_VARIANT, variant.name).apply()
    }

    fun setLegacyMeshGradient(value: Boolean) {
        legacyMeshGradient.value = value
        prefs.edit().putBoolean(KEY_LEGACY_MESH_GRADIENT, value).apply()
    }

    fun setLastPlayerScreen(value: LastPlayerScreen) {
        if (lastPlayerScreen.value == value) return
        lastPlayerScreen.value = value
        prefs.edit().putString(KEY_LAST_PLAYER_SCREEN, value.name).apply()
    }

    /**
     * Clamped to [MIN_CACHE_LIMIT_BYTES]..[MAX_CACHE_LIMIT_BYTES].
     * Anything past [MAX_CACHE_LIMIT_BYTES] is [UNLIMITED_CACHE_LIMIT_BYTES].
     * The new limit reaches the evictor through [audioCacheLimitBytes], which
     * trims the cache down to it live — see AudioCache.init.
     */
    fun setAudioCacheLimitBytes(value: Long) {
        val clamped = clampCacheLimit(value)
        audioCacheLimitBytes.value = clamped
        prefs.edit().putLong(KEY_CACHE_LIMIT, clamped).apply()
    }

    internal fun clampCacheLimit(value: Long): Long =
        if (value > MAX_CACHE_LIMIT_BYTES) UNLIMITED_CACHE_LIMIT_BYTES
        else value.coerceAtLeast(MIN_CACHE_LIMIT_BYTES)

    fun setShowCacheFolder(value: Boolean) {
        showCacheFolder.value = value
        prefs.edit().putBoolean(KEY_SHOW_CACHE_FOLDER, value).apply()
    }

    fun setManualOfflineMode(enabled: Boolean) {
        val changed = offlineModeEnabled.value != enabled
        isManualOfflineMode.value = enabled
        offlineModeEnabled.value = enabled
        // One edit for both keys: two apply()s could persist the manual
        // key without the mirror (or the reverse) across process death.
        prefs.edit()
            .putBoolean(KEY_MANUAL_OFFLINE_MODE, enabled)
            .putBoolean(KEY_OFFLINE_MODE, enabled)
            .apply()
        if (changed && !enabled) {
            com.music.bitchord.data.Http.evictIdleConnections()
        }
    }

    /** True while the last network verdict was unvalidated/absent. */
    @Volatile
    private var autoOfflineActive = false

    /**
     * Network loss/regain. This must never move [offlineModeEnabled]:
     * that flow is the manual switch, and its collectors prune the
     * online queue, dismiss pickers and navigate — destructive,
     * manual-only consequences a VALIDATED flap must not trigger.
     * Auto state lives in [internetAvailable] (and [isOffline] derives
     * from it); the only side effect here is evicting idle connections
     * once when a validated network returns, so sockets minted on the
     * dead network are not reused.
     */
    fun applyAutoNetworkOfflineState(hasInternet: Boolean) {
        if (!hasInternet) {
            autoOfflineActive = true
        } else if (autoOfflineActive) {
            autoOfflineActive = false
            if (!isManualOfflineMode.value) {
                com.music.bitchord.data.Http.evictIdleConnections()
            }
        }
    }

    /** Manual offline after a network verdict: unchanged, by design. */
    internal fun offlineAfterNetworkChange(manual: Boolean, hasInternet: Boolean): Boolean {
        // hasInternet deliberately unused: see applyAutoNetworkOfflineState.
        return manual
    }

    fun setOfflineModeEnabled(value: Boolean) = setManualOfflineMode(value)

    fun setIsOfflineMode(value: Boolean) = setManualOfflineMode(value)

    fun saveCustomHomeCategoryOrder(order: List<String>) {
        customHomeCategoryOrder.value = order
        prefs.edit().putString(KEY_CUSTOM_HOME_CATEGORY_ORDER, order.joinToString(",")).apply()
    }

    fun setSpotifySpdcToken(value: String) {
        spotifySpdcToken.value = value
        prefs.edit().putString(KEY_SPOTIFY_SPDC_TOKEN, value).apply()
        SpotifyToken.invalidate()
    }

    fun setOutputPcmMode(value: OutputPcmMode) {
        outputPcmMode.value = value
        prefs.edit().putString(KEY_OUTPUT_PCM_MODE, value.name).apply()
    }

    fun setPreferUsbDac(value: Boolean) {
        preferUsbDac.value = value
        prefs.edit().putBoolean(KEY_PREFER_USB_DAC, value).apply()
    }

    fun setBitPerfectMode(value: Boolean) {
        if (value) {
            // Snapshot first (only on the off->on transition, so a redundant
            // enable cannot snapshot the already-forced-off values), then
            // force DSP off. Turning Bit-Perfect off restores the snapshot.
            if (!bitPerfectMode.value) snapshotDspSettings()
            forceDspOffForBitPerfect()
        }
        bitPerfectMode.value = value
        if (!value) restoreDspSnapshot()
        prefs.edit()
            .putBoolean(KEY_BIT_PERFECT_MODE, value)
            .putBoolean(KEY_EQ_ENABLED, equalizerEnabled.value)
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_SPATIAL_AUDIO, spatialAudio.value)
            .putBoolean(KEY_SURROUND_3D, surround3d.value)
            .putBoolean(KEY_DOLBY_ATMOS, dolbyAtmos.value)
            .putBoolean(KEY_LOUDNESS_NORMALIZATION, loudnessNormalization.value)
            .putBoolean(KEY_SKIP_SILENCE, skipSilence.value)
            .putInt(KEY_CROSSFADE, crossfadeSeconds.value)
            .putBoolean(KEY_SMART_FADE, smartFadeEnabled.value)
            .putBoolean("clarity_snapshot_active", false)
            .apply()
    }

    fun setDisableDspOnPhoneSpeaker(value: Boolean) {
        disableDspOnPhoneSpeaker.value = value
        prefs.edit().putBoolean(KEY_DISABLE_DSP_ON_PHONE_SPEAKER, value).apply()
    }

    fun setLoudnessOffOnSpeaker(value: Boolean) {
        loudnessOffOnSpeaker.value = value
        prefs.edit().putBoolean(KEY_LOUDNESS_OFF_ON_SPEAKER, value).apply()
    }

    fun setLoudnessNormalization(value: Boolean) {
        if (value) {
            disableBitPerfectForProcessing()
            disableClarityForProcessing()
        }
        loudnessNormalization.value = value
        prefs.edit()
            .putBoolean(KEY_LOUDNESS_NORMALIZATION, value)
            .putBoolean(KEY_STUDIO_MASTER_CLARITY, studioMasterClarity.value)
            .putBoolean(KEY_BIT_PERFECT_MODE, bitPerfectMode.value)
            .apply()
    }


    fun setListenBrainzEnabled(value: Boolean) {
        listenBrainzEnabled.value = value
        prefs.edit().putBoolean(KEY_LISTENBRAINZ_ENABLED, value).apply()
    }

    fun setListenBrainzToken(value: String) {
        listenBrainzToken.value = value
        prefs.edit().putString(KEY_LISTENBRAINZ_TOKEN, value).apply()
    }

    fun setListenBrainzPrimaryArtistOnly(value: Boolean) {
        listenBrainzPrimaryArtistOnly.value = value
        prefs.edit().putBoolean(KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY, value).apply()
    }

    /** Writes through to the encrypted store; pass "" to disconnect. */
    fun setDiscordToken(value: String) {
        discordToken.value = value
        authStore.discordToken = value.ifEmpty { null }
    }

    fun setDiscordAccount(username: String, name: String, avatar: String?) {
        discordUsername.value = username
        discordName.value = name
        discordAvatar.value = avatar.orEmpty()
        prefs.edit()
            .putString(KEY_DISCORD_USERNAME, username)
            .putString(KEY_DISCORD_NAME, name)
            .putString(KEY_DISCORD_AVATAR, avatar.orEmpty())
            .apply()
    }

    fun setDiscordRpcEnabled(value: Boolean) {
        discordRpcEnabled.value = value
        prefs.edit().putBoolean(KEY_DISCORD_RPC_ENABLED, value).apply()
    }

    fun setDiscordUseDetails(value: Boolean) {
        discordUseDetails.value = value
        prefs.edit().putBoolean(KEY_DISCORD_USE_DETAILS, value).apply()
    }

    fun setDiscordShowAudioQuality(value: Boolean) {
        discordShowAudioQuality.value = value
        prefs.edit().putBoolean(KEY_DISCORD_SHOW_AUDIO_QUALITY, value).apply()
    }

    fun setDiscordAdvancedMode(value: Boolean) {
        discordAdvancedMode.value = value
        prefs.edit().putBoolean(KEY_DISCORD_ADVANCED_MODE, value).apply()
    }

    fun setDiscordStatus(value: String) {
        discordStatus.value = value
        prefs.edit().putString(KEY_DISCORD_STATUS, value).apply()
    }

    fun setDiscordActivityType(value: String) {
        discordActivityType.value = value
        prefs.edit().putString(KEY_DISCORD_ACTIVITY_TYPE, value).apply()
    }

    fun setDiscordActivityName(value: String) {
        discordActivityName.value = value
        prefs.edit().putString(KEY_DISCORD_ACTIVITY_NAME, value).apply()
    }

    fun setDiscordButton1Text(value: String) {
        discordButton1Text.value = value
        prefs.edit().putString(KEY_DISCORD_BUTTON_1_TEXT, value).apply()
    }

    fun setDiscordButton1Visible(value: Boolean) {
        discordButton1Visible.value = value
        prefs.edit().putBoolean(KEY_DISCORD_BUTTON_1_VISIBLE, value).apply()
    }

    fun setDiscordButton2Text(value: String) {
        discordButton2Text.value = value
        prefs.edit().putString(KEY_DISCORD_BUTTON_2_TEXT, value).apply()
    }

    fun setDiscordButton2Visible(value: Boolean) {
        discordButton2Visible.value = value
        prefs.edit().putBoolean(KEY_DISCORD_BUTTON_2_VISIBLE, value).apply()
    }

    fun setDiscordInfoDismissed(value: Boolean) {
        discordInfoDismissed.value = value
        prefs.edit().putBoolean(KEY_DISCORD_INFO_DISMISSED, value).apply()
    }

    fun setFilterNonMusicAudio(value: Boolean) {
        filterNonMusicAudio.value = value
        prefs.edit().putBoolean(KEY_FILTER_NON_MUSIC_AUDIO, value).apply()
    }

    fun setLocalMusicSort(value: LocalMusicSort) {
        localMusicSort.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_SORT, value.name).apply()
    }

    fun setDownloadedMusicSort(value: LocalMusicSort) {
        downloadedMusicSort.value = value
        prefs.edit().putString(KEY_DOWNLOADED_MUSIC_SORT, value.name).apply()
    }

    fun setLibrarySort(value: LibrarySort) {
        librarySort.value = value
        prefs.edit().putString(KEY_LIBRARY_SORT, value.name).apply()
    }

    fun setDetailSongSort(browseId: String, value: SongSort) {
        detailSongSorts.value = detailSongSorts.value + (browseId to value)
        prefs.edit().putString(
            KEY_DETAIL_SONG_SORTS,
            detailSongSorts.value.entries.joinToString(",") { (id, sort) -> "$id=${sort.name}" },
        ).apply()
    }

    fun setLocalMusicViewType(value: LibraryViewType) {
        localMusicViewType.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_VIEW_TYPE, value.name).apply()
    }

    fun setDownloadedMusicViewType(value: LibraryViewType) {
        downloadedMusicViewType.value = value
        prefs.edit().putString(KEY_DOWNLOADED_MUSIC_VIEW_TYPE, value.name).apply()
    }

    fun setHomeRecentsViewType(value: LibraryViewType) {
        homeRecentsViewType.value = value
        prefs.edit().putString(KEY_HOME_RECENTS_VIEW_TYPE, value.name).apply()
    }

    fun setLocalMusicFolderUri(value: String) {
        localMusicFolderUri.value = value
        prefs.edit().putString(KEY_LOCAL_MUSIC_FOLDER_URI, value).apply()
    }

    fun setLocalMusicFolders(values: Set<String>) {
        localMusicFolders.value = values
        // apply(), not commit(): the StateFlow above is already the
        // in-process truth and nothing re-reads these prefs
        // synchronously, so blocking the main thread on the disk write
        // (three of these fire in one Settings tap) bought nothing.
        // The same applies to the local-music setters below.
        prefs.edit().putStringSet(KEY_LOCAL_MUSIC_FOLDERS, values).apply()
    }

    fun setScanAllAudioFolders(enabled: Boolean) {
        scanAllAudioFolders.value = enabled
        prefs.edit().putBoolean(KEY_SCAN_ALL_AUDIO_FOLDERS, enabled).apply()
        if (enabled) {
            // Turning device-wide scanning on is a fresh start for folder
            // visibility, whichever surface flips it (manager row, manager
            // switch, Settings shortcut): previously removed/excluded
            // folders come back. Custom folders and song exclusions are
            // untouched.
            if (removedAudioFolders.value.isNotEmpty()) {
                setRemovedAudioFolders(emptySet())
            }
            if (localMusicExcludedFolders.value.isNotEmpty()) {
                setLocalMusicExcludedFolders(emptySet())
            }
        }
    }

    fun toggleLocalMusicFolder(folderUriOrPath: String) {
        val current = localMusicFolders.value
        val identity = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(folderUriOrPath)
        val existing = current.filter {
            com.music.bitchord.data.LocalMediaRepository.folderIdentityKey(it) == identity
        }
        setLocalMusicFolders(
            if (existing.isNotEmpty()) current - existing.toSet()
            else current + folderUriOrPath,
        )
    }

    fun setLocalMusicCustomFolders(values: Set<String>) {
        localMusicCustomFolders.value = values
        prefs.edit().putStringSet(KEY_LOCAL_MUSIC_CUSTOM_FOLDERS, values).apply()
    }

    /**
     * Add (or re-add) a picked folder. Identity-deduped: re-picking the
     * same folder — e.g. to restore a lost SAF grant — refreshes the
     * existing entry instead of duplicating it, and clears any
     * removed/excluded record for that folder, including legacy
     * name-only records, so delete → re-add restores visibility.
     */
    fun addLocalMusicCustomFolder(uri: String) {
        if (uri.isBlank()) return
        restoreRemovedAudioFolder(uri)
        removeLocalMusicExcludedFolder(uri)

        val identity = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(uri)
        fun Set<String>.withoutIdentity(): Set<String> = filterNot {
            com.music.bitchord.data.LocalMediaRepository.folderIdentityKey(it) == identity
        }.toSet()
        setLocalMusicCustomFolders(localMusicCustomFolders.value.withoutIdentity() + uri)
        setLocalMusicFolders(localMusicFolders.value.withoutIdentity() + uri)
    }

    fun removeLocalMusicFolder(folderUriOrPath: String) {
        val identity = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(folderUriOrPath)
        setLocalMusicFolders(localMusicFolders.value.filterNot {
            com.music.bitchord.data.LocalMediaRepository.folderIdentityKey(it) == identity
        }.toSet())
    }

    fun removeLocalMusicCustomFolder(uri: String) {
        val identity = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(uri)
        setLocalMusicCustomFolders(localMusicCustomFolders.value.filterNot {
            com.music.bitchord.data.LocalMediaRepository.folderIdentityKey(it) == identity
        }.toSet())
        removeLocalMusicFolder(uri)
        if (com.music.bitchord.data.LocalMediaRepository
                .folderIdentityKey(localMusicFolderUri.value) == identity
        ) {
            setLocalMusicFolderUri("")
        }
    }

    fun setLocalMusicSelectedSongs(songs: Set<String>) {
        localMusicSelectedSongs.value = songs
        prefs.edit().putStringSet(KEY_LOCAL_MUSIC_SELECTED_SONGS, songs).apply()
    }

    fun setLocalMusicIndividualFiles(files: Set<String>) {
        setLocalMusicSelectedSongs(files)
    }

    fun addLocalMusicIndividualFiles(uris: Collection<String>) {
        val current = localMusicSelectedSongs.value
        setLocalMusicSelectedSongs(current + uris)
    }

    fun removeLocalMusicIndividualFile(uri: String) {
        val current = localMusicSelectedSongs.value
        setLocalMusicSelectedSongs(current - uri)
    }

    fun setLocalMusicExcludedSongs(songs: Set<String>) {
        localMusicExcludedSongs.value = songs
        prefs.edit().putStringSet(KEY_LOCAL_MUSIC_EXCLUDED_SONGS, songs).apply()
    }

    fun toggleLocalMusicExcludedSong(songIdentifier: String) {
        val current = localMusicExcludedSongs.value
        val updated = if (songIdentifier in current) current - songIdentifier else current + songIdentifier
        setLocalMusicExcludedSongs(updated)
    }

    /**
     * Re-include songs: clear their exclusion and nothing else.
     * Individually selected songs are extra inclusions, not a whitelist,
     * so including a folder track must not enrol it (and every other
     * included track) into the selected set.
     */
    fun includeLocalSongs(identifiers: Collection<String>) {
        // Canonical matching: including the MediaStore copy must clear
        // an exclusion recorded against the SAF copy of the same file
        // (and the reverse), or the checkbox snaps back on refresh.
        val canonicalIds = com.music.bitchord.data.LocalMediaRepository
            .canonicalSongKeys(identifiers)
        val currentExcluded = localMusicExcludedSongs.value
        val kept = currentExcluded.filterNot { entry ->
            com.music.bitchord.data.LocalMediaRepository
                .canonicalSongKey(entry) in canonicalIds
        }.toSet()
        if (kept.size != currentExcluded.size) {
            setLocalMusicExcludedSongs(kept)
        }
    }

    /** Exclude songs; exclusion also drops any individual selection. */
    fun excludeLocalSongs(identifiers: Collection<String>) {
        val idSet = identifiers.toSet()
        setLocalMusicExcludedSongs(localMusicExcludedSongs.value + idSet)
        val canonicalIds = com.music.bitchord.data.LocalMediaRepository
            .canonicalSongKeys(idSet)
        val currentSelected = localMusicSelectedSongs.value
        val keptSelected = currentSelected.filterNot { entry ->
            com.music.bitchord.data.LocalMediaRepository
                .canonicalSongKey(entry) in canonicalIds
        }.toSet()
        if (keptSelected.size != currentSelected.size) {
            setLocalMusicSelectedSongs(keptSelected)
        }
    }

    fun setLocalMusicExcludedFolders(folders: Set<String>) {
        localMusicExcludedFolders.value = folders
        prefs.edit().putStringSet(KEY_LOCAL_MUSIC_EXCLUDED_FOLDERS, folders).apply()
    }

    fun addLocalMusicExcludedFolder(folderPath: String) {
        if (folderPath.isBlank()) return
        val identity = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(folderPath)
        val kept = localMusicExcludedFolders.value.filterNot {
            com.music.bitchord.data.LocalMediaRepository.folderIdentityKey(it) == identity
        }
        setLocalMusicExcludedFolders(kept.toSet() + folderPath)
    }

    fun removeLocalMusicExcludedFolder(folderPath: String) {
        val identity = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(folderPath)
        val displayName = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(folderPath).substringAfterLast('/')
        setLocalMusicExcludedFolders(localMusicExcludedFolders.value.filterNot { entry ->
            com.music.bitchord.data.LocalMediaRepository.folderIdentityKey(entry) == identity ||
                (com.music.bitchord.data.LocalMediaRepository.isNameOnlyFolderEntry(entry) &&
                    entry.trim().lowercase(java.util.Locale.ROOT) == displayName)
        }.toSet())
    }

    fun setRemovedAudioFolders(folders: Set<String>) {
        removedAudioFolders.value = folders
        prefs.edit().putStringSet(KEY_REMOVED_AUDIO_FOLDERS, folders).apply()
    }

    /**
     * Record a removed folder by identity only. The display name is
     * never stored: it would hide every same-named folder elsewhere.
     */
    fun addRemovedAudioFolder(folderPath: String) {
        if (folderPath.isBlank()) return
        val identity = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(folderPath)
        val kept = removedAudioFolders.value.filterNot {
            com.music.bitchord.data.LocalMediaRepository.folderIdentityKey(it) == identity
        }
        setRemovedAudioFolders(kept.toSet() + folderPath)
    }

    /**
     * Un-remove a folder: its identity record plus any legacy name-only
     * record for its name (which no longer blocks anything, but would
     * otherwise linger forever).
     */
    fun restoreRemovedAudioFolder(folderPath: String) {
        val identity = com.music.bitchord.data.LocalMediaRepository
            .folderIdentityKey(folderPath)
        val displayName = identity.substringAfterLast('/')
        setRemovedAudioFolders(removedAudioFolders.value.filterNot { entry ->
            com.music.bitchord.data.LocalMediaRepository.folderIdentityKey(entry) == identity ||
                (com.music.bitchord.data.LocalMediaRepository.isNameOnlyFolderEntry(entry) &&
                    entry.trim().lowercase(java.util.Locale.ROOT) == displayName)
        }.toSet())
    }

    fun runStorageMigrationIfNeeded(context: Context) {
        val current = prefs.getInt(KEY_STORAGE_MIGRATION_VERSION, 0)
        if (current < CURRENT_STORAGE_MIGRATION_VERSION) {
            runCatching {
                // 1. Delete stale no_art files and old local_tracks_index.json
                val thumbDir = java.io.File(context.filesDir, "local_art_thumb")
                java.io.File(thumbDir, "no_art.txt").delete()
                java.io.File(thumbDir, "no_art_v2.marker").delete()
                java.io.File(context.filesDir, "local_tracks_index.json").delete()
                java.io.File(context.cacheDir, "local_tracks_index.json").delete()

                // Excluded songs are deliberately not pruned here: the
                // included-only song list never contains them, so pruning
                // against it (or clearing when it is empty) wiped every
                // live exclusion. Refresh prunes against the discovered
                // list, which does contain excluded tracks.

                storageMigrationVersion.value = CURRENT_STORAGE_MIGRATION_VERSION
                prefs.edit().putInt(KEY_STORAGE_MIGRATION_VERSION, CURRENT_STORAGE_MIGRATION_VERSION).apply()
            }
        }
    }

    fun setWebDavUrl(value: String) {
        val normalized = value.trim().trimEnd('/')
        webdavUrl.value = normalized
        prefs.edit().putString(KEY_WEBDAV_URL, normalized).apply()
        publishWebDavAuth()
    }

    fun setWebDavUsername(value: String) {
        val normalized = value.trim()
        webdavUsername.value = normalized
        prefs.edit().putString(KEY_WEBDAV_USERNAME, normalized).apply()
        publishWebDavAuth()
    }

    /** Writes through to the encrypted store; pass "" to forget. */
    fun setWebDavPassword(value: String) {
        webdavPassword.value = value
        authStore.webdavPassword = value.ifEmpty { null }
        publishWebDavAuth()
    }

    fun clearWebDav() {
        setWebDavUrl("")
        setWebDavUsername("")
        setWebDavPassword("")
    }

    fun setSmbHost(value: String) {
        val normalized = value.trim()
        smbHost.value = normalized
        prefs.edit().putString(KEY_SMB_HOST, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbShare(value: String) {
        val normalized = value.trim().trim('/')
        smbShare.value = normalized
        prefs.edit().putString(KEY_SMB_SHARE, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbBasePath(value: String) {
        val normalized = value.trim().trim('/')
        smbBasePath.value = normalized
        prefs.edit().putString(KEY_SMB_BASE_PATH, normalized).apply()
        publishSmbAuth()
    }

    fun setSmbUsername(value: String) {
        val normalized = value.trim()
        smbUsername.value = normalized
        prefs.edit().putString(KEY_SMB_USERNAME, normalized).apply()
        publishSmbAuth()
    }

    /** Writes through to the encrypted store; pass "" to forget. */
    fun setSmbPassword(value: String) {
        smbPassword.value = value
        authStore.smbPassword = value.ifEmpty { null }
        publishSmbAuth()
    }

    fun clearSmb() {
        setSmbHost("")
        setSmbShare("")
        setSmbBasePath("")
        setSmbUsername("")
        setSmbPassword("")
    }

    private fun publishSmbAuth() {
        if (!this::prefs.isInitialized || !this::authStore.isInitialized) return
        com.music.bitchord.data.smb.SmbAuth.update(
            smbHost.value,
            smbShare.value,
            smbBasePath.value,
            smbUsername.value,
            smbPassword.value,
        )
    }

    private fun publishWebDavAuth() {
        if (!this::prefs.isInitialized || !this::authStore.isInitialized) return
        com.music.bitchord.data.webdav.WebDavAuth.update(
            webdavUrl.value,
            webdavUsername.value,
            webdavPassword.value,
        )
    }

    private fun readLocalMusicSort(key: String): LocalMusicSort =
        prefs.getString(key, null)
            ?.let { saved -> LocalMusicSort.entries.firstOrNull { it.name == saved } }
            ?: LocalMusicSort.TITLE_ASC

    private fun readLibraryViewType(key: String): LibraryViewType =
        prefs.getString(key, null)
            ?.let { saved -> LibraryViewType.entries.firstOrNull { it.name == saved } }
            ?: LibraryViewType.LIST

    /**
     * Pins or unpins [browseId], returning whether it is pinned afterwards.
     *
     * Pinning past [MAX_PINNED_PLAYLISTS] is refused rather than evicting the
     * oldest pin: a silent swap would mean a playlist someone pinned on purpose
     * disappears from the row without them ever having touched it, the moment
     * they pin a sixth. Unpinning always succeeds.
     */
    fun togglePinnedPlaylist(browseId: String): Boolean {
        val current = pinnedPlaylists.value
        val updated = when {
            browseId in current -> current - browseId
            current.size >= MAX_PINNED_PLAYLISTS -> return false
            else -> current + browseId
        }
        pinnedPlaylists.value = updated
        prefs.edit().putString(KEY_PINNED_PLAYLISTS, updated.joinToString(",")).apply()
        return browseId in updated
    }

    private fun readDetailSongSorts(): Map<String, SongSort> =
        prefs.getString(KEY_DETAIL_SONG_SORTS, null)
            ?.split(",")
            ?.mapNotNull { entry ->
                val id = entry.substringBefore('=', "")
                val sort = SongSort.entries.firstOrNull { it.name == entry.substringAfter('=', "") }
                if (id.isBlank() || sort == null) null else id to sort
            }
            ?.toMap()
            ?: emptyMap()

    private fun readPinnedPlaylists(): List<String> {
        val stored = prefs.getString(KEY_PINNED_PLAYLISTS, null) ?: return emptyList()
        return stored.split(",").filter { it.isNotBlank() }
    }

    /** Forgets the account: token and cached profile. */
    fun clearDiscordAccount() {
        setDiscordToken("")
        setDiscordAccount("", "", null)
    }

    // ── Backup ──────────────────────────────────────────────────────────────

    /**
     * Every stored preference, for an export.
     *
     * Read off the preference file wholesale rather than assembled from the
     * flows above, so a setting added in a later build is in the backup the day
     * it is added instead of the day somebody remembers to list it here. What is
     * *left out* is therefore the part worth stating explicitly, and it is
     * [SECRETS]: an export is a file the user is about to put in Drive or a
     * chat, and a scrobbler session key or an API secret in it is a credential
     * that has left the device in plain text. Signing back in after a restore is
     * a minute; a leaked session key is not recoverable at all.
     *
     * The Discord token is not here for the same reason and one more: it never
     * reaches this file. It lives in the encrypted store — see [AuthStore] — and
     * so does the YouTube cookie, which means neither can be exported by
     * accident.
     */
    fun exportPrefs(): Map<String, Any?> {
        if (!this::prefs.isInitialized) return emptyMap()
        return prefs.all.filterKeys { it !in SECRETS && it !in DEVICE_LOCAL }
    }

    /**
     * Replaces the preference file with [values] and re-reads it.
     *
     * A replace, not a merge: a partial restore leaves a device holding half of
     * one configuration and half of another, which is the one outcome nobody
     * asked for. Keys in [SECRETS] survive untouched — they were never in the
     * file being restored from, and clearing them would sign the user out of
     * services the backup has nothing to say about.
     */
    fun importPrefs(values: Map<String, Any?>): Boolean {
        if (!this::prefs.isInitialized) return false
        val existing = prefs.all
        val kept = existing.filterKeys { it in SECRETS || it in DEVICE_LOCAL }
        // A backup file is user-supplied input: an entry whose type does
        // not match what this install already stores under that key would
        // otherwise land in the file and throw ClassCastException from
        // the first typed getter that reads it (in reload() below, or
        // weeks later in a settings screen). Drop those entries; the
        // setting falls back to its default. Keys with nothing stored
        // yet are accepted as-is — on a fresh install most defaults have
        // never been written, and refusing unknown keys would refuse
        // exactly the restore-to-a-new-phone case a backup exists for.
        // That leaves one schema-free blind spot: a wrong-typed value
        // for a not-yet-stored key cannot be detected here. Non-finite
        // floats are dropped outright; no setting here means NaN/Infinity.
        val incoming = values.filterKeys { it !in SECRETS && it !in DEVICE_LOCAL }
            .filter { (key, value) ->
                value != null &&
                    !(value is Float && !value.isFinite()) &&
                    (!existing.containsKey(key) ||
                        existing[key] == null ||
                        hasSamePrefType(existing[key], value))
            }
        val editor = prefs.edit().apply {
            clear()
            (kept + incoming).forEach { (key, value) ->
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is String -> putString(key, value)
                    is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> Unit
                }
            }
        }
        // Commit, not apply: import is one half of a backup restore,
        // and process death between the listening write and an async
        // prefs flush left a half-applied import.
        val committed = editor.commit()
        reload()
        return committed
    }

    /**
     * Whether [incoming] is the same preference type as [existing], by
     * category rather than exact class — a stored string set comes back
     * as whatever Set implementation SharedPreferences chose, and an
     * imported one as a LinkedHashSet, and those are the same type here.
     * Int and Long (and Float) stay distinct: their getters are.
     */
    private fun hasSamePrefType(existing: Any?, incoming: Any?): Boolean = when (existing) {
        is Boolean -> incoming is Boolean
        is Int -> incoming is Int
        is Long -> incoming is Long
        is Float -> incoming is Float
        is String -> incoming is String
        is Set<*> -> incoming is Set<*>
        else -> true
    }

    /**
     * Preferences an export must not carry — credentials, not configuration.
     * See [exportPrefs].
     */
    private val SECRETS = setOf(
        KEY_LISTENBRAINZ_TOKEN,
        KEY_SPOTIFY_SPDC_TOKEN,
        KEY_PAXSENIX_API_KEY,
    )

    /**
     * Preferences that describe *this device* rather than this configuration,
     * and so are neither exported nor overwritten by an import.
     *
     * [Downloads][com.music.bitchord.download.Downloads] keeps its record of
     * what is saved in its own preference file (`umtify_downloads`) now, and
     * that record is a list of files on this phone's storage. These three
     * keys stay listed here as a guard for the two ways they can still show
     * up in this file: a not-yet-migrated install, and an old backup written
     * before the split. Carrying them into a backup would restore a folder
     * full of tracks that are not here; clearing them on import would leave
     * the files on disk with nothing pointing at them, which is worse — the
     * Downloads page would read as empty while the space stayed used.
     */
    private val DEVICE_LOCAL = setOf(
        "downloaded_tracks",
        "downloaded_tracks_metadata",
        "downloaded_collections",
        KEY_LOCAL_MUSIC_FOLDER_URI,
        KEY_LOCAL_MUSIC_FOLDERS,
        KEY_LOCAL_MUSIC_CUSTOM_FOLDERS,
        KEY_SCAN_ALL_AUDIO_FOLDERS,
        KEY_LOCAL_MUSIC_SELECTED_SONGS,
        KEY_LOCAL_MUSIC_EXCLUDED_SONGS,
        KEY_LOCAL_MUSIC_EXCLUDED_FOLDERS,
        KEY_REMOVED_AUDIO_FOLDERS,
        KEY_LAST_VERSION_CODE,
        // One-shot migration marker for THIS install: importing a
        // backup without it (or clearing it on import) would retrigger
        // the Clarity-default migration and rewrite the restored
        // Atmos/Spatial/EQ choices on the next load.
        "studio_master_clarity_default_v1_applied",
        // The Bit-Perfect DSP snapshot describes this device's
        // pre-Bit-Perfect choices; a foreign snapshot restored from a
        // backup would be "restored" over this device's settings when
        // Bit-Perfect is switched off.
        KEY_BP_SNAPSHOT_PRESENT,
        KEY_BP_SNAPSHOT_EQ,
        KEY_BP_SNAPSHOT_CLARITY,
        KEY_BP_SNAPSHOT_SPATIAL,
        KEY_BP_SNAPSHOT_SURROUND,
        KEY_BP_SNAPSHOT_ATMOS,
        KEY_BP_SNAPSHOT_LOUDNESS,
        KEY_BP_SNAPSHOT_SKIP_SILENCE,
        KEY_BP_SNAPSHOT_CROSSFADE,
        KEY_BP_SNAPSHOT_SMART_FADE,
        // The name is only ever the label of the file the listener imported
        // here; the file itself is not in the backup, so restoring the name
        // would leave a row promising a face the new device does not have.
        KEY_CUSTOM_FONT,
        // Premium evidence was proved against the account signed in on
        // this device; a backup must not declare it for another one.
        // The toggle itself is configuration and does travel.
        KEY_YOUTUBE_PREMIUM_EVIDENCE,
    )

    /**
     * The cache's starting size: 200MB, small enough that a first install is
     * not quietly claiming half a gigabyte for audio it may never play. The
     * floor is lower — a listener who wants a 50MB cache gets one, and the
     * evictor trims down to it immediately.
     */
    const val DEFAULT_CACHE_LIMIT_BYTES = 200L * 1024 * 1024
    const val MIN_CACHE_LIMIT_BYTES = 50L * 1024 * 1024
    const val MAX_CACHE_LIMIT_BYTES = 10L * 1024 * 1024 * 1024

    /** The cache limit with no ceiling: only free storage bounds it. */
    const val UNLIMITED_CACHE_LIMIT_BYTES = Long.MAX_VALUE

    const val MIN_LYRICS_OFFSET_MS = -5_000
    const val MAX_LYRICS_OFFSET_MS = 5_000

    /**
     * How far the type and layout multipliers reach either way.
     *
     * 0.80 is about where text stops being worth reading in a list; 1.35 is where
     * a phone-width layout starts breaking instead of growing. Both ends apply to
     * either multiplier, so one row of presets serves both.
     */
    const val MIN_INTERFACE_SCALE = 0.80f
    const val MAX_INTERFACE_SCALE = 1.35f

    const val DEFAULT_UPGRADE_LENGTH_SLACK_SECONDS = 8
    const val MIN_UPGRADE_LENGTH_SLACK_SECONDS = 0
    const val MAX_UPGRADE_LENGTH_SLACK_SECONDS = 10

    const val DEFAULT_STREAM_SEARCH_TIMEOUT_SECONDS = 10
    const val MIN_STREAM_SEARCH_TIMEOUT_SECONDS = 4
    const val MAX_STREAM_SEARCH_TIMEOUT_SECONDS = 15

    private const val DEFAULT_PERFORMANCE_REFRESH_RATE = 120

    private fun normalizePerformanceRefreshRate(value: Int): Int =
        value.takeIf { it in 50..240 } ?: DEFAULT_PERFORMANCE_REFRESH_RATE

    fun normalizeSignatureApiUrl(raw: String): String =
        raw.trim().trimEnd('/').take(500)

    private const val KEY_QUALITY_LEGACY = "audio_quality"
    private const val KEY_QUALITY_WIFI = "audio_quality_wifi"
    private const val KEY_QUALITY_CELLULAR = "audio_quality_cellular"
    private const val KEY_UPGRADE_LENGTH_SLACK_SECONDS = "upgrade_length_slack_seconds"
    private const val KEY_STREAM_SEARCH_TIMEOUT_SECONDS = "stream_search_timeout_seconds"
    private const val KEY_QUALITY_DOWNLOAD = "audio_quality_download"
    private const val KEY_WIFI_ONLY_DOWNLOADS = "wifi_only_downloads"
    private const val KEY_YOUTUBE_PREMIUM_AUDIO = "youtube_premium_audio"
    private const val KEY_YOUTUBE_PREMIUM_EVIDENCE = "youtube_premium_evidence"
    private const val KEY_LOSSLESS = "lossless_audio"
    private const val KEY_CROSSFADE = "crossfade_seconds"
    private const val KEY_SMART_FADE = "smart_fade_enabled"
    private const val KEY_AUTOMIX_PERFORMANCE_MODE = "automix_performance_mode"
    private const val KEY_SKIP_SILENCE = "skip_silence"
    private const val KEY_OUTPUT_PCM_MODE = "output_pcm_mode"
    private const val KEY_PREFER_USB_DAC = "prefer_usb_dac"
    private const val KEY_BIT_PERFECT_MODE = "bit_perfect_mode"
    // Snapshot of the listener's DSP choices taken when Bit-Perfect is enabled,
    // restored when it is disabled (instead of destructively overwriting them).
    private const val KEY_BP_SNAPSHOT_PRESENT = "bp_snapshot_present"
    private const val KEY_BP_SNAPSHOT_EQ = "bp_snapshot_eq_enabled"
    private const val KEY_BP_SNAPSHOT_CLARITY = "bp_snapshot_clarity"
    private const val KEY_BP_SNAPSHOT_SPATIAL = "bp_snapshot_spatial"
    private const val KEY_BP_SNAPSHOT_SURROUND = "bp_snapshot_surround3d"
    private const val KEY_BP_SNAPSHOT_ATMOS = "bp_snapshot_dolby_atmos"
    private const val KEY_BP_SNAPSHOT_LOUDNESS = "bp_snapshot_loudness"
    private const val KEY_BP_SNAPSHOT_SKIP_SILENCE = "bp_snapshot_skip_silence"
    private const val KEY_BP_SNAPSHOT_CROSSFADE = "bp_snapshot_crossfade_seconds"
    private const val KEY_BP_SNAPSHOT_SMART_FADE = "bp_snapshot_smart_fade"
    private const val KEY_LOUDNESS_NORMALIZATION = "loudness_normalization"
    private const val KEY_LOUDNESS_OFF_ON_SPEAKER = "loudness_off_on_speaker"
    private const val KEY_DOLBY_ATMOS = "dolby_atmos"
    private const val KEY_SPATIAL_AUDIO = "spatial_audio"
    private const val KEY_STUDIO_MASTER_CLARITY = "studio_master_clarity"
    private const val KEY_SURROUND_3D = "surround_3d"
    private const val KEY_SURROUND_3D_STRENGTH = "surround_3d_strength"
    private const val KEY_SURROUND_3D_MODE = "surround_3d_mode"
    private const val KEY_SURROUND_3D_CENTER_ANCHOR = "surround_3d_center_anchor"
    private const val KEY_SURROUND_3D_SPEED_SECONDS = "surround_3d_speed_seconds"
    private const val KEY_EQ_ENABLED = "equalizer_enabled"
    private const val KEY_EQ_MODE = "equalizer_mode"
    private const val KEY_EQ_TONE_X = "equalizer_tone_x"
    private const val KEY_EQ_TONE_Y = "equalizer_tone_y"
    private const val KEY_EQ_FOCUSED = "equalizer_focused"
    private const val KEY_EQ_BALANCE = "equalizer_balance"
    private const val KEY_EQ_PREAMP_DB = "equalizer_preamp_db"
    private const val KEY_EQ_PREAMP_DB_DYNAMIC = "equalizer_preamp_db_dynamic"
    private const val KEY_EQ_PREAMP_DB_MANUAL = "equalizer_preamp_db_manual"
    private const val KEY_EQ_PREAMP_DB_PEQ = "equalizer_preamp_db_peq"
    private const val KEY_EQ_BANDS = "equalizer_bands"
    private const val KEY_EQ_CUSTOM_BANDS = "equalizer_custom_bands"
    private const val KEY_EQ_PEQ_PROFILE = "equalizer_peq_profile_json"
    private const val KEY_EQ_PEQ_PRESETS = "equalizer_peq_presets_json"
    private const val KEY_EQ_PEQ_AUTO_MAKEUP = "equalizer_peq_auto_makeup"
    private const val KEY_EQ_PEQ_DIRTY = "equalizer_peq_dirty"

    /** Quiet period before a PEQ band drag's profile persist lands. */
    private const val PEQ_PERSIST_DEBOUNCE_MS = 400L
    private const val KEY_DISABLE_DSP_ON_PHONE_SPEAKER = "disable_dsp_on_phone_speaker"
    private const val KEY_SPEED = "playback_speed"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_AMOLED_BLACK = "amoled_black"
    private const val KEY_SHOW_TIME_OF_DAY_MIXES = "show_time_of_day_mixes"
    private const val KEY_LIKED_PLAYLIST_IDS = "liked_playlist_ids"
    private const val KEY_SAVED_PLAYLISTS = "saved_external_playlists"
    private const val KEY_DYNAMIC_THEME_VARIANT = "dynamic_theme_variant"
    private const val KEY_PLAYER_INTERFACE_STYLE = "player_interface_style"
    private const val KEY_PLAYER_COLOR_VARIANT = "player_color_variant"
    private const val KEY_HAS_DEFAULT_PLAYER_VISUAL_SNAPSHOT = "has_default_player_visual_snapshot"
    private const val KEY_SNAPSHOT_FULL_BLEED_ARTWORK = "snapshot_full_bleed_artwork"
    private const val KEY_SNAPSHOT_ROTATING_BACKGROUND = "snapshot_rotating_background"
    private const val KEY_SNAPSHOT_BEAT_SYNCED_FLUID_MOTION = "snapshot_beat_synced_fluid_motion"
    private const val KEY_SNAPSHOT_LEGACY_MESH_GRADIENT = "snapshot_legacy_mesh_gradient"
    private const val KEY_SNAPSHOT_ANIMATED_CANVAS = "snapshot_animated_canvas"
    private const val KEY_CUSTOM_DYNAMIC_COLORS = "custom_dynamic_colors"
    private const val KEY_REPLAY_GLASS_THEME = "replay_glass_theme"
    private const val KEY_AUTOPLAY = "autoplay"
    private const val KEY_SHUFFLE_ENABLED = "shuffle_enabled"
    private const val KEY_REPEAT_MODE = "repeat_mode"
    private const val KEY_NERD_STATS = "show_nerd_stats"
    private const val KEY_CUSTOM_FONT = "custom_font_name"
    private const val KEY_CACHE_LIMIT = "audio_cache_limit_bytes"
    private const val KEY_REDUCE_ANIMATION = "reduce_animation"
    private const val KEY_ONBOARDING_COMPLETE = "onboarding_complete"
    private const val KEY_HIGH_PERFORMANCE_MODE = "high_performance_mode"
    private const val KEY_PERFORMANCE_REFRESH_RATE = "performance_refresh_rate"
    private const val KEY_STOP_ON_TASK_REMOVED = "stop_on_task_removed"
    private const val KEY_HIDE_VOLUME_BAR = "hide_volume_bar"
    private const val KEY_SHOW_PLAYER_BOTTOM_TOOLBAR = "show_player_bottom_toolbar"
    private const val KEY_SHOW_QUEUE_BUTTON = "show_queue_button"
    private const val KEY_SHOW_SLEEP_TIMER_BUTTON = "show_sleep_timer_button"
    private const val KEY_SHOW_SHUFFLE_BUTTON = "show_shuffle_button"
    private const val KEY_SHOW_LYRICS_BUTTON = "show_lyrics_button"
    private const val KEY_SHOW_REPEAT_BUTTON = "show_repeat_button"
    private const val KEY_SHOW_MORE_BUTTON = "show_more_button"
    private const val KEY_SHOW_EQUALIZER_BUTTON = "show_equalizer_button"
    private const val KEY_HIDE_STATUS_BAR_IN_PLAYER = "hide_status_bar_in_player"
    private const val KEY_HIDE_SONG_STATUS = "hide_song_status"
    private const val KEY_SHOW_QUEUE_HISTORY = "show_queue_history"
    private const val KEY_SWIPE_TO_PLAY_NEXT = "swipe_to_play_next"
    private const val KEY_DONT_REPEAT_SUGGESTIONS = "dont_repeat_suggestions"
    private const val KEY_PREFER_MUSIC_ONLY = "prefer_music_only"
    private const val KEY_SMART_VERSION_ALIGNMENT = "smart_version_alignment"
    private const val KEY_REDUCE_BLUR = "reduce_dynamic_blur"
    private const val KEY_LIQUID_GLASS = "liquid_glass"
    private const val KEY_FONT_SCALE = "font_scale"
    private const val KEY_DISPLAY_SCALE = "display_scale"
    private const val KEY_LYRICS_BLUR = "lyrics_blur"
    private const val KEY_COLOR_SYNCED_FLOATING_LYRICS = "color_synced_floating_lyrics"
    private const val KEY_LYRICS_OFFSET_MS = "lyrics_offset_ms"
    private const val KEY_TRANSLATION_LANGUAGE = "translation_language"
    private const val KEY_ANIMATED_CANVAS = "animated_canvas"
    private const val KEY_CANVAS_OVER_CELLULAR = "canvas_over_cellular"
    private const val KEY_SPOTIFY_CANVAS_AUTO_HIDE = "spotify_canvas_auto_hide"
    private const val KEY_PRIORITIZE_SPOTIFY_CANVAS = "prioritize_spotify_canvas"
    private const val KEY_SIGNATURE_API_ENABLED = "signature_api_enabled"
    private const val KEY_SIGNATURE_API_URL = "signature_api_url"
    private const val KEY_FULL_BLEED_ARTWORK = "full_bleed_artwork"
    private const val KEY_LEGACY_MESH_GRADIENT = "legacy_mesh_gradient"
    private const val KEY_LAST_PLAYER_SCREEN = "last_player_screen"
    private const val KEY_SYNCED_LYRICS = "synced_lyrics"
    private const val KEY_LYRICS_SOURCES = "lyrics_sources"
    private const val KEY_LYRICS_SOURCES_SEEN = "lyrics_sources_seen"
    private const val KEY_LYRICS_SOURCE_ORDER = "lyrics_source_order"
    private const val KEY_EXPLORE_CARD_ORDER = "explore_card_order"
    private const val KEY_HOME_CATEGORY_AFFINITY = "home_category_affinity"
    private const val KEY_PRIORITIZE_SYLLABLE_SYNC = "prioritize_syllable_sync"
    private const val KEY_PAXSENIX_API_KEY = "paxsenix_api_key"
    private const val KEY_FILTER_NON_MUSIC_AUDIO = "filter_non_music_audio"
    private const val KEY_SHOW_CACHE_FOLDER = "show_cache_folder"
    private const val KEY_OFFLINE_MODE = "offline_mode_enabled"
    private const val KEY_MANUAL_OFFLINE_MODE = "manual_offline_mode"
    private const val KEY_CUSTOM_HOME_CATEGORY_ORDER = "custom_home_category_order"
    private const val KEY_LOCAL_MUSIC_SORT = "local_music_sort"
    private const val KEY_DOWNLOADED_MUSIC_SORT = "downloaded_music_sort"
    private const val KEY_LIBRARY_SORT = "library_sort"
    private const val KEY_DETAIL_SONG_SORTS = "detail_song_sorts"
    private const val KEY_LOCAL_MUSIC_VIEW_TYPE = "local_music_view_type"
    private const val KEY_DOWNLOADED_MUSIC_VIEW_TYPE = "downloaded_music_view_type"
    private const val KEY_HOME_RECENTS_VIEW_TYPE = "home_recents_view_type"
    private const val KEY_LOCAL_MUSIC_FOLDER_URI = "local_music_folder_uri"
    private const val KEY_LOCAL_MUSIC_FOLDERS = "local_music_folders"
    private const val KEY_LOCAL_MUSIC_CUSTOM_FOLDERS = "local_music_custom_folders"
    private const val KEY_SCAN_ALL_AUDIO_FOLDERS = "scan_all_audio_folders"
    private const val KEY_LOCAL_MUSIC_SELECTED_SONGS = "local_music_selected_songs"
    private const val KEY_LOCAL_MUSIC_EXCLUDED_SONGS = "local_music_excluded_songs"
    private const val KEY_LOCAL_MUSIC_EXCLUDED_FOLDERS = "local_music_excluded_folders"
    private const val KEY_REMOVED_AUDIO_FOLDERS = "removed_audio_folders"
    private const val KEY_STORAGE_MIGRATION_VERSION = "storage_migration_version"
    private const val KEY_WEBDAV_URL = "webdav_url"
    private const val KEY_WEBDAV_USERNAME = "webdav_username"
    private const val KEY_SMB_HOST = "smb_host"
    private const val KEY_SMB_SHARE = "smb_share"
    private const val KEY_SMB_BASE_PATH = "smb_base_path"
    private const val KEY_SMB_USERNAME = "smb_username"
    private const val KEY_PINNED_PLAYLISTS = "pinned_playlists"

    private const val KEY_LISTENBRAINZ_ENABLED = "listenbrainz_enabled"
    private const val KEY_LISTENBRAINZ_TOKEN = "listenbrainz_token"
    private const val KEY_LISTENBRAINZ_PRIMARY_ARTIST_ONLY = "listenbrainz_primary_artist_only"
    private const val KEY_SPOTIFY_SPDC_TOKEN = "spotify_spdc_token"

    private const val KEY_DISCORD_USERNAME = "discord_username"
    private const val KEY_DISCORD_NAME = "discord_name"
    private const val KEY_DISCORD_AVATAR = "discord_avatar"
    private const val KEY_DISCORD_RPC_ENABLED = "discord_rpc_enabled"
    private const val KEY_DISCORD_USE_DETAILS = "discord_use_details"
    private const val KEY_DISCORD_SHOW_AUDIO_QUALITY = "discord_show_audio_quality"
    private const val KEY_DISCORD_ADVANCED_MODE = "discord_advanced_mode"
    private const val KEY_DISCORD_STATUS = "discord_status"
    private const val KEY_DISCORD_ACTIVITY_TYPE = "discord_activity_type"
    private const val KEY_DISCORD_ACTIVITY_NAME = "discord_activity_name"
    private const val KEY_DISCORD_BUTTON_1_TEXT = "discord_button_1_text"
    private const val KEY_DISCORD_BUTTON_1_VISIBLE = "discord_button_1_visible"
    private const val KEY_DISCORD_BUTTON_2_TEXT = "discord_button_2_text"
    private const val KEY_DISCORD_BUTTON_2_VISIBLE = "discord_button_2_visible"
    private const val KEY_DISCORD_INFO_DISMISSED = "discord_info_dismissed"
    private const val KEY_LAST_VERSION_CODE = "last_version_code"

    private const val KEY_ENABLE_YOUTUBE_MUSIC = "enable_youtube_music"
    private const val KEY_ENABLE_INTERNET_ARCHIVE_LOSSLESS = "enable_internet_archive_lossless"
    private const val KEY_ENABLE_JAMENDO_LOSSLESS = "enable_jamendo_lossless"
    private const val KEY_JAMENDO_CLIENT_ID = "jamendo_client_id"

    private const val KEY_ENABLE_LOSSLESS_STREAMING = "enable_lossless_streaming"
    private const val KEY_LOSSLESS_QUALITY_TIER = "lossless_quality_tier"
    private const val KEY_CUSTOM_LOSSLESS_ENDPOINT = "custom_lossless_endpoint"
}




/** Newline-joined Explore card order; titles may contain commas. */
internal fun encodeExploreCardOrder(value: List<String>): String =
    value.map { it.replace("\n", " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")

/**
 * Reads the newline form, and the legacy comma form written before it
 * (a stored value with no newline). Legacy titles that contained a
 * comma were already split by the old encoding; nothing can recover
 * those, but every other saved order survives the switch.
 */
internal fun decodeExploreCardOrder(stored: String?): List<String> {
    if (stored.isNullOrBlank()) return emptyList()
    val separator = if ('\n' in stored) "\n" else ","
    return stored.split(separator).map { it.trim() }.filter { it.isNotEmpty() }
}
