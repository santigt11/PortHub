package dev.porthub.ports

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Recetas Unity con Vulkan/driver: combinaciones válidas y fallo pronto de las incoherentes. */
class UnityDriversTest {
    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
    private val base = UnitySpec(
        player = UnityPlayerSpec("2017.4.40f1", "", "", 0),
        dataDir = "Game_Data",
        packageName = "dev.porthub.test",
        mono64 = Mono64Spec("test"),
    )

    @Test fun driversNeedVulkanAndMono64() {
        assertThrows(IllegalArgumentException::class.java) { base.copy(drivers = true).validate() }
        assertThrows(IllegalArgumentException::class.java) { base.copy(drivers = true, graphicsApis = listOf(11)).validate() }
        assertThrows(IllegalArgumentException::class.java) {
            base.copy(drivers = true, graphicsApis = listOf(21), mono64 = null).validate()
        }
        base.copy(drivers = true, graphicsApis = listOf(21, 11)).validate()
    }

    @Test fun onlyKnownAndUniqueGraphicsApis() {
        base.copy(graphicsApis = listOf(21, 11)).validate()
        base.copy(graphicsApis = listOf(11), allowedGraphicsApis = listOf(11)).validate()
        assertThrows(IllegalArgumentException::class.java) { base.copy(graphicsApis = listOf(99)).validate() }
        assertThrows(IllegalArgumentException::class.java) { base.copy(graphicsApis = listOf(11, 11)).validate() }
        assertThrows(IllegalArgumentException::class.java) { base.copy(allowedGraphicsApis = listOf(99)).validate() }
        assertThrows(IllegalArgumentException::class.java) {
            base.copy(graphicsApis = listOf(21, 11), allowedGraphicsApis = listOf(11)).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            base.copy(mono64 = Mono64Spec("test", managedPatcher = "Bad-Name")).validate()
        }
    }

    @Test fun recipeDriversFollowsUnitySpec() {
        val recipe = recipes.single { it.id == "blasphemous-unity" }
        assertFalse(recipe.copy(unity = recipe.unity!!.copy(drivers = false)).drivers)
        assertTrue(recipe.copy(unity = recipe.unity!!.copy(drivers = true)).drivers)
    }

    @Test fun blasphemousConversionReliesOnLowHeatThreads() {
        val config = Json.parseToJsonElement(File("src/main/assets/unity/blasphemous/convert.json").readText()).jsonObject
        val textures = config.getValue("textures").jsonObject
        assertEquals("fastest", textures.getValue("quality").jsonPrimitive.content)
        assertFalse(textures.containsKey("threads"))
    }

    @Test fun onlyBlasphemousAndSilksongUseMono64ForNow() {
        assertEquals(listOf("blasphemous-unity", "silksong-unity"), recipes.filter { it.unity?.mono64 != null }.map { it.id })
    }

    @Test fun monosRecipesKeepTheirOptionalStages() {
        val blasphemous = recipes.single { it.id == "blasphemous-unity" }.unity!!
        assertEquals("blasphemous", blasphemous.mono64!!.managedPatcher)
        assertEquals(listOf(11), blasphemous.allowedGraphicsApis)
        assertTrue(blasphemous.mono64!!.fmod)
        assertFalse(blasphemous.mono64!!.convertStreaming)

        val silksong = recipes.single { it.id == "silksong-unity" }.unity!!
        assertEquals(listOf(21, 11), silksong.graphicsApis)
        assertFalse(silksong.drivers)
        silksong.validate()
        assertEquals(60, silksong.frameRate)
        assertTrue(silksong.androidInput)
        assertNull(silksong.mono64!!.managedPatcher)
        assertFalse(silksong.mono64!!.fmod)
        assertTrue(silksong.mono64!!.convertStreaming)
        assertTrue(silksong.mono64!!.noInlineTextures)
        assertTrue(silksong.mono64!!.noVerify)
    }

    @Test fun silksongRecipeMatchesCurrentPortHub() {
        val recipe = recipes.single { it.id == "silksong-unity" }
        val unity = recipe.unity!!
        assertEquals(listOf(1030300), recipe.steamAppIds)
        assertEquals("linux", recipe.steam.os)
        assertEquals(listOf(1030303), recipe.steam.depots)
        assertEquals("dev.porthub.silksong", recipe.apk.packageName)
        assertEquals(recipe.apk.packageName, unity.packageName)
        assertEquals("6000.0.61f1", unity.player.version)
        assertEquals("arm64-v8a", unity.player.abi)
        assertEquals(listOf(21, 11), unity.graphicsApis)
        assertFalse(unity.drivers)
        val mono = unity.mono64!!
        assertEquals("silksong", mono.assets)
        assertEquals("convert.json", mono.config)
        assertTrue(File("src/main/assets/unity/${mono.assets}/convert.json").isFile)
        assertTrue(File("src/main/assets/unity/${mono.assets}/etc/mono/config").isFile)
        val saves = recipe.saves!!
        assertEquals("%WinAppDataLocalLow%Team Cherry/Hollow Knight Silksong/", saves.cloud)
        assertEquals("PortHub/Hollow Knight Silksong/Saves", saves.target)
        assertEquals("default", saves.cloudAccountFolder)
        assertEquals("{Steam3AccountID}", saves.cloudAccount)
        assertEquals(listOf("**/*.dat"), saves.new)
        assertTrue(saves.upload)
    }

    @Test fun blasphemousStaysOnGles3() {
        val blasphemous = recipes.single { it.id == "blasphemous-unity" }.unity!!
        assertEquals(listOf(11), blasphemous.graphicsApis)
        assertFalse(blasphemous.drivers)
        blasphemous.validate()
        assertThrows(IllegalArgumentException::class.java) {
            blasphemous.copy(graphicsApis = listOf(21, 11)).validate()
        }
        assertThrows(IllegalArgumentException::class.java) {
            blasphemous.copy(graphicsApis = listOf(21, 11), drivers = true).validate()
        }
    }

    @Test fun blasphemousRecipeMatchesCurrentPortHub() {
        val recipe = recipes.single { it.id == "blasphemous-unity" }
        val unity = recipe.unity!!
        assertEquals("2017.4.40f1", unity.player.version)
        assertEquals("dev.porthub.blasphemous", recipe.apk.packageName)
        assertEquals(recipe.apk.packageName, unity.packageName)
        assertEquals(listOf(774364), recipe.steam.depots)
        assertEquals("linux", recipe.steam.os)
        assertTrue(unity.player.patchLibunity)
        assertTrue(unity.dataPathInShared)
        assertTrue(unity.noPadFallbackKeys)
        assertTrue(unity.noPadKeyboardKeys)
        assertEquals(listOf("steam_api", "sdkencryptedappticket", "EOSSDK-UnknownPlatform-Shipping"), unity.stubLibs)
        assertEquals(listOf(480, 720, 900, 1080), unity.resolutions)
        val mono = unity.mono64!!
        assertEquals("blasphemous", mono.assets)
        assertEquals("convert.json", mono.config)
        assertEquals("blasphemous", mono.managedPatcher)
        assertEquals(listOf(11), unity.allowedGraphicsApis)
        assertTrue(mono.fmod)
        val assets = File("src/main/assets/unity/${mono.assets}")
        assertTrue(File(assets, "convert.json").isFile)
        assertTrue(File(assets, "unity_builtin_extra").isFile)
        assertTrue(File(assets, "etc/mono/config").isFile)
        assertTrue(File(assets, "mscorlib.dll").isFile)
        val saves = recipe.saves!!
        assertEquals("%WinAppDataLocalLow%TheGameKitchen/Blasphemous/Savegames/", saves.cloud)
        assertEquals("PortHub/Blasphemous/Saves/Savegames", saves.target)
        assertEquals(1, saves.stripFolders)
        assertEquals("{64BitSteamID}", saves.cloudAccount)
        assertEquals(listOf("**/*.*"), saves.new)
        assertTrue(saves.upload)
    }
}
