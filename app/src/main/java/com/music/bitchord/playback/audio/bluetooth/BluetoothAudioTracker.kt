/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.music.bitchord.playback.audio.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.reflect.Method
import java.security.MessageDigest

/** Which Bluetooth transport a telemetry reading or an audio route belongs to. */
enum class BluetoothTransport {
    /** Classic A2DP media profile: the only transport this tracker can read a codec for. */
    A2DP,

    /** LE Audio (BLE headset/speaker/broadcast, hearing aid): LC3, never an A2DP codec. */
    LE_AUDIO,

    UNKNOWN,
}

/**
 * Realtime telemetry model capturing actual negotiated Bluetooth A2DP codec and transport state.
 *
 * [deviceAddressKey] is a hash of the device address (see
 * [BluetoothAudioTracker.deviceAddressKey]), never the address itself:
 * it exists so a caller holding the routed [AudioDeviceInfo] can verify
 * this reading describes that device — with multipoint, the first
 * connected A2DP device is not necessarily the one playing — without
 * the raw MAC riding through UI state or logs.
 */
data class BluetoothTelemetry(
    val isConnected: Boolean = false,
    val deviceName: String? = null,
    val codecName: String = "Unknown",
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val bitrateLabel: String = "Not exposed by Android",
    val mode: String? = null,
    val isAuthoritative: Boolean = false,
    val lastUpdatedMs: Long = 0L,
    val deviceAddressKey: String? = null,
    val transport: BluetoothTransport = BluetoothTransport.UNKNOWN,
) {
    val isHighRes: Boolean
        get() = (sampleRateHz != null && sampleRateHz > 48000) || (bitDepth != null && bitDepth > 16)

    /**
     * Whether [codecName] names a codec Android actually reported. False for every
     * placeholder ("System Managed", "Unknown"), so callers never render a stand-in
     * string as if it were a negotiated codec.
     */
    val hasNamedCodec: Boolean
        get() = isAuthoritative && codecName.isNotBlank() && codecName != "Unknown"

    /**
     * Whether [codecName] is a named codec for the A2DP transport
     * specifically. An LE Audio route must never be labelled with an
     * A2DP codec read from a (possibly different) classic connection.
     */
    val isA2dpCodec: Boolean
        get() = transport == BluetoothTransport.A2DP && hasNamedCodec

    /**
     * Whether this reading describes the device with the given routed
     * [address] / [productName] (from its [AudioDeviceInfo]). Address
     * keys decide when both sides have one; otherwise names must match
     * exactly. Unverifiable is not a match: with multipoint, showing
     * another device's codec is worse than showing none.
     */
    fun matchesRoutedDevice(address: String?, productName: String?): Boolean {
        if (!isConnected) return false
        val routedKey = BluetoothAudioTracker.deviceAddressKey(address)
        if (deviceAddressKey != null && routedKey != null) {
            return deviceAddressKey == routedKey
        }
        return BluetoothAudioTracker.namesMatch(deviceName, productName)
    }

    /**
     * This reading, but only if it is valid for a route of the given
     * [AudioDeviceInfo.getType] to the device at [address]/[productName]:
     * null for LE Audio routes (an A2DP codec never describes them),
     * null when the reading is for a different device, null when
     * disconnected. Callers rendering a codec for the active route
     * should go through here rather than reading [codecName] directly.
     */
    fun forRoutedDevice(
        audioDeviceType: Int,
        address: String?,
        productName: String?,
    ): BluetoothTelemetry? {
        if (BluetoothAudioTracker.transportForAudioDeviceType(audioDeviceType) !=
            BluetoothTransport.A2DP
        ) {
            return null
        }
        if (transport != BluetoothTransport.A2DP) return null
        return takeIf { matchesRoutedDevice(address, productName) }
    }

    fun formattedSummary(): String = buildString {
        if (!isConnected) {
            append("Disconnected")
            return@buildString
        }
        append(codecName)
        if (bitDepth != null) append(" / $bitDepth-bit")
        if (sampleRateHz != null) append(" / $sampleRateHz Hz")
        if (mode != null && mode.isNotBlank()) {
            append(" ($mode)")
        } else if (bitrateLabel != "Not exposed by Android" && bitrateLabel.isNotBlank()) {
            append(" @ $bitrateLabel")
        }
    }
}

/**
 * Authoritative, non-blocking tracker monitoring Bluetooth A2DP codec and configuration changes.
 *
 * Features:
 * - Listens for [BluetoothA2dp.ACTION_CODEC_CONFIG_CHANGED] broadcasts for realtime updates.
 * - Queries active A2DP profile state using safe reflection across all Android versions.
 * - Extracts actual codec (LDAC, LHDC, aptX HD, aptX, AAC, SBC), sample rate, and bit depth.
 * - For LDAC, inspects vendor-specific bits for exact operational bitrate (990/660/330 kbps or ABR).
 * - NEVER invents, estimates, or infers bitrate from the codec name alone.
 * - Fully isolated from the audio callback thread: state is updated asynchronously and read atomically.
 *
 * One shared instance ([shared]) serves every caller; [start]/[stop] are
 * reference-counted, so each caller pairs its own start with a stop and
 * the receiver/proxy live until the last one leaves. Two independent
 * instances meant two receivers, two profile proxies, and two chances
 * to disagree about the codec.
 */
class BluetoothAudioTracker(context: Context) {

    /** Application context only: the shared instance must never hold a Service or Activity. */
    private val context: Context = context.applicationContext

    private val _telemetry = MutableStateFlow(BluetoothTelemetry())
    val telemetry: StateFlow<BluetoothTelemetry> = _telemetry.asStateFlow()

    private val lock = Any()

    /** Reference count of [start] calls not yet paired with [stop]. Guarded by [lock]. */
    private var startCount = 0

    @Volatile
    private var a2dpProfile: BluetoothA2dp? = null

    /** A profile-proxy bind is in flight. Guarded by [lock]. */
    private var proxyRequested = false

    /** Guarded by [lock]. */
    private var isReceiverRegistered: Boolean = false

    private fun hasBluetoothConnectPermission(): Boolean {
        // Pre-S there is no BLUETOOTH_CONNECT: reading device names and
        // the connected-device list needs the legacy BLUETOOTH
        // permission instead. This used to return true unconditionally
        // pre-S, so every call threw SecurityException into the catch
        // and telemetry simply never populated on Android 11 and below.
        // The manifest must declare BLUETOOTH with maxSdkVersion 30 for
        // the check to ever pass there; without it the AudioManager
        // fallback below is used, which is still truthful.
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            android.Manifest.permission.BLUETOOTH_CONNECT
        } else {
            android.Manifest.permission.BLUETOOTH
        }
        return ContextCompat.checkSelfPermission(
            context,
            permission,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun bluetoothAdapter(): BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile != BluetoothProfile.A2DP) return
            val a2dp = proxy as? BluetoothA2dp
            var replaced: BluetoothA2dp? = null
            var closeNew = false
            var refresh = false
            synchronized(lock) {
                proxyRequested = false
                if (startCount == 0) {
                    // Stopped while the bind was in flight: close the
                    // proxy instead of leaking it and reviving telemetry.
                    closeNew = true
                } else {
                    if (a2dpProfile != null && a2dpProfile !== a2dp) {
                        replaced = a2dpProfile
                    }
                    a2dpProfile = a2dp
                    refresh = true
                }
            }
            closeProxy(replaced)
            if (closeNew) closeProxy(a2dp)
            if (refresh) refreshCurrentDevice()
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile != BluetoothProfile.A2DP) return
            val old: BluetoothA2dp?
            synchronized(lock) {
                old = a2dpProfile
                a2dpProfile = null
                proxyRequested = false
                // Still wanted: rebind. If Bluetooth is off the request
                // fails or pends, and the adapter STATE_ON broadcast
                // retries it.
                if (startCount > 0) requestProxyLocked()
            }
            closeProxy(old)
            _telemetry.value = BluetoothTelemetry()
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            // Guarded end to end: on pre-33 the receiver cannot be
            // marked not-exported, so a spoofed broadcast with malformed
            // extras must never crash the process.
            try {
                when (action) {
                    ACTION_CODEC_CONFIG_CHANGED -> {
                        parseCodecStatusIntent(intent)
                    }
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                        val state = intent.getIntExtra(
                            BluetoothProfile.EXTRA_STATE,
                            BluetoothProfile.STATE_DISCONNECTED,
                        )
                        if (state == BluetoothProfile.STATE_CONNECTED) {
                            refreshCurrentDevice()
                        } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                            // Multipoint: another device disconnecting is
                            // not this reading's device going away.
                            val device = guardedDeviceExtra(intent)
                            val key = device?.let {
                                if (hasBluetoothConnectPermission()) {
                                    deviceAddressKey(safeDeviceAddress(it))
                                } else {
                                    null
                                }
                            }
                            val currentKey = _telemetry.value.deviceAddressKey
                            if (key == null || currentKey == null || key == currentKey) {
                                _telemetry.value = BluetoothTelemetry()
                                refreshCurrentDevice()
                            }
                        }
                    }
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        val state = intent.getIntExtra(
                            BluetoothAdapter.EXTRA_STATE,
                            BluetoothAdapter.ERROR,
                        )
                        if (state == BluetoothAdapter.STATE_OFF ||
                            state == BluetoothAdapter.STATE_TURNING_OFF
                        ) {
                            _telemetry.value = BluetoothTelemetry()
                        } else if (state == BluetoothAdapter.STATE_ON) {
                            synchronized(lock) {
                                if (startCount > 0) requestProxyLocked()
                            }
                            refreshCurrentDevice()
                        }
                    }
                    BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED -> {
                        refreshCurrentDevice()
                    }
                }
            } catch (e: Throwable) {
                Log.d(TAG, "Ignoring malformed Bluetooth broadcast $action: ${e.message}")
            }
        }
    }

    /**
     * Starts monitoring Bluetooth codec and connection broadcasts.
     * Reference-counted: pair every [start] with a [stop]; the receiver
     * and profile proxy are created on the first start and released on
     * the last stop, so the shared instance can serve several callers.
     * Repeated starts used to re-bind a fresh profile proxy each time
     * and leak the previous one.
     */
    fun start() {
        synchronized(lock) {
            startCount++
            if (startCount == 1) {
                registerReceiverLocked()
                requestProxyLocked()
            }
        }
        refreshCurrentDevice()
    }

    /**
     * Stops monitoring and releases the profile proxy, once the last
     * paired [start] is stopped. A bind still in flight is closed when
     * it lands (see the profile listener) rather than leaked.
     */
    fun stop() {
        var proxyToClose: BluetoothA2dp? = null
        synchronized(lock) {
            if (startCount == 0) return
            startCount--
            if (startCount > 0) return
            if (isReceiverRegistered) {
                try {
                    context.unregisterReceiver(receiver)
                } catch (_: Throwable) {
                }
                isReceiverRegistered = false
            }
            proxyToClose = a2dpProfile
            a2dpProfile = null
            proxyRequested = false
        }
        closeProxy(proxyToClose)
        _telemetry.value = BluetoothTelemetry()
    }

    /** Caller holds [lock]. */
    private fun registerReceiverLocked() {
        if (isReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_CODEC_CONFIG_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        try {
            // Not exported: these are system broadcasts, which Android
            // still delivers to a not-exported receiver, and no other
            // app gets to spoof a codec reading or hand us crafted
            // parcelable extras. ContextCompat applies the flag where
            // the platform supports it (API 33+) and registers plainly
            // below that, where the guarded extras carry the weight.
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            isReceiverRegistered = true
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to register Bluetooth receiver", e)
        }
    }

    /** Caller holds [lock]. */
    private fun requestProxyLocked() {
        if (a2dpProfile != null || proxyRequested) return
        val adapter = bluetoothAdapter() ?: return
        proxyRequested = try {
            adapter.getProfileProxy(context, profileListener, BluetoothProfile.A2DP)
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to bind A2DP profile proxy", e)
            false
        }
    }

    private fun closeProxy(proxy: BluetoothA2dp?) {
        if (proxy == null) return
        try {
            bluetoothAdapter()?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
        } catch (_: Throwable) {
        }
    }

    private fun audioManager(): AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private fun a2dpSinks(): List<AudioDeviceInfo> =
        audioManager()?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.filter { it.isSink && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            ?: emptyList()

    /**
     * The A2DP sink audio is routed to, when that is unambiguous: the
     * only A2DP sink. With several (multipoint) AudioManager alone
     * cannot say which is routed, so this returns null and the caller
     * holding the routed device decides via
     * [BluetoothTelemetry.forRoutedDevice].
     */
    private fun singleA2dpSink(): AudioDeviceInfo? = a2dpSinks().singleOrNull()

    private fun audioDeviceAddress(info: AudioDeviceInfo): String? =
        Companion.audioDeviceAddress(info)

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String? = try {
        (device.name ?: device.alias)?.trim()?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceAddress(device: BluetoothDevice): String? = try {
        device.address?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }

    /**
     * The [BluetoothDevice.EXTRA_DEVICE] extra, or null. Guarded:
     * unparcelling a crafted extra can throw, and a spoofed broadcast
     * must not crash the receiver or feed it a foreign object.
     */
    private fun guardedDeviceExtra(intent: Intent): BluetoothDevice? = try {
        val value: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<android.os.Parcelable>(BluetoothDevice.EXTRA_DEVICE)
        }
        value as? BluetoothDevice
    } catch (e: Throwable) {
        Log.d(TAG, "Ignoring malformed device extra: ${e.message}")
        null
    }

    /**
     * The codec-status extra, or null, accepting only the framework's
     * own BluetoothCodecStatus class — never an arbitrary parcelable
     * whose methods reflection would then invoke.
     */
    @Suppress("DEPRECATION") // Bundle.get is the pre-33 path; guarded and class-checked.
    private fun guardedCodecStatusExtra(intent: Intent): Any? {
        val value: Any? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(
                    EXTRA_CODEC_STATUS,
                    android.bluetooth.BluetoothCodecStatus::class.java,
                )
            } else {
                intent.extras?.get(EXTRA_CODEC_STATUS)
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Ignoring malformed codec-status extra: ${e.message}")
            null
        }
        return value?.takeIf { it.javaClass.name == "android.bluetooth.BluetoothCodecStatus" }
    }

    /**
     * Queries the active A2DP device's codec status.
     * Uses BLUETOOTH_CONNECT permission when granted; falls back safely to AudioManager if not.
     */
    fun refreshCurrentDevice() {
        val a2dp = a2dpProfile ?: return

        if (!hasBluetoothConnectPermission()) {
            refreshFromAudioManager()
            return
        }

        try {
            @SuppressLint("MissingPermission")
            val connectedDevices = a2dp.connectedDevices
            if (connectedDevices.isEmpty()) {
                _telemetry.value = BluetoothTelemetry()
                return
            }
            // Multipoint: the first connected device is not necessarily
            // the routed one. When a single A2DP sink makes the route
            // unambiguous, read that device; otherwise keep the first
            // and let forRoutedDevice gate what is displayed.
            val routed = singleA2dpSink()
            val candidates = connectedDevices.map { device ->
                deviceAddressKey(safeDeviceAddress(device)) to safeDeviceName(device)
            }
            val index = chooseDeviceIndex(
                candidates,
                routed?.let { audioDeviceAddress(it) },
                routed?.productName?.toString(),
            )
            val activeDevice = connectedDevices[index.coerceIn(connectedDevices.indices)]
            val deviceName = candidates[index.coerceIn(candidates.indices)].second
                ?: "Bluetooth Device"
            val addressKey = candidates[index.coerceIn(candidates.indices)].first

            // Query codec status via A2DP profile proxy
            val method: Method? = try {
                a2dp.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java)
            } catch (_: Throwable) {
                null
            }

            val codecStatus = method?.invoke(a2dp, activeDevice)
            if (codecStatus != null) {
                val parsed = parseCodecStatusObject(codecStatus, deviceName, addressKey)
                if (parsed != null) {
                    _telemetry.value = parsed
                    return
                }
            }

            _telemetry.value = BluetoothTelemetry(
                isConnected = true,
                deviceName = deviceName,
                codecName = "System Managed",
                bitrateLabel = "Not exposed by Android",
                isAuthoritative = false,
                lastUpdatedMs = SystemClock.elapsedRealtime(),
                deviceAddressKey = addressKey,
                transport = BluetoothTransport.A2DP,
            )
        } catch (e: Throwable) {
            Log.d(TAG, "Error refreshing A2DP device status: ${e.message}")
        }
    }

    /** No-permission fallback: connected-or-not from AudioManager, codec unnamed. */
    private fun refreshFromAudioManager() {
        val btDevice = a2dpSinks().firstOrNull()
        if (btDevice == null) {
            _telemetry.value = BluetoothTelemetry()
            return
        }
        val name = btDevice.productName?.toString()?.trim()
            ?.takeIf { it.isNotBlank() } ?: "Bluetooth Device"
        val address = audioDeviceAddress(btDevice)
        val current = _telemetry.value
        // Keep an authoritative reading for this same device; anything
        // else (stale device, permission since revoked) is replaced by
        // the truthful unnamed reading rather than left standing.
        if (current.isAuthoritative && current.matchesRoutedDevice(address, name)) return
        _telemetry.value = BluetoothTelemetry(
            isConnected = true,
            deviceName = name,
            codecName = "System Managed",
            bitrateLabel = "Not exposed by Android",
            isAuthoritative = false,
            lastUpdatedMs = SystemClock.elapsedRealtime(),
            deviceAddressKey = deviceAddressKey(address),
            transport = BluetoothTransport.A2DP,
        )
    }

    private fun parseCodecStatusIntent(intent: Intent) {
        val device = guardedDeviceExtra(intent)
        val permission = hasBluetoothConnectPermission()
        val deviceKey = if (permission) {
            device?.let { deviceAddressKey(safeDeviceAddress(it)) }
        } else {
            null
        }
        // Multipoint guard: a codec change for a device that is not
        // the (unambiguous) routed sink must not overwrite the routed
        // device's reading.
        val routed = singleA2dpSink()
        if (routed != null && device != null && permission) {
            val routedKey = deviceAddressKey(audioDeviceAddress(routed))
            val matches = if (deviceKey != null && routedKey != null) {
                deviceKey == routedKey
            } else {
                namesMatch(safeDeviceName(device), routed.productName?.toString())
            }
            if (!matches) {
                Log.d(TAG, "Ignoring codec change for non-routed A2DP device")
                return
            }
        }
        val deviceName = (if (permission) device?.let { safeDeviceName(it) } else null)
            ?: routed?.productName?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: _telemetry.value.deviceName
            ?: "Bluetooth Device"

        val codecStatus = guardedCodecStatusExtra(intent)
        if (codecStatus != null) {
            val parsed = parseCodecStatusObject(codecStatus, deviceName, deviceKey)
            if (parsed != null) {
                _telemetry.value = parsed
                return
            }
        }
        refreshCurrentDevice()
    }

    internal fun parseCodecStatusObject(
        codecStatus: Any,
        deviceName: String,
        deviceAddressKey: String? = null,
    ): BluetoothTelemetry? {
        // Only the framework's own class: reflection below must never
        // invoke methods on a foreign object from a crafted extra.
        if (codecStatus.javaClass.name != "android.bluetooth.BluetoothCodecStatus") {
            return null
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && codecStatus is android.bluetooth.BluetoothCodecStatus) {
                val codecConfig = codecStatus.codecConfig ?: return null
                parseCodecConfigTyped(codecConfig, deviceName, deviceAddressKey)
            } else {
                val getCodecConfigMethod = codecStatus.javaClass.getMethod("getCodecConfig")
                val codecConfig = getCodecConfigMethod.invoke(codecStatus) ?: return null
                parseCodecConfigReflective(codecConfig, deviceName, deviceAddressKey)
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Failed to parse BluetoothCodecStatus: ${e.message}")
            null
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun parseCodecConfigTyped(
        codecConfig: android.bluetooth.BluetoothCodecConfig,
        deviceName: String,
        deviceAddressKey: String? = null,
    ): BluetoothTelemetry {
        val codecType = codecConfig.codecType
        val sampleRateMask = codecConfig.sampleRate
        val bitsMask = codecConfig.bitsPerSample
        val codecSpecific1 = codecConfig.codecSpecific1

        // API 35's extended type is the only public place a vendor codec —
        // LHDC, aptX Adaptive/Lossless — is named; the classic codecType has
        // no constant for any of them.
        val extendedName = if (Build.VERSION.SDK_INT >= 35) {
            runCatching { codecConfig.extendedCodecType?.codecName }.getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val codecName: String = extendedName ?: try {
            val nameMethod = codecConfig.javaClass.getMethod("getCodecName")
            (nameMethod.invoke(codecConfig) as? String)?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } ?: mapCodecType(codecType)

        val sampleRateHz = mapSampleRate(sampleRateMask)
        val bitDepth = mapBitDepth(bitsMask)
        val mode = when (codecType) {
            SOURCE_CODEC_TYPE_LDAC -> parseLdacQualityMode(codecSpecific1)
            else -> null
        }

        return BluetoothTelemetry(
            isConnected = true,
            deviceName = deviceName,
            codecName = codecName,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            bitrateLabel = "Not exposed by Android",
            mode = mode,
            isAuthoritative = true,
            lastUpdatedMs = SystemClock.elapsedRealtime(),
            deviceAddressKey = deviceAddressKey,
            transport = BluetoothTransport.A2DP,
        )
    }

    internal fun parseCodecConfigReflective(
        codecConfig: Any,
        deviceName: String,
        deviceAddressKey: String? = null,
    ): BluetoothTelemetry {
        val clazz = codecConfig.javaClass

        val codecType = try {
            clazz.getMethod("getCodecType").invoke(codecConfig) as? Int ?: -1
        } catch (_: Throwable) {
            -1
        }

        val sampleRateMask = try {
            clazz.getMethod("getSampleRate").invoke(codecConfig) as? Int ?: 0
        } catch (_: Throwable) {
            0
        }

        val bitsMask = try {
            clazz.getMethod("getBitsPerSample").invoke(codecConfig) as? Int ?: 0
        } catch (_: Throwable) {
            0
        }

        val codecSpecific1 = try {
            val method = clazz.getMethod("getCodecSpecific1")
            (method.invoke(codecConfig) as? Number)?.toLong() ?: 0L
        } catch (_: Throwable) {
            0L
        }

        val codecName = try {
            val nameMethod = clazz.getMethod("getCodecName")
            (nameMethod.invoke(codecConfig) as? String)?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } ?: mapCodecType(codecType)

        val sampleRateHz = mapSampleRate(sampleRateMask)
        val bitDepth = mapBitDepth(bitsMask)
        val mode = when (codecType) {
            SOURCE_CODEC_TYPE_LDAC -> parseLdacQualityMode(codecSpecific1)
            else -> null
        }

        return BluetoothTelemetry(
            isConnected = true,
            deviceName = deviceName,
            codecName = codecName,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            bitrateLabel = "Not exposed by Android",
            mode = mode,
            isAuthoritative = true,
            lastUpdatedMs = SystemClock.elapsedRealtime(),
            deviceAddressKey = deviceAddressKey,
            transport = BluetoothTransport.A2DP,
        )
    }

    companion object {
        private const val TAG = "BluetoothAudioTracker"

        const val ACTION_CODEC_CONFIG_CHANGED = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
        const val EXTRA_CODEC_STATUS = "android.bluetooth.extra.CODEC_STATUS"

        // BluetoothCodecConfig Codec Types
        const val SOURCE_CODEC_TYPE_SBC = 0
        const val SOURCE_CODEC_TYPE_AAC = 1
        const val SOURCE_CODEC_TYPE_APTX = 2
        const val SOURCE_CODEC_TYPE_APTX_HD = 3
        const val SOURCE_CODEC_TYPE_LDAC = 4
        const val SOURCE_CODEC_TYPE_LC3 = 5
        const val SOURCE_CODEC_TYPE_OPUS = 6

        fun mapCodecType(type: Int): String = when (type) {
            SOURCE_CODEC_TYPE_SBC -> "SBC"
            SOURCE_CODEC_TYPE_AAC -> "AAC"
            SOURCE_CODEC_TYPE_APTX -> "aptX"
            SOURCE_CODEC_TYPE_APTX_HD -> "aptX HD"
            SOURCE_CODEC_TYPE_LDAC -> "LDAC"
            SOURCE_CODEC_TYPE_LC3 -> "LC3"
            SOURCE_CODEC_TYPE_OPUS -> "Opus"
            else -> if (type > 6) "Vendor Codec ($type)" else "Unknown"
        }

        fun mapSampleRate(mask: Int): Int? = when {
            mask in setOf(44100, 48000, 88200, 96000, 176400, 192000) -> mask
            mask <= 0 || mask > 63 -> null
            (mask and (1 shl 5)) != 0 -> 192000
            (mask and (1 shl 4)) != 0 -> 176400
            (mask and (1 shl 3)) != 0 -> 96000
            (mask and (1 shl 2)) != 0 -> 88200
            (mask and (1 shl 1)) != 0 -> 48000
            (mask and (1 shl 0)) != 0 -> 44100
            else -> null
        }

        fun mapBitDepth(mask: Int): Int? = when {
            mask in setOf(16, 24, 32) -> mask
            mask <= 0 || mask > 7 -> null
            (mask and (1 shl 2)) != 0 -> 32
            (mask and (1 shl 1)) != 0 -> 24
            (mask and (1 shl 0)) != 0 -> 16
            else -> null
        }

        /**
         * Parses LDAC vendor-specific parameter 1 for the configured nominal quality mode.
         *
         * AOSP LDAC values (from a2dp_vendor_ldac_constants.h):
         * 1000 = High Quality (990 kbps nominal)
         * 1001 = Standard (660 kbps nominal)
         * 1002 = Connection Priority (330 kbps nominal)
         * 1003 = Adaptive Bitrate (ABR)
         */
        fun parseLdacQualityMode(param1: Long): String? = when (param1) {
            1000L -> "High Quality (990 kbps nominal)"
            1001L -> "Standard (660 kbps nominal)"
            1002L -> "Connection Priority (330 kbps nominal)"
            1003L -> "Adaptive Bitrate (ABR)"
            else -> null
        }

        /**
         * Parses LDAC bitrate information.
         * Nominal mode and realtime bitrate are kept strictly separated:
         * realtime bitrate is never guessed or faked and remains "Not exposed by Android".
         */
        fun parseLdacBitrate(param1: Long): Pair<String, String?> {
            return Pair("Not exposed by Android", parseLdacQualityMode(param1))
        }

        @Volatile
        private var sharedInstance: BluetoothAudioTracker? = null

        /**
         * The one process-wide tracker. Callers pair [start] with
         * [stop] (reference-counted); a caller that wants tracking for
         * the process lifetime starts once and never stops. Holds only
         * the application context.
         */
        fun shared(context: Context): BluetoothAudioTracker =
            sharedInstance ?: synchronized(this) {
                sharedInstance
                    ?: BluetoothAudioTracker(context.applicationContext)
                        .also { sharedInstance = it }
            }

        /**
         * Which Bluetooth transport an [AudioDeviceInfo.getType] route
         * is. The constants are compile-time ints, so naming the newer
         * LE types costs nothing on older devices — those sinks simply
         * never appear there.
         */
        fun transportForAudioDeviceType(type: Int): BluetoothTransport = when (type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> BluetoothTransport.A2DP
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_HEARING_AID,
            -> BluetoothTransport.LE_AUDIO
            else -> BluetoothTransport.UNKNOWN
        }

        /** Whether an [AudioDeviceInfo.getType] route is LE Audio, not A2DP. */
        fun isLeAudioType(type: Int): Boolean =
            transportForAudioDeviceType(type) == BluetoothTransport.LE_AUDIO

        /**
         * A routed device's address for [BluetoothTelemetry.forRoutedDevice],
         * or null where Android does not expose one
         * ([AudioDeviceInfo.getAddress] is API 28+, and empty on some
         * devices). Callers pass this straight through; matching falls
         * back to the product name when it is null.
         */
        fun audioDeviceAddress(info: AudioDeviceInfo): String? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { info.address }.getOrNull()?.takeIf { it.isNotBlank() }
            } else {
                null
            }

        /**
         * A stable, non-reversible key for a Bluetooth address, for
         * matching a telemetry reading to a routed device without
         * carrying the raw MAC through state or logs. Normalises case
         * and separators first, so the [BluetoothDevice] and
         * [AudioDeviceInfo] spellings of one address agree. Null for a
         * missing or placeholder address.
         */
        fun deviceAddressKey(address: String?): String? {
            val normalized = address
                ?.replace(":", "")
                ?.replace("-", "")
                ?.replace(".", "")
                ?.trim()
                ?.uppercase()
                ?: return null
            if (normalized.length < 6 || normalized.all { it == '0' }) return null
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalized.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.substring(0, 16)
        }

        /**
         * Exact device-name match, placeholders never matching: a
         * stand-in like "Bluetooth Device" must not verify a reading
         * against an unrelated routed device.
         */
        fun namesMatch(first: String?, second: String?): Boolean {
            val a = first?.trim()?.takeIf { it.isNotBlank() } ?: return false
            val b = second?.trim()?.takeIf { it.isNotBlank() } ?: return false
            if (a in PLACEHOLDER_NAMES || b in PLACEHOLDER_NAMES) return false
            return a.equals(b, ignoreCase = true)
        }

        private val PLACEHOLDER_NAMES = setOf("Bluetooth Device", "Unknown", "System Managed")

        /**
         * Which of [candidates] (address key to name) is the routed
         * device: address key first, then exact name, then the first
         * candidate when the route is unknown. -1 when there are none.
         */
        fun chooseDeviceIndex(
            candidates: List<Pair<String?, String?>>,
            routedAddress: String?,
            routedName: String?,
        ): Int {
            if (candidates.isEmpty()) return -1
            val routedKey = deviceAddressKey(routedAddress)
            if (routedKey != null) {
                val byAddress = candidates.indexOfFirst { it.first == routedKey }
                if (byAddress >= 0) return byAddress
            }
            val byName = candidates.indexOfFirst { namesMatch(it.second, routedName) }
            if (byName >= 0) return byName
            return 0
        }
    }
}
