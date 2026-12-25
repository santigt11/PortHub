package dev.porthub.setup

import dev.porthub.ports.RecipeRepository
import dev.porthub.ports.SetupLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SetupJournalTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir get() = File(tmp.root, "setup")
    private fun reopened() = SetupJournal(dir)
    private val app = BuiltApp("/x.apk", "aa", "pkg", "in", 5)

    @Test fun aSetupCutOffByACrashIsInterruptedAtItsStep() {
        SetupJournal(dir).apply { begin("r", "STEAM:1", "Game"); step("r", SetupStep.BUILD) }
        val r = reopened()["r"]!!
        assertEquals(SetupStatus.INTERRUPTED, r.status)
        assertEquals(SetupStep.BUILD, r.step)
        assertEquals("Game", r.name)
    }

    @Test fun stoppedAndFinishedSetupsStayThatWay() {
        SetupJournal(dir).apply {
            begin("a", "g", "A"); step("a", SetupStep.ACQUIRE); stop("a", "No space")
            begin("b", "g", "B"); done("b")
        }
        assertEquals(SetupStatus.STOPPED to "No space", reopened()["a"]!!.let { it.status to it.error })
        assertEquals(SetupStatus.DONE, reopened()["b"]!!.status)
    }

    @Test fun aStoppedSetupIsForgottenOnceAnotherInstallerOfTheGameTakesOver() {
        val old = SetupRecord("plain", "STEAM:1", "Game", status = SetupStatus.INTERRUPTED, updatedAt = 5)
        val other = SetupRecord("modded", "STEAM:1", "Game", updatedAt = 9)
        assertTrue(old.overtakenBy(listOf(old, other)) { it == "modded" })
        assertTrue(old.overtakenBy(listOf(old, other.copy(status = SetupStatus.DONE))) { false })
        assertEquals(false, old.overtakenBy(listOf(old, other.copy(status = SetupStatus.STOPPED))) { false })
        assertEquals(false, old.overtakenBy(listOf(old, other.copy(status = SetupStatus.DONE, updatedAt = 2))) { false })
        assertEquals(false, old.overtakenBy(listOf(old, other.copy(game = "STEAM:2"))) { true })
    }

    @Test fun settingUpAgainKeepsAnUnconfirmedBuildAndDropsTheError() {
        val j = SetupJournal(dir)
        j.begin("r", "g", "G"); j.update("r") { it.copy(built = app) }; j.stop("r", "The install wasn't confirmed")
        val again = reopened().apply { begin("r", "g", "G") }["r"]!!
        assertEquals(app, again.built)
        assertNull(again.error)
        assertEquals(SetupStep.PREFLIGHT, again.step)
        assertNull(j.apply { done("r") }["r"]!!.built)
    }

    @Test fun stepsOutsideASetupLeaveNoRecord() {
        val j = SetupJournal(dir)
        j.step("r", SetupStep.INSTALL)
        assertNull(j["r"])
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test fun aDamagedRecordIsIgnored() {
        SetupJournal(dir).begin("r", "g", "G")
        dir.listFiles()!!.single().writeText("{\"recipe\":")
        assertNull(reopened()["r"])
    }

    @Test fun whatWasWaitingOrDownloadingCarriesOnInOrder() {
        var t = 0L
        SetupJournal(dir) { ++t }.apply {
            begin("late", "g1", "L"); queued("late", true)
            begin("first", "g2", "F", refresh = true); queued("first", true); queued("first", false); step("first", SetupStep.ACQUIRE)
            begin("last", "g3", "Z"); queued("last", true)
            begin("built", "g4", "B"); step("built", SetupStep.BUILD)
            begin("paused", "g5", "P"); queued("paused", true); pause("paused")
            begin("gone", "g6", "G"); queued("gone", true); stop("gone", null)
        }
        val j = reopened()
        assertEquals(listOf("late", "first", "last"), j.cutOff.map { it.recipe })
        assertTrue(j.cutOff[1].refresh)
        assertEquals(SetupStatus.INTERRUPTED, j["late"]!!.status)
        assertEquals(SetupStatus.PAUSED, j["paused"]!!.status)
        assertEquals("a paused one in the queue hasn't changed the game", Readiness.READY, of(j["paused"]!!.copy(signer = "me")))
    }

    @Test fun oneThatKeepsTakingPortHubDownStops() {
        SetupJournal(dir).apply { begin("r", "g", "G"); queued("r", true) }
        var times = 0
        while (true) { val j = reopened(); if (j.cutOff.isEmpty()) break; times++; j.begin("r", "g", "G", again = true) }
        assertEquals(3, times)
        reopened().apply { begin("r", "g", "G"); queued("r", true) }
        assertEquals("the player's own try starts counting again", 1, reopened().cutOff.size)
    }

    // --------------------------------------------------------------- readiness

    private val done = SetupRecord("r", "g", "G", status = SetupStatus.DONE, signer = "me")
    private fun of(record: SetupRecord? = done, signer: String? = "me", placing: Boolean = false, automatic: Boolean = true) =
        Readiness.of(record, signer, placing, automatic)

    @Test fun anInstalledAppAloneIsntReady() {
        assertEquals(Readiness.READY, of())
        assertEquals(Readiness.STEPS_LEFT, of(automatic = false))
        assertEquals(Readiness.UNFINISHED, of(placing = true))
        assertEquals(Readiness.UNFINISHED, of(done.copy(step = SetupStep.BUILD, status = SetupStatus.INTERRUPTED)))
        assertEquals(Readiness.NOT_INSTALLED, of(signer = null))
        assertEquals(Readiness.REPLACED, of(signer = "other"))
        assertEquals("set up by an older PortHub", Readiness.UNKNOWN, of(record = null))
    }

    @Test fun refusingTheFirstQuestionLeavesAWorkingGameReady() {
        val j = SetupJournal(dir)
        j.begin("r", "g", "G"); j.step("r", SetupStep.BUILD); j.update("r") { it.copy(signer = "me") }; j.done("r")
        j.begin("r", "g", "G"); j.stop("r", "Not set up")
        assertEquals(Readiness.READY, of(j["r"]))
        assertEquals("never set up", Readiness.UNKNOWN, of(done.copy(status = SetupStatus.STOPPED, signer = null)))
        j.step("r", SetupStep.BUILD)
        assertEquals(Readiness.UNFINISHED, of(j["r"]))
    }

    // ------------------------------------------------------------------ labels

    @Test fun portsThatAskForSomethingArentOneClick() {
        val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
        val asks = Regex("(?i)\\b(pick|choose|select|tap)\\b")
        for (r in recipes.filter { it.unavailable == null && SetupLevel.of(it) == SetupLevel.ONE_CLICK }) {
            // "no folder picking", "unless you pick" and controls ("A clicks") describe the port rather than ask for anything.
            val sentence = r.notes.split(". ").firstOrNull { asks.containsMatchIn(it) && !it.contains("unless") }
            assertNull("${r.id} is 1-Click but says: $sentence", sentence)
        }
        assertNotNull(recipes.single { it.id == "idtech4a-quake4" }.portSteps.firstOrNull())
    }
}
