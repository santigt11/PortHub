package dev.porthub

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import dev.porthub.diagnostics.ReportCleaner
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Why PortHub closed last time, for testers to copy and send: a Java crash's stack trace (recorded
 * by an uncaught-exception handler), or Android's own record of the previous exit (native crash,
 * "not responding", killed for memory), which covers what the handler can't see.
 */
object CrashReports {
    private const val FILE = "last-crash.txt"
    /** A report not yet copied or dismissed: shown at every launch until the player acts on it. */
    private const val PENDING = "pending-report.txt"
    /** The most recent report, kept for Settings. */
    private const val LAST = "last-report.txt"
    private const val PREFS = "crash_reports"
    private const val KEY_SEEN_EXIT = "seen_exit_timestamp"

    private const val KEY_EARLY = "early_crashes"
    /** A crash this soon after opening counts towards [stuck]. */
    private const val EARLY_MS = 15_000L
    private val openedAt = android.os.SystemClock.elapsedRealtime()

    /** The first line of a run: which PortHub and which Android wrote what follows. */
    fun logStart(context: Context) = dev.porthub.diagnostics.Log.i("PortHub", "opened: " + header(context).trim())

    /** PortHub crashed at least twice in a row just after it opened, so it shouldn't start its usual work before the player says so. */
    fun stuck(context: Context): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_EARLY, 0) >= 2

    /** Call once the usual work has been running for a while. */
    suspend fun settled(context: Context) {
        kotlinx.coroutines.delay(EARLY_MS)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_EARLY).apply()
    }

    /** Records an uncaught exception before the default handler ends the process. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (isRepeatedSteamDisconnect(error)) {
                dev.porthub.diagnostics.Log.w("CrashReports", "ignored JavaSteam's repeated disconnect event", error)
                return@setDefaultUncaughtExceptionHandler
            }
            runCatching {
                File(app.filesDir, FILE).writeText(
                    ReportCleaner.clean(header(app) + "Crash on thread \"${thread.name}\" at ${now()}\n\n" + error.stackTraceToString().take(12_000))
                )
            }
            runCatching {
                if (android.os.SystemClock.elapsedRealtime() - openedAt < EARLY_MS) app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let {
                    it.edit().putInt(KEY_EARLY, it.getInt(KEY_EARLY, 0) + 1).commit()
                }
            }
            dev.porthub.diagnostics.Log.flush()
            previous?.uncaughtException(thread, error)
        }
    }

    /**
     * JavaSteam 1.8's CMClient handles a connection's disconnect event by unhooking from the connection and setting
     * it to null. When the event fires a second time for the same connection, that handler hits the null and throws on
     * a coroutine thread, which ends the process. The first call already did all of the handler's work, so the
     * second one is safe to drop.
     */
    internal fun isRepeatedSteamDisconnect(error: Throwable): Boolean =
        error is NullPointerException &&
            error.stackTrace.firstOrNull()?.let { it.className == "in.dragonbra.javasteam.steam.CMClient\$1" && it.methodName == "handleEvent" } == true

    /**
     * The report waiting to be shown, or null. A new crash or exit record becomes the pending report
     * (and the last one); it stays pending until [dismiss], so a screen rebuild or restart can't lose it.
     */
    fun pending(context: Context): String? {
        collect(context)?.let { (closedAt, text) ->
            // What PortHub was doing before it closed; this run's own lines aren't part of it.
            val log = dev.porthub.diagnostics.Log.tail { it.time <= closedAt + 1_000 }
            val report = ReportCleaner.clean(text.trimEnd()) + if (log.isEmpty()) "" else dev.porthub.diagnostics.CrashText.LOG + log
            runCatching {
                File(context.filesDir, PENDING).writeText(report)
                File(context.filesDir, LAST).writeText(report)
            }
        }
        return File(context.filesDir, PENDING).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }
    }

    /** The player copied or dismissed the report: stop showing it (it stays as the last report). */
    fun dismiss(context: Context) {
        File(context.filesDir, PENDING).delete()
    }

    /** The most recent report, for copying from Settings; null if PortHub never closed unexpectedly. */
    fun last(context: Context): String? =
        File(context.filesDir, LAST).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() }

    /** When PortHub closed and why: a crash recorded by the handler, or a new exit record from Android; each is read only once. */
    private fun collect(context: Context): Pair<Long, String>? {
        val file = File(context.filesDir, FILE)
        if (file.exists()) {
            val text = runCatching { file.readText() }.getOrNull()
            val at = file.lastModified()
            file.delete()
            markExitSeen(context)
            if (!text.isNullOrBlank()) return at to text
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val exit = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1) }.getOrNull()
            ?.firstOrNull() ?: return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (exit.timestamp <= prefs.getLong(KEY_SEEN_EXIT, 0)) return null
        prefs.edit().putLong(KEY_SEEN_EXIT, exit.timestamp).apply()
        // Android closes background apps to free memory all the time (say, while a big game runs). That only
        // matters when PortHub was on screen or working in its foreground service (a download, a setup).
        if (exit.reason == ApplicationExitInfo.REASON_LOW_MEMORY &&
            exit.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) return null
        val reason = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH -> "crashed (Java)"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "crashed in native code"
            ApplicationExitInfo.REASON_ANR -> "stopped responding (ANR)"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "was closed by Android to free memory"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "was closed by Android for using too many resources"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
            else -> return null // a normal exit, a user swipe, an update: nothing to report
        }
        val trace = if (exit.reason == ApplicationExitInfo.REASON_ANR || exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
            runCatching { exit.traceInputStream?.use { it.readBytes() } }.getOrNull()?.let { bytes ->
                if (exit.reason == ApplicationExitInfo.REASON_ANR) String(bytes, Charsets.UTF_8).let { dev.porthub.diagnostics.NativeCrash.mainThread(it) ?: it.take(8_000) }
                else dev.porthub.diagnostics.NativeCrash.fromTombstone(bytes)?.text()
            }.orEmpty()
        } else ""
        val pss = if (exit.pss > 0) "Memory (PSS): ${exit.pss / 1024} MB\n" else ""
        return exit.timestamp to header(context) + "PortHub $reason at ${format(exit.timestamp)}.\n" +
            "Android says: ${exit.description ?: "no details"}\n" + pss + (if (trace.isNotBlank()) "\n$trace" else "")
    }

    private fun markExitSeen(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val latest = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1) }.getOrNull()?.firstOrNull() ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_SEEN_EXIT, latest.timestamp).apply()
    }

    private fun header(context: Context): String {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return "PortHub $version on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n"
    }

    private fun now() = format(System.currentTimeMillis())
    private fun format(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(ms))
}
