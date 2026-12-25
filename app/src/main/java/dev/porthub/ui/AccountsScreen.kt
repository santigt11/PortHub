package dev.porthub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.ports.FileAccess
import dev.porthub.steam.SteamState
import dev.porthub.store.Store
import kotlinx.coroutines.launch

/** Sign in or out of each store. PortHub works without any. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(onSignIn: (Store) -> Unit, onDone: () -> Unit) {
    val s = PortHubApp.services
    val steam by s.steam.state.collectAsStateWithLifecycle()
    val gog by s.gog.signedIn.collectAsStateWithLifecycle()
    val epic by s.epic.signedIn.collectAsStateWithLifecycle()
    val gogLibraryError by s.gog.libraryError.collectAsStateWithLifecycle()
    val epicLibraryError by s.epic.libraryError.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val library by s.library.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Accounts") },
                navigationIcon = {
                    IconButton(modifier = Modifier.buttonRing(), onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Sign in to a store and PortHub finds the games you own that have an Android port. It works without an account too: Add games takes your own files.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            fun count(st: Store) = library.count { it.store == st && !it.isUnowned }
            AccountRow(
                Store.STEAM,
                status = (steam as? SteamState.SignedIn)?.let { "Signed in as ${it.account} · ${count(Store.STEAM)} games" },
                onSignIn = { onSignIn(Store.STEAM) },
                onSignOut = s.steam::logout,
            )
            AccountRow(
                Store.GOG,
                status = if (gog) "Signed in · ${count(Store.GOG)} games" else null,
                onSignIn = { onSignIn(Store.GOG) },
                onRetryLibrary = if (gog && gogLibraryError) ({ scope.launch { s.gog.refreshLibrary() } }) else null,
                onSignOut = s.gog::logout,
            )
            AccountRow(
                Store.EPIC,
                status = if (epic) "Signed in${s.epic.displayName?.let { " as $it" } ?: ""} · ${count(Store.EPIC)} games" else null,
                onSignIn = { onSignIn(Store.EPIC) },
                onRetryLibrary = if (epic && epicLibraryError) ({ scope.launch { s.epic.refreshLibrary() } }) else null,
                onSignOut = s.epic::logout,
            )
            Button(onClick = onDone, modifier = Modifier.buttonRing().align(Alignment.End)) { Text("Done") }
        }
    }
}

/** When downloads run ([dev.porthub.work.Downloads]). */
@Composable
internal fun DownloadRules() {
    val work = PortHubApp.services.work
    var wifi by remember { mutableStateOf(work.wifiOnly) }
    var atOnce by remember { mutableStateOf(work.atOnce) }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Download games on Wi-Fi only", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text(
                    "On mobile data or a hotspot marked as metered, game downloads wait and then carry on by themselves.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            androidx.compose.material3.Switch(modifier = Modifier.buttonRing(), checked = wifi, onCheckedChange = { wifi = it; work.wifiOnly = it })
        }
    }
    Choice(Icons.Outlined.Download, "Games downloading at once", atOnce, listOf(1, 2, 3), { it.toString() }) { atOnce = it; work.atOnce = it }
}

/** Where downloads go, and whether they're deleted as soon as setup has copied the game files for the port. */
@Composable
internal fun StorageCard() {
    val s = PortHubApp.services
    var deleteAfter by remember { mutableStateOf(s.files.deleteAfterSetup) }
    var onCard by remember { mutableStateOf(s.files.downloadsOnCard) }
    val cardFree = remember { s.files.card()?.usableSpace }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Delete downloads after setup", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text(
                    "Saves space. The download isn't needed once the port has its files. When off, each game page offers to delete it.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            androidx.compose.material3.Switch(
                modifier = Modifier.buttonRing(),
                checked = deleteAfter,
                onCheckedChange = { deleteAfter = it; s.files.deleteAfterSetup = it },
            )
        }
    }
    if (cardFree != null || onCard) Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Download to the SD card", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text(
                    (if (cardFree != null) "${cardFree shr 30} GB free on the card. " else "No SD card found, so downloads go to internal storage. ") +
                        "Setup still copies the files a port needs to internal storage. Games you've already downloaded stay where they are.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            androidx.compose.material3.Switch(
                modifier = Modifier.buttonRing(),
                checked = onCard,
                onCheckedChange = { onCard = it; s.files.downloadsOnCard = it },
            )
        }
    }
}

/** PortHub's own log, for a bug report about something that isn't a crash. */
@Composable
internal fun LogRow() {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf<String?>(null) }
    FlatRow("Copy PortHub's log", said ?: "What it did lately, without account names or addresses. Read it before you share it") {
        scope.launch {
            val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.porthub.diagnostics.Log.tail(400, 60_000) }
            if (text.isNotEmpty()) clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
            said = if (text.isEmpty()) "Nothing logged yet" else "Copied"
        }
    }
}

/** The most recent "PortHub closed unexpectedly" report, so testers can copy it any time. */
@Composable
internal fun LastCrashReportCard() {
    val ctx = LocalContext.current
    val report = remember { dev.porthub.CrashReports.last(ctx) } ?: return
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Last crash report", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(
                report.lineSequence().take(4).joinToString("\n"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(modifier = Modifier.buttonRing(), onClick = { PortHubApp.services.actions.reviewAppReport(report) }) { Text("Review and report") }
            OutlinedButton(modifier = Modifier.buttonRing(), onClick = {
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(report))
                copied = true
            }) { Text(if (copied) "Copied" else "Copy report") }
        }
    }
}

/**
 * The prod.keys from the user's own Switch. With them, Switch port pages can convert .nsp/.xci dumps into
 * the extracted exefs/romfs folders many ports want (see backup/SwitchConvert.kt). Kept in private storage.
 */
@Composable
internal fun SwitchKeysCard() {
    val s = PortHubApp.services
    val scope = rememberCoroutineScope()
    var has by remember { mutableStateOf(s.switchConvert.hasKeys()) }
    var error by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Switch keys", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(
                "Optional. Add prod.keys from your own Switch (e.g. via Lockpick_RCM) to convert .nsp/.xci dumps into the " +
                    "exefs and romfs folders many ports need. Kept on this device only. PortHub doesn't include or download keys.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                if (has) "Keys added. Switch games can now convert .nsp/.xci." else "No keys added.",
                color = if (has) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!s.switchConvert.available()) Text("The converter isn't included in this build.", color = MaterialTheme.colorScheme.error)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(modifier = Modifier.buttonRing(), onClick = {
                    scope.launch {
                        val uri = s.actions.pickFile() ?: return@launch
                        runCatching { s.switchConvert.importKeys(uri) }
                            .onSuccess { error = null; has = true }
                            .onFailure { error = it.message }
                    }
                }) { Text(if (has) "Replace prod.keys" else "Import prod.keys") }
                if (has) OutlinedButton(modifier = Modifier.buttonRing(), onClick = { s.switchConvert.deleteKeys(); has = false }) { Text("Delete keys") }
            }
        }
    }
}

/** Folders holding the user's own game dumps (ROMs, Switch dumps) for console ports. */
@Composable
internal fun BackupsCard() {
    val s = PortHubApp.services
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val folders by s.backups.folders.collectAsStateWithLifecycle()
    val files by s.backups.files.collectAsStateWithLifecycle()
    val scanning by s.backups.scanning.collectAsStateWithLifecycle()
    val library by s.library.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    val count = library.count { it.store == Store.BACKUP && !it.isPlaceholder }
    var wantsFolder by remember { mutableStateOf(false) }
    var granted by remember { mutableStateOf(FileAccess.granted(ctx)) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { granted = FileAccess.granted(ctx); onPauseOrDispose {} }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StoreBadge(Store.BACKUP)
            Text(
                "Your own console backups (N64, Switch and more). Pick a file or folder and PortHub finds the matching port.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            files.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.substringAfterLast('/'), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(modifier = Modifier.buttonRing(), onClick = { s.backups.removeFile(f) }) { Text("Remove") }
                }
            }
            folders.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(modifier = Modifier.buttonRing(), onClick = { s.backups.removeFolder(f) }) { Text("Remove") }
                }
            }
            Text(
                if (scanning) "Scanning…" else if (folders.isEmpty() && files.isEmpty()) "No backups added yet" else "$count backups found",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            // Only folders need it, so it's only asked for once there's one to read.
            if (!granted && (wantsFolder || folders.isNotEmpty())) InfoPanel(
                "Allow file access to read a folder", "Android asks for \"${FileAccess.label}\". Single game files work without it.", icon = Icons.Outlined.Folder,
                action = "Allow file access" to { ctx.startActivity(FileAccess.settingsIntent(ctx)) },
            )
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(modifier = Modifier.buttonRing(), onClick = {
                    scope.launch {
                        val uri = s.actions.pickFile() ?: return@launch
                        runCatching { s.backups.addFile(uri) }
                            .onSuccess { p -> error = if (s.backups.gameForPath(p) == null) "That file isn't a backup PortHub knows." else null }
                            .onFailure { error = "Couldn't read that file: ${it.message}" }
                    }
                }) { Text("Add game file") }
                OutlinedButton(modifier = Modifier.buttonRing(), onClick = {
                    if (!granted) { wantsFolder = true; return@OutlinedButton }
                    scope.launch {
                        val tree = s.actions.pickFolder("Backup folder") ?: return@launch
                        if (s.backups.addFolder(tree) == null) {
                            error = "Pick a folder on internal storage or an SD card."
                        } else {
                            error = null
                            s.backups.rescan()
                        }
                    }
                }) { Text("Add folder") }
                if (folders.isNotEmpty()) OutlinedButton(
                    modifier = Modifier.buttonRing(),
                    enabled = !scanning,
                    onClick = { scope.launch { s.backups.rescan() } },
                ) { Text("Rescan") }
            }
        }
    }
}

@Composable
private fun AccountRow(
    store: Store, status: String?, onSignIn: () -> Unit, onSignOut: () -> Unit, onRetryLibrary: (() -> Unit)? = null,
) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StoreBadge(store)
                Text(status ?: "Not signed in", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (onRetryLibrary != null) {
                    Text("Couldn't read your ${store.label} games.", color = MaterialTheme.colorScheme.error)
                    OutlinedButton(modifier = Modifier.buttonRing(), onClick = onRetryLibrary) { Text("Try again") }
                }
            }
            if (status == null) Button(modifier = Modifier.buttonRing(), onClick = onSignIn) { Text("Sign in") }
            else TextButton(modifier = Modifier.buttonRing(), onClick = onSignOut) { Text("Sign out") }
        }
    }
}
