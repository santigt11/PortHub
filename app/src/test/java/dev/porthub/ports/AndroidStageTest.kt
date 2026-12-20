package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AndroidStageTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun file(root: File, rel: String, text: String = rel) =
        File(root, rel).apply { parentFile?.mkdirs(); writeText(text) }

    private fun stage(root: File, folder: String = "Game Folder"): File {
        val stage = AndroidStage.dir(root)
        val assets = AndroidStage.assets(stage, folder)
        file(assets, "bin/Data/Managed/Assembly-CSharp.dll", "dll")
        file(assets, "bin/Data/globalgamemanagers", "ggm")
        file(assets, "aa/one.bundle", "new-one")
        file(assets, "aa/sub/two.bundle", "new-two")
        file(assets, "BuildMetadata.json", "meta")
        file(stage, AndroidStage.REPORT, "{}")
        return stage
    }

    @Test fun doneRequiresPmusReportAndTheManagedAssembly() {
        val root = tmp.newFolder("shared")
        val stage = stage(root)
        val assets = AndroidStage.assets(stage, "Game Folder")
        assertTrue(AndroidStage.isDone(stage, assets))
        File(stage, AndroidStage.REPORT).delete()
        assertFalse(AndroidStage.isDone(stage, assets))
        File(stage, AndroidStage.REPORT).writeText("{}")
        File(assets, AndroidStage.ASSEMBLY).delete()
        assertFalse(AndroidStage.isDone(stage, assets))
    }

    @Test fun entriesExcludeBinAndAreSorted() {
        val assets = AndroidStage.assets(stage(tmp.newFolder("shared")), "Game Folder")
        assertEquals(listOf("BuildMetadata.json", "aa"), AndroidStage.entries(assets).map { it.name })
    }

    @Test fun movesStagedEntriesIntoStreamingAndLeavesBinForTheApk() {
        val root = tmp.newFolder("shared")
        val folder = "Game Folder"
        val stage = stage(root, folder)
        val assets = AndroidStage.assets(stage, folder)
        val dest = File(root, "$folder/StreamingAssets")
        // An older conversion's files and marker are replaced.
        file(dest, "aa/old.bundle", "old")
        file(dest, "aa/one.bundle", "old-one")
        File(dest, AndroidStage.MARKER).writeText("old-signature")
        var lastDone = 0L
        var lastTotal = 0L
        val moved = AndroidStage.moveInto(assets, dest, "sig") { done, total -> lastDone = done; lastTotal = total }
        assertEquals(2, moved)
        assertEquals("sig", File(dest, AndroidStage.MARKER).readText())
        assertEquals("new-one", File(dest, "aa/one.bundle").readText())
        assertEquals("new-two", File(dest, "aa/sub/two.bundle").readText())
        assertEquals("meta", File(dest, "BuildMetadata.json").readText())
        assertFalse(File(dest, "aa/old.bundle").exists())
        assertTrue(File(assets, "bin/Data/Managed/Assembly-CSharp.dll").isFile)
        assertEquals(lastDone, lastTotal)
        assertTrue(lastTotal > 0)
    }

    @Test fun movingAgainAfterAnInterruptionCompletesWithoutError() {
        val root = tmp.newFolder("shared")
        val folder = "Game Folder"
        val stage = stage(root, folder)
        val assets = AndroidStage.assets(stage, folder)
        val dest = File(root, "$folder/StreamingAssets")
        assertEquals(2, AndroidStage.moveInto(assets, dest, "sig"))
        // Second call: nothing left to move, marker is rewritten and it's still complete.
        assertEquals(0, AndroidStage.moveInto(assets, dest, "sig"))
        assertEquals("sig", File(dest, AndroidStage.MARKER).readText())
        assertTrue(File(dest, "aa/one.bundle").isFile)
        assertTrue(File(assets, "bin/Data/Managed/Assembly-CSharp.dll").isFile)
    }

    @Test fun cleanupRemovesTheStagingFolderOnly() {
        val root = tmp.newFolder("shared")
        val folder = "Game Folder"
        val stage = stage(root, folder)
        val dest = File(root, "$folder/StreamingAssets").apply { mkdirs() }
        file(dest, "keep.txt", "keep")
        AndroidStage.cleanup(root)
        assertFalse(stage.exists())
        assertTrue(File(dest, "keep.txt").isFile)
    }
}
