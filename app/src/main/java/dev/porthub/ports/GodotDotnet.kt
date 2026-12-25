package dev.porthub.ports

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Godot games written in C# ([GodotSpec.dotnet]). Their code runs on any chip, but it comes with Windows' .NET next to the game's .exe.
 * The app gets a zip with the game's own assemblies and Microsoft's .NET for Android instead, which it unpacks where Godot looks for them.
 */
class GodotDotnet(private val filesDir: File) {
    private suspend fun runtime(spec: DotnetSpec, progress: (Float?, String) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(filesDir, "dotnet").apply { mkdirs() }
        val file = File(dir, "${spec.sha256.take(16)}.zip")
        if (file.isFile) return@withContext file
        check(spec.url.startsWith("https://")) { "The download link isn't secure: ${spec.url}" }
        val tmp = File(dir, file.name + ".tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = URL(spec.url).openConnection() as HttpURLConnection
        try {
            check(conn.responseCode == 200) { "Couldn't download .NET (${conn.responseCode})" }
            val total = conn.contentLengthLong.coerceAtLeast(1)
            DigestInputStream(conn.inputStream, digest).use { input ->
                tmp.outputStream().use { out ->
                    val part = ByteArray(1 shl 16)
                    var done = 0L
                    while (true) {
                        val n = input.read(part)
                        if (n < 0) break
                        out.write(part, 0, n)
                        done += n
                        progress(done.toFloat() / total, "Downloading .NET for Android")
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        val got = digest.digest().joinToString("") { "%02x".format(it) }
        check(got == spec.sha256) { tmp.delete(); ".NET for Android has changed (SHA-256 $got)" }
        check(tmp.renameTo(file)) { "Couldn't write $file" }
        file
    }

    /** The zip for the app and its manifest: Godot takes the unpacked folder when the pack holds the same one. */
    suspend fun build(game: File, spec: DotnetSpec, progress: (Float?, String) -> Unit): Pair<ByteArray, ByteArray> {
        val folder = File(game, spec.folder)
        val own = checkNotNull(folder.listFiles { f -> f.name.endsWith(".dll", true) }) { "The game's C# code isn't in ${spec.folder}. Set up again to download it." }
        val runtime = runtime(spec, progress)
        progress(null, "Preparing the game's code")
        return withContext(Dispatchers.IO) { ZipFile(runtime).use { zip -> pack(zip, own.toList(), spec) } }
    }

    private fun pack(runtime: ZipFile, own: List<File>, spec: DotnetSpec): Pair<ByteArray, ByteArray> {
        // Microsoft's own files, by name, without the headers and static libraries for building with it.
        val framework = runtime.entries().asSequence().filter { e ->
            "/lib/net" in e.name && e.name.endsWith(".dll") || "/native/" in e.name && (e.name.endsWith(".so") || e.name.endsWith(".dll"))
        }.associateBy { it.name.substringAfterLast('/') }
        check("libhostfxr.so" in framework && "libcoreclr.so" in framework) { "This .NET package doesn't fit Android" }
        val game = own.filter { f -> framework.keys.none { it.equals(f.name, true) } && isManaged(f) }
        check(game.any { it.name == "${spec.name}.dll" }) { "${spec.name}.dll is missing in ${spec.folder}. Set up again to download it." }
        val digest = MessageDigest.getInstance("SHA-256").apply { update(spec.sha256.toByteArray()) }
        val config = CONFIG.format(spec.version.substringBeforeLast('.'), spec.version).toByteArray()
        digest.update(config)
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            fun put(name: String, data: ByteArray) { out.putNextEntry(ZipEntry(name)); out.write(data); out.closeEntry() }
            for ((name, entry) in framework) put(name, runtime.getInputStream(entry).use { it.readBytes() })
            for (f in game) f.readBytes().also { if (f.name != "GodotSharp.dll") startOnUse(it) }.let { digest.update(it); put(f.name, it) }
            put("${spec.name}.runtimeconfig.json", config)
        }
        return bytes.toByteArray() to digest.digest().joinToString("") { "%02x".format(it) }.toByteArray()
    }

    companion object {
        /** Where the manifest goes in the game's pack. */
        const val MANIFEST = ".godot/mono/publish/arm64/.dotnet-publish-manifest"

        /** Android's .NET finds no ICU to know languages with, so numbers and dates are written the plain way. */
        private const val CONFIG = """{"runtimeOptions":{"tfm":"net%s","includedFrameworks":[{"name":"Microsoft.NETCore.App","version":"%s"}],""" +
            """"configProperties":{"System.Globalization.Invariant":true,"System.Globalization.PredefinedCulturesOnly":false,"System.Runtime.TieredCompilation":true}}}"""

        /**
         * Android's .NET sets a class up as soon as it reads code that uses it, Windows' only when that code gets there. The C# standard
         * allows both for classes marked "beforefieldinit", but a game made on Windows can rely on the later moment: Ballionaire's difficulties
         * took their pictures before those were loaded. This takes the mark off, so every class waits for its first use.
         */
        fun startOnUse(dll: ByteArray) {
            val b = ByteBuffer.wrap(dll).order(ByteOrder.LITTLE_ENDIAN)
            fun short(at: Int) = b.getShort(at).toInt() and 0xffff
            val pe = b.getInt(0x3c)
            val optional = pe + 24
            val sections = optional + short(pe + 20)
            fun place(address: Int): Int {
                for (i in 0 until short(pe + 6)) {
                    val section = sections + i * 40
                    val start = b.getInt(section + 12)
                    if (address >= start && address < start + b.getInt(section + 16)) return address - start + b.getInt(section + 20)
                }
                error("Unreadable .NET code")
            }
            val header = place(b.getInt(optional + (if (short(optional) == 0x20b) 112 else 96) + 14 * 8))
            val root = place(b.getInt(header + 8))
            // The streams' names, after the version text and two shorts; "#~" holds the tables.
            var at = root + 16 + b.getInt(root + 12)
            var tables = -1
            repeat(short(at + 2).also { at += 4 }) {
                val name = at + 8
                val length = (name until dll.size).first { dll[it] == 0.toByte() } - name
                if (String(dll, name, length, Charsets.US_ASCII) == "#~") tables = root + b.getInt(at)
                at = name + (length / 4 + 1) * 4
            }
            if (tables < 0) return
            val heaps = dll[tables + 6].toInt()
            val present = b.getLong(tables + 8)
            val rows = IntArray(64)
            at = tables + 24
            for (i in 0 until 64) if (present shr i and 1L == 1L) { rows[i] = b.getInt(at); at += 4 }
            val text = if (heaps and 1 != 0) 4 else 2
            val guid = if (heaps and 2 != 0) 4 else 2
            fun index(bits: Int, vararg to: Int) = if (to.any { rows[it] >= 1 shl (16 - bits) }) 4 else 2
            // Behind the Module (0) and TypeRef (1) tables: TypeDef (2), whose rows start with the flags.
            at += rows[0] * (2 + text + 3 * guid) + rows[1] * (index(2, 0, 1, 26, 35) + 2 * text)
            val row = 4 + 2 * text + index(2, 2, 1, 27) + index(0, 4) + index(0, 6)
            repeat(rows[2]) { b.putInt(at, b.getInt(at) and BEFORE_FIELD_INIT.inv()); at += row }
        }

        private const val BEFORE_FIELD_INIT = 0x00100000

        /** Whether a .dll holds .NET code, not Windows'. */
        fun isManaged(file: File): Boolean = RandomAccessFile(file, "r").use { f ->
            fun at(from: Long, count: Int): ByteBuffer? {
                if (from < 0 || from + count > f.length()) return null
                val b = ByteArray(count)
                f.seek(from)
                f.readFully(b)
                return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            }
            val pe = at(0x3c, 4)?.getInt(0)?.toLong() ?: return false
            val optional = at(pe + 24, 2)?.getShort(0)?.toInt() ?: return false
            // The 15th of the data directories is .NET's.
            val directories = pe + 24 + if (optional == 0x20b) 112 else 96
            (at(directories + 14 * 8, 4)?.getInt(0) ?: 0) != 0
        }
    }
}
