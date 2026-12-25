package dev.porthub.builds

import dev.porthub.store.Store
import java.io.InputStream
import java.security.MessageDigest

/** Part of a file, for a store that lists the MD5 of each part rather than of the whole. */
data class Piece(val size: Long, val md5: String)

/** One file as a store shipped it. Null [sha1] and [pieces]: it lists no checksum. A [sha1] may be only the start of one. */
data class Original(val size: Long, val sha1: String? = null, val pieces: List<Piece>? = null) {
    val checkable get() = sha1 != null || pieces != null
}

/**
 * The files of a build as [store] shipped them, by path in lower case. [version] is null when the store doesn't name it, and for
 * PortHub's own list, which holds every version it has seen of each file ([many]).
 */
class OriginalList(val store: Store, val version: String?, val files: Map<String, List<Original>>, val many: Boolean = false)

/**
 * How a copy compares with what a store shipped. [version] is set when all of it is from that one. [changed] and [added] are paths.
 * It says whether files are the original ones, not whether others are harmful.
 */
data class Comparison(val store: Store, val version: String?, val checked: Int, val changed: List<String>, val added: List<String>) {
    val same get() = changed.isEmpty() && added.isEmpty()
}

/** Compares a copy of a game with the stores' own lists of files. A file is an original when any version ever had it in that place. */
object Originals {
    /** Files a game rewrites as it's played, or that an installer adds. */
    private val SETTINGS = setOf("ini", "cfg", "log", "inf", "tmp", "bak")
    /** Files that hold code: one of these that no store shipped is worth telling about. */
    private val CODE = setOf("exe", "dll", "so", "jar", "dylib", "bat", "cmd", "ps1", "vbs", "scr", "com", "msi")
    private val INSTALLER = Regex("""(?:.*/)?(?:unins\d*\.(?:exe|dat|msg)|goggame-.*|goglog\.ini|gfw_high\.ico|webcache\.zip|steam_appid\.txt)|__support/.*|(?:.*/)?_commonredist/.*""")

    /** Reads PortHub's own list: see tools/originals.py. */
    fun parse(text: String): OriginalList = OriginalList(
        Store.STEAM, null,
        text.lineSequence().filter { it.isNotEmpty() && it[0] != '#' && '\t' in it }.associate { line ->
            line.substringBefore('\t').lowercase() to line.substringAfter('\t').split(',').map { Original(it.substringBefore(':').toLong(), it.substringAfter(':')) }
        },
        many = true,
    )

    /**
     * Compares [files], path to size, with [lists]. [open] opens one, and [step] hears how many bytes were read. Null when the lists
     * don't cover this copy, so nothing can be said.
     */
    fun compare(files: Map<String, Long>, lists: List<OriginalList>, open: (String) -> InputStream, step: (Long) -> Unit = {}, log: (String) -> Unit = {}): Comparison? {
        val wanted = files.keys.filter { p -> p.substringAfterLast('.', "").lowercase() !in SETTINGS && !INSTALLER.matches(p.lowercase()) }
        // A store may have the whole game some folders deeper than the player's copy.
        val placed = lists.map { list -> list to folderOf(list, wanted) }.filter { (list, folder) -> wanted.any { list.files.containsKey(folder + it.lowercase()) } }
        fun known(path: String) = placed.mapNotNull { (list, folder) -> list.files[folder + path.lowercase()]?.let { list to it } }
        val listed = wanted.filter { known(it).isNotEmpty() }
        if (listed.isEmpty() || listed.size * 2 < wanted.size) return null

        val hits = HashMap<OriginalList, Int>()
        val changed = ArrayList<String>()
        var checked = 0
        for (path in listed) {
            val size = files.getValue(path)
            val all = known(path)
            if (all.none { (_, o) -> o.any { it.checkable } }) { step(size); continue }
            val same = all.map { (list, o) -> list to o.filter { it.size == size && it.checkable } }.filter { it.second.isNotEmpty() }
            val right = if (same.isEmpty()) emptySet() else open(path).use { matching(it, same.flatMap { s -> s.second }.toSet(), step) }
            if (same.isEmpty()) step(size)
            checked++
            val from = same.filter { (_, o) -> o.any(right::contains) }.map { it.first }
            if (from.isEmpty()) changed += path
            from.forEach { hits[it] = (hits[it] ?: 0) + 1 }
        }
        log(lists.joinToString { l -> "${l.store.label}${if (l.many) " (PortHub's list)" else ""} ${l.version.orEmpty()}: ${hits[l] ?: 0} of $checked, ${l.files.size} listed" })
        if (checked == 0) return null
        val added = (wanted - listed.toSet()).filter { it.substringAfterLast('.', "").lowercase() in CODE }
        // The first of the best, and the lists come newest first. A store's own named version says more than PortHub's list.
        val best = placed.map { it.first }.sortedWith(compareByDescending<OriginalList> { hits[it] ?: 0 }.thenBy { it.many }).first()
        return Comparison(best.store, best.version.takeIf { hits[best] == checked }, checked, changed, added)
    }

    /** The folder in [list], with its slash, that [paths] are in. */
    private fun folderOf(list: OriginalList, paths: List<String>): String {
        val some = paths.sortedBy { it.length }.takeLast(3) + paths.take(3)
        val folders = some.flatMapTo(linkedSetOf("")) { p ->
            val end = "/" + p.lowercase()
            list.files.keys.filter { it.endsWith(end) }.map { it.dropLast(end.length - 1) }
        }
        return folders.maxByOrNull { f -> paths.count { list.files.containsKey(f + it.lowercase()) } }.orEmpty()
    }

    /** Which of [options] [input] is, read once. */
    private fun matching(input: InputStream, options: Set<Original>, step: (Long) -> Unit): Set<Original> {
        val sha = if (options.any { it.sha1 != null }) MessageDigest.getInstance("SHA-1") else null
        val layouts = options.mapNotNull { o -> o.pieces?.map { it.size } }.distinct().map(::Pieces)
        val buf = ByteArray(1 shl 18)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            sha?.update(buf, 0, n)
            layouts.forEach { it.update(buf, n) }
            step(n.toLong())
        }
        val sha1 = sha?.digest()?.hex()
        return options.filterTo(HashSet()) { o ->
            o.sha1 != null && sha1!!.startsWith(o.sha1.lowercase()) || o.pieces != null && layouts.any { l -> l.sizes == o.pieces.map { it.size } && l.done() == o.pieces.map { it.md5.lowercase() } }
        }
    }

    /** The MD5 of each part of a file cut into [sizes]. */
    private class Pieces(val sizes: List<Long>) {
        private val md = MessageDigest.getInstance("MD5")
        private val out = ArrayList<String>()
        private var left = sizes.firstOrNull() ?: 0
        fun update(buf: ByteArray, n: Int) {
            var at = 0
            while (at < n && out.size < sizes.size) {
                val take = minOf(left, (n - at).toLong()).toInt()
                md.update(buf, at, take)
                at += take
                left -= take
                if (left == 0L) { out += md.digest().hex(); left = sizes.getOrElse(out.size) { 0 } }
            }
        }
        fun done(): List<String> = out
    }
}
