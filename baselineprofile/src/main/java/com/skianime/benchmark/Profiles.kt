package com.skianime.benchmark

import android.content.ComponentName
import android.content.Intent
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val APP = "com.skianime.app"

private fun MacrobenchmarkScope.launch() {
    device.executeShellCommand("pm grant $APP android.permission.POST_NOTIFICATIONS")
    startActivityAndWait(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setComponent(ComponentName(APP, "$APP.MainActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    assertTrue("App navigation did not become ready", device.wait(Until.hasObject(By.text("Settings")), 10_000))
}

private fun MacrobenchmarkScope.settings() {
    device.findObject(By.text("Settings")).click()
    assertTrue("Settings did not open", device.wait(Until.hasObject(By.text("Appearance")), 10_000))
    device.waitForIdle()
}

private fun MacrobenchmarkScope.scroll() {
    val content = requireNotNull(device.findObject(
        By.pkg(APP).scrollable(true).hasDescendant(By.text("Appearance"))
    )) { "Settings scroll container is missing" }
    val bounds = content.visibleBounds
    content.setGestureMargin(minOf(bounds.width(), bounds.height()) / 8)
    repeat(2) { content.scroll(Direction.DOWN, 1f) }
    assertTrue("Settings content did not scroll down",
        device.wait(Until.gone(By.text("Appearance")), 5_000))
    repeat(2) { content.scroll(Direction.UP, 1f) }
    assertTrue("Settings content did not return to the top",
        device.wait(Until.hasObject(By.text("Appearance")), 5_000))
    device.waitForIdle()
}

@RunWith(AndroidJUnit4::class)
class ProfileGenerator {
    @get:Rule val rule = BaselineProfileRule()

    @Test fun generate() = rule.collect(packageName = APP, includeInStartupProfile = true,
        maxIterations = 8, stableIterations = 2) {
        pressHome()
        launch()
        settings()
        scroll()
    }
}

@RunWith(AndroidJUnit4::class)
class PerformanceChecks {
    @get:Rule val rule = MacrobenchmarkRule()

    @Test fun coldStartupWithoutProfile() = startup(CompilationMode.None())
    @Test fun coldStartupWithProfile() = startup(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun startup(compilation: CompilationMode) = rule.measureRepeated(
        packageName = APP, metrics = listOf(StartupTimingMetric()), compilationMode = compilation,
        startupMode = StartupMode.COLD, iterations = 5, setupBlock = { pressHome() }
    ) { launch() }

    @Test fun settingsScroll() = rule.measureRepeated(
        packageName = APP, metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Require), iterations = 5,
        setupBlock = { pressHome(); launch(); settings() }
    ) { scroll() }
}
