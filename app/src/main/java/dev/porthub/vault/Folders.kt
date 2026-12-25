package dev.porthub.vault

import android.content.Context
import android.os.Environment
import java.io.File

/** Shared storage as PortHub's own folder browser shows it. */
object Folders {
    /** [readable] is false for a folder Android keeps from apps. */
    class Listed(val folders: List<File>, val zips: List<File>, val readable: Boolean)

    /** The device's own storage first, then its cards and drives, each with a name. */
    fun roots(context: Context): List<Pair<String, File>> {
        val own = Environment.getExternalStorageDirectory()
        val cards = context.getExternalFilesDirs(null).filterNotNull().filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }.map { File(it.path.substringBefore("/Android/")) }.filter { it.path != own.path }.distinct()
        return listOf("Internal storage" to own) + cards.mapIndexed { i, f -> (if (cards.size == 1) "SD card" else "SD card ${i + 1}") to f }
    }

    /** What's in [path]: its folders and, if [withZips], its zips. Hidden ones are left out. */
    fun list(path: String, withZips: Boolean): Listed {
        val all = if (path.isEmpty()) emptyArray() else File(path).listFiles()
        val shown = all.orEmpty().filter { !it.name.startsWith(".") }.sortedBy { it.name.lowercase() }
        return Listed(shown.filter { it.isDirectory }, if (withZips) shown.filter { it.isFile && it.extension.equals("zip", ignoreCase = true) } else emptyList(), all != null)
    }

    /** The files below [root], as Vault lists a folder from Android's picker. A link is left out: it can lead anywhere. */
    fun walk(root: File, visit: (File, String, Int) -> Unit, step: () -> Unit) {
        val left = ArrayDeque(listOf(Triple(root, "", 0)))
        while (left.isNotEmpty()) {
            step()
            val (dir, path, depth) = left.removeFirst()
            val files = dir.listFiles() ?: if (path.isEmpty()) throw SourceGoneException(root.name) else continue
            for (f in files.sortedBy { it.name }) {
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
                val at = LocalCheck.safeName(f.name).let { if (path.isEmpty()) it else "$path/$it" }
                if (!f.isDirectory) visit(f, at, depth)
                else {
                    if (depth >= LocalCheck.MAX_DEPTH) throw java.io.IOException("$at is too many folders deep for a game")
                    left += Triple(f, at, depth + 1)
                }
            }
        }
    }
}
