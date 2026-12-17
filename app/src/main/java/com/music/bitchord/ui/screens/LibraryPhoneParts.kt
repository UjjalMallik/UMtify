package com.music.bitchord.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import com.music.bitchord.R
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.spotify_logo
import com.music.bitchord.data.LocalMediaRepository
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.stats.ListeningStats
import com.music.bitchord.download.Downloads
import com.music.bitchord.download.SavedCollection
import com.music.bitchord.playback.AudioCache
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.ReplayCardRowSkeleton
import com.music.bitchord.ui.replay.ReplayCardRow
import com.music.bitchord.ui.replay.ReplayHeroCard
import com.music.bitchord.ui.replay.ReplayStoryPage
import com.music.bitchord.ui.replay.cards
import com.music.bitchord.ui.replay.formatListening
import com.music.bitchord.ui.replay.formatMinutes
import com.music.bitchord.ui.replay.replayCount

// The phone's halves of the shared Library page: its list of folders, what
// sits on its "On device" shelf, and the way in to Replay at its head.

/**
 * The phone's folders, drawn as a list under the Replay cards: Downloads and
 * Local Music, the song cache when Settings has it shown, and the two remote
 * libraries it can reach.
 */
@Composable
fun libraryLinks(): List<LibraryLink> {
    val context = LocalContext.current
    val isBn = remember { Locale.getDefault().language == "bn" }

    val webdavConfigured by AppSettings.webdavUrl.collectAsStateWithLifecycle()
    val smbHost by AppSettings.smbHost.collectAsStateWithLifecycle()
    val smbShare by AppSettings.smbShare.collectAsStateWithLifecycle()
    val showCacheFolder by AppSettings.showCacheFolder.collectAsStateWithLifecycle()
    val spotifyConnected by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()

    // Live Downloads count: exactly the playable files in Music/UMtify.
    // Never seeded from Downloads.saved.size — that map holds alias ids and,
    // before reconciliation, records pointing outside the folder, which is
    // how the badge read 49 over a 16-file folder. Loading the count is one
    // of the moments reconciliation runs.
    val savedDownloads by Downloads.saved.collectAsStateWithLifecycle()
    var downloadsCount by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(savedDownloads) {
        downloadsCount = runCatching {
            Downloads.reconcileIfStale(context).size
        }.getOrNull() ?: downloadsCount
    }

    // Live local music count
    val localFolders by AppSettings.localMusicFolders.collectAsStateWithLifecycle()
    val localFolderUri by AppSettings.localMusicFolderUri.collectAsStateWithLifecycle()
    val localCustomFolders by AppSettings.localMusicCustomFolders.collectAsStateWithLifecycle()
    val localExcludedSongs by AppSettings.localMusicExcludedSongs.collectAsStateWithLifecycle()
    val localSelectedSongs by AppSettings.localMusicSelectedSongs.collectAsStateWithLifecycle()
    var localMusicCount by remember { mutableStateOf<Int?>(null) }
    // Recount when the local index itself changes (deletes included), not
    // only when folder/settings flows move.
    val allLocalSongs by LocalMediaRepository.allLocalSongsFlow.collectAsStateWithLifecycle()
    LaunchedEffect(localFolders, localFolderUri, localCustomFolders, localExcludedSongs, localSelectedSongs, allLocalSongs) {
        val count = runCatching { LocalMediaRepository.getLocalMusic(context).size }.getOrNull()
        localMusicCount = count
    }

    // Live cached songs count
    var cachedSongsCount by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(showCacheFolder) {
        val count = runCatching { AudioCache.cachedSongs().size }.getOrNull()
        cachedSongsCount = count
    }

    fun link(
        title: String,
        subtitle: String,
        browseId: String,
        icon: ImageVector = deviceFolderIcon(browseId) ?: Icons.Rounded.Cloud,
        count: Int? = null,
    ) = LibraryLink(
        item = ShelfItem(
            title = title,
            subtitle = subtitle,
            thumbnailUrl = null,
            videoId = null,
            browseId = browseId,
        ),
        icon = icon,
        count = count,
    )

    val downloadsSubtitle = if (downloadsCount != null) {
        if (isBn) "${downloadsCount}টি ডাউনলোড করা গান" else "$downloadsCount downloaded songs"
    } else {
        stringResource(R.string.downloaded_songs)
    }

    val localSubtitle = if (localMusicCount != null) {
        if (isBn) "${localMusicCount}টি অডিও ফাইল ডিভাইসে" else "$localMusicCount audio files on device"
    } else {
        stringResource(R.string.audio_files_on_device)
    }

    val cachedSubtitle = if (cachedSongsCount != null) {
        if (isBn) "${cachedSongsCount}টি ক্যাশড গান" else "$cachedSongsCount cached songs"
    } else {
        stringResource(R.string.cached_songs_subtitle)
    }

    return listOfNotNull(
        link(
            stringResource(R.string.downloads),
            downloadsSubtitle,
            "local:downloads",
            count = downloadsCount,
        ),
        link(
            stringResource(R.string.local_music),
            localSubtitle,
            "local:all",
            count = localMusicCount,
        ),
        // Opt-in from Settings → Storage: what the song cache is holding from
        // YouTube and JioSaavn. See [com.music.bitchord.playback.AudioCache.cachedSongs].
        link(
            stringResource(R.string.cached_songs),
            cachedSubtitle,
            CACHE_FOLDER_BROWSE_ID,
            count = cachedSongsCount,
        ).takeIf { showCacheFolder },
        // Only once set up in Sources; unconfigured, they'd just be dead ends.
        link(
            stringResource(R.string.webdav),
            stringResource(R.string.webdav_subtitle),
            com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID,
        ).takeIf { webdavConfigured.isNotBlank() },
        link(
            stringResource(R.string.smb),
            stringResource(R.string.smb_subtitle),
            com.music.bitchord.data.smb.SmbConfig.BROWSE_ID,
        ).takeIf { smbHost.isNotBlank() && smbShare.isNotBlank() },
        // Only while signed in to Spotify in Settings → Accounts; it opens that
        // account's playlists rather than a browse page.
        link(
            stringResource(R.string.spotify),
            stringResource(R.string.spotify_library_subtitle),
            SPOTIFY_BROWSE_ID,
        ).takeIf { spotifyConnected.isNotBlank() }?.copy(logo = Res.drawable.spotify_logo),
    )
}

/**
 * The phone's "On device" shelf: the playlists and albums downloaded whole —
 * the same promise the folders above it make, here, now, without a network.
 * Nothing is truncated: the shelf is a row that scrolls, so "all of them"
 * costs nothing.
 */
@Composable
fun libraryDeviceItems(downloadedReleases: List<SavedCollection>): List<ShelfItem> {
    val downloadedPlaylist = stringResource(R.string.downloaded_playlist)
    return downloadedReleases.map { release ->
        ShelfItem(
            title = release.title,
            // The credit the release was downloaded with, because this is also
            // what the page it opens bills itself by — see `headerLines`, which
            // reads the kind and the owner back out of it. Saying "Downloaded
            // playlist" here instead would make that header read "Downloaded
            // playlist" over "PLAYLIST • 12 SONGS", and the shelf this card is on
            // already says where it lives.
            subtitle = release.subtitle.ifBlank { if (release.playlist) downloadedPlaylist else "" },
            thumbnailUrl = release.thumbnailUrl,
            videoId = null,
            browseId = Downloads.pageIdFor(release.id),
        )
    }
}

/**
 * The glyph a device folder is drawn with — its row on the Library page, and
 * the placeholder cover its own page opens on. Null for anything that isn't
 * one of the folders.
 */
fun deviceFolderIcon(browseId: String): ImageVector? = when (browseId) {
    "local:downloads" -> Icons.Rounded.Download
    "local:all" -> Icons.Rounded.Folder
    CACHE_FOLDER_BROWSE_ID -> Icons.Rounded.Storage
    com.music.bitchord.data.webdav.WebDavConfig.BROWSE_ID -> Icons.Rounded.Cloud
    com.music.bitchord.data.smb.SmbConfig.BROWSE_ID -> Icons.Rounded.Lan
    else -> null
}

/** The Library row that opens the connected Spotify account; handled by the app, not a browse page. */
const val SPOTIFY_BROWSE_ID = "app:spotify"

/** The Cached songs folder's page id — one of the `local:` device folders. */
const val CACHE_FOLDER_BROWSE_ID = "local:cache"

/**
 * The phone's way in to Replay: its row of headline cards, placeholders for
 * them while the history is read, and nothing at all while there is not yet
 * enough listening to deal them — Settings still opens Replay either way.
 */
@Composable
fun LibraryReplayEntry(
    cards: List<ReplayHeroCard>,
    loading: Boolean,
    holder: String,
    memberSince: String?,
    onOpenReplay: (ReplayStoryPage) -> Unit,
) {
    val context = LocalContext.current
    val prewarmedSummary by ListeningStats.summaryFlow.collectAsStateWithLifecycle()
    // Stale-while-revalidate: last-known cards render on the first
    // frame; the fresh summary replaces them silently. No blank
    // skeleton boxes for a returning listener.
    val snapshot by ListeningStats.snapshotFlow.collectAsStateWithLifecycle()
    val snapshotReady by ListeningStats.snapshotReady.collectAsStateWithLifecycle()
    val effectiveCards = remember(cards, prewarmedSummary, snapshot) {
        when {
            cards.isNotEmpty() -> cards
            prewarmedSummary != null && !prewarmedSummary!!.isEmpty ->
                prewarmedSummary!!.cards(context)
            else -> snapshot?.summary?.let { summary ->
                buildList {
                    add(
                        ReplayHeroCard(
                            label = context.getString(R.string.minutes_listened),
                            value = formatMinutes(summary.totalMs),
                            detail = context.replayCount(
                                summary.totalPlays, R.plurals.replay_play_count,
                            ),
                            artworkUrl = summary.topSong?.artworkUrl,
                            page = ReplayStoryPage.MINUTES,
                        ),
                    )
                    summary.topSong?.let {
                        add(
                            ReplayHeroCard(
                                label = context.getString(R.string.top_song),
                                value = it.title,
                                detail = listOfNotNull(
                                    it.subtitle,
                                    context.replayCount(it.plays, R.plurals.replay_play_count),
                                ).joinToString(" · "),
                                artworkUrl = it.artworkUrl,
                                page = ReplayStoryPage.SONGS,
                            ),
                        )
                    }
                    summary.topArtist?.let {
                        add(
                            ReplayHeroCard(
                                label = context.getString(R.string.top_artist),
                                value = it.title,
                                detail = "${formatListening(context, it.ms)} · " +
                                    context.replayCount(it.plays, R.plurals.replay_play_count),
                                artworkUrl = it.artworkUrl,
                                page = ReplayStoryPage.ARTISTS,
                            ),
                        )
                    }
                    summary.topAlbum?.let {
                        add(
                            ReplayHeroCard(
                                label = context.getString(R.string.top_album),
                                value = it.title,
                                detail = listOfNotNull(
                                    it.subtitle, formatListening(context, it.ms),
                                ).joinToString(" · "),
                                artworkUrl = it.artworkUrl,
                                page = ReplayStoryPage.ALBUMS,
                            ),
                        )
                    }
                }
            }.orEmpty()
        }
    }
    // Skeleton only while genuinely unknown: an explicitly empty
    // snapshot (new listener) renders nothing, with no flash.
    val knownEmpty = snapshotReady && snapshot?.summary == null &&
        prewarmedSummary?.isEmpty != false
    val effectiveLoading = loading && effectiveCards.isEmpty() && !knownEmpty

    if (effectiveLoading) {
        ReplayCardRowSkeleton()
    } else if (effectiveCards.isNotEmpty()) {
        ReplayCardRow(
            cards = effectiveCards,
            holder = holder,
            memberSince = memberSince,
            onCardClick = onOpenReplay,
            modifier = Modifier.padding(vertical = 6.dp),
            contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
        )
    }
}
