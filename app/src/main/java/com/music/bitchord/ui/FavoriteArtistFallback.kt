package com.music.bitchord.ui

import com.music.bitchord.data.model.ArtistRef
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

/** The individual names in a credit line, without the whole line: "A, B & C" -> A, B, C. */
fun splitCreditNames(credit: String): List<String> {
    val cleaned = credit.replace(Regex("""(?i)\s*-\s*topic\s*$"""), "").trim()
    if (cleaned.isEmpty()) return emptyList()
    return cleaned.split(Regex("""(?i)\s*(?:,|;|&|\bfeaturing\b|\bfeat\.?|\bft\.?)\s*"""))
        .map { it.trim() }.filter { it.isNotEmpty() }
        .distinctBy { normalizedArtistName(it) }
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

/**
 * The same never-dead-end rule, generalized from favorite artists to every
 * entity a tap can name: an artist, an album, or a playlist.
 *
 * A tap may carry a real browse id, a dead one, or only a name (a local
 * file's tag, a Replay chart row, a credit YouTube never linked). All three
 * open a page immediately — the real id when there is one, a synthetic
 * `*-fallback:` id when there is not — and the page then resolves itself:
 * an exact search hit swaps in the real id, otherwise the page populates
 * from tracks already known to belong to it. Only when even that finds
 * nothing does the page say so, in place; navigation itself never fails
 * with a toast and never opens a similar-but-wrong entity.
 */

const val ALBUM_FALLBACK_PAGE_PREFIX = "album-fallback:"
const val PLAYLIST_FALLBACK_PAGE_PREFIX = "playlist-fallback:"

/** What a fallback page is trying to become, and what is already known of it. */
data class FallbackSpec(
    val type: BrowseType,
    /** Artist name, album title, or playlist title, as the tap spelled it. */
    val name: String,
    /** Album artist / playlist owner, when the tap knew it; disambiguates search. */
    val artistHint: String? = null,
    /** Tracks already known to belong to the entity (e.g. the tapped song). */
    val seedSongs: List<Song> = emptyList(),
) {
    /** The synthetic page id this spec opens under when it has no real id. */
    val syntheticPageId: String get() = entityFallbackPageId(type, name, artistHint)
}

fun entityFallbackPageId(type: BrowseType, name: String, artistHint: String? = null): String =
    when (type) {
        BrowseType.ARTIST -> artistFallbackPageId(name)
        BrowseType.ALBUM -> ALBUM_FALLBACK_PAGE_PREFIX +
            normalizedArtistName(name) + "|" + normalizedArtistName(artistHint.orEmpty())
        // Playlists key on title alone; the owner rides in the page subtitle
        // and is re-derived from there (see [fallbackSpecFromSyntheticId]).
        else -> PLAYLIST_FALLBACK_PAGE_PREFIX + normalizedArtistName(name)
    }

fun isEntityFallbackPageId(browseId: String?): Boolean =
    browseId != null && (
        browseId.startsWith(ARTIST_FALLBACK_PAGE_PREFIX) ||
            browseId.startsWith(ALBUM_FALLBACK_PAGE_PREFIX) ||
            browseId.startsWith(PLAYLIST_FALLBACK_PAGE_PREFIX)
        )

/**
 * Re-derives the spec behind a synthetic page id, for a page reopened with
 * only its id, title and subtitle in hand ("Playing from", a restored
 * stack). Null for every real browse id. The title/subtitle spellings win
 * over the folded id payload; the payload is the last resort for a blank
 * title.
 */
fun fallbackSpecFromSyntheticId(
    browseId: String,
    title: String,
    subtitle: String?,
): FallbackSpec? {
    val (type, payload) = when {
        browseId.startsWith(ARTIST_FALLBACK_PAGE_PREFIX) ->
            BrowseType.ARTIST to browseId.removePrefix(ARTIST_FALLBACK_PAGE_PREFIX)
        browseId.startsWith(ALBUM_FALLBACK_PAGE_PREFIX) ->
            BrowseType.ALBUM to browseId.removePrefix(ALBUM_FALLBACK_PAGE_PREFIX)
        browseId.startsWith(PLAYLIST_FALLBACK_PAGE_PREFIX) ->
            BrowseType.PLAYLIST to browseId.removePrefix(PLAYLIST_FALLBACK_PAGE_PREFIX)
        else -> return null
    }
    val name = title.trim().ifBlank { payload.substringBefore('|').trim() }
    if (name.isEmpty()) return null
    val hint = artistHintFromSubtitle(subtitle, type)
        ?: payload.substringAfter('|', "").trim().ifBlank { null }
    return FallbackSpec(type = type, name = name, artistHint = hint)
}

/** Subtitle words that say what a thing is, not who made it. */
private val SUBTITLE_TYPE_WORDS = setOf(
    "album", "single", "ep", "playlist", "artist", "song", "video",
    "podcast", "auto playlist", "profile",
)

/**
 * The artist/owner a card subtitle names: "Album • Fossils • 2020" ->
 * Fossils, "Fossils" -> Fossils, "Playlist • 12 songs" -> null. Type words,
 * years and tallies are not names; taking one as a hint would match every
 * candidate that repeats it.
 */
fun artistHintFromSubtitle(subtitle: String?, type: BrowseType): String? {
    if (type == BrowseType.ARTIST) return null
    val parts = subtitle.orEmpty().split('•', '·')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    return parts.firstOrNull { part ->
        val folded = normalizedArtistName(part)
        folded !in SUBTITLE_TYPE_WORDS &&
            !part.matches(Regex("""\d{4}""")) &&
            !part.matches(Regex("""(?i)\d[\d,.]*\s*(songs?|tracks?|videos?|episodes?|views?|subscribers?|monthly listeners?)"""))
    }
}

/**
 * What a shelf card points at, from its subtitle's leading type word:
 * "Album • …" / "Single • …" / "EP • …" -> ALBUM, "Artist" -> ARTIST,
 * "Playlist • …" -> PLAYLIST. Null when the subtitle doesn't say — the
 * caller then has no entity to open by name and must not guess one.
 */
fun shelfItemTypeHint(subtitle: String): BrowseType? =
    when (normalizedArtistName(subtitle.substringBefore('•').substringBefore('·'))) {
        "album", "single", "ep" -> BrowseType.ALBUM
        "artist" -> BrowseType.ARTIST
        "playlist", "auto playlist" -> BrowseType.PLAYLIST
        else -> null
    }

/** Whether a browse row's subtitle names [hint] as one of its credits/owners. */
private fun subtitleNames(subtitle: String, hint: String): Boolean {
    val wanted = normalizedArtistName(hint)
    if (wanted.isEmpty()) return false
    if (normalizedArtistName(subtitle) == wanted) return true
    return subtitle.split('•', '·').any { segment ->
        creditNames(segment.trim()).any { normalizedArtistName(it) == wanted }
    }
}

/**
 * The album a search can stand behind: exact title, and — when the tap knew
 * the artist — that artist named in the row's subtitle. Same-titled albums
 * by other artists are the whole reason the hint exists; with no hint, two
 * exact-title rows are ambiguous and neither is opened (the merge below
 * still populates the page from known tracks).
 */
fun selectAlbumFallbackCandidate(
    candidates: List<BrowseItem>,
    title: String,
    artistHint: String?,
    excludeBrowseId: String? = null,
): BrowseItem? {
    val exact = candidates.filter { item ->
        item.type == BrowseType.ALBUM &&
            item.browseId.isNotBlank() &&
            item.browseId != excludeBrowseId &&
            !isEntityFallbackPageId(item.browseId) &&
            isExactArtistMatch(item.title, title)
    }
    val hint = artistHint?.takeIf { it.isNotBlank() }
        ?: return exact.singleOrNull()
    return exact.firstOrNull { subtitleNames(it.subtitle, hint) }
}

/**
 * The playlist a search can stand behind: exact title, and — when the owner
 * is known — that owner named in the subtitle. Playlist titles repeat
 * constantly ("Chill", "Workout"), so without an owner only a lone
 * exact-title hit is unambiguous enough to open.
 */
fun selectPlaylistFallbackCandidate(
    candidates: List<BrowseItem>,
    title: String,
    ownerHint: String?,
    excludeBrowseId: String? = null,
): BrowseItem? {
    val exact = candidates.filter { item ->
        item.type == BrowseType.PLAYLIST &&
            item.browseId.isNotBlank() &&
            item.browseId != excludeBrowseId &&
            !isEntityFallbackPageId(item.browseId) &&
            isExactArtistMatch(item.title, title)
    }
    val hint = ownerHint?.takeIf { it.isNotBlank() }
        ?: return exact.singleOrNull()
    return exact.firstOrNull { subtitleNames(it.subtitle, hint) }
}

/** The exact search hit for [spec], by type; null opens no stranger. */
fun selectEntityFallbackCandidate(
    candidates: List<BrowseItem>,
    spec: FallbackSpec,
    excludeBrowseId: String? = null,
): BrowseItem? = when (spec.type) {
    BrowseType.ARTIST -> selectArtistFallbackCandidate(candidates, spec.name, excludeBrowseId)
    BrowseType.ALBUM -> selectAlbumFallbackCandidate(candidates, spec.name, spec.artistHint, excludeBrowseId)
    else -> selectPlaylistFallbackCandidate(candidates, spec.name, spec.artistHint, excludeBrowseId)
}

/**
 * Whether [song] belongs to the album [albumTitle]: its own album tag says
 * so exactly, and — when the artist is known — it is credited to them. A
 * same-titled album by someone else contributes nothing.
 */
fun songMatchesAlbum(song: Song, albumTitle: String, artistHint: String?): Boolean {
    val album = song.albumName ?: return false
    if (!isExactArtistMatch(album, albumTitle)) return false
    val hint = artistHint?.takeIf { it.isNotBlank() } ?: return true
    return songMatchesArtist(song, hint)
}

/**
 * One fallback page's tracks from everywhere they can come from. Seed songs
 * lead — the tap already proved they belong — then on-device copies,
 * downloads/cache, and streaming/history hits, each filtered by the spec's
 * matcher (artist credit, album tag+artist). A playlist has no tag to match
 * on, so it takes its seeds plus [downloaded], which the caller pre-filters
 * to the downloaded collection of exactly this title; local/streaming rows
 * are never guessed into a playlist. The same recording from two sources
 * shows once, in its most local form.
 */
fun mergeFallbackTracks(
    spec: FallbackSpec,
    local: List<Song>,
    downloaded: List<Song>,
    streaming: List<Song>,
    limit: Int = 100,
): List<Song> {
    if (normalizedArtistName(spec.name).isEmpty() || limit <= 0) return emptyList()
    val matches: (Song) -> Boolean = when (spec.type) {
        BrowseType.ARTIST -> { song -> songMatchesArtist(song, spec.name) }
        BrowseType.ALBUM -> { song -> songMatchesAlbum(song, spec.name, spec.artistHint) }
        else -> { _ -> false }
    }
    val ordered = if (spec.type == BrowseType.PLAYLIST) {
        spec.seedSongs + downloaded
    } else {
        spec.seedSongs + local.filter(matches) + downloaded.filter(matches) +
            streaming.filter(matches)
    }
    val seenIds = HashSet<String>()
    val seenRecordings = HashSet<String>()
    val out = mutableListOf<Song>()
    for (song in ordered) {
        if (out.size >= limit) break
        val id = song.localUri?.takeIf { it.isNotBlank() }
            ?: song.localPath?.takeIf { it.isNotBlank() }
            ?: song.videoId.takeIf { it.isNotBlank() }
        if (id != null && !seenIds.add(id)) continue
        val recording = normalizedArtistName(song.title) + "|" +
            normalizedArtistName(song.artist)
        if (!seenRecordings.add(recording)) continue
        out += song
    }
    return out
}

/**
 * The per-artist rows a track menu offers: one per credited artist, each
 * with its channel id when the row stated one. [Song.artists] when present;
 * otherwise the credit line split into names, the lead keeping
 * [Song.artistId]. A collaboration is never offered as one whole-credit
 * "artist" — that name is nobody.
 */
fun songArtistCredits(song: Song): List<ArtistRef> {
    val stated = song.artists
        .filter { it.name.isNotBlank() }
        .distinctBy { normalizedArtistName(it.name) }
    if (stated.isNotEmpty()) {
        val leadId = song.artistId?.takeIf { it.isNotBlank() }
        return if (leadId != null && stated.none { it.browseId == leadId }) {
            val leadName = splitCreditNames(song.artist).firstOrNull() ?: song.artist.trim()
            if (leadName.isNotBlank() &&
                stated.none { normalizedArtistName(it.name) == normalizedArtistName(leadName) }
            ) {
                listOf(ArtistRef(leadName, leadId)) + stated
            } else {
                stated
            }
        } else {
            stated
        }
    }
    val names = splitCreditNames(song.artist)
    if (names.isEmpty()) return emptyList()
    // A name containing a separator ("Simon & Garfunkel") splits into pieces
    // that are nobody; when the row states one channel for the whole line
    // and no per-artist refs, the whole credit is the safer single row only
    // if it does not also split — otherwise the pieces are the credits and
    // the lead id belongs to the first of them.
    return names.mapIndexed { index, name ->
        ArtistRef(name, if (index == 0) song.artistId?.takeIf { it.isNotBlank() } else null)
    }
}
