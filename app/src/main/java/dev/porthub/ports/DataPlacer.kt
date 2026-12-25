package dev.porthub.ports

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import dev.porthub.builds.BuildPaths
import dev.porthub.builds.WrongBuildException
import dev.porthub.vault.LocalCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** Copies downloaded game files to where a port expects them. */
class DataPlacer(private val context: Context) {

    data class Plan(val files: List<Pair<File, String>>, val totalBytes: Long, val missing: List<String>)

    fun hasAllFilesAccess(): Boolean = FileAccess.granted(context)

    fun sharedRoot(): File = Environment.getExternalStorageDirectory()

    /** The storage [DataSpec.target] is on, for files that come from [download]. */
    fun rootFor(spec: DataSpec, download: File): File =
        if (spec.besideDownload) storageOf(download.path)?.let(::File) ?: sharedRoot() else sharedRoot()

    /** The roots of the SD cards that are in. */
    fun cards(): List<File> = context.getExternalFilesDirs(null).mapNotNull { dir -> dir?.let { storageOf(it.path) } }.map(::File).distinct() - sharedRoot()

    /** The folder of the port's saves. They're next to the game for a port that writes them there, so maybe on the SD card. */
    fun savesDir(recipe: Recipe): File? {
        val saves = recipe.saves ?: return null
        val game = recipe.data.target
        val root = if (recipe.data.besideDownload && game != null && saves.target.startsWith("$game/")) {
            (cards() + sharedRoot()).filter { File(it, game).isDirectory }
                .maxByOrNull { File(it, saves.target).lastModified() } ?: sharedRoot()
        } else sharedRoot()
        return File(root, saves.target)
    }

    fun destinationLabel(spec: DataSpec): String = when (spec.mode) {
        "saf" -> "a folder you pick"
        "source" -> "nowhere: the port reads your dump where it is"
        else -> if (spec.besideDownload) "${spec.target}, where your downloads are" else "Internal storage/${spec.target}"
    }

    /** Android lets PortHub write to other apps' obb folders because it may install apps, but not on every device. */
    private fun checkReachable(dest: File, spec: DataSpec) {
        if (spec.target?.startsWith("Android/obb/") != true) return
        dest.mkdirs()
        check(dest.isDirectory && dest.canWrite()) {
            "Android didn't let PortHub open ${spec.target}. Allow PortHub to install unknown apps in Android's settings, then continue the setup."
        }
    }

    /** Which files from [source] match the recipe's include globs, and which required files are absent. */
    fun plan(source: File, spec: DataSpec, otherStore: Boolean = false): Plan = planFiles(source, spec, otherStore)

    /** Copy into a folder in shared storage ("shared" and "stage" modes). */
    /**
     * [unchanged]: whether a file of the download is the same in the build copied there before. Only then can a copy
     * that's already there be kept, which also keeps changes the port made to it.
     */
    suspend fun copyToShared(
        plan: Plan, spec: DataSpec, unchanged: (File) -> Boolean = { true }, onProgress: (Float, String) -> Unit,
    ): File =
        withContext(Dispatchers.IO) {
            check(hasAllFilesAccess()) { "PortHub needs ${FileAccess.label} to write to shared storage" }
            val root = plan.files.firstOrNull()?.let { rootFor(spec, it.first) } ?: sharedRoot()
            val dest = File(root, requireNotNull(spec.target))
            val gate = ProgressGate()
            fun report(p: Float, name: String) {
                if (gate.ready(p >= 1f)) onProgress(p, name)
            }
            spec.love?.let { love ->
                // A LÖVE game inside a Windows .exe: write it out as a .love (patched), nothing else to copy.
                val exe = plan.files.firstOrNull { (_, rel) -> rel.equals(love.exe, ignoreCase = true) }?.first
                    ?: error("${love.exe} isn't in the download")
                val free = root.usableSpace
                check(exe.length() < free) {
                    "Not enough free storage: the game needs up to ${exe.length() shr 20} MB, ${free shr 20} MB free."
                }
                LoveArchive.extract(exe, File(dest, love.out), love) { p -> ensureActive(); report(p, love.out) }
                return@withContext dest
            }
            spec.zipAs?.let { name ->
                val free = root.usableSpace
                check(plan.totalBytes < free) {
                    "Not enough free storage: the ZIP needs up to ${plan.totalBytes shr 20} MB, ${free shr 20} MB free."
                }
                dest.mkdirs()
                writeZip(plan, File(dest, name)) { done -> ensureActive(); report(ratio(done, plan.totalBytes), name) }
                return@withContext dest
            }
            checkReachable(dest, spec)
            val needed = plan.files.sumOf { (file, rel) ->
                val out = File(dest, spec.rename[rel] ?: rel)
                if (out.exists() && out.length() == file.length() && unchanged(file)) 0L else file.length()
            }
            val free = root.usableSpace
            // Moving within one storage needs room for one file at a time (each is deleted from the download once copied).
            // A download on the SD card frees nothing here.
            val sameStorage = plan.files.all { (file, _) -> file.startsWith(root) || file.startsWith(context.filesDir) }
            val room = if (spec.move && sameStorage) plan.files.maxOfOrNull { it.first.length() } ?: 0L else needed
            check(room < free) {
                "Not enough free storage: copying needs ${needed shr 20} MB, ${free shr 20} MB free. Free up some space and try again."
            }
            removeLeftovers(dest, spec)
            var done = 0L
            for ((folder, name) in spec.pack) {
                val before = done
                packFolder(plan, folder, File(dest, name), spec.edits) { n -> ensureActive(); done = before + n; report(ratio(done, plan.totalBytes), name) }
            }
            for ((file, rel) in plan.files) {
                ensureActive()
                if (spec.pack.keys.any { rel.startsWith("$it/") }) continue
                val out = File(dest, spec.rename[rel] ?: rel)
                val edits = spec.edits[rel]
                if (edits != null) {
                    out.parentFile?.mkdirs()
                    out.writeBytes(edited(file, rel, edits))
                    done += file.length()
                    report(ratio(done, plan.totalBytes), rel)
                    continue
                }
                // Skip only files already copied from this exact source (same size, not older).
                if (out.exists() && out.length() == file.length() && out.lastModified() >= file.lastModified() && unchanged(file)) {
                    done += file.length()
                    report(ratio(done, plan.totalBytes), rel)
                    continue
                }
                out.parentFile?.mkdirs()
                val size = file.length()
                if (spec.move) {
                    // Same storage, but Android/data is mounted apart from shared storage, so renaming may fail.
                    if (!file.renameTo(out) || out.length() != size) {
                        copyFileFast(file, out)
                        check(out.length() == size) { "Couldn't copy $rel (${out.length()} of $size bytes written)" }
                        file.delete()
                    }
                } else copyFileFast(file, out)
                done += size
                report(ratio(done, plan.totalBytes), rel)
            }
            writeDefaults(dest, spec)
            dest
        }

    /**
     * Copy into a folder the player picked ("saf" mode), or into [DataSpec.target] below it. The files in
     * [DataSpec.requiredFiles] go last: a port that looks for them won't take a copy that was cut short for a whole game.
     */
    suspend fun copyToTree(plan: Plan, spec: DataSpec, tree: Uri, onProgress: (Float, String) -> Unit) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        fun children(dir: Uri): MutableMap<String, Doc> {
            val found = HashMap<String, Doc>()
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(dir))
            resolver.query(uri, DOC_COLUMNS, null, null, null)?.use { c ->
                while (c.moveToNext()) found[c.getString(1)] = Doc(
                    DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)),
                    c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, c.getLong(3), c.getLong(4),
                )
            } ?: error("Can't open the selected folder")
            return found
        }
        val listed = HashMap<Uri, MutableMap<String, Doc>>()
        fun listing(dir: Uri) = listed.getOrPut(dir) { children(dir) }
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val dirs = hashMapOf("" to root)
        fun dirFor(path: String): Uri = dirs.getOrPut(path) {
            val parent = dirFor(path.substringBeforeLast('/', ""))
            val name = path.substringAfterLast('/')
            listing(parent)[name]?.takeIf { it.isDir }?.uri
                ?: DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
                ?: error("Can't create folder $path")
        }
        val base = spec.target?.let { "$it/" }.orEmpty()
        val files = requiredLast(plan.files, spec.requiredFiles)
        fun existing(rel: String) = listing(dirFor((base + rel).substringBeforeLast('/', "")))[rel.substringAfterLast('/')]
        // Same rule as copyToShared: a file copied from this exact download is kept.
        val done0 = files.filter { (file, rel) ->
            existing(rel)?.let { !it.isDir && it.size == file.length() && it.modified >= file.lastModified() } == true
        }.mapTo(HashSet()) { it.second }
        // A port's own folder is on internal storage. Elsewhere the free space isn't known.
        if (tree.authority != "com.android.externalstorage.documents") {
            val needed = files.sumOf { (file, rel) -> if (rel in done0) 0L else file.length() }
            val free = context.filesDir.usableSpace
            check(needed < free) {
                "Not enough free storage: copying needs ${needed shr 20} MB, ${free shr 20} MB free. Free up some space and try again."
            }
        }
        var done = 0L
        val gate = ProgressGate()
        for ((file, rel) in files) {
            ensureActive()
            if (rel !in done0) {
                val name = rel.substringAfterLast('/')
                val parent = dirFor((base + rel).substringBeforeLast('/', ""))
                existing(rel)?.let { DocumentsContract.deleteDocument(resolver, it.uri) }
                val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name) ?: error("Can't create $rel")
                resolver.openOutputStream(doc, "w")!!.use { o ->
                    file.inputStream().use { it.copyTo(o, bufferSizeFor(file.length())) }
                }
            }
            done += file.length()
            if (gate.ready(done >= plan.totalBytes)) onProgress(ratio(done, plan.totalBytes), rel)
        }
    }

    private class Doc(val uri: Uri, val isDir: Boolean, val size: Long, val modified: Long)

    companion object {
        private val DOC_COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        /** [files] with the ones named in [required] at the end. */
        fun requiredLast(files: List<Pair<File, String>>, required: List<String>): List<Pair<File, String>> {
            val (last, first) = files.partition { (_, rel) ->
                required.any { rel.equals(it, ignoreCase = true) || rel.endsWith("/$it", ignoreCase = true) }
            }
            return first + last
        }

        private fun ratio(a: Long, b: Long) = if (b <= 0) 1f else (a.toFloat() / b).coerceIn(0f, 1f)

        /** The storage a path in an app's own Android/data folder is on, or null for any other path. */
        fun storageOf(path: String): String? = path.substringBefore("/Android/data/", "").takeIf { it.isNotEmpty() }

        /**
         * See [plan]. With [DataSpec.rootMarker], paths are relative to the folder that holds the marker. Recipes are written for Steam's
         * folders; a copy from another store ([otherStore]), or one that seems to lack files, may hold the same game a folder deeper.
         */
        fun planFiles(source: File, spec: DataSpec, otherStore: Boolean = false): Plan {
            if (spec.rootMarker != null) return planAt(findRoot(source, spec.rootMarker) ?: return Plan(emptyList(), 0, listOf(spec.rootMarker)), spec)
            val plan = planAt(source, spec)
            if (spec.requiredFiles.isEmpty() || plan.missing.isEmpty() && !otherStore) return plan
            val globs = spec.include.map(::globToRegex)
            val required = spec.requiredFiles.map { LocalCheck.placed(it, spec.include, globs) }
            // A bare file name may be meant to be deeper, so by itself it says nothing about where the game is.
            if (plan.missing.isEmpty() && required.none { '/' in it }) return plan
            val all = source.walkTopDown().onEnter { it == source || !it.name.startsWith(".") }.filter { it.isFile }.map { it.relativeTo(source).invariantSeparatorsPath }.toList()
            val names = all.mapTo(HashSet()) { it.lowercase() }
            fun whole(folder: String) = required.all { r ->
                val at = (if (folder.isEmpty()) r else "$folder/$r").lowercase()
                at in names || names.any { it.startsWith("$at/") }
            }
            if (whole("")) return plan
            val folder = LocalCheck.findRoot(all, required, null, "the game")
            return if (folder.isNullOrEmpty() || !whole(folder)) plan else planAt(File(source, folder), spec)
        }

        private fun planAt(root: File, spec: DataSpec): Plan {
            val globs = spec.include.map(::globToRegex)
            val left = spec.exclude.map(::globToRegex)
            val files = root.walkTopDown()
                // Links could point outside the download.
                .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
                .map { it to it.relativeTo(root).invariantSeparatorsPath }
                .filter { (_, rel) -> globs.any { it.matches(rel) } && left.none { it.matches(rel) } }
                .filterNot { (_, rel) -> rel.startsWith(".DepotDownloader") || rel.startsWith("depotdownloader") }
                .toList()
            BuildPaths.unique(files, { it.second }, { it.first })
            val names = files.map { it.second.lowercase() }
            val missing = spec.requiredFiles.filter { req ->
                val r = req.lowercase()
                // Some recipes name a folder (Singularity's "Binaries").
                names.none { it == r || it.endsWith("/$r") || it.startsWith("$r/") || "/$r/" in it }
            }
            return Plan(files, files.sumOf { it.first.length() }, missing)
        }

        /**
         * The shallowest folder under [source] (itself included) that holds [marker], ignoring case. Throws when two
         * folders at that depth do: either could be the game, and picking one would be a guess.
         */
        fun findRoot(source: File, marker: String): File? {
            var level = listOf(source)
            while (level.isNotEmpty()) {
                val roots = level.filter { dir -> dir.list()?.any { it.equals(marker, ignoreCase = true) } == true }
                if (roots.size > 1) throw WrongBuildException(
                    "The download has more than one folder that could be the game: " +
                        roots.joinToString { it.relativeTo(source).invariantSeparatorsPath } + ". Your download was kept.",
                )
                roots.firstOrNull()?.let { return it }
                level = level.flatMap { d -> d.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }.orEmpty() }
                    .sortedBy { it.name.lowercase() }
            }
            return null
        }

        /** Deletes the files [DataSpec.remove] names from [dest], unless [DataSpec.include] covers them too. */
        fun removeLeftovers(dest: File, spec: DataSpec) {
            if (spec.remove.isEmpty() || !dest.isDirectory) return
            val remove = spec.remove.map(::globToRegex)
            val keep = spec.include.map(::globToRegex)
            dest.walkTopDown().filter { it.isFile }.toList().forEach { f ->
                val rel = f.relativeTo(dest).invariantSeparatorsPath
                if (remove.any { it.matches(rel) } && keep.none { it.matches(rel) }) f.delete()
            }
        }

        /** [file]'s text with each [from, to] of [edits] applied. Throws when a "from" isn't there: the game changed. */
        private fun edited(file: File, rel: String, edits: List<List<String>>): ByteArray {
            var text = file.readText()
            for ((from, to) in edits) {
                if (from !in text) throw WrongBuildException("$rel isn't what this port's setup expects. The game was probably updated. Your download was kept.")
                text = text.replace(from, to)
            }
            return text.toByteArray()
        }

        /** Writes the plan's files below [folder] into [out], uncompressed, with paths relative to [folder]. */
        fun packFolder(plan: Plan, folder: String, out: File, edits: Map<String, List<List<String>>>, onProgress: (Long) -> Unit = {}) {
            out.parentFile?.mkdirs()
            val tmp = File(out.parentFile, out.name + ".part")
            var done = 0L
            java.util.zip.ZipOutputStream(tmp.outputStream().buffered(1 shl 20)).use { zip ->
                val buffer = ByteArray(1 shl 20)
                for ((file, rel) in plan.files) {
                    if (!rel.startsWith("$folder/")) continue
                    val changed = edits[rel]?.let { edited(file, rel, it) }
                    fun read(use: (ByteArray, Int) -> Unit) = (changed?.inputStream() ?: file.inputStream()).use { input ->
                        while (true) { val n = input.read(buffer); if (n < 0) break; use(buffer, n) }
                    }
                    // A stored entry needs its checksum up front.
                    val crc = java.util.zip.CRC32()
                    read { b, n -> crc.update(b, 0, n) }
                    zip.putNextEntry(java.util.zip.ZipEntry(rel.removePrefix("$folder/")).apply {
                        method = java.util.zip.ZipEntry.STORED
                        size = changed?.size?.toLong() ?: file.length()
                        compressedSize = size
                        this.crc = crc.value
                    })
                    read { b, n -> zip.write(b, 0, n); done += n; onProgress(done) }
                    zip.closeEntry()
                }
            }
            out.delete()
            check(tmp.renameTo(out)) { "Couldn't finish ${out.name}" }
        }

        /** Adds the files of [DataSpec.defaults] that aren't in [dest] yet. */
        fun writeDefaults(dest: File, spec: DataSpec) {
            for ((rel, lines) in spec.defaults) {
                val out = File(dest, rel)
                require(out.canonicalFile.startsWith(dest.canonicalFile)) { "$rel is outside the game's folder" }
                if (out.exists()) continue
                out.parentFile?.mkdirs()
                out.writeText(lines.joinToString("\n", postfix = "\n"))
            }
        }

        /** Writes the plan's files into [out] (written to a .part file first, so a cancelled run leaves no broken ZIP). */
        fun writeZip(plan: Plan, out: File, onProgress: (Long) -> Unit = {}) {
            val tmp = File(out.parentFile, out.name + ".part")
            var done = 0L
            java.util.zip.ZipOutputStream(tmp.outputStream().buffered(1 shl 20)).use { zip ->
                zip.setLevel(1)
                for ((file, rel) in plan.files) {
                    zip.putNextEntry(java.util.zip.ZipEntry(rel).apply { time = file.lastModified() })
                    file.inputStream().use { it.copyTo(zip, 1 shl 20) }
                    zip.closeEntry()
                    done += file.length()
                    onProgress(done)
                }
            }
            out.delete()
            check(tmp.renameTo(out)) { "Couldn't finish ${out.name}" }
        }

        /** "**" = any path, "*" = any name segment. Case-insensitive, like Windows game files. */
        fun globToRegex(glob: String): Regex {
            val sb = StringBuilder()
            var i = 0
            while (i < glob.length) {
                val c = glob[i]
                when {
                    glob.startsWith("**/", i) -> { sb.append("(?:.*/)?"); i += 3; continue }
                    glob.startsWith("**", i) -> { sb.append(".*"); i += 2; continue }
                    c == '*' -> sb.append("[^/]*")
                    c == '?' -> sb.append("[^/]")
                    else -> sb.append(Regex.escape(c.toString()))
                }
                i++
            }
            return Regex(sb.toString(), RegexOption.IGNORE_CASE)
        }
    }
}
