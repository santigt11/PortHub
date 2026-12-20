package dev.porthub.ports

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Writes a runner app's signed-ready APK from one of PortHub's template APKs: fills in the game's package name,
 * title, icon and [UnityBuilder] versionCode, and adds porthub.properties, extra assets and native libraries.
 * The caller signs the output with [UnityBuilder.sign].
 */
object TemplateApk {
    /**
     * [template] is the APK path under PortHub's assets. [libs] maps names inside lib/arm64-v8a/ to files; [assets]
     * maps paths under assets/ to paths in PortHub's assets (e.g. "keepdriving/stub-x64" -> "assets/stub-x64").
     */
    fun write(
        context: Context,
        unity: UnityBuilder,
        out: File,
        template: String,
        templatePackage: String,
        templateTitle: String,
        packageName: String,
        title: String,
        icon: ByteArray?,
        properties: String,
        libs: Map<String, File>,
        assets: Map<String, String> = emptyMap(),
    ) {
        val counter = UnityBuilder.CountingStream(BufferedOutputStream(out.outputStream(), 1 shl 16))
        ZipOutputStream(counter).use { zip ->
            fun put(name: String, bytes: ByteArray, store: Boolean) {
                val e = ZipEntry(name)
                if (store) unity.storedEntry(e, bytes.size.toLong(), CRC32().apply { update(bytes) }.value, counter.count, name)
                zip.putNextEntry(e); zip.write(bytes); zip.closeEntry()
            }
            context.assets.open(template).use { raw ->
                ZipInputStream(raw).use { tpl ->
                    while (true) {
                        val e = tpl.nextEntry ?: break
                        if (e.isDirectory || e.name.startsWith("META-INF/") || e.name == "assets/porthub.properties") continue
                        val bytes = tpl.readBytes()
                        when {
                            e.name == "AndroidManifest.xml" -> put(e.name, ResStrings.setVersionCode(ResStrings.rewrite(bytes) { s ->
                                when {
                                    s == templatePackage -> packageName
                                    s.startsWith("$templatePackage.") -> packageName + s.removePrefix(templatePackage)
                                    else -> s
                                }
                            }, (System.currentTimeMillis() / 60_000).toInt()), store = false)
                            e.name == "resources.arsc" -> put(e.name, ResStrings.renameTablePackage(
                                ResStrings.rewrite(bytes) { s -> if (s == templateTitle) title else s },
                                packageName,
                            ), store = true)
                            // The template's only PNG is its launcher icon.
                            icon != null && e.name.startsWith("res/") && e.name.endsWith(".png") ->
                                put(e.name, icon, store = e.method == ZipEntry.STORED)
                            else -> put(e.name, bytes, store = e.method == ZipEntry.STORED)
                        }
                    }
                }
            }
            put("assets/porthub.properties", properties.toByteArray(Charsets.UTF_8), store = false)
            // Runner libraries/assets are already large binaries: fastest deflate saves build CPU and heat on the phone.
            zip.setLevel(Deflater.BEST_SPEED)
            for ((asset, name) in assets) {
                val e = ZipEntry(name)
                zip.putNextEntry(e)
                context.assets.open(asset).use { it.copyTo(zip, COPY_BUFFER_SIZE) }
                zip.closeEntry()
            }
            for ((name, f) in libs) {
                val e = ZipEntry(libPath(name))
                zip.putNextEntry(e)
                f.inputStream().use { it.copyTo(zip, bufferSizeFor(f.length())) }
                zip.closeEntry()
            }
        }
    }

    /** Entry path for a runner library; callers may pass either a bare name or a full lib/ path. */
    internal fun libPath(name: String): String =
        if (name.startsWith("lib/")) name else "lib/arm64-v8a/$name"
}
