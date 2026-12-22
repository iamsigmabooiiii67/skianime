package com.skianime.app.ui

import android.content.pm.ActivityInfo
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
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
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.skianime.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PlayerPanelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun landscape() {
        rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        rule.waitForIdle()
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
                    PlayerPanelRow("Subtitles", "English", onClick = {})
                    PlayerPanelRow("Video quality", "720p", onClick = {})
                    PlayerPanelRow("Playback speed", "1x", onClick = {})
                    PlayerPanelRow("Sources", "AniLight", onClick = {})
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
