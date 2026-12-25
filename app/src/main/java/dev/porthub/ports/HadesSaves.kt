package dev.porthub.ports

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** The signed runner receives read-only imports and separate write-only snapshots. */
class HadesSaves(private val ctx: Context, private val bridge: PortBridge, private val certificate: ByteArray?) {
    companion object {
        private const val HEADER = 20
        private const val LIMIT = 16 * 1024 * 1024
        private val profile = Regex("""Profile([1-4])\.sav""", RegexOption.IGNORE_CASE)

        internal fun slot(path: String): String? {
            val parts = path.replace('\\', '/').split('/')
            if (".." in parts) return null
            val number = profile.matchEntire(parts.last())?.groupValues?.get(1) ?: return null
            return "Profile$number.sav"
        }

        /** When the game wrote a save, from its first bytes: "SGB1", a checksum, the version, then seconds since 1970. 0: not known. */
        internal fun savedAt(header: ByteArray): Long {
            if (header.size < HEADER || String(header, 0, 4, Charsets.US_ASCII) != "SGB1") return 0
            val seconds = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong(12)
            return if (seconds in 1_500_000_000L..System.currentTimeMillis() / 1000 + 86_400) seconds * 1000 else 0
        }

        private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
            val out = ByteArray(n)
            var at = 0
            while (at < n) { val r = read(out, at, n - at); if (r < 0) break; at += r }
            return out.copyOf(at)
        }
    }

    /** Copies the game's saves into [dir], and nothing else is left there. Throws while the game is open. */
    suspend fun snapshot(dir: File) = withContext(Dispatchers.IO) {
        dir.deleteRecursively()
        java.nio.file.Files.createDirectories(dir.toPath())
        try {
            transfer("export", emptyMap()) { File(dir, it) }
        } catch (e: IOException) {
            // A new game has none, which is no reason not to get the cloud's.
            if (e.message?.startsWith("No local saves yet") != true) throw e
        }
        for (f in dir.listFiles().orEmpty()) f.setLastModified(savedAt(f.inputStream().use { it.readNBytesCompat(HEADER) }))
    }

    /** Puts [names] from [dir] into the game: all of them, or none. The caller has made the backup. */
    suspend fun install(dir: File, names: List<String>) = withContext(Dispatchers.IO) {
        val previous = java.nio.file.Files.createTempDirectory(ctx.cacheDir.toPath(), "hades-previous").toFile()
        try {
            transfer("import", names.associateWith { File(dir, it) }) { File(previous, it) }
        } finally { previous.deleteRecursively() }
    }

    suspend fun restore(uri: Uri) = withContext(Dispatchers.IO) {
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use {
                if (!it.moveToFirst()) null
                else slot(it.getString(0).replaceFirst(Regex("^(Export|Backup)_[0-9_-]+_"), ""))
            }
            ?: throw IOException("Choose Profile1.sav through Profile4.sav")
        val temp = File.createTempFile("restore", ".sav", ctx.cacheDir)
        try {
            val input = ctx.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open save")
            input.use { source ->
                temp.outputStream().use { output ->
                    val buf = ByteArray(65536)
                    var total = 0
                    while (true) {
                        val n = source.read(buf)
                        if (n < 0) break
                        total += n
                        check(total <= LIMIT) { "Save too large" }
                        output.write(buf, 0, n)
                    }
                }
            }
            ensureActive()
            transfer("import", mapOf(name to temp))
        } finally {
            temp.delete()
        }
    }

    /** The runner's log of its last start, which it keeps in its own storage, and how that start ended. Null: it didn't answer. */
    suspend fun log(): File? = withContext(Dispatchers.IO) {
        val authority = HadesSetup.PACKAGE + ".saves"
        if (android.os.Build.VERSION.SDK_INT < 31 || !bridge.trusted(HadesSetup.PACKAGE, authority, certificate)) return@withContext null
        val copy = File(ctx.cacheDir, "hades.log")
        try {
            val answer = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE).use { fd ->
                val extras = Bundle().apply { putParcelable("out:log", fd) }
                ctx.contentResolver.call(Uri.parse("content://$authority"), "log", null, extras)
            }
            answer?.getString("error")?.let { throw IOException(it) }
            copy.takeIf { it.length() > 0 }
        } catch (e: Exception) {
            copy.delete()
            null
        }
    }

    suspend fun export() = withContext(Dispatchers.IO) { transfer("export", emptyMap()) }

    /** [copyTo]: where the runner writes its copy of each slot; by default where the player finds it in Files. */
    private fun transfer(method: String, files: Map<String, File>, copyTo: ((String) -> File)? = null): String {
        val authority = HadesSetup.PACKAGE + ".saves"
        check(android.os.Build.VERSION.SDK_INT >= 31 && bridge.trusted(HadesSetup.PACKAGE, authority, certificate)) { "Run Set up again to install the Hades save tools" }
        val descriptors = mutableListOf<ParcelFileDescriptor>()
        val snapshots = mutableListOf<File>()
        var completed = false
        try {
            val extras = Bundle()
            val root = File(ctx.filesDir, HadesDocuments.ROOT)
            java.nio.file.Files.createDirectories(root.toPath())
            val kind = if (method == "export") "Export" else "Backup"
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS", java.util.Locale.US).format(java.util.Date())
            for (slot in 1..4) {
                val name = "Profile$slot.sav"
                if (method != "export" && name !in files) continue
                val copy = copyTo?.invoke(name) ?: File(root, "${kind}_${stamp}_$name")
                check(copy.createNewFile()) { "Cannot create save copy" }
                snapshots.add(copy)
                val fd = ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_WRITE_ONLY)
                descriptors.add(fd)
                extras.putParcelable("out:$name", fd)
            }
            files.forEach { (name, file) ->
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                descriptors.add(fd)
                extras.putParcelable(name, fd)
            }
            val result = ctx.contentResolver.call(Uri.parse("content://$authority"), method, null, extras)
            val message = result?.getString("message") ?: throw IOException(result?.getString("error") ?: "Hades did not respond")
            completed = true
            return message
        } finally {
            descriptors.forEach { it.close() }
            snapshots.filter { it.length() == 0L || (!completed && method == "export") }.forEach { it.delete() }
        }
    }
}
