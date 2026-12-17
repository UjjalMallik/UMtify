package com.music.bitchord

import android.app.ActivityManager
import android.content.Context

/**
 * Low-RAM classification for image/animation sizing gates (bounded decode
 * density cap, crossfade suppression). [ActivityManager.getMemoryClass] is
 * the per-app heap cap, so a small class is a reasonable proxy for "decode
 * smaller" even on otherwise capable phones.
 */
internal fun Context.isLowRamDevice(): Boolean {
    val manager = getSystemService(ActivityManager::class.java) ?: return false
    return isLowRamDevice(manager.isLowRamDevice, manager.memoryClass)
}

internal fun isLowRamDevice(oemLowRam: Boolean, memoryClassMb: Int): Boolean =
    oemLowRam || memoryClassMb <= 256

/**
 * Low-RAM classification for the realtime-blur gate only. This must NOT use
 * the memory-class clause: 256 MB is a common heap cap on capable 6-12 GB
 * Android 12+ phones, and using it here dropped those phones into the opaque
 * BlurTier fallback (Liquid Glass looked like flat black) even with Power
 * Saver off. Only the OEM-declared low-RAM flag constrains blur.
 */
internal fun Context.isBlurConstrainedDevice(): Boolean {
    val manager = getSystemService(ActivityManager::class.java) ?: return false
    return isBlurConstrainedDevice(manager.isLowRamDevice, manager.memoryClass)
}

internal fun isBlurConstrainedDevice(oemLowRam: Boolean, @Suppress("UNUSED_PARAMETER") memoryClassMb: Int): Boolean =
    oemLowRam
