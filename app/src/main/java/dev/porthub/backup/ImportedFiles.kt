package dev.porthub.backup

import java.io.File
import java.io.InputStream

/** PortHub's own copies of picked files that have no path of their own (from a cloud provider, for example). */
internal object ImportedFiles {
    private const val MAX_NAME = 80

    /** Copies [input] into [dir] and returns the copy. A file that's already there is used again; another one of the same name is kept. */
    fun add(dir: File, name: String?, input: InputStream): File {
        dir.mkdirs()
        val part = File.createTempFile("import", ".part", dir)
        try {
            input.use { i -> part.outputStream().use { o -> i.copyTo(o, 1 shl 20) } }
            val safe = safeName(name)
            val stem = safe.substringBeforeLast('.')
            val ext = safe.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            var n = 1
            while (true) {
                // Titles are read without what's in brackets, so the number doesn't show.
                val out = File(dir, if (n == 1) safe else "$stem ($n)$ext")
                if (!out.exists()) {
                    check(part.renameTo(out)) { "Couldn't save ${out.name}. Check the free storage." }
                    return out
                }
                if (out.isFile && same(out, part)) return out
                n++
            }
        } finally {
            part.delete()
        }
    }

    /** The provider chooses the name, so it may hold folders ("../x") or nothing usable. */
    fun safeName(name: String?): String {
        val last = name.orEmpty().substringAfterLast('/').substringAfterLast('\\').filterNot { it.isISOControl() || it in "<>:\"|?*" }.trim()
        val stem = last.substringBeforeLast('.').trimStart('.').trim().take(MAX_NAME)
        val ext = last.substringAfterLast('.', "").trim().take(12)
        return when {
            stem.isEmpty() -> "game" + if (ext.isEmpty()) ".bin" else ".$ext"
            ext.isEmpty() -> stem
            else -> "$stem.$ext"
        }
    }

    private fun same(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().buffered(1 shl 18).use { x ->
            b.inputStream().buffered(1 shl 18).use { y ->
                while (true) {
                    val c = x.read()
                    if (c != y.read()) return false
                    if (c < 0) return true
                }
            }
        }
    }

    /** Whether [path] is [folder] or something in it ("/Games2/x" isn't in "/Games"). */
    fun inside(path: String, folder: String): Boolean = path == folder || path.startsWith(folder.trimEnd('/') + "/")
}
