/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon), GPL-3.0.
 */
package com.music.bitchord.extensions

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.sources.SourceHealthTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
data class InstalledExtension(
    val id: String,
    val manifest: Manifest,
    val grantedKeys: Set<String>,
    val audioEnabled: Boolean = true,
    val downloadEnabled: Boolean = true,
    /** Master switch for every hook, not just audio/download. Older stored entries decode as enabled. */
    val enabled: Boolean = true,
    val order: Int = 0,
    val sha256: String = "",
    val sourceUrl: String? = null,
    /** Repository slug (`owner/name`, `gitlab:…`, `codeberg:…`) when installed from discovery. */
    val originRepo: String? = null,
    val installedAtMs: Long = System.currentTimeMillis(),
) {
    val hasAudioSource: Boolean get() = manifest.declares(Action.AUDIO_SOURCE)
    val hasDownloadSource: Boolean get() = manifest.declares(Action.DOWNLOAD_SOURCE)
    val hasLyrics: Boolean get() = manifest.declares(Action.LYRICS_PROVIDE)

    /** Whether the sandbox may run at all; audio/download keep their own sub-toggles. */
    val isAnyEnabled: Boolean get() = enabled
}

data class PendingExtensionInstall(
    val pkg: ExtensionPackage,
    val sourceUrl: String? = null,
    val replacesExisting: Boolean = false,
    val originRepo: String? = null,
) {
    /** Actions this package needs that UMtify cannot run yet (P1), for an honest install prompt. */
    val unportedActions: List<Action> get() = pkg.manifest.actionSet().filter { it in UNPORTED_ACTIONS }

    companion object {
        // Audio-only policy (2026-12-26): playback events/control and
        // the home/menu/player/trackinfo blocks were removed with
        // Patch B machinery, so hybrid audio extensions declaring
        // them are badged honestly again. Qobuz lyrics stays wired.
        // Search results, webview pages, ui.style and attestation
        // remain genuinely unported. Website sign-in (webview.auth)
        // is ported since 2027-01-01: the verify WebView host runs
        // the extension's own challenge and the script exchanges
        // the grant for a session, so it is not badged unported.
        val UNPORTED_ACTIONS: Set<Action> = setOf(
            Action.PLAYBACK_EVENTS, Action.PLAYBACK_CONTROL,
            Action.HOME_SECTIONS, Action.MENU_ITEMS,
            Action.PLAYER_BUTTONS, Action.TRACKINFO_PROVIDE,
            Action.LYRICS_ROMANIZE,
            Action.SEARCH_PROVIDE, Action.WEBVIEW_PAGE,
            Action.UI_STYLE, Action.ATTEST,
        )
    }
}

/**
 * Manages third-party Orpheon-compatible sandboxed extensions:
 *  - Installs from local `.zip` files or URLs into app-private storage (`filesDir/extensions/<id>/`).
 *  - Persists metadata, granted permissions, order, and audio/download ON/OFF toggles.
 *  - Lazily starts and reuses [ExtensionRuntime] instances and closes disabled/uninstalled ones.
 */
object ExtensionManager {
    private const val TAG = "ExtensionManager"

    /** Codecs lane diagnostics may honestly call lossy. */
    private val KNOWN_LOSSY_CODECS = setOf(
        "aac", "mp3", "opus", "vorbis", "eac3", "m4a", "mp4",
        "mp4a", "ogg", "wma",
    )
    /**
     * Late lane answers from a streaming race that settled on a
     * fast verified lossless: the remaining enabled lanes are
     * never cancelled for the winner (standing decision — query
     * every enabled source in parallel, never skip because a
     * fast source returned); they finish in the background and
     * their answers land here for the picker/next ask, keyed by
     * extension+hook+track, short TTL (signed URLs age).
     */
    private val lateLaneOuts =
        java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<String>>>()

    private fun takeLateLaneOuts(key: String): List<String> {
        val entry = lateLaneOuts.remove(key) ?: return emptyList()
        return if (System.currentTimeMillis() - entry.first < 10 * 60_000L) {
            entry.second
        } else {
            emptyList()
        }
    }

    /**
     * Per-track lossless outcome caches (see [LosslessQueryPolicy]):
     * picker, stream start and upgrade for one track share one ask
     * per extension instead of re-walking every provider per hook
     * per open — the volume that tripped the Qobuz proxy's
     * 14-searches/min per-network limit after a few songs.
     */
    private val audioOutcomeCache =
        LosslessQueryPolicy.Store<Pair<AudioStream?, String?>>()
    private val downloadOutcomeCache =
        LosslessQueryPolicy.Store<Pair<List<DownloadFile>, String?>>()
    private val audioInFlight =
        ConcurrentHashMap<String, Deferred<Pair<AudioStream?, String?>>>()
    private val downloadInFlight =
        ConcurrentHashMap<String, Deferred<Pair<List<DownloadFile>, String?>>>()

    /**
     * One gate per extension+track+quality across BOTH hooks.
     * The JS thread is serial anyway; without this, picker and
     * upgrade asking audio+download concurrently both missed
     * the cache and both walked the same catalogue upstream
     * twice (the arcod 429 amplification). The second hook
     * waits, rechecks the caches, and derives from the first
     * hook's answer instead of re-asking.
     */
    private val hookGates = ConcurrentHashMap<String, Mutex>()

    private fun hookGate(key: String): Mutex =
        hookGates.computeIfAbsent(key) { Mutex() }

    /**
     * Bounded gate cleanup: removing a gate the moment it
     * unlocks races a waiter already queued on that instance
     * against a new caller minting a second gate for the same
     * key (two concurrent asks, the amplification the gate
     * exists to stop). Gates are only swept once the map is
     * large, and only while unlocked.
     */
    private fun sweepHookGates() {
        if (hookGates.size <= 256) return
        hookGates.entries.removeIf { !it.value.isLocked }
    }

    /**
     * Asks whose caller gave up (budget timeout or cancel)
     * while the detached single-flight walk kept running.
     * Such a walk may still cache a positive answer (proof
     * the picker and the next attempt can use), but its
     * negative/lossy-only outcome was truncated by a budget
     * the caller already abandoned and must not poison the
     * outcome cache against the next, stronger ask.
     */
    private val abandonedAsks = ConcurrentHashMap.newKeySet<String>()

    /**
     * Backstop past a caller's own budget for the cross-hook
     * gate: the caller's budget stays the primary bound,
     * this only stops a gate holder (slow probe tail, hung
     * walk) from wedging every later ask for the track
     * indefinitely. Generous on purpose — cancelling a
     * holder mid-probe to enforce a budget the caller
     * already enforces would truncate picker proof.
     */
    private const val GATE_TIMEOUT_GRACE_MS = 15_000L

    /** Extension id -> (bench until ms, exact provider reason). */
    private val rateLimitBench = ConcurrentHashMap<String, Pair<Long, String>>()

    /**
     * Outcome-cache / single-flight identity: extension +
     * quality + cleaned title/artist. The track hint is
     * deliberately absent: the picker carries the song
     * videoId and playback the mediaId for the same
     * recording, so keying on it split one track into two
     * entries and a picker FLAC proof neither shared with
     * nor cleared playback's negative entry (P0-2,
     * 2027-01-02). Duration is absent for the same reason:
     * the picker rounds the catalogue runtime and playback
     * reports the decoder's, and a 1s difference split the
     * entry exactly as the hint did — picker proof sat in
     * one entry while playback re-asked (or read its own
     * negative) in another. A genuinely different cut of
     * the same title/artist is kept out by
     * [cachedDurationCompatible] on every positive reuse
     * plus the identity/audition duration gates downstream,
     * not by fragmenting the key. Title/artist arrive
     * already cleaned by the callers that build [TrackInfo]
     * for the lossless hunt; only case and whitespace are
     * folded here, never characters, so distinct titles in
     * any script stay distinct.
     */
    internal fun losslessCacheKey(
        ext: InstalledExtension,
        track: TrackInfo,
        quality: String,
    ): String = listOf(
        ext.id, quality,
        normalizeKeyText(track.title),
        normalizeKeyText(track.artist),
    ).joinToString("|")

    /**
     * Cross-hook gate identity: one extension + one track,
     * quality deliberately absent. A `cd` ask and a
     * `hi-res` ask walk the same catalogue upstream; keying
     * the gate on quality let picker (hi-res) and playback
     * (cd) run both walks concurrently and double-spend
     * the provider budget the gate exists to bound. The
     * second ask now waits, then derives from the first
     * ask's outcome (alt-quality cross-read) instead.
     */
    internal fun losslessGateKey(
        ext: InstalledExtension,
        track: TrackInfo,
    ): String = listOf(
        ext.id,
        normalizeKeyText(track.title),
        normalizeKeyText(track.artist),
    ).joinToString("|")

    /**
     * Whether a cached candidate may serve [track] now that
     * duration is not in the cache key: an unstated
     * candidate duration is compatible (identity was
     * verified when it was cached, and the audition
     * measures the real file), a stated one must sit
     * within the severe-mismatch bar of the track's
     * runtime or it is a different cut sharing a title.
     */
    internal fun cachedDurationCompatible(
        candidateDurationMs: Long?,
        track: TrackInfo,
    ): Boolean {
        val candidate = candidateDurationMs?.takeIf { it > 0 }
            ?: return true
        if (track.durationMs <= 0) return true
        return kotlin.math.abs(candidate - track.durationMs) <=
            15_000L
    }

    private fun normalizeKeyText(text: String): String =
        text.trim().lowercase(java.util.Locale.ROOT)
            .replace(Regex("\\s+"), " ")

    /** Codecs that state lossless without a depth claim. */
    private val LOSSLESS_CODECS = setOf(
        "flac", "dash-flac", "alac", "wav", "lossless",
    )

    /**
     * Whether a stated format is lossless AND inside the
     * tier [quality] asked for: plain Lossless (`cd`, and
     * `small`) is stated 16-bit at CD rates only, mirroring
     * the playback tier gate (unstated depth/rate allowed,
     * stated past 16-bit or 48kHz refused); Hi-Res allows
     * every lossless depth. A known-lossy codec claiming a
     * bit depth is never lossless.
     */
    internal fun isTierCorrectLossless(
        codec: String?,
        bitDepth: Int?,
        sampleRate: Int?,
        quality: String,
    ): Boolean {
        val clean = codec?.lowercase(java.util.Locale.ROOT)
        val lossless = clean in LOSSLESS_CODECS ||
            (clean !in KNOWN_LOSSY_CODECS && (bitDepth ?: 0) >= 16)
        if (!lossless) return false
        if (quality == "hi-res") return true
        return (bitDepth ?: 16) <= 16 &&
            (sampleRate ?: 44_100) <= 48_000
    }

    /**
     * Candidate preference inside one answer: 0 = the tier
     * the listener selected (16-bit at `cd`, stated past
     * 16-bit at `hi-res`), 1 = other lossless (the 24-bit
     * file a `cd` ask must not settle on while a 16-bit
     * lane exists, the 16-bit fallback at `hi-res`),
     * 2 = lossy or unknown.
     */
    internal fun candidateTierRank(
        codec: String?,
        bitDepth: Int?,
        sampleRate: Int?,
        quality: String,
    ): Int {
        val clean = codec?.lowercase(java.util.Locale.ROOT)
        val lossless = clean in LOSSLESS_CODECS ||
            (clean !in KNOWN_LOSSY_CODECS && (bitDepth ?: 0) >= 16)
        if (!lossless) return 2
        return if (quality == "hi-res") {
            if ((bitDepth ?: 0) > 16) 0 else 1
        } else if (
            (bitDepth ?: 16) <= 16 && (sampleRate ?: 44_100) <= 48_000
        ) {
            0
        } else {
            1
        }
    }

    /** How one lossless-hunt hook ask runs its provider lanes. */
    internal data class LosslessHookAsk(
        val collectAllLanes: Boolean,
        val explicitProbe: Boolean,
        /**
         * Playback download-hook only: a tier-valid verified
         * FLAC lane answer is emitted at once while the
         * remaining lanes keep running in the background
         * (their answers merge into the outcome cache for
         * the picker/next ask). Collect-all held that FLAC
         * hostage to the slowest lane (~14s) even though
         * playback needs one file to audition, not the
         * union — the picker, which lists the union, still
         * collects every lane before answering.
         */
        val emitEarlyTierWin: Boolean = false,
    )

    /**
     * Playback Stage 2 asks extensions exactly as strongly
     * as the picker (P0-2): the download hook collects every
     * lane and unions every file on both paths, and both
     * hooks probe through a dead-host circuit bench. The
     * audio hook returns one stream, so it keeps the
     * tier-correct verified early win on both paths and
     * collects every lane whenever no such winner exists;
     * collecting past a tier-correct verified FLAC would
     * only delay the swap for fallbacks this hook cannot
     * return. [explicitAsk] (picker/manual) is retained for
     * cache-read semantics and call-site clarity; it no
     * longer demotes a playback ask.
     *
     * Bench safety: explicit probe never pierces a 429
     * bench — [HostCircuitBreaker] refuses the probe while
     * an http-429 bench is open, and the rate-limit bench
     * check in the locked asks runs before any ask on both
     * paths. The probe lease also admits one probe
     * invocation per host at a time, and the cross-hook
     * single-flight plus outcome cache still bound volume:
     * parity changes which lanes answer, not how often the
     * catalogue is walked.
     */
    internal fun losslessHookAsk(
        explicitAsk: Boolean,
        downloadHook: Boolean,
    ): LosslessHookAsk = LosslessHookAsk(
        collectAllLanes = downloadHook,
        explicitProbe = true,
        emitEarlyTierWin = downloadHook && !explicitAsk,
    )

    /**
     * Whether an own-hook cached outcome may be served
     * as-is. A positive proof always serves. A negative or
     * rate-limited entry serves a playback ask (volume
     * guard) but never an explicit picker/manual ask: the
     * explicit ask re-queries, which is also the only way
     * picker proof can replace a playback-era negative.
     * The 429 bench check still runs before that re-ask.
     */
    internal fun servesOwnCachedOutcome(
        kind: LosslessQueryPolicy.Kind,
        explicitAsk: Boolean,
    ): Boolean =
        kind == LosslessQueryPolicy.Kind.POSITIVE || !explicitAsk

    /**
     * A cross-hook positive proof beats an own-hook
     * negative: picker success on one hook invalidates the
     * other hook's cached none/lossy-only for the same
     * track and extension instead of the negative being
     * read first and the proof never reached.
     */
    internal fun crossPositiveBeatsOwn(
        ownKind: LosslessQueryPolicy.Kind?,
        crossKind: LosslessQueryPolicy.Kind?,
    ): Boolean =
        crossKind == LosslessQueryPolicy.Kind.POSITIVE &&
            ownKind != LosslessQueryPolicy.Kind.POSITIVE

    /**
     * Whether a finished walk may write the outcome cache.
     * A non-positive outcome never overwrites a positive
     * proof: a detached playback walk finishing after the
     * picker proved FLAC must not clobber that proof with
     * its stale negative. An abandoned walk (caller gave
     * up) caches only a positive.
     */
    internal fun shouldCacheOutcome(
        existingKind: LosslessQueryPolicy.Kind?,
        newKind: LosslessQueryPolicy.Kind,
        abandoned: Boolean,
    ): Boolean = when {
        newKind == LosslessQueryPolicy.Kind.POSITIVE -> true
        abandoned -> false
        existingKind == LosslessQueryPolicy.Kind.POSITIVE -> false
        else -> true
    }

    /**
     * Drops every cached outcome for [track] (both hooks,
     * both qualities, late lanes) so the next ask
     * re-resolves a fresh signed URL. Called when an
     * audition is refused with 401/403/410/429: the cached
     * positive otherwise re-serves the same dead URL for
     * its whole TTL and no fresh resolution ever happens.
     */
    fun invalidateLosslessOutcomes(track: TrackInfo) {
        for (ext in installed.value) {
            for (quality in listOf("cd", "hi-res")) {
                val key = losslessCacheKey(ext, track, quality)
                audioOutcomeCache.remove(key)
                downloadOutcomeCache.remove(key)
                lateLaneOuts.remove("audio|$key")
                lateLaneOuts.remove("download|$key")
            }
        }
    }

    private fun rateLimitReason(ext: InstalledExtension): String? {
        val (untilMs, reason) = rateLimitBench[ext.id] ?: return null
        val leftMs = untilMs - System.currentTimeMillis()
        if (leftMs <= 0) {
            rateLimitBench.remove(ext.id)
            return null
        }
        return "none (rate limited by provider, retry in " +
            "${(leftMs + 999) / 1000}s: $reason)"
    }

    private fun noteRateLimit(ext: InstalledExtension, reason: String?) {
        if (reason == null) return
        if (LosslessQueryPolicy.classify(false, false, reason) ==
            LosslessQueryPolicy.Kind.RATE_LIMITED
        ) {
            val bench = (System.currentTimeMillis() +
                LosslessQueryPolicy.RATE_LIMIT_TTL_MS) to reason
            rateLimitBench[ext.id] = bench
            // Lossless FLAC's internal Qobuz lane and the
            // Qobuz extension walk the same arcod.xyz
            // upstream and share its 14-searches/min budget:
            // a 429 through one benches the other too.
            for (sibling in SHARED_UPSTREAM_SIBLINGS[ext.id].orEmpty()) {
                rateLimitBench[sibling] = bench
            }
        }
    }

    private const val QOBUZ_ID = "io.github.you.qobuz"
    private val SHARED_UPSTREAM_SIBLINGS: Map<String, List<String>> =
        mapOf(
            QOBUZ_ID to listOf(LOSSLESS_FLAC_ID),
            LOSSLESS_FLAC_ID to listOf(QOBUZ_ID),
        )
    private const val PREFS_NAME = "umtify_extensions"
    private const val PREFS_PLAIN = "umtify_extensions_plain"
    private const val KEY_INSTALLED = "installed_extensions"
    private const val KEY_UNINSTALLED_BUNDLED = "uninstalled_bundled_extensions"
    private const val KEY_BUNDLED_SEED_VERSION = "bundled_seed_version_code"
    private const val KEY_REPOSITORIES = "extension_repositories"
    private const val KEY_LOSSLESS_LEG_RESET_V1 = "lossless_flac_leg_reset_v1"
    private const val KEY_LOSSLESS_LEG_RESET_V2 = "lossless_flac_leg_reset_v2"
    private const val SECRET_PREFIX = "ext_secret:"
    private const val MAX_INDEX_BYTES = 1024 * 1024

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var rootDir: File

    private val _installed = MutableStateFlow<List<InstalledExtension>>(emptyList())
    val installed: StateFlow<List<InstalledExtension>> = _installed.asStateFlow()
    private val uninstalledBundledIds = ConcurrentHashMap.newKeySet<String>()

    private val runtimes = ConcurrentHashMap<String, ExtensionRuntime>()

    /** Dead-host circuit breaker shared by main runtimes and race lanes. */
    private val circuitBreaker = HostCircuitBreaker()
    private val storages = ConcurrentHashMap<String, FileStorage>()
    private val settingsStores = ConcurrentHashMap<String, FileStorage>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** This UMtify's versionName, for `minAppVersion`; set in [init]. */
    @Volatile var appVersion: String = "1.0"
        private set

    private val _repositories = MutableStateFlow<List<String>>(emptyList())
    /** User-added repository index URLs, in the order added (official index is added by [ExtensionStore]). */
    val repositories: StateFlow<List<String>> = _repositories.asStateFlow()
    /**
     * One start lock per extension id. The single global lock this
     * replaces held across script read + compile + load for ALL
     * extensions, so one slow first start (up to the compile/load
     * budgets) blocked every other extension's first query despite
     * parallel dispatch. Lock ordering: at most one per-extension
     * lock is ever held, and no other lock is taken inside it
     * (closeRuntime is lock-free), so there is no ordering to
     * deadlock on.
     */
    private val runtimeLocks = ConcurrentHashMap<String, Any>()

    /** Fault quarantine per extension id — see [RuntimeQuarantine]. */
    private val quarantine =
        ConcurrentHashMap<String, RuntimeQuarantine.Record>()

    /** Why the last start attempt for an id failed, for diagnostics. */
    private val startErrors = ConcurrentHashMap<String, String>()

    private val _lyricsDiagnostics =
        MutableStateFlow<List<LyricsDiagnostic>>(emptyList())

    /**
     * Per-extension lyrics-hook outcomes from the most recent
     * lyrics query, timestamped. Lyrics failures used to be
     * log-only; the extension detail sheet renders the fresh
     * outcome for that extension (clearable), instead of a stale
     * line above both Store tabs indefinitely.
     */
    val lyricsDiagnostics: StateFlow<List<LyricsDiagnostic>> =
        _lyricsDiagnostics.asStateFlow()

    /** Clears one extension's lyrics diagnostic from the detail sheet. */
    fun clearLyricsDiagnostic(extensionId: String) {
        _lyricsDiagnostics.value =
            LyricsDiagnostic.cleared(_lyricsDiagnostics.value, extensionId)
    }

    private val _health =
        MutableStateFlow<Map<String, ExtensionHealth>>(emptyMap())

    /** Per-extension last error / quarantine state for the detail sheet. */
    val health: StateFlow<Map<String, ExtensionHealth>> =
        _health.asStateFlow()

    /** Recomputes one extension's health (detail sheet entry). */
    fun refreshHealth(id: String) {
        val record = quarantine[id]
        val snapshot = ExtensionHealth.of(
            quarantineReason = record?.reason,
            retryAtMs = record?.retryAtMs ?: 0L,
            startError = startErrors[id],
            runtimeError = runtimes[id]?.lastError ?: runtimes[id]?.faulted,
            nowMs = System.currentTimeMillis(),
        )
        _health.value = _health.value + (id to snapshot)
    }

    private val mediaHttp = ExtensionMediaHttp(log = { Log.d(TAG, it) })

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        ExtensionAuthHost.attach(appContext)
        rootDir = File(appContext.filesDir, "extensions").apply { mkdirs() }
        prefs = EncryptedPrefs.open(appContext, PREFS_NAME, PREFS_PLAIN)
        uninstalledBundledIds.clear()
        prefs.getStringSet(KEY_UNINSTALLED_BUNDLED, null)?.let { uninstalledBundledIds.addAll(it) }
        appVersion = com.music.bitchord.BuildConfig.VERSION_NAME.takeIf { it.isNotBlank() } ?: "1.0"
        _repositories.value = prefs.getString(KEY_REPOSITORIES, null)?.let { raw ->
            runCatching { ExtJson.decodeFromString(ListSerializer(String.serializer()), raw) }.getOrDefault(emptyList())
        }.orEmpty()
        val stored = prefs.getString(KEY_INSTALLED, null)?.let(::decodeStored) ?: emptyList()
        val valid = stored.filter { ext ->
            val dir = extensionDir(ext.id)
            File(dir, ext.manifest.main).isFile
        }.sortedBy { it.order }
        _installed.value = valid
        // Persisted verified state is kept: website verification
        // returned 2027-01-01, so wiping it here would force a
        // re-verify on every startup.
        removeNonAudioInstalled()
        loadCircuitBreaker()
        resetLosslessFlacLegsOnce()
        resetLosslessFlacLegsV2()
    }

    /**
     * Audio-only migration (2026-12-26, user decision):
     * installed extensions without an audio/download source
     * (Fresh Home, Never Play, Last.fm, Lyrics Romanizer) and
     * the removed old FLAC Bridge Multi package are completely
     * uninstalled, data and sessions included. Idempotent:
     * once gone they stay gone, and the install gate refuses
     * them back. Audio extensions and their data/settings are
     * untouched. Removed packages (Echo FLAC Bridge, Solid
     * Source, Ima-flow since the 2027-01-01 device audit)
     * are purged here via Manifest's removed sets. A failure
     * removing one must not block
     * startup or the others.
     */
    /** Ids the migration removes; installable audio hybrids stay. */
    internal const val LOSSLESS_FLAC_ID = "audio.lossless.flac"
    internal const val LOSSLESS_DEFAULT_PRIORITY =
        "netease,tidal,qobuz,deezer,qobuz_backup,jiosaavn,qqmusic,amazon,youtube"
    internal const val LOSSLESS_TIDAL_FIRST_PRIORITY =
        "tidal,netease,qobuz,deezer,qobuz_backup,jiosaavn,qqmusic,amazon,youtube"

    /**
     * The reordered priority JSON to store, or null to leave the
     * stored value alone. Only the exact shipped default (stored
     * as JSON text, quoted) is rewritten and an absent value is
     * seeded tidal-first (the manifest/script fallback order is
     * the same dead-first list); a customized order is preserved.
     */
    internal fun reorderedLosslessPriority(storedJson: String?): String? =
        when (storedJson?.trim()) {
            null -> "\"" + LOSSLESS_TIDAL_FIRST_PRIORITY + "\""
            "\"" + LOSSLESS_DEFAULT_PRIORITY + "\"" ->
                "\"" + LOSSLESS_TIDAL_FIRST_PRIORITY + "\""
            else -> null
        }

    internal fun removableInstalledIds(
        installed: List<InstalledExtension>,
    ): List<String> = installed
        .filterNot { it.manifest.isInstallableAudioExtension() }
        .map { it.id }

    private fun removeNonAudioInstalled() {
        val doomed = removableInstalledIds(_installed.value).toSet()
        _installed.value
            .filter { it.id in doomed }
            .forEach { ext ->
                runCatching { uninstallBlocking(ext.id) }
                    .onFailure { Log.w(TAG, "audio-only removal failed for ${ext.id}", it) }
            }
    }

    /**
     * One-time Lossless FLAC leg reset (2026-12-26). Measured from
     * the sandbox that day: the NetEase leg's GDStudio endpoint
     * times out at 12s (dead), Monochrome search answers in ~3s
     * after a redirect, and qobuz_backup's host is disabled
     * (HTTP 402). The script walks providers sequentially in its
     * stored priority order, so the dead first leg ate the budget
     * and stale cooldowns from the timeout era kept legs benched.
     * Once only: clear the script's cooldown map (its own clear
     * button removes the same key) and, only when the stored
     * priority is still the shipped default, move tidal
     * (Monochrome) ahead of netease. A customized order and every
     * other stored value are preserved.
     */
    private fun resetLosslessFlacLegsOnce() {
        if (prefs.getBoolean(KEY_LOSSLESS_LEG_RESET_V1, false)) return
        runCatching {
            val id = LOSSLESS_FLAC_ID
            if (_installed.value.any { it.id == id }) {
                storages.computeIfAbsent(id) {
                    FileStorage(File(extensionDir(id), "storage.json"))
                }.remove("health.cooldowns")
                val settings = settingsStore(id)
                val stored = settings.get("audio_priority")
                val reordered = reorderedLosslessPriority(stored)
                if (reordered != null) settings.set("audio_priority", reordered)
            }
            prefs.edit().putBoolean(KEY_LOSSLESS_LEG_RESET_V1, true).apply()
        }.onFailure {
            Log.w(TAG, "Lossless FLAC leg reset failed", it)
        }
    }

    private fun extensionDir(id: String): File = File(rootDir, id.replace(Regex("[^a-zA-Z0-9._-]"), "_"))

    private fun decodeStored(raw: String): List<InstalledExtension> =
        runCatching { ExtJson.decodeFromString(ListSerializer(InstalledExtension.serializer()), raw) }
            .getOrDefault(emptyList())

    private fun persist(list: List<InstalledExtension>) {
        val sorted = list.mapIndexed { idx, item -> item.copy(order = idx) }
        _installed.value = sorted
        if (::prefs.isInitialized) {
            prefs.edit()
                .putString(KEY_INSTALLED, ExtJson.encodeToString(ListSerializer(InstalledExtension.serializer()), sorted))
                .apply()
        }
    }

    /** Downloads and parses an extension `.zip` from [url] without installing yet, so UI can prompt permissions. */
    suspend fun prepareFromUrl(rawUrl: String): Result<PendingExtensionInstall> = withContext(Dispatchers.IO) {
        runCatching {
            val url = rawUrl.trim()
            requireInstallUrl(url)
            val bytes = downloadPackageBytes(url)
            val pkg = ExtensionPackage.read(bytes)
            checkInstallable(pkg.manifest)
            val existing = _installed.value.any { it.id == pkg.manifest.id }
            PendingExtensionInstall(pkg = pkg, sourceUrl = url, replacesExisting = existing)
        }
    }

    /** Reads and parses an extension `.zip` from a local [Uri] without installing yet. */
    suspend fun prepareFromUri(uri: Uri): Result<PendingExtensionInstall> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > ExtensionPackage.MAX_ZIP) {
                        throw ExtensionException("Package larger than ${ExtensionPackage.MAX_ZIP / 1024 / 1024} MB")
                    }
                }
                out.toByteArray()
            } ?: throw ExtensionException("Could not open selected file")
            val pkg = ExtensionPackage.read(bytes)
            checkInstallable(pkg.manifest)
            val existing = _installed.value.any { it.id == pkg.manifest.id }
            PendingExtensionInstall(pkg = pkg, sourceUrl = null, replacesExisting = existing)
        }
    }

    /** Remote installs are https-only, except plain http to this device itself (local testing). */
    fun requireInstallUrl(url: String) {
        val uri = runCatching { java.net.URI(url) }.getOrNull()
            ?: throw ExtensionException("Enter an https:// extension .zip URL")
        val host = uri.host?.lowercase()
        val loopback = host == "localhost" || host == "127.0.0.1" || host == "::1"
        require(uri.scheme.equals("https", true) || (uri.scheme.equals("http", true) && loopback)) {
            "Extension URLs must use https:// (plain http is only allowed to localhost)"
        }
    }

    /**
     * Install gate: only an unsupported extension API blocks. Community
     * `minAppVersion` values are Myspoti/Orpheon numbers and must not
     * false-block against UMtify versioning; they surface as the
     * non-blocking [minAppVersionWarning] in the install prompt instead.
     */
    fun checkInstallable(manifest: Manifest) {
        if (!manifest.isAudioExtension()) {
            throw ExtensionException(
                "\"${manifest.name}\" does not stream or download songs; " +
                    "UMtify only installs audio extensions",
            )
        }
        // Removed packages stay refused whatever they declare
        // (Manifest.REMOVED_EXTENSION_IDS / _NAMES).
        if (manifest.isRemovedExtension()) {
            throw ExtensionException(
                "\"${manifest.name}\" was removed from UMtify " +
                    "and cannot be installed",
            )
        }
        if (manifest.apiVersion < 1 || manifest.apiVersion > API_VERSION) {
            throw ExtensionException(
                "\"${manifest.name}\" needs extension API ${manifest.apiVersion} (this UMtify supports $API_VERSION)",
            )
        }
    }

    /** Warning shown (never enforced) when a manifest declares a newer-looking minimum. */
    fun minAppVersionWarning(manifest: Manifest): String? =
        if (AppVersion.atLeast(appVersion, manifest.minAppVersion)) null
        else "Declares minAppVersion ${manifest.minAppVersion} (a Myspoti/Orpheon number); installing anyway on UMtify $appVersion."

    internal fun downloadBytes(url: String, maxBytes: Int, callTimeoutMs: Int = 30_000): ByteArray {
        requireInstallUrl(url)
        mediaHttp.open(
            url = url,
            fixed = mapOf("User-Agent" to "UMtify-ExtensionInstaller/1.0"),
            timeoutMs = 20_000,
            callTimeoutMs = callTimeoutMs,
        ).use { opened ->
            if (opened.response.code !in 200..299) {
                throw ExtensionException("Download failed: HTTP ${opened.response.code}")
            }
            val out = ByteArrayOutputStream()
            opened.response.body.source().let { src ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) {
                        throw ExtensionException("Download larger than ${maxBytes / 1024 / 1024} MB")
                    }
                }
            }
            return out.toByteArray()
        }
    }

    private fun downloadPackageBytes(url: String): ByteArray =
        downloadBytes(url, ExtensionPackage.MAX_ZIP, callTimeoutMs = 120_000)

    /**
     * Completes installation after the user explicitly approves all
     * requested permissions. File writes and prefs encoding run on
     * [Dispatchers.IO], never on the caller's (Main) thread.
     */
    suspend fun confirmInstall(pending: PendingExtensionInstall): InstalledExtension =
        withContext(Dispatchers.IO) { confirmInstallBlocking(pending) }

    /** Blocking core of [confirmInstall]; seeding already runs off Main. */
    private fun confirmInstallBlocking(pending: PendingExtensionInstall): InstalledExtension {
        val pkg = pending.pkg
        val id = pkg.manifest.id
        closeRuntime(id)
        // Reinstall/update is a quarantine recovery event: the new
        // package gets a clean start attempt.
        quarantine.remove(id)
        startErrors.remove(id)
        refreshHealth(id)

        val dir = extensionDir(id).apply { mkdirs() }
        File(dir, "manifest.json").writeText(ExtJson.encodeToString(Manifest.serializer(), pkg.manifest))
        File(dir, pkg.manifest.main).writeText(pkg.script)
        pkg.icon?.let { File(dir, "icon.png").writeBytes(it) }

        val granted = pkg.manifest.asks().map { it.key }.toSet()
        val current = _installed.value.toMutableList()
        val existingIdx = current.indexOfFirst { it.id == id }
        val previous = current.getOrNull(existingIdx)
        val entry = InstalledExtension(
            id = id,
            manifest = pkg.manifest,
            grantedKeys = granted,
            audioEnabled = previous?.audioEnabled ?: pkg.manifest.declares(Action.AUDIO_SOURCE),
            downloadEnabled = previous?.downloadEnabled ?: pkg.manifest.declares(Action.DOWNLOAD_SOURCE),
            enabled = previous?.enabled ?: true,
            order = previous?.order ?: current.size,
            sha256 = pkg.sha256,
            sourceUrl = pending.sourceUrl ?: previous?.sourceUrl,
            originRepo = pending.originRepo ?: previous?.originRepo,
        )
        if (existingIdx >= 0) current[existingIdx] = entry else current.add(entry)
        if (uninstalledBundledIds.remove(id) && ::prefs.isInitialized) {
            prefs.edit().putStringSet(KEY_UNINSTALLED_BUNDLED, uninstalledBundledIds.toSet()).apply()
        }
        persist(current)
        return entry
    }

    /**
     * One-time / version-aware seeding of pre-packaged `.zip` extensions from `assets/extensions/`.
     * Safe to call off the main thread during app startup.
     */
    fun seedBundledExtensionsIfNeeded() {
        if (!::appContext.isInitialized) return
        // Warm the curated catalog here (background startup) so Store entry
        // reads the cache instead of parsing assets on the Main thread.
        curatedCatalog()
        // Assets only change with the APK (versionCode monotonic):
        // skip reading+unzipping both zips every launch once this
        // version's seeds are all resolved (installed or uninstalled).
        val versionCode = com.music.bitchord.BuildConfig.VERSION_CODE
        if (::prefs.isInitialized && shouldSkipBundledSeed(
                stamped = prefs.getInt(KEY_BUNDLED_SEED_VERSION, 0),
                current = versionCode,
                seedIds = BUNDLED_SEED_IDS,
                installedIds = _installed.value.mapTo(HashSet()) { it.id },
                uninstalledIds = uninstalledBundledIds,
            )
        ) {
            resetLosslessFlacLegsV2()
            return
        }
        val assetFiles = runCatching { appContext.assets.list("extensions") }.getOrNull() ?: return
        var seedFailed = false
        for (fileName in assetFiles) {
            if (!fileName.endsWith(".zip", ignoreCase = true)) continue
            runCatching {
                val bytes = appContext.assets.open("extensions/$fileName").use { it.readBytes() }
                val pkg = ExtensionPackage.read(bytes)
                val id = pkg.manifest.id
                if (id !in BUNDLED_SEED_IDS) return@runCatching
                // Seeding must not bypass the install gate.
                checkInstallable(pkg.manifest)
                if (id in uninstalledBundledIds) return@runCatching
                val existing = _installed.value.firstOrNull { it.id == id }
                val shouldInstall = when {
                    existing == null -> true
                    existing.sha256 != pkg.sha256 && compareVersions(pkg.manifest.version, existing.manifest.version) > 0 -> true
                    else -> false
                }
                if (shouldInstall) {
                    val prevAudio = existing?.audioEnabled
                    val prevDownload = existing?.downloadEnabled
                    val installed = confirmInstallBlocking(
                        PendingExtensionInstall(
                            pkg = pkg,
                            sourceUrl = null,
                            replacesExisting = existing != null,
                        )
                    )
                    if (existing != null) {
                        val updated = _installed.value.map { ext ->
                            if (ext.id == installed.id) {
                                ext.copy(
                                    audioEnabled = prevAudio ?: ext.audioEnabled,
                                    downloadEnabled = prevDownload ?: ext.downloadEnabled,
                                )
                            } else ext
                        }
                        persist(updated)
                    }
                    Log.d(TAG, "Seeded bundled extension $id (${pkg.manifest.version}) from $fileName")
                }
            }.onFailure { err ->
                seedFailed = true
                Log.w(TAG, "Failed to seed bundled extension $fileName: ${err.message}")
            }
        }
        // Stamp only after a clean pass with every seed resolved, so a
        // failed seed retries next launch.
        if (!seedFailed && ::prefs.isInitialized && shouldSkipBundledSeed(
                stamped = versionCode,
                current = versionCode,
                seedIds = BUNDLED_SEED_IDS,
                installedIds = _installed.value.mapTo(HashSet()) { it.id },
                uninstalledIds = uninstalledBundledIds,
            )
        ) {
            prefs.edit().putInt(KEY_BUNDLED_SEED_VERSION, versionCode).apply()
        }
        // Migration v2 runs after seeding too: v1 could burn its
        // marker before the extension existed (fresh install).
        resetLosslessFlacLegsV2()
    }

    internal fun shouldSkipBundledSeed(
        stamped: Int,
        current: Int,
        seedIds: Set<String>,
        installedIds: Set<String>,
        uninstalledIds: Set<String>,
    ): Boolean =
        stamped == current && seedIds.all { it in installedIds || it in uninstalledIds }

    /**
     * The explicit first-run seed list: exactly these bundled packages
     * auto-install — the two that reliably return lossless without
     * login. Echo FLAC Bridge and Solid Source were bundled
     * briefly and removed 2027-01-01 after the device audit
     * (erroring / none-only); installed copies are purged by
     * the migration above. The old FLAC Bridge Multi package was
     * removed 2026-12-26 and stays removed. SoundCloud for
     * Scadify was removed 2026-12-23: its search hook is
     * unported and its audio/download hooks duplicate the built-in
     * SoundCloud source. Anything else in `assets/extensions/` is
     * ignored here, and a copy already installed (seeded or by hand)
     * is a normal install that persists across restarts.
     */
    internal val BUNDLED_SEED_IDS: Set<String> = setOf(
        "io.github.you.qobuz",
        "audio.lossless.flac",
    )

    @Volatile private var curatedCache: CuratedCatalog? = null

    /** Curated catalog from assets; tiny and local, safe for the first frame. */
    fun curatedCatalog(): CuratedCatalog {
        curatedCache?.let { return it }
        val loaded = runCatching {
            val text = appContext.assets.open("extensions/${CuratedCatalog.ASSET_NAME}")
                .use { it.readBytes().decodeToString() }
            CuratedCatalog.parse(text)
        }.getOrDefault(CuratedCatalog())
        curatedCache = loaded
        return loaded
    }

    /** Prepares a curated bundled zip for the normal permission prompt. */
    suspend fun prepareFromBundled(entry: CuratedCatalog.Entry): Result<PendingExtensionInstall> =
        withContext(Dispatchers.IO) {
            runCatching {
                val asset = entry.bundledAsset
                    ?: throw ExtensionException("\"${entry.name}\" is not bundled with UMtify")
                val bytes = appContext.assets.open("extensions/$asset").use { it.readBytes() }
                val pkg = ExtensionPackage.read(bytes)
                if (entry.id != null) {
                    require(pkg.manifest.id == entry.id) {
                        "Bundled package id ${pkg.manifest.id} does not match catalog entry ${entry.id}"
                    }
                }
                checkInstallable(pkg.manifest)
                PendingExtensionInstall(
                    pkg = pkg,
                    sourceUrl = null,
                    replacesExisting = _installed.value.any { it.id == pkg.manifest.id },
                )
            }
        }

    /**
     * Package check for a curated entry against what UMtify actually has:
     * the bundled package's manifest for shipped entries, the installed
     * copy otherwise. Local only; network checks are Browse Community /
     * Check for updates.
     */
    suspend fun verifyCurated(entry: CuratedCatalog.Entry): Result<PackageCheck> =
        withContext(Dispatchers.IO) {
            runCatching {
                val asset = entry.bundledAsset
                if (asset != null) {
                    val bytes = appContext.assets.open("extensions/$asset").use { it.readBytes() }
                    val manifest = ExtensionPackage.read(bytes).manifest
                    if ((entry.id != null && manifest.id != entry.id) ||
                        manifest.version != entry.version
                    ) {
                        PackageCheck.Mismatch(entry.version, manifest.version)
                    } else {
                        PackageCheck.BundledOk(manifest.version)
                    }
                } else {
                    val installedCopy = entry.id?.let { id -> _installed.value.firstOrNull { it.id == id } }
                        ?: _installed.value.firstOrNull { it.manifest.name.equals(entry.name, true) }
                    if (installedCopy != null) {
                        PackageCheck.Installed(
                            installedCopy.manifest.version, entry.version,
                        )
                    } else {
                        PackageCheck.NotBundled
                    }
                }
            }
        }

    private fun compareVersions(a: String, b: String): Int {
        val partsA = a.trim().split('.').map { it.toIntOrNull() ?: 0 }
        val partsB = b.trim().split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val va = partsA.getOrElse(i) { 0 }
            val vb = partsB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    /** Master switch: off stops the sandbox and every hook; on lets it start on next use. */
    fun setEnabled(id: String, enabled: Boolean) {
        persist(_installed.value.map { ext -> if (ext.id == id) ext.copy(enabled = enabled) else ext })
        if (!enabled) {
            closeRuntime(id)
        } else {
            // Toggling back on is a quarantine recovery event.
            quarantine.remove(id)
            startErrors.remove(id)
            refreshHealth(id)
        }
    }

    fun setAudioEnabled(id: String, enabled: Boolean) {
        if (enabled) {
            quarantine.remove(id)
            startErrors.remove(id)
            refreshHealth(id)
        }
        val updated = _installed.value.map { ext ->
            if (ext.id == id) ext.copy(audioEnabled = enabled) else ext
        }
        persist(updated)
        val target = updated.firstOrNull { it.id == id }
        if (target == null || !target.isAnyEnabled) {
            closeRuntime(id)
        }
    }

    fun setDownloadEnabled(id: String, enabled: Boolean) {
        if (enabled) {
            quarantine.remove(id)
            startErrors.remove(id)
            refreshHealth(id)
        }
        val updated = _installed.value.map { ext ->
            if (ext.id == id) ext.copy(downloadEnabled = enabled) else ext
        }
        persist(updated)
        val target = updated.firstOrNull { it.id == id }
        if (target == null || !target.isAnyEnabled) {
            closeRuntime(id)
        }
    }

    fun reorder(orderedIds: List<String>) {
        val byId = _installed.value.associateBy { it.id }
        val reordered = orderedIds.mapNotNull { byId[it] }
        val missing = _installed.value.filter { it.id !in orderedIds.toSet() }
        persist(reordered + missing)
    }

    /** Removes an extension; recursive delete and prefs work run on [Dispatchers.IO]. */
    suspend fun uninstall(id: String) = withContext(Dispatchers.IO) { uninstallBlocking(id) }

    private fun uninstallBlocking(id: String) {
        deleteAuthProfile(id)
        closeRuntime(id)
        quarantine.remove(id)
        startErrors.remove(id)
        _health.value = _health.value - id
        clearLyricsDiagnostic(id)
        runtimeLocks.remove(id)
        storages.remove(id)
        settingsStores.remove(id)
        if (::prefs.isInitialized) {
            val editor = prefs.edit()
            _installed.value.firstOrNull { it.id == id }?.manifest?.settings?.forEach { s ->
                editor.remove(SECRET_PREFIX + id + ":" + s.key)
                editor.remove(SECRET_PREFIX + id + ":" + Setting.cellKey(s.key))
            }
            editor.apply()
        }
        runCatching { extensionDir(id).deleteRecursively() }
        uninstalledBundledIds.add(id)
        if (::prefs.isInitialized) {
            prefs.edit().putStringSet(KEY_UNINSTALLED_BUNDLED, uninstalledBundledIds.toSet()).apply()
        }
        persist(_installed.value.filterNot { it.id == id })
    }

    fun activeAudioExtensions(): List<InstalledExtension> =
        _installed.value.filter { it.enabled && it.hasAudioSource && it.audioEnabled }

    fun activeDownloadExtensions(): List<InstalledExtension> =
        _installed.value.filter { it.enabled && it.hasDownloadSource && it.downloadEnabled }

    fun activeLyricsExtensions(): List<InstalledExtension> =
        _installed.value.filter { it.enabled && it.hasLyrics }

    /**
     * Extensions the listener enabled for streaming (Group 1), whichever
     * hooks they declare. Playback queries both hooks of these: an
     * extension whose `audio.source` answer is lossy or empty while its
     * `download.source` answer is the FLAC the download picker lists is
     * one enabled source, and playback must not be blind to half of it.
     * An extension enabled only for downloads is not in this list and
     * is never queried for playback.
     */
    fun streamingEnabledExtensions(): List<InstalledExtension> =
        _installed.value.filter {
            it.enabled && it.audioEnabled && (it.hasAudioSource || it.hasDownloadSource)
        }

    /**
     * The diagnostic for an extension whose runtime is unavailable
     * (quarantined or failed to start), or null. Query outcomes
     * surface this instead of a generic "failed to start".
     */
    internal fun runtimeUnavailableReason(id: String): String? =
        RuntimeQuarantine.diagnostic(quarantine[id], System.currentTimeMillis())
            ?: startErrors[id]

    private fun recordFault(id: String, reason: String) {
        val record = RuntimeQuarantine.onFault(
            quarantine[id], reason, System.currentTimeMillis(),
        )
        quarantine[id] = record
        startErrors[id] = RuntimeQuarantine.diagnostic(
            record, System.currentTimeMillis(),
        ) ?: reason
        refreshHealth(id)
        Log.w(TAG, "Extension $id faulted (${record.consecutiveFaults}x): $reason")
    }

    private fun getOrStartRuntime(ext: InstalledExtension): ExtensionRuntime? {
        if (!ext.isAnyEnabled) return null
        runtimes[ext.id]?.let { existing ->
            if (!existing.closed && existing.faulted == null) return existing
            // A faulted runtime is quarantined with backoff instead
            // of being silently restarted (recompiled and re-crashed)
            // on the next query. Only the thread that actually
            // removes it records the fault, so racing queries do
            // not double-count one crash.
            if (runtimes.remove(ext.id, existing)) {
                existing.faulted?.let { recordFault(ext.id, it) }
                runCatching { existing.close() }
            }
        }
        if (RuntimeQuarantine.isQuarantined(
                quarantine[ext.id], System.currentTimeMillis(),
            )
        ) {
            return null
        }
        // Per-extension lock: this extension's compile/load never
        // blocks another extension's first start.
        val lock = runtimeLocks.computeIfAbsent(ext.id) { Any() }
        synchronized(lock) {
            runtimes[ext.id]?.let { existing ->
                if (!existing.closed && existing.faulted == null) return existing
                if (runtimes.remove(ext.id, existing)) {
                    existing.faulted?.let { recordFault(ext.id, it) }
                    runCatching { existing.close() }
                }
            }
            if (RuntimeQuarantine.isQuarantined(
                    quarantine[ext.id], System.currentTimeMillis(),
                )
            ) {
                return null
            }
            val scriptFile = File(extensionDir(ext.id), ext.manifest.main)
            if (!scriptFile.isFile) {
                startErrors[ext.id] = "extension script file is missing"
                refreshHealth(ext.id)
                return null
            }
            val script = runCatching { scriptFile.readText() }.getOrNull()
                ?: run {
                    startErrors[ext.id] = "extension script could not be read"
                    refreshHealth(ext.id)
                    return null
                }
            val runtime = ExtensionRuntime(
                manifest = ext.manifest,
                script = script,
                host = hostImpl,
                grantedKeys = ext.grantedKeys,
                lane = LanePolicy(circuitBreaker = circuitBreaker),
            )
            return try {
                runtime.start()
                // The extension may have been disabled/uninstalled
                // while it compiled (closeRuntime is lock-free so a
                // toggle never blocks behind a start): do not
                // resurrect a runtime nobody wants.
                val current = _installed.value.firstOrNull { it.id == ext.id }
                if (current == null || !current.isAnyEnabled) {
                    runCatching { runtime.close() }
                    return null
                }
                runtimes[ext.id] = runtime
                // The quarantine record stays (its backoff has
                // expired) so a runtime that faults again on its
                // first call continues the backoff streak instead
                // of resetting to the shortest wait every search.
                startErrors.remove(ext.id)
                refreshHealth(ext.id)
                runtime
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start extension ${ext.id}: ${e.message}")
                runCatching { runtime.close() }
                recordFault(ext.id, e.message ?: "failed to start")
                null
            }
        }
    }

    fun closeRuntime(id: String) {
        runtimes.remove(id)?.let { rt ->
            runCatching { rt.close() }
        }
    }

    fun closeAll() {
        runtimes.keys.toList().forEach(::closeRuntime)
    }


    /**
     * Migration v2 (2026-12-26): v1 consumed its marker even when
     * Lossless FLAC was not installed yet and matched only the
     * exact shipped-default string. V2 runs from init and after
     * seeding, only consumes its marker once the extension is
     * present, clears stale cooldowns again, and rewrites any
     * priority variant that is exactly the shipped provider set
     * in shipped order (spaces/casing tolerated). A customized
     * order is preserved; with parallel lanes order is no longer
     * critical, this only keeps the stored list honest.
     */
    internal fun reorderedLosslessPriorityV2(storedJson: String?): String? {
        val codes = ProviderLanes.parseCodes(storedJson)
        val shipped = ProviderLanes.parseCodes(LOSSLESS_DEFAULT_PRIORITY)
        return when {
            storedJson == null ->
                "\"" + LOSSLESS_TIDAL_FIRST_PRIORITY + "\""
            codes == shipped ->
                "\"" + LOSSLESS_TIDAL_FIRST_PRIORITY + "\""
            else -> null
        }
    }

    private fun resetLosslessFlacLegsV2() {
        if (!::prefs.isInitialized) return
        if (prefs.getBoolean(KEY_LOSSLESS_LEG_RESET_V2, false)) return
        if (_installed.value.none { it.id == LOSSLESS_FLAC_ID }) return
        runCatching {
            val id = LOSSLESS_FLAC_ID
            storages.computeIfAbsent(id) {
                FileStorage(File(extensionDir(id), "storage.json"))
            }.remove("health.cooldowns")
            val settings = settingsStore(id)
            reorderedLosslessPriorityV2(settings.get("audio_priority"))
                ?.let { settings.set("audio_priority", it) }
            prefs.edit().putBoolean(KEY_LOSSLESS_LEG_RESET_V2, true).apply()
        }.onFailure {
            Log.w(TAG, "Lossless FLAC leg reset v2 failed", it)
        }
    }

    private fun circuitFile(): File = File(rootDir, "host-circuit.json")

    private fun loadCircuitBreaker() {
        runCatching {
            val file = circuitFile()
            if (file.isFile) {
                val loaded = ExtJson.decodeFromString(
                    MapSerializer(String.serializer(), String.serializer()),
                    file.readText(),
                )
                circuitBreaker.restore(loaded)
            }
        }
    }

    private fun persistCircuitBreaker() {
        if (!::rootDir.isInitialized) return
        runCatching {
            val file = circuitFile()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(
                ExtJson.encodeToString(
                    MapSerializer(String.serializer(), String.serializer()),
                    circuitBreaker.snapshot(),
                ),
            )
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    /**
     * User reset from Sources ("Reset provider health"): closes
     * every host circuit immediately, persists that cleared
     * state (so a restart cannot restore an auth-gated bench
     * the user just lifted), and clears each installed
     * extension's script-side provider cooldowns
     * (`health.cooldowns`, the same key scripts' own clear
     * buttons remove). Settings, caches and stored values are
     * untouched. A race already in flight may re-merge
     * cooldowns it observed before the reset; the next query
     * starts clean either way.
     */
    fun resetProviderHealth() {
        circuitBreaker.clearAll()
        SourceHealthTracker.clearAll()
        persistCircuitBreaker()
        if (!::rootDir.isInitialized) return
        _installed.value.forEach { ext ->
            runCatching {
                storages.computeIfAbsent(ext.id) {
                    FileStorage(File(extensionDir(ext.id), "storage.json"))
                }.remove(LaneStorageMerge.COOLDOWNS_KEY)
            }.onFailure {
                Log.w(TAG, "cooldown reset failed for ${ext.id}", it)
            }
        }
    }

    /**
     * Whether [ext] exposes a provider-priority list and so races
     * its providers in parallel lanes (future providers in the
     * list included automatically). Callers use this to give the
     * extension a late-lane budget instead of the main window.
     */
    fun hasProviderLanes(ext: InstalledExtension): Boolean =
        providerLanes(ext) != null

    private fun providerLanes(ext: InstalledExtension): List<ProviderLane>? {
        val priority = ProviderLanes.prioritySetting(ext.manifest)
            ?: return null
        val lanes = ProviderLanes.lanes(
            manifest = ext.manifest,
            storedPriorityJson = storedSetting(ext, priority),
            storedSetting = { key ->
                ext.manifest.settings.firstOrNull { it.key == key }
                    ?.let { storedSetting(ext, it) }
            },
        ) ?: return null
        // Duplicate-upstream suppression: Lossless FLAC's
        // internal qobuz lane and the separate Qobuz
        // extension are the same arcod.xyz upstream sharing
        // one 14-searches/min budget. When Qobuz is enabled
        // it is asked directly; walking the same catalogue
        // again through this lane is the amplification that
        // tripped 429 after a few songs. With Qobuz disabled
        // the lane runs as before.
        val deduped = if (ext.id == LOSSLESS_FLAC_ID &&
            lanes.size > 2 &&
            _installed.value.any {
                it.id == QOBUZ_ID && it.enabled &&
                    (it.audioEnabled || it.downloadEnabled)
            }
        ) {
            lanes.filterNot { it.code == "qobuz" }
        } else {
            lanes
        }
        // Slow-leg tuning: GDStudio (NetEase leg) measured
        // 11.3-12.6s for the URL request on 2026-12-26 while the
        // script asks 3.4s; give that lane/host a real 16s floor
        // inside its 15-20s lane budget. Other lanes keep the
        // normal caps, so a dead leg still fails fast.
        return deduped.map { lane ->
            if (lane.code == "netease") {
                lane.copy(
                    requestFloorMs = 16_000,
                    requestFloorHosts = setOf("music-api.gdstudio.xyz"),
                )
            } else {
                lane
            }
        }
    }


    /**
     * Identity gate with host-side rescue: ACCEPT passes, REJECT
     * is a named no-match, UNIDENTIFIED is measured by the host
     * (CandidateDurationProbe) and passes only when the measured
     * duration is within the user's Track length tolerance. That
     * covers the identity-less answer and the exact title-only
     * claim, in both the audio and download paths. The measured
     * duration is stamped on the answer so downstream conversion
     * re-gating sees the same evidence (a title-only claim plus a
     * measured duration is evidence; unstamped it stays refused).
     */
    private fun verifiedAudio(
        stream: AudioStream,
        track: TrackInfo,
    ): Pair<AudioStream?, String?> =
        when (ExtensionIdentity.verdict(
            ExtensionIdentity.claimOf(stream), track,
        )) {
            ExtensionIdentity.Verdict.ACCEPT -> stream to null
            ExtensionIdentity.Verdict.REJECT -> null to
                ExtensionIdentity.rejectionReason(
                    ExtensionIdentity.claimOf(stream), track,
                )
            ExtensionIdentity.Verdict.UNIDENTIFIED -> {
                val measured = CandidateDurationProbe.measureMs(
                    stream.url, stream.headers, stream.manifest,
                    stream.sizeBytes, stream.bitrateKbps,
                )
                if (measured != null &&
                    CandidateDurationProbe.withinTolerance(
                        measured, track.durationMs,
                        track.matchToleranceSec,
                    )
                ) {
                    stream.copy(durationMs = measured) to null
                } else {
                    null to probeFailureReason(
                        stream.title, measured, track,
                    )
                }
            }
        }

    private fun verifiedFiles(
        files: List<DownloadFile>,
        track: TrackInfo,
    ): Pair<List<DownloadFile>, String?> {
        val kept = mutableListOf<DownloadFile>()
        var reason: String? = null
        for (file in files) {
            when (ExtensionIdentity.verdict(
                ExtensionIdentity.claimOf(file), track,
            )) {
                ExtensionIdentity.Verdict.ACCEPT -> kept += file
                ExtensionIdentity.Verdict.REJECT -> if (reason == null) {
                    reason = ExtensionIdentity.rejectionReason(
                        ExtensionIdentity.claimOf(file), track,
                    )
                }
                ExtensionIdentity.Verdict.UNIDENTIFIED -> {
                    val measured = CandidateDurationProbe.measureMs(
                        file.url, file.headers, file.manifest,
                        file.sizeHint, file.bitrateKbps,
                    )
                    if (measured != null &&
                        CandidateDurationProbe.withinTolerance(
                            measured, track.durationMs,
                            track.matchToleranceSec,
                        )
                    ) {
                        kept += file.copy(durationMs = measured)
                    } else if (reason == null) {
                        reason = probeFailureReason(
                            file.title, measured, track,
                        )
                    }
                }
            }
        }
        return kept to reason
    }

    /**
     * Why a host-probed candidate still does not stand in, naming
     * which shape was probed: an exact title with no other
     * evidence, or no identity at all.
     */
    private fun probeFailureReason(
        claimedTitle: String?,
        measuredMs: Long?,
        track: TrackInfo,
    ): String {
        val shape = if (claimedTitle.isNullOrBlank()) {
            "no identity"
        } else {
            "title-only claim \"$claimedTitle\""
        }
        return "rejected wrong track: $shape and " +
            "host-measured duration " +
            (measuredMs?.let { "${it / 1000}s" } ?: "unverifiable") +
            " vs target ${track.durationMs / 1000}s"
    }

    private class LaneResult(
        val lane: ProviderLane,
        val out: String?,
        val failure: String?,
        val events: List<LaneHttpEvent>,
        val elapsedMs: Long,
        val overlay: OverlayStorage?,
        /** Quarantine-worthy runtime fault, when this lane faulted. */
        val fault: String? = null,
    )

    /** Ranked candidate outputs of a race plus its diagnostic. */
    private class RaceOutcome(
        val candidates: List<String>,
        val diagnostic: String?,
    )

    /**
     * Parallel provider race for one hook: every provider in the
     * extension's priority list is searched concurrently in its
     * own child runtime. A verified-lossless answer wins at
     * once; an identity-less lossless answer is held ahead of
     * lossy fallbacks so the caller's host probe judges it
     * before any lossy answer is taken, and the remaining
     * candidates stay ranked behind it in case the probe
     * refuses it. Returns the ranked candidates plus a per-lane
     * diagnostic naming each provider's fate. Null = race not
     * applicable.
     */
    private fun raceProviderLanes(
        ext: InstalledExtension,
        hook: Hook,
        queryJson: String,
        budgetMs: Long,
        classify: (String) -> LaneAnswerKind,
        rejectionReason: (String) -> String? = { null },
        collectAllLanes: Boolean = false,
        explicitProbe: Boolean = false,
        lateCacheKey: String? = null,
        /**
         * Which lane answer may end the race early. Default:
         * any verified lossless. The audio hook narrows it
         * to tier-correct verified lossless, so a fast
         * 24-bit lane at the plain Lossless tier does not
         * end the race before a 16-bit lane answers.
         */
        earlyWin: ((String) -> Boolean)? = null,
    ): RaceOutcome? {
        val lanes = providerLanes(ext) ?: return null
        if (RuntimeQuarantine.isQuarantined(
                quarantine[ext.id], System.currentTimeMillis(),
            )
        ) {
            return RaceOutcome(
                emptyList(),
                runtimeUnavailableReason(ext.id)
                    ?: "extension runtime failed to start",
            )
        }
        val scriptFile = File(extensionDir(ext.id), ext.manifest.main)
        val script = runCatching { scriptFile.readText() }.getOrNull()
            ?: return RaceOutcome(
                emptyList(), "extension script could not be read",
            )
        val realStorage = storages.computeIfAbsent(ext.id) {
            FileStorage(File(extensionDir(ext.id), "storage.json"))
        }
        val seed = realStorage.snapshot()
        val quota = SharedQuota(120)
        // One invocation key for the whole race: lanes hitting
        // one host for this track count once in the circuit
        // breaker, and the next race (next track) mints a new
        // key so failures accumulate across tracks. Fresh lane
        // children used to each start at the same first key.
        val raceInvocationKey = InvocationKeys.next(ext.id)
        val keys = ext.grantedKeys.intersect(
            setOf(
                "download.source", "audio.source", "network",
                "network.any", "storage", "notify",
            ),
        )
        // One quarantine fault per race, however many lanes
        // faulted: nine lanes crashing on the same script is
        // one piece of evidence, not nine backoff doublings.
        val faultRecorded = java.util.concurrent.atomic.AtomicBoolean(false)
        fun recordLaneFaults(
            laneResults: List<LaneResult>,
            raceProducedAnswer: Boolean = false,
        ) {
            // A race that produced an answer proved the runtime
            // works; one lane faulting beside a winning lane is
            // not grounds to quarantine the whole extension.
            if (raceProducedAnswer ||
                laneResults.any { it.out != null }
            ) {
                return
            }
            val fault = laneResults.firstNotNullOfOrNull { it.fault }
                ?: return
            if (faultRecorded.compareAndSet(false, true)) {
                recordFault(ext.id, fault)
            }
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(
            lanes.size,
        ) { r ->
            Thread(r, "ext-lane-${ext.id}").apply { isDaemon = true }
        }
        val completion =
            java.util.concurrent.ExecutorCompletionService<LaneResult>(pool)
        val children =
            java.util.concurrent.ConcurrentLinkedQueue<ExtensionRuntime>()
        val startedMs = System.currentTimeMillis()
        val jobs = lanes.map { lane ->
            completion.submit(java.util.concurrent.Callable {
                val laneStarted = System.currentTimeMillis()
                val overlay = OverlayStorage(seed)
                val events = java.util.Collections.synchronizedList(
                    mutableListOf<LaneHttpEvent>(),
                )
                val laneHost = object : Host by hostImpl {
                    override fun storage(extensionId: String): Storage =
                        overlay

                    override fun notify(extensionId: String, text: String) {
                        // Lanes never toast; the winner's answer is
                        // the user-visible outcome.
                        Log.d("ExtLane[$extensionId]", text)
                    }
                }
                val child = ExtensionRuntime(
                    manifest = ext.manifest,
                    script = script,
                    host = laneHost,
                    grantedKeys = keys,
                    raceChild = true,
                    lane = LanePolicy(
                        settingOverrides = lane.overrides,
                        requestFloorMs = lane.requestFloorMs,
                        requestFloorHosts = lane.requestFloorHosts,
                        quota = quota,
                        circuitBreaker = circuitBreaker,
                        explicitProbe = explicitProbe,
                        invocationKey = raceInvocationKey,
                        httpObserver = { event ->
                            synchronized(events) {
                                if (events.size < 12) events += event
                            }
                        },
                    ),
                )
                children.add(child)
                // Deferred, named: reusing one compiled Rhino
                // Script across lanes. Each lane still compiles
                // its own copy because concurrent exec of one
                // interpreted Script in separate scopes is not
                // proven safe for this Rhino version, and a
                // shared-script race would trade a bounded
                // compile cost for possible cross-lane state
                // corruption. Revisit only with a concurrency
                // test on device.
                var started = false
                try {
                    child.start()
                    started = true
                    val left = budgetMs -
                        (System.currentTimeMillis() - startedMs)
                    if (left <= 250L) {
                        LaneResult(
                            lane, null, "budget exhausted",
                            events.toList(),
                            System.currentTimeMillis() - laneStarted,
                            overlay,
                        )
                    } else {
                        val out = child.call(hook, queryJson, left)
                        LaneResult(
                            lane, out, child.lastHostNote?.let {
                                "host cut: $it"
                            },
                            events.toList(),
                            System.currentTimeMillis() - laneStarted,
                            overlay,
                        )
                    }
                } catch (failure: Throwable) {
                    // An Error (OOM across simultaneous lane
                    // compiles, stack overflow) used to escape
                    // the Callable, surface as ExecutionException
                    // at poll().get(), and kill the whole race;
                    // it is one lane's fault, recorded into
                    // quarantine like a main-runtime fault.
                    // Cancellation still propagates.
                    if (LaneFaults.isCancellation(failure)) {
                        if (failure is InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                        throw failure
                    }
                    LaneResult(
                        lane, null,
                        failure.message ?: "lane failed",
                        events.toList(),
                        System.currentTimeMillis() - laneStarted,
                        overlay,
                        fault = if (
                            LaneFaults.isQuarantineFault(
                                started, failure, child.faulted,
                            )
                        ) {
                            LaneFaults.reason(
                                lane.code, failure, child.faulted,
                            )
                        } else {
                            null
                        },
                    )
                } finally {
                    runCatching { child.close() }
                }
            })
        }
        val results = mutableListOf<LaneResult>()
        var winner: LaneResult? = null
        var handedOff = false
        try {
            for (ignored in jobs.indices) {
                val left = budgetMs -
                    (System.currentTimeMillis() - startedMs)
                if (left <= 0L) break
                val result = completion.poll(
                    left, java.util.concurrent.TimeUnit.MILLISECONDS,
                )?.get() ?: break
                results += result
                val out = result.out
                // An explicit earlyWin predicate is the caller
                // saying one tier-valid answer is enough to
                // emit now (playback download hook): it wins
                // even under collect-all, and the remaining
                // lanes finish in the background below instead
                // of holding the FLAC hostage to the slowest
                // lane. Without a predicate, collect-all still
                // waits for the union (the picker).
                if (out != null &&
                    (earlyWin?.invoke(out)
                        ?: (!collectAllLanes &&
                            classify(out) ==
                            LaneAnswerKind.VERIFIED_LOSSLESS))
                ) {
                    // First verified lossless may swap in at
                    // once, but the remaining enabled lanes are
                    // NOT cancelled for it: they finish in the
                    // background (below) and their answers land
                    // in the late-candidate cache for the picker
                    // and diagnostics. An unverified lossless
                    // does not end the race: a verified lane may
                    // still be running, and the probe must judge
                    // the unverified file before it can stand in.
                    winner = result
                    break
                }
            }
        } catch (failure: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: Throwable) {
            // A lane Error that still escaped its Callable, or a
            // classifier fault: keep the answers already
            // collected, quarantine once, and rank what exists
            // instead of losing the race (and the track) to it.
            // Cancellation is never swallowed.
            if (failure is kotlinx.coroutines.CancellationException) {
                throw failure
            }
            Log.w(
                TAG,
                "provider race for ${ext.id} faulted: " +
                    "${failure.javaClass.simpleName}: ${failure.message}",
            )
            if (results.none { it.out != null } &&
                faultRecorded.compareAndSet(false, true)
            ) {
                recordFault(
                    ext.id,
                    "provider race faulted: " +
                        (failure.message
                            ?: failure.javaClass.simpleName),
                )
            }
        } finally {
            if (winner != null && results.size < jobs.size &&
                lateCacheKey != null
            ) {
                // Background completion: remaining lanes keep
                // their full budget; nobody waits on them here.
                handedOff = true
                val remaining = jobs.size - results.size
                Thread({
                    val late = mutableListOf<LaneResult>()
                    try {
                        val deadlineMs = startedMs + budgetMs + 10_000L
                        while (late.size < remaining) {
                            val leftMs =
                                deadlineMs - System.currentTimeMillis()
                            if (leftMs <= 0L) break
                            val result = completion.poll(
                                leftMs,
                                java.util.concurrent.TimeUnit.MILLISECONDS,
                            )?.get() ?: break
                            late += result
                        }
                    } catch (failure: Throwable) {
                        if (failure is InterruptedException) {
                            Thread.currentThread().interrupt()
                        } else if (
                            failure !is
                                kotlinx.coroutines.CancellationException
                        ) {
                            // Log only: a winner already proved
                            // this runtime works, so a late-lane
                            // fault never quarantines it.
                            Log.w(
                                TAG,
                                "late lanes for ${ext.id} faulted: " +
                                    failure.javaClass.simpleName +
                                    ": " + failure.message,
                            )
                        }
                    } finally {
                        jobs.forEach { it.cancel(true) }
                        children.forEach { runCatching { it.close() } }
                        pool.shutdownNow()
                    }
                    recordLaneFaults(late, raceProducedAnswer = true)
                    mergeLaneStorage(realStorage, null, late)
                    persistCircuitBreaker()
                    val outs = late.mapNotNull { it.out }
                        .filter { classify(it) != LaneAnswerKind.NONE }
                    if (outs.isNotEmpty()) {
                        // Bounded: entries nobody takes must not pile
                        // up for the process lifetime.
                        if (lateLaneOuts.size > 64) {
                            val cutoff = System.currentTimeMillis() -
                                10 * 60_000L
                            lateLaneOuts.entries.removeIf {
                                it.value.first < cutoff
                            }
                            if (lateLaneOuts.size > 64) {
                                lateLaneOuts.clear()
                            }
                        }
                        lateLaneOuts[lateCacheKey] =
                            System.currentTimeMillis() to outs
                    }
                    Log.d(
                        TAG,
                        "late lanes for ${ext.id}: " +
                            late.joinToString("; ") {
                                "${it.lane.code}=" +
                                    (it.out?.let(classify)?.label
                                        ?: it.failure ?: "none")
                            },
                    )
                }, "ext-late-${ext.id}").apply {
                    isDaemon = true
                    start()
                }
            }
            if (!handedOff) {
                jobs.forEach { it.cancel(true) }
                children.forEach { runCatching { it.close() } }
                pool.shutdownNow()
            }
        }
        // Ranked candidates in lane-priority order per tier:
        // unverified lossless ahead of lossy fallbacks, so the
        // caller probes it first and only falls through to a
        // lossy answer when the probe refuses it. A verified
        // winner is the only candidate, as before.
        val kindByLane = lanes.map { lane ->
            results.firstOrNull { it.lane.code == lane.code }
                ?.out?.let { classify(it) } ?: LaneAnswerKind.NONE
        }
        val candidateResults = winner?.let { listOf(it) }
            ?: LaneRaceRanking.candidateOrder(kindByLane)
                .mapNotNull { index ->
                    results.firstOrNull {
                        it.lane.code == lanes[index].code &&
                            it.out != null
                    }
                }
        recordLaneFaults(results)
        mergeLaneStorage(
            realStorage, candidateResults.firstOrNull(), results,
        )
        persistCircuitBreaker()
        val diagnostic = lanes.mapIndexed { index, lane ->
            val result = results.firstOrNull { it.lane.code == lane.code }
            val kind = kindByLane[index]
            when {
                result == null -> if (winner != null) {
                    "${lane.code}: still checking in background (winner first)"
                } else {
                    "${lane.code}: still checking (budget ended)"
                }
                kind != LaneAnswerKind.NONE -> {
                    val base = "${lane.code}: ${kind.label} " +
                        LaneDiagnostics.elapsedText(result.elapsedMs)
                    // A host cut beside a usable answer still
                    // names the leg it took.
                    if (result.failure == null) {
                        base
                    } else {
                        base + " [" + LaneDiagnostics.fateText(
                            null, result.failure, result.events,
                        ) + "]"
                    }
                }
                else -> {
                    // Detail from any outcome type: a sign-in
                    // or rate-limited lane's exact reason is
                    // the diagnostic, not a bare "none".
                    val named = result.out?.let { rejectionReason(it) }
                        ?: result.out?.let {
                            Outcome.parse(hook, it)?.detail
                        }
                    "${lane.code}: none " +
                        LaneDiagnostics.elapsedText(result.elapsedMs) +
                        " [" + LaneDiagnostics.fateText(
                            named, result.failure, result.events,
                        ) + "]"
                }
            }
        }.joinToString("; ")
        return RaceOutcome(
            candidateResults.mapNotNull { it.out }, diagnostic,
        )
    }

    private fun mergeLaneStorage(
        realStorage: FileStorage,
        winner: LaneResult?,
        results: List<LaneResult>,
    ) {
        runCatching {
            synchronized(realStorage) {
                winner?.overlay?.dirtyEntries()?.forEach { (key, value) ->
                    if (key == LaneStorageMerge.COOLDOWNS_KEY ||
                        key == LaneStorageMerge.VERIFY_STATE_KEY
                    ) {
                        return@forEach
                    }
                    if (value == null) {
                        realStorage.remove(key)
                    } else {
                        realStorage.set(key, value)
                    }
                }
                // Every lane's own-provider evidence lands,
                // winner or not: a dead session cleared in a
                // losing lane, its diagnostic and its catalogue
                // hit cache are exactly what the next hook and
                // the verify UI must see. Removals win over a
                // set of the same key in another lane.
                val sharedSets = mutableMapOf<String, String>()
                val sharedRemovals = mutableSetOf<String>()
                results.forEach { result ->
                    result.overlay?.dirtyEntries()?.forEach { (key, value) ->
                        if (!LaneStorageMerge.isLaneSharedKey(key)) {
                            return@forEach
                        }
                        if (value == null) {
                            sharedRemovals.add(key)
                            sharedSets.remove(key)
                        } else if (key !in sharedRemovals) {
                            sharedSets[key] = value
                        }
                    }
                }
                sharedSets.forEach { (key, value) ->
                    realStorage.set(key, value)
                }
                sharedRemovals.forEach { key ->
                    realStorage.remove(key)
                }
                val verifyState = LaneStorageMerge.mergeVerifyStates(
                    listOf(
                        realStorage.get(
                            LaneStorageMerge.VERIFY_STATE_KEY,
                        ),
                    ) + results.map {
                        it.overlay?.get(
                            LaneStorageMerge.VERIFY_STATE_KEY,
                        )
                    },
                )
                if (verifyState != null) {
                    realStorage.set(
                        LaneStorageMerge.VERIFY_STATE_KEY, verifyState,
                    )
                }
                val merged = LaneStorageMerge.mergeCooldowns(
                    listOf(realStorage.get(LaneStorageMerge.COOLDOWNS_KEY)) +
                        results.map {
                            it.overlay?.get(LaneStorageMerge.COOLDOWNS_KEY)
                        },
                )
                if (merged != null) {
                    realStorage.set(LaneStorageMerge.COOLDOWNS_KEY, merged)
                }
            }
        }
    }


    /**
     * Queries one extension's `audio.source` hook. Split out from the
     * bulk query so the unified lossless resolver can race extensions
     * individually and take a fast answer without waiting on the
     * slowest enabled extension (or losing every answer to one hang).
     */
    suspend fun queryAudioSource(
        ext: InstalledExtension,
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean = false,
    ): AudioStream? = queryAudioSourceOutcome(ext, track, timeoutMs, ahead).first

    /**
     * [queryAudioSource] with the failure reason kept: a hook that
     * throws, times out, answers an Outcome (rate-limited, sign-in…)
     * or returns unparseable JSON used to collapse into the same
     * silent null as a genuine no-match, so an enabled extension
     * could vanish from every list with nothing anywhere saying why.
     * The reason feeds the per-addon diagnostics; null reason with a
     * null stream is a clean no-match.
     */
    suspend fun queryAudioSourceOutcome(
        ext: InstalledExtension,
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean = false,
        explicitProbe: Boolean = false,
        quality: String = "hi-res",
    ): Pair<AudioStream?, String?> {
        val gateKey = losslessGateKey(ext, track)
        val gateBudgetMs = timeoutMs.coerceAtLeast(500L) +
            GATE_TIMEOUT_GRACE_MS
        return try {
            withTimeoutOrNull(gateBudgetMs) {
                hookGate(gateKey).withLock {
                    queryAudioSourceOutcomeLocked(
                        ext, track, timeoutMs, ahead, explicitProbe,
                        quality,
                    )
                }
            } ?: (null to
                "timeout after ${gateBudgetMs}ms waiting for " +
                "in-flight extension ask")
        } finally {
            sweepHookGates()
        }
    }

    private suspend fun queryAudioSourceOutcomeLocked(
        ext: InstalledExtension,
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean = false,
        explicitProbe: Boolean = false,
        quality: String = "hi-res",
    ): Pair<AudioStream?, String?> {
        if (!ext.enabled || !ext.hasAudioSource || !ext.audioEnabled) {
            return null to "audio hook not enabled"
        }
        val key = losslessCacheKey(ext, track, quality)
        val nowMs = System.currentTimeMillis()
        val own = audioOutcomeCache.get(key, nowMs)
        // Cross-hook reuse: a verified lossless download answer for
        // this track already walked this provider; deriving the
        // stream from it halves picker volume instead of re-asking
        // the same catalogue through the audio hook. The other
        // quality's entry is read too: a picker/download proof
        // gathered at Hi-Res lists the 16-bit file a plain
        // Lossless playback ask must derive, and vice versa.
        val cross = downloadOutcomeCache.get(key, nowMs)
        val crossAltQuality = if (quality == "hi-res") "cd" else "hi-res"
        val crossAlt = downloadOutcomeCache.get(
            losslessCacheKey(ext, track, crossAltQuality), nowMs,
        )
        // Picker/download proof beats an own-hook negative:
        // reading the negative first was how a listed FLAC
        // never reached playback (P0-2). Tier-correct derive
        // picks the 16-bit file at plain Lossless, not the
        // max-depth file the tier gate then rejects.
        for (entry in listOfNotNull(cross, crossAlt)) {
            if (crossPositiveBeatsOwn(own?.second, entry.second)) {
                deriveAnyAudioStream(
                    entry.first.first.filter {
                        cachedDurationCompatible(it.durationMs, track)
                    },
                    quality,
                )
                    ?.let { stream ->
                        return stream.copy(providerId = ext.id) to
                            "cached (from download hook answer)"
                    }
            }
        }
        if (own != null &&
            servesOwnCachedOutcome(own.second, explicitProbe) &&
            // A positive for a different cut (duration no
            // longer in the key) must not serve this track.
            (own.second != LosslessQueryPolicy.Kind.POSITIVE ||
                cachedDurationCompatible(
                    own.first.first?.durationMs, track,
                ))
        ) {
            return own.first.first to
                listOfNotNull(own.first.second, "cached")
                    .joinToString("; ")
        }
        // Lossy-only download answer counts as walked too:
        // re-asking audio spends the same upstream budget.
        // Reached on a cache miss and on an explicit ask
        // bypassing its own negative; a tier-wrong-only
        // lossless list derives nothing here and the audio
        // hook is asked instead of settling on it.
        if (cross != null &&
            cross.second != LosslessQueryPolicy.Kind.RATE_LIMITED
        ) {
            deriveAnyAudioStream(
                cross.first.first.filter {
                    cachedDurationCompatible(it.durationMs, track)
                },
                quality,
            )
                ?.let { stream ->
                    return stream.copy(providerId = ext.id) to
                        "cached (from download hook answer)"
                }
        }
        rateLimitReason(ext)?.let { return null to it }
        val deferred = audioInFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    val result = queryAudioSourceOutcomeUncached(
                        ext, track, timeoutMs, ahead, explicitProbe, quality,
                    )
                    noteRateLimit(ext, result.second)
                    val kind = LosslessQueryPolicy.classify(
                        // Positive only when the stream is
                        // inside the asked tier: a 24-bit
                        // answer at plain Lossless cached as
                        // proof for five minutes while every
                        // playback attempt tier-rejected it
                        // and never re-asked for 16-bit.
                        hasLossless = result.first?.let {
                            isTierCorrectLossless(
                                it.codec, it.bitDepth, it.sampleRate,
                                quality,
                            )
                        } == true,
                        hasAny = result.first != null,
                        reason = result.second,
                    )
                    val putNowMs = System.currentTimeMillis()
                    if (shouldCacheOutcome(
                            audioOutcomeCache.get(key, putNowMs)?.second,
                            kind,
                            abandoned = "audio|$key" in abandonedAsks,
                        )
                    ) {
                        audioOutcomeCache.put(
                            key, result, kind, putNowMs,
                        )
                    }
                    result
                } finally {
                    audioInFlight.remove(key)
                    abandonedAsks.remove("audio|$key")
                }
            }
        }
        return try {
            deferred.await()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Caller gave up; the detached walk keeps running
            // and may cache a positive, never its negative.
            // Only mark if that exact walk is still registered:
            // add-after-remove leaked the mark forever and
            // poisoned every later negative for the track.
            if (audioInFlight[key] === deferred) {
                abandonedAsks.add("audio|$key")
            }
            throw cancelled
        }
    }

    /**
     * Best verified lossless file as a stream, for cross-hook
     * reuse, inside the tier [quality] asked for. Plain
     * Lossless (`cd`) derives the stated 16-bit CD-rate file
     * even when a 24-bit file sits in the same list — max
     * depth derived the 24-bit file and the playback tier
     * gate rejected it while the 16-bit file was right
     * there (P0-2). Only tier-wrong lossless derives null,
     * so the caller asks the audio hook instead of settling
     * on an answer playback cannot use. Hi-Res derives the
     * best depth/rate, 16-bit included as fallback. The
     * default keeps the historical Hi-Res behaviour for
     * callers that state no tier.
     */
    internal fun deriveAudioStream(
        files: List<DownloadFile>,
        quality: String = "hi-res",
    ): AudioStream? =
        files.filter {
            it.lossless && !it.url.isNullOrBlank() &&
                isTierCorrectLossless(
                    it.format, it.bitDepth, it.sampleRate, quality,
                )
        }
            .maxWithOrNull(
                compareBy<DownloadFile> { it.bitDepth ?: 0 }
                    .thenBy { it.sampleRate ?: 0 }
                    .thenBy { it.bitrateKbps ?: 0 },
            )?.let { file ->
                AudioStream(
                    url = file.url!!,
                    headers = file.headers,
                    mimeType = null,
                    durationMs = file.durationMs,
                    manifest = file.manifest,
                    bitDepth = file.bitDepth,
                    sampleRate = file.sampleRate,
                    codec = file.format,
                    source = file.provider,
                    bitrateKbps = file.bitrateKbps,
                    sizeBytes = file.sizeHint,
                    title = file.title,
                    artist = file.artist,
                    isrc = file.isrc,
                    isrcMatched = file.isrcMatched,
                )
            }

    /**
     * Best file as a stream, lossless or lossy, for cross-hook
     * reuse. The lossy fallback never re-picks a lossless
     * file the tier filter just refused: at plain Lossless a
     * 24-bit-only list beside a lossy file derives the lossy
     * file, and a 24-bit-only list alone derives null so the
     * audio hook still gets asked.
     */
    internal fun deriveAnyAudioStream(
        files: List<DownloadFile>,
        quality: String = "hi-res",
    ): AudioStream? =
        deriveAudioStream(files, quality) ?: files
            .filter { !it.lossless && !it.url.isNullOrBlank() }
            .maxWithOrNull(
                compareBy<DownloadFile> { it.bitrateKbps ?: 0 },
            )?.let { file ->
                AudioStream(
                    url = file.url!!,
                    headers = file.headers,
                    mimeType = null,
                    durationMs = file.durationMs,
                    manifest = file.manifest,
                    bitDepth = file.bitDepth,
                    sampleRate = file.sampleRate,
                    codec = file.format,
                    source = file.provider,
                    bitrateKbps = file.bitrateKbps,
                    sizeBytes = file.sizeHint,
                    title = file.title,
                    artist = file.artist,
                    isrc = file.isrc,
                    isrcMatched = file.isrcMatched,
                )
            }

    private suspend fun queryAudioSourceOutcomeUncached(
        ext: InstalledExtension,
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean = false,
        explicitProbe: Boolean = false,
        quality: String = "hi-res",
    ): Pair<AudioStream?, String?> = withContext(Dispatchers.IO) {
        if (!ext.enabled || !ext.hasAudioSource || !ext.audioEnabled) {
            return@withContext null to "audio hook not enabled"
        }
        // Tier ask reaches the script explicitly: plain Lossless
        // is `cd`, never the script's HI_RES default.
        val queryJson = AudioQuery.toJson(track, ahead = ahead, quality = quality)
        // Floor low enough to honour a caller's sub-budget (the
        // audio hook's cap beside the download hook) instead of
        // silently inflating it past the search deadline.
        val perExtTimeout = timeoutMs.coerceIn(500L, HookBudgets.AUDIO)
        // Playback asks as strongly as the picker (see
        // losslessHookAsk): explicit-probe-equivalent on
        // both paths, 429 bench still never pierced.
        val ask = losslessHookAsk(explicitProbe, downloadHook = false)
        // Late-lane identity follows the outcome-cache
        // identity (no track hint), so a picker race's late
        // answers are found by the playback ask and the
        // other way round.
        val lateKey = "audio|" + losslessCacheKey(ext, track, quality)
        // Provider-priority extensions race their providers in
        // parallel lanes instead of one sequential walk.
        raceProviderLanes(
            ext, Hook.AUDIO_SOURCE, queryJson, perExtTimeout,
            classify = { out ->
                if (outcomeFailure(
                        Outcome.parse(Hook.AUDIO_SOURCE, out),
                    ) != null
                ) {
                    LaneAnswerKind.NONE
                } else {
                    val stream = runCatching { AudioStream.parse(out) }
                        .getOrNull()
                    val verdict = stream?.let {
                        ExtensionIdentity.verdict(
                            ExtensionIdentity.claimOf(it), track,
                        )
                    }
                    when {
                        stream == null ||
                            verdict == ExtensionIdentity.Verdict.REJECT ->
                            LaneAnswerKind.NONE
                        // Known-lossy codec first: an AAC/MP3
                        // claiming 16-bit depth is lossy, never
                        // lossless — bit depth cannot rescue a
                        // lossy codec.
                        stream.codec?.lowercase() in
                            KNOWN_LOSSY_CODECS ->
                            LaneAnswerKind.LOSSY
                        stream.codec?.lowercase() in LOSSLESS_CODECS ||
                            (stream?.bitDepth ?: 0) >= 16 ->
                            if (verdict ==
                                ExtensionIdentity.Verdict.ACCEPT
                            ) {
                                LaneAnswerKind.VERIFIED_LOSSLESS
                            } else {
                                LaneAnswerKind.UNVERIFIED_LOSSLESS
                            }
                        else -> LaneAnswerKind.UNKNOWN_CODEC
                    }
                }
            },
            rejectionReason = { out ->
                runCatching { AudioStream.parse(out) }.getOrNull()
                    ?.let {
                        ExtensionIdentity.rejectionReason(
                            ExtensionIdentity.claimOf(it), track,
                        )
                    }
            },
            collectAllLanes = ask.collectAllLanes,
            explicitProbe = ask.explicitProbe,
            lateCacheKey = lateKey,
            // Only a tier-correct verified lossless ends the
            // race early: a fast 24-bit lane at plain
            // Lossless keeps collecting so the 16-bit lane
            // is in the candidate list, not stranded behind
            // a winner playback must tier-reject.
            earlyWin = { out ->
                val stream = runCatching { AudioStream.parse(out) }
                    .getOrNull()
                stream != null &&
                    ExtensionIdentity.verdict(
                        ExtensionIdentity.claimOf(stream), track,
                    ) == ExtensionIdentity.Verdict.ACCEPT &&
                    isTierCorrectLossless(
                        stream.codec, stream.bitDepth,
                        stream.sampleRate, quality,
                    )
            },
        )?.let { outcome ->
            // Ranked candidates: probe-verify an identity-less
            // lossless first, fall through to the next candidate
            // (lossy fallback included) only when the gate/probe
            // refuses it. Playback identity stays strict either
            // way — nothing unverified is returned. Tier rank
            // leads the walk (stable inside a rank, so lane
            // priority still decides equals): the selected
            // tier's file is tried before a tier-wrong
            // lossless from an earlier lane.
            var reason: String? = null
            val allCandidates = (outcome.candidates +
                takeLateLaneOuts(lateKey))
                .distinct()
                .mapNotNull { out ->
                    runCatching { AudioStream.parse(out) }.getOrNull()
                }
                .sortedBy {
                    candidateTierRank(it.codec, it.bitDepth, it.sampleRate, quality)
                }
            for (parsed in allCandidates) {
                val (stream, why) = verifiedAudio(parsed, track)
                if (stream != null) {
                    return@withContext stream.copy(
                        providerId = ext.id,
                    ) to listOfNotNull(outcome.diagnostic, reason)
                        .joinToString("; ").ifBlank { null }
                }
                if (reason == null) reason = why
            }
            return@withContext null to
                listOfNotNull(outcome.diagnostic, reason)
                    .joinToString("; ").ifBlank { null }
        }
        var failure: String? = null
        var hostNote: String? = null
        val startedMs = System.currentTimeMillis()
        val stream = withTimeoutOrNull(perExtTimeout + 250L) {
            val rt = getOrStartRuntime(ext) ?: run {
                failure = runtimeUnavailableReason(ext.id)
                    ?: "extension runtime failed to start"
                return@withTimeoutOrNull null
            }
            val out = runCatching {
                rt.call(
                    Hook.AUDIO_SOURCE, queryJson, perExtTimeout,
                    explicitProbe = ask.explicitProbe,
                )
            }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                failure = error.message ?: "audio hook failed"
                null
            } ?: return@withTimeoutOrNull null
            val outcome = Outcome.parse(Hook.AUDIO_SOURCE, out)
            outcomeFailure(outcome)?.let {
                failure = it
                return@withTimeoutOrNull null
            }
            // A named clean empty ("none (no catalogue hit)") is
            // diagnostic, not failure: it surfaces only when the
            // answer really is empty, never beside a usable stream
            // or over a gate rejection, which names itself better.
            val namedNone = outcomeNoneReason(outcome)
            hostNote = rt.lastHostNote
            val parsed = runCatching { AudioStream.parse(out) }
                .getOrElse { error ->
                    failure = error.message
                        ?: "audio hook answer unparseable"
                    null
                }
            if (parsed == null && failure == null) failure = namedNone
            parsed?.let { stream ->
                val (verified, reason) = verifiedAudio(stream, track)
                if (verified == null) failure = reason
                verified
            }?.copy(providerId = ext.id)
        }
        // Host-cut legs ride beside a usable answer too, so a
        // lossy-only diagnostic can name them, and beside a
        // named none or failure too: a script spelling the cut
        // as "proxy http 408" used to
        // hide which host the host actually refused and why.
        if (hostNote != null && failure?.contains("host cut") != true) {
            failure = listOfNotNull(failure, "host cut: $hostNote")
                .joinToString("; ")
        }
        if (stream == null && failure == null &&
            System.currentTimeMillis() - startedMs >= perExtTimeout
        ) {
            failure = "timeout after ${perExtTimeout}ms"
        }
        persistCircuitBreaker()
        stream to failure
    }

    /**
     * Queries one extension's `download.source` hook — see
     * [queryAudioSource] for why this is per-extension. [forStreaming]
     * queries the download hook of a streaming-enabled extension on
     * behalf of playback; the default requires the download toggle.
     */
    suspend fun queryDownloadSource(
        ext: InstalledExtension,
        track: TrackInfo,
        quality: String = "hi-res",
        timeoutMs: Long = HookBudgets.DOWNLOAD,
        forStreaming: Boolean = false,
    ): List<DownloadFile> =
        queryDownloadSourceOutcome(ext, track, quality, timeoutMs, forStreaming).first

    /** [queryDownloadSource] with the failure reason kept — see [queryAudioSourceOutcome]. */
    suspend fun queryDownloadSourceOutcome(
        ext: InstalledExtension,
        track: TrackInfo,
        quality: String = "hi-res",
        timeoutMs: Long = HookBudgets.DOWNLOAD,
        forStreaming: Boolean = false,
        explicitAsk: Boolean = !forStreaming,
    ): Pair<List<DownloadFile>, String?> {
        val gateKey = losslessGateKey(ext, track)
        val gateBudgetMs = timeoutMs.coerceAtLeast(500L) +
            GATE_TIMEOUT_GRACE_MS
        return try {
            withTimeoutOrNull(gateBudgetMs) {
                hookGate(gateKey).withLock {
                    queryDownloadSourceOutcomeLocked(
                        ext, track, quality, timeoutMs, forStreaming,
                        explicitAsk,
                    )
                }
            } ?: (emptyList<DownloadFile>() to
                "timeout after ${gateBudgetMs}ms waiting for " +
                "in-flight extension ask")
        } finally {
            sweepHookGates()
        }
    }

    private suspend fun queryDownloadSourceOutcomeLocked(
        ext: InstalledExtension,
        track: TrackInfo,
        quality: String = "hi-res",
        timeoutMs: Long = HookBudgets.DOWNLOAD,
        forStreaming: Boolean = false,
        // Explicit user ask (picker), independent of hook shape:
        // a download-only extension asked from the picker keeps
        // the probe-through-bench and collect-all-lanes benefits
        // even though eligibility reads the streaming toggle.
        explicitAsk: Boolean = !forStreaming,
    ): Pair<List<DownloadFile>, String?> {
        val enabled = ext.enabled &&
            if (forStreaming) ext.audioEnabled else ext.downloadEnabled
        if (!ext.hasDownloadSource || !enabled) {
            return emptyList<DownloadFile>() to "download hook not enabled"
        }
        val key = losslessCacheKey(ext, track, quality)
        val nowMs = System.currentTimeMillis()
        var own = downloadOutcomeCache.get(key, nowMs)
        // Late lanes from a playback early-win race finish
        // in the background; merge their verified files into
        // the cached union before serving it, or the picker
        // would list only the early winner forever while
        // the full union sat in the late-lane cache.
        if (own != null &&
            own.second == LosslessQueryPolicy.Kind.POSITIVE
        ) {
            val lateFiles = takeLateLaneOuts("download|$key")
                .flatMap { out ->
                    runCatching { DownloadFile.parseList(out) }
                        .getOrDefault(emptyList())
                }
                .filter { file ->
                    ExtensionIdentity.verdict(
                        ExtensionIdentity.claimOf(file), track,
                    ) == ExtensionIdentity.Verdict.ACCEPT &&
                        cachedDurationCompatible(
                            file.durationMs, track,
                        )
                }
            if (lateFiles.isNotEmpty()) {
                val merged = (own.first.first + lateFiles)
                    .distinctBy { it.url }
                if (merged.size != own.first.first.size) {
                    val mergedResult = merged to own.first.second
                    downloadOutcomeCache.put(
                        key, mergedResult, own.second, nowMs,
                    )
                    own = mergedResult to own.second
                }
            }
        }
        val cross = audioOutcomeCache.get(key, nowMs)
        // Alt-quality cross-read, mirroring the audio hook:
        // a 16-bit audio proof gathered at `cd` must serve a
        // `hi-res` playback download ask (and a 24-bit proof
        // at `hi-res` a `cd` ask only when tier-correct),
        // instead of the asymmetric miss re-walking the
        // catalogue or reading this hook's negative.
        val crossAltQuality = if (quality == "hi-res") "cd" else "hi-res"
        val crossAlt = audioOutcomeCache.get(
            losslessCacheKey(ext, track, crossAltQuality), nowMs,
        )
        // Playback: an audio-hook FLAC proof beats this
        // hook's cached negative instead of the negative
        // being read first (P0-2). Positive only here: a
        // lossy audio answer must not shrink the answer to
        // one derived row when the download hook lists the
        // full format set. An explicit picker ask skips the
        // derived row and asks the download hook for the
        // full union, which also replaces the negative
        // entry with the picker's own proof.
        if (!explicitAsk) {
            for (entry in listOfNotNull(cross, crossAlt)) {
                if (crossPositiveBeatsOwn(own?.second, entry.second)) {
                    entry.first.first?.takeIf { stream ->
                        isTierCorrectLossless(
                            stream.codec, stream.bitDepth,
                            stream.sampleRate, quality,
                        ) && cachedDurationCompatible(
                            stream.durationMs, track,
                        )
                    }?.let { stream ->
                        return listOf(deriveDownloadFile(stream)) to
                            "cached (from audio hook answer)"
                    }
                }
            }
        }
        if (own != null &&
            servesOwnCachedOutcome(own.second, explicitAsk)
        ) {
            val compatible = own.first.first.filter {
                cachedDurationCompatible(it.durationMs, track)
            }
            // A positive holding only a different cut's files
            // (duration no longer in the key) does not serve.
            if (own.second != LosslessQueryPolicy.Kind.POSITIVE ||
                compatible.isNotEmpty()
            ) {
                return compatible to
                    listOfNotNull(own.first.second, "cached")
                        .joinToString("; ")
            }
        }
        rateLimitReason(ext)?.let {
            return emptyList<DownloadFile>() to it
        }
        val deferred = downloadInFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    val result = queryDownloadSourceOutcomeUncached(
                        ext, track, quality, timeoutMs, forStreaming,
                        explicitAsk,
                    )
                    noteRateLimit(ext, result.second)
                    val kind = LosslessQueryPolicy.classify(
                        // Positive only with a file inside
                        // the asked tier: a 24-bit-only list
                        // at plain Lossless is not playback
                        // proof and must not sit in the cache
                        // as one for five minutes.
                        hasLossless = result.first.any {
                            isTierCorrectLossless(
                                it.format, it.bitDepth, it.sampleRate,
                                quality,
                            )
                        },
                        hasAny = result.first.isNotEmpty(),
                        reason = result.second,
                    )
                    val putNowMs = System.currentTimeMillis()
                    if (shouldCacheOutcome(
                            downloadOutcomeCache.get(key, putNowMs)
                                ?.second,
                            kind,
                            abandoned = "download|$key" in abandonedAsks,
                        )
                    ) {
                        downloadOutcomeCache.put(
                            key, result, kind, putNowMs,
                        )
                    }
                    result
                } finally {
                    downloadInFlight.remove(key)
                    abandonedAsks.remove("download|$key")
                }
            }
        }
        return try {
            deferred.await()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (downloadInFlight[key] === deferred) {
                abandonedAsks.add("download|$key")
            }
            throw cancelled
        }
    }

    /** A verified lossless stream as a download row, for cross-hook reuse. */
    internal fun deriveDownloadFile(stream: AudioStream): DownloadFile =
        DownloadFile(
            url = stream.url,
            manifest = stream.manifest,
            headers = stream.headers,
            format = stream.codec?.lowercase() ?: "flac",
            bitDepth = stream.bitDepth,
            sampleRate = stream.sampleRate,
            sizeHint = stream.sizeBytes,
            provider = stream.source,
            isrcMatched = stream.isrcMatched,
            bitrateKbps = stream.bitrateKbps,
            title = stream.title,
            artist = stream.artist,
            isrc = stream.isrc,
            durationMs = stream.durationMs,
        )

    private suspend fun queryDownloadSourceOutcomeUncached(
        ext: InstalledExtension,
        track: TrackInfo,
        quality: String = "hi-res",
        timeoutMs: Long = HookBudgets.DOWNLOAD,
        forStreaming: Boolean = false,
        explicitAsk: Boolean = !forStreaming,
    ): Pair<List<DownloadFile>, String?> = withContext(Dispatchers.IO) {
        val enabled = ext.enabled && if (forStreaming) ext.audioEnabled else ext.downloadEnabled
        if (!ext.hasDownloadSource || !enabled) {
            return@withContext emptyList<DownloadFile>() to "download hook not enabled"
        }
        val queryJson = DownloadQuery.toJson(track, quality = quality)
        val perExtTimeout = timeoutMs.coerceIn(500L, HookBudgets.DOWNLOAD)
        // Playback Stage 2 collects every lane and unions
        // every file exactly as the picker does, and probes
        // through a dead-host bench on both paths (see
        // losslessHookAsk; a 429 bench is never pierced).
        // First-union break was how playback settled on a
        // lossy or tier-wrong first lane while a later lane
        // held the FLAC the picker listed.
        val ask = losslessHookAsk(explicitAsk, downloadHook = true)
        val lateKey = "download|" + losslessCacheKey(ext, track, quality)
        raceProviderLanes(
            ext, Hook.DOWNLOAD_SOURCE, queryJson, perExtTimeout,
            classify = { out ->
                if (outcomeFailure(
                        Outcome.parse(Hook.DOWNLOAD_SOURCE, out),
                    ) != null
                ) {
                    LaneAnswerKind.NONE
                } else {
                    val files = runCatching {
                        DownloadFile.parseList(out)
                    }.getOrDefault(emptyList()).filter {
                        ExtensionIdentity.verdict(
                            ExtensionIdentity.claimOf(it), track,
                        ) != ExtensionIdentity.Verdict.REJECT
                    }
                    when {
                        files.isEmpty() -> LaneAnswerKind.NONE
                        files.any {
                            it.lossless &&
                                ExtensionIdentity.verdict(
                                    ExtensionIdentity.claimOf(it), track,
                                ) == ExtensionIdentity.Verdict.ACCEPT
                        } -> LaneAnswerKind.VERIFIED_LOSSLESS
                        files.any { it.lossless } ->
                            LaneAnswerKind.UNVERIFIED_LOSSLESS
                        else -> LaneAnswerKind.LOSSY
                    }
                }
            },
            rejectionReason = { out ->
                runCatching { DownloadFile.parseList(out) }
                    .getOrDefault(emptyList())
                    .firstNotNullOfOrNull {
                        ExtensionIdentity.rejectionReason(
                            ExtensionIdentity.claimOf(it), track,
                        )
                    }
            },
            collectAllLanes = ask.collectAllLanes,
            explicitProbe = ask.explicitProbe,
            lateCacheKey = lateKey,
            // Playback only: emit the first tier-valid
            // verified FLAC lane at once; the remaining
            // lanes keep running in the background and merge
            // into the cached union (see the locked ask).
            // The picker passes no predicate and still
            // collects the full union before listing.
            earlyWin = if (ask.emitEarlyTierWin) {
                { out: String ->
                    runCatching { DownloadFile.parseList(out) }
                        .getOrDefault(emptyList())
                        .any { file ->
                            file.lossless &&
                                isTierCorrectLossless(
                                    file.format, file.bitDepth,
                                    file.sampleRate, quality,
                                ) &&
                                ExtensionIdentity.verdict(
                                    ExtensionIdentity.claimOf(file),
                                    track,
                                ) ==
                                ExtensionIdentity.Verdict.ACCEPT
                        }
                }
            } else {
                null
            },
        )?.let { outcome ->
            // Same ranked walk as the audio hook: an
            // identity-less lossless file is probe-verified
            // before any lossy fallback is taken, and a refused
            // probe falls through instead of discarding it.
            // Every lane's files union on both paths, so
            // playback audition fallbacks and tier choice see
            // the same list the picker lists.
            var reason: String? = null
            val union = mutableListOf<DownloadFile>()
            val allCandidates = (outcome.candidates +
                takeLateLaneOuts(lateKey))
                .distinct()
            for (out in allCandidates) {
                val parsed = runCatching {
                    DownloadFile.parseList(out)
                }.getOrDefault(emptyList())
                val (files, why) = verifiedFiles(parsed, track)
                files.forEach { file ->
                    if (union.none { it.url == file.url }) {
                        union += file
                    }
                }
                if (reason == null) reason = why
            }
            if (union.isNotEmpty()) {
                return@withContext union to
                    listOfNotNull(outcome.diagnostic, reason)
                        .joinToString("; ").ifBlank { null }
            }
            return@withContext emptyList<DownloadFile>() to
                listOfNotNull(outcome.diagnostic, reason)
                    .joinToString("; ").ifBlank { null }
        }
        var failure: String? = null
        var hostNote: String? = null
        val startedMs = System.currentTimeMillis()
        val files = withTimeoutOrNull(perExtTimeout + 250L) {
            val rt = getOrStartRuntime(ext) ?: run {
                failure = runtimeUnavailableReason(ext.id)
                    ?: "extension runtime failed to start"
                return@withTimeoutOrNull null
            }
            val out = runCatching {
                rt.call(
                    Hook.DOWNLOAD_SOURCE, queryJson, perExtTimeout,
                    explicitProbe = ask.explicitProbe,
                )
            }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                failure = error.message ?: "download hook failed"
                null
            } ?: return@withTimeoutOrNull null
            val outcome = Outcome.parse(Hook.DOWNLOAD_SOURCE, out)
            outcomeFailure(outcome)?.let {
                failure = it
                return@withTimeoutOrNull null
            }
            val namedNone = outcomeNoneReason(outcome)
            hostNote = rt.lastHostNote
            runCatching { DownloadFile.parseList(out) }.getOrElse { error ->
                failure = error.message ?: "download hook answer unparseable"
                null
            }?.let { parsed ->
                val (kept, reason) = verifiedFiles(parsed, track)
                if (kept.isEmpty() && parsed.isNotEmpty()) {
                    failure = reason
                } else if (kept.isEmpty() && failure == null) {
                    failure = namedNone
                }
                kept
            }?.takeIf { it.isNotEmpty() }
        }
        // Host-cut legs ride beside a named none or failure too:
        // a script spelling the cut as "proxy http 408" used to
        // hide which host the host actually refused and why.
        if (hostNote != null && failure?.contains("host cut") != true) {
            failure = listOfNotNull(failure, "host cut: $hostNote")
                .joinToString("; ")
        }
        if (files.isNullOrEmpty() && failure == null &&
            System.currentTimeMillis() - startedMs >= perExtTimeout
        ) {
            failure = "timeout after ${perExtTimeout}ms"
        }
        persistCircuitBreaker()
        files.orEmpty() to failure
    }

    /**
     * Collects [deferreds] until all complete or [timeoutMs]
     * passes, keeping every answer that did complete. The
     * `awaitAll` + timeout this replaces discarded all answers
     * when one extension hung: a fast Qobuz answer vanished
     * because a slow extension never returned. Incomplete
     * deferreds are cancelled and reported through [onTimeout]
     * with their index, so the caller can name the extension.
     */
    internal suspend fun <T> awaitPartial(
        deferreds: List<kotlinx.coroutines.Deferred<T>>,
        timeoutMs: Long,
        onTimeout: (Int) -> Unit = {},
    ): List<T> {
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        while (deferreds.any { !it.isCompleted }) {
            val leftMs = deadlineMs - System.currentTimeMillis()
            if (leftMs <= 0L) break
            kotlinx.coroutines.delay(minOf(leftMs, 25L))
        }
        val completed = mutableListOf<T>()
        deferreds.forEachIndexed { index, deferred ->
            if (deferred.isCompleted && !deferred.isCancelled) {
                // A completed-but-failed deferred rethrows here;
                // per-extension queries already convert failures
                // to outcomes, so anything reaching this is a bug
                // in one extension's job and must not lose the rest.
                runCatching { deferred.getCompleted() }
                    .onSuccess { completed += it }
            } else {
                deferred.cancel()
                onTimeout(index)
            }
        }
        return completed
    }

    /**
     * Queries all enabled `audio.source` extensions in parallel
     * within [timeoutMs], keeping completed answers when one
     * hangs (see [awaitPartial]). Disabled extensions are never
     * called. [onDiagnostic] receives one line per extension
     * that timed out or errored, keyed by id.
     */
    suspend fun queryAudioSources(
        track: TrackInfo,
        timeoutMs: Long,
        ahead: Boolean = false,
        onDiagnostic: ((String) -> Unit)? = null,
    ): List<Pair<InstalledExtension, AudioStream>> = withContext(Dispatchers.IO) {
        val enabled = activeAudioExtensions()
        if (enabled.isEmpty()) return@withContext emptyList()
        kotlinx.coroutines.supervisorScope {
            val deferreds = enabled.map { ext ->
                async {
                    val (stream, error) =
                        queryAudioSourceOutcome(ext, track, timeoutMs, ahead)
                    if (stream == null && error != null) {
                        onDiagnostic?.invoke(
                            "${ext.manifest.name} (${ext.id}): $error",
                        )
                    }
                    stream?.let { ext to it }
                }
            }
            awaitPartial(deferreds, timeoutMs + 250L) { index ->
                val ext = enabled[index]
                onDiagnostic?.invoke(
                    "${ext.manifest.name} (${ext.id}): " +
                        "timeout after ${timeoutMs / 1000}s",
                )
            }.filterNotNull()
        }
    }

    /**
     * Queries all enabled `download.source` extensions in
     * parallel within [timeoutMs], keeping completed answers
     * when one hangs (see [awaitPartial]). Disabled extensions
     * are never called.
     */
    suspend fun queryDownloadSources(
        track: TrackInfo,
        quality: String = "hi-res",
        timeoutMs: Long = HookBudgets.DOWNLOAD,
        onDiagnostic: ((String) -> Unit)? = null,
    ): List<Pair<InstalledExtension, List<DownloadFile>>> =
        withContext(Dispatchers.IO) {
            val enabled = activeDownloadExtensions()
            if (enabled.isEmpty()) return@withContext emptyList()
            kotlinx.coroutines.supervisorScope {
                val deferreds = enabled.map { ext ->
                    async {
                        val (files, error) = queryDownloadSourceOutcome(
                            ext, track, quality, timeoutMs,
                        )
                        if (files.isEmpty() && error != null) {
                            onDiagnostic?.invoke(
                                "${ext.manifest.name} (${ext.id}): $error",
                            )
                        }
                        files.takeIf { it.isNotEmpty() }?.let { ext to it }
                    }
                }
                awaitPartial(deferreds, timeoutMs + 250L) { index ->
                    val ext = enabled[index]
                    onDiagnostic?.invoke(
                        "${ext.manifest.name} (${ext.id}): " +
                            "timeout after ${timeoutMs / 1000}s",
                    )
                }.filterNotNull()
            }
        }



    /**
     * One HTTP answer: status kept, so rate limits can keep stale cache
     * instead of wiping lists; [retryAfterMs] is the host's own backoff
     * hint on a 403/429, when it sent one.
     */
    internal data class HttpAnswer(val status: Int, val body: ByteArray?, val retryAfterMs: Long? = null)

    internal fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Int = 30_000): HttpAnswer {
        requireInstallUrl(url)
        mediaHttp.open(
            url = url,
            fixed = mapOf(
                "User-Agent" to "UMtify-ExtensionStore/1.0",
                "Accept" to "application/vnd.github+json, application/json",
            ),
            timeoutMs = 20_000,
            callTimeoutMs = callTimeoutMs,
        ).use { opened ->
            val code = opened.response.code
            if (code !in 200..299) {
                val hint = if (code == 403 || code == 429) {
                    RateLimitBackoff.hintMs(
                        opened.response.header("Retry-After"),
                        opened.response.header("X-RateLimit-Reset"),
                        System.currentTimeMillis(),
                    )
                } else {
                    null
                }
                return HttpAnswer(code, null, hint)
            }
            val out = ByteArrayOutputStream()
            opened.response.body.source().let { src ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) {
                        throw ExtensionException("Download larger than ${maxBytes / 1024 / 1024} MB")
                    }
                }
            }
            return HttpAnswer(code, out.toByteArray())
        }
    }

    /** A cached text answer; [staleReason] is set when a rate limit/failure kept the old copy. */
    data class CachedText(val text: String?, val staleReason: String? = null)

    /**
     * Orpheon's 6-hour disk cache with 403/429 stale-keep: a rate limit keeps
     * the old copy even on a forced refresh, and says so instead of failing.
     * A 403/429 also persists a per-URL backoff marker (the host's
     * Retry-After / rate-limit reset when sent, else 30 minutes); until it
     * expires the host is not re-hit at all — forced refresh included — so
     * re-entering the store cannot prolong a rate limit. Blocking: callers
     * must already be off the Main thread ([ExtensionStore.refresh] is).
     */
    fun cachedText(url: String, maxAgeMs: Long, maxBytes: Int, force: Boolean): CachedText {
        val dir = File(rootDir, "cache").apply { mkdirs() }
        val file = File(dir, ExtensionPackage.sha256(url.toByteArray()).take(24))
        val backoffFile = File(dir, file.name + ".backoff")
        val now = System.currentTimeMillis()
        val fresh = file.isFile && now - file.lastModified() < maxAgeMs
        if (!force && fresh) return CachedText(file.readText().ifEmpty { null })
        val backoff = runCatching {
            if (backoffFile.isFile) RateLimitBackoff.decode(backoffFile.readText()) else null
        }.getOrNull()
        if (backoff != null && now < backoff.first) {
            val reason = RateLimitBackoff.reason(backoff.second, backoff.first, now)
            if (file.isFile) return CachedText(file.readText().ifEmpty { null }, staleReason = reason)
            throw ExtensionException(reason)
        }
        val answer = runCatching { fetchBytes(url, maxBytes) }.getOrElse { error ->
            if (file.isFile) {
                return CachedText(
                    file.readText().ifEmpty { null },
                    staleReason = error.message ?: "network error",
                )
            }
            throw error
        }
        if (answer.status == 404) {
            runCatching { backoffFile.delete() }
            writeCache(file, "")
            return CachedText(null)
        }
        if (answer.status !in 200..299) {
            val limited = answer.status == 403 || answer.status == 429
            val reason = if (limited) {
                val until = System.currentTimeMillis() +
                    (answer.retryAfterMs ?: RateLimitBackoff.DEFAULT_MS)
                writeCache(backoffFile, RateLimitBackoff.encode(until, answer.status))
                RateLimitBackoff.reason(answer.status, until, System.currentTimeMillis())
            } else {
                "answered ${answer.status}"
            }
            if (file.isFile) {
                return CachedText(file.readText().ifEmpty { null }, staleReason = reason)
            }
            val host = runCatching { java.net.URI(url).host }.getOrNull() ?: "the host"
            throw ExtensionException(if (limited) reason else "$host $reason")
        }
        runCatching { backoffFile.delete() }
        val text = answer.body?.decodeToString().orEmpty()
        writeCache(file, text)
        return CachedText(text)
    }

    /** A small persisted store document (the discovery snapshot); null when absent/unreadable. */
    internal fun readStoreCache(name: String): String? {
        if (!::rootDir.isInitialized) return null
        val file = File(File(rootDir, "cache"), "store-$name")
        return runCatching { if (file.isFile) file.readText().ifEmpty { null } else null }.getOrNull()
    }

    internal fun writeStoreCache(name: String, text: String) {
        if (!::rootDir.isInitialized) return
        val dir = File(rootDir, "cache").apply { mkdirs() }
        writeCache(File(dir, "store-$name"), text)
    }

    private fun writeCache(file: File, text: String) {
        runCatching {
            // Unique tmp name: parallel discovery writes distinct cache files,
            // and a duplicate URL must not tear another writer's tmp file.
            val tmp = File(file.parentFile, file.name + ".tmp-" + System.nanoTime())
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }

    /**
     * Downloads a discovered repository's archive, cuts it to a package with
     * [ExtensionPackage.packFiles] (via [Archive]), and runs the same checks
     * as every other install. The repo slug is kept for update matching.
     */
    suspend fun prepareFromDiscovery(entry: Catalog.Entry): Result<PendingExtensionInstall> =
        withContext(Dispatchers.IO) {
            runCatching {
                requireInstallUrl(entry.url)
                val answer = fetchBytes(entry.url, GitHub.MAX_ARCHIVE, callTimeoutMs = 180_000)
                if (answer.status !in 200..299 || answer.body == null) {
                    throw ExtensionException("Archive download failed: HTTP ${answer.status}")
                }
                val pkg = ExtensionPackage.read(Archive.toPackage(answer.body))
                // No sha256 exists for a host-built archive, so bind the row
                // to the package by id, version and declared actions: a
                // repository that changed since discovery must be re-browsed,
                // not silently installed as the row the user tapped.
                checkEntryBinding(entry, pkg.manifest)
                checkInstallable(pkg.manifest)
                PendingExtensionInstall(
                    pkg = pkg,
                    sourceUrl = entry.url,
                    replacesExisting = _installed.value.any { it.id == pkg.manifest.id },
                    originRepo = entry.repo,
                )
            }
        }

    // ---- Repositories (index.json packs) ----

    fun addRepository(url: String): Result<Unit> = runCatching {
        val clean = url.trim()
        requireInstallUrl(clean)
        require(clean.startsWith("https://", ignoreCase = true)) { "Repository index must be an https:// URL" }
        if (clean !in _repositories.value) {
            _repositories.value = _repositories.value + clean
            persistRepositories()
        }
    }

    fun removeRepository(url: String) {
        _repositories.value = _repositories.value.filterNot { it == url }
        persistRepositories()
    }

    private fun persistRepositories() {
        if (::prefs.isInitialized) {
            prefs.edit().putString(
                KEY_REPOSITORIES,
                ExtJson.encodeToString(ListSerializer(String.serializer()), _repositories.value),
            ).apply()
        }
    }

    /**
     * Fetches and parses one repository `index.json` (https only, 1 MB cap).
     *
     * A repository's `blocked` list only hides that repository's own rows
     * ([Catalog.withoutBlockedEntries]). It never disables an installed or
     * hand-installed extension: no repository, official or user-added, has
     * a silent kill-switch over the user's installs. Turning an extension
     * off stays the user's own toggle in Installed.
     */
    suspend fun fetchCatalog(indexUrl: String): Result<Catalog> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = downloadBytes(indexUrl, MAX_INDEX_BYTES)
            Catalog.parse(bytes.decodeToString()).withoutBlockedEntries().audioOnly()
        }
    }

    /**
     * Binds a store row to the package actually downloaded: same id, same
     * version/versionCode, and, when the row declares actions, exactly
     * those actions. A mismatch refuses the install instead of presenting
     * a different package than the row the user tapped.
     */
    internal fun checkEntryBinding(entry: Catalog.Entry, manifest: Manifest) {
        require(manifest.id == entry.id) {
            "Package id ${manifest.id} does not match catalog entry ${entry.id}"
        }
        require(manifest.versionCode == entry.versionCode && manifest.version == entry.version) {
            "Package ${manifest.name} v${manifest.version} (${manifest.versionCode}) does not match " +
                "catalog entry v${entry.version} (${entry.versionCode}); check for updates and try again"
        }
        val rowActions = entry.preview().actionSet()
        if (rowActions.isNotEmpty()) {
            // A legacy manifest implicitly declares settings/storage, which
            // its row (built without settings) cannot show; accept either
            // representation, refuse anything else.
            val manifestActions = manifest.actionSet()
            val withoutImplicit = manifestActions - setOf(Action.SETTINGS_PAGE, Action.STORAGE)
            require(manifestActions == rowActions || withoutImplicit == rowActions) {
                "Package ${manifest.name} declares different actions than its catalog entry; " +
                    "check for updates and try again"
            }
        }
    }

    /** Index installs require a checksum: an empty sha256 is a refusal, not a skip. */
    internal fun checkIndexChecksum(entry: Catalog.Entry, bytes: ByteArray) {
        require(entry.sha256.isNotBlank()) {
            "\"${entry.name}\" has no sha256 in its repository index, so UMtify cannot verify " +
                "the download; refusing to install it from the index"
        }
        val actual = ExtensionPackage.sha256(bytes)
        require(actual.equals(entry.sha256, ignoreCase = true)) {
            "Package checksum mismatch for \"${entry.name}\" (index says ${entry.sha256.take(12)}…, got ${actual.take(12)}…)"
        }
    }

    /** Downloads a catalog entry's package, verifying sha256 and id before the install prompt. */
    suspend fun prepareFromCatalog(indexUrl: String, entry: Catalog.Entry): Result<PendingExtensionInstall> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(entry.sha256.isNotBlank()) {
                    "\"${entry.name}\" has no sha256 in its repository index, so UMtify cannot " +
                        "verify the download; refusing to install it from the index"
                }
                val url = Catalog.resolve(indexUrl, entry.url)
                requireInstallUrl(url)
                val bytes = downloadBytes(url, ExtensionPackage.MAX_ZIP, callTimeoutMs = 120_000)
                checkIndexChecksum(entry, bytes)
                val pkg = ExtensionPackage.read(bytes)
                checkEntryBinding(entry, pkg.manifest)
                checkInstallable(pkg.manifest)
                PendingExtensionInstall(
                    pkg = pkg,
                    sourceUrl = url,
                    replacesExisting = _installed.value.any { it.id == pkg.manifest.id },
                )
            }
        }

    // ---- Per-extension settings ----

    private fun settingsStore(id: String): FileStorage =
        settingsStores.computeIfAbsent(id) { FileStorage(File(extensionDir(id), "settings.json")) }

    private fun secretPrefsKey(id: String, storedKey: String) = SECRET_PREFIX + id + ":" + storedKey

    /** Stored JSON text for one setting cell, or null. Secrets live in encrypted prefs. */
    fun storedSetting(ext: InstalledExtension, setting: Setting, storedKey: String = setting.key): String? =
        if (setting.type == "secret") {
            if (::prefs.isInitialized) prefs.getString(secretPrefsKey(ext.id, storedKey), null) else null
        } else {
            settingsStore(ext.id).get(storedKey)
        }

    /** Persists one setting cell (JSON text, null clears) and notifies the extension. */
    fun setSetting(ext: InstalledExtension, setting: Setting, storedKey: String, jsonValue: String?) {
        if (setting.type == "secret") {
            if (::prefs.isInitialized) {
                val editor = prefs.edit()
                if (jsonValue == null) editor.remove(secretPrefsKey(ext.id, storedKey))
                else editor.putString(secretPrefsKey(ext.id, storedKey), jsonValue)
                editor.apply()
            }
        } else if (jsonValue == null) {
            settingsStore(ext.id).remove(storedKey)
        } else {
            settingsStore(ext.id).set(storedKey, jsonValue)
        }
        emitSettingEvent(ext, setting.key, pressed = false, cell = storedKey != setting.key)
    }

    /** A `button` setting has no value: pressing it is the event. */
    fun pressSettingButton(ext: InstalledExtension, setting: Setting) {
        emitSettingEvent(ext, setting.key, pressed = true, cell = false)
    }

    private fun emitSettingEvent(ext: InstalledExtension, key: String, pressed: Boolean, cell: Boolean) {
        if (!ext.enabled) return
        scope.launch {
            val rt = getOrStartRuntime(ext) ?: return@launch
            val json = buildString {
                append("{\"key\":\"").append(key).append("\"")
                if (pressed) append(",\"pressed\":true")
                if (cell) append(",\"network\":\"cell\"")
                append("}")
            }
            runCatching { rt.emit(ExtensionRuntime.EVENT_SETTING, json, HookBudgets.SETTING) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    /**
     * Failure text for a structured hook outcome, or null when the
     * answer is a clean found / not-found. A structured not-found
     * is an honest empty answer ("none" in diagnostics), not an
     * error; sign-in / rate-limited and friends stay errors.
     */
    internal fun outcomeFailure(outcome: Outcome?): String? =
        outcome
            ?.takeIf { it !is Outcome.Found && it !is Outcome.NotFound }
            ?.let {
                it.detail?.takeIf { detail -> detail.isNotBlank() }
                    ?.let { detail -> "${it.key}: $detail" } ?: it.key
            }

    /**
     * The named reason for a clean-empty answer, rendered as
     * `none (<reason>)`, or null when the extension named none.
     * This is the generic channel any hook may use — an
     * `outcome: "not-found"` with a detail, or a bare
     * `notFoundReason` — so a provider that answered empty says
     * why (no catalogue hit, no validated match, proxy error)
     * instead of collapsing into the same plain `none` as a
     * script that returned nothing at all.
     */
    internal fun outcomeNoneReason(outcome: Outcome?): String? =
        (outcome as? Outcome.NotFound)?.detail
            ?.takeIf { it.isNotBlank() }
            ?.let { "none ($it)" }

    // ---- Lyrics hooks ----

    /**
     * Every enabled `lyrics` provider, in installed order; first
     * usable answer per extension. Each provider's outcome is
     * recorded in [lyricsDiagnostics] (keyed by id) instead of
     * being log-only, and one hanging provider no longer loses
     * the answers that completed.
     */
    suspend fun queryLyrics(track: TrackInfo): List<Pair<InstalledExtension, LyricsResult>> =
        withContext(Dispatchers.IO) {
            val providers = activeLyricsExtensions()
            if (providers.isEmpty()) {
                _lyricsDiagnostics.value = emptyList()
                return@withContext emptyList()
            }
            val outcomes = ConcurrentHashMap<String, LyricsDiagnostic>()
            val answers = kotlinx.coroutines.supervisorScope {
                val deferreds = providers.map { ext ->
                    async {
                        fun note(kind: LyricsDiagnostic.Kind, detail: String = "") {
                            outcomes[ext.id] = LyricsDiagnostic(
                                extensionId = ext.id,
                                kind = kind,
                                detail = detail,
                                atMs = System.currentTimeMillis(),
                            )
                        }
                        val rt = getOrStartRuntime(ext) ?: run {
                            note(
                                LyricsDiagnostic.Kind.UNAVAILABLE,
                                runtimeUnavailableReason(ext.id)
                                    ?: "runtime failed to start",
                            )
                            return@async null
                        }
                        val out = runCatching {
                            rt.call(Hook.LYRICS, track.toJson(), HookBudgets.LYRICS)
                        }.getOrElse { e ->
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Log.w(TAG, "${ext.manifest.name} lyrics hook: ${e.message}")
                            note(LyricsDiagnostic.Kind.ERROR, e.message ?: "lyrics hook failed")
                            null
                        } ?: run {
                            if (!outcomes.containsKey(ext.id)) note(LyricsDiagnostic.Kind.NONE)
                            return@async null
                        }
                        val outcome = Outcome.parse(Hook.LYRICS, out)
                        if (outcome != null && outcome !is Outcome.Found) {
                            note(
                                LyricsDiagnostic.Kind.ERROR,
                                outcome.detail?.takeIf { it.isNotBlank() }
                                    ?.let { "${outcome.key}: $it" }
                                    ?: outcome.key,
                            )
                            return@async null
                        }
                        val parsed = runCatching {
                            LyricsResult.parse(out, ext.manifest.name)
                        }.getOrElse { e ->
                            note(LyricsDiagnostic.Kind.ERROR, e.message ?: "unparseable lyrics")
                            null
                        }
                        if (parsed == null) {
                            if (!outcomes.containsKey(ext.id)) note(LyricsDiagnostic.Kind.NONE)
                            null
                        } else {
                            note(LyricsDiagnostic.Kind.RETURNED)
                            ext to parsed
                        }
                    }
                }
                awaitPartial(deferreds, HookBudgets.LYRICS + 1_000L) { index ->
                    val ext = providers[index]
                    outcomes[ext.id] = LyricsDiagnostic(
                        extensionId = ext.id,
                        kind = LyricsDiagnostic.Kind.TIMEOUT,
                        atMs = System.currentTimeMillis(),
                    )
                }.filterNotNull()
            }
            _lyricsDiagnostics.value =
                providers.mapNotNull { outcomes[it.id] }
            answers
        }

    /**
     * Per-extension WebView profile name from the removed sign-in
     * stack, kept only so uninstall can delete a migrated
     * extension's orphaned profile (provider cookies) instead of
     * leaving it on disk. Sanitized id plus a short hash so two
     * ids that sanitize alike still get separate profiles.
     */
    private fun authProfileName(extensionId: String): String {
        val clean = extensionId.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)
            .ifEmpty { "extension" }
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(extensionId.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(8)
        return "umtify_ext_${clean}_$hash"
    }

    /**
     * Deletes the per-extension WebView profile on the main thread.
     * Best-effort: where the WebView has no multi-profile support there
     * is no isolated profile to delete, and a profile still held by a
     * living WebView refuses deletion until that view is gone.
     */
    private fun deleteAuthProfile(extensionId: String) {
        if (!::appContext.isInitialized) return
        Handler(Looper.getMainLooper()).post {
            runCatching {
                if (androidx.webkit.WebViewFeature.isFeatureSupported(
                        androidx.webkit.WebViewFeature.MULTI_PROFILE,
                    )
                ) {
                    androidx.webkit.ProfileStore.getInstance()
                        .deleteProfile(authProfileName(extensionId))
                }
            }.onFailure { error ->
                Log.w(TAG, "Could not delete auth profile for $extensionId: ${error.message}")
            }
        }
    }

    private val hostImpl = object : Host {
        override fun log(extensionId: String, message: String) {
            Log.d("Ext[$extensionId]", message)
        }

        override fun storage(extensionId: String): Storage =
            storages.computeIfAbsent(extensionId) { FileStorage(File(extensionDir(extensionId), "storage.json")) }

        override fun setting(extensionId: String, key: String): String? {
            val ext = _installed.value.firstOrNull { it.id == extensionId } ?: return null
            val setting = ext.manifest.settings.firstOrNull { it.key == Setting.baseKey(key) } ?: return null
            return storedSetting(ext, setting, key)
        }

        override fun notify(extensionId: String, text: String) {
            Log.d("Ext[$extensionId]", "notify: $text")
            if (!::appContext.isInitialized) return
            val name = _installed.value.firstOrNull { it.id == extensionId }?.manifest?.name ?: extensionId
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    Toast.makeText(appContext, "$name: ${text.take(200)}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        override fun metered(): Boolean = AppSettings.meteredConnection.value ?: false

    }

    private class FileStorage(private val file: File) : Storage {
        private val map = ConcurrentHashMap<String, String>()
        private val ser = MapSerializer(String.serializer(), String.serializer())

        init {
            if (file.isFile) {
                runCatching {
                    val loaded = ExtJson.decodeFromString(ser, file.readText())
                    map.putAll(loaded)
                }
            }
        }

        override fun get(key: String): String? = map[key]

        // Synchronized whole-file flush via tmp + rename: race
        // lanes and the main runtime write concurrently, and an
        // unsynchronized truncate+write could tear the JSON or
        // let an older snapshot revert newer keys.
        @Synchronized
        override fun set(key: String, json: String) {
            map[key] = json
            flush()
        }

        @Synchronized
        override fun remove(key: String) {
            map.remove(key)
            flush()
        }

        override fun size(): Int = map.entries.sumOf { it.key.length + it.value.length }

        fun snapshot(): Map<String, String> = map.toMap()

        private fun flush() {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(ExtJson.encodeToString(ser, map.toMap()))
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            }
        }
    }
}

/**
 * Persisted 403/429 backoff for store discovery: how long to leave a
 * rate-limited host alone, and how to say so. The host's own hint wins
 * (`Retry-After` seconds, else GitHub's `X-RateLimit-Reset` epoch seconds),
 * clamped so a bogus hint can neither hammer the host nor lock discovery
 * out for longer than the 6-hour cache it protects.
 */
internal object RateLimitBackoff {
    const val DEFAULT_MS = 30 * 60_000L
    const val MIN_MS = 60_000L
    const val MAX_MS = 6 * 3600_000L

    /** The host's backoff hint in milliseconds, or null when it sent none usable. */
    fun hintMs(retryAfter: String?, rateLimitReset: String?, nowMs: Long): Long? {
        retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let { seconds ->
            if (seconds >= MAX_MS / 1000) return MAX_MS
            return (seconds * 1000).coerceIn(MIN_MS, MAX_MS)
        }
        rateLimitReset?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { resetEpochSec ->
            if (resetEpochSec >= (nowMs + MAX_MS) / 1000) return MAX_MS
            return (resetEpochSec * 1000 - nowMs).coerceIn(MIN_MS, MAX_MS)
        }
        return null
    }

    fun encode(untilMs: Long, status: Int): String = "$untilMs $status"

    /** (retry-at epoch ms, HTTP status), or null when the marker is unreadable. */
    fun decode(text: String): Pair<Long, Int>? {
        val parts = text.trim().split(' ')
        if (parts.size != 2) return null
        val until = parts[0].toLongOrNull() ?: return null
        val status = parts[1].toIntOrNull() ?: return null
        return until to status
    }

    fun reason(status: Int, untilMs: Long, nowMs: Long): String {
        val minutes = ((untilMs - nowMs).coerceAtLeast(0) + 59_999) / 60_000
        return "rate limited ($status), retry in ~$minutes min"
    }
}
