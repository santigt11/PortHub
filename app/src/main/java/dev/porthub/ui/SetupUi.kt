package dev.porthub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.JobState
import dev.porthub.PortHubApp
import dev.porthub.ports.PortStatus
import dev.porthub.ports.Recipe
import dev.porthub.setup.Readiness
import dev.porthub.setup.SetupStatus
import dev.porthub.setup.SetupStep
import dev.porthub.store.LibraryGame
import kotlinx.coroutines.launch

/** What's known about an installed port before Play: whether its setup is whole, and what its app says. */
internal class PortCheck(val ready: Readiness, val status: PortStatus?, val problem: String?) {
    /** The last start ended in a crash. Shown until the player has read it. */
    @Composable
    fun FailedStartCard(game: LibraryGame, recipe: Recipe) {
        val s = PortHubApp.services
        val at = status?.failedAt ?: return
        var dismissed by remember(at) { mutableStateOf(s.gameSettings.failureDismissed(recipe, at)) }
        if (!dismissed) FailedStart(recipe, game, status.driver.takeIf { status.driverFailed }, s.actions.canStartSafe(recipe, status)) {
            s.gameSettings.dismissFailure(recipe, at)
            dismissed = true
        }
    }
}

/** Play stays possible whatever this says, since an older install may still work when setting it up again stopped half-way. */
@Composable
internal fun rememberPortCheck(game: LibraryGame, recipe: Recipe?, installed: Boolean, tick: Int, setup: JobState?): PortCheck {
    val s = PortHubApp.services
    val records by s.journal.records.collectAsStateWithLifecycle()
    val record = recipe?.let { records[it.id] }
    val ready = remember(recipe, record, tick, installed, setup?.running) { if (recipe == null) Readiness.NOT_INSTALLED else s.actions.readiness(game, recipe) }
    val status by produceState<PortStatus?>(null, recipe?.id, installed, tick) { value = if (installed && recipe != null) s.actions.portStatus(recipe) else null }
    return PortCheck(ready, status, when {
        ready == Readiness.UNFINISHED -> {
            val doing = record?.takeIf { it.status != SetupStatus.DONE && it.step != SetupStep.PREFLIGHT }?.step?.doing ?: "putting the game files in place"
            if (record?.status == SetupStatus.PAUSED) "Setup is paused while $doing. The game may not work until it's finished."
            else "Setup stopped while $doing" + (record?.error?.let { ": ${it.trimEnd('.')}." } ?: ".") + " The game may not work until it's finished."
        }
        ready == Readiness.REPLACED -> "The installed app isn't the one PortHub set up: it's signed by someone else."
        status?.storage == false -> "Allow storage access when the game asks: its files are in Internal storage."
        else -> null
    })
}

/** The game crashed while starting (V7 page 14). Shown once for each such start. [driver]: the graphics driver it crashed with. */
@Composable
internal fun FailedStart(recipe: Recipe, game: LibraryGame, driver: String?, safe: Boolean, onDismiss: () -> Unit) {
    val s = PortHubApp.services
    val mods by produceState(false, recipe.id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { s.actions.modInstaller(recipe) == null && s.actions.mods(game, recipe)?.list().orEmpty().any { it.on } }
    }
    val back by produceState(false, recipe.id) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { s.actions.previous(game, recipe)?.let { it.installed && it.fits != false } == true } }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("The last start failed", fontWeight = FontWeight.SemiBold)
            Text(
                (if (driver != null) "The game crashed while starting with ${s.drivers.find(driver)?.name ?: "another graphics driver"}. It uses Android's own driver from now on."
                else "The game crashed before it got going.") +
                    (if (safe) " Safe mode starts it once with the default settings. Your game files and saves stay as they are." else "") +
                    (if (safe && mods) " It also turns your mods off; the game's settings turn them back on." else "") +
                    (if (back) " If it worked before its last update, the Storage tab can put the previous version back." else ""),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (safe) SafeStartButton(recipe, game, onDismiss)
                TextButton(onClick = onDismiss, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) { Text("OK") }
            }
        }
    }
}

@Composable
private fun SafeStartButton(recipe: Recipe, game: LibraryGame, onStarted: () -> Unit) {
    val start = rememberSafeStart(recipe, game, onStarted)
    OutlinedButton(onClick = start, modifier = Modifier.focusRing(RoundedCornerShape(24.dp))) { Text("Launch in safe mode") }
}

/** Starts the game in safe mode, or says why it can't. */
@Composable
internal fun rememberSafeStart(recipe: Recipe, game: LibraryGame, onStarted: () -> Unit = {}): () -> Unit {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    return {
        scope.launch {
            try {
                PortHubApp.services.actions.startSafe(recipe, game)
                onStarted()
            } catch (e: IllegalStateException) {
                android.widget.Toast.makeText(ctx, e.message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
