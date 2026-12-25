package dev.porthub.saves

import dev.porthub.steam.SteamCloudSaves.CloudFile

/** A save file on the device. [sha]: SHA-1 in lower-case hex, as Steam lists its files. */
data class LocalSave(val path: String, val size: Long, val modified: Long, val sha: String)

/** One of the two copies of a game's saves. */
enum class Side { DEVICE, CLOUD }

/**
 * What a sync would do, for all of a game's saves together. Games split a save over several files that belong together, so
 * one sync only ever goes one way: files are never taken partly from the device and partly from the cloud.
 *
 * Paths are relative to the port's save folder and compared without case, as Android's shared storage does.
 */
data class SavePlan(
    /** Where the newer saves are; null when nothing differs, or when that can't be told ([ask]). */
    val from: Side?,
    /** Both copies changed, or they differ and were never synced: only the player knows which to keep. */
    val ask: Boolean,
    /** Files the cloud has that differ from the device's or aren't on it. */
    val download: List<CloudFile>,
    /** Files the device has that differ from the cloud's, and new ones that can be sent. */
    val upload: List<LocalSave>,
    val same: Int,
    /** On the device and once synced, but gone from the cloud. Never deleted, and never sent back unasked. */
    val goneFromCloud: List<String>,
    val newestDevice: Long,
    val newestCloud: Long,
    val deviceFiles: Int,
    val deviceBytes: Long,
    val cloudFiles: Int,
    val cloudBytes: Long,
    val neverSynced: Boolean,
) {
    val nothingToDo get() = from == null && !ask

    companion object {
        /** [cloud]: path in the save folder -> the cloud's file. [base]: path -> SHA-1 at the last finished sync. [fresh]:
         * files only the device has that the cloud can take; they go along with an upload, and are no reason to ask. */
        fun of(device: List<LocalSave>, cloud: Map<String, CloudFile>, base: Map<String, String>, fresh: List<LocalSave> = emptyList()): SavePlan {
            val here = device.associateBy { it.path.lowercase() }
            val there = cloud.entries.associate { it.key.lowercase() to it.value }
            val synced = base.mapKeys { it.key.lowercase() }
            val download = ArrayList<CloudFile>(); val upload = ArrayList<LocalSave>(); val gone = ArrayList<String>()
            var same = 0
            var deviceChanged = false; var cloudChanged = false
            for (path in here.keys + there.keys) {
                val d = here[path]; val c = there[path]; val b = synced[path]
                when {
                    c == null -> if (b != null) gone += d!!.path // else a file PortHub has no cloud name for
                    d == null -> { download += c; cloudChanged = true }
                    d.sha == c.hex -> same++
                    else -> {
                        download += c; upload += d
                        if (d.sha != b) deviceChanged = true
                        if (c.hex != b) cloudChanged = true
                    }
                }
            }
            // Only files the device doesn't have yet: nothing to choose between.
            val ask = deviceChanged && cloudChanged
            if (!cloudChanged && fresh.isNotEmpty()) deviceChanged = true
            return SavePlan(
                from = when { ask -> null; cloudChanged -> Side.CLOUD; deviceChanged -> Side.DEVICE; else -> null },
                ask = ask, download = download, upload = upload + fresh, same = same, goneFromCloud = gone,
                newestDevice = (device + fresh).maxOfOrNull { it.modified } ?: 0, newestCloud = cloud.values.maxOfOrNull { it.timestamp * 1000 } ?: 0,
                deviceFiles = device.size + fresh.size, deviceBytes = (device + fresh).sumOf { it.size },
                cloudFiles = cloud.size, cloudBytes = cloud.values.sumOf { it.size.toLong() }, neverSynced = base.isEmpty(),
            )
        }
    }
}

val CloudFile.hex: String get() = sha.joinToString("") { "%02x".format(it) }
