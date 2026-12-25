package dev.porthub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.ports.Recipe
import dev.porthub.store.LibraryGame
import dev.porthub.store.SharedKind
import dev.porthub.store.StorageKind
import dev.porthub.store.StorageUse
import dev.porthub.work.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "App 1.1 GB · Saves 20 MB" */
internal fun parts(bytes: Map<StorageKind, Long>): String =
    StorageKind.entries.mapNotNull { k -> bytes[k]?.takeIf { it > 0 }?.let { "${k.label} ${amount(it)}" } }.joinToString(" · ")

internal fun amount(bytes: Long): String = if (bytes in 1 until (1L shl 20)) "under 1 MB" else Space.size(bytes)

/** Everything PortHub and its games take (Settings, Storage & downloads). [open] shows a game's page. */
@Composable
internal fun StorageList(open: (String) -> Unit) {
    val s = PortHubApp.services
    val library by s.library.collectAsStateWithLifecycle()
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    val job = jobs[s.actions.storageKey]
    val use by produceState<StorageUse?>(null, library.size, job?.running) {
        if (job?.running != true) withContext(Dispatchers.IO) { s.actions.storageUse { value = it } }
    }
    StorageRows(use, job?.error ?: job?.message?.takeIf { job.running }, busy = job?.running == true, onClear = s.actions::clearShared, onOpen = open)
}

@Composable
internal fun StorageRows(use: StorageUse?, said: String?, busy: Boolean, onClear: (SharedKind) -> Unit, onOpen: (String) -> Unit) = Column(Modifier.fillMaxWidth()) {
    var clear by remember { mutableStateOf<SharedKind?>(null) }
    clear?.let { kind ->
        PanelDialog({ clear = null }) {
            Text("Delete ${kind.label.lowercase()}?", style = MaterialTheme.typography.titleLarge)
            Text("Games and saves stay." + if (kind == SharedKind.TOOLS) " The next Set up that builds a game's app downloads what it needs again." else "")
            PanelButton("Delete", { clear = null; onClear(kind) }, primary = true)
            PanelButton("Cancel", { clear = null })
        }
    }
    GroupLabel("What takes space" + (use?.let { ": ${amount(it.total)}" } ?: ""), Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
    if (use?.done != true || busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp))
    said?.let { Text(it, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle) }
    if (use == null) { Text("Measuring…", Modifier.padding(8.dp), color = PanelColors.subtle); return@Column }
    for (g in use.games) FlatRow("${g.name}: ${amount(g.total)}", parts(g.bytes), onClick = g.key?.let { k -> { onOpen(k) } })
    for (kind in SharedKind.entries) {
        val bytes = use.shared[kind] ?: 0
        if (bytes <= 0) continue
        val can = kind == SharedKind.TOOLS || kind == SharedKind.TEMPORARY
        FlatRow("${kind.label}: ${amount(bytes)}", kind.about, enabled = !busy, onClick = if (can) ({ clear = kind }) else null)
    }
    Text(
        "Without the data installed games keep in their own storage: Android shows that in its app settings.",
        Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle,
    )
}

/** What one game takes, and its previous version (the game page's Storage tab). [changed]: measure again. */
@Composable
internal fun GameStorage(game: LibraryGame, recipes: List<Recipe>, changed: Any?) {
    val s = PortHubApp.services
    val jobs by s.jobs.state.collectAsStateWithLifecycle()
    val restoring = recipes.map { jobs[s.actions.restoreKey(it)] }
    val working = recipes.any { r -> listOf(s.actions.setupKey(r), s.actions.apkKey(r)).any { jobs[it]?.running == true } }
    val bytes by produceState<Map<StorageKind, Long>?>(null, game.key, changed, working, restoring.map { it?.running }) {
        value = withContext(Dispatchers.IO) { s.actions.gameBytes(game, recipes) }
    }
    val previous by produceState(emptyList<Pair<Recipe, dev.porthub.Actions.Previous>>(), game.key, changed, working, restoring.map { it?.running }) {
        value = withContext(Dispatchers.IO) { recipes.mapNotNull { r -> s.actions.previous(game, r)?.let { r to it } } }
    }
    Column(Modifier.fillMaxWidth()) {
        bytes?.let { b -> for (k in StorageKind.entries) b[k]?.takeIf { it > 0 && k != StorageKind.PREVIOUS }?.let { FlatRow(k.label, amount(it)) } }
        for ((r, p) in previous) PreviousRow(p, busy = working || jobs[s.actions.restoreKey(r)]?.running == true,
            onRestore = { s.actions.restorePrevious(game, r) }, onDelete = { s.actions.deletePrevious(r) })
        for (job in restoring.filterNotNull()) {
            if (job.running) if (job.progress != null) LinearProgressIndicator({ job.progress }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
            (job.error ?: job.message).takeIf { it.isNotBlank() }?.let {
                Text(it, Modifier.padding(8.dp), style = MaterialTheme.typography.bodyMedium, color = if (job.error != null) MaterialTheme.colorScheme.error else PanelColors.subtle)
            }
        }
    }
}

@Composable
internal fun PreviousRow(p: dev.porthub.Actions.Previous, busy: Boolean, onRestore: () -> Unit, onDelete: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(p.app.installedAt))
    val can = p.installed && p.fits != false
    if (asking) PanelDialog({ asking = false }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Previous version", style = MaterialTheme.typography.titleLarge)
            Text(when {
                !p.installed -> "The game isn't installed now, so there's nothing to go back from."
                p.fits == false -> "The game's files were updated since, so this version no longer fits them."
                else -> "Puts back the game's app from $date, for when an update made things worse. The app you have now is kept in its place if there's room. " +
                    "Your saves are backed up first, but a game saved with the newer version may not open in this one." +
                    if (p.fits == null) " PortHub doesn't know which game files this version was made for. If the game doesn't start, set it up again." else ""
            })
            if (can) PanelButton("Go back to it", { asking = false; onRestore() }, primary = true)
            PanelButton("Delete it", { asking = false; onDelete() })
            PanelButton("Cancel", { asking = false })
        }
    }
    FlatRow("Previous version: ${amount(p.app.bytes)}", if (can) "The app from $date. Go back to it, or delete it" else "The app from $date. It can't be used now", enabled = !busy) { asking = true }
}
