package dev.porthub.gog

import dev.porthub.diagnostics.Log
import dev.porthub.saves.CloudTransport
import dev.porthub.steam.SteamCloudSaves.CloudFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** GOG keeps no saves for this game, or PortHub doesn't know where they belong. */
class NoCloudSaves(message: String) : IOException(message)

/**
 * GOG's cloud saves, with the player's own GOG sign-in (the way is known from Heroic's gogdl). Nothing is ever deleted there.
 *
 * GOG keeps files gzipped and lists the MD5 of that, which says nothing about a file on the device: another program's gzip of the
 * same save has another MD5. So what's behind each MD5 is looked up once, by downloading it, and kept in [indexes].
 */
class GogCloudSaves(
    private val http: OkHttpClient, private val indexes: File,
    private val base: HttpUrl = "https://cloudstorage.gog.com/v1".toHttpUrl(),
    private val access: suspend (product: String, again: Boolean) -> Access,
) {
    /** What it takes to reach one game's saves. [token] is for this game only. */
    class Access(val user: String, val clientId: String, val token: String, val places: List<Place>)

    /** One of a game's save folders: [name] is what its files start with in the cloud, [path] the folder on a PC, written as Steam would. */
    data class Place(val name: String, val path: String)

    /** The content of a file in the cloud: its SHA-1, size, and when it was saved, in seconds. */
    @Serializable
    private data class Known(val sha: String, val size: Int, val time: Long)

    fun of(product: String): CloudTransport = object : CloudTransport {
        override val store = "GOG"
        override suspend fun list() = withContext(Dispatchers.IO) { listFiles(product) }
        override suspend fun download(file: CloudFile, dest: File) = withContext(Dispatchers.IO) {
            val (bytes, _) = content(product, file.name, null)
            dest.parentFile?.mkdirs()
            dest.writeBytes(bytes)
        }
        override suspend fun newFile(path: String) = withContext(Dispatchers.IO) {
            name(path, access(product, false).places)?.let { CloudFile(path, it, 0, 0, ByteArray(0)) }
        }
        override suspend fun upload(files: Map<CloudFile, File>, onProgress: (String) -> Unit) = withContext(Dispatchers.IO) {
            files.entries.forEachIndexed { i, (cloud, file) ->
                currentCoroutineContext().ensureActive()
                onProgress("Sending ${i + 1}/${files.size}: ${cloud.path.substringAfterLast('/')}")
                send(product, cloud.name, file)
            }
        }
    }

    private suspend fun listFiles(product: String): List<CloudFile> {
        val a = access(product, false)
        val listed = call(product, null) { it.header("Accept", "application/json") }.use { r ->
            if (r.code == 404) { Log.i(TAG, "$product: nothing in GOG Cloud"); return emptyList() }
            if (!r.isSuccessful) throw IOException("GOG Cloud answered with HTTP ${r.code}")
            Json.parseToJsonElement(r.body.string()) as? JsonArray ?: throw IOException("GOG Cloud sent no list of files")
        }
        val index = File(indexes, "${a.user}-${a.clientId}.json".replace(Regex("[^A-Za-z0-9._-]"), "_"))
        val known = runCatching { Json.decodeFromString(INDEX, index.readText()) }.getOrDefault(emptyMap())
        val now = LinkedHashMap<String, Known>()
        var total = 0L
        try {
            return listed.mapNotNull { e ->
                val f = e as? JsonObject ?: return@mapNotNull null
                val name = f.str("name") ?: return@mapNotNull null
                val md5 = f.str("hash")?.lowercase() ?: throw IOException("GOG Cloud lists $name without its hash")
                // What Galaxy leaves behind for a file it deleted.
                if (md5 == DELETED) return@mapNotNull null
                val path = place(name, a.places) ?: return@mapNotNull null
                val key = "$md5 $name"
                val content = known[key] ?: run {
                    currentCoroutineContext().ensureActive()
                    val (bytes, saved) = content(product, name, md5)
                    total += bytes.size
                    if (total > MOST) throw IOException("This game's cloud saves are too large to sync")
                    Known(sha1(bytes), bytes.size, saved ?: f.str("last_modified")?.let(::time) ?: 0)
                }
                now[key] = content
                CloudFile(path, name, content.size, content.time, content.sha.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            }
        } finally {
            Log.i(TAG, "$product: ${listed.size} files in GOG Cloud, ${now.size} of them saves")
            // Also after a failure, so the next try doesn't fetch the same files again.
            if (now != known) runCatching {
                index.parentFile?.mkdirs()
                val part = File(index.path + ".part")
                part.writeText(Json.encodeToString(INDEX, now))
                java.nio.file.Files.move(part.toPath(), index.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    /** A file as the game wrote it, and when. [md5]: what GOG listed, to check what arrived. */
    private suspend fun content(product: String, name: String, md5: String?): Pair<ByteArray, Long?> =
        // Asked for by hand, so that OkHttp leaves it packed and the MD5 can be checked.
        call(product, name) { it.header("Accept-Encoding", "gzip") }.use { r ->
            if (!r.isSuccessful) throw IOException("GOG Cloud answered with HTTP ${r.code} for ${name.substringAfterLast('/')}")
            val sent = read(r.body.byteStream())
            val packed = r.header("Content-Encoding").equals("gzip", ignoreCase = true)
            if (md5 != null && packed && md5(sent) != md5) throw IOException("${name.substringAfterLast('/')} didn't arrive intact from GOG Cloud")
            (if (packed) read(GZIPInputStream(ByteArrayInputStream(sent))) else sent) to r.header(SAVED)?.let(::time)
        }

    private suspend fun send(product: String, name: String, file: File) {
        if (file.length() > MOST_EACH) throw IOException("${file.name} is too large for GOG Cloud")
        val bytes = file.readBytes()
        // Packed, it can look like the mark for a deleted file.
        if (bytes.isEmpty()) throw IOException("${file.name} is empty, so it wasn't sent")
        val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
        val saved = Instant.ofEpochMilli(file.lastModified()).truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC)
        call(product, name) {
            it.header("Etag", md5(packed)).header("Content-Encoding", "gzip")
                .header(SAVED, saved.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx")))
                .put(packed.toRequestBody())
        }.use { r -> if (!r.isSuccessful) throw IOException("GOG Cloud answered with HTTP ${r.code} to ${file.name}") }
    }

    /** One request about [name], or about all files. A token GOG no longer takes is renewed once. */
    private suspend fun call(product: String, name: String?, with: (Request.Builder) -> Unit): Response {
        var again = false
        while (true) {
            val a = access(product, again)
            val url = base.newBuilder().addPathSegment(a.user).addPathSegment(a.clientId)
            name?.split('/')?.forEach { url.addPathSegment(it) }
            val r = http.newCall(Request.Builder().url(url.build()).header("User-Agent", GogClient.USER_AGENT).header("Authorization", "Bearer ${a.token}").also(with).build()).execute()
            if (r.code != 401 || again) return r
            r.close()
            again = true
        }
    }

    private fun read(from: InputStream): ByteArray = from.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf); if (n < 0) break
            if (out.size() + n > MOST_EACH) throw IOException("A file in GOG Cloud is too large to sync")
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

    companion object {
        private const val TAG = "GogCloudSaves"
        private const val DELETED = "aadd86936a80ee8a369579c3926f1b3c"
        private const val SAVED = "X-Object-Meta-LocalLastModified"
        private const val MOST_EACH = 64 shl 20
        private const val MOST = 256L shl 20
        private val INDEX = MapSerializer(String.serializer(), Known.serializer())

        /** GOG's names for a PC's folders, and Steam's, which recipes are written with. */
        private val FOLDERS = mapOf(
            "APPLICATION_DATA_LOCAL" to "%WinAppDataLocal%", "APPLICATION_DATA_LOCAL_LOW" to "%WinAppDataLocalLow%",
            "APPLICATION_DATA_ROAMING" to "%WinAppDataRoaming%", "DOCUMENTS" to "%WinMyDocuments%", "SAVED_GAMES" to "%WinSavedGames%",
            "INSTALL" to "%GameInstall%",
        )
        private val FOLDER = Regex("""<\?(\w+)\?>[/\\]*(.*)""")

        /** Where the Windows version keeps its saves, from GOG's public settings for a game. Empty: it has no cloud saves. */
        fun places(config: JsonObject): List<Place> {
            val cloud = ((config["content"] as? JsonObject)?.get("Windows") as? JsonObject)?.get("cloudStorage") as? JsonObject
            if ((cloud?.get("enabled") as? JsonPrimitive)?.booleanOrNull != true) return emptyList()
            return (cloud["locations"] as? JsonArray).orEmpty().mapNotNull { e ->
                val place = e as? JsonObject ?: return@mapNotNull null
                val name = place.str("name")?.trim('/')?.ifEmpty { null } ?: return@mapNotNull null
                val m = FOLDER.matchEntire(place.str("location").orEmpty()) ?: return@mapNotNull null
                val folder = FOLDERS[m.groupValues[1]] ?: return@mapNotNull null
                Place(name, folder + m.groupValues[2].split('/', '\\').filter { it.isNotEmpty() }.joinToString("") { "$it/" })
            }
        }

        /** The place on a PC of the cloud's file [name], or null if it's in none of [places]. */
        fun place(name: String, places: List<Place>): String? {
            val p = places.firstOrNull { name.startsWith(it.name + "/") } ?: return null
            val rest = name.substring(p.name.length + 1)
            return if (rest.split('/').any { it.isEmpty() || it == "." || it == ".." }) null else p.path + rest
        }

        /** The other way round: what a file at [path] on a PC is called in the cloud, or null if it's in none of [places]. */
        fun name(path: String, places: List<Place>): String? = places.firstOrNull { path.startsWith(it.path, ignoreCase = true) && path.length > it.path.length }
            ?.let { "${it.name}/${path.substring(it.path.length)}" }?.takeIf { place(it, places) != null }

        /** In seconds. GOG leaves out the zone now and then, and means UTC. */
        fun time(text: String): Long? = runCatching { OffsetDateTime.parse(text).toEpochSecond() }
            .recoverCatching { LocalDateTime.parse(text).toEpochSecond(ZoneOffset.UTC) }.getOrNull()

        private fun sha1(b: ByteArray) = hash("SHA-1", b)
        fun md5(b: ByteArray) = hash("MD5", b)
        private fun hash(kind: String, b: ByteArray) = MessageDigest.getInstance(kind).digest(b).joinToString("") { "%02x".format(it) }
        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}
