package dev.porthub.ports

/** Which CPU type a native library is for, read from the library itself. */
object NativeLibs {
    /** Android's name for the CPU type in an ELF [header] (its first 20 bytes); null when it isn't one Android runs. */
    fun abiOf(header: ByteArray): String? {
        if (header.size < 20 || header[0] != 0x7F.toByte() || String(header, 1, 3, Charsets.ISO_8859_1) != "ELF" || header[5] != 1.toByte()) return null
        val machine = (header[18].toInt() and 0xFF) or ((header[19].toInt() and 0xFF) shl 8)
        return when (header[4].toInt() to machine) {
            1 to 40 -> "armeabi-v7a"
            2 to 183 -> "arm64-v8a"
            1 to 3 -> "x86"
            2 to 62 -> "x86_64"
            else -> null
        }
    }

    /** Throws unless [bytes] is a library for [abi]: Android can't load any other into the same app, and would only say so at the start. */
    fun check(name: String, bytes: ByteArray, abi: String) {
        val found = abiOf(bytes.copyOf(minOf(bytes.size, 20)))
        check(found == abi) { "$name is ${found?.let { "for $it" } ?: "not a library for Android"}, and this app needs $abi" }
    }
}
