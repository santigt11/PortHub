package dev.porthub.ports

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The app of a game that runs in one of PortHub's own runners, made from the runner's template APK in PortHub's assets. */
class RunnerApk(
    private val template: String,
    /** The template's placeholder package name and title. */
    private val templatePackage: String,
    private val templateTitle: String,
) {
    /** Writes the unsigned app to [out]. [properties]: its porthub.properties. [icon]: null keeps the template's. [assets]: more of them, by path. */
    fun build(
        context: Context, unity: UnityBuilder, out: File, packageName: String, title: String, icon: ByteArray?, properties: String, libs: List<File>,
        assets: Map<String, ByteArray> = emptyMap(),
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
                        if (e.isDirectory || e.name.startsWith("META-INF/")) continue
                        val bytes = tpl.readBytes()
                        when {
                            e.name == "AndroidManifest.xml" -> put(e.name, ResStrings.setVersionCode(ResStrings.rewrite(bytes) { s ->
                                when {
                                    s == templatePackage -> packageName
                                    s.startsWith("$templatePackage.") -> packageName + s.removePrefix(templatePackage)
                                    else -> s
                                }
                            }, (System.currentTimeMillis() / 60_000).toInt()), store = false)
                            e.name == "resources.arsc" -> put(
                                e.name, ResStrings.renameTablePackage(ResStrings.rewrite(bytes) { s -> if (s == templateTitle) title else s }, packageName), store = true,
                            )
                            // The only PNG a template uses is its launcher icon.
                            icon != null && e.name.startsWith("res/") && e.name.endsWith(".png") ->
                                put(e.name, icon, store = e.method == ZipEntry.STORED)
                            else -> put(e.name, bytes, store = e.method == ZipEntry.STORED)
                        }
                    }
                }
            }
            put("assets/porthub.properties", properties.toByteArray(Charsets.UTF_8), store = false)
            for ((name, bytes) in assets) put("assets/$name", bytes, store = false)
            for (f in libs) {
                zip.putNextEntry(ZipEntry("lib/arm64-v8a/${f.name}"))
                f.inputStream().use { it.copyTo(zip, 1 shl 16) }
                zip.closeEntry()
            }
        }
    }
}
