package dev.porthub.diagnostics

/**
 * A crash in native code: what went wrong, on which thread, and the calls that led there. Android's own file about it
 * (a "tombstone") also holds the app's memory, open files and log, so only the fields named here are ever read from it.
 */
data class NativeCrash(val signal: String, val message: String?, val thread: String?, val pid: Int?, val frames: List<String>) {
    /** Laid out like Android's own, so that ndk-stack and tools/symbolize.py can read it. */
    fun text() = listOfNotNull(
        "Signal: $signal".takeIf { signal.isNotEmpty() }, message?.let { "Message: $it" }, thread?.let { "Thread: $it" },
        if (frames.isEmpty()) "No calls were recorded" else "Calls:\n" + frames.joinToString("\n") { "  $it" },
    ).joinToString("\n")

    companion object {
        private const val MOST_FRAMES = 64
        private const val MOST_MESSAGE = 1_000

        /** From Android 12 on, the file is a protocol buffer (tombstone.proto in Android's sources). Null: it isn't one. */
        fun fromTombstone(bytes: ByteArray): NativeCrash? = try {
            var pid: Int? = null
            var tid = 0L
            var signal = ""
            var abort: String? = null
            val causes = ArrayList<String>()
            val threads = HashMap<Long, Fields>()
            Fields(bytes).each { field, number, part ->
                when (field) {
                    5 -> pid = number.toInt()
                    6 -> tid = number
                    10 -> part?.let { signal = signal(it) }
                    14 -> abort = part?.string()
                    15 -> part?.each { f, _, p -> if (f == 1 && p != null) causes += p.string() }
                    16 -> part?.let { entry ->
                        var key = 0L
                        var value: Fields? = null
                        entry.each { f, n, p -> if (f == 1) key = n else if (f == 2) value = p }
                        value?.let { threads[key] = it }
                    }
                }
            }
            var name: String? = null
            val frames = ArrayList<String>()
            threads[tid]?.each { f, _, p ->
                if (f == 2) name = p?.string() else if (f == 4 && p != null && frames.size < MOST_FRAMES) frames += frame(frames.size, p)
            }
            if (signal.isEmpty() && frames.isEmpty()) null
            else NativeCrash(signal, (listOfNotNull(abort) + causes).joinToString("; ").take(MOST_MESSAGE).ifBlank { null }, name, pid, frames)
        } catch (e: RuntimeException) { null }

        private fun signal(s: Fields): String {
            var name = ""; var number = 0L; var code = ""; var hasAddress = false; var address = 0L
            s.each { f, n, p ->
                when (f) { 1 -> number = n; 2 -> name = p?.string().orEmpty(); 4 -> code = p?.string().orEmpty(); 8 -> hasAddress = n != 0L; 9 -> address = n }
            }
            return "$number ($name), code $code" + if (hasAddress) ", address 0x" + java.lang.Long.toHexString(address) else ""
        }

        private fun frame(index: Int, s: Fields): String {
            var pc = 0L; var function = ""; var offset = 0L; var file = ""; var build = ""
            s.each { f, n, p ->
                when (f) { 1 -> pc = n; 4 -> function = p?.string().orEmpty(); 5 -> offset = n; 6 -> file = p?.string().orEmpty(); 8 -> build = p?.string().orEmpty() }
            }
            return "#%02d pc %016x  %s".format(java.util.Locale.ROOT, index, pc, file.ifEmpty { "<unknown>" }) +
                (if (function.isEmpty()) "" else " ($function+$offset)") + if (build.isEmpty()) "" else " (BuildId: $build)"
        }

        private val SIGNAL = Regex("""signal (\d+) \((\w+)\), code (.+)""")
        private val PROCESS = Regex("""pid: (\d+), tid: \d+, name: (.*?)\s+>>>""")
        private val FRAME = Regex("""#\d\d pc [0-9a-f]+ .*""")

        /** The last crash in Android's log (logcat -b crash), which is all there is before Android 12. */
        fun fromLog(log: String): NativeCrash? {
            val lines = log.lines().map { it.substringAfter("): ", "") }
            val from = lines.indexOfLast { it.startsWith("*** *** ***") }
            if (from < 0) return null
            val crash = lines.drop(from)
            val process = crash.firstNotNullOfOrNull { PROCESS.find(it) }
            val signal = crash.firstNotNullOfOrNull { SIGNAL.find(it) } ?: return null
            return NativeCrash(
                "${signal.groupValues[1]} (${signal.groupValues[2]}), code ${signal.groupValues[3].trim()}",
                crash.firstOrNull { it.startsWith("Abort message:") }?.substringAfter(':')?.trim()?.trim('\'')?.take(MOST_MESSAGE),
                process?.groupValues?.get(2), process?.groupValues?.get(1)?.toIntOrNull(),
                crash.mapNotNull { FRAME.find(it.trim())?.value }.take(MOST_FRAMES),
            )
        }

        /** What the game's main thread was doing when it stopped responding, from Android's file about that. */
        fun mainThread(trace: String): String? {
            val from = Regex("""(?m)^"main" """).find(trace)?.range?.first ?: return null
            return trace.substring(from).substringBefore("\n\n").lines().filterNot { it.startsWith("  | ") }.joinToString("\n").take(6_000)
        }
    }

    /** One message of a protocol buffer: its fields as they come. Throws when it's cut off or no such thing. */
    private class Fields(private val b: ByteArray, private val from: Int = 0, private val to: Int = b.size) {
        fun string() = String(b, from, to - from, Charsets.UTF_8)

        /** Calls [found] with a field's number and its value: a number, or the part it covers. */
        fun each(found: (Int, Long, Fields?) -> Unit) {
            var at = from
            fun number(): Long {
                var v = 0L
                for (shift in 0..63 step 7) {
                    require(at < to)
                    val x = b[at++].toInt()
                    v = v or ((x and 0x7f).toLong() shl shift)
                    if (x >= 0) return v
                }
                throw IllegalArgumentException("Not a number")
            }
            while (at < to) {
                val key = number()
                val field = (key ushr 3).toInt()
                require(field > 0)
                when ((key and 7).toInt()) {
                    0 -> found(field, number(), null)
                    1 -> { at += 8; require(at <= to) }
                    5 -> { at += 4; require(at <= to) }
                    2 -> {
                        val size = number()
                        require(size in 0..(to - at).toLong())
                        val part = Fields(b, at, at + size.toInt())
                        at += size.toInt()
                        found(field, 0, part)
                    }
                    else -> throw IllegalArgumentException("Not a field")
                }
            }
        }
    }
}
