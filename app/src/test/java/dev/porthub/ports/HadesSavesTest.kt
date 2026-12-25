package dev.porthub.ports

import dev.porthub.hadesprobe.SaveFiles
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class HadesSavesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val name = "Profile1.sav"
    private fun save(marker: Int) = "SGB1".toByteArray() + ByteArray(100) { marker.toByte() }

    @Test fun mapsOnlyPrimarySteamSlots() {
        assertEquals(name, HadesSaves.slot("%WinSavedGames%Hades\\profile1.sav"))
        assertEquals("Profile4.sav", HadesSaves.slot("Profile4.sav"))
        for (bad in listOf("Profile1.sav.bak", "../Profile1.sav", "Profile2_Temp.sav", "Profile5.sav", "activeProfile"))
            assertNull(HadesSaves.slot(bad))
    }

    @Test fun readsWhenASaveWasMade() {
        val header = java.nio.ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN).put("SGB1".toByteArray()).putInt(7).putInt(16).putLong(1692221067).array()
        assertEquals(1692221067000, HadesSaves.savedAt(header))
        assertEquals(0, HadesSaves.savedAt(header.copyOf(12)))
        assertEquals(0, HadesSaves.savedAt(save(1)))
        assertEquals(0, HadesSaves.savedAt(header.clone().also { it[17] = 9 }))
    }

    @Test fun firstInstallNeverOverwritesAndManualImportBacksUpFirst() {
        val dir = tmp.newFolder()
        val file = File(dir, name)
        fun incoming(value: Int) = mapOf(name to save(value).inputStream())
        assertEquals(1, SaveFiles.install(dir, incoming(1), true) { fail() })
        assertEquals(0, SaveFiles.install(dir, incoming(2), true) { fail() })
        assertArrayEquals(save(1), file.readBytes())
        var backedUp = false
        SaveFiles.install(dir, incoming(2), false) {
            assertArrayEquals(save(1), it.getValue(name).readBytes())
            assertArrayEquals(save(1), file.readBytes())
            backedUp = true
        }
        assertTrue(backedUp)
        assertArrayEquals(save(2), file.readBytes())
        assertEquals(listOf(name), dir.list()!!.toList())
    }

    @Test fun failedBackupOrInvalidBatchLeavesAllSlotsIntact() {
        val dir = tmp.newFolder()
        val file = File(dir, name).apply { writeBytes(save(1)) }
        assertThrows(IOException::class.java) {
            SaveFiles.install(dir, mapOf(name to save(2).inputStream()), false) { throw IOException("no space") }
        }
        for (bad in listOf("../Profile2.sav", "Profile2.sav", "Profile1.bak")) {
            assertThrows(IOException::class.java) {
                SaveFiles.install(dir, mapOf(name to save(2).inputStream(), bad to ByteArray(4).inputStream()), false) { fail() }
            }
        }
        assertArrayEquals(save(1), file.readBytes())
        assertEquals(listOf(name), dir.list()!!.toList())
    }
}
