package dev.porthub.backup

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import dev.porthub.diagnostics.Log
import dev.porthub.ports.Catalog
import dev.porthub.ports.PortInput
import dev.porthub.ports.PortJson
import dev.porthub.ports.Recipe
import dev.porthub.ports.RecipeRepository
import dev.porthub.store.LibraryGame
import dev.porthub.store.SpeedMeter
import dev.porthub.store.Store
import dev.porthub.store.Systems
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * One file or folder found in the user's backup folders.
 * [kind]: "n64" (cartridge ROM, any byte order), "rom" (other console ROM, used as-is),
 * "switch-dir" (extracted exefs/romfs folder) or "switch-file" (.nsp/.xci).
 */
@Serializable
data class BackupItem(
    val path: String,
    val size: Long,
    val modified: Long,
    val kind: String,
    val system: String,
    val title: String,
    /** SHA-1 of the ROM in big-endian (.z64) order; empty for Switch backups. */
    val sha1: String = "",
    /** N64 header game id (2 chars at 0x3C), e.g. "SM" for Super Mario 64. */
    val n64Id: String = "",
    val titleId: String = "",
)

/**
 * The user's own game backups (ROM dumps, Switch dumps), shown in the library as the "Backup"
 * store. PortHub only reads, identifies, byte-order-converts and copies these files; it never
 * downloads games or handles console keys.
 */
class Backups(
    private val context: Context,
    private val recipes: RecipeRepository,
    private val catalog: Catalog,
) {
    private val prefs = context.getSharedPreferences("backups", Context.MODE_PRIVATE)
    private val cacheFile = File(context.filesDir, "backups.json")

    private val _folders = MutableStateFlow(prefs.getStringSet(KEY_FOLDERS, emptySet())!!.sorted())
    val folders: StateFlow<List<String>> = _folders

    /** Single game files the user picked directly (no folder needed). */
    /**
     * Files the user picked on a specific game's page: path -> (game name, system code). Catalog ports have
     * no hashes to identify dumps by, so the game page they were picked on decides what they are.
     */
    private val assigned: MutableMap<String, Pair<String, String>> =
        prefs.getStringSet(KEY_ASSIGNED, emptySet())!!.mapNotNull { e ->
            e.split('	').takeIf { it.size == 3 }?.let { it[0] to (it[1] to it[2]) }
        }.toMap().toMutableMap()

    fun assign(path: String, name: String, system: String) {
        assigned[path] = name to system
        prefs.edit().putStringSet(KEY_ASSIGNED, assigned.map { (p, v) -> "$p	${v.first}	${v.second}" }.toSet()).apply()
        rematch()
    }

    private val _files = MutableStateFlow(prefs.getStringSet(KEY_FILES, emptySet())!!.sorted())
    val files: StateFlow<List<String>> = _files

    private val _items = MutableStateFlow<List<BackupItem>>(loadCache())
    private val _library = MutableStateFlow<List<LibraryGame>>(emptyList())
    val library: StateFlow<List<LibraryGame>> = _library

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    init {
        _library.value = _items.value.map(::toGame)
    }

    // ---------------------------------------------------------------- folders

    /** Adds a folder picked in the system picker. Returns its file path, or null if it isn't local storage. */
    fun addFolder(tree: Uri): String? {
        val path = treeToPath(tree) ?: return null
        val set = _folders.value.toMutableSet().apply { add(path) }
        prefs.edit().putStringSet(KEY_FOLDERS, set).apply()
        _folders.value = set.sorted()
        return path
    }

    fun removeFolder(path: String) {
        val set = _folders.value.toMutableSet().apply { remove(path) }
        prefs.edit().putStringSet(KEY_FOLDERS, set).apply()
        _folders.value = set.sorted()
        dropUnlisted()
    }

    /**
     * Adds one game file picked in the system file picker and identifies it. Returns its path.
     * Files on internal storage / SD card are used where they are; anything else (e.g. picked
     * from a cloud provider) is copied into PortHub's own storage first.
     */
    suspend fun addFile(uri: Uri): String = withContext(Dispatchers.IO) {
        val direct = documentToPath(uri)?.takeIf { File(it).isFile && File(it).canRead() }
        val path = direct ?: run {
            val input = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("the app it comes from didn't open it")
            ImportedFiles.add(File(context.filesDir, "imported"), displayName(uri), input).path
        }
        val set = _files.value.toMutableSet().apply { add(path) }
        prefs.edit().putStringSet(KEY_FILES, set).apply()
        _files.value = set.sorted()
        rescan()
        path
    }

    /**
     * Adds one game folder picked on a game's page (an extracted Switch title with exefs/romfs, or a
     * port's extracted disc folder). It's used where it is. Returns its path, or null if it isn't local storage.
     */
    suspend fun addGameFolder(tree: Uri): String? = treeToPath(tree)?.let { addGameFolderPath(it) }

    suspend fun addGameFolderPath(path: String): String = withContext(Dispatchers.IO) {
        val set = _files.value.toMutableSet().apply { add(path) }
        prefs.edit().putStringSet(KEY_FILES, set).apply()
        _files.value = set.sorted()
        rescan()
        path
    }

    fun removeFile(path: String) {
        val set = _files.value.toMutableSet().apply { remove(path) }
        prefs.edit().putStringSet(KEY_FILES, set).apply()
        _files.value = set.sorted()
        if (ImportedFiles.inside(path, context.filesDir.path)) File(path).delete()
        dropUnlisted()
    }

    private fun dropUnlisted() {
        _items.value = _items.value.filter { i -> i.path in _files.value || _folders.value.any { ImportedFiles.inside(i.path, it) } }
        _library.value = _items.value.map(::toGame)
        saveCache()
    }

    fun gameForPath(path: String): LibraryGame? = _library.value.firstOrNull { it.meta["path"] == path }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    // ---------------------------------------------------------------- scanning

    /** Walks the backup folders, identifying ROMs and Switch dumps. Unchanged files aren't re-hashed. */
    suspend fun rescan() = withContext(Dispatchers.IO) {
        if (_scanning.value) return@withContext
        _scanning.value = true
        try {
            val known = _items.value.associateBy { it.path }
            val found = ArrayList<BackupItem>()
            val visitOne: (File) -> Unit = { f ->
                val prev = known[f.path]
                if (prev != null && prev.size == sizeOf(f) && prev.modified == f.lastModified()) found += prev
                else runCatching { identify(f) }.onFailure { Log.w(TAG, "couldn't read ${f.path}", it) }.getOrNull()?.let(found::add)
            }
            for (path in _files.value) File(path).takeIf { it.canRead() }?.let(visitOne)
            for (folder in _folders.value) {
                if (!dev.porthub.ports.FileAccess.granted(context)) break
                val root = File(folder)
                if (!root.isDirectory) continue
                walk(root, 0) { f ->
                    ensureActive()
                    val prev = known[f.path]
                    if (prev != null && prev.size == sizeOf(f) && prev.modified == f.lastModified()) {
                        found += prev
                    } else {
                        runCatching { identify(f) }
                            .onFailure { Log.w(TAG, "couldn't read ${f.path}", it) }
                            .getOrNull()?.let(found::add)
                    }
                }
            }
            _items.value = found.distinctBy { it.path }
            _library.value = _items.value.map(::toGame)
            saveCache()
            Log.i(TAG, "scan: ${found.size} backups in ${_folders.value.size} folders")
        } finally {
            _scanning.value = false
        }
    }

    /** Re-match after the catalog loads, so covers and titles fill in. */
    fun rematch() {
        _library.value = _items.value.map(::toGame)
    }

    private suspend fun walk(dir: File, depth: Int, visit: suspend (File) -> Unit) {
        val children = dir.listFiles() ?: return
        // An extracted Switch title is a folder holding exefs/ and romfs/; treat it as one backup.
        if (children.any { it.isDirectory && it.name.equals("exefs", true) } &&
            children.any { it.isDirectory && it.name.equals("romfs", true) }
        ) {
            visit(dir); return
        }
        for (c in children.sortedBy { it.name }) {
            if (c.name.startsWith(".")) continue
            if (c.isDirectory) {
                if (depth < MAX_DEPTH && !(depth == 0 && c.name == "Android")) walk(c, depth + 1, visit)
            } else if (c.extension.lowercase() in ALL_EXTENSIONS) {
                visit(c)
            }
        }
    }

    private fun sizeOf(f: File) = if (f.isDirectory) 0L else f.length()

    private fun identify(f: File): BackupItem? {
        val ext = f.extension.lowercase()
        val switchDir = f.isDirectory && (File(f, "exefs").isDirectory || File(f, "romfs").isDirectory ||
            File(f, "main.npdm").isFile)
        return when {
            // Any other folder was picked on a game's page; that page decides what it is (see assign).
            f.isDirectory && !switchDir -> BackupItem(f.path, 0, f.lastModified(), "dir", "Console", title = cleanTitle(f.name))
            f.isDirectory -> BackupItem(
                f.path, 0, f.lastModified(), "switch-dir", "Nintendo Switch",
                title = cleanTitle(f.name), titleId = npdmTitleId(File(f, "exefs/main.npdm"))
                    ?: TITLE_ID.find(f.name)?.value?.uppercase().orEmpty(),
            )
            ext in SWITCH_EXT -> BackupItem(
                f.path, f.length(), f.lastModified(), "switch-file", "Nintendo Switch",
                title = cleanTitle(f.nameWithoutExtension),
                titleId = TITLE_ID.find(f.name)?.value?.uppercase().orEmpty(),
            )
            // Picked files can have any name (.bin, .rom…); N64 dumps are recognisable by their first word.
            ext in N64_EXT || n64Order(f) != null -> {
                val order = n64Order(f) ?: return null
                val header = ByteArray(0x40)
                val md = MessageDigest.getInstance("SHA-1")
                readZ64(f, order) { chunk, off ->
                    if (off == 0L) chunk.copyInto(header, 0, 0, minOf(0x40, chunk.size))
                    md.update(chunk)
                }
                val sha = md.digest().toHex()
                BackupItem(
                    f.path, f.length(), f.lastModified(), "n64", "Nintendo 64",
                    title = cleanTitle(f.nameWithoutExtension),
                    sha1 = sha, n64Id = String(header, 0x3C, 2, Charsets.US_ASCII),
                )
            }
            else -> BackupItem(
                f.path, f.length(), f.lastModified(), "rom", OTHER_EXT[ext] ?: "Console",
                title = cleanTitle(f.nameWithoutExtension),
                // Disc images can be several GB; only hash cartridge-sized files.
                sha1 = if (f.length() <= MAX_HASH_BYTES) sha1Raw(f) else "",
            )
        }
    }

    // ---------------------------------------------------------------- matching

    /** Recipes that fit this backup: by dump hash, N64 game id, or Switch title id. */
    fun recipesFor(item: BackupItem): List<Recipe> = recipes.all.filter { r ->
        val b = r.backup ?: return@filter false
        when (item.kind) {
            "n64" -> item.sha1 in b.sha1.map { it.lowercase() } || item.n64Id in b.n64Ids
            "switch-dir", "switch-file" -> b.system == "switch" &&
                (item.titleId.isNotEmpty() && b.titleIds.any { it.equals(item.titleId, true) } ||
                    r.game != null && Catalog.sameGame(item.title, r.game))
            else -> item.sha1 in b.sha1.map { it.lowercase() }
        }
    }

    private fun toGame(item: BackupItem): LibraryGame {
        val rs = recipesFor(item)
        val pinned = assigned[item.path]
        val name = pinned?.first ?: rs.firstNotNullOfOrNull { it.game } ?: item.title
        val system = pinned?.second ?: when {
            item.kind == "n64" -> "n64"
            item.kind.startsWith("switch") -> "switch"
            else -> Systems.forExtension(File(item.path).extension)?.code.orEmpty()
        }
        val cover = rs.firstNotNullOfOrNull { it.cover } ?: catalog.matchesFor(name).firstNotNullOfOrNull { it.cover?.src }
        val supported = rs.any { r -> item.sha1.isNotEmpty() && item.sha1 in r.backup!!.sha1.map(String::lowercase) }
        return LibraryGame(
            store = Store.BACKUP,
            // By path, not content: the same dump can be added twice (a folder and a single file).
            id = sha1Hex(item.path.toByteArray()).take(16),
            name = name,
            imageUrl = cover,
            meta = mapOf(
                "path" to item.path,
                "kind" to item.kind,
                "system" to system,
                "sha1" to item.sha1,
                "titleId" to item.titleId,
                "recipes" to rs.joinToString(",") { it.id },
                "verified" to supported.toString(),
            ),
        )
    }

    /**
     * One entry per console game that has a port recipe but no matching backup in [real] yet, so the
     * Consoles tab lists every supported port. Picking the file is step 1 on its page.
     */
    fun placeholders(real: List<LibraryGame>): List<LibraryGame> {
        val covered = real.flatMap { it.meta["recipes"].orEmpty().split(',') }.toSet()
        val fromRecipes = recipes.all.filter { it.backup != null && it.game != null }
            .groupBy { it.game!! }
            .filterValues { rs -> rs.none { it.id in covered } }
            .map { (name, rs) ->
                LibraryGame(
                    store = Store.BACKUP,
                    id = "port-" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-'),
                    name = name,
                    imageUrl = rs.firstNotNullOfOrNull { it.cover }
                        ?: catalog.matchesFor(name).firstNotNullOfOrNull { it.cover?.src },
                    meta = mapOf(
                        "placeholder" to "true",
                        "system" to rs.first().backup!!.system,
                        "recipes" to rs.joinToString(",") { it.id },
                    ),
                )
            }
        return fromRecipes + catalogPlaceholders(real)
    }

    /** Box art for catalog console games (built from libretro-thumbnails / eShop banners, see README). */
    private val consoleCovers: Map<String, String> by lazy {
        runCatching {
            context.assets.open("console_covers.json").use { i ->
                PortJson.decodeFromString<Map<String, String>>(i.readBytes().decodeToString())
            }
        }.getOrDefault(emptyMap())
    }

    /** What each console port wants as game files, read from its README (see README "Console ports"). */
    private val inputs: Map<String, PortInput> by lazy {
        runCatching {
            context.assets.open("console_inputs.json").use { i ->
                PortJson.decodeFromString<Map<String, PortInput>>(i.readBytes().decodeToString())
            }
        }.getOrDefault(emptyMap())
    }

    /** The game files [recipe]'s port asks for, by its GitHub repo; null if PortHub hasn't checked it. */
    fun inputFor(recipe: Recipe): PortInput? {
        val repo = recipe.apk.repo ?: recipe.catalogId?.let { id -> catalog.ports.value.firstOrNull { it.id == id }?.githubRepo }
        return repo?.let { inputs[it.lowercase()] }
    }

    /** Catalog ports of console games (no PortHub recipe), set up with the generic install-and-place flow. */
    private fun catalogPlaceholders(real: List<LibraryGame>): List<LibraryGame> {
        val recipeGames = recipes.all.filter { it.backup != null }.mapNotNull { it.game }
        val systemNames = Systems.all.flatMap { it.catalogNames }.toSet()
        return catalog.ports.value
            .filter { "android" in it.platforms && it.game.isNotBlank() && it.game !in systemNames }
            .filter { it.apkUrl != null || it.githubRepo != null }
            .mapNotNull { p -> p.originalSystems.firstNotNullOfOrNull(Systems::forCatalog)?.let { p to it } }
            // One entry per console + game: "Doom" (SNES) and "DOOM" (Switch) are different entries, while
            // "Doom" and "DOOM" on the same console are one.
            .groupBy { (p, sys) -> sys.code + "-" + p.game.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-') }
            .filterValues { ps ->
                val g = ps.first().first.game
                recipeGames.none { Catalog.sameGame(it, g) } && real.none { Catalog.sameGame(it.name, g) }
            }
            .map { (slug, ps) ->
                val name = ps.first().first.game
                LibraryGame(
                    store = Store.BACKUP,
                    id = "cat-$slug",
                    name = name,
                    // The catalog's generated .svg title cards aren't real art (and Coil can't draw them).
                    imageUrl = consoleCovers[name] ?: ps.firstNotNullOfOrNull { p ->
                        p.first.cover?.src?.takeUnless { it.substringBefore('?').endsWith(".svg") }
                    },
                    meta = mapOf("placeholder" to "true", "system" to ps.first().second.code, "recipes" to ""),
                )
            }
    }

    fun item(game: LibraryGame): BackupItem? = _items.value.firstOrNull { it.path == game.meta["path"] }

    /** True for Switch dumps: these are used where they are (often many GB), never copied by PortHub. */
    fun usedInPlace(game: LibraryGame) = game.meta["kind"]?.startsWith("switch") == true || game.meta["kind"] == "dir" ||
        (game.meta["kind"] != "n64" && Systems.isDisc(game.meta["system"]))

    // ---------------------------------------------------------------- import

    /**
     * "Step 1" for backups: copy the ROM into [dir], converting N64 dumps to big-endian .z64 and
     * naming it as the port expects. Switch dumps are checked but left where they are.
     */
    suspend fun import(game: LibraryGame, recipe: Recipe?, dir: File, onProgress: (Float, String) -> Unit): String =
        withContext(Dispatchers.IO) {
            val src = File(requireNotNull(game.meta["path"]))
            check(src.exists()) { "Backup not found at ${src.path}. Was it moved? Rescan your backup folders." }
            if (usedInPlace(game)) {
                return@withContext "Your dump stays where it is (${src.path})"
            }
            dir.deleteRecursively(); dir.mkdirs()
            val spec = recipe?.backup
            val meter = SpeedMeter()
            val total = src.length().coerceAtLeast(1)
            val note: String
            if (game.meta["kind"] == "n64") {
                val order = n64Order(src) ?: error("${src.name} isn't an N64 ROM")
                val out = File(dir, spec?.fileName ?: (src.nameWithoutExtension + ".z64"))
                out.outputStream().use { o ->
                    readZ64(src, order) { chunk, off ->
                        o.write(chunk)
                        if (meter.shouldEmit()) onProgress((off + chunk.size).toFloat() / total, meter.line(off + chunk.size))
                    }
                }
                note = if (order == "z64") "" else " (converted from .${order} byte order)"
            } else {
                val out = File(dir, spec?.fileName ?: src.name)
                src.inputStream().use { i -> out.outputStream().use { o -> i.copyTo(o, 1 shl 20) } }
                note = ""
            }
            val sha = game.meta["sha1"].orEmpty()
            val warning = if (spec != null && spec.sha1.isNotEmpty() && spec.sha1.none { it.equals(sha, true) }) {
                "Warning: this dump isn't one ${recipe.name} lists as supported (SHA-1 $sha). It may still work. "
            } else ""
            warning + "Imported ${src.name}$note"
        }

    // ---------------------------------------------------------------- formats

    /** N64 byte order from the first word: z64 (big-endian), v64 (byte-swapped), n64 (little-endian). */
    private fun n64Order(f: File): String? {
        val b = ByteArray(4)
        RandomAccessFile(f, "r").use { it.readFully(b) }
        val w = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        return when (w) {
            0x80371240.toInt() -> "z64"
            0x37804012 -> "v64"
            0x40123780 -> "n64"
            else -> null
        }
    }

    /** Streams the ROM in .z64 order, 1 MiB at a time. */
    private inline fun readZ64(f: File, order: String, sink: (ByteArray, Long) -> Unit) {
        f.inputStream().buffered(1 shl 20).use { input ->
            val buf = ByteArray(1 shl 20)
            var off = 0L
            while (true) {
                var n = 0
                while (n < buf.size) {
                    val r = input.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
                if (n == 0) break
                val chunk = if (n == buf.size) buf else buf.copyOf(n)
                when (order) {
                    "v64" -> for (i in 0 until n - 1 step 2) { val t = chunk[i]; chunk[i] = chunk[i + 1]; chunk[i + 1] = t }
                    "n64" -> for (i in 0 until n - 3 step 4) {
                        val a = chunk[i]; val b = chunk[i + 1]
                        chunk[i] = chunk[i + 3]; chunk[i + 1] = chunk[i + 2]; chunk[i + 2] = b; chunk[i + 3] = a
                    }
                }
                sink(chunk, off)
                off += n
                if (n < buf.size) break
            }
        }
    }

    private fun sha1Raw(f: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        f.inputStream().buffered(1 shl 20).use { i ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().toHex()
    }

    /** Program id from an extracted title's main.npdm (META header → ACI0 section). */
    private fun npdmTitleId(npdm: File): String? = runCatching {
        if (!npdm.isFile) return null
        RandomAccessFile(npdm, "r").use { raf ->
            val head = ByteArray(0x80).also { raf.readFully(it) }
            if (String(head, 0, 4, Charsets.US_ASCII) != "META") return null
            val aciOff = le32(head, 0x70)
            raf.seek(aciOff.toLong())
            val aci = ByteArray(0x18).also { raf.readFully(it) }
            if (String(aci, 0, 4, Charsets.US_ASCII) != "ACI0") return null
            var id = 0L
            for (i in 7 downTo 0) id = (id shl 8) or (aci[0x10 + i].toLong() and 0xFF)
            "%016X".format(id)
        }
    }.getOrNull()

    private fun le32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    // ---------------------------------------------------------------- storage

    private fun loadCache(): List<BackupItem> = runCatching {
        PortJson.decodeFromString(ListSerializer(BackupItem.serializer()), cacheFile.readText())
    }.getOrDefault(emptyList())

    private fun saveCache() {
        runCatching { cacheFile.writeText(PortJson.encodeToString(ListSerializer(BackupItem.serializer()), _items.value)) }
    }

    companion object {
        private const val TAG = "Backups"
        private const val KEY_FOLDERS = "folders"
        private const val KEY_FILES = "files"
        private const val KEY_ASSIGNED = "assigned"
        private const val MAX_DEPTH = 5
        private const val MAX_HASH_BYTES = 256L shl 20
        private val N64_EXT = setOf("z64", "n64", "v64")
        private val SWITCH_EXT = setOf("nsp", "xci", "nsz", "xcz")
        private val OTHER_EXT = mapOf(
            "sfc" to "Super Nintendo", "smc" to "Super Nintendo", "nes" to "NES", "gb" to "Game Boy",
            "gbc" to "Game Boy Color", "gba" to "Game Boy Advance", "nds" to "Nintendo DS",
            "md" to "Sega Mega Drive", "gen" to "Sega Mega Drive", "iso" to "Disc image", "cue" to "Disc image",
            "chd" to "Disc image", "rvz" to "GameCube / Wii",
        )
        private val ALL_EXTENSIONS = N64_EXT + SWITCH_EXT + OTHER_EXT.keys + Systems.all.flatMap { it.extensions }
        private val TITLE_ID = Regex("""0100[0-9A-Fa-f]{12}""")

        /** "Legend of Zelda, The - Ocarina of Time (USA) (Rev 1) [!]" -> "Legend of Zelda - Ocarina of Time". */
        fun cleanTitle(name: String): String = name
            .replace(Regex("""[\(\[][^\)\]]*[\)\]]"""), " ")
            .replace(Regex(""",\s*The\b"""), "")
            .replace('_', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()

        /** A picked document's file path, when its provider exposes one (internal storage, SD card, raw: ids). */
        fun documentToPath(uri: Uri): String? = runCatching {
            val id = DocumentsContract.getDocumentId(uri)
            when {
                id.startsWith("raw:") -> id.removePrefix("raw:")
                uri.authority == "com.android.externalstorage.documents" -> {
                    val vol = id.substringBefore(':')
                    val rel = id.substringAfter(':', "")
                    val base = if (vol == "primary") Environment.getExternalStorageDirectory().path else "/storage/$vol"
                    File(base, rel).path
                }
                else -> null
            }
        }.getOrNull()

        /** primary:Games/N64 -> /storage/emulated/0/Games/N64; 1234-ABCD:Roms -> /storage/1234-ABCD/Roms. */
        fun treeToPath(tree: Uri): String? = runCatching {
            val id = DocumentsContract.getTreeDocumentId(tree)
            val vol = id.substringBefore(':')
            val rel = id.substringAfter(':', "")
            val base = if (vol == "primary") Environment.getExternalStorageDirectory().path else "/storage/$vol"
            File(base, rel).path
        }.getOrNull()

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
        private fun sha1Hex(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b).toHex()
    }
}
