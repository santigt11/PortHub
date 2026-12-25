package dev.porthub.providers

import dev.porthub.ports.Recipe
import dev.porthub.ports.UnityPlayerSpec
import dev.porthub.ports.UnitySpec
import dev.porthub.setup.SetupStep
import dev.porthub.store.LibraryGame
import java.io.File

/**
 * How PortHub sets up one kind of port. A provider says which steps a setup takes and does the work between the game's
 * download and opening it. It gets everything through [SetupHost], so it never sees store accounts or the UI.
 */
interface PortProvider {
    val id: String

    fun handles(recipe: Recipe): Boolean

    /** Whether the installed app is PortHub's own, not another developer's port. */
    val ownApp: Boolean

    /** The steps between the download and opening the game, in the order [prepare] takes them. */
    fun steps(recipe: Recipe): List<SetupStep>

    /** The shared folder the game's files go to. [folder] is the game's name as a folder. */
    fun sharedFolder(recipe: Recipe, folder: String): String? = recipe.data.target

    /** What the setup says while it downloads. Null: where the files come from. */
    val downloading: String? get() = null

    /** Whether the setup only ends well once the game has opened, with the player there to see it. */
    val mustOpen: Boolean get() = false

    /**
     * Before the download: throws when the game can't be set up here. True when the files of an earlier download are known to
     * be right, so the store isn't asked. [refresh]: the player wants it asked.
     */
    suspend fun ready(host: SetupHost, refresh: Boolean): Boolean = false

    /** Installs the app and puts the files in place. Safe to run again: what's already right is left alone. */
    suspend fun prepare(host: SetupHost)

    /** Only for games whose app PortHub builds from files that stay on the device: builds and installs it again. Says how it went. */
    suspend fun buildAgain(host: SetupHost): String = error("${host.recipe.name} isn't built from files on this device")

    /** What the player does next in the port, after "Ready". */
    fun nextStep(recipe: Recipe, game: LibraryGame): String = ""
}

/** The parts of a setup that have a job of their own, so the game page can follow each. */
enum class SetupPart { APP, FILES }

/** What a provider may use while it sets up [recipe] for [game]. */
interface SetupHost {
    val game: LibraryGame
    val recipe: Recipe
    val folder: String
    val unity: UnityTools
    val runner: RunnerTools
    val hades: HadesTools
    val embed: EmbedTools

    /** Records in the journal that [step] began. */
    fun step(step: SetupStep)

    /** Shows [message] on the setup. */
    fun say(message: String)

    /** Shows [message] on the running [part]. */
    fun progress(part: SetupPart, progress: Float?, message: String)

    /** Runs [work] as [part]'s job. It returns what to tell the player. */
    suspend fun run(part: SetupPart, label: String, work: suspend () -> String)

    /** Asks the player. The setup waits for the answer. */
    suspend fun ask(waiting: String, title: String, text: String, confirm: String, url: String? = null, urlLabel: String? = null): Boolean

    suspend fun needsInstall(): Boolean

    /** Downloads the port's own app and installs it. */
    suspend fun installPort(): String

    /** Installs the apps the port runs in, if they're missing. */
    suspend fun installCompanions()

    /** Copies the downloaded files to where the port reads them. */
    suspend fun placeFiles(): String

    /**
     * Installs the app [build] makes from the checked download. It isn't built again when the same one is waiting to be
     * installed, or was installed just before PortHub was cut off.
     */
    suspend fun installBuilt(packageName: String, build: suspend (GameBuild) -> File)

    /** Installs the app [build] makes from files already in place. */
    suspend fun installMade(packageName: String, build: suspend (progress: (Float?, String) -> Unit) -> File)
}

/** The download an app is built from. [unchanged] tells whether a file is the same as in the build copied there last. */
class GameBuild(val files: File, val unchanged: (File) -> Boolean, val progress: (Float?, String) -> Unit)

/** Unity's player and PortHub's builder for it. */
interface UnityTools {
    /** Whether something still has to be downloaded from Unity, which needs the player to agree to its terms first. */
    fun needsTerms(spec: UnitySpec): Boolean
    fun acceptTerms()
    suspend fun build(recipe: Recipe, folder: String, from: GameBuild): File
}

/** The one of PortHub's runners that the game needs: macOS or Godot. */
interface RunnerTools {
    /** Whether all the game's files are where the runner reads them. */
    var placed: Boolean
    suspend fun build(progress: (Float?, String) -> Unit): File
    /** Gives the installed game the graphics driver the player chose for it, if it can use one. */
    suspend fun sendDriver()
}

/** PortHub's Hades runner. */
interface HadesTools {
    /** Why this device can't run it. */
    fun incompatibility(): String?
    /** Whether the downloaded files are the ones checked last time. When they aren't, the next download checks every file. */
    fun filesKnown(): Boolean
    suspend fun build(progress: (Float?, String) -> Unit): File
    /** Installs [apk] and deletes it. */
    suspend fun install(apk: File)
}

/** Ports whose app gets the game built in. */
interface EmbedTools {
    /** The port's own app with the game's files inside. */
    suspend fun build(progress: (Float?, String) -> Unit): File
    /** The installed port is the author's own release, which Android won't let PortHub's build replace. */
    fun fromAuthor(): Boolean
    suspend fun uninstall(): Boolean
    /** Installs [apk] and deletes it. Returns what to add for the player. */
    suspend fun install(apk: File): String
}

object Providers {
    val all: List<PortProvider> = listOf(MacProvider, GodotProvider, KeepDrivingProvider, ItbProvider, UnityProvider, HadesProvider, EmbedProvider, ApkProvider)

    /** The provider for [recipe]. Everything without a special kind is a plain port. */
    fun of(recipe: Recipe): PortProvider = all.first { it.handles(recipe) }
}

internal fun megabytes(spec: UnityPlayerSpec) = spec.size / (1024 * 1024)
