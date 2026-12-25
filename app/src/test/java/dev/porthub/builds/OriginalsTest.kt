package dev.porthub.builds

import dev.porthub.store.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** A copy is compared with what the stores shipped. */
class OriginalsTest {
    private val copy = mapOf("Game.exe" to "program", "data/main.pak" to "0123456789", "readme.txt" to "hello", "options.ini" to "fullscreen=1")

    private fun hex(kind: String, s: String) = MessageDigest.getInstance(kind).digest(s.toByteArray()).hex()
    private fun steam(files: Map<String, String>, folder: String = "", version: String? = null) = OriginalList(
        Store.STEAM, version, files.entries.associate { (p, t) -> (folder + p).lowercase() to listOf(Original(t.length.toLong(), hex("SHA-1", t))) },
    )
    /** As GOG lists them: an MD5 for every four bytes. */
    private fun gog(files: Map<String, String>, version: String) = OriginalList(
        Store.GOG, version, files.entries.associate { (p, t) -> p.lowercase() to listOf(Original(t.length.toLong(), pieces = t.chunked(4).map { Piece(it.length.toLong(), hex("MD5", it)) })) },
    )
    private fun compare(files: Map<String, String>, vararg lists: OriginalList) =
        Originals.compare(files.mapValues { it.value.length.toLong() }, lists.toList(), { files.getValue(it).byteInputStream() })

    @Test fun `an untouched copy is the original, whatever the player set in its settings`() {
        val r = compare(copy, steam(copy + ("options.ini" to "fullscreen=0")))!!
        assertTrue(r.same)
        assertEquals(3, r.checked)
    }

    @Test fun `GOG's parts name the version`() {
        val old = copy + ("Game.exe" to "older program")
        assertEquals("1.0", compare(old, gog(copy, "1.1"), gog(old, "1.0"))!!.version)
        assertEquals("1.1", compare(copy, gog(copy, "1.1"), gog(old, "1.0"))!!.version)
        assertEquals(listOf("data/main.pak"), compare(copy + ("data/main.pak" to "01234567xx"), gog(copy, "1.1"))!!.changed)
    }

    @Test fun `changed and added files are named`() {
        // Same size, other content; another size; and a program no store shipped. Other files a player adds don't matter.
        val r = compare(copy + mapOf("Game.exe" to "pr0gram", "readme.txt" to "hi", "winmm.dll" to "x", "my notes.txt" to "x"), steam(copy))!!
        assertEquals(listOf("Game.exe", "readme.txt"), r.changed)
        assertEquals(listOf("winmm.dll"), r.added)
        assertNull(r.version)
    }

    @Test fun `what an installer leaves isn't a change`() =
        assertTrue(compare(copy + mapOf("unins000.exe" to "x", "goggame-123.dll" to "x"), gog(copy, "1.0"))!!.same)

    @Test fun `the store may keep the game a folder deeper`() = assertTrue(compare(copy, steam(copy, folder = "windows/"))!!.same)

    @Test fun `a list of something else says nothing`() {
        assertNull(compare(copy, steam(mapOf("other.exe" to "x", "readme.txt" to "hello"))))
        assertNull(compare(copy))
        assertNull(compare(copy, OriginalList(Store.GOG, "1", mapOf("game.exe" to listOf(Original(7)), "data/main.pak" to listOf(Original(10))))))
    }

    @Test fun `PortHub's own lists can all be read`() {
        val all = File("src/main/assets/originals").listFiles()!!
        assertTrue(all.size > 20)
        all.forEach { f -> assertTrue(f.name, Originals.parse(f.readText()).files.values.all { o -> o.all { it.sha1!!.length == 20 && it.size > 0 } }) }
        val bone = Originals.parse(File("src/main/assets/originals/1944570.txt").readText()).files.getValue("data.win").map { it.sha1 }
        assertTrue("60b0bfd371cd384d70fb" in bone && "b3ec1d719f9382e1c1b2" in bone)
    }
}
