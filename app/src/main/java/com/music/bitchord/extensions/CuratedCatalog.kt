package com.music.bitchord.extensions

import kotlinx.serialization.Serializable

/**
 * UMtify's curated extension catalog, shipped in
 * `assets/extensions/curated-catalog.json` and rendered on the first frame
 * with no network. Entries come from the 2026-12-22 Orpheon audit shortlist;
 * bundled entries carry the exact id/version/actions of the zip in the APK.
 * Entries without a bundled zip deliberately have no invented id, repository
 * slug, URL or checksum: they are listed honestly and become installable
 * only when Browse Community / a repository actually finds them (or, for
 * Lyrics Romanizer, from its release zip via Install from file).
 */
@Serializable
data class CuratedCatalog(
    val format: Int = 1,
    val entries: List<Entry> = emptyList(),
) {
    @Serializable
    data class Entry(
        /** Stable local key for list identity; not an extension id. */
        val key: String,
        /** Real manifest id, only when verified from a bundled package. */
        val id: String? = null,
        val name: String,
        val version: String,
        val versionCode: Int = 0,
        val author: String = "",
        /** recommended | optional */
        val tier: String = "recommended",
        val note: String = "",
        /** Zip in `assets/extensions/`, when this entry ships in the APK. */
        val bundledAsset: String? = null,
        val category: String? = null,
        val minAppVersion: String? = null,
        /** Declared action keys, for the honest P1 badge before download. */
        val actions: List<String> = emptyList(),
    ) {
        fun actionSet(): Set<Action> = actions.mapNotNull { Action.of(it) }.toSet()

        fun needsFutureUpdate(): Boolean =
            ExtensionBadge.of(actionSet()).needsFutureUpdate

        fun category(): Category = Category.of(category, actionSet())

        /**
         * Audio-only policy; unknown actions fail closed. A
         * webview.auth entry with a pressable verify button
         * (Echo FLAC Bridge) is installable since the
         * 2027-01-01 verification reversal; only the removed
         * old FLAC Bridge Multi package stays refused.
         */
        fun isAudioExtension(): Boolean =
            (Action.AUDIO_SOURCE in actionSet() ||
                Action.DOWNLOAD_SOURCE in actionSet()) &&
                id !in Manifest.REMOVED_EXTENSION_IDS
    }

    companion object {
        const val ASSET_NAME = "curated-catalog.json"

        /**
         * Audit SKIP/DROP names plus the 2026-12-23 removals (broken,
         * redundant or non-working: Melzo — Spotify Pro, Stream Bridge,
         * NullBeat, Soundlink, SoundCloud for Scadify): never in the
         * curated, community or repository-index list. Name-exact, so a
         * renamed re-upload can still surface unless the audio-only
         * predicate also refuses it; installed non-audio copies are
         * removed by the audio-only migration.
         *
         * "solid source" was removed 2027-01-01: the bundled
         * Solid Source port is a curated entry now. "flac
         * bridge multi" stays: it names the removed old
         * package (id in [Manifest.REMOVED_EXTENSION_IDS]),
         * not the new Echo FLAC Bridge, whose name does not
         * match it.
         */
        val COMMUNITY_DENYLIST: Set<String> = setOf(
            "melzo upgrade", "melzo — jiosaavn", "fresh home", "soundcloud",
            "melzo — spotify pro", "dj mode", "reysi music",
            "youtube music download helper",
            "youtube music per myspoti",
            "stream bridge", "nullbeat", "soundlink",
            "soundcloud for scadify", "flac bridge multi",
        )

        fun parse(text: String): CuratedCatalog {
            val catalog = ExtJson.decodeFromString(serializer(), text)
            if (catalog.format != 1) {
                throw ExtensionException("curated catalog format ${catalog.format}: this UMtify reads format 1")
            }
            return catalog.copy(entries = catalog.entries.distinctBy { it.key })
        }

        fun isDeniedCommunity(name: String): Boolean =
            name.trim().lowercase() in COMMUNITY_DENYLIST

        /** Search/category match, same word rule as [Store.matches]. */
        fun matches(entry: Entry, query: String, category: Category?): Boolean {
            if (category != null && category != entry.category()) return false
            val hay = listOf(entry.name, entry.author, entry.note, entry.id.orEmpty(), entry.tier)
                .joinToString(" ").lowercase()
            return query.lowercase().split(' ').filter { it.isNotBlank() }.all { it in hay }
        }
    }
}
