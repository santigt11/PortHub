package dev.porthub.builds

import dev.porthub.ports.DataPlacer
import dev.porthub.ports.DataSpec
import dev.porthub.ports.RecipeRepository
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A copy from any store is judged by what's in it: its code, and where its files are. */
class AnyStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())

    private fun file(root: File, rel: String, text: String = rel) = File(root, rel).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun entry(root: File, rel: String, kind: String) = File(root, rel).let { FileEntry(rel, it.length(), BuildCheck.hash(it, kind)!!) }

    @Test fun theSameCodeIsTestedWhicheverStoreItIsFrom() {
        val dir = tmp.newFolder()
        val code = file(dir, "Game_Data/Managed/Assembly-CSharp.dll", "code")
        val tested = mapOf("Game_Data/Managed/Assembly-CSharp.dll" to listOf("sha1:00", BuildCheck.hash(code, "sha1")!!))
        // Steam lists SHA-1, so nothing is read.
        assertEquals(true, BuildCheck.tested(tested, listOf(entry(dir, tested.keys.single(), "sha1"))) { error("read $it") })
        // GOG lists MD5, and here has the game a folder deeper.
        file(dir, "game/Game_Data/Managed/Assembly-CSharp.dll", "code")
        assertEquals(true, BuildCheck.tested(tested, listOf(entry(dir, "game/Game_Data/Managed/Assembly-CSharp.dll", "md5"))) { File(dir, it) })
        // The player's own folder: no hashes at all.
        assertEquals(true, BuildCheck.tested(tested, emptyList()) { File(dir, it) })
    }

    @Test fun otherOrMissingCodeIsNotTested() {
        val dir = tmp.newFolder()
        file(dir, "a.dll", "new code")
        val tested = mapOf("a.dll" to listOf("sha1:00"))
        assertEquals(false, BuildCheck.tested(tested, listOf(entry(dir, "a.dll", "sha1"))) { File(dir, it) })
        assertEquals(false, BuildCheck.tested(tested, listOf(entry(dir, "a.dll", "md5"))) { File(dir, it) })
        assertEquals(false, BuildCheck.tested(tested, emptyList()) { null })
        assertNull(BuildCheck.tested(emptyMap(), emptyList()) { null })
    }

    @Test fun aGameInAFolderOfItsOwnLandsWhereThePortLooks() {
        val spec = DataSpec(mode = "shared", target = "x", include = listOf("**"), requiredFiles = listOf("data/main.pak"))
        val dir = tmp.newFolder()
        file(dir, "game/data/main.pak"); file(dir, "game/readme.txt"); file(dir, "support/unins.dat")
        assertEquals(setOf("data/main.pak", "readme.txt"), DataPlacer.planFiles(dir, spec, otherStore = true).files.map { it.second }.toSet())
        // Steam's own copies are taken as they always were.
        assertTrue("game/data/main.pak" in DataPlacer.planFiles(dir, spec).files.map { it.second })
    }

    @Test fun aCopyThatSeemsToLackFilesIsLookedForDeeper() {
        val spec = DataSpec(mode = "shared", target = "x", include = listOf("data/**"), requiredFiles = listOf("main.pak"))
        val dir = tmp.newFolder()
        file(dir, "game/data/main.pak")
        val plan = DataPlacer.planFiles(dir, spec)
        assertEquals(listOf("data/main.pak"), plan.files.map { it.second })
        assertEquals(emptyList<String>(), plan.missing)
        // Two of them: which one is meant would be a guess.
        file(dir, "other/data/main.pak")
        assertThrows(WrongBuildException::class.java) { DataPlacer.planFiles(dir, spec) }
    }

    @Test fun aBareFileNameSaysNothingAboutWhereTheGameIs() {
        val spec = DataSpec(mode = "shared", target = "x", include = listOf("**"), requiredFiles = listOf("stage.tbl"))
        val dir = tmp.newFolder()
        file(dir, "data/stage.tbl"); file(dir, "game.exe")
        assertEquals(setOf("data/stage.tbl", "game.exe"), DataPlacer.planFiles(dir, spec, otherStore = true).files.map { it.second }.toSet())
    }

    @Test fun aMissingFileStaysMissing() {
        val spec = DataSpec(mode = "shared", target = "x", include = listOf("**"), requiredFiles = listOf("data/a.pak", "data/b.pak"))
        val dir = tmp.newFolder()
        file(dir, "data/a.pak")
        assertEquals(listOf("data/b.pak"), DataPlacer.planFiles(dir, spec, otherStore = true).missing)
    }

    @Test fun unityDataIsFoundUnderAnotherName() {
        val dir = tmp.newFolder()
        file(dir, "game/Other_Data/globalgamemanagers"); file(dir, "game/Tools_Data/x.txt")
        assertEquals("Other_Data", BuildInspector.findDir(dir, "Game_Data")!!.name)
        file(dir, "Game_Data/globalgamemanagers")
        assertEquals("Game_Data", BuildInspector.findDir(dir, "Game_Data")!!.name)
        val two = tmp.newFolder()
        file(two, "A_Data/globalgamemanagers"); file(two, "B_Data/globalgamemanagers")
        assertNull(BuildInspector.findDir(two, "Game_Data"))
    }

    @Test fun testedCodeKeepsTheBadgeForAnotherStoresCopy() {
        val repo = RecipeRepository(recipes)
        val gog = LibraryGame(Store.GOG, "1", "Darkwood")
        fun verified() = repo.forGame(gog).first { it.id == "darkwood-unity" }.verified
        assertFalse(verified())
        repo.testedCode = { g, r -> g == gog && r.id == "darkwood-unity" }
        assertTrue(verified())
    }

    @Test fun recipesNameTestedFilesTheyUse() {
        val named = recipes.filter { it.tested.isNotEmpty() }
        assertTrue(named.size >= 13)
        for (r in named) for ((path, hashes) in r.tested) {
            assertTrue(r.id, hashes.isNotEmpty() && hashes.all { Regex("sha1:[0-9a-f]{40}").matches(it) })
            assertTrue("${r.id}: $path", r.unity != null || r.data.include.any { DataPlacer.globToRegex(it).matches(path) })
            r.unity?.let { u -> assertTrue("${r.id}: $path", path.startsWith(u.dataDir + "/") || u.il2cpp != null && path == "GameAssembly.dll") }
        }
    }

    @Test fun gamesThatCloseWithoutSteamGetItsRealAnswer() {
        val asks = recipes.filter { it.steamCheck != null }.map { it.id }
        // Only those that don't run without it: the others are told that Steam isn't there, and never ask again after 30 days.
        assertEquals(setOf("terraria-tmodloader", "monomoon-godot", "digseum-godot", "nodebuster-godot"), asks.toSet())
    }

    @Test fun portsSayWhichFilesTheyNeed() {
        fun needs(id: String) = dev.porthub.vault.LocalCheck.needs(recipes.single { it.id == id })
        assertEquals("You need the game's Linux version. PortHub looks for EtG_Data in it.", needs("etg-unity"))
        assertEquals("You need the game's Windows version. PortHub looks for Buckshot Roulette.exe in it.", needs("buckshot-roulette-godot"))
        assertNull(needs("sts2-launcher"))
    }
}
