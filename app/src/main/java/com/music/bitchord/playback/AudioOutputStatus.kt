/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.music.bitchord.playback

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import com.music.bitchord.data.settings.OutputPcmMode
import com.music.bitchord.playback.audio.DirectAudioProbe
import com.music.bitchord.playback.audio.FallbackReason
import com.music.bitchord.playback.audio.OutputNegotiationResult
import com.music.bitchord.playback.audio.PcmEncoding
import com.music.bitchord.playback.audio.TransportType
import com.music.bitchord.playback.audio.bluetooth.BluetoothTelemetry
import com.music.bitchord.playback.audio.usb.DirectUsbProbeResult
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Live facts about the Android output route and negotiated audio pipeline,
 * kept separate from source-format statistics.
 *
 * This snapshot transparently reports:
 * - Route kind and active transport (AudioTrack, AudioTrack (Direct), or Direct USB)
 * - Actual decoder output format, DSP format, and AudioTrack format
 * - Direct playback support status (Android 13+ AudioManager direct profiles)
 * - Realtime Bluetooth codec configuration and telemetry (LDAC, LHDC, AAC, SBC)
 * - Exact fallback reason and explanation if fallback occurred
 * - Downstream system mixer sample rate (e.g. 48 kHz AudioFlinger)
 */
object AudioOutputStatus {
    data class Snapshot(
        val sink: String = "AudioTrack",
        val requestedPcmMode: OutputPcmMode = OutputPcmMode.PCM_16,
        val deviceName: String = "System default",
        /**
         * The [AudioDeviceInfo.getId] of whatever [deviceName] names — the exact
         * device the player resolved and is rendering to, not a second guess at
         * it. The output picker and the caption under the transport both mark
         * their "active" row off this rather than recomputing their own answer,
         * which is what let the two disagree.
         */
        val activeDeviceId: Int? = null,
        val isBuiltInSpeaker: Boolean = false,
        val sampleRatesHz: IntArray = IntArray(0),
        val encodings: IntArray = IntArray(0),
        val isUsb: Boolean = false,
        val routeKind: AudioRouting.Kind = AudioRouting.Kind.PHONE,
        val requestedTransportType: TransportType = TransportType.AUDIO_TRACK,
        val transportType: TransportType = TransportType.AUDIO_TRACK,
        val actualEncoding: Int? = null,
        val actualSampleRateHz: Int? = null,
        val floatFallback: Boolean = false,
        val fallbackReason: FallbackReason = FallbackReason.NONE,
        val fallbackDetail: String? = null,
        val systemMixerRateHz: Int? = null,
        val decoderName: String? = null,
        val bufferSize: Int? = null,
        val decoderOutputEncoding: String? = null,
        val dspFormat: String = "Float32",
        /**
         * Whether the DSP chain can run on the playing track at all.
         *
         * False only on the sink's legacy path, which a stream that was never
         * decoded to linear PCM takes — a passthrough or offload bitstream.
         * There is nothing to filter there, so the equaliser and spatial audio
         * are genuinely inert, and the equaliser screen says so.
         *
         * Notably *not* tied to the output encoding. The DSP chain runs inside
         * `PrecisionAudioSink`, upstream of Media3's own processor list, so a
         * float AudioTrack makes no difference to it — an older readout keyed
         * off exactly that and spent months telling people their equaliser was
         * off while it was working.
         */
        val dspAvailable: Boolean = true,
        val directUsbProbe: DirectUsbProbeResult? = null,
        val directSupport: DirectAudioProbe.DirectSupport? = null,
        val directPlaybackSupported: Boolean = false,
        val directPlaybackSelected: Boolean = false,
        val directPlaybackRequested: Boolean = false,
        val directPlaybackActual: Boolean = false,
        val directPlaybackRejected: Boolean = false,
        val directPlaybackDetail: String? = null,
        val halFormat: String? = null,
        val usbEndpointFormat: String? = null,
        val bluetoothTelemetry: BluetoothTelemetry? = null,
        /**
         * The Bluetooth transport profile the active sink actually uses ("A2DP",
         * "LE Audio"), or null when the route is not Bluetooth. [routeKind] alone
         * cannot answer this: BLUETOOTH covers classic A2DP and every LE Audio
         * device type, so naming the profile off the route kind mislabels LE
         * Audio earbuds and hearing aids as A2DP.
         */
        val bluetoothProfile: String? = null,
        val negotiationResult: OutputNegotiationResult? = null,
        /**
         * Whether the output encoding carries the decoder's samples intact.
         *
         * Only the encoding half of bit-exactness: it says the trip from
         * `PcmBoundary` to AudioTrack loses nothing, not that the listener has
         * every DSP stage switched off. A 24-bit stream on a route that will
         * not open a float track is false here, with [outputExactDetail]
         * naming why. See `PrecisionAudioSink.publishOutputExactness`.
         */
        val outputExact: Boolean = false,
        val outputExactDetail: String? = null,
        /**
         * Gain loudness normalization is applying to the playing track, in dB,
         * or null when it is off or YouTube offered no figure for this track.
         */
        val loudnessGainDb: Float? = null,
        /** YouTube's own normalization figure for the playing track, in dB, when known. */
        val loudnessLufs: Float? = null,
        /** True while a crossfade/Automix transition is audibly blending two tracks. */
        val crossfadeActive: Boolean = false,
        /** Active player's volume (1.0 = unity). Below 1.0 samples are scaled. */
        val playerVolume: Float = 1f,
        /** Active player's playback speed (1.0 = native rate). */
        val playbackSpeed: Float = 1f,
        /**
         * Mixer-pinning outcome for the USB route, e.g.
         * "No bit-perfect mixer format for 44100 Hz". Null when not applicable.
         */
        val mixerPinDetail: String? = null,
        /**
         * The dedicated bit-perfect sink (Phase 4) owns the AudioTrack right
         * now. Written by the audible player's routing sink only.
         */
        val directPathActive: Boolean = false,
        /**
         * Direct path *and* verified: bit-perfect mixer pin read back exact
         * for the track format and `AudioTrack.getRoutedDevice()` is the USB
         * DAC. The only state allowed to print "Bit-Perfect (verified…)".
         */
        val directPathVerified: Boolean = false,
        /** Human detail for the direct path, or why it is not verified. */
        val directPathDetail: String? = null,
        /** `AudioTrack.getRoutedDevice()` product name, when read back. */
        val routedDeviceName: String? = null,
        /** Direct track underrun count, when the direct path is active. */
        val underrunCount: Int? = null,
        /**
         * Real active AudioTrack/ExoPlayer audio session id, read back
         * from the player once a track exists. Null/0 = not yet
         * reported; the pipeline sheet must not invent one.
         */
        val audioSessionId: Int? = null,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Snapshot) return false
            return sink == other.sink &&
                requestedPcmMode == other.requestedPcmMode &&
                deviceName == other.deviceName &&
                activeDeviceId == other.activeDeviceId &&
                isBuiltInSpeaker == other.isBuiltInSpeaker &&
                sampleRatesHz.contentEquals(other.sampleRatesHz) &&
                encodings.contentEquals(other.encodings) &&
                isUsb == other.isUsb &&
                routeKind == other.routeKind &&
                requestedTransportType == other.requestedTransportType &&
                transportType == other.transportType &&
                actualEncoding == other.actualEncoding &&
                actualSampleRateHz == other.actualSampleRateHz &&
                floatFallback == other.floatFallback &&
                fallbackReason == other.fallbackReason &&
                fallbackDetail == other.fallbackDetail &&
                systemMixerRateHz == other.systemMixerRateHz &&
                decoderName == other.decoderName &&
                bufferSize == other.bufferSize &&
                decoderOutputEncoding == other.decoderOutputEncoding &&
                dspFormat == other.dspFormat &&

                dspAvailable == other.dspAvailable &&
                directUsbProbe == other.directUsbProbe &&
                directSupport == other.directSupport &&
                directPlaybackSupported == other.directPlaybackSupported &&
                directPlaybackSelected == other.directPlaybackSelected &&
                directPlaybackRequested == other.directPlaybackRequested &&
                directPlaybackActual == other.directPlaybackActual &&
                directPlaybackRejected == other.directPlaybackRejected &&
                directPlaybackDetail == other.directPlaybackDetail &&
                halFormat == other.halFormat &&
                usbEndpointFormat == other.usbEndpointFormat &&
                bluetoothTelemetry == other.bluetoothTelemetry &&
                bluetoothProfile == other.bluetoothProfile &&
                negotiationResult == other.negotiationResult &&
                outputExact == other.outputExact &&
                outputExactDetail == other.outputExactDetail &&
                loudnessGainDb == other.loudnessGainDb &&
                loudnessLufs == other.loudnessLufs &&
                crossfadeActive == other.crossfadeActive &&
                playerVolume == other.playerVolume &&
                playbackSpeed == other.playbackSpeed &&
                mixerPinDetail == other.mixerPinDetail &&
                directPathActive == other.directPathActive &&
                directPathVerified == other.directPathVerified &&
                directPathDetail == other.directPathDetail &&
                routedDeviceName == other.routedDeviceName &&
                underrunCount == other.underrunCount &&
                audioSessionId == other.audioSessionId
        }

        override fun hashCode(): Int {
            var result = sink.hashCode()
            result = 31 * result + requestedPcmMode.hashCode()
            result = 31 * result + deviceName.hashCode()
            result = 31 * result + (activeDeviceId ?: 0)
            result = 31 * result + isBuiltInSpeaker.hashCode()
            result = 31 * result + sampleRatesHz.contentHashCode()
            result = 31 * result + encodings.contentHashCode()
            result = 31 * result + isUsb.hashCode()
            result = 31 * result + routeKind.hashCode()
            result = 31 * result + requestedTransportType.hashCode()
            result = 31 * result + transportType.hashCode()
            result = 31 * result + (actualEncoding ?: 0)
            result = 31 * result + (actualSampleRateHz ?: 0)
            result = 31 * result + floatFallback.hashCode()
            result = 31 * result + fallbackReason.hashCode()
            result = 31 * result + (fallbackDetail?.hashCode() ?: 0)
            result = 31 * result + (systemMixerRateHz ?: 0)
            result = 31 * result + (decoderName?.hashCode() ?: 0)
            result = 31 * result + (bufferSize ?: 0)
            result = 31 * result + (decoderOutputEncoding?.hashCode() ?: 0)
            result = 31 * result + dspFormat.hashCode()

            result = 31 * result + dspAvailable.hashCode()
            result = 31 * result + (directUsbProbe?.hashCode() ?: 0)
            result = 31 * result + (directSupport?.hashCode() ?: 0)
            result = 31 * result + directPlaybackSupported.hashCode()
            result = 31 * result + directPlaybackSelected.hashCode()
            result = 31 * result + directPlaybackRequested.hashCode()
            result = 31 * result + directPlaybackActual.hashCode()
            result = 31 * result + directPlaybackRejected.hashCode()
            result = 31 * result + (directPlaybackDetail?.hashCode() ?: 0)
            result = 31 * result + (halFormat?.hashCode() ?: 0)
            result = 31 * result + (usbEndpointFormat?.hashCode() ?: 0)
            result = 31 * result + (bluetoothTelemetry?.hashCode() ?: 0)
            result = 31 * result + (bluetoothProfile?.hashCode() ?: 0)
            result = 31 * result + (negotiationResult?.hashCode() ?: 0)
            result = 31 * result + outputExact.hashCode()
            result = 31 * result + (outputExactDetail?.hashCode() ?: 0)
            result = 31 * result + (loudnessGainDb?.hashCode() ?: 0)
            result = 31 * result + (loudnessLufs?.hashCode() ?: 0)
            result = 31 * result + crossfadeActive.hashCode()
            result = 31 * result + playerVolume.hashCode()
            result = 31 * result + playbackSpeed.hashCode()
            result = 31 * result + (mixerPinDetail?.hashCode() ?: 0)
            result = 31 * result + directPathActive.hashCode()
            result = 31 * result + directPathVerified.hashCode()
            result = 31 * result + (directPathDetail?.hashCode() ?: 0)
            result = 31 * result + (routedDeviceName?.hashCode() ?: 0)
            result = 31 * result + (underrunCount ?: 0)
            result = 31 * result + (audioSessionId ?: 0)
            return result
        }
    }

    val current = MutableStateFlow(Snapshot())

    fun publish(
        manager: AudioManager,
        requestedPcmMode: OutputPcmMode,
        preferred: AudioDeviceInfo?,
        floatEnabled: Boolean,
        routeKind: AudioRouting.Kind? = null,
        directUsbProbe: DirectUsbProbeResult? = null,
        directSupport: DirectAudioProbe.DirectSupport? = null,
        bluetoothTelemetry: BluetoothTelemetry? = null,
        systemMixerRateHz: Int? = null,
    ) {
        val device = preferred ?: manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.isSink }
        val isUsbDevice = device?.type in setOf(
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
        )
        val computedRouteKind = routeKind ?: when {
            isUsbDevice -> AudioRouting.Kind.USB
            device?.type in setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                AudioDeviceInfo.TYPE_HEARING_AID,
            ) -> AudioRouting.Kind.BLUETOOTH
            device?.type in setOf(
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_AUX_LINE,
            ) -> AudioRouting.Kind.WIRED
            device?.type in setOf(
                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_HDMI_ARC,
            ) -> AudioRouting.Kind.HDMI
            else -> AudioRouting.Kind.PHONE
        }

        val bluetoothProfile = when (device?.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "A2DP"
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
            -> "LE Audio"
            AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing Aid"
            else -> null
        }

        // Capability only: a UAC2 probe candidate or a direct-capable profile
        // does not mean audio is bypassing AudioFlinger. There is no
        // userspace writer (DIRECT_USB); the transport is always AudioTrack,
        // and only the direct sink's read-back verification (see
        // evaluateActualPath) may claim bit-perfect.
        val isDirectUsbCandidate = directUsbProbe?.isDirectUsbCandidate == true && isUsbDevice
        val isDirectAudioTrack = directSupport?.isDirectSupported == true && computedRouteKind != AudioRouting.Kind.PHONE
        val transport = TransportType.AUDIO_TRACK

        val fallback = requestedPcmMode == OutputPcmMode.FLOAT_32 && !floatEnabled
        val (reason, detail) = when {
            computedRouteKind == AudioRouting.Kind.PHONE && fallback ->
                Pair(FallbackReason.ROUTE_LIMITATION, "Speaker output capped at 16-bit to avoid OEM mixer distortion")
            computedRouteKind == AudioRouting.Kind.USB && fallback ->
                Pair(
                    FallbackReason.ROUTE_LIMITATION,
                    directUsbProbe?.diagnosticReason ?: "USB route does not advertise Float32 output",
                )
            computedRouteKind == AudioRouting.Kind.BLUETOOTH && fallback -> {
                val btCode = bluetoothTelemetry?.codecName?.let { " ($it)" }.orEmpty()
                Pair(FallbackReason.ROUTE_LIMITATION, "Bluetooth route$btCode does not advertise Float32 output")
            }
            fallback ->
                Pair(FallbackReason.ROUTE_LIMITATION, "${computedRouteKind.name} route does not advertise Float32")
            else ->
                Pair(FallbackReason.NONE, null)
        }

        val baseSnapshot = current.value.copy(
            requestedPcmMode = requestedPcmMode,
            deviceName = device?.productName?.toString()?.ifBlank { null } ?: "System default",
            activeDeviceId = device?.id,
            isBuiltInSpeaker = device?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            sampleRatesHz = device?.sampleRates ?: IntArray(0),
            encodings = device?.encodings ?: IntArray(0),
            isUsb = isUsbDevice,
            bluetoothProfile = bluetoothProfile,
            routeKind = computedRouteKind,
            requestedTransportType = transport,
            transportType = transport,
            floatFallback = fallback,
            fallbackReason = reason,
            fallbackDetail = detail,
            // The AudioFlinger mixing rate, read from the framework rather than
            // assumed to be 48 kHz. Null when it is not reported.
            systemMixerRateHz = systemMixerRateHz ?: if (isUsbDevice) {
                manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 }
            } else {
                null
            },
            directUsbProbe = directUsbProbe,
            directSupport = directSupport,
            directPlaybackSupported = directSupport?.isDirectSupported == true,
            directPlaybackSelected = false,
            directPlaybackDetail = directSupport?.description,
            bluetoothTelemetry = bluetoothTelemetry,
        )
        current.value = evaluateActualPath(baseSnapshot)
    }

    fun publishNegotiation(result: OutputNegotiationResult) {
        val baseSnapshot = current.value.copy(
            negotiationResult = result,
            routeKind = result.route.kind,
            requestedTransportType = result.output.transport,
            transportType = result.output.transport,
            directPlaybackSupported = result.route.directSupport.isDirectSupported,
            directPlaybackSelected = false,
            directPlaybackDetail = result.route.directSupport.description,
            directSupport = result.route.directSupport,
            deviceName = if (result.route.deviceName.isNotBlank()) result.route.deviceName else current.value.deviceName,
            isUsb = result.route.kind == AudioRouting.Kind.USB,
            sampleRatesHz = if (result.route.advertisedSampleRates.isNotEmpty()) {
                result.route.advertisedSampleRates.toIntArray()
            } else {
                current.value.sampleRatesHz
            },
            encodings = if (result.route.advertisedEncodings.isNotEmpty()) {
                result.route.advertisedEncodings.toIntArray()
            } else {
                current.value.encodings
            },
            bluetoothProfile = if (result.route.kind == AudioRouting.Kind.BLUETOOTH) current.value.bluetoothProfile else null,
            bluetoothTelemetry = if (result.route.kind == AudioRouting.Kind.BLUETOOTH) result.route.bluetoothTelemetry else null,
            fallbackReason = result.output.fallbackReason,
            fallbackDetail = result.output.fallbackDetail,
            systemMixerRateHz = result.output.systemMixerRateHz,
            // decoderOutputEncoding and dspFormat are deliberately not taken from
            // the negotiation. The negotiator predicts a route; it never sees a
            // decoder buffer, so both of those fields are constants there
            // ("Float32"). [publishDsp] carries the measured values, written by
            // the sink once it has a real format in hand — and since this runs on
            // every route change and on every Bluetooth telemetry tick, copying
            // the constants here overwrote the measurement within milliseconds
            // and left both rows reading "Float32" forever.
        )
        current.value = evaluateActualPath(baseSnapshot)
    }

    /**
     * Resets track-specific statistics upon transition to a new track so the previous track's
     * decoder name, encoding, loudness metrics, and exactness flags do not linger across track boundaries.
     */
    fun onTrackTransition() {
        current.value = current.value.copy(
            decoderName = null,
            decoderOutputEncoding = null,
            outputExact = false,
            outputExactDetail = null,
            loudnessGainDb = null,
            loudnessLufs = null,
            negotiationResult = null,
        )
    }

    fun publishDecoder(decoderName: String?) {
        if (current.value.decoderName == decoderName) return
        current.value = current.value.copy(decoderName = decoderName)
    }

    fun publishDsp(
        decoderOutputEncoding: String?,
        dspFormat: String = "Float32",
        dspAvailable: Boolean = true,
    ) {
        val snapshot = current.value
        if (snapshot.decoderOutputEncoding == decoderOutputEncoding &&
            snapshot.dspFormat == dspFormat &&
            snapshot.dspAvailable == dspAvailable
        ) return
        current.value = snapshot.copy(
            decoderOutputEncoding = decoderOutputEncoding,
            dspFormat = dspFormat,
            dspAvailable = dspAvailable,
        )
    }

    /**
     * Whether the output encoding carries the decoder's samples intact, and why
     * not when it doesn't. Written only by the sink the listener can hear — see
     * `PrecisionAudioSink.isAudible`.
     */
    fun publishOutputExactness(exact: Boolean, detail: String?) {
        val snapshot = current.value
        if (snapshot.outputExact == exact && snapshot.outputExactDetail == detail) return
        current.value = snapshot.copy(
            outputExact = exact,
            outputExactDetail = detail,
        )
    }

    /**
     * What loudness normalization is doing to the playing track. Nulls mean
     * "nothing" — off, or YouTube offered no figure for this track — and are
     * what the readout shows as inactive.
     */
    fun publishLoudness(gainDb: Float?, lufs: Float?) {
        val snapshot = current.value
        if (snapshot.loudnessGainDb == gainDb && snapshot.loudnessLufs == lufs) return
        current.value = snapshot.copy(loudnessGainDb = gainDb, loudnessLufs = lufs)
    }

    /**
     * Live playback state the bit-exact verdict needs: whether a crossfade is
     * blending, the player's volume, and its speed. Written by the service;
     * no-ops when nothing changed so collectors are not churned.
     */
    fun publishPlaybackState(crossfadeActive: Boolean, playerVolume: Float, playbackSpeed: Float) {
        val snapshot = current.value
        if (snapshot.crossfadeActive == crossfadeActive &&
            snapshot.playerVolume == playerVolume &&
            snapshot.playbackSpeed == playbackSpeed
        ) return
        current.value = snapshot.copy(
            crossfadeActive = crossfadeActive,
            playerVolume = playerVolume,
            playbackSpeed = playbackSpeed,
        )
    }

    /** Mixer-pinning outcome (see [Snapshot.mixerPinDetail]). */
    fun publishMixerPinDetail(detail: String?) {
        if (current.value.mixerPinDetail == detail) return
        current.value = current.value.copy(mixerPinDetail = detail)
    }

    @Volatile private var lastUnderrunPublishMs: Long = 0L

    /**
     * Direct bit-perfect sink read-back (Phase 4). Written only by the
     * audible player's routing sink; a no-op when nothing changed so the
     * sink's once-a-second telemetry poll does not churn collectors.
     */
    fun publishDirectPath(
        active: Boolean,
        verified: Boolean,
        detail: String?,
        routedDeviceName: String?,
        underrunCount: Int?,
        encoding: Int? = null,
        sampleRateHz: Int? = null,
        bufferSize: Int? = null,
    ) {
        val snapshot = current.value
        if (snapshot.directPathActive == active &&
            snapshot.directPathVerified == (active && verified) &&
            snapshot.directPathDetail == detail &&
            snapshot.routedDeviceName == routedDeviceName &&
            snapshot.underrunCount == underrunCount &&
            (encoding == null || snapshot.actualEncoding == encoding) &&
            (sampleRateHz == null || snapshot.actualSampleRateHz == sampleRateHz) &&
            (bufferSize == null || snapshot.bufferSize == bufferSize)
        ) return
        // Underrun count alone changing every telemetry poll copied the
        // whole snapshot and churned every collector once a second on
        // the playback thread; publish it at most every five seconds.
        val underrunOnly = snapshot.directPathActive == active &&
            snapshot.directPathVerified == (active && verified) &&
            snapshot.directPathDetail == detail &&
            snapshot.routedDeviceName == routedDeviceName &&
            (encoding == null || snapshot.actualEncoding == encoding) &&
            (sampleRateHz == null || snapshot.actualSampleRateHz == sampleRateHz) &&
            (bufferSize == null || snapshot.bufferSize == bufferSize)
        val nowMs = System.currentTimeMillis()
        if (underrunOnly && nowMs - lastUnderrunPublishMs < 5_000L) return
        if (underrunOnly) lastUnderrunPublishMs = nowMs
        val next = snapshot.copy(
            directPathActive = active,
            directPathVerified = active && verified,
            directPathDetail = detail,
            routedDeviceName = routedDeviceName,
            underrunCount = underrunCount,
            actualEncoding = encoding ?: snapshot.actualEncoding,
            actualSampleRateHz = sampleRateHz ?: snapshot.actualSampleRateHz,
            bufferSize = bufferSize ?: snapshot.bufferSize,
        )
        val evaluated = evaluateActualPath(next)
        if (evaluated != snapshot) current.value = evaluated
    }

    /** Real session id read back from the player/AudioTrack; ignores unset. */
    fun publishAudioSessionId(sessionId: Int) {
        if (sessionId <= 0 || current.value.audioSessionId == sessionId) return
        current.value = current.value.copy(audioSessionId = sessionId)
    }

    fun publishAudioTrack(encoding: Int, sampleRateHz: Int, bufferSize: Int? = null) {
        val existing = current.value
        if (existing.actualEncoding == encoding &&
            existing.actualSampleRateHz == sampleRateHz &&
            (bufferSize == null || existing.bufferSize == bufferSize)
        ) return
        val isFloat = encoding == AudioFormat.ENCODING_PCM_FLOAT
        val baseSnapshot = current.value.copy(
            actualEncoding = encoding,
            actualSampleRateHz = sampleRateHz,
            bufferSize = bufferSize ?: current.value.bufferSize,
            floatFallback = current.value.requestedPcmMode == OutputPcmMode.FLOAT_32 && !isFloat,
        )
        current.value = evaluateActualPath(baseSnapshot)
    }

    /**
     * Derives the honest actual-path fields from what is known.
     *
     * There is no userspace USB writer, so the transport is always an
     * AudioTrack. A direct-capable profile or a UAC2 probe candidate is
     * capability only. The one verified state is the Phase 4 direct sink:
     * [Snapshot.directPathActive] with [Snapshot.directPathVerified] (mixer
     * pin and routed device both read back matching), which is the only
     * thing that may set [Snapshot.directPlaybackActual]. Claiming more
     * than that is what printed "Direct USB Bit-Perfect" over a plain
     * AudioTrack route.
     */
    internal fun evaluateActualPath(snapshot: Snapshot): Snapshot {
        val directSupport = snapshot.directSupport
            ?: snapshot.negotiationResult?.route?.directSupport
        val directCapable = directSupport?.isDirectSupported == true &&
            snapshot.routeKind != AudioRouting.Kind.PHONE &&
            snapshot.routeKind != AudioRouting.Kind.BLUETOOTH
        val usbCandidate = snapshot.directUsbProbe?.isDirectUsbCandidate == true &&
            snapshot.routeKind == AudioRouting.Kind.USB

        val encodings = if (snapshot.encodings.isNotEmpty()) {
            snapshot.encodings
        } else {
            snapshot.negotiationResult?.route?.advertisedEncodings?.toIntArray() ?: intArrayOf()
        }
        val sampleRates = if (snapshot.sampleRatesHz.isNotEmpty()) {
            snapshot.sampleRatesHz
        } else {
            snapshot.negotiationResult?.route?.advertisedSampleRates?.toIntArray() ?: intArrayOf()
        }
        val advertisedHal = advertisedEncodingLabels(encodings)
        val usbEndpointStr: String? = if (snapshot.routeKind == AudioRouting.Kind.USB) {
            val usbEnc = when {
                encodings.contains(AudioFormat.ENCODING_PCM_32BIT) -> "PCM32"
                encodings.contains(AudioFormat.ENCODING_PCM_24BIT_PACKED) -> "PCM24"
                encodings.contains(AudioFormat.ENCODING_PCM_FLOAT) -> "Float32"
                encodings.contains(AudioFormat.ENCODING_PCM_16BIT) -> "PCM16"
                else -> null
            }
            listOfNotNull(usbEnc, sampleRates.maxOrNull()?.let { "$it Hz" })
                .joinToString(" / ").takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val detail = when {
            snapshot.directPathActive && snapshot.directPathVerified ->
                "Bit-Perfect (verified mixer pin)"
            snapshot.directPathActive ->
                snapshot.directPathDetail ?: "Direct AudioTrack; mixer pin not verified"
            usbCandidate ->
                "USB device is a direct-streaming candidate; no userspace writer is active, " +
                    "so playback uses AudioTrack (actual path not verified)"
            directCapable ->
                "Direct-capable profile reported; actual path not verified"
            else -> snapshot.directPlaybackDetail
        }

        val requested = if (snapshot.requestedTransportType == TransportType.DIRECT_USB) {
            TransportType.AUDIO_TRACK
        } else {
            snapshot.requestedTransportType
        }
        val supported = directCapable || usbCandidate || snapshot.directPathActive
        val actual = snapshot.directPathActive && snapshot.directPathVerified
        if (snapshot.requestedTransportType == requested &&
            snapshot.transportType == TransportType.AUDIO_TRACK &&
            snapshot.directPlaybackSupported == supported &&
            snapshot.directPlaybackSelected == snapshot.directPathActive &&
            snapshot.directPlaybackRequested == supported &&
            snapshot.directPlaybackActual == actual &&
            !snapshot.directPlaybackRejected &&
            snapshot.directPlaybackDetail == detail &&
            snapshot.halFormat == advertisedHal &&
            snapshot.usbEndpointFormat == usbEndpointStr
        ) return snapshot
        return snapshot.copy(
            // Downgrade any stale/negotiated direct transport claim: the
            // writer that could honour it does not exist yet.
            requestedTransportType = if (snapshot.requestedTransportType == TransportType.DIRECT_USB) {
                TransportType.AUDIO_TRACK
            } else {
                snapshot.requestedTransportType
            },
            transportType = TransportType.AUDIO_TRACK,
            directPlaybackSupported = directCapable || usbCandidate ||
                snapshot.directPathActive,
            directPlaybackSelected = snapshot.directPathActive,
            directPlaybackRequested = directCapable || usbCandidate ||
                snapshot.directPathActive,
            directPlaybackActual = snapshot.directPathActive &&
                snapshot.directPathVerified,
            directPlaybackRejected = false,
            directPlaybackDetail = detail,
            halFormat = advertisedHal,
            usbEndpointFormat = usbEndpointStr,
        )
    }

    fun reset() {
        current.value = Snapshot()
    }

    fun encodingLabel(snapshot: Snapshot): String = when (snapshot.actualEncoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> "32-bit float"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit PCM"
        AudioFormat.ENCODING_PCM_32BIT -> "32-bit PCM"
        AudioFormat.ENCODING_PCM_16BIT -> if (snapshot.floatFallback) "16-bit fallback" else "16-bit PCM"
        null -> if (snapshot.floatFallback) "16-bit fallback" else snapshot.requestedPcmMode.label
        else -> "PCM (${snapshot.actualEncoding})"
    }

    /**
     * The PCM encodings a route actually advertises, in a compact human label.
     *
     * Returns null when the route reported none, so the pipeline sheet can omit
     * the HAL line entirely instead of stating a fabricated "PCM24 packed". A
     * device that only advertises 16-bit is described as 16-bit.
     */
    private fun advertisedEncodingLabels(encodings: IntArray): String? {
        if (encodings.isEmpty()) return null
        val labels = LinkedHashSet<String>()
        for (encoding in encodings) {
            when (encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> labels.add("PCM16")
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> labels.add("PCM24")
                AudioFormat.ENCODING_PCM_32BIT -> labels.add("PCM32")
                AudioFormat.ENCODING_PCM_FLOAT -> labels.add("Float32")
                else -> Unit
            }
        }
        return labels.takeIf { it.isNotEmpty() }?.joinToString(" / ")
    }
}
