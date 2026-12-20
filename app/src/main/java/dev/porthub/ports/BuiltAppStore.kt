package dev.porthub.ports

import kotlinx.serialization.Serializable
import java.io.File

/**
 * The app PortHub built and installed last, with the inputs that made it. Kept next to the cache so tapping
 * "Build again"/"Set up again" with nothing changed neither redoes the build nor asks Android to install it again.
 *
 * Metadata is only valid while the APK file still exists. A different signing key invalidates it (a reinstalled
 * PortHub has a new AndroidKeyStore key and can't update the old app anyway).
 */
@Serializable
data class CachedApp(
    val packageName: String,
    val inputs: String,
    val sha256: String,
    val signer: String,
    val builtAt: Long,
)

/** Persistent store of signed apps built by PortHub, keyed by recipe id. */
class BuiltAppStore(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    private fun stem(recipeId: String): String {
        val safe = recipeId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        return "$safe-${Integer.toHexString(recipeId.hashCode())}"
    }

    fun apk(recipeId: String): File = File(dir, stem(recipeId) + ".apk")
    fun metadata(recipeId: String): File = File(dir, stem(recipeId) + ".json")

    fun record(recipeId: String): CachedApp? = runCatching {
        PortJson.decodeFromString(CachedApp.serializer(), metadata(recipeId).readText())
    }.getOrNull()

    /** The cached record and APK when all of its inputs match; null otherwise. */
    fun find(recipeId: String, packageName: String, inputs: String, signer: String): CachedApp? {
        val cached = record(recipeId) ?: return null
        if (cached.packageName != packageName || cached.inputs != inputs || cached.signer != signer) return null
        if (!apk(recipeId).isFile) return null
        return cached
    }

    fun list(recipeId: String): List<File> = listOf(apk(recipeId), metadata(recipeId)).filter { it.isFile }

    fun forget(recipeId: String) {
        apk(recipeId).delete()
        metadata(recipeId).delete()
    }

    /**
     * Stores [apk] and its metadata. The APK is moved when possible (same private storage); the metadata is written
     * after the APK and renamed into place, so a half-written file is never treated as a valid cached app.
     */
    fun commit(recipeId: String, packageName: String, inputs: String, signer: String, apk: File, sha256: String, builtAt: Long = now()): CachedApp? {
        if (!apk.isFile) return null
        val dest = apk(recipeId)
        val tmp = File(dir, dest.name + ".tmp")
        val meta = metadata(recipeId)
        val metaTmp = File(dir, meta.name + ".tmp")
        return try {
            dir.mkdirs()
            if (apk.canonicalFile != dest.canonicalFile) {
                tmp.delete()
                if (!apk.renameTo(tmp)) {
                    apk.inputStream().use { input -> tmp.outputStream().use { output -> input.copyTo(output, bufferSizeFor(apk.length())) } }
                }
                check(tmp.renameTo(dest)) { "Couldn't store the built app" }
                apk.delete()
            }
            val cached = CachedApp(packageName, inputs, sha256, signer, builtAt)
            metaTmp.writeText(PortJson.encodeToString(CachedApp.serializer(), cached))
            check(metaTmp.renameTo(meta)) { "Couldn't store the build metadata" }
            cached
        } catch (_: Throwable) {
            tmp.delete()
            metaTmp.delete()
            null
        }
    }
}
