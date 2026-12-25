package dev.porthub.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One start of a game, as its app noted it. [with]: the player's settings and driver it started with. */
data class GameRun(val started: Long, val pid: Int, val with: String)

/** Android's record of why a game closed (ApplicationExitInfo). [memoryKb] is 0 when it wasn't measured. */
data class GameExit(val time: Long, val pid: Int, val reason: Int, val status: Int, val memoryKb: Long, val note: String) {
    val crashed get() = reason in setOf(CRASH, NATIVE, ANR, LOW_MEMORY, START_FAILED, TOO_MUCH)

    val why: String get() = when (reason) {
        1 -> if (status == 0) "it quit" else "it quit with error code $status"
        // Many games end themselves this way when the player quits.
        2 -> "it was ended by signal $status" + if (status == 9) " (its own quit, or Android)" else ""
        LOW_MEMORY -> "Android closed it to free memory"
        CRASH -> "it crashed"
        NATIVE -> "it crashed in native code"
        ANR -> "it stopped responding"
        START_FAILED -> "it failed to start"
        8 -> "a permission was changed"
        TOO_MUCH -> "Android closed it for using too many resources"
        10 -> "it was closed by the player or an update"
        11 -> "the user profile was stopped"
        12 -> "something it needs closed"
        else -> "Android closed it"
    } + if (note.isBlank()) "" else " ($note)"

    companion object {
        const val LOW_MEMORY = 3; const val CRASH = 4; const val NATIVE = 5; const val ANR = 6; const val START_FAILED = 7; const val TOO_MUCH = 9
    }
}

/** A game's last runs and how they ended, newest first, from its app ([dev.porthub.ports.PortBridge.diagnostics]). */
class GameRuns(
    val runs: List<GameRun>, val exits: List<GameExit>,
    /** The last Java crash its app wrote down: when, in which process, and its stack trace. */
    val java: Triple<Long, Int, String>? = null,
    /** The last native crash. */
    val native: NativeCrash? = null,
    /** What it was doing when it last stopped responding, and in which process. */
    val hung: Pair<Int, String>? = null,
) {
    /** How [run] ended. Process ids are used again, so the times have to fit too. */
    fun exitOf(run: GameRun): GameExit? {
        val next = runs.filter { it.started > run.started }.minOfOrNull { it.started }
        return exits.firstOrNull { it.pid == run.pid && it.time >= run.started && (next == null || it.time <= next + SLACK_MS) }
    }

    private fun javaOf(run: GameRun) = java?.takeIf { it.second == run.pid && it.first >= run.started }?.third
    private fun nativeOf(run: GameRun) = native?.takeIf { it.pid == run.pid && (exits.isEmpty() || exitOf(run)?.reason == GameExit.NATIVE) }
    private fun hungOf(run: GameRun) = hung?.takeIf { it.first == run.pid && exitOf(run)?.reason == GameExit.ANR }?.second

    /** The newest run that ended badly: 0 is the last one, 1 the one before. Null: none did, as far as anyone knows. */
    val crashed: Int? get() = runs.indices.firstOrNull { i ->
        exitOf(runs[i])?.crashed == true || javaOf(runs[i]) != null || nativeOf(runs[i]) != null
    }

    /** For a report. Empty when the game's app has nothing to say. */
    fun text(): String {
        val lines = runs.take(3).map { r ->
            val exit = exitOf(r)
            "Started ${time(r.started)}" + (if (r.with.isBlank()) "" else " with ${r.with}") + ": " + when {
                exit != null -> exit.why + " at ${time(exit.time)}" + if (exit.memoryKb > 0) ", using ${exit.memoryKb / 1024} MB" else ""
                javaOf(r) != null -> "it crashed"
                nativeOf(r) != null -> "it crashed in native code"
                else -> "how it ended isn't known"
            }
        }
        val run = crashed?.let(runs::get) ?: return lines.joinToString("\n")
        val details = details(run)
        return (lines + listOfNotNull(details?.let { "\nThe start at ${time(run.started)}:\n$it" })).joinToString("\n")
    }

    private fun details(run: GameRun) = javaOf(run)?.trim() ?: nativeOf(run)?.text() ?: hungOf(run)

    /** The newest bad end, for sending. */
    fun trouble(): Trouble? {
        val run = crashed?.let(runs::get) ?: return null
        val details = details(run)
        val hung = javaOf(run) == null && nativeOf(run) == null && hungOf(run) != null
        val why = exitOf(run)?.why
        if (details == null) return why?.let { Trouble(it) }
        return Trouble.of(details).let { if (hung) Trouble(why, details) else it }
    }

    companion object {
        private const val SLACK_MS = 5_000L
        private fun time(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(ms))

        /** "<ms> <process id> <settings>", as the game's app keeps it. */
        fun run(line: String): GameRun? {
            val parts = line.split(' ', limit = 3)
            return GameRun(parts[0].toLongOrNull() ?: return null, parts.getOrNull(1)?.toIntOrNull() ?: return null, parts.getOrElse(2) { "" }.trim())
        }

        /** "<ms> <process id>", then the crash. */
        fun java(text: String): Triple<Long, Int, String>? {
            val first = run(text.substringBefore('\n')) ?: return null
            return text.substringAfter('\n', "").ifBlank { null }?.let { Triple(first.started, first.pid, it) }
        }
    }
}
