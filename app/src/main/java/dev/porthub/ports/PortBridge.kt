package dev.porthub.ports

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

/** What a port says about itself over the bridge. Null: it didn't say. */
data class PortStatus(
    /** The game is open right now, so its files and saves must be left alone. */
    val running: Boolean?,
    /** It can read Internal storage, where its files are. */
    val storage: Boolean?,
    /** It has stayed open long enough at least once to count as working. */
    val ran: Boolean?,
    /** The numbers it follows ([PortBridge.configure]), e.g. "fps". Null: it's from before PortHub could set any. */
    val settings: Set<String>? = null,
    /** It can leave out the player's settings for one start ([PortBridge.startSafe]). */
    val safe: Boolean = false,
    /** It can load another graphics driver ([PortBridge.setDriver]). */
    val drivers: Boolean = false,
    /** It has PortHub's touch controls ([PortBridge.touch]). */
    val touch: Boolean = false,
    /** The driver it has from PortHub, [dev.porthub.device.InstalledDriver.id]. Null: Android's own. */
    val driver: String? = null,
    /** It crashed while starting with [driver], so it starts with Android's own until it's given one again. */
    val driverFailed: Boolean = false,
    /** The GPU name that [driver] gave at the last start. Null: it wasn't in use. */
    val driverUsed: String? = null,
    /** [driver] was requested but couldn't be loaded, and the game fell back to Android's own; why. Null: no fallback. */
    val driverError: String? = null,
    /** When the last start began, if it ended in a crash before the game got going. */
    val failedAt: Long? = null,
    /** It hands over its saves ([PortBridge.saves]). */
    val saves: Boolean = false,
    /** It can say how its last runs ended ([PortBridge.diagnostics]). */
    val diagnostics: Boolean = false,
)

/** A file in a port's save folder, by its path there. */
data class PortSave(val path: String, val size: Long, val modified: Long) {
    /** As the port tells one state of a file from another (SaveStore.stamp). */
    val stamp get() = "$size:$modified"
}

/**
 * PortHub's side of the bridge: calls to a content provider inside the port's app. Ports answer only the PortHub that set
 * them up, and PortHub only calls an app signed with the certificate it expects. Every call is optional: a port without a
 * bridge, or with a newer one, just has no status.
 *
 * Protocol 1: provider "<package>.porthub", methods "capabilities" ([PROTOCOL], [METHODS]) and "status" ("running",
 * "storage", "ran"). "running" is also listed as a method by ports whose answer to it can be trusted.
 * "configure" replaces the numbers listed in the capabilities' "settings", "safe" has the next start leave them out, and
 * "driver" gives the game a graphics driver. "saves", "exportSaves" and "importSaves" read and replace its saves. "diagnostics" says how its last runs ended.
 * "steam" passes on whether Steam says the player has the game. Hades' save provider (HadesSaves) is older and has its own methods, with the same checks.
 */
class PortBridge(private val context: Context, private val scope: CoroutineScope) {

    /** Whether [authority] belongs to [pkg], and [pkg] is signed with [certificate]. */
    fun trusted(pkg: String, authority: String, certificate: ByteArray?): Boolean = Build.VERSION.SDK_INT >= 28 && certificate != null &&
        context.packageManager.resolveContentProvider(authority, 0)?.packageName == pkg &&
        context.packageManager.hasSigningCertificate(pkg, certificate, PackageManager.CERT_INPUT_RAW_X509)

    /** The status of [pkg], an app PortHub built and signed with [certificate]. Null when it has no bridge or doesn't answer in time. */
    suspend fun status(pkg: String, certificate: ByteArray?): PortStatus? {
        val authority = "$pkg.porthub"
        if (!trusted(pkg, authority, certificate)) return null
        val uri = Uri.parse("content://$authority")
        // The call can't be cancelled, so it's left behind if the port hangs.
        val answer = scope.async(Dispatchers.IO) {
            runCatching {
                val can = context.contentResolver.call(uri, "capabilities", null, null)
                val methods = can?.getStringArray(METHODS).orEmpty()
                if (can?.getInt(PROTOCOL) != 1 || "status" !in methods) null
                else context.contentResolver.call(uri, "status", null, null)?.apply {
                    // The first bridges always answered "not running".
                    if ("running" !in methods && !getBoolean("running")) remove("running")
                    if ("configure" in methods) putStringArray("settings", can.getStringArray("settings").orEmpty())
                    putBoolean("safe", "safe" in methods)
                    putBoolean("drivers", "driver" in methods)
                    putBoolean("touch", "touch" in methods)
                    putBoolean("saves", "saves" in methods)
                    putBoolean("diagnostics", "diagnostics" in methods)
                }
            }.getOrNull()
        }
        val b = withTimeoutOrNull(TIMEOUT_MS) { answer.await() } ?: return null
        fun flag(b: Bundle, key: String) = if (b.containsKey(key)) b.getBoolean(key) else null
        return PortStatus(
            flag(b, "running"), flag(b, "storage"), flag(b, "ran"), b.getStringArray("settings")?.toSet(), b.getBoolean("safe"),
            b.getBoolean("drivers"), b.getBoolean("touch"), b.getString("driver")?.ifEmpty { null }, b.getBoolean("driverFailed"), b.getString("driverUsed")?.ifEmpty { null },
            b.getString("driverError")?.ifEmpty { null }, b.getLong("failedAt").takeIf { it > 0 }, b.getBoolean("saves"), b.getBoolean("diagnostics"),
        )
    }

    private suspend fun ask(pkg: String, certificate: ByteArray?, method: String, extras: Bundle?, limitMs: Long = TIMEOUT_MS): Bundle? {
        val authority = "$pkg.porthub"
        if (!trusted(pkg, authority, certificate)) return null
        val answer = scope.async(Dispatchers.IO) {
            runCatching { context.contentResolver.call(Uri.parse("content://$authority"), method, null, extras) }
                .onFailure { dev.porthub.diagnostics.Log.w("PortBridge", "$pkg refused $method", it) }.getOrNull()
        }
        return withTimeoutOrNull(limitMs) { answer.await() }
    }

    /**
     * [pkg]'s touch settings, after replacing them with [set] if that's given. Null: it has no touch controls, didn't answer
     * or wouldn't take them.
     */
    suspend fun touch(pkg: String, certificate: ByteArray?, set: dev.porthub.touch.TouchSettings? = null): dev.porthub.touch.TouchSettings? {
        val json = ask(pkg, certificate, "touch", set?.let { Bundle().apply { putString("settings", it.toJson()) } })?.getString("settings") ?: return null
        if (json.isEmpty()) return dev.porthub.touch.TouchSettings.standard()
        return try { dev.porthub.touch.TouchSettings.fromJson(json) } catch (e: IllegalArgumentException) { null }
    }

    /** How [pkg]'s last runs ended. Null: it can't say. What comes back isn't cleaned of private details yet. */
    suspend fun diagnostics(pkg: String, certificate: ByteArray?): dev.porthub.diagnostics.GameRuns? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val b = ask(pkg, certificate, "diagnostics", null) ?: return@withContext null
        val times = b.getLongArray("exitTimes") ?: LongArray(0)
        val exits = times.indices.mapNotNull { i ->
            dev.porthub.diagnostics.GameExit(
                times[i], b.getIntArray("exitPids")?.getOrNull(i) ?: return@mapNotNull null, b.getIntArray("exitReasons")?.getOrNull(i) ?: return@mapNotNull null,
                b.getIntArray("exitStatuses")?.getOrNull(i) ?: 0, b.getLongArray("exitMemory")?.getOrNull(i) ?: 0, b.getStringArray("exitNotes")?.getOrNull(i).orEmpty(),
            )
        }
        @Suppress("DEPRECATION")
        val trace = b.getParcelable<android.os.ParcelFileDescriptor>("trace")?.let { fd ->
            runCatching { android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() } }.getOrNull()
        }
        val of = exits.getOrNull(b.getInt("traceOf", -1))
        val native = trace?.takeIf { of?.reason == dev.porthub.diagnostics.GameExit.NATIVE }?.let(dev.porthub.diagnostics.NativeCrash::fromTombstone)
        dev.porthub.diagnostics.GameRuns(
            b.getStringArray("runs").orEmpty().mapNotNull(dev.porthub.diagnostics.GameRuns::run), exits,
            b.getString("crash")?.let(dev.porthub.diagnostics.GameRuns::java),
            native ?: b.getString("crashLog")?.let(dev.porthub.diagnostics.NativeCrash::fromLog),
            trace?.takeIf { of?.reason == dev.porthub.diagnostics.GameExit.ANR }
                ?.let { dev.porthub.diagnostics.NativeCrash.mainThread(String(it, Charsets.UTF_8)) }?.let { of!!.pid to it },
        )
    }

    /** Tells [pkg], a game that closes without Steam, whether Steam says the player's account has [app]. It keeps a yes for 30 days. */
    suspend fun steam(pkg: String, certificate: ByteArray?, app: Int, owned: Boolean): Boolean =
        ask(pkg, certificate, "steam", Bundle().apply { putInt("app", app); putBoolean("owned", owned) })?.getBoolean("kept") == true

    /** Has [pkg] start once without the player's settings and driver, if it's started in the next two minutes. */
    suspend fun startSafe(pkg: String, certificate: ByteArray?): Boolean = ask(pkg, certificate, "safe", null)?.getBoolean("safe") == true

    /**
     * Gives [pkg] its own copy of [driver], whose files are in [folder], or has it go back to Android's own (null). The port
     * gets the files already open, so it needs no access to PortHub's storage. Returns whether it has kept it.
     */
    suspend fun setDriver(pkg: String, certificate: ByteArray?, driver: dev.porthub.device.InstalledDriver?, folder: java.io.File?): Boolean {
        val open = ArrayList<android.os.ParcelFileDescriptor>()
        try {
            val extras = Bundle()
            if (driver != null && folder != null) {
                val names = driver.files.keys.toList()
                names.mapTo(open) { android.os.ParcelFileDescriptor.open(java.io.File(folder, it), android.os.ParcelFileDescriptor.MODE_READ_ONLY) }
                extras.putString("id", driver.id)
                extras.putString("library", driver.library)
                extras.putStringArray("names", names.toTypedArray())
                extras.putStringArray("hashes", names.map { driver.files.getValue(it) }.toTypedArray())
                extras.putParcelableArrayList("files", open)
            }
            return ask(pkg, certificate, "driver", extras, DRIVER_TIMEOUT_MS)?.getString("driver") == driver?.id.orEmpty()
        } catch (e: java.io.IOException) {
            return false
        } finally {
            open.forEach { runCatching { it.close() } }
        }
    }

    /**
     * Has [pkg] keep [values] for its next start, in place of all it had. Returns the names it follows, whatever was in
     * [values]: none when it follows none, null when it's too old for this or didn't keep them.
     */
    suspend fun configure(pkg: String, certificate: ByteArray?, values: Map<String, Int>): Set<String>? {
        val known = status(pkg, certificate)?.settings ?: return null
        if (known.isEmpty()) return known
        val extras = Bundle().apply { values.forEach { (k, v) -> if (k in known) putInt(k, v) } }
        val answer = scope.async(Dispatchers.IO) {
            runCatching { context.contentResolver.call(Uri.parse("content://$pkg.porthub"), "configure", null, extras) }.getOrNull()
        }
        val kept = withTimeoutOrNull(TIMEOUT_MS) { answer.await() } ?: return null
        return known.takeIf { it.all { k -> kept.getInt(k, -1) == (values[k] ?: 0) } }
    }

    /**
     * The files in [pkg]'s save folder. Null: it doesn't hand them over, or its folder isn't [folder], as in an app built from
     * an older recipe, or there are too many. Throws when it does but can't now, such as while the game is open.
     */
    suspend fun saves(pkg: String, certificate: ByteArray?, folder: java.io.File): List<PortSave>? {
        if (status(pkg, certificate)?.saves != true) return null
        val b = call(pkg, certificate, "saves", null)
        if (b.getString("folder") != sha256(folder.path.toByteArray())) return null
        val names = b.getStringArray("names") ?: return null
        val sizes = b.getLongArray("sizes"); val times = b.getLongArray("times")
        if (names.size != sizes?.size || names.size != times?.size) throw java.io.IOException("The game gave no list of its saves")
        return names.indices.map { PortSave(names[it], sizes[it], times[it]) }
    }

    /** Copies [saves] into [dir]. All of them, or it throws. */
    suspend fun copySaves(pkg: String, certificate: ByteArray?, saves: List<PortSave>, dir: java.io.File) {
        if (saves.isEmpty()) return
        val open = ArrayList<android.os.ParcelFileDescriptor>()
        try {
            val copies = saves.map { dev.porthub.saves.SaveSync.resolve(dir, it.path) }
            copies.mapTo(open) { it.parentFile?.mkdirs(); android.os.ParcelFileDescriptor.open(it, WRITE_NEW) }
            call(pkg, certificate, "exportSaves", Bundle().apply {
                putStringArray("names", saves.map { it.path }.toTypedArray())
                putParcelableArrayList("files", open)
            })
            for ((s, f) in saves.zip(copies)) {
                if (f.length() != s.size) throw java.io.IOException("The game's saves changed meanwhile. Try again.")
                f.setLastModified(s.modified)
            }
        } finally { open.forEach { runCatching { it.close() } } }
    }

    /** Puts the files called [names] in [dir] into the game, all or none. [before]: its saves as they were read; any other are left alone. */
    suspend fun putSaves(pkg: String, certificate: ByteArray?, dir: java.io.File, names: List<String>, before: List<PortSave>) {
        val old = before.associateBy { it.path.lowercase() }
        val open = ArrayList<android.os.ParcelFileDescriptor>()
        try {
            val files = names.map { dev.porthub.saves.SaveSync.resolve(dir, it) }
            files.mapTo(open) { android.os.ParcelFileDescriptor.open(it, android.os.ParcelFileDescriptor.MODE_READ_ONLY) }
            call(pkg, certificate, "importSaves", Bundle().apply {
                putStringArray("names", names.map { old[it.lowercase()]?.path ?: it }.toTypedArray())
                putStringArray("hashes", files.map(::sha256).toTypedArray())
                putLongArray("times", files.map { it.lastModified() }.toLongArray())
                putStringArray("was", names.map { old[it.lowercase()]?.stamp ?: "-" }.toTypedArray())
                putParcelableArrayList("files", open)
            })
        } finally { open.forEach { runCatching { it.close() } } }
    }

    /** Like [ask], but waits for the answer however long it takes, because saves may be changing, and throws what the port says. */
    private suspend fun call(pkg: String, certificate: ByteArray?, method: String, extras: Bundle?): Bundle = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val authority = "$pkg.porthub"
        if (!trusted(pkg, authority, certificate)) throw java.io.IOException("The game's app isn't the one PortHub built")
        try {
            context.contentResolver.call(Uri.parse("content://$authority"), method, null, extras)
        } catch (e: RuntimeException) {
            throw java.io.IOException(e.message ?: "The game's app refused", e)
        } ?: throw java.io.IOException("The game's app didn't answer")
    }

    /** What a port PortHub builds needs to know to recognise it: written into the app's porthub.properties. */
    fun hostProperties(): String {
        val cert = signers(context, context.packageName).firstOrNull() ?: return ""
        return "host=${context.packageName}\nhostCert=$cert\n"
    }

    companion object {
        const val PROTOCOL = "protocol"
        const val METHODS = "methods"
        private const val WRITE_NEW = android.os.ParcelFileDescriptor.MODE_WRITE_ONLY or android.os.ParcelFileDescriptor.MODE_CREATE or android.os.ParcelFileDescriptor.MODE_TRUNCATE

        /** Has [recipe]'s app hand over the saves in [folder]. Not when the game itself is in there too: PortHub reads those directly. */
        fun saveProperty(recipe: Recipe, folder: java.io.File?): String =
            if (folder == null || recipe.savesAmongGame) "" else "syncSaves=${folder.path}\n"
        private const val TIMEOUT_MS = 5_000L
        /** Tens of megabytes to copy and check. */
        private const val DRIVER_TIMEOUT_MS = 60_000L

        /** SHA-256 of each certificate [pkg] is signed with, the current one first. Empty when it isn't installed. */
        fun signers(context: Context, pkg: String): List<String> = runCatching {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            val found = if (Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
            else pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
            found.orEmpty().map { sha256(it.toByteArray()) }
        }.getOrDefault(emptyList())

        fun sha256(file: java.io.File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /** As many files as a port takes or gives in one go (SaveStore.MOST_FILES). */
        const val MOST_SAVES = 500

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
