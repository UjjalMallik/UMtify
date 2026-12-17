package com.music.bitchord

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * The listener's one custom logo, kept at a fixed path under the app's files
 * (the [com.music.bitchord.data.settings.CustomFont] single-slot pattern):
 * picking a new image replaces it in place, so there is never a second file
 * to choose between, and clearing app data takes it with everything else.
 *
 * Simplified to in-app branding only (Home header and Settings preview):
 * Android cannot put an arbitrary runtime bitmap on the manifest launcher
 * icon — that entry is one of the [AppIcon] activity-aliases — so selecting
 * or removing the custom logo leaves the launcher alias alone (except
 * reverting to Default when the active custom logo is removed or unreadable).
 */
object CustomAppLogo {

    /**
     * @property exists a cropped logo is on disk.
     * @property selected it is the active in-app branding (implies [exists]).
     * @property revision bumped on every save/remove so image caches keyed on
     * the fixed file path and the Recents repaint never serve the old bitmap.
     */
    data class State(
        val exists: Boolean = false,
        val selected: Boolean = false,
        val revision: Long = 0L,
    )

    // Pure transitions, Android-free so the single-slot rules are JVM-testable.

    /** A save (first pick or replace) always lands selected, one slot only. */
    fun afterSave(previous: State): State =
        State(exists = true, selected = true, revision = previous.revision + 1)

    /** Removal reverts to no custom logo; the caller re-applies Default. */
    fun afterRemove(previous: State): State =
        State(exists = false, selected = false, revision = previous.revision + 1)

    /** Picking a built-in icon deselects the custom logo but keeps its file. */
    fun afterSelectBuiltIn(previous: State): State = previous.copy(selected = false)

    /** Re-selecting the custom tile; a no-op when there is nothing to select. */
    fun afterSelectCustom(previous: State): State =
        if (previous.exists) previous.copy(selected = true) else previous

    /** Cold-start state: a persisted selection only counts if the file survived. */
    fun restored(exists: Boolean, selectedPersisted: Boolean, revision: Long): State =
        State(exists = exists, selected = exists && selectedPersisted, revision = revision)

    private const val DIR = "branding"
    private const val FILE_NAME = "custom_logo.png"
    private const val STAGED = "$FILE_NAME.tmp"
    private const val PREFS = "custom_app_logo"
    private const val KEY_SELECTED = "selected"
    private const val KEY_REVISION = "revision"

    /** Longest edge kept from a pick, so the crop dialog has detail to zoom into. */
    private const val MAX_SOURCE_PX = 2048

    /** Stored square size: 512x512 PNG for crisp in-app branding. */
    const val STORED_PX = 512

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var filesDir: File? = null

    @Volatile
    private var cachedBitmap: Pair<Long, Bitmap>? = null

    fun logoFileIn(filesDir: File): File = File(File(filesDir, DIR), FILE_NAME)

    fun file(context: Context): File = logoFileIn(context.filesDir)

    /** The stored logo if the state says it exists and it is still on disk. */
    fun currentFile(): File? =
        filesDir?.let { logoFileIn(it) }?.takeIf { _state.value.exists && it.length() > 0L }

    /**
     * Reads the persisted selection beside [AppIcon.ensureValid] at startup,
     * before anything composes branding or the Recents description.
     */
    fun init(context: Context) {
        filesDir = context.filesDir
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val exists = file(context).length() > 0L
        _state.value = restored(
            exists = exists,
            selectedPersisted = prefs.getBoolean(KEY_SELECTED, false),
            revision = prefs.getLong(KEY_REVISION, 0L),
        )
        if (!exists) prefs.edit().putBoolean(KEY_SELECTED, false).apply()
    }

    /**
     * Encodes [bitmap] as PNG and stages it beside the live file before
     * renaming over it, so a failed write never costs the working logo.
     * Call off the main thread. Returns false (previous logo untouched) on
     * any failure.
     */
    fun save(context: Context, bitmap: Bitmap): Boolean {
        val bytes = runCatching {
            ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
        }.getOrNull() ?: return false
        if (!writeStaged(context.filesDir, bytes)) return false
        filesDir = context.filesDir
        cachedBitmap = null
        val next = afterSave(_state.value)
        persist(context, next)
        _state.value = next
        return true
    }

    /** File core of [save], split out so temp-dir tests can drive it. */
    internal fun writeStaged(filesDir: File, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val target = logoFileIn(filesDir)
        target.parentFile?.mkdirs()
        val staged = File(target.parentFile, STAGED)
        val written = runCatching { staged.writeBytes(bytes) }.isSuccess &&
            staged.length() == bytes.size.toLong()
        if (!written) {
            staged.delete()
            return false
        }
        if (!staged.renameTo(target)) {
            target.delete()
            if (!staged.renameTo(target)) {
                staged.delete()
                return false
            }
        }
        return true
    }

    /** Deletes the logo and its selection; the caller re-applies Default. */
    fun remove(context: Context) {
        deleteFrom(context.filesDir)
        cachedBitmap = null
        val next = afterRemove(_state.value)
        persist(context, next)
        _state.value = next
    }

    internal fun deleteFrom(filesDir: File) {
        val target = logoFileIn(filesDir)
        target.delete()
        File(target.parentFile, STAGED).delete()
    }

    fun selectCustom(context: Context) {
        val next = afterSelectCustom(_state.value)
        if (next == _state.value) return
        persist(context, next)
        _state.value = next
    }

    fun deselectForBuiltIn(context: Context) {
        val next = afterSelectBuiltIn(_state.value)
        if (next == _state.value) return
        persist(context, next)
        _state.value = next
    }

    private fun persist(context: Context, state: State) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SELECTED, state.selected)
            .putLong(KEY_REVISION, state.revision)
            .apply()
    }

    /**
     * The stored bitmap, decoded once per [State.revision] with safe error
     * handling. Callers on the UI thread should use [loadBitmap] so decoding
     * runs on [Dispatchers.IO].
     */
    fun bitmap(context: Context): Bitmap? {
        val revision = _state.value.revision
        cachedBitmap?.takeIf { it.first == revision }?.let { return it.second }
        return runCatching {
            val file = file(context).takeIf { it.exists() && it.length() > 0L } ?: return null
            val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            if (decoded.width <= 0 || decoded.height <= 0) return null
            val capped = if (decoded.width != STORED_PX || decoded.height != STORED_PX) {
                Bitmap.createScaledBitmap(decoded, STORED_PX, STORED_PX, true)
            } else {
                decoded
            }
            cachedBitmap = revision to capped
            capped
        }.getOrNull()
    }

    /** Loads the stored custom logo safely on [Dispatchers.IO]. */
    suspend fun loadBitmap(context: Context): Bitmap? = withContext(Dispatchers.IO) {
        bitmap(context)
    }

    /**
     * Verifies on [Dispatchers.IO] that any persisted custom logo file can be
     * read and decoded; if it cannot, removes the broken logo and falls back
     * to [AppIcon.Default].
     */
    suspend fun verifyOrFallback(context: Context): Boolean = withContext(Dispatchers.IO) {
        val current = _state.value
        if (!current.exists && !current.selected) return@withContext true
        val readable = runCatching {
            val target = file(context)
            if (!target.exists() || target.length() <= 0L) return@runCatching false
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(target.absolutePath, opts)
            opts.outWidth > 0 && opts.outHeight > 0
        }.getOrDefault(false)
        if (!readable) {
            val wasSelected = current.selected
            remove(context)
            if (wasSelected) AppIcon.apply(context, AppIcon.Default)
            return@withContext false
        }
        true
    }

    /**
     * Decodes a photo-picker result for the crop dialog, applying EXIF
     * orientation on all API levels and capping at [MAX_SOURCE_PX] so a
     * large photo never lands in memory whole. Call off the main thread;
     * null means the pick could not be read.
     */
    fun decodePicked(context: Context, uri: Uri): Bitmap? = runCatching {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height)
                if (longest > MAX_SOURCE_PX) {
                    val scale = MAX_SOURCE_PX.toFloat() / longest
                    decoder.setTargetSize(
                        (info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
        } else {
            val orientation = resolver.openInputStream(uri)?.use { stream ->
                runCatching {
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return@runCatching null
            var sample = 1
            while (longest / sample > MAX_SOURCE_PX) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            } ?: return@runCatching null
            applyExifOrientation(decoded, orientation)
        }
    }.getOrNull()

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }
        if (matrix.isIdentity) return bitmap
        val transformed = Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true,
        )
        if (transformed != bitmap) bitmap.recycle()
        return transformed
    }

    /** Renders the crop dialog's square [rect] of [source] to a 512x512 bitmap. */
    fun renderCropped(source: Bitmap, rect: CustomLogoCropMath.SourceRect): Bitmap {
        val out = Bitmap.createBitmap(STORED_PX, STORED_PX, Bitmap.Config.ARGB_8888)
        val src = Rect(rect.left, rect.top, rect.left + rect.size, rect.top + rect.size)
        Canvas(out).drawBitmap(
            source,
            src,
            Rect(0, 0, STORED_PX, STORED_PX),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
        return out
    }
}

/**
 * The crop dialog's geometry, kept pure so the cover/clamp rules are
 * JVM-testable: the image is scaled by [Transform.scale] (viewport px per
 * source px) and its top-left sits at the transform offset relative to the
 * square viewport's top-left. The invariant is that the scaled image always
 * covers the viewport — scale never below the cover scale, offsets never
 * positive and never past the far edge.
 */
object CustomLogoCropMath {

    const val MAX_ZOOM = 4f

    data class Transform(val scale: Float, val offsetX: Float, val offsetY: Float)

    /** A square region of the source bitmap, in source px. */
    data class SourceRect(val left: Int, val top: Int, val size: Int)

    /** Smallest scale at which the image still covers the square viewport. */
    fun coverScale(imageWidth: Int, imageHeight: Int, viewportPx: Float): Float =
        max(viewportPx / imageWidth, viewportPx / imageHeight)

    /** Cover-scaled and centred: the dialog's opening framing. */
    fun initial(imageWidth: Int, imageHeight: Int, viewportPx: Float): Transform {
        val scale = coverScale(imageWidth, imageHeight, viewportPx)
        return Transform(
            scale = scale,
            offsetX = (viewportPx - imageWidth * scale) / 2f,
            offsetY = (viewportPx - imageHeight * scale) / 2f,
        )
    }

    /** Forces [scale]/offsets back inside the cover invariant. */
    fun clamp(
        imageWidth: Int,
        imageHeight: Int,
        viewportPx: Float,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
    ): Transform {
        val minScale = coverScale(imageWidth, imageHeight, viewportPx)
        val clampedScale = scale.coerceIn(minScale, minScale * MAX_ZOOM)
        return Transform(
            scale = clampedScale,
            offsetX = offsetX.coerceIn(viewportPx - imageWidth * clampedScale, 0f),
            offsetY = offsetY.coerceIn(viewportPx - imageHeight * clampedScale, 0f),
        )
    }

    /** Zooms to a [zoomFactor] in `1f..MAX_ZOOM` around the viewport centre. */
    fun zoomTo(
        previous: Transform,
        imageWidth: Int,
        imageHeight: Int,
        viewportPx: Float,
        zoomFactor: Float,
    ): Transform {
        val targetScale = coverScale(imageWidth, imageHeight, viewportPx) *
            zoomFactor.coerceIn(1f, MAX_ZOOM)
        val ratio = targetScale / previous.scale
        val center = viewportPx / 2f
        return clamp(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            viewportPx = viewportPx,
            scale = targetScale,
            offsetX = center - (center - previous.offsetX) * ratio,
            offsetY = center - (center - previous.offsetY) * ratio,
        )
    }

    /**
     * One pan/pinch step: the image point under the gesture centroid stays
     * under it (plus the pan), then the result is clamped to cover.
     */
    fun applyGesture(
        previous: Transform,
        imageWidth: Int,
        imageHeight: Int,
        viewportPx: Float,
        panX: Float,
        panY: Float,
        zoom: Float,
        centroidX: Float,
        centroidY: Float,
    ): Transform {
        val newScale = max(
            previous.scale * zoom,
            coverScale(imageWidth, imageHeight, viewportPx),
        )
        val ratio = newScale / previous.scale
        return clamp(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            viewportPx = viewportPx,
            scale = newScale,
            offsetX = centroidX - (centroidX - previous.offsetX) * ratio + panX,
            offsetY = centroidY - (centroidY - previous.offsetY) * ratio + panY,
        )
    }

    /** The square of the source currently framed by the viewport. */
    fun sourceRect(
        imageWidth: Int,
        imageHeight: Int,
        viewportPx: Float,
        transform: Transform,
    ): SourceRect {
        val size = (viewportPx / transform.scale).roundToInt()
            .coerceIn(1, minOf(imageWidth, imageHeight))
        return SourceRect(
            left = (-transform.offsetX / transform.scale).roundToInt()
                .coerceIn(0, imageWidth - size),
            top = (-transform.offsetY / transform.scale).roundToInt()
                .coerceIn(0, imageHeight - size),
            size = size,
        )
    }
}
