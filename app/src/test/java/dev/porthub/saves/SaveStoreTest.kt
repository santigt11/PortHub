package dev.porthub.saves

import dev.porthub.bridge.SaveStore
import dev.porthub.ports.PortBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** The game's side of handing over saves. */
class SaveStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var root: File
    private lateinit var work: File
    private val store by lazy { SaveStore(root, work) }

    @Before fun folders() { root = tmp.newFolder("saves").canonicalFile; work = File(tmp.root, "work"); put("a.sav", "old a"); put("sub/b.sav", "old b") }

    private fun put(path: String, text: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun text(path: String) = File(root, path).takeIf { it.isFile }?.readText()
    private fun stamp(path: String) = SaveStore.stamp(File(root, path))
    private fun give(vararg files: Pair<String, String>, was: List<String> = files.map { stamp(it.first) }, hashes: List<String> = files.map { PortBridge.sha256(it.second.toByteArray()) }, free: () -> Unit = {}) =
        store.replace(files.map { it.first }.toTypedArray(), files.map { it.second.byteInputStream() }, hashes.toTypedArray(), LongArray(files.size) { 1_700_000_000_000 }, was.toTypedArray(), free)
    private fun untouched() {
        assertEquals("old a", text("a.sav")); assertEquals("old b", text("sub/b.sav"))
        assertEquals(setOf("a.sav", "sub/b.sav"), store.list().keys); assertEquals(listOf("lock"), work.list()!!.toList())
    }

    @Test fun listsReadsAndReplaces() {
        put("x.porthub-part", "half")
        assertEquals(setOf("a.sav", "sub/b.sav"), store.list().keys)
        val out = ByteArrayOutputStream(); store.read(arrayOf("sub/b.sav"), listOf(out)); assertEquals("old b", out.toString())
        give("sub/b.sav" to "new b", "new/c.sav" to "c")
        assertEquals("new b", text("sub/b.sav")); assertEquals("c", text("new/c.sav")); assertEquals("old a", text("a.sav"))
        assertEquals(1_700_000_000_000, File(root, "new/c.sav").lastModified()); assertEquals(listOf("lock"), work.list()!!.toList())
    }

    @Test fun nothingOutsideTheFolderCanBeReached() {
        File(tmp.root, "secret").writeText("s")
        for (bad in listOf("../secret", "sub/../../secret", "/etc/hosts", "", ".", "a//b", "..\\secret", "sub/", "x\u0000y")) {
            assertThrows(bad, IOException::class.java) { store.read(arrayOf(bad), listOf(ByteArrayOutputStream())) }
            assertThrows(bad, IOException::class.java) { give("a.sav" to "new", bad to "x", was = listOf(stamp("a.sav"), "-")) }
        }
        assertThrows(IOException::class.java) { give("a.sav" to "1", "A.SAV" to "2") }
        assertThrows(IOException::class.java) { give("a\nb" to "1") }
        assertEquals("s", File(tmp.root, "secret").readText()); untouched()
    }

    @Test fun aBadSetChangesNothing() {
        assertThrows(IOException::class.java) { give("a.sav" to "new", "sub/b.sav" to "new", hashes = listOf(PortBridge.sha256("new".toByteArray()), "00")) }
        untouched()
        assertThrows("played meanwhile", IOException::class.java) { give("a.sav" to "new", "sub/b.sav" to "new", was = listOf(stamp("a.sav"), "1:1")) }
        assertThrows("made meanwhile", IOException::class.java) { give("a.sav" to "new", was = listOf("-")) }
        assertThrows("opened meanwhile", IOException::class.java) { give("a.sav" to "new") { throw IOException("Quit the game first") } }
        untouched()
    }

    @Test fun aFailureHalfwayPutsEverythingBack() {
        // A file where the third save needs a folder.
        assertThrows(IOException::class.java) { give("a.sav" to "new", "c.sav" to "new", "a.sav/d.sav" to "new", was = listOf(stamp("a.sav"), "-", "-")) }
        untouched()
    }

    @Test fun aChangeThatWasCutOffIsUndone() {
        val time = File(root, "a.sav").lastModified()
        File(work, "old").mkdirs(); File(work, "old/0").writeText("old a")
        File(work, "journal").writeText("$time\ta.sav\n-1\tnew.sav\n-1\tnever.sav\n")
        put("a.sav", "new a"); put("new.sav", "new"); put("never.sav.porthub-part", "ha")
        store.recover()
        untouched(); assertEquals(time, File(root, "a.sav").lastModified()); assertNull(text("new.sav")); assertNull(text("never.sav.porthub-part"))
    }

    @Test fun aHugeFolderIsNotListed() {
        repeat(2001) { put("many/$it", "") }
        assertNull(store.list())
        assertFalse(File(tmp.root, "none").exists()); SaveStore(root, File(tmp.root, "none")).recover(); assertFalse(File(tmp.root, "none").exists())
    }

    @Test fun onlyFoldersThatHoldJustSavesAreHandedOver() {
        val all = dev.porthub.ports.RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
        fun line(id: String) = all.first { it.id == id }.let { PortBridge.saveProperty(it, it.saves?.let { s -> File("/x/" + s.target) }) }
        assertEquals("syncSaves=" + File("/x/PortHub/Enter the Gungeon/Saves").path + "\n", line("etg-unity"))
        assertEquals("", line("risk-of-rain-2-unity")); assertEquals("", line("hades2-macos"))
        assertTrue(all.filter { it.unity != null && it.saves != null }.count { line(it.id).isNotEmpty() } >= 8)
    }
}
