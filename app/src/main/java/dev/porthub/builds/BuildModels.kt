package dev.porthub.builds

import dev.porthub.store.Store
import kotlinx.serialization.Serializable
import java.security.MessageDigest

/** The system a game's files were built for. [steam] is Steam's own name for it. */
enum class Platform(val label: String, val steam: String) {
    WINDOWS("Windows", "windows"), LINUX("Linux", "linux"), MACOS("macOS", "macos");

    companion object {
        fun of(os: String): Platform? = entries.firstOrNull { it.steam.equals(os, ignoreCase = true) }
    }
}

/**
 * The id a store sells a game under. Ids are only unique inside one store: Steam's 274520 and GOG's 274520 are different
 * games. Epic needs all three of its ids to name a product ([id] is its app name).
 */
@Serializable
data class StoreProductRef(
    val store: Store,
    val id: String,
    val namespace: String? = null,
    val catalogItemId: String? = null,
)

/** Which build of a game a recipe needs, before anything is downloaded. */
@Serializable
data class BuildRequest(
    val product: StoreProductRef,
    val platform: Platform = Platform.WINDOWS,
    /** Steam's "64" or "32"; null: any. */
    val arch: String? = null,
    val branch: String? = null,
    val depots: List<Int> = emptyList(),
    /** Globs of the only files wanted; empty: all. */
    val files: List<String> = emptyList(),
    /** The files come from a folder of the player's own, not from [product]'s store. */
    val local: Boolean = false,
) {
    /** Two requests with the same selection are answered by the same download. The order of depots and globs doesn't matter. */
    val selection: String get() = listOf(
        product.store.name, product.id, product.namespace.orEmpty(), product.catalogItemId.orEmpty(), platform.name,
        arch.orEmpty(), branch.orEmpty(), depots.distinct().sorted().joinToString(","), files.distinct().sorted().joinToString("\n"),
    ).joinToString("|") + if (local) "|local" else ""

    /** "the Linux build (branch beta)", for messages. */
    val label: String get() = "the ${platform.label} build" +
        (branch?.takeIf { it != "public" }?.let { " (branch $it)" } ?: "")
}

/** One file of a build. [hash] is "algorithm:hex" as the store lists it; empty when it lists none. */
@Serializable
data class FileEntry(val path: String, val size: Long, val hash: String = "")

/** The exact build a store served: what makes two downloads of the same game different. */
@Serializable
data class StoreBuild(
    /** GOG's build id or Epic's build version; null for Steam, which versions each depot on its own. */
    val buildId: String? = null,
    val version: String? = null,
    /** Depot -> manifest id (Steam, GOG), or "manifest" -> its SHA-1 (Epic). */
    val manifests: Map<String, String> = emptyMap(),
    val files: List<FileEntry> = emptyList(),
)

/** A finished download: what was asked for, what the store sent, and for whom. Written only once every file is there. */
@Serializable
data class BuildRecord(
    val request: BuildRequest,
    val build: StoreBuild,
    /** A hash of the account that downloaded it ([accountKey]); null when it wasn't known. */
    val account: String? = null,
    val fingerprint: String,
    val savedAt: Long = 0,
    val schema: Int = 1,
) {
    companion object {
        fun of(request: BuildRequest, build: StoreBuild, account: String?, savedAt: Long = 0) =
            BuildRecord(request, build, account, fingerprint(request, build.files), savedAt)

        /** The same files from the same kind of build give the same fingerprint, in whatever order the store lists them. */
        fun fingerprint(request: BuildRequest, files: List<FileEntry>): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update("${request.platform}\n".toByteArray())
            files.map { "${it.path}\u0000${it.size}\u0000${it.hash}\n" }.sorted().forEach { md.update(it.toByteArray()) }
            return md.digest().hex()
        }
    }
}

/**
 * A build a recipe is known to work with. Recipes without any accept what their older fields describe. Hashes come from
 * files someone owned and inspected, never from guesses.
 */
@Serializable
data class BuildVariant(
    val id: String,
    /** Empty: any store. */
    val stores: List<Store> = emptyList(),
    val platform: Platform = Platform.WINDOWS,
    /** The exact Unity version, for Unity games. */
    val unity: String? = null,
    /** File -> its hash ("sha1:…", "sha256:…"); every one must match. */
    val fingerprints: Map<String, String> = emptyMap(),
    val requiredFiles: List<String> = emptyList(),
)

/** Names an account in [BuildRecord] without storing its id. */
fun accountKey(store: Store, id: String): String =
    MessageDigest.getInstance("SHA-256").digest("${store.name}:$id".toByteArray()).hex().take(16)

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
