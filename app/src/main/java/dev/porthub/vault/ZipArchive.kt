package dev.porthub.vault

import dev.porthub.builds.BuildPaths
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Reads the player's own zip where it is. Android's ZipFile only opens a path, which a file from the file picker doesn't
 * have, and a game's zip is too big to copy just to look into it. Reads zips over 4 GB, stored and deflated.
 */
class ZipArchive(private val channel: FileChannel) : Closeable {
    class Entry(val path: String, val size: Long, val crc: Long, internal val packed: Long, internal val method: Int, internal val at: Long, internal val locked: Boolean)

    val entries: List<Entry> = readList()

    /** The contents of [entry]. Reading it to the end fails when they aren't what the zip says they are. */
    fun open(entry: Entry): InputStream {
        if (entry.locked) throw IOException("The zip has a password. Unpack it first, then choose the folder.")
        val head = read(entry.at, 30)
        if (head.getInt(0) != 0x04034B50) throw damaged()
        val start = entry.at + 30 + head.u16(26) + head.u16(28)
        val raw = Range(start, entry.packed, padded = entry.method == DEFLATED)
        return Checked(
            when (entry.method) {
                STORED -> raw
                DEFLATED -> object : InflaterInputStream(raw, Inflater(true), 1 shl 16) {
                    override fun close() { super.close(); inf.end() }
                }
                else -> throw IOException("The zip packs ${entry.path} in a way PortHub can't read. Unpack it first, then choose the folder.")
            },
            entry,
        )
    }

    override fun close() = channel.close()

    /** The zip's own list of its files, which is at its end. */
    private fun readList(): List<Entry> {
        val length = channel.size()
        // The end mark may be followed by a comment of up to 64 KB.
        val tail = minOf(length, 22L + 0xFFFF).toInt()
        val end = read(length - tail, tail)
        val mark = (tail - 22 downTo 0).firstOrNull { end.getInt(it) == 0x06054B50 && it + 22 + end.u16(it + 20) <= tail } ?: throw notZip()
        var count = end.u16(mark + 10).toLong()
        var size = end.u32(mark + 12)
        var at = end.u32(mark + 16)
        if (count == 0xFFFFL || size == MAX32 || at == MAX32) {
            val here = length - tail + mark - 20
            val locator = if (here >= 0) read(here, 20) else throw notZip()
            if (locator.getInt(0) == 0x07064B50) {
                val big = read(locator.getLong(8), 56)
                if (big.getInt(0) != 0x06064B50) throw damaged()
                count = big.getLong(32); size = big.getLong(40); at = big.getLong(48)
            }
        }
        if (count > LocalCheck.MAX_FILES) throw IOException("The zip has too many files to be one game.")
        // Each file takes at least 46 bytes of the list. The large form's numbers can be anything up to a negative one.
        if (count < 0 || size !in 0..MAX_LIST || count * 46 > size || at !in 0..length - size) throw damaged()
        val list = read(at, size.toInt())
        val found = ArrayList<Entry>()
        val paths = HashMap<String, Entry>()
        var p = 0
        repeat(count.toInt()) {
            if (p + 46 > list.limit() || list.getInt(p) != 0x02014B50) throw damaged()
            val flags = list.u16(p + 8)
            val nameSize = list.u16(p + 28)
            val extraSize = list.u16(p + 30)
            val next = p + 46 + nameSize + extraSize + list.u16(p + 32)
            if (next > list.limit()) throw damaged()
            val bytes = ByteArray(nameSize) { i -> list.get(p + 46 + i) }
            var unpacked = list.u32(p + 24)
            var packed = list.u32(p + 20)
            var offset = list.u32(p + 42)
            // Sizes over 4 GB are in an extra field, only those that didn't fit.
            var x = p + 46 + nameSize
            val extraEnd = x + extraSize
            while (x + 4 <= extraEnd) {
                val fieldEnd = x + 4 + list.u16(x + 2)
                if (fieldEnd > extraEnd) break
                if (list.u16(x) == 1) {
                    var v = x + 4
                    fun wide(now: Long): Long {
                        if (now != MAX32) return now
                        if (v + 8 > fieldEnd) throw damaged()
                        return list.getLong(v).also { v += 8 }
                    }
                    unpacked = wide(unpacked); packed = wide(packed); offset = wide(offset)
                }
                x = fieldEnd
            }
            if (unpacked < 0 || packed < 0 || offset < 0 || packed > length - offset) throw damaged()
            val name = String(bytes, if (flags and 0x800 != 0 || isUtf8(bytes)) Charsets.UTF_8 else Charsets.ISO_8859_1)
            val link = (list.u32(p + 38) shr 28) == 0xAL
            if (!name.endsWith('/') && !name.endsWith('\\') && !link && !name.startsWith("__MACOSX/")) {
                val path = runCatching { BuildPaths.normalize(name) }.getOrNull() ?: throw IOException("The zip has a file with an unsafe name: $name")
                if (path.count { it == '/' } > LocalCheck.MAX_DEPTH) throw IOException("$path is too many folders deep for a game")
                val entry = Entry(path, unpacked, list.u32(p + 16), packed, list.u16(p + 10), offset, flags and 1 != 0)
                // Android's shared storage doesn't tell capitals apart: of two such files only the last would be left.
                val twin = paths.put(path.lowercase(), entry)
                if (twin != null && (twin.path == path || twin.crc != entry.crc || twin.size != entry.size))
                    throw IOException("The zip has the same file twice: ${twin.path} and $path. Unpack it first, then choose the folder.")
                found += entry
            }
            p = next
        }
        return found
    }

    private fun isUtf8(bytes: ByteArray) = runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)) }.isSuccess

    private fun read(at: Long, size: Int): ByteBuffer {
        if (at < 0 || at > channel.size() - size) throw damaged()
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        while (b.hasRemaining()) if (channel.read(b, at + b.position()) < 0) throw damaged()
        b.flip()
        return b
    }

    /** [size] bytes of the zip from [start]. [padded] adds the one byte an inflater may ask for after its data. */
    private inner class Range(private var start: Long, private var left: Long, private var padded: Boolean) : InputStream() {
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left == 0L) {
                if (!padded) return -1
                padded = false
                b[off] = 0
                return 1
            }
            val n = channel.read(ByteBuffer.wrap(b, off, minOf(len.toLong(), left).toInt()), start)
            if (n <= 0) throw EOFException("The zip is cut off")
            start += n; left -= n
            return n
        }
    }

    /** Holds [input] to the size and checksum the zip gives for [entry]. */
    private class Checked(private val input: InputStream, private val entry: Entry) : InputStream() {
        private val crc = CRC32()
        private var size = 0L

        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = try { input.read(b, off, len) } catch (e: java.util.zip.ZipException) { throw wrong(e) } catch (e: EOFException) { throw wrong(e) }
            if (n > 0) { size += n; crc.update(b, off, n) }
            if (size > entry.size || n < 0 && (size != entry.size || crc.value != entry.crc)) throw wrong(null)
            return n
        }

        override fun close() = input.close()
        private fun wrong(e: Exception?) = IOException("The zip is damaged at ${entry.path}. Get or make it again.", e)
    }

    private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xFFFF
    private fun ByteBuffer.u32(at: Int) = getInt(at).toLong() and MAX32

    private companion object {
        const val STORED = 0
        const val DEFLATED = 8
        const val MAX32 = 0xFFFFFFFFL
        const val MAX_LIST = 64L shl 20
        fun notZip() = IOException("That isn't a zip PortHub can read. Unpack it first, then choose the folder.")
        fun damaged() = IOException("The zip is damaged or not all there. Get or make it again.")
    }
}
