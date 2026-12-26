package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Keep Driving integrated as a PortHub-built Box64 + DXVK runner with its own driver selection. */
class KeepDrivingRecipeTest {
    private val recipe = RecipeRepository.parse(File("src/main/assets/recipes.json").readText()).single { it.id == "keep-driving" }

    @Test fun recipeUsesTheSharedFoldersAndTheRunnerBridge() {
        assertEquals(listOf(2756920), recipe.steamAppIds)
        assertEquals("dev.porthub.keepdriving", recipe.apk.packageName)
        assertEquals("PortHub/Keep Driving/Game", recipe.data.target)
        assertEquals("shared", recipe.data.mode)
        assertEquals("PortHub/Keep Driving/Saves", recipe.saves?.target)
        assertEquals(true, recipe.saves?.upload)
        assertEquals(listOf("*", "savedata/**"), recipe.saves?.new)
        assertNotNull(recipe.keepDriving)
        assertEquals("dev.porthub.keepdriving", recipe.bridgePackage)
        assertTrue(recipe.ownApp)
        assertTrue(recipe.automatic)
        assertTrue(recipe.touch)
        assertNull(recipe.unavailable)
    }

    @Test fun keepDrivingCanChooseAPortHubGraphicsDriver() {
        assertTrue(recipe.drivers)
        assertEquals(recipe.apk.packageName, recipe.bridgePackage)
    }

    @Test fun markerRoundTripsThroughPortJson() {
        val encoded = PortJson.encodeToString(Recipe.serializer(), recipe)
        val decoded = PortJson.decodeFromString(Recipe.serializer(), encoded)
        assertNotNull(decoded.keepDriving)
        assertEquals(recipe.id, decoded.id)
        assertEquals(recipe.apk.packageName, decoded.bridgePackage)
    }
}
