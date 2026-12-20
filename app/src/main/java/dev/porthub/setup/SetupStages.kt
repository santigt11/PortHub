package dev.porthub.setup

import dev.porthub.JobState
import dev.porthub.ports.Recipe

enum class StageState(val label: String) {
    PENDING("Pending"), RUNNING("Working"), WAITING("Waiting for you"), DONE("Done"), REUSED("Already there"), FAILED("Stopped")
}

/** One line of a setup's checklist. */
data class Stage(val step: SetupStep, val label: String, val about: String, val state: StageState)

/**
 * A setup as every screen shows it: the game page, its checklist, Activity and Home. Only what the journal and the running
 * job say; PortHub doesn't record smaller steps (checking files, converting shaders), so they're only in [message].
 */
data class SetupView(val stages: List<Stage>, val at: Int, val message: String, val part: Float?, val cancellable: Boolean) {
    val now get() = stages[at]
    val waiting get() = now.state == StageState.WAITING
    val count get() = "Step ${at + 1} of ${stages.size}"
    /** Steps behind us, plus the measured part of this one. It says nothing about the time left. */
    val progress get() = (at + (part ?: 0f).coerceIn(0f, 1f)) / stages.size
}

object SetupStages {
    /** The steps [recipe]'s setup goes through, in the order [dev.porthub.Actions.setUp] runs them. */
    fun steps(recipe: Recipe): List<SetupStep> = buildList {
        add(SetupStep.PREFLIGHT)
        if (recipe.needsGameFiles) add(SetupStep.ACQUIRE)
        when {
            recipe.macos != null || recipe.keepDriving != null || recipe.itb != null -> { add(SetupStep.PREPARE); add(SetupStep.BUILD); add(SetupStep.INSTALL) }
            recipe.unity != null || recipe.hadesAudio != null -> { add(SetupStep.BUILD); add(SetupStep.INSTALL) }
            // Its build and install are one step in the journal.
            recipe.embed != null -> add(SetupStep.BUILD)
            else -> { add(SetupStep.INSTALL); if (recipe.needsGameFiles) add(SetupStep.PREPARE) }
        }
        add(SetupStep.LAUNCH)
    }

    private fun label(step: SetupStep, recipe: Recipe, backup: Boolean) = when (step) {
        SetupStep.PREFLIGHT -> "Check device"
        SetupStep.ACQUIRE -> if (backup) "Import your backup" else "Download game files"
        SetupStep.PREPARE -> "Put files in place"
        SetupStep.BUILD -> if (recipe.embed != null) "Build and install the app" else "Build the app"
        SetupStep.INSTALL -> if (recipe.ownApp || recipe.hadesAudio != null) "Install the app" else "Install the port"
        SetupStep.LAUNCH -> "Finish"
    }

    private fun about(step: SetupStep, backup: Boolean) = when (step) {
        SetupStep.PREFLIGHT -> "Making sure the game can run here."
        SetupStep.ACQUIRE -> if (backup) "Reading your own copy." else "Files you already have aren't downloaded again."
        SetupStep.PREPARE -> "Copying the game to where its app reads it."
        SetupStep.BUILD -> "Making the game's Android app on this device."
        SetupStep.INSTALL -> "Android asks you to confirm."
        SetupStep.LAUNCH -> "Opening the game."
    }

    // Actions has no flag for this: its messages for Android's dialogs and PortHub's own questions all start this way.
    fun waits(message: String) = message.startsWith("Confirm") || message.startsWith("Waiting for")

    /** The state of [recipe]'s setup. [setup] is its job; [part] the download, build or copy it's running. Null when it has never begun. */
    fun view(recipe: Recipe, record: SetupRecord?, setup: JobState?, part: JobState?, backup: Boolean = false): SetupView? {
        if (record == null) return null
        val steps = steps(recipe)
        val at = steps.indexOf(record.step).takeIf { it >= 0 } ?: steps.indexOfLast { it.ordinal <= record.step.ordinal }.coerceAtLeast(0)
        val running = setup?.running == true
        val message = part?.message?.takeIf { it.isNotBlank() } ?: setup?.message.orEmpty()
        val stages = steps.mapIndexed { i, step ->
            val state = when {
                record.status == SetupStatus.DONE && i >= at -> StageState.DONE
                i > at -> StageState.PENDING
                i < at -> if (record.ran.isNotEmpty() && step !in record.ran) StageState.REUSED else StageState.DONE
                running -> if (waits(message)) StageState.WAITING else StageState.RUNNING
                else -> StageState.FAILED
            }
            Stage(step, label(step, recipe, backup), about(step, backup), state)
        }
        return SetupView(stages, at, message, part?.progress?.takeIf { running && it > 0f }, running && setup?.cancellable == true)
    }
}
