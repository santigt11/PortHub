package dev.porthub.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.porthub.PortHubApp
import dev.porthub.ports.Recipe
import dev.porthub.ports.SetupLevel
import dev.porthub.setup.SetupView
import dev.porthub.setup.StageState
import dev.porthub.store.LibraryGame

/** The pages of a game. The [tabs] share its first screen; the others open over it, and Back returns to [LAUNCH]. */
internal enum class GamePage(val title: String) {
    LAUNCH("Overview"), DETAILS("Installers"), STORAGE("Storage"), PROGRESS("Installation progress"), SETTINGS("Game settings");

    companion object { val tabs = listOf(LAUNCH, DETAILS, STORAGE) }
}

/** Square at the bottom, so the underline keeps its ends. */
private val TabCorner = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)

/** Three equal tabs, each with its own line. */
@Composable
private fun GameTabs(page: GamePage, onPage: (GamePage) -> Unit) = Row(Modifier.fillMaxWidth().selectableGroup(), Arrangement.spacedBy(8.dp)) {
    for (t in GamePage.tabs) {
        val on = t == page
        val ink = MaterialTheme.colorScheme.primary
        Column(
            Modifier.weight(1f).focusRing(TabCorner).clip(TabCorner).selectable(on, role = Role.Tab) { onPage(t) }.heightIn(min = Dim.touch),
            Arrangement.SpaceBetween, Alignment.CenterHorizontally,
        ) {
            Text(t.title, Modifier.padding(vertical = 10.dp), maxLines = 1, style = MaterialTheme.typography.bodyMedium, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) ink else Color.White)
            Box(Modifier.fillMaxWidth().height(3.dp).background(if (on) ink else PanelColors.item, CircleShape))
        }
    }
}

/**
 * The game's first screen: art, its name with the [status] beside it, the one thing to do next ([action]), then the tabs and
 * the open tab's [content]. Held sideways the art goes beside the name, so the tabs are in view without scrolling.
 * [compact]: small art, which leaves the room to the tab. [marks]: logos before [meta]. [stores]: the line below them.
 */
@Composable
internal fun LaunchLayout(
    art: @Composable (Modifier) -> Unit, title: String, status: Pair<String, Color>?, meta: String, page: GamePage, onPage: (GamePage) -> Unit, compact: Boolean,
    action: @Composable ColumnScope.() -> Unit, marks: @Composable () -> Unit = {}, stores: @Composable () -> Unit = {}, content: @Composable () -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize(), Alignment.TopCenter) {
    val wide = maxWidth >= 600.dp && maxWidth > maxHeight
    val big = if (compact) 22.sp else 26.sp
    val words: @Composable (Modifier, Boolean) -> Unit = { size, withAction ->
        Column(size, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = big, lineHeight = big * 1.2f, fontWeight = FontWeight.Bold)
                status?.let { (text, color) -> Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = color) }
            }
            Row(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                marks()
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
            }
            stores()
            if (withAction) action()
        }
    }
    Column(
        Modifier.widthIn(max = if (wide) 1100.dp else 620.dp).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = if (wide) Dim.gutter else 16.dp).padding(top = 4.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(Dim.gap),
    ) {
        val shape = Modifier.aspectRatio(616f / 353f).clip(Corner)
        val apart = Arrangement.spacedBy(20.dp)
        if (wide && compact) Row(horizontalArrangement = apart, verticalAlignment = Alignment.CenterVertically) {
            art(Modifier.weight(0.2f).then(shape))
            words(Modifier.weight(0.38f), false)
            Column(Modifier.weight(0.42f), Arrangement.spacedBy(6.dp), content = action)
        } else if (wide) Row(horizontalArrangement = apart, verticalAlignment = Alignment.CenterVertically) {
            art(Modifier.weight(0.42f).then(shape))
            words(Modifier.weight(0.58f), true)
        } else if (compact) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            art(Modifier.weight(0.4f).then(shape))
            words(Modifier.weight(0.6f), true)
        } else {
            art(Modifier.fillMaxWidth().then(shape))
            words(Modifier.fillMaxWidth(), true)
        }
        GameTabs(page, onPage)
        content()
    }
}

/** "Ready to play", or what's wrong: the colour goes with the words, never instead of them. */
@Composable
internal fun StatusLine(text: String, color: Color = PanelColors.subtle) =
    Text(text, Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = color)

@Composable
internal fun ThinBar(progress: Float, modifier: Modifier = Modifier) =
    LinearProgressIndicator({ progress }, modifier.fillMaxWidth().height(6.dp).clip(CircleShape), trackColor = PanelColors.item, drawStopIndicator = {}, gapSize = 0.dp)

/** In Play's place while a setup runs (V4 design, page 6). */
@Composable
internal fun SetupStageContent(view: SetupView, modifier: Modifier = Modifier, onChecklist: () -> Unit, onPause: () -> Unit, onMobile: (() -> Unit)?, onCancel: () -> Unit) {
    Text(view.now.label, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
    StatusLine(view.count + if (view.waiting) " / waiting for you" else if (view.now.state == StageState.QUEUED) " / in the queue" else "", if (view.waiting) MaterialTheme.colorScheme.tertiary else Color.White)
    ThinBar(view.progress, Modifier.padding(horizontal = 4.dp))
    Text(
        view.message.ifBlank { view.now.about } + (view.part?.let { "  ${(it * 100).toInt()}%" } ?: ""),
        Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle,
    )
    LinkCard("View progress", "Full checklist", modifier, onClick = onChecklist)
    onMobile?.let { LinkText("Use mobile data this time", arrow = false, onClick = it) }
    if (view.pausable) LinkText("Pause", arrow = false, color = Color.White, onClick = onPause)
    if (view.cancellable) LinkText("Cancel setup", arrow = false, color = Color.White, onClick = onCancel)
}

/** Every step of a setup and how it went. */
@Composable
internal fun SetupChecklist(view: SetupView, name: String) = Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("$name / ${view.count}", Modifier.padding(horizontal = 8.dp), color = PanelColors.subtle)
    ThinBar(view.progress, Modifier.padding(horizontal = 8.dp))
    for ((i, stage) in view.stages.withIndex()) {
        val here = i == view.at && stage.state != StageState.DONE
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(Dim.gap), verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stage.label, fontWeight = if (here) FontWeight.Bold else FontWeight.Medium, color = if (here) MaterialTheme.colorScheme.primary else Color.White)
                    if (here) Text(view.message.ifBlank { stage.about }, style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
                }
                Text(
                    stage.state.label + (view.part?.takeIf { here }?.let { " ${(it * 100).toInt()}%" } ?: ""), style = MaterialTheme.typography.bodyMedium,
                    color = when (stage.state) {
                        StageState.DONE, StageState.REUSED -> PanelColors.good
                        StageState.WAITING -> MaterialTheme.colorScheme.tertiary
                        StageState.FAILED -> MaterialTheme.colorScheme.error
                        else -> PanelColors.subtle
                    },
                )
            }
            HorizontalDivider(color = PanelColors.item)
        }
    }
}

/** What runs the game, after the store's name: "Steam / Unity player". */
internal fun runsOn(recipe: Recipe): String = when {
    recipe.macos != null -> "macOS runner"
    recipe.keepDriving != null -> "Box64 runner"
    recipe.itb != null -> "Box64 + SDL/gl4es runner"
    recipe.godot != null -> "Godot player"
    recipe.unity != null -> "Unity player, ${dev.porthub.device.RuntimeResolver.bits(recipe.unity.player.abi)}"
    recipe.hadesAudio != null -> "Hades runner"
    else -> "Android port"
}

/** Everything about a game that isn't playing it or setting it up (V4 design, page 5). [updates]: why looking for game updates is greyed out. */
@Composable
internal fun ManageGame(
    favourite: Boolean, home: String?, uninstall: String?, updates: String?, report: dev.porthub.JobState?,
    /** The stores the player has other copies from, and what to do to use one. */
    otherCopies: List<Pair<String, () -> Unit>> = emptyList(),
    onFavourite: () -> Unit, onHome: () -> Unit, onReport: (() -> Unit)?, onTell: (() -> Unit)?, onUninstall: () -> Unit, onClose: () -> Unit,
) {
    var asking by remember { mutableStateOf(false) }
    if (asking && uninstall != null) {
        Text("Uninstall this game?", style = MaterialTheme.typography.titleLarge)
        Text(uninstall)
        PanelButton("Keep it", { asking = false }, primary = true)
        PanelButton("Uninstall", { onUninstall(); onClose() })
        return
    }
    Text("Manage game", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge)
    Column {
        FlatRow(if (favourite) "Remove from favourites" else "Add to favourites", onClick = onFavourite)
        otherCopies.forEach { (store, use) -> FlatRow("Use your $store copy", onClick = { onClose(); use() }) }
        if (home != null) FlatRow(home, onClick = { onHome(); onClose() })
        if (updates != null) FlatRow("Check for game updates", later = updates)
        if (onTell != null) FlatRow("Say how it runs", "Helps players with the same device", onClick = onTell)
        if (onReport != null) FlatRow(
            "Report a problem", report?.let { it.error ?: it.message.ifBlank { if (it.running) it.label else null } } ?: "You see the report before anything is shared",
            enabled = report?.running != true, onClick = onReport,
        )
        if (uninstall != null) FlatRow("Uninstall game", ink = MaterialTheme.colorScheme.error, onClick = { asking = true })
    }
    PanelButton("Close", onClose)
}
