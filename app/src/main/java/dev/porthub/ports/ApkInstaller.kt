package dev.porthub.ports

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Serializable
private data class GhAsset(val name: String, val browser_download_url: String, val size: Long = 0, val digest: String? = null)

@Serializable
private data class GhRelease(val tag_name: String = "", val assets: List<GhAsset> = emptyList())

data class ResolvedApk(
    val url: String, val fileName: String, val version: String,
    /** The file's SHA-256 as GitHub lists it; null when the source doesn't give one. */
    val sha256: String? = null,
)

/** Android's install dialog was declined or never answered. The APK itself is fine. */
class InstallNotConfirmedException(message: String) : IllegalStateException(message)

/** Resolves a port's APK, downloads it, and installs it through PackageInstaller. */
class ApkInstaller(private val context: Context, private val http: OkHttpClient) {

    private val prefs = context.getSharedPreferences("installed", Context.MODE_PRIVATE)

    private fun getJson(url: String, repo: String): String {
        val req = Request.Builder().url(url).header("Accept", "application/vnd.github+json").build()
        return http.newCall(req).execute().use { r ->
            check(r.isSuccessful) { "GitHub returned HTTP ${r.code} for $repo" }
            r.body.string()
        }
    }

    /**
     * "latest" is GitHub's latest full release. "newest" is the most recent release, pre-releases included,
     * that has an asset matching [ApkSource.assetPattern] (for ports that only publish pre-releases).
     */
    private fun fetchRelease(src: ApkSource): GhRelease {
        val repo = requireNotNull(src.repo) { "Recipe has no APK source" }
        if (src.tag == "newest") {
            val rx = Regex(src.assetPattern, RegexOption.IGNORE_CASE)
            val all = PortJson.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(GhRelease.serializer()),
                getJson("https://api.github.com/repos/$repo/releases?per_page=20", repo),
            )
            return all.firstOrNull { rel -> rel.assets.any { rx.containsMatchIn(it.name) || zipFallback(src.assetPattern, it.name) } }
                ?: error("No release of $repo has an asset matching ${src.assetPattern}")
        }
        val api = if (src.tag == "latest") "https://api.github.com/repos/$repo/releases/latest"
        else "https://api.github.com/repos/$repo/releases/tags/${src.tag}"
        return PortJson.decodeFromString(GhRelease.serializer(), getJson(api, repo))
    }

    private fun pick(release: GhRelease, pattern: String, repo: String?, extra: Boolean = false): ResolvedApk {
        val rx = Regex(pattern, RegexOption.IGNORE_CASE)
        val candidates = release.assets.filter { rx.containsMatchIn(it.name) }
            .ifEmpty { release.assets.filter { zipFallback(pattern, it.name) } }
        check(candidates.isNotEmpty()) { "No asset matching $pattern in $repo ${release.tag_name}" }
        val asset = if (extra) candidates.first() else {
            val abis = Build.SUPPORTED_ABIS.toList()
            val index = compatibleAsset(candidates.map { it.name }, abis)
                ?: error("No Android build of $repo matches this device (${abis.joinToString()}).")
            candidates[latestFix(candidates.map { it.name }, index)]
        }
        return ResolvedApk(asset.browser_download_url, asset.name, release.tag_name,
            asset.digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase())
    }

    suspend fun resolve(src: ApkSource): ResolvedApk = withContext(Dispatchers.IO) {
        src.directUrl?.let {
            return@withContext ResolvedApk(it, it.substringAfterLast('/').substringBefore('?'), "")
        }
        pick(fetchRelease(src), src.assetPattern, src.repo)
    }

    /** Non-APK files from the same release that the port needs (see [ApkSource.extraAssets]). */
    suspend fun resolveExtras(src: ApkSource): List<ResolvedApk> = withContext(Dispatchers.IO) {
        if (src.extraAssets.isEmpty()) return@withContext emptyList()
        val release = fetchRelease(src)
        src.extraAssets.map { pick(release, it, src.repo, extra = true) }
    }

    suspend fun download(
        apk: ResolvedApk,
        destDir: File = File(context.cacheDir, "apks"),
        onProgress: (Float?) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = destDir.apply { mkdirs() }
        val out = File(dir, apk.fileName.ifBlank { "port.apk" })
        val tmp = File(dir, out.name + ".part")
        // An APK fetched over plain HTTP could be swapped on the way (public Wi-Fi), and Android would
        // install whatever arrives. The app allows cleartext for Steam's CDN, so check here, and again
        // after redirects, which OkHttp may follow from HTTPS to HTTP.
        check(apk.url.startsWith("https://", ignoreCase = true)) { insecure(apk.url) }
        val meter = dev.porthub.store.SpeedMeter()
        val inParts = try {
            PartDownload(http).fetch(apk.url, tmp) { done, total -> if (meter.shouldEmit()) onProgress(done.toFloat() / total) }
        } catch (e: InsecureDownloadException) {
            error(insecure(e.url))
        }
        if (!inParts) downloadWhole(apk, tmp, onProgress)
        if (apk.sha256 != null && sha256(tmp) != apk.sha256) {
            tmp.delete()
            error("${apk.fileName} doesn't match the file GitHub lists, so it wasn't used. Try again.")
        }
        out.delete()
        check(tmp.renameTo(out)) { "Could not save ${out.name}. Check available storage." }
        onProgress(1f)
        if (out.name.endsWith(".zip", ignoreCase = true)) unzipApk(out) else out
    }

    private fun downloadWhole(apk: ResolvedApk, tmp: File, onProgress: (Float?) -> Unit) {
        http.newCall(Request.Builder().url(apk.url).build()).execute().use { r ->
            check(r.request.url.isHttps) { insecure(r.request.url.toString()) }
            check(r.isSuccessful) { "Download failed: HTTP ${r.code}" }
            val total = r.body.contentLength()
            r.body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(256 * 1024)
                    val meter = dev.porthub.store.SpeedMeter()
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (meter.shouldEmit()) onProgress(if (total > 0) done.toFloat() / total else null)
                    }
                }
            }
        }
    }

    /**
     * Some ports publish their Android build only as a zip with the APK inside (e.g. GR2port). With the default
     * pattern, such a zip counts when its name says Android.
     */
    private fun zipFallback(pattern: String, name: String): Boolean =
        pattern == DEFAULT_APK_PATTERN && name.endsWith(".zip", ignoreCase = true) && "android" in name.lowercase()

    /** Takes the one APK out of a downloaded zip and deletes the zip. */
    private fun unzipApk(zip: File): File {
        val dir = zip.parentFile!!
        java.util.zip.ZipFile(zip).use { zf ->
            val apks = zf.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }.toList()
            val entry = apks.singleOrNull() ?: error(
                if (apks.isEmpty()) "${zip.name} has no APK inside" else "${zip.name} has ${apks.size} APKs inside; install one yourself")
            // Only the file name, so an entry like ../x.apk can't write outside the folder.
            val out = File(dir, entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._ -]"), "").ifBlank { "port.apk" })
            zf.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it, 256 * 1024) } }
            zip.delete()
            return out
        }
    }

    private fun insecure(url: String) =
        "Not downloading: the link isn't secure (plain HTTP): $url. Download the APK yourself from the port's page."

    fun packageNameOf(apk: File): String? =
        context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)?.packageName

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Starts a PackageInstaller session; Android shows its own confirmation dialog. */
    suspend fun install(apk: File): String = withContext(Dispatchers.IO) {
        val archive = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
            ?: error("Not a valid APK: ${apk.name}")
        val minSdk = archive.applicationInfo?.minSdkVersion ?: 1
        check(Build.VERSION.SDK_INT >= minSdk) {
            "This build requires Android API $minSdk or newer. Your device uses API ${Build.VERSION.SDK_INT}."
        }
        val pkg = archive.packageName
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        val result = CompletableDeferred<Pair<Int, String?>>()
        waiting[sessionId] = result
        installer.openSession(sessionId).use { session ->
            try {
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out, 256 * 1024) }
                    session.fsync(out)
                }
            } catch (e: Exception) {
                waiting.remove(sessionId)
                session.abandon()
                val free = context.dataDir.usableSpace / (1024 * 1024)
                // Android refuses installs once free space drops below its low-storage threshold (~1 GB).
                if (free < 1500) error("Not enough free storage to install the port: ${free} MB free. " +
                    "Android needs about 1 GB free to install apps. Free up some space and try again.")
                throw e
            }
            val intent = Intent(context, InstallResultReceiver::class.java).putExtra(EXTRA_SESSION, sessionId)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pi.intentSender)
        }
        // Cancelling Android's install dialog doesn't always send a result back (the Retroid sends none),
        // so stop waiting after a while instead of hanging setup.
        val answer = withTimeoutOrNull(INSTALL_WAIT_MS) { result.await() }
        waiting.remove(sessionId)
        if (answer == null) {
            runCatching { installer.abandonSession(sessionId) }
            throw InstallNotConfirmedException("Android's install dialog wasn't answered within ${INSTALL_WAIT_MS / 60_000} minutes, " +
                "so the install was stopped. Set up again to retry.")
        }
        val (status, message) = answer
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) throw InstallNotConfirmedException("The install wasn't confirmed. Set up again to carry on.")
        if (status != PackageInstaller.STATUS_SUCCESS) error("Install failed: ${message ?: "status $status"}")
        pkg
    }

    fun isInstalled(pkg: String?): Boolean = pkg != null && runCatching {
        context.packageManager.getPackageInfo(pkg, 0); true
    }.getOrDefault(false)

    @Volatile private var installedCache: Set<String> = emptySet()
    @Volatile private var installedCacheAt = 0L

    /**
     * Every installed package, from one query kept for a minute. Asking PackageManager per recipe on the main
     * thread made returning to the library (which rechecks every port) hitch for hundreds of milliseconds.
     */
    fun installedPackagesCached(maxAgeMs: Long = 60_000L): Set<String> {
        if (installedCacheAt != 0L && System.currentTimeMillis() - installedCacheAt in 0 until maxAgeMs) return installedCache
        return refreshInstalledPackagesBlocking()
    }

    fun refreshInstalledPackagesBlocking(): Set<String> {
        val fresh = runCatching { context.packageManager.getInstalledPackages(0).map { it.packageName }.toSet() }.getOrDefault(emptySet())
        installedCache = fresh
        installedCacheAt = System.currentTimeMillis()
        return fresh
    }

    suspend fun refreshInstalledPackages(): Set<String> = withContext(Dispatchers.IO) { refreshInstalledPackagesBlocking() }

    /** True if [pkg] is installed but signed with none of [cert], so an APK signed with [cert] can't update it. */
    fun signedByOtherKey(pkg: String, cert: ByteArray): Boolean {
        val info = runCatching {
            context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        }.getOrNull() ?: return false
        val signers = info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
            ?: return false
        return signers.none { it.toByteArray().contentEquals(cert) }
    }

    /** Opens Android's uninstall dialog for [pkg] and waits until it's gone (or the player says no). */
    suspend fun uninstall(pkg: String): Boolean {
        context.startActivity(
            Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        // The dialog gives no answer back; check until the app is gone, giving up after two minutes.
        repeat(240) {
            delay(500)
            if (!isInstalled(pkg)) return true
        }
        return false
    }

    /** SHA-256 of the certificate [pkg] is signed with; null when it isn't installed. */
    fun signer(pkg: String?): String? = pkg?.let { PortBridge.signers(context, it).firstOrNull() }

    /** When [pkg] was last installed or updated; 0 when it isn't installed. */
    fun updatedAt(pkg: String): Long = runCatching { context.packageManager.getPackageInfo(pkg, 0).lastUpdateTime }.getOrDefault(0)

    fun sha256(file: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { s -> val b = ByteArray(1 shl 18); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun launchIntent(pkg: String): Intent? = context.packageManager.getLaunchIntentForPackage(pkg)

    fun rememberPackage(recipeId: String, pkg: String) = prefs.edit().putString(recipeId, pkg).apply()
    fun knownPackage(recipe: Recipe): String? = recipe.apk.packageName ?: prefs.getString(recipe.id, null)

    companion object {
        const val EXTRA_SESSION = "session"
        private const val INSTALL_WAIT_MS = 3 * 60_000L
        internal val waiting = ConcurrentHashMap<Int, CompletableDeferred<Pair<Int, String?>>>()
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val session = intent.getIntExtra(ApkInstaller.EXTRA_SESSION, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i("InstallResult", "session=$session status=$status msg=$message")
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            else intent.getParcelableExtra(Intent.EXTRA_INTENT)
            confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (confirm != null) context.startActivity(confirm)
            return
        }
        ApkInstaller.waiting[session]?.complete(status to message)
    }
}

/** Prefer the device's primary ABI, then universal builds, then a supported fallback ABI.
 * Untagged releases are common. Leave those to Android's package checks. */
internal fun compatibleAsset(names: List<String>, abis: List<String>): Int? {
    val tags = Regex("""(?<![a-z0-9])(arm64(?:-v8a)?|aarch64|armeabi-v7a|armv7a?|x86[_-]64|x86|universal)(?![a-z0-9])""")
    fun rank(name: String): Int? {
        val found = tags.findAll(name.lowercase()).map { it.value }.toList()
        if (found.isEmpty()) return Int.MAX_VALUE
        return found.mapNotNull {
            val abi = when (it) {
                "arm64", "aarch64" -> "arm64-v8a"
                "armv7", "armv7a" -> "armeabi-v7a"
                "x86-64" -> "x86_64"
                else -> it
            }
            when {
                abi == "universal" -> 1
                abi == abis.firstOrNull() -> 0
                abi in abis -> abis.indexOf(abi) + 1
                else -> null
            }
        }.minOrNull()
    }
    return names.indices.mapNotNull { i -> rank(names[i])?.let { i to it } }.minByOrNull { it.second }?.first
}

/**
 * Some ports add a fixed build to the same release as "port-1.2v2.apk". The highest of those next to [names]'s entry
 * at [index]; that entry itself when there's none.
 */
internal fun latestFix(names: List<String>, index: Int): Int {
    val fix = Regex("""^(.*\d)v(\d+)(\.[a-z]+)$""", RegexOption.IGNORE_CASE)
    fun split(name: String): Pair<String, Int> =
        fix.find(name)?.destructured?.let { (base, n, ext) -> (base + ext).lowercase() to (n.toIntOrNull() ?: 0) } ?: (name.lowercase() to 0)
    val base = split(names[index]).first
    return names.indices.filter { split(names[it]).first == base }.maxBy { split(names[it]).second }
}
