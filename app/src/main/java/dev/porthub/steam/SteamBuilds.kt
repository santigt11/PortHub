package dev.porthub.steam

import dev.porthub.builds.BuildPaths
import dev.porthub.builds.FileEntry
import dev.porthub.builds.StoreBuild
import dev.porthub.builds.hex
import dev.porthub.ports.DataPlacer
import `in`.dragonbra.javasteam.enums.EDepotFileFlag
import `in`.dragonbra.javasteam.types.DepotManifest
import `in`.dragonbra.javasteam.types.FileData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Reads which build a Steam download is from DepotDownloader's own record: .DepotDownloader/depot.config names each depot's
 * manifest, and the manifests beside it list every file with its SHA-1.
 */
object SteamBuilds {

    /** Every file named in the lists Steam sent for the download in [dir], which may still be running. */
    fun listed(dir: File): Set<String> = File(dir, ".DepotDownloader").listFiles { f -> f.extension == "manifest" }.orEmpty().flatMap { list ->
        runCatching {
            DepotManifest.loadFromFile(list.path)!!.files.filter { EDepotFileFlag.Directory !in it.flags }.map { BuildPaths.normalize(it.fileName) }
        }.getOrDefault(emptyList())
    }.toSet()

    /** How many bytes each depot of the download in [dir] has, counting only the files that match [globs] when there are any. */
    fun sizes(dir: File, globs: List<String> = emptyList()): Map<Int, Long> =
        perDepot(dir, globs) { it.totalSize }

    /** Compressed bytes each depot of the download in [dir] has (what Steam's progress counter counts). */
    fun compressedSizes(dir: File, globs: List<String> = emptyList()): Map<Int, Long> =
        perDepot(dir, globs) { file -> file.chunks.sumOf { it.compressedLength.toLong() } }

    private fun perDepot(dir: File, globs: List<String>, sum: (FileData) -> Long): Map<Int, Long> {
        val wanted = globs.map(DataPlacer::globToRegex)
        return File(dir, ".DepotDownloader").listFiles { f -> f.extension == "manifest" }.orEmpty().mapNotNull { list ->
            runCatching {
                list.name.substringBefore('_').toInt() to DepotManifest.loadFromFile(list.path)!!.files
                    .filter { f -> wanted.isEmpty() || BuildPaths.normalize(f.fileName).let { path -> wanted.any { it.matches(path) } } }
                    .sumOf(sum)
            }.getOrNull()
        }.toMap()
    }

    /** Null when the record is missing or can't be read: then nothing is known about the files. */
    fun read(dir: File, globs: List<String> = emptyList()): StoreBuild? = runCatching {
        val record = File(dir, ".DepotDownloader")
        val ids = Json.parseToJsonElement(File(record, "depot.config").readText()).jsonObject["installedManifestIDs"]!!
            // Manifest ids are unsigned 64-bit numbers; JavaSteam writes them as signed.
            .jsonObject.mapValues { it.value.jsonPrimitive.content.toLong() }
        val wanted = globs.map(DataPlacer::globToRegex)
        val files = ids.flatMap { (depot, id) ->
            val file = File(record, "${depot}_${id.toULong()}.manifest").takeIf { it.isFile } ?: File(record, "${depot}_$id.manifest")
            DepotManifest.loadFromFile(file.path)!!.files.filter { EDepotFileFlag.Directory !in it.flags && it.linkTarget.isNullOrEmpty() }
                .map { FileEntry(BuildPaths.normalize(it.fileName), it.totalSize, if (it.totalSize == 0L) "" else "sha1:" + it.fileHash.hex()) }
        }.filter { f -> wanted.isEmpty() || wanted.any { it.matches(f.path) } }
        if (files.isEmpty()) null else StoreBuild(manifests = ids.mapValues { it.value.toULong().toString() }, files = files)
    }.getOrNull()
}
