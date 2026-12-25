package dev.porthub.work

import java.io.File
import java.io.IOException

/** It won't fit once the game also has to be put in place. The player may know better, so this one is a question. */
class TightSpace(message: String) : IOException(message)

/**
 * Checks that a download fits before it starts. A running download hasn't used all its space yet, so what it still needs
 * is kept apart ([left]) and not given to the next one.
 */
class Space(
    private val free: (File) -> Long = { it.usableSpace },
    /** Two folders on the same storage have the same number. */
    private val volume: (File) -> Long = { it.totalSpace },
) {
    private class Promise(val volume: Long, val bytes: Long) { @Volatile var left = bytes }

    private val promises = HashMap<String, Promise>()

    /** What's free where [dir] is, without what the downloads other than [key] still need. */
    @Synchronized fun freeFor(key: String, dir: File): Long {
        val here = volume(dir)
        return free(dir) - promises.filter { (k, p) -> k != key && p.volume == here }.values.sumOf { it.left }
    }

    /**
     * Keeps [bytes] for [key] in [dir], or says why it can't. [later]: what putting the game in place takes afterwards, in
     * [target]; null [target] when it takes nothing or the player said to go on.
     */
    @Synchronized fun claim(key: String, name: String, dir: File, bytes: Long, later: Long = 0, target: File? = null) {
        val free = freeFor(key, dir)
        if (bytes > 0 && bytes + MARGIN > free) throw IOException(
            "Not enough free storage: $name needs ${size(bytes)} more to download, and ${size(free)} is free" +
                (if (promises.keys.any { it != key }) " after what's downloading now" else "") + ". Free up some space and try again. What's downloaded is kept.",
        )
        if (target != null && later > 0) {
            val same = volume(target) == volume(dir)
            val room = freeFor(key, target)
            val need = later + if (same) bytes else 0
            if (need + MARGIN > room) throw TightSpace(
                "$name needs about ${size(need)} of internal storage" + (if (same) ": ${size(bytes)} to download and ${size(later)} to put it in place" else " to put it in place") +
                    ". ${size(room)} is free.",
            )
        }
        promises[key] = Promise(volume(dir), bytes)
    }

    /** [done]: how much of the download is here, 0..1. */
    @Synchronized fun progress(key: String, done: Float) { promises[key]?.let { it.left = (it.bytes * (1 - done.coerceIn(0f, 1f)).toDouble()).toLong() } }

    @Synchronized fun release(key: String) { promises.remove(key) }

    companion object {
        /** Android gets slow and closes apps when its storage is nearly full. */
        const val MARGIN = 256L shl 20

        fun size(bytes: Long): String = bytes.coerceAtLeast(0).let {
            if (it >= 1L shl 30) "%.1f GB".format(java.util.Locale.US, it / (1L shl 30).toDouble()) else "${it shr 20} MB"
        }

        /** Space [files] take in [dir]. A file set to its full length before its data arrives counts by what was written. */
        fun taken(dir: File, files: Iterable<String>): Long = files.sumOf { path ->
            val f = File(dir, path)
            if (!f.isFile) 0L else runCatching { android.system.Os.stat(f.path).let { minOf(it.st_blocks * 512, it.st_size) } }.getOrElse { f.length() }
        }
    }
}
