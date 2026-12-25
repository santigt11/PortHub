package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** How community ports are started, what they need beside them, and the files a download is checked for. */
class RecipeStartTest {
    @get:Rule val tmp = TemporaryFolder()

    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
    private fun recipe(id: String) = recipes.single { it.id == id }

    private fun missing(id: String, vararg files: String): List<String> {
        val dir = tmp.newFolder()
        files.forEach { File(dir, it).apply { parentFile!!.mkdirs(); writeText("x") } }
        return DataPlacer.planFiles(dir, recipe(id).data).missing
    }

    @Test fun companionsAreRecipesWithAnAppOfTheirOwn() {
        recipes.forEach { r ->
            r.companions.forEach { id ->
                val c = recipe(id)
                assertNull("${r.id} needs $id, which can't be installed", c.unavailable)
                assertTrue("${r.id} needs $id, which PortHub builds per game", !c.ownApp && c.unity == null && c.macos == null && c.godot == null && c.embed == null)
                assertTrue("$id needs companions too", c.companions.isEmpty())
            }
        }
        assertEquals(listOf("xash3d-half-life"), recipe("cs16-client").companions)
    }

    /** PortHub points at these authors' own releases and never hosts their apps. */
    @Test fun portsWithoutSourceComeFromTheirAuthors() {
        val closed = recipes.filter { it.noSource }
        assertEquals(setOf("stardew-cinderbox", "dmc3-recomp", "gdroid", "mnbtool", "repo-evr"), closed.map { it.id }.toSet())
        closed.forEach { assertTrue(it.id, it.apk.repo != null && !it.apk.repo!!.startsWith("PepePondo/") && !it.verified) }
    }

    @Test fun aRecipeStartsOneWay() {
        recipes.forEach { r -> assertTrue(r.id, r.launch == null || r.start == null) }
        assertNotNull(recipe("xash3d-half-life").start)
    }

    @Test fun idTechGamesGetTheirOwnFolderAndAreChosenAtStart() {
        // idTech4A++ reads each game from diii4a/<game> unless the player turns that off.
        for ((id, game) in listOf("idtech4a-doom3" to "doom3", "idtech4a-quake4" to "quake4")) {
            assertEquals("diii4a/$game", recipe(id).data.target)
            assertEquals(mapOf("game" to game), recipe(id).start!!.extras)
        }
    }

    @Test fun aRightDownloadHasEveryFileAskedFor() {
        assertEquals(emptyList<String>(), missing("xash3d-half-life", "valve/liblist.gam", "valve/halflife.wad", "hl.exe"))
        assertEquals(emptyList<String>(), missing("opende-deus-ex", "System/DeusEx.u", "System/Engine.u", "Maps/a.dx"))
        assertEquals(emptyList<String>(), missing("system-shock-ee", "res/data/a.res", "res/sound/b.res"))
        assertEquals(emptyList<String>(), missing("openblood2", "Blood2.rez"))
        assertEquals(emptyList<String>(), missing("alabaster-dawn", "package.json", "terra/index.html"))
    }

    @Test fun anotherGamesDownloadHasNoneOfThem() {
        for (id in listOf("xash3d-half-life", "opende-deus-ex", "openrct2", "openblood2", "torchlight-rekindled", "system-shock-ee",
            "opensgolf", "alabaster-dawn", "idtech4a-doom3", "idtech4a-quake4", "gdroid", "unreal-gold", "ut99-goty", "proto-re")) {
            assertEquals(id, recipe(id).data.requiredFiles, missing(id, "readme.txt", "other/game.bin"))
        }
    }
}
