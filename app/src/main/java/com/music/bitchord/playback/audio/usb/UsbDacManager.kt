/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.music.bitchord.playback.audio.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.util.Log
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages USB Audio Class (UAC1/UAC2/UAC3) DAC discovery, runtime USB host permissions,
 * hardware sample rate / bit-depth capability queries, and hardware volume routing.
 */
object UsbDacManager {

    private const val TAG = "UsbDacManager"
    private const val ACTION_USB_PERMISSION = "com.music.bitchord.USB_PERMISSION"

    data class UsbDacState(
        val isConnected: Boolean = false,
        val deviceName: String? = null,
        val hasPermission: Boolean = false,
        val supportedSampleRatesHz: List<Int> = emptyList(),
        val supportedBitDepths: List<Int> = emptyList(),
        val probeResult: DirectUsbProbeResult = DirectUsbProbeResult.notPresent(),
        /**
         * Whether hardware volume is known to be supported. Android exposes
         * no direct probe for this on USB DACs, so this stays false (unknown)
         * rather than being inferred from preferences; unity-volume
         * enforcement in Bit-Perfect mode does not depend on it.
         */
        val hardwareVolumeSupported: Boolean = false,
        /**
         * Mixer formats the framework will accept for this device on API 34+,
         * straight from [AudioManager.getSupportedMixerAttributes]. Empty on
         * older builds, where the API does not exist — never a stand-in list.
         */
        val supportedMixerFormats: List<MixerFormat> = emptyList(),
        /** The mixer format currently pinned, if any. */
        val activeMixerFormat: MixerFormat? = null,
    )

    /** A single [android.media.AudioMixerAttributes] entry, flattened for the UI. */
    data class MixerFormat(
        val sampleRateHz: Int,
        val encoding: Int,
        val channelMask: Int,
        /** True when the framework marks the mixer [MIXER_BEHAVIOR_BIT_PERFECT]. */
        val isBitPerfect: Boolean = false,
    ) {
        val encodingLabel: String
            get() = when (encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> "PCM16"
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM24"
                AudioFormat.ENCODING_PCM_32BIT -> "PCM32"
                AudioFormat.ENCODING_PCM_FLOAT -> "Float32"
                else -> "PCM ($encoding)"
            }

        fun label(): String = buildString {
            append(encodingLabel)
            append(" / ")
            append(sampleRateHz)
            append(" Hz")
            if (isBitPerfect) append(" · bit-perfect")
        }
    }

    private val _state = MutableStateFlow(UsbDacState())
    val state: StateFlow<UsbDacState> = _state.asStateFlow()

    private var registered = false
    private var receiver: BroadcastReceiver? = null

    /**
     * The current registrant's callback. Replaced on every [register]
     * call: the receiver itself is registered once for the process, but
     * a recreated service must not keep notifying the dead instance that
     * happened to register first.
     */
    @Volatile
    private var deviceChangedCallback: (() -> Unit)? = null

    fun register(context: Context, onDeviceChanged: () -> Unit) {
        deviceChangedCallback = onDeviceChanged
        val appContext = context.applicationContext
        if (registered) {
            // Single receiver kept; only the callback above is swapped.
            refresh(appContext)
            return
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        val br = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        refresh(appContext)
                        if (AppSettings.preferUsbDac.value || AppSettings.bitPerfectMode.value) {
                            requestPermissionIfNeeded(appContext)
                        }
                        deviceChangedCallback?.invoke()
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        refresh(appContext)
                        deviceChangedCallback?.invoke()
                    }
                    ACTION_USB_PERMISSION -> {
                        refresh(appContext)
                        deviceChangedCallback?.invoke()
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(br, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appContext.registerReceiver(br, filter)
        }
        receiver = br
        registered = true
        refresh(appContext)
    }

    fun unregister(context: Context) {
        if (!registered) return
        runCatching {
            receiver?.let { context.applicationContext.unregisterReceiver(it) }
        }
        receiver = null
        registered = false
        deviceChangedCallback = null
    }

    fun refresh(context: Context): UsbDacState {
        val probe = UsbDirectManager.probe(context)
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        val usbAudioDevice = usbManager?.deviceList?.values?.firstOrNull(::isUsbAudioDevice)
        val hasPermission = usbAudioDevice?.let { usbManager.hasPermission(it) } ?: false

        val audioDeviceInfo = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
            }

        val rates = querySupportedSampleRates(audioDeviceInfo)
        val bitDepths = querySupportedBitDepths(audioDeviceInfo)
        // No platform probe exists for USB hardware volume; report unknown.
        val hwVolume = false
        val mixerFormats = querySupportedMixerFormats(audioManager, audioDeviceInfo)

        val next = UsbDacState(
            isConnected = usbAudioDevice != null || audioDeviceInfo != null,
            deviceName = audioDeviceInfo?.productName?.toString()?.takeIf { it.isNotBlank() }
                ?: usbAudioDevice?.productName?.takeIf { it.isNotBlank() },
            hasPermission = hasPermission,
            supportedSampleRatesHz = rates,
            supportedBitDepths = bitDepths,
            probeResult = probe,
            hardwareVolumeSupported = hwVolume,
            supportedMixerFormats = mixerFormats,
            // The format the framework is actually pinned to right now, read
            // back from getPreferredMixerAttributes — never inferred from what
            // we asked for.
            activeMixerFormat = queryPreferredMixerFormat(audioManager, audioDeviceInfo),
        )
        _state.value = next
        return next
    }

    fun requestPermissionIfNeeded(context: Context) {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val device = usbManager.deviceList.values.firstOrNull(::isUsbAudioDevice) ?: return
        if (usbManager.hasPermission(device)) return

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_PERMISSION), flags)
        runCatching {
            usbManager.requestPermission(device, pi)
        }.onFailure {
            Log.w(TAG, "USB permission request failed", it)
        }
    }

    /**
     * The rates Android actually reports for [device], or an empty list when it
     * reports none. No "standard hi-res" fallback: a phone that says nothing is
     * not evidence that a DAC supports 384 kHz, and showing it as though it were
     * is exactly the kind of fabricated capability this readout exists to avoid.
     */
    fun querySupportedSampleRates(device: AudioDeviceInfo?): List<Int> {
        if (device == null) return emptyList()
        return device.sampleRates.filter { it > 0 }.distinct().sorted()
    }

    /**
     * Bit depths implied by the encodings Android advertises for [device].
     *
     * An empty answer means "not reported", not "16/24 assumed". A device that
     * advertises only 16-bit must not be shown as 24-bit capable.
     */
    fun querySupportedBitDepths(device: AudioDeviceInfo?): List<Int> {
        if (device == null) return emptyList()
        val depths = mutableListOf<Int>()
        val encs = device.encodings
        if (encs.contains(AudioFormat.ENCODING_PCM_16BIT)) depths.add(16)
        if (encs.contains(AudioFormat.ENCODING_PCM_24BIT_PACKED)) depths.add(24)
        if (encs.contains(AudioFormat.ENCODING_PCM_32BIT) || encs.contains(AudioFormat.ENCODING_PCM_FLOAT)) {
            depths.add(32)
        }
        return depths
    }

    /**
     * Reads the exact mixer formats the framework will accept for [device] via
     * the API 34+ [AudioManager.getSupportedMixerAttributes] surface.
     *
     * This is the only place the app learns what the HAL will genuinely accept
     * without the system mixer resampling, so it is the honest answer to
     * "32-bit? 384 kHz?". On older builds the API does not exist and this
     * returns an empty list — never a fabricated standard set.
     */
    fun querySupportedMixerFormats(
        audioManager: AudioManager?,
        device: AudioDeviceInfo?,
    ): List<MixerFormat> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return emptyList()
        if (audioManager == null || device == null) return emptyList()
        // The API-34 class is touched only inside this guarded body — never in
        // a method signature — so loading this object on an older device cannot
        // trip over a class that does not exist there yet. Same pattern as
        // DirectAudioProbe's API-33 probe.
        return runCatching {
            val formats = ArrayList<MixerFormat>()
            for (attrs in audioManager.getSupportedMixerAttributes(device)) {
                val f = attrs.format
                val rate = f.sampleRate
                if (rate <= 0) continue
                formats.add(
                    MixerFormat(
                        sampleRateHz = rate,
                        encoding = f.encoding,
                        channelMask = f.channelMask,
                        isBitPerfect = attrs.mixerBehavior ==
                            android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,
                    ),
                )
            }
            formats.distinct().sortedWith(
                compareByDescending<MixerFormat> { it.sampleRateHz }
                    .thenByDescending { bitDepthOf(it.encoding) },
            )
        }.onFailure {
            Log.w(TAG, "getSupportedMixerAttributes failed", it)
        }.getOrDefault(emptyList())
    }

    /**
     * The mixer format the framework is currently pinned to for [device], or
     * null when none is pinned (the system picks freely).
     *
     * Read back from the framework rather than remembered from our own last
     * request, so the UI can never claim a format that was not actually applied.
     */
    fun queryPreferredMixerFormat(
        audioManager: AudioManager?,
        device: AudioDeviceInfo?,
    ): MixerFormat? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        if (audioManager == null || device == null) return null
        return runCatching {
            val attrs = audioManager.getPreferredMixerAttributes(
                DEFAULT_AUDIO_ATTRIBUTES,
                device,
            ) ?: return@runCatching null
            val f = attrs.format
            val rate = f.sampleRate
            if (rate <= 0) {
                null
            } else {
                MixerFormat(
                    sampleRateHz = rate,
                    encoding = f.encoding,
                    channelMask = f.channelMask,
                    isBitPerfect = attrs.mixerBehavior ==
                        android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,
                )
            }
        }.onFailure {
            Log.w(TAG, "getPreferredMixerAttributes failed", it)
        }.getOrNull()
    }

    /**
     * Pure mixer-format selection for Bit-Perfect pinning.
     *
     * Returns a format only when Bit-Perfect is effective AND a supported
     * bit-perfect format matches the track's sample rate, channel mask and
     * the encoding the AudioTrack will actually use, exactly. Android only
     * attaches playback to the pinned mixer when all three match, so a
     * near miss (wrong rate, PCM24 pin under a float track) is not a
     * bit-perfect path and must not be pinned. Null means: clear any pin.
     */
    fun selectMixerFormat(
        supported: List<MixerFormat>,
        sampleRateHz: Int?,
        channelMask: Int,
        encoding: Int,
        bitPerfectEffective: Boolean,
    ): MixerFormat? {
        if (!bitPerfectEffective || sampleRateHz == null || sampleRateHz <= 0) return null
        return supported.firstOrNull {
            it.isBitPerfect &&
                it.sampleRateHz == sampleRateHz &&
                it.channelMask == channelMask &&
                it.encoding == encoding
        }
    }

    /**
     * Pins [format] as the preferred mixer attributes for [device] on API 34+,
     * where Android will route the app's output through it only if the HAL
     * advertised it. Returns true when the framework accepted the request.
     *
     * Passing null clears the preference so the system picks its own format.
     */
    fun setPreferredMixerFormat(
        audioManager: AudioManager?,
        device: AudioDeviceInfo?,
        format: MixerFormat?,
        audioAttributes: android.media.AudioAttributes = DEFAULT_AUDIO_ATTRIBUTES,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        if (audioManager == null || device == null) return false
        return runCatching {
            if (format == null) {
                audioManager.clearPreferredMixerAttributes(audioAttributes, device)
            } else {
                val audioFormat = android.media.AudioFormat.Builder()
                    .setSampleRate(format.sampleRateHz)
                    .setEncoding(format.encoding)
                    .setChannelMask(format.channelMask)
                    .build()
                val behavior = if (format.isBitPerfect) {
                    android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                } else {
                    android.media.AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT
                }
                val mixerAttributes = android.media.AudioMixerAttributes
                    .Builder(audioFormat)
                    .setMixerBehavior(behavior)
                    .build()
                audioManager.setPreferredMixerAttributes(
                    audioAttributes,
                    device,
                    mixerAttributes,
                )
            }
        }.onFailure {
            Log.w(TAG, "set/clearPreferredMixerAttributes failed", it)
        }.getOrDefault(false)
    }

    /** Records the mixer format read back from the framework (null = no pin). */
    fun noteAppliedMixerFormat(format: MixerFormat?) {
        _state.value = _state.value.copy(activeMixerFormat = format)
    }

    private fun bitDepthOf(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> 16
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
        else -> 0
    }

    private fun isUsbAudioDevice(device: UsbDevice): Boolean {
        if (device.deviceClass == UsbConstants.USB_CLASS_AUDIO) return true
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_AUDIO) {
                return true
            }
        }
        return false
    }

    /**
     * The attributes UMtify's music plays under. Mixer preferences are keyed
     * by usage/content type, so the read and write have to use the same pair.
     */
    // Lazy so merely touching this object (e.g. the pure selectMixerFormat
    // in unit tests) does not build framework objects.
    private val DEFAULT_AUDIO_ATTRIBUTES: android.media.AudioAttributes by lazy {
        android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
}
