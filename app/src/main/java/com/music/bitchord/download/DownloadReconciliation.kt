package com.music.bitchord.download

import java.util.Locale

/**
 * The pure decision half of Downloads reconciliation.
 *
 * `Music/UMtify` is the single canonical download folder. A registry record
 * is only a *claim* about a file; reconciliation compares those claims with
 * the files that actually sit in the canonical folder and decides, for each
 * claim, whether it is kept, pruned as a ghost, migrated into the folder, or
 * dropped as a hidden duplicate of a file that is already there. Canonical
 * files no record names are adopted.
 *
 * Everything here is string logic with no Android dependency, so the rules
 * that decide whether a user's download survives are unit-testable on known
 * inputs instead of only on a device.
 */
internal object DownloadReconciliation {

    /**
     * Whether the file a record points at can be opened right now.
     *
     * [UNREADABLE] is not [GONE]: a record restored from backup, or left
     * by the other UMtify build (Standard and Vivo/iQOO OriginOS are
     * separate apps), names a file this install may not open until the
     * Music and audio permission is granted. Pruning on [UNREADABLE]
     * destroyed the registry for exactly the users who then granted
     * the permission and expected their downloads back, so only [GONE]
     * — positive evidence the file is not there — may prune.
     */
    enum class Presence { EXISTS, GONE, UNREADABLE }

    /** Where the file a record points at actually lives. */
    enum class Location {
        /** Inside `Music/UMtify` — the one canonical folder. */
        CANONICAL,

        /** A single audio file somewhere else (app-private fallback, the
         *  legacy `Music/BitChord` folder, another public folder). It can be
         *  copied into the canonical folder. */
        MIGRATABLE_FILE,

        /** A private offline HLS/DASH package (`offline-hls/<hash>/playlist.m3u8`).
         *  Its segments can usually be assembled into one canonical file. */
        PACKAGED,

        /** A `content://` row outside the canonical folder. Copyable, but the
         *  original may belong to another app, so it is never deleted. */
        OTHER_CONTENT,
    }

    /**
     * One distinct file the registry claims, with every id filed under it.
     * A downloaded music video and the catalogue track it resolved to are two
     * ids for one file; they reconcile as one group so the count is files,
     * not ids.
     */
    data class RecordGroup(
        val ids: List<String>,
        val uri: String,
        /** Identity of the file itself, e.g. `music/umtify/artist - title.m4a`
         *  for a canonical file, so the same file recorded once as `file://`
         *  and once as a MediaStore `content://` row is recognised as one. */
        val identityKey: String,
        val location: Location,
        val presence: Presence,
    ) {
        val exists: Boolean get() = presence == Presence.EXISTS
    }

    /** A playable audio file found in the canonical folder. */
    data class CanonicalFile(
        val uri: String,
        val identityKey: String,
    )

    data class Plan(
        /** Ids whose file is gone — ghost records to forget. */
        val pruneIds: List<String>,
        /** Groups kept as they are (already canonical). */
        val keep: List<RecordGroup>,
        /** Groups whose file must be moved/assembled into `Music/UMtify`. */
        val migrate: List<RecordGroup>,
        /** Groups that duplicate a file already in the canonical folder.
         *  The record goes; an app-private/legacy copy is deleted with it,
         *  another app's content row is left alone. */
        val duplicateHidden: List<RecordGroup>,
        /** Canonical files no surviving record names — adopt them. */
        val adopt: List<CanonicalFile>,
        /** Records kept untouched because their file could not be read
         *  (permission), not because it is gone. Never pruned, never
         *  migrated, and their identity is claimed so adoption does not
         *  duplicate them while they wait for permission. */
        val unreadable: List<RecordGroup> = emptyList(),
    ) {
        /** How many playable files Downloads will list once the plan is
         *  applied, assuming every migration succeeds. */
        val resultingCount: Int get() = keep.size + migrate.size + adopt.size
    }

    fun plan(groups: List<RecordGroup>, canonicalFiles: List<CanonicalFile>): Plan {
        val prune = mutableListOf<String>()
        val keep = mutableListOf<RecordGroup>()
        val migrate = mutableListOf<RecordGroup>()
        val duplicateHidden = mutableListOf<RecordGroup>()
        val unreadable = mutableListOf<RecordGroup>()

        val canonicalIdentities = canonicalFiles.map { it.identityKey }.toMutableSet()
        val claimedIdentities = mutableSetOf<String>()

        // Canonical records first: they claim their identity before a hidden
        // copy of the same file can be mistaken for the original.
        val ordered = groups.sortedBy { if (it.location == Location.CANONICAL) 0 else 1 }
        for (group in ordered) {
            if (group.presence == Presence.GONE) {
                prune += group.ids
                continue
            }
            if (group.presence == Presence.UNREADABLE) {
                unreadable += group
                claimedIdentities += group.identityKey
                continue
            }
            when (group.location) {
                Location.CANONICAL -> {
                    if (!claimedIdentities.add(group.identityKey)) {
                        // Same canonical file recorded under two different
                        // uris (file:// and content://). One row is enough;
                        // the file itself stays.
                        prune += group.ids
                    } else {
                        keep += group
                    }
                }
                Location.MIGRATABLE_FILE, Location.PACKAGED, Location.OTHER_CONTENT -> {
                    if (group.identityKey in canonicalIdentities ||
                        group.identityKey in claimedIdentities
                    ) {
                        duplicateHidden += group
                    } else {
                        claimedIdentities += group.identityKey
                        migrate += group
                    }
                }
            }
        }

        val adopt = canonicalFiles
            .filter { it.identityKey !in claimedIdentities }
            .distinctBy { it.identityKey }

        return Plan(
            pruneIds = prune,
            keep = keep,
            migrate = migrate,
            duplicateHidden = duplicateHidden,
            adopt = adopt,
            unreadable = unreadable,
        )
    }

    /** `Music/UMtify/<name>`, lower-cased — the identity of a canonical file. */
    fun canonicalIdentity(displayName: String): String =
        "music/${DownloadStore.FOLDER.lowercase(Locale.ROOT)}/${displayName.trim().lowercase(Locale.ROOT)}"

    /** True only for exactly `Music/UMtify` (optional trailing slash) — not
     *  for any path that merely contains the word, which is how files in
     *  `Download/UMtify`, `Music/UMtify/sub`, or another app's folder used to
     *  be adopted into Downloads. */
    fun isCanonicalRelativePath(relativePath: String?): Boolean {
        val normalized = relativePath?.trim()?.trim('/')?.lowercase(Locale.ROOT) ?: return false
        return normalized == "music/${DownloadStore.FOLDER.lowercase(Locale.ROOT)}"
    }

    /**
     * Classify a plain filesystem path. [appFilesDir] is the app's private
     * files directory, used to recognise the hidden fallback/package stores.
     */
    fun classifyFilePath(path: String, appFilesDir: String?): Location {
        val normalized = path.replace('\\', '/').trimEnd('/')
        val lower = normalized.lowercase(Locale.ROOT)
        val segments = lower.split('/').filter { it.isNotEmpty() }
        if (segments.size >= 3 &&
            segments[segments.size - 3] == "music" &&
            segments[segments.size - 2] == DownloadStore.FOLDER.lowercase(Locale.ROOT)
        ) {
            return Location.CANONICAL
        }
        if (segments.size >= 3 &&
            segments.last() == "playlist.m3u8" &&
            segments[segments.size - 3] == "offline-hls"
        ) {
            return Location.PACKAGED
        }
        // Everything else that is a single file — app-private
        // `files/downloads`, legacy `Music/BitChord`, any other folder — is
        // migratable into the canonical folder.
        return Location.MIGRATABLE_FILE
    }

    /** Identity key for a file path: canonical files key by folder+name so a
     *  `file://` record and a MediaStore record of the same file collide;
     *  anything else keys by its full path, plus its bare name is available
     *  separately for duplicate detection via [identityKeyForName]. */
    fun identityKeyForPath(path: String): String {
        val normalized = path.replace('\\', '/').trimEnd('/')
        val name = normalized.substringAfterLast('/')
        return if (classifyFilePath(normalized, null) == Location.CANONICAL) {
            canonicalIdentity(name)
        } else {
            normalized.lowercase(Locale.ROOT)
        }
    }

    /**
     * The identity a non-canonical file *would* have once migrated: its bare
     * filename inside the canonical folder. A hidden copy whose name already
     * sits in `Music/UMtify` is a duplicate, not a migration candidate.
     */
    fun identityKeyForName(displayName: String): String = canonicalIdentity(displayName)

    /**
     * Filename is not identity on its own: two different tracks can
     * sanitise to one name, and MediaStore can hold both rows. Size
     * separates them, while the same file seen as `file://` and as a
     * MediaStore row keeps one identity because both routes report
     * the same byte count. Unknown size falls back to the bare name
     * identity rather than inventing a distinction.
     */
    fun identityWithSize(baseIdentity: String, sizeBytes: Long?): String =
        if (sizeBytes != null && sizeBytes > 0L) "$baseIdentity#$sizeBytes" else baseIdentity

    /** Only positive evidence of absence may prune a registry record. */
    fun shouldPrune(presence: Presence): Boolean = presence == Presence.GONE

    /**
     * A registry value that failed to decode must be backed up before
     * anything overwrites it: silently treating it as empty and then
     * persisting that empty map turned one corrupt read into permanent
     * loss of every download record.
     */
    fun shouldBackupCorruptRegistry(raw: String?, decodeSucceeded: Boolean): Boolean =
        !decodeSucceeded && !raw.isNullOrBlank() && raw.trim() != "{}"

    /**
     * Adoption after an empty registry is a recovery (flavor switch,
     * reinstall, clear data), worth one notice; adoption beside an
     * existing registry is ordinary housekeeping.
     */
    fun recoveryAdoptedCount(registryWasEmpty: Boolean, adopted: Int): Int =
        if (registryWasEmpty && adopted > 0) adopted else 0
}
