package com.skianime.app.ui

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import java.util.Formatter

internal fun speedLabel(speed: Float): String =
    if (speed == speed.toInt().toFloat()) "${speed.toInt()}x" else "${speed}x"

internal fun audioSyncLabel(offsetMs: Int): String = when {
    offsetMs == 0 -> "0 ms"
    offsetMs > 0 -> "+${offsetMs} ms"
    else -> "−${-offsetMs} ms"
}

@OptIn(UnstableApi::class)
internal fun seekPositionLabel(positionMs: Long): String {
    val text = StringBuilder()
    return Util.getStringForTime(text, Formatter(text), positionMs.coerceAtLeast(0))
}
