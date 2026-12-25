package dev.porthub.gog

import dev.porthub.gog.GogCloudSaves.Place
import dev.porthub.ports.SaveSpec
import dev.porthub.saves.SaveStatus
import dev.porthub.saves.SaveSync
import dev.porthub.saves.Side
import dev.porthub.steam.SteamCloudSaves
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class GogCloudSavesTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Stored(val packed: ByteArray, val saved: String?, val md5: String = GogCloudSaves.md5(packed))

    private val stored = LinkedHashMap<String, Stored>()
    private val asked = ArrayList<String>()
    private var goodToken = "t1"
    private var renewed = 0
    private var damage = false

    private fun gzip(text: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()
    private fun text(name: String) = GZIPInputStream(ByteArrayInputStream(stored.getValue(name).packed)).readBytes().decodeToString()
    private fun put(name: String, text: String, saved: String? = "2025-01-02T03:04:05+00:00") { stored[name] = Stored(gzip(text), saved) }

    /** GOG's side, as gogdl knows it. */
    private val server = Interceptor { chain ->
        val q = chain.request()
        val at = q.url.pathSegments.drop(3).joinToString("/")
        asked += "${q.method} $at"
        assertEquals("v1/u 1/c1", q.url.pathSegments.take(3).joinToString("/"))
        fun answer(code: Int, body: ByteArray = ByteArray(0), vararg headers: Pair<String, String?>) =
            Response.Builder().request(q).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body.toResponseBody())
                .apply { headers.forEach { (k, v) -> if (v != null) header(k, v) } }.build()
        when {
            q.header("Authorization") != "Bearer $goodToken" -> answer(401)
            q.method == "PUT" -> {
                val body = Buffer().also { q.body!!.writeTo(it) }.readByteArray()
                assertEquals("gzip", q.header("Content-Encoding"))
                assertEquals(GogCloudSaves.md5(body), q.header("Etag"))
                stored[at] = Stored(body, q.header("X-Object-Meta-LocalLastModified"))
                answer(200)
            }
            at.isEmpty() -> if (stored.isEmpty()) answer(404) else answer(200, stored.entries.joinToString(",", "[", "]") { (n, s) ->
                """{"name":"$n","hash":"${s.md5}","last_modified":"2025-06-01T00:00:00.123456+00:00","bytes":${s.packed.size}}"""
            }.toByteArray())
            else -> stored[at]?.let {
                answer(200, if (damage) it.packed + 1 else it.packed, "Content-Encoding" to "gzip", "X-Object-Meta-LocalLastModified" to it.saved)
            } ?: answer(404)
        }
    }

    private val indexes by lazy { File(tmp.root, "index") }
    private val places = listOf(Place("saves", "%WinAppDataLocalLow%Dev/Game/"))
    private val cloud by lazy {
        GogCloudSaves(OkHttpClient.Builder().addInterceptor(server).build(), indexes) { _, again ->
            if (again) renewed++
            GogCloudSaves.Access("u 1", "c1", if (renewed > 0) "t2" else "t1", places)
        }.of("42")
    }
    private val root by lazy { tmp.newFolder("saves") }
    private val spec = SaveSpec("%WinAppDataLocalLow%Dev/Game/Slots/", "x", listOf("logs/"), true)
    private val sync by lazy {
        SaveSync(cloud, spec, root, File(tmp.root, "backups"), File(tmp.root, "state.json"), File(tmp.root, "staging"),
            place = { SteamCloudSaves.localPath(it, spec) }, sendNew = { true })
    }
    private fun list() = runBlocking { cloud.list() }

    @Test fun aSyncBringsTheSavesOfThisFolderAndSendsChangesBack() {
        put("saves/Slots/a b.sav", "one"); put("saves/Slots/logs/x", "log"); put("saves/settings.ini", "s"); put("other/Slots/z.sav", "z")
        assertEquals(Side.CLOUD, runBlocking { sync.sync(null, { null }, {}, {}) }!!.from)
        val here = File(root, "a b.sav")
        assertEquals("one", here.readText())
        assertEquals(listOf("a b.sav"), root.list()!!.toList())
        assertEquals("the time the save was made, not when it was sent", 1735787045000L, here.lastModified())
        assertNull(runBlocking { sync.sync(null, { null }, {}, {}) }!!.from)

        here.writeText("two"); here.setLastModified(1735787099000L)
        assertEquals(Side.DEVICE, runBlocking { sync.sync(null, { null }, {}, {}) }!!.from)
        assertEquals("two", text("saves/Slots/a b.sav"))
        assertEquals("2025-01-02T03:04:59+00:00", stored.getValue("saves/Slots/a b.sav").saved)
        assertTrue(File(tmp.root, "backups").list()!!.any { it.endsWith("GOG Cloud") })
        assertEquals(SaveStatus.Kind.SYNCED, sync.look(list()).kind)
        assertEquals("s", text("saves/settings.ini"))
        assertTrue(asked.none { it.startsWith("DELETE") })
    }

    private fun device(path: String, text: String) = File(root, path).apply { parentFile?.mkdirs(); writeText(text) }
    private fun sync(want: Side? = null, answer: Side? = null) = runBlocking { sync.sync(want, { answer }, {}, {}) }

    @Test fun theFirstUploadFillsAnEmptyCloud() {
        device("one/a.dat", "1"); device("b.dat", "2"); device("logs/x.txt", "log"); device("empty.dat", "")
        assertEquals(SaveStatus.Kind.LOCAL_ONLY, sync.look(list()).kind)
        assertThrows(IOException::class.java) { sync(Side.CLOUD) }
        val r = sync(Side.DEVICE)!!
        assertEquals(Side.DEVICE, r.from); assertEquals(2, r.files); assertNull("nothing was replaced", r.backup)
        assertEquals(setOf("saves/Slots/one/a.dat", "saves/Slots/b.dat"), stored.keys)
        assertEquals("1", text("saves/Slots/one/a.dat"))
        assertEquals(SaveStatus.Kind.SYNCED, sync.look(list()).kind); assertEquals(SaveStatus.Kind.SYNCED, sync.look(null).kind)
        assertNull(sync()!!.from)
    }

    @Test fun aNewSlotGoesAlongLater() {
        device("a.dat", "1"); sync()
        device("a.dat", "2"); device("two/new.dat", "n")
        assertEquals(SaveStatus.Kind.CHANGED, sync.look(list()).kind); assertEquals(SaveStatus.Kind.CHANGED, sync.look(null).kind)
        assertEquals(2, sync()!!.files); assertEquals("n", text("saves/Slots/two/new.dat"))
        device("three/new.dat", "m"); assertEquals(SaveStatus.Kind.CHANGED, sync.look(list()).kind)
        put("saves/Slots/a.dat", "pc")
        assertEquals("the cloud's change comes first", Side.CLOUD, sync()!!.from)
        assertEquals("pc", File(root, "a.dat").readText()); assertEquals("m", File(root, "three/new.dat").readText())
        assertEquals(Side.DEVICE, sync()!!.from); assertEquals("pc", text("saves/Slots/a.dat"))
    }

    @Test fun aCloudThatWasEmptiedIsNotFilledUnasked() {
        device("a.dat", "1"); sync(); stored.clear()
        assertThrows(IOException::class.java) { sync() }
        assertEquals(0, stored.size)
    }

    @Test fun anotherProgramsPackingOfTheSameSaveIsNoChange() {
        put("saves/Slots/a.sav", "one"); File(root, "a.sav").writeText("one")
        val other = stored.getValue("saves/Slots/a.sav").packed.copyOf().also { it[9] = 3 } // another system's mark
        stored["saves/Slots/a.sav"] = Stored(other, null)
        val f = list().single()
        assertEquals(3, f.size); assertEquals(1748736000L, f.timestamp)
        assertEquals(SaveStatus.Kind.SYNCED, sync.look(list()).kind)
    }

    @Test fun filesAreLookedIntoOnceAndAgainWhenTheyChange() {
        put("saves/a", "1"); put("saves/b", "2")
        list(); asked.clear(); list()
        assertEquals(listOf("GET "), asked)
        put("saves/b", "3"); asked.clear(); list()
        assertEquals(listOf("GET ", "GET saves/b"), asked)
    }

    @Test fun deletedAndUnsafeFilesAreLeftOut() {
        put("saves/a", "1"); put("saves/../b", "2"); put("saves", "3")
        stored["saves/gone"] = Stored(ByteArray(0), null, "aadd86936a80ee8a369579c3926f1b3c")
        assertEquals(listOf("%WinAppDataLocalLow%Dev/Game/a"), list().map { it.path })
        stored.clear(); assertEquals(0, list().size)
    }

    @Test fun damageOnTheWayStopsIt() {
        put("saves/a", "1"); damage = true
        assertThrows(IOException::class.java) { list() }
        damage = false; assertEquals(1, list().size)
    }

    @Test fun aRefusedTokenIsRenewedOnce() {
        put("saves/a", "1"); goodToken = "t2"
        assertEquals(1, list().size); assertEquals(1, renewed)
        goodToken = "none"
        assertThrows(IOException::class.java) { list() }
    }

    @Test fun placesComeFromGogsSettingsForTheGame() {
        fun of(cloud: String) = GogCloudSaves.places(Json.parseToJsonElement("""{"content":{"Windows":{"cloudStorage":$cloud}}}""").jsonObject)
        assertEquals(
            listOf(Place("saves", "%WinAppDataLocalLow%Dodge Roll/Enter the Gungeon/"), Place("cfg", "%WinMyDocuments%")),
            of("""{"enabled":true,"locations":[{"name":"saves","location":"<?APPLICATION_DATA_LOCAL_LOW?>\\Dodge Roll\\Enter the Gungeon"},
                {"name":"cfg","location":"<?DOCUMENTS?>"},{"name":"odd","location":"<?NEW_ONE?>/x"}]}"""),
        )
        assertEquals(emptyList<Place>(), of("""{"enabled":false,"locations":[{"name":"saves","location":"<?DOCUMENTS?>/x"}]}"""))
        assertEquals(emptyList<Place>(), GogCloudSaves.places(Json.parseToJsonElement("{}").jsonObject))
    }

    @Test fun namesInTheCloudAreThePlacesTurnedRound() {
        assertEquals("saves/a/b", GogCloudSaves.name("%WinAppDataLocalLow%dev/game/a/b", places))
        assertNull(GogCloudSaves.name("%WinAppDataLocalLow%Dev/Other", places)); assertNull(GogCloudSaves.name("%WinAppDataLocalLow%Dev/Game/../x", places))
    }

    @Test fun timesWithAndWithoutAZone() {
        assertEquals(1735787045L, GogCloudSaves.time("2025-01-02T04:04:05+01:00"))
        assertEquals(1735787045L, GogCloudSaves.time("2025-01-02T03:04:05.250000"))
        assertNull(GogCloudSaves.time("yesterday"))
    }

    @Test fun recipesSayWhichOfGogsFilesBelongToThem() {
        assertEquals("%A%x/", SaveSpec("%A%x/", "t", upload = true).forGog()!!.cloud)
        assertEquals("not tested with GOG yet", false, SaveSpec("%A%x/", "t", upload = true).forGog()!!.upload)
        assertNull("Steam's own names say nothing about GOG's", SaveSpec("", "t").forGog())
        assertEquals("%B%", SaveSpec("", "t", gog = "%B%", gogUpload = true).forGog()!!.run { assertTrue(upload); cloud })
    }
}
