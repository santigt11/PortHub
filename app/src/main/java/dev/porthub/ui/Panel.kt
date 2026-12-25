package dev.porthub.ui

import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Colours and parts of PortHub's panels: the theme's own palette (V4 design, page 2). */
internal object PanelColors {
    val panel = Color(0xFF17171E)
    val item = Color(0xFF26252F)
    val line = Color(0xFF3A3846)
    val selected = Color(0xFF3F3253)
    val notice = Color(0xFF11253F)
    val noticeLine = Color(0xFF4DA3FF)
    val noticeInk = Color(0xFF9CCBFF)
    val good = Color(0xFFA4D007)
    val subtle = Color(0xFFC0BDCF)
}

internal val PanelItemShape = Corner

@Composable
internal fun PanelDialog(onDismiss: () -> Unit, scroll: ScrollState = rememberScrollState(), bottom: Boolean = false, scrolls: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val keys = byKeys()
    val opened = androidx.compose.runtime.remember { keys() }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        // Upright, a question that belongs to the page comes up from the bottom, near the thumb.
        val upright = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenHeightDp > it.screenWidthDp }
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        SideEffect { if (bottom) window?.setGravity(if (upright) android.view.Gravity.BOTTOM else android.view.Gravity.CENTER) }
        CompositionLocalProvider(LocalByKeys provides opened) {
            WakeFocus()
            PanelBody(scroll, scrolls, content)
        }
    }
}

@Composable
internal fun PanelBody(scroll: ScrollState = rememberScrollState(), scrolls: Boolean = true, content: @Composable ColumnScope.() -> Unit) = CompositionLocalProvider(LocalContentColor provides Color.White) {
    Column(
        Modifier.padding(16.dp).widthIn(max = 560.dp).fillMaxWidth().background(PanelColors.panel, RoundedCornerShape(18.dp))
            .then(if (scrolls) Modifier.verticalScroll(scroll) else Modifier).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content,
    )
}

/** A panel's full-width button with its label on the left. [primary]: the one the panel is for. */
@Composable
internal fun PanelButton(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier.fillMaxWidth(), primary: Boolean = false, enabled: Boolean = true,
) = Button(
    onClick, modifier.heightIn(min = 54.dp).focusRing(RoundedCornerShape(14.dp), 2.dp).padding(3.dp), enabled = enabled, shape = PanelItemShape,
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    colors = ButtonDefaults.buttonColors(
        containerColor = if (primary) MaterialTheme.colorScheme.primary else PanelColors.item,
        contentColor = if (primary) MaterialTheme.colorScheme.onPrimary else Color.White,
        disabledContainerColor = PanelColors.item.copy(alpha = 0.5f), disabledContentColor = Color.White.copy(alpha = 0.4f),
    ),
) { Text(label, Modifier.weight(1f), textAlign = TextAlign.Start, fontWeight = FontWeight.SemiBold) }

/**
 * A flat row: its name, what it's set to below, and an arrow (V4 design, page 8). Without [onClick] it's only told.
 * [later]: why it can't be used yet. The row is greyed out, and stays in D-pad reach so the reason can be read.
 */
@Composable
internal fun FlatRow(
    label: String, value: String? = null, modifier: Modifier = Modifier, enabled: Boolean = true, later: String? = null,
    ink: Color = Color.White, onClick: (() -> Unit)? = null,
) = Column(modifier.fillMaxWidth()) {
    val on = enabled && later == null
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null || later != null) Modifier.focusRing(Corner).clip(Corner) else Modifier)
            .then(if (onClick != null && later == null) Modifier.clickable(enabled, role = Role.Button, onClick = onClick) else Modifier)
            .then(if (later != null) Modifier.focusable().semantics(mergeDescendants = true) { disabled() } else Modifier)
            .heightIn(min = Dim.row).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dim.gap),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = ink.copy(alpha = if (on) 1f else 0.4f), fontWeight = FontWeight.SemiBold)
            (later ?: value)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle.copy(alpha = if (on) 1f else 0.6f)) }
        }
        if (onClick != null && later == null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = PanelColors.subtle.copy(alpha = if (on) 1f else 0.4f))
    }
    HorizontalDivider(color = PanelColors.item)
}

/** The one thing a screen is for. */
@Composable
internal fun PrimaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) = Button(
    onClick, modifier.fillMaxWidth().heightIn(min = Dim.primary).focusRing(RoundedCornerShape(14.dp)).padding(4.dp), enabled = enabled, shape = RoundedCornerShape(10.dp),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
) {
    if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp).size(20.dp))
    Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

/** The other thing to do beside a [PrimaryButton]. */
@Composable
internal fun SecondaryButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = OutlinedButton(
    onClick, modifier.fillMaxWidth().heightIn(min = Dim.primary).focusRing(RoundedCornerShape(14.dp)).padding(4.dp), enabled = enabled, shape = RoundedCornerShape(10.dp),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
) { Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, color = if (enabled) Color.White else Color.White.copy(alpha = 0.38f)) }

/** A small heading in capitals over a group. */
@Composable
internal fun GroupLabel(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), modifier, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium, color = PanelColors.subtle)

/** Rows that belong together, on one card. */
@Composable
internal fun RowCard(rows: List<@Composable () -> Unit>) = Column(Modifier.fillMaxWidth().background(PanelColors.panel, Corner).padding(horizontal = 6.dp, vertical = 4.dp)) {
    rows.forEachIndexed { i, row ->
        if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 8.dp), color = PanelColors.item)
        row()
    }
}

/** An icon, a name with a line below, and an arrow. [later]: why it can't be used yet; the row is greyed out but the D-pad still reaches it. */
@Composable
internal fun IconRow(icon: ImageVector, label: String, under: String?, modifier: Modifier = Modifier, tint: Color = Color.White, later: String? = null, onClick: () -> Unit) = Row(
    modifier.fillMaxWidth().focusRing(Corner).clip(Corner)
        .then(if (later == null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.focusable().semantics(mergeDescendants = true) { disabled() })
        .heightIn(min = Dim.row).padding(horizontal = 10.dp, vertical = 9.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = if (later == null && under == null) Alignment.CenterVertically else Alignment.Top,
) {
    val faded = if (later == null) 1f else 0.4f
    Icon(icon, null, Modifier.padding(top = 1.dp).size(20.dp), tint = tint.copy(alpha = faded))
    Column(Modifier.weight(1f)) {
        Text(label, color = Color.White.copy(alpha = faded), fontWeight = FontWeight.SemiBold)
        (later ?: under)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle.copy(alpha = if (later == null) 1f else 0.6f)) }
    }
    if (later == null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = PanelColors.subtle)
}

/** "2 installed  >" */
@Composable
internal fun LinkText(label: String, modifier: Modifier = Modifier, arrow: Boolean = true, color: Color = Color.White, onClick: () -> Unit) = Row(
    modifier.focusRing(Corner).clip(Corner).clickable(role = Role.Button, onClick = onClick).heightIn(min = Dim.touch).padding(horizontal = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(label, color = color, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f, fill = false))
    if (arrow) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = color)
}

/** A card that opens something: its name with a line below. */
@Composable
internal fun LinkCard(label: String, under: String, modifier: Modifier = Modifier, color: Color = PanelColors.panel, onClick: () -> Unit) = Column(
    modifier.fillMaxWidth().focusRing(Corner).clip(Corner).background(color).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = Dim.row).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
) {
    Text(label, color = Color.White, fontWeight = FontWeight.Bold)
    Text(under, style = MaterialTheme.typography.bodyMedium, color = PanelColors.subtle)
}
