package dev.porthub.ports

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * A port's own config files. PortHub finds .ini, .cfg and .conf files in the game's and the saves folder by itself; [files] are
 * others, relative to the storage. [options] go on the Settings page's tabs: only ones seen working on a device belong here.
 */
@Serializable
data class ConfigSpec(val files: List<String> = emptyList(), val options: List<ConfigOption> = emptyList())

/** One setting in [file] (relative to the storage) with a list of [choices]. */
@Serializable
data class ConfigOption(val name: String, val file: String, val choices: List<ConfigChoice>, val tab: OptionTab = OptionTab.GRAPHICS)

/** [set]: what this choice writes, from "Section/Key" (or "Key" for a file without sections) to the value. */
@Serializable
data class ConfigChoice(val label: String, val set: Map<String, String>)

/** A config file with what it holds. */
class ConfigFile(val file: File, val options: List<ModOption>) {
    fun value(path: String): String? = options.firstOrNull { it.path == path.split('/', limit = 2) }?.value

    /** The one of [option]'s choices the file has now, or null for other values. */
    fun choice(option: ConfigOption): ConfigChoice? = option.choices.firstOrNull { c -> c.set.all { (k, v) -> same(value(k), v) } }

    fun has(option: ConfigOption): Boolean = option.choices.flatMap { it.set.keys }.all { value(it) != null }

    private fun same(a: String?, b: String) = a != null && (a.equals(b, ignoreCase = true) || a.toDoubleOrNull()?.let { it == b.toDoubleOrNull() } == true)
}

/**
 * Reads and changes config files. A change only touches the value: comments, order, spacing and the text's encoding stay. The file as it was
 * before PortHub first changed it is kept in [kept], PortHub's own storage, for [restore].
 */
class ConfigFiles(private val kept: File) {
    fun read(file: File): ConfigFile? {
        val text = text(file)?.first ?: return null
        val options = if (isJson(text)) JsonConfig.parse(text)?.let { JsonConfig.options(it) }.orEmpty()
        else entries(text).groupBy { it.path }.values.mapNotNull { it.singleOrNull() }.map { ModOption(it.path, it.value, kind(it.value)) }
        return options.takeIf { it.isNotEmpty() }?.let { ConfigFile(file, it) }
    }

    /** The files with something to change below [folders] and among [named]. */
    fun find(folders: List<File>, named: List<File>): List<ConfigFile> =
        (named.filter { it.isFile } + folders.flatMap { dir ->
            dir.walkTopDown().maxDepth(DEPTH).onEnter { it == dir || !it.name.startsWith(".") && it.name.lowercase() !in SKIPPED_FOLDERS }
                .filter { it.extension.lowercase() in KINDS && it.isFile && it.name.lowercase() !in SKIPPED }.take(MOST).toList().sorted()
        }).distinctBy { it.path }.take(MOST).mapNotNull(::read)

    /** Changes the values at [changes]' paths, all of them or none. */
    fun set(file: File, changes: Map<List<String>, String>) {
        val (before, charset) = text(file) ?: throw IOException("${file.name} can't be read any more")
        val options = read(file)?.options.orEmpty().associateBy { it.path }
        var after = before
        for ((path, text) in changes) {
            val o = options[path] ?: throw IOException("${path.joinToString(" › ")} isn't in ${file.name} any more")
            val value = o.parse(text) ?: throw IllegalArgumentException("\"$text\" doesn't fit ${o.name}")
            require(text.none { it == '\n' || it == '\r' }) { "A value has to fit on one line" }
            after = if (isJson(after)) JsonConfig.write(JsonConfig.replace(JsonConfig.parse(after)!!, path, value)!!)
            else entries(after).single { it.path == path }.let { e -> after.replaceRange(e.at, written(text, e.value, o.kind)) }
        }
        if (after == before) return
        if (!charset.newEncoder().canEncode(after)) throw IllegalArgumentException("${file.name} can't hold these letters")
        val copy = kept(file)
        if (!copy.exists()) {
            copy.parentFile?.mkdirs()
            val part = File(copy.path + ".part")
            file.copyTo(part, overwrite = true)
            if (!part.renameTo(copy)) throw IOException("PortHub couldn't keep a copy of ${file.name}, so it left the file alone")
        }
        replace(file, after.toByteArray(charset))
    }

    fun set(file: File, choice: ConfigChoice) = set(file, choice.set.mapKeys { it.key.split('/', limit = 2) })

    fun changed(file: File): Boolean = kept(file).isFile

    /** Puts the file back as it was before PortHub first changed it. */
    fun restore(file: File) {
        val copy = kept(file).takeIf { it.isFile } ?: return
        replace(file, copy.readBytes())
        copy.delete()
    }

    private fun kept(file: File) = File(kept, java.util.UUID.nameUUIDFromBytes(file.path.toByteArray()).toString())

    private fun replace(file: File, bytes: ByteArray) {
        val part = File(file.path + ".part")
        try {
            part.writeBytes(bytes)
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            part.delete()
        }
    }

    /** [at]: where the value is in the text, without quotes around it. */
    private class Entry(val path: List<String>, val value: String, val at: IntRange)

    companion object {
        private val KINDS = setOf("ini", "cfg", "conf")
        /** Windows' and the stores' files, and Godot's, which PortHub writes itself. */
        private val SKIPPED = setOf("desktop.ini", "override.cfg", "steam_emu.ini", "manifest.ini")
        private val SKIPPED_FOLDERS = setOf("mods", "save backups", "shader_cache", "directx", "redist", "_commonredist")
        private const val DEPTH = 4
        private const val MOST = 30
        private const val BIGGEST = 1_000_000L

        private val SECTION = Regex("""\uFEFF?\s*\[(.+)]\s*(?:[;#].*)?""")
        /** "Key=value", "key = value ; comment", also indented like Supergiant's .sjson. */
        private val PAIR = Regex("""\uFEFF?\s*([^\s;#=/{}\[][^=]*?)\s*=[ \t]*(.*?)(?:\s+[;#].*)?\s*""")
        /** id Tech: seta r_mode "3" */
        private val SET = Regex("""\s*set[asu]?\s+(\S+)\s+(".*?"|\S+)\s*(?://.*)?""")

        private fun isJson(text: String) = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("{") && JsonConfig.parse(text) != null

        private fun entries(text: String): List<Entry> {
            var section: String? = null
            val found = ArrayList<Entry>()
            for (m in Regex("[^\r\n]+").findAll(text)) {
                SECTION.matchEntire(m.value)?.let { section = it.groupValues[1].trim(); return@let } ?: run {
                    val v = SET.matchEntire(m.value) ?: PAIR.matchEntire(m.value) ?: return@run
                    val group = v.groups[2]!!
                    val quoted = group.value.length > 1 && group.value.startsWith('"') && group.value.endsWith('"')
                    val start = m.range.first + group.range.first + if (quoted) 1 else 0
                    val value = if (quoted) group.value.substring(1, group.value.length - 1) else group.value
                    found += Entry(listOfNotNull(section, v.groupValues[1]), value, start until start + value.length)
                }
            }
            return found
        }

        private fun kind(value: String) = when {
            value.toLowerBoolean() != null -> ModOption.Kind.SWITCH
            value.matches(Regex("-?\\d{1,18}")) -> ModOption.Kind.WHOLE
            value.matches(Regex("-?\\d*\\.\\d+")) -> ModOption.Kind.NUMBER
            else -> ModOption.Kind.TEXT
        }

        private fun String.toLowerBoolean() = lowercase().toBooleanStrictOrNull()

        /** A switch keeps the file's way of writing it: True, TRUE or true. */
        private fun written(text: String, old: String, kind: ModOption.Kind) = when {
            kind == ModOption.Kind.TEXT -> text
            kind != ModOption.Kind.SWITCH -> text.trim()
            old.all { it.isUpperCase() } -> text.uppercase()
            old.first().isUpperCase() -> text.replaceFirstChar { it.uppercase() }
            else -> text
        }

        /** The file's text, and its encoding so a change can be written the same way. Null: not a text file. */
        private fun text(file: File): Pair<String, Charset>? = runCatching {
            if (!file.isFile || file.length() > BIGGEST) return null
            val bytes = file.readBytes()
            fun starts(a: Int, b: Int) = bytes.size > 1 && bytes[0] == a.toByte() && bytes[1] == b.toByte()
            val wide = when { starts(0xFF, 0xFE) -> Charsets.UTF_16LE; starts(0xFE, 0xFF) -> Charsets.UTF_16BE; else -> null }
            if (wide != null) return String(bytes, wide) to wide
            if (bytes.any { it.toInt() == 0 }) return null
            val utf8 = runCatching {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            }.getOrNull()
            if (utf8 != null) utf8 to Charsets.UTF_8 else String(bytes, Charsets.ISO_8859_1) to Charsets.ISO_8859_1
        }.getOrNull()
    }
}
