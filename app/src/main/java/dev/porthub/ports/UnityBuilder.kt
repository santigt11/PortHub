package dev.porthub.ports

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.android.apksig.ApkSigner
import com.android.tools.r8.D8
import com.android.tools.r8.D8Command
import com.android.tools.r8.OutputMode
import dev.porthub.backup.ProcessRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.security.auth.x500.X500Principal
import kotlin.coroutines.coroutineContext

/**
 * Builds the APK of a Unity game ([Recipe.unity]) on the device, the way tools/unity-runner/README.md does it on a PC:
 *  1. lays out the game's data for Unity's Android player and patches it (libunityprep.so: the unity-runner patcher
 *     built for Android). Windows builds of Unity 2022 also get the Linux Mono class libraries ([UnityClassLibs]) and
 *     OpenGL ES 3 versions of their Direct3D 11 shaders (libshaderxlat.so: Unity's HLSLcc built for Android);
 *  2. copies the game's asset bundles to Internal storage/PortHub/<game>/StreamingAssets, where the game reads them
 *     (its saves go next to them, in Saves);
 *  3. puts PortHub's template APK (its own activity, manifest and resources) together with Unity's player and the
 *     game's data, gives it the game's package name and title, and signs it with a key kept on this device.
 */
class UnityBuilder(
    private val context: Context,
    private val playerFiles: UnityPlayerFiles,
    private val classLibs: UnityClassLibs,
    private val placer: DataPlacer,
    private val icons: GameIcon,
    /** The signed-in Steam account's SteamID64, or null (for [Il2cppSpec.steamId]). */
    private val steamId: () -> Long? = { null },
    /** Which PortHub the game's app answers ([PortBridge.hostProperties]). */
    private val hostProperties: () -> String = { "" },
) {
    private val tool get() = File(context.applicationInfo.nativeLibraryDir, "libunityprep.so")
    private val shaderTool get() = File(context.applicationInfo.nativeLibraryDir, "libshaderxlat.so")
    /** PortHub's IL2CPP loader (tools/unity-runner/il2cpp), the game APK's libil2cpp.so for [UnitySpec.il2cpp] games. */
    private val il2cppLoader get() = File(context.applicationInfo.nativeLibraryDir, "libporthub_il2cpp.so")
    /** pmu, built for Android, for [Mono64Spec] games. */
    private val pmuTool get() = File(context.applicationInfo.nativeLibraryDir, "libporthub_pmu.so")
    /** Managed patcher named by [Mono64Spec.managedPatcher] (libporthub_<name>.so in PortHub's jniLibs). */
    private fun managedPatcher(mono: Mono64Spec): File? =
        mono.managedPatcher?.let { File(context.applicationInfo.nativeLibraryDir, "libporthub_$it.so") }
    /** The Mono64 bridge (installed as libil2cpp.so), Mono's 64-bit runtime and PortHub's FMOD player. */
    private val mono64Bridge get() = File(context.applicationInfo.nativeLibraryDir, "libporthub_mono64.so")
    private val mono64Runtime get() = File(context.applicationInfo.nativeLibraryDir, "libmonobdwgc-2.0.so")
    /** The 2017 Mono64 bridge (tools/unity-runner/mono64 built for the 2017 runtime): it reads UA_MONO64_MANAGED and loads FMOD through the shim, which the generic bridge does not. */
    private val mono64Bridge2017 get() = File(context.applicationInfo.nativeLibraryDir, "libporthub_mono64_2017.so")
    /** Unity 6000's Mono 6000 runtime, its Mono64 bridge and the Posix/native helpers it needs (Silksong). */
    private val mono64Bridge6000 get() = File(context.applicationInfo.nativeLibraryDir, "libporthub_mono64_6000.so")
    private val mono64Runtime6000 get() = File(context.applicationInfo.nativeLibraryDir, "libmonobdwgc-6000.so")
    private val mono64PosixHelper get() = File(context.applicationInfo.nativeLibraryDir, "libMonoPosixHelper.so")
    private val mono64Native get() = File(context.applicationInfo.nativeLibraryDir, "libmono-native.so")
    private val fmodShim get() = File(context.applicationInfo.nativeLibraryDir, "libfmodshim.so")
    /** Proxy Vulkan de PortHub, sus hooks de AdrenoTools y el cargador JNI, para [UnitySpec.drivers]. */
    private val vkProxy get() = File(context.applicationInfo.nativeLibraryDir, "libporthub_vkproxy.so")
    private val vkLoader get() = File(context.applicationInfo.nativeLibraryDir, "libporthub_vkloader.so")
    private val vkHookImpl get() = File(context.applicationInfo.nativeLibraryDir, "libhook_impl.so")
    private val vkHookMain get() = File(context.applicationInfo.nativeLibraryDir, "libmain_hook.so")
    /** The runtime for [UnityPlayerSpec.mono64] (tools/unity-runner/mono64): the name each library has in the game's app, and in PortHub. */
    private val mono64Libs get() = mapOf(
        "libil2cpp.so" to "libporthub_mono64.so", "libmonoboehm-2.0.so" to "libporthub_monoboehm.so", "libmono-native.so" to "libporthub_mononative.so",
        "libMonoPosixHelper.so" to "libporthub_monoposix.so",
    ).mapValues { File(context.applicationInfo.nativeLibraryDir, it.value) }
    private val fmod = RemoteLibs(context, "fmod", FMOD)

    /** Where the game reads its bundles: Internal storage/PortHub/<folder>/StreamingAssets. */
    fun streamingDir(folder: String) = File(placer.sharedRoot(), "PortHub/$folder/StreamingAssets")

    /** Shared folders a Unity build writes bundles to: StreamingAssets and pmu android-data's staging folder. */
    fun bundleDirs(folder: String): List<File> {
        val shared = File(placer.sharedRoot(), "PortHub/$folder")
        return listOf(File(shared, "StreamingAssets"), AndroidStage.dir(shared))
    }

    /**
     * Where the game keeps its saves (Application.persistentDataPath): Internal storage/PortHub/<folder>/Saves. Being
     * outside the game app's own folder, saves survive the app being rebuilt, re-signed or uninstalled.
     */
    fun savesDir(folder: String) = File(placer.sharedRoot(), "PortHub/$folder/Saves")

    /** What's kept between builds of [spec]'s game, and can be downloaded again: Unity's player and class libraries. */
    fun kept(spec: UnitySpec): List<File> = listOfNotNull(playerFiles.dir(spec.player), spec.classLibs?.let { classLibs.dir(it) })

    /** Where [UnitySpec.dataZips] games keep their data: Internal storage/PortHub/<folder>/Data/data<n>.zip. */
    fun dataDir(folder: String) = File(placer.sharedRoot(), "PortHub/$folder/Data")

    /** Where [UnitySpec.il2cpp] games keep their code for the IL2CPP loader: Internal storage/PortHub/<folder>/Game. */
    fun il2cppGameDir(folder: String) = File(placer.sharedRoot(), "PortHub/$folder/Game")

    /**
     * [unchanged]: whether a file of the download is the same in the build this game's app was last made from; the copy
     * of one that isn't is replaced even when its size and date look right. [fromSteam]: it isn't GOG's or Epic's copy, which don't need Steam.
     */
    suspend fun build(
        recipe: Recipe, download: File, folder: String, unchanged: (File) -> Boolean = { true }, fromSteam: Boolean = true,
        progress: (Float?, String) -> Unit, buildKey: String = "",
    ): File {
        recipe.unity?.validate()
        return if (recipe.unity?.mono64 != null) buildMono64(recipe, download, folder, unchanged, progress, buildKey)
        else if (recipe.unity?.il2cpp != null) buildIl2cpp(recipe, download, folder, unchanged, fromSteam, progress) else withContext(Dispatchers.IO) {
            val spec = requireNotNull(recipe.unity)
            check(tool.exists()) { "This PortHub build doesn't include the Unity tools (arm64 devices only)" }
            if (spec.gles3.isNotEmpty()) check(shaderTool.exists()) { "This PortHub build doesn't include the shader translator" }
            if (spec.player.mono64) check(mono64Libs.values.all { it.exists() }) { "This PortHub build doesn't include the 64-bit Mono" }
            val player = playerFiles.ensure(spec.player, progress)
            val libs = spec.classLibs?.let { classLibs.ensure(it, progress) }
            val game = findDataDir(download, spec.dataDir) ?: error("${spec.dataDir} not found in the download")
            val work = File(context.cacheDir, "unitybuild/${recipe.id}").apply { deleteRecursively(); mkdirs() }
            // A build that's cancelled or fails (often for want of space) leaves gigabytes in the work folder.
            try {
            val assets = File(work, "assets")
            val streaming = streamingDir(folder)
            val saves = savesDir(folder)

            progress(null, "Preparing the game for Android")
            run(
                "prepare", game.path, player.path, assets.path, *listOfNotNull(libs?.path).toTypedArray(),
                env = if (spec.streamsInShared) mapOf("PREP_STREAMS" to "1") else emptyMap(),
            )
            // Unity 5's player won't start without its settings.xml and splash.png in the APK's assets/bin/Data.
            File(player, "Apk/assets/bin/Data").listFiles()?.filter { it.isFile }?.forEach { f ->
                File(assets, "bin/Data/${f.name}").takeUnless { it.exists() }?.let { copyFileFast(f, it) }
            }
            if (spec.bootConfigRemove.isNotEmpty()) File(assets, "bin/Data/boot.config").takeIf { it.isFile }?.let { f ->
                f.writeText(f.readLines().filterNot { l -> l.substringBefore('=') in spec.bootConfigRemove }.joinToString("\n", postfix = "\n"))
            }
            progress(null, "Patching the game")
            // The player's settings that this game was patched to follow (BridgeProvider.SETTINGS).
            val settings = sortedSetOf<String>()
            val env = buildMap {
                put("PATCH_STREAMING", streaming.path)
                put("PATCH_PERSISTENT", saves.path)
                if (spec.akplayer) put("PATCH_AKPLAYER", assetFile("PortHub.AkPlayer.dll").path)
                if (spec.androidInput || File(game, "Managed/Unity.InputSystem.dll").isFile) put("PATCH_ANDROID_INPUT", assetFile("PortHub.AndroidInput.dll").path)
                if (spec.replace.isNotEmpty()) put("PATCH_REPLACE", spec.replace.joinToString(",") { assetFile(it).path })
                if (spec.dataPathInShared) put("PATCH_DATAPATH", streaming.parentFile!!.path)
                spec.frameRate?.let { put("PATCH_FPS", it.toString()) }
                if (spec.noPadKeyboardKeys) put("PATCH_PADKEYS", "1")
                if (spec.gameArgs.isNotEmpty()) put("PATCH_ARGS", spec.gameArgs)
            }
            run("patch", File(game, "Managed").path, File(assets, "bin/Data/Managed").path, spec.stubLibs.joinToString(","), env = env) { line ->
                if (line.startsWith("  setting: ")) settings += line.substringAfter(": ").trim()
            }
            if (spec.mods.isNotEmpty()) installMods(spec.mods, File(saves, "Mods"))
            if (spec.settings.isNotEmpty()) run("settings", File(assets, "bin/Data/globalgamemanagers").path, *spec.settings.toTypedArray())
            if (spec.gles3.isNotEmpty()) {
                val data = File(assets, "bin/Data")
                convertShaders(gles3Files(data, spec.gles3), File(work, "shaders"), "Converting the game's shaders", progress)
            }
            val engine = spec.player.libs.associate { File(it).name to File(player, it) }.toMutableMap()
            if (spec.player.patchLibunity) {
                val libunity = File(work, "libunity.so")
                run("libunity", engine.getValue("libunity.so").path, libunity.path)
                engine["libunity.so"] = libunity
            }
            if (spec.player.mono64) {
                engine += mono64Libs
                // The player unpacks the Managed folder when this changes; without it, on every start.
                File(assets, "bin/Data/unity_app_guid").writeText(java.util.UUID.randomUUID().toString())
            }

            val fresh = if (spec.streaming) copyStreaming(game, streaming, spec, unchanged, progress) else emptyList()
            if (spec.gles3Bundles) {
                val bundles = fresh.filter(::isBundle)
                if (bundles.isNotEmpty()) convertShaders(bundles, File(work, "shaders"), "Converting the game's bundles", progress)
                settleTimes(bundles)
                markConverted(streaming, game, bundles)
            }

            if (spec.streamsInShared) storeStreams(game, File(assets, "bin/Data"), dataDir(folder), unchanged, progress)

            val zips = if (spec.dataZips) writeDataZips(File(assets, "bin/Data"), dataDir(folder), progress) else emptyList()

            progress(null, "Converting Unity's player code")
            val dex = unityDex(player, spec.player.classes)

            progress(null, "Getting the game's icon")
            val icon = recipe.steamAppIds.firstOrNull()?.let { icons.forSteamApp(it) }

            progress(null, "Building the game's app")
            val unsigned = File(work, "unsigned.apk")
            val data = if (zips.isEmpty()) "" else "data=" + zips.joinToString("|") { it.path } + "\n"
            val pad = if (spec.noPadFallbackKeys) "padFallback=off\n" else ""
            val touchLine = if (recipe.touch) "touch=on\n" else ""
            val envLine = if (spec.env.isNotEmpty()) "env=${spec.env.joinToString(";")}\n" else ""
            assemble(unsigned, recipe, spec, assets, dex, icon, "saves=${saves.path}\nargs=${spec.unityArgs}\nsettings=${settings.joinToString(",")}\n$data$pad$touchLine$envLine${prefsLine(spec)}", engine)
            progress(null, "Signing the game's app")
            val signed = File(context.cacheDir, "unitybuild/${recipe.id}.apk")
            sign(unsigned, signed)
            work.deleteRecursively()
            signed
            } catch (t: Throwable) {
                work.deleteRecursively()
                File(context.cacheDir, "unitybuild/${recipe.id}.apk").delete()
                throw t
            }
        }
    }

    /** Unity 6000 Android players use the Mono 6000 runtime and the IL2CPP player's engine assemblies. */
    private fun isUnity6000(spec: UnitySpec): Boolean =
        spec.player.version.substringBefore('.').toIntOrNull()?.let { it >= 6000 } == true

    /** The Unity Android player's managed engine modules: under mono for 2017, under il2cpp for Unity 6000. */
    private fun engineManagedDir(player: File, spec: UnitySpec): File {
        val dirs = if (isUnity6000(spec)) listOf("Variations/il2cpp/Managed", "Variations/mono/Managed")
        else listOf("Variations/mono/Managed", "Variations/il2cpp/Managed")
        return dirs.map { File(player, it) }.firstOrNull { d ->
            d.listFiles()?.any { it.isFile && it.name.endsWith(".dll") } == true
        } ?: error("Unity's Android engine assemblies are missing")
    }

    /**
     * Unity 6000's IL2CPP player checks for assets/bin/Data/unity_app_guid and a minimal Managed tree before it runs
     * the game; the real game DLLs stay in shared storage, loaded by PortHub's Mono64 bridge. These placeholders are
     * the ones the tested Silksong build uses (never reached as real metadata: libil2cpp.so is PortHub's bridge).
     */
    private fun unity6ManagedShims(): Map<String, ByteArray> {
        val meta = ByteArray(64)
        java.nio.ByteBuffer.wrap(meta).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0xFAB11BAF.toInt()).putInt(31)
        return mapOf(
            "bin/Data/unity_app_guid" to "5a1c3e7f-9b2d-4c6e-8f10-123456789abc".toByteArray(Charsets.US_ASCII),
            "bin/Data/Managed/Metadata/global-metadata.dat" to meta,
            "bin/Data/Managed/Resources/Newtonsoft.Json.dll-resources.dat" to ByteArray(900),
            "bin/Data/Managed/Resources/System.Data.dll-resources.dat" to ByteArray(128),
            "bin/Data/Managed/Resources/System.Drawing.dll-resources.dat" to ByteArray(128),
            "bin/Data/Managed/Resources/mscorlib.dll-resources.dat" to ByteArray(4096),
        )
    }

    /**
     * The build for [Mono64Spec] games (Blasphemous, Silksong): reads the game's Linux build from Steam, converts its
     * shaders/textures/bundles (and FMOD banks when the recipe uses them) on the device with pmu ([pmuTool]), lays
     * the data out for Unity's arm64 Android player, patches its managed assemblies, and builds an APK with Unity's
     * IL2CPP player and PortHub's Mono64 bridge (Mono 2017 or Mono 6000, selected by the player version).
     */
    private suspend fun buildMono64(
        recipe: Recipe, download: File, folder: String, unchanged: (File) -> Boolean, progress: (Float?, String) -> Unit,
        buildKey: String,
    ): File = withContext(Dispatchers.IO) {
        val spec = requireNotNull(recipe.unity)
        val mono = requireNotNull(spec.mono64)
        val unity6 = isUnity6000(spec)
        val bridge = if (unity6) mono64Bridge6000 else mono64Bridge2017
        val runtime = if (unity6) mono64Runtime6000 else mono64Runtime
        val runtimeExtras = if (unity6) listOf(mono64PosixHelper, mono64Native) else emptyList()
        check(tool.exists()) { "This PortHub build doesn't include the Unity tools (arm64 devices only)" }
        check(pmuTool.exists()) { "This PortHub build doesn't include the pmu tool (arm64 devices only)" }
        val patcher = managedPatcher(mono)
        if (patcher != null) check(patcher.exists()) {
            "This PortHub build doesn't include the ${mono.managedPatcher} patch tool (arm64 devices only)"
        }
        val tools = buildList {
            add(bridge); add(runtime); add(tool); add(pmuTool)
            addAll(runtimeExtras)
            if (mono.fmod) add(fmodShim)
            if (patcher != null) add(patcher)
            addAll(vkFiles(spec))
        }
        for (f in tools) check(f.exists()) { "${f.name} is missing from this PortHub build" }
        val rawData = findDataDir(download, spec.dataDir) ?: error("${spec.dataDir} not found in the download")
        val rawBytes = rawData.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val free = context.filesDir.usableSpace
        val sharedFree = runCatching { placer.sharedRoot().usableSpace }.getOrNull()?.takeIf { it > 0 } ?: free
        val needed = maxOf(9L shl 30, rawBytes + (3L shl 30))
        check(free > needed && sharedFree > needed) {
            "Not enough free storage: converting ${recipe.game ?: recipe.name} needs about " +
                "${(needed + (1L shl 30) - 1) / (1L shl 30)} GB free on Internal storage and shared storage, " +
                "and ${free / (1L shl 30)} GB / ${sharedFree / (1L shl 30)} GB is free."
        }
        val player = run {
            val started = PerfLog.start()
            val dir = playerFiles.ensure(spec.player, progress)
            PerfLog.record(context, recipe.id, "unity-player", PerfLog.since(started))
            dir
        }
        // El trabajo vive en filesDir para sobrevivir a un fallo, a que el usuario cancele y a que Android cierre la app:
        // cada fase deja un marcador al terminar y la siguiente intenta continúa desde ahí.
        val work = File(context.filesDir, "unitybuild/${recipe.id}")
        val shared = File(placer.sharedRoot(), "PortHub/$folder")
        val assetRoot = File(context.filesDir, "unity/${mono.assets}")
        copyAssetDir("unity/${mono.assets}", assetRoot)
        val inputs = File(work, ".build-inputs")
        val signature = mono64Inputs(recipe, rawData, buildKey, mono, assetRoot)
        if (!work.isDirectory || !inputs.isFile || inputs.readText() != signature) {
            work.deleteRecursively()
            AndroidStage.cleanup(shared)
            work.mkdirs()
            writeSynced(inputs, signature)
        }
        fun stageDone(name: String) = File(work, ".stage-$name").isFile
        fun markStage(name: String) = writeSynced(File(work, ".stage-$name"), "done")
        val resumed = work.listFiles().orEmpty().any { it.name.startsWith(".stage-") }
        PerfLog.record(context, recipe.id, "lowheat", 0, LowHeat.describe())
        val buildStarted = PerfLog.start()
        try {
            val saves = savesDir(folder)
            val streaming = streamingDir(folder)
            val managedShared = File(shared, "Managed")
            val fmodShared = File(shared, "fmod")
            val fmodBuilding = File(shared, ".fmod-building")
            saves.mkdirs()
            shared.mkdirs()
            if (resumed) progress(null, "Continuing ${recipe.game ?: recipe.name} from where it stopped")

            val convertConfig = File(assetRoot, mono.config)
            check(convertConfig.isFile) { "Missing ${mono.config} in unity/${mono.assets}" }
            val etcDir = File(assetRoot, "etc").takeIf { File(it, "mono/config").isFile }
            val classlibs = assetRoot.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".dll") }.sortedBy { it.name }
            val videoAsset = File(assetRoot, "unity_builtin_extra").takeIf { it.isFile }
            val tpk = assetFile("pmu-tpk")
            val pmuTmp = File(work, "tmp").apply { mkdirs() }

            suspend fun pmu(args: List<String>, label: String, onLine: (String) -> Unit = {}) {
                val r = ProcessRunner.run(
                    LowHeat.prefix() + listOf(pmuTool.path) + args,
                    env = mapOf(
                        "PMU_TPK" to tpk.path, "TMPDIR" to pmuTmp.path, "HOME" to pmuTmp.path,
                        "LD_LIBRARY_PATH" to context.applicationInfo.nativeLibraryDir.orEmpty(),
                    ),
                    idleLimitMs = 300_000, pollMs = 5_000, onLine = onLine,
                )
                check(r.exit == 0) {
                    "$label failed: " + r.output.lines().filter { it.isNotBlank() }.takeLast(4).joinToString(" / ")
                }
            }

            // 1-3. The game's data folder: copy, unpack, convert and lay out with Unity's Android player. Each phase has
            // its own marker; pmu's unpack/convert/android-data also keep their own journals in case one is cut off.
            val data = File(work, "data")
            // A work folder from before direct-to-shared staging already finished pmu android-data internally:
            // keep reading that legacy output so an interrupted build can still finish after updating PortHub.
            val legacyAndroid = File(work, "android")
            val legacy = stageDone("android") &&
                File(legacyAndroid, "$folder/assets/bin/Data/Managed/Assembly-CSharp.dll").isFile
            val directStage = AndroidStage.dir(shared)
            val directAssets = AndroidStage.assets(directStage, folder)
            // Direct-to-shared only pays off where android-data's converted bundles are moved into StreamingAssets.
            // Other Mono64 games (Blasphemous) keep the output in internal storage and only use it to assemble the APK.
            val direct = !legacy && (mono.convertStreaming ||
                stageDone("android") && AndroidStage.isDone(directStage, directAssets))
            val stage = if (direct) directStage else null
            val outAndroid = stage ?: legacyAndroid
            val assetsRoot = File(outAndroid, "$folder/assets")
            val appManaged = File(assetsRoot, "bin/Data/Managed")
            if (!stageDone("android")) {
                if (!stageDone("copied") || !data.isDirectory) {
                    progress(null, "Copying the game's data")
                    data.deleteRecursively()
                    File(work, ".stage-unpacked").delete()
                    File(work, ".stage-converted").delete()
                    val skipTop = mutableSetOf("Plugins", "Mono", "MonoBleedingEdge", "il2cpp_data")
                    if (!mono.convertStreaming) skipTop += "StreamingAssets"
                    val copyStarted = PerfLog.start()
                    // Hardlinks when download and work are on one file system; EXDEV (the usual phone setup) falls
                    // back to a copy, which uses sendfile on Android.
                    val linked = copyTree(rawData, data, skipTop = skipTop, link = true) { done, total ->
                        progress(done.toFloat() / total.coerceAtLeast(1), "Copying the game's data: $done of $total files")
                    }
                    PerfLog.record(context, recipe.id, "copy-raw", PerfLog.since(copyStarted), "bytes=$rawBytes linked=$linked")
                    markStage("copied")
                }
                if (!stageDone("unpacked")) {
                    val packed = File(data, "data.unity3d")
                    if (packed.isFile) {
                        progress(null, "Unpacking the game's data")
                        var lastUnpack = 0L
                        pmu(listOf("unpack", data.path), "Unpacking the game's data") { line ->
                            val now = System.currentTimeMillis()
                            if (now - lastUnpack >= 700) {
                                lastUnpack = now
                                val name = line.removePrefix("unpack: ").substringBefore(" (")
                                if (name.isNotBlank() && !name.contains(" files from ")) progress(null, "Unpacking the game's data: $name")
                            }
                        }
                    } else {
                        progress(null, "Using the game's unpacked data")
                    }
                    packed.delete()
                    markStage("unpacked")
                }
                File(data, "data.unity3d").delete()

                // 2. Shaders and textures, keeping Blasphemous's palette-indexed sprites exact.
                if (!stageDone("converted")) {
                    progress(null, "Converting the game's shaders and textures")
                    var lastConvert = 0L
                    val convertedFiles = Regex("""\((\d+)/(\d+)\)\s*$""")
                    // Convert on the middle performance cores (not the hottest prime core or the little ones), with ASTC's
                    // fastest effort: much less total CPU work than the default medium all-core run, so it finishes sooner
                    // and heats the phone less.
                    val convertThreads = LowHeat.threads()
                    val convertStarted = PerfLog.start()
                    pmu(
                        listOf("convert", data.path, "--config", convertConfig.path, "--set", "textures.threads=$convertThreads"),
                        "Converting the game's data",
                    ) { line ->
                        val now = System.currentTimeMillis()
                        if (now - lastConvert >= 500) {
                            val m = convertedFiles.find(line)
                            val text = when {
                                m != null -> "Converting the game's data: ${m.groupValues[1]} of ${m.groupValues[2]} files"
                                line.contains("shaders given GLES3") || line.contains("== shaders") -> "Converting the game's shaders"
                                line.contains("== textures") -> "Converting the game's textures"
                                line.contains("== exactindex") -> "Converting the game's palette textures"
                                else -> null
                            }
                            if (text != null) { lastConvert = now; progress(null, text) }
                        }
                    }
                    PerfLog.record(context, recipe.id, "pmu-convert", PerfLog.since(convertStarted), "threads=$convertThreads")
                    markStage("converted")
                } else {
                    progress(null, "Using the game's converted data")
                }

                // 3. Unity's Android player with Mono's engine modules, then Android's data layout.
                val pkg = File(work, "pkg")
                File(pkg, "player.json").apply { parentFile?.mkdirs(); writeText("{\"version\":\"${spec.player.version}\"}") }
                val engineManaged = engineManagedDir(player, spec)
                val pkgManaged = File(pkg, "Variations/il2cpp/Managed").apply { mkdirs() }
                engineManaged.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".dll") }.forEach {
                    copyFileFast(it, File(pkgManaged, it.name))
                }
                check(pkgManaged.listFiles().orEmpty().any { it.name.endsWith(".dll") }) { "Unity's Android engine assemblies are missing" }
                val defaultResources = listOf("Data/unity default resources", "Data/Resources/unity default resources")
                    .map { File(player, it) }.firstOrNull { it.isFile } ?: error("Unity's default resources are missing")
                File(pkg, "Data/unity default resources").apply { parentFile?.mkdirs(); copyFileFast(defaultResources, this) }
                for (lib in spec.player.libs) File(player, lib).takeIf { it.isFile }?.let { src ->
                    val dst = File(pkg, lib).apply { parentFile?.mkdirs() }
                    copyFileFast(src, dst)
                }
                val androidArgs = mutableListOf(
                    "android-data", "--src", data.path, "--pkg", pkg.path, "--out", outAndroid.path, "--name", folder,
                    "--mono64", "--pack", "none",
                )
                if (etcDir != null) {
                    androidArgs += "--mono-etc"
                    androidArgs += etcDir.path
                }
                if (mono.noInlineTextures) androidArgs += "--no-inline-textures"
                if (mono.noVerify) androidArgs += "--no-verify"
                if (spec.graphicsApis.isNotEmpty()) {
                    androidArgs += "--graphics-apis"
                    androidArgs += spec.graphicsApis.joinToString(",")
                }
                for (lib in classlibs) { androidArgs += "--managed-file"; androidArgs += lib.path }
                // Direct-to-shared: pmu writes its output in the game's shared folder (staging), then its entries
                // are renamed into StreamingAssets below instead of being written internally and copied out.
                val alreadyStaged = stage != null && AndroidStage.isDone(stage, assetsRoot)
                if (alreadyStaged) {
                    progress(null, "Using the game's Android data")
                } else {
                    progress(null, "Preparing the game's Android data")
                    val preparedFiles = Regex("""^\s*(\d+)/(\d+)\s+""")
                    var lastAndroid = 0L
                    val androidStarted = PerfLog.start()
                    pmu(androidArgs, "Preparing the game's Android data") { line ->
                        val now = System.currentTimeMillis()
                        if (now - lastAndroid >= 250) {
                            val m = preparedFiles.find(line)
                            if (m != null) {
                                lastAndroid = now
                                progress(null, "Preparing the game's Android data: ${m.groupValues[1]} of ${m.groupValues[2]} files")
                            }
                        }
                    }
                    PerfLog.record(context, recipe.id, "pmu-android-data", PerfLog.since(androidStarted), "direct=${if (stage != null) 1 else 0}")
                }
                check(File(appManaged, "Assembly-CSharp.dll").isFile) { "The converted game data has no Assembly-CSharp.dll" }
                markStage("android")
                data.deleteRecursively()
            } else {
                // Se marcó android-data como terminado: libera el data convertido si el proceso murió antes de borrarlo.
                data.deleteRecursively()
                progress(null, "Using the game's Android data")
            }

            // 3b. El shader Hidden/VideoDecodeAndroid que añade pmu es el del runtime de PortMaster (espera YUV
            // empaquetado); el ANGLE real de Android entrega una textura externa RGBA y los vídeos salen verdes.
            // Se sustituye unity_builtin_extra por el mismo fichero con los dos fragment shaders estándar (PortHub).
            if (videoAsset != null && !stageDone("video")) {
                progress(null, "Fixing the game's video shader")
                val builtinExtra = File(assetsRoot, "bin/Data/Resources/unity_builtin_extra")
                check(builtinExtra.isFile) { "The converted game data has no Resources/unity_builtin_extra" }
                copyFileFast(videoAsset, builtinExtra)
                markStage("video")
            }

            // 4. Managed patches: PortHub's Unity shims, then the recipe's managed patcher if it names one. Se trabaja
            // sobre copias para que un fallo del patcher no ensucie el Managed original ni obligue a repetir fases anteriores.
            val shimsOut = File(work, "managed-shims")
            val managedFinal = File(work, "managed")
            if (!stageDone("shims") || !shimsOut.isDirectory) {
                progress(null, "Patching the game")
                shimsOut.deleteRecursively()
                shimsOut.mkdirs()
                val patchEnv = buildMap {
                    put("PATCH_STREAMING", streaming.path)
                    put("PATCH_PERSISTENT", saves.path)
                    // Blasphemous crea carpetas bajo Application.dataPath (DLCManager): en Android ese camino es la APK,
                    // así que se redirige a la carpeta del juego en almacenamiento compartido.
                    if (spec.dataPathInShared) put("PATCH_DATAPATH", streaming.parentFile!!.path)
                    if (spec.androidInput || File(appManaged, "Unity.InputSystem.dll").isFile) put("PATCH_ANDROID_INPUT", assetFile("PortHub.AndroidInput.dll").path)
                        if (spec.replace.isNotEmpty()) put("PATCH_REPLACE", spec.replace.joinToString(",") { assetFile(it).path })
                    spec.frameRate?.let { put("PATCH_FPS", it.toString()) }
                    if (spec.resolutions.isNotEmpty()) put("PATCH_RESOLUTIONS", spec.resolutions.joinToString(","))
                    if (spec.noPadKeyboardKeys) put("PATCH_PADKEYS", "1")
                    if (spec.skipBlockingGc) put("PATCH_GC_SKIP", "1")
                    if (spec.gameArgs.isNotEmpty()) put("PATCH_ARGS", spec.gameArgs)
                }
                val patchStarted = PerfLog.start()
                run("patch", appManaged.path, shimsOut.path, spec.stubLibs.joinToString(","), env = patchEnv)
                PerfLog.record(context, recipe.id, "patch-shims", PerfLog.since(patchStarted))
                markStage("shims")
            }
            if (!stageDone("managed") || !File(managedFinal, "Assembly-CSharp.dll").isFile) {
                if (patcher != null) progress(null, "Patching the game") else progress(null, "Preparing the game's assemblies")
                val prep = File(work, "managed-prep")
                prep.deleteRecursively()
                try {
                    copyTree(appManaged, prep)
                    copyTree(shimsOut, prep)
                    if (patcher != null) {
                        val result = ProcessRunner.run(
                            LowHeat.prefix() + listOf(patcher.path, prep.path),
                            env = mapOf(
                                // Existing patcher's variable; keep it while generic patchers use PORTHUB_MANAGED_REFS.
                                "BLASPHEMOUS_MANAGED_REFS" to prep.path,
                                "PORTHUB_MANAGED_REFS" to prep.path,
                            ),
                            idleLimitMs = 180_000, pollMs = 5_000,
                        )
                        check(result.exit == 0) {
                            "The ${mono.managedPatcher} managed patch failed: " +
                                result.output.lines().filter { it.isNotBlank() }.takeLast(4).joinToString(" / ")
                        }
                    }
                    managedFinal.deleteRecursively()
                    check(prep.renameTo(managedFinal)) { "Couldn't save the patched game assemblies" }
                    markStage("managed")
                } catch (t: Throwable) {
                    prep.deleteRecursively()
                    throw t
                }
            } else {
                progress(null, "Using the patched game")
            }

            // 5. Shared storage: StreamingAssets, patched Managed assemblies and the converted FMOD banks.
            progress(null, "Copying the game's files")
            val streamStarted = PerfLog.start()
            if (mono.convertStreaming) {
                if (stage != null) {
                    val moved = AndroidStage.moveInto(assetsRoot, streaming, signature) { done, total ->
                        progress(done.toFloat() / total.coerceAtLeast(1), "Moving the game's bundles: ${done / (1024 * 1024)} of ${total / (1024 * 1024)} MB")
                    }
                    PerfLog.record(context, recipe.id, "copy-streaming", PerfLog.since(streamStarted), "mode=android-move entries=$moved")
                } else {
                    copyAndroidStreaming(assetsRoot, streaming, signature, progress)
                    PerfLog.record(context, recipe.id, "copy-streaming", PerfLog.since(streamStarted), "mode=android")
                }
            } else {
                copyStreaming(rawData, streaming, spec, unchanged, progress)
                if (File(rawData, "StreamingAssets/DLC").isDirectory) File(streaming, "DLC").mkdirs()
                PerfLog.record(context, recipe.id, "copy-streaming", PerfLog.since(streamStarted), "mode=streaming")
            }
            if (!stageDone("managed-shared") || !File(managedShared, "Assembly-CSharp.dll").isFile) {
                managedShared.deleteRecursively()
                val managedStarted = PerfLog.start()
                copyTree(managedFinal, managedShared) { done, total ->
                    progress(done.toFloat() / total.coerceAtLeast(1), "Copying the game's assemblies: $done of $total files")
                }
                PerfLog.record(context, recipe.id, "copy-managed", PerfLog.since(managedStarted))
                markStage("managed-shared")
            }
            if (mono.fmod) {
                if (!stageDone("fmod") || !fmodShared.isDirectory || fmodShared.listFiles().isNullOrEmpty()) {
                    progress(null, "Converting the game's FMOD banks")
                    fmodBuilding.deleteRecursively()
                    val fmodLib = File(rawData, "Plugins/x86_64/libfmod.so")
                    check(fmodLib.isFile) { "The game's FMOD library isn't in the download (${fmodLib.name})" }
                    var lastBank = 0L
                    val bankName = Regex("""^([^:]{1,60}):""")
                    pmu(listOf("fmod", File(rawData, "StreamingAssets").path, fmodBuilding.path, "--fmod-lib", fmodLib.path), "Converting the game's FMOD banks") { line ->
                        val now = System.currentTimeMillis()
                        if (now - lastBank >= 500) {
                            val m = bankName.find(line)
                            if (m != null) { lastBank = now; progress(null, "Converting the game's FMOD banks: ${m.groupValues[1]}") }
                        }
                    }
                    fmodShared.deleteRecursively()
                    if (!fmodBuilding.renameTo(fmodShared)) {
                        copyTree(fmodBuilding, fmodShared)
                        fmodBuilding.deleteRecursively()
                    }
                    markStage("fmod")
                } else {
                    fmodBuilding.deleteRecursively()
                }
            } else {
                fmodBuilding.deleteRecursively()
            }

            // 6. Build and sign the game's APK.
            val unsigned = File(work, "unsigned.apk")
            if (!stageDone("assembled") || !unsigned.isFile) {
                if (stageDone("assembled")) File(work, ".stage-assembled").delete()
                progress(null, "Converting Unity's player code")
                val dex = unityDex(player, spec.player.classes)
                progress(null, "Getting the game's icon")
                val icon = recipe.steamAppIds.firstOrNull()?.let { icons.forSteamApp(it) }
                progress(null, "Building the game's app")
                val engine = mutableMapOf<String, File>()
                for (lib in spec.player.libs) engine[File(lib).name] = File(player, lib)
                engine["libil2cpp.so"] = bridge
                engine["libmonobdwgc-2.0.so"] = runtime
                for (f in runtimeExtras) engine[f.name] = f
                if (mono.fmod) engine["libfmodshim.so"] = fmodShim
                if (spec.drivers) {
                    engine["libvulkan.so"] = vkProxy
                    engine["libhook_impl.so"] = vkHookImpl
                    engine["libmain_hook.so"] = vkHookMain
                    engine["libporthub_vkloader.so"] = vkLoader
                }
                val env = buildList {
                    add("UA_UNITY_VERSION=${spec.player.version}")
                    add("UA_MONO64_MANAGED=${managedShared.path}")
                    if (mono.fmod) add("UA_FMOD_DATA=${fmodShared.path}")
                    addAll(spec.env)
                }.joinToString(";")
                val props = "saves=${saves.path}\n" +
                    (if (spec.drivers) "drivers=on\n" else "") +
                    (if (recipe.touch) "touch=on\n" else "") +
                    (if (spec.unityArgs.isNotEmpty()) "args=${spec.unityArgs}\n" else "") +
                    (if (spec.noPadFallbackKeys) "padFallback=off\n" else "") +
                    "env=$env\n" +
                    prefsLine(spec)
                unsigned.delete()
                val assembleStarted = PerfLog.start()
                assemble(
                    unsigned, recipe, spec, assetsRoot, dex, icon, props, engine,
                    dirs = listOf("bin"),
                    skipManaged = unity6,
                    extraAssets = if (unity6) unity6ManagedShims() else emptyMap(),
                )
                PerfLog.record(context, recipe.id, "assemble", PerfLog.since(assembleStarted), "bytes=${unsigned.length()}")
                markStage("assembled")
            } else {
                progress(null, "Using the built game's app")
            }
            progress(null, "Signing the game's app")
            val signed = File(context.cacheDir, "unitybuild/${recipe.id}.apk")
            val signStarted = PerfLog.start()
            sign(unsigned, signed)
            PerfLog.record(context, recipe.id, "sign", PerfLog.since(signStarted), "bytes=${signed.length()}")
            PerfLog.record(context, recipe.id, "build-mono64", PerfLog.since(buildStarted), "result=ok")
            work.deleteRecursively()
            AndroidStage.cleanup(shared)
            signed
        } catch (t: Throwable) {
            PerfLog.record(context, recipe.id, "build-mono64", PerfLog.since(buildStarted), "result=failed")
            // El trabajo se conserva para continuar desde la última fase terminada; solo se borra la APK a medias.
            File(context.cacheDir, "unitybuild/${recipe.id}.apk").delete()
            throw t
        }
    }

    /**
     * The build for [UnitySpec.il2cpp] games (Windows IL2CPP builds), run through PortHub's IL2CPP loader:
     *  1. lays out the game's data for Unity's arm64 IL2CPP player (patcher prepare-il2cpp), applies [UnitySpec.settings]
     *     and adds OpenGL ES 3 programs to its Direct3D 11 shaders ([UnitySpec.gles3]);
     *  2. copies the game's code (GameAssembly.dll, il2cpp_data) and the loader's stub-x64 to
     *     Internal storage/PortHub/<game>/Game, and its StreamingAssets (FMOD banks) to StreamingAssets;
     *  3. moves the data into uncompressed zips in Data, which the loader mounts (only boot.config and the metadata stay
     *     in the APK), and writes the loader's il2cpp.properties;
     *  4. builds the APK: PortHub's template, the IL2CPP player's classes and engine, the loader as libil2cpp.so and,
     *     for FMOD games, FMOD's libraries; signed like the other game apps.
     */
    private suspend fun buildIl2cpp(recipe: Recipe, download: File, folder: String, unchanged: (File) -> Boolean, fromSteam: Boolean, progress: (Float?, String) -> Unit): File =
        withContext(Dispatchers.IO) {
            val spec = requireNotNull(recipe.unity)
            val il = requireNotNull(spec.il2cpp)
            check(tool.exists()) { "This PortHub build doesn't include the Unity tools (arm64 devices only)" }
            check(il2cppLoader.exists()) { "This PortHub build doesn't include the IL2CPP loader" }
            if (spec.gles3.isNotEmpty()) check(shaderTool.exists()) { "This PortHub build doesn't include the shader translator" }
            val player = playerFiles.ensure(spec.player, progress)
            val fmodLibs = il.fmod?.let { fmod.ensure(it, progress) }.orEmpty()
            val game = findDataDir(download, spec.dataDir) ?: error("${spec.dataDir} not found in the download")
            val work = File(context.cacheDir, "unitybuild/${recipe.id}").apply { deleteRecursively(); mkdirs() }
            try {
                val assets = File(work, "assets")
                val data = File(assets, "bin/Data")
                val gameDir = il2cppGameDir(folder)
                val streaming = streamingDir(folder)
                val saves = savesDir(folder)

                progress(null, "Preparing the game for Android")
                run("prepare-il2cpp", game.path, player.path, assets.path)
                if (spec.settings.isNotEmpty()) run("settings", File(data, "globalgamemanagers").path, *spec.settings.toTypedArray())
                // "aa/..." patterns name Addressables bundles, which go to the APK's assets/aa
                val (inAa, inData) = spec.gles3.partition { it.startsWith("aa/") }
                if (spec.gles3.isNotEmpty()) convertShaders(gles3Files(data, inData) + gles3Files(assets, inAa), File(work, "shaders"), "Converting the game's shaders", progress)

                progress(null, "Copying the game's code")
                val assembly = File(game.parentFile, "GameAssembly.dll")
                check(assembly.isFile) { "GameAssembly.dll not found next to ${spec.dataDir}: not an IL2CPP build" }
                copyIfChanged(assembly, File(gameDir, "GameAssembly.dll"), unchanged)
                val il2cppData = File(game, "il2cpp_data")
                il2cppData.walkTopDown().filter { it.isFile }.forEach { copyIfChanged(it, File(gameDir, "${spec.dataDir}/il2cpp_data/" + it.relativeTo(il2cppData).invariantSeparatorsPath), unchanged) }
                val stub = File(gameDir, "stub-x64")
                context.assets.open("unity/il2cpp/stub-x64").use { i -> copyInputStreamToFile(i, stub) }
                if (spec.streaming) copyStreaming(game, streaming, spec, unchanged, progress)

                val zips = if (il.dataZips) writeDataZips(data, dataDir(folder), progress) { it == "boot.config" || it.startsWith("Managed/") } else emptyList()
                saves.mkdirs()
                File(gameDir, "il2cpp.properties").writeText(buildString {
                    append("data=${spec.dataDir}\n")
                    append("pad=${il.pad}\n")
                    append("banks=${streaming.path}\n")
                    if (zips.isNotEmpty()) append("zips=${zips.joinToString("|") { it.path }}\n")
                    append("persistent=${saves.path}\n")
                    // IL2CPP: algunos juegos guardan en Application.dataPath/save (SIGNALIS); se redirige a la carpeta compartida.
                    if (spec.dataPathInShared) append("dataPath=${streaming.parentFile!!.path}\n")
                    if (il.steamId && fromSteam) steamId()?.let { append("steamid=$it\n") }
                    il.computeBuffers?.let { append("computeBuffers=$it\n") }
                    il.patch?.let { append("patch=$it\n") }
                })

                progress(null, "Converting Unity's player code")
                val dex = unityDex(player, spec.player.classes)
                progress(null, "Getting the game's icon")
                val icon = recipe.steamAppIds.firstOrNull()?.let { icons.forSteamApp(it) }
                progress(null, "Building the game's app")
                val engine = spec.player.libs.associate { File(it).name to File(player, it) }.toMutableMap()
                engine["libil2cpp.so"] = il2cppLoader
                for (f in fmodLibs) engine[f.name] = f
                val env = if (spec.env.isNotEmpty()) "env=${spec.env.joinToString(";")}\n" else ""
                val props = "saves=${saves.path}\nargs=${spec.unityArgs}\nil2cppRoot=${gameDir.path}\n$env" +
                    "settings=fps\n" +
                    (if (fmodLibs.isNotEmpty()) "fmod=on\n" else "") + (if (il.hatDpad) "hatDpad=on\n" else "") +
                    (if (recipe.touch) "touch=on\n" else "") +
                    (if (spec.noPadFallbackKeys) "padFallback=off\n" else "") + prefsLine(spec) +
                    recipe.steamCheck?.takeIf { fromSteam }?.let { "steamApp=$it\n" }.orEmpty()
                val unsigned = File(work, "unsigned.apk")
                assemble(unsigned, recipe, spec, assets, dex, icon, props, engine)
                progress(null, "Signing the game's app")
                val signed = File(context.cacheDir, "unitybuild/${recipe.id}.apk")
                sign(unsigned, signed)
                work.deleteRecursively()
                signed
            } catch (t: Throwable) {
                work.deleteRecursively()
                File(context.cacheDir, "unitybuild/${recipe.id}.apk").delete()
                throw t
            }
        }

    /** Copies [from] to [to] unless [to] already has the same size and is newer (the game folder survives rebuilds). */
    private fun copyIfChanged(from: File, to: File, unchanged: (File) -> Boolean) {
        if (unchanged(from) && to.exists() && to.length() == from.length() && to.lastModified() >= from.lastModified()) return
        to.parentFile?.mkdirs()
        copyFileFast(from, to)
    }

    /**
     * The files [patterns] name under [data]: paths relative to it, where "*" stands for any run of characters other
     * than "/" (Ori and the Blind Forest has 300 levels, each with its own shaders: "level*", "sharedassets*.assets").
     */
    private fun gles3Files(data: File, patterns: List<String>): List<File> = patterns.flatMap { p ->
        if ('*' !in p) listOf(File(data, p)).filter { it.isFile }
        else {
            val re = Regex(p.split('*').joinToString("[^/]*") { Regex.escape(it) })
            data.walkTopDown().filter { it.isFile && re.matches(it.relativeTo(data).invariantSeparatorsPath) }
                .sortedBy { it.relativeTo(data).invariantSeparatorsPath }.toList()
        }
    }.distinct()

    /** The shallowest folder named [name] inside the download. */
    private fun findDataDir(root: File, name: String): File? = dev.porthub.builds.BuildInspector.findDir(root, name)

    private suspend fun run(vararg args: String, env: Map<String, String> = emptyMap(), onLine: (String) -> Unit = {}) {
        val r = ProcessRunner.run(LowHeat.prefix() + listOf(tool.path) + args, env = env, idleLimitMs = 180_000, pollMs = 5_000, onLine = onLine)
        check(r.exit == 0) { "Unity tools failed (${args[0]}): " + r.output.lines().filter { it.isNotBlank() }.takeLast(4).joinToString(" / ") }
    }

    /**
     * Adds OpenGL ES 3 programs to the Direct3D 11-only shaders of [files] (serialized files or asset bundles, rewritten
     * in place) with the patcher's gles3 command, as scripts/unity_gles3.py does it on a PC. One call for all of them,
     * so programs shared between files are translated once; its "file i of n" and "translated d of t" lines give the
     * progress.
     */
    private suspend fun convertShaders(files: List<File>, work: File, label: String, progress: (Float?, String) -> Unit) {
        if (files.isEmpty()) return
        work.deleteRecursively()
        val fileLine = Regex("""^file (\d+) of (\d+)""")
        val step = Regex("""translated (\d+) of (\d+)""")
        var index = 0
        var count = files.size
        progress(0f, label)
        run(
            "gles3", shaderTool.path, work.path, *files.map { it.path }.toTypedArray(),
            env = mapOf("GLES3_JOBS" to LowHeat.threads().toString()),
        ) { line ->
            fileLine.find(line)?.let { m ->
                index = m.groupValues[1].toInt() - 1; count = m.groupValues[2].toInt()
                progress(index.toFloat() / count, "$label (${index + 1} of $count)")
            }
            step.find(line)?.let { m ->
                val (done, total) = m.destructured
                val part = done.toFloat() / total.toFloat()
                progress((index + part) / count, "$label (${index + 1} of $count): $done of $total")
            }
        }
        work.deleteRecursively()
    }

    /**
     * [UnitySpec.streamsInShared]: the patcher's streams command copies the game's .resS and .resource files from the
     * download to [dest] (over 1.9 GB in parts) and points the serialized files in [data] at them. A rebuild keeps the
     * parts that are already there.
     */
    private suspend fun storeStreams(game: File, data: File, dest: File, unchanged: (File) -> Boolean, progress: (Float?, String) -> Unit) {
        fun isStream(n: String) = ".resS" in n || ".resource" in n
        val total = game.listFiles()?.filter { it.isFile && isStream(it.name) }?.sumOf { it.length() } ?: 0
        dest.mkdirs()
        // The tool keeps parts by size and date. Parts are named <file> and <file>.1, .2…
        game.listFiles()?.filter { it.isFile && isStream(it.name) && !unchanged(it) }?.forEach { changed ->
            dest.listFiles()?.filter { it.name == changed.name || it.name.startsWith(changed.name + ".") }?.forEach { it.delete() }
        }
        val there = dest.listFiles()?.filter { isStream(it.name) }?.sumOf { it.length() } ?: 0
        val free = dest.usableSpace
        check(free + there > total + (64L shl 20)) {
            "Not enough space in Internal storage for the game's data: it needs ${total / (1L shl 30) + 1} GB, " +
                "and ${free / (1L shl 30)} GB is free"
        }
        progress(null, "Storing the game's data: ${total / (1L shl 20)} MB")
        val step = Regex("""^stored at (\d+) of (\d+) MB""")
        run("streams", data.path, dest.path, dest.path, game.path) { line ->
            step.find(line)?.let { m ->
                val (done, all) = m.destructured
                progress(done.toFloat() / all.toFloat().coerceAtLeast(1f), "Storing the game's data: $done of $all MB")
            }
        }
    }

    private fun isBundle(f: File): Boolean = f.inputStream().use { i ->
        val b = ByteArray(8)
        i.read(b) == 8 && String(b, Charsets.ISO_8859_1) == "UnityFS\u0000"
    }

    /**
     * The bundles in shared storage converted so far, as "path<TAB>size<TAB>modified" of the game's own copy, so a
     * rebuild neither copies nor converts them again. The first line names the converter; a newer one ([CONVERTER])
     * converts everything again.
     */
    private fun convertedFile(dest: File) = File(dest, ".porthub-converted")

    private fun readConverted(dest: File): Map<String, String> {
        val lines = convertedFile(dest).takeIf { it.isFile }?.readLines() ?: return emptyMap()
        if (lines.firstOrNull() != CONVERTER) return emptyMap()
        return lines.drop(1).mapNotNull { l -> l.split('\t').takeIf { it.size == 3 }?.let { it[0] to "${it[1]}\t${it[2]}" } }.toMap()
    }

    /**
     * Gives converted bundles a time of their own. The converter replaces each file by renaming, and on some devices (AYN
     * Thor, Android 13) shared storage then shows the replaced file's time as soon as the new one is read. The engine takes that for a file
     * changed while open and refuses the bundle until the game's next start.
     */
    private fun settleTimes(files: List<File>) {
        val now = System.currentTimeMillis()
        for (f in files) f.setLastModified(now)
    }

    private fun stamp(f: File) = "${f.length()}\t${f.lastModified()}"

    private fun markConverted(dest: File, game: File, converted: List<File>) {
        val src = File(game, "StreamingAssets")
        val map = readConverted(dest).toMutableMap()
        for (f in converted) {
            val rel = f.relativeTo(dest).path
            map[rel] = stamp(File(src, rel))
        }
        convertedFile(dest).writeText((listOf(CONVERTER) + map.map { (k, v) -> "$k\t$v" }).joinToString("\n", postfix = "\n"))
    }

    /**
     * Copies PortHub's mods for the game ([UnitySpec.mods], folders in assets/unity/mods) to [dest], the Mods folder
     * the game's own mod loader reads, replacing older copies. One the player switched off stays off, and keeps its options.
     */
    private fun installMods(mods: List<String>, dest: File) {
        for (mod in mods) {
            val out = ModFolder(dest).folder(mod)
            out.listFiles()?.filter { it.name !in ModFolder.SETTINGS_FILES }?.forEach { it.deleteRecursively() }
            out.mkdirs()
            for (name in context.assets.list("unity/mods/$mod").orEmpty())
                context.assets.open("unity/mods/$mod/$name").takeUnless { name in ModFolder.SETTINGS_FILES && File(out, name).exists() }?.use { i -> copyInputStreamToFile(i, File(out, name)) }
        }
    }

    /**
     * Firma los datos que determinan una conversión de [Mono64Spec]: si cambia la receta, la configuración de pmu,
     * el juego descargado o alguno de los binarios que convierten, el trabajo guardado deja de valer.
     * Se guarda como texto legible en [File] `.build-inputs` para poder inspeccionarlo y reanudar tras actualizar PortHub.
     */
    private fun mono64Inputs(recipe: Recipe, rawData: File, buildKey: String, mono: Mono64Spec, assetRoot: File): String {
        val spec = requireNotNull(recipe.unity)
        fun bytesDigest(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun streamDigest(input: java.io.InputStream): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(256 shl 10)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        fun fileDigest(file: File): String = runCatching { file.inputStream().use(::streamDigest) }.getOrDefault("")
        fun treeDigest(root: File): String {
            val lines = root.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(root).invariantSeparatorsPath }
                .joinToString("\n") { "${it.relativeTo(root).invariantSeparatorsPath}\t${fileDigest(it)}" }
            return bytesDigest(lines.toByteArray())
        }
        val archive = File(rawData, "data.unity3d").takeIf { it.isFile }
        // Presentation/catalog fields don't affect conversion: editing a note must not repeat hours of work.
        val buildRecipe = recipe.copy(
            catalogId = null, name = if (recipe.game == null) recipe.name else "", aliases = emptyList(), cover = null,
            notes = "", portSteps = emptyList(), primary = null, experimental = false, verified = false,
            verifiedStores = emptyList(), unavailable = null, noSource = false, gameIncluded = false, needsComputer = false,
        )
        val recipeDigest = runCatching { bytesDigest(PortJson.encodeToString(Recipe.serializer(), buildRecipe).toByteArray()) }.getOrDefault("")
        val unity6 = isUnity6000(spec)
        val bridge = if (unity6) mono64Bridge6000 else mono64Bridge2017
        val runtime = if (unity6) mono64Runtime6000 else mono64Runtime
        val patcher = managedPatcher(mono)
        return listOfNotNull(
            "mono64-v7",
            "recipe=${recipe.id}",
            "recipeJson=$recipeDigest",
            "assetsTree=${treeDigest(assetRoot)}",
            "build=$buildKey",
            "raw=${rawData.absolutePath}",
            "archive=${archive?.let { "${it.length()}:${it.lastModified()}" }.orEmpty()}",
            "assets=${mono.assets}",
            "pmu=${pmuTool.length()}",
            "managedPatcher=${mono.managedPatcher}:${patcher?.length() ?: 0}",
            "fmod=${mono.fmod}:${if (mono.fmod) fmodShim.length() else 0}",
            "convertStreaming=${mono.convertStreaming}",
            "inlineTextures=${!mono.noInlineTextures}",
            "verify=${!mono.noVerify}",
            "tool=${tool.length()}",
            "mono64=${bridge.length()}",
            "runtime=${runtime.length()}",
            if (unity6) "runtimeExtras=${mono64PosixHelper.length()}:${mono64Native.length()}" else null,
            "graphics=${spec.graphicsApis.joinToString(",")}",
            "drivers=${spec.drivers}",
            "unityArgs=${spec.unityArgs}",
            "frameRate=${spec.frameRate}",
            "resolutions=${spec.resolutions.joinToString(",")}",
            if (spec.drivers) "vkproxy=${fileDigest(vkProxy)}" else null,
            if (spec.drivers) "vkloader=${fileDigest(vkLoader)}" else null,
            if (spec.drivers) "vkhooks=${fileDigest(vkHookImpl)}:${fileDigest(vkHookMain)}" else null,
            if (spec.drivers) "vkbuild=adrenotools-8fae8ce254dfc1344527e05301e43f37dea2df80/ndk-r27c" else null,
        ).joinToString("\n", postfix = "\n")
    }

    /** Ficheros del proxy Vulkan que necesita el APK cuando la receta declara [UnitySpec.drivers]. */
    private fun vkFiles(spec: UnitySpec): List<File> =
        if (spec.drivers) listOf(vkProxy, vkLoader, vkHookImpl, vkHookMain) else emptyList()

    /** Escribe [text] en [file] de forma atómica y sincronizada, para que una muerte a medias no deje un marcador falso. */
    private fun writeSynced(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { it.write(text.toByteArray()); it.fd.sync() }
        java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    /** Recursively copies an asset folder (or single asset) to [dest]. */
    private fun copyAssetDir(assetPath: String, dest: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            context.assets.open(assetPath).use { i -> copyInputStreamToFile(i, dest) }
            return
        }
        dest.mkdirs()
        for (name in children) copyAssetDir("$assetPath/$name", File(dest, name))
    }

    /** Copies [src]'s files to [dest], skipping top-level folders in [skipTop]. Reports files done / total. */
    private fun copyTree(
        src: File, dest: File, skipTop: Set<String> = emptySet(), link: Boolean = false,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        val files = src.walkTopDown().onEnter { it == src || it.name !in skipTop }.filter { it.isFile }.toList()
        var lastProgress = 0L
        var linked = 0
        files.forEachIndexed { i, f ->
            val dst = File(dest, f.relativeTo(src).invariantSeparatorsPath)
            dst.parentFile?.mkdirs()
            if (link && linkFileFast(f, dst)) linked++ else copyFileFast(f, dst)
            val now = System.currentTimeMillis()
            if (i == files.lastIndex || now - lastProgress >= 150) {
                lastProgress = now
                onProgress(i + 1, files.size)
            }
        }
        return linked
    }

    /** One of PortHub's own unity-runner add-ons (akplayer, androidinput), shipped in PortHub's assets. */
    private fun assetFile(name: String): File {
        val f = File(context.filesDir, "unity/$name")
        f.parentFile?.mkdirs()
        context.assets.open("unity/$name").use { i -> copyInputStreamToFile(i, f) }
        return f
    }

    /**
     * Copies the game's bundles (and [UnitySpec.streamingExtras]) to shared storage; unchanged files are skipped.
     * Returns the files copied. With [UnitySpec.gles3Bundles], a bundle counts as unchanged only once converted.
     */
    private suspend fun copyStreaming(game: File, dest: File, spec: UnitySpec, unchanged: (File) -> Boolean, progress: (Float?, String) -> Unit): List<File> {
        val src = File(game, "StreamingAssets")
        val skip = spec.streamingSkip.map { File(src, it) }
        val files = if (src.isDirectory) src.walkTopDown().onEnter { d -> skip.none { it == d } }.filter { it.isFile }.toList() else emptyList()
        val extras = spec.streamingExtras.map { (from, to) ->
            val f = File(game.parentFile, from).takeIf { it.isFile } ?: File(game, from)
            check(f.isFile) { "$from not found in the download" }
            f to File(dest, to)
        }
        val all = files.map { it to File(dest, it.relativeTo(src).path) } + extras
        val total = all.sumOf { it.first.length() }.coerceAtLeast(1)
        var done = 0L
        val converted = if (spec.gles3Bundles) readConverted(dest) else emptyMap()
        val copied = mutableListOf<File>()
        var lastProgress = 0L
        for ((from, to) in all) {
            coroutineContext.ensureActive()
            val rel = to.relativeTo(dest).path
            val same = unchanged(from) && if (spec.gles3Bundles && from.startsWith(src) && isBundle(from)) to.exists() && converted[rel] == stamp(from)
                else to.exists() && to.length() == from.length() && to.lastModified() >= from.lastModified()
            if (!same) {
                to.parentFile?.mkdirs()
                copyFileFast(from, to)
                copied += to
            }
            done += from.length()
            val now = System.currentTimeMillis()
            if (done >= total || now - lastProgress >= 150) {
                lastProgress = now
                progress(done.toFloat() / total, "Copying the game's bundles: ${done / (1024 * 1024)} of ${total / (1024 * 1024)} MB")
            }
        }
        return copied
    }

    /**
     * Copies the converted assets pmu android-data wrote (Addressables `aa/...`, its catalog and metadata; everything
     * under [assets] except `bin`) to shared storage, so the game reads Android-target bundles from its StreamingAssets
     * folder. A marker remembers which conversion made the shared copy; while it matches and files have the same size
     * the copy is skipped (the converted bundles are 5+ GB for Silksong).
     */
    private suspend fun copyAndroidStreaming(assets: File, dest: File, signature: String, progress: (Float?, String) -> Unit) {
        val files = assets.listFiles().orEmpty().filter { it.name != "bin" }.flatMap { it.walkTopDown().filter { f -> f.isFile }.toList() }
            .sortedBy { it.relativeTo(assets).invariantSeparatorsPath }
        dest.mkdirs()
        val marker = File(dest, ".porthub-android")
        val same = marker.takeIf { it.isFile }?.readText() == signature
        val total = files.sumOf { it.length() }.coerceAtLeast(1L)
        var done = 0L
        var copiedAny = false
        var lastProgress = 0L
        for (f in files) {
            coroutineContext.ensureActive()
            val rel = f.relativeTo(assets).invariantSeparatorsPath
            val to = File(dest, rel)
            if (!(same && to.exists() && to.length() == f.length())) {
                to.parentFile?.mkdirs()
                copyFileFast(f, to)
                copiedAny = true
            }
            done += f.length()
            val now = System.currentTimeMillis()
            if ((!same || copiedAny) && (done >= total || now - lastProgress >= 150)) {
                lastProgress = now
                progress(done.toFloat() / total, "Copying the game's bundles: ${done / (1024 * 1024)} of ${total / (1024 * 1024)} MB")
            }
        }
        if (!same || marker.readText() != signature) marker.writeText(signature)
    }

    /**
     * Unity's player classes as dex, converted once per Unity version with d8 and kept next to the player. Desugaring
     * stays on: Unity 2022's classes are Java 11, whose inner classes call each other's private members directly
     * (nestmates), which Android rejects (IllegalAccessError) unless d8 rewrites those calls.
     */
    private fun unityDex(player: File, classes: String): File {
        File(player, "classes-unity.dex").delete()   // converted without desugaring by older PortHub builds
        val dex = File(player, if (classes.contains("/il2cpp/")) "classes-unity-il2cpp.dex" else "classes-unity-2.dex")
        if (dex.exists()) return dex
        val out = File(player, "d8").apply { deleteRecursively(); mkdirs() }
        D8.run(
            D8Command.builder()
                .addProgramFiles(File(player, classes).toPath())
                .setMinApiLevel(26)
                .setOutput(out.toPath(), OutputMode.DexIndexed)
                .build(),
        )
        check(File(out, "classes.dex").renameTo(dex)) { "d8 produced no dex" }
        out.deleteRecursively()
        return dex
    }

    /**
     * Writes the game's APK: the template's files (manifest and resource table renamed for this game), Unity's
     * player code as classes2.dex, the engine libraries and the game's data. Data and the resource table are
     * stored uncompressed and 4-byte aligned, as the player maps them straight from the APK.
     */
    private suspend fun assemble(
        out: File, recipe: Recipe, spec: UnitySpec, assets: File, dex: File, icon: ByteArray?, properties: String, libs: Map<String, File>,
        dirs: List<String> = listOf("bin", "aa"), skipManaged: Boolean = false, extraAssets: Map<String, ByteArray> = emptyMap(),
    ) {
        roomToBuild(assets.walkTopDown().filter { it.isFile }.sumOf { it.length() }, out.parentFile!!.usableSpace)?.let { throw java.io.IOException(it) }
        val counter = CountingStream(BufferedOutputStream(out.outputStream(), 1 shl 16))
        ZipOutputStream(counter).use { zip ->
            fun put(name: String, bytes: ByteArray, store: Boolean) {
                val e = ZipEntry(name)
                if (store) storedEntry(e, bytes.size.toLong(), CRC32().apply { update(bytes) }.value, counter.count, name)
                zip.putNextEntry(e); zip.write(bytes); zip.closeEntry()
            }
            fun putFile(name: String, f: File, store: Boolean) {
                val e = ZipEntry(name)
                if (store) storedEntry(e, f.length(), crc(f), counter.count, name)
                zip.putNextEntry(e)
                f.inputStream().use { it.copyTo(zip, bufferSizeFor(f.length())) }
                zip.closeEntry()
            }
            context.assets.open("unity/unity-template.apk").use { raw ->
                ZipInputStream(raw).use { tpl ->
                    while (true) {
                        val e = tpl.nextEntry ?: break
                        if (e.isDirectory || e.name.startsWith("META-INF/")) continue
                        val bytes = tpl.readBytes()
                        when (e.name) {
                            "AndroidManifest.xml" -> put(e.name, ResStrings.setVersionCode(ResStrings.rewrite(bytes) { s ->
                                when {
                                    s == TEMPLATE_PACKAGE -> spec.packageName
                                    s.startsWith("$TEMPLATE_PACKAGE.") -> spec.packageName + s.removePrefix(TEMPLATE_PACKAGE)
                                    else -> s
                                }
                            }, buildVersionCode()), store = false)
                            "resources.arsc" -> put(e.name, ResStrings.renameTablePackage(
                                ResStrings.rewrite(bytes) { s -> if (s == TEMPLATE_TITLE) recipe.game ?: recipe.name else s },
                                spec.packageName,
                            ), store = true)
                            // The template's only PNG is its launcher icon (Gradle shortens resource paths, so
                            // match by type rather than name).
                            else -> if (icon != null && e.name.startsWith("res/") && e.name.endsWith(".png")) {
                                put(e.name, icon, store = e.method == ZipEntry.STORED)
                            } else put(e.name, bytes, store = e.method == ZipEntry.STORED)
                        }
                    }
                }
            }
            // Read by the template's GameActivity (where the saves folder is).
            put("assets/porthub.properties", (properties.trimEnd('\n') + "\n" + PortBridge.saveProperty(recipe, placer.savesDir(recipe)) + hostProperties() +
                (if (recipe.touch) "touch=on\n" else "")).toByteArray(Charsets.UTF_8), store = false)
            if (recipe.touch) put("lib/${spec.player.abi}/$TOUCH_LIB", context.assets.open("unity/pad/${spec.player.abi}/$TOUCH_LIB").use { it.readBytes() }, store = false)
            // Large binaries (dex/native libs): fastest deflate saves build CPU and heat on the phone.
            zip.setLevel(Deflater.BEST_SPEED)
            putFile("classes2.dex", dex, store = false)
            for ((name, f) in libs) {
                val bytes = f.readBytes()
                NativeLibs.check(name, bytes, spec.player.abi)
                put("lib/${spec.player.abi}/$name", bytes, store = false)
            }
            // assets/bin: the engine's data; assets/aa: Addressables bundles (IL2CPP games), read in place, so stored.
            // Mono64 games pass dirs=listOf("bin"): their converted StreamingAssets live in shared storage.
            for (dir in dirs) for (f in File(assets, dir).walkTopDown().filter { it.isFile }) {
                coroutineContext.ensureActive()
                val rel = f.relativeTo(File(assets, dir)).invariantSeparatorsPath
                if (skipManaged && dir == "bin" && rel.startsWith("Data/Managed/")) continue
                val name = "assets/$dir/$rel"
                val e = ZipEntry(name)
                storedEntry(e, f.length(), crc(f), counter.count, name)
                zip.putNextEntry(e)
                f.inputStream().use { it.copyTo(zip, bufferSizeFor(f.length())) }
                zip.closeEntry()
            }
            for ((rel, bytes) in extraAssets) {
                val name = "assets/$rel"
                val e = ZipEntry(name)
                storedEntry(e, bytes.size.toLong(), CRC32().apply { update(bytes) }.value, counter.count, name)
                zip.putNextEntry(e)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        assets.deleteRecursively()
    }

    /** Makes [e] a stored entry whose data starts on a 4-byte boundary (padding goes in the extra field). */
    internal fun storedEntry(e: ZipEntry, size: Long, crc: Long, offset: Long, name: String) {
        e.method = ZipEntry.STORED
        e.size = size
        e.compressedSize = size
        e.crc = crc
        val headerEnd = offset + 30 + name.toByteArray(Charsets.UTF_8).size
        val pad = ((4 - headerEnd % 4) % 4).toInt()
        if (pad > 0) e.extra = ByteArray(pad)
    }

    /**
     * Moves the game's data (all of [data] but the player's own settings.xml and splash.png, which stay for the APK)
     * into uncompressed zips in [dest], entries under assets/bin/Data/ and each zip under 2 GB, as Unity 5's player
     * mounts them. Each file is deleted once zipped, so the work folder shrinks as the zips grow. Returns the zips in
     * order (the player takes its data path from the last).
     */
    private suspend fun writeDataZips(
        data: File, dest: File, progress: (Float?, String) -> Unit,
        stays: (String) -> Boolean = { it == "settings.xml" || it == "splash.png" },
    ): List<File> {
        val files = data.walkTopDown().filter { it.isFile && !stays(it.relativeTo(data).invariantSeparatorsPath) }
            .sortedBy { it.relativeTo(data).invariantSeparatorsPath }.toList()
        val total = files.sumOf { it.length() }
        dest.mkdirs()
        dest.listFiles()?.filter { it.name.startsWith("data") && (it.name.endsWith(".zip") || it.name.endsWith(".part")) }?.forEach { it.delete() }
        val free = dest.usableSpace
        check(free > total + (64L shl 20)) {
            "Not enough space in Internal storage for the game's data: it needs ${total / (1L shl 30) + 1} GB, " +
                "and ${free / (1L shl 30)} GB is free"
        }
        val parts = mutableListOf(mutableListOf<File>())
        var size = 0L
        for (f in files) {
            if (size > 0 && size + f.length() + 512 > ZIP_LIMIT) { parts += mutableListOf<File>(); size = 0 }
            parts.last() += f; size += f.length() + 512
        }
        var done = 0L
        return parts.mapIndexed { i, part ->
            val out = File(dest, "data${i + 1}.zip")
            val tmp = File(dest, "data${i + 1}.part")
            val counter = CountingStream(BufferedOutputStream(tmp.outputStream(), 1 shl 16))
            ZipOutputStream(counter).use { zip ->
                for (f in part) {
                    coroutineContext.ensureActive()
                    val name = "assets/bin/Data/" + f.relativeTo(data).invariantSeparatorsPath
                    val e = ZipEntry(name)
                    storedEntry(e, f.length(), crc(f), counter.count, name)
                    zip.putNextEntry(e)
                    f.inputStream().use { it.copyTo(zip, bufferSizeFor(f.length())) }
                    zip.closeEntry()
                    done += f.length()
                    f.delete()
                    progress(done.toFloat() / total, "Storing the game's data: ${done / (1L shl 20)} of ${total / (1L shl 20)} MB")
                }
            }
            check(tmp.renameTo(out)) { "Couldn't write $out" }
            out
        }
    }

    private fun crc(f: File): Long {
        val c = CRC32()
        val b = ByteArray(bufferSizeFor(f.length()))
        f.inputStream().use { s -> while (true) { val n = s.read(b); if (n < 0) break; c.update(b, 0, n) } }
        return c.value
    }

    /** The certificate game apps are signed with, or null before the first build made the key. */
    fun signingCertificate(): ByteArray? =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getCertificate(KEY_ALIAS)?.encoded

    /** A file from PortHub's assets/ports, for [ApkPatch.dex]. */
    internal fun portAsset(name: String): ByteArray = context.assets.open("ports/$name").use { it.readBytes() }

    /** Signs with PortHub's game-signing key, created in Android's keystore on first use (it never leaves the device). */
    internal fun sign(unsigned: File, signed: File) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KEY_ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                        .setKeySize(2048)
                        .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                        .setCertificateSubject(X500Principal("CN=PortHub game build"))
                        .setCertificateNotAfter(java.util.Date(System.currentTimeMillis() + 100L * 365 * 24 * 3600 * 1000))
                        .build(),
                )
            }.generateKeyPair()
        }
        val key = ks.getKey(KEY_ALIAS, null) as PrivateKey
        val cert = ks.getCertificate(KEY_ALIAS) as X509Certificate
        // El APK firmado se escribe en cache/unitybuild; al reanudar una build de Mono64 ese directorio puede no existir.
        signed.parentFile?.mkdirs()
        signed.delete()
        ApkSigner.Builder(listOf(ApkSigner.SignerConfig.Builder("porthub", key, listOf(cert)).build()))
            .setInputApk(unsigned)
            .setOutputApk(signed)
            .setMinSdkVersion(26)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(false)
            .build()
            .sign()
    }

    /** Writes [apk], an app PortHub made, to [out] with [code] as its version, signed again: Android won't replace an app with an older version. */
    suspend fun withVersion(apk: File, out: File, code: Int, progress: (Float?) -> Unit) = withContext(Dispatchers.IO) {
        val unsigned = File(out.path + ".unsigned")
        try {
            val counter = CountingStream(BufferedOutputStream(unsigned.outputStream(), 1 shl 16))
            java.util.zip.ZipFile(apk).use { src ->
                val total = apk.length().coerceAtLeast(1)
                var last = 0
                ZipOutputStream(counter).use { zip ->
                    for (e in src.entries()) {
                        coroutineContext.ensureActive()
                        if (e.isDirectory || e.name.startsWith("META-INF/")) continue
                        val copy = ZipEntry(e.name)
                        if (e.name == "AndroidManifest.xml") {
                            val bytes = ResStrings.setVersionCode(src.getInputStream(e).use { it.readBytes() }, code)
                            zip.putNextEntry(copy); zip.write(bytes)
                        } else {
                            if (e.method == ZipEntry.STORED) storedEntry(copy, e.size, e.crc, counter.count, e.name)
                            zip.putNextEntry(copy)
                            src.getInputStream(e).use { it.copyTo(zip, 1 shl 16) }
                        }
                        zip.closeEntry()
                        val now = (counter.count * 100 / total).toInt()
                        if (now != last) { last = now; progress((counter.count.toFloat() / total).coerceAtMost(1f)) }
                    }
                }
            }
            progress(null)
            sign(unsigned, out)
        } finally {
            unsigned.delete()
        }
    }

    internal class CountingStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
    }

    companion object {
        const val FMOD = "Downloading the FMOD sound engine"
        /** Largest data zip: tested with Unity 5.3's player up to 2.1 GB, and well clear of the zip format's 4 GB. */
        private const val ZIP_LIMIT = 2_000_000_000L
        /** Names the bundle converter in .porthub-converted; raise it when the conversion changes, so bundles are converted again. */
        private const val CONVERTER = "gles3 1"
        private const val KEY_ALIAS = "porthub-game-signing"
        /** Gives a game the touch controls as a controller (tools/bridge/pad). */
        private const val TOUCH_LIB = "libporthub_pad.so"

        /** The template APK's placeholder package name and title (tools/unity-runner/template). */
        const val TEMPLATE_PACKAGE = "dev.porthub.unity.template"
        const val TEMPLATE_TITLE = "PortHub game title placeholder"

        /** Minutes since 1970: each build of a game app gets a higher versionCode than the last. */
        /** Why an app with [bytes] of game data can't be put together with [free] bytes left; null when it can. */
        internal fun roomToBuild(bytes: Long, free: Long): String? {
            val need = bytes + dev.porthub.work.Space.MARGIN
            return if (free >= need) null else "It needs ${dev.porthub.work.Space.size(need)} of internal storage, and " +
                "${dev.porthub.work.Space.size(free)} is free. Free up some space and continue. What's downloaded is kept."
        }

        private fun buildVersionCode(): Int = (System.currentTimeMillis() / 60_000).toInt()
    }

/** GameActivity's "prefs=KEY=value;..." line: PlayerPrefs defaults seeded on the game's first start. */
private fun prefsLine(spec: UnitySpec): String =
    if (spec.playerPrefs.isEmpty()) "" else "prefs=" + spec.playerPrefs.entries.joinToString(";") { "${it.key}=${it.value}" } + "\n"

}
