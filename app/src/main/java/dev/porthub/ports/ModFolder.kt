package dev.porthub.ports

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipInputStream

/**
 * Where a port's mod loader looks: [dir] is its Mods folder, relative to shared storage. [installer]: the game has no
 * loader, and PortHub puts the mods into its files ("mistria": [MistriaMods]). [kind]: "tmodloader" when mods are single files
 * ([TmodFolder]) rather than folders.
 */
@Serializable
data class ModsSpec(val dir: String, val installer: String? = null, val kind: String? = null)

/** One value of a mod's config file. [path]: the keys that lead to it. [value]: as text. */
data class ModOption(val path: List<String>, val value: String, val kind: Kind) {
    enum class Kind { SWITCH, WHOLE, NUMBER, TEXT }

    val name: String get() = path.joinToString(" › ") { it.replace('_', ' ').replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ") }

    /** [text] as this option's JSON, or null when it doesn't fit. */
    fun parse(text: String): JsonPrimitive? = when (kind) {
        Kind.SWITCH -> text.toBooleanStrictOrNull()?.let(::JsonPrimitive)
        Kind.WHOLE -> text.trim().toLongOrNull()?.let(::JsonPrimitive)
        Kind.NUMBER -> text.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.let(::JsonPrimitive)
        Kind.TEXT -> JsonPrimitive(text)
    }
}

/**
 * [id]: the mod's folder, relative to the Mods folder. [options]: what its config file holds; empty before its first run.
 * [uid]: what the mod calls itself, and [needs] the mods it doesn't work without, as their manifests say.
 * [problem]: why it may not load, or null.
 */
data class Mod(
    val id: String, val name: String, val version: String, val author: String, val on: Boolean, val options: List<ModOption>,
    val uid: String = "", val needs: List<String> = emptyList(), val problem: String? = null,
)

/**
 * The mods in [dir], the folder a game's own mod loader reads. A mod that's switched off waits in the folder next to it
 * ("Mods (off)"), where no loader looks; nothing is deleted. Options are the mod's own config.json, so they last for as
 * long as the mod does, and the game sees them the next time it starts.
 */
open class ModFolder(protected val dir: File) {
    /** What [add] takes, for the button. */
    open val adds: String get() = "ZIP"

    private val off = File(dir.parentFile, "${dir.name} (off)")

    open fun exists(): Boolean = dir.isDirectory || off.isDirectory

    open fun list(): List<Mod> = check((find(dir).map { read(dir, it, true) } + find(off).map { read(off, it, false) })
        .distinctBy { it.id }.sortedWith(compareBy({ it.name.lowercase() }, { it.id })))

    /** Whether [allOff] left mods to turn back on. */
    open fun canTurnBackOn(): Boolean = turnedOff().any(::isOff)

    /** Switches every mod off, to see whether one of them breaks the game. [backOn] undoes it. */
    open fun allOff() {
        val on = find(dir).map { it.relativeTo(dir).invariantSeparatorsPath }
        if (on.isEmpty()) return
        off.mkdirs()
        // Written first: if a move fails halfway, the ones already off still come back.
        File(off, TURNED_OFF).writeText((turnedOff().filter(::isOff) + on).distinct().joinToString("\n"))
        on.forEach { set(it, false) }
    }

    open fun backOn() {
        turnedOff().filter(::isOff).forEach { set(it, true) }
        File(off, TURNED_OFF).delete()
    }

    private fun turnedOff(): List<String> = runCatching { File(off, TURNED_OFF).readLines() }.getOrNull().orEmpty().filter { it.isNotBlank() }

    open fun isOff(id: String): Boolean = !File(dir, id).exists() && File(off, id).isDirectory

    /** The folder of mod [id], wherever it is now. Refuses a path that leads out of the Mods folder. */
    fun folder(id: String): File {
        require(id.isNotBlank() && id.split('/').none { it.isEmpty() || it == "." || it == ".." } && '\\' !in id) { "Not a mod: $id" }
        return File(if (isOff(id)) off else dir, id)
    }

    open fun set(id: String, on: Boolean) {
        val from = folder(id)
        if (!from.isDirectory) throw IOException("$id isn't there any more")
        val to = File(if (on) dir else off, id)
        if (from == to) return
        if (to.exists()) throw IOException("There is already a $id in ${to.parentFile?.name}")
        to.parentFile?.mkdirs()
        if (!from.renameTo(to)) throw IOException("Android didn't let PortHub move $id")
    }

    /** Changes one option and keeps the rest of the file. The file as the mod made it is kept once, for [restore]. */
    fun setOption(id: String, option: ModOption, text: String) {
        val value = option.parse(text) ?: throw IllegalArgumentException("\"$text\" doesn't fit ${option.name}")
        val file = File(folder(id), CONFIG)
        val root = parse(file) ?: throw IOException("$id has no options PortHub can read")
        val changed = JsonConfig.replace(root, option.path, value) ?: throw IOException("${option.name} isn't in the mod's options any more")
        val kept = File(file.parentFile, KEPT)
        if (!kept.exists()) file.copyTo(kept)
        val part = File(file.parentFile, "$CONFIG.part")
        part.writeText(JsonConfig.write(changed))
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    open fun changed(id: String): Boolean = File(folder(id), KEPT).isFile

    /** Puts the options back as they were before PortHub first changed them. */
    fun restore(id: String) {
        val kept = File(folder(id), KEPT)
        if (kept.isFile) Files.move(kept.toPath(), File(folder(id), CONFIG).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun read(root: File, folder: File, on: Boolean): Mod {
        val file = manifest(folder)
        if (file?.name == TOML) {
            val lines = file.takeIf { it.length() <= BIGGEST }?.let { f -> runCatching { f.readLines() }.getOrNull() }.orEmpty().takeWhile { !it.trimStart().startsWith("[") }
            fun text(key: String) = lines.firstNotNullOfOrNull { Regex("\\s*$key\\s*=\\s*([\"'])(.*?)\\1.*").matchEntire(it.removePrefix("\uFEFF")) }?.groupValues?.get(2)?.trim()?.take(80).orEmpty()
            // Fields of Mistria's: the installer checks what those need itself.
            return Mod(folder.relativeTo(root).invariantSeparatorsPath, text("name").ifEmpty { folder.name }, text("version"), text("author"), on, emptyList())
        }
        val manifest = file?.let(::parse)
        fun text(key: String) = (manifest?.entries?.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value as? JsonPrimitive)
            ?.takeIf { it !is JsonNull }?.content?.trim()?.take(80).orEmpty()
        return Mod(
            folder.relativeTo(root).invariantSeparatorsPath, text("name").ifEmpty { folder.name }, text("version"), text("author"), on,
            parse(File(folder, CONFIG))?.let { JsonConfig.options(it) }.orEmpty(), uid(manifest), manifest?.let(::needs).orEmpty(),
        )
    }

    /**
     * Adds the mods in a ZIP and returns their folder names. Mod sites pack a mod's folder, several of them, or only its
     * files, for which [name] becomes the folder. A mod that's already there is replaced and keeps its options.
     */
    open fun add(zip: InputStream, name: String): List<String> {
        dir.mkdirs()
        // Next to the mods, so that moving them in is a rename.
        val temp = File(dir.parentFile, ".${dir.name}.part").apply { deleteRecursively(); mkdirs() }
        try {
            var files = 0
            var bytes = 0L
            ZipInputStream(zip.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val out = File(temp, e.name.replace('\\', '/'))
                    if (!out.canonicalFile.startsWith(temp.canonicalFile)) throw IOException("That ZIP isn't safe to unpack")
                    if (e.isDirectory) { out.mkdirs(); continue }
                    if (++files > MOST_FILES) throw IOException("That ZIP is too big for a mod")
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        val buffer = ByteArray(1 shl 16)
                        while (true) {
                            val n = z.read(buffer)
                            if (n < 0) break
                            bytes += n
                            if (bytes > MOST_BYTES) throw IOException("That ZIP is too big for a mod")
                            o.write(buffer, 0, n)
                        }
                    }
                }
            }
            val roots = roots(temp)
            if (roots.isEmpty()) throw IOException("There is no mod for this game in that file. It needs a ZIP with a mod's manifest in it.")
            return roots.map { root ->
                val folder = (if (root == temp) name else root.name).replace(Regex("[\\\\/:*?\"<>|]"), "_").trim('.', ' ').ifEmpty { "Mod" }
                // The mod may be there under another folder, or in a group.
                val uid = uid(manifest(root)?.let(::parse))
                val old = (find(dir) + find(off)).filter { it.name == folder && (it.parentFile == dir || it.parentFile == off) || uid.isNotEmpty() && uid(manifest(it)?.let(::parse)).equals(uid, true) }
                for (o in old) for (f in SETTINGS_FILES) File(o, f).takeIf { it.isFile && !File(root, f).exists() }?.copyTo(File(root, f))
                old.forEach { it.deleteRecursively() }
                val to = File(dir, folder)
                to.deleteRecursively()
                if (!root.renameTo(to)) throw IOException("Android didn't let PortHub add $folder")
                folder
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    companion object {
        private const val MANIFEST = "manifest.json"
        private const val TOML = "manifest.toml"
        private const val CONFIG = "config.json"
        /** Options saved by PortHub when it replaces its own mod with a newer one, and the mod's first ones. */
        private const val KEPT = "config.json.porthub-original"
        val SETTINGS_FILES = listOf(CONFIG, KEPT)
        /** What [allOff] switched off. */
        private const val TURNED_OFF = "porthub-turned-off.txt"
        private const val BIGGEST = 1_000_000L
        private const val MOST_FILES = 20_000
        private const val MOST_BYTES = 1L shl 30

        private fun JsonObject.any(key: String): JsonElement? = entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
        private fun JsonObject.name(vararg keys: String): String =
            keys.firstNotNullOfOrNull { k -> (any(k) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim()?.take(120)?.ifEmpty { null } }.orEmpty()

        /** SMAPI says "UniqueID"; Stacklands and Slay the Spire 2 "id". */
        private fun uid(manifest: JsonObject?): String = manifest?.name("UniqueID", "id").orEmpty()

        /** Names, or SMAPI's objects, of which some aren't required. A SMAPI content pack needs the mod that reads it. */
        private fun needs(manifest: JsonObject): List<String> = (
            (manifest.any("dependencies") as? JsonArray).orEmpty().mapNotNull {
                when {
                    it is JsonObject -> if (it.name("IsRequired").equals("false", true)) null else it.name("UniqueID", "id")
                    it is JsonPrimitive && it.isString -> it.content.trim()
                    else -> null
                }
            } + listOfNotNull((manifest.any("ContentPackFor") as? JsonObject)?.name("UniqueID"))
        ).filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

        /** Says which mods lack another one, or are there twice. Only mods that are on can be a problem. */
        internal fun check(mods: List<Mod>): List<Mod> = mods.map { m ->
            fun same(uid: String) = mods.filter { it.uid.equals(uid, ignoreCase = true) }
            val twin = m.uid.isNotEmpty() && same(m.uid).any { it !== m && it.on }
            val missing = m.needs.firstOrNull { n -> same(n).none { it.on } }
            m.copy(problem = when {
                !m.on -> null
                twin -> "This mod is here twice. Turn one of them off."
                missing != null -> same(missing).firstOrNull()?.let { "Needs ${it.name}, which is off." } ?: "Needs $missing, which isn't here."
                else -> null
            })
        }

        private fun roots(dir: File): List<File> =
            if (manifest(dir) != null) listOf(dir)
            else dir.listFiles { f -> f.isDirectory && f.name != "__MACOSX" }.orEmpty().sortedBy { it.name }.flatMap(::roots)

        private fun parse(file: File): JsonObject? =
            if (!file.isFile || file.length() > BIGGEST) null
            else runCatching { file.readText() }.getOrNull()?.let(JsonConfig::parse)

        /** SMAPI and PortHub's loader read manifest.json; Slay the Spire 2 names the file after the mod's folder; Fields of Mistria's may be TOML. */
        private fun manifest(folder: File): File? = listOf(MANIFEST, "${folder.name}.json", TOML).map { File(folder, it) }.firstOrNull { it.isFile }

        /** Folders with a manifest, also inside folders that only group mods. Loaders skip names that start with a dot. */
        private fun find(dir: File, depth: Int = 3): List<File> = dir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
            .flatMap { if (manifest(it) != null) listOf(it) else if (depth > 1) find(it, depth - 1) else emptyList() }
    }
}

/** Settings kept as JSON: a mod's config.json, or a game's own file. */
internal object JsonConfig {
    /** Mod files are written by hand: comments and trailing commas are common. */
    @OptIn(ExperimentalSerializationApi::class)
    private val JSON = Json { isLenient = true; allowComments = true; allowTrailingComma = true; prettyPrint = true; prettyPrintIndent = "  " }

    fun parse(text: String): JsonObject? = runCatching { JSON.parseToJsonElement(text.removePrefix("\uFEFF")) as? JsonObject }.getOrNull()

    fun write(o: JsonObject): String = JSON.encodeToString(JsonElement.serializer(), o)

    fun options(o: JsonObject, at: List<String> = emptyList()): List<ModOption> = o.flatMap { (key, v) ->
        val path = at + key
        when {
            v is JsonObject && path.size < 4 -> options(v, path)
            v !is JsonPrimitive || v is JsonNull -> emptyList()
            v.isString -> listOf(ModOption(path, v.content, ModOption.Kind.TEXT))
            v.content == "true" || v.content == "false" -> listOf(ModOption(path, v.content, ModOption.Kind.SWITCH))
            v.content.toLongOrNull() != null -> listOf(ModOption(path, v.content, ModOption.Kind.WHOLE))
            v.content.toDoubleOrNull() != null -> listOf(ModOption(path, v.content, ModOption.Kind.NUMBER))
            else -> emptyList()
        }
    }

    fun replace(o: JsonObject, path: List<String>, value: JsonPrimitive): JsonObject? {
        val old = o[path.first()] ?: return null
        val new = if (path.size == 1) value else replace(old as? JsonObject ?: return null, path.drop(1), value) ?: return null
        return JsonObject(o.toMutableMap().also { it[path.first()] = new })
    }
}
