package dev.porthub.vault

import dev.porthub.Actions
import dev.porthub.ports.Recipe
import dev.porthub.store.LibraryGame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** A game the player says their files are of, and the port to set it up with. */
class Wanted(val game: LibraryGame, val recipe: Recipe)

/** PortHub's own file browser is open, for a [zip] or a folder. */
class Browse(val zip: Boolean, val wanted: Wanted?, val games: List<LibraryGame>)

/** The comparison of the checked files with a store's own list, which goes on beside the page. */
sealed interface OriginalState {
    /** [part]: how much is read, 0 to 1. Null while the store's list is still looked for. */
    data class Comparing(val part: Float?) : OriginalState
    data class Done(val result: dev.porthub.builds.Comparison) : OriginalState
}

/** How far the check of the player's own files is. */
sealed interface ImportState {
    data object None : ImportState

    /** [reading]: every file is listed, and PortHub is looking into the ones that tell games apart. */
    data class Checking(val source: LocalSource, val files: Int = 0, val reading: Boolean = false) : ImportState

    /** Empty [matches]: no game PortHub knows. [chosen]: which of several the player means. */
    data class Checked(val source: LocalSource, val matches: List<LocalMatch>, val chosen: Int? = null) : ImportState {
        val match get() = matches.singleOrNull() ?: chosen?.let(matches::getOrNull)
    }

    data class Failed(val source: LocalSource, val message: String) : ImportState
}

/**
 * Picks the player's own files and checks them, before anything is copied. It isn't part of a page, so turning the device while
 * Android's picker is open, or during the check, loses nothing.
 */
class GameImport(private val scope: CoroutineScope, private val actions: Actions, private val vault: Vault, private val room: (LibraryGame) -> java.io.File) {
    private val _state = MutableStateFlow<ImportState>(ImportState.None)
    val state: StateFlow<ImportState> = _state

    private val _original = MutableStateFlow<OriginalState?>(null)
    /** Null: nothing to compare with, or not known yet. */
    val original: StateFlow<OriginalState?> = _original
    private var comparing: Job? = null

    /** Goes up with every check that starts, which is when its page opens. */
    val started = MutableStateFlow(0)

    /** The port whose setup the game's page starts as it opens. */
    val setUp = MutableStateFlow<String?>(null)

    /** The game the files were chosen for, if the player started from one. */
    var wanted: Wanted? = null
        private set
    private var job: Job? = null

    /** PortHub's own file browser, while it's open. */
    val browse = MutableStateFlow<Browse?>(null)

    /** Lets the player choose: with a controller in PortHub's own browser, which it can reach, otherwise in Android's picker. */
    fun pick(zip: Boolean, keys: Boolean, wanted: Wanted?, games: List<LibraryGame>) {
        if (keys) browse.value = Browse(zip, wanted, games) else pick(zip, wanted, games)
    }

    /** The player would rather use Android's picker. */
    fun pickWithAndroid() { browse.value?.let { browse.value = null; pick(it.zip, it.wanted, it.games) } }

    /** [file] was chosen in PortHub's own browser. */
    fun chosen(file: java.io.File) { browse.value?.let { browse.value = null; check(vault.file(file, it.zip), it.wanted, it.games) } }

    /** Opens Android's picker. Leaving it without a choice changes nothing. */
    private fun pick(zip: Boolean, wanted: Wanted?, games: List<LibraryGame>) {
        scope.launch(Dispatchers.Main) {
            val uri = (if (zip) actions.pickFile() else actions.pickFolder(wanted?.let { "Your ${it.game.name} folder" } ?: "Your game's folder")) ?: return@launch
            check(if (zip) vault.zip(uri) else vault.folder(uri), wanted, games)
        }
    }

    /** Looks for [games] in [source], or only for the one that's [wanted]. */
    fun check(source: LocalSource, wanted: Wanted?, games: List<LibraryGame>) {
        job?.cancel()
        compare(null)
        this.wanted = wanted
        val first = ImportState.Checking(source)
        _state.value = first
        started.value++
        job = scope.launch(Dispatchers.Main) {
            try {
                val matches = actions.identify(source, wanted?.let { listOf(it.game) } ?: games, wanted?.recipe, { _state.value = first.copy(files = it) }) {
                    _state.value = first.copy(files = it, reading = true)
                }
                _state.value = ImportState.Checked(source, matches).also(::compare)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dev.porthub.diagnostics.Log.w("PortHub", "a chosen folder or zip can't be looked through", e)
                _state.value = ImportState.Failed(source, e.message ?: "PortHub couldn't read it.")
            }
        }
    }

    fun choose(index: Int?) { (_state.value as? ImportState.Checked)?.let { _state.value = it.copy(chosen = index).also(::compare) } }

    /** Compares the one game of [checked] with the original, once it's clear which that is. */
    private fun compare(checked: ImportState.Checked?) {
        comparing?.cancel()
        _original.value = null
        val match = checked?.match?.takeIf { it.verdict == LocalMatch.Verdict.READY } ?: return
        _original.value = OriginalState.Comparing(null)
        comparing = scope.launch {
            val me = coroutineContext[Job]
            fun tell(state: OriginalState?) = synchronized(this@GameImport) { if (me?.isActive == true) _original.value = state }
            try {
                val result = actions.compare(checked.source, match) { part ->
                    // Every hundredth is enough for a page that shows whole percents.
                    if (((_original.value as? OriginalState.Comparing)?.part ?: -1f) + 0.01f <= part) tell(OriginalState.Comparing(part))
                }
                tell(result?.let(OriginalState::Done))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dev.porthub.diagnostics.Log.w("PortHub", "a copy can't be compared with the original", e)
                tell(null)
            }
        }
    }

    /** Uses the checked files for [match] from now on. [anyway]: the player was warned that they didn't pass the check. */
    fun use(source: LocalSource, match: LocalMatch, anyway: Boolean) {
        // The setup reads the same files, and shouldn't have to share the card.
        compare(null)
        vault.choose(match.game, source.copy(unchecked = match.recipe.id.takeIf { anyway }))
        if (anyway) dev.porthub.diagnostics.Log.w("PortHub", "${match.recipe.id}: files used without passing the check, at the player's word: ${match.problem ?: match.verdict}")
    }

    /** Room for the copy a setup makes of [game]'s files. */
    fun freeSpace(game: LibraryGame): Long = generateSequence(room(game)) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0

    fun clear() {
        job?.cancel()
        job = null
        compare(null)
        wanted = null
        _state.value = ImportState.None
    }
}
