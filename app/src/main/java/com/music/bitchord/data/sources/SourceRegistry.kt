package com.music.bitchord.data.sources

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.permits
import com.music.bitchord.data.sources.addon.AddonClient
import com.music.bitchord.data.sources.addon.AddonException
import com.music.bitchord.data.sources.addon.DetectedFormat
import com.music.bitchord.data.sources.addon.SourceFormats
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.extensions.ExtensionManager
import com.music.bitchord.extensions.InstalledExtension
import com.music.bitchord.playback.audio.LosslessOutput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import java.util.UUID

/**
 * One configured source: which protocol, which index.
 *
 * Stored in encrypted prefs — [baseUrl] is a module index the user called
 * "for my private use", not something to leave sitting in plain-text
 * SharedPreferences on a device someone else might get into.
 */
@Serializable
data class SourceConfig(
    val id: String = UUID.randomUUID().toString(),
    val kind: SourceKind,
    /** What the user called it. Blank falls back to the server's host, or the kind's own label. */
    val label: String = "",
    val baseUrl: String = "",
    /** JioSaavn, Archive, and Jamendo are disabled by default. YouTube Music & SoundCloud enabled. */
    val enabled: Boolean = when {
        kind == SourceKind.YOUTUBE -> true
        kind == SourceKind.SOUNDCLOUD -> true
        kind == SourceKind.JIOSAAVN -> false
        kind == SourceKind.INTERNET_ARCHIVE -> false
        kind == SourceKind.JAMENDO -> false
        else -> true
    },
    /**
     * The addon's `allowDownloads`, as its manifest last said. Stored rather
     * than asked each time so the answer is there without a request — see
     * [checkValidLossless] for why that matters.
     */
    val allowDownloads: Boolean = true,
    /**
     * The addon's `checkValidLossless`, as its manifest last said. Has to be
     * stored: the promise is that a gated addon is not contacted at all while
     * no lossless output is connected, and asking it for its manifest would
     * already break that. Refreshed whenever the manifest is next read.
     */
    val checkValidLossless: Boolean = false,
    /** True for metadata/lyrics-only extensions that do not stream audio. */
    val metadataOnly: Boolean = false,
    /** Explicit toggle for Group 2 DOWNLOAD PROVIDERS (null inherits [enabled]). */
    val downloadEnabled: Boolean? = null,
) {
    /** Whether this source is shut out right now because it needs an output that isn't connected. */
    val awaitsLosslessOutput: Boolean
        get() = checkValidLossless && !LosslessOutput.capable

    /** Whether this source can directly stream audio in Group 1 (`AUDIO STREAMING`). */
    val isStreamingCapable: Boolean
        get() = !metadataOnly &&
            kind != SourceKind.EXTENSION &&
            !(id.contains("jellyfin", ignoreCase = true) && baseUrl.isBlank()) &&
            !(label.contains("jellyfin", ignoreCase = true) && baseUrl.isBlank())

    /** Whether this source is enabled in Group 2 (`DOWNLOAD PROVIDERS`). */
    val isDownloadEnabled: Boolean
        get() = when {
            metadataOnly -> false
            kind == SourceKind.YOUTUBE -> allowDownloads && (downloadEnabled ?: enabled)
            kind == SourceKind.ADDON -> enabled && (downloadEnabled ?: enabled)
            else -> enabled && allowDownloads && (downloadEnabled ?: enabled)
        }

    /**
     * The two manifest switches, without the parts of the config
     * the user set. [downloadEnabled] is the user's toggle, not
     * manifest policy: copying it from a manifest-derived config
     * wiped the user's streaming/download choice on refresh.
     */
    internal fun withPolicyOf(other: SourceConfig) =
        copy(
            allowDownloads = other.allowDownloads,
            checkValidLossless = other.checkValidLossless,
        )

    /** What the sources screen and the player show. Never blank. */
    val displayName: String
        get() = label.ifBlank {
            baseUrl.takeIf { it.isNotBlank() }
                ?.let { runCatching { Uri.parse(it).host }.getOrNull() }
                ?: kind.label
        }

    /** Whether this has enough filled in to be worth contacting at all. */
    val isComplete: Boolean
        get() = !kind.needsServer || baseUrl.isNotBlank()
}

/**
 * The user's sources, always tried in the fixed order [SourceKind] declares:
 * their own addons first, then JioSaavn, then YouTube Music.
 *
 * [SourceKind.YOUTUBE] is seeded on first run and cannot be deleted, only
 * disabled — it needs no configuration, so a "remove" would delete something
 * the user could not then re-create by typing anything in, it would just be a
 * switch that hides itself. Addons are entirely optional: with none
 * configured, YouTube is the only active source on a fresh install. JioSaavn
 * is present but off until the user accepts its catalogue-matching risk.
 */
object SourceRegistry {

    private const val TAG = "BitChord"

    private lateinit var prefs: SharedPreferences

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Every configured source, enabled or not. */
    val configs = MutableStateFlow<List<SourceConfig>>(emptyList())

    private val _unifiedOrder = MutableStateFlow<List<String>>(emptyList())
    /** Unified priority order of built-in/addon IDs and `ext:<extensionId>` keys. */
    val unifiedOrder = _unifiedOrder.asStateFlow()

    /**
     * Built instances, keyed by config id, rebuilt whenever [configs] changes.
     *
     * Held rather than constructed per call so that a source with any warmed
     * state — a module whose index has already been fetched — keeps it across
     * tracks instead of re-probing on every resolve.
     */
    private var instances: Map<String, MusicSource> = emptyMap()

    fun init(context: Context) {
        // Same repair and degradation as AuthStore; see EncryptedPrefs.
        prefs = EncryptedPrefs.open(context, "bitchord_sources", "bitchord_sources_plain")

        val stored = prefs.getString(KEY_SOURCES, null)?.let(::decodeStored) ?: emptyList()
        val defaultSourcesV4Done = prefs.getBoolean(KEY_DEFAULT_SOURCES_V4, false)
        val umtifyFirstV5Done = prefs.getBoolean(KEY_UMTIFY_FIRST_V5, false)
        val after = sourcesForInit(
            stored,
            applyDefaultSourcesV4 = !defaultSourcesV4Done,
            promoteUmtifyFirst = !umtifyFirstV5Done,
        )

        // Publish state and the migration marker in one preferences edit.
        publish(after, persist = false)
        syncBuiltInLosslessFlags(after)
        val storedUnified = prefs.getString(KEY_UNIFIED_ORDER, null)?.let { raw ->
            runCatching { json.decodeFromString(ListSerializer(String.serializer()), raw) }.getOrNull()
        }
        _unifiedOrder.value = storedUnified ?: buildDefaultUnifiedOrder(after)
        if (storedUnified == null) {
            prefs.edit()
                .putString(KEY_UNIFIED_ORDER, json.encodeToString(ListSerializer(String.serializer()), _unifiedOrder.value))
                .apply()
        }
        if (after != stored || !defaultSourcesV4Done || !umtifyFirstV5Done) {
            prefs.edit()
                .putString(KEY_SOURCES, json.encodeToString(ListSerializer(SourceConfig.serializer()), after))
                .putBoolean(KEY_JIOSAAVN_OPT_IN_V1, true)
                .putBoolean(KEY_DEFAULT_SOURCES_V2, true)
                .putBoolean(KEY_YOUTUBE_FALLBACK_ORDER_V3, true)
                .putBoolean(KEY_DEFAULT_SOURCES_V4, true)
                .putBoolean(KEY_UMTIFY_FIRST_V5, true)
                .apply()
        }
    }

    /**
     * Built-in seeding and one-time source migrations, kept pure for tests.
     */
    internal fun sourcesForInit(
        stored: List<SourceConfig>,
        forceJioSaavnOff: Boolean = false,
        applyDefaultSourcesV2: Boolean = false,
        applyDefaultSourcesV4: Boolean = false,
        promoteUmtifyFirst: Boolean = false,
    ): List<SourceConfig> {
        // Default order:
        // 1. SoundCloud (Default: ON)
        // 2. JioSaavn (Default: OFF)
        // 3. YouTube Music (Always on)
        // 4. Jamendo (Default: OFF)
        // 5. Internet Archive (Default: OFF)
        val defaultOrder = listOf(
            SourceConfig(kind = SourceKind.JIOSAAVN, enabled = false),
            SourceConfig(kind = SourceKind.YOUTUBE, enabled = true),
            SourceConfig(kind = SourceKind.JAMENDO, enabled = false),
            SourceConfig(kind = SourceKind.INTERNET_ARCHIVE, enabled = false),
        )

        if (stored.isEmpty()) {
            return defaultOrder
        }

        // Purge legacy built-in UMtify HQ addon, SoundCloud, modules, and empty jellyfin entries
        var list = stored.filterNot {
            it.id == "prebundled_addon_umtifyhq" ||
                it.baseUrl.contains("umtifyhq", ignoreCase = true) ||
                it.kind == SourceKind.SOUNDCLOUD ||
                it.kind == SourceKind.MODULE ||
                it.kind == SourceKind.EXTENSION ||
                (it.id.contains("jellyfin", ignoreCase = true) && it.baseUrl.isBlank()) ||
                (it.label.contains("jellyfin", ignoreCase = true) && it.baseUrl.isBlank())
        }

        // Add any missing built-in kinds
        val missing = BUILT_IN_KINDS
            .filter { kind -> list.none { it.kind == kind } }
            .map { SourceConfig(kind = it) }

        list = list + missing

        // Stored user toggles and manifest policy survive
        // restart verbatim. This used to rewrite every config
        // on init (allowDownloads = true, downloadEnabled =
        // enabled), so a download-off/streaming-on choice and
        // an addon's allowDownloads=false both reset on every
        // launch. Only a never-set download toggle inherits
        // the streaming switch, via isDownloadEnabled's null
        // handling — nothing is written here.
        val listWithLabels = list

        if (applyDefaultSourcesV4) {
            val userAddons = listWithLabels.filter { it.kind.isUserAdded }
            val js = listWithLabels.firstOrNull { it.kind == SourceKind.JIOSAAVN }?.copy(enabled = false)
                ?: SourceConfig(kind = SourceKind.JIOSAAVN, enabled = false)
            val yt = listWithLabels.firstOrNull { it.kind == SourceKind.YOUTUBE }?.copy(enabled = true)
                ?: SourceConfig(kind = SourceKind.YOUTUBE, enabled = true)
            val ja = listWithLabels.firstOrNull { it.kind == SourceKind.JAMENDO }?.copy(enabled = false)
                ?: SourceConfig(kind = SourceKind.JAMENDO, enabled = false)
            val ia = listWithLabels.firstOrNull { it.kind == SourceKind.INTERNET_ARCHIVE }?.copy(enabled = false)
                ?: SourceConfig(kind = SourceKind.INTERNET_ARCHIVE, enabled = false)

            return userAddons + listOf(js, ja, ia, yt)
        }

        return listWithLabels.map { config ->
            when {
                config.kind == SourceKind.YOUTUBE -> config.copy(enabled = true)
                config.kind == SourceKind.JIOSAAVN && (forceJioSaavnOff || applyDefaultSourcesV4) -> config.copy(enabled = false)
                else -> config
            }
        }
    }

    /**
     * Decodes a stored source list one entry at a time rather than as a
     * single list, so one entry naming a kind this build no longer has —
     * left over from before a kind was retired — doesn't take every other
     * entry down with it. A strict `List<SourceConfig>` decode fails whole:
     * one bad enum value and the user's real, working module config is
     * silently gone along with it.
     */
    private fun decodeStored(raw: String): List<SourceConfig> {
        val elements = runCatching { json.parseToJsonElement(raw).jsonArray }
            .getOrElse { return emptyList() }
        return elements.mapNotNull { element ->
            runCatching { json.decodeFromJsonElement(SourceConfig.serializer(), element) }
                .onFailure { TrackLog.w(TAG, "dropping unreadable stored source: ${it.message}") }
                .getOrNull()
        }
    }

    /**
     * The enabled sources, in configured priority order.
     *
     * The user's standing choice and nothing else. Both playback and downloads
     * start here, so disabling JioSaavn or an addon excludes it from both. A
     * stream is budgeted further by [activeForPlayback]; downloads deliberately
     * apply no connection-quality ceiling — see [SourceResolver.forDownload].
     */
    fun active(): List<MusicSource> =
        enabledConfigs(configs.value)
            // Admission parity with the download picker: a
            // checkValidLossless addon (Deezer) feeds playback
            // whenever the listener's lossless gate is open, even
            // on speaker/SBC Bluetooth. The output test alone shut
            // its picker FLAC out of audition forever while Qobuz
            // 24-bit was tier-excluded, settling AAC High. With
            // the gate closed (non-lossless tier / streaming off /
            // manual offline) the addon promise holds: not asked.
            .filter {
                playbackAdmitted(
                    it, LosslessOutput.capable, losslessGateOpen(),
                ) && it.isStreamingCapable
            }
            .mapNotNull { instances[it.id] }

    /** Listener's lossless gate, assembled where the settings live. */
    internal fun losslessGateOpen(): Boolean =
        LosslessPolicy.losslessAllowed(
            AppSettings.effectiveAudioQuality,
            AppSettings.enableLosslessStreaming.value,
        ) && !AppSettings.isManualOfflineMode.value

    /** Pure admission verdict, for tests. */
    internal fun playbackAdmitted(
        config: SourceConfig,
        losslessOutputCapable: Boolean,
        losslessGateOpen: Boolean,
    ): Boolean =
        !config.checkValidLossless || losslessOutputCapable || losslessGateOpen

    /**
     * Why [config] is shut out of playback right now, or null when it
     * is admitted (or simply switched off, which needs no diagnostic:
     * the picker excludes it too). Pure, for tests: the output answer
     * is passed in rather than read from [LosslessOutput].
     */
    internal fun playbackExclusionReason(
        config: SourceConfig,
        losslessOutputCapable: Boolean,
        losslessGateOpen: Boolean = false,
    ): String? = when {
        !config.enabled || !config.isComplete || config.metadataOnly -> null
        !playbackAdmitted(config, losslessOutputCapable, losslessGateOpen) ->
            "not asked for playback: checkValidLossless addon needs a " +
                "lossless output (wired/USB/HDMI or LDAC-class Bluetooth) " +
                "or an open lossless gate; download picker only until then"
        else -> null
    }

    /**
     * Enabled sources playback will not ask, each with its exact
     * reason — the diagnostic half of [active]'s admission gate, so
     * a provider the picker lists (Deezer FLAC) never just goes
     * missing from the playback walk and the Audio Pipeline.
     */
    fun playbackExclusions(): List<Pair<SourceConfig, String>> =
        configs.value.mapNotNull { config ->
            playbackExclusionReason(
                config, LosslessOutput.capable, losslessGateOpen(),
            )
                ?.let { config to it }
        }

    /**
     * Any enabled addon at all, whatever output is connected and
     * whichever group toggle it carries. The lossless-mirrors lane
     * is not the addon itself, so a checkValidLossless addon
     * awaiting an output must not also shut the mirrors out of
     * playback while the picker asks them.
     */
    fun hasEnabledAddon(): Boolean =
        configs.value.any {
            it.enabled && it.isComplete && !it.metadataOnly &&
                it.kind == SourceKind.ADDON
        }

    /**
     * Whether a cached candidate from [configId] may serve playback:
     * enabled and complete, and not a checkValidLossless addon
     * awaiting a lossless output. The picker may cache its FLAC;
     * playing that cached URL through a non-lossless output would
     * circumvent the very gate [active] enforces, so reuse waits
     * for the same capable output that admits the addon itself.
     */
    fun isSourceEnabledForPlayback(configId: String): Boolean =
        config(configId)?.let {
            it.enabled && it.isComplete && !it.metadataOnly &&
                playbackAdmitted(
                    it, LosslessOutput.capable, losslessGateOpen(),
                )
        } == true

    /** Enabled custom addons. */
    fun activeAddonSources(): List<AddonSource> =
        active().filterIsInstance<AddonSource>()

    /**
     * All addons enabled for downloads in Group 2 (`DOWNLOAD PROVIDERS`).
     * Bypasses playback output gating (`awaitsLosslessOutput`) and error cooldown
     * so explicit download format checks always query configured addons directly.
     */
    fun downloadableAddonSources(): List<AddonSource> =
        configs.value
            .filter { it.isComplete && it.kind == SourceKind.ADDON && it.isDownloadEnabled && !it.metadataOnly }
            .map { AddonSource(it, forDownload = true) }

    /** Group 1 (`AUDIO STREAMING`): only sources with direct audio/FLAC streaming capability. */
    fun streamingGroupConfigs(all: List<SourceConfig> = configs.value): List<SourceConfig> =
        all.filter { it.isStreamingCapable }

    /** Group 2 (`DOWNLOAD PROVIDERS`): download-capable custom addons, JioSaavn & YouTube Music. */
    fun downloadGroupConfigs(all: List<SourceConfig> = configs.value): List<SourceConfig> =
        all.filter {
            !it.metadataOnly &&
                !(it.id.contains("jellyfin", ignoreCase = true) && it.baseUrl.isBlank()) &&
                !(it.label.contains("jellyfin", ignoreCase = true) && it.baseUrl.isBlank()) &&
                (it.kind == SourceKind.ADDON ||
                    it.kind == SourceKind.JIOSAAVN ||
                    it.kind == SourceKind.YOUTUBE)
        }

    fun isDownloadProviderEnabled(predicate: (SourceConfig) -> Boolean): Boolean =
        configs.value.any { predicate(it) && it.isDownloadEnabled }

    /**
     * Top [limit] enabled healthy audio-capable sources in Group 1 (`AUDIO STREAMING`)
     * order, automatically skipping YouTube fallback, metadata-only / no-endpoint extensions,
     * and sources in 5-minute error cooldown.
     */
    fun topPlaybackSources(limit: Int = 4): List<MusicSource> =
        activeForPlayback()
            .filter { source ->
                val cfg = config(source.configId)
                source.kind != SourceKind.YOUTUBE &&
                    cfg?.isStreamingCapable == true &&
                    !SourceHealthTracker.isInErrorCooldown(source.configId)
            }
            .take(limit)

    /** Top [limit] enabled healthy audio-capable sources eligible for download racing. */
    fun topDownloadSources(limit: Int = 4): List<MusicSource> =
        activeForDownload()
            .filter { source ->
                val cfg = config(source.configId)
                source.kind != SourceKind.YOUTUBE &&
                    cfg?.metadataOnly != true &&
                    !SourceHealthTracker.isInErrorCooldown(source.configId)
            }
            .take(limit)

    /**
     * Download-eligible sources respecting Group 2 (`DOWNLOAD PROVIDERS`) toggles.
     */
    fun activeForDownload(): List<MusicSource> =
        configs.value
            .filter { it.isComplete && !it.metadataOnly && it.isDownloadEnabled }
            .mapNotNull { config ->
                if (config.kind == SourceKind.ADDON) {
                    AddonSource(config, forDownload = true)
                } else {
                    instances[config.id]
                }
            }

    /**
     * Records what an addon's manifest said about downloads and lossless
     * output, if it changed.
     *
     * Does not rebuild the source the way an edit does — see [configuredBy] —
     * because nothing about where it points has changed, and this is called
     * from inside that source's own requests.
     */
    fun updatePolicy(configId: String, allowDownloads: Boolean, checkValidLossless: Boolean) {
        val current = config(configId) ?: return
        if (current.allowDownloads == allowDownloads && current.checkValidLossless == checkValidLossless) return
        TrackLog.d(
            TAG,
            "${current.displayName}: manifest now says allowDownloads=$allowDownloads " +
                "checkValidLossless=$checkValidLossless",
        )
        publish(
            configs.value.map {
                if (it.id == configId) it.copy(allowDownloads = allowDownloads, checkValidLossless = checkValidLossless) else it
            },
        )
    }

    /** The common eligibility gate used by playback and download source walks. */
    internal fun enabledConfigs(configs: List<SourceConfig>): List<SourceConfig> =
        configs.filter { it.enabled && it.isComplete }

    fun ensureUmtifyHqEnabled() {
        // Legacy built-in UMtify HQ addon removed; no-op.
    }

    /**
     * The built-in lossless providers gate on AppSettings flags, while their
     * switches live here as source configs. Keep the two in step: enabling
     * Jamendo/Archive in Sources used to flip the config while the provider
     * still read its own flag as off, so the source never answered.
     */
    private fun syncBuiltInLosslessFlags(configs: List<SourceConfig>) {
        configs.firstOrNull { it.kind == SourceKind.JAMENDO }?.let {
            if (AppSettings.enableJamendoLossless.value != it.enabled) {
                AppSettings.setEnableJamendoLossless(it.enabled)
            }
        }
        configs.firstOrNull { it.kind == SourceKind.INTERNET_ARCHIVE }?.let {
            if (AppSettings.enableInternetArchiveLossless.value != it.enabled) {
                AppSettings.setEnableInternetArchiveLossless(it.enabled)
            }
        }
    }

    fun syncLosslessSource(enabled: Boolean) {
        if (!enabled) {
            com.music.bitchord.data.LosslessAudioProvider.clearMemoryCache()
        }
    }

    /**
     * [active], minus the sources the ceiling on the connection in hand does
     * not pay for — see [AudioQuality.permits].
     *
     * Every path that starts or plans a *stream* asks this rather than
     * [active], so the Wi-Fi and mobile-data rungs stay two independent
     * answers to "what does this minute cost" and switching networks switches
     * between them. Downloads deliberately keep asking [active]: what a saved
     * file is worth is [DownloadQuality][com.music.bitchord.data.settings.DownloadQuality]'s
     * question, and when it may be fetched is
     * [AppSettings.wifiOnlyDownloads][com.music.bitchord.data.settings.AppSettings.wifiOnlyDownloads]'s.
     */
    fun activeForPlayback(): List<MusicSource> {
        val ceiling = AppSettings.effectiveAudioQuality
        val losslessAllowed = com.music.bitchord.data.sources.LosslessPolicy.losslessAllowed(
            ceiling,
            AppSettings.enableLosslessStreaming.value,
        )
        return active().filter { source ->
            when {
                losslessAllowed -> true
                // Capped connection (e.g. mobile data = High): strictly
                // the lossy sources, no lossless extension/addon/builtin.
                ceiling != AudioQuality.LOSSLESS -> ceiling.permits(source.kind)
                // Lossless ceiling but the streaming switch is off:
                // lossy sources only, lossless kinds are not searched.
                else -> !source.kind.canServeLossless
            }
        }
    }

    fun instance(configId: String): MusicSource? = instances[configId]

    fun config(configId: String): SourceConfig? = configs.value.firstOrNull { it.id == configId }

    /**
     * Whether [host] is an endpoint the user configured themselves —
     * their WebDAV server or an addon/module base URL they typed in.
     * Such a host may legitimately be on the LAN, so the media
     * private-address guard ([com.music.bitchord.extensions.SafeNet])
     * exempts it by exact host. Extension-returned hosts are never
     * exempt through this: an extension cannot add a config.
     */
    fun isUserConfiguredMediaHost(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase(java.util.Locale.ROOT)
        if (h.isEmpty()) return false
        if (com.music.bitchord.data.webdav.WebDavAuth.host
                ?.trim()?.trimEnd('.')?.lowercase(java.util.Locale.ROOT) == h
        ) {
            return true
        }
        return configs.value.any { config ->
            config.baseUrl.isNotBlank() &&
                config.baseUrl.toHttpUrlOrNull()?.host == h
        }
    }

    /**
     * Drops completed addon track answers for an explicit quality retry.
     *
     * Empty responses are normally legitimate and cached, but an addon whose
     * upstream was temporarily down can express that outage as HTTP 200 with
     * no rows. The listener pressing "Upgrade quality" is an explicit request
     * to ask again now, not to repeat that cached answer or a previously issued
     * stream URL. In-flight calls stay shared so a quick second press cannot
     * duplicate work already on the wire.
     */
    fun clearCompletedAddonTrackCalls() {
        instances.values
            .filterIsInstance<AddonSource>()
            .forEach(AddonSource::clearCompletedTrackCalls)
    }

    // ── Editing ─────────────────────────────────────────────────────────

    fun add(config: SourceConfig) = publish(configs.value + config.tidied())

    fun update(config: SourceConfig) {
        SourceHealthTracker.clear(config.id)
        config.tidied().let { tidied ->
            publish(configs.value.map { if (it.id == tidied.id) tidied else it })
        }
    }

    /**
     * The config as it should be stored, rather than as it was typed.
     *
     * Only addons have anything to tidy, and only their URL: the two forms
     * people paste — the addon's root and its `manifest.json` — address the
     * same server, and storing them as typed makes two configs that behave
     * identically look different on screen and compare unequal in
     * [configuredBy], which would rebuild a warm source over a cosmetic edit.
     * Normalising here rather than in the editor keeps it true for every caller
     * and not just the one with a text field.
     */
    private fun SourceConfig.tidied(): SourceConfig =
        if (kind == SourceKind.ADDON) copy(baseUrl = AddonClient.normalizeBase(baseUrl)) else this

    fun remove(configId: String) {
        val target = config(configId) ?: return
        if (target.kind in BUILT_IN_KINDS) return
        publish(configs.value.filterNot { it.id == configId })
    }

    /**
     * Turns one source on or off.
     *
     * YouTube is not switchable and silently ignores a request to disable it.
     * It is the only source that can supply a home feed, radio or related
     * tracks, and nothing else holds the full catalogue — switching it off
     * doesn't even stop it being played, because a YouTube-queued track whose
     * substitutes all miss still falls back to it. A switch that cannot honour
     * its own off position is worse than no switch, so it isn't offered one:
     * see [SourcesScreen][com.music.bitchord.ui.screens.SourcesScreen].
     */
    fun isSourceEnabled(configId: String): Boolean =
        config(configId)?.let { it.enabled && it.isComplete && !it.metadataOnly } == true

    fun isSourceEnabledForDownload(configId: String): Boolean =
        config(configId)?.let { it.isDownloadEnabled && it.isComplete && !it.metadataOnly } == true

    fun isAnyAddonEnabledForStreaming(): Boolean =
        configs.value.any {
            it.enabled && it.isComplete && !it.metadataOnly &&
                it.kind == SourceKind.ADDON &&
                playbackAdmitted(
                    it, LosslessOutput.capable, losslessGateOpen(),
                )
        }

    fun isAnyAddonEnabledForDownload(): Boolean =
        configs.value.any {
            it.enabled && it.isDownloadEnabled && it.isComplete && !it.metadataOnly &&
                it.kind == SourceKind.ADDON
        }

    fun setEnabled(configId: String, enabled: Boolean) {
        if (enabled) SourceHealthTracker.clear(configId)
        val target = config(configId)
        if (target?.kind == SourceKind.YOUTUBE) {
            AppSettings.setEnableYouTubeMusic(true)
            publish(configs.value.map { if (it.id == configId) it.copy(enabled = true) else it })
            return
        }
        if (!enabled) {
            SourceResolver.evictSourceFromCache(configId)
            com.music.bitchord.data.LosslessAudioProvider.clearMemoryCache()
        }
        publish(
            configs.value.map { config ->
                if (config.id == configId) {
                    // Streaming toggle only: the download
                    // toggle is its own persisted choice.
                    config.copy(enabled = enabled)
                } else {
                    config
                }
            },
        )
        syncBuiltInLosslessFlags(configs.value)
    }

    /** Toggles whether [configId] is used by Group 2 (`DOWNLOAD PROVIDERS`) only; streaming keeps its own toggle. */
    fun setDownloadEnabled(configId: String, enabled: Boolean) {
        if (enabled) SourceHealthTracker.clear(configId)
        if (!enabled) {
            SourceResolver.evictSourceFromCache(configId)
            com.music.bitchord.data.LosslessAudioProvider.clearMemoryCache()
        }
        publish(
            configs.value.map { config ->
                if (config.id == configId) {
                    config.copy(downloadEnabled = enabled)
                } else {
                    config
                }
            },
        )
        syncBuiltInLosslessFlags(configs.value)
    }

    /**
     * Puts the sources in [orderedIds], which is the order they will be asked in.
     */
    fun reorder(orderedIds: List<String>) {
        if (configs.value.size < 2) return
        val byId = configs.value.associateBy { it.id }
        val moved = orderedIds.mapNotNull(byId::get)
        val missed = configs.value.filterNot { config -> moved.any { it.id == config.id } }
        val reordered = moved + missed
        if (reordered.map { it.id } == configs.value.map { it.id }) return
        publish(reordered)
    }

    fun reorderAddons(orderedIds: List<String>) = reorder(orderedIds)

    /**
     * Persists a unified priority order containing both built-in/addon [SourceConfig.id]s
     * and `"ext:<extensionId>"` keys, keeping [SourceRegistry] and [ExtensionManager] in sync.
     */
    fun reorderUnified(orderedKeys: List<String>) {
        val current = _unifiedOrder.value
        val merged = (orderedKeys + current.filterNot { it in orderedKeys.toSet() }).distinct()
        _unifiedOrder.value = merged
        if (::prefs.isInitialized) {
            prefs.edit()
                .putString(KEY_UNIFIED_ORDER, json.encodeToString(ListSerializer(String.serializer()), merged))
                .apply()
        }
        val configIds = merged.filterNot { it.startsWith(EXT_KEY_PREFIX) }
        if (configIds.isNotEmpty()) {
            reorder(configIds)
        }
        val extIds = merged.filter { it.startsWith(EXT_KEY_PREFIX) }.map { it.removePrefix(EXT_KEY_PREFIX) }
        if (extIds.isNotEmpty()) {
            ExtensionManager.reorder(extIds)
        }
    }

    /**
     * Returns the full unified key list for [configsList] and [extensions], preserving saved
     * positions and appending any newly installed items in smart default priority.
     */
    fun orderedKeysFor(
        configsList: List<SourceConfig> = configs.value,
        extensions: List<InstalledExtension> = ExtensionManager.installed.value,
    ): List<String> {
        val saved = _unifiedOrder.value.ifEmpty { buildDefaultUnifiedOrder(configsList) }
        val validConfigIds = configsList.map { it.id }.toSet()
        val validExtKeys = extensions.map { "$EXT_KEY_PREFIX${it.id}" }.toSet()
        val validAll = validConfigIds + validExtKeys
        val existing = saved.filter { it in validAll }
        val existingSet = existing.toSet()
        val missing = (buildDefaultUnifiedOrder(configsList) + validExtKeys).filter { it in validAll && it !in existingSet }
        return existing + missing
    }

    private fun buildDefaultUnifiedOrder(configsList: List<SourceConfig>): List<String> {
        val sc = configsList.firstOrNull { it.kind == SourceKind.SOUNDCLOUD }?.id
        val js = configsList.firstOrNull { it.kind == SourceKind.JIOSAAVN }?.id
        val yt = configsList.firstOrNull { it.kind == SourceKind.YOUTUBE }?.id
        val ia = configsList.firstOrNull { it.kind == SourceKind.INTERNET_ARCHIVE }?.id
        val ja = configsList.firstOrNull { it.kind == SourceKind.JAMENDO }?.id
        val addons = configsList.filter { it.kind.isUserAdded }.map { it.id }
        return buildList {
            add("${EXT_KEY_PREFIX}io.github.you.qobuz")
            add("${EXT_KEY_PREFIX}audio.lossless.flac")
            addAll(addons)
            sc?.let(::add)
            js?.let(::add)
            add("${EXT_KEY_PREFIX}io.github.prakha194.melzo.stream")
            yt?.let(::add)
            ia?.let(::add)
            ja?.let(::add)
        }
    }

    private fun publish(next: List<SourceConfig>, persist: Boolean = true) {
        configs.value = next
        // Rebuilt against the previous map so that an untouched source keeps
        // the instance it already had, rather than being replaced by an
        // identical-but-cold one every time an unrelated row is toggled.
        val previous = instances
        instances = next.associate { config ->
            val existing = previous[config.id]?.takeIf { it.configuredBy(config) }
            config.id to (existing ?: build(config))
        }
        // Whatever the rebuild above left behind, told so. An addon that was
        // edited or removed is holding a manifest, a set of search answers and
        // a handful of stream URLs that all describe the server it used to
        // point at, and its client's own scope keeps them alive whether or not
        // anything still references the source. Serving one of those afterwards
        // would be answering a question about the old address with the new one
        // selected.
        previous.values.filterNot { it in instances.values }
            .filterIsInstance<AddonSource>()
            .forEach { it.release() }
        if (persist && ::prefs.isInitialized) {
            prefs.edit()
                .putString(KEY_SOURCES, json.encodeToString(ListSerializer(SourceConfig.serializer()), next))
                .apply()
        }
    }

    /**
     * Works out what is at [url] and returns a config that speaks to it, or a
     * refusal saying what was found instead.
     *
     * This is what makes the editor accept "any JSON" rather than one shape.
     * The kind is *detected* rather than chosen up front: pasting an addon's
     * root, an addon's `manifest.json`, or a module index all end here, and
     * which [MusicSource] gets built is decided by what the server actually
     * returned. Anything recognised but unplayable — an extension registry, a
     * manifest that cannot stream — comes back as a failure carrying a line
     * written for the person reading it.
     *
     * [existing] is carried through so editing a saved source keeps its id and
     * its on/off state; a new source gets a fresh config.
     */
    suspend fun identify(url: String, existing: SourceConfig? = null): Result<SourceConfig> {
        val detected = SourceFormats.identify(url).getOrElse { return Result.failure(it) }
        return when (detected) {
            is DetectedFormat.Addon -> Result.success(
                (existing ?: SourceConfig(kind = SourceKind.ADDON)).copy(
                    kind = SourceKind.ADDON,
                    baseUrl = detected.baseUrl,
                    label = detected.manifest.displayName,
                    allowDownloads = detected.manifest.downloadsAllowed,
                    checkValidLossless = detected.manifest.requiresLosslessOutput,
                ),
            )
            is DetectedFormat.ModuleIndex -> Result.success(
                (existing ?: SourceConfig(kind = SourceKind.CUSTOM_MODULE)).copy(
                    kind = SourceKind.CUSTOM_MODULE,
                    // The index URL itself, not a base: a module index is the
                    // document, where an addon's manifest only points at one.
                    baseUrl = detected.url,
                    label = existing?.label.orEmpty(),
                ),
            )
            is DetectedFormat.Unsupported -> Result.failure(AddonException(detected.reason))
        }
    }

    /**
     * The already-configured source pointing at [url], if there is one.
     *
     * Compared after [identify] has run rather than on the raw text, which is
     * what makes this catch the cases worth catching: an addon's root and its
     * `manifest.json` are the same server typed two ways, and both normalise to
     * one base before they reach here. A trailing slash, a `MANIFEST.JSON`, and
     * a host in a different case are all the same source too.
     *
     * [exceptId] is the source being edited, which is not its own duplicate —
     * without it, saving an existing addon without touching its URL would
     * refuse itself.
     */
    fun duplicateOf(url: String, exceptId: String? = null): SourceConfig? {
        val wanted = canonicalUrl(url)
        if (wanted.isEmpty()) return null
        return configs.value.firstOrNull { it.id != exceptId && canonicalUrl(it.baseUrl) == wanted }
    }

    /**
     * A URL reduced to the form two spellings of the same address share.
     *
     * Scheme and host are lowercased because they are case-insensitive; the
     * path deliberately is not, because on this protocol the path can carry a
     * user's token and two tokens differing only in case are two different
     * credentials. Falls back to the trimmed text when the URL will not parse,
     * so a malformed entry still compares equal to itself.
     */
    private fun canonicalUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        val parsed = trimmed.toHttpUrlOrNull() ?: return trimmed
        val path = parsed.encodedPath.trimEnd('/')
        val query = parsed.encodedQuery?.let { "?$it" }.orEmpty()
        return "${parsed.scheme}://${parsed.host}${if (parsed.port != defaultPort(parsed.scheme)) ":${parsed.port}" else ""}$path$query"
    }

    private fun defaultPort(scheme: String) = if (scheme == "https") 443 else 80

    /**
     * Health-checks a config that hasn't been saved — what the editor's Test
     * button asks.
     *
     * Built fresh and thrown away rather than routed through [instances],
     * which hold the *stored* config: testing one of those would report on the
     * old address, which is precisely the state the user is in the middle of
     * correcting.
     */
    suspend fun probeCandidate(config: SourceConfig): SourceHealth = build(config).health()

    private fun build(config: SourceConfig): MusicSource = when (config.kind) {
        SourceKind.ADDON -> AddonSource(config)
        SourceKind.EXTENSION -> YouTubeSource(config)
        SourceKind.CUSTOM_MODULE -> ModuleSource(config)
        SourceKind.MODULE -> ModuleSource(config)
        SourceKind.INTERNET_ARCHIVE -> InternetArchiveSource(config)
        SourceKind.JAMENDO -> JamendoSource(config)
        SourceKind.SOUNDCLOUD -> SoundCloudSource(config)
        SourceKind.JIOSAAVN -> JioSaavnSource(config)
        SourceKind.YOUTUBE -> YouTubeSource(config)
    }

    /**
     * Whether an already-built instance still matches its stored config —
     * false after an edit that changes where it points, which is exactly when
     * the warm instance must be thrown away. The manifest switches are left
     * out: they change no address, and a source reads them live from here.
     */
    private fun MusicSource.configuredBy(config: SourceConfig): Boolean =
        this is ConfigBacked && this.config.withPolicyOf(config) == config

    /** Implemented by sources that carry their [SourceConfig], so [publish] can tell a real edit from a no-op. */
    internal interface ConfigBacked {
        val config: SourceConfig
    }

    // ── Track identity ──────────────────────────────────────────────────

    /**
     * A source-backed track's id, as it travels through the queue.
     *
     * Packed into the existing [Song.videoId][com.music.bitchord.data.model.Song.videoId]
     * rather than added beside it: that field is the app's media id everywhere —
     * the queue, the notification, the history, the like state — and a second
     * identity field would have to be threaded through every one of them, with
     * each place that forgot silently falling back to treating the track as
     * YouTube's.
     */
    fun trackKey(configId: String, trackId: String) = "$PREFIX$configId$SEPARATOR$trackId"

    /** The `(configId, trackId)` inside a [trackKey], or null if this is an ordinary YouTube id. */
    fun parseTrackKey(key: String): Pair<String, String>? = SourceTrackKeys.parse(key)

    /** The playback URI for a source-backed track; [PlaybackService] resolves it at open time. */
    fun trackUri(configId: String, trackId: String): String =
        Uri.Builder()
            .scheme("bitchord")
            .authority("source")
            .appendQueryParameter("s", configId)
            .appendQueryParameter("t", trackId)
            .build()
            .toString()

    val BUILT_IN_KINDS = listOf(
        SourceKind.JIOSAAVN,
        SourceKind.YOUTUBE,
        SourceKind.JAMENDO,
        SourceKind.INTERNET_ARCHIVE,
    )

    private const val KEY_SOURCES = "sources"
    private const val KEY_UNIFIED_ORDER = "unified_source_order_v1"
    const val EXT_KEY_PREFIX = "ext:"
    /** One-shot migration: existing users must explicitly opt in again. */
    private const val KEY_JIOSAAVN_OPT_IN_V1 = "jiosaavn_opt_in_v1"
    private const val KEY_DEFAULT_SOURCES_V2 = "default_sources_v2"
    private const val KEY_YOUTUBE_FALLBACK_ORDER_V3 = "youtube_fallback_order_v3"
    private const val KEY_DEFAULT_SOURCES_V4 = "default_sources_v4"
    private const val KEY_UMTIFY_FIRST_V5 = "umtify_first_v5"
    private const val PREFIX = "src:"
    private const val SEPARATOR = "::"
    private const val REPO_EXT_PREFIX = "repo_ext:"
}
