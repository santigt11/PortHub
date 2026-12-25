package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TmodFolderTest {
    @get:Rule val temp = TemporaryFolder()
    private val dir by lazy { File(temp.root, "Mods") }
    private val mods by lazy { TmodFolder(dir) }

    private fun tmod(name: String, version: String): ByteArray = ByteArrayOutputStream().apply {
        fun text(s: String) { write(s.length); write(s.toByteArray()) }
        write("TMOD".toByteArray()); text("2026.7.1.0"); write(ByteArray(280)); text(name); text(version); write(ByteArray(50))
    }.toByteArray()

    private fun zip(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z -> files.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    @Test fun aNewModIsOnAndKeepsItsSwitchWhenReplaced() {
        assertEquals(listOf("Census"), mods.add(tmod("Census", "0.5").inputStream(), "renamed by a browser (1)"))
        assertEquals("[\"Census\"]", File(dir, "enabled.json").readText())
        mods.set("Census", false)
        mods.add(tmod("Census", "0.6").inputStream(), "Census")
        val m = mods.list().single()
        assertEquals("0.6", m.version)
        assertFalse(m.on)
    }

    @Test fun aWorkshopFolderGivesItsNewestVersion() {
        mods.add(zip("1/2026.7/Census.tmod" to tmod("Census", "3"), "1/2024.12/Census.tmod" to tmod("Census", "2"), "1/2022.5/Census.tmod" to tmod("Census", "1"), "1/workshop.json" to ByteArray(2)).inputStream(), "1")
        assertEquals("3", mods.list().single().version)
        assertThrows(IOException::class.java) { mods.add(zip("a.txt" to ByteArray(9)).inputStream(), "a") }
        assertThrows(IOException::class.java) { mods.add(ByteArray(900).inputStream(), "a") }
        assertFalse(File(dir, "porthub.part").exists())
    }

    @Test fun allOffAndBackOn() {
        mods.add(tmod("A", "1").inputStream(), ""); mods.add(tmod("B", "1").inputStream(), "")
        mods.set("B", false)
        mods.allOff()
        assertTrue(mods.list().none { it.on } && mods.canTurnBackOn())
        mods.backOn()
        assertEquals(listOf("A"), mods.list().filter { it.on }.map { it.id })
        assertFalse(mods.canTurnBackOn())
        assertThrows(IllegalArgumentException::class.java) { mods.set("../x", true) }
    }
}
