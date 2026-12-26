package com.music.bitchord.ui.player

import com.music.bitchord.sharedui.resources.*

import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import com.music.bitchord.ui.components.ExplicitBadge
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.theme.stableStatusBarInsets
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.hasShareableVideoId

/**
 * The widest the two columns are allowed to get between them, centred in
 * whatever is left over.
 *
 * Without a cap the lyric column simply takes every pixel past the artwork,
 * and on a wide window that is a column of text with a hand's width of empty
 * backdrop trailing off the right of every line. Lyrics are read down, not
 * across: past a certain measure the extra width is further for the eye to
 * travel back rather than more room for the words.
 */
private val LANDSCAPE_PLAYER_MAX_WIDTH = 1100.dp

/**
 * Below this height the landscape player tightens its right column — smaller
 * transport, shorter gaps — so a phone on its side fits the credits, the
 * scrubber, the transport and the volume bar between its status and
 * navigation bars without any of them falling off the bottom.
 */
private val LANDSCAPE_COMPACT_HEIGHT = 440.dp

/**
 * Side margin of the landscape player's sleeve column and credits on a
 * phone-height window, in place of [PLAYER_GUTTER].
 */
private val LANDSCAPE_GUTTER_COMPACT = 20.dp

/**
 * How the right column hands over between the player, the lyrics and the
 * queue. The left column never moves, so a crossfade is the whole transition —
 * the same page being turned, not a panel being opened.
 */
private const val LANDSCAPE_PANE_FADE_IN_MS = 220
private const val LANDSCAPE_PANE_FADE_IN_DELAY_MS = 90
private const val LANDSCAPE_PANE_FADE_OUT_MS = 140

/** Which of its three things the player's content column is showing. */
internal enum class PlayerPane { Main, Lyrics, Queue }

/** The landscape sleeve's corner radius, at rest — the same photocard edge. */
internal val LANDSCAPE_ART_CORNER = 28.dp

/** The landscape sleeve's shape at rest, for a caller with no docking to do. */
private val LandscapeArtShape = RoundedCornerShape(LANDSCAPE_ART_CORNER)

/** Room above the landscape columns for the sheet's drag handle. */
private val LANDSCAPE_HANDLE_STRIP = 18.dp

/**
 * The player in a landscape window — a tablet, or a phone on its side. See
 * [landscapePlayerAvailable].
 *
 * A balanced, symmetrically centred two-column layout. The left column
 * (~42% of the width) is the sleeve sized from the available height, with
 * the single-line quality pill directly under it, the pair centred as one
 * block. The right column (~58%) is vertically aligned with that block:
 * credits and transport, the lyric sheet or the queue, and — where the
 * height allows — the action bar and output pill under the transport.
 * On a phone-height window ([LANDSCAPE_COMPACT_HEIGHT]) that utility row
 * becomes a slim full-width footer strip instead, so the sleeve stays
 * large and both columns end symmetrically above it.
 *
 * Purely the arrangement. Every slot is built by [NowPlayingScreen], which is
 * where the state behind all of them lives — the same state the portrait
 * player reads, so rotating mid-song carries the open panel, the scrub and the
 * translation mode straight across.
 *
 * Held to [LANDSCAPE_PLAYER_MAX_WIDTH] and centred, inside the safe-drawing
 * insets: a phone on its side has its status bar, navigation bar and camera
 * cutout down the short edges, and the player's content keeps clear of all
 * three while its backdrop still runs underneath them.
 */
@Composable
internal fun LandscapePlayerLayout(
    pane: PlayerPane,
    background: @Composable (Modifier) -> Unit,
    /** The sleeve; handed a modifier that already fixes its square size. */
    artwork: @Composable (Modifier) -> Unit,
    /** The line under the sleeve — the stats pill when it is switched on. */
    artworkFooter: @Composable () -> Unit = {},
    /**
     * The utility row: action bar and output pill. [compact] is a
     * phone-height window, where it is laid out as the one-row footer
     * strip; otherwise it stacks under the right column's content.
     */
    actions: @Composable (compact: Boolean) -> Unit,
    /** Credits and transport. [compact] is a phone-height window. */
    mainPane: @Composable (compact: Boolean) -> Unit,
    lyricsPane: @Composable () -> Unit,
    queuePane: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        background(Modifier.fillMaxSize())

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                // The status bar counted whether or not it is showing, so the
                // layout holds still when the player hides it.
                .windowInsetsPadding(WindowInsets.safeDrawing.union(stableStatusBarInsets())),
            contentAlignment = Alignment.TopCenter,
        ) {
            val compact = maxHeight < LANDSCAPE_COMPACT_HEIGHT
            val gutter = if (compact) LANDSCAPE_GUTTER_COMPACT else PLAYER_GUTTER

            Column(
                modifier = Modifier
                    .widthIn(max = LANDSCAPE_PLAYER_MAX_WIDTH)
                    .fillMaxSize()
                    .padding(
                        top = LANDSCAPE_HANDLE_STRIP,
                        bottom = if (compact) 6.dp else 16.dp,
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Left: sleeve + quality pill as one centred block. The
                    // sleeve is square and sized from whichever axis runs
                    // out first once the pill has had its height — the
                    // column's width on a big tablet, the height on a
                    // phone — measured here rather than estimated, so the
                    // pill can never be pushed off the bottom.
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .padding(start = gutter, end = gutter / 2),
                        contentAlignment = Alignment.Center,
                    ) {
                        val pillReserve = 40.dp
                        val artSize = minOf(
                            maxWidth,
                            (maxHeight - pillReserve).coerceAtLeast(120.dp),
                        )
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            artwork(Modifier.size(artSize))
                            artworkFooter()
                        }
                    }

                    // Right: the pane, vertically aligned with the sleeve
                    // block; the utility row joins it here when the height
                    // allows, and is the footer strip below when it does not.
                    Column(
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight()
                            .padding(start = gutter / 2, end = gutter),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        AnimatedContent(
                            targetState = pane,
                            transitionSpec = {
                                fadeIn(
                                    tween(
                                        LANDSCAPE_PANE_FADE_IN_MS,
                                        delayMillis = LANDSCAPE_PANE_FADE_IN_DELAY_MS,
                                    ),
                                ) togetherWith fadeOut(tween(LANDSCAPE_PANE_FADE_OUT_MS))
                            },
                            contentAlignment = Alignment.Center,
                            // The main pane wraps its content so it centres
                            // with the utility row as one block; the lyric
                            // sheet and queue take the column's full height
                            // and scroll inside it.
                            modifier = Modifier
                                .then(
                                    if (pane == PlayerPane.Main) {
                                        Modifier
                                    } else {
                                        Modifier.weight(1f)
                                    },
                                )
                                .fillMaxWidth(),
                            label = "landscapePane",
                        ) { shown ->
                            when (shown) {
                                PlayerPane.Main -> Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    mainPane(compact)
                                }
                                // The lyric sheet and the queue reach back
                                // across [PLAYER_GUTTER] on their own (see
                                // [bleedHorizontally]), into the gutter
                                // between the columns and to this column's
                                // outer edge.
                                PlayerPane.Lyrics -> Box(Modifier.fillMaxSize()) {
                                    lyricsPane()
                                }
                                PlayerPane.Queue -> Box(Modifier.fillMaxSize()) {
                                    queuePane()
                                }
                            }
                        }
                        if (!compact) {
                            Spacer(Modifier.height(10.dp))
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = PLAYER_MAX_WIDTH)
                                        .fillMaxWidth(),
                                ) {
                                    actions(false)
                                }
                            }
                        }
                    }
                }

                if (compact) {
                    // The full-width footer strip: action bar and output
                    // pill on one balanced row under both columns.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = gutter),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 760.dp)
                                .fillMaxWidth(),
                        ) {
                            actions(true)
                        }
                    }
                }
            }

            // The sheet closes from a downward drag anywhere nothing else
            // claims, as it does in portrait; this is only the promise.
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = 6.dp)
                    .width(38.dp)
                    .height(5.dp)
                    .shadow(2.dp, RoundedCornerShape(3.dp), clip = false)
                    .clip(RoundedCornerShape(3.dp))
                    .background(LocalPlayerTint.current.copy(alpha = 0.70f)),
            )
        }
    }
}

/**
 * The landscape player's sleeve: the still cover, and over it the looping
 * clip when there is one.
 *
 * Draws from the screen's own [request][PlayerArtwork.request] rather than a
 * request of its own, so it shares the portrait sleeve's bitmap, its retries
 * and its [loaded][PlayerArtwork.loaded] — rotating never reloads the cover.
 *
 * The clip keeps playing whichever pane is up. The portrait player stops it
 * because its sleeve shrinks to a thumbnail behind a panel; this one never
 * shrinks.
 */
@Composable
internal fun LandscapeArtwork(
    artRequest: ImageRequest,
    artLoaded: Boolean,
    onArtState: (AsyncImagePainter.State) -> Unit,
    artUrl: String? = null,
    localUri: String? = null,
    title: String? = null,
    artist: String? = null,
    onArtLoaded: () -> Unit = {},
    canvas: CanvasArtwork?,
    canvasRendered: Boolean,
    isPlaying: Boolean,
    onCanvasRenderedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    /** Halts the clip for a transition — see [CanvasArtworkPlayer]'s own. */
    pausedForTransition: Boolean = false,
    /**
     * The sleeve's shape, asked for each frame: its corner rounds off into the
     * mini player's cover's as the player docks into it.
     */
    sleeveShape: () -> Shape = { LandscapeArtShape },
    /** How much of the sleeve's shadow is cast, 1 at rest. */
    shadowFraction: () -> Float = { 1f },
    /** Square quality badge overlaid bottom-right, outside the sleeve clip. */
    coverBadge: @Composable () -> Unit = {},
) {
    val casts = artLoaded || canvasRendered
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // What `.shadow` and then `.clip` laid down, asked for in the
                // layers' own blocks so a docking player can move them
                // without recomposing the sleeve.
                //
                // Only cast once there is a picture: on the flat placeholder
                // tile a shadow reads as a second, darker square.
                .graphicsLayer {
                    shadowElevation = if (casts) 14.dp.toPx() * shadowFraction() else 0f
                    shape = sleeveShape()
                    // As `.shadow` did: it clips only when it casts.
                    clip = casts
                }
                .graphicsLayer {
                    shape = sleeveShape()
                    clip = true
                }
                .background(Color.Black.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            if (!artLoaded && !canvasRendered) {
                Icon(
                    imageVector = BitChordIcons.MusicNote,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.35f),
                    modifier = Modifier.fillMaxSize(0.36f),
                )
            }
            // Local art draws through the local extractor — Coil cannot
            // decode local_art://, which left landscape blank for
            // downloaded/local tracks — remote art through Coil with
            // state fed back for the rendition fallback.
            val isRemoteArt = artUrl?.startsWith("http://") == true ||
                artUrl?.startsWith("https://") == true
            if (!isRemoteArt &&
                (com.music.bitchord.ui.components.isLocalArtUrl(artUrl) ||
                    !localUri.isNullOrBlank())
            ) {
                com.music.bitchord.ui.components.LocalArtworkImage(
                    url = artUrl ?: localUri.orEmpty(),
                    localUri = localUri,
                    title = title,
                    artist = artist,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    maxSizePx = com.music.bitchord.data.model.PLAYER_ART_MAX_DECODE_PX,
                    onLoadingStateChanged = { _, success ->
                        if (success) onArtLoaded()
                    },
                    fallback = {},
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent { if (artLoaded || !canvasRendered) drawContent() },
                )
            } else {
                AsyncImage(
                    model = artRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                    onState = onArtState,
                    // Not drawn under a clip that got there first — see the
                    // portrait sleeve's note on TextureView stacking order.
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent { if (artLoaded || !canvasRendered) drawContent() },
                )
            }
            canvas?.let { clip ->
                CanvasArtworkPlayer(
                    canvas = clip,
                    isPlaying = isPlaying,
                    pausedForTransition = pausedForTransition,
                    onRenderedChanged = onCanvasRenderedChange,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Box(
            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
        ) { coverBadge() }
    }
}

/**
 * The landscape player's right column in its main state: where the session
 * came from, the credits, the current line, the scrubber, the transport and
 * the volume bar — the portrait half-player, less the row the left column
 * already has.
 *
 * Centred in the column rather than pinned to its foot: there is no artwork
 * above it here to hand the spare height to.
 */
@Composable
internal fun LandscapeMainPane(
    compact: Boolean,
    /** "Playing from …", or null where Settings hides it. */
    caption: String?,
    onOpenCaption: () -> Unit,
    credits: @Composable () -> Unit,
    /** The one-line lyric over the scrubber; null where synced lyrics are off. */
    lyricStrip: (@Composable () -> Unit)?,
    scrubber: @Composable () -> Unit,
    transport: @Composable () -> Unit,
    /** Null where Settings hides the volume bar. */
    volume: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .widthIn(max = PLAYER_MAX_WIDTH)
            .fillMaxWidth(),
    ) {
        if (caption != null) {
            PlaybackOriginCaption(
                text = caption,
                onClick = onOpenCaption,
                textAlign = TextAlign.Start,
                contentPadding = PaddingValues(vertical = 2.dp),
            )
            Spacer(Modifier.height(if (compact) 4.dp else 8.dp))
        }
        credits()
        Spacer(Modifier.height(if (compact) 4.dp else 10.dp))
        lyricStrip?.invoke()
        Spacer(Modifier.height(if (compact) 2.dp else 6.dp))
        scrubber()
        Spacer(Modifier.height(if (compact) 4.dp else 10.dp))
        // Centred under the seekbar whatever interface's keys these are:
        // the default row already spans the column, a custom triptych does not.
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            transport()
        }
        if (volume != null) {
            Spacer(Modifier.height(if (compact) 2.dp else 12.dp))
            volume()
        }
    }
}

/**
 * Title, artist, share and like, for the landscape player.
 *
 * Marquee rather than a plain ellipsis, matching the portrait player: a tablet
 * is wider, not infinitely wide, and a long title truncated on the one surface
 * with room to scroll it would be the odd one out.
 *
 * The three-dot menu is not here: it lives in the action bar under the sleeve,
 * in both layouts.
 */
@Composable
internal fun LandscapeCredits(
    song: Song,
    signedIn: Boolean,
    likeStatus: LikeStatus,
    onShare: () -> Unit,
    onToggleLike: () -> Unit,
    /** Offline Star — Downloads/Local Music only; see [NowPlayingScreen]. */
    starVisible: Boolean = false,
    isStarred: Boolean = false,
    onToggleStar: () -> Unit = {},
    onOpenAlbum: (browseId: String?) -> Unit,
    /** Null browse id for anyone but the lead credit — see [NowPlayingScreen]. */
    onOpenArtist: (browseId: String?, name: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Only the words are overridden; the share and like gates below ask the
    // original track, because a renamed local file is still a local file.
    val display = rememberEditedSong(song)
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Crossfade(
            targetState = display.title to display.artist,
            animationSpec = tween(durationMillis = 300),
            modifier = Modifier.weight(1f),
            label = "landscapeCredits",
        ) {
            Column {
                var titleOverflowing by remember { mutableStateOf(false) }
                // One clean ellipsised line in landscape: the header sits
                // beside Share/Heart and above the transport, and a
                // crawling title there fights both.
                MarqueeText(
                    text = display.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    enabled = false,
                    onOverflowChange = { titleOverflowing = it },
                    leading = if (song.isExplicit == true) {
                        { ExplicitBadge(Color.White) }
                    } else {
                        null
                    },
                    modifier = Modifier.opensAlbum(song, onOpenAlbum),
                )
                Spacer(Modifier.height(2.dp))
                ArtistCreditsMarquee(
                    text = display.artist,
                    credits = remember(display.artist, display.artists, display.artistId) {
                        artistCredits(display.artist, display.artists, display.artistId)
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.W500),
                    color = LocalPlayerTint.current.copy(alpha = 0.55f),
                    // A title that's also scrolling gets to go first — starting
                    // together reads as clutter, so the artist waits a beat.
                    startDelayMillis = if (titleOverflowing) MARQUEE_ARTIST_STAGGER_MS else 0L,
                    onOpenArtist = onOpenArtist,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        if (song.hasShareableVideoId) {
            PlayerSurfaceButton(
                icon = Icons.Rounded.Share,
                contentDescription = stringResource(Res.string.share),
                onClick = onShare,
            )
            Spacer(Modifier.width(8.dp))
        }
        // One favourite key, never two: permanent on-device files show
        // the Offline Star in the heart's place; online streams show the
        // Heart (signed-in only, as in the portrait player).
        if (starVisible) {
            PlayerSurfaceButton(
                icon = if (isStarred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = stringResource(
                    if (isStarred) Res.string.remove_from_offline_star else Res.string.add_to_offline_star,
                ),
                onClick = onToggleStar,
                active = isStarred,
                haptic = if (isStarred) Haptic.ToggleOff else Haptic.ToggleOn,
            )
        } else if (signedIn && song.localUri == null) {
            val liked = likeStatus == LikeStatus.LIKE
            PlayerSurfaceButton(
                icon = if (liked) BitChordIcons.HeartFilled else BitChordIcons.Heart,
                contentDescription = stringResource(
                    if (liked) Res.string.remove_from_liked else Res.string.like,
                ),
                onClick = onToggleLike,
                active = liked,
                haptic = if (liked) Haptic.ToggleOff else Haptic.ToggleOn,
            )
        }
    }
}

/**
 * The landscape player's right column with the lyrics open: the sheet, and
 * under it the romanize / source / translate bar.
 *
 * The bar is where the portrait player's status line and its two floating
 * toggles went. There the line sits over the scrubber and the toggles float
 * over the foot of the words; here there is no scrubber beside the lyrics, and
 * the bar gives all three a place of their own that costs the sheet no lines.
 */
@Composable
internal fun LandscapeLyricsPane(
    hasLyrics: Boolean,
    /** Shown in place of the sheet while there are no lines to draw. */
    placeholder: String,
    status: String,
    onStatusClick: () -> Unit,
    /** Whether lines are being picked, which is what the bar stands in for. */
    picking: Boolean = false,
    /** The pick bar itself, drawn in place of the row below. */
    pickBar: @Composable () -> Unit = {},
    romanizationToggle: @Composable () -> Unit,
    translationToggle: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    panel: @Composable (Modifier) -> Unit,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (hasLyrics) {
                panel(Modifier.fillMaxSize())
            } else {
                // Held at a fixed line rather than through
                // [LyricsUnavailableLine] or [LyricsLoadingLine]: those fade
                // out after a few seconds, which here would leave the whole
                // column blank for as long as the track keeps playing.
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
        // While a pick is open the row below gives way to the bar: the two
        // toggles in it would redraw the very lines the pick is indexing, and
        // the status line is the one thing the bar's own Cancel and Share sit
        // where.
        if (picking) {
            Box(Modifier.fillMaxWidth()) { pickBar() }
        } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Fixed slots either side whether or not the toggles are drawn, so
            // the status line stays centred as lyrics arrive.
            Box(Modifier.size(34.dp)) { if (hasLyrics) romanizationToggle() }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                LyricsStatusWithChange(
                    status = status,
                    onStatusClick = onStatusClick,
                )
            }
            Box(Modifier.size(34.dp)) { if (hasLyrics) translationToggle() }
        }
        }
    }
}
