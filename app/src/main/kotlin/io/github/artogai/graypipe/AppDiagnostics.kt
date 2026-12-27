package io.github.artogai.graypipe

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import io.github.artogai.graypipe.core.DiagnosticLog
import io.github.artogai.graypipe.core.Diagnostics
import io.github.artogai.graypipe.core.LogLevel
import java.io.OutputStream
import java.util.concurrent.Executors

/**
 * Mirrors diagnostics to logcat and private daily files, so problems noticed days later
 * can still be read. The files survive logcat rotation. Settings exports them.
 */
internal object AppDiagnostics {
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "diagnostics").apply { isDaemon = true } }
    private lateinit var log: DiagnosticLog

    fun install(context: Context) {
        log = DiagnosticLog(context.noBackupFilesDir.resolve("logs"), clock = System::currentTimeMillis)
        Diagnostics.sink = Diagnostics.Sink { level, area, message, error ->
            val tag = "GrayPipe" + area.replaceFirstChar(Char::uppercase)
            when (level) {
                LogLevel.INFO -> Log.i(tag, message, error)
                LogLevel.WARN -> Log.w(tag, message, error)
                LogLevel.ERROR -> Log.e(tag, message, error)
            }
            writer.execute { runCatching { log.write(level, area, message, error) } }
        }
        // Write the crash synchronously. The process ends right after the default handler.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { log.write(LogLevel.ERROR, "crash", "Uncaught on ${thread.name}", error) }
            previous?.uncaughtException(thread, error)
        }
        // Separates processes: playback session numbers start over in each one.
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        Diagnostics.info("app", "start version=$version android=${Build.VERSION.SDK_INT}")
        writer.execute { recordExitReasons(context) }
    }

    /** Copy the kept logs after every line written so far. Blocks, so call it from a background thread. */
    fun export(out: OutputStream) {
        writer.submit { log.export(out) }.get()
    }

    // Android 11+ keeps why earlier processes ended: crash, ANR, low memory, user or system stop.
    private fun recordExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val prefs = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
        val seen = prefs.getLong("exit", 0)
        val exits = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(null, 0, 5)
            .filter { it.timestamp > seen }
            .sortedBy { it.timestamp }
        for (exit in exits) {
            val level = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR -> LogLevel.ERROR
                ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> LogLevel.WARN
                else -> LogLevel.INFO
            }
            log.write(level, "exit", "previous process ended reason=${reasonName(exit.reason)} " +
                "importance=${exit.importance} pssKb=${exit.pss} at=${java.time.Instant.ofEpochMilli(exit.timestamp)}" +
                (exit.description?.let { " description=$it" } ?: ""))
        }
        exits.lastOrNull()?.let { prefs.edit().putLong("exit", it.timestamp).apply() }
    }

    private fun reasonName(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        else -> "UNKNOWN($reason)"
    }
}
