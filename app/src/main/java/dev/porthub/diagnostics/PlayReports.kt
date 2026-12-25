package dev.porthub.diagnostics

import dev.porthub.ports.PortJson
import kotlinx.serialization.Serializable
import java.io.File

/** How a game runs, in the player's opinion. The names are in reports and in community.json: they never change. */
enum class PlayResult(val label: String, val under: String) {
    GREAT("Plays well", "Nothing worth mentioning"),
    PROBLEMS("Plays, with problems", "It can be finished, or nearly"),
    STUCK("Starts, but can't be played", "It gets to a menu or a bit further"),
    FAILS("Doesn't start", "It closes, or stays black"),
}

enum class Smoothness(val label: String) { SMOOTH("Smooth"), UNEVEN("Some stutter"), SLOW("Slow") }

enum class PlayProblem(val label: String) {
    CRASHES("Crashes"), GRAPHICS("Graphics"), SOUND("Sound"), CONTROLS("Controls"), SAVES("Saves"), LOADING("Loading"), ONLINE("Online play"), TEXT("Text or language"),
}

/**
 * What a player says about one port on this device. It has no name, account or device id. [release]: the port's version, or PortHub's for
 * the games PortHub builds itself, because those change with it.
 */
@Serializable
data class PlayReport(
    val id: String, val game: String, val store: String, val port: String, val portName: String, val release: String, val result: PlayResult,
    val smooth: Smoothness? = null, val problems: List<PlayProblem> = emptyList(),
    val model: String, val chip: String? = null, val gpu: String? = null, val android: String, val driver: String? = null, val day: String,
) {
    /** One line each, always with the same names: tools/community_reports.py reads this. */
    fun text(): String = listOfNotNull(
        HEAD, "Id: $id", "Game: ${line(game)} (${line(store)})", "Port: ${line(portName)} [$port]", "Release: ${line(release)}", "Result: ${result.name}",
        smooth?.let { "Runs: ${it.name}" }, problems.takeIf { it.isNotEmpty() }?.let { "Problems: ${it.joinToString { p -> p.name }}" },
        "Model: ${line(model)}", chip?.let { "Chip: ${line(it)}" }, gpu?.let { "GPU: ${line(it)}" }, "Android: ${line(android)}", driver?.let { "Driver: ${line(it)}" }, "Day: $day",
    ).joinToString("\n")

    companion object {
        const val HEAD = "PortHub play report 1"

        private fun line(s: String) = s.replace(Regex("\\s+"), " ").trim().take(100)

        /** "v1.2.3": a bare one of four numbers would pass for a network address, and be taken out. */
        fun release(version: String) = if (version.firstOrNull()?.isDigit() == true) "v$version" else version
    }
}

/** The player's own latest report for each port, only on this device. */
class OwnPlayReports(private val file: File) {
    private val type = kotlinx.serialization.builtins.MapSerializer(kotlinx.serialization.serializer<String>(), PlayReport.serializer())

    @Synchronized fun all(): Map<String, PlayReport> = runCatching { PortJson.decodeFromString(type, file.readText()) }.getOrDefault(emptyMap())
    operator fun get(port: String): PlayReport? = all()[port]

    @Synchronized fun put(report: PlayReport) {
        val part = File(file.path + ".part")
        part.writeText(PortJson.encodeToString(type, all() + (report.port to report)))
        java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}

/** One player's report after somebody looked at it. Nothing in it says who sent it. */
@Serializable
data class PlayRow(
    val port: String, val release: String, val result: PlayResult, val model: String, val gpu: String? = null, val problems: List<PlayProblem> = emptyList(), val day: String = "",
)

/** assets/community.json, made by tools/community_reports.py. It never says what PortHub tested: that's compatibility.json. */
@Serializable
data class CommunityReports(val version: Int = 1, val rows: List<PlayRow> = emptyList()) {

    /**
     * What players say about [port], the closest devices first, always with how many said it. Reports about [release] count alone when there
     * are any; otherwise the older ones do, and the last line says so.
     */
    fun about(port: String, model: String, gpu: String?, release: String?): List<String> {
        val every = rows.filter { it.port == port }
        if (every.isEmpty()) return emptyList()
        val current = every.filter { release != null && it.release == release }
        val used = current.ifEmpty { every }
        val here = used.filter { it.model.equals(model, ignoreCase = true) }
        val alike = (used - here.toSet()).filter { gpu != null && it.gpu.equals(gpu, ignoreCase = true) }
        val others = used - here.toSet() - alike.toSet()
        val wrong = used.flatMap { it.problems }.groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<PlayProblem, Int>> { it.value }.thenBy { it.key }).take(2)
        return listOfNotNull(
            line("On this model", here), line("On devices with the same graphics chip", alike), line("On other devices", others),
            wrong.takeIf { it.isNotEmpty() }?.let { w -> "Named most: " + w.joinToString { "${it.key.label.lowercase()} (${it.value})" } },
            "These are about other versions of the port.".takeIf { current.isEmpty() },
        )
    }

    private fun line(where: String, rows: List<PlayRow>): String? {
        if (rows.isEmpty()) return null
        val by = PlayResult.entries.mapNotNull { r -> rows.count { it.result == r }.takeIf { it > 0 }?.let { r to it } }
        return "$where: " + if (rows.size == 1) "1 player says \"${by[0].first.label.lowercase()}\"" else "${rows.size} players. " + by.joinToString { (r, n) -> "$n \"${r.label.lowercase()}\"" }
    }
}
