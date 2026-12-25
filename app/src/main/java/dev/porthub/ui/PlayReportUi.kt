package dev.porthub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.porthub.PortHubApp
import dev.porthub.diagnostics.PlayProblem
import dev.porthub.diagnostics.PlayReport
import dev.porthub.diagnostics.PlayResult
import dev.porthub.diagnostics.Smoothness
import dev.porthub.ports.Recipe
import dev.porthub.store.LibraryGame

/** Asks how the game runs, then shows the report that makes. */
@Composable
internal fun PlayReportDialog(game: LibraryGame, recipe: Recipe, close: () -> Unit) {
    val s = PortHubApp.services
    val before = remember(recipe) { s.ownPlayReports[recipe.id] }
    PanelDialog(close) {
        PlayReportContent(game.name, before, onDone = { result, smooth, problems -> close(); s.actions.reviewPlay(game, recipe, result, smooth, problems) }, onClose = close)
    }
}

@Composable
internal fun PlayReportContent(name: String, before: PlayReport?, onDone: (PlayResult, Smoothness?, List<PlayProblem>) -> Unit, onClose: () -> Unit) {
    var result by remember { mutableStateOf(before?.result) }
    var smooth by remember { mutableStateOf(before?.smooth) }
    var problems by remember { mutableStateOf(before?.problems.orEmpty().toSet()) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("How does it run?", style = MaterialTheme.typography.titleLarge)
        Text(name, style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
    }
    Column {
        for (r in PlayResult.entries) Row(
            Modifier.fillMaxWidth().focusRing(Corner, 2.dp).clip(Corner).selectable(result == r, role = Role.RadioButton) { result = r }
                .heightIn(min = 52.dp).padding(horizontal = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            RadioButton(result == r, null)
            Column(Modifier.weight(1f)) {
                Text(r.label, fontWeight = FontWeight.SemiBold)
                Text(r.under, style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
            }
        }
    }
    if (result != null && result != PlayResult.FAILS) {
        GroupLabel("How smooth?")
        Chips(Smoothness.entries, { it.label }, { it == smooth }) { smooth = if (smooth == it) null else it }
    }
    if (result != null && result != PlayResult.GREAT) {
        GroupLabel("What goes wrong?")
        Chips(PlayProblem.entries, { it.label }, { it in problems }) { problems = if (it in problems) problems - it else problems + it }
    }
    PanelButton("See the report", {
        val r = result ?: return@PanelButton
        // Only what's still on the screen: the player may have changed the answer above.
        onDone(r, smooth.takeIf { r != PlayResult.FAILS }, if (r == PlayResult.GREAT) emptyList() else PlayProblem.entries.filter { it in problems })
    }, primary = true, enabled = result != null)
    PanelButton("Close", onClose)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Chips(all: List<T>, label: (T) -> String, on: (T) -> Boolean, press: (T) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    for (item in all) FilterChip(
        on(item), { press(item) }, { Text(label(item)) }, Modifier.focusRing(),
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = MaterialTheme.colorScheme.onPrimary),
    )
}

/** What players say, kept apart from what PortHub checked itself. [onTell]: the game is installed, so this player can say something too. */
@Composable
internal fun PlayerWords(recipe: Recipe, onTell: (() -> Unit)?) {
    val s = PortHubApp.services
    val lines = remember(recipe) { s.playerWords(recipe) }
    val own = remember(recipe) { s.ownPlayReports[recipe.id] }
    GroupLabel("What players say")
    if (lines.isEmpty()) Text("No reports from players yet.", color = PanelColors.subtle)
    else {
        lines.forEach { Text(it) }
        Text("From players. PortHub didn't test these.", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
    }
    own?.let { Text("You said on ${it.day}: ${it.result.label.lowercase()}", color = PanelColors.subtle) }
    if (onTell != null) PanelButton(if (own == null) "Say how it runs" else "Change what you said", onTell)
}
