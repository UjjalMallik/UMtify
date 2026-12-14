package com.music.bitchord

import android.app.ActivityManager
import android.content.Context

internal fun Context.isLowRamDevice(): Boolean {
    val manager = getSystemService(ActivityManager::class.java) ?: return false
    return manager.isLowRamDevice || manager.memoryClass <= 256
}
