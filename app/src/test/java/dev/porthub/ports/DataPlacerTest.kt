package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class DataPlacerTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun file(root: File, rel: String, text: String = rel) =
        File(root, rel).apply { parentFile.mkdirs(); writeText(text) }

    @Test fun rootMarkerUsesTheShallowestFolderThatHoldsIt() {
        val dl = tmp.newFolder("download")
        file(dl, "DOSBox/dosbox.exe")
        file(dl, "XCOM/GEODATA/WORLD.DAT")
        file(dl, "XCOM/MAPS/AVENGER.MAP")
        file(dl, "XCOM/extra/GEODATA/decoy.dat") // deeper match must lose
        val plan = DataPlacer.planFiles(dl, DataSpec(mode = "shared", target = "openxcom/UFO", rootMarker = "geodata"))
        assertEquals(
            listOf("GEODATA/WORLD.DAT", "MAPS/AVENGER.MAP", "extra/GEODATA/decoy.dat"),
            plan.files.map { it.second }.sorted(),
        )
        assertTrue(plan.missing.isEmpty())
    }

    @Test fun aMissingRootMarkerIsReportedAndNothingIsCopied() {
        val dl = tmp.newFolder("download")
        file(dl, "game.exe")
        val plan = DataPlacer.planFiles(dl, DataSpec(mode = "shared", target = "x", rootMarker = "GEODATA"))
        assertTrue(plan.files.isEmpty())
        assertEquals(listOf("GEODATA"), plan.missing)
    }

    @Test fun withoutAMarkerPathsStayRelativeToTheDownload() {
        val dl = tmp.newFolder("download")
        file(dl, "base/pak000.pk4")
        file(dl, "q4base/pak001.pk4")
        val plan = DataPlacer.planFiles(dl, DataSpec(mode = "shared", target = "diii4a", include = listOf("base/**")))
        assertEquals(listOf("base/pak000.pk4"), plan.files.map { it.second })
    }

    @Test fun theFilesAPortLooksForAreCopiedLast() {
        val files = listOf("game.x86_64", "data/a", "data/game.x86_64", "data/b").map { File(it) to it }
        assertEquals(
            listOf("data/a", "data/b", "game.x86_64", "data/game.x86_64"),
            DataPlacer.requiredLast(files, listOf("Game.x86_64")).map { it.second },
        )
    }

    @Test fun leftoversAreRemovedAndWhatThePortNeedsStays() {
        val dest = tmp.newFolder("GameFiles")
        listOf("Stardew Valley.dll", "SkiaSharp.dll", "notes.txt", "Content/a.xnb", "Content/b.dll").forEach { file(dest, it) }
        DataPlacer.removeLeftovers(
            dest, DataSpec(mode = "shared", target = "x", include = listOf("Content/**", "Stardew Valley.dll"), remove = listOf("*.dll")),
        )
        assertEquals(
            listOf("Content/a.xnb", "Content/b.dll", "Stardew Valley.dll", "notes.txt"),
            dest.walkTopDown().filter { it.isFile }.map { it.relativeTo(dest).invariantSeparatorsPath }.sorted().toList(),
        )
    }

    @Test fun defaultsAreAddedOnceAndThePlayersOwnFileStays() {
        val dest = tmp.newFolder("doom3")
        val spec = DataSpec(mode = "shared", target = "x", defaults = mapOf("base/DoomConfig.cfg" to listOf("bind \"JOY1\" \"_moveup\"", "b")))
        DataPlacer.writeDefaults(dest, spec)
        val cfg = File(dest, "base/DoomConfig.cfg")
        assertEquals("bind \"JOY1\" \"_moveup\"\nb\n", cfg.readText())
        cfg.writeText("the player's")
        DataPlacer.writeDefaults(dest, spec)
        assertEquals("the player's", cfg.readText())
    }

    @Test fun defaultsCannotLeaveTheGamesFolder() {
        val dest = tmp.newFolder("game")
        val spec = DataSpec(mode = "shared", target = "x", defaults = mapOf("../out.cfg" to listOf("a")))
        assertTrue(runCatching { DataPlacer.writeDefaults(dest, spec) }.isFailure)
        assertFalse(File(dest.parentFile, "out.cfg").exists())
    }

    /** A default the copy also brings would never be written. */
    @Test fun noRecipeCopiesAFileItHasADefaultFor() {
        val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
        for (r in recipes) for (rel in r.data.defaults.keys) {
            assertTrue("${r.id}: defaults need a fixed folder", r.data.mode == "shared" || r.data.mode == "stage")
            assertTrue("${r.id}: $rel is copied too", r.data.include.none { DataPlacer.globToRegex(it).matches(rel) } || r.data.exclude.any { DataPlacer.globToRegex(it).matches(rel) })
        }
        assertTrue(recipes.single { it.id == "idtech4a-doom3" }.data.defaults.isNotEmpty())
    }

    @Test fun writeZipKeepsRelativePathsAndLeavesNoPartFile() {
        val dl = tmp.newFolder("download")
        file(dl, "REPO_Data/globalgamemanagers", "ggm")
        file(dl, "REPO_Data/StreamingAssets/a.bundle", "bundle")
        file(dl, "REPO.exe")
        val plan = DataPlacer.planFiles(dl, DataSpec(mode = "stage", target = "PortHub/REPO", include = listOf("REPO_Data/**")))
        val out = File(tmp.newFolder("out"), "REPO_Data.zip")
        var last = 0L
        DataPlacer.writeZip(plan, out) { last = it }
        assertEquals(plan.totalBytes, last)
        assertFalse(File(out.parentFile, "REPO_Data.zip.part").exists())
        ZipFile(out).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.sorted().toList()
            assertEquals(listOf("REPO_Data/StreamingAssets/a.bundle", "REPO_Data/globalgamemanagers"), names)
            assertEquals("ggm", zip.getInputStream(zip.getEntry("REPO_Data/globalgamemanagers")).readBytes().decodeToString())
        }
    }

    @Test fun excludedFilesAreLeftOut() {
        val dl = tmp.newFolder("download")
        listOf("models/models.txt", "models/models.cache", "data/intro.ogv", "barony.exe").forEach { file(dl, it) }
        val spec = DataSpec(mode = "stage", target = "x", include = listOf("models/**", "data/**"), exclude = listOf("**/models.cache", "**/*.ogv"))
        assertEquals(listOf("models/models.txt"), DataPlacer.planFiles(dl, spec).files.map { it.second })
    }

    @Test fun onlyOwnedDlcIsListed() {
        val spec = OwnedDlcSpec("dlc.unlock", listOf("format=1"), mapOf(1 to "first", 2 to "second"))
        assertEquals("format=1\nsecond\n", spec.text(setOf(2, 99)))
        assertEquals(null, spec.text(setOf(99)))
    }

    @Test fun theStorageADownloadIsOn() {
        assertEquals("/storage/1234-ABCD", DataPlacer.storageOf("/storage/1234-ABCD/Android/data/dev.porthub/files/steam/1"))
        assertEquals("/storage/emulated/0", DataPlacer.storageOf("/storage/emulated/0/Android/data/dev.porthub/files/steam/1"))
        assertEquals(null, DataPlacer.storageOf("/data/user/0/dev.porthub/files/steam/1"))
    }
}
