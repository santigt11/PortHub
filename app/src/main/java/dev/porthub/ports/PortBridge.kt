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
)

/**
 * PortHub's side of the bridge: calls to a content provider inside the port's app. Ports answer only the PortHub that set
 * them up, and PortHub only calls an app signed with the certificate it expects. Every call is optional: a port without a
 * bridge, or with a newer one, just has no status.
 *
 * Protocol 1: provider "<package>.porthub", methods "capabilities" ([PROTOCOL], [METHODS]) and "status" ("running",
 * "storage", "ran"). "running" is also listed as a method by ports whose answer to it can be trusted.
 * "configure" replaces the numbers listed in the capabilities' "settings", "safe" has the next start leave them out, and
 * "driver" gives the game a graphics driver. Hades' save provider (HadesSaves) is older and has its own methods, with the same checks.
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
                }
            }.getOrNull()
        }
        val b = withTimeoutOrNull(TIMEOUT_MS) { answer.await() } ?: return null
        fun flag(b: Bundle, key: String) = if (b.containsKey(key)) b.getBoolean(key) else null
        return PortStatus(
            flag(b, "running"), flag(b, "storage"), flag(b, "ran"), b.getStringArray("settings")?.toSet(), b.getBoolean("safe"),
            b.getBoolean("drivers"), b.getBoolean("touch"), b.getString("driver")?.ifEmpty { null }, b.getBoolean("driverFailed"), b.getString("driverUsed")?.ifEmpty { null },
            b.getString("driverError")?.ifEmpty { null }, b.getLong("failedAt").takeIf { it > 0 },
        )
    }

    private suspend fun ask(pkg: String, certificate: ByteArray?, method: String, extras: Bundle?, limitMs: Long = TIMEOUT_MS): Bundle? {
        val authority = "$pkg.porthub"
        if (!trusted(pkg, authority, certificate)) return null
        val answer = scope.async(Dispatchers.IO) {
            runCatching { context.contentResolver.call(Uri.parse("content://$authority"), method, null, extras) }
                .onFailure { android.util.Log.w("PortBridge", "$pkg refused $method", it) }.getOrNull()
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

    /** What a port PortHub builds needs to know to recognise it: written into the app's porthub.properties. */
    fun hostProperties(): String {
        val cert = signers(context, context.packageName).firstOrNull() ?: return ""
        return "host=${context.packageName}\nhostCert=$cert\n"
    }

    companion object {
        const val PROTOCOL = "protocol"
        const val METHODS = "methods"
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

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
