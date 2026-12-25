package dev.porthub.diagnostics

import dev.porthub.ports.PortJson
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.TimeUnit

/** One line of PortHub's log. The names are short because each line is written out as JSON. */
@Serializable
data class LogEntry(
    val time: Long,
    /** I, W or E. */
    val level: String,
    /** The part of PortHub that wrote it. */
    val from: String,
    val text: String,
    /** What it was doing, as a job key ("setup:etg-unity"). */
    val work: String? = null,
    /** The same for everything one run of that work wrote, so two tries can be told apart. */
    val run: String? = null,
)

/**
 * The files behind [Log]: a few small ones in PortHub's private storage, the oldest deleted first. Used from one thread at
 * a time.
 */
class LogStore(
    private val dir: File, private val now: () -> Long = System::currentTimeMillis,
    private val budget: Long = BUDGET, private val fileSize: Long = budget / 5,
) {
    private var current: File? = null

    /** Named by when they were begun, so their names sort by age. */
    private fun files() = dir.listFiles().orEmpty().filter { it.name.endsWith(EXT) }.sortedBy { started(it) }
    private fun started(f: File) = f.name.removeSuffix(EXT).toLongOrNull() ?: 0

    fun add(e: LogEntry) {
        val line = (PortJson.encodeToString(LogEntry.serializer(), e) + "\n").toByteArray()
        var f = current ?: files().lastOrNull()
        // A new file each day too, so that whole days can go once they're too old.
        if (f == null || !f.isFile || f.length() + line.size > fileSize || now() - started(f) !in 0..DAY) {
            dir.mkdirs()
            f = File(dir, "${maxOf(now(), (f?.let(::started) ?: 0) + 1)}$EXT")
            prune(fileSize)
        }
        java.io.FileOutputStream(f, true).use { it.write(line) }
        current = f
    }

    /** Deletes what's too old, and the oldest beyond the budget, leaving [room] free in it. */
    fun prune(room: Long = 0) {
        var left = budget - room
        for (f in files().asReversed()) {
            left -= f.length()
            if (left < 0 || now() - f.lastModified() > KEEP) f.delete()
        }
    }

    /** The last [max] entries that [wanted] takes, oldest first. A line that was cut off is skipped. */
    fun last(max: Int, wanted: (LogEntry) -> Boolean = { true }): List<LogEntry> {
        val out = ArrayDeque<LogEntry>()
        for (f in files().asReversed()) {
            for (line in runCatching { f.readLines() }.getOrDefault(emptyList()).asReversed()) {
                val e = runCatching { PortJson.decodeFromString(LogEntry.serializer(), line) }.getOrNull() ?: continue
                if (!wanted(e)) continue
                out.addFirst(e)
                if (out.size == max) return out
            }
        }
        return out
    }

    companion object {
        private const val EXT = ".jsonl"
        const val BUDGET = 5L shl 20
        private val DAY = TimeUnit.DAYS.toMillis(1)
        private val KEEP = TimeUnit.DAYS.toMillis(7)
    }
}
