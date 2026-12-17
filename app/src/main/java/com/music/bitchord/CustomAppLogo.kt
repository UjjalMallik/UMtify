package com.music.bitchord

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The listener's one custom logo, kept at a fixed path under the app's files
 * (the [com.music.bitchord.data.settings.CustomFont] single-slot pattern):
 * picking a new image replaces it in place, so there is never a second file
 * to choose between, and clearing app data takes it with everything else.
 *
 * Android cannot put an arbitrary runtime bitmap on the manifest launcher
 * icon — that entry is one of the [AppIcon] activity-aliases — so a selected
 * custom logo drives the in-app branding and the Recents task description,
 * and [requestPin] offers the one home-screen route Android does allow: a
 * pinned shortcut carrying the cropped bitmap. Selecting the custom logo
 * therefore deliberately does not touch the aliases; whichever built-in was
 * last applied stays the launcher icon, and picking a built-in again simply
 * deselects the custom logo (the file is kept for next time).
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

    /** Stored square size bounds: crisp for Recents/shortcuts, never huge. */
    private const val MIN_STORED_PX = 512
    private const val MAX_STORED_PX = 1024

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
     * The stored bitmap, decoded once per [State.revision]. Small (at most
     * [MAX_STORED_PX] square) and only read for Recents and pinning, so the
     * decode may run wherever those callers already are.
     */
    fun bitmap(context: Context): Bitmap? {
        val revision = _state.value.revision
        cachedBitmap?.takeIf { it.first == revision }?.let { return it.second }
        val file = file(context).takeIf { it.length() > 0L } ?: return null
        val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            ?: return null
        // Recents and the pin request hand this bitmap over IPC, where a
        // 1024px raw bitmap is needlessly close to the transaction limit;
        // 512px is still sharper than either surface draws.
        val capped = if (decoded.width > 512) {
            Bitmap.createScaledBitmap(decoded, 512, 512, true)
        } else {
            decoded
        }
        cachedBitmap = revision to capped
        return capped
    }

    /**
     * Decodes a photo-picker result for the crop dialog, EXIF-aware on
     * API 28+ (mirroring SongEditStore's cover decode) and capped at
     * [MAX_SOURCE_PX] so a 50 MP pick never lands in memory whole.
     * Call off the main thread; null means the pick could not be read.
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
            // API 26–27: bounds first, power-of-two sample, no EXIF rotation.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) return@runCatching null
            var sample = 1
            while (longest / sample > MAX_SOURCE_PX) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }
    }.getOrNull()

    /** Renders the crop dialog's square [rect] of [source] to a stored-size bitmap. */
    fun renderCropped(source: Bitmap, rect: CustomLogoCropMath.SourceRect): Bitmap {
        val outSize = rect.size.coerceIn(MIN_STORED_PX, MAX_STORED_PX)
        val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
        val src = Rect(rect.left, rect.top, rect.left + rect.size, rect.top + rect.size)
        Canvas(out).drawBitmap(
            source,
            src,
            Rect(0, 0, outSize, outSize),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
        return out
    }

    fun pinSupported(context: Context): Boolean =
        ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    /**
     * Asks the launcher to pin a shortcut carrying the custom bitmap — the
     * only way a runtime image can sit on the home screen, since the
     * launcher icon itself is a manifest alias. The intent names
     * [MainActivity] explicitly: it is exported and singleTask, so an
     * explicit-component ACTION_MAIN resolves and lands in the running task
     * even though the MAIN/LAUNCHER filters live on the aliases (category
     * matching only applies to implicit intents). Returns whether the
     * request was sent; the launcher still shows its own confirmation, and
     * pinning again may add a second shortcut on some launchers.
     */
    fun requestPin(context: Context): Boolean {
        if (!pinSupported(context)) return false
        val bitmap = bitmap(context) ?: return false
        val intent = Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName(context, MainActivity::class.java))
            .addCategory(Intent.CATEGORY_LAUNCHER)
        val shortcut = ShortcutInfoCompat.Builder(context, "custom_logo")
            .setShortLabel(context.getString(R.string.app_name))
            .setIcon(IconCompat.createWithBitmap(bitmap))
            .setIntent(intent)
            .build()
        return runCatching {
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        }.getOrDefault(false)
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
        val clampedScale = max(scale, coverScale(imageWidth, imageHeight, viewportPx))
        return Transform(
            scale = clampedScale,
            offsetX = offsetX.coerceIn(viewportPx - imageWidth * clampedScale, 0f),
            offsetY = offsetY.coerceIn(viewportPx - imageHeight * clampedScale, 0f),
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
