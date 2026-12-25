package dev.porthub.ports

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Builds the app of a Godot game ([Recipe.godot]) on the device: PortHub's template APK (tools/godot-runner/template) with Godot's own
 * Android engine, the game's package name, title and icon, and a porthub.properties saying where the game's files are. Nothing of the
 * game goes into the app: Godot opens the game's own pack in shared storage. Signed with the same key as Unity games' apps.
 */
class GodotBuilder(
    private val context: Context,
    private val unity: UnityBuilder,
    private val placer: DataPlacer,
    private val icons: GameIcon,
    /** Which PortHub the game's app answers ([PortBridge.hostProperties]). */
    private val hostProperties: () -> String = { "" },
) {
    private val dotnet = GodotDotnet(context.filesDir)
    private val engines = RemoteLibs(context, "godot", "Downloading Godot's Android player")
    private val addons = RemoteLibs(context, "godot-addons", "Downloading the game's add-ons for Android")

    /** Where the game's files can be: the SD card, when the download was there, or Internal storage. */
    private fun roots(recipe: Recipe) = (placer.cards() + placer.sharedRoot()).map { File(it, requireNotNull(recipe.data.target)) }
    fun savesDir(spec: GodotSpec) = File(placer.sharedRoot(), spec.saves)

    /** Written once every file is in place; the pack alone shows up early in a move. */
    private fun marker(root: File) = File(root, ".porthub-placed")
    private fun pack(recipe: Recipe) = roots(recipe).filter { marker(it).isFile }
        .map { File(it, requireNotNull(recipe.godot).pack) }.filter { it.isFile }.maxByOrNull { marker(it.placedIn(recipe)).lastModified() }
    private fun File.placedIn(recipe: Recipe) = roots(recipe).first { startsWith(it) }

    fun isPlaced(recipe: Recipe) = pack(recipe) != null
    fun setPlaced(recipe: Recipe, placed: Boolean) {
        val roots = roots(recipe)
        if (!placed) roots.forEach { marker(it).delete() }
        // The one just moved. An older one on the other storage is left alone and not used.
        else roots.filter { File(it, requireNotNull(recipe.godot).pack).isFile }.maxByOrNull { it.lastModified() }?.let { marker(it).writeText("") }
    }

    suspend fun build(recipe: Recipe, progress: (Float?, String) -> Unit): File = withContext(Dispatchers.IO) {
        val spec = requireNotNull(recipe.godot)
        val pack = checkNotNull(pack(recipe)) { "The game files aren't all in ${recipe.data.target} yet. Set up again to finish moving them." }
        val found = checkNotNull(GodotPack.read(pack)) { "${pack.name} isn't a Godot game, so PortHub can't run it" }
        check(!found.encrypted) { "This version of ${recipe.game} is encrypted, so PortHub can't run it" }
        // Godot opens packs of any patch release of its own version (4.4.x).
        check(found.version.substringBeforeLast('.') == spec.version.substringBeforeLast('.')) {
            "This version of ${recipe.game} was made with Godot ${found.version}, and PortHub runs it with ${spec.version}. A PortHub update may add it."
        }
        val libs = engines.ensure(spec.engine, progress) + spec.addons.flatMap { addons.ensure(it, progress) }
        val saves = savesDir(spec).apply { mkdirs() }
        // From 4.6 on, Godot only starts with a pack inside the app. There the app gets the few files Godot starts with, and mount.gd opens the pack.
        val (major, minor) = spec.version.split('.').map { it.toInt() }
        val mount = major > 4 || major == 4 && minor >= 6
        val inside = if (!mount) emptyMap() else {
            val override = MOUNT_OVERRIDE + (if (GodotPack.files(pack, setOf(DISCORD)).isEmpty()) "" else DISCORD_OVERRIDE) + loadFirst(spec) + renderer(spec)
            val start = GodotPack.files(pack, STARTS_WITH)
            val classes = start[CLASSES]?.takeIf { GodotPack.files(pack, setOf(SENTRY)).isNotEmpty() }?.let { mapOf(CLASSES to withSentry(it)) }
            start + classes.orEmpty() + ("override.cfg" to override.toByteArray())
        }
        if (mount) check("project.binary" in inside) { "${pack.name} has no project settings, so PortHub can't run it" }
        else File(pack.parentFile, "override.cfg").writeText((if (spec.dotnet == null) OVERRIDE else OVERRIDE.replaceFirst("bptc", "bptc,dotnet")) + loadFirst(spec) + renderer(spec))
        // The game's code, and a note in the pack that tells Godot it's there.
        val code = spec.dotnet?.let { net ->
            val (zip, manifest) = dotnet.build(roots(recipe).first { pack.startsWith(it) }, net, progress)
            GodotPack.add(pack, GodotDotnet.MANIFEST, manifest)
            mapOf("dotnet.zip" to zip, "dotnet.manifest" to manifest)
        }.orEmpty()
        // Classes of add-ons that only have a PC version (tools/godot-runner/classes).
        val native = listOfNotNull(spec.dotnet?.let { File(context.applicationInfo.nativeLibraryDir, "libporthub_classes.so") })
        progress(null, "Getting the game's icon")
        val icon = recipe.steamAppIds.firstOrNull()?.let { icons.forSteamApp(it) }
        progress(null, "Building the game's app")
        val work = File(context.cacheDir, "godotbuild").apply { mkdirs() }
        val unsigned = File(work, "${recipe.id}-unsigned.apk")
        val signed = File(work, "${recipe.id}.apk")
        try {
            val props = "pack=${pack.path}\nsaves=${saves.path}\nsettings=height,fps\n" + (if (mount) "mount=on\n" else "") + spec.dotnet?.let { "dotnet=${it.name}\n" }.orEmpty() + recipe.steamCheck?.let { "steamApp=$it\n" }.orEmpty() + PortBridge.saveProperty(recipe, placer.savesDir(recipe)) + hostProperties()
            RunnerApk("godot/godot-${spec.version}.apk", TEMPLATE_PACKAGE, TEMPLATE_TITLE)
                .build(context, unity, unsigned, spec.packageName, recipe.game ?: recipe.name, icon, props, libs + native, inside + code)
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
        /** What Godot itself keeps next to the saves. */
        val CACHES = listOf("shader_cache", "vulkan", "logs")

        /** The template APK's placeholder package name and title (tools/godot-runner/template). */
        const val TEMPLATE_PACKAGE = "dev.porthub.godot.template"
        const val TEMPLATE_TITLE = "PortHub Godot game title placeholder"

        /**
         * Godot reads this file next to the pack over the game's own settings. The features have it take the textures made for a PC, which
         * it unpacks for graphics chips that can't use them. The two scripts are in the template's assets.
         */
        const val OVERRIDE = "_custom_features=\"s3tc,bptc\"\n\n[autoload]\n\n" +
            "Steam=\"*res://porthub/steam.gd\"\nPortHubMobile=\"*res://porthub/mobile.gd\"\n"

        /**
         * The same inside the app, for a pack that mount.gd opens. Of the ones put in front of the game's autoloads, the last is the first.
         * Godot starts with its own main loop: a game's is in the pack, so mount.gd puts it in. 4 is sideways, either way up: some games ask for upright on phones.
         */
        const val MOUNT_OVERRIDE = "_custom_features=\"s3tc,bptc\"\n\n[application]\n\nrun/main_loop_type.android=\"SceneTree\"\n\n" +
            "[display]\n\nwindow/handheld/orientation.android=4\n\n[autoload]\n\nPortHubMobile=\"*res://porthub/mobile.gd\"\n\n" +
            "[autoload_prepend]\n\nSteam=\"*res://porthub/steam.gd\"\nPortHubMount=\"*res://porthub/mount.gd\"\n"

        /**
         * The add-on that shows a game on Discord. Scripts that name it don't load at all without it, so these games get a stand-in that shows
         * nothing. It goes last, into the [autoload_prepend] part. Only for packs that mount.gd opens so far.
         */
        const val DISCORD = "addons/discord-rpc-gd/bin/discord-rpc-gd.gdextension"
        const val DISCORD_OVERRIDE = "DiscordRPC=\"*res://porthub/discord.gd\"\n"

        /** The add-on for crash reports to a game's makers. Scripts that name its classes don't load without it, so the game gets ones that do nothing. */
        const val SENTRY = "addons/sentry/sentry.gdextension"
        private val SENTRY_CLASSES = listOf("SentrySDK", "SentryOptions", "SentryEvent", "SentryUser", "SentryBreadcrumb", "SentryFeedback")

        /** The game's list of its classes, with those of the template's assets/porthub/sentry added. */
        fun withSentry(list: ByteArray): ByteArray {
            val text = list.decodeToString()
            val end = text.lastIndexOf('}') + 1
            if (end == 0) return list
            val added = SENTRY_CLASSES.filter { "&\"$it\"" !in text }.joinToString("") {
                ", {\n\"base\": &\"RefCounted\",\n\"class\": &\"$it\",\n\"icon\": \"\",\n\"is_abstract\": false,\n\"is_tool\": false,\n" +
                    "\"language\": &\"GDScript\",\n\"path\": \"res://porthub/sentry/$it.gd\"\n}"
            }
            return (text.substring(0, end) + added + text.substring(end)).toByteArray()
        }

        /** Goes last: it starts a part of its own. Read by mobile.gd. */
        fun loadFirst(spec: GodotSpec) = if (spec.loadFirst.isEmpty()) "" else "\n[porthub]\n\nload_first=\"${spec.loadFirst}\"\n"

        /** Goes last too. */
        fun renderer(spec: GodotSpec) = if (!spec.opengl) "" else "\n[rendering]\n\n" +
            listOf("", ".mobile").joinToString("") { "renderer/rendering_method$it=\"gl_compatibility\"\n" }

        private const val CLASSES = ".godot/global_script_class_cache.cfg"

        /** What Godot reads before the first script runs: the game's settings, its classes, and the names behind its uid:// paths. */
        val STARTS_WITH = setOf("project.binary", CLASSES, ".godot/uid_cache.bin")
    }
}
