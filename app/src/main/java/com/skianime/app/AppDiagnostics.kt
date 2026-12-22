package com.skianime.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import java.io.File
import kotlin.system.exitProcess

class AppDiagnostics(private val context: Context) {
    private val report = File(context.filesDir, "last-crash.txt")
    private val events = ArrayDeque<String>()
    private val prefs = context.getSharedPreferences("skianime_diagnostics", Context.MODE_PRIVATE)

    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                report.printWriter().use { writer ->
                    writer.println(deviceInfo())
                    writer.println("Thread: ${thread.name}")
                    synchronized(this) {
                        events.forEach(writer::println)
                    }
                    var cause: Throwable? = error
                    repeat(8) {
                        val current = cause ?: return@repeat
                        writer.println("${current.javaClass.name}: ${clean(current.message.orEmpty())}")
                        current.stackTrace.take(24).forEach { writer.println("  at $it") }
                        cause = current.cause?.takeUnless { it === current }
                    }
                }
            } finally {
                if (previous != null) previous.uncaughtException(thread, error)
                else {
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                }
            }
        }
        record("App started")
    }

    @Synchronized
    fun record(event: String) {
        if (events.size >= 16) events.removeFirst()
        events.addLast("${System.currentTimeMillis()}: ${clean(event).take(200)}")
    }

    fun readReport(): String? {
        if (report.exists()) return report.readText()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val exit = lastSystemExit() ?: return null
        if (exit.timestamp <= prefs.getLong(KEY_DISMISSED_EXIT, 0L)) return null
        val reason = systemExitMessage(exit.reason, exit.importance) ?: return null
        return "${deviceInfo()}\n$reason\n${clean(exit.description.orEmpty())}"
    }

    fun clearReport() {
        if (report.exists() && !report.delete()) throw java.io.IOException("Could not clear the crash report")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lastSystemExit()?.let { prefs.edit().putLong(KEY_DISMISSED_EXIT, it.timestamp).apply() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun lastSystemExit(): ApplicationExitInfo? {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        return manager.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()
    }

    private fun deviceInfo(): String =
        "skianime ${BuildConfig.VERSION_NAME}\n${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
            "64-bit process: ${Process.is64Bit()}\nMax heap: ${Runtime.getRuntime().maxMemory() / (1024 * 1024)} MB"

    private fun clean(text: String): String = text.replace(URL, "<url>")

    private companion object {
        const val KEY_DISMISSED_EXIT = "dismissed_system_exit"
        val URL = Regex("https?://\\S+")
    }
}

internal fun systemExitMessage(reason: Int, importance: Int): String? = when (reason) {
    ApplicationExitInfo.REASON_LOW_MEMORY -> {
        // Android routinely reclaims cached processes. That is not a playback failure or crash.
        if (importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED) null
        else "Android stopped the app because memory was low"
    }
    ApplicationExitInfo.REASON_CRASH -> "The app crashed"
    ApplicationExitInfo.REASON_CRASH_NATIVE -> "A native component crashed"
    ApplicationExitInfo.REASON_ANR -> "The app stopped responding"
    else -> null
}
