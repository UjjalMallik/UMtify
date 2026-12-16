package com.music.bitchord.ui

import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isExactArtistMatch
import com.music.bitchord.data.model.normalizedArtistName

/**
 * The fallback behind a "Your favorite artists" tap.
 *
 * That shelf is built from listening evidence, so a row can easily have no
 * channel id at all — a local file's tag, a taste anchor, a name whose avatar
 * lookup never landed — and a stored id can also simply stop answering.
 * Neither may dead-end: the tap resolves the artist through search when it
 * can, and otherwise opens an artist page populated from the tracks already
 * known to be theirs (on this device first, then streaming search hits).
 *
 * Everything here is a pure function of names and track lists so the rules
 * can be tested without a network or a device library.
 */

/**
 * Page id for an artist page that has no channel behind it yet. It only has
 * to be stable for the name and unmistakable for a real browse id: if search
 * later resolves the channel, the page swaps this for the real id.
 */
const val ARTIST_FALLBACK_PAGE_PREFIX = "artist-fallback:"

fun artistFallbackPageId(artistName: String): String =
    ARTIST_FALLBACK_PAGE_PREFIX + normalizedArtistName(artistName)

fun isArtistFallbackPageId(browseId: String?): Boolean =
    browseId?.startsWith(ARTIST_FALLBACK_PAGE_PREFIX) == true

/**
 * The artist a search can stand behind: an exact name match of artist type,
 * never the id that just failed, never a similar name. Asking for `2115`
 * must not open White 2115 — the same rule [isExactArtistMatch] already
 * applies to credits without a channel.
 */
fun selectArtistFallbackCandidate(
    candidates: List<BrowseItem>,
    artistName: String,
    excludeBrowseId: String? = null,
): BrowseItem? = candidates.firstOrNull { item ->
    item.type == BrowseType.ARTIST &&
        item.browseId.isNotBlank() &&
        item.browseId != excludeBrowseId &&
        !isArtistFallbackPageId(item.browseId) &&
        isExactArtistMatch(item.title, artistName)
}

/**
 * Whether [song] is credited to [artistName] — as the whole credit, as one
 * name in a collaboration, or as a per-artist ref the row carried. A
 * "- Topic" channel suffix is the catalogue's spelling of the same artist.
 * Similar names do not match: containment is not identity.
 */
fun songMatchesArtist(song: Song, artistName: String): Boolean {
    val wanted = normalizedArtistName(artistName)
    if (wanted.isEmpty()) return false
    if (song.artists.any { normalizedArtistName(it.name) == wanted }) return true
    return creditNames(song.artist).any { normalizedArtistName(it) == wanted }
}

/** The individual names in a credit line: "A, B & C feat. D" -> A, B, C, D. */
private fun creditNames(credit: String): List<String> {
    val cleaned = credit
        .replace(Regex("""(?i)\s*-\s*topic\s*$"""), "")
        .trim()
    if (cleaned.isEmpty()) return emptyList()
    val segments = cleaned
        // No trailing \b after "feat."/"ft.": a period followed by a space
        // is not a word boundary, so requiring one would never split there.
        .split(Regex("""(?i)\s*(?:,|;|&|\bfeaturing\b|\bfeat\.?|\bft\.?)\s*"""))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    // The whole credit too: "Simon & Garfunkel" is one artist whose name
    // contains the separator the split above would cut on.
    return (listOf(cleaned) + segments).distinct()
}

/**
 * One artist page's worth of tracks from the three places they can come
 * from. On-device copies lead — they play offline and are certainly the
 * right recording — downloads next, streaming search hits last. The same
 * recording arriving from two sources (a download and its catalogue row, a
 * local file and a search hit) is shown once, in its most local form.
 */
fun mergeArtistFallbackTracks(
    artistName: String,
    local: List<Song>,
    downloaded: List<Song>,
    streaming: List<Song>,
    limit: Int = 50,
): List<Song> {
    if (normalizedArtistName(artistName).isEmpty() || limit <= 0) return emptyList()
    val seenIds = HashSet<String>()
    val seenRecordings = HashSet<String>()
    val out = mutableListOf<Song>()
    for (song in local + downloaded + streaming) {
        if (out.size >= limit) break
        if (!songMatchesArtist(song, artistName)) continue
        val id = song.localUri?.takeIf { it.isNotBlank() }
            ?: song.localPath?.takeIf { it.isNotBlank() }
            ?: song.videoId.takeIf { it.isNotBlank() }
        if (id != null && !seenIds.add(id)) continue
        val recording = normalizedArtistName(song.title) + "|" +
            normalizedArtistName(artistName)
        if (!seenRecordings.add(recording)) continue
        out += song
    }
    return out
}
