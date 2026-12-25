package dev.porthub.builds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DotNetFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `reads what an assembly uses`() {
        assertEquals(Assembly(setOf("mscorlib", "FNA"), setOf("steam_api"), mixed = false), read(assembly(listOf("mscorlib", "FNA"), listOf("steam_api"))))
        assertEquals("64-bit", setOf("FNA"), read(assembly(listOf("FNA"), wide = true))!!.uses)
        for (other in listOf(ByteArray(0), ByteArray(5000), "MZ".toByteArray() + ByteArray(5000), assembly(listOf("FNA")).copyOf(700))) assertNull(read(other))
    }

    @Test fun `tells the frameworks apart`() {
        assertEquals(GameFramework.FNA, framework("Game.exe" to listOf("mscorlib", "FNA")))
        assertEquals(GameFramework.XNA, framework("Game.exe" to listOf("Microsoft.Xna.Framework.Game")))
        assertEquals("FNA under XNA's names", GameFramework.FNA, framework("Game.exe" to listOf("Microsoft.Xna.Framework"), "FNA.dll" to emptyList()))
        assertEquals(GameFramework.MONOGAME, framework("Game.exe" to listOf("MonoGame.Framework"), "MonoGame.Framework.dll" to listOf("System.Runtime")))
        assertEquals(GameFramework.MONOGAME_DIRECTX, framework("Game.exe" to listOf("MonoGame.Framework"), "MonoGame.Framework.dll" to listOf("SharpDX.DXGI")))
        assertEquals("a small starter", GameFramework.MONOGAME, framework("Game.exe" to null, "Game.dll" to listOf("MonoGame.Framework")))
        assertEquals("a tool next to the game", GameFramework.FNA, framework("Editor.exe" to listOf("Microsoft.Xna.Framework"), "Game.exe" to listOf("FNA")))
        // Not known, so nothing is refused for it.
        assertNull(framework("Game.exe" to null))
        assertNull(framework("Game.exe" to listOf("mscorlib"), "Library.dll" to listOf("Microsoft.Xna.Framework")))
    }

    @Test fun `refuses only what works on Windows alone`() {
        fun check(f: GameFramework?) = BuildCheck.requirePortable(BuildInspection(emptySet(), framework = f), "Some Game")
        check(null); check(GameFramework.FNA); check(GameFramework.MONOGAME)
        val e = assertThrows(WrongBuildException::class.java) { check(GameFramework.XNA) }
        assertTrue(e.message, "Microsoft's XNA, which only works on Windows" in e.message!!)
        assertThrows(WrongBuildException::class.java) { check(GameFramework.MONOGAME_DIRECTX) }
    }

    /** Games on this PC, when DOTNET_GAMES lists their folders as path=FNA and so on, one per line of that file. */
    @Test fun `agrees about real games`() {
        val list = System.getenv("DOTNET_GAMES")?.let(::File)?.takeIf { it.isFile }
        assumeTrue(list != null)
        val games = list!!.readLines().filter { it.isNotBlank() }.map { it.substringBeforeLast('=') to it.substringAfterLast('=') }
        assertTrue(games.isNotEmpty())
        for ((path, want) in games) assertEquals(path, want, DotNetFile.framework(File(path))?.name ?: "none")
    }

    private fun framework(vararg files: Pair<String, List<String>?>): GameFramework? {
        val dir = tmp.newFolder()
        for ((name, uses) in files) File(dir, name).writeBytes(if (uses == null) ByteArray(5000) else assembly(uses))
        return DotNetFile.framework(dir)
    }

    private fun read(b: ByteArray) = DotNetFile.read(tmp.newFile().apply { writeBytes(b) })

    companion object {
        /** The smallest file with the tables that are read: a program with one section, holding the .NET header and metadata. */
        fun assembly(uses: List<String>, native: List<String> = emptyList(), wide: Boolean = false): ByteArray {
            val strings = ByteArrayOutputStream().apply { write(0) }
            fun string(s: String) = strings.size().also { strings.write(s.toByteArray()); strings.write(0) }
            val rows = ByteBuffer.allocate(1000).order(ByteOrder.LITTLE_ENDIAN)
            val module = string("module")
            rows.putShort(0).putShort(module.toShort()).putShort(0).putShort(0).putShort(0)
            native.forEach { rows.putShort(string(it).toShort()) }
            uses.forEach { rows.putLong(4).putInt(0).putShort(0).putShort(string(it).toShort()).putShort(0).putShort(0) }
            val counts = listOf(0 to 1, 26 to native.size, 35 to uses.size).filter { it.second > 0 }
            val tables = ByteBuffer.allocate(24 + counts.size * 4 + rows.position()).order(ByteOrder.LITTLE_ENDIAN)
            tables.putLong(8, counts.sumOf { 1L shl it.first })
            tables.position(24)
            counts.forEach { tables.putInt(it.second) }
            tables.put(rows.array(), 0, rows.position())
            val meta = ByteBuffer.allocate(4000).order(ByteOrder.LITTLE_ENDIAN)
            meta.putInt(0x424A5342).putInt(0).putInt(0).putInt(4).put("v4\u0000\u0000".toByteArray()).putShort(0).putShort(2)
            val start = meta.position() + 12 + 20
            meta.putInt(start).putInt(tables.capacity()).put("#~\u0000\u0000".toByteArray())
            meta.putInt(start + tables.capacity()).putInt(strings.size()).put("#Strings\u0000\u0000\u0000\u0000".toByteArray())
            meta.put(tables.array()).put(strings.toByteArray())
            val out = ByteBuffer.allocate(0x200 + 72 + 4000).order(ByteOrder.LITTLE_ENDIAN)
            out.putShort(0, 0x5A4D).putInt(0x3C, 0x80).putInt(0x80, 0x4550).putShort(0x86, 1)
            val size = if (wide) 240 else 224
            out.putShort(0x94, size.toShort()).putShort(0x98, if (wide) 0x20B else 0x10B)
            out.putInt(0x98 + (if (wide) 112 else 96) + 14 * 8, 0x2000)
            val section = 0x98 + size
            out.putInt(section + 8, 4072).putInt(section + 12, 0x2000).putInt(section + 16, 4072).putInt(section + 20, 0x200)
            out.putInt(0x200 + 8, 0x2000 + 72).putInt(0x200 + 12, meta.position()).putInt(0x200 + 16, 1)
            out.position(0x200 + 72)
            out.put(meta.array(), 0, meta.position())
            return out.array()
        }
    }
}
