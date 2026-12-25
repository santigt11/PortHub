package dev.porthub.store

import dev.porthub.ports.RecipeRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GameCopiesTest {
    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
    private fun game(store: Store, id: String, name: String, meta: Map<String, String> = emptyMap()) = LibraryGame(store, id, name, meta = meta)
    private fun id(g: LibraryGame) = GameCopies.gameId(g, recipes)

    private val steam = game(Store.STEAM, "504230", "Celeste")
    private val epic = game(Store.EPIC, "Salt", "Celeste")

    @Test fun joinsAGameOwnedInTwoStores() {
        assertEquals("steam:504230", id(steam))
        assertEquals("steam:504230", id(epic))
        val both = listOf("STEAM:504230", "EPIC:Salt")
        assertEquals(mapOf("STEAM:504230" to both, "EPIC:Salt" to both), GameCopies.of(listOf(epic, steam), recipes))
    }

    @Test fun oneCopyIsLeftAlone() = assertTrue(GameCopies.of(listOf(steam), recipes).isEmpty())

    /** OpenXRay's recipe covers Shadow of Chernobyl, Clear Sky and Call of Pripyat. */
    @Test fun aSharedRecipeDoesntMakeOneGame() {
        val soc = game(Store.STEAM, "4500", "S.T.A.L.K.E.R.: Shadow of Chernobyl")
        val cop = game(Store.STEAM, "41700", "S.T.A.L.K.E.R.: Call of Pripyat")
        val gog = game(Store.GOG, "1", "S.T.A.L.K.E.R.: Shadow of Chernobyl")
        assertNull(id(gog))
        assertTrue(GameCopies.of(listOf(soc, cop, gog), recipes).isEmpty())
    }

    @Test fun twoEditionsInOneStoreArentJoined() {
        val games = listOf(steam, game(Store.GOG, "1", "Celeste"), game(Store.GOG, "2", "Celeste Deluxe Edition"))
        assertTrue(GameCopies.of(games, recipes).isEmpty())
    }

    @Test fun sameTitleWithoutARecipeIsntEnough() {
        val games = listOf(game(Store.STEAM, "1", "Some Game"), game(Store.GOG, "2", "Some Game"))
        assertTrue(GameCopies.of(games, recipes).isEmpty())
    }

    @Test fun consoleAndUnownedEntriesStandAlone() {
        assertNull(id(game(Store.BACKUP, "x", "Celeste")))
        assertNull(id(game(Store.STEAM, "504230", "Celeste", mapOf("unowned" to "true"))))
    }

    @Test fun picksTheCopyInUse() {
        val keys = listOf("STEAM:1", "GOG:1")
        fun pick(chose: String? = null, setUp: String? = null, down: String? = null, port: Set<String> = keys.toSet()) =
            GameCopies.pick(keys, { if (it == chose) 5 else 0 }, { if (it == setUp) 5 else 0 }, { it == down }, { it in port })
        assertEquals("STEAM:1", pick())
        assertEquals("GOG:1", pick(port = setOf("GOG:1")))
        assertEquals("GOG:1", pick(down = "GOG:1"))
        assertEquals("STEAM:1", pick(setUp = "STEAM:1", down = "GOG:1"))
        assertEquals("GOG:1", pick(chose = "GOG:1", setUp = "STEAM:1"))
    }

    /** Every recipe's own app must lead back to that app, and no title may lead to another game's. */
    @Test fun recipeTitlesNameOneGameOrNone() {
        for (r in recipes.filter { it.backup == null && it.steamAppIds.isNotEmpty() }) for (n in listOfNotNull(r.game) + r.aliases) {
            val found = id(game(Store.GOG, "1", n)) ?: continue
            assertTrue("${r.id}: $n -> $found", found.removePrefix("steam:").toInt() in r.steamAppIds)
        }
    }
}
