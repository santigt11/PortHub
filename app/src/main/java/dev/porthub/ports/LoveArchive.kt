package dev.porthub.ports

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * LÖVE games on Windows ship "fused": love.exe with the game's .love (a ZIP) appended. This pulls that ZIP out
 * into a plain game.love that LÖVE for Android opens, on the device, from the user's own copy. [LoveSpec.patches]
 * edit small text files on the way (e.g. turning off a Steam-only layer) and [LoveSpec.drop] leaves out
 * Windows-only files.
 */
object LoveArchive {
    /** Media that is already compressed: stored as is, which is much faster on a phone than deflating it again. */
    private val STORED = setOf("ogg", "mp3", "wav", "flac", "png", "jpg", "jpeg", "webp", "ttf", "otf", "zip")

    /** Byte offset where the appended ZIP starts inside [exe] (0 for a plain .love). */
    fun zipStart(exe: File): Long = RandomAccessFile(exe, "r").use { raf ->
        val len = raf.length()
        val tail = minOf(len, 65_557L)
        val buf = ByteArray(tail.toInt())
        raf.seek(len - tail)
        raf.readFully(buf)
        // End-of-central-directory record: signature, then (at +12) the directory's size and (at +16) its offset.
        for (i in buf.size - 22 downTo 0) {
            if (buf[i] == 0x50.toByte() && buf[i + 1] == 0x4b.toByte() && buf[i + 2] == 0x05.toByte() && buf[i + 3] == 0x06.toByte()) {
                val eocd = len - tail + i
                val cdSize = le32(buf, i + 12)
                val cdOffset = le32(buf, i + 16)
                val start = eocd - cdSize - cdOffset
                if (start < 0) throw IOException("${exe.name}: broken archive")
                return start
            }
        }
        throw IOException("${exe.name} doesn't contain a LÖVE game")
    }

    /** Writes [out] from the game inside [exe], applying [spec]'s patches and drops. Returns the files written. */
    fun extract(exe: File, out: File, spec: LoveSpec, onProgress: (Float) -> Unit = {}): Int {
        val start = zipStart(exe)
        val total = (exe.length() - start).coerceAtLeast(1)
        val tmp = File(out.path + ".part")
        out.parentFile?.mkdirs()
        var written = 0
        var patched = 0
        val counter = CountingStream(FileInputStream(exe).also { skipFully(it, start) })
        ZipInputStream(BufferedInputStream(counter, 1 shl 16)).use { zin ->
            ZipOutputStream(tmp.outputStream().buffered(1 shl 16)).use { zout ->
                zout.setLevel(Deflater.BEST_SPEED)
                while (true) {
                    val e = zin.nextEntry ?: break
                    val name = e.name.replace('\\', '/')
                    if (e.isDirectory || spec.drop.any { name.startsWith(it) }) continue
                    var data = zin.readBytes()
                    if (spec.glslEs.any { name.startsWith(it) }) {
                        data = GlslEs.fix(data.toString(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
                    }
                    spec.patches[name]?.let { edits ->
                        var text = data.toString(Charsets.UTF_8)
                        for (edit in edits) {
                            if (edit.size == 2 && edit[0] in text) {
                                text = text.replace(edit[0], edit[1]); patched++
                            }
                        }
                        data = text.toByteArray(Charsets.UTF_8)
                    }
                    val entry = ZipEntry(name)
                    if (name.substringAfterLast('.', "").lowercase() in STORED) {
                        entry.method = ZipEntry.STORED
                        entry.size = data.size.toLong()
                        entry.compressedSize = data.size.toLong()
                        entry.crc = CRC32().apply { update(data) }.value
                    }
                    zout.putNextEntry(entry)
                    zout.write(data)
                    zout.closeEntry()
                    written++
                    onProgress(counter.count.toFloat() / total)
                }
            }
        }
        if (written == 0) { tmp.delete(); throw IOException("${exe.name}: no game files found") }
        val wanted = spec.patches.values.sumOf { it.size }
        if (patched < wanted) Log.w("LoveArchive", "${exe.name}: applied $patched of $wanted patches")
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) throw IOException("Couldn't write $out")
        return written
    }

    private fun le32(b: ByteArray, i: Int): Long =
        (b[i].toLong() and 0xff) or ((b[i + 1].toLong() and 0xff) shl 8) or
            ((b[i + 2].toLong() and 0xff) shl 16) or ((b[i + 3].toLong() and 0xff) shl 24)

    private fun skipFully(input: FileInputStream, n: Long) {
        var left = n
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) throw IOException("couldn't seek to the game data")
            left -= skipped
        }
    }

    private class CountingStream(private val inner: java.io.InputStream) : java.io.FilterInputStream(inner) {
        var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }

    /** Logging that also works in plain JVM unit tests. */
    private object Log {
        fun w(tag: String, msg: String) = runCatching { dev.porthub.diagnostics.Log.w(tag, msg) }.getOrElse { System.err.println("$tag: $msg") }
    }
}
