package com.skianime.app

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class AppDiagnosticsTest {
    private lateinit var context: Context
    private lateinit var manager: ActivityManager
    private lateinit var exit: ApplicationExitInfo
    private lateinit var report: File

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("skianime_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
        report = File(app.filesDir, "last-crash.txt")
        if (report.exists()) assertTrue(report.delete())
        manager = mock(ActivityManager::class.java)
        exit = mock(ApplicationExitInfo::class.java)
        context = mock(Context::class.java)
        `when`(context.filesDir).thenReturn(app.filesDir)
        `when`(context.packageName).thenReturn("com.skianime.app")
        `when`(context.getSharedPreferences("skianime_diagnostics", Context.MODE_PRIVATE))
            .thenReturn(app.getSharedPreferences("skianime_diagnostics", Context.MODE_PRIVATE))
        `when`(context.getSystemService(ActivityManager::class.java)).thenReturn(manager)
        `when`(manager.getHistoricalProcessExitReasons("com.skianime.app", 0, 1)).thenReturn(listOf(exit))
        `when`(exit.timestamp).thenReturn(1_700_000_000_000L)
        `when`(exit.reason).thenReturn(ApplicationExitInfo.REASON_CRASH)
        `when`(exit.importance).thenReturn(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
    }

    @Test
    fun cachedProcessReclamationDoesNotShowACrashReport() {
        `when`(exit.reason).thenReturn(ApplicationExitInfo.REASON_LOW_MEMORY)
        `when`(exit.importance).thenReturn(ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
        assertNull(AppDiagnostics(context).readReport())
        assertNull(systemExitMessage(ApplicationExitInfo.REASON_LOW_MEMORY, 1_000))
    }

    @Test
    fun foregroundMemoryFailureAndCrashesRemainReportable() {
        assertEquals("Android stopped the app because memory was low",
            systemExitMessage(ApplicationExitInfo.REASON_LOW_MEMORY, 100))
        for (reason in listOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR)) {
            assertTrue(systemExitMessage(reason, 400).orEmpty().isNotEmpty())
        }
        assertNull(systemExitMessage(ApplicationExitInfo.REASON_USER_REQUESTED, 100))
    }

    @Test
    fun dismissedSystemExitStaysDismissedAcrossRecreation() {
        val diagnostics = AppDiagnostics(context)
        assertTrue(diagnostics.readReport().orEmpty().contains("The app crashed"))
        diagnostics.clearReport()
        assertNull(AppDiagnostics(context).readReport())
        `when`(exit.timestamp).thenReturn(1_700_000_000_001L)
        assertTrue(AppDiagnostics(context).readReport().orEmpty().contains("The app crashed"))
    }

    @Test
    fun savedExceptionReportWinsAndDismissalClearsBothSources() {
        report.writeText("Saved exception report")
        val diagnostics = AppDiagnostics(context)
        assertEquals("Saved exception report", diagnostics.readReport())
        diagnostics.clearReport()
        assertFalse(report.exists())
        assertNull(AppDiagnostics(context).readReport())
    }
}
