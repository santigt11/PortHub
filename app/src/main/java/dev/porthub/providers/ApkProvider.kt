package dev.porthub.providers

import dev.porthub.ports.Recipe
import dev.porthub.setup.SetupStep
import dev.porthub.store.LibraryGame

/** A port with an app of its own: install it, then put the game's files where it reads them. */
object ApkProvider : PortProvider {
    override val id = "apk"
    override val ownApp = false

    override fun handles(recipe: Recipe) = true

    override fun steps(recipe: Recipe) = buildList {
        add(SetupStep.INSTALL)
        if (recipe.needsGameFiles) add(SetupStep.PREPARE)
    }

    override suspend fun prepare(host: SetupHost) {
        val recipe = host.recipe
        if (host.needsInstall()) {
            host.step(SetupStep.INSTALL)
            host.say("Installing the port")
            host.run(SetupPart.APP, "Installing ${recipe.name}") { host.installPort() }
        }
        host.installCompanions()
        if (recipe.needsGameFiles) {
            host.step(SetupStep.PREPARE)
            host.say("Copying game files")
            host.run(SetupPart.FILES, "Copying game files") { host.placeFiles() }
        }
    }

    override fun nextStep(recipe: Recipe, game: LibraryGame) = when (recipe.data.mode) {
        "stage" -> " — now follow the steps under \"Finish in the port\""
        "source" -> " — pick ${game.meta["path"]} when the port asks for your game"
        else -> ""
    }
}
