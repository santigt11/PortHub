package dev.porthub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.backup.Backups
import dev.porthub.backup.SystemFiles
import kotlinx.coroutines.launch

/**
 * Accounts: the folder with the player's own console system files (keys, firmware, BIOS). PortHub lists what it
 * recognises there, and port pages check their requirements against it.
 */
@Composable
internal fun SystemFilesCard() {
    val s = PortHubApp.services
    val scope = rememberCoroutineScope()
    val folder by s.systemFiles.folder.collectAsStateWithLifecycle()
    val found by s.systemFiles.found.collectAsStateWithLifecycle()
    val scanning by s.systemFiles.scanning.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("System files", fontWeight = FontWeight.Bold)
            Text(
                "Keys, firmware or BIOS from your own console, which some ports need. Add files or pick a folder; game " +
                    "pages show what's covered. Nothing is uploaded, and PortHub doesn't include or download these files.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                folder?.let { "Folder: ${it.replace(android.os.Environment.getExternalStorageDirectory().path, "Internal storage")}" }
                    ?: "No folder picked.",
            )
            when {
                scanning -> Text("Checking…", style = MaterialTheme.typography.bodySmall)
                found.isEmpty() -> Text(
                    if (folder != null) "Nothing recognised in this folder yet." else "No system files yet.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> for (f in found) {
                    val imported = s.systemFiles.isImported(f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            (if (f.verified) "✓ " else "? ") + "${f.kind.label}: ${f.detail} (${f.file.name}" +
                                (if (imported) ", imported)" else ")"),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (f.verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f),
                        )
                        if (imported) TextButton(modifier = Modifier.buttonRing(), onClick = { scope.launch { s.systemFiles.removeImported(f) } }) { Text("Remove") }
                    }
                }
            }
            if (found.any { !it.verified }) Text(
                "? means PortHub recognised the kind of file but not its checksum: it may be a different version or a bad dump.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(modifier = Modifier.buttonRing(), onClick = {
                    scope.launch {
                        val uri = s.actions.pickFile() ?: return@launch
                        runCatching { s.systemFiles.importFile(uri) }
                            .onSuccess { error = null }
                            .onFailure { error = it.message }
                    }
                }, enabled = !scanning) { Text("Import file") }
                OutlinedButton(modifier = Modifier.buttonRing(), onClick = {
                    scope.launch {
                        val tree = s.actions.pickFolder("Folder with your system files") ?: return@launch
                        val path = Backups.treeToPath(tree)
                        if (path == null) { error = "Pick a folder on internal storage or the SD card."; return@launch }
                        error = null
                        s.systemFiles.setFolder(path)
                        s.systemFiles.rescan()
                    }
                }) { Text(if (folder == null) "Pick folder" else "Change folder") }
                if (folder != null) {
                    OutlinedButton(modifier = Modifier.buttonRing(), onClick = { scope.launch { s.systemFiles.rescan() } }, enabled = !scanning) { Text("Check again") }
                }
            }
        }
    }
}

/** Port pages: each system file the port needs, and whether the system files folder has it. */
@Composable
internal fun SystemRequirements(requires: List<String>) {
    if (requires.isEmpty()) return
    val s = PortHubApp.services
    val found by s.systemFiles.found.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (code in requires) {
            val kind = SystemFiles.Kind.of(code)
            val label = kind?.label ?: code
            val have = found.filter { it.kind == kind }.maxByOrNull { if (it.verified) 1 else 0 }
            val (text, color) = when {
                kind == null -> "Also needs: $label" to MaterialTheme.colorScheme.onSurfaceVariant
                have?.verified == true -> "✓ $label found (${have.detail})" to MaterialTheme.colorScheme.primary
                have != null -> "? $label found, but its checksum isn't one PortHub knows (${have.file.name})" to MaterialTheme.colorScheme.tertiary
                else -> "✗ Needs $label: ${kind.howTo}, then add it to your system files (Settings, System files and keys)" to MaterialTheme.colorScheme.error
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = color)
        }
    }
}
