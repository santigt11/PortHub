package dev.porthub.ports

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import java.io.IOException
import java.util.Locale

/** Exports `.steam` shortcut files for our installed games and adds PortHub to iiSU's emulator lists. */
object IisuExport {
    data class SteamShortcut(val fileName: String, val appId: Int) {
        val contents: String get() = appId.toString()
    }

    /** One `.steam` file per installed Steam app id: the file iiSU's Steam system reads. */
    fun steamShortcuts(games: List<Pair<String, Int>>): List<SteamShortcut> {
        val usedNames = HashSet<String>()
        val usedIds = HashSet<Int>()
        val out = mutableListOf<SteamShortcut>()
        for ((title, appId) in games) {
            if (appId <= 0 || !usedIds.add(appId)) continue
            val base = EsdeExport.baseName(title, appId.toString())
            var name = "$base.steam"
            var n = 2
            while (!usedNames.add(name.lowercase(Locale.ROOT))) {
                name = "$base ($n).steam"
                n++
            }
            out += SteamShortcut(name, appId)
        }
        return out
    }

    /** Writes or overwrites the `.steam` files in the selected SAF folder. */
    fun writeSteam(resolver: ContentResolver, tree: Uri, shortcuts: List<SteamShortcut>): Int {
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
            resolver.openOutputStream(uri, "wt")?.use { it.write(shortcut.contents.toByteArray(Charsets.UTF_8)) }
                ?: throw IOException("Can't write ${shortcut.fileName}")
            written++
        }
        return written
    }
}

/** Pure JSON edits for iiSU's `emuladores.json` and `supported_emulators.json`. */
object IisuConfig {
    const val PACKAGE = "dev.porthub"
    const val EMULATOR_ID = "PORTHUB"
    const val EMULATOR_NAME = "PortHub"
    const val COMMAND = "dev.porthub/.LaunchSteamActivity -a android.intent.action.VIEW -d %ROM_URI%"

    private val json = Json { prettyPrint = true; prettyPrintIndent = "  " }

    private fun emulatorEntry(): JsonObject = buildJsonObject {
        put("id", EMULATOR_ID)
        put("name", EMULATOR_NAME)
        put("routeType", "uri")
        putJsonArray("commands") {
            addJsonObject {
                put("description", "PortHub")
                put("command", COMMAND)
            }
        }
        putJsonArray("packages") { add(PACKAGE) }
    }

    /** Adds PortHub to the Steam and Windows consoles (first under Steam, appended under Windows). */
    fun addEmulator(source: String): String {
        val root = Json.parseToJsonElement(source).jsonObject
        val consoles = root["consoles"]?.jsonArray ?: return source
        var changed = false
        val updated = consoles.map { element ->
            val console = element.jsonObject
            val short = console["shortName"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.ROOT)
            if (short != "steam" && short != "windows") return@map element
            val current = (console["emulators"]?.jsonArray ?: JsonArray(emptyList())).toMutableList()
            val entry = emulatorEntry()
            val at = current.indexOfFirst { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull == EMULATOR_ID }
            if (at >= 0) {
                if (current[at] == entry) return@map element
                current[at] = entry
            } else if (short == "steam") current.add(0, entry) else current.add(entry)
            changed = true
            JsonObject(console.toMutableMap().apply { put("emulators", JsonArray(current)) })
        }
        if (!changed) return source
        val out = JsonObject(root.toMutableMap().apply { put("consoles", JsonArray(updated)) })
        return json.encodeToString(JsonElement.serializer(), out)
    }

    /** Adds PortHub to `supported_emulators.json` (alphabetically, keeping each package list intact). */
    fun addSupported(source: String): String {
        val list = Json.parseToJsonElement(source).jsonArray
        val entry = buildJsonObject {
            put("name", EMULATOR_NAME)
            putJsonArray("packages") { add(PACKAGE) }
        }
        val items = list.toMutableList()
        val at = items.indexOfFirst { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull.equals(EMULATOR_NAME, ignoreCase = true) }
        if (at >= 0) {
            if (items[at] == entry) return source
            items[at] = entry
        } else {
            val wanted = EMULATOR_NAME.lowercase(Locale.ROOT)
            val pos = items.indexOfFirst { (it.jsonObject["name"]?.jsonPrimitive?.contentOrNull.orEmpty()).lowercase(Locale.ROOT) > wanted }
            if (pos >= 0) items.add(pos, entry) else items.add(entry)
        }
        return json.encodeToString(JsonArray.serializer(), JsonArray(items))
    }
}
