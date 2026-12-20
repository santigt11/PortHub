package dev.porthub.ports

import java.io.File

/**
 * `pmu android-data` writes the game's Android data tree under its `--out` folder. For Mono64 games that
 * produce streaming bundles (ConvertStreaming), writing that multi-GB output to internal storage only to copy it
 * again into shared storage doubles the I/O and needs the space twice. Instead [dir] is the staging output inside
 * the game's shared folder (same file system as its StreamingAssets), so moving the finished entries there is a
 * rename and `assets/bin` stays available for the APK until the build ends.
 */
internal object AndroidStage {
    const val DIR = ".porthub-android-build"
    const val MARKER = ".porthub-android"
    const val REPORT = "android_data_report.json"
    const val ASSEMBLY = "bin/Data/Managed/Assembly-CSharp.dll"

    fun dir(shared: File) = File(shared, DIR)

    fun assets(stage: File, folder: String) = File(stage, "$folder/assets")

    /** pmu writes [REPORT] only after the whole run succeeds; its managed assembly shows the tree is there. */
    fun isDone(stage: File, assets: File) = File(stage, REPORT).isFile && File(assets, ASSEMBLY).isFile

    /** Everything pmu staged except `bin`, which stays for video fixes, patches and the APK. */
    fun entries(assets: File): List<File> =
        assets.listFiles().orEmpty().filter { it.name != "bin" }.sortedBy { it.name }

    /**
     * Moves the staged entries into [dest] (StreamingAssets) and writes the conversion marker. Both are on the
     * same file system, so directories are renamed rather than copied. Idempotent: entries already moved are
     * simply gone from [assets], so an interrupted run continues with what is left and writes the marker at the
     * end. Returns how many top-level entries were moved.
     */
    fun moveInto(assets: File, dest: File, signature: String, onProgress: (Long, Long) -> Unit = { _, _ -> }): Int {
        dest.mkdirs()
        val entries = entries(assets)
        if (entries.isEmpty()) {
            File(dest, MARKER).writeText(signature)
            return 0
        }
        val sizes = entries.associateWith { sizeOf(it) }
        val total = sizes.values.sum().coerceAtLeast(1L)
        var done = 0L
        for (entry in entries) {
            val target = File(dest, entry.name)
            if (target.exists()) target.deleteRecursively()
            if (!entry.renameTo(target)) {
                copyTree(entry, target)
                entry.deleteRecursively()
            }
            done += sizes.getValue(entry)
            onProgress(done, total)
        }
        File(dest, MARKER).writeText(signature)
        return entries.size
    }

    fun cleanup(shared: File) {
        dir(shared).deleteRecursively()
    }

    private fun sizeOf(f: File): Long =
        if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun copyTree(src: File, dest: File) {
        if (src.isFile) {
            dest.parentFile?.mkdirs()
            copyFileFast(src, dest)
            return
        }
        src.walkTopDown().filter { it.isFile }.forEach { f ->
            val to = File(dest, f.relativeTo(src).invariantSeparatorsPath)
            to.parentFile?.mkdirs()
            copyFileFast(f, to)
        }
    }
}
