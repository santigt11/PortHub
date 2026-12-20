package dev.porthub.ports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GameSettingsTest {
    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
    private val kept = HashMap<String, String>()
    private val settings = GameSettings(object : GameSettings.Store {
        override fun get(key: String) = kept[key]
        override fun put(values: Map<String, String?>) = values.forEach { (k, v) -> if (v == null) kept.remove(k) else kept[k] = v }
    })
    private fun recipe(id: String) = recipes.single { it.id == id }
    private fun launched(r: Recipe): Pair<Map<String, String>, Map<String, Boolean>> {
        val extras = mutableMapOf("porthub_game_path" to "/g", "porthub_touch" to "t", "porthub_layout" to "l")
        val flags = mutableMapOf("porthub_pad_mouse" to true)
        settings.apply(r, extras, flags)
        return extras to flags
    }

    @Test fun everyOptionInTheRecipesCanBeUsed() {
        val with = recipes.filter { it.settings != null }
        assertTrue(with.isNotEmpty())
        for (r in with) {
            assertEquals(r.id, r.settings!!.options, r.settings!!.usable(r))
            assertEquals(r.id, r.settings!!.options.size, r.settings!!.options.distinctBy { it.id }.size)
        }
    }

    @Test fun defaultsLeaveTheLaunchAlone() {
        for (id in listOf("gravity-circuit-love", "boneraiser-minions-butterscotch", "va-11-hall-a-butterscotch")) {
            assertEquals(mapOf("porthub_game_path" to "/g", "porthub_touch" to "t", "porthub_layout" to "l") to mapOf("porthub_pad_mouse" to true), launched(recipe(id)))
            assertFalse(settings.waiting(recipe(id), GameSettings.LAUNCH))
        }
    }

    @Test fun aChoiceChangesOnlyItsOwnExtras() {
        val g = recipe("gravity-circuit-love")
        settings.set(g, g.settings!!.options.single(), "off")
        assertEquals(setOf("porthub_game_path", "porthub_layout"), launched(g).first.keys)
        val b = recipe("boneraiser-minions-butterscotch")
        settings.set(b, b.settings!!.options.single(), "menu")
        val layout = PortJson.parseToJsonElement(launched(b).first.getValue("porthub_layout")) as kotlinx.serialization.json.JsonArray
        assertEquals(2, layout.size)
        val v = recipe("va-11-hall-a-butterscotch")
        settings.set(v, v.settings!!.options.single(), "off")
        assertEquals(mapOf("porthub_pad_mouse" to false), launched(v).second)
    }

    @Test fun aChangeWaitsForTheNextLaunch() {
        val g = recipe("gravity-circuit-love"); val o = g.settings!!.options.single()
        settings.set(g, o, "off")
        assertTrue(settings.waiting(g, GameSettings.LAUNCH))
        settings.markApplied(g, GameSettings.LAUNCH)
        assertFalse(settings.waiting(g, GameSettings.LAUNCH))
        assertTrue(settings.waiting(g, GameSettings.HOME))
        settings.reset(g)
        assertTrue(settings.waiting(g, GameSettings.LAUNCH))
        assertFalse(settings.waiting(g, GameSettings.HOME))
    }

    @Test fun theGameVersionIsRememberedPerPort() {
        val r = recipe("sts2-mobile-launcher")
        assertEquals(null, settings.branch(r))
        settings.setBranch(r, "public-beta")
        assertEquals("public-beta", settings.branch(r))
        assertEquals(null, settings.branch(r.copy(steam = SteamSpec())))
        settings.setBranch(r, "public")
        assertTrue(kept.isEmpty())
    }

    @Test fun badValuesAndOptionsAreIgnored() {
        val g = recipe("gravity-circuit-love"); val o = g.settings!!.options.single()
        kept["gravity-circuit-love|touch"] = "gone"
        assertEquals(mapOf("touch" to "auto"), settings.values(g))
        val bad = o.copy(choices = o.choices + ChoiceSpec("x", "X", extras = mapOf("porthub_game_path" to "/other")))
        assertTrue(SettingsSpec(1, listOf(bad)).usable(g).isEmpty())
        assertTrue(SettingsSpec(2, listOf(o)).usable(g).isEmpty())
        assertTrue(SettingsSpec(1, listOf(o)).usable(recipe("etg-unity")).isEmpty())
        val fps = recipe("etg-unity").settings!!.options.single()
        assertTrue(SettingsSpec(1, listOf(fps)).usable(g).isEmpty())
        // El loader IL2CPP obedece el límite de FPS (opción fps), pero no otras opciones de runner (p. ej. altura).
        val tunicFps = SettingsSpec(1, listOf(fps))
        assertTrue(tunicFps.usable(recipe("tunic-unity")).isNotEmpty())
        val tunicHeight = SettingsSpec(1, listOf(fps.copy(choices = fps.choices.map { it.copy(runner = mapOf("height" to 720)) })))
        assertTrue(tunicHeight.usable(recipe("tunic-unity")).isEmpty())
        assertFalse(fps.copy(choices = fps.choices + ChoiceSpec("0", "0", runner = mapOf("fps" to 1))).valid)
        assertFalse(fps.copy(choices = fps.choices + ChoiceSpec("x", "x", runner = mapOf("other" to 60))).valid)
    }

    @Test fun theRunnerGetsOnlyWhatWasChosen() {
        val d = recipe("darkwood-unity")
        assertEquals(emptyMap<String, Int>(), settings.runner(d))
        settings.set(d, d.settings!!.options.first { it.id == "fps" }, "30")
        assertEquals(mapOf("fps" to 30), settings.runner(d))
        settings.set(d, d.settings!!.options.first { it.id == "resolution" }, "720")
        assertEquals(mapOf("fps" to 30, "height" to 720), settings.runner(d))
        settings.reset(d)
        assertEquals(emptyMap<String, Int>(), settings.runner(d))
        assertEquals(null, settings.runner(recipe("gravity-circuit-love")))
    }

    @Test fun reportsLeaveAccountsOut() {
        assertEquals("user [Steam id], [email] 76561", withoutAccounts("user 76561198000000001, a.b@c.example.com 76561"))
        val f = File.createTempFile("log", ".txt").apply { writeText("first line\nsecond\nthird\n") }
        assertEquals("third\n", logTail(f, 10)); assertEquals(f.readText(), logTail(f)); f.delete()
    }
}
