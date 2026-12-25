package dev.porthub.ports

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * tModLoader's mods: one .tmod file each, and enabled.json, the list of the ones that are on, which the game's own mod list writes
 * too. A mod's options are in the game, under Mod Configuration.
 */
class TmodFolder(dir: File) : ModFolder(dir) {
    private val list = File(dir, "enabled.json")
    private val turnedOff = File(dir, "porthub-turned-off.txt")

    override val adds get() = ".tmod or ZIP"

    /** PortHub/Terraria is there after Set up, its Mods folder after the first start; a mod can be added before that. */
    override fun exists() = dir.isDirectory || generateSequence(dir) { it.parentFile }.elementAtOrNull(4)?.isDirectory == true

    override fun list(): List<Mod> {
        val on = on()
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".tmod", true) }.orEmpty().sortedBy { it.name.lowercase() }.map { f ->
            val info = runCatching { f.inputStream().use(::header) }.getOrNull()
            val id = f.name.dropLast(5)
            Mod(id, info?.first ?: id, info?.second.orEmpty(), "", id in on, emptyList(), problem = if (info == null) "PortHub can't read this mod." else null)
        }
    }

    override fun isOff(id: String) = id !in on()
    override fun changed(id: String) = false

    override fun set(id: String, on: Boolean) {
        if (!file(id).isFile) throw IOException("$id isn't there any more")
        write(if (on) on() + id else on() - id)
    }

    override fun canTurnBackOn() = back().isNotEmpty()

    override fun allOff() {
        val on = on()
        if (on.isEmpty()) return
        turnedOff.writeText((back() + on).distinct().joinToString("\n"))
        write(emptySet())
    }

    override fun backOn() {
        write(on() + back())
        turnedOff.delete()
    }

    private fun back() = runCatching { turnedOff.readLines() }.getOrNull().orEmpty().filter { it.isNotBlank() && file(it).isFile && it !in on() }

    /**
     * A .tmod, or a ZIP with some. The Steam Workshop keeps a mod once for each tModLoader version it changed for, in folders like
     * 2026.7: the newest is taken. A new mod is switched on; one that was there keeps its switch.
     */
    override fun add(zip: InputStream, name: String): List<String> {
        dir.mkdirs()
        val part = File(dir, "porthub.part")
        val input = zip.buffered()
        try {
            input.mark(4)
            val start = ByteArray(4).also { DataInputStream(input).readFully(it) }
            input.reset()
            if (start.decodeToString() == MAGIC) return listOf(take(input, part))
            val best = HashMap<String, List<Int>>()
            ZipInputStream(input).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val path = e.name.replace('\\', '/')
                    if (e.isDirectory || !path.endsWith(".tmod", true)) continue
                    val file = path.substringAfterLast('/')
                    val version = path.substringBeforeLast('/', "").substringAfterLast('/').split('.').map { it.toIntOrNull() ?: 0 }
                    if (best[file]?.let { compare(it, version) >= 0 } == true) continue
                    take(z, part)
                    best[file] = version
                }
            }
            if (best.isEmpty()) throw IOException("There is no tModLoader mod in that file. It needs a .tmod file, or a ZIP with one in it.")
            return best.keys.map { it.dropLast(5) }
        } finally {
            part.delete()
        }
    }

    private fun take(from: InputStream, part: File): String {
        part.outputStream().use { o ->
            val buffer = ByteArray(1 shl 16)
            var bytes = 0L
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                bytes += n
                if (bytes > MOST_BYTES) throw IOException("That file is too big for a mod")
                o.write(buffer, 0, n)
            }
        }
        // The game goes by the name inside, and wants the file called the same.
        val id = runCatching { part.inputStream().use(::header) }.getOrNull()?.first ?: throw IOException("That isn't a mod for tModLoader")
        val to = file(id)
        val new = !to.isFile
        to.delete()
        if (!part.renameTo(to)) throw IOException("Android didn't let PortHub add $id")
        if (new) write(on() + id)
        return id
    }

    private fun file(id: String): File {
        require(Regex("[A-Za-z0-9_]+").matches(id)) { "Not a mod: $id" }
        return File(dir, "$id.tmod")
    }

    private fun on(): Set<String> = runCatching { Json.parseToJsonElement(list.readText().removePrefix("\uFEFF")) as JsonArray }.getOrNull().orEmpty()
        .mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.content }

    private fun write(on: Set<String>) {
        dir.mkdirs()
        list.writeText(Json.encodeToString(JsonArray.serializer(), JsonArray(on.map(::JsonPrimitive))))
    }

    internal companion object {
        private const val MAGIC = "TMOD"
        private const val MOST_BYTES = 1L shl 30

        private fun compare(a: List<Int>, b: List<Int>): Int = (0 until maxOf(a.size, b.size)).map { a.getOrElse(it) { 0 }.compareTo(b.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0

        /** The mod's name and version: after "TMOD" come tModLoader's version, a hash, a signature and the length of what follows. */
        fun header(from: InputStream): Pair<String, String> {
            val d = DataInputStream(from)
            val magic = ByteArray(4).also(d::readFully)
            if (magic.decodeToString() != MAGIC) throw IOException("Not a .tmod file")
            text(d)
            d.readFully(ByteArray(20 + 256 + 4))
            return text(d) to text(d)
        }

        /** A string as .NET's BinaryWriter puts it: the length in 7-bit pieces, then UTF-8. */
        private fun text(d: DataInputStream): String {
            var size = 0
            var shift = 0
            do {
                val b = d.readUnsignedByte()
                size = size or ((b and 0x7F) shl shift)
                shift += 7
            } while (b and 0x80 != 0 && shift < 21)
            if (size !in 0..200) throw IOException("Not a .tmod file")
            return ByteArray(size).also(d::readFully).decodeToString()
        }
    }
}
