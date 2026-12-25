package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModFolderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir by lazy { File(tmp.root, "Mods").apply { mkdirs() } }
    private val mods by lazy { ModFolder(dir) }

    private fun mod(id: String, manifest: String, config: String? = null) = File(dir, id).apply {
        mkdirs(); File(this, "manifest.json").writeText(manifest); config?.let { File(this, "config.json").writeText(it) }
    }

    @Test fun `lists mods, also in groups, and reads loose JSON`() {
        mod("Backup", "\uFEFF{ // made by hand\n \"Name\": \"Save Backup\", \"Version\": \"4.1\", \"Author\": \"SMAPI\", }")
        mod("group/Inner", "{\"name\":\"Inner\"}")
        mod("Broken", "{nope")
        mod(".Hidden", "{\"name\":\"Hidden\"}")
        assertEquals(listOf("Broken", "group/Inner", "Backup"), mods.list().map { it.id })
        assertEquals("Save Backup 4.1 SMAPI", mods.list().last().let { "${it.name} ${it.version} ${it.author}" })
    }

    @Test fun `a mod may name its manifest after its folder`() {
        File(dir, "Fit").mkdirs()
        File(dir, "Fit/Fit.json").writeText("{\"name\":\"Disclaimer Fit\",\"version\":\"1.0.0\"}")
        File(dir, "NotAMod").mkdirs()
        File(dir, "NotAMod/other.json").writeText("{}")
        assertEquals(listOf("Disclaimer Fit 1.0.0"), mods.list().map { "${it.name} ${it.version}" })
    }

    @Test fun `off moves the mod out of the loader's folder and back, options and all`() {
        mod("a/B", "{\"name\":\"B\"}", "{\"Speed\": 2}")
        mods.set("a/B", false)
        assertFalse(File(dir, "a/B").exists())
        assertTrue(mods.isOff("a/B"))
        mods.setOption("a/B", mods.list().single().options.single(), "3")
        assertFalse(mods.list().single().on)
        mods.set("a/B", true)
        assertEquals("3", mods.list().single().options.single().value)
        assertTrue(mods.list().single().on)
    }

    @Test fun `an option changes alone and can be put back`() {
        val f = File(mod("M", "{\"name\":\"M\"}", "{\"On\": true, \"Scale\": 1.5, \"Keys\": {\"OpenMenu\": \"F5\"}, \"List\": [1, 2], \"None\": null}"), "config.json")
        val before = f.readText()
        val o = mods.list().single().options
        assertEquals(listOf("On", "Scale", "Keys › Open Menu"), o.map { it.name })
        mods.setOption("M", o[2], "F6")
        mods.setOption("M", o[0], "false")
        assertEquals(listOf("false", "1.5", "F6"), mods.list().single().options.map { it.value })
        assertTrue("\"List\"" in f.readText() && "\"None\": null" in f.readText())
        assertTrue(mods.changed("M"))
        mods.restore("M")
        assertEquals(before, f.readText())
        assertFalse(mods.changed("M"))
    }

    @Test fun `values that don't fit and paths that lead out are refused`() {
        mod("M", "{}", "{\"Count\": 3}")
        val count = mods.list().single().options.single()
        assertThrows(IllegalArgumentException::class.java) { mods.setOption("M", count, "3.5") }
        assertThrows(IllegalArgumentException::class.java) { mods.set("../M", false) }
        assertThrows(IllegalArgumentException::class.java) { mods.folder("a//b") }
    }

    private fun zip(vararg files: Pair<String, String>) = java.io.ByteArrayOutputStream().also { b ->
        java.util.zip.ZipOutputStream(b).use { z -> files.forEach { (path, text) -> z.putNextEntry(java.util.zip.ZipEntry(path)); z.write(text.toByteArray()) } }
    }.toByteArray().inputStream()

    @Test fun `says what a mod lacks`() {
        mod("CP", """{"Name": "Content Patcher", "UniqueID": "Pathos.CP"}""")
        mod("Pack", """{"Name": "Pack", "UniqueID": "me.pack", "ContentPackFor": {"UniqueID": "pathos.cp"}, "Dependencies": [{"UniqueID": "x.maybe", "IsRequired": false}]}""")
        mod("Needy", """{"name": "Needy", "id": "needy", "dependencies": ["gone"]}""")
        fun problems() = ModFolder(dir).list().associate { it.name to it.problem }
        assertEquals(mapOf("Content Patcher" to null, "Needy" to "Needs gone, which isn't here.", "Pack" to null), problems())
        ModFolder(dir).set("CP", false)
        assertEquals("Needs Content Patcher, which is off.", problems()["Pack"])
        mod("Pack 2", """{"Name": "Copy", "UniqueID": "me.pack"}""")
        assertEquals("This mod is here twice. Turn one of them off.", problems()["Copy"])
        ModFolder(dir).set("Pack", false)
        assertEquals(null, problems()["Copy"])
        assertEquals(null, problems()["Pack"])
    }

    @Test fun `all mods go off, and only those come back`() {
        mod("a", "{}"); mod("group/b", "{}"); mod("c", "{}")
        val f = ModFolder(dir)
        f.set("c", false)
        f.allOff()
        assertEquals(listOf("a" to false, "group/b" to false, "c" to false), f.list().sortedBy { it.id == "c" }.map { it.id to it.on })
        assertTrue(f.canTurnBackOn())
        f.allOff()
        f.backOn()
        assertEquals(setOf("a", "group/b"), f.list().filter { it.on }.map { it.id }.toSet())
        assertFalse(f.canTurnBackOn())
    }

    @Test fun `a newer copy keeps the options, wherever the old one was`() {
        mod("Old name", """{"id": "m", "version": "1"}""", """{"x": 1}""")
        val f = ModFolder(dir)
        f.set("Old name", false)
        assertEquals(listOf("New"), f.add(zip("New/manifest.json" to """{"id": "m", "version": "2"}"""), "file"))
        val only = f.list().single()
        assertEquals(listOf("New", "2", true, "1"), listOf(only.id, only.version, only.on, only.options.single().value))
    }
}
