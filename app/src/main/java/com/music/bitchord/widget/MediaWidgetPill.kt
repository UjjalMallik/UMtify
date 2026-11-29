package com.music.bitchord.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.music.bitchord.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * The 4×1 widget: the reference's horizontal crystal capsule.
 *
 * The capsule fills the cell — its glass is drawn at the host's own height,
 * inset 4dp top and bottom by the layout — so a one-row widget never leaves
 * transparent bands above and below that read as wasted grid space.
 *
 * Inside: the 54dp tile, the track column beside it with the twelve-bar wave
 * under the labels, and the three bubble keys on the right. Nothing else — the
 * timestamps, the seek bar and the corner keys are gone, which is what lets
 * previous, play/pause and next be full size inside a single row.
 *
 * At [COMPACT_WIDTH_DP] and below the capsule cannot hold the tile and three
 * large keys at once, so it drops the tile and the wave and centres the track
 * over the transport — the same widget, sized to what the host gives it.
 *
 * Its own provider rather than a second size of [MediaWidget]: a different shape
 * with a different picture. It reads the same [MediaWidgetSnapshot], shares the
 * same [MediaWidgetActions], and draws through [MediaWidgetArt] — the glass
 * capsule as one bitmap, the artwork tile as another, and the controls placed by
 * the layout. See [MediaWidget] for why the tile is a layer of its own.
 */
class MediaWidgetPill : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        renderAsync(context, ids)
    }

    /** A resize changes the capsule's width and height; its face is drawn to size. */
    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        newOptions: Bundle?,
    ) {
        renderAsync(context, intArrayOf(id))
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        for (id in ids) {
            lastFace.remove(id)
            WidgetWave.stop(id)
        }
    }

    override fun onDisabled(context: Context) {
        lastFace.clear()
    }

    private fun renderAsync(context: Context, ids: IntArray) {
        val pending = goAsync()
        val app = context.applicationContext
        scope.launch {
            try {
                render(app, ids)
            } finally {
                runCatching { pending.finish() }
            }
        }
    }

    companion object {

        /** Redraws every placed 4×1 widget. Called from [MediaWidget.refresh]. */
        internal fun refresh(context: Context) {
            val app = context.applicationContext
            scope.launch {
                val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull() ?: return@launch
                val ids = runCatching {
                    manager.getAppWidgetIds(ComponentName(app, MediaWidgetPill::class.java))
                }.getOrNull()
                if (ids == null || ids.isEmpty()) return@launch
                render(app, ids)
            }
        }

        internal fun optimisticToggle(context: Context, isPlaying: Boolean) {
            val app = context.applicationContext
            val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull() ?: return
            val ids = runCatching {
                manager.getAppWidgetIds(ComponentName(app, MediaWidgetPill::class.java))
            }.getOrNull() ?: return
            val iconRes = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
            val desc = app.getString(if (isPlaying) R.string.widget_pause else R.string.widget_play)
            for (id in ids) {
                val layout = specs(app, manager, id).layout
                val partial = RemoteViews(app.packageName, layout).apply {
                    setImageViewResource(R.id.widget_toggle, iconRes)
                    setContentDescription(R.id.widget_toggle, desc)
                }
                runCatching { manager.partiallyUpdateAppWidget(id, partial) }
                if (!isPlaying) WidgetWave.stop(id)
            }
        }

        internal fun pushSync(context: Context, snapshot: MediaWidgetSnapshot) {
            val app = context.applicationContext
            val manager = runCatching { AppWidgetManager.getInstance(app) }.getOrNull() ?: return
            val ids = runCatching {
                manager.getAppWidgetIds(ComponentName(app, MediaWidgetPill::class.java))
            }.getOrNull() ?: return
            for (id in ids) {
                val specs = specs(context, manager, id)
                val v = views(context, id, snapshot, specs, null, lastFace[id])
                manager.updateAppWidget(id, v)
                WidgetWave.stop(id)
            }
        }

        /**
         * Pushes the controls at once when the pictures still have to be drawn,
         * for the same reason [MediaWidget] does: a tap should be answered in a
         * frame, not after a cover fetch.
         */
        private suspend fun render(context: Context, ids: IntArray) {
            val manager = runCatching { AppWidgetManager.getInstance(context) }.getOrNull() ?: return
            val snapshot = MediaWidgetSnapshot.load(context)
            val key = snapshot.cacheKey()
            for (id in ids) {
                val specs = specs(context, manager, id)
                var art = if (specs.compact) null else MediaWidgetArt.peekArt(specs.art, key)
                var face = MediaWidgetArt.peekFace(specs.face, if (specs.compact) COMPACT_FACE_KEY else key)
                if ((!specs.compact && art == null) || face == null) {
                    // With what this widget last drew, not with nothing: a
                    // RemoteViews replaces the whole tree. See MediaWidget.render.
                    manager.push(
                        id,
                        views(context, id, snapshot, specs, art, face ?: lastFace[id]),
                    )
                }
                if (!specs.compact && art == null) {
                    art = withTimeoutOrNull(RENDER_TIMEOUT_MS) {
                        MediaWidgetArt.renderArt(context, snapshot.artworkUrl, specs.art, key)
                    }
                }
                if (face == null) {
                    face = MediaWidgetArt.renderFace(
                        context = context,
                        artworkUrl = if (specs.compact) null else snapshot.artworkUrl,
                        spec = specs.face,
                        tintSource = art,
                        key = if (specs.compact) COMPACT_FACE_KEY else key,
                        allowUntintedCache = specs.compact,
                    )
                }
                lastFace[id] = face
                manager.push(id, views(context, id, snapshot, specs, art, face))

                val isLivePlaying = snapshot.isPlaying && com.music.bitchord.playback.PlaybackService.isServiceRunning
                if (specs.waveWidthPx > 0 && isLivePlaying && snapshot.hasTrack) {
                    WidgetWave.play(
                        context = context,
                        id = id,
                        layout = specs.layout,
                        viewId = R.id.widget_wave,
                        widthPx = specs.waveWidthPx,
                        heightPx = specs.waveHeightPx,
                        bars = 0,
                        accent = MediaWidgetArt.accentOf(key, art),
                    )
                } else {
                    WidgetWave.stop(id)
                }
            }
        }

        private class Specs(
            val layout: Int,
            val face: FaceSpec,
            val art: ArtSpec,
            /** 2x1 Mini Liquid Glass Pill mode when widget width < 210dp. */
            val compact: Boolean,
            /** The spectrum's width in px; 0 in compact mini pill mode. */
            val waveWidthPx: Int,
            val waveHeightPx: Int,
        )

        /**
         * The capsule's bitmaps & responsive geometry:
         * - `widthDp < COMPACT_WIDTH_DP` (`210dp`): 2x1 Mini Liquid Glass Pill with NO album cover,
         *   larger Previous / Play-Pause / Next controls inside the clear pill, and a borderless
         *   floating song title directly below it.
         * - `widthDp >= COMPACT_WIDTH_DP`: full 4x1 Liquid Glass Pill with rounded-square album art,
         *   Title, Artist, full-width waveform, and Previous / Play-Pause / Next controls.
         */
        private fun specs(context: Context, manager: AppWidgetManager, id: Int): Specs {
            val resources = context.resources
            val density = resources.displayMetrics.density
            val (widthDp, heightDp) = sizeDp(context, manager, id)
            val widthPx = (widthDp * density).roundToInt().coerceIn(1, MAX_WIDTH_PX)
            val compact = widthDp < COMPACT_WIDTH_DP
            val marginPx = resources.getDimensionPixelSize(R.dimen.widget_pill_margin)
            val compactTitleReservePx = (COMPACT_TITLE_RESERVE_DP * density).roundToInt()
            val heightPx = (maxOf(heightDp, MIN_CAPSULE_HEIGHT_DP) * density)
                .roundToInt()
                .coerceIn(1, MAX_HEIGHT_PX)
                .let { rawH ->
                    val deduction = if (compact) compactTitleReservePx else 2 * marginPx
                    (rawH - deduction).coerceAtLeast(MIN_HEIGHT_PX)
                }
            val artSize = resources.getDimensionPixelSize(R.dimen.widget_pill_art)
            val paddingH = resources.getDimensionPixelSize(R.dimen.widget_pill_padding_h)
            val gapPx = resources.getDimensionPixelSize(R.dimen.widget_pill_gap)
            val transportGapPx = (10f * density).roundToInt()
            val prevPx = resources.getDimensionPixelSize(R.dimen.widget_pill_prev)
            val playPx = resources.getDimensionPixelSize(R.dimen.widget_pill_play)
            val btnGapPx = resources.getDimensionPixelSize(R.dimen.widget_pill_button_gap)
            val fixedChromePx = paddingH * 2 + artSize + gapPx + transportGapPx + (prevPx * 2 + playPx + btnGapPx * 2)
            val dynamicWaveWidthPx = (widthPx - fixedChromePx).coerceAtLeast((64f * density).roundToInt())

            return Specs(
                layout = if (compact) R.layout.widget_media_pill_mini else R.layout.widget_media_pill,
                face = FaceSpec(
                    widthPx = widthPx,
                    heightPx = heightPx,
                    radiusPx = if (compact) {
                        heightPx / 2f
                    } else {
                        minOf(resources.getDimension(R.dimen.widget_pill_radius), heightPx / 2f)
                    },
                    rimPx = resources.getDimension(R.dimen.widget_glass_rim),
                ),
                art = ArtSpec(
                    widthPx = artSize,
                    heightPx = artSize,
                    cornerPx = resources.getDimension(R.dimen.widget_pill_art_corner),
                    rimPx = resources.getDimension(R.dimen.widget_pill_art_rim),
                ),
                compact = compact,
                waveWidthPx = if (compact) 0 else dynamicWaveWidthPx,
                waveHeightPx = resources.getDimensionPixelSize(R.dimen.widget_pill_wave_height),
            )
        }

        /**
         * The size the host reports for the orientation in force, in dp.
         *
         * The options bundle reports a range, not a size: portrait wants the
         * minimum width and the maximum height, landscape the reverse, which is
         * the same reading [MediaWidget] uses.
         */
        private fun sizeDp(context: Context, manager: AppWidgetManager, id: Int): Pair<Int, Int> {
            val options = runCatching { manager.getAppWidgetOptions(id) }.getOrNull()
            val landscape =
                context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val width = options?.getInt(
                if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,
            )?.takeIf { it > 0 } ?: FALLBACK_WIDTH_DP
            val height = options?.getInt(
                if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,
            )?.takeIf { it > 0 } ?: FALLBACK_HEIGHT_DP
            return width to height
        }

        private fun views(
            context: Context,
            id: Int,
            snapshot: MediaWidgetSnapshot,
            specs: Specs,
            art: Bitmap?,
            face: Bitmap?,
        ): RemoteViews {
            val compact = specs.compact
            val hasTrack = snapshot.hasTrack
            val views = RemoteViews(context.packageName, specs.layout)
            face?.let {
                views.setImageViewBitmap(R.id.widget_glass, it)
                // The fallback capsule would show through the body's own
                // transparency and double its haze.
                views.setInt(R.id.widget_pill, "setBackgroundResource", 0)
            }

            val isLivePlaying = snapshot.isPlaying && com.music.bitchord.playback.PlaybackService.isServiceRunning
            val open = MediaWidgetActions.openPlayer(context)
            views.setOnClickPendingIntent(R.id.widget_pill, open)
            views.setTextViewText(
                R.id.widget_title,
                if (hasTrack) snapshot.title else context.getString(R.string.widget_nothing_played),
            )
            views.setOnClickPendingIntent(R.id.widget_title, open)

            if (!compact) {
                art?.let { views.setImageViewBitmap(R.id.widget_art, it) }
                views.setOnClickPendingIntent(R.id.widget_art, open)
                views.setTextViewText(R.id.widget_artist, snapshot.artist)
                views.setViewVisibility(
                    R.id.widget_artist,
                    if (hasTrack && snapshot.artist.isNotBlank()) View.VISIBLE else View.GONE,
                )

                val playing = hasTrack && isLivePlaying
                views.setViewVisibility(R.id.widget_wave, View.VISIBLE)
                if (playing) {
                    WidgetWave.frameFor(id, specs.waveWidthPx, specs.waveHeightPx)
                        ?.let { views.setImageViewBitmap(R.id.widget_wave, it) }
                } else {
                    WidgetWave.stop(id)
                }
                views.setImageAlpha(
                    R.id.widget_wave,
                    if (playing) ALPHA_ENABLED else ALPHA_HIDDEN,
                )
            } else {
                WidgetWave.stop(id)
            }

            views.setImageViewResource(
                R.id.widget_toggle,
                if (isLivePlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            )
            views.setContentDescription(
                R.id.widget_toggle,
                context.getString(if (isLivePlaying) R.string.widget_pause else R.string.widget_play),
            )

            if (hasTrack) {
                views.setImageAlpha(R.id.widget_toggle, ALPHA_ENABLED)
                views.setImageAlpha(
                    R.id.widget_previous,
                    if (snapshot.hasPrevious) ALPHA_ENABLED else ALPHA_DISABLED,
                )
                views.setImageAlpha(
                    R.id.widget_next,
                    if (snapshot.hasNext) ALPHA_ENABLED else ALPHA_DISABLED,
                )
                for ((button, action) in ACTIONS) {
                    views.setOnClickPendingIntent(button, MediaWidgetActions.pendingIntent(context, action))
                }
            } else {
                // Nothing to control yet; every button opens the app instead.
                // See MediaWidget.views.
                for ((button, _) in ACTIONS) {
                    views.setImageAlpha(button, ALPHA_DISABLED)
                    views.setOnClickPendingIntent(button, open)
                }
            }
            return views
        }

        private fun RemoteViews.setImageAlpha(viewId: Int, alpha: Int) =
            setInt(viewId, "setImageAlpha", alpha)

        private fun AppWidgetManager.push(id: Int, views: RemoteViews) {
            runCatching { updateAppWidget(id, views) }
        }

        private val ACTIONS = listOf(
            R.id.widget_previous to MediaWidgetActions.ACTION_PREVIOUS,
            R.id.widget_toggle to MediaWidgetActions.ACTION_TOGGLE,
            R.id.widget_next to MediaWidgetActions.ACTION_NEXT,
        )

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /** The face each instance currently shows. @see render */
        private val lastFace = ConcurrentHashMap<Int, Bitmap>()

        /** Four cells by the launcher's 70n − 30 arithmetic, for a host that hasn't said. */
        private const val FALLBACK_WIDTH_DP = 250

        /** A one-row cell is about this tall when the host hasn't said. */
        private const val FALLBACK_HEIGHT_DP = 64

        /** The capsule's own minimum height, from `widget_media_pill.xml`. */
        private const val MIN_CAPSULE_HEIGHT_DP = 56

        /**
         * Below 210dp (2x1 slot), the capsule morphs into the coverless Mini Liquid Glass Pill
         * (larger Previous, Play/Pause, and Next inside the pill + floating song title below).
         */
        private const val COMPACT_WIDTH_DP = 210

        /** Vertical space below the 2×1 pill reserved for the 4dp margin + 12sp floating title. */
        private const val COMPACT_TITLE_RESERVE_DP = 19

        private const val COMPACT_FACE_KEY = "mini-pill-clear"

        /** Bounds the bitmap parcelled to the host on a tablet-wide instance. */
        private const val MAX_WIDTH_PX = 1_600

        /** Bounds the face on a host that reports an absurd row height. */
        private const val MAX_HEIGHT_PX = 400

        /** Even at the smallest row the face keeps enough height to draw a rim. */
        private const val MIN_HEIGHT_PX = 24

        private const val RENDER_TIMEOUT_MS = 8_000L

        private const val ALPHA_ENABLED = 255
        private const val ALPHA_DISABLED = 90

        /** The spectrum's alpha while nothing is playing — fully gone. */
        private const val ALPHA_HIDDEN = 0
    }
}
