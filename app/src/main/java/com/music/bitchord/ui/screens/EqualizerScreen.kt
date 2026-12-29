package com.music.bitchord.ui.screens

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.EqualizerMode
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.EqCurve
import com.music.bitchord.playback.EqLayout
import com.music.bitchord.playback.EqualizerPreset
import com.music.bitchord.playback.Surround3dMode
import com.music.bitchord.playback.audio.BitPerfectMode
import com.music.bitchord.playback.manualCurve
import com.music.bitchord.playback.peqCurve
import com.music.bitchord.playback.responseCurveDb
import com.music.bitchord.playback.toneCurve
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * The curve as actually applied: band response plus the total headroom
 * offset (automatic make-up + this mode's user preamp, [offsetDb]),
 * exactly what the DSP sums. Flat bands with no preamp sit on the 0 dB
 * line; a boosted curve sits lower by its make-up, and the header
 * names that offset instead of leaving the shift unexplained.
 */
@Composable
private fun FrequencyResponseCard(response: List<Float>, enabled: Boolean, offsetDb: Float) {
    val primary = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val labels = listOf("+12 dB", "+6 dB", "0 dB", "−6 dB", "−12 dB")
    val animated = response.mapIndexed { index, value ->
        animateFloatAsState(
            targetValue = value.coerceIn(-12f, 12f),
            animationSpec = tween(110),
            label = "eqResponse$index",
        ).value
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = GROUP_INSET)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f), RoundedCornerShape(22.dp))
            .padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.equalizer_frequency_response),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (abs(offsetDb) >= 0.05f) {
                Text(
                    "${if (offsetDb > 0f) "+" else ""}${"%.1f".format(Locale.ROOT, offsetDb)} dB",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                if (enabled) stringResource(R.string.equalizer_live_float_dsp) else stringResource(R.string.equalizer_bypassed),
                style = MaterialTheme.typography.labelSmall,
                color = primary.copy(alpha = if (enabled) 1f else 0.55f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().height(126.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.width(42.dp).height(104.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                labels.forEach {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize * 0.78f),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Canvas(Modifier.weight(1f).height(112.dp)) {
                val left = 2.dp.toPx()
                val right = size.width - 2.dp.toPx()
                val top = 4.dp.toPx()
                val bottom = size.height - 4.dp.toPx()
                val plotHeight = bottom - top
                for (line in 0..4) {
                    val y = top + plotHeight * line / 4f
                    // The 0 dB line (line 2) is the reference the whole
                    // graph is read against; draw it up from the grid.
                    drawLine(
                        if (line == 2) grid.copy(alpha = 0.45f) else grid,
                        Offset(left, y),
                        Offset(right, y),
                        if (line == 2) 1.5.dp.toPx() else 1.dp.toPx(),
                    )
                }
                val zeroY = top + plotHeight / 2f
                if (animated.size >= 2) {
                    val points = animated.mapIndexed { index, value ->
                        Offset(
                            x = left + (right - left) * index / (animated.size - 1),
                            y = top + (12f - value) / 24f * plotHeight,
                        )
                    }
                    val curve = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        for (index in 0 until points.lastIndex) {
                            val start = points[index]
                            val end = points[index + 1]
                            val handle = (end.x - start.x) * 0.36f
                            cubicTo(start.x + handle, start.y, end.x - handle, end.y, end.x, end.y)
                        }
                    }
                    // Fill to the 0 dB line, not the floor: the shaded
                    // area is the deviation from flat, so a flat curve
                    // shades nothing and a cut shades below the line.
                    val fill = Path().apply {
                        addPath(curve)
                        lineTo(points.last().x, zeroY)
                        lineTo(points.first().x, zeroY)
                        close()
                    }
                    drawPath(
                        fill,
                        Brush.verticalGradient(
                            listOf(primary.copy(alpha = 0.28f), primary.copy(alpha = 0.015f)),
                            startY = top,
                            endY = bottom,
                        ),
                    )
                    drawPath(
                        curve,
                        color = primary.copy(alpha = if (enabled) 1f else 0.45f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx()),
                    )
                }
            }
        }
        // Labels at their true log positions: the samples span
        // 20 Hz-20 kHz, so evenly spaced labels put "1kHz" under
        // ~630 Hz and a 1 kHz peak read as ~1.4 kHz.
        BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 42.dp)) {
            val plotWidth = maxWidth
            listOf(
                60f to "60Hz", 150f to "150Hz", 400f to "400Hz",
                1_000f to "1kHz", 2_500f to "2.5kHz", 6_000f to "6kHz",
                14_000f to "14kHz",
            ).forEach { (hz, label) ->
                val fraction = (ln(hz / 20f) / ln(1_000f)).coerceIn(0f, 1f)
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize * 0.78f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.offset(
                        x = (plotWidth * fraction - 14.dp).coerceIn(0.dp, plotWidth - 28.dp),
                    ),
                )
            }
        }
    }
}

@Composable
private fun PresetQuickChips(
    selected: EqualizerPreset,
    enabled: Boolean,
    onSelect: (EqualizerPreset) -> Unit,
) {
    val quick = listOf(
        EqualizerPreset.FLAT,
        EqualizerPreset.HARMAN_TARGET_IEM,
        EqualizerPreset.STUDIO_MASTER,
        EqualizerPreset.POP_BOLLYWOOD,
        EqualizerPreset.PUNJABI_HIP_HOP,
        EqualizerPreset.EDM_CLUB_BASS,
        EqualizerPreset.ROCK,
        EqualizerPreset.CLASSICAL,
        EqualizerPreset.JAZZ,
        EqualizerPreset.LATE_NIGHT_LOW_VOLUME,
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = GROUP_INSET, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        quick.forEach { preset ->
            Text(
                text = preset.displayName,
                modifier = Modifier
                    .background(
                        if (selected == preset) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        RoundedCornerShape(50),
                    )
                    .clickable(enabled = enabled) { onSelect(preset) }
                    .padding(horizontal = 13.dp, vertical = 9.dp),
                style = MaterialTheme.typography.labelMedium,
                color = if (selected == preset) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PreampControl(value: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = ROW_INSET, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.equalizer_preamp_headroom), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            Text(
                "${if (value > 0f) "+" else ""}${"%.1f".format(Locale.ROOT, value)} dB",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(stringResource(R.string.equalizer_preamp_ceiling), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = value,
            // 0.1 dB steps with a detent at zero, so flat is reachable
            // by drag; the setter itself stays exact for AutoEQ values.
            onValueChange = { raw ->
                onChange(if (abs(raw) < 0.15f) 0f else (raw * 10f).roundToInt() / 10f)
            },
            valueRange = -24f..12f,
            enabled = enabled,
        )
    }
}

/**
 * The app's own equaliser, in the two shapes people have already been taught to
 * read one in.
 *
 * **Dynamic** is a tone pad: one puck over a dot grid, tilting the spectrum
 * left-to-right and shaping the middle of it bottom-to-top, with Broad and
 * Focused choosing how wide each move is. Two numbers and a puck, for the
 * majority of people who want it warmer or brighter and have no interest in
 * which decibel went where.
 *
 * **Manual** is the seven-band graphic equaliser, with a preset list over it.
 *
 * **PEQ** is full parametric EQ: 1-20 free bands, named profiles, and
 * AutoEQ/JSON import-export (see [PeqSection]).
 *
 * Both drive the same filters — see [EqLayout] — so the tab is a way of
 * describing a curve rather than a different piece of audio machinery, and
 * switching between them glides rather than clicks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // PEQ profile/presets parse deferred at startup; opening EQ waits
    // for that one parse instead of flashing flat bands.
    remember { AppSettings.ensureDeferredSettingsLoaded(); true }
    val sessionId by AppSettings.audioSessionId.collectAsStateWithLifecycle()
    val enabled by AppSettings.equalizerEnabled.collectAsStateWithLifecycle()
    val mode by AppSettings.equalizerMode.collectAsStateWithLifecycle()
    val toneX by AppSettings.equalizerToneX.collectAsStateWithLifecycle()
    val toneY by AppSettings.equalizerToneY.collectAsStateWithLifecycle()
    val focused by AppSettings.equalizerFocused.collectAsStateWithLifecycle()
    val balance by AppSettings.equalizerBalance.collectAsStateWithLifecycle()
    val preampDb by AppSettings.equalizerPreampDb.collectAsStateWithLifecycle()
    val bands by AppSettings.equalizerBands.collectAsStateWithLifecycle()
    val peqBands by AppSettings.peqBands.collectAsStateWithLifecycle()
    val peqAutoMakeup by AppSettings.peqAutoMakeup.collectAsStateWithLifecycle()
    val preset by AppSettings.equalizerPreset.collectAsStateWithLifecycle()
    val savedPreset by AppSettings.savedEqualizerPreset.collectAsStateWithLifecycle()
    val surround3d by AppSettings.surround3d.collectAsStateWithLifecycle()
    val surround3dStrength by AppSettings.surround3dStrength.collectAsStateWithLifecycle()
    val surround3dMode by AppSettings.surround3dMode.collectAsStateWithLifecycle()
    val surround3dCenterAnchor by AppSettings.surround3dCenterAnchor.collectAsStateWithLifecycle()
    val surround3dSpeedSeconds by AppSettings.surround3dSpeedSeconds.collectAsStateWithLifecycle()
    val bitPerfectMode by AppSettings.bitPerfectMode.collectAsStateWithLifecycle()
    val disableDspOnPhoneSpeaker by AppSettings.disableDspOnPhoneSpeaker.collectAsStateWithLifecycle()
    val outputStatus by AudioOutputStatus.current.collectAsStateWithLifecycle()
    val playingFormat by NerdStats.current.collectAsStateWithLifecycle()

    val haptics = rememberHaptics()
    var pickingPreset by remember { mutableStateOf(false) }

    // Leaving the screen must not lose the tail of a drag: PEQ band
    // edits persist debounced, and the 3D sliders persist on release.
    // Flows are the source of truth, so flush from them directly.
    DisposableEffect(Unit) {
        onDispose {
            AppSettings.flushPeqPersist()
            AppSettings.setSurround3dStrength(AppSettings.surround3dStrength.value)
            AppSettings.setSurround3dSpeedSeconds(AppSettings.surround3dSpeedSeconds.value)
        }
    }

    // Flat bands under a nonzero preamp are not the Flat reference:
    // don't highlight Flat (chip, sheet, preset row) until both are 0.
    val displayedPreset = if (preset == EqualizerPreset.FLAT && abs(preampDb) >= 0.05f) {
        EqualizerPreset.CUSTOM
    } else {
        preset
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsGroup(
            footer = stringResource(R.string.equalizer_footer),
            topSpacing = 8.dp,
        ) {
            SettingsRow(
                icon = Icons.Rounded.Tune,
                title = stringResource(R.string.equalizer),
                trailing = {
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                            AppSettings.setEqualizerEnabled(it)
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            checkedBorderColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                },
                onClick = {
                    haptics.play(if (!enabled) Haptic.ToggleOn else Haptic.ToggleOff)
                    AppSettings.setEqualizerEnabled(!enabled)
                },
            )
        }

        // Off, the whole apparatus below reads as unavailable rather than
        // merely idle. Each control is told so itself rather than having its
        // touches swallowed by a layer above: the pad and the faders all claim
        // the gesture with `awaitFirstDown(requireUnconsumed = false)` — they
        // have to, or the scrolling page would steal every vertical drag — so
        // an ancestor's consumption never reaches them. Consuming on the
        // Initial pass to force it took the page's own scrolling down too.
        val settingsAlpha by animateFloatAsState(
            // PEQ profile management stays usable (and undimmed) with EQ
            // off; PeqSection dims its own editing groups instead.
            targetValue = if (enabled || mode == EqualizerMode.PEQ) 1f else 0.38f,
            animationSpec = tween(220),
            label = "equalizerEnabled",
        )
        Column(modifier = Modifier.graphicsLayer { alpha = settingsAlpha }) {
            Spacer(Modifier.height(18.dp))
            // Curve math off the main thread: peqCurve walks up to 20
            // bands and responseCurveDb samples the cascade, and this
            // recomposes on any settings change on the page (every tone
            // pad or fader drag frame included). The previous curve
            // stays on screen while the next one is computed, and the
            // card's own tween smooths the step. The PEQ tab has its
            // own truthful 20 Hz-20 kHz / +-15 dB graph, so no curve
            // is computed for this 60Hz-14kHz / +-12 dB card there.
            val responseState by produceState<Pair<EqCurve, List<Float>>>(
                initialValue = EqCurve.FLAT to emptyList(),
                mode, toneX, toneY, focused, bands, peqBands, peqAutoMakeup, preampDb,
            ) {
                if (mode == EqualizerMode.PEQ) return@produceState
                value = withContext(Dispatchers.Default) {
                    val curve = when (mode) {
                        EqualizerMode.DYNAMIC -> toneCurve(toneX, toneY, focused)
                        EqualizerMode.MANUAL -> manualCurve(bands)
                        EqualizerMode.PEQ -> peqCurve(peqBands, peqAutoMakeup)
                    }
                    curve to responseCurveDb(curve, preampDb)
                }
            }
            val (response, responsePoints) = responseState
            if (mode != EqualizerMode.PEQ) {
                FrequencyResponseCard(
                    responsePoints,
                    enabled,
                    offsetDb = response.preampDb + preampDb,
                )
            }
            if (mode != EqualizerMode.PEQ) {
                PresetQuickChips(
                    selected = displayedPreset,
                    onSelect = { AppSettings.setEqualizerPreset(it) },
                    enabled = enabled,
                )
            }
            SegmentedControl(
                options = EqualizerMode.entries.map { it.localizedLabel() },
                selectedIndex = EqualizerMode.entries.indexOf(mode),
                onSelect = { AppSettings.setEqualizerMode(EqualizerMode.entries[it]) },
                // Always switchable: with EQ off the PEQ tab's profile
                // management stays usable, and voicing a tab before
                // switching it on is legitimate. The controls below
                // still dim/disable with the master switch.
                enabled = true,
                modifier = Modifier.padding(horizontal = GROUP_INSET),
            )

            when (mode) {
                EqualizerMode.DYNAMIC -> {
                    SettingsGroup(
                        header = stringResource(R.string.equalizer_tone),
                        footer = stringResource(
                            if (focused) R.string.equalizer_focused_footer else R.string.equalizer_broad_footer,
                        ),
                    ) {
                        TonePad(
                            x = toneX,
                            y = toneY,
                            onChange = { newX, newY -> AppSettings.setEqualizerTone(newX, newY) },
                            enabled = enabled,
                        )
                        ToneReadout(x = toneX, y = toneY)
                        RowDivider()
                        ChoiceRow(
                            label = stringResource(R.string.equalizer_broad),
                            selected = !focused,
                            onClick = { AppSettings.setEqualizerFocused(false) },
                            enabled = enabled,
                        )
                        RowDivider()
                        ChoiceRow(
                            label = stringResource(R.string.equalizer_focused),
                            selected = focused,
                            onClick = { AppSettings.setEqualizerFocused(true) },
                            enabled = enabled,
                        )
                    }
                }

                EqualizerMode.MANUAL -> {
                    SettingsGroup {
                        SettingsRow(
                            icon = Icons.Rounded.GraphicEq,
                            title = stringResource(R.string.equalizer_preset),
                            value = displayedPreset.displayName,
                            onClick = { pickingPreset = true },
                            enabled = enabled,
                        )
                    }
                    SettingsGroup(
                        header = stringResource(R.string.equalizer_bands),
                        footer = stringResource(R.string.equalizer_bands_footer),
                    ) {
                        BandSliders(
                            bands = bands,
                            onChange = { AppSettings.setEqualizerBands(it) },
                            enabled = enabled,
                        )
                        RowDivider()
                        SettingsRow(
                            icon = Icons.Rounded.Check,
                            title = stringResource(R.string.equalizer_save_custom_preset),
                            subtitle = if (savedPreset != null) {
                                stringResource(R.string.equalizer_custom_curve_saved)
                            } else {
                                stringResource(R.string.equalizer_save_custom_subtitle)
                            },
                            onClick = {
                                AppSettings.saveEqualizerCustomPreset()
                                haptics.play(Haptic.Select)
                            },
                            enabled = enabled,
                        )
                        RowDivider()
                        DestructiveRow(
                            label = stringResource(R.string.equalizer_reset),
                            enabled = enabled,
                        ) {
                            haptics.play(Haptic.Select)
                            AppSettings.setEqualizerPreset(EqualizerPreset.FLAT)
                        }
                    }
                }

                EqualizerMode.PEQ -> {
                    PeqSection(enabled = enabled)
                }
            }

            SettingsGroup(
                header = stringResource(R.string.equalizer_preamp_headroom),
                footer = stringResource(R.string.equalizer_preamp_footer),
            ) {
                PreampControl(
                    value = preampDb,
                    enabled = enabled,
                    onChange = AppSettings::setEqualizerPreampDb,
                )
            }

            SettingsGroup(
                header = stringResource(R.string.equalizer_balance),
                footer = stringResource(R.string.equalizer_balance_footer),
            ) {
                BalanceControl(
                    balance = balance,
                    onChange = { AppSettings.setEqualizerBalance(it) },
                    enabled = enabled,
                )
            }

        }

        // 3D Surround is its own Float32 DSP stage, not part of the
        // equaliser: it lives outside the dimmed EQ block above and
        // every control in the group — toggle, mode, intensity, centre
        // anchor — stays usable with the EQ master off. Mode, intensity
        // and anchor are shown whether or not the effect is on, so it
        // can be voiced before it is switched on.
        //
        // The subtitle says when the switch is on but the effect is
        // not actually running (speaker bypass, mono, Bit-Perfect,
        // Atmos, offload) rather than claiming the mode is active.
        // Mono/Atmos come from the playing track's measured format;
        // Atmos only counts where Dolby's own decoder renders it —
        // elsewhere this chain is part of how the track is heard.
        val surroundPausedSubtitle = when {
            !surround3d -> null
            BitPerfectMode.isEffective(
                bitPerfectMode = bitPerfectMode,
                disableDspOnPhoneSpeaker = disableDspOnPhoneSpeaker,
                isBuiltInSpeaker = outputStatus.isBuiltInSpeaker,
            ) -> stringResource(R.string.equalizer_3d_surround_paused_bit_perfect)
            disableDspOnPhoneSpeaker && outputStatus.isBuiltInSpeaker ->
                stringResource(R.string.equalizer_3d_surround_paused_speaker)
            !outputStatus.dspAvailable ->
                stringResource(R.string.equalizer_3d_surround_paused_offload)
            playingFormat?.channels == 1 ->
                stringResource(R.string.equalizer_3d_surround_paused_mono)
            playingFormat?.isDolbyAtmos == true && DeviceCodecs.playsDolbyAtmos ->
                stringResource(R.string.equalizer_3d_surround_paused_atmos)
            else -> null
        }
        SettingsGroup(
            header = stringResource(R.string.equalizer_3d_surround),
            footer = stringResource(R.string.equalizer_3d_surround_footer),
        ) {
            SettingsRow(
                icon = Icons.Rounded.Waves,
                title = stringResource(R.string.equalizer_3d_surround),
                subtitle = surroundPausedSubtitle ?: if (surround3d) {
                    stringResource(
                        R.string.equalizer_3d_surround_on,
                        surround3dMode.localizedLabel(),
                        (surround3dStrength / 10f).roundToInt(),
                    )
                } else {
                    stringResource(R.string.equalizer_3d_surround_off)
                },
                trailing = {
                    Switch(
                        checked = surround3d,
                        onCheckedChange = {
                            haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                            AppSettings.setSurround3d(it)
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            checkedBorderColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                },
                onClick = {
                    haptics.play(if (!surround3d) Haptic.ToggleOn else Haptic.ToggleOff)
                    AppSettings.setSurround3d(!surround3d)
                },
            )
            RowDivider()
            SurroundModeChips(
                selected = surround3dMode,
                onSelect = { AppSettings.setSurround3dMode(it) },
            )
            Text(
                text = surround3dMode.localizedDescription(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = ROW_INSET, vertical = 4.dp),
            )
            RowDivider()
            SurroundStrengthControl(
                strength = surround3dStrength,
                onLiveChange = { AppSettings.setSurround3dStrength(it, persist = false) },
                onPersist = { AppSettings.setSurround3dStrength(it) },
            )
            if (surround3dMode.isMoving) {
                RowDivider()
                SurroundSpeedControl(
                    speedSeconds = surround3dSpeedSeconds,
                    onLiveChange = { AppSettings.setSurround3dSpeedSeconds(it, persist = false) },
                    onPersist = { AppSettings.setSurround3dSpeedSeconds(it) },
                )
            }
            RowDivider()
            SettingsRow(
                icon = Icons.Rounded.Waves,
                title = stringResource(R.string.equalizer_3d_surround_center_anchor),
                subtitle = stringResource(
                    R.string.equalizer_3d_surround_center_anchor_subtitle,
                ),
                trailing = {
                    Switch(
                        checked = surround3dCenterAnchor,
                        onCheckedChange = {
                            haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                            AppSettings.setSurround3dCenterAnchor(it)
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            checkedBorderColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                },
                onClick = {
                    haptics.play(
                        if (!surround3dCenterAnchor) Haptic.ToggleOn else Haptic.ToggleOff,
                    )
                    AppSettings.setSurround3dCenterAnchor(!surround3dCenterAnchor)
                },
            )
        }

        // A stream that never gets decoded to linear PCM — a passthrough or
        // offload bitstream — reaches the output as the bytes it arrived
        // as, and there is no sample for a filter to touch. Said plainly
        // here rather than left as a dead control, because the alternative
        // is a screen that responds to every touch and changes no sound.
        // Outside the dimmed EQ block: it silences 3D Surround too.
        //
        // This tested `actualEncoding == ENCODING_PCM_FLOAT` for a long
        // while, which was true of the old pipeline and has been wrong
        // since the DSP chain moved upstream into [PrecisionAudioSink].
        // Float output does not affect the equaliser at all; it only drops
        // Media3's *own* processors, which is a claim about silence
        // skipping and belongs on that setting, not this screen.
        if (!outputStatus.dspAvailable) {
            SettingsGroup(footer = stringResource(R.string.equalizer_bitstream_footer)) {
                SettingsRow(
                    icon = Icons.Rounded.Warning,
                    title = stringResource(R.string.equalizer_bitstream_title),
                    subtitle = stringResource(R.string.equalizer_bitstream_subtitle),
                )
            }
        }

        // Outside the dimmed block on purpose: the device's own panel works
        // whether or not ours is switched on, and greying out a route to
        // somebody else's equaliser would be claiming ground we do not hold.
        SettingsGroup(footer = stringResource(R.string.system_equalizer_footer)) {
            SettingsRow(
                icon = Icons.Rounded.GraphicEq,
                title = stringResource(R.string.system_equalizer),
                subtitle = stringResource(R.string.system_equalizer_subtitle),
                onClick = { openEqualizer(context, sessionId) },
            )
        }

        Spacer(Modifier.height(32.dp))
    }

    if (pickingPreset) {
        ModalBottomSheet(
            onDismissRequest = { pickingPreset = false },
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            PresetSheet(
                selected = displayedPreset,
                hasSavedCustom = savedPreset != null,
                savedCustomSelected = savedPreset?.let { saved ->
                    saved.size == bands.size &&
                        saved.indices.all { abs(saved[it] - bands[it]) < 0.05f }
                } == true,
                onSaveCustom = {
                    AppSettings.saveEqualizerCustomPreset()
                    pickingPreset = false
                },
                onSelect = {
                    if (it == EqualizerPreset.CUSTOM) {
                        AppSettings.applySavedEqualizerPreset()
                    } else {
                        AppSettings.setEqualizerPreset(it)
                    }
                    pickingPreset = false
                },
            )
        }
    }
}

// ---- Tone pad --------------------------------------------------------------

/**
 * The dot grid and its puck.
 *
 * Drawn rather than composed: eleven by eleven is 121 dots, and 121 layout
 * nodes re-measured on every frame of a drag is a stutter on the exact gesture
 * that has to feel direct. One [Canvas] redraws them for the cost of the
 * circles themselves.
 *
 * The puck snaps to whole steps as the finger moves, with a tick at each one,
 * and springs between them rather than teleporting — a control that jumps
 * between dots reads as the touch being dropped, and the spring is what says it
 * was caught.
 */
@Composable
private fun TonePad(
    x: Int,
    y: Int,
    enabled: Boolean,
    onChange: (Int, Int) -> Unit,
) {
    val haptics = rememberHaptics()
    val dotColor = MaterialTheme.colorScheme.onSurfaceVariant
    val puckColor = MaterialTheme.colorScheme.background
    val puckRingColor = MaterialTheme.colorScheme.primary
    val shadowColor = Color.Black.copy(alpha = 0.16f)
    val steps = EqLayout.TONE_STEPS

    // The gesture block below is keyed on something that never changes, so it is
    // started once and captures whatever was in scope then. Read through these
    // and a second gesture begins from where the puck actually is, rather than
    // from where it was the first time this screen composed.
    val latestX by rememberUpdatedState(x)
    val latestY by rememberUpdatedState(y)
    val currentOnChange by rememberUpdatedState(onChange)

    // Spring, not tween: the puck has to keep up with a fast drag and still
    // settle rather than arrive and stop dead.
    val animatedX by animateFloatAsState(
        targetValue = x.toFloat(),
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessHigh),
        label = "tonePadX",
    )
    val animatedY by animateFloatAsState(
        targetValue = y.toFloat(),
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessHigh),
        label = "tonePadY",
    )

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ROW_INSET, vertical = 18.dp)
            .height(PAD_HEIGHT)
            .pointerInput(steps, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    // Claimed on the way down, before the scrolling parent gets
                    // to count this as the start of a fling. Everything in this
                    // screen scrolls; a pad that only took the gesture once it
                    // had moved would lose every vertical drag to the page.
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    var lastX = latestX
                    var lastY = latestY
                    fun report(offset: Offset) {
                        val (newX, newY) = stepAt(offset, size.toSize(), PUCK_RADIUS.toPx(), steps)
                        if (newX != lastX || newY != lastY) {
                            lastX = newX
                            lastY = newY
                            haptics.play(Haptic.Tick)
                            currentOnChange(newX, newY)
                        }
                    }
                    report(down.position)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        if (change.positionChanged()) {
                            change.consume()
                            report(change.position)
                        }
                    }
                }
            },
    ) {
        val inset = PUCK_RADIUS.toPx()
        val usableWidth = size.width - inset * 2
        val usableHeight = size.height - inset * 2
        val columns = steps * 2
        val dotRadius = DOT_RADIUS.toPx()

        for (column in 0..columns) {
            for (row in 0..columns) {
                // The row and column through dead centre are drawn up, so the
                // origin is findable without a reading — the same job the
                // detent does on a balance slider.
                val onAxis = column == steps || row == steps
                drawCircle(
                    color = dotColor.copy(alpha = if (onAxis) 0.55f else 0.3f),
                    radius = dotRadius,
                    center = Offset(
                        inset + usableWidth * column / columns,
                        inset + usableHeight * row / columns,
                    ),
                )
            }
        }

        val puckCentre = Offset(
            inset + usableWidth * (animatedX + steps) / columns,
            inset + usableHeight * (steps - animatedY) / columns,
        )
        // Three soft rings instead of a blur: a real shadow pass on a view this
        // small costs more than the circles it would be shading.
        for (ring in 3 downTo 1) {
            drawCircle(
                color = shadowColor.copy(alpha = shadowColor.alpha / ring),
                radius = inset + ring * 2f,
                center = puckCentre.copy(y = puckCentre.y + ring),
            )
        }
        drawCircle(color = puckColor, radius = inset, center = puckCentre)
        // Ring + centre dot: the puck is background-coloured on a
        // near-background card, so without them it reads as a hole in
        // the dot grid rather than the control.
        drawCircle(
            color = puckRingColor,
            radius = inset - 1.dp.toPx(),
            center = puckCentre,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
        )
        drawCircle(color = puckRingColor, radius = 3.dp.toPx(), center = puckCentre)
    }
}

/** Which step the finger is over, clamped to the grid. */
private fun stepAt(offset: Offset, size: Size, inset: Float, steps: Int): Pair<Int, Int> {
    val usableWidth = (size.width - inset * 2).coerceAtLeast(1f)
    val usableHeight = (size.height - inset * 2).coerceAtLeast(1f)
    val fractionX = ((offset.x - inset) / usableWidth).coerceIn(0f, 1f)
    val fractionY = ((offset.y - inset) / usableHeight).coerceIn(0f, 1f)
    val x = (fractionX * steps * 2).roundToInt() - steps
    // Screen coordinates grow downwards and the control does not: up is more.
    val y = steps - (fractionY * steps * 2).roundToInt()
    return x to y
}

/** The two numbers under the pad: how far it is tilted, and how far contoured. */
@Composable
private fun ToneReadout(x: Int, y: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Waves,
            contentDescription = stringResource(R.string.equalizer_tilt),
            tint = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = signed(x),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.width(22.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ShowChart,
            contentDescription = stringResource(R.string.equalizer_contour),
            tint = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = signed(y),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** Zero has no sign; anything else wears one, so the direction reads at a glance. */
private fun signed(value: Int): String = if (value > 0) "+$value" else value.toString()

/** A row that is one of a set, ticked when it is the one in force. */
@Composable
private fun ChoiceRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val haptics = rememberHaptics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) {
                if (!selected) {
                    haptics.play(Haptic.Select)
                    onClick()
                }
            }
            .padding(horizontal = ROW_INSET, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = stringResource(R.string.selected),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

// ---- Manual bands ----------------------------------------------------------

/**
 * Seven vertical faders, drawn.
 *
 * Material's `Slider` rotated a quarter turn keeps its horizontal touch
 * geometry and its horizontal thumb, which is why every Compose equaliser built
 * that way feels wrong under the finger. These are a track, a fill and a knob
 * on a canvas, taking the gesture on first touch the way [TonePad] does.
 *
 * The fill runs from the centre rather than the bottom because the value it is
 * showing is signed: a band at −6 dB and a band at +6 dB are equal and opposite,
 * and a bar growing from the floor would draw them as a short one and a tall
 * one.
 */
@Composable
private fun BandSliders(
    bands: List<Float>,
    enabled: Boolean,
    onChange: (List<Float>) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ROW_INSET - 4.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        EqLayout.MANUAL_BANDS_HZ.forEachIndexed { index, hz ->
            val value = bands.getOrElse(index) { 0f }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "${formatGain(value)} dB",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (abs(value) < 0.05f) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    maxLines = 1,
                )
                Spacer(Modifier.height(8.dp))
                BandFader(
                    enabled = enabled,
                    value = value,
                    onChange = { updated ->
                        onChange(bands.toMutableList().also { it[index] = updated })
                    },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = formatFrequency(hz),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun BandFader(
    value: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    val haptics = rememberHaptics()
    val trackColor = MaterialTheme.colorScheme.outline
    val fillColor = MaterialTheme.colorScheme.primary
    val knobColor = MaterialTheme.colorScheme.background
    val range = EqLayout.MANUAL_RANGE_DB
    // See [TonePad]: the gesture block outlives the composition that made it.
    // [onChange] too, and that one matters most: the caller's lambda closes
    // over the whole band list, so a stale copy writes every *other* band
    // back to whatever it was when this fader first composed.
    val latest by rememberUpdatedState(value)
    val currentOnChange by rememberUpdatedState(onChange)

    Canvas(
        modifier = Modifier
            .width(FADER_WIDTH)
            .height(FADER_HEIGHT)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    var last = latest
                    fun report(offset: Offset) {
                        val inset = KNOB_RADIUS.toPx()
                        val usable = (size.height - inset * 2).coerceAtLeast(1f)
                        val fraction = ((offset.y - inset) / usable).coerceIn(0f, 1f)
                        val raw = (1f - fraction * 2f) * range
                        val snapped = snapGain(raw, range)
                        if (abs(snapped - last) > 0.001f) {
                            // A tick per step, and the step at zero is the one
                            // people are aiming for when they undo a band.
                            haptics.play(Haptic.Tick)
                            last = snapped
                            currentOnChange(snapped)
                        }
                    }
                    report(down.position)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        if (change.positionChanged()) {
                            change.consume()
                            report(change.position)
                        }
                    }
                }
            },
    ) {
        val inset = KNOB_RADIUS.toPx()
        val usable = size.height - inset * 2
        val centreY = inset + usable / 2
        val trackWidth = TRACK_WIDTH.toPx()
        val centreX = size.width / 2
        val knobY = inset + usable * (1f - (value / range + 1f) / 2f)

        drawRoundRect(
            color = trackColor,
            topLeft = Offset(centreX - trackWidth / 2, inset),
            size = Size(trackWidth, usable),
            cornerRadius = CornerRadius(trackWidth / 2),
        )
        if (abs(value) > 0.05f) {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(centreX - trackWidth / 2, minOf(centreY, knobY)),
                size = Size(trackWidth, abs(centreY - knobY)),
                cornerRadius = CornerRadius(trackWidth / 2),
            )
        }
        // The zero line, drawn over the track so it survives a full-scale fill.
        drawLine(
            color = trackColor.copy(alpha = 0.9f),
            start = Offset(centreX - trackWidth, centreY),
            end = Offset(centreX + trackWidth, centreY),
            strokeWidth = 1.dp.toPx(),
        )
        drawCircle(
            color = Color.Black.copy(alpha = 0.18f),
            radius = inset + 1.5f,
            center = Offset(centreX, knobY + 1.5f),
        )
        drawCircle(color = knobColor, radius = inset, center = Offset(centreX, knobY))
        drawCircle(
            color = fillColor,
            radius = inset - 1.dp.toPx(),
            center = Offset(centreX, knobY),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
        )
    }
}

/**
 * Half-decibel steps, with a wider one at zero.
 *
 * Flat is the value a band gets dragged back to far more often than any other,
 * and it is the one value a finger cannot hit reliably on a 150 dp travel — so
 * it is given a detent to fall into rather than a coordinate to find.
 */
private fun snapGain(raw: Float, range: Float): Float {
    if (abs(raw) < ZERO_DETENT_DB) return 0f
    return ((raw * 2f).roundToInt() / 2f).coerceIn(-range, range)
}

private fun formatGain(value: Float): String = when {
    abs(value) < 0.05f -> "0"
    value > 0 -> "+" + trimGain(value)
    else -> trimGain(value)
}

/** "+6" rather than "+6.0", but "+6.5" when the half matters. */
private fun trimGain(value: Float): String =
    if (abs(value - value.roundToInt()) < 0.05f) {
        value.roundToInt().toString()
    } else {
        String.format(Locale.getDefault(), "%.1f", value)
    }

/** "60", "2.5k", "14k" — the labels a hardware equaliser prints. */
private fun formatFrequency(hz: Float): String = when {
    hz < 1_000f -> hz.roundToInt().toString()
    hz % 1_000f == 0f -> "${(hz / 1_000f).roundToInt()}k"
    else -> String.format(Locale.getDefault(), "%.1fk", hz / 1_000f)
}

// ---- Balance ---------------------------------------------------------------

/**
 * L and R with the trim between them, and a detent at centre for the same
 * reason [snapGain] has one: dead centre is where this spends its life, and it
 * is the one position a drag cannot land on by aim alone.
 */
@Composable
private fun BalanceControl(
    balance: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    val haptics = rememberHaptics()
    val trackColor = MaterialTheme.colorScheme.outline
    val fillColor = MaterialTheme.colorScheme.primary
    val knobColor = MaterialTheme.colorScheme.background
    // See [TonePad]: the gesture block outlives the composition that made it.
    val latest by rememberUpdatedState(balance)
    val currentOnChange by rememberUpdatedState(onChange)

    Column(Modifier.padding(horizontal = ROW_INSET, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.equalizer_balance_left),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = String.format(Locale.getDefault(), "%.2f", balance),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.equalizer_balance_right),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        Spacer(Modifier.height(10.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(KNOB_RADIUS * 2 + 8.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        var last = latest
                        fun report(offset: Offset) {
                            val inset = KNOB_RADIUS.toPx()
                            val usable = (size.width - inset * 2).coerceAtLeast(1f)
                            val fraction = ((offset.x - inset) / usable).coerceIn(0f, 1f)
                            val raw = fraction * 2f - 1f
                            val snapped = if (abs(raw) < BALANCE_DETENT) 0f else raw
                            if (abs(snapped - last) > 0.004f) {
                                if (snapped == 0f && last != 0f) haptics.play(Haptic.Tick)
                                last = snapped
                                currentOnChange(snapped)
                            }
                        }
                        report(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            if (change.positionChanged()) {
                                change.consume()
                                report(change.position)
                            }
                        }
                    }
                },
        ) {
            val inset = KNOB_RADIUS.toPx()
            val usable = size.width - inset * 2
            val centreY = size.height / 2
            val centreX = inset + usable / 2
            val trackHeight = TRACK_WIDTH.toPx()
            val knobX = inset + usable * (balance + 1f) / 2f

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(inset, centreY - trackHeight / 2),
                size = Size(usable, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2),
            )
            if (abs(balance) > 0.004f) {
                drawRoundRect(
                    color = fillColor,
                    topLeft = Offset(minOf(centreX, knobX), centreY - trackHeight / 2),
                    size = Size(abs(centreX - knobX), trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2),
                )
            }
            drawCircle(
                color = Color.Black.copy(alpha = 0.18f),
                radius = inset + 1.5f,
                center = Offset(knobX, centreY + 1.5f),
            )
            drawCircle(color = knobColor, radius = inset, center = Offset(knobX, centreY))
            drawCircle(
                color = fillColor,
                radius = inset - 1.dp.toPx(),
                center = Offset(knobX, centreY),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
            )
        }
    }
}

// ---- Presets ---------------------------------------------------------------

@Composable
private fun PresetSheet(
    selected: EqualizerPreset,
    hasSavedCustom: Boolean,
    savedCustomSelected: Boolean,
    onSaveCustom: () -> Unit,
    onSelect: (EqualizerPreset) -> Unit,
) {
    val haptics = rememberHaptics()
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Text(
            text = stringResource(R.string.equalizer_preset),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 14.dp),
        )
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outline,
        )
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            PresetOptionRow(
                label = stringResource(R.string.equalizer_save_custom_preset),
                selected = false,
                onClick = {
                    haptics.play(Haptic.Select)
                    onSaveCustom()
                },
            )
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
            if (hasSavedCustom) {
                PresetOptionRow(
                    label = stringResource(R.string.equalizer_saved_custom_preset),
                    // Only when the bands actually are the saved curve;
                    // any moved band is CUSTOM, saved or not.
                    selected = savedCustomSelected,
                    onClick = {
                        haptics.play(Haptic.Select)
                        onSelect(EqualizerPreset.CUSTOM)
                    },
                )
            }
            listOf("Reference & Audiophile", "Genre Tunings", "Acoustic Profiles").forEach { category ->
                Text(
                    category.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 22.dp, top = 14.dp, bottom = 4.dp),
                )
                EqualizerPreset.entries
                    .filter { it != EqualizerPreset.CUSTOM && it.category == category }
                    .forEach { preset ->
                        PresetOptionRow(
                            label = preset.displayName,
                            selected = preset == selected,
                            onClick = {
                                haptics.play(Haptic.Select)
                                onSelect(preset)
                            },
                        )
                }
            }
        }
    }
}

@Composable
private fun PresetOptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
        if (selected) {
            Icon(Icons.Rounded.Check, contentDescription = stringResource(R.string.selected), tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        }
    }
}

/**
 * Intensity slider. Dragging applies live through the settings flow
 * (so the processor follows the thumb) but persists only on release —
 * a prefs write per drag frame is disk churn for a value that is
 * still moving.
 */
@Composable
private fun SurroundStrengthControl(
    strength: Int,
    onLiveChange: (Int) -> Unit,
    onPersist: (Int) -> Unit,
) {
    val haptics = rememberHaptics()
    val currentOnLiveChange by rememberUpdatedState(onLiveChange)
    val currentOnPersist by rememberUpdatedState(onPersist)
    var dragValue by remember { mutableFloatStateOf(strength.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    // Follow outside changes (backup restore, another screen) without
    // fighting the thumb mid-drag.
    LaunchedEffect(strength) {
        if (!dragging) dragValue = strength.toFloat()
    }
    val percentage = (dragValue / 10f).roundToInt()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.equalizer_3d_surround_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "$percentage%",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(8.dp))
        Slider(
            value = dragValue,
            onValueChange = { newVal ->
                dragging = true
                dragValue = newVal
                // Live, but not per drag frame: the processor glides
                // between steps, and each flow write recomposes the
                // screen. Release always persists the exact value.
                val intVal = newVal.roundToInt()
                if (abs(intVal - strength) >= 5 || intVal == 0 || intVal == 1000) {
                    currentOnLiveChange(intVal)
                }
            },
            onValueChangeFinished = {
                dragging = false
                currentOnPersist(dragValue.roundToInt())
                haptics.play(Haptic.Tick)
            },
            valueRange = 0f..1000f,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SurroundModeChips(
    selected: Surround3dMode,
    onSelect: (Surround3dMode) -> Unit,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ROW_INSET, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surround3dMode.entries.forEach { mode ->
            FilterChip(
                selected = mode == selected,
                onClick = { onSelect(mode) },
                label = { Text(mode.localizedLabel()) },
            )
        }
    }
}

@Composable
private fun SurroundSpeedControl(
    speedSeconds: Int,
    onLiveChange: (Int) -> Unit,
    onPersist: (Int) -> Unit,
) {
    val haptics = rememberHaptics()
    val currentOnLiveChange by rememberUpdatedState(onLiveChange)
    val currentOnPersist by rememberUpdatedState(onPersist)
    var dragValue by remember { mutableFloatStateOf(speedSeconds.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(speedSeconds) {
        if (!dragging) dragValue = speedSeconds.toFloat()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.equalizer_3d_surround_speed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.equalizer_3d_surround_speed_value,
                    dragValue.roundToInt(),
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(8.dp))
        Slider(
            value = dragValue,
            onValueChange = { newVal ->
                dragging = true
                dragValue = newVal
                val intVal = newVal.roundToInt()
                if (intVal != speedSeconds) currentOnLiveChange(intVal)
            },
            onValueChangeFinished = {
                dragging = false
                currentOnPersist(dragValue.roundToInt())
                haptics.play(Haptic.Tick)
            },
            valueRange = 6f..20f,
            steps = 13,
        )
    }
}

@Composable
private fun Surround3dMode.localizedLabel(): String = stringResource(
    when (this) {
        Surround3dMode.STUDIO -> R.string.equalizer_3d_surround_mode_studio
        Surround3dMode.ORBIT_8D -> R.string.equalizer_3d_surround_mode_orbit_8d
        Surround3dMode.WAVE_DRIFT -> R.string.equalizer_3d_surround_mode_wave_drift
        Surround3dMode.TWIN_WAVE -> R.string.equalizer_3d_surround_mode_twin_wave
        Surround3dMode.CONCERT -> R.string.equalizer_3d_surround_mode_concert
        Surround3dMode.CINEMA -> R.string.equalizer_3d_surround_mode_cinema
        Surround3dMode.LATE_NIGHT -> R.string.equalizer_3d_surround_mode_late_night
    },
)

@Composable
private fun Surround3dMode.localizedDescription(): String = stringResource(
    when (this) {
        Surround3dMode.STUDIO -> R.string.equalizer_3d_surround_desc_studio
        Surround3dMode.ORBIT_8D -> R.string.equalizer_3d_surround_desc_orbit_8d
        Surround3dMode.WAVE_DRIFT -> R.string.equalizer_3d_surround_desc_wave_drift
        Surround3dMode.TWIN_WAVE -> R.string.equalizer_3d_surround_desc_twin_wave
        Surround3dMode.CONCERT -> R.string.equalizer_3d_surround_desc_concert
        Surround3dMode.CINEMA -> R.string.equalizer_3d_surround_desc_cinema
        Surround3dMode.LATE_NIGHT -> R.string.equalizer_3d_surround_desc_late_night
    },
)

@Composable
private fun EqualizerMode.localizedLabel(): String = stringResource(
    when (this) {
        EqualizerMode.DYNAMIC -> R.string.equalizer_dynamic
        EqualizerMode.MANUAL -> R.string.equalizer_manual
        EqualizerMode.PEQ -> R.string.equalizer_peq
    },
)

private val PAD_HEIGHT = 230.dp
private val PUCK_RADIUS = 19.dp
private val DOT_RADIUS = 2.5.dp
private val FADER_HEIGHT = 150.dp
private val FADER_WIDTH = 34.dp
private val TRACK_WIDTH = 5.dp
private val KNOB_RADIUS = 10.dp

/** How close to flat a band has to be dragged before it snaps there. */
private const val ZERO_DETENT_DB = 0.6f

/** Same, for the balance trim's own centre. */
private const val BALANCE_DETENT = 0.04f
