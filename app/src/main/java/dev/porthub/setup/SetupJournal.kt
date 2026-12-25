package dev.porthub.setup

import dev.porthub.ports.PortJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.io.File

/** The parts of a setup. Not every port has them all, and ports with their own app are installed before the files are put in place. [doing] finishes "Setup stopped while …". */
enum class SetupStep(val doing: String) {
    PREFLIGHT("checking this device"),
    ACQUIRE("getting the game files"),
    PREPARE("putting the game files in place"),
    BUILD("building the game's app"),
    INSTALL("installing the app"),
    LAUNCH("opening the game"),
}

/**
 * [QUEUED]: waiting for its turn to download. [PAUSED]: by the player, until they resume it. [INTERRUPTED]: PortHub itself went
 * away (crash, restart, flat battery) while it was running.
 */
enum class SetupStatus { QUEUED, RUNNING, PAUSED, INTERRUPTED, STOPPED, DONE }

/**
 * An app PortHub built that Android hasn't confirmed installing. It can be used again as long as [inputs] (the recipe,
 * the game build and PortHub's version) are the same, so a missed dialog doesn't cost the whole build.
 */
@Serializable
data class BuiltApp(val path: String, val sha256: String, val packageName: String, val inputs: String, val builtAt: Long)

@Serializable
data class SetupRecord(
    val recipe: String,
    val game: String,
    val name: String,
    val step: SetupStep = SetupStep.PREFLIGHT,
    val status: SetupStatus = SetupStatus.RUNNING,
    val error: String? = null,
    /** The store build the files came from ([dev.porthub.builds.BuildRecord.fingerprint]). */
    val build: String? = null,
    val packageName: String? = null,
    /** SHA-256 of the certificate the installed app is signed with. */
    val signer: String? = null,
    val built: BuiltApp? = null,
    val updatedAt: Long = 0,
    /** The steps this setup got to, in order. One it went past without is work that was already done. Empty in older records. */
    val ran: List<SetupStep> = emptyList(),
    /** When the player asked for it: the order setups carry on in after a restart. */
    val askedAt: Long = 0,
    /** The player asked to check the download again ([dev.porthub.Actions.setUp]). */
    val refresh: Boolean = false,
    /** How often it was started again without the player. */
    val restarts: Int = 0,
) {
    /** Another installer of the same game is being set up now, or was finished after this one stopped: this one is no longer the player's concern. */
    fun overtakenBy(others: Collection<SetupRecord>, running: (String) -> Boolean): Boolean =
        others.any { it.recipe != recipe && it.game == game && (running(it.recipe) || it.status == SetupStatus.DONE && it.updatedAt > updatedAt) }
}

/** Where each port's last setup got to, kept in [dir] so it outlives PortHub's process. One file per recipe. */
class SetupJournal(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    /** Setups that were waiting or downloading when PortHub went away, in the order they were asked for. Nothing in them needs the player. */
    var cutOff: List<SetupRecord> = emptyList()
        private set
    private val _records = MutableStateFlow(load())
    val records: StateFlow<Map<String, SetupRecord>> = _records

    private fun file(recipe: String) = File(dir, java.net.URLEncoder.encode(recipe, "UTF-8") + ".json")

    /** Nothing runs yet when PortHub starts, so a setup still marked as running was cut off. */
    private fun load(): Map<String, SetupRecord> = dir.listFiles().orEmpty().filter { it.extension == "json" }
        .mapNotNull { f -> runCatching { PortJson.decodeFromString(SetupRecord.serializer(), f.readText()) }.getOrNull() }
        .also { all ->
            cutOff = all.filter { it.status == SetupStatus.QUEUED || (it.status == SetupStatus.RUNNING && it.step == SetupStep.ACQUIRE) }
                // One that takes PortHub down every time has to stop at some point.
                .filter { it.restarts < MAX_RESTARTS }.sortedBy { it.askedAt }
        }
        .associate { r -> r.recipe to if (r.status == SetupStatus.RUNNING || r.status == SetupStatus.QUEUED) r.copy(status = SetupStatus.INTERRUPTED) else r }

    /** Apps that are built but not installed yet. */
    fun waitingApps(): Set<File> = _records.value.values.mapNotNull { it.built?.path?.let(::File) }.toSet()

    operator fun get(recipe: String): SetupRecord? = _records.value[recipe]

    /** Starts over at the first step. What's known about the installed app and an unconfirmed build is kept. [again]: by itself, after a restart. */
    fun begin(recipe: String, game: String, name: String, refresh: Boolean = false, again: Boolean = false) = put(
        (get(recipe) ?: SetupRecord(recipe, game, name))
            .copy(game = game, name = name, step = SetupStep.PREFLIGHT, status = if (again) SetupStatus.QUEUED else SetupStatus.RUNNING, error = null, ran = listOf(SetupStep.PREFLIGHT),
                refresh = refresh, askedAt = if (again) get(recipe)?.askedAt ?: now() else now(), restarts = if (again) (get(recipe)?.restarts ?: 0) + 1 else 0),
    )

    /** Whether [recipe] waits for its turn. */
    fun queued(recipe: String, waiting: Boolean) = update(recipe) { it.copy(status = if (waiting) SetupStatus.QUEUED else SetupStatus.RUNNING) }
    fun pause(recipe: String) = update(recipe) { it.copy(status = SetupStatus.PAUSED, error = null) }

    /** Changes [recipe]'s record; does nothing for a port that's being worked on outside a setup and has none. */
    fun update(recipe: String, change: (SetupRecord) -> SetupRecord) { get(recipe)?.let { put(change(it)) } }

    fun step(recipe: String, step: SetupStep) = update(recipe) {
        dev.porthub.diagnostics.Log.i("Setup", "$recipe: ${step.name}")
        it.copy(step = step, ran = if (step in it.ran) it.ran else it.ran + step) }
    fun stop(recipe: String, error: String?) = update(recipe) { it.copy(status = SetupStatus.STOPPED, error = error) }
    fun done(recipe: String) = update(recipe) { it.copy(status = SetupStatus.DONE, error = null, built = null) }

    fun forget(recipe: String) {
        file(recipe).delete()
        _records.update { it - recipe }
    }

    @Synchronized
    private fun put(record: SetupRecord) {
        val r = record.copy(updatedAt = now())
        _records.update { it + (r.recipe to r) }
        // Written beside and renamed, so a cut-off write leaves the old record. Setup works without a journal too.
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "${r.recipe.hashCode()}.tmp")
            tmp.outputStream().use { it.write(PortJson.encodeToString(SetupRecord.serializer(), r).toByteArray()); it.fd.sync() }
            java.nio.file.Files.move(tmp.toPath(), file(r.recipe).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object { const val MAX_RESTARTS = 3 }
}

/** Whether a port can be played. An installed app alone isn't enough: its game files may be missing or half-copied. */
enum class Readiness {
    NOT_INSTALLED,
    /** A setup stopped part-way. */
    UNFINISHED,
    /** The installed app isn't the one PortHub set up. */
    REPLACED,
    /** PortHub's part is done; steps are left inside the port. */
    STEPS_LEFT,
    READY,
    /** Installed before PortHub kept track. */
    UNKNOWN;

    companion object {
        /**
         * [signer]: the installed app's, null when not installed. [placing]: files are part-way into the port's folder.
         * [automatic]: the port needs nothing done inside it.
         */
        fun of(record: SetupRecord?, signer: String?, placing: Boolean, automatic: Boolean): Readiness = when {
            // Stopped at the first step, before anything changed, says nothing about an app that's already there.
            record != null && record.status != SetupStatus.DONE && record.step != SetupStep.PREFLIGHT -> UNFINISHED
            signer == null -> NOT_INSTALLED
            placing -> UNFINISHED
            record?.signer == null -> UNKNOWN
            record.signer != signer -> REPLACED
            automatic -> READY
            else -> STEPS_LEFT
        }
    }
}
