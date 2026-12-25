package dev.porthub.providers

import dev.porthub.ports.Recipe
import dev.porthub.setup.SetupStep

/** Unity games: PortHub builds the game's own app on the device from Unity's player, and copies its bundles. */
object UnityProvider : PortProvider {
    override val id = "unity"
    override val ownApp = true

    override fun handles(recipe: Recipe) = recipe.unity != null

    override fun steps(recipe: Recipe) = listOf(SetupStep.BUILD, SetupStep.INSTALL)

    override fun sharedFolder(recipe: Recipe, folder: String) = "PortHub/$folder"

    override suspend fun prepare(host: SetupHost) {
        host.step(SetupStep.BUILD)
        host.say("Building ${host.game.name} for Android")
        host.run(SetupPart.APP, "Building ${host.game.name}") { build(host) }
    }

    override suspend fun buildAgain(host: SetupHost): String {
        host.step(SetupStep.BUILD)
        return build(host)
    }

    /** Builds and installs the app. The first time, Unity's player is downloaded after the player agrees to Unity's terms. */
    private suspend fun build(host: SetupHost): String {
        val game = host.game
        val spec = requireNotNull(host.recipe.unity)
        if (host.unity.needsTerms(spec)) {
            val agreed = host.ask(
                waiting = "Waiting for you to agree to Unity's terms…",
                title = "Unity's player",
                text = "${game.name} runs on Unity's Android player. PortHub downloads it once from Unity " +
                    "(about ${megabytes(spec.player)} MB) and keeps it on this device only. " +
                    (spec.classLibs?.let {
                        "It also needs Mono's libraries from Unity's Editor: PortHub reads about ${it.download / (1024 * 1024)} MB " +
                            "of the Editor download and keeps 44 MB. "
                    } ?: "") + "It's covered by Unity's terms.",
                confirm = "Agree and download",
                url = "https://unity.com/legal/terms-of-service",
                urlLabel = "Read Unity's terms",
            )
            check(agreed) { "Unity's terms weren't agreed to, so Unity's player wasn't downloaded" }
            host.unity.acceptTerms()
        }
        host.installBuilt(spec.packageName) { host.unity.build(host.recipe, host.folder, it) }
        return "Installed ${game.name}. Its bundles and saves are in Internal storage/PortHub/${host.folder}"
    }
}
