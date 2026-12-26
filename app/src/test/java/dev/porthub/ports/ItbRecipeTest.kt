package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Into the Breach integrated as a PortHub-built Box64 + SDL2/gl4es/FMOD runner. */
class ItbRecipeTest {
    private val recipe = RecipeRepository.parse(File("src/main/assets/recipes.json").readText()).single { it.id == "into-the-breach" }

    @Test fun recipeUsesTheSharedFoldersAndTheRunnerBridge() {
        assertEquals(listOf(590380), recipe.steamAppIds)
        assertEquals("linux", recipe.steam.os)
        assertEquals(listOf(590383), recipe.steam.depots)
        assertEquals("dev.porthub.intothebreach", recipe.apk.packageName)
        assertEquals("shared", recipe.data.mode)
        assertEquals("PortHub/Into the Breach/Game", recipe.data.target)
        assertEquals("Breach", recipe.data.requiredFiles.first())
        assertEquals("PortHub/Into the Breach/Saves/IntoTheBreach", recipe.saves?.target)
        assertEquals("%LinuxXdgDataHome%IntoTheBreach/", recipe.saves?.cloud)
        assertEquals(listOf("%WinMyDocuments%My Games/Into the Breach/"), recipe.saves?.cloudAliases)
        assertTrue(recipe.saves?.upload == true)
        assertEquals(listOf("**/profile.lua", "**/saveData.lua", "**/undoSave.lua"), recipe.saves?.new)
        assertNotNull(recipe.itb)
        assertNotNull(recipe.itb!!.fmod)
        assertTrue(recipe.itb!!.fmod.files.keys.containsAll(listOf("fmod/libs/android/arm64/libfmod.so", "fmod/libs/android/arm64/libfmodstudio.so")))
        assertEquals("dev.porthub.intothebreach", recipe.bridgePackage)
        assertTrue(recipe.ownApp)
        assertTrue(recipe.automatic)
        assertTrue(recipe.touch)
        assertNull(recipe.unavailable)
    }

    @Test fun itbStaysOnGles2WithoutDrivers() {
        assertTrue(recipe.drivers.not())
        assertTrue(recipe.experimental)
        assertTrue(recipe.verified.not())
        recipe.unity?.validate()
    }
}
