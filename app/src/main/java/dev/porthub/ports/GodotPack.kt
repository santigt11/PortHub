package dev.porthub.ports

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What a Godot game's pack says about itself, read from a .pck or from the end of an .exe with the pack inside. */
data class GodotPack(val version: String, val encrypted: Boolean) {
    companion object {
        private const val MAGIC = 0x43504447 // "GDPC"
        private const val ENCRYPTED = 1

        /** Null: there's no pack in [file]. */
        fun read(file: File): GodotPack? = RandomAccessFile(file, "r").use { f ->
            fun at(from: Long, count: Int): ByteBuffer? {
                if (from < 0 || from + count > f.length()) return null
                val bytes = ByteArray(count)
                f.seek(from)
                f.readFully(bytes)
                return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            }
            val alone = at(0, HEADER)?.takeIf { it.getInt(0) == MAGIC }
            // An .exe ends with the pack, its length and the magic again.
            val head = alone ?: at(f.length() - 12, 12)?.takeIf { it.getInt(8) == MAGIC }
                ?.let { at(f.length() - 12 - it.getLong(0), HEADER) }?.takeIf { it.getInt(0) == MAGIC } ?: return null
            val format = head.getInt(4)
            GodotPack("${head.getInt(8)}.${head.getInt(12)}.${head.getInt(16)}", format >= 2 && head.getInt(20) and ENCRYPTED != 0)
        }

        /** Those of the [wanted] files (without res://) that the .pck [file] has, for packs that aren't encrypted. */
        fun files(file: File, wanted: Set<String>): Map<String, ByteArray> = RandomAccessFile(file, "r").use { f ->
            val header = ByteArray(40).also { f.readFully(it) }.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
            val format = header.getInt(4)
            check(header.getInt(0) == MAGIC && format in 2..3) { "${file.name} isn't a pack PortHub can read files from" }
            val base = header.getLong(24)
            f.seek(if (format >= 3) header.getLong(32) else 96)
            val list = DataInputStream(BufferedInputStream(FileInputStream(f.fd), 1 shl 16))
            fun int() = Integer.reverseBytes(list.readInt())
            fun long() = java.lang.Long.reverseBytes(list.readLong())
            val places = HashMap<String, Pair<Long, Long>>()
            repeat(int()) {
                val length = int()
                check(length in 0..65536) { "${file.name} has a damaged list of files" }
                val name = String(ByteArray(length).also { list.readFully(it) }, Charsets.UTF_8).trimEnd('\u0000').removePrefix("res://")
                val place = base + long() to long()
                repeat(4) { int() } // its MD5
                val flags = int()
                if (name in wanted && flags and ENCRYPTED == 0) places[name] = place
            }
            places.mapValues { (name, place) ->
                val (from, size) = place
                check(from >= 0 && size in 0..MAX_FILE && from + size <= f.length()) { "$name in ${file.name} is damaged" }
                f.seek(from)
                ByteArray(size.toInt()).also { f.readFully(it) }
            }
        }

        /**
         * Adds a small file to the .pck [file], or puts it in place of the last one added. The pack stays as it is: the new file and a new
         * list of files go behind it, the way Godot finds a pack at the end of an .exe. Only for packs that Godot 4.0 to 4.2 made.
         */
        fun add(file: File, name: String, content: ByteArray) = RandomAccessFile(file, "rw").use { f ->
            takeBack(f)
            val end = f.length()
            f.seek(0)
            val header = ByteArray(LIST_AT).also { f.readFully(it) }.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
            check(header.getInt(0) == MAGIC && header.getInt(4) == 2 && header.getInt(20) == 0) { "${file.name} isn't a pack PortHub can add to" }
            val base = header.getLong(24)
            // The list as it is, up to the first file's content.
            check(base in LIST_AT..minOf(end, MAX_FILE)) { "${file.name} has a damaged list of files" }
            val list = ByteArray((base - LIST_AT).toInt()).also { f.readFully(it) }.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
            val count = list.int
            repeat(count) { val length = list.int; list.position(list.position() + length + 36) }
            val path = "res://$name".toByteArray().let { it.copyOf((it.size + 3) / 4 * 4) }
            val new = ByteBuffer.allocate(content.size + LIST_AT + list.position() + 40 + path.size + 12).order(ByteOrder.LITTLE_ENDIAN)
            new.put(content).put(header.array()).putInt(count + 1).put(list.array(), 4, list.position() - 4)
            new.putInt(path.size).put(path).putLong(end - base).putLong(content.size.toLong())
            new.put(java.security.MessageDigest.getInstance("MD5").digest(content)).putInt(0)
            new.putLong((new.position() - content.size).toLong()).putInt(MAGIC)
            f.seek(end)
            f.write(new.array())
            f.fd.sync()
            // From here on Godot looks at the end.
            f.seek(0)
            f.write(MOVED)
        }

        /** Undoes [add]. */
        private fun takeBack(f: RandomAccessFile) {
            fun int(from: Long): Int { f.seek(from); return Integer.reverseBytes(f.readInt()) }
            if (f.length() < 2 * LIST_AT || int(f.length() - 4) != MAGIC) return
            f.seek(f.length() - 12)
            val start = f.length() - 12 - java.lang.Long.reverseBytes(f.readLong())
            if (start < LIST_AT || int(start) != MAGIC) return
            // The added file lies between the pack and its new list: the last one in there.
            f.seek(start + 24)
            val base = java.lang.Long.reverseBytes(f.readLong())
            f.seek(f.length() - 12 - 36)
            val end = base + java.lang.Long.reverseBytes(f.readLong())
            check(end in LIST_AT..start) { "The game's pack is damaged. Set up again to download it." }
            f.seek(0)
            f.writeInt(Integer.reverseBytes(MAGIC))
            f.setLength(end)
        }

        private val MOVED = "PHUB".toByteArray()

        /** Where a pack's list of files begins, with their number. */
        private const val LIST_AT = 96
        private const val HEADER = 24
        private const val MAX_FILE = 64L shl 20
    }
}
