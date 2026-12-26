package com.music.bitchord.ui.components

import com.music.bitchord.R

import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.PlaylistRemove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbDownOffAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.ROW_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.webdav.WebDavUploads
import com.music.bitchord.download.DownloadState
import com.music.bitchord.download.Downloads
import com.music.bitchord.playback.SleepTimer
import com.music.bitchord.ui.components.thumbnailBorder
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.player.rememberEditedSong
import com.music.bitchord.ui.songArtistCredits
import com.music.bitchord.ui.theme.ArtworkPalette
import com.music.bitchord.ui.theme.rememberArtworkPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Long-press menu for a track, in the shape music apps normally use.
 *
 * The account actions lead — rating, playlists, library — because they are
 * what the menu is opened for; the queue and navigation rows below it were
 * always the fallback for "I meant to do something with this song".
 *
 * Everything that writes to the account is hidden outright when [signedIn] is
 * false rather than shown and refused. The same goes for a track that is
 * playing from a local file or a finished download (`song.localUri != null`):
 * rating, playlists, downloading it again and sharing all assume a YouTube
 * identity the file doesn't carry, so those rows drop out regardless of
 * [signedIn].
 *
 * [showSleepTimer] still arms the sleep-timer picker the player's moon opens
 * straight into, and [onShare] serves list rows; neither gets a row in the
 * player's own sheet any more, where both already live on the player itself
 * (action bar and header), so the sheet stays short enough to take in at once.
 *
 * [onDownload] is only the *start* of a download — cancelling one and deleting
 * a saved file are answered here, because neither needs anything the caller
 * has. Starting one might: below API 29 it needs a storage permission that only
 * an Activity can ask for.
 *
 * The sheet is painted in the track's own colours, the same way its album page
 * is — it is opened *from* that artwork, usually with it still on screen behind
 * the scrim, and a slab of flat grey in front of a coloured page reads as
 * something borrowed from another app. The host supplies no container colour
 * and no drag handle; both are drawn here, over the tint.
 */
@Composable
fun SongActionsSheet(
    song: Song,
    signedIn: Boolean,
    likeStatus: LikeStatus,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onStartRadio: () -> Unit,
    onDownload: () -> Unit,
    /**
     * Copies this track to the WebDAV server. Null hides the row — the caller
     * passes one only for a readable device file while a server is
     * configured. Uploading while another upload of the same track runs just
     * re-runs it; the conflict dialog keeps that idempotent.
     */
    onUploadToWebDav: (() -> Unit)? = null,
    onToggleLike: () -> Unit,
    onToggleDislike: () -> Unit,
    onAddToPlaylist: () -> Unit,
    /** Album browse id (null when unlinked) and album name (blank when unknown). */
    onOpenAlbum: (browseId: String?, albumName: String) -> Unit,
    /** One credited artist: channel id when stated, name always. */
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    modifier: Modifier = Modifier,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    showSleepTimer: Boolean = false,
    /** Opens on the timer's presets rather than the row list — see the player's moon. */
    startWithSleepTimer: Boolean = false,
    /**
     * Sends the playing track back to YouTube's own upload, and keeps it there.
     * Offered for any player item that has one behind it — a substituted copy
     * can be the wrong recording from the first second, not only after a
     * visible upgrade. See
     * [com.music.bitchord.playback.hasYouTubeOriginal].
     */
    onRollbackToOriginal: (() -> Unit)? = null,
    /**
     * The way back from a revert: available only for a player item the listener
     * has pinned to YouTube's own upload, where nothing will go looking for a
     * better copy again until they ask.
     * See [com.music.bitchord.playback.OriginalVersion].
     */
    onUpgradeQuality: (() -> Unit)? = null,
    /** Keeps the upgrade row visible but untappable while its lookup is running. */
    upgradeQualityInProgress: Boolean = false,
    onShare: (() -> Unit)? = null,
    /**
     * Copies what the app logged while starting this track. Null everywhere
     * except the player, where "this track" means something.
     */
    onCopyLog: (() -> Unit)? = null,
    /** Opens the timing control offered only by the main player's menu. */
    onLyricsOffset: (() -> Unit)? = null,
    /**
     * Opens the title / artist / album / cover editor. Offered only for a
     * track with a file behind it — see [isOffline] — because a streamed
     * catalogue row has no local identity to hang a private edit on.
     */
    onEditSong: (() -> Unit)? = null,
    /**
     * True while a lookup for this track's album/artist ids is still in
     * flight, so it isn't yet known whether "Open album" and "Open artist"
     * belong on this sheet at all. Only the player ever opens a sheet before
     * it knows; everywhere else this is simply false, and the two rows behave
     * as before — present when the id is there, absent when it never was.
     */
    resolvingLinks: Boolean = false,
    /**
     * Removes this track from the app's local music index (adding to excluded list)
     * without deleting the underlying file from device storage.
     */
    onRemoveFromApp: (() -> Unit)? = null,
    /**
     * Deletes the underlying file from device storage (with the system
     * consent dialog when another app owns the MediaStore row). Distinct
     * from [onRemoveFromApp], which only hides the track and keeps the
     * file. Null hides the row; the caller passes it only for a track with
     * a device file behind it.
     */
    onDeleteFromDevice: (() -> Unit)? = null,
    /**
     * Where the rows are drawn. [SongActionsPresentation.Sheet] is the tinted
     * bottom sheet with its own track header; [SongActionsPresentation.Menu]
     * is only the rows, compact and in the theme's own colours, for the
     * popup a held row lifts into — see [HeldContextMenu], which draws the
     * held row itself above them.
     */
    presentation: SongActionsPresentation = SongActionsPresentation.Sheet,
    /**
     * Player-only quick actions shown side by side at the top of the
     * sheet, under the track header. Null (every list/menu caller) hides
     * the row entirely.
     */
    onOpenPlayerInterface: (() -> Unit)? = null,
    onOpenSeekbarStyle: (() -> Unit)? = null,
) {
    var pickingSleepTimer by remember { mutableStateOf(startWithSleepTimer && showSleepTimer) }
    var confirmingDeleteFromDevice by remember(song.videoId, song.localUri) { mutableStateOf(false) }
    // The multi-artist picker inside the player's sheet. Keyed to the track so
    // a song change collapses it; dismissal drops the whole composition, so
    // reopening always starts collapsed too.
    var pickingArtist by remember(song.videoId, song.localUri) { mutableStateOf(false) }
    val menu = presentation == SongActionsPresentation.Menu
    // The player's 3-dot sheet is the one caller that passes the interface /
    // seekbar quick actions. Only that sheet gets the compact paired layout;
    // list sheets and the held-row popup keep their rows exactly as they were.
    val playerSheet = !menu && onOpenPlayerInterface != null && onOpenSeekbarStyle != null
    // Read from the thumbnail the row that opened this sheet was already
    // showing, not a larger copy of it: the tint is a blur and a handful of
    // swatches, neither of which a bigger image improves, and going back for
    // one is what had the sheet opening grey and colouring in afterwards.
    //
    // The popup stays neutral instead: it floats over a blurred page rather
    // than sitting on the sleeve's own ground, and an accent pitched against
    // that tint is not guaranteed to read against the theme's surface.
    val palette = if (menu) {
        neutralMenuPalette()
    } else {
        // The cover the row was showing, which is the listener's own one when
        // they have set it — the sheet has to open on the same colours.
        rememberArtworkPalette(rememberRemoteArtworkUrl(song), artPx = ROW_ART_PX)
    }
    val liked = likeStatus == LikeStatus.LIKE
    val disliked = likeStatus == LikeStatus.DISLIKE
    // A local file or a finished download has no YouTube identity behind it to
    // rate, save, queue into a playlist, fetch again, or share a link for.
    val isOffline = song.localUri != null

    // Read once here rather than inside the download row: the player's
    // sheet lays its header strip and bento rows out around whether a
    // download is merely offerable or already has a state to show, and
    // every part has to agree on the same state.
    val downloadState = rememberDownloadRowState(song)

    // The list-sheet and held-row-popup rows. The player's sheet has its
    // own tiered body (PlayerSheetBody) and never draws these.
    val rows: @Composable ColumnScope.() -> Unit = {
        // Leads the list whenever it's available: which recording is playing
        // is the one question that has to be answered before any of the rows
        // below mean anything — there is no point rating, queueing or
        // downloading the wrong version of a song.
        //
        // The two are never both present — one is offered for a track playing
        // a substituted copy, the other for a track held on YouTube's own —
        // and between them they are the whole of the choice, which is why they
        // sit in the same place under the same divider.
        if (onRollbackToOriginal != null || onUpgradeQuality != null) {
            (onRollbackToOriginal ?: onUpgradeQuality)?.let {
                ActionRow(
                    icon = if (onRollbackToOriginal != null) {
                        Icons.AutoMirrored.Rounded.Undo
                    } else {
                        Icons.Rounded.HighQuality
                    },
                    label = stringResource(
                        if (onRollbackToOriginal != null) {
                            R.string.revert_to_original
                        } else {
                            R.string.upgrade_quality
                        },
                    ),
                    accent = palette.accent,
                    enabled = onRollbackToOriginal != null || !upgradeQualityInProgress,
                    onClick = it,
                )
            }
            GroupSeparator(palette)
        }

        if (signedIn && !isOffline) {
            ActionRow(
                icon = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                label = if (liked) stringResource(R.string.remove_from_liked) else stringResource(R.string.like),
                tint = if (liked) palette.accent else null,
                accent = palette.accent,
                onClick = onToggleLike,
            )
            ActionRow(
                icon = if (disliked) Icons.Rounded.ThumbDown else Icons.Rounded.ThumbDownOffAlt,
                label = if (disliked) stringResource(R.string.undo_dislike) else stringResource(R.string.dislike),
                tint = if (disliked) palette.accent else null,
                accent = palette.accent,
                onClick = onToggleDislike,
            )
            ActionRow(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                label = stringResource(R.string.add_to_playlist),
                accent = palette.accent,
                onClick = onAddToPlaylist,
            )
            onRemoveFromPlaylist?.let {
                ActionRow(
                    icon = Icons.Rounded.PlaylistRemove,
                    label = stringResource(R.string.remove_from_playlist),
                    accent = palette.accent,
                    onClick = it,
                )
            }
            GroupSeparator(palette)
        }

        DownloadRow(song, palette, isOffline, onDownload, downloadState)
        WebDavUploadRow(song, palette, isOffline, onUploadToWebDav)
        // Only local and downloaded tracks: a streamed catalogue row's title
        // belongs to YouTube Music, and an override would have no file to
        // travel with when the song is played on another device.
        if (isOffline) {
            onEditSong?.let {
                ActionRow(
                    icon = Icons.Rounded.Edit,
                    label = stringResource(R.string.edit_song_info),
                    accent = palette.accent,
                    onClick = it,
                )
            }
            onRemoveFromApp?.let {
                ActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    label = "Remove from app",
                    accent = palette.accent,
                    onClick = it,
                )
            }
        }
        // Outside the isOffline block: a downloaded catalogue row can carry
        // no localUri yet still have a file to delete. The caller passes
        // the callback only when a device file exists.
        // Two-step, like BrowseActionsSheet's delete rows: the first tap
        // arms it, the second deletes the file itself.
        onDeleteFromDevice?.let { delete ->
            if (confirmingDeleteFromDevice) {
                ActionRow(
                    icon = Icons.Rounded.DeleteForever,
                    label = stringResource(
                        R.string.delete_download_confirmation, song.title,
                    ),
                    tint = MaterialTheme.colorScheme.error,
                    accent = palette.accent,
                    onClick = delete,
                )
            } else {
                ActionRow(
                    icon = Icons.Rounded.DeleteForever,
                    label = stringResource(R.string.delete_from_device),
                    accent = palette.accent,
                ) { confirmingDeleteFromDevice = true }
            }
        }
        ActionRow(
            icon = Icons.Rounded.Radio,
            label = stringResource(R.string.start_radio),
            accent = palette.accent,
            onClick = onStartRadio,
        )
        ActionRow(
            icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
            label = stringResource(R.string.play_next),
            accent = palette.accent,
            onClick = onPlayNext,
        )
        ActionRow(
            icon = Icons.AutoMirrored.Rounded.QueueMusic,
            label = stringResource(R.string.add_to_queue),
            accent = palette.accent,
            onClick = onAddToQueue,
        )
        // Navigation rows follow names, not ids: an unlinked album or
        // credit opens by name and resolves on its own page, so a local
        // file's tags offer the same rows a catalogue row does. Only a
        // track that names neither has nothing to open.
        val albumName = song.albumName?.takeIf { it.isNotBlank() }
        val credits = songArtistCredits(song)
        if (albumName != null || !song.albumId.isNullOrBlank()) {
            ActionRow(
                Icons.Rounded.Album,
                stringResource(R.string.open_album),
                value = albumName,
                accent = palette.accent,
            ) { onOpenAlbum(song.albumId, albumName.orEmpty()) }
        } else if (resolvingLinks) {
            LoadingActionRow(Icons.Rounded.Album, stringResource(R.string.open_album), palette)
        }
        if (credits.isNotEmpty()) {
            credits.forEach { credit ->
                ActionRow(
                    Icons.Rounded.Person,
                    stringResource(R.string.open_artist),
                    value = credit.name.takeIf { credits.size > 1 },
                    accent = palette.accent,
                ) { onOpenArtist(credit.browseId, credit.name) }
            }
        } else if (resolvingLinks) {
            LoadingActionRow(Icons.Rounded.Person, stringResource(R.string.open_artist), palette)
        }
        if (showSleepTimer) {
            ActionRow(
                icon = Icons.Rounded.Bedtime,
                label = stringResource(R.string.sleep_timer),
                value = sleepTimerStatus(),
                accent = palette.accent,
            ) { pickingSleepTimer = true }
        }
        // Deliberately outside the online-only block below. Local files
        // and completed downloads use the same player lyric clock
        // (including embedded synced lyrics), so they need this control
        // just as much as streamed songs do.
        onLyricsOffset?.let {
            ActionRow(
                icon = Icons.Rounded.Tune,
                label = stringResource(R.string.lyrics_offset),
                accent = palette.accent,
                onClick = it,
            )
        }
        // No Share row in the player's sheet — Share sits in the
        // player's own header. List sheets keep theirs.
        if (!isOffline) {
            onShare?.let {
                ActionRow(Icons.Rounded.Share, stringResource(R.string.share), accent = palette.accent, onClick = it)
            }
        }
        // Last, and only from the player: it is about the track playing
        // right now rather than about the song as a thing in a library,
        // and it is the one row here nobody reaches for by accident.
        onCopyLog?.let {
            ActionRow(Icons.Rounded.BugReport, stringResource(R.string.copy_log), accent = palette.accent, onClick = it)
        }
        // Extension menu entries and track-info cards, fail-soft:
        // nothing renders when no granted extension answers.
        TrackExtensionBlocks(song)
    }

    if (menu) {
        CompositionLocalProvider(LocalActionRowStyle provides ActionRowStyle.Menu) {
            Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = rows)
        }
        return
    }

    TintedSheet(
        palette = palette,
        imageUrl = rememberRemoteArtworkUrl(song),
        modifier = modifier,
        playerSheet = playerSheet,
    ) {
        if (pickingSleepTimer) {
            SleepTimerPicker(palette = palette, onBack = { pickingSleepTimer = false })
            return@TintedSheet
        }

        if (playerSheet && onOpenPlayerInterface != null && onOpenSeekbarStyle != null) {
            CompositionLocalProvider(LocalActionRowStyle provides ActionRowStyle.PlayerSheet) {
                PlayerSheetBody(
                    song = song,
                    palette = palette,
                    signedIn = signedIn,
                    isOffline = isOffline,
                    liked = liked,
                    disliked = disliked,
                    resolvingLinks = resolvingLinks,
                    downloadState = downloadState,
                    onOpenPlayerInterface = onOpenPlayerInterface,
                    onOpenSeekbarStyle = onOpenSeekbarStyle,
                    onToggleLike = onToggleLike,
                    onToggleDislike = onToggleDislike,
                    onRollbackToOriginal = onRollbackToOriginal,
                    onUpgradeQuality = onUpgradeQuality,
                    upgradeQualityInProgress = upgradeQualityInProgress,
                    onAddToPlaylist = onAddToPlaylist,
                    onRemoveFromPlaylist = onRemoveFromPlaylist,
                    onDownload = onDownload,
                    onUploadToWebDav = onUploadToWebDav,
                    onStartRadio = onStartRadio,
                    onEditSong = onEditSong,
                    onRemoveFromApp = onRemoveFromApp,
                    onDeleteFromDevice = onDeleteFromDevice,
                    confirmingDeleteFromDevice = confirmingDeleteFromDevice,
                    onConfirmDeleteFromDevice = { confirmingDeleteFromDevice = true },
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onOpenAlbum = onOpenAlbum,
                    onOpenArtist = onOpenArtist,
                    onLyricsOffset = onLyricsOffset,
                    onCopyLog = onCopyLog,
                    pickingArtist = pickingArtist,
                    onPickingArtistChange = { pickingArtist = it },
                )
                TrackExtensionBlocks(song)
            }
        } else {
            SheetTrackHeader(song, subtitleColor = palette.onBackgroundVariant)
            HorizontalDivider(thickness = 0.5.dp, color = palette.divider)
            rows()
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * One action in the player's sheet, as data rather than a drawn row, so
 * the tiered layout can place whichever actions are eligible. [tint]
 * carries state (a liked heart, an armed delete); [active] fills the
 * reaction capsule; [trailingIcon] is the
 * multi-artist chevron; [loading] swaps it for a spinner while the
 * player's link lookup is still deciding.
 */
private data class PlayerPillAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
    val tint: Color? = null,
    val active: Boolean = false,
    val enabled: Boolean = true,
    val loading: Boolean = false,
    val trailingIcon: ImageVector? = null,
)

/**
 * The player's sheet body, in three visual tiers under the style bar and
 * track header: a borderless reaction capsule (online only), one bento
 * card whose cells are separated by hairlines instead of each wearing
 * its own outlined pill, and a muted utility footer. Every action keeps
 * the eligibility and handler its old row had; a pair with one eligible
 * side spans the full bento row, and conditional extras (WebDAV, a plain
 * Download for a fully cached local file, Delete from device on a
 * streamed track whose download finished, a quality toggle or playlist
 * removal where the caller does not currently offer one) keep a
 * full-width bento row rather than disappearing.
 */
@Composable
private fun PlayerSheetBody(
    song: Song,
    palette: ArtworkPalette,
    signedIn: Boolean,
    isOffline: Boolean,
    liked: Boolean,
    disliked: Boolean,
    resolvingLinks: Boolean,
    downloadState: DownloadRowState,
    onOpenPlayerInterface: () -> Unit,
    onOpenSeekbarStyle: () -> Unit,
    onToggleLike: () -> Unit,
    onToggleDislike: () -> Unit,
    onRollbackToOriginal: (() -> Unit)?,
    onUpgradeQuality: (() -> Unit)?,
    upgradeQualityInProgress: Boolean,
    onAddToPlaylist: () -> Unit,
    onRemoveFromPlaylist: (() -> Unit)?,
    onDownload: () -> Unit,
    onUploadToWebDav: (() -> Unit)?,
    onStartRadio: () -> Unit,
    onEditSong: (() -> Unit)?,
    onRemoveFromApp: (() -> Unit)?,
    onDeleteFromDevice: (() -> Unit)?,
    confirmingDeleteFromDevice: Boolean,
    onConfirmDeleteFromDevice: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onOpenAlbum: (browseId: String?, albumName: String) -> Unit,
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    onLyricsOffset: (() -> Unit)?,
    onCopyLog: (() -> Unit)?,
    pickingArtist: Boolean,
    onPickingArtistChange: (Boolean) -> Unit,
) {
    // Each action exists only under the eligibility its old row had. The
    // rating labels stay the short Like / Dislike either way; the filled
    // glyph and tonal fill are the state. A local/downloaded track shows
    // neither — its Star lives on the player, never duplicated here.
    val likeAction = if (signedIn && !isOffline) {
        PlayerPillAction(
            icon = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            label = stringResource(R.string.like),
            tint = if (liked) palette.accent else Color.White,
            active = liked,
            onClick = onToggleLike,
        )
    } else {
        null
    }
    val dislikeAction = if (signedIn && !isOffline) {
        PlayerPillAction(
            icon = if (disliked) Icons.Rounded.ThumbDown else Icons.Rounded.ThumbDownOffAlt,
            label = stringResource(R.string.dislike),
            tint = if (disliked) palette.accent else Color.White,
            active = disliked,
            onClick = onToggleDislike,
        )
    } else {
        null
    }
    // Revert and Upgrade are never both present — one is offered for a
    // track playing a substituted copy, the other for a track held on
    // YouTube's own — so they share one slot in the row.
    val qualityAction = (onRollbackToOriginal ?: onUpgradeQuality)?.let { handler ->
        PlayerPillAction(
            icon = if (onRollbackToOriginal != null) {
                Icons.AutoMirrored.Rounded.Undo
            } else {
                Icons.Rounded.HighQuality
            },
            label = stringResource(
                if (onRollbackToOriginal != null) {
                    R.string.revert_to_original
                } else {
                    R.string.upgrade_quality
                },
            ),
            enabled = onRollbackToOriginal != null || !upgradeQualityInProgress,
            onClick = handler,
        )
    }
    val addToPlaylistAction = if (signedIn && !isOffline) {
        PlayerPillAction(
            icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
            label = stringResource(R.string.add_to_playlist),
            onClick = onAddToPlaylist,
        )
    } else {
        null
    }
    val removeFromPlaylistAction = onRemoveFromPlaylist?.let { handler ->
        PlayerPillAction(
            icon = Icons.Rounded.PlaylistRemove,
            label = stringResource(R.string.remove_from_playlist),
            onClick = handler,
        )
    }
    val editSongAction = if (isOffline) {
        onEditSong?.let { handler ->
            PlayerPillAction(
                icon = Icons.Rounded.Edit,
                label = stringResource(R.string.edit_song_info),
                onClick = handler,
            )
        }
    } else {
        null
    }
    val removeFromAppAction = if (isOffline) {
        onRemoveFromApp?.let { handler ->
            PlayerPillAction(
                icon = Icons.Rounded.DeleteOutline,
                label = "Remove from app",
                onClick = handler,
            )
        }
    } else {
        null
    }
    // Two-step, exactly as the row it replaces: the first tap arms it,
    // the second deletes the file itself. Armed, it takes a full-width
    // bento row — the confirmation names the track and has to stay
    // readable, which half a row cannot promise. Unarmed it carries a
    // muted coral tint so the destructive side reads at a glance.
    val deleteFromDeviceAction = onDeleteFromDevice?.let { delete ->
        if (confirmingDeleteFromDevice) {
            PlayerPillAction(
                icon = Icons.Rounded.DeleteForever,
                label = stringResource(
                    R.string.delete_download_confirmation, song.title,
                ),
                tint = MaterialTheme.colorScheme.error,
                onClick = delete,
            )
        } else {
            PlayerPillAction(
                icon = Icons.Rounded.DeleteForever,
                label = stringResource(R.string.delete_from_device),
                tint = Color(0xFFFF8A7A),
                onClick = onConfirmDeleteFromDevice,
            )
        }
    }
    val hasDownloadStatus =
        downloadState.activeState != null || downloadState.savedFile != null
    // The plain Download cell is offered exactly where the old row was:
    // any streamed track, and a local one only when the cache already
    // holds the whole song to save from. A download with a state shows
    // the slim strip under the header instead.
    val downloadAction = if (
        !hasDownloadStatus &&
        (!isOffline || com.music.bitchord.playback.AudioCache.isSongFullyCached(song.videoId))
    ) {
        PlayerPillAction(
            icon = Icons.Rounded.Download,
            label = stringResource(R.string.download),
            onClick = onDownload,
        )
    } else {
        null
    }
    val startRadioAction = PlayerPillAction(
        icon = Icons.Rounded.Radio,
        label = stringResource(R.string.start_radio),
        onClick = onStartRadio,
    )
    val playNextAction = PlayerPillAction(
        icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
        label = stringResource(R.string.play_next),
        onClick = onPlayNext,
    )
    val addToQueueAction = PlayerPillAction(
        icon = Icons.AutoMirrored.Rounded.QueueMusic,
        label = stringResource(R.string.add_to_queue),
        onClick = onAddToQueue,
    )
    // Navigation follows names, not ids: an unlinked album or credit
    // opens by name and resolves on its own page. Album sits disabled
    // when the track names none; Artist does the same for a lone credit,
    // and for several it carries the count and a chevron and unfolds the
    // drawer inside the bento card. While the link lookup is running, a
    // side with nothing yet shows a spinner instead of reading decided.
    val albumName = song.albumName?.takeIf { it.isNotBlank() }
    val credits = songArtistCredits(song)
    val hasAlbum = albumName != null || !song.albumId.isNullOrBlank()
    val albumAction = PlayerPillAction(
        icon = Icons.Rounded.Album,
        label = stringResource(R.string.album)
            .replaceFirstChar { it.titlecase(Locale.ROOT) },
        enabled = hasAlbum,
        loading = !hasAlbum && resolvingLinks,
        onClick = { onOpenAlbum(song.albumId, albumName.orEmpty()) },
    )
    val artistAction = PlayerPillAction(
        icon = Icons.Rounded.Person,
        label = stringResource(R.string.artist)
            .replaceFirstChar { it.titlecase(Locale.ROOT) } +
            if (credits.size > 1) " (${credits.size})" else "",
        enabled = credits.isNotEmpty(),
        loading = credits.isEmpty() && resolvingLinks,
        trailingIcon = if (credits.size > 1) {
            if (pickingArtist) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore
        } else {
            null
        },
        onClick = {
            if (credits.size == 1) {
                onOpenArtist(credits[0].browseId, credits[0].name)
            } else if (credits.size > 1) {
                onPickingArtistChange(!pickingArtist)
            }
        },
    )

    val bentoEntries = mutableListOf<PlayerBentoEntry>()
    fun pair(first: PlayerPillAction?, second: PlayerPillAction?) {
        if (first != null || second != null) {
            bentoEntries += PlayerBentoEntry.Pair(first, second)
        }
    }
    if (isOffline) {
        pair(editSongAction, startRadioAction)
        pair(qualityAction, null)
        pair(downloadAction, null)
        if (onUploadToWebDav != null && WebDavUploads.isUploadable(song)) {
            bentoEntries += PlayerBentoEntry.WebDav
        }
        pair(removeFromPlaylistAction, null)
        if (confirmingDeleteFromDevice) {
            pair(removeFromAppAction, null)
            pair(deleteFromDeviceAction, null)
        } else {
            pair(removeFromAppAction, deleteFromDeviceAction)
        }
    } else {
        pair(qualityAction, addToPlaylistAction)
        pair(removeFromPlaylistAction, null)
        // Downloaded or mid-download: the strip under the header carries
        // the state, and Start radio spans the row on its own.
        pair(downloadAction, startRadioAction)
        pair(deleteFromDeviceAction, null)
    }
    pair(playNextAction, addToQueueAction)
    pair(albumAction, artistAction)
    if (pickingArtist && credits.size > 1) {
        bentoEntries += PlayerBentoEntry.ArtistDrawer
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 12.dp),
    ) {
        Spacer(Modifier.height(2.dp))
        PlayerStyleBar(palette, onOpenPlayerInterface, onOpenSeekbarStyle)
        SheetTrackHeader(
            song,
            subtitleColor = palette.onBackgroundVariant,
            artSize = 46.dp,
            artCornerRadius = 12.dp,
            horizontalPadding = 16.dp,
            verticalPadding = 8.dp,
            boldTitle = true,
        )
        PlayerDownloadStatusStrip(song, palette, downloadState, onDownload)
        if (likeAction != null && dislikeAction != null) {
            Spacer(Modifier.height(8.dp))
            PlayerReactionBar(likeAction, dislikeAction, palette.accent)
        }
        Spacer(Modifier.height(10.dp))
        PlayerBentoCard(
            entries = bentoEntries,
            song = song,
            palette = palette,
            onUploadToWebDav = onUploadToWebDav,
            credits = credits,
            onPickArtist = { credit ->
                // Collapse first, then hand over: the caller's handler
                // closes the sheet and navigates.
                onPickingArtistChange(false)
                onOpenArtist(credit.browseId, credit.name)
            },
        )
        val lyricsAction = onLyricsOffset?.let { handler ->
            PlayerPillAction(
                icon = Icons.Rounded.Tune,
                label = stringResource(R.string.lyrics_offset),
                onClick = handler,
            )
        }
        val copyLogAction = onCopyLog?.let { handler ->
            PlayerPillAction(
                icon = Icons.Rounded.BugReport,
                label = stringResource(R.string.copy_log),
                onClick = handler,
            )
        }
        if (lyricsAction != null || copyLogAction != null) {
            Spacer(Modifier.height(6.dp))
            PlayerUtilityFooter(lyricsAction, copyLogAction, palette.accent)
        }
    }
}

/** One row of the bento card: an action pair, the WebDAV cell, or the artist drawer. */
private sealed interface PlayerBentoEntry {
    data class Pair(
        val first: PlayerPillAction?,
        val second: PlayerPillAction?,
    ) : PlayerBentoEntry

    data object WebDav : PlayerBentoEntry
    data object ArtistDrawer : PlayerBentoEntry
}

/**
 * The style controls as one segmented bar at the very top of the sheet,
 * above the track header: a single tonal container split by a hairline,
 * rather than two outlined pills.
 */
@Composable
private fun PlayerStyleBar(
    palette: ArtworkPalette,
    onOpenPlayerInterface: () -> Unit,
    onOpenSeekbarStyle: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(40.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(0.5.dp, Color.White.copy(alpha = 0.10f), shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerSegmentCell(
            icon = Icons.Rounded.Palette,
            label = stringResource(R.string.player_interface),
            accent = palette.accent,
            onClick = onOpenPlayerInterface,
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier
                .width(0.5.dp)
                .height(22.dp)
                .background(Color.White.copy(alpha = 0.10f)),
        )
        PlayerSegmentCell(
            icon = Icons.Rounded.GraphicEq,
            label = stringResource(R.string.seekbar_style),
            accent = palette.accent,
            onClick = onOpenSeekbarStyle,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PlayerSegmentCell(
    icon: ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White.copy(alpha = 0.94f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/**
 * Tier 1: Like | Dislike as a borderless tonal split capsule. The active
 * side gets an accent-tinted fill and the filled glyph; neither side
 * wears an outline.
 */
@Composable
private fun PlayerReactionBar(
    likeAction: PlayerPillAction,
    dislikeAction: PlayerPillAction,
    accent: Color,
) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(44.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.06f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerReactionCell(likeAction, accent, Modifier.weight(1f))
        Box(
            Modifier
                .width(0.5.dp)
                .height(24.dp)
                .background(Color.White.copy(alpha = 0.09f)),
        )
        PlayerReactionCell(dislikeAction, accent, Modifier.weight(1f))
    }
}

@Composable
private fun PlayerReactionCell(
    action: PlayerPillAction,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(if (action.active) accent.copy(alpha = 0.20f) else Color.Transparent)
            .clickable(onClick = action.onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = null,
            tint = if (action.active) accent else Color.White.copy(alpha = 0.88f),
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = action.label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White.copy(alpha = if (action.active) 1f else 0.92f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/**
 * Tier 2: the main actions in one rounded card, cells separated by
 * hairlines. The card animates its size anchored at the bottom, so the
 * artist drawer growing inside it pushes the sheet's top edge upward
 * instead of shoving the footer toward the gesture bar.
 */
@Composable
private fun PlayerBentoCard(
    entries: List<PlayerBentoEntry>,
    song: Song,
    palette: ArtworkPalette,
    onUploadToWebDav: (() -> Unit)?,
    credits: List<ArtistRef>,
    onPickArtist: (ArtistRef) -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                alignment = Alignment.BottomCenter,
            )
            .clip(shape)
            .background(Color.White.copy(alpha = 0.055f))
            .border(0.5.dp, Color.White.copy(alpha = 0.09f), shape),
    ) {
        entries.forEachIndexed { index, entry ->
            if (index > 0) {
                HorizontalDivider(thickness = 0.5.dp, color = Color.White.copy(alpha = 0.09f))
            }
            when (entry) {
                is PlayerBentoEntry.Pair ->
                    PlayerBentoRow(entry.first, entry.second, palette.accent)
                PlayerBentoEntry.WebDav ->
                    PlayerWebDavBentoRow(song, palette, onUploadToWebDav)
                PlayerBentoEntry.ArtistDrawer ->
                    PlayerArtistDrawer(credits, palette.accent, onPickArtist)
            }
        }
    }
}

/** One bento row: two equal cells split by a hairline, or one spanning cell. */
@Composable
private fun PlayerBentoRow(
    first: PlayerPillAction?,
    second: PlayerPillAction?,
    accent: Color,
) {
    val single = if (first == null || second == null) first ?: second else null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (single != null) {
            PlayerBentoCell(single, accent, Modifier.weight(1f))
        } else if (first != null && second != null) {
            PlayerBentoCell(first, accent, Modifier.weight(1f))
            Box(
                Modifier
                    .width(0.5.dp)
                    .height(28.dp)
                    .background(Color.White.copy(alpha = 0.09f)),
            )
            PlayerBentoCell(second, accent, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PlayerBentoCell(
    action: PlayerPillAction,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val alpha = if (action.enabled || action.loading) 1f else 0.45f
    Row(
        modifier = modifier
            .clickable(enabled = action.enabled, onClick = action.onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = null,
            tint = (action.tint ?: accent).copy(alpha = alpha),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = action.label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
            color = (action.tint ?: Color.White).copy(alpha = 0.92f * alpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (action.loading) {
            Spacer(Modifier.width(6.dp))
            CircularProgressIndicator(
                color = accent,
                strokeWidth = 2.dp,
                modifier = Modifier.size(14.dp),
            )
        } else if (action.trailingIcon != null) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = action.trailingIcon,
                contentDescription = null,
                tint = accent.copy(alpha = alpha),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * The multi-artist drawer inside the bento card: two compact chips per
 * row, so four artists take two short rows instead of four tall ones.
 * Very long names or a tiny screen fall back to one column.
 */
@Composable
private fun PlayerArtistDrawer(
    credits: List<ArtistRef>,
    accent: Color,
    onPickArtist: (ArtistRef) -> Unit,
) {
    val singleColumn = LocalConfiguration.current.screenWidthDp < 340 ||
        credits.any { it.name.length > 30 }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        credits.chunked(if (singleColumn) 1 else 2).forEach { rowCredits ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rowCredits.forEach { credit ->
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .clickable { onPickArtist(credit) }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = credit.name,
                            style = MaterialTheme.typography.labelLarge
                                .copy(fontWeight = FontWeight.Medium),
                            color = Color.White.copy(alpha = 0.92f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!singleColumn && rowCredits.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Tier 3: Lyrics offset | Copy log as a quiet ghost footer — borderless,
 * muted, split by a small dot — so it never competes with the actions
 * above it.
 */
@Composable
private fun PlayerUtilityFooter(
    first: PlayerPillAction?,
    second: PlayerPillAction?,
    accent: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (first != null) {
            PlayerUtilityCell(first, accent, Modifier.weight(1f))
        }
        if (first != null && second != null) {
            Box(
                Modifier
                    .size(3.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.25f)),
            )
        }
        if (second != null) {
            PlayerUtilityCell(second, accent, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PlayerUtilityCell(
    action: PlayerPillAction,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = action.onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = null,
            tint = accent.copy(alpha = 0.75f),
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = action.label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            color = Color.White.copy(alpha = 0.66f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/**
 * The slim download-state strip tucked under the track header: saved
 * (with its Delete text action), queued, running, or failed. The plain
 * Download action itself is a bento cell; this strip only reports a
 * state that already exists, in 36dp instead of a full row.
 */
@Composable
private fun PlayerDownloadStatusStrip(
    song: Song,
    palette: ArtworkPalette,
    downloadState: DownloadRowState,
    onDownload: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    when (val state = downloadState.activeState) {
        is DownloadState.Queued -> PlayerStatusStrip(
            icon = Icons.Rounded.Downloading,
            label = stringResource(R.string.queued),
            trailing = stringResource(R.string.cancel),
            tint = palette.accent,
            onClick = { Downloads.cancel(song.videoId) },
        )
        is DownloadState.Running -> PlayerStatusStrip(
            icon = Icons.Rounded.Downloading,
            label = stringResource(R.string.download_notification_title),
            // Indeterminate until the first response names a length; a
            // stuck "0%" reads as broken where Cancel reads as working.
            trailing = if (state.fraction > 0f) {
                "${(state.fraction * 100).toInt()}%"
            } else {
                stringResource(R.string.cancel)
            },
            tint = palette.accent,
            onClick = { Downloads.cancel(song.videoId) },
        )
        is DownloadState.Failed -> PlayerStatusStrip(
            icon = Icons.Rounded.ErrorOutline,
            label = if (state.failedFormatIds.isNotEmpty()) {
                "Download failed • Tap to try another format"
            } else {
                state.reason
            },
            trailing = stringResource(R.string.retry),
            // Not the artwork's colour: a failure has to stay legible as
            // a failure whatever the sleeve happens to be tinted.
            tint = MaterialTheme.colorScheme.error,
            onClick = onDownload,
        )
        null -> if (downloadState.savedFile != null) {
            PlayerStatusStrip(
                icon = Icons.Rounded.DownloadDone,
                label = stringResource(R.string.saved_to_downloads),
                trailing = stringResource(R.string.delete),
                tint = palette.accent,
                // Only the Delete text deletes; tapping the strip itself
                // does nothing, unlike the old full-width row.
                rowClickable = false,
                onClick = { scope.launch { Downloads.delete(context, song.videoId) } },
            )
        }
    }
}

@Composable
private fun PlayerStatusStrip(
    icon: ImageVector,
    label: String,
    trailing: String,
    tint: Color,
    rowClickable: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .then(if (rowClickable) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
            color = Color.White.copy(alpha = 0.88f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = trailing,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
            maxLines = 1,
            modifier = if (rowClickable) {
                Modifier
            } else {
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onClick)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            },
        )
    }
}

/** The WebDAV upload as a full-width bento row, state included. */
@Composable
private fun PlayerWebDavBentoRow(
    song: Song,
    palette: ArtworkPalette,
    onUpload: (() -> Unit)?,
) {
    onUpload ?: return
    val active by WebDavUploads.active.collectAsStateWithLifecycle()
    val action = when (val state = active[song.videoId]) {
        is WebDavUploads.TrackState.Running -> PlayerPillAction(
            icon = Icons.Rounded.FileUpload,
            label = stringResource(R.string.upload_to_webdav) +
                " · ${(state.fraction * 100).toInt()}%",
            // In flight already; there is no cancel, so the cell only reports.
            onClick = {},
        )
        is WebDavUploads.TrackState.Failed -> PlayerPillAction(
            icon = Icons.Rounded.FileUpload,
            label = state.reason,
            tint = MaterialTheme.colorScheme.error,
            onClick = onUpload,
        )
        else -> PlayerPillAction(
            icon = Icons.Rounded.FileUpload,
            label = stringResource(R.string.upload_to_webdav),
            onClick = onUpload,
        )
    }
    PlayerBentoRow(action, null, palette.accent)
}

/** How [SongActionsSheet] is being presented. */
enum class SongActionsPresentation { Sheet, Menu }

/** Row density and layout, set by whichever surface the rows are drawn on. */
internal enum class ActionRowStyle { Sheet, Menu, PlayerSheet }

internal val LocalActionRowStyle = staticCompositionLocalOf { ActionRowStyle.Sheet }

/**
 * The popup's colours: the theme's own, so the menu reads the same in light and
 * dark whatever the artwork is. Shaped as an [ArtworkPalette] so every row below
 * takes it exactly as it takes a sleeve's.
 */
@Composable
private fun neutralMenuPalette(): ArtworkPalette {
    val scheme = MaterialTheme.colorScheme
    return remember(scheme) {
        ArtworkPalette(
            background = scheme.surfaceContainerHigh,
            wash = scheme.surfaceContainerHigh,
            elevated = scheme.surfaceContainerHighest,
            accent = scheme.primary,
            onBackground = scheme.onSurface,
            onBackgroundVariant = scheme.onSurfaceVariant,
            divider = scheme.onSurface.copy(alpha = 0.08f),
        )
    }
}

/**
 * The break between groups of rows: a hairline on the sheet, and on the popup
 * the thicker band iOS-style context menus use — a hairline between rows that
 * are only 44dp apart reads as a row border rather than as a new group.
 */
@Composable
private fun GroupSeparator(palette: ArtworkPalette) {
    if (LocalActionRowStyle.current == ActionRowStyle.Menu) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .background(palette.divider),
        )
    } else {
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
            thickness = 0.5.dp,
            color = palette.divider,
        )
    }
}

/**
 * A bottom sheet wearing the artwork's colours: the tint and its blurred wash
 * behind, the rounded top corners and the drag handle drawn over it.
 *
 * The corners and the handle are this composable's job rather than
 * `ModalBottomSheet`'s because the host has to pass a transparent container for
 * the wash to be visible at all — and a transparent container has nothing left
 * to clip or to hang a handle on.
 *
 * The row list is capped to a fraction of the screen and scrolls internally.
 * Left unbounded, a track with every optional row present — playlist removal,
 * revert, share, the log — runs past the bottom of the screen with no way to
 * reach what's cut off: a plain Column neither scrolls nor shrinks, so the
 * sheet just grows past the window and sits there stuck at full height.
 *
 * The player's sheet ([playerSheet]) is the opaque variant: a deep
 * charcoal surface harmonised with the artwork tone at 95%+ opacity, so
 * the Now Playing text behind it never ghosts through, capped at 88% of
 * the screen with scrolling only as a small-screen fallback, and its
 * content size animates anchored at the bottom — when the artist drawer
 * expands, the top edge grows upward and the footer stays pinned above
 * the navigation bar. The host opens it skip-partially-expanded, so it
 * never starts half-open with its bottom row below the fold.
 */
@Composable
private fun TintedSheet(
    palette: ArtworkPalette,
    imageUrl: String?,
    modifier: Modifier = Modifier,
    playerSheet: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val maxHeight = LocalConfiguration.current.screenHeightDp.dp *
        if (playerSheet) 0.88f else 0.85f
    val glassBorder = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = 0.25f),
            Color.White.copy(alpha = 0.08f),
            Color.Transparent,
        )
    )
    Box(
        modifier
            .fillMaxWidth()
            .clip(SHEET_SHAPE)
            .border(width = 1.dp, brush = glassBorder, shape = SHEET_SHAPE)
            .background(
                if (playerSheet) {
                    Brush.verticalGradient(
                        listOf(
                            lerp(palette.background, Color.Black, 0.30f)
                                .copy(alpha = 0.95f),
                            Color(0xFF0A0A0E).copy(alpha = 0.97f),
                        ),
                    )
                } else {
                    Brush.verticalGradient(
                        listOf(
                            Color.Black.copy(alpha = 0.50f),
                            Color.Black.copy(alpha = 0.50f),
                        ),
                    )
                },
            ),
    ) {
        ArtworkBackdrop(
            palette = palette,
            imageUrl = imageUrl,
            modifier = Modifier.matchParentSize()
                .graphicsLayer { alpha = if (playerSheet) 0.16f else 0.35f },
            // A sheet is a fraction of the height of a page, so the wash has
            // to resolve over a much shorter run to read the same way.
            washFraction = 0.75f,
            artPx = ROW_ART_PX,
        )
        // Specular glass highlight across the top edge
        Box(
            Modifier
                .fillMaxWidth()
                .height(90.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = if (playerSheet) 0.07f else 0.15f),
                            Color.White.copy(alpha = if (playerSheet) 0.02f else 0.04f),
                            Color.Transparent,
                        )
                    )
                )
        )
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .then(
                    if (playerSheet) {
                        Modifier.animateContentSize(
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            alignment = Alignment.BottomCenter,
                        )
                    } else {
                        Modifier
                    },
                ),
        ) {
            // Drawn rather than taken from BottomSheetDefaults, whose handle
            // carries 22dp of padding on each side — half a row's worth of
            // nothing between the grip and the track it is about. Kept outside
            // the scrolling rows below so it stays put as a grab target rather
            // than travelling with the list.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        top = if (playerSheet) 8.dp else 10.dp,
                        bottom = if (playerSheet) 8.dp else 6.dp,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 38.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.45f)),
                )
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                content = content,
            )
        }
    }
}

private val SHEET_SHAPE = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

/** What [DownloadRow] and the player's sheet both read. */
private data class DownloadRowState(
    val activeState: DownloadState?,
    val savedFile: Uri?,
)

/**
 * The download state for [song], read straight from [Downloads]: it
 * changes while the sheet is open, and threading a flow through the
 * sheet's signature would buy nothing over reading it where it's drawn —
 * the same arrangement the sleep timer row already uses. Read once in
 * the sheet body so the player's layout and the row itself cannot
 * disagree about whether a status strip or a plain Download belongs.
 */
@Composable
private fun rememberDownloadRowState(song: Song): DownloadRowState {
    val context = LocalContext.current
    val active by Downloads.active.collectAsStateWithLifecycle()
    val saved by Downloads.saved.collectAsStateWithLifecycle()

    // The record is a claim about a folder the user manages themselves, so it
    // is checked against the disk rather than trusted — re-checked whenever the
    // record for this track changes, which is what makes the row settle onto
    // "Saved" the moment a download finishes.
    //
    // Seeded with the record rather than with null so that moment isn't a
    // flicker: a finished download clears the running state and writes the
    // record in the same breath, and starting pessimistic would show "Download"
    // again for as long as the check off the main thread takes.
    val recorded = saved[song.videoId]
    val file by produceState(recorded?.let(Uri::parse), song.videoId, recorded) {
        value = Downloads.savedUri(context, song.videoId)
    }

    // A failure is worth stating once. Leaving it set would have the row still
    // reporting last week's dead connection the next time the sheet is opened.
    DisposableEffect(song.videoId) {
        onDispose { Downloads.dismissFailure(song.videoId) }
    }

    return DownloadRowState(activeState = active[song.videoId], savedFile = file)
}

/**
 * One row carrying the whole life of a download: start it, watch it, cancel it,
 * and delete what it produced.
 *
 * A row rather than a screen because that is the size of the decision. The
 * files land in the device's own Music folder, which already has a manager
 * — the Files app — and building a second one inside this app would be
 * duplicating it in a worse place. What this app uniquely knows is which *song*
 * a file belongs to, and that is exactly what this row says.
 *
 * In the player's sheet this row is only the status strip — queued,
 * running, failed, saved — because a plain Download there is a pill
 * paired with Start radio instead; everywhere else it is the whole row,
 * plain Download included.
 */
@Composable
private fun DownloadRow(
    song: Song,
    palette: ArtworkPalette,
    isOffline: Boolean,
    onDownload: () -> Unit,
    downloadState: DownloadRowState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    when (val state = downloadState.activeState) {
        is DownloadState.Queued -> ActionRow(
            icon = Icons.Rounded.Downloading,
            label = stringResource(R.string.queued),
            value = stringResource(R.string.cancel),
            accent = palette.accent,
        ) { Downloads.cancel(song.videoId) }

        is DownloadState.Running -> ActionRow(
            icon = Icons.Rounded.Downloading,
            label = stringResource(R.string.download_notification_title),
            // Indeterminate until the first response names a length; a
            // stuck "0%" reads as broken where a bare label reads as starting.
            value = if (state.fraction > 0f) "${(state.fraction * 100).toInt()}%" else null,
            tint = palette.accent,
            accent = palette.accent,
        ) { Downloads.cancel(song.videoId) }

        is DownloadState.Failed -> ActionRow(
            icon = Icons.Rounded.ErrorOutline,
            label = if (state.failedFormatIds.isNotEmpty()) {
                "Download failed • Tap to try another format"
            } else {
                state.reason
            },
            value = stringResource(R.string.retry),
            // Not the artwork's colour: a failure has to stay legible as a
            // failure whatever the sleeve happens to be tinted.
            tint = MaterialTheme.colorScheme.error,
            accent = MaterialTheme.colorScheme.error,
            onClick = onDownload,
        )

        null -> if (downloadState.savedFile != null) {
            ActionRow(
                icon = Icons.Rounded.DownloadDone,
                label = stringResource(R.string.saved_to_downloads),
                value = stringResource(R.string.delete),
                tint = palette.accent,
                accent = palette.accent,
            ) { scope.launch { Downloads.delete(context, song.videoId) } }
        } else if (!isOffline || com.music.bitchord.playback.AudioCache.isSongFullyCached(song.videoId)) {
            ActionRow(
                icon = Icons.Rounded.Download,
                label = stringResource(R.string.download),
                accent = palette.accent,
                onClick = onDownload,
            )
        }
    }
}

/**
 * Sends a device file to the WebDAV server. Sits beside the download row
 * because it is the same idea in the other direction — and like that row it
 * reads its state where it is drawn rather than threading it through the
 * sheet's signature.
 *
 * Shown only for readable local files. A track already on the server, or a
 * stream with no bytes on this device, has nothing to send up.
 */
@Composable
private fun WebDavUploadRow(
    song: Song,
    palette: ArtworkPalette,
    isOffline: Boolean,
    onUpload: (() -> Unit)?,
) {
    onUpload ?: return
    if (!isOffline || !WebDavUploads.isUploadable(song)) return
    val active by WebDavUploads.active.collectAsStateWithLifecycle()
    when (val state = active[song.videoId]) {
        is WebDavUploads.TrackState.Running -> ActionRow(
            icon = Icons.Rounded.FileUpload,
            label = stringResource(R.string.upload_to_webdav),
            value = "${(state.fraction * 100).toInt()}%",
            tint = palette.accent,
            accent = palette.accent,
            // In flight already; there is no cancel, so the row only reports.
            onClick = {},
        )
        is WebDavUploads.TrackState.Failed -> ActionRow(
            icon = Icons.Rounded.FileUpload,
            label = state.reason,
            value = stringResource(R.string.try_again),
            tint = MaterialTheme.colorScheme.error,
            accent = MaterialTheme.colorScheme.error,
            onClick = onUpload,
        )
        else -> ActionRow(
            icon = Icons.Rounded.FileUpload,
            label = stringResource(R.string.upload_to_webdav),
            accent = palette.accent,
            onClick = onUpload,
        )
    }
}

/** End of track or a duration, plus a way out once one is running. */
@Composable
private fun SleepTimerPicker(palette: ArtworkPalette, onBack: () -> Unit) {
    val chosen by SleepTimer.minutes.collectAsStateWithLifecycle()
    val afterTrack by SleepTimer.afterTrack.collectAsStateWithLifecycle()
    val countdown = sleepTimerCountdown()
    val isCustom = chosen != null && chosen !in SleepTimer.PRESETS
    var showCustomInput by remember { mutableStateOf(isCustom) }
    var customMinutesText by remember { mutableStateOf(if (isCustom) chosen.toString() else "20") }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 22.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.sleep_timer),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = when {
                        countdown != null -> stringResource(R.string.pause_countdown, countdown)
                        afterTrack -> stringResource(R.string.pause_after_song)
                        else -> stringResource(R.string.pause_after_a_while)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = palette.divider)

        // Finishing the song is the one people reach for at the end of a
        // listen, so it leads rather than sitting under the durations.
        SleepOption(
            label = stringResource(R.string.after_this_song),
            selected = afterTrack,
            accent = palette.accent,
        ) {
            showCustomInput = false
            SleepTimer.startAfterTrack()
            onBack()
        }
        SleepTimer.PRESETS.forEach { minutes ->
            SleepOption(
                label = if (minutes == 60) {
                    stringResource(R.string.one_hour)
                } else {
                    pluralStringResource(R.plurals.minute_count, minutes, minutes)
                },
                selected = minutes == chosen,
                accent = palette.accent,
            ) {
                showCustomInput = false
                SleepTimer.start(minutes)
                onBack()
            }
        }

        // Custom duration option
        SleepOption(
            label = if (isCustom) "Custom ($chosen min)" else "Custom...",
            selected = isCustom,
            accent = palette.accent,
        ) {
            showCustomInput = !showCustomInput
        }

        if (showCustomInput) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 8.dp)
                    .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(16.dp))
                    .padding(16.dp),
            ) {
                Text(
                    text = "Custom Sleep Duration",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(10.dp))
                // Quick chips
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(10, 20, 30, 90, 120).forEach { presetMin ->
                        val isSelected = customMinutesText == presetMin.toString()
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (isSelected) palette.accent.copy(alpha = 0.25f)
                                    else Color.White.copy(alpha = 0.08f)
                                )
                                .border(
                                    0.5.dp,
                                    if (isSelected) palette.accent else Color.White.copy(alpha = 0.15f),
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable { customMinutesText = presetMin.toString() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "${presetMin}m",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSelected) palette.accent else MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = customMinutesText,
                        onValueChange = { input ->
                            val digits = input.filter { it.isDigit() }.take(4)
                            customMinutesText = digits
                        },
                        modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        label = { Text("Minutes") },
                        shape = RoundedCornerShape(12.dp),
                    )
                    Button(
                        onClick = {
                            val mins = customMinutesText.toIntOrNull()
                            if (mins != null && mins > 0) {
                                SleepTimer.start(mins)
                                onBack()
                            }
                        },
                        enabled = (customMinutesText.toIntOrNull() ?: 0) > 0,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Set Timer")
                    }
                }
            }
        }

        if (chosen != null || afterTrack) {
            ActionRow(Icons.Rounded.Close, stringResource(R.string.turn_off_timer), accent = palette.accent) {
                SleepTimer.cancel()
                onBack()
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SleepOption(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val textShadow = Shadow(
        color = Color.Black.copy(alpha = 0.85f),
        offset = Offset(0f, 2f),
        blurRadius = 4f,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(shadow = textShadow),
            color = Color.White,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = stringResource(R.string.running),
                tint = accent,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** What the sleep timer row shows on the right, or null when none is armed. */
@Composable
private fun sleepTimerStatus(): String? {
    val afterTrack by SleepTimer.afterTrack.collectAsStateWithLifecycle()
    return sleepTimerCountdown() ?: stringResource(R.string.after_this_song).takeIf { afterTrack }
}

/** Live "m:ss" until the sleep timer fires, or null when none is running. */
@Composable
private fun sleepTimerCountdown(): String? {
    val deadline by SleepTimer.deadline.collectAsStateWithLifecycle()
    val remaining by produceState<Long?>(initialValue = SleepTimer.remainingMs(), deadline) {
        while (deadline != null) {
            value = SleepTimer.remainingMs()
            delay(1_000)
        }
        value = null
    }
    return remaining?.let {
        val seconds = it / 1000
        "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
    }
}

/**
 * One line of a bottom sheet's menu. Shared with the playlist picker so the
 * two sheets read as the same control rather than as two lists that happen to
 * look alike.
 *
 * [tint] is for rows whose icon carries state — a filled heart on a liked
 * track — and is otherwise the ordinary foreground. [accent] colours the
 * trailing [value], and defaults to the app's own red: a sheet tinted from
 * artwork passes the artwork's accent instead, so the row belongs to the sheet
 * it is drawn on.
 */
@Composable
internal fun ActionRow(
    icon: ImageVector,
    label: String,
    value: String? = null,
    tint: Color? = null,
    accent: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val style = LocalActionRowStyle.current
    val menu = style == ActionRowStyle.Menu
    // The player's sheet runs tighter than a list sheet — 46dp single-line
    // rows, so the whole menu fits a phone screen without scrolling — but
    // never below a comfortable touch target, and the row still grows with
    // the font scale rather than clipping it.
    val compact = style == ActionRowStyle.PlayerSheet
    // The popup sits on a surface rather than the page background, so its
    // text follows the surface's colour; on the glassy frosted sheet it stays crisp white.
    val foreground = if (menu) MaterialTheme.colorScheme.onSurface else Color.White
    val alpha = if (enabled) 1f else 0.45f
    val textShadow = Shadow(
        color = Color.Black.copy(alpha = 0.85f),
        offset = Offset(0f, 2f),
        blurRadius = 4f,
    )
    val iconView: @Composable () -> Unit = {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = (tint ?: foreground).copy(alpha = alpha),
            modifier = Modifier.size(if (menu || compact) 20.dp else 22.dp),
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .then(
                when {
                    menu -> Modifier.heightIn(min = 46.dp).padding(horizontal = 18.dp, vertical = 11.dp)
                    compact -> Modifier.heightIn(min = 46.dp).padding(horizontal = 18.dp, vertical = 9.dp)
                    else -> Modifier.padding(horizontal = 22.dp, vertical = 15.dp)
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A context menu reads label-first with the glyph at the far edge;
        // the sheet keeps the glyph leading, like every other list in the app.
        if (!menu) {
            iconView()
            Spacer(Modifier.width(if (compact) 14.dp else 18.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(shadow = textShadow),
            color = foreground.copy(alpha = alpha),
            maxLines = when {
                menu -> 2
                compact -> 1
                else -> Int.MAX_VALUE
            },
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge.copy(shadow = textShadow),
                color = accent.copy(alpha = alpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (menu) {
            Spacer(Modifier.width(14.dp))
            iconView()
        }
    }
}

/**
 * Stands in for [ActionRow] while whether it belongs on the sheet at all is
 * still unknown — "Open album" or "Open artist" before the lookup for their
 * ids has come back. A spinner rather than the row simply being missing, so
 * it doesn't read as decided against until it actually is.
 */
@Composable
private fun LoadingActionRow(icon: ImageVector, label: String, palette: ArtworkPalette) {
    val menu = LocalActionRowStyle.current == ActionRowStyle.Menu
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (menu) {
                    Modifier.heightIn(min = 46.dp).padding(horizontal = 18.dp, vertical = 11.dp)
                } else {
                    Modifier.padding(horizontal = 22.dp, vertical = 15.dp)
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.onBackground.copy(alpha = 0.4f),
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(18.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = palette.onBackground.copy(alpha = 0.4f),
            modifier = Modifier.weight(1f),
        )
        CircularProgressIndicator(
            color = palette.onBackgroundVariant,
            strokeWidth = 2.dp,
            modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * The track a sheet is about, drawn at its head. Shared by the actions menu
 * and the playlist picker, which is the same track two taps later.
 *
 * [subtitleColor] exists because the two sheets stand on different ground: the
 * picker's is the flat theme background, where the usual dim grey is right,
 * while the actions sheet is tinted from this very artwork and needs the
 * credit brighter to stay off the wash.
 */
@Composable
internal fun SheetTrackHeader(
    song: Song,
    modifier: Modifier = Modifier,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    artSize: Dp = 52.dp,
    artCornerRadius: Dp = 8.dp,
    horizontalPadding: Dp = 20.dp,
    verticalPadding: Dp = 10.dp,
    boldTitle: Boolean = false,
) {
    val display = rememberEditedSong(song)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val artUrl = rememberRemoteArtworkUrl(song)
        val localUri = song.localUri ?: song.localPath
        val isLocal = isLocalArtUrl(artUrl) || !localUri.isNullOrBlank()
        if (isLocal) {
            LocalArtworkImage(
                url = artUrl ?: localUri.orEmpty(),
                localUri = localUri,
                contentDescription = null,
                modifier = Modifier
                    .size(artSize)
                    .clip(RoundedCornerShape(artCornerRadius))
                    .thumbnailBorder(RoundedCornerShape(artCornerRadius))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentScale = ContentScale.Crop,
                fallback = {
                    DefaultCoverTile(
                        modifier = Modifier
                            .size(artSize)
                            .clip(RoundedCornerShape(artCornerRadius))
                            .thumbnailBorder(RoundedCornerShape(artCornerRadius)),
                        contentScale = ContentScale.Crop,
                    )
                },
            )
        } else {
            AsyncImage(
                // Through the host's resolver so a custom cover shows here too;
                // artworkAt is a no-op on a local file path.
                model = artUrl?.artworkAt(ROW_ART_PX),
                contentDescription = null,
                modifier = Modifier
                    .size(artSize)
                    .clip(RoundedCornerShape(artCornerRadius))
                    .thumbnailBorder(RoundedCornerShape(artCornerRadius))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            val titleShadow = Shadow(
                color = Color.Black.copy(alpha = 0.85f),
                offset = Offset(0f, 2f),
                blurRadius = 4f,
            )
            ExplicitSongTitle(
                song = display,
                style = MaterialTheme.typography.titleMedium.copy(
                    shadow = titleShadow,
                    fontWeight = if (boldTitle) {
                        FontWeight.Bold
                    } else {
                        MaterialTheme.typography.titleMedium.fontWeight
                    },
                ),
                color = Color.White,
            )
            Text(
                text = display.artist,
                style = MaterialTheme.typography.bodyMedium.copy(shadow = titleShadow),
                color = Color.White.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The heading over a sheet's second half — "Add to playlist". */
@Composable
internal fun SheetHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = Color.White.copy(alpha = 0.65f),
        modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 4.dp),
    )
}
