package dev.porthub.ports

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileCopyTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test fun copiesSmallLargeAndEmptyFiles() {
        val dir = tmp.newFolder("copy")
        for (size in listOf(0, 37, 3 shl 20)) {
            val from = tmp.newFile("from-$size").apply { writeBytes(ByteArray(size) { (it * 31 + 7).toByte() }) }
            val to = java.io.File(dir, "sub/to-$size")
            to.parentFile?.mkdirs()
            copyFileFast(from, to)
            assertArrayEquals(from.readBytes(), to.readBytes())
            assertEquals(from.length(), to.length())
        }
    }

    @Test fun overwritesAnExistingLongerFile() {
        val from = tmp.newFile("from").apply { writeText("short") }
        val to = tmp.newFile("to").apply { writeText("a much longer previous file") }
        copyFileFast(from, to)
        assertEquals("short", to.readText())
    }

    @Test fun linkFallsBackWhenThePlatformCannotLink() {
        val from = tmp.newFile("from").apply { writeText("data") }
        val to = java.io.File(tmp.root, "link/to")
        // Host JVM either throws the android.jar stub or returns without creating the link: both mean "copy".
        if (!linkFileFast(from, to)) {
            assertFalse(to.exists())
            copyFileFast(from, to)
        }
        assertTrue(to.exists())
        assertEquals("data", to.readText())
        assertTrue(from.exists())
    }
}
