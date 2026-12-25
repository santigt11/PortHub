package dev.porthub.backup

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.porthub.diagnostics.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Console system files the player dumped from their own hardware (keys, firmware, BIOS), kept in one folder they
 * pick. PortHub identifies what's there so port pages can say whether a requirement is met; it never includes or
 * downloads any of these. Files are read where they are, except prod.keys, which is also imported for the Switch
 * converter ([SwitchConvert]).
 */
class SystemFiles(private val context: Context, private val switchConvert: SwitchConvert) {
    /** Files imported one by one (instead of from the folder) are copied here. */
    private val importedDir = File(context.filesDir, "system-files")
    private val prefs = context.getSharedPreferences("system_files", Context.MODE_PRIVATE)

    private val _folder = MutableStateFlow(prefs.getString(KEY_FOLDER, null))
    val folder: StateFlow<String?> = _folder

    private val _found = MutableStateFlow<List<Found>>(emptyList())
    val found: StateFlow<List<Found>> = _found

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    fun setFolder(path: String?) {
        prefs.edit().putString(KEY_FOLDER, path).apply()
        _folder.value = path
    }

    /** The best file found for [kind]: a verified one if there is one. */
    fun get(kind: Kind): Found? = _found.value.filter { it.kind == kind }.maxByOrNull { if (it.verified) 1 else 0 }

    fun has(kind: Kind) = get(kind) != null

    /** True for files PortHub copied in with [importFile] (they can be removed again; the folder's can't). */
    fun isImported(f: Found) = f.file.parentFile == importedDir

    /**
     * Imports one picked file (a prod.keys, a BIOS, …) into PortHub's private storage, after checking it's a system
     * file PortHub recognises. Returns what it is. Throws with a readable message.
     */
    suspend fun importFile(uri: Uri): Found = withContext(Dispatchers.IO) {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "system.bin"
        val bytes = context.contentResolver.openInputStream(uri)!!.use { input ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(chunk); if (n < 0) break
                buf.write(chunk, 0, n)
                check(buf.size() <= MAX_FILE) { "That file is too big to be a system file" }
            }
            buf.toByteArray()
        }
        // Checked under its own name (some kinds are recognised by name), in a staging folder the scan skips.
        val staging = File(importedDir, ".staging").apply { mkdirs() }
        val tmp = File(staging, name)
        tmp.writeBytes(bytes)
        val found = identify(tmp)
        if (found == null) {
            tmp.delete()
            error("PortHub doesn't recognise $name as a system file (keys, firmware or a BIOS it knows)")
        }
        val dest = File(importedDir, name)
        dest.delete()
        check(tmp.renameTo(dest)) { "Couldn't save $name" }
        rescan()
        get(found.kind)?.takeIf { it.file == dest } ?: found.copy(file = dest)
    }

    /** Removes a file [importFile] copied in. */
    suspend fun removeImported(f: Found) = withContext(Dispatchers.IO) {
        if (isImported(f)) f.file.delete()
        rescan()
    }

    suspend fun rescan() = withContext(Dispatchers.IO) {
        if (_scanning.value) return@withContext
        _scanning.value = true
        try {
            val out = ArrayList<Found>()
            val visit: (File) -> Unit = { f ->
                if (!f.name.startsWith(".")) {
                    runCatching { identify(f) }.onFailure { Log.w(TAG, "couldn't read ${f.path}", it) }.getOrNull()?.let(out::add)
                }
            }
            importedDir.listFiles()?.sortedBy { it.name }?.forEach(visit)
            val root = _folder.value?.let(::File)?.takeIf { it.isDirectory }
            if (root != null) walk(root, 0, visit)
            _found.value = out.sortedWith(compareBy({ it.kind.ordinal }, { it.file.path }))
            // The Switch converter keeps its own copy of prod.keys; refresh it from the folder.
            get(Kind.SWITCH_PROD_KEYS)?.let { keys ->
                if (!switchConvert.hasKeys() || !switchConvert.sameKeys(keys.file)) {
                    runCatching { switchConvert.importKeys(keys.file) }.onFailure { Log.w(TAG, "prod.keys import failed", it) }
                }
            }
            Log.i(TAG, "system files: ${out.size} (folder $root)")
        } finally {
            _scanning.value = false
        }
    }

    private fun walk(dir: File, depth: Int, visit: (File) -> Unit) {
        val children = dir.listFiles() ?: return
        // A Switch firmware dump is a folder of .nca files: one entry, not hundreds.
        if (children.count { it.isFile && it.name.endsWith(".nca", true) } >= FIRMWARE_MIN_NCAS) {
            visit(dir); return
        }
        for (c in children.sortedBy { it.name.lowercase() }) {
            if (c.name.startsWith(".")) continue
            if (c.isDirectory) { if (depth < MAX_DEPTH) walk(c, depth + 1, visit) }
            else if (c.length() in 1..MAX_FILE) visit(c)
        }
    }

    companion object {
        private const val TAG = "SystemFiles"
        private const val KEY_FOLDER = "folder"
        private const val MAX_DEPTH = 4
        private const val MAX_FILE = 64L * 1024 * 1024
        private const val FIRMWARE_MIN_NCAS = 50

        /** What a file is, by content. Null: not a system file PortHub knows. */
        fun identify(f: File): Found? {
            if (f.isDirectory) {
                val n = f.listFiles()?.count { it.isFile && it.name.endsWith(".nca", true) } ?: 0
                return if (n >= FIRMWARE_MIN_NCAS) Found(Kind.SWITCH_FIRMWARE, f, true, "$n .nca files") else null
            }
            val size = f.length()
            val name = f.name.lowercase()
            if (size <= 512 * 1024 && (name.endsWith(".keys") || name.endsWith(".txt") || name.endsWith(".ini"))) {
                identifyText(f, f.readText())?.let { return it }
            }
            val bytes = if (size <= 4 * 1024 * 1024) f.readBytes() else return null
            val md5 = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
            KNOWN_MD5[md5]?.let { (kind, label) -> return Found(kind, f, true, label) }
            return when {
                size == 16384L && "gba" in name -> Found(Kind.GBA_BIOS, f, false, "unrecognised dump")
                size == 512L * 1024 && bytes.containsAscii("Sony Computer Entertainment") -> Found(Kind.PS1_BIOS, f, false, "unrecognised version")
                size == 16384L && name.startsWith("bios7") -> Found(Kind.NDS_BIOS7, f, false, "unrecognised dump")
                size == 4096L && name.startsWith("bios9") -> Found(Kind.NDS_BIOS9, f, false, "unrecognised dump")
                size == 1024L && name == "otp.bin" -> Found(Kind.WIIU_OTP, f, true, "Cemu otp.bin")
                else -> null
            }
        }

        /** Text files: Switch prod.keys / title.keys, Wii U keys.txt, 3DS aes_keys.txt. */
        fun identifyText(f: File, text: String): Found? {
            val lines = text.lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.toList()
            val pairs = lines.mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim().lowercase() to it[1].trim() } }
            val names = pairs.map { it.first }.toSet()
            if ("header_key" in names) {
                val masters = names.mapNotNull { Regex("""master_key_([0-9a-f]{2})""").matchEntire(it)?.groupValues?.get(1)?.toInt(16) }
                val detail = masters.maxOrNull()?.let { "master keys up to %02x".format(it) } ?: "no master keys"
                return Found(Kind.SWITCH_PROD_KEYS, f, masters.isNotEmpty(), detail)
            }
            if (pairs.isNotEmpty() && pairs.all { (k, v) -> HEX32.matches(k) && HEX32.matches(v) }) {
                return Found(Kind.SWITCH_TITLE_KEYS, f, true, "${pairs.size} title keys")
            }
            if (names.any { it.startsWith("slot0x") }) {
                return Found(Kind.N3DS_AES_KEYS, f, true, "${pairs.size} keys")
            }
            // Wii U disc keys: one 32-hex-digit key per line (Cemu keys.txt allows "key # comment").
            val keys = lines.filter { HEX32.matches(it) }
            if (keys.isNotEmpty() && keys.size == lines.size) return Found(Kind.WIIU_KEYS, f, true, "${keys.size} disc keys")
            return null
        }

        private val HEX32 = Regex("""[0-9a-fA-F]{32}""")

        private fun ByteArray.containsAscii(s: String): Boolean {
            val needle = s.toByteArray(Charsets.US_ASCII)
            outer@ for (i in 0..size - needle.size) {
                for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
                return true
            }
            return false
        }

        /** Good dumps, by MD5 (the checksums emulators publish for these files). */
        private val KNOWN_MD5 = mapOf(
            "a860e8c0b6d573d191e4ec7db1b1e4f6" to (Kind.GBA_BIOS to "GBA BIOS"),
            "924e392ed05558ffdb115408c263dccf" to (Kind.PS1_BIOS to "SCPH-1001 (USA)"),
            "490f666e1afb15b7362b406ed1cea246" to (Kind.PS1_BIOS to "SCPH-5501 (USA)"),
            "8dd7d5296a650fac7319bce665a6a53c" to (Kind.PS1_BIOS to "SCPH-5500 (Japan)"),
            "32736f17079d0b2b7024407c39bd3050" to (Kind.PS1_BIOS to "SCPH-5502 (Europe)"),
            "1e68c231d0896b7eadcad1d7d8e76129" to (Kind.PS1_BIOS to "SCPH-7001 (USA)"),
            "df692a80a5b1bc90728bc3dfc76cd948" to (Kind.NDS_BIOS7 to "DS ARM7 BIOS"),
            "a392174eb3e572fed6447e956bde4b25" to (Kind.NDS_BIOS9 to "DS ARM9 BIOS"),
        )
    }

    /** A system file found in the folder. [verified]: its checksum or structure matches a good dump. */
    data class Found(val kind: Kind, val file: File, val verified: Boolean, val detail: String)

    /** Kinds of system file, with the code a port's `requires` uses and how the player gets it. */
    enum class Kind(val code: String, val label: String, val howTo: String) {
        SWITCH_PROD_KEYS("switch-prod-keys", "Switch prod.keys", "dump them from your Switch with Lockpick_RCM"),
        SWITCH_TITLE_KEYS("switch-title-keys", "Switch title.keys", "dumped with prod.keys by Lockpick_RCM"),
        SWITCH_FIRMWARE("switch-firmware", "Switch firmware", "dump it from your Switch with TegraExplorer (a folder of .nca files)"),
        WIIU_KEYS("wiiu-keys", "Wii U disc keys (keys.txt)", "the disc key from your own dump, one per line"),
        WIIU_OTP("wiiu-otp", "Wii U otp.bin", "dumped from your Wii U for Cemu"),
        N3DS_AES_KEYS("3ds-aes-keys", "3DS aes_keys.txt", "dumped from your 3DS with GodMode9"),
        GBA_BIOS("gba-bios", "GBA BIOS (gba_bios.bin)", "dumped from your GBA, DS or 3DS"),
        PS1_BIOS("ps1-bios", "PlayStation BIOS (scph*.bin)", "dumped from your PlayStation or PS2"),
        NDS_BIOS7("nds-bios7", "DS ARM7 BIOS (bios7.bin)", "dumped from your DS"),
        NDS_BIOS9("nds-bios9", "DS ARM9 BIOS (bios9.bin)", "dumped from your DS");

        companion object {
            fun of(code: String) = entries.firstOrNull { it.code == code }
        }
    }
}
