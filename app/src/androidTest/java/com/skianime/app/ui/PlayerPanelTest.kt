package com.skianime.app.ui

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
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
                PlayerPanelRow("Auto", selected = true, onClick = { selected = true })
                PlayerPanelRow("720p", onClick = {})
            }
        }
        rule.onNodeWithContentDescription("Close Video quality")
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressDPadDown()
        device.pressDPadCenter()
        rule.runOnIdle { assertTrue(selected) }
    }

    private fun screenshot(name: String) {
        rule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "player-ui")
        check(folder.isDirectory || folder.mkdirs())
        assertTrue(UiDevice.getInstance(instrumentation).takeScreenshot(File(folder, name)))
    }
}
