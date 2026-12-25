package dev.porthub.providers

import dev.porthub.ports.ApkSource
import dev.porthub.ports.DataSpec
import dev.porthub.ports.Recipe
import dev.porthub.ports.RecipeRepository
import dev.porthub.ports.UnitySpec
import dev.porthub.setup.SetupStep
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProvidersTest {
    private val hades = RecipeRepository.parse(File("../tools/hades-runner/recipe.json").readText())
    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText()) + hades
    private val game = LibraryGame(Store.STEAM, "1", "Some: Game")
    private val port = Recipe(id = "p", name = "Port", apk = ApkSource(), data = DataSpec(mode = "shared", target = "Port"))
    private val unity = recipes.first { it.unity != null && it.unity!!.classLibs == null }

    /** What the setup did for each kind of port before there were providers. */
    private fun stepsBefore(r: Recipe) = when {
        r.macos != null || r.godot != null || r.keepDriving != null || r.itb != null -> listOf(SetupStep.PREPARE, SetupStep.BUILD, SetupStep.INSTALL)
        r.unity != null || r.hadesAudio != null -> listOf(SetupStep.BUILD, SetupStep.INSTALL)
        r.embed != null -> listOf(SetupStep.BUILD)
        else -> if (r.needsGameFiles) listOf(SetupStep.INSTALL, SetupStep.PREPARE) else listOf(SetupStep.INSTALL)
    }

    private fun nextBefore(r: Recipe) = when {
        r.hadesAudio != null -> ""
        r.embed != null -> " — the port imports the game the first time it opens"
        r.data.mode == "stage" -> " — now follow the steps under \"Finish in the port\""
        r.data.mode == "source" -> " — pick ${game.meta["path"]} when the port asks for your game"
        else -> ""
    }

    @Test fun `every recipe is set up as it was before`() {
        for (r in recipes) {
            val p = Providers.of(r)
            assertEquals(r.id, stepsBefore(r), p.steps(r))
            assertEquals(r.id, nextBefore(r), p.nextStep(r, game))
            assertEquals(r.id, if (r.unity != null) "PortHub/F" else r.data.target, p.sharedFolder(r, "F"))
            assertEquals(r.id, r.unity != null || r.macos != null || r.godot != null || r.keepDriving != null || r.itb != null || r.hadesAudio != null, p.ownApp)
        }
        assertEquals("every kind is covered", Providers.all.toSet(), recipes.map(Providers::of).toSet())
        assertEquals(Providers.all.size, Providers.all.map { it.id }.toSet().size)
    }

    @Test fun `a plain port is installed, then what it runs in, then its files`() {
        val host = FakeHost(port)
        runBlocking { Providers.of(port).prepare(host) }
        assertEquals(listOf("INSTALL", "install", "companions", "PREPARE", "place"), host.did)
        assertEquals(ApkProvider.steps(port), host.steps)
    }

    @Test fun `an installed port only gets its files, and a launcher gets none`() {
        val installed = FakeHost(port, installed = true)
        runBlocking { ApkProvider.prepare(installed) }
        assertEquals(listOf("companions", "PREPARE", "place"), installed.did)
        val launcher = FakeHost(port.copy(data = DataSpec(mode = "none")), installed = true)
        runBlocking { ApkProvider.prepare(launcher) }
        assertEquals(listOf("companions"), launcher.did)
    }

    @Test fun `files aren't copied when the port wasn't installed`() {
        val host = FakeHost(port, installFails = true)
        assertThrows(IllegalStateException::class.java) { runBlocking { ApkProvider.prepare(host) } }
        assertFalse("place" in host.did)
    }

    @Test fun `Unity's terms are asked once, before anything is built`() {
        val host = FakeHost(unity, terms = true)
        runBlocking { Providers.of(unity).prepare(host) }
        assertEquals(listOf("BUILD", "ask", "accept", "build ${unity.unity!!.packageName}"), host.did)
        val again = FakeHost(unity)
        runBlocking { UnityProvider.prepare(again) }
        assertEquals(listOf("BUILD", "build ${unity.unity!!.packageName}"), again.did)
    }

    @Test fun `saying no to Unity's terms builds nothing`() {
        val host = FakeHost(unity, terms = true, answer = false)
        assertThrows(IllegalStateException::class.java) { runBlocking { UnityProvider.prepare(host) } }
        assertEquals(listOf("BUILD", "ask"), host.did)
    }

    private val mac = recipes.first { it.macos != null }
    private val embed = recipes.first { it.embed != null && it.hadesAudio == null }

    @Test fun `a Mac game's files are in place before its app is built`() {
        val host = FakeHost(mac)
        runBlocking { Providers.of(mac).prepare(host) }
        assertEquals(listOf("PREPARE", "placed=false", "place", "placed=true", "BUILD", "make ${mac.macos!!.packageName}", "driver"), host.did)
        val cut = FakeHost(mac, placeFails = true)
        assertThrows(IllegalStateException::class.java) { runBlocking { MacProvider.prepare(cut) } }
        assertEquals("a move that was cut off doesn't count, and nothing is built from it", listOf("PREPARE", "placed=false"), cut.did)
    }

    @Test fun `building a Mac game again only moves files that aren't in place`() {
        val host = FakeHost(mac, placed = true)
        runBlocking { MacProvider.buildAgain(host) }
        assertEquals(listOf("BUILD", "make ${mac.macos!!.packageName}", "driver"), host.did)
        val missing = FakeHost(mac)
        runBlocking { MacProvider.buildAgain(missing) }
        assertEquals(listOf("PREPARE", "placed=false", "place", "placed=true", "BUILD"), missing.did.take(5))
    }

    @Test fun `a Godot game is set up like a Mac game`() {
        val godot = recipes.first { it.godot != null }
        val host = FakeHost(godot)
        runBlocking { Providers.of(godot).prepare(host) }
        assertEquals(listOf("PREPARE", "placed=false", "place", "placed=true", "BUILD", "make ${godot.godot!!.packageName}", "driver"), host.did)
    }

    @Test fun `Keep Driving and Into the Breach are set up by their own providers`() {
        val kd = recipes.first { it.keepDriving != null }
        assertEquals(KeepDrivingProvider, Providers.of(kd))
        val kdHost = FakeHost(kd)
        runBlocking { KeepDrivingProvider.prepare(kdHost) }
        assertEquals(listOf("PREPARE", "placed=false", "place", "placed=true", "BUILD", "make ${kd.apk.packageName}", "driver"), kdHost.did)
        val itb = recipes.first { it.itb != null }
        assertEquals(ItbProvider, Providers.of(itb))
        val itbHost = FakeHost(itb)
        runBlocking { ItbProvider.prepare(itbHost) }
        assertEquals(listOf("PREPARE", "placed=false", "place", "placed=true", "BUILD", "make ${itb.apk.packageName}", "driver"), itbHost.did)
    }

    @Test fun `a Mac game is set up even when its driver can't be sent`() {
        val host = FakeHost(mac, driverFails = true)
        runBlocking { MacProvider.prepare(host) }
        assertEquals("driver", host.did.last())
        val stopped = FakeHost(mac, driverFails = true, driverError = kotlinx.coroutines.CancellationException("stopped"))
        assertThrows(kotlinx.coroutines.CancellationException::class.java) { runBlocking { MacProvider.prepare(stopped) } }
    }

    private val hadesGame = LibraryGame(Store.STEAM, "1145360", "Hades")

    @Test fun `Hades is built, then installed`() {
        val host = FakeHost(hades.single(), game = hadesGame)
        runBlocking { HadesProvider.prepare(host) }
        assertEquals(listOf("BUILD", "build hades", "INSTALL", "install hades"), host.did)
        assertTrue(HadesProvider.mustOpen)
    }

    @Test fun `Hades skips the download only for files it knows, and not when Steam should be asked`() {
        val recipe = hades.single().copy(unavailable = null)
        fun ready(known: Boolean, refresh: Boolean) = runBlocking { HadesProvider.ready(FakeHost(recipe, game = hadesGame, known = known), refresh) }
        assertTrue(ready(known = true, refresh = false))
        assertFalse(ready(known = true, refresh = true))
        assertFalse(ready(known = false, refresh = false))
        val reasons = listOf(
            FakeHost(recipe, game = hadesGame, incompatible = "too old"), FakeHost(recipe.copy(unavailable = "gone"), game = hadesGame), FakeHost(recipe),
        ).map { assertThrows(IllegalStateException::class.java) { runBlocking { HadesProvider.ready(it, false) } }.message }
        assertEquals(listOf("too old", "gone", "Only the Steam version of Hades works"), reasons)
        for (p in Providers.all - HadesProvider) assertFalse(p.id, runBlocking { p.ready(FakeHost(port), false) } || p.mustOpen)
    }

    @Test fun `a port with the game inside asks before it replaces the author's release`() {
        val fresh = FakeHost(embed)
        runBlocking { Providers.of(embed).prepare(fresh) }
        assertEquals(listOf("BUILD", "build embed", "install embed"), fresh.did)
        val yes = FakeHost(embed, fromAuthor = true)
        runBlocking { EmbedProvider.prepare(yes) }
        assertEquals(listOf("BUILD", "build embed", "ask", "uninstall", "install embed"), yes.did)
        val no = FakeHost(embed, fromAuthor = true, answer = false)
        assertThrows(IllegalStateException::class.java) { runBlocking { EmbedProvider.prepare(no) } }
        assertEquals("the installed port and its saves are left alone", listOf("BUILD", "build embed", "ask"), no.did)
    }

    @Test fun `only games built from files on the device can be built again`() {
        val again = FakeHost(unity)
        runBlocking { UnityProvider.buildAgain(again) }
        assertEquals(listOf("BUILD", "build ${unity.unity!!.packageName}"), again.did)
        for (r in listOf(port, embed, hades.single())) {
            val host = FakeHost(r)
            assertThrows(r.id, IllegalStateException::class.java) { runBlocking { Providers.of(r).buildAgain(host) } }
            assertEquals(r.id, emptyList<String>(), host.did)
        }
    }

    private inner class FakeHost(
        override val recipe: Recipe, private val installed: Boolean = false, private val installFails: Boolean = false,
        private val terms: Boolean = false, private val answer: Boolean = true, override val game: LibraryGame = this@ProvidersTest.game,
        private val placeFails: Boolean = false, private val placed: Boolean = false,
        private val driverFails: Boolean = false, private val driverError: Exception = IllegalStateException("no answer"),
        private val known: Boolean = false, private val incompatible: String? = null, private val fromAuthor: Boolean = false,
    ) : SetupHost {
        val did = mutableListOf<String>()
        val steps = mutableListOf<SetupStep>()
        override val runner = object : RunnerTools {
            override var placed = this@FakeHost.placed
                set(value) { field = value; did += "placed=$value" }
            override suspend fun build(progress: (Float?, String) -> Unit) = File("app.apk")
            override suspend fun sendDriver() { did += "driver"; if (driverFails) throw driverError }
        }
        override val hades = object : HadesTools {
            override fun incompatibility() = incompatible
            override fun filesKnown() = known
            override suspend fun build(progress: (Float?, String) -> Unit) = File("hades.apk").also { did += "build hades" }
            override suspend fun install(apk: File) { did += "install hades" }
        }
        override val embed = object : EmbedTools {
            override suspend fun build(progress: (Float?, String) -> Unit) = File("no-such.apk").also { did += "build embed" }
            override fun fromAuthor() = fromAuthor
            override suspend fun uninstall() = true.also { did += "uninstall" }
            override suspend fun install(apk: File) = "".also { did += "install embed" }
        }
        override val folder = "Some Game"
        override val unity = object : UnityTools {
            override fun needsTerms(spec: UnitySpec) = terms
            override fun acceptTerms() { did += "accept" }
            override suspend fun build(recipe: Recipe, folder: String, from: GameBuild) = File("app.apk")
        }
        override fun step(step: SetupStep) { steps += step; did += step.name }
        override fun say(message: String) = Unit
        override fun progress(part: SetupPart, progress: Float?, message: String) = Unit
        override suspend fun run(part: SetupPart, label: String, work: suspend () -> String) { work() }
        override suspend fun ask(waiting: String, title: String, text: String, confirm: String, url: String?, urlLabel: String?): Boolean {
            did += "ask"
            return answer
        }
        override suspend fun needsInstall() = !installed
        override suspend fun installPort(): String { check(!installFails) { "no" }; did += "install"; return "" }
        override suspend fun installCompanions() { did += "companions" }
        override suspend fun placeFiles(): String { check(!placeFails) { "cut off" }; did += "place"; return "" }
        override suspend fun installBuilt(packageName: String, build: suspend (GameBuild) -> File) { did += "build $packageName" }
        override suspend fun installMade(packageName: String, build: suspend ((Float?, String) -> Unit) -> File) { did += "make $packageName" }
    }
}
