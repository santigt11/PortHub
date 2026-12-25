package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HadesRunnerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun apk(vararg names: String): File = tmp.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z -> names.forEach { z.putNextEntry(ZipEntry("assets/install/$it")); z.write(it.toByteArray()); z.closeEntry() } }
    }
    private val all = arrayOf("files.bin", "authority", "libfmod.so", "libfmodstudio.so")

    @Test fun takesOnlyWhatTheInstalledAppWasBuiltWith() {
        val files = HadesSetup.carriedBy(apk(*all, "runner", "other"), tmp.newFolder())
        assertEquals(all.toSet(), files.map { it.second }.toSet())
        files.forEach { (f, name) -> assertEquals(name, f.readText()) }
    }

    @Test fun refusesAnAppWithoutItsFileList() {
        assertThrows(IllegalStateException::class.java) { HadesSetup.carriedBy(apk("authority"), tmp.newFolder()) }
    }

    @Test fun knowsWhichRunnerAnAppHas() {
        assertEquals("runner", HadesSetup.runnerIn(apk(*all, "runner")))
        assertNull(HadesSetup.runnerIn(apk(*all))) // set up before PortHub wrote it down
    }

    private fun apkWithProperties(properties: String): File = tmp.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("assets/porthub.properties")); z.write(properties.toByteArray()); z.closeEntry()
        }
    }

    @Test fun knowsWhetherAnInstalledHadesUsesBc3Textures() {
        assertTrue(HadesSetup.installedBc3(apkWithProperties("drivers=on\ntouch=on\nbc3=on\nhost=dev.porthub\n")) == true)
        assertFalse(HadesSetup.installedBc3(apkWithProperties("drivers=on\ntouch=on\nhost=dev.porthub\n")) == true)
        assertNull(HadesSetup.installedBc3(apk(*all)))
    }
}
