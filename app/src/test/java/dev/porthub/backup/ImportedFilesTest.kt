package dev.porthub.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InputStream

class ImportedFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun add(name: String?, text: String) = ImportedFiles.add(tmp.root.resolve("imported"), name, text.byteInputStream())

    @Test fun aNameWithFoldersStaysInTheFolder() {
        for (name in listOf("../../shared_prefs/x.xml", "..\\x.xml", "/data/x.xml")) assertEquals("x.xml", ImportedFiles.safeName(name))
        assertEquals(tmp.root.resolve("imported/x.z64"), add("../x.z64", "a"))
    }

    @Test fun aNameWithNothingUsableGetsOne() {
        for (name in listOf(null, "", "..", ".", "a/")) assertEquals("game.bin", ImportedFiles.safeName(name))
        assertEquals("game.z64", ImportedFiles.safeName(".z64"))
        assertEquals("Zelda (USA).z64", ImportedFiles.safeName("Zelda (USA).z64"))
        assertTrue(ImportedFiles.safeName("x".repeat(400) + ".z64").let { it.length < 100 && it.endsWith(".z64") })
    }

    @Test fun anotherFileOfTheSameNameIsKept() {
        val first = add("rom.z64", "one")
        val second = add("rom.z64", "two")
        assertEquals("one", first.readText())
        assertEquals("two", second.readText())
        assertEquals("rom", Backups.cleanTitle(second.nameWithoutExtension))
        assertEquals("picking it again adds nothing", second, add("rom.z64", "two"))
        assertEquals(2, tmp.root.resolve("imported").list()!!.size)
    }

    @Test fun aCopyThatStopsLeavesNothing() {
        val broken = object : InputStream() { override fun read(): Int = throw IOException("gone") }
        assertTrue(runCatching { ImportedFiles.add(tmp.root, "rom.z64", broken) }.isFailure)
        assertEquals(0, tmp.root.list()!!.size)
    }

    @Test fun aFolderHoldsOnlyWhatIsInIt() {
        assertTrue(ImportedFiles.inside("/s/Games/a.iso", "/s/Games"))
        assertTrue(ImportedFiles.inside("/s/Games/a.iso", "/s/Games/"))
        assertFalse(ImportedFiles.inside("/s/Games2/a.iso", "/s/Games"))
    }
}
