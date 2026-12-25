package dev.porthub.setup

import dev.porthub.JobState
import dev.porthub.ports.ApkSource
import dev.porthub.ports.DataSpec
import dev.porthub.ports.Recipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStagesTest {
    private val shared = Recipe(id = "r", name = "Port", apk = ApkSource(), data = DataSpec(mode = "shared"))
    private val launcher = shared.copy(data = DataSpec(mode = "none"))
    private fun record(step: SetupStep, ran: List<SetupStep>, status: SetupStatus = SetupStatus.RUNNING) =
        SetupRecord("r", "STEAM:1", "Game", step, status, ran = ran)

    @Test fun `steps follow the recipe`() {
        assertEquals(listOf(SetupStep.PREFLIGHT, SetupStep.ACQUIRE, SetupStep.INSTALL, SetupStep.PREPARE, SetupStep.LAUNCH), SetupStages.steps(shared))
        assertEquals(listOf(SetupStep.PREFLIGHT, SetupStep.INSTALL, SetupStep.LAUNCH), SetupStages.steps(launcher))
    }

    @Test fun `a step that was passed over is already there, not done`() {
        val v = SetupStages.view(shared, record(SetupStep.PREPARE, listOf(SetupStep.PREFLIGHT, SetupStep.ACQUIRE, SetupStep.PREPARE)), JobState("x"), JobState("y", 0.5f, "Copying"))!!
        assertEquals(listOf(StageState.DONE, StageState.DONE, StageState.REUSED, StageState.RUNNING, StageState.PENDING), v.stages.map { it.state })
        assertEquals("Step 4 of 5", v.count)
        assertEquals(0.7f, v.progress, 0.001f)
    }

    @Test fun `waiting for the player is not a failure`() {
        val v = SetupStages.view(launcher, record(SetupStep.INSTALL, listOf(SetupStep.PREFLIGHT, SetupStep.INSTALL)), JobState("x"), JobState("y", null, "Confirm the install in Android's dialog"))!!
        assertTrue(v.waiting)
        assertTrue(SetupStages.waits("Waiting for your answer…"))
        assertEquals("Check and copy your files", SetupStages.view(shared, record(SetupStep.ACQUIRE, emptyList()), null, null, own = true)!!.now.label)
        assertFalse(SetupStages.waits("Waiting for Steam · Retry in 1s"))
    }

    @Test fun `a stopped setup says where, and a finished one has nothing left`() {
        val ran = listOf(SetupStep.PREFLIGHT, SetupStep.ACQUIRE)
        assertEquals(StageState.FAILED, SetupStages.view(shared, record(SetupStep.ACQUIRE, ran, SetupStatus.STOPPED), null, null)!!.now.state)
        val done = SetupStages.view(shared, record(SetupStep.LAUNCH, SetupStages.steps(shared), SetupStatus.DONE), null, null)!!
        assertTrue(done.stages.all { it.state == StageState.DONE })
        assertNull(SetupStages.view(shared, null, null, null))
    }

    @Test fun `records from before steps were kept don't claim anything was reused`() {
        val v = SetupStages.view(shared, record(SetupStep.PREPARE, emptyList()), JobState("x"), null)!!
        assertTrue(v.stages.none { it.state == StageState.REUSED })
    }

    @Test fun `in the queue and paused show at the download`() {
        val job = JobState("x", cancellable = true, pausable = true)
        val q = SetupStages.view(shared, record(SetupStep.PREFLIGHT, listOf(SetupStep.PREFLIGHT), SetupStatus.QUEUED), job, null)!!
        assertEquals("Download game files" to StageState.QUEUED, q.now.label to q.now.state)
        assertTrue(q.pausable && !q.waiting)
        val p = SetupStages.view(shared, record(SetupStep.PREFLIGHT, listOf(SetupStep.PREFLIGHT), SetupStatus.PAUSED), null, null)!!
        assertEquals("Download game files" to StageState.PAUSED, p.now.label to p.now.state)
        assertFalse(p.pausable)
    }
}
