package dev.porthub.ports

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import kotlin.coroutines.coroutineContext

/**
 * Unity's Android player for one Unity version, fetched from Unity's own download server the first time a game needs
 * it and kept in PortHub's private storage. Only the files the build uses are kept (about 60 MB); the 360 MB
 * download is deleted once they're out. PortHub never ships or shares any of them.
 */
class UnityPlayerFiles(private val context: Context, private val http: OkHttpClient) {
    private val prefs = context.getSharedPreferences("unity", Context.MODE_PRIVATE)

    /** The player's terms have to be agreed to once before the first download. */
    var termsAccepted: Boolean
        get() = prefs.getBoolean("termsAccepted", false)
        set(v) = prefs.edit().putBoolean("termsAccepted", v).apply()

    fun dir(spec: UnityPlayerSpec) = File(context.filesDir, "unity/${spec.version}")
    private fun doneMarker(spec: UnityPlayerSpec) = File(dir(spec), ".complete")
    /** Unpacked, with every file the build uses (a cache from an older PortHub may lack some). */
    fun isReady(spec: UnityPlayerSpec) = doneMarker(spec).exists() &&
        (spec.libs + spec.classes).all { File(dir(spec), it).isFile } &&
        DEFAULT_RESOURCES.any { File(dir(spec), it).isFile } && hasEngineManaged(dir(spec))

    /** Downloads and unpacks the player if needed; returns its folder (laid out like the editor's AndroidPlayer). */
    suspend fun ensure(spec: UnityPlayerSpec, progress: (Float?, String) -> Unit): File = withContext(Dispatchers.IO) {
        val out = dir(spec)
        if (isReady(spec)) return@withContext out
        val pkg = File(context.cacheDir, "unity-${spec.version}.pkg")
        if (!(pkg.length() == spec.size && sha256(pkg) == spec.sha256)) {
            download(spec, pkg, progress)
            progress(null, "Checking Unity's player")
            check(sha256(pkg) == spec.sha256) { pkg.delete(); "Unity's player download is damaged. Try again." }
        }
        progress(null, "Unpacking Unity's player")
        out.deleteRecursively()
        out.mkdirs()
        val n = unpack(pkg, out, keep(spec))
        check(n > 0) { "Unity's player package had none of the expected files" }
        pkg.delete()
        doneMarker(spec).writeText(spec.sha256)
        out
    }

    private suspend fun download(spec: UnityPlayerSpec, dest: File, progress: (Float?, String) -> Unit) {
        check(spec.url.startsWith("https://")) { "Unity's player link isn't secure: ${spec.url}" }
        val free = context.cacheDir.usableSpace
        check(free > spec.size + 200L * 1024 * 1024) {
            "Not enough free storage to download Unity's player: needs about ${(spec.size + 200L * 1024 * 1024) / (1024 * 1024)} MB, " +
                "${free / (1024 * 1024)} MB free."
        }
        val tmp = File(dest.path + ".part")
        http.newCall(Request.Builder().url(spec.url).build()).execute().use { r ->
            check(r.request.url.isHttps) { "Unity's player link isn't secure" }
            check(r.isSuccessful) { "Couldn't download Unity's player: HTTP ${r.code}" }
            val total = r.body.contentLength().takeIf { it > 0 } ?: spec.size
            r.body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(256 * 1024)
                    var done = 0L
                    var shown = -1
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val pct = (done * 100 / total).toInt()
                        if (pct != shown) {
                            shown = pct
                            progress(done.toFloat() / total, "Downloading Unity's player: ${done / (1024 * 1024)} of ${total / (1024 * 1024)} MB")
                        }
                    }
                }
            }
        }
        dest.delete()
        check(tmp.renameTo(dest)) { "Couldn't save Unity's player download" }
    }

    companion object {
        /** The engine's built-in resources: in Data up to Unity 2022, in Data/Resources in Unity 2023. */
        val DEFAULT_RESOURCES = listOf("Data/unity default resources", "Data/Resources/unity default resources")

        /** The Android player's engine assemblies: Unity 6000 keeps them under il2cpp, Unity 2017 under mono. */
        val ENGINE_MANAGED_DIRS = listOf("Variations/il2cpp/Managed/", "Variations/mono/Managed/")

        fun hasEngineManaged(player: File): Boolean = ENGINE_MANAGED_DIRS.any { rel ->
            File(player, rel).listFiles()?.any { it.isFile && it.name.endsWith(".dll") } == true
        }

        /** What the build uses, as paths inside the package's payload (a folder ends with "/"). */
        fun keep(spec: UnityPlayerSpec) = spec.libs + spec.alsoKeep + listOf(
            spec.classes,
            "Variations/mono/Managed/",
            "Variations/il2cpp/Managed/",
            *DEFAULT_RESOURCES.toTypedArray(),
            "Apk/assets/bin/Data/",   // Unity 5's player also needs its settings.xml and splash.png in the APK
        )

        private fun wanted(keep: List<String>, path: String) =
            keep.any { if (it.endsWith("/")) path.startsWith(it) && path.indexOf('/', it.length) < 0 else path == it }

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { s ->
                val buf = ByteArray(1 shl 20)
                while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * Unpacks the wanted files from a macOS installer package: a xar archive whose "Payload" member is a gzip'd
         * cpio (odc) archive. Returns how many files were written.
         */
        fun unpack(pkg: File, out: File, keep: List<String>): Int {
            val (offset, length) = payloadRange(pkg)
            RandomAccessFile(pkg, "r").use { raf ->
                val stream = GZIPInputStream(RangeStream(raf, offset, length), 1 shl 16)
                return extractCpio(stream, out, keep)
            }
        }

        /** Finds the Payload member's place in the xar heap from the archive's table of contents. */
        private fun payloadRange(pkg: File): Pair<Long, Long> = RandomAccessFile(pkg, "r").use { raf ->
            val head = ByteArray(28)
            raf.readFully(head)
            check(String(head, 0, 4, Charsets.US_ASCII) == "xar!") { "Unity's player download isn't a macOS package" }
            val headerSize = ((head[4].toInt() and 0xff) shl 8) or (head[5].toInt() and 0xff)
            val tocLen = java.nio.ByteBuffer.wrap(head, 8, 8).long
            val toc = ByteArray(tocLen.toInt())
            raf.seek(headerSize.toLong())
            raf.readFully(toc)
            val heap = headerSize + tocLen
            val parser = Xml.newPullParser()
            parser.setInput(InflaterInputStream(toc.inputStream()), "UTF-8")
            // Walk <file> elements, noting each one's name and heap range.
            val names = ArrayList<String?>()
            val data = ArrayList<LongArray>()
            var text = ""
            var inData = 0
            var result: Pair<Long, Long>? = null
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "file" -> { names.add(null); data.add(longArrayOf(-1, -1)) }
                        "data" -> inData++
                    }
                    XmlPullParser.TEXT -> text = parser.text
                    XmlPullParser.END_TAG -> when (parser.name) {
                        "name" -> if (inData == 0 && names.isNotEmpty() && names.last() == null) names[names.size - 1] = text.trim()
                        "offset" -> if (inData > 0 && data.isNotEmpty()) data.last()[0] = text.trim().toLong()
                        "length" -> if (inData > 0 && data.isNotEmpty()) data.last()[1] = text.trim().toLong()
                        "data" -> inData--
                        "file" -> {
                            val name = names.removeAt(names.size - 1)
                            val d = data.removeAt(data.size - 1)
                            // The player's files are in the biggest Payload (a component package's).
                            if (name == "Payload" && d[0] >= 0 && d[1] > (result?.second ?: -1)) result = (heap + d[0]) to d[1]
                        }
                    }
                }
            }
            result ?: error("Unity's player package has no payload")
        }

        /** Extracts wanted regular files from an odc ("070707") cpio stream. */
        private fun extractCpio(input: InputStream, out: File, keep: List<String>): Int {
            val header = ByteArray(76)
            var count = 0
            val buf = ByteArray(1 shl 16)
            while (true) {
                readFully(input, header)
                check(String(header, 0, 6, Charsets.US_ASCII) == "070707") { "Unity's player payload isn't in the expected format" }
                fun oct(from: Int, len: Int) = String(header, from, len, Charsets.US_ASCII).toLong(8)
                val mode = oct(18, 6)
                val nameSize = oct(59, 6).toInt()
                var size = oct(65, 11)
                val nameBytes = ByteArray(nameSize)
                readFully(input, nameBytes)
                val name = String(nameBytes, 0, nameSize - 1, Charsets.UTF_8).removePrefix("./")
                if (name == "TRAILER!!!") break
                val regular = (mode and 0xF000) == 0x8000L
                val target = if (regular && wanted(keep, name)) File(out, name).also { it.parentFile?.mkdirs() } else null
                val os = target?.outputStream()
                try {
                    while (size > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), size).toInt())
                        if (n < 0) throw EOFException("Unity's player payload ends early")
                        os?.write(buf, 0, n)
                        size -= n
                    }
                } finally { os?.close() }
                if (target != null) count++
            }
            return count
        }

        private fun readFully(input: InputStream, b: ByteArray) {
            var off = 0
            while (off < b.size) {
                val n = input.read(b, off, b.size - off)
                if (n < 0) throw EOFException("Unity's player payload ends early")
                off += n
            }
        }
    }

    /** Reads [length] bytes of [raf] from [start]. */
    private class RangeStream(private val raf: RandomAccessFile, start: Long, length: Long) : InputStream() {
        private var pos = start
        private val end = start + length
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= end) return -1
            raf.seek(pos)
            val n = raf.read(b, off, minOf(len.toLong(), end - pos).toInt())
            if (n > 0) pos += n
            return n
        }
    }
}
