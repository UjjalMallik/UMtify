package com.music.bitchord.extensions

/**
 * Honest Store badge for an extension whose declared actions include
 * hooks UMtify cannot run yet. The old badge was one binary line for
 * two different situations; this distinguishes an extension whose
 * core already works (only extra features are missing) from one that
 * cannot do its job at all until a future UMtify update, and names
 * the missing actions so the row/detail can list them instead of
 * only the install dialog doing so.
 */
enum class ExtensionBadgeKind {
    /** Every declared action is ported. */
    NONE,

    /** A ported core hook works; [ExtensionBadge.missing] extras do not. */
    CORE_WORKS_EXTRA_MISSING,

    /**
     * Audio/download core works and the only missing actions are
     * optional non-audio extras UMtify deliberately does not run
     * (audio-only + login-free policy). No row badge; detail and
     * install dialog still name them neutrally.
     */
    CORE_WORKS_OPTIONAL_EXTRAS,

    /** No ported core hook: the extension cannot work yet. */
    NEEDS_UPDATE_TO_WORK,

    /** No actions declared anywhere (row and twins): cannot tell. */
    UNKNOWN,
}

data class ExtensionBadge(
    val kind: ExtensionBadgeKind,
    /** Unported declared actions, in catalogue order. */
    val missing: List<Action> = emptyList(),
) {
    val needsFutureUpdate: Boolean
        get() = kind == ExtensionBadgeKind.CORE_WORKS_EXTRA_MISSING ||
            kind == ExtensionBadgeKind.NEEDS_UPDATE_TO_WORK

    companion object {
        /**
         * Actions that are an extension's reason to exist and that
         * UMtify runs today. Support actions (settings, storage,
         * notify, network, webview.auth) never make the core "work"
         * on their own: a sign-in page with no working hook behind
         * it is still an extension that cannot do its job.
         */
        // Audio-only: stream/download, plus Qobuz lyrics which
        // stays wired. Removed Patch B hooks are not core.
        val CORE_ACTIONS: Set<Action> = setOf(
            Action.LYRICS_PROVIDE,
            Action.AUDIO_SOURCE,
            Action.DOWNLOAD_SOURCE,
        )

        /**
         * Optional non-audio extras removed by policy, not pending
         * features: song-details blocks, the extension's own web
         * page, and website sign-in. An audio extension missing
         * only these is working as intended, not awaiting an update.
         */
        val OPTIONAL_EXTRAS: Set<Action> = setOf(
            Action.TRACKINFO_PROVIDE,
            Action.WEBVIEW_PAGE,
            Action.WEBVIEW_AUTH,
            // Removed by the same audio-only decision: an audio
            // extension declaring these is working as intended.
            Action.PLAYBACK_EVENTS,
            Action.PLAYBACK_CONTROL,
            Action.HOME_SECTIONS,
            Action.MENU_ITEMS,
            Action.PLAYER_BUTTONS,
        )

        fun of(
            actions: Set<Action>,
            unported: Set<Action> = PendingExtensionInstall.UNPORTED_ACTIONS,
        ): ExtensionBadge {
            if (actions.isEmpty()) return ExtensionBadge(ExtensionBadgeKind.UNKNOWN)
            val missing = Action.entries.filter { it in actions && it in unported }
            if (missing.isEmpty()) return ExtensionBadge(ExtensionBadgeKind.NONE)
            val coreWorks = actions.any { it in CORE_ACTIONS && it !in unported }
            val audioCore = Action.AUDIO_SOURCE in actions ||
                Action.DOWNLOAD_SOURCE in actions
            return ExtensionBadge(
                kind = when {
                    audioCore && missing.all { it in OPTIONAL_EXTRAS } ->
                        ExtensionBadgeKind.CORE_WORKS_OPTIONAL_EXTRAS
                    coreWorks -> ExtensionBadgeKind.CORE_WORKS_EXTRA_MISSING
                    else -> ExtensionBadgeKind.NEEDS_UPDATE_TO_WORK
                },
                missing = missing,
            )
        }
    }
}

/** The one button of a curated Store row. */
enum class CuratedAction {
    /** Bundled in the APK and not installed: install the bundled zip. */
    INSTALL_BUNDLED,

    /** Bundled catalog versionCode is newer than the installed copy. */
    UPDATE_BUNDLED,

    /** Installed and not older than anything on offer: open detail. */
    INSTALLED,

    /**
     * Not bundled, but an already-loaded repository/community entry
     * is this extension: install that real entry.
     */
    INSTALL_FOUND,

    /** A found entry is newer than the installed copy of the same id. */
    UPDATE_FOUND,

    /**
     * Not bundled and not found in loaded results: the honest route
     * is the explicit Browse Community flow (never entry network).
     */
    BROWSE_TO_INSTALL,
}

/** A real repository/community entry matched to a curated row. */
data class CuratedMatch(
    val entry: Catalog.Entry,
    /** Repository index URL, or null for a discovery (community) entry. */
    val repositoryUrl: String?,
)

object CuratedStore {
    /**
     * The loaded entry that is [curated], if any. Bundled entries
     * match by their verified id; non-bundled entries have no id in
     * the catalog (none is invented), so they match by exact name
     * against results the user explicitly browsed for. Denylisted
     * names never match. The newest versionCode wins.
     */
    fun match(
        curated: CuratedCatalog.Entry,
        candidates: List<CuratedMatch>,
    ): CuratedMatch? = candidates
        .filter { !CuratedCatalog.isDeniedCommunity(it.entry.name) && it.entry.isAudioExtension() }
        .filter { candidate ->
            if (curated.id != null) {
                candidate.entry.id == curated.id
            } else {
                candidate.entry.name.equals(curated.name, ignoreCase = true)
            }
        }
        // Newest wins; on a tie the sha256-checked repository
        // entry beats a discovery entry.
        .maxWithOrNull(
            compareBy<CuratedMatch> { it.entry.versionCode }
                .thenBy { it.repositoryUrl != null },
        )

    /**
     * What a curated row's button does. [installedId] /
     * [installedVersionCode] describe the installed copy matched to
     * the row (by id, or by name for non-bundled entries), or null
     * when not installed. A bundled update is offered only when the
     * catalog versionCode is strictly newer than the installed copy
     * of the same id; equal or older stays Installed. A name-only
     * installed copy (different id) is never silently replaced.
     */
    fun action(
        curated: CuratedCatalog.Entry,
        installedId: String?,
        installedVersionCode: Int?,
        found: CuratedMatch?,
    ): CuratedAction {
        if (curated.bundledAsset != null) {
            return when {
                installedId == null -> CuratedAction.INSTALL_BUNDLED
                installedId == curated.id &&
                    installedVersionCode != null &&
                    curated.versionCode > installedVersionCode ->
                    CuratedAction.UPDATE_BUNDLED
                else -> CuratedAction.INSTALLED
            }
        }
        if (installedId != null) {
            val foundEntry = found?.entry
            return if (foundEntry != null &&
                foundEntry.id == installedId &&
                installedVersionCode != null &&
                foundEntry.versionCode > installedVersionCode
            ) {
                CuratedAction.UPDATE_FOUND
            } else {
                CuratedAction.INSTALLED
            }
        }
        return if (found != null) {
            CuratedAction.INSTALL_FOUND
        } else {
            CuratedAction.BROWSE_TO_INSTALL
        }
    }
}

/** Outcome of the local package check for a curated entry. */
sealed interface PackageCheck {
    /** Bundled zip manifest matches the catalog entry. */
    data class BundledOk(val version: String) : PackageCheck

    /** Not bundled, but a copy is installed. */
    data class Installed(
        val installedVersion: String,
        val catalogVersion: String,
    ) : PackageCheck

    /** Not bundled and not installed: browse or install from file. */
    data object NotBundled : PackageCheck

    /** Bundled zip disagrees with the catalog entry. */
    data class Mismatch(
        val catalogVersion: String,
        val packageVersion: String,
    ) : PackageCheck
}

/** One lyrics-hook outcome, timestamped so it can go stale honestly. */
data class LyricsDiagnostic(
    val extensionId: String,
    val kind: Kind,
    /** Technical detail for [Kind.ERROR] / [Kind.UNAVAILABLE]. */
    val detail: String = "",
    val atMs: Long,
) {
    enum class Kind { RETURNED, NONE, TIMEOUT, ERROR, UNAVAILABLE }

    companion object {
        /** Diagnostics older than this are not shown as current. */
        const val MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L

        fun visible(
            diagnostics: List<LyricsDiagnostic>,
            nowMs: Long,
            maxAgeMs: Long = MAX_AGE_MS,
        ): List<LyricsDiagnostic> =
            diagnostics.filter { nowMs - it.atMs in 0..maxAgeMs }

        /** The list after clearing one extension's diagnostic. */
        fun cleared(
            diagnostics: List<LyricsDiagnostic>,
            extensionId: String,
        ): List<LyricsDiagnostic> =
            diagnostics.filterNot { it.extensionId == extensionId }
    }
}

/** Per-extension health for the detail sheet. */
data class ExtensionHealth(
    val lastError: String? = null,
    val quarantineReason: String? = null,
    val quarantined: Boolean = false,
    val retryAtMs: Long = 0L,
) {
    companion object {
        fun of(
            quarantineReason: String?,
            retryAtMs: Long,
            startError: String?,
            runtimeError: String?,
            nowMs: Long,
        ): ExtensionHealth = ExtensionHealth(
            lastError = runtimeError?.takeIf { it.isNotBlank() }
                ?: startError?.takeIf { it.isNotBlank() }
                ?: quarantineReason?.takeIf { it.isNotBlank() },
            quarantineReason = quarantineReason?.takeIf { it.isNotBlank() },
            quarantined = retryAtMs > nowMs,
            retryAtMs = retryAtMs,
        )
    }
}
