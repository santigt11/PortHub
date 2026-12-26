package dev.porthub

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import java.io.File

/**
 * Opens the installed PortHub game that belongs to a `.steam` shortcut. iiSU (and similar frontends) runs
 * `dev.porthub/.LaunchSteamActivity -a android.intent.action.VIEW -d %ROM_URI%`; the file only carries the
 * Steam app id, and this finishes immediately after handing over to the game's app.
 */
class LaunchSteamActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        try {
            val appId = steamAppId(intent) ?: run {
                Toast.makeText(this, "That shortcut has no Steam app id.", Toast.LENGTH_SHORT).show()
                return
            }
            nativePackage(appId)?.let { pkg ->
                packageManager.getLaunchIntentForPackage(pkg)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (runCatching { startActivity(launch) }.isSuccess) return
                }
            }
            val s = PortHubApp.services
            val recipes = s.recipes.all.filter { appId in it.steamAppIds && it.unavailable == null && it.backup == null }
            val recipe = recipes.firstOrNull { r ->
                val pkg = s.installer.knownPackage(r)
                pkg != null && s.installer.isInstalled(pkg)
            }
            if (recipe == null) {
                val name = recipes.firstOrNull()?.game ?: recipes.firstOrNull()?.name
                Toast.makeText(this, if (name != null) "Set up $name in PortHub first." else "No PortHub port for Steam app $appId.", Toast.LENGTH_LONG).show()
                return
            }
            val game = LibraryGame(Store.STEAM, appId.toString(), recipe.game ?: recipe.name)
            if (!s.actions.launchPort(recipe, game)) Toast.makeText(this, "Couldn't start ${recipe.game ?: recipe.name}.", Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Toast.makeText(this, t.message ?: "Couldn't open the PortHub game.", Toast.LENGTH_SHORT).show()
        } finally {
            finish()
        }
    }

    private fun steamAppId(intent: Intent?): Int? {
        if (intent == null) return null
        val raw = when {
            intent.data != null -> readUri(intent.data!!)
            intent.getStringExtra("rom") != null -> readPath(intent.getStringExtra("rom")!!)
            else -> intent.dataString
        } ?: return null
        return Regex("\\d+").find(raw)?.value?.toIntOrNull()
    }

    private fun readUri(uri: Uri): String? = runCatching {
        when (uri.scheme?.lowercase()) {
            "content" -> contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            "file" -> uri.path?.let(::readPath)
            else -> uri.toString()
        }
    }.getOrNull()

    private fun readPath(path: String): String? = runCatching { File(path).readText() }.getOrNull()

    companion object {
        const val HADES_STEAM_APP = 1145360
        const val HADES_MOBILE_PACKAGE = "com.hades.port"

        /** A native Android port to use instead of the PortHub runner for this Steam app, when it is installed. */
        internal fun nativePackage(appId: Int): String? = if (appId == HADES_STEAM_APP) HADES_MOBILE_PACKAGE else null
    }
}
