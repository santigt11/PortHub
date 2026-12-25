package dev.porthub.builds

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What a program file is, read from its header. */
data class Executable(val platform: Platform, val archs: Set<String>)

/** What a downloaded game turned out to be. */
data class BuildInspection(
    /** Systems the game has programs for; empty when it ships none (data only). */
    val platforms: Set<Platform>,
    val unity: String? = null,
    /** True for IL2CPP, false for Mono, null when it isn't a Unity game or neither was found. */
    val il2cpp: Boolean? = null,
    /** Set for GameMaker games. */
    val gameMaker: GameMakerBuild? = null,
    /** Set for .NET games whose framework was looked for and found. */
    val framework: GameFramework? = null,
)

/** Reads a build's own files to tell what it is, whatever the store called it. Only headers are read, and only so many files. */
object BuildInspector {
    private const val MAX_FILES = 4000
    private const val MAX_DEPTH = 4

    fun inspect(root: File, unityDataDir: String? = null): BuildInspection {
        val platforms = root.walkTopDown().maxDepth(MAX_DEPTH)
            .onEnter { !it.name.startsWith(".") }
            .filter { it.isFile && it.extension.lowercase() in PROGRAMS }.take(MAX_FILES)
            .mapNotNullTo(mutableSetOf()) { executable(it)?.platform }
        val maker = find(root) { d -> File(d, GameMakerFile.NAME).takeIf { it.isFile } }?.let(GameMakerFile::read)
        val data = unityDataDir?.let { findDir(root, it) } ?: return BuildInspection(platforms, gameMaker = maker)
        return BuildInspection(platforms, unityVersion(data), isIl2cpp(data), maker)
    }

    /**
     * The Unity data folder [name] in [root] or up to three levels below it. Another store may have named it after its own program, so
     * without [name] it's the one folder that is a Unity game's data.
     */
    fun findDir(root: File, name: String): File? = find(root) { d -> File(d, name).takeIf { it.isDirectory } }
        ?: find(root) { d ->
            d.listFiles()?.filter { f -> f.isDirectory && f.name.endsWith("_Data", ignoreCase = true) && VERSION_FILES.any { File(f, it).isFile } }?.singleOrNull()
        }

    /** What [look] finds first in [root] or up to three levels below it. */
    private fun find(root: File, look: (File) -> File?): File? {
        var level = listOf(root)
        repeat(4) {
            level.firstNotNullOfOrNull(look)?.let { return it }
            level = level.flatMap { d -> d.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }.orEmpty() }
        }
        return null
    }

    /** A Windows (PE), Linux (ELF) or macOS (Mach-O) program or library; null for anything else. */
    fun executable(file: File): Executable? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            program(f.read(0, 4096) ?: return null) { at, size -> f.read(at, size) }
        }
    }.getOrNull()

    /** The same from only the [start] of a file: at least its first 4096 bytes, or all of a smaller one. */
    fun executable(start: ByteArray): Executable? = runCatching {
        program(ByteBuffer.wrap(start).order(ByteOrder.LITTLE_ENDIAN)) { at, size ->
            if (at + size > start.size) null else ByteBuffer.wrap(start.copyOfRange(at.toInt(), at.toInt() + size)).order(ByteOrder.LITTLE_ENDIAN)
        }
    }.getOrNull()

    /** Whether a file called [name] is looked into for being a program. */
    fun mayBeProgram(name: String) = name.substringAfterLast('.', "").lowercase() in PROGRAMS

    private fun program(head: ByteBuffer, read: (Long, Int) -> ByteBuffer?): Executable? = when {
        head.remaining() < 20 -> null
        head.getShort(0) == 0x5A4D.toShort() -> pe(head, read)
        head.getInt(0) == 0x464C457F -> elf(head)
        else -> machO(head)
    }

    private fun pe(head: ByteBuffer, read: (Long, Int) -> ByteBuffer?): Executable? {
        if (head.remaining() < 64) return null
        val at = head.getInt(0x3C)
        if (at < 0) return null
        val pe = read(at.toLong(), 6) ?: return null
        if (pe.remaining() < 6 || pe.getInt(0) != 0x4550) return null
        val arch = when (pe.getShort(4).toInt() and 0xFFFF) {
            0x14C -> "x86"; 0x8664 -> "x86_64"; 0xAA64 -> "arm64"; else -> "other"
        }
        return Executable(Platform.WINDOWS, setOf(arch))
    }

    private fun elf(head: ByteBuffer): Executable {
        val arch = when (head.getShort(18).toInt() and 0xFFFF) {
            3 -> "x86"; 62 -> "x86_64"; 183 -> "arm64"; 40 -> "arm"; else -> "other"
        }
        return Executable(Platform.LINUX, setOf(arch))
    }

    private fun machO(head: ByteBuffer): Executable? {
        fun cpu(type: Int) = when (type) { 7 -> "x86"; 0x01000007 -> "x86_64"; 0x0100000C -> "arm64"; else -> "other" }
        return when (head.getInt(0)) {
            0xFEEDFACF.toInt(), 0xFEEDFACE.toInt() -> Executable(Platform.MACOS, setOf(cpu(head.getInt(4))))
            // A universal binary: big-endian, one 20-byte entry per CPU. Java class files share the magic, with a
            // version number where the count goes, which is always higher than any real count.
            0xBEBAFECA.toInt() -> {
                val be = head.duplicate().order(ByteOrder.BIG_ENDIAN)
                val count = be.getInt(4)
                if (count !in 1..8) null
                else Executable(Platform.MACOS, (0 until count).map { cpu(be.getInt(8 + it * 20)) }.toSet())
            }
            else -> null
        }
    }

    /** The exact engine version ("2021.3.30f1") from a Unity game's data folder. */
    fun unityVersion(data: File): String? =
        VERSION_FILES.firstNotNullOfOrNull { name ->
            val f = File(data, name).takeIf { it.isFile } ?: return@firstNotNullOfOrNull null
            val head = ByteArray(128)
            val n = f.inputStream().use { it.read(head) }.coerceAtLeast(0)
            unityVersion(head.copyOf(n))
        }

    /** The same from the first 128 bytes of one of [VERSION_FILES]. */
    fun unityVersion(start: ByteArray): String? = UNITY_VERSION.find(String(start, Charsets.ISO_8859_1))?.value

    /** The files of a Unity game's data folder that begin with the engine's version. */
    val VERSION_FILES = listOf("globalgamemanagers", "data.unity3d", "mainData")

    private fun isIl2cpp(data: File): Boolean? = when {
        File(data, "il2cpp_data").isDirectory -> true
        File(data, "Managed").isDirectory -> false
        else -> null
    }

    private fun RandomAccessFile.read(at: Long, size: Int): ByteBuffer? {
        if (at >= length()) return null
        val bytes = ByteArray(minOf(size.toLong(), length() - at).toInt())
        seek(at); readFully(bytes)
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    private val UNITY_VERSION = Regex("""\d+\.\d+\.\d+[abfp]\d+""")
    private val PROGRAMS = setOf("exe", "dll", "so", "dylib", "x86_64", "x86", "")
}
