package com.music.bitchord.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioFormat
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.EqualizerMode
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.data.sources.SourceLabels
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.AudioRouting
import com.music.bitchord.playback.SpatialAudioProcessor
import com.music.bitchord.playback.Surround3dMode
import com.music.bitchord.playback.audio.bluetooth.BluetoothTransport
import com.music.bitchord.playback.audio.BitExactVerdict
import com.music.bitchord.playback.audio.BitPerfectLabels
import com.music.bitchord.playback.audio.BitPerfectMode
import com.music.bitchord.playback.audio.PipelineLabels
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val PIPELINE_ICON_TINT = Color.White.copy(alpha = 0.6f)

/**
 * Full audio playback pipeline inspection surface, opened from the "Audio Pipeline"
 * row at the bottom of [com.music.bitchord.ui.player.AudioOutputSheet].
 *
 * Displays live, authoritative details for each stage in the audio pipeline:
 * Track Info -> Decoder -> Resampler -> DSP -> Output Device.
 *
 * Same frosted card shape as [LyricsSourcesDialog] —
 * header with a title and subtitle, hairline-separated groups, a full-width
 * closing action — fixed to this player's own dark palette rather than the
 * theme-adaptive one those settings dialogs use, since everything else on this
 * screen is drawn in [Color.White] alphas regardless of the app's light/dark theme.
 */
@Composable
fun AudioPipelineDialog(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
) {
    val nerdStats by NerdStats.current.collectAsStateWithLifecycle()
    val losslessUpgradeStatus by NerdStats.losslessUpgradeStatus.collectAsStateWithLifecycle()
    val losslessProviderDiagnostics by
        NerdStats.losslessProviderDiagnostics.collectAsStateWithLifecycle()
    val outputStatus by AudioOutputStatus.current.collectAsStateWithLifecycle()
    val usbDac by com.music.bitchord.playback.audio.usb.UsbDacManager.state.collectAsStateWithLifecycle()

    val eqEnabled by AppSettings.equalizerEnabled.collectAsStateWithLifecycle()
    val eqPreset by AppSettings.equalizerPreset.collectAsStateWithLifecycle()
    val eqMode by AppSettings.equalizerMode.collectAsStateWithLifecycle()
    val eqPreampDb by AppSettings.equalizerPreampDb.collectAsStateWithLifecycle()
    val peqProfileName by AppSettings.peqProfileName.collectAsStateWithLifecycle()
    val peqBands by AppSettings.peqBands.collectAsStateWithLifecycle()
    val peqProfileDirty by AppSettings.peqProfileDirty.collectAsStateWithLifecycle()
    val spatialAudio by AppSettings.spatialAudio.collectAsStateWithLifecycle()
    val surround3d by AppSettings.surround3d.collectAsStateWithLifecycle()
    val surround3dMode by AppSettings.surround3dMode.collectAsStateWithLifecycle()
    val surround3dStrength by AppSettings.surround3dStrength.collectAsStateWithLifecycle()
    val surround3dCenterAnchor by AppSettings.surround3dCenterAnchor.collectAsStateWithLifecycle()
    val surround3dSpeedSeconds by AppSettings.surround3dSpeedSeconds.collectAsStateWithLifecycle()
    val dolbyAtmos by AppSettings.dolbyAtmos.collectAsStateWithLifecycle()
    val loudnessNormalization by AppSettings.loudnessNormalization.collectAsStateWithLifecycle()
    val bitPerfectMode by AppSettings.bitPerfectMode.collectAsStateWithLifecycle()
    val studioMasterClarity by AppSettings.studioMasterClarity.collectAsStateWithLifecycle()
    val skipSilence by AppSettings.skipSilence.collectAsStateWithLifecycle()
    val smartFade by AppSettings.smartFadeEnabled.collectAsStateWithLifecycle()
    val crossfadeSeconds by AppSettings.crossfadeSeconds.collectAsStateWithLifecycle()
    val disableDspOnPhoneSpeaker by AppSettings.disableDspOnPhoneSpeaker.collectAsStateWithLifecycle()
    val audioSessionId by AppSettings.audioSessionId.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val density = LocalDensity.current
    val isReducedMotion = remember(context) {
        try {
            val resolver = context.contentResolver
            val animScale = Settings.Global.getFloat(
                resolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f,
            )
            animScale == 0f
        } catch (_: Exception) {
            false
        }
    }

    val isSignalActive = isPlaying && !isReducedMotion
    val speakerBypass = disableDspOnPhoneSpeaker && outputStatus.isBuiltInSpeaker
    val bitPerfectEffective = BitPerfectMode.isEffective(
        bitPerfectMode = bitPerfectMode,
        disableDspOnPhoneSpeaker = disableDspOnPhoneSpeaker,
        isBuiltInSpeaker = outputStatus.isBuiltInSpeaker,
    )
    val effectiveDspActive = !bitPerfectEffective && !speakerBypass && outputStatus.dspAvailable && (
        eqEnabled || spatialAudio || surround3d || loudnessNormalization || studioMasterClarity ||
            (dolbyAtmos && nerdStats?.isDolbyAtmos == true && !DeviceCodecs.playsDolbyAtmos) ||
            skipSilence || smartFade || crossfadeSeconds > 0
        )
    val flowAlpha by animateFloatAsState(
        targetValue = if (isSignalActive) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (isSignalActive) 450 else 320,
            easing = if (isSignalActive) LinearOutSlowInEasing else FastOutLinearInEasing,
        ),
        label = "pipelineFlowAlpha",
    )

    var pulseProgress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isSignalActive) {
        if (!isSignalActive) {
            pulseProgress = 0f
            return@LaunchedEffect
        }
        pulseProgress = 0f
        val anim = Animatable(0f)
        while (isActive) {
            anim.snapTo(0f)
            anim.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = 2400,
                    easing = LinearEasing,
                ),
            ) {
                pulseProgress = value
            }
        }
    }

    var columnCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val stageCenters = remember { mutableStateMapOf<Int, Offset>() }
    val interactionRadiusPx = with(density) { 24.dp.toPx() }

    val stageActivation: (Int) -> Float = { idx ->
        calculateStageActivation(idx, pulseProgress, flowAlpha, stageCenters, interactionRadiusPx)
    }
    val onStageIconPositioned: (Int, Offset) -> Unit = { idx, center ->
        // Reported on every layout pass; only a real move should redraw.
        if (stageCenters[idx] != center) stageCenters[idx] = center
    }

    AudioPopupCard(
        hazeState = hazeState,
        title = stringResource(R.string.audio_pipeline),
        subtitle = stringResource(R.string.audio_pipeline_subtitle),
        doneLabel = stringResource(R.string.done),
        onDismiss = onDismiss,
        modifier = modifier,
        fullHeight = true,
        badgeText = when {
            // effectiveDspActive already excludes Bit-Perfect, the
            // speaker bypass and offload/passthrough (dspAvailable
            // false): no DSP ACTIVE badge over a stream no DSP can
            // touch.
            effectiveDspActive && (
                loudnessNormalization || eqEnabled || spatialAudio ||
                    surround3d || studioMasterClarity
            ) -> "DSP ACTIVE"
            nerdStats?.isHiRes == true -> "HI-RES"
            nerdStats?.isLossless == true -> "LOSSLESS"
            else -> null
        },
    ) {
        // The signal flow redraws every frame while playing. On its own
        // layer, each frame re-records just these lines rather than every
        // stage row and the frosted card they sit on.
        Spacer(
            Modifier
                .matchParentSize()
                .graphicsLayer {}
                .drawBehind {
                    drawSignalFlow(stageCenters, flowAlpha, pulseProgress, interactionRadiusPx)
                },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { columnCoordinates = it },
        ) {
            val trackTitle = nerdStats?.trackTitle?.takeIf { it.isNotBlank() }
            val trackArtist = nerdStats?.trackArtist?.takeIf { it.isNotBlank() }
            if (trackTitle != null || trackArtist != null) {
                PipelineTrackCard(trackTitle.orEmpty(), trackArtist.orEmpty())
            }
            Spacer(Modifier.height(14.dp))
            // 1. Track Info Stage
            val sourceName = nerdStats?.sourceName
                ?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
                // The URL host positively identifies some providers
                // (a saavncdn URL is JioSaavn whatever the label said);
                // that fact outranks blanking to Unknown.
                ?: SourceLabels.providerFromUrl(nerdStats?.locationUri)
                ?: if (nerdStats?.locationUri?.startsWith("file:", ignoreCase = true) == true ||
                    nerdStats?.locationUri?.startsWith("content:", ignoreCase = true) == true ||
                    nerdStats?.locationUri?.startsWith("umtify://local", ignoreCase = true) == true
                ) "Local File" else "Unknown"
            // No DSD decoder is installed; a DSD source is named as
            // unsupported below rather than described as decimated to PCM.
            val dsdRateHz = nerdStats?.takeIf { it.mimeType?.startsWith("audio/dsd") == true }?.sampleRateHz
            val pcmRateHz = nerdStats?.sampleRateHz
            val codec = NerdStats.codecLabel(nerdStats?.mimeType) ?: "Not reported"
            val format = nerdStats?.container?.let { "$codec ($it)" } ?: codec
            // A lossy codec has no bit depth of its own. The decoder's
            // internal PCM depth (32-bit float) is processing, not source
            // quality, and must never stand in the main Bit Depth field
            // where it reads as Hi-Res: lossy shows a dash here, and the
            // decoded format lives only in the DECODER section below,
            // labelled as internal processing.
            val bitDepth = nerdStats?.mainBitDepthText() ?: "Unknown"
            val sampleRate = nerdStats?.sampleRateHz?.let(::rateText) ?: "Not reported"
            val sourceClaim = buildList {
                nerdStats?.claimed?.bitDepth?.let { add("$it-bit") }
                nerdStats?.claimed?.sampleRateHz?.let { add(rateText(it)) }
            }.takeIf { it.isNotEmpty() }?.joinToString(" / ")
            // Encoded bitrate is the real compressed rate (container /
            // Content-Length over duration), never the PCM rate; PCM
            // throughput is its own labelled row, lossless only. A
            // lossy stream's decoded-PCM rate is not shown here at all.
            val bitrate = nerdStats?.mainBitrateText() ?: "Unknown"
            val pcmDataRate = nerdStats?.mainPcmDataRateText() ?: "Unknown"
            val channels = when (nerdStats?.channels) {
                1 -> stringResource(R.string.mono)
                2 -> stringResource(R.string.stereo)
                null -> "Not reported"
                else -> "${nerdStats?.channels} (Surround)"
            }

            PipelineRule()
            PipelineSection(
                stageIndex = 0,
                icon = Icons.AutoMirrored.Rounded.InsertDriveFile,
                title = stringResource(R.string.pipeline_track_info),
                columnCoordinates = columnCoordinates,
                stageActivationProvider = stageActivation,
                onStageIconPositioned = onStageIconPositioned,
            ) {
                PipelineRow(stringResource(R.string.pipeline_source), sourceName)
                // One-line lossless upgrade status: searching, the
                // provider/codec that won, or the exact fallback
                // reason — a track stuck on AAC says why, here.
                losslessUpgradeStatus?.let { status ->
                    PipelineRow("Lossless upgrade", status)
                }
                // Per-addon verdicts from the same search: which enabled
                // sources returned 24-bit / 16-bit / nothing, and which
                // timed out or errored — the exact reason a swap did or
                // did not happen, per provider.
                losslessProviderDiagnostics.forEach { line ->
                    PipelineRow("Addon check", line)
                }
                PipelineRow(stringResource(R.string.pipeline_format), format)
                PipelineRow(stringResource(R.string.pipeline_bit_depth), bitDepth)
                PipelineRow(stringResource(R.string.pipeline_sample_rate), sampleRate)
                sourceClaim?.let {
                    PipelineRow(
                        NerdStats.sourceMetadataLabel(
                            claimedBitDepth = nerdStats?.claimed?.bitDepth,
                            claimedSampleRateHz = nerdStats?.claimed?.sampleRateHz,
                            measuredBitDepth = nerdStats?.bitDepth,
                            measuredSampleRateHz = nerdStats?.sampleRateHz,
                        ),
                        it,
                    )
                }
                PipelineRow(stringResource(R.string.pipeline_bitrate), bitrate)
                PipelineRow(stringResource(R.string.pipeline_pcm_data_rate), pcmDataRate)
                PipelineRow(stringResource(R.string.pipeline_channels), channels)
                nerdStats?.fileSizeBytes?.takeIf { it > 0L }?.let {
                    PipelineRow("File Size", formatFileSize(it))
                }
                val locationUri = nerdStats?.locationUri?.takeIf { it.isNotBlank() }
                val displayUri = locationUri?.let { rawUri ->
                    if (rawUri.startsWith("bitchord://", ignoreCase = true)) {
                        "umtify://" + rawUri.substring("bitchord://".length)
                    } else {
                        rawUri
                    }
                } ?: "Not reported"
                PipelineRow("Location", displayUri)
                if (locationUri != null) {
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Audio location", displayUri))
                            android.widget.Toast.makeText(context, "Location copied", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy location",
                            tint = Color.White.copy(alpha = 0.72f),
                            modifier = Modifier.size(16.dp),
                        )
                }
            }
}

                    // 2. Decoder Stage
                    val decoderName = if (dsdRateHz != null) {
                "DSD not supported (no decoder installed)"
            } else {
                outputStatus.decoderName ?: "Not reported"
            }

                    PipelineRule()
                    PipelineSection(
                        stageIndex = 1,
                        icon = Icons.Rounded.Memory,
                        title = stringResource(R.string.pipeline_decoder),
                        columnCoordinates = columnCoordinates,
                        stageActivationProvider = stageActivation,
                        onStageIconPositioned = onStageIconPositioned,
                    ) {
                        PipelineRow(stringResource(R.string.pipeline_decoder_name), decoderName)
                        // Internal processing format only: this is what
                        // the decoder hands the DSP chain, not the
                        // source's bit depth or bitrate.
                        val decoderFormat = PipelineLabels.decoderFormatText(
                            outputStatus.decoderOutputEncoding,
                        )
                        PipelineRow(stringResource(R.string.pipeline_format), decoderFormat)
                    }

            // 3. Resampler Stage
            val inRate = nerdStats?.sampleRateHz
            val outRate = outputStatus.actualSampleRateHz
            // Downstream of the AudioTrack: a pinned USB mixer, the Bluetooth
            // codec, or the system mixer can still resample. Passthrough is
            // only claimed when a known downstream rate also matches.
            val downstreamRate = (if (outputStatus.routeKind == AudioRouting.Kind.USB) {
                usbDac.activeMixerFormat?.sampleRateHz
            } else {
                null
            }) ?: outputStatus.bluetoothTelemetry?.sampleRateHz
                ?: outputStatus.systemMixerRateHz
            val trackPassthrough = inRate != null && outRate != null && inRate == outRate
            val isPassthrough = trackPassthrough && downstreamRate != null && downstreamRate == inRate
            // Destination is the actual downstream rate (system
            // mixer / pinned USB mixer / Bluetooth codec), not the
            // AudioTrack's requested rate: 44.1 -> 48 above
            // "System mixer 48 kHz", never 44.1 -> 44.1.
            val ioRateText = PipelineLabels.resamplerIoRateText(
                inRateHz = inRate,
                audioTrackRateHz = outRate,
                downstreamRateHz = downstreamRate,
                rateText = ::rateText,
            )
            val resamplerType = when {
                dsdRateHz != null -> "Not applicable (DSD unsupported)"
                inRate == null || (outRate == null && downstreamRate == null) ->
                    "Not reported (rate unavailable)"
                isPassthrough -> "None"
                trackPassthrough && downstreamRate == null ->
                    "None to AudioTrack (downstream not verified)"
                trackPassthrough ->
                    "System mixer ${rateText(downstreamRate!!)}"
                else -> "Resampler"
            }
            val cutoffText = "Not applicable"
            val qualityText = when {
                dsdRateHz != null -> "DSD not supported (no decoder installed)"
                inRate == null || (outRate == null && downstreamRate == null) ->
                    "Not reported (rate unavailable)"
                isPassthrough -> "Passthrough"
                trackPassthrough && downstreamRate == null ->
                    "Passthrough to AudioTrack; downstream not verified"
                else -> "Resampled"
            }

                    PipelineRule()
                    PipelineSection(
                stageIndex = 2,
                icon = Icons.Rounded.Tune,
                title = stringResource(R.string.pipeline_resampler),
                columnCoordinates = columnCoordinates,
                stageActivationProvider = stageActivation,
                onStageIconPositioned = onStageIconPositioned,
            ) {
                PipelineRow(stringResource(R.string.pipeline_io_rate), ioRateText)
                PipelineRow(stringResource(R.string.pipeline_type), resamplerType)
                PipelineRow(stringResource(R.string.pipeline_cutoff), cutoffText)
                PipelineRow(stringResource(R.string.pipeline_quality), qualityText)
            }

            // 4. DSP Stage
            val pcmFormat = if (outputStatus.dspFormat.startsWith("Bypassed")) {
                outputStatus.dspFormat
            } else {
                PipelineLabels.dspPcmFormatText(
                    dspFormat = outputStatus.dspFormat,
                    dspBypassed = speakerBypass || bitPerfectEffective ||
                        !outputStatus.dspAvailable,
                    dspActive = effectiveDspActive,
                )
            }
            val dspRate = outputStatus.actualSampleRateHz ?: pcmRateHz
            val dspRateText = dspRate?.let(::rateText) ?: "Not reported"
            // Why a spatial stage that is switched on is not shaping
            // this track, in the order the holds apply. Null = it is
            // shaping. Mono/Atmos are properties of the playing
            // track's measured format; Atmos only holds where Dolby's
            // own decoder renders it.
            val spatialHoldReason: String? = when {
                bitPerfectEffective ->
                    stringResource(R.string.pipeline_bypass_reason_bit_perfect)
                speakerBypass -> stringResource(R.string.pipeline_bypass_reason_speaker)
                !outputStatus.dspAvailable ->
                    stringResource(R.string.pipeline_bypass_reason_offload)
                nerdStats?.channels == 1 ->
                    stringResource(R.string.pipeline_bypass_reason_mono)
                nerdStats?.isDolbyAtmos == true && DeviceCodecs.playsDolbyAtmos ->
                    stringResource(R.string.pipeline_bypass_reason_atmos)
                else -> null
            }
            val surroundShaping = surround3d && surround3dStrength > 0 &&
                spatialHoldReason == null
            val atmosTrack = nerdStats?.isDolbyAtmos == true
            val atmosNative = atmosTrack && DeviceCodecs.playsDolbyAtmos
            val atmosBinaural = atmosTrack && !DeviceCodecs.playsDolbyAtmos &&
                dolbyAtmos && !surroundShaping && spatialHoldReason == null
            val dolbyAtmosText = when {
                atmosNative -> stringResource(R.string.pipeline_dolby_atmos_native)
                atmosBinaural -> stringResource(R.string.pipeline_dolby_atmos_binaural)
                atmosTrack -> stringResource(R.string.pipeline_dolby_atmos_bed)
                dolbyAtmos -> stringResource(R.string.pipeline_dolby_atmos_no_track)
                else -> stringResource(R.string.off)
            }
            val surround3dText = when {
                !surround3d -> stringResource(R.string.off)
                spatialHoldReason != null -> stringResource(
                    R.string.pipeline_bypassed_with_reason,
                    spatialHoldReason,
                )
                surround3dMode.isMoving && surround3dCenterAnchor -> stringResource(
                    R.string.pipeline_surround_3d_active_speed_anchor_on,
                    surround3dMode.pipelineLabel(),
                    (surround3dStrength / 10f).roundToInt(),
                    surround3dSpeedSeconds,
                )
                surround3dMode.isMoving -> stringResource(
                    R.string.pipeline_surround_3d_active_speed_anchor_off,
                    surround3dMode.pipelineLabel(),
                    (surround3dStrength / 10f).roundToInt(),
                    surround3dSpeedSeconds,
                )
                surround3dCenterAnchor -> stringResource(
                    R.string.pipeline_surround_3d_active_anchor_on,
                    surround3dMode.pipelineLabel(),
                    (surround3dStrength / 10f).roundToInt(),
                )
                else -> stringResource(
                    R.string.pipeline_surround_3d_active_anchor_off,
                    surround3dMode.pipelineLabel(),
                    (surround3dStrength / 10f).roundToInt(),
                )
            }
            // Actual runtime, not the switch: while 3D Surround is
            // shaping the image, widening is held so the two do not
            // double; the other holds name themselves the same way.
            val stereoExpandText = when {
                atmosBinaural -> stringResource(R.string.pipeline_dolby_atmos_binaural)
                !spatialAudio -> "100%"
                (nerdStats?.channels ?: 2) > 2 && !atmosTrack -> stringResource(
                    R.string.pipeline_paused_with_reason,
                    stringResource(R.string.pipeline_bypass_reason_multichannel),
                )
                surroundShaping -> stringResource(
                    R.string.pipeline_paused_with_reason,
                    stringResource(R.string.pipeline_bypass_reason_surround),
                )
                spatialHoldReason != null -> stringResource(
                    R.string.pipeline_paused_with_reason,
                    spatialHoldReason,
                )
                else -> "Wide (${SpatialAudioProcessor.WIDTH_GAIN}x)"
            }
            // What is actually driving the EQ stage. Dynamic is the
            // tone pad, never whichever manual preset the bands happen
            // to match; off is Off, not Flat; offload bypasses the
            // whole chain whatever the switches say.
            val eqPresetText = when {
                bitPerfectEffective || speakerBypass ->
                    stringResource(R.string.pipeline_eq_bypassed)
                !outputStatus.dspAvailable -> stringResource(
                    R.string.pipeline_bypassed_with_reason,
                    stringResource(R.string.pipeline_bypass_reason_offload),
                )
                studioMasterClarity ->
                    stringResource(R.string.pipeline_eq_clarity_active)
                !eqEnabled -> stringResource(R.string.pipeline_eq_off)
                eqMode == EqualizerMode.PEQ -> {
                    val activeBands = peqBands.count { it.enabled }
                    val totalBands = peqBands.size
                    val bandText = when {
                        totalBands == 1 -> stringResource(R.string.pipeline_peq_band_one)
                        activeBands == totalBands ->
                            stringResource(R.string.pipeline_peq_bands, totalBands)
                        else -> stringResource(
                            R.string.pipeline_peq_bands_active,
                            activeBands,
                            totalBands,
                        )
                    }
                    if (peqProfileName.isBlank() || peqProfileName == "PEQ") {
                        if (peqProfileDirty) {
                            stringResource(R.string.pipeline_peq_label_modified, bandText)
                        } else {
                            stringResource(R.string.pipeline_peq_label, bandText)
                        }
                    } else {
                        val displayName = if (peqProfileDirty) {
                            stringResource(R.string.peq_profile_modified_name, peqProfileName)
                        } else {
                            peqProfileName
                        }
                        stringResource(R.string.pipeline_peq_named, displayName, bandText)
                    }
                }
                eqMode == EqualizerMode.DYNAMIC ->
                    stringResource(R.string.pipeline_eq_dynamic)
                else -> stringResource(
                    R.string.pipeline_eq_manual,
                    eqPreset.displayName,
                )
            }
            // Name the active mode's user preamp when it is shifting
            // the whole curve; a flat-looking EQ at -9 dB must not
            // read as plain "Flat" here either.
            val eqPresetTextWithPreamp = if (
                eqEnabled && !bitPerfectEffective && !speakerBypass &&
                outputStatus.dspAvailable && !studioMasterClarity &&
                abs(eqPreampDb) >= 0.05f
            ) {
                "$eqPresetText · ${"%+.1f".format(Locale.ROOT, eqPreampDb)} dB"
            } else {
                eqPresetText
            }
            val buffersText = outputStatus.bufferSize?.let { size ->
                val rate = outputStatus.actualSampleRateHz
                val bytesPerSample = when (outputStatus.actualEncoding) {
                    AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                    else -> 2
                }
                val channelCount = nerdStats?.channels ?: 2
                val bytesPerFrame = bytesPerSample * channelCount
                val frames = if (bytesPerFrame > 0) size / bytesPerFrame else 0
                if (rate != null && rate > 0 && frames > 0) {
                    val ms = (frames * 1000L) / rate
                    "${ms}ms, $frames frames"
                } else {
                    "Not reported"
                }
            } ?: "Not reported"

            // Loudness reads before the rest of the DSP stage because
            // that is the order the samples meet them in — see
            // [DspChain] on why the level correction goes first.
            val loudnessGainText = when {
                speakerBypass -> "Temporarily bypassed on phone speaker"
                bitPerfectEffective -> "Bypassed (0.0 dB)"
                !outputStatus.dspAvailable -> "Bypassed (offload/passthrough)"
                !loudnessNormalization -> stringResource(R.string.off)
                outputStatus.loudnessGainDb == null -> "Not reported for this track"
                else -> stringResource(
                    R.string.loudness_gain_db,
                    "%+.1f".format(Locale.ROOT, outputStatus.loudnessGainDb),
                )
            }
            val loudnessMeasuredText = outputStatus.loudnessLufs?.let {
                stringResource(R.string.loudness_lufs, "%+.1f".format(Locale.ROOT, it))
            } ?: "Not reported"
            val runtimeDspText: String = when {
                speakerBypass -> "Bypassed on built-in speaker; saved preferences retained"
                bitPerfectEffective -> "Bit-Perfect bypass active"
                !outputStatus.dspAvailable -> "Bypassed (offload/passthrough)"
                effectiveDspActive -> "Active"
                else -> "Idle"
            }

                    PipelineRule()
                    PipelineSection(
                stageIndex = 3,
                icon = Icons.Rounded.GraphicEq,
                title = stringResource(R.string.pipeline_dsp),
                columnCoordinates = columnCoordinates,
                stageActivationProvider = stageActivation,
                onStageIconPositioned = onStageIconPositioned,
            ) {
                PipelineRow(stringResource(R.string.pipeline_pcm_format), pcmFormat)
                PipelineRow(stringResource(R.string.pipeline_sample_rate), dspRateText)
                PipelineRow("Runtime DSP", runtimeDspText)
                PipelineRow(stringResource(R.string.pipeline_loudness_gain), loudnessGainText)
                PipelineRow(stringResource(R.string.pipeline_loudness_measured), loudnessMeasuredText)
                PipelineRow(stringResource(R.string.pipeline_eq_preset), eqPresetTextWithPreamp)
                PipelineRow(stringResource(R.string.pipeline_stereo_expand), stereoExpandText)
                PipelineRow(stringResource(R.string.pipeline_surround_3d), surround3dText)
                PipelineRow(stringResource(R.string.pipeline_dolby_atmos), dolbyAtmosText)
                PipelineRow(stringResource(R.string.pipeline_buffers), buffersText)
                PipelineRow(stringResource(R.string.pipeline_output_api), outputStatus.sink)
                // The verdict, rather than the settings. Names whichever
                // stage is altering samples — or, when none is, whether
                // the route can carry the decoder's own encoding —
                // instead of leaving the reader to infer it from four
                // rows above.
                PipelineRow(
                    stringResource(R.string.pipeline_bit_exact),
                    BitExactVerdict.verdict(
                        BitExactVerdict.Inputs(
                            dsd = dsdRateHz != null,
                            outputExact = outputStatus.outputExact,
                            outputExactDetail = outputStatus.outputExactDetail,
                            loudnessActive = effectiveDspActive && loudnessNormalization &&
                                outputStatus.loudnessGainDb != null,
                            eqActive = effectiveDspActive && (eqEnabled || studioMasterClarity),
                            spatialActive = surroundShaping ||
                                (spatialAudio && spatialHoldReason == null),
                            crossfadeActive = outputStatus.crossfadeActive,
                            skipSilenceActive = skipSilence && !bitPerfectEffective,
                            playbackSpeed = outputStatus.playbackSpeed,
                            playerVolume = outputStatus.playerVolume,
                            resamplerPassthrough = isPassthrough,
                            // Verified means the direct sink is active and
                            // both the mixer pin and the routed device were
                            // read back matching — a pin alone, over the
                            // delegate path, no longer earns a "Yes".
                            mixerBitPerfectVerified = outputStatus.directPathActive &&
                                outputStatus.directPathVerified,
                            bluetoothRoute = outputStatus.routeKind ==
                                com.music.bitchord.playback.AudioRouting.Kind.BLUETOOTH,
                        ),
                    ),
                )
                if (bitPerfectMode && !bitPerfectEffective) {
                    PipelineNote(
                        "Bit-Perfect is on, but the phone-speaker DSP bypass is what is " +
                            "silencing the chain on this route; connect a USB DAC or wired " +
                            "output for bit-perfect playback.",
                    )
                } else if (bitPerfectEffective &&
                    outputStatus.routeKind == com.music.bitchord.playback.AudioRouting.Kind.BLUETOOTH
                ) {
                    PipelineNote(
                        "Bit-Perfect is on, but Bluetooth re-encodes audio; connect a USB " +
                            "DAC or wired output for bit-perfect playback.",
                    )
                }
            }

            // 5. Output Device Stage
            val deviceName = outputStatus.deviceName.ifBlank { "System default" }
            val audioTrackEncoding = when (outputStatus.actualEncoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> "Float32"
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM24"
                AudioFormat.ENCODING_PCM_32BIT -> "PCM32"
                AudioFormat.ENCODING_PCM_16BIT -> "PCM16"
                else -> null
            }
            val audioTrackRate = outputStatus.actualSampleRateHz
            // Requested AudioTrack rate vs actual output/mixer rate,
            // distinguished: a 96 kHz track through a 48 kHz speaker
            // mixer must not read as unresampled 96 kHz output.
            val audioTrackText = PipelineLabels.audioTrackText(
                encodingLabel = audioTrackEncoding,
                audioTrackRateHz = audioTrackRate,
                mixerRateHz = downstreamRate,
                directVerified = outputStatus.directPathActive &&
                    outputStatus.directPathVerified,
                rateText = ::rateText,
            )
            // What the track itself is, independent of how it is delivered.
            val sourceFormatText = buildString {
                // Source depth only: a lossy source has none, and the
                // decoder's internal float PCM must not pose as one.
                val depth = if (nerdStats?.isLossless == true) nerdStats?.bitDepth else null
                val sourceRate = dsdRateHz ?: nerdStats?.sampleRateHz
                if (depth != null) append("$depth-bit")
                if (sourceRate != null) {
                    if (isNotEmpty()) append(" / ")
                    append(rateText(sourceRate))
                }
                if (isEmpty()) append(codec)
            }

                    PipelineRule()
                    PipelineSection(
                stageIndex = 4,
                icon = Icons.AutoMirrored.Rounded.VolumeUp,
                title = stringResource(R.string.pipeline_output_device),
                columnCoordinates = columnCoordinates,
                stageActivationProvider = stageActivation,
                onStageIconPositioned = onStageIconPositioned,
            ) {
                PipelineRow(stringResource(R.string.pipeline_device_name), deviceName)
                PipelineRow(
                    "Route",
                    when (outputStatus.routeKind) {
                        com.music.bitchord.playback.AudioRouting.Kind.USB -> "USB Audio"
                        com.music.bitchord.playback.AudioRouting.Kind.BLUETOOTH ->
                            outputStatus.bluetoothProfile ?: "Bluetooth"
                        com.music.bitchord.playback.AudioRouting.Kind.WIRED -> "Wired Audio"
                        com.music.bitchord.playback.AudioRouting.Kind.PHONE ->
                            if (outputStatus.isBuiltInSpeaker) "Built-in Speaker" else "Phone Route"
                        com.music.bitchord.playback.AudioRouting.Kind.HDMI -> "HDMI Audio"
                        com.music.bitchord.playback.AudioRouting.Kind.OTHER -> "Other Output"
                    },
                )
                PipelineRow(
                    "Transport",
                    if (outputStatus.directPathActive) {
                        "AudioTrack (Direct, pinned mixer)"
                    } else {
                        outputStatus.transportType.label
                    },
                )
                // One label function for every path claim: verified
                // bit-perfect only from direct-sink read-back, bit-
                // transparent float for the exact delegate path, and
                // capability-only wording otherwise.
                val hiFiModeText = BitPerfectLabels.label(
                    directPathActive = outputStatus.directPathActive,
                    directPathVerified = outputStatus.directPathVerified,
                    bitPerfectEffective = bitPerfectEffective,
                    outputExact = outputStatus.outputExact,
                    actualEncoding = outputStatus.actualEncoding,
                    directCapable = outputStatus.directPlaybackSupported,
                )
                PipelineRow("Hi-Fi Mode", hiFiModeText)

                // On Bluetooth there is no direct/USB downstream to
                // verdict on; a detail string left over from a USB
                // route must not be presented as this route's.
                val directStatusText = if (
                    outputStatus.routeKind == AudioRouting.Kind.BLUETOOTH
                ) {
                    "Not Supported (Mixed Path)"
                } else {
                    outputStatus.directPathDetail
                        ?: outputStatus.directPlaybackDetail
                        ?: if (outputStatus.directPlaybackSupported) {
                            "Direct-capable profile reported; actual path not verified"
                        } else {
                            "Not Supported (Mixed Path)"
                        }
                }
                PipelineRow("Direct", directStatusText)
                if (outputStatus.directPathActive) {
                    PipelineRow(
                        "Routed Device",
                        outputStatus.routedDeviceName ?: "Not reported yet",
                    )
                    PipelineRow(
                        "Underruns",
                        outputStatus.underrunCount?.toString() ?: "Not reported",
                    )
                }
                // Three separate facts, deliberately not merged into one
                // "format" claim: what the track itself is, what the hardware
                // can accept, and what Android is actually delivering now.
                PipelineRow("Source Format", sourceFormatText)
                PipelineRow("Active AudioTrack", audioTrackText)
                PipelineRow(
                    "Audio Session ID",
                    (outputStatus.audioSessionId?.takeIf { it > 0 }
                        ?: audioSessionId.takeIf { it > 0 })
                        ?.toString() ?: "Not reported",
                )
                outputStatus.bufferSize?.let { PipelineRow("Buffer Size", "$it bytes") }

                // Hardware DAC Capability — only facts Android actually
                // reports. A DAC that advertises nothing shows "Not reported"
                // rather than an assumed 24-bit/384 kHz. Only on the USB
                // route: on Bluetooth (or any other route) a plugged-in
                // DAC is not downstream of this playback, and its rows
                // would read as if it were.
                if (usbDac.isConnected &&
                    outputStatus.routeKind == AudioRouting.Kind.USB
                ) {
                    val dacRates = usbDac.supportedSampleRatesHz
                    val dacDepths = usbDac.supportedBitDepths
                    val capabilityText = buildString {
                        if (dacDepths.isNotEmpty()) {
                            append(dacDepths.joinToString("/") { "$it-bit" })
                        }
                        if (dacRates.isNotEmpty()) {
                            if (isNotEmpty()) append(" · ")
                            append(dacRates.joinToString(", ") { rateText(it) })
                        }
                        if (isEmpty() && usbDac.supportedMixerFormats.isNotEmpty()) {
                            // API 34+ may not populate sampleRates/encodings but
                            // does expose mixer formats; use those, still real.
                            append(usbDac.supportedMixerFormats.joinToString(" · ") { it.label() })
                        }
                    }.ifEmpty { "Not reported by Android" }
                    PipelineRow("DAC Capability", capabilityText)
                    val applied = usbDac.activeMixerFormat
                    if (applied != null) {
                        PipelineRow("Active Mixer", applied.label())
                    } else if (usbDac.supportedMixerFormats.isNotEmpty()) {
                        PipelineRow("Supported Mixers", usbDac.supportedMixerFormats.joinToString(" · ") { it.label() })
                    }
                    PipelineNote(
                        "DAC Capability is what the connected device reports to Android. " +
                            "Source Format is the track. Active Output is the format being " +
                            "delivered right now — they can differ when the system mixer resamples.",
                    )
                } else {
                    val depths: List<Int> = buildList {
                        for (encoding in outputStatus.encodings) {
                            when (encoding) {
                                AudioFormat.ENCODING_PCM_16BIT -> add(16)
                                AudioFormat.ENCODING_PCM_24BIT_PACKED -> add(24)
                                AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> add(32)
                            }
                        }
                    }.distinct().sorted()
                    val rates = outputStatus.sampleRatesHz.filter { it > 0 }.distinct().sorted()
                    val capability = buildString {
                        if (depths.isNotEmpty()) append(depths.joinToString("/") { depth -> "$depth-bit" })
                        if (rates.isNotEmpty()) {
                            if (isNotEmpty()) append(" · ")
                            append("up to ${rateText(rates.last())}")
                        }
                    }.ifEmpty { "Not reported by Android" }
                    PipelineRow("Hardware Capability", capability)
                }

                if (outputStatus.routeKind == AudioRouting.Kind.USB) {
                    outputStatus.mixerPinDetail?.let {
                        PipelineRow("Mixer Pin", it)
                    }
                }
                val mixerText = when {
                    outputStatus.systemMixerRateHz != null -> {
                        val hal = outputStatus.halFormat
                        val mixerRate = outputStatus.systemMixerRateHz?.let(::rateText)
                        if (hal != null) {
                            "AudioFlinger Mixer $mixerRate, HAL $hal"
                        } else {
                            "AudioFlinger Mixer $mixerRate"
                        }
                    }
                    else -> null
                }
                mixerText?.let {
                    PipelineRow("System", it)
                }

                outputStatus.usbEndpointFormat?.takeIf {
                    outputStatus.routeKind == AudioRouting.Kind.USB
                }?.let {
                    PipelineRow("USB Device Capability", formatUsbCapability(it))
                    PipelineNote("Reported by Android for the connected USB device. This describes device capabilities and may differ from the active playback format.")
                }

                if (outputStatus.routeKind == AudioRouting.Kind.BLUETOOTH) {
                    val bt = outputStatus.bluetoothTelemetry
                    val isLeAudio = outputStatus.bluetoothProfile == "LE Audio" ||
                        bt?.transport == BluetoothTransport.LE_AUDIO
                    outputStatus.bluetoothProfile?.let { PipelineRow("Bluetooth", it) }
                    when {
                        isLeAudio -> PipelineRow(
                            "Codec",
                            stringResource(R.string.pipeline_codec_le_audio),
                        )
                        bt != null && bt.isConnected && bt.isA2dpCodec -> {
                            PipelineRow("Codec", bt.codecName)
                            bt.bitDepth?.let { PipelineRow("Codec Bits", "$it-bit") }
                            bt.sampleRateHz?.let {
                                PipelineRow("Codec Sample Rate", rateText(it))
                            }
                            PipelineRow("Codec Bitrate", bt.bitrateLabel)
                            bt.mode?.let { PipelineRow("Codec Mode", it) }
                        }
                        else -> PipelineRow("Codec", "System Managed")
                    }
                }

                if (outputStatus.fallbackReason != com.music.bitchord.playback.audio.FallbackReason.NONE) {
                    val isLeAudioRoute =
                        outputStatus.routeKind == AudioRouting.Kind.BLUETOOTH &&
                            (outputStatus.bluetoothProfile == "LE Audio" ||
                                outputStatus.bluetoothTelemetry?.transport ==
                                BluetoothTransport.LE_AUDIO)
                    val fallbackText = if (isLeAudioRoute) {
                        outputStatus.fallbackReason.label
                    } else {
                        outputStatus.fallbackDetail ?: outputStatus.fallbackReason.label
                    }
                    PipelineRow("Fallback", fallbackText)
                }
            }
        }
    }
}

/** The signal bus, the travelling pulse and the node rings behind the five stage icons. */
private fun DrawScope.drawSignalFlow(
    stageCenters: Map<Int, Offset>,
    flowAlpha: Float,
    pulseProgress: Float,
    interactionRadiusPx: Float,
) {
    if (stageCenters.size < 5) return

    val p0 = stageCenters[0] ?: return
    val p1 = stageCenters[1] ?: return
    val p2 = stageCenters[2] ?: return
    val p3 = stageCenters[3] ?: return
    val p4 = stageCenters[4] ?: return

    val xCenter = p0.x
    val y0 = p0.y
    val y4 = p4.y
    val totalHeight = y4 - y0
    if (totalHeight <= 0f) return

    val currentFlowAlpha = flowAlpha
    val currentProgress = pulseProgress
    val stagePoints = listOf(p0, p1, p2, p3, p4)
    val nodeRadius = 11.5.dp.toPx()

    // 1. Static Node-to-Node Signal Bus Segments (~2.dp, butt caps at node rims)
    val busAlpha = if (currentFlowAlpha > 0f) 0.22f + 0.06f * currentFlowAlpha else 0.18f
    val busStroke = 2.dp.toPx()

    for (i in 0 until stagePoints.size - 1) {
        val yStart = stagePoints[i].y + nodeRadius
        val yEnd = stagePoints[i + 1].y - nodeRadius
        if (yEnd > yStart) {
            drawLine(
                color = Color.White.copy(alpha = busAlpha),
                start = Offset(xCenter, yStart),
                end = Offset(xCenter, yEnd),
                strokeWidth = busStroke,
                cap = StrokeCap.Butt,
            )

            // Subtle ambient under-glow along the bus when powered
            if (currentFlowAlpha > 0f) {
                drawLine(
                    color = Color.White.copy(alpha = 0.05f * currentFlowAlpha),
                    start = Offset(xCenter, yStart),
                    end = Offset(xCenter, yEnd),
                    strokeWidth = 4.5.dp.toPx(),
                    cap = StrokeCap.Butt,
                )
            }
        }
    }

    // 2. Dynamic Travelling Signal Pulse along Segments (When Playing)
    if (currentFlowAlpha > 0f && currentProgress <= 0.95f) {
        val pulseVisibility = if (currentProgress <= 0.85f) {
            1f
        } else {
            (1f - (currentProgress - 0.85f) / 0.10f).coerceIn(0f, 1f)
        } * currentFlowAlpha

        if (pulseVisibility > 0.01f) {
            val s = (currentProgress / 0.85f).coerceIn(0f, 1f)
            val yPulse = y0 + s * totalHeight

            val tailLength = 38.dp.toPx()
            val leadLength = 8.dp.toPx()

            for (i in 0 until stagePoints.size - 1) {
                val yStart = stagePoints[i].y + nodeRadius
                val yEnd = stagePoints[i + 1].y - nodeRadius
                if (yEnd <= yStart) continue

                val pStart = max(yStart, yPulse - tailLength)
                val pEnd = min(yEnd, yPulse + leadLength)

                if (pEnd > pStart) {
                    // A. Soft Halo Line along Segment
                    val haloBrush = Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.60f to Color.White.copy(alpha = 0.14f * pulseVisibility),
                            0.88f to Color.White.copy(alpha = 0.28f * pulseVisibility),
                            1.0f to Color.Transparent,
                        ),
                        startY = yPulse - tailLength,
                        endY = yPulse + leadLength,
                    )
                    drawLine(
                        brush = haloBrush,
                        start = Offset(xCenter, pStart),
                        end = Offset(xCenter, pEnd),
                        strokeWidth = 6.dp.toPx(),
                        cap = StrokeCap.Butt,
                    )

                    // B. Brilliant Core Energy Line along Segment
                    val coreBrush = Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.50f to Color.White.copy(alpha = 0.45f * pulseVisibility),
                            0.86f to Color.White.copy(alpha = 0.98f * pulseVisibility),
                            1.0f to Color.Transparent,
                        ),
                        startY = yPulse - tailLength,
                        endY = yPulse + leadLength,
                    )
                    drawLine(
                        brush = coreBrush,
                        start = Offset(xCenter, pStart),
                        end = Offset(xCenter, pEnd),
                        strokeWidth = 2.25.dp.toPx(),
                        cap = StrokeCap.Butt,
                    )

                    // C. Leading Micro-Photon Pip (when pulse head is on this segment)
                    if (yPulse in yStart..yEnd) {
                        val headCenter = Offset(xCenter, yPulse)
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.35f * pulseVisibility),
                                    Color.Transparent,
                                ),
                                center = headCenter,
                                radius = 7.dp.toPx(),
                            ),
                            radius = 7.dp.toPx(),
                            center = headCenter,
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = 0.98f * pulseVisibility),
                            radius = 1.75.dp.toPx(),
                            center = headCenter,
                        )
                    }
                }
            }
        }
    }

    // 3. Precision Node Anchors & White Outline Glow at Each Stage
    for (i in stagePoints.indices) {
        val stageCenter = Offset(xCenter, stagePoints[i].y)
        val act = calculateStageActivation(i, currentProgress, currentFlowAlpha, stageCenters, interactionRadiusPx)

        // A. Dark Backing Base (Seamless with card, guarantees zero bleed into icon interior)
        drawCircle(
            color = Color(0xFF131315),
            radius = nodeRadius,
            center = stageCenter,
        )

        // B. Subtle White Ambient Halo (Restrained when idle, blooms gently when active)
        val haloAlpha = 0.10f + 0.24f * act * currentFlowAlpha
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to Color.White.copy(alpha = haloAlpha * 0.40f),
                    0.45f to Color.White.copy(alpha = haloAlpha),
                    1.0f to Color.Transparent,
                ),
                center = stageCenter,
                radius = nodeRadius + 5.dp.toPx(),
            ),
            radius = nodeRadius + 5.dp.toPx(),
            center = stageCenter,
        )

        // C. Active Outer Luminous Flare Ring (When pulse arrives)
        if (currentFlowAlpha > 0f && act > 0.02f) {
            drawCircle(
                color = Color.White.copy(alpha = 0.20f * act * currentFlowAlpha),
                radius = nodeRadius + 1.2.dp.toPx(),
                center = stageCenter,
                style = Stroke(width = 2.dp.toPx()),
            )
        }

        // D. Precision White Outline Micro-Ring (Crisp hardware boundary)
        val ringAlpha = (0.35f + 0.55f * act * currentFlowAlpha).coerceIn(0f, 1f)
        drawCircle(
            color = Color.White.copy(alpha = ringAlpha),
            radius = nodeRadius,
            center = stageCenter,
            style = Stroke(width = 1.dp.toPx()),
        )

        // E. High-Luminance Core Edge (When peak active)
        if (currentFlowAlpha > 0f && act > 0.05f) {
            drawCircle(
                color = Color.White.copy(alpha = 0.60f * act * currentFlowAlpha),
                radius = nodeRadius,
                center = stageCenter,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
    }
}

private fun calculateStageActivation(
    stageIndex: Int,
    progress: Float,
    flowAlpha: Float,
    stageCenters: Map<Int, Offset>,
    interactionRadiusPx: Float,
): Float {
    if (flowAlpha <= 0.001f || stageCenters.size < 5) return 0f
    val p0 = stageCenters[0] ?: return 0f
    val p4 = stageCenters[4] ?: return 0f
    val totalHeight = p4.y - p0.y
    if (totalHeight <= 0f) return 0f

    val targetY = stageCenters[stageIndex]?.y ?: return 0f

    val yPulse = if (progress <= 0.85f) {
        val s = (progress / 0.85f).coerceIn(0f, 1f)
        p0.y + s * totalHeight
    } else {
        p4.y
    }

    val dy = abs(yPulse - targetY)
    if (dy > interactionRadiusPx) return 0f

    val p = 1f - (dy / interactionRadiusPx)
    val raw = (0.5f - 0.5f * kotlin.math.cos(p * Math.PI.toFloat())).coerceIn(0f, 1f)

    val absorption = if (stageIndex == 4 && progress > 0.85f) {
        if (progress >= 0.95f) 0f else 1f - ((progress - 0.85f) / 0.10f)
    } else 1f

    return (raw * absorption * flowAlpha).coerceIn(0f, 1f)
}

@Composable
private fun PipelineTrackCard(title: String, artist: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .padding(horizontal = 14.dp)
            .background(
                Color.White.copy(alpha = 0.07f),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.82f),
            modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title.ifBlank { "Now Playing" },
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
                color = Color.White,
                maxLines = 1,
            )
            if (artist.isNotBlank()) {
                Text(
                    text = artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.68f),
                    maxLines = 1,
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.Waves,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.48f),
            modifier = Modifier.size(22.dp),
        )
    }
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) "%.1f MB".format(Locale.ROOT, mb)
    else "%.0f KB".format(Locale.ROOT, bytes / 1024.0)
}

/** One pipeline stage: an icon, its title, and the label/value rows under it. */
@Composable
private fun PipelineSection(
    stageIndex: Int,
    icon: ImageVector,
    title: String,
    columnCoordinates: LayoutCoordinates?,
    stageActivationProvider: (Int) -> Float,
    onStageIconPositioned: (Int, Offset) -> Unit,
    content: @Composable () -> Unit,
) {
    var iconCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(stageIndex) {
        delay(stageIndex * 70L)
        entrance.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow,
            ),
        )
    }

    fun reportCenter(child: LayoutCoordinates?, parent: LayoutCoordinates?) {
        if (child == null || parent == null || !child.isAttached || !parent.isAttached) return
        val center = parent.localPositionOf(
            child,
            Offset(child.size.width / 2f, child.size.height / 2f),
        )
        onStageIconPositioned(stageIndex, center)
    }

    // Covers the first pass, when the column may not have reported yet.
    LaunchedEffect(iconCoordinates, columnCoordinates) {
        reportCenter(iconCoordinates, columnCoordinates)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
            .graphicsLayer {
                alpha = entrance.value
                translationY = (1f - entrance.value) * 18.dp.toPx()
            },
    ) {
        // Left Column: Dedicated Icon / Signal Node lane (icon size strictly preserved at 15dp)
        Box(
            modifier = Modifier.size(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(15.dp)
                    .onGloballyPositioned { coords ->
                        iconCoordinates = coords
                        // The coordinates object never changes, so the effect
                        // above only runs once. A section growing when stats
                        // arrive moves every icon below it; track that here.
                        reportCenter(coords, columnCoordinates)
                    }
                    .graphicsLayer {
                        val act = stageActivationProvider(stageIndex)
                        alpha = (0.80f + 0.20f * act).coerceIn(0f, 1f)
                    },
            )
        }

        Spacer(Modifier.width(14.dp))

        // Right Column: Dedicated Information lane (Title + Telemetry Rows)
        Column(
            modifier = Modifier.weight(1f),
        ) {
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.W600,
                    letterSpacing = 0.5.sp,
                ),
                color = Color.White,
                modifier = Modifier
                    .padding(top = 3.dp)
                    .graphicsLayer {
                        val act = stageActivationProvider(stageIndex)
                        alpha = (0.65f + 0.32f * act).coerceIn(0f, 1f)
                    },
            )
            Spacer(Modifier.height(7.dp))
            content()
        }
    }
}

@Composable
private fun PipelineRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp),
    ) {
        val text = buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color.White)) {
                append("$label: ")
            }
            withStyle(SpanStyle(fontWeight = FontWeight.Normal, color = Color.White.copy(alpha = 0.82f))) {
                append(value)
            }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            ),
        )
    }
}

/** Hairline separator between stages, indented to align with the text column and clear the signal lane. */
@Composable
internal fun PipelineRule(modifier: Modifier = Modifier.padding(start = 52.dp, end = 16.dp)) {
    Box(
        modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(Color.White.copy(alpha = 0.14f)),
    )
}

/** Full-bleed closing action, [AlertAction]'s shape fixed to this screen's white-on-dark palette. */
@Composable
internal fun PipelineDoneAction(label: String, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .height(48.dp)
            .background(
                color = if (pressed) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.09f),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            )
            .clickable(
                indication = null,
                interactionSource = interactionSource,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.W600,
            ),
            color = Color.White,
        )
    }
}

@Composable
private fun PipelineNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = Color.White.copy(alpha = 0.60f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 1.dp, bottom = 4.dp),
    )
}

/** 44100 -> "44.1 kHz", 2822400 -> "2.8224 MHz". */
private fun rateText(hz: Int): String =
    NerdStats.megahertzLabel(hz) ?: "${"%.1f".format(Locale.ROOT, hz / 1000f).removeSuffix(".0")} kHz"

private val HZ_REGEX = Regex("""(\d+)\s*Hz""")

internal fun formatUsbCapability(raw: String): String {
    var formatted = raw
        .replace("PCM32", "PCM 32-bit")
        .replace("PCM24", "PCM 24-bit")
        .replace("PCM16", "PCM 16-bit")
        .replace("Float32", "Float 32-bit")

    formatted = HZ_REGEX.replace(formatted) { matchResult ->
        val hz = matchResult.groupValues[1].toIntOrNull()
            ?: return@replace matchResult.value
        rateText(hz)
    }
    return formatted
}

/** Mode names are proper nouns, shared with the equaliser screen. */
@Composable
private fun Surround3dMode.pipelineLabel(): String = stringResource(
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
