package dev.porthub.device

import dev.porthub.ports.Recipe
import kotlinx.serialization.Serializable

/**
 * What PortHub knows about this device. Null means not known, which is never treated as "doesn't have it". Nothing here
 * identifies the device or its owner, and it's only stored on the device.
 */
@Serializable
data class DeviceProfile(
    val manufacturer: String,
    val model: String,
    val sdk: Int,
    val abis: List<String>,
    val soc: String? = null,
    /** Android's build fingerprint: it changes with every system update, which may bring a new graphics driver. */
    val firmware: String = "",
    val ramMb: Long? = null,
    val screen: String? = null,
    val webView: String? = null,
    /** "3.2" */
    val gles: String? = null,
    val gpu: String? = null,
    /** "1.1", or [NONE] when the device has no Vulkan driver at all. */
    val vulkan: String? = null,
    val vulkanDriver: String? = null,
    val vulkanExtensions: List<String> = emptyList(),
    /** Whether Vulkan can read BC7 textures, which many PC games use. Null: not known. */
    val bc7: Boolean? = null,
    /** What every core can do, in Linux's names ("i8mm"). Empty: not known. */
    val cpuFeatures: List<String> = emptyList(),
    /** The graphics probe has run, whether or not the drivers answered. */
    val probed: Boolean = false,
    /** [SCHEMA] when made by this version. Not the default: PortJson leaves defaults out, and old files must not pass for new. */
    val schema: Int = 0,
) {
    companion object {
        const val SCHEMA = 3
        const val NONE = "none"
    }
}

/** What a port's release needs, read from its APK (tools/port_needs.py). */
@Serializable
data class PortNeeds(
    val release: String,
    val apk: String,
    val minSdk: Int = 1,
    /** CPU types it has native code for; any one will do. Empty: it has none, so it runs on all. */
    val abis: List<String> = emptyList(),
    val gles: String? = null,
    val vulkan: String? = null,
)

/**
 * A need written down by hand. For graphics, [tested] is when PortHub's own runner has it; otherwise it's what the port's
 * page says. [cpu] is a processor feature that [release] was seen to crash without; a later release may not need it.
 * [gpu] is how the graphics chip's name has to start ("Adreno"), as the port's author says.
 */
@Serializable
data class NeedRule(val recipe: String, val vulkan: String? = null, val gles: String? = null, val cpu: String? = null, val gpu: String? = null, val release: String? = null, val tested: Boolean = false, val evidence: String)

/** Something seen to go wrong with [recipe] on [model]. */
@Serializable
data class IssueRule(val recipe: String, val model: String, val text: String, val evidence: String)

/** [recipe] was set up and played on [model] with that firmware's own driver. */
@Serializable
data class TestedRule(val recipe: String, val model: String, val date: String)

/** assets/compatibility.json. Facts only: what to compare and what to say, nothing that runs. */
@Serializable
data class CompatibilityRules(
    val version: Int = 1,
    val ports: Map<String, PortNeeds> = emptyMap(),
    val needs: List<NeedRule> = emptyList(),
    val issues: List<IssueRule> = emptyList(),
    val tested: List<TestedRule> = emptyList(),
)

enum class Fit(val label: String) {
    TESTED("Played on this model"),
    MEETS("Meets the port's requirements"),
    LIMITED("May not work on this device"),
    UNKNOWN("Not known if it runs on this device"),
    BLOCKED("Can't run on this device"),
}

/** How a recipe fits a device. [blocks] are proven; [advice] isn't, so the player can go on anyway. */
data class Compatibility(val fit: Fit, val blocks: List<String> = emptyList(), val advice: List<String> = emptyList())

object CompatibilityResolver {

    /**
     * Checks [recipe] against [device]. A port's needs are only certain for the release they were read from: pass the
     * [release] about to be installed to have them block. Without it, or with another release, they're advice.
     */
    fun check(recipe: Recipe, device: DeviceProfile, rules: CompatibilityRules, release: String? = null): Compatibility {
        val blocks = mutableListOf<String>()
        val advice = mutableListOf<String>()
        var known = false
        var unknown = false

        fun graphics(name: String, need: String?, have: String?, certain: Boolean, source: String) {
            if (need == null) return
            known = true
            when {
                have == null -> unknown = true
                have == DeviceProfile.NONE -> (if (certain) blocks else advice) += "Needs $name $need$source. This device has no $name driver."
                !atLeast(have, need) -> (if (certain) blocks else advice) += "Needs $name $need$source. This device has $name $have."
            }
        }

        rules.ports[recipe.id]?.takeIf { recipe.apk.repo != null }?.let { port ->
            known = true
            val certain = release == port.release || release == null && fixed(recipe.apk.tag) && recipe.apk.tag == port.release
            val source = if (certain) "" else " (as of release ${port.release})"
            val out = if (certain) blocks else advice
            if (device.sdk < port.minSdk) out += "Needs Android ${androidName(port.minSdk)}$source. This device has Android ${androidName(device.sdk)}."
            if (port.abis.isNotEmpty() && port.abis.none { it in device.abis }) {
                out += "Made for ${port.abis.joinToString(" or ", transform = ::cpuName)} devices$source. This one is ${cpuName(device.abis.firstOrNull().orEmpty())}."
            }
            graphics("OpenGL ES", port.gles, device.gles, certain, source)
            graphics("Vulkan", port.vulkan, device.vulkan, certain, source)
        }
        // Games PortHub builds itself: what its own tools and the game's engine need.
        val built = recipe.ownApp || recipe.unity != null || recipe.macos != null || recipe.godot != null
        if (built) {
            known = true
            if ("arm64-v8a" !in device.abis) blocks += "PortHub builds this game with tools for 64-bit ARM devices. This one is ${cpuName(device.abis.firstOrNull().orEmpty())}."
            else recipe.unity?.player?.abi?.let { abi ->
                if (abi !in device.abis) blocks +=
                    if (abi == "armeabi-v7a") "This game runs on a 32-bit engine, and Android on this device only runs 64-bit apps."
                    else "The game's engine is ${cpuName(abi)} code, which this device can't run."
            }
            if (recipe.godot != null) graphics("Vulkan", "1.0", device.vulkan, certain = true, source = "")
            if (!recipe.unity?.gles3.isNullOrEmpty()) graphics("OpenGL ES", "3.0", device.gles, certain = true, source = "")
            if (recipe.keepDriving != null) {
                if (device.sdk < 31) blocks += "Keep Driving's Box64 runner needs Android 12 or later. This device has Android ${androidName(device.sdk)}."
                graphics("Vulkan", "1.1", device.vulkan, certain = true, source = "")
            }
            if (recipe.itb != null) {
                if (device.sdk < 31) blocks += "Into the Breach's Box64 runner needs Android 12 or later. This device has Android ${androidName(device.sdk)}."
                graphics("OpenGL ES", "2.0", device.gles, certain = true, source = "")
            }
        }
        rules.needs.filter { it.recipe == recipe.id }.forEach { n ->
            val source = if (n.tested) "" else " (says the port's page)"
            graphics("Vulkan", n.vulkan, device.vulkan, n.tested, source)
            graphics("OpenGL ES", n.gles, device.gles, n.tested, source)
            if (n.gpu != null) {
                known = true
                val chip = device.gpu
                if (chip == null) unknown = true
                else if (!chip.contains(n.gpu, ignoreCase = true)) {
                    advice += "Its author made it for ${n.gpu} graphics chips. This device has $chip."
                }
            }
            if (n.cpu != null) {
                known = true
                if (device.cpuFeatures.isEmpty()) unknown = true
                else if (n.cpu !in device.cpuFeatures) {
                    advice += "Release ${n.release} crashes on processors without ${n.cpu}, like this device's. A newer release may fix it."
                }
            }
        }
        val issues = rules.issues.filter { it.recipe == recipe.id && it.model.equals(device.model, ignoreCase = true) }.map { it.text }
        advice += issues

        val fit = when {
            blocks.isNotEmpty() -> Fit.BLOCKED
            advice.isNotEmpty() -> Fit.LIMITED
            // The tests were with the recipe's own player.
            recipe.unity?.runtime == null && rules.tested.any { it.recipe == recipe.id && it.model.equals(device.model, ignoreCase = true) } -> Fit.TESTED
            known && !unknown -> Fit.MEETS
            else -> Fit.UNKNOWN
        }
        return Compatibility(fit, blocks.distinct(), advice.distinct())
    }

    /** Whether a release [tag] names one version. "latest" and "continuous" move on, and so does what they need. */
    private fun fixed(tag: String) = tag.any { it.isDigit() }

    internal fun atLeast(have: String, need: String): Boolean {
        fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }.let { it.getOrElse(0) { 0 } to it.getOrElse(1) { 0 } }
        val (h, n) = parts(have) to parts(need)
        return h.first > n.first || h.first == n.first && h.second >= n.second
    }

    fun androidName(sdk: Int): String = when (sdk) {
        in 33..Int.MAX_VALUE -> (sdk - 20).toString()
        32 -> "12L"; 31 -> "12"; 30 -> "11"; 29 -> "10"; 28 -> "9"; 27 -> "8.1"; 26 -> "8"
        else -> "7 or older"
    }

    fun cpuName(abi: String): String = when (abi) {
        "arm64-v8a" -> "64-bit ARM"; "armeabi-v7a", "armeabi" -> "32-bit ARM"; "x86_64" -> "64-bit Intel"; "x86" -> "32-bit Intel"
        else -> abi.ifEmpty { "an unknown type" }
    }
}

/** Which graphics driver a game uses. Only Android's own works so far; a runner that can load others adds them. */
object DriverPolicy {
    const val SYSTEM = "system"

    /**
     * The first of these that can be used: what the game can't do without, the player's choice for the game, a tested
     * recommendation, the player's choice for all games, the port's own default. Else Android's driver, always.
     */
    fun choose(
        usable: (String) -> Boolean, required: String? = null, perGame: String? = null, recommended: String? = null,
        global: String? = null, portDefault: String? = null,
    ): String = listOfNotNull(required, perGame, recommended, global, portDefault).firstOrNull { it == SYSTEM || usable(it) } ?: SYSTEM
}
