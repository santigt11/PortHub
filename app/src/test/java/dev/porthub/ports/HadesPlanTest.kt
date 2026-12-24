package dev.porthub.ports

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import dev.porthub.hadesprobe.GameFiles
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException

class HadesPlanTest {
    @get:Rule val tmp = TemporaryFolder()

    private val recipe = RecipeRepository.parse(File("../tools/hades-runner/recipe.json").readText()).single()

    @Test fun compatibilityExplainsUnsupportedDevices() {
        assertNull(HadesSetup.incompatibility(31, true, true, 4096))
        assertNull(HadesSetup.incompatibility(36, true, true, 4096))
        assertTrue(HadesSetup.incompatibility(30, true, true, 4096)!!.contains("Android 12"))
        assertTrue(HadesSetup.incompatibility(33, false, true, 4096)!!.contains("ARM"))
        assertTrue(HadesSetup.incompatibility(33, true, false, 4096)!!.contains("Vulkan"))
        assertTrue(HadesSetup.incompatibility(35, true, true, 16384)!!.contains("16 KB"))
    }

    @Test fun selectsVulkanReleaseAndContentOnly() {
        assertEquals(listOf(1145360), recipe.steamAppIds)
        assertEquals(listOf(1145361, 1145363), recipe.steam.depots)
        assertEquals(recipe.steam.files, recipe.data.include)
        val source = tmp.newFolder()
        val engine = "x64Vk/EngineWin64sv.dll"
        assertTrue(recipe.automatic)
        val expected = recipe.data.requiredFiles + listOf("Content/Audio/Music.bank")
        val skip = listOf("x64Vk/fmod.dll", "x64Vk/CursorDefault.cur", "x64/Hades.exe", "x86/Hades.exe", "Debug/x64Vk/Hades.exe", "x64Vk/Hades.pdb",
            "Content/Movies/MainMenuLoop.bik", "Content/Win/Packages/Launch.pkg", "Content/Win/EffectsForgeD3D11/test")
        for (path in expected + skip) File(source, path).apply { parentFile?.mkdirs(); writeText(path) }
        val plan = DataPlacer.planFiles(source, recipe.data)
        assertEquals(expected.toSet(), plan.files.map { it.second }.toSet())
        assertTrue(plan.missing.isEmpty())
        val key = HadesSetup.inventoryKey(plan)
        assertNotNull(key)
        assertEquals(key, HadesSetup.inventoryKey(plan.copy(files = plan.files.reversed())))
        File(source, engine).appendText("new bytes")
        assertNotEquals(key, HadesSetup.inventoryKey(plan))
        assertTrue(File(source, engine).delete())
        assertNull(HadesSetup.inventoryKey(plan))
        assertNull(HadesSetup.inventoryKey(DataPlacer.planFiles(source, recipe.data)))
        assertEquals(listOf(engine), DataPlacer.planFiles(source, recipe.data).missing)
    }

    @Test fun hadesUsesThePortHubDriverBridge() {
        assertTrue(recipe.drivers)
        assertTrue(recipe.touch)
        assertEquals(HadesSetup.PACKAGE, recipe.bridgePackage)
        assertEquals("drivers=on\ntouch=on\nhost=dev.porthub\nhostCert=abc\n", HadesSetup.driverProperties("host=dev.porthub\nhostCert=abc\n"))
        // Hades con paquetes BC3: el runner debe ocultar BC7 para que el motor no busque Packages/720p.
        assertEquals("drivers=on\ntouch=on\nbc3=on\nhost=dev.porthub\nhostCert=abc\n", HadesSetup.driverProperties("host=dev.porthub\nhostCert=abc\n", bc3 = true))
        val fitted = HadesSetup.fitted(recipe, bc7 = false)
        assertTrue(fitted.data.include.any { it.contains("Content/Win/Packages/BC3/") })
        val noHades = recipe.copy(hadesAudio = null, embed = null)
        assertFalse(noHades.drivers)
        assertNull(noHades.bridgePackage)
        assertEquals(listOf("libhook_impl.so", "libmain_hook.so"), HadesSetup.DRIVER_HOOKS)
    }

    @Test fun driversWithoutBc7GetTheBc3Textures() {
        assertSame(recipe, HadesSetup.fitted(recipe, true))
        assertSame(recipe, HadesSetup.fitted(recipe, null))
        val bc3 = HadesSetup.fitted(recipe, false)
        assertEquals(bc3.steam.files, bc3.data.include)
        assertTrue("Content/Win/Packages/BC3/**" in bc3.steam.files)
        assertTrue("Content/Win/Packages/BC3/Launch.pkg" in bc3.data.requiredFiles)
        assertTrue("Content/Movies/720p/**" in bc3.steam.files)
        assertTrue((bc3.steam.files + bc3.data.requiredFiles).none { "Packages/720p" in it })
    }

    @Test fun setupRefusesToGuessAnUnknownBc7Value() {
        assertSame(recipe, HadesSetup.fittedChecked(recipe, true))
        assertEquals(HadesSetup.fitted(recipe, false), HadesSetup.fittedChecked(recipe, false))
        assertThrows(IllegalStateException::class.java) { HadesSetup.fittedChecked(recipe, null) }
        val nonHades = recipe.copy(hadesAudio = null)
        assertSame(nonHades, HadesSetup.fittedChecked(nonHades, null))
    }

    @Test fun runnerInventoryKeepsContentAndFlattensOnlyRuntimeFiles() {
        assertEquals("Content/Scripts/Main.lua", HadesSetup.destination("Content/Scripts/Main.lua"))
        assertEquals("Hades.exe", HadesSetup.destination("x64Vk/Hades.exe"))
        for (path in listOf("../Hades.exe", "Content/../Users/save", "Users/test", "x64Vk/debug.dll", "/bad", "Content/a\\b")) {
            assertThrows(IllegalArgumentException::class.java) { HadesSetup.destination(path) }
        }
    }

    @Test fun privateImportVerifiesBytesAndRetainsSavesOnRetry() {
        val source = tmp.newFile().apply { writeText("original") }
        val dest = tmp.newFolder().canonicalFile
        val save = File(dest, "Users/test.sav").apply { parentFile!!.mkdirs(); writeText("progress") }
        val paths = listOf("x64Vk/Hades.exe", "Content/Maps/room")
        fun manifest() = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                HadesSetup.inventory(paths.map { source to it }, out) {}
            }
        }.toByteArray()
        val first = manifest()
        var reads = 0
        fun install(data: ByteArray) = GameFiles.importAll(dest, data.inputStream(), { name ->
            assertTrue(name in paths)
            reads++
            source.inputStream()
        }, { _, _, _, _ -> })
        install(first)
        install(first)
        assertEquals(2, reads)
        assertEquals("original", File(dest, "Content/Maps/room").readText())
        source.writeText("revision")
        val update = manifest()
        source.writeText("mismatch")
        assertThrows(IOException::class.java) { install(update) }
        assertEquals("original", File(dest, "Hades.exe").readText())
        source.writeText("revision")
        install(update)
        assertEquals("revision", File(dest, "Hades.exe").readText())
        assertEquals("progress", save.readText())
    }

    @Test fun checkLocalCopyWhenAvailable() {
        val path = System.getenv("PORTHUB_HADES_DIR") ?: return
        val plan = DataPlacer.planFiles(File(path), recipe.data)
        assertEquals(emptyList<String>(), plan.missing)
        plan.files.forEach { HadesSetup.destination(it.second) }
        if (System.getenv("PORTHUB_HADES_IMPORT_TEST") == "1") {
            val index = ByteArrayOutputStream()
            DataOutputStream(index).use { out -> HadesSetup.inventory(plan.files, out) {} }
            val target = tmp.newFolder().canonicalFile
            val files = plan.files.associate { it.second to it.first }
            var copied = 0
            var processed = 0L
            GameFiles.importAll(target, index.toByteArray().inputStream(), { files.getValue(it).inputStream() },
                { n, count, bytes, total ->
                    assertEquals(plan.files.size, count)
                    assertEquals(plan.totalBytes, total)
                    assertTrue(bytes in processed..total)
                    processed = bytes
                    copied = n
                })
            assertEquals(plan.totalBytes, processed)
            assertEquals(plan.files.size, copied)
            assertEquals(plan.totalBytes, target.walk().filter { it.isFile }.sumOf { it.length() })
        }
        assertEquals(listOf("x64Vk/Hades.exe"), plan.files.map { it.second }.filter { it.endsWith(".exe", true) })
        println("Hades Vulkan selection: ${plan.files.size} files, ${plan.totalBytes} bytes")
    }
}
