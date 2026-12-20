package dev.porthub.ports

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** Buffer for copies of games and APKs on the device (Kotlin's default is 8 KB). */
internal const val COPY_BUFFER_SIZE = 1 shl 20

/** Big enough for multi-GB copies without allocating 1 MB for every small file. */
internal fun bufferSizeFor(bytes: Long): Int = when {
    bytes >= 8L shl 20 -> COPY_BUFFER_SIZE
    bytes >= 256L shl 10 -> 256 shl 10
    else -> 16 shl 10
}

internal fun InputStream.copyLarge(out: OutputStream) {
    copyTo(out, COPY_BUFFER_SIZE)
}

/** Set when the platform call isn't available (host tests) or the file system rejected it. */
private val nativeCopyUnavailable = AtomicBoolean(false)
private val nativeLinkUnavailable = AtomicBoolean(false)

/**
 * Copies a file with a large buffer (Kotlin's [File.copyTo] defaults to 8 KB). On Android it first asks the
 * kernel to move the bytes with `sendfile(2)`, which avoids copying them through user space (less CPU and heat
 * for multi-GB game data); any kernel error falls back to the buffered copy from the start.
 */
internal fun copyFileFast(from: File, to: File) {
    if (copyFileKernel(from, to)) return
    from.inputStream().use { input ->
        to.outputStream().use { output -> input.copyTo(output, bufferSizeFor(from.length())) }
    }
}

private fun copyFileKernel(from: File, to: File): Boolean {
    if (nativeCopyUnavailable.get()) return false
    val input = FileInputStream(from)
    try {
        val output = FileOutputStream(to)
        try {
            val size = from.length()
            if (size <= 0L) return true
            var remaining = size
            var retries = 0
            while (remaining > 0L) {
                val copied = try {
                    Os.sendfile(output.fd, input.fd, null, remaining)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EINTR && retries++ < 5) continue
                    // A file system or kernel without sendfile/this pair: copy every file with Java from now on.
                    nativeCopyUnavailable.set(true)
                    return false
                }
                if (copied <= 0L) {
                    nativeCopyUnavailable.set(true)
                    return false
                }
                remaining -= copied
            }
            return true
        } catch (t: Throwable) {
            // Host unit tests use the stub android.jar (Os throws "Stub!"): use the Java copy from now on.
            nativeCopyUnavailable.set(true)
            return false
        } finally {
            runCatching { output.close() }
        }
    } finally {
        runCatching { input.close() }
    }
}

/**
 * Hardlinks [from] to [to] when they're on the same file system, so a copy can share the existing blocks
 * instead of writing them again (and the caller deletes the link when done, never the source). Returns false
 * when the kernel refuses it (EXDEV for different mounts, EPERM, or the host-test stub), for the caller to copy.
 */
internal fun linkFileFast(from: File, to: File): Boolean {
    if (nativeLinkUnavailable.get()) return false
    to.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
    return try {
        Os.link(from.path, to.path)
        // Guard against a stubbed Os (host tests) that returns without linking.
        to.exists() && to.length() == from.length()
    } catch (e: ErrnoException) {
        // EXDEV/EPERM/EACCES/EOPNOTSUPP: this pair of folders can't share a link; the caller copies instead.
        false
    } catch (t: Throwable) {
        nativeLinkUnavailable.set(true)
        false
    }
}

internal fun copyInputStreamToFile(input: InputStream, to: File) {
    to.outputStream().use { output -> input.copyLarge(output) }
}

/** Limits frequent progress notifications (to one every [intervalMs]) while always letting the final one through. */
internal class ProgressGate(private val intervalMs: Long = 150) {
    private var last = 0L

    fun ready(final: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (final || now - last >= intervalMs) {
            last = now
            return true
        }
        return false
    }
}
