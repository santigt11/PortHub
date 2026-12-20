package dev.porthub.ports

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.Date
import java.util.Locale

/**
 * Lightweight performance log for setup/conversion stages: elapsed time, bytes/notes, battery temperature and
 * Android's thermal status. Written to files/logs/perf.log (app-private) and Logcat tag PortHubPerf; included in
 * exported reports. Best-effort: logging must never fail a setup.
 */
object PerfLog {
    private const val TAG = "PortHubPerf"
    private const val MAX_LOG_BYTES = 512L shl 10

    private fun file(context: Context) = File(context.filesDir, "logs/perf.log")

    private fun batteryC(context: Context): String = runCatching {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val tenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        if (tenths in 50..950) String.format(Locale.US, "%.1f", tenths / 10.0) else "?"
    }.getOrDefault("?")

    private fun thermal(context: Context): String = runCatching {
        if (Build.VERSION.SDK_INT < 29) "?" else (context.getSystemService(PowerManager::class.java)?.currentThermalStatus?.toString() ?: "?")
    }.getOrDefault("?")

    @Synchronized
    fun record(context: Context, scope: String, phase: String, elapsedMs: Long, note: String = "") {
        val line = buildString {
            append(java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date()))
            append(" scope=").append(scope.replace(' ', '_'))
            append(" phase=").append(phase)
            append(" ms=").append(elapsedMs)
            append(" batteryC=").append(batteryC(context))
            append(" thermal=").append(thermal(context))
            if (note.isNotEmpty()) append(' ').append(note.replace('\n', ' '))
        }
        runCatching { Log.i(TAG, line) }
        runCatching {
            val f = file(context)
            f.parentFile?.mkdirs()
            if (f.length() > MAX_LOG_BYTES) f.delete()
            f.appendText(line + "\n")
        }
    }

    fun start(): Long = SystemClock.elapsedRealtime()

    fun since(start: Long): Long = SystemClock.elapsedRealtime() - start

    /** Recent log lines for [recipeId] (or all recent lines when it is null), for exported reports. */
    fun report(context: Context, recipeId: String? = null): String = runCatching {
        val lines = file(context).takeIf { it.isFile }?.readLines()?.takeLast(400) ?: return ""
        val chosen = if (recipeId == null) lines else lines.filter { it.contains(recipeId) }
        chosen.takeLast(120).joinToString("\n")
    }.getOrDefault("")
}
