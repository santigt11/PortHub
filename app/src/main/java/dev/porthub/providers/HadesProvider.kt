package dev.porthub.providers

import dev.porthub.ports.Recipe
import dev.porthub.setup.SetupStep

/** Hades' Windows version, in PortHub's own runner. */
object HadesProvider : PortProvider {
    override val id = "hades"
    override val ownApp = true
    override val downloading = "Checking the Steam file list"
    override val mustOpen = true

    override fun handles(recipe: Recipe) = recipe.hadesAudio != null

    override fun steps(recipe: Recipe) = listOf(SetupStep.BUILD, SetupStep.INSTALL)

    override suspend fun ready(host: SetupHost, refresh: Boolean): Boolean {
        check(host.game.steamAppId == STEAM_ID) { "Only the Steam version of Hades works" }
        (host.recipe.unavailable ?: host.hades.incompatibility())?.let { error(it) }
        host.say("Looking for downloaded files")
        return !refresh && host.hades.filesKnown()
    }

    override suspend fun prepare(host: SetupHost) {
        host.step(SetupStep.BUILD)
        host.say("Preparing Hades")
        host.run(SetupPart.APP, "Preparing Hades") {
            val apk = host.hades.build { p, m -> host.progress(SetupPart.APP, p, m) }
            host.step(SetupStep.INSTALL)
            host.hades.install(apk)
            "Installed Hades"
        }
    }

    private const val STEAM_ID = 1145360
}
