package dev.porthub.ports

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Builds the app of Keep Driving ([Recipe.keepDriving]) on the device: PortHub's template APK
 * (tools/keepdriving-runner/template) with its Box64 + DXVK runner (libkdprobe.so), the full libvulkan.so shim,
 * vkloader, AdrenoTools hooks, DXVK and the x64 stub, the game's package name, title and icon, and a
 * porthub.properties naming the shared game and saves folders and enabling PortHub's graphics driver bridge.
 * Nothing of the game goes into the app: it runs the files in shared storage. Signed with the same key as Unity
 * and macOS games' apps ([UnityBuilder.sign]).
 */
class KeepDrivingBuilder(
    private val context: Context,
    private val unity: UnityBuilder,
    private val placer: DataPlacer,
    private val icons: GameIcon,
    /** Which PortHub the game's app answers ([PortBridge.hostProperties]). */
    private val hostProperties: () -> String = { "" },
) {
    private val libDir get() = File(context.applicationInfo.nativeLibraryDir)

    fun rootDir(recipe: Recipe) = File(placer.sharedRoot(), requireNotNull(recipe.data.target) { "${recipe.id} has no data.target" })
    fun savesDir(recipe: Recipe) = File(placer.sharedRoot(), requireNotNull(recipe.saves?.target) { "${recipe.id} has no saves.target" })
    /** Written once every file is in place; the executable alone shows up early in a move. */
    private fun placedMarker(recipe: Recipe) = File(rootDir(recipe), ".porthub-placed")
    fun isPlaced(recipe: Recipe): Boolean {
        if (!placedMarker(recipe).isFile) return false
        val required = recipe.data.requiredFiles.ifEmpty { listOf(EXE) }
        return required.all { File(rootDir(recipe), it).isFile }
    }
    fun setPlaced(recipe: Recipe, placed: Boolean) {
        if (placed) placedMarker(recipe).apply { parentFile?.mkdirs() }.writeText("") else placedMarker(recipe).delete()
    }

    suspend fun build(recipe: Recipe, progress: (Float?, String) -> Unit): File = withContext(Dispatchers.IO) {
        requireNotNull(recipe.keepDriving) { "${recipe.id} is not a Keep Driving recipe" }
        val packageName = requireNotNull(recipe.apk.packageName) { "${recipe.id} has no apk.packageName" }
        val root = rootDir(recipe)
        check(isPlaced(recipe)) { "The game files aren't all in ${root.path} yet. Set up again to finish moving them." }
        val runner = File(libDir, RUNNER)
        check(runner.exists()) { "This PortHub build doesn't include the Keep Driving runner (arm64 devices only)" }
        val loader = File(libDir, VKLOADER)
        val vkshim = File(libDir, VKSHIM)
        val hooks = DRIVER_HOOKS.map { File(libDir, it) }
        for (f in listOf(loader, vkshim) + hooks) check(f.exists()) { "${f.name} is missing from this PortHub build" }
        check(runCatching { context.assets.open(TEMPLATE).close() }.isSuccess) {
            "This PortHub build doesn't include the Keep Driving template"
        }
        val saves = savesDir(recipe).apply { mkdirs() }
        progress(null, "Getting the game's icon")
        val icon = recipe.steamAppIds.firstOrNull()?.let { icons.forSteamApp(it) }
        progress(null, "Building the game's app")
        val work = File(context.cacheDir, "keepdrivingbuild").apply { mkdirs() }
        val free = work.usableSpace
        check(free > (128L shl 20)) {
            "Not enough free storage to build ${recipe.name}'s app: needs about 128 MB on Internal storage, and ${free / (1L shl 20)} MB is free."
        }
        val unsigned = File(work, "${recipe.id}-unsigned.apk")
        val signed = File(work, "${recipe.id}.apk")
        try {
            val props = "game=${root.path}\nsaves=${saves.path}\ndrivers=on\ntouch=on\n" + PortBridge.saveProperty(recipe, placer.savesDir(recipe)) + hostProperties()
            val libs = linkedMapOf(
                "libkdprobe.so" to runner,
                "libkdvkloader.so" to loader,
                "libvulkan.so" to vkshim,
            ) + hooks.associate { it.name to it }
            val assets = linkedMapOf(
                "keepdriving/dxvk/dxgi.dll" to "assets/dxvk/dxgi.dll",
                "keepdriving/dxvk/d3d11.dll" to "assets/dxvk/d3d11.dll",
                "keepdriving/dxvk/LICENSE.txt" to "assets/dxvk/LICENSE.txt",
                "keepdriving/stub-x64" to "assets/stub-x64",
                "keepdriving/Box64-LICENSE.txt" to "assets/Box64-LICENSE.txt",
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
        const val EXE = "KeepDriving.exe"
        const val RUNNER = "libporthub_keepdriving.so"
        const val VKLOADER = "libporthub_kdvkloader.so"
        const val VKSHIM = "libporthub_kdvkshim.so"
        /** What AdrenoTools needs beside the runner to load another graphics driver (tools/gpu-probe/build.sh). */
        val DRIVER_HOOKS = listOf("libhook_impl.so", "libmain_hook.so")
        const val TEMPLATE = "keepdriving/keepdriving-template.apk"
        /** The template APK's placeholder package name and title (tools/keepdriving-runner/template). */
        const val TEMPLATE_PACKAGE = "dev.porthub.keepdriving.template"
        const val TEMPLATE_TITLE = "PortHub Keep Driving title placeholder"
    }
}
