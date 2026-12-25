package dev.porthub.store

import android.content.Context
import android.os.Environment
import dev.porthub.builds.BuildRecord
import dev.porthub.builds.BuildRequest
import dev.porthub.builds.Platform
import dev.porthub.builds.StoreBuild
import dev.porthub.builds.StoreProductRef
import kotlinx.serialization.Serializable
import java.io.File

/** Where a game comes from. [BACKUP] is the user's own ROM / console dumps, not a shop. */
enum class Store(val label: String) {
    STEAM("Steam"), GOG("GOG"), EPIC("Epic"), BACKUP("Consoles");

    /** The systems whose builds PortHub can download from a store other than Steam; null: no such limit is known. */
    val platforms: Set<Platform>? get() = when (this) {
        GOG -> setOf(Platform.WINDOWS, Platform.LINUX)
        EPIC -> setOf(Platform.WINDOWS)
        STEAM, BACKUP -> null
    }
}

/** One owned game from any store. [id] is the store's own id (Steam app id, GOG product id, Epic app name). */
@Serializable
data class LibraryGame(
    val store: Store,
    val id: String,
    val name: String,
    val imageUrl: String? = null,
    /** Store-specific extras (Steam branches, Epic namespace/catalog item id, …). */
    val meta: Map<String, String> = emptyMap(),
) {
    val key: String get() = "${store.name}:$id"
    val product: StoreProductRef get() = StoreProductRef(store, id, meta["namespace"], meta["catalogItemId"])
    val steamAppId: Int? get() = if (store == Store.STEAM) id.toIntOrNull() else null
    /** A supported console port the user hasn't added a backup for yet (see Backups.placeholders). */
    val isPlaceholder: Boolean get() = meta["placeholder"] == "true"
    /** A game PortHub has an installer for that isn't in the player's libraries (shown greyed out, see Services.unowned). */
    val isUnowned: Boolean get() = meta["unowned"] == "true"
    /** In no library, but the player chose their own folder or zip of it. */
    val isFromFiles: Boolean get() = isUnowned && meta["files"] == "true"
    /** The player's own game, from a library or from their files. */
    val isMine: Boolean get() = !isUnowned || isFromFiles
    /** Card badge: the store, the console for backups, or the player's own files. */
    val badge: String get() = if (isFromFiles) "Your files" else if (store == Store.BACKUP) Systems.label(meta["system"]) else store.label
    val branches: List<String> get() = meta["branches"]?.split(',')?.filter { it.isNotBlank() }.orEmpty()
}

/** Where a game's downloaded files live, and whether the last download finished. */
class GameFiles(private val context: Context) {
    private val prefs = context.getSharedPreferences("game_files", Context.MODE_PRIVATE)
    private val records = BuildRecords(File(context.filesDir, "builds"))

    fun dir(game: LibraryGame): File {
        val relative = "${game.store.name.lowercase()}/${game.id}"
        // Keep an existing Hades fallback download addressable if external storage reappears.
        if (game.steamAppId == 1145360) {
            val internal = File(context.filesDir, relative)
            if (internal.isDirectory) return internal
        }
        val internal = File(context.getExternalFilesDir(null) ?: context.filesDir, relative)
        return if (onCard(game, internal)) card()?.let { File(it, relative) } ?: internal else internal
    }

    /** Hades' own app reads its download through a provider that only covers internal storage. */
    private fun onCard(game: LibraryGame, internal: File) = game.steamAppId != 1145360 &&
        usesCard(prefs.getString("home_${game.key}", null), downloadsOnCard) { internal.exists() }

    /** PortHub's folder on the SD card; null when there's no card, or it isn't ready. */
    fun card(): File? = context.getExternalFilesDirs(null).drop(1).filterNotNull()
        .firstOrNull { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }

    /** Put new downloads on the SD card when there is one (Accounts screen switch). Games already downloaded stay put. */
    var downloadsOnCard: Boolean
        get() = prefs.getBoolean("downloads_on_card", false)
        set(value) = prefs.edit().putBoolean("downloads_on_card", value).apply()

    /**
     * Fixes where this game's download lives, before any of it is written, and returns the folder. A download whose
     * card is gone starts again in internal storage; if that card comes back, its old copy is deleted here.
     * [manyFiles]: a game the card is too slow for ([dev.porthub.ports.DataSpec.manyFiles]).
     */
    fun settle(game: LibraryGame, manyFiles: Boolean = false): File {
        if (avoidsCard(manyFiles, isDownloaded(game), context.filesDir.usableSpace)) prefs.edit().putString("home_${game.key}", INTERNAL).apply()
        val dir = dir(game)
        val card = card()
        val onCard = card != null && dir.startsWith(card)
        if (card != null && !onCard) File(card, "${game.store.name.lowercase()}/${game.id}").deleteRecursively()
        prefs.edit().putString("home_${game.key}", if (onCard) CARD else INTERNAL).apply()
        return dir
    }

    /** Every game folder in the places downloads go to, whether or not the game is in the library. */
    fun stores(): List<File> = listOfNotNull(context.filesDir, context.getExternalFilesDir(null), card())
        .flatMap { root -> Store.entries.map { File(root, it.name.lowercase()) } }.flatMap { it.listFiles().orEmpty().toList() }.filter { it.isDirectory }

    fun isDownloaded(game: LibraryGame) = prefs.getBoolean("done_${game.key}", false) && dir(game).exists()
    fun downloadedBranch(game: LibraryGame): String? = prefs.getString("branch_${game.key}", null)

    /** Which build the finished download is. Null for downloads made by versions that didn't keep this, until they're checked. */
    fun record(game: LibraryGame): BuildRecord? = if (isDownloaded(game)) records.read(game.key) else null

    /** The finished download can serve [request], as far as the records say. */
    fun isDownloadedFor(game: LibraryGame, request: BuildRequest): Boolean = isDownloaded(game) &&
        (record(game)?.let { it.request.selection == request.selection }
            ?: (game.store != Store.STEAM || downloadedBranch(game) == request.branch))

    fun markStarted(game: LibraryGame) {
        prefs.edit().putBoolean("done_${game.key}", false).apply()
        records.write(game.key, null)
    }

    /** The record is written before the flag, so a finished download never has an older build's record. */
    fun markDone(game: LibraryGame, branch: String? = null, record: BuildRecord? = null) {
        records.write(game.key, record)
        prefs.edit().putBoolean("done_${game.key}", true).putString("branch_${game.key}", branch).apply()
    }

    /** Whether the last download had the code [recipe] was tested with ([dev.porthub.builds.BuildCheck.tested]); null: not known. */
    fun tested(game: LibraryGame, recipe: String): Boolean? = prefs.getString("tested_${game.key}_$recipe", null)?.substringAfter(' ')?.toBooleanStrictOrNull()

    /** [tested], worked out by [check] unless [record]'s files were looked at before. */
    fun tested(game: LibraryGame, recipe: String, record: BuildRecord, check: () -> Boolean?): Boolean? {
        val kept = prefs.getString("tested_${game.key}_$recipe", null)
        if (kept != null && kept.substringBefore(' ') == record.fingerprint) return kept.substringAfter(' ').toBooleanStrictOrNull()
        return check().also { prefs.edit().putString("tested_${game.key}_$recipe", "${record.fingerprint} $it").apply() }
    }

    /** The build last copied in full to [target], a folder in shared storage. Null: none, or before PortHub kept this. */
    fun placedBuild(target: String): BuildRecord? = records.read("placed:$target")

    /** The build being copied to [target] now, or when the last copy was interrupted. */
    fun placing(target: String): String? = prefs.getString("placing_$target", null)

    fun markPlacing(target: String, record: BuildRecord) = prefs.edit().putString("placing_$target", record.fingerprint).apply()
    fun markPlacedBuild(target: String, record: BuildRecord) {
        records.write("placed:$target", record)
        prefs.edit().remove("placing_$target").apply()
    }

    fun delete(game: LibraryGame) {
        dir(game).deleteRecursively()
        records.write(game.key, null)
        prefs.edit().remove("done_${game.key}").remove("branch_${game.key}").remove("kept_${game.key}")
            .remove("home_${game.key}").apply()
    }

    /** A port's copy of the game files was made from this download, so playing no longer needs it. */
    fun markPlaced(game: LibraryGame) = prefs.edit().putBoolean("placed_${game.key}", true).apply()
    fun isPlaced(game: LibraryGame) = prefs.getBoolean("placed_${game.key}", false)

    /** The player chose to keep the download after setup (no more offers to delete it). */
    fun keep(game: LibraryGame) = prefs.edit().putBoolean("kept_${game.key}", true).apply()
    fun isKept(game: LibraryGame) = prefs.getBoolean("kept_${game.key}", false)

    /** Delete each download as soon as setup has copied the files into place (Accounts screen switch). */
    var deleteAfterSetup: Boolean
        get() = prefs.getBoolean("delete_after_setup", false)
        set(value) = prefs.edit().putBoolean("delete_after_setup", value).apply()

    /** Size of a game's download on disk. Walks the folder: call it off the main thread. */
    /**
     * Space the download takes on the device. Steam downloads set each file to its full length before its chunks
     * arrive, so an unfinished one is counted by the blocks actually written, not by file lengths.
     */
    fun sizeBytes(game: LibraryGame): Long =
        dir(game).walkTopDown().filter { it.isFile }.sumOf { f ->
            runCatching { android.system.Os.stat(f.path).st_blocks * 512 }.getOrElse { f.length() }
        }

    companion object {
        private const val CARD = "card"
        private const val INTERNAL = "internal"

        /** [home]: where the download was put. Null before one starts, and for downloads older than the card choice. */
        fun usesCard(home: String?, preferCard: Boolean, inInternal: () -> Boolean): Boolean =
            if (home != null) home == CARD else preferCard && !inInternal()

        /** A finished download stays where it is, and internal storage that's nearly full isn't filled up. */
        fun avoidsCard(manyFiles: Boolean, downloaded: Boolean, internalFree: Long): Boolean = manyFiles && !downloaded && internalFree >= MANY_FILES_ROOM
        const val MANY_FILES_ROOM = 4L shl 30
    }
}

/** Downloads a game's files into [GameFiles.dir]. Throws on failure. */
interface StoreDownloader {
    /** The systems whose builds this store's downloader can get. */
    val platforms: Set<Platform>

    /** Names the signed-in account ([dev.porthub.builds.accountKey]); null when not signed in or not known yet. */
    val account: String?

    /**
     * Fetches the newest build that answers [request], re-checks files already in [dir], and says which build it is. [onSize]
     * gets the game's size and how much of it isn't in [dir] yet, before anything is written; it throws when that won't fit.
     */
    suspend fun download(game: LibraryGame, request: BuildRequest, dir: File, onSize: (total: Long, missing: Long) -> Unit, onProgress: (Float, String) -> Unit): StoreBuild
}

/** One JSON file per [BuildRecord]. Read once, then kept in memory: the game page asks on every redraw. */
class BuildRecords(private val dir: File) {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<BuildRecord>>()

    private fun file(key: String) = File(dir, java.net.URLEncoder.encode(key, "UTF-8") + ".json")

    /** Null when there's none or it can't be read; the files it described are then checked again. */
    fun read(key: String): BuildRecord? = cache.getOrPut(key) {
        java.util.Optional.ofNullable(
            runCatching { RecordJson.decodeFromString(BuildRecord.serializer(), file(key).readText()) }.getOrNull()
                ?.takeIf { it.schema == 1 },
        )
    }.orElse(null)

    fun write(key: String, record: BuildRecord?) {
        val f = file(key)
        if (record == null) f.delete() else {
            dir.mkdirs()
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(RecordJson.encodeToString(BuildRecord.serializer(), record))
            if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "Couldn't save the download's record" } }
        }
        cache[key] = java.util.Optional.ofNullable(record)
    }

    private companion object {
        val RecordJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    }
}

/** Progress text shared by the downloaders: "412 MB · 5.8 MB/s". */
class SpeedMeter {
    private val started = System.currentTimeMillis()
    private var lastEmit = 0L

    fun shouldEmit(force: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (!force && now - lastEmit < 250) return false
        lastEmit = now
        return true
    }

    fun line(bytes: Long): String {
        val mb = bytes / 1_048_576.0
        val secs = (System.currentTimeMillis() - started) / 1000.0
        return "%.0f MB · %.1f MB/s".format(mb, if (secs > 0) mb / secs else 0.0)
    }
}
