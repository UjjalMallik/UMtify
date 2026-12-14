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
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.dsd.DsdFilter
import com.music.bitchord.playback.dsd.DsdFormat
import com.music.bitchord.playback.audio.TransportType
import com.music.bitchord.playback.audio.signalPerfection
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val PIPELINE_ICON_TINT = Color.White.copy(alpha = 0.6f)

/**
 * Whether decoded samples are reaching the output unaltered, and what is
 * altering them when they aren't.
 *
 * Worth stating outright rather than leaving to be inferred from the rows
 * above it, because it is the one claim in this dialog a listener might act
 * on, and because the app otherwise breaks bit-exactness whenever the
 * equaliser or spatial audio is switched on without saying so anywhere.
 *
 * There are two independent ways to lose it, and the ordering names the
 * *first* one in the signal chain, which is also the first thing someone
 * would change to get it back:
 *
 * 1. A DSP stage is running. Every one of these is a filter or a gain, and
 *    none of them can run and leave the output bit-exact.
 * 2. The output encoding cannot carry the source — a 24-bit stream on a route
 *    that will not open a float track, or 32-bit integer PCM, which no route
 *    can carry. [outputExact] is the sink's own verdict on that; see
 *    `PrecisionAudioSink.publishOutputExactness`.
 *
 * Bit-Perfect Mode now turns off DSP and transitions when enabled, but the
 * verdict remains grounded in the live route and negotiated output: a setting
 * cannot claim bit transparency when Android is mixing or resampling.
 */
private fun bitExactVerdict(
    dsd: Boolean,
    outputExact: Boolean,
    outputExactDetail: String?,
    loudnessActive: Boolean,
    eqActive: Boolean,
    spatialActive: Boolean,
    gainActive: Boolean,
    resamplerPassthrough: Boolean,
    directTransport: TransportType?,
): String = when {
    // Not a fault to fix: there is no DSD output path (native DSD or DoP)
    // here, so the PCM conversion is a deviation every DSD track carries,
    // whatever the stages after it do.
    dsd -> "No — DSD converted to PCM"
    loudnessActive -> "No — loudness normalization"
    eqActive -> "No — equalizer"
    spatialActive -> "No — spatial audio"
    gainActive -> "No — gain active"
    !resamplerPassthrough -> "No — resampled"
    directTransport == null -> "No — Android AudioFlinger Mixer"
    outputExact -> when {
        directTransport == TransportType.DIRECT_USB -> "Yes — Direct USB Bit-Perfect"
        else -> "Yes — Direct AudioTrack Bit-Transparent"
    }
    else -> "No — ${outputExactDetail ?: "converted downstream"}"
}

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
    val outputStatus by AudioOutputStatus.current.collectAsStateWithLifecycle()
    val usbDac by com.music.bitchord.playback.audio.usb.UsbDacManager.state.collectAsStateWithLifecycle()

    val eqEnabled by AppSettings.equalizerEnabled.collectAsStateWithLifecycle()
    val eqPreset by AppSettings.equalizerPreset.collectAsStateWithLifecycle()
    val spatialAudio by AppSettings.spatialAudio.collectAsStateWithLifecycle()
    val surround3d by AppSettings.surround3d.collectAsStateWithLifecycle()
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
    val effectiveDspActive = !bitPerfectMode && !speakerBypass && outputStatus.dspAvailable && (
        eqEnabled || spatialAudio || surround3d || loudnessNormalization || studioMasterClarity ||
            skipSilence || smartFade || crossfadeSeconds > 0
        )
    val perfection = signalPerfection(
        source = nerdStats,
        output = outputStatus,
        bitPerfectRequested = bitPerfectMode && !speakerBypass,
        dspActive = effectiveDspActive,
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
            !bitPerfectMode && !speakerBypass && (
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
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SignalPerfectionCard(perfection)
                val trackTitle = nerdStats?.trackTitle?.takeIf { it.isNotBlank() }
                val trackArtist = nerdStats?.trackArtist?.takeIf { it.isNotBlank() }
                if (trackTitle != null || trackArtist != null) {
                    PipelineTrackCard(trackTitle.orEmpty(), trackArtist.orEmpty())
                }
            }
            Spacer(Modifier.height(14.dp))
            // 1. Track Info Stage
            val sourceName = nerdStats?.sourceName?.takeIf { it.isNotBlank() }
                ?: if (nerdStats?.locationUri?.startsWith("file:", ignoreCase = true) == true ||
                    nerdStats?.locationUri?.startsWith("content:", ignoreCase = true) == true ||
                    nerdStats?.locationUri?.startsWith("umtify://local", ignoreCase = true) == true
                ) "Local File" else "Not reported"
            // DSD is the one source whose own rate is not the rate the
            // rest of the pipeline runs at: DsdExtractor hands the
            // renderer 176.4 kHz PCM, so every stage after this one has
            // to be told that rate instead of the DSD bit rate.
            val dsdRateHz = nerdStats?.takeIf { it.mimeType?.startsWith("audio/dsd") == true }?.sampleRateHz
            val pcmRateHz = if (dsdRateHz != null) DsdFormat.PCM_RATE else nerdStats?.sampleRateHz
            val codec = NerdStats.codecLabel(nerdStats?.mimeType) ?: "Not reported"
            val format = nerdStats?.container?.let { "$codec ($it)" } ?: codec
            // A lossy codec has no bit depth of its own; the decoder's PCM
            // depth is not the source's, so it is only shown for lossless.
            val bitDepth = if (nerdStats?.isLossless == true) {
                nerdStats?.bitDepth?.let { "$it-bit" } ?: "Not reported"
            } else {
                val decodedDepth = when {
                    outputStatus.decoderOutputEncoding?.startsWith("Float32") == true -> "32-bit float"
                    outputStatus.decoderOutputEncoding?.startsWith("24-bit") == true -> "24-bit"
                    outputStatus.decoderOutputEncoding?.startsWith("32-bit") == true -> "32-bit"
                    else -> nerdStats?.bitDepth?.let { "$it-bit" } ?: "Not reported"
                }
                "$decodedDepth (Decoded)"
            }
            val sampleRate = nerdStats?.sampleRateHz?.let(::rateText) ?: "Not reported"
            val sourceClaim = buildList {
                nerdStats?.claimed?.bitDepth?.let { add("$it-bit") }
                nerdStats?.claimed?.sampleRateHz?.let { add(rateText(it)) }
            }.takeIf { it.isNotEmpty() }?.joinToString(" / ")
            val bitrate = nerdStats?.bitrateKbps?.let { "$it kbps" } ?: "Not reported"
            val decodedDepthForRate = when {
                outputStatus.decoderOutputEncoding?.startsWith("Float32") == true -> 32
                outputStatus.decoderOutputEncoding?.startsWith("24-bit") == true -> 24
                outputStatus.decoderOutputEncoding?.startsWith("32-bit") == true -> 32
                else -> nerdStats?.bitDepth
            }
            val pcmRate = nerdStats?.pcmDataRateKbps ?: run {
                val rate = nerdStats?.sampleRateHz
                val channels = nerdStats?.channels
                if (rate != null && decodedDepthForRate != null && channels != null) {
                    (rate.toLong() * decodedDepthForRate * channels / 1_000L).toInt()
                } else {
                    null
                }
            }
            val pcmDataRate = pcmRate?.let { "$it kbps" } ?: "Not reported"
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
                PipelineRow(stringResource(R.string.pipeline_format), format)
                PipelineRow(stringResource(R.string.pipeline_bit_depth), bitDepth)
                PipelineRow(stringResource(R.string.pipeline_sample_rate), sampleRate)
                sourceClaim?.let { PipelineRow("Source Claim (unverified)", it) }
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
                "DSD to PCM (native FIR decimator)"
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
                        val decoderFormat = outputStatus.decoderOutputEncoding ?: "Not reported"
                        val withRate = if (dsdRateHz != null) "$decoderFormat / ${rateText(DsdFormat.PCM_RATE)}" else decoderFormat
                        PipelineRow(stringResource(R.string.pipeline_format), withRate)
                    }

            // 3. Resampler Stage
            // For DSD this is the decimation DsdExtractor did: the one
            // step that actually changes the rate, so it is described
            // as what it is rather than as a resample, and its output
            // side is the PCM it produced, not the DSD rate.
            val inRate = dsdRateHz ?: nerdStats?.sampleRateHz
            val outRate = if (dsdRateHz != null) DsdFormat.PCM_RATE else outputStatus.actualSampleRateHz
            val isPassthrough = inRate != null && outRate != null && inRate == outRate
            val ioRateText = if (inRate != null && outRate != null) {
                "${rateText(inRate)} → ${rateText(outRate)}"
            } else if (inRate != null) {
                "${rateText(inRate)} → Not reported"
            } else if (outRate != null) {
                "Not reported → ${rateText(outRate)}"
            } else {
                "Not reported"
            }
            val resamplerType = when {
                dsdRateHz != null ->
                    "FIR decimation ×${dsdRateHz / DsdFormat.PCM_RATE}, ${DsdFormat.tapsFor(dsdRateHz)} taps"
                inRate == null || outRate == null -> "Not reported (rate unavailable)"
                isPassthrough -> "None"
                else -> "Resampler"
            }
            val cutoffText = if (dsdRateHz != null) rateText(DsdFilter.CUTOFF_HZ) else "Not applicable"
            val qualityText = when {
                dsdRateHz != null -> "DSD to PCM, full band below the cutoff"
                inRate == null || outRate == null -> "Not reported (rate unavailable)"
                isPassthrough -> "Passthrough"
                else -> "Resampled"
            }

                    PipelineRule()
                    PipelineSection(
                stageIndex = 2,
                icon = Icons.Rounded.Tune,
                title = if (dsdRateHz != null) "DSD to PCM" else stringResource(R.string.pipeline_resampler),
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
            val pcmFormat = outputStatus.dspFormat
            val dspRate = outputStatus.actualSampleRateHz ?: pcmRateHz
            val dspRateText = dspRate?.let(::rateText) ?: "Not reported"
            val eqPresetText = if (eqEnabled) {
                eqPreset.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
            } else {
                "Flat"
            }
            val stereoExpandText = if (spatialAudio) "250%" else "100%"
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
                    "2x (${ms}ms, $frames frames)"
                } else {
                    "Not reported"
                }
            } ?: "Not reported"

            // Loudness reads before the rest of the DSP stage because
            // that is the order the samples meet them in — see
            // [DspChain] on why the level correction goes first.
            val loudnessGainText = when {
                speakerBypass -> "Temporarily bypassed on phone speaker"
                bitPerfectMode -> "Bypassed (0.0 dB)"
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
                bitPerfectMode -> "Bit-Perfect bypass active"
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
                PipelineRow(stringResource(R.string.pipeline_eq_preset), if (bitPerfectMode || speakerBypass) "Bypassed" else if (studioMasterClarity) "Studio Master Clarity (Active)" else eqPresetText)
                PipelineRow(stringResource(R.string.pipeline_stereo_expand), if (bitPerfectMode || speakerBypass) "Bypassed" else stereoExpandText)
                PipelineRow(stringResource(R.string.pipeline_buffers), buffersText)
                PipelineRow(stringResource(R.string.pipeline_output_api), outputStatus.sink.ifBlank { "AAudio" })
                // The verdict, rather than the settings. Names whichever
                // stage is altering samples — or, when none is, whether
                // the route can carry the decoder's own encoding —
                // instead of leaving the reader to infer it from four
                // rows above.
                PipelineRow(
                    stringResource(R.string.pipeline_bit_exact),
                    bitExactVerdict(
                        dsd = dsdRateHz != null,
                        outputExact = outputStatus.outputExact,
                        outputExactDetail = outputStatus.outputExactDetail,
                        loudnessActive = effectiveDspActive && loudnessNormalization &&
                            outputStatus.loudnessGainDb != null,
                        eqActive = effectiveDspActive && (eqEnabled || studioMasterClarity),
                        spatialActive = effectiveDspActive && (spatialAudio || surround3d),
                        gainActive = effectiveDspActive && loudnessNormalization &&
                            outputStatus.loudnessGainDb != null,
                        resamplerPassthrough = isPassthrough,
                        directTransport = when {
                            outputStatus.transportType == TransportType.DIRECT_USB -> TransportType.DIRECT_USB
                            outputStatus.directPlaybackActual -> outputStatus.transportType
                            else -> null
                        },
                    ),
                )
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
            val audioTrackText = when {
                audioTrackEncoding != null && audioTrackRate != null ->
                    "$audioTrackEncoding / ${rateText(audioTrackRate)}"
                audioTrackEncoding != null -> audioTrackEncoding
                audioTrackRate != null -> rateText(audioTrackRate)
                else -> "Not reported"
            }
            // What the track itself is, independent of how it is delivered.
            val sourceFormatText = buildString {
                val depth = nerdStats?.bitDepth
                val sourceRate = dsdRateHz ?: nerdStats?.sampleRateHz
                if (depth != null) append("$depth-bit")
                else if (nerdStats?.isLossless != true) {
                    append(
                        when {
                            outputStatus.decoderOutputEncoding?.startsWith("Float32") == true -> "32-bit float (Decoded)"
                            outputStatus.decoderOutputEncoding?.startsWith("24-bit") == true -> "24-bit (Decoded)"
                            outputStatus.decoderOutputEncoding?.startsWith("32-bit") == true -> "32-bit (Decoded)"
                            else -> "16-bit (Decoded)"
                        },
                    )
                }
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
                PipelineRow("Transport", outputStatus.transportType.label)
                val hiFiModeText = when {
                    outputStatus.directPlaybackActual &&
                        outputStatus.directSupport?.isOffloadSupported == true ->
                        "Hardware Offload"
                    outputStatus.directPlaybackActual ->
                        "Supported on Device · Direct"
                    outputStatus.directPlaybackSupported ->
                        "Supported on Device · Framework Mixed"
                    else ->
                        "Framework Mixed"
                }
                PipelineRow("Hi-Fi Mode", hiFiModeText)

                val directStatusText = when {
                    outputStatus.transportType == com.music.bitchord.playback.audio.TransportType.DIRECT_USB ->
                        "Active (Direct Userspace USB)"
                    outputStatus.directPlaybackActual ->
                        "Active (Direct AudioTrack, Bypasses Mixer)"
                    outputStatus.directPlaybackRejected ->
                        "Rejected"
                    outputStatus.directPlaybackSupported ->
                        "Supported (Framework Mixed)"
                    else ->
                        "Not Supported (Mixed Path)"
                }
                PipelineRow("Direct", directStatusText)
                // Three separate facts, deliberately not merged into one
                // "format" claim: what the track itself is, what the hardware
                // can accept, and what Android is actually delivering now.
                PipelineRow("Source Format", sourceFormatText)
                PipelineRow("Active AudioTrack", audioTrackText)
                PipelineRow("Audio Session ID", if (audioSessionId > 0) audioSessionId.toString() else "Not reported")
                outputStatus.bufferSize?.let { PipelineRow("Buffer Size", "$it bytes") }

                // Hardware DAC Capability — only facts Android actually
                // reports. A DAC that advertises nothing shows "Not reported"
                // rather than an assumed 24-bit/384 kHz.
                if (usbDac.isConnected) {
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
                        PipelineRow("Best Mixer", usbDac.supportedMixerFormats.first().label())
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

                val mixerText = when {
                    outputStatus.transportType == com.music.bitchord.playback.audio.TransportType.DIRECT_USB ->
                        "Direct (Bypasses System Mixer)"
                    outputStatus.directPlaybackActual ->
                        "Direct path active; endpoint format not independently verified"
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

                outputStatus.usbEndpointFormat?.let {
                    PipelineRow("USB Device Capability", formatUsbCapability(it))
                    PipelineNote("Reported by Android for the connected USB device. This describes device capabilities and may differ from the active playback format.")
                }

                if (outputStatus.routeKind == com.music.bitchord.playback.AudioRouting.Kind.BLUETOOTH) {
                    val bt = outputStatus.bluetoothTelemetry
                    outputStatus.bluetoothProfile?.let { PipelineRow("Bluetooth", it) }
                    if (bt != null && bt.isConnected) {
                        PipelineRow("Codec", if (bt.hasNamedCodec) bt.codecName else "System Managed")
                        bt.bitDepth?.let { PipelineRow("Codec Bits", "$it-bit") }
                        bt.sampleRateHz?.let { PipelineRow("Codec Sample Rate", rateText(it)) }
                        PipelineRow("Codec Bitrate", bt.bitrateLabel)
                        bt.mode?.let { PipelineRow("Codec Mode", it) }
                    } else {
                        PipelineRow("Codec", "System Managed")
                    }
                }

                if (outputStatus.fallbackReason != com.music.bitchord.playback.audio.FallbackReason.NONE) {
                    val fallbackText = outputStatus.fallbackDetail ?: outputStatus.fallbackReason.label
                    PipelineRow("Fallback", fallbackText)
                }
            }
        }
    }
}

@Composable
private fun SignalPerfectionCard(score: com.music.bitchord.playback.audio.SignalPerfection) {
    val animatedScore by animateFloatAsState(
        targetValue = score.percentage.toFloat(),
        animationSpec = tween(420),
        label = "signalPerfection",
    )
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .padding(horizontal = 14.dp)
            .background(
                Brush.linearGradient(listOf(Color(0xFF17362F), Color(0xFF17242C), Color(0xFF242331))),
                shape,
            )
            .border(1.dp, Color(0xFF79D9B3).copy(alpha = 0.3f), shape)
            .padding(14.dp),
    ) {
        Text(
            "SIGNAL PERFECTION",
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
            color = Color.White.copy(alpha = 0.72f),
        )
        Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 4.dp)) {
            Text(
                "${animatedScore.toInt()}%",
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.W700),
                color = Color(0xFF9CF0CA),
            )
            Text(
                score.descriptor,
                modifier = Modifier.padding(start = 10.dp, bottom = 5.dp),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W700),
                color = Color.White,
            )
        }
        Text(
            score.breakdown,
            modifier = Modifier.padding(top = 5.dp),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.76f),
        )
        Text(
            "Estimated from reported source, output format, rate, processing and route; not a standardized measurement.",
            modifier = Modifier.padding(top = 5.dp),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.56f),
        )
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

internal fun formatUsbCapability(raw: String): String {
    var formatted = raw
        .replace("PCM32", "PCM 32-bit")
        .replace("PCM24", "PCM 24-bit")
        .replace("PCM16", "PCM 16-bit")
        .replace("Float32", "Float 32-bit")

    val hzRegex = Regex("""(\d+)\s*Hz""")
    formatted = hzRegex.replace(formatted) { matchResult ->
        val hz = matchResult.groupValues[1].toIntOrNull()
            ?: return@replace matchResult.value
        rateText(hz)
    }
    return formatted
}
