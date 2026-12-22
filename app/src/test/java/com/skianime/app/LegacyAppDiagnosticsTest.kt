package com.skianime.app

import android.app.Application
import android.content.Context
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25, 28], application = Application::class)
class LegacyAppDiagnosticsTest {
    private lateinit var context: Context
    private lateinit var report: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        report = File(context.filesDir, "last-crash.txt")
        if (report.exists()) assertTrue(report.delete())
        context.getSharedPreferences("skianime_diagnostics", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun missingReportCanBeReadAndDismissedWithoutSystemExitApis() {
        val diagnostics = AppDiagnostics(context)

        assertNull(diagnostics.readReport())
        diagnostics.clearReport()
        assertNull(AppDiagnostics(context).readReport())
    }

    @Test
    fun savedExceptionReportCanBeReadAndDismissedOnOlderAndroid() {
        report.writeText("Saved exception report")
        val diagnostics = AppDiagnostics(context)

        assertEquals("Saved exception report", diagnostics.readReport())
        diagnostics.clearReport()
        assertFalse(report.exists())
        assertNull(AppDiagnostics(context).readReport())
    }
}
