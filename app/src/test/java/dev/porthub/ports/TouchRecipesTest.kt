package dev.porthub.ports

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** PortHub-built games that get its on-screen Xbox-style gamepad; Stacklands keeps its own touch mod. */
class TouchRecipesTest {
    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
        .associateBy { it.id }

    @Test fun everyPortHubBuiltGameHasTouchControls() {
        for (id in listOf("into-the-breach", "keep-driving", "blasphemous-unity", "silksong-unity", "etg-unity",
            "tunic-unity", "megabonk-unity", "ori-de-unity", "risk-of-rain-2-unity", "darkwood-unity",
            "bomb-rush-cyberfunk-unity", "hades2-macos")) {
            assertTrue(id, recipes.getValue(id).touch)
        }
    }

    @Test fun stacklandsKeepsItsOwnTouchButtons() {
        assertFalse(recipes.getValue("stacklands-unity").touch)
    }
}
