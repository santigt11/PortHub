package dev.porthub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.AppUpdater
import dev.porthub.PortHubApp

/** A strip at the top of the library when a newer PortHub is out (until the player taps Later for that version). */
@Composable
fun UpdateBanner() {
    val updater = PortHubApp.services.updater
    val state by updater.state.collectAsStateWithLifecycle()
    var dismissed by remember { mutableStateOf(updater.dismissed) }
    val update = when (val st = state) {
        is AppUpdater.State.Available -> st.update
        is AppUpdater.State.Downloading -> st.update
        is AppUpdater.State.Failed -> st.update
        else -> null
    } ?: return
    if (state is AppUpdater.State.Available && dismissed == update.version) return
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (val st = state) {
                        is AppUpdater.State.Downloading -> "Downloading PortHub ${update.version}…"
                        is AppUpdater.State.Failed -> st.message
                        else -> "PortHub ${update.version} is out (you have ${updater.currentVersion})"
                    },
                    Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                if (state !is AppUpdater.State.Downloading) {
                    TextButton(modifier = Modifier.buttonRing(), onClick = { updater.dismissed = update.version; dismissed = update.version }) { Text("Later") }
                    Button(onClick = { updater.install(update) }, modifier = Modifier.focusRing()) {
                        Text(if (state is AppUpdater.State.Failed) "Try again" else "Update")
                    }
                }
            }
            (state as? AppUpdater.State.Downloading)?.let { d ->
                if (d.progress != null && d.progress < 1f) LinearProgressIndicator({ d.progress }, Modifier.fillMaxWidth())
                else Text("Confirm the update in Android's dialog. PortHub restarts when it's done.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

/** Accounts screen: the installed version, automatic checks on or off, and a manual check. */
@Composable
fun UpdatesCard() {
    val updater = PortHubApp.services.updater
    val state by updater.state.collectAsStateWithLifecycle()
    var auto by remember { mutableStateOf(updater.autoCheck) }
    var reading by remember { mutableStateOf<AppUpdater.Update?>(null) }
    reading?.let { u -> NotesDialog(listOf(AppUpdater.Notes(u.version, u.notes, u.page))) { reading = null } }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("PortHub updates", fontWeight = FontWeight.Bold)
                    Text(
                        "Version ${updater.currentVersion}. Checks GitHub for a new release when PortHub starts. " +
                            "Updates install over this version and keep your sign-ins, downloads and games.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(modifier = Modifier.buttonRing(), checked = auto, onCheckedChange = { auto = it; updater.autoCheck = it })
            }
            when (val st = state) {
                is AppUpdater.State.Checking -> Text("Checking…", style = MaterialTheme.typography.bodySmall)
                is AppUpdater.State.UpToDate -> Text("PortHub is up to date.", style = MaterialTheme.typography.bodySmall)
                is AppUpdater.State.Failed -> Text(st.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                is AppUpdater.State.Downloading -> {
                    Text("Downloading PortHub ${st.update.version}…", style = MaterialTheme.typography.bodySmall)
                    if (st.progress != null && st.progress < 1f) LinearProgressIndicator({ st.progress }, Modifier.fillMaxWidth())
                }
                is AppUpdater.State.Available -> {
                    Text("PortHub ${st.update.version} is available (${st.update.size / (1024 * 1024)} MB).", fontWeight = FontWeight.Bold)
                    // Its beginning: the window with all of it scrolls with the D-pad, a long card doesn't.
                    if (st.update.notes.isNotBlank()) MarkdownText(st.update.notes, limit = 4)
                }
                AppUpdater.State.Idle -> {}
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val available = (state as? AppUpdater.State.Available)?.update
                    ?: (state as? AppUpdater.State.Failed)?.update
                if (available != null) {
                    Button(modifier = Modifier.buttonRing(), onClick = { updater.install(available) }) { Text("Update to ${available.version}") }
                    OutlinedButton(modifier = Modifier.buttonRing(), onClick = { reading = available }) { Text("What's new") }
                } else {
                    OutlinedButton(
                        modifier = Modifier.buttonRing(),
                        onClick = updater::check,
                        enabled = state !is AppUpdater.State.Checking && state !is AppUpdater.State.Downloading,
                    ) { Text("Check now") }
                    OutlinedButton(modifier = Modifier.buttonRing(), onClick = updater::openWhatsNew) { Text("What's new in ${updater.currentVersion}") }
                }
            }
        }
    }
}
