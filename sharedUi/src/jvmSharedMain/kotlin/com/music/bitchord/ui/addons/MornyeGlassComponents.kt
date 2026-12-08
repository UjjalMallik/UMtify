package com.music.bitchord.ui.addons

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter

internal val GlassCardBg = Color(0xFF0A0A0E)
internal val GlassCardSurface = Color(0x14FFFFFF)
internal val GlassCardBorder = Color(0x24FFFFFF)
internal val GlassDivider = Color(0x18FFFFFF)
internal val GlassMutedText = Color(0x99FFFFFF)
internal val GlassSubtleText = Color(0xB8FFFFFF)
internal val ReadyGreen = Color(0xFF34D399)
internal val WarnAmber = Color(0xFFFBBF24)
internal val DisabledMuted = Color(0x66FFFFFF)

@Composable
internal fun MornyeSectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.1.sp,
            ),
            color = GlassMutedText,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = GlassSubtleText,
            )
        }
    }
}

@Composable
internal fun MornyeGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0x1AFFFFFF),
                        Color(0x0DFFFFFF),
                    ),
                ),
            )
            .border(
                width = 0.8.dp,
                color = GlassCardBorder,
                shape = shape,
            ),
        content = content,
    )
}

@Composable
internal fun MornyeGlassDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = 16.dp),
        thickness = 0.6.dp,
        color = GlassDivider,
    )
}

@Composable
internal fun MornyeExtensionIcon(
    name: String,
    iconUrl: String?,
    accentHex: Long,
    size: Dp = 42.dp,
    modifier: Modifier = Modifier,
) {
    val accent = remember(accentHex) { Color(accentHex or 0xFF000000L) }
    var imageFailed by remember(iconUrl) { mutableStateOf(false) }
    val monogram = remember(name) {
        name.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }
            .ifEmpty { "M" }
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(13.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        accent.copy(alpha = 0.28f),
                        accent.copy(alpha = 0.12f),
                    ),
                ),
            )
            .border(0.75.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(13.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (!iconUrl.isNullOrBlank() && !imageFailed) {
            AsyncImage(
                model = iconUrl,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(13.dp)),
                onState = { state ->
                    if (state is AsyncImagePainter.State.Error) {
                        imageFailed = true
                    }
                },
            )
        } else if (name.isNotBlank()) {
            Text(
                text = monogram,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.3.sp,
                ),
                color = Color.White,
                maxLines = 1,
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Extension,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
internal fun MornyeStatusBadge(
    status: MornyeExtensionStatus,
    label: String,
    modifier: Modifier = Modifier,
) {
    val (bg, fg) = when (status) {
        MornyeExtensionStatus.Ready -> ReadyGreen.copy(alpha = 0.16f) to ReadyGreen
        MornyeExtensionStatus.NeedsVerifying -> WarnAmber.copy(alpha = 0.16f) to WarnAmber
        MornyeExtensionStatus.NeedsSignIn -> WarnAmber.copy(alpha = 0.16f) to WarnAmber
        MornyeExtensionStatus.Disabled -> Color(0x14FFFFFF) to DisabledMuted
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(0.6.dp, fg.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MornyeGlassPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    accent: Color? = null,
    destructive: Boolean = false,
    padding: PaddingValues = PaddingValues(horizontal = 13.dp, vertical = 7.dp),
) {
    val tint = when {
        !enabled -> DisabledMuted
        destructive -> Color(0xFFFF6B6B)
        accent != null -> accent
        else -> Color.White
    }
    val container = when {
        !enabled -> Color(0x0DFFFFFF)
        destructive -> Color(0x1EFF6B6B)
        accent != null -> accent.copy(alpha = 0.18f)
        else -> Color(0x16FFFFFF)
    }
    val borderColor = when {
        !enabled -> Color(0x14FFFFFF)
        destructive -> Color(0x4DFF6B6B)
        accent != null -> accent.copy(alpha = 0.45f)
        else -> GlassCardBorder
    }
    Surface(
        modifier = modifier.clip(CircleShape),
        shape = CircleShape,
        color = container,
        border = BorderStroke(0.75.dp, borderColor),
        onClick = { if (enabled) onClick() },
        enabled = enabled,
    ) {
        Row(
            modifier = Modifier.padding(padding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(15.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = tint,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun MornyeSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    Switch(
        modifier = modifier,
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = accent.copy(alpha = 0.85f),
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = Color(0xCCFFFFFF),
            uncheckedTrackColor = Color(0x26FFFFFF),
            uncheckedBorderColor = Color(0x33FFFFFF),
        ),
    )
}

@Composable
internal fun MornyeGlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0x14FFFFFF))
            .border(0.75.dp, GlassCardBorder, shape)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = DisabledMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                textStyle = TextStyle(
                    color = Color.White,
                    fontSize = 14.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}
