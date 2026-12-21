package dev.porthub.ports

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
import java.util.Locale

/**
 * Exports native PortHub apps for ES-DE's Android frontend.
 *
 * ES-DE launches Android apps from `.app` files (ports, androidgames or androidapps systems):
 * each is a plain text file containing only the package name, optionally followed by `/activity`.
 * (`.steam` files are different: they hold a Steam App ID and launch Steam games through
 * GameNative/GameHub Lite/WinNative, not PortHub's apps.)
 */
object EsdeExport {
    data class App(val recipeId: String, val title: String, val packageName: String, val activity: String? = null)

    data class Shortcut(val fileName: String, val packageName: String, val activity: String? = null) {
        /** Exact contents ES-DE reads via `%ANDROIDAPP%=%FILEINJECT%`. */
        val contents: String get() = if (activity.isNullOrBlank()) packageName else "$packageName/$activity"
    }

    private val invalidChars = Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]""")
    private val whitespace = Regex("""\s+""")

    /** A safe ES-DE display name (the `.app` stem); never empty. */
    internal fun baseName(title: String, fallback: String): String {
        var clean = invalidChars.replace(title, " ")
        clean = whitespace.replace(clean, " ").trim().trim('.', ' ').take(120).trim()
        if (clean.isNotEmpty()) return clean
        clean = invalidChars.replace(fallback, " ").let { whitespace.replace(it, " ") }.trim().trim('.', ' ').take(120).trim()
        return clean.ifEmpty { "game" }
    }

    /** One shortcut per distinct installed app target, with deterministic unique filenames. */
    fun shortcuts(apps: List<App>): List<Shortcut> {
        val usedNames = HashSet<String>()
        val usedTargets = HashSet<String>()
        val result = mutableListOf<Shortcut>()
        for (app in apps) {
            val pkg = app.packageName.trim()
            if (pkg.isEmpty() || pkg.any { it.isWhitespace() }) continue
            val activity = app.activity?.trim()?.takeIf { it.isNotEmpty() }
            val target = if (activity == null) pkg else "$pkg/$activity"
            if (!usedTargets.add(target)) continue
            val base = baseName(app.title, app.recipeId)
            var fileName = "$base.app"
            if (!usedNames.add(fileName.lowercase(Locale.ROOT))) {
                val suffix = baseName(app.recipeId, "port")
                fileName = "$base ($suffix).app"
                var n = 2
                while (!usedNames.add(fileName.lowercase(Locale.ROOT))) {
                    fileName = "$base ($suffix $n).app"
                    n++
                }
            }
            result += Shortcut(fileName, pkg, activity)
        }
        return result
    }

    /** Writes or overwrites every shortcut directly inside the selected SAF folder. */
    fun write(resolver: ContentResolver, tree: Uri, shortcuts: List<Shortcut>): Int {
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val existing = HashMap<String, Pair<Uri, Boolean>>()
        resolver.query(query, arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        ), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1) ?: continue
                val id = cursor.getString(0) ?: continue
                existing[name] = DocumentsContract.buildDocumentUriUsingTree(tree, id) to
                    (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR)
            }
        } ?: throw IOException("Can't open the selected folder")
        var written = 0
        for (shortcut in shortcuts) {
            val found = existing[shortcut.fileName]
            if (found?.second == true) throw IOException("There's a folder named ${shortcut.fileName} in the selected folder")
            val uri = found?.first ?: DocumentsContract.createDocument(resolver, root, "application/octet-stream", shortcut.fileName)
                ?: throw IOException("Can't create ${shortcut.fileName}")
            val bytes = shortcut.contents.toByteArray(Charsets.UTF_8)
            resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                ?: throw IOException("Can't write ${shortcut.fileName}")
            written++
        }
        return written
    }
}
