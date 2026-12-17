package com.music.bitchord.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.music.bitchord.CustomLogoCropMath
import com.music.bitchord.R
import kotlin.math.roundToInt

/**
 * Square crop for a picked custom logo: drag to position, pinch to zoom.
 * [CustomLogoCropMath] keeps the image covering the square at all times, so
 * confirming always yields a full-bleed 1:1 region — the shape the tile,
 * the in-app branding and a pinned shortcut all draw. Cancelling leaves
 * whatever logo was there before untouched; nothing is written here.
 */
@Composable
fun CustomLogoCropDialog(
    source: Bitmap,
    onDismiss: () -> Unit,
    onConfirm: (CustomLogoCropMath.SourceRect) -> Unit,
) {
    var transform by remember(source) {
        mutableStateOf<CustomLogoCropMath.Transform?>(null)
    }
    var viewportPx by remember(source) { mutableStateOf(0f) }
    val density = LocalDensity.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_icon_custom_crop_title)) },
        text = {
            Column {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .pointerInput(source) {
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                val current = transform ?: return@detectTransformGestures
                                if (viewportPx <= 0f) return@detectTransformGestures
                                transform = CustomLogoCropMath.applyGesture(
                                    previous = current,
                                    imageWidth = source.width,
                                    imageHeight = source.height,
                                    viewportPx = viewportPx,
                                    panX = pan.x,
                                    panY = pan.y,
                                    zoom = zoom,
                                    centroidX = centroid.x,
                                    centroidY = centroid.y,
                                )
                            }
                        },
                ) {
                    val viewport = with(density) { maxWidth.toPx() }
                    androidx.compose.runtime.LaunchedEffect(viewport) {
                        viewportPx = viewport
                        // First measure (or a resize): reframe to cover, keeping
                        // any pan/zoom the listener already chose where it fits.
                        transform = transform?.let {
                            CustomLogoCropMath.clamp(
                                source.width, source.height, viewport,
                                it.scale, it.offsetX, it.offsetY,
                            )
                        } ?: CustomLogoCropMath.initial(source.width, source.height, viewport)
                    }
                    transform?.let { current ->
                        Image(
                            bitmap = source.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        current.offsetX.roundToInt(),
                                        current.offsetY.roundToInt(),
                                    )
                                }
                                .size(
                                    width = with(density) {
                                        (source.width * current.scale).toDp()
                                    },
                                    height = with(density) {
                                        (source.height * current.scale).toDp()
                                    },
                                ),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.app_icon_custom_crop_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = transform != null && viewportPx > 0f,
                onClick = {
                    val current = transform ?: return@TextButton
                    onConfirm(
                        CustomLogoCropMath.sourceRect(
                            source.width, source.height, viewportPx, current,
                        ),
                    )
                },
            ) {
                Text(stringResource(R.string.app_icon_custom_use))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
