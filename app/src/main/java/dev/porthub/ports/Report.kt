package dev.porthub.ports

import java.io.File
import java.io.RandomAccessFile

/** The end of [file], at most [max] bytes of it, from a whole line on. */
internal fun logTail(file: File, max: Int = 256 * 1024): String = RandomAccessFile(file, "r").use { f ->
    val size = f.length()
    val bytes = ByteArray(minOf(size, max.toLong()).toInt())
    f.seek(size - bytes.size)
    f.readFully(bytes)
    val text = String(bytes, Charsets.UTF_8)
    if (size > max) text.substringAfter('\n') else text
}
