package dev.porthub.builds

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** The download isn't the build a recipe needs. The files are kept; [message] says what differs. */
open class WrongBuildException(message: String) : IOException(message)

/** Not a wrong build of the game, but another game. */
class OtherGameException(message: String) : WrongBuildException(message)

/** Decides whether files on the device are the build a recipe needs. No Android types, so it's all unit tested. */
object BuildCheck {

    /** Whether a finished download can be used for [request] as it is; null: yes, else what's different. */
    fun mismatch(record: BuildRecord, request: BuildRequest, account: String?): String? {
        val have = record.request
        return when {
            have.product != request.product -> "it's a different store product"
            have.platform != request.platform -> "it's ${have.label}, and this needs ${request.label}"
            have.branch != request.branch -> "it's from branch ${have.branch}, and this needs ${request.branch}"
            have.selection != request.selection -> "it has a different set of files than this needs"
            // Not signed in (or not yet known) says nothing about whose download it is.
            account != null && record.account != null && record.account != account -> "another account downloaded it"
            else -> null
        }
    }

    /**
     * The files of [build] that aren't in place. [locate] says where a file should be (null: nowhere). Sizes are always
     * compared, contents only with [contents], which reads every file.
     */
    fun damaged(
        files: List<FileEntry>, contents: Boolean, onProgress: (Long) -> Unit = {}, locate: (String) -> File?,
    ): List<String> {
        var done = 0L
        // Steam depots may list one path twice; whichever version is there is fine.
        return files.groupBy { it.path.lowercase() }.values.mapNotNull { versions ->
            val f = locate(versions.first().path)?.takeIf { it.isFile }
            val size = f?.length()
            val sameSize = versions.filter { it.size == size }
            // An empty file that isn't there changes nothing, and the downloaders may not create it.
            val ok = f == null && versions.any { it.size == 0L } || f != null && sameSize.isNotEmpty() &&
                (!contents || sameSize.any { it.hash.isEmpty() } || sameSize.any { hash(f, it.hash.substringBefore(':')) == it.hash })
            done += size ?: 0
            onProgress(done)
            versions.first().path.takeUnless { ok }
        }
    }

    /** [file]'s hash as "algorithm:hex", or null for an algorithm that can't be computed here. */
    fun hash(file: File, algorithm: String): String? = file.inputStream().use { hash(it, algorithm) }

    /** The hash of what [input] holds, read to its end. [step] runs before every piece. */
    fun hash(input: java.io.InputStream, algorithm: String, step: () -> Unit = {}): String? {
        val md = when (algorithm) {
            "sha1" -> MessageDigest.getInstance("SHA-1")
            "sha256" -> MessageDigest.getInstance("SHA-256")
            "md5" -> MessageDigest.getInstance("MD5")
            "crc32" -> {
                val crc = java.util.zip.CRC32()
                val buf = ByteArray(1 shl 18)
                while (true) { step(); val n = input.read(buf); if (n < 0) break; crc.update(buf, 0, n) }
                return "crc32:%08x".format(crc.value)
            }
            else -> return null
        }
        val buf = ByteArray(1 shl 18)
        while (true) { step(); val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        return "$algorithm:${md.digest().hex()}"
    }

    /**
     * Whether a download has the same game code as one the setup was tested with, whichever store it's from. [tested] is
     * [dev.porthub.ports.Recipe.tested]. Null: nothing is known to compare with. A file is only read when its store listed another
     * kind of hash.
     */
    fun tested(tested: Map<String, List<String>>, files: List<FileEntry>, locate: (String) -> File?): Boolean? =
        testedBy(tested, files) { path, kind -> locate(path)?.takeIf { it.isFile }?.let { hash(it, kind) } }

    /** [tested], with [hashOf] giving a file's hash of one kind; null when there's no such file. */
    fun testedBy(tested: Map<String, List<String>>, files: List<FileEntry>, hashOf: (path: String, kind: String) -> String?): Boolean? {
        if (tested.isEmpty()) return null
        return tested.all { (path, hashes) ->
            // A store may put the whole game a folder deeper.
            val entry = files.filter { it.path.equals(path, ignoreCase = true) || it.path.endsWith("/$path", ignoreCase = true) }.minByOrNull { it.path.length }
            val listed = entry?.hash.orEmpty().lowercase()
            val kinds = hashes.map { it.substringBefore(':') }.distinct()
            if (listed.substringBefore(':') in kinds) listed in hashes
            else kinds.any { hashOf(entry?.path ?: path, it) in hashes }
        }
    }

    /** Files left in [dir] from an earlier build that the store no longer lists in [files]. */
    fun stale(dir: File, files: List<FileEntry>): List<File> {
        val keep = files.mapTo(HashSet()) { it.path.lowercase() }
        return dir.walkTopDown().onEnter { it == dir || !(it.parentFile == dir && it.name.startsWith(".")) }
            .filter { it.isFile && it.relativeTo(dir).invariantSeparatorsPath.lowercase() !in keep }.toList()
    }

    /**
     * What [before] put in [dest] and [now] doesn't have. Only files still as they were copied: one with another size was
     * changed by the port or the player, and isn't listed.
     */
    fun leftBehind(dest: File, before: List<FileEntry>, now: List<FileEntry>): List<File> {
        val keep = now.mapTo(HashSet()) { it.path.lowercase() }
        val root = dest.canonicalFile
        return before.filter { it.path.lowercase() !in keep }.map { File(root, it.path) to it.size }
            .filter { (f, size) -> f.isFile && f.length() == size && f.canonicalFile.startsWith(root) }.map { it.first }.distinct()
    }

    /** Throws [WrongBuildException] when the downloaded files contradict what [request] asked for. */
    fun requirePlatform(found: BuildInspection, request: BuildRequest, game: String) {
        // Linux builds of .NET games hold Windows programs too, and many ports only read data: refuse only a
        // build whose programs are all for other systems.
        if (found.platforms.isEmpty() || request.platform in found.platforms) return
        throw WrongBuildException(
            "This copy of $game is the ${found.platforms.joinToString(" and ") { it.label }} build, and this port needs " +
                "${request.label}. Your download was kept.",
        )
    }

    /** Throws when a Unity game isn't built with the engine version and scripting backend its player is for. */
    fun requireUnity(found: BuildInspection, version: String, il2cpp: Boolean, game: String) {
        if (found.unity != null && found.unity != version) throw WrongBuildException(
            "This copy of $game is built with Unity ${found.unity}, and PortHub's setup is for $version. The game was " +
                "probably updated, so PortHub needs an update too. Your download was kept.",
        )
        if (found.il2cpp != null && found.il2cpp != il2cpp) throw WrongBuildException(
            "This copy of $game uses Unity's ${if (found.il2cpp) "IL2CPP" else "Mono"} build type, and PortHub's setup is " +
                "for ${if (il2cpp) "IL2CPP" else "Mono"}. Your download was kept.",
        )
    }

    /** Throws when a GameMaker game's code is compiled for the system it came from, which a GameMaker runner can't play. */
    fun requireBytecode(found: BuildInspection, game: String) {
        if (found.gameMaker?.compiled == true) throw WrongBuildException(
            "This copy of $game is compiled for the system it was made for (GameMaker calls it YYC), and the runner this setup uses can't " +
                "play that kind. The game was probably updated. Your download was kept.",
        )
    }

    /** Throws when a .NET game is made with a framework that only Windows has, which a .NET runner can't play. */
    fun requirePortable(found: BuildInspection, game: String) {
        val framework = found.framework ?: return
        if (!framework.portable) throw WrongBuildException(
            "This copy of $game is made with ${framework.label}, which only works on Windows. The setup needs a version made with FNA or " +
                "MonoGame for OpenGL. Your download was kept.",
        )
    }

    /**
     * The one of [variants] that [record]'s download is. Throws when none fits, or when several do: guessing between them
     * would apply patches made for another build. [found] and [locate] read the files themselves.
     */
    fun match(variants: List<BuildVariant>, record: BuildRecord, found: BuildInspection, locate: (String) -> File?, game: String): BuildVariant {
        val why = LinkedHashMap<String, String>()
        val fits = variants.filter { v ->
            val reason = when {
                v.stores.isNotEmpty() && record.request.product.store !in v.stores ->
                    "is for ${v.stores.joinToString(" or ") { it.label }}"
                v.platform != record.request.platform -> "needs the ${v.platform.label} build"
                v.unity != null && v.unity != found.unity -> "needs Unity ${v.unity}, and this is ${found.unity ?: "not a Unity build"}"
                else -> v.requiredFiles.firstOrNull { locate(it)?.isFile != true }?.let { "needs $it" }
                    ?: v.fingerprints.entries.firstOrNull { (path, hash) ->
                        val f = locate(path)?.takeIf { it.isFile }
                        f == null || hash(f, hash.substringBefore(':')) != hash.lowercase()
                    }?.let { "has a different ${it.key}" }
            }
            if (reason != null) why[v.id] = reason
            reason == null
        }
        return when (fits.size) {
            1 -> fits.single()
            0 -> throw WrongBuildException(
                "PortHub doesn't know this build of $game: " + why.entries.joinToString("; ") { "${it.key} ${it.value}" } +
                    ". Your download was kept.",
            )
            else -> throw WrongBuildException(
                "This build of $game fits more than one setup (${fits.joinToString { it.id }}), so PortHub can't tell which to use. " +
                    "Your download was kept.",
            )
        }
    }
}
