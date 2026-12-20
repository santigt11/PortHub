package dev.porthub.ui

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.device.DriverPolicy
import dev.porthub.device.InstalledDriver
import dev.porthub.ports.PortStatus
import dev.porthub.ports.Recipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The graphics driver library (V7 page 12): what's here, which one games use, adding and removing. */
@Composable
internal fun DriverLibrary(onDismiss: () -> Unit) {
    val s = PortHubApp.services
    val drivers = s.drivers
    val installed by drivers.installed.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var global by remember { mutableStateOf(drivers.global) }
    var busy by remember { mutableStateOf<String?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<InstalledDriver?>(null) }
    fun work(doing: String, block: suspend () -> String?) {
        busy = doing; said = null
        scope.launch {
            said = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "That didn't work." } finally { busy = null }
        }
    }
    PanelDialog({ if (busy == null) onDismiss() }) {
        val gone = removing
        when {
            adding -> {
                Text("Add a graphics driver", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Pick a driver package (.zip) made for AdrenoTools, like the ones emulators use. PortHub tests it on this device before adding it.")
                Text("A driver is a program that runs inside your game. Only add one from a source you trust.", color = PanelColors.subtle)
                PanelButton("Choose a package", {
                    adding = false
                    work("Testing the driver on this device") { s.actions.pickFile()?.let { uri -> "Added ${drivers.add(uri).name}. Choose it here for all games, or in a game's Graphics settings." } }
                }, primary = true)
                PanelButton("Cancel", { adding = false })
            }
            gone != null -> {
                val users = s.actions.driverGames().filter { drivers.chosen(it)?.id == gone.id }
                Text("Remove ${gone.name}?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(if (users.isEmpty()) "No installed game uses it." else "${users.joinToString { it.game ?: it.name }} will go back to ${if (global == gone.id) "Android's own driver" else "the default"}.")
                PanelButton("Remove", {
                    removing = null
                    work("Removing the driver") {
                        drivers.remove(gone); global = drivers.global; s.actions.sendDrivers()
                        "Removed ${gone.name}."
                    }
                }, primary = true)
                PanelButton("Cancel", { removing = null })
            }
            else -> LibraryContent(
                installed, global, drivers::usable, drivers.supported(),
                s.recipes.all.filter { it.drivers }.map { it.game ?: it.name }.distinct(), busy, said,
                onGlobal = { id -> drivers.global = id; global = drivers.global; work("Telling your games") { s.actions.sendDrivers(); null } },
                onAdd = { adding = true }, onRemove = { removing = it }, onDone = onDismiss,
            )
        }
    }
}

@Composable
internal fun LibraryContent(
    installed: List<InstalledDriver>, global: String, usable: (InstalledDriver) -> Boolean, supported: Boolean, games: List<String>,
    busy: String?, said: String?, onGlobal: (String) -> Unit, onAdd: () -> Unit, onRemove: (InstalledDriver) -> Unit, onDone: () -> Unit,
) {
    Text("Graphics drivers", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Text(
        if (!supported) "Other drivers only work on 64-bit ARM devices with Android 9 or newer, so games here use Android's own."
        else if (games.isEmpty()) "Other drivers aren't enabled for any game yet, so everything uses Android's own driver."
        else "The default for games that can use another driver: ${games.joinToString()}. Everything else keeps Android's own.",
        style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle,
    )
    DriverRow("Android's own driver", listOf("Default. The one ports are tested with"), global == DriverPolicy.SYSTEM, busy == null) { onGlobal(DriverPolicy.SYSTEM) }
    val ctx = LocalContext.current
    for (d in installed) {
        val ok = usable(d)
        DriverRow(
            d.name,
            listOfNotNull(
                listOf(d.vendor, d.version).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { null },
                if (ok) "Works on ${d.gpu}" else "Doesn't work since the last system update",
                "64-bit ARM, ${Formatter.formatShortFileSize(ctx, d.bytes)}, SHA-256 ${d.id.take(12)}",
            ),
            global == d.id, busy == null && ok, onRemove = { onRemove(d) }.takeIf { busy == null },
        ) { onGlobal(d.id) }
    }
    if (busy != null) { Text(busy, color = PanelColors.subtle); LinearProgressIndicator(Modifier.fillMaxWidth()) }
    if (said != null) Text(said, color = MaterialTheme.colorScheme.primary)
    if (supported) PanelButton("Add a driver package", onAdd, primary = true, enabled = busy == null)
    PanelButton("Done", onDone, enabled = busy == null)
}

@Composable
private fun DriverRow(name: String, details: List<String>, selected: Boolean, enabled: Boolean, onRemove: (() -> Unit)? = null, onClick: () -> Unit) = Row(
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Row(
        Modifier.weight(1f).focusRing(PanelItemShape).clip(PanelItemShape).background(if (selected) PanelColors.selected else PanelColors.item.copy(alpha = 0.6f))
            .selectable(selected, enabled, Role.RadioButton, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column {
            Text(name, fontWeight = FontWeight.Bold)
            for (d in details) Text(d, style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
        }
    }
    if (onRemove != null) Text(
        "Remove", Modifier.focusRing(PanelItemShape).clip(PanelItemShape).clickable(onClickLabel = "Remove $name", onClick = onRemove).padding(horizontal = 12.dp, vertical = 14.dp),
        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
    )
}

/** A game's own driver choice, in its Graphics settings. [status]: what its app said, null while it hasn't. [tick] changes with the choice. */
@Composable
internal fun DriverSetting(recipe: Recipe, installed: Boolean, status: Result<PortStatus?>?, tick: Int, onSetUp: () -> Unit, onChanged: () -> Unit) {
    val s = PortHubApp.services
    val all by s.drivers.installed.collectAsStateWithLifecycle()
    var library by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (library) DriverLibrary { library = false; onChanged() }
    if (installed && status != null && status.getOrNull()?.drivers != true) {
        Text("This game was set up before it could use another graphics driver. Set it up again to choose one; your saves stay.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        PanelButton("Set up again", onSetUp, primary = true)
        return
    }
    val choices = remember(all, tick) { driverChoices(all.filter(s.drivers::usable), s.drivers.find(s.drivers.global)) }
    val own = remember(all, tick) { s.drivers.forGame(recipe) }
    val news = status?.getOrNull()?.let { driverNews(it, remember(all, tick) { s.drivers.chosen(recipe) }) }
    val failed = status?.getOrNull()?.let { it.driverFailed || it.driverError != null } == true
    DriverSettingContent(choices, own, news, failed && !retry,
        onPick = { s.drivers.setForGame(recipe, it); onChanged() }, onLibrary = { library = true },
        onRetry = { retry = true; scope.launch { try { s.actions.sendDriver(recipe, again = true) } finally { retry = false; onChanged() } } })
}

@Composable
internal fun DriverSettingContent(
    choices: List<Pair<String, String?>>, own: String?, news: String?, failed: Boolean, onPick: (String?) -> Unit, onLibrary: () -> Unit, onRetry: () -> Unit,
) {
    val at = choices.indexOfFirst { it.second == own }.coerceAtLeast(0)
    FlatRows(listOf {
        Picker("Graphics driver", choices.map { it.first } + "Manage drivers", at, { if (it < choices.size) onPick(choices[it].second) else onLibrary() }) { open ->
            SettingRow("Graphics driver", choices[at].first, onClick = open)
        }
    })
    if (news != null) Text(news, style = MaterialTheme.typography.bodyMedium, color = if (failed) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)
    if (failed && news != null) PanelButton("Try this driver again", onRetry)
}

/** A game's driver choices: label to what [dev.porthub.device.DriverRegistry.setForGame] takes. */
internal fun driverChoices(installed: List<InstalledDriver>, global: InstalledDriver?): List<Pair<String, String?>> =
    if (global == null) listOf("System default" to null) + installed.map { it.name to it.id }
    else listOf("Default (${global.name})" to null, "Android's own" to DriverPolicy.SYSTEM) + installed.map { it.name to it.id }

/** Under the driver row: what the game really did with the choice. Null: nothing to say. */
internal fun driverNews(status: PortStatus, chosen: InstalledDriver?): String? = when {
    chosen == null || status.driver != chosen.id -> null
    status.driverFailed -> "The game crashed while starting with ${chosen.name}, so it uses Android's own driver now."
    status.driverError != null -> "Couldn't load ${chosen.name}: ${status.driverError}. The game used Android's own driver."
    status.driverUsed != null -> "The last start used ${status.driverUsed}."
    else -> "Applies on next launch"
}
