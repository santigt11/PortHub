package dev.porthub.saves

import dev.porthub.ports.SaveSpec
import dev.porthub.saves.SaveStatus.Kind
import dev.porthub.steam.SteamCloudSaves.CloudFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class SaveStatusTest {
    @get:Rule val tmp = TemporaryFolder()

    private val files = LinkedHashMap<String, String>()
    private var take = Int.MAX_VALUE
    private var clock = 1000L
    private fun listed() = files.map { (p, t) -> CloudFile("%Root%$p", p, t.length, 5, MessageDigest.getInstance("SHA-1").digest(t.toByteArray())) }
    private val cloud = object : CloudTransport {
        override suspend fun list() = listed()
        override suspend fun download(file: CloudFile, dest: File) = dest.writeText(files.getValue(file.name))
        override suspend fun upload(files: Map<CloudFile, File>, onProgress: (String) -> Unit) {
            files.entries.take(take).forEach { (c, f) -> this@SaveStatusTest.files[c.name] = f.readText() }
        }
    }
    private val root by lazy { File(tmp.root, "saves").apply { mkdirs() } }
    private val state by lazy { File(tmp.root, "state.json") }
    private val engine by lazy {
        SaveSync(cloud, SaveSpec("%Root%", "x", listOf("logs/"), true), root, File(tmp.root, "backups"), state, File(tmp.root, "staging"), now = { clock })
    }
    private fun sync() = runBlocking { engine.sync(null, { null }, {}, {}) }
    private fun device(path: String, text: String) = File(root, path).apply { parentFile?.mkdirs(); writeText(text) }
    private fun kind(seen: Boolean = false) = engine.look(if (seen) listed() else null).kind

    @Test fun beforeAnySync() {
        assertEquals(Kind.NOT_SYNCED, kind())
        device("logs/a.txt", "log"); assertEquals(Kind.NOT_SYNCED, kind())
        device("a.sav", "one"); assertEquals(Kind.LOCAL_ONLY, kind()); assertEquals(Kind.LOCAL_ONLY, kind(seen = true))
        assertEquals(Kind.NOT_SYNCED, engine.look(null, shared = true).kind)
        files["a.sav"] = "pc"; assertEquals(Kind.CONFLICT, kind(seen = true))
        files["a.sav"] = "one"; assertEquals(Kind.SYNCED, kind(seen = true))
        File(root, "a.sav").delete(); assertEquals(Kind.CLOUD_NEWER, kind(seen = true))
    }

    @Test fun afterASync() {
        files["a.sav"] = "one"; sync()
        assertEquals(Kind.SYNCED, kind()); assertEquals(1000L, engine.look(null).at)
        files["a.sav"] = "two"
        assertEquals("only this device's side is known without the cloud", Kind.SYNCED, kind())
        assertEquals(Kind.CLOUD_NEWER, kind(seen = true))
        device("a.sav", "here"); assertEquals(Kind.CHANGED, kind()); assertEquals(Kind.CONFLICT, kind(seen = true))
        files["a.sav"] = "one"; assertEquals(Kind.CHANGED, kind(seen = true))
    }

    @Test fun slotsOnlyThisDeviceHasAreCounted() {
        files["a.sav"] = "one"; sync()
        device("b.sav", "new slot"); device("settings.ini", "x"); device("logs/c.sav", "x")
        val s = engine.look(listed())
        assertEquals(Kind.SYNCED, s.kind); assertEquals(1, s.extra); assertTrue(s.detail, "1 save file is only on this device" in s.detail)
    }

    @Test fun aPartUploadIsNotASuccessfulSync() {
        files["a.sav"] = "a"; files["b.sav"] = "b"; sync()
        device("a.sav", "a2"); device("b.sav", "b2"); take = 1; clock = 9000
        assertThrows(IOException::class.java) { sync() }
        assertEquals(1000L, engine.look(null).at); assertEquals(Kind.CHANGED, kind())
        take = 9; sync()
        assertEquals(9000L, engine.look(null).at); assertEquals(Kind.SYNCED, kind())
    }

    @Test fun aCutOffSyncShowsAndLookingChangesNothing() {
        files["a.sav"] = "one"; sync()
        val cut = SyncState(engine.read().base, 1000, PendingDownload("gone", emptyList(), listOf("a.sav"), emptyMap()))
        state.writeText(dev.porthub.ports.PortJson.encodeToString(SyncState.serializer(), cut))
        val before = state.readText()
        assertEquals(Kind.CUT_OFF, kind(seen = true)); assertEquals(before, state.readText()); assertTrue(File(root, "a.sav").isFile)
    }
}
