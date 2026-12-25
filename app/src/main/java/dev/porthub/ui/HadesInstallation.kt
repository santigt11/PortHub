package dev.porthub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.porthub.JobState
import dev.porthub.ports.Recipe

internal val SetupPurple = Color(0xFFBD91FF)

@Composable
internal fun HadesInstallation(
    recipe: Recipe, setup: JobState?,
    installed: Boolean, cached: Boolean, enabled: Boolean,
    onReinstall: () -> Unit, onUpdate: () -> Unit,
    /** Set when this PortHub has a newer runner than the installed game. */
    onRunner: (() -> Unit)? = null,
) {
    val busy = setup?.running == true
    val shape = RoundedCornerShape(18.dp)
    val subtle = MaterialTheme.colorScheme.onSurfaceVariant
    var expanded by rememberSaveable(recipe.id) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().background(Color(0xEE18161F), shape)
            .border(1.dp, Color(0xFF41384F), shape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!busy) {
            Text(if (installed) "Ready to play" else "Installation", style = MaterialTheme.typography.titleLarge)
            setup?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text(when {
                installed && cached -> "Steam download saved on this device. Reinstall without downloading the game again."
                installed -> "Game files are stored in Hades. Your local saves stay on this device."
                cached -> "PortHub will check the saved download and build Hades on this device."
                else -> "PortHub downloads the Steam files, and builds the Android app. Allow about 8 GiB."
            }, style = MaterialTheme.typography.bodyMedium)
            if (!installed) Text("Android will ask you to confirm installation.", color = SetupPurple)
            if (onRunner != null) {
                Text("This PortHub has a newer Hades runner. Your game files and saves stay, and nothing is downloaded.")
                androidx.compose.material3.Button(onClick = onRunner, enabled = enabled, modifier = Modifier.focusRing(RoundedCornerShape(24.dp))) { Text("Update runner") }
            }
            if (installed || cached) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (installed && cached) OutlinedButton(onClick = onReinstall, enabled = enabled,
                        modifier = Modifier.focusRing(RoundedCornerShape(24.dp))) { Text("Reinstall") }
                    TextButton(onClick = onUpdate, enabled = enabled, modifier = Modifier.focusRing(RoundedCornerShape(24.dp))) {
                        Text(if (cached) "Update from Steam" else "Download again", color = SetupPurple)
                    }
                }
            }
            HorizontalDivider(color = Color(0xFF41384F))
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.focusRing(RoundedCornerShape(20.dp))) {
                Text("Compatibility and saves", color = SetupPurple)
                Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = SetupPurple)
            }
            if (expanded) {
                Text(recipe.notes, style = MaterialTheme.typography.bodySmall, color = subtle)
                Text("Quit Hades before using the cloud menu. Exports and backups appear in Files → PortHub Saves. PortHub only copies Hades saves from Steam Cloud, never to it.",
                    style = MaterialTheme.typography.bodySmall, color = subtle)
            }
        }
    }
}
