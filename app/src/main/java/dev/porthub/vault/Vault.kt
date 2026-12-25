package dev.porthub.vault

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dev.porthub.builds.FileEntry
import dev.porthub.builds.hex
import dev.porthub.store.LibraryGame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** A folder or [zip] the player chose for a game: Android's address for it, and its name. */
/**
 * [unchecked]: the port the player uses these files with although they didn't pass PortHub's check. They were warned, so its setup
 * doesn't refuse them.
 */
@Serializable
data class LocalSource(val uri: String, val name: String, val zip: Boolean = false, val unchecked: String? = null)

/** The folder or zip can't be opened now: its card or drive is out, or it was moved. */
class SourceGoneException(name: String) : IOException(
    "PortHub can't open \"$name\" any more. Connect the card or drive it's on, or choose your files again.",
)

/** What a picked folder or zip holds, and how to read it. */
class Listing(val files: List<SourceFile>, private val opener: (String) -> InputStream, private val source: Closeable? = null) : Closeable {
    fun open(path: String): InputStream = opener(path)

    /** The file [read] had last, and how far it got: these streams only go forwards, so one is kept for a read further on. */
    private var last: Triple<String, InputStream, Long>? = null

    /** Up to [size] bytes of [file], after the first [from]. */
    fun read(file: SourceFile, from: Long, size: Int): ByteArray {
        val kept = last?.takeIf { it.first == file.path && it.third <= from }
        if (kept == null) forget()
        last = null
        val input = kept?.second ?: open(file.path)
        var at = kept?.third ?: 0
        try {
            val rest = ByteArray(1 shl 16)
            while (at < from) {
                val n = input.read(rest, 0, minOf(from - at, rest.size.toLong()).toInt())
                if (n < 0) { input.close(); return ByteArray(0) }
                at += n
            }
            val bytes = ByteArray(size)
            var n = 0
            while (n < size) { val got = input.read(bytes, n, size - n); if (got < 0) break; n += got }
            last = Triple(file.path, input, at + n)
            return bytes.copyOf(n)
        } catch (e: Throwable) {
            input.close()
            throw e
        }
    }

    private fun forget() { last?.second?.close(); last = null }

    override fun close() { forget(); source?.close() }
}

/**
 * Forge Vault: games set up from the player's own folders and zips. Those are only read. A setup works on a copy in PortHub's own
 * download folder, so everything after the copy is the same as for a store's download.
 */
class Vault(private val context: Context) {
    private val prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "vault")
    private val _sources = MutableStateFlow(
        prefs.getString("sources", null)?.let { runCatching { VaultJson.decodeFromString(SOURCES, it) }.getOrNull() }.orEmpty(),
    )

    /** Game key -> the folder it's set up from. A game that isn't here comes from its store. */
    val sources: StateFlow<Map<String, LocalSource>> = _sources

    fun source(game: LibraryGame): LocalSource? = _sources.value[game.key]

    /** The folder [tree], not yet any game's. */
    fun folder(tree: Uri): LocalSource {
        keepAccess(tree)
        val name = DocumentsContract.getTreeDocumentId(tree).trimEnd('/').substringAfterLast('/').substringAfterLast(':').ifEmpty { "your folder" }
        return LocalSource(tree.toString(), name)
    }

    /** The folder or [zip] [file], found with PortHub's own browser. */
    fun file(file: File, zip: Boolean) = LocalSource(Uri.fromFile(file).toString(), file.name, zip)

    /** The zip [file], not yet any game's. */
    fun zip(file: Uri): LocalSource {
        keepAccess(file)
        val name = runCatching {
            context.contentResolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "your zip"
        return LocalSource(file.toString(), name, zip = true)
    }

    /** Sets [game] up from [source] from now on, also after a restart. */
    fun choose(game: LibraryGame, source: LocalSource) = save(_sources.value + (game.key to source))

    /** A provider that doesn't offer lasting access still works until PortHub is closed. */
    private fun keepAccess(uri: Uri) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Goes back to [game]'s store. */
    fun clear(game: LibraryGame) = clear(game.key)

    fun clear(gameKey: String) = save(_sources.value - gameKey)

    private fun save(sources: Map<String, LocalSource>) {
        _sources.value = sources
        prefs.edit().putString("sources", VaultJson.encodeToString(SOURCES, sources)).apply()
    }

    /** Lists what's in [source]. Close it when done. */
    suspend fun list(source: LocalSource, onFound: (Int) -> Unit): Listing = if (source.zip) listZip(source) else listFolder(source, onFound)

    private suspend fun listZip(source: LocalSource): Listing = withContext(Dispatchers.IO) {
        val file = try {
            context.contentResolver.openFileDescriptor(Uri.parse(source.uri), "r")
        } catch (e: Exception) {
            dev.porthub.diagnostics.Log.w("PortHub", "a chosen zip can't be opened", e)
            null
        } ?: throw SourceGoneException(source.name)
        val stream = ParcelFileDescriptor.AutoCloseInputStream(file)
        try {
            // Files that are only online come as a stream, which can't be read from its end.
            if (file.statSize <= 0) throw IOException("\"${source.name}\" isn't on this device. Copy it here first, then choose the copy.")
            val zip = ZipArchive(stream.channel)
            val entries = zip.entries.associateBy { it.path }
            // A zip's times are often wrong, so its checksum tells whether a file changed.
            Listing(zip.entries.map { SourceFile(it.path, it.size, it.crc) }, { zip.open(entries.getValue(it)) }, stream)
        } catch (e: Throwable) {
            stream.close()
            throw e
        }
    }

    private suspend fun listFolder(source: LocalSource, onFound: (Int) -> Unit): Listing = withContext(Dispatchers.IO) {
        val tree = Uri.parse(source.uri)
        val files = ArrayList<SourceFile>()
        fun tooMany() = IOException("\"${source.name}\" has too many files to be one game. Choose the game's own folder.")
        if (tree.scheme == "file") {
            val found = HashMap<String, File>()
            Folders.walk(File(tree.path!!), { f, at, _ ->
                files += SourceFile(at, f.length(), f.lastModified())
                found[at] = f
                if (files.size > LocalCheck.MAX_FILES) throw tooMany()
            }) { ensureActive(); onFound(files.size) }
            onFound(files.size)
            return@withContext Listing(files, { path -> found.getValue(path).inputStream() })
        }
        val uris = HashMap<String, Uri>()
        val left = ArrayDeque(listOf(Triple("", DocumentsContract.getTreeDocumentId(tree), 0)))
        while (left.isNotEmpty()) {
            ensureActive()
            val (path, id, depth) = left.removeFirst()
            val rows = try {
                context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), COLUMNS, null, null, null)
            } catch (e: RuntimeException) {
                // Access taken back, or a card that's gone: providers report those in different ways.
                dev.porthub.diagnostics.Log.w("PortHub", "a chosen folder can't be opened", e)
                null
            } ?: throw SourceGoneException(source.name)
            rows.use { c ->
                while (c.moveToNext()) {
                    val name = LocalCheck.safeName(c.getString(1) ?: continue)
                    val at = if (path.isEmpty()) name else "$path/$name"
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth >= LocalCheck.MAX_DEPTH) throw IOException("$at is too many folders deep for a game")
                        left += Triple(at, c.getString(0), depth + 1)
                    } else {
                        files += SourceFile(at, if (c.isNull(3)) -1 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
                        uris[at] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                    }
                    if (files.size > LocalCheck.MAX_FILES) throw tooMany()
                }
            }
            onFound(files.size)
        }
        Listing(files, { path -> context.contentResolver.openInputStream(uris.getValue(path)) ?: throw IOException("Can't open $path") })
    }

    /**
     * Copies [build]'s files into [dest] and returns them with their hashes. Files copied before, and unchanged in the
     * folder since, are kept. Free space is checked first.
     */
    suspend fun copy(
        game: LibraryGame, source: LocalSource, listing: Listing, build: LocalBuild, dest: File, onProgress: (Float, String) -> Unit,
    ): List<FileEntry> = withContext(Dispatchers.IO) {
        val before = copied(game)?.takeIf { it.uri == source.uri }?.files.orEmpty().associateBy { it.path }
        val kept = build.files.mapNotNull { f ->
            before[f.path]?.takeIf { it.size == f.size && it.modified == f.modified && f.modified > 0 && File(dest, f.path).length() == f.size }
        }.associateBy { it.path }
        val needed = build.files.sumOf { if (it.path in kept) 0L else it.size }
        dest.mkdirs()
        val free = dest.usableSpace
        if (needed >= free) throw IOException("Not enough free storage: copying your files needs ${needed shr 20} MB, ${free shr 20} MB free.")
        val done = ArrayList(kept.values)
        var bytes = 0L
        fun save() {
            dir.mkdirs()
            val new = File(dir, list(game).name + ".new")
            new.writeText(VaultJson.encodeToString(CopiedList.serializer(), CopiedList(source.uri, done)))
            if (!new.renameTo(list(game))) throw IOException("Couldn't save the list of copied files")
        }
        var saved = System.nanoTime()
        try {
            for (f in build.files) {
                ensureActive()
                if (f.path !in kept) {
                    val out = File(dest, f.path)
                    val part = File(dest, f.path + ".part")
                    out.parentFile?.mkdirs()
                    val md = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    listing.open(build.source(f)).use { input ->
                        part.outputStream().use { o ->
                            val buffer = ByteArray(1 shl 20)
                            while (true) {
                                ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                md.update(buffer, 0, n); o.write(buffer, 0, n); size += n
                                onProgress(ratio(bytes + size, build.bytes), f.path)
                            }
                        }
                    }
                    if (size != f.size) throw IOException("${f.path} changed while it was being copied. Set up again when nothing else is using the folder.")
                    out.delete()
                    if (!part.renameTo(out)) throw IOException("Couldn't save ${f.path}")
                    done += Copied(f.path, f.size, f.modified, "sha256:" + md.digest().hex())
                    // Android can end the app without running the finally below. Not after every file: a game can have thousands.
                    if (System.nanoTime() - saved > SAVE_EVERY_NS) { save(); saved = System.nanoTime() }
                }
                bytes += f.size
            }
        } finally {
            // Also when it's cut off: the next try carries on from here.
            save()
        }
        done.map { FileEntry(it.path, it.size, it.hash) }
    }

    /** Whether PortHub's copy of [game] was made from [source]. */
    fun holds(game: LibraryGame, source: LocalSource) = copied(game)?.uri == source.uri

    /** The download folder of [game] is about to hold a store's files. */
    fun forgetCopy(game: LibraryGame) { list(game).delete() }

    private fun list(game: LibraryGame) = File(dir, java.net.URLEncoder.encode(game.key, "UTF-8") + ".json")
    private fun copied(game: LibraryGame) = runCatching { VaultJson.decodeFromString(CopiedList.serializer(), list(game).readText()) }.getOrNull()

    /** A file as it was in the folder when it was copied. */
    @Serializable
    private data class Copied(val path: String, val size: Long, val modified: Long, val hash: String)

    @Serializable
    private data class CopiedList(val uri: String, val files: List<Copied>)

    private companion object {
        val VaultJson = Json { ignoreUnknownKeys = true }
        const val SAVE_EVERY_NS = 2_000_000_000L
        val SOURCES = MapSerializer(String.serializer(), LocalSource.serializer())
        val COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        fun ratio(a: Long, b: Long) = if (b <= 0) 1f else (a.toFloat() / b).coerceIn(0f, 1f)
    }
}
