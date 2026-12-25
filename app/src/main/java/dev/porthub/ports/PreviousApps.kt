package dev.porthub.ports

import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException

/** An app PortHub built that a newer one replaced. */
@Serializable
data class PreviousApp(
    val packageName: String,
    val versionCode: Long,
    /** When Android installed it. */
    val installedAt: Long,
    val sha256: String,
    val bytes: Long,
    /** The game build its files came from ([dev.porthub.builds.BuildRecord.fingerprint]). Null: not known. */
    val gameBuild: String? = null,
)

/**
 * The app each game had before its last update, so the player can go back to it. One per recipe, in [dir]. An app only
 * takes the place of the one kept before once its successor is installed: until then it's set aside ([take]).
 */
class PreviousApps(private val dir: File, private val free: (File) -> Long = { it.usableSpace }) {
    private fun folder(id: String) = File(dir, java.net.URLEncoder.encode(id, "UTF-8"))
    private fun apk(id: String) = File(folder(id), "app.apk")
    private fun info(id: String) = File(folder(id), "app.json")
    private fun nextApk(id: String) = File(folder(id), "next.apk")
    private fun nextInfo(id: String) = File(folder(id), "next.json")
    private fun buildFile(id: String) = File(folder(id), "installed.txt")

    /** The app that can be put back; null when there's none. */
    fun get(id: String): PreviousApp? = if (!apk(id).isFile) null else
        runCatching { PortJson.decodeFromString(PreviousApp.serializer(), info(id).readText()) }.getOrNull()?.takeIf { it.bytes == apk(id).length() }

    fun file(id: String): File = apk(id)
    fun bytes(id: String): Long = folder(id).listFiles().orEmpty().sumOf { it.length() }

    /**
     * Sets [app], installed now, aside until [commit]. False when there isn't room to keep it: Android needs as much again
     * to install the new one, and [RESERVE] stays free.
     */
    fun take(id: String, app: File, packageName: String, versionCode: Long, installedAt: Long, sha256: (File) -> String): Boolean {
        discard(id)
        dir.mkdirs()
        val size = app.length()
        if (free(dir) < size * 2 + RESERVE) return false
        folder(id).mkdirs()
        try {
            app.copyTo(nextApk(id), overwrite = true)
            if (nextApk(id).length() != size) throw IOException("The app wasn't copied in full")
            nextInfo(id).writeText(PortJson.encodeToString(PreviousApp.serializer(),
                PreviousApp(packageName, versionCode, installedAt, sha256(nextApk(id)), size, installedBuild(id))))
            return true
        } catch (e: IOException) {
            discard(id)
            throw e
        }
    }

    /** The new app, made from [gameBuild], is installed. What was set aside is the previous one from now on; without any, the older one still is. */
    fun commit(id: String, gameBuild: String?) {
        if (nextInfo(id).isFile) {
            // The old description goes first: a new app must never have it.
            info(id).delete()
            apk(id).delete()
            if (nextApk(id).renameTo(apk(id))) nextInfo(id).renameTo(info(id)) else discard(id)
        }
        folder(id).mkdirs()
        if (gameBuild != null) buildFile(id).writeText(gameBuild) else buildFile(id).delete()
    }

    /** The new app wasn't installed, so the one set aside is still in use. */
    fun discard(id: String) { nextInfo(id).delete(); nextApk(id).delete() }

    /** Drops what was set aside when PortHub was closed in the middle of an install. */
    fun discardAll() = dir.listFiles().orEmpty().forEach { d -> File(d, "next.json").delete(); File(d, "next.apk").delete() }

    /** Whether [take] kept the app that's being replaced. */
    fun setAside(id: String): Boolean = nextInfo(id).isFile

    fun delete(id: String) { info(id).delete(); apk(id).delete() }

    /** The game build the installed app was made from. Null: not known. */
    fun installedBuild(id: String): String? = buildFile(id).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }

    companion object {
        /** Stays free after keeping an app. */
        const val RESERVE = 3L shl 30

        /** Whether [app] can read the game's files that are in place now ([placed]). Null: PortHub doesn't know one of the two. */
        fun fits(app: PreviousApp, placed: String?): Boolean? = if (app.gameBuild == null || placed == null) null else app.gameBuild == placed
    }
}
