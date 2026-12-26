package dev.porthub.saves

import dev.porthub.ports.SaveSpec
import dev.porthub.steam.SteamCloudSaves.CloudFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class SaveSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeCloud : CloudTransport {
        val files = LinkedHashMap<String, Pair<ByteArray, Long>>()
        var uploads = 0
        var takeOnly = Int.MAX_VALUE
        var corrupt = false
        var beforeList: (Int) -> Unit = {}
        private var lists = 0
        fun put(path: String, text: String, time: Long = 1000) { files["%Root%$path"] = text.toByteArray() to time }
        fun text(path: String) = files["%Root%$path"]?.first?.decodeToString()
        override suspend fun list(): List<CloudFile> {
            beforeList(++lists)
            return files.map { (p, f) -> CloudFile(p, p, f.first.size, f.second, MessageDigest.getInstance("SHA-1").digest(f.first)) }
        }
        override suspend fun download(file: CloudFile, dest: File) {
            dest.writeBytes(files.getValue(file.path).first.let { if (corrupt) ByteArray(it.size) else it })
        }
        override suspend fun newFile(path: String) = CloudFile(path, path, 0, 0, ByteArray(0))
        override suspend fun upload(files: Map<CloudFile, File>, onProgress: (String) -> Unit) {
            uploads++
            files.entries.take(takeOnly).forEach { (c, f) -> this.files[c.path] = f.readBytes() to 2000L }
            if (takeOnly < files.size) throw IOException("connection lost")
        }
    }

    private val cloud = FakeCloud()
    private lateinit var root: File
    private lateinit var backups: File
    private lateinit var state: File
    private var asked = 0

    @Before fun folders() { root = tmp.newFolder("saves"); backups = File(tmp.root, "backups"); state = File(tmp.root, "state/a.json") }

    private fun engine(upload: Boolean = true) =
        SaveSync(cloud, SaveSpec("%Root%", "x", listOf("logs/"), upload), root, backups, state, File(tmp.root, "staging"))

    private fun sync(answer: Side? = null, upload: Boolean = true, want: Side? = null, safe: () -> Unit = {}) =
        runBlocking { engine(upload).sync(want, { asked++; answer }, { safe() }, {}) }

    private fun device(path: String, text: String) = File(root, path).apply { parentFile?.mkdirs(); writeText(text) }
    private fun backup(side: String) = backups.listFiles().orEmpty().single { side in it.name }

    @Test fun firstSyncOntoAnEmptyDeviceDownloadsWithoutAsking() {
        cloud.put("a.sav", "one"); cloud.put("sub/b.sav", "two"); cloud.put("logs/x", "log")
        assertEquals(Side.CLOUD, sync()!!.from)
        assertEquals("two", File(root, "sub/b.sav").readText())
        assertFalse(File(root, "logs").exists())
        assertEquals(0, asked)
        assertNull(sync()!!.from)
    }

    /** As for a Steam game whose recipe names the files that may be new. */
    private fun withNew() = SaveSpec("%Root%", "x", listOf("logs/"), upload = true, new = listOf("SavedGames/save*.cfg")).let { spec ->
        SaveSync(cloud, spec, root, backups, state, File(tmp.root, "staging"), sendNew = spec::mayBeNew)
    }

    @Test fun anEmptyCloudGetsTheSavesTheRecipeNamesAndNothingElse() = runBlocking {
        device("Prefs/settings.cfg", "s"); assertEquals("settings alone are no saves", SaveStatus.Kind.NOT_SYNCED, withNew().look(emptyList()).kind)
        device("SavedGames/save_1.cfg", "one"); device("SavedGames/save_1.cfg.bak", "old"); assertEquals(SaveStatus.Kind.LOCAL_ONLY, withNew().look(emptyList()).kind); device("licenses/a.txt", "l"); device("SavedGames/sub/save_9.cfg", "no")
        assertEquals(Side.DEVICE, withNew().sync(null, { asked++; null }, {}, {})!!.from)
        assertEquals(listOf("%Root%SavedGames/save_1.cfg"), cloud.files.keys.toList())
        assertNull(withNew().sync(null, { asked++; null }, {}, {})!!.from)
        device("SavedGames/save_2.cfg", "two")
        assertEquals(SaveStatus.Kind.CHANGED, withNew().look(cloud.list()).kind)
        assertEquals(Side.DEVICE, withNew().sync(null, { asked++; null }, {}, {})!!.from)
        assertEquals("two", cloud.text("SavedGames/save_2.cfg")); assertEquals(0, asked)
    }

    @Test fun aNewSaveUsesTheMappedCloudPath() = runBlocking {
        val spec = SaveSpec("%Root%", "x", listOf("logs/"), upload = true, new = listOf("**/*.dat"))
        val engine = SaveSync(cloud, spec, root, backups, state, File(tmp.root, "staging"), sendNew = spec::mayBeNew,
            newCloudPath = { path, _ -> "%Root%acct/$path" })
        device("default/user2.dat", "new")
        assertEquals(Side.DEVICE, engine.sync(null, { asked++; null }, {}, {})!!.from)
        assertEquals("new", cloud.text("acct/default/user2.dat"))
    }

    @Test fun aCloudWithSavesIsNotReplacedByNewOnesUnasked() = runBlocking {
        cloud.put("SavedGames/save_1.cfg", "pc"); device("SavedGames/save_1.cfg", "here"); device("SavedGames/save_2.cfg", "two")
        assertNull(withNew().sync(null, { asked++; null }, {}, {}))
        assertEquals(1, asked); assertEquals(1, cloud.files.size); assertEquals("pc", cloud.text("SavedGames/save_1.cfg"))
    }

    @Test fun differentCopiesThatWereNeverSyncedAsk() {
        cloud.put("a.sav", "pc!"); device("a.sav", "dev") // same size
        assertNull(sync(answer = null))
        assertEquals("dev", File(root, "a.sav").readText()); assertEquals("pc!", cloud.text("a.sav"))
        assertEquals(1, asked)
    }

    @Test fun onlyTheSideThatChangedIsCopiedWhateverTheClocksSay() {
        cloud.put("a.sav", "one"); sync()
        device("a.sav", "two").setLastModified(1) // far older than the cloud's time
        assertEquals(Side.DEVICE, sync()!!.from)
        assertEquals("two", cloud.text("a.sav")); assertEquals("one", File(backup("Steam Cloud"), "a.sav").readText())
        cloud.put("a.sav", "thr", time = 1)
        assertEquals(Side.CLOUD, sync()!!.from)
        assertEquals("thr", File(root, "a.sav").readText()); assertEquals("two", File(backup("device"), "a.sav").readText())
        assertEquals(0, asked)
    }

    @Test fun changesOnBothSidesAskEvenInDifferentFiles() {
        cloud.put("a.sav", "a1"); cloud.put("b.sav", "b1"); sync()
        device("a.sav", "a2"); cloud.put("b.sav", "b2")
        assertNull(sync(answer = null)); assertEquals(1, asked)
        assertEquals(Side.CLOUD, sync(answer = Side.CLOUD)!!.from)
        assertEquals("a1", File(root, "a.sav").readText()); assertEquals("b2", File(root, "b.sav").readText())
        assertEquals("a2", File(backup("device"), "a.sav").readText())
    }

    @Test fun nothingIsSentWhileUploadsAreOff() {
        cloud.put("a.sav", "one"); sync(upload = false)
        device("a.sav", "two")
        assertThrows(IOException::class.java) { sync(upload = false) }
        assertEquals(0, cloud.uploads); assertEquals("one", cloud.text("a.sav")); assertEquals("two", File(root, "a.sav").readText())
    }

    @Test fun aDeletionIsNeverPassedOn() {
        cloud.put("a.sav", "a"); cloud.put("b.sav", "b"); sync()
        cloud.files.remove("%Root%b.sav")
        assertEquals(1, sync()!!.goneFromCloud); assertEquals("b", File(root, "b.sav").readText())
        File(root, "a.sav").delete()
        assertEquals(Side.CLOUD, sync()!!.from); assertEquals("a", File(root, "a.sav").readText())
        assertEquals(0, cloud.uploads)
    }

    @Test fun aPartUploadIsReportedAndFinishedNextTime() {
        cloud.put("a.sav", "a1"); cloud.put("b.sav", "b1"); sync()
        device("a.sav", "a2"); device("b.sav", "b2"); cloud.takeOnly = 1
        val e = assertThrows(IOException::class.java) { sync() }
        assertTrue(e.message!!, "1 of 2" in e.message!!)
        cloud.takeOnly = Int.MAX_VALUE
        val r = sync()!!
        assertEquals(Side.DEVICE, r.from); assertEquals(1, r.files); assertEquals("b2", cloud.text("b.sav")); assertEquals(0, asked)
    }

    @Test fun aChangeInTheCloudMeanwhileStopsIt() {
        cloud.put("a.sav", "one"); sync()
        device("a.sav", "two")
        var n = 0
        cloud.beforeList = { if (++n == 2) cloud.put("a.sav", "pc2") }
        assertThrows(IOException::class.java) { sync() }
        assertEquals(0, cloud.uploads); assertEquals("pc2", cloud.text("a.sav")); assertEquals("two", File(root, "a.sav").readText())
        assertFalse(backups.exists())
    }

    @Test fun damagedDownloadsAndOpenGamesChangeNothing() {
        cloud.put("a.sav", "one"); sync()
        cloud.put("a.sav", "two"); cloud.corrupt = true
        assertThrows(IOException::class.java) { sync() }
        cloud.corrupt = false
        assertThrows(IOException::class.java) { sync { throw IOException("open") } }
        assertEquals("one", File(root, "a.sav").readText())
    }

    private fun sync(safe: () -> Unit) = sync(null, true, null, safe)

    private fun cutOff(nowOnDevice: String) {
        cloud.put("a.sav", "one"); sync()
        val old = File(backups, "cut").apply { mkdirs() }; File(old, "a.sav").writeText("one")
        val sha = MessageDigest.getInstance("SHA-1").digest("new".toByteArray()).joinToString("") { "%02x".format(it) }
        device("a.sav", nowOnDevice); device("b.sav", "new")
        val s = engine().read().copy(pending = PendingDownload(old.path, listOf("a.sav"), listOf("b.sav"), mapOf("a.sav" to sha, "b.sav" to sha)))
        state.writeText(dev.porthub.ports.PortJson.encodeToString(SyncState.serializer(), s))
    }

    @Test fun aCutOffDownloadIsUndone() {
        cutOff("new"); assertNull(sync()!!.from)
        assertEquals("one", File(root, "a.sav").readText()); assertFalse(File(root, "b.sav").exists())
    }

    @Test fun savesPlayedAfterACutOffDownloadAreLeftAlone() {
        cutOff("played"); sync()
        assertEquals("played", cloud.text("a.sav")); assertEquals("played", File(root, "a.sav").readText())
    }

    @Test fun aBackupCanBeRestoredAndTheCurrentSavesAreKept() {
        cloud.put("a.sav", "one"); sync(); cloud.put("a.sav", "two"); sync()
        val old = backup("device")
        val kept = runBlocking { engine().restore(old) {} }
        assertEquals("one", File(root, "a.sav").readText()); assertEquals("two", File(kept!!, "a.sav").readText())
        assertThrows(IOException::class.java) { runBlocking { engine().restore(root) {} } }
    }

    @Test fun anUnreadableRecordStopsInsteadOfGuessing() {
        cloud.put("a.sav", "one"); state.parentFile!!.mkdirs(); state.writeText("{broken")
        assertThrows(IOException::class.java) { sync() }
        assertFalse(File(root, "a.sav").exists())
    }

    @Test fun askingForOneDirectionStillWarnsBeforeReplacingTheChangedCopy() {
        cloud.put("a.sav", "one"); sync(); device("a.sav", "two")
        assertNull(sync(answer = null, want = Side.CLOUD)); assertEquals(1, asked)
        assertEquals("two", File(root, "a.sav").readText())
        assertEquals(Side.CLOUD, sync(answer = Side.CLOUD, want = Side.CLOUD)!!.from)
        assertEquals("one", File(root, "a.sav").readText()); assertEquals("two", File(backup("device"), "a.sav").readText())
        device("a.sav", "thr"); assertEquals(Side.DEVICE, sync(want = Side.DEVICE)!!.from); assertEquals(2, asked)
    }

    @Test fun exportedSavesCanBeImportedAgain() {
        cloud.put("s/a.sav", "one"); sync()
        device("s/new.sav", "slot"); device("game/data.bin", "not a save")
        val zip = File(tmp.root, "x.zip")
        assertEquals(2, runBlocking { engine().export(zip) {} })
        device("s/a.sav", "two")
        val kept = runBlocking { zip.inputStream().use { engine().import(it) {} } }
        assertEquals("one", File(root, "s/a.sav").readText()); assertEquals("two", File(kept!!, "s/a.sav").readText())
        assertEquals(0, cloud.uploads)
    }

    @Test fun badZipsChangeNothing() {
        device("a.sav", "one")
        fun zip(name: String) = java.io.ByteArrayOutputStream().also { o ->
            java.util.zip.ZipOutputStream(o).use { it.putNextEntry(java.util.zip.ZipEntry(name)); it.write(1) }
        }.toByteArray()
        for (bytes in listOf(zip("../evil"), zip("C:/evil"), "no zip".toByteArray())) {
            assertThrows(Exception::class.java) { runBlocking { engine().import(bytes.inputStream()) {} } }
        }
        assertEquals(listOf("a.sav"), root.list()!!.toList()); assertFalse(File(tmp.root, "evil").exists())
    }

    @Test fun aSaveWrittenMomentsAgoIsNoticed() {
        val f = device("a.sav", "one")
        assertTrue(engine().justWritten())
        f.setLastModified(System.currentTimeMillis() - 60_000)
        assertFalse(engine().justWritten())
        device("logs/x", "log")
        assertFalse(engine().justWritten())
    }

    /** A game that keeps its own saves (Hades): [root] is only a copy of them. */
    private val game = HashMap<String, String>()
    private var gameOpen = false
    private fun handOver(answer: Side? = null) = runBlocking {
        root.deleteRecursively(); root.mkdirs()
        game.forEach { (name, text) -> device(name, text) }
        SaveSync(
            cloud, SaveSpec("", "", upload = true), root, backups, state, File(tmp.root, "staging"),
            place = { it.substringAfterLast('/').takeIf { n -> n.endsWith(".sav") } },
            deliver = { names -> if (gameOpen) throw IOException("Quit the game"); names.forEach { game[it] = File(root, it).readText() } },
        ).sync(null, { asked++; answer }, {}, {})
    }

    @Test fun aGameThatKeepsItsOwnSavesGetsAndSendsThem() {
        cloud.put("Hades/1.sav", "pc"); cloud.put("Hades/other", "x")
        assertEquals(Side.CLOUD, handOver()!!.from)
        assertEquals(mapOf("1.sav" to "pc"), game.toMap())
        game["1.sav"] = "played"
        assertEquals(Side.DEVICE, handOver()!!.from)
        assertEquals("played", cloud.text("Hades/1.sav"))
        assertEquals("pc", File(backup("Steam Cloud"), "1.sav").readText())
        assertEquals(0, asked)
    }

    @Test fun playingWhileTheQuestionIsOpenStopsTheSync() {
        cloud.put("Hades/1.sav", "pc"); game["1.sav"] = "here"; device("1.sav", "here")
        for (answer in Side.entries) assertThrows(IOException::class.java) { runBlocking {
            SaveSync(cloud, SaveSpec("", "", upload = true), root, backups, state, File(tmp.root, "staging"), place = { it.substringAfterLast('/') },
                deliver = { game["1.sav"] = "lost" }, unchanged = { if (game["1.sav"] != "here") throw IOException("changed") },
            ).sync(null, { game["1.sav"] = "played"; answer }, {}, {})
        } }
        assertEquals("played", game["1.sav"]); assertEquals("pc", cloud.text("Hades/1.sav"))
    }

    @Test fun aSaveTheGameRefusedIsNotTakenForSynced() {
        cloud.put("Hades/1.sav", "one"); handOver()
        cloud.put("Hades/1.sav", "two"); gameOpen = true
        assertThrows(IOException::class.java) { handOver() }
        assertEquals("one", game["1.sav"])
        gameOpen = false
        // Still the cloud's turn: the old save must not go up over the new one.
        assertEquals(Side.CLOUD, handOver()!!.from)
        assertEquals("two", game["1.sav"]); assertEquals("two", cloud.text("Hades/1.sav"))
    }

    @Test fun aHandOverCutOffHalfwayIsDoneAgain() {
        cloud.put("Hades/1.sav", "one"); handOver()
        cloud.put("Hades/1.sav", "two")
        val old = state.readText()
        handOver()
        // As if PortHub was closed after the game got the save and before that was written down.
        val kept = backup("device")
        val base = dev.porthub.ports.PortJson.decodeFromString(SyncState.serializer(), old)
        state.writeText(dev.porthub.ports.PortJson.encodeToString(SyncState.serializer(), base.copy(
            pending = PendingDownload(kept.path, listOf("1.sav"), emptyList(), mapOf("1.sav" to SaveSync.sha1(File(root, "1.sav")))))))
        assertEquals(Side.CLOUD, handOver()!!.from)
        assertEquals("two", game["1.sav"]); assertEquals(0, asked)
    }
}
