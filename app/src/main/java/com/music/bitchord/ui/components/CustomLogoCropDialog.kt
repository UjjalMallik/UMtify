package com.music.bitchord.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.music.bitchord.CustomLogoCropMath
import com.music.bitchord.R

/**
 * Square crop for a picked custom logo: drag to position, pinch or slide to zoom.
 * [CustomLogoCropMath] keeps the image covering the square at all times, so
 * confirming always yields a full-bleed 1:1 region for in-app branding.
 * Cancelling leaves whatever logo was there before untouched; nothing is
 * written here.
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
    var viewportPx by remember(source) { mutableFloatStateOf(0f) }
    val imageBitmap = remember(source) { source.asImageBitmap() }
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
                    LaunchedEffect(viewport) {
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
                        // wrapContentSize(unbounded = true) prevents BoxWithConstraints
                        // from clamping a tall portrait or wide landscape image down to
                        // the 1:1 viewport size before graphicsLayer scales it.
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .wrapContentSize(align = Alignment.TopStart, unbounded = true)
                                .size(
                                    width = with(density) { source.width.toDp() },
                                    height = with(density) { source.height.toDp() },
                                )
                                .graphicsLayer {
                                    transformOrigin = TransformOrigin(0f, 0f)
                                    scaleX = current.scale
                                    scaleY = current.scale
                                    translationX = current.offsetX
                                    translationY = current.offsetY
                                },
                        )
                    }
                }
                val coverScale = if (viewportPx > 0f) {
                    CustomLogoCropMath.coverScale(source.width, source.height, viewportPx)
                } else {
                    1f
                }
                val zoomFactor = if (transform != null && coverScale > 0f) {
                    (transform!!.scale / coverScale).coerceIn(1f, CustomLogoCropMath.MAX_ZOOM)
                } else {
                    1f
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.app_icon_custom_crop_zoom),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = zoomFactor,
                        onValueChange = { newZoom ->
                            val current = transform ?: return@Slider
                            if (viewportPx <= 0f) return@Slider
                            transform = CustomLogoCropMath.zoomTo(
                                previous = current,
                                imageWidth = source.width,
                                imageHeight = source.height,
                                viewportPx = viewportPx,
                                zoomFactor = newZoom,
                            )
                        },
                        valueRange = 1f..CustomLogoCropMath.MAX_ZOOM,
                        enabled = transform != null && viewportPx > 0f,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = transform != null && viewportPx > 0f,
                        onClick = {
                            if (viewportPx > 0f) {
                                transform = CustomLogoCropMath.initial(
                                    source.width, source.height, viewportPx,
                                )
                            }
                        },
                    ) {
                        Text(stringResource(R.string.app_icon_custom_crop_reset))
                    }
                }
                Text(
                    text = stringResource(R.string.app_icon_custom_crop_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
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
