package dev.porthub.vault

import dev.porthub.ports.ApkSource
import dev.porthub.ports.DataSpec
import dev.porthub.ports.Recipe
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import dev.porthub.vault.LocalMatch.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalMatchTest {
    private val game = LibraryGame(Store.STEAM, "1", "Game")
    private val recipe = Recipe(id = "p", name = "Port", apk = ApkSource(), data = DataSpec(mode = "shared", target = "Port"))

    @Test fun `each result has its own verdict, the best one first`() {
        val all = listOf(
            LocalMatch(game, recipe, problem = "Another game", otherGame = true), LocalMatch(game, recipe, problem = "The Linux version"),
            LocalMatch(game, recipe, 5, listOf("data.win")), LocalMatch(game, recipe, 5),
        )
        assertEquals(listOf(Verdict.READY, Verdict.MISSING, Verdict.WRONG_VERSION, Verdict.OTHER_GAME), all.map { it.verdict }.sorted())
    }

    @Test fun `a version that isn't the tested one is told, not refused`() {
        val content = "game code".toByteArray()
        val sha1 = dev.porthub.builds.BuildCheck.hash(content.inputStream(), "sha1")!!
        val build = LocalBuild("Game", listOf(SourceFile("bin/game.dll", content.size.toLong(), 0)), emptyList(), dev.porthub.builds.BuildInspection(emptySet()))
        fun tested(hashes: Map<String, List<String>>) = LocalCheck.tested(recipe.copy(tested = hashes), build, { assertEquals("Game/bin/game.dll", it); content.inputStream() })
        assertEquals(true, tested(mapOf("bin/game.dll" to listOf("sha1:0", sha1))))
        assertEquals(false, tested(mapOf("bin/game.dll" to listOf("sha1:0"))))
        assertEquals(false, tested(mapOf("other.dll" to listOf(sha1))))
        assertEquals(null, tested(emptyMap()))
        assertEquals(Verdict.READY, LocalMatch(game, recipe, 5, tested = false).verdict)
    }

    @Test fun `only files nobody can vouch for need the player's word`() {
        fun done(vararg changed: String) = OriginalState.Done(dev.porthub.builds.Comparison(Store.GOG, "1.0", 5, changed.toList(), emptyList()))
        val good = LocalMatch(game, recipe, 5, tested = true)
        assertEquals(null, good.doubt(null))
        assertEquals(null, good.copy(tested = false).doubt(done()))
        assertEquals("untested isn't wrong", null, good.copy(tested = false).doubt(null))
        assertEquals(null, good.copy(tested = null).doubt(null))
        // Tested code says nothing about the other files.
        assertEquals(LocalMatch.Doubt.CHANGED, good.doubt(done("winmm.dll")))
        assertEquals(LocalMatch.Doubt.UNFINISHED, good.doubt(OriginalState.Comparing(null)))
        assertEquals(LocalMatch.Doubt.MISSING, good.copy(missing = listOf("a")).doubt(null))
        assertEquals(LocalMatch.Doubt.WRONG_VERSION, good.copy(problem = "x").doubt(done()))
    }
}
