package dev.porthub.ports

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GodotDotnetTest {
    /** The counts are Mono.Cecil's, of the classes marked "beforefieldinit". */
    @Test fun classesWaitForTheirFirstUse() {
        for ((name, marked) in mapOf("PortHub.AkPlayer.dll" to 94, "PortHub.AndroidInput.dll" to 1, "J2i.Net.XInputWrapper.dll" to 1)) {
            val file = File("src/main/assets/unity/$name")
            assertTrue(name, GodotDotnet.isManaged(file))
            val before = file.readBytes()
            val after = before.copyOf().also(GodotDotnet::startOnUse)
            val changed = before.indices.filter { before[it] != after[it] }
            assertEquals(name, marked, changed.size)
            assertTrue(name, changed.all { before[it].toInt() - after[it].toInt() == 0x10 })
            assertArrayEquals(name, after, after.copyOf().also(GodotDotnet::startOnUse))
        }
    }
}
