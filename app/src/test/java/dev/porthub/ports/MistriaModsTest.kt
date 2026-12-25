package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MistriaModsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir by lazy { File(tmp.root, "Mods") }

    private fun add(name: String, vararg files: Pair<String, String>): List<String> {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z -> files.forEach { (path, text) -> z.putNextEntry(ZipEntry(path)); z.write(text.toByteArray()); z.closeEntry() } }
        return ModFolder(dir).add(ByteArrayInputStream(bytes.toByteArray()), name)
    }

    @Test fun findsModsHoweverTheyWerePacked() {
        assertEquals(listOf("Loose"), add("Loose", "manifest.toml" to "name = \"Loose One\"\nversion = '1.2' # new\nauthor = \"Me\"\n[more]\nname = \"no\"", "gml/a.gml" to "x"))
        assertEquals(listOf("a", "b"), add("Pack", "Pack/a/manifest.json" to "{\"name\":\"A\"}", "Pack/b/manifest.toml" to "name = \"B\"", "__MACOSX/a/manifest.json" to ""))
        assertEquals(listOf("A  ", "B  ", "Loose One 1.2 Me"), ModFolder(dir).list().map { "${it.name} ${it.version} ${it.author}" })
    }

    @Test fun aNewCopyReplacesTheOldOneEvenWhenOff() {
        add("M", "manifest.json" to "{}", "old.txt" to "1")
        val before = MistriaMods.signature(dir)
        ModFolder(dir).set("M", false)
        add("M", "manifest.json" to "{\"version\":\"2\"}")
        assertEquals(listOf("2" to true), ModFolder(dir).list().map { it.version to it.on })
        assertFalse(File(dir, "M/old.txt").exists())
        assertNotEquals(before, MistriaMods.signature(dir))
    }

    @Test fun refusesOtherZipsAndPathsThatLeadOut() {
        assertThrows(IOException::class.java) { add("x", "readme.txt" to "hi") }
        assertThrows(IOException::class.java) { add("x", "../../evil/manifest.json" to "{}") }
        assertEquals(emptyList<Mod>(), ModFolder(dir).list())
    }
}
