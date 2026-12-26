package dev.porthub.saves

import dev.porthub.ports.PortJson
import dev.porthub.ports.SaveSpec
import dev.porthub.steam.SteamCloudSaves.CloudFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** Reads and writes one game's cloud files. */
interface CloudTransport {
    /** Whose cloud it is, as the player knows it. */
    val store: String get() = "Steam"
    suspend fun list(): List<CloudFile>
    suspend fun download(file: CloudFile, dest: File)
    /** What a file that the cloud doesn't have yet would be there, by its place on a PC ([CloudFile.path]). Null: that can't be told. */
    suspend fun newFile(path: String): CloudFile? = null
    /** Replaces files in the cloud by their cloud path, or adds those from [newFile]. Returning says nothing about success: list them again. */
    suspend fun upload(files: Map<CloudFile, File>, onProgress: (String) -> Unit)
}

/** What was the same on both sides after the last finished sync, and a change that was cut off. */
@Serializable
data class SyncState(val base: Map<String, String> = emptyMap(), val syncedAt: Long = 0, val pending: PendingDownload? = null)

/**
 * Files being replaced on the device: those that were there are in [backup] ([replaced]), the others are [added].
 * [incoming]: path -> SHA-1 of what is being written.
 */
@Serializable
data class PendingDownload(val backup: String, val replaced: List<String>, val added: List<String>, val incoming: Map<String, String>)

/**
 * Syncs one port's save folder with its store's cloud when the player asks, never by itself.
 *
 * Nothing is replaced on either side without a copy in [backups] first. Nothing is deleted on either side. The last synced
 * state is only recorded for files both sides were seen to have.
 *
 * [state]: where this account's state for the port is kept. [staging]: scratch space.
 */
class SaveSync(
    private val cloud: CloudTransport,
    private val spec: SaveSpec,
    private val root: File,
    private val backups: File,
    private val state: File,
    private val staging: File,
    private val now: () -> Long = System::currentTimeMillis,
    /** A cloud path's place in the save folder, null for files that don't belong in it. */
    private val place: (String) -> String? = { dev.porthub.steam.SteamCloudSaves.localPath(it, spec) },
    /**
     * For a port that keeps its saves where PortHub can't write: [root] is a copy of them then, and this gives it the files
     * (paths in [root]) that were just replaced there. When it throws, nothing may have changed in the port.
     */
    private val deliver: suspend (List<String>) -> Unit = {},
    /** Throws when the port's saves aren't what [root] was copied from any more: the player may have played while being asked. */
    private val unchanged: suspend () -> Unit = {},
    /** Which files in the save folder are sent although the cloud doesn't have them yet, if it has a name for them. Null: none. */
    private val sendNew: ((String) -> Boolean)? = null,
    /** The cloud path for a new local save. Defaults to the recipe's root plus its relative path. */
    private val newCloudPath: (String, List<CloudFile>) -> String = { path, _ -> spec.cloud + path },
) {
    private val name = "${cloud.store} Cloud"

    data class Result(val from: Side?, val files: Int, val backup: File?, val goneFromCloud: Int)

    /**
     * [choose] is asked when both copies changed, or when [want] (the direction the player asked for) would replace the only
     * copy that changed; null cancels. [safe] throws when the saves can't be touched now.
     */
    suspend fun sync(
        want: Side? = null, choose: suspend (SavePlan) -> Side?, safe: suspend () -> Unit, progress: (String) -> Unit,
    ): Result? = withContext(Dispatchers.IO) {
        safe()
        undoPending()
        progress("Comparing saves")
        val base = read().base
        val listed = cloud.list()
        val new = newFiles(listed)
        val remote = remote(listed, orNone = base.isEmpty() && new.isNotEmpty() && want != Side.CLOUD)
        val plan = SavePlan.of(local(remote.keys), remote, base, saves(new.keys))
        if (plan.nothingToDo) {
            record(remote)
            return@withContext Result(null, 0, null, plan.goneFromCloud.size)
        }
        val from = (if (plan.ask || (want != null && want != plan.from)) choose(plan) else plan.from) ?: return@withContext null
        if (from == Side.DEVICE && plan.upload.isEmpty()) throw IOException("This device has nothing to send to $name")
        if (from == Side.DEVICE && !spec.upload) throw IOException(
            (if (plan.ask) "" else "This device has newer saves. ") + "Sending saves to ${cloud.store} isn't switched on for this game yet, so nothing was changed.",
        )
        safe()
        unchanged()
        try {
            staging.deleteRecursively(); staging.mkdirs()
            if (from == Side.CLOUD) download(plan, remote, progress) else upload(plan, remote, new, progress)
        } finally { staging.deleteRecursively() }
    }

    /**
     * How the saves stand now. Only reads. [listed]: the cloud's files, when they were just asked for. [shared]: the folder
     * holds more than saves, so files in it don't mean there are any.
     */
    fun look(listed: List<CloudFile>?, shared: Boolean = false): SaveStatus {
        val s = read()
        val remote = listed?.mapNotNull { f -> place(f.path)?.let { it to f } }?.toMap()
        fun status(kind: SaveStatus.Kind, extra: Int = 0) =
            SaveStatus(kind, s.syncedAt, extra, cloudSeen = remote != null, canUpload = spec.upload, store = cloud.store)
        if (s.pending != null) return status(SaveStatus.Kind.CUT_OFF)
        if (s.base.isEmpty() && remote.isNullOrEmpty()) {
            // Where it's known which files are saves, the game's settings alone don't count.
            val some = !shared && if (sendNew != null) onlyHere(emptySet()).isNotEmpty() else root.walkTopDown().any { it.isFile && !excluded(it.relativeTo(root).invariantSeparatorsPath) }
            return status(if (some) SaveStatus.Kind.LOCAL_ONLY else SaveStatus.Kind.NOT_SYNCED)
        }
        // New slots the cloud has no file for: a sync leaves them alone, so "Synced" alone would hide them.
        val known = (s.base.keys + remote?.keys.orEmpty()).map { it.lowercase() }.toSet()
        val types = known.map { it.substringAfterLast('/').substringAfterLast('.', "") }.toSet()
        val extra = if (s.base.isEmpty()) 0 else saveFiles().keys.map { it.lowercase() }
            .count { it !in known && it.substringAfterLast('/').substringAfterLast('.', "") in types }
        if (!remote.isNullOrEmpty()) {
            val new = if (sendNew != null) saves(onlyHere(remote.keys)) else emptyList()
            val plan = SavePlan.of(local(remote.keys), remote, s.base, new)
            return status(when {
                plan.ask -> SaveStatus.Kind.CONFLICT
                plan.from == Side.CLOUD -> SaveStatus.Kind.CLOUD_NEWER
                plan.from == Side.DEVICE -> SaveStatus.Kind.CHANGED
                else -> SaveStatus.Kind.SYNCED
            }, if (plan.from == Side.DEVICE && new.isNotEmpty()) 0 else extra)
        }
        val here = local(emptySet()).associate { it.path.lowercase() to it.sha }
        val changed = s.base.any { (path, sha) -> here[path.lowercase()] != sha } || (sendNew != null && onlyHere(emptySet()).isNotEmpty())
        return status(if (changed) SaveStatus.Kind.CHANGED else SaveStatus.Kind.SYNCED, if (sendNew != null) 0 else extra)
    }

    // ---------------------------------------------------------------- cloud -> device

    private suspend fun download(plan: SavePlan, remote: Map<String, CloudFile>, progress: (String) -> Unit): Result {
        val wanted = remote.filterValues { it in plan.download }
        val staged = fetch(wanted, File(staging, "cloud"), progress)
        requireUnchanged(remote, plan)
        val backup = apply(staged)
        withContext(NonCancellable) { record(remote) }
        return Result(Side.CLOUD, staged.size, backup, plan.goneFromCloud.size)
    }

    /** Puts the saves in [dir] (one of [backups]) back on the device. What they replace is backed up first. Returns that backup. */
    suspend fun restore(dir: File, safe: suspend () -> Unit): File? = withContext(Dispatchers.IO) {
        if (dir.canonicalFile.parentFile != backups.canonicalFile) throw IOException("That isn't a save backup")
        safe()
        undoPending()
        val files = dir.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(dir).invariantSeparatorsPath }
        if (files.isEmpty()) throw IOException("That backup is empty")
        apply(files)
    }

    /** Writes the port's saves to [zip]. Not a cloud upload. Returns how many files. */
    suspend fun export(zip: File, safe: suspend () -> Unit): Int = withContext(Dispatchers.IO) {
        safe()
        undoPending()
        val files = saveFiles()
        if (files.isEmpty()) throw IOException("There are no saves on this device yet")
        if (files.size > MAX_ENTRIES || files.values.sumOf { it.length() } > MAX_TOTAL) throw IOException("There's too much in the save folder to export")
        zip.parentFile?.mkdirs()
        val part = File(zip.path + ".part")
        try {
            java.util.zip.ZipOutputStream(part.outputStream()).use { out ->
                for ((path, file) in files) {
                    coroutineContext.ensureActive()
                    out.putNextEntry(java.util.zip.ZipEntry(path).apply { time = file.lastModified() })
                    resolve(root, path).inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            java.nio.file.Files.move(part.toPath(), zip.toPath())
        } finally { part.delete() }
        files.size
    }

    /** Some ports keep their saves beside the game's files: once the saves are known, only the folders they're in count. */
    private fun saveFiles(): Map<String, File> {
        val folders = read().base.keys.map { it.substringBeforeLast('/', "").lowercase() }.toSet()
        return root.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(root).invariantSeparatorsPath }.filterKeys { path ->
            !excluded(path) && !path.endsWith(".porthub-part") && (folders.isEmpty() || path.substringBeforeLast('/', "").lowercase() in folders)
        }
    }

    /** Whether a save was written in the last few seconds: a game that's closing may not be done yet. */
    fun justWritten(): Boolean = saveFiles().values.any { now() - it.lastModified() in 0..SETTLE_MS }

    /** Puts the saves from an exported zip on the device. What they replace is backed up first. Returns that backup. */
    suspend fun import(zip: java.io.InputStream, safe: suspend () -> Unit): File? = withContext(Dispatchers.IO) {
        safe()
        undoPending()
        val dir = File(staging, "import")
        try {
            dir.deleteRecursively(); dir.mkdirs()
            val files = LinkedHashMap<String, File>()
            var total = 0L
            java.util.zip.ZipInputStream(zip).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (entry.isDirectory) continue
                    coroutineContext.ensureActive()
                    if (files.size >= MAX_ENTRIES) throw IOException("That zip has too many files for a save export")
                    val name = dev.porthub.builds.BuildPaths.normalize(entry.name)
                    if (excluded(name)) continue
                    val dest = resolve(dir, name)
                    if (files.keys.any { it.equals(name, ignoreCase = true) }) throw IOException("That zip has $name twice")
                    dest.parentFile?.mkdirs()
                    dest.outputStream().use { out ->
                        val b = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(b); if (n < 0) break
                            total += n
                            if (total > MAX_TOTAL) throw IOException("That zip is too large for a save export")
                            out.write(b, 0, n)
                        }
                    }
                    if (entry.time > 0) dest.setLastModified(entry.time)
                    files[name] = dest
                }
            }
            if (files.isEmpty()) throw IOException("That isn't a zip with saves")
            apply(files)
        } finally { staging.deleteRecursively() }
    }

    private fun excluded(path: String) = spec.exclude.any { path.startsWith(it.replace('\\', '/'), ignoreCase = true) }

    /** Replaces the device's copies with [files], all or none. Returns the backup of what was replaced. */
    private suspend fun apply(files: Map<String, File>): File? {
        val incoming = files.mapValues { sha1(it.value) }
        val backup = backupDir("device")
        val (replaced, added) = files.keys.partition { resolve(root, it).isFile }
        for (path in replaced) copyChecked(resolve(root, path), resolve(backup, path))
        coroutineContext.ensureActive()
        // Written down before the first file changes, so a cut-off sync can be undone next time.
        write(read().copy(pending = PendingDownload(backup.path, replaced, added, incoming)))
        withContext(NonCancellable) {
            try {
                for ((path, file) in files) replace(file, resolve(root, path), file.lastModified())
                for ((path, sha) in incoming) check(sha1(resolve(root, path)) == sha) { "$path wasn't written correctly" }
                deliver(files.keys.toList())
            } catch (t: Throwable) {
                undoPending(delivered = false)
                throw IOException("Your saves weren't changed: ${t.message}", t)
            }
            write(read().copy(pending = null))
        }
        return backup.takeIf { replaced.isNotEmpty() }
    }

    /**
     * Puts the device's saves back as they were before a download that was cut off. If the game was played since, its
     * saves are left alone, and the next comparison sees them as changed.
     */
    private suspend fun undoPending(delivered: Boolean = true) {
        val p = read().pending ?: return
        val backup = File(p.backup)
        val playedSince = (p.replaced + p.added).any { path ->
            val here = resolve(root, path)
            if (!here.isFile) return@any false
            val sha = sha1(here)
            sha != p.incoming[path] && !(path in p.replaced && resolve(backup, path).let { it.isFile && sha1(it) == sha })
        }
        if (!playedSince) {
            p.replaced.firstOrNull { !resolve(backup, it).isFile }?.let {
                throw IOException("An earlier sync was cut off, and its backup of $it is missing from ${backup.path}")
            }
            for (path in p.replaced) resolve(backup, path).let { replace(it, resolve(root, path), it.lastModified()) }
            for (path in p.added) resolve(root, path).delete()
            if (delivered && p.replaced.isNotEmpty()) deliver(p.replaced)
        }
        write(read().copy(pending = null))
    }

    // ---------------------------------------------------------------- device -> cloud

    private suspend fun upload(plan: SavePlan, remote: Map<String, CloudFile>, new: Map<String, CloudFile>, progress: (String) -> Unit): Result {
        val byPath = remote.entries.associate { it.key.lowercase() to it }
        val sending = LinkedHashMap<CloudFile, File>()
        for (save in plan.upload) {
            val copy = resolve(File(staging, "device"), save.path)
            copyChecked(resolve(root, save.path), copy)
            if (sha1(copy) != save.sha) throw IOException("${save.path} changed while syncing. Quit the game and sync again.")
            sending[byPath[save.path.lowercase()]?.value ?: new.getValue(save.path)] = copy
        }
        val replaced = remote.filterValues { it in sending }
        val old = fetch(replaced, File(staging, "cloud"), progress)
        requireUnchanged(remote, plan)
        val backup = if (old.isEmpty()) null else backupDir(name)
        if (backup != null) for ((path, file) in old) copyChecked(file, resolve(backup, path))
        val kept = backup?.let { " The cloud's old copy is in ${it.name}." } ?: ""

        val failure = runCatching { cloud.upload(sending, progress) }.exceptionOrNull()
        // Whatever the upload said, what's in the cloud now is what counts.
        progress("Checking $name")
        return withContext(NonCancellable) {
            val after = runCatching { remote() }.getOrElse {
                throw IOException("Couldn't check whether $name took your saves. Sync again to find out.$kept", it)
            }
            val arrived = sending.filter { (file, copy) -> after.values.any { it.path == file.path && it.hex == sha1(copy) } }
            record(after, finished = arrived.size == sending.size)
            if (arrived.size < sending.size) throw IOException(
                "$name took ${arrived.size} of ${sending.size} files" + (failure?.message?.let { " ($it)" } ?: "") +
                    ". Sync again to finish before playing on another device.$kept", failure,
            )
            Result(Side.DEVICE, arrived.size, backup, plan.goneFromCloud.size)
        }
    }

    // ---------------------------------------------------------------- both

    /** The cloud's files that belong in the save folder, by their path in it. */
    private suspend fun remote(orNone: Boolean = false) = remote(cloud.list(), orNone)

    private fun remote(listed: List<CloudFile>, orNone: Boolean): Map<String, CloudFile> {
        val out = LinkedHashMap<String, CloudFile>()
        val seen = HashSet<String>()
        for (f in listed) {
            val path = place(f.path) ?: continue
            if (!seen.add(path.lowercase())) throw IOException("$name has two files for $path")
            if (f.size !in 0..MAX_FILE) throw IOException("$path is too large to sync")
            out[path] = f
        }
        if (out.isEmpty() && !orNone) throw IOException("No $name saves for this game on your account")
        if (out.values.sumOf { it.size.toLong() } > MAX_TOTAL) throw IOException("This game's cloud saves are too large to sync")
        return out
    }

    /** The device's copies of [paths], and of files synced before. Anything else in the folder isn't PortHub's to judge. */
    private fun local(paths: Set<String>): List<LocalSave> = saves((paths + read().base.keys).associateBy { it.lowercase() }.values)

    /** Saves that aren't among [cloud], the paths there, and never were. An empty file is no save yet. */
    private fun onlyHere(cloud: Set<String>): List<String> {
        val known = (cloud + read().base.keys).map { it.lowercase() }.toSet()
        return root.walkTopDown().filter { it.isFile && it.length() > 0 }.map { it.relativeTo(root).invariantSeparatorsPath }
            .filter { !excluded(it) && !it.endsWith(".porthub-part") && it.lowercase() !in known && sendNew?.invoke(it) == true }.toList()
    }

    /** [onlyHere], with what each will be in the cloud. */
    private suspend fun newFiles(listed: List<CloudFile>): Map<String, CloudFile> {
        if (sendNew == null) return emptyMap()
        return onlyHere(listed.mapNotNull { place(it.path) }.toSet()).mapNotNull { path ->
            cloud.newFile(newCloudPath(path, listed))?.let { path to it }
        }.toMap()
    }

    private fun saves(paths: Collection<String>): List<LocalSave> {
        return paths.mapNotNull { path -> resolve(root, path).takeIf { it.isFile }?.let { LocalSave(path, it.length(), it.lastModified(), sha1(it)) } }
    }

    private suspend fun fetch(files: Map<String, CloudFile>, dir: File, progress: (String) -> Unit): Map<String, File> {
        val need = files.values.sumOf { it.size.toLong() }
        dir.mkdirs()
        if (dir.usableSpace < need * 2 + (16L shl 20)) throw IOException("Not enough free space to sync these saves")
        return files.entries.withIndex().associate { (i, e) ->
            coroutineContext.ensureActive()
            progress("$name ${i + 1}/${files.size}: ${e.key.substringAfterLast('/')}")
            val dest = resolve(dir, e.key)
            dest.parentFile?.mkdirs()
            if (e.value.size == 0) dest.writeBytes(ByteArray(0)) else cloud.download(e.value, dest)
            if (dest.length() != e.value.size.toLong() || sha1(dest) != e.value.hex) throw IOException("${e.key} didn't arrive intact from $name")
            dest.setLastModified(e.value.timestamp * 1000)
            e.key to dest
        }
    }

    /** Stops when either side changed since the comparison: the plan was made for other saves. */
    private suspend fun requireUnchanged(before: Map<String, CloudFile>, plan: SavePlan) {
        fun Map<String, CloudFile>.key() = entries.map { it.key to it.value.hex }.toSet()
        if (remote(orNone = before.isEmpty()).key() != before.key()) throw IOException("$name changed while syncing. Nothing was changed; sync again.")
        val here = saves(plan.upload.map { it.path }).associate { it.path.lowercase() to it.sha }
        for (save in plan.upload) if (here[save.path.lowercase()] != save.sha) {
            throw IOException("The saves on this device changed while syncing. Quit the game and sync again.")
        }
    }

    /** Remembers the files that are the same on both sides now, and the time if the sync [finished]. Others keep what was remembered, so a later sync sees the difference. */
    private fun record(remote: Map<String, CloudFile>, finished: Boolean = true) {
        val here = local(remote.keys).associate { it.path.lowercase() to it.sha }
        val same = remote.filter { (path, f) -> here[path.lowercase()] == f.hex }.entries.associate { it.key to it.value.hex }
        val old = read()
        val others = old.base.filterKeys { k -> same.keys.none { it.equals(k, ignoreCase = true) } }
        write(old.copy(base = others + same, syncedAt = if (finished) now() else old.syncedAt))
    }

    private fun backupDir(side: String): File {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(Date(now()))
        return generateSequence(1) { it + 1 }.map { File(backups, "$stamp $side" + if (it > 1) " ($it)" else "") }.first { !it.exists() }
    }

    fun read(): SyncState = if (!state.isFile) SyncState() else runCatching {
        PortJson.decodeFromString(SyncState.serializer(), state.readText())
    }.getOrElse { throw IOException("PortHub's record of the last sync can't be read", it) }

    private fun write(s: SyncState) {
        state.parentFile?.mkdirs()
        val tmp = File(state.path + ".tmp")
        tmp.outputStream().use { it.write(PortJson.encodeToString(SyncState.serializer(), s).toByteArray()); it.fd.sync() }
        java.nio.file.Files.move(tmp.toPath(), state.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        private const val SETTLE_MS = 5_000L
        private const val MAX_ENTRIES = 5000
        private const val MAX_FILE = 256 * 1024 * 1024
        private const val MAX_TOTAL = 1024L * 1024 * 1024

        fun sha1(file: File): String {
            val md = MessageDigest.getInstance("SHA-1")
            file.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /** [path] below [dir]; a link that leads out of it is refused. */
        internal fun resolve(dir: File, path: String): File {
            val f = dev.porthub.builds.BuildPaths.resolve(dir, path)
            if (!f.canonicalFile.toPath().startsWith(dir.canonicalFile.toPath())) throw IOException("$path leads outside the save folder")
            return f
        }

        private fun copyChecked(from: File, to: File) {
            to.parentFile?.mkdirs()
            from.copyTo(to, overwrite = true)
            to.setLastModified(from.lastModified())
            if (sha1(from) != sha1(to)) throw IOException("${from.name} changed while it was copied. Quit the game and sync again.")
        }

        /** Swaps [to] for a copy of [from] in one step. */
        private fun replace(from: File, to: File, modified: Long) {
            to.parentFile?.mkdirs()
            val part = File(to.path + ".porthub-part")
            from.copyTo(part, overwrite = true)
            part.setLastModified(modified)
            java.nio.file.Files.move(part.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
