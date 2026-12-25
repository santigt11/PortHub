package dev.porthub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.porthub.PortHubApp

/**
 * Settings > Support PortHub, for V7's page 27. PortHub doesn't know who supports it, so nothing here is locked or linked to an
 * account: previews are posted on Ko-fi at [url], and which channel is on is simply which build is installed.
 */
@Composable
internal fun SupportPage(url: String, updates: () -> Unit) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    val updater = PortHubApp.services.updater
    val preview = updater.preview
    Column(Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(14.dp), Arrangement.spacedBy(8.dp)) {
        Text("Free and open source, always.", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Text("Help fund ports and development. Everything in PortHub works the same without it.")
        PrimaryButton("Open Ko-fi in the browser") { uri.openUri(url) }
    }
    GroupLabel("Release channel", Modifier.padding(start = 4.dp, top = 8.dp))
    Channel("Stable", "Public, tested releases", on = !preview, updates)
    Channel("Supporter Preview", "Early access, experimental", on = preview) { uri.openUri(url) }
    Text(
        if (preview) "You have ${updater.currentVersion}. PortHub offers the next Stable release that's newer than this preview, and keeps your sign-ins, games and settings. Back up your saves before you update."
        else "Previews are posted on Ko-fi. They install over this PortHub and keep your sign-ins, games and settings, but new things in them can break. Stable needs no sign-in and gets every fix.",
        Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle,
    )
}

@Composable
private fun Channel(name: String, about: String, on: Boolean, press: () -> Unit) = Row(
    Modifier.fillMaxWidth().focusRing(Corner).clip(Corner).background(PanelColors.panel)
        .border(1.dp, if (on) MaterialTheme.colorScheme.primary else PanelColors.item, Corner)
        .clickable(role = Role.Button, onClick = press).heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 10.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(name, fontWeight = FontWeight.Bold)
        Text(about, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
    }
    if (on) Text("INSTALLED", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
}
