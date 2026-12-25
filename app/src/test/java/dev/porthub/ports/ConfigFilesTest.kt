package dev.porthub.ports

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ConfigFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val config by lazy { ConfigFiles(File(tmp.root, "kept")) }
    private fun file(name: String, bytes: ByteArray) = File(tmp.root, name).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
    private fun file(name: String, text: String) = file(name, text.toByteArray())

    @Test fun `an ini keeps everything but the changed value`() {
        val text = "; made by hand\r\n[Display]\r\niSize W=1920\r\n  Gamma = 1.0000  ; bright\r\nFull=True\r\nName=\"A b\"\r\nJoystick Look Up/Down=6\r\n[Other]\r\niSize W=5\r\nEmpty=\r\n"
        val f = file("a.ini", text)
        val c = config.read(f)!!
        assertEquals(listOf("1920", "1.0000", "True", "A b", "6", "5", ""), c.options.map { it.value })
        assertEquals("1.0000", c.value("Display/Gamma"))
        config.set(f, mapOf(listOf("Display", "iSize W") to "1280", listOf("Display", "Gamma") to "1.5", listOf("Display", "Full") to "false", listOf("Display", "Name") to "C"))
        assertEquals(text.replaceFirst("1920", "1280").replace("1.0000", "1.5").replace("True", "False").replace("A b", "C"), f.readText())
        assertTrue(config.changed(f))
        config.restore(f)
        assertEquals(text, f.readText())
        assertFalse(config.changed(f))
    }

    @Test fun `a wrong value or key changes nothing`() {
        val f = file("a.ini", "[A]\nW=1\nH=2\n")
        assertThrows(IllegalArgumentException::class.java) { config.set(f, mapOf(listOf("A", "W") to "3", listOf("A", "H") to "tall")) }
        assertThrows(java.io.IOException::class.java) { config.set(f, mapOf(listOf("A", "W") to "3", listOf("A", "X") to "4")) }
        assertEquals("[A]\nW=1\nH=2\n", f.readText())
        assertFalse(config.changed(f))
    }

    @Test fun `encodings stay`() {
        val latin = file("l.ini", "Name=caf\u00e9\nW=1\n".toByteArray(Charsets.ISO_8859_1))
        config.set(latin, mapOf(listOf("W") to "2"))
        assertArrayEquals("Name=caf\u00e9\nW=2\n".toByteArray(Charsets.ISO_8859_1), latin.readBytes())
        val wide = file("w.ini", "\uFEFF[S]\r\nW=1\r\n".toByteArray(Charsets.UTF_16LE))
        config.set(wide, mapOf(listOf("S", "W") to "2"))
        assertArrayEquals("\uFEFF[S]\r\nW=2\r\n".toByteArray(Charsets.UTF_16LE), wide.readBytes())
        assertNull(config.read(file("b.cfg", byteArrayOf(1, 0, 2, 61, 5))))
    }

    @Test fun `id Tech, JSON and sjson files`() {
        val doom = file("DoomConfig.cfg", "unbindall\nbind \"w\" \"_forward\"\nseta r_customWidth \"1280\"\nseta com_x \"\"\n")
        config.set(doom, mapOf(listOf("r_customWidth") to "1920"))
        assertEquals("unbindall\nbind \"w\" \"_forward\"\nseta r_customWidth \"1920\"\nseta com_x \"\"\n", doom.readText())
        val json = file("Settings.json", "{\"volume\":10,\"video\":{\"full\":true},\"none\":null}")
        config.set(json, mapOf(listOf("video", "full") to "false"))
        assertEquals("false", config.read(json)!!.value("video/full"))
        assertTrue("\"none\": null" in json.readText())
        assertEquals("1080", config.read(file("G.sjson", "{\n  Y = 1080\n  X = 1920\n}\n"))!!.value("Y"))
    }

    @Test fun `finds the files worth showing, and leaves repeated keys alone`() {
        val game = File(tmp.root, "game")
        file("game/System/Game.ini", "[Core]\nPaths=a\nPaths=b\nW=1\n")
        file("game/desktop.ini", "[X]\nA=1\n"); file("game/mods/m.ini", "A=1\n"); file("game/empty.cfg", "// nothing\n"); file("game/save.dat", "A=1\n")
        val named = file("else/Settings.json", "{\"a\":1}")
        val found = config.find(listOf(game), listOf(named, File(tmp.root, "gone.json")))
        assertEquals(listOf("Settings.json", "Game.ini"), found.map { it.file.name })
        assertEquals(listOf(listOf("Core", "W")), found.last().options.map { it.path })
    }

    @Test fun `a choice is recognised by its values`() {
        val o = ConfigOption("Resolution", "g/a.ini", listOf(ConfigChoice("720p", mapOf("V/W" to "1280", "V/H" to "720")), ConfigChoice("1080p", mapOf("V/W" to "1920", "V/H" to "1080"))))
        val f = file("g/a.ini", "[V]\nW=1920\nH=1080\n")
        assertEquals("1080p", config.read(f)!!.choice(o)!!.label)
        config.set(f, o.choices[0])
        assertEquals("720p", config.read(f)!!.choice(o)!!.label)
        config.set(f, mapOf(listOf("V", "H") to "700"))
        assertNull(config.read(f)!!.choice(o))
        assertTrue(config.read(f)!!.has(o))
    }
}
