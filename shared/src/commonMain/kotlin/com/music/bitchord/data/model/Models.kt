package com.music.bitchord.data.model

import kotlinx.serialization.Serializable

/** Tier of an item in the playback queue. */
enum class QueueTier {
    /** Explicitly queued by user ("Play Next", "Add to Queue", or preserved user queue). */
    USER_QUEUE,
    /** Part of the active Album, Playlist, or Artist collection context. */
    CONTEXT,
    /** Dynamically generated radio recommendations appended when context/user queue ends. */
    AUTOPLAY,
}

/**
 * One credited artist, as YouTube Music itself states them.
 *
 * @property browseId The artist's own channel, so their page is the one that
 * opens. Null for the rare run that names an artist without linking one.
 */
data class ArtistRef(
    val name: String,
    val browseId: String? = null,
)

/** A playable YouTube Music track. */
data class Song(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val durationText: String? = null,
    /** Browse ids lifted from the row, used by the long-press actions. */
    val artistId: String? = null,
    /**
     * Every credited artist, each with their own channel, where the row said so.
     *
     * [artistId] is the lead's and nothing else, which is why a collaboration
     * could only ever be opened at its first name. A track's byline carries one
     * navigation endpoint per artist, so the rest of them are here rather than
     * left in the response — and because a name is not an identity, this is the
     * only thing that can open the right page for the second and third credit.
     *
     * Empty on rows that state no per-artist links, which is most home cards
     * and anything read before its watch-queue entry has been looked up.
     */
    val artists: List<ArtistRef> = emptyList(),
    val albumId: String? = null,
    /** Names the album page header, which [albumId] alone can't. */
    val albumName: String? = null,
    /** A music-video upload rather than the catalogue track. */
    val isVideo: Boolean = false,
    /**
     * True for a video upload and for its manually selected catalogue match.
     * The latter remains video-origin so playback policies such as AutoMix do
     * not mistake a converted video for a normal music track.
     */
    val isVideoOrigin: Boolean = isVideo,
    /**
     * This track's identity *within one playlist*, which is not its [videoId]:
     * the same song added twice is two entries with two set-video-ids, and
     * removing one of them is only expressible in those terms. Present only on
     * rows parsed from a playlist page, which is the only place a removal can
     * be asked for from.
     */
    val setVideoId: String? = null,
    /** Which queue tier this track belongs to in the playback timeline. */
    val queueTier: QueueTier = QueueTier.CONTEXT,
    /** True when this row belongs to a bounded context (local folder, Downloads, playlist, album) whose queue must contain only that context: no AutoPlay top-up ever follows it. */
    val strictQueueContext: Boolean = false,
    /**
     * Unique, strictly immutable queue-entry identity assigned when this track
     * enters the player's queue in QueueCoordinator. Preserved across all stream transformations
     * and persistence.
     */
    val queueEntryId: String? = null,
    /**
     * The seed title of an explicitly started radio queue. Every item in that
     * queue carries the same value, so the player can keep naming the station
     * across skips and queue edits without holding UI-only session state.
     */
    val radioName: String? = null,
    /**
     * Explicit content or file URI for local device tracks or downloaded audio.
     */
    val localUri: String? = null,
    /** A premium rendition marker recorded by UMtify for its Downloads list. */
    val downloadFormat: String? = null,
    /**
     * Real filesystem path backing [localUri], when MediaStore exposes one.
     * Lets playback swap a content:// row for a raw file:// path on formats
     * that need it — see [com.music.bitchord.playback.toMediaItem].
     */
    val localPath: String? = null,
    /** MediaStore timestamps used only to sort device and downloaded libraries. */
    val localDateAddedSeconds: Long? = null,
    val localDateModifiedSeconds: Long? = null,
    /**
     * Track number within its album, from the file's own tags (`TRACK` in
     * MediaStore, `CD_TRACK_NUMBER` via retriever). Null when the tags don't
     * say — remote catalogue rows never carry one.
     *
     * Lets a local album list in release order instead of whatever the library
     * sort left standing, and lets its rows show the release's own numbers
     * rather than their position in that list.
     */
    val trackNumber: Int? = null,
    /**
     * What a non-YouTube source says it can serve this recording at, as one of
     * `LOSSLESS`, `HIGH` or `LOW` — null for every row that didn't come from
     * one.
     *
     * Carried on the row rather than discovered at stream time because it is
     * the only thing that distinguishes two catalogues holding the same track,
     * and the choice between them has to be made *before* either is asked for
     * a URL. Without it the picker was blind: a Deezer row and a 16-bit FLAC
     * row looked identical, the FLAC lost a tie-break on artist spelling, and
     * the track played as a 128kbps MP3.
     */
    val sourceQuality: String? = null,
    /**
     * Whether a `LOSSLESS` [sourceQuality] row said it was the hi-res tier
     * (`HI_RES_LOSSLESS`, `hires-96`, `24-bit`). Display only — the resolver
     * ranks on [sourceQuality], where 16-bit and 24-bit are one tier.
     */
    val sourceHiRes: Boolean = false,
    /** Explicit-content state from the catalogue; null when that source does not say. */
    val isExplicit: Boolean? = null,
    /**
     * The page, collection, or feed section that put this track in the queue.
     *
     * This is deliberately separate from [albumName]: a song can belong to an
     * album while it was actually played from Search, History, a playlist, or
     * a recommendation shelf. Kept on every queue item so Now Playing can name
     * that origin after skips and after the playback service restores a queue.
     */
    val playbackSource: String? = null,
    /** Where tapping [playbackSource] should return in the app. */
    val playbackSourceType: PlaybackSourceType? = null,
    /** Browse id for an album, playlist, or other source page. */
    val playbackSourceId: String? = null,
    /** Source folder URI or identifier for local device tracks. */
    val folderUri: String? = null,
    /** International Standard Recording Code when known (e.g. from Spotify or lossless catalogues). */
    val isrc: String? = null,
    /** True when YouTube identifies this row as a podcast episode. */
    val isPodcast: Boolean = false,
    /**
     * Factual audio quality for on-device rows: codec as probed from the
     * file itself (local) or stated by the source at download time.
     * Null means not known — never inferred from a file extension here,
     * and bit depth / sample rate / kbps are only set when measured or
     * stated. Drives the quality badge in Downloads/Local lists.
     */
    val audioCodec: String? = null,
    val audioBitDepth: Int? = null,
    val audioSampleRateHz: Int? = null,
    val audioKbps: Int? = null,
) {
    /** Legacy derived property: true if and only if [queueTier] is [QueueTier.AUTOPLAY]. */
    val fromAutoplay: Boolean get() = queueTier == QueueTier.AUTOPLAY

    /** Backward-compatibility constructor for callers passing legacy [fromAutoplay]. */
    constructor(
        videoId: String,
        title: String,
        artist: String,
        thumbnailUrl: String?,
        durationText: String? = null,
        artistId: String? = null,
        artists: List<ArtistRef> = emptyList(),
        albumId: String? = null,
        albumName: String? = null,
        isVideo: Boolean = false,
        isVideoOrigin: Boolean = isVideo,
        setVideoId: String? = null,
        fromAutoplay: Boolean,
        radioName: String? = null,
        localUri: String? = null,
        downloadFormat: String? = null,
        localPath: String? = null,
        localDateAddedSeconds: Long? = null,
        localDateModifiedSeconds: Long? = null,
        trackNumber: Int? = null,
        sourceQuality: String? = null,
        isExplicit: Boolean? = null,
        playbackSource: String? = null,
        playbackSourceType: PlaybackSourceType? = null,
        playbackSourceId: String? = null,
        folderUri: String? = null,
    ) : this(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = artistId,
        artists = artists,
        albumId = albumId,
        albumName = albumName,
        isVideo = isVideo,
        isVideoOrigin = isVideoOrigin,
        setVideoId = setVideoId,
        queueTier = if (fromAutoplay) QueueTier.AUTOPLAY else QueueTier.CONTEXT,
        queueEntryId = null,
        radioName = radioName,
        localUri = localUri,
        downloadFormat = downloadFormat,
        localPath = localPath,
        localDateAddedSeconds = localDateAddedSeconds,
        localDateModifiedSeconds = localDateModifiedSeconds,
        trackNumber = trackNumber,
        sourceQuality = sourceQuality,
        isExplicit = isExplicit,
        playbackSource = playbackSource,
        playbackSourceType = playbackSourceType,
        playbackSourceId = playbackSourceId,
        folderUri = folderUri,
    )
}

/** Which window the Most Played chart is ranked over. */
enum class MostPlayedPeriod {
    THIS_MONTH,
    THIS_YEAR,
    ALL_TIME,
}

/** A track in the Library's most-played chart. */
data class MostPlayedSong(
    val song: Song,
    val playCount: Int,
    val lastPlayedAt: Long,
)

/** How the Library Most Played card may render. */
enum class MostPlayedCardState {
    /** Not known yet: skeleton tiles, no count — never "0 songs". */
    LOADING,

    /** Known empty (new listener): the genuine empty card. */
    EMPTY,

    /** Known rows: count + top tracks. */
    POPULATED,
}

/**
 * Loading is distinct from empty: an unknown Most Played list must
 * not render as a fully-formed "0 songs" card that populates a beat
 * later. Once loaded (snapshot or fresh), empty is honest.
 */
fun mostPlayedCardState(loaded: Boolean, songCount: Int): MostPlayedCardState = when {
    songCount > 0 -> MostPlayedCardState.POPULATED
    !loaded -> MostPlayedCardState.LOADING
    else -> MostPlayedCardState.EMPTY
}

/**
 * Artwork at a given pixel size.
 *
 * YouTube serves every size from one URL via a `w<n>-h<n>` hint, so the size
 * an image is fetched at is the caller's to choose, and worth choosing in both
 * directions. Up: the size YouTube advertises is far short of what a
 * full-screen player draws, and the source images run to about 1400px, so
 * asking for more is free and sharper. Down: a row thumbnail left at the
 * advertised size costs an order of magnitude more bytes than the square it
 * fills — 84kB against 7.8kB, measured on the same cover.
 *
 * YouTube video thumbnails use their highest-resolution endpoint when one is requested.
 */
fun Song.artworkAt(px: Int): String? = thumbnailUrl.artworkAt(px)

/**
 * Whether a row is the track the player is on, for the now-playing highlight.
 *
 * Title and credit, matched exactly, and nothing else. Every id a row could be
 * matched on instead is scoped to where the row came from and so lies when
 * asked across that boundary: a set-video-id names a slot in one playlist, and
 * two playlists hand the same one to unrelated tracks, which is what used to
 * light up a stranger's row while something else played. A video id is no
 * better across catalogues — the same recording arrives with a different id
 * from a local file, a download and a module source, and the highlight would
 * simply go missing.
 *
 * The cost is that name and credit are not unique: an album track and its
 * appearance on a compilation are one and the same to this, and both light up.
 * That is the trade the highlight is meant to make — it says "this is the song
 * you are hearing", not "this is the queue entry you are hearing".
 *
 * The one place that must not use this is the player's own queue, where the
 * entry, not the song, is what the row stands for — that list matches on
 * position. Any other list asks [playingRowMatcher], which tries identity
 * before this.
 */
fun Song.isSameTrackAs(other: Song?): Boolean {
    other ?: return false
    return title == other.title && artist == other.artist
}

/**
 * Which rows of one list get the now-playing highlight: the row that was
 * played, not every row that shares its name.
 *
 * [isSameTrackAs] alone lit up both a song and its music video in a search,
 * and both an addon's stereo and Atmos rows, whichever was tapped. So
 * identity is tried first, list-wide: when any row *is* the playing track —
 * same id, and the same playlist slot when the player knows it — only that
 * row lights. Only when none is does the name rule apply, for the
 * cross-catalogue case it exists for (a local file playing over a YouTube
 * album page), and then only the first row it matches.
 */
fun playingRowMatcher(rows: List<Song>, current: Song?): (Song) -> Boolean {
    current ?: return { false }
    val sameId = rows.filter { it.videoId == current.videoId }
    if (sameId.isNotEmpty()) {
        // A playlist holding the song twice: its slot says which one.
        val slot = current.setVideoId
        if (slot != null && sameId.any { it.setVideoId == slot }) {
            return { it.videoId == current.videoId && it.setVideoId == slot }
        }
        return { it.videoId == current.videoId }
    }
    val byName = rows.firstOrNull { it.isSameTrackAs(current) } ?: return { false }
    return { it == byName }
}

/**
 * [Song.durationText] in milliseconds, or 0 when the row didn't state one.
 *
 * A row's duration is a display string — YouTube sends `"3:45"`, not a
 * number — and anything that has to *reason* about the length rather than draw
 * it needs it back as a quantity. Lyrics matching is the case that forced this
 * out into the open: LRCLIB keys its exact lookup on the track's length, and
 * falls back to whichever fuzzy hit is closest to it, so a duration of zero
 * doesn't miss — it silently matches the shortest edit of the song in the
 * database and hands back timings for a different recording.
 *
 * Zero is the answer for anything that isn't a duration, including null, so a
 * caller has one thing to check rather than a nullable *and* a range.
 */
fun Song.durationMillis(): Long = durationText.durationMillis()

/** As [Song.durationMillis], for a `M:SS` or `H:MM:SS` string on its own. */
fun String?.durationMillis(): Long {
    val parts = this?.trim()?.takeIf { it.isNotEmpty() }?.split(":") ?: return 0L
    val numbers = parts.map { it.trim().toLongOrNull() ?: return 0L }
    val seconds = when (numbers.size) {
        2 -> numbers[0] * 60 + numbers[1]
        3 -> numbers[0] * 3_600 + numbers[1] * 60 + numbers[2]
        else -> return 0L
    }
    return (seconds * 1_000).coerceAtLeast(0L)
}

/** As [Song.artworkAt], for artwork that isn't a track's. */
fun String?.artworkAt(px: Int): String? {
    if (this == null) return null
    // Folder-grouped MediaStore album art is never a track's cover (one
    // album_id for everything in Music/UMtify): treat it as no artwork so
    // no surface — player, notification, session — can show a folder-mate's
    // cover for this track.
    val lower = lowercase()
    if (lower.contains("/audio/albumart/") || lower.endsWith("/audio/albumart")) return null
    if (this.startsWith("file://") || this.startsWith("local_art://") || this.startsWith("content://") || this.startsWith("/")) return this
    // YouTube video thumbnails: never leave a row/card on the tiny
    // default/mqdefault renditions. At card size and up ask for the
    // high-resolution endpoint; below that hqdefault (480x360) is the
    // safe upgrade, since maxresdefault does not exist for every video.
    val source = when {
        px >= 1080 -> replace("hqdefault", "maxresdefault")
            .replace("mqdefault", "maxresdefault")
            .replace("sddefault", "maxresdefault")
            .replace("/default.jpg", "/maxresdefault.jpg")
        // Row/card size: hqdefault (480x360) is crisp and always exists,
        // where maxresdefault 404s for videos without a high-res upload —
        // and a failed row load is cached as a placeholder.
        px >= 256 -> replace("mqdefault", "hqdefault")
            .replace("/default.jpg", "/hqdefault.jpg")
        else -> this
    }
    val sized = source.replace(SIZE_HINT, "w$px-h$px")
    return if (isGoogleImageHost(source)) {
        sized.replace(PARAM_SIZE_HINT, "=s$px")
    } else {
        sized
    }
}

/**
 * The rendition to try when this artwork URL failed to load:
 * `maxresdefault`/`sddefault` fall back to `hqdefault`, which exists for
 * every video, before the cover is given up on. Null when there is no
 * lower rendition to try.
 */
fun String?.artworkRenditionFallback(): String? {
    if (this.isNullOrBlank()) return null
    return when {
        contains("maxresdefault") -> replace("maxresdefault", "hqdefault")
        contains("sddefault") -> replace("sddefault", "hqdefault")
        else -> null
    }
}

private fun isGoogleImageHost(url: String): Boolean {
    val host = url.substringAfter("://", "")
        .ifEmpty { url.substringAfter("//", "") }
        .substringBefore('/')
        .substringBefore(':')
        .substringBefore('?')
        .lowercase()
    return host == "ggpht.com" || host.endsWith(".ggpht.com") ||
        host == "googleusercontent.com" || host.endsWith(".googleusercontent.com")
}

private val SIZE_HINT = Regex("""w\d+-h\d+""")
private val PARAM_SIZE_HINT = Regex("""=s\d+""")

/**
 * Artwork for a list row. 320px covers the largest row consumer (84dp
 * artist circle) past 3.5x density and matches the good-art bar, at a
 * fraction of the 544 fetch bytes; decode was already bounded.
 */
const val ROW_ART_PX = 320

/** Artwork for a shelf card, at the same high-resolution square as rows. */
const val CARD_ART_PX = 544

/** Artwork for a page header, drawn near enough full width. */
const val HEADER_ART_PX = 720

/**
 * Artwork handed to the media session — the lock screen, the notification,
 * Android Auto. Generous because those surfaces draw it large and take one
 * copy: unlike a list row, nothing goes back for a better one later.
 */
const val NOTIFICATION_ART_PX = 544

/**
 * Artwork for the full player — capped at 1080px to keep album art sharp on HD displays.
 */
const val PLAYER_ART_PX = 1080

/**
 * Hard ceiling for the Now Playing sleeve decode. The fetch rung above
 * already caps Google-hosted art at [PLAYER_ART_PX], but non-Google and
 * local covers used to decode at their true original size — a 3000px
 * sleeve is ~36 MB of texture for a surface drawn at roughly 350dp,
 * which is exactly where mid-range GPUs hitch on track change. 1280px
 * stays crisp HD at sleeve size (drawn with FilterQuality.High) while
 * bounding the texture.
 */
const val PLAYER_ART_MAX_DECODE_PX = 1280

/**
 * Decode size in px for artwork displayed at [displayDp] dp: the dp bound
 * scaled by the display [density], never the fetch rung. A 52dp row on a
 * 3x phone needs ~156px, not the 544px fetch square — decoding the fetch
 * rung for every visible row is ~12x the pixels (and memory-cache bytes)
 * the surface can show. On low-RAM devices the effective density is
 * capped at 2x: a hair softer on a 3x panel, a third fewer bytes, and
 * those are the panels whose GPUs feel the decode most. The result is
 * also capped at [PLAYER_ART_MAX_DECODE_PX] so no caller can reintroduce
 * an unbounded decode through this helper.
 */
fun artworkDecodePx(displayDp: Float, density: Float, lowRamDevice: Boolean = false): Int {
    if (displayDp <= 0f || density <= 0f) return 1
    val effectiveDensity = if (lowRamDevice) minOf(density, 2f) else density
    val px = kotlin.math.ceil(displayDp * effectiveDensity).toInt()
    return px.coerceIn(1, PLAYER_ART_MAX_DECODE_PX)
}

/** [requestedPx] clamped to at most [maxPx] (and at least 1). */
fun cappedArtworkPx(requestedPx: Int, maxPx: Int): Int =
    requestedPx.coerceIn(1, maxOf(1, maxPx))

enum class BrowseType { ALBUM, ARTIST, PLAYLIST, OTHER }

/** A queue-level origin shown above Now Playing, in the style of Spotify. */
enum class PlaybackSourceType {
    HOME,
    SEARCH,
    HISTORY,
    REPLAY,
    EXPLORE,
    BROWSE,
    SHARED_LINK,
    QUEUE,
}

/** A non-track search result: album, artist or playlist. */
data class BrowseItem(
    val browseId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val type: BrowseType,
    val isPodcast: Boolean = false,
)

/** Search rows are heterogeneous once filters other than "Songs" are used. */
sealed interface SearchResult {
    /** The promoted card returned only at the head of an unfiltered search. */
    data class TopTrack(val song: Song) : SearchResult
    data class Track(val song: Song) : SearchResult
    data class Browse(val item: BrowseItem) : SearchResult
}

/**
 * One labelled block of on-device tracks — the shape Offline Mode's search page
 * is built from, since the question it answers ("which of mine is called X?")
 * has three different homes an answer can come from and a flat list would hide.
 *
 * [label] arrives already localised: the page is shared but the strings are the
 * app's, and the model has no business owning either.
 */
data class OfflineSearchGroup(val label: String, val songs: List<Song>)

enum class SearchFilter(val label: String, val params: String?) {
    /** YouTube Music's mixed search page: songs, artists, albums and playlists. */
    ALL("All", null),
    SONGS("Songs", "EgWKAQIIAWoKEAkQChAFEAMQBA=="),
    VIDEOS("Videos / Audio", "EgWKAQIQAWoKEAkQChAFEAMQBA=="),
    PODCASTS("Podcasts", "EgWKAQIrAWoKEAkQChAFEAMQBA=="),
    ALBUMS("Albums", "EgWKAQIYAWoKEAkQChAFEAMQBA=="),
    ARTISTS("Artists", "EgWKAQIgAWoKEAkQChAFEAMQBA=="),
    PLAYLISTS("Playlists", "EgWKAQIoAWoKEAkQChAFEAMQBA=="),
}

/** A card in a home-feed carousel: either a track (videoId) or an album/playlist (browseId). */
@Serializable
data class ShelfItem(
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val videoId: String?,
    val browseId: String?,
    /**
     * Local playback fields for cards built from the device's own history.
     * The Home feed's remote rows leave these null; a recently played file
     * carries them so tapping the card plays the file rather than resolving a
     * catalogue id that does not exist.
     */
    val durationText: String? = null,
    val localUri: String? = null,
    val localPath: String? = null,
    /** YouTube identified this browsable or playable row as podcast content. */
    val isPodcast: Boolean = false,
    /**
     * What this card points at, when the row that built it knew — a search
     * hit states it, a home card usually doesn't. Lets a card with no
     * [browseId] still open the right kind of page by name instead of being
     * dumped into Search. Null is the common case; callers fall back to the
     * subtitle's type word, then to the browse id's prefix.
     */
    val type: BrowseType? = null,
    /**
     * The mix/radio playlist this card represents (`RD…`/`RDTM…` from
     * `watchEndpoint.playlistId`), when the row was a mix rather than
     * a plain track. Tapping plays this exact mix seeded by
     * [videoId]/[seedVideoId] instead of a one-off seed + generic
     * AutoPlay radio.
     */
    val playlistId: String? = null,
    /**
     * For generated mix cards: the exact seed track whose cover the
     * card displays. The queue head on tap is this track, so the
     * card and the first thing heard always agree.
     */
    val seedVideoId: String? = null,
)

/** What tapping a Home shelf card must do — the card's own identity decides. */
sealed interface HomeTapAction {
    /** Generated smart mix/collection: resolve [browseId], queue head is its seed. */
    data class SmartCollection(val browseId: String) : HomeTapAction

    /** Remote mix card: play the exact [playlistId] mix seeded by [seedVideoId]. */
    data class RadioMix(val seedVideoId: String, val playlistId: String) : HomeTapAction

    /** Curated playlist card inside Song mixes: play the playlist itself. */
    data class PlayPlaylist(val browseId: String) : HomeTapAction

    /** Plain track card: play exactly [videoId] (or the local file). */
    data class PlayTrack(val videoId: String) : HomeTapAction

    /** Album/artist/playlist card elsewhere: open its page. */
    data class OpenPage(val browseId: String?) : HomeTapAction
}

/**
 * Exact card-to-action mapping for the Home feed. The displayed
 * title/artist/cover and the tap target come from the same
 * [ShelfItem] identity — never a list index, a recomputed taste
 * profile, or a neighbouring card:
 *  - `smart:` cards resolve their encoded identity;
 *  - a card carrying a mix [ShelfItem.playlistId] plays that mix;
 *  - playlist cards in "Song mixes" play (one behaviour per shelf;
 *    long-press still opens the page), elsewhere they open;
 *  - a track card plays its exact videoId/local identity;
 *  - anything else opens its page.
 */
fun homeTapAction(item: ShelfItem, shelfTitle: String): HomeTapAction {
    val browseId = item.browseId?.takeIf { it.isNotBlank() }
    if (browseId != null && browseId.startsWith("smart:")) {
        return HomeTapAction.SmartCollection(browseId)
    }
    val playlistId = item.playlistId?.takeIf { it.isNotBlank() }
    val seed = item.seedVideoId?.takeIf { it.isNotBlank() }
        ?: item.videoId?.takeIf { it.isNotBlank() }
    if (playlistId != null && seed != null &&
        (playlistId.startsWith("RD") || playlistId.startsWith("RDTM"))
    ) {
        return HomeTapAction.RadioMix(seed, playlistId)
    }
    val isPlaylistCard = item.type == BrowseType.PLAYLIST ||
        (browseId != null && (browseId.startsWith("VL") || browseId.startsWith("PL")))
    if (isPlaylistCard && browseId != null &&
        shelfTitle.equals("Song mixes", ignoreCase = true)
    ) {
        return HomeTapAction.PlayPlaylist(browseId)
    }
    val videoId = item.videoId?.takeIf { it.isNotBlank() }
    if (videoId != null && item.type != BrowseType.ALBUM &&
        item.type != BrowseType.ARTIST && item.type != BrowseType.PLAYLIST
    ) {
        return HomeTapAction.PlayTrack(videoId)
    }
    val localId = item.localUri?.takeIf { it.isNotBlank() }
        ?: item.localPath?.takeIf { it.isNotBlank() }
    if (localId != null && browseId == null) return HomeTapAction.PlayTrack(localId)
    return HomeTapAction.OpenPage(browseId)
}

/**
 * The part of a resolved Home mix appended behind its seed when the
 * seed already started playing on tap (seed-first): every resolved
 * track in order, minus the seed itself, which is already playing.
 */
fun homeMixTail(seedVideoId: String, songs: List<Song>): List<Song> =
    songs.filter { it.videoId != seedVideoId }

/**
 * A YouTube-generated playlist (radio mix, Year Recap, auto playlist) that
 * cannot be saved or cloned as itself on the account: its id is a recipe,
 * not a list, so keeping it means snapshotting its current tracks.
 */
fun isGeneratedPlaylistId(browseId: String): Boolean {
    val bare = browseId.trim().uppercase().removePrefix("VL")
    return bare.startsWith("RD") || bare == "LM" ||
        (bare.startsWith("SE") && bare.length <= 4)
}

/** Clone order preserved, exact repeats collapsed, unplayable rows dropped. */
fun dedupeSongsForClone(songs: List<Song>): List<Song> =
    songs.filter { it.videoId.isNotBlank() }.distinctBy { it.videoId }

/** Deterministic local snapshot id for a generated playlist. */
fun snapshotLocalPlaylistId(browseId: String): String =
    "snapshot_" + browseId.trim().replace(Regex("[^A-Za-z0-9_-]"), "_")

/** The signed-in Google account, as YouTube Music reports it. */
data class Account(
    val name: String,
    val email: String,
    val thumbnailUrl: String?,
)

/**
 * One identity the signed-in session can act as: the Google account's own
 * channel, plus any brand channel it owns.
 *
 * A brand channel is a separate YouTube identity attached to the same login,
 * and YouTube Music treats it as a separate listener — its own library, likes,
 * history and recommendations. Nothing in the cookie says which one is meant,
 * so a client that never asks gets whichever one the web player happens to
 * default to, which is why a listener whose music lives on a brand channel
 * signs in and is shown a stranger's account.
 *
 * @param pageId `X-Goog-PageId`. Null for the account's own channel, which is
 *   not a delegated page and must not be given one.
 * @param dataSyncId `context.user.onBehalfOfUser`, taken from the switcher's
 *   `datasyncIdToken` — never guessed, since Google answers one it cannot tie
 *   to the session with 401.
 */
data class AccountChannel(
    val name: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val pageId: String?,
    val dataSyncId: String?,
    /** Whether YouTube's own switcher marks this as the session's active one. */
    val activeOnWeb: Boolean,
) {
    /** Identity of the selection, stable across refetches of the list. */
    val key: String get() = pageId ?: dataSyncId ?: name
}

@Serializable
data class HomeShelf(
    val title: String,
    val items: List<ShelfItem>,
    /** YouTube's "strapline" — the grey line Apple Music runs under a heading. */
    val subtitle: String = "",
    val moreBrowseId: String? = null,
    val moreParams: String? = null,
)

/**
 * Titles of the shelves UMtify generates itself for Home, as opposed to rows
 * the feed served. Kept beside the model so the dedupe pass and the Home
 * ordering pass agree on what "generated" means — including for shelves
 * restored from the disk cache.
 */
private val GENERATED_HOME_SHELF_TITLES = setOf(
    "song mixes",
    "covers and remixes",
    "trending songs for you",
    "mixed for you",
    "discover",
    "popular albums and singles",
    "new releases",
    "recommended playlists",
    "artist playlists",
    "language playlists",
    "artist mixes",
    "mood mixes",
    "era mixes",
    "language mixes",
    "mix playlists",
    // Hub-lane playlist shelves: generated too, so the snapshot seed
    // restores them into the engine and the renderable floor applies.
    // Missing here, Mood/Era/Genre/Trending/Community playlists were
    // dropped on every cold start and the page reloaded from skeleton.
    "mood playlists",
    "era playlists",
    "genre playlists",
    "trending playlists",
    "community playlists",
    "your favorite artists",
    "your top artists",
    "top artists",
)

/**
 * Whether this shelf is one UMtify generated (smart/recommendation), by its
 * generated title. The listener's own history shelves — Recents, Listen
 * again, the time-of-day mix — are never generated in this sense, however
 * they were built.
 */
val HomeShelf.isGeneratedHomeShelf: Boolean
    get() = title.trim().lowercase() in GENERATED_HOME_SHELF_TITLES

/** A generated shelf needs at least this many cards to earn its row on Home. */
const val MIN_GENERATED_SHELF_ITEMS = 3

/**
 * Whether this is a YouTube Music "SIMILAR TO" artist recommendation shelf.
 *
 * The eyebrow lives in the strapline, not the title: the shelf arrives as
 * title "Javed Ali" with subtitle "SIMILAR TO SHREYA GHOSHAL", so the
 * title-only forbidden checks both Home passes used to run never saw it and
 * a sparse single-card block rendered. Checked against title *and*
 * subtitle here, beside the model, so the dedupe pass and the ordering
 * pass cannot drift apart on it. The "because you play" strapline form is
 * the same shelf family and is refused on the same terms.
 */
val HomeShelf.isSimilarToHomeShelf: Boolean
    get() {
        val titleLower = title.trim().lowercase()
        val subtitleLower = subtitle.trim().lowercase()
        return titleLower.startsWith("similar to") ||
            subtitleLower.startsWith("similar to") ||
            titleLower.startsWith("tương tự như") ||
            subtitleLower.startsWith("tương tự như") ||
            subtitleLower.contains("because you play")
    }

/** History shelves are the listener's own rows and keep any non-empty size. */
val HomeShelf.isHistoryHomeShelf: Boolean
    get() = title.trim().lowercase() in setOf("recents", "listen again")

/**
 * Whether this is a raw (feed-served, not generated, not history) shelf of
 * artist cards — the shape a "SIMILAR TO" block takes when its strapline
 * is missing or localised beyond recognition. Artist cards are browsable
 * rows with no playable id whose type/subtitle/browse id names an artist.
 */
val HomeShelf.isRawArtistHomeShelf: Boolean
    get() {
        if (isGeneratedHomeShelf || isHistoryHomeShelf || items.isEmpty()) return false
        val artistCards = items.count { item ->
            item.videoId.isNullOrBlank() && (
                item.type == BrowseType.ARTIST ||
                    item.subtitle.trim().equals("Artist", ignoreCase = true) ||
                    item.browseId?.startsWith("UC") == true
                )
        }
        return artistCards > 0 && artistCards * 2 >= items.size
    }

/**
 * Whether this shelf may render on Home at its current size. A generated
 * shelf that dedupe/language filtering shrank below
 * [MIN_GENERATED_SHELF_ITEMS] is hidden rather than shown as a near-empty
 * row, and so is a sparse raw artist shelf; history and other feed
 * shelves render at any non-empty size. "SIMILAR TO" shelves never render.
 */
val HomeShelf.isRenderableHomeShelf: Boolean
    get() = items.isNotEmpty() &&
        !isSimilarToHomeShelf &&
        (!isGeneratedHomeShelf || items.size >= MIN_GENERATED_SHELF_ITEMS) &&
        (!isRawArtistHomeShelf || items.size >= MIN_GENERATED_SHELF_ITEMS)

/**
 * These shelves minus any that mostly repeat one already on the page, or one earlier in this
 * batch. YouTube serves the same new releases from FEmusic_new_releases ("Albums & singles") and
 * FEmusic_explore ("New albums & singles"), lightly reordered under a different heading, so a
 * title check alone lets both through.
 *
 * Only browsable items (albums, playlists, artists) are compared. Song shelves overlap on
 * purpose: Recents and YouTube's own "Listen again" share tracks but rank them differently.
 */
fun List<HomeShelf>.withoutRepeatsOf(existing: List<HomeShelf>): List<HomeShelf> {
    val shown = existing.toMutableList()
    return filter { shelf ->
        val keys = shelf.browseKeys()
        val repeat = keys.isNotEmpty() && shown.any { other ->
            val shared = other.browseKeys().count { it in keys }
            shared > 0 && shared >= REPEAT_SHELF_SHARE * minOf(shelf.items.size, other.items.size)
        }
        if (!repeat) shown += shelf
        !repeat
    }
}

/** Share of the smaller shelf's items both must hold for one to count as a repeat of the other. */
private const val REPEAT_SHELF_SHARE = 0.6

private fun HomeShelf.browseKeys(): Set<String> = items.mapNotNullTo(HashSet()) { it.browseId }

/** A page of the Home feed, plus the token for the next one — null once exhausted. */
data class HomeFeed(
    val shelves: List<HomeShelf>,
    val continuation: String?,
)

/** One server-defined group of the buttons shown on Explore. */
data class MoodGenreSection(
    val title: String,
    val items: List<MoodGenre>,
)

/** A mood or genre button and the exact browse request that it represents. */
data class MoodGenre(
    val title: String,
    val browseId: String,
    val params: String?,
    /** First real cover from the category's playlist shelves, loaded in the background. */
    val thumbnailUrl: String? = null,
    /** YouTube Music's own stripe colour for the button, as ARGB; null when the button carries none. */
    val stripeColor: Long? = null,
)

/**
 * The signed-in library, as YouTube Music splits it: the auto-generated Liked
 * Music playlist, the tracks explicitly added to the library, and a shelf per
 * saved collection (playlists, albums, artists, subscriptions, podcasts).
 */
data class LibraryPage(
    val likedSongs: List<Song>,
    val librarySongs: List<Song>,
    val shelves: List<HomeShelf>,
    /**
     * The continuation token behind [likedSongs]' first page, when Liked Music
     * has more tracks than that one page held. Consumed by whoever owns the
     * library's lifecycle to finish syncing the liked collection into
     * [com.music.bitchord.data.LikeState]; never stored as page state.
     */
    val likedContinuation: String? = null,
) {
    val isEmpty: Boolean
        get() = likedSongs.isEmpty() && librarySongs.isEmpty() && shelves.isEmpty()
}

/** A browsed album / artist / playlist page. */
data class DetailPage(
    val browseId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val songs: UiState<List<Song>>,
    val type: BrowseType = BrowseType.OTHER,
    /** Continuation behind the currently visible songs, if the listing can grow. */
    val continuation: String? = null,
    /** Albums / singles carousels, populated for artist pages. */
    val sections: List<HomeShelf> = emptyList(),
    /**
     * Tracks YouTube offers to round out a playlist but that were never
     * added — see [com.music.bitchord.data.innertube.InnertubeParser.parsePlaylistShelf].
     * Shown as their own section with a button to actually add them, rather
     * than folded into [songs] where they'd read as the user's own picks.
     */
    val suggestedSongs: List<Song> = emptyList(),
    /**
     * Whether this release can be saved to the library and whether it already
     * is — null when the page doesn't offer it at all. Only ever set for an
     * album or playlist fetched with a session; see [LibraryState].
     */
    val library: LibraryState? = null,
    /**
     * The editorial blurb YouTube Music writes for a release or an artist —
     * absent for most playlists, which is also why the "About" section only
     * ever shows for an album or an artist page.
     */
    val description: String? = null,
    /** "1.2M subscribers" off an artist page's header — see [ArtistPage.subscriberCountText]. */
    val subscriberCountText: String? = null,
    /** "3.4M monthly listeners" off an artist page's header. */
    val monthlyListenerCount: String? = null,
    /**
     * Whether this artist's channel can be subscribed to and whether it already
     * is — null when the page doesn't offer it. Only ever set for an artist page
     * fetched with a session; see [SubscriptionState].
     */
    val subscription: SubscriptionState? = null,
)

/**
 * Whether an album or playlist is in the library, and the id that changes that.
 *
 * YouTube has no "save" verb for a release: a saved album is a *liked* one, and
 * what gets liked is the playlist behind the page rather than the browse id the
 * page was fetched with — an `MPREb…` album is backed by an `OLAK5uy_…`
 * playlist, and liking the browse id does nothing at all. So the id has to be
 * read off the page rather than derived from what was asked for.
 */
data class LibraryState(
    val playlistId: String,
    val saved: Boolean,
)

/**
 * Whether an artist's channel is subscribed to, and the channel that changes.
 *
 * An artist page is a channel page underneath, and subscribing is the YouTube
 * verb rather than a Music one: it takes the `UC…` channel id, which is also the
 * page's own browse id. Read off the header's subscribe button rather than
 * assumed from the browse id, because the button is also what says whether
 * YouTube offers the action here at all.
 */
data class SubscriptionState(
    val channelId: String,
    val subscribed: Boolean,
)

/** Parsed artist landing page. */
data class ArtistPage(
    val songs: List<Song>,
    /** Playlist holding the artist's full song list, when the page links one. */
    val moreSongsBrowseId: String?,
    val sections: List<HomeShelf>,
    /** The artist's own picture, off the page header. */
    val thumbnailUrl: String? = null,
    /** The single artist this page is for, as the header bills them. */
    val name: String? = null,
    /** The artist bio YouTube Music writes for the page, when it has one. */
    val description: String? = null,
    /** "1.2M subscribers" — the artist's YouTube channel, when subscribed counts are shown. */
    val subscriberCountText: String? = null,
    /** "3.4M monthly listeners", off the same header. */
    val monthlyListenerCount: String? = null,
    /** The header's subscribe button, when the page carries one. */
    val subscription: SubscriptionState? = null,
)

/**
 * A track's thumbs rating on the signed-in account.
 *
 * [INDIFFERENT] is YouTube's own word for "neither", and is a real state
 * rather than the absence of one — clearing a like is a request in its own
 * right (`like/removelike`), not the omission of one.
 */
enum class LikeStatus { LIKE, DISLIKE, INDIFFERENT }

/** Who can see a playlist. YouTube's own three values, sent verbatim. */
enum class PlaylistPrivacy(val label: String, val apiValue: String) {
    PRIVATE("Private", "PRIVATE"),
    UNLISTED("Unlisted", "UNLISTED"),
    PUBLIC("Public", "PUBLIC"),
}

/**
 * One of the account's own playlists, as the picker lists them.
 *
 * [playlistId] is the raw id (no `VL`), because that is what the edit endpoint
 * takes; [browseId] is the same playlist addressed as a page. Keeping both
 * spares every caller from remembering which prefix each side wants.
 */
data class UserPlaylist(
    val playlistId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
) {
    val browseId: String get() = "VL$playlistId"
}

/**
 * The per-track state that only YouTube can answer: its rating, and whether it
 * is in the library.
 *
 * Library membership is not addressable by video id — it is toggled with an
 * opaque feedback token that YouTube mints per row and per direction, so the
 * tokens have to be fetched before the action can be offered at all. Both
 * arrive together on the watch queue's own menu, which is why this is one
 * lookup rather than two.
 */
data class SongMenu(
    /**
     * The rating YouTube states on this row, or null when the row states
     * none — which is common, and is *not* the same as INDIFFERENT. A watch
     * queue frequently renders without a like button at all, and reading that
     * silence as "not liked" is how a liked song ends up claiming it isn't.
     */
    val likeStatus: LikeStatus?,
    val inLibrary: Boolean,
    val addToLibraryToken: String?,
    val removeFromLibraryToken: String?,
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
