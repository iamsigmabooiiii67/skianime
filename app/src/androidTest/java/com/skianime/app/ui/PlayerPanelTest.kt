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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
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
import com.skianime.app.data.Anime
import com.skianime.app.data.Episode
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import com.skianime.app.data.PlayerTitlePreferences
import com.skianime.app.data.SkipInterval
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
        val tvRun = InstrumentationRegistry.getArguments().getString("expectTv32") == "true"
        if (tvRun) {
            assertTrue("Expected Leanback on a 32-bit process, got $device", device.tv && !device.process64Bit)
            assertTrue(device.compact)
        }
        val file = File(instrumentation.targetContext.cacheDir, "episode.mp4")
        instrumentation.context.assets.open("episode.mp4").use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val source = EpisodeSources(file.toURI().toString(), "", emptyList(), emptyList(), PlaybackKind.PROGRESSIVE)
        val timer = PlaybackSleepTimer()
        val speed = mutableStateOf(1f)
        val sheet = mutableStateOf<String?>(null)
        val ended = mutableStateOf(false)
        val restart = mutableIntStateOf(0)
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
                            onPlaybackSpeed = { sheet.value = "speed" }, onPlaybackOptions = { sheet.value = "settings" }, onPlaybackSubtitles = {},
                            offline = true, sleepTimer = timer, seekIntervalSeconds = 5, controlsLocked = sheet.value != null,
                            touchLocked = ended.value,
                            showPlaybackStats = speed.value != 1f, modifier = Modifier.fillMaxSize()
                        )
                        if (ended.value) {
                            EpisodeEndOverlay(13, title = "Evening Tide", onReplay = {
                                ended.value = false
                                restart.intValue++
                            }, onNext = {})
                        } else if (sheet.value == null) {
                            PlayerHeader(12, "Sub", {}, {}, {}, { sheet.value = "episodes" }, {})
                        }
                    }
                    when (sheet.value) {
                        "speed" -> PlaybackSpeedSheet(speed.value, { speed.value = it; sheet.value = null }, { sheet.value = null })
                        "settings" -> PlayerPanel("Playback settings", onDismiss = { sheet.value = null }) {
                            PlaybackSettingsRows(PlayerTitlePreferences(speed = speed.value), "English", {},
                                { sheet.value = "speed" }, {}, {})
                            PanelSection("Downloads")
                            PlayerPanelRow("Episodes", "24 downloaded", icon = R.drawable.ic_player_episodes,
                                onClick = { sheet.value = "episodes" })
                            SleepTimerRow(timer)
                        }
                        "episodes" -> PlayerEpisodeSelector((1..24).toList(), 12, { sheet.value = null }) { sheet.value = null }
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
        val native = rule.runOnIdle {
            val root = rule.activity.findViewById<android.view.ViewGroup>(android.R.id.content)
            root.descendants.filterIsInstance<RemotePlayerView>().single().also {
                requireNotNull(it.player).pause()
                it.showController()
            }
        }
        awaitEvent { progress.get() >= 2_000 }
        rule.runOnIdle {
            assertEquals("Evening Tide", native.findViewById<TextView>(R.id.player_title).text.toString())
            assertEquals("EPISODE 12", native.findViewById<TextView>(R.id.player_episode).text.toString())
            assertTrue(native.findViewById<View>(R.id.player_actions).isShown)
        }
        screenshot("player-offline-controls.png")
        val beforeScrub = rule.runOnIdle { requireNotNull(native.player).currentPosition }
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
            assertFalse(native.findViewById<View>(R.id.player_metadata).isShown)
        }
        screenshot("player-scrubbing.png")
        scrub(MotionEvent.ACTION_CANCEL)
        rule.runOnIdle {
            assertEquals(beforeScrub, requireNotNull(native.player).currentPosition)
            assertTrue(native.findViewById<View>(R.id.player_metadata).isShown)
            native.findViewById<View>(R.id.playback_options).performClick()
        }
        rule.onNodeWithText("Playback speed").assertIsDisplayed()
        screenshot("player-offline-settings.png")
        rule.onNodeWithContentDescription("Close Playback settings").performClick()
        rule.onNodeWithContentDescription("Select episode 12").performClick()
        rule.onNodeWithText("Episode 12").assertIsSelected()
        screenshot("player-episodes.png")
        rule.onNodeWithContentDescription("Close Episodes").performClick()
        rule.runOnIdle { native.findViewById<View>(R.id.playback_speed).performClick() }
        rule.onNodeWithText("1x").assertIsSelected()
        screenshot("player-speed.png")
        rule.onNodeWithText("1.75x").performScrollTo().performClick()
        rule.runOnIdle {
            val player = requireNotNull(native.player)
            assertEquals(1.75f, player.playbackParameters.speed, 0.001f)
            assertFalse(player.playWhenReady)
            val before = player.currentPosition
            if (tvRun) {
                native.requestFocus()
                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    assertTrue(native.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_RIGHT)))
                }
            } else native.findViewById<View>(androidx.media3.ui.R.id.exo_ffwd).performClick()
            assertEquals(before + 5_000L, player.currentPosition)
        }
        screenshot("player-offline-stats.png")
        rule.runOnIdle {
            val player = requireNotNull(native.player)
            player.seekTo(player.duration - 1_200)
            player.play()
        }
        awaitEvent { ends.get() > 0 }
        assertEquals(1, starts.get())
        rule.onNodeWithText("Episode 13").assertIsDisplayed()
        screenshot("player-end.png")
        rule.onNodeWithText("Replay").performClick()
        awaitEvent { starts.get() == 2 }
        rule.runOnIdle {
            val player = requireNotNull(native.player)
            assertTrue(player.playWhenReady)
            assertTrue(player.currentPosition < 5_000L)
            assertEquals(1, ends.get())
        }
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "player-ui")
        File(folder, "offline-timing.txt").writeText("$device\nCompose to first frame: ${firstFrame.get()} ms\n")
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
        rule.onNodeWithText("Speed 12").performScrollTo().performClick().assertIsSelected()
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
        rule.onNodeWithText("Episode 320").assertIsDisplayed().assertIsSelected()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        rule.onNodeWithText("Episode 320").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Episode 321").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.runOnIdle { assertEquals(321, selected) }
    }

    @Test
    fun settingsHaveReadableValuesAndCloseFromTheHeader() {
        var closed = false
        rule.setContent {
            MaterialTheme(colorScheme = lightColorScheme()) {
                PlayerPanel("Playback settings", onDismiss = { closed = true }) {
                    PlaybackSettingsRows(PlayerTitlePreferences(), "English", {}, {}, {}, {}, quality = "720p", onQuality = {})
                    PlayerPanelRow("Sources", "AniLight", icon = R.drawable.ic_player_source, onClick = {})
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
                PlayerPanelRow("Auto", selected = true, onClick = { selected = true })
                PlayerPanelRow("720p", onClick = {})
            }
        }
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
