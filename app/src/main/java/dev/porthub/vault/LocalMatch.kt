package dev.porthub.vault

import dev.porthub.ports.Recipe
import dev.porthub.store.LibraryGame

/**
 * What the check of the player's own files says about [game]. Only about the files: how the port fits the device is another question.
 * [tested]: whether its code is the same as a version PortHub tested; null when there's none to compare with. It's only told, never a reason
 * to refuse: updates and other stores change these files too. [missing]: files the port looks for that aren't there. [problem]: why this copy can't be used at all.
 */
data class LocalMatch(
    val game: LibraryGame, val recipe: Recipe, val bytes: Long = 0, val missing: List<String> = emptyList(), val problem: String? = null, val otherGame: Boolean = false,
    val tested: Boolean? = null,
    /** Where the files are, to read them again. With a [problem]: the ones a setup would take if the player insists; null when there are none. */
    val build: LocalBuild? = null,
) {
    enum class Verdict { READY, MISSING, WRONG_VERSION, OTHER_GAME }

    /** Why nobody can say these files are fine. The player may use them all the same, once they've been warned. */
    enum class Doubt { OTHER_GAME, WRONG_VERSION, MISSING, UNFINISHED, CHANGED }

    /**
     * Null: nothing speaks against the files. That goes for a version PortHub hasn't tested too: the page says so, and it isn't a reason to ask.
     * [original]: what comparing them with the store's own says so far.
     */
    fun doubt(original: OriginalState?): Doubt? = when (verdict) {
        Verdict.OTHER_GAME -> Doubt.OTHER_GAME
        Verdict.WRONG_VERSION -> Doubt.WRONG_VERSION
        Verdict.MISSING -> Doubt.MISSING
        Verdict.READY -> when (original) {
            is OriginalState.Comparing -> Doubt.UNFINISHED
            is OriginalState.Done -> if (original.result.same) null else Doubt.CHANGED
            null -> null
        }
    }

    /** Whether a setup can do anything with these files at all. */
    val usable get() = build != null

    val verdict get() = when {
        otherGame -> Verdict.OTHER_GAME
        problem != null -> Verdict.WRONG_VERSION
        missing.isNotEmpty() -> Verdict.MISSING
        else -> Verdict.READY
    }
}
