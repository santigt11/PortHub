package dev.porthub.device

import dev.porthub.ports.Recipe
import dev.porthub.ports.UnityRuntime

/** One way to run a recipe's game. [id] is null for the recipe's own. [blocks]: why this device certainly can't. */
data class RuntimeOption(val id: String?, val name: String, val experimental: Boolean, val blocks: List<String>)

/** [recipe] is ready to be built with [chosen]. When nothing fits, it's the recipe as it was, and [chosen] says why not. */
data class RuntimeChoice(val recipe: Recipe, val chosen: RuntimeOption, val options: List<RuntimeOption>)

/** Picks what a game runs on, from what this device really has ([DeviceProfile]) and never from its name. */
object RuntimeResolver {
    /**
     * The first of these that this device can run: the player's choice [wanted] ("" is the recipe's own), the recipe's own runtime, then its others in
     * the order they're listed. One that's still a trial is only used when the player asked for it.
     */
    fun resolve(recipe: Recipe, device: DeviceProfile, rules: CompatibilityRules, wanted: String? = null): RuntimeChoice {
        val all = listOf<UnityRuntime?>(null) + recipe.unity?.others.orEmpty()
        val ready = all.associateWith { r -> if (r == null) recipe else recipe.with(r) }
        val options = ready.map { (r, with) ->
            r to RuntimeOption(r?.id, r?.name ?: engine(recipe) ?: recipe.name, r?.experimental ?: false, CompatibilityResolver.check(with, device, rules).blocks)
        }
        val usable = options.filter { (_, o) -> o.blocks.isEmpty() }
        val pick = usable.firstOrNull { (r, _) -> wanted != null && r?.id.orEmpty() == wanted }
            ?: usable.firstOrNull { (_, o) -> !o.experimental }
            ?: options.first()
        return RuntimeChoice(ready.getValue(pick.first), pick.second, options.map { it.second })
    }

    /** What was found out with the recipe's own runtime doesn't hold for another one. */
    private fun Recipe.with(r: UnityRuntime): Recipe =
        copy(verified = r.verified, unity = unity!!.copy(player = r.player, classLibs = r.classLibs ?: unity.classLibs, runtime = r.id))

    /** "Unity 2022.3.4f1, 32-bit": the engine PortHub builds [recipe]'s game with. Null for the others. */
    fun engine(recipe: Recipe): String? = recipe.unity?.let { "Unity ${it.player.version}, ${bits(it.player.abi)}" }

    /** "32-bit" for the CPU types Android has. */
    fun bits(abi: String): String = if ("64" in abi) "64-bit" else "32-bit"
}
