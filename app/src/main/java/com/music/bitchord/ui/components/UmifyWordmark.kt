package com.music.bitchord.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.CustomAppLogo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.music.bitchord.R

/**
 * The brand as it spells itself, wherever a slot is too wide for just a mark.
 *
 * The asset is pure white with the lettering carried in its alpha channel, so a
 * tint recolours it without touching the shape and [color] is free to be
 * whatever the surface needs. Only the height is ever given: the 800×275 ratio
 * is applied here, so no caller has to remember it and none can stretch the word.
 */
@Composable
fun UmifyWordmark(
    height: Dp,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    Image(
        painter = painterResource(R.drawable.ic_umtify_wordmark),
        contentDescription = stringResource(R.string.app_name),
        colorFilter = ColorFilter.tint(color),
        contentScale = ContentScale.FillHeight,
        modifier = modifier.height(height).aspectRatio(WORDMARK_ASPECT),
    )
}

private const val WORDMARK_ASPECT = 800f / 275f

/**
 * The in-app brand lockup: the listener's custom logo, when one is selected,
 * as a square mark beside the wordmark; the wordmark alone otherwise. This
 * is the branding a custom logo can actually drive — the launcher icon is a
 * manifest alias no runtime bitmap can replace (see CustomAppLogo) — so
 * every header/footer that spells the brand goes through here and they all
 * change together the moment the logo is picked, replaced or removed.
 */
@Composable
fun UmifyBrand(
    height: Dp,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    val custom by CustomAppLogo.state
        .collectAsStateWithLifecycle()
    var loadFailed by remember(custom.revision) { mutableStateOf(false) }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (custom.selected && !loadFailed) {
            val file = CustomAppLogo.currentFile()
            if (file != null) {
                AsyncImage(
                    // Revision in the cache keys beats Coil's path-keyed cache
                    // after a replace writes the same fixed file.
                    model = coil3.request.ImageRequest.Builder(LocalContext.current)
                        .data(file)
                        .memoryCacheKey("custom_logo_${custom.revision}")
                        .diskCacheKey("custom_logo_${custom.revision}")
                        .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = { loadFailed = true },
                    modifier = Modifier
                        .size(height)
                        .clip(RoundedCornerShape(height / 4)),
                )
                Spacer(
                    Modifier.width(height / 3),
                )
            }
        }
        UmifyWordmark(height = height, color = color)
    }
}
