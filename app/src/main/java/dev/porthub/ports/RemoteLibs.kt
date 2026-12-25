package dev.porthub.ports

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Android libraries PortHub doesn't ship ([LibsSpec]): FMOD for the games that use it, and Godot's engine. They're read out of a public
 * zip that has them (fmod-gdextension's addons.zip for FMOD 2.02, Godot's own library on Maven Central), by HTTP range requests so only
 * those files are downloaded, checked against pinned SHA-256s and kept in PortHub's private storage. The game's APK then carries them.
 * [what]: the folder there and, in [label], what the player is told is being downloaded.
 */
class RemoteLibs(private val context: Context, private val what: String, private val label: String) {
    private fun dir(spec: LibsSpec) = File(context.filesDir, "$what/" + spec.files.values.joinToString("").take(16))

    /** The libraries, by file name (e.g. libfmod.so), fetched first if needed. */
    suspend fun ensure(spec: LibsSpec, progress: (Float?, String) -> Unit): List<File> = withContext(Dispatchers.IO) {
        val d = dir(spec)
        val out = spec.files.keys.map { File(d, it.substringAfterLast('/')) }
        if (out.all { it.isFile }) return@withContext out
        check(spec.url.startsWith("https://")) { "The download link isn't secure: ${spec.url}" }
        d.mkdirs()
        progress(0f, label)
        val zip = RemoteZip(spec.url)
        val entries = zip.entries()
        val total = spec.files.keys.sumOf { entries[it]?.compressedSize ?: 0L }.coerceAtLeast(1)
        var done = 0L
        for ((entry, sha) in spec.files) {
            val e = entries[entry] ?: error("$entry missing from ${spec.url}")
            val f = File(d, entry.substringAfterLast('/'))
            val tmp = File(d, f.name + ".tmp")
            val digest = MessageDigest.getInstance("SHA-256")
            DigestOutputStream(tmp.outputStream(), digest).use { out -> zip.read(e, out) { n -> progress((done + n).toFloat() / total, label) } }
            done += e.compressedSize
            val got = digest.digest().joinToString("") { "%02x".format(it) }
            check(got == sha) { tmp.delete(); "$entry in ${spec.url} has changed (SHA-256 $got)" }
            f.delete()
            check(tmp.renameTo(f)) { "Couldn't write $f" }
        }
        out
    }

    /** Reads single entries of a zip on a web server, by HTTP range requests (GitHub's release CDN serves them). */
    private class RemoteZip(url: String) {
        class Entry(val name: String, val method: Int, val compressedSize: Long, val size: Long, val localHeader: Long)

        private val location: String
        private val length: Long

        init {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("Range", "bytes=0-0")
            try {
                check(conn.responseCode == 206) { "Range requests refused for $url (${conn.responseCode})" }
                location = conn.url.toString()
                length = conn.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1
            } finally {
                conn.disconnect()
            }
            require(length > 22) { "Couldn't read $url" }
        }

        private fun range(from: Long, count: Long, onRead: ((Long) -> Unit)? = null): ByteArray {
            val conn = URL(location).openConnection() as HttpURLConnection
            conn.setRequestProperty("Range", "bytes=$from-${from + count - 1}")
            try {
                check(conn.responseCode == 206) { "Range requests refused for $location (${conn.responseCode})" }
                val out = ByteArray(count.toInt())
                conn.inputStream.use { input ->
                    var n = 0
                    while (n < out.size) {
                        val r = input.read(out, n, minOf(1 shl 16, out.size - n))
                        check(r >= 0) { "Download of $location cut short" }
                        n += r
                        onRead?.invoke(n.toLong())
                    }
                }
                return out
            } finally {
                conn.disconnect()
            }
        }

        fun entries(): Map<String, Entry> {
            val tailSize = minOf(length, 65_557L)
            val tail = range(length - tailSize, tailSize)
            var eocd = tail.size - 22
            while (eocd >= 0 && le32(tail, eocd) != 0x06054b50) eocd--
            require(eocd >= 0) { "Not a zip: $location" }
            val cdSize = le32(tail, eocd + 12).toLong() and 0xFFFFFFFFL
            val cdOffset = le32(tail, eocd + 16).toLong() and 0xFFFFFFFFL
            val cd = range(cdOffset, cdSize)
            val out = HashMap<String, Entry>()
            var p = 0
            while (p + 46 <= cd.size && le32(cd, p) == 0x02014b50) {
                val nameLen = le16(cd, p + 28)
                val name = String(cd, p + 46, nameLen, Charsets.UTF_8)
                out[name] = Entry(name, le16(cd, p + 10), le32(cd, p + 20).toLong() and 0xFFFFFFFFL,
                    le32(cd, p + 24).toLong() and 0xFFFFFFFFL, le32(cd, p + 42).toLong() and 0xFFFFFFFFL)
                p += 46 + nameLen + le16(cd, p + 30) + le16(cd, p + 32)
            }
            return out
        }

        /** Unpacks [e] to [out] piece by piece: Godot's engine is 54 MB. */
        fun read(e: Entry, out: OutputStream, onRead: (Long) -> Unit) {
            val header = range(e.localHeader, 30)
            require(le32(header, 0) == 0x04034b50) { "Bad zip entry ${e.name}" }
            val raw = range(e.localHeader + 30 + le16(header, 26) + le16(header, 28), e.compressedSize, onRead)
            when (e.method) {
                0 -> out.write(raw)
                8 -> InflaterInputStream(raw.inputStream(), Inflater(true)).use { require(it.copyTo(out) == e.size) { "Couldn't unpack ${e.name}" } }
                else -> error("${e.name}: unsupported zip method ${e.method}")
            }
        }

        private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        private fun le32(b: ByteArray, o: Int) = le16(b, o) or (le16(b, o + 2) shl 16)
    }
}
