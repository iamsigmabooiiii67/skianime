package com.skianime.app

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Process

internal fun Context.isTelevision(): Boolean =
    (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
        Configuration.UI_MODE_TYPE_TELEVISION ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_TELEVISION)

// Some set-top boxes report a normal Android UI but only have a directional remote.
internal fun Context.usesPlayerRemote(): Boolean = isTelevision() || with(resources.configuration) {
    touchscreen == Configuration.TOUCHSCREEN_NOTOUCH && (navigation == Configuration.NAVIGATION_DPAD ||
        android.view.KeyCharacterMap.deviceHasKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER))
}

internal data class DeviceProfile(val tv: Boolean, val process64Bit: Boolean, val lowRam: Boolean) {
    val compact = lowRam || (tv && !process64Bit)
    val constrained = tv || !process64Bit || lowRam
    val label = when {
        tv && !process64Bit -> "32-bit TV"
        tv && lowRam -> "Low-memory TV"
        tv -> "Android TV"
        lowRam -> "Low memory"
        !process64Bit -> "32-bit Android"
        else -> "Standard"
    }

    fun sourceQuality(preferredHeight: Int?): String? = when {
        preferredHeight != null -> "${preferredHeight}p"
        constrained -> "720p"
        else -> null
    }
}

// A 64-bit SoC can ship with a 32-bit Android TV userspace. The process owns the memory budget.
internal fun Context.deviceProfile() = DeviceProfile(
    tv = isTelevision(),
    process64Bit = Process.is64Bit(),
    lowRam = getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
)
