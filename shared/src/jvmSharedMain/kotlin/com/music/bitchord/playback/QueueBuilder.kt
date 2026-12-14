package com.music.bitchord.playback

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongContentFilter
import java.util.Locale

/**
 * Builds the station that plays on after a one-off song.
 *
 * Shared: Android and the desktop assemble the same station from the same
 * watch queue, so the de-duplication and the per-artist caps are one
 * implementation rather than two that drift.
 *
 * Two problems this exists to solve:
 *
 *  - YouTube's watch queues routinely carry the same recording twice — the
 *    official audio and the music video are separate videoIds with near
 *    identical titles — so de-duping on id alone lets a track play, then play
 *    again as its video. Songs are matched on a normalised title plus lead
 *    artist instead.
 *
 *  - A radio mix leans hard on the seed's own artist. Capping how many tracks
 *    any one artist contributes keeps a station from turning into a single
 *    artist's discography.
 */
object QueueBuilder {

    /** No more than this many tracks by one artist in a single batch. */
    const val PER_ARTIST_LIMIT = 2

    /** The artist the station was seeded on gets more room, but not the run of it. */
    const val SEED_ARTIST_LIMIT = 4

    /** A standalone radio keeps at most this many tracks by the seed's own artist. */
    const val RADIO_SEED_ARTIST_LIMIT = 2

    /** Every other artist contributes a single track to a standalone radio. */
    const val RADIO_OTHER_ARTIST_LIMIT = 1

    /** Tracks by other artists that must sit between two seed-artist tracks. */
    const val RADIO_SEED_ARTIST_SPACING = 2

    /**
     * The subset of [candidates] worth appending after [existing]: nothing
     * already queued, nothing repeated, at most [limit] tracks.
     */
    fun extend(existing: List<Song>, candidates: List<Song>, limit: Int): List<Song> {
        val taken = existing.toMutableList()
        val perArtist = mutableMapOf<String, Int>()
        val seedArtists = existing.lastOrNull()?.artist?.let(::artistSet).orEmpty()
        val out = mutableListOf<Song>()

        // A mix pairs all but every track with its own music-video upload —
        // the same recording under a different id, titled far enough apart
        // ("Dildaara (Stand By Me)" against "Lyrical Video: Dildara Song")
        // that no title match will catch it. The catalogue cut is the one a
        // music app wants; videos only stand in when there is nothing else.
        val validCandidates = candidates.filter { SongContentFilter.isAllowed(it) }
        val songsOnly = validCandidates.filterNot { it.isVideo }
        val ordered = songsOnly.ifEmpty { validCandidates }

        for (candidate in ordered) {
            if (out.size >= limit) break
            if (taken.any { isSameRecording(it, candidate) }) continue

            val artists = artistSet(candidate.artist)
            val key = artists.minOrNull()
            if (key != null) {
                val cap = if (artists.any { it in seedArtists }) {
                    SEED_ARTIST_LIMIT
                } else {
                    PER_ARTIST_LIMIT
                }
                val played = perArtist[key] ?: 0
                if (played >= cap) continue
                perArtist[key] = played + 1
            }

            taken += candidate
            out += candidate
        }
        return out
    }

    /**
     * Builds a standalone radio continuation seated on [seed].
     *
     * This is deliberately stricter than [extend]. A radio started from one
     * song belongs to that song, not to the listener's whole library, so the
     * seed's artist gets two slots at most and must be spaced apart from
     * itself; every other artist gets one. Nothing already queued (including
     * the seed) is repeated, whether under the same id or the audio/video cut
     * of the same recording.
     */
    fun buildRadio(
        existing: List<Song>,
        seed: Song,
        candidates: List<Song>,
        limit: Int,
    ): List<Song> {
        if (limit <= 0) return emptyList()

        // The seed is never offered back, whether or not the caller passed the
        // queue that already contains it.
        val taken = (existing + seed).toMutableList()
        val seen = taken.mapTo(mutableSetOf()) { signatureOf(it) }
        val seedArtist = primaryArtistOf(seed)
        val artistCounts = mutableMapOf<String, Int>()
        val out = mutableListOf<Song>()
        val deferredSeedArtist = mutableListOf<Song>()
        var seedArtistCount = 0
        var lastSeedArtistIndex = -1

        val valid = candidates.filter { SongContentFilter.isAllowed(it) }
        val songsOnly = valid.filterNot { it.isVideo }
        val ordered = songsOnly.ifEmpty { valid }

        for (candidate in ordered) {
            if (out.size >= limit) break
            val signature = signatureOf(candidate)
            if (signature.isNotBlank() && signature in seen) continue
            if (taken.any { isSameRecording(it, candidate) }) continue

            val primary = primaryArtistOf(candidate)
            if (seedArtist.isNotBlank() && (primary == seedArtist || seedArtist in artistSet(candidate.artist))) {
                if (seedArtistCount >= RADIO_SEED_ARTIST_LIMIT) continue
                val spaced = seedArtistCount == 0 ||
                    out.size - lastSeedArtistIndex - 1 >= RADIO_SEED_ARTIST_SPACING
                if (!spaced) {
                    // Keep it for after another artist or two, rather than
                    // dropping a good seed-artist track for ordering reasons.
                    deferredSeedArtist += candidate
                    continue
                }
                seedArtistCount++
                lastSeedArtistIndex = out.size
                artistCounts[primary] = (artistCounts[primary] ?: 0) + 1
                taken += candidate
                out += candidate
                if (signature.isNotBlank()) seen += signature
                continue
            }

            if (primary.isNotBlank()) {
                val count = artistCounts[primary] ?: 0
                if (count >= RADIO_OTHER_ARTIST_LIMIT) continue
                artistCounts[primary] = count + 1
            }
            taken += candidate
            out += candidate
            if (signature.isNotBlank()) seen += signature
        }

        // A radio that starts with three seed-artist tracks can leave the
        // eligible seed track deferred until the very end. Slot it in only
        // where the spacing rule still holds.
        for (candidate in deferredSeedArtist) {
            if (out.size >= limit) break
            if (seedArtistCount >= RADIO_SEED_ARTIST_LIMIT) break
            val spaced = seedArtistCount == 0 ||
                out.size - lastSeedArtistIndex - 1 >= RADIO_SEED_ARTIST_SPACING
            if (!spaced) continue
            val signature = signatureOf(candidate)
            if (signature.isNotBlank() && signature in seen) continue
            if (taken.any { isSameRecording(it, candidate) }) continue
            seedArtistCount++
            lastSeedArtistIndex = out.size
            taken += candidate
            out += candidate
            if (signature.isNotBlank()) seen += signature
        }

        return out
    }

    /**
     * Whether two entries are the same recording. Ids differ between the audio
     * and video cuts of a track, which is exactly the case id equality misses.
     */
    fun isSameRecording(a: Song, b: Song): Boolean {
        if (a.videoId == b.videoId) return true
        val title = normalisedTitle(a.title)
        if (title.isEmpty() || title != normalisedTitle(b.title)) return false
        // One shared name is enough. The two cuts of a track get billed in
        // whatever order the upload used — "Pritam, Arijit Singh & Shilpa Rao"
        // against "Shilpa Rao, Arijit Singh, & Pritam" is one song, twice.
        val left = artistSet(a.artist)
        val right = artistSet(b.artist)
        return left.isEmpty() || right.isEmpty() || left.any { it in right }
    }

    /**
     * `Kesariya (From "Brahmastra") | Official Video` and `Kesariya` are one
     * recording as far as a queue is concerned. Remix and cover markers are
     * deliberately left in — those really are different tracks.
     */
    fun normalisedTitle(raw: String): String = raw.lowercase(Locale.ROOT)
        .substringBefore(" | ")
        .replace(NOISE, " ")
        .replace(PUNCTUATION, " ")
        .replace(SPACES, " ")
        .trim()

    /** The lead credit of a song, used as its artist-diversity key. */
    fun primaryArtistOf(song: Song): String = artistSet(song.artist).firstOrNull().orEmpty()

    /** Normalised title plus lead artist — the cross-id identity of a recording. */
    fun signatureOf(song: Song): String = "${normalisedTitle(song.title)}|${primaryArtistOf(song)}"

    /** The cast behind a credit, split out so billing order stops mattering. */
    fun artistSet(raw: String): Set<String> = raw.lowercase(Locale.ROOT)
        .replace(TOPIC, " ")
        .split(",", "&", "·", "•", ";", " feat", " ft.", " ft ", " x ", " with ")
        .map { it.replace(PUNCTUATION, " ").replace(SPACES, " ").trim() }
        .filter { it.isNotEmpty() }
        .toSet()

    private val NOISE = Regex(
        """\((?:official|lyric|lyrics|lyrical|audio|video|visuali[sz]er|full song|hd|4k)[^)]*\)""" +
            """|\(from[^)]*\)""" +
            """|\[[^]]*]""" +
            """|\b(?:official (?:video|audio|music video)|lyrical video|full video|4k video)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val TOPIC = Regex("""\s*-\s*topic\b""", RegexOption.IGNORE_CASE)
    private val PUNCTUATION = Regex("""[^\p{L}\p{N}]+""")
    private val SPACES = Regex("""\s+""")
}
