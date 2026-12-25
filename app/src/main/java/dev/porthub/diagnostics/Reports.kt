package dev.porthub.diagnostics

import dev.porthub.ports.PortJson
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

/** One part of a report the player looks through. [required] parts can't be left out: without them the rest says nothing. */
data class ReportPart(val id: String, val title: String, val text: String, val required: Boolean = false)

/**
 * A report before the player has gone through it. [about]: the game, or PortHub itself.
 * [play]: it says how a game runs, instead of what went wrong. Those never become GitHub issues.
 */
data class ReportDraft(
    val about: String, val parts: List<ReportPart>, val made: Long = System.currentTimeMillis(), val play: Boolean = false,
    /** For sending it to the gateway, which takes no text like [text]. */
    val facts: SendFacts? = null,
) {
    /** Exactly what leaves PortHub: [words] from the player, then the parts that aren't in [without]. Nothing is added after this. */
    fun text(words: String, without: Set<String>): String = ReportCleaner.clean(
        (listOfNotNull(words.trim().take(MAX_WORDS).ifEmpty { null }?.let { (if (play) "Note" else "What happened") + ":\n$it" }) + kept(without).map { "${it.title}:\n${it.text.trim()}" }).joinToString("\n\n")
    )

    fun kept(without: Set<String>) = parts.filter { it.text.isNotBlank() && (it.required || it.id !in without) }

    companion object { const val MAX_WORDS = 4_000 }
}

/** A report the player has gone through. [text] is what they saw, and never changes afterwards. */
@Serializable
data class KeptReport(
    /** Sent along, so a report that arrives twice counts once. */
    val id: String, val about: String, val made: Long, val text: String,
    /** The player said it may be sent. Without this it only stays on the device. */
    val approved: Boolean = false, val sent: Boolean = false, val tries: Int = 0, val nextTry: Long = 0, val problem: String? = null,
    /** See [ReportDraft.play]. */
    val play: Boolean = false,
    /** Exactly what is sent, a [SentReport]: the player saw it before they agreed. */
    val payload: String? = null, val sentAt: Long = 0,
    /** It was sent, or a try ended without an answer, so the server may have it. */
    val maybeThere: Boolean = false,
) {
    /** Waiting to be sent. */
    val waits get() = approved && !sent && payload != null
    /** The id the server knows it by. */
    val payloadId get() = payload?.let { runCatching { PortJson.decodeFromString(SentReport.serializer(), it).id }.getOrNull() }
}

/** Sends one report. See [Gateway]: normal builds have none, so nothing is ever sent. */
fun interface ReportSender {
    sealed interface Answer {
        data object Taken : Answer
        /** [afterMs]: how long the server asked to wait, if it said. */
        data class Later(val afterMs: Long? = null) : Answer
        data class Refused(val why: String) : Answer
    }
    suspend fun send(report: KeptReport): Answer
}

/**
 * The reports the player made: at most [MAX], for seven days. One file each, in PortHub's private storage. Those the server may have
 * stay as long as they do there, because deleting them there needs their id.
 */
class ReportQueue(private val dir: File, private val now: () -> Long = System::currentTimeMillis, private val chance: () -> Double = Math::random) {
    private fun file(id: String) = File(dir, "${UUID.fromString(id)}.json")

    /** Newest first. Old ones, and files that can't be read, are deleted on the way. */
    @Synchronized fun all(): List<KeptReport> {
        val found = dir.listFiles().orEmpty().filter { it.name.endsWith(".json") }.mapNotNull { f ->
            runCatching { PortJson.decodeFromString(KeptReport.serializer(), f.readText()) }.getOrNull().also { if (it == null) f.delete() }
        }.sortedByDescending { it.made }
        val here = found.filter { !it.maybeThere }.take(MAX).map { it.id }.toSet()
        val (keep, drop) = found.partition { r -> if (r.maybeThere) now() - maxOf(r.sentAt, r.made) <= THERE_MS else r.id in here && now() - r.made <= KEEP_MS }
        drop.forEach { file(it.id).delete() }
        return keep
    }

    operator fun get(id: String): KeptReport? = all().firstOrNull { it.id == id }

    @Synchronized fun keep(about: String, text: String, play: Boolean = false): KeptReport =
        KeptReport(UUID.randomUUID().toString(), about, now(), text, play = play).also { write(it); all() }

    @Synchronized fun delete(id: String) { file(id).delete() }

    /** The player agrees to send [id] as [payload], or takes that back. What was sent, or may have been, never changes. */
    @Synchronized fun approve(id: String, yes: Boolean, payload: String? = null) =
        change(id) { it.copy(approved = yes, tries = 0, nextTry = 0, problem = null, payload = if (it.maybeThere) it.payload else payload ?: it.payload) }

    /** [id] isn't sent any more. */
    @Synchronized fun stop(id: String) = change(id) { it.copy(approved = false) }

    /** The server doesn't have [id] any more. */
    @Synchronized fun gone(id: String) = change(id) { it.copy(approved = false, sent = false, sentAt = 0, maybeThere = false, tries = 0, nextTry = 0, problem = null) }

    /** One at a time: two at once would send the same report twice. */
    private val sending = kotlinx.coroutines.sync.Mutex()

    /** Sends what the player approved and is due. Returns when to call again, or null when nothing waits. */
    suspend fun send(by: ReportSender): Long? = sending.withLock {
        for (r in all().filter { it.waits && it.nextTry <= now() }) {
            // Deleted or taken back while an earlier one was being sent.
            if (all().none { it.id == r.id && it.waits }) continue
            // Written down before anything leaves, in case PortHub is closed before the answer.
            change(r.id) { it.copy(maybeThere = true) }
            val answer = try { by.send(r) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { ReportSender.Answer.Later() }
            change(r.id) {
                when (answer) {
                    ReportSender.Answer.Taken -> it.copy(sent = true, sentAt = now(), problem = null)
                    is ReportSender.Answer.Refused -> it.copy(approved = false, maybeThere = false, problem = answer.why)
                    is ReportSender.Answer.Later -> it.copy(tries = it.tries + 1, nextTry = now() + maxOf(answer.afterMs?.coerceAtMost(KEEP_MS) ?: 0, wait(it.tries)))
                }
            }
        }
        all().filter { it.waits }.minOfOrNull { it.nextTry }
    }

    /** Twice as long after every try, up to six hours, and never the same for every device at once. */
    private fun wait(tries: Int): Long = ((60_000L shl tries.coerceAtMost(9)).coerceAtMost(6 * 3_600_000L) * (0.5 + chance() / 2)).toLong()

    @Synchronized private fun change(id: String, how: (KeptReport) -> KeptReport) {
        val r = file(id).takeIf { it.isFile }?.let { runCatching { PortJson.decodeFromString(KeptReport.serializer(), it.readText()) }.getOrNull() } ?: return
        write(how(r))
    }

    private fun write(r: KeptReport) {
        dir.mkdirs()
        val part = File(dir, "${r.id}.part")
        part.writeText(PortJson.encodeToString(KeptReport.serializer(), r))
        java.nio.file.Files.move(part.toPath(), file(r.id).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val MAX = 20
        const val KEEP_MS = 7 * 86_400_000L
        /** How long the server keeps a report, and a day. */
        const val THERE_MS = 31 * 86_400_000L
    }
}

/** A new issue on GitHub with the start of a report filled in. The page's address can't hold a whole one, so the player pastes that. */
object IssueLink {
    private const val MAX = 6_000

    fun of(about: String, text: String): String {
        val note = "\n\n(The whole report is copied. Paste it here.)"
        val start = "https://github.com/PepePondo/PortHub/issues/new?title=" + enc("$about: ") + "&body="
        // Whole lines, as many as fit.
        val lines = text.lines(); var n = 0; var size = start.length + enc(note).length
        while (n < lines.size && size + enc(lines[n] + "\n").length <= MAX) size += enc(lines[n++] + "\n").length
        return start + enc(lines.take(n).joinToString("\n") + if (n < lines.size) note else "")
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** How a crash report's text is laid out: a line with the version and the device, the crash, then what PortHub logged before it. */
object CrashText {
    const val LOG = "\n\nPortHub's log before that:\n"

    /** [why], from [split], for sending. An exit Android told about says it in its first line; the times in it say nothing. */
    fun trouble(why: String): Trouble {
        val lines = why.trim().lines()
        val first = lines.first().replace(Regex(" at \\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d"), "").trim()
        if (first.startsWith("Crash on thread")) return Trouble.of(lines.drop(1).joinToString("\n"))
        val details = why.substringAfter("\n\n", "").trim()
        val found = if (details.isEmpty()) Trouble(null) else Trouble.of(details)
        return Trouble(listOfNotNull(first, found.error.takeIf { "Signal: " in details }).joinToString(" "), found.stack)
    }

    /** The crash without its first line, and the log, if there is one. */
    fun split(report: String): Pair<String, String?> {
        val why = report.substringBefore(LOG)
        return why.substringAfter('\n').ifBlank { why } to report.substringAfter(LOG, "").ifBlank { null }
    }
}
