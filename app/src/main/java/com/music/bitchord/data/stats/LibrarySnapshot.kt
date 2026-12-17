package com.music.bitchord.data.stats

import com.music.bitchord.data.model.MostPlayedSong
import com.music.bitchord.data.model.Song
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Last-known Library listening snapshot, persisted so the Library
 * head (MINUTES LISTENED / TOP SONG cards and Most Played) renders
 * real values on the first frame — stale-while-revalidate — instead
 * of blank skeleton boxes and a "0 songs" card that populates a beat
 * later. The fresh aggregation still runs in the background and
 * replaces these values silently.
 *
 * Only what the Library head draws is persisted: the year summary's
 * headline facts (top-1 per category, as the cards show) and the
 * Most Played rows. Replay still computes its own full summary; the
 * snapshot never seeds it (its charts would be truncated).
 *
 * Invalidation is deliberately conservative:
 *  - schema mismatch / corrupt JSON: discarded;
 *  - zero listening bucket files with a non-empty snapshot:
 *    discarded — cleared/imported-empty history must not resurrect;
 *  - year rollover drops only the summary part (minutes/top song
 *    are THIS_YEAR); Most Played is all-time and still shows;
 *  - a bucket fingerprint mismatch keeps displaying (that is the
 *    stale half of SWR) but marks the snapshot stale so the caller
 *    refreshes immediately;
 *  - an explicitly empty snapshot ([summary] null, no most-played)
 *    is a known-empty state for a genuinely new listener, distinct
 *    from "no snapshot yet" — it renders the empty state with no
 *    skeleton flash and no "0 songs" flicker.
 */
@Serializable
data class LibrarySnapshot(
    val schemaVersion: Int = SCHEMA_VERSION,
    val savedAtMs: Long,
    /** Calendar year the [summary] part belongs to. */
    val year: Int,
    /** `month:length:lastModified` per bucket file, sorted, joined. */
    val bucketFingerprint: String,
    /** Null = explicitly empty (new listener), not "unknown". */
    val summary: SummarySnapshot?,
    val mostPlayed: List<MostPlayedSnapshot>,
) {
    val isEmpty: Boolean get() = summary == null && mostPlayed.isEmpty()

    companion object {
        const val SCHEMA_VERSION = 1
    }
}

@Serializable
data class SummarySnapshot(
    val totalMs: Long,
    val totalPlays: Int,
    val topSong: RankedSnapshot?,
    val topArtist: RankedSnapshot?,
    val topAlbum: RankedSnapshot?,
)

@Serializable
data class RankedSnapshot(
    val title: String,
    val subtitle: String?,
    val artworkUrl: String?,
    val ms: Long,
    val plays: Int,
)

@Serializable
data class MostPlayedSnapshot(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val artistId: String?,
    val albumId: String?,
    val albumName: String?,
    val localUri: String?,
    val localPath: String?,
    val playCount: Int,
    val lastPlayedAt: Long,
) {
    fun toMostPlayedSong(): MostPlayedSong = MostPlayedSong(
        song = Song(
            videoId = videoId,
            title = title,
            artist = artist,
            thumbnailUrl = thumbnailUrl,
            artistId = artistId,
            albumId = albumId,
            albumName = albumName,
            localUri = localUri,
            localPath = localPath,
        ),
        playCount = playCount,
        lastPlayedAt = lastPlayedAt,
    )
}

object LibrarySnapshotCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(snapshot: LibrarySnapshot): String = json.encodeToString(snapshot)

    /** Null on corrupt/blank input; never throws. */
    fun decode(text: String?): LibrarySnapshot? {
        if (text.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<LibrarySnapshot>(text) }.getOrNull()
    }

    /** Fingerprint of the bucket files a snapshot was computed from. */
    fun fingerprint(buckets: List<Triple<String, Long, Long>>): String =
        buckets.sortedBy { it.first }
            .joinToString(";") { "${it.first}:${it.second}:${it.third}" }

    enum class Verdict {
        /** Display as-is. */
        FRESH,

        /** Display immediately, refresh in the background now. */
        STALE,

        /** Do not display; delete the snapshot file. */
        DISCARD,
    }

    /**
     * Whether [snapshot] may render, given the current year, how
     * many bucket files exist now, and their fingerprint.
     */
    fun validate(
        snapshot: LibrarySnapshot,
        currentYear: Int,
        bucketCount: Int,
        currentFingerprint: String,
    ): Verdict {
        if (snapshot.schemaVersion != LibrarySnapshot.SCHEMA_VERSION) {
            return Verdict.DISCARD
        }
        // History was cleared (or an empty import landed): a
        // non-empty snapshot must not resurrect it.
        if (bucketCount == 0 && !snapshot.isEmpty) return Verdict.DISCARD
        if (snapshot.bucketFingerprint != currentFingerprint) return Verdict.STALE
        if (snapshot.year != currentYear && snapshot.summary != null) {
            return Verdict.STALE
        }
        return Verdict.FRESH
    }

    /**
     * The snapshot as it may render in [currentYear]: a summary from
     * a previous year is dropped (minutes/top song reset), Most
     * Played (all-time) is kept.
     */
    fun forYear(snapshot: LibrarySnapshot, currentYear: Int): LibrarySnapshot =
        if (snapshot.year == currentYear) {
            snapshot
        } else {
            snapshot.copy(summary = null)
        }

    fun fromSummary(
        summary: ReplaySummary,
        mostPlayed: List<MostPlayedSong>,
        year: Int,
        bucketFingerprint: String,
        savedAtMs: Long,
    ): LibrarySnapshot = LibrarySnapshot(
        savedAtMs = savedAtMs,
        year = year,
        bucketFingerprint = bucketFingerprint,
        summary = if (summary.isEmpty) {
            null
        } else {
            SummarySnapshot(
                totalMs = summary.totalMs,
                totalPlays = summary.totalPlays,
                topSong = summary.songs.firstOrNull()?.let {
                    RankedSnapshot(
                        title = it.song.title,
                        subtitle = it.song.artist,
                        artworkUrl = it.song.thumbnailUrl,
                        ms = it.ms,
                        plays = it.plays,
                    )
                },
                topArtist = summary.artists.firstOrNull()?.let {
                    RankedSnapshot(it.title, it.subtitle, it.artworkUrl, it.ms, it.plays)
                },
                topAlbum = summary.albums.firstOrNull()?.let {
                    RankedSnapshot(it.title, it.subtitle, it.artworkUrl, it.ms, it.plays)
                },
            )
        },
        mostPlayed = mostPlayed.map {
            MostPlayedSnapshot(
                videoId = it.song.videoId,
                title = it.song.title,
                artist = it.song.artist,
                thumbnailUrl = it.song.thumbnailUrl,
                artistId = it.song.artistId,
                albumId = it.song.albumId,
                albumName = it.song.albumName,
                localUri = it.song.localUri,
                localPath = it.song.localPath,
                playCount = it.playCount,
                lastPlayedAt = it.lastPlayedAt,
            )
        },
    )
}
