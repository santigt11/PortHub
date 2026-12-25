package dev.porthub.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.outlined.Cloud
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.Actions
import dev.porthub.Actions.SaveGate
import dev.porthub.JobState
import dev.porthub.PortHubApp
import dev.porthub.saves.SaveStatus
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SyncProblem
import androidx.compose.runtime.mutableIntStateOf
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import dev.porthub.ports.Recipe
import dev.porthub.saves.SavePlan
import dev.porthub.saves.Side
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val pill = RoundedCornerShape(24.dp)

/** What the cloud of [game]'s store is called. */
internal val LibraryGame.cloudName get() = if (store == Store.STEAM || store == Store.GOG) "${store.label} Cloud" else "Cloud saves"

/** Cloud, at the top of a game's page, with where its saves stand. Opens the saves panel; nothing syncs until the player asks there. */
@Composable
internal fun CloudSavesButton(game: LibraryGame, recipes: List<Recipe>, status: SaveStatus?) {
    val s = PortHubApp.services
    var open by remember { mutableStateOf(false) }
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    SyncLabel(game.cloudName, busy = jobs[s.actions.cloudKey(game)]?.running == true, status) { open = true }
    if (open) CloudSavesPanel(game, recipes) { open = false }
}

/** On narrow screens the words are left to the page below. */
@Composable
internal fun SyncLabel(cloud: String, busy: Boolean, status: SaveStatus?, onClick: () -> Unit) = TextButton(onClick, Modifier.focusRing(pill)) {
    val color = if (busy) MaterialTheme.colorScheme.primary else status?.color() ?: Color.White
    Icon(if (busy || status == null) Icons.Outlined.Cloud else status.icon, cloud + (status?.let { ": ${it.label}" } ?: ""), Modifier.size(22.dp), tint = color)
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
    val text = if (busy) "Syncing" else status?.label?.takeIf { wide }
    if (text != null) Text(text, Modifier.padding(start = 8.dp), color = color, fontWeight = FontWeight.Bold, maxLines = 1)
}

internal val SaveStatus.icon get() = when (kind) {
    SaveStatus.Kind.SYNCED, SaveStatus.Kind.UNSEEN -> Icons.Outlined.CloudDone
    SaveStatus.Kind.LOCAL_ONLY -> Icons.Outlined.Smartphone
    SaveStatus.Kind.CHANGED -> Icons.Outlined.CloudUpload
    SaveStatus.Kind.CLOUD_NEWER -> Icons.Outlined.CloudDownload
    SaveStatus.Kind.CONFLICT, SaveStatus.Kind.CUT_OFF -> Icons.Outlined.SyncProblem
    SaveStatus.Kind.UNSUPPORTED, SaveStatus.Kind.SIGNED_OUT, SaveStatus.Kind.NO_ACCESS -> Icons.Outlined.CloudOff
    SaveStatus.Kind.NOT_SYNCED, SaveStatus.Kind.NOT_SET_UP -> Icons.Outlined.CloudQueue
}

@Composable
internal fun SaveStatus.color(): Color = when {
    kind == SaveStatus.Kind.SYNCED -> PanelColors.good
    kind.urgent -> MaterialTheme.colorScheme.tertiary
    else -> PanelColors.subtle
}

/** "Synced yesterday, 10:21 PM. No changes ..." */
@Composable
internal fun SaveStatus.line(): String = label + ". " + detail + if (at > 0) " Last synced: ${whenText(at)}." else ""

/**
 * Where [game]'s saves stand, kept up to date while it's on screen. [cloud]: also ask the store what's in the cloud; that
 * changes nothing there or here.
 */
@Composable
internal fun rememberSaveStatus(game: LibraryGame, recipes: List<Recipe>, cloud: Boolean, again: Any? = null): SaveStatus? {
    val s = PortHubApp.services
    val actions = s.actions
    var resumed by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { resumed++; onPauseOrDispose {} }
    val running by remember(game.key) { s.jobs.state.map { it[actions.cloudKey(game)]?.running == true }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(false)
    val steam by s.steam.state.collectAsStateWithLifecycle()
    val gog by s.gog.signedIn.collectAsStateWithLifecycle()
    val status by produceState(actions.knownSaveStatus(game), game.key, recipes, resumed, running, steam, gog, again) {
        if (running) return@produceState
        value = actions.saveStatus(game, recipes)
        if (cloud && (game.steamAppId != null || game.store == Store.GOG)) while (true) {
            if (actions.lookAtCloud(game)) value = actions.saveStatus(game, recipes)
            delay(5000)
        }
    }
    return status
}

/** "Yesterday, 10:21 PM" */
@Composable
private fun whenText(ms: Long): String = DateUtils.getRelativeDateTimeString(
    LocalContext.current, ms, DateUtils.DAY_IN_MILLIS, 2 * DateUtils.DAY_IN_MILLIS, 0,
).toString()

internal enum class SavesPage { MAIN, BACKUPS, LOCAL }

@Composable
internal fun CloudSavesPanel(game: LibraryGame, recipes: List<Recipe>, start: SavesPage = SavesPage.MAIN, onClose: () -> Unit) {
    val s = PortHubApp.services
    val actions = s.actions
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    val job = jobs[actions.cloudKey(game)]
    val installed = remember(recipes) { recipes.filter(s::isInstalled).distinctBy { it.id } }
    val able = installed.filter { it.syncsSaves }
    var picked by remember { mutableStateOf(able.singleOrNull()) }
    var page by remember { mutableStateOf(start) }
    // Looked at for as long as the panel is open, so the buttons come alive by themselves once the game has closed.
    val gate by produceState<SaveGate?>(null, picked?.id) {
        val r = picked ?: return@produceState
        while (true) {
            value = actions.saveGate(game, r)
            delay(1000)
        }
    }
    var saidClosed by remember(picked) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(gate) { if (gate == SaveGate.OPEN || gate == SaveGate.WRITING) saidClosed = false }
    val closed = gate == SaveGate.CLOSED || (gate == SaveGate.UNKNOWN && saidClosed)
    PanelDialog(onDismiss = { if (page == SavesPage.MAIN) onClose() else page = SavesPage.MAIN }) {
        val r = picked
        val working = job?.running == true
        val busy = working || (r != null && !closed)
        when {
            r == null -> {
                PanelTitle(game.cloudName, game.name)
                if (able.isNotEmpty()) {
                    Text("Which port's saves?")
                    for (a in able) PanelButton(a.name, { picked = a })
                } else {
                    Text(if (installed.isEmpty()) "Set up the game first to sync its saves." else "PortHub can't reach this port's saves, so it can't sync them.")
                    if (game.steamAppId != null && s.placer.hasAllFilesAccess()) PanelButton("Keep a copy of the cloud saves in PortHub", { actions.copyCloudSaves(game) }, enabled = !busy)
                }
                PanelStatus(job)
                PanelButton("Close", onClose)
            }
            page == SavesPage.BACKUPS -> {
                val backups by produceState<List<File>?>(null, r.id, busy) { value = withContext(Dispatchers.IO) { actions.listSaveBackups(game, r) } }
                BackupsContent(r.name, game.cloudName, backups, !busy, onRestore = { page = SavesPage.MAIN; actions.restoreSaves(game, r, it) }, onBack = { page = SavesPage.MAIN })
            }
            page == SavesPage.LOCAL -> {
                PanelTitle("Import / export local save", r.name)
                Text("Export makes a zip in the game's PortHub folder. Neither button touches ${game.cloudName}.", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
                PanelButton("Export saves", { page = SavesPage.MAIN; actions.exportSaves(game, r) }, enabled = !busy)
                PanelButton("Import saves from a zip", { page = SavesPage.MAIN; actions.importSaves(game, r) }, enabled = !busy)
                if (r.hadesAudio != null) {
                    PanelButton("Export .sav files", { page = SavesPage.MAIN; actions.transferHades(game, restore = false) }, enabled = !busy)
                    PanelButton("Import a .sav file", { page = SavesPage.MAIN; actions.transferHades(game, restore = true) }, enabled = !busy)
                    Text(".sav exports and backups are in Files → PortHub Saves.", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
                }
                PanelButton("Back", { page = SavesPage.MAIN })
            }
            else -> SyncContent(
                store = game.store.label, port = r.name, status = rememberSaveStatus(game, remember(r) { listOf(r) }, cloud = true), canUpload = r.canUploadSaves(game.store), busy = busy, job = job,
                gate = { if (!working) GateLine(gate, saidClosed) { saidClosed = true } },
                onSync = { actions.syncSaves(game, r, it) }, onBackups = { page = SavesPage.BACKUPS }, onLocal = { page = SavesPage.LOCAL }, onClose = onClose,
            )
        }
    }
}

@Composable
private fun PanelTitle(title: String, under: String) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(title, style = MaterialTheme.typography.titleLarge)
    Text(under, style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
}

/** Why the buttons are greyed out. When the port can't say whether it's open, the player confirms that it's closed. */
@Composable
internal fun GateLine(gate: SaveGate?, saidClosed: Boolean, onClosed: () -> Unit) {
    val text = when (gate) {
        null -> "Checking whether the game is closed"
        SaveGate.NO_ACCESS -> "PortHub needs All files access to reach the saves."
        SaveGate.SETTING_UP -> "Wait for Set up to finish."
        SaveGate.OPEN -> "The game is still open. Quit it from its own menu, so it saves, or close it in the recent apps list."
        SaveGate.WRITING -> "The game has just saved. Waiting a few seconds."
        SaveGate.UNKNOWN -> if (saidClosed) return else "PortHub can't see whether this game is open. Quit it from its own menu first."
        SaveGate.CLOSED -> return
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
    if (gate == SaveGate.UNKNOWN) PanelButton("I've quit the game", onClosed)
}

@Composable
private fun PanelStatus(job: JobState?) {
    if (job?.running == true) LinearProgressIndicator(Modifier.fillMaxWidth())
    (job?.error ?: job?.message)?.takeIf { it.isNotBlank() }?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = when {
            job?.error != null -> MaterialTheme.colorScheme.error
            job?.running == true -> PanelColors.subtle
            else -> PanelColors.good
        })
    }
}

@Composable
internal fun SyncContent(
    store: String, port: String, status: SaveStatus?, canUpload: Boolean, busy: Boolean, job: JobState?,
    gate: @Composable () -> Unit, onSync: (Side?) -> Unit, onBackups: () -> Unit, onLocal: () -> Unit, onClose: () -> Unit,
) {
    PanelTitle("$store Cloud", "$port / $store account")
    if (status != null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(status.icon, null, Modifier.size(22.dp), tint = status.color())
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(status.label, fontWeight = FontWeight.Bold, color = status.color())
            Text(status.detail, style = MaterialTheme.typography.bodyMedium)
            Text(if (status.at > 0) "Last successful sync: ${whenText(status.at)}" else "No sync has finished yet", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        }
    }
    PanelStatus(job)
    gate()
    PanelButton(if (status?.kind == SaveStatus.Kind.CONFLICT) "Choose which save to keep" else "Sync now  (compare both copies)", { onSync(null) }, primary = true, enabled = !busy)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelButton("Download from $store", { onSync(Side.CLOUD) }, Modifier.weight(1f), enabled = !busy)
        PanelButton("Upload to $store", { onSync(Side.DEVICE) }, Modifier.weight(1f), enabled = !busy && canUpload)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelButton("Backup history", onBackups, Modifier.weight(1f), enabled = !busy)
        PanelButton("Import / export", onLocal, Modifier.weight(1f), enabled = !busy)
    }
    Text(
        "Manual only. The game must be closed." + if (canUpload) "" else " Upload isn't available for this game yet.",
        style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle,
    )
    PanelButton("Close", onClose)
}

@Composable
internal fun BackupsContent(port: String, cloud: String, backups: List<File>?, enabled: Boolean, onRestore: (File) -> Unit, onBack: () -> Unit) {
    var asking by remember { mutableStateOf<File?>(null) }
    val b = asking
    if (b != null) {
        PanelTitle("Restore these saves?", b.name)
        Text("They replace the ones on this device, which are backed up first. $cloud stays as it is.")
        PanelButton("Restore", { onRestore(b) }, primary = true, enabled = enabled)
        PanelButton("Cancel", { asking = null })
        return
    }
    PanelTitle("Backup history", port)
    if (backups?.isEmpty() == true) Text("No backups yet. PortHub makes one whenever a sync replaces saves.")
    for (f in backups.orEmpty().take(20)) PanelButton(f.name, { asking = f }, enabled = enabled)
    PanelButton("Back", onBack)
}

/** Asks which saves to keep. Shown over whatever screen is open. */
@Composable
fun SaveChoiceDialog() {
    val actions = PortHubApp.services.actions
    val choice by actions.saveChoice.collectAsStateWithLifecycle()
    val c = choice ?: return
    PanelDialog(onDismiss = { actions.completeSaveChoice(null) }) { ConflictContent(c.plan, c.canUpload, c.store, actions::completeSaveChoice) }
}

@Composable
internal fun ConflictContent(plan: SavePlan, canUpload: Boolean, store: String, onChoose: (Side?) -> Unit) {
    // Nothing is chosen at first: the player has to say which copy stays.
    var side by remember(plan) { mutableStateOf<Side?>(null) }
    PanelTitle("Save conflict", "Choose which save to keep")
    Text(when {
        plan.ask && plan.neverSynced -> "These copies differ, and were never synced here before."
        plan.ask -> "Both copies changed since your last sync."
        plan.from == Side.DEVICE -> "Only the save on this device changed since your last sync."
        else -> "Only the $store Cloud save changed since your last sync."
    }, style = MaterialTheme.typography.bodyMedium)
    val device: @Composable (Modifier) -> Unit = { SaveCard("On this device", plan.newestDevice, plan.deviceFiles, plan.deviceBytes, side == Side.DEVICE, canUpload, it) { side = Side.DEVICE } }
    val cloud: @Composable (Modifier) -> Unit = { SaveCard("$store Cloud", plan.newestCloud, plan.cloudFiles, plan.cloudBytes, side == Side.CLOUD, true, it) { side = Side.CLOUD } }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 420.dp) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { device(Modifier.weight(1f)); cloud(Modifier.weight(1f)) }
        else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { device(Modifier); cloud(Modifier) }
    }
    Text(
        when {
            side == Side.DEVICE -> "The save on this device is sent to $store Cloud. "
            side == Side.CLOUD -> "The $store Cloud save is copied to this device. "
            !canUpload -> "Sending this device's save isn't ready for this game yet. To keep it, cancel. "
            else -> ""
        } + "The save that gets replaced is backed up first.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle,
    )
    PrimaryButton("Confirm selected save", enabled = side != null) { onChoose(side) }
    LinkCard("Cancel", "Keep both unchanged", color = PanelColors.item) { onChoose(null) }
}

@Composable
private fun SaveCard(title: String, time: Long, files: Int, bytes: Long, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) = Column(
    modifier.fillMaxWidth().focusRing(RoundedCornerShape(16.dp), 2.dp).padding(4.dp).clip(PanelItemShape)
        .background(if (selected) PanelColors.item else PanelColors.item.copy(alpha = 0.45f))
        .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent, PanelItemShape)
        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).alpha(if (enabled) 1f else 0.5f)
        .heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
) {
    Text(title, fontWeight = FontWeight.Bold, color = if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.White)
    if (time > 0) Text(whenText(time), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    Text("$files ${if (files == 1) "file" else "files"} / ${Formatter.formatShortFileSize(LocalContext.current, bytes)}", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
}
