package com.skianime.app.ui

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.skianime.app.data.ThemeMode
import com.skianime.app.ui.theme.SkianimeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun narrowBottomDockKeepsAllFiveDestinationsReachable() {
        val route = mutableStateOf("home")
        val visited = mutableListOf<String>()
        rule.setContent {
            SkianimeTheme(themeMode = ThemeMode.DARK) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.width(320.dp)) {
                        AppNavigation(route.value, rail = false, onNavigate = {
                            route.value = it
                            visited += it
                        })
                    }
                }
            }
        }
        listOf("Home", "Catalogue", "Calendar", "Search", "Settings").forEach { label ->
            rule.onNodeWithText(label).assertIsDisplayed().performClick().assertIsSelected()
        }
        assertEquals(listOf("home", "catalog", "calendar", "search", "settings"), visited)
        screenshot("navigation-dock-dark.png")
    }

    @Test
    fun releaseYearPickerOffersUpcomingAndOlderShowsAndCanReset() {
        val selected = mutableStateOf<Int?>(null)
        rule.setContent { SearchYearFilter(selected.value) { selected.value = it } }
        rule.onNodeWithText("Any year").performClick()
        val upcoming = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 1
        rule.onNodeWithText(upcoming.toString()).assertIsDisplayed()
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("1998"))
        rule.onNodeWithText("1998").performClick()
        rule.runOnIdle { assertEquals(1998, selected.value) }
        rule.onNodeWithText("1998").performClick()
        rule.onNodeWithText("Any year").performClick()
        rule.runOnIdle { assertEquals(null, selected.value) }
    }

    @Test
    fun compactRailSupportsDpadSelection() {
        rule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        rule.waitForIdle()
        val route = mutableStateOf("home")
        rule.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            SkianimeTheme(themeMode = ThemeMode.DARK) {
                Box(Modifier.height(320.dp)) {
                    AppNavigation(route.value, rail = true, onNavigate = { route.value = it })
                }
            }
        }
        rule.onNodeWithText("Settings").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        rule.waitForIdle()
        rule.onNodeWithText("Settings").assertIsFocused()
        rule.onNodeWithText("Settings").performKeyInput { pressKey(Key.DirectionUp) }
        rule.onNodeWithText("Search").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        rule.onNodeWithText("Search").assertIsSelected()
        assertEquals("search", route.value)
        screenshot("navigation-rail-dark.png")
    }

    @Test
    fun lightDockKeepsTheSelectedTabDistinct() {
        rule.setContent {
            SkianimeTheme(themeMode = ThemeMode.LIGHT) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    AppNavigation("catalog", rail = false, onNavigate = {})
                }
            }
        }
        rule.onNodeWithText("Catalogue").assertIsSelected().assertIsDisplayed()
        screenshot("navigation-dock-light.png")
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
