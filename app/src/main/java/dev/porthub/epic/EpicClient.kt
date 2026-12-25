package dev.porthub.epic

import android.content.Context
import android.net.Uri
import android.util.Base64
import dev.porthub.diagnostics.Log
import dev.porthub.security.KeystoreCipher
import dev.porthub.security.SecretCodec
import dev.porthub.security.clearWebSignIns
import dev.porthub.security.getSecret
import dev.porthub.security.putSecret
import dev.porthub.security.sealLegacy
import dev.porthub.builds.BuildPaths
import dev.porthub.builds.BuildRequest
import dev.porthub.builds.FileEntry
import dev.porthub.builds.Platform
import dev.porthub.builds.StoreBuild
import dev.porthub.builds.accountKey
import dev.porthub.builds.hex
import dev.porthub.store.LibraryGame
import dev.porthub.store.SpeedMeter
import dev.porthub.store.Store
import dev.porthub.store.StoreDownloader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Epic Games Store: launcher OAuth, library, and a chunk downloader (modelled on Legendary).
 * Only the tokens are stored. Encrypted (DRM'd chunk) manifests aren't supported.
 */
class EpicClient(context: Context, private val http: OkHttpClient, private val scope: CoroutineScope) : StoreDownloader {

    private val prefs = context.getSharedPreferences("epic", Context.MODE_PRIVATE)
    private val secrets = SecretCodec(KeystoreCipher()).also { prefs.sealLegacy(it, KEY_ACCESS, KEY_REFRESH) }
    private val cacheFile = File(context.filesDir, "epic_library.json")
    private val tokenLock = Mutex()

    override val platforms = Store.EPIC.platforms!!
    /** The store's own id for the player, for keeping it out of reports. */
    val userId: String? get() = prefs.getString(KEY_USER, null)
    override val account: String? get() = prefs.getString(KEY_USER, null)?.let { accountKey(Store.EPIC, it) }

    private val _signedIn = MutableStateFlow(prefs.getString(KEY_REFRESH, null) != null)
    val signedIn: StateFlow<Boolean> = _signedIn

    private val _library = MutableStateFlow<List<LibraryGame>>(emptyList())
    val library: StateFlow<List<LibraryGame>> = _library

    private val _libraryError = MutableStateFlow(false)
    /** The last try to read the library failed, so the list may be empty or out of date. The sign-in itself is fine. */
    val libraryError: StateFlow<Boolean> = _libraryError

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    init {
        if (_signedIn.value && cacheFile.exists()) runCatching {
            _library.value = LibJson.decodeFromString(ListSerializer(LibraryGame.serializer()), cacheFile.readText())
        }
    }

    // --------------------------------------------------------------------- auth

    /** The page Epic redirects to after login; its body is JSON containing `authorizationCode`. */
    fun isCodePage(url: String) = url.startsWith("https://www.epicgames.com/id/api/redirect")

    /** Pulls the code out of the redirect page's JSON, or accepts a bare pasted code. */
    fun extractCode(textOrJson: String): String? {
        val t = textOrJson.trim().removeSurrounding("\"")
        if (t.startsWith("{")) {
            return runCatching {
                (Json.parseToJsonElement(t).jsonObject["authorizationCode"] as? JsonPrimitive)?.contentOrNull
            }.getOrNull()
        }
        return t.takeIf { it.matches(Regex("[0-9a-fA-F]{32}")) }
    }

    suspend fun completeLogin(code: String) = withContext(Dispatchers.IO) {
        saveTokens(token(FormBody.Builder().add("grant_type", "authorization_code").add("code", code)))
        _signedIn.value = true
        scope.launch { refreshLibrary() }
        Unit
    }

    /** Forgets the tokens and the sign-in page's cookies, and asks Epic to end the session. */
    fun logout() {
        val access = prefs.getSecret(secrets, KEY_ACCESS)
        prefs.edit().clear().apply()
        cacheFile.delete()
        _library.value = emptyList()
        _signedIn.value = false
        _libraryError.value = false
        clearWebSignIns()
        if (access != null) scope.launch(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url("$ACCOUNT/account/api/oauth/sessions/kill/$access")
                    .header("Authorization", "bearer $access")
                    .header("User-Agent", USER_AGENT)
                    .delete().build()
                http.newCall(req).execute().use { Log.i(TAG, "sign-out: Epic answered HTTP ${it.code}") }
            }.onFailure { Log.w(TAG, "sign-out: couldn't reach Epic to end the session", it) }
        }
    }

    private suspend fun accessToken(): String = tokenLock.withLock {
        val token = prefs.getSecret(secrets, KEY_ACCESS)
        if (token != null && System.currentTimeMillis() < prefs.getLong(KEY_EXPIRES, 0)) return token
        val refresh = prefs.getSecret(secrets, KEY_REFRESH) ?: error("Not signed in to Epic. Please sign in again.")
        val j = token(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh))
        saveTokens(j)
        (j["access_token"] as JsonPrimitive).content
    }

    private fun token(form: FormBody.Builder): JsonObject {
        val basic = Base64.encodeToString("$CLIENT_ID:$CLIENT_SECRET".toByteArray(), Base64.NO_WRAP)
        val req = Request.Builder().url("$ACCOUNT/account/api/oauth/token")
            .header("Authorization", "Basic $basic")
            .header("User-Agent", USER_AGENT)
            .post(form.add("token_type", "eg1").build())
            .build()
        val j = http.newCall(req).execute().use { Json.parseToJsonElement(it.body.string()).jsonObject }
        j.str("errorCode")?.let { error("Epic sign-in failed: ${j.str("errorMessage") ?: it}") }
        return j
    }

    private fun saveTokens(j: JsonObject) {
        val expires = j.str("expires_at")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
            ?: (System.currentTimeMillis() + 2 * 3600_000)
        prefs.edit()
            .putSecret(secrets, KEY_ACCESS, j.str("access_token"))
            .apply { j.str("refresh_token")?.let { putSecret(secrets, KEY_REFRESH, it) } }
            .putLong(KEY_EXPIRES, expires - 120_000)
            .apply { j.str("account_id")?.let { putString(KEY_USER, it) } }
            .putString("display_name", j.str("displayName"))
            .apply()
    }

    val displayName: String? get() = prefs.getString("display_name", null)

    // ------------------------------------------------------------------ library

    suspend fun refreshLibrary() = withContext(Dispatchers.IO) {
        if (_loading.value || !_signedIn.value) return@withContext
        _loading.value = true
        try {
            val records = ArrayList<JsonObject>()
            var cursor: String? = null
            do {
                val url = "$LIBRARY/library/api/public/items?includeMetadata=true" +
                    (cursor?.let { "&cursor=${Uri.encode(it)}" } ?: "")
                val j = getJson(url).jsonObject
                j["records"]?.jsonArray?.forEach { records += it.jsonObject }
                cursor = (j["responseMetadata"] as? JsonObject)?.str("nextCursor")
            } while (cursor != null)

            val candidates = records.filter { r ->
                r.str("namespace") != "ue" && !r.str("appName").isNullOrBlank() && r.str("appName") != "1" &&
                    r.str("sandboxType") != "PRIVATE"
            }.distinctBy { it.str("appName") }

            val gate = Semaphore(8)
            val games = coroutineScope {
                candidates.map { r -> async { gate.withPermit { runCatching { catalogGame(r) }.getOrNull() } } }
                    .awaitAll().filterNotNull()
            }.sortedBy { it.name.lowercase() }
            _library.value = games
            _libraryError.value = false
            cacheFile.writeText(LibJson.encodeToString(ListSerializer(LibraryGame.serializer()), games))
            Log.i(TAG, "library: ${records.size} records, ${games.size} games")
        } catch (t: Throwable) {
            Log.e(TAG, "library refresh failed", t)
            if (t !is kotlinx.coroutines.CancellationException) _libraryError.value = true
        } finally {
            _loading.value = false
        }
    }

    /** Title and image from the catalog; null for DLC, mods and non-games. */
    private suspend fun catalogGame(r: JsonObject): LibraryGame? {
        val ns = r.str("namespace")!!
        val id = r.str("catalogItemId")!!
        val url = "$CATALOG/catalog/api/shared/namespace/$ns/bulk/items?id=$id" +
            "&includeDLCDetails=true&includeMainGameDetails=true&country=US&locale=en"
        val item = getJson(url).jsonObject[id] as? JsonObject ?: return null
        if (item["mainGameItem"] is JsonObject) return null // DLC
        val categories = item["categories"]?.jsonArray?.mapNotNull { (it as? JsonObject)?.str("path") }.orEmpty()
        if ("mods" in categories || ("applications" in categories && "games" !in categories)) return null
        val images = item["keyImages"]?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()
        val image = listOf("DieselGameBox", "OfferImageWide", "DieselGameBoxTall", "Thumbnail")
            .firstNotNullOfOrNull { t -> images.firstOrNull { it.str("type") == t }?.str("url") }
        return LibraryGame(
            store = Store.EPIC,
            id = r.str("appName")!!,
            name = item.str("title") ?: return null,
            imageUrl = image,
            meta = mapOf("namespace" to ns, "catalogItemId" to id) +
                listOfNotNull(images.firstOrNull { it.str("type") == "DieselGameBoxTall" }?.str("url")?.let { "tall" to it }),
        )
    }

    // ----------------------------------------------------------------- download

    override suspend fun download(
        game: LibraryGame, request: BuildRequest, dir: File, onSize: (Long, Long) -> Unit, onProgress: (Float, String) -> Unit,
    ): StoreBuild =
        withContext(Dispatchers.IO) {
            check(request.platform in platforms) { "PortHub only downloads Windows files from Epic" }
            dir.mkdirs()
            onProgress(0f, "Fetching the manifest…")
            val (info, manifests, raw) = manifest(game)
            val manifest = EpicManifest.parse(raw)
            val baseUrls = manifests.map { it.str("uri")!!.substringBeforeLast('/') }.distinct()

            val files = BuildPaths.unique(
                manifest.files.filter { it.symlink == null }.map { it.copy(name = BuildPaths.normalize(it.name)) },
                { it.name }, { it.sha1.hex() },
            )
            val total = files.sumOf { it.size }.coerceAtLeast(1)
            onSize(total, files.sumOf { f -> if (File(dir, f.name).length() == f.size) 0L else f.size })
            val done = AtomicLong(0)
            val meter = SpeedMeter()
            fun report(force: Boolean = false) {
                if (meter.shouldEmit(force)) onProgress(done.get().toFloat() / total, meter.line(done.get()))
            }

            val cache = ChunkCache { chunk -> fetchChunk(chunk, manifest.featureLevel, baseUrls) }
            val gate = Semaphore(PARALLEL)
            coroutineScope {
                // Grouping by first chunk keeps files that share chunks close together in time.
                files.sortedBy { it.parts.firstOrNull()?.guidKey ?: "" }.map { f ->
                    async {
                        gate.withPermit {
                            writeFile(dir, f, manifest, cache)
                            done.addAndGet(f.size); report()
                        }
                    }
                }.awaitAll()
            }
            report(force = true)
            onProgress(1f, "Download complete")
            StoreBuild(
                buildId = info.str("buildVersion"),
                version = info.str("buildVersion"),
                manifests = mapOf("manifest" to sha1Hex(raw)),
                files = files.map { FileEntry(it.name, it.size, "sha1:" + it.sha1.hex()) },
            )
        }

    /** Epic's answer about [game]'s current build, where its lists are, and the list itself. */
    private suspend fun manifest(game: LibraryGame): Triple<JsonObject, List<JsonObject>, ByteArray> {
        val ns = game.meta["namespace"] ?: error("Missing Epic namespace; refresh the library")
        val cat = game.meta["catalogItemId"] ?: error("Missing Epic catalog id; refresh the library")
        val info = getJson(
            "$LAUNCHER/launcher/api/public/assets/v2/platform/Windows/namespace/$ns/catalogItem/$cat/app/${game.id}/label/Live"
        ).jsonObject["elements"]!!.jsonArray[0].jsonObject
        val expectedSha = info.str("hash")
        val manifests = info["manifests"]!!.jsonArray.map { it.jsonObject }
        check(manifests.isNotEmpty()) { "Epic returned no manifest for ${game.name}" }

        var manifestBytes: ByteArray? = null
        var altered = false
        for (m in manifests) {
            val params = m["queryParams"]?.jsonArray?.joinToString("&") {
                val p = it.jsonObject; "${p.str("name")}=${p.str("value")}"
            }
            val url = m.str("uri")!! + (params?.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "")
            val bytes = runCatching { getBytes(url, auth = false) }.getOrNull() ?: continue
            // The list says what every file should be, so one that isn't the one Epic named can't be trusted.
            if (expectedSha != null && sha1Hex(bytes) != expectedSha.lowercase()) { altered = true; continue }
            manifestBytes = bytes
            break
        }
        val raw = manifestBytes ?: error(
            if (altered) "Epic's file list for ${game.name} failed its checksum. Try again in a few minutes."
            else "Couldn't download the Epic manifest",
        )
        return Triple(info, manifests, raw)
    }

    /** The files of [game]'s current version as Epic ships them, for somebody who owns it. */
    suspend fun originals(game: LibraryGame): dev.porthub.builds.OriginalList = withContext(Dispatchers.IO) {
        val (info, _, raw) = manifest(game)
        val files = EpicManifest.parse(raw).files.filter { it.symlink == null }
        dev.porthub.builds.OriginalList(
            Store.EPIC, info.str("buildVersion"),
            dev.porthub.vault.OriginalLists.byPath(files, { it.name }, { dev.porthub.builds.Original(it.size, it.sha1.hex()) }),
        )
    }

    private suspend fun writeFile(dir: File, f: EpicFile, manifest: EpicManifest, cache: ChunkCache) {
        val out = File(dir, f.name)
        out.parentFile?.mkdirs()
        if (out.exists() && out.length() == f.size && fileSha1(out).contentEquals(f.sha1)) return
        val part = File(out.path + ".part")
        val md = MessageDigest.getInstance("SHA-1")
        part.outputStream().buffered(1 shl 20).use { os ->
            for (p in f.parts) {
                currentCoroutineContext().ensureActive()
                val chunk = manifest.chunks[p.guidKey] ?: throw IOException("Manifest is missing chunk ${p.guidKey}")
                val data = cache.get(chunk)
                os.write(data, p.offset, p.size)
                md.update(data, p.offset, p.size)
            }
        }
        if (!md.digest().contentEquals(f.sha1)) {
            part.delete()
            throw IOException("Checksum mismatch for ${f.name}")
        }
        out.delete()
        if (!part.renameTo(out)) throw IOException("Couldn't write ${f.name}")
    }

    private suspend fun fetchChunk(c: EpicChunk, featureLevel: Int, baseUrls: List<String>): ByteArray {
        var last: Throwable? = null
        repeat(6) { attempt ->
            val url = baseUrls[attempt % baseUrls.size] + "/" + c.path(featureLevel)
            try {
                return EpicManifest.chunkData(getBytes(url, auth = false))
            } catch (t: Throwable) {
                last = t
                delay(700L * (attempt + 1))
            }
        }
        throw IOException("Chunk ${c.key} failed: ${last?.message}")
    }

    /** Small LRU of decoded chunks (≤1 MiB each) with in-flight de-duplication. */
    private class ChunkCache(private val fetch: suspend (EpicChunk) -> ByteArray) {
        private val lru = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 64
        }
        private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ByteArray>>()

        suspend fun get(c: EpicChunk): ByteArray {
            synchronized(lru) { lru[c.key] }?.let { return it }
            val mine = CompletableDeferred<ByteArray>()
            val existing = inFlight.putIfAbsent(c.key, mine)
            if (existing != null) return existing.await()
            return try {
                val data = fetch(c)
                synchronized(lru) { lru[c.key] = data }
                mine.complete(data)
                data
            } catch (t: Throwable) {
                mine.completeExceptionally(t)
                throw t
            } finally {
                inFlight.remove(c.key)
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private suspend fun getJson(url: String): JsonElement = Json.parseToJsonElement(getBytes(url, auth = true).decodeToString())

    private suspend fun getBytes(url: String, auth: Boolean): ByteArray {
        val b = Request.Builder().url(url).header("User-Agent", USER_AGENT)
        if (auth) b.header("Authorization", "bearer ${accessToken()}")
        return http.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Epic returned HTTP ${r.code} for ${url.substringBefore('?')}")
            r.body.bytes()
        }
    }

    private fun fileSha1(f: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-1")
        f.inputStream().buffered(1 shl 20).use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest()
    }

    private fun sha1Hex(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        private const val TAG = "EpicClient"
        private const val CLIENT_ID = "34a02cf8f4414e29b15921876da36f9a"
        private const val CLIENT_SECRET = "daafbccc737745039dffe53d94fc76cf"
        private const val ACCOUNT = "https://account-public-service-prod03.ol.epicgames.com"
        private const val LIBRARY = "https://library-service.live.use1a.on.epicgames.com"
        private const val CATALOG = "https://catalog-public-service-prod06.ol.epicgames.com"
        private const val LAUNCHER = "https://launcher-public-service-prod06.ol.epicgames.com"
        private const val USER_AGENT = "UELauncher/11.0.1-14907503+++Portal+Release-Live Windows/10.0.19041.1.256.64bit"
        private const val PARALLEL = 8
        private const val KEY_ACCESS = "access_token"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_USER = "account_id"
        private const val KEY_EXPIRES = "expires_at"
        private val LibJson = Json { ignoreUnknownKeys = true }

        val LOGIN_URL = "https://www.epicgames.com/id/login?redirectUrl=" +
            Uri.encode("https://www.epicgames.com/id/api/redirect?clientId=$CLIENT_ID&responseType=code")
    }
}
