package dev.porthub.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FoldersTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file(path: String) = File(tmp.root, path).apply { parentFile!!.mkdirs(); writeText("x") }
    private fun walk(root: File) = ArrayList<String>().also { out -> Folders.walk(root, { _, at, _ -> out += at }) {} }

    @Test fun `lists folders and zips, not other or hidden files`() {
        file("b/x"); file("A/x"); file(".secret/x"); file("game.ZIP"); file("notes.txt")
        val all = Folders.list(tmp.root.path, true)
        assertEquals(listOf("A", "b"), all.folders.map { it.name })
        assertEquals(listOf("game.ZIP"), all.zips.map { it.name })
        assertTrue(all.readable)
        assertTrue(Folders.list(tmp.root.path, false).zips.isEmpty())
    }

    @Test fun `says when a folder can't be read`() = assertFalse(Folders.list(File(tmp.root, "gone").path, true).readable)

    @Test fun `walks every folder with its path`() {
        file("game.exe"); file("Data/a.pak"); file("Data/more/b.pak")
        assertEquals(setOf("game.exe", "Data/a.pak", "Data/more/b.pak"), walk(tmp.root).toSet())
    }

    @Test fun `a folder that's gone is reported`() { assertThrows(SourceGoneException::class.java) { walk(File(tmp.root, "gone")) } }

    @Test fun `stops at folders that go too deep`() {
        file((0..LocalCheck.MAX_DEPTH + 1).joinToString("/") { "d" } + "/x")
        assertThrows(java.io.IOException::class.java) { walk(tmp.root) }
    }
}
