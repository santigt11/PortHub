package dev.porthub.ports

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Builds a port's APK with the player's game inside ([EmbedSpec]): the port's release APK as it is, plus the game
 * files under assets/<assetsDir>/, signed with PortHub's game-signing key ([UnityBuilder.sign]). The port imports
 * the game by itself the first time it opens (CelesteAndroid's "personal APK"). The build stays on this device.
 *
 * Once the port has imported the game, the copy inside the APK is dead weight. [build] without files makes the
 * same APK with no game in it, signed with the same key and with the same versionCode, so it installs over the
 * big one as an update and the port keeps its data (the imported game and saves).
 */
class EmbedBuilder(
    private val context: Context,
    private val signer: UnityBuilder,
    /** Which PortHub the game's app answers ([PortBridge.hostProperties]). */
    private val hostProperties: () -> String = { "" },
) {
    private val work get() = File(context.cacheDir, "embed").apply { mkdirs() }

    internal fun hostPropertiesText(): String = hostProperties()

    /** Where the port's release APK is kept, for the slim rebuild later (a few tens of MB). */
    fun baseApk(recipe: Recipe): File = File(File(context.filesDir, "embed").apply { mkdirs() }, "${recipe.id}-base.apk")

    /** The files [build] embeds: [plan]'s files minus [EmbedSpec.exclude]. */
    fun embedded(plan: DataPlacer.Plan, spec: EmbedSpec): List<Pair<File, String>> {
        val excluded = spec.exclude.map(DataPlacer::globToRegex)
        return plan.files.filterNot { (_, rel) -> excluded.any { it.matches(rel) } }
    }

    /**
     * Writes [recipe]'s port APK from [baseApk] with [files] (file, path relative to the game folder) under
     * assets/<assetsDir>/, signs it and returns it. Empty [files]: the slim APK. Game files are stored uncompressed
     * (they hardly compress, and copying is faster than deflating a gigabyte on the phone).
     */
    suspend fun build(
        recipe: Recipe,
        files: List<Pair<File, String>>,
        progress: (Float?, String) -> Unit,
        extraAssets: Map<String, ByteArray> = emptyMap(),
        extraFiles: Map<String, File> = emptyMap(),
        icon: ByteArray? = null,
    ): File =
        withContext(Dispatchers.IO) {
            val spec = requireNotNull(recipe.embed) { "${recipe.name} doesn't import an embedded game" }
            val base = baseApk(recipe)
            check(base.isFile) { "${recipe.name}'s APK isn't downloaded" }
            val unsigned = File(work, "${recipe.id}-unsigned.apk")
            val signed = File(work, "${recipe.id}.apk")
            val total = files.sumOf { it.first.length() }.coerceAtLeast(1)
            var done = 0L
            try {
                val counter = UnityBuilder.CountingStream(BufferedOutputStream(unsigned.outputStream(), 1 shl 16))
                ZipOutputStream(counter).use { zip ->
                    ZipInputStream(base.inputStream().buffered()).use { src ->
                        while (true) {
                            val e = src.nextEntry ?: break
                            // The old signature goes (PortHub signs again); so does anything already under the game folder.
                            if (e.isDirectory || e.name.startsWith("META-INF/") || e.name.startsWith("assets/${spec.assetsDir}/") ||
                                e.name in extraAssets || e.name in extraFiles) continue
                            // The runner's only PNG is its launcher icon.
                            val bytes = if (icon != null && e.name.startsWith("res/") && e.name.endsWith(".png")) icon else src.readBytes()
                            val out = ZipEntry(e.name)
                            if (e.method == ZipEntry.STORED) {
                                // Kept stored and 4-byte aligned (Android 11+ refuses an unaligned resources.arsc).
                                signer.storedEntry(out, bytes.size.toLong(), CRC32().apply { update(bytes) }.value, counter.count, e.name)
                            }
                            zip.putNextEntry(out); zip.write(bytes); zip.closeEntry()
                        }
                    }
                    // Runner-provided files added at setup time (porthub.properties, AdrenoTools hooks).
                    for ((name, bytes) in extraAssets) {
                        val out = ZipEntry(name)
                        zip.putNextEntry(out); zip.write(bytes); zip.closeEntry()
                    }
                    for ((name, f) in extraFiles) {
                        val out = ZipEntry(name)
                        signer.storedEntry(out, f.length(), crc(f), counter.count, name)
                        zip.putNextEntry(out)
                        f.inputStream().use { it.copyTo(zip, bufferSizeFor(f.length())) }
                        zip.closeEntry()
                    }
                    val gate = ProgressGate()
                    for ((f, rel) in files) {
                        coroutineContext.ensureActive()
                        val name = "assets/${spec.assetsDir}/$rel"
                        val e = ZipEntry(name)
                        signer.storedEntry(e, f.length(), crc(f), counter.count, name)
                        zip.putNextEntry(e)
                        f.inputStream().use { it.copyTo(zip, bufferSizeFor(f.length())) }
                        zip.closeEntry()
                        done += f.length()
                        if (gate.ready(done >= total)) {
                            progress(done.toFloat() / total, "Adding ${recipe.game ?: recipe.name} to its app: $rel")
                        }
                    }
                }
                progress(null, "Signing ${recipe.game ?: recipe.name}'s app")
                signer.sign(unsigned, signed)
            } finally {
                unsigned.delete()
            }
            signed
        }

    private fun crc(f: File): Long {
        val c = CRC32()
        val buf = ByteArray(bufferSizeFor(f.length()))
        f.inputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; c.update(buf, 0, n) } }
        return c.value
    }
}
