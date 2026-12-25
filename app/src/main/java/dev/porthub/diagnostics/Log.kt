package dev.porthub.diagnostics

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.asContextElement

/**
 * PortHub's log. Everything goes to Android's log as before, and to a small log of PortHub's own that reports can quote
 * from ([LogStore]), already cleaned by [ReportCleaner] when it's written. It stays on the device. Nothing here throws or
 * waits for the disk: if the log can't be written, PortHub carries on without it.
 */
object Log {
    private class Work(val key: String, val run: String)
    private val work = ThreadLocal<Work?>()

    @Volatile private var store: LogStore? = null
    private val writer = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(1_000), { r -> Thread(r, "log").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } },
        // A flood of messages loses some rather than holding up what writes them.
        ThreadPoolExecutor.DiscardPolicy(),
    )

    fun open(dir: File) {
        store = LogStore(dir)
        submit { it.prune() }
    }

    /** Marks everything logged inside as part of the job [key], on whichever thread it runs. */
    fun during(key: String): CoroutineContext = work.asContextElement(Work(key, "%06x".format(kotlin.random.Random.nextInt(1 shl 24))))

    fun d(tag: String, text: String, error: Throwable? = null) { android { android.util.Log.d(tag, text, error) } }
    fun i(tag: String, text: String, error: Throwable? = null) { android { android.util.Log.i(tag, text, error) }; keep("I", tag, text, error) }
    fun w(tag: String, text: String, error: Throwable? = null) { android { android.util.Log.w(tag, text, error) }; keep("W", tag, text, error) }
    fun e(tag: String, text: String, error: Throwable? = null) { android { android.util.Log.e(tag, text, error) }; keep("E", tag, text, error) }

    /** Android's log doesn't exist in unit tests. */
    private inline fun android(write: () -> Unit) { try { write() } catch (_: RuntimeException) {} }

    private fun keep(level: String, tag: String, text: String, error: Throwable?) {
        if (store == null) return
        val time = System.currentTimeMillis()
        val w = work.get()
        submit { s ->
            val all = text.take(MAX_TEXT) + (error?.let { "\n" + it.stackTraceToString().take(MAX_TRACE) } ?: "")
            s.add(LogEntry(time, level, tag, ReportCleaner.clean(all).trim(), w?.key, w?.run))
        }
    }

    private fun submit(write: (LogStore) -> Unit) {
        val s = store ?: return
        runCatching { writer.execute { runCatching { write(s) } } }
    }

    /** Waits up to [ms] for what's been logged so far to be written. For the moment before the process ends. */
    fun flush(ms: Long = 500) { runCatching { writer.submit {}.get(ms, TimeUnit.MILLISECONDS) } }

    /** The last lines for a report, at most [chars] long, from entries [wanted] takes. Empty when there are none. Reads files. */
    fun tail(lines: Int = 80, chars: Int = 24_000, wanted: (LogEntry) -> Boolean = { true }): String {
        // On the writer's thread, so what was logged just before is in it.
        val s = store ?: return ""
        val found = runCatching { writer.submit(java.util.concurrent.Callable { s.last(lines, wanted) }).get(3, TimeUnit.SECONDS) }.getOrNull().orEmpty()
        val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)
        val text = found.joinToString("\n") { e ->
            "${format.format(Date(e.time))} ${e.level} ${e.from}${e.work?.let { " ($it ${e.run})" } ?: ""}: ${e.text}"
        }
        // Names learned since (a sign-in later on) are taken out too.
        return ReportCleaner.clean(if (text.length > chars) text.takeLast(chars).substringAfter('\n') else text)
    }

    private const val MAX_TEXT = 4_000
    private const val MAX_TRACE = 6_000
}
