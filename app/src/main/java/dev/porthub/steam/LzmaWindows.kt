package dev.porthub.steam

import dev.porthub.diagnostics.Log

/**
 * Caps the memory JavaSteam keeps for LZMA decompression. Its VZipUtil gives every thread that decompresses a chunk
 * an 8 MB window, held in a ThreadLocal for as long as the thread lives. DepotDownloader decompresses on
 * Dispatchers.IO, whose pool grows to dozens of threads under load, so a game whose depot is LZMA-compressed (older
 * games, like Celeste) fills PortHub's 512 MB heap within seconds of downloading and Android ends the process.
 *
 * [install] swaps that ThreadLocal for one that keeps windows for only the [KEPT] most recent threads. A thread that
 * drops out still has its own window for the chunk it's on and asks again for the next, so no window is ever shared
 * between two threads.
 */
object LzmaWindows {
    private const val TAG = "LzmaWindows"
    private const val WINDOW = 8 * 1024 * 1024 // VZipUtil's size: its LZMA reader uses this for dictionaries up to 8 MB
    private const val KEPT = 4

    private class Recent : ThreadLocal<ByteArray>() {
        private val windows = object : LinkedHashMap<Thread, ByteArray>(KEPT + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Thread, ByteArray>?) = size > KEPT
        }

        override fun get(): ByteArray = synchronized(windows) { windows.getOrPut(Thread.currentThread()) { ByteArray(WINDOW) } }
        override fun set(value: ByteArray?) = Unit
        override fun remove() { synchronized(windows) { windows.remove(Thread.currentThread()) } }
    }

    fun install() {
        runCatching {
            val field = Class.forName("in.dragonbra.javasteam.util.VZipUtil").getDeclaredField("windowBufferPool")
            field.isAccessible = true
            field.set(null, Recent())
        }.onFailure { Log.w(TAG, "couldn't cap JavaSteam's LZMA windows", it) }
    }

    /** True once [install] has replaced VZipUtil's pool (for tests and logs). */
    fun installed(): Boolean = runCatching {
        Class.forName("in.dragonbra.javasteam.util.VZipUtil").getDeclaredField("windowBufferPool")
            .apply { isAccessible = true }.get(null) is Recent
    }.getOrDefault(false)
}
