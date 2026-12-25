package dev.porthub.ports

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Builds the app of Into the Breach ([Recipe.itb]) on the device: PortHub's template APK (tools/itb-runner/template)
 * with Box64 + SDL2/gl4es/FMOD's arm64 libraries, the x64 libstdc++/libgcc assets and licences, the game's package
 * name, title and icon, and a porthub.properties naming the shared game/saves/log folders and the executable.
 * Nothing of the game goes into the app: it runs the files in shared storage. Signed with [UnityBuilder.sign].
 */
class ItbBuilder(
    private val context: Context,
    private val unity: UnityBuilder,
    private val placer: DataPlacer,
    private val icons: GameIcon,
    /** Which PortHub the game's app answers ([PortBridge.hostProperties]). */
    private val hostProperties: () -> String = { "" },
) {
    private val libDir get() = File(context.applicationInfo.nativeLibraryDir)
    private val fmodFiles = RemoteLibs(context, "fmod", "Downloading the FMOD sound engine")

    fun rootDir(recipe: Recipe) = File(placer.sharedRoot(), requireNotNull(recipe.data.target) { "${recipe.id} has no data.target" })
    fun savesDir(recipe: Recipe) = File(placer.sharedRoot(), requireNotNull(recipe.saves?.target) { "${recipe.id} has no saves.target" })
    /** XDG_DATA_HOME is the parent of the folder the game writes (it appends IntoTheBreach/). */
    fun xdgDir(recipe: Recipe) = savesDir(recipe).parentFile ?: error("${recipe.id} saves target has no parent")
    fun logFile(recipe: Recipe) = File(rootDir(recipe).parentFile, "Logs/game.log")
    /** Written once every file is in place; the executable alone shows up early in a move. */
    private fun placedMarker(recipe: Recipe) = File(rootDir(recipe), ".porthub-placed")
    fun isPlaced(recipe: Recipe): Boolean =
        placedMarker(recipe).isFile && recipe.data.requiredFiles.ifEmpty { listOf(EXE) }.all { File(rootDir(recipe), it).isFile }
    fun setPlaced(recipe: Recipe, placed: Boolean) {
        if (placed) placedMarker(recipe).apply { parentFile?.mkdirs() }.writeText("") else placedMarker(recipe).delete()
    }

    suspend fun build(recipe: Recipe, progress: (Float?, String) -> Unit): File = withContext(Dispatchers.IO) {
        val spec = requireNotNull(recipe.itb) { "${recipe.id} is not an Into the Breach recipe" }
        val packageName = requireNotNull(recipe.apk.packageName) { "${recipe.id} has no apk.packageName" }
        val root = rootDir(recipe)
        check(isPlaced(recipe)) { "The game files aren't all in ${root.path} yet. Set up again to finish moving them." }
        val exe = recipe.data.requiredFiles.ifEmpty { listOf(EXE) }.first()
        val runner = File(libDir, RUNNER)
        val gl4es = File(libDir, GL4ES)
        check(runner.exists()) { "This PortHub build doesn't include the Into the Breach runner (arm64 devices only)" }
        check(gl4es.exists()) { "This PortHub build doesn't include gl4es (libgl4es.so)" }
        check(runCatching { context.assets.open(TEMPLATE).close() }.isSuccess) {
            "This PortHub build doesn't include the Into the Breach template"
        }
        progress(null, "Getting the game's icon")
        val icon = recipe.steamAppIds.firstOrNull()?.let { icons.forSteamApp(it) }
        progress(null, "Building the game's app")
        val fmod = fmodFiles.ensure(spec.fmod, progress).associateBy { it.name }
        val fmodCore = fmod["libfmod.so"] ?: error("FMOD's libfmod.so is missing")
        val fmodStudio = fmod["libfmodstudio.so"] ?: error("FMOD's libfmodstudio.so is missing")
        val saves = savesDir(recipe).apply { mkdirs() }
        val xdg = xdgDir(recipe).apply { mkdirs() }
        val log = logFile(recipe).apply { parentFile?.mkdirs() }
        val work = File(context.cacheDir, "itbbuild").apply { mkdirs() }
        val free = work.usableSpace
        check(free > (128L shl 20)) {
            "Not enough free storage to build ${recipe.name}'s app: needs about 128 MB on Internal storage, and ${free / (1L shl 20)} MB is free."
        }
        val unsigned = File(work, "${recipe.id}-unsigned.apk")
        val signed = File(work, "${recipe.id}.apk")
        try {
            val props = "game=${root.path}\nsaves=${saves.path}\nxdg=${xdg.path}\nlog=${log.path}\nexe=$exe\ntouch=on\n" + PortBridge.saveProperty(recipe, placer.savesDir(recipe)) + hostProperties()
            val libs = linkedMapOf(
                "lib/arm64-v8a/libporthub_itb.so" to runner,
                "lib/arm64-v8a/libgl4es.so" to gl4es,
                "lib/arm64-v8a/libfmod.so" to fmodCore,
                "lib/arm64-v8a/libfmodstudio.so" to fmodStudio,
            )
            val assets = linkedMapOf(
                "itb/x64/libstdc++.so.6" to "assets/x64libs/libstdc++.so.6",
                "itb/x64/libgcc_s.so.1" to "assets/x64libs/libgcc_s.so.1",
                "itb/gl4es-LICENSE.txt" to "assets/licenses/gl4es-LICENSE.txt",
                "itb/Box64-LICENSE.txt" to "assets/licenses/Box64-LICENSE.txt",
                "itb/libstdc++-LICENSE.txt" to "assets/licenses/libstdc++-LICENSE.txt",
            )
            TemplateApk.write(
                context, unity, unsigned, TEMPLATE, TEMPLATE_PACKAGE, TEMPLATE_TITLE,
                packageName, recipe.game ?: recipe.name, icon, props, libs, assets,
            )
            progress(null, "Signing the game's app")
            unity.sign(unsigned, signed)
            signed
        } catch (t: Throwable) {
            signed.delete()
            throw t
        } finally {
            unsigned.delete()
        }
    }

    companion object {
        const val EXE = "Breach"
        const val RUNNER = "libporthub_itb.so"
        const val GL4ES = "libgl4es.so"
        const val TEMPLATE = "itb/itb-template.apk"
        /** The template APK's placeholder package name and title (tools/itb-runner/template). */
        const val TEMPLATE_PACKAGE = "dev.porthub.intothebreach.template"
        const val TEMPLATE_TITLE = "PortHub Into the Breach title placeholder"
    }
}
