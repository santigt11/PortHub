package dev.porthub.store

import java.io.File

/** What a game's files are for. In the order they're listed. */
enum class StorageKind(val label: String) {
    APP("App"), PREVIOUS("Previous version"), DOWNLOAD("Download"), FILES("Game files"), SAVES("Saves, backups and mods"),
}

/** What one game takes, by [StorageKind]. [key]: its library entry; null when it isn't in the library now. */
class GameUse(val key: String?, val name: String, val bytes: Map<StorageKind, Long>) {
    fun with(kind: StorageKind, more: Long) = GameUse(key, name, bytes + (kind to (bytes[kind] ?: 0) + more))
    val total: Long get() = bytes.values.sum()
}

/** What PortHub keeps that isn't one game's. */
enum class SharedKind(val label: String, val about: String) {
    TOOLS("Build tools", "What PortHub builds game apps with. Downloaded again when a build needs them"),
    TEMPORARY("Temporary files", "Left over from builds and downloads"),
    DRIVERS("Graphics drivers", "Removed one by one, in Graphics drivers"),
    IMPORTED("Imported console files", "Backups and system files you added"),
    OWN("PortHub's own data", "Settings, library, pictures and logs"),
}

/** [done]: false while some downloads haven't been measured yet. */
class StorageUse(val games: List<GameUse>, val shared: Map<SharedKind, Long>, val done: Boolean = true) {
    val total: Long get() = games.sumOf { it.total } + shared.values.sum()
}

object Measure {
    /** Names in a game's PortHub folder that hold the player's own things. */
    private val OWN = setOf("saves", "save backups", "save exports", "steam cloud", "mods", "mods (off)")

    /** Space files take. An unfinished download's files have their full length before their data arrives, so blocks count. */
    fun size(f: File): Long = runCatching { android.system.Os.stat(f.path).let { it.st_blocks * 512 } }.getOrElse { f.length() }

    /** The space under [root]; 0 when it isn't there. */
    fun of(root: File, size: (File) -> Long = ::size): Long = root.walkTopDown().filter { it.isFile }.sumOf(size)

    /**
     * Splits what's under [root], a game's folder in shared storage, into game files and saves. [saves]: where the port keeps
     * them, if not in one of the usual folders. Some ports save among the game's own files: [saves] at or above [root] says
     * nothing about which are which, so those count as game files.
     */
    fun folder(root: File, saves: List<File> = emptyList(), size: (File) -> Long = ::size): Map<StorageKind, Long> {
        val inside = saves.filter { it.startsWith(root) && it != root }
        val out = HashMap<StorageKind, Long>()
        for (f in root.walkTopDown()) {
            if (!f.isFile) continue
            val top = f.relativeTo(root).invariantSeparatorsPath.substringBefore('/').lowercase()
            val own = (top in OWN && f.parentFile != root) || inside.any { f.startsWith(it) }
            out.merge(if (own) StorageKind.SAVES else StorageKind.FILES, size(f), Long::plus)
        }
        return out
    }
}
