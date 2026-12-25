package dev.porthub.device

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.porthub.diagnostics.Log
import dev.porthub.backup.ProcessRunner
import dev.porthub.ports.PortJson
import dev.porthub.ports.Recipe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** This device's [DeviceProfile], kept between starts, and what the bundled rules say about each recipe on it. */
class DeviceProfiles(private val context: Context, scope: CoroutineScope) {
    private val file = File(context.filesDir, "device.json")
    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val lock = Mutex()

    val rules: CompatibilityRules = runCatching {
        context.assets.open("compatibility.json").use { PortJson.decodeFromString(CompatibilityRules.serializer(), it.readBytes().decodeToString()) }
    }.onFailure { Log.e(TAG, "compatibility rules can't be read", it) }.getOrDefault(CompatibilityRules())

    private val _profile = MutableStateFlow(saved() ?: basics())
    val profile: StateFlow<DeviceProfile> = _profile

    init {
        // After a system update the old answers may be wrong: ask again, without bothering anyone.
        if (!_profile.value.probed) scope.launch { ensureProbed() }
    }

    /** Probes this device once, waiting for any probe already underway and retrying an incomplete BC7 result. */
    suspend fun ensureProbed(requireBc7: Boolean = false): DeviceProfile {
        val current = _profile.value
        if (!needsProbe(current, Build.FINGERPRINT, requireBc7)) return current
        return lock.withLock {
            val latest = _profile.value
            if (!needsProbe(latest, Build.FINGERPRINT, requireBc7)) latest else probeLocked()
        }
    }

    private fun saved(): DeviceProfile? = runCatching { PortJson.decodeFromString(DeviceProfile.serializer(), file.readText()) }
        .getOrNull()?.takeIf { it.schema == DeviceProfile.SCHEMA && it.firmware == Build.FINGERPRINT }

    /** What Android itself knows, at once. */
    private fun basics(): DeviceProfile {
        val am = context.getSystemService(ActivityManager::class.java)
        val gles = am.deviceConfigurationInfo.reqGlEsVersion
        val mode = runCatching { context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(0)?.mode }.getOrNull()
        return DeviceProfile(
            manufacturer = Build.MANUFACTURER, model = Build.MODEL, sdk = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS.toList(), firmware = Build.FINGERPRINT,
            soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it != Build.UNKNOWN } else null,
            ramMb = ActivityManager.MemoryInfo().also(am::getMemoryInfo).totalMem shr 20,
            screen = mode?.let { "${maxOf(it.physicalWidth, it.physicalHeight)}x${minOf(it.physicalWidth, it.physicalHeight)} at ${it.refreshRate.toInt()} Hz" },
            webView = runCatching { android.webkit.WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } }.getOrNull(),
            gles = if (gles > 0) "${gles shr 16}.${gles and 0xFFFF}" else null,
            vulkan = declaredVulkan(),
            cpuFeatures = runCatching { cpuFeatures(File("/proc/cpuinfo").readText()) }.getOrDefault(emptyList()),
            schema = DeviceProfile.SCHEMA,
        )
    }

    /** The Vulkan version the maker declares. Absent says little: some devices leave it out. */
    private fun declaredVulkan(): String? = context.packageManager.systemAvailableFeatures
        .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
        ?.version?.takeIf { it > 0 }?.let { "${it shr 22}.${(it shr 12) and 0x3FF}" }

    suspend fun rescan(): DeviceProfile = lock.withLock { probeLocked() }

    private suspend fun probeLocked(): DeviceProfile = withContext(Dispatchers.IO) {
        val vk = probe("vulkan")
        val gl = probe("gles")
        val basics = basics()
        val found = vk["vulkan"]?.firstOrNull()
        val profile = basics.copy(
            // A driver the maker declares but the probe can't find isn't proof that games can't either.
            vulkan = when (found) {
                null -> basics.vulkan
                DeviceProfile.NONE -> basics.vulkan ?: DeviceProfile.NONE
                else -> found.split('.').take(2).joinToString(".")
            },
            gpu = vk["vulkan.gpu"]?.firstOrNull() ?: gl["gles.gpu"]?.firstOrNull(),
            vulkanDriver = listOfNotNull(
                vk["vulkan.driverName"]?.firstOrNull(), vk["vulkan.driverInfo"]?.firstOrNull()?.trim(),
            ).joinToString(", ").ifEmpty { gl["gles"]?.firstOrNull() },
            vulkanExtensions = vk["vulkan.extension"].orEmpty().sorted(),
            bc7 = vk["vulkan.bc7"]?.firstOrNull()?.let { it == "1" },
            probed = true,
        )
        runCatching { file.writeText(PortJson.encodeToString(DeviceProfile.serializer(), profile)) }
        Log.i(TAG, "${profile.model}: ${profile.gpu}, Vulkan ${profile.vulkan}, OpenGL ES ${profile.gles}, ${profile.vulkanExtensions.size} extensions")
        _profile.value = profile
        profile
    }

    /** Runs libgpuprobe.so (tools/gpu-probe) as its own process: a driver that crashes or hangs takes only that down. */
    private suspend fun probe(api: String): Map<String, List<String>> = try {
        val r = ProcessRunner.run(
            listOf(File(context.applicationInfo.nativeLibraryDir, "libgpuprobe.so").path, api), idleLimitMs = 8_000, pollMs = 1_000,
        )
        if (r.exit != 0) Log.w(TAG, "the $api probe ended with ${r.exit}")
        r.output.lines().filter { '=' in it }.groupBy({ it.substringBefore('=') }, { it.substringAfter('=') })
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "the $api probe gave no answer", e)
        emptyMap()
    }

    fun check(recipe: Recipe, release: String? = null) = CompatibilityResolver.check(recipe, profile.value, rules, release)

    fun runtime(recipe: Recipe, wanted: String? = null) = RuntimeResolver.resolve(recipe, profile.value, rules, wanted)

    /** Why this device certainly can't run [recipe]; null when it can, or when that isn't certain. */
    fun blocked(recipe: Recipe): String? = check(recipe).blocks.takeIf { it.isNotEmpty() }?.joinToString(" ")

    // ------------------------------------------------------------- warnings

    private fun warningKey(recipe: Recipe, c: Compatibility) = "warned_${recipe.id}_${(c.advice + profile.value.firmware).hashCode()}"
    /** The player already chose to go on despite exactly these warnings, on this firmware. */
    fun wasWarned(recipe: Recipe, c: Compatibility) = prefs.getBoolean(warningKey(recipe, c), false)
    fun markWarned(recipe: Recipe, c: Compatibility) = prefs.edit().putBoolean(warningKey(recipe, c), true).apply()

    /** The player chose to install this port although its code isn't public. */
    fun acceptedNoSource(recipe: Recipe) = prefs.getBoolean("no_source_${recipe.id}", false)
    fun acceptNoSource(recipe: Recipe) = prefs.edit().putBoolean("no_source_${recipe.id}", true).apply()

    /** Ask before setting up a game that may not work here. What's proven not to work is always stopped. */
    var warnings: Boolean
        get() = prefs.getBoolean("warnings", true)
        set(value) = prefs.edit().putBoolean("warnings", value).apply()

    // ----------------------------------------------------------- first setup

    /** The first-run guide was finished or skipped. Kept apart from the app version, so updates never show it again. */
    var setupDone: Boolean
        get() = prefs.getBoolean("setup_done", false)
        set(value) = prefs.edit().putBoolean("setup_done", value).apply()

    /** Set from Settings to open the guide again. */
    val guideRequested = MutableStateFlow(false)

    /** The page the guide was left on, to carry on from there. */
    var setupPage: Int
        get() = prefs.getInt("setup_page", 0)
        set(value) = prefs.edit().putInt("setup_page", value).apply()

    /** What a tester can paste into a bug report. No serial numbers, accounts or game names. */
    fun report(): String = profile.value.let { p ->
        listOfNotNull(
            "${p.manufacturer} ${p.model}", "Android ${CompatibilityResolver.androidName(p.sdk)} (API ${p.sdk})", p.soc?.let { "Chip: $it" },
            "CPU: ${p.abis.joinToString()}", "32-bit apps: ${if (p.abis.any { "64" !in it }) "yes" else "no"}", "GPU: ${p.gpu ?: "not known"}", "Vulkan: ${p.vulkan ?: "not known"}",
            "OpenGL ES: ${p.gles ?: "not known"}", p.vulkanDriver?.let { "Graphics driver: $it" }, p.bc7?.let { "BC7 textures: ${if (it) "yes" else "no"}" }, p.ramMb?.let { "Memory: $it MB" },
            p.screen?.let { "Screen: $it" }, p.webView?.let { "WebView: $it" }, "Firmware: ${p.firmware}",
            "PortHub ${dev.porthub.BuildConfig.VERSION_NAME}",
        ).joinToString("\n")
    }

    internal companion object {
        private const val TAG = "DeviceProfiles"

        /** Whether the saved profile is missing, from another firmware, or lacks BC7 when a Hades setup needs it. */
        internal fun needsProbe(profile: DeviceProfile, firmware: String, requireBc7: Boolean = false): Boolean =
            !profile.probed || profile.firmware != firmware || (requireBc7 && profile.bc7 == null)

        /** What every core in /proc/cpuinfo can do. */
        fun cpuFeatures(cpuinfo: String): List<String> = cpuinfo.lines().filter { it.startsWith("Features") }
            .map { it.substringAfter(':').trim().split(' ').filter(String::isNotEmpty).toSet() }
            .reduceOrNull { a, b -> a intersect b }.orEmpty().sorted()
    }
}
