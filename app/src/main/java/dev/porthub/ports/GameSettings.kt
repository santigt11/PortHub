package dev.porthub.ports

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What PortHub can change about a port from the game's Settings page. Only what the port really obeys belongs here: an
 * option nobody reads is worse than none. [version] is the shape of this block; options of a newer one are left out.
 */
@Serializable
data class SettingsSpec(val version: Int = 1, val options: List<OptionSpec> = emptyList()) {
    /** The options this PortHub understands and [recipe] can be started with. */
    fun usable(recipe: Recipe): List<OptionSpec> = if (version != VERSION) emptyList() else options.filter { o ->
        o.valid && if (o.runner.isEmpty()) recipe.launch != null else recipe.godot != null || recipe.unity != null && (recipe.unity.il2cpp == null || o.runner.all { it == "fps" })
    }

    companion object {
        const val VERSION = 1
        /** The extras a choice may set. A game's path, saves folder and Steam id aren't settings. */
        val EXTRAS = setOf("porthub_touch", "porthub_layout")
        val FLAGS = setOf("porthub_pad_mouse")
        /** What the Unity and Godot runners keep for a game, over the bridge (BridgeProvider.SETTINGS). */
        val RUNNER = mapOf("height" to 360..4320, "fps" to 20..240)
    }
}

@Serializable
enum class OptionTab {
    @SerialName("graphics") GRAPHICS,
    @SerialName("controls") CONTROLS,
}

/** One setting with a fixed list of [choices], applied through the port's intent extras or, for Unity and Godot games, the bridge. */
@Serializable
data class OptionSpec(val id: String, val tab: OptionTab, val name: String, val default: String, val choices: List<ChoiceSpec>) {
    val valid: Boolean get() = choices.size > 1 && choices.any { it.value == default } && choices.distinctBy { it.value }.size == choices.size &&
        choices.all { c -> c.extras.keys.all { it in SettingsSpec.EXTRAS } && c.flags.keys.all { it in SettingsSpec.FLAGS } &&
            c.runner.all { (k, v) -> SettingsSpec.RUNNER[k]?.contains(v) == true } && (c.runner.isEmpty() || (c.extras.isEmpty() && c.flags.isEmpty())) }

    /** The runner's numbers this option sets. Empty: it goes through the intent. */
    val runner: Set<String> get() = choices.flatMap { it.runner.keys }.toSet()

    fun choice(value: String?): ChoiceSpec = choices.firstOrNull { it.value == value } ?: choices.first { it.value == default }
}

/** [extras] and [flags] replace what the recipe's [LaunchSpec] gives; a null extra isn't sent. A choice with neither changes nothing. */
@Serializable
data class ChoiceSpec(
    val value: String,
    val label: String,
    val extras: Map<String, String?> = emptyMap(),
    val flags: Map<String, Boolean> = emptyMap(),
    /** Numbers for the Unity or Godot runner ([SettingsSpec.RUNNER]). One that isn't given is the game's own business. */
    val runner: Map<String, Int> = emptyMap(),
)

/**
 * The player's settings for each port, kept on this device. What was asked for is stored apart from what the port was last
 * started with, so the page can say when a change is still waiting for the next launch.
 */
class GameSettings(private val store: Store) {
    constructor(context: Context) : this(object : Store {
        private val prefs = context.getSharedPreferences("game_settings", Context.MODE_PRIVATE)
        override fun get(key: String) = prefs.getString(key, null)
        override fun put(values: Map<String, String?>) = prefs.edit().apply { values.forEach { (k, v) -> if (v == null) remove(k) else putString(k, v) } }.apply()
    })

    interface Store {
        fun get(key: String): String?
        /** Null removes. */
        fun put(values: Map<String, String?>)
    }

    private fun options(recipe: Recipe) = recipe.settings?.usable(recipe).orEmpty()
    private fun key(recipe: Recipe, o: OptionSpec) = "${recipe.id}|${o.id}"
    private fun appliedKey(recipe: Recipe, where: String) = "$where|${recipe.id}"

    /** Option id to chosen value. A value the recipe no longer offers counts as the default. */
    fun values(recipe: Recipe): Map<String, String> = options(recipe).associate { it.id to it.choice(store.get(key(recipe, it))).value }

    fun set(recipe: Recipe, option: OptionSpec, value: String) =
        store.put(mapOf(key(recipe, option) to option.choice(value).value.takeIf { it != option.default }))

    /** The Steam branch the player chose among [SteamSpec.versions]. Null: the recipe's own choice. */
    fun branch(recipe: Recipe): String? = store.get("${recipe.id}|steam branch")?.takeIf { b -> recipe.steam.versions.any { it.branch == b } }
    fun setBranch(recipe: Recipe, branch: String) =
        store.put(mapOf("${recipe.id}|steam branch" to branch.takeIf { it != recipe.steam.versions.first().branch }))

    /** The player's choice among [UnitySpec.others]: a [UnityRuntime.id], or "" for the recipe's own. Null: PortHub picks. */
    fun runtime(recipe: Recipe): String? = store.get("${recipe.id}|runtime")
    fun setRuntime(recipe: Recipe, id: String?) {
        store.put(mapOf("${recipe.id}|runtime" to id.orEmpty()))
        runtimeChanges.value += 1
    }
    /** Goes up with every [setRuntime]: open pages look their recipes up again. */
    val runtimeChanges = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun reset(recipe: Recipe) = store.put(options(recipe).associate { key(recipe, it) to null })

    /** Changes [extras] and [flags] to what the player chose. */
    fun apply(recipe: Recipe, extras: MutableMap<String, String>, flags: MutableMap<String, Boolean>) {
        val values = values(recipe)
        for (o in options(recipe)) {
            val c = o.choice(values[o.id])
            for ((k, v) in c.extras) if (v == null) extras.remove(k) else extras[k] = v
            flags += c.flags
        }
    }

    /** The numbers for the Unity runner, or null when [recipe] has no such options. */
    fun runner(recipe: Recipe): Map<String, Int>? {
        val options = options(recipe).filter { it.runner.isNotEmpty() }.ifEmpty { return null }
        val values = values(recipe)
        return options.fold(emptyMap()) { all, o -> all + o.choice(values[o.id]).runner }
    }

    private fun describe(values: Map<String, String>) = values.toSortedMap().entries.joinToString(";") { "${it.key}=${it.value}" }
    private fun defaults(recipe: Recipe) = options(recipe).associate { it.id to it.default }

    /** The port was started ([LAUNCH]) or its home-screen app made ([HOME]) with the current settings. */
    fun markApplied(recipe: Recipe, where: String) {
        if (options(recipe).isNotEmpty()) store.put(mapOf(appliedKey(recipe, where) to describe(values(recipe))))
    }

    /** Whether [where] still has other settings than the current ones. Before its first launch a port has the defaults. */
    fun waiting(recipe: Recipe, where: String): Boolean =
        options(recipe).isNotEmpty() && (store.get(appliedKey(recipe, where)) ?: describe(defaults(recipe))) != describe(values(recipe))

    /** The player has seen that [recipe]'s start at [at] failed, so the page needn't bring it up again. */
    fun dismissFailure(recipe: Recipe, at: Long) = store.put(mapOf("failed|${recipe.id}" to at.toString()))
    fun failureDismissed(recipe: Recipe, at: Long) = store.get("failed|${recipe.id}") == at.toString()

    /** The player changed something from the default. */
    fun changed(recipe: Recipe): Boolean = values(recipe) != defaults(recipe)

    companion object {
        const val LAUNCH = "launched"
        const val HOME = "home"
    }
}
