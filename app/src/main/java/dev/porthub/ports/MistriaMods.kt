package dev.porthub.ports

import android.content.Context
import dev.porthub.backup.ProcessRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Puts Fields of Mistria's mods into the game's assets.zip in [game], with the library of Mods of Mistria Installer
 * (libmistriamods.so, tools/mistria-mods). It starts from the game's own file every time, which it keeps as
 * assets.bak.zip, so a mod that's switched off is gone after the next [apply]. With no mods left, that file is put back.
 */
class MistriaMods(private val context: Context, private val game: File, private val mods: File) {
    private val tool get() = File(context.applicationInfo.nativeLibraryDir, "libmistriamods.so")
    private val assets = File(game, "assets.zip")
    private val marker = File(game, "porthub-mods.txt")

    /** Whether the game has other mods in it than the ones that are on. */
    fun waiting(): Boolean {
        val now = signature(mods)
        // Setting the game up again replaces assets.zip, and with it the mods.
        val was = runCatching { marker.readLines() }.getOrNull().orEmpty()
        return was.firstOrNull() == UNFINISHED || now != was.takeIf { it.firstOrNull() == stamp() }?.drop(1).orEmpty()
    }

    /** Returns what to tell the player. */
    suspend fun apply(onPhase: (String) -> Unit): String = withContext(Dispatchers.IO) {
        check(tool.exists()) { "This PortHub build doesn't include the mod installer (arm64 devices only)" }
        check(assets.isFile || File(game, BACKUP).isFile) { "PortHub can't find the game. Set it up again first." }
        // A copy of assets.zip the first time, and room for what mods add.
        val room = (if (File(game, BACKUP).isFile) 0L else assets.length()) + (200L shl 20)
        check(game.usableSpace > room) { "Not enough free storage: this needs about ${room shr 20} MB" }
        val on = signature(mods)
        marker.writeText(UNFINISHED)
        mods.mkdirs()
        val reported = mutableMapOf<String, String?>()
        val temp = context.cacheDir.path
        val r = ProcessRunner.run(
            LowHeat.prefix() + listOf(tool.path, "apply", game.path, mods.path),
            mapOf("HOME" to temp, "TMPDIR" to temp), idleLimitMs = 180_000, pollMs = 5_000,
        ) { line ->
            val parts = line.split('\t')
            if (parts[0] == "phase" && parts.size == 3) onPhase(listOf(parts[1], parts[2]).filter { it.isNotBlank() }.joinToString(": "))
            if (parts[0] == "mod" && parts.size == 4) reported[File(parts[1]).name] = parts[3].take(200).takeIf { parts[2] == "skipped" }
        }
        if (r.exit != 0) {
            android.util.Log.w("MistriaMods", r.output.takeLast(4_000))
            throw IOException("The mods couldn't be put in the game. Switch off the one you added last and try again.")
        }
        marker.writeText((listOf(stamp()) + on).joinToString("\n"))
        // A folder the library can't read as a mod isn't in its list.
        val folders = mods.listFiles { f -> f.isDirectory }.orEmpty().map { it.name }.sorted()
        val skipped = folders.mapNotNull { f -> (if (f in reported) reported[f] else "its manifest can't be read.")?.let { "$f: $it" } }
        when {
            on.isEmpty() -> "The game has no mods now."
            skipped.isEmpty() -> if (on.size == 1) "1 mod is in the game." else "${on.size} mods are in the game."
            else -> "${on.size - skipped.size} of ${on.size} mods are in the game. Left out: " + skipped.joinToString(" ")
        }
    }

    private fun stamp() = "${assets.length()} ${assets.lastModified()}"

    companion object {
        private const val UNFINISHED = "unfinished"
        private const val BACKUP = "assets.bak.zip"
        private const val MOST_FILES = 20_000
        private const val MOST_BYTES = 1L shl 30

        /** The mods in [dir] with their files' sizes and dates: it changes when a mod is added, removed or replaced. */
        internal fun signature(dir: File): List<String> = dir.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.map { mod ->
            val files = mod.walkTopDown().filter { it.isFile }.toList()
            "${mod.name} ${files.size} ${files.sumOf { it.length() }} ${files.maxOfOrNull { it.lastModified() } ?: 0}"
        }

        /**
         * Adds the mods in a ZIP to [dir] and returns their folder names. Mod sites pack a mod's folder, several of them,
         * or only its files, for which [name] becomes the folder. A mod that's already there is replaced.
         */
        fun add(zip: InputStream, name: String, dir: File): List<String> {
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
                if (roots.isEmpty()) throw IOException("There is no Fields of Mistria mod in that file. It needs a ZIP with a manifest.toml or manifest.json in it.")
                return roots.map { root ->
                    val folder = (if (root == temp) name else root.name).replace(Regex("[\\\\/:*?\"<>|]"), "_").trim('.', ' ').ifEmpty { "Mod" }
                    val to = File(dir, folder)
                    to.deleteRecursively()
                    // Replaces the copy that's switched off too.
                    File(File(dir.parentFile, "${dir.name} (off)"), folder).deleteRecursively()
                    if (!root.renameTo(to)) throw IOException("Android didn't let PortHub add $folder")
                    folder
                }
            } finally {
                temp.deleteRecursively()
            }
        }

        private fun roots(dir: File): List<File> =
            if (File(dir, "manifest.toml").isFile || File(dir, "manifest.json").isFile) listOf(dir)
            else dir.listFiles { f -> f.isDirectory && f.name != "__MACOSX" }.orEmpty().sortedBy { it.name }.flatMap(::roots)
    }
}
