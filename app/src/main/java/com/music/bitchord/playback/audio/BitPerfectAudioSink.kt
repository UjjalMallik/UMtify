/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.music.bitchord.playback.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.audio.usb.UsbDacManager
import java.nio.ByteBuffer

/**
 * Routing sink: the precision/DSP delegate for normal playback, and the
 * dedicated [DirectBitPerfectSink] when Bit-Perfect can be done for real
 * (Phase 4, item 15).
 *
 * The direct path engages only when [DirectPathDecision] allows it:
 * Bit-Perfect effective, Android 14+, USB DAC route, decoder encoding
 * carried unchanged (PCM16/24/32/Float), 1.0x speed, skip-silence off, an
 * exact `MIXER_BEHAVIOR_BIT_PERFECT` mixer format for that
 * rate/mask/encoding — and only on the session-owning player's sink
 * ([directEligible]). The crossfade spare always takes the delegate: two
 * direct tracks into one DAC would mix in the HAL, which is the opposite
 * of bit-perfect. A track that arrives via crossfade therefore plays
 * through the delegate (honestly labelled) and the direct path engages at
 * its next configure, when its player owns the session.
 *
 * Every other case is the delegate, with unity volume enforced while
 * Bit-Perfect is effective so software gain never truncates bits.
 * Format-support queries always answer as the delegate: decoder output
 * negotiation must not change based on a path that may not engage.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class BitPerfectAudioSink(
    private val context: Context,
    private val delegate: AudioSink,
    private val isAudible: () -> Boolean = { true },
    private val directEligible: () -> Boolean = isAudible,
) : AudioSink {

    private val direct = DirectBitPerfectSink(context)
    private var active: AudioSink = delegate
    private var directActive: Boolean = false
    private var failureLatched: Boolean = false
    private var lastDelegatePublishMs: Long = 0L

    // State the renderer sets outside configure; re-applied to whichever
    // path a configure selects, so switching paths loses nothing.
    private var listener: AudioSink.Listener? = null
    private var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
    private var skipSilenceEnabled: Boolean = false
    private var audioAttributes: androidx.media3.common.AudioAttributes =
        androidx.media3.common.AudioAttributes.DEFAULT
    private var audioSessionId: Int = 0
    private var auxEffectInfo: AuxEffectInfo? = null
    private var preferredDevice: AudioDeviceInfo? = null
    private var volume: Float = 1f
    private var outputStreamOffsetUs: Long = 0L

    init {
        direct.onTelemetry = { telemetry ->
            if (isAudible()) {
                AudioOutputStatus.publishDirectPath(
                    active = telemetry.active,
                    verified = telemetry.verified,
                    detail = telemetry.detail,
                    routedDeviceName = telemetry.routedDeviceName,
                    underrunCount = telemetry.underrunCount,
                    encoding = telemetry.encoding,
                    sampleRateHz = telemetry.sampleRateHz,
                    bufferSize = telemetry.bufferSizeBytes,
                )
            }
        }
        direct.onRoutedDeviceMismatch = {
            // Current track keeps playing unverified; next configure falls
            // back to the delegate instead of repeating the mismatch.
            failureLatched = true
        }
    }

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        delegate.setListener(listener)
        direct.setListener(listener)
    }

    override fun supportsFormat(format: Format): Boolean = delegate.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int = delegate.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        delegate.getFormatOffloadSupport(format)

    override fun getAudioCapabilities(): AudioCapabilities =
        delegate.audioCapabilities ?: AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES

    override fun configure(config: AudioSink.AudioSinkConfig) {
        val format = config.format
        val bitPerfect = BitPerfectMode.isEffective()
        if (!bitPerfect) {
            // Cycling Bit-Perfect off clears a latched direct failure, so
            // turning it back on retries the direct path once.
            failureLatched = false
        }
        val directDevice = if (bitPerfect) usbDevice() else null
        val decision = decideDirect(config, bitPerfect, directDevice)
        if (decision == null && directDevice != null) {
            if (tryConfigureDirect(config, directDevice)) return
            // tryConfigureDirect latched the failure and logged; fall
            // through to the delegate for this configure.
        } else if (bitPerfect && isAudible()) {
            Log.d(TAG, "Direct path not engaged: $decision")
        }
        configureDelegate(config, bitPerfect)
    }

    /** Null when the direct path may engage; otherwise the rejection. */
    private fun decideDirect(
        config: AudioSink.AudioSinkConfig,
        bitPerfect: Boolean,
        usbDevice: AudioDeviceInfo?,
    ): DirectPathDecision.Rejection? {
        val format = config.format
        val encoding = PrecisionAudioSink.mapToPcmEncoding(format.pcmEncoding)
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val exactSupported = if (usbDevice != null && encoding != null) {
            UsbDacManager.querySupportedMixerFormats(audioManager, usbDevice).any {
                it.isBitPerfect &&
                    it.sampleRateHz == format.sampleRate &&
                    it.channelMask == DirectPathDecision.channelMaskFor(format.channelCount) &&
                    it.encoding == DirectPathDecision.androidEncoding(encoding)
            }
        } else {
            false
        }
        val pinned = if (usbDevice != null) {
            UsbDacManager.queryPreferredMixerFormat(audioManager, usbDevice)
        } else {
            null
        }
        return DirectPathDecision.rejection(
            DirectPathDecision.Inputs(
                eligible = directEligible(),
                bitPerfectEffective = bitPerfect,
                apiLevel = Build.VERSION.SDK_INT,
                isUsbRoute = usbDevice != null,
                inputEncoding = encoding,
                sampleRateHz = format.sampleRate,
                channelCount = format.channelCount,
                exactMixerFormatSupported = exactSupported,
                pinnedFormat = pinned,
                speed = playbackParameters.speed,
                pitch = playbackParameters.pitch,
                skipSilenceEnabled = skipSilenceEnabled,
                failureLatched = failureLatched,
                hasOutputChannelMapping = config.outputChannelMapping != null,
                isRawPcm = format.sampleMimeType == null ||
                    format.sampleMimeType == MimeTypes.AUDIO_RAW,
            ),
        )
    }

    /**
     * Pins the exact mixer format, verifies it by read-back, and configures
     * the direct sink. False (with the failure latched) when any step does
     * not verify — the caller then configures the delegate, so playback
     * never breaks over a bit-perfect attempt.
     */
    private fun tryConfigureDirect(
        config: AudioSink.AudioSinkConfig,
        usbDevice: AudioDeviceInfo,
    ): Boolean {
        val format = config.format
        val encoding = PrecisionAudioSink.mapToPcmEncoding(format.pcmEncoding) ?: return false
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false
        val exactFormat = UsbDacManager.MixerFormat(
            sampleRateHz = format.sampleRate,
            encoding = DirectPathDecision.androidEncoding(encoding),
            channelMask = DirectPathDecision.channelMaskFor(format.channelCount),
            isBitPerfect = true,
        )
        var readBack = UsbDacManager.queryPreferredMixerFormat(audioManager, usbDevice)
        if (readBack != exactFormat) {
            UsbDacManager.setPreferredMixerFormat(audioManager, usbDevice, exactFormat)
            readBack = UsbDacManager.queryPreferredMixerFormat(audioManager, usbDevice)
            UsbDacManager.noteAppliedMixerFormat(readBack)
        }
        if (readBack != exactFormat) {
            Log.w(
                TAG,
                "Mixer pin read-back $readBack != requested $exactFormat; " +
                    "using delegate path",
            )
            failureLatched = true
            return false
        }
        if (active === delegate && directActive) {
            // Should not happen; keep state coherent if it does.
            direct.reset()
        }
        if (active !== direct) delegate.reset()
        direct.pinVerified = true
        direct.expectedDevice = usbDevice
        applyStoredState(direct)
        direct.setPreferredDevice(usbDevice)
        return try {
            direct.configure(config)
            active = direct
            directActive = true
            if (isAudible()) {
                AudioOutputStatus.publishOutputExactness(
                    exact = true,
                    detail = "${PrecisionAudioSink.encodingLabel(format.pcmEncoding)} → " +
                        "${PrecisionAudioSink.encodingLabel(format.pcmEncoding)} " +
                        "(exact, direct AudioTrack)",
                )
                AudioOutputStatus.publishDsp(
                    decoderOutputEncoding = PrecisionAudioSink.encodingLabel(format.pcmEncoding),
                    dspFormat = "Bypassed (direct)",
                    dspAvailable = false,
                )
                AudioOutputStatus.publishMixerPinDetail(
                    "Bit-perfect mixer pinned: ${exactFormat.label()}",
                )
            }
            Log.d(TAG, "Direct bit-perfect path engaged: ${exactFormat.label()}")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Direct sink configure failed; using delegate path", e)
            failureLatched = true
            direct.reset()
            false
        }
    }

    private fun configureDelegate(config: AudioSink.AudioSinkConfig, bitPerfect: Boolean) {
        if (active === direct) direct.reset()
        active = delegate
        directActive = false
        applyStoredState(delegate)
        if (bitPerfect) {
            // Unity digital gain: hardware/system volume controls attenuation
            // without truncating low-level PCM bits.
            delegate.setVolume(1.0f)
        }
        delegate.configure(config)
        publishDelegatePath(force = true)
    }

    private fun applyStoredState(sink: AudioSink) {
        sink.setPlaybackParameters(playbackParameters)
        sink.setSkipSilenceEnabled(skipSilenceEnabled)
        sink.setAudioAttributes(audioAttributes)
        if (audioSessionId > 0) sink.setAudioSessionId(audioSessionId)
        auxEffectInfo?.let { sink.setAuxEffectInfo(it) }
        sink.setPreferredDevice(preferredDevice)
        sink.setOutputStreamOffsetUs(outputStreamOffsetUs)
        sink.setVolume(if (BitPerfectMode.isEffective()) 1.0f else volume)
    }

    /**
     * Clears any stale direct-path claim while the delegate is what the
     * listener hears. Throttled from [handleBuffer] so a crossfade handoff
     * (spare configured inaudibly, then audible) corrects the readout
     * within a second instead of leaving the outgoing track's claim up.
     */
    private fun publishDelegatePath(force: Boolean) {
        if (!isAudible() || directActive) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastDelegatePublishMs < 1_000L) return
        lastDelegatePublishMs = now
        AudioOutputStatus.publishDirectPath(
            active = false,
            verified = false,
            detail = null,
            routedDeviceName = null,
            underrunCount = null,
        )
    }

    /** The USB DAC this sink would route to, or null when not on USB. */
    private fun usbDevice(): AudioDeviceInfo? {
        preferredDevice?.takeIf { it.isUsb() }?.let { return it }
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return null
        val devices = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        }.getOrNull() ?: return null
        AudioOutputStatus.current.value.activeDeviceId?.let { activeId ->
            devices.firstOrNull { it.id == activeId }?.let { device ->
                return device.takeIf { it.isUsb() }
            }
        }
        if (AppSettings.preferUsbDac.value || BitPerfectMode.isEffective()) {
            return devices.firstOrNull { it.isUsb() }
        }
        return null
    }

    private fun AudioDeviceInfo.isUsb(): Boolean =
        type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_ACCESSORY

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val consumed = active.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (!directActive) publishDelegatePath(force = false)
        return consumed
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
        active.getCurrentPositionUs(sourceEnded)

    override fun play() = active.play()

    override fun pause() = active.pause()

    override fun handleDiscontinuity() = active.handleDiscontinuity()

    override fun playToEndOfStream() = active.playToEndOfStream()

    override fun isEnded(): Boolean = active.isEnded()

    override fun hasPendingData(): Boolean = active.hasPendingData()

    override fun flush() = active.flush()

    override fun reset() {
        active.reset()
        if (active === direct) {
            directActive = false
            active = delegate
        }
        failureLatched = false
        publishDelegatePath(force = true)
    }

    override fun release() {
        direct.release()
        delegate.release()
        directActive = false
        active = delegate
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        this.playbackParameters = playbackParameters
        active.setPlaybackParameters(playbackParameters)
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        this.skipSilenceEnabled = skipSilenceEnabled
        active.setSkipSilenceEnabled(skipSilenceEnabled)
    }

    override fun getSkipSilenceEnabled(): Boolean = skipSilenceEnabled

    override fun setAudioAttributes(
        audioAttributes: androidx.media3.common.AudioAttributes,
    ) {
        this.audioAttributes = audioAttributes
        active.setAudioAttributes(audioAttributes)
    }

    override fun getAudioAttributes(): androidx.media3.common.AudioAttributes = audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) {
        this.audioSessionId = audioSessionId
        active.setAudioSessionId(audioSessionId)
    }

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {
        this.auxEffectInfo = auxEffectInfo
        active.setAuxEffectInfo(auxEffectInfo)
    }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        preferredDevice = audioDeviceInfo
        active.setPreferredDevice(audioDeviceInfo)
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        this.outputStreamOffsetUs = outputStreamOffsetUs
        active.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun getAudioTrackBufferSizeUs(): Long = active.audioTrackBufferSizeUs

    override fun enableTunnelingV21() = active.enableTunnelingV21()

    override fun disableTunneling() = active.disableTunneling()

    override fun setOffloadMode(offloadMode: Int) {
        // The direct path never offloads (see DirectBitPerfectSink); the
        // delegate receives the mode as before. Bit-Perfect already
        // disables offload in the service.
        delegate.setOffloadMode(offloadMode)
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
        if (BitPerfectMode.isEffective()) {
            // Unity gain in Bit-Perfect mode, regardless of whether the DAC
            // advertises hardware volume.
            active.setVolume(1.0f)
        } else {
            active.setVolume(volume)
        }
    }

    companion object {
        private const val TAG = "BitPerfectAudioSink"

        /**
         * Builds a [DefaultAudioSink] configured for high-res / direct playback with
         * [AudioAttributes.USAGE_MEDIA] and [AudioAttributes.CONTENT_TYPE_MUSIC].
         */
        fun createDefaultAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
        ): DefaultAudioSink {
            return DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(true)
                .build()
        }

        /**
         * Probes whether an [AudioTrack] can be opened directly at [sampleRateHz] and [encoding]
         * without AudioFlinger mixer resampling.
         */
        fun canOpenDirectAudioTrack(
            sampleRateHz: Int,
            channelCount: Int,
            encoding: Int,
        ): Boolean {
            if (sampleRateHz <= 0) return false
            val channelMask = if (channelCount <= 1) {
                AudioFormat.CHANNEL_OUT_MONO
            } else {
                AudioFormat.CHANNEL_OUT_STEREO
            }
            val minBuf = AudioTrack.getMinBufferSize(sampleRateHz, channelMask, encoding)
            if (minBuf <= 0) return false
            return try {
                val attrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val format = AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(channelMask)
                    .setEncoding(encoding)
                    .build()
                val builder = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                }
                val track = builder.build()
                val ok = track.state == AudioTrack.STATE_INITIALIZED
                track.release()
                ok
            } catch (_: Throwable) {
                false
            }
        }
    }
}
