package dev.porthub.setup

import dev.porthub.JobState
import dev.porthub.ports.Recipe
import dev.porthub.providers.Providers

enum class StageState(val label: String) {
    PENDING("Pending"), QUEUED("In the queue"), PAUSED("Paused"), RUNNING("Working"), WAITING("Waiting for you"), DONE("Done"), REUSED("Already there"), FAILED("Stopped")
}

/** One line of a setup's checklist. */
data class Stage(val step: SetupStep, val label: String, val about: String, val state: StageState)

/**
 * A setup as every screen shows it: the game page, its checklist, Activity and Home. Only what the journal and the running
 * job say; PortHub doesn't record smaller steps (checking files, converting shaders), so they're only in [message].
 */
data class SetupView(val stages: List<Stage>, val at: Int, val message: String, val part: Float?, val cancellable: Boolean, val pausable: Boolean = false) {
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
        addAll(Providers.of(recipe).steps(recipe))
        add(SetupStep.LAUNCH)
    }

    private fun label(step: SetupStep, recipe: Recipe, backup: Boolean, own: Boolean) = when (step) {
        SetupStep.PREFLIGHT -> "Check device"
        SetupStep.ACQUIRE -> if (own) "Check and copy your files" else if (backup) "Import your backup" else "Download game files"
        SetupStep.PREPARE -> "Put files in place"
        SetupStep.BUILD -> if (recipe.embed != null) "Build and install the app" else "Build the app"
        SetupStep.INSTALL -> if (recipe.ownApp || recipe.hadesAudio != null || Providers.of(recipe).ownApp) "Install the app" else "Install the port"
        SetupStep.LAUNCH -> "Finish"
    }

    private fun about(step: SetupStep, backup: Boolean, own: Boolean) = when (step) {
        SetupStep.PREFLIGHT -> "Making sure the game can run here."
        SetupStep.ACQUIRE -> if (own) "Your own copy is only read, never changed." else if (backup) "Reading your own copy." else "Files you already have aren't downloaded again."
        SetupStep.PREPARE -> "Copying the game to where its app reads it."
        SetupStep.BUILD -> "Making the game's Android app on this device."
        SetupStep.INSTALL -> "Android asks you to confirm."
        SetupStep.LAUNCH -> "Opening the game."
    }

    // Actions has no flag for this: its messages for Android's dialogs and PortHub's own questions all start this way.
    fun waits(message: String) = message.startsWith("Confirm") || message.startsWith("Waiting for you")

    /**
     * The state of [recipe]'s setup. [setup] is its job; [part] the download, build or copy it's running. [own]: from the
     * player's own files. Null when it has never begun.
     */
    fun view(recipe: Recipe, record: SetupRecord?, setup: JobState?, part: JobState?, backup: Boolean = false, own: Boolean = false): SetupView? {
        if (record == null) return null
        val steps = steps(recipe)
        // Waiting for its turn to download, or paused then: that's the step it's at, though none of it has been done.
        val before = record.status == SetupStatus.QUEUED || (record.status == SetupStatus.PAUSED && record.step == SetupStep.PREFLIGHT)
        val at = if (before && SetupStep.ACQUIRE in steps) steps.indexOf(SetupStep.ACQUIRE) else steps.indexOf(record.step).takeIf { it >= 0 } ?: steps.indexOfLast { it.ordinal <= record.step.ordinal }.coerceAtLeast(0)
        val running = setup?.running == true
        val message = part?.message?.takeIf { it.isNotBlank() } ?: setup?.message.orEmpty()
        val stages = steps.mapIndexed { i, step ->
            val state = when {
                record.status == SetupStatus.DONE && i >= at -> StageState.DONE
                i > at -> StageState.PENDING
                i < at -> if (record.ran.isNotEmpty() && step !in record.ran) StageState.REUSED else StageState.DONE
                record.status == SetupStatus.PAUSED -> StageState.PAUSED
                running && record.status == SetupStatus.QUEUED -> StageState.QUEUED
                running -> if (waits(message)) StageState.WAITING else StageState.RUNNING
                else -> StageState.FAILED
            }
            Stage(step, label(step, recipe, backup, own), about(step, backup, own), state)
        }
        return SetupView(stages, at, message, part?.progress?.takeIf { running && it > 0f }, running && setup?.cancellable == true, running && setup?.pausable == true)
    }
}
