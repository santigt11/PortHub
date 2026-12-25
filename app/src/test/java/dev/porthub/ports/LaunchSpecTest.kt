package dev.porthub.ports

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LaunchSpecTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `one runner's app doesn't make all of its games installed`() {
        val root = tmp.root
        val a = LaunchSpec("x", "PortHub/A")
        val b = LaunchSpec("x", "PortHub/B")
        File(root, "PortHub/A").mkdirs()
        File(root, "PortHub/A/data.win").writeText("x")
        // Saves stay when a game is removed.
        File(root, "PortHub/B/Saves").mkdirs()
        assertTrue(a.placed(root, listOf("data.win")))
        assertFalse(b.placed(root, listOf("data.win")))
        val zip = LaunchSpec("x", "PortHub/C/C.zip")
        assertFalse(zip.placed(root, listOf("Game.exe")))
        File(root, "PortHub/C").mkdirs()
        File(root, "PortHub/C/C.zip").writeText("x")
        assertTrue("a game packed into one file", zip.placed(root, listOf("Game.exe")))
    }
}
