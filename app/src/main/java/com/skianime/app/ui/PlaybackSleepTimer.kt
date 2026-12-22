package com.skianime.app.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class PlaybackSleepTimer(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var minutes by mutableIntStateOf(0)
    var deadline by mutableLongStateOf(0L)
        private set
    var expired by mutableStateOf(false)
        private set
    val label: String get() = if (minutes == 0) "Off" else "$minutes min"
    fun remainingLabel(nowMs: Long = now()): String {
        if (deadline == 0L) return "Off"
        val seconds = ((deadline - nowMs).coerceAtLeast(0) + 999) / 1000
        return "%d:%02d remaining".format(seconds / 60, seconds % 60)
    }

    fun cycle() {
        minutes = when (minutes) {
            0 -> 15
            15 -> 30
            30 -> 60
            else -> 0
        }
        expired = false
        deadline = if (minutes == 0) 0 else now() + minutes * 60_000L
    }

    fun expire() {
        clear()
        expired = true
    }

    fun clear() {
        deadline = 0
        minutes = 0
        expired = false
    }
}
