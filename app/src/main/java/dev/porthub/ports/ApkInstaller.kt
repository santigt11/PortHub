package dev.porthub.ports

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import dev.porthub.diagnostics.Log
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

/** The number of a PortHub build in a release's tag or an app's version name ("porthub-4", "0.1.8-porthub2"). */
fun forkBuild(name: String?): Int? = name?.let { Regex("""porthub[.-]?(\d+)$""").find(it) }?.groupValues?.get(1)?.toIntOrNull()

/** The same from the version code: our builds count from 1000, so build 18 has 1018. It says so even when PortHub didn't install the app. */
fun forkBuild(versionCode: Long): Int? = if (versionCode in 1001..1999) (versionCode - 1000).toInt() else null

@kotlinx.serialization.Serializable
data class ResolvedApk(
    val url: String, val fileName: String, val version: String,
    /** The file's SHA-256 as GitHub lists it; null when the source doesn't give one. */
    val sha256: String? = null,
)

/** [signers] are the SHA-256s of the certificates it's signed with. */
data class ApkIdentity(val packageName: String, val versionCode: Long, val signers: Set<String>)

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

    /** What an APK file is, before it's installed. Null when Android can't read the file. */
    @Suppress("DEPRECATION")
    fun identityOf(apk: File): ApkIdentity? {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
            ?: return null
        val certs = (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures)
            // Some Android versions leave the newer field empty for a file.
            ?: pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)?.signatures
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return ApkIdentity(info.packageName, code, certs.orEmpty().map { PortBridge.sha256(it.toByteArray()) }.toSet())
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Starts a PackageInstaller session. [onCopy]: how much of the app Android has; [onAsk]: next, Android asks the player. */
    suspend fun install(apk: File, onCopy: (Float) -> Unit = {}, onAsk: () -> Unit = {}): String = withContext(Dispatchers.IO) {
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
        val wait = Waiting(archive.applicationInfo?.let { info ->
            // The label is read from the file, which its app info doesn't point to by itself.
            info.sourceDir = apk.absolutePath; info.publicSourceDir = apk.absolutePath
            runCatching { info.loadLabel(context.packageManager).toString() }.getOrNull()
        } ?: pkg)
        waiting[sessionId] = wait
        var answer: Pair<Int, String?>? = null
        try {
            installer.openSession(sessionId).use { session ->
                try {
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        val size = apk.length().coerceAtLeast(1)
                        var done = 0L
                        apk.inputStream().use { input ->
                            val buffer = ByteArray(1 shl 20)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                done += n
                                if (size > 32L shl 20) onCopy(done.toFloat() / size)
                            }
                        }
                        session.fsync(out)
                    }
                } catch (e: Exception) {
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
                onAsk()
                session.commit(pi.intentSender)
            }
            // Android doesn't always say when its dialog was closed (the Retroid doesn't), or forgets the install. Time only
            // counts while the player is looking at PortHub: they may come back to a finished download hours later.
            var left = INSTALL_WAIT_MS
            // Once it's confirmed, Play Protect may still be asking the player something, or Android be busy.
            var more = CONFIRMED_WAIT_MS
            var gone = 0
            while (answer == null && left > 0 && more > 0 && gone < 3) {
                answer = withTimeoutOrNull(STEP_MS) { wait.result.await() }
                val session = installer.getSessionInfo(sessionId)
                if (session == null) gone++
                if (confirmed(session?.progress)) more -= STEP_MS else if (dev.porthub.PortHubApp.services.actions.foreground.value) left -= STEP_MS
            }
        } finally {
            waiting.remove(sessionId)
            wait.request?.let(dev.porthub.PortHubApp.services.dialogs::close)
            // Its copy of the app takes as much space as the app.
            if (answer?.first != PackageInstaller.STATUS_SUCCESS) runCatching { installer.abandonSession(sessionId) }
        }
        answer ?: throw InstallNotConfirmedException("Android didn't install it: its dialog wasn't answered. Set up again to retry.")
        val (status, message) = answer
        if (blockedByCheck(message)) error("Google Play Protect stopped the install. PortHub can't change that.")
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) throw InstallNotConfirmedException("The install wasn't confirmed. Set up again to carry on.")
        if (status == PackageInstaller.STATUS_FAILURE_STORAGE || message?.contains("INSUFFICIENT_STORAGE") == true)
            error("This device's internal storage is too full to install the app. Apps always go there, even when the game is on an SD card. Free up some space, then continue.")
        if (status != PackageInstaller.STATUS_SUCCESS) error("Install failed: ${message ?: "status $status"}")
        pkg
    }

    /** Installs a PortHub that's gone left half-way. Android keeps their copies, which can be gigabytes. */
    fun clearOldSessions() = runCatching {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.filter { !waiting.containsKey(it.sessionId) && !confirmed(it.progress) }.forEach { runCatching { installer.abandonSession(it.sessionId) } }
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
        // Android 8 has no signing history, only the certificates themselves.
        if (Build.VERSION.SDK_INT < 28) return PortBridge.signers(context, pkg).let { it.isNotEmpty() && PortBridge.sha256(cert) !in it }
        val info = runCatching {
            context.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        }.getOrNull() ?: return false
        val signers = info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
            ?: return false
        return signers.none { it.toByteArray().contentEquals(cert) }
    }

    /** Opens Android's uninstall dialog for [pkg] and waits until it's gone (or the player says no). */
    suspend fun uninstall(pkg: String): Boolean {
        val name = runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)
        val stopped = CompletableDeferred<Unit>()
        val services = dev.porthub.PortHubApp.services
        val request = dev.porthub.SystemDialogs.Request("Uninstall $name", Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")), null, { !isInstalled(pkg) }, { stopped.complete(Unit) })
        services.dialogs.ask(request)
        try {
            // The dialog gives no answer back: check until the app is gone, for ten minutes of the player being here.
            var left = INSTALL_WAIT_MS
            while (left > 0 && !stopped.isCompleted) {
                delay(500)
                if (!isInstalled(pkg)) return true
                if (services.actions.foreground.value) left -= 500
            }
            return false
        } finally {
            services.dialogs.close(request)
        }
    }

    /** SHA-256 of the certificate [pkg] is signed with; null when it isn't installed. */
    fun signer(pkg: String?): String? = pkg?.let { PortBridge.signers(context, it).firstOrNull() }

    /** "32-bit" or "64-bit": what [pkg] runs as here. Null without native libraries, or when it isn't installed. */
    fun runsAs(pkg: String): String? = runCatching { File(context.packageManager.getApplicationInfo(pkg, 0).nativeLibraryDir) }.getOrNull()
        ?.name?.let { mapOf("arm" to "32-bit", "x86" to "32-bit", "arm64" to "64-bit", "x86_64" to "64-bit")[it] }

    private fun app(pkg: String) = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull()

    /** The APK [pkg] was installed from; null when it isn't installed, or came in several. */
    fun apkOf(pkg: String): File? = app(pkg)?.takeIf { it.splitSourceDirs.isNullOrEmpty() }?.sourceDir?.let(::File)?.takeIf { it.canRead() }

    /** Notes that [pkg] now comes from the release [tag], for [forkUpdate]. */
    fun rememberRelease(pkg: String, tag: String) = prefs.edit().putString("release_$pkg", "${updatedAt(pkg)} $tag").apply()

    /**
     * Whether [src] is a PortHub build of a port and there's a newer one than the [pkg] installed. Other authors' ports stay
     * as they are, and so does ours when GitHub can't be reached or it isn't known which build is installed.
     */
    suspend fun forkUpdate(src: ApkSource, pkg: String): Boolean {
        if (src.repo == null || src.tag != "latest" || !pkg.endsWith(".porthub")) return false
        val (time, tag) = prefs.getString("release_$pkg", null)?.split(' ', limit = 2) ?: listOf("", "")
        val name = runCatching { context.packageManager.getPackageInfo(pkg, 0).versionName }.getOrNull()
        val installed = forkBuild(tag.takeIf { time == updatedAt(pkg).toString() }) ?: forkBuild(name)
            ?: runCatching { forkBuild(versionOf(pkg)) }.getOrNull() ?: return false
        val newest = try { forkBuild(resolve(src).version) } catch (e: Exception) {
            if (e !is java.io.IOException && e !is IllegalStateException) throw e
            android.util.Log.w("PortHub", "Couldn't look for a newer $pkg than build $installed: ${e.message}"); null
        }
        return newest != null && newest > installed
    }

    fun versionOf(pkg: String): Long = context.packageManager.getPackageInfo(pkg, 0).let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong() }

    /** Space [pkg]'s app takes, without the data it keeps in its own storage, which only Android can see. */
    fun appBytes(pkg: String): Long = app(pkg)?.let { a ->
        (listOf(a.sourceDir) + a.splitSourceDirs.orEmpty()).sumOf { File(it).length() } + File(a.nativeLibraryDir ?: return@let 0L).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } ?: 0L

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
        private const val INSTALL_WAIT_MS = 10 * 60_000L
        private const val CONFIRMED_WAIT_MS = 20 * 60_000L
        private const val STEP_MS = 5_000L

        /** Play Protect's no arrives with the same status as a cancelled dialog; only the message tells them apart. */
        internal fun blockedByCheck(message: String?): Boolean = message != null && "INSTALL_FAILED_VERIFICATION_FAILURE" in message

        /** A finished copy counts for 0.8 of a session's progress. Android goes past that only after the player's yes. */
        internal fun confirmed(progress: Float?): Boolean = progress != null && progress > 0.85f
        internal val waiting = ConcurrentHashMap<Int, Waiting>()
    }
}

/** An install that waits for Android's answer. */
internal class Waiting(val name: String) {
    val result = CompletableDeferred<Pair<Int, String?>>()
    @Volatile var request: dev.porthub.SystemDialogs.Request? = null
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
            // Nothing waits for it any more, for instance after a restart: that setup asks again itself.
            val wait = ApkInstaller.waiting[session] ?: return
            if (confirm == null) { wait.result.complete(PackageInstaller.STATUS_FAILURE to "Android gave no dialog to confirm it"); return }
            // The same question without Android's own extras, which newer versions check before they open it.
            val plain = Intent(confirm.action).setPackage(confirm.`package` ?: confirm.component?.packageName).putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
            val installer = context.packageManager.packageInstaller
            val request = dev.porthub.SystemDialogs.Request(
                "Install ${wait.name}", confirm, plain.takeIf { it.action != null },
                busy = { wait.result.isCompleted || ApkInstaller.confirmed(installer.getSessionInfo(session)?.progress) },
                stop = { wait.result.complete(PackageInstaller.STATUS_FAILURE_ABORTED to "stopped by the player") },
            )
            // Android can ask a second time for one install.
            wait.request?.let(dev.porthub.PortHubApp.services.dialogs::close)
            wait.request = request
            dev.porthub.PortHubApp.services.dialogs.ask(request)
            return
        }
        ApkInstaller.waiting[session]?.result?.complete(status to message)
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
