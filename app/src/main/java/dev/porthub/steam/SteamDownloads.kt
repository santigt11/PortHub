package dev.porthub.steam

import dev.porthub.diagnostics.Log
import `in`.dragonbra.javasteam.depotdownloader.DepotDownloader
import `in`.dragonbra.javasteam.depotdownloader.IDownloadListener
import `in`.dragonbra.javasteam.depotdownloader.data.AppItem
import `in`.dragonbra.javasteam.depotdownloader.data.DownloadItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Downloads a Steam app's depots into a directory (see [dev.porthub.store.GameFiles]). */
class SteamDownloads(private val steam: SteamManager) {

    /** Downloads (or updates/verifies) [appId] into [dir]. [onProgress] gets 0..1 and a status line. Throws on failure. */
    suspend fun download(
        appId: Int,
        dir: File,
        os: String,
        branch: String,
        osArch: String? = "64",
        depots: List<Int> = emptyList(),
        /** Glob patterns (relative to the game folder) of the only files to download; empty: everything. */
        files: List<String> = emptyList(),
        previousRunCompleted: Boolean = false,
        onReady: () -> Unit,
        /** Gets the game's size and what of it isn't here yet, before the first byte. It throws when that won't fit. */
        onSize: (total: Long, missing: Long) -> Unit = { _, _ -> },
        onProgress: (Float, String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val priority = steam.depotPriority.start(this)
        try {
            transfer(appId, dir, os, branch, osArch, depots, files, previousRunCompleted, onReady, priority, onSize, onProgress)
        } finally {
            priority.close()
        }
    }

    private suspend fun transfer(
        appId: Int, dir: File, os: String, branch: String, osArch: String?, depots: List<Int>,
        files: List<String>, previousRunCompleted: Boolean, onReady: () -> Unit,
        priority: AutoCloseable, onSize: (Long, Long) -> Unit, onProgress: (Float, String) -> Unit,
    ) {
        val firstLicenses = steam.awaitDownloadReady { onProgress(0f, it) }
        onProgress(0f, "Checking Steam game files…")
        onReady()
        dir.mkdirs()
        // DepotDownloader 1.8.0 pre-allocates files and can record a depot as installed before its
        // chunks land, so an interrupted run leaves zero-filled files that later runs trust (its
        // `verify` flag is an unimplemented TODO). Without that install record it falls back to
        // checking every existing file chunk-by-chunk and re-fetching bad chunks, so drop it, unless
        // PortHub saw the last run finish ([previousRunCompleted]). Then the record is right, and
        // keeping it lets an unchanged game skip the check: re-checking gigabytes reads every chunk
        // into memory (hundreds of MB of garbage a second) and, on files that are no longer there,
        // downloads the whole game again.
        if (!previousRunCompleted) File(dir, ".DepotDownloader").deleteRecursively()

        // DepotDownloader reports depot progress as a 0..1 fraction (100 = percent only on its
        // validation path) and cumulative compressed bytes per depot.
        val depotFraction = ConcurrentHashMap<Int, Float>()
        val depotBytes = ConcurrentHashMap<Int, Long>()
        val depotSizes = ConcurrentHashMap<Int, Long>()
        val depotCompressed = ConcurrentHashMap<Int, Long>()
        var failure: Throwable? = null
        val expected = depots.distinct().size
        val lastProgress = AtomicLong(android.os.SystemClock.elapsedRealtime())
        val lastUiUpdate = AtomicLong(0)
        val firstChunk = AtomicLong(0)
        steam.lastDownloadError = null

        fun report(force: Boolean = false, status: String? = null) {
            val now = android.os.SystemClock.elapsedRealtime()
            lastProgress.set(now)
            val previous = lastUiUpdate.get()
            if (!force && (now - previous < 250 || !lastUiUpdate.compareAndSet(previous, now))) return
            if (force) lastUiUpdate.set(now)
            val fraction = transferFraction(depotFraction, depotSizes, expected)
            val mb = depotBytes.values.sum() / 1_048_576.0
            val secs = (now - firstChunk.get()) / 1000.0
            val line = when {
                mb <= 0 -> status ?: "Preparing download…"
                firstChunk.get() == 0L || secs < 1 -> "%.0f MiB downloaded".format(mb)
                else -> "%.0f MiB · %.1f MiB/s".format(mb, mb / secs)
            }
            onProgress(fraction.coerceIn(0f, 1f), line)
        }

        val card = SlowCard.isCard(dir)
        // Bringing a half-downloaded file of several gigabytes back to size takes minutes on a card, and has to count as progress.
        if (card) SlowCard.prepare(dir)
        if (card) SlowCard.limit(dir) { made ->
            report(status = "Making room on the SD card" + if (made < 1L shl 20) "…" else " · %d MiB".format(made shr 20))
        }.let { limit -> currentCoroutineContext().job.invokeOnCompletion { limit.close() } }

        fun asFraction(v: Float) = if (v > 1f) v / 100f else v

        fun listener(wake: CompletableDeferred<Unit>) = object : IDownloadListener {
            private val folders = java.util.concurrent.atomic.AtomicBoolean()

            override fun onStatusUpdate(message: String) {
                Log.i(TAG, message)
                // Sent for every file. By the first one, all depots' file lists are here and their folders made.
                if (message.startsWith("Allocating file: ") || message.startsWith("Validating: ")) synchronized(folders) {
                    if (folders.compareAndSet(false, true)) {
                        val listed = SteamBuilds.listed(dir)
                        clearFolders(dir, listed)
                        depotSizes.putAll(SteamBuilds.sizes(dir, files))
                        depotCompressed.putAll(SteamBuilds.compressedSizes(dir, files))
                        val total = depotSizes.values.sum()
                        try {
                            onSize(total, (total - dev.porthub.work.Space.taken(dir, listed)).coerceAtLeast(0))
                        } catch (e: java.io.IOException) {
                            failure = e
                            wake.complete(Unit)
                        }
                    }
                }
                report(status = message)
            }

            override fun onChunkCompleted(depotId: Int, depotPercentComplete: Float, compressedBytes: Long, uncompressedBytes: Long) {
                if (firstChunk.compareAndSet(0L, android.os.SystemClock.elapsedRealtime())) priority.close()
                depotFraction[depotId] = asFraction(depotPercentComplete)
                depotBytes[depotId] = compressedBytes
                report()
            }

            override fun onFileCompleted(depotId: Int, fileName: String, depotPercentComplete: Float) {
                val fraction = asFraction(depotPercentComplete)
                depotFraction[depotId] = fraction
                // DepotDownloader only calls onChunkCompleted for non-final chunks of a file; the final chunk
                // reports just onFileCompleted, so a game with many small files would freeze its byte count/rate.
                depotCompressed[depotId]?.let { total ->
                    val bytes = (fraction * total).toLong()
                    depotBytes[depotId] = bytes
                    if (bytes > 0 && firstChunk.compareAndSet(0L, android.os.SystemClock.elapsedRealtime())) priority.close()
                }
                report()
            }

            override fun onDepotCompleted(depotId: Int, compressedBytes: Long, uncompressedBytes: Long) {
                depotFraction[depotId] = 1f
                depotBytes[depotId] = compressedBytes
                report(force = true)
            }

            override fun onDownloadFailed(item: DownloadItem, error: Throwable) {
                Log.e(TAG, "download failed", error)
                failure = error
                wake.complete(Unit)
            }
        }

        val item = AppItem(
            appId = appId,
            installToGameNameDirectory = false,
            installDirectory = dir.absolutePath,
            branch = branch,
            os = os,
            osArch = osArch,
            language = "english",
            depot = depots,
        )

        // Steam sometimes answers the first app-info request without the depot list, and
        // DepotDownloader then reports that it found no depots; asking again moments later works.
        var stalls = 0
        for (attempt in 1..DEPOT_LIST_ATTEMPTS) {
        var stalled = false
        steam.lastDownloadError = null
        val licenses = if (attempt == 1) firstLicenses else steam.awaitDownloadReady { onProgress(0f, it) }
        failure = null
        val wake = CompletableDeferred<Unit>()
        val listener = listener(wake)
        lastProgress.set(android.os.SystemClock.elapsedRealtime())
        DepotDownloader(
            steamClient = steam.client,
            licenses = licenses,
            // debug = true routes DepotDownloader's internal errors to logcat; without it a failed
            // chunk is swallowed silently.
            debug = true,
            maxDownloads = 8,
            // VZipUtil's LZMA windows are capped at four by LzmaWindows (8 MB each), so four decompressions
            // fit the same heap budget and leave LZMA depots (like Blasphemous) from becoming the next cap.
            maxDecompress = 4,
            maxFileWrites = if (card) 1 else 2,
            androidEmulation = true,
        ).use { dd ->
            if (files.isNotEmpty()) onlyFiles(dd, files)
            dd.addListener(listener)
            dd.add(item)
            dd.finishAdding()
            // DepotDownloader 1.8.0 waits forever if a chunk fails (its pending counter never drops),
            // so watch for progress ourselves and give up with the last error it logged.
            val completion = dd.getCompletion()
            // Wake immediately on either completion or failure. The timer only checks for stalls.
            completion.whenComplete { _, _ -> wake.complete(Unit) }
            var room = dir.usableSpace
            while (withTimeoutOrNull(2_000) { wake.await() } == null) {
                // All folders are made before the first file, without a word about it. A slow card takes 0.3 s for each of TUNIC's
                // thousands, longer than the limit even over several tries. Each takes up room, which shows that it's still going.
                if (card && depotBytes.isEmpty()) {
                    val now = dir.usableSpace
                    if (now < room) {
                        lastProgress.set(android.os.SystemClock.elapsedRealtime())
                        onProgress(0f, "Making the game's folders on the SD card…")
                    }
                    room = now
                }
                if (android.os.SystemClock.elapsedRealtime() - lastProgress.get() > STALL_MS) {
                    if (retryStall(attempt, stalls, depotBytes.isNotEmpty())) {
                        stalled = true
                        break
                    }
                    val why = steam.lastDownloadError?.let { ": $it" } ?: ""
                    throw IllegalStateException("Download stalled (no progress for ${STALL_MS / 1000} s)$why")
                }
            }
            if (failure == null && !stalled) {
                try {
                    completion.await()
                } catch (e: Exception) {
                    if (e is java.util.concurrent.CancellationException && !e.isSteamTimeout()) throw e
                    failure = e
                }
            }
            dd.removeListener(listener)
        }
        // Two things can stop a download before its first byte (both seen with RimWorld 1.6): Steam's servers answer 503
        // for the file list of an old build, and making a game's thousands of folders on an SD card (33 ms each) takes
        // longer than the limit. Folders already made stay, so the next try gets past them quickly.
        if (stalled) {
            stalls++
            Log.w(TAG, "nothing downloaded on attempt $attempt, asking Steam again: ${steam.lastDownloadError}")
            failure = null
            onProgress(0f, "This is taking a while, trying again…")
            continue
        }
        val retrySeconds = depotRetrySeconds(attempt, failure?.message, depotBytes.isNotEmpty())
        if (retrySeconds != null) {
            Log.w(TAG, "no depot list on attempt $attempt, asking Steam again", failure)
            for (seconds in retrySeconds downTo 1) {
                onProgress(0f, "Waiting for Steam · Retry in ${seconds}s")
                delay(1000L)
            }
            onProgress(0f, "Checking Steam files · Attempt ${attempt + 1} of $DEPOT_LIST_ATTEMPTS")
            lastProgress.set(android.os.SystemClock.elapsedRealtime())
            continue
        }
        // A request inside DepotDownloader that Steam didn't answer in time (JavaSteam cancels it, with no
        // message). Files already written are kept, so another run picks up where this one stopped.
        if (attempt < TIMEOUT_ATTEMPTS && failure?.isSteamTimeout() == true) {
            Log.w(TAG, "Steam request timed out on attempt $attempt, trying again", failure)
            onProgress(0f, "Steam didn't answer in time, trying again…")
            delay(3_000L * attempt)
            continue
        }
        break
        }

        failure?.let { error ->
            // As it is, JavaSteam's cancellation would look like the player stopped the setup.
            if (error.isSteamTimeout()) throw java.io.IOException("Steam didn't answer in time. Try again in a few minutes; what's downloaded is kept.", error)
            // DepotDownloader's wording doesn't say what it looked for, which is what tells a wrong
            // recipe from an account without that build.
            if (error.message?.startsWith("Couldn't find any depots") == true) {
                throw IllegalStateException(
                    "Steam lists no ${osArch?.let { "$it-bit " }.orEmpty()}$os depot of app $appId for this account " +
                        "(branch $branch)", error,
                )
            }
            throw error
        }
        onProgress(1f, "Download complete")
    }

    /**
     * DepotDownloader 1.8.0 can download only the files that match a list (its -filelist option), but JavaSteam's
     * API doesn't expose it: the switch and the patterns are in its private Config, which each item's settings are
     * copied from. Set them there. Fails loudly if a JavaSteam update renames them.
     */
    private fun onlyFiles(dd: DepotDownloader, globs: List<String>) {
        val cfgField = DepotDownloader::class.java.getDeclaredField("config").apply { isAccessible = true }
        val cfg = cfgField.get(dd)
        val c = cfg.javaClass
        c.getDeclaredField("usingFileList").apply { isAccessible = true }.setBoolean(cfg, true)
        val regex = globs.map(dev.porthub.ports.DataPlacer::globToRegex)
        c.getDeclaredField("filesToDownloadRegex").apply { isAccessible = true }.set(cfg, regex)
        Log.i(TAG, "downloading only files matching ${globs.joinToString()}")
    }

    companion object {
        private const val TAG = "SteamDownloads"

        /**
         * Deletes empty folders in [dir] that stand where one of [files] goes. One depot of Fallout 2 lists a folder
         * "master.dat", another the file, and DepotDownloader makes all folders first, so it couldn't write the file.
         */
        internal fun clearFolders(dir: File, files: Collection<String>) {
            val root = dir.canonicalFile
            for (path in files) {
                val f = File(root, path)
                if (f.isDirectory && f.canonicalFile.startsWith(root) && f.canonicalFile != root) f.delete()
            }
        }
        // The first five requests returned no depots during a cold Hades library refresh.
        private const val DEPOT_LIST_ATTEMPTS = 10
        // While a library of 1,962 games was still being read (up to 178 seconds), it took seven.
        private const val TIMEOUT_ATTEMPTS = 10
        private const val STALL_MS = 120_000L
        private const val STALL_RETRIES = 3

        // Count explicitly requested depots before their first chunk arrives. Only the
        // successful completion path can report 100%, including auto-discovered depots.
        // Depots count by their size: Amalur's two small ones made its download of about 39 GB say 66% after 150 MB.
        internal fun transferFraction(done: Map<Int, Float>, sizes: Map<Int, Long>, expected: Int): Float {
            val total = sizes.values.sum()
            if (total <= 0 || !sizes.keys.containsAll(done.keys)) return transferFraction(done.values, expected)
            return (done.entries.sumOf { it.value.toDouble() * sizes.getValue(it.key) } / total).toFloat().coerceIn(0f, .99f)
        }

        internal fun transferFraction(values: Collection<Float>, expected: Int): Float =
            (values.sum() / maxOf(expected, values.size, 1)).coerceIn(0f, .99f)

        /** Whether a download without progress is worth another try: only before any of the game has arrived. */
        internal fun retryStall(attempt: Int, stalls: Int, started: Boolean): Boolean =
            !started && stalls < STALL_RETRIES && attempt < DEPOT_LIST_ATTEMPTS

        internal fun depotRetrySeconds(attempt: Int, message: String?, started: Boolean): Int? {
            if (started || attempt !in 1 until DEPOT_LIST_ATTEMPTS || message == null) return null
            val missing = message.startsWith("Couldn't find any depots") ||
                (message.startsWith("Depot ") && message.contains(" not listed for app "))
            return if (missing) minOf(2 * attempt, 10) else null
        }
    }
}
