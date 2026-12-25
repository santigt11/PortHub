package dev.porthub.builds

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What a .NET game draws and plays sound with. In order of preference when a folder has programs with different ones. */
enum class GameFramework(val label: String, /** Whether it can work anywhere but on Windows. */ val portable: Boolean) {
    FNA("FNA", true),
    MONOGAME("MonoGame for OpenGL", true),
    MONOGAME_DIRECTX("MonoGame for DirectX", false),
    XNA("Microsoft's XNA", false),
}

/** What a .NET program or library says about itself. */
data class Assembly(
    /** Names of the assemblies it uses, without ".dll". */
    val uses: Set<String>,
    /** Native libraries its code calls by name. */
    val nativeLibraries: Set<String>,
    /** Has machine code of its own in it, so it only runs on the system it was made for. */
    val mixed: Boolean,
)

/** Reads the metadata of .NET programs (ECMA-335, II.24): which framework a game is made with, before anything is set up. */
object DotNetFile {
    private const val MAX_METADATA = 48 shl 20
    private const val MAX_PROGRAMS = 12

    fun read(file: File): Assembly? = runCatching { RandomAccessFile(file, "r").use { f -> read { at, size -> f.bytes(at, size) } } }.getOrNull()

    /** The framework of the game whose programs are right in [dir]; null when it isn't a .NET game or that doesn't show. */
    fun framework(dir: File): GameFramework? {
        val names = dir.listFiles()?.filter { it.isFile }?.map { it.name } ?: return null
        return framework(names) { name -> read(File(dir, name)) }
    }

    /** The same from the [names] of the files in the game's folder. */
    fun framework(names: List<String>, assembly: (String) -> Assembly?): GameFramework? {
        val byName = names.associateBy { it.lowercase() }
        // Newer .NET games have a small program that isn't .NET itself, next to a library of the same name with the game in it.
        return names.filter { it.endsWith(".exe", true) }.sorted().take(MAX_PROGRAMS)
            .mapNotNull { exe -> assembly(exe) ?: byName[exe.lowercase().removeSuffix(".exe") + ".dll"]?.let(assembly) }
            .mapNotNull { program ->
                val monoGame = program.uses.firstOrNull { it.startsWith("MonoGame.Framework") }
                when {
                    "FNA" in program.uses -> GameFramework.FNA
                    monoGame != null -> if (usesDirectX(monoGame, byName["${monoGame.lowercase()}.dll"]?.let(assembly))) GameFramework.MONOGAME_DIRECTX else GameFramework.MONOGAME
                    // FNA can stand in for XNA under XNA's own names.
                    program.uses.any { it.startsWith("Microsoft.Xna.Framework") } -> if ("fna.dll" in byName) GameFramework.FNA else GameFramework.XNA
                    else -> null
                }
            }.minOrNull()
    }

    private fun usesDirectX(name: String, library: Assembly?) = ".Windows" in name || library?.uses.orEmpty().any { it.startsWith("SharpDX") }

    /** Through [bytes], which gets a position and a size and may return fewer. Null when it isn't .NET. */
    fun read(bytes: (Long, Int) -> ByteArray): Assembly? = runCatching {
        val head = bytes(0, 4096).le()
        if (head.remaining() < 256 || head.getShort(0) != 0x5A4D.toShort()) return@runCatching null
        val pe = head.getInt(0x3C)
        if (head.getInt(pe) != 0x4550) return@runCatching null
        val sections = head.short(pe + 6)
        val optional = pe + 24
        val folders = optional + if (head.short(optional) == 0x20B) 112 else 96
        val table = optional + head.short(pe + 20)
        fun at(address: Int): Long {
            for (i in 0 until sections) {
                val s = table + 40 * i
                val start = head.getInt(s + 12)
                if (address >= start && address < start + maxOf(head.getInt(s + 8), head.getInt(s + 16))) return head.getInt(s + 20).toLong() + (address - start)
            }
            error("outside every section")
        }
        val cli = head.getInt(folders + 14 * 8)
        if (cli == 0) return@runCatching null
        val header = bytes(at(cli), 24).le()
        val size = header.getInt(12)
        require(size in 1..MAX_METADATA)
        val (uses, native) = metadata(bytes(at(header.getInt(8)), size).le())
        Assembly(uses, native, mixed = header.getInt(16) and 1 == 0)
    }.getOrNull()

    /** The names in the AssemblyRef and ModuleRef tables of metadata [m]. */
    private fun metadata(m: ByteBuffer): Pair<Set<String>, Set<String>> {
        val streams = HashMap<String, Int>()
        var p = 16 + m.getInt(12)
        val count = m.short(p + 2)
        p += 4
        repeat(count) {
            val name = m.text(p + 8)
            streams[name] = m.getInt(p)
            p += 8 + (name.length / 4 + 1) * 4
        }
        val strings = streams.getValue("#Strings")
        val t = streams["#~"] ?: streams.getValue("#-")
        val heaps = m.get(t + 6).toInt()
        val present = m.getLong(t + 8)
        val rows = IntArray(64)
        p = t + 24
        for (i in 0 until 64) if (present ushr i and 1L == 1L) { rows[i] = m.getInt(p); p += 4 }
        if (heaps and 0x40 != 0) p += 4
        val string = if (heaps and 1 != 0) 4 else 2
        val guid = if (heaps and 2 != 0) 4 else 2
        val blob = if (heaps and 4 != 0) 4 else 2
        fun row(i: Int) = if (rows[i] > 0xFFFF) 4 else 2
        fun coded(bits: Int, vararg tables: Int) = if (tables.maxOf { rows[it] } >= 1 shl (16 - bits)) 4 else 2
        val type = coded(2, 2, 1, 27)
        // The size of a row in each table up to AssemblyRef, in their order (II.22).
        fun width(i: Int) = when (i) {
            0 -> 2 + string + 3 * guid
            1 -> coded(2, 0, 26, 35, 1) + 2 * string
            2 -> 4 + 2 * string + type + row(4) + row(6)
            3 -> row(4)
            4 -> 2 + string + blob
            5 -> row(6)
            6 -> 8 + string + blob + row(8)
            7 -> row(8)
            8 -> 4 + string
            9 -> row(2) + type
            10 -> coded(3, 2, 1, 26, 6, 27) + string + blob
            11 -> 2 + coded(2, 4, 8, 23) + blob
            12 -> coded(5, 6, 4, 1, 2, 8, 9, 10, 0, 14, 23, 20, 17, 26, 27, 32, 35, 38, 39, 40, 42, 44, 43) + coded(3, 6, 10) + blob
            13 -> coded(1, 4, 8) + blob
            14 -> 2 + coded(2, 2, 6, 32) + blob
            15 -> 6 + row(2)
            16 -> 4 + row(4)
            17, 27 -> blob
            18 -> row(2) + row(20)
            19 -> row(20)
            20 -> 2 + string + type
            21 -> row(2) + row(23)
            22 -> row(23)
            23 -> 2 + string + blob
            24 -> 2 + row(6) + coded(1, 20, 23)
            25 -> row(2) + 2 * coded(1, 6, 10)
            26 -> string
            28 -> 2 + coded(1, 4, 6) + string + row(26)
            29 -> 4 + row(4)
            30 -> 8
            31, 33 -> 4
            32 -> 16 + blob + 2 * string
            34 -> 12
            else -> 12 + 2 * blob + 2 * string
        }
        fun names(table: Int, offset: Int): Set<String> {
            val start = p + (0 until table).sumOf { rows[it] * width(it) }
            return (0 until rows[table]).mapTo(LinkedHashSet()) { r ->
                val at = start + r * width(table) + offset
                m.text(strings + if (string == 4) m.getInt(at) else m.short(at))
            }
        }
        return names(35, 12 + blob) to names(26, 0)
    }

    private fun ByteArray.le() = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.short(at: Int) = getShort(at).toInt() and 0xFFFF
    private fun ByteBuffer.text(at: Int): String {
        var end = at
        while (get(end) != 0.toByte()) end++
        return String(array(), at, end - at, Charsets.UTF_8)
    }

    private fun RandomAccessFile.bytes(at: Long, size: Int): ByteArray {
        if (at >= length()) return ByteArray(0)
        return ByteArray(minOf(size.toLong(), length() - at).toInt()).also { seek(at); readFully(it) }
    }
}
