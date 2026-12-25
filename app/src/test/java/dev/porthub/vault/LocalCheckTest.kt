package dev.porthub.vault

import dev.porthub.builds.BuildRequest
import dev.porthub.builds.Platform
import dev.porthub.builds.StoreProductRef
import dev.porthub.builds.GameMakerFileTest
import dev.porthub.builds.OtherGameException
import dev.porthub.builds.WrongBuildException
import dev.porthub.ports.ApkSource
import dev.porthub.ports.DataPlacer
import dev.porthub.ports.DataSpec
import dev.porthub.ports.Recipe
import dev.porthub.ports.RecipeRepository
import dev.porthub.store.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LocalCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val recipes = RecipeRepository.parse(File("src/main/assets/recipes.json").readText())
    private val port = Recipe(
        id = "p", name = "Port", apk = ApkSource(),
        data = DataSpec(mode = "shared", target = "Port", include = listOf("game.dat", "music/**"), requiredFiles = listOf("game.dat")),
    )

    private fun request(r: Recipe) = BuildRequest(StoreProductRef(Store.STEAM, "1"), r.platform)
    private fun files(vararg paths: String) = paths.map { SourceFile(it, 10, 1) }
    private fun find(r: Recipe, all: List<SourceFile>, read: (SourceFile, Long, Int) -> ByteArray = { _, _, _ -> ByteArray(0) }) =
        LocalCheck.find(all, r, request(r), "Some Game", read = read)

    private fun windowsProgram() = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN).apply {
        putShort(0, 0x5A4D); putInt(0x3C, 128); putInt(128, 0x4550); putShort(132, 0x8664.toShort())
    }.array()

    private fun linuxProgram() = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).apply { putInt(0, 0x464C457F); putShort(18, 62) }.array()

    @Test fun `takes only the files the port reads`() {
        val build = find(port, files("game.dat", "music/a.ogg", "readme.txt"))
        assertEquals("", build.root)
        assertEquals(listOf("game.dat", "music/a.ogg"), build.files.map { it.path })
        assertEquals(20, build.bytes)
        assertTrue(build.missing.isEmpty())
    }

    @Test fun `finds the game in the folder around it, whatever the case`() {
        val build = find(port, files("Games/Some Game/GAME.DAT", "Games/Some Game/Music/a.ogg", "Games/Other/x.dat"))
        assertEquals("Games/Some Game", build.root)
        assertEquals(listOf("GAME.DAT", "Music/a.ogg"), build.files.map { it.path })
        assertEquals("Games/Some Game/GAME.DAT", build.source(build.files[0]))
    }

    @Test fun `doesn't guess between two copies, but takes the outer one of nested ones`() {
        assertThrows(WrongBuildException::class.java) { find(port, files("a/game.dat", "b/game.dat")) }
        assertEquals("", find(port, files("game.dat", "backup/game.dat")).root)
    }

    @Test fun `the player can insist on files the check refuses`() {
        fun insist(all: List<SourceFile>, read: (SourceFile, Long, Int) -> ByteArray = { _, _, _ -> ByteArray(0) }) = LocalCheck.find(all, port, request(port), "Some Game", anyway = true, read = read)
        // The other system's version.
        val linux = files("game.dat", "run.x86_64")
        val program = { f: SourceFile, _: Long, _: Int -> if (f.path == "run.x86_64") linuxProgram() else ByteArray(0) }
        assertThrows(WrongBuildException::class.java) { find(port, linux, program) }
        assertEquals(listOf("game.dat"), insist(linux, program).files.map { it.path })
        // The file it's known by is missing, but there's something to use.
        val build = insist(files("Copy/music/a.ogg", "Copy/readme.txt"))
        assertEquals("Copy", build.root)
        assertEquals(listOf("game.dat"), build.missing)
        // Nothing to use, or no telling which: still refused.
        assertThrows(WrongBuildException::class.java) { insist(files("holiday/photo.jpg")) }
        assertThrows(WrongBuildException::class.java) { insist(files("a/game.dat", "b/game.dat")) }
    }

    @Test fun `names the games a folder may hold, before reading anything`() {
        fun among(vararg paths: String) = LocalCheck.candidates(paths.toList(), recipes).map { it.id }.toSet()
        assertTrue("tunic-unity" in among("TUNIC/Tunic_Data/globalgamemanagers", "TUNIC/TUNIC.exe"))
        // Whatever the case, and with everything that shares the file's name.
        assertTrue(among("DATA.WIN").containsAll(listOf("boneraiser-minions-butterscotch", "va-11-hall-a-butterscotch")))
        assertEquals(emptySet<String>(), among("holiday/photo.jpg", "notes.txt"))
        // Less than half of what tells this game: not worth a look.
        assertFalse("oblivion-android" in among("other/binkw32.dll"))
    }

    @Test fun `every port that takes own files is found by the files it asks for`() {
        for (r in recipes.filter(LocalCheck::supports)) assertTrue(r.id, r in LocalCheck.candidates(LocalCheck.files(r).map { "Game/$it" }, recipes))
    }

    @Test fun `tells another game from a wrong build of this one`() {
        assertThrows(OtherGameException::class.java) { find(port, files("other.exe")) }
        val two = assertThrows(WrongBuildException::class.java) { find(port, files("a/game.dat", "b/game.dat")) }
        assertFalse(two is OtherGameException)
    }

    @Test fun `refuses another game's folder`() {
        val e = assertThrows(WrongBuildException::class.java) { find(port, files("other.exe", "data/x.pak")) }
        assertTrue(e.message, "doesn't look like Some Game" in e.message!!)
    }

    @Test fun `says what's missing`() {
        val three = port.copy(data = port.data.copy(include = listOf("**"), requiredFiles = listOf("game.dat", "Data", "extra.dat")))
        val build = find(three, files("deep/game.dat", "deep/data/x", "readme.txt"))
        assertEquals("deep" to listOf("extra.dat"), build.root to build.missing)
        // Many games have a folder called Data.
        assertThrows(WrongBuildException::class.java) { find(three, files("Data/x", "readme.txt")) }
    }

    @Test fun `finds a required file in the folder the port reads it from`() {
        val r = port.copy(data = port.data.copy(include = listOf("data/**"), requiredFiles = listOf("stage.tbl")))
        for (root in listOf("", "Games/Cave")) {
            val at = if (root.isEmpty()) "" else "$root/"
            val build = find(r, files("${at}data/stage.tbl", "${at}data/x", "${at}game.exe"))
            assertEquals(root, build.root)
            assertEquals(listOf("data/stage.tbl", "data/x"), build.files.map { it.path })
        }
    }

    @Test fun `tells GameMaker games apart by the title in their data`() {
        fun dataWin(title: String) = ByteBuffer.allocate(400).order(ByteOrder.LITTLE_ENDIAN).apply {
            title.toByteArray().forEachIndexed { i, b -> put(304 + i, b) }
            "FORM....GEN8".toByteArray().forEachIndexed { i, b -> put(i, b) }
            put(17, 17); putInt(116, 304); putInt(300, title.length)
        }.array()
        fun read(title: String) = { _: SourceFile, at: Long, n: Int -> dataWin(title).copyOfRange(at.toInt(), at.toInt() + n) }
        val maker = port.copy(data = port.data.copy(include = listOf("*.win"), requiredFiles = listOf("data.win")))
        assertEquals("in", find(maker, files("in/data.win"), read("Some Game")).root)
        val e = assertThrows(WrongBuildException::class.java) { find(maker, files("in/data.win"), read("Downwell")) }
        assertTrue(e.message, "its files say it's Downwell" in e.message!!)
        // A runner's recipe also refuses a game whose code isn't in its data.
        fun part(code: Boolean?) = { f: SourceFile, at: Long, n: Int ->
            val b = GameMakerFileTest.data("Some Game", code)
            if (at >= b.size) ByteArray(0) else b.copyOfRange(at.toInt(), minOf(b.size, at.toInt() + n)).also { assertEquals("in/data.win", f.path) }
        }
        val runner = maker.copy(gameMakerRunner = true)
        assertEquals(false, find(runner, files("in/data.win"), part(true)).found.gameMaker!!.compiled)
        val yyc = assertThrows(WrongBuildException::class.java) { find(runner, files("in/data.win"), part(false)) }
        assertTrue(yyc.message, "YYC" in yyc.message!! && "Your files weren't changed" in yyc.message!!)
        // One without a title can't tell.
        assertEquals("in", find(maker, files("in/data.win")).root)
    }

    @Test fun `a NET runner refuses a game only Windows can run`() {
        val runner = port.copy(dotNetRunner = true, data = port.data.copy(include = listOf("**"), requiredFiles = listOf("Game.exe")))
        fun part(framework: String) = { f: SourceFile, at: Long, n: Int ->
            val b = dev.porthub.builds.DotNetFileTest.assembly(listOf(framework))
            if (at >= b.size) ByteArray(0) else b.copyOfRange(at.toInt(), minOf(b.size, at.toInt() + n)).also { assertEquals("in/Game.exe", f.path) }
        }
        assertEquals(dev.porthub.builds.GameFramework.FNA, find(runner, files("in/Game.exe"), part("FNA")).found.framework)
        val xna = assertThrows(WrongBuildException::class.java) { find(runner, files("in/Game.exe"), part("Microsoft.Xna.Framework")) }
        assertTrue(xna.message, "XNA" in xna.message!! && "Your files weren't changed" in xna.message!!)
    }

    @Test fun `refuses the build for another system, and leaves out nothing about the player's files`() {
        val head = { f: SourceFile, _: Long, _: Int -> if (f.path == "game/run.exe") windowsProgram() else linuxProgram() }
        assertEquals(setOf(Platform.WINDOWS), find(port, files("game/game.dat", "game/run.exe"), head).found.platforms)
        val e = assertThrows(WrongBuildException::class.java) { find(port, files("game/game.dat", "game/run.x86_64"), head) }
        assertTrue(e.message, "Linux build" in e.message!! && "Your files weren't changed" in e.message!!)
    }

    @Test fun `a Unity game must be the version its setup is for`() {
        val r = recipes.first { it.unity != null && it.unity!!.il2cpp == null && it.platform == Platform.WINDOWS }
        val data = r.unity!!.dataDir
        val all = files("$data/globalgamemanagers", "$data/Managed/Assembly-CSharp.dll")
        fun head(version: String) = { f: SourceFile, _: Long, _: Int -> if (f.path.endsWith("managers")) "\u0000\u0000$version\u0000".toByteArray() else ByteArray(0) }
        assertEquals(r.unity!!.player.version, find(r, all, head(r.unity!!.player.version)).found.unity)
        assertThrows(WrongBuildException::class.java) { find(r, all, head("5.0.0f1")) }
    }

    @Test fun `refuses files Android can't hold or measure`() {
        assertThrows(IOException::class.java) { find(port, files("game.dat", "GAME.dat")) }
        assertThrows(IOException::class.java) { find(port, listOf(SourceFile("game.dat", -1, 1))) }
        for (bad in listOf("..", "a/b", "a\\b", ".")) assertThrows(bad, IOException::class.java) { LocalCheck.safeName(bad) }
        assertEquals("a b.dat", LocalCheck.safeName("a b.dat"))
    }

    /** A folder with just what each real recipe requires is found, and its copy passes the check the next step makes. */
    @Test fun `every supported recipe takes a folder the later steps accept`() {
        val supported = recipes.filter(LocalCheck::supports)
        assertTrue("${supported.size}", supported.size >= 70)
        for (r in supported) {
            val required = r.data.requiredFiles.ifEmpty { listOf("${r.unity!!.dataDir}/x") } + listOfNotNull(r.data.rootMarker?.let { "$it/x" })
            // Some name a folder, or a file whose folder the include list knows.
            val globs = LocalCheck.wanted(r).map(DataPlacer::globToRegex)
            val made = required.map { q -> (listOf(q, "$q/x") + LocalCheck.wanted(r).map { it.replace("**", q) }).firstOrNull { p -> globs.any { it.matches(p) } } ?: q }
            for (around in listOf("", "Games/Mine/")) {
                val build = find(r, files(*made.map { around + it }.toTypedArray()))
                assertEquals("${r.id}: ${build.missing}", emptyList<String>(), build.missing)
                val copy = tmp.newFolder()
                build.files.forEach { File(copy, it.path).apply { parentFile!!.mkdirs(); writeText("0123456789") } }
                assertEquals(r.id, emptyList<String>(), DataPlacer.planFiles(copy, r.data).missing)
            }
        }
    }

    @Test fun `games with checks of their own aren't taken`() {
        assertFalse(LocalCheck.supports(port.copy(unavailable = "gone")))
        assertFalse(LocalCheck.supports(port.copy(data = port.data.copy(requiredFiles = emptyList()))))
        assertFalse(LocalCheck.supports(RecipeRepository.parse(File("../tools/hades-runner/recipe.json").readText()).first()))
    }

    @Test fun `a copy of the player's files never passes for a download`() {
        val store = request(port)
        assertNotEquals(store.selection, store.copy(local = true).selection)
    }
}
