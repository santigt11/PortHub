package dev.porthub.ports

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.DataOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Sign a small runner with an inventory of the player's files. The runner
 * receives read access to this Steam download only while importing it. */
object HadesSetup {
    const val PACKAGE = "dev.porthub.hades"
    // This key only avoids re-reading the source. The runner still checks every file
    // against the signed SHA-256 inventory, including files it already has.
    internal fun inventoryKey(plan: DataPlacer.Plan): String? {
        if (plan.missing.isNotEmpty() || plan.files.isEmpty()) return null
        val metadata = ByteArrayOutputStream()
        DataOutputStream(metadata).use { out ->
            for ((file, name) in plan.files.sortedBy { it.second }) {
                if (!file.isFile) return null
                out.writeUTF(name)
                out.writeLong(file.length())
                out.writeLong(file.lastModified())
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(metadata.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun cache(ctx: Context) = File(ctx.cacheDir, "hades-inventory-v2")

    internal fun canReuse(ctx: Context, plan: DataPlacer.Plan): Boolean {
        val key = inventoryKey(plan) ?: return false
        val cached = cache(ctx)
        return !cached.exists() || File(cached, key).isFile
    }

    internal fun invalidate(ctx: Context) {
        cache(ctx).deleteRecursively()
    }
    private const val VULKAN_1_1 = 0x00401000
    /** AdrenoTools hook libraries PortHub ships; added to the runner APK so it can load a driver the player chose. */
    internal val DRIVER_HOOKS = listOf("libhook_impl.so", "libmain_hook.so")
    /**
     * `porthub.properties` that turns on the bridge's driver/touch support and names the PortHub that built the app.
     * With [bc3] the runner hides BC7 from the engine: Hades was installed with BC3 texture packages and some
     * drivers expose BC7 only through emulation (or not at all), which would make the engine look for missing
     * Packages/720p textures.
     */
    internal fun driverProperties(hostProperties: String, bc3: Boolean = false) =
        "drivers=on\ntouch=on\n" + (if (bc3) "bc3=on\n" else "") + hostProperties
    internal fun incompatibility(sdk: Int, arm64: Boolean, vulkan11: Boolean, pages: Long): String? = when {
        sdk < 31 -> "Hades needs Android 12 or later to restore its Vulkan surface after leaving the game."
        !arm64 -> "Hades needs a 64-bit ARM Android device."
        !vulkan11 -> "Hades needs a Vulkan 1.1 graphics driver. There is no OpenGL fallback."
        pages != 4096L -> "This experimental Hades build supports 4 KB memory pages only. Its audio libraries are not ready for 16 KB devices."
        else -> null
    }

    fun incompatibility(ctx: Context) = incompatibility(
        android.os.Build.VERSION.SDK_INT, "arm64-v8a" in android.os.Build.SUPPORTED_ABIS,
        ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, VULKAN_1_1),
        android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)
    )
    /**
     * The engine reads the game's BC3 textures instead of the 720p ones, which are BC7, when the graphics driver can't
     * read BC7. They're a folder of their own in the Steam download, with the same names.
     */
    fun fitted(recipe: Recipe, bc7: Boolean?): Recipe {
        if (recipe.hadesAudio == null || bc7 != false) return recipe
        fun List<String>.bc3() = map { it.replace("Content/Win/Packages/720p/", "Content/Win/Packages/BC3/") }
        return recipe.copy(
            steam = recipe.steam.copy(files = recipe.steam.files.bc3()),
            data = recipe.data.copy(include = recipe.data.include.bc3(), requiredFiles = recipe.data.requiredFiles.bc3()),
        )
    }

    /** Like [fitted], but refuses to guess BC7 support before downloading Hades' packages. */
    fun fittedChecked(recipe: Recipe, bc7: Boolean?): Recipe {
        if (recipe.hadesAudio == null) return recipe
        checkNotNull(bc7) { "The device's BC7 texture support isn't known yet" }
        return fitted(recipe, bc7)
    }

    private val binaries = setOf("Hades.exe", "EngineWin64sv.dll", "bink2w64.dll")

    fun sourceUri(ctx: Context, root: File): Uri {
        val file = File(root, "x64Vk/Hades.exe")
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".hades.files", file)
        val folder = uri.pathSegments.first()
        check(folder == "game" || folder == "internal")
        return uri.buildUpon().path("/$folder/").build()
    }

    internal fun destination(path: String): String {
        require(path.split('/').none { it == "." || it == ".." || it.isEmpty() || '\\' in it })
        if (path.startsWith("Content/")) return path
        require(path.startsWith("x64Vk/") && path.substringAfter('/') in binaries)
        return path.substringAfter('/')
    }

    internal fun inventory(files: List<Pair<File, String>>, output: DataOutputStream, progress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(COPY_BUFFER_SIZE)
        var done = 0L
        output.writeInt(files.size)
        output.writeLong(files.sumOf { it.first.length() })
        for ((file, relative) in files) {
            output.writeUTF(relative)
            output.writeUTF(destination(relative))
            val length = file.length()
            output.writeLong(length)
            file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    done += n
                }
            }
            output.write(digest.digest())
            progress(done)
        }
    }

    suspend fun build(ctx: Context, recipe: Recipe, root: File, plan: DataPlacer.Plan, builder: EmbedBuilder,
                      icons: GameIcon, progress: (Float?, String) -> Unit) = withContext(Dispatchers.IO) {
        check(recipe.apk.packageName == PACKAGE && recipe.embed?.assetsDir == "install")
        check(plan.missing.isEmpty()) { "Missing ${plan.missing.joinToString()}" }
        val spec = requireNotNull(recipe.hadesAudio)
        if (ctx.packageManager.getLaunchIntentForPackage(PACKAGE) == null) check(ctx.filesDir.usableSpace > plan.totalBytes) {
            "Hades needs room for a private copy of the Steam download"
        }
        copyRunner(ctx, builder.baseApk(recipe))
        val hooks = DRIVER_HOOKS.associate { name ->
            val file = File(ctx.applicationInfo.nativeLibraryDir, name)
            check(file.isFile) { "This PortHub build doesn't include $name (needed to load graphics drivers)" }
            "lib/arm64-v8a/$name" to file
        }
        val properties = driverProperties(
            builder.hostPropertiesText(),
            recipe.data.include.any { it.contains("Content/Win/Packages/BC3/") },
        ).toByteArray(Charsets.UTF_8)
        val index = File.createTempFile("hades", ".bin", ctx.cacheDir)
        val host = File.createTempFile("host", ".txt", ctx.cacheDir)
        val runner = File.createTempFile("runner", ".txt", ctx.cacheDir)
        try {
            // Overlap FMOD network latency with the full Steam file scan.
            val audioTask = async {
                val audio = RemoteLibs(ctx, "fmod", UnityBuilder.FMOD).ensure(spec) { _, _ -> }
                check(audio.map { it.name }.toSet() == setOf("libfmod.so", "libfmodstudio.so"))
                for (library in audio) {
                    val sha = MessageDigest.getInstance("SHA-256").digest(library.readBytes()).joinToString("") { "%02x".format(it) }
                    check(sha == spec.files["fmod/libs/android/arm64/${library.name}"]) { "Invalid ${library.name}" }
                }
                audio
            }
            host.writeText(sourceUri(ctx, root).toString())
            val key = checkNotNull(inventoryKey(plan)) { "Steam files changed. Update from Steam to retry." }
            val cached = File(cache(ctx), key)
            if (cached.isFile) {
                progress(null, "Using verified file list")
                copyFileFast(cached, index)
            } else {
                var lastUpdate = 0L
                DataOutputStream(index.outputStream().buffered()).use { out ->
                    inventory(plan.files, out) { bytes ->
                        ensureActive()
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastUpdate >= 150 || bytes == plan.totalBytes) {
                            lastUpdate = now
                            progress(bytes.toFloat() / plan.totalBytes.coerceAtLeast(1), "Checking game files")
                        }
                    }
                }
                // Publish only a complete inventory. Android can evict it at any time.
                if (cache(ctx).mkdirs() || cache(ctx).isDirectory) {
                    val temp = File(cache(ctx), "pending")
                    try {
                        copyFileFast(index, temp)
                        temp.renameTo(cached)
                    } catch (_: java.io.IOException) {
                        // Cache writes are optional.
                    } finally { temp.delete() }
                }
            }
            if (!audioTask.isCompleted) progress(null, "Preparing Android audio")
            val audio = audioTask.await()
            progress(null, "Getting the game's icon")
            val icon = recipe.steamAppIds.firstOrNull()?.let { runCatching { icons.forSteamApp(it) }.getOrNull() }
            progress(null, "Building the Android app")
            runner.writeText(runnerId(ctx))
            builder.build(
                recipe,
                audio.map { it to it.name } + listOf(index to "files.bin", host to "authority", runner to RUNNER),
                progress = { _, message ->
                    if (message.startsWith("Signing")) progress(null, "Signing the Android app")
                },
                extraAssets = mapOf("assets/porthub.properties" to properties),
                extraFiles = hooks,
                icon = icon,
            )
        } finally {
            index.delete()
            host.delete()
            runner.delete()
        }
    }

    private fun copyRunner(ctx: Context, to: File) =
        ctx.assets.open("hades/runner.apk").use { input -> to.outputStream().use { input.copyTo(it) } }

    private const val RUNNER = "runner"
    /** What Hades' app was built with besides the runner. It checks the game files it already has against files.bin. */
    private val carried = setOf("files.bin", "authority", "libfmod.so", "libfmodstudio.so")

    /** SHA-256 of the runner this PortHub has. */
    private fun runnerId(ctx: Context): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 18)
        ctx.assets.open("hades/runner.apk").use { while (true) { val n = it.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun installedApk(ctx: Context): File? =
        runCatching { File(ctx.packageManager.getApplicationInfo(PACKAGE, 0).sourceDir) }.getOrNull()?.takeIf { it.canRead() }

    /** The runner [apk] was built with; null for apps older than this record. */
    internal fun runnerIn(apk: File): String? = java.util.zip.ZipFile(apk).use { z ->
        z.getEntry("assets/install/$RUNNER")?.let { e -> z.getInputStream(e).use { it.readBytes().decodeToString().trim() } }
    }

    /** Copies what [apk] was built with into [dir], as [EmbedBuilder.build] takes it. */
    internal fun carriedBy(apk: File, dir: File): List<Pair<File, String>> = java.util.zip.ZipFile(apk).use { z ->
        carried.map { name ->
            val entry = checkNotNull(z.getEntry("assets/install/$name")) { "The installed Hades has no $name. Set it up again." }
            val file = File(dir, name)
            z.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
            file to name
        }
    }

    /** The installed Hades has another runner than this PortHub, and is signed with [cert], so it can be updated in place. */
    fun canUpdateRunner(ctx: Context, installer: ApkInstaller, cert: ByteArray?): Boolean = runCatching {
        val apk = installedApk(ctx) ?: return false
        cert != null && !installer.signedByOtherKey(PACKAGE, cert) && runnerIn(apk) != runnerId(ctx)
    }.getOrDefault(false)

    /** The installed Hades with this PortHub's runner. The game files and saves stay in the app, so nothing is downloaded. */
    suspend fun rebuild(ctx: Context, recipe: Recipe, builder: EmbedBuilder, progress: (String) -> Unit): File = withContext(Dispatchers.IO) {
        val apk = checkNotNull(installedApk(ctx)) { "Hades isn't installed" }
        val dir = File(ctx.cacheDir, "hades-update").apply { deleteRecursively(); mkdirs() }
        try {
            progress("Building the Android app")
            val files = carriedBy(apk, dir)
            val runner = File(dir, RUNNER).apply { writeText(runnerId(ctx)) }
            copyRunner(ctx, builder.baseApk(recipe))
            builder.build(recipe, files + (runner to RUNNER), progress = { _, message -> if (message.startsWith("Signing")) progress("Signing the Android app") })
        } finally {
            dir.deleteRecursively()
        }
    }
}
