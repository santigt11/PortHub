package dev.porthub.builds

import dev.porthub.vault.Listing
import dev.porthub.vault.SourceFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GameMakerFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `tells bytecode from a compiled game`() {
        val vm = GameMakerFile.read(file(data("Some Game", true)))!!
        assertEquals(GameMakerBuild("Some Game", "2.0.0.0", 17, compiled = false), vm)
        assertEquals(true, GameMakerFile.read(file(data("Some Game", false)))!!.compiled)
        assertEquals("an empty part", true, GameMakerFile.read(file(data("Some Game", null)))!!.compiled)
        // Cut off before the code: not known, so nothing is refused for it.
        assertNull(GameMakerFile.read(file(data("Some Game", true).copyOf(160)))!!.compiled)
        for (other in listOf(ByteArray(0), ByteArray(300), "FORMxxxxTEXT and more".toByteArray())) assertNull(GameMakerFile.read(file(other)))
    }

    @Test fun `a runner refuses a compiled game and says why`() {
        val dir = tmp.newFolder()
        File(dir, "data.win").writeBytes(data("Some Game", false))
        val e = assertThrows(WrongBuildException::class.java) { BuildCheck.requireBytecode(BuildInspector.inspect(dir), "Some Game") }
        assertTrue(e.message, "YYC" in e.message!!)
        File(dir, "data.win").writeBytes(data("Some Game", true))
        BuildCheck.requireBytecode(BuildInspector.inspect(dir), "Some Game")
        BuildCheck.requireBytecode(BuildInspector.inspect(tmp.newFolder()), "Some Game")
    }

    @Test fun `reads a picked file forwards without opening it again`() {
        val content = ByteArray(200_000) { (it * 31).toByte() }
        var opened = 0
        val listing = Listing(emptyList(), { opened++; ByteArrayInputStream(content) })
        val f = SourceFile("a", content.size.toLong(), 0)
        fun same(at: Int, n: Int) = assertArrayEquals(content.copyOfRange(at, minOf(content.size, at + n)), listing.read(f, at.toLong(), n))
        same(0, 128); same(128, 8); same(150_000, 8); same(199_990, 100)
        assertEquals(1, opened)
        same(5, 10); same(SourceFile("b", 1, 0).size.toInt() + 20, 4)
        assertEquals(2, opened)
        assertEquals(0, listing.read(f, 900_000, 4).size)
        same(0, 4)
        listing.close()
    }

    /** Games on this PC, when GAMEMAKER_GAMES lists their data.win files as path=vm or path=yyc, one per line of that file. */
    @Test fun `agrees about real games`() {
        val list = System.getenv("GAMEMAKER_GAMES")?.let(::File)?.takeIf { it.isFile }
        assumeTrue(list != null)
        for (line in list!!.readLines().filter { '=' in it }) {
            val b = GameMakerFile.read(File(line.substringBeforeLast('=')))
            assertEquals(line, line.endsWith("=yyc"), b!!.compiled)
            println("$b")
        }
    }

    private fun file(bytes: ByteArray) = tmp.newFile().apply { writeBytes(bytes) }

    companion object {
        /** A made-up data.win. [code]: its code is in it, or null for an empty part of that name. */
        fun data(title: String, code: Boolean?): ByteArray {
            val out = ByteArrayOutputStream()
            fun part(name: String, content: ByteArray) {
                out.write(name.toByteArray()); out.write(int(content.size)); out.write(content)
            }
            val head = ByteBuffer.allocate(132).order(ByteOrder.LITTLE_ENDIAN).put(1, 17.toByte()).putInt(44, 2)
            val between = 8 + 40 + when (code) { true -> 8 + 24; null -> 8; false -> 0 }
            head.putInt(100, 8 + 8 + 132 + between + 8 + 4)
            part("GEN8", head.array())
            part("SPRT", ByteArray(40))
            if (code != false) part("CODE", ByteArray(if (code == true) 24 else 0))
            part("STRG", int(title.length) + title.toByteArray())
            return "FORM".toByteArray() + int(out.size()) + out.toByteArray()
        }

        private fun int(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    }
}
