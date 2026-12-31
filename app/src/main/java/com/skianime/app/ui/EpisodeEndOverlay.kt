package com.skianime.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

@Composable
internal fun EpisodeEndOverlay(
    nextEpisode: Int?,
    title: String = "",
    autoplay: Boolean = false,
    countdownSeconds: Int = 5,
    blocked: Boolean = false,
    sleepTimer: PlaybackSleepTimer? = null,
    onBack: () -> Unit = {},
    onReplay: () -> Unit,
    onNext: () -> Unit
) {
    var cancelled by remember(nextEpisode, autoplay, countdownSeconds) { mutableStateOf(false) }
    var secondsLeft by remember(nextEpisode, autoplay, countdownSeconds) { mutableIntStateOf(countdownSeconds) }
    val currentOnNext by rememberUpdatedState(onNext)
    val countdownActive = autoplay && nextEpisode != null && !cancelled && !blocked && sleepTimer?.blocksAutoplay != true
    LaunchedEffect(countdownActive, nextEpisode, countdownSeconds, sleepTimer) {
        if (!countdownActive) return@LaunchedEffect
        while (secondsLeft > 0) {
            delay(1_000)
            if (cancelled || sleepTimer?.blocksAutoplay == true) return@LaunchedEffect
            secondsLeft--
        }
        if (cancelled || sleepTimer?.blocksAutoplay == true) return@LaunchedEffect
        cancelled = true
        currentOnNext()
    }
    if (blocked) return
    EpisodeEndCard(
        title, nextEpisode, secondsLeft.takeIf { countdownActive }, countdownSeconds,
        onReplay = { cancelled = true; sleepTimer?.resumeManually(); onReplay() },
        onNext = { cancelled = true; sleepTimer?.resumeManually(); onNext() },
        onCancel = { cancelled = true },
        onBack = { cancelled = true; onBack() }
    )
}
