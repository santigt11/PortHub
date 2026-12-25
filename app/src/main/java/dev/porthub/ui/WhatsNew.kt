package dev.porthub.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.AppUpdater
import dev.porthub.PortHubApp
import kotlinx.coroutines.launch

/** After an update: what changed since the version the player had. Settings opens it too. */
@Composable
fun WhatsNewDialog() {
    val updater = PortHubApp.services.updater
    val notes by updater.whatsNew.collectAsStateWithLifecycle()
    if (notes.isNotEmpty()) NotesDialog(notes, updater::closeWhatsNew)
}

@Composable
internal fun NotesDialog(notes: List<AppUpdater.Notes>, onClose: () -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val uri = LocalUriHandler.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        Modifier.padding(16.dp).widthIn(max = 640.dp).fillMaxWidth().background(PanelColors.panel, RoundedCornerShape(18.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            if (notes.size == 1) "What's new in PortHub ${notes[0].version}" else "What's new in PortHub",
            style = MaterialTheme.typography.titleLarge, color = Color.White,
        )
        // Text has nothing to select, so Up and Down scroll it. At its end, Down goes on to the buttons.
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().focusRequester(focus).onKeyEvent { e ->
                val by = when (e.key) {
                    Key.DirectionDown -> if (scroll.canScrollForward) 1 else 0
                    Key.DirectionUp -> if (scroll.canScrollBackward) -1 else 0
                    else -> 0
                }
                if (by == 0) return@onKeyEvent false
                if (e.type == KeyEventType.KeyDown) scope.launch { scroll.animateScrollBy(by * scroll.viewportSize * 0.6f) }
                true
            }.focusable().verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            for (n in notes) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (notes.size > 1) GroupLabel("Version ${n.version}")
                MarkdownText(n.text)
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PanelButton("Close", onClose, Modifier.weight(1f), primary = true)
            PanelButton("Open on GitHub", { runCatching { uri.openUri(notes[0].page) } }, Modifier.weight(1f))
        }
    }
}
