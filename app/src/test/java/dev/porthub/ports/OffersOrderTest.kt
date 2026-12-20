package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OffersOrderTest {

    private fun recipe(id: String, mode: String, unavailable: String? = null) =
        Recipe(id = id, name = id, apk = ApkSource(repo = "x/$id"), data = DataSpec(mode = mode), unavailable = unavailable)

    @Test fun automaticInstallersLeadAndTheRestBecomeAlternatives() {
        val (primary, alternatives) = Offers.primaryAndAlternatives(
            listOf(recipe("picker", "stage"), recipe("auto", "shared"), recipe("broken", "shared", unavailable = "gone"))
        )
        assertEquals(listOf("auto"), primary.map { it.id })
        assertEquals(listOf("picker", "broken"), alternatives.map { it.id })
    }

    @Test fun withoutAnAutomaticInstallerNothingIsFoldedAway() {
        val all = listOf(recipe("a", "stage"), recipe("b", "none"))
        val (primary, alternatives) = Offers.primaryAndAlternatives(all)
        assertEquals(all, primary)
        assertTrue(alternatives.isEmpty())
    }

    @Test fun celesteLeadsWithCelesteAndroidAndKeepsRotatingArtAsAnAlternative() {
        val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
        val celeste = recipes.filter { 504230 in it.steamAppIds }
        val (primary, alternatives) = Offers.primaryAndAlternatives(celeste)
        assertEquals(listOf("celeste-android"), primary.map { it.id })
        assertEquals(listOf("celeste-android-fork", "rotating-art-celeste"), alternatives.map { it.id })
        assertEquals(listOf(504233), alternatives.last().steam.depots)
        assertFalse("Celeste fork upload hasn't been tested yet", recipes.single { it.id == "celeste-android-fork" }.saves?.upload == true)
    }

    @Test fun anExplicitPrimaryLeadsBeforeAutomaticOnes() {
        val preferred = recipe("preferred", "stage").copy(primary = true)
        val (primary, alternatives) = Offers.primaryAndAlternatives(
            listOf(recipe("auto", "shared"), preferred, recipe("other", "stage"), recipe("demoted", "shared").copy(primary = false))
        )
        assertEquals(listOf("preferred", "auto"), primary.map { it.id })
        assertEquals(listOf("other", "demoted"), alternatives.map { it.id })
    }

    @Test fun everySemiAutomaticRecipeSaysWhatToDoInThePort() {
        val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
        val missing = recipes.filter { it.unavailable == null && it.embed == null && it.data.mode in setOf("stage", "saf") && it.portSteps.isEmpty() }
        assertTrue(missing.joinToString { it.id }, missing.isEmpty())
        assertTrue(recipes.filter { it.automatic }.all { it.portSteps.isEmpty() })
    }

    @Test fun aStagedRecipeWithoutWrittenStepsGetsGenericOnes() {
        val r = Recipe(id = "x", name = "x", apk = ApkSource(repo = "a/b"), data = DataSpec(mode = "stage", target = "PortHub/Game"))
        assertEquals(2, r.stepsInPort().size)
        assertTrue(r.stepsInPort()[1].contains("Internal storage/PortHub/Game"))
        assertTrue(recipe("auto", "shared").stepsInPort().isEmpty())
    }

    @Test fun theFirstStepWithAPathSaysWhatThePickerCallsInternalStorage() {
        val steps = listOf("Open it.", "Pick Internal storage/PortHub/A.", "Then Internal storage/PortHub/B.")
        val named = withStorageName(steps, "Retroid Pocket 5")
        assertEquals(steps[0], named[0])
        assertTrue(named[1].startsWith(steps[1]) && "Retroid Pocket 5" in named[1])
        assertEquals(steps[2], named[2])
        assertEquals(steps, withStorageName(steps, null))
    }
}
