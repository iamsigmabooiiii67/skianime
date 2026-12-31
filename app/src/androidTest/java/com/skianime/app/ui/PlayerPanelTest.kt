package com.skianime.app.ui

import android.content.pm.ActivityInfo
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.skianime.app.DeviceProfile
import com.skianime.app.R
import com.skianime.app.SkianimeApp
import com.skianime.app.data.Anime
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.DownloadState
import com.skianime.app.data.Episode
import com.skianime.app.data.EpisodeDownload
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.PlayerTitlePreferences
import com.skianime.app.data.SkipInterval
import com.skianime.app.data.Subtitle
import com.skianime.app.data.SubtitleType
import com.skianime.app.deviceProfile
import com.skianime.app.ui.theme.LocalDeviceProfile
import com.skianime.app.ui.theme.SkianimeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class PlayerPanelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun landscape() {
        rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        rule.waitForIdle()
    }

    @Test
    fun tvRestoresEpisodeFocusWithRelatedTitlesAndMetadataStillLoading() {
        val episodes = (1..300).map { Episode(it, "test", title = "Story $it") }
        val anime = Anime(id = 42, titleRomaji = "Evening tide", episodes = 300, recommendations = listOf(Anime(43)))
        var selected = 0
        rule.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalDeviceProfile provides DeviceProfile(true, false, false)) {
                DetailContent(
                    anime, episodes, epLoading = true, epError = null, watched = emptySet(), resumeEpisode = 151,
                    listState = rememberLazyListState(), focusedEpisode = 151, onEpisodeFocused = {},
                    onPlay = { selected = it }, onDownload = {}, onTrack = {}, onOpenAnime = {},
                    libraryEntry = null, onToggleFavorite = {}, onLibraryStatus = {}, onToggleWatched = {}
                )
            }
        }
        rule.onNodeWithText("Story 151").assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(151, selected) }
    }

    @OptIn(UnstableApi::class)
    @Test
    fun compactProfileRendersPausesChangesSpeedSeeksFinishesAndReplays() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = instrumentation.targetContext.deviceProfile()
        val tvRun = device.tv
        if (InstrumentationRegistry.getArguments().getString("expectTv32") == "true") {
            assertTrue("Expected Leanback on a 32-bit process, got $device", device.tv && !device.process64Bit)
            assertTrue(device.compact)
        }
        val file = File(instrumentation.targetContext.cacheDir, "episode.mp4")
        instrumentation.context.assets.open("episode.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val source = EpisodeSources(file.toURI().toString(), "", emptyList(), emptyList(), PlaybackKind.PROGRESSIVE)
        val timer = PlaybackSleepTimer()
        val english = Subtitle("", "English", "en", isDefault = true)
        val speed = mutableStateOf(1f)
        val sheet = mutableStateOf<String?>(null)
        val locked = mutableStateOf(false)
        val ended = mutableStateOf(false)
        val restart = mutableIntStateOf(0)
        val topActions = mutableListOf<String>()
        val navigation = PlayerNavigation(
            audio = "Sub", onBack = { topActions += "back" }, onEpisodes = { sheet.value = "episodes" },
            onPrevious = { topActions += "previous" }, onNext = { topActions += "next" }, onAudio = { topActions += "audio" }
        )
        val starts = AtomicInteger()
        val ends = AtomicInteger()
        val failure = AtomicReference<String>()
        val progress = AtomicLong(-1)
        val firstFrame = AtomicLong(-1)
        rule.runOnUiThread { rule.activity.enableEdgeToEdge() }
        val start = SystemClock.elapsedRealtime()
        rule.setContent {
            SkianimeTheme {
                CompositionLocalProvider(LocalDeviceProfile provides device) {
                    PlayerWindowEffects()
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        VideoPlayer(
                            title = "Evening Tide", episodeNumber = 12, sourceDetail = "Offline  ·  English",
                            sources = source, selectedSubtitle = null, playbackSpeed = speed.value,
                            selectedVideoQualityId = null, onVideoQualitiesChanged = {}, relayUrl = "", relayToken = "",
                            skipIntervals = listOf(SkipInterval("op", 0.0, 8.0), SkipInterval("ed", 19.0, 23.5)), autoSkipOpenings = false,
                            autoSkipEndings = false, resumePositionMs = 2_000, restartToken = restart.intValue,
                            onControlsVisible = {}, onProgress = { position, _ -> progress.set(position) },
                            onStarted = {
                                firstFrame.compareAndSet(-1L, SystemClock.elapsedRealtime() - start)
                                starts.incrementAndGet()
                            },
                            onFinished = { ended.value = true; ends.incrementAndGet() }, onError = { message, _ -> failure.set(message) },
                            onPlaybackSpeed = { sheet.value = "speed" }, onPlaybackOptions = { sheet.value = "settings" },
                            onPlaybackSubtitles = { sheet.value = "subtitles" }, navigation = navigation,
                            offline = true, sleepTimer = timer, seekIntervalSeconds = 5, controlsLocked = sheet.value != null,
                            touchLocked = ended.value || locked.value,
                            showPlaybackStats = speed.value != 1f, modifier = Modifier.fillMaxSize()
                        )
                        if (locked.value) {
                            PlayerAction("Unlock", { locked.value = false }, Modifier.initialPlayerFocus())
                        } else if (ended.value) {
                            EpisodeEndOverlay(13, title = "Evening Tide", onReplay = {
                                ended.value = false
                                restart.intValue++
                            }, onNext = {})
                        } else if (!device.tv && sheet.value == null) {
                            PlayerHeader(12, navigation)
                        }
                    }
                    when (sheet.value) {
                        "speed" -> PlaybackSpeedSheet(speed.value, { speed.value = it; sheet.value = null }, { sheet.value = null })
                        "settings" -> PlayerPanel("Playback settings", onDismiss = { sheet.value = null }) {
                            PlaybackSettingsRows(PlayerTitlePreferences(speed = speed.value), "English", { sheet.value = "subtitles" },
                                { sheet.value = "speed" }, { sheet.value = "size" }, { sheet.value = "sync" })
                            PanelSection("Downloads")
                            PlayerPanelRow("Episodes", detail = "24 downloaded", icon = R.drawable.ic_player_episodes,
                                onClick = { sheet.value = "episodes" })
                            SleepTimerRow(timer)
                            PlayerPanelRow("Screen lock", icon = R.drawable.ic_player_lock, onClick = {
                                locked.value = true
                                sheet.value = null
                            })
                        }
                        "episodes" -> PlayerEpisodeSelector((1..24).toList(), 12, { sheet.value = null }) { sheet.value = null }
                        "subtitles" -> SubtitleSheet(listOf(english), english, SubtitleType.SOFT, tracksKnown = true,
                            onSelect = { sheet.value = null }, onDismiss = { sheet.value = null })
                        "size" -> PictureSizeSheet(0, { sheet.value = null }) { sheet.value = null }
                        "sync" -> AudioSyncSheet(0, { sheet.value = null }) {}
                        else -> Unit
                    }
                }
            }
        }
        fun awaitEvent(condition: () -> Boolean) {
            rule.waitUntil(20_000) { failure.get() != null || condition() }
            check(failure.get() == null) { "Offline playback failed: ${failure.get()}" }
        }
        awaitEvent { starts.get() > 0 }
        if (tvRun) remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
        val native = rule.runOnIdle {
            val root = rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content)
            root.descendants.filterIsInstance<RemotePlayerView>().single().also {
                val player = requireNotNull(it.player)
                if (tvRun) {
                    assertFalse("OK should pause while watching", player.playWhenReady)
                    if (player.currentPosition >= 8_000L) player.seekTo(2_000L)
                } else {
                    player.pause()
                    it.showController()
                }
            }
        }
        awaitEvent { progress.get() >= 2_000 }
        if (tvRun) awaitSkipPrompt(native)
        rule.runOnIdle {
            assertEquals("Evening Tide", native.findViewById<TextView>(R.id.player_title).text.toString())
            assertEquals("EPISODE 12", native.findViewById<TextView>(R.id.player_episode).text.toString())
            assertTrue(native.findViewById<View>(R.id.player_actions).isShown)
        }
        screenshot("player-offline-controls.png")
        val beforeScrub = rule.runOnIdle { requireNotNull(native.player).currentPosition }
        if (tvRun) {
            exerciseTvRemote(native)
            rule.runOnIdle {
                assertEquals(listOf("previous", "back", "next", "audio"), topActions)
                assertEquals(beforeScrub, requireNotNull(native.player).currentPosition)
                assertFalse(requireNotNull(native.player).playWhenReady)
            }
        }
        val downTime = SystemClock.uptimeMillis()
        fun scrub(action: Int) = rule.runOnIdle {
            val timeline = native.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, timeline.width * 0.89f, timeline.height / 2f, 0)
            try {
                assertTrue(timeline.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        scrub(MotionEvent.ACTION_DOWN)
        rule.runOnIdle {
            val preview = native.findViewById<TextView>(R.id.scrub_preview)
            assertTrue(preview.isShown && preview.text.startsWith("Ending"))
            assertTrue(preview.text.endsWith(native.findViewById<TextView>(androidx.media3.ui.R.id.exo_position).text))
            assertFalse(native.findViewById<View>(R.id.player_metadata).isShown)
        }
        screenshot("player-scrubbing.png")
        scrub(MotionEvent.ACTION_CANCEL)
        rule.runOnIdle {
            assertEquals(beforeScrub, requireNotNull(native.player).currentPosition)
            assertTrue(native.findViewById<View>(R.id.player_metadata).isShown)
            if (!tvRun) native.findViewById<View>(R.id.playback_options).performClick()
        }
        if (tvRun) {
            remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
        } else {
            rule.onNodeWithText("Playback speed").assertIsDisplayed()
            screenshot("player-offline-settings.png")
            rule.onNodeWithContentDescription("Close Playback settings").performClick()
            rule.onNodeWithContentDescription("Select episode 12").performClick()
            rule.onNodeWithText("Episode 12").assertIsSelected()
            screenshot("player-episodes.png")
            assertSingleLine("Episode 12")
            rule.onNodeWithContentDescription("Close Episodes").performClick()
            rule.runOnIdle { native.findViewById<View>(R.id.playback_speed).performClick() }
        }
        rule.onNodeWithText("1x").assertIsSelected()
        screenshot("player-speed.png")
        if (tvRun) {
            rule.onNodeWithText("1x").assertIsFocused()
            repeat(2) { remoteKey(KeyEvent.KEYCODE_DPAD_DOWN) }
            rule.onNodeWithText("1.75x").assertIsFocused()
            remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
            assertRemoteFocus(native, R.id.playback_speed)
            remoteKey(KeyEvent.KEYCODE_DPAD_UP)
            assertRemoteFocus(native, androidx.media3.ui.R.id.exo_progress)
        } else rule.onNodeWithText("1.75x").performScrollTo().performClick()
        rule.runOnIdle {
            val player = requireNotNull(native.player)
            assertEquals(1.75f, player.playbackParameters.speed, 0.001f)
            assertFalse(player.playWhenReady)
            if (!tvRun) native.findViewById<View>(androidx.media3.ui.R.id.exo_ffwd).performClick()
        }
        if (tvRun) remoteKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.runOnIdle { assertEquals(beforeScrub + 5_000L, requireNotNull(native.player).currentPosition) }
        screenshot("player-offline-stats.png")
        if (tvRun) {
            remoteKey(KeyEvent.KEYCODE_DPAD_LEFT)
            rule.runOnIdle { assertEquals(beforeScrub, requireNotNull(native.player).currentPosition) }
            awaitSkipPrompt(native)
            remoteKey(KeyEvent.KEYCODE_DPAD_UP)
            assertRemoteFocus(native, R.id.skip_segment)
            remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
            assertRemoteFocus(native, androidx.media3.ui.R.id.exo_progress)
            rule.runOnIdle { assertEquals(8_000L, requireNotNull(native.player).currentPosition) }
            remoteKey(KeyEvent.KEYCODE_DPAD_UP)
            assertRemoteFocus(native, R.id.tv_episodes)
            remoteKey(KeyEvent.KEYCODE_BACK)
            remoteKey(KeyEvent.KEYCODE_DPAD_DOWN)
            assertRemoteFocus(native, androidx.media3.ui.R.id.exo_play_pause)
        }
        rule.runOnIdle {
            val player = requireNotNull(native.player)
            player.seekTo(player.duration - 1_200)
            player.play()
        }
        awaitEvent { ends.get() > 0 }
        assertEquals(1, starts.get())
        if (tvRun) awaitFocusedAction("Next episode")
        rule.onNodeWithText("Episode 13").assertIsDisplayed()
        screenshot("player-end.png")
        if (tvRun) {
            remoteKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            rule.onNodeWithText("Replay").assertIsFocused()
            remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
        } else rule.onNodeWithText("Replay").performClick()
        awaitEvent { starts.get() == 2 }
        rule.runOnIdle {
            val player = requireNotNull(native.player)
            assertTrue(player.playWhenReady)
            assertTrue(player.currentPosition < 5_000L)
            assertEquals(1, ends.get())
        }
        if (tvRun) {
            remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
            rule.runOnIdle { assertFalse("OK should pause again after replay", requireNotNull(native.player).playWhenReady) }
        }
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "player-ui")
        File(folder, "offline-timing.txt").writeText("$device\nCompose to first frame: ${firstFrame.get()} ms\n")
    }

    @OptIn(UnstableApi::class)
    @Test
    fun nextOfflineEpisodeRendersAtItsOwnResumePosition() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = instrumentation.targetContext.deviceProfile()
        val sources = listOf(12, 13).associateWith { number ->
            val file = File(instrumentation.targetContext.cacheDir, "transition-$number.mp4")
            instrumentation.context.assets.open("episode.mp4").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            EpisodeSources(file.toURI().toString(), "", emptyList(), emptyList(), PlaybackKind.PROGRESSIVE)
        }
        val episode = mutableIntStateOf(12)
        val ended = mutableStateOf(false)
        var now = 0L
        val timer = PlaybackSleepTimer { now }
        val navigation = PlayerNavigation(audio = null, onBack = {}, onEpisodes = {})
        val starts = mutableListOf<Pair<Int, String?>>()
        val finishes = mutableListOf<Int>()
        var failure: String? = null
        var nextFrameMs = -1L
        val root = rule.runOnUiThread { rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content) }
        fun view() = root.descendants.filterIsInstance<RemotePlayerView>().single()
        fun player() = requireNotNull(view().player)
        fun awaitPlayback(condition: () -> Boolean) {
            rule.waitUntil(20_000) {
                rule.runOnUiThread {
                    check(failure == null) { "Offline playback failed: $failure" }
                    check(finishes.size <= 1) { "Unexpected episode completions: $finishes" }
                    condition()
                }
            }
        }
        rule.setContent {
            val number = episode.intValue
            PlaybackTimerEffect(timer)
            CompositionLocalProvider(LocalDeviceProfile provides device) {
                Box(Modifier.fillMaxSize()) {
                    VideoPlayer(
                        episodeNumber = number, sources = sources.getValue(number), offline = true,
                        selectedSubtitle = null, playbackSpeed = 1f, selectedVideoQualityId = null,
                        onVideoQualitiesChanged = {}, relayUrl = "", relayToken = "", skipIntervals = emptyList(),
                        autoSkipOpenings = false, autoSkipEndings = false, restartToken = 0,
                        resumePositionMs = if (number == 12) 22_000L else 8_000L,
                        onControlsVisible = {}, onProgress = { _, _ -> },
                        onStarted = {
                            val current = player()
                            starts += number to current.currentMediaItem?.localConfiguration?.uri?.toString()
                            if (number == 13) nextFrameMs = current.currentPosition
                        },
                        onFinished = { finishes += number; ended.value = true },
                        onError = { message, _ -> failure = message }, navigation = navigation,
                        sleepTimer = timer, touchLocked = ended.value, modifier = Modifier.fillMaxSize()
                    )
                    if (ended.value) {
                        EpisodeEndOverlay(13, onReplay = {}, onNext = {
                            ended.value = false
                            episode.intValue = 13
                        })
                    }
                }
            }
        }
        awaitPlayback { ended.value }
        if (device.tv) awaitFocusedAction("Next episode")
        val next = rule.onNodeWithText("Next episode").assertIsDisplayed()
        if (device.tv) {
            remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
        } else next.performClick()
        awaitPlayback { nextFrameMs >= 0 }
        rule.runOnIdle {
            assertTrue("Episode 13 first frame at $nextFrameMs ms", nextFrameMs in 8_000L..11_000L)
        }
        awaitPlayback { player().let { it.isPlaying && it.currentPosition >= nextFrameMs + 500L } }
        rule.runOnIdle {
            assertEquals(listOf(12 to sources.getValue(12).url, 13 to sources.getValue(13).url), starts)
            assertEquals(listOf(12), finishes)
            assertFalse(ended.value)
            assertTrue(view().keepScreenOn)
            timer.cycle()
            now = timer.deadline
        }
        awaitPlayback { timer.expired && !player().playWhenReady && !view().keepScreenOn }
        rule.runOnIdle { player().play() }
        awaitPlayback { !timer.blocksAutoplay && player().isPlaying && view().keepScreenOn }
    }

    @Test
    fun completingDownloadedEpisodeMarksItWatchedAndPlaysItsVerifiedSuccessor() {
        OfflineEpisodeTransition(rule).verify()
    }

    @Test
    fun activeDownloadUpdatesWithoutLosingTheSelectedFilter() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = (context.applicationContext as SkianimeApp).container
        val entry = EpisodeDownload("test-progress-row", Anime(91, titleRomaji = "Evening Tide"), 13,
            AudioPreference.SUB, "720p", "file:///test-downloads", state = DownloadState.RUNNING, progress = 12)
        val store = container.downloads
        check(store.get(entry.id) == null)
        store.put(entry)
        try {
            rule.setContent {
                SkianimeTheme {
                    DownloadsScreen(container, onBack = {}, onPlayOffline = {}, onOpenDetail = {})
                }
            }
            rule.onNodeWithText("Active").performClick().assertIsSelected()
            rule.onNodeWithText("Downloading · 12%", substring = true).performScrollTo().assertIsDisplayed()
            rule.runOnIdle { store.update(entry.id) { it.copy(progress = 46, bytes = 42L * 1024 * 1024) } }
            rule.onNodeWithText("Downloading · 46%", substring = true).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Pause").performScrollTo().assertIsDisplayed()
            screenshot("downloads-active.png")
            rule.runOnIdle { store.update(entry.id) { it.copy(state = DownloadState.PAUSED) } }
            rule.onNodeWithText("Active").assertIsSelected()
            rule.onNodeWithText("Attention").performClick()
            rule.onNodeWithText("Paused · 46%", substring = true).performScrollTo().assertIsDisplayed()
        } finally {
            store.remove(entry.id)
        }
    }

    @OptIn(UnstableApi::class)
    private fun exerciseTvRemote(native: RemotePlayerView) {
        fun move(key: Int, expected: Int) {
            remoteKey(key)
            assertRemoteFocus(native, expected)
        }
        val up = KeyEvent.KEYCODE_DPAD_UP
        val down = KeyEvent.KEYCODE_DPAD_DOWN
        val left = KeyEvent.KEYCODE_DPAD_LEFT
        val right = KeyEvent.KEYCODE_DPAD_RIGHT
        val ok = KeyEvent.KEYCODE_DPAD_CENTER
        val back = KeyEvent.KEYCODE_BACK
        remoteKey(back)
        rule.runOnIdle { assertFalse(native.isControllerFullyVisible) }
        move(up, R.id.skip_segment)
        move(up, R.id.tv_episodes)
        screenshot("tv-remote-header.png")
        move(left, R.id.tv_previous)
        remoteKey(ok)
        move(left, R.id.tv_back)
        remoteKey(ok)
        move(right, R.id.tv_previous)
        move(right, R.id.tv_episodes)
        move(right, R.id.tv_next)
        remoteKey(ok)
        move(right, R.id.tv_audio)
        remoteKey(ok)
        move(left, R.id.tv_next)
        move(left, R.id.tv_episodes)
        remoteKey(ok)
        rule.onNodeWithText("Episode 12").assertIsSelected().assertIsFocused()
        screenshot("player-episodes.png")
        remoteKey(down)
        rule.onNodeWithText("Episode 13").assertIsFocused()
        move(back, R.id.tv_episodes)
        move(down, R.id.skip_segment)
        move(down, androidx.media3.ui.R.id.exo_progress)
        move(down, R.id.playback_options)
        remoteKey(ok)
        rule.onNodeWithContentDescription("Close Playback settings").assertIsFocused()
        remoteKey(down)
        rule.onNodeWithText("Subtitles").assertIsFocused()
        screenshot("player-offline-settings.png")
        remoteKey(down)
        rule.onNodeWithText("Playback speed").assertIsFocused()
        remoteKey(down)
        rule.onNodeWithText("Picture size").assertIsFocused()
        remoteKey(ok)
        remoteKey(down)
        rule.onNodeWithText("Fit").assertIsSelected().assertIsFocused()
        move(back, R.id.playback_options)
        remoteKey(ok)
        repeat(4) { remoteKey(down) }
        rule.onNodeWithText("Audio sync").assertIsFocused()
        remoteKey(ok)
        remoteKey(down)
        rule.onNodeWithText("Later").assertIsFocused()
        remoteKey(left)
        rule.onNodeWithText("Earlier").assertIsFocused()
        remoteKey(down)
        rule.onNodeWithText("Reset timing").assertIsFocused()
        move(back, R.id.playback_options)
        move(left, R.id.playback_subtitles)
        remoteKey(ok)
        repeat(2) { remoteKey(down) }
        rule.onNodeWithText("English").assertIsSelected().assertIsFocused()
        remoteKey(down)
        remoteKey(left)
        rule.onNodeWithText("Smaller").assertIsFocused()
        remoteKey(right)
        rule.onNodeWithText("Larger").assertIsFocused()
        remoteKey(down)
        rule.onNodeWithText("Dark background").assertIsFocused()
        remoteKey(down)
        remoteKey(left)
        rule.onNodeWithText("Earlier").assertIsFocused()
        remoteKey(right)
        rule.onNodeWithText("Later").assertIsFocused()
        screenshot("tv-remote-subtitles.png")
        move(back, R.id.playback_subtitles)
        move(right, R.id.playback_options)
        remoteKey(ok)
        repeat(7) { remoteKey(down) }
        rule.onNodeWithText("Screen lock").assertIsDisplayed().assertIsFocused()
        remoteKey(ok)
        awaitFocusedAction("Unlock")
        remoteKey(right)
        rule.onNodeWithText("Unlock").assertIsFocused()
        remoteKey(ok)
        move(down, androidx.media3.ui.R.id.exo_play_pause)
        move(right, androidx.media3.ui.R.id.exo_rew)
        move(right, androidx.media3.ui.R.id.exo_ffwd)
        move(right, R.id.playback_speed)
        move(left, androidx.media3.ui.R.id.exo_ffwd)
        move(left, androidx.media3.ui.R.id.exo_rew)
        move(left, androidx.media3.ui.R.id.exo_play_pause)
        move(up, androidx.media3.ui.R.id.exo_progress)
        move(down, androidx.media3.ui.R.id.exo_play_pause)
        move(right, androidx.media3.ui.R.id.exo_rew)
        move(right, androidx.media3.ui.R.id.exo_ffwd)
        move(right, R.id.playback_speed)
        screenshot("tv-remote-actions.png")
    }

    private fun remoteKey(code: Int) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        assertTrue("Could not send ${KeyEvent.keyCodeToString(code)}", device.pressKeyCode(code))
        rule.waitForIdle()
    }

    private fun awaitFocusedAction(label: String) {
        // Dialog window focus can arrive a frame later than Compose idleness on a TV.
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasText(label, substring = true) and isFocused()).fetchSemanticsNodes().size == 1
        }
    }

    @OptIn(UnstableApi::class)
    private fun awaitSkipPrompt(native: RemotePlayerView) {
        rule.waitUntil(5_000) {
            rule.runOnUiThread { native.findViewById<View>(R.id.skip_segment).isShown }
        }
    }

    @OptIn(UnstableApi::class)
    private fun assertRemoteFocus(native: RemotePlayerView, expected: Int) = rule.runOnIdle {
        val view = native.findViewById<View>(expected)
        assertTrue("Expected ${native.resources.getResourceEntryName(expected)}, focused: ${rule.activity.currentFocus}",
            view.isShown && view.isFocused)
    }

    @Test
    fun tvReturnsToNextAfterCancellingAutoplayAndDismissingAnError() {
        if (!rule.activity.deviceProfile().tv) return
        val next = AtomicInteger()
        val blocked = mutableStateOf(false)
        rule.setContent {
            EpisodeEndOverlay(13, autoplay = true, countdownSeconds = 30, blocked = blocked.value,
                onReplay = { error("Replay was not selected") }, onNext = {
                    next.incrementAndGet()
                    blocked.value = true
                })
            if (blocked.value) PlayerAction("Dismiss", { blocked.value = false }, Modifier.initialPlayerFocus())
        }
        awaitFocusedAction("Next episode")
        remoteKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        remoteKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.onNodeWithText("Cancel autoplay").assertIsFocused()
        remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
        awaitFocusedAction("Next episode")
        remoteKey(KeyEvent.KEYCODE_ENTER)
        assertEquals(1, next.get())
        awaitFocusedAction("Dismiss")
        remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
        awaitFocusedAction("Next episode")
        remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(2, next.get())
    }

    @Test
    fun finalEpisodeFocusesReplayAndAllowsTheTvBackButton() {
        if (!rule.activity.deviceProfile().tv) return
        val backs = AtomicInteger()
        rule.setContent {
            EpisodeEndOverlay(null, autoplay = true, onBack = { backs.incrementAndGet() },
                onReplay = { error("Unexpected replay") }, onNext = { error("No next episode") })
        }
        awaitFocusedAction("Replay")
        remoteKey(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { backs.get() == 1 }
    }

    @Test
    fun replayCancelsTheCountdownBeforeStartingAnotherEpisode() {
        val next = AtomicInteger()
        val replay = AtomicInteger()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            EpisodeEndOverlay(13, autoplay = true, countdownSeconds = 3, onReplay = { replay.incrementAndGet() },
                onNext = { next.incrementAndGet() })
        }
        rule.mainClock.advanceTimeBy(2_750)
        rule.onNodeWithText("Replay").performClick()
        rule.mainClock.advanceTimeBy(1_000)
        rule.mainClock.autoAdvance = true
        assertEquals(1, replay.get())
        assertEquals(0, next.get())
    }

    @Test
    fun cancelAutoplayKeepsReplayAndManualNextAvailable() {
        val next = AtomicInteger()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            EpisodeEndOverlay(13, autoplay = true, countdownSeconds = 3, onReplay = {}, onNext = { next.incrementAndGet() })
        }
        rule.mainClock.advanceTimeBy(250)
        rule.onNodeWithText("Cancel autoplay").performClick()
        rule.mainClock.advanceTimeBy(5_000)
        rule.mainClock.autoAdvance = true
        assertEquals(0, next.get())
        rule.onNodeWithText("Replay").assertIsDisplayed()
        rule.onNodeWithText("Next episode").performClick()
        rule.runOnIdle { assertEquals(1, next.get()) }
    }

    @Test
    fun longSettingsListScrollsAndKeepsSelection() {
        val selected = mutableStateOf(0)
        rule.setContent {
            PlayerPanel("Playback speed", onDismiss = {}) {
                repeat(12) { index ->
                    PlayerPanelRow(
                        label = "Speed ${index + 1}",
                        selected = selected.value == index,
                        onClick = { selected.value = index }
                    )
                }
            }
        }
        if (InstrumentationRegistry.getInstrumentation().targetContext.deviceProfile().tv) {
            rule.onNodeWithContentDescription("Close Playback speed").assertIsFocused()
            repeat(12) { remoteKey(KeyEvent.KEYCODE_DPAD_DOWN) }
            rule.onNodeWithText("Speed 12").assertIsFocused().assertIsDisplayed()
            remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
            rule.onNodeWithText("Speed 12").assertIsSelected()
        } else rule.onNodeWithText("Speed 12").performScrollTo().performClick().assertIsSelected()
        assertEquals(11, selected.value)
        screenshot("player-panel-scroll.png")
    }

    @Test
    fun episodeSelectorOpensAtCurrentEpisodeAndSupportsRemoteSelection() {
        var selected = 0
        rule.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            PlayerEpisodeSelector((1..500).toList(), 320, onDismiss = {}) { selected = it }
        }
        assertSingleLine("Episode 320")
        rule.onNodeWithText("Episode 320").assertIsDisplayed().assertIsSelected()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        rule.onNodeWithText("Episode 320").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Episode 321").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(321, selected) }
    }

    @Test
    fun narrowPanelKeepsEpisodeAndStatusLabelsIntactWithLargeText() {
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.5f)) {
                Box(Modifier.fillMaxSize().background(PlayerColors.surface), contentAlignment = Alignment.Center) {
                    PlayerPanelRow("Episode 1200", modifier = Modifier.width(272.dp), detail = "Now playing", selected = true,
                        icon = R.drawable.ic_player_audio, onClick = {})
                }
            }
        }
        screenshot("player-large-text.png")
        assertSingleLine("Episode 1200")
        assertSingleLine("Now playing")
    }

    private fun assertSingleLine(label: String) {
        val results = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertEquals("$label wrapped", 1, layout.lineCount)
        assertFalse("$label ellipsized", layout.isLineEllipsized(0))
        assertEquals("$label truncated", label.length, layout.getLineEnd(0, visibleEnd = true))
        // Compose 1.11 uses the entire available width for semantics paragraphs (b/586010498).
        val width = layout.getLineRight(0) - layout.getLineLeft(0)
        assertTrue("$label needs $width px in ${layout.size}", width <= layout.size.width)
        assertFalse("$label clipped vertically", layout.didOverflowHeight)
    }

    @Test
    fun settingsHaveReadableValuesAndCloseFromTheHeader() {
        var closed = false
        rule.setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                PlayerPanel("Playback settings", onDismiss = { closed = true }) {
                    PlaybackSettingsRows(PlayerTitlePreferences(), "English", {}, {}, {}, {}, quality = "720p", onQuality = {})
                    PlayerPanelRow("Sources", detail = "AniLight", icon = R.drawable.ic_player_source, onClick = {})
                }
            }
        }
        rule.onNodeWithText("Subtitles").assertIsDisplayed()
        rule.onNodeWithText("English").assertIsDisplayed()
        screenshot("player-settings-landscape.png")
        rule.onNodeWithContentDescription("Close Playback settings").performClick()
        rule.runOnIdle { assertTrue(closed) }
    }

    @Test
    fun remoteCanMoveFromCloseToTheFirstSetting() {
        var selected = false
        rule.setContent {
            PlayerPanel("Video quality", onDismiss = {}) {
                val input = LocalInputModeManager.current
                LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
                PlayerPanelRow("Unavailable", enabled = false, onClick = { error("Disabled row was activated") })
                PlayerPanelRow("Auto", selected = true, onClick = { selected = true })
                PlayerPanelRow("720p", onClick = {})
            }
        }
        rule.onNodeWithText("Unavailable").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Close Video quality")
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        rule.onNodeWithContentDescription("Close Video quality").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Auto").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertTrue(selected) }
    }

    @OptIn(UnstableApi::class)
    @Test
    fun nativeControlsFitAndOpenSubtitlesInLandscape() {
        var native: RemotePlayerView? = null
        var subtitles = false
        rule.setContent {
            AndroidView(
                factory = { context ->
                    (LayoutInflater.from(context).inflate(R.layout.playback_view, null) as RemotePlayerView).apply {
                        native = this
                        player = object : SimpleBasePlayer(Looper.getMainLooper()) {
                            override fun getState(): State = State.Builder()
                                .setAvailableCommands(Player.Commands.Builder().addAll(
                                    Player.COMMAND_PLAY_PAUSE,
                                    Player.COMMAND_SEEK_BACK,
                                    Player.COMMAND_SEEK_FORWARD,
                                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                                    Player.COMMAND_GET_TIMELINE,
                                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM
                                ).build())
                                .setPlaylist(listOf(MediaItemData.Builder("episode")
                                    .setDurationUs(1_440_000_000L).setIsSeekable(true).build()))
                                .setPlaybackState(Player.STATE_READY)
                                .setContentPositionMs(84_000L)
                                .build()
                        }
                        controllerShowTimeoutMs = 0
                        setEpisodeInfo("Evening Tide", 12, "AniLight  ·  English")
                        setSkipIntervals(listOf(SkipInterval("op", 24.0, 114.0), SkipInterval("ed", 1340.0, 1430.0)))
                        setActiveSkip(SkipInterval("op", 24.0, 114.0))
                        setSpeedShortcut(1.25f, true)
                        onSubtitles = { subtitles = true }
                        showController()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
        rule.runOnIdle {
            val view = requireNotNull(native)
            val shortcut = view.findViewById<View>(R.id.playback_subtitles)
            val bounds = android.graphics.Rect()
            assertTrue(shortcut.getGlobalVisibleRect(bounds))
            assertEquals(shortcut.width, bounds.width())
            assertEquals(shortcut.height, bounds.height())
            shortcut.performClick()
            assertTrue(subtitles)
        }
        screenshot("player-controls-landscape.png")
        rule.runOnIdle { native?.player = null }
    }

    private fun screenshot(name: String) {
        rule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "player-ui")
        check(folder.isDirectory || folder.mkdirs())
        val device = UiDevice.getInstance(instrumentation)
        assertTrue(device.takeScreenshot(File(folder, name)))
        assertFalse("A system error dialog is covering the preview", device.hasObject(By.res("android", "aerr_close")))
    }
}
