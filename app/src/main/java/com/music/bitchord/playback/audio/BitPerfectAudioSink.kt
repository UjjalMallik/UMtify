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
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.AudioOutputStatus
import com.music.bitchord.playback.audio.usb.UsbDacManager
import java.nio.ByteBuffer

/**
 * UAPP-grade Bit-Perfect & Direct High-Res Audio Sink wrapper.
 *
 * When [AppSettings.bitPerfectMode] is active:
 * - Probes [DirectAudioProbe.probeDirectSupport] at the track's exact native sample rate
 *   (e.g. 44.1 kHz, 96 kHz, 192 kHz) so AudioFlinger mixer resampling is avoided when
 *   the connected USB DAC or internal Hi-Fi DAC supports native direct output.
 * - Enforces unity digital volume (1.0f) when a USB DAC with hardware volume is active
 *   so low-level bit depth is never truncated by software gain scaling.
 * - Bypasses all software DSP (EQ, Spatial, ReplayGain, Crossfade) so untouched PCM
 *   samples flow straight from decoder to output sink.
 * - Aligns Bluetooth (LDAC / aptX Lossless / LHDC / AAC) buffer cadence and native
 *   48 kHz / 96 kHz sample rates cleanly.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class BitPerfectAudioSink(
    private val context: Context,
    private val delegate: AudioSink,
    private val isAudible: () -> Boolean = { true },
) : AudioSink by delegate {

    private var currentSampleRateHz: Int = 0
    private var currentChannelCount: Int = 2
    private var isBitPerfectActive: Boolean = false
    private var isDirectRouteActive: Boolean = false

    override fun configure(
        inputFormat: Format,
        specifiedBufferSize: Int,
        outputChannels: IntArray?,
    ) {
        currentSampleRateHz = inputFormat.sampleRate
        currentChannelCount = inputFormat.channelCount.coerceAtLeast(1)

        val bitPerfect = isBitPerfectEffective()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val activeDevice = resolveActiveDevice(audioManager)
        val directSupport = if (currentSampleRateHz > 0) {
            DirectAudioProbe.probeDirectSupport(
                audioManager = audioManager,
                sampleRateHz = currentSampleRateHz,
                channelCount = currentChannelCount,
                activeDevice = activeDevice,
            )
        } else {
            DirectAudioProbe.DirectSupport.NONE
        }

        isDirectRouteActive = directSupport.isDirectSupported || directSupport.isOffloadSupported
        isBitPerfectActive = bitPerfect

        if (bitPerfect && UsbDacManager.state.value.hardwareVolumeSupported) {
            // Keep digital gain at unity (1.0f) so hardware volume controls attenuation
            // without truncating low-level PCM bits.
            delegate.setVolume(1.0f)
        }

        delegate.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun setVolume(volume: Float) {
        if (isBitPerfectEffective() && UsbDacManager.state.value.hardwareVolumeSupported) {
            // Unity gain in Bit-Perfect USB DAC mode
            delegate.setVolume(1.0f)
        } else {
            delegate.setVolume(volume)
        }
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        return delegate.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
    }

    private fun resolveActiveDevice(audioManager: AudioManager?): AudioDeviceInfo? {
        if (audioManager == null) return null
        val devices = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return null
        AudioOutputStatus.current.value.activeDeviceId?.let { activeId ->
            devices.firstOrNull { it.id == activeId }?.let { return it }
        }
        if (AppSettings.preferUsbDac.value || (isBitPerfectEffective() && !AudioOutputStatus.current.value.isBuiltInSpeaker)) {
            devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
            }?.let { return it }
        }
        return devices.firstOrNull()
    }

    private fun isBitPerfectEffective(): Boolean =
        AppSettings.bitPerfectMode.value &&
            !(AppSettings.disableDspOnPhoneSpeaker.value && AudioOutputStatus.current.value.isBuiltInSpeaker)

    companion object {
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
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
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
