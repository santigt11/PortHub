package dev.porthub.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.TextButton
import androidx.compose.material3.IconButton
import dev.porthub.ports.PortNames
import androidx.compose.material.icons.outlined.Build
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.porthub.PortHubApp
import dev.porthub.StepOverlay
import dev.porthub.ports.Recipe
import dev.porthub.ports.SetupLevel
import dev.porthub.store.LibraryGame
import dev.porthub.store.Store

/** The room between cards; inside one, related things are [Dim.gap] apart. */
private val Apart = 24.dp

/**
 * The Installers tab, one card per question: what must be allowed (first, and gone once it is), which installer, does it fit, what setting up does,
 * who made it, what else there is. Held sideways they sit in two columns of about the same height.
 */
@Composable
internal fun InstallersLayout(
    choose: @Composable () -> Unit, compatibility: @Composable () -> Unit, permissions: @Composable () -> Unit,
    steps: @Composable () -> Unit, about: @Composable () -> Unit, others: @Composable () -> Unit,
) = BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
    val apart = Arrangement.spacedBy(Apart)
    if (maxWidth >= 600.dp) {
        val (left, right) = remember { FocusRequester() to FocusRequester() }
        // The D-pad comes in at the installers, and right goes to the second column or nowhere; it would find the top bar's menu otherwise.
        Row(
            Modifier.focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Down) left.requestFocus(FocusDirection.Down) } }.focusGroup(),
            Arrangement.spacedBy(16.dp),
        ) {
            Column(
                Modifier.weight(1f).focusRequester(left).focusProperties {
                    onExit = { if (requestedFocusDirection == FocusDirection.Right && !right.requestFocus(FocusDirection.Right)) cancelFocusChange() }
                }.focusGroup(), apart,
            ) { choose(); steps(); about() }
            Column(
                Modifier.weight(1f).focusRequester(right).focusProperties {
                    onExit = { if (requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
                }.focusGroup(), apart,
            ) { permissions(); compatibility(); others() }
        }
    } else Column(verticalArrangement = apart) { permissions(); choose(); compatibility(); steps(); about(); others() }
}

/** Lets a row in a card reach [by] past the card's text on both sides, so its focus ring doesn't cut the words. */
internal fun Modifier.bleed(by: Dp = 8.dp) = layout { item, limits ->
    val extra = by.roundToPx()
    val wide = limits.maxWidth + 2 * extra
    val placed = item.measure(limits.copy(minWidth = wide, maxWidth = wide))
    layout(limits.maxWidth, placed.height) { placed.place(-extra, 0) }
}

@Composable
internal fun SectionCard(
    title: String, icon: ImageVector? = null, under: String? = null,
    background: Color = PanelColors.panel, line: Color = PanelColors.line, ink: Color = Color.White,
    trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) = Column(
    Modifier.fillMaxWidth().background(background, Corner).border(1.dp, line, Corner).padding(16.dp), Arrangement.spacedBy(Dim.gap),
) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = ink)
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            under?.let { FitText(it, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle) }
        }
        trailing()
    }
    content()
}

/** Every installer of the game; the marked one is what the rest of the tab is about. [notes] are the marked one's. */
@Composable
internal fun ChooseInstaller(
    game: LibraryGame, recipes: List<Recipe>, viewed: Recipe, best: Recipe?, installed: List<Recipe>, notes: String, onView: (Recipe) -> Unit,
) = SectionCard(if (recipes.size > 1) "Choose an installer" else "Installer") {
    val several = recipes.size > 1
    var open by rememberSaveable(game.key) { mutableStateOf(false) }
    val ports by PortHubApp.services.catalog.ports.collectAsStateWithLifecycle()
    Column(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
        for (r in recipes) {
            val on = r == viewed
            val entry = catalogOf(r, ports)
            val facts = listOfNotNull(
                developerOf(r, entry)?.let { "By $it" }, entry?.state,
                "Recommended".takeIf { several && r == best }, "Installed".takeIf { r in installed }, "Can't be installed".takeIf { r.unavailable != null },
            )
            Row(
                Modifier.fillMaxWidth().focusRing(Corner).clip(Corner)
                    .background(if (on) PanelColors.selected.copy(alpha = 0.55f) else Color.Transparent)
                    .border(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else PanelColors.line, Corner)
                    .then(
                        if (several) Modifier.selectable(on, role = Role.RadioButton) {
                            open = !on || !open
                            onView(r)
                        } else if (notes.isNotBlank()) Modifier.clickable(role = Role.Button) { open = !open } else Modifier
                    )
                    .heightIn(min = Dim.row).padding(horizontal = 12.dp, vertical = 10.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                if (several) RadioButton(on, null)
                InstallerName(game, r, facts, if (on && open) notes else "", Modifier.weight(1f))
                if (on && notes.isNotBlank()) Chevron(open)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstallerName(game: LibraryGame, r: Recipe, facts: List<String>, notes: String, modifier: Modifier) =
    Column(modifier, Arrangement.spacedBy(3.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            RunnerMark(r)
            FitText(PortNames.short(r.name, game.name, repoOf(r)), fontWeight = FontWeight.SemiBold)
            levelOf(game, r)?.let { LevelPill(it) }
            if (r.verified) VerifiedPill() else UnverifiedPill()
            if (r.supportsMods) ModsPill()
        }
        FitText(facts.joinToString("\u00a0· "), style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
        if (notes.isNotBlank()) FitText(notes, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
    }

private fun levelOf(game: LibraryGame, r: Recipe): SetupLevel? =
    SetupLevel.of(r, if (game.store == Store.BACKUP) PortHubApp.services.backups.inputFor(r) else null)

/** PortHub has set this port up and played it. */
@Composable
private fun VerifiedPill() = Row(
    Modifier.background(Color(0xFF12351F), CircleShape).padding(horizontal = 8.dp, vertical = 3.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
) {
    Icon(Icons.Outlined.VerifiedUser, null, Modifier.size(14.dp), tint = Color(0xFF7FE0A0))
    Text("Verified", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = Color(0xFFBFF0CF))
}

/** Only there while something still has to be allowed. Blue, like nothing else on the page. */
@Composable
internal fun PermissionsCard(needsFileAccess: Boolean) {
    val ctx = LocalContext.current
    val s = PortHubApp.services
    val files = !needsFileAccess || s.placer.hasAllFilesAccess()
    val install = s.installer.canInstall()
    if (files && install) return
    SectionCard(
        "Permissions needed", Icons.Outlined.Shield, "Required to install this port.",
        PanelColors.notice, PanelColors.noticeLine, PanelColors.noticeInk,
    ) {
        if (!install) Permission(Icons.Outlined.Download, "Install apps") {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
        }
        if (!files) Permission(Icons.Outlined.Folder, "File access") { ctx.startActivity(dev.porthub.ports.FileAccess.settingsIntent(ctx)) }
    }
}

@Composable
private fun Permission(icon: ImageVector, label: String, onAllow: () -> Unit) {
    HorizontalDivider(color = PanelColors.noticeLine.copy(alpha = 0.35f))
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = PanelColors.noticeInk)
        Text(label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        OutlinedButton(
            onAllow, Modifier.focusRing(CircleShape), border = BorderStroke(1.dp, PanelColors.noticeLine),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White), contentPadding = PaddingValues(horizontal = 14.dp),
        ) { Text("Allow") }
    }
}

/** A step's number, or a tick once it's done, joined to the step above. */
@Composable
internal fun StepNumber(number: String, done: Boolean) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.width(2.dp).height(10.dp).background(if (number == "1") Color.Transparent else PanelColors.subtle.copy(alpha = 0.5f)))
    Box(Modifier.size(28.dp).background(if (done) PanelColors.good else Color(0xFF9D8FB5), CircleShape), Alignment.Center) {
        if (done) Icon(Icons.Filled.Check, "Done", Modifier.size(18.dp), tint = PanelColors.panel)
        else Text(number, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = PanelColors.panel)
    }
}

@Composable
private fun Chevron(open: Boolean, modifier: Modifier = Modifier) =
    Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (open) "Show less" else "Show more", modifier, tint = PanelColors.subtle)

/** Text with even lines, set smaller when a word wouldn't fit its line, so no letters spill onto the next. */
@Composable
internal fun FitText(
    text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified, fontWeight: FontWeight? = null,
) {
    var scale by remember(text, style, LocalConfiguration.current) { mutableFloatStateOf(1f) }
    Text(
        text, modifier, color = color, fontWeight = fontWeight,
        style = style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight * scale, lineBreak = LineBreak.Heading),
        onTextLayout = { if (scale > SMALLEST && splitsWord(text, it)) scale -= 0.05f },
    )
}

private const val SMALLEST = 0.7f

private fun splitsWord(text: String, layout: TextLayoutResult) = (0 until layout.lineCount - 1).any {
    val end = layout.getLineEnd(it)
    end in 1 until text.length && text[end - 1].isLetterOrDigit() && text[end].isLetterOrDigit()
}

/** One line of [text]; when there's more, a press shows all of it. [above]: a title that belongs to it. */
@Composable
internal fun FoldedText(
    text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyMedium, above: @Composable () -> Unit = {},
) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    var longer by remember(text) { mutableStateOf(false) }
    Column(modifier.then(if (longer || open) Modifier.bleed().focusRing(Corner).clip(Corner).clickable(role = Role.Button) { open = !open }.padding(horizontal = 8.dp) else Modifier)) {
        above()
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            val size = Modifier.weight(1f, fill = false)
            if (open) FitText(text, size, style = style, color = PanelColors.subtle)
            else Text(
                text, size, style = style, color = PanelColors.subtle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (it.isLineEllipsized(0)) longer = true },
            )
            if (longer || open) Chevron(open, Modifier.size(20.dp))
        }
    }
}

/** What's left to do inside a semi-automatic port, folded away, with a button to have it float over the port meanwhile. */
@Composable
internal fun PortSteps(steps: List<String>) {
    val ctx = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(PanelColors.item, Corner)) {
        Row(
            Modifier.fillMaxWidth().focusRing(Corner).clip(Corner).clickable(role = Role.Button) { open = !open }
                .heightIn(min = Dim.row).padding(horizontal = 12.dp, vertical = 8.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                FitText(if (open) "Hide steps" else "Show steps", fontWeight = FontWeight.SemiBold)
                FitText("To finish in the port, after setup", style = MaterialTheme.typography.bodySmall, color = PanelColors.subtle)
            }
            Chevron(open)
        }
        if (open) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
            steps.forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${i + 1}.", style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
                    // The port's own button is called Play here; StepOverlay goes by the recipes' wording.
                    FitText(step.replace("with Launch below", "with Play above"), style = MaterialTheme.typography.bodyMedium)
                }
            }
            val allowed = StepOverlay.canShow(ctx)
            var on by remember { mutableStateOf(StepOverlay.enabled(ctx)) }
            OutlinedButton({
                on = !allowed || !on
                StepOverlay.setEnabled(ctx, on)
                if (!allowed) ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }, Modifier.fillMaxWidth().focusRing(CircleShape)) {
                FitText(if (allowed && on) "Don't show over the port" else "Show these steps over the port")
            }
        }
    }
}

/** What a step does, as an icon where one says it as well as the words; the words stay for the rest and for screen readers. */
@Composable
internal fun StepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val icon = when (label) {
        "Download", "Install" -> Icons.Outlined.Download
        "Update / verify", "Reinstall / update", "Build again", "Import again" -> Icons.Outlined.Refresh
        "Import", "Copy files", "Choose files" -> Icons.Outlined.Folder
        "Build", "Set up" -> Icons.Outlined.Build
        else -> null
    }
    val ink = MaterialTheme.colorScheme.primary
    if (icon == null) TextButton(onClick, Modifier.focusRing(CircleShape), enabled) { Text(label) }
    else IconButton(onClick, Modifier.focusRing(CircleShape), enabled) { Icon(icon, label, tint = if (enabled) ink else PanelColors.subtle.copy(alpha = 0.5f)) }
}
