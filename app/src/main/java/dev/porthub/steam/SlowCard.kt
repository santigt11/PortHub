package dev.porthub.steam

import android.os.Environment
import android.os.ParcelFileDescriptor
import android.system.Os
import dev.porthub.diagnostics.Log
import `in`.dragonbra.javasteam.types.ChunkData
import `in`.dragonbra.javasteam.types.FileData
import okio.FileHandle
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Limits how fast Steam downloads write to an SD card. JavaSteam 1.8.0 makes up to 50 files their full size at once,
 * and an exFAT card writes every one of those bytes as a zero. With Kingdoms of Amalur's 39 GB of archives on an AYN
 * Thor, the download stopped when Android's system process hung and restarted.
 *
 * While a download to a card runs, a new file grows as its chunks arrive instead. They are sorted to come in
 * order, give or take the few downloading at once, so hardly anything is written twice. Writes take turns, reach the card every [PIECE]
 * bytes, and then leave it free for a while that grows with how slow it is. The build points DepotDownloader's calls here (PacedWrites in
 * build.gradle.kts).
 */
object SlowCard {
    private class Session(val dir: String, val onWork: (Long) -> Unit) {
        @Volatile var open = true
    }

    private val sessions = CopyOnWriteArrayList<Session>()
    private val turn = Any()
    private var unflushed = 0L

    fun isCard(dir: File): Boolean = runCatching { Environment.isExternalStorageRemovable(dir) }.getOrDefault(false)

    /** Limits writes until closed. [onWork] gets the size made so far of the file being prepared. */
    fun limit(dir: File, onWork: (Long) -> Unit): AutoCloseable {
        val session = Session(dir.path.trimEnd('/') + "/", onWork)
        sessions += session
        return AutoCloseable { session.open = false; sessions -= session }
    }

    /** Removes the empty files a stopped download left in [dir]: JavaSteam makes them again. */
    fun prepare(dir: File) = dir.walkBottomUp().filter { it.isFile && it.length() == 0L }.forEach { it.delete() }

    /** Steam lists a file's chunks in no order. */
    @JvmStatic
    fun chunksOf(file: FileData): List<ChunkData> = if (sessions.isEmpty()) file.chunks else file.chunks.sortedBy { it.offset }

    @JvmStatic
    fun setLength(file: RandomAccessFile, length: Long) {
        val session = if (sessions.isEmpty()) null else pathOf(file)?.let { path -> sessions.firstOrNull { path.startsWith(it.dir) } }
        if (session == null) return file.setLength(length)
        // JavaSteam reads all of a file that was there before, so one cut short needs its full size first.
        // A new one is empty, and [prepare] sees to it that empty ones are new.
        if (file.length() > 0) fill(file, length) { made ->
            // Stopping a download can't interrupt this thread, so it has to look.
            if (!session.open) throw IOException("The download was stopped")
            session.onWork(made)
        }
    }

    @JvmStatic
    fun write(handle: FileHandle, offset: Long, bytes: ByteArray, from: Int, count: Int) {
        if (sessions.isEmpty()) return handle.write(offset, bytes, from, count)
        synchronized(turn) {
            // A chunk ahead of its turn: left to the card, the gap would be filled in one go, however big.
            var end = handle.size()
            while (end < offset) {
                val gap = minOf(offset - end, PIECE.toLong()).toInt()
                put(handle, end, ByteArray(gap), 0, gap)
                end += gap
            }
            put(handle, offset, bytes, from, count)
        }
    }

    private fun put(handle: FileHandle, offset: Long, bytes: ByteArray, from: Int, count: Int) {
        handle.write(offset, bytes, from, count)
        unflushed += count
        if (unflushed >= PIECE) {
            unflushed = 0
            rested { handle.flush() }
        }
    }

    /** Makes [file] [length] bytes long, with zeros for what it lacks, one piece at a time. */
    internal fun fill(file: RandomAccessFile, length: Long, onPiece: (Long) -> Unit) {
        var at = file.length()
        if (at >= length) return file.setLength(length)
        val zeros = ByteArray(minOf(PIECE.toLong(), length - at).toInt())
        while (at < length) {
            onPiece(at)
            val count = minOf(zeros.size.toLong(), length - at).toInt()
            synchronized(turn) {
                rested {
                    file.seek(at)
                    file.write(zeros, 0, count)
                    file.fd.sync()
                }
            }
            at += count
        }
    }

    /** Runs [work], then waits a quarter of the time it took (at most a second) so other apps get to the card. */
    private inline fun rested(work: () -> Unit) {
        val start = System.nanoTime()
        work()
        Thread.sleep(((System.nanoTime() - start) / 4_000_000).coerceAtMost(1_000))
    }

    private fun pathOf(file: RandomAccessFile): String? = try {
        ParcelFileDescriptor.dup(file.fd).use { Os.readlink("/proc/self/fd/${it.fd}") }
    } catch (e: Exception) {
        Log.w("SlowCard", "no path for an open file", e)
        null
    }

    private const val PIECE = 8 shl 20
}
