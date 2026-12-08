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

    val STANDARD_HI_RES_RATES = intArrayOf(44100, 48000, 88200, 96000, 176400, 192000, 384000)

    data class UsbDacState(
        val isConnected: Boolean = false,
        val deviceName: String? = null,
        val hasPermission: Boolean = false,
        val supportedSampleRatesHz: List<Int> = emptyList(),
        val supportedBitDepths: List<Int> = emptyList(),
        val probeResult: DirectUsbProbeResult = DirectUsbProbeResult.notPresent(),
        val hardwareVolumeSupported: Boolean = false,
    )

    private val _state = MutableStateFlow(UsbDacState())
    val state: StateFlow<UsbDacState> = _state.asStateFlow()

    private var registered = false
    private var receiver: BroadcastReceiver? = null

    fun register(context: Context, onDeviceChanged: () -> Unit) {
        if (registered) return
        val appContext = context.applicationContext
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
                        onDeviceChanged()
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        refresh(appContext)
                        onDeviceChanged()
                    }
                    ACTION_USB_PERMISSION -> {
                        refresh(appContext)
                        onDeviceChanged()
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
        val hwVolume = audioDeviceInfo != null && (AppSettings.preferUsbDac.value || AppSettings.bitPerfectMode.value)

        val next = UsbDacState(
            isConnected = usbAudioDevice != null || audioDeviceInfo != null,
            deviceName = audioDeviceInfo?.productName?.toString()?.takeIf { it.isNotBlank() }
                ?: usbAudioDevice?.productName?.takeIf { it.isNotBlank() },
            hasPermission = hasPermission,
            supportedSampleRatesHz = rates,
            supportedBitDepths = bitDepths,
            probeResult = probe,
            hardwareVolumeSupported = hwVolume,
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

    fun querySupportedSampleRates(device: AudioDeviceInfo?): List<Int> {
        if (device == null) return emptyList()
        val reported = device.sampleRates.filter { it > 0 }.distinct().sorted()
        if (reported.isNotEmpty()) return reported
        return STANDARD_HI_RES_RATES.toList()
    }

    fun querySupportedBitDepths(device: AudioDeviceInfo?): List<Int> {
        if (device == null) return emptyList()
        val depths = mutableListOf<Int>()
        val encs = device.encodings
        if (encs.contains(AudioFormat.ENCODING_PCM_16BIT)) depths.add(16)
        if (encs.contains(AudioFormat.ENCODING_PCM_24BIT_PACKED)) depths.add(24)
        if (encs.contains(AudioFormat.ENCODING_PCM_32BIT) || encs.contains(AudioFormat.ENCODING_PCM_FLOAT)) {
            depths.add(32)
        }
        return depths.ifEmpty { listOf(16, 24) }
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
}
