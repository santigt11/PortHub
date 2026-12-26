package dev.porthub.steam

import dev.porthub.diagnostics.Log
import dev.porthub.ports.SaveSpec
import `in`.dragonbra.javasteam.enums.ESteamRealm
import `in`.dragonbra.javasteam.protobufs.steamclient.Enums.ECloudStoragePersistState
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.SteamCloud
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Steam Cloud saves, with the user's own Steam sign-in: lists a game's cloud files, copies them to the device, and replaces
 * them when SaveSync asks. Nothing is ever deleted in the cloud. [pull] only downloads, for keeping a separate copy.
 *
 * Cloud file paths start with a root token (`%GameInstall%Saves/slot0.celeste`, `%WinAppDataLocal%Game/...`).
 * Without a recipe mapping, files are mirrored under the game's PortHub folder with the token as the first folder
 * (`Steam Cloud/GameInstall/Saves/slot0.celeste`), so the layout can be checked and mapped later. With a recipe's
 * [SaveSpec], files under its `cloud` prefix go straight into the port's save folder. Files that would be replaced
 * are first copied to a dated backup folder next to it.
 */
class SteamCloudSaves(private val steam: SteamManager) {
    /** One game's, for SaveSync. */
    fun of(appId: Int): dev.porthub.saves.CloudTransport = object : dev.porthub.saves.CloudTransport {
        override suspend fun list() = list(appId)
        override suspend fun download(file: CloudFile, dest: File) = download(appId, file, dest)
        // Steam names a file by its place on a PC. SaveSync only asks for those the recipe took from the game's own rule.
        override suspend fun newFile(path: String) = CloudFile(path, path, 0, 0, ByteArray(0))
        override suspend fun upload(files: Map<CloudFile, File>, onProgress: (String) -> Unit) = upload(appId, files, onProgress)
    }

    /** [path]: with its root token, for placing it; [name]: as Steam stores it, for downloading it. */
    data class CloudFile(val path: String, val name: String, val size: Int, val timestamp: Long, val sha: ByteArray,
        /** Which systems Steam sends the file to, as Steam's own bit mask. */ val platforms: Int = -1)

    data class Result(val copied: Int, val skipped: Int, val failed: Int, val backedUp: Int, val folder: File, val backup: File?)

    // JavaSteam's Steam Cloud handler (the same calls Steam's own client makes).
    private val cloud: SteamCloud by lazy { steam.client.getHandler(SteamCloud::class.java)!! }

    /** Every file the game keeps in the user's Steam Cloud. */
    suspend fun list(appId: Int): List<CloudFile> {
        steam.awaitOnline()
        val changes = cloud.getAppFileListChange(appId).await()
        val prefixes = changes.pathPrefixes
        // Steam also lists files that were deleted or forgotten in the cloud; only persisted ones can be downloaded.
        return changes.files.filter { it.persistState == ECloudStoragePersistState.k_ECloudStoragePersistStatePersisted }.map { f ->
            val prefix = prefixes.getOrNull(f.pathPrefixIndex).orEmpty()
            CloudFile(path = prefix + f.filename, name = f.filename, size = f.rawFileSize, timestamp = f.timestamp.time / 1000, sha = f.shaFile, platforms = f.platformsToSync)
        }
    }

    /**
     * Copies the game's cloud saves to the phone: into [spec]'s folder when given, else mirrored into [mirrorRoot].
     * Unchanged files (same size and not older) are skipped; replaced ones are backed up first.
     */
    suspend fun pull(appId: Int, spec: SaveSpec?, mirrorRoot: File, onProgress: (String) -> Unit): Result = withContext(Dispatchers.IO) {
        val files = list(appId)
        Log.i(TAG, "app $appId: ${files.size} cloud files")
        if (files.isEmpty()) throw IOException("No Steam Cloud saves for this game on your account")
        val root = spec?.let { File(android.os.Environment.getExternalStorageDirectory(), it.target) } ?: mirrorRoot
        class Pick(val file: CloudFile, val dest: File, val priority: Int)
        // One destination = one cloud file. The primary root (Linux build) wins over aliases (Windows saves).
        val picks = LinkedHashMap<String, Pick>()
        for (f in files) {
            val mapped = if (spec != null) match(f.path, spec) else localPath(f.path, null)?.let { 0 to it }
            if (mapped == null) continue
            val (priority, rel) = mapped
            val dest = File(root, rel)
            val old = picks[rel]
            if (old == null || priority < old.priority || priority == old.priority && f.timestamp > old.file.timestamp) {
                picks[rel] = Pick(f, dest, priority)
            }
        }
        val wanted = picks.values.toList()
        if (wanted.isEmpty()) throw IOException("None of the ${files.size} cloud files are under '${spec?.cloud}'")
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val backup = File(root.parentFile, "${root.name} (backup $stamp)")
        var copied = 0; var skipped = 0; var failed = 0; var backedUp = 0
        for ((i, pick) in wanted.withIndex()) {
            val file = pick.file
            val dest = pick.dest
            onProgress("Steam Cloud ${i + 1}/${wanted.size}: ${file.path.substringAfterLast('/')}")
            if (dest.isFile && dest.length() == file.size.toLong() && dest.lastModified() / 1000 >= file.timestamp) {
                skipped++
                continue
            }
            if (dest.isFile) {
                val copy = File(backup, dest.relativeTo(root).path)
                copy.parentFile?.mkdirs()
                dest.copyTo(copy, overwrite = true)
                backedUp++
            }
            try {
                download(appId, file, dest)
                dest.setLastModified(file.timestamp * 1000)
                copied++
            } catch (e: IOException) {
                Log.w(TAG, "app $appId: ${e.message}")
                failed++
            }
        }
        if (copied == 0 && skipped == 0) throw IOException("Couldn't download any of the ${wanted.size} cloud files")
        Result(copied, skipped, failed, backedUp, root, backup.takeIf { backedUp > 0 })
    }

    /**
     * Sends [files] as one batch, the way Steam's own client does. Each goes to the exact cloud path it came from. Steam
     * may apply a batch only in part, so the caller checks the list afterwards (SaveSync).
     */
    suspend fun upload(appId: Int, files: Map<CloudFile, File>, onProgress: (String) -> Unit) = withContext(Dispatchers.IO) {
        steam.awaitOnline()
        val batch = cloud.beginAppUploadBatch(
            appId = appId, machineName = android.os.Build.MODEL ?: "Android", filesToUpload = files.keys.map { it.path },
            clientId = steam.cloudClientId(), appBuildId = 0,
        ).await()
        // A refused request comes back empty instead of failing.
        if (batch.batchID == 0L) throw IOException("Steam didn't accept the upload")
        var ok = false
        try {
            for ((i, e) in files.entries.withIndex()) {
                onProgress("Sending ${i + 1}/${files.size}: ${e.key.path.substringAfterLast('/')}")
                send(appId, batch.batchID, e.key, e.value)
            }
            ok = true
        } finally {
            // Also when cancelled: an open batch would keep other devices waiting.
            withContext(kotlinx.coroutines.NonCancellable) {
                cloud.completeAppUploadBatch(
                    appId, batch.batchID, if (ok) `in`.dragonbra.javasteam.enums.EResult.OK else `in`.dragonbra.javasteam.enums.EResult.Fail,
                ).await()
            }
        }
    }

    private suspend fun send(appId: Int, batch: Long, file: CloudFile, from: File) {
        val bytes = from.readBytes()
        val sha = java.security.MessageDigest.getInstance("SHA-1").digest(bytes)
        val info = cloud.beginFileUpload(
            appId = appId, fileSize = bytes.size, rawFileSize = bytes.size, fileSha = sha, timestamp = Date(from.lastModified()),
            filename = file.path, platformsToSync = file.platforms, canEncrypt = false, uploadBatchId = batch,
        ).await()
        if (info.encryptFile) throw IOException("Steam wants ${file.path} encrypted, which PortHub can't do")
        // No blocks: Steam already has a file with this content and uses that.
        if (info.blockRequests.isEmpty()) return
        val failure = runCatching {
            for (b in info.blockRequests) {
                val body = b.explicitBodyData.takeIf { it.isNotEmpty() }
                    ?: bytes.copyOfRange(b.blockOffset.toInt(), b.blockOffset.toInt() + b.blockLength)
                if (!b.useHttps) Log.w(TAG, "app $appId: Steam asked for an unencrypted upload")
                val connection = URL((if (b.useHttps) "https://" else "http://") + b.urlHost + b.urlPath).openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "PUT"
                    connection.doOutput = true
                    connection.connectTimeout = 30_000
                    connection.readTimeout = 60_000
                    b.requestHeaders.filterNot { it.name.equals("Content-Length", true) || it.name.equals("Host", true) }
                        .forEach { connection.setRequestProperty(it.name, it.value) }
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                    if (connection.responseCode !in 200..299) throw IOException("Steam Cloud upload of ${file.path}: HTTP ${connection.responseCode}")
                } finally { connection.disconnect() }
            }
        }.exceptionOrNull()
        val committed = withContext(kotlinx.coroutines.NonCancellable) { cloud.commitFileUpload(failure == null, appId, sha, file.path).await() }
        if (failure != null) throw failure
        if (!committed) throw IOException("Steam didn't keep ${file.path}")
    }

    suspend fun download(appId: Int, file: CloudFile, dest: File) {
        val r = runCatching { cloud.clientFileDownload(appId, file.path, ESteamRealm.SteamGlobal).await() }
            .recoverCatching { if (file.path != file.name) cloud.clientFileDownload(appId, file.name, ESteamRealm.SteamGlobal).await() else throw it }
            .getOrElse { throw IOException("Steam Cloud download of ${file.path}: ${it.message ?: it}", it) }
        if (r.urlHost.isNullOrEmpty()) throw IOException("Steam has no download for ${file.path}")
        if (r.encrypted) throw IOException("${file.path} is encrypted in Steam Cloud")
        val url = URL((if (r.useHttps) "https://" else "http://") + r.urlHost + r.urlPath)
        val connection = url.openConnection() as HttpURLConnection
        r.requestHeaders.forEach { connection.setRequestProperty(it.name, it.value) }
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        if (connection.responseCode !in 200..299) throw IOException("Steam Cloud download of ${file.path}: HTTP ${connection.responseCode}")
        dest.parentFile?.mkdirs()
        val tmp = File(dest.path + ".part")
        connection.inputStream.use { input ->
            // Steam stores bigger files zipped (one entry); file_size is then smaller than raw_file_size.
            if (r.fileSize in 1 until r.rawFileSize) {
                ZipInputStream(input).use { zip ->
                    zip.nextEntry ?: throw IOException("${file.path}: empty archive")
                    tmp.outputStream().use { zip.copyTo(it) }
                }
            } else {
                tmp.outputStream().use { input.copyTo(it) }
            }
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) throw IOException("Couldn't write $dest")
    }

    companion object {
        private const val TAG = "SteamCloudSaves"

        /** Matches [cloudPath] against [spec]'s root or aliases; returns (priority, relative path), primary = 0. */
        private fun match(cloudPath: String, spec: SaveSpec): Pair<Int, String>? {
            val path = cloudPath.replace('\\', '/')
            val prefixes = listOf(spec.cloud) + spec.cloudAliases
            for ((priority, raw) in prefixes.withIndex()) {
                val prefix = raw.replace('\\', '/')
                if (prefix.isEmpty()) {
                    if (priority > 0) continue
                } else if (!path.startsWith(prefix, ignoreCase = true)) continue
                var rel = path.substring(prefix.length).trimStart('/')
                if (spec.stripFolders > 0) {
                    val parts = rel.split('/').filter { it.isNotEmpty() }
                    if (parts.size <= spec.stripFolders) return null
                    rel = parts.drop(spec.stripFolders).joinToString("/")
                }
                spec.cloudAccountFolder?.let { folder ->
                    val parts = rel.split('/').filter { it.isNotEmpty() }
                    if (parts.isEmpty()) return null
                    rel = folder + "/" + (if (parts.size >= 2) parts.drop(1).joinToString("/") else parts[0])
                }
                if (spec.exclude.any { rel.startsWith(it.replace('\\', '/'), ignoreCase = true) }) return null
                val clean = rel.takeIf { it.isNotEmpty() && ".." !in it.split('/') } ?: return null
                return priority to clean
            }
            return null
        }

        /**
         * The cloud path for a new save at [localPath] in the save folder, for recipes with account folders or
         * platform aliases. Existing cloud files say which alias Steam is using and which account folder was written.
         */
        fun newPath(spec: SaveSpec, localPath: String, steamId64: Long?, listed: List<CloudFile> = emptyList()): String {
            fun account(): String = when (val t = spec.cloudAccount) {
                null -> ""
                "{64BitSteamID}" -> (steamId64 ?: throw IOException("Sign in to Steam to upload new saves")).toString()
                "{Steam3AccountID}" -> (steamId64?.and(0xFFFFFFFFL) ?: throw IOException("Sign in to Steam to upload new saves")).toString()
                else -> t
            }
            var rel = localPath.replace('\\', '/').trimStart('/')
            val parts = rel.split('/').filter { it.isNotEmpty() }
            if (spec.cloudAccountFolder != null) {
                val acc = account()
                val rest = if (parts.firstOrNull().equals(spec.cloudAccountFolder, true)) parts.drop(1) else parts
                rel = (listOf(acc) + rest).joinToString("/")
            }
            if (spec.stripFolders > 0) {
                val acc = account().ifEmpty { throw IOException("The recipe doesn't say which Steam account folder new saves use") }
                rel = (List(spec.stripFolders) { acc } + rel.split('/').filter { it.isNotEmpty() }).joinToString("/")
            }
            val roots = listOf(spec.cloud) + spec.cloudAliases
            val root = roots.firstOrNull { r ->
                val prefix = r.replace('\\', '/')
                listed.any { it.path.replace('\\', '/').startsWith(prefix, ignoreCase = true) }
            } ?: spec.cloud
            return root + rel
        }

        /**
         * Where a cloud file goes, relative to the destination folder: under [spec]'s `cloud` prefix or its
         * `cloudAliases` (null if none matches), or mirrored with its root token as the first folder
         * (`%GameInstall%Saves/a` -> `GameInstall/Saves/a`).
         */
        fun localPath(cloudPath: String, spec: SaveSpec?): String? {
            if (spec != null) return match(cloudPath, spec)?.second
            val path = cloudPath.replace('\\', '/')
            val mirrored = Regex("""^%([A-Za-z]+)%""").replace(path) { it.groupValues[1] + "/" }
            return mirrored.trimStart('/').takeIf { it.isNotEmpty() && ".." !in it.split('/') }
        }
    }
}
